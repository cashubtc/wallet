#!/usr/bin/env python3
"""Decide whether a completed iOS Tests workflow run should be auto-rerun.

Returns exit code 0 only when the run failed exclusively because one or more
hosted runners were not acquired, with no genuine build/test failure and no
concurrency/manual cancellation.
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

    jobs = fetch_run_jobs(args.repo, args.run_id)
    rerun, reason = should_rerun(jobs, lambda job_id: fetch_job_annotations(args.repo, job_id))
    print(reason)
    return 0 if rerun else 1


if __name__ == "__main__":
    sys.exit(main())
