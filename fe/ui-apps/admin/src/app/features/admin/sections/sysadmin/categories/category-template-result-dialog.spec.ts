import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { provideHttpClientTesting } from '@angular/common/http/testing';
import { afterEach, describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { LanguageService } from '../../../../../core/main-shell/services/language.service';
import { provideNiordIcons } from '../../../../../shared/icons/niord-icons';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import type { Message } from '../../../../messages/models/message.model';
import { MessageDetailsDialogService } from '../../../../messages/services/message-details-dialog.service';
import { CategoryTemplateResultDialog } from './category-template-result-dialog';

describe('CategoryTemplateResultDialog', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
  });

  it("a reference's ID opens the message it points to, and the result stays", async () => {
    const detailsDialog = { open: vi.fn() };
    TestBed.configureTestingModule({
      providers: [
        { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
        {
          provide: LanguageService,
          useValue: {
            modelLanguages: [{ value: 'en', label: 'English', locale: 'en-GB' }],
            selectedLanguage: signal('en'),
          },
        },
        { provide: MessageDetailsDialogService, useValue: detailsDialog },
        provideHttpClient(),
        provideHttpClientTesting(),
        provideTestTransloco(),
        provideNiordIcons(),
      ],
    });
    const fixture = TestBed.createComponent(CategoryTemplateResultDialog);
    fixture.componentInstance.open({
      descs: [{ lang: 'en', title: 'The result' }],
      references: [{ messageId: 'NM-1-26', type: 'REFERENCE' }],
    } as unknown as Message);
    fixture.detectChanges();
    await fixture.whenStable();

    document.querySelector<HTMLElement>('.reference-link')!.click();

    expect(detailsDialog.open).toHaveBeenCalledExactlyOnceWith('NM-1-26', ['NM-1-26']);
    expect(fixture.componentInstance.visible()).toBe(true);
  });
});
