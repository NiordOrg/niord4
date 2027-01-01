import { InputModalityDetector } from '@angular/cdk/a11y';
import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { provideNiordIcons } from '../../icons/niord-icons';
import type { MenuItem } from '../../models/menu-item.model';
import { Menu } from './menu';
import { MENU_CARET_HANDOFF_ATTR, MenuTriggerFor } from './menu-trigger.directive';

@Component({
  imports: [Menu, MenuTriggerFor],
  template: `
    <button [appMenuTriggerFor]="m">Open</button>
    <app-menu #m [model]="items()" ariaLabel="Actions" />
  `,
})
class MenuHost {
  readonly items = signal<MenuItem[]>([]);
}

describe('Menu (app-menu / CDK menu)', () => {
  const q = (sel: string) => document.querySelector(sel);
  const qa = (sel: string) => Array.from(document.querySelectorAll(sel));

  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  async function setup(items: MenuItem[]) {
    TestBed.configureTestingModule({ providers: [provideNiordIcons()] });
    const fixture = TestBed.createComponent(MenuHost);
    fixture.componentInstance.items.set(items);
    fixture.autoDetectChanges();
    await fixture.whenStable();
    return fixture;
  }

  it('sets aria-haspopup=menu on the trigger and opens the panel on click', async () => {
    const fixture = await setup([{ label: 'Print' }]);
    const trigger = fixture.nativeElement.querySelector('button') as HTMLButtonElement;
    expect(trigger.getAttribute('aria-haspopup')).toBe('menu');
    expect(q('.menu-panel')).toBeNull();

    trigger.click();
    await fixture.whenStable();
    expect(q('.menu-panel')).not.toBeNull();
    expect(q('[cdkMenu]')?.getAttribute('aria-label')).toBe('Actions');
    expect(trigger.getAttribute('aria-expanded')).toBe('true');
  });

  it('renders leaf rows + separators and runs the command on click, auto-closing', async () => {
    const ran = vi.fn();
    const fixture = await setup([
      { label: 'Print', icon: 'lucidePrinter', command: ran },
      { separator: true },
      { label: 'Export', command: () => undefined },
    ]);
    const trigger = fixture.nativeElement.querySelector('button') as HTMLButtonElement;
    trigger.click();
    await fixture.whenStable();

    const rows = qa('.menu-item');
    expect(rows.map((r) => r.textContent?.trim())).toEqual(['Print', 'Export']);
    expect(q('.menu-sep')).not.toBeNull();

    (rows[0] as HTMLElement).click();
    await fixture.whenStable();
    expect(ran).toHaveBeenCalledTimes(1);
    // Triggering a leaf closes the whole menu (no manual hide needed).
    expect(q('.menu-panel')).toBeNull();
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
  });

  describe('Escape while the focus is outside the open menu', () => {
    const escape = () =>
      new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true });

    it('closes the menu after a field took the caret, and leaves the caret there', async () => {
      const fixture = await setup([{ label: 'Text' }]);
      const field = document.createElement('input');
      field.setAttribute(MENU_CARET_HANDOFF_ATTR, '');
      document.body.appendChild(field);
      try {
        (fixture.nativeElement.querySelector('button') as HTMLButtonElement).click();
        await fixture.whenStable();
        field.focus();
        await new Promise((resolve) => setTimeout(resolve, 5));
        expect(q('.menu-panel')).not.toBeNull();

        field.dispatchEvent(escape());
        await fixture.whenStable();
        expect(q('.menu-panel')).toBeNull();
        expect(document.activeElement).toBe(field);
      } finally {
        field.remove();
      }
    });

    it('closes the menu from its own button', async () => {
      const fixture = await setup([{ label: 'Print' }]);
      const trigger = fixture.nativeElement.querySelector('button') as HTMLButtonElement;
      trigger.click();
      await fixture.whenStable();

      trigger.dispatchEvent(escape());
      await fixture.whenStable();
      expect(q('.menu-panel')).toBeNull();
    });

    it('leaves an Escape that something else answered alone', async () => {
      const fixture = await setup([{ label: 'Print' }]);
      const trigger = fixture.nativeElement.querySelector('button') as HTMLButtonElement;
      trigger.click();
      await fixture.whenStable();

      const event = escape();
      event.preventDefault();
      trigger.dispatchEvent(event);
      await fixture.whenStable();
      expect(q('.menu-panel')).not.toBeNull();
    });
  });

  it('a disabled row does not run its command', async () => {
    const ran = vi.fn();
    const fixture = await setup([{ label: 'Nope', disabled: true, command: ran }]);
    (fixture.nativeElement.querySelector('button') as HTMLButtonElement).click();
    await fixture.whenStable();

    const row = q('.menu-item') as HTMLElement;
    expect(row.classList.contains('is-disabled')).toBe(true);
    row.click();
    await fixture.whenStable();
    expect(ran).not.toHaveBeenCalled();
  });

  it('renders a submenu parent as a nested menu trigger with a chevron', async () => {
    const fixture = await setup([
      { label: 'Convert', items: [{ label: 'To Line', command: () => undefined }] },
    ]);
    (fixture.nativeElement.querySelector('button') as HTMLButtonElement).click();
    await fixture.whenStable();

    const parent = q('.menu-item') as HTMLElement;
    expect(parent.textContent).toContain('Convert');
    // The parent is itself a CDK submenu trigger (opens its own overlay on entry).
    expect(parent.getAttribute('aria-haspopup')).toBe('menu');
    // …and carries a trailing chevron glyph.
    expect(parent.querySelector('app-icon')).not.toBeNull();
  });

  describe('a row with a submenu', () => {
    const settled = async (fixture: { whenStable(): Promise<unknown> }) => {
      await new Promise((resolve) => setTimeout(resolve, 5));
      await fixture.whenStable();
    };
    const panels = () => qa('.menu-panel').length;

    async function openWithSubmenu(modality: 'mouse' | 'touch' | 'keyboard') {
      const fixture = await setup([{ label: 'Remove from', items: [{ label: 'A tag' }] }]);
      vi.spyOn(TestBed.inject(InputModalityDetector), 'mostRecentModality', 'get').mockReturnValue(
        modality,
      );
      (fixture.nativeElement.querySelector('button') as HTMLButtonElement).click();
      await settled(fixture);
      return { fixture, row: q('.menu-item') as HTMLElement };
    }

    it('stays open when it is pointed at and then clicked with the mouse', async () => {
      const { fixture, row } = await openWithSubmenu('mouse');
      row.dispatchEvent(new MouseEvent('mouseenter'));
      await settled(fixture);
      expect(panels()).toBe(2);

      (row.firstElementChild as HTMLElement).click();
      await settled(fixture);
      expect(panels()).toBe(2);
      row.click();
      await settled(fixture);
      expect(panels()).toBe(2);
      expect(row.getAttribute('aria-expanded')).toBe('true');
    });

    it('opens on a click with the mouse that no pointing came before', async () => {
      const { fixture, row } = await openWithSubmenu('mouse');
      row.click();
      await settled(fixture);
      expect(panels()).toBe(2);
    });

    it.each(['touch', 'keyboard'] as const)('opens and closes by %s', async (modality) => {
      const { fixture, row } = await openWithSubmenu(modality);
      row.click();
      await settled(fixture);
      expect(panels()).toBe(2);
      row.click();
      await settled(fixture);
      expect(panels()).toBe(1);
    });

    it('opens with the right arrow and closes with the left', async () => {
      const { fixture, row } = await openWithSubmenu('keyboard');
      const key = (code: number, name: string) =>
        new KeyboardEvent('keydown', { key: name, keyCode: code, bubbles: true, cancelable: true });
      row.dispatchEvent(key(39, 'ArrowRight'));
      await settled(fixture);
      expect(panels()).toBe(2);
      (qa('.menu-item')[1] as HTMLElement).dispatchEvent(key(37, 'ArrowLeft'));
      await settled(fixture);
      expect(panels()).toBe(1);
    });
  });
});
