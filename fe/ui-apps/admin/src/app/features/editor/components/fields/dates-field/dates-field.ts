import { Component, computed, inject, input } from '@angular/core';
import { TranslocoPipe } from '@jsverse/transloco';
import { FormField, type FieldTree } from '@angular/forms/signals';

import { LanguageService } from '../../../../../core/main-shell/services/language.service';
import { LocaleFormatService } from '../../../../../core/main-shell/services/locale-format.service';
import { DatePicker } from '../../../../../shared/forms/date-picker/date-picker';
import { DateTimeField } from '../../../../../shared/forms/date-picker/date-time-field';
import { Icon } from '../../../../../shared/icons/icon';
import { calendarDaysBetweenInZone } from '../../../../../shared/utils/zoned-date';
import { MessageDateFormatterService } from '../../../../messages/services/message-date-formatter.service';
import { EditorFacade } from '../../../services/editor-facade';
import { EditorFieldsService } from '../../../services/editor-fields.service';
import { EditorFieldRow } from '../../editor-field-row/editor-field-row';

/** What the closed row says about the follow-up date. */
interface FollowUpSummary {
  /** The follow-up day, as a date in the domain's zone. */
  readonly date: string;
  /** How many days away that day is ("in 43 days", "today", "3 days ago"); empty without a zone. */
  readonly relative: string;
  /** The follow-up date has passed, by the rule the message list marks a row with. */
  readonly overdue: boolean;
}

/**
 * The always-shown `publish_date` ("Dates") field row: the publish From/To range + the Follow-up
 * date.
 *
 * Binds three slices of the ONE form model — {@link fromField} (`form.publishDateFrom`),
 * {@link toField} (`form.publishDateTo`), {@link followUpField} (`form.followUpDate`), each
 * `FieldTree<Date | null>`, via `[formField]`. From/To are date+time (`app-date-time-field`);
 * Follow-up is date-only (`app-date-picker`, time pinned 00:00:00). The **per-date
 * readonly-by-status** matrix lives in the HOST schema (`disabled(path.publishDateFrom, …)` — From
 * editable only DRAFT|VERIFIED; To + Follow-up DRAFT|VERIFIED|PUBLISHED) rather than a per-callsite
 * gate; `from ≤ to` stays a save-time validation (`facade.validateForSave`), no inline surface here.
 *
 * Closed, the row shows the publish range and then, when the message has a follow-up date, a badge
 * with that date and how many days away it is. The row is empty only when it has neither: a
 * follow-up date without publish dates shows the "no publish dates" text in the viewer itself,
 * ahead of the badge. A follow-up date that has passed turns the badge to the colour of the
 * message list's attention rail; the day count ("today", "3 days ago") says the same in words.
 * Without a session zone there is no day count, and the badge's hover title is then the one cue
 * besides the colour, as it is on a row of the list.
 */
@Component({
  selector: 'app-dates-field',
  imports: [TranslocoPipe, FormField, DatePicker, DateTimeField, EditorFieldRow, Icon],
  template: `
    <app-editor-field-row
      fieldId="publish_date"
      label="editor.field.publishDate.label"
      [edited]="fields.edited('publish_date')"
      [empty]="!rangeSummary() && !followUpSummary()"
      emptyLabel="editor.field.publishDate.empty"
    >
      <!-- One line: the range gives way and ends in an ellipsis, the badge keeps its width. -->
      <span fieldViewer class="flex min-w-0 items-center gap-2">
        @if (rangeSummary(); as range) {
          <span class="min-w-0 truncate" data-testid="publish-range">{{ range }}</span>
        } @else {
          <span class="min-w-0 truncate text-fg-subtle italic" data-testid="publish-range-empty">{{
            'editor.field.publishDate.empty' | transloco
          }}</span>
        }
        @if (followUpSummary(); as followUp) {
          <span
            class="h-4 w-px shrink-0 bg-surface-200 dark:bg-surface-700"
            aria-hidden="true"
          ></span>
          <span
            class="status-badge is-plain shrink-0"
            data-testid="follow-up-badge"
            [class.is-attention]="followUp.overdue"
            [attr.title]="followUp.overdue ? ('messages.list.attention.title' | transloco) : null"
          >
            <app-icon name="lucideFlag" />
            <span class="font-normal">{{ 'msg.field.follow_up_date' | transloco }}</span>
            <span data-testid="follow-up-date">{{ followUp.date }}</span>
            @if (followUp.relative) {
              <span class="font-normal" data-testid="follow-up-relative"
                >· {{ followUp.relative }}</span
              >
            }
          </span>
        }
      </span>

      <div fieldEditor class="flex flex-col gap-2">
        <div class="flex flex-col gap-1 text-sm">
          <span class="text-fg-subtle">{{ 'editor.field.publishFrom' | transloco }}</span>
          <app-date-time-field
            class="w-80 max-w-full"
            [formField]="fromField()"
            [ariaLabel]="'editor.field.publishFrom' | transloco"
            [defaultToCurrentTime]="true"
            [showClear]="true"
            [clearLabel]="'common.clear' | transloco"
          />
        </div>
        <div class="flex flex-col gap-1 text-sm">
          <span class="text-fg-subtle">{{ 'editor.field.publishTo' | transloco }}</span>
          <app-date-time-field
            class="w-80 max-w-full"
            [formField]="toField()"
            [ariaLabel]="'editor.field.publishTo' | transloco"
            [defaultToCurrentTime]="true"
            [showClear]="true"
            [clearLabel]="'common.clear' | transloco"
          />
        </div>
        <div class="flex flex-col gap-1 text-sm">
          <span class="text-fg-subtle">{{ 'msg.field.follow_up_date' | transloco }}</span>
          <app-date-picker
            class="w-80 max-w-full"
            [formField]="followUpField()"
            [ariaLabel]="'msg.field.follow_up_date' | transloco"
            [showClear]="true"
            [clearLabel]="'common.clear' | transloco"
          />
        </div>
      </div>
    </app-editor-field-row>
  `,
  host: { class: 'contents' },
})
export class DatesField {
  /** The `publishDateFrom` slice of the host's form model. */
  readonly fromField = input.required<FieldTree<Date | null>>();
  /** The `publishDateTo` slice of the host's form model. */
  readonly toField = input.required<FieldTree<Date | null>>();
  /** The `followUpDate` slice of the host's form model. */
  readonly followUpField = input.required<FieldTree<Date | null>>();

  protected readonly facade = inject(EditorFacade);
  protected readonly fields = inject(EditorFieldsService);
  private readonly formatter = inject(MessageDateFormatterService);
  private readonly localeFormat = inject(LocaleFormatService);
  private readonly language = inject(LanguageService);

  /** Compact from–to summary for the collapsed viewer. */
  protected readonly rangeSummary = computed<string>(() => {
    const message = this.facade.message();
    return this.formatter.formatDateInterval({
      fromDate: message?.publishDateFrom,
      toDate: message?.publishDateTo,
    });
  });

  /**
   * The follow-up date for the collapsed viewer, or `undefined` when the message has none.
   *
   * The value is epoch milliseconds as the backend sends it and an ISO string once the form has
   * written it back, whatever the model's type says; everything it is handed to reads both.
   */
  protected readonly followUpSummary = computed<FollowUpSummary | undefined>(() => {
    const followUpDate = this.facade.message()?.followUpDate;
    const date = this.formatter.formatDateOnly(followUpDate);
    if (!date) {
      return undefined;
    }
    return {
      date,
      relative: this.daysAway(followUpDate),
      overdue: this.formatter.isOverdue(followUpDate),
    };
  });

  /**
   * How many calendar days away the follow-up day is, in the words of the active language:
   * "in 43 days", "tomorrow", "today", "3 days ago". Both days are read in the domain's zone, and
   * without a zone there is no day to count from, so the text is left out rather than guessed.
   *
   * The count is as of the last render: it is taken when the message or the language changes, not
   * kept running, so a form left open past midnight shows the day before's count until then.
   */
  private daysAway(followUpDate: string | number | undefined): string {
    const timeZone = this.localeFormat.sessionTimeZone();
    if (!timeZone) {
      return '';
    }
    const days = calendarDaysBetweenInZone(new Date(), followUpDate, timeZone);
    if (days === undefined) {
      return '';
    }
    return new Intl.RelativeTimeFormat(this.language.activeLocale() || undefined, {
      numeric: 'auto',
    }).format(days, 'day');
  }
}
