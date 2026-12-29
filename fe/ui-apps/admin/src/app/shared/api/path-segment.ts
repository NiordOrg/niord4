/**
 * A value as exactly one segment of a request's path, or `''` when it cannot be one: a value that
 * is only `.` or `..` stays as it is when it is encoded, and the browser would resolve it into
 * another address. A caller leaves such a value out, or sends no request.
 */
export function pathSegment(value: string | number): string {
  return encodeURIComponent(String(value).replace(/^\.\.?$/, ''));
}

/**
 * The ids as the comma-separated list some paths take, each encoded and the commas between them
 * literal. An id that cannot be a path segment is left out; `''` when none is left.
 */
export function pathSegments(ids: readonly (string | number)[]): string {
  return ids
    .map(pathSegment)
    .filter((segment) => segment !== '')
    .join(',');
}
