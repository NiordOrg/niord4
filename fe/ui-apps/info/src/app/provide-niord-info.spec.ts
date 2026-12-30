import { TestBed } from '@angular/core/testing';
import { TRANSLOCO_TRANSPILER } from '@jsverse/transloco';
import { SinglePassTranspiler } from './i18n/single-pass-transpiler';
import { provideNiordInfo } from './provide-niord-info';
import { NIORD_INFO_CONFIG } from './niord-info.config';
import { TEST_CONFIG } from './testing/test-config';

describe('provideNiordInfo()', () => {
  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideNiordInfo(TEST_CONFIG)],
    });
  });

  it('should provide NIORD_INFO_CONFIG token', () => {
    const config = TestBed.inject(NIORD_INFO_CONFIG);
    expect(config).toBeDefined();
  });

  it('should expose config values', () => {
    const config = TestBed.inject(NIORD_INFO_CONFIG);
    expect(config.languages).toEqual(TEST_CONFIG.languages);
    expect(config.timeZone).toBe(TEST_CONFIG.timeZone);
  });

  it('should put values into the texts with the single-pass transpiler', () => {
    expect(TestBed.inject(TRANSLOCO_TRANSPILER)).toBeInstanceOf(SinglePassTranspiler);
  });

  it('should pass config through without mutation', () => {
    const config = TestBed.inject(NIORD_INFO_CONFIG);
    expect(config).toBe(TEST_CONFIG);
  });
});
