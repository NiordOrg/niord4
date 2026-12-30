import { describe, expect, it } from 'vitest';

import { pathSegment, pathSegments } from './path-segment';

describe('pathSegment', () => {
  it('leaves an ordinary value as it is', () => {
    expect(pathSegment('charts-import')).toBe('charts-import');
    expect(pathSegment(101)).toBe('101');
  });

  it('encodes what would end the segment', () => {
    expect(pathSegment('a/b?c#d e')).toBe('a%2Fb%3Fc%23d%20e');
  });

  it('gives nothing for a value the browser would resolve', () => {
    expect(pathSegment('.')).toBe('');
    expect(pathSegment('..')).toBe('');
    expect(pathSegment('...')).toBe('...');
  });
});

describe('pathSegments', () => {
  it('keeps the commas between the ids literal and encodes one inside an id', () => {
    expect(pathSegments(['a', 'b,c', 3])).toBe('a,b%2Cc,3');
  });

  it('leaves out an id that cannot be a segment', () => {
    expect(pathSegments(['..', 'a', '', '.'])).toBe('a');
    expect(pathSegments(['..'])).toBe('');
  });
});
