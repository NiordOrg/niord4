/**
 * The elements the HTML of a message may hold, each with the attributes it may carry beside
 * {@link MESSAGE_HTML_COMMON_ATTRIBUTES}: what the administration app's rich-text editor and the
 * backend's templates write, and no more. An element that is not here loses its tag and keeps its
 * content.
 *
 * This is the frontends' copy of the backend's list, `MessageHtmlCleaner`, which cleans a message
 * before it goes into a mail or a printed report. `MessageHtmlCleanerTest` reads this file and
 * fails when the two differ, so a change to one is a change to both. A link's `target` and `rel`
 * are the one difference: they mean something on a screen only.
 *
 * Plain data without a framework import, as `message-html-classes.ts` is. The test reads it as
 * text: keep one element on a line, with its attributes as a list of quoted names.
 */
export const MESSAGE_HTML_ELEMENTS: Readonly<Record<string, readonly string[]>> = {
  a: ['href', 'target', 'rel'],
  b: [],
  blockquote: [],
  br: [],
  caption: ['width', 'align', 'valign'],
  cite: [],
  code: [],
  col: ['span', 'width', 'align', 'valign'],
  colgroup: ['span', 'width', 'align', 'valign'],
  dd: [],
  del: [],
  div: [],
  dl: [],
  dt: [],
  em: [],
  h1: [],
  h2: [],
  h3: [],
  h4: [],
  h5: [],
  h6: [],
  hr: [],
  i: [],
  img: ['src', 'alt', 'width', 'height'],
  ins: [],
  li: [],
  mark: [],
  ol: ['start', 'type'],
  p: [],
  pre: [],
  q: [],
  s: [],
  small: [],
  span: [],
  strike: [],
  strong: [],
  sub: [],
  sup: [],
  table: ['border', 'cellpadding', 'cellspacing', 'width', 'align', 'valign'],
  tbody: ['width', 'align', 'valign'],
  td: ['colspan', 'rowspan', 'nowrap', 'width', 'align', 'valign'],
  tfoot: ['width', 'align', 'valign'],
  th: ['colspan', 'rowspan', 'nowrap', 'scope', 'width', 'align', 'valign'],
  thead: ['width', 'align', 'valign'],
  tr: ['width', 'align', 'valign'],
  u: [],
  ul: ['type'],
};

/**
 * The attributes any of the elements may carry: `class` narrowed to the vocabulary of
 * `message-html-classes.ts`, and `style` to the two declarations of `message-html-declarations.ts`.
 */
export const MESSAGE_HTML_COMMON_ATTRIBUTES: readonly string[] = [
  'class',
  'dir',
  'lang',
  'style',
  'title',
];

/** The schemes a link of a message may have. A relative address is allowed too. */
export const MESSAGE_LINK_SCHEMES: readonly string[] = ['http', 'https', 'mailto', 'tel'];
