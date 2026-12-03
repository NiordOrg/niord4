import { ComponentFixture, TestBed } from '@angular/core/testing';
import { TranslocoService } from '@jsverse/transloco';
import { AppConfigService } from '../../../core/services/app-config.service';
import {
  getEmptyTranslocoTestingModule,
  getTranslocoTestingModule,
  provideTestNiordConfig,
  TEST_TRANSLATIONS,
} from '../../../testing/test-config';
import { TestDataWatermark } from './test-data-watermark';

const WORDS = 'TEST DATA - NOT FOR NAVIGATION';

function create(
  mode: string,
  translations = getTranslocoTestingModule(),
): ComponentFixture<TestDataWatermark> {
  TestBed.configureTestingModule({
    imports: [TestDataWatermark, translations],
    providers: [provideTestNiordConfig({ executionMode: mode })],
  });
  const fixture = TestBed.createComponent(TestDataWatermark);
  fixture.detectChanges();
  return fixture;
}

function watermarkOf(fixture: ComponentFixture<TestDataWatermark>): HTMLElement | null {
  return (fixture.nativeElement as HTMLElement).querySelector('.watermark');
}

function wordsOf(fixture: ComponentFixture<TestDataWatermark>): string[] {
  return Array.from(
    (fixture.nativeElement as HTMLElement).querySelectorAll('.watermark span'),
    (span) => span.textContent!.trim(),
  );
}

describe('TestDataWatermark', () => {
  it.each(['production', 'PRODUCTION', '', '   '])(
    'draws nothing on a deployment whose mode is %j',
    (mode) => {
      const fixture = create(mode);
      expect(watermarkOf(fixture)).toBeNull();
      expect((fixture.nativeElement as HTMLElement).childElementCount).toBe(0);
    },
  );

  it.each(['test', 'test-p', 'staging', ' Test '])(
    'covers the map on a deployment whose mode is %j',
    (mode) => {
      const fixture = create(mode);
      expect(watermarkOf(fixture)).not.toBeNull();
      expect(wordsOf(fixture).length).toBeGreaterThan(50);
      expect(new Set(wordsOf(fixture))).toEqual(new Set([WORDS]));
    },
  );

  it("follows the backend's decision over the mode", () => {
    const fixture = create('test');
    const appConfig = TestBed.inject(AppConfigService);

    appConfig.applyNonProduction(false);
    fixture.detectChanges();
    expect(watermarkOf(fixture)).toBeNull();

    appConfig.applyExecutionMode('production');
    appConfig.applyNonProduction(true);
    fixture.detectChanges();
    expect(watermarkOf(fixture)).not.toBeNull();
  });

  // A settings answer that arrives after boot went on without it still marks the site.
  it('appears when the decision arrives late, without a reload', () => {
    const fixture = create('production');
    expect(watermarkOf(fixture)).toBeNull();

    const appConfig = TestBed.inject(AppConfigService);
    appConfig.applyExecutionMode('test');
    appConfig.applyNonProduction(true);
    fixture.detectChanges();

    expect(watermarkOf(fixture)).not.toBeNull();
  });

  it('is hidden from a screen reader', () => {
    const fixture = create('test');
    expect(watermarkOf(fixture)!.getAttribute('aria-hidden')).toBe('true');
    expect(watermarkOf(fixture)!.querySelector('a, button, input, [tabindex]')).toBeNull();
  });

  it('speaks the language of the page', () => {
    const fixture = create('test');
    TestBed.inject(TranslocoService).setActiveLang('zz');
    TestBed.tick();
    fixture.detectChanges();

    expect(new Set(wordsOf(fixture))).toEqual(
      new Set([TEST_TRANSLATIONS['zz']['TEST_DATA_WATERMARK']]),
    );
  });

  it('shows the English words, never the key, while the bundle has not arrived', () => {
    const fixture = create('test', getEmptyTranslocoTestingModule());
    expect(new Set(wordsOf(fixture))).toEqual(new Set([WORDS]));

    const transloco = TestBed.inject(TranslocoService);
    transloco.setTranslation(TEST_TRANSLATIONS['zz'], 'en');
    TestBed.tick();
    fixture.detectChanges();
    expect(new Set(wordsOf(fixture))).toEqual(
      new Set([TEST_TRANSLATIONS['zz']['TEST_DATA_WATERMARK']]),
    );
  });

  it('is the bundle words the en pack ships', () => {
    expect(TEST_TRANSLATIONS['en']['TEST_DATA_WATERMARK']).toBe(WORDS);
  });
});
