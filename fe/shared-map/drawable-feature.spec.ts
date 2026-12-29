import { describe, expect, it } from 'vitest';

import { withoutShapeProperty } from './drawable-feature';

describe('withoutShapeProperty', () => {
  it('leaves out a property named like the shape, and leaves the feature given as it was', () => {
    const feature = {
      type: 'Feature',
      geometry: { type: 'Point', coordinates: [12, 55] },
      properties: { geometry: 'x', 'name:en': 'Buoy' },
    };

    expect(withoutShapeProperty(feature)).toEqual({
      type: 'Feature',
      geometry: { type: 'Point', coordinates: [12, 55] },
      properties: { 'name:en': 'Buoy' },
    });
    expect(feature.properties.geometry).toBe('x');
  });

  it('gives back any other feature itself', () => {
    for (const properties of [{ 'name:en': 'Buoy' }, {}, null, undefined]) {
      const feature = { type: 'Feature', geometry: null, properties };
      expect(withoutShapeProperty(feature)).toBe(feature);
    }
    expect(withoutShapeProperty(null)).toBeNull();
  });
});
