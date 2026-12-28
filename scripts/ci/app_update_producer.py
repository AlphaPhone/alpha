"""Admit the reviewed producer route and the immutable GitHub candidate archive."""
import argparse
from contextlib import contextmanager
from functools import cache
import hashlib
import http.client
from io import BytesIO
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
from urllib.parse import quote, urlencode
from zipfile import ZipFile

REPOSITORY = "AlphaPhone/alpha"
ALLOWED_REPOSITORIES = frozenset({
    "alphaphone/alpha",
    "eliza-research/alpha",
    "eliza-research/alphaphone",
    "alphacompute/alpha",
    "alphacompute/alphaphone",
})
REPOSITORY_ID = 1396333361
WORKFLOW = ".github/workflows/resident-android.yml"
WORKFLOW_ID = 373209004
CANDIDATE_PACKAGE = "ai.alphacompute.alphaphone"
CANDIDATE = "github-main-candidate"
PRIVATE_RUNNER = "root-reviewed-private-runner"
HOSTED_DISPATCH = "github-dispatch"
MAX_ARCHIVE_BYTES = 1_500_000_000
STANDARD_APK_MEMBER_BYTES = 400_000_000
PRIVATE_APK_BUCKET = "alpha-aosp-lab-20261024-private-apks"
RELEASE_DELIVERY_ARTIFACT = r"release-delivery-([1-9]\d*)-([1-9]\d*)"
RELEASE_LEDGER_ARTIFACT = "release-ledger"
ARTIFACT_PINS = {
    "upload": {
        "330a01c490aca151604b8cf639adc76d48f6c5d4": "v5",
        "cf430e030ddbb5b0abf93d22962f4752f3646cd9": "v7",
    },
    "download": {
        "634f93cb2916e3fdff6788551b99b062d0335ce0": "v5",
        "9000827ccba6bdab643e8b6fd33ac0654aef8333": "v8",
    },
}
PIXEL_BOARD = "apps/app/aosp/pixel10a.json"
PIXEL_BRANDING = "apps/app/aosp/branding"
PIXEL_PATCH_LIST = f"{PIXEL_BRANDING}/pixel-image-patches.json"
PIXEL_ENROLLMENT = "apps/app/aosp/pixel10a-enrollment.json"
PIXEL_INPUTS = (
    ".nvmrc", "eliza.lock.json", "apps/app/scripts/pixel-source.ts", "apps/app/scripts/aosp.ts",
    "packages/cli/src/commands/pixel-release.ts", "packages/cli/src/commands/pixel-image-policy.ts",
    "apps/app/aosp/pixel10a-release.json", "apps/app/aosp/pixel10a-ota-channel.json", PIXEL_ENROLLMENT,
    "apps/app/aosp/pixel10a-qualification.json", "apps/app/aosp/pilot-system-update-enrollment.json", "apps/app/aosp/signing",
    f"{PIXEL_BRANDING}/keyboard-overlay", f"{PIXEL_BRANDING}/navigation-overlay",
    f"{PIXEL_BRANDING}/branding.mk", f"{PIXEL_BRANDING}/require-system-updater.mk", PIXEL_PATCH_LIST,
)
SHA = re.compile(r"[0-9a-f]{64}")
COMMIT = re.compile(r"[0-9a-f]{40}")
NUMBER = re.compile(r"[1-9][0-9]{0,15}")
CANDIDATE_NAME = re.compile(r"app-native-candidate-([1-9][0-9]{0,9})-([0-9a-f]{40})-([1-9][0-9]{0,15})-([1-9][0-9]{0,15})")
CANDIDATE_FIELDS = {"producerRunAttempt", "candidateReceiptSHA256"}
GITHUB_FIELDS = CANDIDATE_FIELDS | {"producerRunId", "artifactId"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def pairs(rows):
    value = {}
    for key, item in rows:
        require(key not in value, "Duplicate JSON field")
        value[key] = item
    return value


def decode(data):
    return json.loads(data.decode("utf-8", errors="strict"), object_pairs_hook=pairs,
                      parse_constant=lambda _: (_ for _ in ()).throw(ValueError("Non-JSON number")))


def matches(pattern, value):
    return isinstance(value, str) and pattern.fullmatch(value) is not None


def positive_id(value):
    return matches(NUMBER, value) and int(value) <= 2**53 - 1


def producer_kind(plan):
    require("rotation" not in plan, "Signing plans carry no signing-key rotation: Alpha signs with one key")
    if "producerKind" not in plan:
        require(plan.get("privateStorage") is None and not CANDIDATE_FIELDS.intersection(plan) and
                "privateProducerReceiptSHA256" not in plan, "Mixed producer routes")
        return HOSTED_DISPATCH
    kind = plan["producerKind"]
    if kind == PRIVATE_RUNNER:
        require(isinstance(plan.get("privateStorage"), dict) and not GITHUB_FIELDS.intersection(plan) and
                matches(SHA, plan.get("privateProducerReceiptSHA256")), "Invalid private runner producer")
        return kind
    require(kind == CANDIDATE, "Unknown producer kind")
    require("privateProducerReceiptSHA256" not in plan, "Candidate cannot claim a private runner receipt")
    candidate_transport_pins(plan)
    require(matches(COMMIT, plan.get("sdkCommit")) and
            matches(SHA, plan.get("candidateReceiptSHA256")), "Invalid exact candidate producer pins")
    require(isinstance(plan.get("updateChannel"), dict) and plan["updateChannel"].get("kind") == "public",
            "Candidate requires public update channel")
    require(isinstance(plan.get("privateStorage"), dict) and
            "recipientCertificateSHA256" not in plan and "encryptedArtifactApproved" not in plan,
            "Candidate requires an exact private mirror and private signed delivery")
    return kind


def input_contract(plan):
    """Bind every immutable archive input: the one launcher APK."""
    producer_kind(plan)
    pins = plan.get("unsignedApkSHA256")
    require(isinstance(pins, dict), "Missing unsigned APK pins")
    require(set(pins) == {"launcher"}, "Unexpected release variants: only the launcher APK is signed")
    package = plan.get("applicationId", CANDIDATE_PACKAGE)
    require(package == CANDIDATE_PACKAGE, "Unsupported installation identity: Alpha releases only its own app id")
    return {"variants": ("launcher",), "runtimeProfile": "native",
            "packageName": package}


class RetiredSignerRecord(ValueError):
    """apps/app/aosp/signing/release-signer.json carries a retired field that must be removed."""


def retired_signer_problems(descriptor):
    """Alpha version 49 phones are wiped, not upgraded in place (owner decision 2026-11-15): one
    signing key and no rotation. A standalone pin left in an existing approval is inert, since
    input_contract admits launcher-only plans."""
    problems = []
    if not isinstance(descriptor, dict):
        return problems
    if "apkSigningRotation" in descriptor:
        problems.append("apps/app/aosp/signing/release-signer.json still has apkSigningRotation; Alpha no longer rotates its "
                        "signing key for version 49 phones. Delete the apkSigningRotation object "
                        "from apps/app/aosp/signing/release-signer.json.")
    return problems


def require_current_signer_record(descriptor):
    """Refuse a signer record with a retired field instead of ignoring it."""
    problems = retired_signer_problems(descriptor)
    if problems:
        raise RetiredSignerRecord(" ".join(problems))
    return descriptor


def release_contract(plan):
    """Only the launcher may be signed, exported or qualified for a new release."""
    return {**input_contract(plan), "variants": ("launcher",)}


def archive_pins(plan):
    require(type(plan.get("archiveBytes")) is int and 0 < plan["archiveBytes"] <= MAX_ARCHIVE_BYTES and
            matches(SHA, plan.get("archiveSHA256")), "Invalid exact producer archive pins")


def candidate_transport_pins(plan):
    require(positive_id(plan.get("producerRunId")) and positive_id(plan.get("artifactId")) and
            type(plan.get("producerRunAttempt")) is int and 0 < plan["producerRunAttempt"] <= 2**53 - 1 and
            type(plan.get("versionCode")) is int and 0 < plan["versionCode"] <= 2_100_000_000 and
            matches(COMMIT, plan.get("alphaCommit")), "Invalid exact candidate producer pins")
    archive_pins(plan)


def validate_private_storage(plan):
    storage = plan["privateStorage"]
    require(storage["bucket"] == PRIVATE_APK_BUCKET, "Unexpected private bucket")
    sha = plan["archiveSHA256"]
    require(isinstance(sha, str) and re.fullmatch(r"[0-9a-f]{64}", sha), "Invalid archive digest")
    require(storage["inputObject"] == f"unsigned/{sha}.zip", "Input object must bind the archive digest")
    require(isinstance(storage["inputGeneration"], str) and
            re.fullmatch(r"[1-9][0-9]{0,24}", storage["inputGeneration"]), "Exact input generation required")
    require(re.fullmatch(r"signed/" + sha + r"/[0-9a-f]{32}/signed-apks.tar",
                         storage["outputObject"]), "Invalid exclusive delivery object")
    require(type(plan["archiveBytes"]) is int and 0 < plan["archiveBytes"] <= MAX_ARCHIVE_BYTES,
            "Invalid archive byte bound")
    require(producer_kind(plan) in (PRIVATE_RUNNER, CANDIDATE), "Unreviewed private producer kind")
    return storage


def apk_member_limit(kind, contract=None):
    private_native = kind == PRIVATE_RUNNER and contract is not None and \
        contract.get("runtimeProfile") == "native" and contract.get("packageName") == CANDIDATE_PACKAGE
    return MAX_ARCHIVE_BYTES if kind == CANDIDATE or private_native else STANDARD_APK_MEMBER_BYTES


def copy_verified(source, size, expected_digest, failure, destination=None):
    digest = hashlib.sha256()
    remaining = size
    while chunk := source.read(min(1024 * 1024, remaining + 1)):
        remaining -= len(chunk)
        require(remaining >= 0, failure)
        digest.update(chunk)
        if destination is not None:
            destination.write(chunk)
    require(remaining == 0 and digest.hexdigest() == expected_digest, failure)


RUN_ATTEMPT = re.compile(rf"repos/{re.escape(REPOSITORY)}/actions/runs/[1-9][0-9]*/attempts/[1-9][0-9]*")
completed_attempts = {}


def gh_json(endpoint):
    """Read one GitHub API document; a completed run attempt never changes, so one command reads it once."""
    if endpoint in completed_attempts:
        return completed_attempts[endpoint]
    result = subprocess.run(["gh", "api", endpoint], check=True, capture_output=True, timeout=60)
    require(len(result.stdout) <= 1024**2, "GitHub producer metadata exceeds bound")
    document = json.loads(result.stdout)
    if RUN_ATTEMPT.fullmatch(endpoint) and document.get("status") == "completed":
        completed_attempts[endpoint] = document
    return document


def verify_github_candidate(plan, api, artifact=None):
    candidate_transport_pins(plan)
    run_id, attempt = plan["producerRunId"], plan["producerRunAttempt"]
    source, version = plan["alphaCommit"], plan["versionCode"]
    run = api(f"repos/{REPOSITORY}/actions/runs/{run_id}/attempts/{attempt}")
    require(run["id"] == int(run_id) and run["run_attempt"] == attempt and run["run_number"] == version and
            run["event"] == "push" and run["head_branch"] == "main" and run["head_sha"] == source and
            run["workflow_id"] == WORKFLOW_ID and run["path"] == WORKFLOW and
            run["status"] == "completed" and run["conclusion"] == "success" and
            all(run[key]["id"] == REPOSITORY_ID and run[key]["full_name"].lower() in ALLOWED_REPOSITORIES
                for key in ("repository", "head_repository")), "Candidate producer run attempt differs")
    artifact_id = plan["artifactId"]
    if artifact is None:
        artifact = api(f"repos/{REPOSITORY}/actions/artifacts/{artifact_id}")
    provenance = artifact["workflow_run"]
    # Artifacts expose the run ID, not its attempt. The trusted workflow names
    # each attempt separately and the admitted archive contains its own receipt.
    require(artifact["id"] == int(artifact_id) and artifact["expired"] is False and
            artifact["name"] == f"app-native-candidate-{version}-{source}-{run_id}-{attempt}" and
            artifact["size_in_bytes"] == plan["archiveBytes"] and
            artifact["digest"] == "sha256:" + plan["archiveSHA256"] and
            provenance["id"] == int(run_id) and provenance["head_sha"] == source and
            provenance["head_branch"] == "main" and
            provenance["repository_id"] == provenance["head_repository_id"] == REPOSITORY_ID,
            "Candidate GitHub artifact differs from the reviewed archive")


def github_candidate(plan, api=gh_json):
    require(producer_kind(plan) == CANDIDATE, "Expected a main-push candidate plan")
    verify_github_candidate(plan, api)


def github_candidate_download_pins(artifact_id, api=gh_json):
    require(positive_id(artifact_id), "Exact candidate artifact ID required")
    artifact = api(f"repos/{REPOSITORY}/actions/artifacts/{artifact_id}")
    require(isinstance(artifact, dict) and artifact.get("id") == int(artifact_id) and
            artifact.get("expired") is False, "Candidate artifact identity or expiry differs")
    name = artifact.get("name")
    identity = CANDIDATE_NAME.fullmatch(name) if isinstance(name, str) else None
    require(identity is not None, "Expected a main-push candidate artifact name")
    version, source, run_id, attempt = identity.groups()
    remote_digest = artifact.get("digest")
    require(isinstance(remote_digest, str) and remote_digest.startswith("sha256:"),
            "Candidate artifact has no SHA-256")
    pins = {"artifactId": artifact_id, "archiveBytes": artifact.get("size_in_bytes"),
            "archiveSHA256": remote_digest.removeprefix("sha256:"), "alphaCommit": source,
            "versionCode": int(version), "producerRunId": run_id, "producerRunAttempt": int(attempt)}
    verify_github_candidate(pins, api, artifact)
    return pins


def download_github_archive(plan, destination):
    import resource

    archive_pins(plan)
    require(positive_id(plan.get("artifactId")), "Exact producer artifact ID required")
    size = plan["archiveBytes"]

    def bound():
        resource.setrlimit(resource.RLIMIT_FSIZE, (size, size))

    endpoint = f"repos/{REPOSITORY}/actions/artifacts/{plan['artifactId']}/zip"
    with destination.open("xb") as target:
        subprocess.run(["gh", "api", endpoint], stdout=target, stderr=subprocess.DEVNULL, check=True,
                       timeout=420, preexec_fn=bound)
    with destination.open("rb") as stream:
        require(destination.stat().st_size == size and
                hashlib.file_digest(stream, "sha256").hexdigest() == plan["archiveSHA256"],
                "Downloaded GitHub producer archive differs from reviewed bytes")


def release_producer(run, run_id, event, conclusion="success"):
    require(run["id"] == int(run_id) and run["event"] == event and run["path"] == ".github/workflows/release.yml"
            and run["head_branch"] == "main" and matches(COMMIT, run["head_sha"])
            and run["status"] == "completed" and run["conclusion"] == conclusion
            and all(run[key]["id"] == REPOSITORY_ID for key in ("repository", "head_repository")),
            "Unexpected main release workflow identity or outcome")
    return run


def launcher_run(run_id, attempt, event, conclusion="success"):
    require(positive_id(run_id) and positive_id(attempt), "Invalid launcher workflow run or attempt")
    run = gh_json(f"repos/{REPOSITORY}/actions/runs/{run_id}/attempts/{attempt}")
    require(run["run_attempt"] == int(attempt), "Different launcher run attempt")
    return release_producer(run, run_id, event, conclusion)


def source_of_push(run):
    version = 1000 + run["run_number"]
    require(1000 < version <= 2100000000, "Launcher version exceeds Android's limit")
    return {"pushRun": str(run["id"]), "pushAttempt": str(run["run_attempt"]), "sourceSha": run["head_sha"], "version": version}


def launcher_source(run_id, attempt):
    return source_of_push(launcher_run(run_id, attempt, "push"))


def green_ci(run_id, attempt, wait=False):
    require(positive_id(run_id) and positive_id(str(attempt)), "Invalid main CI identity")
    endpoint = f"repos/{REPOSITORY}/actions/runs/{run_id}/attempts/{attempt}"
    for remaining in range(12 if wait else 1, 0, -1):
        run = gh_json(endpoint)
        require(run["id"] == int(run_id) and run["run_attempt"] == int(attempt)
                and run["path"] == ".github/workflows/ci.yml" and run["event"] == "push"
                and run["head_branch"] == "main" and matches(COMMIT, run["head_sha"])
                and all(run[key]["id"] == REPOSITORY_ID for key in ("repository", "head_repository")),
                "Expected an exact main push CI attempt in Alpha")
        if run["status"] == "completed":
            require(run["conclusion"] == "success", "The main CI attempt did not succeed")
            return run
        require(remaining > 1, "The main CI attempt has not completed")
        time.sleep(5)


def verify_release_source(record):
    ci = green_ci(record["ciRun"], record["ciAttempt"])
    require(type(record["pushAttempt"]) is int and type(record["ciAttempt"]) is int,
            "Release attempts must be positive integers")
    source = launcher_source(record["pushRun"], str(record["pushAttempt"]))
    expected = {**source, "pushAttempt": int(source["pushAttempt"]), "schema": "alpha-release-source/v1",
                "ciRun": record["ciRun"], "ciAttempt": ci["run_attempt"]}
    require(record == expected and ci["head_sha"] == source["sourceSha"], "CI and release reservation do not match")
    return expected


def github_rows(path, field=None):
    rows = []
    for page in range(1, 1001):
        joiner = "&" if "?" in path else "?"
        response = gh_json(f"repos/{REPOSITORY}/{path}{joiner}per_page=100&page={page}")
        batch = response if field is None else response[field]
        rows.extend(batch)
        if len(batch) < 100:
            require(field is None or response["total_count"] == len(rows), "Incomplete GitHub release history")
            return rows
    raise ValueError("Incomplete GitHub release history")


def versioned_release(tag):
    owner, name = REPOSITORY.split("/")
    query = """query($owner: String!, $name: String!, $tag: String!, $endCursor: String) {
      repository(owner: $owner, name: $name) {
        databaseId
        release(tagName: $tag) { databaseId tagName }
        releases(first: 100, after: $endCursor, orderBy: {field: CREATED_AT, direction: DESC}) {
          totalCount
          pageInfo { hasNextPage endCursor }
          nodes { databaseId tagName }
        }
      }
    }"""
    result = subprocess.run(["gh", "api", "graphql", "--paginate", "--slurp", "-f", f"owner={owner}",
                             "-f", f"name={name}", "-f", f"tag={tag}", "-f", f"query={query}"],
                            check=True, capture_output=True, timeout=60)
    require(len(result.stdout) <= 1024**2, "GitHub release index exceeds bound")
    pages = decode(result.stdout)
    require(isinstance(pages, list) and pages and not any(page.get("errors") for page in pages),
            "Incomplete GitHub release index")
    repositories = [page["data"]["repository"] for page in pages]
    require(all(repo["databaseId"] == REPOSITORY_ID for repo in repositories), "Unexpected release repository")
    index = [repo["releases"] for repo in repositories]
    nodes = [node for page in index for node in page["nodes"]]
    ids = [node["databaseId"] for node in nodes]
    require(all(type(release_id) is int and release_id > 0 for release_id in ids)
            and len(set(ids)) == len(nodes)
            and all(page["totalCount"] == len(nodes)
                    and page["pageInfo"]["hasNextPage"] is (position < len(index) - 1)
                    for position, page in enumerate(index)), "Incomplete GitHub release index")
    releases = [node for node in nodes if node["tagName"] == tag]
    require(len(releases) <= 1, "More than one release has the versioned tag")
    release = releases[0] if releases else None
    require(all(repo["release"] == release for repo in repositories), "GitHub release tag lookup disagrees with its index")
    if release is None:
        return None
    record = gh_json(f"repos/{REPOSITORY}/releases/{release['databaseId']}")
    require(type(record["id"]) is int and record["id"] == release["databaseId"] and record["tag_name"] == tag,
            "GitHub returned another release identity")
    return {key: record[key] for key in ("id", "tag_name", "draft", "target_commitish")}


def draft_record(source, create=False):
    tag = f"alpha-v{source['version']}"
    release = versioned_release(tag)
    refs = gh_json(f"repos/{REPOSITORY}/git/matching-refs/tags/{tag}")
    if any(ref["ref"] == f"refs/tags/{tag}" for ref in refs):
        require(gh_json(f"repos/{REPOSITORY}/commits/{tag}")["sha"] == source["sourceSha"],
                "Release tag points at another commit")
    if release is None:
        require(create, "The release draft has not been registered")
        body = {"tag_name": tag, "target_commitish": source["sourceSha"], "draft": True, "name": f"Alpha v{source['version']}",
                "body": f"Alpha launcher and Pixel 10a release from `{source['sourceSha']}`."}
        created = decode(subprocess.check_output(["gh", "api", "--method", "POST", f"repos/{REPOSITORY}/releases", "--input", "-"],
                         input=json.dumps(body).encode()))
        release = versioned_release(tag)
        require(release is not None and release["id"] == created["id"] and release["draft"] is True,
                "GitHub has not confirmed the newly registered draft")
    require(release["target_commitish"] == source["sourceSha"] and release["tag_name"] == tag, "Release has another source")
    assets = github_rows(f"releases/{release['id']}/assets")
    marker = "alpha-release-source.json"
    recorded = [a for a in assets if a["name"] == marker]
    if (create and release["draft"] and len(assets) == len(recorded) == 1
            and recorded[0]["state"] == "starter" and recorded[0]["size"] == 0):
        subprocess.run(["gh", "api", "--method", "DELETE", f"repos/{REPOSITORY}/releases/assets/{recorded[0]['id']}"], check=True)
        assets, recorded = [], []
    if not recorded:
        require(create and release["draft"] and not assets, "Existing release lacks its source receipt")
        receipt = (json.dumps(source, indent=2) + "\n").encode()
        upload = f"https://uploads.github.com/repos/{REPOSITORY}/releases/{release['id']}/assets?{urlencode({'name': marker})}"
        subprocess.run(["gh", "api", "--method", "POST", upload, "-H", "Content-Type: application/json",
                        "-H", f"Content-Length: {len(receipt)}", "--input", "-", "--silent"],
                       input=receipt, check=True, timeout=60)
        recorded = [a for a in github_rows(f"releases/{release['id']}/assets") if a["name"] == marker]
    require(len(recorded) == 1 and recorded[0]["state"] == "uploaded" and 0 < recorded[0]["size"] <= 4096,
            "Expected one complete versioned release source receipt")
    raw = subprocess.check_output(["gh", "api", "-H", "Accept: application/octet-stream",
                                    f"repos/{REPOSITORY}/releases/assets/{recorded[0]['id']}"])
    require(len(raw) == recorded[0]["size"] and "sha256:" + hashlib.sha256(raw).hexdigest() == recorded[0]["digest"],
            "Release source asset differs from its GitHub digest")
    existing = verify_release_source(decode(raw))
    require(all(existing[k] == source[k] for k in ("sourceSha", "version", "pushRun")), "Version already belongs to another push")
    return existing, release["draft"]


def automatic_run(stage, source, runs):
    title = f"Launcher {stage} for CI {source['ciRun']}"
    for run in runs:
        if run["display_title"] != title:
            continue
        require(run["path"] == ".github/workflows/release.yml" and run["event"] == "workflow_dispatch"
                and run["head_branch"] == "main" and all(run[k]["id"] == REPOSITORY_ID for k in ("repository", "head_repository")),
                "Unexpected automatic launcher stage")
        if run["status"] != "completed":
            return run
        attempt = launcher_run(str(run["id"]), str(run["run_attempt"]), "workflow_dispatch", run["conclusion"])
        jobs = github_rows(f"actions/runs/{run['id']}/attempts/{attempt['run_attempt']}/jobs", "jobs")
        if any(j["name"] == ("candidate" if stage == "prepare" else "deliver") and j["conclusion"] == "success"
               for j in jobs):
            return run
    return None


def automatic_runs(ci):
    query = urlencode({"event": "workflow_dispatch", "branch": "main", "created": ">=" + ci["created_at"]})
    return github_rows("actions/workflows/release.yml/runs?" + query, "workflow_runs")


def pixel_identity_pending(run, run_id, title):
    require(isinstance(run, dict), f"GitHub returned invalid metadata for Pixel workflow {run_id}")
    expected = {"id": run_id, "event": "workflow_dispatch", "path": ".github/workflows/release-pixel.yml",
                "head_branch": "main", "repository": REPOSITORY_ID, "head_repository": REPOSITORY_ID}
    pending = [] if run.get("status") else ["status"]
    for key, wanted in expected.items():
        value = run.get(key)
        if key in ("repository", "head_repository") and value is not None:
            require(isinstance(value, dict), f"Pixel workflow {run_id} has an invalid {key}")
            value = value.get("id")
        if value is None or value == "":
            pending.append(key)
        else:
            require(type(value) is type(wanted) and value == wanted, f"Pixel workflow {run_id} has a different {key}")
    observed = run.get("display_title")
    if observed != title:
        require(observed is None or isinstance(observed, str) and
                not re.fullmatch(r"Pixel 10a .+ for launcher publication [0-9]+\.[0-9]+", observed),
                f"Pixel workflow {run_id} names another launcher or purpose")
        pending.append("display_title")
    return pending


def published_launcher(release):
    jobs = github_rows(f"actions/runs/{release['id']}/jobs?filter=latest", "jobs")
    published = [j for j in jobs if j["name"] in ("publish", "reconcile") and j["conclusion"] == "success"]
    require(len(published) == 1, "Expected one successful launcher publication")
    job, = published

    def uploaded(job):
        return published_artifact_record(job, "upload", r"pixel-launcher-([1-9]\d*)", pinned=True, upload_digest=True)

    record = uploaded(job)
    attempt, artifact_id, digest = record
    require(positive_id(attempt) and type(job["run_attempt"]) is int and int(attempt) <= job["run_attempt"],
            "Launcher archive does not name a completed publication attempt")
    original = {**release, "run_attempt": int(attempt)}
    if int(attempt) != job["run_attempt"]:
        require(uploaded(release_job(original, job["name"], "success")) == record,
                "Reused publication differs from the original launcher upload")
    files, _ = release_artifact(original, artifact_id, f"pixel-launcher-{attempt}",
                                ["run.json", "alpha-update-stable.json", "private-storage-receipt.json"], digest)
    return attempt, files


def queue_pixel(publication, identity_poll=2, identity_window=120):
    require(positive_id(publication), "Invalid launcher publication run")
    release = gh_json(f"repos/{REPOSITORY}/actions/runs/{publication}")
    require(release["id"] == int(publication) and release["event"] == "workflow_dispatch"
            and release["path"] == ".github/workflows/release.yml" and release["head_branch"] == "main"
            and all(release[key]["id"] == REPOSITORY_ID for key in ("repository", "head_repository")),
            "Expected a protected main launcher publication")
    attempt, _ = published_launcher(release)
    title = f"Pixel 10a release for launcher publication {publication}.{attempt}"
    workflow = "actions/workflows/release-pixel.yml"
    query = urlencode({"event": "workflow_dispatch", "branch": "main", "created": ">=" + release["created_at"]})
    existing = [r for r in github_rows(f"{workflow}/runs?{query}", "workflow_runs") if r["display_title"] == title]
    if existing:
        run_id = max(r["id"] for r in existing)
    else:
        history = urlencode({"sha": "main", "path": PIXEL_ENROLLMENT, "per_page": 1})
        enrollment = gh_json(f"repos/{REPOSITORY}/commits?{history}")
        require(isinstance(enrollment, list) and len(enrollment) <= 1, "Invalid Pixel enrollment history")
        if not enrollment:
            print("::notice title=Pixel OS on hold::Launcher published. No OS build requested before first fleet enrollment.")
            return
        require(matches(COMMIT, enrollment[0]["sha"]), "Invalid Pixel enrollment commit")
        payload = {"ref": "main", "inputs": {"purpose": "release", "publish_run": publication,
                                             "publish_attempt": attempt, "native_ui": False}}
        result = subprocess.check_output(["gh", "api", "--method", "POST", "-H", "X-GitHub-Api-Version: 2026-03-10",
                                          f"repos/{REPOSITORY}/{workflow}/dispatches", "--input", "-"],
                                         input=json.dumps(payload).encode(), timeout=90)
        run_id = decode(result)["workflow_run_id"]
    require(type(run_id) is int and run_id > 0, "GitHub returned no Pixel workflow identity")
    endpoint = f"actions/runs/{run_id}"
    print(f"Waiting for Pixel admission: https://github.com/{REPOSITORY}/{endpoint}", flush=True)
    started = time.monotonic()
    while time.monotonic() - started < 6 * 60 * 60:
        try:
            run = gh_json(f"repos/{REPOSITORY}/{endpoint}")
        except subprocess.CalledProcessError as error:
            if b"HTTP 404" not in (error.stderr or b""):
                raise
            run = {}
        pending = pixel_identity_pending(run, run_id, title)
        if pending:
            require(run.get("status") != "completed" and time.monotonic() - started < identity_window,
                    f"GitHub did not confirm Pixel workflow {run_id} identity: {', '.join(pending)}")
            time.sleep(identity_poll)
            continue
        jobs = github_rows(f"{endpoint}/jobs?filter=latest", "jobs")
        admitted = [j for j in jobs if j["name"] == "admit" and j["conclusion"] == "success"]
        require(len(admitted) <= 1, "Ambiguous Pixel admission")
        if admitted:
            print(f"Pixel workflow {run_id} admitted this launcher")
            return
        require(run["status"] != "completed", "Pixel workflow ended before admitting the launcher")
        time.sleep(15)
    raise ValueError(f"Timed out waiting for Pixel workflow {run_id} to admit the launcher")


def dispatch_stage(stage, source, inputs):
    payload = {"ref": "main", "inputs": {"operation": stage, "ci-run": source["ciRun"],
               "ci-attempt": str(source["ciAttempt"]), **inputs}}
    subprocess.run(["gh", "api", "--method", "POST", f"repos/{REPOSITORY}/actions/workflows/release.yml/dispatches",
                    "--input", "-"], input=json.dumps(payload).encode(), check=True)


def resume_launcher(source, exclude_run=None):
    runs = [r for r in automatic_runs(green_ci(source["ciRun"], source["ciAttempt"])) if str(r["id"]) != exclude_run]
    if automatic_run("deliver", source, runs):
        return
    prior = automatic_run("prepare", source, runs)
    if prior:
        if prior["status"] != "completed":
            return
        attempt, run = str(prior["run_attempt"]), str(prior["id"])
        artifacts = github_rows(f"actions/runs/{run}/artifacts", "artifacts")
        name = f"release-candidate-{run}-{attempt}"
        matches = [a for a in artifacts if a["name"] == name and not a["expired"]]
        require(len(matches) <= 1, "Ambiguous protected candidate evidence")
        if matches:
            files, _ = release_artifact(prior, str(matches[0]["id"]), name, ["unsigned-receipt.json", "plan.json"])
            receipt = decode(files["unsigned-receipt.json"])
            admitted = private_launcher_source(receipt, run, attempt)
            digest = hashlib.sha256(files["plan.json"]).hexdigest()
            require(admitted["sourceSha"] == source["sourceSha"] and admitted["version"] == source["version"]
                    and receipt["planSha256"] == digest, "Prior signing plan differs from the release draft")
            dispatch_stage("deliver", source, {"candidate": run, "attempt": attempt, "plan-sha256": digest})
            return
    dispatch_stage("prepare", source, {"candidate": source["pushRun"], "attempt": str(source["pushAttempt"])})


def register_launcher(ci_run, ci_attempt):
    ci = green_ci(ci_run, ci_attempt, wait=True)
    release_ancestor(ci["head_sha"], os.environ["GITHUB_SHA"])
    query = urlencode({"event": "push", "branch": "main", "head_sha": ci["head_sha"]})
    for remaining in range(24, 0, -1):
        runs = github_rows("actions/workflows/release.yml/runs?" + query, "workflow_runs")
        require(len(runs) <= 1, "Ambiguous release push reservations for this CI commit")
        if runs and runs[0]["status"] == "completed":
            break
        require(remaining > 1, "The release push reservation for this CI commit has not completed")
        time.sleep(5)
    push = runs[0]
    source = launcher_source(str(push["id"]), str(push["run_attempt"]))
    require(source["sourceSha"] == ci["head_sha"], "Release reservation differs from the successful CI commit")
    source, draft = draft_record({**source, "pushAttempt": int(source["pushAttempt"]), "schema": "alpha-release-source/v1",
                                  "ciRun": ci_run, "ciAttempt": int(ci_attempt)}, create=True)
    return source if draft else None


def checked_push_ci(source, ci_run, ci_attempt):
    return verify_release_source({**source, "pushAttempt": int(source["pushAttempt"]), "schema": "alpha-release-source/v1",
                                  "ciRun": ci_run, "ciAttempt": int(ci_attempt)})


def reservation_job(source):
    jobs = github_rows(f"actions/runs/{source['pushRun']}/attempts/{source['pushAttempt']}/jobs", "jobs")
    completed = [j["name"] for j in jobs if j["conclusion"] == "success"
                 and j["name"] in ("candidate", "queue-candidate", "reserve-version")]
    require(len(completed) == 1, "Expected one successful launcher version producer")
    return completed[0]


def admit_build_source(push_run, push_attempt, ci_run, ci_attempt):
    source = launcher_source(push_run, push_attempt)
    if ci_run:
        expected = checked_push_ci(source, ci_run, ci_attempt)
        canonical, draft = draft_record(expected)
        require(canonical == expected and draft, "Automatic release stage differs from its registered draft")
    else:
        producer = reservation_job(source)
        if producer == "reserve-version":
            _, draft = draft_record(source)
            require(draft, "This versioned release is already published")
        else:
            require(producer == "queue-candidate", "Source has neither a verified draft nor a historical launcher queue")
    release_ancestor(source["sourceSha"], os.environ["GITHUB_SHA"])
    return source


def launcher_object(source, build_run, build_attempt):
    require(positive_id(build_run) and positive_id(build_attempt), "Invalid protected build identity")
    return (f"unsigned/launcher/{source['pushRun']}-{source['pushAttempt']}/{build_run}-{build_attempt}/"
            f"alpha-phone-{source['version']}-unsigned.apk")


@contextmanager
def storage_request(method, path, payload=None):
    connection = http.client.HTTPSConnection("storage.googleapis.com", timeout=420)
    headers = {"Authorization": "Bearer " + os.environ["TOKEN"]}
    if payload is not None:
        headers.update({"Content-Type": "application/vnd.android.package-archive",
                        "Content-Length": str(os.fstat(payload.fileno()).st_size)})
    try:
        connection.request(method, path, payload, headers)
        with connection.getresponse() as response:
            yield response
    finally:
        connection.close()


def stored_launcher_plan(directory, source, build_attempt):
    raw = (directory / "plan.json").read_bytes()
    plan = decode(raw)
    require(plan["number"] == source["version"] and plan["attempt"] == int(build_attempt)
            and plan["packageName"] == CANDIDATE_PACKAGE and matches(SHA, plan["unsignedSha256"]),
            "Signing plan does not match the candidate")
    return hashlib.sha256(raw).hexdigest(), plan["unsignedSha256"]


def launcher_media(obj, generation):
    require(matches(re.compile(r"[1-9][0-9]{0,24}"), generation), "Invalid private object generation")
    return f"/storage/v1/b/{PRIVATE_APK_BUCKET}/o/{quote(obj, safe='')}?generation={generation}&alt=media"


def read_launcher(obj, generation, size, digest, destination=None):
    require(type(size) is int and 0 < size <= MAX_ARCHIVE_BYTES, "Invalid launcher byte count")
    with storage_request("GET", launcher_media(obj, generation)) as response:
        require(response.status == 200, "Could not read the exact private launcher generation")
        copy_verified(response, size, digest, "Private launcher size or digest differs from its signing plan", destination)


def mirror_launcher(directory, source, build_run, build_attempt):
    obj = launcher_object(source, build_run, build_attempt)
    plan_hash, digest = stored_launcher_plan(directory, source, build_attempt)
    apk = directory / Path(obj).name
    size = apk.stat().st_size
    require(0 < size <= MAX_ARCHIVE_BYTES, "Invalid launcher byte count")
    with apk.open("rb") as payload:
        copy_verified(payload, size, digest, "The unsigned APK differs from the signing plan")
    query = urlencode({"uploadType": "media", "name": obj, "ifGenerationMatch": 0})
    with apk.open("rb") as payload, storage_request("POST", f"/upload/storage/v1/b/{PRIVATE_APK_BUCKET}/o?{query}", payload) as response:
        status = response.status
        require(status in (200, 201, 412), f"Private create-only launcher upload failed (HTTP {status})")
        metadata = decode(response.read(65536)) if status != 412 else None
    if metadata is None:
        with storage_request("GET", f"/storage/v1/b/{PRIVATE_APK_BUCKET}/o/{quote(obj, safe='')}") as response:
            require(response.status == 200, "Private launcher metadata is unavailable")
            metadata = decode(response.read(65536))
    require(metadata["bucket"] == PRIVATE_APK_BUCKET and metadata["name"] == obj and metadata["size"] == str(size),
            "Private storage returned a different launcher")
    generation = metadata["generation"]
    read_launcher(obj, generation, size, digest)
    receipt = {**source, "prepareRun": build_run, "prepareAttempt": build_attempt, "bucket": PRIVATE_APK_BUCKET,
               "object": obj, "generation": generation, "bytes": size, "sha256": digest, "planSha256": plan_hash}
    (directory / "unsigned-receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")


def descends(older, newer):
    require(matches(COMMIT, older) and matches(COMMIT, newer), "Invalid release commit")
    if older == newer:
        return True
    result = gh_json(f"repos/{REPOSITORY}/compare/{older}...{newer}?per_page=1&page=2")
    return result["merge_base_commit"]["sha"] == older and result["status"] == "ahead"


def release_ancestor(older, newer):
    require(descends(older, newer), "Release is outside main history")


def pixel_input_paths(patches):
    if patches is None:
        return PIXEL_INPUTS
    require(type(patches) is list and all(isinstance(p, str) and p.endswith(".patch") and
            not Path(p).is_absolute() and ".." not in Path(p).parts for p in patches), "Invalid Pixel image patch inventory")
    paths = list(PIXEL_INPUTS)
    for patch in patches:
        paths.extend((f"{PIXEL_BRANDING}/{patch}", f"{PIXEL_BRANDING}/{Path(patch).parent}/manifest.json"))
    return paths


@cache
def pixel_inputs(commit):
    def read(path, raw=False):
        headers = ["-H", "Accept: application/vnd.github.raw+json"] if raw else []
        result = subprocess.run(["gh", "api", *headers, f"repos/{REPOSITORY}/contents/{quote(path)}?ref={commit}"],
                                capture_output=True, timeout=60)
        if result.returncode != 0:
            require(b"HTTP 404" in result.stderr, f"Could not read {path} at {commit}")
            return None
        found = decode(result.stdout)
        if raw:
            return found
        return sorted((e["name"], e["type"], e["sha"]) for e in found) if type(found) is list else found["sha"]

    paths = pixel_input_paths(read(PIXEL_PATCH_LIST, raw=True))
    return [read(PIXEL_BOARD, raw=True)["releaseConfig"], read("package.json", raw=True)["packageManager"],
            *map(read, paths)]


PIXEL_CI_WAIT_SECONDS = 25 * 60
PIXEL_CI_POLL_SECONDS = 20
ACTIVE_CI_STATUSES = frozenset(("queued", "in_progress", "waiting", "requested", "pending"))


def _matching_pixel_ci_runs(launcher, launcher_ci, controller, wanted, *, status=None):
    params = {"event": "push", "branch": "main", "created": ">=" + launcher_ci["created_at"]}
    if status is not None:
        params["status"] = status
    query = urlencode(params)
    seen = set()
    matches = []
    for run in github_rows("actions/workflows/ci.yml/runs?" + query, "workflow_runs"):
        if (run.get("path") not in (None, ".github/workflows/ci.yml")
                or run.get("event") not in (None, "push")
                or run.get("head_branch") not in (None, "main")):
            continue
        commit = run.get("head_sha")
        if not matches_commit(commit):
            continue
        key = (run.get("id"), run.get("run_attempt"), commit)
        if key in seen:
            continue
        seen.add(key)
        if descends(launcher, commit) and descends(commit, controller) and pixel_inputs(commit) == wanted:
            matches.append(run)
    return matches


def matches_commit(value):
    return isinstance(value, str) and matches(COMMIT, value)


def pixel_source(launcher, launcher_ci, controller, *, wait_seconds=PIXEL_CI_WAIT_SECONDS, poll_seconds=PIXEL_CI_POLL_SECONDS):
    wanted = pixel_inputs(controller)
    if pixel_inputs(launcher) == wanted:
        return launcher
    for run in _matching_pixel_ci_runs(launcher, launcher_ci, controller, wanted, status="success"):
        return green_ci(str(run["id"]), str(run["run_attempt"]))["head_sha"]

    def active_runs():
        runs = _matching_pixel_ci_runs(launcher, launcher_ci, controller, wanted)
        for run in runs:
            if run.get("status") == "completed" and run.get("conclusion") == "success":
                return ("success", run)
        active = [run for run in runs if run.get("status") in ACTIVE_CI_STATUSES]
        return ("active", active)

    kind, found = active_runs()
    if kind == "success":
        return green_ci(str(found["id"]), str(found["run_attempt"]))["head_sha"]
    tracked = found
    if not tracked:
        raise ValueError("No successful main push CI after the launcher has the controller's Pixel inputs")

    ids = ", ".join(f"{r['id']}.{r['run_attempt']}" for r in tracked)
    print(f"Waiting up to {wait_seconds}s for active main push CI ({ids}) matching controller {controller}...",
          file=sys.stderr, flush=True)
    deadline = time.monotonic() + wait_seconds
    failed = []
    while True:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            break
        if poll_seconds > 0:
            time.sleep(min(poll_seconds, remaining))
        still_active = []
        for run in tracked:
            run_id, attempt = str(run["id"]), str(run["run_attempt"])
            current = gh_json(f"repos/{REPOSITORY}/actions/runs/{run_id}/attempts/{attempt}")
            if current.get("status") == "completed":
                if current.get("conclusion") == "success":
                    return green_ci(run_id, attempt)["head_sha"]
                failed.append(f"{run_id}.{attempt}={current.get('conclusion')}")
            elif current.get("status") in ACTIVE_CI_STATUSES:
                still_active.append(current)
            else:
                failed.append(f"{run_id}.{attempt}={current.get('status')}")
        if still_active:
            tracked = still_active
            continue
        kind, found = active_runs()
        if kind == "success":
            return green_ci(str(found["id"]), str(found["run_attempt"]))["head_sha"]
        if found:
            tracked = found
            continue
        detail = f" ({', '.join(failed)})" if failed else ""
        raise ValueError(
            f"Main push CI did not succeed{detail}; no successful main push CI after the launcher has the controller's Pixel inputs"
        )

    for run in tracked:
        run_id, attempt = str(run["id"]), str(run["run_attempt"])
        current = gh_json(f"repos/{REPOSITORY}/actions/runs/{run_id}/attempts/{attempt}")
        if current.get("status") == "completed" and current.get("conclusion") == "success":
            return green_ci(run_id, attempt)["head_sha"]
    raise ValueError("Timed out waiting for main push CI after the launcher with the controller's Pixel inputs")


def private_launcher_source(receipt, build_run, build_attempt):
    prepare = launcher_run(build_run, build_attempt, "workflow_dispatch")
    source = launcher_source(receipt["pushRun"], receipt["pushAttempt"])
    release_ancestor(source["sourceSha"], prepare["head_sha"])
    obj = launcher_object(source, build_run, build_attempt)
    expected = {**source, "prepareRun": build_run, "prepareAttempt": build_attempt, "bucket": PRIVATE_APK_BUCKET,
                "object": obj, "generation": receipt["generation"], "bytes": receipt["bytes"],
                "sha256": receipt["sha256"], "planSha256": receipt["planSha256"]}
    require(receipt == expected and matches(SHA, receipt["sha256"]) and matches(SHA, receipt["planSha256"])
            and type(receipt["bytes"]) is int and 0 < receipt["bytes"] <= MAX_ARCHIVE_BYTES
            and matches(re.compile(r"[1-9][0-9]{0,24}"), receipt["generation"]),
            "Private candidate differs from its protected build and source")
    return source


def delivery_push(delivery):
    run_id = str(delivery["candidateRunId"])
    require(positive_id(run_id), "Invalid delivered launcher producer")
    if "unsignedCandidate" not in delivery:
        run = gh_json(f"repos/{REPOSITORY}/actions/runs/{run_id}")
        return source_of_push(release_producer(run, run_id, "push"))
    receipt = delivery["unsignedCandidate"]
    source = private_launcher_source(receipt, run_id, receipt["prepareAttempt"])
    require(source["version"] == delivery["number"], "Signed and unsigned launcher versions differ")
    return source


def delivery_source(delivery):
    return delivery_push(delivery)["sourceSha"]


def pixel_product(delivery, purpose, ci_run, ci_attempt, *, signer=False):
    require(purpose in ("release", "qualification") and bool(ci_run) == bool(ci_attempt),
            "Select a Pixel purpose and supply both OS CI coordinates or neither")
    push = delivery_push(delivery)
    require(push["version"] == delivery["number"], "Delivery and reserved launcher versions differ")
    kind = reservation_job(push)
    require((kind == "candidate") == ("unsignedCandidate" not in delivery), "Unexpected launcher receipt for its producer")
    era = "versioned" if kind == "reserve-version" else "unversioned"
    launcher = push["sourceSha"]
    controller = os.environ["GITHUB_SHA"]
    if era == "versioned" and purpose == "release":
        if signer:
            selected = os.environ["PIXEL_SOURCE"]
            require(matches(COMMIT, selected), "Invalid admitted Pixel product commit")
            if not ci_run:
                query = urlencode({"event": "push", "branch": "main", "status": "success", "head_sha": selected, "per_page": 1})
                runs = gh_json(f"repos/{REPOSITORY}/actions/workflows/ci.yml/runs?{query}")["workflow_runs"]
                require(len(runs) == 1, "The admitted Pixel product has no successful main push CI")
                ci_run, ci_attempt = str(runs[0]["id"]), runs[0]["run_attempt"]
            source = green_ci(ci_run, ci_attempt)["head_sha"]
            require(source == selected, "The admitted Pixel product and successful main CI differ")
        else:
            recorded, _ = draft_record(push)
            source = (green_ci(ci_run, ci_attempt)["head_sha"] if ci_run else
                      pixel_source(recorded["sourceSha"], green_ci(recorded["ciRun"], recorded["ciAttempt"]), controller))
    else:
        require(not ci_run, "A separate OS CI source requires a versioned production release")
        source = controller
    release_ancestor(launcher, source)
    release_ancestor(source, controller)
    return {"era": era, "launcher": launcher, "source": source}


def fetch_launcher(directory, build_run, build_attempt, reviewed):
    receipt = decode((directory / "unsigned-receipt.json").read_bytes())
    source = private_launcher_source(receipt, build_run, build_attempt)
    plan_hash, digest = stored_launcher_plan(directory, source, build_attempt)
    require(receipt["planSha256"] == reviewed == plan_hash and receipt["sha256"] == digest,
            "Private candidate differs from the reviewed signing plan")
    obj = receipt["object"]
    target = directory / Path(obj).name
    with target.open("xb") as output:
        try:
            read_launcher(obj, receipt["generation"], receipt["bytes"], digest, output)
        except BaseException:
            target.unlink()
            raise


def release_job(run, name, conclusion):
    jobs = gh_json(f"repos/{REPOSITORY}/actions/runs/{run['id']}/attempts/{run['run_attempt']}/jobs?per_page=100")
    found = [job for job in jobs["jobs"] if job["name"] == name and job["conclusion"] == conclusion]
    require(len(found) == 1 and jobs["total_count"] == len(jobs["jobs"]), f"Expected one {name} job with {conclusion}")
    return found[0]


def published_artifact_record(job, action, name, *, pinned=False, upload_digest=False):
    pins = ARTIFACT_PINS[action]
    records = []
    for step in job["steps"]:
        if step["status"] != "completed" or step["conclusion"] != "success":
            continue
        ref = re.fullmatch(rf"Run actions/{action}-artifact@([\w.-]+)", step["name"])
        if not ref or (pinned and ref[1] not in pins):
            continue
        if action == "download":
            pattern = rf"- {name} \(ID: ([1-9]\d*), Size: [0-9]+, Expected Digest: (sha256:[0-9a-f]{{64}})\)"
            digest_label = "downloaded artifact"
        else:
            v7 = pins.get(ref[1], ref[1]) == "v7"
            suffix = "" if v7 else r"\.zip"
            pattern = rf"Artifact {name}{suffix} successfully finalized\. Artifact ID ([1-9]\d*)"
            digest_label = "uploaded artifact" if v7 else "uploaded artifact zip"
        number = step["number"]
        require(type(number) is int and number > 0, "Invalid artifact step number")
        endpoint = f"repos/{REPOSITORY}/actions/jobs/{job['id']}/steps/{number}/logs"
        log = subprocess.run(["gh", "api", "-H", "X-GitHub-Api-Version: 2026-03-10", endpoint],
                             check=True, capture_output=True, timeout=90).stdout
        step_records = []
        digests = []
        for line in log.decode("utf-8-sig").splitlines():
            match = re.fullmatch(r"[0-9T:.Z-]+ " + pattern, line)
            if match:
                step_records.append(match.groups())
            digest = re.fullmatch(rf"[0-9T:.Z-]+ SHA256 digest of {digest_label} is ([0-9a-f]{{64}})", line)
            if digest:
                digests.append("sha256:" + digest[1])
        if action == "download" and step_records:
            require(len(step_records) == 1 and digests == [step_records[0][-1]],
                    "Consumed delivery digest differs from its selection in the same step")
        if upload_digest and step_records:
            require(len(step_records) == len(digests) == 1, "Expected one uploaded artifact and its digest in the same step")
            step_records = [(*step_records[0], digests[0])]
        records.extend(step_records)
    require(len(records) == 1, f"Expected one original {action}-artifact record in the completed step logs")
    return records[0]


def pixel_receipt_artifact(directory, kind, attempt):
    require(kind in ("delivery", "build", "sign", "suite") and positive_id(attempt), "Invalid Pixel receipt selection")
    job = decode((directory / "sign-job.json").read_bytes())
    pages = decode((directory / "artifacts.json").read_bytes())
    name = f"pixel-{kind}-{attempt}"
    candidates = [item for page in pages for item in page["artifacts"] if item["name"] == name]
    if len(candidates) > 1:
        upload = kind == "sign"
        action = "upload" if upload else "download"
        artifact_id, digest = published_artifact_record(job, action, re.escape(name), pinned=True, upload_digest=upload)
        candidates = [item for item in candidates if item["id"] == int(artifact_id) and item["digest"] == digest]
    require(len(candidates) == 1, f"Cannot identify the exact {name} from the successful signing job")
    item, = candidates
    subject = item["workflow_run"]
    max_size = 2 * 1024**3 if kind == "suite" else 1048576
    require(item["expired"] is False and type(item["id"]) is int and item["id"] > 0 and
            0 < item["size_in_bytes"] < max_size and re.fullmatch(r"sha256:[a-f0-9]{64}", item["digest"]) and
            subject["id"] == job["run_id"] and subject["head_sha"] == job["head_sha"] and
            subject["repository_id"] == subject["head_repository_id"] == REPOSITORY_ID and subject["head_branch"] == "main",
            f"Invalid or expired {name} from the admitted Pixel workflow")
    created = item["created_at"]
    require(job["started_at"] <= created <= job["completed_at"] if kind == "sign" else created <= job["started_at"],
            f"{name} was not available to the successful signing job")
    return item


def release_artifact(run, artifact_id, name, members, expected_digest=None):
    endpoint = f"repos/{REPOSITORY}/actions/artifacts/{artifact_id}"
    meta = gh_json(endpoint)
    subject = meta["workflow_run"]
    require(meta["id"] == int(artifact_id) and meta["name"] == name and meta["expired"] is False and
            0 < meta["size_in_bytes"] <= 1024**2 and subject["id"] == run["id"] and
            subject["repository_id"] == subject["head_repository_id"] == REPOSITORY_ID and
            subject["head_branch"] == "main" and subject["head_sha"] == run["head_sha"],
            "Release artifact does not belong to its admitted run")
    archive = subprocess.run(["gh", "api", endpoint + "/zip"], capture_output=True, check=True, timeout=90).stdout
    digest = "sha256:" + hashlib.sha256(archive).hexdigest()
    require(len(archive) == meta["size_in_bytes"] and digest == meta["digest"] and
            (expected_digest is None or digest == expected_digest), "Release artifact digest differs")
    with ZipFile(BytesIO(archive)) as z:
        files = {}
        for member in members:
            entries = [entry for entry in z.infolist() if entry.filename == member]
            require(len(entries) == 1 and 0 < entries[0].file_size <= 1024**2, f"Missing or ambiguous {member}")
            files[member] = z.read(entries[0])
    return files, {"artifactId": meta["id"], "digest": digest, "run": run["id"], "attempt": run["run_attempt"]}


def verify_pilot_delivery(coordinates, manifest, expected_object, expected_generation):
    pieces = coordinates.split("/")
    require(len(pieces) == 2 and all(positive_id(piece) for piece in pieces),
            "A changed pilot offer requires its protected signing run/attempt")
    run_id, attempt = pieces
    run = gh_json(f"repos/{REPOSITORY}/actions/runs/{run_id}/attempts/{attempt}")
    require(run["id"] == int(run_id) and run["run_attempt"] == int(attempt) and run["event"] == "workflow_dispatch"
            and run["path"] == ".github/workflows/release-os-ota-signing.yml" and run["head_branch"] == "main"
            and matches(COMMIT, run["head_sha"]) and run["status"] == "completed" and run["conclusion"] == "success"
            and all(run[key]["id"] == REPOSITORY_ID for key in ("repository", "head_repository")),
            "Expected a successful protected main pilot signing attempt")
    release_ancestor(run["head_sha"], gh_json(f"repos/{REPOSITORY}/git/ref/heads/main")["object"]["sha"])
    name = f"preserving-os-ota-delivery-{run_id}-{attempt}"
    job = release_job(run, "sign", "success")
    artifact_id, digest = published_artifact_record(job, "upload", name, upload_digest=True)
    files, _ = release_artifact(run, artifact_id, name, ["private-storage-receipt.json"], digest)
    receipt = decode(files["private-storage-receipt.json"])
    target = receipt.get("inputDefaultsTargetFilesSha256")
    storage = receipt["privateStorage"]
    require(receipt["schema"] == "alpha-preserving-os-ota/v1" and matches(SHA, target) and receipt.get("updaterTargetFilesSha256") == target
            and re.fullmatch(rf"signed/os-ota/{target}/[0-9a-f]{{32}}/ota\.zip", receipt["outputObject"])
            and storage["object"] == receipt["outputObject"] and storage["bucket"] == PRIVATE_APK_BUCKET
            and positive_id(storage["generation"]) and storage["bytes"] == receipt["bytes"] == manifest["sizeBytes"]
            and receipt["sha256"] == manifest["sha256"] and receipt["targetFingerprint"] == manifest["buildFingerprint"]
            and receipt["wipeData"] is False and receipt["platformAPEXOrAVBKeysRotated"] is False,
            "Pilot publisher requires a signed OTA matching the checked updater, keyboard and gesture target files")
    if expected_object or expected_generation:
        require(storage["object"] == expected_object and storage["generation"] == expected_generation,
                "Pilot signing receipt names a different stored object or generation")


def publication_inputs(run_id, attempt, directory):
    original = launcher_run(run_id, attempt, "workflow_dispatch", "failure")
    release_ancestor(original["head_sha"], os.environ["GITHUB_SHA"])
    job = release_job(original, "publish", "failure")
    outcomes = {step["name"]: step["conclusion"] for step in job["steps"]}
    require(outcomes.get("Pull the delivered signed APK from private storage and verify its receipt") == "success" and
            outcomes.get("Verify, publish, check channel health and record") == "failure",
            "Publication did not fail after fetching the verified private APK")
    check_id = job["check_run_url"].rsplit("/", 1)[-1]
    require(positive_id(check_id), "Missing publication check run")
    check = gh_json(f"repos/{REPOSITORY}/check-runs/{check_id}")
    job_url = f"https://github.com/{REPOSITORY}/actions/runs/{run_id}/job/{job['id']}"
    require(check["details_url"] == job_url and check["head_sha"] == original["head_sha"] and
            check["deployment"]["environment"] == "release", "Publish job did not use the release environment")
    deployment = check["deployment"]["id"]
    statuses = gh_json(f"repos/{REPOSITORY}/deployments/{deployment}/statuses?per_page=100")
    released = [s["state"] for s in reversed(statuses) if s["log_url"] == job_url]
    require("in_progress" in released, "The release environment never ran this publication attempt")
    delivery_id, delivery_attempt, artifact_id, digest = published_artifact_record(job, "download", RELEASE_DELIVERY_ARTIFACT)
    ledger_id, = published_artifact_record(job, "upload", RELEASE_LEDGER_ARTIFACT)
    delivery = launcher_run(delivery_id, delivery_attempt, "workflow_dispatch", "failure" if delivery_id == run_id else "success")
    release_job(delivery, "deliver", "success")
    release_ancestor(delivery["head_sha"], original["head_sha"])
    ledger, publication_pin = release_artifact(original, ledger_id, "release-ledger",
                                               ["run.json", "upstream.json", "alpha-update-stable.json"])
    signed, delivery_pin = release_artifact(delivery, artifact_id, f"release-delivery-{delivery_id}-{delivery_attempt}",
                                            ["run.json", "upstream.json", "receipt.json", "private-storage-receipt.json"], digest)
    archived, delivered = decode(ledger["run.json"]), decode(signed["run.json"])
    receipt, private = decode(signed["receipt.json"]), decode(signed["private-storage-receipt.json"])
    manifest = decode(ledger["alpha-update-stable.json"])
    number = receipt["number"]
    require(type(number) is int and 0 < number <= 2100000000 and delivered["state"]["stage"] == "Delivered" and
            bool(delivered["taken"]) and delivered["state"]["number"] == archived["state"]["number"] == number and
            archived["taken"][:len(delivered["taken"])] == delivered["taken"] and
            ledger["upstream.json"] == signed["upstream.json"], "Failed publication differs from its delivered ledger")
    require(private["public"] is False and private["bucket"] == PRIVATE_APK_BUCKET and
            private["object"] == f"delivered/{delivery_id}-{delivery_attempt}/alpha-phone-{number}.apk" and
            matches(re.compile(r"[1-9][0-9]{0,24}"), private["generation"]) and
            private["number"] == manifest["versionCode"] == number and matches(SHA, receipt["sha256"]) and
            private["sha256"] == manifest["sha256"] == receipt["sha256"] and
            0 < private["bytes"] == manifest["sizeBytes"] == receipt["sizeBytes"] <= MAX_ARCHIVE_BYTES,
            "Archived publication and private signed delivery differ")
    release_ancestor(delivery_source(private), delivery["head_sha"])
    directory.mkdir(mode=0o700, parents=True, exist_ok=False)
    for name, content in {**ledger, "private-storage-receipt.json": signed["private-storage-receipt.json"]}.items():
        (directory / name).write_bytes(content)
    evidence = {"publication": publication_pin, "delivery": delivery_pin}
    (directory / "reconciliation.json").write_text(json.dumps(evidence, indent=2) + "\n")


def launcher_command(argv):
    if argv == ["launcher-queue-pixel"]:
        queue_pixel(os.environ["GITHUB_RUN_ID"])
        return
    if argv[0] == "launcher-versioned-release" and len(argv) == 2:
        print(json.dumps(versioned_release(argv[1])))
        return
    if argv[0] == "launcher-verify-release-source" and len(argv) == 2:
        print(json.dumps(verify_release_source(decode(Path(argv[1]).read_bytes()))))
        return
    if argv[0] == "launcher-register" and len(argv) == 3:
        source = register_launcher(*argv[1:])
        if source:
            print(json.dumps(source))
        return
    if argv[0] == "launcher-resume" and len(argv) == 3:
        push = launcher_source(*argv[1:])
        release_ancestor(push["sourceSha"], os.environ["GITHUB_SHA"])
        source, draft = draft_record(push)
        if draft:
            resume_launcher(source)
        return
    if argv[0] == "launcher-admit-build" and len(argv) == 5:
        print(json.dumps(admit_build_source(*argv[1:])))
        return
    if argv[0] == "launcher-auto-deliver" and len(argv) == 8:
        source = checked_push_ci(launcher_source(argv[1], argv[2]), argv[3], argv[4])
        release_ancestor(source["sourceSha"], os.environ["GITHUB_SHA"])
        require(positive_id(argv[5]) and positive_id(argv[6]) and matches(SHA, argv[7]), "Invalid protected signing plan")
        require(argv[5] == os.environ["GITHUB_RUN_ID"], "Signing plan belongs to a different build run")
        if argv[6] != os.environ["GITHUB_RUN_ATTEMPT"]:
            resume_launcher(source, exclude_run=argv[5])
            return
        runs = automatic_runs(green_ci(source["ciRun"], source["ciAttempt"]))
        if not automatic_run("deliver", source, runs):
            dispatch_stage("deliver", source, {"candidate": argv[5], "attempt": argv[6], "plan-sha256": argv[7]})
        return
    if argv[0] == "launcher-publication-inputs" and len(argv) == 4:
        publication_inputs(argv[1], argv[2], Path(argv[3]))
        return
    if argv[0] == "launcher-pixel-check-source" and len(argv) == 3:
        controller, source = argv[1:]
        require(matches(COMMIT, controller) and matches(COMMIT, source), "Invalid Pixel revisions")
        patches = decode(subprocess.check_output(["git", "show", f"{controller}:{PIXEL_PATCH_LIST}"]))
        subprocess.run(["git", "--literal-pathspecs", "diff", "--exit-code", "--name-only", controller, source, "--",
                        *pixel_input_paths(patches)], check=True)
        return
    if argv[0] in ("launcher-pixel-source", "launcher-pixel-signing-source") and len(argv) == 5:
        print(json.dumps(pixel_product(decode(Path(argv[1]).read_bytes()), *argv[2:], signer=argv[0] == "launcher-pixel-signing-source")))
        return
    if argv[0] == "launcher-pixel-receipt-artifact" and len(argv) == 4:
        print(json.dumps(pixel_receipt_artifact(Path(argv[1]), argv[2], argv[3])))
        return
    if argv[0] == "launcher-delivery-source" and len(argv) == 2:
        print(delivery_source(decode(Path(argv[1]).read_bytes())))
        return
    parser = argparse.ArgumentParser()
    parser.add_argument("operation", choices=("launcher-source", "launcher-store", "launcher-fetch"))
    parser.add_argument("run")
    parser.add_argument("attempt")
    parser.add_argument("directory", type=Path, nargs="?")
    parser.add_argument("review", nargs="?")
    args = parser.parse_args(argv)
    if args.operation == "launcher-source":
        print(json.dumps(launcher_source(args.run, args.attempt)))
    elif args.operation == "launcher-store":
        source = launcher_source(os.environ["SOURCE_RUN"], os.environ["SOURCE_ATTEMPT"])
        mirror_launcher(args.directory, source, args.run, args.attempt)
    else:
        fetch_launcher(args.directory, args.run, args.attempt, args.review)


if __name__ == "__main__" and sys.argv[1:2] == ["verify-pilot-delivery"]:
    try:
        coordinates, manifest_file, expected_object, expected_generation = sys.argv[2:]
        verify_pilot_delivery(coordinates, decode(Path(manifest_file).read_bytes()), expected_object, expected_generation)
    except (KeyError, TypeError, ValueError, OSError, subprocess.SubprocessError) as error:
        sys.exit(f"Pilot publication refused: {error}")
    sys.exit(0)


if __name__ == "__main__" and sys.argv[1:2] and sys.argv[1].startswith("launcher-"):
    try:
        launcher_command(sys.argv[1:])
    except (KeyError, TypeError, ValueError, OSError, http.client.HTTPException, subprocess.SubprocessError) as error:
        sys.exit(f"Private launcher admission or storage verification failed: {type(error).__name__}: {error}")
elif __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("kind", "github", "download", "signer-record"))
    parser.add_argument("plan", type=Path)
    parser.add_argument("destination", type=Path, nargs="?")
    args = parser.parse_args()
    try:
        if args.mode == "signer-record":
            try:
                require_current_signer_record(decode(args.plan.read_bytes()))
            except RetiredSignerRecord as error:
                parser.exit(1, f"Release signer record refused: {error}\n")
            raise SystemExit(0)
        plan = json.loads(args.plan.read_text())
        kind = producer_kind(plan)
        if args.mode == "kind":
            print(kind)
        elif args.mode == "github":
            github_candidate(plan)
        else:
            require(args.destination is not None, "Archive destination required")
            download_github_archive(plan, args.destination)
    except ValueError as error:
        parser.exit(1, f"Producer admission refused: {error}\n")
    except (KeyError, TypeError, OSError, subprocess.SubprocessError):
        # GitHub and transport errors may contain provider response details.
        parser.exit(1, "Producer admission refused: producer metadata or transport failed.\n")
