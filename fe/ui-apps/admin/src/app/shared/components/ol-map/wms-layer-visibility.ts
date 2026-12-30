import { type Signal, computed } from '@angular/core';

import type { AuthFacade } from '../../../core/auth/facades/auth.facade';
import type { MapConfig } from '../../../core/config/app-config.interface';

/**
 * Returns a Signal that's `true` when the WMS layer should appear in the
 * layer switcher: enabled via deployment config AND — for a protected WMS —
 * the user holds the `user` role in the session domain, which is what the
 * server asks before it hands out a protected tile. Tracks
 * `auth.hasDomainUserRole`, so the checkbox follows a mid-session login and a
 * change of domain without a refresh.
 */
export function wmsLayerVisibility(map: MapConfig | undefined, auth: AuthFacade): Signal<boolean> {
  return computed(() => {
    if (map?.wmsLayerEnabled !== true) return false;
    if (map.wmsProtected === true) return auth.hasDomainUserRole();
    return true;
  });
}
