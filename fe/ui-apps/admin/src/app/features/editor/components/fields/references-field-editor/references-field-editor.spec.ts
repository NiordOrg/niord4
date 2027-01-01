import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import { type Observable, of, Subject, throwError } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { AuthFacade } from '../../../../../core/auth/facades/auth.facade';
import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { DomainFacade } from '../../../../../core/domain/facades/domain.facade';
import { LanguageService } from '../../../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import type { Message } from '../../../../messages/models/message.model';
import { MessageDetailsDialogService } from '../../../../messages/services/message-details-dialog.service';
import { MessagesApiService } from '../../../../messages/services/api/messages-api.service';
import { LastMessagesViewService } from '../../../../messages/services/last-messages-view.service';
import { EditorFacade } from '../../../services/editor-facade';
import { EditorFieldsService } from '../../../services/editor-fields.service';
import { TemplateMessageStore } from '../../../services/template-message-store';
import { EditorViewHeader } from '../../editor-view-header/editor-view-header';
import { ReferencesFieldEditor } from './references-field-editor';

// Reaches the component's protected event handlers (the facade-delegation wiring under test).
interface RefsHandle {
  add(): void;
  remove(index: number): void;
  onDrop(event: { previousIndex: number; currentIndex: number }): void;
  onReferenceId(index: number, messageId: string | null): void;
  onReferenceType(index: number, type: unknown): void;
  onReferenceDesc(index: number, event: { lang: string; value: string }): void;
}

function setup() {
  const auth = {
    hasRole: (role: string) => signal(role === 'editor'),
    authFallback: signal(undefined),
  };
  const domain = {
    sessionDomain: signal({ domainId: 'd', messageSeries: [] }),
    supportsMainType: () => signal(true),
  };
  const api = {
    editableDetails: vi.fn((id: string) => of({ id, status: 'DRAFT' } as Message)),
    adjustEditableMessage: vi.fn((message: Message) => of(message)),
    searchMessageIds: vi.fn(() => of([])),
    saveMessage: vi.fn((message: Message) => of(message)),
  };
  const notify = { error: vi.fn(), success: vi.fn(), info: vi.fn(), warn: vi.fn() };
  const dialog = { open: vi.fn(), close: vi.fn() };
  const language = {
    modelLanguages: [
      { value: 'en', label: 'English', flagPath: 'assets/img/flags/en.png' },
      { value: 'da', label: 'Dansk', flagPath: 'assets/img/flags/da.png' },
    ],
    selectedLanguage: signal('en'),
  };

  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest' } },
      EditorFacade,
      EditorFieldsService,
      { provide: AuthFacade, useValue: auth },
      { provide: DomainFacade, useValue: domain },
      { provide: MessagesApiService, useValue: api },
      { provide: NotificationService, useValue: notify },
      {
        provide: TemplateMessageStore,
        useValue: { consume: vi.fn(), set: vi.fn(), clear: vi.fn() },
      },
      { provide: MessageDetailsDialogService, useValue: dialog },
      { provide: LanguageService, useValue: language },
      // For the editor's header, which the tests of a save from another tab open.
      { provide: LastMessagesViewService, useValue: { lastUrl: () => '/messages' } },
      {
        provide: Router,
        useValue: {
          url: '/editor/status/m',
          navigate: vi.fn(),
          currentNavigation: () => null,
          events: of(),
          routerState: { snapshot: { root: { data: {}, firstChild: null } } },
        },
      },
    ],
  });

  const facade = TestBed.inject(EditorFacade);
  const fields = TestBed.inject(EditorFieldsService);
  const fixture = TestBed.createComponent(ReferencesFieldEditor);
  const handle = fixture.componentInstance as unknown as RefsHandle;
  return { fixture, facade, fields, api, dialog, notify, handle };
}

const draft: Message = { id: 'm', status: 'DRAFT', mainType: 'NW' };

describe('ReferencesFieldEditor', () => {
  // As a copy of a cancellation warning has it: the UID of the cancelled message, and its short ID.
  it('shows the short ID of a reference that holds a UID, and opens the message by the UID', () => {
    const { fixture, facade, fields, dialog } = setup();
    const uid = 'b68a7546-740a-459a-a0bc-5970f5472fff';
    facade.applyLoaded({
      ...draft,
      references: [{ messageId: uid, shortId: 'NW-014-26', type: 'CANCELLATION' }],
    });
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    const link = el.querySelector<HTMLButtonElement>('.reference-link');
    expect(link?.textContent?.trim()).toBe('NW-014-26');
    link?.click();
    expect(dialog.open).toHaveBeenCalledWith(uid, [uid]);

    fields.expand('references');
    fixture.detectChanges();
    expect(el.querySelector<HTMLInputElement>('[data-ref-row] input')?.value).toBe('NW-014-26');
    expect(facade.message()?.references?.[0].messageId).toBe(uid);
  });

  it('renders per-reference viewer links; a click opens the details dialog', () => {
    const { fixture, facade, dialog } = setup();
    facade.applyLoaded({ ...draft, references: [{ messageId: 'NW-100', type: 'REFERENCE' }] });
    fixture.detectChanges();

    const link = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      '.reference-link',
    );
    expect(link?.textContent?.trim()).toBe('NW-100');
    link?.click();
    expect(dialog.open).toHaveBeenCalledWith('NW-100', ['NW-100']);
  });

  it('add seeds a reference (one desc per model language) through the facade', () => {
    const { facade, handle } = setup();
    facade.applyLoaded({ ...draft, references: [] });
    handle.add();
    const references = facade.message()?.references ?? [];
    expect(references.length).toBe(1);
    expect(references[0].type).toBe('REFERENCE');
    expect(references[0].descs?.map((d) => d.lang)).toEqual(['en', 'da']);
    expect(facade.userTouched()).toBe(true);
  });

  it('remove drops the reference row', () => {
    const { facade, handle } = setup();
    facade.applyLoaded({ ...draft, references: [{ messageId: 'NW-100', type: 'REFERENCE' }] });
    handle.remove(0);
    expect(facade.message()?.references ?? []).toEqual([]);
  });

  it('onDrop reorders the references via moveReference', () => {
    const { facade, handle } = setup();
    facade.applyLoaded({
      ...draft,
      references: [
        { messageId: 'A', type: 'REFERENCE' },
        { messageId: 'B', type: 'REFERENCE' },
      ],
    });
    handle.onDrop({ previousIndex: 0, currentIndex: 1 });
    expect(facade.message()?.references?.map((r) => r.messageId)).toEqual(['B', 'A']);
  });

  it('the autocomplete / type / description edits patch the reference', () => {
    const { facade, handle } = setup();
    facade.applyLoaded({ ...draft, references: [{ messageId: '', type: 'REFERENCE', descs: [] }] });

    handle.onReferenceId(0, 'NW-042');
    handle.onReferenceType(0, 'CANCELLATION');
    handle.onReferenceDesc(0, { lang: 'en', value: 'see also' });

    const reference = facade.message()?.references?.[0];
    expect(reference?.messageId).toBe('NW-042');
    expect(reference?.type).toBe('CANCELLATION');
    expect(reference?.descs?.find((d) => d.lang === 'en')?.description).toBe('see also');
  });

  it('expanding renders the editor row with the autocomplete and type select', () => {
    const { fixture, facade, fields } = setup();
    facade.applyLoaded({ ...draft, references: [{ messageId: 'NW-100', type: 'REFERENCE' }] });
    fields.expand('references');
    fixture.detectChanges();

    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('[data-ref-row]')).not.toBeNull();
    expect(host.querySelector('app-message-id-field')).not.toBeNull();
    expect(host.querySelector('app-select')).not.toBeNull();
  });

  describe('a typed message ID', () => {
    const FOUND = { messageId: 'NW-470-26', type: 'SHORT_ID', status: 'PUBLISHED' };

    async function typing(answer: Observable<unknown[]> = of([FOUND])) {
      const context = setup();
      const { fixture, facade, fields, api } = context;
      api.searchMessageIds.mockReturnValue(answer as Observable<never[]>);
      facade.applyLoaded({ ...draft, references: [{ messageId: '', type: 'CANCELLATION' }] });
      fields.expand('references');
      fixture.autoDetectChanges();
      await fixture.whenStable();
      const box = (fixture.nativeElement as HTMLElement).querySelector<HTMLInputElement>(
        'app-message-id-field input',
      )!;
      const type = async (text: string) => {
        api.searchMessageIds.mockClear();
        box.value = text;
        box.dispatchEvent(new Event('input'));
        await vi.waitFor(() => expect(api.searchMessageIds).toHaveBeenCalled());
        await fixture.whenStable();
      };
      const leave = async () => {
        box.dispatchEvent(new Event('blur'));
        await fixture.whenStable();
      };
      const stored = () => facade.message()?.references?.[0]?.messageId;
      const note = () =>
        fixture.nativeElement.querySelector('app-message-id-field [role="alert"]')?.textContent;
      return { ...context, box, type, leave, stored, note };
    }

    it('is not stored while it is only a part of an ID, and the row says so when left', async () => {
      const { box, type, leave, stored, note } = await typing();
      await type('NW-470');
      expect(stored()).toBe('');
      expect(note()).toBeUndefined();

      await leave();
      expect(stored()).toBe('');
      expect(box.value).toBe('NW-470');
      expect(note()).toContain('editor.field.references.unknownId');
    });

    it('is stored, spelled as the message has it, once it is the whole ID', async () => {
      const { box, type, leave, stored, note } = await typing();
      await type('nw-470-26');
      expect(stored()).toBe('NW-470-26');

      await leave();
      expect(box.value).toBe('NW-470-26');
      expect(note()).toBeUndefined();
    });

    it('is asked for without the typed text itself among the answers', async () => {
      const { api, type } = await typing();
      await type('NW-470');
      expect(api.searchMessageIds).toHaveBeenCalledWith(
        'NW-470',
        expect.objectContaining({ includeText: false }),
      );
    });

    it('takes a stored ID away when it is cut to a part of one', async () => {
      const { facade, fixture, box, type, stored } = await typing();
      facade.setReferenceField(0, { messageId: 'NW-470-26' });
      await fixture.whenStable();
      expect(box.value).toBe('NW-470-26');
      await type('NW-470');
      expect(stored()).toBe('');
      expect(box.value).toBe('NW-470');
    });

    describe('and a save', () => {
      async function typedOnly(text: string) {
        const answer = new Subject<unknown[]>();
        const context = await typing(answer);
        context.box.value = text;
        context.box.dispatchEvent(new Event('input'));
        // The save's own answer stays out: the row is still there while it runs.
        context.api.saveMessage.mockReturnValue(new Subject<Message>());
        return { ...context, answer };
      }

      it('the look-up starts at once when the box is left', async () => {
        const { api, leave } = await typedOnly('NW-470-26');
        expect(api.searchMessageIds).not.toHaveBeenCalled();
        await leave();
        expect(api.searchMessageIds).toHaveBeenCalledTimes(1);
        // Not asked again by the typing's own delay, or by leaving the box once more.
        await leave();
        await new Promise((resolve) => setTimeout(resolve, 350));
        expect(api.searchMessageIds).toHaveBeenCalledTimes(1);
      });

      it('the editor waits for the answer, and the whole ID is in the saved message', async () => {
        const { facade, api, notify, leave, answer } = await typedOnly('NW-470-26');
        expect(facade.uploading()).toBe(true);
        await leave();
        const saved = facade.uploadsEnded().then(() => facade.save().subscribe());
        expect(api.saveMessage).not.toHaveBeenCalled();

        answer.next([FOUND]);
        await saved;
        expect(api.saveMessage.mock.calls[0][0].references?.[0].messageId).toBe('NW-470-26');
        expect(notify.warn).not.toHaveBeenCalled();
      });

      it('waits for nothing when the text is no ID, and says which reference is left out', async () => {
        const { facade, api, leave, answer } = await typedOnly('NW-470');
        await leave();
        answer.next([FOUND]);
        expect(facade.uploading()).toBe(false);

        api.saveMessage.mockImplementation((message: Message) => of(message));
        const told: unknown[] = [];
        facade.save().subscribe((saved) => told.push(saved));
        expect(told).toMatchObject([{ referencesLeftOut: ['NW-470'] }]);
      });

      it('looks an ID up again whose look-up failed, and saves the reference', async () => {
        const { fixture, facade, api, notify, leave, stored, answer } =
          await typedOnly('NW-470-26');
        await leave();
        answer.error(new Error('down'));
        expect(facade.failedLookUps()).toEqual(['NW-470-26']);

        api.searchMessageIds.mockClear();
        const again = new Subject<never[]>();
        api.searchMessageIds.mockReturnValue(again);
        facade.lookUpAgain();
        expect(api.searchMessageIds).toHaveBeenCalledTimes(1);
        expect(facade.uploading()).toBe(true);

        again.next([FOUND] as never[]);
        await fixture.whenStable();
        expect(facade.uploading()).toBe(false);
        expect(facade.failedLookUps()).toEqual([]);
        expect(stored()).toBe('NW-470-26');
        facade.save().subscribe();
        await fixture.whenStable();
        expect(api.saveMessage.mock.calls[0][0].references?.[0].messageId).toBe('NW-470-26');
        expect(notify.warn).not.toHaveBeenCalled();
      });

      it('says which ID could not be looked up, and nothing once it is typed anew', async () => {
        const { fixture, facade, api, box, leave, answer } = await typedOnly('NW-470-26');
        await leave();
        answer.error(new Error('down'));
        api.searchMessageIds.mockReturnValue(throwError(() => new Error('down')));
        facade.lookUpAgain();
        expect(facade.uploading()).toBe(false);
        expect(facade.failedLookUps()).toEqual(['NW-470-26']);

        box.value = '';
        box.dispatchEvent(new Event('input'));
        await fixture.whenStable();
        expect(facade.failedLookUps()).toEqual([]);
      });

      it('waits for nothing once the look-up has failed, and again for the next one', async () => {
        const { fixture, facade, api, box, leave, answer } = await typedOnly('NW-470-26');
        await leave();
        answer.error(new Error('down'));
        expect(facade.uploading()).toBe(false);

        api.searchMessageIds.mockReturnValue(new Subject<never[]>());
        box.value = 'NW-471-26';
        box.dispatchEvent(new Event('input'));
        await fixture.whenStable();
        expect(facade.uploading()).toBe(true);
      });
    });

    describe('and a change of tab', () => {
      const KNOWN = { messageId: 'NW-100-26', type: 'REFERENCE' as const };

      /**
       * The text typed and answered, the Edit tab left, and the header of another tab opened. With
       * `stay` the Edit tab stays, as when the save is made there.
       */
      async function typedAndLeft(text: string, answer: Observable<unknown[]>, stay = false) {
        const context = await typing(answer);
        context.facade.patchMessage({
          mainType: 'NW',
          type: 'LOCAL_WARNING',
          messageSeries: { seriesId: 's' },
        });
        context.facade.setReferenceDesc(0, 'en', 'see this');
        await context.type(text);
        await context.leave();
        if (!stay) {
          context.fixture.destroy();
        }
        const header = TestBed.createComponent(EditorViewHeader);
        header.autoDetectChanges();
        await header.whenStable();
        context.api.searchMessageIds.mockClear();
        const save = async () => {
          (header.nativeElement as HTMLElement)
            .querySelector<HTMLButtonElement>('.btn-primary')!
            .click();
          await header.whenStable();
        };
        return { ...context, header, save };
      }

      it('Save on the other tab looks an ID up again whose look-up failed, and saves it', async () => {
        const { api, save, notify } = await typedAndLeft(
          'NW-470-26',
          throwError(() => new Error('down')),
        );
        api.searchMessageIds.mockReturnValue(of([FOUND]) as Observable<never[]>);
        await save();
        expect(api.searchMessageIds).toHaveBeenCalledExactlyOnceWith(
          'NW-470-26',
          expect.objectContaining({ includeText: false }),
        );
        expect(api.saveMessage).toHaveBeenCalledTimes(1);
        expect(api.saveMessage.mock.calls[0][0].references).toMatchObject([
          { messageId: 'NW-470-26', type: 'CANCELLATION', descs: [{ description: 'see this' }] },
        ]);
        expect(notify.warn).not.toHaveBeenCalled();
      });

      it('Save on the other tab saves nothing when the look-up fails again, and names the ID', async () => {
        const { api, save, notify } = await typedAndLeft(
          'NW-470-26',
          throwError(() => new Error('down')),
        );
        await save();
        expect(api.saveMessage).not.toHaveBeenCalled();
        expect(notify.error).toHaveBeenCalledExactlyOnceWith(
          'editor.field.references.lookUpFailed',
          { ids: 'NW-470-26' },
        );
      });

      it('Save on the other tab waits for the answer', async () => {
        const { api, save, facade, header } = await typedAndLeft(
          'NW-470-26',
          throwError(() => new Error('down')),
        );
        const answer = new Subject<never[]>();
        api.searchMessageIds.mockReturnValue(answer);
        await save();
        expect(facade.uploading()).toBe(true);
        expect(api.saveMessage).not.toHaveBeenCalled();

        answer.next([FOUND] as never[]);
        answer.complete();
        await header.whenStable();
        expect(api.saveMessage).toHaveBeenCalledTimes(1);
      });

      it('Save on the other tab names an ID that no message has', async () => {
        const { api, save, notify } = await typedAndLeft('NW-470', of([FOUND]));
        await save();
        expect(api.searchMessageIds).not.toHaveBeenCalled();
        expect(api.saveMessage).toHaveBeenCalledTimes(1);
        expect(notify.warn).toHaveBeenCalledExactlyOnceWith('editor.field.references.leftOut', {
          ids: 'NW-470',
        });
      });

      it.each([true, false])(
        'names an ID as left out once the message is saved, not when the save fails (Edit tab: %s)',
        async (stay) => {
          const { api, save, notify } = await typedAndLeft('NW-470', of([FOUND]), stay);
          api.saveMessage.mockReturnValueOnce(throwError(() => new Error('refused')));
          await save();
          expect(notify.error).toHaveBeenCalledTimes(1);
          expect(notify.warn).not.toHaveBeenCalled();

          await save();
          expect(notify.warn).toHaveBeenCalledExactlyOnceWith('editor.field.references.leftOut', {
            ids: 'NW-470',
          });
        },
      );

      it.each([
        { answered: 'with a failure', text: 'NW-470-26', fails: true, asked: 1 },
        { answered: 'that there is none', text: 'NW-470', fails: false, asked: 0 },
      ])('the text is in the box again on the Edit tab, answered $answered', async (way) => {
        const { api } = await typedAndLeft(
          way.text,
          way.fails ? throwError(() => new Error('down')) : of([FOUND]),
        );
        const again = TestBed.createComponent(ReferencesFieldEditor);
        again.autoDetectChanges();
        await again.whenStable();
        const el = again.nativeElement as HTMLElement;
        expect(el.querySelector<HTMLInputElement>('app-message-id-field input')!.value).toBe(
          way.text,
        );
        expect(el.querySelector('app-message-id-field [role="alert"]')?.textContent).toContain(
          way.fails ? 'common.fetchError' : 'editor.field.references.unknownId',
        );
        // What is not known is asked for again at once; what is known is not.
        expect(api.searchMessageIds).toHaveBeenCalledTimes(way.asked);
      });

      it('the text is given up with the message', async () => {
        const { facade } = await typedAndLeft(
          'NW-470-26',
          throwError(() => new Error('down')),
        );
        facade.applyLoaded({ ...draft, references: [KNOWN, { messageId: '' }] });
        expect(facade.failedLookUps()).toEqual([]);
      });
    });

    describe('and its row', () => {
      async function twoRows() {
        const context = await typing(of([FOUND]));
        const { facade, fixture, type, leave } = context;
        facade.addReference();
        facade.setReferenceField(1, { type: 'UPDATE' });
        await fixture.whenStable();
        await type('NW-470');
        await leave();
        const boxes = () =>
          [
            ...(fixture.nativeElement as HTMLElement).querySelectorAll<HTMLInputElement>(
              'app-message-id-field input',
            ),
          ].map((input) => input.value);
        const types = () => facade.message()?.references?.map((reference) => reference.type);
        return { ...context, boxes, types };
      }

      it('the text goes with the row when that is moved', async () => {
        const { fixture, facade, handle, boxes, types } = await twoRows();
        facade.setReferenceField(1, { messageId: 'NW-100-26' });
        await fixture.whenStable();
        handle.onDrop({ previousIndex: 0, currentIndex: 1 });
        await fixture.whenStable();
        expect(types()).toEqual(['UPDATE', 'CANCELLATION']);
        expect(boxes()).toEqual(['NW-100-26', 'NW-470']);
      });

      it('the text goes when the row is removed, and the next row keeps its own', async () => {
        const { fixture, handle, boxes, types } = await twoRows();
        const second = (fixture.nativeElement as HTMLElement).querySelectorAll<HTMLInputElement>(
          'app-message-id-field input',
        )[1];
        second.value = 'NW-99';
        second.dispatchEvent(new Event('input'));
        await fixture.whenStable();
        handle.remove(0);
        await fixture.whenStable();
        expect(types()).toEqual(['UPDATE']);
        expect(boxes()).toEqual(['NW-99']);
      });

      it('a late answer fills the row the ID was typed in, wherever that is by now', async () => {
        const { fixture, facade, api, box, handle, types } = await twoRows();
        const answer = new Subject<never[]>();
        api.searchMessageIds.mockReturnValue(answer);
        box.value = 'NW-470-26';
        box.dispatchEvent(new Event('input'));
        // The answers for the part held the whole ID, so it is taken at once; cut it to ask anew.
        box.value = 'NW-470-2';
        box.dispatchEvent(new Event('input'));
        box.dispatchEvent(new Event('blur'));
        await vi.waitFor(() => expect(api.searchMessageIds).toHaveBeenCalled());
        handle.onDrop({ previousIndex: 0, currentIndex: 1 });
        TestBed.tick();
        answer.next([{ ...FOUND, messageId: 'NW-470-2' }] as never[]);
        await fixture.whenStable();
        expect(types()).toEqual(['UPDATE', 'CANCELLATION']);
        expect(facade.message()?.references?.map((r) => r.messageId)).toEqual(['', 'NW-470-2']);
      });
    });

    it('says that the search failed, not that no message has the ID', async () => {
      const { type, leave, stored, note } = await typing(throwError(() => new Error('down')));
      await type('NW-470-26');
      await leave();
      expect(stored()).toBe('');
      expect(note()).toContain('common.fetchError');
    });
  });
});
