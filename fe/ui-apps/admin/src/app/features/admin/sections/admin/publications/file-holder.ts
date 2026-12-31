import type { DocumentKind } from '../../../services/api/publication-series-api.service';

/** What the rule reads of a language's row, as the server says it. */
export interface DocumentDesc {
  readonly lang: string;
  readonly fileName?: string;
  /** What readers of the language get. */
  readonly servedBy?: DocumentKind | null;
  /** The language its file is filed under. */
  readonly fileHeldBy?: string | null;
}

/**
 * One place for a file, and the languages it belongs to: one upload there is the
 * file of all of them.
 */
export interface FilePlace {
  readonly langs: readonly string[];
  /** The language the file is filed under, or `undefined` while there is no file. */
  readonly holder?: string;
  readonly fileName?: string;
  /** The languages that are not given a link instead: the file is what their readers get. */
  readonly readers: readonly string[];
  /**
   * The language an upload is sent for.
   *
   * One whose readers get the file, because an upload takes away the link of the
   * language it is sent for; the holder where it is one of them.
   */
  readonly uploadLang: string;
}

/**
 * Where the files of a publication are, in the order of the languages given.
 *
 * Languages with the same holder share one file and one place. With one file for
 * every language, the languages without a file share one place as well: whichever
 * the file is uploaded in, it is the file of them all. Two files stay two places,
 * whatever the setting says.
 *
 * A file name alone is no sign of a file: a language can have a name before it
 * has a file.
 */
export function filePlaces(descs: readonly DocumentDesc[], oneFile: boolean): FilePlace[] {
  const groups = new Map<string, DocumentDesc[]>();
  for (const desc of descs) {
    const key = desc.fileHeldBy ? `file ${desc.fileHeldBy}` : oneFile ? '' : `none ${desc.lang}`;
    groups.set(key, [...(groups.get(key) ?? []), desc]);
  }
  return [...groups.values()].map((group) => {
    const langs = group.map((desc) => desc.lang);
    const holder = group[0].fileHeldBy ?? undefined;
    const readers = group.filter((desc) => desc.servedBy !== 'LINK').map((desc) => desc.lang);
    const candidates = readers.length > 0 ? readers : langs;
    return {
      langs,
      holder,
      fileName: holder && descs.find((desc) => desc.lang === holder)?.fileName,
      readers,
      uploadLang: holder && candidates.includes(holder) ? holder : candidates[0],
    };
  });
}

/**
 * Whether one file serves every language, or each has its own.
 *
 * `undefined` where neither is so: a language is given a link, or some of the
 * languages share a file and others do not. With no place at all, nothing is
 * given yet and the setting is the answer.
 */
export function fileCount(
  places: readonly FilePlace[],
  oneFile: boolean,
): 'one' | 'each' | undefined {
  if (places.length === 0) {
    return oneFile ? 'one' : 'each';
  }
  if (places.some((place) => place.readers.length < place.langs.length)) {
    return undefined;
  }
  if (places.length === 1 && (oneFile || places[0].langs.length > 1)) {
    return 'one';
  }
  return places.every((place) => place.langs.length === 1) ? 'each' : undefined;
}

/** The languages of a row as it names them: "DA, EN". */
export function languageTag(langs: readonly string[]): string {
  return langs.map((lang) => lang.toUpperCase()).join(', ');
}
