import { httpResource } from '@angular/common/http';
import { computed, inject, type Signal } from '@angular/core';

import { APP_CONFIG } from '../../../core/config/app-config.token';
import { LanguageService } from '../../../core/main-shell/services/language.service';
import { pathSegments } from '../../../shared/api/path-segment';

/** An area or a category, as far as its name goes. */
interface NamedEntity {
  readonly id: number;
  readonly descs?: readonly { readonly lang?: string; readonly name?: string }[];
}

function nameIn(entity: NamedEntity | undefined, lang: string): string | undefined {
  return entity?.descs?.find((desc) => desc.lang === lang)?.name;
}

/**
 * The names of a message's areas or categories in the interface language, comma-separated.
 *
 * A loaded message holds each name in every language, but the search that answers a picker holds
 * only the language it was asked in. After a switch of language the names the message lacks are
 * therefore read from `path`, for the text alone: the message is not touched. Until they are
 * there, and for an entity with no name in the language, the name the message has is shown.
 *
 * Call it in an injection context, such as a field initialiser.
 */
export function entityNamesInLanguage(
  path: '/areas/search' | '/categories/search',
  entities: () => readonly NamedEntity[],
): Signal<string> {
  const language = inject(LanguageService);
  const apiBaseUrl = inject(APP_CONFIG).apiBaseUrl;
  const lackingIds = computed(() => {
    const lang = language.selectedLanguage();
    return pathSegments(
      entities()
        .filter((entity) => entity.descs?.length && nameIn(entity, lang) === undefined)
        .map((entity) => entity.id),
    );
  });
  const lookup = httpResource<readonly NamedEntity[]>(() => {
    const ids = lackingIds();
    return ids === ''
      ? undefined
      : { url: `${apiBaseUrl}${path}/${ids}`, params: { lang: language.selectedLanguage() } };
  });
  return computed(() => {
    const lang = language.selectedLanguage();
    const found = lookup.hasValue() ? lookup.value() : [];
    return entities()
      .map(
        (entity) =>
          nameIn(entity, lang) ??
          nameIn(
            found.find(({ id }) => id === entity.id),
            lang,
          ) ??
          entity.descs?.[0]?.name ??
          '',
      )
      .filter((name) => name.length > 0)
      .join(', ');
  });
}
