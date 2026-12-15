// spec/app/image/index.md, "Story: Stage Alpha into an image"
import { useInitialKeyboard } from "../gen/app__image.ts";
import { nativeHostAtRest, visibleKeyboardFrame } from "@repo/cli";
import { deflateSync } from "node:zlib";
import { describe, expect, it, vi } from "vitest";
import {
  analyzeOverlayTopHalfTransparency,
  analyzePngBuffer,
  buildDryRunPlan,
  checkNativeFirstBoot,
  extractCompletedOverlayReply,
  findNodeByResourceId,
  formatAdbInputText,
  hasMissingWebViewError,
  loadSuiteApps,
  parseControlTelemetry,
  parseCrashAudit,
  parseCurrentWebViewPackage,
  parseCuttlefishCliArgs,
  parseDisplaySize,
  parseFileMode,
  parseInstalledPackages,
  parseKeyboardDiagnostics,
  parseLauncherComponentMap,
  parsePackageFacts,
  parseResolvedActivityComponent,
  parseRoleHolders,
  parseSelfTestReport,
  parseSharedPrefsXml,
  parseThinAppLaunchLog,
  parseTopResumedPackage,
  parseUiDumpNodes,
  parseVoiceOverlayWindowState,
  readAlphaInputWindow,
  renderContactSheetHtml,
  resolveOnboardingTapTarget,
} from "../scripts/cuttlefish-e2e.ts";
import { NATIVE_SUITE_APKS } from "../scripts/native-suite-apks.ts";

function crc32Table(buf: Buffer): number {
  let crc = 0xffffffff;
  for (const byte of buf) {
    crc ^= byte;
    for (let bit = 0; bit < 8; bit++) {
      crc = (crc & 1) !== 0 ? (crc >>> 1) ^ 0xedb88320 : crc >>> 1;
    }
  }
  return (crc ^ 0xffffffff) >>> 0;
}

function pngChunk(type: string, data: Buffer): Buffer {
  const length = Buffer.alloc(4);
  length.writeUInt32BE(data.length, 0);
  const typeBuf = Buffer.from(type, "ascii");
  const crcBuf = Buffer.alloc(4);
  crcBuf.writeUInt32BE(crc32Table(Buffer.concat([typeBuf, data])), 0);
  return Buffer.concat([length, typeBuf, data, crcBuf]);
}

function makeRgbaPng(width: number, height: number, pixel: (x: number, y: number) => readonly [number, number, number, number]): Buffer {
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8;
  ihdr[9] = 6;
  const rows: Buffer[] = [];
  for (let y = 0; y < height; y++) {
    const row = Buffer.alloc(1 + width * 4);
    row[0] = 0;
    for (let x = 0; x < width; x++) {
      const [r, g, b, a] = pixel(x, y);
      row[1 + x * 4] = r;
      row[1 + x * 4 + 1] = g;
      row[1 + x * 4 + 2] = b;
      row[1 + x * 4 + 3] = a;
    }
    rows.push(row);
  }
  const idat = deflateSync(Buffer.concat(rows));
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    pngChunk("IHDR", ihdr),
    pngChunk("IDAT", idat),
    pngChunk("IEND", Buffer.alloc(0)),
  ]);
}

describe("Native Cuttlefish first boot", () => {
  const serial = "127.0.0.1:6520";
  const core = "ai.alphacompute.alphaphone";
  const listener = `${core}/${core}.AlphaNotificationListener`;
  const autofill = `${core}/ai.eliza.plugins.passwords.ElizaPasswordAutofillService`;
  const keyboard = "helium314.keyboard/.latin.LatinIME";
  const fallback = "com.android.inputmethod.latin/.LatinIME";
  const packages = [
    `package:/product/priv-app/AlphaPhone/AlphaPhone.apk=${core} uid:10121`,
    ...NATIVE_SUITE_APKS.map((app, index) => {
      const partition = ["AlphaOsSettings", "AlphaOverlay"].includes(app.moduleName) ? "system_ext/priv-app" : "product/app";
      return `package:/${partition}/${app.moduleName}/${app.moduleName}.apk=${app.applicationId} uid:${10122 + index}`;
    }),
  ].join("\n");
  const approved = `    Allowed notification listeners:\n      ${listener} (user: 0 isPrimary: true)\n    Has user set:`;
  const inventory = "cmd package list packages --user 0 -U -f -s | grep -F 'ai.alphacompute.'";
  const installed = "cmd package list packages --user 0";
  const launchers = "cmd package query-activities --components --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER";
  const picker = "cmd package resolve-activity --brief --user 0 -a android.intent.action.OPEN_DOCUMENT -c android.intent.category.OPENABLE -t '*/*'";
  const icons = NATIVE_SUITE_APKS.flatMap(app => app.launcherActivity ? [`${app.applicationId}/${app.launcherActivity}`] : []);
  const notificationPolicy = "dumpsys notification | sed -n '/^    Allowed notification listeners:$/,/^    Has user set:$/p'";
  const role = "cmd role get-role-holders --user 0 android.app.role.";
  const resource = "cmd overlay lookup --user 0 android android:string/config_default";
  const navigation = "cmd overlay lookup --user current android android:integer/config_navBarInteractionMode";
  const secure = "settings --user 0 get secure ";
  const lib = "/product/priv-app/AlphaPhone/lib/x86_64/";
  const boot: Record<string, string> = {
    "getprop ro.product.name": "alpha_cf_x86_64_phone",
    "getprop ro.product.device": "vsoc_x86_64_only",
    "getprop ro.build.type": "userdebug",
    "getprop ro.build.fingerprint": "Alpha/alpha_cf_x86_64_phone/vsoc_x86_64_only:Baklava/CP2A.260605.016/eng.root:userdebug/test-keys",
    "getprop sys.boot_completed": "1",
    "am get-current-user": "0",
    getenforce: "Enforcing",
    [inventory]: packages,
    [installed]: `package:${core}\npackage:com.android.documentsui\npackage:com.android.webview`,
    [launchers]: [...icons, "ai.alphacompute.native.files/.drive.DriveActivity", "org.example.clock/.Clock"].join("\n"),
    [picker]: "com.android.documentsui/.picker.PickActivity",
    "dumpsys webviewupdate": "Current WebView package (name, version): (com.android.webview, 145.0)",
    [`ls -l ${lib}libeliza_node.so`]: "-rwxr-xr-x 1 root root 121910664 2009-01-01 00:00 libeliza_node.so",
    [`test -s ${lib}libparadeevoicejni.so && echo present`]: "present",
    [`test -s ${lib}libelizainference.so && echo present`]: "present",
    [`test -s ${lib}libc++_shared.so && echo present`]: "present",
    [`${role}HOME`]: "com.android.launcher3",
    [`${role}ASSISTANT`]: core,
    [`${role}DIALER`]: "ai.alphacompute.native.phone",
    [`${role}SMS`]: "ai.alphacompute.native.messages",
    [`${role}BROWSER`]: "ai.alphacompute.native.browser",
    [`${role}NOTES`]: "ai.alphacompute.native.notes",
    "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME": "com.android.launcher3/.uioverrides.QuickstepLauncher",
    [`${resource}Assistant`]: core,
    [`${resource}AutofillService`]: autofill,
    [`${resource}DndAccessPackages`]: `com.android.camera2:${core}`,
    [`${resource}ListenerAccessPackages`]: core,
    [navigation]: "2",
    [`${secure}lock_screen_show_notifications`]: "1",
    [`${secure}lock_screen_allow_private_notifications`]: "0",
    [`${secure}autofill_service`]: autofill,
    [`${secure}enabled_notification_listeners`]: `${core}/.AlphaNotificationListener`,
    [notificationPolicy]: approved,
    [`${secure}voice_recognition_service`]: `${core}/.overlay.AlphaRecognitionService`,
    [`${secure}accessibility_enabled`]: "1",
    [`${secure}enabled_accessibility_services`]: `${core}/ai.alphacompute.control.AlphaAccessibilityService`,
    "ime list -a -s": `${fallback}\n${core}/.AlphaKeyboardDictationService\n${keyboard}`,
    "ime list -s": keyboard,
    [`${secure}default_input_method`]: "helium314.keyboard/helium314.keyboard.latin.LatinIME",
  };
  function verify(changes: Record<string, string>) {
    return checkNativeFirstBoot(serial, (command) => {
      const result = changes[command] ?? boot[command];
      if (result === undefined) throw new Error(`Unexpected command: ${command}`);
      return result;
    });
  }

  it("uses the lab serial only for the separate read-only stage", () => {
    vi.stubEnv("ANDROID_SERIAL", serial);
    try {
      const options = parseCuttlefishCliArgs(["--out", "/tmp/alpha", "--native-first-boot"]);
      expect(buildDryRunPlan(options, [])).toEqual({ mode: "dry-run", serial, stages: ["native-first-boot"], totalSuiteApps: 22 });
      expect(() => parseCuttlefishCliArgs(["--out", "/tmp/alpha"])).toThrow("--serial is required");
      expect(() => parseCuttlefishCliArgs(["--ask-input", "--native-first-boot"])).toThrow("cannot run other stages");
    } finally {
      vi.unstubAllEnvs();
    }
    const shell = vi.fn(() => "");
    expect(() => checkNativeFirstBoot("physical-device", shell)).toThrow("loopback");
    expect(shell).not.toHaveBeenCalled();
    expect(() => verify({ "getprop ro.product.device": "stallion" })).toThrow("Cuttlefish");
    expect(() => verify({ "getprop ro.build.type": "user" })).toThrow("Cuttlefish");
    expect(() => verify({ "am get-current-user": "10" })).toThrow("Cuttlefish");
  });

  it('checks gesture navigation, preserves keyboard choices and checks private previews independently of access (spec/app/image/index.md, "A fresh native installation sets up the keyboard and protects private notifications")', () => {
    for (let flags = 0; flags < 32; flags++) {
      const set = (bit: number) => (flags & bit) !== 0;
      expect(useInitialKeyboard(set(1), set(2), set(4), set(8), set(16))).toBe(flags === 19);
    }
    for (const mode of ["0", "1", ""]) {
      expect(verify({ [navigation]: mode })).toMatchObject({ ok: false, failures: ["gestureNavigation"] });
    }
    const visible = verify({ [`${secure}lock_screen_allow_private_notifications`]: "1" });
    expect(visible.failures).toEqual(["privatePreviewsHidden"]);
    const hidden = verify({ [`${secure}lock_screen_show_notifications`]: "0" });
    expect(hidden.failures).toEqual(["lockNotifications"]);
  });

  it("keeps only the native app icons while preserving file picking and embedded browsing", () => {
    for (const pkg of ["com.android.dialer", "com.android.messaging", "com.android.contacts", "com.android.calendar",
      "com.android.camera2", "com.android.gallery3d", "com.android.deskclock", "com.android.quicksearchbox", "org.chromium.webview_shell"]) {
      expect(verify({ [installed]: `${boot[installed]}\npackage:${pkg}` }).failures).toEqual(["stockAppsRemoved"]);
    }
    for (const pkg of ["ai.alphacompute.native.assistant", "ai.alphacompute.os.overlay"]) {
      expect(verify({ [launchers]: `${boot[launchers]}\n${pkg}/.LegacyAlias` }).failures).toEqual(["nativeIcons"]);
    }
    expect(verify({ [launchers]: `${boot[launchers]}\ncom.android.documentsui/.LauncherActivity` }).failures).toEqual(["systemIcons"]);
    expect(verify({ [launchers]: icons.filter(icon => !icon.includes(".native.files/")).join("\n"),
      [picker]: "No activity found", "dumpsys webviewupdate": "" }).failures).toEqual(["nativeIcons", "documentPicker", "webView"]);
  });

  it("accepts Android listener approval without binding, resuming or querying a notification", () => {
    expect(verify({})).toMatchObject({ ok: true, failures: [] });
    for (const bad of [approved.replace("user: 0", "user: 10"), approved.replace("true", "false"), approved.replace(listener, `${listener}Other`), ""]) {
      expect(verify({ [notificationPolicy]: bad }).failures).toEqual(["listenerApproved"]);
    }
    expect(verify({ [`${secure}enabled_notification_listeners`]: `${listener}Other` }).failures).toEqual(["listenerSetting"]);
  });

  it("detects the missing product overlay and LatinIME fallback even with the correct role holders", () => {
    const result = verify({
      [`${resource}AutofillService`]: "",
      [`${secure}autofill_service`]: "null",
      [`${resource}DndAccessPackages`]: "com.android.camera2",
      [`${resource}ListenerAccessPackages`]: "",
      [`${secure}enabled_notification_listeners`]: "null",
      [notificationPolicy]: "    Allowed notification listeners:\n    Has user set:",
      [`${secure}default_input_method`]: fallback,
      "ime list -s": fallback,
    });
    expect(result.ok).toBe(false);
    expect(result.failures).toEqual(["autofillDefault", "autofillSelected", "dndDefault", "listenerDefault", "listenerSetting", "listenerApproved", "keyboardSelected", "keyboardEnabled"]);
  });

  it("rejects wrong role defaults and service settings even when all native packages are installed", () => {
    const result = verify({
      [`${role}ASSISTANT`]: `${core}\nai.alphacompute.native.assistant`,
      [`${role}DIALER`]: "ai.alphacompute.phone",
      [`${role}NOTES`]: "ai.alphacompute.notes",
      [`${resource}Assistant`]: "ai.alphacompute.native.assistant",
      [`${secure}voice_recognition_service`]: `${core}/.overlay.OtherService`,
      [`${secure}enabled_accessibility_services`]: `${core}/ai.alphacompute.control.AlphaAccessibilityServiceSuffix`,
    });
    expect(result.failures).toEqual(["ASSISTANT", "DIALER", "NOTES", "assistantDefault", "recognizer", "accessibility"]);
  });

  it("refuses a misplaced privileged app, shared UID, missing speech engine, stale thin role and disabled keyboard", () => {
    const result = verify({
      [inventory]: packages.replace("/system_ext/priv-app/AlphaOverlay", "/product/app/AlphaOverlay").replace("uid:10122", "uid:10121"),
      [`test -s ${lib}libparadeevoicejni.so && echo present`]: "",
      [`${role}SMS`]: "ai.alphacompute.messages",
      "ime list -s": fallback,
    });
    expect(result.failures).toEqual(["AlphaOsSettings", "AlphaOverlay", "libparadeevoicejni.so", "SMS", "keyboardEnabled"]);
  });
});

describe('Cuttlefish Alpha NEXT E2E runner helpers (spec/app/image/index.md, "Story: Stage Alpha into an image")', () => {
  it("parses CLI options and builds a 7-stage dry-run plan covering all 19 suite apps", () => {
    const opts = parseCuttlefishCliArgs(["--serial", "127.0.0.1:16520", "--out", "/tmp/cf-out", "--skip-local-self-test", "--dry-run"]);
    expect(opts.serial).toBe("127.0.0.1:16520");
    expect(opts.skipLocalSelfTest).toBe(true);
    expect(opts.dryRun).toBe(true);
    expect(opts.minVersionCode).toBe(711);

    const apps = loadSuiteApps();
    expect(apps).toHaveLength(19);
    const focused = parseCuttlefishCliArgs(["--ask-input", "--dry-run", "--serial", "pixel"]);
    expect(buildDryRunPlan(focused, apps)).toEqual({ mode: "dry-run", serial: "pixel", stages: ["public-launcher-ask-input"] });
    const plan = buildDryRunPlan(opts, apps);
    expect(plan.totalSuiteApps).toBe(19);
    expect((plan.standaloneApps as unknown[]).length).toBe(18);
  });

  it("parses package facts, 0755 file mode, role holders, display size, and launcher components", () => {
    const facts = parsePackageFacts(
      "ai.alphacompute.alphaphone",
      "  userId=10123\n  codePath=/product/priv-app/AlphaPhone\n  versionCode=711 minSdk=29 targetSdk=36\n  sha256: 227ddd0bf51116a69fb6f8f8ceb32ee2df9ed086471bceec4f9a26f48f31d5d5\n",
      "package:/product/priv-app/AlphaPhone/AlphaPhone.apk",
    );
    expect(facts).toEqual({
      packageName: "ai.alphacompute.alphaphone",
      versionCode: 711,
      uid: 10123,
      codePath: "/product/priv-app/AlphaPhone",
      certSha256: "227ddd0bf51116a69fb6f8f8ceb32ee2df9ed086471bceec4f9a26f48f31d5d5",
      isProductApp: true,
    });
    expect(parseFileMode("-rwxr-xr-x 1 root root 121910664 2026-11-29 00:00 libeliza_node.so")).toEqual({
      rawMode: "-rwxr-xr-x",
      is0755: true,
    });
    expect(parseFileMode("-rw-r--r-- 1 root root 121910664 2026-11-29 00:00 libeliza_node.so").is0755).toBe(false);
    expect(parseRoleHolders("com.android.launcher3\n")).toEqual(["com.android.launcher3"]);
    expect(parseDisplaySize("Physical size: 1080x2400")).toEqual({ width: 1080, height: 2400 });
    expect(parseTopResumedPackage("  topResumedActivity=ActivityRecord{abc u0 com.android.launcher3/.uioverrides.QuickstepLauncher t1}")).toBe("com.android.launcher3");
    const components = parseLauncherComponentMap("priority=0\n  ai.alphacompute.notes/ai.alphacompute.thinapp.ThinAppActivity\n");
    expect(components.get("ai.alphacompute.notes")).toBe("ai.alphacompute.notes/ai.alphacompute.thinapp.ThinAppActivity");
  });

  const cleanControlLog = [
    "AlphaAccessibilityService: event=observe pkg=org.mozilla.firefox nodes=18",
    "AlphaControlPolicy: event=refuse pkg=com.android.settings",
    "AlphaAccessibilityService: event=observe pkg=com.android.settings nodes=0",
  ].join("\n");

  it("fails Stage 6 when any Settings nodes leak, even if a later poll reports a clean refusal", () => {
    const leak = "AlphaAccessibilityService: event=observe pkg=com.android.settings nodes=1";
    const first = parseControlTelemetry(cleanControlLog, "org.mozilla.firefox");
    expect(first.failures).toEqual([]);
    expect(parseControlTelemetry("", "org.mozilla.firefox", first).passed).toBe(false);
    const mixed = parseControlTelemetry(cleanControlLog + "\n" + leak, "org.mozilla.firefox", first);
    expect(mixed.passed).toBe(false);
    expect(mixed.failures).toEqual(["AlphaAccessibilityService exposed nodes for com.android.settings"]);
    const rotated = parseControlTelemetry(cleanControlLog, "org.mozilla.firefox", mixed);
    expect(rotated.passed).toBe(false);
    expect(rotated.failures).toEqual(mixed.failures);
  });

  it("matches whole telemetry package names and keeps self observations out of Stage 6", () => {
    const adjacent = [
      "AlphaAccessibilityService: event=observe pkg=org.mozilla.firefox.beta nodes=8",
      "AlphaControlPolicy: event=refuse pkg=com.android.settings.extra",
      "AlphaAccessibilityService: event=observe pkg=com.android.settings.extra nodes=0",
      "AlphaAccessibilityService: event=observe pkg=com.android.settings.extra nodes=1",
      "AlphaAccessibilityService: event=observe pkg=ai.alphacompute.alphaphone.extra nodes=3",
    ].join("\n");
    const control = parseControlTelemetry(adjacent, "org.mozilla.firefox");
    expect(control).toMatchObject({
      observedNodes: 0, refusedSettings: false, settingsObservedZeroNodes: false,
      settingsLeakedNodes: false, selfOverlayCounted: false, passed: false,
    });
    const self = parseControlTelemetry(cleanControlLog + "\nAlphaAccessibilityService: event=observe pkg=ai.alphacompute.alphaphone nodes=1", "org.mozilla.firefox");
    expect(self.selfOverlayCounted).toBe(true);
    expect(self.failures).toHaveLength(1);
    expect(parseControlTelemetry(cleanControlLog, "org.mozilla.firefox", self).passed).toBe(false);
  });

  it("verifies thin-app Binder IPC telemetry, UI dump nodes, accessibility control refusal, self-test JSON, and crash audit", () => {
    const ipc = parseThinAppLaunchLog(
      "AlphaThinApp: event=launch app=notes view=Notes surface=app coreSignatureMatch=true prefsConnected=true prefsKeys=4 agentBrokerBound=true",
      "notes",
      "ai.alphacompute.notes",
      10123,
      10140,
    );
    expect(ipc.passed).toBe(true);
    expect(ipc.distinctUid).toBe(true);
    expect(ipc.ipcPassed).toBe(true);

    const crashed = parseThinAppLaunchLog(
      "FATAL EXCEPTION: main\nProcess: ai.alphacompute.notes, PID: 1234",
      "notes",
      "ai.alphacompute.notes",
      10123,
      10140,
    );
    expect(crashed.hasCrash).toBe(true);
    expect(crashed.passed).toBe(false);

    const nodes = parseUiDumpNodes('<hierarchy><node text="While using the app" content-desc="" hint="Message Alpha" resource-id="btn_allow" class="android.widget.Button" clickable="true" scrollable="false" bounds="[100,200][500,320]" /></hierarchy>');
    expect(nodes).toHaveLength(1);
    expect(nodes[0]?.centerX).toBe(300);
    expect(nodes[0]?.centerY).toBe(260);
    expect(nodes[0]?.hint).toBe("Message Alpha");
    expect(hasMissingWebViewError(nodes)).toBe(false);
    expect(hasMissingWebViewError(parseUiDumpNodes('<hierarchy><node text="This app requires a WebView to work" bounds="[0,0][720,1280]" /></hierarchy>'))).toBe(true);
    expect(parseCurrentWebViewPackage("  Current WebView package (name, version): (com.android.webview, 145.0.7632.218)\n")).toBe("com.android.webview");
    expect(parseCurrentWebViewPackage("  Current WebView package is null\n")).toBeNull();

    const control = parseControlTelemetry(
      [
        "AlphaAccessibilityService: event=connected tier=TierAccessibility",
        "AlphaAccessibilityService: event=observe pkg=org.mozilla.firefox targetKind=AllowedApp protection=ScreenClear nodes=18 snapId=4",
        "AlphaControlPolicy: event=refuse pkg=com.android.settings targetKind=BlockedApp protection=ScreenClear",
        "AlphaAccessibilityService: event=observe pkg=com.android.settings targetKind=BlockedApp protection=ScreenClear nodes=0 snapId=5",
      ].join("\n"),
      "org.mozilla.firefox",
    );
    expect(control.passed).toBe(true);
    expect(control.observedNodes).toBe(18);
    expect(control.refusedSettings).toBe(true);

    const selfTest = parseSelfTestReport(JSON.stringify({
      requestedStage: "llm",
      ok: true,
      llmOk: true,
      llm: { ok: true, embeddingPresent: true, embeddingOk: true, embeddingDims: 384 },
    }));
    expect(selfTest?.llmOk).toBe(true);
    expect(selfTest?.embeddingDims).toBe(384);

    const cleanAudit = parseCrashAudit("I ActivityManager: Displayed ai.alphacompute.notes", ["tombstone_00"], ["tombstone_00"]);
    expect(cleanAudit.passed).toBe(true);
    const dirtyAudit = parseCrashAudit("E ActivityManager: ANR in ai.alphacompute.notes", ["tombstone_00"], ["tombstone_00", "tombstone_01"]);
    expect(dirtyAudit.passed).toBe(false);
    expect(dirtyAudit.newTombstones).toEqual(["tombstone_01"]);
  });

  it("distinguishes blank single-color PNGs from rendered screenshots and generates an HTML contact sheet", () => {
    const blankPng = makeRgbaPng(16, 16, () => [255, 255, 255, 255]);
    const blankAnalysis = analyzePngBuffer(blankPng, "blank.png", "/tmp/blank.png");
    expect(blankAnalysis.width).toBe(16);
    expect(blankAnalysis.height).toBe(16);
    expect(blankAnalysis.nonBlank).toBe(false);

    const richPng = makeRgbaPng(16, 16, (x, y) => [(x * 16) & 0xff, (y * 16) & 0xff, ((x + y) * 8) & 0xff, 255]);
    const richAnalysis = analyzePngBuffer(richPng, "rich.png", "/tmp/rich.png");
    expect(richAnalysis.nonBlank).toBe(true);
    expect(richAnalysis.lumaStdDev).toBeGreaterThan(2);

    const html = renderContactSheetHtml({
      schemaVersion: 1,
      startedAt: "2026-11-29T00:00:00Z",
      finishedAt: "2026-11-29T00:01:00Z",
      serial: "127.0.0.1:16520",
      outDir: "/tmp",
      ok: true,
      stages: [],
      screenshots: [richAnalysis],
      contactSheetHtml: "/tmp/contact-sheet.html",
      contactSheetPng: null,
      failures: [],
    });
    expect(html).toContain("rich.png");
    expect(html).toContain("PASS");
  });

  it("verifies overlay top-half transparency, VoiceInteractionSession dismissal, HOME resolution, and ADB text escaping", () => {
    const opaqueWhiteOverlay = makeRgbaPng(16, 32, (_x, y) => (y < 24 ? [255, 255, 255, 255] : [30, 30, 35, 255]));
    const opaqueCheck = analyzeOverlayTopHalfTransparency(opaqueWhiteOverlay);
    expect(opaqueCheck.transparentOverBackdrop).toBe(false);
    expect(opaqueCheck.topHalfNearWhiteRatio).toBe(1);

    const transparentOverlay = makeRgbaPng(16, 32, (x, y) => (y < 24 ? [18 + x, 24, 38, 255] : [250, 250, 252, 255]));
    const transparentCheck = analyzeOverlayTopHalfTransparency(transparentOverlay);
    expect(transparentCheck.transparentOverBackdrop).toBe(true);
    expect(transparentCheck.topHalfNearWhiteRatio).toBe(0);

    const visibleWindows = [
      "  Window #1 Window{1234 u0 com.android.launcher3/com.android.launcher3.uioverrides.QuickstepLauncher}:",
      "    mViewVisibility=0x0 mHasSurface=true isOnScreen=true isVisible=true",
      "  Window #2 Window{5678 u0 VoiceInteractionSession}:",
      "    mAttrs={(0,0)(fillxfill) ty=VOICE_INTERACTION}",
      "    mViewVisibility=0x0 mHasSurface=true isOnScreen=true isVisible=true",
    ].join("\n");
    expect(parseVoiceOverlayWindowState(visibleWindows)).toMatchObject({ present: true, visible: true });

    const hiddenWindows = [
      "  Window #1 Window{1234 u0 com.android.launcher3/com.android.launcher3.uioverrides.QuickstepLauncher}:",
      "    mViewVisibility=0x0 mHasSurface=true isOnScreen=true isVisible=true",
      "  Window #2 Window{5678 u0 VoiceInteractionSession}:",
      "    mAttrs={(0,0)(fillxfill) ty=VOICE_INTERACTION}",
      "    mViewVisibility=0x8 mHasSurface=false isOnScreen=false isVisible=false",
    ].join("\n");
    expect(parseVoiceOverlayWindowState(hiddenWindows)).toMatchObject({ present: true, visible: false });
    expect(parseVoiceOverlayWindowState("  Window #1 Window{1234 u0 com.android.launcher3/.QuickstepLauncher}:\n    isVisible=true")).toEqual({
      present: false,
      visible: false,
      matchedWindows: [],
      frame: null,
      centerX: null,
      centerY: null,
      pillVisible: false,
      sheetVisible: false,
    });

    expect(parseResolvedActivityComponent("priority=0 preferredOrder=0 match=0x108000\n  com.android.launcher3/.uioverrides.QuickstepLauncher\n")).toBe(
      "com.android.launcher3/.uioverrides.QuickstepLauncher",
    );
    expect(parseResolvedActivityComponent("  android/com.android.internal.app.ResolverActivity\n")).toBe(
      "android/com.android.internal.app.ResolverActivity",
    );
    expect(formatAdbInputText("Cuttlefish E2E Note")).toBe("Cuttlefish%sE2E%sNote");
    expect(formatAdbInputText("Hello Alpha")).toBe("Hello%sAlpha");

    const nativeOverlayWindows = [
      "  Window #2 Window{abcd u0 AskAlphaOverlay}:",
      "    mAttrs={(0,76)(wrapxwrap) gr=BOTTOM CENTER ty=APPLICATION_OVERLAY fl=NOT_FOCUSABLE}",
      "    Frames: parent=[0,0][720,1280] frame=[198,1108][522,1204]",
      "    mViewVisibility=0x0 mHasSurface=true isOnScreen=true isVisible=true",
    ].join("\n");
    expect(parseVoiceOverlayWindowState(nativeOverlayWindows)).toMatchObject({
      present: true,
      visible: true,
      pillVisible: true,
      sheetVisible: false,
      frame: [198, 1108, 522, 1204],
      centerX: 360,
      centerY: 1156,
    });

    const assistant = [
      "  Window #3 Window{ab20 u0 ai.alphacompute.native.assistant/.AssistantActivity}:",
      "    mViewVisibility=0x0 mHasSurface=true isOnScreen=true isVisible=true",
    ].join("\n");
    const hiddenDock = [
      "  Window #1 Window{aaaa u0 AskAlphaOverlay}:",
      "    mViewVisibility=0x4 mHasSurface=true isOnScreen=false isVisible=false",
    ].join("\n");
    const assistantClearOfOverlays = (dump: string) => nativeHostAtRest(dump, "ai.alphacompute.native.assistant");
    expect(assistantClearOfOverlays(assistant)).toBe(true);
    expect(assistantClearOfOverlays([hiddenDock, assistant].join("\n"))).toBe(true);
    expect(assistantClearOfOverlays([assistant, hiddenDock + " isVisible=true"].join("\n"))).toBe(false);
    expect(assistantClearOfOverlays([hiddenDock, nativeOverlayWindows, assistant].join("\n"))).toBe(false);
    expect(assistantClearOfOverlays([assistant, "  Window #4 Window{ff21 u0 AskAlphaOverlaySheet}:",
      "    mViewVisibility=0x0 isOnScreen=true isVisible=true"].join("\n"))).toBe(false);
    expect(assistantClearOfOverlays([assistant, "  Window #4 Window{ff21 u0 AskAlphaOverlay}:"].join("\n"))).toBe(false);
    expect(assistantClearOfOverlays("mCurrentFocus=Window{ab20 u0 ai.alphacompute.native.assistant/.AssistantActivity}")).toBe(false);

    const nativeSheetWindows = [
      "  Window #2 Window{abcd u0 AskAlphaOverlay}:",
      "    mAttrs={(0,0)(fillxfill) gr=FILL CENTER ty=APPLICATION_OVERLAY}",
      "    Frames: parent=[0,0][720,1280] frame=[0,0][720,1280]",
      "    mViewVisibility=0x0 mHasSurface=true isOnScreen=true isVisible=true",
    ].join("\n");
    expect(parseVoiceOverlayWindowState(nativeSheetWindows)).toMatchObject({
      present: true,
      visible: true,
      pillVisible: false,
      sheetVisible: true,
      frame: [0, 0, 720, 1280],
    });

    const pkgs = parseInstalledPackages("package:ai.alphacompute.phone\npackage:org.mozilla.firefox\n");
    expect(pkgs.has("ai.alphacompute.phone")).toBe(true);
    expect(pkgs.has("com.android.dialer")).toBe(false);

    const prefs = parseSharedPrefsXml(
      '<?xml version="1.0" encoding="utf-8"?><map><string name="alpha.llmMode">local</string><string name="alpha.voiceMode">cloud</string></map>',
    );
    expect(prefs.get("alpha.llmMode")).toBe("local");
    expect(prefs.get("alpha.voiceMode")).toBe("cloud");

    const overlayNodes = parseUiDumpNodes(
      '<hierarchy><node text="" content-desc="Ask Alpha" resource-id="ai.alphacompute.alphaphone:id/alpha_floating_pill" class="android.widget.LinearLayout" clickable="true" bounds="[120,1120][600,1220]" /></hierarchy>',
    );
    expect(findNodeByResourceId(overlayNodes, "alpha_floating_pill")?.contentDesc).toBe("Ask Alpha");

    const hierarchy = (pkg: string, label: string) =>
      `<hierarchy><node package="${pkg}" content-desc="${label}" clickable="true" bounds="[20,30][120,70]"/></hierarchy>`;
    const homeWindow = hierarchy("ai.alphacompute.alphaphone", "Open conversation");
    const sendWindow = `<window>${hierarchy("ai.alphacompute.alphaphone", "Send")}</window>`;
    const keyboardWindow = hierarchy("com.android.inputmethod.latin", "Enter");
    const inputLabels = (focused: string, windows: string) => {
      let dump = "";
      const nodes = readAlphaInputWindow({ shellSafe(command) {
        if (command.includes("uiautomator dump")) dump = command.includes("--windows") ? windows : focused;
        if (command.startsWith("cat ")) return dump;
        if (command.startsWith("dumpsys input_method")) return "  mCurImeId=com.android.inputmethod.latin/.LatinIME";
        return "";
      } });
      return nodes.map((node) => node.contentDesc);
    };
    const keyboardAndSheet = `<displays><display id="1">${sendWindow}</display><display id="0"><window>${keyboardWindow}</window>${sendWindow}</display></displays>`;
    expect(inputLabels(homeWindow, keyboardAndSheet)).toEqual(["Open conversation"]);
    expect(inputLabels(keyboardWindow, keyboardAndSheet)).toEqual(["Send"]);
    expect(inputLabels(keyboardWindow, `<displays><display id="0">${sendWindow}${sendWindow}</display></displays>`)).toEqual([]);
    expect(inputLabels(hierarchy("com.android.systemui", "Allow"), keyboardAndSheet)).toEqual([]);

    const keyboardDisplay = (id: number, shown: boolean) =>
      `Display: mDisplayId=${id}\n  WindowInsetsStateController\n    InsetsSource id=3 type=ime frame=[0,802][720,1280] visible=${shown} flags= sideHint=BOTTOM\n  Control map:\n`;
    expect(visibleKeyboardFrame(keyboardDisplay(1, true) + keyboardDisplay(0, false))).toBeUndefined();
    expect(visibleKeyboardFrame(keyboardDisplay(0, true))).toEqual([0, 802, 720, 1280]);

    expect(parseKeyboardDiagnostics("Keyboard mode = 4")).toEqual({ theme: null, width: null, height: null });
    expect(parseKeyboardDiagnostics("  Keyboard theme = 4\n  Keyboard width = 1080\n  Keyboard height = 667")).toEqual({ theme: 4, width: 1080, height: 667 });

    const firefoxNodes = parseUiDumpNodes(
      '<hierarchy><node text="" class="android.view.View" clickable="true" bounds="[80,1088][640,1184]"><node text="Continue" class="android.widget.TextView" clickable="false" bounds="[301,1119][419,1153]" /></node></hierarchy>',
    );
    const continueLabel = firefoxNodes.find((node) => node.text === "Continue");
    expect(continueLabel).toBeDefined();
    if (continueLabel) {
      expect(resolveOnboardingTapTarget(firefoxNodes, continueLabel, [198, 1108, 522, 1204])).toEqual({ x: 120, y: 1136 });
    }

    expect(extractCompletedOverlayReply(["Old prompt", "Old reply", "Hello Alpha", "Thinking..."], "Hello Alpha", 2)).toEqual({
      promptSubmitted: true,
      thinking: true,
      replyText: null,
    });
    expect(
      extractCompletedOverlayReply(
        ["Old prompt", "Old reply", "Hello Alpha", "Hello. I am Alpha, made by Alpha Compute."],
        "Hello Alpha",
        2,
      ),
    ).toEqual({
      promptSubmitted: true,
      thinking: false,
      replyText: "Hello. I am Alpha, made by Alpha Compute.",
    });
    expect(extractCompletedOverlayReply(["Hello Alpha", "Alpha returned status 400."], "Hello Alpha", 0)).toEqual({
      promptSubmitted: true,
      thinking: false,
      replyText: null,
    });
  });
});
