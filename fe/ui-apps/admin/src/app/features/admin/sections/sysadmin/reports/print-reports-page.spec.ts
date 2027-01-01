import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { describe, expect, it, vi } from 'vitest';

import { TicketedDownloadService } from '../../../../../core/auth/services/ticketed-download.service';
import { NotificationService } from '../../../../../core/notifications/notification.service';
import { ConfirmService } from '../../../../../shared/services/confirm.service';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import { MessageReportsAdminApiService } from '../../../services/api/message-reports-admin-api.service';
import { PrintReportsPage } from './print-reports-page';
import type { ReportEditorModel } from './report-editor';
import { ReportsFacade } from './reports.facade';

interface PageInternals {
  editorModel: {
    (): ReportEditorModel | undefined;
    set: (value: ReportEditorModel | undefined) => void;
  };
  onEditorSaved: (saved: ReportEditorModel) => void;
}

const model = (reportId: string): ReportEditorModel => ({
  mode: 'edit',
  report: { reportId, name: reportId, templatePath: 'reports/a.ftl' },
});

describe('PrintReportsPage', () => {
  it('a save of a report opened before keeps the open one, and loads the list again', () => {
    const refresh = vi.fn();
    TestBed.configureTestingModule({
      providers: [
        provideTestTransloco(),
        { provide: MessageReportsAdminApiService, useValue: { uploadUrl: () => '/x' } },
        { provide: TicketedDownloadService, useValue: {} },
        { provide: NotificationService, useValue: {} },
      ],
    });
    TestBed.overrideComponent(PrintReportsPage, {
      set: {
        template: '',
        providers: [
          { provide: ReportsFacade, useValue: { reports: signal([]), refresh } },
          ConfirmService,
        ],
      },
    });
    const page = TestBed.createComponent(PrintReportsPage)
      .componentInstance as unknown as PageInternals;
    const [first, second] = [model('first'), model('second')];
    page.editorModel.set(second);

    page.onEditorSaved(first);
    expect(page.editorModel()).toBe(second);
    expect(refresh).toHaveBeenCalledTimes(1);

    page.onEditorSaved(second);
    expect(page.editorModel()).toBeUndefined();
    expect(refresh).toHaveBeenCalledTimes(2);
  });
});
