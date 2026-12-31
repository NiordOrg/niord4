import { Feature } from 'ol';
import { GeometryCollection, LineString, Point, Polygon } from 'ol/geom';
import { describe, expect, it } from 'vitest';

import { applyCoordNameUpdates, followCornerEdit, readCornerLists } from './coord-names';

function featureWithNames(names: Record<string, string>): Feature {
  const feature = new Feature(new Point([0, 0]));
  for (const [key, value] of Object.entries(names)) {
    feature.set(key, value);
  }
  return feature;
}

describe('coord-names applyCoordNameUpdates', () => {
  it('offsets names at/after an insertion point by +1', () => {
    const feature = featureWithNames({ 'name:0:en': 'A', 'name:1:en': 'B', 'name:2:en': 'C' });
    // Insert a vertex after index 0 → every name at index ≥ 1 shifts up.
    applyCoordNameUpdates(feature, [{ type: 'offset', fromIndex: 1, offset: 1 }]);
    expect(feature.get('name:0:en')).toBe('A');
    expect(feature.get('name:1:en')).toBeUndefined();
    expect(feature.get('name:2:en')).toBe('B');
    expect(feature.get('name:3:en')).toBe('C');
  });

  it('removes the deleted index and shifts the tail down (delete)', () => {
    const feature = featureWithNames({ 'name:0:en': 'A', 'name:1:en': 'B', 'name:2:en': 'C' });
    // Delete vertex at index 1: remove [1,2), then offset [2,∞) by -1.
    applyCoordNameUpdates(feature, [
      { type: 'remove', fromIndex: 1, toIndex: 2 },
      { type: 'offset', fromIndex: 2, offset: -1 },
    ]);
    expect(feature.get('name:0:en')).toBe('A');
    expect(feature.get('name:1:en')).toBe('C');
    expect(feature.get('name:2:en')).toBeUndefined();
  });

  it('shifts all languages of a coordinate together', () => {
    const feature = featureWithNames({ 'name:1:en': 'B', 'name:1:da': 'Bda' });
    applyCoordNameUpdates(feature, [{ type: 'offset', fromIndex: 1, offset: 1 }]);
    expect(feature.get('name:2:en')).toBe('B');
    expect(feature.get('name:2:da')).toBe('Bda');
    expect(feature.get('name:1:en')).toBeUndefined();
  });

  it('leaves names before the change point untouched', () => {
    const feature = featureWithNames({ 'name:0:en': 'keep' });
    applyCoordNameUpdates(feature, [{ type: 'offset', fromIndex: 5, offset: 1 }]);
    expect(feature.get('name:0:en')).toBe('keep');
  });
});

describe('coord-names readCornerLists', () => {
  it('lists the corners of each line and ring, and starts each list at its own index', () => {
    const ring = (at: number) => [
      [at, 0],
      [at + 1, 0],
      [at + 1, 1],
      [at, 0],
    ];
    const lists = readCornerLists(
      new GeometryCollection([
        new Point([9, 9]),
        new Polygon([ring(0), ring(5)]),
        new LineString([
          [2, 2],
          [3, 3],
        ]),
      ]),
    );

    // A ring's closing position takes an index and is no corner.
    expect(lists.map((list) => list.coordIndex)).toEqual([0, 1, 5, 9]);
    expect(lists.map((list) => list.corners.length)).toEqual([1, 3, 3, 2]);
  });

  it('is empty for a geometry without positions', () => {
    expect(readCornerLists(new GeometryCollection([]))).toEqual([]);
  });
});

describe('coord-names followCornerEdit', () => {
  const list = (coordIndex: number, ...xs: number[]) => ({
    coordIndex,
    corners: xs.map((x) => [x, 0]),
  });

  it('moves the names of two lists that each got a corner in the same edit', () => {
    const feature = featureWithNames({ 'name:0:en': 'A', 'name:1:en': 'B', 'name:3:en': 'D' });

    followCornerEdit(
      feature,
      [list(0, 0, 10), list(2, 20, 30)],
      [list(0, 0, 5, 10), list(3, 20, 25, 30)],
    );

    expect(feature.get('name:0:en')).toBe('A');
    expect(feature.get('name:2:en')).toBe('B');
    expect(feature.get('name:5:en')).toBe('D');
    expect(feature.get('name:1:en')).toBeUndefined();
    expect(feature.get('name:3:en')).toBeUndefined();
  });

  it('leaves the names alone when a corner has only moved', () => {
    const feature = featureWithNames({ 'name:0:en': 'A', 'name:1:en': 'B' });

    followCornerEdit(feature, [list(0, 0, 10)], [list(0, 3, 10)]);

    expect(feature.get('name:0:en')).toBe('A');
    expect(feature.get('name:1:en')).toBe('B');
  });
});
