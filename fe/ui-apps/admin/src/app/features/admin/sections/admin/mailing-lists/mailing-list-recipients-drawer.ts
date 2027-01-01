import {
  Component,
  computed,
  effect,
  inject,
  input,
  output,
  signal,
  untracked,
} from '@angular/core';
import { TranslocoPipe } from '@jsverse/transloco';
import { Subscription } from 'rxjs';

import { NotificationService } from '../../../../../core/notifications/notification.service';
import { Drawer } from '../../../../../shared/components/drawer/drawer';
import {
  AppTab,
  AppTabList,
  AppTabPanel,
  AppTabPanels,
  AppTabs,
} from '../../../../../shared/components/tabs/tabs';
import type { Contact } from '../../../services/api/contacts-api.service';
import type { User } from '../../../services/api/users-api.service';
import {
  MailingListsApiService,
  type RecipientPartition,
} from '../../../services/api/mailing-lists-api.service';
import {
  RecipientTransfer,
  type RecipientSelection,
  type TransferItem,
} from '../../../components/recipient-transfer/recipient-transfer';
import type { MailingList } from './mailing-list.model';

const userName = (user: User): string => [user.firstName, user.lastName].filter(Boolean).join(' ');
/** The server leaves a missing address out, as for the kept record of a deleted user: read as empty. */
const emailOf = (recipient: { readonly email?: string }): string => recipient.email ?? '';
const userItem = (user: User): TransferItem => ({
  key: user.username,
  email: emailOf(user),
  // Without an address and a name, the user name tells who it is.
  name: userName(user) || (emailOf(user) ? '' : user.username),
});
const contactItem = (contact: Contact): TransferItem => ({
  key: emailOf(contact),
  email: emailOf(contact),
  name: contact.name ?? '',
});

const selectionKeyJson = (selection: RecipientSelection): string =>
  JSON.stringify([...selection.selected.map((item) => item.key)].sort());

const NO_RECIPIENTS: RecipientSelection = { selected: [], available: [] };
const NO_RECIPIENTS_KEY = selectionKeyJson(NO_RECIPIENTS);

/** `stored`, with each recipient moved in the drawer (from `sent` to `shown`) where it was moved to. */
function withLaterMoves(
  stored: RecipientSelection,
  sent: RecipientSelection,
  shown: RecipientSelection,
): RecipientSelection {
  const sentKeys = new Set(sent.selected.map((item) => item.key));
  const shownKeys = new Set(shown.selected.map((item) => item.key));
  const storedKeys = new Set(stored.selected.map((item) => item.key));
  const isSelected = ({ key }: TransferItem): boolean =>
    sentKeys.has(key) === shownKeys.has(key) ? storedKeys.has(key) : shownKeys.has(key);
  const all = [...stored.selected, ...stored.available];
  return {
    selected: all.filter(isSelected),
    available: all.filter((item) => !isSelected(item)),
  };
}

/**
 * Manage-recipients drawer: Users and Contacts tabs, each a dual-list transfer with its OWN Save
 * (bulk PUT of the selected array). Saving toasts and KEEPS THE DRAWER OPEN so the user can work
 * both tabs in one visit; the drawer close is dirty-guarded across both tabs. Available to plain
 * admins (not sysadmin-gated). Partitions are (re)fetched when the drawer opens, and the drawer shows
 * nobody until they have come. Closing it, or opening another list, ends the reads still in flight:
 * a late answer would put one list's recipients on screen, and with Save into the other list.
 */
@Component({
  selector: 'app-mailing-list-recipients-drawer',
  imports: [
    Drawer,
    TranslocoPipe,
    RecipientTransfer,
    AppTabs,
    AppTabList,
    AppTab,
    AppTabPanels,
    AppTabPanel,
  ],
  templateUrl: './mailing-list-recipients-drawer.html',
  host: { class: 'contents' },
})
export class MailingListRecipientsDrawer {
  private readonly api = inject(MailingListsApiService);
  private readonly notifications = inject(NotificationService);

  /** `undefined` = closed; the page owns visibility. */
  readonly mailingList = input.required<MailingList | undefined>();
  /** A per-tab save landed — the page refreshes the list so the recipient count updates. */
  readonly saved = output<void>();
  readonly closed = output<void>();

  protected readonly activeTab = signal<'users' | 'contacts'>('users');

  protected readonly usersSelection = signal<RecipientSelection>(NO_RECIPIENTS);
  protected readonly contactsSelection = signal<RecipientSelection>(NO_RECIPIENTS);
  private usersBaseline = signal(NO_RECIPIENTS_KEY);
  private contactsBaseline = signal(NO_RECIPIENTS_KEY);
  private usersByKey = new Map<string, User>();
  private contactsByKey = new Map<string, Contact>();
  /** Counts the times a list was opened, so the answer to a save knows if its list is still shown. */
  private opening = 0;

  protected readonly savingUsers = signal(false);
  protected readonly savingContacts = signal(false);

  protected readonly usersDirty = computed(
    () => selectionKeyJson(this.usersSelection()) !== this.usersBaseline(),
  );
  protected readonly contactsDirty = computed(
    () => selectionKeyJson(this.contactsSelection()) !== this.contactsBaseline(),
  );
  /** Either tab's unsaved selection guards the drawer close. */
  protected readonly dirty = computed(() => this.usersDirty() || this.contactsDirty());

  constructor() {
    effect((onCleanup) => {
      const list = this.mailingList();
      if (list) {
        const reads = untracked(() => this.loadPartitions(list.mailingListId));
        onCleanup(() => reads.unsubscribe());
      }
    });
  }

  private loadPartitions(mailingListId: string): Subscription {
    this.reset();
    const users = this.api.getRecipientUsers(mailingListId).subscribe({
      next: (partition) => {
        const selection = this.takeUsers(partition);
        this.usersSelection.set(selection);
        this.usersBaseline.set(selectionKeyJson(selection));
      },
      error: () => this.notifications.error('admin.mailingLists.recipients.loadError'),
    });
    const contacts = this.api.getRecipientContacts(mailingListId).subscribe({
      next: (partition) => {
        const selection = this.takeContacts(partition);
        this.contactsSelection.set(selection);
        this.contactsBaseline.set(selectionKeyJson(selection));
      },
      error: () => this.notifications.error('admin.mailingLists.recipients.loadError'),
    });
    const reads = new Subscription();
    reads.add(users);
    reads.add(contacts);
    return reads;
  }

  private takeUsers(partition: RecipientPartition<User>): RecipientSelection {
    const { selectedRecipients, availableRecipients } = partition;
    this.usersByKey = new Map(
      [...selectedRecipients, ...availableRecipients].map((user) => [user.username, user]),
    );
    return {
      selected: selectedRecipients.map(userItem),
      available: availableRecipients.map(userItem),
    };
  }

  private takeContacts(partition: RecipientPartition<Contact>): RecipientSelection {
    const { selectedRecipients, availableRecipients } = partition;
    this.contactsByKey = new Map(
      [...selectedRecipients, ...availableRecipients].map((contact) => [contact.email, contact]),
    );
    return {
      selected: selectedRecipients.map(contactItem),
      available: availableRecipients.map(contactItem),
    };
  }

  /** A recipient deleted since the drawer was opened, or without an address, is not stored, and is named. */
  private tellSaved(savedKey: string, missing: readonly TransferItem[]): void {
    if (missing.length === 0) {
      this.notifications.success(savedKey);
    } else {
      this.notifications.warn('admin.mailingLists.recipients.savedWithout', {
        recipients: missing.map((recipient) => recipient.email || recipient.name).join(', '),
      });
    }
  }

  /** Nothing of the list shown before stays: no recipients, no baseline and no save in flight. */
  private reset(): void {
    this.opening++;
    this.activeTab.set('users');
    this.usersSelection.set(NO_RECIPIENTS);
    this.contactsSelection.set(NO_RECIPIENTS);
    this.usersBaseline.set(NO_RECIPIENTS_KEY);
    this.contactsBaseline.set(NO_RECIPIENTS_KEY);
    this.usersByKey = new Map();
    this.contactsByKey = new Map();
    this.savingUsers.set(false);
    this.savingContacts.set(false);
  }

  protected saveUsers(): void {
    const list = this.mailingList();
    if (!list || this.savingUsers()) return;
    const selection = this.usersSelection();
    const users = selection.selected
      .map((item) => this.usersByKey.get(item.key))
      .filter((user): user is User => user !== undefined);
    const opening = this.opening;
    this.savingUsers.set(true);
    this.api.updateRecipientUsers(list.mailingListId, users).subscribe({
      next: (partition) => {
        if (opening === this.opening) {
          this.savingUsers.set(false);
          // What was stored, with what was moved since the save was sent: that is still unsaved.
          const stored = this.takeUsers(partition);
          this.usersSelection.update((shown) => withLaterMoves(stored, selection, shown));
          this.usersBaseline.set(selectionKeyJson(stored));
        }
        const kept = new Set(partition.selectedRecipients.map((user) => user.username));
        this.tellSaved(
          'admin.mailingLists.recipients.savedUsers',
          users.filter((user) => !kept.has(user.username)).map(userItem),
        );
        this.saved.emit();
      },
      error: () => {
        if (opening === this.opening) this.savingUsers.set(false);
        this.notifications.error('admin.mailingLists.recipients.saveError');
      },
    });
  }

  protected saveContacts(): void {
    const list = this.mailingList();
    if (!list || this.savingContacts()) return;
    const selection = this.contactsSelection();
    const contacts = selection.selected
      .map((item) => this.contactsByKey.get(item.key))
      .filter((contact): contact is Contact => contact !== undefined);
    const opening = this.opening;
    this.savingContacts.set(true);
    this.api.updateRecipientContacts(list.mailingListId, contacts).subscribe({
      next: (partition) => {
        if (opening === this.opening) {
          this.savingContacts.set(false);
          // What was stored, with what was moved since the save was sent: that is still unsaved.
          const stored = this.takeContacts(partition);
          this.contactsSelection.update((shown) => withLaterMoves(stored, selection, shown));
          this.contactsBaseline.set(selectionKeyJson(stored));
        }
        const kept = new Set(
          partition.selectedRecipients.map((contact) => contact.id ?? contact.email),
        );
        this.tellSaved(
          'admin.mailingLists.recipients.savedContacts',
          contacts.filter((contact) => !kept.has(contact.id ?? contact.email)).map(contactItem),
        );
        this.saved.emit();
      },
      error: () => {
        if (opening === this.opening) this.savingContacts.set(false);
        this.notifications.error('admin.mailingLists.recipients.saveError');
      },
    });
  }
}
