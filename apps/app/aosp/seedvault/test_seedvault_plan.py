import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
FORBIDDEN_BINARY_SUFFIXES = {".apk", ".apex", ".jar", ".dex", ".so", ".vdex", ".odex"}
EXPECTED_SEEDVAULT_PRIVAPP = {
    "android.permission.BACKUP",
    "android.permission.MANAGE_USB",
    "android.permission.INSTALL_PACKAGES",
    "android.permission.INTERACT_ACROSS_USERS_FULL",
    "android.permission.QUERY_USERS",
    "android.permission.READ_LOGS",
    "android.permission.WRITE_SECURE_SETTINGS",
    "android.permission.MANAGE_EXTERNAL_STORAGE",
}


def load_fetcher_module():
    spec = importlib.util.spec_from_file_location("fetch_seedvault", ROOT / "fetch-seedvault.py")
    assert spec is not None and spec.loader is not None
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def find_aapt2() -> Path | None:
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        val = os.environ.get(env_key)
        if val:
            matches = sorted((Path(val).expanduser() / "build-tools").glob("*/aapt2"), reverse=True)
            if matches:
                return matches[0]
    for sdk_root in (
        Path.home() / "Library" / "Android" / "sdk",
        Path("/opt/homebrew/share/android-commandlinetools"),
        Path("/usr/local/lib/android/sdk"),
    ):
        matches = sorted((sdk_root / "build-tools").glob("*/aapt2"), reverse=True)
        if matches:
            return matches[0]
    return None


class SeedvaultModulePlanTest(unittest.TestCase):
    def test_zero_committed_binaries_and_strict_aosp_metadata(self):
        for candidate in ROOT.rglob("*"):
            if candidate.is_file():
                self.assertNotIn(
                    candidate.suffix.lower(),
                    FORBIDDEN_BINARY_SUFFIXES,
                    f"Binary artifact forbidden in Git: {candidate}",
                )

        mk = (ROOT / "seedvault.mk").read_text(encoding="utf-8")
        self.assertIn("ifneq ($(wildcard packages/apps/Seedvault/Android.bp),)", mk)
        for pkg in (
            "Seedvault",
            "LocalContactsBackup",
            "AlphaSeedvaultPrivappPermissions",
            "AlphaSeedvaultSysconfig",
            "AlphaSeedvaultBackupOverlay",
        ):
            self.assertIn(pkg, mk)

        bp = (ROOT / "Android.bp").read_text(encoding="utf-8")
        self.assertIn('name: "AlphaSeedvaultBackupOverlay"', bp)
        self.assertIn('name: "AlphaSeedvaultPrivappPermissions"', bp)
        self.assertIn('name: "AlphaSeedvaultSysconfig"', bp)
        self.assertEqual(bp.count("system_ext_specific: true"), 3)
        self.assertNotIn("product_specific: true", bp)

        privapp_text = (ROOT / "privapp-permissions-seedvault.xml").read_text(encoding="utf-8")
        self.assertNotIn("com.google.android", privapp_text)
        self.assertNotIn("com.android.vending", privapp_text)
        self.assertNotIn("android:sharedUserId", privapp_text)
        privapp_root = ET.fromstring(privapp_text)
        blocks = privapp_root.findall("privapp-permissions")
        self.assertEqual(len(blocks), 1)
        self.assertEqual(blocks[0].attrib["package"], "com.stevesoltys.seedvault")
        granted = {node.attrib["name"] for node in blocks[0].findall("permission")}
        self.assertEqual(granted, EXPECTED_SEEDVAULT_PRIVAPP)

        sysconfig_root = ET.fromstring((ROOT / "sysconfig-seedvault.xml").read_text(encoding="utf-8"))
        wl = sysconfig_root.find("backup-transport-whitelisted-service")
        self.assertIsNotNone(wl)
        self.assertEqual(
            wl.attrib["service"],
            "com.stevesoltys.seedvault/.transport.ConfigurableBackupTransportService",
        )

        overlay_manifest = ET.fromstring(
            (ROOT / "manifests/AlphaSeedvaultBackupOverlay.xml").read_text(encoding="utf-8")
        )
        self.assertEqual(overlay_manifest.attrib["package"], "ai.alphacompute.alpha.overlay.seedvault.backup")
        defaults_root = ET.fromstring(
            (ROOT / "overlay/frameworks/base/packages/SettingsProvider/res/values/defaults.xml").read_text(
                encoding="utf-8"
            )
        )
        bools = {node.attrib["name"]: node.text for node in defaults_root.findall("bool")}
        strings = {node.attrib["name"]: node.text for node in defaults_root.findall("string")}
        self.assertEqual(bools.get("def_backup_enabled"), "true")
        self.assertEqual(
            strings.get("def_backup_transport"),
            "com.stevesoltys.seedvault.transport.ConfigurableBackupTransport",
        )

    def test_fetcher_dry_run_and_fail_closed_tree_verification(self):
        fetcher = load_fetcher_module()
        pin = fetcher.load_pin(ROOT / "seedvault-pin.json")
        self.assertEqual(pin["schemaVersion"], 1)
        self.assertEqual(pin["androidRelease"], "17")
        self.assertEqual(pin["license"], "Apache-2.0")

        proc = subprocess.run(
            ["python3", str(ROOT / "fetch-seedvault.py"), "--dry-run", "--aosp-root", "/tmp/aosp-test"],
            capture_output=True,
            text=True,
            check=True,
        )
        plan = json.loads(proc.stdout)
        self.assertTrue(plan["ok"])
        self.assertEqual(plan["mode"], "dry-run")
        self.assertEqual(
            plan["backupTransportService"],
            "com.stevesoltys.seedvault/.transport.ConfigurableBackupTransportService",
        )
        self.assertEqual(plan["repositories"][0]["targetPath"], "/tmp/aosp-test/packages/apps/Seedvault")
        pin = json.loads((ROOT / "seedvault-pin.json").read_text(encoding="utf-8"))
        paths = {item["path"] for item in pin["repositories"]["Seedvault"]["verifiedFiles"]}
        self.assertIn("storage/lib/Android.bp", paths)
        self.assertIn("storage/lib/schemas/org.calyxos.backup.storage.db.Db/1.json", paths)

        with tempfile.TemporaryDirectory(prefix="alpha-seedvault-test-") as tmp_dir:
            root = Path(tmp_dir)
            aosp_root = root / "aosp"
            repo_dir = aosp_root / "packages/apps/Seedvault"
            repo_dir.mkdir(parents=True)

            manifest_file = repo_dir / "app/src/main/AndroidManifest.xml"
            manifest_file.parent.mkdir(parents=True, exist_ok=True)
            manifest_bytes = (
                b'<manifest package="com.stevesoltys.seedvault">'
                b'<service android:name=".transport.ConfigurableBackupTransportService" />'
                b"</manifest>\n"
            )
            manifest_file.write_bytes(manifest_bytes)
            bp_bytes = b'android_app { name: "Seedvault" }\n'
            (repo_dir / "Android.bp").write_bytes(bp_bytes)

            def git(*args: str) -> str:
                return subprocess.check_output(
                    [
                        "git",
                        "-c", "user.name=Alpha",
                        "-c", "user.email=alpha@example.invalid",
                        "-c", "commit.gpgsign=false",
                        "-c", "core.hooksPath=/dev/null",
                        "-C", str(repo_dir),
                        *args,
                    ],
                    text=True,
                ).strip()

            git("init", "--quiet")
            git("add", ".")
            git("commit", "--quiet", "-m", "Pin fixture")
            commit_sha = git("rev-parse", "HEAD")

            synthetic_pin = json.loads((ROOT / "seedvault-pin.json").read_text(encoding="utf-8"))
            synthetic_pin["repositories"]["Seedvault"]["commit"] = commit_sha
            synthetic_pin["repositories"]["Seedvault"]["verifiedFiles"] = [
                {"path": "Android.bp", "sha256": hashlib.sha256(bp_bytes).hexdigest()},
                {"path": "app/src/main/AndroidManifest.xml", "sha256": hashlib.sha256(manifest_bytes).hexdigest()},
            ]

            ok_report = fetcher.verify_tree(synthetic_pin, aosp_root)
            self.assertTrue(ok_report["ok"], ok_report["failures"])
            self.assertTrue(ok_report["results"][0]["transportDeclared"])
            self.assertFalse(ok_report["results"][0]["categoryHomePresent"])

            (repo_dir / "Android.bp").write_bytes(b"tampered\n")
            tampered_report = fetcher.verify_tree(synthetic_pin, aosp_root)
            self.assertFalse(tampered_report["ok"])
            self.assertTrue(any("SHA-256 mismatch" in msg for msg in tampered_report["failures"]))

            (repo_dir / "Android.bp").write_bytes(bp_bytes)
            synthetic_pin["repositories"]["Seedvault"]["commit"] = "0" * 40
            bad_commit = fetcher.verify_tree(synthetic_pin, aosp_root)
            self.assertFalse(bad_commit["ok"])
            self.assertTrue(any("does not match pinned commit" in msg for msg in bad_commit["failures"]))

    def test_aapt2_compile_overlay_when_available(self):
        aapt2 = find_aapt2()
        if aapt2 is None:
            return
        with tempfile.TemporaryDirectory(prefix="alpha-seedvault-aapt2-") as tmp_dir:
            out_zip = Path(tmp_dir) / "res.zip"
            proc = subprocess.run(
                [
                    str(aapt2),
                    "compile",
                    "--dir",
                    str(ROOT / "overlay/frameworks/base/packages/SettingsProvider/res"),
                    "-o",
                    str(out_zip),
                ],
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)


if __name__ == "__main__":
    unittest.main(verbosity=2)
