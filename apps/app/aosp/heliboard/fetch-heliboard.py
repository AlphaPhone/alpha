#!/usr/bin/env python3
"""Fail-closed fetcher and verifier for the pinned official HeliBoard release APK."""

from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from typing import Any
import urllib.request
import zipfile

PIN_FILE_DEFAULT = Path(__file__).resolve().parent / "heliboard-pin.json"
NOTICE_FILE_DEFAULT = Path(__file__).resolve().parent / "NOTICE"
HEX_40 = re.compile(r"^[0-9a-f]{40}$")
HEX_64 = re.compile(r"^[0-9a-f]{64}$")
SIGNER_SHA_RE = re.compile(r"Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F]{64})")
PACKAGE_BADGING_RE = re.compile(r"^package:\s+name='([^']+)'\s+versionCode='(\d+)'", re.MULTILINE)
FORBIDDEN_REPO_SUFFIXES = (".apk", ".apex", ".jar", ".dex", ".so", ".vdex", ".odex")

GENERATED_BLUEPRINT_TEMPLATE = """package {{
    default_applicable_licenses: ["Android-Apache-2.0"],
}}

android_app_import {{
    name: "{module_name}",
    apk: "{apk_name}",
    presigned: true,
    preprocessed: true,
    // Upstream signs deflated JNI entries. Verify alignment at import and install the exact libraries beside the APK.
    skip_preprocessed_apk_checks: true,
    required: ["HeliBoardJni", "HeliBoardGraphics"],
    product_specific: true,
    dex_preopt: {{
        enabled: false,
    }},
}}
"""


LIBRARIES = {"HeliBoardJni": "libjni_latinime.so", "HeliBoardGraphics": "libandroidx.graphics.path.so"}
ARCHES = {"arm64": ("arm64-v8a", 183), "x86_64": ("x86_64", 62)}


def blueprint(release: dict[str, Any]) -> str:
    text = GENERATED_BLUEPRINT_TEMPLATE.format(module_name=release["expectedModule"], apk_name=release["targetApkName"])
    for module, name in LIBRARIES.items():
        text += f'\nprebuilt_app_native {{\n    name: "{module}",\n    filename: "{name}",\n'
        text += "    product_specific: true,\n    arch: {\n"
        for arch in ARCHES:
            text += f'        {arch}: {{\n            src: "native/{arch}/{name}",\n'
            text += f'            relative_install_path: "HeliBoard/lib/{arch}",\n        }},\n'
        text += "    },\n}\n"
    return text


def native_payload(apk: Path, *, install: bool) -> None:
    """A system app cannot rely on package-manager extraction from a read-only partition."""
    with zipfile.ZipFile(apk) as zf:
        entries = [i for i in zf.infolist() if i.filename.startswith("lib/") and i.filename.endswith(".so")]
        expected = {f"lib/{abi}/{name}" for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
                    for name in LIBRARIES.values()}
        if (len(entries) != len(expected) or {i.filename for i in entries} != expected or
                any(i.compress_type != zipfile.ZIP_DEFLATED or i.file_size > 8 * 1024 * 1024 for i in entries)):
            raise ValueError("Unexpected HeliBoard JNI layout or compression")
        for arch, (abi, machine) in ARCHES.items():
            for name in LIBRARIES.values():
                data = zf.read(f"lib/{abi}/{name}")
                if data[:6] != b"\x7fELF\x02\x01" or int.from_bytes(data[18:20], "little") != machine:
                    raise ValueError(f"Wrong HeliBoard JNI architecture for {abi}/{name}")
                path = apk.parent / "native" / arch / name
                if install:
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(data)
                if path.is_symlink() or not path.is_file() or path.read_bytes() != data:
                    raise ValueError(f"HeliBoard JNI payload differs from pinned APK for {abi}/{name}")


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(65536), b""):
            digest.update(chunk)
    return digest.hexdigest()


def load_pin(pin_path: Path) -> dict[str, Any]:
    raw = json.loads(pin_path.read_text(encoding="utf-8"))
    if raw.get("schemaVersion") != 1:
        raise ValueError("heliboard-pin.json must declare schemaVersion == 1")
    if raw.get("failClosed") is not True:
        raise ValueError("heliboard-pin.json must declare failClosed == true")
    if raw.get("binariesInRepo") is not False:
        raise ValueError("heliboard-pin.json must declare binariesInRepo == false")
    if raw.get("license") != "GPL-3.0":
        raise ValueError("heliboard-pin.json must declare upstream license GPL-3.0")
    source_commit = raw.get("sourceCommit", "")
    if not isinstance(source_commit, str) or not HEX_40.match(source_commit):
        raise ValueError(f"heliboard-pin.json has invalid 40-char sourceCommit: {source_commit!r}")
    policy = raw.get("verificationPolicy")
    if not isinstance(policy, dict):
        raise ValueError("heliboard-pin.json missing verificationPolicy")
    for flag in (
        "failClosed",
        "categoryHomeForbidden",
        "internetPermissionForbidden",
        "preserveLatinImeFallback",
        "requireSingleSigner",
    ):
        if policy.get(flag) is not True:
            raise ValueError(f"heliboard-pin.json verificationPolicy.{flag} must be true")
    if policy.get("allowUnverifiedFallback") is not False:
        raise ValueError("heliboard-pin.json verificationPolicy.allowUnverifiedFallback must be false")

    release = raw.get("release")
    if not isinstance(release, dict):
        raise ValueError("heliboard-pin.json missing release mapping")
    url = release.get("url", "")
    if not isinstance(url, str) or not url.startswith("https://github.com/HeliBorg/HeliBoard/releases/download/"):
        raise ValueError(f"heliboard-pin.json release.url must be an official HeliBoard GitHub release URL: {url!r}")
    if release.get("packageName") != "helium314.keyboard":
        raise ValueError("heliboard-pin.json release.packageName must be helium314.keyboard")
    if release.get("imeComponent") != "helium314.keyboard/helium314.keyboard.latin.LatinIME":
        raise ValueError("heliboard-pin.json release.imeComponent mismatch")
    if not isinstance(release.get("versionCode"), int) or release["versionCode"] <= 0:
        raise ValueError("heliboard-pin.json release.versionCode must be a positive integer")
    if not isinstance(release.get("sizeBytes"), int) or release["sizeBytes"] <= 0:
        raise ValueError("heliboard-pin.json release.sizeBytes must be a positive integer")
    for digest_field in ("apkSha256", "signingCertSha256"):
        val = release.get(digest_field, "")
        if not isinstance(val, str) or not HEX_64.match(val):
            raise ValueError(f"heliboard-pin.json release.{digest_field} must be a 64-char hex sha256")
    for path_field in ("targetPath", "targetApkName", "expectedModule"):
        val = release.get(path_field, "")
        if not isinstance(val, str) or not val or ".." in val:
            raise ValueError(f"heliboard-pin.json release.{path_field} is invalid")
    return raw


def discover_tool(explicit: Path | None, name: str) -> Path | None:
    if explicit is not None:
        return explicit if explicit.is_file() else None
    found = shutil.which(name)
    if found:
        return Path(found)
    candidates: list[Path] = []
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(env_key)
        if val:
            candidates.append(Path(val).expanduser())
    candidates.extend([
        Path.home() / "Library" / "Android" / "sdk",
        Path("/opt/homebrew/share/android-commandlinetools"),
        Path("/usr/local/lib/android/sdk"),
    ])
    for sdk_root in candidates:
        build_tools = sdk_root / "build-tools"
        if not build_tools.is_dir():
            continue
        matches = sorted(build_tools.glob(f"*/{name}"), reverse=True)
        if matches:
            return matches[0]
    return None


def verify_apk(
    pin: dict[str, Any],
    apk_path: Path,
    aapt2_path: Path | None = None,
    apksigner_path: Path | None = None,
    require_apk_tools: bool = False,
) -> dict[str, Any]:
    release = pin["release"]
    failures: list[str] = []
    size_ok = False
    sha_ok = False
    actual_size: int | None = None
    actual_sha: str | None = None
    signer_checks: dict[str, Any] = {"checked": False, "ok": False, "signers": []}
    manifest_checks: dict[str, Any] = {"checked": False, "ok": False}

    if not apk_path.is_file():
        failures.append(f"HeliBoard APK missing: {apk_path}")
        return {
            "ok": False,
            "apkPath": str(apk_path),
            "sizeOk": False,
            "sha256Ok": False,
            "signerChecks": signer_checks,
            "manifestChecks": manifest_checks,
            "failures": failures,
        }

    actual_size = apk_path.stat().st_size
    size_ok = actual_size == release["sizeBytes"]
    if not size_ok:
        failures.append(
            f"HeliBoard APK size mismatch (expected {release['sizeBytes']}, got {actual_size})"
        )

    actual_sha = sha256_file(apk_path)
    sha_ok = actual_sha == release["apkSha256"].lower()
    if not sha_ok:
        failures.append(
            f"HeliBoard APK SHA-256 mismatch (expected {release['apkSha256']}, got {actual_sha})"
        )

    resolved_signer = discover_tool(apksigner_path, "apksigner")
    if resolved_signer is None:
        if require_apk_tools:
            failures.append("apksigner binary not found while --require-apk-tools is enabled")
    else:
        proc = subprocess.run(
            [str(resolved_signer), "verify", "--print-certs", str(apk_path)],
            capture_output=True,
            text=True,
            check=False,
        )
        signers = [m.lower() for m in SIGNER_SHA_RE.findall(proc.stdout + "\n" + proc.stderr)]
        signer_ok = (
            proc.returncode == 0
            and len(signers) == 1
            and signers[0] == release["signingCertSha256"].lower()
        )
        signer_checks = {
            "checked": True,
            "ok": signer_ok,
            "signers": signers,
            "expectedSigner": release["signingCertSha256"].lower(),
        }
        if not signer_ok:
            failures.append(
                f"HeliBoard APK signer verification failed (rc={proc.returncode}, signers={signers})"
            )

    resolved_aapt2 = discover_tool(aapt2_path, "aapt2")
    if resolved_aapt2 is None:
        if require_apk_tools:
            failures.append("aapt2 binary not found while --require-apk-tools is enabled")
    else:
        badging = subprocess.run(
            [str(resolved_aapt2), "dump", "badging", str(apk_path)],
            capture_output=True,
            text=True,
            check=False,
        )
        xmltree = subprocess.run(
            [str(resolved_aapt2), "dump", "xmltree", str(apk_path), "--file", "AndroidManifest.xml"],
            capture_output=True,
            text=True,
            check=False,
        )
        pkg_match = PACKAGE_BADGING_RE.search(badging.stdout)
        pkg_name = pkg_match.group(1) if pkg_match else None
        ver_code = int(pkg_match.group(2)) if pkg_match else None
        has_home = "android.intent.category.HOME" in badging.stdout or "android.intent.category.HOME" in xmltree.stdout
        has_internet = "'android.permission.INTERNET'" in badging.stdout or '"android.permission.INTERNET"' in xmltree.stdout
        has_ime = (
            release["imeServiceClass"] in xmltree.stdout
            and "android.permission.BIND_INPUT_METHOD" in xmltree.stdout
        )
        extract = re.search(r"android:extractNativeLibs(?:\(0x[0-9a-f]+\))?=true\b", xmltree.stdout)
        zipalign = resolved_aapt2.with_name("zipalign")
        aligned = zipalign.is_file() and subprocess.run(
            [str(zipalign), "-c", "-p", "4", str(apk_path)], capture_output=True, check=False,
        ).returncode == 0
        m_ok = (
            aligned and extract is not None and
            badging.returncode == 0
            and xmltree.returncode == 0
            and pkg_name == release["packageName"]
            and ver_code == release["versionCode"]
            and not has_home
            and not has_internet
            and has_ime
        )
        manifest_checks = {
            "checked": True,
            "ok": m_ok,
            "packageName": pkg_name,
            "versionCode": ver_code,
            "categoryHomePresent": has_home,
            "internetPermissionPresent": has_internet,
            "imeServiceDeclared": has_ime,
            "aligned": aligned,
            "extractNativeLibs": extract is not None,
        }
        if not m_ok:
            failures.append(
                f"HeliBoard manifest checks failed: {json.dumps(manifest_checks, sort_keys=True)}"
            )

    return {
        "ok": len(failures) == 0,
        "apkPath": str(apk_path),
        "actualSizeBytes": actual_size,
        "actualSha256": actual_sha,
        "sizeOk": size_ok,
        "sha256Ok": sha_ok,
        "signerChecks": signer_checks,
        "manifestChecks": manifest_checks,
        "failures": failures,
    }


def verify_tree(
    pin: dict[str, Any],
    aosp_root: Path,
    aapt2_path: Path | None = None,
    apksigner_path: Path | None = None,
    require_apk_tools: bool = False,
) -> dict[str, Any]:
    release = pin["release"]
    target_dir = aosp_root / release["targetPath"]
    apk_path = target_dir / release["targetApkName"]
    bp_path = target_dir / "Android.bp"
    notice_path = target_dir / "NOTICE"
    report = verify_apk(
        pin,
        apk_path,
        aapt2_path=aapt2_path,
        apksigner_path=apksigner_path,
        require_apk_tools=require_apk_tools,
    )
    failures = list(report["failures"])
    if not failures:
        try:
            native_payload(apk_path, install=False)
        except (ValueError, OSError, zipfile.BadZipFile) as error:
            failures.append(str(error))
    bp_ok = False
    if not bp_path.is_file():
        failures.append(f"Missing generated Android.bp: {bp_path}")
    else:
        bp_text = bp_path.read_text(encoding="utf-8")
        bp_ok = bp_text == blueprint(release)
        if not bp_ok:
            failures.append("Generated HeliBoard blueprint differs from pinned APK and native library plan")
    notice_ok = notice_path.is_file() and "GPL-3.0" in notice_path.read_text(encoding="utf-8")
    if not notice_ok:
        failures.append(f"Missing GPL-3.0 NOTICE file: {notice_path}")
    report["blueprintOk"] = bp_ok
    report["noticeOk"] = notice_ok
    report["failures"] = failures
    report["ok"] = len(failures) == 0
    return report


def fetch_into_aosp(
    pin: dict[str, Any],
    aosp_root: Path,
    apk_cache: Path | None = None,
    notice_src: Path = NOTICE_FILE_DEFAULT,
) -> Path:
    release = pin["release"]
    target_dir = aosp_root / release["targetPath"]
    target_dir.mkdir(parents=True, exist_ok=True)
    dst_apk = target_dir / release["targetApkName"]

    if apk_cache is not None and apk_cache.is_file():
        actual = sha256_file(apk_cache)
        if actual != release["apkSha256"].lower():
            raise ValueError(
                f"Cached HeliBoard APK SHA-256 mismatch: expected {release['apkSha256']}, got {actual}"
            )
        shutil.copyfile(apk_cache, dst_apk)
    elif dst_apk.is_file() and sha256_file(dst_apk) == release["apkSha256"].lower():
        pass
    else:
        req = urllib.request.Request(
            release["url"],
            headers={"User-Agent": "alpha-aosp-heliboard-fetcher/1.0"},
        )
        with tempfile.NamedTemporaryFile(dir=target_dir, prefix=".heliboard-", suffix=".tmp", delete=False) as tmp:
            tmp_path = Path(tmp.name)
            try:
                with urllib.request.urlopen(req, timeout=120) as resp:
                    shutil.copyfileobj(resp, tmp)
            except Exception:
                tmp_path.unlink(missing_ok=True)
                raise
        actual = sha256_file(tmp_path)
        if actual != release["apkSha256"].lower():
            tmp_path.unlink(missing_ok=True)
            raise ValueError(
                f"Downloaded HeliBoard APK SHA-256 mismatch: expected {release['apkSha256']}, got {actual}"
            )
        tmp_path.replace(dst_apk)

    native_payload(dst_apk, install=True)
    (target_dir / "Android.bp").write_text(blueprint(release), encoding="utf-8")
    shutil.copyfile(notice_src, target_dir / "NOTICE")
    return dst_apk


def build_plan(pin: dict[str, Any], aosp_root: Path) -> dict[str, Any]:
    release = pin["release"]
    return {
        "ok": True,
        "mode": "dry-run",
        "androidRelease": pin.get("androidRelease"),
        "aospTag": pin.get("aospTag"),
        "license": pin.get("license"),
        "failClosed": pin.get("failClosed"),
        "aospRoot": str(aosp_root),
        "release": {
            "version": release["version"],
            "versionCode": release["versionCode"],
            "packageName": release["packageName"],
            "imeComponent": release["imeComponent"],
            "fallbackImeComponent": release["fallbackImeComponent"],
            "url": release["url"],
            "sizeBytes": release["sizeBytes"],
            "apkSha256": release["apkSha256"],
            "signingCertSha256": release["signingCertSha256"],
            "targetPath": str(aosp_root / release["targetPath"]),
            "targetApk": str(aosp_root / release["targetPath"] / release["targetApkName"]),
        },
    }


def main(argv: list[str]) -> int:
    parser = argparse.ArgumentParser(
        description="Fetch and verify the pinned official HeliBoard release APK fail-closed."
    )
    parser.add_argument("--pin", type=Path, default=PIN_FILE_DEFAULT, help="Path to heliboard-pin.json")
    parser.add_argument("--aosp-root", type=Path, default=Path("/aosp"), help="Target AOSP checkout root")
    parser.add_argument("--apk-cache", type=Path, default=None, help="Optional pre-downloaded APK path to verify and stage")
    parser.add_argument("--aapt2", type=Path, default=None, help="Optional explicit path to aapt2")
    parser.add_argument("--apksigner", type=Path, default=None, help="Optional explicit path to apksigner")
    parser.add_argument("--require-apk-tools", action="store_true", help="Fail if aapt2 or apksigner is unavailable")
    parser.add_argument("--dry-run", action="store_true", help="Validate pin and print JSON plan without network")
    parser.add_argument("--verify", action="store_true", help="Verify an existing staged AOSP HeliBoard tree")
    args = parser.parse_args(argv)

    pin = load_pin(args.pin)
    if args.dry_run:
        print(json.dumps(build_plan(pin, args.aosp_root), indent=2))
        return 0
    if args.verify:
        report = verify_tree(
            pin,
            args.aosp_root,
            aapt2_path=args.aapt2,
            apksigner_path=args.apksigner,
            require_apk_tools=args.require_apk_tools,
        )
        print(json.dumps(report, indent=2))
        return 0 if report["ok"] else 1

    fetch_into_aosp(pin, args.aosp_root, apk_cache=args.apk_cache)
    report = verify_tree(
        pin,
        args.aosp_root,
        aapt2_path=args.aapt2,
        apksigner_path=args.apksigner,
        require_apk_tools=args.require_apk_tools,
    )
    print(json.dumps(report, indent=2))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
