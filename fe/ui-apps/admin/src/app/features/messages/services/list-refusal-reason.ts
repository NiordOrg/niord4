import { refusalReason } from '../../../shared/api/refusal-reason';
import { publicationFilterError } from './publication-filter-error';

/**
 * Why the backend refused the message search, for the list's error banner. `undefined` when it gave no
 * reason, and when the refusal is the publication filter's, which is told under that filter's chip.
 */
export function listRefusalReason(error: unknown): string | undefined {
  return publicationFilterError(error) === undefined ? refusalReason(error) : undefined;
}
