import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component, signal, type WritableSignal } from '@angular/core';
import { ActivatedRoute, convertToParamMap, Router } from '@angular/router';
import { of } from 'rxjs';
import { describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { LanguageService } from '../../../../core/main-shell/services/language.service';
import { provideNiordIcons } from '../../../../shared/icons/niord-icons';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import { provideTestSessionZone } from '../../../../shared/testing/zone-testing';
import type { Message } from '../../../messages/models/message.model';
import { MessageDetailsDialogService } from '../../../messages/services/message-details-dialog.service';
import { EditorViewHeader } from '../../components/editor-view-header/editor-view-header';
import { StatusActionPanel } from '../../components/status-action-panel/status-action-panel';
import { EditorFacade } from '../../services/editor-facade';
import { EditorStatusPage } from './editor-status-page';

interface Internals {
  previewLang: WritableSignal<string>;
  languages: readonly { value: string }[];
}

@Component({ selector: 'app-editor-view-header', template: '' })
class StubHeader {}

@Component({ selector: 'app-status-action-panel', template: '' })
class StubActions {}

function setup(appLanguage = 'en') {
  const selectedLanguage = signal(appLanguage);
  const language = {
    modelLanguages: [
      { value: 'en', flagPath: '/img/flags/en.png', locale: 'en-GB' },
      { value: 'da', flagPath: '/img/flags/da.png', locale: 'da' },
    ],
    selectedLanguage,
    activeLocale: signal('en-GB'),
  };
  const facade = {
    message: signal<Message | undefined>(undefined),
    loadStatus: signal('idle'),
    loadExisting: vi.fn(),
  };
  const route = {
    paramMap: of(convertToParamMap({ id: 'm-1' })),
    snapshot: { paramMap: convertToParamMap({ id: 'm-1' }) },
  };

  TestBed.configureTestingModule({
    providers: [
      { provide: LanguageService, useValue: language },
      { provide: EditorFacade, useValue: facade },
      { provide: ActivatedRoute, useValue: route },
      // The editor header hosts a route-based <app-help-anchor> → HelpUrlService needs both.
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      {
        provide: Router,
        useValue: {
          navigate: vi.fn(),
          url: '/editor/status/m-1',
          events: of(),
          routerState: { snapshot: { root: { data: {}, firstChild: null } } },
        },
      },
      provideTestTransloco(),
      provideNiordIcons(),
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestSessionZone('Europe/Copenhagen'),
      { provide: MessageDetailsDialogService, useValue: { open: vi.fn() } },
    ],
  });
  TestBed.overrideComponent(EditorStatusPage, {
    remove: { imports: [EditorViewHeader, StatusActionPanel] },
    add: { imports: [StubHeader, StubActions] },
  });

  const fixture = TestBed.createComponent(EditorStatusPage);
  const internals = fixture.componentInstance as unknown as Internals;
  return { fixture, facade, internals, selectedLanguage };
}

describe('EditorStatusPage preview-language switcher', () => {
  it('defaults the preview language to the current app language', () => {
    const { internals } = setup('da');
    expect(internals.previewLang()).toBe('da');
  });

  it('exposes one pill per configured model language', () => {
    const { internals } = setup();
    expect(internals.languages.map((l) => l.value)).toEqual(['en', 'da']);
  });

  it('changing the preview language does NOT touch the app language', () => {
    const { internals, selectedLanguage } = setup('en');
    internals.previewLang.set('da');
    expect(internals.previewLang()).toBe('da');
    expect(selectedLanguage()).toBe('en');
  });
});

describe('EditorStatusPage message', () => {
  const VERIFIED: Message = {
    id: 'm-1',
    status: 'VERIFIED',
    mainType: 'NM',
    created: '2026-12-01T00:00:00Z',
    references: [{ messageId: 'NM-100-26', type: 'CANCELLATION' }],
  };
  const BY_MESSAGE = '/rest/publication-issues/by-message/m-1';

  it('opens the message a reference points to', () => {
    const { fixture, facade } = setup();
    facade.message.set(VERIFIED);
    fixture.detectChanges();

    (fixture.nativeElement as HTMLElement).querySelector<HTMLElement>('.reference-link')!.click();
    expect(TestBed.inject(MessageDetailsDialogService).open).toHaveBeenCalledExactlyOnceWith(
      'NM-100-26',
      ['NM-100-26'],
    );
  });

  it('marks a message that has no version in the chosen language with the flag of the one shown', () => {
    const { fixture, facade, internals } = setup('en');
    const flag = () =>
      (fixture.nativeElement as HTMLElement).querySelector(
        'app-message-details-renderer app-language-flag img',
      );
    facade.message.set({ ...VERIFIED, descs: [{ lang: 'da', title: 'Dansk titel' }] });
    fixture.detectChanges();
    expect(flag()?.getAttribute('src')).toBe('/img/flags/da.png');

    internals.previewLang.set('da');
    fixture.detectChanges();
    expect(flag()).toBeNull();
  });

  it('asks for the publications again after a publish and after a cancel', async () => {
    const { fixture, facade } = setup();
    const http = TestBed.inject(HttpTestingController);
    const text = () => (fixture.nativeElement as HTMLElement).textContent ?? '';
    const answer = async (rows: unknown[]): Promise<void> => {
      http.expectOne(BY_MESSAGE).flush(rows);
      await fixture.whenStable();
      fixture.detectChanges();
    };
    facade.message.set(VERIFIED);
    fixture.detectChanges();
    await answer([]);
    expect(text()).toContain('editor.status.publications.empty');

    facade.message.set({ ...VERIFIED, status: 'PUBLISHED' });
    fixture.detectChanges();
    await answer([
      {
        issuePublicId: 'week-50',
        seriesId: 'weekly',
        status: 'OPEN',
        membership: 'LIVE',
        names: { en: 'Week 50' },
      },
    ]);
    expect(text()).toContain('Week 50');

    facade.message.set({ ...VERIFIED, status: 'CANCELLED' });
    fixture.detectChanges();
    await answer([]);
    expect(text()).not.toContain('Week 50');

    // Nothing that could move the message between issues changed: no further request.
    facade.message.set({ ...VERIFIED, status: 'CANCELLED', unackComments: 1 });
    fixture.detectChanges();
    http.expectNone(BY_MESSAGE);
  });
});
