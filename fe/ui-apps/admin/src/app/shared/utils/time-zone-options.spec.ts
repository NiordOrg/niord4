import { afterEach, describe, expect, it, vi } from 'vitest';

import { timeZoneOptions } from './time-zone-options';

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

  it('adds no blank entry for a blank stored value', () => {
    expect(timeZoneOptions('')).not.toContain('');
    expect(timeZoneOptions(undefined)).not.toContain('');
  });
});
