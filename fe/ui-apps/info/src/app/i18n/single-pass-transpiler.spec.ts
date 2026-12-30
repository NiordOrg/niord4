import { TestBed } from '@angular/core/testing';
import { DefaultTranspiler } from '@jsverse/transloco';
import { describe, expect, it } from 'vitest';

import { SinglePassTranspiler } from './single-pass-transpiler';

describe('SinglePassTranspiler', () => {
  const translation = { greeting: 'Hello {{name}}', 'term.sea': 'the sea' };

  function transpiler<T>(type: new () => T): T {
    return TestBed.runInInjectionContext(() => new type());
  }

  function fill(value: unknown, params?: Record<string, unknown>): unknown {
    return transpiler(SinglePassTranspiler).transpile({ value, params, translation, key: 'k' });
  }

  it('gives what the library gives for ordinary texts', () => {
    const library = transpiler(DefaultTranspiler);
    const texts: [unknown, Record<string, unknown> | undefined][] = [
      ['No placeholder', undefined],
      ['{{count}} message(s) of {{ total }}', { count: 0, total: 12 }],
      ['{{n}} and {{n}} again', { n: 'x' }],
      ['{{a.b}}', { a: { b: 'nested' } }],
      ['By {{term.sea}}: {{greeting}}', { name: 'Ann' }],
      ['A missing one: {{nothing}}.', {}],
      ['', { n: 1 }],
      [{ a: 'Hello {{name}}' }, { a: { name: 'Ann' } }],
      [['{{n}}', 'b'], { n: 1 }],
      [undefined, {}],
    ];
    for (const [value, params] of texts) {
      expect(fill(value, params)).toEqual(
        library.transpile({ value, params, translation, key: 'k' }),
      );
    }
  });

  it('shows a value that holds a placeholder as it is', () => {
    expect(fill('Message {{id}}', { id: '{{id}}' })).toBe('Message {{id}}');
    expect(fill('Title: {{title}}', { title: 'a {{greeting}} b $& c' })).toBe(
      'Title: a {{greeting}} b $& c',
    );
  });

  it('stops where texts name one another in a ring', () => {
    const ring = { a: 'a{{b}}', b: 'b{{a}}' };
    expect(
      transpiler(SinglePassTranspiler).transpile({ value: ring.a, translation: ring, key: 'a' }),
    ).toMatch(/^(?:ab)+$/);
  });
});
