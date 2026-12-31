import type { Feature as OlFeature } from 'ol';
import type { Coordinate } from 'ol/coordinate';
import type Geometry from 'ol/geom/Geometry';

import { geometryToTree, type TreeNode } from './geometry-tree-model';

/** Matches a per-coordinate name key: `name:<coordIndex>:<lang>`. */
const COORD_NAME_KEY = /^name:(\d+):([a-zA-Z_]+)$/;

export interface CoordNameUpdate {
  readonly type: 'offset' | 'remove';
  /** Inclusive lower bound on the affected coordinate index. */
  readonly fromIndex: number;
  /** Exclusive upper bound; omitted means open-ended. */
  readonly toIndex?: number;
  /** Index shift, for `offset`. */
  readonly offset?: number;
}

interface ParsedCoordName {
  readonly key: string;
  readonly coordIndex: number;
  readonly lang: string;
  readonly value: unknown;
}

/** Reads the per-coordinate name keys (`name:<idx>:<lang>`) currently on a feature. */
export function readCoordNames(feature: OlFeature): ParsedCoordName[] {
  const names: ParsedCoordName[] = [];
  for (const key of feature.getKeys()) {
    const match = COORD_NAME_KEY.exec(key);
    if (match) {
      names.push({ key, coordIndex: Number(match[1]), lang: match[2], value: feature.get(key) });
    }
  }
  return names;
}

/**
 * Re-indexes the per-coordinate name keys after a vertex insert/delete. Each update either
 * removes names in `[fromIndex, toIndex)` or
 * offsets names at/after `fromIndex` (within `toIndex`) by `offset`, so a name like
 * `name:3:en` follows its coordinate as later coordinates shift. The caller supplies
 * disjoint ranges (a delete is a `remove` span followed by an `offset` of the tail).
 */
export function applyCoordNameUpdates(
  feature: OlFeature,
  updates: readonly CoordNameUpdate[],
): void {
  const names = readCoordNames(feature);
  const reinserted: { key: string; value: unknown }[] = [];

  for (const name of names) {
    for (const update of updates) {
      const inRange =
        name.coordIndex >= update.fromIndex &&
        (update.toIndex === undefined || name.coordIndex < update.toIndex);
      if (!inRange) continue;

      if (update.type === 'offset') {
        feature.unset(name.key);
        const newIndex = name.coordIndex + (update.offset ?? 0);
        reinserted.push({ key: `name:${newIndex}:${name.lang}`, value: name.value });
      } else {
        feature.unset(name.key);
      }
    }
  }

  for (const entry of reinserted) {
    feature.set(entry.key, entry.value);
  }
}

/** The corners of one line or one ring of an area (without its closing position). */
export interface CornerList {
  /** The coordinate index of the first corner, by which the names are keyed. */
  readonly coordIndex: number;
  readonly corners: readonly Coordinate[];
}

/** The corners of a geometry, one list for each of its lines and rings, in index order. */
export function readCornerLists(geometry: Geometry): CornerList[] {
  const lists: CornerList[] = [];
  const collect = (node: TreeNode): void => {
    const corners = node.children.flatMap((child) => (child.coordinate ? [child.coordinate] : []));
    if (corners.length > 0) lists.push({ coordIndex: node.coordIndex, corners });
    else node.children.forEach(collect);
  };
  collect(geometryToTree(geometry));
  return lists;
}

/**
 * Lets the names follow their corners after one edit on the map, where OpenLayers changes the
 * geometry and does not say which corner it added or deleted. `before` and `after` are the corners
 * on each side of that edit, in which no corner may also have moved: the first corner that differs
 * is then the one added or deleted.
 */
export function followCornerEdit(
  feature: OlFeature,
  before: readonly CornerList[],
  after: readonly CornerList[],
): void {
  // The last list first, so that the indexes of the lists still to come hold.
  for (let i = before.length - 1; i >= 0; i--) {
    const { coordIndex, corners } = before[i];
    const now = after[i]?.corners ?? [];
    const added = now.length - corners.length;
    if (added === 0) continue;

    const shorter = Math.min(corners.length, now.length);
    let same = 0;
    while (same < shorter && isSamePlace(corners[same], now[same])) same++;
    const from = coordIndex + same;
    applyCoordNameUpdates(
      feature,
      added > 0
        ? [{ type: 'offset', fromIndex: from, offset: added }]
        : [
            { type: 'remove', fromIndex: from, toIndex: from - added },
            { type: 'offset', fromIndex: from - added, offset: added },
          ],
    );
  }
}

function isSamePlace(a: Coordinate, b: Coordinate): boolean {
  return a[0] === b[0] && a[1] === b[1];
}
