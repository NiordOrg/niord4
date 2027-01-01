import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Location, ViewportScroller } from '@angular/common';
import { Component, NO_ERRORS_SCHEMA } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { NavigationEnd, provideRouter, Router, Scroll } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { Subject } from 'rxjs';
import { PublicationsComponent } from './publications.component';
import { provideTestNiordConfig, getTranslocoTestingModule } from '../../testing/test-config';
import { settle } from '../../testing/settle';
import { Publication } from '../../core/models/publication.model';
import { LanguageService } from '../../core/services/language.service';

describe('PublicationsComponent', () => {
  let fixture: ComponentFixture<PublicationsComponent>;
  let component: PublicationsComponent;
  let httpTesting: HttpTestingController;

  async function setUp(timeZone?: string) {
    TestBed.resetTestingModule();
    await TestBed.configureTestingModule({
      imports: [PublicationsComponent, getTranslocoTestingModule()],
      providers: [
        provideTestNiordConfig(timeZone ? { timeZone } : undefined),
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
      ],
      schemas: [NO_ERRORS_SCHEMA],
    }).compileComponents();

    fixture = TestBed.createComponent(PublicationsComponent);
    component = fixture.componentInstance;
    httpTesting = TestBed.inject(HttpTestingController);
  }

  /** The active list is read on creation; the historical one waits for a range. */
  async function loadActive(publications: Publication[] = []) {
    await settle();
    const request = httpTesting.expectOne((r) => r.url.includes('/rest/public/v1/publication'));
    request.flush(publications);
    await settle();
    return request;
  }

  /** The one request a range produces. */
  function historical() {
    return httpTesting.expectOne((r) => r.urlWithParams.includes('from='));
  }

  beforeEach(async () => {
    await setUp();
  });

  afterEach(() => httpTesting.verify());

  it('reads the active publications once, in the active language', async () => {
    const request = await loadActive([
      { publicationId: 'p1', descs: [{ lang: 'en', title: 'Test Pub' }] },
    ]);
    // `lang` is the one name the public API reads the language by; a `language` is dropped and
    // every row comes back in whichever language it was stored in first.
    expect(request.request.params.get('lang')).toBe('en');
    expect(request.request.params.has('language')).toBe(false);
    expect(request.request.urlWithParams).toContain('externalize=false');
    expect(component.activeRows()).toHaveLength(1);
  });

  it('puts the active language first in every row and every heading', async () => {
    await loadActive([
      {
        publicationId: 'p1',
        category: {
          categoryId: 'cat-A',
          descs: [
            { lang: 'da', name: 'Efterretninger' },
            { lang: 'en', name: 'Notices' },
          ],
        },
        descs: [
          { lang: 'da', title: 'EfS uge 38', link: '/rest/repo/file/efs-da.pdf' },
          { lang: 'en', title: 'NtM week 38', link: '/rest/repo/file/ntm-en.pdf' },
        ],
      },
    ]);

    const [row] = component.activeRows();
    expect(row.publication.descs![0]).toEqual({
      lang: 'en',
      title: 'NtM week 38',
      link: '/rest/repo/file/ntm-en.pdf',
    });
    expect(row.heading!.descs![0].name).toBe('Notices');
  });

  it('renders both tab panels, the two date inputs and the year shortcuts', async () => {
    await loadActive();

    const el = fixture.nativeElement as HTMLElement;
    // Panels are mounted eagerly, so the historical one, with its date inputs, exists before its
    // tab is chosen, and has to be constructed without a range.
    expect(el.querySelectorAll('[role="tabpanel"]')).toHaveLength(2);
    expect(el.querySelectorAll('app-publication-list')).toHaveLength(2);

    const dates = el.querySelectorAll<HTMLInputElement>('input[type="date"]');
    expect(dates).toHaveLength(2);
    expect(el.querySelector(`label[for="${dates[0].id}"]`)!.textContent!.trim()).toBe('From');
    expect(el.querySelector(`label[for="${dates[1].id}"]`)!.textContent!.trim()).toBe('To');
    expect(el.querySelectorAll('.chip')).toHaveLength(5);
  });

  it('takes a range from a date input and marks the matching year shortcut', async () => {
    await loadActive();

    const el = fixture.nativeElement as HTMLElement;
    const [from, to] = el.querySelectorAll<HTMLInputElement>('input[type="date"]');
    from.value = '2024-01-01';
    from.dispatchEvent(new Event('change'));
    to.value = '2024-12-31';
    to.dispatchEvent(new Event('change'));

    expect(component.startDate()).toBe('2024-01-01');
    expect(component.endDate()).toBe('2024-12-31');

    await settle();
    historical().flush([]);
    await settle();

    const shortcut = [...el.querySelectorAll('.chip')].find(
      (b) => b.textContent!.trim() === '2024',
    );
    expect(shortcut!.getAttribute('aria-pressed')).toBe('true');
    expect(shortcut!.classList.contains('is-active')).toBe(true);
  });

  it('writes both dates when a year shortcut is pressed', async () => {
    await loadActive();

    const el = fixture.nativeElement as HTMLElement;
    const shortcut = [...el.querySelectorAll<HTMLButtonElement>('.chip')][1];
    const year = shortcut.textContent!.trim();
    shortcut.click();

    expect(component.startDate()).toBe(`${year}-01-01`);
    expect(component.endDate()).toBe(`${year}-12-31`);

    await settle();
    historical().flush([]);
    await settle();
  });

  it('reads nothing until both ends of the range are given', async () => {
    await loadActive();
    component.startDate.set('2024-01-01');
    await settle();
    httpTesting.verify();
    expect(component.historicalRows()).toEqual([]);
  });

  // The epochs a range is sent as are the site's contract with the backend, and they are read
  // off the configured zone, never the browser's. Two zones are asserted: one east of UTC, one
  // west of it, so a boundary computed in the wrong zone cannot pass both. They are literals
  // because an expectation that recomputed them would assert only self-consistency.
  for (const [timeZone, label, from, to] of [
    ['Europe/Copenhagen', 'east of UTC', '1704063600000', '1735685999999'],
    ['America/Halifax', 'west of UTC', '1704081600000', '1735703999999'],
  ]) {
    it(`sends the day boundaries of the configured zone (${label})`, async () => {
      await setUp(timeZone);
      await loadActive();

      component.setDateRange('2024-01-01', '2024-12-31');
      await settle();

      const request = historical();
      expect(request.request.params.get('lang')).toBe('en');
      const params = new URL(request.request.urlWithParams, 'https://example.com').searchParams;
      expect(params.get('from')).toBe(from);
      expect(params.get('to')).toBe(to);
      request.flush([]);
      await settle();
      expect(component.historicalRows()).toEqual([]);
    });
  }

  // The backend answers with what is public at some time in the range, the part still to come
  // included: asked to the end of this year, it lists what is published but not public yet.
  describe('a range that reaches past this moment', () => {
    const NOW = Date.UTC(2026, 5, 15, 10);

    beforeEach(() => vi.useFakeTimers({ toFake: ['Date'], now: NOW }));
    afterEach(() => vi.useRealTimers());

    it('is asked for up to this moment only', async () => {
      await setUp('Europe/Copenhagen');
      await loadActive();
      el().querySelectorAll<HTMLButtonElement>('.chip')[0].click();
      await settle();

      const request = historical();
      expect(request.request.params.get('from')).toBe(String(Date.UTC(2025, 11, 31, 23)));
      expect(request.request.params.get('to')).toBe(String(NOW));
      request.flush([]);
      await settle();
      fixture.detectChanges();
      // The shortcut and the To input still read as the year the reader asked for.
      expect(pressed()[0]).toEqual(['2026', 'true']);
      expect(component.endDate()).toBe('2026-12-31');
    });

    it('is not read at all when it has not begun', async () => {
      await setUp('Europe/Copenhagen');
      await loadActive();
      component.setDateRange('2026-06-16', '2026-12-31');
      await settle();
      httpTesting.expectNone((r) => r.urlWithParams.includes('from='));
      expect(component.historicalRows()).toEqual([]);
    });

    it('says there is nothing to show when it has not begun', async () => {
      await setUp('Europe/Copenhagen');
      await loadActive();
      const empty = () => {
        fixture.detectChanges();
        return el().querySelectorAll('[role="status"]')[1].textContent!.trim();
      };

      component.setDateRange('2026-06-16', '');
      await settle();
      expect(empty()).toBe('');

      component.setDateRange('2026-06-16', '2026-12-31');
      await settle();
      expect(empty()).toBe('No publications to show');
      expect(notices()).toEqual(['', '']);

      // Two days in the wrong order are no period, in the future as in the past.
      component.setDateRange('2026-12-31', '2026-06-16');
      await settle();
      expect(empty()).toBe('');
    });
  });

  it('crosses a month and a leap-day boundary the same way', async () => {
    await setUp('Europe/Copenhagen');
    await loadActive();

    component.setDateRange('2024-02-28', '2024-02-29');
    await settle();

    const request = historical();
    const params = new URL(request.request.urlWithParams, 'https://example.com').searchParams;
    expect(params.get('from')).toBe('1709074800000');
    expect(params.get('to')).toBe('1709247599999');
    request.flush([]);
    await settle();
  });

  // A day the calendar does not have is not a filter bound: the parameter is left off rather
  // than sent as whatever the arithmetic rolled it over to.
  it('omits a bound it cannot resolve to a real day', async () => {
    await setUp('Europe/Copenhagen');
    await loadActive();

    component.setDateRange('2024-01-01', '2024-13-40');
    await settle();

    const request = historical();
    const params = new URL(request.request.urlWithParams, 'https://example.com').searchParams;
    expect(params.get('from')).toBe('1704063600000');
    expect(params.get('to')).toBeNull();
    request.flush([]);
    await settle();
  });

  it('heads the first publication of each category run', async () => {
    const pubs: Publication[] = [
      {
        publicationId: 'p1',
        category: { categoryId: 'cat-A', descs: [{ lang: 'en', name: 'Cat A' }] },
      },
      {
        publicationId: 'p2',
        category: { categoryId: 'cat-A', descs: [{ lang: 'en', name: 'Cat A' }] },
      },
      {
        publicationId: 'p3',
        category: { categoryId: 'cat-B', descs: [{ lang: 'en', name: 'Cat B' }] },
      },
    ];
    await loadActive(pubs);

    const rows = component.activeRows();
    expect(rows[0].heading!.categoryId).toBe('cat-A');
    expect(rows[1].heading).toBeUndefined();
    expect(rows[2].heading!.categoryId).toBe('cat-B');
  });

  const el = () => fixture.nativeElement as HTMLElement;
  /** The year shortcuts, each with whether it reads as pressed. */
  const pressed = () =>
    [...el().querySelectorAll('.chip')].map((chip) => [
      chip.textContent!.trim(),
      chip.getAttribute('aria-pressed'),
    ]);
  /** What each panel's live region says. */
  const notices = () =>
    [...el().querySelectorAll('[role="alert"]')].map((region) => region.textContent!.trim());

  // A failed read that left the previous range's rows on screen had them read as the year just
  // pressed, and a reader downloaded what they took for the edition they asked for.
  it('empties the table and says so when a range fails after another one loaded', async () => {
    await loadActive();
    const [thisYear, lastYear] = component.ranges;

    el().querySelectorAll<HTMLButtonElement>('.chip')[0].click();
    await settle();
    historical().flush([{ publicationId: 'p-this', descs: [{ lang: 'en', title: 'This year' }] }]);
    await settle();
    fixture.detectChanges();
    expect(component.historicalRows()).toHaveLength(1);
    expect(pressed()).toContainEqual([thisYear.name, 'true']);

    el().querySelectorAll<HTMLButtonElement>('.chip')[1].click();
    await settle();
    fixture.detectChanges();
    // While the new read is on its way the rows on screen are still this year's, and it is this
    // year's shortcut that says so.
    expect(component.historicalRows()).toHaveLength(1);
    expect(pressed()).toContainEqual([thisYear.name, 'true']);
    expect(pressed()).toContainEqual([lastYear.name, 'false']);

    historical().flush('no', { status: 500, statusText: 'Server Error' });
    await settle();
    fixture.detectChanges();

    expect(component.historicalRows()).toEqual([]);
    expect(pressed().every(([, state]) => state === 'false')).toBe(true);
    expect(notices()).toEqual(['', 'Failed to load publications']);
  });

  it('marks the shortcut once its range has loaded', async () => {
    await loadActive();
    el().querySelectorAll<HTMLButtonElement>('.chip')[1].click();
    await settle();
    fixture.detectChanges();
    expect(pressed().every(([, state]) => state === 'false')).toBe(true);

    historical().flush([]);
    await settle();
    fixture.detectChanges();
    expect(pressed()[1]).toEqual([component.ranges[1].name, 'true']);
    expect(notices()).toEqual(['', '']);
  });

  // A From after the To is no range: the backend would answer with what was in force on both
  // days, read as the publications of a span that does not exist. Nothing is read, and the tab
  // looks as it does before both inputs are filled: no rows, no notice, no shortcut pressed.
  it('reads nothing while From is after To', async () => {
    await loadActive();
    fixture.detectChanges();
    const idle = { rows: component.historicalRows(), pressed: pressed(), notices: notices() };

    component.setDateRange('2024-12-31', '2024-01-01');
    await settle();
    fixture.detectChanges();

    httpTesting.expectNone((r) => r.urlWithParams.includes('from='));
    expect({ rows: component.historicalRows(), pressed: pressed(), notices: notices() }).toEqual(
      idle,
    );
  });

  it('takes the shown range down when From is moved past To', async () => {
    await loadActive();
    component.setDateRange('2024-01-01', '2024-12-31');
    await settle();
    historical().flush([{ publicationId: 'p-2024', descs: [{ lang: 'en', title: 'NtM 2024' }] }]);
    await settle();
    fixture.detectChanges();
    expect(component.historicalRows()).toHaveLength(1);

    const [from] = el().querySelectorAll<HTMLInputElement>('input[type="date"]');
    from.value = '2025-01-01';
    from.dispatchEvent(new Event('change'));
    await settle();
    fixture.detectChanges();

    httpTesting.expectNone((r) => r.urlWithParams.includes('from='));
    expect(component.historicalRows()).toEqual([]);
    expect(pressed().every(([, state]) => state === 'false')).toBe(true);
    expect(notices()).toEqual(['', '']);
  });

  // The two days are compared as the bounds they are sent as, in the deployment's zone: a range
  // of one day runs from its first millisecond to its last, and is read.
  it('reads a range of one day', async () => {
    await setUp('America/Halifax');
    await loadActive();

    component.setDateRange('2024-03-01', '2024-03-01');
    await settle();

    const request = historical();
    const params = new URL(request.request.urlWithParams, 'https://example.com').searchParams;
    expect(Number(params.get('from'))).toBeLessThan(Number(params.get('to')));
    request.flush([]);
    await settle();
  });

  // The To input's calendar starts at the From day, so a reader picking from it cannot reach a
  // day before it; one typed by hand is caught by the rule above.
  it('starts the To input at the From day', async () => {
    await loadActive();
    fixture.detectChanges();
    const [from, to] = el().querySelectorAll<HTMLInputElement>('input[type="date"]');
    expect(to.min).toBe('');

    from.value = '2024-05-01';
    from.dispatchEvent(new Event('change'));
    await settle();
    fixture.detectChanges();

    expect(to.min).toBe('2024-05-01');
    expect(from.max).toBe('');
  });

  it('empties the current list and says so when its read fails', async () => {
    await settle();
    httpTesting
      .expectOne((r) => r.url.includes('/rest/public/v1/publication'))
      .flush('no', { status: 503, statusText: 'Service Unavailable' });
    await settle();
    fixture.detectChanges();

    expect(component.activeRows()).toEqual([]);
    expect(notices()).toEqual(['Failed to load publications', '']);
  });

  it("does not leave the previous language's rows up when the read in the new one fails", async () => {
    await loadActive([{ publicationId: 'p1', descs: [{ lang: 'en', title: 'NtM week 38' }] }]);
    expect(component.activeRows()).toHaveLength(1);

    TestBed.inject(LanguageService).useLanguage('zz');
    await settle();
    const request = httpTesting.expectOne((r) => r.url.includes('/rest/public/v1/publication'));
    expect(request.request.params.get('lang')).toBe('zz');
    request.flush('no', { status: 500, statusText: 'Server Error' });
    await settle();

    expect(component.activeRows()).toEqual([]);
  });

  // An empty white box cannot be told from a page that did not work, so an answer without rows
  // is said in words, and only then: not before there is a range, not while a read is on its way
  // and not when it failed, which has a line of its own.
  describe('a list with nothing in it', () => {
    /** What each panel says about an empty list. */
    const empties = () => {
      fixture.detectChanges();
      return [...el().querySelectorAll('[role="status"]')].map((r) => r.textContent!.trim());
    };
    const NONE = 'No publications to show';

    it('says so on the current tab once the read has answered', async () => {
      await settle();
      expect(empties()).toEqual(['', '']);

      await loadActive();
      expect(empties()).toEqual([NONE, '']);
    });

    it('says nothing on the current tab when it lists something', async () => {
      await loadActive([{ publicationId: 'p1', descs: [{ lang: 'en', title: 'NtM week 38' }] }]);
      expect(empties()).toEqual(['', '']);
    });

    it('says so for a year without publications, and not while the next year is read', async () => {
      await loadActive([{ publicationId: 'p1', descs: [{ lang: 'en', title: 'NtM week 38' }] }]);

      el().querySelectorAll<HTMLButtonElement>('.chip')[1].click();
      await settle();
      expect(empties()).toEqual(['', '']);
      historical().flush([]);
      await settle();
      expect(empties()).toEqual(['', NONE]);

      el().querySelectorAll<HTMLButtonElement>('.chip')[0].click();
      await settle();
      expect(empties()).toEqual(['', '']);
      historical().flush([{ publicationId: 'p2', descs: [{ lang: 'en', title: 'NtM' }] }]);
      await settle();
      expect(empties()).toEqual(['', '']);
    });

    it('says only that the read failed when it did', async () => {
      await settle();
      httpTesting
        .expectOne((r) => r.url.includes('/rest/public/v1/publication'))
        .flush('no', { status: 503, statusText: 'Service Unavailable' });
      await settle();
      expect(empties()).toEqual(['', '']);
      expect(notices()).toEqual(['Failed to load publications', '']);
    });
  });
});

// The tab and the period stand in the address, so Back from a publication the reader browsed finds
// them there, as a reload and a shared address do.
describe('PublicationsComponent — the tab and the period in the address', () => {
  @Component({ template: '' })
  class Browsed {}

  const YEAR_2024 = '/publications?tab=historical&from=2024-01-01&to=2024-12-31';
  let httpTesting: HttpTestingController;
  let harness: RouterTestingHarness;
  let page: PublicationsComponent;

  async function open(url: string) {
    TestBed.configureTestingModule({
      imports: [getTranslocoTestingModule()],
      providers: [
        provideTestNiordConfig(),
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([
          { path: 'publications', component: PublicationsComponent },
          { path: 'messages/details', component: Browsed },
        ]),
      ],
    });
    TestBed.inject(Router).setUpLocationChangeListener();
    httpTesting = TestBed.inject(HttpTestingController);
    harness = await RouterTestingHarness.create();
    page = await harness.navigateByUrl(url, PublicationsComponent);
    await answer();
  }

  /** Answers every read on its way with an empty list, and says which periods were asked for. */
  async function answer(): Promise<(string | null)[]> {
    await settle();
    const requests = httpTesting.match((r) => r.url === '/rest/public/v1/publications');
    requests.forEach((request) => request.flush([]));
    await settle();
    // The address is written by a navigation, which ends a task later.
    await new Promise((resolve) => setTimeout(resolve));
    await settle();
    return requests.map((request) => request.request.params.get('from'));
  }

  const path = () => TestBed.inject(Location).path();
  const tabs = () => [...harness.routeNativeElement!.querySelectorAll<HTMLElement>('[role="tab"]')];
  const selected = () => tabs().map((tab) => tab.getAttribute('aria-selected'));

  afterEach(() => httpTesting.verify());

  it('opens on the current publications when the address names nothing', async () => {
    await open('/publications');
    expect(selected()).toEqual(['true', 'false']);
    expect([page.startDate(), page.endDate()]).toEqual(['', '']);
    expect(path()).toBe('/publications');
  });

  it('writes the tab and the period into the address, in place', async () => {
    await open('/publications?lang=en');
    const navigate = vi.spyOn(TestBed.inject(Router), 'navigate');
    page.selectTab('historical');
    await answer();
    expect(path()).toBe('/publications?lang=en&tab=historical');

    page.setDateRange('2024-01-01', '2024-12-31');
    await answer();
    expect(path()).toBe('/publications?lang=en&tab=historical&from=2024-01-01&to=2024-12-31');
    for (const [, extras] of navigate.mock.calls) {
      expect(extras).toMatchObject({ replaceUrl: true, scroll: 'manual' });
    }

    page.setDateRange('', '');
    page.selectTab('active');
    await answer();
    expect(path()).toBe('/publications?lang=en');
  });

  // A date input reports every keystroke that leaves a whole date, so a year typed over another
  // arrives as 0002, 0020, 0202 and 2023. The address cannot name the first two.
  it('keeps the date in the field while another year is typed over it', async () => {
    await open(YEAR_2024);
    const [from, to] =
      harness.routeNativeElement!.querySelectorAll<HTMLInputElement>('input[type="date"]');
    const type = async (input: HTMLInputElement, value: string) => {
      input.value = value;
      input.dispatchEvent(new Event('change'));
      await answer();
    };

    for (const year of ['0002', '0020']) {
      await type(from, `${year}-01-01`);
      expect([from.value, to.value]).toEqual([`${year}-01-01`, '2024-12-31']);
      expect(path()).toBe(YEAR_2024);
    }
    await type(from, '0202-01-01');
    await type(from, '2023-01-01');
    expect([from.value, to.value]).toEqual(['2023-01-01', '2024-12-31']);
    expect(path()).toBe('/publications?tab=historical&from=2023-01-01&to=2024-12-31');

    await type(to, '0002-12-31');
    expect([from.value, to.value]).toEqual(['2023-01-01', '0002-12-31']);
    await type(to, '2023-12-31');
    expect(path()).toBe('/publications?tab=historical&from=2023-01-01&to=2023-12-31');

    // A date the reader clears leaves the address too.
    await type(from, '');
    expect([from.value, to.value]).toEqual(['', '2023-12-31']);
    expect(path()).toBe('/publications?tab=historical&to=2023-12-31');
  });

  it('returns to the tab and the year when the reader comes Back from a publication', async () => {
    await open('/publications');
    page.selectTab('historical');
    page.setDateRange('2024-01-01', '2024-12-31');
    await answer();

    await harness.navigateByUrl('/messages/details?publicationId=p-1', Browsed);
    TestBed.inject(Location).back();
    await vi.waitFor(() => expect(TestBed.inject(Router).url).toBe(YEAR_2024));
    const asked = await answer();

    expect(path()).toBe(YEAR_2024);
    expect(selected()).toEqual(['false', 'true']);
    const dates =
      harness.routeNativeElement!.querySelectorAll<HTMLInputElement>('input[type="date"]');
    expect([...dates].map((input) => input.value)).toEqual(['2024-01-01', '2024-12-31']);
    // 1 January 2024 in the deployment's zone: the year's own list is read again.
    expect(asked).toContain('1704063600000');
  });

  /**
   * Leaves for a publication and comes Back, with what the router then says: the place it puts the
   * page back to. The router's part is set up when an application starts, which none does here.
   */
  async function backTo(url: string, position: [number, number]) {
    await harness.navigateByUrl('/messages/details?publicationId=p-1', Browsed);
    const scrolled = vi
      .spyOn(TestBed.inject(ViewportScroller), 'scrollToPosition')
      .mockReturnValue();
    const router = TestBed.inject(Router);
    TestBed.inject(Location).back();
    await vi.waitFor(() => expect(router.url).toBe(url));
    (router.events as Subject<unknown>).next(
      new Scroll(new NavigationEnd(9, url, url), position, null),
    );
    await settle();
    page = harness.routeDebugElement!.componentInstance as PublicationsComponent;
    return scrolled;
  }

  // The router puts the page back as soon as the navigation ends, when the list is not there yet
  // and the page is too short to hold the place.
  it('returns to the place in the list once the list is there again', async () => {
    await open(YEAR_2024);
    const scrolled = await backTo(YEAR_2024, [0, 3000]);

    const requests = httpTesting.match((r) => r.url === '/rest/public/v1/publications');
    const [current, older] = [false, true].map(
      (period) => requests.find((request) => request.request.params.has('from') === period)!,
    );
    current.flush([]);
    await settle();
    expect(scrolled).not.toHaveBeenCalled();

    older.flush([]);
    await settle();
    expect(scrolled).toHaveBeenCalledExactlyOnceWith([0, 3000]);

    // Another year is another list: the page stays where the reader is.
    page.setDateRange('2023-01-01', '2023-12-31');
    await answer();
    expect(scrolled).toHaveBeenCalledOnce();
  });

  // The older publications are not read until a period is chosen, so they are not waited for.
  it('returns to the place in the list of the current publications', async () => {
    await open('/publications');
    const scrolled = await backTo('/publications', [0, 700]);
    expect(scrolled).not.toHaveBeenCalled();
    await answer();
    expect(scrolled).toHaveBeenCalledExactlyOnceWith([0, 700]);
  });

  it('goes back to the start when Downloads is pressed in the menu', async () => {
    await open(YEAR_2024);
    expect(selected()).toEqual(['false', 'true']);
    await harness.navigateByUrl('/publications', PublicationsComponent);
    await answer();
    expect(selected()).toEqual(['true', 'false']);
    expect([page.startDate(), page.endDate()]).toEqual(['', '']);
  });

  // An address is anybody's to write, and a day that does not exist is no bound: without one the
  // read would ask for every publication there is.
  it('passes over a tab and a day the address cannot mean', async () => {
    await open('/publications?tab=other&from=2024-13-40&to=yesterday');
    expect(selected()).toEqual(['true', 'false']);
    expect([page.startDate(), page.endDate()]).toEqual(['', '']);
  });
});
