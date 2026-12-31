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
import { email, form, FormField, required } from '@angular/forms/signals';
import { TranslocoPipe } from '@jsverse/transloco';
import type { Subscription } from 'rxjs';

import { LanguageService } from '../../../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { problemDetail } from '../../../../../shared/api/problem-detail';
import { Drawer } from '../../../../../shared/components/drawer/drawer';
import {
  AppTab,
  AppTabList,
  AppTabPanel,
  AppTabPanels,
  AppTabs,
} from '../../../../../shared/components/tabs/tabs';
import { Contact, ContactsApiService } from '../../../services/api/contacts-api.service';
import { MailingListsApiService } from '../../../services/api/mailing-lists-api.service';
import { RefusalNoticeService } from '../../../services/refusal-notice.service';
import { RunningSavesService } from '../../../services/running-saves.service';
import { MailingListMembershipPanel, MembershipToggle } from './mailing-list-membership-panel';
import { UsersFacade } from './users.facade';

export interface ContactEditorModel {
  readonly mode: 'add' | 'edit';
  readonly contact: Contact;
}

interface ContactFormModel {
  email: string;
  name: string;
  language: string;
}

/**
 * Create/edit form for a contact — its OWN drawer (never the user editor's),
 * with inner tabs (Contact details / Mailing lists; the membership tab exists
 * only in edit mode). The mailing-list membership is keyed by the contact's
 * EMAIL (never the numeric id).
 */
@Component({
  selector: 'app-contact-editor',
  imports: [
    Drawer,
    FormField,
    AppTabs,
    AppTabList,
    AppTab,
    AppTabPanels,
    AppTabPanel,
    MailingListMembershipPanel,
    TranslocoPipe,
  ],
  templateUrl: './contact-editor.html',
  host: { class: 'contents' },
})
export class ContactEditor {
  private readonly languageSettings = inject(LanguageService);
  private readonly api = inject(ContactsApiService);
  private readonly mailingListsApi = inject(MailingListsApiService);
  private readonly notifications = inject(NotificationService);
  private readonly runningSaves = inject(RunningSavesService);
  private readonly refusals = inject(RefusalNoticeService);
  protected readonly facade = inject(UsersFacade);

  /** `undefined` = closed; the tab owns visibility. */
  readonly model = input.required<ContactEditorModel | undefined>();
  /** The contact as it was opened: another one can be open when the save is answered. */
  readonly saved = output<ContactEditorModel>();
  readonly closed = output<void>();

  protected readonly languages = this.languageSettings.modelLanguages;

  protected readonly saving = signal(false);
  protected readonly activeTab = signal<'details' | 'lists'>('details');
  /** Mailing-list membership ids — `undefined` while the lookup is in flight. */
  protected readonly memberIds = signal<ReadonlySet<string> | undefined>(undefined);

  /** The lists a Join or Leave runs for; a second click would cross the first and be refused. */
  protected readonly busyLists = signal<ReadonlySet<string>>(new Set());

  /** The newest read of the open contact's mailing lists. */
  private membershipsRead?: Subscription;

  private readonly formModel = signal<ContactFormModel>({ email: '', name: '', language: '' });
  protected readonly form = form(this.formModel, (path) => {
    required(path.email);
    email(path.email);
  });

  /**
   * Net change against the opened values. Signal Forms' `dirty` tracks user
   * interaction and never clears on revert, so a serialized baseline comparison
   * gates Save instead.
   */
  private readonly baselineJson = signal('');
  protected readonly changed = computed(
    () => JSON.stringify(this.formModel()) !== this.baselineJson(),
  );

  protected readonly saveDisabled = computed(
    () => !this.changed() || this.form().invalid() || this.saving(),
  );

  protected readonly headerKey = computed(() =>
    this.model()?.mode === 'edit'
      ? 'admin.users.contacts.editor.editTitle'
      : 'admin.users.contacts.editor.addTitle',
  );

  protected readonly isEdit = computed(() => this.model()?.mode === 'edit');

  constructor() {
    effect((onCleanup) => {
      const model = this.model();
      if (model) {
        untracked(() => this.rebuild(model));
        // A late answer would show one contact's lists as those of the contact opened since.
        onCleanup(() => this.membershipsRead?.unsubscribe());
      }
    });
  }

  private rebuild(model: ContactEditorModel): void {
    const contact = model.contact;
    const next: ContactFormModel = {
      email: contact.email ?? '',
      name: contact.name ?? '',
      language: contact.language ?? '',
    };
    this.formModel.set(next);
    this.baselineJson.set(JSON.stringify(next));
    this.form().reset();
    this.activeTab.set('details');
    this.memberIds.set(undefined);
    this.busyLists.set(new Set());
    this.saving.set(false);
    if (model.mode === 'edit') {
      this.loadMemberships(contact.email);
    }
  }

  /** Whether the drawer shows `contact` now; a change is answered while any, or none, can be open. */
  private showsContact(contact: Contact): boolean {
    const open = this.model();
    return open?.mode === 'edit' && open.contact.id === contact.id;
  }

  private loadMemberships(email: string): void {
    this.membershipsRead?.unsubscribe();
    this.membershipsRead = this.mailingListsApi.getForContact(email).subscribe({
      next: (lists) => this.memberIds.set(new Set(lists.map((l) => l.mailingListId))),
      error: () => {
        this.memberIds.set(new Set());
        this.notifications.error('admin.users.toast.membershipError');
      },
    });
  }

  /** Membership toggle — toast-QUIET on success; the flags re-resolve. */
  protected onMembershipToggle(toggle: MembershipToggle): void {
    const model = this.model();
    const listId = toggle.list.mailingListId;
    if (!model || this.busyLists().has(listId)) return;
    this.busyLists.update((ids) => new Set(ids).add(listId));
    this.mailingListsApi.updateContactStatus(listId, model.contact, toggle.recipient).subscribe({
      next: () => {
        this.listAnswered(model, listId);
        if (this.showsContact(model.contact)) this.loadMemberships(model.contact.email);
      },
      error: (error: unknown) => {
        this.listAnswered(model, listId);
        this.refusals.tell(
          error,
          'admin.users.toast.membershipRefused',
          'admin.users.contacts.toast.saveError',
          this.showsContact(model.contact) ? undefined : model.contact.email,
        );
      },
    });
  }

  /** The change of `listId` made in the opening `model` was answered; another opening has its own. */
  private listAnswered(model: ContactEditorModel, listId: string): void {
    if (this.model() !== model) return;
    this.busyLists.update((ids) => new Set([...ids].filter((id) => id !== listId)));
  }

  protected save(): void {
    const model = this.model();
    if (!model || this.saveDisabled()) {
      return;
    }
    const value = this.formModel();
    const contact: Contact = {
      id: model.contact.id,
      email: value.email,
      name: value.name || undefined,
      // Blank language is OMITTED from the payload.
      language: value.language || undefined,
    };
    const request = model.mode === 'add' ? this.api.create(contact) : this.api.update(contact);
    this.saving.set(true);
    this.runningSaves.track('contact', model.contact.id, request).subscribe({
      next: () => {
        this.notifications.success(
          model.mode === 'add'
            ? 'admin.users.contacts.toast.added'
            : 'admin.users.contacts.toast.updated',
        );
        this.saved.emit(model);
      },
      error: (error: unknown) => {
        // Another contact opened since has a save of its own.
        const open = this.model() === model;
        if (open) this.saving.set(false);
        // Refused, for an address another contact has: the backend says so in a sentence.
        const detail = problemDetail(error);
        this.refusals.error(
          detail === undefined
            ? { key: 'admin.users.contacts.toast.saveError' }
            : { key: 'admin.users.contacts.toast.saveRefused', params: { detail } },
          open ? undefined : contact.email,
        );
      },
    });
  }
}
