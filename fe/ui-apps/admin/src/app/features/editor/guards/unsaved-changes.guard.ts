import { inject } from '@angular/core';
import { CanDeactivateFn } from '@angular/router';

import { DiscardConfirmService } from '../../../shared/services/discard-confirm.service';
import { EditorCommentsStore } from '../services/editor-comments.store';
import { EditorFacade } from '../services/editor-facade';

/** Editor routes whose activation REPLACES the working copy (edit / copy / template loads). */
const REPLACING_URL = /^\/editor\/(edit|copy)(\/|$)/;

/** The other tabs, with the id of the message they show. */
const TAB_URL = /^\/editor\/(?:status|comments|history)\/([^/?;#]+)/;

/** The editor's Start screen: the bare `/editor`, with or without a query or fragment. */
const START_URL = /^\/editor\/?(?:[?#;]|$)/;

/** Whether a URL stays inside the editor shell, so that {@link editorExitGuard} does not run. */
export const STAYS_IN_EDITOR = /^\/editor(?:[/?;#]|$)/;

/**
 * Ask before the message is left: about the upload or the look-up of a message ID that ends with it, its
 * save that is still running, or its unsaved changes. `alsoHeld` says that the page left holds changes of
 * its own; a half-typed comment is looked for here. Either is lost, whatever becomes of the save.
 */
function confirmLeave(facade: EditorFacade, alsoHeld = false): Promise<boolean> {
  const discard = inject(DiscardConfirmService);
  if (facade.uploading()) {
    return discard.confirmDiscard(facade.uploadLeaveQuestion());
  }
  return facade.onlySaveRunning() && !alsoHeld && !inject(EditorCommentsStore).hasComposeDraft()
    ? discard.confirmDiscard('editor.header.saveLeaveConfirm')
    : discard.confirmDiscard();
}

/** The `:id` of an `/editor/edit/:id` URL, or undefined for copy / template / non-edit URLs. */
function editUrlId(url: string): string | undefined {
  return /^\/editor\/edit\/([^/?;#]+)/.exec(url)?.[1];
}

/** Unsaved changes, a file on its way, or a half-typed comment: what leaving the message drops. */
function holdsWork(facade: EditorFacade): boolean {
  return (
    facade.hasUnsavedChanges() ||
    facade.uploading() ||
    inject(EditorCommentsStore).hasComposeDraft()
  );
}

/**
 * The Start-screen rule, shared by {@link unsavedChangesGuard} and `templateExecutionGuard` so the
 * two cannot drift apart. A stored message's working copy stays reachable from Start (opening the
 * same id again dedupes onto it), so going there with its edits needs no prompt. A message the
 * database does not hold (no `created`: a copy, a new message, a template's result) cannot be
 * reached again from Start — nothing links back to it — so going there asks first, the browser's
 * Back included; on Yes the working state is dropped, so neither the leave guard nor a later
 * Forward asks again for work that is gone. A message whose save ended while the prompt was open is
 * stored by then, and is kept like any other.
 *
 * Returns the prompt's answer, or undefined when the rule does not decide (the next URL is not
 * Start, nothing is unsaved, or the message is stored) and the calling guard goes on. `alsoHeld`:
 * the page left holds changes of its own, which the prompt covers as well. Call it
 * inside the guard's injection context.
 */
export function confirmStartWithUnstoredMessage(
  facade: EditorFacade,
  nextUrl: string,
  alsoHeld = false,
): Promise<boolean> | undefined {
  if (!START_URL.test(nextUrl) || !facade.hasUnsavedChanges() || facade.message()?.created) {
    return undefined;
  }
  return confirmLeave(facade, alsoHeld).then((discard) => {
    if (discard && !facade.message()?.created) {
      facade.resetWorkingState();
    }
    return discard;
  });
}

/**
 * The replacing rule, shared by {@link unsavedChangesGuard} and `templateExecutionGuard` so the
 * two cannot drift apart: whether going to `nextUrl` replaces the working copy. An edit-family
 * route (`/editor/edit*`, `/editor/copy*`) loads afresh — a copy always fetches a new copy — except
 * the Edit tab of the SAME message, whose same-id load dedupes onto the live working copy, edits
 * intact. The Status, Comments and History tabs keep the working copy too, but only of the message in
 * their address, and only when it is stored: with any other they read theirs in its place (the browser's
 * Back from a copy to the original's Status tab). It says nothing about unsaved changes; the calling
 * guard checks those.
 */
export function replacesWorkingCopy(facade: EditorFacade, nextUrl: string): boolean {
  const tabId = TAB_URL.exec(nextUrl)?.[1];
  if (tabId !== undefined) {
    const message = facade.message();
    return tabId !== message?.id || !message.created;
  }
  if (!REPLACING_URL.test(nextUrl)) {
    return false;
  }
  const nextId = editUrlId(nextUrl);
  return nextId === undefined || nextId !== facade.message()?.id;
}

/**
 * Child guard on the editor's child routes: blocks a navigation that replaces the shared working
 * copy ({@link replacesWorkingCopy}) while there are genuine user edits. Switching to the status /
 * comments / history tabs of the same message keeps the working copy alive, so it passes silently;
 * leaving the editor entirely is {@link editorExitGuard}'s job (returning true here avoids a
 * double prompt). Keyed on `hasUnsavedChanges`: a touched edit whose content actually differs, or
 * a loaded message the database does not hold (a copy, a new message, a template's result), so
 * reverting an edit on a stored message does not nag, but leaving an unsaved copy asks.
 * Programmatic copy/template/reload navigation is allow-listed via `EditorFacade.bypassGuardOnce()`.
 *
 * The Start screen follows {@link confirmStartWithUnstoredMessage}: with a stored message's edits
 * it passes silently, with a message the database does not hold it asks first.
 *
 * A half-typed comment on the Comments tab (`EditorCommentsStore.hasComposeDraft`) counts like an
 * edit: it survives tab switches and the Start screen, and is dropped by a navigation that replaces
 * the working copy (the store keys it on the message id), so that one asks first.
 *
 * A file that is still uploading ends with the edit form, and so does the look-up of a typed message ID.
 * Another tab, the Start screen with a stored message and the template page keep the message, so going
 * there waits until it has ended (the header says that a file uploads); a navigation that replaces the
 * working copy asks, as for an edit.
 *
 * While the only thing unsaved is a save that is still running, the prompt says that instead.
 *
 * Prompts through the app discard-confirm dialog (the router awaits the promise); only the
 * companion `beforeunload` tab-close prompt stays on the native mechanism, which is all the
 * browser permits there.
 */
export const unsavedChangesGuard: CanDeactivateFn<unknown> = (
  _component,
  _currentRoute,
  _currentState,
  nextState,
) => {
  const facade = inject(EditorFacade);
  if (facade.consumeGuardBypass()) {
    return true;
  }
  if (!holdsWork(facade)) {
    return true;
  }
  const toStart = confirmStartWithUnstoredMessage(facade, nextState.url);
  if (toStart) {
    return toStart;
  }
  if (!replacesWorkingCopy(facade, nextState.url)) {
    return facade.uploading() && STAYS_IN_EDITOR.test(nextState.url)
      ? facade.uploadsEnded().then(() => true)
      : true;
  }
  return confirmLeave(facade);
};

/**
 * Parent guard on the editor route itself: blocks leaving the editor entirely while there are
 * genuine unsaved changes — the shell teardown drops the working copy — or while a half-typed comment
 * is held or a file is still uploading, which the teardown drops too. Tab switches never deactivate the
 * parent route, so this cannot fire inside the editor; the child routes carry
 * {@link unsavedChangesGuard} for the intra-editor navigations that replace the working copy.
 */
export const editorExitGuard: CanDeactivateFn<unknown> = () => {
  const facade = inject(EditorFacade);
  return holdsWork(facade) ? confirmLeave(facade) : true;
};
