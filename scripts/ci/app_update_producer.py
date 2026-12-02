"""Admit the reviewed producer route and the immutable GitHub candidate archive."""
import argparse
from contextlib import contextmanager
import hashlib
import http.client
from io import BytesIO
import json
import os
from pathlib import Path
import re
import subprocess
import sys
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
LEGACY_APK_MEMBER_BYTES = 400_000_000
PRIVATE_APK_BUCKET = "alpha-aosp-lab-20261024-private-apks"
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
    return MAX_ARCHIVE_BYTES if kind == CANDIDATE or private_native else LEGACY_APK_MEMBER_BYTES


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


def gh_json(endpoint):
    result = subprocess.run(["gh", "api", endpoint], check=True, capture_output=True, timeout=60)
    require(len(result.stdout) <= 1024**2, "GitHub producer metadata exceeds bound")
    return json.loads(result.stdout)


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


def launcher_source(run_id, attempt):
    run = launcher_run(run_id, attempt, "push")
    version = 1000 + run["run_number"]
    require(1000 < version <= 2100000000, "Launcher version exceeds Android's limit")
    return {"pushRun": run_id, "pushAttempt": attempt, "sourceSha": run["head_sha"], "version": version}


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


def private_launcher_source(receipt, build_run, build_attempt):
    prepare = launcher_run(build_run, build_attempt, "workflow_dispatch")
    source = launcher_source(receipt["pushRun"], receipt["pushAttempt"])
    if prepare["head_sha"] != source["sourceSha"]:
        comparison = gh_json(f"repos/{REPOSITORY}/compare/{source['sourceSha']}...{prepare['head_sha']}?per_page=1&page=2")
        require(comparison["merge_base_commit"]["sha"] == source["sourceSha"] and comparison["status"] == "ahead",
                "Source push is outside the protected build's main history")
    obj = launcher_object(source, build_run, build_attempt)
    expected = {**source, "prepareRun": build_run, "prepareAttempt": build_attempt, "bucket": PRIVATE_APK_BUCKET,
                "object": obj, "generation": receipt["generation"], "bytes": receipt["bytes"],
                "sha256": receipt["sha256"], "planSha256": receipt["planSha256"]}
    require(receipt == expected and matches(SHA, receipt["sha256"]) and matches(SHA, receipt["planSha256"])
            and type(receipt["bytes"]) is int and 0 < receipt["bytes"] <= MAX_ARCHIVE_BYTES
            and matches(re.compile(r"[1-9][0-9]{0,24}"), receipt["generation"]),
            "Private candidate differs from its protected build and source")
    return source


def delivery_source(delivery):
    run_id = str(delivery["candidateRunId"])
    require(positive_id(run_id), "Invalid delivered launcher producer")
    if "unsignedCandidate" not in delivery:
        run = gh_json(f"repos/{REPOSITORY}/actions/runs/{run_id}")
        return release_producer(run, run_id, "push")["head_sha"]
    receipt = delivery["unsignedCandidate"]
    source = private_launcher_source(receipt, run_id, receipt["prepareAttempt"])
    require(source["version"] == delivery["number"], "Signed and unsigned launcher versions differ")
    return source["sourceSha"]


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


def release_ancestor(older, newer):
    require(matches(COMMIT, older) and matches(COMMIT, newer), "Invalid release commit")
    if older != newer:
        result = gh_json(f"repos/{REPOSITORY}/compare/{older}...{newer}?per_page=1&page=2")
        require(result["merge_base_commit"]["sha"] == older and result["status"] == "ahead", "Release is outside main history")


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


def publication_artifact_pins(job, log):
    steps = []
    for step in job["steps"]:
        action = re.fullmatch(r"Run actions/(download|upload)-artifact@[\w.-]+", step["name"])
        if action and step["conclusion"] == "success":
            steps.append((step, action[1]))
    evidence = {"download": [], "upload": []}
    seen = set()
    active = None
    timestamp = r"([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:\.[0-9]+)?Z "
    for second, message in re.findall("^" + timestamp + r"([^\r\n]*)\r?$", log, re.M):
        when = second + "Z"
        if message.startswith("##[group]Run "):
            title = message.removeprefix("##[group]")
            candidates = [(step, kind) for step, kind in steps if step["name"] == title and
                          step["started_at"] <= when <= step["completed_at"]]
            require(len(candidates) <= 1, "Ambiguous artifact action log boundary")
            active = candidates[0] if candidates else None
            if active is not None:
                number = active[0]["number"]
                require(number not in seen, "Repeated artifact action log boundary")
                seen.add(number)
        if active is not None and active[0]["started_at"] <= when <= active[0]["completed_at"]:
            evidence[active[1]].append(message)
    require(seen == {step["number"] for step, _ in steps}, "Missing artifact action log boundary")
    downloaded = "\n".join(evidence["download"])
    delivery_ids = re.findall(r"^- release-delivery-([1-9]\d*)-([1-9]\d*) "
                              r"\(ID: ([1-9]\d*), Size: [0-9]+, Expected Digest: (sha256:[0-9a-f]{64})\)$", downloaded, re.M)
    ledger_ids = re.findall(r"^Artifact release-ledger\.zip successfully finalized\. Artifact ID ([1-9]\d*)$",
                            "\n".join(evidence["upload"]), re.M)
    require(len(delivery_ids) == len(ledger_ids) == 1, "Expected one original consumed delivery and one archived ledger")
    digests = re.findall(r"^SHA256 digest of downloaded artifact is ([0-9a-f]{64})$", downloaded, re.M)
    require(["sha256:" + digest for digest in digests] == [delivery_ids[0][3]], "Consumed delivery digest differs from its archived selection")
    return delivery_ids[0], ledger_ids[0]


def publication_inputs(run_id, attempt, directory):
    original = launcher_run(run_id, attempt, "workflow_dispatch", "failure")
    release_ancestor(original["head_sha"], os.environ["GITHUB_SHA"])
    job = release_job(original, "publish", "failure")
    outcomes = {step["name"]: step["conclusion"] for step in job["steps"]}
    require(outcomes.get("Pull the delivered signed APK from private storage and verify its receipt") == "success" and
            outcomes.get("Verify, qualify, publish, check channel health and record") == "failure",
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
    require("waiting" in released and "in_progress" in released[released.index("waiting") + 1:],
            "No release environment gate opened for this publication attempt")
    approvals = gh_json(f"repos/{REPOSITORY}/actions/runs/{run_id}/approvals")
    require(any(a["state"] == "approved" and any(e["name"] == "release" for e in a["environments"])
                for a in approvals), "Original protected release approval is missing")
    log = subprocess.run(["gh", "api", f"repos/{REPOSITORY}/actions/jobs/{job['id']}/logs"],
                         check=True, capture_output=True, text=True, timeout=180).stdout
    (delivery_id, delivery_attempt, artifact_id, digest), ledger_id = publication_artifact_pins(job, log)
    delivery = launcher_run(delivery_id, delivery_attempt, "workflow_dispatch")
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
    if argv[0] == "launcher-publication-inputs" and len(argv) == 4:
        publication_inputs(argv[1], argv[2], Path(argv[3]))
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
