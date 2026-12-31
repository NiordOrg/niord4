import { DestroyRef, inject, Injectable, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { defer, filter, finalize, map, merge, type Observable, of, Subject, take } from 'rxjs';

/** The kinds of entry whose own save is waited for before the entry is opened again. */
export type SavedEntryKind =
  | 'area'
  | 'category'
  | 'chart'
  | 'contact'
  | 'publicationCategory'
  | 'source'
  | 'user';

type EntryId = number | string;

/**
 * Knows which entry has a save running. An editor can be closed while its save runs; opened again
 * before the answer, the entry would show the values from before the save, and saving those would
 * undo it. So the editor tracks its save here, and a page waits for the answer before it opens the
 * entry. Of the root, since the page can be left and visited anew while the save runs.
 */
@Injectable({ providedIn: 'root' })
export class RunningSavesService {
  /** How many saves of an entry run; an entry without one is not in it. */
  private readonly running = signal<ReadonlyMap<string, number>>(new Map());
  private readonly answered = new Subject<void>();

  /** `save`, known as running from its subscription to its answer. An entry being added has no id. */
  track<T>(kind: SavedEntryKind, id: EntryId | undefined, save: Observable<T>): Observable<T> {
    if (id === undefined || id === '') return save;
    const key = keyOf(kind, id);
    return defer(() => {
      this.count(key, 1);
      return save.pipe(
        finalize(() => {
          this.count(key, -1);
          this.answered.next();
        }),
      );
    });
  }

  /** Whether a save of the entry runs; a signal read. */
  isRunning(kind: SavedEntryKind, id: EntryId | undefined): boolean {
    return id !== undefined && this.running().has(keyOf(kind, id));
  }

  /** Emits once, when no save of the entry runs: at once, or when the running one is answered. */
  whenAnswered(kind: SavedEntryKind, id: EntryId): Observable<void> {
    return this.whenGone(keyOf(kind, id));
  }

  /**
   * Calls `reread` when a save of the kind that an earlier visit to the page left running is
   * answered: the page read its list while it ran, and nobody else tells the page. Called from the
   * constructor of the page.
   */
  rereadAfterEarlierSaves(kind: SavedEntryKind, reread: () => void): void {
    const keys = [...this.running().keys()].filter((key) => key.startsWith(keyOf(kind, '')));
    merge(...keys.map((key) => this.whenGone(key)))
      .pipe(takeUntilDestroyed(inject(DestroyRef)))
      .subscribe(reread);
  }

  private whenGone(key: string): Observable<void> {
    return defer(() =>
      this.running().has(key)
        ? this.answered.pipe(
            filter(() => !this.running().has(key)),
            take(1),
            map(() => undefined),
          )
        : of(undefined),
    );
  }

  private count(key: string, change: 1 | -1): void {
    this.running.update((current) => {
      const next = new Map(current);
      const count = (next.get(key) ?? 0) + change;
      if (count > 0) next.set(key, count);
      else next.delete(key);
      return next;
    });
  }
}

function keyOf(kind: SavedEntryKind, id: EntryId): string {
  return `${kind}:${id}`;
}
