/**
 * What a CI run on main reuses from the pull request run of the commit it merged, and that it
 * reuses nothing without proof. Frontend CI and Info CI skip a work job on a push to main only when
 * the merged pull request's run tested a byte-identical tree and its job of that name concluded
 * success (Frontend CI's Example job also only when the release its upgrade test starts from is
 * the same); Backend CI skips its test suites when the pull request run tested the same fingerprint
 * of its backend-relevant paths. The record is a commit status the pull request run posts on its
 * head; the lookup is .github/scripts/tested-by-pull-request.sh for the first two and be-ci.yml's
 * own Detect step for the third.
 *
 *   npm run test:guards      # from fe/
 *
 * The steps run as written in the workflows (workflow-step.mjs), their `${{ }}` values filled in
 * from a table of the test's own, against a git history of the test's own: a base, a pull request
 * head H, a main that moved to P, GitHub's merge M of H onto P (what a pull request run checks
 * out) and the squash commit S with M's tree (what the merge pushes to main). A fake gh answers as
 * GitHub would, and each negative case flips one answer: the job must then run. Then the gates
 * under bash, and the structure the lookups rely on: the `if:` of each work job, the job names the
 * lookup asks for, the permissions, and the Example job's release from Detect.
 *
 * Needs bash and git: Git's on Windows (workflow-step.mjs finds bash), the runner's on Linux.
 */
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { after, before, describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import yaml from 'js-yaml';
import { globToRegExp } from './glob.mjs';
import { runBash, stepRun } from './workflow-step.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const read = (relative) => fs.readFileSync(path.join(ROOT, relative), 'utf8').replaceAll('\r', '');
const FE_PATH = '.github/workflows/fe-ci.yml';
const INFO_PATH = '.github/workflows/info-ci.yml';
const BE_PATH = '.github/workflows/be-ci.yml';
const SCRIPT_PATH = '.github/scripts/tested-by-pull-request.sh';
const FE_CI = read(FE_PATH);
const INFO_CI = read(INFO_PATH);
const BE_CI = read(BE_PATH);
const VERIFY_LOCAL = read('verify-local');

const REPO = 'example/niord';
const RUN = '77';
const PR = '12';
const BOT = 'github-actions[bot]';
const TIMEOUT = 180_000;

const sha256 = (bytes) => crypto.createHash('sha256').update(bytes).digest('hex');
const ZIP = Buffer.from('the previous source zip');
const KIT = Buffer.from('the previous kit package');
const TAG = 'v4.0.12';

/** A release's notes as publish.yml writes them: one sha256 line for each zip. */
const notesOf = (tag, { zip = sha256(ZIP), kit = sha256(KIT) } = {}) => {
  const version = tag.replace(/^v/, '');
  return [
    `The base product's frontend sources for ${version}.`,
    '',
    `${zip}  niord-fe-src-${version}.zip`,
    `${kit}  niord-country-kit-${version}.zip`,
    '',
  ].join('\n');
};

// ---------------------------------------------------------------------------------------------
// Reading the workflows
// ---------------------------------------------------------------------------------------------

/** The parsed step of `job` whose name starts with `name`. */
function stepOf(text, job, name) {
  const steps = yaml.load(text).jobs[job].steps.filter((step) => step.name?.startsWith(name));
  assert.equal(steps.length, 1, `one step of ${job} is named ${name}`);
  return steps[0];
}

/** `template` with every `${{ expression }}` replaced from `values`; an unknown one fails. */
function resolve(template, values) {
  return String(template).replace(/\$\{\{\s*(.+?)\s*\}\}/g, (_, expression) => {
    assert.ok(expression in values, `the test gives no value for \${{ ${expression} }}`);
    return values[expression];
  });
}

/** A step's `env:` as the runner would hand it over, from `values`. */
const envOf = (text, job, name, values) =>
  Object.fromEntries(
    Object.entries(stepOf(text, job, name).env ?? {}).map(([key, value]) => [
      key,
      resolve(value, values),
    ]),
  );

/** The `github.` values of a run, and the Detect outputs a later step reads. */
const github = ({ event, sha = '', base = '', head = '', attempt = '1' }, outputs = {}) => ({
  'github.event_name': event,
  'github.event.pull_request.base.sha': base,
  'github.event.pull_request.head.sha': head,
  'github.token': 'fake',
  'github.repository': REPO,
  'github.sha': sha,
  'github.run_attempt': attempt,
  'github.run_id': RUN,
  'github.server_url': 'https://ci.example',
  "github.event_name != 'workflow_dispatch' || inputs.run_integration_tests": 'true',
  ...Object.fromEntries(
    Object.entries(outputs).map(([key, value]) => [`steps.detect.outputs.${key}`, value]),
  ),
});

/** The reuse lookup's call in a Detect step: its workflow, context, release jobs and job names. */
function lookupCall(text) {
  const detect = stepRun(text, { job: 'changes', step: 'Detect' });
  const match = /bash \.github\/scripts\/tested-by-pull-request\.sh \\\n([\s\S]*?)\); then/.exec(
    detect,
  );
  assert.ok(match, 'the Detect step runs bash .github/scripts/tested-by-pull-request.sh');
  const call = match[1];
  return {
    workflow: /--workflow (\S+)/.exec(call)?.[1],
    context: /--context "([^"]+)"/.exec(call)?.[1],
    releaseJobs: [...call.matchAll(/--release-job (\S+)/g)].map((m) => m[1]),
    jobs: Object.fromEntries(
      [...call.matchAll(/(?:^|\s)([a-z][a-z0-9_]*)="([^"]+)"/g)].map((m) => [m[1], m[2]]),
    ),
  };
}

/** The context a posting step writes its status in. */
function postedContext(text, step) {
  const run = stepRun(text, { job: 'changes', step });
  const match = /-f context="([^"]+)"/.exec(run);
  assert.ok(match, `${step} posts a status with -f context="…"`);
  return match[1];
}

/** The description a fake gh was given when the posting step called it. */
function postedDescription(result) {
  const call = result.calls.find((line) => line.includes(' -f description='));
  assert.ok(call, `${result.stdout}\n${result.stderr}`);
  return / -f description=(.*) -f target_url=/.exec(call)[1];
}

// ---------------------------------------------------------------------------------------------
// A fake GitHub
// ---------------------------------------------------------------------------------------------

/**
 * A fake gh from GitHub's answers, each the text --jq would print, null for a call that fails, or
 * left out for a call that must not come.
 */
function fakeGh(answers) {
  const list = [];
  const add = (match, value) => {
    if (value === undefined) return;
    list.push(
      value === null
        ? { match, err: 'gh: Server Error (HTTP 500)\n', exit: 1 }
        : { match, out: `${value}\n` },
    );
  };
  add(`api repos/${REPO}/releases?per_page=20 *`, answers.latest);
  if (answers.latest) add(`api repos/${REPO}/releases/tags/${answers.latest} *`, answers.notes);
  add(`api repos/${REPO}/commits/${answers.sha}/pulls *`, answers.pulls);
  add(`api repos/${REPO}/commits/${answers.head}/statuses?per_page=100 *`, answers.status);
  add(`api repos/${REPO}/actions/runs/${RUN}/jobs?filter=latest&per_page=100 *`, answers.jobs);
  add(`api repos/${REPO}/actions/runs/${RUN} *`, answers.run);
  add(`api repos/${REPO}/statuses/${answers.head} *`, answers.post);
  return list;
}

/** Every question to the API fails. */
const NO_API = [{ match: '*', err: 'gh: Server Error (HTTP 500)\n', exit: 1 }];

const FE_JOBS = [
  'success Detect frontend changes',
  'success Checks + builds',
  'success Admin unit tests',
  'success Example country',
  'success Frontend gate',
].join('\n');
const INFO_JOBS = [
  'success Detect public-site changes',
  'success Checks + builds',
  'success Info gate',
].join('\n');

const show = (result) =>
  `${result.stdout}\n${result.stderr}\n${result.summary}\ncalls:\n${result.calls.join('\n')}`;

// ---------------------------------------------------------------------------------------------
// The history: base, H (the pull request's head), P (main moved), M = merge(P, H), S = squash
// ---------------------------------------------------------------------------------------------

describe('reuse on main, against a git history of its own', () => {
  let dir;
  let repo;
  const at = {};
  const gitEnv = () => ({
    GIT_CONFIG_GLOBAL: path.join(dir, 'gitconfig'),
    GIT_CONFIG_NOSYSTEM: '1',
    GIT_AUTHOR_NAME: 'Niord test',
    GIT_AUTHOR_EMAIL: 'test@niord.invalid',
    GIT_COMMITTER_NAME: 'Niord test',
    GIT_COMMITTER_EMAIL: 'test@niord.invalid',
  });
  const git = (...args) => {
    const inherited = Object.fromEntries(
      Object.entries(process.env).filter(([key]) => !key.startsWith('GIT_')),
    );
    const result = spawnSync('git', args, {
      cwd: repo,
      encoding: 'utf8',
      env: { ...inherited, ...gitEnv() },
    });
    assert.equal(result.status, 0, `git ${args.join(' ')}: ${result.stderr}`);
    return result.stdout.trim();
  };
  const write = (files) => {
    for (const [relative, text] of Object.entries(files)) {
      fs.mkdirSync(path.dirname(path.join(repo, relative)), { recursive: true });
      fs.writeFileSync(path.join(repo, relative), text);
    }
  };
  const commit = (files, message) => {
    write(files);
    git('add', '-A');
    git('commit', '-q', '-m', message);
    return git('rev-parse', 'HEAD');
  };
  const checkout = (commitId) => git('checkout', '-q', '--detach', commitId);
  const treeOf = (commitId) => git('rev-parse', `${commitId}^{tree}`);

  /** A Detect step of `text` run in the repository at `commitId`. */
  const detect = (text, commitId, run, answers) => {
    checkout(commitId);
    const result = runBash(stepRun(text, { job: 'changes', step: 'Detect' }), {
      cwd: repo,
      env: { ...gitEnv(), ...envOf(text, 'changes', 'Detect', github(run)) },
      fakes: { gh: answers },
      timeout: TIMEOUT,
    });
    assert.equal(result.status, 0, show(result));
    return result;
  };

  /** A posting step of `text` run after a pull request run's Detect gave `outputs`. */
  const post = (text, step, run, outputs) => {
    const result = runBash(stepRun(text, { job: 'changes', step }), {
      env: envOf(text, 'changes', step, github(run, outputs)),
      fakes: { gh: fakeGh({ head: at.head, post: '' }) },
      timeout: TIMEOUT,
    });
    assert.equal(result.status, 0, show(result));
    return postedDescription(result);
  };

  /** A commit with S's tree and one more file, as if main had moved there before the merge. */
  const squashWithExtra = (relative) => {
    checkout(at.squash);
    return commit({ [relative]: 'one more file\n' }, `main moved: ${relative}`);
  };

  before(() => {
    dir = fs.mkdtempSync(path.join(os.tmpdir(), 'niord-ci-reuse-'));
    repo = path.join(dir, 'repo');
    fs.mkdirSync(repo);
    fs.writeFileSync(path.join(dir, 'gitconfig'), '');
    git('init', '-q');
    at.base = commit(
      {
        [SCRIPT_PATH]: read(SCRIPT_PATH),
        'fe/ui-apps/admin/a.ts': 'export const a = 1;\n',
        'fe/styles/site.scss': 'body {}\n',
        'be/niord/src/main/java/X.java': 'class X {}\n',
        'docs/plan.md': 'plan\n',
        'guides/editor-manual/manual.adoc': '= Manual\n',
      },
      'the base',
    );
    at.head = commit(
      {
        'fe/ui-apps/admin/a.ts': 'export const a = 2;\n',
        'fe/styles/site.scss': 'body { margin: 0; }\n',
        'be/niord/src/main/java/X.java': 'class X { }\n',
      },
      'the pull request',
    );
    checkout(at.base);
    at.main = commit({ 'docs/plan.md': 'plan, moved on\n' }, 'main moves');
    git('merge', '-q', '--no-ff', '--no-edit', at.head);
    at.merge = git('rev-parse', 'HEAD');
    at.squash = git('commit-tree', `${at.merge}^{tree}`, '-p', at.main, '-m', 'the squash merge');
    at.extra = {
      guides: squashWithExtra('guides/editor-manual/extra.adoc'),
      docs: squashWithExtra('docs/extra.md'),
      be: squashWithExtra('be/niord/src/main/java/Y.java'),
    };
  });
  after(() => fs.rmSync(dir, { recursive: true, force: true, maxRetries: 3 }));

  /** The pull request run's event. */
  const pullRequest = () => ({
    event: 'pull_request',
    sha: at.merge,
    base: at.main,
    head: at.head,
  });

  // -------------------------------------------------------------------------------------------
  // Frontend CI
  // -------------------------------------------------------------------------------------------

  describe('Frontend CI', () => {
    let recorded;
    let description;

    before(() => {
      recorded = detect(
        FE_CI,
        at.merge,
        pullRequest(),
        fakeGh({ latest: TAG, notes: notesOf(TAG) }),
      ).outputs;
      description = post(FE_CI, 'Post the tree', pullRequest(), recorded);
    });

    /** The push of `sha` with GitHub's answers for the positive path, `over` replacing some. */
    const push = (over = {}, { sha = at.squash, attempt = '1', event = 'push' } = {}) =>
      detect(
        FE_CI,
        sha,
        { event, sha, attempt },
        Array.isArray(over)
          ? over
          : fakeGh({
              latest: TAG,
              notes: notesOf(TAG),
              sha,
              head: at.head,
              pulls: `${PR} ${at.head}`,
              status: `success ${BOT} ${description}`,
              run: `completed success pull_request ${FE_PATH} ${at.head}`,
              jobs: FE_JOBS,
              ...over,
            }),
      );

    const reused = (result) =>
      Object.fromEntries(
        ['checks', 'unit', 'example'].map((key) => [key, result.outputs[`reused_${key}`]]),
      );
    const NONE = { checks: 'false', unit: 'false', example: 'false' };

    it("records the tree of GitHub's merge, which is the squash commit's tree", () => {
      assert.equal(recorded.frontend, 'true');
      assert.equal(recorded.example, 'true');
      assert.equal(recorded.tree, treeOf(at.merge));
      assert.equal(recorded.tree, treeOf(at.squash));
      assert.equal(recorded.release_tag, TAG);
      assert.match(recorded.rel, /^[0-9a-f]{40}$/);
      assert.equal(description, `tree=${recorded.tree} rel=${recorded.rel} run=${RUN}`);
      // A commit status's description holds at most 140 characters.
      assert.ok(description.length <= 140, `${description.length} characters`);
    });

    it('reuses every job on the push of the squash commit when every answer agrees', () => {
      const result = push();
      assert.deepEqual(reused(result), { checks: 'true', unit: 'true', example: 'true' });
      assert.equal(result.outputs.pr_run, RUN);
      assert.equal(result.outputs.pr_number, PR);
      assert.equal(result.outputs.tree, recorded.tree);
      assert.match(
        result.summary,
        /Reused from #12's run 77: checks yes, unit yes, example yes/,
        show(result),
      );
    });

    for (const where of ['guides', 'docs', 'be'])
      it(`reuses nothing when main moved in ${where}/ before the merge`, () => {
        const sha = at.extra[where];
        const result = push({}, { sha });
        assert.deepEqual(reused(result), NONE, show(result));
        assert.match(result.summary, /Reused: nothing — the tree differs/, show(result));
      });

    it('reuses nothing from a run that is red, still going, or cannot be read', () => {
      for (const [run, reason] of [
        [`completed failure pull_request ${FE_PATH} ${at.head}`, /is completed\/failure, not/],
        [`in_progress null pull_request ${FE_PATH} ${at.head}`, /is in_progress\/null, not/],
        [null, /could not read run 77/],
      ]) {
        const result = push({ run });
        assert.deepEqual(reused(result), NONE, `${run}\n${show(result)}`);
        assert.match(result.summary, reason, show(result));
      }
    });

    it('reuses nothing from a run of another workflow, another head or another event', () => {
      for (const run of [
        `completed success pull_request ${INFO_PATH} ${at.head}`,
        `completed success pull_request ${FE_PATH} ${'f'.repeat(40)}`,
        `completed success push ${FE_PATH} ${at.head}`,
      ]) {
        const result = push({ run });
        assert.deepEqual(reused(result), NONE, `${run}\n${show(result)}`);
        assert.match(result.summary, /is not this workflow's pull request run of/, show(result));
      }
    });

    it('reuses nothing from a status another token posted', () => {
      const result = push({ status: `success octocat ${description}` });
      assert.deepEqual(reused(result), NONE, show(result));
      assert.match(result.summary, /posted by 'octocat', not by github-actions\[bot\]/);
    });

    it('reuses nothing from a status that is not success, missing or malformed', () => {
      for (const [status, reason] of [
        [`failure ${BOT} ${description}`, /is 'failure', not 'success'/],
        ['null null null', /has no 'Frontend CI \/ fingerprint' status/],
        [
          `success ${BOT} tree=${recorded.tree} run=x${RUN}`,
          /not 'tree=<id> \[rel=<id>\] run=<id>'/,
        ],
        [`success ${BOT} fp=${recorded.tree} run=${RUN}`, /not 'tree=<id> \[rel=<id>\] run=<id>'/],
        [`success ${BOT} ${description} extra`, /not 'tree=<id> \[rel=<id>\] run=<id>'/],
      ]) {
        const result = push({ status });
        assert.deepEqual(reused(result), NONE, `${status}\n${show(result)}`);
        assert.match(result.summary, reason, show(result));
      }
    });

    it('reuses nothing without a merged pull request', () => {
      const result = push({ pulls: 'null null' });
      assert.deepEqual(reused(result), NONE, show(result));
      assert.match(result.summary, /no merged pull request for/);
    });

    it('reuses only the jobs the pull request run concluded green', () => {
      const result = push({
        jobs: FE_JOBS.replace('success Example country', 'skipped Example country'),
      });
      assert.deepEqual(reused(result), { checks: 'true', unit: 'true', example: 'false' });
      assert.match(
        result.summary,
        /example no \(its 'Example country' job is 'skipped', not 'success'\)/,
      );
      const red = push({
        jobs: FE_JOBS.replace('success Admin unit tests', 'failure Admin unit tests'),
      });
      assert.deepEqual(reused(red), { checks: 'true', unit: 'false', example: 'true' });
      const twice = push({ jobs: `${FE_JOBS}\nsuccess Checks + builds` });
      assert.deepEqual(reused(twice), { checks: 'false', unit: 'true', example: 'true' });
      const gone = push({ jobs: FE_JOBS.replace('success Checks + builds\n', '') });
      assert.deepEqual(reused(gone), { checks: 'false', unit: 'true', example: 'true' });
    });

    it('reuses nothing when the jobs cannot be read', () => {
      const result = push({ jobs: null });
      assert.deepEqual(reused(result), NONE, show(result));
      assert.match(result.summary, /could not read the jobs of run 77/);
    });

    it('runs the Example job again when the release moved, or its notes changed', () => {
      const moved = push({ latest: 'v4.0.13', notes: notesOf('v4.0.13') });
      assert.deepEqual(reused(moved), { checks: 'true', unit: 'true', example: 'false' });
      assert.equal(moved.outputs.release_tag, 'v4.0.13');
      assert.match(moved.summary, /example no \(the release differs/);
      const edited = push({ notes: notesOf(TAG, { kit: '0'.repeat(64) }) });
      assert.deepEqual(reused(edited), { checks: 'true', unit: 'true', example: 'false' });
      const unread = push({ latest: null });
      assert.deepEqual(reused(unread), { checks: 'true', unit: 'true', example: 'false' });
      assert.equal(unread.outputs.rel, 'unknown');
      assert.match(unread.summary, /example no \(the release it reads could not be read here/);
      // A pull request run whose Detect could not read the release records `unknown`, and its
      // Example job read the release itself: nothing on main reuses it.
      const unrecorded = push({
        status: `success ${BOT} tree=${recorded.tree} rel=unknown run=${RUN}`,
      });
      assert.deepEqual(reused(unrecorded), { checks: 'true', unit: 'true', example: 'false' });
      assert.match(unrecorded.summary, /example no \(the release differs/, show(unrecorded));
    });

    it('reuses nothing on a re-run, a dispatch, or with no API at all', () => {
      const rerun = push({}, { attempt: '2' });
      assert.deepEqual(reused(rerun), NONE, show(rerun));
      assert.match(rerun.summary, /a re-run \(attempt 2\) reuses nothing/);
      assert.ok(!rerun.calls.some((call) => call.includes('/pulls')), show(rerun));
      const dispatch = push({}, { event: 'workflow_dispatch' });
      assert.deepEqual(reused(dispatch), NONE, show(dispatch));
      assert.equal(dispatch.outputs.scaffold, 'true');
      assert.ok(!dispatch.calls.some((call) => call.includes('/pulls')), show(dispatch));
      const offline = push(NO_API);
      assert.deepEqual(reused(offline), NONE, show(offline));
      assert.equal(offline.outputs.pr_run, '');
    });

    it('hands the Example job the release Detect read, which its step then verifies', () => {
      // Detect's `rel` and the Example step's own reading of the same notes must agree, or every
      // pull request run would refuse its release.
      const assets = fs.mkdtempSync(path.join(os.tmpdir(), 'niord-ci-reuse-assets-'));
      try {
        const version = TAG.replace(/^v/, '');
        fs.writeFileSync(path.join(assets, `niord-fe-src-${version}.zip`), ZIP);
        fs.writeFileSync(path.join(assets, `niord-country-kit-${version}.zip`), KIT);
        const values = {
          ...github(pullRequest()),
          'needs.changes.outputs.release_tag': recorded.release_tag,
          'needs.changes.outputs.rel': recorded.rel,
        };
        const download = [
          '    while [ $# -gt 0 ]; do',
          '      [ "$1" = --dir ] && dir="$2"',
          '      [ "$1" = --pattern ] && pattern="$2"',
          '      shift',
          '    done',
          '    mkdir -p "$dir"',
          '    cp "$ASSETS/$pattern" "$dir/" 2> /dev/null || exit 1',
        ].join('\n');
        const result = runBash(
          stepRun(FE_CI, { job: 'example', step: 'The previous published zip' }),
          {
            env: {
              ...envOf(FE_CI, 'example', 'The previous published zip', values),
              ASSETS: assets.replaceAll('\\', '/'),
            },
            fakes: {
              gh: [
                { match: `release download ${TAG} *`, script: download },
                { match: `api repos/${REPO}/releases/tags/${TAG} *`, out: notesOf(TAG) },
              ],
            },
            timeout: TIMEOUT,
          },
        );
        assert.equal(result.status, 0, show(result));
        assert.match(result.outputs.zip, /niord-fe-src-4\.0\.12\.zip$/);
        assert.match(result.outputs.kit, /niord-country-kit-4\.0\.12\.zip$/);
      } finally {
        fs.rmSync(assets, { recursive: true, force: true });
      }
    });
  });

  // -------------------------------------------------------------------------------------------
  // Info CI
  // -------------------------------------------------------------------------------------------

  describe('Info CI', () => {
    let recorded;
    let description;

    before(() => {
      recorded = detect(INFO_CI, at.merge, pullRequest(), []).outputs;
      description = post(INFO_CI, 'Post the tree', pullRequest(), recorded);
    });

    const push = (over = {}, { sha = at.squash, attempt = '1' } = {}) =>
      detect(
        INFO_CI,
        sha,
        { event: 'push', sha, attempt },
        fakeGh({
          sha,
          head: at.head,
          pulls: `${PR} ${at.head}`,
          status: `success ${BOT} ${description}`,
          run: `completed success pull_request ${INFO_PATH} ${at.head}`,
          jobs: INFO_JOBS,
          ...over,
        }),
      );

    it("records the tree of GitHub's merge, and reuses the job on the squash commit's push", () => {
      assert.equal(recorded.info, 'true');
      assert.equal(recorded.tree, treeOf(at.squash));
      assert.equal(description, `tree=${recorded.tree} run=${RUN}`);
      const result = push();
      assert.equal(result.outputs.reused_checks, 'true', show(result));
      assert.equal(result.outputs.pr_run, RUN);
      assert.match(result.summary, /Reused from #12's run 77: checks yes/);
    });

    it('runs the job when the tree differs, the job was skipped, the run is Frontend CI or on a re-run', () => {
      for (const [result, reason] of [
        [push({}, { sha: at.extra.docs }), /the tree differs/],
        [push({ jobs: INFO_JOBS.replace('success Checks', 'skipped Checks') }), /is 'skipped'/],
        [
          push({ run: `completed success pull_request ${FE_PATH} ${at.head}` }),
          /not this workflow's/,
        ],
        [push({ status: `success octocat ${description}` }), /not by github-actions\[bot\]/],
        [push({}, { attempt: '2' }), /a re-run/],
      ]) {
        assert.equal(result.outputs.reused_checks, 'false', show(result));
        assert.match(result.summary, reason, show(result));
      }
    });
  });

  // -------------------------------------------------------------------------------------------
  // Backend CI's own lookup
  // -------------------------------------------------------------------------------------------

  describe("Backend CI's fingerprint", () => {
    let recorded;
    let description;

    before(() => {
      recorded = detect(BE_CI, at.merge, pullRequest(), []).outputs;
      description = post(BE_CI, 'Post the fingerprint', pullRequest(), recorded);
    });

    const push = (over = {}, { sha = at.squash, attempt = '1', event = 'push' } = {}) =>
      detect(
        BE_CI,
        sha,
        { event, sha, attempt },
        fakeGh({
          sha,
          head: at.head,
          pulls: `${PR} ${at.head}`,
          status: `success ${BOT} ${description}`,
          run: `completed success pull_request ${BE_PATH} ${at.head}`,
          ...over,
        }),
      );

    it("records the fingerprint of GitHub's merge, and skips the suites on the squash commit's push", () => {
      assert.equal(recorded.backend, 'true');
      assert.match(recorded.fingerprint, /^[0-9a-f]{40}$/);
      assert.equal(description, `fp=${recorded.fingerprint} run=${RUN}`);
      const result = push();
      assert.equal(result.outputs.tested, 'true', show(result));
      assert.equal(result.outputs.fingerprint, recorded.fingerprint);
      assert.match(result.summary, /Tested already: \*\*true\*\*/);
    });

    it('skips them as well when main moved only in paths no backend test reads', () => {
      const result = push({}, { sha: at.extra.docs });
      assert.equal(result.outputs.tested, 'true', show(result));
    });

    it('runs them when main moved in a backend path', () => {
      const result = push({}, { sha: at.extra.be });
      assert.equal(result.outputs.tested, 'false', show(result));
      assert.match(result.summary, /the fingerprint differs/);
    });

    it('runs them on any answer that differs', () => {
      for (const [over, reason] of [
        [{ run: `completed failure pull_request ${BE_PATH} ${at.head}` }, /not completed\/success/],
        [{ run: `completed success pull_request ${FE_PATH} ${at.head}` }, /not this workflow's/],
        [
          { run: `completed success pull_request ${BE_PATH} ${'f'.repeat(40)}` },
          /not this workflow's/,
        ],
        [{ run: `completed success push ${BE_PATH} ${at.head}` }, /not this workflow's/],
        [{ status: `success octocat ${description}` }, /posted by github-actions\[bot\]/],
        [{ status: `failure ${BOT} ${description}` }, /no fingerprint status/],
        [{ status: `success ${BOT} fp=${recorded.fingerprint}` }, /no fingerprint status/],
        [{ status: 'null null null' }, /no fingerprint status of this workflow .*'none'/],
        [{ pulls: 'null null' }, /no merged pull request/],
        [{ run: null }, /could not read run 77/],
      ]) {
        const result = push(over);
        assert.equal(result.outputs.tested, 'false', `${JSON.stringify(over)}\n${show(result)}`);
        assert.match(result.summary, reason, show(result));
      }
    });

    it('never computes it on a re-run or a dispatch', () => {
      const rerun = push({}, { attempt: '2' });
      assert.equal(rerun.outputs.tested, 'false', show(rerun));
      assert.match(rerun.summary, /Tested already: \*\*not computed\*\*/);
      const dispatch = push({}, { event: 'workflow_dispatch' });
      assert.equal(dispatch.outputs.tested, 'false', show(dispatch));
      for (const result of [rerun, dispatch])
        assert.ok(!result.calls.some((call) => call.startsWith('gh ')), show(result));
    });
  });

  // -------------------------------------------------------------------------------------------
  // The script on its own
  // -------------------------------------------------------------------------------------------

  describe('the lookup script', () => {
    const lookup = (args, env = {}) =>
      runBash(`bash ${SCRIPT_PATH} ${args}\n`, {
        cwd: repo,
        env: {
          ...gitEnv(),
          EVENT: 'push',
          RUN_ATTEMPT: '1',
          SHA: at.squash,
          REPO,
          GH_TOKEN: 'fake',
          ...env,
        },
        fakes: { gh: NO_API },
        timeout: TIMEOUT,
      });

    it('reuses nothing on any event but a push, and asks GitHub nothing', () => {
      checkout(at.squash);
      for (const EVENT of ['pull_request', 'workflow_dispatch', 'schedule', '']) {
        const result = lookup(
          `--workflow ${FE_PATH} --context "Frontend CI / fingerprint" checks="Checks + builds"`,
          { EVENT },
        );
        assert.equal(result.status, 0, show(result));
        assert.equal(result.outputs.reused_checks, undefined, 'the answer goes to stdout');
        assert.match(result.stdout, /^reused_checks=false$/m, show(result));
        assert.match(result.stdout, /^pr_run=$/m, show(result));
        assert.match(result.summary, /Reused: nothing — a .* run reuses nothing/);
        assert.deepEqual(result.calls, []);
      }
    });

    it('refuses a call it cannot answer, which the Detect step turns into no reuse', () => {
      for (const args of [
        '',
        `--workflow ${FE_PATH} --context "C"`,
        `--context "C" checks="Checks + builds"`,
        `--workflow ${FE_PATH} --context 'C"' checks="Checks + builds"`,
        `--workflow ${FE_PATH} --context "C" --release-job example checks="Checks + builds"`,
        `--workflow ${FE_PATH} --context "C" --release x --release-job example checks="Checks + builds"`,
        `--workflow ${FE_PATH} --context "C" Checks="Checks + builds"`,
        `--workflow ${FE_PATH} --context "C" --what checks="Checks + builds"`,
      ]) {
        const result = lookup(args);
        assert.equal(result.status, 2, `${args}\n${show(result)}`);
        assert.equal(result.stdout, '', args);
      }
    });
  });
});

// ---------------------------------------------------------------------------------------------
// The gates
// ---------------------------------------------------------------------------------------------

/** The gate step of `text` run with the jobs' results and Detect's outputs given. */
function gate(text, values) {
  const step = stepOf(text, 'gate', 'Evaluate job results');
  const all = {
    'github.event_name': 'push',
    'github.server_url': 'https://ci.example',
    'github.repository': REPO,
    'needs.changes.result': 'success',
    'needs.changes.outputs.pr_run': RUN,
    ...values,
  };
  return runBash(step.run, {
    env: Object.fromEntries(
      Object.entries(step.env).map(([key, value]) => [key, resolve(value, all)]),
    ),
    timeout: TIMEOUT,
  });
}

/** Frontend CI's results: each job `skipped` and reused unless the case says otherwise. */
const feResults = (over = {}) => ({
  'needs.changes.outputs.frontend': 'true',
  'needs.changes.outputs.example': 'true',
  'needs.checks.result': 'skipped',
  'needs.unit-tests.result': 'skipped',
  'needs.example.result': 'skipped',
  'needs.changes.outputs.reused_checks': 'true',
  'needs.changes.outputs.reused_unit': 'true',
  'needs.changes.outputs.reused_example': 'true',
  ...over,
});

describe('the gates', () => {
  it('Frontend gate: passes the jobs Detect reused when they were skipped, naming the run', () => {
    const result = gate(FE_CI, feResults());
    assert.equal(result.status, 0, show(result));
    for (const job of ['checks', 'unit-tests', 'example'])
      assert.match(
        result.stdout,
        new RegExp(`${job}: reused from https://ci\\.example/${REPO}/actions/runs/77`),
      );
  });

  it('Frontend gate: passes a run that ran every job green, and one that mixes the two', () => {
    const ran = gate(
      FE_CI,
      feResults({
        'needs.checks.result': 'success',
        'needs.unit-tests.result': 'success',
        'needs.example.result': 'success',
        'needs.changes.outputs.reused_checks': 'false',
        'needs.changes.outputs.reused_unit': 'false',
        'needs.changes.outputs.reused_example': 'false',
        'needs.changes.outputs.pr_run': '',
      }),
    );
    assert.equal(ran.status, 0, show(ran));
    const mixed = gate(
      FE_CI,
      feResults({
        'needs.example.result': 'success',
        'needs.changes.outputs.reused_example': 'false',
      }),
    );
    assert.equal(mixed.status, 0, show(mixed));
  });

  it('Frontend gate: fails a reused job that failed or ran, and a skip Detect did not reuse', () => {
    for (const [over, message] of [
      [{ 'needs.example.result': 'failure' }, /example is 'failure', but Detect reused it/],
      [{ 'needs.checks.result': 'success' }, /checks is 'success', but Detect reused it/],
      [
        { 'needs.changes.outputs.reused_unit': 'false' },
        /unit-tests is 'skipped', expected 'success'/,
      ],
      [{ 'needs.changes.outputs.reused_example': '' }, /example is 'skipped', expected 'success'/],
      [
        { 'needs.example.result': 'cancelled', 'needs.changes.outputs.reused_example': 'false' },
        /example is 'cancelled'/,
      ],
      [{ 'github.event_name': 'pull_request' }, /marked reused on a pull_request run/],
      [{ 'needs.changes.outputs.pr_run': '' }, /without a pull request run/],
      [{ 'needs.changes.result': 'failure' }, /Change detection did not succeed/],
    ]) {
      const result = gate(FE_CI, feResults(over));
      assert.equal(result.status, 1, `${JSON.stringify(over)}\n${show(result)}`);
      assert.match(result.stdout, message, show(result));
    }
  });

  it('Info gate: passes a reused skip and a green run, and fails every other result', () => {
    const info = (result, reusedChecks) =>
      gate(INFO_CI, {
        'needs.changes.outputs.info': 'true',
        'needs.checks.result': result,
        'needs.changes.outputs.reused_checks': reusedChecks,
      });
    assert.equal(info('skipped', 'true').status, 0);
    assert.equal(info('success', 'false').status, 0);
    assert.equal(info('success', '').status, 0);
    for (const [result, reusedChecks] of [
      ['skipped', 'false'],
      ['skipped', ''],
      ['failure', 'true'],
      ['success', 'true'],
      ['failure', 'false'],
    ])
      assert.equal(info(result, reusedChecks).status, 1, `${result}/${reusedChecks}`);
  });
});

// ---------------------------------------------------------------------------------------------
// The structure the lookups rely on
// ---------------------------------------------------------------------------------------------

describe('the structure the reuse relies on', () => {
  const lookups = [
    ['fe-ci.yml', FE_CI, FE_PATH],
    ['info-ci.yml', INFO_CI, INFO_PATH],
  ];

  it('asks for the jobs by the names they have, and skips each on its own flag', () => {
    for (const [name, text, file] of lookups) {
      const workflow = yaml.load(text);
      const call = lookupCall(text);
      assert.equal(call.workflow, file, name);
      assert.ok(Object.keys(call.jobs).length > 0, name);
      for (const [key, jobName] of Object.entries(call.jobs)) {
        const flag = `needs.changes.outputs.reused_${key} != 'true'`;
        const jobs = Object.entries(workflow.jobs).filter(([, job]) =>
          String(job.if ?? '').includes(flag),
        );
        assert.equal(jobs.length, 1, `${name}: one job's if: carries ${flag}`);
        const [id, job] = jobs[0];
        assert.equal(job.name, jobName, `${name}: the lookup asks for ${id} as '${jobName}'`);
        assert.equal(
          workflow.jobs.changes.outputs[`reused_${key}`],
          `\${{ steps.detect.outputs.reused_${key} }}`,
          name,
        );
      }
      assert.equal(workflow.jobs.changes.outputs.pr_run, '${{ steps.detect.outputs.pr_run }}');
      assert.equal(workflow.jobs.changes.outputs.tree, '${{ steps.detect.outputs.tree }}');
      // Every work job is one the lookup asks for, so none is skipped on a flag it never gets.
      const work = Object.keys(workflow.jobs).filter((id) => !['changes', 'gate'].includes(id));
      assert.equal(work.length, Object.keys(call.jobs).length, `${name}: ${work}`);
    }
  });

  it('reads its record in the context the pull request run writes it in, one per workflow', () => {
    const contexts = lookups.map(([name, text]) => {
      const context = lookupCall(text).context;
      assert.equal(context, postedContext(text, 'Post the tree'), name);
      return context;
    });
    contexts.push(postedContext(BE_CI, 'Post the fingerprint'));
    assert.equal(new Set(contexts).size, contexts.length, contexts.join(', '));
  });

  it('ties the Example job alone to the release, which it takes from Detect', () => {
    const call = lookupCall(FE_CI);
    assert.deepEqual(call.releaseJobs, ['example']);
    assert.deepEqual(lookupCall(INFO_CI).releaseJobs, []);
    const step = stepOf(FE_CI, 'example', 'The previous published zip');
    assert.equal(step.env.RELEASE_TAG, '${{ needs.changes.outputs.release_tag }}');
    assert.equal(step.env.REL, '${{ needs.changes.outputs.rel }}');
    // The Example step lists the releases itself only when Detect could not read them (`rel`
    // unknown, which nothing reuses); scripts/release-workflows.test.mjs runs both paths.
    const fallback = /^if \[ "\$rel" = "unknown" \]; then\n[\s\S]*?^fi$/m.exec(step.run)?.[0];
    assert.ok(fallback, 'the Example step has its fallback for a release Detect could not read');
    assert.equal(step.run.split('releases?').length - 1, 1, 'one listing of the releases');
    assert.match(fallback, /releases\?/, 'the Example step lists releases only in its fallback');
    const changes = yaml.load(FE_CI).jobs.changes;
    assert.equal(changes.outputs.release_tag, '${{ steps.detect.outputs.release_tag }}');
    assert.equal(changes.outputs.rel, '${{ steps.detect.outputs.rel }}');
  });

  it('gives statuses: write and actions: read to the Detect jobs alone', () => {
    for (const [name, text] of [
      ['be-ci.yml', BE_CI],
      ['fe-ci.yml', FE_CI],
      ['info-ci.yml', INFO_CI],
    ]) {
      const workflow = yaml.load(text);
      assert.deepEqual(workflow.permissions, { contents: 'read' }, name);
      assert.deepEqual(
        workflow.jobs.changes.permissions,
        { contents: 'read', statuses: 'write', 'pull-requests': 'read', actions: 'read' },
        name,
      );
      for (const [id, job] of Object.entries(workflow.jobs)) {
        if (id === 'changes') continue;
        const permissions = job.permissions ?? {};
        assert.ok(
          !['statuses', 'actions', 'pull-requests'].some((scope) => scope in permissions),
          `${name}: job ${id} holds ${JSON.stringify(permissions)}`,
        );
      }
    }
  });

  it('posts only from a pull request of this repository, and never fails the job for it', () => {
    for (const [text, step] of [
      [FE_CI, 'Post the tree'],
      [INFO_CI, 'Post the tree'],
      [BE_CI, 'Post the fingerprint'],
    ]) {
      const posting = stepOf(text, 'changes', step);
      assert.equal(posting['continue-on-error'], true, step);
      assert.match(posting.if, /github\.event_name == 'pull_request'/);
      assert.match(
        posting.if,
        /github\.event\.pull_request\.head\.repo\.full_name == github\.repository/,
      );
    }
  });

  it("skips Backend CI's suites on `tested` and its generated country never", () => {
    const jobs = yaml.load(BE_CI).jobs;
    for (const id of ['unit-tests', 'integration-tests'])
      assert.match(String(jobs[id].if), /needs\.changes\.outputs\.tested != 'true'/, id);
    assert.doesNotMatch(String(jobs['generated-country'].if), /tested/);
  });

  it('runs the guard tests on a change to .github/scripts/, on a pull request and on main', () => {
    const rule = (text, input) => {
      const detect = stepRun(text, { job: 'changes', step: 'Detect' });
      const match = new RegExp(`grep -qE '([^']*)' <<< "\\$${input}"`).exec(detect);
      return match?.[1] ?? /^\s*pattern='([^']*)'$/m.exec(detect)?.[1];
    };
    const local = (name) => new RegExp(`^${name}='([^']*)'$`, 'm').exec(VERIFY_LOCAL)?.[1];
    for (const expression of [
      rule(FE_CI, 'relevant'),
      rule(INFO_CI, 'changed'),
      local('ADMIN_RULE'),
      local('INFO_RULE'),
    ]) {
      assert.ok(expression, 'a rule is found');
      assert.match(SCRIPT_PATH, new RegExp(expression), expression);
    }
    for (const text of [FE_CI, INFO_CI]) {
      const globs = yaml.load(text).on.push.paths;
      assert.ok(
        globs.some((glob) => !glob.startsWith('!') && globToRegExp(glob).test(SCRIPT_PATH)),
        globs.join(' '),
      );
    }
  });
});
