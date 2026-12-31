import { signal, type Type } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
  type TestRequest,
} from '@angular/common/http/testing';
import { TestBed, type ComponentFixture } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../core/config/app-config.token';
import { DomainFacade } from '../../core/domain/facades/domain.facade';
import { TAG_SELECTION_STORE } from '../../core/domain/services/tag-selection-store.token';
import { LanguageService } from '../../core/main-shell/services/language.service';
import { NotificationService } from '../../core/notifications/notification.service';
import type { MessageTag } from '../../shared/models/message-tag.model';
import { ConfirmService } from '../../shared/services/confirm.service';
import { provideFakeAuthFacade } from '../../shared/testing/fake-auth';
import { provideTestTransloco } from '../../shared/testing/transloco-testing';
import { TagPicker } from './components/tag-picker/tag-picker';
import { MessageTagsDialog } from './dialogs/message-tags-dialog/message-tags-dialog';
import { MessageDetailsMenu } from './message-details-menu/message-details-menu';
import type { Message } from './models/message.model';
import { LastTagSelectionService } from './services/last-tag-selection.service';
import { MessageListFacade } from './services/message-list.facade';
import { MessageSelectionService } from './services/message-selection.service';
import { MessageTagActionsService } from './services/message-tag-actions.service';
import { MessagesFilterFacade } from './services/messages-filter.facade';
import { MessagesShellFacade } from './services/messages-shell.facade';

/**
 * What the message list does when a tag changes, with the real list, filter and tag services: only
 * the backend is a stand-in. The tag surfaces' own specs cover their own behaviour.
 */
function mkTag(tagId: string): MessageTag {
  return { tagId, name: `Tag ${tagId}`, type: 'PRIVATE', messageCount: 2, locked: false };
}

const FILTERED = mkTag('filtered');
const SECOND = mkTag('second');
const OTHER = mkTag('other');

interface Tools {
  readonly list: MessageListFacade;
  readonly filter: MessagesFilterFacade;
  readonly requiresSearch: ReturnType<typeof signal<boolean>>;
  /** The searches the list has asked for and got no answer to yet. */
  searches(): TestRequest[];
  /** Answers the one write the change sent. */
  answerWrite(path: string): void;
}

/** A list on screen, filtered by the given tags and already read. */
function setup(tags: readonly MessageTag[]): Tools {
  const requiresSearch = signal(true);
  const lastTag = {
    getLastSelection: () => signal<MessageTag | undefined>(OTHER),
    saveLastSelection: vi.fn(),
    clearLastSelection: vi.fn(),
  };
  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      provideHttpClient(),
      provideHttpClientTesting(),
      provideFakeAuthFacade({ isAuthenticated: true, editor: true }),
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      {
        provide: DomainFacade,
        useValue: {
          searchPublicMessages: signal(false),
          defaultSortBy: signal('AREA'),
          defaultSortOrder: signal('ASC'),
          setSearchDomain: vi.fn(),
          resolveById: () => undefined,
          canEditMessageSeries: () => signal(true),
          domainMessageSeriesIds: signal(['s1']),
        },
      },
      {
        provide: MessagesShellFacade,
        useValue: { requiresSearch, isMap: signal(false), maxPageSize: signal(200) },
      },
      {
        provide: LanguageService,
        useValue: { selectedLanguage: signal('en'), modelLanguages: [{ value: 'en' }] },
      },
      {
        provide: MessageSelectionService,
        useValue: { refreshSnapshotsFromSearchResults: vi.fn() },
      },
      {
        provide: NotificationService,
        useValue: { success: vi.fn(), error: vi.fn(), notify: vi.fn() },
      },
      { provide: TAG_SELECTION_STORE, useValue: lastTag },
      { provide: LastTagSelectionService, useValue: lastTag },
      MessageTagActionsService,
    ],
  });
  const http = TestBed.inject(HttpTestingController);
  const filter = TestBed.inject(MessagesFilterFacade);
  const list = TestBed.inject(MessageListFacade);
  if (tags.length > 0) {
    filter.setEnabled('tag', true);
    filter.setSliceValue('tag', { tags });
  }
  const searches = (): TestRequest[] => {
    passTime();
    return http.match((r) => r.url === '/rest/messages/search').filter((req) => !req.cancelled);
  };
  const [first] = searches();
  first.flush({ data: [{ id: 'm1' }, { id: 'm2' }], total: 2 });
  return {
    list,
    filter,
    requiresSearch,
    searches,
    answerWrite: (path) => {
      http.expectOne((r) => r.method !== 'GET' && r.url === `/rest/tags/tag/${path}`).flush(null);
    },
  };
}

/** Past the list's debounce, with the effects run on both sides of it. */
function passTime(): void {
  TestBed.tick();
  vi.advanceTimersByTime(150);
  TestBed.tick();
}

function render<T>(component: Type<T>, inputs: Record<string, unknown> = {}): ComponentFixture<T> {
  const fixture = TestBed.createComponent(component);
  for (const [name, value] of Object.entries(inputs)) fixture.componentRef.setInput(name, value);
  fixture.autoDetectChanges();
  return fixture;
}

/** Opens a picker for message m1, which is in the given tags. */
function openPicker(inTags: readonly MessageTag[]) {
  const fixture = render(TagPicker, { mode: 'add' });
  const anchor = document.createElement('button');
  fixture.nativeElement.appendChild(anchor);
  fixture.componentInstance.open(anchor, { messageIds: ['m1'] });
  TestBed.inject(HttpTestingController)
    .expectOne((r) => r.url === '/rest/tags/message/m1')
    .flush(inTags);
  const picker = fixture.componentInstance as unknown as {
    onToggle(tag: MessageTag): void;
    close(): void;
  };
  return { fixture, picker };
}

describe('the message list after a change to a tag', () => {
  beforeEach(() => void vi.useFakeTimers());
  afterEach(() => void vi.useRealTimers());

  describe('in the tag picker', () => {
    it('reads the list again when the picker closes, not under the open picker', () => {
      const tools = setup([FILTERED]);
      const { picker } = openPicker([FILTERED]);

      picker.onToggle(FILTERED);
      tools.answerWrite('filtered/remove-messages');
      expect(tools.searches()).toHaveLength(0);

      picker.close();
      const [search] = tools.searches();
      expect(search.request.params.getAll('tag')).toEqual(['filtered']);
      search.flush({ data: [{ id: 'm2' }], total: 1 });
      expect(tools.list.messages().map((m) => m.id)).toEqual(['m2']);
      expect(tools.list.total()).toBe(1);
    });

    it('waits for a change still on its way when the picker closes, and reads once', () => {
      const tools = setup([FILTERED, SECOND]);
      const { picker } = openPicker([FILTERED, SECOND]);

      picker.onToggle(FILTERED);
      picker.onToggle(SECOND);
      tools.answerWrite('filtered/remove-messages');
      picker.close();
      expect(tools.searches()).toHaveLength(0);

      tools.answerWrite('second/remove-messages');
      expect(tools.searches()).toHaveLength(1);
    });

    it('reads the list again when the picker is taken off the page while open', () => {
      const tools = setup([FILTERED]);
      const { fixture, picker } = openPicker([FILTERED]);

      picker.onToggle(FILTERED);
      tools.answerWrite('filtered/remove-messages');
      fixture.destroy();
      expect(tools.searches()).toHaveLength(1);
    });

    it('leaves the list alone for a tag that is not in the filter, and for a refused change', () => {
      const tools = setup([FILTERED]);
      const { picker } = openPicker([FILTERED]);

      picker.onToggle(OTHER);
      tools.answerWrite('other/add-messages');
      picker.onToggle(FILTERED);
      TestBed.inject(HttpTestingController)
        .expectOne((r) => r.url === '/rest/tags/tag/filtered/remove-messages')
        .flush('no', { status: 403, statusText: 'Forbidden' });
      picker.close();
      expect(tools.searches()).toHaveLength(0);
    });

    it('asks for no list where none is shown, as in the editor', () => {
      const tools = setup([FILTERED]);
      tools.requiresSearch.set(false);
      const { picker } = openPicker([FILTERED]);

      picker.onToggle(FILTERED);
      tools.answerWrite('filtered/remove-messages');
      picker.close();
      expect(tools.searches()).toHaveLength(0);
    });
  });

  describe("in a message's own menu", () => {
    function openMenu(inTags: readonly MessageTag[]) {
      const fixture = render(MessageDetailsMenu, {
        messageId: 'm1',
        message: { id: 'm1', shortId: 'NW-1' } as Message,
      });
      const menu = fixture.componentInstance as unknown as {
        onOpened(): void;
        items: MessageDetailsMenu['items'];
      };
      menu.onOpened();
      TestBed.tick();
      TestBed.inject(HttpTestingController)
        .expectOne((r) => r.url === '/rest/tags/message/m1')
        .flush(inTags);
      return menu;
    }

    it('"Remove from" reads the list again at once', async () => {
      const tools = setup([FILTERED]);
      const menu = openMenu([FILTERED]);
      await Promise.resolve();
      TestBed.tick();

      const remove = menu.items().find((i) => i.label === 'menu.action.tag.remove_named');
      remove?.items?.[0].command?.({} as never);
      tools.answerWrite('filtered/remove-messages');
      expect(tools.searches()).toHaveLength(1);
    });

    it('"Add to" the last tag reads the list again when that tag is filtered', async () => {
      const tools = setup([OTHER]);
      const menu = openMenu([]);
      await Promise.resolve();
      TestBed.tick();

      menu
        .items()
        .find((i) => i.label === 'menu.action.tag.add_named')
        ?.command?.({} as never);
      tools.answerWrite('other/add-messages');
      expect(tools.searches()).toHaveLength(1);
    });
  });

  describe('in the tag manager', () => {
    function manager() {
      const fixture = render(MessageTagsDialog);
      const confirm = fixture.debugElement.injector.get(ConfirmService);
      vi.spyOn(confirm, 'confirmDestructive').mockImplementation((o) => void o.accept?.());
      return fixture.componentInstance as unknown as {
        clearTagMessages(tag: MessageTag): void;
        deleteTag(tag: MessageTag): void;
      };
    }

    it('emptying a filtered tag reads the list again', () => {
      const tools = setup([FILTERED]);
      manager().clearTagMessages(FILTERED);
      tools.answerWrite('filtered/messages');
      expect(tools.searches()).toHaveLength(1);
    });

    it('deleting a filtered tag takes it out of the filter, and the list follows the filter', () => {
      const tools = setup([FILTERED, SECOND]);
      manager().deleteTag(FILTERED);
      tools.answerWrite('filtered');

      expect(tools.filter.slice('tag')().tags).toEqual([SECOND]);
      const searches = tools.searches();
      expect(searches).toHaveLength(1);
      expect(searches[0].request.params.getAll('tag')).toEqual(['second']);
    });

    it('deleting a tag that is not filtered leaves the filter and the list alone', () => {
      const tools = setup([FILTERED]);
      const before = tools.filter.slice('tag')();
      manager().deleteTag(OTHER);
      tools.answerWrite('other');

      expect(tools.filter.slice('tag')()).toBe(before);
      expect(tools.searches()).toHaveLength(0);
    });
  });
});
