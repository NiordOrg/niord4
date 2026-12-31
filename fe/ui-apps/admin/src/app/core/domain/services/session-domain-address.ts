import type { Location } from '@angular/common';

import type { DomainService } from './domain.service';

/**
 * The query parameter that names the session domain on the address the application is started at.
 * A link may carry it, and a change of domain does: see `DomainFacade.selectSessionDomain`.
 */
export const SESSION_DOMAIN_QUERY_PARAM = 'domain';

/**
 * The address without the session domain. Only that parameter is cut out of the text: the rest of
 * the address, a sign-in answer in the fragment included, stays as it was written.
 */
export function withoutSessionDomain(address: string): string {
  const { path, query, fragment } = parts(address);
  const kept = query.filter((pair) => pair.split('=')[0] !== SESSION_DOMAIN_QUERY_PARAM);
  return join(path, kept, fragment);
}

/** The address with the domain as the one to start in, in place of any it already names. */
export function withSessionDomain(address: string, domainId: string): string {
  const { path, query, fragment } = parts(withoutSessionDomain(address));
  return join(
    path,
    [...query, `${SESSION_DOMAIN_QUERY_PARAM}=${encodeURIComponent(domainId)}`],
    fragment,
  );
}

/**
 * Starts the session domain, from the one the address names if there is one, and takes that name
 * off the address once it is used: the browser remembers the domain from then on, and a name left
 * there would win over a later choice at every reload. It stays when the domains could not be
 * read, so the reload the shell then offers still starts in it.
 *
 * To be run before the router's first navigation, which reads the address.
 */
export async function startSessionDomain(
  domains: DomainService,
  location: Location,
  linkedDomainId: string | undefined,
): Promise<void> {
  await domains.bootstrap(linkedDomainId);
  if (linkedDomainId && domains.sessionDomain()?.domainId === linkedDomainId) {
    location.replaceState(withoutSessionDomain(location.path(true)), '', location.getState());
  }
}

function parts(address: string): { path: string; query: string[]; fragment: string } {
  const hash = address.indexOf('#');
  const fragment = hash < 0 ? '' : address.slice(hash);
  const beforeHash = hash < 0 ? address : address.slice(0, hash);
  const mark = beforeHash.indexOf('?');
  return {
    path: mark < 0 ? beforeHash : beforeHash.slice(0, mark),
    query:
      mark < 0
        ? []
        : beforeHash
            .slice(mark + 1)
            .split('&')
            .filter((pair) => pair.length > 0),
    fragment,
  };
}

function join(path: string, query: readonly string[], fragment: string): string {
  return path + (query.length > 0 ? `?${query.join('&')}` : '') + fragment;
}
