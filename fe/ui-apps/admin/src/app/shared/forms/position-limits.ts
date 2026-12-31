/** Form rules for a typed position in degrees. An empty field breaks neither. */

export function latitudeError(value: number | null): { kind: 'latitude' } | null {
  return value !== null && Math.abs(value) > 90 ? { kind: 'latitude' } : null;
}

export function longitudeError(value: number | null): { kind: 'longitude' } | null {
  return value !== null && Math.abs(value) > 180 ? { kind: 'longitude' } : null;
}
