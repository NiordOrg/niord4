import { Component, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { NotificationService } from '../../../core/notifications/notification.service';
import { provideNiordIcons } from '../../icons/niord-icons';
import { provideTestTransloco } from '../../testing/transloco-testing';
import { Dialog } from '../dialog/dialog';
import { Drawer } from '../drawer/drawer';
import { Toast } from './toast';

/** The shell's toast host beside a drawer and a dialog, both opened after it. */
@Component({
  imports: [Dialog, Drawer, Toast],
  template: `
    <app-toast />
    <app-drawer [visible]="drawer()" header="A drawer"><input class="field" /></app-drawer>
    <app-dialog [visible]="dialog()" header="A dialog" />
  `,
})
class Shell {
  readonly drawer = signal(false);
  readonly dialog = signal(false);
}

describe('Toast (app-toast / CDK overlay)', () => {
  const q = (sel: string) => document.querySelector(sel);
  const qa = (sel: string) => Array.from(document.querySelectorAll(sel));

  afterEach(() => {
    // Dispose any leaked overlay panels across the shared single-fork TestBed.
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  async function setup() {
    TestBed.configureTestingModule({
      providers: [provideTestTransloco(), provideNiordIcons()],
    });
    const fixture = TestBed.createComponent(Toast);
    fixture.autoDetectChanges();
    await fixture.whenStable();
    return { fixture, service: TestBed.inject(NotificationService) };
  }

  it('portals a pushed message with its severity class + summary', async () => {
    const { fixture, service } = await setup();
    service.notify({ severity: 'error', summaryKey: 'Boom', life: 0 });
    await fixture.whenStable();

    const toast = q('.toast');
    expect(toast).not.toBeNull();
    expect(toast?.classList.contains('toast-error')).toBe(true);
    expect(q('.toast-summary')?.textContent).toContain('Boom');
  });

  it('renders the optional detail line and stacks multiple toasts', async () => {
    const { fixture, service } = await setup();
    service.notify({ severity: 'info', summaryKey: 'Sum', detailKey: 'Det', life: 0 });
    service.notify({ severity: 'success', summaryKey: 'Two', life: 0 });
    await fixture.whenStable();

    expect(qa('.toast')).toHaveLength(2);
    expect(q('.toast-detail')?.textContent).toContain('Det');
  });

  it('removes a toast when its close button is clicked', async () => {
    const { fixture, service } = await setup();
    service.error('Nope');
    await fixture.whenStable();
    expect(q('.toast')).not.toBeNull();

    (q('.toast-close') as HTMLButtonElement).click();
    await fixture.whenStable();
    expect(q('.toast')).toBeNull();
  });
});

/**
 * jsdom has no popover API, so the CDK would fall back to stacking by z-index. In a browser each
 * overlay is a popover in the top layer, stacked by the order it was shown: this stands in for it.
 */
describe('Toast above other overlays', () => {
  const proto = HTMLElement.prototype as unknown as Record<string, unknown>;
  let topLayer: HTMLElement[] = [];

  beforeEach(() => {
    topLayer = [];
    proto['showPopover'] = function (this: HTMLElement) {
      if (!topLayer.includes(this)) topLayer.push(this);
    };
    proto['hidePopover'] = function (this: HTMLElement) {
      topLayer = topLayer.filter((el) => el !== this);
    };
  });

  afterEach(() => {
    delete proto['showPopover'];
    delete proto['hidePopover'];
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  async function setup() {
    TestBed.configureTestingModule({
      providers: [provideTestTransloco(), provideNiordIcons()],
    });
    const fixture = TestBed.createComponent(Shell);
    fixture.autoDetectChanges();
    await fixture.whenStable();
    return {
      fixture,
      shell: fixture.componentInstance,
      service: TestBed.inject(NotificationService),
    };
  }

  /** The overlay on top of everything else. */
  const topmost = () => topLayer.filter((el) => el.isConnected).at(-1);
  const isToast = (el: HTMLElement | undefined) => !!el?.querySelector('.toast-stack');

  it('shows a notice above a drawer opened after the toast host', async () => {
    const { fixture, shell, service } = await setup();
    shell.drawer.set(true);
    await fixture.whenStable();
    expect(topmost()?.querySelector('.field')).not.toBeNull();

    service.error('Refused');
    await fixture.whenStable();
    expect(isToast(topmost())).toBe(true);
  });

  it('shows each new notice on top, also above a dialog opened over a drawer meanwhile', async () => {
    const { fixture, shell, service } = await setup();
    shell.drawer.set(true);
    await fixture.whenStable();
    service.error('First');
    await fixture.whenStable();
    shell.dialog.set(true);
    await fixture.whenStable();
    expect(isToast(topmost())).toBe(false);

    service.success('Second');
    await fixture.whenStable();
    expect(isToast(topmost())).toBe(true);
  });

  it('shows a notice above a drawer that opens in the same turn', async () => {
    const { fixture, shell, service } = await setup();
    service.error('Refused');
    shell.drawer.set(true);
    await fixture.whenStable();
    expect(isToast(topmost())).toBe(true);
  });

  it('stays where it is when a notice goes away', async () => {
    const { fixture, shell, service } = await setup();
    service.error('Refused');
    await fixture.whenStable();
    shell.drawer.set(true);
    await fixture.whenStable();

    service.dismiss(service.messages()[0].id);
    await fixture.whenStable();
    expect(isToast(topmost())).toBe(false);
  });

  it('leaves the focus in the drawer, also when the close button is pressed with the mouse', async () => {
    const { fixture, shell, service } = await setup();
    shell.drawer.set(true);
    await fixture.whenStable();
    const field = document.querySelector<HTMLInputElement>('.field');
    field?.focus();

    service.error('Refused');
    await fixture.whenStable();
    expect(document.activeElement).toBe(field);

    // The press that would move the focus onto the button, and off the page with it.
    const press = new MouseEvent('mousedown', { bubbles: true, cancelable: true });
    document.querySelector('.toast-close')?.dispatchEvent(press);
    expect(press.defaultPrevented).toBe(true);
  });
});
