import { HttpErrorResponse } from '@angular/common/http';
import { describe, expect, it } from 'vitest';

import { overUploadLimit } from './upload-limit';

const answer = (status: number, error: unknown) => new HttpErrorResponse({ status, error });

describe('overUploadLimit', () => {
  it.each([
    { name: "the proxy's page", error: answer(413, '<html>413</html>'), over: true },
    {
      name: "the server's sentence without the limit",
      error: answer(413, { detail: 'Maximum upload size exceeded' }),
      over: true,
    },
    {
      name: 'a 413 with a reason of its own',
      error: answer(413, { detail: 'The archive holds too many files' }),
      over: false,
    },
    { name: 'another refusal', error: answer(400, { detail: 'Not a list' }), over: false },
    { name: 'something that is no answer', error: new Error('x'), over: false },
  ])('$name: $over', ({ error, over }) => {
    expect(overUploadLimit(error)).toBe(over);
  });
});
