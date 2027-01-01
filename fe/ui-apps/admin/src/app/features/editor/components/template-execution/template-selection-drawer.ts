import { httpResource } from '@angular/common/http';
import {
  Component,
  computed,
  DestroyRef,
  effect,
  inject,
  input,
  output,
  signal,
  untracked,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslocoPipe } from '@jsverse/transloco';
import { debounceTime, Subject } from 'rxjs';

import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { DomainFacade } from '../../../../core/domain/facades/domain.facade';
import { LanguageService } from '../../../../core/main-shell/services/language.service';
import { Drawer } from '../../../../shared/components/drawer/drawer';
import { EntityTree } from '../../../../shared/components/entity-tree/entity-tree';
import { ErrorBanner } from '../../../../shared/components/error-banner/error-banner';
import { MessageDetailsRenderer } from '../../../messages/components/message-details-renderer/message-details-renderer';
import type { Message } from '../../../messages/models/message.model';
import type { CategoryRef } from '../../../messages/models/messages-filter-params.model';
import type { SystemCategory } from '../../../messages/models/template.model';
import { MessageDetailsDialogService } from '../../../messages/services/message-details-dialog.service';
import { CategoriesApiService } from '../../../messages/services/api/categories-api.service';
import { categoryName, fetchHydratedTemplates, isPerPosition } from './template-search.util';

/**
 * The template SELECTION drawer — the browse-and-pick surface for choosing templates.
 * Three panes inside a wide drawer: a single-select category (ancestor) filter
 * fed by the real category tree, a searchable checklist of the domain's TEMPLATE categories (each
 * tagged per-position / template-level), and an example panel that renders the hovered template's
 * linked example message. Confirming emits the checked templates (hydrated with their
 * `stdTemplateFields` / `templateParams`) — the execution view reconciles them into its ordered set.
 *
 * All data is backend-driven: `GET /categories/category-roots` (tree, domain-scoped), `GET
 * /categories/search?type=TEMPLATE` (list, domain-scoped), `getTemplateDetails` (hydration) and
 * `GET /messages/message/{id}` (example).
 *
 * A failed read says so in its own pane, with a retry that reads that part again, rather than
 * reading as "no categories" or "no templates": the tree's failure in the tree pane, the list's in
 * the list pane, an example's in the example pane. Each failure is kept apart, so one read that
 * failed never hides another that worked, and a new search does not clear the tree's failure.
 */
@Component({
  selector: 'app-template-selection-drawer',
  imports: [TranslocoPipe, Drawer, EntityTree, ErrorBanner, MessageDetailsRenderer],
  templateUrl: './template-selection-drawer.html',
  host: { class: 'contents' },
})
export class TemplateSelectionDrawer {
  private readonly categoriesApi = inject(CategoriesApiService);
  private readonly domain = inject(DomainFacade);
  private readonly language = inject(LanguageService);
  private readonly apiBaseUrl = inject(APP_CONFIG).apiBaseUrl;
  private readonly destroyRef = inject(DestroyRef);
  private readonly detailsDialog = inject(MessageDetailsDialogService);

  /** Parent-owned visibility. */
  readonly visible = input<boolean>(false);
  /** The templates already chosen — pre-checked when the drawer opens. */
  readonly preselected = input<readonly SystemCategory[]>([]);

  /** The checked templates (hydrated), emitted on Confirm. */
  readonly confirmed = output<readonly SystemCategory[]>();
  /** A close intent passed the drawer's gate (parent flips `visible`). */
  readonly closed = output<void>();

  protected readonly lang = computed<string>(() => this.language.selectedLanguage());

  protected readonly roots = signal<readonly CategoryRef[]>([]);
  /** The domain `roots` was read for, or null when it is to be read. */
  private rootsDomain: string | undefined | null = null;

  /** The selected parent-category filter (undefined = all templates). */
  protected readonly ancestorId = signal<number | undefined>(undefined);
  protected readonly searchName = signal('');
  protected readonly results = signal<readonly SystemCategory[]>([]);
  protected readonly loading = signal(false);
  /** The category tree could not be read; set and cleared only by {@link loadRoots}. */
  protected readonly rootsFailed = signal(false);
  /** The template list could not be read; set and cleared only by {@link fetch}. */
  protected readonly listFailed = signal(false);
  /**
   * The checked templates by id. The templates themselves, not their ids: a search or a category
   * takes a checked template out of `results`, and it stays chosen.
   */
  protected readonly checked = signal<ReadonlyMap<number, SystemCategory>>(new Map());

  /** The template whose example is shown in the right pane (on hover). */
  protected readonly hovered = signal<SystemCategory | undefined>(undefined);
  private readonly hoveredMessageId = computed<string | undefined>(() => this.hovered()?.messageId);

  /** The hovered template's example message, localized to the active language, or idle when none. */
  protected readonly example = httpResource<Message>(() => {
    const id = this.hoveredMessageId();
    return id
      ? {
          url: `${this.apiBaseUrl}/messages/message/${encodeURIComponent(id)}`,
          // Localize to the active language: the backend filters descs to `lang`, so the example
          // renders in ONE language. Without it a partially-translated example mixes DA and EN
          // (the renderer falls back to descs[0] per entity).
          params: { lang: this.lang() },
        }
      : undefined;
  });

  protected readonly selectedCount = computed<number>(() => this.checked().size);

  private readonly search$ = new Subject<void>();
  private fetchSeq = 0;

  constructor() {
    // Debounce only free-text typing; category-filter changes and open re-fetch immediately.
    this.search$.pipe(debounceTime(300), takeUntilDestroyed()).subscribe(() => this.fetch());

    // Opening edge: (lazily) load the category tree, seed the checked set from the current chosen
    // templates, clear the hover, and fetch the full domain template list.
    effect(() => {
      if (!this.visible()) {
        return;
      }
      untracked(() => this.onOpened());
    });
  }

  private onOpened(): void {
    this.checked.set(new Map(this.preselected().map((cat) => [cat.id, cat])));
    this.hovered.set(undefined);
    this.searchName.set('');
    this.ancestorId.set(undefined);
    this.loadRoots();
    this.fetch();
  }

  /** Read the category tree again after a failed read. */
  protected retryRoots(): void {
    this.loadRoots();
  }

  /** Read the template list again after a failed read. */
  protected retryList(): void {
    this.fetch();
  }

  private loadRoots(): void {
    const domainId = this.domain.sessionDomain()?.domainId;
    if (this.rootsDomain === domainId) {
      return;
    }
    this.rootsDomain = domainId;
    this.rootsFailed.set(false);
    this.categoriesApi
      .getRoots({ domainId, language: this.lang() })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        // Only parent categories (type CATEGORY) drive the ancestor filter — the TEMPLATE leaves
        // live in the checklist, not the tree.
        next: (roots) => this.roots.set(pruneToCategories(roots)),
        error: () => {
          this.rootsDomain = null; // read again by the retry or the next open
          this.rootsFailed.set(true);
        },
      });
  }

  /** Fetch + hydrate the domain template list for the current name / ancestor filter. */
  private fetch(): void {
    const seq = ++this.fetchSeq;
    this.loading.set(true);
    this.listFailed.set(false);
    fetchHydratedTemplates(this.categoriesApi, {
      domainId: this.domain.sessionDomain()?.domainId,
      language: this.lang(),
      name: this.searchName().trim() || undefined,
      ancestorId: this.ancestorId(),
    })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (results) => {
          if (seq !== this.fetchSeq) {
            return;
          }
          this.results.set(results);
          this.loading.set(false);
        },
        error: () => {
          if (seq !== this.fetchSeq) {
            return;
          }
          this.results.set([]);
          this.loading.set(false);
          this.listFailed.set(true);
        },
      });
  }

  protected onSearch(name: string): void {
    this.searchName.set(name);
    this.search$.next();
  }

  protected selectAncestor(id: number | undefined): void {
    this.ancestorId.set(id);
    this.fetch();
  }

  protected nameOf(cat: CategoryRef): string {
    return categoryName(cat, this.lang());
  }

  protected readonly isPerPosition = isPerPosition;

  protected isChecked(cat: SystemCategory): boolean {
    return this.checked().has(cat.id);
  }

  protected toggle(cat: SystemCategory): void {
    this.checked.update((checked) => {
      const next = new Map(checked);
      if (next.has(cat.id)) {
        next.delete(cat.id);
      } else {
        next.set(cat.id, cat);
      }
      return next;
    });
  }

  protected onHover(cat: SystemCategory): void {
    this.hovered.set(cat);
  }

  protected confirm(): void {
    const checked = this.checked();
    const shown = this.results().filter((cat) => checked.has(cat.id));
    const shownIds = new Set(shown.map((cat) => cat.id));
    // The checked ones the search or category hides, then the shown ones in the order of the list.
    const hidden = [...checked.values()].filter((cat) => !shownIds.has(cat.id));
    this.confirmed.emit([...hidden, ...shown]);
  }

  /** A reference's ID was clicked: the message opens over the drawer, which stays as it was. */
  protected openReference(id: string): void {
    this.detailsDialog.open(id, [id]);
  }
}

/** Recursively keep only parent categories (drop TEMPLATE leaves) for the ancestor filter tree. */
function pruneToCategories(nodes: readonly CategoryRef[]): CategoryRef[] {
  return nodes
    .filter((node) => (node as SystemCategory).type !== 'TEMPLATE')
    .map((node) => ({
      ...node,
      children: pruneToCategories((node.children ?? []) as CategoryRef[]),
    }));
}
