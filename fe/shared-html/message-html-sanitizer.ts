import { inject, Injectable, SecurityContext } from '@angular/core';
import { DomSanitizer, type SafeHtml } from '@angular/platform-browser';

import { isAllowedAttribute, isMessageElement } from './message-html-attributes';
import { MESSAGE_HTML_CLASSES } from './message-html-classes';
import { allowedDeclarations } from './message-html-declarations';

/**
 * The class token that carries a recorded declaration across Angular's sanitiser.
 *
 * The alternative — remembering the elements by their position in the tree and matching them up
 * again afterwards — cannot work, because the sanitiser does not only drop attributes: it drops
 * every element it does not know and hoists that element's children into the parent. Every
 * position after such an element shifts, and the indent would land on the wrong paragraph. A data attribute cannot carry the mark either: the
 * sanitiser's attribute allow-list has no `data-*` in it. `class` is on that allow-list, it
 * survives verbatim, and it travels with the element — so an element the sanitiser removes takes
 * its mark with it and is simply never styled.
 */
const MARKER_PREFIX = 'niord-inline-style-';
const MARKER = /^niord-inline-style-\d+$/;

/**
 * What a link that opens another browsing context carries, whatever the message said. `noopener`
 * keeps the opened page from reaching back into this one through `window.opener` and navigating
 * it elsewhere; `noreferrer` sends the opened page no Referer.
 */
const NEW_CONTEXT_REL = 'noopener noreferrer';

/**
 * A tag in the sanitiser's output: whether it ends an element, the element's name, and whether an
 * attribute follows. The sanitiser encodes every `<` that is text or part of a value, so each match
 * is a tag.
 */
const TAG = /<(\/?)([^\s>]+)(\s?)/g;

/** The elements the sanitiser writes without an end tag. */
const VOID_ELEMENT = /^(?:area|br|col|hr|img|wbr)$/;

/** The deepest nesting of elements that is still formatting; a deeper text is shown as its words. */
const MAX_DEPTH = 50;

/**
 * The elements Angular's sanitiser keeps, the list of `message-html-elements.ts` does not, and that
 * separate their words from the text around them. Each becomes a `div`; any other element that is
 * not on the list leaves only what it holds.
 */
const BLOCK =
  /^(?:address|article|aside|center|details|dialog|dir|figcaption|figure|footer|header|hgroup|main|menu|nav|section|summary)$/;

/** Whether the markup carries an inline style. */
const HAS_STYLE = /\sstyle\s*=/i;

/**
 * The elements that hold no words of the message, a drawing or an embedded document, and go with
 * their content. Angular's sanitiser drops only the tag. `embed` holds nothing, and `script`,
 * `style` and `template` the sanitiser drops whole itself.
 */
const EMBEDDED = ['svg', 'math', 'iframe', 'object'];
const HAS_EMBEDDED = /<(?:svg|math|iframe|object)[\s/>]/i;

/** Whether the markup carries a form, whose fields can hide its properties; see {@link unnameFields}. */
const HAS_FORM = /<form[\s/>]/i;

/**
 * Whether the markup may carry an inline style, an element of {@link EMBEDDED}, a form or, in development, a
 * leftover of {@link removeLeftovers}: a comment (`<!` or `<?`), an element whose name has a colon, the one
 * leftover custom element, or one of the leftover attributes. A string that merely looks like one
 * costs a parse; a leftover it misses costs a console warning, never a different result.
 *
 * Angular's sanitiser warns only in development, so only there are the leftovers taken out. A
 * production build folds `ngDevMode` to false, and this pattern, {@link removeLeftovers} and its
 * constants leave the bundle — the public site's first visit carries none of it.
 */
const NEEDS_PREPARING =
  typeof ngDevMode === 'undefined' || ngDevMode
    ? /\sstyle\s*=|<(?:svg|math|iframe|object|form)[\s/>]|<[!?]|<\/?[^\s/>]*:|<render-message-part|\s(?:data|mce|ng)-|\s(?:id|caption|publication|verid|recno)\s*=/i
    : /\sstyle\s*=|<(?:svg|math|iframe|object|form)[\s/>]/i;

/**
 * The attributes in the stored markup that the display never renders, none of which Angular's
 * sanitiser keeps: `data-*` (the positions' `data-latitude` and `data-longitude` among them), `id`,
 * the `mce-*` of a TinyMCE editor, the `ng-*` of an AngularJS template, `caption` on a table, the
 * `publication` reference by which a message cites a publication (the stored text keeps it; only
 * the rendered copy loses it), and the `VerID` and `recno` of links pasted from the case system.
 */
const LEFTOVER_ATTRIBUTE = /^(?:data-|mce-|ng-)|^(?:id|caption|publication|verid|recno)$/i;

/**
 * The one custom element in the stored markup: an AngularJS directive that was saved along with
 * the message part it rendered.
 */
const LEFTOVER_ELEMENT = 'render-message-part';

/**
 * The HTML a message carries, sanitised.
 *
 * This service IS the sanitiser for message content, and it is the one place in the workspace
 * that is allowed to say a string of message HTML is safe. It runs Angular's own sanitiser over
 * the markup, narrows the result to the product's own list of elements, attributes and link
 * schemes (`message-html-elements.ts`, the same list the backend cleans a mail and a printed
 * report with), and puts back the two style declarations of {@link allowedDeclarations}, rebuilt from a validated allow-list
 * rather than copied from the input. Because the result has been sanitised here, {@link sanitize}
 * marks it safe: binding a plain string with `[innerHTML]` would sanitise it a second time and take
 * those two declarations straight back out again.
 *
 * What the message contract needs and the sanitiser keeps: the classes of
 * {@link MESSAGE_HTML_CLASSES} — the position tables and the rest of the vocabulary the shared
 * message-HTML stylesheet styles by class — as well as links, images and the ordinary text marks.
 * What it drops, `<script>` and event attributes and `javascript:` URLs, is nothing a message
 * editor produces — and in development it warns in the console each time, so there what earlier
 * editors left in the stored markup and it would drop just the same (comments, `<o:p>`, `data-*`
 * and a few more, see {@link removeLeftovers}) is taken out before it, silently, and its warning is
 * kept for markup nobody expected. Angular's sanitiser keeps every `class` and `rel` as written, so the final pass
 * here narrows the classes to that vocabulary and gives every link that opens a new browsing
 * context {@link NEW_CONTEXT_REL}.
 *
 * A text never fails the page it is on and never loses its words unseen. One the sanitiser refuses
 * to read, one nested deeper than {@link MAX_DEPTH}, and one that leaves a comment or a style open
 * before some of its words, is shown as its words without their formatting, as the backend prints it.
 */
@Injectable({ providedIn: 'root' })
export class MessageHtmlSanitizer {
  private readonly dom = inject(DomSanitizer);

  /**
   * The sanitised markup, marked safe for an `[innerHTML]` binding to render as it is.
   */
  sanitize(html: string | undefined | null): SafeHtml {
    return this.dom.bypassSecurityTrustHtml(this.sanitizeToString(html));
  }

  /**
   * The same markup as a plain string, for a caller that reads it rather than renders it.
   */
  sanitizeToString(html: string | undefined | null): string {
    if (!html) {
      return '';
    }

    try {
      if (MAY_STAY_OPEN.test(html) && holdsWordsInOpenMarkup(html)) return this.wordsAlone(html);

      // The overwhelming majority of message parts carry neither an inline style nor a leftover,
      // and skip the preparing pass and its parse.
      const recorded = new Map<string, string>();
      const prepared = NEEDS_PREPARING.test(html) ? prepare(html, recorded) : html;
      const sanitized = this.dom.sanitize(SecurityContext.HTML, prepared) ?? '';

      // The same for the final pass, which has nothing to do for elements of the list that carry
      // no attribute.
      switch (finalStep(sanitized)) {
        case 'none':
          return sanitized;
        case 'narrow':
          return finalPass(sanitized, recorded);
        case 'words':
          return this.wordsAlone(html);
      }
    } catch {
      return this.wordsAlone(html);
    }
  }

  private wordsAlone(html: string): string {
    // Neither the text nor the error that may be behind it, whose message quotes the text.
    console.warn('A message text could not be sanitised and is shown without its formatting.');
    return wordsOf(html);
  }
}

/**
 * The markup the sanitiser is handed: the inline styles recorded and marked, and in development
 * the leftovers removed, in one parse.
 *
 * Both take out only what the sanitiser would drop anyway, so its result is the same; doing it
 * here is what stops it from warning about each one — the difference between a clean console and
 * hundreds of lines of "sanitizing HTML stripped some content" on a message list, which would
 * drown the one warning that matters, about markup nobody expected.
 */
function prepare(html: string, recorded: Map<string, string>): string {
  const body = parseAsTheSanitizerDoes(html);
  const hasForm = HAS_FORM.test(html);
  if (hasForm) unnameFields(body);
  const emptied = HAS_EMBEDDED.test(html) && emptyEmbedded(body, html);
  markAllowedDeclarations(body, recorded);
  // Markup with nothing marked or emptied and no form goes on as it came unless a leftover goes.
  const marked = hasForm || emptied || HAS_STYLE.test(html) ? body.innerHTML : html;
  // A production build folds the first test to true (see NEEDS_PREPARING).
  if (!(typeof ngDevMode === 'undefined' || ngDevMode) || !removeLeftovers(body)) return marked;
  const prepared = body.innerHTML;

  // Taking an element out can let the parser nest what it would otherwise have closed — a
  // heading inside an `<o:p>` inside another heading comes back as two headings side by side — and
  // markup that does not parse back into the same tree would reach the sanitiser as a different
  // one. Such markup keeps its leftovers, and the sanitiser drops them itself, warning as it does.
  return parseAsTheSanitizerDoes(prepared).innerHTML === prepared ? prepared : marked;
}

/**
 * The markup parsed as Angular's sanitiser parses it: into a `<body>` that is already open, so a
 * leading line break stays content and a leading `<title>` is not moved into a `<head>`.
 */
function parseAsTheSanitizerDoes(html: string): HTMLElement {
  const { body } = new DOMParser().parseFromString('<body><remove></remove>' + html, 'text/html');
  body.firstChild?.remove();
  return body;
}

/**
 * Takes the `name` and `id` off every element, neither of which a message keeps. A field stands in
 * for its form's property of the same name, so one called `firstChild` would lead the sanitiser past
 * the words before it.
 */
function unnameFields(body: HTMLElement): void {
  for (const element of body.querySelectorAll('[name], [id]')) {
    // Called on the prototype, since a form's own `removeAttribute` may be one of its fields.
    Element.prototype.removeAttribute.call(element, 'name');
    Element.prototype.removeAttribute.call(element, 'id');
  }
}

/**
 * Takes the content out of the {@link EMBEDDED} elements and answers whether there was any to take.
 * The empty tag stays for the sanitiser, which drops it and warns about it as ever. An element that
 * is not closed in the text reaches over the words that follow it, so when one of a kind is not, the
 * content of that kind stays, and the sanitiser takes only the tags.
 */
function emptyEmbedded(body: HTMLElement, html: string): boolean {
  let emptied = false;
  for (const name of EMBEDDED) {
    // An end tag closes an element that started before it; a stray one closes none that follows.
    let open = 0;
    for (const [, end] of html.matchAll(new RegExp(`<(/?)${name}[\\s/>]`, 'gi'))) {
      open = end ? Math.max(0, open - 1) : open + 1;
    }
    if (open > 0) continue;
    for (const element of body.querySelectorAll(name)) {
      element.replaceChildren();
      emptied = true;
    }
  }
  return emptied;
}

/**
 * Removes what earlier editors left in the stored markup and the sanitiser drops: comments, the
 * attributes of {@link LEFTOVER_ATTRIBUTE}, and the elements a word processor's paste leaves
 * behind (`<o:p>`, whose name has a colon) along with {@link LEFTOVER_ELEMENT}. The sanitiser
 * drops such an element and keeps what it holds, and so does this: the element goes, its children
 * stay where it was. Whether anything was removed is the answer.
 */
function removeLeftovers(body: HTMLElement): boolean {
  let removed = false;

  // The body comes first for the comments at the top level. A comment is taken out of the element
  // holding it before that element can be unwrapped and hand it on to an element already passed.
  for (const element of [body, ...elementsOf(body)]) {
    for (const node of [...element.childNodes]) {
      if (node.nodeType !== Node.COMMENT_NODE) continue;
      node.remove();
      removed = true;
    }

    const name = element.nodeName.toLowerCase();
    if (name.includes(':') || name === LEFTOVER_ELEMENT) {
      element.replaceWith(...element.childNodes);
      removed = true;
      continue;
    }
    for (const attribute of [...element.attributes]) {
      if (!LEFTOVER_ATTRIBUTE.test(attribute.name)) continue;
      element.removeAttributeNode(attribute);
      removed = true;
    }
  }

  return removed;
}

/**
 * Every element of a parsed body but a form. The names of the fields inside a form override the
 * form's own properties — an `<input name="attributes">` makes `form.attributes` that input — so
 * nothing on a form can be read safely; the sanitiser drops a form and keeps only what it holds,
 * so nothing on it would survive anyway, and it warns about the form whatever else is left on it.
 */
function elementsOf(body: HTMLElement): Element[] {
  return [...body.querySelectorAll('*')].filter((element) => !(element instanceof HTMLFormElement));
}

/**
 * Records the allowed declarations of every element that carries a `style`, marks those elements
 * with a class token, and removes the `style` attributes — all of them, including the ones being
 * kept, which the sanitiser would remove anyway.
 */
function markAllowedDeclarations(body: HTMLElement, recorded: Map<string, string>): void {
  for (const element of elementsOf(body)) {
    // A message cannot forge a mark: every token that looks like one is removed before any is
    // handed out, so a token in the sanitised output is one this function put there.
    for (const token of [...element.classList]) {
      if (MARKER.test(token)) element.classList.remove(token);
    }

    const style = element.getAttribute('style');
    if (style === null) continue;
    element.removeAttribute('style');

    const declarations = allowedDeclarations(style);
    if (declarations === '') continue;

    const marker = MARKER_PREFIX + recorded.size;
    recorded.set(marker, declarations);
    element.classList.add(marker);
  }
}

/**
 * What the sanitiser's output still needs: nothing when it holds only elements of the list without
 * an attribute, the {@link finalPass}, or its words alone when it is nested deeper than
 * {@link MAX_DEPTH}. Read from the string, so an ordinary text costs no second parse.
 */
function finalStep(sanitized: string): 'none' | 'narrow' | 'words' {
  let step: 'none' | 'narrow' = 'none';
  let depth = 0;
  for (const [, end, name, attribute] of sanitized.matchAll(TAG)) {
    if (end) {
      depth--;
      continue;
    }
    if (depth + 1 > MAX_DEPTH) return 'words';
    if (!VOID_ELEMENT.test(name)) depth++;
    if (attribute || !isMessageElement(name)) step = 'narrow';
  }
  return step;
}

/**
 * The pass over the sanitiser's output: takes out the elements and attributes that are not on the
 * list of `message-html-elements.ts`, puts the recorded declarations back on the elements that
 * stay, narrows every `class` to {@link MESSAGE_HTML_CLASSES}, and gives every element with a
 * `target` the {@link NEW_CONTEXT_REL} relation, replacing whatever `rel` it carried.
 */
function finalPass(sanitized: string, recorded: Map<string, string>): string {
  const document = new DOMParser().parseFromString(sanitized, 'text/html');

  for (const found of document.body.querySelectorAll('*')) {
    const element = listedElement(found);
    if (element === null) continue;

    const name = element.localName;
    for (const attribute of [...element.attributes]) {
      // The only style is a recorded one, which is put back below.
      if (
        attribute.name === 'style' ||
        !isAllowedAttribute(name, attribute.name, attribute.value)
      ) {
        element.removeAttributeNode(attribute);
      }
    }
    narrowClasses(element, recorded);

    // `_self`, `_top` and `_parent` open no new context, and the relation changes nothing for them,
    // so every target is treated alike and none can be named in a way this pass misses.
    if (element.hasAttribute('target')) element.setAttribute('rel', NEW_CONTEXT_REL);
  }

  return document.body.innerHTML;
}

/**
 * The element when it is on the list. One that is not is taken out and its content left in its
 * place: in a `div` with the same attributes when it is a {@link BLOCK}, so its words do not run
 * into those around it, and that `div` is the answer; otherwise the answer is `null`.
 */
function listedElement(element: Element): Element | null {
  if (isMessageElement(element.localName)) return element;
  if (!BLOCK.test(element.localName)) {
    element.replaceWith(...element.childNodes);
    return null;
  }
  const block = element.ownerDocument.createElement('div');
  for (const { name, value } of element.attributes) block.setAttribute(name, value);
  block.append(...element.childNodes);
  element.replaceWith(block);
  return block;
}

/** Narrows the element's `class` to the vocabulary and turns a mark back into its declarations. */
function narrowClasses(element: Element, recorded: Map<string, string>): void {
  if (!element.hasAttribute('class')) return;
  for (const token of [...element.classList]) {
    if (MARKER.test(token)) {
      element.classList.remove(token);
      const declarations = recorded.get(token);
      if (declarations !== undefined) element.setAttribute('style', declarations);
    } else if (!MESSAGE_HTML_CLASSES.has(token)) {
      element.classList.remove(token);
    }
  }
  // An element left with no class would otherwise keep an empty `class`.
  if (element.classList.length === 0) element.removeAttribute('class');
}

/** The parents whose text is code or the markup of another document, not words of the message. */
const NOT_WORDS = /^(?:script|style|iframe)$/i;

/**
 * Whether the markup may hold a comment, which a declaration is read as too, or an element whose
 * content is not read as words: what takes the rest of the text along when it is never closed.
 */
const MAY_STAY_OPEN = /<(?:[!?]|\/[^a-z]|script|style|iframe|template)/i;

/**
 * Put behind a text before it is parsed, to show what is still open at its end: whatever holds this
 * character was never closed. It is of the private use area, so no word is written with it.
 */
const END_OF_TEXT = '\uE000';

/** How many open comments or elements inside each other are read; what is deeper is shown as it is written. */
const MAX_OPEN = 10;

/**
 * Whether the text leaves a comment, a script, a style, an embedded page or a template open before
 * some of its words. It holds the rest of the text, which the reader would never miss.
 */
function holdsWordsInOpenMarkup(html: string): boolean {
  let found = false;
  walkWords(parseAsTheSanitizerDoes(html + END_OF_TEXT), (_, open) => (found ||= open));
  return found;
}

/**
 * The words of a text without its markup, escaped. A comment, a script or a template that is closed
 * goes with its content; from one that is not, the words are read as well.
 */
function wordsOf(html: string): string {
  const words: string[] = [];
  walkWords(parseAsTheSanitizerDoes(html + END_OF_TEXT), (text) => words.push(text));
  return words
    .join(' ')
    .replaceAll(END_OF_TEXT, '')
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;');
}

/**
 * Hands every piece of text under the node to `visit`, with whether it is held by markup that is
 * never closed ({@link END_OF_TEXT}). Such markup holds its content as a string, which is parsed in
 * turn. Nothing is read from an element but its name and a template's content: what makes a text
 * unreadable is a form whose fields hide its properties.
 */
function walkWords(root: Node, visit: (text: string, open: boolean) => void, depth = 0): void {
  const walker = document.createTreeWalker(root, NodeFilter.SHOW_ALL);
  while (walker.nextNode()) {
    const node = walker.currentNode;
    let held: string;
    if (node instanceof HTMLTemplateElement) {
      held = node.innerHTML;
      // The end is inside the template, perhaps in something that is open there too.
      if (!held.includes(END_OF_TEXT)) continue;
      held = held.slice(0, held.lastIndexOf(END_OF_TEXT) + 1);
    } else if (node instanceof CharacterData) {
      held = node.data;
      if (node instanceof Text && !NOT_WORDS.test(String(node.parentNode?.nodeName))) {
        visit(held, depth > 0);
        continue;
      }
      if (!held.endsWith(END_OF_TEXT)) continue;
    } else {
      continue;
    }

    if (held.trim() === END_OF_TEXT) continue;
    if (depth < MAX_OPEN) walkWords(parseAsTheSanitizerDoes(held), visit, depth + 1);
    else visit(held, true);
  }
}
