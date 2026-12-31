import { describe, expect, it } from 'vitest';

import { publicationFilterError } from './publication-filter-error';

describe('publicationFilterError', () => {
  /**
   * The refusal belongs to ONE chip.
   *
   * Left unreported it renders as an empty result — which reads as an answer
   * about the publication rather than as a failure to apply the filter.
   */
  it('says in its own words that the publication is not there or not available', () => {
    const error = publicationFilterError({
      status: 400,
      error: { code: 'PUBLICATION_UNRESOLVABLE', message: 'English text with an id' },
    });
    expect(error).toEqual({ key: 'messages.filter.publicationUnresolvable' });
  });

  /** A refusal this build has no sentence for is still said, in the server's. */
  it('reports the server message for any other publication refusal', () => {
    const error = publicationFilterError({
      status: 400,
      error: { code: 'PUBLICATION_EMPTY', message: 'EfS 27/2026 resolves to no message set' },
    });
    expect(error).toEqual({
      key: 'messages.filter.publicationError',
      params: { detail: 'EfS 27/2026 resolves to no message set' },
    });
  });

  /** A bare code at least names the rule; describing nothing is worse. */
  it('falls back to the code when the refusal carries no message', () => {
    expect(
      publicationFilterError({ status: 400, error: { code: 'PUBLICATION_NOT_FOUND' } }),
    ).toMatchObject({ params: { detail: 'PUBLICATION_NOT_FOUND' } });
  });

  /** Every other failure stays the list's, where the retry lives. */
  it('ignores a refusal that is not about a publication', () => {
    expect(
      publicationFilterError({ status: 400, error: { code: 'AREA_UNRESOLVABLE' } }),
    ).toBeUndefined();
  });

  it('ignores a server error, which is not a filter the user can fix', () => {
    expect(
      publicationFilterError({ status: 500, error: { code: 'PUBLICATION_UNRESOLVABLE' } }),
    ).toBeUndefined();
  });

  it('ignores a body that is not the coded envelope', () => {
    expect(publicationFilterError({ status: 400, error: 'Bad Request' })).toBeUndefined();
    expect(publicationFilterError(null)).toBeUndefined();
    expect(publicationFilterError(undefined)).toBeUndefined();
  });
});
