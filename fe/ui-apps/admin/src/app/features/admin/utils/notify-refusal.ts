import type { NotificationService } from '../../../core/notifications/notification.service';
import { refusalReason } from '../../../shared/api/refusal-reason';

/**
 * The error toast of a write that failed: `refusedKey` with the server's sentence as `detail` when
 * the server refused the write and said why, else `plainKey` (a server fault, or no answer at all).
 */
export function notifyRefusal(
  notifications: NotificationService,
  error: unknown,
  refusedKey: string,
  plainKey: string,
): void {
  const detail = refusalReason(error);
  if (detail === undefined) {
    notifications.error(plainKey);
  } else {
    notifications.error(refusedKey, { detail });
  }
}
