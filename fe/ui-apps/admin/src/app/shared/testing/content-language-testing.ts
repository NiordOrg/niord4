import { HttpResponse, provideHttpClient, withInterceptors } from '@angular/common/http';
import type { EnvironmentProviders, Provider } from '@angular/core';
import { provideTransloco } from '@jsverse/transloco';
import { of } from 'rxjs';

import { APP_CONFIG } from '../../core/config/app-config.token';
import { TranslocoHttpLoader } from '../../transloco-loader';
import { provideTestLanguages, TEST_LANGUAGES } from './language-testing';

/** One text of a dictionary: its values per language, as start-up added them. */
interface AddedText {
  readonly key: string;
  readonly values: Readonly<Record<string, string>>;
}

/**
 * A build with English and Danish screens whose messages are also written in French, a content
 * language with no bundle, on the app's own translation loader. The dictionaries hold the given
 * texts, every one as the backend's start-up added it.
 */
export function provideContentLanguageBuild(
  bundles: Readonly<Record<string, object>>,
  dictionaries: Readonly<Record<string, readonly AddedText[]>>,
): (Provider | EnvironmentProviders)[] {
  const answer = (url: string): unknown => {
    const dictionary = /\/dictionaries\/dictionary\/(\w+)\/entries$/.exec(url)?.[1];
    if (dictionary) {
      return (dictionaries[dictionary] ?? []).map(({ key, values }) => ({
        key,
        descs: Object.entries(values).map(([lang, value]) => ({ lang, value, asAdded: true })),
      }));
    }
    return bundles[/^assets\/i18n\/(\w+)\.json$/.exec(url)?.[1] ?? ''] ?? {};
  };
  return [
    provideTestLanguages({
      ...TEST_LANGUAGES,
      availableLanguages: [
        ...TEST_LANGUAGES.availableLanguages,
        { label: 'Français', value: 'fr', locale: 'fr-FR' },
      ],
      defaultLanguage: 'da',
    }),
    { provide: APP_CONFIG, useValue: { apiBaseUrl: '/rest', appName: 'Niord', helpUrls: {} } },
    provideHttpClient(
      withInterceptors([(request) => of(new HttpResponse({ body: answer(request.url) }))]),
    ),
    provideTransloco({
      config: { availableLangs: ['en', 'da', 'fr'], defaultLang: 'da' },
      loader: TranslocoHttpLoader,
    }),
  ];
}
