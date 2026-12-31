import { isExternalLink } from './external-link';
import type {
  PublicationIssue,
  PublicationIssueDesc,
  PublicationSeries,
} from '../../../services/api/publication-series-api.service';

/** Where one language's document comes from. */
type Origin = 'link' | 'uploaded' | 'generated';

/**
 * Where the documents of an issue come from: one origin, or the mix its
 * languages have. An issue may be generated in one language, uploaded in another
 * and a link in a third.
 */
export type ReleaseDocument =
  | Origin
  | 'uploadedAndGenerated'
  | 'uploadedAndLink'
  | 'generatedAndLink'
  | 'uploadedGeneratedAndLink';

/**
 * What a release or an amend of this issue makes its document from, or
 * `undefined` where it has none.
 *
 * The server generates a document where the issue or its series names a report,
 * for every language whose file was not uploaded. A series of uploads is never
 * generated for, whatever report it names. A link does not stop a document from
 * being generated, so it does not count here; what readers are given is
 * {@link servedDocument}.
 */
export function releaseDocument(
  issue: PublicationIssue | undefined,
  series: PublicationSeries | undefined,
): ReleaseDocument | undefined {
  return mixOf(issue, (desc) => producedOrigin(desc, issue, series));
}

/**
 * Which document readers are given once the issue is released, or `undefined`
 * where there is none.
 *
 * On a series of every kind a link is served before any file, also before one
 * the release generates.
 */
export function servedDocument(
  issue: PublicationIssue | undefined,
  series: PublicationSeries | undefined,
): ReleaseDocument | undefined {
  return mixOf(issue, (desc) =>
    isExternalLink(desc?.link, issue?.descs) ? 'link' : producedOrigin(desc, issue, series),
  );
}

function producedOrigin(
  desc: PublicationIssueDesc | undefined,
  issue: PublicationIssue | undefined,
  series: PublicationSeries | undefined,
): Origin | undefined {
  const mode = series?.contentMode ?? 'GENERATED_FROM_QUERY';
  if (mode === 'UPLOADED_FILE' || desc?.fileSourceSticky === true) {
    return 'uploaded';
  }
  if (mode === 'GENERATED_FROM_QUERY' || issue?.reportId || series?.reportId) {
    return 'generated';
  }
  return mode === 'EXTERNAL_LINK' ? 'link' : undefined;
}

/** The origins of an issue's languages as one value. An issue without languages has its series' origin. */
function mixOf(
  issue: PublicationIssue | undefined,
  originOf: (desc: PublicationIssueDesc | undefined) => Origin | undefined,
): ReleaseDocument | undefined {
  const descs = issue?.descs ?? [];
  const origins = new Set(descs.length > 0 ? descs.map(originOf) : [originOf(undefined)]);
  const uploaded = origins.has('uploaded');
  const generated = origins.has('generated');
  if (origins.has('link')) {
    if (uploaded) {
      return generated ? 'uploadedGeneratedAndLink' : 'uploadedAndLink';
    }
    return generated ? 'generatedAndLink' : 'link';
  }
  if (uploaded) {
    return generated ? 'uploadedAndGenerated' : 'uploaded';
  }
  return generated ? 'generated' : undefined;
}

/** Whether at least one language's document is generated. */
export function generatesAny(document: ReleaseDocument | undefined): boolean {
  return (
    document === 'generated' ||
    document === 'uploadedAndGenerated' ||
    document === 'generatedAndLink' ||
    document === 'uploadedGeneratedAndLink'
  );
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
