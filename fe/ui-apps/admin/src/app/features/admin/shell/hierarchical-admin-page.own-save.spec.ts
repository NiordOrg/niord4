import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import type { Type } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../core/config/app-config.token';
import { DomainFacade } from '../../../core/domain/facades/domain.facade';
import { NotificationService } from '../../../core/notifications/notification.service';
import { provideNiordIcons } from '../../../shared/icons/niord-icons';
import { ConfirmService } from '../../../shared/services/confirm.service';
import { DiscardConfirmService } from '../../../shared/services/discard-confirm.service';
import { provideFakeAuthFacade } from '../../../shared/testing/fake-auth';
import { provideTestTransloco } from '../../../shared/testing/transloco-testing';
import { AreaEditor } from '../sections/admin/areas/area-editor';
import { AreasPage } from '../sections/admin/areas/areas-page';
import { CategoriesPage } from '../sections/sysadmin/categories/categories-page';
import { CategoryEditor } from '../sections/sysadmin/categories/category-editor';
import {
  hierarchicalAdminUnsavedGuard,
  type UnsavedChangesHost,
} from './hierarchical-admin-unsaved-changes.guard';

interface TreePage extends UnsavedChangesHost {
  editorModel: () => { mode: string; area?: Entry; category?: Entry } | undefined;
  select: (node: { id: number; descs: [] }) => void;
  add: () => void;
  moveSibling: (moveUp: boolean) => void;
  deleteSelected: () => void;
  onNodeMoved: (move: { movedId: number; targetParentId: number | null }) => void;
}

interface Entry {
  readonly id: number;
  readonly active: boolean;
  readonly descs: readonly { lang: string; name: string }[];
}

interface TreeEditor {
  setName: (lang: string, name: string) => void;
  names: () => Record<string, string>;
  save: () => void;
}

const entry = (id: number, name: string): Entry => ({
  id,
  active: true,
  descs: [{ lang: 'en', name }],
});

/** The two pages with their real editors, whose own template (maps, drag and drop) is left out. */
describe.each([
  { path: 'areas', one: 'area', page: AreasPage as Type<unknown>, editor: AreaEditor },
  { path: 'categories', one: 'category', page: CategoriesPage, editor: CategoryEditor },
])('The $path page and its own requests', ({ path, one, page: pageType, editor: editorType }) => {
  afterEach(() => TestBed.inject(HttpTestingController).verify());

  function setup() {
    const notifications = { success: vi.fn(), error: vi.fn(), warn: vi.fn() };
    TestBed.configureTestingModule({
      providers: [
        { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        provideTestTransloco(),
        provideNiordIcons(),
        provideFakeAuthFacade({ isAuthenticated: true }),
        {
          provide: DomainFacade,
          useValue: {
            currentDomain: () => undefined,
            sessionDomain: () => undefined,
            domainMessageSeriesIds: () => [],
            mapDefaults: () => ({}),
            capabilities: () => ({ firingSchedule: false }),
          },
        },
        { provide: NotificationService, useValue: notifications },
      ],
    });
    TestBed.overrideComponent(editorType as Type<unknown>, { set: { template: '' } });
    const fixture = TestBed.createComponent(pageType);
    const http = TestBed.inject(HttpTestingController);
    const confirm = fixture.debugElement.injector.get(ConfirmService);
    const roots = () => http.match((r) => r.url.endsWith(`${one}-roots`));
    const detail = (id: number) => `/rest/${path}/${one}/${id}`;
    const settle = () => fixture.detectChanges();
    settle();
    roots().forEach((read) => read.flush([]));
    // What the category editor reads for its template part.
    http.match(() => true).forEach((read) => read.flush([]));
    settle();
    const page = fixture.componentInstance as unknown as TreePage;
    const select = (id: number) => {
      page.select({ id, descs: [] });
      settle();
    };
    const shownName = () => (page.editorModel()?.area ?? page.editorModel()?.category)?.descs[0];
    return {
      page,
      editor: fixture.debugElement.query(By.directive(editorType))
        .componentInstance as unknown as TreeEditor,
      http,
      confirm,
      notifications,
      roots,
      detail,
      settle,
      select,
      shownName,
      /** Opens entry 1 and types over its name. */
      openTyped: () => {
        select(1);
        http.expectOne((r) => r.url === detail(1)).flush(entry(1, 'Old name'));
        settle();
      },
    };
  }

  type Ctx = ReturnType<typeof setup>;

  function saveTyped(ctx: Ctx, name: string) {
    ctx.editor.setName('en', name);
    ctx.settle();
    ctx.editor.save();
    ctx.settle();
    return ctx.http.expectOne((r) => r.method === 'PUT' || r.method === 'POST');
  }

  const lost = new ProgressEvent('error');

  it('an entry clicked again during its save says that the save runs, and is read when it is answered', () => {
    const ctx = setup();
    ctx.openTyped();
    const save = saveTyped(ctx, 'New name');

    ctx.select(1);
    expect(ctx.confirm.active()?.message).toBe('shared.discard.saving');
    ctx.confirm.active()!.accept();
    ctx.confirm.dismiss();
    ctx.settle();
    expect(ctx.page.editorModel()).toBeUndefined();
    ctx.http.expectNone((r) => r.url === ctx.detail(1) && r.method === 'GET');

    save.flush(entry(1, 'New name'));
    ctx.settle();
    ctx.http.expectOne((r) => r.url === ctx.detail(1)).flush(entry(1, 'New name'));
    ctx.settle();
    expect(ctx.shownName()?.name).toBe('New name');
    ctx.roots();
  });

  it('another entry is read at once, and a failed save lets the first one be read', () => {
    const ctx = setup();
    ctx.openTyped();
    const save = saveTyped(ctx, 'New name');
    ctx.select(2);
    ctx.confirm.active()!.accept();
    ctx.settle();
    ctx.http.expectOne((r) => r.url === ctx.detail(2)).flush(entry(2, 'Other'));
    ctx.settle();
    ctx.select(1);
    ctx.http.expectNone((r) => r.url === ctx.detail(1) && r.method === 'GET');

    save.flush({}, { status: 500, statusText: 'Server Error' });
    ctx.http.expectOne((r) => r.url === ctx.detail(1)).flush(entry(1, 'Old name'));
    expect(ctx.shownName()?.name).toBe('Old name');
  });

  it('leaving the page during a save says that the save runs', async () => {
    const ctx = setup();
    const ask = vi
      .spyOn(TestBed.inject(DiscardConfirmService), 'confirmDiscard')
      .mockResolvedValue(true);
    const leave = () =>
      TestBed.runInInjectionContext(() =>
        hierarchicalAdminUnsavedGuard(ctx.page, {} as never, {} as never, {} as never),
      );
    ctx.openTyped();
    ctx.editor.setName('en', 'New name');
    ctx.settle();
    await leave();
    expect(ask).toHaveBeenLastCalledWith('shared.discard.message');
    const save = saveTyped(ctx, 'New name');
    await leave();
    expect(ask).toHaveBeenLastCalledWith('shared.discard.saving');
    save.flush({});
    ctx.settle();
    ctx.roots();
  });

  it('a save without an answer reads the tree again and does not say that it failed', () => {
    const ctx = setup();
    ctx.page.add();
    ctx.settle();
    saveTyped(ctx, 'New entry').error(lost);
    ctx.settle();

    expect(ctx.notifications.warn).toHaveBeenCalledExactlyOnceWith('admin.shell.unanswered');
    expect(ctx.notifications.error).not.toHaveBeenCalled();
    expect(ctx.roots()).toHaveLength(1);
    // What was typed stays, so that it can be saved again if the tree does not show it.
    expect(ctx.page.editorModel()?.mode).toBe('add');
    expect(ctx.editor.names()['en']).toBe('New entry');
  });

  it('a save the server refused keeps its notice, and the tree is not read again', () => {
    const ctx = setup();
    ctx.page.add();
    ctx.settle();
    const detail = 'The name is taken';
    saveTyped(ctx, 'New entry').flush({ status: 400, detail }, { status: 400, statusText: 'No' });
    ctx.settle();
    expect(ctx.notifications.error).toHaveBeenCalledExactlyOnceWith(
      `admin.${path}.toast.saveRefused`,
      { detail },
    );
    expect(ctx.notifications.warn).not.toHaveBeenCalled();
    expect(ctx.roots()).toHaveLength(0);
  });

  it.each([
    {
      change: 'a move by drag',
      act: ({ page, confirm }: Ctx) => {
        page.onNodeMoved({ movedId: 3, targetParentId: null });
        confirm.active()!.accept();
      },
    },
    { change: 'a move up', act: ({ page }: Ctx) => page.moveSibling(true) },
    {
      change: 'a delete',
      act: ({ page, confirm }: Ctx) => {
        page.deleteSelected();
        confirm.active()!.accept();
      },
    },
  ])(
    '$change without an answer reads the tree again and does not say that it failed',
    ({ act }) => {
      const ctx = setup();
      ctx.openTyped();
      act(ctx);
      ctx.http.expectOne((r) => r.method !== 'GET').error(lost);
      ctx.settle();
      expect(ctx.notifications.warn).toHaveBeenCalledExactlyOnceWith('admin.shell.unanswered');
      expect(ctx.notifications.error).not.toHaveBeenCalled();
      expect(ctx.roots()).toHaveLength(1);
    },
  );
});
