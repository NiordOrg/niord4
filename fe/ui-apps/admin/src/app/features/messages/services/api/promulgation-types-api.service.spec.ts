import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';

import { APP_CONFIG } from '../../../../core/config/app-config.token';
import { PromulgationTypesApiService } from './promulgation-types-api.service';

const BY_IDS = '/rest/promulgations/public-promulgation-type';

describe('PromulgationTypesApiService.getByIds', () => {
  let service: PromulgationTypesApiService;
  let httpTesting: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
        provideHttpClient(),
        provideHttpClientTesting(),
      ],
    });
    service = TestBed.inject(PromulgationTypesApiService);
    httpTesting = TestBed.inject(HttpTestingController);
  });

  afterEach(() => httpTesting.verify());

  it('asks for ordinary ids with literal commas between them', () => {
    service.getByIds(['navtex', 'safetynet']).subscribe();
    httpTesting.expectOne(`${BY_IDS}/navtex,safetynet`).flush([]);
  });

  it('takes an id as one path segment, whatever it holds', () => {
    service.getByIds(['a/b', 'c?d', '..']).subscribe();
    httpTesting.expectOne(`${BY_IDS}/a%2Fb,c%3Fd`).flush([]);
  });

  it('asks nothing when no id is left', () => {
    for (const ids of [[], ['..'], ['.', '']]) {
      let result: unknown;
      service.getByIds(ids).subscribe((r) => (result = r));
      expect(result).toEqual([]);
    }
  });
});
