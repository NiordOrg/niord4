/**
 * What the fields of an editor hold, or would hold for a stored record, one text per field.
 *
 * Two of them are compared to tell which fields somebody has typed in, and which somebody else has
 * changed meanwhile. A field that is absent reads as the empty text.
 */
export type FieldTexts = Readonly<Record<string, string>>;

/** The fields whose texts are not the same in the two. */
export function differing(a: FieldTexts, b: FieldTexts): string[] {
  return [...new Set([...Object.keys(a), ...Object.keys(b)])].filter(
    (field) => (a[field] ?? '') !== (b[field] ?? ''),
  );
}
