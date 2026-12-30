/**
 * What GitHub's code scanning leaves out (.github/codeql/codeql-config.yml), held to a fixed
 * content: the patterns of test files below and one query about workflows. An alert in product
 * code is repaired, or dismissed on GitHub with its reason, and never answered by a wider
 * configuration (README.md, Code scanning), so widening it takes a change here too, with its
 * reason. And what the scanner covers (.github/workflows/codeql.yml): the four languages with
 * CodeQL's default suite, without a build, on pull requests into main, on main and once a week.
 *
 * The patterns are also applied to the files git lists: each takes files, all of them tests, and
 * none of the product's code, the build tools or the workflows.
 *
 *   npm run test:guards      # from fe/
 */
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import yaml from 'js-yaml';
import { globToRegExp } from './glob.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const CONFIG_FILE = '.github/codeql/codeql-config.yml';
const load = (relative) => yaml.load(fs.readFileSync(path.join(ROOT, relative), 'utf8'));
const CONFIG = load(CONFIG_FILE);
const WORKFLOW = load('.github/workflows/codeql.yml');

/** The test files the scanner does not read. */
const TEST_PATTERNS = [
  '**/*.test.mjs',
  '**/*.spec.ts',
  'fe/ui-apps/admin/e2e/**',
  'country-kit/test-fixtures/**',
  'be/niord/src/test/**',
  'be/niord-app/src/test/**',
];

/** The one query switched off; codeql-config.yml has the reason beside it. */
const EXCLUDED_QUERY = 'actions/cache-poisoning/poisonable-step';

const LANGUAGES = ['actions', 'java-kotlin', 'javascript-typescript', 'python'];

/** Why a configuration leaves out something other than the lists above; empty when it does not. */
function configProblems(config) {
  const problems = [];
  // Every other key either takes files or queries away (paths, disable-default-queries, packs) or
  // changes the default suite (queries, threat-models).
  for (const key of Object.keys(config))
    if (!['name', 'paths-ignore', 'query-filters'].includes(key)) problems.push(`sets ${key}`);
  const ignored = config['paths-ignore'] ?? [];
  for (const pattern of ignored)
    if (!TEST_PATTERNS.includes(pattern)) problems.push(`leaves out ${pattern}`);
  for (const pattern of TEST_PATTERNS)
    if (!ignored.includes(pattern)) problems.push(`does not leave out ${pattern}`);
  const filters = JSON.stringify(config['query-filters']);
  if (filters !== JSON.stringify([{ exclude: { id: EXCLUDED_QUERY } }]))
    problems.push(`filters the queries with ${filters}`);
  return problems;
}

describe("the code scanner's configuration", () => {
  it('leaves out the listed test files and the one query, and nothing else', () => {
    assert.deepEqual(configProblems(CONFIG), []);
  });

  it('is refused when it is wider', () => {
    const filters = CONFIG['query-filters'];
    for (const wider of [
      { 'paths-ignore': [...TEST_PATTERNS, 'country-kit/lib/**'] },
      { 'paths-ignore': [...TEST_PATTERNS, '**/*.mjs'] },
      { paths: ['be'] },
      { 'disable-default-queries': true },
      { queries: [{ uses: 'security-extended' }] },
      { 'query-filters': [...filters, { exclude: { id: 'js/redundant-assignment' } }] },
      { 'query-filters': [{ exclude: { id: [EXCLUDED_QUERY, 'js/redundant-assignment'] } }] },
      { 'query-filters': [{ exclude: { 'problem.severity': 'warning' } }] },
      { 'query-filters': [{ exclude: { id: '/actions/' } }] },
    ])
      assert.equal(configProblems({ ...CONFIG, ...wider }).length, 1, JSON.stringify(wider));
  });

  it('takes tests only, by the files git lists', () => {
    const listed = spawnSync('git', ['ls-files', '-z'], {
      cwd: ROOT,
      encoding: 'utf8',
      maxBuffer: 64 * 1024 * 1024,
    });
    assert.equal(listed.status, 0, listed.stderr);
    const files = listed.stdout.split('\0').filter(Boolean);
    for (const pattern of TEST_PATTERNS) {
      // CodeQL's patterns know ** and * only, and ** as a whole segment
      assert.doesNotMatch(pattern, /[?+[\]!{}]|[^/]\*\*|\*\*[^/]/, pattern);
      const matcher = globToRegExp(pattern);
      assert.ok(
        files.some((file) => matcher.test(file)),
        `${pattern} takes no file any more`,
      );
    }
    const matchers = TEST_PATTERNS.map(globToRegExp);
    const isLeftOut = (file) => matchers.some((matcher) => matcher.test(file));
    const inProduct = files.filter(
      (file) =>
        isLeftOut(file) &&
        !/\.(test\.mjs|spec\.ts)$/.test(file) &&
        !/^(be\/[^/]+\/src\/test|fe\/ui-apps\/admin\/e2e|country-kit\/test-fixtures)\//.test(file),
    );
    assert.deepEqual(inProduct, []);
    for (const file of [
      '.github/workflows/publish.yml',
      'be/niord/src/main/java/org/niord/core/repo/TestDataPdfStamp.java',
      'be/scripts/it-report-check.py',
      'country-kit/lib/branding.mjs',
      'country-kit/templates/setup.mjs',
      'fe/scripts/docs-check.mjs',
      'fe/ui-apps/admin/src/environments/environment.test.ts',
      'fe/ui-apps/admin/src/main.ts',
      'fe/ui-apps/info/src/main.ts',
      'guides/build-tools.mjs',
    ]) {
      assert.ok(files.includes(file), `${file} is a file of the repository`);
      assert.ok(!isLeftOut(file), `${file} is scanned`);
    }
  });
});

describe('codeql.yml', () => {
  const [[, job], ...others] = Object.entries(WORKFLOW.jobs);
  const action = (name) =>
    job.steps.filter((step) => step.uses?.startsWith(`github/codeql-action/${name}@`));

  it('runs on every pull request into main, every push to main and once a week', () => {
    const { schedule, ...events } = WORKFLOW.on;
    // The whole events: a paths filter would leave commits without results
    assert.deepEqual(events, {
      pull_request: { branches: ['main'] },
      push: { branches: ['main'] },
    });
    assert.equal(schedule.length, 1);
    assert.match(schedule[0].cron, /^\d+ \d+ \* \* [0-6]$/);
  });

  it('scans the four languages, one job each, under the names Analyze (<language>)', () => {
    assert.deepEqual(others, []);
    assert.deepEqual(job.strategy.matrix, { language: LANGUAGES });
    assert.equal(job.name, 'Analyze (${{ matrix.language }})');
    for (const part of [job, ...job.steps]) {
      assert.equal(part.if, undefined, 'no language and no step is skipped');
      assert.equal(part['continue-on-error'], undefined, 'a failed scan is red');
    }
  });

  it('reads the configuration file, with the default suite and no build', () => {
    // The whole `with:`: a queries, packs or config input would replace what the file says
    assert.deepEqual(
      action('init').map((step) => step.with),
      [
        {
          languages: '${{ matrix.language }}',
          'build-mode': 'none',
          'config-file': `./${CONFIG_FILE}`,
        },
      ],
    );
    assert.deepEqual(
      action('analyze').map((step) => step.with),
      [{ category: '/language:${{ matrix.language }}' }],
    );
  });

  it('may write the results and nothing else', () => {
    assert.deepEqual(WORKFLOW.permissions, { contents: 'read' });
    assert.deepEqual(job.permissions, { contents: 'read', 'security-events': 'write' });
  });
});
