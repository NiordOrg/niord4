import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { TranslocoService } from '@jsverse/transloco';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import type { MessagePart as MessagePartModel } from '../../models/message.model';
import { MessageDescriptionService } from '../../services/message-description.service';
import { MessagePart } from './message-part';

/** Reports by hand: jsdom has no ResizeObserver, and it lays nothing out to measure. */
class FakeResizeObserver {
  static report: () => void = () => undefined;
  constructor(callback: ResizeObserverCallback) {
    FakeResizeObserver.report = () => callback([], this as unknown as ResizeObserver);
  }
  observe = (): void => undefined;
  disconnect = (): void => undefined;
}

@Component({
  imports: [MessagePart],
  template: `<app-message-part [part]="part()" [excerpt]="excerpt()" />`,
})
class Host {
  readonly part = signal<MessagePartModel>({
    type: 'POSITIONS',
    descs: [{ lang: 'en', details: '<table><tr><td>55 41.1 N</td></tr></table>' }],
  } as MessagePartModel);
  readonly excerpt = signal(false);
}

describe('MessagePart', () => {
  beforeEach(() => vi.stubGlobal('ResizeObserver', FakeResizeObserver));
  afterEach(() => vi.unstubAllGlobals());

  function render(contentWidth: number) {
    TestBed.configureTestingModule({
      providers: [
        provideTestTransloco(),
        {
          provide: MessageDescriptionService,
          useValue: { getDescription: (descs?: readonly unknown[]) => descs?.[0] },
        },
      ],
    });
    TestBed.inject(TranslocoService).setTranslation(
      { messages: { field: { part: { positions: 'Positions' } } } },
      'en',
    );
    const fixture = TestBed.createComponent(Host);
    TestBed.tick();
    const box = fixture.nativeElement.querySelector('.message-details-html') as HTMLElement;
    Object.defineProperty(box, 'scrollWidth', { get: () => contentWidth });
    Object.defineProperty(box, 'clientWidth', { get: () => 160 });
    FakeResizeObserver.report();
    TestBed.tick();
    return { fixture, box };
  }

  it('makes a text wider than its box a tab stop named after the part', () => {
    const { fixture, box } = render(480);
    expect(box.getAttribute('tabindex')).toBe('0');
    expect(box.getAttribute('role')).toBe('region');
    expect(box.getAttribute('aria-label')).toBe('Positions');

    // A type the app has no label for is named by its own text.
    fixture.componentInstance.part.update((part) => ({ ...part, type: 'LIGHTS' }) as typeof part);
    TestBed.tick();
    expect(box.getAttribute('aria-label')).toBe('LIGHTS');
  });

  it('adds no tab stop for a text that fits', () => {
    const { box } = render(160);
    expect(box.hasAttribute('tabindex')).toBe(false);
    expect(box.hasAttribute('role')).toBe(false);
  });

  it('adds no tab stop to an excerpt, which is cut off', () => {
    const { fixture, box } = render(480);
    fixture.componentInstance.excerpt.set(true);
    TestBed.tick();
    expect(box.hasAttribute('tabindex')).toBe(false);
  });
});
