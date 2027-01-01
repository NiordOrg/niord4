import { httpResource } from '@angular/common/http';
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

import { APP_CONFIG } from '../../../core/config/app-config.token';
import { LanguageService } from '../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../core/notifications/notification.service';
import { pathSegments } from '../../../shared/api/path-segment';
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
  private readonly apiBaseUrl = inject(APP_CONFIG).apiBaseUrl;

  readonly domainId = input<string | null>(null);

  private readonly picker = viewChild.required(TreePicker<T>);
  /** The roots of the tree, read when it is first opened and again when the domain or the language changes. */
  protected readonly roots = signal<readonly T[]>([]);
  protected readonly selectedIdList = computed(() => this.value().map((item) => item.id));

  /**
   * The chosen entries that have names, but none in the language of the page. With `initialIds` the
   * field reads its entries again after a switch, so there is nothing to look up.
   */
  private readonly lackingIds = computed(() => {
    if (this.initialIds()?.length) return '';
    const lang = this.uiLanguage.selectedLanguage();
    return pathSegments(
      this.value()
        .filter(
          (item) =>
            item.descs?.length && !item.descs.some((desc) => desc.lang === lang && desc.name),
        )
        .map((item) => item.id),
    );
  });
  /** Their names, for the labels alone: the chosen entries stay as they were given. */
  private readonly lookup = httpResource<readonly T[]>(() => {
    const ids = this.lackingIds();
    return ids === ''
      ? undefined
      : {
          url: `${this.apiBaseUrl}${this.searchPath}/${ids}`,
          params: { lang: this.uiLanguage.selectedLanguage() },
        };
  });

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

  /** The path of the search, which with ids after it answers those entries. */
  protected abstract readonly searchPath: '/areas/search' | '/categories/search';

  /** The tree of a domain, or the whole tree without one. */
  protected abstract getRoots(domainId: string | undefined): Observable<readonly T[]>;

  /**
   * The name of a chosen entry in the language of the page. A loaded message holds each name in
   * every language, but a search answers in the one it was asked in, so after a switch the name is
   * looked up. Until it is there, and for an entry with no name in the language, it is the first
   * name the entry has.
   */
  protected nameOf(item: T): string | undefined {
    const lang = this.uiLanguage.selectedLanguage();
    const nameIn = (entry: T | undefined) => entry?.descs?.find((desc) => desc.lang === lang)?.name;
    const found = this.lookup.hasValue() ? this.lookup.value() : [];
    return nameIn(item) ?? nameIn(found.find(({ id }) => id === item.id)) ?? item.descs?.[0]?.name;
  }

  /** The names of the chosen entries in one line, for a text beside the field. */
  namesOf(items: readonly T[]): string {
    return items
      .map((item) => this.nameOf(item))
      .filter((name) => !!name)
      .join(', ');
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
