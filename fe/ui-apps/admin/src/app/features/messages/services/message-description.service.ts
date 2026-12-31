import { inject, Injectable } from '@angular/core';

import { MessageDescription } from '../models/message.model';
import { LanguageService } from '../../../core/main-shell/services/language.service';
import { projectDesc } from '../../../shared/utils/project-desc';

/** A language a message is shown in instead of the one asked for, as its flag is drawn. */
export interface ForeignLanguage {
  /** The language code, e.g. `da`. */
  readonly lang: string;
  /** The flag the build ships for the language; absent when it ships none. */
  readonly flagPath?: string;
  /** The language's own name, the flag's accessible name. */
  readonly name: string;
}

@Injectable({ providedIn: 'root' })
export class MessageDescriptionService {
  private readonly languageService = inject(LanguageService);

  /** Returns a new display projection, never an object from the editable description list. */
  getDescription<T extends { readonly lang?: string }>(
    descs: readonly T[] | undefined,
    lang?: string,
  ): T | undefined {
    return projectDesc(
      descs,
      lang ?? this.languageService.selectedLanguage(),
      this.languageService.defaultLanguage,
    );
  }

  getTitle(descs: MessageDescription[] | undefined, lang?: string): string {
    return this.getDescription(descs, lang)?.title ?? '';
  }

  /**
   * The language of the title that {@link getTitle} shows in place of a missing one, with its flag
   * and name; null when the message has a title in `lang`, or none at all.
   */
  getForeignLanguage(
    descs: readonly MessageDescription[] | undefined,
    lang: string,
  ): ForeignLanguage | null {
    const titled = (descs ?? []).filter((desc) => desc.title?.trim());
    const shown =
      titled.find((desc) => desc.lang === lang) ??
      titled.find((desc) => desc.lang === this.languageService.defaultLanguage) ??
      titled[0];
    if (!shown?.lang || shown.lang === lang) {
      return null;
    }
    const option = this.languageService.modelLanguages.find((entry) => entry.value === shown.lang);
    return {
      lang: shown.lang,
      flagPath: option?.flagPath,
      name: option?.label ?? shown.lang.toUpperCase(),
    };
  }

  getPublication(descs: MessageDescription[] | undefined, lang?: string): string {
    return this.getDescription(descs, lang)?.publication ?? '';
  }

  getInternalPublication(descs: MessageDescription[] | undefined, lang?: string): string {
    return this.getDescription(descs, lang)?.internalPublication ?? '';
  }

  getSource(descs: MessageDescription[] | undefined, lang?: string): string {
    return this.getDescription(descs, lang)?.source ?? '';
  }
}
