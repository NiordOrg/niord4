import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { bumpMergeJob, ciWorkflow } from './lib/ci-workflow.mjs';
import { imageWorkflow } from './lib/image-workflow.mjs';
import { compileList, readIncludeList } from './lib/include.mjs';
import { requireFromBase } from './test-fixtures/base-modules.mjs';
import {
  evaluate,
  evaluateJob,
  needsChain,
  STATUS_FUNCTION,
} from './test-fixtures/workflow-condition.mjs';
import { runBash } from '../fe/scripts/workflow-step.mjs';

const yaml = requireFromBase('js-yaml');

const KIT = path.dirname(fileURLToPath(import.meta.url));
/** ci.yml as init writes it, the bump-merge job in it, the country's code still a slot. */
const CI_TEXT = ciWorkflow(KIT);
const CI = yaml.load(CI_TEXT);
/** image.yml as init writes it, both build jobs in it. */
const IMAGE = yaml.load(imageWorkflow(KIT));
const BASE_BUMP = yaml.load(fs.readFileSync(path.join(KIT, 'templates', 'base-bump.yml'), 'utf8'));

const REPO = 'o/r';
/** The commit pushed to main, or given to Image. */
const S = '5'.repeat(40);
/** The head of the pull request S merged. */
const H = '6'.repeat(40);
const TREE = 'a'.repeat(40);
const OTHER_TREE = 'b'.repeat(40);
const TESTS = 'Unit + integration tests';
const FRONTEND = 'Frontend (set-up, test, lint, build)';
const TAIL = 'Hand a green base bump to the merge';
const DETECT = 'Tested already';

/** A step of a parsed workflow's job by its name. */
const stepOf = (workflow, job, name) => {
  const found = workflow.jobs[job].steps.filter((step) => step.name === name);
  assert.equal(found.length, 1, `${job}: ${name}`);
  return found[0];
};
const DETECT_RUN = stepOf(CI, 'detect', 'Look for a green dispatched run of this tree').run;
const GATE_RUN = stepOf(IMAGE, 'gate', 'Check the commit').run;
const TAIL_RUN = stepOf(CI, 'bump-merge', 'Dispatch the merge').run;

/** The tested-tree rule as a run block holds it: its comment and the function. */
const ruleOf = (run) => /# tested <commit>:[\s\S]*?\ntested\(\) \{\n[\s\S]*?\n\}\n/.exec(run)?.[0];

/** A CI run's line as the rule's query prints it. */
const runLine = ({
  id = 900,
  workflow = '.github/workflows/ci.yml',
  event = 'workflow_dispatch',
  sha = H,
  repo = REPO,
  status = 'completed',
  conclusion = 'success',
} = {}) => `${id}\t${workflow}\t${event}\t${sha}\t${repo}\t${status}\t${conclusion}\n`;

/** A run's jobs as the rule's query prints them: name, status, conclusion. */
const jobLines = (jobs) => jobs.map((job) => `${job.join('\t')}\n`).join('');
const GREEN_JOBS = [
  [DETECT, 'completed', 'skipped'],
  [TESTS, 'completed', 'success'],
  [FRONTEND, 'completed', 'success'],
  [TAIL, 'completed', 'success'],
];

/**
 * gh's answers to the rule for the commit `sha`: its tree, the pull request it merged (head H),
 * H's tree, the dispatched runs of each and the jobs of run 900. `over` replaces an answer by its
 * key.
 */
function ruleAnswers(sha, over = {}) {
  const answers = {
    tree: { match: `api repos/o/r/git/commits/${sha} --jq .tree.sha`, out: `${TREE}\n` },
    pulls: {
      match: `api repos/o/r/commits/${sha}/pulls --jq *`,
      out: `true\tmain\t${REPO}\t${H}\n`,
    },
    headTree: { match: `api repos/o/r/git/commits/${H} --jq .tree.sha`, out: `${TREE}\n` },
    ownRuns: {
      match: `api repos/o/r/actions/runs?head_sha=${sha}&event=workflow_dispatch&per_page=100 --jq *`,
      out: '',
    },
    headRuns: {
      match: `api repos/o/r/actions/runs?head_sha=${H}&event=workflow_dispatch&per_page=100 --jq *`,
      out: runLine(),
    },
    jobs: {
      match: 'api repos/o/r/actions/runs/900/jobs?per_page=100 --jq *',
      out: jobLines(GREEN_JOBS),
    },
    ...over,
  };
  return Object.values(answers);
}

/** detect's step on a push of S, gh answering `answers`. */
const detect = (answers, env = {}) =>
  runBash(DETECT_RUN, { env: { SHA: S, REPO, GH_TOKEN: 't', ...env }, fakes: { gh: answers } });

describe("ci.yml: the template's shape", () => {
  it('has detect first, the two test jobs after it and the bump-merge job last', () => {
    assert.deepEqual(Object.keys(CI.jobs), ['detect', 'tests', 'frontend', 'bump-merge']);
    assert.equal(CI.jobs.detect.name, DETECT);
    assert.equal(CI.jobs.tests.name, TESTS);
    assert.equal(CI.jobs.frontend.name, FRONTEND);
    assert.equal(CI.jobs['bump-merge'].name, TAIL);
  });

  it('takes workflow_dispatch with no inputs, so a dispatch always runs the whole suite', () => {
    assert.ok(Object.hasOwn(CI.on, 'workflow_dispatch'));
    assert.equal(CI.on.workflow_dispatch, null);
  });

  it('runs every run block strict, with no expression inside', () => {
    for (const [job, { steps }] of Object.entries(CI.jobs))
      for (const step of steps.filter((s) => s.run !== undefined)) {
        assert.ok(step.run.startsWith('set -euo pipefail\n'), `${job}: ${step.name}`);
        assert.ok(!step.run.includes('${{'), `${job}: ${step.name}`);
      }
  });

  it('gives detect no checkout and reading permissions only', () => {
    assert.deepEqual(CI.jobs.detect.permissions, {
      contents: 'read',
      actions: 'read',
      'pull-requests': 'read',
    });
    assert.ok(CI.jobs.detect.steps.every((step) => step.uses === undefined));
    assert.deepEqual(CI.jobs.detect.outputs, { tested: '${{ steps.detect.outputs.tested }}' });
    assert.equal(CI.jobs.detect.steps[0].id, 'detect');
  });

  it('names in the rule the two test jobs ci.yml has', () => {
    const rule = ruleOf(DETECT_RUN);
    assert.ok(rule);
    assert.ok(rule.includes(`'${CI.jobs.tests.name}'`));
    assert.ok(rule.includes(`'${CI.jobs.frontend.name}'`));
  });

  it('holds the same rule, word for word, in image.yml’s gate job', () => {
    assert.ok(ruleOf(GATE_RUN));
    assert.equal(ruleOf(GATE_RUN), ruleOf(DETECT_RUN));
  });

  it('is in the kit package with its bump-merge job, by kit-include.json’s templates/**', () => {
    const selects = compileList(readIncludeList(path.join(KIT, 'kit-include.json')));
    assert.ok(selects('templates/ci.yml'));
    assert.ok(selects('templates/ci-bump-merge-job.yml'));
    assert.ok(selects('lib/ci-workflow.mjs'));
  });

  it('writes the bump-merge job once, at the line the template keeps for it', () => {
    const raw = fs.readFileSync(path.join(KIT, 'templates', 'ci.yml'), 'utf8');
    const line = '  # The bump-merge job: written here by init from ci-bump-merge-job.yml.\n';
    assert.equal(raw.split(line).length - 1, 1);
    assert.ok(CI_TEXT.includes(bumpMergeJob(KIT)));
    assert.ok(!CI_TEXT.includes(line));
  });
});

describe('ci.yml: when detect runs, and when the test jobs skip', () => {
  const PUSH = { 'github.event_name': 'push', 'github.run_attempt': '1' };

  it('runs detect on the first attempt of a push only', () => {
    assert.equal(evaluate(CI.jobs.detect.if, PUSH), true);
    assert.equal(evaluate(CI.jobs.detect.if, { ...PUSH, 'github.run_attempt': '2' }), false);
    for (const event of ['pull_request', 'workflow_dispatch'])
      assert.equal(evaluate(CI.jobs.detect.if, { ...PUSH, 'github.event_name': event }), false);
  });

  for (const job of ['tests', 'frontend'])
    it(`runs ${job} unless detect said tested, also when detect was skipped or failed`, () => {
      assert.equal(CI.jobs[job].needs, 'detect');
      const when = (tested, detect) =>
        evaluateJob(CI, job, { 'needs.detect.outputs.tested': tested }, { detect });
      assert.equal(when('', 'skipped'), true, 'skipped');
      // A failure under continue-on-error: evaluateJob also holds that the answer is the same
      // whether GitHub reports it as failure or as success.
      assert.equal(when('', 'failure'), true, 'failed');
      assert.equal(when('', 'success'), true, 'an empty output');
      assert.equal(when('false', 'success'), true, 'false');
      assert.equal(when('true', 'success'), false, 'tested');
    });

  it('lets detect alone fail without failing the run, so the test jobs decide it', () => {
    // A push run must be green for the Image workflow when both test jobs pass, even when detect
    // failed or lost its runner; a test job that may fail without failing the run would let a red
    // suite through.
    const tolerant = Object.entries(CI.jobs)
      .filter(([, definition]) => definition['continue-on-error'] !== undefined)
      .map(([name, definition]) => [name, definition['continue-on-error']]);
    assert.deepEqual(tolerant, [['detect', true]]);
  });
});

describe('the kit’s workflows: a skip upstream does not skip a job meant to run', () => {
  // GitHub's implicit `success()` covers every job in the needs chain: a job that may run after a
  // skipped or failed need (its condition holds a status function) passes that skip on to every
  // job after it whose condition holds none. So a job that needs such a job holds one too. So does
  // a job after one with `continue-on-error: true`: how GitHub reports that job's failure to the
  // jobs after it is not something a condition may rest on.
  const WORKFLOWS = {
    'ci.yml': CI,
    'image.yml': IMAGE,
    'base-bump.yml': BASE_BUMP,
    'pack.yml': yaml.load(fs.readFileSync(path.join(KIT, 'templates', 'pack.yml'), 'utf8')),
  };
  for (const [file, workflow] of Object.entries(WORKFLOWS))
    it(`holds a status function in every job of ${file} after one that runs past a skip`, () => {
      for (const [job, { if: condition }] of Object.entries(workflow.jobs)) {
        const pastSkip = needsChain(workflow, job).filter(
          (need) =>
            STATUS_FUNCTION.test(String(workflow.jobs[need].if ?? '')) ||
            workflow.jobs[need]['continue-on-error'] === true,
        );
        if (pastSkip.length > 0)
          assert.match(String(condition ?? ''), STATUS_FUNCTION, `${job} after ${pastSkip}`);
      }
    });
});

describe('ci.yml: Tested already', () => {
  const tested = (result) => {
    assert.equal(result.status, 0, result.stdout + result.stderr);
    assert.match(result.summary, /^Tested already: (true|false)\. /);
    return result.outputs.tested;
  };

  it('says true for a green dispatched run of the merged head with the same tree', () => {
    const result = detect(ruleAnswers(S));
    assert.equal(tested(result), 'true');
    assert.match(result.summary, /CI run 900, dispatched on a commit with this commit's tree/);
  });

  it('says true for a green dispatched run of the pushed commit itself', () => {
    const result = detect(
      ruleAnswers(S, {
        pulls: { match: `api repos/o/r/commits/${S}/pulls --jq *`, out: '' },
        ownRuns: {
          match: `api repos/o/r/actions/runs?head_sha=${S}&event=workflow_dispatch&per_page=100 --jq *`,
          out: runLine({ sha: S }),
        },
      }),
    );
    assert.equal(tested(result), 'true');
  });

  const NOT = [
    [
      'a pull request head with another tree',
      {
        headTree: {
          match: `api repos/o/r/git/commits/${H} --jq .tree.sha`,
          out: `${OTHER_TREE}\n`,
        },
      },
      /has another tree than/,
    ],
    ['a red run', { headRuns: { out: runLine({ conclusion: 'failure' }) } }, /completed\/failure/],
    ['a cancelled run', { headRuns: { out: runLine({ conclusion: 'cancelled' }) } }, /cancelled/],
    [
      'a run in progress',
      { headRuns: { out: runLine({ status: 'in_progress', conclusion: '' }) } },
      /in_progress\/none/,
    ],
    [
      'a run re-run red after a green attempt (its conclusion is the latest attempt’s)',
      { headRuns: { out: runLine({ conclusion: 'failure' }) } },
      /not completed and green/,
    ],
    [
      'a run of another workflow',
      { headRuns: { out: runLine({ workflow: '.github/workflows/base-bump.yml' }) } },
      /no run of ci\.yml was dispatched/,
    ],
    ['a pull request run', { headRuns: { out: runLine({ event: 'pull_request' }) } }, /no run/],
    [
      'a push run, which may itself have skipped',
      { headRuns: { out: runLine({ event: 'push' }) } },
      /no run/,
    ],
    [
      'a run of another head repository',
      { headRuns: { out: runLine({ repo: 'fork/r' }) } },
      /no run/,
    ],
    ['a run on another commit', { headRuns: { out: runLine({ sha: S }) } }, /no run/],
    [
      'a run whose frontend job was skipped',
      {
        jobs: {
          out: jobLines([
            [TESTS, 'completed', 'success'],
            [FRONTEND, 'completed', 'skipped'],
          ]),
        },
      },
      /no green Unit \+ integration tests and Frontend jobs/,
    ],
    [
      'a run without its tests job',
      { jobs: { out: jobLines([[FRONTEND, 'completed', 'success']]) } },
      /no green/,
    ],
    [
      'a pull request not merged',
      { pulls: { out: `false\tmain\t${REPO}\t${H}\n` } },
      /no run of ci\.yml was dispatched/,
    ],
    [
      'a pull request into another branch',
      { pulls: { out: `true\trelease\t${REPO}\t${H}\n` } },
      /no run of ci\.yml was dispatched/,
    ],
    [
      "a fork's pull request",
      { pulls: { out: `true\tmain\tfork/r\t${H}\n` } },
      /no run of ci\.yml was dispatched/,
    ],
    [
      'gh failing on the tree',
      { tree: { exit: 1, err: 'HTTP 502' } },
      /the tree of 5+ could not be read/,
    ],
    ['gh failing on the pull requests', { pulls: { exit: 1 } }, /could not be listed/],
    ['gh failing on the runs', { headRuns: { exit: 1 } }, /the runs on 6+ could not be listed/],
    ['gh failing on the jobs', { jobs: { exit: 1 } }, /the jobs of CI run 900 could not be read/],
    ['a tree that is no tree', { tree: { out: 'null\n' } }, /could not be read/],
  ];
  for (const [what, over, why] of NOT)
    it(`says false, exiting 0, for ${what}`, () => {
      const base = Object.fromEntries(
        ruleAnswers(S).map((answer, i) => [
          ['tree', 'pulls', 'headTree', 'ownRuns', 'headRuns', 'jobs'][i],
          answer,
        ]),
      );
      const merged = Object.fromEntries(
        Object.entries(base).map(([key, answer]) => [key, { ...answer, ...(over[key] ?? {}) }]),
      );
      const result = detect(Object.values(merged));
      assert.equal(tested(result), 'false');
      assert.match(result.summary, why);
      assert.match(result.summary, /both test jobs run\.\n$/);
    });

  it('says false for a commit that is not a commit, asking gh nothing', () => {
    const result = detect(ruleAnswers(S), { SHA: 'HEAD' });
    assert.equal(tested(result), 'false');
    assert.deepEqual(result.calls, []);
  });
});

describe('image.yml: the gate', () => {
  const M = S;
  const gate = (env, answers) =>
    runBash(GATE_RUN, {
      env: { COMMIT: M, WORKFLOW_RUN_SHA: '', SHA: '7'.repeat(40), REPO, GH_TOKEN: 't', ...env },
      fakes: { gh: answers },
    });
  const COMPARE = (status, exit = 0) => ({
    match: `api repos/o/r/compare/${M}...main --jq .status`,
    out: `${status}\n`,
    exit,
  });

  it('takes the dispatch inputs commit and reason, both optional', () => {
    assert.deepEqual(Object.keys(IMAGE.on), ['workflow_dispatch']);
    const { inputs } = IMAGE.on.workflow_dispatch;
    assert.deepEqual(Object.keys(inputs), ['commit', 'reason']);
    for (const input of Object.values(inputs)) {
      assert.equal(input.required, false);
      assert.equal(input.default, '');
    }
  });

  it('decides the commit both build jobs check out, with no checkout and reading permissions only', () => {
    assert.deepEqual(Object.keys(IMAGE.jobs), ['gate', 'frontend', 'backend', 'app-image', 'push']);
    assert.deepEqual(IMAGE.jobs.gate.permissions, {
      contents: 'read',
      actions: 'read',
      'pull-requests': 'read',
    });
    assert.ok(IMAGE.jobs.gate.steps.every((step) => step.uses === undefined));
    assert.deepEqual(IMAGE.jobs.gate.outputs, { commit: '${{ steps.gate.outputs.commit }}' });
    for (const job of ['frontend', 'backend']) {
      assert.equal(IMAGE.jobs[job].needs, 'gate', job);
      const checkouts = IMAGE.jobs[job].steps.filter((step) =>
        step.uses?.startsWith('actions/checkout@'),
      );
      assert.equal(checkouts.length, 1, job);
      assert.deepEqual(checkouts[0].with, {
        ref: '${{ needs.gate.outputs.commit }}',
        'persist-credentials': false,
      });
    }
    // The image job needs the gate too, so the image it makes is labelled with the commit built;
    // past the gate, no job reads the run's own commit.
    assert.deepEqual(IMAGE.jobs['app-image'].needs, ['gate', 'frontend', 'backend']);
    for (const [job, { steps }] of Object.entries(IMAGE.jobs).filter(([name]) => name !== 'gate'))
      for (const step of steps)
        for (const [key, value] of Object.entries(step.env ?? {}))
          assert.doesNotMatch(
            String(value),
            /github\.sha|workflow_run\.head_sha/,
            `${job}: ${step.name ?? step.uses}: ${key} is not the gate's commit`,
          );
  });

  it('builds a commit on main whose tree a green dispatched CI run tested', () => {
    const result = gate({}, [COMPARE('ahead'), ...ruleAnswers(M)]);
    assert.equal(result.status, 0, result.stdout + result.stderr);
    assert.deepEqual(result.outputs, { commit: M });
    assert.match(result.summary, /CI run 900 tested green/);
  });

  it('builds the tip of main itself', () => {
    const result = gate({}, [COMPARE('identical'), ...ruleAnswers(M)]);
    assert.deepEqual(result.outputs, { commit: M });
  });

  for (const [what, answers, message] of [
    ['a commit not on main', [COMPARE('diverged'), ...ruleAnswers(M)], /is not on main/],
    ['a commit ahead of main', [COMPARE('behind'), ...ruleAnswers(M)], /is not on main/],
    ['a comparison GitHub refuses', [COMPARE('', 1), ...ruleAnswers(M)], /could not be compared/],
    [
      'a commit whose tree has no green CI run',
      [
        COMPARE('ahead'),
        ...ruleAnswers(M, {
          headRuns: {
            match: `api repos/o/r/actions/runs?head_sha=${H}&event=workflow_dispatch&per_page=100 --jq *`,
            out: runLine({ conclusion: 'failure' }),
          },
        }),
      ],
      /is not tested: CI run 900 .* not completed and green\. Nothing is built\./,
    ],
    [
      'a commit whose tree differs from the tested head’s',
      [
        COMPARE('ahead'),
        ...ruleAnswers(M, {
          headTree: {
            match: `api repos/o/r/git/commits/${H} --jq .tree.sha`,
            out: `${OTHER_TREE}\n`,
          },
        }),
      ],
      /is not tested: the head of the pull request/,
    ],
  ])
    it(`refuses ${what}, building nothing`, () => {
      const result = gate({}, answers);
      assert.equal(result.status, 1, result.stdout + result.stderr);
      assert.match(result.stdout, message);
      assert.deepEqual(result.outputs, {});
    });

  // GitHub's list of the pull requests a commit merged, empty for the first `late` askings and then
  // listing the pull request of head H; the fake keeps its count in its own folder. The sleep is
  // faked, and its calls are counted.
  const late = (emptyFor) => ({
    match: `api repos/o/r/commits/${M}/pulls --jq *`,
    script: [
      '    n=$(cat "$FAKE_BIN/askings" 2> /dev/null || echo 0)',
      '    echo $((n + 1)) > "$FAKE_BIN/askings"',
      `    [ "$n" -lt ${emptyFor} ] || printf 'true\\tmain\\t${REPO}\\t${H}\\n'`,
    ].join('\n'),
  });
  const SLEEP = { sleep: [{ match: '12' }] };
  const lateAnswers = (askings) => {
    const answers = ruleAnswers(M);
    answers[1] = late(askings);
    return [COMPARE('ahead'), ...answers];
  };
  const slept = (result) => result.calls.filter((call) => call.startsWith('sleep ')).length;

  it('asks again while GitHub lists no merged pull request for the commit yet, then builds', () => {
    const result = runBash(GATE_RUN, {
      env: { COMMIT: M, WORKFLOW_RUN_SHA: '', SHA: '7'.repeat(40), REPO, GH_TOKEN: 't' },
      fakes: { gh: lateAnswers(2), ...SLEEP },
    });
    assert.equal(result.status, 0, result.stdout + result.stderr);
    assert.deepEqual(result.outputs, { commit: M });
    assert.equal(slept(result), 2, result.calls.join('\n'));
    assert.match(
      result.stdout,
      /lists no merged pull request for 5+ yet: asking again in 12 seconds \(1 of 5\)/,
    );
  });

  it('stops asking after five more askings, about a minute, building nothing', () => {
    const result = runBash(GATE_RUN, {
      env: { COMMIT: M, WORKFLOW_RUN_SHA: '', SHA: '7'.repeat(40), REPO, GH_TOKEN: 't' },
      fakes: { gh: lateAnswers(99), ...SLEEP },
    });
    assert.equal(result.status, 1, result.stdout + result.stderr);
    assert.equal(slept(result), 5, result.calls.join('\n'));
    assert.match(result.stdout, /::error::5+ is not tested: no run of ci\.yml was dispatched/);
    assert.deepEqual(result.outputs, {});
  });

  it('does not wait for a commit that is itself the tested head, nor for a pull request listed', () => {
    const own = runBash(GATE_RUN, {
      env: { COMMIT: M, WORKFLOW_RUN_SHA: '', SHA: '7'.repeat(40), REPO, GH_TOKEN: 't' },
      fakes: {
        gh: [
          COMPARE('identical'),
          ...ruleAnswers(M, {
            pulls: { match: `api repos/o/r/commits/${M}/pulls --jq *`, out: '' },
            ownRuns: {
              match: `api repos/o/r/actions/runs?head_sha=${M}&event=workflow_dispatch&per_page=100 --jq *`,
              out: runLine({ sha: M }),
            },
          }),
        ],
        ...SLEEP,
      },
    });
    assert.equal(own.status, 0, own.stdout + own.stderr);
    assert.deepEqual(own.outputs, { commit: M });
    assert.equal(slept(own), 0, own.calls.join('\n'));
    const red = runBash(GATE_RUN, {
      env: { COMMIT: M, WORKFLOW_RUN_SHA: '', SHA: '7'.repeat(40), REPO, GH_TOKEN: 't' },
      fakes: {
        gh: [
          COMPARE('ahead'),
          ...ruleAnswers(M, {
            headRuns: {
              match: `api repos/o/r/actions/runs?head_sha=${H}&event=workflow_dispatch&per_page=100 --jq *`,
              out: runLine({ conclusion: 'failure' }),
            },
          }),
        ],
        ...SLEEP,
      },
    });
    assert.equal(red.status, 1, red.stdout + red.stderr);
    assert.equal(slept(red), 0, red.calls.join('\n'));
  });

  it('leaves the asking again to the gate: detect never waits on an ordinary push', () => {
    assert.doesNotMatch(DETECT_RUN, /\bsleep\b/);
    assert.doesNotMatch(ruleOf(GATE_RUN), /\bsleep\b/);
    const result = runBash(DETECT_RUN, {
      env: { SHA: S, REPO, GH_TOKEN: 't' },
      fakes: {
        gh: ruleAnswers(S, {
          pulls: { match: `api repos/o/r/commits/${S}/pulls --jq *`, out: '' },
        }),
        ...SLEEP,
      },
    });
    assert.equal(result.status, 0, result.stdout + result.stderr);
    assert.equal(result.outputs.tested, 'false');
    assert.equal(slept(result), 0, result.calls.join('\n'));
  });

  it('refuses a commit that is not 40-hex, asking gh nothing and echoing nothing of it', () => {
    const result = gate({ COMMIT: 'main; echo ::warning::x' }, []);
    assert.equal(result.status, 1);
    assert.deepEqual(result.calls, []);
    assert.doesNotMatch(result.stdout, /echo/);
    assert.deepEqual(result.outputs, {});
  });

  it('builds the commit the run is on when none is given, asking gh nothing', () => {
    const result = gate({ COMMIT: '' }, []);
    assert.equal(result.status, 0, result.stdout + result.stderr);
    assert.deepEqual(result.outputs, { commit: '7'.repeat(40) });
    assert.deepEqual(result.calls, []);
    const triggered = gate({ COMMIT: '', WORKFLOW_RUN_SHA: '8'.repeat(40) }, []);
    assert.deepEqual(triggered.outputs, { commit: '8'.repeat(40) });
  });
});

describe('ci.yml: the bump-merge job', () => {
  const JOB = CI.jobs['bump-merge'];
  const WHEN = {
    'vars.NIORD_BUMP_AUTO_MERGE': 'true',
    'github.event_name': 'workflow_dispatch',
    'github.actor': 'github-actions[bot]',
    'github.ref_name': 'base-bump/4.0.110',
  };

  it('needs both test jobs, may dispatch and read pull requests only, and checks nothing out', () => {
    assert.deepEqual(JOB.needs, ['tests', 'frontend']);
    assert.deepEqual(JOB.permissions, { actions: 'write', 'pull-requests': 'read' });
    assert.deepEqual(
      JOB.steps.map((step) => step.name),
      ['Dispatch the merge'],
    );
    assert.ok(JOB.steps.every((step) => step.uses === undefined));
    assert.doesNotMatch(TAIL_RUN, /\bnode\b|\bnpm\b|\bgit\b /);
  });

  // A dispatched run as GitHub runs it: detect skipped (it runs on a push only), both test jobs
  // green.
  const GREEN = { detect: 'skipped', tests: 'success', frontend: 'success' };
  const runs = (context, results = GREEN) => evaluateJob(CI, 'bump-merge', context, results);

  it('runs on the Base bump workflow’s dispatch on a base-bump/ branch, in a repository that switched it on', () => {
    assert.deepEqual(needsChain(CI, 'bump-merge').sort(), ['detect', 'frontend', 'tests']);
    assert.equal(runs(WHEN), true);
    // GitHub compares without regard to case; the step holds the value to `true` itself.
    assert.equal(runs({ ...WHEN, 'vars.NIORD_BUMP_AUTO_MERGE': 'TRUE' }), true);
    for (const [what, over] of [
      ['the variable unset', { 'vars.NIORD_BUMP_AUTO_MERGE': '' }],
      ['the variable false', { 'vars.NIORD_BUMP_AUTO_MERGE': 'false' }],
      ['the variable yes', { 'vars.NIORD_BUMP_AUTO_MERGE': 'yes' }],
      ['a push', { 'github.event_name': 'push' }],
      ['a pull request', { 'github.event_name': 'pull_request' }],
      ["a person's dispatch", { 'github.actor': 'someone' }],
      ['main', { 'github.ref_name': 'main' }],
      ['another branch', { 'github.ref_name': 'feature/base-bump/x' }],
    ])
      assert.equal(runs({ ...WHEN, ...over }), false, what);
  });

  for (const [what, results] of [
    ['a red tests job', { ...GREEN, tests: 'failure' }],
    ['a red frontend job', { ...GREEN, frontend: 'failure' }],
    ['a skipped tests job', { ...GREEN, tests: 'skipped' }],
    ['a skipped frontend job', { ...GREEN, frontend: 'skipped' }],
    ['a cancelled tests job', { ...GREEN, tests: 'cancelled' }],
  ])
    it(`does not run after ${what}`, () => {
      assert.equal(runs(WHEN, results), false);
    });

  it('runs also when detect ran and found nothing tested, or failed', () => {
    assert.equal(runs(WHEN, { ...GREEN, detect: 'success' }), true);
    assert.equal(runs(WHEN, { ...GREEN, detect: 'failure' }), true);
  });

  const LIST =
    'pr list --repo o/r --head base-bump/4.0.110 --state open --json number,headRefOid,isCrossRepository --jq *';
  const tail = (env, list = `12\t${H}\n`) =>
    runBash(TAIL_RUN, {
      env: {
        AUTO_MERGE: 'true',
        HEAD_REF: 'base-bump/4.0.110',
        SHA: H,
        RUN_ID: '700',
        REPO,
        GH_TOKEN: 't',
        ...env,
      },
      fakes: {
        gh: [
          { match: LIST, out: list },
          { match: 'workflow run base-bump.yml --repo o/r --ref main *' },
        ],
      },
    });

  it('dispatches base-bump.yml on main with the pull request, this run’s commit and this run', () => {
    const result = tail({});
    assert.equal(result.status, 0, result.stdout + result.stderr);
    assert.deepEqual(result.calls, [
      `gh ${LIST.replace(' --jq *', '')} --jq .[] | select(.isCrossRepository == false) | [.number, .headRefOid] | @tsv`,
      `gh workflow run base-bump.yml --repo o/r --ref main -f pr=12 -f merge=${H} -f ci_run=700`,
    ]);
    assert.match(result.summary, /pull request #12/);
  });

  it('sends base-bump.yml only the inputs it declares', () => {
    const sent = [...TAIL_RUN.matchAll(/ -f (\w+)=/g)].map(([, name]) => name);
    assert.deepEqual(sent, ['pr', 'merge', 'ci_run']);
    for (const name of sent)
      assert.ok(Object.hasOwn(BASE_BUMP.on.workflow_dispatch.inputs, name), name);
  });

  for (const [what, env, list] of [
    ['the variable not exactly true', { AUTO_MERGE: 'TRUE' }, undefined],
    ['no open pull request', {}, ''],
    ['two open pull requests', {}, `12\t${H}\n13\t${H}\n`],
    ['a pull request that moved on', {}, `12\t${S}\n`],
  ])
    it(`dispatches nothing for ${what}`, () => {
      const result = tail(env, list);
      assert.equal(result.status, 0, result.stdout + result.stderr);
      assert.ok(
        !result.calls.some((call) => call.startsWith('gh workflow run')),
        result.calls.join('\n'),
      );
      assert.match(result.stdout, /::notice::/);
    });

  for (const [what, env] of [
    ['a branch outside base-bump/', { HEAD_REF: 'main' }],
    ['a commit that is not a commit', { SHA: 'HEAD' }],
    ['a run id that is not a number', { RUN_ID: '' }],
  ])
    it(`fails for ${what}, asking gh nothing`, () => {
      const result = tail(env);
      assert.equal(result.status, 1);
      assert.deepEqual(result.calls, []);
    });
});
