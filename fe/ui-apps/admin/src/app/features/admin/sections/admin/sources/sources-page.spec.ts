import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { TicketedDownloadService } from '../../../../../core/auth/services/ticketed-download.service';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { provideFakeAuthFacade } from '../../../../../shared/testing/fake-auth';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import {
  expectPageKeepsTheOpenEntry,
  expectRowWaitsForItsSave,
} from '../../../../../shared/testing/late-save-testing';
import { JsonImportDialog } from '../../../components/json-import-dialog/json-import-dialog';
import { SourceEditor, type SourceEditorModel } from './source-editor';
import { SourcesPage } from './sources-page';

interface PageInternals {
  search: () => string;
  filtered: () => readonly { descs: readonly { name: string }[] }[];
  onSearch: (value: string) => void;
  cogItems: () => { label?: string; command?: () => void }[];
  pager: { first: () => number; setFirst: (first: number) => void };
  editorModel: () => SourceEditorModel | undefined;
  addSource: () => void;
  editSource: (source: { id: number }) => void;
}

function setup(auth: { sysadmin?: boolean } = {}) {
  const openTicketed = vi.fn(() => Promise.resolve());
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      provideFakeAuthFacade(auth),
      {
        provide: NotificationService,
        useValue: { success: () => undefined, error: () => undefined },
      },
      { provide: TicketedDownloadService, useValue: { openTicketed } },
    ],
  });
  const fixture = TestBed.createComponent(SourcesPage);
  fixture.detectChanges();
  return {
    fixture,
    page: fixture.componentInstance as unknown as PageInternals,
    httpTesting: TestBed.inject(HttpTestingController),
    openTicketed,
  };
}

const vo = (id: number, name: string | null, abbreviation?: string | null) => ({
  id,
  active: true,
  descs: name === null ? null : [{ lang: 'en', name, abbreviation }],
});

describe('SourcesPage', () => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('filters on name OR abbreviation, case-insensitive, and is crash-safe on missing descs', () => {
    const { fixture, page, httpTesting } = setup();
    httpTesting.expectOne('/rest/sources/all?lang=en').flush([
      vo(1, 'Example Maritime Authority', 'EMA'),
      vo(2, 'Norwegian Authority', 'NA'),
      vo(3, null), // descs: null on the wire — such a row must not crash the filter
    ]);
    fixture.detectChanges();

    page.onSearch('ema');
    expect(page.filtered().length).toBe(1);
    expect(page.filtered()[0].descs[0].name).toBe('Example Maritime Authority');

    page.onSearch('AUTHORITY');
    expect(page.filtered().length).toBe(2); // the descs-less row simply never matches

    page.onSearch('');
    expect(page.filtered().length).toBe(3);
  });

  describe('an answer that arrives after the editor was asked for something else', () => {
    it('edit on one source, then New: the new source stays', () => {
      const { page, httpTesting } = setup();
      httpTesting.expectOne('/rest/sources/all?lang=en').flush([vo(1, 'A')]);

      page.editSource({ id: 1 });
      const late = httpTesting.expectOne('/rest/sources/source/1');
      page.addSource();
      const opened = page.editorModel();
      if (!late.cancelled) {
        late.flush(vo(1, 'A'));
      }

      expect(opened).toMatchObject({ mode: 'add', source: { descs: [] } });
      expect(page.editorModel()).toBe(opened);
    });

    it('edit on one source, then on another: the source clicked last is the only one shown', () => {
      const { page, httpTesting } = setup();
      httpTesting.expectOne('/rest/sources/all?lang=en').flush([vo(1, 'A'), vo(2, 'B')]);

      page.editSource({ id: 1 });
      const late = httpTesting.expectOne('/rest/sources/source/1');
      page.editSource({ id: 2 });
      const last = httpTesting.expectOne('/rest/sources/source/2');
      if (!late.cancelled) {
        late.flush(vo(1, 'A'));
      }
      expect(page.editorModel()).toBeUndefined();

      last.flush(vo(2, 'B'));
      expect(page.editorModel()).toMatchObject({ mode: 'edit', source: { id: 2 } });
    });
  });

  it('Export opens the sources with a ticket of the user role', () => {
    const { page, httpTesting, openTicketed } = setup();
    httpTesting.expectOne('/rest/sources/all?lang=en').flush([]);

    page.cogItems()[0].command!();

    expect(openTicketed).toHaveBeenCalledExactlyOnceWith('/rest/sources/all', 'user');
  });

  it('every filter change resets paging to the first page', () => {
    const { fixture, page, httpTesting } = setup();
    httpTesting
      .expectOne('/rest/sources/all?lang=en')
      .flush(Array.from({ length: 45 }, (_, i) => vo(i, `Source ${i}`)));
    fixture.detectChanges();

    page.pager.setFirst(40);
    expect(page.pager.first()).toBe(40);
    page.onSearch('Source');
    expect(page.pager.first()).toBe(0);
  });

  it('shows the none-yet empty state for an empty catalog and the error banner on failure', () => {
    const { fixture, httpTesting } = setup();
    httpTesting.expectOne('/rest/sources/all?lang=en').flush([]);
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('app-empty-state')).not.toBeNull();
    expect(fixture.nativeElement.querySelector('app-error-banner')).toBeNull();
  });

  it('shows the error banner with retry when the list load fails', () => {
    const { fixture, httpTesting } = setup();
    httpTesting
      .expectOne('/rest/sources/all?lang=en')
      .flush('boom', { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();
    expect(fixture.nativeElement.querySelector('app-error-banner')).not.toBeNull();
  });

  it.each([
    { role: 'an administrator', sysadmin: false, link: undefined },
    { role: 'a system administrator', sysadmin: true, link: '/sysadmin/batch/source-import' },
  ])('the import offers $role the job page: $link', ({ sysadmin, link }) => {
    const { fixture, httpTesting } = setup({ sysadmin });
    httpTesting.expectOne('/rest/sources/all?lang=en').flush([]);
    const dialog = fixture.debugElement.query(By.directive(JsonImportDialog))
      .componentInstance as JsonImportDialog;
    expect(dialog.jobLink()).toBe(link);
  });

  it('a save of an entry opened before keeps the open one', () => {
    const { fixture, httpTesting } = setup();
    httpTesting.expectOne('/rest/sources/all?lang=en').flush([]);
    expectPageKeepsTheOpenEntry(fixture, SourceEditor);
  });

  it('Edit source waits for a save of that source, and then opens what was saved', () => {
    const { fixture, httpTesting } = setup();
    let stored = 'Old name';
    httpTesting.expectOne('/rest/sources/all?lang=en').flush([vo(1, stored)]);
    fixture.detectChanges();
    expectRowWaitsForItsSave({
      fixture,
      httpTesting,
      page: fixture.componentInstance,
      editor: fixture.debugElement.query(By.directive(SourceEditor)).componentInstance,
      editLabel: 'admin.sources.editSource',
      answerOpening: () =>
        httpTesting.match('/rest/sources/source/1').forEach((read) => read.flush(vo(1, stored))),
      answerList: () => {
        stored = 'New name';
        httpTesting.expectOne('/rest/sources/all?lang=en').flush([vo(1, stored)]);
      },
    });
  });
});
