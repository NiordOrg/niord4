import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';

import type { LanguageOption } from '../../models/main.models';
import { pressWithKey } from '../../testing/button-testing';
import { LanguageToggle } from './language-toggle';

const DANISH: LanguageOption = { label: 'Dansk', value: 'da', locale: 'da' };
const ENGLISH: LanguageOption = { label: 'English', value: 'en', locale: 'en-GB' };
/** A content language the build does not name: its label is its code. */
const UNNAMED: LanguageOption = { label: 'KL', value: 'kl', locale: 'kl' };
/** A language the build ships a flag for. */
const FLAGGED: LanguageOption = { ...ENGLISH, flagPath: 'assets/img/flags/en.png' };

/** The text a sighted reader sees on a button: its own text, without the screen-reader name. */
function visibleText(button: HTMLButtonElement): string {
  return Array.from(button.childNodes)
    .filter((node) => node.nodeType === Node.TEXT_NODE)
    .map((node) => node.textContent ?? '')
    .join('')
    .trim();
}

@Component({
  imports: [LanguageToggle],
  template: `<app-language-toggle
    [languages]="languages()"
    [value]="value()"
    label="Message language"
    (valueChange)="changes.push($event)"
  />`,
})
class Host {
  readonly languages = signal<readonly LanguageOption[]>([DANISH, ENGLISH]);
  readonly value = signal('da');
  readonly changes: string[] = [];
}

@Component({
  imports: [LanguageToggle],
  template: `<app-language-toggle [languages]="languages" [(value)]="value" label="Language" />`,
})
class TwoWayHost {
  readonly languages = [DANISH, ENGLISH];
  readonly value = signal('da');
}

function setup(change: (host: Host) => void = () => undefined) {
  const fixture = TestBed.createComponent(Host);
  change(fixture.componentInstance);
  fixture.detectChanges();
  const root = fixture.nativeElement as HTMLElement;
  const buttons = () => Array.from(root.querySelectorAll<HTMLButtonElement>('button.seg-btn'));
  const button = (lang: string) => buttons().find((b) => b.dataset['lang'] === lang)!;
  return { fixture, host: fixture.componentInstance, root, buttons, button };
}

describe('LanguageToggle', () => {
  it('is the segmented control: a named group with one button per language, the code in capitals', () => {
    const { root, buttons } = setup();
    const group = root.querySelector('.seg')!;
    expect(group.getAttribute('role')).toBe('group');
    expect(group.getAttribute('aria-label')).toBe('Message language');
    expect(buttons().map(visibleText)).toEqual(['DA', 'EN']);
    expect(buttons().every((b) => b.type === 'button')).toBe(true);
  });

  it('marks the chosen language as pressed, for the eye and for a screen reader', () => {
    const { button } = setup();
    expect(button('da').classList).toContain('is-active');
    expect(button('da').getAttribute('aria-pressed')).toBe('true');
    expect(button('en').classList).not.toContain('is-active');
    expect(button('en').getAttribute('aria-pressed')).toBe('false');
  });

  it('carries the state on the class alone, with no inline colour', () => {
    const { buttons } = setup();
    expect(buttons().every((b) => b.getAttribute('style') === null)).toBe(true);
  });

  it('follows the value it is given', async () => {
    const { fixture, host, button } = setup();
    host.value.set('en');
    await fixture.whenStable();
    expect(button('en').getAttribute('aria-pressed')).toBe('true');
    expect(button('da').getAttribute('aria-pressed')).toBe('false');
    expect(button('da').classList).not.toContain('is-active');
  });

  it('emits the language a click asks for, and leaves the value to the caller', () => {
    const { host, button } = setup();
    button('en').click();
    expect(host.changes).toEqual(['en']);
    // The host did not take the change, so the toggle still shows what it was given.
    expect(button('da').getAttribute('aria-pressed')).toBe('true');
  });

  it('emits nothing for the language already chosen', () => {
    const { host, button } = setup();
    button('da').click();
    expect(host.changes).toEqual([]);
  });

  it('works from the keyboard', () => {
    const { host, button } = setup();
    pressWithKey(button('en'), 'Enter');
    pressWithKey(button('en'), ' ');
    expect(host.changes).toEqual(['en', 'en']);
  });

  it("names a button by its code and the language's own name, in that language", () => {
    const { button } = setup();
    const name = button('da').querySelector('.sr-only')!;
    expect(name.textContent).toBe('Dansk');
    expect(name.getAttribute('lang')).toBe('da');
    expect(button('da').textContent?.replace(/\s+/g, ' ').trim()).toBe('DA Dansk');
    expect(button('da').getAttribute('aria-label')).toBeNull();
  });

  it('names a language the build knows only by its code once, not twice', () => {
    const { button } = setup((host) => host.languages.set([DANISH, UNNAMED]));
    expect(button('kl').querySelector('.sr-only')).toBeNull();
    expect(button('kl').textContent?.trim()).toBe('KL');
  });

  it('shows the flag the build ships before the code, as decoration that adds nothing to the name', () => {
    const { button } = setup((host) => host.languages.set([DANISH, FLAGGED]));
    const flag = button('en').querySelector<HTMLElement>('app-language-flag')!;
    const img = flag.querySelector('img')!;
    expect(img.getAttribute('src')).toBe('assets/img/flags/en.png');
    // An empty alt makes the image presentational: the name is the code and the language's name.
    expect(img.getAttribute('alt')).toBe('');
    expect(flag.style.display).toBe('');
    expect(flag.nextSibling?.textContent?.trim()).toBe('EN');
    expect(button('en').textContent?.replace(/\s+/g, ' ').trim()).toBe('EN English');
    expect(button('en').getAttribute('aria-label')).toBeNull();
  });

  it('shows the code alone for a language the build ships no flag for', () => {
    const { button } = setup((host) => host.languages.set([DANISH, FLAGGED]));
    const flag = button('da').querySelector<HTMLElement>('app-language-flag')!;
    // No image, no code of its own beside the button's, and no room taken.
    expect(flag.querySelector('img')).toBeNull();
    expect(flag.textContent?.trim()).toBe('');
    expect(flag.style.display).toBe('none');
    expect(visibleText(button('da'))).toBe('DA');
    expect(button('da').textContent?.replace(/\s+/g, ' ').trim()).toBe('DA Dansk');
  });

  it('binds two-way to a signal', async () => {
    const fixture = TestBed.createComponent(TwoWayHost);
    fixture.detectChanges();
    const root = fixture.nativeElement as HTMLElement;
    root.querySelector<HTMLButtonElement>('button[data-lang="en"]')!.click();
    await fixture.whenStable();
    expect(fixture.componentInstance.value()).toBe('en');
    expect(root.querySelector('button[data-lang="en"]')?.getAttribute('aria-pressed')).toBe('true');
  });
});
