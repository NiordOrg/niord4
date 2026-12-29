/**
 * How the backend's seed script writes a value from another server into SQL,
 * be/scripts/seed-sql.mjs: a text is quoted, a number is a whole number or the run stops, and a
 * missing value is NULL. The backend has no Node tests of its own, so they are here.
 *
 *   npm run test:guards      # from fe/
 */
import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { sql, ts, whole } from '../../be/scripts/seed-sql.mjs';

const refused = /^Error: year of message "a" is not a whole number$/;

describe("the seed script's SQL values", () => {
  it('write a missing value as NULL', () => {
    for (const missing of [null, undefined])
      assert.deepEqual(
        [sql(missing), whole(missing, 'x'), ts(missing, 'x')],
        Array(3).fill('NULL'),
      );
  });

  it('write a text quoted, with its own quotes doubled', () => {
    assert.equal(sql("Læsø's havn"), "'Læsø''s havn'");
  });

  it('write a whole number as its digits', () => {
    assert.deepEqual(
      [0, 7, 2026, -1].map((n) => whole(n, 'x')),
      ['0', '7', '2026', '-1'],
    );
  });

  it('refuse anything else as a number, naming the field and not the value', () => {
    for (const other of [1.5, NaN, Infinity, 2 ** 53, '2026', 'abc', '', {}, [2026], true])
      assert.throws(() => whole(other, 'year of message "a"'), refused, String(other));
  });

  it('write a time to the second, and refuse one that is no number', () => {
    assert.equal(ts(0, 'x'), "(to_timestamp(0) AT TIME ZONE 'UTC')");
    assert.equal(ts(1700000000999, 'x'), "(to_timestamp(1700000000) AT TIME ZONE 'UTC')");
    for (const other of [NaN, Infinity, '1700000000000', 'abc', {}, []])
      assert.throws(() => ts(other, 'year of message "a"'), refused, String(other));
  });
});
