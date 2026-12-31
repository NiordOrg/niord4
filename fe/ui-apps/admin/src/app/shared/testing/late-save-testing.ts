import { type HttpTestingController } from '@angular/common/http/testing';
import type { OutputRef, Type, WritableSignal } from '@angular/core';
import { type ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { expect, vi } from 'vitest';

/** What every editor that saves one entry has; `saveDisabled` is replaced, so no form is filled. */
interface EntryEditor {
  readonly saved: OutputRef<unknown>;
  readonly saving: () => boolean;
  saveDisabled: () => boolean;
  readonly save: () => void;
}

interface EntryPage {
  readonly editorModel: WritableSignal<object | undefined>;
  readonly facade: { refresh: () => void };
}

/**
 * An editor closed while its save runs, and opened again on another entry: the late answer names the
 * entry it was about, and a late refusal does not end the save of the open entry.
 */
export function expectLateSaveKeepsToItsEntry<M extends object | undefined>(
  ctx: {
    readonly editor: unknown;
    readonly httpTesting: HttpTestingController;
    readonly show: (model: M) => void;
  },
  model: NonNullable<NoInfer<M>>,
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

  show();
  editor.save();
  const refused = sent();
  const second = show();
  expect(editor.saving()).toBe(false);
  editor.save();
  const own = sent();
  refused.flush({}, { status: 500, statusText: 'Server Error' });
  expect(editor.saving()).toBe(true);
  own.flush({});
  expect(saved.at(-1)).toBe(second);

  const third = show();
  editor.save();
  const late = sent();
  show();
  late.flush({});
  expect(saved.at(-1)).toBe(third);
  // What the editor reads for itself on an opening is not what this is about.
  ctx.httpTesting.match((request) => request.method === 'GET');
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
