/**
 * A workflow's `if:` evaluated against a run's context, in the kit's workflow tests: the subset the
 * kit's templates use. Single-quoted strings; contexts (`github`, `inputs`, `needs`, `steps` and
 * `vars` dotted names, looked up in `context`, a missing one empty, an object truthy);
 * `startsWith` and `contains`; `==` and `!=`, which compare strings without regard to case, as
 * GitHub's do; `always()`, `success()`, `failure()` and `cancelled()` (a run never cancelled
 * here); `&&`, `||`, `!` and parentheses; and a condition written whole as `${{ … }}`. `failed`
 * says a step before (or a needed job) did not succeed, which a condition without a status
 * function obeys: GitHub's implicit `success() && (…)`.
 */
import assert from 'node:assert/strict';

/** The status functions; a condition without one is GitHub's implicit `success() && (…)`. */
export const STATUS_FUNCTION = /\b(?:always|success|failure|cancelled)\(\)/;

export function evaluate(condition, context, { failed = false, label = condition } = {}) {
  const whole = /^\s*\$\{\{([\s\S]*)\}\}\s*$/.exec(String(condition));
  const text = whole ? whole[1] : String(condition);
  const strings = [];
  let expression = text.replace(/'((?:[^']|'')*)'/g, (_, value) => {
    strings.push(value.replaceAll("''", "'").toLowerCase());
    return ` __s[${strings.length - 1}] `;
  });
  expression = expression
    .replace(
      /\b(?:github|inputs|needs|steps|vars)(?:\.[A-Za-z_][\w-]*)+/g,
      (name) => `__c(${JSON.stringify(name)})`,
    )
    .replace(/\bstartsWith\(/g, '__startsWith(')
    .replace(/\bcontains\(/g, '__contains(')
    .replace(/\balways\(\)/g, 'true')
    .replace(/\bcancelled\(\)/g, 'false')
    .replace(/\bsuccess\(\)/g, failed ? 'false' : 'true')
    .replace(/\bfailure\(\)/g, failed ? 'true' : 'false');
  assert.match(expression, /^[\s\w[\]"().,=!&|-]*$/, `${label}: ${expression}`);
  // Strings are compared in lower case, so `==` is GitHub's case-blind comparison.
  const lookup = (name) => {
    const value = Object.hasOwn(context, name) ? context[name] : '';
    return typeof value === 'string' ? value.toLowerCase() : value;
  };
  const lower = (value) => (typeof value === 'string' ? value : String(value ?? ''));
  const startsWith = (a, b) => lower(a).startsWith(lower(b));
  const contains = (a, b) => lower(a).includes(lower(b));
  const value = Function(
    '__c',
    '__s',
    '__startsWith',
    '__contains',
    `return (${expression});`,
  )(lookup, strings, startsWith, contains);
  return STATUS_FUNCTION.test(text) ? Boolean(value) : !failed && Boolean(value);
}
