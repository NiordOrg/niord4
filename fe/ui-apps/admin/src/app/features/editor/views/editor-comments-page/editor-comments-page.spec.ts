import { signal, type DebugElement } from '@angular/core';
import { type ComponentFixture, TestBed } from '@angular/core/testing';
import { HttpErrorResponse, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { By } from '@angular/platform-browser';
import { ActivatedRoute, convertToParamMap } from '@angular/router';
import { TranslocoService } from '@jsverse/transloco';
import { of, Subject, throwError } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { DomainFacade } from '../../../../core/domain/facades/domain.facade';
import { LanguageService } from '../../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../../core/notifications/notification.service';
import { provideFakeAuthFacade } from '../../../../shared/testing/fake-auth';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import { DomainService } from '../../../../core/domain/services/domain.service';
import type { MessageComment } from '../../../messages/models/message-comment.model';
import type { Message } from '../../../messages/models/message.model';
import { MessagesApiService } from '../../../messages/services/api/messages-api.service';
import { CommentCard } from '../../components/comment-card/comment-card';
import { CommentEditor } from '../../components/comment-editor/comment-editor';
import { TemplateMessageStore } from '../../services/template-message-store';
import { EditorCommentsStore } from '../../services/editor-comments.store';
import { EditorFacade } from '../../services/editor-facade';
import { EditorCommentsPage } from './editor-comments-page';

interface CommentsHandle {
  save(comment: MessageComment, answered?: (saved: boolean) => void): void;
  saveCompose(comment: MessageComment): void;
  acknowledge(comment: MessageComment): void;
  canEdit(comment: MessageComment): boolean;
}

const message: Message = {
  id: 'm-1',
  status: 'DRAFT',
  mainType: 'NW',
  type: 'COASTAL_WARNING',
  messageSeries: { seriesId: 's' },
  parts: [{ type: 'DETAILS', indexNo: 0 }],
  created: 'x',
};

/**
 * Drain the effect scheduler + microtask queue so the comments httpResource resolves (zoneless).
 * Several rounds are needed: the resource's params depend on the message that the load effect sets
 * in the same change-detection pass, so the post-load refetch is one extra signal hop away.
 */
async function settle(): Promise<void> {
  for (let round = 0; round < 5; round++) {
    TestBed.tick();
    await Promise.resolve();
  }
}

async function setup(opts?: {
  admin?: boolean;
  comments?: MessageComment[];
  loadError?: number;
  commentsError?: boolean;
}) {
  const api = {
    editableDetails: vi.fn(() =>
      opts?.loadError
        ? throwError(() => new HttpErrorResponse({ status: opts.loadError }))
        : of(message),
    ),
    createComment: vi.fn((_id: string, comment: MessageComment) => of(comment)),
    updateComment: vi.fn((_id: string, comment: MessageComment) => of(comment)),
    acknowledgeComment: vi.fn(() => of({ id: 'c', comment: '' } as MessageComment)),
  };
  const notify = { error: vi.fn(), success: vi.fn(), info: vi.fn(), warn: vi.fn() };
  const domain = {
    sessionDomain: signal({ domainId: 'd', messageSeries: [{ seriesId: 's', mainType: 'NW' }] }),
    supportsMainType: () => signal(true),
  };
  const route = {
    snapshot: { paramMap: convertToParamMap({ id: 'm-1' }) },
    paramMap: of(convertToParamMap({ id: 'm-1' })),
  };

  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      { provide: DomainService, useValue: { sessionDomain: () => undefined } },
      provideHttpClient(),
      provideHttpClientTesting(),
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideFakeAuthFacade({ isAuthenticated: true, editor: true, admin: opts?.admin ?? false }),
      EditorFacade,
      EditorCommentsStore,
      { provide: DomainFacade, useValue: domain },
      { provide: MessagesApiService, useValue: api },
      { provide: NotificationService, useValue: notify },
      {
        provide: TemplateMessageStore,
        useValue: { consume: vi.fn(), set: vi.fn(), clear: vi.fn() },
      },
      {
        provide: LanguageService,
        useValue: { selectedLanguage: signal('en'), activeLocale: signal('en-GB') },
      },
      { provide: ActivatedRoute, useValue: route },
    ],
  });
  TestBed.inject(TranslocoService).load('en').subscribe();

  const fixture = TestBed.createComponent(EditorCommentsPage);
  fixture.detectChanges();
  await settle();
  const httpMock = TestBed.inject(HttpTestingController);
  // The comments httpResource fires its GET once the message resolves (created draft). Flush it
  // with the scenario's comment list so the thread renders one card per comment.
  for (const req of httpMock.match(
    (r) => r.method === 'GET' && r.url === '/rest/messages/message/m-1/comments',
  )) {
    if (opts?.commentsError) {
      req.flush('down', { status: 503, statusText: 'Service Unavailable' });
    } else {
      req.flush(opts?.comments ?? []);
    }
  }
  await settle();
  const view = fixture.componentInstance as unknown as CommentsHandle;
  return {
    fixture,
    view,
    api,
    facade: TestBed.inject(EditorFacade),
    store: TestBed.inject(EditorCommentsStore),
    httpMock,
  };
}

describe('EditorCommentsPage edit-rights matrix', () => {
  it('a new comment (no id) is editable', async () => {
    const { view } = await setup();
    expect(view.canEdit({ comment: '' })).toBe(true);
  });

  it("the user's own comment is editable", async () => {
    const { view } = await setup();
    expect(view.canEdit({ id: 'c1', comment: 'mine', ownComment: true })).toBe(true);
  });

  it("another user's comment is NOT editable for a non-admin", async () => {
    const { view } = await setup();
    expect(view.canEdit({ id: 'c2', comment: 'theirs', ownComment: false })).toBe(false);
  });

  it("an admin can edit another user's comment", async () => {
    const { view } = await setup({ admin: true });
    expect(view.canEdit({ id: 'c2', comment: 'theirs', ownComment: false })).toBe(true);
  });
});

describe('EditorCommentsPage comment count (drives the tab badge)', () => {
  it('counts EVERY comment, not just the unacknowledged ones', async () => {
    const { store } = await setup({
      comments: [
        { id: 'a', comment: '', acknowledgeDate: undefined },
        { id: 'b', comment: '', acknowledgeDate: '2026-01-01' },
        { id: 'c', comment: '' },
      ],
    });
    expect(store.count()).toBe(3);
  });

  it('is 0 for an empty thread', async () => {
    const { store } = await setup({ comments: [] });
    expect(store.count()).toBe(0);
  });
});

describe('EditorCommentsPage failed read of the thread', () => {
  it('says so, not "no comments", and Retry reads the thread again', async () => {
    const { fixture, httpMock } = await setup({ commentsError: true });
    fixture.detectChanges();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('common.fetchError');
    expect(host.textContent).not.toContain('editor.comments.none');

    host.querySelector<HTMLButtonElement>('[role="alert"] button')?.click();
    await settle();
    httpMock
      .expectOne((r) => r.method === 'GET' && r.url === '/rest/messages/message/m-1/comments')
      .flush([]);
    await settle();
    fixture.detectChanges();
    expect(host.querySelector('[role="alert"]')).toBeNull();
    expect(host.textContent).toContain('editor.comments.none');
  });
});

describe('EditorCommentsPage save / acknowledge routing', () => {
  it('routes a new comment through createComment with the active language', async () => {
    const { view, api } = await setup();
    view.save({ comment: 'hello' });
    expect(api.createComment).toHaveBeenCalledWith('m-1', { comment: 'hello' }, { language: 'en' });
    expect(api.updateComment).not.toHaveBeenCalled();
  });

  it('routes an existing comment through updateComment', async () => {
    const { view, api } = await setup();
    view.save({ id: 'c1', comment: 'edited' });
    expect(api.updateComment).toHaveBeenCalledWith(
      'm-1',
      { id: 'c1', comment: 'edited' },
      { language: 'en' },
    );
    expect(api.createComment).not.toHaveBeenCalled();
  });

  it('acknowledges a comment by id', async () => {
    const { view, api } = await setup();
    view.acknowledge({ id: 'c1', comment: 'x' });
    expect(api.acknowledgeComment).toHaveBeenCalledWith('m-1', 'c1');
  });

  it('ignores an acknowledge for an id-less comment', async () => {
    const { view, api } = await setup();
    view.acknowledge({ comment: 'x' });
    expect(api.acknowledgeComment).not.toHaveBeenCalled();
  });
});

describe('EditorCommentsPage comment rendering', () => {
  it("renders another user's comment body as sanitized HTML (bold kept, script dropped)", async () => {
    const { fixture } = await setup({
      comments: [
        {
          id: 'c2',
          comment: '<b>bold note</b><script>alert(1)</script>',
          user: 'Someone Else',
          created: '2026-01-01',
          ownComment: false,
        },
      ],
    });

    const html = fixture.nativeElement.innerHTML as string;
    expect(html).toContain('<b>bold note</b>');
    expect(html).not.toContain('<script');
  });

  it('renders a plain-text comment verbatim (plain text is valid HTML)', async () => {
    const { fixture } = await setup({
      comments: [{ id: 'c3', comment: 'plain legacy note', user: 'Someone Else', created: 'x' }],
    });
    expect(fixture.nativeElement.textContent).toContain('plain legacy note');
  });
});

describe('EditorCommentsPage compose-draft survival', () => {
  it('a reply/edit save from a card reloads the thread WITHOUT wiping the compose draft', async () => {
    const { view, store, fixture, httpMock } = await setup({
      comments: [{ id: 'a', comment: 'x', user: 'U', created: 't' }],
    });
    const draftBefore = store.composeSeed();

    // A reply emitted by a card (id-less ⇒ create), NOT the compose card.
    view.save({ comment: 'reply text' });
    await settle();
    httpMock
      .match((r) => r.method === 'GET' && r.url === '/rest/messages/message/m-1/comments')
      .forEach((req) => req.flush([{ id: 'a', comment: 'x', user: 'U', created: 't' }]));
    await settle();

    // Same seed reference ⇒ the compose editor was not repopulated (draft preserved).
    expect(store.composeSeed()).toBe(draftBefore);
    expect(fixture.componentInstance).toBeTruthy();
  });

  it('posting from the compose card clears its draft', async () => {
    const { view, store, httpMock } = await setup({ comments: [] });
    const draftBefore = store.composeSeed();

    view.saveCompose({ comment: 'new comment' });
    await settle();
    httpMock
      .match((r) => r.method === 'GET' && r.url === '/rest/messages/message/m-1/comments')
      .forEach((req) => req.flush([]));
    await settle();

    // A FRESH seed object ⇒ the compose editor repopulates blank.
    expect(store.composeSeed()).not.toBe(draftBefore);
    expect(store.composeSeed()).toEqual({ comment: '' });
  });
});

describe('EditorCommentsPage compose draft kept on the store', () => {
  interface ComposeInternals {
    form: CommentEditor['form'];
    formModel(): { comment: string; emailAddresses: readonly string[] };
  }

  /** The bottom "Add comment" editor (the only one: the scenarios' cards are not expanded). */
  function composeEditor(fixture: ComponentFixture<unknown>): ComposeInternals {
    const editors = fixture.debugElement.queryAll(By.directive(CommentEditor));
    return editors[editors.length - 1].componentInstance as ComposeInternals;
  }

  it('keeps a half-typed comment over a tab switch: a new page is filled from the store', async () => {
    const { fixture, store } = await setup({ comments: [] });
    composeEditor(fixture).form.comment().value.set('<p>half typed</p>');
    await settle();
    expect(store.composeDraft()?.comment).toBe('<p>half typed</p>');

    // A switch to another tab destroys the page; the route's store stays.
    fixture.destroy();
    const again = TestBed.createComponent(EditorCommentsPage);
    again.detectChanges();
    await settle();

    expect(composeEditor(again).formModel().comment).toBe('<p>half typed</p>');
    expect(store.hasComposeDraft()).toBe(true);
  });

  it('a reply saved from a card keeps the kept draft', async () => {
    const { view, store, httpMock } = await setup({ comments: [] });
    store.setComposeDraft({ comment: 'draft', emailAddresses: [] });

    view.save({ comment: 'reply text' });
    await settle();
    httpMock
      .match((r) => r.method === 'GET' && r.url === '/rest/messages/message/m-1/comments')
      .forEach((req) => req.flush([]));
    await settle();

    expect(store.composeDraft()?.comment).toBe('draft');
  });

  it("the compose card's own post clears the kept draft", async () => {
    const { view, store, httpMock } = await setup({ comments: [] });
    store.setComposeDraft({ comment: 'new comment', emailAddresses: [] });

    view.saveCompose({ comment: 'new comment' });
    await settle();
    httpMock
      .match((r) => r.method === 'GET' && r.url === '/rest/messages/message/m-1/comments')
      .forEach((req) => req.flush([]));
    await settle();

    expect(store.hasComposeDraft()).toBe(false);
  });

  it('a post answered after another message was opened keeps the draft typed for that one', async () => {
    const { view, store, api, facade } = await setup({ comments: [] });
    const answer = new Subject<MessageComment>();
    api.createComment.mockReturnValueOnce(answer);
    view.saveCompose({ comment: 'new comment' });

    facade.applyLoaded({ ...message, id: 'm-2' });
    await settle();
    store.setComposeDraft({ comment: 'for the second', emailAddresses: [] });
    const seed = store.composeSeed();

    answer.next({ id: 'c', comment: 'new comment' });
    await settle();
    expect(store.composeDraft()?.comment).toBe('for the second');
    expect(store.composeSeed()).toBe(seed);
  });

  it('a failed post keeps the kept draft', async () => {
    const { view, store, api } = await setup({ comments: [] });
    store.setComposeDraft({ comment: 'new comment', emailAddresses: [] });
    api.createComment.mockReturnValueOnce(throwError(() => new HttpErrorResponse({ status: 500 })));

    view.saveCompose({ comment: 'new comment' });
    await settle();

    expect(store.composeDraft()?.comment).toBe('new comment');
  });
});

describe('EditorCommentsPage reload', () => {
  it('refetches the comment thread when the message is reloaded (same id)', async () => {
    const { fixture, facade, httpMock } = await setup({
      comments: [{ id: 'a', comment: 'first', user: 'X', created: 'x' }],
    });
    expect(fixture.nativeElement.textContent).toContain('first');

    // "Reload message" resolves the SAME id — the comments httpResource must still re-fire (it keys
    // on the facade's loadSeq, which bumps on every backend (re)load).
    facade.reload();
    await settle();
    const reqs = httpMock.match(
      (r) => r.method === 'GET' && r.url === '/rest/messages/message/m-1/comments',
    );
    expect(reqs.length).toBeGreaterThan(0);
    reqs.forEach((req) => req.flush([{ id: 'a', comment: 'updated', user: 'X', created: 'x' }]));
    await settle();
    expect(fixture.nativeElement.textContent).toContain('updated');
  });
});

describe('EditorCommentsPage load error panel', () => {
  function query(fixture: { nativeElement: unknown }, testId: string): HTMLElement | null {
    return (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
      `[data-testid="${testId}"]`,
    );
  }

  it('a 403 names the cause and offers the way to Start, not Retry', async () => {
    const { fixture } = await setup({ loadError: 403 });
    fixture.detectChanges();

    expect(query(fixture, 'editor-load-error')?.textContent).toContain(
      'editor.load.error.otherDomain',
    );
    expect(query(fixture, 'editor-load-retry')).toBeNull();
    expect(query(fixture, 'editor-load-to-start')).not.toBeNull();
  });

  it('another load failure keeps Retry', async () => {
    const { fixture } = await setup({ loadError: 500 });
    fixture.detectChanges();

    expect(query(fixture, 'editor-load-error')?.textContent).toContain('editor.load.errorPanel');
    expect(query(fixture, 'editor-load-retry')).not.toBeNull();
    expect(query(fixture, 'editor-load-to-start')).toBeNull();
  });
});

describe('EditorCommentsPage while a comment is being sent', () => {
  interface EditorInternals {
    form: CommentEditor['form'];
    formModel(): { comment: string; emailAddresses: readonly string[] };
  }

  const thread: MessageComment[] = [{ id: 'a', comment: 'first', user: 'U', ownComment: true }];

  function editors(fixture: ComponentFixture<unknown>): DebugElement[] {
    return fixture.debugElement.queryAll(By.directive(CommentEditor));
  }

  /** The bottom "Add comment" editor: the last one on the page. */
  function compose(fixture: ComponentFixture<unknown>): DebugElement {
    return editors(fixture).at(-1)!;
  }

  function button(root: DebugElement, label: string): HTMLButtonElement {
    const found = Array.from(
      (root.nativeElement as HTMLElement).querySelectorAll<HTMLButtonElement>('button'),
    ).find((candidate) => candidate.textContent?.trim() === label);
    if (!found) {
      throw new Error(`no button "${label}"`);
    }
    return found;
  }

  async function type(editor: DebugElement, text: string): Promise<void> {
    (editor.componentInstance as EditorInternals).form.comment().value.set(text);
    await settle();
  }

  function textOf(editor: DebugElement): string {
    return (editor.componentInstance as EditorInternals).formModel().comment;
  }

  /** Open the first card's inline editor and return it. */
  async function openInline(
    fixture: ComponentFixture<unknown>,
    label: string,
  ): Promise<DebugElement> {
    button(fixture.debugElement.query(By.directive(CommentCard)), label).click();
    await settle();
    expect(editors(fixture)).toHaveLength(2);
    return editors(fixture)[0];
  }

  it('sends one comment for a double click, and offers the button again after the answer', async () => {
    const { fixture, api } = await setup({ comments: [] });
    const answer = new Subject<MessageComment>();
    api.createComment.mockReturnValue(answer);
    await type(compose(fixture), '<p>once</p>');
    const post = button(compose(fixture), 'editor.comments.postComment');

    post.click();
    post.click();
    await settle();
    expect(api.createComment).toHaveBeenCalledTimes(1);
    expect(post.disabled).toBe(true);

    answer.next({ id: 'n', comment: '<p>once</p>' });
    await settle();
    expect(textOf(compose(fixture))).toBe('');
    await type(compose(fixture), '<p>next</p>');
    expect(post.disabled).toBe(false);
  });

  it('keeps what is typed while the comment is sent', async () => {
    const { fixture, api, store } = await setup({ comments: [] });
    const answer = new Subject<MessageComment>();
    api.createComment.mockReturnValue(answer);
    await type(compose(fixture), '<p>one</p>');
    button(compose(fixture), 'editor.comments.postComment').click();

    await type(compose(fixture), '<p>one and more</p>');
    answer.next({ id: 'n', comment: '<p>one</p>' });
    await settle();

    expect(textOf(compose(fixture))).toBe('<p>one and more</p>');
    expect(store.composeDraft()?.comment).toBe('<p>one and more</p>');
    expect(button(compose(fixture), 'editor.comments.postComment').disabled).toBe(false);
  });

  it('keeps the text and offers the button again when the comment is refused', async () => {
    const { fixture, api } = await setup({ comments: [] });
    const answer = new Subject<MessageComment>();
    api.createComment.mockReturnValue(answer);
    await type(compose(fixture), '<p>one</p>');
    button(compose(fixture), 'editor.comments.postComment').click();
    await settle();

    answer.error(new HttpErrorResponse({ status: 500 }));
    await settle();

    expect(textOf(compose(fixture))).toBe('<p>one</p>');
    expect(button(compose(fixture), 'editor.comments.postComment').disabled).toBe(false);
  });

  it('does not offer a comment again on a return to the tab before its answer', async () => {
    const { fixture, api } = await setup({ comments: [] });
    const answer = new Subject<MessageComment>();
    api.createComment.mockReturnValue(answer);
    await type(compose(fixture), '<p>once</p>');
    button(compose(fixture), 'editor.comments.postComment').click();

    fixture.destroy();
    const again = TestBed.createComponent(EditorCommentsPage);
    again.autoDetectChanges();
    await settle();
    expect(button(compose(again), 'editor.comments.postComment').disabled).toBe(true);

    answer.next({ id: 'n', comment: '<p>once</p>' });
    await settle();
    expect(textOf(compose(again))).toBe('');
  });

  it('a comment on its way does not hold up a comment on another message', async () => {
    const { fixture, api, facade } = await setup({ comments: [] });
    api.createComment.mockReturnValue(new Subject<MessageComment>());
    await type(compose(fixture), '<p>first message</p>');
    button(compose(fixture), 'editor.comments.postComment').click();

    facade.applyLoaded({ ...message, id: 'm-2' });
    await settle();
    await type(compose(fixture), '<p>second message</p>');
    button(compose(fixture), 'editor.comments.postComment').click();

    expect(api.createComment).toHaveBeenCalledTimes(2);
    expect(api.createComment.mock.calls[1][0]).toBe('m-2');
  });

  for (const { action, save, call } of [
    {
      action: 'editor.comments.reply',
      save: 'editor.comments.postComment',
      call: 'createComment',
    },
    { action: 'editor.comments.edit', save: 'editor.comments.save', call: 'updateComment' },
  ] as const) {
    it(`${action}: stays open until the answer, is sent once, and closes when it is saved`, async () => {
      const { fixture, api } = await setup({ comments: thread });
      const answer = new Subject<MessageComment>();
      api[call].mockReturnValue(answer);
      const inline = await openInline(fixture, action);
      await type(inline, '<p>typed</p>');

      button(inline, save).click();
      button(inline, save).click();
      await settle();
      expect(api[call]).toHaveBeenCalledTimes(1);
      expect(editors(fixture)).toHaveLength(2);
      expect(button(inline, save).disabled).toBe(true);

      answer.next({ id: 'n', comment: '<p>typed</p>' });
      await settle();
      expect(editors(fixture)).toHaveLength(1);
    });

    it(`${action}: keeps the typed text when it is refused`, async () => {
      const { fixture, api } = await setup({ comments: thread });
      api[call].mockReturnValue(throwError(() => new HttpErrorResponse({ status: 500 })));
      const inline = await openInline(fixture, action);
      await type(inline, '<p>typed</p>');

      button(inline, save).click();
      await settle();

      expect(editors(fixture)).toHaveLength(2);
      expect(textOf(editors(fixture)[0])).toBe('<p>typed</p>');
      expect(button(editors(fixture)[0], save).disabled).toBe(false);
    });

    it(`${action}: keeps what is typed while it is sent`, async () => {
      const { fixture, api } = await setup({ comments: thread });
      const answer = new Subject<MessageComment>();
      api[call].mockReturnValue(answer);
      const inline = await openInline(fixture, action);
      await type(inline, '<p>typed</p>');
      button(inline, save).click();
      await settle();

      await type(inline, '<p>typed and more</p>');
      answer.next({ id: 'n', comment: '<p>typed</p>' });
      await settle();

      expect(editors(fixture)).toHaveLength(2);
      expect(textOf(editors(fixture)[0])).toBe('<p>typed and more</p>');
      expect(button(editors(fixture)[0], save).disabled).toBe(false);

      // The next press sends all the field holds, so a change replaces the stored text whole.
      button(editors(fixture)[0], save).click();
      expect(api[call]).toHaveBeenCalledTimes(2);
      expect(api[call].mock.lastCall?.[1]).toMatchObject({ comment: '<p>typed and more</p>' });
    });
  }
});
