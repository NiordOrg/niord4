/*
 * How seed-dev-database.mjs writes a value it read from another server into a
 * SQL statement. A module of its own, because the script runs when it is loaded:
 * fe/scripts/seed-sql.test.mjs tests these (npm run test:guards, from fe/).
 */

/** A text, quoted; NULL when there is none. */
export const sql = (v) => (v === null || v === undefined ? 'NULL' : `'${String(v).replace(/'/g, "''")}'`);

/**
 * A whole number as its digits; NULL when there is none. Anything else, a text
 * of digits included, is refused with an error that names the field, not the value.
 */
export function whole(v, field) {
  if (v === null || v === undefined) return 'NULL';
  if (!Number.isSafeInteger(v)) throw new Error(`${field} is not a whole number`);
  return String(v);
}

/**
 * A time given in milliseconds, to the second; NULL when there is none, and
 * refused as whole() does when it is no number.
 *
 * to_timestamp() yields a timestamptz; the columns are timestamp(6) WITHOUT time
 * zone, so the value is brought back to a naive UTC wall clock explicitly rather
 * than through whatever the session zone happens to be.
 */
export function ts(ms, field) {
  if (ms === null || ms === undefined) return 'NULL';
  const seconds = whole(typeof ms === 'number' ? Math.floor(ms / 1000) : ms, field);
  return `(to_timestamp(${seconds}) AT TIME ZONE 'UTC')`;
}
