import { HttpErrorResponse, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { Subject, throwError } from 'rxjs';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { TicketedDownloadService } from '../../../../../core/auth/services/ticketed-download.service';
import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { ConfirmService } from '../../../../../shared/services/confirm.service';
import {
  provideFakeAuthFacade,
  provideFakeDomainFacade,
} from '../../../../../shared/testing/fake-auth';
import { provideNiordIcons } from '../../../../../shared/icons/niord-icons';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import type { CategoryRef } from '../../../../messages/models/message.model';
import { MessageDetailsDialogService } from '../../../../messages/services/message-details-dialog.service';
import {
  type AdminCategory,
  CategoriesAdminApiService,
} from '../../../services/api/categories-admin-api.service';
import { CategoriesPage } from './categories-page';
import { CategoriesFacade } from './categories.facade';
import type { CategoryEditorModel } from './category-editor';
import { ModelLanguageSelection } from '../../../services/model-language-selection';

interface PageInternals {
  isTemplateNode: (category: CategoryRef) => boolean;
  addDisabled: () => boolean;
  cogItems: () => { label?: string; separator?: boolean; command?: () => void }[];
  liveType: { set: (value: unknown) => void };
  selectedNode: { set: (value: CategoryRef | undefined) => void };
  editorModel: () => CategoryEditorModel | undefined;
  select: (node: CategoryRef) => void;
  add: () => void;
  deleteSelected: () => void;
  onMoveRefused: () => void;
  onNodeMoved: (move: { movedId: number; targetParentId: number | null }) => void;
}

/** A failed response as the backend sends it: a problem document, its `detail` optional. */
function failure(status: number, detail?: string): HttpErrorResponse {
  return new HttpErrorResponse({
    status,
    error: { type: 'about:blank', status, ...(detail === undefined ? {} : { detail }) },
  });
}

function setup(apiFailure?: HttpErrorResponse) {
  const facadeStub = {
    categories: () => [] as readonly CategoryRef[],
    loading: () => false,
    error: () => false,
    refresh: () => undefined,
  };
  /** The answers of the category reads, by id: a test sends each when it wants it to arrive. */
  const answers = new Map<number, Subject<AdminCategory>>();
  const notifications = { success: vi.fn(), error: vi.fn() };
  const openTicketed = vi.fn(() => Promise.resolve());
  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      {
        provide: CategoriesAdminApiService,
        useValue: {
          exportUrl: () => '/rest/categories/export',
          uploadUrl: () => '/x',
          getCategory: (id: number) => {
            const answer = new Subject<AdminCategory>();
            answers.set(id, answer);
            return answer;
          },
          delete: () => throwError(() => apiFailure),
          moveCategory: () => throwError(() => apiFailure),
        },
      },
      { provide: TicketedDownloadService, useValue: { openTicketed } },
      { provide: NotificationService, useValue: notifications },
    ],
  });
  TestBed.overrideComponent(CategoriesPage, {
    set: {
      template: '',
      providers: [
        { provide: CategoriesFacade, useValue: facadeStub },
        ConfirmService,
        ModelLanguageSelection,
      ],
    },
  });
  const fixture = TestBed.createComponent(CategoriesPage);
  fixture.detectChanges();
  const confirm = fixture.debugElement.injector.get(ConfirmService);
  return {
    page: fixture.componentInstance as unknown as PageInternals,
    notifications,
    answers,
    openTicketed,
    accept: () => confirm.active()!.accept(),
  };
}

describe('CategoriesPage', () => {
  it('flags TEMPLATE nodes for the tree badge', () => {
    const { page } = setup();
    expect(page.isTemplateNode({ id: 1, type: 'TEMPLATE' } as CategoryRef)).toBe(true);
    expect(page.isTemplateNode({ id: 2, type: 'CATEGORY' } as CategoryRef)).toBe(false);
    expect(page.isTemplateNode({ id: 3 } as CategoryRef)).toBe(false);
  });

  it('disables Add only while the open editor is live-typed TEMPLATE', () => {
    const { page } = setup();
    expect(page.addDisabled()).toBe(false);
    // The editor mirrors its live radio to the page via `(typeChange)` → `liveType`.
    page.liveType.set('CATEGORY');
    expect(page.addDisabled()).toBe(false);
    page.liveType.set('TEMPLATE');
    expect(page.addDisabled()).toBe(true);
  });

  it('cog menu is export / import / re-index (no firing, no published-sort)', () => {
    const { page } = setup();
    const items = page.cogItems();
    // 3 actions + 1 separator.
    expect(items.filter((i) => !i.separator)).toHaveLength(3);
    expect(items.filter((i) => i.separator)).toHaveLength(1);
  });

  it('Export opens the categories with a ticket of the user role', () => {
    const { page, openTicketed } = setup();

    page.cogItems()[0].command!();

    expect(openTicketed).toHaveBeenCalledExactlyOnceWith('/rest/categories/export', 'user');
  });

  it('a category dropped on its own sub-category says why it was not moved', () => {
    const { page, notifications } = setup();
    page.onMoveRefused();
    expect(notifications.error).toHaveBeenCalledExactlyOnceWith(
      'admin.categories.toast.moveUnderItself',
    );
  });

  describe('a category that has not loaded yet', () => {
    const node = (id: number, type = 'CATEGORY') => ({ id, type, descs: [] }) as CategoryRef;
    const full = (id: number): AdminCategory => ({ id, active: true, descs: [] });

    it('a new sub-category stays when the answer for its parent arrives late', () => {
      const { page, answers } = setup();
      page.select(node(7));
      page.add();
      answers.get(7)!.next(full(7));

      expect(page.editorModel()?.mode).toBe('add');
      expect(page.editorModel()?.category.id).toBeUndefined();
      expect(page.editorModel()?.category.parent?.id).toBe(7);
    });

    it('of two quick clicks the last one is edited, whichever answer comes last', () => {
      const { page, answers } = setup();
      page.select(node(1));
      page.select(node(2));
      answers.get(2)!.next(full(2));
      answers.get(1)!.next(full(1));

      expect(page.editorModel()?.category.id).toBe(2);
    });

    it('the category edited before is not left in the editor, also when the load fails', () => {
      const { page, answers, notifications } = setup();
      page.select(node(1));
      answers.get(1)!.next(full(1));
      page.select(node(2));
      expect(page.editorModel()).toBeUndefined();

      answers.get(2)!.error(failure(500));
      expect(page.editorModel()).toBeUndefined();
      expect(notifications.error).toHaveBeenCalledExactlyOnceWith(
        'admin.categories.toast.loadError',
      );
    });

    it('Add follows the type of the category that was clicked', () => {
      const { page } = setup();
      page.select(node(1, 'TEMPLATE'));
      expect(page.addDisabled()).toBe(true);
      page.select(node(2));
      expect(page.addDisabled()).toBe(false);
    });
  });

  describe('a failed delete or move', () => {
    const detail = 'The category or one of its sub-categories is in use: 3 messages.';

    function deleteWith(apiFailure: HttpErrorResponse) {
      const ctx = setup(apiFailure);
      ctx.page.selectedNode.set({ id: 7, descs: [{ lang: 'en', name: 'Lights' }] } as CategoryRef);
      ctx.page.deleteSelected();
      ctx.accept();
      return ctx.notifications;
    }

    it('a delete the server refuses with a reason shows that reason', () => {
      const notifications = deleteWith(failure(409, detail));
      expect(notifications.error).toHaveBeenCalledExactlyOnceWith(
        'admin.categories.toast.deleteRefused',
        { detail },
      );
    });

    it('a refused delete without a reason shows the plain error', () => {
      const notifications = deleteWith(failure(409));
      expect(notifications.error).toHaveBeenCalledExactlyOnceWith(
        'admin.categories.toast.deleteError',
      );
    });

    it('any other failed delete shows the plain error, even with a detail', () => {
      const notifications = deleteWith(failure(500, 'Something broke'));
      expect(notifications.error).toHaveBeenCalledExactlyOnceWith(
        'admin.categories.toast.deleteError',
      );
    });

    it('a move the server refuses with a reason shows that reason', () => {
      const moveDetail = 'A category cannot be moved under itself or one of its sub-categories';
      const { page, notifications, accept } = setup(failure(400, moveDetail));
      page.onNodeMoved({ movedId: 1, targetParentId: 2 });
      accept();
      expect(notifications.error).toHaveBeenCalledExactlyOnceWith(
        'admin.categories.toast.moveRefused',
        { detail: moveDetail },
      );
    });

    it('any other failed move shows the plain error', () => {
      const { page, notifications, accept } = setup(failure(500, 'Something broke'));
      page.onNodeMoved({ movedId: 1, targetParentId: null });
      accept();
      expect(notifications.error).toHaveBeenCalledExactlyOnceWith(
        'admin.categories.toast.moveError',
      );
    });
  });
});

describe('CategoriesPage — the message a test result refers to', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  it('opens over the page, with the menu of the message, and the page stays', async () => {
    TestBed.configureTestingModule({
      providers: [
        provideRouter([{ path: 'categories', component: CategoriesPage }]),
        { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
        provideHttpClient(),
        provideHttpClientTesting(),
        provideTestTransloco(),
        provideNiordIcons(),
        provideFakeAuthFacade({ isAuthenticated: true }),
        provideFakeDomainFacade(),
      ],
    });
    const harness = await RouterTestingHarness.create();
    const page = await harness.navigateByUrl('/categories', CategoriesPage);
    const http = TestBed.inject(HttpTestingController);

    TestBed.inject(MessageDetailsDialogService).open('NM-1-26', ['NM-1-26']);
    await vi.waitFor(() => {
      TestBed.tick();
      http
        .expectOne((req) => req.url === '/rest/messages/message/NM-1-26')
        .flush({ id: 'u-1', shortId: 'NM-1-26', descs: [{ lang: 'en', title: 'Buoy adrift' }] });
    });
    await vi.waitFor(() => {
      TestBed.tick();
      expect(document.querySelector('.niord-drawer-panel')?.textContent).toContain('Buoy adrift');
      expect(document.querySelector('.niord-drawer-panel app-message-details-menu')).not.toBeNull();
    });
    expect(harness.routeDebugElement?.componentInstance).toBe(page);
  });
});
