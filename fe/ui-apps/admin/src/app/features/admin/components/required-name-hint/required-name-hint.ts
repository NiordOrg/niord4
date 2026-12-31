import { Component, computed, inject, input } from '@angular/core';
import { TranslocoPipe } from '@jsverse/transloco';

import { LanguageService } from '../../../../core/main-shell/services/language.service';

/**
 * One line under a group of per-language name inputs, saying which language's name is still needed.
 *
 * Shown only while another language is filled: a form just opened, with no name at all, asks for
 * nothing yet, but a writer who has given a name and still finds Save inactive is told why. The rule
 * itself stays with the editor, which passes the language its Save asks for.
 */
@Component({
  selector: 'app-required-name-hint',
  imports: [TranslocoPipe],
  template: `
    @if (shown()) {
      <p class="text-xs text-fg-muted">
        {{ 'admin.hint.nameNeeded' | transloco: { language: languageLabel() } }}
      </p>
    }
  `,
  host: { class: 'contents' },
})
export class RequiredNameHint {
  private readonly languageSettings = inject(LanguageService);

  /** The names as they are typed, one entry for each language of the group. */
  readonly names = input.required<readonly { readonly lang: string; readonly name?: string }[]>();
  /** The language whose name Save asks for. */
  readonly requiredLang = input.required<string | undefined>();

  protected readonly shown = computed(() => {
    const required = this.requiredLang();
    const filled = this.names().filter((entry) => entry.name?.trim());
    return (
      required !== undefined &&
      filled.length > 0 &&
      !filled.some((entry) => entry.lang === required)
    );
  });

  protected readonly languageLabel = computed(() => {
    const required = this.requiredLang();
    return (
      this.languageSettings.modelLanguages.find((language) => language.value === required)?.label ??
      required
    );
  });
}
