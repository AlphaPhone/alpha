import { execFileSync } from "node:child_process";
import { cpSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { Cause, Effect, Exit } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import {
  aosp,
  place,
  stageSuiteDirectory,
  suiteModuleSelection,
  validateSuiteState,
} from "../scripts/aosp.ts";

const tempDirs: string[] = [];
afterEach(() => {
  for (const dir of tempDirs.splice(0)) rmSync(dir, { recursive: true, force: true });
});

function makeTempDir(prefix: string): string {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  tempDirs.push(dir);
  return dir;
}

function writeRel(root: string, rel: string, content: string | Buffer): string {
  const full = join(root, rel);
  mkdirSync(dirname(full), { recursive: true });
  writeFileSync(full, content);
  return full;
}

async function runAosp(...argv: string[]) {
  const exit = await Effect.runPromiseExit(aosp(argv));
  if (Exit.isSuccess(exit)) return { ok: true as const, value: exit.value as Record<string, unknown> };
  const failure = Cause.squash(exit.cause) as { _tag?: string; message?: string; problems?: readonly string[] };
  return { ok: false as const, tag: failure._tag, said: failure.message ?? "", problems: failure.problems ?? [] };
}

function copyFullAlphaNextFixtureRoot(): string {
  const root = makeTempDir("alpha-suite-fixture-");
  cpSync(place("android/suite/apps.json"), writeRel(root, "android/suite/apps.json", ""), { force: true });
  cpSync(place("aosp/signing/release-signer.json"), writeRel(root, "aosp/signing/release-signer.json", ""), { force: true });
  for (const rel of ["aosp/branding", "aosp/launcher3", "aosp/control-bridge", "aosp/sandboxed-play"]) {
    cpSync(place(rel), join(root, rel), { recursive: true });
  }
  const v2Aidl = [
    "package ai.alphacompute.control;",
    "import android.os.ParcelFileDescriptor;",
    "interface IAlphaControlBridge {",
    "    int getProtocolVersion();",
    "    int getCapabilities();",
    "    ParcelFileDescriptor captureDisplay(int displayId, int maxWidth, int jpegQuality);",
    "    boolean injectKeyEvent(int keyCode, int metaState, int action);",
    "    boolean injectMotionEvent(int action, float x, float y, long downTime, long eventTime);",
    "    boolean setAlphaAccessibilityEnabled(boolean enabled);",
    "    int createVirtualDisplay(String name, int width, int height, int densityDpi);",
    "    boolean releaseVirtualDisplay(int displayId);",
    "    boolean launchPackageOnDisplay(int displayId, String packageName, String activityName);",
    "    int[] listVirtualDisplays();",
    "    boolean injectKeyEventOnDisplay(int displayId, int keyCode, int metaState, int action);",
    "    boolean injectMotionEventOnDisplay(int displayId, int action, float x, float y, long downTime, long eventTime);",
    "}",
    "",
  ].join("\n");
  writeRel(root, "aosp/control-bridge/aidl/ai/alphacompute/control/IAlphaControlBridge.aidl", v2Aidl);
  const serviceRel = "aosp/control-bridge/src/ai/alphacompute/control/AlphaControlBridgeService.java";
  const currentService = readFileSync(join(root, serviceRel), "utf8")
    .replace("PROTOCOL_VERSION = 1;", "PROTOCOL_VERSION = 2;")
    .replace(
      "private final IAlphaControlBridge.Stub binder",
      [
        "int createVirtualDisplay(String n, int w, int h, int d) { return -1; }",
        "boolean releaseVirtualDisplay(int id) { return false; }",
        "boolean launchPackageOnDisplay(int id, String p, String a) { return false; }",
        "int[] listVirtualDisplays() { return new int[0]; }",
        "boolean injectKeyEventOnDisplay(int id, int k, int m, int a) { return false; }",
        "boolean injectMotionEventOnDisplay(int id, int a, float x, float y, long d, long e) { return false; }",
        "private final IAlphaControlBridge.Stub binder",
      ].join("\n    "),
    );
  writeRel(root, serviceRel, currentService);

  writeRel(root, "aosp/notification-assistant/Android.bp", 'android_app { name: "AlphaNotificationAssistant", privileged: true }\n');
  writeRel(root, "aosp/notification-assistant/notification-assistant.mk", "PRODUCT_PACKAGES += AlphaNotificationAssistant AlphaNotificationAssistantOverlay\n");
  writeRel(root, "aosp/notification-assistant/AndroidManifest.xml", [
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="ai.alphacompute.notificationassistant">',
    '  <application><service android:name=".AlphaNotificationAssistantService" android:permission="android.permission.BIND_NOTIFICATION_ASSISTANT_SERVICE">',
    '    <intent-filter><action android:name="android.service.notification.NotificationAssistantService" /></intent-filter>',
    "  </service></application>",
    "</manifest>",
  ].join("\n"));
  writeRel(root, "aosp/notification-assistant/privapp-permissions-alpha-notification-assistant.xml", [
    "<permissions>",
    '  <privapp-permissions package="ai.alphacompute.notificationassistant">',
    '    <permission name="android.permission.STATUS_BAR_SERVICE" />',
    "  </privapp-permissions>",
    "</permissions>",
  ].join("\n"));
  writeRel(root, "aosp/notification-assistant/sepolicy/alpha_notification_assistant.te",
    "type alpha_notification_assistant, domain;\nneverallow alpha_notification_assistant self:{ tcp_socket udp_socket rawip_socket } { create connect };\n");
  writeRel(root, "aosp/notification-assistant/README.md", "# Alpha Notification Assistant\nStrict fail-closed OTP and sensitive notification privacy redaction.\n");
  writeRel(root, "aosp/notification-assistant/src/ai/alphacompute/notificationassistant/AlphaNotificationAssistantService.java",
    "package ai.alphacompute.notificationassistant;\npublic final class AlphaNotificationAssistantService { boolean redactSensitiveOtp = true; }\n");
  writeRel(root, "aosp/notification-assistant/overlay/AndroidManifest.xml",
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="ai.alphacompute.alpha.overlay.notificationassistant"><application android:hasCode="false" /><overlay android:targetPackage="android" android:isStatic="true" android:priority="1000" /></manifest>\n');
  writeRel(root, "aosp/notification-assistant/overlay/res/values/config.xml",
    '<resources><string name="config_defaultAssistantAccessComponent" translatable="false">ai.alphacompute.notificationassistant/.AlphaNotificationAssistantService</string><string name="config_systemNotificationIntelligence" translatable="false">ai.alphacompute.notificationassistant</string></resources>\n');

  const themeSlugs = ["ink-dark", "crisp-light", "tokyo-night", "gruvbox", "catppuccin", "everforest"];
  const themeBp = themeSlugs
    .map((slug) => `runtime_resource_overlay { name: "AlphaTheme_${slug.replaceAll("-", "_")}", manifest: "${slug}/AndroidManifest.xml" }`)
    .join("\n");
  writeRel(root, "aosp/themes/Android.bp", `${themeBp}\n`);
  writeRel(root, "aosp/themes/themes.mk", `PRODUCT_PACKAGES += ${themeSlugs.map((slug) => `AlphaTheme_${slug.replaceAll("-", "_")}`).join(" ")}\n`);
  for (const slug of themeSlugs) {
    const pkgSlug = slug.replaceAll("-", "_");
    writeRel(root, `aosp/themes/${slug}/AndroidManifest.xml`,
      `<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="ai.alphacompute.alpha.theme.${pkgSlug}"><application android:hasCode="false" /><overlay android:targetPackage="android" android:priority="900" /></manifest>\n`);
    writeRel(root, `aosp/themes/${slug}/res/values/colors.xml`,
      '<resources><color name="alpha_bg">#111111</color><color name="alpha_fg">#FAFAFA</color></resources>\n');
  }
  return root;
}

function buildArm64FixtureApk(dir: string, filename: string, withNativeLib: boolean): string {
  const staging = join(dir, `${filename}.tree`);
  mkdirSync(staging, { recursive: true });
  writeRel(staging, "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\n");
  if (withNativeLib) {
    const elf = Buffer.alloc(64);
    elf.writeUInt32BE(0x7f454c46, 0);
    elf[4] = 2;
    elf[5] = 1;
    elf.writeUInt16LE(0xb7, 18);
    writeRel(staging, "lib/arm64-v8a/libeliza_node.so", elf);
  }
  const apk = join(dir, filename);
  execFileSync("zip", ["-0qrX", apk, "."], { cwd: staging });
  return apk;
}

// spec/app/image/index.md, "Story: Stage Alpha into an image"
describe("Alpha NEXT modular AOSP suite validation and staging", () => {
  it("resolves modular flags and the --full-alpha-next preset deterministically", () => {
    expect(suiteModuleSelection(new Set(["full-alpha-next"]))).toEqual({
      launcher3: true,
      controlBridge: true,
      sandboxedPlay: true,
      coreLauncher: true,
      notificationAssistant: true,
      themes: true,
      requireControlBridgeV2: true,
    });
    expect(suiteModuleSelection(new Set(["with-core-launcher", "with-themes"]))).toEqual({
      launcher3: false,
      controlBridge: false,
      sandboxedPlay: false,
      coreLauncher: true,
      notificationAssistant: false,
      themes: true,
    });
  });

  it("validates live repository suite modules including --with-core-launcher", async () => {
    const res = await runAosp(
      "suite",
      "validate",
      "--with-launcher3",
      "--with-control-bridge",
      "--with-sandboxed-play",
      "--with-core-launcher",
    );
    expect(res.ok).toBe(true);
    const modules = res.ok ? (res.value.modules as Record<string, Record<string, unknown>>) : {};
    expect(modules.launcher3?.enabled).toBe(true);
    expect(modules.controlBridge?.enabled).toBe(true);
    expect(modules.sandboxedPlay?.enabled).toBe(true);
    expect(modules.coreLauncher?.enabled).toBe(true);
    expect(modules.coreLauncher?.present).toBe(true);
    expect(modules.coreLauncher?.revision).toBe("94b4c163b7dfe5ce3607f7bb8456f9573f7de57d");
  });

  it("validates and stages the live merged --full-alpha-next suite with v2 control-bridge, NAS, 24 theme RROs, nav-mode overlays, and CHANGE_OVERLAY_PACKAGES", async () => {
    const res = await runAosp("suite", "validate", "--full-alpha-next");
    expect(res.ok).toBe(true);
    const modules = res.ok ? (res.value.modules as Record<string, Record<string, unknown>>) : {};
    expect(modules.controlBridge?.protocolVersion).toBe(2);
    expect(modules.controlBridge?.v2Ready).toBe(true);
    expect(modules.notificationAssistant?.present).toBe(true);
    expect(modules.themes?.present).toBe(true);
    expect(modules.themes?.overlayPackages).toHaveLength(24);
    expect(modules.themes?.themePacks).toEqual(["ink-dark", "crisp-light", "tokyo-night", "gruvbox", "catppuccin", "everforest"]);

    const validated = validateSuiteState({ selection: suiteModuleSelection(new Set(["full-alpha-next"])) });
    const apksDir = makeTempDir("alpha-live-pixel-apks-");
    for (const appEntry of validated.registry.apps) {
      buildArm64FixtureApk(apksDir, `${appEntry.id}.apk`, appEntry.id === "core");
    }
    const output = join(makeTempDir("alpha-live-pixel-stage-"), "vendor-alphaphone");
    const staged = stageSuiteDirectory({
      target: "Pixel10a",
      output,
      apksDir,
      selection: suiteModuleSelection(new Set(["full-alpha-next"])),
    });
    const suiteMk = readFileSync(staged.makefile, "utf8");
    const overlayConfig = readFileSync(join(output, "overlay-config/config.xml"), "utf8");
    const privapp = readFileSync(join(output, "permissions/privapp-permissions-alpha-suite.xml"), "utf8");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/branding/nav-mode/nav-mode.mk)");
    expect(overlayConfig).toContain('package="ai.alphacompute.alpha.navmode.stockrecents" mutable="true" enabled="true"');
    expect(overlayConfig).toContain('package="ai.alphacompute.alpha.navmode.focusedhomeback" mutable="true" enabled="false"');
    expect(overlayConfig).toContain('package="ai.alphacompute.alpha.theme.tokyonight.systemui" mutable="true" enabled="false"');
    expect(privapp).toContain("android.permission.CHANGE_OVERLAY_PACKAGES");
    expect(privapp).not.toContain("com.google.android");
    expect(privapp).not.toContain("com.android.vending");
  });

  it("validates a complete --full-alpha-next suite fixture and stages Pixel 10a product makefiles, arm64 JNI, NAS, and mutable theme overlays", () => {
    const root = copyFullAlphaNextFixtureRoot();
    const selection = suiteModuleSelection(new Set(["full-alpha-next"]), root);
    const validated = validateSuiteState({ rootDir: root, selection });
    expect(validated.modules.controlBridge.protocolVersion).toBe(2);
    expect(validated.modules.controlBridge.v2Ready).toBe(true);
    expect(validated.modules.coreLauncher.present).toBe(true);
    expect(validated.modules.notificationAssistant.present).toBe(true);
    expect(validated.modules.themes.present).toBe(true);
    expect(validated.modules.themes.themePacks).toHaveLength(6);

    const apksDir = makeTempDir("alpha-pixel-apks-");
    for (const appEntry of validated.registry.apps) {
      buildArm64FixtureApk(apksDir, `${appEntry.id}.apk`, appEntry.id === "core");
    }
    const output = join(makeTempDir("alpha-pixel-stage-"), "vendor-alphaphone");
    const staged = stageSuiteDirectory({
      target: "Pixel10a",
      output,
      apksDir,
      selection,
      rootDir: root,
    });

    const androidProducts = readFileSync(staged.androidProducts, "utf8");
    const productMk = readFileSync(staged.productMakefile, "utf8");
    const suiteMk = readFileSync(staged.makefile, "utf8");
    const overlayConfig = readFileSync(join(output, "overlay-config/config.xml"), "utf8");
    const configFs = readFileSync(staged.configFs, "utf8");
    const stageManifest = JSON.parse(readFileSync(staged.manifestFile, "utf8")) as {
      readonly sourcePatches: readonly { readonly name: string; readonly project: string }[];
      readonly stagedDirectories: readonly string[];
    };

    expect(androidProducts).toContain("$(LOCAL_DIR)/alpha_stallion_phone.mk");
    expect(androidProducts).toContain("alpha_stallion_phone-cp2a-userdebug");
    expect(productMk).toContain("USE_STOCK_KERNEL := true");
    expect(productMk).toContain("vendor/google_devices/stallion/stallion.mk");
    expect(productMk).toContain("$(alpha_product_dir)/alpha-suite.mk");
    expect(suiteMk).toContain("ALPHA_CORE_LAUNCHER_PATCH_MANIFEST := $(alpha_suite_dir)/branding/core-launcher/manifest.json");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/notification-assistant/notification-assistant.mk)");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/themes/themes.mk)");
    expect(overlayConfig).toContain('package="ai.alphacompute.alpha.overlay.notificationassistant" mutable="false" enabled="true"');
    expect(overlayConfig).toContain('package="ai.alphacompute.alpha.theme.tokyo_night" mutable="true" enabled="false"');
    expect(configFs).toContain("[product/priv-app/AlphaPhone/lib/arm64/libeliza_node.so]\nmode: 0755");
    expect(stageManifest.stagedDirectories).toEqual(expect.arrayContaining(["branding", "launcher3", "control-bridge", "sandboxed-play", "notification-assistant", "themes"]));
    expect(stageManifest.sourcePatches.some((patch) => patch.name === "core-launcher" && patch.project === "frameworks/base")).toBe(true);
  });

  it("refuses fail-closed security violations across control-bridge v2, sandboxed-play, core-launcher, notification-assistant, and themes", () => {
    const selection = suiteModuleSelection(new Set(["full-alpha-next"]));

    const badSecureCapture = copyFullAlphaNextFixtureRoot();
    const serviceFile = join(badSecureCapture, "aosp/control-bridge/src/ai/alphacompute/control/AlphaControlBridgeService.java");
    writeFileSync(serviceFile, readFileSync(serviceFile, "utf8").replace("CAPTURE_SECURE_LAYERS = false", "CAPTURE_SECURE_LAYERS = true"));
    expect(() => validateSuiteState({ rootDir: badSecureCapture, selection })).toThrow(/CAPTURE_SECURE_LAYERS = false/);

    const badV2Aidl = copyFullAlphaNextFixtureRoot();
    const aidlFile = join(badV2Aidl, "aosp/control-bridge/aidl/ai/alphacompute/control/IAlphaControlBridge.aidl");
    writeFileSync(aidlFile, readFileSync(aidlFile, "utf8").replace(/int createVirtualDisplay[^\n]+\n/, ""));
    expect(() => validateSuiteState({ rootDir: badV2Aidl, selection })).toThrow(/v2 AIDL missing methods: createVirtualDisplay/);

    const badSepolicy = copyFullAlphaNextFixtureRoot();
    writeRel(badSepolicy, "aosp/control-bridge/sepolicy/alpha_control_bridge.te", "net_domain(alpha_control_bridge)\n");
    expect(() => validateSuiteState({ rootDir: badSepolicy, selection })).toThrow(/neverallow/);

    const badPlay = copyFullAlphaNextFixtureRoot();
    writeRel(badPlay, "aosp/sandboxed-play/privapp-permissions-alpha-play.xml",
      '<permissions><privapp-permissions package="com.google.android.gms" /></permissions>\n');
    expect(() => validateSuiteState({ rootDir: badPlay, selection })).toThrow(/never grant privileges to Google/);

    const badCorePatch = copyFullAlphaNextFixtureRoot();
    writeRel(badCorePatch, "aosp/branding/core-launcher/alpha-core-launcher.patch", "tampered\n");
    expect(() => validateSuiteState({ rootDir: badCorePatch, selection })).toThrow(/SHA-256 differs/);

    const badNas = copyFullAlphaNextFixtureRoot();
    writeRel(badNas, "aosp/notification-assistant/AndroidManifest.xml",
      '<manifest><uses-permission android:name="android.permission.INTERNET" /><service android:permission="android.permission.BIND_NOTIFICATION_ASSISTANT_SERVICE"><intent-filter><action android:name="android.service.notification.NotificationAssistantService" /></intent-filter></service></manifest>');
    expect(() => validateSuiteState({ rootDir: badNas, selection })).toThrow(/must not request android\.permission\.INTERNET/);

    const badTheme = copyFullAlphaNextFixtureRoot();
    writeRel(badTheme, "aosp/themes/ink-dark/res/values/colors.xml",
      '<resources><color name="bg">oklch(0.1 0 0)</color></resources>\n');
    expect(() => validateSuiteState({ rootDir: badTheme, selection })).toThrow(/not raw oklch/);
  });

  it("validates and stages --full-alpha-next --with-native-ui without breaking Phase 1 behavior", async () => {
    expect(suiteModuleSelection(new Set(["full-alpha-next", "with-native-ui"]))).toEqual({
      launcher3: true,
      controlBridge: true,
      sandboxedPlay: true,
      coreLauncher: true,
      notificationAssistant: true,
      themes: true,
      requireControlBridgeV2: true,
      nativeUi: true,
    });

    const res = await runAosp("suite", "validate", "--full-alpha-next", "--with-native-ui");
    expect(res.ok).toBe(true);
    const modules = res.ok ? (res.value.modules as Record<string, Record<string, unknown>>) : {};
    expect(modules.nativeUi?.enabled).toBe(true);
    expect(modules.nativeUi?.present).toBe(true);
    expect(modules.nativeUi?.nativeModules).toEqual([
      "AlphaAssistant",
      "AlphaMessages",
      "AlphaNotes",
      "AlphaOsSettings",
      "AlphaOverlay",
      "AlphaPhone",
    ]);

    const selection = suiteModuleSelection(new Set(["full-alpha-next", "with-native-ui"]));
    const output = join(makeTempDir("alpha-live-native-stage-"), "vendor-alphaphone");
    const staged = stageSuiteDirectory({
      target: "Pixel10a",
      output,
      selection,
    });
    const suiteMk = readFileSync(staged.makefile, "utf8");
    const blueprint = readFileSync(staged.blueprint, "utf8");
    const rolesConfig = readFileSync(join(output, "roles/res/values/config.xml"), "utf8");
    expect(suiteMk).toContain("$(call inherit-product, $(alpha_suite_dir)/native-suite/native-suite.mk)");
    expect(suiteMk).toContain("AlphaCoreRuntime");
    expect(blueprint).toContain('name: "AlphaCoreRuntime"');
    expect(blueprint).not.toContain('name: "AlphaPhone"');
    expect(rolesConfig).toContain("ai.alphacompute.native.assistant");
    expect(rolesConfig).toContain("ai.alphacompute.native.phone");
    expect(rolesConfig).toContain("ai.alphacompute.native.messages");
    expect(rolesConfig).toContain("ai.alphacompute.native.notes");
    expect(staged.stagedDirectories).toContain("native-suite");
  });
});
