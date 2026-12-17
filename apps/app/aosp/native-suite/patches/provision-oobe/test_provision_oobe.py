"""Host verification and JVM policy tests for Alpha Provision OOBE & privapp patches."""
from pathlib import Path
import hashlib
import json
import re
import subprocess
import sys
import tempfile
import unittest

OOBE_DIR = Path(__file__).resolve().parent
PATCHES_DIR = OOBE_DIR.parent
PRIVAPP_DIR = PATCHES_DIR / "provision-privapp"
AOSP_DIR = PATCHES_DIR.parent.parent
sys.path.insert(0, str(AOSP_DIR / "branding" / "system-entry"))
from portable_tools import java_binary

EXPECTED_ADDED_PRIVAPP_PERMS = {
    "android.permission.STATUS_BAR",
    "android.permission.CHANGE_OVERLAY_PACKAGES",
    "android.permission.MODIFY_DAY_NIGHT_MODE",
}

STUBS = {
    "android/content/pm/ApplicationInfo.java": """package android.content.pm;
public class ApplicationInfo {
  public static final int FLAG_SYSTEM = 1;
  public static final int FLAG_UPDATED_SYSTEM_APP = 128;
}
""",
}

JVM_DRIVER = """package com.android.provision;

import android.content.pm.ApplicationInfo;

public class ProvisionOobePolicyDriver {
  private static int checks = 0;

  private static void check(boolean cond, String msg) {
    checks++;
    if (!cond) throw new AssertionError(msg);
  }

  public static void main(String[] args) {
    for (int mask = 0; mask < 128; mask++) {
      boolean devProv = (mask & 1) != 0;
      boolean userDone = (mask & 2) != 0;
      boolean sysUser = (mask & 4) != 0;
      boolean devOwner = (mask & 8) != 0;
      boolean managed = (mask & 16) != 0;
      boolean demo = (mask & 32) != 0;
      boolean harness = (mask & 64) != 0;

      boolean expected = (!devProv || !userDone)
          && sysUser && !devOwner && !managed && !demo && !harness;
      boolean actual = AlphaProvisionOobePolicy.shouldLaunchAlphaOobe(
          devProv, userDone, sysUser, devOwner, managed, demo, harness);
      check(actual == expected, "shouldLaunchAlphaOobe mismatch for mask=" + mask);
    }

    check(AlphaProvisionOobePolicy.isTrustedPreinstalledApp(true, ApplicationInfo.FLAG_SYSTEM),
        "system app must be trusted");
    check(AlphaProvisionOobePolicy.isTrustedPreinstalledApp(true, ApplicationInfo.FLAG_UPDATED_SYSTEM_APP),
        "updated system app must be trusted");
    check(AlphaProvisionOobePolicy.isTrustedPreinstalledApp(
        true, ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP),
        "system+updated app must be trusted");
    check(!AlphaProvisionOobePolicy.isTrustedPreinstalledApp(false, ApplicationInfo.FLAG_SYSTEM),
        "disabled system app must be rejected");
    check(!AlphaProvisionOobePolicy.isTrustedPreinstalledApp(true, 0),
        "user-installed sideload app must be rejected");

    check(AlphaProvisionOobePolicy.shouldRetryAfterCancel(0, false), "attempt 0 retries");
    check(AlphaProvisionOobePolicy.shouldRetryAfterCancel(1, false), "attempt 1 retries once");
    check(!AlphaProvisionOobePolicy.shouldRetryAfterCancel(2, false), "attempt 2 hits fail-safe cap");
    check(!AlphaProvisionOobePolicy.shouldRetryAfterCancel(1, true), "provider completed skips retry");

    check("ink_dark".equals(AlphaProvisionOobePolicy.normalizeThemeMode(null)), "null -> ink_dark");
    check("ink_dark".equals(AlphaProvisionOobePolicy.normalizeThemeMode("InkDark")), "InkDark -> ink_dark");
    check("crisp_light".equals(AlphaProvisionOobePolicy.normalizeThemeMode("CrispLight")), "CrispLight");
    check("crisp_light".equals(AlphaProvisionOobePolicy.normalizeThemeMode("crisp-light")), "crisp-light");
    check("material_you".equals(AlphaProvisionOobePolicy.normalizeThemeMode("MaterialYou")), "MaterialYou");
    check("tokyo_night".equals(AlphaProvisionOobePolicy.normalizeThemeMode("tokyo_night")), "tokyo_night");
    check("gruvbox".equals(AlphaProvisionOobePolicy.normalizeThemeMode("GRUVBOX")), "gruvbox");
    check("catppuccin".equals(AlphaProvisionOobePolicy.normalizeThemeMode("Catppuccin")), "catppuccin");
    check("everforest".equals(AlphaProvisionOobePolicy.normalizeThemeMode("everforest")), "everforest");
    check("ink_dark".equals(AlphaProvisionOobePolicy.normalizeThemeMode("unknown")), "unknown -> ink_dark");

    check(AlphaProvisionOobePolicy.paletteJsonForTheme("material_you") == null,
        "material_you must not overwrite dynamic palette");
    check(AlphaProvisionOobePolicy.paletteJsonForTheme("ink_dark").contains("\\"0000FF\\""), "ink_dark cobalt");
    check(AlphaProvisionOobePolicy.paletteJsonForTheme("crisp_light").contains("\\"0000FF\\""), "crisp_light cobalt");
    check(AlphaProvisionOobePolicy.paletteJsonForTheme("tokyo_night").contains("\\"7AA2F7\\""), "tokyo_night hex");
    check(AlphaProvisionOobePolicy.paletteJsonForTheme("gruvbox").contains("\\"D79921\\""), "gruvbox hex");
    check(AlphaProvisionOobePolicy.paletteJsonForTheme("catppuccin").contains("\\"CBA6F7\\""), "catppuccin hex");
    check(AlphaProvisionOobePolicy.paletteJsonForTheme("everforest").contains("\\"A7C080\\""), "everforest hex");

    check(AlphaProvisionOobePolicy.nightModeForTheme("crisp_light") == AlphaProvisionOobePolicy.MODE_NIGHT_NO,
        "crisp_light -> MODE_NIGHT_NO");
    check(AlphaProvisionOobePolicy.nightModeForTheme("ink_dark") == AlphaProvisionOobePolicy.MODE_NIGHT_YES,
        "ink_dark -> MODE_NIGHT_YES");
    check(AlphaProvisionOobePolicy.nightModeForTheme(null) == AlphaProvisionOobePolicy.MODE_NIGHT_YES,
        "default -> MODE_NIGHT_YES");

    check(AlphaProvisionOobePolicy.GESTURE_OVERLAY.equals(AlphaProvisionOobePolicy.navigationOverlayForMode(null)),
        "null -> gestural");
    check(AlphaProvisionOobePolicy.GESTURE_OVERLAY.equals(AlphaProvisionOobePolicy.navigationOverlayForMode("gestural")),
        "gestural -> gestural");
    check(AlphaProvisionOobePolicy.THREE_BUTTON_OVERLAY.equals(
        AlphaProvisionOobePolicy.navigationOverlayForMode("three_button")), "three_button -> threebutton");
    check(AlphaProvisionOobePolicy.THREE_BUTTON_OVERLAY.equals(
        AlphaProvisionOobePolicy.navigationOverlayForMode("3button")), "3button -> threebutton");

    String latin = "com.android.inputmethod.latin/.LatinIME";
    String voice = "ai.alphacompute.alphaphone/.voice.AlphaKeyboardDictationService;1234";
    check(latin.equals(AlphaProvisionOobePolicy.appendEnabledIme(null, latin)), "null enabled");
    check(latin.equals(AlphaProvisionOobePolicy.appendEnabledIme("", latin)), "empty enabled");
    check((voice + ":" + latin).equals(AlphaProvisionOobePolicy.appendEnabledIme(voice, latin)),
        "preserve existing dictation IME");
    check((voice + ":" + latin + ";99").equals(
        AlphaProvisionOobePolicy.appendEnabledIme(voice + ":" + latin + ";99", latin)),
        "do not duplicate LatinIME with subtype");

    System.out.println("PASS AlphaProvisionOobePolicy checks=" + checks);
  }
}
"""


def sha256_bytes(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


class ProvisionOobePatchTest(unittest.TestCase):
    def test_oobe_and_privapp_manifests_and_digests(self):
        oobe_manifest = json.loads((OOBE_DIR / "manifest.json").read_text())
        self.assertEqual(oobe_manifest["schema"], 1)
        self.assertEqual(oobe_manifest["project"], "packages/apps/Provision")
        oobe_patch = (OOBE_DIR / oobe_manifest["patch"]).read_bytes()
        self.assertEqual(sha256_bytes(oobe_patch), oobe_manifest["patchSha256"])
        self.assertEqual(
            [row["path"] for row in oobe_manifest["files"]],
            [
                "AndroidManifest.xml",
                "src/com/android/provision/AlphaProvisionOobePolicy.java",
                "src/com/android/provision/DefaultActivity.java",
            ],
        )

        policy_bytes = (OOBE_DIR / "AlphaProvisionOobePolicy.java").read_bytes()
        policy_entry = oobe_manifest["files"][1]
        self.assertIsNone(policy_entry["beforeSha256"])
        self.assertEqual(policy_entry["afterSha256"], sha256_bytes(policy_bytes))

        privapp_manifest = json.loads((PRIVAPP_DIR / "manifest.json").read_text())
        self.assertEqual(privapp_manifest["schema"], 1)
        self.assertEqual(privapp_manifest["project"], "frameworks/base")
        privapp_patch = (PRIVAPP_DIR / privapp_manifest["patch"]).read_bytes()
        self.assertEqual(sha256_bytes(privapp_patch), privapp_manifest["patchSha256"])
        self.assertEqual(
            [row["path"] for row in privapp_manifest["files"]],
            ["data/etc/com.android.provision.xml"],
        )

    def test_manifest_privapp_alignment_and_invariants(self):
        oobe_patch_text = (OOBE_DIR / "alpha-provision-oobe.patch").read_text()
        privapp_patch_text = (PRIVAPP_DIR / "alpha-provision-privapp.patch").read_text()

        manifest_added_perms = set(
            re.findall(r'^\+\s*<uses-permission android:name="([^"]+)"/>', oobe_patch_text, re.M)
        )
        privapp_added_perms = set(
            re.findall(r'^\+\s*<permission name="([^"]+)"/>', privapp_patch_text, re.M)
        )
        self.assertEqual(manifest_added_perms, EXPECTED_ADDED_PRIVAPP_PERMS)
        self.assertEqual(privapp_added_perms, EXPECTED_ADDED_PRIVAPP_PERMS)

        self.assertNotIn("com.google.android", privapp_patch_text)
        self.assertNotIn("com.android.vending", privapp_patch_text)

        self.assertIn('+<package android:name="ai.alphacompute.os.settings"/>'.replace("+", ""), oobe_patch_text)
        self.assertIn('+<queries>', oobe_patch_text.replace("    ", ""))
        self.assertNotIn("-                <category android:name=\"android.intent.category.HOME\"/>", oobe_patch_text)
        self.assertNotIn("-                <category android:name=\"android.intent.category.SETUP_WIZARD\"/>", oobe_patch_text)

        self.assertIn("+            startActivityForResult(intent, REQUEST_CODE_ALPHA_OOBE);", oobe_patch_text)
        self.assertNotIn("FLAG_ACTIVITY_NEW_TASK", oobe_patch_text)

        self.assertIn("provisionDeviceOwner();", oobe_patch_text)
        self.assertNotIn("-        if (provisionDeviceOwner) {", oobe_patch_text)
        self.assertNotIn("-            provisionDeviceOwner();", oobe_patch_text)

        self.assertIn("+        lockSystemUi();", oobe_patch_text)
        self.assertIn("+        unlockSystemUi();", oobe_patch_text)
        self.assertIn("+        setProvisioningState();", oobe_patch_text)
        self.assertIn("+        disableSelfAndFinish();", oobe_patch_text)

    def test_patch_policy_source_matches_standalone_file(self):
        patch_text = (OOBE_DIR / "alpha-provision-oobe.patch").read_text()
        marker = "diff --git a/src/com/android/provision/AlphaProvisionOobePolicy.java b/src/com/android/provision/AlphaProvisionOobePolicy.java\n"
        start = patch_text.index(marker)
        end = patch_text.index("diff --git a/src/com/android/provision/DefaultActivity.java", start)
        hunk = patch_text[start:end]
        reconstructed_lines = [
            line[1:] for line in hunk.splitlines(keepends=True) if line.startswith("+") and not line.startswith("+++ ")
        ]
        reconstructed = "".join(reconstructed_lines)
        actual = (OOBE_DIR / "AlphaProvisionOobePolicy.java").read_text()
        self.assertEqual(reconstructed, actual)

    def test_policy_compiles_and_passes_host_jvm_checks(self):
        with tempfile.TemporaryDirectory(prefix="alpha-provision-oobe-") as directory:
            root = Path(directory)
            sources = [str(OOBE_DIR / "AlphaProvisionOobePolicy.java")]
            for rel, code in STUBS.items():
                path = root / rel
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(code)
                sources.append(str(path))
            driver = root / "com/android/provision/ProvisionOobePolicyDriver.java"
            driver.parent.mkdir(parents=True, exist_ok=True)
            driver.write_text(JVM_DRIVER)
            sources.append(str(driver))

            compiled = subprocess.run(
                [java_binary("javac"), "--release", "11", "-d", directory, *sources],
                capture_output=True,
                text=True,
            )
            self.assertEqual(compiled.returncode, 0, compiled.stderr)
            output = subprocess.check_output(
                [java_binary("java"), "-cp", directory, "com.android.provision.ProvisionOobePolicyDriver"],
                text=True,
            )
            self.assertIn("PASS AlphaProvisionOobePolicy checks=", output)


if __name__ == "__main__":
    unittest.main(verbosity=2)
