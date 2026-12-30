import { HttpErrorResponse } from '@angular/common/http';
import { describe, expect, it } from 'vitest';

import { refusalReason } from './refusal-reason';

const failure = (status: number, error: unknown = { detail: 'Because' }) =>
  new HttpErrorResponse({ status, error });

describe('refusalReason', () => {
  it.each([400, 403, 404, 409, 422])('gives the detail of a %i', (status) => {
    expect(refusalReason(failure(status))).toBe('Because');
  });

  it.each([0, 401, 500, 503])('gives nothing for a %i, even with a detail', (status) => {
    expect(refusalReason(failure(status))).toBeUndefined();
  });

  it('gives nothing without a detail, or for another error', () => {
    expect(refusalReason(failure(409, null))).toBeUndefined();
    expect(refusalReason(new Error('boom'))).toBeUndefined();
  });
});
