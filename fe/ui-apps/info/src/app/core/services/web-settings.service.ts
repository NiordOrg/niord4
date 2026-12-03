import { inject, Injectable } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { TranslocoService } from '@jsverse/transloco';
import { catchError, firstValueFrom, from, map, of, race, timer } from 'rxjs';
import type { LanguageConfig } from '../config/language-config';
import { AppConfigService } from './app-config.service';

/** The anonymous settings endpoint. Same origin: the container proxies it, the dev server too. */
const WEB_SETTINGS_URL = '/rest/settings/web';

/** How long boot waits for the settings before it goes on with the build's values. */
const SETTINGS_TIMEOUT_MS = 5000;

/** What the wait gives when the settings have not answered in time. */
const LATE = Symbol('late');

export interface ResolvedLanguages {
  readonly languages: readonly string[];
  readonly defaultLanguage: string;
}

/** A backend json setting arrives as an array, or as a JSON string when it was typed by hand. */
function codes(value: unknown): readonly string[] | undefined {
  if (typeof value === 'string') {
    try {
      return codes(JSON.parse(value));
    } catch {
      return undefined;
    }
  }
  if (!Array.isArray(value) || value.length === 0) return undefined;
  if (
    !value.every((code): code is string => typeof code === 'string' && /^[a-z]{2,3}$/.test(code))
  ) {
    return undefined;
  }
  return [...new Set(value)];
}

/**
 * The site's language list and default, from the backend where it answers and from the country
 * file where it does not. A language is offered only when the setting asks for it AND the build
 * ships a bundle for it (the country file's `languages`), so a setting can never switch the site
 * to a language it has no texts for.
 */
export function resolveInfoLanguages(
  defaults: LanguageConfig,
  settings: Record<string, unknown> = {},
): ResolvedLanguages {
  const shipped = defaults.languages.map((option) => option.value);
  const requested = codes(settings['infoSiteLanguages']) ?? defaults.siteLanguages;
  let languages = requested.filter((code) => shipped.includes(code));
  if (languages.length !== requested.length) {
    console.warn('Some configured site languages have no shipped translation bundle.', requested);
  }
  if (languages.length === 0) {
    languages = defaults.siteLanguages.filter((code) => shipped.includes(code));
  }
  if (languages.length === 0) languages = [shipped[0]];

  const requestedDefault =
    typeof settings['infoDefaultLanguage'] === 'string' && settings['infoDefaultLanguage'].trim()
      ? settings['infoDefaultLanguage'].trim()
      : defaults.defaultLanguage;
  const defaultLanguage = languages.includes(requestedDefault) ? requestedDefault : languages[0];

  return { languages, defaultLanguage };
}

/**
 * The deployment's mode, the ribbon's text. The backend reports `mode` as free text, as it
 * resolved it for itself: a deployment's own setting, or else its settings file's default, which
 * is not 'production'. A blank or missing mode leaves the build's value, and so does a backend
 * that does not answer: the base product's build names 'production', so a public site does not
 * display a ribbon because a request failed.
 */
export function resolveExecutionMode(settings: Record<string, unknown>, fallback: string): string {
  const mode = typeof settings['mode'] === 'string' ? settings['mode'].trim() : '';
  return mode || fallback;
}

/**
 * Whether the backend says its deployment is not production — the one decision behind the
 * ribbon, the map's watermark and the label the backend puts on what it sends out. `undefined`
 * for a backend that reports no such value, whose mode then decides
 * (`AppConfigService.nonProduction`).
 */
export function resolveNonProduction(settings: Record<string, unknown>): boolean | undefined {
  const value = settings['nonProduction'];
  return typeof value === 'boolean' ? value : undefined;
}

/**
 * The deployment's base-map tile address, from the `osmUrl` setting, or `undefined` for the map
 * kit's default. Only an `https:` template carrying `{z}`, `{x}` and `{y}` is taken: the site's
 * policy allows images over https alone — a template without a scheme asks for http images
 * wherever the site is opened over http — and a template OpenLayers cannot fill loads nothing.
 */
export function resolveTileUrl(value: unknown): string | undefined {
  if (typeof value !== 'string') return undefined;
  const url = value.trim();
  if (!/^https:\/\/\S+$/.test(url)) return undefined;
  return ['{z}', '{x}', '{y}'].every((placeholder) => url.includes(placeholder)) ? url : undefined;
}

@Injectable({ providedIn: 'root' })
export class WebSettingsService {
  private readonly http = inject(HttpClient);
  private readonly transloco = inject(TranslocoService);
  private readonly appConfig = inject(AppConfigService);

  /**
   * Runs from provideAppInitializer, before the first component. Never blocks or fails boot:
   * on any error or a 5 s stall the site runs on its country file alone. The defaults are
   * passed in rather than imported, so this service never names a country folder.
   *
   * A stalled answer is not thrown away. When it arrives after boot went on without it, the
   * deployment's mode and `nonProduction` are applied then — they are signals, so the ribbon and
   * the map's watermark appear without a reload, and a test site on a slow link is still marked
   * as one. The languages and the tile address stay the build's for that visit: the reader's
   * language was chosen from the list boot had, and a map already drawn keeps the tiles it was
   * built with, so a late switch would change either under the reader.
   *
   * It must not inject LanguageService — that service reads the language list in its field
   * initializer and would capture the pre-settings value.
   */
  async load(defaults: LanguageConfig): Promise<void> {
    // One request, followed to its end whatever boot does meanwhile.
    const answer = firstValueFrom(
      this.http.get<Record<string, unknown>>(WEB_SETTINGS_URL).pipe(catchError(() => of(null))),
      // A torn-down request completes EMPTY without erroring, which firstValueFrom would
      // otherwise turn into an EmptyError rejection — boot must survive that too.
      { defaultValue: null },
    );
    const onTime = await firstValueFrom(
      race(from(answer), timer(SETTINGS_TIMEOUT_MS).pipe(map((): typeof LATE => LATE))),
    );
    if (onTime === LATE) {
      void answer.then((late) => {
        if (late) this.applyDeployment(late);
      });
    }
    const settings: Record<string, unknown> = onTime === LATE ? {} : (onTime ?? {});

    const resolved = resolveInfoLanguages(defaults, settings);
    this.appConfig.applyLanguages(resolved.languages, resolved.defaultLanguage);
    this.applyDeployment(settings);
    this.appConfig.applyOsmUrl(resolveTileUrl(settings['osmUrl']));

    this.transloco.setAvailableLangs([...resolved.languages]);
    this.transloco.setDefaultLang(resolved.defaultLanguage);
  }

  /** The deployment's mode and whether it is production, from a settings answer. */
  private applyDeployment(settings: Record<string, unknown>): void {
    this.appConfig.applyExecutionMode(
      resolveExecutionMode(settings, this.appConfig.executionMode()),
    );
    this.appConfig.applyNonProduction(resolveNonProduction(settings));
  }
}
