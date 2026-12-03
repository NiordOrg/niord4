import { Component, signal } from '@angular/core';
import { form } from '@angular/forms/signals';
import { TestBed } from '@angular/core/testing';
import { TranslocoService } from '@jsverse/transloco';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import en from '../../../../../../../../../languages/en/i18n/admin/en.json';
import { AuthFacade } from '../../../../../core/auth/facades/auth.facade';
import { provideTestLanguages } from '../../../../../shared/testing/language-testing';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import { provideTestSessionZone } from '../../../../../shared/testing/zone-testing';
import type { Message } from '../../../../messages/models/message.model';
import { MessageDateFormatterService } from '../../../../messages/services/message-date-formatter.service';
import { EditorFacade } from '../../../services/editor-facade';
import { EditorFieldsService } from '../../../services/editor-fields.service';
import { DatesField } from './dates-field';

class StubFields {
  readonly expanded = signal(true);
  isExpanded = () => this.expanded();
  edited = () => false;
  toggle = vi.fn();
  expand = vi.fn();
  collapse = vi.fn();
  registerLabel = vi.fn();
  unregisterLabel = vi.fn();
  focusNext = vi.fn();
  focusPrevious = vi.fn();
}

class StubFacade {
  readonly messageState = signal<Message | undefined>({ id: 'm' });
  message = () => this.messageState();
  editableNow = () => true;
}

function authStub(): AuthFacade {
  return { hasRole: (role: string) => signal(role === 'editor') } as unknown as AuthFacade;
}

@Component({
  imports: [DatesField],
  template: `
    <app-dates-field
      [fromField]="form.publishDateFrom"
      [toField]="form.publishDateTo"
      [followUpField]="form.followUpDate"
    />
  `,
})
class Host {
  readonly model = signal<{
    publishDateFrom: Date | null;
    publishDateTo: Date | null;
    followUpDate: Date | null;
  }>({ publishDateFrom: null, publishDateTo: null, followUpDate: null });
  readonly form = form(this.model);
}

const COPENHAGEN = 'Europe/Copenhagen';

interface SetupOptions {
  /**
   * The message's follow-up date, in either form it travels in: epoch milliseconds as the backend
   * sends it, an ISO string once the form has written it back.
   */
  readonly followUpDate?: string | number;
  /** The session domain's zone; `null` is the state with no session domain. */
  readonly zone?: string | null;
  /** Seed the real English bundle; without it the stub loader renders keys. */
  readonly english?: boolean;
}

/**
 * `summary` stands in for the publish range; the follow-up date goes through the real formatter,
 * so the badge is read as the session domain's zone and the active locale render it.
 */
function setup(summary: string, options: SetupOptions = {}) {
  const fields = new StubFields();
  const facade = new StubFacade();
  // The model types the follow-up date as a string; the backend sends a number all the same.
  if (options.followUpDate !== undefined) {
    facade.messageState.set({ id: 'm', followUpDate: options.followUpDate as string });
  }
  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      provideTestLanguages(),
      { provide: EditorFieldsService, useValue: fields },
      { provide: EditorFacade, useValue: facade },
      { provide: AuthFacade, useValue: authStub() },
      provideTestSessionZone(options.zone === null ? undefined : (options.zone ?? COPENHAGEN)),
    ],
  });
  const transloco = TestBed.inject(TranslocoService);
  if (options.english) {
    transloco.setTranslation(en, 'en');
  }
  transloco.load('en').subscribe();
  vi.spyOn(TestBed.inject(MessageDateFormatterService), 'formatDateInterval').mockReturnValue(
    summary,
  );
  const fixture = TestBed.createComponent(Host);
  fixture.autoDetectChanges();
  const el = fixture.nativeElement as HTMLElement;
  return { fixture, fields, facade, el };
}

/** The row as it stands closed: the viewer, not the editor. */
async function closed(summary: string, options: SetupOptions = {}) {
  const view = setup(summary, options);
  view.fields.expanded.set(false);
  await view.fixture.whenStable();
  return view;
}

function badge(el: HTMLElement): HTMLElement | null {
  return el.querySelector<HTMLElement>('[data-testid="follow-up-badge"]');
}

function text(el: HTMLElement, testId: string): string | undefined {
  return el.querySelector(`[data-testid="${testId}"]`)?.textContent?.trim();
}

describe('DatesField', () => {
  beforeEach(() => {
    vi.stubGlobal(
      'matchMedia',
      vi.fn(() => ({ matches: false, addEventListener: vi.fn(), removeEventListener: vi.fn() })),
    );
  });

  it('summarises the publish range in the collapsed viewer', async () => {
    const { el } = await closed('4 Jul 2026 – 6 Jul 2026');
    expect(el.querySelector('.ed-row-val.empty')).toBeNull();
    expect(text(el, 'publish-range')).toBe('4 Jul 2026 – 6 Jul 2026');
    expect(badge(el)).toBeNull();
  });

  it('shows the empty summary when there is neither a publish range nor a follow-up date', async () => {
    const { el } = await closed('');
    expect(el.querySelector('.ed-row-val.empty')?.textContent).toContain(
      'editor.field.publishDate.empty',
    );
    expect(badge(el)).toBeNull();
  });

  it('renders From/To as date-time fields and the follow-up as a date-only picker', async () => {
    const { fixture, el } = setup('range');
    await fixture.whenStable();
    expect(el.querySelectorAll('app-date-time-field').length).toBe(2);
    // The follow-up is the one date picker NOT nested inside a date-time field (date-only, no clock).
    const standalonePickers = [...el.querySelectorAll('app-date-picker')].filter(
      (picker) => !picker.closest('app-date-time-field'),
    );
    expect(standalonePickers.length).toBe(1);
  });

  describe('the follow-up date in the collapsed viewer', () => {
    // A follow-up date is 00:00 of its day in the domain's zone: 15 January 2027 starts at 23:00Z
    // on the 14th in Copenhagen. The clock stands at 10:00 on 3 December 2026 there, 43 days
    // before; the runner's own zone, and UTC, are still on the 14th at that instant and would
    // count 42.
    const NOW = '2026-12-03T09:00:00Z';
    const JANUARY_15 = '2027-01-14T23:00:00.000Z';
    const DECEMBER_4 = '2026-12-03T23:00:00.000Z';
    const DECEMBER_3 = '2026-12-02T23:00:00.000Z';
    const NOVEMBER_30 = '2026-11-29T23:00:00.000Z';

    beforeEach(() => {
      vi.useFakeTimers({ toFake: ['Date'] });
      vi.setSystemTime(new Date(NOW));
    });

    afterEach(() => {
      vi.useRealTimers();
    });

    it('follows the publish range with a badge: the label, the date and the days to go', async () => {
      const { el } = await closed('4 Jul 2026 – 6 Jul 2026', { followUpDate: JANUARY_15 });

      expect(el.querySelector('.ed-row-val.empty')).toBeNull();
      expect(text(el, 'publish-range')).toBe('4 Jul 2026 – 6 Jul 2026');
      const followUp = badge(el);
      expect(followUp?.textContent).toContain('msg.field.follow_up_date');
      expect(followUp?.querySelector('app-icon')).not.toBeNull();
      expect(text(el, 'follow-up-date')).toBe('15 Jan 2027');
      expect(text(el, 'follow-up-relative')).toBe('· in 43 days');
      // The range comes first, the badge after it.
      const range = el.querySelector('[data-testid="publish-range"]');
      expect(
        range && followUp
          ? range.compareDocumentPosition(followUp) & Node.DOCUMENT_POSITION_FOLLOWING
          : 0,
      ).toBeTruthy();
    });

    it.each([
      ['an ISO string, as the form writes it back', JANUARY_15],
      ['epoch milliseconds, as the backend sends it', Date.parse(JANUARY_15)],
    ])('reads the follow-up date as %s', async (_shape, followUpDate) => {
      const { el } = await closed('4 Jul 2026 – 6 Jul 2026', { followUpDate });

      expect(text(el, 'follow-up-date')).toBe('15 Jan 2027');
      expect(text(el, 'follow-up-relative')).toBe('· in 43 days');
      expect(badge(el)?.classList.contains('is-attention')).toBe(false);
    });

    it('is not empty with a follow-up date alone: it says there are no publish dates, then the badge', async () => {
      const { el } = await closed('', { followUpDate: JANUARY_15 });

      // The row's own empty summary would hide the viewer, and the badge with it.
      expect(el.querySelector('.ed-row-val.empty')).toBeNull();
      expect(el.querySelector('[data-testid="publish-range"]')).toBeNull();
      const noRange = el.querySelector('[data-testid="publish-range-empty"]');
      expect(noRange?.textContent?.trim()).toBe('editor.field.publishDate.empty');
      expect(noRange?.classList.contains('italic')).toBe(true);
      expect(text(el, 'follow-up-date')).toBe('15 Jan 2027');
    });

    it('uses the texts the app already has, in English', async () => {
      const { el } = await closed('', { followUpDate: NOVEMBER_30, english: true });

      expect(text(el, 'publish-range-empty')).toBe('No publish dates');
      expect(badge(el)?.textContent).toContain('Follow-up date');
      expect(badge(el)?.getAttribute('title')).toBe('Follow-up date has passed');
    });

    it('leaves a follow-up date still to come unmarked', async () => {
      const { el } = await closed('range', { followUpDate: DECEMBER_4 });

      expect(text(el, 'follow-up-relative')).toBe('· tomorrow');
      expect(badge(el)?.classList.contains('is-attention')).toBe(false);
      expect(badge(el)?.getAttribute('title')).toBeNull();
    });

    it('marks a follow-up date as passed from the start of the day itself, as the list does', async () => {
      const { el } = await closed('range', { followUpDate: DECEMBER_3 });

      expect(badge(el)?.classList.contains('is-attention')).toBe(true);
      // The words carry it too: the colour is never the only cue.
      expect(text(el, 'follow-up-relative')).toBe('· today');
      expect(badge(el)?.getAttribute('title')).toBe('messages.list.attention.title');
    });

    it.each([
      ['an ISO string', NOVEMBER_30],
      ['epoch milliseconds', Date.parse(NOVEMBER_30)],
    ])('marks a passed follow-up date given as %s, and counts the days since', async (_s, date) => {
      const { el } = await closed('range', { followUpDate: date });

      expect(badge(el)?.classList.contains('is-attention')).toBe(true);
      expect(text(el, 'follow-up-date')).toBe('30 Nov 2026');
      expect(text(el, 'follow-up-relative')).toBe('· 3 days ago');
    });

    it('follows the message: the badge comes and goes with the follow-up date', async () => {
      const { el, facade, fixture } = await closed('range');
      expect(badge(el)).toBeNull();

      facade.messageState.set({ id: 'm', followUpDate: JANUARY_15 });
      await fixture.whenStable();
      expect(text(el, 'follow-up-relative')).toBe('· in 43 days');

      facade.messageState.set({ id: 'm' });
      await fixture.whenStable();
      expect(badge(el)).toBeNull();
    });

    it('words the day count in the active language', async () => {
      const { el, fixture } = await closed('range', { followUpDate: JANUARY_15 });

      TestBed.inject(TranslocoService).setActiveLang('da');
      await fixture.whenStable();

      expect(text(el, 'follow-up-relative')).toBe('· om 43 dage');
    });

    it('leaves the day count out when there is no session zone to count days in', async () => {
      const { el } = await closed('range', { followUpDate: JANUARY_15, zone: null });

      expect(badge(el)).not.toBeNull();
      expect(text(el, 'follow-up-date')).toBeTruthy();
      expect(el.querySelector('[data-testid="follow-up-relative"]')).toBeNull();
    });

    it('still marks a passed follow-up date when there is no session zone: the title says it', async () => {
      const { el } = await closed('range', { followUpDate: NOVEMBER_30, zone: null });

      // Whether the date has passed is a comparison of instants and needs no zone; the day count
      // does, so the hover title is the one cue besides the colour, as on a row of the list.
      expect(badge(el)?.classList.contains('is-attention')).toBe(true);
      expect(badge(el)?.getAttribute('title')).toBe('messages.list.attention.title');
      expect(el.querySelector('[data-testid="follow-up-relative"]')).toBeNull();
    });
  });
});
