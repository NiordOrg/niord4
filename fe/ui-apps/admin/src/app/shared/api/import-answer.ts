// What the backend answers to an upload that starts an import job.

/** How the answer to one uploaded file begins when its import job started. */
export const JOB_STARTED = "Started batch job '";

/** The line the answer to a batch set holds for each job it starts. */
const JOB_SCHEDULED = /^Scheduling batch job /m;

/**
 * Whether the answer says that a job was started. An answer with status 200 may also report that
 * none was, so the status alone does not tell.
 */
export function startedJob(answer: string): boolean {
  return answer.startsWith(JOB_STARTED) || JOB_SCHEDULED.test(answer);
}
