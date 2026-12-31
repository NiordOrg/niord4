import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { of, Subject } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { TicketedDownloadService } from '../../../../../core/auth/services/ticketed-download.service';
import { DomainFacade } from '../../../../../core/domain/facades/domain.facade';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { ConfirmService } from '../../../../../shared/services/confirm.service';
import { provideFakeAuthFacade } from '../../../../../shared/testing/fake-auth';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import type { AreaRef } from '../../../../messages/models/messages-filter-params.model';
import { MessagesAreaSortApiService } from '../../../../messages/services/api/messages-area-sort-api.service';
import {
  type AdminArea,
  AreasAdminApiService,
} from '../../../services/api/areas-admin-api.service';
import { ModelLanguageSelection } from '../../../services/model-language-selection';
import type { AreaEditorModel } from './area-editor';
import { AreasPage } from './areas-page';
import { AreasFacade } from './areas.facade';

interface PageInternals {
  onMoveRefused: () => void;
  moveSibling: (moveUp: boolean) => void;
  editorDirty: { (): boolean; set: (dirty: boolean) => void };
  editorModel: () => AreaEditorModel | undefined;
  addDisabled: () => boolean;
  select: (node: AreaRef) => void;
  add: () => void;
  onEditorCancel: () => void;
  deleteSelected: () => void;
  onNodeMoved: (move: { movedId: number; targetParentId: number | null }) => void;
  onEditorSaved: (saved: unknown) => void;
  importJobLink: () => string | undefined;
  cogItems: () => { label?: string; separator?: boolean; command?: () => void }[];
}

function setup(auth: { sysadmin?: boolean } = {}, areas: readonly AreaRef[] = []) {
  const facadeStub = {
    areas: () => areas,
    loading: () => false,
    error: () => false,
    refresh: () => undefined,
  };
  const recomputeTreeSortOrder = vi.fn(() => of(null));
  const recomputeAreaSortOrder = vi.fn(() => of(null));
  /** The answers of the area reads, by id: a test sends each when it wants it to arrive. */
  const answers = new Map<number, Subject<AdminArea>>();
  /** The answer of a delete or a move. */
  const changed = new Subject<unknown>();
  const moveArea = vi.fn(() => changed);
  /** The moves up and down as they were sent, each with its answer. */
  const sorts: { id: number; moveUp: boolean; answer: Subject<unknown> }[] = [];
  const notifications = { success: vi.fn(), error: vi.fn() };
  const openTicketed = vi.fn(() => Promise.resolve());
  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      provideFakeAuthFacade(auth),
      {
        provide: AreasAdminApiService,
        useValue: {
          exportUrl: () => '/rest/areas/export',
          uploadUrl: () => '/x',
          recomputeTreeSortOrder,
          delete: () => changed,
          moveArea,
          changeSortOrder: (id: number, moveUp: boolean) => {
            const answer = new Subject<unknown>();
            sorts.push({ id, moveUp, answer });
            return answer;
          },
          getArea: (id: number) => {
            const answer = new Subject<AdminArea>();
            answers.set(id, answer);
            return answer;
          },
        },
      },
      { provide: MessagesAreaSortApiService, useValue: { recomputeAreaSortOrder } },
      { provide: DomainFacade, useValue: { capabilities: () => ({ firingSchedule: false }) } },
      { provide: TicketedDownloadService, useValue: { openTicketed } },
      { provide: NotificationService, useValue: notifications },
    ],
  });
  TestBed.overrideComponent(AreasPage, {
    set: {
      template: '',
      providers: [
        { provide: AreasFacade, useValue: facadeStub },
        ConfirmService,
        ModelLanguageSelection,
      ],
    },
  });
  const fixture = TestBed.createComponent(AreasPage);
  fixture.detectChanges();
  const page = fixture.componentInstance as unknown as PageInternals;
  const confirm = fixture.debugElement.injector.get(ConfirmService);

  /** Runs the cog item with the given label key (the test bundle renders a key as itself). */
  function runCog(labelKey: string): void {
    const item = page.cogItems().find((i) => i.label === labelKey);
    expect(item, labelKey).toBeDefined();
    item!.command!();
  }

  return {
    page,
    runCog,
    confirm,
    recomputeTreeSortOrder,
    recomputeAreaSortOrder,
    notifications,
    answers,
    changed,
    moveArea,
    sorts,
    openTicketed,
  };
}

describe('AreasPage import', () => {
  it.each([
    { role: 'an administrator', sysadmin: false, link: undefined },
    { role: 'a system administrator', sysadmin: true, link: '/sysadmin/batch/area-import' },
  ])('offers $role the job page: $link', ({ sysadmin, link }) => {
    expect(setup({ sysadmin }).page.importJobLink()).toBe(link);
  });
});

describe('AreasPage cog menu', () => {
  it('"Export" opens the areas with a ticket of the user role', () => {
    const { runCog, openTicketed } = setup();

    runCog('admin.areas.menu.export');

    expect(openTicketed).toHaveBeenCalledExactlyOnceWith('/rest/areas/export', 'user');
  });

  it('"Re-index published messages" asks first, with a destructive confirm, and runs nothing yet', () => {
    const { runCog, confirm, recomputeAreaSortOrder } = setup();

    runCog('admin.areas.menu.reindexMessages');

    expect(recomputeAreaSortOrder).not.toHaveBeenCalled();
    const active = confirm.active();
    expect(active?.intent).toBe('destructive');
    expect(active?.header).toBe('admin.areas.confirmReindexMessages.header');
    expect(active?.message).toBe('admin.areas.confirmReindexMessages.message');
    expect(active?.acceptLabel).toBe('admin.areas.confirmReindexMessages.accept');
  });

  it('accepting the confirm re-indexes the published messages once', () => {
    const { runCog, confirm, recomputeAreaSortOrder, notifications } = setup();

    runCog('admin.areas.menu.reindexMessages');
    confirm.active()!.accept();

    expect(recomputeAreaSortOrder).toHaveBeenCalledTimes(1);
    expect(notifications.success).toHaveBeenCalledWith('admin.areas.toast.reindexed');
  });

  it('turning the confirm down never re-indexes', () => {
    const { runCog, confirm, recomputeAreaSortOrder } = setup();

    runCog('admin.areas.menu.reindexMessages');
    confirm.active()!.reject?.();
    confirm.dismiss();

    expect(recomputeAreaSortOrder).not.toHaveBeenCalled();
  });

  it('"Re-index areas" runs at once, with no confirm', () => {
    const { runCog, confirm, recomputeTreeSortOrder } = setup();

    runCog('admin.areas.menu.reindexAreas');

    expect(recomputeTreeSortOrder).toHaveBeenCalledTimes(1);
    expect(confirm.active()).toBeUndefined();
  });
});

describe('AreasPage drag', () => {
  it('an area dropped on its own sub-area says why it was not moved, and asks nothing', () => {
    const { page, confirm, notifications } = setup();

    page.onMoveRefused();

    expect(notifications.error).toHaveBeenCalledExactlyOnceWith(
      'admin.areas.toast.moveUnderItself',
    );
    expect(confirm.active()).toBeUndefined();
  });
});

describe('AreasPage, an area that has not loaded yet', () => {
  const node = (id: number) => ({ id, descs: [] }) as unknown as AreaRef;
  const full = (id: number): AdminArea => ({ id, active: true, descs: [] });

  it('of two quick clicks the last one is edited, and is the parent of a new sub-area', () => {
    const { page, answers } = setup();
    page.select(node(1));
    page.select(node(2));
    answers.get(2)!.next(full(2));
    answers.get(1)!.next(full(1));

    expect(page.editorModel()?.area.id).toBe(2);
    page.add();
    expect(page.editorModel()?.mode).toBe('add');
    expect(page.editorModel()?.area.parent?.id).toBe(2);
  });

  it('New sub-area waits for the selected area', () => {
    const { page, answers } = setup();
    page.select(node(1));
    expect(page.addDisabled()).toBe(true);
    answers.get(1)!.next(full(1));
    expect(page.addDisabled()).toBe(false);
  });

  it('a late answer does not open an area after the selection was cleared', () => {
    const { page, answers } = setup();
    page.select(node(1));
    page.onEditorCancel();
    answers.get(1)!.next(full(1));

    expect(page.editorModel()).toBeUndefined();
    page.add();
    expect(page.editorModel()?.area.parent).toBeUndefined();
  });

  it('a save of the area edited before keeps the one edited now', () => {
    const { page, answers } = setup();
    page.select(node(1));
    answers.get(1)!.next(full(1));
    const saved = page.editorModel();
    page.select(node(2));
    page.onEditorSaved(saved);
    answers.get(2)!.next(full(2));
    expect(page.editorModel()?.area.id).toBe(2);
    page.onEditorSaved(saved);
    expect(page.editorModel()?.area.id).toBe(2);

    page.onEditorSaved(page.editorModel());
    expect(page.editorModel()).toBeUndefined();
  });

  it('a delete answered late keeps the area opened since', () => {
    const { page, answers, changed, confirm } = setup();
    page.select(node(1));
    answers.get(1)!.next(full(1));
    page.deleteSelected();
    confirm.active()!.accept();
    page.select(node(2));
    answers.get(2)!.next(full(2));
    changed.next(null);
    expect(page.editorModel()?.area.id).toBe(2);
  });

  it('a move answered late keeps the area opened since, unless it is the one that moved', () => {
    const { page, answers, changed, confirm } = setup();
    const move = () => {
      page.onNodeMoved({ movedId: 1, targetParentId: null });
      confirm.active()!.accept();
    };
    move();
    page.select(node(2));
    answers.get(2)!.next(full(2));
    changed.next(null);
    expect(page.editorModel()?.area.id).toBe(2);

    // What was read before the move names the old parent, and a save would undo the move.
    page.onEditorCancel();
    move();
    page.select(node(1));
    answers.get(1)!.next(full(1));
    changed.next(null);
    expect(page.editorModel()).toBeUndefined();
  });
});

describe('AreasPage, a move with unsaved text in the editor', () => {
  const node = (id: number, children: readonly AreaRef[] = []) =>
    ({ id, descs: [], children }) as unknown as AreaRef;
  /** As the server sends an area without sub-areas: no `children` at all. */
  const leaf = (id: number) => ({ id, descs: [] }) as unknown as AreaRef;
  /** Area 1 holds area 2, area 3 stands beside them, and area 2 is open with text typed in it. */
  function openTyped() {
    const ctx = setup({}, [node(1, [node(2)]), leaf(3)]);
    ctx.page.select(node(2));
    ctx.answers.get(2)!.next({ id: 2, active: true, descs: [] });
    ctx.page.editorDirty.set(true);
    return ctx;
  }
  /** Answers the open question, as the mounted dialog does. */
  function answer(confirm: ConfirmService, yes: boolean): void {
    const asked = confirm.active()!;
    confirm.dismiss();
    if (yes) asked.accept();
    else asked.reject?.();
  }

  it.each([
    { what: 'the area being edited', movedId: 2 },
    { what: 'a parent of the area being edited', movedId: 1 },
  ])('asks before $what is moved, then about the move', ({ movedId }) => {
    const { page, confirm, moveArea, changed } = openTyped();

    page.onNodeMoved({ movedId, targetParentId: 3 });
    expect(confirm.active()?.header).toBe('shared.discard.header');
    answer(confirm, true);
    expect(confirm.active()?.header).toBe('admin.areas.confirmMove.header');
    expect(page.editorModel()?.area.id).toBe(2);
    expect(moveArea).not.toHaveBeenCalled();

    answer(confirm, true);
    expect(moveArea).toHaveBeenCalledExactlyOnceWith(movedId, 3);
    changed.next(null);
    expect(page.editorModel()).toBeUndefined();
    expect(page.editorDirty()).toBe(false);
  });

  it('a No to either question moves nothing and keeps the text', () => {
    const { page, confirm, moveArea } = openTyped();

    page.onNodeMoved({ movedId: 2, targetParentId: 3 });
    answer(confirm, false);
    expect(confirm.active()).toBeUndefined();

    page.onNodeMoved({ movedId: 2, targetParentId: 3 });
    answer(confirm, true);
    answer(confirm, false);
    expect(moveArea).not.toHaveBeenCalled();
    expect(page.editorModel()?.area.id).toBe(2);
    expect(page.editorDirty()).toBe(true);
  });

  // The move makes an inactive parent active, and a save of what was read before would undo that.
  it.each([
    { what: 'the new parent', open: 4 },
    { what: 'above the new parent', open: 5 },
  ])('asks first when the inactive area being edited is $what', ({ open }) => {
    const inactive = (id: number, children: readonly AreaRef[] = []) => ({
      ...node(id, children),
      active: false,
    });
    const tree = [inactive(5, [inactive(4)]), leaf(3)];
    const { page, confirm, answers, changed } = setup({}, tree);
    page.select(inactive(open));
    answers.get(open)!.next({ id: open, active: false, descs: [] });
    page.editorDirty.set(true);

    page.onNodeMoved({ movedId: 3, targetParentId: 4 });
    expect(confirm.active()?.header).toBe('shared.discard.header');
    answer(confirm, true);
    expect(confirm.active()?.header).toBe('admin.areas.confirmMove.header');
    answer(confirm, true);
    expect(page.editorModel()?.area.id).toBe(open);
    changed.next(null);
    expect(page.editorModel()).toBeUndefined();
  });

  it('a move under an inactive area leaves the new sub-area being typed for it alone', () => {
    const parent = { ...node(4), active: false };
    const { page, confirm, answers, changed } = setup({}, [parent, leaf(3)]);
    page.select(parent);
    answers.get(4)!.next({ id: 4, active: false, descs: [] });
    page.add();
    page.editorDirty.set(true);

    page.onNodeMoved({ movedId: 3, targetParentId: 4 });
    expect(confirm.active()?.header).toBe('admin.areas.confirmMove.header');
    answer(confirm, true);
    changed.next(null);
    expect(page.editorModel()?.mode).toBe('add');
  });

  it('a move under the active area being edited leaves its text alone', () => {
    const { page, confirm, changed } = openTyped();

    page.onNodeMoved({ movedId: 3, targetParentId: 2 });
    expect(confirm.active()?.header).toBe('admin.areas.confirmMove.header');
    answer(confirm, true);
    changed.next(null);
    expect(page.editorModel()?.area.id).toBe(2);
    expect(page.editorDirty()).toBe(true);
  });

  it('a move of another area asks about the move alone, and the text stays', () => {
    const { page, confirm, changed } = openTyped();

    page.onNodeMoved({ movedId: 3, targetParentId: null });
    expect(confirm.active()?.header).toBe('admin.areas.confirmMove.header');
    answer(confirm, true);
    changed.next(null);
    expect(page.editorModel()?.area.id).toBe(2);
    expect(page.editorDirty()).toBe(true);
  });
});

describe('AreasPage, move up and down', () => {
  function openArea() {
    const ctx = setup();
    ctx.page.select({ id: 1, descs: [] } as unknown as AreaRef);
    return ctx;
  }

  it('two quick clicks are two moves, the second sent when the first is answered', () => {
    const { page, sorts, notifications } = openArea();
    page.moveSibling(true);
    page.moveSibling(true);
    expect(sorts).toHaveLength(1);

    sorts[0].answer.next(true);
    sorts[0].answer.complete();
    expect(sorts.map(({ id, moveUp }) => ({ id, moveUp }))).toEqual([
      { id: 1, moveUp: true },
      { id: 1, moveUp: true },
    ]);
    expect(notifications.error).not.toHaveBeenCalled();
  });

  it('a refused move says why, and the next click is still sent', () => {
    const { page, sorts, notifications } = openArea();
    page.moveSibling(true);
    page.moveSibling(false);

    const detail = 'Somebody saved this at the same time; reload it and save again';
    sorts[0].answer.error(new HttpErrorResponse({ status: 409, error: { status: 409, detail } }));
    expect(notifications.error).toHaveBeenCalledExactlyOnceWith('admin.areas.toast.moveRefused', {
      detail,
    });
    expect(sorts[1]).toMatchObject({ id: 1, moveUp: false });
    sorts[1].answer.error(new HttpErrorResponse({ status: 500 }));
    expect(notifications.error).toHaveBeenLastCalledWith('admin.areas.toast.moveError');
  });
});
