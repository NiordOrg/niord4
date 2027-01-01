import { inject, Injectable, signal } from '@angular/core';
import { Subject } from 'rxjs';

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
 */
@Injectable()
export class OpenPeriodRows {
  private readonly discardConfirm = inject(DiscardConfirmService);

  private readonly rows = signal<readonly OpenPeriodRow[]>([]);
  private question: Promise<boolean> | undefined;
  private readonly savedSubject = new Subject<void>();
  /** A row's save was answered: a list that is still being read may lack what was saved. */
  readonly saved$ = this.savedSubject.asObservable();

  add(row: OpenPeriodRow): void {
    this.rows.update((rows) => [...rows, row]);
  }

  remove(row: OpenPeriodRow): void {
    this.rows.update((rows) => rows.filter((r) => r !== row));
  }

  saved(): void {
    this.savedSubject.next();
  }

  areaIds(): ReadonlySet<number> {
    return new Set(this.rows().map((row) => row.areaId));
  }

  anyChanged(): boolean {
    return this.rows().some((row) => row.changed());
  }

  closeAll(): void {
    this.rows().forEach((row) => row.close());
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
