#!/usr/bin/env python3
"""Unit tests for scripts/ci/check_pixel_inputs.py (Issue #2205)."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import check_pixel_inputs  # noqa: E402

LOCK_A = "b7041cce4faf186f5c6e410694b52d8ee4ef2edab8edbef58119e943089d2ce3"
LOCK_B = "1111111111111111111111111111111111111111111111111111111111111111"
NODE_SHA = "d28a96af6c38596f6d9d97c0ee531c13d238d757742387d1928de822d959e997"
PNPM_SHA = "Af+K5xtEGZA7ZcYPstydNM+LtuBtA73hEu8496NNaQTEJLpmvqXNzxKJAjC/OflYBHMUDtnJRv7zKLblI4o0Wg=="


def write_fixture(
    root: Path,
    *,
    release_lock: str = LOCK_A,
    inputs_lock: str = LOCK_A,
    nvmrc: str = "26.13.0",
    package_manager: str = "pnpm@10.24.0",
    provision_node_line: str = f"declare -A node_sha256=([26.13.0]={NODE_SHA})",
    provision_pnpm_line: str = f"declare -A pnpm_sha512=([10.24.0]='{PNPM_SHA}')",
) -> None:
    (root / "apps/app/aosp").mkdir(parents=True, exist_ok=True)
    (root / "infra/pixel-release/image").mkdir(parents=True, exist_ok=True)
    (root / "apps/app/aosp/pixel10a-release.json").write_text(
        json.dumps({"sourceLock": {"sha256": release_lock}}) + "\n",
        encoding="utf-8",
    )
    (root / "infra/pixel-release/image/inputs.json").write_text(
        json.dumps({"sourceLockSha256": inputs_lock}) + "\n",
        encoding="utf-8",
    )
    (root / ".nvmrc").write_text(nvmrc + "\n", encoding="utf-8")
    (root / "package.json").write_text(
        json.dumps({"packageManager": package_manager}) + "\n",
        encoding="utf-8",
    )
    (root / "infra/pixel-release/image/provision.sh").write_text(
        f"#!/bin/bash\n{provision_node_line}\n{provision_pnpm_line}\n",
        encoding="utf-8",
    )


class CheckPixelInputsTest(unittest.TestCase):
    def test_repository_inputs_match(self) -> None:
        repo_root = Path(__file__).resolve().parents[2]
        self.assertEqual(check_pixel_inputs.check_pixel_inputs(repo_root), [])

    def test_matching_fixture_passes(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_fixture(root)
            self.assertEqual(check_pixel_inputs.check_pixel_inputs(root), [])

    def test_detects_source_lock_drift_with_refresh_instructions(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_fixture(root, release_lock=LOCK_B, inputs_lock=LOCK_A)
            problems = check_pixel_inputs.check_pixel_inputs(root)
            self.assertEqual(len(problems), 1)
            self.assertIn("source lock drift", problems[0].lower())
            self.assertIn("gh workflow run pixel-host.yml --ref main", problems[0])
            self.assertIn(LOCK_B, problems[0])
            self.assertIn(LOCK_A, problems[0])

    def test_detects_node_version_drift(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_fixture(root, nvmrc="26.14.0")
            problems = check_pixel_inputs.check_pixel_inputs(root)
            self.assertEqual(len(problems), 1)
            self.assertIn("26.14.0", problems[0])
            self.assertIn("node_sha256", problems[0])
            self.assertIn("gh workflow run pixel-host.yml --ref main", problems[0])

    def test_detects_pnpm_version_drift(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_fixture(root, package_manager="pnpm@10.25.0")
            problems = check_pixel_inputs.check_pixel_inputs(root)
            self.assertEqual(len(problems), 1)
            self.assertIn("10.25.0", problems[0])
            self.assertIn("pnpm_sha512", problems[0])
            self.assertIn("gh workflow run pixel-host.yml --ref main", problems[0])

    def test_detects_multiple_drifts_at_once(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_fixture(root, release_lock=LOCK_B, nvmrc="26.14.0", package_manager="pnpm@10.25.0")
            problems = check_pixel_inputs.check_pixel_inputs(root)
            self.assertEqual(len(problems), 3)


if __name__ == "__main__":
    unittest.main()
