import { HttpErrorResponse } from '@angular/common/http';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { TranslocoService } from '@jsverse/transloco';
import { of, throwError } from 'rxjs';
import { afterEach, describe, expect, it, type Mock, vi } from 'vitest';

import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { ConfirmService } from '../../../../shared/services/confirm.service';
import { NotificationService } from '../../../../core/notifications/notification.service';
import { LanguageService } from '../../../../core/main-shell/services/language.service';
import { LastMessagesViewService } from '../../../messages/services/last-messages-view.service';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import type { Message } from '../../../messages/models/message.model';
import { EditorFacade } from '../../services/editor-facade';
import { MessageDescService } from '../../services/message-desc.service';
import { DiscardConfirmService } from '../../../../shared/services/discard-confirm.service';
import { EditorViewHeader } from './editor-view-header';

class StubFacade {
  readonly messageState = signal<
    { mainType?: string; status?: string; created?: number; descs?: unknown[] } | undefined
  >({
    mainType: 'NW',
  });
  readonly dirtyState = signal(false);
  readonly editableState = signal(true);
  readonly userTouchedState = signal(false);
  readonly savingState = signal(false);
  /** The facade's not-stored half: a copy, a new message or a template's result, untouched. */
  readonly unstoredState = signal(false);
  message = () => this.messageState();
  dirty = () => this.dirtyState();
  editable = () => this.editableState();
  editableNow = () => this.editableState();
  userTouched = () => this.userTouchedState();
  // The header keys on hasUnsavedChanges ((touched AND content differs) OR not stored); the tests
  // drive `userTouchedState` to mean "has a genuine edit" and `unstoredState` for a born-dirty load.
  hasUnsavedChanges = () => this.userTouchedState() || this.unstoredState();
  saving = () => this.savingState();
  readonly loadStatus = signal('loaded');
  /** A file uploads, until `endUploads`. */
  readonly uploading = signal(false);
  /** Whether `uploading` is about a file, or about a typed message ID that is looked up. */
  isFile = true;
  uploadingFile = () => this.uploading() && this.isFile;
  uploadLeaveQuestion = () => (this.isFile ? 'the file question' : 'the look-up question');
  /** The typed message IDs whose look-up failed. */
  readonly failedLookUps = signal<readonly string[]>([]);
  lookUpAgain = vi.fn();
  readonly loadSeq = signal(1);
  readonly reloading = signal(false);
  endUploads: () => void = () => undefined;
  uploadsEnded = () =>
    new Promise<void>((resolve) => {
      this.endUploads = () => {
        this.uploading.set(false);
        resolve();
      };
    });
  validateForSave = vi.fn((): { ok: boolean; errorKey?: string } => ({ ok: true }));
  save = vi.fn(() =>
    of<{
      message: Partial<Message>;
      open: boolean;
      channelsWithoutText: string[];
      adjusted: boolean;
      referencesLeftOut: string[];
    }>({
      message: { id: 'm-1' },
      open: true,
      channelsWithoutText: [],
      adjusted: true,
      referencesLeftOut: [],
    }),
  );
  /** The session was lost: the shell shows its guest banner. */
  readonly sessionEnded = signal(false);
  /** The only thing unsaved is a save that is still running. */
  readonly onlySaveRunning = signal(false);
  reload = vi.fn();
  /** Whether the message asked about is still the one shown when the answer comes. */
  shown = true;
  watchShown = () => () => this.shown;
  resetWorkingState = vi.fn();
  bypassGuardOnce = vi.fn();
}

function setup(opts: { helpSection?: string } = {}) {
  const facade = new StubFacade();
  const router = {
    navigate: vi.fn(),
    navigateByUrl: vi.fn(),
    url: '/editor/edit/m-1',
    currentNavigation: () => null,
    // The header now hosts a route-based <app-help-anchor>, whose HelpUrlService reads these.
    events: of(),
    routerState: {
      snapshot: {
        root: {
          data: opts.helpSection ? { help: { section: opts.helpSection } } : {},
          firstChild: null,
        },
      },
    },
  };
  const lastView = { lastUrl: vi.fn(() => '/messages/table?tag=abc') };
  const discard: {
    result: boolean;
    confirmDiscard: Mock<(messageKey?: string) => Promise<boolean>>;
  } = {
    result: true,
    confirmDiscard: vi.fn(() => Promise.resolve(discard.result)),
  };

  TestBed.configureTestingModule({
    imports: [EditorViewHeader],
    providers: [
      provideTestTransloco(),
      { provide: EditorFacade, useValue: facade },
      {
        provide: APP_CONFIG,
        useValue: {
          apiBaseUrl: '/rest',
          appName: 'Niord',
          documentationUrl: 'https://docs.example',
        },
      },
      { provide: Router, useValue: router },
      { provide: LastMessagesViewService, useValue: lastView },
      { provide: DiscardConfirmService, useValue: discard },
      { provide: MessageDescService, useValue: { descForLangOrDefault: () => ({ title: 'T' }) } },
      { provide: LanguageService, useValue: { selectedLanguage: signal('en') } },
    ],
  });
  TestBed.inject(TranslocoService).load('en').subscribe();

  const fixture = TestBed.createComponent(EditorViewHeader);
  fixture.autoDetectChanges();
  const el = fixture.nativeElement as HTMLElement;
  const buttons = () => [...el.querySelectorAll<HTMLButtonElement>('.btn-tertiary')];
  const backButton = () => buttons()[0];
  const clearButton = () => buttons().at(-1)!;
  // The header re-provides its own ConfirmService — read that scoped instance.
  const confirm = fixture.debugElement.injector.get(ConfirmService);
  return { fixture, facade, router, lastView, discard, confirm, backButton, clearButton };
}

afterEach(() => {
  // <app-confirm> portals its overlay to <body>; clear it between tests.
  document.body.replaceChildren();
});

describe('EditorViewHeader', () => {
  it('renders a route-based help anchor for the active editor tab section', async () => {
    const { fixture } = setup({ helpSection: 'editor' });
    await fixture.whenStable();
    const link = (fixture.nativeElement as HTMLElement).querySelector<HTMLAnchorElement>(
      'a[href="https://docs.example/editor-manual/manual.html#editor"]',
    );
    expect(link).not.toBeNull();
    expect(link?.target).toBe('_blank');
  });

  it('renders no help anchor when the active route defines no help section', async () => {
    const { fixture } = setup();
    await fixture.whenStable();
    expect((fixture.nativeElement as HTMLElement).querySelector('a[target="_blank"]')).toBeNull();
  });

  it('Back navigates to the remembered messages view URL', async () => {
    const { fixture, router, lastView, backButton } = setup();
    await fixture.whenStable();
    backButton().click();
    expect(lastView.lastUrl).toHaveBeenCalled();
    expect(router.navigateByUrl).toHaveBeenCalledWith('/messages/table?tag=abc');
  });

  it('Clear on a pristine message resets straight to the Start screen (no confirm)', async () => {
    const { fixture, router, facade, discard, clearButton } = setup();
    await fixture.whenStable();
    clearButton().click();
    await fixture.whenStable();
    expect(discard.confirmDiscard).not.toHaveBeenCalled();
    expect(facade.resetWorkingState).toHaveBeenCalled();
    expect(router.navigate).toHaveBeenCalledWith(['/editor']);
  });

  it('Clear with unsaved user edits confirms before discarding', async () => {
    const { fixture, router, facade, discard, clearButton } = setup();
    facade.userTouchedState.set(true);
    await fixture.whenStable();

    discard.result = false;
    clearButton().click();
    await fixture.whenStable();
    // Rejected — nothing discarded.
    expect(discard.confirmDiscard).toHaveBeenCalled();
    expect(facade.resetWorkingState).not.toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();

    discard.result = true;
    clearButton().click();
    await fixture.whenStable();
    expect(facade.resetWorkingState).toHaveBeenCalled();
    expect(router.navigate).toHaveBeenCalledWith(['/editor']);
  });

  it('Save is disabled while untouched and enabled once the user edits', async () => {
    const { fixture, facade } = setup();
    await fixture.whenStable();
    const saveButton = () =>
      (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>('.btn-primary')!;
    expect(saveButton().disabled).toBe(true);

    facade.userTouchedState.set(true);
    await fixture.whenStable();
    expect(saveButton().disabled).toBe(false);
  });

  it('Save is disabled while a load is on its way that replaces what is held', async () => {
    const { fixture, facade } = setup();
    facade.unstoredState.set(true);
    facade.loadStatus.set('loading');
    await fixture.whenStable();
    const save = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      '.btn-primary',
    )!;
    expect(save.disabled).toBe(true);

    facade.loadStatus.set('loaded');
    await fixture.whenStable();
    expect(save.disabled).toBe(false);
  });

  it('a copy or template result never saved can be saved at once and reads unsaved, though untouched', async () => {
    const { fixture, facade, discard, clearButton } = setup();
    facade.dirtyState.set(true);
    facade.unstoredState.set(true);
    await fixture.whenStable();
    const el = fixture.nativeElement as HTMLElement;
    expect(facade.userTouched()).toBe(false);
    expect(el.querySelector<HTMLButtonElement>('.btn-primary')!.disabled).toBe(false);
    expect(el.textContent).toContain('editor.header.unsaved');
    expect(el.textContent).not.toContain('editor.header.saved');

    // Clear asks before dropping it.
    discard.result = false;
    clearButton().click();
    await fixture.whenStable();
    expect(discard.confirmDiscard).toHaveBeenCalled();
    expect(facade.resetWorkingState).not.toHaveBeenCalled();
  });

  it('Save validates, saves through the facade, and lands the edit route on the saved id', async () => {
    const { fixture, facade, router } = setup();
    facade.userTouchedState.set(true);
    await fixture.whenStable();

    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('.btn-primary')!
      .click();
    await fixture.whenStable();
    expect(facade.validateForSave).toHaveBeenCalled();
    expect(facade.save).toHaveBeenCalled();
    expect(router.navigate).toHaveBeenCalledWith(['/editor/edit', 'm-1']);
  });

  it('a save answered after another message was opened is told, and goes nowhere', async () => {
    const { fixture, facade, router } = setup();
    const success = vi.spyOn(TestBed.inject(NotificationService), 'success');
    facade.save.mockReturnValueOnce(
      of({
        message: { id: 'm-0', shortId: 'NW-002-26' },
        open: false,
        channelsWithoutText: [],
        adjusted: true,
        referencesLeftOut: [],
      }),
    );
    facade.userTouchedState.set(true);
    await fixture.whenStable();

    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('.btn-primary')!
      .click();
    // Named: over another message, "Message saved" alone reads as if that one were saved.
    expect(success).toHaveBeenCalledExactlyOnceWith('editor.aboutMessage', {
      message: 'NW-002-26',
      notice: 'editor.save.success',
    });
    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('a save refused after another message was opened names the message it is about', async () => {
    const { fixture, facade } = setup();
    const error = vi.spyOn(TestBed.inject(NotificationService), 'error');
    facade.save.mockReturnValueOnce(
      throwError(() => new HttpErrorResponse({ status: 400, error: { detail: 'too many' } })),
    );
    facade.shown = false;
    facade.userTouchedState.set(true);
    await fixture.whenStable();

    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('.btn-primary')!
      .click();
    expect(error).toHaveBeenCalledExactlyOnceWith('editor.aboutMessage', {
      message: 'T',
      notice: 'editor.save.refused',
    });
  });

  it('a refused save shows the reason, and any other failure the general text', async () => {
    const { fixture, facade } = setup();
    const error = vi.spyOn(TestBed.inject(NotificationService), 'error');
    facade.userTouchedState.set(true);
    await fixture.whenStable();
    const saveButton = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      '.btn-primary',
    )!;
    const failWith = (status: number, body: unknown) =>
      facade.save.mockReturnValueOnce(
        throwError(() => new HttpErrorResponse({ status, error: body })),
      );

    failWith(400, { detail: 'too many positions' });
    saveButton.click();
    expect(error).toHaveBeenLastCalledWith('editor.save.refused', {
      detail: 'too many positions',
    });

    failWith(400, null);
    saveButton.click();
    expect(error).toHaveBeenLastCalledWith('editor.save.error');

    failWith(500, { detail: 'internal' });
    saveButton.click();
    expect(error).toHaveBeenLastCalledWith('editor.save.error');
    expect(error).toHaveBeenCalledTimes(3);
  });

  it('names a channel that was not stored because it has no text, after the success', async () => {
    const { fixture, facade } = setup();
    const warn = vi.spyOn(TestBed.inject(NotificationService), 'warn');
    const press = async (open: boolean, channelsWithoutText: string[]) => {
      facade.save.mockReturnValueOnce(
        of({
          message: { id: 'm-1', shortId: 'NW-1' },
          open,
          channelsWithoutText,
          adjusted: true,
          referencesLeftOut: [],
        }),
      );
      (fixture.nativeElement as HTMLElement)
        .querySelector<HTMLButtonElement>('.btn-primary')!
        .click();
      await fixture.whenStable();
    };
    facade.userTouchedState.set(true);
    await fixture.whenStable();

    await press(true, []);
    expect(warn).not.toHaveBeenCalled();
    await press(true, ['Audio', 'NAVTEX']);
    expect(warn).toHaveBeenLastCalledWith('editor.save.channelsWithoutText', {
      channels: 'Audio, NAVTEX',
    });
    await press(false, ['Audio']);
    expect(warn).toHaveBeenLastCalledWith('editor.aboutMessage', {
      message: 'NW-1',
      notice: 'editor.save.channelsWithoutText',
    });
  });

  it('says that the message was stored without its new ID when that could not be had', async () => {
    const { fixture, facade } = setup();
    const warn = vi.spyOn(TestBed.inject(NotificationService), 'warn');
    facade.save.mockReturnValueOnce(
      of({
        message: { id: 'm-1' },
        open: true,
        channelsWithoutText: [],
        adjusted: false,
        referencesLeftOut: [],
      }),
    );
    facade.userTouchedState.set(true);
    await fixture.whenStable();
    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('.btn-primary')!
      .click();
    expect(warn).toHaveBeenCalledExactlyOnceWith('editor.save.notAdjusted');
  });

  it.each([
    { found: true, saves: 1 },
    { found: false, saves: 0 },
  ])(
    'Save looks a failed message ID up again, and saves only when that is answered: $found',
    async ({ found, saves }) => {
      const { fixture, facade } = setup();
      const error = vi.spyOn(TestBed.inject(NotificationService), 'error');
      facade.isFile = false;
      facade.userTouchedState.set(true);
      facade.failedLookUps.set(['NW-470-26']);
      facade.lookUpAgain.mockImplementation(() => {
        facade.failedLookUps.set([]);
        facade.uploading.set(true);
      });
      await fixture.whenStable();
      const save = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
        '.btn-primary',
      )!;
      save.click();
      await fixture.whenStable();
      expect(facade.lookUpAgain).toHaveBeenCalledOnce();
      expect(facade.save).not.toHaveBeenCalled();

      facade.failedLookUps.set(found ? [] : ['NW-470-26']);
      facade.endUploads();
      await fixture.whenStable();
      expect(facade.save).toHaveBeenCalledTimes(saves);
      expect(save.disabled).toBe(false);
      if (found) {
        expect(error).not.toHaveBeenCalled();
      } else {
        expect(error).toHaveBeenCalledExactlyOnceWith('editor.field.references.lookUpFailed', {
          ids: 'NW-470-26',
        });
      }
    },
  );

  it('a save that fails because the session has ended says so, and how to go on', async () => {
    const { fixture, facade } = setup();
    const notifications = TestBed.inject(NotificationService);
    const notify = vi.spyOn(notifications, 'notify');
    const error = vi.spyOn(notifications, 'error');
    facade.userTouchedState.set(true);
    await fixture.whenStable();
    const saveButton = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      '.btn-primary',
    )!;
    const said = {
      severity: 'error',
      summaryKey: 'editor.save.sessionEnded',
      detailKey: 'editor.save.sessionEndedHelp',
      life: 0,
    };

    // The backend refused the token.
    facade.save.mockReturnValueOnce(throwError(() => new HttpErrorResponse({ status: 401 })));
    saveButton.click();
    expect(notify).toHaveBeenCalledExactlyOnceWith(said);

    // The token could not be renewed: the save was not sent, and the failure is no HTTP answer.
    facade.sessionEnded.set(true);
    facade.save.mockReturnValueOnce(throwError(() => new Error('refresh failed')));
    saveButton.click();
    expect(notify).toHaveBeenCalledTimes(2);
    expect(notify).toHaveBeenLastCalledWith(said);
    expect(error).not.toHaveBeenCalled();

    // Left meanwhile: there is no text on the screen to copy.
    facade.shown = false;
    facade.save.mockReturnValueOnce(throwError(() => new Error('refresh failed')));
    saveButton.click();
    expect(error).toHaveBeenCalledExactlyOnceWith('editor.aboutMessage', {
      message: 'T',
      notice: 'editor.save.sessionEnded',
    });
  });

  it('while only a save runs, Clear says so and Reload waits for its answer', async () => {
    const { fixture, facade, discard, clearButton } = setup();
    facade.messageState.set({ mainType: 'NW', created: 1 });
    facade.userTouchedState.set(true);
    facade.savingState.set(true);
    facade.onlySaveRunning.set(true);
    await fixture.whenStable();

    const reload = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      '.icon-button',
    )!;
    expect(reload.disabled).toBe(true);
    clearButton().click();
    await fixture.whenStable();
    expect(discard.confirmDiscard).toHaveBeenCalledExactlyOnceWith(
      'editor.header.saveLeaveConfirm',
    );
  });

  describe('while a file uploads', () => {
    async function uploading() {
      const ctx = setup();
      ctx.facade.uploading.set(true);
      await ctx.fixture.whenStable();
      const el = ctx.fixture.nativeElement as HTMLElement;
      const save = el.querySelector<HTMLButtonElement>('.btn-primary')!;
      const end = async () => {
        ctx.facade.endUploads();
        await ctx.fixture.whenStable();
      };
      return { ...ctx, el, save, end };
    }

    it('says so, and Save can be pressed though nothing else is changed', async () => {
      const { el, save } = await uploading();
      expect(el.textContent).toContain('editor.header.uploading');
      expect(el.textContent).not.toContain('editor.header.saved');
      expect(save.disabled).toBe(false);
    });

    it('Save waits until the upload has ended, once, and says that it waits', async () => {
      const { fixture, facade, el, save, end } = await uploading();
      facade.userTouchedState.set(true);
      save.click();
      await fixture.whenStable();
      expect(facade.save).not.toHaveBeenCalled();
      expect(save.disabled).toBe(true);
      expect(el.textContent).toContain('editor.header.savesAfterUpload');

      await end();
      expect(facade.save).toHaveBeenCalledTimes(1);
      expect(el.textContent).not.toContain('editor.header.savesAfterUpload');
    });

    it('Save waits for a typed message ID to be looked up as well, which is no upload', async () => {
      const ctx = setup();
      ctx.facade.isFile = false;
      ctx.facade.uploading.set(true);
      ctx.facade.userTouchedState.set(true);
      await ctx.fixture.whenStable();
      const el = ctx.fixture.nativeElement as HTMLElement;
      el.querySelector<HTMLButtonElement>('.btn-primary')!.click();
      await ctx.fixture.whenStable();
      expect(ctx.facade.save).not.toHaveBeenCalled();
      expect(el.textContent).toContain('editor.header.unsaved');
      expect(el.textContent).not.toContain('pload');

      ctx.facade.endUploads();
      await ctx.fixture.whenStable();
      expect(ctx.facade.save).toHaveBeenCalledTimes(1);
    });

    it('saves nothing when the upload failed and nothing else is changed', async () => {
      const { fixture, facade, save, end } = await uploading();
      save.click();
      await fixture.whenStable();
      await end();
      expect(facade.save).not.toHaveBeenCalled();
      expect(save.disabled).toBe(true);
    });

    it('does not save a message that is no longer the one Save was pressed on', async () => {
      const { fixture, facade, save, end } = await uploading();
      facade.userTouchedState.set(true);
      save.click();
      await fixture.whenStable();
      facade.loadSeq.set(2);
      await end();
      expect(facade.save).not.toHaveBeenCalled();
    });

    it('does not save what Reload gave up while Save waited', async () => {
      const { fixture, facade, save, end } = await uploading();
      facade.userTouchedState.set(true);
      save.click();
      await fixture.whenStable();
      facade.reloading.set(true);
      await end();
      expect(facade.save).not.toHaveBeenCalled();
    });

    it('a VERIFIED message asks about the reset at the click, and then waits', async () => {
      const { fixture, facade, confirm, save, end } = await uploading();
      facade.messageState.set({ mainType: 'NW', status: 'VERIFIED' });
      facade.userTouchedState.set(true);
      save.click();
      await fixture.whenStable();
      confirm.active()!.accept();
      await fixture.whenStable();
      expect(facade.save).not.toHaveBeenCalled();

      await end();
      expect(facade.save).toHaveBeenCalledTimes(1);
    });

    it('checks the message again after the wait, as it can be edited meanwhile', async () => {
      const { fixture, facade, save, end } = await uploading();
      const error = vi.spyOn(TestBed.inject(NotificationService), 'error');
      facade.userTouchedState.set(true);
      save.click();
      await fixture.whenStable();
      facade.validateForSave.mockReturnValue({ ok: false, errorKey: 'editor.validation.x' });
      await end();
      expect(error).toHaveBeenCalledExactlyOnceWith('editor.validation.x');
      expect(facade.save).not.toHaveBeenCalled();
    });

    it.each([
      { isFile: true, question: 'the file question' },
      { isFile: false, question: 'the look-up question' },
    ])('Clear and Reload ask first: $question', async ({ isFile, question }) => {
      const { fixture, facade, discard, clearButton, el } = await uploading();
      facade.isFile = isFile;
      facade.messageState.set({ mainType: 'NW', created: 1 });
      await fixture.whenStable();
      discard.result = false;
      clearButton().click();
      el.querySelector<HTMLButtonElement>('.icon-button')!.click();
      await fixture.whenStable();
      expect(discard.confirmDiscard.mock.calls).toEqual([[question], [question]]);
      expect(facade.resetWorkingState).not.toHaveBeenCalled();
      expect(facade.reload).not.toHaveBeenCalled();
    });
  });

  it('Save from the status tab stays put (no tab switch)', async () => {
    const { fixture, facade, router } = setup();
    router.url = '/editor/status/m-1';
    facade.userTouchedState.set(true);
    await fixture.whenStable();

    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('.btn-primary')!
      .click();
    await fixture.whenStable();
    expect(facade.save).toHaveBeenCalled();
    expect(router.navigate).not.toHaveBeenCalled();
  });

  it('Reload is hidden for a never-saved draft, reloads straight through when pristine', async () => {
    const { fixture, facade, discard } = setup();
    await fixture.whenStable();
    const reloadButton = () =>
      (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>('.icon-button');
    expect(reloadButton()).toBeNull();

    facade.messageState.set({ mainType: 'NW', created: 1 });
    await fixture.whenStable();
    expect(reloadButton()).not.toBeNull();

    reloadButton()!.click();
    await fixture.whenStable();
    expect(discard.confirmDiscard).not.toHaveBeenCalled();
    expect(facade.reload).toHaveBeenCalled();
  });

  it('Reload with unsaved user edits confirms (reload wording) before discarding', async () => {
    const { fixture, facade, discard } = setup();
    facade.messageState.set({ mainType: 'NW', created: 1 });
    facade.userTouchedState.set(true);
    await fixture.whenStable();

    discard.result = false;
    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('.icon-button')!
      .click();
    await fixture.whenStable();
    expect(discard.confirmDiscard).toHaveBeenCalledWith('editor.header.reloadConfirm');
    expect(facade.reload).not.toHaveBeenCalled();

    discard.result = true;
    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('.icon-button')!
      .click();
    await fixture.whenStable();
    expect(facade.reload).toHaveBeenCalled();
  });

  it('a VERIFIED message confirms the status reset before saving', async () => {
    const { fixture, facade, confirm } = setup();
    facade.messageState.set({ mainType: 'NW', status: 'VERIFIED' });
    facade.userTouchedState.set(true);
    await fixture.whenStable();

    (fixture.nativeElement as HTMLElement)
      .querySelector<HTMLButtonElement>('.btn-primary')!
      .click();
    await fixture.whenStable();
    expect(confirm.active()).toBeDefined();
    expect(facade.save).not.toHaveBeenCalled();

    confirm.active()!.accept();
    expect(facade.save).toHaveBeenCalled();
  });
});
