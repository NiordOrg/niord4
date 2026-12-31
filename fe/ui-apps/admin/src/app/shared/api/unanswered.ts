import { HttpErrorResponse } from '@angular/common/http';

/**
 * Whether a request ended without any answer (the network failed), so that nobody can say whether
 * the server carried it out. A refusal and a fault are both answers.
 */
export function wasUnanswered(error: unknown): boolean {
  return error instanceof HttpErrorResponse && error.status === 0;
}
