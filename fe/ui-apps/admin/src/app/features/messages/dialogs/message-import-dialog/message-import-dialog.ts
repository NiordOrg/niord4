import { HttpClient, type HttpErrorResponse } from '@angular/common/http';
import { Component, computed, inject, signal } from '@angular/core';
import { form, FormField, required } from '@angular/forms/signals';
import { RouterLink } from '@angular/router';
import { TranslocoPipe, TranslocoService } from '@jsverse/transloco';

import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { AuthFacade } from '../../../../core/auth/facades/auth.facade';
import { DomainFacade } from '../../../../core/domain/facades/domain.facade';
import { NotificationService } from '../../../../core/notifications/notification.service';
import { startedJob } from '../../../../shared/api/import-answer';
import { refusalReason } from '../../../../shared/api/refusal-reason';
import { overUploadLimit } from '../../../../shared/api/upload-limit';
import { Dialog } from '../../../../shared/components/dialog/dialog';
import { HelpAnchor } from '../../../../core/main-shell/help/help-anchor';
import { Select } from '../../../../shared/forms/select/select';
import { SingleTagField } from '../../../../shared/forms/single-tag-field/single-tag-field';
import { provideMessageTagsDataSource } from '../../services/api/message-tags-data-source.provider';

/** The import job's deep-link in the Batch Jobs monitor. */
const IMPORT_JOB_LINK = '/sysadmin/batch/msg-archive-import';

/** Only the CVA-bound fields live in the form; the boolean flags are plain toggle signals. */
interface MessageImportFormModel {
  seriesId: string;
  tagId: string | null;
}

/**
 * Dedicated ZIP-import dialog (admin-gated). Reuses the shared import drop-zone look
 * but adds the options form and posts a two-part `FormData` (`file` + a JSON `data`
 * part) to the message-import endpoint, which starts an async batch job. The dialog
 * shows the acknowledgment (+ a "view batch job" link for a system administrator), or why the
 * server refused the archive, and
 * stays open (the list is NOT refreshed — the job runs in the background, visible in
 * Batch Jobs). A refusal that comes after the dialog was closed is told as a notice.
 */
@Component({
  selector: 'app-message-import-dialog',
  imports: [Dialog, HelpAnchor, FormField, Select, RouterLink, SingleTagField, TranslocoPipe],
  providers: [provideMessageTagsDataSource()],
  templateUrl: './message-import-dialog.html',
  host: { class: 'contents' },
})
export class MessageImportDialog {
  private readonly http = inject(HttpClient);
  private readonly transloco = inject(TranslocoService);
  private readonly domain = inject(DomainFacade);
  private readonly notifications = inject(NotificationService);
  private readonly apiBaseUrl = inject(APP_CONFIG).apiBaseUrl;

  protected readonly jobLink = IMPORT_JOB_LINK;
  /** The job's page is in Sysadmin, which refuses everybody else. */
  protected readonly canOpenJob = inject(AuthFacade).hasRole('sysadmin');

  protected readonly visible = signal(false);
  /** Counts the openings, so that an answer stays out of a dialog opened after the one it belongs to. */
  private opening = 0;
  protected readonly dragOver = signal(false);
  protected readonly uploading = signal(false);
  protected readonly selectedFile = signal<File | null>(null);
  protected readonly resultText = signal<string | undefined>(undefined);
  /** Whether the upload the result tells of started a job: only then is there one to open. */
  protected readonly jobStarted = signal(false);

  protected readonly seriesIds = computed(() => [...this.domain.domainMessageSeriesIds()]);

  // The import option flags — plain boolean toggles (no validation), bound to the
  // native radio pairs via [checked]/(change) (Signal Forms radios compare against
  // the string `element.value`, so a boolean field can't drive them).
  protected readonly assignNewUids = signal(false);
  protected readonly preserveStatus = signal(false);
  protected readonly createBaseData = signal(false);
  protected readonly assignDefaultSeries = signal(false);

  private readonly formModel = signal<MessageImportFormModel>({ seriesId: '', tagId: null });
  protected readonly form = form(this.formModel, (path) => {
    required(path.seriesId);
  });

  protected readonly canUpload = computed(() => this.selectedFile() !== null && !this.uploading());

  open(): void {
    this.assignNewUids.set(false);
    this.preserveStatus.set(false);
    this.createBaseData.set(false);
    this.assignDefaultSeries.set(false);
    this.formModel.set({ seriesId: this.domain.domainMessageSeriesIds()[0] ?? '', tagId: null });
    this.form().reset();
    this.selectedFile.set(null);
    this.resultText.set(undefined);
    this.jobStarted.set(false);
    this.uploading.set(false);
    this.opening++;
    this.visible.set(true);
  }

  protected onFileSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    if (file) {
      this.takeFile(file);
    }
    input.value = '';
  }

  protected onDragOver(event: DragEvent): void {
    event.preventDefault();
    if (!this.uploading()) {
      this.dragOver.set(true);
    }
  }

  protected onDragLeave(event: DragEvent): void {
    event.preventDefault();
    const zone = event.currentTarget as HTMLElement;
    if (event.relatedTarget instanceof Node && zone.contains(event.relatedTarget)) {
      return;
    }
    this.dragOver.set(false);
  }

  protected onDrop(event: DragEvent): void {
    event.preventDefault();
    this.dragOver.set(false);
    if (this.uploading()) {
      return;
    }
    const file = event.dataTransfer?.files?.[0];
    if (file) {
      this.takeFile(file);
    }
  }

  /** Take the file, or say which type it must have; either way the file and the result before are gone. */
  private takeFile(file: File): void {
    const accepted = this.acceptsFile(file.name);
    this.selectedFile.set(accepted ? file : null);
    this.jobStarted.set(false);
    this.resultText.set(
      accepted
        ? undefined
        : this.transloco.translate('admin.import.wrongType', {
            fileName: file.name,
            types: '.zip',
          }),
    );
  }

  private acceptsFile(name: string): boolean {
    return name.toLowerCase().endsWith('.zip');
  }

  protected upload(): void {
    const file = this.selectedFile();
    // Asked here as well: a second click can come before the button is drawn disabled.
    if (!file || this.uploading() || this.form().invalid()) {
      return;
    }
    const { seriesId, tagId } = this.formModel();
    const data: Record<string, unknown> = {
      assignNewUids: this.assignNewUids(),
      preserveStatus: this.preserveStatus(),
      createBaseData: this.createBaseData(),
      assignDefaultSeries: this.assignDefaultSeries(),
      seriesId,
      ...(tagId ? { tagId } : {}),
    };
    const formData = new FormData();
    formData.append('file', file);
    formData.append('data', JSON.stringify(data));
    this.uploading.set(true);
    const opening = this.opening;
    const stillOpen = () => this.visible() && this.opening === opening;
    this.http
      .post(`${this.apiBaseUrl}/message-io/import`, formData, { responseType: 'text' })
      .subscribe({
        next: (text) => {
          if (!stillOpen()) {
            return;
          }
          this.uploading.set(false);
          this.resultText.set(text);
          this.jobStarted.set(startedJob(text));
        },
        error: (error: HttpErrorResponse) => {
          const failure = this.failure(file.name, error);
          if (!stillOpen()) {
            this.notifications.error(failure.key, failure.params);
            return;
          }
          this.uploading.set(false);
          this.resultText.set(this.transloco.translate(failure.key, failure.params));
          this.jobStarted.set(false);
        },
      });
  }

  /** The limit for a file above it, the backend's reason where it refused the archive, else the status. */
  private failure(
    fileName: string,
    error: HttpErrorResponse,
  ): { readonly key: string; readonly params: Record<string, unknown> } {
    if (overUploadLimit(error)) {
      return { key: 'shared.fileUpload.tooLarge', params: { fileName } };
    }
    const detail = refusalReason(error);
    return detail === undefined
      ? { key: 'messages.import.error', params: { status: error.status ?? 0 } }
      : { key: 'messages.import.refused', params: { detail } };
  }

  protected close(): void {
    this.visible.set(false);
  }
}
