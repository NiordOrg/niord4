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
  PublicationIssue,
  PublicationSeries,
} from '../../../services/api/publication-series-api.service';
import { IssueDetail } from './issue-detail';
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
  template: `<app-issue-detail publicId="i-1" [series]="series()" [previewDebounceMs]="0" />`,
})
class Host {
  readonly series = signal<PublicationSeries>(SERIES);
}

/** The protected surface the edit panel is driven through. */
interface Internals {
  toggleEditing: () => void;
  onEditionInput: (value: string) => void;
  intervalModel: { set: (value: { from: Date | null; to: Date | null }) => void };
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
      { descs: [{ lang: 'da', name: 'Uge 1', fileName: 'uge1.pdf', fileSource: 'UPLOADED' }] },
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
