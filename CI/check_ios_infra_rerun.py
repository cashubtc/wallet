#!/usr/bin/env python3
"""Decide whether a completed iOS Tests workflow run should be auto-rerun.

Returns exit code 0 only when the run failed exclusively because one or more
hosted runners were not acquired, with no genuine build/test failure and no
concurrency/manual cancellation, and no newer iOS Tests run exists for the same
branch. Rerunning a superseded run would rejoin the `ios-tests-<ref>`
concurrency group and cancel the newer, in-progress run.
"""

import argparse
import json
import subprocess
import sys

SUMMARY_JOB_NAME = "iOS Unit, Mint Integration & UI Tests"
RUNNER_NOT_ACQUIRED_NEEDLE = "was not acquired by runner"
CONCURRENCY_CANCEL_NEEDLE = "higher priority waiting request"
NON_RERUNNABLE_CONCLUSIONS = frozenset({"failure", "timed_out", "startup_failure"})


def should_rerun(jobs, get_annotations):
    """Return (should_rerun, reason) for a workflow run's jobs."""
    cancelled_jobs = []
    for job in jobs:
        if job.get("name") == SUMMARY_JOB_NAME:
            continue
        conclusion = job.get("conclusion")
        if conclusion in NON_RERUNNABLE_CONCLUSIONS:
            return False, f"job '{job.get('name')}' ended with {conclusion}; not an infra-only cancellation"
        if conclusion == "cancelled":
            cancelled_jobs.append(job)

    if not cancelled_jobs:
        return False, "no cancelled build/test jobs found"

    for job in cancelled_jobs:
        annotations = get_annotations(job["id"])
        messages = [(ann.get("message") or "").lower() for ann in annotations]
        if any(CONCURRENCY_CANCEL_NEEDLE in msg for msg in messages):
            return False, f"job '{job.get('name')}' was cancelled by concurrency group"
        if not any(RUNNER_NOT_ACQUIRED_NEEDLE in msg for msg in messages):
            return False, f"job '{job.get('name')}' was cancelled without a runner-not-acquired annotation"

    names = ", ".join(job.get("name", str(job.get("id"))) for job in cancelled_jobs)
    return True, f"hosted runner was not acquired for: {names}"


def is_superseded(run, branch_runs):
    """Return True when a newer run of the same workflow exists on the branch."""
    run_id = run.get("id")
    created_at = run.get("created_at") or ""
    return any(
        other.get("id") != run_id and (other.get("created_at") or "") > created_at
        for other in branch_runs
    )


def fetch_run(repo, run_id):
    output = subprocess.check_output(
        ["gh", "api", f"repos/{repo}/actions/runs/{run_id}"],
        text=True,
    )
    return json.loads(output)


def fetch_branch_runs(repo, run):
    output = subprocess.check_output(
        [
            "gh",
            "api",
            "--method",
            "GET",
            f"repos/{repo}/actions/workflows/{run['workflow_id']}/runs",
            "-f",
            f"branch={run['head_branch']}",
            "-f",
            "per_page=10",
        ],
        text=True,
    )
    return json.loads(output).get("workflow_runs", [])


def fetch_run_jobs(repo, run_id):
    output = subprocess.check_output(
        ["gh", "api", f"repos/{repo}/actions/runs/{run_id}/jobs?per_page=100"],
        text=True,
    )
    return json.loads(output).get("jobs", [])


def fetch_job_annotations(repo, job_id):
    output = subprocess.check_output(
        ["gh", "api", f"repos/{repo}/check-runs/{job_id}/annotations?per_page=100"],
        text=True,
    )
    return json.loads(output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", required=True, help="owner/repo")
    parser.add_argument("--run-id", required=True, help="workflow run ID")
    args = parser.parse_args()

    run = fetch_run(args.repo, args.run_id)
    if is_superseded(run, fetch_branch_runs(args.repo, run)):
        print(f"a newer iOS Tests run exists for branch '{run.get('head_branch')}'; not rerunning")
        return 1

    jobs = fetch_run_jobs(args.repo, args.run_id)
    rerun, reason = should_rerun(jobs, lambda job_id: fetch_job_annotations(args.repo, job_id))
    print(reason)
    return 0 if rerun else 1


if __name__ == "__main__":
    sys.exit(main())
