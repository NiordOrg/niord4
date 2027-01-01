import { computed, inject, Injectable, signal, untracked } from '@angular/core';
import { toObservable, toSignal } from '@angular/core/rxjs-interop';
import { of } from 'rxjs';
import {
  catchError,
  debounceTime,
  distinctUntilChanged,
  map,
  startWith,
  switchMap,
  take,
} from 'rxjs/operators';

import { DomainFacade } from '../../core/domain/facades/domain.facade';
import { LanguageService } from '../../core/main-shell/services/language.service';
import { topAreaWithinLevels } from '../../shared/utils/group-by-top-area';
import { latchWhileSettled } from '../../shared/utils/latch-while-settled';
import { noonOfLocalDay } from '../../shared/utils/zoned-date';
import type { AreaRef } from '../messages/models/messages-filter-params.model';
import type { FiringAreaPeriods } from './models/firing-area-periods.model';
import { ScheduleApiService } from './services/api/schedule-api.service';
import { OpenPeriodRows } from './services/open-period-rows';

const SEARCH_DEBOUNCE_MS = 250;
const GROUP_LEVELS = 2;
const MS_PER_DAY = 24 * 60 * 60 * 1000;

interface ScheduleState {
  readonly items: readonly FiringAreaPeriods[];
  /** The day the items are of (the searched day anchor), once the search has answered. */
  readonly day?: number;
  readonly loading: boolean;
  readonly error: boolean;
}

const LOADING: ScheduleState = { items: [], loading: true, error: false };

/** A schedule table row, with the area-group heading set on the first row of each top-area. */
export interface ScheduleRow {
  readonly fap: FiringAreaPeriods;
  readonly areaHeading?: AreaRef;
}

/**
 * Page-scoped state for the Firing Area Schedule (provided in the route
 * component). Date / area-name query / selected-area filter drive a debounced
 * search; the result is grouped by top-(≤2)-level area (the shared helper) and
 * projected to the table rows + the map's area list.
 */
@Injectable()
export class ScheduleFacade {
  private readonly api = inject(ScheduleApiService);
  private readonly language = inject(LanguageService);
  private readonly domain = inject(DomainFacade);
  private readonly openRows = inject(OpenPeriodRows);

  /**
   * The selected schedule day, held at browser-local noon. It travels to the server as an
   * instant, and the day is resolved there in the SESSION domain's zone — the same zone the
   * firing periods themselves are written in; a firing area carries no zone of its own. The
   * anchor has to survive that reading: noon lands on the intended day for any offset up to
   * ±12 hours, which covers every zone in use. See {@link noonOfLocalDay}.
   */
  readonly date = signal<Date>(noonOfLocalDay(new Date()));
  readonly query = signal('');
  readonly selectedAreas = signal<readonly AreaRef[]>([]);
  /** Bumped by `retry()` so a failed search can re-run with unchanged filters. */
  private readonly retryTick = signal(0);

  private readonly trigger = computed(() => ({
    // The backend gives the periods only in a domain with a firing schedule (403 in another).
    hasSchedule: this.domain.capabilities().firingSchedule,
    date: this.date().valueOf(),
    query: this.query().trim(),
    areaIds: this.selectedAreas().map((a) => a.id),
    lang: this.language.selectedLanguage(),
    tick: this.retryTick(),
  }));

  private readonly state = toSignal(
    toObservable(this.trigger).pipe(
      debounceTime(SEARCH_DEBOUNCE_MS),
      distinctUntilChanged(
        (a, b) =>
          a.hasSchedule === b.hasSchedule &&
          a.date === b.date &&
          a.query === b.query &&
          a.lang === b.lang &&
          a.tick === b.tick &&
          a.areaIds.length === b.areaIds.length &&
          a.areaIds.every((id, i) => id === b.areaIds[i]),
      ),
      switchMap((t) =>
        t.hasSchedule
          ? this.openRows.saved$
              // A save answered before the search is: the answer may be older than what was saved,
              // so it is dropped and the search sent again. The first answer ends this.
              .pipe(
                startWith(undefined),
                switchMap(() =>
                  this.api.searchFiringAreaPeriods({
                    date: t.date,
                    query: t.query || undefined,
                    areaIds: t.areaIds,
                    language: t.lang,
                  }),
                ),
                take(1),
                map((items) => ({ items, error: false })),
                catchError(() => of({ items: [], error: true })),
                map(
                  ({ items, error }): ScheduleState => ({
                    items: this.withOpenRows(items),
                    day: t.date,
                    loading: false,
                    error,
                  }),
                ),
                startWith(LOADING),
              )
          : of<ScheduleState>({ items: this.withOpenRows([]), loading: false, error: false }),
      ),
    ),
    { initialValue: LOADING },
  );

  readonly loading = computed(() => this.state().loading);
  readonly error = computed(() => this.state().error);
  private readonly items = computed(() => this.state().items);

  /** The firing areas of the live result. */
  private readonly computedFiringAreas = computed<readonly AreaRef[]>(() =>
    this.items().map((f) => f.area),
  );

  /** The live table rows, each marked with an `areaHeading` when its top-area changes. */
  private readonly computedRows = computed<readonly ScheduleRow[]>(() => {
    const out: ScheduleRow[] = [];
    let lastTopId: number | undefined;
    for (const fap of this.items()) {
      const top = topAreaWithinLevels(fap.area, GROUP_LEVELS);
      if (top && top.id !== lastTopId) {
        lastTopId = top.id;
        out.push({ fap, areaHeading: top });
      } else {
        out.push({ fap });
      }
    }
    return out;
  });

  // A search is "settled" once it is no longer pending (resolved OR errored). The latch keeps the
  // previous value only WHILE loading — on error it adopts the live (empty) result so the map's
  // firing-area overlay clears rather than showing stale areas under the error banner.
  private readonly settled = computed(() => !this.loading());

  // Latch the last successfully-resolved rows/areas so the table + map update in place on a
  // filter/area/date change instead of flashing empty during the debounced refetch (the search
  // stream emits `items: []` while loading). Shared `latchWhileSettled` — pull-based, no effect/tick.

  /** The table rows shown to the user — latched across refetches. */
  readonly rows = latchWhileSettled(this.settled, this.computedRows);

  /** The firing areas feeding the map's overlay — latched across refetches (no flicker). */
  readonly firingAreas = latchWhileSettled(this.settled, this.computedFiringAreas);

  /** The day the shown rows are of — latched with them. */
  private readonly rowsDay = latchWhileSettled(
    this.settled,
    computed(() => this.state().day),
  );

  /**
   * True from a change of the day until its rows are here. The rows still are the ones of the day
   * before then, so none may be opened: its periods would be typed on the wrong day, and be lost
   * when the day's own rows arrive.
   */
  readonly dayLoading = computed(() => this.rowsDay() !== this.date().valueOf());

  /**
   * The result with every row that is open for editing: one that the search leaves out (the name
   * filter does not match it, the search failed, or the session took a domain without a schedule)
   * stays as it is shown, after the last row of the same top area, or first when the result has
   * none. It is out with the next search after it is closed. The rows of another day are closed before that day is searched.
   */
  private withOpenRows(items: readonly FiringAreaPeriods[]): readonly FiringAreaPeriods[] {
    const open = this.openRows.areaIds();
    if (open.size === 0) return items;
    const found = new Set(items.map((f) => f.area.id));
    const topId = (f: FiringAreaPeriods) => topAreaWithinLevels(f.area, GROUP_LEVELS).id;
    const all = [...items];
    for (const { fap } of untracked(this.rows)) {
      if (!open.has(fap.area.id) || found.has(fap.area.id)) continue;
      all.splice(all.map(topId).lastIndexOf(topId(fap)) + 1, 0, fap);
    }
    return all;
  }

  /** Shift the selected date by whole days (prev/next-day arrows), keeping local noon. */
  offsetDate(days: number): void {
    // A day of milliseconds off a noon anchor lands within an hour of noon even across a DST
    // transition, and re-anchoring absorbs that hour — so the day number moves by exactly `days`.
    this.date.update((d) => noonOfLocalDay(new Date(d.getTime() + days * MS_PER_DAY)));
  }

  /** Set the selected date from the picker, normalised to local noon. */
  selectDay(date: Date): void {
    this.date.set(noonOfLocalDay(date));
  }

  /** Re-run the search after a failure (filters unchanged). */
  retry(): void {
    this.retryTick.update((n) => n + 1);
  }
}
