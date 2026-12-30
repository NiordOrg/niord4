import { Component, computed, effect, input, output, signal, viewChild } from '@angular/core';
import { toObservable } from '@angular/core/rxjs-interop';
import { CdkTree, CdkTreeModule } from '@angular/cdk/tree';
import { TranslocoPipe, translateSignal } from '@jsverse/transloco';
import { BehaviorSubject, type Observable, distinctUntilChanged, map, tap } from 'rxjs';

import { Icon } from '../../icons/icon';
import type { HierarchicalEntity } from '../entity-tree/hierarchical-entity.model';
import { type EntityTreeNode, toTreeNodes } from '../entity-tree/to-tree-nodes';
import { childrenByKey, filterTree, seedExpandKeys, setEquals } from '../entity-tree/tree-filter';
import { PickerPopover } from '../picker-popover/picker-popover';

/** One stable empty list for a leaf, so a leaf's children never look changed. */
const NO_CHILDREN: never[] = [];

/**
 * Anchored hierarchical multi-select popover — the Area/Category filter-chip
 * editor. Pure presentation over `@angular/cdk/tree`: the consumer passes the
 * loaded `entities` (roots with nested `children`) and the currently-applied
 * `selectedIds`, and applies each `selectionChange` immediately (live-apply).
 *
 * Selection is a pure computed over `selectedIds`, so the unidirectional loop
 * is: toggle → emit the full entity set → consumer updates the filter slice →
 * `selectedIds` changes → checkboxes reflect. No internal selection state, no
 * imperative seeding for selection — an async roots load just re-renders.
 *
 * Each node is independent (no ancestor/descendant propagation) — areas /
 * categories are filtered by their own id, not by ancestry. Done/backdrop/Esc
 * just close.
 */
@Component({
  selector: 'app-tree-picker',
  templateUrl: './tree-picker.html',
  imports: [CdkTreeModule, Icon, PickerPopover, TranslocoPipe],
  host: { class: 'contents' },
})
export class TreePicker<
  T extends HierarchicalEntity & { readonly id: number } = HierarchicalEntity & {
    readonly id: number;
  },
> {
  readonly entities = input.required<readonly T[]>();
  /** The currently-applied ids — selection state lives with the consumer. */
  readonly selectedIds = input<readonly number[]>([]);
  /** Header title as an i18n key. */
  readonly header = input<string>('');
  readonly searchPlaceholder = input<string>('messages.treePicker.searchPlaceholder');
  readonly selectionChange = output<readonly T[]>();

  private readonly shell = viewChild.required(PickerPopover);
  private readonly tree = viewChild(CdkTree);

  /** Live filter query driving the lenient filter. */
  protected readonly filterText = signal('');

  private readonly untitled = translateSignal('messages.common.untitled');

  protected readonly nodes = computed<EntityTreeNode<T>[]>(() =>
    toTreeNodes(this.entities(), {
      untitled: this.untitled(),
      expanded: (_entity, isRoot) => isRoot,
    }),
  );

  /** The (possibly pruned) roots rendered by the CDK tree. */
  protected readonly visibleRoots = computed(
    () => filterTree(this.nodes(), this.filterText()).nodes,
  );

  /**
   * CDK's nested rows read their children once, when a row is created, and a row whose key stays
   * keeps them: a search (a pruned copy of an ancestor under the same key) or new entities would
   * never reach the rows below the top level. So each row's children are served from an index of
   * the visible tree, keyed by node key, and that index is published before CDK receives the new
   * roots, because CDK walks the children of the roots as soon as it gets them.
   */
  private readonly visibleChildren = new BehaviorSubject<ReadonlyMap<string, EntityTreeNode<T>[]>>(
    new Map(),
  );
  protected readonly visibleRoots$ = toObservable(this.visibleRoots).pipe(
    tap((roots) => this.visibleChildren.next(childrenByKey(roots))),
  );

  private readonly expansionKeys = computed<ReadonlySet<string>>(
    () => {
      const nodes = this.nodes();
      const query = this.filterText().trim();
      return query ? filterTree(nodes, query).expandKeys : seedExpandKeys(nodes);
    },
    { equal: setEquals },
  );

  private readonly selectedSet = computed(() => new Set(this.selectedIds()));

  /** The EntityTreeNodes whose entity id is in `selectedIds` — drives the checkboxes. */
  protected readonly selection = computed<EntityTreeNode<T>[]>(() => {
    const ids = this.selectedSet();
    const picked: EntityTreeNode<T>[] = [];
    const walk = (list: readonly EntityTreeNode<T>[]): void => {
      for (const node of list) {
        if (ids.has(node.data.id)) picked.push(node);
        if (node.children.length) walk(node.children);
      }
    };
    walk(this.nodes());
    return picked;
  });

  protected readonly selectedCount = computed(() => this.selection().length);

  protected readonly childrenOf = (node: EntityTreeNode<T>): Observable<EntityTreeNode<T>[]> =>
    this.visibleChildren.pipe(
      map((index) => index.get(node.key) ?? NO_CHILDREN),
      distinctUntilChanged(),
    );
  protected readonly trackByKey = (_index: number, node: EntityTreeNode<T>): string => node.key;
  protected readonly keyOf = (node: EntityTreeNode<T>): string => node.key;

  constructor() {
    effect(() => {
      const tree = this.tree();
      const keys = this.expansionKeys();
      if (!tree) return;
      tree._getExpansionModel().setSelection(...keys);
    });
  }

  protected isChecked(node: EntityTreeNode<T>): boolean {
    return this.selectedSet().has(node.data.id);
  }

  /**
   * An entry that is in the tree only for one below it cannot be ticked; one that was chosen
   * before can still be taken away.
   */
  protected canToggle(node: EntityTreeNode<T>): boolean {
    return node.data.offered !== false || this.isChecked(node);
  }

  /** Open anchored at a persistent element (the chip-editor trigger button). */
  open(anchor: HTMLElement): void {
    this.shell().open(anchor);
  }

  close(): void {
    this.shell().close();
  }

  /** Filter-chip trigger: a re-click while open closes it (else open fresh). */
  toggle(anchor: HTMLElement): void {
    this.shell().toggle(anchor);
  }

  /** Toggle a node's checkbox, then emit the FULL new entity selection. */
  protected onToggleCheckbox(node: EntityTreeNode<T>): void {
    if (!this.canToggle(node)) return;
    const next = new Set(this.selectedIds());
    const id = node.data.id;
    if (next.has(id)) next.delete(id);
    else next.add(id);
    const picked: EntityTreeNode<T>[] = [];
    const walk = (list: readonly EntityTreeNode<T>[]): void => {
      for (const n of list) {
        if (next.has(n.data.id)) picked.push(n);
        if (n.children.length) walk(n.children);
      }
    };
    walk(this.nodes());
    this.onSelectionChange(picked);
  }

  protected onSelectionChange(
    value: EntityTreeNode<T> | EntityTreeNode<T>[] | null | undefined,
  ): void {
    const nodes = Array.isArray(value) ? value : value ? [value] : [];
    this.selectionChange.emit(nodes.map((node) => node.data));
  }

  protected clear(): void {
    this.selectionChange.emit([]);
  }
}
