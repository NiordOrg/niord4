import { PIXELS_PER_UNIT } from './message-html-declarations';
import {
  MESSAGE_HTML_COMMON_ATTRIBUTES,
  MESSAGE_HTML_ELEMENTS,
  MESSAGE_LINK_SCHEMES,
} from './message-html-elements';

/**
 * The values the attributes of {@link MESSAGE_HTML_ELEMENTS} may take, with the limits and the
 * words of the backend's `MessageHtmlCleaner`, so a message looks the same on the screen, in a
 * mail and in print. A value outside its limits costs the attribute and never the element.
 */

/** The most columns or rows a cell or a column spans. */
const MAX_SPAN = 100;

/** The widest border, padding or spacing of a table, in pixels. */
const MAX_BORDER = 50;

/** The widest and highest a picture or a table may be, in CSS pixels, and in percent of its place. */
const MAX_LENGTH_PIXELS = 2000;
const MAX_LENGTH_PERCENT = 100;

/** A width or height as the editor's size fields suggest it: a number with an optional unit. */
const LENGTH = /^\s*(\d+(?:\.\d*)?)\s*(em|px|%|cm|mm|in|pt|pc)?\s*$/i;

/** The attributes that have a fixed set of values. Case matters for a list's `type`: `a` and `A` differ. */
const VALUES: Readonly<Record<string, RegExp | undefined>> = {
  align: /^\s*(?:left|right|center|justify)\s*$/i,
  valign: /^\s*(?:top|middle|bottom|baseline)\s*$/i,
  dir: /^\s*(?:ltr|rtl|auto)\s*$/i,
  scope: /^\s*(?:row|col)(?:group)?\s*$/i,
  start: /^\s*-?\d{1,9}\s*$/,
  type: /^\s*(?:[1aAiI]|disc|circle|square)\s*$/,
};

/** Whether the element is one a message may hold. The name is in lower case. */
export function isMessageElement(name: string): boolean {
  return Object.hasOwn(MESSAGE_HTML_ELEMENTS, name);
}

/**
 * Whether an element of the list may carry the attribute with this value. A `class` and a `style`
 * are narrowed rather than kept or dropped, by `message-html-classes.ts` and
 * `message-html-declarations.ts`, so of those two only the name is judged here.
 */
export function isAllowedAttribute(element: string, name: string, value: string): boolean {
  if (
    !MESSAGE_HTML_COMMON_ATTRIBUTES.includes(name) &&
    !MESSAGE_HTML_ELEMENTS[element].includes(name)
  ) {
    return false;
  }
  switch (name) {
    case 'href':
      return MESSAGE_LINK_SCHEMES.includes(schemeOf(value));
    case 'src':
      return /^https?$/.test(schemeOf(value)) || /^\s*data:image\//i.test(value);
    case 'width':
    case 'height':
      return isLength(value);
    case 'colspan':
    case 'rowspan':
    case 'span':
      return isNumber(value, 1, MAX_SPAN);
    case 'border':
    case 'cellpadding':
    case 'cellspacing':
      return isNumber(value, 0, MAX_BORDER);
    default:
      return VALUES[name]?.test(value) ?? true;
  }
}

/**
 * The scheme an address has once the browser has read it, without its colon; a relative address
 * has the page's. An address the browser cannot read has none.
 */
function schemeOf(address: string): string {
  try {
    return new URL(address, document.baseURI).protocol.slice(0, -1);
  } catch {
    return '';
  }
}

function isNumber(value: string, min: number, max: number): boolean {
  const number = /^\s*\d{1,9}\s*$/.test(value) ? Number(value) : Number.NaN;
  return number >= min && number <= max;
}

/** Whether the value is a plain length within the limits; a number without a unit is one of pixels. */
function isLength(value: string): boolean {
  const length = LENGTH.exec(value);
  if (length === null) return false;
  const number = Number(length[1]);
  const unit = (length[2] ?? 'px').toLowerCase();
  return unit === '%'
    ? number <= MAX_LENGTH_PERCENT
    : number * (PIXELS_PER_UNIT.get(unit) ?? Number.NaN) <= MAX_LENGTH_PIXELS;
}
