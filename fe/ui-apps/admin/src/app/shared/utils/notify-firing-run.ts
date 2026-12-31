import type { NotificationService } from '../../core/notifications/notification.service';
import { type FiringRunResult, firingRunFailures } from '../models/firing-run-result.model';

/**
 * Tells what a finished firing-exercise run did: the page's own success text when there is nothing
 * to add, otherwise a warning with the number of failed changes, one with the number of periods no
 * exercise is made for (their area has no published firing area message), or both.
 */
export function notifyFiringRun(
  notifications: Pick<NotificationService, 'success' | 'warn'>,
  result: FiringRunResult | null,
  successKey: string,
): void {
  const failed = firingRunFailures(result);
  const withoutMessage = result?.periodsWithoutMessage ?? 0;
  if (failed === 0 && withoutMessage === 0) {
    notifications.success(successKey);
    return;
  }
  if (failed > 0) {
    notifications.warn(
      failed === 1
        ? 'schedule.toast.exercisesPartlyFailedOne'
        : 'schedule.toast.exercisesPartlyFailed',
      { count: failed },
    );
  }
  if (withoutMessage > 0) {
    notifications.warn(
      withoutMessage === 1
        ? 'schedule.toast.periodsWithoutMessageOne'
        : 'schedule.toast.periodsWithoutMessage',
      { count: withoutMessage },
    );
  }
}
