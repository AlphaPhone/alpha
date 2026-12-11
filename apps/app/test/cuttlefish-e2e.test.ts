// spec/app/image/index.md, "Story: Stage Alpha into an image"
import { deflateSync } from "node:zlib";
import { describe, expect, it } from "vitest";
import {
  analyzeOverlayTopHalfTransparency,
  analyzePngBuffer,
  buildDryRunPlan,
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
  visibleKeyboardFrame,
} from "../scripts/cuttlefish-e2e.ts";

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
