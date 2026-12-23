"""Exercise the trusted aggregation boundary with GitHub REST responses."""

from copy import deepcopy
import json
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from trusted_ci import aggregate, main


REPO = "minjunkim-dev/smallnext"
HEAD = "a" * 40
BASE = "b" * 40
MERGE = "d" * 40


class AggregationTests(unittest.TestCase):
    def setUp(self):
        self.run = {
            "id": 10, "run_number": 2, "run_attempt": 1, "workflow_id": 20,
            "path": ".github/workflows/project-checks.yml", "event": "pull_request",
            "head_sha": HEAD, "head_branch": "ci/83-example",
            "repository": {"full_name": REPO}, "head_repository": {"full_name": REPO},
            "status": "completed", "conclusion": "success", "pull_requests": [],
            "created_at": "2026-10-09T10:12:38Z", "run_started_at": "2026-10-09T10:12:38Z",
            "referenced_workflows": [
                {"path": f"{REPO}/.github/workflows/{file}@{MERGE}", "sha": MERGE, "ref": "refs/pull/30/merge"}
                for file in ("api-checks.yml", "api-container.yml", "ios-checks.yml", "android-checks.yml",
                             "repository-checks.yml")],
        }
        self.event = {"repository": {"full_name": REPO, "default_branch": "main"},
                      "workflow_run": deepcopy(self.run)}
        self.pr = {"number": 30, "state": "open", "changed_files": 1,
                   "head": {"sha": HEAD, "ref": "ci/83-example", "repo": {"full_name": REPO}},
                   "base": {"sha": BASE, "ref": "main", "repo": {"full_name": REPO}}}
        self.jobs = [self.job(name, result) for name, result in [
            ("Select checks", "success"), ("Project checks", "success"),
            ("api", "skipped"), ("container", "skipped"),
            ("ios", "skipped"), ("android", "skipped"),
            ("repository / Repository hygiene", "success"), ("ci", "success"),
        ]]
        self.data = {
            "actions/workflows/project-checks.yml": {"id": 20, "path": self.run["path"]},
            "actions/runs/10": self.run,
            "pulls?state=open&base=main&per_page=100&page=1": [self.pr],
            "pulls/30": self.pr,
            "pulls/30/files?per_page=100&page=1": [{"filename": "docs/CI.md", "status": "modified"}],
            "branches/main": {"commit": {"sha": BASE}},
            "git/commits/" + MERGE: {"sha": MERGE, "parents": [{"sha": BASE}, {"sha": HEAD}]},
            "actions/workflows/20/runs?event=pull_request&branch=ci%2F83-example&head_sha=" + HEAD + "&per_page=100&page=1": {"total_count": 1, "workflow_runs": [self.run]},
            "actions/runs/10/attempts/1/jobs?per_page=100&page=1": {"total_count": 8, "jobs": self.jobs},
        }

    def job(self, name, result):
        return {"id": len(name), "name": name, "run_id": 10, "run_attempt": 1,
                "head_sha": HEAD, "status": "completed", "conclusion": result,
                "started_at": "2026-10-09T10:12:42Z", "completed_at": "2026-10-09T10:12:47Z"}

    def get(self, endpoint):
        return deepcopy(self.data[endpoint])

    def test_document_pr_passes_with_actual_skipped_jobs_and_empty_pr_array(self):
        result = aggregate(self.event, REPO, self.get)
        self.assertEqual(result["verdict"], "accepted")
        self.assertEqual((result["pr"], result["run_id"], result["attempt"], result["base_sha"]),
                         (30, 10, 1, BASE))
        self.assertEqual(result["selected"], {"api": False, "container": False, "ios": False, "android": False})

    def test_run_path_ref_suffix_and_bare_event_path_identify_the_same_workflow(self):
        self.run["path"] += "@main"
        self.assertEqual(aggregate(self.event, REPO, self.get)["verdict"], "accepted")
        self.event["workflow_run"]["path"] += "@refs/pull/30/merge"
        self.assertEqual(aggregate(self.event, REPO, self.get)["verdict"], "accepted")
        self.run["path"] = ".github/workflows/other.yml@main"
        with self.assertRaisesRegex(ValueError, "Wrong workflow"):
            aggregate(self.event, REPO, self.get)

    def test_original_merge_base_must_match_current_base_even_after_full_rerun(self):
        self.data["git/commits/" + MERGE]["parents"][0]["sha"] = "c" * 40
        with self.assertRaisesRegex(ValueError, "Source merge base or head"):
            aggregate(self.event, REPO, self.get)

    def test_source_base_proof_cannot_be_missing_mixed_or_an_external_ref(self):
        baseline = deepcopy(self.run["referenced_workflows"])
        cases = [[], baseline[:3], deepcopy(baseline), deepcopy(baseline)]
        cases[2][0]["sha"] = "c" * 40
        cases[3][0]["ref"] = "refs/heads/main"
        for references in cases:
            self.run["referenced_workflows"] = references
            with self.subTest(references=references):
                with self.assertRaises(ValueError):
                    aggregate(self.event, REPO, self.get)

    def test_source_merge_parent_order_and_head_are_verified(self):
        for parents in ([HEAD, BASE], [BASE, "c" * 40], [BASE]):
            self.data["git/commits/" + MERGE]["parents"] = [{"sha": value} for value in parents]
            with self.assertRaisesRegex(ValueError, "Source merge base or head"):
                aggregate(self.event, REPO, self.get)

    def select_ios(self):
        self.data["pulls/30/files?per_page=100&page=1"] = [{"filename": "apps/ios/Sources/App.swift"}]
        self.jobs[4] = self.job("ios / test", "success")

    def test_selected_job_failure_cancellation_skipping_or_omission_is_rejected(self):
        self.select_ios()
        for conclusion in ("failure", "cancelled", "skipped", "timed_out", "neutral", None):
            with self.subTest(conclusion=conclusion):
                self.jobs[4]["conclusion"] = conclusion
                with self.assertRaisesRegex(ValueError, "ios / test: expected success"):
                    aggregate(self.event, REPO, self.get)
        self.jobs.pop(4)
        self.data["actions/runs/10/attempts/1/jobs?per_page=100&page=1"]["total_count"] = 7
        with self.assertRaisesRegex(ValueError, "re-run all jobs"):
            aggregate(self.event, REPO, self.get)

    def test_actual_jobs_decide_even_if_pr_supplies_forged_scope_or_gate_input(self):
        self.select_ios()
        self.event["NEEDS_JSON"] = '{"scope":{"result":"success"}}'
        self.event["workflow_run"]["outputs"] = {"ios": "false"}
        self.assertEqual(aggregate(self.event, REPO, self.get)["verdict"], "accepted")
        self.jobs[4] = self.job("ios", "skipped")
        with self.assertRaisesRegex(ValueError, "re-run all jobs"):
            aggregate(self.event, REPO, self.get)

    def test_every_project_and_both_android_jobs_are_required_for_workflow_changes(self):
        self.data["pulls/30/files?per_page=100&page=1"] = [{"filename": ".github/workflows/project-checks.yml"}]
        self.jobs[:] = [self.job(name, "success") for name in (
            "Select checks", "Project checks", "repository / Repository hygiene", "ci", "api / verify",
            "container / image", "ios / test", "android / build", "android / device-tests")]
        self.data["actions/runs/10/attempts/1/jobs?per_page=100&page=1"]["total_count"] = 9
        self.assertTrue(all(aggregate(self.event, REPO, self.get)["selected"].values()))
        self.jobs[-1]["conclusion"] = "failure"
        with self.assertRaisesRegex(ValueError, "android / device-tests"):
            aggregate(self.event, REPO, self.get)

    def test_move_selects_both_old_and_new_projects(self):
        self.data["pulls/30/files?per_page=100&page=1"] = [
            {"filename": "services/api/tests/example.swift", "previous_filename": "apps/ios/Example.swift"}]
        self.jobs[2] = self.job("api / verify", "success")
        self.jobs[4] = self.job("ios / test", "success")
        self.assertEqual(aggregate(self.event, REPO, self.get)["selected"],
                         {"api": True, "container": False, "ios": True, "android": False})

    def test_run_and_job_identities_must_match(self):
        baseline = deepcopy(self.run)
        for key, value in [("workflow_id", 99), ("path", ".github/workflows/other.yml"),
                           ("id", 99), ("head_sha", "c" * 40), ("head_branch", "other"),
                           ("run_attempt", 2), ("event", "push"),
                           ("repository", {"full_name": "other/repo"}), ("status", "in_progress")]:
            with self.subTest(key=key):
                self.data["actions/runs/10"] = dict(baseline, **{key: value})
                with self.assertRaises(ValueError):
                    aggregate(self.event, REPO, self.get)
        self.data["actions/runs/10"] = baseline
        for key, value in [("run_id", 99), ("run_attempt", 2), ("head_sha", "c" * 40),
                           ("status", "in_progress"), ("conclusion", "failure")]:
            with self.subTest(job_key=key):
                self.jobs[0] = dict(self.job("Select checks", "success"), **{key: value})
                with self.assertRaises(ValueError):
                    aggregate(self.event, REPO, self.get)

    def test_failure_and_cancellation_are_not_merge_evidence(self):
        for result in ("failure", "cancelled"):
            self.run["conclusion"] = result
            with self.assertRaisesRegex(ValueError, "Source run"):
                aggregate(self.event, REPO, self.get)

    def test_stale_or_ambiguous_pr_is_rejected(self):
        self.pr["head"]["sha"] = "c" * 40
        with self.assertRaisesRegex(ValueError, "Stale head"):
            aggregate(self.event, REPO, self.get)
        self.pr["head"]["sha"] = HEAD
        self.data["pulls?state=open&base=main&per_page=100&page=1"].append(dict(self.pr, number=31))
        with self.assertRaisesRegex(ValueError, "ambiguous"):
            aggregate(self.event, REPO, self.get)

    def test_push_fork_and_closed_pr_are_explicitly_out_of_scope(self):
        self.run["event"] = self.event["workflow_run"]["event"] = "push"
        self.assertEqual(aggregate(self.event, REPO, self.get)["verdict"], "out_of_scope")
        self.run["event"] = self.event["workflow_run"]["event"] = "pull_request"
        self.run["head_repository"] = {"full_name": "other/fork"}
        self.assertIn("Fork", aggregate(self.event, REPO, self.get)["reason"])
        self.run["head_repository"] = {"full_name": REPO}
        self.data["pulls?state=open&base=main&per_page=100&page=1"] = []
        self.assertIn("closed or deleted", aggregate(self.event, REPO, self.get)["reason"])

    def test_source_rerun_or_pr_change_during_collection_is_rejected(self):
        for endpoint, mutation in [
            ("actions/runs/10", lambda value: value.update(run_attempt=2)),
            ("pulls/30", lambda value: value["head"].update(sha="c" * 40)),
            ("pulls/30", lambda value: value["base"].update(sha="c" * 40)),
            ("pulls/30", lambda value: value.update(state="closed")),
            ("branches/main", lambda value: value["commit"].update(sha="c" * 40)),
        ]:
            calls = 0
            def changing_get(path):
                nonlocal calls
                value = self.get(path)
                if path == endpoint:
                    calls += 1
                    if calls == 2:
                        mutation(value)
                return value
            with self.subTest(endpoint=endpoint):
                with self.assertRaises(ValueError):
                    aggregate(self.event, REPO, changing_get)

    def test_newer_run_and_incomplete_diff_or_job_page_are_rejected(self):
        latest = next(key for key in self.data if key.startswith("actions/workflows/20/runs?"))
        self.data[latest] = {"total_count": 1, "workflow_runs": [dict(self.run, id=11, run_number=3)]}
        with self.assertRaisesRegex(ValueError, "newer source run"):
            aggregate(self.event, REPO, self.get)
        self.data[latest] = {"total_count": 1, "workflow_runs": [self.run]}
        self.pr["changed_files"] = 2
        with self.assertRaisesRegex(ValueError, "Incomplete PR diff"):
            aggregate(self.event, REPO, self.get)
        self.pr["changed_files"] = 1
        self.data["actions/runs/10/attempts/1/jobs?per_page=100&page=1"]["total_count"] = 9
        with self.assertRaisesRegex(ValueError, "Incomplete API list"):
            aggregate(self.event, REPO, self.get)

    def test_same_second_runs_select_latest_independently_of_list_order(self):
        latest = next(key for key in self.data if key.startswith("actions/workflows/20/runs?"))
        older = dict(self.run, id=9, run_number=1, conclusion="cancelled")
        for runs in ([older, self.run], [self.run, older]):
            with self.subTest(order=[run["id"] for run in runs]):
                self.data[latest] = {"total_count": 2, "workflow_runs": runs}
                self.assertEqual(aggregate(self.event, REPO, self.get)["verdict"], "accepted")

    def test_newer_failed_cancelled_or_pending_run_blocks_older_success_in_any_order(self):
        latest = next(key for key in self.data if key.startswith("actions/workflows/20/runs?"))
        for status, conclusion in (("completed", "failure"), ("completed", "cancelled"),
                                   ("queued", None), ("in_progress", None)):
            newer = dict(self.run, id=11, run_number=3, status=status, conclusion=conclusion)
            for runs in ([self.run, newer], [newer, self.run]):
                with self.subTest(status=status, conclusion=conclusion, order=[run["id"] for run in runs]):
                    self.data[latest] = {"total_count": 2, "workflow_runs": runs}
                    with self.assertRaisesRegex(ValueError, "newer source run"):
                        aggregate(self.event, REPO, self.get)

    def test_latest_run_on_later_page_requires_complete_listing(self):
        latest = next(key for key in self.data if key.startswith("actions/workflows/20/runs?"))
        self.data[latest] = {"total_count": 101, "workflow_runs": [
            dict(self.run, id=100 + n, run_number=1, conclusion="cancelled") for n in range(100)]}
        second_page = latest.replace("&page=1", "&page=2")
        self.data[second_page] = {"total_count": 101, "workflow_runs": [self.run]}
        self.assertEqual(aggregate(self.event, REPO, self.get)["verdict"], "accepted")
        self.data[second_page]["total_count"] = 102
        with self.assertRaisesRegex(ValueError, "Incomplete API list"):
            aggregate(self.event, REPO, self.get)
        self.data[latest] = {"total_count": 0, "workflow_runs": []}
        with self.assertRaisesRegex(ValueError, "newer source run"):
            aggregate(self.event, REPO, self.get)

    def test_partial_attempt_never_reuses_previous_attempt_jobs(self):
        self.run["run_attempt"] = self.event["workflow_run"]["run_attempt"] = 2
        self.data["actions/runs/10/attempts/2/jobs?per_page=100&page=1"] = {
            "total_count": 1, "jobs": [dict(self.job("Project checks", "success"), run_attempt=2)]}
        with self.assertRaisesRegex(ValueError, "re-run all jobs"):
            aggregate(self.event, REPO, self.get)

    def test_api_copied_success_with_new_job_id_and_attempt_is_not_a_fresh_result(self):
        self.run["run_attempt"] = self.event["workflow_run"]["run_attempt"] = 2
        self.run["run_started_at"] = "2026-10-09T10:13:36Z"
        inherited = deepcopy(self.jobs)
        for job in inherited:
            job.update(id=job["id"] + 100, run_attempt=2,
                       started_at="2026-10-09T10:13:41Z", completed_at="2026-10-09T10:13:45Z")
        inherited[0].update(started_at="2026-10-09T10:12:42Z", completed_at="2026-10-09T10:12:47Z")
        self.data["actions/runs/10/attempts/2/jobs?per_page=100&page=1"] = {
            "total_count": 8, "jobs": inherited}
        with self.assertRaisesRegex(ValueError, "earlier attempt.*re-run all jobs"):
            aggregate(self.event, REPO, self.get)

    def test_api_failure_is_reported_as_rejected_with_nonzero_exit(self):
        with tempfile.TemporaryDirectory() as directory:
            event = Path(directory) / "event.json"
            summary = Path(directory) / "summary.md"
            event.write_text(json.dumps(self.event))
            env = {"GITHUB_EVENT_NAME": "workflow_run", "GITHUB_REPOSITORY": REPO,
                   "GITHUB_EVENT_PATH": str(event), "GITHUB_STEP_SUMMARY": str(summary),
                   "GITHUB_RUN_ID": "40", "GITHUB_RUN_ATTEMPT": "1", "GITHUB_SHA": BASE}
            with patch.dict(os.environ, env), patch("trusted_ci.api_get", side_effect=OSError("API unavailable")), patch("builtins.print"):
                self.assertEqual(main(), 1)
            report = summary.read_text()
            self.assertIn('"verdict": "rejected"', report)
            self.assertIn("API unavailable", report)


    def test_unknown_or_unselected_success_jobs_and_duplicate_names_are_rejected(self):
        baseline = deepcopy(self.jobs)
        for jobs in [baseline + [baseline[0]], baseline + [self.job("unknown", "success")],
                     baseline[:2] + [self.job("api", "success")] + baseline[3:]]:
            self.jobs[:] = jobs
            self.data["actions/runs/10/attempts/1/jobs?per_page=100&page=1"]["total_count"] = len(jobs)
            with self.assertRaises(ValueError):
                aggregate(self.event, REPO, self.get)

    def test_complete_diff_and_open_pr_pagination(self):
        self.pr["changed_files"] = 101
        self.data["pulls/30/files?per_page=100&page=1"] = [{"filename": f"docs/{n}.md"} for n in range(100)]
        self.data["pulls/30/files?per_page=100&page=2"] = [{"filename": "apps/ios/Sources/App.swift"}]
        self.jobs[4] = self.job("ios / test", "success")
        self.data["pulls?state=open&base=main&per_page=100&page=1"] = [
            {"head": {"repo": {"full_name": "other/fork"}, "ref": "other"}} for _ in range(100)]
        self.data["pulls?state=open&base=main&per_page=100&page=2"] = [self.pr]
        self.assertTrue(aggregate(self.event, REPO, self.get)["selected"]["ios"])


class WorkflowTests(unittest.TestCase):
    def test_workflow_uses_default_sha_and_only_read_permissions_without_pr_artifacts(self):
        root = Path(__file__).resolve().parents[1]
        workflow = (root / ".github/workflows/trusted-aggregation.yml").read_text()
        self.assertIn("types: [completed]", workflow)
        self.assertIn("ref: ${{ github.sha }}", workflow)
        self.assertIn("persist-credentials: false", workflow)
        self.assertIn("actions: read", workflow)
        self.assertIn("pull-requests: read", workflow)
        self.assertNotIn("write", workflow)
        self.assertNotIn("secrets.", workflow)
        self.assertNotIn("download-artifact", workflow)
        self.assertNotIn("workflow_run.head_sha", workflow)


if __name__ == "__main__":
    unittest.main()
