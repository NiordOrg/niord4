import {
  Component,
  computed,
  DestroyRef,
  effect,
  inject,
  input,
  model,
  signal,
  untracked,
} from '@angular/core';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';

import { AuthFacade } from '../../../../core/auth/facades/auth.facade';
import { NotificationService } from '../../../../core/notifications/notification.service';
import { Select } from '../../../../shared/forms/select/select';
import { Icon } from '../../../../shared/icons/icon';
import type { MessageReport } from '../../../../shared/models/print/message-report.model';
import {
  DEFAULT_PRINT_SETTINGS,
  PAPER_SIZES,
  type PageOrientation,
  type PaperSize,
  type PrintSettings,
  type ReportParams,
} from '../../../../shared/models/print/print-settings.model';
import { MessageReportsApiService } from '../../services/api/message-reports-api.service';
import { LanguageService } from '../../../../core/main-shell/services/language.service';

/**
 * The one report the backend prints a list with for a guest (see `MessagePrintSettings.guest`):
 * `FmReportService.PUBLIC_REPORT_ID`. `MessageReportRestService.listReport` refuses any other with 403.
 */
export const GUEST_LIST_REPORT_ID = 'public';

/**
 * The one report the backend prints a single message with for a guest:
 * `FmReportService.STANDARD_REPORT_ID`. `MessageReportRestService.messageReport` refuses any other with 403.
 */
export const GUEST_MESSAGE_REPORT_ID = 'standard';

/**
 * The label of each report parameter the base product's report templates read (the weekly
 * Notices to Mariners reports read `week` and `year`, their annex `NtM-ref`). Any other
 * parameter is labelled by the name the report gives it.
 */
const REPORT_PARAM_LABEL_KEYS: ReadonlyMap<string, string> = new Map([
  ['week', 'messages.print.settings.param.week'],
  ['year', 'messages.print.settings.param.year'],
  ['NtM-ref', 'messages.print.settings.param.ntmRef'],
]);

interface SelectOption<T> {
  readonly value: T;
  readonly label: string;
  readonly icon?: string;
  readonly iconClass?: string;
}

@Component({
  selector: 'app-message-print-settings',
  templateUrl: './message-print-settings.html',
  imports: [FormsModule, Icon, Select, TranslocoPipe],
})
export class MessagePrintSettings {
  protected readonly language = inject(LanguageService);
  private readonly api = inject(MessageReportsApiService);
  private readonly transloco = inject(TranslocoService);
  private readonly notifications = inject(NotificationService);
  private readonly auth = inject(AuthFacade);
  private readonly destroyRef = inject(DestroyRef);

  /**
   * Reactive active-language tag. Computed labels that call
   * `transloco.translate(...)` (a one-shot, non-reactive method) read this
   * signal so they re-compute when the language changes.
   */
  private readonly activeLang = toSignal(this.transloco.langChanges$, {
    initialValue: this.transloco.getActiveLang(),
  });

  readonly list = input.required<boolean>();
  readonly report = input<MessageReport | undefined>(undefined);
  readonly expandParams = input<number | undefined>(undefined);

  readonly printSettings = model<PrintSettings>({ ...DEFAULT_PRINT_SETTINGS });
  readonly reportParams = model<ReportParams>({});

  /**
   * Whether the backend prints for this person as for the public: nobody is signed in, or the person
   * holds no `user` role in the session domain. It then prints with one report only, without map
   * thumbnails and without the report's own parameters, so the settings offer none of them.
   */
  private readonly guest = computed(() => !this.auth.hasDomainUserRole());

  protected readonly reports = signal<readonly MessageReport[]>([]);
  protected readonly loading = signal(false);

  /** Currently-active report (the hardcoded one OR the picked one from the dropdown). */
  protected readonly activeReport = computed<MessageReport | undefined>(() => {
    const hardcoded = this.report();
    if (hardcoded) return hardcoded;
    const id = this.printSettings().report;
    if (!id) return undefined;
    return this.reports().find((r) => r.reportId === id);
  });

  /**
   * Show the map-thumbnails checkbox unless the active report explicitly sets `mapThumbnails`. A
   * guest's print has no thumbnails.
   */
  protected readonly showMapThumbnails = computed<boolean>(() => {
    if (this.guest()) return false;
    const active = this.activeReport();
    if (!active) return true;
    return active.properties.mapThumbnails === undefined;
  });

  protected readonly orientationOptions = computed<SelectOption<PageOrientation>[]>(() => {
    this.activeLang();
    // There's no dedicated portrait/landscape glyph, so we use the generic
    // `file` document outline (which reads as a tall page) for portrait and
    // rotate it 90° via a Tailwind transform for landscape.
    return [
      {
        value: 'portrait',
        label: this.transloco.translate('messages.print.settings.orientation.portrait'),
        icon: 'lucideFile',
      },
      {
        value: 'landscape',
        label: this.transloco.translate('messages.print.settings.orientation.landscape'),
        icon: 'lucideFile',
        iconClass: 'rotate-90',
      },
    ];
  });

  protected readonly paperSizeOptions = computed<SelectOption<PaperSize>[]>(() => {
    this.activeLang();
    return PAPER_SIZES.map((value) => ({
      value,
      label: this.transloco.translate(`messages.print.settings.paperSize.${value}`),
    }));
  });

  protected readonly reportOptions = computed(() =>
    this.reports().map((r) => ({ value: r.reportId, label: r.name })),
  );

  /**
   * Whether the Report select is shown. A hardcoded report (a test print, whose dialog header names
   * it) is not chosen from the reports loaded earlier: the in-edit report may be unsaved or of
   * another domain, and the select would show it empty.
   */
  protected readonly offersReports = computed(
    () => this.report() === undefined && this.reportOptions().length > 0,
  );

  /** The current report's parameters in their order, each with its label. */
  protected readonly reportParamFields = computed(() => {
    this.activeLang();
    return Object.keys(this.reportParams()).map((key) => {
      const labelKey = REPORT_PARAM_LABEL_KEYS.get(key);
      return { key, label: labelKey ? this.transloco.translate(labelKey) : key };
    });
  });

  constructor() {
    // Auto-load reports when no report is hardcoded. Re-fires when `list`,
    // `expandParams`, or the active language change — the backend localizes
    // `report.name`, so a language switch needs a fresh fetch to update
    // labels in the dropdown — and when the user becomes a guest or stops
    // being one, which changes the reports offered (see `loadReports`).
    effect(() => {
      const hardcoded = this.report();
      if (hardcoded) {
        this.applyHardcodedReport(hardcoded);
        return;
      }
      const listMode = this.list();
      const expand = this.expandParams();
      const guest = this.guest();
      this.activeLang();
      untracked(() => {
        this.loadReports(listMode, expand, guest);
      });
    });

    // On report change in the dropdown, reset reportParams to the new report's
    // defaults. Intentional: manual user edits to the previous report's params
    // are discarded when the report changes. A guest's print takes no parameters.
    effect(() => {
      const active = this.activeReport();
      const guest = this.guest();
      if (!active) return;
      untracked(() => {
        this.reportParams.set(guest ? {} : { ...active.params });
      });
    });
  }

  protected updatePrintSettings<K extends keyof PrintSettings>(
    key: K,
    value: PrintSettings[K],
  ): void {
    this.printSettings.update((s) => ({ ...s, [key]: value }));
  }

  protected updateReportParam(key: string, value: string): void {
    this.reportParams.update((p) => ({ ...p, [key]: value }));
  }

  private applyHardcodedReport(report: MessageReport): void {
    // An answer still under way is of the reports to choose from, and must not replace this one.
    this.loadRequestId++;
    untracked(() => {
      this.loading.set(false);
      this.setReport(report.reportId);
      this.reportParams.set({ ...report.params });
    });
  }

  /**
   * Monotonically-increasing request id. Each `loadReports` call bumps it and
   * ignores its own response if the id has been bumped since (e.g. by a
   * rapid language switch). Cheaper than wrapping the inner subscribe in a
   * full `switchMap` pipeline and matches the existing imperative shape.
   * `takeUntilDestroyed` covers component teardown.
   */
  private loadRequestId = 0;

  /** Whether the reports offered now were loaded for a guest; undefined before the first answer. */
  private loadedForGuest: boolean | undefined;

  /**
   * Loads the reports the dialog offers. A user of the session domain gets every report the endpoint
   * lists. A guest gets the one report the backend prints with for them, the public report for a list
   * and the standard report for one message; when the deployment has none of that id nothing is
   * offered, and the dialog then lets nothing be printed.
   *
   * A report chosen earlier is kept only while it is among the reports offered now, or the select
   * would show it empty: the public list report gives way when the same dialog next prints one
   * message. So does the report picked for a guest once the person gets a role in the session domain,
   * since it was not their choice. The first report offered is then picked.
   */
  private loadReports(forList: boolean, expandParams: number | undefined, guest: boolean): void {
    const requestId = ++this.loadRequestId;
    const guestReport = forList ? GUEST_LIST_REPORT_ID : GUEST_MESSAGE_REPORT_ID;
    if (guest && this.printSettings().report !== guestReport) {
      // Nothing to print with until the reports are answered: the backend refuses the earlier report.
      this.setReport(undefined);
    }
    this.loading.set(true);
    this.api
      .listReports({ forList, expandParams })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (listed) => {
          if (requestId !== this.loadRequestId) return;
          this.loading.set(false);
          const reports = guest ? listed.filter((r) => r.reportId === guestReport) : listed;
          const pickedForGuest = this.loadedForGuest === true && !guest;
          this.loadedForGuest = guest;
          this.reports.set(reports);
          const current = this.printSettings().report;
          if (pickedForGuest || !reports.some((r) => r.reportId === current)) {
            this.setReport(reports[0]?.reportId);
          }
        },
        error: () => {
          if (requestId !== this.loadRequestId) return;
          this.loading.set(false);
          this.notifications.error('messages.print.settings.errorLoadingReports');
        },
      });
  }

  private setReport(report: string | undefined): void {
    this.printSettings.update((s) => ({ ...s, report }));
  }
}
