from pathlib import Path
import hashlib
import json
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent
AOSP_ROOT = ROOT.parent.parent.parent
sys.path.insert(0, str(AOSP_ROOT / "branding" / "system-entry"))
from portable_tools import java_binary


class NativeAppOpsPatchTest(unittest.TestCase):
    def test_manifest_digests_and_policy_source_alignment(self):
        manifest = json.loads((ROOT / "manifest.json").read_text())
        self.assertEqual(manifest["schema"], 1)
        self.assertEqual(manifest["project"], "frameworks/base")
        self.assertEqual(manifest["revision"], "94b4c163b7dfe5ce3607f7bb8456f9573f7de57d")

        patch_path = ROOT / manifest["patch"]
        patch_bytes = patch_path.read_bytes()
        self.assertEqual(hashlib.sha256(patch_bytes).hexdigest(), manifest["patchSha256"])

        files_by_path = {row["path"]: row for row in manifest["files"]}
        self.assertEqual(
            set(files_by_path.keys()),
            {
                "services/core/java/com/android/server/pm/permission/AlphaNativeAppOpsPolicy.java",
                "services/core/java/com/android/server/pm/permission/DefaultPermissionGrantPolicy.java",
            },
        )

        policy_row = files_by_path[
            "services/core/java/com/android/server/pm/permission/AlphaNativeAppOpsPolicy.java"
        ]
        self.assertIsNone(policy_row["beforeSha256"])
        policy_bytes = (ROOT / "AlphaNativeAppOpsPolicy.java").read_bytes()
        self.assertEqual(hashlib.sha256(policy_bytes).hexdigest(), policy_row["afterSha256"])

        shared_manifest = json.loads(
            (AOSP_ROOT / "branding" / "shared-storage" / "manifest.json").read_text()
        )
        shared_dpgp = next(
            row
            for row in shared_manifest["files"]
            if row["path"]
            == "services/core/java/com/android/server/pm/permission/DefaultPermissionGrantPolicy.java"
        )
        dpgp_row = files_by_path[
            "services/core/java/com/android/server/pm/permission/DefaultPermissionGrantPolicy.java"
        ]
        self.assertEqual(dpgp_row["beforeSha256"], shared_dpgp["afterSha256"])
        self.assertNotEqual(dpgp_row["afterSha256"], dpgp_row["beforeSha256"])

        patch_text = patch_bytes.decode("utf-8")
        self.assertIn("grantAlphaNativeAppOpsDefaults(pm, userId);", patch_text)
        self.assertIn("grantAlphaNativeAppOpsDefaults(NO_PM_CACHE, UserHandle.USER_SYSTEM);", patch_text)
        self.assertIn("policy.getDeviceOwnerComponentOnAnyUser() != null", patch_text)
        self.assertIn("policy.isOrganizationOwnedDeviceWithManagedProfile()", patch_text)
        self.assertIn("mode != android.app.AppOpsManager.MODE_DEFAULT", patch_text)
        self.assertIn("ops.setUidMode(grant.op, uid, android.app.AppOpsManager.MODE_ALLOWED);", patch_text)
        self.assertNotIn("REQUEST_INSTALL_PACKAGES", patch_text)
        self.assertNotIn("MANAGE_APP_OPS_MODES", patch_text)

    def test_native_appops_policy_executes_on_jvm_with_all_invariants(self):
        with tempfile.TemporaryDirectory(prefix="alpha-native-appops-") as directory:
            d = Path(directory)
            probe = d / "NativeAppOpsProbe.java"
            probe.write_text(
                """package com.android.server.pm.permission;
import java.util.HashSet;
import java.util.Set;
public class NativeAppOpsProbe {
    public static void main(String[] args) {
        if (AlphaNativeAppOpsPolicy.GRANTS.length != 5) {
            throw new AssertionError("expected 5 grants");
        }
        Set<String> keys = new HashSet<>();
        Set<String> settings = new HashSet<>();
        for (AlphaNativeAppOpsPolicy.Grant g : AlphaNativeAppOpsPolicy.GRANTS) {
            if ("android.permission.REQUEST_INSTALL_PACKAGES".equals(g.permission)) {
                throw new AssertionError("ownersChoices must never be granted");
            }
            if (!keys.add(g.packageName + "|" + g.permission + "|" + g.op)) {
                throw new AssertionError("duplicate grant entry");
            }
            if (!settings.add(g.grantedSetting)) {
                throw new AssertionError("duplicate setting key");
            }
        }
        int checks = 0;
        for (AlphaNativeAppOpsPolicy.Grant g : AlphaNativeAppOpsPolicy.GRANTS) {
            for (int user : new int[] {0, 10}) {
                for (boolean installed : new boolean[] {false, true}) {
                    for (boolean preinstalled : new boolean[] {false, true}) {
                        for (boolean requested : new boolean[] {false, true}) {
                            for (boolean unconfigured : new boolean[] {false, true}) {
                                for (boolean applied : new boolean[] {false, true}) {
                                    boolean expected = !applied
                                            && user == 0
                                            && installed
                                            && preinstalled
                                            && requested
                                            && unconfigured;
                                    boolean actual = AlphaNativeAppOpsPolicy.shouldGrant(
                                            user, g.packageName, g.permission, g.op,
                                            installed, preinstalled, requested, unconfigured, applied);
                                    if (actual != expected) {
                                        throw new AssertionError("mismatch for " + g.packageName + " " + g.op);
                                    }
                                    checks++;
                                }
                            }
                        }
                    }
                }
            }
        }
        if (AlphaNativeAppOpsPolicy.shouldGrant(
                0, "com.example.sideload", "android.permission.MANAGE_EXTERNAL_STORAGE",
                "android:manage_external_storage", true, true, true, true, false)) {
            throw new AssertionError("unknown package must be refused");
        }
        if (AlphaNativeAppOpsPolicy.shouldGrant(
                0, "ai.alphacompute.alphaphone", "android.permission.REQUEST_INSTALL_PACKAGES",
                "android:request_install_packages", true, true, true, true, false)) {
            throw new AssertionError("REQUEST_INSTALL_PACKAGES must be refused");
        }
        if (AlphaNativeAppOpsPolicy.shouldGrant(
                0, "ai.alphacompute.native.files", "android.permission.WRITE_SETTINGS",
                "android:write_settings", true, true, true, true, false)) {
            throw new AssertionError("mismatched package/op pair must be refused");
        }
        if (AlphaNativeAppOpsPolicy.shouldGrant(
                0, "ai.alphacompute.os.settings", "android.permission.WRITE_SETTINGS",
                "android:write_settings", true, true, true, true, false)) {
            throw new AssertionError("a UID-wide WRITE_SETTINGS grant would override the owner's package-level choice");
        }
        System.out.println("PASS native appops policy " + checks);
    }
}
"""
            )
            subprocess.run(
                [
                    java_binary("javac"),
                    "-d",
                    str(d),
                    str(ROOT / "AlphaNativeAppOpsPolicy.java"),
                    str(probe),
                ],
                check=True,
                capture_output=True,
                text=True,
            )
            output = subprocess.check_output(
                [java_binary("java"), "-cp", str(d), "com.android.server.pm.permission.NativeAppOpsProbe"],
                text=True,
            )
            self.assertIn("PASS native appops policy 320", output)


if __name__ == "__main__":
    unittest.main()
