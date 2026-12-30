import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { APP_CONFIG } from '../../../../../core/config/app-config.token';
import { BatchFileIcon } from './batch-file-icon';

const URL_OF_7 = '/rest/batch/instance/7/thumbnail.png';

function setup() {
  TestBed.configureTestingModule({
    providers: [
      { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
      provideHttpClient(),
      provideHttpClientTesting(),
    ],
  });
  const fixture = TestBed.createComponent(BatchFileIcon);
  fixture.componentRef.setInput('instanceId', 7);
  fixture.detectChanges();
  const image = () => (fixture.nativeElement as HTMLElement).querySelector('img');
  return { fixture, image, httpTesting: TestBed.inject(HttpTestingController) };
}

describe('BatchFileIcon', () => {
  const createObjectURL = vi.fn(() => 'blob:icon');
  const revokeObjectURL = vi.fn();
  const original = { create: URL.createObjectURL, revoke: URL.revokeObjectURL };

  beforeEach(() => {
    createObjectURL.mockClear();
    revokeObjectURL.mockClear();
    URL.createObjectURL = createObjectURL;
    URL.revokeObjectURL = revokeObjectURL;
  });

  afterEach(() => {
    URL.createObjectURL = original.create;
    URL.revokeObjectURL = original.revoke;
  });

  it('fetches the icon through the HTTP client, shows it, and lets it go when destroyed', () => {
    const { fixture, image, httpTesting } = setup();
    expect(image()).toBeNull();

    const request = httpTesting.expectOne(URL_OF_7);
    expect(request.request.responseType).toBe('blob');
    request.flush(new Blob(['icon'], { type: 'image/png' }));
    fixture.detectChanges();
    expect(image()?.getAttribute('src')).toBe('blob:icon');

    fixture.destroy();
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:icon');
  });

  it('draws nothing when the icon cannot be read', () => {
    const { fixture, image, httpTesting } = setup();
    httpTesting.expectOne(URL_OF_7).flush(new Blob(['']), { status: 404, statusText: 'Not Found' });
    fixture.detectChanges();
    expect(image()).toBeNull();
    expect(createObjectURL).not.toHaveBeenCalled();
  });
});
