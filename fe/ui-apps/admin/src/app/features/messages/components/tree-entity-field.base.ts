import {
  computed,
  Directive,
  effect,
  inject,
  input,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import type { Observable, Subscription } from 'rxjs';

import { LanguageService } from '../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../core/notifications/notification.service';
import type { HierarchicalEntity } from '../../../shared/components/entity-tree/hierarchical-entity.model';
import { TreePicker } from '../../../shared/components/tree-picker/tree-picker';
import { EntityMultiselectField } from '../../../shared/forms/entity-multiselect-field';

/** The ids of a tree, at every level. */
function idsOf(
  entities: readonly HierarchicalEntity[],
  ids = new Set<number | string>(),
): ReadonlySet<number | string> {
  for (const entity of entities) {
    ids.add(entity.id);
    idsOf(entity.children ?? [], ids);
  }
  return ids;
}

/**
 * A multi-select of areas or categories, found by typing or in the checkbox tree behind the
 * magnifier. Both offer the same: with a `domainId` the search and the tree are asked for that
 * domain, without one both hold everything.
 */
@Directive()
export abstract class TreeEntityField<
  T extends HierarchicalEntity & { readonly id: number },
> extends EntityMultiselectField<T, number> {
  private readonly notifications = inject(NotificationService);
  private readonly uiLanguage = inject(LanguageService);

  readonly domainId = input<string | null>(null);

  private readonly picker = viewChild.required(TreePicker<T>);
  /** The roots of the tree, read when it is first opened and again when the domain or the language changes. */
  protected readonly roots = signal<readonly T[]>([]);
  protected readonly selectedIdList = computed(() => this.value().map((item) => item.id));

  /** Whether the tree was ever asked for: until then a change of domain or language reads nothing. */
  private rootsWanted = false;
  /** Whether `roots` is the tree of the present domain and language. */
  private rootsCurrent = false;
  private reading: Subscription | undefined;
  /** Where a click asked for the tree while it was not read yet. */
  private openAt: HTMLElement | undefined;

  constructor() {
    super();
    effect(() => {
      this.domainId();
      this.uiLanguage.selectedLanguage(); // the names are translated by the server
      untracked(() => {
        if (this.rootsWanted) this.readRoots();
      });
    });
  }

  /** The tree of a domain, or the whole tree without one. */
  protected abstract getRoots(domainId: string | undefined): Observable<readonly T[]>;

  /**
   * The name in the language of the page, else the first the entry has: a search answers in one
   * language, while a message a template wrote holds its categories in all of them.
   */
  protected nameOf(item: T): string | undefined {
    const lang = this.uiLanguage.selectedLanguage();
    return item.descs?.find((desc) => desc.lang === lang)?.name ?? item.descs?.[0]?.name;
  }

  protected idOf(item: T): number {
    return item.id;
  }
  /** A filter restored from a URL pushes `{ id }` stubs; a resolved entry carries `descs`. */
  protected override isResolved(item: T): boolean {
    return item.descs != null;
  }

  /** Search button: the anchored checkbox-tree popover. */
  protected openPicker(event: MouseEvent): void {
    if (!(event.currentTarget instanceof HTMLElement)) return;
    if (this.rootsCurrent) {
      this.picker().toggle(event.currentTarget);
      return;
    }
    this.openAt = event.currentTarget;
    this.readRoots();
  }

  /** Only the last read counts: an answer for the domain before must not replace the present one. */
  private readRoots(): void {
    this.rootsWanted = true;
    this.rootsCurrent = false;
    this.reading?.unsubscribe();
    this.reading = this.getRoots(this.domainId() ?? undefined)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (roots) => {
          this.roots.set(roots);
          this.rootsCurrent = true;
          const anchor = this.openAt;
          this.openAt = undefined;
          if (anchor) this.picker().open(anchor);
        },
        // The next click reads again; only a click is told that its read failed.
        error: () => {
          if (this.openAt) this.notifications.error('common.fetchError');
          this.openAt = undefined;
        },
      });
  }

  /**
   * Live-apply: the picker emits, on every tick, all chosen entries its tree holds. A chosen entry
   * the tree does not hold (an inactive one, or one of another domain) keeps its place.
   */
  protected onPickerChange(picked: readonly T[]): void {
    const held = idsOf(this.roots());
    const next = [...picked];
    this.value().forEach((item, index) => {
      if (!held.has(item.id)) next.splice(index, 0, item);
    });
    this.onSelect(next);
  }
}
