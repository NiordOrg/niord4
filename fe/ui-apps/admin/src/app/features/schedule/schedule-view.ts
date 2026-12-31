import { Component, computed, inject, signal } from '@angular/core';
import { httpResource } from '@angular/common/http';
import { TranslocoPipe, TranslocoService, translateSignal } from '@jsverse/transloco';
import { finalize } from 'rxjs';

import { Icon } from '../../shared/icons/icon';
import { APP_CONFIG } from '../../core/config/app-config.token';
import { DomainFacade } from '../../core/domain/facades/domain.facade';
import { LanguageService } from '../../core/main-shell/services/language.service';
import { NotificationService } from '../../core/notifications/notification.service';
import {
  type FiringRunResult,
  firingRunFailures,
} from '../../shared/models/firing-run-result.model';
import { ConfirmService } from '../../shared/services/confirm.service';
import { DatePicker } from '../../shared/forms/date-picker/date-picker';
import { Confirm } from '../../shared/components/confirm/confirm';
import { EmptyState } from '../../shared/components/empty-state/empty-state';
import { ErrorBanner } from '../../shared/components/error-banner/error-banner';
import { FilterPanel } from '../../shared/components/filter-panel/filter-panel';
import { ProgressBar } from '../../shared/components/progress-bar/progress-bar';
import { BaseMapLayers } from '../../shared/components/ol-map/base-map-layers';
import { mapControlTips } from '../../shared/components/ol-map/map-control-tips';
import { computeInitialMapView } from '../../shared/components/ol-map/map-view-defaults';
import { MapShellService } from '@niord/map/map-shell.service';
import { OlLayerSwitcher } from '@niord/map/ol-layer-switcher';
import { OlMap, type OlMapView } from '@niord/map/ol-map';
import { TreePicker } from '../../shared/components/tree-picker/tree-picker';
import { noonOfLocalDay } from '../../shared/utils/zoned-date';
// Sanctioned cross-feature reuse from the messages area/map kit:
import { OlAreasLayer } from '../messages/components/map-layers/ol-areas-layer';
import type { AreaRef } from '../messages/models/messages-filter-params.model';
import { TimeScheduleEditor } from './components/time-schedule-editor/time-schedule-editor';
import { ScheduleApiService } from './services/api/schedule-api.service';
import { OpenPeriodRows } from './services/open-period-rows';
import { ScheduleFacade } from './schedule.facade';

/**
 * Firing Area Schedule page — centered content (messages/editor layout). Filter
 * bar (area-name query + area popover-select), date navigation, a top-area-grouped
 * schedule table with an inline per-row interval editor, a side-by-side
 * firing-areas map, and the Update Firing Exercises action.
 *
 * Firing periods typed in a row and not saved are never dropped without the app's "unsaved
 * changes" question: another day, other areas and leaving the page ask first; the name filter
 * keeps the open rows instead (see {@link ScheduleFacade}).
 */
@Component({
  selector: 'app-schedule-view',
  imports: [
    TranslocoPipe,
    Icon,
    DatePicker,
    EmptyState,
    ErrorBanner,
    FilterPanel,
    ProgressBar,
    TreePicker,
    OlMap,
    BaseMapLayers,
    OlAreasLayer,
    OlLayerSwitcher,
    TimeScheduleEditor,
    Confirm,
  ],
  // The map shell is provided here so the projected layers + the layer switcher
  // (all inside <app-ol-map>) share OlMap's reused instance (skipSelf factory).
  // ConfirmService is re-provided so the component-scoped <app-confirm> renders this page's confirms.
  providers: [ScheduleFacade, OpenPeriodRows, MapShellService, ConfirmService],
  templateUrl: './schedule-view.html',
  host: {
    class: 'flex min-w-0 flex-1 flex-col',
    '(window:beforeunload)': 'onBeforeUnload($event)',
  },
})
export class ScheduleView {
  protected readonly facade = inject(ScheduleFacade);
  private readonly domain = inject(DomainFacade);
  private readonly config = inject(APP_CONFIG);
  private readonly language = inject(LanguageService);
  private readonly scheduleApi = inject(ScheduleApiService);
  private readonly confirm = inject(ConfirmService);
  private readonly notifications = inject(NotificationService);
  private readonly transloco = inject(TranslocoService);
  private readonly openRows = inject(OpenPeriodRows);

  protected readonly controlTips = mapControlTips();

  protected readonly firingScheduleDomain = computed(
    () => this.domain.capabilities().firingSchedule,
  );

  /**
   * The schedule is shown in a domain that has one, and in another as long as a row holds something
   * typed. The domains are read again while the page is open (after a change of language, say), and
   * a domain that has lost its schedule by then does not take the typed row with it.
   */
  protected readonly scheduleShown = computed(
    () => this.firingScheduleDomain() || this.openRows.anyChanged(),
  );

  /** Area id under the pointer in the table — highlighted on the map. */
  protected readonly hoveredAreaId = signal<number | undefined>(undefined);

  protected readonly areasName = translateSignal('messages.map.layers.areas');
  protected readonly initialView = computed<OlMapView | undefined>(() =>
    computeInitialMapView(this.domain.mapDefaults(), this.config.map),
  );

  // --- Area filter (popover tree-select over the area roots) ---
  protected readonly rootsResource = httpResource<readonly AreaRef[]>(
    () => ({
      url: `${this.config.apiBaseUrl}/areas/area-roots`,
      params: { lang: this.language.selectedLanguage() },
    }),
    { defaultValue: [] },
  );
  // Guard the read: httpResource.value() throws in the error state (a failed /areas/area-roots
  // would otherwise throw inside this computed during change detection and blank the view). The
  // template says the failure under the filter bar, with a retry, so the empty picker is not
  // taken for a domain with no areas.
  protected readonly areaRoots = computed(() =>
    this.rootsResource.hasValue() ? [...this.rootsResource.value()] : [],
  );
  /**
   * The day and the areas just picked, while the "unsaved changes" question about them is open.
   * The date field and the area tree show a pick at once, by themselves; binding it here for that
   * time is what puts them back when the answer is No.
   */
  protected readonly askedDay = signal<Date | undefined>(undefined);
  private readonly askedAreas = signal<readonly AreaRef[] | undefined>(undefined);

  protected readonly selectedAreaIds = computed(() =>
    (this.askedAreas() ?? this.facade.selectedAreas()).map((a) => a.id),
  );

  protected onAreasChange(areas: readonly AreaRef[]): void {
    this.askedAreas.set(areas);
    this.replaceRows(
      () => this.facade.selectedAreas.set([...areas]),
      () => this.askedAreas.set(undefined),
    );
  }

  protected removeArea(area: AreaRef): void {
    this.onAreasChange(this.facade.selectedAreas().filter((a) => a.id !== area.id));
  }

  protected clearAreas(): void {
    if (this.facade.selectedAreas().length > 0) this.onAreasChange([]);
  }

  /** The previous/next-day arrows. */
  protected offsetDay(days: number): void {
    this.replaceRows(() => this.facade.offsetDate(days));
  }

  /** The date field. Picking the day already shown replaces no row, so it asks nothing. */
  protected pickDay(date: Date): void {
    if (noonOfLocalDay(date).getTime() === this.facade.date().getTime()) {
      this.facade.selectDay(date);
      return;
    }
    this.askedDay.set(date);
    this.replaceRows(
      () => this.facade.selectDay(date),
      () => this.askedDay.set(undefined),
    );
  }

  /**
   * Runs a change that gives the page other rows, with the open ones closed first. Typed periods
   * that are not saved are given up only on a Yes. `answered` runs either way, before the change.
   */
  private replaceRows(change: () => void, answered?: () => void): void {
    const proceed = (discard: boolean): void => {
      answered?.();
      if (!discard) return;
      this.openRows.closeAll();
      change();
    };
    if (this.openRows.anyChanged()) {
      void this.openRows.confirmDiscard().then(proceed);
    } else {
      proceed(true);
    }
  }

  /** Read by the route's leave guard. */
  mayLeave(): boolean | Promise<boolean> {
    return !this.openRows.anyChanged() || this.openRows.confirmDiscard();
  }

  /** Reload and tab close: only the browser's own question is possible there. */
  protected onBeforeUnload(event: BeforeUnloadEvent): void {
    if (this.openRows.anyChanged()) {
      event.preventDefault();
    }
  }

  /** Current-language area name (the search is lang-scoped, so descs[0] is the active language). */
  protected areaName(area: AreaRef): string {
    return area.descs?.[0]?.name ?? '';
  }

  /** True while an Update Firing Exercises request runs: the button is disabled meanwhile. */
  protected readonly updatingExercises = signal(false);

  /**
   * Confirm, then regenerate the firing-exercise messages from the active schedules. The run
   * answers what it could not do: a clean run toasts success, a run with failures warns with their
   * number. A press while a run of this page is in flight is ignored.
   */
  protected updateExercises(): void {
    if (this.updatingExercises()) {
      return;
    }
    this.confirm.confirmNeutral({
      header: this.transloco.translate('schedule.confirmUpdateExercises.header'),
      message: this.transloco.translate('schedule.confirmUpdateExercises.message'),
      accept: () => {
        if (this.updatingExercises()) {
          return;
        }
        this.updatingExercises.set(true);
        this.scheduleApi
          .updateFiringExercises()
          .pipe(finalize(() => this.updatingExercises.set(false)))
          .subscribe({
            next: (result) => this.reportRun(result),
            error: () => this.notifications.error('schedule.toast.exercisesError'),
          });
      },
    });
  }

  private reportRun(result: FiringRunResult | null): void {
    const count = firingRunFailures(result);
    if (count === 0) {
      this.notifications.success('schedule.toast.exercisesUpdated');
    } else {
      this.notifications.warn(
        count === 1
          ? 'schedule.toast.exercisesPartlyFailedOne'
          : 'schedule.toast.exercisesPartlyFailed',
        { count },
      );
    }
  }
}
