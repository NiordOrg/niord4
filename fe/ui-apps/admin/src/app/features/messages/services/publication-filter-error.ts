/**
 * Whether a failed message search failed because of the publication filter.
 *
 * A publication that cannot be resolved to a set of messages is refused with a
 * `400` naming the reason — and the refusal is about ONE chip, not about the
 * list. Reported as a list-level failure it reads as "search is broken"; not
 * reported at all it reads as "this publication contains nothing", which is the
 * worse of the two because it looks like an answer.
 *
 * Matched on the code's prefix rather than an enumeration of codes: the
 * catalogue names several publication refusals and will name more, and a filter
 * that stops explaining itself the day a code is added is a filter that will
 * silently go back to looking empty.
 *
 * Pure on purpose — the caller owns the translation.
 */
interface SearchErrorResponse {
  readonly status?: number;
  readonly error?: { readonly code?: string; readonly message?: string } | string | null;
}

const PUBLICATION_CODE_PREFIX = 'PUBLICATION';

/** The publication does not exist, is not released yet, or is another desk's: the server does not say which. */
const UNRESOLVABLE = 'PUBLICATION_UNRESOLVABLE';

/** A sentence of this application where it has one, and the server's own text otherwise. */
export interface PublicationFilterError {
  readonly key: string;
  readonly params?: { readonly detail: string };
}

/**
 * What to say under the publication chip, or `undefined` when the failure was
 * not the publication filter's.
 */
export function publicationFilterError(response: unknown): PublicationFilterError | undefined {
  const failure = response as SearchErrorResponse | undefined | null;
  if (!failure || failure.status !== 400) {
    return undefined;
  }
  const body = failure.error;
  if (!body || typeof body === 'string') {
    return undefined;
  }
  if (!body.code?.startsWith(PUBLICATION_CODE_PREFIX)) {
    return undefined;
  }
  if (body.code === UNRESOLVABLE) {
    return { key: 'messages.filter.publicationUnresolvable' };
  }
  // The message where the server wrote one, the code otherwise: an admin acts on
  // "the publication has no resolvable message set", and a bare code at least
  // names the rule rather than describing nothing.
  return {
    key: 'messages.filter.publicationError',
    params: { detail: body.message?.trim() || body.code },
  };
}
