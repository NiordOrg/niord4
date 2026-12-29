import { describe, expect, it } from 'vitest';

import { opensWithTicket } from './unreleased-document';

const FILE = '/rest/repo/file/publications/x/EfS.pdf';

describe('opensWithTicket', () => {
  it('asks for a ticket for a repository document of an open issue only', () => {
    expect(opensWithTicket('OPEN', FILE)).toBe(true);
    expect(opensWithTicket('PUBLISHED', FILE)).toBe(false);
    expect(opensWithTicket('RETIRED', FILE)).toBe(false);
    expect(opensWithTicket(undefined, FILE)).toBe(false);
  });

  it('never asks for one for a document another host serves', () => {
    expect(opensWithTicket('OPEN', 'https://example.org/rest/repo/file/x.pdf')).toBe(false);
    expect(opensWithTicket('OPEN', '//example.org/rest/repo/file/x.pdf')).toBe(false);
    expect(opensWithTicket('OPEN', '')).toBe(false);
    expect(opensWithTicket('OPEN', undefined)).toBe(false);
  });
});
