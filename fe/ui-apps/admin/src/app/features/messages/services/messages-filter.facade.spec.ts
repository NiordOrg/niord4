import { TestBed } from '@angular/core/testing';
import { signal } from '@angular/core';
import { describe, expect, it } from 'vitest';

import { AuthFacade } from '../../../core/auth/facades/auth.facade';
import { DomainFacade } from '../../../core/domain/facades/domain.facade';
import type { Domain } from '../../../core/domain/models/domain.model';
import { MAP_EXTENT_TOKEN } from '../tokens/map-extent.token';
import { MessagesFilterFacade } from './messages-filter.facade';
import { MessagesShellFacade } from './messages-shell.facade';
import { provideTestTransloco } from '../../../shared/testing/transloco-testing';

function setup(opts?: {
  available?: readonly Domain[];
  isAuthenticated?: boolean;
  domainUserRole?: boolean;
}) {
  const available = opts?.available ?? [];

  const isAuthenticated = signal(opts?.isAuthenticated ?? false);
  const hasDomainUserRole = signal(opts?.domainUserRole ?? false);
  const auth = {
    isAuthenticated,
    hasDomainUserRole,
    permissions: signal({ editor: false, admin: false, sysadmin: false }),
  };

  const searchDomain = signal<Domain | undefined>(undefined);
  const domain = {
    searchDomain,
    searchPublicMessages: signal(false),
    defaultSortBy: signal('AREA' as const),
    defaultSortOrder: signal('ASC' as const),
    resolveById: (id: string | undefined) => available.find((d) => d.domainId === id),
    canEditMessageSeries: () => signal(false),
    setSearchDomain: (d: Domain | undefined) => searchDomain.set(d),
  };

  const shell = {
    isMap: signal(false),
    viewMode: signal('table' as const),
    showFilter: signal(true),
    requiresSearch: signal(true),
    maxPageSize: signal(200),
  };

  const mapExtent = signal(undefined);

  TestBed.configureTestingModule({
    providers: [
      provideTestTransloco(),
      { provide: AuthFacade, useValue: auth },
      { provide: DomainFacade, useValue: domain },
      { provide: MessagesShellFacade, useValue: shell },
      { provide: MAP_EXTENT_TOKEN, useValue: mapExtent },
    ],
  });

  return { facade: TestBed.inject(MessagesFilterFacade), searchDomain, hasDomainUserRole };
}

describe('MessagesFilterFacade.toggleSort', () => {
  it('same field flips ASC to DESC', () => {
    const { facade } = setup();
    facade.setSortBy('AREA');
    facade.setSortOrder('ASC');

    facade.toggleSort('AREA');

    expect(facade.sortBy()).toBe('AREA');
    expect(facade.sortOrder()).toBe('DESC');
  });

  it('same field flips DESC to ASC', () => {
    const { facade } = setup();
    facade.setSortBy('AREA');
    facade.setSortOrder('DESC');

    facade.toggleSort('AREA');

    expect(facade.sortOrder()).toBe('ASC');
  });

  it('different field sets sortBy to the new field and order to ASC', () => {
    const { facade } = setup();
    facade.setSortBy('AREA');
    facade.setSortOrder('DESC');

    facade.toggleSort('ID');

    expect(facade.sortBy()).toBe('ID');
    expect(facade.sortOrder()).toBe('ASC');
  });

  it('switching from a non-default field resets to ASC', () => {
    const { facade } = setup();
    facade.setSortBy('ID');
    facade.setSortOrder('DESC');

    facade.toggleSort('PUBLISH_DATE');

    expect(facade.sortBy()).toBe('PUBLISH_DATE');
    expect(facade.sortOrder()).toBe('ASC');
  });
});

describe('MessagesFilterFacade domain -> searchDomain sync', () => {
  const nw: Domain = { domainId: 'nw', messageSeries: [{ seriesId: 's1', mainType: 'NW' }] };

  it('mirrors the enabled domain slice into searchDomain', () => {
    const { facade, searchDomain } = setup();
    facade.setSliceValue('domain', { domain: nw });
    facade.setEnabled('domain', true);
    TestBed.tick();
    expect(searchDomain()).toEqual(nw);
  });

  it('clears searchDomain when the domain filter is cleared (clearFilter)', () => {
    const { facade, searchDomain } = setup();
    facade.setSliceValue('domain', { domain: nw });
    facade.setEnabled('domain', true);
    TestBed.tick();
    facade.clearFilter('domain');
    TestBed.tick();
    expect(searchDomain()).toBeUndefined();
  });

  it('clears searchDomain on clearAll (regression: was left stale, forcing public-only statuses)', () => {
    const { facade, searchDomain } = setup();
    facade.setSliceValue('domain', { domain: nw });
    facade.setEnabled('domain', true);
    TestBed.tick();
    facade.clearAll();
    TestBed.tick();
    expect(searchDomain()).toBeUndefined();
  });

  it('clears searchDomain when the domain filter is disabled (regression)', () => {
    const { facade, searchDomain } = setup();
    facade.setSliceValue('domain', { domain: nw });
    facade.setEnabled('domain', true);
    TestBed.tick();
    facade.setEnabled('domain', false);
    TestBed.tick();
    expect(searchDomain()).toBeUndefined();
  });

  it('syncs searchDomain when a domain is restored from the URL (regression: deferDomainResolution/assignParams)', () => {
    const { facade, searchDomain } = setup({ available: [nw] });
    facade.applyQueryParams('domain=nw');
    TestBed.tick();
    expect(searchDomain()).toEqual(nw);
  });

  it('clears searchDomain when a later URL apply drops the domain param (regression: back-and-forth)', () => {
    const { facade, searchDomain } = setup({ available: [nw] });
    facade.applyQueryParams('domain=nw');
    TestBed.tick();
    expect(searchDomain()).toEqual(nw);
    facade.applyQueryParams('');
    TestBed.tick();
    expect(searchDomain()).toBeUndefined();
  });
});

describe('MessagesFilterFacade filters that need a role in the domain', () => {
  const offered = (facade: MessagesFilterFacade) =>
    facade.filterToggleItems().map((item) => item.label);

  it.each([
    { who: 'nobody signed in', isAuthenticated: false },
    { who: 'a signed-in person without a role', isAuthenticated: true },
  ])('offers neither User nor Comments to $who', ({ isAuthenticated }) => {
    const { facade } = setup({ isAuthenticated });
    expect(offered(facade)).toContain('menu.filter.text');
    expect(offered(facade)).not.toContain('menu.filter.user');
    expect(offered(facade)).not.toContain('menu.filter.comments');
  });

  it('offers both with the role', () => {
    const { facade } = setup({ isAuthenticated: true, domainUserRole: true });
    expect(offered(facade)).toContain('menu.filter.user');
    expect(offered(facade)).toContain('menu.filter.comments');
  });

  it('does not show, count or send them from an address opened without the role', () => {
    const { facade } = setup({ isAuthenticated: true });
    facade.applyQueryParams('comments=ANY&username=alice&query=buoy');
    TestBed.tick();
    expect(facade.enabled('comments')()).toBe(false);
    expect(facade.enabled('user')()).toBe(false);
    expect(facade.enabledFilterCount()).toBe(1);
    expect(facade.requestParams()).toBe('query=buoy');
  });

  it('applies them once the role is known, and leaves them out again where it is missing', () => {
    const { facade, hasDomainUserRole } = setup({ isAuthenticated: true });
    facade.applyQueryParams('comments=ANY&username=alice');
    TestBed.tick();

    hasDomainUserRole.set(true);
    TestBed.tick();
    expect(facade.enabled('comments')()).toBe(true);
    expect(facade.enabled('user')()).toBe(true);
    expect(facade.enabledFilterCount()).toBe(2);
    expect(facade.requestParams()).toBe('comments=ANY&username=alice');

    hasDomainUserRole.set(false);
    TestBed.tick();
    expect(facade.enabledFilterCount()).toBe(0);
    expect(facade.requestParams()).toBe('');
  });
});
