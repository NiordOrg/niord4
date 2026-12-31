import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import type { RecipientSelection } from '../../../components/recipient-transfer/recipient-transfer';
import { MailingListRecipientsDrawer } from './mailing-list-recipients-drawer';
import type { MailingList } from './mailing-list.model';

@Component({
  imports: [MailingListRecipientsDrawer],
  template: `
    <app-mailing-list-recipients-drawer
      [mailingList]="model()"
      (saved)="savedCount = savedCount + 1"
      (closed)="model.set(undefined)"
    />
  `,
})
class Host {
  readonly model = signal<MailingList | undefined>(undefined);
  savedCount = 0;
}

interface Internals {
  usersSelection: { (): RecipientSelection; set: (v: RecipientSelection) => void };
  contactsSelection: { (): RecipientSelection; set: (v: RecipientSelection) => void };
  usersDirty: () => boolean;
  contactsDirty: () => boolean;
  dirty: () => boolean;
  savingUsers: () => boolean;
  savingContacts: () => boolean;
  saveUsers: () => void;
  saveContacts: () => void;
}

function setup() {
  const notifications = { success: vi.fn(), warn: vi.fn(), error: vi.fn() };
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      {
        provide: NotificationService,
        useValue: notifications,
      },
    ],
  });
  const fixture = TestBed.createComponent(Host);
  fixture.detectChanges();
  return {
    fixture,
    host: fixture.componentInstance,
    httpTesting: TestBed.inject(HttpTestingController),
    notifications,
  };
}

function drawerOf(fixture: ReturnType<typeof setup>['fixture']): Internals {
  return fixture.debugElement.children[0].componentInstance as unknown as Internals;
}

const list: MailingList = { mailingListId: 'nm', active: true, descs: [] };

describe('MailingListRecipientsDrawer', () => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  it('loads both partitions on open and maps names per shape (user first+last, contact name)', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set(list);
    fixture.detectChanges();

    httpTesting.expectOne('/rest/mailing-lists/mailing-list/nm/users').flush({
      selectedRecipients: [{ username: 'u1', email: 'u1@x.dk', firstName: 'Ann', lastName: 'Ng' }],
      availableRecipients: [],
    });
    httpTesting.expectOne('/rest/mailing-lists/mailing-list/nm/contacts').flush({
      selectedRecipients: [],
      availableRecipients: [{ email: 'c1@x.dk', name: 'Contact One' }],
    });

    const internals = drawerOf(fixture);
    expect(internals.usersSelection().selected[0]).toMatchObject({
      email: 'u1@x.dk',
      name: 'Ann Ng',
    });
  });

  it('per-tab save PUTs the selected raw array, stays open, keeps the OTHER tab; emits saved', () => {
    const { fixture, host, httpTesting } = setup();
    host.model.set(list);
    fixture.detectChanges();

    httpTesting.expectOne('/rest/mailing-lists/mailing-list/nm/users').flush({
      selectedRecipients: [],
      availableRecipients: [{ username: 'u1', email: 'u1@x.dk', firstName: 'Ann' }],
    });
    httpTesting.expectOne('/rest/mailing-lists/mailing-list/nm/contacts').flush({
      selectedRecipients: [],
      availableRecipients: [],
    });

    const internals = drawerOf(fixture);
    // Move the available user into the selected pane, then save the Users tab.
    internals.usersSelection.set({
      selected: [{ key: 'u1', email: 'u1@x.dk', name: 'Ann' }],
      available: [],
    });
    expect(internals.usersDirty()).toBe(true);
    internals.saveUsers();

    const req = httpTesting.expectOne('/rest/mailing-lists/mailing-list/nm/users');
    expect(req.request.method).toBe('PUT');
    expect((req.request.body as { username: string }[]).map((u) => u.username)).toEqual(['u1']);
    req.flush({
      selectedRecipients: [{ username: 'u1', email: 'u1@x.dk', firstName: 'Ann' }],
      availableRecipients: [],
    });

    // Save cleared the dirty flag but the drawer is still open (model still set) — D2.
    expect(internals.usersDirty()).toBe(false);
    expect(host.model()).toBeDefined();
    expect(host.savedCount).toBe(1);
  });

  it.each([
    ['users', 'usersSelection', 'usersDirty', 'saveUsers'],
    ['contacts', 'contactsSelection', 'contactsDirty', 'saveContacts'],
  ] as const)(
    'a change to the %s made while their save runs is still unsaved when the save answers',
    (side, selection, dirty, save) => {
      const { fixture, host, httpTesting } = setup();
      host.model.set(list);
      fixture.detectChanges();
      const url = (s: string) => `/rest/mailing-lists/mailing-list/nm/${s}`;
      const person = (id: string) => ({ username: id, email: id });
      httpTesting.expectOne(url('users')).flush({
        selectedRecipients: [],
        availableRecipients: ['ann', 'bo'].map(person),
      });
      httpTesting.expectOne(url('contacts')).flush({
        selectedRecipients: [],
        availableRecipients: ['ann', 'bo'].map(person),
      });
      const internals = drawerOf(fixture);
      const item = (key: string) => ({ key, email: key, name: '' });
      const stored = (chosen: string, ...others: string[]) => ({
        selectedRecipients: [person(chosen)],
        availableRecipients: others.map(person),
      });
      const sent = (body: unknown) => (body as { email: string }[]).map((one) => one.email);

      internals[selection].set({ selected: [item('ann')], available: [item('bo')] });
      internals[save]();
      const first = httpTesting.expectOne(url(side));
      expect(sent(first.request.body)).toEqual(['ann']);
      internals[selection].set({ selected: [item('ann'), item('bo')], available: [] });

      first.flush(stored('ann', 'bo'));
      expect(internals[dirty]()).toBe(true);

      internals[save]();
      const second = httpTesting.expectOne(url(side));
      expect(sent(second.request.body)).toEqual(['ann', 'bo']);
      second.flush({ selectedRecipients: ['ann', 'bo'].map(person), availableRecipients: [] });
      expect(internals[dirty]()).toBe(false);
    },
  );

  it.each([
    ['users', 'usersSelection', 'usersDirty', 'saveUsers', 'savedUsers'],
    ['contacts', 'contactsSelection', 'contactsDirty', 'saveContacts', 'savedContacts'],
  ] as const)(
    'one of the %s that is gone when the selection is saved is named, and the drawer shows what was stored',
    (side, selection, dirty, save, savedKey) => {
      const { fixture, host, httpTesting, notifications } = setup();
      host.model.set(list);
      fixture.detectChanges();
      const url = (s: string) => `/rest/mailing-lists/mailing-list/nm/${s}`;
      const person = (id: string) => ({ id: id.length, username: id, email: id });
      const partition = (selected: string[], available: string[]) => ({
        selectedRecipients: selected.map(person),
        availableRecipients: available.map(person),
      });
      for (const s of ['users', 'contacts']) {
        httpTesting.expectOne(url(s)).flush(partition([], ['ann', 'gone', 'later']));
      }
      const internals = drawerOf(fixture);
      const item = (key: string) => ({ key, email: key, name: '' });
      const keys = (items: readonly { key: string }[]) => items.map((one) => one.key);

      internals[selection].set({
        selected: [item('ann'), item('gone')],
        available: [item('later')],
      });
      internals[save]();
      // Chosen while the save runs: still to be saved.
      internals[selection].set({
        selected: [item('ann'), item('gone'), item('later')],
        available: [],
      });
      httpTesting.expectOne(url(side)).flush(partition(['ann'], ['later']));

      expect(notifications.warn).toHaveBeenCalledExactlyOnceWith(
        'admin.mailingLists.recipients.savedWithout',
        { recipients: 'gone' },
      );
      expect(notifications.success).not.toHaveBeenCalled();
      expect(keys(internals[selection]().selected)).toEqual(['ann', 'later']);
      expect(keys(internals[selection]().available)).toEqual([]);
      expect(internals[dirty]()).toBe(true);
      expect(host.savedCount).toBe(1);

      internals[save]();
      httpTesting.expectOne(url(side)).flush(partition(['ann', 'later'], []));
      expect(internals[dirty]()).toBe(false);
      expect(notifications.success).toHaveBeenCalledExactlyOnceWith(
        `admin.mailingLists.recipients.${savedKey}`,
      );
    },
  );

  describe('with another list opened after the first', () => {
    const other: MailingList = { mailingListId: 'nw', active: true, descs: [] };
    const usersUrl = (id: string) => `/rest/mailing-lists/mailing-list/${id}/users`;
    const contactsUrl = (id: string) => `/rest/mailing-lists/mailing-list/${id}/contacts`;
    const userPartition = (selected: string, available = `${selected}-spare`) => ({
      selectedRecipients: [{ username: selected, email: `${selected}@example.com` }],
      availableRecipients: [{ username: available, email: `${available}@example.com` }],
    });
    const contactPartition = (selected: string, available = `${selected}-spare`) => ({
      selectedRecipients: [{ email: `${selected}@example.com` }],
      availableRecipients: [{ email: `${available}@example.com` }],
    });
    const keys = (selection: RecipientSelection) => selection.selected.map((item) => item.key);
    const addAll = (selection: RecipientSelection): RecipientSelection => ({
      selected: [...selection.selected, ...selection.available],
      available: [],
    });

    function show(
      fixture: ReturnType<typeof setup>['fixture'],
      model: MailingList | undefined,
    ): void {
      fixture.componentInstance.model.set(model);
      fixture.detectChanges();
    }

    it('keeps and saves the recipients of the open list when the first answers late', () => {
      const { fixture, httpTesting } = setup();
      show(fixture, list);
      const lateUsers = httpTesting.expectOne(usersUrl('nm'));
      const lateContacts = httpTesting.expectOne(contactsUrl('nm'));
      show(fixture, undefined);
      show(fixture, other);
      httpTesting.expectOne(usersUrl('nw')).flush(userPartition('bo'));
      httpTesting.expectOne(contactsUrl('nw')).flush(contactPartition('port'));
      // An ended read is cancelled; one that is still listened to gives its late answer.
      if (!lateUsers.cancelled) lateUsers.flush(userPartition('ann'));
      if (!lateContacts.cancelled) lateContacts.flush(contactPartition('ship'));

      const internals = drawerOf(fixture);
      expect(keys(internals.usersSelection())).toEqual(['bo']);
      expect(keys(internals.contactsSelection())).toEqual(['port@example.com']);
      expect(internals.dirty()).toBe(false);

      internals.usersSelection.set(addAll(internals.usersSelection()));
      internals.saveUsers();
      const users = httpTesting.expectOne(usersUrl('nw'));
      expect((users.request.body as { username: string }[]).map((u) => u.username)).toEqual([
        'bo',
        'bo-spare',
      ]);
      users.flush({
        selectedRecipients: ['bo', 'bo-spare'].map((username) => ({ username, email: username })),
        availableRecipients: [],
      });

      internals.contactsSelection.set(addAll(internals.contactsSelection()));
      internals.saveContacts();
      const contacts = httpTesting.expectOne(contactsUrl('nw'));
      expect((contacts.request.body as { email: string }[]).map((c) => c.email)).toEqual([
        'port@example.com',
        'port-spare@example.com',
      ]);
      contacts.flush({
        selectedRecipients: ['port@example.com', 'port-spare@example.com'].map((email) => ({
          email,
        })),
        availableRecipients: [],
      });
    });

    it('shows nobody, with nothing to save, until the second list has answered', () => {
      const { fixture, httpTesting } = setup();
      show(fixture, list);
      httpTesting.expectOne(usersUrl('nm')).flush(userPartition('ann'));
      httpTesting.expectOne(contactsUrl('nm')).flush(contactPartition('ship'));
      show(fixture, undefined);
      show(fixture, other);

      const internals = drawerOf(fixture);
      expect(internals.usersSelection()).toEqual({ selected: [], available: [] });
      expect(internals.contactsSelection()).toEqual({ selected: [], available: [] });
      expect(internals.dirty()).toBe(false);

      httpTesting.expectOne(usersUrl('nw')).flush(userPartition('bo'));
      httpTesting.expectOne(contactsUrl('nw')).flush(contactPartition('port'));
    });

    it('ends the reads when the drawer closes', () => {
      const { fixture, httpTesting } = setup();
      show(fixture, list);
      const users = httpTesting.expectOne(usersUrl('nm'));
      const contacts = httpTesting.expectOne(contactsUrl('nm'));
      show(fixture, undefined);
      expect(users.cancelled).toBe(true);
      expect(contacts.cancelled).toBe(true);
    });

    it.each([
      ['users', usersUrl, 'usersSelection', 'usersDirty', 'saveUsers', 'savingUsers'],
      [
        'contacts',
        contactsUrl,
        'contactsSelection',
        'contactsDirty',
        'saveContacts',
        'savingContacts',
      ],
    ] as const)(
      'a late answer to a save of the first list leaves the %s changed in the second unsaved',
      (_side, url, selection, dirty, save, saving) => {
        const { fixture, host, httpTesting } = setup();
        show(fixture, list);
        httpTesting.expectOne(usersUrl('nm')).flush(userPartition('ann'));
        httpTesting.expectOne(contactsUrl('nm')).flush(contactPartition('ship'));
        const internals = drawerOf(fixture);
        internals[selection].set(addAll(internals[selection]()));
        internals[save]();
        const lateSave = httpTesting.expectOne(url('nm'));

        show(fixture, undefined);
        show(fixture, other);
        httpTesting.expectOne(usersUrl('nw')).flush(userPartition('bo'));
        httpTesting.expectOne(contactsUrl('nw')).flush(contactPartition('port'));
        expect(internals[saving]()).toBe(false);
        internals[selection].set(addAll(internals[selection]()));

        lateSave.flush({
          selectedRecipients: ['ann', 'ann-spare', 'ship', 'ship-spare'].map((username) => ({
            username,
            email: `${username}@example.com`,
          })),
          availableRecipients: [],
        });
        expect(internals[dirty]()).toBe(true);
        expect(host.savedCount).toBe(1);
      },
    );
  });
});
