import { Component, computed, effect, inject, input, model, output, signal } from '@angular/core';
import { FormValueControl } from '@angular/forms/signals';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { Observable, tap } from 'rxjs';

import { Icon } from '../../../../shared/icons/icon';
import { Autocomplete } from '../../../../shared/forms/autocomplete/autocomplete';
import { AutocompleteSearchField } from '../../../../shared/forms/autocomplete-search-field';
import {
  KNOWN_MATCH_TYPES,
  MATCH_TYPE_LABEL_KEYS,
  MessageIdMatchType,
  MessageIdSearchResult,
} from '../../models/message-id-search-result.model';
import { KNOWN_MESSAGE_STATUSES, MessageStatus } from '../../models/message.model';
import { MessagesApiService } from '../../services/api/messages-api.service';
import { messageStatusToStateClass } from '../../../../shared/pipes/status-class.pipe';

@Component({
  selector: 'app-message-id-field',
  templateUrl: './message-id-field.html',
  imports: [Autocomplete, Icon, TranslocoPipe],
})
export class MessageIdField
  extends AutocompleteSearchField<MessageIdSearchResult>
  implements FormValueControl<string | null>
{
  private readonly messagesApi = inject(MessagesApiService);
  private readonly transloco = inject(TranslocoService);

  // NB: not `minLength` — that name is a reserved Signal Forms constraint on FormValueControl.
  readonly minSearchLength = input(3);
  readonly includeDeleted = input(false);
  /**
   * Keeps the value in a text box instead of a chip, and takes a typed id, but only once it is the
   * whole id of a message: a part of one is no value, and the box says so when it is left.
   */
  readonly allowTypedId = input(false);
  readonly placeholder = input('');

  readonly selectedResultChange = output<MessageIdSearchResult | null>();

  /** The selected message id — two-way bound by `[formField]`/`[value]`. */
  readonly value = model<string | null>(null);
  // Status of the message the user selected. Drives the chip's color via
  // `.is-{status}` so the reference renders in the same hue as its status
  // badge elsewhere. Null when no message is selected, or when the value was
  // set programmatically (e.g. URL prefill) without status info — in that
  // case the chip falls back to the neutral surface tint defined on
  // `.status-chip`.
  readonly selectedStatus = signal<MessageStatus | null>(null);
  readonly statusStateClass = computed(() => messageStatusToStateClass(this.selectedStatus()));
  /** Whether the value is drawn as a chip instead of in the search box. */
  readonly showAsChip = computed(() => !!this.value() && !this.allowTypedId());

  /** What was typed last, and the value the field has for it: null while no message has that id. */
  private readonly typed = signal<{ text: string; value: string | null } | null>(null);
  /** The typed text the last answered search was for. */
  private readonly searched = signal<string | null>(null);
  /** The typed text the last search was sent for. */
  private asked: string | null = null;
  private readonly left = signal(false);

  /** The box's text: what was typed, until the value is another than the one it led to. */
  protected readonly boxText = computed(() => {
    const typed = this.typed();
    const value = this.value();
    return typed && typed.value === value ? typed.text : (value ?? '');
  });

  /** The text in the box that is no value (yet); empty when there is none. */
  readonly unresolvedText = computed(() =>
    this.allowTypedId() && this.value() === null ? this.boxText().trim() : '',
  );

  /**
   * Whether the typed text may still turn out to be an id: its search waits or runs. Until then it is no
   * value, so whoever stores the value waits.
   */
  readonly lookingUp = computed(() => {
    const text = this.unresolvedText();
    return this.shouldSearch(text) && this.searched() !== text && !this.fetchError();
  });

  /** The typed text whose look-up failed, so that it is not known whether it is an id; empty when none. */
  readonly failedText = computed(() => {
    const text = this.unresolvedText();
    return this.shouldSearch(text) && this.fetchError() ? text : '';
  });

  /** Why the text left in the box is no value: no message has that id, or the search failed. */
  protected readonly noteKey = computed(() => {
    if (!this.left() || !this.unresolvedText() || this.lookingUp()) {
      return null;
    }
    return this.fetchError() ? 'common.fetchError' : 'editor.field.references.unknownId';
  });

  constructor() {
    super();
    // A programmatic clear (form/URL write of null) drops the status chip's colour.
    effect(() => {
      if (this.value() === null) {
        this.selectedStatus.set(null);
      }
    });
  }

  /** Only search once the query reaches the minimum length. */
  protected override shouldSearch(query: string): boolean {
    return query.length >= this.minSearchLength();
  }

  protected searchApi(query: string): Observable<readonly MessageIdSearchResult[]> {
    this.asked = query;
    return this.messagesApi
      .searchMessageIds(query, {
        includeDeleted: this.includeDeleted(),
        includeText: !this.allowTypedId(),
      })
      .pipe(
        tap((results) => {
          this.searched.set(query);
          this.takeWholeId(results);
        }),
      );
  }

  matchTypeLabel(type: MessageIdMatchType | string | undefined): string {
    if (!type) return '';
    if (KNOWN_MATCH_TYPES.has(type as MessageIdMatchType)) {
      return this.transloco.translate(MATCH_TYPE_LABEL_KEYS[type as MessageIdMatchType]);
    }
    return type;
  }

  statusLabel(status: MessageStatus | string | undefined): string {
    if (!status) return '';
    if (KNOWN_MESSAGE_STATUSES.has(status as MessageStatus)) {
      return this.transloco.translate(`msg.status.${status}`);
    }
    return status;
  }

  /** Chip label accessor for `<app-autocomplete>` rows. */
  readonly messageIdLabel = (result: MessageIdSearchResult): string => result.messageId;

  /** Primitive `(query)`: feed the debounced search and, where an id may be typed, take a whole one. */
  onType(query: string): void {
    if (!this.allowTypedId()) {
      this.onSearch(query);
      return;
    }
    this.left.set(false);
    this.searched.set(null);
    this.asked = null;
    this.fetchError.set(false);
    this.typed.set({ text: query, value: null });
    if (this.value() !== null) {
      this.value.set(null);
      this.selectedStatus.set(null);
      this.selectedResultChange.emit(null);
    }
    // The answers for a part of the id usually hold the whole one already: no need to wait then.
    this.takeWholeId(this.suggestions());
    this.onSearch(query.trim());
  }

  /**
   * Primitive `(touched)`: leaving the box shows a taken id as the message spells it, and looks up at once
   * a text that still waits for the typing to stop.
   */
  protected onLeave(): void {
    this.left.set(true);
    if (this.value() !== null) {
      this.typed.set(null);
    } else if (this.lookingUp() && this.asked !== this.unresolvedText()) {
      this.searchNow(this.unresolvedText());
    }
    this.markTouched();
  }

  /** Asks once more for the text whose look-up failed. */
  lookUpAgain(): void {
    const text = this.failedText();
    if (text) {
      this.fetchError.set(false);
      this.searchNow(text);
    }
  }

  /** Primitive `(select)`: adopt the picked suggestion. */
  onPanelSelect(results: readonly MessageIdSearchResult[]): void {
    const result = results[0];
    if (result) this.onSelect(result);
  }

  onSelect(result: MessageIdSearchResult): void {
    this.typed.set(null);
    this.value.set(result.messageId);
    this.selectedStatus.set(this.toKnownStatus(result.status));
    this.touch.emit();
    this.selectedResultChange.emit(result);
  }

  onClear(): void {
    this.typed.set(null);
    this.value.set(null);
    this.selectedStatus.set(null);
    this.touch.emit();
    this.selectedResultChange.emit(null);
  }

  /** Makes the typed text the value when it is the whole id of one of the messages found. */
  private takeWholeId(results: readonly MessageIdSearchResult[]): void {
    const typed = this.typed();
    if (!typed || this.value() !== null) return;
    const id = typed.text.trim().toLowerCase();
    const result = results.find((candidate) => candidate.messageId.toLowerCase() === id);
    if (!result) return;
    this.typed.set({ text: typed.text, value: result.messageId });
    this.value.set(result.messageId);
    this.selectedStatus.set(this.toKnownStatus(result.status));
    this.selectedResultChange.emit(result);
  }

  private toKnownStatus(raw: string | undefined): MessageStatus | null {
    return raw && KNOWN_MESSAGE_STATUSES.has(raw as MessageStatus) ? (raw as MessageStatus) : null;
  }
}
