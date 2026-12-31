import { HttpErrorResponse } from '@angular/common/http';
import { computed, inject, signal } from '@angular/core';
import { TranslocoService } from '@jsverse/transloco';
import {
  catchError,
  concatMap,
  EMPTY,
  type Observable,
  Subject,
  type Subscription,
  switchMap,
  tap,
} from 'rxjs';

import { NotificationService } from '../../../core/notifications/notification.service';
import { problemDetail } from '../../../shared/api/problem-detail';
import { wasUnanswered } from '../../../shared/api/unanswered';
import type { EntityTreeMove } from '../../../shared/components/entity-tree/entity-tree';
import type { HierarchicalEntity } from '../../../shared/components/entity-tree/hierarchical-entity.model';
import { ConfirmService } from '../../../shared/services/confirm.service';
import { discardMessageKey } from '../../../shared/services/discard-confirm.service';
import { RefusalNoticeService } from '../services/refusal-notice.service';
import { RunningSavesService, type SavedEntryKind } from '../services/running-saves.service';
import { notifyRefusal } from '../utils/notify-refusal';

/** An inline-editor model with an add/edit mode (drives move-sibling enablement). */
export interface EditorModelWithMode {
  readonly mode: 'add' | 'edit';
}

/**
 * Shared controller base for the master-detail admin sections (Areas, Categories). Owns the selection
 * + editor-dirty state, the toolbar enablement computeds, the discard guard (`beforeunload` +
 * in-page), and the tree-mutation handlers (move-sibling, delete, drag-reparent) — all keyed off a
 * `keyPrefix` for i18n. Subclasses supply the API calls + how a node loads/builds into their editor
 * model via the abstract hooks. Not a component: subclasses are the `@Component`s and provide the
 * `ConfirmService` this base injects.
 */
export abstract class HierarchicalAdminPage<
  TNode extends HierarchicalEntity,
  TEditorModel extends EditorModelWithMode,
> {
  protected readonly confirm = inject(ConfirmService);
  protected readonly transloco = inject(TranslocoService);
  protected readonly notifications = inject(NotificationService);

  private readonly refusals = inject(RefusalNoticeService);
  private readonly runningSaves = inject(RunningSavesService);

  /** What the section's entries are, for {@link RunningSavesService}. */
  protected abstract readonly entryKind: SavedEntryKind;
  /** i18n key prefix for this section, e.g. `admin.areas` / `admin.categories`. */
  protected abstract readonly keyPrefix: string;

  /** The tree-selected node (a light tree ref); drives toolbar enablement + highlight. */
  protected readonly selectedNode = signal<TNode | undefined>(undefined);
  protected readonly editorModel = signal<TEditorModel | undefined>(undefined);
  protected readonly editorDirty = signal(false);
  protected readonly editorSaving = signal(false);
  /** The detail read in flight; ended by whatever else takes the editor (`cancelLoad`). */
  private pendingLoad: Subscription | undefined;

  /**
   * The moves up and down asked for, sent one after another: of two that cross, the server refuses
   * the later one.
   */
  private readonly siblingMoves = new Subject<{ readonly id: number; readonly moveUp: boolean }>();

  constructor() {
    this.siblingMoves
      .pipe(
        concatMap(({ id, moveUp }) =>
          this.changeSort(id, moveUp).pipe(
            tap(() => this.refresh()),
            catchError((error: unknown) => {
              if (this.toldUnanswered(error)) return EMPTY;
              notifyRefusal(
                this.notifications,
                error,
                `${this.keyPrefix}.toast.moveRefused`,
                `${this.keyPrefix}.toast.moveError`,
              );
              return EMPTY;
            }),
          ),
        ),
      )
      .subscribe();
  }

  readonly hasSelection = computed(() => this.selectedNode() !== undefined);
  /** Highlights the selected node in the tree (reactive, so nested rows repaint too). */
  readonly selectedIds = computed<readonly (number | string)[]>(() => {
    const node = this.selectedNode();
    return node === undefined ? [] : [node.id];
  });
  /** Sibling move is edit-only and blocked while the form has unsaved edits. */
  readonly moveDisabled = computed(() => this.editorModel()?.mode !== 'edit' || this.editorDirty());

  /** Read by the route CanDeactivate guard (leaving the section). */
  hasUnsavedChanges(): boolean {
    return this.editorDirty();
  }
  isSaving(): boolean {
    return this.editorSaving();
  }
  /** Native reload / tab-close prompt while an edit is in flight (the only leg the router can't cover). */
  onBeforeUnload(event: BeforeUnloadEvent): void {
    if (this.editorDirty()) {
      event.preventDefault();
    }
  }

  // ── subclass hooks ───────────────────────────────────────────────────────────
  /** The current tree nodes (the page facade's entities). */
  protected abstract nodes(): readonly TNode[];
  /** Fetch the full detail for `node` as an edit-mode model; the base puts it in the editor. */
  protected abstract fetchEditModel(node: TNode): Observable<TEditorModel>;
  /** Set `editorModel` to an add-mode model parented to the current selection. */
  protected abstract buildAddModel(): void;
  protected abstract moveEntity(id: number, parentId: number | null): Observable<unknown>;
  protected abstract changeSort(id: number, moveUp: boolean): Observable<unknown>;
  protected abstract deleteEntity(id: number): Observable<unknown>;
  protected abstract refresh(): void;

  // ── handlers (wired from the shell's outputs) ────────────────────────────────
  protected select(node: TNode): void {
    // Guard first: switching selection replaces the editor, so an unsaved edit would be lost. On
    // cancel the current selection (and its tree highlight) stays put.
    this.guardUnsaved(() => {
      this.cancelLoad();
      this.selectedNode.set(node);
      // The entry edited before leaves the editor at once: while the read runs, and when it fails,
      // the form must not stand open on another entry than the one the tree marks.
      this.editorModel.set(undefined);
      this.editorDirty.set(false);
      const read = this.fetchEditModel(node);
      // An entry whose own save still runs is read when that is answered, so that it opens on what
      // was saved.
      this.pendingLoad = this.runningSaves
        .whenAnswered(this.entryKind, node.id)
        .pipe(switchMap(() => read))
        .subscribe({
          next: (model) => this.editorModel.set(model),
          error: () => this.notifications.error(`${this.keyPrefix}.toast.loadError`),
        });
    });
  }

  protected add(): void {
    this.guardUnsaved(() => {
      this.cancelLoad();
      this.buildAddModel();
    });
  }

  /** A late answer must not replace what the editor has gone on to show, so its read is ended. */
  private cancelLoad(): void {
    this.pendingLoad?.unsubscribe();
    this.pendingLoad = undefined;
  }

  protected moveSibling(moveUp: boolean): void {
    const id = this.selectedNode()?.id;
    if (typeof id !== 'number') return;
    this.siblingMoves.next({ id, moveUp });
  }

  protected deleteSelected(): void {
    const node = this.selectedNode();
    if (node === undefined || typeof node.id !== 'number') return;
    const id = node.id;
    this.confirm.confirmDestructive({
      header: this.transloco.translate(`${this.keyPrefix}.confirmDelete.header`),
      message: this.transloco.translate(`${this.keyPrefix}.confirmDelete.message`, {
        name: node.descs?.[0]?.name ?? '',
      }),
      accept: () => {
        this.deleteEntity(id).subscribe({
          next: () => {
            this.notifications.success(`${this.keyPrefix}.toast.deleted`);
            if (this.selectedNode()?.id === id) this.clearSelection();
            this.refresh();
          },
          error: (error: unknown) => {
            if (this.toldUnanswered(error)) return;
            this.notifyFailure(
              error,
              409,
              `${this.keyPrefix}.toast.deleteRefused`,
              `${this.keyPrefix}.toast.deleteError`,
            );
          },
        });
      },
    });
  }

  protected onNodeMoved(move: EntityTreeMove): void {
    // A move that changes the entry in the editor closes it, so typed text would be lost. The editor
    // of any other entry stays open, and nothing is asked.
    if (this.changesOpenEntry(move)) {
      this.guardUnsaved(() => this.confirmMove(move));
    } else {
      this.confirmMove(move);
    }
  }

  /**
   * Whether the move makes what the editor has read stale. The moved entry and those below it were
   * read with their old parents. An inactive entry that is the new parent, or stands above it, is made
   * active by the server; a save of the old flag would make it, and all below it, inactive again.
   */
  private changesOpenEntry({ movedId, targetParentId }: EntityTreeMove): boolean {
    const open = this.selectedNode();
    if (open === undefined) return false;
    if (this.isWithin(open.id, movedId)) return true;
    return (
      open.active === false &&
      this.editorModel()?.mode !== 'add' &&
      targetParentId !== null &&
      this.isWithin(targetParentId, open.id)
    );
  }

  /** Whether the entry `id` is the entry `rootId`, or stands below it. */
  private isWithin(id: number | string, rootId: number | string): boolean {
    if (String(id) === String(rootId)) return true;
    const below = (this.findNode(rootId)?.children ?? []) as readonly TNode[];
    return this.findNode(id, below) !== undefined;
  }

  private confirmMove(move: EntityTreeMove): void {
    const movedName = this.findNodeName(move.movedId) ?? '';
    const targetName =
      move.targetParentId === null
        ? this.transloco.translate(`${this.keyPrefix}.confirmMove.root`)
        : (this.findNodeName(move.targetParentId) ?? '');
    this.confirm.confirmNeutral({
      header: this.transloco.translate(`${this.keyPrefix}.confirmMove.header`),
      message: this.transloco.translate(`${this.keyPrefix}.confirmMove.message`, {
        name: movedName,
        target: targetName,
      }),
      accept: () => {
        const parentId = move.targetParentId === null ? null : Number(move.targetParentId);
        this.moveEntity(Number(move.movedId), parentId).subscribe({
          next: () => {
            // Asked again: another entry can have been selected since, and stays, with its edits.
            if (this.changesOpenEntry(move)) this.clearSelection();
            this.refresh();
          },
          error: (error: unknown) => {
            // It may have been carried out: what the editor holds of the entry is then stale too.
            if (wasUnanswered(error) && this.changesOpenEntry(move)) this.clearSelection();
            if (this.toldUnanswered(error)) return;
            this.notifyFailure(
              error,
              400,
              `${this.keyPrefix}.toast.moveRefused`,
              `${this.keyPrefix}.toast.moveError`,
            );
          },
        });
      },
    });
  }

  /**
   * Whether a change of the tree had no answer at all. Nobody can then say whether it was carried
   * out: a notice says so, and the tree is read again to show what stands.
   */
  private toldUnanswered(error: unknown): boolean {
    if (!wasUnanswered(error)) return false;
    this.refusals.unanswered(undefined);
    this.refresh();
    return true;
  }

  /** A node dropped on one of its own descendants: nothing is asked or sent, and a toast says why. */
  protected onMoveRefused(): void {
    this.notifications.error(`${this.keyPrefix}.toast.moveUnderItself`);
  }

  /**
   * A refusal the server explains (the given status with a problem detail, such as what still uses
   * the node) shows that reason; any other failure shows the plain error.
   */
  protected notifyFailure(
    error: unknown,
    refusedStatus: number,
    refusedKey: string,
    plainKey: string,
  ): void {
    const detail =
      error instanceof HttpErrorResponse && error.status === refusedStatus
        ? problemDetail(error)
        : undefined;
    if (detail === undefined) {
      this.notifications.error(plainKey);
    } else {
      this.notifications.error(refusedKey, { detail });
    }
  }

  /** Closes the editor of what was saved; an entry selected or added since stays, with its edits. */
  protected onEditorSaved(saved: TEditorModel): void {
    if (this.editorModel() === saved) this.clearSelection();
    this.refresh();
  }
  protected onEditorCancel(): void {
    this.clearSelection();
  }

  /** Resets selection + editor. Subclasses may `override` to also clear their own per-selection state. */
  protected clearSelection(): void {
    this.cancelLoad();
    this.editorModel.set(undefined);
    this.selectedNode.set(undefined);
    this.editorDirty.set(false);
  }

  /** Run `proceed`, first confirming a discard when the editor has unsaved changes. */
  protected guardUnsaved(proceed: () => void): void {
    if (!this.editorDirty()) {
      proceed();
      return;
    }
    // Discarding unsaved edits is data-losing → the danger-styled accept button (matching the
    // route-away discard confirm), not the neutral primary one.
    this.confirm.confirmDestructive({
      header: this.transloco.translate('shared.discard.header'),
      message: this.transloco.translate(discardMessageKey(this.editorSaving())),
      accept: proceed,
    });
  }

  protected findNodeName(id: number | string): string | undefined {
    return this.findNode(id)?.descs?.[0]?.name;
  }

  private findNode(id: number | string, nodes: readonly TNode[] = this.nodes()): TNode | undefined {
    for (const node of nodes) {
      if (node.id === id) return node;
      const found = node.children && this.findNode(id, node.children as readonly TNode[]);
      if (found) return found;
    }
    return undefined;
  }
}
