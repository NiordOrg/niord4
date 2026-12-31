import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal, type WritableSignal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { AuthFacade } from '../../../../../core/auth/facades/auth.facade';
import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { KEYCLOAK } from '../../../../../core/auth/services/keycloak.token';
import { LanguageService } from '../../../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { expectRowWaitsForItsSave } from '../../../../../shared/testing/late-save-testing';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import { ConfirmService } from '../../../../../shared/services/confirm.service';
import type { User } from '../../../services/api/users-api.service';
import { UserEditor, type UserEditorModel } from './user-editor';
import { UsersContactsPage } from './users-contacts-page';
import { UsersTab } from './users-tab';

// jsdom lacks ResizeObserver, which the tab list observes.
const ResizeObserverStub = class {
  observe = (): void => undefined;
  unobserve = (): void => undefined;
  disconnect = (): void => undefined;
} as unknown as typeof ResizeObserver;
globalThis.ResizeObserver ??= ResizeObserverStub;

function setup(canManageUsers: boolean) {
  const errors: { key: string; params?: Record<string, unknown> }[] = [];
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      { provide: AuthFacade, useValue: { canManageUsers: signal(canManageUsers) } },
      { provide: LanguageService, useValue: { selectedLanguage: () => 'en' } },
      { provide: KEYCLOAK, useValue: { authServerUrl: 'https://kc/auth', realm: 'niord' } },
      {
        provide: NotificationService,
        useValue: {
          success: () => undefined,
          error: (key: string, params?: Record<string, unknown>) => errors.push({ key, params }),
        },
      },
    ],
  });
  const fixture = TestBed.createComponent(UsersContactsPage);
  fixture.detectChanges();
  const httpTesting = TestBed.inject(HttpTestingController);
  // The Contacts tab always mounts and fires its server search; its facade
  // pulls the lang-keyed lists catalog. The Keycloak-proxy fetches (kc-users +
  // kc-groups) fire ONLY when the GATED Users tab mounts — the ungated case's
  // afterEach verify() proves they never do.
  httpTesting
    .expectOne((req) => req.url.includes('/contacts/search'))
    .flush({
      data: [],
      size: 0,
      total: 0,
    });
  httpTesting.expectOne('/rest/mailing-lists/search?lang=en').flush([]);
  if (canManageUsers) {
    httpTesting.expectOne((req) => req.url.includes('/users/kc-users')).flush([]);
    httpTesting.expectOne('/rest/users/kc-groups').flush([]);
  }
  return { fixture, httpTesting, errors };
}

describe('UsersContactsPage', () => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('with manage-users: both tabs render and Users is the default', () => {
    const { fixture } = setup(true);
    fixture.detectChanges();

    const tabs = [...fixture.nativeElement.querySelectorAll('[role="tab"]')].map((tab) =>
      (tab as HTMLElement).textContent?.trim(),
    );
    expect(tabs).toHaveLength(2);
    expect(fixture.nativeElement.querySelector('app-users-tab')).not.toBeNull();
  });

  it('a refused delete toasts the backend sentence; one without a sentence the general error', () => {
    const { fixture, httpTesting, errors } = setup(true);
    const usersTab = fixture.debugElement.query(By.directive(UsersTab));
    vi.spyOn(usersTab.injector.get(ConfirmService), 'confirmDestructive').mockImplementation(
      (options) => options.accept(),
    );
    const tab = usersTab.componentInstance as unknown as { deleteUser: (user: User) => void };
    const detail = 'The user holds a role above your own, so the user is not deleted';

    tab.deleteUser({ keycloakId: 'kc-1', username: 'alice', email: 'alice@example.org' });
    httpTesting
      .expectOne('/rest/users/kc-user/kc-1')
      .flush({ status: 403, detail }, { status: 403, statusText: 'Forbidden' });
    tab.deleteUser({ keycloakId: 'kc-1', username: 'alice', email: 'alice@example.org' });
    httpTesting
      .expectOne('/rest/users/kc-user/kc-1')
      .flush('boom', { status: 500, statusText: 'Server Error' });

    expect(errors).toEqual([
      { key: 'admin.users.toast.userRefused', params: { detail } },
      { key: 'admin.users.toast.deleteError', params: undefined },
    ]);
  });

  it('a user changed without the password loads the list again and keeps the drawer', () => {
    const { fixture, httpTesting } = setup(true);
    const usersTab = fixture.debugElement.query(By.directive(UsersTab));
    const tab = usersTab.componentInstance as unknown as {
      editorModel: WritableSignal<UserEditorModel | undefined>;
    };
    const alice = { keycloakId: 'kc-1', username: 'alice', email: 'alice@example.org' };
    tab.editorModel.set({ mode: 'edit', user: alice });
    fixture.detectChanges();
    httpTesting.expectOne('/rest/users/kc-user/kc-1/kc-groups').flush([]);
    httpTesting.expectOne('/rest/mailing-lists/search?username=alice').flush([]);

    usersTab.query(By.directive(UserEditor)).triggerEventHandler('savedInPart');

    httpTesting.expectOne((req) => req.url.includes('/users/kc-users')).flush([alice]);
    expect(tab.editorModel()).toBeDefined();
  });

  it('a user saved while another was opened loads the list again and keeps the open one', () => {
    const { fixture, httpTesting } = setup(true);
    const usersTab = fixture.debugElement.query(By.directive(UsersTab));
    const tab = usersTab.componentInstance as unknown as {
      editorModel: WritableSignal<UserEditorModel | undefined>;
    };
    const editor = usersTab.query(By.directive(UserEditor)).componentInstance as unknown as {
      form: UserEditor['form'];
      save: () => void;
      saving: () => boolean;
    };
    const show = (id: string, username: string): UserEditorModel => {
      const model: UserEditorModel = {
        mode: 'edit',
        user: { keycloakId: id, username, email: `${username}@example.org` },
      };
      tab.editorModel.set(model);
      fixture.detectChanges();
      httpTesting.expectOne(`/rest/users/kc-user/${id}/kc-groups`).flush([]);
      httpTesting.expectOne(`/rest/mailing-lists/search?username=${username}`).flush([]);
      return model;
    };

    show('kc-1', 'alice');
    editor.form.firstName().value.set('Alice');
    editor.save();
    const save = httpTesting.expectOne('/rest/users/kc-user/kc-1');
    tab.editorModel.set(undefined);
    fixture.detectChanges();
    const bob = show('kc-2', 'bob');

    save.flush({});
    httpTesting.expectOne((req) => req.url.includes('/users/kc-users')).flush([]);
    expect(tab.editorModel()).toBe(bob);

    // The save of the open user still closes the drawer.
    editor.form.firstName().value.set('Bob');
    editor.save();
    httpTesting.expectOne('/rest/users/kc-user/kc-2').flush({});
    httpTesting.expectOne((req) => req.url.includes('/users/kc-users')).flush([]);
    expect(tab.editorModel()).toBeUndefined();
  });

  it('WITHOUT manage-users: only Contacts renders, becomes the default tab, and NO Keycloak-proxy fetch fires', () => {
    const { fixture } = setup(false);
    fixture.detectChanges();
    // The afterEach verify() proves no kc-users/kc-groups request ever fired
    // (the contacts search + lists catalog were the only fetches).

    const tabs = [...fixture.nativeElement.querySelectorAll('[role="tab"]')];
    expect(tabs).toHaveLength(1);
    expect(fixture.nativeElement.querySelector('app-users-tab')).toBeNull();
    expect(fixture.nativeElement.querySelector('app-contacts-tab')).not.toBeNull();
  });

  it('Edit user waits, after a save, until the list has been read again', () => {
    const { fixture, httpTesting } = setup(true);
    const usersTab = fixture.debugElement.query(By.directive(UsersTab));
    const tab = usersTab.componentInstance as unknown as {
      editorModel: WritableSignal<UserEditorModel | undefined>;
      facade: { loadUsers: () => void };
    };
    const editor = usersTab.query(By.directive(UserEditor)).componentInstance as unknown as {
      form: UserEditor['form'];
      save: () => void;
    };
    const alice = { keycloakId: 'kc-1', username: 'alice', email: 'alice@example.org' };
    const list = () => httpTesting.expectOne((req) => req.url.includes('/users/kc-users'));
    const edit = () =>
      (usersTab.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
        'button[aria-label="admin.users.editUser"]',
      )!;
    const opened = () => {
      httpTesting.expectOne('/rest/users/kc-user/kc-1/kc-groups').flush([]);
      httpTesting.expectOne('/rest/mailing-lists/search?username=alice').flush([]);
    };
    tab.facade.loadUsers();
    list().flush([alice]);
    fixture.detectChanges();

    edit().click();
    fixture.detectChanges();
    opened();
    editor.form.lastName().value.set('Berg');
    editor.save();
    httpTesting.expectOne('/rest/users/kc-user/kc-1').flush({});
    fixture.detectChanges();

    expect(edit().getAttribute('aria-disabled')).toBe('true');
    edit().click();
    expect(tab.editorModel()).toBeUndefined();

    list().flush([{ ...alice, lastName: 'Berg' }]);
    fixture.detectChanges();
    expect(edit().hasAttribute('aria-disabled')).toBe(false);
    edit().click();
    fixture.detectChanges();
    opened();
    expect(tab.editorModel()?.user.lastName).toBe('Berg');
  });

  it('Edit user waits for a save of that user, and then opens what was saved', () => {
    const { fixture, httpTesting } = setup(true);
    const usersTab = fixture.debugElement.query(By.directive(UsersTab));
    const alice = { keycloakId: 'kc-1', username: 'alice', email: 'alice@example.org' };
    const list = () => httpTesting.expectOne((req) => req.url.includes('/users/kc-users'));
    usersTab.componentInstance.facade.loadUsers();
    list().flush([alice]);
    fixture.detectChanges();
    expectRowWaitsForItsSave({
      fixture,
      httpTesting,
      page: usersTab.componentInstance,
      editor: usersTab.query(By.directive(UserEditor)).componentInstance,
      editLabel: 'admin.users.editUser',
      answerOpening: () => {
        const own = [
          '/rest/users/kc-user/kc-1/kc-groups',
          '/rest/mailing-lists/search?username=alice',
        ];
        own.forEach((url) => httpTesting.match(url).forEach((read) => read.flush([])));
      },
      answerList: () => list().flush([{ ...alice, lastName: 'Berg' }]),
    });
  });
});
