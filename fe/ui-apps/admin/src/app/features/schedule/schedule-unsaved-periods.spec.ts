import { Component, input, output, signal } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideRouter, Router } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { type Observable, of, Subject, throwError } from 'rxjs';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../core/config/app-config.token';
import { DomainFacade } from '../../core/domain/facades/domain.facade';
import { LanguageService } from '../../core/main-shell/services/language.service';
import { LocaleFormatService } from '../../core/main-shell/services/locale-format.service';
import { NotificationService } from '../../core/notifications/notification.service';
import { BaseMapLayers } from '../../shared/components/ol-map/base-map-layers';
import { TreePicker } from '../../shared/components/tree-picker/tree-picker';
import { DatePicker } from '../../shared/forms/date-picker/date-picker';
import { TimeField } from '../../shared/forms/time-field/time-field';
import { provideNiordIcons } from '../../shared/icons/niord-icons';
import { DiscardConfirmService } from '../../shared/services/discard-confirm.service';
import { provideTestTransloco } from '../../shared/testing/transloco-testing';
import { provideTestSessionZone } from '../../shared/testing/zone-testing';
import { OlLayerSwitcher } from '@niord/map/ol-layer-switcher';
import { OlMap } from '@niord/map/ol-map';
import { OlAreasLayer } from '../messages/components/map-layers/ol-areas-layer';
import type { AreaRef } from '../messages/models/messages-filter-params.model';
import type { FiringAreaPeriods, FiringPeriod } from './models/firing-area-periods.model';
import scheduleRoutes from './schedule.routes';
import { ScheduleView } from './schedule-view';
import { ScheduleApiService } from './services/api/schedule-api.service';
import { FiringPeriodFormatter } from './services/firing-period-formatter';

@Component({ selector: 'app-ol-map', template: `<ng-content />` })
class StubOlMap {
  readonly view = input<unknown>();
  readonly controlTips = input<unknown>();
}
@Component({ selector: 'app-base-map-layers', template: `` })
class StubBaseMapLayers {
  readonly openSeaMap = input(false);
}
@Component({ selector: 'app-ol-areas-layer', template: `` })
class StubAreasLayer {
  readonly areas = input<unknown>();
  readonly name = input<string>();
  readonly fitExtent = input(false);
  readonly hovered = input<number | undefined>(undefined);
  readonly showInLayerSwitcher = input(false);
}
@Component({ selector: 'app-ol-layer-switcher', template: `` })
class StubLayerSwitcher {
  readonly title = input<string>();
}
@Component({ selector: 'app-tree-picker', template: `` })
class StubTreePicker {
  readonly header = input<string>();
  readonly entities = input<readonly unknown[]>([]);
  readonly selectedIds = input<readonly number[]>([]);
  readonly selectionChange = output<readonly AreaRef[]>();
  toggle(): void {
    /* the popover itself has its own spec */
  }
}
@Component({ template: `elsewhere` })
class Elsewhere {}

const named = (id: number, name: string, parent?: AreaRef): AreaRef => ({
  id,
  parent,
  descs: [{ lang: 'en', name }],
});
const ROOT = named(10, 'Waters');
const NORTH = named(20, 'North', ROOT);
const SOUTH = named(21, 'South', ROOT);
const ALPHA = named(31, 'Alpha', NORTH);
const BRAVO = named(32, 'Bravo', NORTH);
const CHARLIE = named(33, 'Charlie', SOUTH);

interface SearchArgs {
  readonly date: number;
  readonly query?: string;
}

const fap = (area: AreaRef, firingPeriods: readonly FiringPeriod[] = []): FiringAreaPeriods => ({
  area,
  firingPeriods,
});

/** The page behind its real route, with its real state and row editors; only the map is a stub. */
async function setup() {
  // The question's answers, given one at a time by the test.
  const answers: ((discard: boolean) => void)[] = [];
  const confirmDiscard = vi.fn(
    () => new Promise<boolean>((resolve) => answers.push((discard) => resolve(discard))),
  );
  const search = vi.fn(
    ({ query }: SearchArgs): Observable<readonly FiringAreaPeriods[]> =>
      of(
        [ALPHA, BRAVO, CHARLIE]
          .filter((a) => !query || a.descs![0].name!.toLowerCase().includes(query))
          .map((a) => fap(a)),
      ),
  );
  const capabilities = signal({ firingSchedule: true });
  const update = vi.fn((saved: FiringAreaPeriods): Observable<FiringAreaPeriods> => of(saved));
  TestBed.configureTestingModule({
    providers: [
      provideRouter([
        { path: 'elsewhere', component: Elsewhere },
        { path: 'schedule', children: scheduleRoutes },
      ]),
      {
        provide: APP_CONFIG,
        useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {}, map: {} },
      },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      provideNiordIcons(),
      provideTestSessionZone('Europe/Lisbon'),
      {
        provide: DomainFacade,
        useValue: {
          capabilities,
          mapDefaults: signal({ center: undefined, zoom: undefined }),
        },
      },
      { provide: LanguageService, useValue: { selectedLanguage: signal('en') } },
      {
        provide: LocaleFormatService,
        useValue: {
          uses12HourClock: () => false,
          formatTime: () => '',
          formatDate: (d: Date) => `${d.getFullYear()}-${d.getMonth() + 1}-${d.getDate()}`,
          sessionTimeZone: () => 'Europe/Lisbon',
        },
      },
      {
        provide: FiringPeriodFormatter,
        useValue: { format: (p: FiringPeriod) => `period ${p.id}`, formatInstant: () => '' },
      },
      {
        provide: NotificationService,
        useValue: { success: vi.fn(), warn: vi.fn(), error: vi.fn() },
      },
      { provide: DiscardConfirmService, useValue: { confirmDiscard } },
      {
        provide: ScheduleApiService,
        useValue: { searchFiringAreaPeriods: search, updateFiringAreaPeriods: update },
      },
    ],
  });
  TestBed.overrideComponent(ScheduleView, {
    remove: { imports: [OlMap, BaseMapLayers, OlAreasLayer, OlLayerSwitcher, TreePicker] },
    add: {
      imports: [StubOlMap, StubBaseMapLayers, StubAreasLayer, StubLayerSwitcher, StubTreePicker],
    },
  });

  const harness = await RouterTestingHarness.create('/elsewhere');
  await harness.navigateByUrl('/schedule');
  const host = harness.fixture.nativeElement as HTMLElement;
  const debug = harness.fixture.debugElement;

  /** Past the search's debounce, with the page rendered before and after. */
  async function settle(): Promise<void> {
    harness.detectChanges();
    await vi.advanceTimersByTimeAsync(300);
    harness.detectChanges();
  }
  async function answer(discard: boolean): Promise<void> {
    harness.detectChanges(); // the page is rendered while the question is open
    answers.shift()?.(discard);
    await settle();
  }
  const row = (name: string): HTMLElement | undefined =>
    [...host.querySelectorAll<HTMLElement>('tbody tr')].find((tr) =>
      tr.querySelector('app-time-schedule-editor') ? tr.textContent?.includes(name) : false,
    );
  const pencil = (name: string): HTMLButtonElement =>
    row(name)!.querySelector<HTMLButtonElement>('[aria-label="schedule.editor.edit"]')!;
  const isOpen = (name: string): boolean => !!row(name)?.querySelector('app-time-field');
  const button = (within: HTMLElement, text: string): HTMLButtonElement =>
    [...within.querySelectorAll('button')].find((b) => b.textContent?.includes(text))!;
  function type(name: string, hour: number): void {
    const field = debug
      .queryAll(By.directive(TimeField))
      .find((f) => row(name)!.contains(f.nativeElement as Node))!;
    (field.componentInstance as TimeField).value.set(new Date(2026, 0, 1, hour, 0, 0, 0));
    harness.detectChanges();
  }
  function open(name: string): void {
    pencil(name).click();
    harness.detectChanges();
  }
  /** The start time the row's first line shows, as an hour. */
  const typedHour = (name: string): number | undefined => {
    const field = debug
      .queryAll(By.directive(TimeField))
      .find((f) => row(name)?.contains(f.nativeElement as Node));
    return (field?.componentInstance as TimeField | undefined)?.value()?.getHours();
  };
  function filter(text: string): void {
    const field = host.querySelector<HTMLInputElement>('input[type="search"]')!;
    field.value = text;
    field.dispatchEvent(new Event('input'));
  }
  const press = (label: string): void =>
    host.querySelector<HTMLButtonElement>(`[aria-label="${label}"]`)!.click();
  const picker = () =>
    debug.query(By.directive(StubTreePicker)).componentInstance as StubTreePicker;
  const datePicker = () => debug.query(By.directive(DatePicker)).componentInstance as DatePicker;
  const searchedDays = () => search.mock.calls.map(([args]) => new Date(args.date).getDate());

  await settle();
  return {
    harness,
    host,
    capabilities,
    search,
    update,
    confirmDiscard,
    settle,
    answer,
    row,
    pencil,
    isOpen,
    button,
    type,
    open,
    typedHour,
    filter,
    press,
    picker,
    datePicker,
    searchedDays,
  };
}

/** A reload or tab close: the browser asks only when the handler prevents the default. */
function unloadIsHeld(): boolean {
  const event = new Event('beforeunload', { cancelable: true });
  window.dispatchEvent(event);
  return event.defaultPrevented;
}

describe('Firing schedule: typed periods that are not saved', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date(2026, 5, 15, 9, 0));
  });
  afterEach(() => {
    TestBed.inject(HttpTestingController)
      .match(() => true)
      .forEach((req) => !req.cancelled && req.flush([]));
    vi.useRealTimers();
  });

  it('asks before another day is shown, and keeps the day and the row on No', async () => {
    const page = await setup();
    page.open('Alpha');
    page.type('Alpha', 8);

    page.press('schedule.nextDay');
    await page.settle();
    expect(page.confirmDiscard).toHaveBeenCalledTimes(1);
    expect(page.searchedDays()).toEqual([15]);

    await page.answer(false);
    expect(page.searchedDays()).toEqual([15]);
    expect(page.typedHour('Alpha')).toBe(8);
  });

  it('shows the other day on Yes, with the row closed', async () => {
    const page = await setup();
    page.open('Alpha');
    page.type('Alpha', 8);

    page.press('schedule.previousDay');
    await page.answer(true);
    expect(page.confirmDiscard).toHaveBeenCalledTimes(1);
    expect(page.searchedDays()).toEqual([15, 14]);
    expect(page.isOpen('Alpha')).toBe(false);
  });

  it('asks before a day picked in the calendar, and the date field shows the old day again on No', async () => {
    const page = await setup();
    page.open('Alpha');
    page.type('Alpha', 8);

    page.datePicker().value.set(new Date(2026, 5, 20));
    await page.settle();
    expect(page.confirmDiscard).toHaveBeenCalledTimes(1);

    await page.answer(false);
    expect(page.datePicker().value()?.getDate()).toBe(15);
    expect(page.searchedDays()).toEqual([15]);
    expect(page.typedHour('Alpha')).toBe(8);

    // The day already shown changes nothing, so it asks nothing.
    page.datePicker().value.set(new Date(2026, 5, 15));
    await page.settle();
    expect(page.confirmDiscard).toHaveBeenCalledTimes(1);
    expect(page.typedHour('Alpha')).toBe(8);
  });

  it('asks before the chosen areas change, and the picker shows the old choice again on No', async () => {
    const page = await setup();
    page.open('Alpha');
    page.type('Alpha', 8);

    page.picker().selectionChange.emit([SOUTH]);
    await page.settle();
    expect(page.confirmDiscard).toHaveBeenCalledTimes(1);
    expect(page.search).toHaveBeenCalledTimes(1);
    // The ticked box stands while the question is open, so No has something to take back.
    expect(page.picker().selectedIds()).toEqual([21]);

    await page.answer(false);
    expect(page.picker().selectedIds()).toEqual([]);
    expect(page.search).toHaveBeenCalledTimes(1);
    expect(page.typedHour('Alpha')).toBe(8);

    page.picker().selectionChange.emit([SOUTH]);
    await page.answer(true);
    expect(page.picker().selectedIds()).toEqual([21]);
    expect(page.search).toHaveBeenCalledTimes(2);
    expect(page.isOpen('Alpha')).toBe(false);
  });

  it('asks before a chosen area is taken out by its chip or by the cross', async () => {
    const page = await setup();
    page.picker().selectionChange.emit([SOUTH]);
    await page.settle();
    page.open('Alpha');
    page.type('Alpha', 8);

    page.host.querySelector<HTMLButtonElement>('.chip.is-active')!.click();
    await page.answer(false);
    expect(page.confirmDiscard).toHaveBeenCalledTimes(1);
    expect(page.host.querySelector('.chip.is-active')).not.toBeNull();

    page.press('common.clearFilter');
    await page.answer(true);
    expect(page.confirmDiscard).toHaveBeenCalledTimes(2);
    expect(page.host.querySelector('.chip.is-active')).toBeNull();
    expect(page.isOpen('Alpha')).toBe(false);
  });

  it('asks before the page is left by a link, and stays on No', async () => {
    const page = await setup();
    const router = TestBed.inject(Router);
    page.open('Alpha');
    page.type('Alpha', 8);

    const leaving = router.navigateByUrl('/elsewhere');
    await page.settle();
    expect(page.confirmDiscard).toHaveBeenCalledTimes(1);
    await page.answer(false);
    expect(await leaving).toBe(false);
    expect(router.url).toBe('/schedule');
    expect(page.typedHour('Alpha')).toBe(8);

    const leavingAgain = router.navigateByUrl('/elsewhere');
    await page.settle();
    await page.answer(true);
    expect(await leavingAgain).toBe(true);
    expect(router.url).toBe('/elsewhere');
  });

  it('the Back button while a question is open does not open a second one', async () => {
    const page = await setup();
    const router = TestBed.inject(Router);
    page.open('Alpha');
    page.type('Alpha', 8);

    page.datePicker().value.set(new Date(2026, 5, 20));
    await page.settle();
    const leaving = router.navigateByUrl('/elsewhere');
    await page.settle();
    expect(page.confirmDiscard).toHaveBeenCalledTimes(1);

    await page.answer(false);
    expect(await leaving).toBe(false);
    expect(page.datePicker().value()?.getDate()).toBe(15);
    expect(page.typedHour('Alpha')).toBe(8);
  });

  it('holds a reload while a period is typed, and not after it is saved', async () => {
    const page = await setup();
    expect(unloadIsHeld()).toBe(false);
    page.open('Alpha');
    expect(unloadIsHeld()).toBe(false);
    page.type('Alpha', 8);
    expect(unloadIsHeld()).toBe(true);

    page.button(page.row('Alpha')!, 'schedule.editor.save').click();
    await page.settle();
    expect(page.update).toHaveBeenCalledTimes(1);
    expect(unloadIsHeld()).toBe(false);
  });

  it('keeps the typed row when another domain is chosen and the browser is told to stay', async () => {
    const page = await setup();
    page.open('Alpha');
    page.type('Alpha', 8);

    // The header takes the new domain into the session before the browser asks about the reload.
    page.capabilities.set({ firingSchedule: false });
    page.harness.detectChanges();
    expect(unloadIsHeld()).toBe(true);
    await page.settle();
    expect(page.typedHour('Alpha')).toBe(8);
    expect(page.row('Bravo')).toBeUndefined();

    // Back in the first domain the row still is as typed, among the day's others.
    page.capabilities.set({ firingSchedule: true });
    await page.settle();
    expect(page.typedHour('Alpha')).toBe(8);
    expect(page.row('Bravo')).toBeDefined();
  });

  it('shows no table in a domain without a firing schedule once nothing typed is left', async () => {
    const page = await setup();
    page.open('Alpha');
    page.capabilities.set({ firingSchedule: false });
    await page.settle();
    expect(page.host.querySelector('table')).toBeNull();

    page.capabilities.set({ firingSchedule: true });
    await page.settle();
    page.open('Alpha');
    page.type('Alpha', 8);
    page.capabilities.set({ firingSchedule: false });
    await page.settle();
    page.button(page.row('Alpha')!, 'schedule.editor.save').click();
    await page.settle();
    expect(page.host.querySelector('table')).toBeNull();
    expect(page.host.textContent).toContain('schedule.noFiringSchedule');
  });

  it('asks nothing when no row holds a typed period', async () => {
    const page = await setup();
    page.open('Alpha');
    page.press('schedule.nextDay');
    await page.settle();
    page.picker().selectionChange.emit([SOUTH]);
    await page.settle();
    expect(await TestBed.inject(Router).navigateByUrl('/elsewhere')).toBe(true);
    expect(page.confirmDiscard).not.toHaveBeenCalled();
  });

  it('typing in the name filter keeps the open row and what was typed, also of an area the filter leaves out', async () => {
    const page = await setup();
    page.open('Bravo');
    page.type('Bravo', 8);

    page.filter('bravo');
    await page.settle();
    expect(page.row('Alpha')).toBeUndefined();
    expect(page.typedHour('Bravo')).toBe(8);

    page.filter('alpha');
    await page.settle();
    expect(page.typedHour('Bravo')).toBe(8);
    // It stands with its own waters, whose heading is shown once.
    expect(page.host.querySelectorAll('tbody th')).toHaveLength(1);

    page.filter('charlie');
    await page.settle();
    expect(page.row('Alpha')).toBeUndefined();
    expect(page.row('Charlie')).toBeDefined();
    expect(page.typedHour('Bravo')).toBe(8);
    expect(page.confirmDiscard).not.toHaveBeenCalled();

    // Saved, the row stands until the next search and then follows the filter.
    page.button(page.row('Bravo')!, 'schedule.editor.save').click();
    await page.settle();
    expect(page.row('Bravo')).toBeDefined();
    page.filter('charli');
    await page.settle();
    expect(page.row('Bravo')).toBeUndefined();
  });

  it('keeps the open row when the search of the name filter fails, beside the error', async () => {
    const page = await setup();
    page.open('Bravo');
    page.type('Bravo', 8);

    page.search.mockReturnValueOnce(throwError(() => new Error('down')));
    page.filter('alpha');
    await page.settle();
    expect(page.host.querySelector('app-error-banner')).not.toBeNull();
    expect(page.row('Alpha')).toBeUndefined();
    expect(page.typedHour('Bravo')).toBe(8);

    page.button(page.host.querySelector('app-error-banner')!, 'common.retry').click();
    await page.settle();
    expect(page.host.querySelector('app-error-banner')).toBeNull();
    expect(page.row('Alpha')).toBeDefined();
    expect(page.typedHour('Bravo')).toBe(8);
  });

  it('no row can be opened while the rows still are the ones of the day before', async () => {
    const page = await setup();
    const nextDay = new Subject<readonly FiringAreaPeriods[]>();
    page.search.mockReturnValueOnce(nextDay);
    page.press('schedule.nextDay');
    await page.settle();
    expect(page.pencil('Alpha').disabled).toBe(true);

    nextDay.next([fap(ALPHA)]);
    await page.settle();
    expect(page.pencil('Alpha').disabled).toBe(false);
  });

  it('a save that answers after another day was opened leaves the periods typed there', async () => {
    const page = await setup();
    const saved = new Subject<FiringAreaPeriods>();
    page.update.mockReturnValueOnce(saved);
    page.open('Alpha');
    page.type('Alpha', 8);
    page.button(page.row('Alpha')!, 'schedule.editor.save').click();
    page.press('schedule.nextDay');
    await page.answer(true);

    page.open('Alpha');
    page.type('Alpha', 14);
    saved.next(fap(ALPHA, [{ id: 7 }]));
    await page.settle();
    expect(page.typedHour('Alpha')).toBe(14);
  });

  it('a list read before a save was answered does not empty the saved row', async () => {
    const page = await setup();
    const older = new Subject<readonly FiringAreaPeriods[]>();
    const saved = new Subject<FiringAreaPeriods>();
    page.open('Alpha');
    page.type('Alpha', 8);
    page.search.mockReturnValueOnce(older);
    page.filter('alp');
    await page.settle();
    page.update.mockReturnValueOnce(saved);
    page.button(page.row('Alpha')!, 'schedule.editor.save').click();
    const searches = page.search.mock.calls.length;

    // The save is answered first, and the list is read anew: the first read may not hold it.
    page.search.mockReturnValueOnce(of([fap(ALPHA, [{ id: 7 }])]));
    saved.next(fap(ALPHA, [{ id: 7 }]));
    await page.settle();
    older.next([fap(ALPHA)]);
    await page.settle();
    expect(page.row('Alpha')!.textContent).toContain('period 7');
    expect(page.search).toHaveBeenCalledTimes(searches + 1);
    expect(page.search.mock.lastCall?.[0].query).toBe('alp');
  });

  it('a save answered while no list is being read reads none', async () => {
    const page = await setup();
    page.open('Alpha');
    page.type('Alpha', 8);
    const searches = page.search.mock.calls.length;
    page.button(page.row('Alpha')!, 'schedule.editor.save').click();
    await page.settle();
    expect(page.isOpen('Alpha')).toBe(false);
    expect(page.search).toHaveBeenCalledTimes(searches);
  });

  it('a row opened while an earlier save still runs can be typed in', async () => {
    const page = await setup();
    page.update.mockReturnValueOnce(new Subject<FiringAreaPeriods>());
    page.open('Alpha');
    page.type('Alpha', 8);
    page.button(page.row('Alpha')!, 'schedule.editor.save').click();
    page.press('schedule.nextDay');
    await page.answer(true);

    page.open('Alpha');
    expect(page.row('Alpha')!.querySelector('app-time-field button')!.matches(':disabled')).toBe(
      false,
    );
  });
});
