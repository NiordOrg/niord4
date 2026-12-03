import { signal } from '@angular/core';
import { DeferBlockBehavior, DeferBlockState, TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Router, convertToParamMap, type ParamMap } from '@angular/router';
import type { Feature } from 'ol';
import type VectorLayer from 'ol/layer/Vector';
import type { Style } from 'ol/style';
import { afterEach, describe, expect, it, vi, beforeEach } from 'vitest';
import { BehaviorSubject, EMPTY, of } from 'rxjs';

// jsdom lacks ResizeObserver; ol.Map references it during mount.
const ResizeObserverStub = class {
  observe = (): void => undefined;
  unobserve = (): void => undefined;
  disconnect = (): void => undefined;
} as unknown as typeof ResizeObserver;
globalThis.ResizeObserver ??= ResizeObserverStub;

// jsdom lacks matchMedia; the embedded details menu binds a listener
// on init. Stub it at file load so this spec is self-sufficient and doesn't depend on a sibling
// spec's stub leaking into the shared single-fork test window.
if (typeof window.matchMedia !== 'function') {
  Object.defineProperty(window, 'matchMedia', {
    writable: true,
    value: (query: string) => ({
      matches: false,
      media: query,
      onchange: null,
      addListener: () => undefined,
      removeListener: () => undefined,
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
      dispatchEvent: () => false,
    }),
  });
}

import { MessageDetailsDialog } from './message-details-dialog';
import { MessageDetailsDialogService } from '../services/message-details-dialog.service';
import { MessageSelectionService } from '../services/message-selection.service';
import { MessageTagsDialogService } from '../dialogs/message-tags-dialog/message-tags-dialog.service';
import { LanguageService } from '../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../core/notifications/notification.service';
import { MessagePrintService } from '../services/message-print.service';
import { provideFakeMessageTagActions } from '../testing/fake-message-tag-actions';
import { provideCorePromulgationRenderers } from '../promulgation/core-renderers.providers';
import { provideCountry } from '../../../country-specific/default/country.providers';
import type { Message } from '../models/message.model';
import { APP_CONFIG } from '../../../core/config/app-config.token';
import { MapShellService } from '@niord/map/map-shell.service';
import type { LanguageOption } from '../../../shared/models/main.models';
import { provideTestTransloco } from '../../../shared/testing/transloco-testing';
import { provideFakeAuthFacade, provideFakeDomainFacade } from '../../../shared/testing/fake-auth';

async function settle(): Promise<void> {
  TestBed.tick();
  await Promise.resolve();
  TestBed.tick();
  await Promise.resolve();
}

interface SetupOptions {
  readonly initialMessageId?: string;
  readonly messageResponse?: Message | null;
  readonly messageError?: boolean;
  /** The HTTP status the failing lookup answers with; 500 when not set. */
  readonly messageErrorStatus?: number;
  /** The language the application runs in; English when not set. */
  readonly appLanguage?: string;
  /** The deployment's message languages, the default one first; English and Danish when not set. */
  readonly messageLanguages?: readonly LanguageOption[];
}

const ENGLISH: LanguageOption = {
  label: 'English',
  value: 'en',
  locale: 'en-GB',
  flagPath: 'assets/img/flags/en.png',
};
const DANISH: LanguageOption = {
  label: 'Dansk',
  value: 'da',
  locale: 'da',
  flagPath: 'assets/img/flags/da.png',
};

/**
 * Flush the message-details httpResource GET (issued whenever the dialog has a current
 * message id). Mirrors the old getMessage stub: resolves to the configured response, or
 * errors when messageError is set. Matched by path so the embedded menu's /tags/message
 * GET is left untouched.
 */
function flushMessage(httpMock: HttpTestingController, opts: SetupOptions): void {
  for (const req of httpMock.match(
    (r) => r.method === 'GET' && r.url.includes('/rest/messages/message/'),
  )) {
    // A prior navigation (open → selectReference) supersedes its in-flight request; the
    // resource aborts it, but it stays in the controller's match set. Flushing a cancelled
    // request throws, so only resolve the live one.
    if (req.cancelled) continue;
    if (opts.messageError) {
      const status = opts.messageErrorStatus ?? 500;
      req.flush('Boom', { status, statusText: status === 500 ? 'Server Error' : 'Refused' });
    } else {
      req.flush(opts.messageResponse ?? null);
    }
  }
}

function setup(opts: SetupOptions = {}) {
  const initialParams = opts.initialMessageId ? { messageId: opts.initialMessageId } : {};
  const queryParamMap = new BehaviorSubject<ParamMap>(convertToParamMap(initialParams));

  const navigate = vi.fn(
    (
      _commands: unknown[],
      extras: { queryParams: Record<string, string | null> },
    ): Promise<boolean> => {
      const current: Record<string, string> = {};
      queryParamMap.value.keys.forEach((k) => {
        const v = queryParamMap.value.get(k);
        if (v !== null) current[k] = v;
      });
      const merged: Record<string, string> = { ...current };
      for (const [k, v] of Object.entries(extras.queryParams)) {
        if (v === null) delete merged[k];
        else merged[k] = v;
      }
      queryParamMap.next(convertToParamMap(merged));
      return Promise.resolve(true);
    },
  );
  const router = {
    navigate,
    url: '/',
    // HelpAnchor (mounted in the dialog footer) subscribes to router.events
    // and reads routerState.{root,snapshot}. Defensive stubs for both: the
    // dialog has section="message-details" explicit, so the snapshot
    // fallback path isn't exercised, but Angular evaluates the computed
    // eagerly and would crash on missing properties.
    events: EMPTY,
    routerState: {
      root: { queryParamMap },
      snapshot: { root: { data: {}, firstChild: null } },
    },
  } as unknown as Router;

  const notifyMock = vi.fn();
  const notifications = { notify: notifyMock } as unknown as NotificationService;

  const appLanguage = signal(opts.appLanguage ?? 'en');
  const messageLanguages = opts.messageLanguages ?? [ENGLISH, DANISH];
  const language = {
    selectedLanguage: appLanguage,
    modelLanguages: messageLanguages,
    defaultLanguage: messageLanguages[0].value,
  } as unknown as LanguageService;

  TestBed.configureTestingModule({
    // The map now sits behind @defer. Manual keeps jsdom from constructing OpenLayers when the
    // block would otherwise play through; these tests assert on the showMap() computed, not DOM.
    deferBlockBehavior: DeferBlockBehavior.Manual,
    providers: [
      provideTestTransloco(),
      provideHttpClient(),
      provideHttpClientTesting(),
      provideCorePromulgationRenderers(),
      provideCountry(),
      { provide: Router, useValue: router },
      {
        provide: APP_CONFIG,
        useValue: {
          apiBaseUrl: '/rest',
          appName: 'Niord',
          documentationUrl: 'https://docs.example',
          keycloak: { url: '/auth', realm: 'niord', clientId: 'niord-web' },
        },
      },
      { provide: NotificationService, useValue: notifications },
      { provide: MessagePrintService, useValue: { printMessage: vi.fn(() => of(undefined)) } },
      provideFakeMessageTagActions(),
      { provide: LanguageService, useValue: language },
      provideFakeAuthFacade(),
      provideFakeDomainFacade(),
    ],
  });

  const dialogService = TestBed.inject(MessageDetailsDialogService);
  const selection = TestBed.inject(MessageSelectionService);
  const fixture = TestBed.createComponent(MessageDetailsDialog);
  fixture.detectChanges();
  const httpMock = TestBed.inject(HttpTestingController);

  return {
    fixture,
    comp: fixture.componentInstance,
    dialogService,
    selection,
    notifyMock,
    navigate,
    httpMock,
    appLanguage,
    flush: () => flushMessage(httpMock, opts),
    /** Answers every live message lookup with `body` and returns what each one asked for. */
    answer: (body: Message | null) => answerLookups(httpMock, body),
  };
}

interface Lookup {
  readonly id: string;
  readonly lang: string | null;
}

function answerLookups(httpMock: HttpTestingController, body: Message | null): Lookup[] {
  const asked: Lookup[] = [];
  for (const req of httpMock.match(
    (r) => r.method === 'GET' && r.url.includes('/rest/messages/message/'),
  )) {
    // A superseded lookup stays in the controller's match set, cancelled; see flushMessage.
    if (req.cancelled) continue;
    asked.push({
      id: decodeURIComponent(req.request.url.split('/').at(-1) ?? ''),
      lang: req.request.params.get('lang'),
    });
    req.flush(body);
  }
  return asked;
}

const baseMessage: Message = {
  id: 'NM-1-26',
  parts: [],
  attachments: [],
  promulgations: [],
} as Message;

describe('MessageDetailsDialog — open/close + body', () => {
  it('starts hidden when no ?messageId is present', () => {
    const { dialogService } = setup();
    expect(dialogService.isOpen()).toBe(false);
  });

  it('renders the message body when the resource resolves with a message', async () => {
    const { comp, flush } = setup({
      initialMessageId: 'NM-1-26',
      messageResponse: { ...baseMessage, id: 'NM-1-26' },
    });
    await settle();
    flush();
    await settle();
    // The component instance exposes the resolved message via its computed
    const c = comp as unknown as { message: () => Message | null; warning: () => string | null };
    expect(c.message()).not.toBeNull();
    expect(c.message()!.id).toBe('NM-1-26');
    expect(c.warning()).toBeNull();
  });

  // The backend stamps a Jackson `@class` polymorphic discriminator onto each promulgation;
  // the details resource must carry it through opaquely (the value round-trips on any later
  // save/adjust, and the promulgation renderers key off it). This coverage moved here from the
  // removed getMessage() API method when the details read became an httpResource.
  it('preserves @class on promulgations returned by the details resource', async () => {
    const { comp, flush } = setup({
      initialMessageId: 'NM-1-26',
      messageResponse: {
        ...baseMessage,
        id: 'NM-1-26',
        promulgations: [
          {
            '@class': 'org.niord.core.promulgation.vo.NavtexMessagePromulgationVo',
            type: { serviceId: 'navtex' },
            promulgate: true,
          },
        ] as unknown as Message['promulgations'],
      },
    });
    await settle();
    flush();
    await settle();
    const c = comp as unknown as { message: () => Message | null };
    const promulgations = c.message()!.promulgations as unknown as readonly Record<
      string,
      unknown
    >[];
    expect(promulgations[0]['@class']).toBe(
      'org.niord.core.promulgation.vo.NavtexMessagePromulgationVo',
    );
  });

  it('renders the not-found warning when the resource resolves to null', async () => {
    const { comp, flush } = setup({ initialMessageId: 'NM-missing', messageResponse: null });
    await settle();
    flush();
    await settle();
    const c = comp as unknown as { message: () => Message | null; warning: () => string | null };
    expect(c.message()).toBeNull();
    expect(c.warning()).not.toBeNull();
  });

  it('fires an error toast when the fetch errors and keeps the dialog open', async () => {
    const { comp, notifyMock, flush } = setup({ initialMessageId: 'NM-err', messageError: true });
    await settle();
    flush();
    await settle();
    expect(notifyMock).toHaveBeenCalledTimes(1);
    expect(notifyMock.mock.calls[0][0]).toEqual({
      severity: 'error',
      summaryKey: 'messages.dialog.errorToast.summary',
      detailKey: 'messages.dialog.errorToast.detail',
    });
    // Component reports errored state; dialog is still open
    const c = comp as unknown as { errored: () => boolean };
    expect(c.errored()).toBe(true);
  });

  // A guest's link to a message that is not public: the backend refuses the lookup. To the
  // guest the message is not there, so the drawer says so, and a toast asking to try again
  // (which can never succeed) is not shown.
  it.each([403, 401])(
    'shows the not-found line and no toast when the lookup is refused with %i',
    async (status) => {
      const { comp, notifyMock, flush } = setup({
        initialMessageId: 'NM-hidden',
        messageError: true,
        messageErrorStatus: status,
      });
      await settle();
      flush();
      await settle();
      const c = comp as unknown as {
        message: () => Message | null;
        warning: () => string | null;
        errored: () => boolean;
      };
      expect(notifyMock).not.toHaveBeenCalled();
      expect(c.errored()).toBe(false);
      expect(c.message()).toBeNull();
      expect(c.warning()).toBe('messages.dialog.notFound');
    },
  );

  it('keeps the toast and shows no not-found line when the server fails', async () => {
    const { comp, notifyMock, flush } = setup({
      initialMessageId: 'NM-err',
      messageError: true,
      messageErrorStatus: 503,
    });
    await settle();
    flush();
    await settle();
    expect(notifyMock).toHaveBeenCalledTimes(1);
    expect((comp as unknown as { warning: () => string | null }).warning()).toBeNull();
  });
});

describe('MessageDetailsDialog — navigation buttons', () => {
  beforeEach(() => undefined);

  it('prev/next visible when stack depth === 1 and root is in context', async () => {
    const { dialogService, comp } = setup();
    dialogService.open('NM-2', ['NM-1', 'NM-2', 'NM-3']);
    await settle();
    const c = comp as unknown as {
      showNavigation: () => boolean;
      showBack: () => boolean;
      prevDisabled: () => boolean;
      nextDisabled: () => boolean;
    };
    expect(c.showNavigation()).toBe(true);
    expect(c.showBack()).toBe(false);
    expect(c.prevDisabled()).toBe(false);
    expect(c.nextDisabled()).toBe(false);
  });

  it('prevDisabled at index 0; nextDisabled at last index', async () => {
    const { dialogService, comp } = setup();
    dialogService.open('NM-1', ['NM-1', 'NM-2']);
    await settle();
    const c = comp as unknown as {
      prevDisabled: () => boolean;
      nextDisabled: () => boolean;
    };
    expect(c.prevDisabled()).toBe(true);
    expect(c.nextDisabled()).toBe(false);

    dialogService.selectNext();
    await settle();
    expect(c.prevDisabled()).toBe(false);
    expect(c.nextDisabled()).toBe(true);
  });

  it('back visible when stack depth > 1; prev/next then hidden', async () => {
    const { dialogService, comp } = setup();
    dialogService.open('NM-1', ['NM-1', 'NM-2']);
    dialogService.selectReference('REF-A');
    await settle();
    const c = comp as unknown as {
      showNavigation: () => boolean;
      showBack: () => boolean;
    };
    expect(c.showBack()).toBe(true);
    expect(c.showNavigation()).toBe(false);
  });

  it('prev/next hidden when the root is not in the context (deep-link case)', async () => {
    const { dialogService, comp } = setup();
    dialogService.open('NM-ORPHAN', []);
    await settle();
    const c = comp as unknown as { showNavigation: () => boolean; showBack: () => boolean };
    expect(c.showNavigation()).toBe(false);
    expect(c.showBack()).toBe(false);
  });
});

describe('MessageDetailsDialog — showMap rules', () => {
  it('showMap is false when message has no geometry', async () => {
    const { dialogService, comp, flush } = setup({
      initialMessageId: 'NM-1',
      messageResponse: { ...baseMessage, parts: [] },
    });
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    flush();
    await settle();
    expect((comp as unknown as { showMap: () => boolean }).showMap()).toBe(false);
  });

  it('showMap is false when an attachment has display === "ABOVE"', async () => {
    const { dialogService, comp, flush } = setup({
      initialMessageId: 'NM-1',
      messageResponse: {
        ...baseMessage,
        parts: [{ geometry: { type: 'FeatureCollection', features: [] } }] as Message['parts'],
        attachments: [{ display: 'ABOVE' }] as Message['attachments'],
      },
    });
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    flush();
    await settle();
    expect((comp as unknown as { showMap: () => boolean }).showMap()).toBe(false);
  });

  it('showMap is true when geometry exists and no attachment-above claims the slot', async () => {
    const { dialogService, comp, flush } = setup({
      initialMessageId: 'NM-1',
      messageResponse: {
        ...baseMessage,
        parts: [{ geometry: { type: 'FeatureCollection', features: [] } }] as Message['parts'],
        attachments: [],
      },
    });
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    flush();
    await settle();
    expect((comp as unknown as { showMap: () => boolean }).showMap()).toBe(true);
  });
});

describe('MessageDetailsDialog — deferred map placeholder + error', () => {
  const withGeometry = {
    ...baseMessage,
    parts: [{ geometry: { type: 'FeatureCollection', features: [] } }] as Message['parts'],
    attachments: [] as Message['attachments'],
  };

  /**
   * The map box is the FIRST child of the drawer body's column, so if it only appeared once the
   * OpenLayers chunk resolved it would be spliced in above the message text and shove it down.
   * The placeholder reserves the identical box up front — but only when a map is actually coming.
   */
  it('reserves the map box while the chunk is still loading', async () => {
    const { dialogService, flush } = setup({
      initialMessageId: 'NM-1',
      messageResponse: withGeometry,
    });
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    flush();
    await settle();

    // Manual defer behaviour holds the block in its placeholder state, so the only .min-h-64
    // box in the document is the reserved one — the map itself has not rendered.
    expect(document.querySelectorAll('.min-h-64')).toHaveLength(1);
  });

  it('reserves NOTHING for a message that will never show a map', async () => {
    const { dialogService, flush } = setup({
      initialMessageId: 'NM-1',
      messageResponse: { ...baseMessage, parts: [] },
    });
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    flush();
    await settle();

    // Without the showMap() guard on @placeholder this would be 1, reserving 16rem of blank
    // space above the body of every geometry-less message.
    expect(document.querySelectorAll('.min-h-64')).toHaveLength(0);
  });

  it('explains itself when the chunk fails instead of leaving a permanently blank box', async () => {
    const { fixture, dialogService, flush } = setup({
      initialMessageId: 'NM-1',
      messageResponse: withGeometry,
    });
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    flush();
    await settle();

    const [mapBlock] = await fixture.getDeferBlocks();
    await mapBlock.render(DeferBlockState.Error);
    await settle();

    // Angular never retries a failed defer block, so without @error the placeholder would
    // simply stay forever with nothing telling the user why.
    const alert = document.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('common.mapLoadError');
  });
});

describe('MessageDetailsDialog — selection toggle', () => {
  it('toggles the CURRENT message (drilled, not root)', async () => {
    const { dialogService, selection, comp, flush } = setup({
      initialMessageId: 'NM-ROOT',
      messageResponse: { ...baseMessage, id: 'NM-DRILLED' },
    });
    dialogService.open('NM-ROOT', ['NM-ROOT']);
    dialogService.selectReference('NM-DRILLED');
    await settle();
    flush();
    await settle();

    // Service knows currentMessageId is drilled; component's resource loads NM-DRILLED.
    // Switch the response and let the resource refetch (the fake API returns the same fixture).
    const c = comp as unknown as { toggleSelectMessage: () => void };
    c.toggleSelectMessage();
    expect(selection.isSelected('NM-DRILLED')).toBe(true);
    expect(selection.isSelected('NM-ROOT')).toBe(false);

    c.toggleSelectMessage();
    expect(selection.isSelected('NM-DRILLED')).toBe(false);
  });

  it('no-op when no message is loaded yet', async () => {
    const { selection, comp } = setup();
    const c = comp as unknown as { toggleSelectMessage: () => void };
    c.toggleSelectMessage();
    expect(selection.selectedCount()).toBe(0);
  });

  // Regression: the star previously read isSelected against
  // `dialog.currentMessageId()` (the navigation key), which is the reference's
  // shortId after a drill — but the selection set is keyed by the backend
  // UUID. The result was a star that toggled the selection correctly but
  // never reflected as "selected" on the dialog after drilling via a
  // reference link.
  it('isSelected() tracks the loaded UUID even when the drill navigation key is a shortId', async () => {
    const { dialogService, comp, flush } = setup({
      initialMessageId: 'NM-ROOT',
      // The reference targets a shortId — but the backend returns a Message
      // with a different (UUID) `.id`. This mirrors real behaviour: references
      // carry shortIds, getMessage() returns the full message with its UUID.
      messageResponse: { ...baseMessage, id: 'uuid-of-NM-268-19', shortId: 'NM-268-19' },
    });
    dialogService.open('NM-ROOT', ['NM-ROOT']);
    dialogService.selectReference('NM-268-19');
    await settle();
    flush();
    await settle();

    const c = comp as unknown as { toggleSelectMessage: () => void; isSelected: () => boolean };
    expect(c.isSelected()).toBe(false);
    c.toggleSelectMessage();
    expect(c.isSelected()).toBe(true);
    c.toggleSelectMessage();
    expect(c.isSelected()).toBe(false);
  });
});

/** A message as the lookup serves it: the one description of the language it is written in. */
function served(id: string, lang: string, extra: Partial<Message> = {}): Message {
  return { ...baseMessage, id, descs: [{ lang, title: `Title ${id} ${lang}` }], ...extra };
}

function languageToggle(): HTMLElement | null {
  return document.querySelector<HTMLElement>('app-language-toggle');
}

function languageButton(lang: string): HTMLButtonElement {
  const button = document.querySelector<HTMLButtonElement>(
    `app-language-toggle button[data-lang="${lang}"]`,
  );
  if (!button) throw new Error(`No language button for ${lang}`);
  return button;
}

function renderedMessage(): HTMLElement | null {
  return document.querySelector<HTMLElement>('app-message-details-renderer');
}

function foreignFlag(): HTMLElement | null {
  return document.querySelector<HTMLElement>('app-message-details-renderer app-language-flag');
}

describe('MessageDetailsDialog — message language', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  it("asks for the message in the application's language while nobody chose another", async () => {
    const { dialogService, answer } = setup();
    dialogService.open('NM-1', ['NM-1', 'NM-2']);
    await settle();
    expect(answer(served('NM-1', 'en'))).toEqual([{ id: 'NM-1', lang: 'en' }]);
    await settle();

    const group = languageToggle()?.querySelector('[role="group"]');
    expect(group?.getAttribute('aria-label')).toBe('messages.dialog.language');
    expect(languageButton('en').getAttribute('aria-pressed')).toBe('true');
    expect(languageButton('da').getAttribute('aria-pressed')).toBe('false');
    // Each button carries its language's flag beside its code, as decoration, and no globe
    // stands in front of them.
    const flag = languageButton('da').querySelector('app-language-flag img');
    expect(flag?.getAttribute('src')).toBe('assets/img/flags/da.png');
    expect(flag?.getAttribute('alt')).toBe('');
    expect(languageButton('da').textContent?.replace(/\s+/g, ' ').trim()).toBe('DA Dansk');
    const footer = languageToggle()?.closest('[drawerFooter]');
    expect(footer?.querySelector('app-icon[name="lucideGlobe"]')).toBeNull();
  });

  it('follows the application when its language changes and nobody chose another', async () => {
    const { dialogService, answer, appLanguage } = setup();
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    answer(served('NM-1', 'en'));
    await settle();

    appLanguage.set('da');
    await settle();
    expect(answer(served('NM-1', 'da'))).toEqual([{ id: 'NM-1', lang: 'da' }]);
    await settle();
    expect(languageButton('da').getAttribute('aria-pressed')).toBe('true');
  });

  it("starts in the default message language when the application's is not a message language", async () => {
    const greenlandic: LanguageOption = { label: 'KL', value: 'kl', locale: 'kl' };
    const { dialogService, answer } = setup({
      appLanguage: 'en',
      messageLanguages: [DANISH, greenlandic],
    });
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    expect(answer(served('NM-1', 'da'))).toEqual([{ id: 'NM-1', lang: 'da' }]);
    await settle();
    expect(languageButton('da').getAttribute('aria-pressed')).toBe('true');
    // Served in the language asked for, so nothing marks it as another.
    expect(foreignFlag()).toBeNull();
    // A language the build ships no flag for shows its code alone, named once.
    expect(languageButton('da').querySelector('app-language-flag img')).not.toBeNull();
    expect(languageButton('kl').querySelector('app-language-flag img')).toBeNull();
    expect(languageButton('kl').textContent?.trim()).toBe('KL');
  });

  it('fetches the one message again in the language a button asks for', async () => {
    const { dialogService, answer, navigate } = setup();
    dialogService.open('NM-1', ['NM-1', 'NM-2']);
    await settle();
    answer(served('NM-1', 'en'));
    await settle();
    const navigations = navigate.mock.calls.length;

    languageButton('da').click();
    await settle();
    expect(answer(served('NM-1', 'da'))).toEqual([{ id: 'NM-1', lang: 'da' }]);
    await settle();

    expect(languageButton('da').getAttribute('aria-pressed')).toBe('true');
    expect(languageButton('da').classList).toContain('is-active');
    expect(languageButton('en').getAttribute('aria-pressed')).toBe('false');
    expect(renderedMessage()?.textContent).toContain('Title NM-1 da');
    // The choice is the drawer's own: it is not written to the address.
    expect(navigate.mock.calls.length).toBe(navigations);
  });

  it('asks nothing again for the language already shown', async () => {
    const { dialogService, answer } = setup();
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    answer(served('NM-1', 'en'));
    await settle();

    languageButton('en').click();
    await settle();
    expect(answer(served('NM-1', 'en'))).toEqual([]);
  });

  it('keeps the choice across next, previous and a reference drill-down', async () => {
    const { dialogService, answer } = setup();
    dialogService.open('NM-1', ['NM-1', 'NM-2']);
    await settle();
    answer(served('NM-1', 'en'));
    await settle();
    languageButton('da').click();
    await settle();
    answer(served('NM-1', 'da'));
    await settle();

    dialogService.selectNext();
    await settle();
    expect(answer(served('NM-2', 'da'))).toEqual([{ id: 'NM-2', lang: 'da' }]);
    await settle();
    expect(languageButton('da').getAttribute('aria-pressed')).toBe('true');

    dialogService.selectReference('REF-A');
    await settle();
    expect(answer(served('REF-A', 'da'))).toEqual([{ id: 'REF-A', lang: 'da' }]);
    await settle();

    dialogService.back();
    await settle();
    expect(answer(served('NM-2', 'da'))).toEqual([{ id: 'NM-2', lang: 'da' }]);
    await settle();

    dialogService.selectPrev();
    await settle();
    expect(answer(served('NM-1', 'da'))).toEqual([{ id: 'NM-1', lang: 'da' }]);
  });

  it("goes back to the application's language when the panel closes", async () => {
    const { dialogService, answer } = setup();
    dialogService.open('NM-1', ['NM-1', 'NM-2']);
    await settle();
    answer(served('NM-1', 'en'));
    await settle();
    languageButton('da').click();
    await settle();
    answer(served('NM-1', 'da'));
    await settle();

    dialogService.close();
    await settle();
    // Closing asks for nothing: the reset must not fetch a message nobody is looking at.
    expect(answer(null)).toEqual([]);

    dialogService.open('NM-2', ['NM-1', 'NM-2']);
    await settle();
    expect(answer(served('NM-2', 'en'))).toEqual([{ id: 'NM-2', lang: 'en' }]);
    await settle();
    expect(languageButton('en').getAttribute('aria-pressed')).toBe('true');
  });

  // The tag manager borrows the screen: the panel steps aside and comes back where it was. To the
  // reader it never closed, so the language chosen in it comes back with the message.
  it('keeps the choice when the tag manager steps in and out', async () => {
    const { dialogService, answer } = setup();
    const tagsManager = TestBed.inject(MessageTagsDialogService);
    dialogService.open('NM-1', ['NM-1', 'NM-2']);
    await settle();
    answer(served('NM-1', 'en'));
    await settle();
    languageButton('da').click();
    await settle();
    answer(served('NM-1', 'da'));
    await settle();

    tagsManager.visible.set(true);
    await settle();
    expect(dialogService.isOpen()).toBe(false);

    tagsManager.visible.set(false);
    await settle();
    expect(dialogService.isOpen()).toBe(true);
    expect(answer(served('NM-1', 'da'))).toEqual([{ id: 'NM-1', lang: 'da' }]);
    await settle();
    expect(languageButton('da').getAttribute('aria-pressed')).toBe('true');
  });

  it('offers no choice where the deployment has one message language', async () => {
    const { dialogService, answer } = setup({ messageLanguages: [ENGLISH] });
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    expect(answer(served('NM-1', 'en'))).toEqual([{ id: 'NM-1', lang: 'en' }]);
    await settle();

    expect(renderedMessage()).not.toBeNull();
    expect(languageToggle()).toBeNull();
  });

  it('names the language the message is written in on the rendered message', async () => {
    const { dialogService, answer } = setup();
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    answer(served('NM-1', 'en'));
    await settle();
    expect(renderedMessage()?.getAttribute('lang')).toBe('en');

    languageButton('da').click();
    await settle();
    answer(served('NM-1', 'da'));
    await settle();
    expect(renderedMessage()?.getAttribute('lang')).toBe('da');
  });

  it('marks a message that has no version in the chosen language, and names the one served', async () => {
    const { dialogService, answer } = setup();
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    answer(served('NM-1', 'en'));
    await settle();
    expect(foreignFlag()).toBeNull();

    languageButton('da').click();
    await settle();
    // Still the English answer on screen while the Danish one is fetched: nothing to mark yet.
    expect(foreignFlag()).toBeNull();
    // The message has no Danish version, so the lookup serves the English one again.
    answer(served('NM-1', 'en'));
    await settle();

    const flag = foreignFlag();
    expect(flag).not.toBeNull();
    expect(flag?.classList).toContain('opacity-60');
    expect(flag?.querySelector('img')?.getAttribute('src')).toBe('assets/img/flags/en.png');
    expect(flag?.querySelector('img')?.getAttribute('alt')).toBe('English');
    // The attribute is the language served, not the button pressed.
    expect(renderedMessage()?.getAttribute('lang')).toBe('en');
    expect(languageButton('da').getAttribute('aria-pressed')).toBe('true');

    languageButton('en').click();
    await settle();
    answer(served('NM-1', 'en'));
    await settle();
    expect(foreignFlag()).toBeNull();
  });

  it('leaves the language attribute off a message that carries no description', async () => {
    const { dialogService, answer } = setup();
    dialogService.open('NM-1', ['NM-1']);
    await settle();
    answer({ ...baseMessage, id: 'NM-1' });
    await settle();
    expect(renderedMessage()).not.toBeNull();
    expect(renderedMessage()?.hasAttribute('lang')).toBe(false);
    expect(foreignFlag()).toBeNull();
  });
});

describe('MessageDetailsDialog — the map across a change of language', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  /** A message with one named position, as the lookup serves it whatever language is asked. */
  function positioned(id: string, lang: string, lonLat: [number, number]): Message {
    return served(id, lang, {
      mainType: 'NW',
      parts: [
        {
          geometry: {
            type: 'FeatureCollection',
            features: [
              {
                type: 'Feature',
                geometry: { type: 'Point', coordinates: lonLat },
                properties: { 'name:0:da': `kyst ${id}`, 'name:0:en': `coast ${id}` },
              },
            ],
          },
        },
      ] as Message['parts'],
    });
  }

  /** Opens NM-1 in English with its map drawn, and hands back what the map holds. */
  async function openWithMap() {
    const s = setup();
    s.dialogService.open('NM-1', ['NM-1', 'NM-2']);
    await settle();
    s.answer(positioned('NM-1', 'en', [10, 56]));
    await settle();
    const [mapBlock] = await s.fixture.getDeferBlocks();
    await mapBlock.render(DeferBlockState.Complete);
    await settle();

    const shell = s.fixture.debugElement.injector.get(MapShellService);
    const map = shell.map();
    if (!map) throw new Error('The map was not created');
    const vectorLayer = (name: string) =>
      shell.layers().find((layer) => layer.get('name') === name) as VectorLayer;
    const drawn = (): Feature[] => vectorLayer('MessageDetails').getSource()?.getFeatures() ?? [];
    const positionNames = (): (string | undefined)[] =>
      (vectorLayer('messages.map.layers.labels').getSource()?.getFeatures() ?? []).map(
        (feature: Feature) => {
          const styles = feature.get('labelStyle') as Style[];
          return styles[1]?.getText()?.getText() as string | undefined;
        },
      );
    return { ...s, fit: vi.spyOn(map.getView(), 'fit'), drawn, positionNames };
  }

  it('neither redraws the geometry nor fits the view again, and renames the positions', async () => {
    const { answer, fit, drawn, positionNames } = await openWithMap();
    const before = drawn();
    expect(before).toHaveLength(1);
    expect(positionNames()).toEqual(['coast NM-1']);

    languageButton('da').click();
    await settle();
    // The names are in the geometry already, so they follow the button without waiting.
    expect(positionNames()).toEqual(['kyst NM-1']);
    // A new object for the same message, as every lookup returns.
    expect(answer(positioned('NM-1', 'da', [10, 56]))).toEqual([{ id: 'NM-1', lang: 'da' }]);
    await settle();

    expect(renderedMessage()?.textContent).toContain('Title NM-1 da');
    expect(fit).not.toHaveBeenCalled();
    expect(drawn()).toHaveLength(1);
    expect(drawn()[0]).toBe(before[0]);
    expect(positionNames()).toEqual(['kyst NM-1']);
  });

  it('still redraws and fits the view for another message', async () => {
    const { dialogService, answer, fit, drawn, positionNames } = await openWithMap();
    const before = drawn();
    languageButton('da').click();
    await settle();
    answer(positioned('NM-1', 'da', [10, 56]));
    await settle();
    expect(fit).not.toHaveBeenCalled();

    dialogService.selectNext();
    await settle();
    expect(answer(positioned('NM-2', 'da', [12, 57]))).toEqual([{ id: 'NM-2', lang: 'da' }]);
    await settle();

    expect(fit).toHaveBeenCalled();
    expect(drawn()).toHaveLength(1);
    expect(drawn()[0]).not.toBe(before[0]);
    expect(positionNames()).toEqual(['kyst NM-2']);
  });
});
