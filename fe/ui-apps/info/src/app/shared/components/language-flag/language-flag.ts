import { Component, inject, input } from '@angular/core';
import { TranslocoPipe } from '@jsverse/transloco';

import { AppConfigService } from '../../../core/services/app-config.service';
import { LanguageService } from '../../../core/services/language.service';

/**
 * The mark after a text that is not in the language of the page: the small flag of the language
 * it is in, whose alternative text names the language. A language the build ships no flag for is
 * shown by its code, to the eye only: a screen reader has the `lang` of the text beside it. A text
 * in the page's own language gets no mark.
 *
 * The host has no box of its own, so the mark stands in the line, or is an item of the flex row, that
 * the text is in. The message card and the list draw the same mark in their own templates: the card
 * is part of every first visit, where a component more costs bytes the visit has no room for.
 */
@Component({
  selector: 'app-language-flag',
  imports: [TranslocoPipe],
  host: { class: 'contents' },
  template: `
    @if (lang() !== language()) {
      @if (appConfig.flagSrc(lang()); as flag) {
        <img
          class="ml-1 inline-block h-3 shrink-0 opacity-50"
          [src]="flag"
          [alt]="
            'ARIA_LANGUAGE_FLAG' | transloco: { language: appConfig.languageName(lang()) ?? lang() }
          "
          width="18"
          height="12"
        />
      } @else {
        <span class="ml-1 shrink-0 text-xs text-fg-subtle" aria-hidden="true">{{
          lang().toUpperCase()
        }}</span>
      }
    }
  `,
})
export class LanguageFlag {
  protected readonly appConfig = inject(AppConfigService);
  protected readonly language = inject(LanguageService).language;

  /** The language the text is in. */
  readonly lang = input.required<string>();
}
