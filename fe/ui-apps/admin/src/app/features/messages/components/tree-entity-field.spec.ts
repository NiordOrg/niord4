import { signal, type Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { of, Subject, throwError, type Observable } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { LanguageService } from '../../../core/main-shell/services/language.service';
import { NotificationService } from '../../../core/notifications/notification.service';
import { TreePicker } from '../../../shared/components/tree-picker/tree-picker';
import { provideNiordIcons } from '../../../shared/icons/niord-icons';
import { provideTestTransloco } from '../../../shared/testing/transloco-testing';
import type { CategoryRef } from '../models/messages-filter-params.model';
import { AreasApiService } from '../services/api/areas-api.service';
import { CategoriesApiService } from '../services/api/categories-api.service';
import { AreasField } from './areas-field/areas-field';
import { CategoriesField } from './categories-field/categories-field';

/** An area and a category are the same to the field: an id, its names and its children. */
type Ref = CategoryRef;

const ref = (id: number, children: Ref[] = []): Ref => ({
  id,
  descs: [{ lang: 'en', name: `Entry ${id}` }],
  children,
});

const fields: readonly { name: string; field: Type<CategoriesField | AreasField> }[] = [
  { name: 'CategoriesField', field: CategoriesField },
  { name: 'AreasField', field: AreasField },
];

describe.each(fields)('$name: the tree behind the magnifier', ({ field }) => {
  function setup(
    getRoots: (options?: { domainId?: string }) => Observable<readonly Ref[]>,
    value: readonly Ref[] = [],
  ) {
    const roots = vi.fn(getRoots);
    const api = { search: () => of([]), getByIds: () => of([]), getRoots: roots };
    const error = vi.fn();
    const language = signal('en');
    TestBed.configureTestingModule({
      providers: [
        provideTestTransloco(),
        provideNiordIcons(),
        { provide: CategoriesApiService, useValue: api },
        { provide: AreasApiService, useValue: api },
        { provide: LanguageService, useValue: { selectedLanguage: language } },
        { provide: NotificationService, useValue: { error } },
      ],
    });
    const fixture = TestBed.createComponent(field);
    fixture.componentRef.setInput('domainId', 'niord-nw');
    fixture.componentRef.setInput('value', value);
    fixture.detectChanges();
    const picker = fixture.debugElement.query(By.directive(TreePicker))
      .componentInstance as TreePicker<Ref>;
    const magnifier = fixture.nativeElement.querySelector('button.icon-button') as HTMLElement;
    const open = () => {
      magnifier.click();
      fixture.detectChanges();
    };
    const ids = () => fixture.componentInstance.value().map((item) => item.id);
    const shown = () => picker.entities().map((item) => item.id);
    const isOpen = () => document.querySelector('.picker-panel') !== null;
    return { fixture, roots, picker, open, ids, shown, isOpen, error, language };
  }

  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  it('names a chosen entry in the language of the page, else by the first name it has', () => {
    const both: Ref = {
      id: 1,
      descs: [
        { lang: 'en', name: 'Light unlit' },
        { lang: 'da', name: 'Fyr slukket' },
      ],
    };
    const { fixture, language } = setup(() => of([]), [both, ref(2)]);
    const chips = () => (fixture.nativeElement as HTMLElement).textContent;
    expect(chips()).toContain('Light unlit');

    language.set('da');
    fixture.detectChanges();
    expect(chips()).toContain('Fyr slukket');
    expect(chips()).not.toContain('Light unlit');
    expect(chips()).toContain('Entry 2');
  });

  it('asks for the tree of the domain the search asks for', () => {
    const { roots, open } = setup(() => of([ref(1)]));
    open();
    expect(roots).toHaveBeenCalledExactlyOnceWith({ domainId: 'niord-nw' });
  });

  it('asks for the whole tree when no domain is set', () => {
    const { fixture, roots, open } = setup(() => of([ref(1)]));
    fixture.componentRef.setInput('domainId', null);
    fixture.detectChanges();
    open();
    expect(roots).toHaveBeenCalledExactlyOnceWith({ domainId: undefined });
  });

  it('reads the tree again when the domain changes, and never before it was opened', () => {
    const { fixture, roots, open, shown } = setup((options) =>
      of(options?.domainId === 'niord-nm' ? [ref(2)] : [ref(1)]),
    );
    fixture.componentRef.setInput('domainId', 'niord-gl');
    fixture.detectChanges();
    expect(roots).not.toHaveBeenCalled();

    open();
    expect(shown()).toEqual([1]);
    fixture.componentRef.setInput('domainId', 'niord-nm');
    fixture.detectChanges();
    expect(roots).toHaveBeenLastCalledWith({ domainId: 'niord-nm' });
    expect(shown()).toEqual([2]);
  });

  it('reads the tree again when the language changes', () => {
    const { fixture, roots, open, language } = setup(() => of([ref(1)]));
    open();
    language.set('da');
    fixture.detectChanges();
    expect(roots).toHaveBeenCalledTimes(2);
  });

  it('shows the tree of the last domain, whichever answer comes last', () => {
    const answers = new Map<string | undefined, Subject<readonly Ref[]>>();
    const { fixture, open, shown, isOpen } = setup((options) => {
      const answer = new Subject<readonly Ref[]>();
      answers.set(options?.domainId, answer);
      return answer;
    });
    open();
    fixture.componentRef.setInput('domainId', 'niord-nm');
    fixture.detectChanges();
    answers.get('niord-nm')?.next([ref(2)]);
    answers.get('niord-nw')?.next([ref(1)]);
    fixture.detectChanges();
    expect(shown()).toEqual([2]);
    expect(isOpen()).toBe(true); // the click that asked for the first tree still opens the picker
  });

  it('a failed read says so, and the next click reads again', () => {
    let calls = 0;
    const { open, error, isOpen, roots } = setup(() =>
      calls++ === 0 ? throwError(() => new Error('offline')) : of([ref(1)]),
    );
    open();
    expect(error).toHaveBeenCalledExactlyOnceWith('common.fetchError');
    expect(isOpen()).toBe(false);
    open();
    expect(roots).toHaveBeenCalledTimes(2);
    expect(isOpen()).toBe(true);
  });

  it('does not offer the tree of the domain before when the read for the new one failed', () => {
    let calls = 0;
    const { fixture, open, roots } = setup(() =>
      calls++ === 1 ? throwError(() => new Error('offline')) : of([ref(1)]),
    );
    open();
    fixture.componentRef.setInput('domainId', 'niord-nm');
    fixture.detectChanges();
    expect(roots).toHaveBeenCalledTimes(2);
    open();
    expect(roots).toHaveBeenCalledTimes(3);
  });

  it('keeps a chosen entry the tree does not hold, in its place, when another is ticked', () => {
    const saved = ref(99);
    const { picker, open, ids } = setup(() => of([ref(1, [ref(2)]), ref(3)]), [saved, ref(1)]);
    open();
    // What the picker answers to a tick of 3: every chosen entry it holds, in the tree's order.
    picker.selectionChange.emit([ref(1), ref(3)]);
    expect(ids()).toEqual([99, 1, 3]);
  });

  it("keeps it too when the tree's own Clear empties what the tree holds", () => {
    const { picker, open, ids } = setup(() => of([ref(1, [ref(2)])]), [ref(2), ref(99)]);
    open();
    picker.selectionChange.emit([]);
    expect(ids()).toEqual([99]);
  });
});
