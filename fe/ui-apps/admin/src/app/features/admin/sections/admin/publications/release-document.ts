import type {
  PublicationIssue,
  PublicationSeries,
} from '../../../services/api/publication-series-api.service';

/**
 * Where the document of a release comes from.
 *
 * `uploadedAndGenerated` is one issue with both: a release keeps the languages
 * somebody uploaded a file for and generates the others.
 */
export type ReleaseDocument = 'generated' | 'uploaded' | 'uploadedAndGenerated' | 'link';

/**
 * Where a release or an amend of this issue takes its document from, or
 * `undefined` where it has none.
 *
 * The server's own rule: a document is generated where the issue or its series
 * names a report, for every language whose file was not uploaded. A link is
 * the document only of a series of links. On a generated series the document is
 * generated beside it.
 */
export function releaseDocument(
  issue: PublicationIssue | undefined,
  series: PublicationSeries | undefined,
): ReleaseDocument | undefined {
  const mode = series?.contentMode ?? 'GENERATED_FROM_QUERY';
  if (mode === 'EXTERNAL_LINK') {
    return 'link';
  }
  if (mode === 'UPLOADED_FILE') {
    return 'uploaded';
  }
  if (mode !== 'GENERATED_FROM_QUERY' && !issue?.reportId && !series?.reportId) {
    return undefined;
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
