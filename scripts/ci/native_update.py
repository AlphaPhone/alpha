"""Publish only the Headless Core from the signed suite matching a protected launcher publication."""
# spec/app/image/index.md, "The native Pixel build keeps each admitted app intact through signing"
# spec/app/update/index.md, "Each installed flavor selects only the well-formed release matching its own flavor and signing root"
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
from urllib.parse import urlencode, urljoin, urlsplit

import app_update_producer as release
from app_update_producer import REPOSITORY, REPOSITORY_ID, decode, gh_json, github_rows, positive_id, require

SUITE_WORKFLOW = "release-suite-apks.yml"
CORE_TAG = "app-stable-alphacompute-core"
FILE = "alpha-update-stable.json"
BASE = f"https://github.com/{REPOSITORY}/releases/download"
CORE_URL = f"{BASE}/{CORE_TAG}/{FILE}"
APP_URL = f"{BASE}/app-stable-alphacompute/{FILE}"
APK = "alpha-core-headless-release.apk"
HOSTS = {"github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"}


def public(url, size, digest=None):
    """Check anonymously with a fresh connection on each redirect and a strict byte limit."""
    for _ in range(4):
        target = urlsplit(url)
        require(target.scheme == "https" and target.netloc in HOSTS and not target.fragment,
                "Unexpected public download host")
        client = http.client.HTTPSConnection(target.netloc, timeout=90)
        try:
            client.request("GET", target.path + ("?" + target.query if target.query else ""),
                           headers={"Cache-Control": "no-cache", "User-Agent": "Alpha-release"})
            response = client.getresponse()
            if response.status in (301, 302, 303, 307, 308):
                location = response.getheader("Location")
                require(location, "Missing asset redirect")
                url = urljoin(url, location)
                continue
            require(response.status == 200, f"Anonymous download returned {response.status}")
            if digest is None:
                require(size <= 65536, "Manifest bound exceeded")
                data = response.read(size + 1)
                require(0 < len(data) <= size, "Empty or oversized manifest")
                return data
            count, checksum = 0, hashlib.sha256()
            while block := response.read(262144):
                count += len(block)
                require(count <= size, "Oversized release download")
                checksum.update(block)
            require(count == size and checksum.hexdigest() == digest, "Public download differs from the signed APK")
            return None
        finally:
            client.close()
    raise ValueError("Too many release redirects")


def source(publication):
    require(positive_id(publication), "Expected a launcher publication")
    run = gh_json(f"repos/{REPOSITORY}/actions/runs/{publication}")
    require(run["id"] == int(publication) and run["event"] == "workflow_dispatch" and
            run["path"] == ".github/workflows/release.yml" and run["head_branch"] == "main" and
            all(run[key]["id"] == REPOSITORY_ID for key in ("repository", "head_repository")),
            "Unexpected launcher publication")
    attempt, files = release.published_launcher(run)
    receipt = decode(files["private-storage-receipt.json"])
    live = decode(public(APP_URL, 65536))
    push = release.delivery_push(receipt)
    version = push["version"]
    commit = push["sourceSha"]
    require(live == decode(files[FILE]) and live["variant"] == "launcher" and live["schema"] == "alpha-update/v1"
            and type(version) is int and 0 < version <= 2100000000 and version == live["versionCode"] == receipt["number"]
            and live["sha256"] == receipt["sha256"] and live["sizeBytes"] == receipt["bytes"]
            and receipt["public"] is False, "Launcher release changed or its protected delivery differs")
    query = urlencode({"event": "push", "branch": "main", "status": "success", "head_sha": commit, "per_page": 1})
    matching = gh_json(f"repos/{REPOSITORY}/actions/workflows/ci.yml/runs?{query}")["workflow_runs"]
    require(len(matching) == 1 and release.green_ci(str(matching[0]["id"]), matching[0]["run_attempt"])["head_sha"] == commit,
            "No successful main CI for this native release")
    return commit, str(version), attempt, run["created_at"]


def queue(publication):
    commit, version, attempt, created = source(publication)
    title = f"Native v{version} for launcher {publication}.{attempt}"
    workflow = f"actions/workflows/{SUITE_WORKFLOW}"
    query = urlencode({"event": "workflow_dispatch", "branch": "main", "created": ">=" + created, "head_sha": commit})
    runs = [row for row in github_rows(f"{workflow}/runs?{query}", "workflow_runs")
            if row["display_title"] == title and row["conclusion"] not in ("failure", "cancelled", "timed_out")]
    require(len(runs) <= 1, "Ambiguous native suite for this publication")
    if runs:
        run_id = runs[0]["id"]
    else:
        require(gh_json(f"repos/{REPOSITORY}/git/ref/heads/main")["object"]["sha"] == commit,
                "main advanced before the native build. Wait for its own verified publication.")
        payload = {"ref": "main", "inputs": {"version_code": version, "include_headless_core": True,
                   "include_capacitor_suite": False, "publish_release": True, "launcher_publication": f"{publication}.{attempt}"}}
        answer = subprocess.check_output(["gh", "api", "--method", "POST", "-H", "X-GitHub-Api-Version: 2026-03-10",
                                          f"repos/{REPOSITORY}/{workflow}/dispatches", "--input", "-"],
                                         input=json.dumps(payload).encode(), timeout=90)
        run_id = decode(answer)["workflow_run_id"]
    require(type(run_id) is int and run_id > 0, "No suite run id")
    print(f"Waiting for https://github.com/{REPOSITORY}/actions/runs/{run_id}", flush=True)
    for _ in range(480):
        time.sleep(15)
        run = gh_json(f"repos/{REPOSITORY}/actions/runs/{run_id}")
        require(run["id"] == run_id and run["head_branch"] == "main" and run["head_sha"] == commit
                and run["event"] == "workflow_dispatch" and run["path"] == f".github/workflows/{SUITE_WORKFLOW}"
                and all(run[key]["id"] == REPOSITORY_ID for key in ("repository", "head_repository")),
                "Native release ran against another source")
        if run["status"] == "completed":
            require(run["conclusion"] == "success" and run["display_title"] == title and positive_id(str(run["run_attempt"])),
                    "No successful native suite publication")
            with open(os.environ["GITHUB_OUTPUT"], "a") as output:
                print(f"suite_run={run_id}\nsuite_attempt={run['run_attempt']}", file=output)
            return
    raise ValueError("Native suite publication did not finish in two hours")


def authorization():
    publication, expected = os.environ["LAUNCHER_PUBLICATION"].split(".")
    require(positive_id(expected), "Invalid publication attempt")
    commit, version, attempt, _ = source(publication)
    require(commit == os.environ["GITHUB_SHA"] and version == os.environ["RESOLVED_VERSION"] and attempt == expected,
            "Native APKs must come from the same source and version as the protected launcher")
    return commit, version


def inventory(record):
    rows = github_rows(f"releases/{record['id']}/assets")
    require(len(set(row["name"] for row in rows)) == len(rows) and all(row["state"] == "uploaded" for row in rows),
            "Duplicate or unfinished release asset")
    return {row["name"]: (row["size"], row["digest"]) for row in rows}


def fingerprint(path):
    with path.open("rb") as stream:
        return path.stat().st_size, "sha256:" + hashlib.file_digest(stream, "sha256").hexdigest()


def verify_suite(tag, commit, assets):
    record = release.versioned_release(tag)
    require(record and record["draft"] is False and record["target_commitish"] == commit
            and gh_json(f"repos/{REPOSITORY}/commits/{tag}")["sha"] == commit,
            "Suite tag belongs to another source")
    require(inventory(record) == {path.name: fingerprint(path) for path in assets}, "Published suite differs from signed files")


def offer(directory, commit, version, signer):
    manifest = decode((directory / "build-manifest.json").read_bytes())
    require(manifest == {"sourceSha": commit, "runId": os.environ["GITHUB_RUN_ID"],
            "runAttempt": os.environ["GITHUB_RUN_ATTEMPT"], "requestedVersionCode": version,
            "resolvedVersion": version, "includeHeadlessCore": True, "includeCapacitorSuite": False,
            "headlessCoreApk": APK, "apkCount": 22} and len(list(directory.glob("*.apk"))) == 22,
            "Expected one matching Core and the 21 native apps")
    core = directory / APK
    aapt = str(Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0/aapt2")
    badging = subprocess.check_output([aapt, "dump", "badging", str(core)], text=True)
    fields = re.findall(r"^package: name='ai\.alphacompute\.alphaphone' versionCode='([0-9]+)' versionName='([^']+)'", badging, re.M)
    require(len(fields) == 1 and fields[0][0] == version, "Core version mismatch")
    tree = subprocess.check_output([aapt, "dump", "xmltree", str(core), "--file", "AndroidManifest.xml"], text=True)
    pin = "sha256:" + hashlib.sha256(CORE_URL.encode()).hexdigest()
    require("android.intent.category.HOME" not in tree and re.search(
        r':name\(0x01010003\)="ai\.alphacompute\.alphaphone\.UPDATE_MANIFEST_SHA256"[^\n]*\n\s*A: [^\n]*:value\(0x01010024\)="'
        + re.escape(pin) + '"', tree), "Core does not pin the native update endpoint")
    size, checksum = fingerprint(core)
    require(0 < size <= 2 * 1024**3 and re.fullmatch(r"[0-9a-f]{64}", signer), "Invalid Core release")
    return {"schema": "alpha-update/v1", "variant": "core", "versionCode": int(version), "versionName": fields[0][1],
            "signerSha256": signer, "apkUrl": f"{BASE}/suite-v{version}/{APK}", "sizeBytes": size, "sha256": checksum[7:]}


def manifest_bytes(candidate):
    return (json.dumps(candidate, indent=2) + "\n").encode()


def check_pointer(candidate, assets):
    version = candidate["versionCode"]
    history = {int(match[1]): value for name, value in assets.items()
               if (match := re.fullmatch(r"alpha-update-([1-9][0-9]{0,9})\.json", name))}
    require(history and max(history) <= version, "Refusing an older Core release")
    if FILE not in assets:
        # A previous upload can stop between deleting and recreating the live asset.
        # Only its already-retained, signed and re-admitted offer may repair the gap.
        data = manifest_bytes(candidate)
        require(history.get(version) == (len(data), "sha256:" + hashlib.sha256(data).hexdigest()),
                "The Core channel needs reconciliation before another promotion")
        return None
    old = public(CORE_URL, 65536)
    before = decode(old)
    previous = before["versionCode"]
    expected = len(old), "sha256:" + hashlib.sha256(old).hexdigest()
    require(type(previous) is int and 0 < previous <= version and history.get(previous) == assets[FILE] == expected
            and before["schema"] == "alpha-update/v1" and before["variant"] == "core"
            and before["signerSha256"] == candidate["signerSha256"]
            and before["apkUrl"] == f"{BASE}/suite-v{previous}/{APK}",
            "Existing Core pointer differs from retained release history")
    if previous == version:
        require(before == candidate, "Cannot repurpose a Core version")
    return previous


def publish(directory, commit, version, signer):
    candidate = offer(directory, commit, version, signer)
    suite = f"suite-v{version}"
    files = sorted(directory.glob("*.apk")) + [directory / "build-manifest.json", directory / "SHA256SUMS.txt"]
    verify_suite(suite, commit, files)
    public(candidate["apkUrl"], candidate["sizeBytes"], candidate["sha256"])
    record = release.versioned_release(CORE_TAG)
    before = inventory(record) if record else {}
    if record:
        require(record["draft"] is False, "Stable Core channel must be public")
        previous = check_pointer(candidate, before)
        if previous == int(version):
            print(f"Core v{version} is already verified")
            return
    with tempfile.TemporaryDirectory() as tmp:
        pointer = Path(tmp) / FILE
        retained = Path(tmp) / f"alpha-update-{version}.json"
        pointer.write_bytes(manifest_bytes(candidate))
        retained.write_bytes(pointer.read_bytes())
        stamp = fingerprint(pointer)
        require(authorization() == (commit, version), "Stable publication changed during verification")
        verify_suite(suite, commit, files)
        if record is None:
            require(release.versioned_release(CORE_TAG) is None, "Core channel appeared during publication")
            subprocess.run(["gh", "release", "create", CORE_TAG, str(retained), str(pointer), "--repo", REPOSITORY,
                            "--target", commit, "--prerelease", "--latest=false", "--title", "Alpha Core updates",
                            "--notes", "Signed updates for Headless Core on native Alpha phones. Launcher3 and companion apps are delivered with the OS."],
                           check=True, timeout=90)
        else:
            require(inventory(record) == before, "Core channel changed during verification")
            require(before.get(retained.name, stamp) == stamp, "Cannot replace the retained Core manifest")
            if retained.name not in before:
                subprocess.run(["gh", "release", "upload", CORE_TAG, str(retained), "--repo", REPOSITORY],
                               check=True, timeout=90)
            expected = {**before, retained.name: stamp}
            require(inventory(record) == expected and release.versioned_release(CORE_TAG) == record,
                    "Core manifest archive does not match")
            check_pointer(candidate, expected)
            # The mutable pointer is the only replaceable asset. Versioned manifests and all APKs are immutable.
            upload = ["gh", "release", "upload", CORE_TAG, str(pointer), "--repo", REPOSITORY]
            try:
                subprocess.run(upload + (["--clobber"] if FILE in expected else []), check=True, timeout=90)
            except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
                remaining = inventory(record)
                require(release.versioned_release(CORE_TAG) == record
                        and {k: v for k, v in remaining.items() if k != FILE} == {k: v for k, v in expected.items() if k != FILE},
                        "Core release changed during the upload")
                if FILE not in remaining:
                    subprocess.run(upload, check=True, timeout=90)
                elif remaining[FILE] != stamp:
                    raise
        final = release.versioned_release(CORE_TAG)
        require(final and (record is None or final == record) and not final["draft"]
                and inventory(final) == {**before, retained.name: stamp, FILE: stamp}, "Core pointer or archive differs")
        for attempt in range(6):
            try:
                if public(CORE_URL, 65536) == pointer.read_bytes():
                    print(f"Verified Headless Core v{version} at {CORE_URL}")
                    return
            except (ValueError, OSError, http.client.HTTPException):
                if attempt == 5:
                    raise
            time.sleep(5)
        raise ValueError("Anonymous readback of the Core manifest differs")


if __name__ == "__main__":
    try:
        if sys.argv[1:] == ["queue"]:
            queue(os.environ["GITHUB_RUN_ID"])
        elif sys.argv[1:] == ["authorize"]:
            authorization()
        elif sys.argv[1:] == ["publish"]:
            sha, number = authorization()
            publish(Path(os.environ["RUNNER_TEMP"]) / "signed-apks", sha, number,
                    decode(Path("apps/app/aosp/signing/release-signer.json").read_bytes())["signerSha256"])
        else:
            raise ValueError("Expected queue, authorize or publish")
    except (KeyError, TypeError, ValueError, OSError, http.client.HTTPException, subprocess.SubprocessError) as error:
        sys.exit(f"Native update refused: {type(error).__name__}: {error}" if isinstance(error, ValueError)
                 else f"Native update refused: {type(error).__name__}")
