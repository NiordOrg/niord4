import { Injectable } from '@angular/core';
import { DefaultTranspiler, getValue, type TranspileParams } from '@jsverse/transloco';

/** How many texts may name one another before the rest is left out; no text of ours names one. */
const MAX_TEXTS = 5;

/**
 * Puts the values into a translated text, once.
 *
 * The library's own transpiler reads its result again until no placeholder is left, so a value
 * that happens to hold one, such as a title somebody typed, would be read as a text of the
 * bundle. Here the placeholders of the translated text are replaced in one pass and a value is
 * shown as it is. The rest is as in the library: a placeholder is the parameter of that name,
 * else the text with that key, else nothing.
 *
 * The administration application has its own copy, as the two share no translation code.
 */
@Injectable()
export class SinglePassTranspiler extends DefaultTranspiler {
  override transpile(params: TranspileParams): unknown {
    return typeof params.value === 'string'
      ? this.fill(params.value, params, MAX_TEXTS)
      : super.transpile(params);
  }

  private fill(text: string, params: TranspileParams, textsLeft: number): string {
    return text.replace(this.interpolationMatcher, (_placeholder, inner: string) => {
      const name = inner.trim();
      const value: unknown = getValue(params.params ?? {}, name);
      if (value !== undefined && value !== null) {
        return String(value);
      }
      const other: unknown = params.translation[name];
      return typeof other === 'string' && textsLeft > 0
        ? this.fill(other, params, textsLeft - 1)
        : '';
    });
  }
}
