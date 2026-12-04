/**
 * A workflow's `if:` evaluated against a run's context, in the kit's workflow tests: the subset the
 * kit's templates use. Single-quoted strings; contexts (`github`, `inputs`, `needs`, `steps` and
 * `vars` dotted names, looked up in `context`, a missing one empty, an object truthy);
 * `startsWith` and `contains`; `==` and `!=`, which compare strings without regard to case, as
 * GitHub's do; `always()`, `success()`, `failure()` and `cancelled()` (a run never cancelled
 * here); `&&`, `||`, `!` and parentheses; and a condition written whole as `${{ … }}`. `failed`
 * says a step before (or a job in the needs chain) did not succeed, which a condition without a
 * status function obeys: GitHub's implicit `success() && (…)`. `failure` says one of them failed,
 * for `failure()`; it is `failed` unless given.
 *
 * evaluateJob evaluates a job's condition from the results of every job in its needs chain, as
 * GitHub does: `success()`, and so a condition without a status function, is false when any job
 * the job needs, directly or through another, did not succeed, a skipped one included, even when
 * the job in between ran. A job in the chain that declares `continue-on-error: true` and failed
 * does not fail the run, and how GitHub then reports its result to the jobs after it is not
 * something a condition may rest on: evaluateJob evaluates such a failure both as `failure` and as
 * `success`, and fails the test when the two answers differ.
 */
import assert from 'node:assert/strict';

/** The status functions; a condition without one is GitHub's implicit `success() && (…)`. */
export const STATUS_FUNCTION = /\b(?:always|success|failure|cancelled)\(\)/;

export function evaluate(
  condition,
  context,
  { failed = false, failure = failed, label = condition } = {},
) {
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
    .replace(/\bfailure\(\)/g, failure ? 'true' : 'false');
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

/** A job's direct needs, as a list. */
export const needsOf = (workflow, job) => [].concat(workflow.jobs[job]?.needs ?? []);

/** Every job a job needs, directly or through another. */
export function needsChain(workflow, job) {
  const chain = new Set();
  const visit = (name) => {
    for (const need of needsOf(workflow, name))
      if (!chain.has(need)) {
        chain.add(need);
        visit(need);
      }
  };
  visit(job);
  return [...chain];
}

/**
 * Whether the job `job` of a parsed workflow runs: its `if:` (none is `success()`) against
 * `context`, given `results`, the result (`success`, `failure`, `skipped`) of every job in its
 * needs chain, each one required. The direct needs' results are the context's
 * `needs.<job>.result` unless `context` gives them.
 */
export function evaluateJob(workflow, job, context, results) {
  const chain = needsChain(workflow, job);
  for (const need of chain)
    assert.ok(Object.hasOwn(results, need), `${job}: the result of ${need}, in its needs chain`);
  const once = (reported) => {
    const ctx = { ...context };
    for (const need of needsOf(workflow, job))
      if (!Object.hasOwn(ctx, `needs.${need}.result`)) ctx[`needs.${need}.result`] = reported[need];
    const values = chain.map((need) => reported[need]);
    return evaluate(workflow.jobs[job].if ?? 'success()', ctx, {
      failed: values.some((result) => result !== 'success'),
      failure: values.some((result) => result === 'failure'),
      label: job,
    });
  };
  const tolerated = chain.filter(
    (need) => workflow.jobs[need]?.['continue-on-error'] === true && results[need] === 'failure',
  );
  const answer = once(results);
  if (tolerated.length > 0) {
    const asSuccess = once({
      ...results,
      ...Object.fromEntries(tolerated.map((need) => [need, 'success'])),
    });
    assert.equal(
      asSuccess,
      answer,
      `${job}: its condition rests on how GitHub reports the failure of ${tolerated.join(', ')} under continue-on-error`,
    );
  }
  return answer;
}
