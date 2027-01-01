import { WritableSignal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { TranslocoService } from '@jsverse/transloco';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { type Observable, of, Subject } from 'rxjs';

import en from '../../../../../../../languages/en/i18n/admin/en.json';
import { SingleTagField } from './single-tag-field';
import { MESSAGE_TAGS_DATA_SOURCE } from '../message-tags-field/message-tags-data.token';
import type { MessageTagsSearchParams } from '../message-tags-field/message-tags-data.token';
import { provideFakeAuthFacade } from '../../testing/fake-auth';
import { provideTestTransloco } from '../../testing/transloco-testing';
import type { MessageTag, MessageTagType } from '../../models/message-tag.model';

function mkTag(tagId: string, name: string, type: MessageTagType = 'PRIVATE'): MessageTag {
  return { tagId, name, type, messageCount: 0, locked: false };
}

interface SetupOptions {
  readonly resolveResult?: readonly MessageTag[];
  readonly searchResult?: readonly MessageTag[];
}

function setup(opts: SetupOptions = {}) {
  const search = vi.fn(() => of(opts.searchResult ?? []));
  const searchScoped = vi.fn(() => of(opts.searchResult ?? []));
  const resolveByIds = vi.fn<(ids: readonly string[]) => Observable<readonly MessageTag[]>>(() =>
    of(opts.resolveResult ?? []),
  );

  TestBed.configureTestingModule({
    providers: [
      provideFakeAuthFacade({ isAuthenticated: true }),
      provideTestTransloco(),
      { provide: MESSAGE_TAGS_DATA_SOURCE, useValue: { search, searchScoped, resolveByIds } },
    ],
  });

  const fixture = TestBed.createComponent(SingleTagField);
  fixture.detectChanges();
  const comp = fixture.componentInstance;

  return { fixture, comp, search, searchScoped, resolveByIds };
}

// Protected/private members reached through a cast (same pattern as siblings).
interface Internals {
  choose: (tag: MessageTag) => void;
  clear: () => void;
  isSelected: (tag: MessageTag) => boolean;
  selected: WritableSignal<MessageTag | null>;
  selectedScopes: WritableSignal<readonly MessageTagType[]>;
  search: WritableSignal<string>;
  openTick: WritableSignal<number>;
}

function internals(comp: SingleTagField): Internals {
  return comp as unknown as Internals;
}

describe('SingleTagField', () => {
  it('an external tagId resolves via resolveByIds and sets the selected tag', () => {
    const tag = mkTag('t1', 'Tag 1');
    const { fixture, comp, resolveByIds } = setup({ resolveResult: [tag] });

    comp.value.set('t1');
    fixture.detectChanges();

    expect(resolveByIds).toHaveBeenCalledWith(['t1']);
    expect(internals(comp).selected()).toEqual(tag);
  });

  it('an external null value clears the selection without calling resolveByIds', () => {
    const tag = mkTag('t1', 'Tag 1');
    const { fixture, comp, resolveByIds } = setup({ resolveResult: [tag] });
    comp.value.set('t1');
    fixture.detectChanges();
    resolveByIds.mockClear();

    comp.value.set(null);
    fixture.detectChanges();

    expect(resolveByIds).not.toHaveBeenCalled();
    expect(internals(comp).selected()).toBeNull();
  });

  it('an unresolvable id leaves the selection null', () => {
    const { fixture, comp } = setup({ resolveResult: [] });

    comp.value.set('missing');
    fixture.detectChanges();

    expect(internals(comp).selected()).toBeNull();
  });

  it('choose selects the tag and emits its tagId via valueChange', () => {
    const tag = mkTag('t1', 'Tag 1');
    const { comp } = setup();
    const changes: (string | null)[] = [];
    comp.value.subscribe((v) => changes.push(v));

    internals(comp).choose(tag);

    expect(internals(comp).selected()).toEqual(tag);
    expect(changes).toEqual(['t1']);
  });

  it('clear resets the selection and emits null', () => {
    const tag = mkTag('t1', 'Tag 1');
    const { comp } = setup();
    internals(comp).choose(tag);
    const changes: (string | null)[] = [];
    comp.value.subscribe((v) => changes.push(v));

    internals(comp).clear();

    expect(internals(comp).selected()).toBeNull();
    expect(changes).toEqual([null]);
  });

  it('isSelected reflects the currently selected tag', () => {
    const tag = mkTag('t1', 'Tag 1');
    const other = mkTag('t2', 'Tag 2');
    const { comp } = setup();

    expect(internals(comp).isSelected(tag)).toBe(false);

    internals(comp).selected.set(tag);
    expect(internals(comp).isSelected(tag)).toBe(true);
    expect(internals(comp).isSelected(other)).toBe(false);
  });

  describe('tagsResource searchScoped params', () => {
    beforeEach(() => {
      vi.useFakeTimers();
    });

    afterEach(() => {
      vi.useRealTimers();
    });

    it('passes name=undefined for an empty search once the picker has been opened', async () => {
      const { fixture, comp, searchScoped } = setup();

      // Simulate openPicker(): reset filters and bump the tick so the resource fetches.
      internals(comp).selectedScopes.set([]);
      internals(comp).search.set('');
      internals(comp).openTick.update((n) => n + 1);

      // The resource reacts in an effect; flush it and the timer(0) for empty search.
      fixture.detectChanges();
      await vi.advanceTimersByTimeAsync(0);

      expect(searchScoped).toHaveBeenCalledWith({ name: undefined, types: [] });
    });

    it('forwards the trimmed search term and selected scopes after the debounce', async () => {
      const { fixture, comp, searchScoped } = setup();

      internals(comp).selectedScopes.set(['DOMAIN']);
      internals(comp).search.set('  buoy  ');
      internals(comp).openTick.update((n) => n + 1);

      fixture.detectChanges();
      await vi.advanceTimersByTimeAsync(250);

      expect(searchScoped).toHaveBeenCalledWith({
        name: 'buoy',
        types: ['DOMAIN'],
      } satisfies MessageTagsSearchParams);
    });
  });

  describe('more tags than one answer holds', () => {
    const notice = () => document.querySelector('[data-testid="tags-truncated"]');

    async function openWith(count: number, english = false) {
      const searchResult = Array.from({ length: count }, (_, i) => mkTag(`t${i}`, `Tag ${i}`));
      const { fixture } = setup({ searchResult });
      if (english) {
        TestBed.inject(TranslocoService).setTranslation(en, 'en');
      }
      (fixture.nativeElement as HTMLElement).querySelector('button')!.click();
      await vi.waitFor(() => {
        fixture.detectChanges();
        expect(document.querySelectorAll('li button').length).toBe(count);
      });
    }

    it('says so when the list is cut', async () => {
      await openWith(1000, true);
      expect(notice()?.textContent).toContain('Only the first 1,000 tags are listed;');
    });

    it('says nothing when the list is whole', async () => {
      await openWith(120);
      expect(notice()).toBeNull();
    });
  });

  describe('a public tag of another domain', () => {
    const own = mkTag('own', 'Own', 'PUBLIC');
    const other: MessageTag = { ...mkTag('other', 'Other', 'PUBLIC'), otherDomain: true };

    async function rows(changesTag: boolean, searchResult: readonly MessageTag[], count: number) {
      const { fixture } = setup({ searchResult });
      fixture.componentRef.setInput('changesTag', changesTag);
      (fixture.nativeElement as HTMLElement).querySelector('button')!.click();
      await vi.waitFor(() => {
        fixture.detectChanges();
        expect(document.querySelectorAll('li button').length).toBe(count);
      });
      return [...document.querySelectorAll('li button')].map((row) => row.textContent);
    }

    it('is offered where the tag is only read', async () => {
      expect((await rows(false, [own, other], 2))[1]).toContain('Other');
    });

    it('is not offered where messages are added to the tag', async () => {
      expect((await rows(true, [own, other], 1))[0]).toContain('Own');
    });

    it('still counts towards an answer that may have been cut', async () => {
      await rows(true, [...Array.from({ length: 999 }, () => other), own], 1);
      expect(document.querySelector('[data-testid="tags-truncated"]')).not.toBeNull();
    });
  });

  it('shows the tag of the value set last, whichever answer comes last', () => {
    const { fixture, comp, resolveByIds } = setup();
    const answers = [new Subject<readonly MessageTag[]>(), new Subject<readonly MessageTag[]>()];
    resolveByIds.mockReturnValueOnce(answers[0]).mockReturnValueOnce(answers[1]);
    comp.value.set('t1');
    fixture.detectChanges();
    comp.value.set('t2');
    fixture.detectChanges();

    answers[1].next([mkTag('t2', 'Tag 2')]);
    answers[0].next([mkTag('t1', 'Tag 1')]);
    expect(internals(comp).selected()?.tagId).toBe('t2');
  });
});
