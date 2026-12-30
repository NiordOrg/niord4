import { HttpErrorResponse } from '@angular/common/http';

import { problemDetail } from './problem-detail';

/**
 * Why the backend refused a change of a message's status: the `detail` of any 4xx but a 401, whose
 * session the auth interceptor ends. A server fault (5xx), an answer that never came and a refusal
 * without a detail give `undefined`, and the caller shows its own text: a fault's detail may be raw
 * exception text.
 */
export function refusalReason(error: unknown): string | undefined {
  if (!(error instanceof HttpErrorResponse)) {
    return undefined;
  }
  const refused = error.status >= 400 && error.status < 500 && error.status !== 401;
  return refused ? problemDetail(error) : undefined;
}
