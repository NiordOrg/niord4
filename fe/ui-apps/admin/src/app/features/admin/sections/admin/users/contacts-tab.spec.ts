import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  TestRequest,
  provideHttpClientTesting,
} from '@angular/common/http/testing';
import { Component, type WritableSignal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { afterEach, describe, expect, it } from 'vitest';

import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { KEYCLOAK } from '../../../../../core/auth/services/keycloak.token';
import { LanguageService } from '../../../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { ConfirmService } from '../../../../../shared/services/confirm.service';
import { expectRowWaitsForItsSave } from '../../../../../shared/testing/late-save-testing';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import { ContactEditor, type ContactEditorModel } from './contact-editor';
import { ContactsTab } from './contacts-tab';
import { UsersFacade } from './users.facade';

// jsdom lacks ResizeObserver, which the dialogs' overlays may observe.
const ResizeObserverStub = class {
  observe = (): void => undefined;
  unobserve = (): void => undefined;
  disconnect = (): void => undefined;
} as unknown as typeof ResizeObserver;
globalThis.ResizeObserver ??= ResizeObserverStub;

/** The page provides UsersFacade to both tabs; the host does the same here. */
@Component({
  imports: [ContactsTab],
  providers: [UsersFacade],
  template: `<app-contacts-tab />`,
})
class Host {}

function setup() {
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      { provide: LanguageService, useValue: { selectedLanguage: () => 'en', modelLanguages: [] } },
      { provide: KEYCLOAK, useValue: { authServerUrl: 'https://kc/auth', realm: 'niord' } },
      {
        provide: NotificationService,
        useValue: { success: () => undefined, error: () => undefined },
      },
      { provide: ConfirmService, useValue: { confirmDestructive: () => undefined } },
    ],
  });
  const fixture = TestBed.createComponent(Host);
  fixture.detectChanges();
  const httpTesting = TestBed.inject(HttpTestingController);
  // The host-provided UsersFacade loads the lang-keyed lists catalog.
  httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([]);
  // The tab's first search, with no filter.
  searchFor(httpTesting, undefined).flush({ data: [], size: 0, total: 0 });
  fixture.detectChanges();
  return { fixture, httpTesting };
}

/** The one open contacts search whose `name` param is `name` (none: no filter). */
function searchFor(httpTesting: HttpTestingController, name: string | undefined): TestRequest {
  return httpTesting.expectOne(
    (req) => req.url === '/rest/contacts/search' && (req.params.get('name') ?? undefined) === name,
  );
}

/** Type into the filter and leave the field, which commits the filter at once. */
function commitFilter(fixture: ComponentFixture<Host>, value: string): void {
  const input = fixture.nativeElement.querySelector('app-contacts-tab input') as HTMLInputElement;
  input.value = value;
  input.dispatchEvent(new Event('input'));
  input.dispatchEvent(new Event('blur'));
  fixture.detectChanges();
}

function answer(email: string) {
  return { data: [{ id: email.length, email, name: email }], size: 1, total: 1 };
}

function shownEmails(fixture: ComponentFixture<Host>): string[] {
  return [...fixture.nativeElement.querySelectorAll('tbody tr td:first-child')].map((cell) =>
    (cell as HTMLElement).textContent!.trim(),
  );
}

describe('ContactsTab', () => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('shows the latest filter rows when an older search answers last', () => {
    const { fixture, httpTesting } = setup();

    commitFilter(fixture, 'alpha');
    commitFilter(fixture, 'beta');
    const older = searchFor(httpTesting, 'alpha');
    const newer = searchFor(httpTesting, 'beta');

    newer.flush(answer('beta@example.org'));
    fixture.detectChanges();
    expect(shownEmails(fixture)).toEqual(['beta@example.org']);

    older.flush(answer('alpha@example.org'));
    fixture.detectChanges();
    expect(shownEmails(fixture)).toEqual(['beta@example.org']);
    expect(fixture.nativeElement.querySelector('app-error-banner')).toBeNull();
  });

  it('shows none of an older search rows when it answers before the latest one', () => {
    const { fixture, httpTesting } = setup();

    commitFilter(fixture, 'alpha');
    commitFilter(fixture, 'beta');
    const older = searchFor(httpTesting, 'alpha');
    const newer = searchFor(httpTesting, 'beta');

    older.flush(answer('alpha@example.org'));
    fixture.detectChanges();
    expect(shownEmails(fixture)).toEqual([]);

    newer.flush(answer('beta@example.org'));
    fixture.detectChanges();
    expect(shownEmails(fixture)).toEqual(['beta@example.org']);
  });

  it('an older search that fails after the latest one answered sets no error', () => {
    const { fixture, httpTesting } = setup();

    commitFilter(fixture, 'alpha');
    commitFilter(fixture, 'beta');
    const older = searchFor(httpTesting, 'alpha');
    const newer = searchFor(httpTesting, 'beta');

    newer.flush(answer('beta@example.org'));
    older.flush('boom', { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('app-error-banner')).toBeNull();
    expect(shownEmails(fixture)).toEqual(['beta@example.org']);
  });

  it('the latest search failing still shows the error', () => {
    const { fixture, httpTesting } = setup();

    commitFilter(fixture, 'beta');
    searchFor(httpTesting, 'beta').flush('boom', { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();

    expect(fixture.nativeElement.querySelector('app-error-banner')).not.toBeNull();
  });

  it('a contact saved while another was opened searches again and keeps the open one', () => {
    const { fixture, httpTesting } = setup();
    const contactsTab = fixture.debugElement.query(By.directive(ContactsTab));
    const tab = contactsTab.componentInstance as unknown as {
      editorModel: WritableSignal<ContactEditorModel | undefined>;
    };
    const editor = contactsTab.query(By.directive(ContactEditor)).componentInstance as unknown as {
      form: ContactEditor['form'];
      save: () => void;
    };
    const show = (id: number, email: string): ContactEditorModel => {
      const model: ContactEditorModel = { mode: 'edit', contact: { id, email } };
      tab.editorModel.set(model);
      fixture.detectChanges();
      httpTesting.expectOne(`/rest/mailing-lists/search?contactEmail=${email}`).flush([]);
      return model;
    };

    show(7, 'a@example.org');
    editor.form.name().value.set('Anne');
    editor.save();
    const save = httpTesting.expectOne('/rest/contacts/contact/7');
    tab.editorModel.set(undefined);
    fixture.detectChanges();
    const other = show(8, 'b@example.org');

    save.flush({});
    searchFor(httpTesting, undefined).flush({ data: [], size: 0, total: 0 });
    expect(tab.editorModel()).toBe(other);

    // The save of the open contact still closes the drawer.
    editor.form.name().value.set('Bo');
    editor.save();
    httpTesting.expectOne('/rest/contacts/contact/8').flush({});
    searchFor(httpTesting, undefined).flush({ data: [], size: 0, total: 0 });
    expect(tab.editorModel()).toBeUndefined();
  });

  it('Edit contact waits, after a save, until the list has been read again', () => {
    const { fixture, httpTesting } = setup();
    const contactsTab = fixture.debugElement.query(By.directive(ContactsTab));
    const tab = contactsTab.componentInstance as unknown as {
      editorModel: WritableSignal<ContactEditorModel | undefined>;
      search: () => void;
    };
    const editor = contactsTab.query(By.directive(ContactEditor)).componentInstance as unknown as {
      form: ContactEditor['form'];
      save: () => void;
    };
    const row = { id: 7, email: 'a@example.org', name: 'Ann' };
    const edit = () =>
      (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
        'button[aria-label="admin.users.contacts.editContact"]',
      )!;
    const opened = () =>
      httpTesting.expectOne('/rest/mailing-lists/search?contactEmail=a@example.org').flush([]);
    tab.search();
    // While a search runs that follows no save, the rows can still be opened.
    fixture.detectChanges();
    searchFor(httpTesting, undefined).flush({ data: [row], size: 1, total: 1 });
    fixture.detectChanges();

    edit().click();
    fixture.detectChanges();
    opened();
    editor.form.name().value.set('Anne');
    editor.save();
    httpTesting.expectOne('/rest/contacts/contact/7').flush({});
    fixture.detectChanges();
    expect(edit().getAttribute('aria-disabled')).toBe('true');
    edit().click();
    expect(tab.editorModel()).toBeUndefined();

    // The rows stay when the list cannot be read, and are still those from before the save.
    searchFor(httpTesting, undefined).flush('down', { status: 502, statusText: 'Bad Gateway' });
    fixture.detectChanges();
    edit().click();
    expect(tab.editorModel()).toBeUndefined();

    tab.search();
    searchFor(httpTesting, undefined).flush({
      data: [{ ...row, name: 'Anne' }],
      size: 1,
      total: 1,
    });
    fixture.detectChanges();
    expect(edit().hasAttribute('aria-disabled')).toBe(false);
    edit().click();
    fixture.detectChanges();
    opened();
    expect(tab.editorModel()?.contact.name).toBe('Anne');
  });

  it('Edit contact waits for a save of that contact, and then opens what was saved', () => {
    const { fixture, httpTesting } = setup();
    const contactsTab = fixture.debugElement.query(By.directive(ContactsTab));
    contactsTab.componentInstance.search();
    searchFor(httpTesting, undefined).flush(answer('a@example.org'));
    fixture.detectChanges();
    expectRowWaitsForItsSave({
      fixture,
      httpTesting,
      page: contactsTab.componentInstance,
      editor: contactsTab.query(By.directive(ContactEditor)).componentInstance,
      editLabel: 'admin.users.contacts.editContact',
      answerOpening: () =>
        httpTesting
          .match('/rest/mailing-lists/search?contactEmail=a@example.org')
          .forEach((read) => read.flush([])),
      answerList: () => {
        const { data, ...page } = answer('a@example.org');
        searchFor(httpTesting, undefined).flush({ ...page, data: [{ ...data[0], name: 'Anne' }] });
      },
    });
  });

  it('opened anew while a save runs, Edit contact waits until the list has been read after it', () => {
    const { fixture, httpTesting } = setup();
    const before = answer('a@example.org');
    const contactsTab = fixture.debugElement.query(By.directive(ContactsTab));
    contactsTab.componentInstance.search();
    searchFor(httpTesting, undefined).flush(before);
    fixture.detectChanges();
    const edit = (tab: ComponentFixture<Host>) =>
      (tab.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
        'button[aria-label="admin.users.contacts.editContact"]',
      )!;
    edit(fixture).click();
    fixture.detectChanges();
    httpTesting.expectOne('/rest/mailing-lists/search?contactEmail=a@example.org').flush([]);
    const editor = contactsTab.query(By.directive(ContactEditor)).componentInstance;
    editor.form.name().value.set('Anne');
    editor.save();
    const save = httpTesting.expectOne(`/rest/contacts/contact/${before.data[0].id}`);
    fixture.destroy();

    const later = TestBed.createComponent(Host);
    later.detectChanges();
    httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([]);
    searchFor(httpTesting, undefined).flush(before);
    later.detectChanges();
    expect(edit(later).getAttribute('aria-disabled')).toBe('true');

    save.flush({});
    later.detectChanges();
    expect(edit(later).getAttribute('aria-disabled')).toBe('true');

    // The rows on the screen are still those from before the save when the list cannot be read.
    searchFor(httpTesting, undefined).flush('down', { status: 502, statusText: 'Bad Gateway' });
    later.detectChanges();
    expect(edit(later).getAttribute('aria-disabled')).toBe('true');

    later.debugElement.query(By.directive(ContactsTab)).componentInstance.search();
    searchFor(httpTesting, undefined).flush({
      ...before,
      data: [{ ...before.data[0], name: 'Anne' }],
    });
    later.detectChanges();
    expect(edit(later).hasAttribute('aria-disabled')).toBe(false);
  });
});
