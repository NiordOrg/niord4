import { coordinatesEqual } from '../../../../shared/utils/geometry-equals';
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

/**
 * Whether two rows lie at the same place. The position editor gives a position nobody touched back
 * with noise in its last decimals, so the coordinates are not compared to the last digit.
 */
export function samePlace(a: PositionRow | undefined, b: PositionRow | undefined): boolean {
  return coordinatesEqual(coordinatesOf(a), coordinatesOf(b));
}

/** The `[lon, lat]` pairs of a row, feature by feature. */
function coordinatesOf(row: PositionRow | undefined): number[][][] {
  const features = (row?.['geometry'] ?? []) as readonly {
    readonly coordinates: readonly { readonly coordinates: number[] }[];
  }[];
  return features.map((feature) => feature.coordinates.map((point) => point.coordinates));
}

/**
 * The `rows` with what was typed for them in `existing`. A value follows its position by place, not
 * by number: by the number alone, the values of a deleted position would pass to the next one. Only
 * when there are as many positions as before does a position at a new place keep the values of the
 * one with its number, if no other position took them: it is that position, moved.
 */
export function carryPositionValues(
  rows: readonly PositionRow[],
  existing: readonly PositionRow[],
): PositionRow[] {
  const unused = new Set(existing);
  const take = (known: PositionRow | undefined): PositionRow | undefined => {
    if (known) {
      unused.delete(known);
    }
    return known;
  };
  const ownNumber = rows.map((row, i) =>
    existing[i] && samePlace(row, existing[i]) ? take(existing[i]) : undefined,
  );
  const ownPlace = rows.map(
    (row, i) => ownNumber[i] ?? take([...unused].find((known) => samePlace(row, known))),
  );
  return rows.map((row, i) => {
    const moved =
      rows.length === existing.length && unused.has(existing[i]) ? existing[i] : undefined;
    return { ...(ownPlace[i] ?? moved), ...row };
  });
}
