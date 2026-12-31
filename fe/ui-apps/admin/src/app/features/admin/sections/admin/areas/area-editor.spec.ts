import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { CUSTOM_ELEMENTS_SCHEMA, type Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { FormField } from '@angular/forms/signals';
import { TranslocoPipe } from '@jsverse/transloco';
import { afterEach, describe, expect, it } from 'vitest';

import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { DomainFacade } from '../../../../../core/domain/facades/domain.facade';
import { LanguageService } from '../../../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import { expectLateSaveKeepsToItsEntry } from '../../../../../shared/testing/late-save-testing';
import type { AdminArea } from '../../../services/api/areas-admin-api.service';
import { LengthCounter } from '../../../../../shared/forms/length-counter/length-counter';
import { LocalizedTextInput } from '../../../components/localized-text-input/localized-text-input';
import { RequiredNameHint } from '../../../components/required-name-hint/required-name-hint';
import { AreaEditor, type AreaEditorModel } from './area-editor';

interface EditorInternals {
  form: AreaEditor['form'];
  setName: (lang: string, value: string) => void;
  save: () => void;
  saveDisabled: () => boolean;
}

/**
 * The template is left out, since the save path is under test and the template renders heavy parts;
 * `rendered` keeps it, with only the named imports made real.
 */
function setup(rendered?: { imports: Type<unknown>[]; languages: string[] }) {
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      { provide: DomainFacade, useValue: { mapDefaults: () => ({}) } as unknown as DomainFacade },
      {
        provide: LanguageService,
        useValue: {
          modelLanguages: (rendered?.languages ?? ['en']).map((value) => ({ value, label: value })),
          defaultLanguage: 'en',
        },
      },
      {
        provide: NotificationService,
        useValue: { success: () => undefined, error: () => undefined },
      },
    ],
  });
  TestBed.overrideComponent(AreaEditor, {
    set: rendered
      ? { imports: rendered.imports, schemas: [CUSTOM_ELEMENTS_SCHEMA] }
      : { template: '' },
  });
  const fixture = TestBed.createComponent(AreaEditor);
  const dirty: boolean[] = [];
  fixture.componentInstance.dirtyChange.subscribe((value) => dirty.push(value));
  const open = (model: AreaEditorModel): void => {
    fixture.componentRef.setInput('model', model);
    fixture.detectChanges();
  };
  return {
    open,
    element: fixture.nativeElement as HTMLElement,
    changes: () => fixture.detectChanges(),
    dirty,
    editor: fixture.componentInstance as unknown as EditorInternals,
    httpTesting: TestBed.inject(HttpTestingController),
  };
}

/** An area as `GET /areas/area/{id}` returns it: the record carries its place among its siblings. */
const STORED: AdminArea = {
  id: 7,
  active: true,
  descs: [{ lang: 'en', name: 'North Sea' }],
  parent: { id: 3, active: true, descs: [{ lang: 'en', name: 'Waters' }] },
  siblingSortOrder: 2,
};

describe('AreaEditor', () => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('says that the default language needs a name while only another language has one', () => {
    const { open, editor, element, changes } = setup({
      imports: [FormField, LengthCounter, LocalizedTextInput, RequiredNameHint, TranslocoPipe],
      languages: ['da', 'en'],
    });
    open({ mode: 'add', area: { active: true, descs: [] } });
    expect(element.textContent).not.toContain('admin.hint.nameNeeded');

    editor.setName('da', 'Navn');
    changes();
    expect(editor.saveDisabled()).toBe(true);
    expect(element.textContent).toContain('admin.hint.nameNeeded');

    editor.setName('en', 'Name');
    changes();
    expect(editor.saveDisabled()).toBe(false);
    expect(element.textContent).not.toContain('admin.hint.nameNeeded');
  });

  it('an edit sends no siblingSortOrder, although the record read carries one', () => {
    const { open, editor, httpTesting } = setup();
    open({ mode: 'edit', area: STORED });

    editor.setName('en', 'North Sea, east');
    editor.save();

    const req = httpTesting.expectOne('/rest/areas/area/7');
    expect(req.request.method).toBe('PUT');
    const body = req.request.body as AdminArea;
    expect(body.descs).toEqual([{ lang: 'en', name: 'North Sea, east' }]);
    // The backend keeps the stored order when the body carries none.
    expect('siblingSortOrder' in body).toBe(false);
    req.flush({});
  });

  it('Move up while the editor is open, then Save, sends no order that could undo the move', () => {
    const { open, editor, dirty, httpTesting } = setup();
    open({ mode: 'edit', area: STORED });
    // Pristine: the page enables Move up/down. The move refreshes only the tree, so the editor keeps
    // the model it read (order 2) while the server has given the area a new order.
    expect(dirty.at(-1)).toBe(false);

    editor.setName('en', 'North Sea, renamed after the move');
    editor.save();

    const req = httpTesting.expectOne('/rest/areas/area/7');
    const body = req.request.body as AdminArea;
    expect(body.siblingSortOrder).toBeUndefined();
    expect('siblingSortOrder' in body).toBe(false);
    req.flush({});
  });

  it('an add sends no siblingSortOrder either', () => {
    const { open, editor, httpTesting } = setup();
    open({ mode: 'add', area: { active: true, descs: [], parent: STORED } });

    editor.setName('en', 'Skerries');
    editor.save();

    const req = httpTesting.expectOne('/rest/areas/area/');
    expect(req.request.method).toBe('POST');
    expect('siblingSortOrder' in (req.request.body as AdminArea)).toBe(false);
    req.flush({});
  });

  it('a name longer than its column keeps Save disabled and sends nothing (ERR7)', () => {
    const { open, editor, httpTesting } = setup();
    open({ mode: 'edit', area: STORED });

    editor.setName('en', 'a'.repeat(256));
    expect(editor.saveDisabled()).toBe(true);
    editor.save();
    httpTesting.expectNone('/rest/areas/area/7');

    editor.setName('en', 'a'.repeat(255));
    expect(editor.saveDisabled()).toBe(false);
  });

  describe('the origin of a sorting around a point', () => {
    const RADIAL: AdminArea = {
      ...STORED,
      messageSorting: 'CW',
      originLatitude: 56,
      originLongitude: 11,
    };

    it.each([
      [90, 180, false],
      [-90, -180, false],
      [90.1, 11, true],
      [-95, 11, true],
      [56, 180.5, true],
      [56, -200, true],
    ])('latitude %d and longitude %d: refused %s', (latitude, longitude, refused) => {
      const { open, editor } = setup();
      open({ mode: 'edit', area: RADIAL });

      editor.form.originLatitude().value.set(latitude);
      editor.form.originLongitude().value.set(longitude);
      expect(editor.saveDisabled()).toBe(refused);
    });

    it('a stored origin outside the limits does not hold Save back once it is not used', () => {
      const { open, editor } = setup();
      open({ mode: 'edit', area: { ...RADIAL, originLatitude: 95 } });
      editor.setName('en', 'North Sea, west');
      expect(editor.saveDisabled()).toBe(true);

      editor.form.messageSorting().value.set('NS');
      expect(editor.saveDisabled()).toBe(false);
    });
  });

  it('a late answer to its save is about the entry that was saved', () => {
    const { editor, httpTesting, open } = setup();
    expectLateSaveKeepsToItsEntry(
      { editor, httpTesting, show: open },
      { mode: 'edit', area: { id: 1, active: true, descs: [{ lang: 'en', name: 'Kattegat' }] } },
      'Kattegat',
    );
  });
});
