import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Location } from '@angular/common';
import { Component, NO_ERRORS_SCHEMA } from '@angular/core';
import { provideRouter, Router } from '@angular/router';
import { TranslocoService } from '@jsverse/transloco';
import { MainMenuComponent } from './main-menu.component';
import { AppConfigService } from '../../../core/services/app-config.service';
import {
  provideTestNiordConfig,
  getTranslocoTestingModule,
  TEST_CONFIG,
} from '../../../testing/test-config';
import { FakeResizeObserver } from '../../../testing/fake-resize-observer';

/** The four navigation links, each with the key that has to be its accessible name. */
const MENU = [
  ['/messages/details', 'MENU_DETAILS'],
  ['/messages/table', 'MENU_TABLE'],
  ['/messages/map', 'MENU_MAP'],
  ['/publications', 'MENU_DOWNLOADS'],
] as const;

/** The language buttons, each with the name a screen reader computes for it. */
function languageButtonsOf(fixture: ComponentFixture<MainMenuComponent>) {
  const buttons = Array.from(
    (fixture.nativeElement as HTMLElement).querySelectorAll('nav button'),
  ) as HTMLButtonElement[];
  return buttons.map((button) => ({
    // No aria-label, so the name is the flag's alternative text, or the text of a button with
    // no flag in it.
    ariaLabel: button.getAttribute('aria-label'),
    name: button.querySelector('img')?.getAttribute('alt') ?? button.textContent!.trim(),
    flag: button.querySelector('img')?.getAttribute('src') ?? null,
    lang: button.getAttribute('lang'),
    pressed: button.getAttribute('aria-pressed'),
  }));
}

describe('MainMenuComponent', () => {
  let component: MainMenuComponent;
  let fixture: ComponentFixture<MainMenuComponent>;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [MainMenuComponent, getTranslocoTestingModule()],
      providers: [provideTestNiordConfig(), provideRouter([])],
      schemas: [NO_ERRORS_SCHEMA],
    }).compileComponents();
    fixture = TestBed.createComponent(MainMenuComponent);
    component = fixture.componentInstance;
    fixture.detectChanges();
  });

  it('should expose languages from config', () => {
    expect(component.languages()).toEqual(['en', 'zz']);
  });

  it('should expose current language', () => {
    expect(component.currentLang()).toBe('en');
  });

  it('should name the deployment mode the backend reported', () => {
    const appConfig = TestBed.inject(AppConfigService);
    for (const [mode, badge] of [
      ['development', 'DEVELOPMENT'],
      ['test', 'TEST'],
      ['staging', 'STAGING'],
    ]) {
      appConfig.applyExecutionMode(mode);
      expect(component.modeText()).toBe(badge);
    }
  });

  it('should show no badge on a production deployment or with no mode at all', () => {
    const appConfig = TestBed.inject(AppConfigService);
    for (const mode of ['production', 'PRODUCTION', '', '   ']) {
      appConfig.applyExecutionMode(mode);
      expect(component.modeText()).toBeNull();
    }
  });

  it('should name the mode trimmed and in upper case', () => {
    const appConfig = TestBed.inject(AppConfigService);
    appConfig.applyExecutionMode(' Test ');
    expect(component.modeText()).toBe('TEST');
    appConfig.applyExecutionMode('test-p');
    expect(component.modeText()).toBe('TEST-P');
  });

  // The ribbon and the map's watermark show on one decision, the backend's where it reports
  // one; the mode is only the ribbon's words.
  it("should show the badge exactly when the backend's decision says so", () => {
    const appConfig = TestBed.inject(AppConfigService);
    appConfig.applyExecutionMode('staging');
    appConfig.applyNonProduction(false);
    expect(component.modeText()).toBeNull();

    appConfig.applyNonProduction(true);
    expect(component.modeText()).toBe('STAGING');
  });

  it('should say TEST when the backend says test data but names no other mode', () => {
    const appConfig = TestBed.inject(AppConfigService);
    appConfig.applyNonProduction(true);
    for (const mode of ['', 'production']) {
      appConfig.applyExecutionMode(mode);
      expect(component.modeText()).toBe('TEST');
    }
  });

  it('should draw the ribbon when the decision arrives late, and take it away again', () => {
    const appConfig = TestBed.inject(AppConfigService);
    const host = fixture.nativeElement as HTMLElement;
    appConfig.applyExecutionMode('production');
    fixture.detectChanges();
    expect(host.querySelector('.execution-mode')).toBeNull();

    appConfig.applyExecutionMode('test');
    appConfig.applyNonProduction(true);
    fixture.detectChanges();
    expect(host.querySelector('.execution-mode')?.textContent?.trim()).toBe('TEST');

    appConfig.applyNonProduction(false);
    fixture.detectChanges();
    expect(host.querySelector('.execution-mode')).toBeNull();
  });

  it('names every navigation link by its own menu text', () => {
    const transloco = TestBed.inject(TranslocoService);
    const links = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('nav a'),
    ) as HTMLAnchorElement[];

    expect(links).toHaveLength(MENU.length);
    for (const [index, [path, key]] of MENU.entries()) {
      // The icon is aria-hidden, so the label is the whole of the link's accessible name.
      expect(links[index].getAttribute('href')).toBe(path);
      expect(links[index].textContent!.trim()).toBe(transloco.translate(key));
    }
  });

  // The narrow viewport is where a hidden label would take the name with it: `hidden` is
  // `display: none`, which takes the label out of the accessibility tree as well as out of sight,
  // leaving a link with nothing but a decorative icon in it. `sr-only` hides it from the eye
  // alone. jsdom applies no stylesheet and computes no accessible name, so the class list is what
  // the assertion reaches.
  it('hides each label from the eye and never from a screen reader', () => {
    const labels = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('nav a span'),
    ) as HTMLElement[];

    expect(labels).toHaveLength(MENU.length);
    for (const label of labels) {
      const classes = label.className.split(/\s+/);
      expect(classes).toContain('sr-only');
      expect(classes).toContain('sm:not-sr-only');
      expect(classes).not.toContain('hidden');
    }
  });

  it('should delegate setLanguage to LanguageService', () => {
    component.setLanguage('zz');
    expect(component.currentLang()).toBe('zz');
  });

  function languageButtons() {
    return languageButtonsOf(fixture);
  }

  // A reader who does not read the page's language looks for their own by the way they write
  // it, and a screen reader says it in that language's voice; "Switch to da" gave neither.
  it('names each language in that language, and marks the button as that language', () => {
    expect(languageButtons()).toEqual([
      {
        ariaLabel: null,
        name: 'English',
        flag: 'assets/img/flags/en.png',
        lang: 'en',
        pressed: 'true',
      },
      {
        ariaLabel: null,
        name: 'Pseudo-English',
        flag: null,
        lang: 'zz',
        pressed: 'false',
      },
    ]);
  });

  // The flag of the active language is drawn brighter, which a screen reader cannot see and a
  // reader who cannot tell the two shades apart does not either.
  it('says which language the page is in by the pressed state, and moves it on a switch', () => {
    component.setLanguage('zz');
    TestBed.tick();
    expect(languageButtons().map((button) => button.pressed)).toEqual(['false', 'true']);
  });

  // Whether every control is on top is a question of layout, which jsdom does not do; the
  // layout check (npm run layout:info) answers it in a browser. What is asserted here
  // is the structure that answer rests on: a bar that grows instead of clipping, pinned by the
  // stylesheet rather than fixed, with a host that draws no box to pin it against.
  it('lets the bar grow with its items instead of holding them to one fixed row', () => {
    const host = fixture.nativeElement as HTMLElement;
    const nav = host.querySelector('nav')!;
    const classes = nav.className.split(/\s+/);

    expect(host.classList).toContain('contents');
    expect(classes).toContain('menu-bar');
    for (const pinned of ['fixed', 'h-10', 'max-w-3xl']) {
      expect(classes).not.toContain(pinned);
    }
    expect(nav.querySelector('.max-w-3xl')).toBeNull();
  });

  it('publishes the height of the bar for the filter bar and the scroll padding', () => {
    vi.stubGlobal('ResizeObserver', FakeResizeObserver);
    const root = document.documentElement;
    try {
      const measured = TestBed.createComponent(MainMenuComponent);
      TestBed.tick();
      // Two rows: the flags wrapped under the links.
      FakeResizeObserver.last!.report({ borderBoxSize: [{ blockSize: 80, inlineSize: 320 }] });
      expect(root.style.getPropertyValue('--niord-menu-bar-height')).toBe('80px');

      measured.destroy();
      expect(root.style.getPropertyValue('--niord-menu-bar-height')).toBe('');
    } finally {
      vi.unstubAllGlobals();
      FakeResizeObserver.last = undefined;
      root.style.removeProperty('--niord-menu-bar-height');
    }
  });
});

// A flag path is never made up from a language code: a language the build ships no flag for
// would be a broken image. Its button carries its name as text instead, and one the build names
// no label for, its code.
describe('MainMenuComponent — a language the build ships no flag for', () => {
  it('names the language in text, by its label or else its code, and draws no image', async () => {
    await TestBed.configureTestingModule({
      imports: [MainMenuComponent, getTranslocoTestingModule()],
      providers: [
        provideTestNiordConfig({
          languages: ['en', 'da', 'de'],
          languageOptions: [
            TEST_CONFIG.languageOptions[0],
            { value: 'da', label: 'Dansk', locale: 'da' },
          ],
        }),
        provideRouter([]),
      ],
      schemas: [NO_ERRORS_SCHEMA],
    }).compileComponents();
    const fixture = TestBed.createComponent(MainMenuComponent);
    fixture.detectChanges();

    expect(
      languageButtonsOf(fixture).map(({ name, flag, lang }) => ({ name, flag, lang })),
    ).toEqual([
      { name: 'English', flag: 'assets/img/flags/en.png', lang: 'en' },
      { name: 'Dansk', flag: null, lang: 'da' },
      { name: 'de', flag: null, lang: 'de' },
    ]);
  });
});

// A publication browsed in one view is browsed in the next: the three message views keep it, so
// a change of view does not drop the reader back on the current list. Only that one parameter
// is carried, and never to the Downloads page.
describe('MainMenuComponent — while a publication is browsed', () => {
  @Component({ template: '' })
  class Page {}

  async function menuAt(url: string) {
    await TestBed.configureTestingModule({
      imports: [MainMenuComponent, getTranslocoTestingModule()],
      providers: [provideTestNiordConfig(), provideRouter([{ path: '**', component: Page }])],
      schemas: [NO_ERRORS_SCHEMA],
    }).compileComponents();
    const fixture = TestBed.createComponent(MainMenuComponent);
    await TestBed.inject(Router).navigateByUrl(url);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
    const links = Array.from(
      (fixture.nativeElement as HTMLElement).querySelectorAll('nav a'),
    ) as HTMLAnchorElement[];
    return links.map((link) => ({
      href: link.getAttribute('href'),
      current: link.getAttribute('aria-current'),
    }));
  }

  it('keeps the publication on the three message views and not on Downloads', async () => {
    expect(await menuAt('/messages/details?publicationId=p-1&lang=da')).toEqual([
      { href: '/messages/details?publicationId=p-1', current: 'page' },
      { href: '/messages/table?publicationId=p-1', current: null },
      { href: '/messages/map?publicationId=p-1', current: null },
      { href: '/publications', current: null },
    ]);
  });

  it('carries no query while no publication is browsed', async () => {
    expect((await menuAt('/messages/table')).map((link) => link.href)).toEqual(
      MENU.map(([path]) => path),
    );
  });

  it('carries no query from a page that is not a message view', async () => {
    expect((await menuAt('/publications?publicationId=p-1')).map((link) => link.href)).toEqual(
      MENU.map(([path]) => path),
    );
  });
});

// A link names a language in the address. Once the reader has chosen another on the switcher the
// address must not go on naming the first, or a reload would undo the choice.
describe('MainMenuComponent — a language chosen on a page whose address names one', () => {
  @Component({ template: '' })
  class Page {}

  afterEach(() => localStorage.removeItem('niord-info.language'));

  async function chooseAt(url: string) {
    await TestBed.configureTestingModule({
      imports: [MainMenuComponent, getTranslocoTestingModule()],
      providers: [provideTestNiordConfig(), provideRouter([{ path: '**', component: Page }])],
      schemas: [NO_ERRORS_SCHEMA],
    }).compileComponents();
    const fixture = TestBed.createComponent(MainMenuComponent);
    const router = TestBed.inject(Router);
    await router.navigateByUrl(url);
    const navigate = vi.spyOn(router, 'navigate');
    fixture.detectChanges();
    (fixture.nativeElement as HTMLElement)
      .querySelectorAll<HTMLButtonElement>('nav button')[1]
      .click();
    await fixture.whenStable();
    return { fixture, navigate, path: TestBed.inject(Location).path(true) };
  }

  it('takes the language out of the address and keeps the rest of it', async () => {
    const { fixture, navigate, path } = await chooseAt(
      '/messages/table?lang=en&publicationId=p-1&language=en#top',
    );
    expect(fixture.componentInstance.currentLang()).toBe('zz');
    expect(path).toBe('/messages/table?publicationId=p-1#top');
    // In place: no step of its own for Back, and the page stays where it is scrolled to.
    expect(navigate.mock.lastCall?.[1]).toMatchObject({ replaceUrl: true, scroll: 'manual' });
  });

  it('leaves an address that names no language alone', async () => {
    const { navigate, path } = await chooseAt('/messages/table?publicationId=p-1');
    expect(navigate).not.toHaveBeenCalled();
    expect(path).toBe('/messages/table?publicationId=p-1');
  });
});
