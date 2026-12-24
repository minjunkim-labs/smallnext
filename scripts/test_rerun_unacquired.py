"""Exercise the automatic re-run decision with GitHub REST responses."""

from copy import deepcopy
import io
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import MagicMock, patch
from urllib.error import HTTPError

from rerun_unacquired import MAX_ATTEMPTS, WAIT_SECONDS, main, rerun


REPO = "minjunkim-labs/smallnext"
HEAD = "a" * 40
NEW_HEAD = "b" * 40
LOST = "The job was not acquired by Runner of type hosted even after multiple attempts"


class RerunTests(unittest.TestCase):
    def setUp(self):
        self.run_data = {
            "id": 10, "run_number": 2, "run_attempt": 1, "workflow_id": 20,
            "path": ".github/workflows/project-checks.yml", "event": "pull_request",
            "head_sha": HEAD, "head_branch": "ci/610-example",
            "repository": {"full_name": REPO}, "head_repository": {"full_name": REPO},
            "status": "completed", "conclusion": "failure",
        }
        self.pr = {"head": {"sha": HEAD, "ref": "ci/610-example", "repo": {"full_name": REPO}}}
        self.jobs = [
            self.job(1, "scope", "success"), self.job(2, "repository / Repository hygiene", "success"),
            self.job(3, "api", "skipped"), self.lost_job(4, "ios / test"),
            self.job(5, "Project checks", "failure"), self.job(6, "ci", "failure"),
        ]
        self.annotations = {4: [{"message": LOST}]}
        self.main_sha = HEAD
        self.newest = {"id": 10, "run_number": 2}
        self.total = None
        self.waited, self.posted = [], []
        self.during_wait = lambda: None

    def job(self, number, name, conclusion):
        return {"id": number, "name": name, "run_id": 10, "run_attempt": 1, "head_sha": HEAD,
                "status": "completed", "conclusion": conclusion, "runner_name": "GitHub Actions 1",
                "steps": [{"name": "Set up job"}]}

    def lost_job(self, number, name):
        return dict(self.job(number, name, "cancelled"), runner_name="", steps=[])

    def set_attempt(self, attempt):
        self.run_data["run_attempt"] = attempt
        for job in self.jobs:
            job["run_attempt"] = attempt

    def get(self, endpoint):
        path = endpoint.partition("?")[0]
        if path == "actions/workflows/project-checks.yml":
            value = {"id": 20, "path": ".github/workflows/project-checks.yml"}
        elif path == "actions/workflows/codeql.yml":
            value = {"id": 20, "path": ".github/workflows/codeql.yml"}
        elif path == "actions/runs/10":
            value = self.run_data
        elif path == f"actions/runs/10/attempts/{self.run_data['run_attempt']}/jobs":
            value = {"total_count": self.total or len(self.jobs), "jobs": self.jobs}
        elif path.startswith("check-runs/"):
            value = self.annotations.get(int(path.split("/")[1]), [])
        elif path == "pulls":
            value = [self.pr] if self.pr else []
        elif path == "branches/main":
            value = {"commit": {"sha": self.main_sha}}
        elif path == "actions/workflows/20/runs":
            value = {"total_count": 1, "workflow_runs": [self.newest]}
        else:
            raise AssertionError(endpoint)
        return deepcopy(value)

    def sleep(self, seconds):
        self.waited.append(seconds)
        self.during_wait()

    def decide(self):
        event = {"repository": {"full_name": REPO, "default_branch": "main"},
                 "workflow_run": deepcopy(self.run_data)}
        return rerun(event, REPO, self.get, self.posted.append, self.sleep)

    def assert_rerun(self):
        self.assertIn("Re-run requested", self.decide())
        self.assertEqual(self.waited, [WAIT_SECONDS])
        # The full endpoint: Trusted CI aggregation rejects rerun-failed-jobs.
        self.assertEqual(self.posted, ["actions/runs/10/rerun"])

    def assert_left(self, reason):
        self.assertRegex(self.decide(), reason)
        self.assertEqual(self.posted, [])

    def test_missing_runner_alone_is_rerun_for_pr_and_main(self):
        self.assert_rerun()
        self.setUp()
        self.run_data.update(event="push", head_branch="main")
        self.assert_rerun()

    def test_missing_runner_for_an_aggregate_job_is_rerun(self):
        self.jobs[3] = self.job(4, "ios / test", "success")
        self.jobs[5] = self.lost_job(6, "ci")
        self.jobs[4]["conclusion"] = "success"
        self.annotations = {6: [{"message": LOST}]}
        self.assert_rerun()

    def codeql(self):
        self.setUp()
        self.run_data.update(path=".github/workflows/codeql.yml", event="push", head_branch="main")
        self.jobs = [self.job(1, "Select languages", "success"),
                     self.job(2, "analyze (rust, ubuntu-24.04, none)", "success"),
                     self.lost_job(4, "analyze (swift, macos-26, manual)")]

    def test_codeql_reruns_only_the_analysis_that_got_no_runner(self):
        self.codeql()
        self.assertIn("Re-run requested", self.decide())
        self.assertEqual(self.posted, ["actions/runs/10/rerun-failed-jobs"])

    def test_codeql_with_a_real_failure_or_an_incomplete_list_is_left(self):
        self.codeql()
        self.jobs[1]["conclusion"] = "failure"
        self.assert_left("ended with failure for another reason")
        self.codeql()
        self.jobs.append(self.job(5, "ci", "failure"))  # an aggregate name means nothing in CodeQL
        self.assert_left("'ci' ended with failure for another reason")
        self.codeql()
        self.jobs.pop(0)
        self.assert_left("job list is incomplete")

    def test_another_workflow_is_refused(self):
        self.run_data["path"] = ".github/workflows/release.yml"
        with self.assertRaisesRegex(ValueError, "path"):
            self.decide()
        self.assertEqual(self.posted, [])

    def test_real_failure_beside_a_missing_runner_is_left(self):
        for conclusion in ("failure", "timed_out", "cancelled", "neutral", None):
            with self.subTest(conclusion=conclusion):
                self.setUp()
                self.jobs[2] = self.job(3, "api / verify", conclusion)
                self.assert_left("'api / verify' ended with")

    def test_aggregate_failure_without_a_missing_runner_is_left(self):
        self.jobs[3] = self.job(4, "ios / test", "success")
        self.assert_left("No job was left without a runner")

    def test_gate_failure_that_the_missing_runner_does_not_explain_is_left(self):
        for index, number, name in ((1, 2, "repository / Repository hygiene"), (5, 6, "ci")):
            with self.subTest(lost=name):
                self.setUp()
                self.jobs[3] = self.job(4, "ios / test", "success")
                self.jobs[index] = self.lost_job(number, name)
                self.annotations = {number: [{"message": LOST}]}
                self.assert_left("'Project checks' failed although")

    def test_cancellation_needs_every_sign_of_a_missing_runner(self):
        other = [{"message": "Canceling since a higher priority waiting request exists"}]
        for change in ({"steps": [{"name": "Set up job"}]}, {"runner_name": "GitHub Actions 7"}, None):
            with self.subTest(change=change):
                self.setUp()
                if change:
                    self.jobs[3].update(change)
                else:
                    self.annotations = {4: other}
                self.assert_left("'ios / test' ended with cancelled")

    def test_incomplete_job_list_is_left(self):
        self.jobs.pop(1)
        self.assert_left("job list is incomplete")
        self.setUp()
        self.total = 7
        with self.assertRaisesRegex(ValueError, "Incomplete API list"):
            self.decide()
        self.assertEqual(self.posted, [])

    def test_attempts_are_bounded(self):
        self.set_attempt(MAX_ATTEMPTS - 1)
        self.assert_rerun()
        self.setUp()
        self.set_attempt(MAX_ATTEMPTS)
        self.assert_left("last automatic attempt")
        self.assertEqual(self.waited, [])

    def test_queue_fork_and_successful_runs_are_left(self):
        for change in ({"event": "merge_group"}, {"event": "workflow_dispatch"}, {"conclusion": "success"},
                       {"head_repository": {"full_name": "other/smallnext"}}):
            with self.subTest(change=change):
                self.setUp()
                self.run_data.update(change)
                self.assert_left("Not re-run")

    def test_change_during_the_wait_stops_the_rerun(self):
        def new_push():
            self.pr["head"]["sha"] = NEW_HEAD

        def closed():
            self.pr = None

        def newer_run():
            self.newest = {"id": 11, "run_number": 3}

        def manual_rerun():
            self.set_attempt(2)

        def running():
            self.run_data["status"] = "in_progress"

        for change in (new_push, closed, newer_run, manual_rerun, running):
            with self.subTest(change=change.__name__):
                self.setUp()
                self.during_wait = change
                self.assert_left("Not re-run after the wait")
                self.assertEqual(self.waited, [WAIT_SECONDS])

    def test_main_moving_during_the_wait_stops_the_rerun(self):
        self.run_data.update(event="push", head_branch="main")

        def moved():
            self.main_sha = NEW_HEAD
        self.during_wait = moved
        self.assert_left("no longer the head of main")

    def run_main(self, get, urlopen):
        """Run main() with faked reads; a re-run goes through the real api_post into urlopen."""
        with tempfile.TemporaryDirectory() as directory:
            event, summary = Path(directory) / "event.json", Path(directory) / "summary.md"
            event.write_text(json.dumps({"repository": {"full_name": REPO, "default_branch": "main"},
                                         "workflow_run": self.run_data}))
            env = {"GITHUB_EVENT_NAME": "workflow_run", "GITHUB_REPOSITORY": REPO,
                   "GITHUB_EVENT_PATH": str(event), "GITHUB_STEP_SUMMARY": str(summary), "GH_TOKEN": "test-token"}
            with patch.dict(os.environ, env), patch("builtins.print"), patch("rerun_unacquired.WAIT_SECONDS", 0), \
                 patch("rerun_unacquired.api_get", side_effect=get), patch("rerun_unacquired.urlopen", urlopen):
                return main(), summary.read_text()

    def test_api_error_is_reported_and_never_posts(self):
        urlopen = MagicMock()
        code, summary = self.run_main(OSError("API unavailable"), urlopen)
        self.assertEqual(code, 1)
        urlopen.assert_not_called()
        self.assertIn("API unavailable", summary)

    def test_rerun_is_posted_to_the_run_with_the_token(self):
        urlopen = MagicMock()
        code, summary = self.run_main(lambda repo, endpoint: self.get(endpoint), urlopen)
        self.assertEqual(code, 0)
        self.assertIn("Re-run requested", summary)
        urlopen.assert_called_once()
        request = urlopen.call_args.args[0]
        self.assertEqual(request.get_method(), "POST")
        self.assertEqual(request.full_url, f"https://api.github.com/repos/{REPO}/actions/runs/10/rerun")
        self.assertEqual(request.get_header("Authorization"), "Bearer test-token")

    def test_rejected_rerun_is_reported_as_a_failure(self):
        error = HTTPError("rerun", 403, "Forbidden", {}, io.BytesIO())
        self.addCleanup(error.close)
        urlopen = MagicMock(side_effect=error)
        code, summary = self.run_main(lambda repo, endpoint: self.get(endpoint), urlopen)
        urlopen.assert_called_once()
        self.assertEqual(code, 1)
        self.assertIn("HTTP Error 403", summary)
        self.assertNotIn("Re-run requested", summary)


class WorkflowTests(unittest.TestCase):
    def test_workflow_runs_only_default_branch_code_with_least_privilege(self):
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github/workflows/rerun-unacquired.yml").read_text()
        self.assertIn("ref: ${{ github.sha }}", workflow)
        self.assertIn("persist-credentials: false", workflow)
        self.assertEqual([line.strip() for line in workflow.splitlines() if line.strip().endswith(": write")],
                         ["actions: write"])
        self.assertNotIn("secrets.", workflow)
        self.assertNotIn("download-artifact", workflow)
        self.assertNotIn("workflow_run.head_sha", workflow)


if __name__ == "__main__":
    unittest.main()
