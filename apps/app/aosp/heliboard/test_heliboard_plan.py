import hashlib
import io
import zipfile
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parent
sys.path.insert(0, str(ROOT.parent / "branding" / "system-entry"))
from portable_tools import java_binary

FORBIDDEN_BINARY_SUFFIXES = {".apk", ".apex", ".jar", ".dex", ".so", ".vdex", ".odex"}


def load_fetcher_module():
    spec = importlib.util.spec_from_file_location("fetch_heliboard", ROOT / "fetch-heliboard.py")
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


class HeliBoardModulePlanTest(unittest.TestCase):
    def test_zero_committed_binaries_and_strict_aosp_metadata(self):
        for candidate in ROOT.rglob("*"):
            if candidate.is_file():
                self.assertNotIn(
                    candidate.suffix.lower(),
                    FORBIDDEN_BINARY_SUFFIXES,
                    f"Binary artifact forbidden in Git: {candidate}",
                )

        mk = (ROOT / "heliboard.mk").read_text(encoding="utf-8")
        self.assertIn("ifneq ($(wildcard external/heliboard/Android.bp),)", mk)
        for pkg in (
            "HeliBoard",
            "AlphaHeliBoardImeOverlay",
            "AlphaHeliBoardOledOverlay",
            "AlphaHeliBoardLicenseNotice",
        ):
            self.assertIn(pkg, mk)

        bp = (ROOT / "Android.bp").read_text(encoding="utf-8")
        self.assertIn('name: "AlphaHeliBoardImeOverlay"', bp)
        self.assertIn('name: "AlphaHeliBoardOledOverlay"', bp)
        self.assertIn('name: "AlphaHeliBoardLicenseNotice"', bp)
        self.assertNotIn("LatinIME", bp)
        self.assertNotIn("android:sharedUserId", bp)

        notice = (ROOT / "NOTICE").read_text(encoding="utf-8")
        self.assertIn("GPL-3.0", notice)
        self.assertIn("helium314.keyboard", notice)
        self.assertIn("v4.2", notice)

        ime_manifest = ET.fromstring((ROOT / "manifests/AlphaHeliBoardImeOverlay.xml").read_text(encoding="utf-8"))
        self.assertEqual(ime_manifest.attrib["package"], "ai.alphacompute.alpha.overlay.heliboard.ime")
        oled_manifest = ET.fromstring((ROOT / "manifests/AlphaHeliBoardOledOverlay.xml").read_text(encoding="utf-8"))
        self.assertEqual(oled_manifest.attrib["package"], "ai.alphacompute.alpha.overlay.heliboard.oled")

        ime_cfg = ET.fromstring(
            (ROOT / "overlay/frameworks/base/core/res/res/values/config.xml").read_text(encoding="utf-8")
        )
        arrays = {node.attrib["name"]: [i.text for i in node.findall("item")] for node in ime_cfg.findall("string-array")}
        self.assertEqual(arrays.get("config_disabledUntilUsedPreinstalledImes"), ["com.android.inputmethod.latin"])

        oled_colors = ET.fromstring(
            (ROOT / "overlay/helium314/keyboard/res/values/colors.xml").read_text(encoding="utf-8")
        )
        color_map = {node.attrib["name"]: node.text for node in oled_colors.findall("color")}
        self.assertEqual(color_map.get("keyboard_background_dark"), "#FF000000")
        self.assertEqual(color_map.get("highlight_color_lxx_dark"), "#FF0000FF")

    def test_fetcher_dry_run_and_fail_closed_verification(self):
        fetcher = load_fetcher_module()
        pin = fetcher.load_pin(ROOT / "heliboard-pin.json")
        self.assertEqual(pin["schemaVersion"], 1)
        self.assertEqual(pin["release"]["packageName"], "helium314.keyboard")
        self.assertEqual(pin["release"]["imeComponent"], "helium314.keyboard/helium314.keyboard.latin.LatinIME")

        proc = subprocess.run(
            ["python3", str(ROOT / "fetch-heliboard.py"), "--dry-run", "--aosp-root", "/tmp/aosp-test"],
            capture_output=True,
            text=True,
            check=True,
        )
        plan = json.loads(proc.stdout)
        self.assertTrue(plan["ok"])
        self.assertEqual(plan["mode"], "dry-run")
        self.assertEqual(plan["license"], "GPL-3.0")
        self.assertEqual(plan["release"]["targetApk"], "/tmp/aosp-test/external/heliboard/HeliBoard.apk")

        with tempfile.TemporaryDirectory(prefix="alpha-heliboard-test-") as tmp_dir:
            root = Path(tmp_dir)
            data = io.BytesIO()
            with zipfile.ZipFile(data, "w", compression=zipfile.ZIP_DEFLATED) as package:
                for abi, machine in (("arm64-v8a", 183), ("armeabi-v7a", 40), ("x86", 3), ("x86_64", 62)):
                    for name in ("libjni_latinime.so", "libandroidx.graphics.path.so"):
                        header = b"\x7fELF\x02\x01" + bytes(12) + machine.to_bytes(2, "little")
                        package.writestr(f"lib/{abi}/{name}", header + bytes(32))
            payload = data.getvalue()
            payload_sha = hashlib.sha256(payload).hexdigest()
            cached = root / "cache.apk"
            cached.write_bytes(payload)

            synthetic_pin = json.loads((ROOT / "heliboard-pin.json").read_text(encoding="utf-8"))
            synthetic_pin["release"]["sizeBytes"] = len(payload)
            synthetic_pin["release"]["apkSha256"] = payload_sha

            aosp_root = root / "aosp"
            fetcher.fetch_into_aosp(synthetic_pin, aosp_root, apk_cache=cached)
            staged_apk = aosp_root / "external/heliboard/HeliBoard.apk"
            self.assertTrue(staged_apk.is_file())

            fake_align = root / "zipalign"
            fake_align.write_text('#!/bin/sh\ntest "$1 $2 $3" = "-c -p 4"\n', encoding="utf-8")
            fake_align.chmod(0o755)
            fake_aapt2 = root / "fake-aapt2"
            fake_aapt2.write_text(
                "#!/bin/sh\n"
                "if [ \"$2\" = \"badging\" ]; then\n"
                "  echo \"package: name='helium314.keyboard' versionCode='4201' versionName='4.2'\"\n"
                "else\n"
                "  echo 'A: android:extractNativeLibs(0x010104ea)=true'\n"
                "  echo 'A: name=\"helium314.keyboard.latin.LatinIME\"'\n"
                "  echo 'A: permission=\"android.permission.BIND_INPUT_METHOD\"'\n"
                "fi\n",
                encoding="utf-8",
            )
            fake_aapt2.chmod(0o755)

            fake_signer = root / "fake-apksigner"
            expected_cert = synthetic_pin["release"]["signingCertSha256"]
            fake_signer.write_text(
                "#!/bin/sh\n"
                f"echo 'Signer #1 certificate SHA-256 digest: {expected_cert}'\n",
                encoding="utf-8",
            )
            fake_signer.chmod(0o755)

            ok_report = fetcher.verify_tree(
                synthetic_pin,
                aosp_root,
                aapt2_path=fake_aapt2,
                apksigner_path=fake_signer,
                require_apk_tools=True,
            )
            self.assertTrue(ok_report["ok"], ok_report["failures"])

            def verified():
                return fetcher.verify_tree(synthetic_pin, aosp_root, fake_aapt2, fake_signer, True)

            for arch in ("x86_64", "arm64"):
                lib = staged_apk.parent / "native" / arch / "libjni_latinime.so"
                original = lib.read_bytes()
                lib.write_bytes(b"wrong bytes")
                self.assertFalse(verified()["ok"])
                lib.write_bytes(original)
            original = fake_align.read_text()
            fake_align.write_text("#!/bin/sh\nexit 1\n")
            self.assertFalse(verified()["ok"])
            fake_align.write_text(original)
            blueprint = staged_apk.with_name("Android.bp")
            original = blueprint.read_text()
            blueprint.write_text(original.replace("HeliBoardGraphics", "OtherLibrary"))
            self.assertFalse(verified()["blueprintOk"])
            blueprint.write_text(original)
            self.assertTrue(verified()["ok"])
            staged_apk.write_bytes(b"tampered-bytes")
            tampered_report = fetcher.verify_tree(
                synthetic_pin,
                aosp_root,
                aapt2_path=fake_aapt2,
                apksigner_path=fake_signer,
                require_apk_tools=True,
            )
            self.assertFalse(tampered_report["ok"])
            self.assertTrue(any("SHA-256 mismatch" in msg for msg in tampered_report["failures"]))

            staged_apk.write_bytes(payload)
            home_aapt2 = root / "home-aapt2"
            home_aapt2.write_text(
                "#!/bin/sh\n"
                "echo \"package: name='helium314.keyboard' versionCode='4201'\"\n"
                "echo \"android.intent.category.HOME\"\n",
                encoding="utf-8",
            )
            home_aapt2.chmod(0o755)
            home_report = fetcher.verify_tree(
                synthetic_pin,
                aosp_root,
                aapt2_path=home_aapt2,
                apksigner_path=fake_signer,
                require_apk_tools=True,
            )
            self.assertFalse(home_report["ok"])
            self.assertTrue(home_report["manifestChecks"]["categoryHomePresent"])

    def test_first_keyboard_survives_direct_boot_without_resetting_user_choices(self):
        folder = ROOT / "patches" / "first-boot"
        manifest = json.loads((folder / "manifest.json").read_text())
        patch = (folder / manifest["patch"]).read_bytes()
        self.assertEqual(hashlib.sha256(patch).hexdigest(), manifest["patchSha256"])
        text = patch.decode()
        self.assertIn("mAlphaFirstKeyboardPending = isFreshPrimaryKeyboardLocked();\n                 mSystemReady = true;", text)
        self.assertIn("initializeAlphaKeyboardLocked(userId, getUserData(userId).mIsUnlockingOrUnlocked.get());\n         final String defaultImiId", text)
        self.assertIn("mService.initializeAlphaKeyboardLocked(userId, true);\n                     // We need to rebuild IMEs.\n                     mService.postInputMethodSettingUpdatedLocked(", text)
        policy = "\n".join(line[1:] for line in text.splitlines() if line.startswith("+"))
        policy = policy[policy.index("    /** Direct Boot"):policy.rindex("\n    }") + 6]
        driver = """
import java.util.HashMap;
class FirstKeyboard {
    @interface GuardedBy { String value(); }
    @interface SharedByAllUsersField {}
    @interface UserIdInt {}
    static class UserHandle { static final int USER_SYSTEM = 0; }
    static class TextUtils { static boolean isEmpty(String s) { return s == null || s.isEmpty(); } }
    static class Settings {
        static int setup, provisioned;
        static class Secure {
            static final int USER_SETUP_COMPLETE = 0;
            static int getIntForUser(Object cr, int k, int d, int userId) {
                if (userId != 0) throw new AssertionError("wrong setup user");
                return setup;
            }
        }
        static class Global {
            static final int DEVICE_PROVISIONED = 0;
            static int getInt(Object cr, int k, int d) { return provisioned; }
        }
    }
    static final String HELI = "helium314.keyboard/.latin.LatinIME";
    static final String LATIN = "com.android.inputmethod.latin/.LatinIME";
    static class App { boolean enabled = true; }
    static class Keyboard {
        boolean enabled = true, system = true, auxiliary;
        App applicationInfo = new App();
        Keyboard getServiceInfo() { return this; }
        boolean isSystem() { return system; }
        boolean isAuxiliaryIme() { return auxiliary; }
        String getId() { return HELI; }
    }
    static class InputMethodSettings {
        String selected, enabled, defaultDevice;
        Keyboard keyboard = new Keyboard();
        HashMap<String, Keyboard> getMethodMap() {
            var map = new HashMap<String, Keyboard>();
            if (keyboard != null) map.put(HELI, keyboard);
            return map;
        }
        String getSelectedInputMethod() { return selected; }
        String getSelectedDefaultDeviceInputMethod() { return defaultDevice; }
        String getEnabledInputMethodsStr() { return enabled; }
    }
    static InputMethodSettings state;
    static class InputMethodSettingsRepository {
        static InputMethodSettings get(int id) {
            if (id != 0) throw new AssertionError("secondary user");
            return state;
        }
    }
    FirstKeyboard mContext = this;
    Object getContentResolver() { return this; }
    int writes;
    boolean interrupted;
    boolean setInputMethodEnabledLocked(String id, boolean enabled, int userId) {
        if (!enabled || userId != 0 || !HELI.equals(id)) throw new AssertionError("enable");
        writes++;
        state.enabled = id;
        if (interrupted) state.selected = LATIN;
        return false;
    }
    void resetSelectedInputMethodAndSubtypeLocked(String id, int userId) {
        if (userId != 0 || !HELI.equals(id) || !HELI.equals(state.enabled))
            throw new AssertionError("order");
        writes++;
        state.selected = id;
    }
""" + policy + """
    void boot() { mAlphaFirstKeyboardPending = isFreshPrimaryKeyboardLocked(); }
    void expect(int count) {
        if (writes != count) throw new AssertionError("expected " + count + " writes, got " + writes);
    }
    public static void main(String[] args) {
        state = new InputMethodSettings();
        var service = new FirstKeyboard();
        service.boot();
        service.initializeAlphaKeyboardLocked(10, true);
        service.expect(0);
        service.initializeAlphaKeyboardLocked(0, false);
        service.initializeAlphaKeyboardLocked(0, false);
        service.expect(2);
        Settings.provisioned = Settings.setup = 1;
        state = new InputMethodSettings();
        service.initializeAlphaKeyboardLocked(0, true);
        service.expect(4);
        state = new InputMethodSettings();
        service.initializeAlphaKeyboardLocked(0, true);
        service.expect(4);
        for (int provisioned = 0; provisioned <= 1; provisioned++) {
            for (int setup = 0; setup <= 1; setup++) {
                Settings.provisioned = provisioned;
                Settings.setup = setup;
                service = new FirstKeyboard();
                service.boot();
                service.initializeAlphaKeyboardLocked(0, true);
                service.expect(provisioned + setup == 0 ? 2 : 0);
                state = new InputMethodSettings();
            }
        }
        Settings.provisioned = Settings.setup = 0;
        for (int scenario = 0; scenario < 8; scenario++) {
            service = new FirstKeyboard();
            service.boot();
            service.initializeAlphaKeyboardLocked(0, false);
            state = new InputMethodSettings();
            switch (scenario) {
                case 0 -> state.selected = LATIN;
                case 1 -> state.enabled = LATIN + ";123:voice";
                case 2 -> state.defaultDevice = LATIN;
                case 3 -> state.keyboard = null;
                case 4 -> state.keyboard.system = false;
                case 5 -> state.keyboard.auxiliary = true;
                case 6 -> state.keyboard.enabled = false;
                case 7 -> state.keyboard.applicationInfo.enabled = false;
            }
            service.initializeAlphaKeyboardLocked(0, true);
            service.expect(2);
            var reboot = new FirstKeyboard();
            reboot.boot();
            reboot.initializeAlphaKeyboardLocked(0, true);
            reboot.expect(0);
            state = new InputMethodSettings();
            service.initializeAlphaKeyboardLocked(0, true);
            service.expect(2);
        }
        service = new FirstKeyboard();
        service.boot();
        service.interrupted = true;
        service.initializeAlphaKeyboardLocked(0, true);
        service.expect(1);
        if (!LATIN.equals(state.selected)) throw new AssertionError("concurrent choice");
    }
}
"""
        with tempfile.TemporaryDirectory(prefix="alpha-first-keyboard-") as tmp:
            path = Path(tmp) / "FirstKeyboard.java"
            path.write_text(driver, encoding="utf-8")
            subprocess.run([java_binary("java"), "--source", "17", str(path)], check=True)

    def test_aapt2_compile_overlays_when_available(self):
        aapt2 = find_aapt2()
        if aapt2 is None:
            return
        with tempfile.TemporaryDirectory(prefix="alpha-heliboard-aapt2-") as tmp_dir:
            for idx, rel in enumerate(
                ("overlay/frameworks/base/core/res/res", "overlay/helium314/keyboard/res")
            ):
                out_zip = Path(tmp_dir) / f"res-{idx}.zip"
                proc = subprocess.run(
                    [str(aapt2), "compile", "--dir", str(ROOT / rel), "-o", str(out_zip)],
                    capture_output=True,
                    text=True,
                    check=False,
                )
                self.assertEqual(proc.returncode, 0, proc.stderr)


if __name__ == "__main__":
    unittest.main(verbosity=2)
