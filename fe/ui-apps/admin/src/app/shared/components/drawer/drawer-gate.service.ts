import { computed, Injectable, signal } from '@angular/core';

/**
 * Tracks which open drawers currently hold unsaved changes, so route-level
 * guards can block in-app navigation away from a page hosting a dirty drawer
 * (the drawer itself covers Esc/✕/mask and refresh — a route change is the
 * one close path it cannot see).
 *
 * Drawers register via `setDirty`, keyed by component instance; guards only
 * read the aggregates `anyDirty` and `allSaving`.
 */
@Injectable({ providedIn: 'root' })
export class DrawerGateService {
  /** Each drawer with unsaved changes, and whether its own save of them runs. */
  private readonly dirtyDrawers = signal<ReadonlyMap<object, boolean>>(new Map());

  readonly anyDirty = computed(() => this.dirtyDrawers().size > 0);

  /** Whether all the unsaved changes are on their way in a running save. */
  readonly allSaving = computed(
    () => this.anyDirty() && [...this.dirtyDrawers().values()].every(Boolean),
  );

  setDirty(drawer: object, dirty: boolean, saving = false): void {
    this.dirtyDrawers.update((current) => {
      if (current.get(drawer) === (dirty ? saving : undefined)) return current;
      const next = new Map(current);
      if (dirty) {
        next.set(drawer, saving);
      } else {
        next.delete(drawer);
      }
      return next;
    });
  }

  remove(drawer: object): void {
    this.setDirty(drawer, false);
  }
}
