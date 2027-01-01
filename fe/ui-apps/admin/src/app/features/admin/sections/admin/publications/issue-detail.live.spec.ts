import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
  type TestRequest,
} from '@angular/common/http/testing';
import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { DomainFacade } from '../../../../../core/domain/facades/domain.facade';
import type { Domain } from '../../../../../core/domain/models/domain.model';
import { LanguageService } from '../../../../../core/main-shell/services/language.service';
import { LocaleFormatService } from '../../../../../core/main-shell/services/locale-format.service';
import { ProgressBar } from '../../../../../shared/components/progress-bar/progress-bar';
import { provideNiordIcons } from '../../../../../shared/icons/niord-icons';
import { DiscardConfirmService } from '../../../../../shared/services/discard-confirm.service';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import type {
  IssueCriteria,
  PublicationIssue,
  PublicationSeries,
} from '../../../services/api/publication-series-api.service';
import { IssueDetail } from './issue-detail';
import type { IssueDetailFacade } from './issue-detail.facade';
import { PublishDialog } from './publish-dialog';

/**
 * The issue page over its REAL facade, answered request by request.
 *
 * The other specs of this page give it a facade of their own, so none of them can see what the two do together:
 * which period the numbers on the screen were read over, and what a refusal without a code turns into.
 */

const ISSUE_URL = '/rest/publication-issues/issue/i-1';
const DAY = 24 * 60 * 60 * 1000;

const SERIES = {
  seriesId: 's-1',
  reportId: 'ntm',
  cadence: 'WEEKLY',
  cutoffDefault: 'RELEASE_MOMENT',
} as PublicationSeries;

const UPLOAD_SERIES = {
  ...SERIES,
  contentMode: 'UPLOADED_FILE',
  languageSpecific: true,
} as PublicationSeries;

@Component({
  imports: [IssueDetail],
  template: `<app-issue-detail
    [publicId]="publicId()"
    [series]="series()"
    [previewDebounceMs]="0"
  />`,
})
class Host {
  readonly publicId = signal('i-1');
  readonly series = signal<PublicationSeries>(SERIES);
}

/** The protected surface the edit panel is driven through. */
interface Internals {
  toggleEditing: () => void;
  onEditionInput: (value: string) => void;
  editionInput: () => string;
  saveEdit: () => void;
  openOverrides: () => void;
  onCriteriaChange: (criteria: IssueCriteria | undefined) => void;
  facade: Pick<IssueDetailFacade, 'setLink'>;
  intervalModel: {
    (): { from: Date | null; to: Date | null };
    set: (value: { from: Date | null; to: Date | null }) => void;
  };
}

let discardAnswer = true;
const confirmDiscard = vi.fn(() => Promise.resolve(discardAnswer));

async function setup(issue: Partial<PublicationIssue> = {}, series = SERIES) {
  confirmDiscard.mockClear();
  discardAnswer = true;
  const now = Date.now();
  const stored = {
    publicId: 'i-1',
    status: 'OPEN',
    version: 4,
    edition: '1',
    intervalFrom: now - 5 * DAY,
    intervalTo: now + 2 * DAY,
    descs: [{ lang: 'da', name: 'Uge 1' }],
    ...issue,
  } as PublicationIssue;

  TestBed.configureTestingModule({
    providers: [
      {
        provide: LanguageService,
        useValue: {
          selectedLanguage: signal('da'),
          modelLanguages: [
            { value: 'da', label: 'Dansk', locale: 'da', flagPath: '/img/flags/da.png' },
          ],
        },
      },
      {
        provide: LocaleFormatService,
        useValue: {
          formatDate: () => '31.12.2026',
          formatDateTime: () => '31.12.2026 14.02',
          formatTime: () => '14.02',
          formatWeekdayDateTime: () => 'to. 31.12.2026 14.02',
          uses12HourClock: () => false,
          sessionTimeZone: () => 'UTC',
        },
      },
      { provide: DiscardConfirmService, useValue: { confirmDiscard } },
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideRouter([]),
      provideTestTransloco(),
      provideNiordIcons(),
      {
        provide: DomainFacade,
        useValue: {
          sessionDomain: signal<Domain | undefined>(undefined),
          resolveById: () => undefined,
          editableDomains: signal<readonly Domain[]>([]),
          selectSessionDomain: vi.fn(),
        } as unknown as DomainFacade,
      },
    ],
  });

  const fixture = TestBed.createComponent(Host);
  fixture.componentInstance.series.set(series);
  fixture.autoDetectChanges();
  const http = TestBed.inject(HttpTestingController);

  /** Let effects, promises and the requests they start run. */
  const settle = async () => {
    for (let round = 0; round < 4; round++) {
      TestBed.tick();
      await new Promise((resolve) => setTimeout(resolve, 0));
    }
  };

  /** The reads of the issue that are waiting for an answer. */
  const reads = (): TestRequest[] =>
    http.match((r) => r.url === `${ISSUE_URL}/workbench`).filter((r) => !r.cancelled);

  /** Answer the waiting read with this many messages. */
  const answer = async (count: number, change: Partial<PublicationIssue> = {}) => {
    const waiting = reads();
    expect(waiting).toHaveLength(1);
    const status = change.status ?? stored.status;
    waiting[0].flush({
      issue: { ...stored, ...change },
      members: Array.from({ length: count }, (_, i) => ({
        messageUid: `m-${i}`,
        source: 'CRITERIA',
      })),
      audit: [{ id: 1, action: 'CREATED', created: now - DAY, actorKind: 'SYSTEM' }],
      overrides: [],
      ...(status === 'OPEN' ? { checklist: { rows: [], canPublish: true } } : {}),
    });
    await settle();
  };

  await settle();
  const element = fixture.nativeElement as HTMLElement;
  const detail = fixture.debugElement.query(By.directive(IssueDetail))
    .componentInstance as unknown as Internals;
  return {
    http,
    settle,
    reads,
    answer,
    now,
    stored,
    detail,
    element,
    /** Show another issue in the same page, as a new edition does. */
    goTo: async (publicId: string) => {
      fixture.componentInstance.publicId.set(publicId);
      await settle();
    },
    editPanel: () => element.querySelector('[data-testid="issue-edit-panel"]'),
    pressPublish: async () => {
      [...element.querySelectorAll<HTMLButtonElement>('button')]
        .find((b) => b.textContent?.trim() === 'admin.publications.issue.publish')!
        .click();
      await settle();
    },
    dialog: () =>
      fixture.debugElement.query(By.directive(PublishDialog)).componentInstance as PublishDialog,
    progress: () =>
      fixture.debugElement.query(By.directive(ProgressBar)).componentInstance as ProgressBar,
  };
}

afterEach(() => {
  document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
});

describe('IssueDetail — publishing with the edit panel open', () => {
  /** Two messages over the period on file, one over the period typed into the panel. */
  async function withTypedPeriod() {
    const page = await setup();
    await page.answer(2);
    page.detail.toggleEditing();
    await page.settle();
    await page.answer(2);
    page.detail.intervalModel.set({
      from: new Date(page.now - DAY),
      to: new Date(page.now + 2 * DAY),
    });
    await page.settle();
    await page.answer(1);
    expect(page.dialog().memberCount()).toBe(1);
    return page;
  }

  it('asks about the unsaved changes, and keeps them when the answer is no', async () => {
    const page = await withTypedPeriod();
    discardAnswer = false;

    await page.pressPublish();

    expect(confirmDiscard).toHaveBeenCalledTimes(1);
    expect(page.dialog().visible()).toBe(false);
    expect(page.editPanel()).not.toBeNull();
    expect(page.reads()).toHaveLength(0);
  });

  /** The server releases the period on file, so the dialog waits for the numbers of that one. */
  it('drops them on yes, and opens the dialog on the messages the server will publish', async () => {
    const page = await withTypedPeriod();

    await page.pressPublish();

    expect(page.editPanel()).toBeNull();
    expect(page.dialog().visible()).toBe(false);

    await page.answer(2);
    expect(page.dialog().visible()).toBe(true);
    expect(page.dialog().memberCount()).toBe(2);
  });

  it('opens no dialog on the typed period’s numbers when the read behind it fails', async () => {
    const page = await withTypedPeriod();

    await page.pressPublish();
    page.reads()[0].flush(null, { status: 503, statusText: 'Service Unavailable' });
    await page.settle();
    expect(page.dialog().visible()).toBe(false);

    await page.pressPublish();
    expect(page.dialog().visible()).toBe(false);
  });

  it('asks nothing over an open panel in which nothing was changed, and closes it', async () => {
    const page = await setup();
    await page.answer(2);
    page.detail.toggleEditing();
    await page.settle();
    await page.answer(2);

    await page.pressPublish();
    await page.answer(2);

    expect(confirmDiscard).not.toHaveBeenCalled();
    expect(page.editPanel()).toBeNull();
    expect(page.dialog().visible()).toBe(true);
  });

  it('leaves no panel standing on the issue that has gone out', async () => {
    const page = await setup();
    await page.answer(2);
    await page.pressPublish();
    page.dialog().submitted.emit({ acknowledgedWarnings: [] });
    await page.settle();
    const release = page.http.expectOne((r) => r.method === 'PUT' || r.method === 'POST');
    // Closed over a release that takes its time, the dialog leaves the page free to open the panel.
    page.detail.toggleEditing();
    page.detail.onEditionInput('3');
    await page.settle();
    for (const read of page.reads()) {
      read.flush(null, { status: 503, statusText: 'Service Unavailable' });
    }

    release.flush({ publicId: 'i-1', issue: { ...page.stored, status: 'PUBLISHED' } });
    await page.settle();
    await page.answer(2, { status: 'PUBLISHED' });

    expect(page.element.textContent).toContain('admin.publications.issueStatus.PUBLISHED');
    expect(page.editPanel()).toBeNull();
  });

  /** Somebody else can publish the issue while the panel is open here. */
  it('shows no panel once the issue read again is no longer open', async () => {
    const page = await setup();
    await page.answer(2);
    page.detail.toggleEditing();
    await page.settle();
    await page.answer(2, { status: 'PUBLISHED' });

    expect(page.editPanel()).toBeNull();
  });
});

/** Two administrators on one open issue: what one stored is seen by the other before it can be replaced. */
describe('IssueDetail — editing an issue that somebody else changes', () => {
  type Page = Awaited<ReturnType<typeof setup>>;

  /** The panel open on version 4, with every read answered. */
  async function openPanel(issue: Partial<PublicationIssue> = {}) {
    const page = await setup(issue);
    await page.answer(2);
    page.detail.toggleEditing();
    await page.settle();
    await page.answer(2);
    return page;
  }

  /** Answer every read that is waiting, and those that the answers start. */
  async function answerAll(page: Page, change: Partial<PublicationIssue>) {
    for (let round = 0; round < 3; round++) {
      for (const read of page.reads()) {
        read.flush({
          issue: { ...page.stored, ...change },
          members: [],
          audit: [],
          overrides: [],
          checklist: { rows: [], canPublish: true },
        });
      }
      await page.settle();
    }
  }

  const sent = (page: Page) =>
    page.http.expectOne((r) => r.method === 'PUT' && r.url === ISSUE_URL);

  async function save(page: Page) {
    page.detail.saveEdit();
    await page.settle();
    return sent(page);
  }

  /** Save, be refused as out of date, and read the issue as somebody else left it. */
  async function refuse(page: Page, change: Partial<PublicationIssue>) {
    (await save(page)).flush({ code: 'STALE_VERSION' }, { status: 409, statusText: 'Conflict' });
    await page.settle();
    await answerAll(page, { version: 5, ...change });
  }

  const note = (page: Page) =>
    page.element.querySelector('[data-testid="issue-edit-both-changed"]')?.textContent?.trim();

  it('takes over the start somebody else moved, and keeps the end that was typed', async () => {
    const page = await openPanel();
    const typed = page.now + DAY;
    const moved = page.now - 3 * DAY;
    page.detail.intervalModel.set({
      from: page.detail.intervalModel().from,
      to: new Date(typed),
    });
    await page.settle();
    await answerAll(page, {});

    await refuse(page, { intervalFrom: moved });
    expect(page.detail.intervalModel().from?.getTime()).toBe(moved);
    expect(page.detail.intervalModel().to?.getTime()).toBe(typed);
    expect(note(page)).toBeUndefined();
    expect(page.element.querySelector('[role="alert"]')?.textContent).toContain(
      'admin.publications.error.staleVersion',
    );

    expect((await save(page)).request.body).toEqual({ intervalTo: typed, version: 5 });
  });

  it('names a field both changed, and keeps what was typed in it', async () => {
    const page = await openPanel();
    page.detail.onEditionInput('3');

    await refuse(page, { edition: '2' });
    expect(page.detail.editionInput()).toBe('3');
    expect(note(page)).toBe('admin.publications.error.bothChanged');

    // Their value typed back leaves nothing to replace.
    page.detail.onEditionInput('2');
    await page.settle();
    expect(note(page)).toBeUndefined();
  });

  it('names the criteria when both tailored them', async () => {
    const page = await openPanel();
    const criteria = (value: string) =>
      ({
        criteria: [{ kind: 'area', operator: 'IN', values: [value] }],
      }) as unknown as IssueCriteria;
    page.detail.onCriteriaChange(criteria('mine'));

    await refuse(page, { criteriaOverride: criteria('theirs'), criteriaOverridden: true });
    expect(note(page)).toBe('admin.publications.error.bothChanged');
    expect((await save(page)).request.body).toEqual({
      criteriaOverride: criteria('mine'),
      version: 5,
    });
  });

  /** The read an open panel starts can bring somebody else's change, and nothing has said so. */
  it('is refused when a read has moved the issue on under what was typed', async () => {
    const page = await setup();
    await page.answer(2);
    page.detail.toggleEditing();
    page.detail.onEditionInput('3');
    await page.settle();
    await answerAll(page, { version: 5, intervalTo: page.now + 4 * DAY });

    expect((await save(page)).request.body).toEqual({ edition: '3', version: 4 });
  });

  it('shows the values as they are now while nothing has been typed', async () => {
    const page = await setup();
    await page.answer(2);
    page.detail.toggleEditing();
    await page.settle();
    await answerAll(page, { version: 5, edition: '2' });
    expect(page.detail.editionInput()).toBe('2');

    page.detail.onEditionInput('3');
    expect((await save(page)).request.body).toEqual({ edition: '3', version: 5 });
  });

  /** A decision about one message, or a preview, moves the version and nothing the panel shows. */
  it('is not refused over a change that touches none of its fields', async () => {
    const page = await setup();
    await page.answer(2);
    page.detail.toggleEditing();
    page.detail.onEditionInput('3');
    await page.settle();
    await answerAll(page, { version: 5 });

    expect((await save(page)).request.body).toEqual({ edition: '3', version: 5 });
  });

  it('does not carry what was typed on to another issue', async () => {
    const page = await openPanel();
    page.detail.onEditionInput('3');

    await page.goTo('i-2');
    page.http
      .match((r) => r.url === '/rest/publication-issues/issue/i-2/workbench')
      .forEach((read) =>
        read.flush({
          issue: { ...page.stored, publicId: 'i-2' },
          members: [],
          audit: [],
          overrides: [],
        }),
      );
    await page.settle();
    expect(page.editPanel()).toBeNull();
  });

  /** Planning a later issue: there is nothing to read over such a period, but the issue itself moves on. */
  describe('over a period that has not started yet', () => {
    const START = 3 * DAY;
    const END = 9 * DAY;

    /** An issue that starts in three days, in the panel, with another end typed. */
    async function planned() {
      const now = Date.now();
      const page = await setup({ intervalFrom: now + START, intervalTo: now + END });
      await page.answer(2);
      page.detail.toggleEditing();
      await page.settle();
      const typed = now + END + DAY;
      page.detail.intervalModel.set({
        from: page.detail.intervalModel().from,
        to: new Date(typed),
      });
      await page.settle();
      expect(page.reads()).toHaveLength(0);
      return { page, typed };
    }

    it('shows what somebody else stored after a refused save, and saves on the next try', async () => {
      const { page, typed } = await planned();
      (await save(page)).flush({ code: 'STALE_VERSION' }, { status: 409, statusText: 'Conflict' });
      await page.settle();

      const moved = page.stored.intervalFrom! + DAY;
      await page.answer(0, { version: 5, edition: '2', intervalFrom: moved });
      // The start taken over is another period that has not started, and asks for nothing more.
      expect(page.reads()).toHaveLength(0);
      expect(page.detail.editionInput()).toBe('2');
      expect(page.detail.intervalModel().from?.getTime()).toBe(moved);
      expect(page.detail.intervalModel().to?.getTime()).toBe(typed);
      expect(note(page)).toBeUndefined();

      const second = await save(page);
      expect(second.request.body).toEqual({ intervalTo: typed, version: 5 });
      second.flush({ ...page.stored, version: 6, intervalTo: typed });
      await page.settle();
      expect(page.editPanel()).toBeNull();
    });

    it('does so for a start that was typed as well, and names it when both moved it', async () => {
      const page = await openPanel();
      const typed = page.now + DAY;
      page.detail.intervalModel.set({
        from: new Date(typed),
        to: page.detail.intervalModel().to,
      });
      await page.settle();
      expect(page.reads()).toHaveLength(0);

      await refuse(page, { intervalFrom: page.now - 3 * DAY });
      expect(page.detail.intervalModel().from?.getTime()).toBe(typed);
      expect(note(page)).toBe('admin.publications.error.bothChanged');
      expect((await save(page)).request.body).toEqual({ intervalFrom: typed, version: 5 });
    });

    it('is not refused over a write of one’s own from the page', async () => {
      const { page, typed } = await planned();
      page.detail.facade.setLink('da', 'https://example.org/one');
      page.http
        .expectOne((r) => r.method === 'PUT' && r.url.startsWith(`${ISSUE_URL}/`))
        .flush({ ...page.stored, version: 5 });
      await page.settle();
      await page.answer(0, { version: 5 });

      expect((await save(page)).request.body).toEqual({ intervalTo: typed, version: 5 });
    });
  });

  /** The panel closes on the answer, so a date typed after Save would go with it. */
  it('takes no other date while the save runs', async () => {
    const page = await openPanel();
    page.detail.onEditionInput('3');
    await page.settle();
    const dates = () => [
      ...page.editPanel()!.querySelectorAll<HTMLButtonElement>('app-date-time-field button'),
    ];
    expect(dates().length).toBeGreaterThan(0);
    expect(dates().some((button) => button.disabled)).toBe(false);

    await save(page);
    expect(dates().every((button) => button.disabled)).toBe(true);
  });

  describe('in the tailoring drawer', () => {
    const drawer = () => document.querySelector<HTMLElement>('.niord-drawer-panel')!;
    const box = (selector: string) => drawer().querySelector<HTMLInputElement>(selector)!;
    const PARAM = 'input[aria-label="admin.publications.overrides.paramValueFor"]';

    async function type(page: Page, input: HTMLInputElement, value: string) {
      input.value = value;
      input.dispatchEvent(new Event('input'));
      await page.settle();
    }

    async function openDrawer() {
      const page = await setup({ week: 1, year: 2027, reportParams: { mine: 'a' } });
      await page.answer(2);
      page.detail.openOverrides();
      await page.settle();
      return page;
    }

    async function saveDrawer(page: Page) {
      [...drawer().querySelectorAll('button')]
        .find((b) => b.textContent?.trim() === 'admin.publications.overrides.save')!
        .click();
      await page.settle();
      return sent(page);
    }

    async function refuseDrawer(page: Page, change: Partial<PublicationIssue>) {
      (await saveDrawer(page)).flush(
        { code: 'STALE_VERSION' },
        { status: 409, statusText: 'Conflict' },
      );
      await page.settle();
      await answerAll(page, { version: 5, ...change });
    }

    const drawerNote = () =>
      drawer().querySelector('[data-testid="issue-overrides-both-changed"]')?.textContent?.trim();

    it('keeps a parameter somebody else added', async () => {
      const page = await openDrawer();
      await type(page, box(PARAM), 'b');

      await refuseDrawer(page, { reportParams: { mine: 'a', theirs: 'x' }, edition: '2' });
      expect(box('#issue-override-edition').value).toBe('2');
      expect(drawerNote()).toBeUndefined();

      expect((await saveDrawer(page)).request.body).toEqual({
        reportParams: { mine: 'b', theirs: 'x' },
        version: 5,
      });
    });

    it('names a field both changed, and keeps what was typed in it', async () => {
      const page = await openDrawer();
      await type(page, box('#issue-override-week'), '1 & 2');

      await refuseDrawer(page, { weekLabel: '1+2' });
      expect(box('#issue-override-week').value).toBe('1 & 2');
      expect(drawerNote()).toBe('admin.publications.error.bothChanged');
    });

    it('is refused when a read has moved the issue on under what was typed', async () => {
      const page = await openDrawer();
      await type(page, box(PARAM), 'b');
      // Closing the panel behind it is one of the things that read the issue again.
      page.detail.toggleEditing();
      page.detail.toggleEditing();
      page.detail.toggleEditing();
      await page.settle();
      await answerAll(page, { version: 5, reportParams: { mine: 'a', theirs: 'x' } });

      expect((await saveDrawer(page)).request.body).toEqual({
        reportParams: { mine: 'b' },
        version: 4,
      });
    });
  });
});

describe('IssueDetail — a file on its way', () => {
  async function upload() {
    const page = await setup({}, UPLOAD_SERIES);
    await page.answer(0);
    const input = page.element.querySelector<HTMLInputElement>('input[type="file"]')!;
    Object.defineProperty(input, 'files', { value: [new File(['%PDF'], 'uge1.pdf')] });
    input.dispatchEvent(new Event('change'));
    await page.settle();
    return { page, request: page.http.expectOne(`${ISSUE_URL}/file/da?version=4`) };
  }

  const alert = (element: HTMLElement) =>
    element.querySelector('[role="alert"]')?.textContent?.replace(/\s+/g, ' ').trim();

  it('is shown in the bar at the top of the page while it runs', async () => {
    const { page, request } = await upload();
    expect(page.progress().visible()).toBe(true);

    request.flush({});
    await page.settle();
    await page.answer(0);
    expect(page.progress().visible()).toBe(false);
  });

  /** A line cut on the way answers with no code: 499 or 504 from the proxy, 0 from the browser. */
  it('says in a whole sentence that it was not uploaded when the answer names no reason', async () => {
    const { page, request } = await upload();
    request.flush('<html></html>', { status: 504, statusText: 'Gateway Timeout' });
    await page.settle();

    expect(alert(page.element)).toBe('admin.publications.oneOff.detail.uploadFailed');
  });

  /** The page makes this code up itself, so nobody can look it up. */
  it('says a file is too large without a code after it', async () => {
    const { page, request } = await upload();
    request.flush('<html></html>', { status: 413, statusText: 'Content Too Large' });
    await page.settle();

    expect(alert(page.element)).toBe('admin.publications.error.fileTooLarge');
  });
});

describe('IssueDetail — another refusal without a code', () => {
  async function clearFile(body: object | null) {
    const page = await setup(
      {
        descs: [
          {
            lang: 'da',
            name: 'Uge 1',
            fileName: 'uge1.pdf',
            fileSource: 'UPLOADED',
            servedBy: 'FILE',
            fileHeldBy: 'da',
          },
        ],
      },
      UPLOAD_SERIES,
    );
    await page.answer(0);
    [...page.element.querySelectorAll<HTMLButtonElement>('button')]
      .find((b) => b.textContent?.includes('admin.publications.issue.clearFile'))!
      .click();
    await page.settle();
    document.querySelector<HTMLButtonElement>('.cdk-overlay-container .btn-danger')!.click();
    await page.settle();
    page.http
      .expectOne((r) => r.method === 'DELETE')
      .flush(body, { status: 502, statusText: 'Bad Gateway' });
    await page.settle();
    return page.element.querySelector('[role="alert"]')?.textContent?.replace(/\s+/g, ' ').trim();
  }

  it('is a whole sentence, not one that stops at its colon', async () => {
    expect(await clearFile(null)).toBe('admin.publications.issue.actionFailedPlain');
  });

  it('keeps the colon where a code follows it', async () => {
    expect(await clearFile({ code: 'SOMETHING_NEW' })).toBe(
      'admin.publications.issue.actionFailed SOMETHING_NEW',
    );
  });
});

describe('IssueDetail — the public period of a published issue', () => {
  const SINCE = 'admin.publications.visibility.compact.since';

  it('reads as open ended, in the facts and on the release record, until something ends it', async () => {
    const page = await setup({ status: 'PUBLISHED', publicFrom: Date.now() - DAY });
    await page.answer(2);

    const facts = [...page.element.querySelectorAll('dt')].find((dt) =>
      dt.textContent?.includes('admin.publications.column.publicWindow'),
    )!.nextElementSibling!;
    expect(facts.textContent?.trim()).toBe(SINCE);
    const record = page.element.querySelector('[data-testid="issue-verdict"]')!.nextElementSibling!;
    expect(record.textContent).toContain('admin.publications.visibility.since');
    expect(record.textContent).not.toContain('admin.publications.issue.publicFrom');
  });

  it('keeps both ends once it is closed', async () => {
    const page = await setup({
      status: 'PUBLISHED',
      publicFrom: Date.now() - 3 * DAY,
      publicTo: Date.now() - DAY,
    });
    await page.answer(2);

    expect(page.element.textContent).not.toContain('admin.publications.visibility');
    expect(page.element.textContent).toContain('admin.publications.issue.publicFrom');
  });
});

describe('IssueDetail — the history line', () => {
  it('counts one entry in the singular', async () => {
    const page = await setup();
    await page.answer(2);

    expect(
      page.element.querySelector('[data-testid="issue-history-toggle"]')!.textContent?.trim(),
    ).toBe('admin.publications.issue.historyCountOne');
  });
});
