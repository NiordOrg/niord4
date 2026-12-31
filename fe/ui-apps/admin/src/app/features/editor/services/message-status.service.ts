import { HttpErrorResponse } from '@angular/common/http';
import { computed, inject, Injectable, signal } from '@angular/core';
import { Router } from '@angular/router';
import { TranslocoService } from '@jsverse/transloco';
import { finalize, Observable, of } from 'rxjs';

import { NotificationService } from '../../../core/notifications/notification.service';
import { refusalReason } from '../../../shared/api/refusal-reason';
import { MessageCopyDialogService } from '../../messages/dialogs/message-copy-dialog/message-copy-dialog.service';
import type { Message, MessageStatus, ReferenceType } from '../../messages/models/message.model';
import { MessagesApiService } from '../../messages/services/api/messages-api.service';
import { canPublish } from '../util/message-publish-validation.util';
import { codedRefusal } from '../util/status-refusal.util';
import { EditorFacade } from './editor-facade';
import { MessageNoticeService } from './message-notice.service';

// Reference types whose PUBLISHED holders are offered for cascade-cancel when publishing.
const CASCADE_REFERENCE_TYPES: readonly ReferenceType[] = [
  'CANCELLATION',
  'REPETITION',
  'REPETITION_NEW_TIME',
  'UPDATE',
];

/**
 * The status state machine (DRAFT→VERIFIED→PUBLISHED→CANCELLED, VERIFIED→DRAFT un-verify,
 * DRAFT/VERIFIED→DELETED) plus copy.
 * Route-scoped (provided in the editor route) so it can read the shared `EditorFacade`. Each
 * transition double-enforces the status guard (here AND in the panel's button gates) and reloads
 * the canonical message on success and on a refusal (409). An answer that comes after the editor
 * went on to another message is told with the name of its message, and leaves the open one alone.
 * One change runs at a time (`busy`).
 * Keeps the status page/panel thin.
 */
@Injectable()
export class MessageStatusService {
  private readonly facade = inject(EditorFacade);
  private readonly api = inject(MessagesApiService);
  private readonly notify = inject(NotificationService);
  private readonly notices = inject(MessageNoticeService);
  private readonly router = inject(Router);
  private readonly transloco = inject(TranslocoService);
  private readonly copyDialog = inject(MessageCopyDialogService);

  /** The id of the message whose status change is on its way to the backend, or undefined. */
  private readonly changing = signal<string | undefined>(undefined);
  /**
   * True while a status change is on its way to the backend, of the open message or of one left
   * since. The status buttons, on the Status page and above the live preview, are disabled meanwhile,
   * and a status change asked for then is not sent and says so, so a second confirm cannot send the
   * change again and the notice of the first cannot pass for the success of another.
   */
  readonly busy = computed<boolean>(() => this.changing() !== undefined);
  /**
   * Whether the change on its way is of the open message. Its answer reloads the message, so the edit
   * form is locked until then; a message opened since stays open for editing.
   */
  readonly changingOpenMessage = computed<boolean>(
    () => this.busy() && this.changing() === this.facade.message()?.id,
  );

  /**
   * Run the publish/verify validation against the current message, toasting on failure. Callers use
   * it to validate BEFORE opening a confirm/publish dialog; the transition methods re-validate as
   * the authoritative gate.
   */
  validateForPublish(): boolean {
    const message = this.facade.message();
    return !!message && this.passesPublishValidation(message);
  }

  /** Referenced PUBLISHED messages that publishing this one would cascade-cancel (publish dialog). */
  referencedMessages(): Observable<Message[]> {
    const message = this.facade.message();
    if (!message) {
      return of([]);
    }
    return this.api.referencedMessages(message.id, CASCADE_REFERENCE_TYPES, 'PUBLISHED');
  }

  verify(): void {
    const message = this.facade.message();
    if (!message) {
      return;
    }
    if (message.status !== 'DRAFT') {
      this.notify.error('editor.status.error.onlyDraft');
      return;
    }
    if (!this.passesPublishValidation(message)) {
      return;
    }
    this.transition(
      message,
      'VERIFIED',
      'editor.status.toast.verified',
      'editor.status.error.verifyFailed',
    );
  }

  /**
   * Un-verify: step a VERIFIED message back to DRAFT (backend-legal VERIFIED→DRAFT transition).
   * Exposed by the preview state-flow's clickable Draft node; the full Status panel has no such
   * button. Guards status===VERIFIED (the backend is the authoritative gate) and reloads on success.
   */
  revertToDraft(): void {
    const message = this.facade.message();
    if (!message) {
      return;
    }
    if (message.status !== 'VERIFIED') {
      this.notify.error('editor.status.error.onlyVerifiedRevert');
      return;
    }
    this.transition(
      message,
      'DRAFT',
      'editor.status.toast.revertedToDraft',
      'editor.status.error.revertFailed',
    );
  }

  publish(cancelReferenced: boolean): void {
    const message = this.facade.message();
    if (!message) {
      return;
    }
    if (message.status !== 'VERIFIED') {
      this.notify.error('editor.status.error.onlyVerified');
      return;
    }
    if (!this.passesPublishValidation(message)) {
      return;
    }
    const options = cancelReferenced ? { cancelReferencedMessages: true } : undefined;
    this.transition(
      message,
      'PUBLISHED',
      'editor.status.toast.published',
      'editor.status.error.publishFailed',
      options,
    );
  }

  delete(): void {
    const message = this.facade.message();
    if (!message) {
      return;
    }
    if (message.status !== 'DRAFT' && message.status !== 'VERIFIED') {
      this.notify.error('editor.status.error.onlyDraftVerified');
      return;
    }
    this.transition(
      message,
      'DELETED',
      'editor.status.toast.deleted',
      'editor.status.error.deleteFailed',
    );
  }

  cancel(createCancellation: boolean): void {
    const message = this.facade.message();
    if (!message) {
      return;
    }
    if (message.status !== 'PUBLISHED') {
      this.notify.error('editor.status.error.onlyPublished');
      return;
    }
    if (this.refusedForNow()) {
      return;
    }
    this.changing.set(message.id);
    const stillShown = this.facade.watchShown();
    this.api
      .updateMessageStatus(message.id, 'CANCELLED')
      .pipe(finalize(() => this.changing.set(undefined)))
      .subscribe({
        next: () => {
          // NM-only: re-enter the copy flow to draft the cancellation message (allow-listed past the
          // unsaved-changes guard). Otherwise just reload the now-cancelled message.
          if (!stillShown()) {
            this.notices.tell('success', message, false, 'editor.status.toast.cancelled');
          } else if (createCancellation && message.mainType === 'NM') {
            this.facade.bypassGuardOnce();
            void this.router.navigate(['/editor/copy', message.id, 'CANCELLATION']);
          } else {
            this.facade.reload();
            this.notify.success('editor.status.toast.cancelled');
          }
        },
        error: (error: unknown) =>
          this.notifyFailure(message, error, 'editor.status.error.cancelFailed', stillShown()),
      });
  }

  /**
   * Copy gated on `isEditor` alone (no status guard). Opens the copy dialog (NM messages may add a
   * back-reference to the original); on confirm, navigate to the copy route allow-listed past the
   * unsaved-changes guard. Cancel is a no-op.
   */
  copy(): void {
    const message = this.facade.message();
    if (!message) {
      return;
    }
    this.copyDialog.open(message.id, message.mainType).subscribe((commands) => {
      if (!commands) {
        return;
      }
      this.facade.bypassGuardOnce();
      void this.router.navigate(commands);
    });
  }

  /**
   * Says that nothing was changed when a status change cannot be sent now: another one runs, or a
   * file uploads, which the reload after the change would lose. The buttons are disabled then; a
   * dialog that was opened before can still be confirmed.
   */
  private refusedForNow(): boolean {
    if (!this.busy() && !this.facade.uploading()) {
      return false;
    }
    this.notify.error('editor.status.error.busy');
    return true;
  }

  private passesPublishValidation(message: Message): boolean {
    const validation = canPublish(message);
    if (validation.ok) {
      return true;
    }
    const fields = [
      ...validation.missingFieldKeys.map((key) => this.transloco.translate(key)),
      ...validation.missingPromulgations,
      ...validation.promulgationsWithoutText.map((channel) =>
        this.transloco.translate('editor.status.field.channelWithoutText', { channel }),
      ),
    ].join(', ');
    this.notify.error('editor.status.error.missingFields', { fields });
    return false;
  }

  private transition(
    message: Message,
    status: MessageStatus,
    successKey: string,
    errorKey: string,
    options?: { cancelReferencedMessages?: boolean },
  ): void {
    if (this.refusedForNow()) {
      return;
    }
    this.changing.set(message.id);
    const stillShown = this.facade.watchShown();
    this.api
      .updateMessageStatus(message.id, status, options)
      .pipe(finalize(() => this.changing.set(undefined)))
      .subscribe({
        next: () => {
          const shown = stillShown();
          if (shown) {
            this.facade.reload();
          }
          this.notices.tell('success', message, shown, successKey);
        },
        error: (error: unknown) => this.notifyFailure(message, error, errorKey, stillShown()),
      });
  }

  /**
   * A change the backend refused shows the backend's reason, in the page's language where the
   * reason has a code; any other failure keeps the
   * operation's own key. A 409 may mean that the message is no longer what the panel shows (another
   * officer changed it meanwhile), and nothing was changed: reload it as well. Nothing is lost:
   * every status action is disabled while the editor holds unsaved changes, and the edit form is
   * locked while the change and the reload run. When the message is no
   * longer the one shown, nothing is reloaded, and the text names the message instead of saying so.
   */
  private notifyFailure(message: Message, error: unknown, errorKey: string, shown: boolean): void {
    const reload = shown && error instanceof HttpErrorResponse && error.status === 409;
    if (reload) {
      this.facade.reload();
    }
    const detail = codedRefusal(error, this.transloco) ?? refusalReason(error);
    if (detail === undefined) {
      this.notices.tell('error', message, shown, errorKey);
    } else {
      this.notices.tell(
        'error',
        message,
        shown,
        reload ? 'editor.status.error.refusedReloaded' : 'editor.status.error.refused',
        { detail },
      );
    }
  }
}
