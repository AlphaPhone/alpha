from pathlib import Path
import hashlib
import json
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
PROTECTION_MASK_BASE = 0x0f
PROTECTION_DANGEROUS = 0x01
PROTECTION_FLAG_PRIVILEGED = 0x10
PROTECTION_FLAG_APPOP = 0x40

OWNERS_CHOICE_PERMISSIONS = {
    "android.permission.REQUEST_INSTALL_PACKAGES",
}

VISUAL_MEDIA_PERMISSIONS = {
    "android.permission.READ_MEDIA_IMAGES",
    "android.permission.READ_MEDIA_VIDEO",
}
VISUAL_USER_SELECTED_PERMISSION = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"

KNOWN_DANGEROUS_PERMISSIONS = {
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_MEDIA_LOCATION",
    "android.permission.ANSWER_PHONE_CALLS",
    "android.permission.CALL_PHONE",
    "android.permission.CAMERA",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.READ_CALENDAR",
    "android.permission.READ_CALL_LOG",
    "android.permission.READ_CONTACTS",
    "android.permission.READ_MEDIA_AUDIO",
    "android.permission.READ_MEDIA_IMAGES",
    "android.permission.READ_MEDIA_VIDEO",
    "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
    "android.permission.READ_PHONE_NUMBERS",
    "android.permission.READ_PHONE_STATE",
    "android.permission.READ_SMS",
    "android.permission.RECEIVE_MMS",
    "android.permission.RECEIVE_SMS",
    "android.permission.RECEIVE_WAP_PUSH",
    "android.permission.RECORD_AUDIO",
    "android.permission.SEND_SMS",
    "android.permission.WRITE_CALENDAR",
    "android.permission.WRITE_CALL_LOG",
    "android.permission.WRITE_CONTACTS",
    "com.android.voicemail.permission.ADD_VOICEMAIL",
}

KNOWN_SPECIAL_APPOP_PERMISSIONS = {
    "android.permission.MANAGE_EXTERNAL_STORAGE",
    "android.permission.SCHEDULE_EXACT_ALARM",
    "android.permission.SYSTEM_ALERT_WINDOW",
    "android.permission.USE_FULL_SCREEN_INTENT",
    "android.permission.WRITE_SETTINGS",
}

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
        "launcher_class": "ai.alphacompute.os.settings.AlphaSettingsHubActivity",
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
        "launcher_class": None,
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
        "launcher_activity": None,
        "launcher_class": None,
        "replaces_thin_package": None,
    },
    "AlphaNativePhone": {
        "apk": "apks/AlphaNativePhone.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["Dialer"],
        "application_id": "ai.alphacompute.native.phone",
        "gradle_project": ":alpha-apps:phone",
        "manifest_rel": "alpha-apps/phone/src/main/AndroidManifest.xml",
        "launcher_activity": ".PhoneActivity",
        "launcher_class": "ai.alphacompute.nativeapp.phone.PhoneActivity",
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
        "launcher_class": "ai.alphacompute.nativeapp.messages.MessagesActivity",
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
        "launcher_class": "ai.alphacompute.nativeapp.notes.NotesActivity",
        "replaces_thin_package": "ai.alphacompute.notes",
    },
    "AlphaContacts": {
        "apk": "apks/AlphaContacts.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["Contacts"],
        "application_id": "ai.alphacompute.native.contacts",
        "gradle_project": ":alpha-apps:contacts",
        "manifest_rel": "alpha-apps/contacts/src/main/AndroidManifest.xml",
        "launcher_activity": ".ContactsActivity",
        "launcher_class": "ai.alphacompute.nativeapp.contacts.ContactsActivity",
        "replaces_thin_package": "ai.alphacompute.contacts",
    },
    "AlphaBrowser": {
        "apk": "apks/AlphaBrowser.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["Browser2"],
        "application_id": "ai.alphacompute.native.browser",
        "gradle_project": ":alpha-apps:browser",
        "manifest_rel": "alpha-apps/browser/src/main/AndroidManifest.xml",
        "launcher_activity": ".BrowserActivity",
        "launcher_class": "ai.alphacompute.nativeapp.browser.BrowserActivity",
        "replaces_thin_package": "ai.alphacompute.browser",
    },
    "AlphaInbox": {
        "apk": "apks/AlphaInbox.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.inbox",
        "gradle_project": ":alpha-apps:inbox",
        "manifest_rel": "alpha-apps/inbox/src/main/AndroidManifest.xml",
        "launcher_activity": ".InboxActivity",
        "launcher_class": "ai.alphacompute.nativeapp.inbox.InboxActivity",
        "replaces_thin_package": "ai.alphacompute.inbox",
    },
    "AlphaTelegram": {
        "apk": "apks/AlphaTelegram.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.telegram",
        "gradle_project": ":alpha-apps:telegram",
        "manifest_rel": "alpha-apps/telegram/src/main/AndroidManifest.xml",
        "launcher_activity": ".TelegramActivity",
        "launcher_class": "ai.alphacompute.nativeapp.telegram.TelegramActivity",
        "replaces_thin_package": "ai.alphacompute.telegram",
    },
    "AlphaSlack": {
        "apk": "apks/AlphaSlack.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.slack",
        "gradle_project": ":alpha-apps:slack",
        "manifest_rel": "alpha-apps/slack/src/main/AndroidManifest.xml",
        "launcher_activity": ".SlackActivity",
        "launcher_class": "ai.alphacompute.nativeapp.slack.SlackActivity",
        "replaces_thin_package": "ai.alphacompute.slack",
    },
    "AlphaSignal": {
        "apk": "apks/AlphaSignal.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.signal",
        "gradle_project": ":alpha-apps:signal",
        "manifest_rel": "alpha-apps/signal/src/main/AndroidManifest.xml",
        "launcher_activity": ".SignalActivity",
        "launcher_class": "ai.alphacompute.nativeapp.signal.SignalActivity",
        "replaces_thin_package": None,
    },
    "AlphaCalendar": {
        "apk": "apks/AlphaCalendar.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["Calendar"],
        "application_id": "ai.alphacompute.native.calendar",
        "gradle_project": ":alpha-apps:calendar",
        "manifest_rel": "alpha-apps/calendar/src/main/AndroidManifest.xml",
        "launcher_activity": ".CalendarActivity",
        "launcher_class": "ai.alphacompute.nativeapp.calendar.CalendarActivity",
        "replaces_thin_package": "ai.alphacompute.calendar",
    },
    "AlphaClock": {
        "apk": "apks/AlphaClock.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["DeskClock"],
        "application_id": "ai.alphacompute.native.clock",
        "gradle_project": ":alpha-apps:clock",
        "manifest_rel": "alpha-apps/clock/src/main/AndroidManifest.xml",
        "launcher_activity": ".ClockActivity",
        "launcher_class": "ai.alphacompute.nativeapp.clock.ClockActivity",
        "replaces_thin_package": "ai.alphacompute.clock",
    },
    "AlphaReminders": {
        "apk": "apks/AlphaReminders.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.reminders",
        "gradle_project": ":alpha-apps:reminders",
        "manifest_rel": "alpha-apps/reminders/src/main/AndroidManifest.xml",
        "launcher_activity": ".RemindersActivity",
        "launcher_class": "ai.alphacompute.nativeapp.reminders.RemindersActivity",
        "replaces_thin_package": "ai.alphacompute.reminders",
    },
    "AlphaCamera": {
        "apk": "apks/AlphaCamera.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["Camera2"],
        "application_id": "ai.alphacompute.native.camera",
        "gradle_project": ":alpha-apps:camera",
        "manifest_rel": "alpha-apps/camera/src/main/AndroidManifest.xml",
        "launcher_activity": ".CameraActivity",
        "launcher_class": "ai.alphacompute.nativeapp.camera.CameraActivity",
        "replaces_thin_package": "ai.alphacompute.camera",
    },
    "AlphaPhotos": {
        "apk": "apks/AlphaPhotos.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": ["Gallery2"],
        "application_id": "ai.alphacompute.native.photos",
        "gradle_project": ":alpha-apps:photos",
        "manifest_rel": "alpha-apps/photos/src/main/AndroidManifest.xml",
        "launcher_activity": ".PhotosActivity",
        "launcher_class": "ai.alphacompute.nativeapp.photos.PhotosActivity",
        "replaces_thin_package": "ai.alphacompute.photos",
    },
    "AlphaMaps": {
        "apk": "apks/AlphaMaps.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.maps",
        "gradle_project": ":alpha-apps:maps",
        "manifest_rel": "alpha-apps/maps/src/main/AndroidManifest.xml",
        "launcher_activity": ".MapsActivity",
        "launcher_class": "ai.alphacompute.nativeapp.maps.MapsActivity",
        "replaces_thin_package": "ai.alphacompute.maps",
    },
    "AlphaFiles": {
        "apk": "apks/AlphaFiles.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.files",
        "gradle_project": ":alpha-apps:files",
        "manifest_rel": "alpha-apps/files/src/main/AndroidManifest.xml",
        "launcher_activity": ".FilesActivity",
        "launcher_class": "ai.alphacompute.nativeapp.files.FilesActivity",
        "replaces_thin_package": "ai.alphacompute.files",
    },
    "AlphaWorkflows": {
        "apk": "apks/AlphaWorkflows.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.workflows",
        "gradle_project": ":alpha-apps:workflows",
        "manifest_rel": "alpha-apps/workflows/src/main/AndroidManifest.xml",
        "launcher_activity": ".WorkflowsActivity",
        "launcher_class": "ai.alphacompute.nativeapp.workflows.WorkflowsActivity",
        "replaces_thin_package": "ai.alphacompute.workflows",
    },
    "AlphaWallet": {
        "apk": "apks/AlphaWallet.apk",
        "partition": "product_specific",
        "privileged": False,
        "overrides": [],
        "application_id": "ai.alphacompute.native.wallet",
        "gradle_project": ":alpha-apps:wallet",
        "manifest_rel": "alpha-apps/wallet/src/main/AndroidManifest.xml",
        "launcher_activity": ".WalletActivity",
        "launcher_class": "ai.alphacompute.nativeapp.wallet.WalletActivity",
        "replaces_thin_package": "ai.alphacompute.wallet",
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
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.ACCESS_MEDIA_LOCATION",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.ACCESS_NOTIFICATION_POLICY",
    "android.permission.ACCESS_WIFI_STATE",
    "android.permission.ANSWER_PHONE_CALLS",
    "android.permission.CALL_PHONE",
    "android.permission.CAMERA",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.FOREGROUND_SERVICE_LOCATION",
    "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK",
    "android.permission.FOREGROUND_SERVICE_MICROPHONE",
    "android.permission.HIDE_OVERLAY_WINDOWS",
    "android.permission.INTERNET",
    "android.permission.LAUNCH_CAPTURE_CONTENT_ACTIVITY_FOR_NOTE",
    "android.permission.MANAGE_EXTERNAL_STORAGE",
    "android.permission.MANAGE_OWN_CALLS",
    "android.permission.POST_NOTIFICATIONS",
    "android.permission.READ_CALENDAR",
    "android.permission.READ_CALL_LOG",
    "android.permission.READ_CONTACTS",
    "android.permission.READ_EXTERNAL_STORAGE",
    "android.permission.READ_MEDIA_AUDIO",
    "android.permission.READ_MEDIA_IMAGES",
    "android.permission.READ_MEDIA_VIDEO",
    "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
    "android.permission.READ_PHONE_NUMBERS",
    "android.permission.READ_PHONE_STATE",
    "android.permission.READ_SMS",
    "android.permission.RECEIVE_BOOT_COMPLETED",
    "android.permission.RECEIVE_MMS",
    "android.permission.RECEIVE_SMS",
    "android.permission.RECEIVE_WAP_PUSH",
    "android.permission.RECORD_AUDIO",
    "android.permission.REQUEST_DELETE_PACKAGES",
    "android.permission.SCHEDULE_EXACT_ALARM",
    "android.permission.SEND_SMS",
    "android.permission.SYSTEM_ALERT_WINDOW",
    "android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION",
    "android.permission.USE_BIOMETRIC",
    "android.permission.USE_EXACT_ALARM",
    "android.permission.USE_FULL_SCREEN_INTENT",
    "android.permission.VIBRATE",
    "android.permission.WAKE_LOCK",
    "android.permission.WRITE_CALENDAR",
    "android.permission.WRITE_CALL_LOG",
    "android.permission.WRITE_CONTACTS",
    "android.permission.WRITE_EXTERNAL_STORAGE",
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


def parse_ts_string_record(source_text: str, const_name: str) -> dict[str, str]:
    pattern = rf"const\s+{re.escape(const_name)}\b[^=]*=\s*\{{(.*?)\}};"
    match = re.search(pattern, source_text, re.DOTALL)
    if not match:
        return {}
    return dict(re.findall(r'([A-Z0-9_]+)\s*:\s*"([^"]+)"', match.group(1)))


def intent_filter_matches(
    flt: ET.Element,
    required_actions: set[str],
    required_categories: set[str] | None = None,
    required_schemes: set[str] | None = None,
    required_mime_types: set[str] | None = None,
    forbid_data: bool = False,
) -> bool:
    actions = {a.attrib.get(ANDROID_NS + "name") for a in flt.findall("action")}
    if not required_actions.issubset(actions):
        return False
    categories = {c.attrib.get(ANDROID_NS + "name") for c in flt.findall("category")}
    if required_categories and not required_categories.issubset(categories):
        return False
    data_nodes = flt.findall("data")
    if forbid_data and data_nodes:
        return False
    if required_schemes:
        schemes = {d.attrib.get(ANDROID_NS + "scheme") for d in data_nodes}
        if not required_schemes.issubset(schemes):
            return False
    if required_mime_types:
        mimes = {d.attrib.get(ANDROID_NS + "mimeType") for d in data_nodes}
        if not required_mime_types.issubset(mimes):
            return False
    return True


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
    def test_blueprint_defines_all_native_modules_with_correct_partitions(self):
        bp = (ROOT / "Android.bp").read_text()
        self.assertIn('default_applicable_licenses: ["Android-Apache-2.0"]', bp)
        self.assertIn('name: "AlphaNativeSuitePrivappPermissions"', bp)
        self.assertIn('src: "privapp-permissions-alpha-native-suite.xml"', bp)
        self.assertIn('name: "AlphaNativeSuiteDefaultPermissions"', bp)
        self.assertIn('src: "default-permissions-alpha-native-suite.xml"', bp)

        blocks = parse_app_import_blocks(bp)
        self.assertEqual(len(EXPECTED_MODULES), 21)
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

    def test_makefile_registers_all_native_apks_and_permissions(self):
        mk = (ROOT / "native-suite.mk").read_text()
        for module_name in list(EXPECTED_MODULES.keys()) + [
            "AlphaNativeSuitePrivappPermissions",
            "AlphaNativeSuiteDefaultPermissions",
        ]:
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
        self.assertEqual(
            [(block.get("package"), item.get("class"), item.get("enabled"))
             for block in root.findall("component-override") for item in block.findall("component")],
            [("com.android.documentsui", "com.android.documentsui.LauncherActivity", "false")],
        )
        blocks = root.findall("privapp-permissions")
        packages = {node.attrib["package"] for node in blocks}
        self.assertEqual(
            packages,
            {"ai.alphacompute.os.settings", "ai.alphacompute.os.overlay"},
        )
        for node in blocks:
            granted = {perm.attrib["name"] for perm in node.findall("permission")}
            self.assertIn("android.permission.START_ACTIVITIES_FROM_BACKGROUND", granted, node.attrib["package"])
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

    def test_readme_documents_all_native_modules_and_cli_flag(self):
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

        webview_rendering_host_allowlist = {
            (
                NATIVE_GRADLE_ROOT
                / "alpha-apps"
                / "browser"
                / "src"
                / "main"
                / "java"
                / "ai"
                / "alphacompute"
                / "nativeapp"
                / "browser"
                / "BrowserWebViewHost.kt"
            ).resolve(),
        }
        for kt_file in NATIVE_GRADLE_ROOT.rglob("*.kt"):
            normalized = kt_file.as_posix()
            if "/build/" in normalized or "/test/" in normalized:
                continue
            src = kt_file.read_text()
            if kt_file.resolve() not in webview_rendering_host_allowlist:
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
                privileged = perm in KNOWN_PRIVILEGED_PERMISSIONS
                self.assertNotEqual(
                    privileged, perm in KNOWN_NON_PRIVILEGED_PERMISSIONS,
                    f"{name} must classify {perm} exactly once for hosts without the SDK",
                )
                if framework_levels is not None and perm in framework_levels:
                    level = framework_levels[perm]
                    self.assertEqual(
                        privileged,
                        bool(level & PROTECTION_FLAG_PRIVILEGED and not level & PROTECTION_FLAG_APPOP),
                        f"{name} fallback classification for {perm} disagrees with API {TARGET_API_LEVEL}",
                    )
                if privileged:
                    privileged_requested.add(perm)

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
                manifest = ET.fromstring((NATIVE_GRADLE_ROOT / spec["manifest_rel"]).read_text())
                app_node = manifest.find("application")
                self.assertIsNotNone(app_node)
                if expected_activity is None:
                    entry, action = {
                        "AlphaAssistant": (".AssistantActivity", "ai.alphacompute.native.assistant.OPEN"),
                        "AlphaOverlay": (".AlphaAssistSheetActivity", "ai.alphacompute.os.overlay.ASK_ALPHA"),
                    }[name]
                    self.assertFalse(any(c.get(ANDROID_NS + "name") == "android.intent.category.LAUNCHER"
                                         for c in app_node.iter("category")), name)
                    activity = next(act for act in app_node.findall("activity")
                                    if act.get(ANDROID_NS + "name") == entry)
                    self.assertEqual(activity.get(ANDROID_NS + "exported"), "true")
                    routes = {(a.get(ANDROID_NS + "name"), c.get(ANDROID_NS + "name"))
                              for f in activity.findall("intent-filter")
                              for a in f.findall("action") for c in f.findall("category")}
                    self.assertIn(("android.intent.action.MAIN", "android.intent.category.INFO"), routes)
                    self.assertIn((action, "android.intent.category.DEFAULT"), routes)
                    self.assertIn(("android.intent.action.SEND", "android.intent.category.DEFAULT"), routes)
                    continue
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
        occupied_desktop: set[tuple[int, int, int]] = set()
        occupied_hotseat: dict[int, str] = {}
        pinned_favorites: dict[str, str] = {}
        widgets: dict[str, tuple[int, int, int, int, int]] = {}

        for widget in layout_root.findall("appwidget"):
            screen = int(widget.attrib["screen"])
            x = int(widget.attrib["x"])
            y = int(widget.attrib["y"])
            span_x = int(widget.attrib["spanX"])
            span_y = int(widget.attrib["spanY"])
            self.assertGreaterEqual(screen, 0)
            self.assertGreaterEqual(x, 0)
            self.assertGreaterEqual(y, 0)
            self.assertGreater(span_x, 0)
            self.assertGreater(span_y, 0)
            self.assertLessEqual(x + span_x, cols)
            self.assertLessEqual(y + span_y, rows)
            for dx in range(span_x):
                for dy in range(span_y):
                    coord = (screen, x + dx, y + dy)
                    self.assertNotIn(coord, occupied_desktop, f"overlapping widget coordinate {coord}")
                    occupied_desktop.add(coord)
            widgets[widget.attrib["className"]] = (screen, x, y, span_x, span_y)

        for fav in layout_root.findall("favorite"):
            container = int(fav.attrib.get("container", "-100"))
            screen = int(fav.attrib["screen"])
            x = int(fav.attrib["x"])
            y = int(fav.attrib["y"])
            pkg = fav.attrib["packageName"]
            cls = fav.attrib["className"]
            self.assertNotEqual(cls, "ai.alphacompute.thinapp.ThinAppActivity")
            if container == -101:
                self.assertGreaterEqual(screen, 0)
                self.assertLess(screen, cols)
                self.assertEqual(x, screen)
                self.assertEqual(y, 0)
                self.assertNotIn(screen, occupied_hotseat, f"duplicate hotseat slot {screen}")
                occupied_hotseat[screen] = pkg
            else:
                self.assertEqual(container, -100)
                self.assertGreaterEqual(screen, 0)
                self.assertGreaterEqual(x, 0)
                self.assertLess(x, cols)
                self.assertGreaterEqual(y, 0)
                self.assertLess(y, rows)
                coord = (screen, x, y)
                self.assertNotIn(coord, occupied_desktop, f"duplicate partner layout coordinate {coord}")
                occupied_desktop.add(coord)
            pinned_favorites[pkg] = cls

        expected_native_classes = {
            spec["application_id"]: spec["launcher_class"]
            for spec in EXPECTED_MODULES.values()
            if spec["launcher_class"] is not None
        }
        for pkg, cls in pinned_favorites.items():
            self.assertEqual(
                cls,
                expected_native_classes.get(pkg),
                f"partner_default_layout.xml activity mismatch for {pkg}",
            )
        self.assertEqual(
            set(pinned_favorites.keys()),
            set(expected_native_classes.keys()),
        )
        self.assertEqual(rows, 5)
        self.assertEqual(cols, 5)
        self.assertEqual(
            occupied_hotseat,
            {
                0: "ai.alphacompute.native.phone",
                1: "ai.alphacompute.native.messages",
                2: "ai.alphacompute.native.browser",
                3: "ai.alphacompute.native.signal",
                4: "ai.alphacompute.native.camera",
            },
        )
        self.assertEqual(
            widgets["ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider"],
            (0, 0, 0, 5, 1),
        )
        self.assertEqual({screen for screen, _, _ in occupied_desktop}, {0, 1})
        for screen in (0, 1):
            for col in range(cols):
                self.assertNotIn((screen, col, 4), occupied_desktop, f"page {screen} row 4 col {col} must stay clear above hotseat")
        self.assertEqual(
            set(widgets.keys()),
            {
                "ai.alphacompute.alphaphone.widget.AlphaDayWidgetProvider",
                "ai.alphacompute.alphaphone.widget.AlphaClockWidgetProvider",
                "ai.alphacompute.alphaphone.widget.AlphaCommsWidgetProvider",
                "ai.alphacompute.alphaphone.widget.AlphaMailWidgetProvider",
            },
        )

        overlay_config = ET.fromstring(
            (AOSP_ROOT / "launcher3" / "overlay" / "res" / "values" / "config.xml").read_text()
        )
        overlay_bools = {node.attrib["name"]: (node.text or "").strip() for node in overlay_config.findall("bool")}
        self.assertEqual(overlay_bools.get("config_alpha_qsb_ask_bar"), "false")
        filtered_items = [
            (item.text or "").strip()
            for array in overlay_config.findall("string-array")
            if array.attrib.get("name") == "filtered_components"
            for item in array.findall("item")
        ]
        self.assertIn("ai.alphacompute.os.overlay/ai.alphacompute.os.overlay.AlphaAssistSheetActivity", filtered_items)
        self.assertIn("ai.alphacompute.native.assistant/ai.alphacompute.nativeapp.assistant.AssistantActivity", filtered_items)
        self.assertTrue(set(expected_native_classes).isdisjoint(item.split("/")[0] for item in filtered_items))

        for patch_name, target in (
            ("disable-discovery-bounce", "src/com/android/launcher3/allapps/DiscoveryBounce.java"),
            ("partner-hotseat-columns", "src/com/android/launcher3/InvariantDeviceProfile.java"),
        ):
            patch_dir = AOSP_ROOT / "launcher3" / "patches" / patch_name
            patch_manifest = json.loads((patch_dir / "manifest.json").read_text())
            self.assertEqual(patch_manifest["schema"], 1)
            self.assertEqual(patch_manifest["project"], "packages/apps/Launcher3")
            patch_bytes = (patch_dir / patch_manifest["patch"]).read_bytes()
            self.assertEqual(hashlib.sha256(patch_bytes).hexdigest(), patch_manifest["patchSha256"])
            self.assertEqual([row["path"] for row in patch_manifest["files"]], [target])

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

    def test_role_manager_eligibility_manifest_parity(self):
        aosp_ts = (APP_ROOT / "scripts" / "aosp.ts").read_text()
        default_roles = parse_ts_string_record(aosp_ts, "ALPHA_NEXT_DEFAULT_ROLES")
        native_roles = parse_ts_string_record(aosp_ts, "ALPHA_NEXT_NATIVE_DEFAULT_ROLES")
        self.assertEqual(default_roles, {"BROWSER": "ai.alphacompute.browser", "NOTES": "ai.alphacompute.notes"})
        self.assertEqual(
            native_roles,
            {
                "BROWSER": "ai.alphacompute.native.browser",
                "NOTES": "ai.alphacompute.native.notes",
                "SYSTEM_GALLERY": "ai.alphacompute.native.photos",
            },
        )

        suite_registry = json.loads((APP_ROOT / "android" / "suite" / "apps.json").read_text())
        suite_by_pkg = {entry["applicationId"]: entry for entry in suite_registry["apps"]}

        browser_entry = suite_by_pkg[default_roles["BROWSER"]]
        self.assertIn("ROLE_BROWSER", browser_entry["defaultRoles"])
        browser_filters = browser_entry["intentFilters"]
        for scheme in ("http", "https"):
            self.assertTrue(
                any(
                    f.get("action") == "android.intent.action.VIEW"
                    and f.get("category") == "android.intent.category.DEFAULT"
                    and f.get("browsable") is True
                    and f.get("scheme") == scheme
                    and "host" not in f
                    and "path" not in f
                    for f in browser_filters
                ),
                f"ROLE_BROWSER missing unrestricted {scheme} VIEW/BROWSABLE filter",
            )

        thin_notes_entry = suite_by_pkg[default_roles["NOTES"]]
        self.assertIn("ROLE_NOTES", thin_notes_entry["defaultRoles"])
        self.assertTrue(
            any(
                f.get("action") == "android.intent.action.CREATE_NOTE"
                and f.get("category") == "android.intent.category.DEFAULT"
                for f in thin_notes_entry["intentFilters"]
            ),
            "thin ROLE_NOTES missing CREATE_NOTE/DEFAULT filter",
        )

        branding_config = ET.fromstring(
            (AOSP_ROOT / "branding" / "overlay" / "frameworks" / "base" / "core" / "res" / "res" / "values" / "config.xml").read_text()
        )
        branding_strings = {node.attrib["name"]: (node.text or "").strip() for node in branding_config.findall("string")}
        self.assertEqual(branding_strings.get("config_defaultAssistant"), "ai.alphacompute.alphaphone")

        core_manifest = ET.fromstring((APP_ROOT / "android" / "app" / "manifests" / "main" / "AndroidManifest.xml").read_text())
        core_app = core_manifest.find("application")
        self.assertIsNotNone(core_app)
        core_services = {svc.attrib.get(ANDROID_NS + "name"): svc for svc in core_app.findall("service")}
        vis = core_services.get(".overlay.AlphaVoiceInteractionService")
        self.assertIsNotNone(vis)
        self.assertEqual(vis.attrib.get(ANDROID_NS + "exported"), "true")
        self.assertEqual(vis.attrib.get(ANDROID_NS + "permission"), "android.permission.BIND_VOICE_INTERACTION")
        self.assertTrue(
            any(
                intent_filter_matches(flt, {"android.service.voice.VoiceInteractionService"})
                for flt in vis.findall("intent-filter")
            )
        )
        vis_meta = {m.attrib.get(ANDROID_NS + "name"): m.attrib.get(ANDROID_NS + "resource") for m in vis.findall("meta-data")}
        self.assertEqual(vis_meta.get("android.voice_interaction"), "@xml/alpha_voice_interaction_service")

        vis_xml = ET.fromstring(
            (APP_ROOT / "android" / "app" / "src" / "main" / "res" / "xml" / "alpha_voice_interaction_service.xml").read_text()
        )
        self.assertEqual(vis_xml.attrib.get(ANDROID_NS + "supportsAssist"), "true")
        session_cls = vis_xml.attrib.get(ANDROID_NS + "sessionService", "")
        recog_cls = vis_xml.attrib.get(ANDROID_NS + "recognitionService", "")
        session_rel = session_cls.removeprefix("ai.alphacompute.alphaphone")
        recog_rel = recog_cls.removeprefix("ai.alphacompute.alphaphone")
        self.assertIn(session_rel, core_services)
        self.assertEqual(core_services[session_rel].attrib.get(ANDROID_NS + "exported"), "true")
        self.assertEqual(core_services[session_rel].attrib.get(ANDROID_NS + "permission"), "android.permission.BIND_VOICE_INTERACTION")
        self.assertIn(recog_rel, core_services)
        self.assertEqual(core_services[recog_rel].attrib.get(ANDROID_NS + "exported"), "true")
        self.assertTrue(
            any(
                intent_filter_matches(flt, {"android.speech.RecognitionService"})
                for flt in core_services[recog_rel].findall("intent-filter")
            )
        )

        settings_gradle = NATIVE_GRADLE_ROOT / "settings.gradle.kts"
        if not settings_gradle.exists():
            return

        browser_manifest = ET.fromstring((NATIVE_GRADLE_ROOT / EXPECTED_MODULES["AlphaBrowser"]["manifest_rel"]).read_text())
        browser_app = browser_manifest.find("application")
        self.assertIsNotNone(browser_app)
        for scheme in ("http", "https"):
            self.assertTrue(
                any(
                    act.attrib.get(ANDROID_NS + "exported") == "true"
                    and any(
                        intent_filter_matches(
                            flt,
                            {"android.intent.action.VIEW"},
                            {"android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"},
                            required_schemes={scheme},
                        )
                        and all(
                            ANDROID_NS + "host" not in d.attrib and ANDROID_NS + "path" not in d.attrib
                            for d in flt.findall("data")
                            if d.attrib.get(ANDROID_NS + "scheme") == scheme
                        )
                        for flt in act.findall("intent-filter")
                    )
                    for act in browser_app.findall("activity")
                ),
                f"AlphaBrowser missing unrestricted {scheme} VIEW/DEFAULT/BROWSABLE filter for ROLE_BROWSER",
            )

        notes_manifest = ET.fromstring((NATIVE_GRADLE_ROOT / EXPECTED_MODULES["AlphaNotes"]["manifest_rel"]).read_text())
        notes_perms = {p.attrib.get(ANDROID_NS + "name") for p in notes_manifest.findall("uses-permission")}
        self.assertIn("android.permission.LAUNCH_CAPTURE_CONTENT_ACTIVITY_FOR_NOTE", notes_perms)
        notes_app = notes_manifest.find("application")
        self.assertIsNotNone(notes_app)
        self.assertTrue(
            any(
                act.attrib.get(ANDROID_NS + "exported") == "true"
                and act.attrib.get(ANDROID_NS + "showWhenLocked") == "true"
                and act.attrib.get(ANDROID_NS + "turnScreenOn") == "true"
                and any(
                    intent_filter_matches(
                        flt,
                        {"android.intent.action.CREATE_NOTE"},
                        {"android.intent.category.DEFAULT"},
                    )
                    for flt in act.findall("intent-filter")
                )
                for act in notes_app.findall("activity")
            ),
            "AlphaNotes missing exported showWhenLocked/turnScreenOn CREATE_NOTE/DEFAULT activity for ROLE_NOTES",
        )

        for activity in notes_app.findall("activity"):
            if activity.attrib.get(ANDROID_NS + "showWhenLocked") == "true":
                self.assertEqual(
                    {action.attrib[ANDROID_NS + "name"] for action in activity.findall("intent-filter/action")},
                    {"android.intent.action.CREATE_NOTE"},
                    "Only quick note creation may appear over the keyguard",
                )
                self.assertNotEqual(activity.attrib[ANDROID_NS + "name"].split(".")[-1], "NotesActivity")

        phone_manifest = ET.fromstring((NATIVE_GRADLE_ROOT / EXPECTED_MODULES["AlphaNativePhone"]["manifest_rel"]).read_text())
        phone_perms = {p.attrib.get(ANDROID_NS + "name") for p in phone_manifest.findall("uses-permission")}
        self.assertTrue(
            {
                "android.permission.READ_PHONE_STATE",
                "android.permission.WRITE_CALL_LOG",
                "android.permission.ANSWER_PHONE_CALLS",
                "com.android.voicemail.permission.READ_VOICEMAIL",
                "com.android.voicemail.permission.WRITE_VOICEMAIL",
                "android.permission.POST_NOTIFICATIONS",
            }.issubset(phone_perms),
            f"AlphaNativePhone missing Dialer permissions: {phone_perms}",
        )
        photos_manifest = ET.fromstring((NATIVE_GRADLE_ROOT / EXPECTED_MODULES["AlphaPhotos"]["manifest_rel"]).read_text())
        photos_perms = {p.attrib.get(ANDROID_NS + "name") for p in photos_manifest.findall("uses-permission")}
        self.assertIn("android.permission.ACCESS_MEDIA_LOCATION", photos_perms)
        phone_app = phone_manifest.find("application")
        self.assertIsNotNone(phone_app)
        exported_phone_acts = [a for a in phone_app.findall("activity") if a.attrib.get(ANDROID_NS + "exported") == "true"]
        self.assertTrue(
            any(
                intent_filter_matches(
                    flt,
                    {"android.intent.action.DIAL"},
                    {"android.intent.category.DEFAULT"},
                    forbid_data=True,
                )
                for act in exported_phone_acts
                for flt in act.findall("intent-filter")
            ),
            "AlphaNativePhone missing bare DIAL/DEFAULT filter for ROLE_DIALER",
        )
        self.assertTrue(
            any(
                intent_filter_matches(
                    flt,
                    {"android.intent.action.DIAL"},
                    {"android.intent.category.DEFAULT"},
                    required_schemes={"tel"},
                )
                for act in exported_phone_acts
                for flt in act.findall("intent-filter")
            ),
            "AlphaNativePhone missing tel: DIAL/DEFAULT filter for ROLE_DIALER",
        )
        incall_services = [
            svc
            for svc in phone_app.findall("service")
            if svc.attrib.get(ANDROID_NS + "exported") == "true"
            and svc.attrib.get(ANDROID_NS + "permission") == "android.permission.BIND_INCALL_SERVICE"
            and any(intent_filter_matches(flt, {"android.telecom.InCallService"}) for flt in svc.findall("intent-filter"))
        ]
        self.assertEqual(len(incall_services), 1, "AlphaNativePhone missing exported InCallService for ROLE_DIALER")
        incall_meta = {m.attrib.get(ANDROID_NS + "name"): m.attrib.get(ANDROID_NS + "value") for m in incall_services[0].findall("meta-data")}
        self.assertEqual(incall_meta.get("android.telecom.IN_CALL_SERVICE_UI"), "true")
        self.assertEqual(incall_meta.get("android.telecom.IN_CALL_SERVICE_RINGING"), "true")

        msg_manifest = ET.fromstring((NATIVE_GRADLE_ROOT / EXPECTED_MODULES["AlphaMessages"]["manifest_rel"]).read_text())
        msg_perms = {p.attrib.get(ANDROID_NS + "name") for p in msg_manifest.findall("uses-permission")}
        self.assertTrue(
            {
                "android.permission.READ_SMS",
                "android.permission.SEND_SMS",
                "android.permission.RECEIVE_SMS",
                "android.permission.RECEIVE_MMS",
                "android.permission.RECEIVE_WAP_PUSH",
            }.issubset(msg_perms),
            f"AlphaMessages missing required ROLE_SMS permissions: {msg_perms}",
        )
        msg_app = msg_manifest.find("application")
        self.assertIsNotNone(msg_app)
        sms_schemes = {"sms", "smsto", "mms", "mmsto"}
        self.assertTrue(
            any(
                act.attrib.get(ANDROID_NS + "exported") == "true"
                and any(
                    intent_filter_matches(
                        flt,
                        {"android.intent.action.SENDTO"},
                        {"android.intent.category.DEFAULT", "android.intent.category.BROWSABLE"},
                        required_schemes=sms_schemes,
                    )
                    for flt in act.findall("intent-filter")
                )
                for act in msg_app.findall("activity")
            ),
            "AlphaMessages missing SENDTO sms/smsto/mms/mmsto activity for ROLE_SMS",
        )
        self.assertTrue(
            any(
                rcv.attrib.get(ANDROID_NS + "exported") == "true"
                and rcv.attrib.get(ANDROID_NS + "permission") == "android.permission.BROADCAST_SMS"
                and any(intent_filter_matches(flt, {"android.provider.Telephony.SMS_DELIVER"}) for flt in rcv.findall("intent-filter"))
                for rcv in msg_app.findall("receiver")
            ),
            "AlphaMessages missing SMS_DELIVER receiver for ROLE_SMS",
        )
        self.assertTrue(
            any(
                rcv.attrib.get(ANDROID_NS + "exported") == "true"
                and rcv.attrib.get(ANDROID_NS + "permission") == "android.permission.BROADCAST_WAP_PUSH"
                and any(
                    intent_filter_matches(
                        flt,
                        {"android.provider.Telephony.WAP_PUSH_DELIVER"},
                        required_mime_types={"application/vnd.wap.mms-message"},
                    )
                    for flt in rcv.findall("intent-filter")
                )
                for rcv in msg_app.findall("receiver")
            ),
            "AlphaMessages missing WAP_PUSH_DELIVER receiver for ROLE_SMS",
        )
        self.assertTrue(
            any(
                svc.attrib.get(ANDROID_NS + "exported") == "true"
                and svc.attrib.get(ANDROID_NS + "permission") == "android.permission.SEND_RESPOND_VIA_MESSAGE"
                and any(
                    intent_filter_matches(
                        flt,
                        {"android.intent.action.RESPOND_VIA_MESSAGE"},
                        {"android.intent.category.DEFAULT"},
                        required_schemes=sms_schemes,
                    )
                    for flt in svc.findall("intent-filter")
                )
                for svc in msg_app.findall("service")
            ),
            "AlphaMessages missing RESPOND_VIA_MESSAGE service for ROLE_SMS",
        )

        overlay_manifest = ET.fromstring((NATIVE_GRADLE_ROOT / EXPECTED_MODULES["AlphaOverlay"]["manifest_rel"]).read_text())
        overlay_app = overlay_manifest.find("application")
        self.assertIsNotNone(overlay_app)
        self.assertTrue(
            any(
                act.attrib.get(ANDROID_NS + "exported") == "true"
                and any(
                    intent_filter_matches(
                        flt,
                        {"ai.alphacompute.os.overlay.ASK_ALPHA"},
                        {"android.intent.category.DEFAULT"},
                    )
                    for flt in act.findall("intent-filter")
                )
                for act in overlay_app.findall("activity")
            ),
            "AlphaOverlay missing exported ASK_ALPHA sheet activity",
        )
        assist_aliases = [
            alias
            for alias in overlay_app.findall("activity-alias")
            if alias.attrib.get(ANDROID_NS + "name") == ".AlphaAssistEntryAlias"
            and alias.attrib.get(ANDROID_NS + "targetActivity") == ".AlphaAssistSheetActivity"
            and alias.attrib.get(ANDROID_NS + "exported") == "true"
            and alias.attrib.get(ANDROID_NS + "enabled") == "false"
            and any(
                intent_filter_matches(
                    flt,
                    {"android.intent.action.ASSIST"},
                    {"android.intent.category.DEFAULT"},
                )
                for flt in alias.findall("intent-filter")
            )
        ]
        self.assertEqual(len(assist_aliases), 1, "AlphaOverlay AlphaAssistEntryAlias drift")

    def test_signal_microphone_is_optional_and_private_state_is_excluded_from_transfer(self):
        manifest_path = NATIVE_GRADLE_ROOT / EXPECTED_MODULES["AlphaSignal"]["manifest_rel"]
        if not (NATIVE_GRADLE_ROOT / "settings.gradle.kts").exists():
            self.skipTest("Native app sources are unavailable")
        manifest = ET.parse(manifest_path).getroot()
        microphones = [
            feature.get(ANDROID_NS + "required")
            for feature in manifest.findall("uses-feature")
            if feature.get(ANDROID_NS + "name") == "android.hardware.microphone"
        ]
        self.assertEqual(microphones, ["false"])
        application = manifest.find("application")
        self.assertEqual(application.get(ANDROID_NS + "allowBackup"), "false")
        self.assertEqual(application.get(ANDROID_NS + "fullBackupContent"), "false")
        self.assertEqual(application.get(ANDROID_NS + "dataExtractionRules"), "@xml/alpha_private_data_rules")
        policy_path = NATIVE_GRADLE_ROOT / "alpha-apps/common/src/main/res/xml/alpha_private_data_rules.xml"
        policy = ET.parse(policy_path).getroot()
        for mode in ("cloud-backup", "device-transfer"):
            excluded = {
                entry.get("domain")
                for entry in policy.findall(f"{mode}/exclude")
                if entry.get("path") == "."
            }
            self.assertEqual(excluded, {
                "root", "file", "database", "sharedpref", "external",
                "device_root", "device_file", "device_database", "device_sharedpref",
            })

    def test_default_permissions_exact_bidirectional_manifest_parity_and_revocable(self):
        bp = (ROOT / "Android.bp").read_text()
        etc_blocks = parse_named_soong_blocks(bp, "prebuilt_etc")
        self.assertIn("AlphaNativeSuiteDefaultPermissions", etc_blocks)
        etc_body = etc_blocks["AlphaNativeSuiteDefaultPermissions"]
        self.assertIn('src: "default-permissions-alpha-native-suite.xml"', etc_body)
        self.assertIn('sub_dir: "default-permissions"', etc_body)
        self.assertIn("filename_from_src: true", etc_body)
        self.assertIn("product_specific: true", etc_body)
        self.assertNotIn("system_ext_specific: true", etc_body)

        xml_path = ROOT / "default-permissions-alpha-native-suite.xml"
        text = xml_path.read_text()
        self.assertNotIn("com.google.android", text)
        self.assertNotIn("com.android.vending", text)
        self.assertNotIn("android:sharedUserId", text)
        self.assertNotIn('fixed="true"', text)
        for choice in OWNERS_CHOICE_PERMISSIONS:
            self.assertNotIn(choice, text)

        xml_root = ET.fromstring(text)
        self.assertEqual(xml_root.tag, "exceptions")
        granted_by_pkg: dict[str, set[str]] = {}
        for block in xml_root.findall("exception"):
            pkg = block.attrib["package"]
            self.assertNotEqual(pkg, "ai.alphacompute.alphaphone")
            self.assertNotIn(pkg, granted_by_pkg, f"duplicate default-permissions block for {pkg}")
            perms: set[str] = set()
            for node in block.findall("permission"):
                name = node.attrib["name"]
                self.assertEqual(node.attrib.get("fixed"), "false", f"{pkg} {name} must be revocable")
                self.assertNotIn(name, perms, f"duplicate permission {name} in {pkg}")
                perms.add(name)
            self.assertTrue(perms, f"{pkg} has empty default-permissions block")
            granted_by_pkg[pkg] = perms

        settings_gradle = NATIVE_GRADLE_ROOT / "settings.gradle.kts"
        if not settings_gradle.exists():
            return

        project_dirs = parse_gradle_project_dirs(settings_gradle)
        framework_levels = load_framework_permission_levels()
        expected_by_pkg: dict[str, set[str]] = {}
        for name, spec in EXPECTED_MODULES.items():
            requested_perms, _ = collect_transitive_uses_permissions(
                spec["gradle_project"],
                project_dirs,
            )
            dangerous_requested: set[str] = set()
            for perm in requested_perms:
                if framework_levels is not None and perm in framework_levels:
                    if (framework_levels[perm] & PROTECTION_MASK_BASE) == PROTECTION_DANGEROUS:
                        dangerous_requested.add(perm)
                elif perm in KNOWN_DANGEROUS_PERMISSIONS:
                    dangerous_requested.add(perm)
            if dangerous_requested & VISUAL_MEDIA_PERMISSIONS:
                dangerous_requested.add(VISUAL_USER_SELECTED_PERMISSION)
            if dangerous_requested:
                expected_by_pkg[spec["application_id"]] = dangerous_requested

        owner_requested = {
            "ai.alphacompute.native.messages": {"android.permission.READ_PHONE_STATE"},
            "ai.alphacompute.native.signal": {"android.permission.RECORD_AUDIO"},
        }
        for package, permissions in owner_requested.items():
            self.assertTrue(permissions <= expected_by_pkg[package])
            self.assertTrue(permissions.isdisjoint(granted_by_pkg[package]))
        declared_by_pkg = {
            package: grants | owner_requested.get(package, set())
            for package, grants in granted_by_pkg.items()
        }
        self.assertEqual(declared_by_pkg, expected_by_pkg)

        core_dangerous: set[str] = set()
        for rel in ("manifests/main/AndroidManifest.xml", "manifests/core/AndroidManifest.xml"):
            manifest_root = ET.fromstring((APP_ROOT / "android" / "app" / rel).read_text())
            for tag in ("uses-permission", "uses-permission-sdk-23"):
                for node in manifest_root.findall(tag):
                    perm = node.attrib.get(ANDROID_NS + "name")
                    if not perm:
                        continue
                    max_sdk = node.attrib.get(ANDROID_NS + "maxSdkVersion")
                    if max_sdk is not None and int(max_sdk) < TARGET_API_LEVEL:
                        continue
                    if framework_levels is not None and perm in framework_levels:
                        if (framework_levels[perm] & PROTECTION_MASK_BASE) == PROTECTION_DANGEROUS:
                            core_dangerous.add(perm)
                    elif perm in KNOWN_DANGEROUS_PERMISSIONS:
                        core_dangerous.add(perm)

        image_spec = (APP_ROOT.parent.parent / "spec" / "app" / "image" / "index.md").read_text()
        spec_match = re.search(r"pure val firstBootGrants: List\[str\] = List\((.*?)\)", image_spec, re.DOTALL)
        self.assertIsNotNone(spec_match)
        spec_first_boot = set(re.findall(r'"([^"]+)"', spec_match.group(1)))
        self.assertEqual(core_dangerous, spec_first_boot)

        core_main_manifest = ET.fromstring((APP_ROOT / "android" / "app" / "manifests" / "main" / "AndroidManifest.xml").read_text())
        core_queried_pkgs = {
            node.attrib[ANDROID_NS + "name"]
            for node in core_main_manifest.find("queries").findall("package")
        }
        suite_policy = json.loads(
            (APP_ROOT / "android" / "alpha-ipc" / "src" / "main" / "assets" / "alpha-suite-policy.json").read_text()
        )
        policy_pkgs = {entry["applicationId"] for entry in suite_policy["apps"]}
        for spec in EXPECTED_MODULES.values():
            app_id = spec["application_id"]
            self.assertIn(app_id, core_queried_pkgs, f"Core manifest queries missing {app_id}")
            self.assertIn(app_id, policy_pkgs, f"alpha-suite-policy.json missing {app_id}")

    def test_native_appops_patch_manifest_and_special_appop_parity(self):
        patch_dir = ROOT / "patches" / "native-appops"
        manifest = json.loads((patch_dir / "manifest.json").read_text())
        self.assertEqual(manifest["schema"], 1)
        self.assertEqual(manifest["project"], "frameworks/base")
        patch_bytes = (patch_dir / manifest["patch"]).read_bytes()
        self.assertEqual(hashlib.sha256(patch_bytes).hexdigest(), manifest["patchSha256"])

        policy_src = (patch_dir / "AlphaNativeAppOpsPolicy.java").read_text()
        grant_rows = re.findall(
            r'new Grant\(\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)",\s*"([^"]+)"\s*\)',
            policy_src,
        )
        policy_pairs = {(pkg, perm) for pkg, perm, _, _ in grant_rows}
        self.assertEqual(len(policy_pairs), len(grant_rows))
        self.assertEqual(len({setting for _, _, _, setting in grant_rows}), len(grant_rows))
        for _, perm, _, _ in grant_rows:
            self.assertNotIn(perm, OWNERS_CHOICE_PERMISSIONS)

        settings_gradle = NATIVE_GRADLE_ROOT / "settings.gradle.kts"
        if not settings_gradle.exists():
            return

        project_dirs = parse_gradle_project_dirs(settings_gradle)
        framework_levels = load_framework_permission_levels()
        expected_pairs: set[tuple[str, str]] = set()
        for spec in EXPECTED_MODULES.values():
            requested_perms, _ = collect_transitive_uses_permissions(
                spec["gradle_project"],
                project_dirs,
            )
            for perm in requested_perms:
                if perm in OWNERS_CHOICE_PERMISSIONS:
                    continue
                if framework_levels is not None and perm in framework_levels:
                    if (framework_levels[perm] & PROTECTION_FLAG_APPOP) != 0:
                        expected_pairs.add((spec["application_id"], perm))
                elif perm in KNOWN_SPECIAL_APPOP_PERMISSIONS:
                    expected_pairs.add((spec["application_id"], perm))

        self.assertEqual(policy_pairs, expected_pairs)

    def test_real_os_curated_qs_navigation_and_settings_provider_overlays(self):
        branding_overlay = AOSP_ROOT / "branding" / "overlay"
        qs_xml = branding_overlay / "frameworks" / "base" / "packages" / "SystemUI" / "res" / "values" / "alpha-quick-settings.xml"
        qs_root = ET.fromstring(qs_xml.read_text())
        qs_strings = {n.attrib["name"]: (n.text or "").strip() for n in qs_root.findall("string")}
        for key in ("quick_settings_tiles_default", "quick_settings_tiles_default_split", "quick_settings_tiles_stock"):
            self.assertIn(key, qs_strings)
            tiles = [t.strip() for t in qs_strings[key].split(",") if t.strip()]
            self.assertEqual(tiles[0], "custom(ai.alphacompute.os.overlay/.AlphaQuickSettingsTileService)")
            for banned in ("cast", "wallet", "controls"):
                self.assertNotIn(banned, tiles)
        self.assertIn("wifi", qs_strings["quick_settings_tiles_default_split"].split(","))
        self.assertIn("cell", qs_strings["quick_settings_tiles_default_split"].split(","))

        nav_xml = branding_overlay / "packages" / "apps" / "Launcher3" / "res" / "values" / "alpha-navigation.xml"
        nav_bools = {n.attrib["name"]: (n.text or "").strip() for n in ET.fromstring(nav_xml.read_text()).findall("bool")}
        self.assertEqual(nav_bools.get("config_alpha_hide_taskbar_handle"), "true")
        self.assertEqual(nav_bools.get("config_alpha_home_back_only"), "false")
        self.assertEqual(nav_bools.get("config_enableTaskbarPinning"), "false")

        fw_xml = branding_overlay / "frameworks" / "base" / "core" / "res" / "res" / "values" / "config.xml"
        fw_bools = {n.attrib["name"]: (n.text or "").strip() for n in ET.fromstring(fw_xml.read_text()).findall("bool")}
        self.assertEqual(fw_bools.get("config_enableDefaultNotes"), "true")
        self.assertEqual(fw_bools.get("config_assistLongPressHomeEnabledDefault"), "true")
        self.assertEqual(fw_bools.get("config_assistTouchGestureEnabledDefault"), "true")

        sp_xml = branding_overlay / "frameworks" / "base" / "packages" / "SettingsProvider" / "res" / "values" / "defaults.xml"
        sp_root = ET.fromstring(sp_xml.read_text())
        sp_strings = {n.attrib["name"]: (n.text or "").strip() for n in sp_root.findall("string")}
        sp_bools = {n.attrib["name"]: (n.text or "").strip() for n in sp_root.findall("bool")}
        sp_ints = {n.attrib["name"]: (n.text or "").strip() for n in sp_root.findall("integer")}
        self.assertEqual(sp_strings.get("def_device_name"), "Alpha Phone")
        self.assertEqual(sp_bools.get("def_haptic_feedback"), "true")
        self.assertEqual(sp_bools.get("def_screen_brightness_automatic_mode"), "true")
        self.assertEqual(sp_ints.get("def_lock_screen_show_notifications"), "1")
        self.assertEqual(sp_bools.get("def_lock_screen_allow_private_notifications"), "false")
        self.assertEqual(sp_ints.get("def_screen_off_timeout"), "60000")

    def test_provision_oobe_and_privapp_patch_manifests(self):
        oobe_dir = ROOT / "patches" / "provision-oobe"
        oobe_manifest = json.loads((oobe_dir / "manifest.json").read_text())
        self.assertEqual(oobe_manifest["schema"], 1)
        self.assertEqual(oobe_manifest["project"], "packages/apps/Provision")
        self.assertEqual(
            hashlib.sha256((oobe_dir / oobe_manifest["patch"]).read_bytes()).hexdigest(),
            oobe_manifest["patchSha256"],
        )

        privapp_dir = ROOT / "patches" / "provision-privapp"
        privapp_manifest = json.loads((privapp_dir / "manifest.json").read_text())
        self.assertEqual(privapp_manifest["schema"], 1)
        self.assertEqual(privapp_manifest["project"], "frameworks/base")
        privapp_bytes = (privapp_dir / privapp_manifest["patch"]).read_bytes()
        self.assertEqual(hashlib.sha256(privapp_bytes).hexdigest(), privapp_manifest["patchSha256"])
        self.assertNotIn(b"com.google.android", privapp_bytes)
        self.assertNotIn(b"com.android.vending", privapp_bytes)


if __name__ == "__main__":
    unittest.main()
