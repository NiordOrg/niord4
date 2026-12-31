import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component, signal, viewChild } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { TranslocoService } from '@jsverse/transloco';
import { afterEach, describe, expect, it } from 'vitest';

import en from '../../../../../../../../languages/en/i18n/admin/en.json';
import { provideNiordIcons } from '../../../../shared/icons/niord-icons';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import { JsonImportDialog } from './json-import-dialog';

@Component({
  imports: [JsonImportDialog],
  template: `
    <app-json-import-dialog
      titleKey="admin.sources.import.title"
      uploadUrl="/rest/sources/upload-sources"
      entityKey="admin.sections.sources.label"
      [accept]="accept()"
      (closed)="closedCount = closedCount + 1"
    />
  `,
})
class Host {
  readonly dialog = viewChild.required(JsonImportDialog);
  readonly accept = signal('.json');
  closedCount = 0;
}

async function setup() {
  TestBed.configureTestingModule({
    providers: [
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      provideNiordIcons(),
    ],
  });
  const fixture = TestBed.createComponent(Host);
  fixture.autoDetectChanges();
  await fixture.whenStable();
  return {
    fixture,
    host: fixture.componentInstance,
    httpTesting: TestBed.inject(HttpTestingController),
  };
}

function selectFile(fixture: ComponentFixture<unknown>, fileName = 'sources.json'): void {
  const input = fixture.nativeElement.ownerDocument.querySelector(
    'input[type="file"]',
  ) as HTMLInputElement;
  const file = new File(['{}'], fileName, { type: 'application/json' });
  // jsdom has no DataTransfer; assign a minimal FileList stand-in directly.
  Object.defineProperty(input, 'files', { value: [file], configurable: true });
  input.dispatchEvent(new Event('change'));
}

function dropFile(fixture: ComponentFixture<unknown>, fileName = 'sources.json'): void {
  const zone = fixture.nativeElement.ownerDocument.querySelector('.file-drop-zone') as HTMLElement;
  const file = new File(['{}'], fileName, { type: 'application/json' });
  // jsdom has no DataTransfer; dispatch a plain Event with a stubbed payload.
  const event = new Event('drop', { bubbles: true });
  Object.defineProperty(event, 'dataTransfer', {
    value: { files: [file] },
    configurable: true,
  });
  zone.dispatchEvent(event);
}

/** What the dialog's texts read in English, where a test is about the words. */
function loadEnglish(): void {
  TestBed.inject(TranslocoService).setTranslation(en, 'en');
}

function resultOf(fixture: ComponentFixture<unknown>): string {
  return (
    fixture.nativeElement.ownerDocument.querySelector('textarea[readonly]') as HTMLTextAreaElement
  ).value;
}

/** Whether the dialog says that the import runs as a background job. */
function saysItRuns(fixture: ComponentFixture<unknown>): boolean {
  return (fixture.nativeElement.ownerDocument as Document).body.textContent.includes(
    'admin.import.backgroundNote',
  );
}

const STARTED = "Started batch job 'source-import' with file sources.json";

describe('JsonImportDialog', () => {
  afterEach(() => {
    // Dispose any leaked overlay panels across the shared single-fork TestBed.
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
    TestBed.inject(HttpTestingController).verify();
  });

  it('only offers .json files in the picker', async () => {
    const { fixture, host } = await setup();
    host.dialog().open();
    await fixture.whenStable();
    const input = fixture.nativeElement.ownerDocument.querySelector('input[type="file"]');
    expect(input?.getAttribute('accept')).toBe('.json');
  });

  it('auto-uploads on selection and shows the raw backend response, staying open', async () => {
    const { fixture, host, httpTesting } = await setup();
    host.dialog().open();
    await fixture.whenStable();

    selectFile(fixture);
    const req = httpTesting.expectOne('/rest/sources/upload-sources');
    expect(req.request.method).toBe('POST');
    expect(req.request.body instanceof FormData).toBe(true);
    req.flush('Started import job 42');
    await fixture.whenStable();

    const result = fixture.nativeElement.ownerDocument.querySelector('textarea[readonly]');
    expect((result as HTMLTextAreaElement).value).toContain('Started import job 42');
    expect(host.closedCount).toBe(0); // stays open after upload
  });

  it('a failed upload shows the per-section entity error, never a hardcoded charts copy', async () => {
    const { fixture, host, httpTesting } = await setup();
    host.dialog().open();
    await fixture.whenStable();

    selectFile(fixture);
    httpTesting
      .expectOne('/rest/sources/upload-sources')
      .flush('boom', { status: 500, statusText: 'Server Error' });
    await fixture.whenStable();

    const result = fixture.nativeElement.ownerDocument.querySelector(
      'textarea[readonly]',
    ) as HTMLTextAreaElement;
    expect(result.value).toContain('admin.import.error');
    expect(result.value).not.toContain('charts');
  });

  it('a file of another type is not uploaded, and the dialog says which type it takes', async () => {
    const { fixture, host, httpTesting } = await setup();
    loadEnglish();
    host.dialog().open();
    await fixture.whenStable();

    selectFile(fixture, 'notes.txt');
    await fixture.whenStable();

    httpTesting.expectNone('/rest/sources/upload-sources');
    expect(resultOf(fixture)).toBe(
      'The file notes.txt was not uploaded: choose a file of the type .json.',
    );
  });

  it('a refused file shows the reason of the server, and not that a job runs', async () => {
    const { fixture, host, httpTesting } = await setup();
    loadEnglish();
    host.dialog().open();
    await fixture.whenStable();

    selectFile(fixture);
    const detail = 'The file sources.json is not valid JSON: Unexpected end-of-input';
    httpTesting
      .expectOne('/rest/sources/upload-sources')
      .flush(JSON.stringify({ status: 400, detail }), { status: 400, statusText: 'Bad Request' });
    await fixture.whenStable();

    expect(resultOf(fixture)).toBe(`Not imported: ${detail}`);
    expect(document.body.textContent).not.toContain('The import runs as a background job.');
  });

  it.each([
    { from: 'the proxy', body: '<html><title>413 Request Entity Too Large</title></html>' },
    {
      from: 'the server',
      body: JSON.stringify({ status: 413, detail: 'Maximum upload size exceeded' }),
    },
  ])('a file over the limit, refused by $from, is told the limit', async ({ body }) => {
    const { fixture, host, httpTesting } = await setup();
    loadEnglish();
    host.dialog().open();
    await fixture.whenStable();

    selectFile(fixture);
    httpTesting
      .expectOne('/rest/sources/upload-sources')
      .flush(body, { status: 413, statusText: 'Content Too Large' });
    await fixture.whenStable();

    expect(resultOf(fixture)).toBe(
      'sources.json was not uploaded: a file must be smaller than 50 MB.',
    );
  });

  it('says that the import runs as a job before a file is chosen and once the job started', async () => {
    const { fixture, host, httpTesting } = await setup();
    host.dialog().open();
    await fixture.whenStable();
    expect(saysItRuns(fixture)).toBe(true);

    selectFile(fixture);
    httpTesting.expectOne('/rest/sources/upload-sources').flush(STARTED);
    await fixture.whenStable();
    expect(saysItRuns(fixture)).toBe(true);
  });

  it('a new file clears the answer to the one before', async () => {
    const { fixture, host, httpTesting } = await setup();
    host.dialog().open();
    await fixture.whenStable();
    selectFile(fixture);
    httpTesting
      .expectOne('/rest/sources/upload-sources')
      .flush('', { status: 500, statusText: 'Server Error' });
    await fixture.whenStable();
    expect(resultOf(fixture)).toBe('admin.import.error');

    selectFile(fixture);
    await fixture.whenStable();
    expect(resultOf(fixture)).toBe('');
    httpTesting.expectOne('/rest/sources/upload-sources').flush(STARTED);
  });

  it('closing the dialog emits closed (consumers refetch on every close path)', async () => {
    const { fixture, host } = await setup();
    host.dialog().open();
    await fixture.whenStable();

    (host.dialog() as unknown as { close: () => void }).close();
    await fixture.whenStable();
    expect(host.closedCount).toBe(1);
  });

  it('drops a dragged file through the same validate+upload routine', async () => {
    const { fixture, host, httpTesting } = await setup();
    host.dialog().open();
    await fixture.whenStable();

    dropFile(fixture);
    const req = httpTesting.expectOne('/rest/sources/upload-sources');
    expect(req.request.method).toBe('POST');
    expect(req.request.body instanceof FormData).toBe(true);
    req.flush('Started import job 7');
    await fixture.whenStable();

    const result = fixture.nativeElement.ownerDocument.querySelector(
      'textarea[readonly]',
    ) as HTMLTextAreaElement;
    expect(result.value).toContain('Started import job 7');
  });

  it('toggles the is-dragover highlight on dragover/dragleave', async () => {
    const { fixture, host } = await setup();
    host.dialog().open();
    await fixture.whenStable();

    const zone = fixture.nativeElement.ownerDocument.querySelector(
      '.file-drop-zone',
    ) as HTMLElement;
    zone.dispatchEvent(new Event('dragover', { bubbles: true }));
    await fixture.whenStable();
    expect(zone.classList).toContain('is-dragover');

    zone.dispatchEvent(new Event('dragleave', { bubbles: true }));
    await fixture.whenStable();
    expect(zone.classList).not.toContain('is-dragover');
  });

  it('a dropped file of another type is not uploaded, and the dialog says so', async () => {
    const { fixture, host, httpTesting } = await setup();
    host.dialog().open();
    await fixture.whenStable();

    dropFile(fixture, 'notes.txt');
    await fixture.whenStable();

    httpTesting.expectNone('/rest/sources/upload-sources');
    expect(resultOf(fixture)).toBe('admin.import.wrongType');
  });

  it('honours an accept-variant input on both the picker attribute and the guard', async () => {
    const { fixture, host, httpTesting } = await setup();
    host.accept.set('.zip');
    host.dialog().open();
    await fixture.whenStable();

    const input = fixture.nativeElement.ownerDocument.querySelector('input[type="file"]');
    expect(input?.getAttribute('accept')).toBe('.zip');

    // A .json file is refused now; a .zip file uploads.
    selectFile(fixture, 'data.json');
    httpTesting.expectNone('/rest/sources/upload-sources');

    selectFile(fixture, 'data.zip');
    httpTesting.expectOne('/rest/sources/upload-sources').flush('ok');
    await fixture.whenStable();
  });

  it('renders the "view batch job" link only when a job started', async () => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideTestTransloco(),
        provideNiordIcons(),
        provideRouter([]),
      ],
    });
    const fixture = TestBed.createComponent(JobLinkHost);
    fixture.autoDetectChanges();
    await fixture.whenStable();
    const host = fixture.componentInstance;
    const httpTesting = TestBed.inject(HttpTestingController);
    host.dialog().open();
    await fixture.whenStable();

    // No result yet → no link.
    const doc = fixture.nativeElement.ownerDocument as Document;
    expect(doc.querySelector('a[href="/sysadmin/batch/charts-import"]')).toBeNull();

    selectFile(fixture, 'set.zip');
    httpTesting
      .expectOne('/rest/sources/upload-sources')
      .flush("Started batch job 'charts-import' with file set.zip");
    await fixture.whenStable();

    expect(doc.querySelector('a[href="/sysadmin/batch/charts-import"]')).not.toBeNull();

    // An answer that started nothing: the server reports it with 200, and there is no job to open.
    selectFile(fixture, 'set.zip');
    httpTesting
      .expectOne('/rest/sources/upload-sources')
      .flush('Error executing batch job charts-import with file set.zip: no such file');
    await fixture.whenStable();
    expect(doc.querySelector('a[href="/sysadmin/batch/charts-import"]')).toBeNull();
    expect(saysItRuns(fixture)).toBe(false);
  });

  it.each([
    {
      name: 'a refused batch set',
      answer:
        'Processing batch-set zip-file: set.zip\nError processing batch-set zip-file set.zip: ' +
        'the archive holds more than 20000 files and folders',
      runs: false,
    },
    {
      name: 'an accepted batch set',
      answer:
        'Processing batch-set zip-file: set.zip\nScheduling batch job chart-import in 5000 ms\n',
      runs: true,
    },
  ])('$name: the dialog says that it runs: $runs', async ({ answer, runs }) => {
    const { fixture, host, httpTesting } = await setup();
    host.accept.set('.zip');
    host.dialog().open();
    await fixture.whenStable();

    selectFile(fixture, 'set.zip');
    httpTesting.expectOne('/rest/sources/upload-sources').flush(answer);
    await fixture.whenStable();

    expect(resultOf(fixture)).toBe(answer);
    expect(saysItRuns(fixture)).toBe(runs);
  });
});

@Component({
  imports: [JsonImportDialog],
  template: `
    <app-json-import-dialog
      titleKey="admin.batch.import.title"
      uploadUrl="/rest/sources/upload-sources"
      entityKey="admin.sections.batch.label"
      accept=".zip"
      jobLink="/sysadmin/batch/charts-import"
    />
  `,
})
class JobLinkHost {
  readonly dialog = viewChild.required(JsonImportDialog);
}
