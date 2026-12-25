#!/usr/bin/env python3
"""Re-run Project checks or CodeQL when its only cause of failure is a job that never got a runner."""

import json
import os
from pathlib import Path
import re
import sys
import time
from urllib.parse import quote
from urllib.request import Request, urlopen

from review_context import api_get
from trusted_ci import ALWAYS_JOBS, WORKFLOW_PATH, pages, require, validate_run


MAX_ATTEMPTS = 6
WAIT_SECONDS = 600
CODEQL_PATH = ".github/workflows/codeql.yml"
UNACQUIRED = "The job was not acquired by Runner of type hosted"
# These fail only because a job they need did not succeed.
AGGREGATE_JOBS = ("Project checks", "ci")
# Project checks does not need these, so losing them does not explain its failure.
NOT_GATED = ("repository / Repository hygiene", "ci")


def api_post(repo, endpoint):
    request = Request(
        f"https://api.github.com/repos/{repo}/{endpoint}", method="POST",
        headers={"Authorization": f"Bearer {os.environ['GH_TOKEN']}", "Accept": "application/vnd.github+json"},
    )
    with urlopen(request, timeout=30):
        pass


def unacquired(job, get):
    if job["conclusion"] != "cancelled" or job["steps"] or job["runner_name"]:
        return False
    # A job's ID is also its check run ID.
    return any(UNACQUIRED in item["message"] for item in pages(get, f"check-runs/{job['id']}/annotations"))


def stale_head(run, repo, get):
    """Say why a re-run would test an old head, or a head that already has a newer run."""
    if run["event"] == "push":
        if run["head_branch"] != "main" or get("branches/main")["commit"]["sha"] != run["head_sha"]:
            return "The run's head is no longer the head of main"
    else:
        heads = [pr["head"] for pr in pages(get, "pulls?state=open&base=main")]
        if not any(head["repo"] and head["repo"]["full_name"] == repo and head["ref"] == run["head_branch"]
                   and head["sha"] == run["head_sha"] for head in heads):
            return "The run's head is no longer the head of an open PR"
    runs = pages(get, f"actions/workflows/{run['workflow_id']}/runs?event={run['event']}&branch="
                 f"{quote(run['head_branch'], safe='')}&head_sha={run['head_sha']}", "workflow_runs")
    if not runs or max(runs, key=lambda item: item["run_number"])["id"] != run["id"]:
        return "A newer run exists for this head"
    return None


def is_codeql(event_run):
    return event_run["path"].partition("@")[0] == CODEQL_PATH


def decide(event, repo, get):
    """Return (rerun, reason); raise when an API answer is incomplete or contradicts the event."""
    require(event["repository"]["full_name"] == repo and
            event["repository"]["default_branch"] == "main", "Wrong event repository or default branch")
    event_run = event["workflow_run"]
    run_id = event_run["id"]
    require(type(run_id) is int and run_id > 0, "Invalid run ID")
    codeql = is_codeql(event_run)
    path = CODEQL_PATH if codeql else WORKFLOW_PATH
    workflow = get(f"actions/workflows/{path.rpartition('/')[2]}")
    require(workflow["path"] == path, "Wrong configured workflow path")
    run = get(f"actions/runs/{run_id}")
    if run["run_attempt"] != event_run["run_attempt"] or run["status"] != "completed":
        return False, f"Attempt {event_run['run_attempt']} is no longer the latest completed attempt"
    validate_run(run, event_run, repo, workflow, path)
    if run["event"] not in ("pull_request", "push"):
        return False, f"{run['event']} runs are not re-run"
    if run["head_repository"]["full_name"] != repo:
        return False, "Fork runs are not re-run"
    if run["conclusion"] == "success":
        return False, "The run succeeded"

    attempt = run["run_attempt"]
    jobs = pages(get, f"actions/runs/{run_id}/attempts/{attempt}/jobs", "jobs")
    names = [job["name"] for job in jobs]
    if len(names) != len(set(names)) or not set(("Select languages",) if codeql else ALWAYS_JOBS) <= set(names):
        return False, "The job list is incomplete"
    lost = []
    for job in jobs:
        require(job["run_id"] == run_id and job["run_attempt"] == attempt and
                job["head_sha"] == run["head_sha"] and job["status"] == "completed", "Wrong or unfinished job")
        if job["conclusion"] in ("success", "skipped"):
            continue
        if unacquired(job, get):
            lost.append(job["name"])
        elif codeql or job["name"] not in AGGREGATE_JOBS or job["conclusion"] != "failure":
            return False, f"{job['name']!r} ended with {job['conclusion']} for another reason"
    if not lost:
        return False, "No job was left without a runner"
    if not codeql:
        gate = next(job for job in jobs if job["name"] == "Project checks")
        if gate["conclusion"] == "failure" and set(lost) <= set(NOT_GATED):
            return False, "'Project checks' failed although every job it needs got a runner"
    found = f"No runner for {', '.join(map(repr, lost))} in attempt {attempt} of {MAX_ATTEMPTS}"
    if attempt >= MAX_ATTEMPTS:
        return False, f"{found}; this was the last automatic attempt"
    stale = stale_head(run, repo, get)
    return (False, f"{found}. {stale}") if stale else (True, found)


def rerun(event, repo, get, post, sleep=time.sleep):
    selected, reason = decide(event, repo, get)
    if not selected:
        return f"Not re-run: {reason}."
    print(f"{reason}; waiting {WAIT_SECONDS} seconds", flush=True)
    sleep(WAIT_SECONDS)
    # A push or a manual re-run during the wait makes this event stale.
    selected, reason = decide(event, repo, get)
    if not selected:
        return f"Not re-run after the wait: {reason}."
    # Trusted CI aggregation rejects partial re-runs, so re-run every job of Project checks. Nothing aggregates CodeQL,
    # so its finished analyses stay.
    action = "rerun-failed-jobs" if is_codeql(event["workflow_run"]) else "rerun"
    post(f"actions/runs/{event['workflow_run']['id']}/{action}")
    return f"Re-run requested: {reason}."


def main():
    code = 0
    try:
        require(os.environ["GITHUB_EVENT_NAME"] == "workflow_run", "Only workflow_run is supported")
        repo = os.environ["GITHUB_REPOSITORY"]
        require(re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", repo), "Invalid repository")
        event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_text())
        result = rerun(event, repo, lambda endpoint: api_get(repo, endpoint),
                       lambda endpoint: api_post(repo, endpoint))
        result += f" Run {event['workflow_run']['id']}."
    except (ValueError, KeyError, TypeError, OSError) as error:
        result, code = f"Not re-run: could not prove the cause ({type(error).__name__}: {error}).", 1
    print(result)
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a") as summary:
        summary.write(f"## Re-run unacquired jobs\n\n```text\n{result}\n```\n")
    return code


if __name__ == "__main__":
    sys.exit(main())
