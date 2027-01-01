import { type HttpTestingController } from '@angular/common/http/testing';
import type { OutputRef, Type, WritableSignal } from '@angular/core';
import { type ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { expect, vi } from 'vitest';

import { NotificationService } from '../../core/notifications/notification.service';
import { DiscardConfirmService } from '../services/discard-confirm.service';

/** What every editor that saves one entry has; `saveDisabled` is replaced, so no form is filled. */
interface EntryEditor {
  readonly saved: OutputRef<unknown>;
  readonly saving: () => boolean;
  saveDisabled: () => boolean;
  /** What arms the question before the drawer closes, under either name; replaced as well. */
  changed?: () => boolean;
  dirty?: () => boolean;
  readonly save: () => void;
}

interface EntryPage {
  readonly editorModel: WritableSignal<object | undefined>;
  readonly facade: { refresh: () => void };
}

/**
 * An editor closed while its save runs, and opened again on another entry: the late answer names the
 * entry it was about, and a late refusal does not end the save of the open entry. `entry` is the
 * name the notice of a late refusal gives the entry; an editor whose notice names none leaves it out.
 */
export function expectLateSaveKeepsToItsEntry<M extends object | undefined>(
  ctx: {
    readonly editor: unknown;
    readonly httpTesting: HttpTestingController;
    readonly show: (model: M) => void;
  },
  model: NonNullable<NoInfer<M>>,
  entry?: string,
): void {
  const editor = ctx.editor as EntryEditor;
  const show = (): M => {
    const opened: M = { ...model };
    ctx.show(opened);
    TestBed.tick();
    return opened;
  };
  const sent = () => ctx.httpTesting.expectOne((request) => request.method !== 'GET');
  const saved: unknown[] = [];
  editor.saved.subscribe((opened) => saved.push(opened));
  editor.saveDisabled = () => false;
  const error = vi.spyOn(TestBed.inject(NotificationService), 'error');
  const refuse = (request: ReturnType<typeof sent>) =>
    request.flush({}, { status: 500, statusText: 'Server Error' });

  show();
  editor.save();
  expectClosingSaysTheSaveRuns(editor);
  const refused = sent();
  const second = show();
  expect(editor.saving()).toBe(false);
  editor.save();
  const own = sent();
  refuse(refused);
  expect(editor.saving()).toBe(true);
  if (entry !== undefined) {
    expect(error).toHaveBeenCalledExactlyOnceWith('admin.shell.aboutEntry', {
      entry,
      notice: expect.stringMatching(/^admin\..*Error$/),
    });
  }
  own.flush({});
  expect(saved.at(-1)).toBe(second);

  const third = show();
  editor.save();
  const late = sent();
  show();
  late.flush({});
  expect(saved.at(-1)).toBe(third);

  // The entry on the screen needs no name.
  editor.save();
  refuse(sent());
  expect(error).toHaveBeenCalledTimes(2);
  expect(error.mock.lastCall?.[0]).toMatch(/Error$/);
  // What the editor reads for itself on an opening is not what this is about.
  ctx.httpTesting.match((request) => request.method === 'GET');
}

/**
 * A drawer closed while its own save runs says that the save runs, and does not ask to give up what
 * is already on its way. An editor that stands in its page, outside a drawer, has none to close.
 */
function expectClosingSaysTheSaveRuns(editor: EntryEditor): void {
  const drawer = [...document.querySelectorAll('.niord-drawer-panel.is-open')].at(-1);
  if (drawer === undefined) return;
  const ask = vi
    .spyOn(TestBed.inject(DiscardConfirmService), 'confirmDiscard')
    .mockReturnValue(Promise.resolve(false));
  const { changed, dirty } = editor;
  if (changed) editor.changed = () => true;
  if (dirty) editor.dirty = () => true;
  TestBed.tick();
  drawer.querySelector<HTMLButtonElement>('header button')!.click();
  expect(ask).toHaveBeenCalledExactlyOnceWith('shared.discard.saving');
  if (changed) editor.changed = changed;
  if (dirty) editor.dirty = dirty;
}

/**
 * An entry closed while its save runs cannot be opened again on the row from before the save: its
 * pencil waits for the answer and for the list read after it, and then opens what was saved.
 */
export function expectRowWaitsForItsSave(ctx: {
  readonly fixture: ComponentFixture<unknown>;
  readonly httpTesting: HttpTestingController;
  /** The page or tab that owns `editorModel`. */
  readonly page: unknown;
  readonly editor: unknown;
  readonly editLabel: string;
  /** Answers what the editor reads for itself on an opening, and the detail of the entry. */
  readonly answerOpening: () => void;
  /** Answers the list read after the save, holding what was saved. */
  readonly answerList: () => void;
}): void {
  const page = ctx.page as { readonly editorModel: WritableSignal<object | undefined> };
  const editor = ctx.editor as EntryEditor;
  const pencil = () =>
    (ctx.fixture.nativeElement as HTMLElement).querySelector<HTMLButtonElement>(
      `button[aria-label="${ctx.editLabel}"]`,
    )!;
  const open = (): void => {
    pencil().click();
    ctx.answerOpening();
    ctx.fixture.detectChanges();
    ctx.answerOpening();
  };

  open();
  const opened = page.editorModel();
  expect(opened).toBeDefined();
  const { saveDisabled } = editor;
  editor.saveDisabled = () => false;
  editor.save();
  editor.saveDisabled = saveDisabled;
  const save = ctx.httpTesting.expectOne((request) => request.method === 'PUT');
  page.editorModel.set(undefined);
  ctx.fixture.detectChanges();

  open();
  expect(page.editorModel()).toBeUndefined();
  // Not disabled: the closing drawer gives it the focus back.
  expect(pencil().getAttribute('aria-disabled')).toBe('true');
  expect(pencil().disabled).toBe(false);

  save.flush({});
  ctx.fixture.detectChanges();
  ctx.answerList();
  ctx.fixture.detectChanges();
  expect(pencil().hasAttribute('aria-disabled')).toBe(false);
  open();
  expect(page.editorModel()).toBeDefined();
  expect(page.editorModel()).not.toEqual(opened);
}

/**
 * A page told of a save of an entry that is no longer the open one: the list is read again, and the
 * open entry stays, with what is typed in it.
 */
export function expectPageKeepsTheOpenEntry(
  fixture: ComponentFixture<unknown>,
  editorType: Type<unknown>,
): void {
  const page = fixture.componentInstance as EntryPage;
  const editor = fixture.debugElement.query(By.directive(editorType));
  const refresh = vi.spyOn(page.facade, 'refresh').mockImplementation(() => undefined);
  const first = { mode: 'edit' };
  const second = { mode: 'edit' };
  page.editorModel.set(second);

  editor.triggerEventHandler('saved', first);
  expect(page.editorModel()).toBe(second);
  expect(refresh).toHaveBeenCalledTimes(1);

  editor.triggerEventHandler('saved', second);
  expect(page.editorModel()).toBeUndefined();
  expect(refresh).toHaveBeenCalledTimes(2);
}
