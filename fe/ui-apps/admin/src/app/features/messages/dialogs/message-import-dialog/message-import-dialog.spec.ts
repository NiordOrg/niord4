import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal, WritableSignal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';
import { TranslocoService } from '@jsverse/transloco';
import { of } from 'rxjs';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import en from '../../../../../../../../languages/en/i18n/admin/en.json';
import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { NotificationService } from '../../../../core/notifications/notification.service';
import { DomainFacade } from '../../../../core/domain/facades/domain.facade';
import { provideFakeAuthFacade, type FakeAuthOptions } from '../../../../shared/testing/fake-auth';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import { TagsApiService } from '../../services/api/tags-api.service';
import { SingleTagField } from '../../../../shared/forms/single-tag-field/single-tag-field';
import { MessageImportDialog } from './message-import-dialog';

const API_BASE_URL = '/rest';
const IMPORT_URL = `${API_BASE_URL}/message-io/import`;

const STARTED = "Started batch job 'msg-archive-import' with file archive.zip";

/** Surface the protected/private members the tests drive without `any`. */
interface DialogAccess {
  open(): void;
  onFileSelected(event: Event): void;
  onDrop(event: DragEvent): void;
  selectedFile(): File | null;
  form: MessageImportDialog['form'];
  assignNewUids: WritableSignal<boolean>;
  preserveStatus: WritableSignal<boolean>;
  createBaseData: WritableSignal<boolean>;
  assignDefaultSeries: WritableSignal<boolean>;
  upload(): void;
  close(): void;
  uploading(): boolean;
  resultText(): string | undefined;
  jobStarted(): boolean;
  acceptsFile(name: string): boolean;
}

function setup(seriesIds: readonly string[] = ['NW-001'], auth: FakeAuthOptions = { admin: true }) {
  const tagsApi = {
    searchTags: vi.fn(() => of([])),
    getTagsByIds: vi.fn(() => of([])),
  } as unknown as TagsApiService;

  const domain = {
    domainMessageSeriesIds: signal<readonly string[]>(seriesIds),
  } as unknown as DomainFacade;

  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      provideHttpClient(),
      provideHttpClientTesting(),
      provideRouter([]),
      provideFakeAuthFacade({ isAuthenticated: true, ...auth }),
      { provide: APP_CONFIG, useValue: { apiBaseUrl: API_BASE_URL, appName: 'Niord' } },
      { provide: DomainFacade, useValue: domain },
      { provide: TagsApiService, useValue: tagsApi },
    ],
  });

  const fixture = TestBed.createComponent(MessageImportDialog);
  const comp = fixture.componentInstance as unknown as DialogAccess;
  const http = TestBed.inject(HttpTestingController);
  fixture.detectChanges();
  return { fixture, comp, http };
}

function mkFile(name: string): File {
  return new File(['zip-bytes'], name, { type: 'application/zip' });
}

function fileChangeEvent(file: File | undefined): Event {
  const input = { files: file ? [file] : [], value: 'x' } as unknown as HTMLInputElement;
  return { target: input } as unknown as Event;
}

function dropEvent(file: File | undefined): DragEvent {
  return {
    preventDefault: vi.fn(),
    dataTransfer: { files: file ? [file] : [] },
  } as unknown as DragEvent;
}

/** Reads a JSON-string FormData part back into an object. */
function dataPart(body: FormData): Record<string, unknown> {
  return JSON.parse(body.get('data') as string) as Record<string, unknown>;
}

describe('MessageImportDialog — file acceptance', () => {
  beforeEach(() => undefined);

  it('accepts a .zip file (case-insensitive)', () => {
    const { comp } = setup();
    expect(comp.acceptsFile('archive.zip')).toBe(true);
    expect(comp.acceptsFile('ARCHIVE.ZIP')).toBe(true);
  });

  it('rejects a non-zip file', () => {
    const { comp } = setup();
    expect(comp.acceptsFile('archive.tar')).toBe(false);
    expect(comp.acceptsFile('notes.txt')).toBe(false);
  });

  it('stores a chosen .zip file from the file input', () => {
    const { comp } = setup();
    comp.onFileSelected(fileChangeEvent(mkFile('msgs.zip')));
    expect(comp.selectedFile()?.name).toBe('msgs.zip');
  });

  it('stores a dropped .zip file', () => {
    const { comp } = setup();
    comp.onDrop(dropEvent(mkFile('drop.zip')));
    expect(comp.selectedFile()?.name).toBe('drop.zip');
  });

  it.each([
    {
      way: 'chosen',
      give: (comp: DialogAccess, file: File) => comp.onFileSelected(fileChangeEvent(file)),
    },
    { way: 'dropped', give: (comp: DialogAccess, file: File) => comp.onDrop(dropEvent(file)) },
  ])('says that a $way file of another type is not uploaded, and drops the one before', (row) => {
    const { comp, http } = setup();
    TestBed.inject(TranslocoService).setTranslation(en, 'en');
    comp.open();
    row.give(comp, mkFile('archive.zip'));
    comp.upload();
    http.expectOne(IMPORT_URL).flush(STARTED);
    expect(comp.jobStarted()).toBe(true);

    row.give(comp, mkFile('notes.txt'));
    expect(comp.selectedFile()).toBeNull();
    expect(comp.jobStarted()).toBe(false);
    expect(comp.resultText()).toBe(
      'The file notes.txt was not uploaded: choose a file of the type .zip.',
    );
  });

  it('drops the result of the file before when another archive is chosen', () => {
    const { comp, http } = setup();
    comp.open();
    comp.onFileSelected(fileChangeEvent(mkFile('one.zip')));
    comp.upload();
    http.expectOne(IMPORT_URL).flush(STARTED);

    comp.onFileSelected(fileChangeEvent(mkFile('two.zip')));
    expect(comp.selectedFile()?.name).toBe('two.zip');
    expect(comp.resultText()).toBeUndefined();
    expect(comp.jobStarted()).toBe(false);
  });
});

describe('MessageImportDialog — upload FormData assembly', () => {
  it('posts a two-part FormData (file + JSON data) to the import endpoint', () => {
    const { comp, http } = setup(['NW-001']);
    comp.open();
    comp.onFileSelected(fileChangeEvent(mkFile('archive.zip')));
    comp.upload();

    const req = http.expectOne(IMPORT_URL);
    expect(req.request.method).toBe('POST');
    expect(req.request.responseType).toBe('text');

    const body = req.request.body as FormData;
    expect(body).toBeInstanceOf(FormData);
    expect((body.get('file') as File).name).toBe('archive.zip');
    expect(typeof body.get('data')).toBe('string');

    req.flush('ok');
    http.verify();
  });

  it('includes all boolean flags and seriesId in the JSON data part', () => {
    const { comp, http } = setup(['NW-001']);
    comp.open();
    comp.assignNewUids.set(true);
    comp.preserveStatus.set(true);
    comp.createBaseData.set(true);
    comp.assignDefaultSeries.set(true);
    comp.form.seriesId().value.set('NW-001');
    comp.onFileSelected(fileChangeEvent(mkFile('archive.zip')));
    comp.upload();

    const req = http.expectOne(IMPORT_URL);
    const data = dataPart(req.request.body as FormData);
    expect(data['assignNewUids']).toBe(true);
    expect(data['preserveStatus']).toBe(true);
    expect(data['createBaseData']).toBe(true);
    expect(data['assignDefaultSeries']).toBe(true);
    expect(data['seriesId']).toBe('NW-001');

    req.flush('ok');
    http.verify();
  });

  it('omits tagId from the data part when no tag is selected', () => {
    const { comp, http } = setup(['NW-001']);
    comp.open();
    comp.onFileSelected(fileChangeEvent(mkFile('archive.zip')));
    comp.upload();

    const req = http.expectOne(IMPORT_URL);
    const data = dataPart(req.request.body as FormData);
    expect('tagId' in data).toBe(false);

    req.flush('ok');
    http.verify();
  });

  it('includes tagId in the data part when a tag is selected', () => {
    const { comp, http } = setup(['NW-001']);
    comp.open();
    comp.form.tagId().value.set('tag-42');
    comp.onFileSelected(fileChangeEvent(mkFile('archive.zip')));
    comp.upload();

    const req = http.expectOne(IMPORT_URL);
    const data = dataPart(req.request.body as FormData);
    expect(data['tagId']).toBe('tag-42');

    req.flush('ok');
    http.verify();
  });

  it('picks a tag it may add messages to: the backend refuses a public tag of another domain', () => {
    const { fixture, comp } = setup();
    comp.open();
    fixture.detectChanges();
    const field = fixture.debugElement.query(By.directive(SingleTagField));
    expect((field.componentInstance as SingleTagField).changesTag()).toBe(true);
  });

  it('does not post when no file has been selected', () => {
    const { comp, http } = setup(['NW-001']);
    comp.open();
    comp.upload();
    http.expectNone(IMPORT_URL);
    http.verify();
  });

  it('does not post when the form is invalid (no series available to seed seriesId)', () => {
    const { comp, http } = setup([]);
    comp.open();
    comp.onFileSelected(fileChangeEvent(mkFile('archive.zip')));
    comp.upload();
    http.expectNone(IMPORT_URL);
    http.verify();
  });
});

describe('MessageImportDialog — the link to the batch job', () => {
  it.each([
    { role: 'an administrator', auth: { admin: true }, shown: false },
    { role: 'a system administrator', auth: { admin: true, sysadmin: true }, shown: true },
  ])('$role sees the answer, and the link: $shown', ({ auth, shown }) => {
    const { fixture, comp, http } = setup(['NW-001'], auth);
    comp.open();
    fixture.detectChanges();
    comp.onFileSelected(fileChangeEvent(mkFile('archive.zip')));
    comp.upload();
    http.expectOne(IMPORT_URL).flush(STARTED);
    fixture.detectChanges();

    const doc = (fixture.nativeElement as HTMLElement).ownerDocument;
    expect(doc.querySelector<HTMLTextAreaElement>('textarea[readonly]')?.value).toBe(STARTED);
    expect(doc.querySelector('a[href="/sysadmin/batch/msg-archive-import"]') !== null).toBe(shown);
  });

  it.each([
    {
      name: 'a refusal shows the reason of the server',
      status: 400,
      body: JSON.stringify({
        status: 400,
        detail: 'The file archive.zip cannot be read: the archive holds more than 20000 files',
      }),
      shown:
        'Not imported: The file archive.zip cannot be read: the archive holds more than 20000 files',
    },
    {
      name: 'a file over the limit is told the limit',
      status: 413,
      body: '<html><title>413 Request Entity Too Large</title></html>',
      shown: 'archive.zip was not uploaded: a file must be smaller than 50 MB.',
    },
    {
      name: 'a server fault shows its status',
      status: 500,
      body: '',
      shown: 'Error importing messages (error 500)',
    },
  ])('$name, and no link to a job that never started', ({ status, body, shown }) => {
    const { fixture, comp, http } = setup(['NW-001'], { admin: true, sysadmin: true });
    TestBed.inject(TranslocoService).setTranslation(en, 'en');
    comp.open();
    fixture.detectChanges();
    comp.onFileSelected(fileChangeEvent(mkFile('archive.zip')));
    comp.upload();
    http.expectOne(IMPORT_URL).flush(body, { status, statusText: 'x' });
    fixture.detectChanges();

    const doc = (fixture.nativeElement as HTMLElement).ownerDocument;
    expect(doc.querySelector<HTMLTextAreaElement>('textarea[readonly]')?.value).toBe(shown);
    expect(doc.querySelector('a[href="/sysadmin/batch/msg-archive-import"]')).toBeNull();
  });
});

describe('MessageImportDialog — an upload that takes a while', () => {
  it('uploads the archive once, however fast Import is pressed again', () => {
    const { comp, http } = setup();
    comp.open();
    comp.onFileSelected(fileChangeEvent(mkFile('archive.zip')));
    comp.upload();
    comp.upload();
    http.expectOne(IMPORT_URL).flush(STARTED);
    http.verify();
  });

  function reopened() {
    const env = setup();
    const notifyError = vi.spyOn(TestBed.inject(NotificationService), 'error');
    env.comp.open();
    env.comp.onFileSelected(fileChangeEvent(mkFile('first.zip')));
    env.comp.upload();
    const first = env.http.expectOne(IMPORT_URL);
    env.comp.close();
    env.comp.open();
    env.comp.onFileSelected(fileChangeEvent(mkFile('second.zip')));
    env.comp.upload();
    const second = env.http.expectOne(IMPORT_URL);
    return { ...env, first, second, notifyError };
  }

  it('keeps the answer to an earlier upload out of the dialog opened since', () => {
    const { comp, first, second, notifyError } = reopened();
    first.flush(STARTED);
    expect(comp.resultText()).toBeUndefined();
    expect(comp.jobStarted()).toBe(false);
    expect(comp.uploading()).toBe(true);
    expect(notifyError).not.toHaveBeenCalled();

    second.flush('the second answer');
    expect(comp.resultText()).toBe('the second answer');
    expect(comp.uploading()).toBe(false);
  });

  it('tells a late refusal as a notice, since its dialog is gone', () => {
    const { comp, first, notifyError } = reopened();
    first.flush(JSON.stringify({ detail: 'first.zip is not an archive' }), {
      status: 400,
      statusText: 'x',
    });
    expect(notifyError).toHaveBeenCalledExactlyOnceWith('messages.import.refused', {
      detail: 'first.zip is not an archive',
    });
    expect(comp.resultText()).toBeUndefined();
    expect(comp.uploading()).toBe(true);
  });
});
