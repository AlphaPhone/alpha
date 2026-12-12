"""Stage the reviewed GmsCompat integration without replacing the platform checkout."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory

HERE = Path(__file__).resolve().parent
LIB = "frameworks/base/core/java/com/android/internal/gmscompat/GmsCompatLib.java"
SIGNER = b"ALPHA_GMS_LIB_SIGNER_SHA256"


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def checked(root: Path, name: str) -> Path:
    path = root / name
    if not name or Path(name).is_absolute() or ".." in Path(name).parts or path.resolve() != path:
        raise ValueError(f"Unsafe GmsCompat path {name!r}")
    return path


def manifest() -> dict:
    plan = json.loads((HERE / "platform.json").read_text())
    if plan["tag"] != "android-17.0.0_r1" or not plan["projects"]:
        raise ValueError("Unknown GmsCompat platform")
    return plan


SOURCE_KEY = "build/make/target/product/security/gmscompat_lib"


def certificate_digest(cert: Path) -> str:
    return digest(subprocess.check_output(["openssl", "x509", "-in", cert, "-outform", "DER"]))


def signer(root: Path, *, release: bool = False) -> bytes:
    cert = checked(root, SOURCE_KEY + ".x509.pem")
    if not release:
        return certificate_digest(cert).encode("ascii")

    # The Pixel signer replaces the public development identity. Pin the final
    # enrolled certificate in the framework without bringing its key to the builder.
    aosp = HERE.parent
    manifest = json.loads(checked(aosp, "signing/alpha-key-manifest.json").read_text())
    roles = [(key, entry) for key in manifest["keys"] for entry in key.get("apkSources", [])
             if entry.get("apk") == "GmsCompatLib.apk" or entry["source"] == SOURCE_KEY]
    if manifest["schemaVersion"] != 1 or len(roles) != 1:
        raise ValueError("GmsCompatLib needs an enrolled APK signing role and source certificate")
    role, source = roles[0]
    name = role["name"]
    if (role["kind"] != "x509-pk8" or role.get("bits") != 4096 or not re.fullmatch("[a-z][a-z0-9_]*", name)
            or source.get("apk") != "GmsCompatLib.apk" or source["source"] != SOURCE_KEY):
        raise ValueError("GmsCompatLib signing role does not bind its module and source certificate")
    # The module key packet is separate from the original OS fingerprints.json.
    # As in release.ts enrolledKeys(), no source key can serve as a module release key.
    source_certs = {entry["certificateSha256"] for key in manifest["keys"] for entry in key.get("apkSources", [])}
    release_info = json.loads(checked(aosp, "pixel10a-release.json").read_text())
    expected = release_info["signer"]["releaseCertificates"].get(name)
    release_cert = checked(aosp, f"signing/public/{name}.x509.pem")
    if (not expected or expected in source_certs or role.get("certificateSha256") != expected
            or certificate_digest(release_cert) != expected):
        raise ValueError("GmsCompatLib needs a matching enrolled public release certificate")
    if certificate_digest(cert) != source["certificateSha256"]:
        raise ValueError("GmsCompatLib requires its distinct, approved source certificate")
    committed = subprocess.check_output(["git", "--no-replace-objects", "-C", root / "build/make", "show",
                                         "HEAD:target/product/security/gmscompat_lib.x509.pem"])
    if committed != cert.read_bytes():
        raise ValueError("GmsCompatLib source certificate is not from the pinned project")
    source_pub = subprocess.check_output(["openssl", "x509", "-in", cert, "-pubkey", "-noout"])
    if not source_pub or source_pub == subprocess.check_output(["openssl", "x509", "-in", release_cert, "-pubkey", "-noout"]):
        raise ValueError("GmsCompatLib release keys cannot be used as source keys")
    key_pub = subprocess.check_output(["openssl", "pkey", "-inform", "DER", "-in", checked(root, SOURCE_KEY + ".pk8"),
                                       "-pubout", "-passin", "pass:"])
    if key_pub != source_pub:
        raise ValueError("GmsCompatLib source key does not match its approved source certificate")
    return expected.encode("ascii")


def matches(data: bytes, name: str, expected: str, fingerprint: bytes) -> bool:
    if name == LIB:
        if data.count(fingerprint) != 1:
            return False
        data = data.replace(fingerprint, SIGNER)
    return digest(data) == expected


def checkout(base: Path, target: Path, paths: list[str], repo: dict) -> None:
    git = ["git", "-C", str(base)]
    subprocess.run([*git, "init", "--bare", "--quiet"], check=True)
    subprocess.run([*git, "remote", "add", "origin", repo["url"]], check=True)
    subprocess.run([*git, "config", "remote.origin.promisor", "true"], check=True)
    subprocess.run([*git, "fetch", "--depth=1", "--no-tags", "--filter=blob:none", "origin", repo["commit"]], check=True)
    sha = subprocess.check_output([*git, "rev-parse", "FETCH_HEAD"], text=True).strip()
    if sha != repo["commit"]:
        raise ValueError("Unexpected GmsCompat framework revision")
    target.mkdir(parents=True, exist_ok=True)
    subprocess.run([*git, f"--work-tree={target}", "checkout", sha, "--", *paths], check=True)


def integrate(aosp_root: Path, upstream: dict, *, verify: bool, release: bool = False) -> int:
    root = aosp_root.resolve()
    plan = manifest()
    if plan["upstream"] != upstream["commit"]:
        raise ValueError("Inconsistent GmsCompat framework pins")
    fingerprint = signer(root, release=release)
    legacy = {item["path"]: item["sha256"] for item in upstream.get("verifiedFiles", [])}
    pending = {}
    count = 0
    changes = []
    for project in plan["projects"]:
        prefix = project["path"]
        folder = checked(root, prefix)
        git = ["git", "-C", str(folder)]
        head = subprocess.check_output([*git, "rev-parse", "HEAD"], text=True).strip()
        if head != project["revision"]:
            raise ValueError(f"Unexpected AOSP revision in {folder}")
        patch = checked(HERE, project["patch"]).read_bytes()
        if digest(patch) != project["patchSha256"]:
            raise ValueError(f"Unreviewed patch for {folder}")
        changed = False
        for path, (before, after) in project["files"].items():
            name = prefix + "/" + path
            target = checked(folder, path)
            data = target.read_bytes() if target.exists() else None
            count += 1
            if data is not None and matches(data, name, after, fingerprint):
                continue
            current = None if data is None else digest(data)
            previous = prefix == "frameworks/base" and path in legacy and current == legacy[path]
            if verify or (current != before and not previous):
                raise ValueError(f"Unexpected GmsCompat platform file {name}")
            pending[name] = after
            changed = True
        if changed:
            changes.append((project, git, patch))
    if not pending:
        return count
    with TemporaryDirectory(prefix="alpha-platform-") as tmp:
        stage = Path(tmp).resolve()
        tree = stage / "files"
        tree.mkdir()
        for project, git, patch in changes:
            prefix = project["path"]
            dest = checked(tree, prefix)
            copied = set(project.get("copy", []))
            modified = project.get("modified", {})
            if copied or modified:
                paths = sorted(copied | modified.keys())
                if prefix != "frameworks/base" or not set(paths) <= project["files"].keys():
                    raise ValueError("Unexpected upstream destinations")
                git_dir = stage / "upstream"
                git_dir.mkdir()
                checkout(git_dir, dest, paths, upstream)
                for path, expected in modified.items():
                    if digest(checked(dest, path).read_bytes()) != expected:
                        raise ValueError(f"Unexpected upstream preimage {path}")
            for path, (before, _) in project["files"].items():
                if before is None or path in copied:
                    continue
                original = subprocess.check_output([*git, "show", "HEAD:" + path])
                if digest(original) != before:
                    raise ValueError(f"Unexpected platform preimage {prefix}/{path}")
                source = checked(dest, path)
                source.parent.mkdir(parents=True, exist_ok=True)
                source.write_bytes(original)
            subprocess.run(["git", "apply", "--directory=" + prefix, "-"], input=patch, cwd=tree, check=True)
        for name, expected in pending.items():
            source = checked(tree, name)
            data = source.read_bytes()
            if name == LIB:
                data = data.replace(SIGNER, fingerprint)
                source.write_bytes(data)
            if not matches(data, name, expected, fingerprint):
                raise ValueError(f"Unexpected GmsCompat postimage {name}")
        for name in pending:
            target = checked(root, name)
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(checked(tree, name), target)
    return count
