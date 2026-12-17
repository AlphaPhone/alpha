#!/usr/bin/env python3
"""Unit tests for pixel_source bounded CI wait in scripts/ci/app_update_producer.py."""

from __future__ import annotations

import io
import sys
import unittest
from contextlib import redirect_stderr, redirect_stdout
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import app_update_producer as producer  # noqa: E402


LAUNCHER = "a" * 40
OS_COMMIT = "b" * 40
CONTROLLER = "c" * 40
OTHER_COMMIT = "d" * 40


def make_run(run_id: int, commit: str, status: str = "completed", conclusion: str | None = "success", attempt: int = 1) -> dict:
    return {
        "id": run_id,
        "run_attempt": attempt,
        "path": ".github/workflows/ci.yml",
        "event": "push",
        "head_branch": "main",
        "head_sha": commit,
        "status": status,
        "conclusion": conclusion,
        "created_at": "2026-12-17T02:00:00Z",
        "repository": {"id": producer.REPOSITORY_ID},
        "head_repository": {"id": producer.REPOSITORY_ID},
    }


class PixelSourceWaitTest(unittest.TestCase):
    def setUp(self) -> None:
        producer.pixel_inputs.cache_clear()
        self.launcher_ci = {"created_at": "2026-12-17T01:00:00Z"}
        self.inputs_map = {
            LAUNCHER: ["old-input"],
            OS_COMMIT: ["new-input"],
            CONTROLLER: ["new-input"],
            OTHER_COMMIT: ["stale-input"],
        }
        self.history = [LAUNCHER, OTHER_COMMIT, OS_COMMIT, CONTROLLER]

    def _descends(self, older: str, newer: str) -> bool:
        if older == newer:
            return True
        return (
            older in self.history
            and newer in self.history
            and self.history.index(older) < self.history.index(newer)
        )

    def _pixel_inputs(self, commit: str) -> list[str]:
        return self.inputs_map[commit]

    def test_returns_immediately_when_green_ci_already_exists(self) -> None:
        green = make_run(101, OS_COMMIT, status="completed", conclusion="success")
        sleeps: list[float] = []

        def fake_rows(path: str, field: str | None = None) -> list[dict]:
            self.assertIn("status=success", path)
            return [green]

        with (
            mock.patch.object(producer, "pixel_inputs", side_effect=self._pixel_inputs),
            mock.patch.object(producer, "descends", side_effect=self._descends),
            mock.patch.object(producer, "github_rows", side_effect=fake_rows),
            mock.patch.object(producer, "gh_json", return_value=green),
            mock.patch.object(producer.time, "sleep", side_effect=sleeps.append),
        ):
            self.assertEqual(producer.pixel_source(LAUNCHER, self.launcher_ci, CONTROLLER), OS_COMMIT)
        self.assertEqual(sleeps, [])

    def test_fails_fast_when_no_matching_active_ci_exists(self) -> None:
        unrelated_active = make_run(102, OTHER_COMMIT, status="in_progress", conclusion=None)
        failed_match = make_run(103, OS_COMMIT, status="completed", conclusion="failure")
        sleeps: list[float] = []

        def fake_rows(path: str, field: str | None = None) -> list[dict]:
            if "status=success" in path:
                return []
            return [unrelated_active, failed_match]

        with (
            mock.patch.object(producer, "pixel_inputs", side_effect=self._pixel_inputs),
            mock.patch.object(producer, "descends", side_effect=self._descends),
            mock.patch.object(producer, "github_rows", side_effect=fake_rows),
            mock.patch.object(producer.time, "sleep", side_effect=sleeps.append),
        ):
            with self.assertRaisesRegex(ValueError, "No successful main push CI after the launcher has the controller's Pixel inputs"):
                producer.pixel_source(LAUNCHER, self.launcher_ci, CONTROLLER, wait_seconds=60, poll_seconds=5)
        self.assertEqual(sleeps, [])

    def test_waits_for_queued_then_in_progress_ci_to_succeed_without_polluting_stdout(self) -> None:
        queued = make_run(201, CONTROLLER, status="queued", conclusion=None)
        in_progress = make_run(201, CONTROLLER, status="in_progress", conclusion=None)
        succeeded = make_run(201, CONTROLLER, status="completed", conclusion="success")
        poll_states = [in_progress, succeeded, succeeded]
        sleeps: list[float] = []
        now = [0.0]

        def fake_monotonic() -> float:
            return now[0]

        def fake_sleep(seconds: float) -> None:
            sleeps.append(seconds)
            now[0] += seconds

        def fake_rows(path: str, field: str | None = None) -> list[dict]:
            return [] if "status=success" in path else [queued]

        stdout = io.StringIO()
        stderr = io.StringIO()
        with (
            mock.patch.object(producer, "pixel_inputs", side_effect=self._pixel_inputs),
            mock.patch.object(producer, "descends", side_effect=self._descends),
            mock.patch.object(producer, "github_rows", side_effect=fake_rows),
            mock.patch.object(producer, "gh_json", side_effect=poll_states),
            mock.patch.object(producer.time, "monotonic", side_effect=fake_monotonic),
            mock.patch.object(producer.time, "sleep", side_effect=fake_sleep),
            redirect_stdout(stdout),
            redirect_stderr(stderr),
        ):
            result = producer.pixel_source(LAUNCHER, self.launcher_ci, CONTROLLER, wait_seconds=120, poll_seconds=20)
        self.assertEqual(result, CONTROLLER)
        self.assertEqual(sleeps, [20, 20])
        self.assertEqual(stdout.getvalue(), "")
        self.assertIn("Waiting up to 120s", stderr.getvalue())

    def test_fails_fast_when_tracked_active_ci_concludes_non_success(self) -> None:
        active = make_run(301, CONTROLLER, status="in_progress", conclusion=None)
        failed = make_run(301, CONTROLLER, status="completed", conclusion="failure")
        sleeps: list[float] = []
        now = [0.0]
        rows_calls = 0

        def fake_monotonic() -> float:
            return now[0]

        def fake_sleep(seconds: float) -> None:
            sleeps.append(seconds)
            now[0] += seconds

        def fake_rows(path: str, field: str | None = None) -> list[dict]:
            nonlocal rows_calls
            rows_calls += 1
            if "status=success" in path:
                return []
            return [active] if rows_calls == 2 else [failed]

        with (
            mock.patch.object(producer, "pixel_inputs", side_effect=self._pixel_inputs),
            mock.patch.object(producer, "descends", side_effect=self._descends),
            mock.patch.object(producer, "github_rows", side_effect=fake_rows),
            mock.patch.object(producer, "gh_json", return_value=failed),
            mock.patch.object(producer.time, "monotonic", side_effect=fake_monotonic),
            mock.patch.object(producer.time, "sleep", side_effect=fake_sleep),
            redirect_stderr(io.StringIO()),
        ):
            with self.assertRaisesRegex(ValueError, r"Main push CI did not succeed \(301\.1=failure\).*controller's Pixel inputs"):
                producer.pixel_source(LAUNCHER, self.launcher_ci, CONTROLLER, wait_seconds=1500, poll_seconds=20)
        # Only 1 poll sleep before failing fast (did NOT wait 1500s)
        self.assertEqual(sleeps, [20])

    def test_times_out_when_active_ci_never_finishes(self) -> None:
        active = make_run(401, CONTROLLER, status="in_progress", conclusion=None)
        sleeps: list[float] = []
        now = [0.0]

        def fake_monotonic() -> float:
            return now[0]

        def fake_sleep(seconds: float) -> None:
            sleeps.append(seconds)
            now[0] += seconds

        def fake_rows(path: str, field: str | None = None) -> list[dict]:
            return [] if "status=success" in path else [active]

        with (
            mock.patch.object(producer, "pixel_inputs", side_effect=self._pixel_inputs),
            mock.patch.object(producer, "descends", side_effect=self._descends),
            mock.patch.object(producer, "github_rows", side_effect=fake_rows),
            mock.patch.object(producer, "gh_json", return_value=active),
            mock.patch.object(producer.time, "monotonic", side_effect=fake_monotonic),
            mock.patch.object(producer.time, "sleep", side_effect=fake_sleep),
            redirect_stderr(io.StringIO()),
        ):
            with self.assertRaisesRegex(ValueError, "Timed out waiting for main push CI"):
                producer.pixel_source(LAUNCHER, self.launcher_ci, CONTROLLER, wait_seconds=50, poll_seconds=20)
        self.assertEqual(sleeps, [20, 20, 10])


if __name__ == "__main__":
    unittest.main()
