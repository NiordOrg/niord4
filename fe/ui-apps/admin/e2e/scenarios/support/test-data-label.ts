/*
 * The label a deployment that is not production puts in front of every message title the public
 * API answers and every mail subject it sends (the backend's TestDataLabel.TITLE_PREFIX). The
 * scenarios run only on such a deployment (support/env.ts), and the admin API never carries the
 * label, so a public title or a subject is compared with the admin API's text after the label is
 * taken off.
 */

/** The label with the space that separates it from the text. */
export const TEST_DATA_TITLE_PREFIX = '[TEST DATA - NOT FOR NAVIGATION] ';

/** The label alone, as the backend gives a blank title. */
const BARE_LABEL = TEST_DATA_TITLE_PREFIX.trim();

/** The text without one leading test-data label; any other text as it is. */
export function withoutTestDataLabel(text: string | null | undefined): string {
  const value = text ?? '';
  if (value.startsWith(TEST_DATA_TITLE_PREFIX)) return value.slice(TEST_DATA_TITLE_PREFIX.length);
  if (value.startsWith(BARE_LABEL)) return value.slice(BARE_LABEL.length);
  return value;
}
