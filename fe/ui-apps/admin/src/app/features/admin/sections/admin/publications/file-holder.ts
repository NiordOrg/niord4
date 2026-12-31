/** What the rule reads of a language's row. */
interface FileRow {
  readonly fileName?: string;
  readonly fileSource?: string;
}

/**
 * The row that holds the file of a publication with one file for every language.
 *
 * Every language answers with that file's address, so an address does not say
 * where the file is. The uploaded one is asked for first: a language may carry a
 * file name it was only tailored to.
 */
export function fileHolder<T extends FileRow>(rows: readonly T[]): T | undefined {
  return rows.find((row) => row.fileSource === 'UPLOADED') ?? rows.find((row) => !!row.fileName);
}
