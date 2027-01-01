import { afterEach, describe, expect, it, vi } from 'vitest';

import { RENAMED_ZONES, timeZoneOptions } from './time-zone-options';

/** The browser's own list, as each test sets it. */
function browserLists(zones: string[]): void {
  vi.spyOn(Intl, 'supportedValuesOf').mockReturnValue(zones);
}

describe('timeZoneOptions', () => {
  afterEach(() => vi.restoreAllMocks());

  it('offers UTC first and then the list of the browser, which leaves UTC out', () => {
    browserLists(['Asia/Tokyo', 'Europe/Copenhagen']);
    expect(timeZoneOptions(undefined)).toEqual(['UTC', 'Asia/Tokyo', 'Europe/Copenhagen']);
  });

  it('offers UTC once where the list of the browser has it', () => {
    browserLists(['Asia/Tokyo', 'UTC']);
    expect(timeZoneOptions('UTC')).toEqual(['Asia/Tokyo', 'UTC']);
  });

  it('puts a stored zone the list lacks (an alias, a deprecated id) before everything', () => {
    browserLists(['Asia/Tokyo']);
    expect(timeZoneOptions('Custom/Legacy_Zone')).toEqual([
      'Custom/Legacy_Zone',
      'UTC',
      'Asia/Tokyo',
    ]);
  });

  it('does not offer a stored zone twice', () => {
    browserLists(['Asia/Tokyo']);
    expect(timeZoneOptions('Asia/Tokyo')).toEqual(['UTC', 'Asia/Tokyo']);
    expect(timeZoneOptions('UTC')).toEqual(['UTC', 'Asia/Tokyo']);
  });

  it('offers a renamed zone under its present name, in its place in the alphabet', () => {
    browserLists(['America/Buenos_Aires', 'America/Bogota', 'Asia/Calcutta', 'Asia/Karachi']);
    expect(timeZoneOptions(undefined)).toEqual([
      'UTC',
      'America/Argentina/Buenos_Aires',
      'America/Bogota',
      'Asia/Karachi',
      'Asia/Kolkata',
    ]);
  });

  it('offers a renamed zone once where the browser lists both names', () => {
    browserLists(['Asia/Calcutta', 'Asia/Kolkata']);
    expect(timeZoneOptions('Asia/Kolkata')).toEqual(['UTC', 'Asia/Kolkata']);
  });

  it('keeps a stored former name, beside the present one', () => {
    browserLists(['Asia/Calcutta', 'Asia/Tokyo']);
    expect(timeZoneOptions('Asia/Calcutta')).toEqual([
      'Asia/Calcutta',
      'UTC',
      'Asia/Kolkata',
      'Asia/Tokyo',
    ]);
  });

  it('gives every present name as a zone this browser can tell the time in', () => {
    const offset = (timeZone: string) =>
      new Intl.DateTimeFormat('en', { timeZone, timeZoneName: 'longOffset' }).format(0);
    for (const [former, present] of Object.entries(RENAMED_ZONES)) {
      expect(offset(present), former).toBe(offset(former));
    }
  });

  it('adds no blank entry for a blank stored value', () => {
    expect(timeZoneOptions('')).not.toContain('');
    expect(timeZoneOptions(undefined)).not.toContain('');
  });
});
