import { inject, Injectable } from '@angular/core';
import { TranslocoService } from '@jsverse/transloco';

import { NotificationService } from '../../../core/notifications/notification.service';
import { refusalReason } from '../../../shared/api/refusal-reason';
import { notifyRefusal } from '../utils/notify-refusal';

/**
 * Tells that a write made in an editor failed, as `notifyRefusal` does. The answer may come when the
 * editor shows another entry, or is closed; the notice then names the entry it is about, so that it
 * is not read as one about the entry on the screen.
 */
@Injectable({ providedIn: 'root' })
export class RefusalNoticeService {
  private readonly notifications = inject(NotificationService);
  private readonly transloco = inject(TranslocoService);

  /** `entry` is the name of the entry, given only when it is no longer the one on the screen. */
  tell(error: unknown, refusedKey: string, plainKey: string, entry: string | undefined): void {
    if (!entry?.trim()) {
      notifyRefusal(this.notifications, error, refusedKey, plainKey);
      return;
    }
    const detail = refusalReason(error);
    this.notifications.error('admin.shell.aboutEntry', {
      entry,
      notice:
        detail === undefined
          ? this.transloco.translate(plainKey)
          : this.transloco.translate(refusedKey, { detail }),
    });
  }
}
