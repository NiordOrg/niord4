import { computed, type Signal } from '@angular/core';
import { translateSignal } from '@jsverse/transloco';

import type { OlMapControlTips } from '@niord/map/ol-map';

/**
 * The tips of a map's own buttons in the language of the application, for the `controlTips` input
 * of an `<app-ol-map>` that is not read-only. The map kit cannot translate, and OpenLayers names
 * the buttons in English. Call it where a field is initialised: it needs an injection context.
 */
export function mapControlTips(): Signal<OlMapControlTips> {
  const zoomIn = translateSignal('shared.map.controls.zoomIn');
  const zoomOut = translateSignal('shared.map.controls.zoomOut');
  const attributions = translateSignal('shared.map.controls.attributions');
  return computed(() => ({
    zoomIn: zoomIn(),
    zoomOut: zoomOut(),
    attributions: attributions(),
  }));
}
