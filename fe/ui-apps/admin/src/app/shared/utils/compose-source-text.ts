/**
 * Source-compose logic for the "Add sources" dialog. Builds, per configured model
 * language, the per-source text that gets appended to a message's `desc.source` field.
 *
 * Rules:
 * - each item renders its abbreviation, or its name when the abbreviation is empty;
 * - items are joined with `", "`, except the last which is joined with the localized
 *   "and" word (only when there is more than one item);
 * - a source's date is rendered day + full month; the year is omitted per item and
 *   appended once at the end IFF every selected source has a date and they all share
 *   the same year; otherwise each dated item carries its own day + month + year;
 * - a source without a name or an abbreviation in a language is written as the default
 *   language names it, or else as the first language that does; its date stays in the
 *   language of the text. A source without either in any language is left out.
 *
 * The util stays translation-free: the caller supplies the localized "and" word and
 * the BCP-47 locale per language.
 *
 * A source date is an instant, and the calendar day it prints as depends on the zone it
 * is read in — 23:30 UTC on the 5th is the 6th in Copenhagen. The caller therefore names
 * the zone the text is written for; the day and the shared year are both resolved in it.
 */

import { getZonedDateParts } from './zoned-date';

export interface SourceTextDesc {
  readonly lang: string;
  readonly name?: string | null;
  readonly abbreviation?: string | null;
}

export interface SelectedSource {
  readonly descs: readonly SourceTextDesc[];
  /** Optional source date (a `Date` from the date picker, or a parseable value). */
  readonly date?: Date | string | number | null;
}

export interface ComposeSourceLanguage {
  /** Desc language code, e.g. `'en'` — keys the returned map. */
  readonly lang: string;
  /** BCP-47 locale for date formatting, e.g. `'en-GB'` / `'da'`. */
  readonly locale: string;
  /** Localized "and" joiner for the final item, e.g. `'and'` / `'og'`. */
  readonly and: string;
}

/** Options every language shares. */
export interface ComposeSourceOptions {
  /**
   * IANA zone the source dates are read in. Mandatory: the day a source prints as is a fact
   * about a zone, and the browser's own is not an answer — a caller without one refuses to
   * compose rather than naming a day nobody chose.
   */
  readonly timeZone: string;
  /** The default language: a source without a name in a language is written with its name in this one. */
  readonly defaultLanguage: string;
}

const formatterCache = new Map<string, Intl.DateTimeFormat>();

function dateFormatter(
  locale: string,
  includeYear: boolean,
  timeZone: string,
): Intl.DateTimeFormat {
  const key = `${locale}|${includeYear}|${timeZone}`;
  let fmt = formatterCache.get(key);
  if (!fmt) {
    fmt = new Intl.DateTimeFormat(locale, {
      day: 'numeric',
      month: 'long',
      year: includeYear ? 'numeric' : undefined,
      timeZone,
    });
    formatterCache.set(key, fmt);
  }
  return fmt;
}

function toValidDate(value: Date | string | number | null | undefined): Date | undefined {
  if (value === null || value === undefined || value === '') {
    return undefined;
  }
  const date = value instanceof Date ? value : new Date(value);
  return Number.isNaN(date.getTime()) ? undefined : date;
}

/** What a desc calls its source: the abbreviation, or the name without one; undefined when both are blank. */
function labelOf(desc: SourceTextDesc | undefined): string | undefined {
  return [desc?.abbreviation, desc?.name].find((text) => text?.trim()) ?? undefined;
}

/** The source's label in `lang`, else in the default language, else in the first language that has one. */
function labelForLanguage(
  descs: readonly SourceTextDesc[],
  lang: string,
  defaultLanguage: string,
): string | undefined {
  const inLanguage = (code: string) => labelOf(descs.find((desc) => desc.lang === code));
  return (
    inLanguage(lang) ??
    inLanguage(defaultLanguage) ??
    descs.map(labelOf).find((label) => label !== undefined)
  );
}

/**
 * The year shared by every selected source *as read in `timeZone`*, or `null` when a
 * source has no date or the years differ. Reading it in another zone could pick the
 * neighbouring year for a date within hours of New Year.
 */
function getCommonYear(sources: readonly SelectedSource[], timeZone: string): number | null {
  let commonYear: number | null = null;
  for (const source of sources) {
    const date = toValidDate(source.date);
    if (!date) {
      return null;
    }
    const year = getZonedDateParts(date, timeZone).year;
    if (commonYear !== null && year !== commonYear) {
      return null;
    }
    commonYear = year;
  }
  return commonYear;
}

function composeForLanguage(
  sources: readonly SelectedSource[],
  language: ComposeSourceLanguage,
  commonYear: number | null,
  { timeZone, defaultLanguage }: ComposeSourceOptions,
): string {
  const includeYear = commonYear === null;
  const items = sources.flatMap((source) => {
    const label = labelForLanguage(source.descs, language.lang, defaultLanguage);
    if (label === undefined) {
      return [];
    }
    const date = toValidDate(source.date);
    return date
      ? [`${label} ${dateFormatter(language.locale, includeYear, timeZone).format(date)}`]
      : [label];
  });
  if (items.length === 0) {
    return '';
  }

  const last = items[items.length - 1];
  const text = items.length > 1 ? `${items.slice(0, -1).join(', ')} ${language.and} ${last}` : last;
  return commonYear === null ? text : `${text} ${commonYear}`;
}

/**
 * Compose the per-language source text for a selection of sources.
 *
 * @param options names the zone the source dates are read in and the default language — see
 *   {@link ComposeSourceOptions}.
 * @returns a `{ [lang]: text }` map with one entry per configured language.
 */
export function composeSourceText(
  sources: readonly SelectedSource[],
  languages: readonly ComposeSourceLanguage[],
  options: ComposeSourceOptions,
): Record<string, string> {
  const commonYear = getCommonYear(sources, options.timeZone);
  const result: Record<string, string> = {};
  for (const language of languages) {
    result[language.lang] = composeForLanguage(sources, language, commonYear, options);
  }
  return result;
}
