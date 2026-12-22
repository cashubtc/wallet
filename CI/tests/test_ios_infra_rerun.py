"""Unit tests for the unacquired-runner iOS workflow rerun gate."""

import importlib.util
from pathlib import Path
import unittest

MODULE_PATH = Path(__file__).resolve().parents[1] / "check_ios_infra_rerun.py"
SPEC = importlib.util.spec_from_file_location("check_ios_infra_rerun", MODULE_PATH)
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)

SUMMARY = MODULE.SUMMARY_JOB_NAME


class IOSInfraRerunTests(unittest.TestCase):
    def test_reruns_when_shard_not_acquired(self):
        jobs = [
            {"id": 1, "name": "Build iOS test products", "conclusion": "success"},
            {"id": 2, "name": "iOS tests (unit)", "conclusion": "success"},
            {"id": 3, "name": "iOS tests (ui-settings)", "conclusion": "cancelled"},
            {"id": 4, "name": SUMMARY, "conclusion": "failure"},
        ]
        annotations = {
            3: [{"message": "The job was not acquired by Runner of type hosted even after multiple attempts"}]
        }
        rerun, reason = MODULE.should_rerun(jobs, annotations.__getitem__)
        self.assertTrue(rerun, reason)
        self.assertIn("ui-settings", reason)

    def test_reruns_when_build_not_acquired(self):
        jobs = [
            {"id": 1, "name": "Build iOS test products", "conclusion": "cancelled"},
            {"id": 2, "name": "iOS tests (unit)", "conclusion": "skipped"},
            {"id": 3, "name": SUMMARY, "conclusion": "failure"},
        ]
        annotations = {
            1: [{"message": "The job was not acquired by Runner of type hosted even after multiple attempts"}]
        }
        rerun, reason = MODULE.should_rerun(jobs, annotations.__getitem__)
        self.assertTrue(rerun, reason)

    def test_does_not_rerun_when_any_test_shard_failed(self):
        jobs = [
            {"id": 1, "name": "Build iOS test products", "conclusion": "success"},
            {"id": 2, "name": "iOS tests (ui-lifecycle)", "conclusion": "failure"},
            {"id": 3, "name": "iOS tests (ui-live-payments)", "conclusion": "cancelled"},
            {"id": 4, "name": SUMMARY, "conclusion": "failure"},
        ]
        annotations = {
            3: [{"message": "The job was not acquired by Runner of type hosted even after multiple attempts"}]
        }
        rerun, _ = MODULE.should_rerun(jobs, annotations.__getitem__)
        self.assertFalse(rerun)

    def test_does_not_rerun_on_concurrency_cancellation(self):
        jobs = [
            {"id": 1, "name": "Build iOS test products", "conclusion": "success"},
            {"id": 2, "name": "iOS tests (ui-settings)", "conclusion": "cancelled"},
            {"id": 3, "name": SUMMARY, "conclusion": "failure"},
        ]
        annotations = {
            2: [{"message": "Canceling since a higher priority waiting request for ios-tests-refs/heads/main exists"}]
        }
        rerun, _ = MODULE.should_rerun(jobs, annotations.__getitem__)
        self.assertFalse(rerun)

    def test_does_not_rerun_on_manual_cancellation_without_annotation(self):
        jobs = [
            {"id": 1, "name": "Build iOS test products", "conclusion": "cancelled"},
            {"id": 2, "name": SUMMARY, "conclusion": "failure"},
        ]
        rerun, _ = MODULE.should_rerun(jobs, lambda _: [])
        self.assertFalse(rerun)

    def test_does_not_rerun_on_timeout(self):
        jobs = [
            {"id": 1, "name": "Build iOS test products", "conclusion": "success"},
            {"id": 2, "name": "iOS tests (ui-other)", "conclusion": "timed_out"},
            {"id": 3, "name": SUMMARY, "conclusion": "failure"},
        ]
        rerun, _ = MODULE.should_rerun(jobs, lambda _: [])
        self.assertFalse(rerun)


class IOSInfraRerunSupersededTests(unittest.TestCase):
    RUN = {"id": 10, "created_at": "2026-12-17T14:57:28Z"}

    def test_not_superseded_when_run_is_latest(self):
        branch_runs = [
            self.RUN,
            {"id": 9, "created_at": "2026-12-17T14:57:17Z"},
        ]
        self.assertFalse(MODULE.is_superseded(self.RUN, branch_runs))

    def test_superseded_when_newer_run_exists(self):
        branch_runs = [
            {"id": 11, "created_at": "2026-12-17T15:30:00Z"},
            self.RUN,
        ]
        self.assertTrue(MODULE.is_superseded(self.RUN, branch_runs))


if __name__ == "__main__":
    unittest.main()
