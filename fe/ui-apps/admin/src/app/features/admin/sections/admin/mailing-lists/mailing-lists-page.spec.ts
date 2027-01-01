import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { TicketedDownloadService } from '../../../../../core/auth/services/ticketed-download.service';
import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { provideFakeAuthFacade } from '../../../../../shared/testing/fake-auth';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import { expectPageKeepsTheOpenEntry } from '../../../../../shared/testing/late-save-testing';
import { JsonImportDialog } from '../../../components/json-import-dialog/json-import-dialog';
import { MailingListsPage } from './mailing-lists-page';
import type { MailingList } from './mailing-list.model';
import { MailingListEditor } from './mailing-list-editor';

interface PageInternals {
  search: () => string;
  filtered: () => readonly MailingList[];
  onSearch: (value: string) => void;
  canManage: () => boolean;
  addMailingList: () => void;
  editMailingList: (list: MailingList) => void;
  copyMailingList: (list: MailingList) => void;
  editorModel: () => { mode: string; mailingList: MailingList } | undefined;
  cogItems: () => { label: string; command: () => void }[];
}

function setup(opts: { sysadmin?: boolean } = {}) {
  const openTicketed = vi.fn();
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      provideFakeAuthFacade({
        isAuthenticated: true,
        admin: true,
        sysadmin: opts.sysadmin ?? false,
      }),
      {
        provide: NotificationService,
        useValue: { success: () => undefined, error: () => undefined },
      },
      { provide: TicketedDownloadService, useValue: { openTicketed } },
    ],
  });
  const fixture = TestBed.createComponent(MailingListsPage);
  fixture.detectChanges();
  return {
    fixture,
    page: fixture.componentInstance as unknown as PageInternals,
    httpTesting: TestBed.inject(HttpTestingController),
    openTicketed,
  };
}

const row = (id: string, extras: Partial<MailingList> = {}): MailingList => ({
  mailingListId: id,
  active: true,
  descs: [{ lang: 'en', name: id, description: '' }],
  ...extras,
});

describe('MailingListsPage', () => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('filters over the current-language name and description, case-insensitive', () => {
    const { fixture, page, httpTesting } = setup();
    httpTesting
      .expectOne('/rest/mailing-lists/search?lang=en')
      .flush([
        row('nm', { descs: [{ lang: 'en', name: 'Navwarn', description: 'coastal' }] }),
        row('firing', { descs: [{ lang: 'en', name: 'Firing', description: 'ranges' }] }),
      ]);
    page.onSearch('COAST');
    fixture.detectChanges();
    expect(page.filtered().map((l) => l.mailingListId)).toEqual(['nm']);
  });

  it('exposes create/export/import affordances only to sysadmin (canManage)', () => {
    const admin = setup({ sysadmin: false });
    admin.httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([]);
    expect(admin.page.canManage()).toBe(false);
    TestBed.resetTestingModule();

    const sys = setup({ sysadmin: true });
    sys.httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([]);
    expect(sys.page.canManage()).toBe(true);
    expect(sys.page.cogItems()).toHaveLength(2);
  });

  describe('a list whose triggers have no mail body or no status', () => {
    afterEach(() =>
      document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren()),
    );

    const triggers = [
      ['no mail body', { type: 'STATUS_CHANGE', descs: [], statusChanges: ['PUBLISHED'] }],
      ['no status', { type: 'STATUS_CHANGE', descs: [], scriptResourcePaths: ['a.ftl'] }],
    ] as const;

    for (const [name, trigger] of triggers) {
      for (const action of ['editMailingList', 'copyMailingList'] as const) {
        it(`${action} opens a list with ${name}`, () => {
          const { fixture, page, httpTesting } = setup({ sysadmin: true });
          httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([row('nm')]);

          page[action](row('nm'));
          httpTesting
            .expectOne('/rest/mailing-lists/mailing-list/nm')
            .flush({ ...row('nm'), triggers: [trigger] });
          fixture.detectChanges();

          const id = document.querySelector<HTMLInputElement>('#mailing-list-id');
          expect(id?.value).toBe(action === 'editMailingList' ? 'nm' : '');
          expect(document.querySelectorAll('app-trigger-card')).toHaveLength(1);
        });
      }
    }
  });

  describe('an answer that arrives after the editor was asked for something else', () => {
    const detailsUrl = (id: string) => `/rest/mailing-lists/mailing-list/${id}`;

    for (const first of ['editMailingList', 'copyMailingList'] as const) {
      it(`${first} on one list, then New: the new list's form stays`, () => {
        const { page, httpTesting } = setup({ sysadmin: true });
        httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([row('a')]);

        page[first](row('a'));
        const late = httpTesting.expectOne(detailsUrl('a'));
        page.addMailingList();
        const opened = page.editorModel();
        if (!late.cancelled) {
          late.flush(row('a'));
        }

        expect(opened).toMatchObject({ mode: 'add', mailingList: { mailingListId: '' } });
        expect(page.editorModel()).toBe(opened);
      });

      it(`${first} on one list, then edit on another: the list clicked last stays`, () => {
        const { page, httpTesting } = setup({ sysadmin: true });
        httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([row('a'), row('b')]);

        page[first](row('a'));
        const late = httpTesting.expectOne(detailsUrl('a'));
        page.editMailingList(row('b'));
        httpTesting.expectOne(detailsUrl('b')).flush(row('b'));
        if (!late.cancelled) {
          late.flush(row('a'));
        }

        expect(page.editorModel()).toMatchObject({
          mode: 'edit',
          mailingList: { mailingListId: 'b' },
        });
      });
    }

    it('edit on one list, then copy of another: the copy stays', () => {
      const { page, httpTesting } = setup({ sysadmin: true });
      httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([row('a'), row('b')]);

      page.editMailingList(row('a'));
      const late = httpTesting.expectOne(detailsUrl('a'));
      page.copyMailingList(row('b'));
      httpTesting.expectOne(detailsUrl('b')).flush(row('b'));
      if (!late.cancelled) {
        late.flush(row('a'));
      }

      expect(page.editorModel()).toMatchObject({
        mode: 'add',
        mailingList: { mailingListId: '', descs: [{ name: 'b' }] },
      });
    });
  });

  it('addMailingList opens the editor in add mode with a blank, active list', () => {
    const { page, httpTesting } = setup({ sysadmin: true });
    httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([]);
    page.addMailingList();
    const model = page.editorModel();
    expect(model?.mode).toBe('add');
    expect(model?.mailingList).toMatchObject({ mailingListId: '', active: true });
  });

  it('Export requests a sysadmin-role ticketed download', () => {
    const { page, httpTesting, openTicketed } = setup({ sysadmin: true });
    httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([]);
    page.cogItems()[0].command();
    expect(openTicketed).toHaveBeenCalledWith('/rest/mailing-lists/export', 'sysadmin');
  });

  it('the import links to its job page', () => {
    const { fixture, httpTesting } = setup({ sysadmin: true });
    httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([]);
    const dialog = fixture.debugElement.query(By.directive(JsonImportDialog))
      .componentInstance as JsonImportDialog;
    expect(dialog.jobLink()).toBe('/sysadmin/batch/mailing-list-import');
  });

  it('a save of an entry opened before keeps the open one', () => {
    const { fixture, httpTesting } = setup();
    httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([]);
    expectPageKeepsTheOpenEntry(fixture, MailingListEditor);
  });
});
