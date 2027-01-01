import { Location } from '@angular/common';
import { Component, inject, type OnDestroy, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import {
  ActivatedRoute,
  provideRouter,
  Router,
  RouterOutlet,
  withRouterConfig,
} from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { of, Subject } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { AuthFacade } from '../../../../core/auth/facades/auth.facade';
import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { DomainFacade } from '../../../../core/domain/facades/domain.facade';
import { LanguageService } from '../../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../../core/notifications/notification.service';
import { DiscardConfirmService } from '../../../../shared/services/discard-confirm.service';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import type { Message } from '../../../messages/models/message.model';
import { MessagesApiService } from '../../../messages/services/api/messages-api.service';
import { LastMessagesViewService } from '../../../messages/services/last-messages-view.service';
import { templateSeedGuard } from '../../guards/template-seed.guard';
import { editorExitGuard, unsavedChangesGuard } from '../../guards/unsaved-changes.guard';
import { EditorCommentsStore } from '../../services/editor-comments.store';
import { type EditorEditType, EditorFacade } from '../../services/editor-facade';
import { TemplateMessageStore } from '../../services/template-message-store';
import { EditorViewHeader } from './editor-view-header';

@Component({ selector: 'app-test-shell', imports: [RouterOutlet], template: `<router-outlet />` })
class Shell implements OnDestroy {
  private readonly facade = inject(EditorFacade);
  ngOnDestroy(): void {
    this.facade.resetWorkingState();
  }
}

/** The Edit tab as far as leaving it goes: it loads by its address, once, and has the header. */
@Component({
  selector: 'app-test-edit-page',
  imports: [EditorViewHeader],
  template: `<app-editor-view-header />`,
})
class EditPage {
  constructor() {
    const { data, paramMap } = inject(ActivatedRoute).snapshot;
    inject(EditorFacade).initForRoute(
      data['editType'] as EditorEditType,
      paramMap.get('id') ?? undefined,
    );
  }
}

@Component({ selector: 'app-test-other-page', template: `elsewhere` })
class OtherPage {}

const stored = (id: string): Message => ({
  id,
  created: '2026-11-01T10:00:00Z',
  status: 'DRAFT',
  mainType: 'NW',
  type: 'LOCAL_WARNING',
  messageSeries: { seriesId: 's' },
});

/** The header on real routes, with the real guards and working state; only the backend is a stub. */
async function setup(url: string) {
  const answer = new Subject<Message>();
  const api = {
    editableDetails: vi.fn((id: string) => of(stored(id))),
    copyMessageTemplate: vi.fn(() => of({ ...stored('copy-1'), created: undefined })),
    newMessageTemplate: vi.fn(() => of({ ...stored('new-1'), created: undefined })),
    adjustEditableMessage: vi.fn((message: Message) => of(message)),
    saveMessage: vi.fn(() => answer),
  };
  const editor = {
    path: 'editor',
    component: Shell,
    canDeactivate: [editorExitGuard],
    children: [
      {
        path: 'edit/:id',
        component: EditPage,
        data: { editType: 'edit' },
        canDeactivate: [unsavedChangesGuard],
      },
      {
        path: 'copy/:id',
        component: EditPage,
        data: { editType: 'copy' },
        canDeactivate: [unsavedChangesGuard],
      },
      {
        path: 'edit',
        component: EditPage,
        data: { editType: 'template' },
        canActivate: [templateSeedGuard],
        canDeactivate: [unsavedChangesGuard],
      },
      { path: '', pathMatch: 'full' as const, component: OtherPage },
    ],
  };
  TestBed.configureTestingModule({
    providers: [
      provideRouter(
        [editor, { path: 'messages', component: OtherPage }],
        withRouterConfig({ canceledNavigationResolution: 'computed' }),
      ),
      provideTestTransloco(),
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', documentationUrl: '' } },
      EditorFacade,
      { provide: EditorCommentsStore, useValue: { hasComposeDraft: () => false } },
      { provide: AuthFacade, useValue: { hasRole: () => signal(true), authFallback: signal('') } },
      {
        provide: DomainFacade,
        useValue: {
          sessionDomain: signal({ domainId: 'd', messageSeries: [{ seriesId: 's' }] }),
          supportsMainType: () => signal(true),
        },
      },
      { provide: MessagesApiService, useValue: api },
      {
        provide: NotificationService,
        useValue: { error: vi.fn(), success: vi.fn(), info: vi.fn(), warn: vi.fn() },
      },
      { provide: LastMessagesViewService, useValue: { lastUrl: () => '/messages' } },
      {
        provide: LanguageService,
        useValue: { modelLanguages: [{ value: 'en' }], selectedLanguage: signal('en') },
      },
    ],
  });
  const router = TestBed.inject(Router);
  const facade = TestBed.inject(EditorFacade);
  router.setUpLocationChangeListener(); // the application's start does it: the browser's Back is heard
  const harness = await RouterTestingHarness.create('/editor');
  if (url === '/editor/edit') {
    TestBed.inject(TemplateMessageStore).set({ id: '', mainType: 'NW' });
  }
  await harness.navigateByUrl(url);

  const settle = async () => {
    // The router and the browser's history answer over several turns. Not `whenStable`: a navigation
    // that waits for its question keeps the application unstable.
    for (let turn = 0; turn < 5; turn++) {
      await new Promise((resolve) => setTimeout(resolve));
      harness.fixture.detectChanges();
    }
  };
  const question = () => TestBed.inject(DiscardConfirmService).bus.active();
  const el = () => harness.fixture.nativeElement as HTMLElement;
  /** Change something, press Save, and start to leave: the question opens over the running save. */
  const saveAndLeave = async (leave: () => void) => {
    facade.patchMessage({ originalInformation: true });
    facade.markUserTouched();
    await settle();
    el().querySelector<HTMLButtonElement>('.btn-primary')!.click();
    leave();
    await settle();
    expect(question()?.message).toBe('editor.header.saveLeaveConfirm');
  };
  const saveAnswers = async () => {
    answer.next(facade.message()!);
    answer.complete();
    await settle();
    expect(facade.saving()).toBe(false);
  };
  const say = async (yes: boolean) => {
    const active = question()!;
    (yes ? active.accept : active.reject!)();
    await settle();
  };
  return { router, facade, el, settle, saveAndLeave, saveAnswers, say };
}

afterEach(() => document.body.replaceChildren());

describe('EditorViewHeader: a save that ends while the question about leaving is open', () => {
  it.each(['/editor/edit/m-1', '/editor/copy/m-1'])(
    'Yes on %s goes where the editor was going',
    async (url) => {
      const { router, el, saveAndLeave, saveAnswers, say } = await setup(url);
      await saveAndLeave(() => el().querySelector<HTMLButtonElement>('.btn-tertiary')!.click());
      await saveAnswers();
      expect(router.url).toBe(url);

      await say(true);
      expect(router.url).toBe('/messages');
    },
  );

  it('Yes to the browser Back from a new message goes to the Start screen', async () => {
    const { router, el, facade, saveAndLeave, saveAnswers, say } = await setup('/editor/edit');
    await saveAndLeave(() => TestBed.inject(Location).back());
    await saveAnswers();
    await say(true);

    expect(router.url).toBe('/editor');
    expect(el().textContent).toContain('elsewhere');
    // Stored by now, so it is not dropped: opened from Start, it is there.
    expect(facade.message()?.created).toBeTruthy();
    expect(facade.hasUnsavedChanges()).toBe(false);
  });

  it.each([
    { url: '/editor/copy/m-1', id: 'copy-1', back: false },
    { url: '/editor/edit', id: 'new-1', back: false },
    { url: '/editor/edit', id: 'new-1', back: true },
  ])('No keeps the message, at the address it has now: $url, Back $back', async (way) => {
    const { router, facade, saveAndLeave, saveAnswers, say } = await setup(way.url);
    const location = TestBed.inject(Location);
    await saveAndLeave(() => (way.back ? location.back() : void router.navigateByUrl('/messages')));
    await saveAnswers();
    await say(false);

    expect(router.url).toBe(`/editor/edit/${way.id}`);
    expect(location.path()).toBe(`/editor/edit/${way.id}`);
    expect(facade.message()?.id).toBe(way.id);
  });

  it('without a question the save goes to the address of the stored message at once', async () => {
    const { router, facade, el, settle, saveAnswers } = await setup('/editor/copy/m-1');
    facade.patchMessage({ originalInformation: true });
    facade.markUserTouched();
    await settle();
    el().querySelector<HTMLButtonElement>('.btn-primary')!.click();
    await saveAnswers();
    expect(router.url).toBe('/editor/edit/copy-1');
  });
});
