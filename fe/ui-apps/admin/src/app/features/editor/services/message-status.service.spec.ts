import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { Router } from '@angular/router';
import { TranslocoService } from '@jsverse/transloco';
import { of, Subject, throwError } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import en from '../../../../../../../languages/en/i18n/admin/en.json';
import { AuthFacade } from '../../../core/auth/facades/auth.facade';
import { DomainFacade } from '../../../core/domain/facades/domain.facade';
import { LanguageService } from '../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../core/notifications/notification.service';
import { MessageCopyDialogService } from '../../messages/dialogs/message-copy-dialog/message-copy-dialog.service';
import type { Message, MessageStatus } from '../../messages/models/message.model';
import { AreasApiService } from '../../messages/services/api/areas-api.service';
import { ChartsApiService } from '../../messages/services/api/charts-api.service';
import { MessagesApiService } from '../../messages/services/api/messages-api.service';
import { PromulgationsApiService } from '../../messages/services/api/promulgations-api.service';
import { MessageGeometryService } from '../../messages/services/message-geometry.service';
import { EditorFacade } from './editor-facade';
import { MessageNoticeService } from './message-notice.service';
import { MessageStatusService } from './message-status.service';
import { TemplateMessageStore } from './template-message-store';

function valid(status: MessageStatus, extra: Partial<Message> = {}): Message {
  return {
    id: 'm-1',
    status,
    type: 'COASTAL_WARNING',
    messageSeries: { seriesId: 's' },
    descs: [{ lang: 'en', title: 'T' }],
    ...extra,
  };
}

function setup(message?: Message) {
  const msg = signal<Message | undefined>(message);
  const facade = {
    message: msg,
    uploading: signal(false),
    reload: vi.fn(),
    bypassGuardOnce: vi.fn(),
    watchShown: () => () => true,
  };
  const api = {
    updateMessageStatus: vi.fn(() => of({} as Message)),
    referencedMessages: vi.fn(() => of([] as Message[])),
  };
  const notify = { error: vi.fn(), success: vi.fn() };
  const router = { navigate: vi.fn(() => Promise.resolve(true)) };
  const transloco = { translate: vi.fn((key: string) => key) };
  const copyDialog = {
    open: vi.fn((id: string) => of<string[] | undefined>(['/editor/copy', id])),
  };

  TestBed.configureTestingModule({
    providers: [
      MessageStatusService,
      { provide: EditorFacade, useValue: facade },
      { provide: MessagesApiService, useValue: api },
      { provide: NotificationService, useValue: notify },
      { provide: Router, useValue: router },
      { provide: TranslocoService, useValue: transloco },
      { provide: MessageCopyDialogService, useValue: copyDialog },
      { provide: LanguageService, useValue: { selectedLanguage: signal('en') } },
    ],
  });
  return { service: TestBed.inject(MessageStatusService), facade, api, notify, router, copyDialog };
}

describe('MessageStatusService', () => {
  describe('verify', () => {
    it('aborts on a non-DRAFT message', () => {
      const { service, api, notify } = setup(valid('VERIFIED'));
      service.verify();
      expect(api.updateMessageStatus).not.toHaveBeenCalled();
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.onlyDraft');
    });

    it('aborts with a missing-fields toast when canPublish fails', () => {
      const { service, api, notify } = setup(valid('DRAFT', { messageSeries: undefined }));
      service.verify();
      expect(api.updateMessageStatus).not.toHaveBeenCalled();
      expect(notify.error).toHaveBeenCalledWith(
        'editor.status.error.missingFields',
        expect.objectContaining({ fields: expect.stringContaining('editor.status.field.series') }),
      );
    });

    it('refuses Verify with a text that names Verify, since Verify and Publish share the gate', () => {
      // The toast's key is the one Publish uses too; its English text must not speak of publishing only.
      expect(en.editor.status.error.missingFields).toBe(
        'Cannot verify or publish — missing: {{fields}}',
      );
    });

    it('says of a required channel without a text that it lacks one', () => {
      const required = (name: string, text?: string) => ({
        type: { typeId: name, serviceId: 'audio', name, requirement: 'MANDATORY' as const },
        promulgate: false,
        text,
      });
      const { service, notify } = setup(
        valid('DRAFT', { promulgations: [required('Audio'), required('Radio', 'A text')] }),
      );
      service.verify();
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.missingFields', {
        fields: 'Radio, editor.status.field.channelWithoutText',
      });
    });

    it('transitions DRAFT → VERIFIED, then reloads and toasts', () => {
      const { service, api, facade, notify } = setup(valid('DRAFT'));
      service.verify();
      expect(api.updateMessageStatus).toHaveBeenCalledWith('m-1', 'VERIFIED', undefined);
      expect(facade.reload).toHaveBeenCalled();
      expect(notify.success).toHaveBeenCalledWith('editor.status.toast.verified');
    });
  });

  describe('revertToDraft', () => {
    it('aborts on a non-VERIFIED message', () => {
      const { service, api, notify } = setup(valid('DRAFT'));
      service.revertToDraft();
      expect(api.updateMessageStatus).not.toHaveBeenCalled();
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.onlyVerifiedRevert');
    });

    it('transitions VERIFIED → DRAFT (un-verify), then reloads and toasts', () => {
      const { service, api, facade, notify } = setup(valid('VERIFIED'));
      service.revertToDraft();
      expect(api.updateMessageStatus).toHaveBeenCalledWith('m-1', 'DRAFT', undefined);
      expect(facade.reload).toHaveBeenCalled();
      expect(notify.success).toHaveBeenCalledWith('editor.status.toast.revertedToDraft');
    });
  });

  describe('publish', () => {
    it('aborts on a non-VERIFIED message', () => {
      const { service, api, notify } = setup(valid('DRAFT'));
      service.publish(false);
      expect(api.updateMessageStatus).not.toHaveBeenCalled();
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.onlyVerified');
    });

    it('sends cancelReferencedMessages only when checked', () => {
      const { service, api } = setup(valid('VERIFIED'));
      service.publish(true);
      expect(api.updateMessageStatus).toHaveBeenCalledWith('m-1', 'PUBLISHED', {
        cancelReferencedMessages: true,
      });
    });

    it('omits the cascade param when unchecked', () => {
      const { service, api } = setup(valid('VERIFIED'));
      service.publish(false);
      expect(api.updateMessageStatus).toHaveBeenCalledWith('m-1', 'PUBLISHED', undefined);
    });

    it('VERIFIED-but-invalid: toasts missing fields and does not update status', () => {
      const { service, api, notify } = setup(valid('VERIFIED', { type: undefined }));
      service.publish(false);
      expect(api.updateMessageStatus).not.toHaveBeenCalled();
      expect(notify.error).toHaveBeenCalledWith(
        'editor.status.error.missingFields',
        expect.anything(),
      );
    });
  });

  describe('validateForPublish', () => {
    it('returns true for a valid message without toasting', () => {
      const { service, notify } = setup(valid('DRAFT'));
      expect(service.validateForPublish()).toBe(true);
      expect(notify.error).not.toHaveBeenCalled();
    });

    it('returns false and toasts the missing fields when invalid', () => {
      const { service, notify } = setup(valid('DRAFT', { type: undefined }));
      expect(service.validateForPublish()).toBe(false);
      expect(notify.error).toHaveBeenCalledWith(
        'editor.status.error.missingFields',
        expect.anything(),
      );
    });
  });

  describe('referencedMessages', () => {
    it('looks up the four cascade reference types in PUBLISHED status', () => {
      const { service, api } = setup(valid('VERIFIED'));
      service.referencedMessages().subscribe();
      expect(api.referencedMessages).toHaveBeenCalledWith(
        'm-1',
        ['CANCELLATION', 'REPETITION', 'REPETITION_NEW_TIME', 'UPDATE'],
        'PUBLISHED',
      );
    });
  });

  describe('delete', () => {
    it('aborts when the message is neither DRAFT nor VERIFIED', () => {
      const { service, api, notify } = setup(valid('PUBLISHED'));
      service.delete();
      expect(api.updateMessageStatus).not.toHaveBeenCalled();
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.onlyDraftVerified');
    });

    it('transitions to DELETED', () => {
      const { service, api } = setup(valid('VERIFIED'));
      service.delete();
      expect(api.updateMessageStatus).toHaveBeenCalledWith('m-1', 'DELETED', undefined);
    });
  });

  describe('cancel', () => {
    it('aborts on a non-PUBLISHED message', () => {
      const { service, api, notify } = setup(valid('DRAFT'));
      service.cancel(false);
      expect(api.updateMessageStatus).not.toHaveBeenCalled();
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.onlyPublished');
    });

    it('NM + create-cancellation navigates to copy/:id/CANCELLATION (allow-listed), no reload', () => {
      const { service, api, facade, router } = setup(valid('PUBLISHED', { mainType: 'NM' }));
      service.cancel(true);
      expect(api.updateMessageStatus).toHaveBeenCalledWith('m-1', 'CANCELLED');
      expect(facade.bypassGuardOnce).toHaveBeenCalled();
      expect(router.navigate).toHaveBeenCalledWith(['/editor/copy', 'm-1', 'CANCELLATION']);
      expect(facade.reload).not.toHaveBeenCalled();
    });

    it('NW (even with the box checked) reloads instead of navigating', () => {
      const { service, facade, router, notify } = setup(valid('PUBLISHED', { mainType: 'NW' }));
      service.cancel(true);
      expect(router.navigate).not.toHaveBeenCalled();
      expect(facade.reload).toHaveBeenCalled();
      expect(notify.success).toHaveBeenCalledWith('editor.status.toast.cancelled');
    });

    it('failure: toasts cancelFailed and does not reload or navigate', () => {
      const { service, api, notify, facade, router } = setup(
        valid('PUBLISHED', { mainType: 'NW' }),
      );
      api.updateMessageStatus.mockReturnValueOnce(throwError(() => new Error('boom')));
      service.cancel(false);
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.cancelFailed');
      expect(facade.reload).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
    });
  });

  describe('copy', () => {
    it('opens the copy dialog for the current message id + main type', () => {
      const { service, copyDialog } = setup(valid('PUBLISHED', { mainType: 'NM' }));
      service.copy();
      expect(copyDialog.open).toHaveBeenCalledWith('m-1', 'NM');
    });

    it('navigates the dialog result, allow-listed past the unsaved-changes guard', () => {
      const { service, facade, router } = setup(valid('PUBLISHED'));
      service.copy();
      expect(facade.bypassGuardOnce).toHaveBeenCalled();
      expect(router.navigate).toHaveBeenCalledWith(['/editor/copy', 'm-1']);
    });

    it('does not bypass the guard or navigate when the dialog is cancelled', () => {
      const { service, facade, router, copyDialog } = setup(valid('PUBLISHED'));
      copyDialog.open.mockReturnValueOnce(of(undefined));
      service.copy();
      expect(facade.bypassGuardOnce).not.toHaveBeenCalled();
      expect(router.navigate).not.toHaveBeenCalled();
    });
  });

  describe('transition failure', () => {
    it('toasts the error key and does not reload', () => {
      const { service, api, notify, facade } = setup(valid('DRAFT'));
      api.updateMessageStatus.mockReturnValueOnce(throwError(() => new Error('boom')));
      service.verify();
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.verifyFailed');
      expect(facade.reload).not.toHaveBeenCalled();
    });

    it('a 409 with a detail toasts the refusal with the backend reason and reloads the message', () => {
      const { service, api, notify, facade } = setup(valid('VERIFIED'));
      api.updateMessageStatus.mockReturnValueOnce(throwError(() => refused(DETAIL)));
      service.publish(true);
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.refusedReloaded', {
        detail: DETAIL,
      });
      expect(notify.error).not.toHaveBeenCalledWith('editor.status.error.publishFailed');
      // The message changed meanwhile (a stale tab): the panel must show its status as it is now.
      expect(facade.reload).toHaveBeenCalledTimes(1);
      expect(notify.success).not.toHaveBeenCalled();
    });

    it('a 400 with a detail toasts the backend reason and keeps the message as it is', () => {
      const { service, api, notify, facade } = setup(valid('VERIFIED'));
      api.updateMessageStatus.mockReturnValueOnce(
        throwError(() => new HttpErrorResponse({ status: 400, error: { detail: DETAIL } })),
      );
      service.publish(false);
      expect(notify.error).toHaveBeenCalledExactlyOnceWith('editor.status.error.refused', {
        detail: DETAIL,
      });
      // Not a change somebody else made: nothing to reload, and the text does not say so.
      expect(facade.reload).not.toHaveBeenCalled();
    });

    it('a 500 with a detail still toasts the old error key and does not reload', () => {
      const { service, api, notify, facade } = setup(valid('VERIFIED'));
      api.updateMessageStatus.mockReturnValueOnce(
        throwError(() => new HttpErrorResponse({ status: 500, error: { detail: 'boom' } })),
      );
      service.publish(false);
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.publishFailed');
      expect(notify.error).toHaveBeenCalledTimes(1);
      expect(facade.reload).not.toHaveBeenCalled();
    });

    it('a reason with a code is shown in the language of the page, as in the bulk dialog', () => {
      const { service, api, notify, facade } = setup(valid('DRAFT'));
      api.updateMessageStatus.mockReturnValueOnce(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 409,
              error: {
                status: 409,
                detail: 'No status was changed. Message NM-1 cannot be given this status: …',
                refusals: [
                  { messageId: 'm-1', shortId: 'NM-1', reasons: [{ code: 'SHORT_ID_TAKEN' }] },
                ],
              },
            }),
        ),
      );
      service.verify();
      expect(notify.error).toHaveBeenCalledExactlyOnceWith('editor.status.error.refusedReloaded', {
        detail: 'messages.statusUpdate.reason.shortIdTaken.',
      });
      expect(facade.reload).toHaveBeenCalledTimes(1);
    });

    it('a reason without a text of its own is shown as the server sends it', () => {
      const { service, api, notify } = setup(valid('DRAFT'));
      const detail = 'Message NM-1 cannot be given this status: it is scheduled.';
      api.updateMessageStatus.mockReturnValueOnce(
        throwError(
          () =>
            new HttpErrorResponse({
              status: 409,
              error: { detail, refusals: [{ messageId: 'm-1', reasons: [{ code: 'NEW_CODE' }] }] },
            }),
        ),
      );
      service.verify();
      expect(notify.error).toHaveBeenCalledExactlyOnceWith('editor.status.error.refusedReloaded', {
        detail,
      });
    });

    it('a 409 without a detail toasts the old error key and reloads the message', () => {
      const { service, api, notify, facade } = setup(valid('DRAFT'));
      api.updateMessageStatus.mockReturnValueOnce(
        throwError(() => new HttpErrorResponse({ status: 409, error: null })),
      );
      service.verify();
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.verifyFailed');
      expect(facade.reload).toHaveBeenCalledTimes(1);
    });
  });

  describe('cancel refused', () => {
    it('a 409 with a detail toasts the refusal with the backend reason and reloads the message', () => {
      const { service, api, notify, facade, router } = setup(
        valid('PUBLISHED', { mainType: 'NM' }),
      );
      api.updateMessageStatus.mockReturnValueOnce(throwError(() => refused(DETAIL)));
      service.cancel(true);
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.refusedReloaded', {
        detail: DETAIL,
      });
      expect(facade.reload).toHaveBeenCalledTimes(1);
      expect(router.navigate).not.toHaveBeenCalled();
    });

    it('a 500 toasts cancelFailed and does not reload', () => {
      const { service, api, notify, facade } = setup(valid('PUBLISHED', { mainType: 'NW' }));
      api.updateMessageStatus.mockReturnValueOnce(
        throwError(() => new HttpErrorResponse({ status: 500, error: { detail: 'boom' } })),
      );
      service.cancel(false);
      expect(notify.error).toHaveBeenCalledWith('editor.status.error.cancelFailed');
      expect(facade.reload).not.toHaveBeenCalled();
    });
  });

  describe('busy while a status change runs', () => {
    it('is not busy before any change', () => {
      const { service } = setup(valid('DRAFT'));
      expect(service.busy()).toBe(false);
    });

    it.each<[string, MessageStatus, (s: MessageStatusService) => void]>([
      ['verify', 'DRAFT', (s) => s.verify()],
      ['revertToDraft', 'VERIFIED', (s) => s.revertToDraft()],
      ['publish', 'VERIFIED', (s) => s.publish(false)],
      ['delete', 'DRAFT', (s) => s.delete()],
      ['cancel', 'PUBLISHED', (s) => s.cancel(false)],
    ])('a second %s while the first request runs sends nothing', (_name, status, act) => {
      const { service, api, facade, notify } = setup(valid(status, { mainType: 'NW' }));
      const answer = new Subject<Message>();
      api.updateMessageStatus.mockReturnValue(answer);

      act(service);
      expect(service.busy()).toBe(true);
      act(service);
      expect(api.updateMessageStatus).toHaveBeenCalledTimes(1);

      answer.next({} as Message);
      answer.complete();
      expect(service.busy()).toBe(false);
      expect(facade.reload).toHaveBeenCalledTimes(1);
      expect(notify.success).toHaveBeenCalledTimes(1);
    });

    it('a call made while a different change runs sends nothing either', () => {
      const { service, api } = setup(valid('VERIFIED'));
      api.updateMessageStatus.mockReturnValue(new Subject<Message>());
      service.publish(false);
      service.delete();
      expect(api.updateMessageStatus).toHaveBeenCalledTimes(1);
      expect(api.updateMessageStatus).toHaveBeenCalledWith('m-1', 'PUBLISHED', undefined);
    });

    it('a change asked for while another runs says that nothing was changed', () => {
      const { service, api, notify } = setup(valid('VERIFIED'));
      api.updateMessageStatus.mockReturnValue(new Subject<Message>());
      service.publish(false);
      expect(notify.error).not.toHaveBeenCalled();
      service.delete();
      expect(notify.error).toHaveBeenCalledExactlyOnceWith('editor.status.error.busy');
    });

    it('a cancellation asked for while another change runs says so too', () => {
      const { service, api, facade, notify } = setup(valid('VERIFIED'));
      api.updateMessageStatus.mockReturnValue(new Subject<Message>());
      service.publish(false);
      facade.message.set(valid('PUBLISHED', { id: 'm-2' }));
      service.cancel(false);
      expect(api.updateMessageStatus).toHaveBeenCalledTimes(1);
      expect(notify.error).toHaveBeenCalledExactlyOnceWith('editor.status.error.busy');
    });

    it('tells the change of the open message from that of a message left since', () => {
      const { service, api, facade } = setup(valid('DRAFT'));
      const answer = new Subject<Message>();
      api.updateMessageStatus.mockReturnValue(answer);
      expect(service.changingOpenMessage()).toBe(false);
      service.verify();
      expect(service.changingOpenMessage()).toBe(true);

      facade.message.set(valid('DRAFT', { id: 'm-2' }));
      expect(service.busy()).toBe(true);
      expect(service.changingOpenMessage()).toBe(false);

      facade.message.set(valid('DRAFT'));
      answer.next({} as Message);
      answer.complete();
      expect(service.changingOpenMessage()).toBe(false);
    });

    it('a change confirmed while a file uploads is not sent, and says so', () => {
      const { service, api, facade, notify } = setup(valid('VERIFIED'));
      facade.uploading.set(true);
      service.publish(false);
      expect(api.updateMessageStatus).not.toHaveBeenCalled();
      expect(notify.error).toHaveBeenCalledExactlyOnceWith('editor.status.error.busy');
    });

    it('is no longer busy after a failed change, so the officer can try again', () => {
      const { service, api } = setup(valid('DRAFT'));
      const answer = new Subject<Message>();
      api.updateMessageStatus.mockReturnValueOnce(answer);
      service.verify();
      expect(service.busy()).toBe(true);
      answer.error(new HttpErrorResponse({ status: 500 }));
      expect(service.busy()).toBe(false);

      service.verify();
      expect(api.updateMessageStatus).toHaveBeenCalledTimes(2);
    });

    it('a change refused before any request (wrong status) does not make it busy', () => {
      const { service, api } = setup(valid('VERIFIED'));
      service.verify();
      expect(api.updateMessageStatus).not.toHaveBeenCalled();
      expect(service.busy()).toBe(false);
    });
  });

  describe('a status change answered after the editor went on', () => {
    const second: Message = { ...valid('DRAFT'), id: 'm-2', created: 'x' };

    /** The real facade: it is what tells whether the message is still the one shown. */
    function setupOpen(first: Message) {
      const answer = new Subject<Message>();
      const api = {
        updateMessageStatus: vi.fn(() => answer),
        editableDetails: vi.fn((id: string) => of<Message>(id === 'm-2' ? second : first)),
      };
      const notify = { error: vi.fn(), success: vi.fn() };
      const router = { navigate: vi.fn(() => Promise.resolve(true)) };
      TestBed.configureTestingModule({
        providers: [
          MessageStatusService,
          EditorFacade,
          { provide: MessagesApiService, useValue: api },
          { provide: NotificationService, useValue: notify },
          { provide: Router, useValue: router },
          { provide: TranslocoService, useValue: { translate: (key: string) => key } },
          { provide: MessageCopyDialogService, useValue: {} },
          { provide: AuthFacade, useValue: { hasRole: () => signal(true) } },
          {
            provide: DomainFacade,
            useValue: { sessionDomain: signal(undefined), supportsMainType: () => signal(true) },
          },
          {
            provide: LanguageService,
            useValue: { modelLanguages: [], selectedLanguage: signal('en') },
          },
          { provide: PromulgationsApiService, useValue: {} },
          { provide: TemplateMessageStore, useValue: {} },
          { provide: AreasApiService, useValue: {} },
          { provide: ChartsApiService, useValue: {} },
          {
            provide: MessageGeometryService,
            useValue: { getFeatures: () => [], serializeReadableCoordinates: () => [] },
          },
        ],
      });
      const facade = TestBed.inject(EditorFacade);
      facade.loadExisting(first.id);

      /** Open the second message and type in it; the returned check says that it was left alone. */
      const goOn = () => {
        facade.loadExisting('m-2');
        facade.patchMessage({ shortId: 'typed' });
        facade.markUserTouched();
        const open = facade.message();
        const reads = api.editableDetails.mock.calls.length;
        return () => {
          expect(facade.message()).toBe(open);
          expect(facade.hasUnsavedChanges()).toBe(true);
          expect(api.editableDetails).toHaveBeenCalledTimes(reads);
          expect(router.navigate).not.toHaveBeenCalled();
          expect(facade.consumeGuardBypass()).toBe(false);
        };
      };
      const service = TestBed.inject(MessageStatusService);
      return { service, facade, api, notify, router, answer, goOn };
    }

    it('a late success is told and leaves the open message with its edits', () => {
      const { service, notify, answer, goOn } = setupOpen(valid('DRAFT', { created: 'x' }));
      service.verify();
      const expectLeftAlone = goOn();

      answer.next({} as Message);
      expectLeftAlone();
      expect(notify.success).toHaveBeenCalledExactlyOnceWith(ABOUT, {
        message: 'T',
        notice: 'editor.status.toast.verified',
      });
    });

    it('names the message by its ID when it has one, and by a word when it has no title either', () => {
      const { service, facade, notify, answer, goOn } = setupOpen(
        valid('DRAFT', { created: 'x', shortId: 'NW-001-26' }),
      );
      service.verify();
      goOn();
      answer.next({} as Message);
      expect(notify.success).toHaveBeenLastCalledWith(
        ABOUT,
        expect.objectContaining({ message: 'NW-001-26' }),
      );

      const notices = TestBed.inject(MessageNoticeService);
      notices.tell('success', facade.message(), false, 'editor.save.success');
      expect(notify.success).toHaveBeenLastCalledWith(
        ABOUT,
        expect.objectContaining({ message: 'typed' }),
      );
      notices.tell('success', { id: 'x' }, false, 'editor.save.success');
      expect(notify.success).toHaveBeenLastCalledWith(
        ABOUT,
        expect.objectContaining({ message: 'editor.header.untitled' }),
      );
    });

    it('a late cancellation with a cancellation message is told and does not open the copy', () => {
      const { service, notify, answer, goOn } = setupOpen(
        valid('PUBLISHED', { created: 'x', mainType: 'NM' }),
      );
      service.cancel(true);
      const expectLeftAlone = goOn();

      answer.next({} as Message);
      expectLeftAlone();
      expect(notify.success).toHaveBeenCalledExactlyOnceWith(ABOUT, {
        message: 'T',
        notice: 'editor.status.toast.cancelled',
      });
    });

    it.each<[string, MessageStatus, (s: MessageStatusService) => void]>([
      ['verification', 'DRAFT', (s) => s.verify()],
      ['cancellation', 'PUBLISHED', (s) => s.cancel(true)],
    ])(
      'a late 409 to a %s is told, and does not say that a message was reloaded',
      (_name, status, act) => {
        const { service, notify, answer, goOn } = setupOpen(
          valid(status, { created: 'x', mainType: 'NM' }),
        );
        act(service);
        const expectLeftAlone = goOn();

        answer.error(refused(DETAIL));
        expectLeftAlone();
        expect(notify.error).toHaveBeenCalledExactlyOnceWith(ABOUT, {
          message: 'T',
          notice: 'editor.status.error.refused',
        });
      },
    );

    it('does not stop the other message while it is still being read', () => {
      const { service, facade, api, answer } = setupOpen(valid('DRAFT', { created: 'x' }));
      service.verify();
      const read = new Subject<Message>();
      api.editableDetails.mockReturnValueOnce(read);
      facade.loadExisting('m-2');

      answer.next({} as Message);
      read.next(second);
      expect(facade.message()?.id).toBe('m-2');
    });

    it('does not open the copy after the editor was left', () => {
      const { service, facade, router, notify, answer } = setupOpen(
        valid('PUBLISHED', { created: 'x', mainType: 'NM' }),
      );
      service.cancel(true);
      facade.resetWorkingState();

      answer.next({} as Message);
      expect(router.navigate).not.toHaveBeenCalled();
      expect(notify.success).toHaveBeenCalledExactlyOnceWith(ABOUT, {
        message: 'T',
        notice: 'editor.status.toast.cancelled',
      });
    });

    it('reads the message again when it is open again and nothing is typed in it', () => {
      const { service, facade, api, answer } = setupOpen(valid('DRAFT', { created: 'x' }));
      service.verify();
      facade.loadExisting('m-2');
      facade.loadExisting('m-1');
      api.editableDetails.mockReturnValueOnce(of(valid('VERIFIED', { created: 'x' })));

      answer.next({} as Message);
      expect(facade.message()?.status).toBe('VERIFIED');
    });
  });
});

/** The notice about a message that is not the one shown: it names the message. */
const ABOUT = 'editor.aboutMessage';

const DETAIL = 'Invalid status transition PUBLISHED -> CANCELLED for message NW-001-26';

function refused(detail: string): HttpErrorResponse {
  return new HttpErrorResponse({ status: 409, error: { status: 409, detail } });
}
