import { inject, Injectable } from '@angular/core';

import { DiscardConfirmService } from '../../../shared/services/discard-confirm.service';

/** A table row whose firing periods are being edited. */
export interface OpenPeriodRow {
  readonly areaId: number;
  /** True while the row holds something typed that is not saved. */
  changed(): boolean;
  /** Closes the row and gives up what was typed in it. */
  close(): void;
}

/**
 * The rows of the schedule page that are open for editing, provided by the page. Each row editor
 * enters itself while it is open. The search reads it, so a new result of the same day never takes
 * an open row away, and whatever would close the rows (another day, other areas, leaving the page)
 * asks here first.
 *
 * Read when something happens, never by a template, so it holds no signal.
 */
@Injectable()
export class OpenPeriodRows {
  private readonly discardConfirm = inject(DiscardConfirmService);

  private readonly rows = new Set<OpenPeriodRow>();
  private question: Promise<boolean> | undefined;

  add(row: OpenPeriodRow): void {
    this.rows.add(row);
  }

  remove(row: OpenPeriodRow): void {
    this.rows.delete(row);
  }

  areaIds(): ReadonlySet<number> {
    return new Set([...this.rows].map((row) => row.areaId));
  }

  anyChanged(): boolean {
    return [...this.rows].some((row) => row.changed());
  }

  closeAll(): void {
    [...this.rows].forEach((row) => row.close());
  }

  /**
   * The app's "unsaved changes" question. The dialog holds one question at a time, and a second
   * would leave the first without an answer, so asking again while it is open (the browser's Back
   * under the dialog) shares its answer.
   */
  confirmDiscard(): Promise<boolean> {
    this.question ??= this.discardConfirm
      .confirmDiscard()
      .finally(() => (this.question = undefined));
    return this.question;
  }
}
