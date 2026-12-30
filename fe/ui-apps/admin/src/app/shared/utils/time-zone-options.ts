/**
 * The time zones a picker offers: the browser's own list, with `UTC` first where that list leaves it
 * out (Chromium's does), and a stored zone the list lacks (an alias or a deprecated id) before
 * everything, so it still displays and survives an untouched save. A blank stored value adds
 * nothing: blank renders empty and cannot be picked.
 */
export function timeZoneOptions(stored: string | undefined): readonly string[] {
  const listed = Intl.supportedValuesOf('timeZone');
  const zones = listed.includes('UTC') ? listed : ['UTC', ...listed];
  return stored && !zones.includes(stored) ? [stored, ...zones] : zones;
}
