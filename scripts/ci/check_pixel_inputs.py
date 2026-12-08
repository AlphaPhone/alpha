#!/usr/bin/env python3
"""Offline CI check that detects Pixel host input drift early (Issue #2205).

Verifies:
1. apps/app/aosp/pixel10a-release.json .sourceLock.sha256 matches
   infra/pixel-release/image/inputs.json .sourceLockSha256.
2. .nvmrc Node version has a pinned SHA-256 entry in
   infra/pixel-release/image/provision.sh (node_sha256).
3. package.json .packageManager pnpm version has a pinned SHA-512 entry in
   infra/pixel-release/image/provision.sh (pnpm_sha512).
"""

from __future__ import annotations

import json
import re
import sys
from pathlib import Path

SHA256_RE = re.compile(r"^[0-9a-f]{64}$")
SEMVER_RE = re.compile(r"^[0-9]+\.[0-9]+\.[0-9]+$")
PKG_MANAGER_RE = re.compile(r"^pnpm@([0-9]+\.[0-9]+\.[0-9]+)$")
NODE_MAP_RE = re.compile(r"declare\s+-A\s+node_sha256=\(([^)]*)\)")
PNPM_MAP_RE = re.compile(r"declare\s+-A\s+pnpm_sha512=\(([^)]*)\)")
MAP_ENTRY_RE = re.compile(r"\[([^\]\s]+)\]=('[^']+'|\"[^\"]+\"|[^\s)]+)")


def parse_bash_assoc(script: str, pattern: re.Pattern[str], label: str) -> dict[str, str]:
    match = pattern.search(script)
    if not match:
        raise ValueError(f"Could not find {label} associative array in infra/pixel-release/image/provision.sh")
    entries: dict[str, str] = {}
    for key, raw_value in MAP_ENTRY_RE.findall(match.group(1)):
        value = raw_value.strip("'\"")
        entries[key] = value
    return entries


def check_pixel_inputs(root: Path) -> list[str]:
    problems: list[str] = []

    release_path = root / "apps/app/aosp/pixel10a-release.json"
    inputs_path = root / "infra/pixel-release/image/inputs.json"
    nvmrc_path = root / ".nvmrc"
    package_path = root / "package.json"
    provision_path = root / "infra/pixel-release/image/provision.sh"

    release = json.loads(release_path.read_text(encoding="utf-8"))
    inputs = json.loads(inputs_path.read_text(encoding="utf-8"))

    release_lock = release.get("sourceLock", {}).get("sha256")
    inputs_lock = inputs.get("sourceLockSha256")
    if not isinstance(release_lock, str) or not SHA256_RE.fullmatch(release_lock):
        problems.append(
            f"apps/app/aosp/pixel10a-release.json has invalid sourceLock.sha256: {release_lock!r}"
        )
    if not isinstance(inputs_lock, str) or not SHA256_RE.fullmatch(inputs_lock):
        problems.append(
            f"infra/pixel-release/image/inputs.json has invalid sourceLockSha256: {inputs_lock!r}"
        )
    if (
        isinstance(release_lock, str)
        and isinstance(inputs_lock, str)
        and SHA256_RE.fullmatch(release_lock)
        and SHA256_RE.fullmatch(inputs_lock)
        and release_lock != inputs_lock
    ):
        problems.append(
            "Pixel source lock drift detected (Issue #2205):\n"
            f"  apps/app/aosp/pixel10a-release.json .sourceLock.sha256 = {release_lock}\n"
            f"  infra/pixel-release/image/inputs.json .sourceLockSha256 = {inputs_lock}\n"
            "  Refresh the private Pixel input snapshot and update infra/pixel-release/image/inputs.json\n"
            "  (see docs/development.md#cut-a-pixel-release-from-github), then dispatch:\n"
            "    gh workflow run pixel-host.yml --ref main"
        )

    provision = provision_path.read_text(encoding="utf-8")
    try:
        node_map = parse_bash_assoc(provision, NODE_MAP_RE, "node_sha256")
    except ValueError as err:
        problems.append(str(err))
        node_map = {}

    try:
        pnpm_map = parse_bash_assoc(provision, PNPM_MAP_RE, "pnpm_sha512")
    except ValueError as err:
        problems.append(str(err))
        pnpm_map = {}

    node_version = nvmrc_path.read_text(encoding="utf-8").strip()
    if not SEMVER_RE.fullmatch(node_version):
        problems.append(f".nvmrc must contain a single semver version, found: {node_version!r}")
    elif node_version not in node_map or not SHA256_RE.fullmatch(node_map[node_version]):
        problems.append(
            "Node version drift detected for Pixel host image (Issue #2205):\n"
            f"  .nvmrc pins Node {node_version}, but infra/pixel-release/image/provision.sh node_sha256\n"
            f"  only pins: {sorted(node_map.keys())}\n"
            f"  Add [{node_version}]=<sha256> from https://nodejs.org/dist/v{node_version}/SHASUMS256.txt\n"
            "  to node_sha256 in infra/pixel-release/image/provision.sh, then dispatch:\n"
            "    gh workflow run pixel-host.yml --ref main"
        )

    package_json = json.loads(package_path.read_text(encoding="utf-8"))
    package_manager = package_json.get("packageManager", "")
    pm_match = PKG_MANAGER_RE.fullmatch(package_manager) if isinstance(package_manager, str) else None
    if not pm_match:
        problems.append(f"package.json packageManager must match pnpm@X.Y.Z, found: {package_manager!r}")
    else:
        pnpm_version = pm_match.group(1)
        if pnpm_version not in pnpm_map or len(pnpm_map[pnpm_version]) < 64:
            problems.append(
                "pnpm version drift detected for Pixel host image (Issue #2205):\n"
                f"  package.json pins pnpm@{pnpm_version}, but infra/pixel-release/image/provision.sh pnpm_sha512\n"
                f"  only pins: {sorted(pnpm_map.keys())}\n"
                f"  Add [{pnpm_version}]='<base64-sha512>' for pnpm-{pnpm_version}.tgz\n"
                "  to pnpm_sha512 in infra/pixel-release/image/provision.sh, then dispatch:\n"
                "    gh workflow run pixel-host.yml --ref main"
            )

    return problems


def main(argv: list[str]) -> int:
    root = Path(argv[1]).resolve() if len(argv) > 1 else Path(__file__).resolve().parents[2]
    problems = check_pixel_inputs(root)
    if problems:
        for problem in problems:
            print(problem, file=sys.stderr)
        return 1
    print("Pixel host inputs match pixel10a-release.json, .nvmrc, and package.json.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main(sys.argv))
