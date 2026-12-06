from pathlib import Path
import os
import re
import subprocess
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
AOSP_ROOT = ROOT.parent
APP_ROOT = AOSP_ROOT.parent
NATIVE_GRADLE_ROOT = APP_ROOT / "android" / "alpha-native"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
TOOLS_NS = "{http://schemas.android.com/tools}"
TARGET_API_LEVEL = 36
PROTECTION_FLAG_PRIVILEGED = 0x10

EXPECTED_MODULES = {
    "AlphaOsSettings": {
        "apk": "apks/AlphaOsSettings.apk",
        "partition": "system_ext_specific",
        "privileged": True,
        "overrides": [],
        "application_id": "ai.alphacompute.os.settings",
        "gradle_project": ":alpha-os-settings",
        "manifest_rel": "alpha-os-settings/src/main/AndroidManifest.xml",
        "launcher_activity": ".AlphaSettingsHubActivity",
        "replaces_thin_package": "ai.alphacompute.settings",
    },
    "AlphaOverlay": {
        "apk": "apks/AlphaOverlay.apk",
        "partition": "system_ext_specific",
        "privileged": True,
        "overrides": [],
        "application_id": "ai.alphacompute.os.overlay",
        "gradle_project": ":alpha-overlay",
        "manifest_rel": "alpha-overlay/src/main/AndroidManifest.xml",
        "launcher_activity": None,
        "replaces_thin_package": None,
    },
    "AlphaAssistant": {
        "apk": "apks/AlphaAssistant.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["QuickSearchBox"],
        "application_id": "ai.alphacompute.native.assistant",
        "gradle_project": ":alpha-apps:assistant",
        "manifest_rel": "alpha-apps/assistant/src/main/AndroidManifest.xml",
        "launcher_activity": ".AssistantActivity",
        "replaces_thin_package": None,
    },
    "AlphaNativePhone": {
        "apk": "apks/AlphaNativePhone.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["Dialer", "Contacts"],
        "application_id": "ai.alphacompute.native.phone",
        "gradle_project": ":alpha-apps:phone",
        "manifest_rel": "alpha-apps/phone/src/main/AndroidManifest.xml",
        "launcher_activity": ".PhoneActivity",
        "replaces_thin_package": "ai.alphacompute.phone",
    },
    "AlphaMessages": {
        "apk": "apks/AlphaMessages.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["messaging"],
        "application_id": "ai.alphacompute.native.messages",
        "gradle_project": ":alpha-apps:messages",
        "manifest_rel": "alpha-apps/messages/src/main/AndroidManifest.xml",
        "launcher_activity": ".MessagesActivity",
        "replaces_thin_package": "ai.alphacompute.messages",
    },
    "AlphaNotes": {
        "apk": "apks/AlphaNotes.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.notes",
        "gradle_project": ":alpha-apps:notes",
        "manifest_rel": "alpha-apps/notes/src/main/AndroidManifest.xml",
        "launcher_activity": ".NotesActivity",
        "replaces_thin_package": "ai.alphacompute.notes",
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

KNOWN_PRIVILEGED_PERMISSIONS = {
    "android.permission.ACCESS_NOTIFICATIONS",
    "android.permission.ADD_TRUSTED_DISPLAY",
    "android.permission.BATTERY_STATS",
    "android.permission.BIND_INCALL_SERVICE",
    "android.permission.CALL_PRIVILEGED",
    "android.permission.CAPTURE_AUDIO_OUTPUT",
    "android.permission.CAPTURE_VIDEO_OUTPUT",
    "android.permission.CHANGE_OVERLAY_PACKAGES",
    "android.permission.CLEAR_APP_CACHE",
    "android.permission.CONTROL_INCALL_EXPERIENCE",
    "android.permission.DELETE_PACKAGES",
    "android.permission.DUMP",
    "android.permission.FORCE_STOP_PACKAGES",
    "android.permission.GET_APP_OPS_STATS",
    "android.permission.GRANT_RUNTIME_PERMISSIONS",
    "android.permission.INSTALL_PACKAGES",
    "android.permission.INSTALL_SELF_UPDATES",
    "android.permission.INTERACT_ACROSS_USERS",
    "android.permission.MANAGE_APP_OPS_MODES",
    "android.permission.MANAGE_DEVICE_ADMINS",
    "android.permission.MANAGE_ROLE_HOLDERS",
    "android.permission.MANAGE_USB",
    "android.permission.MANAGE_USERS",
    "android.permission.MEDIA_CONTENT_CONTROL",
    "android.permission.MODIFY_DAY_NIGHT_MODE",
    "android.permission.MODIFY_PHONE_STATE",
    "android.permission.MOUNT_UNMOUNT_FILESYSTEMS",
    "android.permission.OBSERVE_ROLE_HOLDERS",
    "android.permission.OVERRIDE_WIFI_CONFIG",
    "android.permission.PACKAGE_USAGE_STATS",
    "android.permission.READ_FRAME_BUFFER",
    "android.permission.READ_LOGS",
    "android.permission.READ_PRECISE_PHONE_STATE",
    "android.permission.READ_PRIVILEGED_PHONE_STATE",
    "android.permission.REAL_GET_TASKS",
    "android.permission.REBOOT",
    "android.permission.RECOVERY",
    "android.permission.REVOKE_RUNTIME_PERMISSIONS",
    "android.permission.SCHEDULE_EXACT_ALARM",
    "android.permission.SEND_RESPOND_VIA_MESSAGE",
    "android.permission.SET_TIME",
    "android.permission.SET_TIME_ZONE",
    "android.permission.SHUTDOWN",
    "android.permission.START_ACTIVITIES_FROM_BACKGROUND",
    "android.permission.START_FOREGROUND_SERVICES_FROM_BACKGROUND",
    "android.permission.STATUS_BAR_SERVICE",
    "android.permission.TETHER_PRIVILEGED",
    "android.permission.UPDATE_APP_OPS_STATS",
    "android.permission.UPDATE_DEVICE_STATS",
    "android.permission.WRITE_APN_SETTINGS",
    "android.permission.WRITE_GSERVICES",
    "android.permission.WRITE_MEDIA_STORAGE",
    "android.permission.WRITE_SECURE_SETTINGS",
}

KNOWN_NON_PRIVILEGED_PERMISSIONS = {
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.ACCESS_NOTIFICATION_POLICY",
    "android.permission.CALL_PHONE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.INTERNET",
    "android.permission.MANAGE_OWN_CALLS",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.READ_CALL_LOG",
    "android.permission.READ_CONTACTS",
    "android.permission.READ_PHONE_NUMBERS",
    "android.permission.READ_PHONE_STATE",
    "android.permission.READ_SMS",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.RECEIVE_MMS",
    "android.permission.RECEIVE_SMS",
    "android.permission.RECEIVE_WAP_PUSH",
    "android.permission.RECORD_AUDIO",
    "android.permission.SEND_SMS",
    "android.permission.SYSTEM_ALERT_WINDOW",
    "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION",
    "android.permission.USE_BIOMETRIC",
    "android.permission.USE_EXACT_ALARM",
    "android.permission.USE_FULL_SCREEN_INTENT",
    "android.permission.VIBRATE",
    "android.permission.WAKE_LOCK",
    "android.permission.WRITE_CONTACTS",
    "android.permission.WRITE_SETTINGS",
}


def parse_named_soong_blocks(blueprint_text: str, module_type: str) -> dict[str, str]:
    blocks: dict[str, str] = {}
    pattern = rf"{re.escape(module_type)}\s*\{{(.*?)\n\}}"
    for match in re.finditer(pattern, blueprint_text, re.DOTALL):
        body = match.group(1)
        name_match = re.search(r'\bname\s*:\s*"([^"]+)"', body)
        if name_match:
            blocks[name_match.group(1)] = body
    return blocks


def parse_app_import_blocks(blueprint_text: str) -> dict[str, str]:
    return parse_named_soong_blocks(blueprint_text, "android_app_import")


def parse_soong_string_list(block_body: str, field_name: str) -> list[str]:
    match = re.search(rf"\b{re.escape(field_name)}\s*:\s*\[(.*?)\]", block_body, re.DOTALL)
    if not match:
        return []
    return re.findall(r'"([^"]+)"', match.group(1))


def load_framework_permission_levels() -> dict[str, int] | None:
    sdk_candidates: list[Path] = []
    for env_key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        value = os.environ.get(env_key)
        if value:
            sdk_candidates.append(Path(value).expanduser())
    sdk_candidates.extend([
        Path.home() / "Library" / "Android" / "sdk",
        Path("/opt/homebrew/share/android-commandlinetools"),
        Path("/usr/local/lib/android/sdk"),
    ])
    for sdk_root in sdk_candidates:
        jar = sdk_root / "platforms" / f"android-{TARGET_API_LEVEL}" / "android.jar"
        build_tools = sdk_root / "build-tools"
        if not jar.is_file() or not build_tools.is_dir():
            continue
        aapt2_candidates = sorted(build_tools.glob("*/aapt2"), reverse=True)
        if not aapt2_candidates:
            continue
        output = subprocess.check_output(
            [str(aapt2_candidates[0]), "dump", "xmltree", "--file", "AndroidManifest.xml", str(jar)],
            text=True,
        )
        levels: dict[str, int] = {}
        current: dict[str, object] | None = None
        for line in output.splitlines():
            if "E: permission (" in line:
                current = {}
            elif current is not None:
                name_match = re.search(
                    r'A: http://schemas\.android\.com/apk/res/android:name\(.*?\)=\"([^\"]+)\"',
                    line,
                )
                if name_match:
                    current["name"] = name_match.group(1)
                level_match = re.search(
                    r"A: http://schemas\.android\.com/apk/res/android:protectionLevel\(.*?\)=0x([0-9a-fA-F]+)",
                    line,
                )
                if level_match:
                    current["level"] = int(level_match.group(1), 16)
                if "name" in current and "level" in current:
                    levels[str(current["name"])] = int(current["level"])
                    current = None
        return levels
    return None


def parse_gradle_project_dirs(settings_path: Path) -> dict[str, Path]:
    text = settings_path.read_text()
    root_dir = settings_path.parent
    project_dirs: dict[str, Path] = {}
    for match in re.finditer(r"include\s*\((.*?)\)", text, re.DOTALL):
        for project_name in re.findall(r'"(:[^"]+)"', match.group(1)):
            rel = project_name.lstrip(":").replace(":", "/")
            project_dirs[project_name] = (root_dir / rel).resolve()
    for match in re.finditer(
        r'project\s*\(\s*"(:[^"]+)"\s*\)\s*\.projectDir\s*=\s*file\s*\(\s*"([^"]+)"\s*\)',
        text,
    ):
        project_dirs[match.group(1)] = (root_dir / match.group(2)).resolve()
    return project_dirs


def parse_runtime_project_deps(build_gradle_path: Path) -> list[str]:
    text = build_gradle_path.read_text()
    deps: list[str] = []
    for match in re.finditer(
        r'\b(?:implementation|api|runtimeOnly|releaseImplementation|debugImplementation)\s*\(\s*project\s*\(\s*"(:[^"]+)"\s*\)\s*\)',
        text,
    ):
        deps.append(match.group(1))
    return deps


def resolve_module_manifest(module_dir: Path) -> Path:
    build_file = module_dir / "build.gradle.kts"
    if build_file.is_file():
        match = re.search(r'manifest\.srcFile\s*\(\s*"([^"]+)"\s*\)', build_file.read_text())
        if match:
            return (module_dir / match.group(1)).resolve()
    return (module_dir / "src" / "main" / "AndroidManifest.xml").resolve()


def collect_transitive_uses_permissions(
    root_project: str,
    project_dirs: dict[str, Path],
) -> tuple[set[str], list[Path]]:
    visited: set[str] = set()
    stack = [root_project]
    requested: set[str] = set()
    removed: set[str] = set()
    manifests: list[Path] = []
    while stack:
        current = stack.pop()
        if current in visited:
            continue
        visited.add(current)
        module_dir = project_dirs[current]
        manifest_path = resolve_module_manifest(module_dir)
        manifests.append(manifest_path)
        root = ET.fromstring(manifest_path.read_text())
        for tag in ("uses-permission", "uses-permission-sdk-23"):
            for node in root.findall(tag):
                perm = node.attrib.get(ANDROID_NS + "name")
                if not perm:
                    continue
                if node.attrib.get(TOOLS_NS + "node") == "remove":
                    removed.add(perm)
                    continue
                max_sdk = node.attrib.get(ANDROID_NS + "maxSdkVersion")
                if max_sdk is not None and int(max_sdk) < TARGET_API_LEVEL:
                    continue
                requested.add(perm)
        build_file = module_dir / "build.gradle.kts"
        if build_file.is_file():
            for dep in parse_runtime_project_deps(build_file):
                if dep not in visited:
                    stack.append(dep)
    return requested - removed, manifests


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

    def test_privapp_permissions_blueprint_partition_matches_privileged_modules(self):
        bp = (ROOT / "Android.bp").read_text()
        etc_blocks = parse_named_soong_blocks(bp, "prebuilt_etc")
        self.assertIn("AlphaNativeSuitePrivappPermissions", etc_blocks)
        etc_body = etc_blocks["AlphaNativeSuitePrivappPermissions"]
        self.assertIn('src: "privapp-permissions-alpha-native-suite.xml"', etc_body)
        self.assertIn('sub_dir: "permissions"', etc_body)
        self.assertIn("filename_from_src: true", etc_body)
        self.assertIn("system_ext_specific: true", etc_body)
        self.assertNotIn("product_specific: true", etc_body)

        app_blocks = parse_app_import_blocks(bp)
        for name, spec in EXPECTED_MODULES.items():
            if spec["privileged"]:
                self.assertEqual(spec["partition"], "system_ext_specific")
                self.assertIn("system_ext_specific: true", app_blocks[name])
                self.assertNotIn("product_specific: true", app_blocks[name])

    def test_blueprint_overrides_and_application_ids_match_gradle(self):
        bp = (ROOT / "Android.bp").read_text()
        app_blocks = parse_app_import_blocks(bp)
        seen_overrides: set[str] = set()
        for name, spec in EXPECTED_MODULES.items():
            overrides = parse_soong_string_list(app_blocks[name], "overrides")
            self.assertEqual(overrides, spec["overrides"], f"{name} overrides mismatch")
            for item in overrides:
                self.assertNotIn(item, seen_overrides, f"duplicate override {item}")
                seen_overrides.add(item)

        settings_gradle = NATIVE_GRADLE_ROOT / "settings.gradle.kts"
        if not settings_gradle.exists():
            return
        project_dirs = parse_gradle_project_dirs(settings_gradle)
        for name, spec in EXPECTED_MODULES.items():
            build_file = project_dirs[spec["gradle_project"]] / "build.gradle.kts"
            self.assertTrue(build_file.is_file(), f"missing build.gradle.kts for {name}")
            match = re.search(r'applicationId\s*=\s*"([^"]+)"', build_file.read_text())
            self.assertIsNotNone(match, f"missing applicationId in {build_file}")
            self.assertEqual(match.group(1), spec["application_id"], f"{name} applicationId drift")

    def test_transitive_manifest_privapp_permissions_exact_bidirectional_parity(self):
        settings_gradle = NATIVE_GRADLE_ROOT / "settings.gradle.kts"
        if not settings_gradle.exists():
            return

        project_dirs = parse_gradle_project_dirs(settings_gradle)
        framework_levels = load_framework_permission_levels()

        xml_root = ET.fromstring((ROOT / "privapp-permissions-alpha-native-suite.xml").read_text())
        whitelisted_by_pkg: dict[str, set[str]] = {}
        for block in xml_root.findall("privapp-permissions"):
            pkg = block.attrib["package"]
            self.assertNotIn(pkg, whitelisted_by_pkg, f"duplicate privapp block for {pkg}")
            whitelisted_by_pkg[pkg] = {node.attrib["name"] for node in block.findall("permission")}

        privileged_pkgs = {
            spec["application_id"] for spec in EXPECTED_MODULES.values() if spec["privileged"]
        }
        self.assertEqual(set(whitelisted_by_pkg.keys()), privileged_pkgs)

        for name, spec in EXPECTED_MODULES.items():
            requested_perms, manifests = collect_transitive_uses_permissions(
                spec["gradle_project"],
                project_dirs,
            )
            self.assertGreater(len(manifests), 0, f"no manifests discovered for {name}")
            privileged_requested: set[str] = set()
            for perm in requested_perms:
                if not perm.startswith("android.permission."):
                    continue
                if framework_levels is not None and perm in framework_levels:
                    if framework_levels[perm] & PROTECTION_FLAG_PRIVILEGED:
                        privileged_requested.add(perm)
                elif perm in KNOWN_PRIVILEGED_PERMISSIONS:
                    privileged_requested.add(perm)
                elif perm in KNOWN_NON_PRIVILEGED_PERMISSIONS:
                    continue
                else:
                    self.fail(
                        f"unclassified android permission {perm} in {name}; "
                        f"verify protectionLevel and classify explicitly"
                    )

            if spec["privileged"]:
                self.assertEqual(
                    privileged_requested,
                    whitelisted_by_pkg[spec["application_id"]],
                    f"privapp-permissions parity mismatch for {name} ({spec['application_id']})",
                )
            else:
                self.assertEqual(
                    privileged_requested,
                    set(),
                    f"non-privileged native APK {name} requests privileged permissions: {privileged_requested}",
                )

            app_manifest = ET.fromstring((NATIVE_GRADLE_ROOT / spec["manifest_rel"]).read_text())
            app_node = app_manifest.find("application")
            self.assertIsNotNone(app_node, f"missing application node in {name}")
            services = app_node.findall("service")
            accessibility_nodes = [
                svc
                for svc in services
                if svc.attrib.get(ANDROID_NS + "name") == "ai.alphacompute.control.AlphaAccessibilityService"
            ]
            if name == "AlphaOsSettings":
                self.assertEqual(len(accessibility_nodes), 1)
                self.assertEqual(accessibility_nodes[0].attrib.get(TOOLS_NS + "node"), "remove")
            else:
                self.assertEqual(accessibility_nodes, [], f"unexpected AlphaAccessibilityService in {name}")

    def test_native_launcher_activities_and_partner_default_layout_parity(self):
        settings_gradle = NATIVE_GRADLE_ROOT / "settings.gradle.kts"
        if settings_gradle.exists():
            for name, spec in EXPECTED_MODULES.items():
                expected_activity = spec["launcher_activity"]
                if expected_activity is None:
                    continue
                manifest = ET.fromstring((NATIVE_GRADLE_ROOT / spec["manifest_rel"]).read_text())
                app_node = manifest.find("application")
                self.assertIsNotNone(app_node)
                matched = [
                    act
                    for act in app_node.findall("activity")
                    if act.attrib.get(ANDROID_NS + "name") == expected_activity
                ]
                self.assertEqual(len(matched), 1, f"{name} missing launcher activity {expected_activity}")
                activity = matched[0]
                self.assertEqual(activity.attrib.get(ANDROID_NS + "exported"), "true")
                has_main_launcher = any(
                    any(a.attrib.get(ANDROID_NS + "name") == "android.intent.action.MAIN" for a in flt.findall("action"))
                    and any(c.attrib.get(ANDROID_NS + "name") == "android.intent.category.LAUNCHER" for c in flt.findall("category"))
                    for flt in activity.findall("intent-filter")
                )
                self.assertTrue(has_main_launcher, f"{name} {expected_activity} missing MAIN/LAUNCHER filter")

        partner_dir = AOSP_ROOT / "launcher3" / "partner" / "res"
        config_root = ET.fromstring((partner_dir / "values" / "config.xml").read_text())
        grid_ints = {node.attrib["name"]: int(node.text.strip()) for node in config_root.findall("integer")}
        cols = grid_ints["grid_num_columns"]
        rows = grid_ints["grid_num_rows"]

        layout_root = ET.fromstring((partner_dir / "xml" / "partner_default_layout.xml").read_text())
        occupied: set[tuple[int, int, int]] = set()
        thin_favorites: dict[str, str] = {}
        for fav in layout_root.findall("favorite"):
            screen = int(fav.attrib["screen"])
            x = int(fav.attrib["x"])
            y = int(fav.attrib["y"])
            self.assertGreaterEqual(x, 0)
            self.assertLess(x, cols)
            self.assertGreaterEqual(y, 0)
            self.assertLess(y, rows)
            coord = (screen, x, y)
            self.assertNotIn(coord, occupied, f"duplicate partner layout coordinate {coord}")
            occupied.add(coord)
            thin_favorites[fav.attrib["packageName"]] = fav.attrib["className"]

        for spec in EXPECTED_MODULES.values():
            thin_pkg = spec["replaces_thin_package"]
            if thin_pkg is not None:
                self.assertEqual(
                    thin_favorites.get(thin_pkg),
                    "ai.alphacompute.thinapp.ThinAppActivity",
                    f"partner_default_layout.xml missing replaceable thin entry for {thin_pkg}",
                )
        self.assertNotIn((0, 2, 4), occupied, "partner_default_layout.xml slot (2, 4) must remain free for AlphaAssistant")

    def test_aosp_privileged_bridges_authorize_native_os_settings_with_least_privilege(self):
        bridge_bp = (AOSP_ROOT / "control-bridge" / "Android.bp").read_text()
        bridge_etc = parse_named_soong_blocks(bridge_bp, "prebuilt_etc")["AlphaControlBridgePrivappPermissions"]
        self.assertIn("system_ext_specific: true", bridge_etc)
        self.assertNotIn("product_specific: true", bridge_etc)
        bridge_manifest = ET.fromstring((AOSP_ROOT / "control-bridge" / "AndroidManifest.xml").read_text())
        bridge_queries = {
            node.attrib[ANDROID_NS + "name"]
            for node in bridge_manifest.find("queries").findall("package")
        }
        self.assertIn("ai.alphacompute.os.settings", bridge_queries)

        play_bp = (AOSP_ROOT / "sandboxed-play" / "Android.bp").read_text()
        play_etc = parse_named_soong_blocks(play_bp, "prebuilt_etc")["AlphaPlayInstallerPrivappPermissions"]
        self.assertIn("product_specific: true", play_etc)
        self.assertNotIn("system_ext_specific: true", play_etc)
        play_manifest = ET.fromstring(
            (AOSP_ROOT / "sandboxed-play" / "installer" / "AndroidManifest.xml").read_text()
        )
        play_queries = {
            node.attrib[ANDROID_NS + "name"]
            for node in play_manifest.find("queries").findall("package")
        }
        self.assertIn("ai.alphacompute.os.settings", play_queries)


if __name__ == "__main__":
    unittest.main()
