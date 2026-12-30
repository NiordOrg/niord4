import { signal } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router } from '@angular/router';
import { describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { TAG_SELECTION_STORE } from '../../../../core/domain/services/tag-selection-store.token';
import { LanguageService } from '../../../../core/main-shell/services/language.service';
import { provideNiordIcons } from '../../../../shared/icons/niord-icons';
import { provideFakeAuthFacade } from '../../../../shared/testing/fake-auth';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import { MessagePrintService } from '../../../messages/services/message-print.service';
import { provideFakeMessageTagActions } from '../../../messages/testing/fake-message-tag-actions';
import { EditorCommentsStore } from '../../services/editor-comments.store';
import { EditorFacade } from '../../services/editor-facade';
import { EditorFieldsService } from '../../services/editor-fields.service';
import { EditorActionMenu } from './editor-action-menu';

const FIELD_ACTIONS = ['menu.action.fields.expand', 'menu.action.fields.collapse'];

/** The labels the Actions menu offers for a message at the given address. */
function labelsAt(url: string, opts: { created: boolean; isEditor?: boolean }): string[] {
  TestBed.configureTestingModule({
    providers: [
      {
        provide: EditorFacade,
        useValue: {
          message: signal({ id: 'ed-1', created: opts.created ? 'x' : undefined }),
          isEditor: () => opts.isEditor ?? true,
        },
      },
      {
        provide: EditorCommentsStore,
        useValue: { comments: () => [], count: () => 0, reload: () => undefined },
      },
      { provide: EditorFieldsService, useValue: { expandAll: vi.fn(), collapseAll: vi.fn() } },
      {
        provide: LanguageService,
        useValue: { selectedLanguage: signal('en'), modelLanguages: [{ value: 'en' }] },
      },
      { provide: MessagePrintService, useValue: {} },
      provideFakeMessageTagActions(),
      { provide: TAG_SELECTION_STORE, useValue: { getLastSelection: () => signal(undefined) } },
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideFakeAuthFacade({ isAuthenticated: true, editor: true }),
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      provideNiordIcons(),
      provideRouter([]),
    ],
  });
  vi.spyOn(TestBed.inject(Router), 'url', 'get').mockReturnValue(url);
  const fixture = TestBed.createComponent(EditorActionMenu);
  fixture.detectChanges();
  const menu = fixture.componentInstance as unknown as { items: () => { label?: string }[] };
  return menu.items().flatMap((item) => (item.label ? [item.label] : []));
}

describe('EditorActionMenu expand and collapse all fields', () => {
  for (const url of ['/editor/copy/m-1', '/editor/copy/m-1/REFERENCE', '/editor/edit']) {
    it(`are the menu of a message not yet saved at ${url}`, () => {
      expect(labelsAt(url, { created: false })).toEqual(FIELD_ACTIONS);
    });
  }

  it('are offered on the Edit tab of a saved message', () => {
    expect(labelsAt('/editor/edit/ed-1', { created: true })).toEqual(
      expect.arrayContaining(FIELD_ACTIONS),
    );
  });

  it('are not offered on another tab', () => {
    const labels = labelsAt('/editor/status/ed-1', { created: true });
    expect(labels).not.toContain(FIELD_ACTIONS[0]);
    expect(labels).not.toContain(FIELD_ACTIONS[1]);
  });

  it('are not offered to someone who may not edit', () => {
    expect(labelsAt('/editor/copy/m-1', { created: false, isEditor: false })).toEqual([]);
  });
});
