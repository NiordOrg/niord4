import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { TranslocoService } from '@jsverse/transloco';
import { of } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { MessagesApiService } from '../../../../messages/services/api/messages-api.service';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import { TriggerTestDialog, type TriggerTestModel } from './trigger-test-dialog';
import type { MailingList } from './mailing-list.model';

@Component({
  imports: [TriggerTestDialog],
  template: `<app-trigger-test-dialog [model]="model()" (closed)="model.set(undefined)" />`,
})
class Host {
  readonly model = signal<TriggerTestModel | undefined>(undefined);
}

interface Internals {
  messageId: { set: (v: string | null) => void };
  canExecute: () => boolean;
  execute: () => void;
}

function setup() {
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      {
        provide: NotificationService,
        useValue: { success: () => undefined, error: () => undefined },
      },
      // MessageIdField (rendered for STATUS_CHANGE) injects the messages API — stub its typeahead.
      { provide: MessagesApiService, useValue: { searchMessageIds: () => of([]) } },
    ],
  });
  const fixture = TestBed.createComponent(Host);
  fixture.detectChanges();
  return {
    fixture,
    host: fixture.componentInstance,
    httpTesting: TestBed.inject(HttpTestingController),
  };
}

function dialogOf(fixture: ReturnType<typeof setup>['fixture']): Internals {
  return fixture.debugElement.children[0].componentInstance as unknown as Internals;
}

const statusList: MailingList = {
  mailingListId: 'nm',
  active: true,
  descs: [],
  triggers: [
    { type: 'STATUS_CHANGE', descs: [], scriptResourcePaths: [], statusChanges: ['PUBLISHED'] },
  ],
};
const scheduledList: MailingList = {
  mailingListId: 'nm',
  active: true,
  descs: [],
  triggers: [{ type: 'SCHEDULED', descs: [], scriptResourcePaths: [], scheduleType: 'DAILY' }],
};

describe('TriggerTestDialog', () => {
  beforeEach(() => localStorage.clear());
  afterEach(() => {
    TestBed.inject(HttpTestingController).verify();
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  it('a STATUS_CHANGE trigger cannot execute without a message; a SCHEDULED trigger always can', () => {
    const { fixture, host } = setup();
    host.model.set({ list: statusList, triggerIndex: 0 });
    fixture.detectChanges();
    expect(dialogOf(fixture).canExecute()).toBe(false);

    host.model.set({ list: scheduledList, triggerIndex: 0 });
    fixture.detectChanges();
    expect(dialogOf(fixture).canExecute()).toBe(true);
  });

  it('execute POSTs the whole list + positional index + messageId, and persists the message', () => {
    const setItem = vi.spyOn(Storage.prototype, 'setItem');
    const { fixture, host, httpTesting } = setup();
    host.model.set({ list: statusList, triggerIndex: 0 });
    fixture.detectChanges();

    const internals = dialogOf(fixture);
    internals.messageId.set('NM-042');
    internals.execute();

    const req = httpTesting.expectOne(
      '/rest/mailing-lists/test-execute-trigger?triggerIndex=0&messageId=NM-042',
    );
    expect(req.request.method).toBe('POST');
    expect((req.request.body as MailingList).mailingListId).toBe('nm');
    req.flush([{ recipients: [{ address: 'a@b.dk' }], subject: 'S', contents: '<p>x</p>' }]);
    expect(setItem).toHaveBeenCalledWith('niord.mailingList.testMessage', 'NM-042');
  });

  it('seeds the message from localStorage for a STATUS_CHANGE trigger on open', () => {
    localStorage.setItem('niord.mailingList.testMessage', 'NM-seed');
    const { fixture, host, httpTesting } = setup();
    host.model.set({ list: statusList, triggerIndex: 0 });
    fixture.detectChanges();

    dialogOf(fixture).execute();
    httpTesting
      .expectOne('/rest/mailing-lists/test-execute-trigger?triggerIndex=0&messageId=NM-seed')
      .flush([]);
  });

  it.each([
    {
      name: 'a refused test shows the reason of the server',
      status: 400,
      detail: 'Invalid message filter: there is no field findesikke',
      key: 'admin.mailingLists.test.refused',
    },
    {
      name: 'a server fault shows the plain text',
      status: 500,
      detail: 'raw text',
      key: 'admin.mailingLists.test.error',
    },
  ])('$name in the dialog, in place of the mails of the test before', ({ status, detail, key }) => {
    const { fixture, host, httpTesting } = setup();
    const translate = vi.spyOn(TestBed.inject(TranslocoService), 'translate');
    host.model.set({ list: scheduledList, triggerIndex: 0 });
    fixture.detectChanges();
    const dialog = dialogOf(fixture);
    const url = '/rest/mailing-lists/test-execute-trigger?triggerIndex=0';

    dialog.execute();
    httpTesting.expectOne(url).flush([{ recipients: [{ address: 'a@b.dk' }], subject: 'S' }]);
    fixture.detectChanges();
    expect(document.body.textContent).toContain('a@b.dk');

    dialog.execute();
    httpTesting.expectOne(url).flush({ status, detail }, { status, statusText: 'x' });
    fixture.detectChanges();

    const alert = document.querySelector('.cdk-overlay-container [role="alert"]');
    expect(alert?.textContent).toContain(key);
    if (status === 400) {
      expect(translate.mock.calls.some(([k, p]) => k === key && p?.['detail'] === detail)).toBe(
        true,
      );
    }
    expect(document.body.textContent).not.toContain('a@b.dk');

    // The next test that goes through takes the refusal away.
    dialog.execute();
    httpTesting.expectOne(url).flush([]);
    fixture.detectChanges();
    expect(document.querySelector('.cdk-overlay-container [role="alert"]')).toBeNull();
  });

  it.each(['answer', 'failure'] as const)(
    'a late %s to the test of the trigger before is not shown for the open one',
    (kind) => {
      const { fixture, host, httpTesting } = setup();
      const url = '/rest/mailing-lists/test-execute-trigger?triggerIndex=0';
      host.model.set({ list: scheduledList, triggerIndex: 0 });
      fixture.detectChanges();
      const internals = dialogOf(fixture) as Internals & {
        mails: () => unknown[] | undefined;
        failure: () => unknown;
        executing: () => boolean;
      };
      internals.execute();
      const late = httpTesting.expectOne(url);
      host.model.set(undefined);
      fixture.detectChanges();
      host.model.set({ list: { ...scheduledList, mailingListId: 'nw' }, triggerIndex: 0 });
      fixture.detectChanges();
      internals.execute();
      const open = httpTesting.expectOne(
        (req) => req.urlWithParams === url && (req.body as MailingList).mailingListId === 'nw',
      );

      // An ended test is cancelled; one that is still listened to gives its late answer.
      if (!late.cancelled) {
        if (kind === 'answer') {
          late.flush([{ recipients: [], subject: 'Of the trigger before', contents: '' }]);
        } else {
          late.flush('down', { status: 502, statusText: 'Bad Gateway' });
        }
      }
      expect(internals.mails()).toBeUndefined();
      expect(internals.failure()).toBeUndefined();
      expect(internals.executing()).toBe(true);

      open.flush([{ recipients: [], subject: 'Of the open one', contents: '' }]);
      expect(internals.mails()).toHaveLength(1);
      expect(internals.executing()).toBe(false);
    },
  );
});
