#!/usr/bin/env bash
# Did the pull request that a push to main merged already run these jobs green on this very tree?
# Frontend CI's and Info CI's Detect steps ask it on a push to main; a job it answers `true` for is
# skipped there, and the workflow's gate accepts that skip and no other (fe-ci.yml's header).
#
#   bash .github/scripts/tested-by-pull-request.sh --workflow .github/workflows/fe-ci.yml \
#     --context "Frontend CI / fingerprint" [--release <identity> --release-job <key>]... \
#     <key>="<job name>"...
#
# The record it reads: the pull request run's Detect job posted, before any work job ran, one
# commit status on the pull request's head H, in the given context, with the description
#
#   tree=<the tree id of the commit the run checked out> [rel=<release identity>] run=<run id>
#
# A squash merge of H onto main at P has the tree of `git merge-tree P H`, which is the tree that
# run checked out when main did not move between the run and the merge. Equal tree ids mean equal
# files, modes and paths, the workflows and this script included, so nothing is left out.
#
# A job is reused (`reused_<key>=true`) only when every one of these holds:
#   - the event is a push and this is the run's first attempt (a dispatch or a re-run reuses nothing);
#   - the pushed commit (SHA) is the merge of exactly the pull request GitHub names for it;
#   - the newest status of the context on its head is `success`, posted by github-actions[bot],
#     and its description is in the form above;
#   - the recorded tree is the tree of the pushed commit;
#   - the run it names is this workflow's pull_request run of that head, completed, success (its
#     latest attempt, so a re-run that went red is never reused);
#   - the job of that name in the run's latest attempt concluded success: a job the pull request
#     run skipped has no result to reuse;
#   - for a job named by --release-job, the release identity given with --release (computed by the
#     caller from the release the job would read now) is a known one and equals the recorded rel.
# Every other answer, an API error or a missing permission included, is `false` with its reason:
# never a red step, never a skip without proof.
#
# Environment: EVENT, RUN_ATTEMPT, SHA (the pushed commit), REPO, and GH_TOKEN for gh; it runs in
# the repository's checkout, where git reads the commit's tree. Standard output: one `name=value`
# line for each of reused_<key>, pr_number and pr_run, for $GITHUB_OUTPUT. The reasons go to
# standard error and, as one line, to $GITHUB_STEP_SUMMARY when it is set. The exit status is 0
# whatever the answer; anything else is a usage error, and the caller then reuses nothing.
set -euo pipefail

usage() {
  echo "usage: $0 --workflow <path> --context <status context> [--release <identity> --release-job <key>]... <key>=<job name>..." >&2
  exit 2
}

workflow=""
context=""
release=""
release_given=false
declare -a keys=() names=() release_jobs=()
while [ $# -gt 0 ]; do
  case "$1" in
    --workflow) [ $# -ge 2 ] || usage; workflow=$2; shift 2 ;;
    --context) [ $# -ge 2 ] || usage; context=$2; shift 2 ;;
    --release) [ $# -ge 2 ] || usage; release=$2; release_given=true; shift 2 ;;
    --release-job) [ $# -ge 2 ] || usage; release_jobs+=("$2"); shift 2 ;;
    -*) usage ;;
    *=*)
      key=${1%%=*}
      [[ "$key" =~ ^[a-z][a-z0-9_]*$ ]] || usage
      keys+=("$key")
      names+=("${1#*=}")
      shift
      ;;
    *) usage ;;
  esac
done
[ -n "$workflow" ] && [ -n "$context" ] && [ ${#keys[@]} -gt 0 ] || usage
# The context is written into a jq string below: a quote or a backslash would change the query.
[[ "$context" != *'"'* && "$context" != *'\'* ]] || usage
for key in "${release_jobs[@]}"; do
  [[ " ${keys[*]} " == *" $key "* ]] || usage
done
if [ ${#release_jobs[@]} -gt 0 ] && ! $release_given; then usage; fi

declare -A reused=() why=()
for key in "${keys[@]}"; do
  reused[$key]=false
  why[$key]=""
done
reason=""
pr_number=""
pr_run=""
recorded_rel=""

# The checks that hold for the run as a whole. Each failure sets `reason` and returns 1. The
# function runs as an `if` condition, where `set -e` does not apply, so every command that can
# fail is checked where it stands.
the_run_tested_this_tree() {
  local tree answer n h status state creator description recorded run st cc ev path rh
  if [ "${EVENT:-}" != "push" ]; then
    reason="a ${EVENT:-unknown} run reuses nothing; only a push to main does"
    return 1
  fi
  if [ "${RUN_ATTEMPT:-}" != "1" ]; then
    reason="a re-run (attempt ${RUN_ATTEMPT:-unknown}) reuses nothing"
    return 1
  fi
  if ! tree=$(git rev-parse --verify --quiet "${SHA:-}^{tree}"); then
    reason="the tree of '${SHA:-}' cannot be read here"
    return 1
  fi
  # 1. The pull request the pushed commit merged (a squash commit maps to one merged pull request).
  if ! answer=$(gh api "repos/$REPO/commits/$SHA/pulls" \
                  --jq '[.[] | select(.merged_at != null)] | .[0] | "\(.number) \(.head.sha)"'); then
    reason="could not list the pull requests of $SHA"
    return 1
  fi
  read -r n h <<< "$answer"
  if ! [[ "${n:-}" =~ ^[0-9]+$ && "${h:-}" =~ ^[0-9a-f]{40}$ ]]; then
    reason="no merged pull request for $SHA"
    return 1
  fi
  # 2. The newest status of the context on its head (the list is newest first).
  if ! status=$(gh api "repos/$REPO/commits/$h/statuses?per_page=100" \
                  --jq "[.[] | select(.context == \"$context\")] | .[0] | \"\\(.state) \\(.creator.login) \\(.description)\""); then
    reason="could not read the statuses of #$n's head $h"
    return 1
  fi
  read -r state creator description <<< "$status"
  if [ "${state:-null}" = "null" ]; then
    reason="#$n's head $h has no '$context' status"
    return 1
  fi
  if [ "$state" != "success" ]; then
    reason="the newest '$context' status of #$n's head $h is '$state', not 'success'"
    return 1
  fi
  if [ "${creator:-}" != "github-actions[bot]" ]; then
    reason="the newest '$context' status of #$n's head $h was posted by '${creator:-}', not by github-actions[bot]"
    return 1
  fi
  recorded='^tree=([0-9a-f]{40})( rel=([0-9a-f]{40}|none|unknown))? run=([0-9]+)$'
  if ! [[ "${description:-}" =~ $recorded ]]; then
    reason="the newest '$context' status of #$n's head $h reads '${description:-}', not 'tree=<id> [rel=<id>] run=<id>'"
    return 1
  fi
  recorded=${BASH_REMATCH[1]}
  recorded_rel=${BASH_REMATCH[3]}
  run=${BASH_REMATCH[4]}
  if [ "$recorded" != "$tree" ]; then
    reason="the tree differs: #$n's run $run tested $recorded, $SHA has $tree (main moved between that run and the merge)"
    return 1
  fi
  # 3. The run the status names: this workflow's pull_request run of the head, green.
  if ! answer=$(gh api "repos/$REPO/actions/runs/$run" \
                  --jq '"\(.status) \(.conclusion) \(.event) \(.path) \(.head_sha)"'); then
    reason="could not read run $run, which the status of #$n's head names"
    return 1
  fi
  read -r st cc ev path rh <<< "$answer"
  if [ "${ev:-}" != "pull_request" ] || [ "${path:-}" != "$workflow" ] || [ "${rh:-}" != "$h" ]; then
    reason="run $run is not this workflow's pull request run of $h (${ev:-}, ${path:-}, ${rh:-})"
    return 1
  fi
  if [ "${st:-}" != "completed" ] || [ "${cc:-}" != "success" ]; then
    reason="run $run of #$n is ${st:-}/${cc:-}, not completed/success"
    return 1
  fi
  pr_number=$n
  pr_run=$run
  return 0
}

if the_run_tested_this_tree; then
  # 4. Each job in the run's latest attempt: its conclusion, by its name.
  if jobs=$(gh api "repos/$REPO/actions/runs/$pr_run/jobs?filter=latest&per_page=100" \
              --jq '.jobs[] | "\(.conclusion) \(.name)"'); then
    for i in "${!keys[@]}"; do
      key=${keys[$i]}
      name=${names[$i]}
      conclusions=()
      while read -r conclusion job_name; do
        if [ "$job_name" = "$name" ]; then conclusions+=("$conclusion"); fi
      done <<< "$jobs"
      if [ ${#conclusions[@]} -ne 1 ]; then
        why[$key]="run $pr_run has ${#conclusions[@]} jobs named '$name'"
      elif [ "${conclusions[0]}" != "success" ]; then
        why[$key]="its '$name' job is '${conclusions[0]}', not 'success'"
      else
        reused[$key]=true
      fi
    done
  else
    reason="could not read the jobs of run $pr_run"
    for key in "${keys[@]}"; do why[$key]=$reason; done
  fi
  # 5. A job that reads the release: the release it would read now must be the one the run read.
  for key in "${release_jobs[@]}"; do
    [ "${reused[$key]}" = "true" ] || continue
    if ! [[ "$release" =~ ^([0-9a-f]{40}|none)$ ]]; then
      reused[$key]=false
      why[$key]="the release it reads could not be read here ('$release')"
    elif [ -z "$recorded_rel" ]; then
      reused[$key]=false
      why[$key]="run $pr_run recorded no release"
    elif [ "$recorded_rel" != "$release" ]; then
      reused[$key]=false
      why[$key]="the release differs: run $pr_run read $recorded_rel, this run reads $release (a release came in between)"
    fi
  done
  summary="Reused from #$pr_number's run $pr_run:"
  separator=" "
  for key in "${keys[@]}"; do
    if [ "${reused[$key]}" = "true" ]; then
      summary+="$separator$key yes"
    else
      summary+="$separator$key no (${why[$key]})"
    fi
    separator=", "
  done
else
  pr_number=""
  pr_run=""
  summary="Reused: nothing — $reason"
fi

echo "$summary" >&2
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  { echo ""; echo "$summary"; } >> "$GITHUB_STEP_SUMMARY"
fi
for key in "${keys[@]}"; do
  echo "reused_$key=${reused[$key]}"
done
echo "pr_number=$pr_number"
echo "pr_run=$pr_run"
