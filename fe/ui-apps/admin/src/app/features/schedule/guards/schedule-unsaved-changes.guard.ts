import type { CanDeactivateFn } from '@angular/router';

import type { ScheduleView } from '../schedule-view';

/**
 * Asks before the schedule page is left, by a link or the browser's Back, while a row holds firing
 * periods that are not saved. A reload or tab close is the page's own `beforeunload` binding.
 */
export const scheduleUnsavedChangesGuard: CanDeactivateFn<ScheduleView> = (view) => view.mayLeave();
