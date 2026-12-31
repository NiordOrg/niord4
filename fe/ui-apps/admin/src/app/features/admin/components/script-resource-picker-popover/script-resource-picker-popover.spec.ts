import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, describe, expect, it } from 'vitest';

import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { provideNiordIcons } from '../../../../shared/icons/niord-icons';
import { provideTestTransloco } from '../../../../shared/testing/transloco-testing';
import type { ScriptResource } from '../../services/api/script-resources-api.service';
import { ScriptResourcePickerPopover } from './script-resource-picker-popover';

describe('ScriptResourcePickerPopover', () => {
  afterEach(() => {
    document.querySelectorAll('.cdk-overlay-container').forEach((el) => el.replaceChildren());
    TestBed.inject(HttpTestingController).verify();
  });

  it('lists the type it was opened for last, whichever answer comes last', () => {
    TestBed.configureTestingModule({
      providers: [
        { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
        provideHttpClient(),
        provideHttpClientTesting(),
        provideTestTransloco(),
        provideNiordIcons(),
      ],
    });
    const fixture = TestBed.createComponent(ScriptResourcePickerPopover);
    fixture.detectChanges();
    const httpTesting = TestBed.inject(HttpTestingController);
    const picker = fixture.componentInstance;
    const internals = picker as unknown as {
      filtered: () => readonly ScriptResource[];
      loading: () => boolean;
    };
    const anchor = document.createElement('button');
    const answer = (type: 'FM' | 'JS', path: string) => [{ id: 1, type, path, content: '' }];

    picker.open(anchor, 'FM');
    const late = httpTesting.expectOne('/rest/script-resources/all?type=FM');
    picker.open(anchor, 'JS');
    const current = httpTesting.expectOne('/rest/script-resources/all?type=JS');

    // An ended read is cancelled; one that is still listened to gives its late answer.
    if (!late.cancelled) late.flush(answer('FM', 'templates/a.ftl'));
    expect(internals.filtered()).toEqual([]);
    expect(internals.loading()).toBe(true);

    current.flush(answer('JS', 'scripts/b.js'));
    expect(internals.filtered().map((resource) => resource.path)).toEqual(['scripts/b.js']);
    expect(internals.loading()).toBe(false);
  });
});
