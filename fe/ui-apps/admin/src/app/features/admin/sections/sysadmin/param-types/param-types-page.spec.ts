import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';
import { describe, expect, it, vi } from 'vitest';

import { TicketedDownloadService } from '../../../../../core/auth/services/ticketed-download.service';
import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { LanguageService } from '../../../../../core/main-shell/services/language.service';
import { LanguageSettingsService } from '../../../../../core/i18n/language-settings.service';
import { ModelLanguageSelection } from '../../../services/model-language-selection';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import { expectPageKeepsTheOpenEntry } from '../../../../../shared/testing/late-save-testing';
import { ParamType } from '../../../services/api/param-types-admin-api.service';
import { JsonImportDialog } from '../../../components/json-import-dialog/json-import-dialog';
import { ParamTypesPage } from './param-types-page';
import { ParamTypeEditor, type ParamTypeEditorModel } from './param-type-editor';

interface PageInternals {
  editorModel: () => ParamTypeEditorModel | undefined;
  editParamType: (paramType: ParamType) => void;
  copyParamType: (paramType: ParamType) => void;
  cogItems: () => { label?: string; command?: () => void }[];
  addParamType: (kind: 'LIST' | 'COMPOSITE') => void;
}

const STANDARD: ParamType = { id: 1, type: 'STANDARD', name: 'text' };
const LIST: ParamType = { id: 2, type: 'LIST', name: 'sea_state', values: [] };
const OTHER: ParamType = { id: 3, type: 'LIST', name: 'wind', values: [] };

function setup(rows: readonly ParamType[] = [STANDARD, LIST]) {
  const openTicketed = vi.fn(() => Promise.resolve());
  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      provideRouter([]),
      provideHttpClient(),
      provideHttpClientTesting(),
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      {
        provide: NotificationService,
        useValue: { error: vi.fn(), success: vi.fn(), info: vi.fn(), warn: vi.fn() },
      },
      { provide: TicketedDownloadService, useValue: { openTicketed } },
    ],
  });
  const uiLanguage = TestBed.inject(LanguageService);
  TestBed.inject(LanguageSettingsService).configure({
    modelLanguages: ['da', 'en', 'kl'],
    defaultLanguage: 'da',
  });
  const fixture = TestBed.createComponent(ParamTypesPage);
  const httpTesting = TestBed.inject(HttpTestingController);
  // The facade loads the list on creation.
  fixture.detectChanges();
  httpTesting
    .match((r) => r.url === '/rest/templates/parameter-types')
    .forEach((r) => r.flush(rows));
  fixture.detectChanges();
  return {
    fixture,
    page: fixture.componentInstance as unknown as PageInternals,
    httpTesting,
    uiLanguage,
    openTicketed,
  };
}

describe('ParamTypesPage', () => {
  describe('an answer that arrives after the editor was asked for something else', () => {
    const detailsUrl = (id: number) => `/rest/templates/parameter-type/${id}`;

    for (const first of ['editParamType', 'copyParamType'] as const) {
      it(`${first} on one type, then New: the new type stays`, () => {
        const { page, httpTesting } = setup([LIST]);

        page[first](LIST);
        const late = httpTesting.expectOne((r) => r.url === detailsUrl(2));
        page.addParamType('COMPOSITE');
        const opened = page.editorModel();
        if (!late.cancelled) {
          late.flush(LIST);
        }

        expect(opened).toMatchObject({ mode: 'add', paramType: { type: 'COMPOSITE' } });
        expect(page.editorModel()).toBe(opened);
      });

      for (const [then, shown] of [
        ['editParamType', { mode: 'edit', paramType: { id: 3, name: 'wind' } }],
        ['copyParamType', { mode: 'add', paramType: { id: undefined, name: undefined } }],
      ] as const) {
        it(`${first} on one type, then ${then} on another: the type clicked last is the only one shown`, () => {
          const { page, httpTesting } = setup([LIST, OTHER]);

          page[first](LIST);
          const late = httpTesting.expectOne((r) => r.url === detailsUrl(2));
          page[then](OTHER);
          const last = httpTesting.expectOne((r) => r.url === detailsUrl(3));
          if (!late.cancelled) {
            late.flush(LIST);
          }
          expect(page.editorModel()).toBeUndefined();

          last.flush(OTHER);
          expect(page.editorModel()).toMatchObject(shown);
        });
      }
    }
  });

  it('Export opens the parameter types with a ticket of the sysadmin role', () => {
    const { page, openTicketed } = setup();

    page.cogItems()[0].command!();

    expect(openTicketed).toHaveBeenCalledExactlyOnceWith(
      '/rest/templates/parameter-types/export',
      'sysadmin',
    );
  });

  it('shows KL values and nested parameter names while the UI and source rows stay unchanged', () => {
    const rows: ParamType[] = [
      {
        id: 2,
        type: 'LIST',
        name: 'sea_state',
        values: [
          {
            key: 'calm',
            descs: [
              { lang: 'en', value: 'English sea' },
              { lang: 'da', value: 'Dansk sø' },
              { lang: 'kl', value: 'Kalaallisut imaq' },
            ],
          },
        ],
      },
      {
        id: 3,
        type: 'COMPOSITE',
        name: 'conditions',
        templateParams: [
          {
            paramId: 'condition',
            type: 'text',
            mandatory: false,
            positionList: false,
            descs: [
              { lang: 'en', name: 'Condition' },
              { lang: 'da', name: 'Tilstand' },
              { lang: 'kl', name: 'Pissuseq' },
            ],
          },
          {
            paramId: 'fallback',
            type: 'text',
            mandatory: false,
            positionList: false,
            descs: [
              { lang: 'en', name: 'English fallback' },
              { lang: 'da', name: 'Dansk reserve' },
            ],
          },
        ],
      },
    ];
    const before = structuredClone(rows);
    const { fixture, httpTesting, uiLanguage, page } = setup(rows);
    expect(fixture.nativeElement.textContent).toContain('English sea');
    fixture.debugElement.injector.get(ModelLanguageSelection).select('kl');
    fixture.detectChanges();
    const text = fixture.nativeElement.textContent;
    expect(text).toContain('Kalaallisut imaq');
    expect(text).toContain('Pissuseq');
    expect(text).toContain('Dansk reserve');
    expect(text).toContain('sea_state');
    const rendered = fixture.nativeElement as HTMLElement;
    expect(
      [...rendered.querySelectorAll('[lang="kl"]')].some((element) =>
        element.textContent?.includes('Kalaallisut imaq'),
      ),
    ).toBe(true);
    expect(
      [...rendered.querySelectorAll('[lang="da"]')].some((element) =>
        element.textContent?.includes('Dansk reserve'),
      ),
    ).toBe(true);
    expect(uiLanguage.selectedLanguage()).toBe('en');
    expect(page.editorModel()).toBeUndefined();
    expect(rows).toEqual(before);
    httpTesting.expectNone('/rest/templates/parameter-types');
    httpTesting.verify();
  });
  it('STANDARD types are read-only — edit is a no-op (no detail fetch, no editor)', () => {
    const { page, httpTesting } = setup();
    page.editParamType(STANDARD);
    expect(page.editorModel()).toBeUndefined();
    // No detail request was made for the STANDARD type.
    expect(httpTesting.match('/rest/templates/parameter-type/1').length).toBe(0);
  });

  it('lists the standard types from code, which have no id, beside database rows', () => {
    // The backend holds the standard types in memory, so they come without an id.
    const text: ParamType = { type: 'STANDARD', name: 'text' };
    const number: ParamType = { type: 'STANDARD', name: 'number' };
    const { fixture, page, httpTesting } = setup([text, number, LIST]);
    const rows = [...(fixture.nativeElement as HTMLElement).querySelectorAll('tbody tr')];
    expect(rows.map((row) => row.querySelector('td')?.textContent?.trim())).toEqual([
      'text',
      'number',
      'sea_state',
    ]);
    const buttonCount = (name: string) =>
      rows
        .find((row) => row.querySelector('td')?.textContent?.trim() === name)!
        .querySelectorAll('button').length;
    expect(buttonCount('text')).toBe(0);
    expect(buttonCount('number')).toBe(0);
    expect(buttonCount('sea_state')).toBe(3);
    page.editParamType(text);
    expect(page.editorModel()).toBeUndefined();
    httpTesting.expectNone((request) => request.url.startsWith('/rest/templates/parameter-type/'));
    httpTesting.verify();
  });

  it('Copy loads detail then clones as new — id and name nulled, add mode', () => {
    const { page, httpTesting } = setup();
    page.copyParamType(LIST);
    httpTesting.expectOne('/rest/templates/parameter-type/2').flush({
      id: 2,
      type: 'LIST',
      name: 'sea_state',
      values: [{ id: 9, key: 'calm', descs: [] }],
    });
    const model = page.editorModel();
    expect(model?.mode).toBe('add');
    expect(model?.paramType.id).toBeUndefined();
    expect(model?.paramType.name).toBeUndefined();
    // The body (values) is preserved on the clone.
    expect(model?.paramType.values?.length).toBe(1);
  });

  it('Edit loads detail into edit mode', () => {
    const { page, httpTesting } = setup();
    page.editParamType(LIST);
    httpTesting
      .expectOne('/rest/templates/parameter-type/2')
      .flush({ id: 2, type: 'LIST', name: 'sea_state', values: [] });
    const model = page.editorModel();
    expect(model?.mode).toBe('edit');
    expect(model?.paramType.id).toBe(2);
  });

  it('the import links to its job page', () => {
    const { fixture } = setup();
    const dialog = fixture.debugElement.query(By.directive(JsonImportDialog))
      .componentInstance as JsonImportDialog;
    expect(dialog.jobLink()).toBe('/sysadmin/batch/param-type-import');
  });

  it('a save of an entry opened before keeps the open one', () => {
    const { fixture } = setup();
    expectPageKeepsTheOpenEntry(fixture, ParamTypeEditor);
  });
});
