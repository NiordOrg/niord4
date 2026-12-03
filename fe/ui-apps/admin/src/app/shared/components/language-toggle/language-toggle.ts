import { Component, input, output } from '@angular/core';

import type { LanguageOption } from '../../models/main.models';
import { LanguageFlag } from '../language-flag/language-flag';

/**
 * A segmented toggle between the languages a piece of content can be shown in: one button per
 * language, showing its flag and its code in capitals, the chosen one pressed. It switches what
 * is shown beside it, never the application's language.
 *
 * The caller owns the choice: the toggle shows the `value` it is given and emits the language a
 * click asks for (nothing for the one already chosen), so `[(value)]` on a signal binds it. The
 * flag is decoration beside the code: it carries no name of its own, and a language the build
 * ships no flag for shows its code alone. A button's accessible name is its code followed by the
 * language's own name, which is the same in every application language; `label` names the group
 * and is the caller's translated text. The caller decides whether a toggle is worth showing: with
 * one language it renders one pressed button.
 */
@Component({
  selector: 'app-language-toggle',
  imports: [LanguageFlag],
  host: { class: 'inline-flex' },
  template: `
    <div class="seg" role="group" [attr.aria-label]="label()">
      @for (language of languages(); track language.value) {
        <button
          type="button"
          class="seg-btn inline-flex items-center justify-center gap-1"
          [class.is-active]="value() === language.value"
          [attr.aria-pressed]="value() === language.value"
          [attr.data-lang]="language.value"
          (click)="choose(language.value)"
        >
          <app-language-flag
            class="h-3 w-[1.125rem] rounded-xs"
            [lang]="language.value"
            [flagPath]="language.flagPath"
            [codeFallback]="false"
          />
          {{ language.value.toUpperCase() }}
          @if (nameOf(language); as name) {
            <span class="sr-only" [attr.lang]="language.value">{{ name }}</span>
          }
        </button>
      }
    </div>
  `,
})
export class LanguageToggle {
  /** The languages to choose between, in the order they are shown. */
  readonly languages = input.required<readonly LanguageOption[]>();
  /** The chosen language's code. */
  readonly value = input.required<string>();
  /** The accessible name of the group, already translated. */
  readonly label = input.required<string>();
  /** The language a click asks for. */
  readonly valueChange = output<string>();

  /** The language's own name, or nothing where the build knows it only by its code. */
  protected nameOf(language: LanguageOption): string {
    return language.label.toUpperCase() === language.value.toUpperCase() ? '' : language.label;
  }

  protected choose(language: string): void {
    if (language !== this.value()) {
      this.valueChange.emit(language);
    }
  }
}
