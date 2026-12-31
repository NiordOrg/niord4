import { Location } from '@angular/common';
import { provideLocationMocks } from '@angular/common/testing';
import { TestBed } from '@angular/core/testing';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { of, throwError } from 'rxjs';

import { LanguageService } from '../../main-shell/services/language.service';
import { DomainService } from './domain.service';
import { DomainsApiService } from './domains-api.service';
import {
  startSessionDomain,
  withoutSessionDomain,
  withSessionDomain,
} from './session-domain-address';

const STORAGE_KEY = 'niord.sessionDomainId';

describe('the session domain on the address', () => {
  it('is added to the address, in place of one already there', () => {
    expect(withSessionDomain('/admin/charts', 'niord-nm')).toBe('/admin/charts?domain=niord-nm');
    expect(withSessionDomain('/messages/table?domain=niord-nw&query=a', 'niord-nm')).toBe(
      '/messages/table?query=a&domain=niord-nm',
    );
    expect(withSessionDomain('/x', 'a&b')).toBe('/x?domain=a%26b');
  });

  it('is cut out of the address, and everything else stays as it was written', () => {
    expect(withoutSessionDomain('/x?domain=niord-nm')).toBe('/x');
    expect(
      withoutSessionDomain('/x?q=a+b%20c&domain=n&searchDomain=m#state=1&iss=https%3A%2F%2Fid'),
    ).toBe('/x?q=a+b%20c&searchDomain=m#state=1&iss=https%3A%2F%2Fid');
    expect(withoutSessionDomain('/x#domain=n')).toBe('/x#domain=n');
  });
});

describe('startSessionDomain', () => {
  beforeEach(() => localStorage.setItem(STORAGE_KEY, 'niord-nw'));
  afterEach(() => localStorage.clear());

  function setup(address: string, failing = false) {
    const lookup = () =>
      failing
        ? throwError(() => new Error('down'))
        : of([{ domainId: 'niord-nw' }, { domainId: 'niord-nm' }]);
    TestBed.configureTestingModule({
      providers: [
        provideLocationMocks(),
        { provide: DomainsApiService, useValue: { lookup } },
        { provide: LanguageService, useValue: { selectedLanguage: () => 'en' } },
      ],
    });
    const location = TestBed.inject(Location);
    location.go(address);
    return { location, domains: TestBed.inject(DomainService) };
  }

  it('starts in the domain the address names, remembers it and takes it off the address', async () => {
    const { location, domains } = setup('/messages/table?query=a&domain=niord-nm');

    await startSessionDomain(domains, location, 'niord-nm');

    expect(domains.sessionDomain()?.domainId).toBe('niord-nm');
    expect(localStorage.getItem(STORAGE_KEY)).toBe('niord-nm');
    expect(location.path(true)).toBe('/messages/table?query=a');
  });

  it('starts in the remembered domain and leaves the address alone when it names none', async () => {
    const { location, domains } = setup('/messages/table?query=a');

    await startSessionDomain(domains, location, undefined);

    expect(domains.sessionDomain()?.domainId).toBe('niord-nw');
    expect(location.path(true)).toBe('/messages/table?query=a');
  });

  it('keeps the domain on the address when the domains cannot be read, for the reload', async () => {
    const { location, domains } = setup('/messages/table?domain=niord-nm', true);

    await startSessionDomain(domains, location, 'niord-nm');

    expect(domains.bootstrapFailed()).toBe(true);
    expect(localStorage.getItem(STORAGE_KEY)).toBe('niord-nw');
    expect(location.path(true)).toBe('/messages/table?domain=niord-nm');
  });
});
