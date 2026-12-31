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

function setup(auth: { sysadmin?: boolean } = {}) {
  const facadeStub = {
    areas: () => [] as readonly AreaRef[],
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
          moveArea: () => changed,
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
