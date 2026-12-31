import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { Component, viewChild } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';

import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { provideNiordIcons } from '../../../../../shared/icons/niord-icons';
import { provideTestTransloco } from '../../../../../shared/testing/transloco-testing';
import { ScriptResourceHistoryDialog } from './script-resource-history-dialog';

@Component({
  imports: [ScriptResourceHistoryDialog],
  template: `<app-script-resource-history-dialog />`,
})
class Host {
  readonly dialog = viewChild.required(ScriptResourceHistoryDialog);
}

async function openWith(history: unknown[]) {
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
      provideTestTransloco(),
      provideNiordIcons(),
    ],
  });
  const fixture = TestBed.createComponent(Host);
  fixture.autoDetectChanges();
  await fixture.whenStable();
  fixture.componentInstance.dialog().open(5, 'FM');
  TestBed.inject(HttpTestingController)
    .expectOne('/rest/script-resources/script-resource/5/history')
    .flush(history);
  await fixture.whenStable();
  const doc = fixture.nativeElement.ownerDocument as Document;
  return {
    fixture,
    header: Array.from(doc.querySelectorAll('[role="dialog"] thead th')).map((th) =>
      th.textContent?.trim(),
    ),
    // Version, user and source of each row; the first cell is the tick, the third the time.
    rows: Array.from(doc.querySelectorAll('[role="dialog"] tbody tr')).map((tr) => {
      const cells = Array.from(tr.querySelectorAll('td')).map((td) => td.textContent?.trim());
      return [cells[1], cells[3], cells[4]];
    }),
  };
}

describe('ScriptResourceHistoryDialog', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
    TestBed.inject(HttpTestingController).verify();
  });

  it('shows who wrote each revision and from where; an older revision has no source', async () => {
    const { header, rows } = await openWith([
      { version: 3, created: 3000, user: 'sysadmin', source: 'import', snapshot: '{}' },
      { version: 2, created: 2000, user: 'editor-user', source: 'editor', snapshot: '{}' },
      { version: 1, created: 1000, snapshot: '{"content":"x"}' },
    ]);
    expect(header).toEqual([
      '',
      'admin.scriptResources.history.version',
      'admin.scriptResources.history.created',
      'admin.scriptResources.history.user',
      'admin.scriptResources.history.source',
    ]);
    expect(rows).toEqual([
      ['3', 'sysadmin', 'admin.scriptResources.history.sourceImport'],
      ['2', 'editor-user', 'admin.scriptResources.history.sourceEditor'],
      ['1', 'admin.scriptResources.history.system', ''],
    ]);
  });

  it('names a revision without an author System, whatever its source', async () => {
    const { rows } = await openWith([
      { version: 1, created: 1000, user: null, source: 'import', snapshot: '{}' },
    ]);
    expect(rows).toEqual([
      ['1', 'admin.scriptResources.history.system', 'admin.scriptResources.history.sourceImport'],
    ]);
  });

  describe('the revisions compared', () => {
    interface Internals {
      singleContent: () => string | undefined;
      diffPair: () => { original: string; modified: string } | undefined;
    }
    const revision = (version: number, created: number, content: string) => ({
      version,
      created,
      snapshot: JSON.stringify({ content }),
    });
    const boxes = () =>
      Array.from(document.querySelectorAll<HTMLInputElement>('[role="dialog"] tbody input'));

    it('two revisions with the same number are chosen and compared one by one', async () => {
      const { fixture } = await openWith([
        revision(5, 5000, 'newest'),
        revision(5, 4000, 'of the import'),
        revision(4, 3000, 'oldest'),
      ]);
      const dialog = fixture.componentInstance.dialog() as unknown as Internals;

      boxes()[1].click();
      await fixture.whenStable();
      expect(boxes().map((box) => box.checked)).toEqual([false, true, false]);
      expect(dialog.singleContent()).toBe('of the import');

      boxes()[0].click();
      await fixture.whenStable();
      expect(boxes().map((box) => box.checked)).toEqual([true, true, false]);
      // A third cannot be added to the two.
      expect(boxes().map((box) => box.disabled)).toEqual([false, false, true]);
      // The older of the two is on the left, though they share a number.
      expect(dialog.diffPair()).toEqual({ original: 'of the import', modified: 'newest' });

      boxes()[1].click();
      await fixture.whenStable();
      expect(dialog.singleContent()).toBe('newest');
      expect(boxes().map((box) => box.disabled)).toEqual([false, false, false]);
    });

    it('puts the older revision on the left, whichever is ticked first', async () => {
      const { fixture } = await openWith([
        revision(3, 3000, 'three'),
        revision(2, 2000, 'two'),
        revision(1, 1000, 'one'),
      ]);
      const dialog = fixture.componentInstance.dialog() as unknown as Internals;
      boxes()[0].click();
      await fixture.whenStable();
      boxes()[2].click();
      await fixture.whenStable();
      expect(dialog.diffPair()).toEqual({ original: 'one', modified: 'three' });
    });
  });

  it('shows the history of the open resource when the one before answers late', async () => {
    const { fixture } = await openWith([]);
    const httpTesting = TestBed.inject(HttpTestingController);
    const url = (id: number) => `/rest/script-resources/script-resource/${id}/history`;
    const revision = (user: string) => ({ version: 1, created: 1000, user, snapshot: '{}' });
    fixture.componentInstance.dialog().open(6, 'JS');
    const late = httpTesting.expectOne(url(6));
    fixture.componentInstance.dialog().open(7, 'FM');
    httpTesting.expectOne(url(7)).flush([revision('of-seven')]);

    // An ended read is cancelled; one that is still listened to gives its late answer.
    if (!late.cancelled) late.flush([revision('of-six')]);
    await fixture.whenStable();
    expect(document.querySelector('[role="dialog"] tbody')?.textContent).toContain('of-seven');
    expect(document.querySelector('[role="dialog"] tbody')?.textContent).not.toContain('of-six');
  });
});
