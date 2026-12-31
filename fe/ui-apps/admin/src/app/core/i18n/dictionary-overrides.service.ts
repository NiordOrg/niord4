import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable, catchError, forkJoin, map, of } from 'rxjs';

import { APP_CONFIG } from '../config/app-config.token';

interface DictionaryEntryDescVo {
  lang: string;
  value?: string | null;
  /** True while the value still equals what the backend's start-up added or adopted. */
  asAdded?: boolean | null;
}

interface DictionaryEntryVo {
  key: string;
  descs?: DictionaryEntryDescVo[] | null;
}

/**
 * Fetches the runtime UI-text overrides an administrator has entered in the sysadmin Dictionary,
 * so they reach the running app. Only the `web` and `message` dictionaries feed the app's pages.
 * Their flat keys are the same keyspace as the app's translation keys, so the result merges
 * straight over the base bundle by key. The read endpoints are anonymous (PermitAll), so this
 * resolves pre-login and pre-domain.
 *
 * A row the backend added itself and nobody has changed since (`asAdded`) is no override: it
 * carries the backend's wording, not an administrator's, and must not mask the app's own text.
 * A content language, for which the app has no text of its own, is the exception.
 */
@Injectable({ providedIn: 'root' })
export class DictionaryOverridesService {
  private readonly http = inject(HttpClient);
  private readonly apiBaseUrl = inject(APP_CONFIG).apiBaseUrl;

  /** The dictionaries whose entries render as frontend UI text. */
  private static readonly UI_DICTIONARIES = ['web', 'message'] as const;

  /**
   * The dictionaries that serve a language the build ships no bundle for. The words the message
   * templates put into a text, such as the "and" between two items, are in `template`.
   */
  private static readonly CONTENT_DICTIONARIES = ['template', 'web', 'message'] as const;

  /** Flat `key → value` overrides for one language, merged across the UI dictionaries. */
  fetch(lang: string, defaultLanguage?: string): Observable<Record<string, string>> {
    return this.entriesOf(DictionaryOverridesService.UI_DICTIONARIES).pipe(
      map(([web, message]) => ({
        ...overridesIn(web, lang, defaultLanguage),
        ...overridesIn(message, lang, defaultLanguage),
      })),
    );
  }

  /**
   * As {@link fetch}, for a language the build ships no bundle for: messages are written in it, and
   * another language's bundle lies underneath. There the app has no text of its own to keep, so a
   * value in the language is taken also while it is `asAdded`. An edited value in the language goes
   * before an added one, whichever dictionary holds it, and either before another language's.
   */
  fetchForContentLanguage(
    lang: string,
    defaultLanguage?: string,
  ): Observable<Record<string, string>> {
    return this.entriesOf(DictionaryOverridesService.CONTENT_DICTIONARIES).pipe(
      map(([template, web, message]) => {
        const all = [...template, ...web, ...message];
        return {
          ...overridesIn([...web, ...message], lang, defaultLanguage),
          ...valuesIn(all, lang),
          ...overridesIn(all, lang),
        };
      }),
    );
  }

  private entriesOf(names: readonly string[]): Observable<DictionaryEntryVo[][]> {
    return forkJoin(
      names.map((name) =>
        this.http
          .get<
            DictionaryEntryVo[] | null
          >(`${this.apiBaseUrl}/dictionaries/dictionary/${encodeURIComponent(name)}/entries`)
          .pipe(
            map((entries) => entries ?? []),
            // One dictionary being unavailable must not lose the others, nor break i18n.
            catchError(() => of<DictionaryEntryVo[]>([])),
          ),
      ),
    );
  }
}

/** The entry's non-empty value in the language; a blank one must not blank out a label. */
function descIn(entry: DictionaryEntryVo, lang: string): DictionaryEntryDescVo | undefined {
  return entry.descs?.find((d) => d.lang === lang && d.value?.trim());
}

/** Every value in the language, whoever wrote it. */
function valuesIn(entries: readonly DictionaryEntryVo[], lang: string): Record<string, string> {
  const values: Record<string, string> = {};
  for (const entry of entries) {
    const value = descIn(entry, lang)?.value;
    if (value) {
      values[entry.key] = value;
    }
  }
  return values;
}

function overridesIn(
  entries: readonly DictionaryEntryVo[],
  lang: string,
  defaultLanguage?: string,
): Record<string, string> {
  const overrides: Record<string, string> = {};
  for (const entry of entries) {
    // The requested language's row, else the default language's, else any: the fallback
    // stays. The picked row gives no override while it is unchanged since start-up added
    // it (asAdded), and the pick never moves on to another row, so an unchanged
    // system-added English row leaves the app's Danish alone. An English-only row an
    // operator edited still replaces the Danish text, by design. A missing flag (an older
    // backend) counts as false.
    const desc =
      descIn(entry, lang) ??
      (defaultLanguage
        ? (descIn(entry, defaultLanguage) ?? entry.descs?.find((d) => d.value?.trim()))
        : undefined);
    if (desc?.value && desc.asAdded !== true) {
      overrides[entry.key] = desc.value;
    }
  }
  return overrides;
}
