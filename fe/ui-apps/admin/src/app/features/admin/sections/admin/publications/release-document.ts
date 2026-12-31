import { isExternalLink } from './external-link';
import type {
  PublicationIssue,
  PublicationSeries,
} from '../../../services/api/publication-series-api.service';

/**
 * Where the document of a release comes from.
 *
 * `uploadedAndGenerated` is one issue with both: a release keeps the languages
 * somebody uploaded a file for and generates the others. `uploadedAndLink` is a
 * series of uploads where some languages were given a link instead.
 */
export type ReleaseDocument =
  | 'generated'
  | 'uploaded'
  | 'uploadedAndGenerated'
  | 'uploadedAndLink'
  | 'link';

/**
 * Where a release or an amend of this issue takes its document from, or
 * `undefined` where it has none.
 *
 * The server generates a document where the issue or its series names a report,
 * for every language whose file was not uploaded. A link does not stop it, so a
 * link is the document on a series of links, and not on an issue of one that was
 * given a report of its own. A series of uploads is never generated for, whatever
 * report it names, and there a link is served before the file.
 */
export function releaseDocument(
  issue: PublicationIssue | undefined,
  series: PublicationSeries | undefined,
): ReleaseDocument | undefined {
  const mode = series?.contentMode ?? 'GENERATED_FROM_QUERY';
  if (mode === 'UPLOADED_FILE') {
    const documents = issue?.descs ?? [];
    const linked = documents.filter((desc) => isExternalLink(desc.link)).length;
    if (linked === 0) {
      return 'uploaded';
    }
    return linked === documents.length ? 'link' : 'uploadedAndLink';
  }
  if (mode !== 'GENERATED_FROM_QUERY' && !issue?.reportId && !series?.reportId) {
    return mode === 'EXTERNAL_LINK' ? 'link' : undefined;
  }
  const descs = issue?.descs ?? [];
  const uploaded = descs.filter((desc) => desc.fileSourceSticky === true).length;
  if (uploaded === 0) {
    return 'generated';
  }
  return uploaded === descs.length ? 'uploaded' : 'uploadedAndGenerated';
}

/** Whether at least one language's document is generated. */
export function generatesAny(document: ReleaseDocument | undefined): boolean {
  return document === 'generated' || document === 'uploadedAndGenerated';
}

/** The sentence that says it, or `undefined` for a release without a document. */
export function releaseDocumentKey(document: ReleaseDocument | undefined): string | undefined {
  return document && `admin.publications.publish.document.${document}`;
}

/**
 * The name to show out of a name per language: the reader's own language, or the first there is.
 *
 * `undefined` where there is none, so a sentence that would name an issue is left out instead.
 */
export function nameFor(
  names: Readonly<Record<string, string>> | undefined,
  lang: string,
): string | undefined {
  return names?.[lang] ?? Object.values(names ?? {})[0];
}
