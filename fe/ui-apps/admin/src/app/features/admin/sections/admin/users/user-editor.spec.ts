import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
  type TestRequest,
} from '@angular/common/http/testing';
import { Component, signal, type WritableSignal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { AuthFacade } from '../../../../../core/auth/facades/auth.facade';
import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import type { NotificationOptions } from '../../../../../core/notifications/notification-options.model';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import {
  ConfirmService,
  type ConfirmOptions,
} from '../../../../../shared/services/confirm.service';
import { DiscardConfirmService } from '../../../../../shared/services/discard-confirm.service';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import type { MailingList } from '../../../services/api/mailing-lists-api.service';
import type { Group, User } from '../../../services/api/users-api.service';
import { UserEditor, UserEditorModel } from './user-editor';

// jsdom lacks ResizeObserver, which the tab list observes.
const ResizeObserverStub = class {
  observe = (): void => undefined;
  unobserve = (): void => undefined;
  disconnect = (): void => undefined;
} as unknown as typeof ResizeObserver;
globalThis.ResizeObserver ??= ResizeObserverStub;

@Component({
  imports: [UserEditor],
  template: `
    <app-user-editor
      [model]="model()"
      [groups]="groups()"
      [mailingLists]="mailingLists()"
      (saved)="savedCount = savedCount + 1"
      (savedInPart)="savedInPartCount = savedInPartCount + 1"
      (closed)="model.set(undefined)"
    />
  `,
})
class Host {
  readonly model = signal<UserEditorModel | undefined>(undefined);
  readonly groups = signal<readonly Group[]>([]);
  readonly mailingLists = signal<readonly MailingList[]>([]);
  savedCount = 0;
  savedInPartCount = 0;
}

function setup(signedInAs?: string) {
  const confirms: ConfirmOptions[] = [];
  const sticky: NotificationOptions[] = [];
  const toasts: { kind: 'success' | 'error'; key: string; params?: Record<string, unknown> }[] = [];
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      { provide: AuthFacade, useValue: { preferredUsername: () => signedInAs } },
      {
        provide: ConfirmService,
        useValue: { confirmDestructive: (options: ConfirmOptions) => confirms.push(options) },
      },
      {
        provide: NotificationService,
        useValue: {
          success: (key: string) => toasts.push({ kind: 'success', key }),
          error: (key: string, params?: Record<string, unknown>) =>
            toasts.push({ kind: 'error', key, params }),
          notify: (options: NotificationOptions) => sticky.push(options),
        },
      },
    ],
  });
  const fixture = TestBed.createComponent(Host);
  fixture.detectChanges();
  return {
    fixture,
    host: fixture.componentInstance,
    httpTesting: TestBed.inject(HttpTestingController),
    toasts,
    sticky,
    confirms,
  };
}

interface EditorInternals {
  form: UserEditor['form'];
  save: () => void;
  saving: () => boolean;
  saveDisabled: () => boolean;
  memberIds: () => ReadonlySet<string> | undefined;
  onMembershipToggle: (toggle: { list: MailingList; recipient: boolean }) => void;
  userGroups: WritableSignal<readonly Group[] | undefined>;
  availableGroups: () => readonly Group[];
  leaveGroup: (group: Group) => void;
  onGroupSelected: (group: Group) => void;
  joinSelectedGroup: () => void;
}

function editorOf(fixture: ReturnType<typeof setup>['fixture']): EditorInternals {
  return fixture.debugElement.children[0].componentInstance as unknown as EditorInternals;
}

const ADD_MODEL: UserEditorModel = {
  mode: 'add',
  user: { keycloakId: '', username: '', email: '' },
};

const PERSISTED: User = {
  keycloakId: 'kc-1',
  username: 'alice',
  email: 'alice@x.dk',
  language: 'da',
};

/** Flush the two edit-mode opening fetches: the user's groups + the membership lookup. */
function flushEditOpens(
  httpTesting: HttpTestingController,
  memberOf: readonly string[] = [],
): void {
  httpTesting.expectOne('/rest/users/kc-user/kc-1/kc-groups').flush([]);
  httpTesting
    .expectOne('/rest/mailing-lists/search?username=alice')
    .flush(memberOf.map((id) => ({ mailingListId: id })));
}

describe('UserEditor', () => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('add mode requires BOTH username and email before Save enables', () => {
    const { fixture, host } = setup();
    host.model.set(ADD_MODEL);
    fixture.detectChanges();
    const editor = editorOf(fixture);

    expect(!editor.form.username().disabled()).toBe(true);
    expect(editor.saveDisabled()).toBe(true);

    editor.form.username().value.set('bob');
    expect(editor.saveDisabled()).toBe(true); // email still empty

    editor.form.email().value.set('bob@x.dk');
    expect(editor.saveDisabled()).toBe(false);
  });

  it('add POSTs with truthy required-actions flattened; blank language/password OMITTED', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set(ADD_MODEL);
    fixture.detectChanges();
    const editor = editorOf(fixture);

    editor.form.username().value.set('bob');
    editor.form.email().value.set('bob@x.dk');
    editor.form.requiredActions.updateProfile().value.set(true);
    editor.form.requiredActions.verifyEmail().value.set(true);
    editor.save();

    const req = httpTesting.expectOne('/rest/users/kc-user/');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({
      keycloakId: '',
      username: 'bob',
      email: 'bob@x.dk',
      firstName: undefined,
      lastName: undefined,
      language: undefined,
      keycloakPassword: undefined,
      keycloakActions: ['UPDATE_PROFILE', 'VERIFY_EMAIL'],
    });
    req.flush({});
    expect(fixture.componentInstance.savedCount).toBe(1);
  });

  it('edit mode disables the immutable username and PUTs WITHOUT keycloakActions', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set({ mode: 'edit', user: PERSISTED });
    fixture.detectChanges();
    flushEditOpens(httpTesting);
    const editor = editorOf(fixture);

    expect(editor.form.username().disabled()).toBe(true);
    expect(editor.saveDisabled()).toBe(true); // unchanged baseline

    editor.form.firstName().value.set('Alice');
    editor.save();

    const req = httpTesting.expectOne('/rest/users/kc-user/kc-1');
    expect(req.request.method).toBe('PUT');
    const body = req.request.body as User;
    expect(body.username).toBe('alice'); // disabled PK still rides the payload (stays in formModel)
    expect(body.keycloakActions).toBeUndefined();
    expect(body.language).toBe('da');
    req.flush({});
  });

  it('offers the required actions for a new user only: a change sends none', () => {
    const { fixture, host, httpTesting } = setup();
    const boxes = () => document.querySelectorAll('.cdk-overlay-container input[id^="ra-"]');
    host.model.set(ADD_MODEL);
    fixture.detectChanges();
    expect(boxes()).toHaveLength(3);

    host.model.set({ mode: 'edit', user: PERSISTED });
    fixture.detectChanges();
    flushEditOpens(httpTesting);
    fixture.detectChanges();
    expect(boxes()).toHaveLength(0);
    expect(document.body.textContent).not.toContain('admin.users.field.requiredActions');
  });

  it('clearing the language omits it from the payload', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set({ mode: 'edit', user: PERSISTED });
    fixture.detectChanges();
    flushEditOpens(httpTesting);
    const editor = editorOf(fixture);

    editor.form.language().value.set('');
    editor.save();

    const req = httpTesting.expectOne('/rest/users/kc-user/kc-1');
    expect((req.request.body as User).language).toBeUndefined();
    req.flush({});
  });

  it('memberIds stays UNDEFINED until the membership lookup resolves (the two-source race guard)', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set({ mode: 'edit', user: PERSISTED });
    fixture.detectChanges();
    const editor = editorOf(fixture);

    expect(editor.memberIds()).toBeUndefined(); // in flight — flags must not paint yet
    flushEditOpens(httpTesting, ['list-a']);
    expect(editor.memberIds()).toEqual(new Set(['list-a']));
  });

  it('a membership toggle PUTs the FULL persisted user + the desired state, stays toast-quiet, and re-resolves the flags', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set({ mode: 'edit', user: PERSISTED });
    fixture.detectChanges();
    flushEditOpens(httpTesting);
    const editor = editorOf(fixture);

    editor.onMembershipToggle({ list: { mailingListId: 'list-a' }, recipient: true });

    const req = httpTesting.expectOne('/rest/mailing-lists/mailing-list/list-a/update-status');
    expect(req.request.method).toBe('PUT');
    expect(req.request.body).toEqual({ user: PERSISTED, recipient: true });
    req.flush(true);

    // Success re-resolves the flags (no toast).
    httpTesting
      .expectOne('/rest/mailing-lists/search?username=alice')
      .flush([{ mailingListId: 'list-a' }]);
    expect(editor.memberIds()).toEqual(new Set(['list-a']));
  });

  it('a double click on a mailing list is one change, and a later click is sent', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set({ mode: 'edit', user: PERSISTED });
    fixture.detectChanges();
    flushEditOpens(httpTesting);
    const editor = editorOf(fixture);
    const url = '/rest/mailing-lists/mailing-list/list-a/update-status';
    const join = { list: { mailingListId: 'list-a' }, recipient: true };

    editor.onMembershipToggle(join);
    editor.onMembershipToggle(join);
    httpTesting.expectOne(url).flush(true);
    httpTesting.expectOne('/rest/mailing-lists/search?username=alice').flush([]);

    editor.onMembershipToggle({ ...join, recipient: false });
    httpTesting.expectOne(url).flush('down', { status: 502, statusText: 'Bad Gateway' });
    editor.onMembershipToggle(join);
    httpTesting.expectOne(url).flush(true);
    httpTesting.expectOne('/rest/mailing-lists/search?username=alice').flush([]);
  });

  it('a mailing list change that fails says that it was not made, with the reason', () => {
    const { fixture, host, httpTesting, toasts } = setup();
    host.model.set({ mode: 'edit', user: PERSISTED });
    fixture.detectChanges();
    flushEditOpens(httpTesting);
    const editor = editorOf(fixture);
    const toggle = () => {
      editor.onMembershipToggle({ list: { mailingListId: 'list-a' }, recipient: true });
      return httpTesting.expectOne('/rest/mailing-lists/mailing-list/list-a/update-status');
    };

    const detail = 'Somebody saved this at the same time; reload it and save again';
    toggle().flush({ status: 409, detail }, { status: 409, statusText: 'Conflict' });
    toggle().flush('down', { status: 502, statusText: 'Bad Gateway' });
    expect(toasts).toEqual([
      { kind: 'error', key: 'admin.users.toast.membershipRefused', params: { detail } },
      { kind: 'error', key: 'admin.users.toast.saveError', params: undefined },
    ]);
  });

  it('multi-open reuse leaks nothing across users', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set({ mode: 'edit', user: PERSISTED });
    fixture.detectChanges();
    flushEditOpens(httpTesting, ['list-a']);

    host.model.set({
      mode: 'edit',
      user: { keycloakId: 'kc-2', username: 'bob', email: 'bob@x.dk' },
    });
    fixture.detectChanges();
    const editor = editorOf(fixture);
    expect(editor.memberIds()).toBeUndefined(); // reset, not the previous user's
    httpTesting.expectOne('/rest/users/kc-user/kc-2/kc-groups').flush([]);
    httpTesting.expectOne('/rest/mailing-lists/search?username=bob').flush([]);

    expect(editor.form.username().value()).toBe('bob');
    expect(editor.form.language().value()).toBe('');
    expect(editor.saveDisabled()).toBe(true); // fresh baseline
  });

  it('a failed save keeps the drawer open and re-saveable', () => {
    const { fixture, host, httpTesting, toasts } = setup();
    host.model.set(ADD_MODEL);
    fixture.detectChanges();
    const editor = editorOf(fixture);

    editor.form.username().value.set('bob');
    editor.form.email().value.set('bob@x.dk');
    editor.save();
    httpTesting
      .expectOne('/rest/users/kc-user/')
      .flush('boom', { status: 500, statusText: 'Server Error' });
    fixture.detectChanges();

    expect(host.model()).toBeDefined(); // still open
    expect(fixture.componentInstance.savedCount).toBe(0);
    expect(editor.saving()).toBe(false);
    expect(toasts).toEqual([
      { kind: 'error', key: 'admin.users.toast.saveError', params: undefined },
    ]);
  });

  it('a save refused with a sentence toasts it and keeps the drawer open', () => {
    const { fixture, host, httpTesting, toasts } = setup();
    host.model.set({ mode: 'edit', user: PERSISTED });
    fixture.detectChanges();
    flushEditOpens(httpTesting);
    const editor = editorOf(fixture);

    editor.form.email().value.set('alice@example.org');
    editor.save();
    const detail = 'The user holds a role above your own, so the user is unchanged';
    httpTesting
      .expectOne('/rest/users/kc-user/kc-1')
      .flush({ status: 403, detail }, { status: 403, statusText: 'Forbidden' });

    expect(toasts).toEqual([
      { kind: 'error', key: 'admin.users.toast.userRefused', params: { detail } },
    ]);
    expect(host.model()).toBeDefined();
    expect(fixture.componentInstance.savedCount).toBe(0);
    expect(editor.saving()).toBe(false);
  });

  describe('a user saved without the password', () => {
    it('a new user exists now: the drawer is done, and the reason stays until it is closed', () => {
      const { fixture, host, httpTesting, toasts, sticky } = setup();
      host.model.set(ADD_MODEL);
      fixture.detectChanges();
      const editor = editorOf(fixture);
      editor.form.username().value.set('bob');
      editor.form.email().value.set('bob@x.dk');
      editor.form.keycloakPassword().value.set('x');
      editor.save();
      const detail =
        'The user is added, but Keycloak does not accept the password (too short), ' +
        'so the user has none. Edit the user to set one';
      httpTesting
        .expectOne('/rest/users/kc-user/')
        .flush({ status: 400, detail }, { status: 400, statusText: 'Bad Request' });

      // `saved` closes the drawer and loads the list again: a second Save would add the user twice.
      expect(host.savedCount).toBe(1);
      expect(toasts).toEqual([]);
      expect(sticky).toEqual([
        {
          severity: 'error',
          summaryKey: 'admin.users.toast.savedInPart',
          summaryParams: { detail },
          life: 0,
        },
      ]);
    });

    it('a changed user keeps the drawer open for another password, and the list is loaded', () => {
      const { fixture, host, httpTesting, toasts } = setup();
      host.model.set({ mode: 'edit', user: PERSISTED });
      fixture.detectChanges();
      flushEditOpens(httpTesting);
      const editor = editorOf(fixture);
      editor.form.keycloakPassword().value.set('x');
      editor.save();
      const detail =
        'Any other change is saved in Keycloak, but Keycloak does not accept the password, ' +
        'so the password is unchanged';
      httpTesting
        .expectOne('/rest/users/kc-user/kc-1')
        .flush({ status: 400, detail }, { status: 400, statusText: 'Bad Request' });

      expect(toasts).toEqual([
        { kind: 'error', key: 'admin.users.toast.savedInPart', params: { detail } },
      ]);
      expect(host.savedCount).toBe(0);
      expect(host.savedInPartCount).toBe(1);
      expect(editor.saving()).toBe(false);
      expect(editor.saveDisabled()).toBe(false);
    });
  });

  it('Enter submits through the <form> binding, not just a direct save() call', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set(ADD_MODEL);
    fixture.detectChanges();
    const editor = editorOf(fixture);
    editor.form.username().value.set('bob');
    editor.form.email().value.set('bob@x.dk');
    fixture.detectChanges();

    const formEl = document.querySelector('form');
    expect(formEl).not.toBeNull();
    formEl!.dispatchEvent(new Event('submit', { cancelable: true, bubbles: true }));

    httpTesting.expectOne('/rest/users/kc-user/').flush({});
    expect(fixture.componentInstance.savedCount).toBe(1);
  });

  // ── Leaving a group of one's own ──
  describe('leaving a group', () => {
    const GROUP: Group = { id: 'g-1', path: '/Admins', active: true };
    const url = '/rest/users/kc-user/kc-1/kc-groups';

    function open(signedInAs: string | undefined) {
      const ctx = setup(signedInAs);
      ctx.host.model.set({ mode: 'edit', user: PERSISTED });
      ctx.fixture.detectChanges();
      flushEditOpens(ctx.httpTesting);
      return { ...ctx, editor: editorOf(ctx.fixture) };
    }

    it('asks first when it is the group of the person signed in, and sends nothing before the yes', () => {
      const { editor, httpTesting, confirms } = open('alice');

      editor.leaveGroup(GROUP);
      httpTesting.expectNone(`${url}/g-1`);
      expect(confirms.map((options) => options.message)).toEqual([
        'admin.users.confirmLeaveOwn.message',
      ]);

      confirms[0].accept();
      const request = httpTesting.expectOne(`${url}/g-1`);
      expect(request.request.method).toBe('DELETE');
      request.flush(null);
      httpTesting.expectOne(url).flush([]);
    });

    it.each(['bob', undefined])('asks nothing for another person (signed in: %s)', (signedInAs) => {
      const { editor, httpTesting, confirms } = open(signedInAs);

      editor.leaveGroup(GROUP);
      expect(confirms).toEqual([]);
      httpTesting.expectOne(`${url}/g-1`).flush(null);
      httpTesting.expectOne(url).flush([]);
    });
  });

  // ── Group join and leave: a change Keycloak did not make is never shown as done ──
  describe('a group join or leave Keycloak did not carry out', () => {
    const GROUP: Group = { id: 'g-1', active: true };
    const problem = (status: number, detail: string) => ({
      body: { type: 'about:blank', title: 'x', status, detail },
      opts: { status, statusText: 'x', headers: { 'Content-Type': 'application/problem+json' } },
    });

    it('a refused leave toasts the backend sentence, no success, and reloads nothing', () => {
      const { fixture, host, httpTesting, toasts } = setup();
      host.model.set({ mode: 'edit', user: PERSISTED });
      fixture.detectChanges();
      flushEditOpens(httpTesting);
      const editor = editorOf(fixture);

      editor.leaveGroup(GROUP);
      const refused = problem(
        403,
        "Keycloak refused to remove the user from the group, so the user's groups are unchanged",
      );
      const req = httpTesting.expectOne('/rest/users/kc-user/kc-1/kc-groups/g-1');
      expect(req.request.method).toBe('DELETE');
      req.flush(refused.body, refused.opts);

      expect(toasts).toEqual([
        {
          kind: 'error',
          key: 'admin.users.toast.groupRefused',
          params: { detail: refused.body.detail },
        },
      ]);
      // No reload of the user's groups follows (afterEach verifies no request is left)
    });

    it('a double click on Join or on the bin is one change', () => {
      const { fixture, host, httpTesting, toasts } = setup();
      host.model.set({ mode: 'edit', user: PERSISTED });
      fixture.detectChanges();
      flushEditOpens(httpTesting);
      const editor = editorOf(fixture);
      const url = '/rest/users/kc-user/kc-1/kc-groups';

      editor.onGroupSelected(GROUP);
      editor.joinSelectedGroup();
      editor.joinSelectedGroup();
      httpTesting.expectOne(`${url}/g-1`).flush(null);
      httpTesting.expectOne(url).flush([GROUP]);
      editor.leaveGroup(GROUP);
      editor.leaveGroup(GROUP);
      httpTesting.expectOne(`${url}/g-1`).flush(null);
      httpTesting.expectOne(url).flush([]);
      expect(toasts.map((toast) => toast.key)).toEqual([
        'admin.users.toast.joinedGroup',
        'admin.users.toast.leftGroup',
      ]);
    });

    it('a join Keycloak could not be reached for toasts its sentence', () => {
      const { fixture, host, httpTesting, toasts } = setup();
      host.model.set({ mode: 'edit', user: PERSISTED });
      fixture.detectChanges();
      flushEditOpens(httpTesting);
      const editor = editorOf(fixture);

      editor.onGroupSelected(GROUP);
      editor.joinSelectedGroup();
      const failed = problem(502, 'Keycloak could not be reached to add the user to the group');
      const req = httpTesting.expectOne('/rest/users/kc-user/kc-1/kc-groups/g-1');
      expect(req.request.method).toBe('PUT');
      req.flush(failed.body, failed.opts);

      expect(toasts).toEqual([
        {
          kind: 'error',
          key: 'admin.users.toast.groupRefused',
          params: { detail: failed.body.detail },
        },
      ]);
    });

    it('a failure without a sentence keeps the generic error toast', () => {
      const { fixture, host, httpTesting, toasts } = setup();
      host.model.set({ mode: 'edit', user: PERSISTED });
      fixture.detectChanges();
      flushEditOpens(httpTesting);
      const editor = editorOf(fixture);

      editor.leaveGroup(GROUP);
      httpTesting
        .expectOne('/rest/users/kc-user/kc-1/kc-groups/g-1')
        .flush('boom', { status: 500, statusText: 'Server Error' });

      expect(toasts).toEqual([
        { kind: 'error', key: 'admin.users.toast.groupError', params: undefined },
      ]);
    });
  });

  // ── availableGroups / pruneJoinedGroups ──────────────────────────────────
  // Driven through the public `availableGroups` computed: set the group tree
  // (host input) and the joined set (the userGroups signal), then read the
  // pruned tree the Join target picker is offered.
  describe('availableGroups prunes the joined groups from the tree', () => {
    /** Build a leaf/branch Group; only `id`/`children`/`active` matter to the prune. */
    const grp = (id: string, children: Group[] = []): Group => ({
      id,
      active: true,
      children,
    });

    /**
     * Wire a fully-loaded edit-mode editor with `groups` + a resolved
     * `userGroups`, so `availableGroups` runs over real signal inputs.
     */
    function withGroups(
      tree: readonly Group[],
      joined: readonly Group[],
    ): { editor: EditorInternals; httpTesting: HttpTestingController } {
      const { fixture, host, httpTesting } = setup();
      host.groups.set(tree);
      host.model.set({ mode: 'edit', user: PERSISTED });
      fixture.detectChanges();
      flushEditOpens(httpTesting); // resolves the opening fetches → no pending reqs
      const editor = editorOf(fixture);
      editor.userGroups.set(joined); // the joined set the prune subtracts
      fixture.detectChanges();
      return { editor, httpTesting };
    }

    it('drops a top-level group the user already joined', () => {
      const a = grp('a');
      const b = grp('b');
      const { editor } = withGroups([a, b], [a]);

      const ids = editor.availableGroups().map((g) => g.id);
      expect(ids).toEqual(['b']); // joined `a` gone; `b` still joinable
    });

    it('drops a joined PARENT but surfaces its still-unjoined children in its place', () => {
      const child1 = grp('p-child-1');
      const child2 = grp('p-child-2');
      const parent = grp('parent', [child1, child2]);
      const sibling = grp('sibling');
      // Parent is joined; neither child is.
      const { editor } = withGroups([parent, sibling], [parent]);

      const available = editor.availableGroups();
      // The parent itself is gone, replaced by its two unjoined children,
      // followed by the untouched sibling — order is depth-first.
      expect(available.map((g) => g.id)).toEqual(['p-child-1', 'p-child-2', 'sibling']);
      // The surfaced children are flattened to the top level (no parent wrapper).
      expect(available.every((g) => (g.children ?? []).length === 0)).toBe(true);
    });

    it('returns a fully-unjoined tree intact (parent kept with its children)', () => {
      const child = grp('c');
      const parent = grp('p', [child]);
      const { editor } = withGroups([parent], []);

      const available = editor.availableGroups();
      expect(available.map((g) => g.id)).toEqual(['p']);
      expect(available[0].children?.map((g) => g.id)).toEqual(['c']);
    });
  });

  describe('with another user opened after the first', () => {
    const BOB: User = { keycloakId: 'kc-2', username: 'bob', email: 'bob@x.dk' };
    const groupsUrl = (id: string) => `/rest/users/kc-user/${id}/kc-groups`;
    const listsUrl = (username: string) => `/rest/mailing-lists/search?username=${username}`;
    const group = (id: string): Group =>
      ({ id, active: true, key: id, value: id, children: [] }) as unknown as Group;
    const REFUSED = { status: 403, statusText: 'Forbidden' };
    const GONE = { status: 502, statusText: 'Bad Gateway' };

    /** An ended read is cancelled; one that is still listened to gives its late answer. */
    function late(
      request: TestRequest,
      body: Parameters<TestRequest['flush']>[0],
      options?: Parameters<TestRequest['flush']>[1],
    ): void {
      if (!request.cancelled) request.flush(body, options);
    }

    function show(ctx: ReturnType<typeof setup>, model: UserEditorModel | undefined): void {
      ctx.host.model.set(model);
      ctx.fixture.detectChanges();
    }

    /** Alice is open and loaded, with both reads answered. */
    function openAlice(ctx: ReturnType<typeof setup>): EditorInternals {
      ctx.host.groups.set([group('g-alice'), group('g-bob'), group('g-free')]);
      show(ctx, { mode: 'edit', user: PERSISTED });
      ctx.httpTesting.expectOne(groupsUrl('kc-1')).flush([group('g-alice')]);
      ctx.httpTesting.expectOne(listsUrl('alice')).flush([{ mailingListId: 'list-alice' }]);
      return editorOf(ctx.fixture);
    }

    /** The drawer goes from the first user to Bob, whose two reads answer. */
    function openBob(ctx: ReturnType<typeof setup>): void {
      show(ctx, undefined);
      show(ctx, { mode: 'edit', user: BOB });
      ctx.httpTesting.expectOne(groupsUrl('kc-2')).flush([group('g-bob')]);
      ctx.httpTesting.expectOne(listsUrl('bob')).flush([{ mailingListId: 'list-bob' }]);
    }

    /** The drawer shows Bob, and nothing of the first user. */
    function expectBob(editor: EditorInternals): void {
      expect(editor.userGroups()?.map((g) => g.id)).toEqual(['g-bob']);
      expect(editor.availableGroups().map((g) => g.id)).toEqual(['g-alice', 'g-free']);
      expect(editor.memberIds()).toEqual(new Set(['list-bob']));
    }

    it('keeps the groups and lists of the open user when the first answers late', () => {
      const ctx = setup();
      ctx.host.groups.set([group('g-alice'), group('g-bob'), group('g-free')]);
      show(ctx, { mode: 'edit', user: PERSISTED });
      const lateGroups = ctx.httpTesting.expectOne(groupsUrl('kc-1'));
      const lateLists = ctx.httpTesting.expectOne(listsUrl('alice'));
      openBob(ctx);

      late(lateGroups, [group('g-alice')]);
      late(lateLists, [{ mailingListId: 'list-alice' }]);
      expectBob(editorOf(ctx.fixture));
    });

    it('shows neither groups nor lists until the open user has answered', () => {
      const ctx = setup();
      show(ctx, { mode: 'edit', user: PERSISTED });
      const lateGroups = ctx.httpTesting.expectOne(groupsUrl('kc-1'));
      const lateLists = ctx.httpTesting.expectOne(listsUrl('alice'));
      show(ctx, { mode: 'edit', user: BOB });
      const bobsGroups = ctx.httpTesting.expectOne(groupsUrl('kc-2'));
      const bobsLists = ctx.httpTesting.expectOne(listsUrl('bob'));

      late(lateGroups, [group('g-alice')]);
      late(lateLists, [{ mailingListId: 'list-alice' }]);
      const editor = editorOf(ctx.fixture);
      expect(editor.userGroups()).toBeUndefined();
      expect(editor.memberIds()).toBeUndefined();

      bobsGroups.flush([group('g-bob')]);
      bobsLists.flush([{ mailingListId: 'list-bob' }]);
      expect(editor.userGroups()?.map((g) => g.id)).toEqual(['g-bob']);
      expect(editor.memberIds()).toEqual(new Set(['list-bob']));
    });

    it('a late failure of the first read empties nothing of the open user', () => {
      const ctx = setup();
      ctx.host.groups.set([group('g-alice'), group('g-bob'), group('g-free')]);
      show(ctx, { mode: 'edit', user: PERSISTED });
      const lateGroups = ctx.httpTesting.expectOne(groupsUrl('kc-1'));
      const lateLists = ctx.httpTesting.expectOne(listsUrl('alice'));
      openBob(ctx);

      late(lateGroups, 'down', GONE);
      late(lateLists, 'down', GONE);
      expectBob(editorOf(ctx.fixture));
      expect(ctx.toasts).toEqual([]);
    });

    it('ends the reads when the drawer closes', () => {
      const ctx = setup();
      show(ctx, { mode: 'edit', user: PERSISTED });
      const groups = ctx.httpTesting.expectOne(groupsUrl('kc-1'));
      const lists = ctx.httpTesting.expectOne(listsUrl('alice'));
      show(ctx, undefined);
      expect(groups.cancelled).toBe(true);
      expect(lists.cancelled).toBe(true);
    });

    it('a late answer to a Leave of the first user leaves the open one as it is', () => {
      const ctx = setup();
      const editor = openAlice(ctx);
      editor.leaveGroup(group('g-alice'));
      const leave = ctx.httpTesting.expectOne(`${groupsUrl('kc-1')}/g-alice`);
      expect(leave.request.method).toBe('DELETE');
      openBob(ctx);
      editor.onGroupSelected(group('g-free'));

      leave.flush({});
      ctx.httpTesting.match(groupsUrl('kc-1')).forEach((read) => late(read, []));
      expectBob(editor);
      expect(ctx.toasts).toEqual([{ kind: 'success', key: 'admin.users.toast.leftGroup' }]);
    });

    it('a late answer to a Join of the first user keeps the group chosen for the open one', () => {
      const ctx = setup();
      const editor = openAlice(ctx);
      editor.onGroupSelected(group('g-free'));
      editor.joinSelectedGroup();
      const join = ctx.httpTesting.expectOne(`${groupsUrl('kc-1')}/g-free`);
      expect(join.request.method).toBe('PUT');
      openBob(ctx);
      editor.onGroupSelected(group('g-alice'));

      join.flush({});
      ctx.httpTesting
        .match(groupsUrl('kc-1'))
        .forEach((read) => late(read, [group('g-alice'), group('g-free')]));
      expectBob(editor);

      // The next Join is for the open user and the group chosen for that user.
      editor.joinSelectedGroup();
      ctx.httpTesting.expectOne(`${groupsUrl('kc-2')}/g-alice`).flush({});
      ctx.httpTesting.expectOne(groupsUrl('kc-2')).flush([group('g-bob'), group('g-alice')]);
      expect(editor.userGroups()?.map((g) => g.id)).toEqual(['g-bob', 'g-alice']);
    });

    it('a late answer to a list toggle of the first user leaves the lists of the open one', () => {
      const ctx = setup();
      const editor = openAlice(ctx);
      editor.onMembershipToggle({ list: { mailingListId: 'list-new' }, recipient: true });
      const toggle = ctx.httpTesting.expectOne(
        '/rest/mailing-lists/mailing-list/list-new/update-status',
      );
      openBob(ctx);

      toggle.flush(true);
      ctx.httpTesting
        .match(listsUrl('alice'))
        .forEach((read) => late(read, [{ mailingListId: 'list-new' }]));
      expectBob(editor);

      // The open user's own record is what the next toggle sends.
      editor.onMembershipToggle({ list: { mailingListId: 'list-new' }, recipient: true });
      const next = ctx.httpTesting.expectOne(
        '/rest/mailing-lists/mailing-list/list-new/update-status',
      );
      expect(next.request.body).toEqual({ user: BOB, recipient: true });
      next.flush(true);
      ctx.httpTesting.expectOne(listsUrl('bob')).flush([{ mailingListId: 'list-new' }]);
      expect(editor.memberIds()).toEqual(new Set(['list-new']));
    });

    it('a list change of the first user that is refused late names that user', () => {
      const ctx = setup();
      const editor = openAlice(ctx);
      const url = '/rest/mailing-lists/mailing-list/list-new/update-status';
      const join = { list: { mailingListId: 'list-new' }, recipient: true };
      editor.onMembershipToggle(join);
      const first = ctx.httpTesting.expectOne(url);
      openBob(ctx);
      // The change of the first user holds up none of the open one.
      editor.onMembershipToggle(join);
      const second = ctx.httpTesting.expectOne(url);

      first.flush({ status: 409, detail: 'Not now' }, { status: 409, statusText: 'Conflict' });
      expect(ctx.toasts).toEqual([
        {
          kind: 'error',
          key: 'admin.shell.aboutEntry',
          params: { entry: 'alice', notice: 'admin.users.toast.membershipRefused' },
        },
      ]);
      editor.onMembershipToggle(join);
      ctx.httpTesting.expectNone(url);
      second.flush(true);
      ctx.httpTesting.expectOne(listsUrl('bob')).flush([{ mailingListId: 'list-new' }]);
    });

    it('a change of the first user that is refused late is still told', () => {
      const ctx = setup();
      const editor = openAlice(ctx);
      editor.leaveGroup(group('g-alice'));
      const leave = ctx.httpTesting.expectOne(`${groupsUrl('kc-1')}/g-alice`);
      openBob(ctx);

      leave.flush({ status: 403, detail: 'Not allowed' }, REFUSED);
      expectBob(editor);
      expect(ctx.toasts).toEqual([
        { kind: 'error', key: 'admin.users.toast.groupRefused', params: { detail: 'Not allowed' } },
      ]);
    });

    it('the first user, opened once more, gets the groups as a late Leave left them', () => {
      const ctx = setup();
      const editor = openAlice(ctx);
      editor.leaveGroup(group('g-alice'));
      const leave = ctx.httpTesting.expectOne(`${groupsUrl('kc-1')}/g-alice`);
      show(ctx, undefined);
      show(ctx, { mode: 'edit', user: PERSISTED });
      ctx.httpTesting.expectOne(groupsUrl('kc-1')).flush([group('g-alice')]);
      ctx.httpTesting.expectOne(listsUrl('alice')).flush([]);

      leave.flush({});
      ctx.httpTesting.expectOne(groupsUrl('kc-1')).flush([]);
      expect(editor.userGroups()).toEqual([]);
    });

    it('the last of two list toggles decides, whichever read answers last', () => {
      const ctx = setup();
      const editor = openAlice(ctx);
      const url = (id: string) => `/rest/mailing-lists/mailing-list/${id}/update-status`;
      editor.onMembershipToggle({ list: { mailingListId: 'list-a' }, recipient: true });
      ctx.httpTesting.expectOne(url('list-a')).flush(true);
      const first = ctx.httpTesting.expectOne(listsUrl('alice'));
      editor.onMembershipToggle({ list: { mailingListId: 'list-b' }, recipient: true });
      ctx.httpTesting.expectOne(url('list-b')).flush(true);
      const [second] = ctx.httpTesting.match(listsUrl('alice')).slice(-1);

      second.flush([{ mailingListId: 'list-a' }, { mailingListId: 'list-b' }]);
      late(first, [{ mailingListId: 'list-a' }]);
      expect(editor.memberIds()).toEqual(new Set(['list-a', 'list-b']));
    });

    it('a late refusal of a save of the first user does not release the save of the open one', () => {
      const ctx = setup();
      const editor = openAlice(ctx);
      editor.form.firstName().value.set('Alice');
      editor.save();
      const lateSave = ctx.httpTesting.expectOne('/rest/users/kc-user/kc-1');
      openBob(ctx);
      editor.form.firstName().value.set('Bob');
      editor.save();
      const save = ctx.httpTesting.expectOne('/rest/users/kc-user/kc-2');

      lateSave.flush({ status: 403, detail: 'Not allowed' }, REFUSED);
      expect(editor.saving()).toBe(true);
      expect(ctx.toasts).toEqual([
        {
          kind: 'error',
          key: 'admin.shell.aboutEntry',
          params: { entry: 'alice', notice: 'admin.users.toast.userRefused' },
        },
      ]);
      save.flush({});
    });
  });
});

describe('UserEditor closed while its save runs', () => {
  it('says that the save runs', () => {
    const { fixture, host, httpTesting } = setup();
    const ask = vi
      .spyOn(TestBed.inject(DiscardConfirmService), 'confirmDiscard')
      .mockReturnValue(Promise.resolve(false));
    host.model.set(ADD_MODEL);
    fixture.detectChanges();
    const editor = editorOf(fixture);
    editor.form.username().value.set('alice');
    editor.form.email().value.set('alice@example.org');
    editor.save();
    fixture.detectChanges();
    [...document.querySelectorAll<HTMLButtonElement>('.niord-drawer-panel header button')]
      .at(-1)!
      .click();
    expect(ask).toHaveBeenCalledExactlyOnceWith('shared.discard.saving');
    httpTesting.expectOne('/rest/users/kc-user/').flush({});
  });
});
