import { HttpErrorResponse } from '@angular/common/http';
import { Component, computed, DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import {
  type Event as RouterEvent,
  NavigationCancel,
  NavigationCancellationCode,
  NavigationEnd,
  NavigationError,
  NavigationSkipped,
  Router,
} from '@angular/router';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { delay, filter, take } from 'rxjs';

import { problemDetail } from '../../../../shared/api/problem-detail';
import { Icon } from '../../../../shared/icons/icon';
import { Confirm } from '../../../../shared/components/confirm/confirm';
import { HelpAnchor } from '../../../../core/main-shell/help/help-anchor';
import { ConfirmService } from '../../../../shared/services/confirm.service';
import { DiscardConfirmService } from '../../../../shared/services/discard-confirm.service';
import { LanguageService } from '../../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../../core/notifications/notification.service';
import { LastMessagesViewService } from '../../../messages/services/last-messages-view.service';
import type { Message } from '../../../messages/models/message.model';
import { MessageDescService } from '../../services/message-desc.service';
import { MessageNoticeService } from '../../services/message-notice.service';
import { EditorFacade } from '../../services/editor-facade';

/** The editor addresses that load by their own, and are left for the stored message's after a save. */
const EDIT_FAMILY_URL = /^\/editor\/(edit|copy)(\/|$)/;

/** Whether a router event ends its navigation, whatever came of it. */
function endsNavigation(event: RouterEvent): boolean {
  return (
    event instanceof NavigationEnd ||
    event instanceof NavigationCancel ||
    event instanceof NavigationSkipped ||
    event instanceof NavigationError
  );
}

/**
 * Shared editor header (back-to-list + title + save-status chip + clear + save), reused across
 * the edit / status / history / comments views so the chrome stays identical between them. Save
 * lives HERE (not on the edit form) because the save-gate spans the whole editor: unsaved edits
 * survive tab switches, so the user must be able to save the working copy from any tab.
 * On a phone the row wraps: back, reload and the title, then the save state, then the buttons.
 * View-owned trailing actions (the edit form's narrow-Preview button) project into the
 * `[headerActions]` slot after the Save button.
 *
 * Re-provides its own {@link ConfirmService} and mounts its own `<app-confirm>` so the Clear
 * discard-guard and the VERIFIED-save confirm render on every host view — not only the edit form
 * (the status / history / comments pages don't mount one of their own).
 */
@Component({
  selector: 'app-editor-view-header',
  imports: [TranslocoPipe, Icon, Confirm, HelpAnchor],
  providers: [ConfirmService],
  template: `
    <header
      class="flex items-center gap-3 border-b border-surface-200 px-4 py-2 max-md:flex-wrap max-md:gap-y-1 dark:border-surface-700"
    >
      <button type="button" class="btn-tertiary" (click)="back()">
        <app-icon name="lucideArrowLeft" />
        <span>{{ 'editor.back_to_list' | transloco }}</span>
      </button>

      @if (created()) {
        <button
          type="button"
          class="icon-button"
          [attr.aria-label]="'editor.reload_msg' | transloco"
          [title]="'editor.reload_msg' | transloco"
          [disabled]="facade.saving()"
          (click)="reloadMessage()"
        >
          <app-icon name="lucideRefreshCw" />
        </button>
      }

      <div class="flex min-w-0 flex-1 items-center gap-2 max-md:min-w-40">
        <span class="truncate font-semibold">
          {{ title() || ('editor.header.untitled' | transloco) }}
        </span>
        <!-- Route-based: resolves the active editor tab's help section (edit / status /
             comments / history) from route data — see editor.routes.ts. -->
        <app-help-anchor />
      </div>

      <!-- Chip + Save key on hasUnsavedChanges — the user has touched the working copy AND its
           content actually differs from the baseline, or the message is not stored (a copy, a new
           message, a template's result), which can be saved at once. Reverting an edit on a
           stored message back to its loaded value clears the unsaved state. While a file uploads the
           chip says so, and Save can be pressed: it waits for the file. -->
      @if (facade.editable()) {
        <span
          class="flex items-center gap-1.5 text-sm max-md:w-full"
          [class.text-warning]="holdsWork()"
          [class.text-fg-subtle]="!holdsWork()"
          data-testid="save-state"
        >
          @if (facade.uploadingFile()) {
            <app-icon name="lucideLoaderCircle" [spin]="true" />
          } @else {
            <span class="h-1.5 w-1.5 rounded-full bg-current" aria-hidden="true"></span>
          }
          {{ saveState() | transloco }}
        </span>
        <button type="button" class="btn-tertiary" (click)="clear()">
          <app-icon name="lucideEraser" />
          <span>{{ 'editor.clear' | transloco }}</span>
        </button>
      }
      @if (facade.editableNow()) {
        <button type="button" class="btn-primary" [disabled]="saveDisabled()" (click)="save()">
          @if (facade.saving() || waiting()) {
            <app-icon name="lucideLoaderCircle" [spin]="true" />
          } @else {
            <app-icon name="lucideSave" />
          }
          <span>{{ 'editor.save_msg' | transloco }}</span>
        </button>
      }
      <ng-content select="[headerActions]" />
    </header>
    <app-confirm />
  `,
  host: { class: 'contents' },
})
export class EditorViewHeader {
  private readonly router = inject(Router);
  private readonly language = inject(LanguageService);
  private readonly desc = inject(MessageDescService);
  private readonly lastMessagesView = inject(LastMessagesViewService);
  private readonly confirm = inject(ConfirmService);
  private readonly discardConfirm = inject(DiscardConfirmService);
  private readonly transloco = inject(TranslocoService);
  private readonly notify = inject(NotificationService);
  private readonly notices = inject(MessageNoticeService);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly facade = inject(EditorFacade);

  /** Reload targets the server-side message — hidden for never-saved copy/template drafts. */
  protected readonly created = computed<boolean>(() => !!this.facade.message()?.created);

  /** Save was pressed while a file uploads: it goes once the upload has ended. */
  protected readonly waiting = signal(false);

  /** What leaving or reloading would drop: unsaved changes, a file on its way, or a message ID being looked up. */
  protected readonly holdsWork = computed<boolean>(
    () => this.facade.hasUnsavedChanges() || this.facade.uploading(),
  );

  protected readonly saveState = computed<string>(() => {
    if (this.facade.uploadingFile()) {
      return this.waiting() ? 'editor.header.savesAfterUpload' : 'editor.header.uploading';
    }
    return this.facade.hasUnsavedChanges() ? 'editor.header.unsaved' : 'editor.header.saved';
  });

  /**
   * Nothing to save, a save on its way or waiting for an upload, or a load on its way that replaces what
   * is held.
   */
  protected readonly saveDisabled = computed<boolean>(
    () =>
      !this.holdsWork() ||
      this.waiting() ||
      this.facade.saving() ||
      this.facade.loadStatus() === 'loading',
  );

  protected readonly title = computed<string>(() => {
    const message = this.facade.message();
    if (!message) {
      return '';
    }
    return (
      this.desc.descForLangOrDefault(message.descs, this.language.selectedLanguage())?.title ?? ''
    );
  });

  /** Back to the messages view the user came from (table/grid/details/map, filters intact). */
  protected back(): void {
    void this.router.navigateByUrl(this.lastMessagesView.lastUrl());
  }

  /**
   * Discard the working copy and re-resolve the message from the backend. Genuine unsaved changes
   * ({@link EditorFacade.hasUnsavedChanges}) gate the discard behind the shared discard confirm
   * (with the reload-specific wording); a file still uploading, which the reload ends, does too. The
   * button is disabled while a save runs: a read made before the save is stored would bring the old
   * message back, and the next save would overwrite the first. The save reads the message afresh itself.
   */
  protected async reloadMessage(): Promise<void> {
    if (
      this.holdsWork() &&
      !(await this.discardConfirm.confirmDiscard(
        this.facade.uploading() ? this.facade.uploadLeaveQuestion() : 'editor.header.reloadConfirm',
      ))
    ) {
      return;
    }
    this.facade.reload();
  }

  /**
   * Validate, confirm a VERIFIED reset, wait for a file still uploading, then save + reload (landing on
   * the edit route).
   */
  protected save(): void {
    if (this.facade.saving() || this.waiting()) {
      return;
    }
    const validation = this.facade.validateForSave();
    if (!validation.ok) {
      this.notify.error(validation.errorKey ?? 'editor.save.error');
      return;
    }
    if (this.facade.message()?.status === 'VERIFIED') {
      this.confirm.confirmNeutral({
        message: this.transloco.translate('editor.save_verified'),
        acceptLabel: this.transloco.translate('editor.save.verifiedAccept'),
        rejectLabel: this.transloco.translate('editor.save.verifiedReject'),
        accept: () => this.saveAfterUploads(),
      });
      return;
    }
    this.saveAfterUploads();
  }

  /**
   * A save gives the message a new edit folder, and a file that arrives in the old one is lost. So the
   * save waits, and takes the message as it stands then: the form stays open meanwhile. A failed upload
   * has said so itself, and the rest is saved. When the message was left meanwhile, or its changes given
   * up with Reload, nothing is. A typed message ID whose look-up failed is looked up again and waited for.
   */
  private saveAfterUploads(): void {
    this.facade.lookUpAgain();
    if (!this.facade.uploading()) {
      this.doSave();
      return;
    }
    const loadSeq = this.facade.loadSeq();
    this.waiting.set(true);
    void this.facade.uploadsEnded().then(() => {
      this.waiting.set(false);
      const sameMessage = this.facade.message() && this.facade.loadSeq() === loadSeq;
      if (!sameMessage || this.facade.reloading() || !this.facade.hasUnsavedChanges()) {
        return;
      }
      const validation = this.facade.validateForSave();
      if (!validation.ok) {
        this.notify.error(validation.errorKey ?? 'editor.save.error');
        return;
      }
      this.doSave();
    });
  }

  private doSave(): void {
    // The save would drop a message ID that may well be one, so it is not sent.
    const failedLookUps = this.facade.failedLookUps();
    if (failedLookUps.length > 0) {
      this.notify.error('editor.field.references.lookUpFailed', { ids: failedLookUps.join(', ') });
      return;
    }
    const saving = this.facade.message();
    const stillShown = this.facade.watchShown();
    this.facade.save().subscribe({
      next: ({ message, open, channelsWithoutText, adjusted, referencesLeftOut }) => {
        this.notices.tell('success', message, open, 'editor.save.success');
        if (referencesLeftOut.length) {
          this.notices.tell('warn', message, open, 'editor.field.references.leftOut', {
            ids: referencesLeftOut.join(', '),
          });
        }
        if (channelsWithoutText.length) {
          this.notices.tell('warn', message, open, 'editor.save.channelsWithoutText', {
            channels: channelsWithoutText.join(', '),
          });
        }
        if (!adjusted) {
          this.notices.tell('warn', message, open, 'editor.save.notAdjusted');
        }
        if (!open) {
          return; // another message is open by now: it stays, with its edits
        }
        // A save from an edit-family route lands on the canonical edit URL (a first save of a
        // copy/template mints the real id). Saving from the status / comments / history tabs
        // stays put — their :id is already the saved id, and switching tabs would be jarring.
        this.showStoredAddress(message.id);
      },
      error: (error: unknown) => {
        // The backend refused the token, or the token could not be renewed and the save was not sent.
        const refusedToken = error instanceof HttpErrorResponse && error.status === 401;
        if (refusedToken || this.facade.sessionEnded()) {
          this.tellSessionEnded(saving, stillShown());
          return;
        }
        // A 400 is a message the backend does not take, and its detail says why. Any other
        // failure's detail may be raw exception text, which is never shown.
        const refused = error instanceof HttpErrorResponse && error.status === 400;
        const detail = refused ? problemDetail(error) : undefined;
        if (detail === undefined) {
          this.notices.tell('error', saving, stillShown(), 'editor.save.error');
        } else {
          this.notices.tell('error', saving, stillShown(), 'editor.save.refused', { detail });
        }
      },
    });
  }

  /**
   * Go to the address of the message just stored. Not while another navigation is on its way: it may wait
   * for the answer to "the message is still being saved, go on?", and a new one would end it, so that Yes
   * went nowhere. Then the address follows only if that one leaves the editor where it is.
   */
  private showStoredAddress(id: string): void {
    if (!EDIT_FAMILY_URL.test(this.router.url)) {
      return;
    }
    if (!this.router.currentNavigation()) {
      void this.router.navigate(['/editor/edit', id]);
      return;
    }
    if (this.destroyRef.destroyed) {
      return;
    }
    this.router.events
      .pipe(
        filter((event) => endsNavigation(event) && !this.undoneByHistory(event)),
        // The router lets go of a navigation only after its last event.
        delay(0),
        filter(() => !this.router.currentNavigation()),
        take(1),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe(() => {
        if (this.facade.message()?.id === id && EDIT_FAMILY_URL.test(this.router.url)) {
          void this.router.navigate(['/editor/edit', id]);
        }
      });
  }

  /**
   * A refused Back or Forward: the router moves the browser's history back to the page shown, which comes
   * as a navigation of its own. An address set before that would be written over the wrong entry.
   */
  private undoneByHistory(event: RouterEvent): boolean {
    return (
      event instanceof NavigationCancel &&
      event.code === NavigationCancellationCode.GuardRejected &&
      this.router.currentNavigation()?.trigger === 'popstate'
    );
  }

  /**
   * The page is a guest's from now on and offers no Save, also after a login in another tab, and a login
   * here loads the page anew. So the notice says how to keep what is typed, and stays until it is closed.
   */
  private tellSessionEnded(message: Message | undefined, shown: boolean): void {
    if (!shown) {
      this.notices.tell('error', message, false, 'editor.save.sessionEnded');
      return;
    }
    this.notify.notify({
      severity: 'error',
      summaryKey: 'editor.save.sessionEnded',
      detailKey: 'editor.save.sessionEndedHelp',
      life: 0,
    });
  }

  /**
   * Discard everything and return to the editor Start screen. When there are genuine unsaved changes
   * ({@link EditorFacade.hasUnsavedChanges}, which includes a copy or new message never saved) the
   * shared discard confirm gates the reset; a stored message with nothing changed (or an edit
   * reverted) clears straight through. A file still uploading asks too. While the only thing unsaved is a
   * save that is still running, the question says so.
   */
  protected async clear(): Promise<void> {
    if (this.holdsWork() && !(await this.confirmClear())) {
      return;
    }
    this.doClear();
  }

  private confirmClear(): Promise<boolean> {
    if (this.facade.uploading()) {
      return this.discardConfirm.confirmDiscard(this.facade.uploadLeaveQuestion());
    }
    return this.facade.onlySaveRunning()
      ? this.discardConfirm.confirmDiscard('editor.header.saveLeaveConfirm')
      : this.discardConfirm.confirmDiscard();
  }

  /**
   * Drop the whole working state (message, baseline, dirty/touched flags — the field expand map
   * follows the cleared baseline) and land on the Start screen, so the editor is back at a true
   * blank slate. The reset happens BEFORE navigating, so the route guards see a pristine editor.
   */
  private doClear(): void {
    this.facade.resetWorkingState();
    void this.router.navigate(['/editor']);
  }
}
