import {
  afterNextRender,
  Component,
  computed,
  effect,
  inject,
  input,
  model,
  output,
  signal,
} from '@angular/core';
import { FormValueControl } from '@angular/forms/signals';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';
import { Observable, tap } from 'rxjs';

import { Icon } from '../../../../shared/icons/icon';
import { Autocomplete } from '../../../../shared/forms/autocomplete/autocomplete';
import { AutocompleteSearchField } from '../../../../shared/forms/autocomplete-search-field';
import {
  findWholeId,
  KNOWN_MATCH_TYPES,
  MATCH_TYPE_LABEL_KEYS,
  MessageIdMatchType,
  MessageIdSearchResult,
  TypedMessageId,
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
  /** What the box shows for the value it was given, when that is not the value itself. */
  readonly valueLabel = input<string>();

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

  /**
   * The text in the box that is no value (yet), with what its look-up told; null when there is none. Bound
   * both ways, so that whoever keeps the value can keep the text: a field that is given one shows it
   * again, and looks it up again unless it is known that no message has the ID.
   */
  readonly typedId = model<TypedMessageId | null>(null);

  /** The typed text that led to the value: the box keeps it until it is left. */
  private readonly taken = signal<{ text: string; value: string } | null>(null);
  /** The typed text the last search was sent for. */
  private asked: string | null = null;
  private readonly left = signal(false);

  /** The box's text: what was typed, until the value is another than the one it led to. */
  protected readonly boxText = computed(() => {
    const value = this.value();
    if (value === null) {
      return this.typedId()?.text ?? '';
    }
    const taken = this.taken();
    return taken?.value === value ? taken.text : this.valueLabel() || value;
  });

  /** The text in the box that is no value (yet); empty when there is none. */
  private readonly unresolvedText = computed(() =>
    this.allowTypedId() && this.value() === null ? this.boxText().trim() : '',
  );

  /** Whether the typed text may still turn out to be an id: its search waits or runs. */
  private readonly lookingUp = computed(() => !!this.unresolvedText() && !this.typedId()?.answer);

  /** Why the text left in the box is no value: no message has that id, or the search failed. */
  protected readonly noteKey = computed(() => {
    if (!this.left() || !this.unresolvedText() || this.lookingUp()) {
      return null;
    }
    return this.typedId()?.answer === 'failed'
      ? 'common.fetchError'
      : 'editor.field.references.unknownId';
  });

  constructor() {
    super();
    // A programmatic clear (form/URL write of null) drops the status chip's colour.
    effect(() => {
      if (this.value() === null) {
        this.selectedStatus.set(null);
      }
    });
    // A text kept from before was left in its box then.
    afterNextRender(() => {
      const text = this.unresolvedText();
      if (!text) {
        return;
      }
      this.left.set(true);
      if (this.typedId()?.answer !== 'unknown') {
        this.typedId.set({ text });
        this.searchNow(text);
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
        tap({
          next: (results) => {
            this.takeWholeId(results);
            this.answered(query, 'unknown');
          },
          error: () => this.answered(query, 'failed'),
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
    this.asked = null;
    this.fetchError.set(false);
    const text = query.trim();
    // A text too short to be searched for is no ID.
    this.typedId.set(
      query ? { text: query, answer: this.shouldSearch(text) ? undefined : 'unknown' } : null,
    );
    if (this.value() !== null) {
      this.value.set(null);
      this.selectedStatus.set(null);
      this.selectedResultChange.emit(null);
    }
    // The answers for a part of the id usually hold the whole one already: no need to wait then.
    this.takeWholeId(this.suggestions());
    this.onSearch(text);
  }

  /**
   * Primitive `(touched)`: leaving the box shows a taken id as the message spells it, and looks up at once
   * a text that still waits for the typing to stop.
   */
  protected onLeave(): void {
    this.left.set(true);
    if (this.value() !== null) {
      this.taken.set(null);
    } else if (this.lookingUp() && this.asked !== this.unresolvedText()) {
      this.searchNow(this.unresolvedText());
    }
    this.markTouched();
  }

  /** Primitive `(select)`: adopt the picked suggestion. */
  onPanelSelect(results: readonly MessageIdSearchResult[]): void {
    const result = results[0];
    if (result) this.onSelect(result);
  }

  onSelect(result: MessageIdSearchResult): void {
    this.forgetTyped();
    this.value.set(result.messageId);
    this.selectedStatus.set(this.toKnownStatus(result.status));
    this.touch.emit();
    this.selectedResultChange.emit(result);
  }

  onClear(): void {
    this.forgetTyped();
    this.value.set(null);
    this.selectedStatus.set(null);
    this.touch.emit();
    this.selectedResultChange.emit(null);
  }

  /** Makes the typed text the value when it is the whole id of one of the messages found. */
  private takeWholeId(results: readonly MessageIdSearchResult[]): void {
    const typed = this.typedId();
    if (!typed || this.value() !== null) return;
    const result = findWholeId(results, typed.text);
    if (!result) return;
    this.taken.set({ text: typed.text, value: result.messageId });
    this.typedId.set(null);
    this.value.set(result.messageId);
    this.selectedStatus.set(this.toKnownStatus(result.status));
    this.selectedResultChange.emit(result);
  }

  /** Notes what the look-up told of the text, if that is still the one in the box and no value. */
  private answered(query: string, answer: 'unknown' | 'failed'): void {
    const typed = this.typedId();
    if (typed && this.unresolvedText() === query) {
      this.typedId.set({ text: typed.text, answer });
    }
  }

  private forgetTyped(): void {
    this.taken.set(null);
    this.typedId.set(null);
  }

  private toKnownStatus(raw: string | undefined): MessageStatus | null {
    return raw && KNOWN_MESSAGE_STATUSES.has(raw as MessageStatus) ? (raw as MessageStatus) : null;
  }
}
