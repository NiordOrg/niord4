import { Location } from '@angular/common';
import { HttpErrorResponse, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { ActivatedRoute, convertToParamMap, Router } from '@angular/router';
import { TranslocoService } from '@jsverse/transloco';
import { of, Subject, throwError } from 'rxjs';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { AuthFacade } from '../../../../core/auth/facades/auth.facade';
import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { DomainFacade } from '../../../../core/domain/facades/domain.facade';
import { NotificationService } from '../../../../core/notifications/notification.service';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import { provideTestSessionZone } from '../../../../shared/testing/zone-testing';
import type { Message } from '../../../messages/models/message.model';
import { MessageDetailsDialogService } from '../../../messages/services/message-details-dialog.service';
import { MessagesApiService } from '../../../messages/services/api/messages-api.service';
import { EditorFacade } from '../../services/editor-facade';
import { MessageStatusService } from '../../services/message-status.service';
import { EditorFieldsService } from '../../services/editor-fields.service';
import { TemplateMessageStore } from '../../services/template-message-store';
import { EditForm } from './edit-form';

// Structural view onto the component's protected members the wiring tests reach. The Signal Forms
// fields expose `.value()` (read) / `.value.set()` (write) FieldState signals.
interface FieldHandle<T> {
  value: { (): T; set(next: T): void };
  disabled(): boolean;
}
interface EditFormHandle {
  readonly form: {
    type: () => FieldHandle<string>;
    seriesId: () => FieldHandle<string>;
    shortId: () => FieldHandle<string>;
    titles: () => FieldHandle<Record<string, string>>;
    publishDateFrom: () => FieldHandle<Date | null>;
    publishDateTo: () => FieldHandle<Date | null>;
    followUpDate: () => FieldHandle<Date | null>;
  };
  readonly parts: () => readonly unknown[];
  readonly readOnly: () => boolean;
  save(): void;
  onPartDrop(event: { previousIndex: number; currentIndex: number }): void;
  onPreviewFocus(request: { fieldId: string; index: number }): void;
}

const draft: Message = {
  id: 'm-1',
  status: 'DRAFT',
  mainType: 'NW',
  type: 'COASTAL_WARNING',
  messageSeries: { seriesId: 's' },
  descs: [{ lang: 'en', title: 'Title EN', vicinity: 'Off Skagen' }],
  parts: [{ type: 'DETAILS', indexNo: 0 }],
  references: [{ messageId: 'NW-100', type: 'REFERENCE' }],
  created: 'x',
};

function setup(opts: { admin?: boolean; loadError?: number } = {}) {
  /** The status service's `changingOpenMessage`. */
  const changingStatus = signal(false);
  // Force the narrow breakpoint so the inline live-preview pane is not mounted (drawer stays closed).
  vi.stubGlobal(
    'matchMedia',
    vi.fn(() => ({
      matches: true,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    })),
  );

  const auth = {
    hasRole: (role: string) =>
      signal(role === 'editor' ? true : role === 'admin' ? !!opts.admin : false),
  };
  const domain = {
    sessionDomain: signal({ domainId: 'd', messageSeries: [{ seriesId: 's', mainType: 'NW' }] }),
    supportsMainType: () => signal(true),
    capabilities: () => ({ templates: false }),
  };
  const api = {
    editableDetails: vi.fn(() =>
      opts.loadError
        ? throwError(() => new HttpErrorResponse({ status: opts.loadError }))
        : of(draft),
    ),
    adjustEditableMessage: vi.fn((message: Message) => of(message)),
    recentlyEditedDrafts: vi.fn(() => of([] as readonly Message[])),
    copyMessageTemplate: vi.fn(() => of(draft)),
    newMessageTemplate: vi.fn(() => of(draft)),
    saveMessage: vi.fn((message: Message) => of(message)),
    attachmentUploadRepoPath: (message: Message) =>
      `/rest/messages/attachments/${message.editRepoPath}/${message.revision}`,
  };
  const notify = { error: vi.fn(), success: vi.fn(), info: vi.fn(), warn: vi.fn() };
  const router = {
    navigate: vi.fn(),
    url: '/editor/edit/m-1',
    currentNavigation: () => null,
    events: of(),
    // The editor header's route-based <app-help-anchor> reads routerState.snapshot via HelpUrlService.
    routerState: { snapshot: { root: { data: {}, firstChild: null } } },
  };
  const route = {
    snapshot: { data: { editType: 'edit' }, paramMap: convertToParamMap({ id: 'm-1' }) },
    paramMap: of(convertToParamMap({ id: 'm-1' })),
  };

  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      provideHttpClient(),
      provideHttpClientTesting(),
      // The date controls in the form resolve their day and clock in this zone.
      provideTestSessionZone('Asia/Kolkata'),
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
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
      { provide: MessageDetailsDialogService, useValue: { open: vi.fn(), close: vi.fn() } },
      // The preview's projected status-flow injects the route-scoped status service.
      {
        provide: MessageStatusService,
        useValue: {
          busy: changingStatus,
          changingOpenMessage: changingStatus,
          validateForPublish: vi.fn(() => true),
        },
      },
      { provide: Router, useValue: router },
      { provide: Location, useValue: { back: vi.fn() } },
      { provide: ActivatedRoute, useValue: route },
    ],
  });
  TestBed.inject(TranslocoService).load('en').subscribe();

  const fixture = TestBed.createComponent(EditForm);
  fixture.detectChanges();
  TestBed.tick();
  const view = fixture.componentInstance as unknown as EditFormHandle;
  return {
    view,
    fixture,
    api,
    notify,
    router,
    changingStatus,
    facade: TestBed.inject(EditorFacade),
  };
}

describe('EditForm', () => {
  beforeEach(() => vi.unstubAllGlobals());

  it('renders the three section panels for a loaded editable message', () => {
    const { fixture } = setup();
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelectorAll('app-section-panel').length).toBe(3);
  });

  it('populates the form from the loaded message without tripping userTouched (guarded sync)', () => {
    const { view, facade } = setup();
    expect(view.form.type().value()).toBe('COASTAL_WARNING');
    expect(view.form.titles().value()['en']).toBe('Title EN');
    expect(view.parts().length).toBe(1);
    expect(facade.userTouched()).toBe(false);
    expect(facade.dirty()).toBe(false);
  });

  it('a genuine field edit trips userTouched and patches the message', () => {
    const { view, facade } = setup();
    view.form.shortId().value.set('NW-001');
    TestBed.tick();
    expect(facade.userTouched()).toBe(true);
    expect(facade.message()?.shortId).toBe('NW-001');
  });

  it('type-select auto-deduces the sole permitting series and fires adjust(inclPromulgations)', () => {
    const { view, api, facade } = setup();
    facade.applyLoaded({ id: 'm-1', status: 'DRAFT', mainType: 'NW' });
    TestBed.tick();
    api.adjustEditableMessage.mockClear();

    view.form.type().value.set('COASTAL_WARNING');
    TestBed.tick();

    expect(view.form.seriesId().value()).toBe('s');
    expect(api.adjustEditableMessage).toHaveBeenCalled();
  });

  it('the full-DTO patch keeps untouched slices (references/parts) and preserves other desc fields', () => {
    const { view, facade } = setup();
    const beforeReferences = facade.message()?.references;
    const beforeParts = facade.message()?.parts;

    view.form.shortId().value.set('NW-777');
    TestBed.tick();

    expect(facade.message()?.references).toBe(beforeReferences);
    expect(facade.message()?.parts).toBe(beforeParts);
    // The edited-title language keeps its non-title desc fields (vicinity).
    const desc = facade.message()?.descs?.find((d) => d.lang === 'en');
    expect(desc?.title).toBe('Title EN');
    expect(desc?.vicinity).toBe('Off Skagen');
  });

  it('preserves a desc whose language is outside the configured model languages through an edit', () => {
    const { view, facade } = setup();
    // Load a message carrying an extra 'fr' desc (model languages are en + da in the test config).
    facade.applyLoaded({
      ...draft,
      descs: [
        { lang: 'en', title: 'Title EN' },
        { lang: 'fr', title: 'Titre FR', source: 'Source FR' },
      ],
    });
    TestBed.tick();

    view.form.shortId().value.set('NW-fr');
    TestBed.tick();

    const fr = facade.message()?.descs?.find((d) => d.lang === 'fr');
    expect(fr?.title).toBe('Titre FR');
    expect(fr?.source).toBe('Source FR');
  });

  it('onPartDrop reorders parts through the facade and keeps the field state aligned (drag)', () => {
    const { view, facade } = setup();
    facade.applyLoaded({
      ...draft,
      parts: [
        { type: 'DETAILS', indexNo: 0 },
        { type: 'TIME', indexNo: 1 },
      ],
    });
    TestBed.tick();
    const partMoved = vi.spyOn(TestBed.inject(EditorFieldsService), 'partMoved');

    view.onPartDrop({ previousIndex: 0, currentIndex: 1 });

    expect(facade.message()?.parts?.map((p) => p.type)).toEqual(['TIME', 'DETAILS']);
    expect(facade.message()?.parts?.map((p) => p.indexNo)).toEqual([0, 1]);
    expect(partMoved).toHaveBeenCalledWith(0, 1);
  });

  it('onPartDrop with an unchanged index commits nothing', () => {
    const { view, facade } = setup();
    const before = facade.message()?.parts;
    const partMoved = vi.spyOn(TestBed.inject(EditorFieldsService), 'partMoved');

    view.onPartDrop({ previousIndex: 0, currentIndex: 0 });

    expect(facade.message()?.parts).toBe(before);
    expect(partMoved).not.toHaveBeenCalled();
  });

  // save() moved to EditorViewHeader (the save-gate spans the whole editor) — covered by
  // editor-view-header.spec.ts.

  it('stores a publish date as the instant the picker emitted, unrewritten', () => {
    const { view, facade } = setup();
    // 11 June 00:00 in the domain's UTC+5:30 zone — what its date picker emits for that day.
    // The form is a pass-through: no wall clock is re-read on either side of it.
    const picked = new Date('2026-06-10T18:30:00.000Z');
    view.form.publishDateFrom().value.set(picked);
    TestBed.tick();
    expect(facade.message()?.publishDateFrom).toBe('2026-06-10T18:30:00.000Z');

    facade.applyLoaded({ ...draft, publishDateTo: '2026-06-10T18:30:00.000Z' });
    TestBed.tick();
    expect(view.form.publishDateTo().value()?.getTime()).toBe(picked.getTime());
  });

  it('per-date readonly-by-status: every publish date is editable on a DRAFT', () => {
    const { view } = setup();
    expect(view.form.publishDateFrom().disabled()).toBe(false);
    expect(view.form.publishDateTo().disabled()).toBe(false);
    expect(view.form.followUpDate().disabled()).toBe(false);
  });

  it('per-date readonly-by-status: From locks on PUBLISHED while To/Follow-up stay editable (admin)', () => {
    const { view, facade } = setup({ admin: true });
    facade.applyLoaded({ ...draft, status: 'PUBLISHED' });
    TestBed.tick();
    expect(view.readOnly()).toBe(false);
    expect(view.form.publishDateFrom().disabled()).toBe(true);
    expect(view.form.publishDateTo().disabled()).toBe(false);
    expect(view.form.followUpDate().disabled()).toBe(false);
  });

  it('opens the referenced message from the read-only view', () => {
    const { view, fixture, facade } = setup();
    facade.applyLoaded({ ...draft, status: 'PUBLISHED' });
    TestBed.tick();
    fixture.detectChanges();
    expect(view.readOnly()).toBe(true);

    const link = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
      'app-message-details-renderer .reference-link',
    );
    link!.click();

    expect(TestBed.inject(MessageDetailsDialogService).open).toHaveBeenCalledExactlyOnceWith(
      'NW-100',
      ['NW-100'],
    );
  });

  it('gates the publication field on showField(publication)', () => {
    const { fixture, facade } = setup();
    const host = fixture.nativeElement as HTMLElement;
    // The default draft carries no editorFields map — the publication row stays hidden.
    expect(host.querySelector('app-publication-field')).toBeNull();

    facade.applyLoaded({ ...draft, editorFields: { publication: true } });
    TestBed.tick();
    fixture.detectChanges();
    expect(host.querySelector('app-publication-field')).not.toBeNull();
  });

  it.each<[string, string, Partial<Message>]>([
    [
      'attachments',
      'app-attachments-field',
      { attachments: [{ path: 'a/b.pdf', fileName: 'b.pdf' }] },
    ],
    ['layout', 'app-layout-field', { separatePage: true }],
    ['layout', 'app-layout-field', { thumbnailPath: 'a/custom_thumb_256.png' }],
    ['source', 'app-source-field', { descs: [{ lang: 'da', source: 'KDI' }] }],
    ['publication', 'app-publication-field', { descs: [{ lang: 'en', publication: 'List 1' }] }],
    [
      'publication',
      'app-publication-field',
      { descs: [{ lang: 'en', internalPublication: 'List 2' }] },
    ],
  ])('shows the %s row of a message that holds something in it', (fieldId, selector, held) => {
    const { fixture, facade } = setup();
    const row = () => (fixture.nativeElement as HTMLElement).querySelector(selector);
    const show = (message: Message) => {
      facade.applyLoaded(message);
      TestBed.tick();
      fixture.detectChanges();
    };
    show({ ...draft, editorFields: { [fieldId]: false } });
    expect(row()).toBeNull();
    show({ ...draft, editorFields: { [fieldId]: false }, ...held });
    expect(row()).not.toBeNull();

    // Emptied by hand: the row does not go from under the pointer, but with the save.
    facade.patchMessage({
      attachments: [],
      separatePage: false,
      thumbnailPath: undefined,
      descs: [],
    });
    fixture.detectChanges();
    expect(row()).not.toBeNull();
    show({ ...draft, editorFields: { [fieldId]: false } });
    expect(row()).toBeNull();
  });

  it('a click on the source in the preview opens the row of a source the set-up leaves out', () => {
    const { view, fixture, facade } = setup();
    facade.applyLoaded({
      ...draft,
      editorFields: { source: false },
      descs: [{ lang: 'en', source: 'KDI' }],
    });
    TestBed.tick();
    fixture.detectChanges();
    view.onPreviewFocus({ fieldId: 'source', index: 0 });
    expect(
      document.activeElement?.closest('[data-field-row]')?.getAttribute('data-field-row'),
    ).toBe('source');
  });

  it('has its one tab stop among the rows on the first, Type', async () => {
    const { fixture } = setup();
    await fixture.whenStable();
    const heads = [
      ...(fixture.nativeElement as HTMLElement).querySelectorAll('.ed-row-head[tabindex="0"]'),
    ];
    expect(
      heads.map((head) => head.closest('[data-field-row]')?.getAttribute('data-field-row')),
    ).toEqual(['type']);
  });

  it('a save right after a change of type waits for what the type brings', () => {
    const { view, facade, api } = setup();
    const answer = new Subject<Message>();
    api.adjustEditableMessage.mockReturnValue(answer);
    view.form.type().value.set('LOCAL_WARNING');
    TestBed.tick();
    facade.save().subscribe();
    expect(api.saveMessage).not.toHaveBeenCalled();

    const promulgations = [{ type: { typeId: 'navtex' } }] as Message['promulgations'];
    answer.next({ id: 'm-1', promulgations } as Message);
    answer.complete();
    expect(api.saveMessage).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({ type: 'LOCAL_WARNING', promulgations }),
    );
  });

  it('keeps a field the user added when the message is saved', () => {
    const { fixture, facade, api } = setup();
    facade.applyLoaded(draft);
    TestBed.tick();
    TestBed.inject(EditorFieldsService).toggleOptIn('source');
    api.editableDetails.mockReturnValueOnce(of(draft));
    facade.save().subscribe();
    TestBed.tick();
    fixture.detectChanges();
    expect((fixture.nativeElement as HTMLElement).querySelector('app-source-field')).not.toBeNull();
  });

  it('shows the progress bar, and no field of the message open before, while another is read', () => {
    const { fixture, facade, api } = setup();
    const host = fixture.nativeElement as HTMLElement;
    const answer = new Subject<Message>();
    api.editableDetails.mockReturnValueOnce(answer);
    facade.loadExisting('m-2');
    fixture.detectChanges();
    expect(host.querySelector('app-section-panel')).toBeNull();
    expect(host.querySelector('app-status-flow')).toBeNull();
    expect(host.querySelector('app-progress-bar')).not.toBeNull();

    answer.next({ ...draft, id: 'm-2', shortId: 'NW-002' });
    TestBed.tick();
    fixture.detectChanges();
    expect(host.querySelector('app-section-panel')).not.toBeNull();
    expect(facade.message()?.shortId).toBe('NW-002');
    expect(facade.hasUnsavedChanges()).toBe(false);
  });

  it('the form pane is inert during a status change and the reload after it', () => {
    const { fixture, facade, api, changingStatus } = setup();
    const pane = () =>
      (fixture.nativeElement as HTMLElement).querySelector('[data-testid="edit-form-pane"]')!;
    expect(pane().hasAttribute('inert')).toBe(false);

    changingStatus.set(true);
    fixture.detectChanges();
    expect(pane().hasAttribute('inert')).toBe(true);
    expect(pane().getAttribute('aria-busy')).toBe('true');

    // The service starts the reload before it stops being busy.
    const answer = new Subject<Message>();
    api.editableDetails.mockReturnValueOnce(answer);
    facade.reload();
    changingStatus.set(false);
    fixture.detectChanges();
    expect(pane().hasAttribute('inert')).toBe(true);

    answer.next({ ...draft, status: 'VERIFIED' });
    answer.complete();
    TestBed.tick();
    fixture.detectChanges();
    expect(facade.message()?.status).toBe('VERIFIED');
    expect(pane().hasAttribute('inert')).toBe(false);
  });

  describe('while a save is in flight', () => {
    function pane(fixture: { nativeElement: unknown }): HTMLElement {
      const element = (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
        '[data-testid="edit-form-pane"]',
      );
      if (!element) {
        throw new Error('the form pane is not rendered');
      }
      return element;
    }

    it('makes the form pane inert and busy until the save has answered', () => {
      const { view, fixture, facade, api } = setup();
      const answer = new Subject<Message>();
      api.saveMessage.mockImplementation(() => answer);
      view.form.shortId().value.set('NW-001');
      TestBed.tick();
      fixture.detectChanges();
      expect(pane(fixture).hasAttribute('inert')).toBe(false);
      expect(pane(fixture).hasAttribute('aria-busy')).toBe(false);

      facade.save().subscribe();
      fixture.detectChanges();
      expect(facade.saving()).toBe(true);
      expect(pane(fixture).hasAttribute('inert')).toBe(true);
      expect(pane(fixture).getAttribute('aria-busy')).toBe('true');

      answer.next({ ...draft, shortId: 'NW-001' });
      answer.complete();
      TestBed.tick();
      fixture.detectChanges();
      expect(facade.saving()).toBe(false);
      expect(pane(fixture).hasAttribute('inert')).toBe(false);
      expect(pane(fixture).hasAttribute('aria-busy')).toBe(false);
    });

    it('frees the form pane again when the save fails, keeping the working copy', () => {
      const { view, fixture, facade, api } = setup();
      const answer = new Subject<Message>();
      api.saveMessage.mockImplementation(() => answer);
      view.form.shortId().value.set('NW-002');
      TestBed.tick();

      facade.save().subscribe({ error: () => undefined });
      fixture.detectChanges();
      expect(pane(fixture).hasAttribute('inert')).toBe(true);

      answer.error(new Error('refused'));
      TestBed.tick();
      fixture.detectChanges();
      expect(pane(fixture).hasAttribute('inert')).toBe(false);
      expect(facade.message()?.shortId).toBe('NW-002');
    });

    it('leaves the header and its Save button outside the inert pane', () => {
      const { view, fixture, facade, api } = setup();
      api.saveMessage.mockImplementation(() => new Subject<Message>());
      view.form.shortId().value.set('NW-003');
      TestBed.tick();

      facade.save().subscribe();
      fixture.detectChanges();
      const host = fixture.nativeElement as HTMLElement;
      const header = host.querySelector('header');
      expect(header).not.toBeNull();
      expect(header?.closest('[inert]')).toBeNull();
      expect(pane(fixture).querySelector('app-section-panel')).not.toBeNull();
    });
  });

  describe('while a file uploads', () => {
    const stored: Message = { ...draft, editRepoPath: 'temp/one', revision: 3 };
    const attachment = { path: 'temp/one/3/chart.pdf', fileName: 'chart.pdf' };

    type Ctx = ReturnType<typeof setup>;

    async function open(message: Message) {
      const ctx = setup();
      ctx.fixture.autoDetectChanges();
      ctx.facade.applyLoaded(message);
      TestBed.inject(EditorFieldsService).expand('attachments');
      TestBed.inject(EditorFieldsService).expand('layout');
      await ctx.fixture.whenStable();
      return ctx;
    }

    async function pick({ fixture }: Ctx, field: string): Promise<void> {
      const input = (fixture.nativeElement as HTMLElement).querySelector(
        `${field} input[type="file"]`,
      ) as HTMLInputElement;
      Object.defineProperty(input, 'files', {
        value: [new File(['x'], 'chart.pdf')],
        configurable: true,
      });
      input.dispatchEvent(new Event('change'));
      await fixture.whenStable();
    }

    const upload = (path: string) =>
      TestBed.inject(HttpTestingController).expectOne((request) => request.url.includes(path));

    async function pressSave({ fixture }: Ctx): Promise<void> {
      const save = (fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
        'header button.btn-primary',
      )!;
      expect(save.disabled).toBe(false);
      save.click();
      await fixture.whenStable();
    }

    /** The backend's answer to a save: the message with a new edit folder. */
    const answersWithNewFolder = ({ api }: Ctx) =>
      api.editableDetails.mockImplementation(() =>
        of({ ...api.saveMessage.mock.lastCall![0], editRepoPath: 'temp/two', revision: 4 }),
      );

    it('Save waits for an attachment, which is saved with the message', async () => {
      const ctx = await open({ ...stored, editorFields: { attachments: true } });
      answersWithNewFolder(ctx);
      ctx.view.form.shortId().value.set('NW-001');
      await pick(ctx, 'app-attachments-field');
      const request = upload('/messages/attachments/temp/one/3');

      await pressSave(ctx);
      expect(ctx.api.saveMessage).not.toHaveBeenCalled();
      expect(request.cancelled).toBe(false);

      request.flush([attachment]);
      await ctx.fixture.whenStable();
      expect(ctx.api.saveMessage).toHaveBeenCalledTimes(1);
      expect(ctx.api.saveMessage.mock.lastCall![0]).toMatchObject({
        shortId: 'NW-001',
        attachments: [attachment],
      });
      expect(ctx.facade.hasUnsavedChanges()).toBe(false);
    });

    it('a failed upload does not hold back the rest of the message', async () => {
      const ctx = await open({ ...stored, editorFields: { attachments: true } });
      ctx.view.form.shortId().value.set('NW-001');
      await pick(ctx, 'app-attachments-field');
      const request = upload('/messages/attachments/temp/one/3');
      await pressSave(ctx);

      request.flush('', { status: 500, statusText: 'Server Error' });
      await ctx.fixture.whenStable();
      expect(ctx.notify.error).toHaveBeenCalledWith('shared.fileUpload.error', {
        fileName: 'chart.pdf',
      });
      expect(ctx.api.saveMessage).toHaveBeenCalledTimes(1);
      expect(ctx.api.saveMessage.mock.lastCall![0].attachments ?? []).toEqual([]);
    });

    it('Save waits for a thumbnail in a field the user added', async () => {
      const ctx = await open(stored);
      TestBed.inject(EditorFieldsService).toggleOptIn('layout');
      await ctx.fixture.whenStable();
      answersWithNewFolder(ctx);
      ctx.view.form.shortId().value.set('NW-001');
      await pick(ctx, 'app-layout-field');
      const request = upload('/message-map-image/temp/one/3');

      await pressSave(ctx);
      expect(ctx.api.saveMessage).not.toHaveBeenCalled();
      expect(request.cancelled).toBe(false);

      request.flush('temp/one/3/custom_thumb_256.png');
      await ctx.fixture.whenStable();
      expect(ctx.api.saveMessage.mock.lastCall![0]).toMatchObject({
        thumbnailPath: 'temp/one/3/custom_thumb_256.png',
      });
    });

    it.each([
      ['attachments', 'app-attachments-field'],
      ['layout', 'app-layout-field'],
    ])('the row of an upload stays when the field %s is taken away', async (fieldId, selector) => {
      const ctx = await open(stored);
      const fields = TestBed.inject(EditorFieldsService);
      const row = () => (ctx.fixture.nativeElement as HTMLElement).querySelector(selector);
      fields.toggleOptIn(fieldId);
      await ctx.fixture.whenStable();
      await pick(ctx, selector);
      const request = upload('temp/one/3');

      fields.toggleOptIn(fieldId);
      await ctx.fixture.whenStable();
      expect(request.cancelled).toBe(false);
      expect(row()).not.toBeNull();

      request.flush(fieldId === 'layout' ? 'temp/one/3/t.png' : [attachment]);
      await ctx.fixture.whenStable();
      expect(ctx.facade.hasUnsavedChanges()).toBe(true);
      // The message holds the file now, so its row stays.
      expect(row()).not.toBeNull();
    });

    it('a reload ends the upload to the edit folder that is given up', async () => {
      const ctx = await open({ ...stored, editorFields: { attachments: true } });
      await pick(ctx, 'app-attachments-field');
      const request = upload('/messages/attachments/temp/one/3');
      ctx.api.editableDetails.mockReturnValueOnce(
        of({ ...stored, editorFields: { attachments: true }, editRepoPath: 'temp/two' }),
      );
      ctx.facade.reload();
      await ctx.fixture.whenStable();
      expect(request.cancelled).toBe(true);
      expect(ctx.facade.hasUnsavedChanges()).toBe(false);
    });
  });

  describe('the load error panel', () => {
    function query(fixture: { nativeElement: unknown }, testId: string): HTMLElement | null {
      return (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>(
        `[data-testid="${testId}"]`,
      );
    }

    it('a 403 names the cause, offers no Retry and leads back to Start', () => {
      const { fixture, router } = setup({ loadError: 403 });
      fixture.detectChanges();

      const panel = query(fixture, 'editor-load-error');
      expect(panel?.textContent).toContain('editor.load.error.otherDomain');
      expect(query(fixture, 'editor-load-retry')).toBeNull();
      const toStart = query(fixture, 'editor-load-to-start');
      expect(toStart?.textContent).toContain('editor.load.toStart');

      toStart?.click();
      expect(router.navigate).toHaveBeenCalledWith(['/editor']);
    });

    it('another load failure keeps Retry', () => {
      const { fixture, api } = setup({ loadError: 500 });
      fixture.detectChanges();

      expect(query(fixture, 'editor-load-error')?.textContent).toContain('editor.load.errorPanel');
      expect(query(fixture, 'editor-load-to-start')).toBeNull();
      api.editableDetails.mockClear();
      query(fixture, 'editor-load-retry')?.click();
      expect(api.editableDetails).toHaveBeenCalledWith('m-1');
    });
  });

  it('a non-editable (PUBLISHED, non-admin) message renders read-only, not the form', () => {
    const { view, fixture, facade } = setup();
    facade.applyLoaded({ ...draft, status: 'PUBLISHED' });
    TestBed.tick();
    fixture.detectChanges();
    expect(view.readOnly()).toBe(true);
    const host = fixture.nativeElement as HTMLElement;
    expect(host.querySelector('app-section-panel')).toBeNull();
    expect(host.querySelector('app-message-details-renderer')).not.toBeNull();
  });
});
