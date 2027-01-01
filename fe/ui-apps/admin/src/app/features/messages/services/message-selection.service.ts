import { computed, Injectable, signal } from '@angular/core';

import type { Message } from '../models/message.model';
import type { SelectedMessageEntry } from '../models/selected-message.model';

@Injectable({ providedIn: 'root' })
export class MessageSelectionService {
  readonly #entries = signal<SelectedMessageEntry[]>([]);

  readonly selectedEntries = this.#entries.asReadonly();
  readonly selectedMessages = computed(() => this.#entries().map((e) => e.message));
  readonly selectedIds = computed(() => this.#entries().map((e) => e.id));
  readonly selectedCount = computed(() => this.#entries().length);
  readonly isEmpty = computed(() => this.#entries().length === 0);

  private readonly selectedIdSet = computed(() => new Set(this.#entries().map((e) => e.id)));

  isSelected(messageId: string): boolean {
    return this.selectedIdSet().has(messageId);
  }

  select(message: Message): void {
    if (this.isSelected(message.id)) {
      return;
    }
    this.#entries.update((entries) => [...entries, { id: message.id, message }]);
  }

  remove(messageId: string): void {
    this.#entries.update((entries) => entries.filter((e) => e.id !== messageId));
  }

  toggle(message: Message): void {
    if (this.isSelected(message.id)) {
      this.remove(message.id);
    } else {
      this.select(message);
    }
  }

  clear(): void {
    this.#entries.set([]);
  }

  selectLoaded(messages: readonly Message[]): void {
    const currentIds = this.selectedIdSet();
    const newEntries = messages
      .filter((m) => !currentIds.has(m.id))
      .map((m) => ({ id: m.id, message: m }));

    if (newEntries.length > 0) {
      this.#entries.update((entries) => [...entries, ...newEntries]);
    }
  }

  toggleAllLoaded(messages: readonly Message[]): void {
    if (this.#entries().length > 0) {
      this.clear();
    } else {
      this.selectLoaded(messages);
    }
  }

  refreshSnapshotsFromSearchResults(messages: readonly Message[]): void {
    if (messages.length === 0) {
      return;
    }
    const resultMap = new Map(messages.map((m) => [m.id, m]));
    if (!this.#entries().some((e) => resultMap.has(e.id))) {
      return;
    }
    this.#entries.update((entries) =>
      entries.map((entry) => {
        const updated = resultMap.get(entry.id);
        return updated ? { id: entry.id, message: updated } : entry;
      }),
    );
  }

  /**
   * Take over what a bulk status change gave the selected messages, or what a fresh read of them after a
   * refused one tells: the status, and with a publish
   * the ID, the number and the publish dates. `updated` is the backend's answer. Needed because
   * {@link refreshSnapshotsFromSearchResults} only touches entries still present in the active search
   * results: a message whose new status drops it out of the current filter would otherwise keep its
   * old status and ID here. The rest of the snapshot stays, its texts among it, since the answer
   * holds the message in every language where the list holds one.
   */
  applyStatusUpdates(updated: readonly Message[]): void {
    if (updated.length === 0) {
      return;
    }
    const updatedById = new Map(updated.map((message) => [message.id, message]));
    this.#entries.update((entries) =>
      entries.map((entry) => {
        const answer = updatedById.get(entry.id);
        if (!answer) {
          return entry;
        }
        return { id: entry.id, message: withStatusOf(entry.message, answer) };
      }),
    );
  }
}

/** `message` with the status, the ID, the number and the dates of `answer`, and the rest as it was. */
export function withStatusOf(message: Message, answer: Message): Message {
  // Set one by one, so that what the answer leaves out is cleared here as well.
  const { status, shortId, number, publishDateFrom, publishDateTo, updated } = answer;
  return { ...message, status, shortId, number, publishDateFrom, publishDateTo, updated };
}
