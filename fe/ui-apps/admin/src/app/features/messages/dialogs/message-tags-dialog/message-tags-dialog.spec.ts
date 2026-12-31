import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { HttpErrorResponse, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TranslocoService } from '@jsverse/transloco';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { of, Subject, throwError } from 'rxjs';

import en from '../../../../../../../../languages/en/i18n/admin/en.json';
import { NotificationService } from '../../../../core/notifications/notification.service';
import { ConfirmService } from '../../../../shared/services/confirm.service';
import { LastTagSelectionService } from '../../services/last-tag-selection.service';
import { TAG_SEARCH_LIMIT, TagsApiService } from '../../services/api/tags-api.service';
import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { Drawer } from '../../../../shared/components/drawer/drawer';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import { provideFakeAuthFacade } from '../../../../shared/testing/fake-auth';
import { provideFakeMessageTagActions } from '../../testing/fake-message-tag-actions';
import { MessageTagsDialog } from './message-tags-dialog';
import { MessageTagsDialogService } from './message-tags-dialog.service';
import type { MessageTag } from '../../../../shared/models/message-tag.model';

function mkTag(opts: Partial<MessageTag> = {}): MessageTag {
  return {
    tagId: 't1',
    name: 'Tag 1',
    type: 'PRIVATE',
    messageCount: 0,
    locked: false,
    ...opts,
  };
}

interface SetupOptions {
  readonly isLoggedIn?: boolean;
  readonly admin?: boolean;
  readonly sysadmin?: boolean;
  readonly tags?: MessageTag[];
  readonly searchError?: boolean;
  readonly lastSelection?: MessageTag;
}

function setup(opts: SetupOptions = {}) {
  const getTagsByIds = vi.fn(() => of([] as MessageTag[]));
  const createMessageTag = vi.fn(() => of(mkTag()));
  const updateMessageTag = vi.fn(() => of(mkTag()));
  const deleteMessageTag = vi.fn(() => of(undefined));
  const clearMessageTagMessages = vi.fn(() => of(undefined));
  const unlockMessageTag = vi.fn(() => of(mkTag()));
  // searchTags now runs through the dialog's httpResource → HttpClient, so it is exercised via
  // HttpTestingController (not this mock). Only getTagsByIds + the mutations stay on the api.
  const api = {
    getTagsByIds,
    createMessageTag,
    updateMessageTag,
    deleteMessageTag,
    clearMessageTagMessages,
    unlockMessageTag,
  } as unknown as TagsApiService;

  const saveLastSelection = vi.fn();
  const clearLastSelection = vi.fn();
  const lastTag = {
    saveLastSelection,
    getLastSelection: () => () => opts.lastSelection,
    clearLastSelection,
  } as unknown as LastTagSelectionService;

  const error = vi.fn();
  const success = vi.fn();
  const notifications = { error, success } as unknown as NotificationService;

  const confirmAccept = vi.fn();

  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      provideHttpClient(),
      provideHttpClientTesting(),
      provideFakeAuthFacade({
        isAuthenticated: opts.isLoggedIn ?? true,
        editor: opts.isLoggedIn ?? true,
        admin: opts.admin ?? false,
        sysadmin: opts.sysadmin ?? false,
      }),
      {
        provide: APP_CONFIG,
        useValue: {
          apiBaseUrl: '/rest',
          appName: 'Niord',
          documentationUrl: 'https://docs.example',
          keycloak: { url: '/auth', realm: 'niord', clientId: 'niord-web' },
        },
      },
      { provide: TagsApiService, useValue: api },
      { provide: LastTagSelectionService, useValue: lastTag },
      { provide: NotificationService, useValue: notifications },
      provideFakeMessageTagActions(),
    ],
  });

  const dialogService = TestBed.inject(MessageTagsDialogService);
  const fixture = TestBed.createComponent(MessageTagsDialog);
  // The component declares `providers: [ConfirmService]` to scope its confirm to
  // its own <app-confirm> mount. Grab the resolved instance and auto-accept both
  // intents so `deleteTag`/`unlockTag` resolve synchronously without rendering the
  // overlay (the request-bus is driven directly).
  const confirmService = fixture.debugElement.injector.get(ConfirmService);
  vi.spyOn(confirmService, 'confirmDestructive').mockImplementation((opts) => {
    confirmAccept();
    opts.accept?.();
  });
  vi.spyOn(confirmService, 'confirmNeutral').mockImplementation((opts) => {
    confirmAccept();
    opts.accept?.();
  });
  fixture.detectChanges();
  const httpMock = TestBed.inject(HttpTestingController);
  return {
    fixture,
    comp: fixture.componentInstance,
    dialogService,
    api,
    httpMock,
    createMessageTag,
    updateMessageTag,
    deleteMessageTag,
    clearMessageTagMessages,
    unlockMessageTag,
    saveLastSelection,
    clearLastSelection,
    notifyError: error,
    notifySuccess: success,
    confirmAccept,
  };
}

async function settle(): Promise<void> {
  TestBed.tick();
  await Promise.resolve();
  TestBed.tick();
  await Promise.resolve();
}

interface DraftAccess {
  draft: () => { mode: 'new' | 'edit'; tagId: string | null } | null;
  dirty: () => boolean;
  addTag: () => void;
  editTag: (t: MessageTag) => void;
  copyTag: (t: MessageTag) => void;
  cancelEdit: () => void;
  isEditingRow: (t: MessageTag) => boolean;
  form: MessageTagsDialog['form'];
  setTagType: (t: MessageTag['type']) => void;
  saveTag: () => void;
  newRowId: string;
}

describe('MessageTagsDialog — inline-row editing', () => {
  beforeEach(() => undefined);

  it('starts with no draft (clean)', () => {
    const { comp } = setup();
    const c = comp as unknown as DraftAccess;
    expect(c.draft()).toBeNull();
    expect(c.dirty()).toBe(false);
  });

  it('addTag() opens a new draft (dirty) editing the sentinel top row', () => {
    const { comp } = setup();
    const c = comp as unknown as DraftAccess;
    c.addTag();
    expect(c.draft()?.mode).toBe('new');
    expect(c.dirty()).toBe(true);
    expect(c.form.name().disabled()).toBe(false);
    expect(c.isEditingRow(mkTag({ tagId: c.newRowId }))).toBe(true);
  });

  it('editTag() edits the row in place and disables the (identity) name control', () => {
    const { comp } = setup();
    const c = comp as unknown as DraftAccess;
    c.editTag(mkTag({ tagId: 'X', name: 'Foo' }));
    expect(c.draft()).toEqual({ mode: 'edit', tagId: 'X' });
    expect(c.form.name().disabled()).toBe(true);
    expect(c.form.name().value()).toBe('Foo');
    expect(c.isEditingRow(mkTag({ tagId: 'X' }))).toBe(true);
    expect(c.isEditingRow(mkTag({ tagId: 'other' }))).toBe(false);
  });

  it('copyTag() opens a NEW draft (blank id) prefilled, name editable, lock cleared', () => {
    const { comp } = setup();
    const c = comp as unknown as DraftAccess;
    c.copyTag(mkTag({ tagId: 'src', name: 'Foo', locked: true }));
    expect(c.draft()).toEqual({ mode: 'new', tagId: null });
    expect(c.form.name().disabled()).toBe(false);
    expect(c.form.locked().value()).toBe(false);
  });

  it('cancelEdit() drops the draft (clean again)', () => {
    const { comp } = setup();
    const c = comp as unknown as DraftAccess;
    c.addTag();
    c.cancelEdit();
    expect(c.draft()).toBeNull();
    expect(c.dirty()).toBe(false);
  });

  it('sorting is frozen while editing so the open editor row cannot be filtered away', () => {
    const { comp } = setup();
    const c = comp as unknown as DraftAccess & {
      toggleSort: (f: string) => void;
      sortBy: () => string;
    };
    const before = c.sortBy();
    c.editTag(mkTag({ tagId: 'X', name: 'Foo' }));
    c.toggleSort('TYPE');
    expect(c.sortBy()).toBe(before);
  });
});

describe('MessageTagsDialog — list', () => {
  it('fetches tags when the drawer is opened', async () => {
    const { dialogService, httpMock } = setup({ tags: [mkTag()] });
    dialogService.open();
    await settle();
    const req = httpMock.expectOne((r) => r.method === 'GET' && r.url === '/rest/tags/search');
    expect(req.request.params.get('sortBy')).toBe('NAME');
    expect(req.request.params.get('locked')).toBe('false');
    req.flush([mkTag()]);
  });

  it('saveTag() creates a new tag then clears the draft', async () => {
    const { dialogService, comp, createMessageTag } = setup({ tags: [mkTag()] });
    dialogService.open();
    await settle();
    const c = comp as unknown as DraftAccess;
    c.addTag();
    c.form.name().value.set('Fresh');
    c.saveTag();
    expect(createMessageTag).toHaveBeenCalled();
    expect(c.draft()).toBeNull();
  });
});

describe('MessageTagsDialog — CRUD', () => {
  it('deleteTag invokes API + reloads', async () => {
    const { dialogService, comp, deleteMessageTag } = setup({ tags: [mkTag()] });
    dialogService.open();
    await settle();
    (comp as unknown as { deleteTag: (t: MessageTag) => void }).deleteTag(mkTag({ tagId: 'x' }));
    expect(deleteMessageTag).toHaveBeenCalledWith('x');
  });

  it('deleteTag clears the last-selection when the deleted tag was last-selected', async () => {
    const last = mkTag({ tagId: 'last-1' });
    const { dialogService, comp, clearLastSelection } = setup({
      tags: [last],
      lastSelection: last,
    });
    dialogService.open();
    await settle();
    (comp as unknown as { deleteTag: (t: MessageTag) => void }).deleteTag(last);
    expect(clearLastSelection).toHaveBeenCalledTimes(1);
  });

  it('deleteTag leaves last-selection untouched when a different tag is deleted', async () => {
    const last = mkTag({ tagId: 'last-1' });
    const other = mkTag({ tagId: 'other' });
    const { dialogService, comp, clearLastSelection } = setup({
      tags: [last, other],
      lastSelection: last,
    });
    dialogService.open();
    await settle();
    (comp as unknown as { deleteTag: (t: MessageTag) => void }).deleteTag(other);
    expect(clearLastSelection).not.toHaveBeenCalled();
  });

  it('clearTagMessages invokes API', async () => {
    const { dialogService, comp, clearMessageTagMessages } = setup({ tags: [mkTag()] });
    dialogService.open();
    await settle();
    (comp as unknown as { clearTagMessages: (t: MessageTag) => void }).clearTagMessages(
      mkTag({ tagId: 'x' }),
    );
    expect(clearMessageTagMessages).toHaveBeenCalledWith('x');
  });

  it.each(['DOMAIN', 'PUBLIC'] as const)(
    'clearing a shared tag (%s) asks first, and clears on accept only',
    async (type) => {
      const env = setup({ tags: [mkTag()] });
      const confirm = env.fixture.debugElement.injector.get(ConfirmService);
      let accept: (() => void) | undefined;
      vi.spyOn(confirm, 'confirmDestructive').mockImplementation((opts) => {
        accept = opts.accept;
      });
      env.dialogService.open();
      await settle();

      (env.comp as unknown as { clearTagMessages: (t: MessageTag) => void }).clearTagMessages(
        mkTag({ tagId: 'x', type, messageCount: 3 }),
      );
      expect(env.clearMessageTagMessages).not.toHaveBeenCalled();
      expect(accept).toBeDefined();

      accept?.();
      expect(env.clearMessageTagMessages).toHaveBeenCalledWith('x');
    },
  );

  it('clearing a private tag asks nothing', async () => {
    const { dialogService, comp, clearMessageTagMessages, confirmAccept } = setup();
    dialogService.open();
    await settle();
    (comp as unknown as { clearTagMessages: (t: MessageTag) => void }).clearTagMessages(
      mkTag({ tagId: 'mine', messageCount: 3 }),
    );
    expect(confirmAccept).not.toHaveBeenCalled();
    expect(clearMessageTagMessages).toHaveBeenCalledWith('mine');
  });

  it('unlockTag asks for confirmation and unlocks on accept', async () => {
    const { dialogService, comp, unlockMessageTag, confirmAccept } = setup({ tags: [mkTag()] });
    dialogService.open();
    await settle();
    (comp as unknown as { unlockTag: (t: MessageTag) => void }).unlockTag(
      mkTag({ tagId: 'x', type: 'DOMAIN', locked: true }),
    );
    expect(confirmAccept).toHaveBeenCalled();
    expect(unlockMessageTag).toHaveBeenCalledWith('x');
  });
});

describe('MessageTagsDialog — errors', () => {
  it('fetch error fires the single CRUD error toast', async () => {
    const { dialogService, notifyError, httpMock } = setup({ searchError: true });
    dialogService.open();
    await settle();
    httpMock
      .expectOne((r) => r.method === 'GET' && r.url === '/rest/tags/search')
      .flush('boom', { status: 500, statusText: 'Server Error' });
    await settle();
    expect(notifyError).toHaveBeenCalledWith('messages.tags.dialog.error');
  });
});

interface TypeAccess extends DraftAccess {
  canChangeType: () => boolean;
  editingType: () => MessageTag['type'];
}

/** Open the drawer, list `tags` and render; the edit row then shows its type control. */
async function openWith(env: ReturnType<typeof setup>, tags: MessageTag[]): Promise<void> {
  env.dialogService.open();
  await settle();
  env.httpMock.expectOne((r) => r.method === 'GET' && r.url === '/rest/tags/search').flush(tags);
  await settle();
  env.fixture.detectChanges();
}

// The drawer's body is portaled to the CDK overlay container, so the edit row is queried there.
function typeGroup(): HTMLElement | null {
  return document.querySelector<HTMLElement>('[data-testid="tag-edit-type"]');
}

function typeButtons(): HTMLButtonElement[] {
  return Array.from(typeGroup()?.querySelectorAll<HTMLButtonElement>('button') ?? []);
}

function typeHint(): HTMLElement | null {
  return document.querySelector<HTMLElement>('[data-testid="tag-edit-type-hint"]');
}

describe('MessageTagsDialog — who may change a tag type (TAG4)', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  for (const type of ['DOMAIN', 'PUBLIC'] as const) {
    it(`a user who is not an administrator cannot change the type of a ${type.toLowerCase()} tag`, async () => {
      const env = setup();
      const tag = mkTag({ tagId: 'shared', name: 'Shared', type });
      await openWith(env, [tag]);
      const c = env.comp as unknown as TypeAccess;
      c.editTag(tag);
      env.fixture.detectChanges();

      expect(c.canChangeType()).toBe(false);
      const buttons = typeButtons();
      expect(buttons.length).toBe(3);
      expect(buttons.every((b) => b.disabled)).toBe(true);
      const hint = typeHint();
      expect(hint?.textContent?.trim()).toBe('messages.tags.dialog.edit.typeAdminOnly');
      expect(hint?.id).toBeTruthy();
      expect(typeGroup()?.getAttribute('aria-describedby')).toBe(hint?.id);

      // A call that gets past the disabled buttons changes nothing either.
      c.setTagType('PRIVATE');
      expect(c.editingType()).toBe(type);
      env.httpMock.match(() => true);
    });
  }

  it('the owner of a private tag can still change its type', async () => {
    const env = setup();
    const tag = mkTag({ tagId: 'mine', name: 'Mine', type: 'PRIVATE' });
    await openWith(env, [tag]);
    const c = env.comp as unknown as TypeAccess;
    c.editTag(tag);
    env.fixture.detectChanges();

    expect(c.canChangeType()).toBe(true);
    expect(typeButtons().length).toBe(3);
    expect(typeButtons().some((b) => b.disabled)).toBe(false);
    expect(typeHint()).toBeNull();
    expect(typeGroup()?.hasAttribute('aria-describedby')).toBe(false);
    c.setTagType('DOMAIN');
    expect(c.editingType()).toBe('DOMAIN');
    env.httpMock.match(() => true);
  });

  for (const role of ['admin', 'sysadmin'] as const) {
    it(`${role === 'admin' ? 'an admin' : 'a sysadmin'} can change the type of a shared tag`, async () => {
      const env = setup({ [role]: true });
      const tag = mkTag({ tagId: 'shared', name: 'Shared', type: 'PUBLIC' });
      await openWith(env, [tag]);
      const c = env.comp as unknown as TypeAccess;
      c.editTag(tag);
      env.fixture.detectChanges();

      expect(c.canChangeType()).toBe(true);
      expect(typeButtons().length).toBe(3);
      expect(typeButtons().some((b) => b.disabled)).toBe(false);
      expect(typeHint()).toBeNull();
      c.setTagType('DOMAIN');
      expect(c.editingType()).toBe('DOMAIN');
      env.httpMock.match(() => true);
    });
  }

  it('a new tag, a duplicate of a shared one included, takes any type', () => {
    const env = setup();
    const c = env.comp as unknown as TypeAccess;
    c.addTag();
    expect(c.canChangeType()).toBe(true);
    c.copyTag(mkTag({ tagId: 'src', name: 'Shared', type: 'PUBLIC' }));
    expect(c.canChangeType()).toBe(true);
    c.setTagType('PRIVATE');
    expect(c.editingType()).toBe('PRIVATE');
  });

  it('saving a shared tag as a user who is not an administrator sends its stored type', () => {
    const env = setup();
    const c = env.comp as unknown as TypeAccess;
    c.editTag(mkTag({ tagId: 'shared', name: 'Shared', type: 'DOMAIN' }));
    c.setTagType('PRIVATE');
    c.form.locked().value.set(true);
    c.saveTag();
    expect(env.updateMessageTag).toHaveBeenCalledWith(
      expect.objectContaining({ tagId: 'shared', type: 'DOMAIN', locked: true }),
    );
  });
});

describe('MessageTagsDialog — a refused save', () => {
  it("shows the backend's reason and keeps the row open", () => {
    const env = setup();
    env.updateMessageTag.mockReturnValueOnce(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            statusText: 'Bad Request',
            error: { status: 400, detail: 'A domain tag needs a domain' },
          }),
      ),
    );
    const c = env.comp as unknown as TypeAccess;
    c.editTag(mkTag({ tagId: 'mine', name: 'Mine', type: 'PRIVATE' }));
    c.setTagType('DOMAIN');
    c.saveTag();
    expect(env.notifyError).toHaveBeenCalledWith('messages.tags.dialog.refused', {
      detail: 'A domain tag needs a domain',
    });
    expect(c.draft()).toEqual({ mode: 'edit', tagId: 'mine' });
  });

  it('a 403 with a reason shows that reason too', () => {
    const env = setup();
    env.createMessageTag.mockReturnValueOnce(
      throwError(
        () =>
          new HttpErrorResponse({
            status: 403,
            statusText: 'Forbidden',
            error: { status: 403, detail: 'The tag belongs to another domain' },
          }),
      ),
    );
    const c = env.comp as unknown as TypeAccess;
    c.addTag();
    c.form.name().value.set('Fresh');
    c.saveTag();
    expect(env.notifyError).toHaveBeenCalledWith('messages.tags.dialog.refused', {
      detail: 'The tag belongs to another domain',
    });
  });

  it('an error without a reason keeps the general error text', () => {
    const env = setup();
    env.createMessageTag.mockReturnValueOnce(
      throwError(() => new HttpErrorResponse({ status: 500, statusText: 'Server Error' })),
    );
    const c = env.comp as unknown as TypeAccess;
    c.addTag();
    c.form.name().value.set('Fresh');
    c.saveTag();
    expect(env.notifyError).toHaveBeenCalledWith('messages.tags.dialog.error');
    expect(c.draft()).toEqual({ mode: 'new', tagId: null });
  });
});

describe("MessageTagsDialog — a locked private tag is its owner's", () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  const button = (title: string) =>
    document.querySelector<HTMLButtonElement>(`button[title="${title}"]`);
  const UNLOCK = 'messages.tags.dialog.action.unlock';
  const DELETE = 'messages.tags.dialog.action.delete';

  it('its owner unlocks it with an ordinary change, which keeps the rest of the tag', async () => {
    const env = setup();
    await openWith(env, [
      mkTag({ tagId: 'mine', name: 'Mine', locked: true, expiryDate: '2027-01-31T12:00:00.000Z' }),
    ]);

    button(UNLOCK)?.click();

    expect(env.confirmAccept).toHaveBeenCalled();
    expect(env.updateMessageTag).toHaveBeenCalledWith({
      tagId: 'mine',
      name: 'Mine',
      type: 'PRIVATE',
      locked: false,
      expiryDate: '2027-01-31T12:00:00.000Z',
    });
    // The unlock address is the administrator's: it refuses the owner.
    expect(env.unlockMessageTag).not.toHaveBeenCalled();
    env.httpMock.match(() => true);
  });

  it('its owner deletes it', async () => {
    const env = setup();
    await openWith(env, [mkTag({ tagId: 'mine', name: 'Mine', locked: true })]);

    button(DELETE)?.click();

    expect(env.deleteMessageTag).toHaveBeenCalledWith('mine');
    env.httpMock.match(() => true);
  });

  it('a locked shared tag still offers nothing to a user who is not an administrator', async () => {
    const env = setup();
    await openWith(env, [mkTag({ tagId: 'shared', type: 'DOMAIN', locked: true })]);

    expect(button(UNLOCK)).toBeNull();
    expect(button(DELETE)).toBeNull();
    env.httpMock.match(() => true);
  });
});

describe('MessageTagsDialog — a public tag of another domain', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  const titles = () =>
    Array.from(document.querySelectorAll('tbody button')).map(
      (el) => el.getAttribute('title') ?? el.textContent?.trim(),
    );
  const ACTION = 'messages.tags.dialog.action';

  it('is listed without clear, edit and delete; it can still be copied', async () => {
    const env = setup();
    await openWith(env, [mkTag({ type: 'PUBLIC', messageCount: 3, otherDomain: true })]);

    expect(document.querySelector('tbody')?.textContent).toContain('Tag 1');
    expect(titles()).toEqual([`${ACTION}.copy`]);
    env.httpMock.match(() => true);
  });

  it('is not offered to an administrator for unlocking, which its domain does', async () => {
    const env = setup({ admin: true });
    await openWith(env, [mkTag({ type: 'PUBLIC', locked: true, otherDomain: true })]);

    expect(titles()).toEqual([]);
    env.httpMock.match(() => true);
  });

  it('a public tag of the current domain keeps them all', async () => {
    const env = setup();
    await openWith(env, [mkTag({ type: 'PUBLIC', messageCount: 3 })]);

    expect(titles()).toEqual(
      ['clear', 'edit', 'copy', 'delete'].map((action) => `${ACTION}.${action}`),
    );
    env.httpMock.match(() => true);
  });
});

describe('MessageTagsDialog — more tags than one answer holds', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  const notice = () => document.querySelector('[data-testid="tags-truncated"]');
  const manyTags = (count: number) =>
    Array.from({ length: count }, (_, i) => mkTag({ tagId: `t${i}`, name: `Tag ${i}` }));

  it('asks for as many tags as the backend gives', async () => {
    const { dialogService, httpMock } = setup();
    dialogService.open();
    await settle();
    const req = httpMock.expectOne((r) => r.url === '/rest/tags/search');
    expect(req.request.params.get('limit')).toBe('1000');
    req.flush([]);
  });

  it('says so when the list is cut', async () => {
    const env = setup();
    TestBed.inject(TranslocoService).setTranslation(en, 'en');
    await openWith(env, manyTags(TAG_SEARCH_LIMIT));
    expect(notice()?.textContent).toContain('Only the first 1,000 tags are listed;');
    env.httpMock.match(() => true);
  });

  it('says nothing when the list is whole', async () => {
    const env = setup();
    await openWith(env, manyTags(120));
    expect(notice()).toBeNull();
    env.httpMock.match(() => true);
  });
});

describe('MessageTagsDialog — the Type column', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  it("names each tag's type by the label of its type button, not by its code", async () => {
    const env = setup();
    await openWith(env, [
      mkTag({ tagId: 'a', name: 'A', type: 'PRIVATE' }),
      mkTag({ tagId: 'b', name: 'B', type: 'DOMAIN' }),
      mkTag({ tagId: 'c', name: 'C', type: 'PUBLIC' }),
    ]);

    const cells = Array.from(document.querySelectorAll('[data-testid="tag-type"]')).map((el) =>
      el.textContent?.trim(),
    );
    expect(cells).toEqual([
      'messages.tags.dialog.filter.type.private',
      'messages.tags.dialog.filter.type.domain',
      'messages.tags.dialog.filter.type.public',
    ]);
    env.httpMock.match(() => true);
  });
});

describe('MessageTagsDialog — a save that takes a while', () => {
  type SaveAccess = DraftAccess & { saveDisabled: () => boolean };

  function saving() {
    const env = setup();
    const answers: Subject<MessageTag>[] = [];
    const answerLater = () => {
      const answer = new Subject<MessageTag>();
      answers.push(answer);
      return answer.asObservable();
    };
    env.createMessageTag.mockImplementation(answerLater as never);
    env.updateMessageTag.mockImplementation(answerLater as never);
    const c = env.comp as unknown as SaveAccess;
    c.addTag();
    c.form.name().value.set('First');
    c.saveTag();
    return { ...env, c, answers };
  }

  it('says that the tag is saved, once the answer is there', () => {
    const { notifySuccess, notifyError, answers } = saving();
    expect(notifySuccess).not.toHaveBeenCalled();
    answers[0].next(mkTag());
    expect(notifySuccess).toHaveBeenCalledExactlyOnceWith('messages.tags.dialog.saved');
    expect(notifyError).not.toHaveBeenCalled();
  });

  it('says so for a changed tag too', () => {
    const { comp, updateMessageTag, notifySuccess } = setup();
    const c = comp as unknown as SaveAccess;
    c.editTag(mkTag());
    c.form.locked().value.set(true);
    c.saveTag();
    expect(updateMessageTag).toHaveBeenCalledTimes(1);
    expect(notifySuccess).toHaveBeenCalledExactlyOnceWith('messages.tags.dialog.saved');
  });

  it('says so when the drawer was closed, and the page left, before the answer', () => {
    const { comp, dialogService, fixture, notifySuccess, answers } = saving();
    dialogService.open();
    (comp as unknown as { onClose(): void }).onClose();
    expect(dialogService.visible()).toBe(false);
    fixture.destroy();
    answers[0].next(mkTag());
    expect(notifySuccess).toHaveBeenCalledExactlyOnceWith('messages.tags.dialog.saved');
  });

  it('a failed save gives no success notice', () => {
    const { notifySuccess, notifyError, answers } = saving();
    answers[0].error(new HttpErrorResponse({ status: 500 }));
    expect(notifyError).toHaveBeenCalledWith('messages.tags.dialog.error');
    expect(notifySuccess).not.toHaveBeenCalled();
  });

  it('sends a tag once, however often Save or Enter is pressed', () => {
    const { c, createMessageTag } = saving();
    expect(c.saveDisabled()).toBe(true);
    c.saveTag();
    expect(createMessageTag).toHaveBeenCalledTimes(1);
  });

  it('tells the drawer that the save runs, so that closing it says so', () => {
    const { c, fixture, answers } = saving();
    const shell = fixture.debugElement.query(By.directive(Drawer)).componentInstance as Drawer;
    fixture.detectChanges();
    expect(shell.saving()).toBe(true);
    answers[0].error(new HttpErrorResponse({ status: 500 }));
    fixture.detectChanges();
    expect(shell.saving()).toBe(false);
    expect(c.saveDisabled()).toBe(false);
  });

  it('can be sent again after a refusal', () => {
    const { c, createMessageTag, answers } = saving();
    answers[0].error(new HttpErrorResponse({ status: 500 }));
    expect(c.saveDisabled()).toBe(false);
    c.saveTag();
    expect(createMessageTag).toHaveBeenCalledTimes(2);
  });

  it('leaves a new row opened meanwhile as it is, and lets it be saved', () => {
    const { c, createMessageTag, answers } = saving();
    c.cancelEdit();
    c.addTag();
    c.form.name().value.set('Second');
    expect(c.saveDisabled()).toBe(false);

    answers[0].next(mkTag());
    expect(c.draft()?.mode).toBe('new');
    expect(c.form.name().value()).toBe('Second');

    c.saveTag();
    expect(createMessageTag).toHaveBeenCalledTimes(2);
    answers[1].next(mkTag());
    expect(c.draft()).toBeNull();
  });

  it('an earlier answer does not let the row that is being saved be sent twice', () => {
    const { c, updateMessageTag, answers } = saving();
    c.cancelEdit();
    c.editTag(mkTag({ tagId: 'other' }));
    c.form.locked().value.set(true);
    c.saveTag();
    answers[0].next(mkTag());
    c.saveTag();
    expect(updateMessageTag).toHaveBeenCalledTimes(1);
    expect(c.draft()).toEqual({ mode: 'edit', tagId: 'other' });
  });
});
