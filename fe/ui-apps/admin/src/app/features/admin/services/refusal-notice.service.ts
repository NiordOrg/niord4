import { inject, Injectable } from '@angular/core';
import { TranslocoService } from '@jsverse/transloco';

import { NotificationService } from '../../../core/notifications/notification.service';
import { refusalReason } from '../../../shared/api/refusal-reason';

/** A text of the interface: its key, and the values it takes. */
interface NoticeText {
  readonly key: string;
  readonly params?: Record<string, unknown>;
}

/**
 * Tells that a write made in an editor failed, as `notifyRefusal` does. The answer may come when the
 * editor shows another entry, or is closed; the notice then names the entry it is about, so that it
 * is not read as one about the entry on the screen.
 *
 * `entry` is everywhere the name of the entry, given only when it is no longer the one on the screen.
 */
@Injectable({ providedIn: 'root' })
export class RefusalNoticeService {
  private readonly notifications = inject(NotificationService);
  private readonly transloco = inject(TranslocoService);

  tell(error: unknown, refusedKey: string, plainKey: string, entry: string | undefined): void {
    const detail = refusalReason(error);
    this.error(
      detail === undefined ? { key: plainKey } : { key: refusedKey, params: { detail } },
      entry,
    );
  }

  /** The error notice of an editor that has chosen the text itself. */
  error(text: NoticeText, entry: string | undefined): void {
    const { key, params } = this.about(text, entry);
    if (params === undefined) this.notifications.error(key);
    else this.notifications.error(key, params);
  }

  /** There was no answer, so nobody can say whether the write was carried out. */
  unanswered(entry: string | undefined): void {
    const { key, params } = this.about({ key: 'admin.shell.unanswered' }, entry);
    if (params === undefined) this.notifications.warn(key);
    else this.notifications.warn(key, params);
  }

  /** `text`, begun with the name of the entry when one is given. */
  about(text: NoticeText, entry: string | undefined): NoticeText {
    if (!entry?.trim()) return text;
    return {
      key: 'admin.shell.aboutEntry',
      params: { entry, notice: this.transloco.translate(text.key, text.params) },
    };
  }
}
