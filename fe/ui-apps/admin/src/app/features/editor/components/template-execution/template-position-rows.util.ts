import type { MessagePart } from '../../../messages/models/message.model';
import type {
  MessageGeoJsonFeature,
  MessageGeometryService,
} from '../../../messages/services/message-geometry.service';

/** One position of a template part: its geometry and the values of the `positionList` parameters. */
export type PositionRow = Record<string, unknown>;

/**
 * The bare position rows of a template part: one per non-buffer, non-affected feature, the rows a
 * `positionList` parameter repeats over.
 *
 * The backend's FreeMarker position-list templates iterate `geometry` as a SEQUENCE of serialized
 * features (`<#list geomParam.geometry as feature>` → `feature.coordinates`), so raw GeoJSON (a
 * Polygon hash) throws server-side and fails the whole execute preview. Hence a one-feature list
 * whose coordinates are `{coordinates:[lon,lat]}` point objects (interior rings + the ring-closing
 * vertex already dropped by serializeReadableCoordinates).
 */
export function positionRowsOf(
  part: MessagePart | undefined,
  geometry: MessageGeometryService,
): PositionRow[] {
  return (part?.geometry?.features ?? [])
    .filter((feature) => {
      const props = feature.properties ?? {};
      return props['parentFeatureIds'] === undefined && props['restriction'] !== 'affected';
    })
    .map((feature) => ({
      geometry: [
        {
          coordinates: geometry
            .serializeReadableCoordinates(feature as MessageGeoJsonFeature)
            .map((coord) => ({ coordinates: [coord.lonLat[0], coord.lonLat[1]] })),
        },
      ],
    }));
}

/** Whether two rows lie at the same place. */
export function samePlace(a: PositionRow | undefined, b: PositionRow | undefined): boolean {
  return JSON.stringify(a?.['geometry']) === JSON.stringify(b?.['geometry']);
}
