/**
 * ci.yml's bump-merge job written into its template: templates/ci.yml holds one line where init
 * writes templates/ci-bump-merge-job.yml, as image.yml holds one line per build job. Read by init,
 * which prints the job for a country whose ci.yml exists and lacks it, and by lib/scaffold.mjs,
 * which fills the country's code into the workflow; a module of its own, so neither imports the
 * other.
 *
 * Node built-ins only.
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const KIT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const BUMP_MERGE_MARKER =
  '  # The bump-merge job: written here by init from ci-bump-merge-job.yml.\n';

/**
 * The bump-merge job as ci.yml's `jobs:` holds it: templates/ci-bump-merge-job.yml, a YAML
 * document of its own whose one key is the job, indented one level.
 */
export function bumpMergeJob(kit = KIT) {
  return fs
    .readFileSync(path.join(kit, 'templates', 'ci-bump-merge-job.yml'), 'utf8')
    .split('\n')
    .map((line) => (line ? `  ${line}` : line))
    .join('\n');
}

/** ci.yml: the template with the bump-merge job written into it, its slots still to fill. */
export function ciWorkflow(kit = KIT) {
  const template = fs.readFileSync(path.join(kit, 'templates', 'ci.yml'), 'utf8');
  if (!template.includes(BUMP_MERGE_MARKER))
    throw new Error('templates/ci.yml has lost its bump-merge-job line');
  // A function, so the `$` of the job's shell is never read as a replacement pattern.
  return template.replace(BUMP_MERGE_MARKER, () => bumpMergeJob(kit));
}
