from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
APP_ROOT = ROOT.parent.parent
NATIVE_GRADLE_ROOT = APP_ROOT / "android" / "alpha-native"

EXPECTED_MODULES = {
    "AlphaOsSettings": {
        "apk": "apks/AlphaOsSettings.apk",
        "partition": "system_ext_specific",
        "privileged": True,
        "application_id": "ai.alphacompute.os.settings",
        "manifest_rel": "alpha-os-settings/src/main/AndroidManifest.xml",
    },
    "AlphaOverlay": {
        "apk": "apks/AlphaOverlay.apk",
        "partition": "system_ext_specific",
        "privileged": True,
        "application_id": "ai.alphacompute.os.overlay",
        "manifest_rel": "alpha-overlay/src/main/AndroidManifest.xml",
    },
    "AlphaAssistant": {
        "apk": "apks/AlphaAssistant.apk",
        "partition": "product_specific",
        "privileged": False,
        "application_id": "ai.alphacompute.native.assistant",
        "manifest_rel": "alpha-apps/assistant/src/main/AndroidManifest.xml",
    },
    "AlphaNativePhone": {
        "apk": "apks/AlphaNativePhone.apk",
        "partition": "product_specific",
        "privileged": False,
        "application_id": "ai.alphacompute.native.phone",
        "manifest_rel": "alpha-apps/phone/src/main/AndroidManifest.xml",
    },
    "AlphaMessages": {
        "apk": "apks/AlphaMessages.apk",
        "partition": "product_specific",
        "privileged": False,
        "application_id": "ai.alphacompute.native.messages",
        "manifest_rel": "alpha-apps/messages/src/main/AndroidManifest.xml",
    },
    "AlphaNotes": {
        "apk": "apks/AlphaNotes.apk",
        "partition": "product_specific",
        "privileged": False,
        "application_id": "ai.alphacompute.native.notes",
        "manifest_rel": "alpha-apps/notes/src/main/AndroidManifest.xml",
    },
}

FORBIDDEN_BINARY_EXTENSIONS = {".apk", ".apex", ".jar", ".dex", ".so", ".vdex", ".odex"}
FORBIDDEN_PRIVAPP_PERMISSIONS = {
    "android.permission.INSTALL_PACKAGES",
    "android.permission.DELETE_PACKAGES",
    "android.permission.INJECT_EVENTS",
    "android.permission.READ_FRAME_BUFFER",
    "android.permission.WRITE_SECURE_SETTINGS",
}


def parse_app_import_blocks(blueprint_text: str) -> dict[str, str]:
    blocks: dict[str, str] = {}
    for match in re.finditer(r"android_app_import\s*\{(.*?)\n\}", blueprint_text, re.DOTALL):
        body = match.group(1)
        name_match = re.search(r'\bname\s*:\s*"([^"]+)"', body)
        if name_match:
            blocks[name_match.group(1)] = body
    return blocks


class NativeSuitePlanTest(unittest.TestCase):
    def test_blueprint_defines_all_six_native_modules_with_correct_partitions(self):
        bp = (ROOT / "Android.bp").read_text()
        self.assertIn('default_applicable_licenses: ["Android-Apache-2.0"]', bp)
        self.assertIn('name: "AlphaNativeSuitePrivappPermissions"', bp)
        self.assertIn('src: "privapp-permissions-alpha-native-suite.xml"', bp)

        blocks = parse_app_import_blocks(bp)
        self.assertEqual(set(blocks.keys()), set(EXPECTED_MODULES.keys()))
        self.assertNotIn("AlphaPhone", blocks, "dialer module must not collide with /product/priv-app/AlphaPhone")

        for name, spec in EXPECTED_MODULES.items():
            body = blocks[name]
            self.assertIn(f'apk: "{spec["apk"]}"', body, f"{name} apk mismatch")
            self.assertIn("presigned: true", body, f"{name} must be presigned")
            self.assertIn("preprocessed: true", body, f"{name} must be preprocessed")
            self.assertIn(f'{spec["partition"]}: true', body, f"{name} partition mismatch")
            self.assertIn("dex_preopt:", body, f"{name} must configure dex_preopt")
            self.assertIn("enabled: false", body, f"{name} must disable dex_preopt")
            if spec["privileged"]:
                self.assertIn("privileged: true", body, f"{name} must be privileged")
                self.assertIn(
                    '"AlphaNativeSuitePrivappPermissions"',
                    body,
                    f"{name} must require privapp permissions XML",
                )
            else:
                self.assertNotIn("privileged: true", body, f"{name} must not be privileged")

    def test_makefile_registers_all_six_native_apks_and_permissions(self):
        mk = (ROOT / "native-suite.mk").read_text()
        for module_name in list(EXPECTED_MODULES.keys()) + ["AlphaNativeSuitePrivappPermissions"]:
            self.assertIn(module_name, mk, f"native-suite.mk missing {module_name}")
        self.assertIn("PRODUCT_PACKAGES +=", mk)
        self.assertNotIn("AlphaPhone", mk.split(), "native-suite.mk must not collide with /product/priv-app/AlphaPhone")

    def test_privapp_permissions_are_least_privilege_and_zero_google(self):
        xml_path = ROOT / "privapp-permissions-alpha-native-suite.xml"
        text = xml_path.read_text()
        self.assertNotIn("com.google.android", text)
        self.assertNotIn("com.android.vending", text)
        self.assertNotIn("android:sharedUserId", text)

        root = ET.fromstring(text)
        blocks = root.findall("privapp-permissions")
        packages = {node.attrib["package"] for node in blocks}
        self.assertEqual(
            packages,
            {"ai.alphacompute.os.settings", "ai.alphacompute.os.overlay"},
        )
        for node in blocks:
            granted = {perm.attrib["name"] for perm in node.findall("permission")}
            self.assertTrue(granted, f"{node.attrib['package']} has empty privapp block")
            self.assertTrue(
                granted.isdisjoint(FORBIDDEN_PRIVAPP_PERMISSIONS),
                f"forbidden privileged grant in {node.attrib['package']}: {granted}",
            )

    def test_no_committed_binary_artifacts_in_native_suite_dir(self):
        for path in ROOT.rglob("*"):
            if path.is_file():
                self.assertNotIn(
                    path.suffix.lower(),
                    FORBIDDEN_BINARY_EXTENSIONS,
                    f"forbidden binary committed in native-suite: {path}",
                )

    def test_readme_documents_all_six_modules_and_cli_flag(self):
        readme = (ROOT / "README.md").read_text()
        for module_name, spec in EXPECTED_MODULES.items():
            self.assertIn(module_name, readme)
            self.assertIn(spec["application_id"], readme)
        self.assertIn("--with-native-ui", readme)
        self.assertIn("IA_SETTINGS", readme)
        self.assertRegex(readme.lower(), r"zero webviews")

    def test_integrated_native_gradle_sources_are_pure_compose_when_present(self):
        settings_gradle = NATIVE_GRADLE_ROOT / "settings.gradle.kts"
        if not settings_gradle.exists():
            return

        for name, spec in EXPECTED_MODULES.items():
            manifest = NATIVE_GRADLE_ROOT / spec["manifest_rel"]
            self.assertTrue(manifest.exists(), f"missing manifest for {name}: {manifest}")
            manifest_text = manifest.read_text()
            self.assertNotIn("android:sharedUserId", manifest_text)
            if name == "AlphaOsSettings":
                self.assertIn("com.android.settings.action.IA_SETTINGS", manifest_text)
                self.assertIn("com.android.settings.category.ia.homepage", manifest_text)
            elif name == "AlphaOverlay":
                self.assertIn("android.service.quicksettings.action.QS_TILE", manifest_text)
                self.assertIn("android.permission.BIND_QUICK_SETTINGS_TILE", manifest_text)
            elif name == "AlphaNativePhone":
                self.assertIn("android.intent.action.DIAL", manifest_text)
                self.assertIn("android.telecom.InCallService", manifest_text)
                self.assertIn("android.permission.BIND_INCALL_SERVICE", manifest_text)
            elif name == "AlphaMessages":
                self.assertIn("android.provider.Telephony.SMS_DELIVER", manifest_text)
                self.assertIn("android.provider.Telephony.WAP_PUSH_DELIVER", manifest_text)
                self.assertIn("android.intent.action.RESPOND_VIA_MESSAGE", manifest_text)

        for kt_file in NATIVE_GRADLE_ROOT.rglob("*.kt"):
            normalized = kt_file.as_posix()
            if "/build/" in normalized or "/test/" in normalized:
                continue
            src = kt_file.read_text()
            self.assertNotIn("android.webkit.WebView", src, f"WebView import forbidden in {kt_file}")
            self.assertNotIn("com.getcapacitor", src, f"Capacitor import forbidden in {kt_file}")


if __name__ == "__main__":
    unittest.main()
