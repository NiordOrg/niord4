import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';

import { APP_CONFIG } from '../config/app-config.token';
import { DictionaryOverridesService } from './dictionary-overrides.service';

function setup() {
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  return {
    service: TestBed.inject(DictionaryOverridesService),
    httpTesting: TestBed.inject(HttpTestingController),
  };
}

describe('DictionaryOverridesService', () => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('fetches web + message entries and returns a flat key→value map for the language', () => {
    const { service, httpTesting } = setup();
    let result: Record<string, string> | undefined;
    service.fetch('en').subscribe((r) => (result = r));

    httpTesting.expectOne('/rest/dictionaries/dictionary/web/entries').flush([
      {
        key: 'menu.action',
        descs: [
          { lang: 'en', value: 'Actions' },
          { lang: 'da', value: 'Handling' },
        ],
      },
    ]);
    httpTesting
      .expectOne('/rest/dictionaries/dictionary/message/entries')
      .flush([{ key: 'msg.type.LOCAL_WARNING', descs: [{ lang: 'en', value: 'Local' }] }]);

    expect(result).toEqual({ 'menu.action': 'Actions', 'msg.type.LOCAL_WARNING': 'Local' });
  });

  it('picks the requested language, falls back to the default and skips empty entries', () => {
    const { service, httpTesting } = setup();
    let result: Record<string, string> | undefined;
    service.fetch('da', 'en').subscribe((r) => (result = r));

    httpTesting.expectOne('/rest/dictionaries/dictionary/web/entries').flush([
      {
        key: 'a',
        descs: [
          { lang: 'en', value: 'A' },
          { lang: 'da', value: 'A-da' },
        ],
      },
      { key: 'b', descs: [{ lang: 'en', value: 'B' }] }, // no da desc → the default language's
      { key: 'c', descs: [{ lang: 'da', value: '' }] }, // blank da value → skipped
    ]);
    httpTesting.expectOne('/rest/dictionaries/dictionary/message/entries').flush([]);

    expect(result).toEqual({ a: 'A-da', b: 'B' });
  });

  it('an unchanged system-added row yields no override, in the requested or the default language', () => {
    const { service, httpTesting } = setup();
    let result: Record<string, string> | undefined;
    service.fetch('da', 'en').subscribe((r) => (result = r));

    httpTesting.expectOne('/rest/dictionaries/dictionary/web/entries').flush([
      // asAdded in the requested language → the app's own text stands.
      { key: 'a', descs: [{ lang: 'da', value: 'A-da', asAdded: true }] },
      // No Danish row: the default-language fallback is asAdded → none either.
      { key: 'b', descs: [{ lang: 'en', value: 'B', asAdded: true }] },
      // asAdded Danish beside an edited English row: no fall-through to English.
      {
        key: 'c',
        descs: [
          { lang: 'en', value: 'C edited' },
          { lang: 'da', value: 'C-da', asAdded: true },
        ],
      },
    ]);
    httpTesting.expectOne('/rest/dictionaries/dictionary/message/entries').flush([]);

    expect(result).toEqual({});
  });

  it('a row without the flag (an older backend) or with asAdded false still overrides', () => {
    const { service, httpTesting } = setup();
    let result: Record<string, string> | undefined;
    service.fetch('en').subscribe((r) => (result = r));

    httpTesting.expectOne('/rest/dictionaries/dictionary/web/entries').flush([
      { key: 'a', descs: [{ lang: 'en', value: 'A' }] },
      { key: 'b', descs: [{ lang: 'en', value: 'B', asAdded: false }] },
      { key: 'c', descs: [{ lang: 'en', value: 'C', asAdded: null }] },
    ]);
    httpTesting.expectOne('/rest/dictionaries/dictionary/message/entries').flush([]);

    expect(result).toEqual({ a: 'A', b: 'B', c: 'C' });
  });

  it('an edited row keeps overriding beside an asAdded row of another key', () => {
    const { service, httpTesting } = setup();
    let result: Record<string, string> | undefined;
    service.fetch('en').subscribe((r) => (result = r));

    httpTesting.expectOne('/rest/dictionaries/dictionary/web/entries').flush([
      { key: 'menu.action', descs: [{ lang: 'en', value: 'Actions', asAdded: true }] },
      { key: 'menu.close', descs: [{ lang: 'en', value: 'Shut' }] },
    ]);
    httpTesting
      .expectOne('/rest/dictionaries/dictionary/message/entries')
      .flush([{ key: 'msg.status.DRAFT', descs: [{ lang: 'en', value: 'Draft', asAdded: true }] }]);

    expect(result).toEqual({ 'menu.close': 'Shut' });
  });

  it('a single dictionary failing does not lose the other', () => {
    const { service, httpTesting } = setup();
    let result: Record<string, string> | undefined;
    service.fetch('en').subscribe((r) => (result = r));

    httpTesting
      .expectOne('/rest/dictionaries/dictionary/web/entries')
      .error(new ProgressEvent('error'), { status: 503, statusText: 'Service Unavailable' });
    httpTesting
      .expectOne('/rest/dictionaries/dictionary/message/entries')
      .flush([{ key: 'msg.status.DRAFT', descs: [{ lang: 'en', value: 'Draft' }] }]);

    expect(result).toEqual({ 'msg.status.DRAFT': 'Draft' });
  });

  describe('for a content language', () => {
    function fetchFrench(dictionaries: Record<'template' | 'web' | 'message', unknown[]>) {
      const { service, httpTesting } = setup();
      let result: Record<string, string> | undefined;
      service.fetchForContentLanguage('fr', 'da').subscribe((r) => (result = r));
      for (const [name, entries] of Object.entries(dictionaries)) {
        httpTesting.expectOne(`/rest/dictionaries/dictionary/${name}/entries`).flush(entries);
      }
      return result;
    }
    const added = (lang: string, value: string) => ({ lang, value, asAdded: true });
    const edited = (lang: string, value: string) => ({ lang, value });

    it('takes a value in the language also while it is as start-up added it', () => {
      expect(
        fetchFrench({
          template: [{ key: 'a', descs: [added('da', 'A-da'), added('fr', 'A-fr')] }],
          web: [{ key: 'b', descs: [added('da', 'B-da'), added('fr', 'B-fr')] }],
          message: [{ key: 'c', descs: [added('da', 'C-da'), edited('fr', 'C-fr')] }],
        }),
      ).toEqual({ a: 'A-fr', b: 'B-fr', c: 'C-fr' });
    });

    it("takes another language only from an edited row of the pages' dictionaries", () => {
      expect(
        fetchFrench({
          template: [{ key: 'a', descs: [edited('da', 'A-da')] }],
          web: [
            { key: 'b', descs: [added('da', 'B-da')] },
            { key: 'c', descs: [edited('da', 'C-da'), { lang: 'fr', value: ' ' }] },
          ],
          message: [],
        }),
      ).toEqual({ c: 'C-da' });
    });

    it('puts an edited value before an added one, and either before another language', () => {
      expect(
        fetchFrench({
          template: [
            { key: 'a', descs: [edited('fr', 'edited')] },
            { key: 'b', descs: [added('fr', 'added')] },
          ],
          web: [
            { key: 'a', descs: [added('fr', 'added')] },
            { key: 'b', descs: [edited('da', 'dansk')] },
          ],
          message: [],
        }),
      ).toEqual({ a: 'edited', b: 'added' });
    });
  });
});
