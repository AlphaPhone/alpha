#!/usr/bin/env node
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { inflateSync } from "node:zlib";
import { Effect, Schema } from "effect";
import { visibleKeyboardFrame } from "@repo/cli";
import headlessRuntime from "../aosp/headless-runtime.json" with { type: "json" };
import heliBoard from "../aosp/heliboard/heliboard-pin.json" with { type: "json" };
import { NATIVE_SUITE_APKS } from "./native-suite-apks.ts";

const pauseMs = (ms: number): Promise<void> => Effect.runPromise(Effect.sleep(ms));

/** Parsed command-line options for the Cuttlefish Alpha NEXT E2E runner. */
export interface CuttlefishE2eOptions {
  readonly serial: string;
  readonly outDir: string;
  readonly adbPath: string;
  readonly askInput: boolean;
  readonly nativeFirstBoot: boolean;
  readonly skipLocalSelfTest: boolean;
  readonly dryRun: boolean;
  readonly help: boolean;
  readonly minVersionCode: number;
  readonly timeoutMs: number;
}

/** Suite app entry read from `apps/app/android/suite/apps.json`. */
export interface SuiteAppDef {
  readonly id: string;
  readonly view: string | null;
  readonly surface: "overlay" | "app";
  readonly applicationId: string;
  readonly label: string;
  readonly defaultRoles: readonly string[];
  readonly imageOnly: boolean;
}

/** Parsed package metadata from `dumpsys package` and `pm path`. */
export interface PackageFacts {
  readonly packageName: string;
  readonly versionCode: number | null;
  readonly uid: number | null;
  readonly codePath: string | null;
  readonly certSha256: string | null;
  readonly isProductApp: boolean;
}

/** Pure PNG pixel-entropy and non-blank analysis receipt. */
export interface PngAnalysis {
  readonly name: string;
  readonly path: string;
  readonly width: number;
  readonly height: number;
  readonly sizeBytes: number;
  readonly lumaStdDev: number;
  readonly distinctColorBuckets: number;
  readonly nonBlank: boolean;
}

/** Pixel transparency analysis for the top half of an Ask Alpha overlay screenshot. */
export interface PngOverlayTransparency {
  readonly width: number;
  readonly height: number;
  readonly topHalfSamples: number;
  readonly topHalfMeanLuma: number;
  readonly topHalfNearWhiteRatio: number;
  readonly topHalfDistinctBuckets: number;
  readonly transparentOverBackdrop: boolean;
}

/** Parsed visibility and geometry state of the Ask Alpha overlay window in `dumpsys window windows`. */
export interface VoiceOverlayWindowState {
  readonly present: boolean;
  readonly visible: boolean;
  readonly matchedWindows: readonly string[];
  readonly frame: readonly [number, number, number, number] | null;
  readonly centerX: number | null;
  readonly centerY: number | null;
  readonly pillVisible: boolean;
  readonly sheetVisible: boolean;
}

/** Parsed interactive or text node from `uiautomator dump` XML. */
export interface UiNode {
  readonly text: string;
  readonly packageName: string;
  readonly contentDesc: string;
  readonly hint: string;
  readonly resourceId: string;
  readonly className: string;
  readonly clickable: boolean;
  readonly scrollable: boolean;
  readonly editable: boolean;
  readonly bounds: readonly [number, number, number, number];
  readonly centerX: number;
  readonly centerY: number;
}

/** Parsed cross-UID Binder IPC and crash check for one thin app launch. */
export interface ThinAppLaunchVerdict {
  readonly appId: string;
  readonly packageName: string;
  readonly coreUid: number | null;
  readonly appUid: number | null;
  readonly distinctUid: boolean;
  readonly launchLogged: boolean;
  readonly coreSignatureMatch: boolean;
  readonly prefsConnected: boolean;
  readonly brokerBound: boolean;
  readonly brokerCallerSeen: boolean;
  readonly ipcPassed: boolean;
  readonly hasCrash: boolean;
  readonly passed: boolean;
}

/** Parsed third-party accessibility observation and Settings refusal telemetry. */
export interface ControlTelemetryResult {
  readonly serviceConnected: boolean;
  readonly targetPackage: string;
  readonly observedNodes: number;
  readonly refusedSettings: boolean;
  readonly settingsObservedZeroNodes: boolean;
  readonly settingsLeakedNodes: boolean;
  readonly selfOverlayCounted: boolean;
  readonly failures: readonly string[];
  readonly passed: boolean;
}

/** Parsed result of a single `AlphaLocalSelfTestReceiver` stage report. */
export interface SelfTestStageReceipt {
  readonly requestedStage: string;
  readonly ok: boolean;
  readonly voiceOk: boolean;
  readonly llmOk: boolean;
  readonly agentOk: boolean;
  readonly embeddingPresent: boolean;
  readonly embeddingOk: boolean;
  readonly embeddingDims: number;
  readonly raw: Readonly<Record<string, unknown>>;
}

/** Parsed crash, ANR, and tombstone audit result. */
export interface CrashAuditResult {
  readonly fatalExceptions: readonly string[];
  readonly alphaAnrs: readonly string[];
  readonly newTombstones: readonly string[];
  readonly passed: boolean;
}

/** Outcome of one standalone thin app check and app-specific interaction. */
export interface AppInteractionOutcome {
  readonly id: string;
  readonly view: string;
  readonly packageName: string;
  readonly label: string;
  readonly activity: string | null;
  readonly uid: number | null;
  readonly distinctUid: boolean;
  readonly resumedPackage: string | null;
  readonly resumedOk: boolean;
  readonly ipcPassed: boolean;
  readonly hasCrash: boolean;
  readonly interactionSummary: string;
  readonly interactionOk: boolean;
  readonly screenshots: readonly PngAnalysis[];
  readonly ok: boolean;
  readonly failures: readonly string[];
}

/** Outcome of one top-level verification stage. */
export interface StageOutcome {
  readonly stage: string;
  readonly ok: boolean;
  readonly skipped: boolean;
  readonly durationMs: number;
  readonly summary: string;
  readonly details: Readonly<Record<string, unknown>>;
  readonly failures: readonly string[];
}

/** Complete JSON report emitted at `<out>/cuttlefish-e2e-report.json`. */
export interface CuttlefishE2eReport {
  readonly schemaVersion: 1;
  readonly startedAt: string;
  readonly finishedAt: string;
  readonly serial: string;
  readonly outDir: string;
  readonly ok: boolean;
  readonly stages: readonly StageOutcome[];
  readonly screenshots: readonly PngAnalysis[];
  readonly contactSheetHtml: string | null;
  readonly contactSheetPng: string | null;
  readonly failures: readonly string[];
}

const SCRIPT_DIR = dirname(fileURLToPath(import.meta.url));
const APP_DIR = resolve(SCRIPT_DIR, "..");
const SUITE_REGISTRY_PATH = join(APP_DIR, "android/suite/apps.json");

const CORE_PACKAGE = "ai.alphacompute.alphaphone";
const NAVIGATION_MODE = "cmd overlay lookup --user current android android:integer/config_navBarInteractionMode";
const CONTROL_BRIDGE_PACKAGE = "ai.alphacompute.controlbridge";
const CONTROL_BRIDGE_SERVICE = "ai.alphacompute.control.AlphaControlBridgeService";
const ACCESSIBILITY_COMPONENT = "ai.alphacompute.alphaphone/ai.alphacompute.control.AlphaAccessibilityService";
const SELF_TEST_RECEIVER = "ai.alphacompute.alphaphone/.AlphaLocalSelfTestReceiver";
const SELF_TEST_ACTION = "ai.alphacompute.action.LOCAL_SELF_TEST";
const SELF_TEST_REPORT_PATH = "/data/user/0/ai.alphacompute.alphaphone/files/local-self-test-last.json";
const SHARED_PREFS_DEVICE_PATH = "/data/user/0/ai.alphacompute.alphaphone/shared_prefs/alpha-shared-preferences.xml";
const NODE_BIN_DEVICE_PATH = "/product/priv-app/AlphaPhone/lib/x86_64/libeliza_node.so";

const STOCK_DUPLICATE_PACKAGES: readonly string[] = [
  "com.android.dialer",
  "com.android.messaging",
  "com.android.contacts",
  "com.android.calendar",
  "com.android.deskclock",
  "com.android.camera2",
  "com.android.gallery3d",
  "org.chromium.webview_shell",
  "com.android.quicksearchbox",
];

const FORBIDDEN_LAUNCHER_LABELS = /^(Gallery|Messaging|Search|Alpha Phone|ThreadNetwork.*|SIM Toolkit)$/i;

const EXPECTED_ROLES: readonly { readonly role: string; readonly holder: string; readonly label: string }[] = [
  { role: "android.app.role.HOME", holder: "com.android.launcher3", label: "HOME" },
  { role: "android.app.role.ASSISTANT", holder: CORE_PACKAGE, label: "ASSISTANT" },
  { role: "android.app.role.DIALER", holder: "ai.alphacompute.phone", label: "DIALER" },
  { role: "android.app.role.SMS", holder: "ai.alphacompute.messages", label: "SMS" },
  { role: "android.app.role.BROWSER", holder: "ai.alphacompute.browser", label: "BROWSER" },
];

const THIRD_PARTY_CANDIDATES: readonly { readonly pkg: string; readonly launchCmd: string; readonly fallbackCmd?: string }[] = [
  {
    pkg: "org.mozilla.firefox",
    launchCmd: "am start -W -a android.intent.action.VIEW -d https://example.com -p org.mozilla.firefox",
    fallbackCmd: "am start -W -n org.mozilla.firefox/.App -a android.intent.action.VIEW -d https://example.com",
  },
  { pkg: "com.google.android.calculator", launchCmd: "monkey -p com.google.android.calculator -c android.intent.category.LAUNCHER 1" },
  { pkg: "com.android.calculator2", launchCmd: "monkey -p com.android.calculator2 -c android.intent.category.LAUNCHER 1" },
  { pkg: "com.android.documentsui", launchCmd: "monkey -p com.android.documentsui -c android.intent.category.LAUNCHER 1" },
  { pkg: "org.chromium.webview_shell", launchCmd: "am start -W -n org.chromium.webview_shell/.WebViewBrowserActivity -a android.intent.action.VIEW -d https://example.com" },
  { pkg: "com.android.deskclock", launchCmd: "monkey -p com.android.deskclock -c android.intent.category.LAUNCHER 1" },
];

const USAGE = [
  "Usage: node apps/app/scripts/cuttlefish-e2e.ts --serial <adb-serial> --out <dir> [options]",
  "",
  "Options:",
  "  --serial <addr>            ADB serial (e.g. 127.0.0.1:16520 or 0.0.0.0:6520)",
  "  --out <dir>                Output directory for screenshots, contact sheet, and JSON report",
  "  --adb <path>               Explicit adb binary path (default: auto-detect or 'adb')",
  "  --min-version-code <n>     Minimum expected versionCode for all 19 APKs (default: 711)",
  "  --timeout-ms <ms>          Per-stage self-test poll timeout in ms (default: 240000)",
  "  --native-first-boot        Read-only native userdebug Cuttlefish inventory and defaults (--serial or ANDROID_SERIAL)",
  "  --ask-input                Check the public Alpha launcher’s Send button with the real keyboard open",
  "  --skip-local-self-test     Skip Stage 5 AlphaLocalSelfTestReceiver voice/llm/agent stages",
  "  --dry-run                  Print structured 7-stage execution plan as JSON without calling adb",
  "  --help                     Show this usage text",
].join("\n");

function isRecord(value: unknown): value is Readonly<Record<string, unknown>> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** Resolves the default `adb` binary path from environment or common SDK locations. */
export function resolveDefaultAdbPath(): string {
  const candidates = [
    process.env.ALPHA_ADB_BIN,
    process.env.ANDROID_HOME ? join(process.env.ANDROID_HOME, "platform-tools/adb") : undefined,
    process.env.HOME ? join(process.env.HOME, "Android/Sdk/platform-tools/adb") : undefined,
    "/work/android-sdk/platform-tools/adb",
    "/usr/lib/cuttlefish-common/bin/adb",
  ];
  for (const candidate of candidates) {
    if (candidate && existsSync(candidate)) return candidate;
  }
  return "adb";
}

/** Parses command-line arguments for `cuttlefish-e2e.ts`. */
export function parseCuttlefishCliArgs(argv: readonly string[]): CuttlefishE2eOptions {
  let serial = "";
  let outDir = "";
  let adbPath = resolveDefaultAdbPath();
  let askInput = false;
  let nativeFirstBoot = false;
  let skipLocalSelfTest = false;
  let dryRun = false;
  let help = false;
  let minVersionCode = 711;
  let timeoutMs = 240_000;

  for (let index = 0; index < argv.length; index++) {
    const arg = argv[index] ?? "";
    if (arg === "--help" || arg === "-h") {
      help = true;
      continue;
    }
    if (arg === "--native-first-boot") {
      nativeFirstBoot = true;
      continue;
    }
    if (arg === "--ask-input") {
      askInput = true;
      continue;
    }
    if (arg === "--skip-local-self-test") {
      skipLocalSelfTest = true;
      continue;
    }
    if (arg === "--dry-run") {
      dryRun = true;
      continue;
    }
    const next = argv[index + 1];
    if (next === undefined || next.startsWith("--")) {
      throw new Error(`Missing value for ${arg}`);
    }
    index++;
    switch (arg) {
      case "--serial":
        serial = next.trim();
        break;
      case "--out":
        outDir = resolve(next);
        break;
      case "--adb":
        adbPath = next.trim();
        break;
      case "--min-version-code": {
        const parsed = Number.parseInt(next, 10);
        if (!Number.isInteger(parsed) || parsed <= 0) throw new Error(`Invalid --min-version-code: ${next}`);
        minVersionCode = parsed;
        break;
      }
      case "--timeout-ms": {
        const parsed = Number.parseInt(next, 10);
        if (!Number.isInteger(parsed) || parsed < 5_000) throw new Error(`Invalid --timeout-ms: ${next}`);
        timeoutMs = parsed;
        break;
      }
      default:
        throw new Error(`Unknown argument: ${arg}`);
    }
  }
  if (nativeFirstBoot) {
    if (askInput || skipLocalSelfTest) throw new Error("--native-first-boot cannot run other stages");
    if (!serial) serial = process.env.ANDROID_SERIAL?.trim() ?? "";
  }
  if (!help && !dryRun) {
    if (!serial) throw new Error("--serial is required");
    if (!outDir) throw new Error("--out is required");
  }
  if (!outDir) outDir = resolve("/tmp/alpha-cuttlefish-e2e");
  if (!serial) serial = "127.0.0.1:16520";
  return { serial, outDir, adbPath, askInput, nativeFirstBoot, skipLocalSelfTest, dryRun, help, minVersionCode, timeoutMs };
}

/** Reads the 19-app Alpha NEXT suite manifest from `apps/app/android/suite/apps.json`. */
export function loadSuiteApps(registryPath = SUITE_REGISTRY_PATH): readonly SuiteAppDef[] {
  const raw = JSON.parse(readFileSync(registryPath, "utf8")) as unknown;
  if (!isRecord(raw) || !Array.isArray(raw.apps)) {
    throw new Error(`Invalid suite registry at ${registryPath}`);
  }
  return raw.apps.map((item) => {
    if (!isRecord(item) || typeof item.id !== "string" || typeof item.applicationId !== "string") {
      throw new Error(`Malformed suite entry in ${registryPath}`);
    }
    return {
      id: item.id,
      view: typeof item.view === "string" ? item.view : null,
      surface: item.surface === "overlay" ? "overlay" : "app",
      applicationId: item.applicationId,
      label: typeof item.label === "string" ? item.label : item.id,
      defaultRoles: Array.isArray(item.defaultRoles) ? item.defaultRoles.filter((r): r is string => typeof r === "string") : [],
      imageOnly: item.imageOnly === true,
    };
  });
}

/** Parses `dumpsys package <pkg>` and `pm path <pkg>` into typed package facts. */
export function parsePackageFacts(packageName: string, dumpsysOutput: string, pmPathOutput = ""): PackageFacts {
  const versionMatch = /\bversionCode=(\d+)\b/.exec(dumpsysOutput);
  const uidMatch = /\b(?:userId|appId)=(\d+)\b/.exec(dumpsysOutput);
  const codePathMatch = /\bcodePath=([^\s]+)/.exec(dumpsysOutput);
  const pmPathMatch = /^package:([^\s]+)/m.exec(pmPathOutput);
  const codePath = codePathMatch?.[1] ?? pmPathMatch?.[1] ?? null;

  let certSha256: string | null = null;
  const shaMatch = /(?:sha256|SHA-256|digest)[:=\s]+([0-9a-fA-F]{64})\b/.exec(dumpsysOutput);
  if (shaMatch?.[1]) {
    certSha256 = shaMatch[1].toLowerCase();
  } else {
    const colonSha = /\b([0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){31})\b/.exec(dumpsysOutput);
    if (colonSha?.[1]) {
      certSha256 = colonSha[1].replaceAll(":", "").toLowerCase();
    } else {
      const sigBlock = /signatures=\[([0-9a-fA-F]+)\]/.exec(dumpsysOutput);
      if (sigBlock?.[1]) certSha256 = sigBlock[1].toLowerCase();
    }
  }

  return {
    packageName,
    versionCode: versionMatch?.[1] ? Number.parseInt(versionMatch[1], 10) : null,
    uid: uidMatch?.[1] ? Number.parseInt(uidMatch[1], 10) : null,
    codePath,
    certSha256,
    isProductApp: codePath !== null && (codePath.startsWith("/product/priv-app/") || codePath.startsWith("/product/app/")),
  };
}

/** Checks whether `ls -l` output for an executable native binary has mode `0755` (`-rwxr-xr-x`). */
export function parseFileMode(lsOutput: string): { readonly rawMode: string | null; readonly is0755: boolean } {
  const match = /^([-dlcbps][rwxstST-]{9})/m.exec(lsOutput.trim());
  const rawMode = match?.[1] ?? null;
  return { rawMode, is0755: rawMode === "-rwxr-xr-x" };
}

/** Parses `cmd role get-role-holders --user 0 <role>` output into package names. */
export function parseRoleHolders(output: string): readonly string[] {
  return output
    .split(/[\s,;]+/)
    .map((token) => token.trim())
    .filter((token) => /^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$/.test(token));
}

/** Checks whether `dumpsys webviewupdate` reports an active WebView implementation package. */
export function parseCurrentWebViewPackage(dumpsysWebView: string): string | null {
  const match = /Current WebView package \(name, version\):\s*\(([^,\s)]+)/.exec(dumpsysWebView);
  if (match?.[1] && match[1] !== "null") return match[1];
  return null;
}

/** Checks whether dumped UI nodes show Android's missing-WebView error screen. */
export function hasMissingWebViewError(nodes: readonly UiNode[]): boolean {
  return nodes.some((node) => /requires a webview to work/i.test(`${node.text} ${node.contentDesc}`));
}

/** Escapes text for `adb shell input text`, encoding spaces as `%s`. */
export function formatAdbInputText(text: string): string {
  return text.replace(/ /g, "%s").replace(/["'\\$`&;|<>()]/g, "");
}

/** Parses `pm list packages` output into a set of installed package names. */
export function parseInstalledPackages(pmListOutput: string): ReadonlySet<string> {
  const packages = new Set<string>();
  for (const rawLine of pmListOutput.split(/\r?\n/)) {
    const match = /^package:([a-zA-Z0-9_.]+)$/.exec(rawLine.trim());
    if (match?.[1]) packages.add(match[1]);
  }
  return packages;
}

/** Parses an Android SharedPreferences XML file into a key-to-string value map. */
export function parseSharedPrefsXml(xml: string): ReadonlyMap<string, string> {
  const map = new Map<string, string>();
  for (const match of xml.matchAll(/<string\s+name="([^"]+)"\s*>([\s\S]*?)<\/string>/g)) {
    const key = match[1];
    const value = match[2];
    if (key !== undefined && value !== undefined) {
      map.set(decodeXmlAttr(key), decodeXmlAttr(value));
    }
  }
  return map;
}

/** Finds a UI node whose `resource-id` matches `idSuffix` (either exact or `*:id/<idSuffix>`). */
export function findNodeByResourceId(nodes: readonly UiNode[], idSuffix: string): UiNode | undefined {
  return nodes.find((node) => node.resourceId === idSuffix || node.resourceId.endsWith(`:id/${idSuffix}`));
}

/** Parses `dumpsys window windows` to report visibility, mode (pill vs sheet), and tap bounds for the Ask Alpha overlay. */
export function parseVoiceOverlayWindowState(dumpsysWindows: string): VoiceOverlayWindowState {
  const blocks = dumpsysWindows.split(/(?=^\s*Window #\d+\s+Window\{)/m);
  const matchedWindows: string[] = [];
  let visible = false;
  let pillVisible = false;
  let sheetVisible = false;
  let bestFrame: readonly [number, number, number, number] | null = null;
  let bestPriority = -1;

  for (const block of blocks) {
    const firstLine = (block.split(/\r?\n/, 1)[0] ?? "").trim();
    const isNativeOverlay = /AskAlphaOverlay|AlphaOverlay/i.test(firstLine);
    const isOverlayBlock = isNativeOverlay
      || /VoiceInteractionSession/i.test(firstLine)
      || /mAttrs=[^\n]*\bty=VOICE_INTERACTION\b/.test(block);
    if (!isOverlayBlock) continue;
    matchedWindows.push(firstLine || "AskAlphaOverlay");
    const hasNegativeVisibility = /\bisVisible=false\b|\bisOnScreen=false\b|\bmViewVisibility=0x(?:4|8)\b|\bmHasSurface=false\b/.test(block);
    const hasPositiveVisibility = /\bisVisible=true\b|\bisOnScreen=true\b/.test(block)
      || (/\bmViewVisibility=0x0\b/.test(block) && /\bmHasSurface=true\b/.test(block));
    const hasAnyVisibilityField = /\bisVisible=|\bisOnScreen=|\bmViewVisibility=|\bmHasSurface=/.test(block);
    if (hasNegativeVisibility || (!hasPositiveVisibility && hasAnyVisibilityField)) {
      continue;
    }
    visible = true;
    const frameMatch = /\bframe=\[(\d+),(\d+)\]\[(\d+),(\d+)\]/.exec(block);
    let parsedFrame: readonly [number, number, number, number] | null = null;
    let width = 0;
    let height = 0;
    if (frameMatch?.[1] && frameMatch[2] && frameMatch[3] && frameMatch[4]) {
      const left = Number.parseInt(frameMatch[1], 10);
      const top = Number.parseInt(frameMatch[2], 10);
      const right = Number.parseInt(frameMatch[3], 10);
      const bottom = Number.parseInt(frameMatch[4], 10);
      if (right > left && bottom > top) {
        parsedFrame = [left, top, right, bottom];
        width = right - left;
        height = bottom - top;
      }
    }
    const isFill = /\(fillxfill\)/.test(block);
    const isWrap = /\(wrapxwrap\)/.test(block);
    const isSheet = isFill || (height >= 400 && width >= 400);
    const isPill = !isSheet && (isWrap || (height > 0 && height < 300));
    if (isSheet) sheetVisible = true;
    if (isPill) pillVisible = true;
    const priority = isNativeOverlay ? 2 : 1;
    if (parsedFrame !== null && priority > bestPriority) {
      bestFrame = parsedFrame;
      bestPriority = priority;
    }
  }

  return {
    present: matchedWindows.length > 0,
    visible,
    matchedWindows,
    frame: bestFrame,
    centerX: bestFrame ? Math.round((bestFrame[0] + bestFrame[2]) / 2) : null,
    centerY: bestFrame ? Math.round((bestFrame[1] + bestFrame[3]) / 2) : null,
    pillVisible,
    sheetVisible,
  };
}

/** Parses `cmd package resolve-activity --brief` output into its `package/component` identifier. */
export function parseResolvedActivityComponent(resolveOutput: string): string | null {
  for (const rawLine of resolveOutput.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (/^[a-zA-Z0-9_.]+\/[a-zA-Z0-9_.$]+$/.test(line)) return line;
  }
  return null;
}

/** Extracts the foreground resumed package name from `dumpsys activity activities`. */
export function parseTopResumedPackage(dumpsysActivities: string): string | null {
  const patterns = [
    /topResumedActivity=ActivityRecord\{[^}]*\s([a-zA-Z0-9_.]+)\/[^\s}]+/,
    /mResumedActivity:\s*ActivityRecord\{[^}]*\s([a-zA-Z0-9_.]+)\/[^\s}]+/,
    /ResumedActivity:\s*ActivityRecord\{[^}]*\s([a-zA-Z0-9_.]+)\/[^\s}]+/,
  ];
  for (const pattern of patterns) {
    const match = pattern.exec(dumpsysActivities);
    if (match?.[1]) return match[1];
  }
  return null;
}

/** Parses `wm size` output into screen width and height in pixels. */
export function parseDisplaySize(wmSizeOutput: string): { readonly width: number; readonly height: number } {
  const overrideMatch = /Override size:\s*(\d+)x(\d+)/.exec(wmSizeOutput);
  const physicalMatch = /Physical size:\s*(\d+)x(\d+)/.exec(wmSizeOutput);
  const picked = overrideMatch ?? physicalMatch;
  if (picked?.[1] && picked[2]) {
    return { width: Number.parseInt(picked[1], 10), height: Number.parseInt(picked[2], 10) };
  }
  return { width: 720, height: 1280 };
}

/** Parses `cmd package query-activities --brief` into a package-to-component map. */
export function parseLauncherComponentMap(queryOutput: string): ReadonlyMap<string, string> {
  const map = new Map<string, string>();
  for (const rawLine of queryOutput.split(/\r?\n/)) {
    const line = rawLine.trim();
    const match = /^([a-zA-Z0-9_.]+)\/([a-zA-Z0-9_.$]+)$/.exec(line);
    if (match?.[1] && match[2] && !map.has(match[1])) {
      map.set(match[1], `${match[1]}/${match[2]}`);
    }
  }
  return map;
}

/** Evaluates thin-app launch, cross-UID Binder IPC, and crash cleanliness from `logcat`. */
export function parseThinAppLaunchLog(
  logcat: string,
  appId: string,
  packageName: string,
  coreUid: number | null,
  appUid: number | null,
): ThinAppLaunchVerdict {
  const distinctUid = coreUid !== null && appUid !== null && coreUid !== appUid;
  const escapedId = appId.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const escapedPkg = packageName.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const launchRegex = new RegExp(`AlphaThinApp[^\\n]*event=launch\\s+app=${escapedId}\\b[^\\n]*`);
  const launchMatch = launchRegex.exec(logcat);
  const launchLine = launchMatch?.[0] ?? "";
  const launchLogged = launchMatch !== null;
  const coreSignatureMatch = /\bcoreSignatureMatch=true\b/.test(launchLine);
  const prefsConnected = /\bprefsConnected=true\b/.test(launchLine);
  const brokerBound = /\bagentBrokerBound=true\b/.test(launchLine);
  const brokerCallerSeen = new RegExp(`(?:AlphaAgentBroker|AlphaPlatformBroker|AlphaPreferencesProvider)[^\\n]*\\b${escapedPkg}\\b`).test(logcat);
  const hasCrash = new RegExp(`FATAL EXCEPTION[\\s\\S]{0,400}Process:\\s*${escapedPkg}\\b`).test(logcat)
    || new RegExp(`ANR in\\s+${escapedPkg}\\b`).test(logcat);
  const ipcPassed = distinctUid && ((launchLogged && coreSignatureMatch && (prefsConnected || brokerBound)) || brokerCallerSeen);
  const passed = ipcPassed && !hasCrash;
  return {
    appId,
    packageName,
    coreUid,
    appUid,
    distinctUid,
    launchLogged,
    coreSignatureMatch,
    prefsConnected,
    brokerBound,
    brokerCallerSeen,
    ipcPassed,
    hasCrash,
    passed,
  };
}

function decodeXmlAttr(value: string): string {
  return value
    .replaceAll("&quot;", '"')
    .replaceAll("&apos;", "'")
    .replaceAll("&lt;", "<")
    .replaceAll("&gt;", ">")
    .replaceAll("&amp;", "&");
}

/** Parses `uiautomator dump` XML into structured UI nodes with tap centers. */
export function parseUiDumpNodes(xml: string): readonly UiNode[] {
  const nodes: UiNode[] = [];
  const tagRegex = /<node\s+([^>]+?)\/?\s*>/g;
  for (const match of xml.matchAll(tagRegex)) {
    const attrsRaw = match[1] ?? "";
    const attrMap = new Map<string, string>();
    for (const attr of attrsRaw.matchAll(/([a-zA-Z0-9_:-]+)="([^"]*)"/g)) {
      if (attr[1] !== undefined && attr[2] !== undefined) {
        attrMap.set(attr[1], decodeXmlAttr(attr[2]));
      }
    }
    const boundsStr = attrMap.get("bounds") ?? "";
    const bMatch = /\[(\d+),(\d+)\]\[(\d+),(\d+)\]/.exec(boundsStr);
    if (!bMatch?.[1] || !bMatch[2] || !bMatch[3] || !bMatch[4]) continue;
    const left = Number.parseInt(bMatch[1], 10);
    const top = Number.parseInt(bMatch[2], 10);
    const right = Number.parseInt(bMatch[3], 10);
    const bottom = Number.parseInt(bMatch[4], 10);
    if (right <= left || bottom <= top) continue;
    const className = attrMap.get("class") ?? "";
    nodes.push({
      text: attrMap.get("text") ?? "",
      contentDesc: attrMap.get("content-desc") ?? "",
      hint: attrMap.get("hint") ?? "",
      resourceId: attrMap.get("resource-id") ?? "",
      className,
      packageName: attrMap.get("package") ?? "",
      clickable: attrMap.get("clickable") === "true",
      scrollable: attrMap.get("scrollable") === "true",
      editable: className.endsWith("EditText") || attrMap.get("focusable") === "true" && /edit|input|search/i.test(attrMap.get("resource-id") ?? ""),
      bounds: [left, top, right, bottom],
      centerX: Math.round((left + right) / 2),
      centerY: Math.round((top + bottom) / 2),
    });
  }
  return nodes;
}

/** Parses `AlphaAccessibilityService` and `AlphaControlPolicy` logcat telemetry. */
export function parseControlTelemetry(logcat: string, targetPackage: string, previous?: ControlTelemetryResult): ControlTelemetryResult {
  const serviceConnected = /AlphaAccessibilityService[^\n]*event=connected\b/.test(logcat);
  const refusedSettings = /AlphaControlPolicy[^\n]*event=refuse[ \t]+pkg=com\.android\.settings(?=\s|$)/.test(logcat);
  let observedNodes = 0;
  let settingsObservedZeroNodes = false;
  let settingsLeakedNodes = previous?.settingsLeakedNodes ?? false;
  let selfOverlayCounted = previous?.selfOverlayCounted ?? false;
  for (const match of logcat.matchAll(/AlphaAccessibilityService[^\n]*event=observe[ \t]+pkg=(\S+)([^\n]*)/g)) {
    const pkg = match[1];
    if (pkg === CORE_PACKAGE) selfOverlayCounted = true;
    const nodes = /[ \t]nodes=(\d+)(?=\s|$)/.exec(match[2] ?? "");
    if (!nodes) continue;
    const count = Number(nodes[1]);
    if (pkg === targetPackage) observedNodes = Math.max(observedNodes, count);
    if (pkg === "com.android.settings") {
      if (count === 0) settingsObservedZeroNodes = true;
      else settingsLeakedNodes = true;
    }
  }
  const failures: string[] = [];
  if (observedNodes <= 0) failures.push(`AlphaAccessibilityService observed 0 nodes for ${targetPackage}`);
  if (!refusedSettings) failures.push("AlphaControlPolicy did not log event=refuse for com.android.settings");
  if (!settingsObservedZeroNodes) failures.push("AlphaAccessibilityService did not log nodes=0 for com.android.settings");
  if (settingsLeakedNodes) failures.push("AlphaAccessibilityService exposed nodes for com.android.settings");
  if (selfOverlayCounted) failures.push(`AlphaAccessibilityService counted self-overlay package ${CORE_PACKAGE}`);
  return {
    serviceConnected,
    targetPackage,
    observedNodes,
    refusedSettings,
    settingsObservedZeroNodes,
    settingsLeakedNodes,
    selfOverlayCounted,
    failures,
    passed: failures.length === 0,
  };
}

/** Parses `local-self-test-last.json` written by `AlphaLocalSelfTestReceiver`. */
export function parseSelfTestReport(jsonText: string): SelfTestStageReceipt | null {
  const trimmed = jsonText.trim();
  if (!trimmed) return null;
  let parsed: unknown;
  try {
    parsed = JSON.parse(trimmed);
  } catch {
    return null;
  }
  if (!isRecord(parsed)) return null;
  const llm = isRecord(parsed.llm) ? parsed.llm : {};
  const voice = isRecord(parsed.voice) ? parsed.voice : {};
  const agent = isRecord(parsed.agent) ? parsed.agent : {};
  return {
    requestedStage: typeof parsed.requestedStage === "string" ? parsed.requestedStage : "",
    ok: parsed.ok === true,
    voiceOk: parsed.voiceOk === true || voice.ok === true,
    llmOk: parsed.llmOk === true || llm.ok === true,
    agentOk: parsed.agentOk === true || agent.ok === true,
    embeddingPresent: llm.embeddingPresent === true,
    embeddingOk: llm.embeddingOk === true,
    embeddingDims: typeof llm.embeddingDims === "number" ? llm.embeddingDims : 0,
    raw: parsed,
  };
}

/** Audits logcat for `FATAL EXCEPTION`, Alpha ANRs, and newly created `/data/tombstones`. */
export function parseCrashAudit(
  logcat: string,
  baselineTombstones: readonly string[],
  finalTombstones: readonly string[],
): CrashAuditResult {
  const fatalExceptions: string[] = [];
  const alphaAnrs: string[] = [];
  const lines = logcat.split(/\r?\n/);
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i] ?? "";
    if (line.includes("FATAL EXCEPTION")) {
      const nextLine = lines[i + 1] ?? "";
      fatalExceptions.push(`${line.trim()} | ${nextLine.trim()}`);
    }
    if (/ANR in\s+ai\.alphacompute\b/.test(line)) {
      alphaAnrs.push(line.trim());
    }
  }
  const baseline = new Set(baselineTombstones);
  const newTombstones = finalTombstones.filter((entry) => entry.length > 0 && !baseline.has(entry));
  return {
    fatalExceptions,
    alphaAnrs,
    newTombstones,
    passed: fatalExceptions.length === 0 && alphaAnrs.length === 0 && newTombstones.length === 0,
  };
}

function paethPredictor(a: number, b: number, c: number): number {
  const p = a + b - c;
  const pa = Math.abs(p - a);
  const pb = Math.abs(p - b);
  const pc = Math.abs(p - c);
  if (pa <= pb && pa <= pc) return a;
  if (pb <= pc) return b;
  return c;
}

interface DecodedPngGrid {
  readonly width: number;
  readonly height: number;
  readonly samples: readonly { readonly x: number; readonly y: number; readonly r: number; readonly g: number; readonly b: number }[];
}

function decodePngSamples(png: Buffer): DecodedPngGrid | null {
  if (png.length < 33 || png.readUInt32BE(0) !== 0x89504e47 || png.readUInt32BE(4) !== 0x0d0a1a0a) {
    return null;
  }
  let width = 0;
  let height = 0;
  let bitDepth = 0;
  let colorType = 0;
  const idatChunks: Buffer[] = [];
  let offset = 8;
  while (offset + 12 <= png.length) {
    const length = png.readUInt32BE(offset);
    const chunkType = png.subarray(offset + 4, offset + 8).toString("ascii");
    const dataStart = offset + 8;
    const dataEnd = dataStart + length;
    if (dataEnd + 4 > png.length) break;
    if (chunkType === "IHDR" && length >= 13) {
      width = png.readUInt32BE(dataStart);
      height = png.readUInt32BE(dataStart + 4);
      bitDepth = png[dataStart + 8] ?? 0;
      colorType = png[dataStart + 9] ?? 0;
    } else if (chunkType === "IDAT") {
      idatChunks.push(png.subarray(dataStart, dataEnd));
    } else if (chunkType === "IEND") {
      break;
    }
    offset = dataEnd + 4;
  }
  const channels = colorType === 6 ? 4 : colorType === 2 ? 3 : colorType === 0 ? 1 : colorType === 4 ? 2 : 0;
  if (width <= 0 || height <= 0 || bitDepth !== 8 || channels === 0 || idatChunks.length === 0) {
    return null;
  }
  let raw: Buffer;
  try {
    raw = inflateSync(Buffer.concat(idatChunks));
  } catch {
    return null;
  }
  const stride = width * channels;
  if (raw.length < height * (stride + 1)) {
    return null;
  }
  const previousRow = new Uint8Array(stride);
  const currentRow = new Uint8Array(stride);
  const stepY = Math.max(1, Math.floor(height / 64));
  const stepX = Math.max(1, Math.floor(width / 64));
  const samples: { readonly x: number; readonly y: number; readonly r: number; readonly g: number; readonly b: number }[] = [];

  for (let y = 0; y < height; y++) {
    const rowStart = y * (stride + 1);
    const filterType = raw[rowStart] ?? 0;
    for (let xByte = 0; xByte < stride; xByte++) {
      const filt = raw[rowStart + 1 + xByte] ?? 0;
      const a = xByte >= channels ? (currentRow[xByte - channels] ?? 0) : 0;
      const b = previousRow[xByte] ?? 0;
      const c = xByte >= channels ? (previousRow[xByte - channels] ?? 0) : 0;
      let recon = filt;
      if (filterType === 1) recon = (filt + a) & 0xff;
      else if (filterType === 2) recon = (filt + b) & 0xff;
      else if (filterType === 3) recon = (filt + ((a + b) >> 1)) & 0xff;
      else if (filterType === 4) recon = (filt + paethPredictor(a, b, c)) & 0xff;
      currentRow[xByte] = recon;
    }
    if (y % stepY === 0) {
      for (let x = 0; x < width; x += stepX) {
        const px = x * channels;
        const r = currentRow[px] ?? 0;
        const g = channels >= 3 ? (currentRow[px + 1] ?? 0) : r;
        const b = channels >= 3 ? (currentRow[px + 2] ?? 0) : r;
        samples.push({ x, y, r, g, b });
      }
    }
    previousRow.set(currentRow);
  }
  return { width, height, samples };
}

/** Decodes an 8-bit PNG buffer and checks luminance variance and color buckets to reject blank screenshots. */
export function analyzePngBuffer(png: Buffer, name: string, filePath: string): PngAnalysis {
  const sizeBytes = png.length;
  const decoded = decodePngSamples(png);
  if (!decoded) {
    return { name, path: filePath, width: 0, height: 0, sizeBytes, lumaStdDev: 0, distinctColorBuckets: 0, nonBlank: false };
  }
  const buckets = new Set<number>();
  let lumaSum = 0;
  let lumaSqSum = 0;
  for (const px of decoded.samples) {
    const luma = 0.299 * px.r + 0.587 * px.g + 0.114 * px.b;
    lumaSum += luma;
    lumaSqSum += luma * luma;
    buckets.add(((px.r >> 3) << 10) | ((px.g >> 3) << 5) | (px.b >> 3));
  }
  const sampleCount = decoded.samples.length;
  const mean = sampleCount > 0 ? lumaSum / sampleCount : 0;
  const variance = sampleCount > 0 ? Math.max(0, lumaSqSum / sampleCount - mean * mean) : 0;
  const lumaStdDev = Math.round(Math.sqrt(variance) * 100) / 100;
  const distinctColorBuckets = buckets.size;
  const nonBlank = lumaStdDev >= 2.0 || distinctColorBuckets >= 4;
  return { name, path: filePath, width: decoded.width, height: decoded.height, sizeBytes, lumaStdDev, distinctColorBuckets, nonBlank };
}

/** Verifies the top half of an Ask Alpha overlay screenshot is transparent over the launcher rather than opaque `#FFFFFF`. */
export function analyzeOverlayTopHalfTransparency(png: Buffer): PngOverlayTransparency {
  const decoded = decodePngSamples(png);
  if (!decoded) {
    return {
      width: 0,
      height: 0,
      topHalfSamples: 0,
      topHalfMeanLuma: 255,
      topHalfNearWhiteRatio: 1,
      topHalfDistinctBuckets: 0,
      transparentOverBackdrop: false,
    };
  }
  const topLimit = Math.floor(decoded.height / 2);
  const topSamples = decoded.samples.filter((px) => px.y < topLimit);
  const buckets = new Set<number>();
  let lumaSum = 0;
  let nearWhiteCount = 0;
  for (const px of topSamples) {
    lumaSum += 0.299 * px.r + 0.587 * px.g + 0.114 * px.b;
    if (px.r >= 245 && px.g >= 245 && px.b >= 245) nearWhiteCount++;
    buckets.add(((px.r >> 3) << 10) | ((px.g >> 3) << 5) | (px.b >> 3));
  }
  const count = topSamples.length;
  const topHalfMeanLuma = count > 0 ? Math.round((lumaSum / count) * 100) / 100 : 255;
  const topHalfNearWhiteRatio = count > 0 ? Math.round((nearWhiteCount / count) * 1000) / 1000 : 1;
  const transparentOverBackdrop = count > 0 && topHalfNearWhiteRatio < 0.75 && topHalfMeanLuma < 245;
  return {
    width: decoded.width,
    height: decoded.height,
    topHalfSamples: count,
    topHalfMeanLuma,
    topHalfNearWhiteRatio,
    topHalfDistinctBuckets: buckets.size,
    transparentOverBackdrop,
  };
}

/** Renders a self-contained HTML contact sheet of every captured screenshot and stage verdict. */
export function renderContactSheetHtml(report: CuttlefishE2eReport): string {
  const esc = (value: string) =>
    value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replaceAll('"', "&quot;");
  const cards = report.screenshots.map((shot) => {
    const fileName = shot.path.split("/").pop() ?? shot.name;
    const badgeColor = shot.nonBlank ? "#10b981" : "#ef4444";
    return [
      `<figure style="margin:0;background:#121218;border:1px solid #24242e;border-radius:12px;overflow:hidden;">`,
      `  <img src="${esc(fileName)}" alt="${esc(shot.name)}" style="width:100%;display:block;background:#050505;" />`,
      `  <figcaption style="padding:10px 12px;font-size:12px;color:#e5e7eb;">`,
      `    <div style="display:flex;justify-content:space-between;align-items:center;gap:8px;">`,
      `      <strong>${esc(shot.name)}</strong>`,
      `      <span style="padding:2px 8px;border-radius:999px;background:${badgeColor};color:#050505;font-weight:700;">${shot.nonBlank ? "OK" : "BLANK"}</span>`,
      `    </div>`,
      `    <div style="color:#9ca3af;margin-top:4px;">${String(shot.width)}x${String(shot.height)} · stdDev=${String(shot.lumaStdDev)} · colors=${String(shot.distinctColorBuckets)}</div>`,
      `  </figcaption>`,
      `</figure>`,
    ].join("\n");
  });
  return [
    "<!doctype html>",
    '<html lang="en"><head><meta charset="utf-8" /><title>Alpha NEXT Cuttlefish E2E Contact Sheet</title></head>',
    '<body style="margin:0;padding:24px;background:#050505;color:#f5f5ff;font-family:system-ui,-apple-system,sans-serif;">',
    `  <h1 style="margin:0 0 8px;">Alpha NEXT Cuttlefish E2E (${esc(report.serial)}) — ${report.ok ? "PASS" : "FAIL"}</h1>`,
    `  <p style="margin:0 0 20px;color:#9ca3af;">Screenshots: ${String(report.screenshots.length)} · Stages: ${String(report.stages.length)} · Finished: ${esc(report.finishedAt)}</p>`,
    '  <div style="display:grid;grid-template-columns:repeat(auto-fill,minmax(220px,1fr));gap:16px;">',
    ...cards,
    "  </div>",
    "</body></html>",
    "",
  ].join("\n");
}

/** Builds a dry-run JSON plan enumerating all 7 stages and 19 Alpha NEXT packages without calling `adb`. */
export function buildDryRunPlan(options: CuttlefishE2eOptions, apps: readonly SuiteAppDef[]): Readonly<Record<string, unknown>> {
  if (options.nativeFirstBoot) return { mode: "dry-run", serial: options.serial, stages: ["native-first-boot"], totalSuiteApps: NATIVE_SUITE_APKS.length + 1 };
  if (options.askInput) return { mode: "dry-run", serial: options.serial, stages: ["public-launcher-ask-input"] };
  return {
    schemaVersion: 1,
    mode: "dry-run",
    serial: options.serial,
    outDir: options.outDir,
    adbPath: options.adbPath,
    minVersionCode: options.minVersionCode,
    skipLocalSelfTest: options.skipLocalSelfTest,
    expectedRoles: EXPECTED_ROLES,
    totalSuiteApps: apps.length,
    standaloneApps: apps.filter((entry) => entry.surface === "app").map((entry) => ({
      id: entry.id,
      view: entry.view,
      packageName: entry.applicationId,
      label: entry.label,
    })),
    stages: [
      "1-os-inventory-and-roles",
      "2-launcher3-home-and-drawer",
      "3-all-18-standalone-apps",
      "4-voice-ask-alpha-overlay",
      options.skipLocalSelfTest ? "5-local-self-test (skipped)" : "5-local-self-test",
      "6-third-party-control-and-refusal",
      "7-crash-anr-and-contact-sheet",
    ],
  };
}

interface AdbClient {
  readonly run: (args: readonly string[], timeoutMs?: number) => string;
  readonly shell: (command: string, timeoutMs?: number) => string;
  readonly shellSafe: (command: string, timeoutMs?: number) => string;
  readonly screencap: (name: string) => PngAnalysis;
}

function createAdbClient(options: CuttlefishE2eOptions): AdbClient {
  const run = (args: readonly string[], timeoutMs = 60_000): string =>
    execFileSync(options.adbPath, ["-s", options.serial, ...args], {
      encoding: "utf8",
      maxBuffer: 32 * 1024 * 1024,
      timeout: timeoutMs,
      stdio: ["ignore", "pipe", "pipe"],
    });
  const shell = (command: string, timeoutMs = 60_000): string => run(["shell", command], timeoutMs);
  const shellSafe = (command: string, timeoutMs = 30_000): string => {
    try {
      return shell(command, timeoutMs);
    } catch {
      return "";
    }
  };
  const screencap = (name: string): PngAnalysis => {
    mkdirSync(options.outDir, { recursive: true });
    const outPath = join(options.outDir, name.endsWith(".png") ? name : `${name}.png`);
    const png = execFileSync(options.adbPath, ["-s", options.serial, "exec-out", "screencap", "-p"], {
      maxBuffer: 32 * 1024 * 1024,
      timeout: 30_000,
      stdio: ["ignore", "pipe", "pipe"],
    });
    writeFileSync(outPath, png);
    return analyzePngBuffer(png, name, outPath);
  };
  return { run, shell, shellSafe, screencap };
}

function dumpUiNodes(adb: Pick<AdbClient, "shellSafe">, allWindows = false): readonly UiNode[] {
  const remotePath = "/sdcard/alpha-e2e-uidump.xml";
  adb.shellSafe(`rm -f ${remotePath} && uiautomator dump ${allWindows ? "--windows " : ""}${remotePath}`, 20_000);
  const xml = adb.shellSafe(`cat ${remotePath} && rm -f ${remotePath}`, 15_000);
  return allWindows ? parseAlphaWindowBehindIme(xml) : parseUiDumpNodes(xml);
}

function parseAlphaWindowBehindIme(xml: string): readonly UiNode[] {
  const display = /<display\b[^>]*\bid="0"[^>]*>([\s\S]*?)<\/display>/.exec(xml)?.[1] ?? "";
  const windows = Array.from(display.matchAll(/<hierarchy\b[^>]*>[\s\S]*?<\/hierarchy>/g), ([hierarchy]) => parseUiDumpNodes(hierarchy))
    .filter((nodes) => nodes.some((node) => node.packageName === CORE_PACKAGE));
  return windows.length === 1 ? windows[0] ?? [] : [];
}

/** Reads the focused window, or the single Alpha window on display 0 while the active keyboard owns focus. */
export function readAlphaInputWindow(adb: Pick<AdbClient, "shellSafe">): readonly UiNode[] {
  const focused = dumpUiNodes(adb);
  if (focused.length === 0 || focused.some((node) => node.packageName === CORE_PACKAGE)) return focused;
  const method = adb.shellSafe("dumpsys input_method --user $(am get-current-user) | grep -E '^[[:space:]]*mCurImeId='");
  const imePackage = /^\s*mCurImeId=([^/\s]+)\//m.exec(method)?.[1];
  return imePackage && focused.some((node) => node.packageName === imePackage) ? dumpUiNodes(adb, true) : [];
}

async function dismissPermissionDialogs(adb: AdbClient): Promise<number> {
  let dismissed = 0;
  for (let attempt = 0; attempt < 3; attempt++) {
    const topPkg = parseTopResumedPackage(adb.shellSafe("dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity|ResumedActivity'"));
    if (topPkg !== "com.android.permissioncontroller" && topPkg !== "com.google.android.permissioncontroller") {
      break;
    }
    const nodes = dumpUiNodes(adb);
    const allowBtn = nodes.find((node) =>
      node.clickable && /^(while using the app|allow|allow all|only this time|ok|continue|got it)$/i.test(node.text.trim()),
    );
    if (!allowBtn) break;
    adb.shellSafe(`input tap ${String(allowBtn.centerX)} ${String(allowBtn.centerY)}`);
    dismissed++;
    await pauseMs(700);
  }
  return dismissed;
}

const NATIVE_ROLES = {
  HOME: "com.android.launcher3",
  ASSISTANT: CORE_PACKAGE,
  DIALER: "ai.alphacompute.native.phone",
  SMS: "ai.alphacompute.native.messages",
  BROWSER: "ai.alphacompute.native.browser",
  NOTES: "ai.alphacompute.native.notes",
};

function canonicalComponent(value: string): string {
  return value.replace(/^([\w.]+)\/\./, "$1/$1.");
}

/** Checks the first-boot image policy on a fresh Cuttlefish guest without granting access or collecting notification content. */
export function checkNativeFirstBoot(serial: string, shell: (command: string) => string): StageOutcome {
  const start = Date.now();
  const read = (command: string) => shell(command).trim();
  const port = /^127\.0\.0\.1:(\d{1,5})$/.exec(serial)?.[1];
  if (!port || Number(port) < 1 || Number(port) > 65535) throw new Error("Expected a loopback Cuttlefish serial");
  if (read("getprop ro.product.name") !== "alpha_cf_x86_64_phone"
      || read("getprop ro.product.device") !== "vsoc_x86_64_only"
      || read("getprop ro.build.type") !== "userdebug"
      || !/^Alpha\/alpha_cf_x86_64_phone\/vsoc_x86_64_only:[^\s:]+:userdebug\/test-keys$/.test(read("getprop ro.build.fingerprint"))
      || read("getprop sys.boot_completed") !== "1"
      || read("am get-current-user") !== "0") throw new Error("Expected a booted Alpha Cuttlefish userdebug guest on user 0");

  const checks: Record<string, boolean> = {};
  checks.enforcing = read("getenforce") === "Enforcing";
  const installed = read("cmd package list packages --user 0 -U -f -s | grep -F 'ai.alphacompute.'").split(/\r?\n/);
  const uids = new Set<string>();
  const apps = [
    { applicationId: CORE_PACKAGE, partition: "product", privileged: true, moduleName: "AlphaPhone", apkName: "AlphaPhone.apk" },
    ...NATIVE_SUITE_APKS,
  ];
  for (const app of apps) {
    const apk = `/${app.partition}/${app.privileged ? "priv-app" : "app"}/${app.moduleName}/${app.apkName}`;
    const prefix = `package:${apk}=${app.applicationId} uid:`;
    const rows = installed.filter((line) => line.startsWith(prefix));
    const uid = rows[0]?.slice(prefix.length);
    const matches = rows.length === 1 && uid !== undefined && /^\d+$/.test(uid) && Number(uid) >= 10000 && !uids.has(uid);
    checks[app.moduleName] = matches;
    if (matches) uids.add(uid);
  }
  const packages = parseInstalledPackages(read("cmd package list packages --user 0"));
  checks.stockAppsRemoved = packages.has(CORE_PACKAGE) && STOCK_DUPLICATE_PACKAGES.every(pkg => !packages.has(pkg));
  const launchers = new Set(read("cmd package query-activities --components --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    .split(/\r?\n/).map(line => canonicalComponent(line.trim())));
  const visible = new Set([...launchers].map(component => component.split("/")[0]));
  checks.nativeIcons = NATIVE_SUITE_APKS.every(app => app.launcherActivity === null
    ? !visible.has(app.applicationId)
    : launchers.has(`${app.applicationId}/${app.launcherActivity}`));
  checks.systemIcons = !visible.has(CORE_PACKAGE) && !visible.has("com.android.documentsui")
    && STOCK_DUPLICATE_PACKAGES.every(pkg => !visible.has(pkg));
  checks.documentPicker = parseResolvedActivityComponent(read("cmd package resolve-activity --brief --user 0 -a android.intent.action.OPEN_DOCUMENT -c android.intent.category.OPENABLE -t '*/*'"))
    ?.startsWith("com.android.documentsui/") === true;
  checks.webView = parseCurrentWebViewPackage(read("dumpsys webviewupdate")) === "com.android.webview";
  for (const name of Object.values(headlessRuntime)) {
    const file = `/product/priv-app/AlphaPhone/lib/x86_64/${name}`;
    checks[name] = name === headlessRuntime.resident
      ? parseFileMode(read(`ls -l ${file}`)).is0755
      : read(`test -s ${file} && echo present`) === "present";
  }

  for (const [role, holder] of Object.entries(NATIVE_ROLES)) {
    checks[role] = read(`cmd role get-role-holders --user 0 android.app.role.${role}`) === holder;
  }
  const home = parseResolvedActivityComponent(read("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"));
  checks.launcher = home?.startsWith(`${NATIVE_ROLES.HOME}/`) === true;
  checks.gestureNavigation = read(NAVIGATION_MODE) === "2";
  const secure = (key: string) => read(`settings --user 0 get secure ${key}`);
  const resource = (key: string) => read(`cmd overlay lookup --user 0 android android:string/config_default${key}`);
  const autofill = `${CORE_PACKAGE}/ai.eliza.plugins.passwords.ElizaPasswordAutofillService`;
  checks.lockNotifications = secure("lock_screen_show_notifications") === "1";
  checks.privatePreviewsHidden = secure("lock_screen_allow_private_notifications") === "0";
  checks.assistantDefault = resource("Assistant") === CORE_PACKAGE;
  checks.autofillDefault = resource("AutofillService") === autofill;
  checks.autofillSelected = secure("autofill_service") === autofill;
  checks.dndDefault = resource("DndAccessPackages").split(":").includes(CORE_PACKAGE);
  checks.listenerDefault = resource("ListenerAccessPackages") === CORE_PACKAGE;
  const listener = `${CORE_PACKAGE}/${CORE_PACKAGE}.AlphaNotificationListener`;
  checks.listenerSetting = secure("enabled_notification_listeners").split(":").map(canonicalComponent).includes(listener);
  const approvals = read("dumpsys notification | sed -n '/^    Allowed notification listeners:$/,/^    Has user set:$/p'");
  checks.listenerApproved = approvals.split(/\r?\n/).some((line) => {
    const components = /^\s*(\S+) \(user: 0 isPrimary: true(?: isUserChanged: (?:true|false))?\)$/.exec(line)?.[1];
    return components?.split(":").map(canonicalComponent).includes(listener);
  });
  checks.recognizer = canonicalComponent(secure("voice_recognition_service")) === `${CORE_PACKAGE}/${CORE_PACKAGE}.overlay.AlphaRecognitionService`;
  checks.accessibility = secure("accessibility_enabled") === "1" && secure("enabled_accessibility_services").split(":").includes(ACCESSIBILITY_COMPONENT);
  const methods = read("ime list -a -s").split(/\s+/).map(canonicalComponent);
  const keyboard = heliBoard.release.imeComponent;
  checks.keyboardInstalled = methods.includes(keyboard);
  checks.keyboardSelected = canonicalComponent(secure("default_input_method")) === keyboard;
  checks.keyboardEnabled = read("ime list -s").split(/\s+/).map(canonicalComponent).includes(keyboard);
  checks.keyboardFallback = methods.includes(canonicalComponent(heliBoard.release.fallbackImeComponent));
  checks.dictationInstalled = methods.includes(`${CORE_PACKAGE}/${CORE_PACKAGE}.AlphaKeyboardDictationService`);

  const failures = Object.keys(checks).filter((name) => !checks[name]);
  return {
    stage: "native-first-boot",
    ok: failures.length === 0,
    skipped: false,
    durationMs: Date.now() - start,
    summary: `${Object.keys(checks).length} native first-boot checks, ${failures.length} failed`,
    details: { serial, checks },
    failures,
  };
}

function runStage1OsInventory(
  adb: AdbClient,
  apps: readonly SuiteAppDef[],
  options: CuttlefishE2eOptions,
): { readonly outcome: StageOutcome; readonly coreUid: number | null; readonly uidByPkg: ReadonlyMap<string, number> } {
  const start = Date.now();
  const failures: string[] = [];

  try {
    adb.run(["root"], 20_000);
  } catch {
    adb.shellSafe("true");
  }

  const bootCompleted = adb.shellSafe("getprop sys.boot_completed").trim();
  const productName = adb.shellSafe("getprop ro.product.name").trim();
  const productBrand = adb.shellSafe("getprop ro.product.brand").trim();
  const characteristics = adb.shellSafe("getprop ro.build.characteristics").trim();
  const apiLevel = adb.shellSafe("getprop ro.build.version.sdk").trim();
  const fingerprint = adb.shellSafe("getprop ro.build.fingerprint").trim();

  if (bootCompleted !== "1") failures.push(`sys.boot_completed=${bootCompleted} (expected 1)`);
  if (productName !== "alpha_cf_x86_64_phone") failures.push(`ro.product.name=${productName} (expected alpha_cf_x86_64_phone)`);
  if (productBrand !== "Alpha") failures.push(`ro.product.brand=${productBrand} (expected Alpha)`);

  const packages: PackageFacts[] = [];
  const uidByPkg = new Map<string, number>();
  const certSet = new Set<string>();
  const seenUids = new Map<number, string>();

  for (const app of apps) {
    const dumpsys = adb.shellSafe(`dumpsys package ${app.applicationId}`);
    const pmPath = adb.shellSafe(`pm path ${app.applicationId}`);
    const facts = parsePackageFacts(app.applicationId, dumpsys, pmPath);
    packages.push(facts);
    if (!facts.isProductApp) failures.push(`${app.applicationId} not preinstalled in /product/{priv-app,app} (codePath=${String(facts.codePath)})`);
    if (facts.versionCode === null || facts.versionCode < options.minVersionCode) {
      failures.push(`${app.applicationId} versionCode=${String(facts.versionCode)} < ${String(options.minVersionCode)}`);
    }
    if (facts.uid === null) {
      failures.push(`${app.applicationId} missing UID`);
    } else {
      uidByPkg.set(app.applicationId, facts.uid);
      const conflict = seenUids.get(facts.uid);
      if (conflict) failures.push(`${app.applicationId} shares UID ${String(facts.uid)} with ${conflict}`);
      else seenUids.set(facts.uid, app.applicationId);
    }
    if (facts.certSha256) certSet.add(facts.certSha256);
  }
  if (certSet.size > 1) {
    failures.push(`Suite APKs have ${String(certSet.size)} distinct signer certificates (expected 1)`);
  }

  const nodeLs = adb.shellSafe(`ls -l ${NODE_BIN_DEVICE_PATH}`);
  const nodeMode = parseFileMode(nodeLs);
  if (!nodeMode.is0755) {
    failures.push(`${NODE_BIN_DEVICE_PATH} mode=${String(nodeMode.rawMode)} (expected -rwxr-xr-x)`);
  }

  const rolesObserved: Record<string, readonly string[]> = {};
  for (const spec of EXPECTED_ROLES) {
    const holders = parseRoleHolders(adb.shellSafe(`cmd role get-role-holders --user 0 ${spec.role}`));
    rolesObserved[spec.label] = holders;
    if (!holders.includes(spec.holder)) {
      failures.push(`Role ${spec.label} holders=[${holders.join(",")}] (expected ${spec.holder})`);
    }
  }
  const resolvedHome = parseResolvedActivityComponent(
    adb.shellSafe("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"),
  );
  if (!resolvedHome || !resolvedHome.startsWith("com.android.launcher3/")) {
    failures.push(`HOME intent resolved to ${String(resolvedHome)} (expected com.android.launcher3/* without ResolverActivity)`);
  }

  const bridgePath = adb.shellSafe(`pm path ${CONTROL_BRIDGE_PACKAGE}`).trim();
  const bridgePkgDump = adb.shellSafe(`dumpsys package ${CONTROL_BRIDGE_PACKAGE}`);
  const bridgeServices = adb.shellSafe(`dumpsys activity services ${CONTROL_BRIDGE_PACKAGE}`);
  const bridgeInstalled = bridgePath.includes("/system_ext/priv-app/") || bridgePath.includes("/product/priv-app/");
  const bridgeDeclared = bridgePkgDump.includes(CONTROL_BRIDGE_SERVICE);
  const bridgeRunning = bridgeServices.includes(CONTROL_BRIDGE_SERVICE);
  if (!bridgeInstalled || !bridgeDeclared) {
    failures.push(`AlphaControlBridge not preinstalled properly (path=${bridgePath})`);
  }

  const navigationMode = adb.shellSafe(NAVIGATION_MODE).trim();
  if (Number(navigationMode) !== 2) {
    failures.push(`Effective Android navigation mode is ${navigationMode || "unreadable"} (expected gestures)`);
  }

  const enabledA11yServices = adb.shellSafe("settings get secure enabled_accessibility_services").trim();
  const a11ySettingFlag = adb.shellSafe("settings get secure accessibility_enabled").trim();
  const a11yDump = adb.shellSafe("dumpsys accessibility");
  const a11yAutoEnabled = enabledA11yServices.includes(ACCESSIBILITY_COMPONENT) && a11ySettingFlag === "1";
  const a11yEnabled = a11yAutoEnabled && a11yDump.includes("AlphaAccessibilityService");
  if (!a11yEnabled) {
    failures.push(
      `AlphaAccessibilityService was not auto-enabled & bound on first boot (flag=${a11ySettingFlag}, services=${enabledA11yServices})`,
    );
  }

  const installedPackages = parseInstalledPackages(adb.shellSafe("pm list packages"));
  const presentStockDuplicates = STOCK_DUPLICATE_PACKAGES.filter((pkg) => installedPackages.has(pkg));
  if (presentStockDuplicates.length > 0) {
    failures.push(`Stock duplicate packages still installed: [${presentStockDuplicates.join(", ")}]`);
  }

  const launcherComponents = parseLauncherComponentMap(
    adb.shellSafe("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER"),
  );
  const coreHasLauncherIcon = launcherComponents.has(CORE_PACKAGE);
  if (coreHasLauncherIcon) {
    failures.push(`${CORE_PACKAGE} still exposes a CATEGORY_LAUNCHER icon (${String(launcherComponents.get(CORE_PACKAGE))})`);
  }

  const webViewPackage = parseCurrentWebViewPackage(adb.shellSafe("dumpsys webviewupdate"));
  if (webViewPackage !== "com.android.webview") {
    failures.push(`WebViewUpdateService current package=${String(webViewPackage)} (expected com.android.webview automatically on first boot)`);
  }

  const ok = failures.length === 0;
  return {
    coreUid: uidByPkg.get(CORE_PACKAGE) ?? null,
    uidByPkg,
    outcome: {
      stage: "1-os-inventory-and-roles",
      ok,
      skipped: false,
      durationMs: Date.now() - start,
      summary: ok
        ? `OS=${productName} API=${apiLevel} apks=19/19 distinctUids=${String(seenUids.size)} node0755=true roles=5/5 navMode=2 stockDupes=0 coreLauncherIcon=false home=${String(resolvedHome)} webview=${String(webViewPackage)} bridgeInstalled=true a11yAutoEnabled=true`
        : `${String(failures.length)} OS/inventory/role check(s) failed`,
      details: {
        bootCompleted,
        productName,
        productBrand,
        characteristics,
        apiLevel,
        fingerprint,
        packageCount: packages.length,
        distinctUidCount: seenUids.size,
        uniqueSignerCount: certSet.size,
        nodeBinaryMode: nodeMode.rawMode,
        navigationMode,
        presentStockDuplicates,
        coreHasLauncherIcon,
        webViewPackage,
        resolvedHome,
        rolesObserved,
        controlBridge: { bridgePath, bridgeDeclared, bridgeRunning },
        accessibilityAutoEnabled: a11yAutoEnabled,
        accessibilityEnabled: a11yEnabled,
      },
      failures,
    },
  };
}

async function runStage2Launcher3(
  adb: AdbClient,
  apps: readonly SuiteAppDef[],
  display: { readonly width: number; readonly height: number },
  screenshots: PngAnalysis[],
): Promise<StageOutcome> {
  const start = Date.now();
  const failures: string[] = [];

  adb.shellSafe("input keyevent KEYCODE_WAKEUP && wm dismiss-keyguard && input keyevent KEYCODE_HOME");
  await pauseMs(1500);
  await dismissPermissionDialogs(adb);
  adb.shellSafe("input keyevent KEYCODE_HOME");
  await pauseMs(1400);

  const resumedHome = parseTopResumedPackage(adb.shellSafe("dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity|ResumedActivity'"));
  if (resumedHome !== "com.android.launcher3") {
    failures.push(`Expected com.android.launcher3 resumed on HOME, got ${String(resumedHome)}`);
  }

  const standaloneLabels = apps.filter((entry) => entry.surface === "app").map((entry) => entry.label);
  const homeNodes = await pollUiNodes(
    adb,
    (list) => {
      const labels = list.map((node) => (node.text || node.contentDesc).trim()).filter((label) => label.length > 0);
      return standaloneLabels.filter((label) => labels.some((seen) => seen.toLowerCase() === label.toLowerCase())).length >= 12;
    },
    6000,
    500,
  );
  const homeLabels = homeNodes.map((node) => (node.text || node.contentDesc).trim()).filter((label) => label.length > 0);
  const matchedHomeLabels = standaloneLabels.filter((label) =>
    homeLabels.some((seen) => seen.toLowerCase() === label.toLowerCase()),
  );
  const homeOverlayWindow = await pollVoiceOverlayState(adb, (state) => state.pillVisible, 6000, 400);
  const homePillVisible = homeOverlayWindow.pillVisible;
  if (matchedHomeLabels.length < 12) {
    failures.push(`Launcher3 Home screen="0" showed only ${String(matchedHomeLabels.length)}/18 Alpha apps ([${matchedHomeLabels.join(", ")}])`);
  }
  if (!homePillVisible) {
    failures.push(`Native AskAlphaOverlay pill not visible on Home screen (visible=${String(homeOverlayWindow.visible)}, pill=${String(homeOverlayWindow.pillVisible)}, frame=${JSON.stringify(homeOverlayWindow.frame)})`);
  }

  const homeShot = adb.screencap("01-launcher3-home.png");
  screenshots.push(homeShot);
  if (!homeShot.nonBlank) failures.push("01-launcher3-home.png appears blank");

  const drawerSwipeX = Math.round(display.width * 0.78);
  const startY = Math.round(display.height * 0.80);
  const endY = Math.round(display.height * 0.20);
  adb.shellSafe(`input swipe ${String(drawerSwipeX)} ${String(startY)} ${String(drawerSwipeX)} ${String(endY)} 220`);
  await pauseMs(1400);

  let drawerNodes = dumpUiNodes(adb);
  if (!drawerNodes.some((node) => /search apps/i.test(nodeLabel(node)))) {
    adb.shellSafe("input keyevent 284");
    await pauseMs(1400);
    drawerNodes = dumpUiNodes(adb);
  }
  const drawerLabels = drawerNodes
    .map((node) => (node.text || node.contentDesc).trim())
    .filter((label) => label.length > 0);
  const expectedLabels = ["Notes", "Browser", "Calendar", "Clock", "Phone", "Messages", "Alpha Settings"];
  const matchedLabels = expectedLabels.filter((label) => drawerLabels.some((seen) => seen.toLowerCase().includes(label.toLowerCase())));
  if (matchedLabels.length < 5) {
    failures.push(`Launcher3 drawer showed only ${String(matchedLabels.length)} expected Alpha labels ([${matchedLabels.join(",")}])`);
  }

  const forbiddenSeen = drawerLabels.filter((label) => FORBIDDEN_LAUNCHER_LABELS.test(label));
  if (forbiddenSeen.length > 0) {
    failures.push(`Forbidden stock/clutter icons appeared in Launcher3 drawer: [${[...new Set(forbiddenSeen)].join(", ")}]`);
  }

  const firefoxInstalled = parseInstalledPackages(adb.shellSafe("pm list packages org.mozilla.firefox")).has("org.mozilla.firefox");
  const firefoxInDrawer = drawerLabels.some((label) => /^firefox$/i.test(label));
  if (firefoxInstalled && !firefoxInDrawer) {
    failures.push("Installed third-party app Firefox did not appear in Launcher3 drawer");
  }

  const drawerShot = adb.screencap("02-launcher3-drawer.png");
  screenshots.push(drawerShot);
  if (!drawerShot.nonBlank) failures.push("02-launcher3-drawer.png appears blank");

  adb.shellSafe("input keyevent KEYCODE_HOME");
  await pauseMs(700);

  const ok = failures.length === 0;
  return {
    stage: "2-launcher3-home-and-drawer",
    ok,
    skipped: false,
    durationMs: Date.now() - start,
    summary: ok
      ? `Launcher3 4x5 Home showed ${String(matchedHomeLabels.length)}/18 Alpha apps + floating pill; drawer clean (0 forbidden, firefox=${String(firefoxInDrawer)})`
      : `${String(failures.length)} Launcher3 check(s) failed`,
    details: {
      resumedHome,
      matchedHomeLabels,
      homePillVisible,
      drawerNodeCount: drawerNodes.length,
      matchedLabels,
      forbiddenSeen,
      firefoxInstalled,
      firefoxInDrawer,
      homeShot,
      drawerShot,
    },
    failures,
  };
}

function nodeLabel(node: UiNode): string {
  return `${node.text} ${node.contentDesc} ${node.hint}`.trim();
}

function allUiText(nodes: readonly UiNode[]): string {
  return nodes.map(nodeLabel).filter((text) => text.length > 0).join(" ");
}

function findNodeMatching(nodes: readonly UiNode[], pattern: RegExp, preferClickable = true): UiNode | undefined {
  if (preferClickable) {
    const clickable = nodes.find((node) => node.clickable && pattern.test(nodeLabel(node)));
    if (clickable) return clickable;
  }
  return nodes.find((node) => pattern.test(nodeLabel(node)));
}

async function pollUiNodes(
  adb: AdbClient,
  predicate: (nodes: readonly UiNode[]) => boolean,
  timeoutMs = 5000,
  intervalMs = 500,
  read: (device: AdbClient) => readonly UiNode[] = dumpUiNodes,
): Promise<readonly UiNode[]> {
  const deadline = Date.now() + timeoutMs;
  let last: readonly UiNode[] = [];
  while (Date.now() < deadline) {
    last = read(adb);
    if (predicate(last)) return last;
    await pauseMs(intervalMs);
  }
  return last;
}

async function tapNode(adb: AdbClient, node: UiNode, waitMs = 800): Promise<void> {
  adb.shellSafe(`input tap ${String(node.centerX)} ${String(node.centerY)}`);
  await pauseMs(waitMs);
}

async function clearAndTypeText(adb: AdbClient, text: string): Promise<void> {
  adb.shellSafe("input keycombination 113 29");
  await pauseMs(150);
  adb.shellSafe("input keyevent 67");
  await pauseMs(150);
  adb.shellSafe(`input text "${formatAdbInputText(text)}"`);
  await pauseMs(500);
}

function pointInsideFrame(x: number, y: number, frame: readonly [number, number, number, number] | null): boolean {
  if (!frame) return false;
  return x >= frame[0] && x <= frame[2] && y >= frame[1] && y <= frame[3];
}

function nodeContainsBounds(outer: readonly [number, number, number, number], inner: readonly [number, number, number, number]): boolean {
  return outer[0] <= inner[0] && outer[1] <= inner[1] && outer[2] >= inner[2] && outer[3] >= inner[3];
}

/** Resolves a safe tap coordinate for an onboarding button, using its enclosing clickable container and avoiding the floating pill. */
export function resolveOnboardingTapTarget(
  nodes: readonly UiNode[],
  targetNode: UiNode,
  pillFrame: readonly [number, number, number, number] | null,
): { readonly x: number; readonly y: number } | null {
  let container = targetNode;
  if (!targetNode.clickable) {
    const enclosing = nodes
      .filter((candidate) => candidate.clickable && nodeContainsBounds(candidate.bounds, targetNode.bounds))
      .sort((a, b) => ((a.bounds[2] - a.bounds[0]) * (a.bounds[3] - a.bounds[1])) - ((b.bounds[2] - b.bounds[0]) * (b.bounds[3] - b.bounds[1])));
    if (enclosing[0]) container = enclosing[0];
  }
  const tapY = container.centerY;
  if (!pointInsideFrame(container.centerX, tapY, pillFrame)) {
    return { x: container.centerX, y: tapY };
  }
  const width = container.bounds[2] - container.bounds[0];
  const inset = Math.min(40, Math.max(8, Math.floor(width / 6)));
  const leftEdge = container.bounds[0] + inset;
  const rightEdge = container.bounds[2] - inset;
  if (leftEdge < container.bounds[2] && !pointInsideFrame(leftEdge, tapY, pillFrame)) {
    return { x: leftEdge, y: tapY };
  }
  if (rightEdge > container.bounds[0] && !pointInsideFrame(rightEdge, tapY, pillFrame)) {
    return { x: rightEdge, y: tapY };
  }
  return null;
}

/** Extracts the submitted prompt and completed non-error assistant reply for the current Ask Alpha overlay turn. */
export function extractCompletedOverlayReply(
  msgTexts: readonly string[],
  promptText: string,
  baselineCount: number,
): { readonly promptSubmitted: boolean; readonly thinking: boolean; readonly replyText: string | null } {
  const freshTexts = msgTexts.slice(Math.max(0, baselineCount));
  const promptNeedle = promptText.trim().toLowerCase();
  let lastPromptIdx = -1;
  for (let i = 0; i < freshTexts.length; i++) {
    const entry = freshTexts[i]?.trim().toLowerCase() ?? "";
    if (entry.includes(promptNeedle)) lastPromptIdx = i;
  }
  if (lastPromptIdx < 0) {
    return { promptSubmitted: false, thinking: false, replyText: null };
  }
  const afterPrompt = freshTexts.slice(lastPromptIdx + 1).map((entry) => entry.trim()).filter((entry) => entry.length > 0);
  const thinking = afterPrompt.some((entry) => /^thinking\.{0,3}$/i.test(entry));
  if (thinking) {
    return { promptSubmitted: true, thinking: true, replyText: null };
  }
  const validReplies = afterPrompt.filter((entry) =>
    entry.toLowerCase() !== promptNeedle
    && !/alpha returned status \d+|could not complete that turn|could not reach alpha|starting up\. try again/i.test(entry)
    && entry.length >= 6,
  );
  return {
    promptSubmitted: true,
    thinking: false,
    replyText: validReplies.length > 0 ? (validReplies[validReplies.length - 1] ?? null) : null,
  };
}

async function dismissOnboardingDialogs(adb: AdbClient): Promise<number> {
  let dismissed = 0;
  for (let attempt = 0; attempt < 8; attempt++) {
    const overlay = readVoiceOverlayState(adb);
    if (overlay.sheetVisible) {
      await collapseNativeSheetToPill(adb);
    }
    const nodes = dumpUiNodes(adb);
    if (/example domain/i.test(allUiText(nodes))) break;
    const skipBtn = findNodeMatching(
      nodes,
      /^(not now|skip|start browsing|no thanks|dismiss|maybe later|close|got it|continue|cancel)$/i,
      true,
    );
    if (!skipBtn) break;
    const pillFrame = readVoiceOverlayState(adb).frame;
    const target = resolveOnboardingTapTarget(nodes, skipBtn, pillFrame);
    if (!target) break;
    adb.shellSafe(`input tap ${String(target.x)} ${String(target.y)}`);
    await pauseMs(1200);
    dismissed++;
  }
  if (readVoiceOverlayState(adb).sheetVisible) {
    await collapseNativeSheetToPill(adb);
  }
  return dismissed;
}

async function interactBrowser(
  adb: AdbClient,
  app: SuiteAppDef,
  screenshots: PngAnalysis[],
): Promise<{ readonly summary: string; readonly ok: boolean; readonly extraShots: readonly PngAnalysis[] }> {
  adb.shellSafe(`am start -W -a android.intent.action.VIEW -d https://example.com -p ${app.applicationId}`, 30_000);
  const nodes = await pollUiNodes(
    adb,
    (list) => /example\.com|example domain/i.test(allUiText(list)),
    10_000,
    700,
  );
  const combined = allUiText(nodes);
  const sawExample = /example\.com|example domain/i.test(combined);
  const shot = adb.screencap("app-browser-url.png");
  screenshots.push(shot);
  return {
    summary: `ACTION_VIEW https://example.com rendered=${String(sawExample)} nonBlank=${String(shot.nonBlank)}`,
    ok: sawExample && shot.nonBlank,
    extraShots: [shot],
  };
}

function readAlphaSharedPrefs(adb: AdbClient): ReadonlyMap<string, string> {
  return parseSharedPrefsXml(adb.shellSafe(`cat ${SHARED_PREFS_DEVICE_PATH} 2>/dev/null`));
}

async function pollSharedPrefValue(
  adb: AdbClient,
  key: string,
  expected: string,
  timeoutMs = 5000,
): Promise<ReadonlyMap<string, string>> {
  const deadline = Date.now() + timeoutMs;
  let last = readAlphaSharedPrefs(adb);
  while (Date.now() < deadline) {
    if (last.get(key) === expected) return last;
    await pauseMs(400);
    last = readAlphaSharedPrefs(adb);
  }
  return last;
}

async function interactSettings(
  adb: AdbClient,
  screenshots: PngAnalysis[],
): Promise<{ readonly summary: string; readonly ok: boolean; readonly extraShots: readonly PngAnalysis[] }> {
  const topNodes = await pollUiNodes(adb, (list) => findNodeMatching(list, /\baccount\b/i) !== undefined, 5000, 500);
  const accountRow = findNodeMatching(topNodes, /^account$/i) ?? findNodeMatching(topNodes, /\baccount\b/i);
  if (!accountRow) {
    const fallbackShot = adb.screencap("app-settings-account.png");
    screenshots.push(fallbackShot);
    return {
      summary: `Account row not found in Settings (${String(topNodes.length)} nodes)`,
      ok: false,
      extraShots: [fallbackShot],
    };
  }
  await tapNode(adb, accountRow, 1200);
  const panelNodes = await pollUiNodes(
    adb,
    (list) => {
      const text = allUiText(list);
      return /on-device ai|gemma|local model|running locally/i.test(text) && /sign in|alpha cloud|renew sign-in/i.test(text);
    },
    6000,
    500,
  );
  const panelText = allUiText(panelNodes);
  const sawLocalAi = /on-device ai|gemma|local model|running locally/i.test(panelText);
  const sawSignIn = /sign in|alpha cloud|renew sign-in/i.test(panelText);
  const accountShot = adb.screencap("app-settings-account.png");
  screenshots.push(accountShot);
  const extraShots: PngAnalysis[] = [accountShot];

  const aiTab = findNodeMatching(panelNodes, /^ai$/i);
  if (!aiTab) {
    return {
      summary: `Account rendered (localAi=${String(sawLocalAi)}, signIn=${String(sawSignIn)}) but AI tab was not found`,
      ok: false,
      extraShots,
    };
  }
  await tapNode(adb, aiTab, 1200);
  const aiNodes = await pollUiNodes(
    adb,
    (list) => {
      const text = allUiText(list);
      return /language model/i.test(text) && /\bvoice\b/i.test(text) && /on-device \(paradee\)/i.test(text);
    },
    6000,
    500,
  );
  const aiText = allUiText(aiNodes);
  const sawLlmCard = /language model/i.test(aiText) && /on-device \(gemma 4\)/i.test(aiText);
  const sawVoiceCard = /\bvoice\b/i.test(aiText) && /on-device \(paradee\)/i.test(aiText);
  const aiShot = adb.screencap("app-settings-ai-modes.png");
  screenshots.push(aiShot);
  extraShots.push(aiShot);

  const paradeeBtn = findNodeMatching(aiNodes, /on-device \(paradee\)/i);
  const cloudButtons = aiNodes.filter((node) => /^eliza cloud$/i.test(nodeLabel(node)));
  const voiceCloudBtn = paradeeBtn
    ? cloudButtons
      .filter((btn) => btn.centerY >= paradeeBtn.bounds[1] - 40)
      .sort((a, b) => Math.abs(a.centerY - paradeeBtn.centerY) - Math.abs(b.centerY - paradeeBtn.centerY))[0]
    : cloudButtons[cloudButtons.length - 1];

  let voiceSplitVerified = false;
  let voiceRestoredVerified = false;
  let splitSnapshot: string;
  if (voiceCloudBtn && paradeeBtn) {
    await tapNode(adb, voiceCloudBtn, 900);
    const afterCloudPrefs = await pollSharedPrefValue(adb, "alpha.voiceMode", "cloud", 5000);
    const llmAfterCloud = afterCloudPrefs.get("alpha.llmMode") ?? afterCloudPrefs.get("alpha.aiMode") ?? "";
    const voiceAfterCloud = afterCloudPrefs.get("alpha.voiceMode") ?? "";
    voiceSplitVerified = voiceAfterCloud === "cloud" && llmAfterCloud === "local";

    await tapNode(adb, paradeeBtn, 900);
    const afterLocalPrefs = await pollSharedPrefValue(adb, "alpha.voiceMode", "local", 5000);
    const llmAfterLocal = afterLocalPrefs.get("alpha.llmMode") ?? afterLocalPrefs.get("alpha.aiMode") ?? "";
    const voiceAfterLocal = afterLocalPrefs.get("alpha.voiceMode") ?? "";
    voiceRestoredVerified = voiceAfterLocal === "local" && llmAfterLocal === "local";
    splitSnapshot = `cloudToggle=(voice:${voiceAfterCloud},llm:${llmAfterCloud}) restored=(voice:${voiceAfterLocal},llm:${llmAfterLocal})`;
  } else {
    splitSnapshot = `voiceButtonsMissing(paradee=${String(paradeeBtn !== undefined)},cloudCount=${String(cloudButtons.length)})`;
  }

  const ok = sawLocalAi && sawSignIn && sawLlmCard && sawVoiceCard && voiceSplitVerified && voiceRestoredVerified && accountShot.nonBlank && aiShot.nonBlank;
  return {
    summary: `Account + AI modes (localAi=${String(sawLocalAi)}, llmCard=${String(sawLlmCard)}, voiceCard=${String(sawVoiceCard)}, ${splitSnapshot})`,
    ok,
    extraShots,
  };
}

async function openCreateEditorField(
  adb: AdbClient,
  screenshots: PngAnalysis[],
  options: {
    readonly createPattern: RegExp;
    readonly exactCreatePattern: RegExp;
    readonly fieldPattern: RegExp;
    readonly shotName: string;
    readonly itemLabel: string;
    readonly missingFieldMessage: string;
  },
): Promise<{ readonly titleNode: UiNode } | { readonly failure: { readonly summary: string; readonly ok: false; readonly extraShots: readonly PngAnalysis[] } }> {
  const listNodes = await pollUiNodes(adb, (list) => findNodeMatching(list, options.createPattern) !== undefined, 5000, 500);
  const createBtn = findNodeMatching(listNodes, options.exactCreatePattern) ?? findNodeMatching(listNodes, options.createPattern);
  if (!createBtn) {
    const shot = adb.screencap(options.shotName);
    screenshots.push(shot);
    return { failure: { summary: `${options.itemLabel} button not found (${String(listNodes.length)} nodes)`, ok: false, extraShots: [shot] } };
  }
  await tapNode(adb, createBtn, 1000);
  const editorNodes = await pollUiNodes(
    adb,
    (list) => list.some((node) => node.editable || options.fieldPattern.test(nodeLabel(node))),
    5000,
    400,
  );
  const titleNode = findNodeMatching(editorNodes, options.fieldPattern, false) ?? editorNodes.find((node) => node.editable);
  if (!titleNode) {
    const shot = adb.screencap(options.shotName);
    screenshots.push(shot);
    return { failure: { summary: options.missingFieldMessage, ok: false, extraShots: [shot] } };
  }
  return { titleNode };
}

async function interactNotes(
  adb: AdbClient,
  screenshots: PngAnalysis[],
): Promise<{ readonly summary: string; readonly ok: boolean; readonly extraShots: readonly PngAnalysis[] }> {
  const opened = await openCreateEditorField(adb, screenshots, {
    createPattern: /new note/i,
    exactCreatePattern: /^new note$/i,
    fieldPattern: /^title$|^note$/i,
    shotName: "app-notes-created.png",
    itemLabel: "New note",
    missingFieldMessage: "Notes editor title field did not open",
  });
  if ("failure" in opened) return opened.failure;
  await tapNode(adb, opened.titleNode, 400);
  await clearAndTypeText(adb, "Cuttlefish E2E Note");
  await pauseMs(900);

  const afterTypeNodes = dumpUiNodes(adb);
  const backBtn = findNodeMatching(afterTypeNodes, /back to notes/i);
  if (backBtn) {
    await tapNode(adb, backBtn, 1000);
  } else {
    adb.shellSafe("input keyevent KEYCODE_BACK");
    await pauseMs(700);
    adb.shellSafe("input keyevent KEYCODE_BACK");
    await pauseMs(900);
  }

  const finalNodes = await pollUiNodes(
    adb,
    (list) => /cuttlefish e2e note/i.test(allUiText(list)),
    5000,
    500,
  );
  const noteVisible = /cuttlefish e2e note/i.test(allUiText(finalNodes));
  const shot = adb.screencap("app-notes-created.png");
  screenshots.push(shot);
  return {
    summary: `Created note "Cuttlefish E2E Note" visible=${String(noteVisible)} nonBlank=${String(shot.nonBlank)}`,
    ok: noteVisible && shot.nonBlank,
    extraShots: [shot],
  };
}

async function interactReminders(
  adb: AdbClient,
  screenshots: PngAnalysis[],
): Promise<{ readonly summary: string; readonly ok: boolean; readonly extraShots: readonly PngAnalysis[] }> {
  const opened = await openCreateEditorField(adb, screenshots, {
    createPattern: /new reminder/i,
    exactCreatePattern: /^new reminder$/i,
    fieldPattern: /what do you need to remember|^title$/i,
    shotName: "app-reminders-created.png",
    itemLabel: "New reminder",
    missingFieldMessage: "Reminder editor title field did not open",
  });
  if ("failure" in opened) return opened.failure;
  await tapNode(adb, opened.titleNode, 400);
  await clearAndTypeText(adb, "Cuttlefish E2E Reminder");
  await pauseMs(400);

  const readyNodes = dumpUiNodes(adb);
  const saveBtn = findNodeMatching(readyNodes, /^save$/i);
  if (!saveBtn) {
    const shot = adb.screencap("app-reminders-created.png");
    screenshots.push(shot);
    return { summary: "Reminder Save button not found", ok: false, extraShots: [shot] };
  }
  await tapNode(adb, saveBtn, 1200);

  let postSaveNodes = dumpUiNodes(adb);
  if (!/cuttlefish e2e reminder/i.test(allUiText(postSaveNodes))) {
    const allTile = findNodeMatching(postSaveNodes, /^all$/i) ?? findNodeMatching(postSaveNodes, /\ball\b/i) ?? findNodeMatching(postSaveNodes, /^reminders$/i);
    if (allTile) {
      await tapNode(adb, allTile, 1000);
      postSaveNodes = await pollUiNodes(adb, (list) => /cuttlefish e2e reminder/i.test(allUiText(list)), 5000, 500);
    }
  }
  const reminderVisible = /cuttlefish e2e reminder/i.test(allUiText(postSaveNodes));
  const shot = adb.screencap("app-reminders-created.png");
  screenshots.push(shot);
  return {
    summary: `Created reminder "Cuttlefish E2E Reminder" visible=${String(reminderVisible)} nonBlank=${String(shot.nonBlank)}`,
    ok: reminderVisible && shot.nonBlank,
    extraShots: [shot],
  };
}

async function interactClock(
  adb: AdbClient,
  screenshots: PngAnalysis[],
): Promise<{ readonly summary: string; readonly ok: boolean; readonly extraShots: readonly PngAnalysis[] }> {
  const switched: string[] = [];
  for (const tabLabel of ["Alarms", "Timers", "World"] as const) {
    const nodes = await pollUiNodes(adb, (list) => findNodeMatching(list, new RegExp(`^${tabLabel}$`, "i")) !== undefined, 4000, 400);
    const tabNode = findNodeMatching(nodes, new RegExp(`^${tabLabel}$`, "i"));
    if (!tabNode) continue;
    await tapNode(adb, tabNode, 800);
    switched.push(tabLabel);
  }
  const shot = adb.screencap("app-clock-interactive.png");
  screenshots.push(shot);
  const ok = switched.includes("Alarms") && switched.includes("Timers") && switched.includes("World") && shot.nonBlank;
  return {
    summary: `Switched Clock tabs [${switched.join(" -> ")}] nonBlank=${String(shot.nonBlank)}`,
    ok,
    extraShots: [shot],
  };
}

async function performAppSpecificInteraction(
  adb: AdbClient,
  app: SuiteAppDef,
  display: { readonly width: number; readonly height: number },
  screenshots: PngAnalysis[],
): Promise<{ readonly summary: string; readonly ok: boolean; readonly extraShots: readonly PngAnalysis[] }> {
  const midX = Math.round(display.width / 2);
  const swipeUp = () => adb.shellSafe(`input swipe ${String(midX)} ${String(Math.round(display.height * 0.72))} ${String(midX)} ${String(Math.round(display.height * 0.32))} 280`);

  if (app.id === "browser") return interactBrowser(adb, app, screenshots);
  if (app.id === "settings") return interactSettings(adb, screenshots);
  if (app.id === "notes") return interactNotes(adb, screenshots);
  if (app.id === "reminders") return interactReminders(adb, screenshots);
  if (app.id === "clock") return interactClock(adb, screenshots);

  if (app.id === "camera") {
    await dismissPermissionDialogs(adb);
    await pauseMs(800);
    return { summary: "Virtual camera preview rendered without crash", ok: true, extraShots: [] };
  }

  swipeUp();
  await pauseMs(600);
  return { summary: "Rendered non-blank WebView and handled scroll gesture", ok: true, extraShots: [] };
}

async function runStage3AllStandaloneApps(
  adb: AdbClient,
  apps: readonly SuiteAppDef[],
  coreUid: number | null,
  uidByPkg: ReadonlyMap<string, number>,
  display: { readonly width: number; readonly height: number },
  screenshots: PngAnalysis[],
): Promise<StageOutcome> {
  const start = Date.now();
  const failures: string[] = [];
  const standalone = apps.filter((entry) => entry.surface === "app");
  const launcherMap = parseLauncherComponentMap(
    adb.shellSafe("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER"),
  );
  const results: AppInteractionOutcome[] = [];

  for (const app of standalone) {
    const appFailures: string[] = [];
    const activity = launcherMap.get(app.applicationId) ?? `${app.applicationId}/ai.alphacompute.thinapp.ThinAppActivity`;
    const appUid = uidByPkg.get(app.applicationId) ?? null;

    adb.shellSafe("logcat -c");
    adb.shellSafe(`am force-stop ${app.applicationId}`);
    adb.shellSafe(`am start -W -n ${activity}`, 30_000);
    await pauseMs(2200);
    await dismissPermissionDialogs(adb);
    await pauseMs(700);

    const deadline = Date.now() + 4500;
    let verdict = parseThinAppLaunchLog("", app.id, app.applicationId, coreUid, appUid);
    while (Date.now() < deadline) {
      const logcat = adb.shellSafe("logcat -d -s AlphaThinApp AlphaAgentBroker AlphaPlatformBroker AlphaPreferencesProvider AndroidRuntime ActivityManager");
      verdict = parseThinAppLaunchLog(logcat, app.id, app.applicationId, coreUid, appUid);
      if (verdict.passed || verdict.hasCrash) break;
      await pauseMs(450);
    }

    const resumedPackage = parseTopResumedPackage(adb.shellSafe("dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity|ResumedActivity'"));
    const resumedOk = resumedPackage === app.applicationId;
    const screenNodes = dumpUiNodes(adb);
    const missingWebView = hasMissingWebViewError(screenNodes);
    const primaryShot = adb.screencap(`app-${app.id}.png`);
    screenshots.push(primaryShot);

    const interaction = await performAppSpecificInteraction(adb, app, display, screenshots);
    const postLog = adb.shellSafe("logcat -d -s AndroidRuntime ActivityManager");
    const postCrash = parseThinAppLaunchLog(postLog, app.id, app.applicationId, coreUid, appUid).hasCrash;
    const hasCrash = verdict.hasCrash || postCrash;

    if (!verdict.distinctUid) appFailures.push(`UID not distinct (core=${String(coreUid)}, app=${String(appUid)})`);
    if (!resumedOk) appFailures.push(`topResumedPackage=${String(resumedPackage)} (expected ${app.applicationId})`);
    if (!verdict.ipcPassed) appFailures.push("no live cross-UID Binder IPC log observed");
    if (missingWebView) appFailures.push("rendered Android missing-WebView fallback error screen");
    if (hasCrash) appFailures.push("crash or ANR detected during launch/interaction");
    if (!primaryShot.nonBlank) appFailures.push(`app-${app.id}.png appears blank`);
    if (!interaction.ok) appFailures.push(`interaction failed: ${interaction.summary}`);

    const ok = appFailures.length === 0;
    if (!ok) failures.push(`${app.id}: ${appFailures.join("; ")}`);
    results.push({
      id: app.id,
      view: app.view ?? app.label,
      packageName: app.applicationId,
      label: app.label,
      activity,
      uid: appUid,
      distinctUid: verdict.distinctUid,
      resumedPackage,
      resumedOk,
      ipcPassed: verdict.ipcPassed,
      hasCrash,
      interactionSummary: interaction.summary,
      interactionOk: interaction.ok,
      screenshots: [primaryShot, ...interaction.extraShots],
      ok,
      failures: appFailures,
    });
  }

  const passedCount = results.filter((item) => item.ok).length;
  return {
    stage: "3-all-18-standalone-apps",
    ok: failures.length === 0 && passedCount === standalone.length,
    skipped: false,
    durationMs: Date.now() - start,
    summary: `${String(passedCount)}/${String(standalone.length)} standalone apps passed launch, Binder IPC, non-blank render, and interaction`,
    details: { passedCount, totalApps: standalone.length, apps: results },
    failures,
  };
}

function readVoiceOverlayState(adb: AdbClient): VoiceOverlayWindowState {
  return parseVoiceOverlayWindowState(adb.shellSafe("dumpsys window windows", 25_000));
}

async function pollVoiceOverlayState(
  adb: AdbClient,
  predicate: (state: VoiceOverlayWindowState) => boolean,
  timeoutMs = 6000,
  intervalMs = 400,
): Promise<VoiceOverlayWindowState> {
  const deadline = Date.now() + timeoutMs;
  let last = readVoiceOverlayState(adb);
  while (Date.now() < deadline) {
    if (predicate(last)) return last;
    await pauseMs(intervalMs);
    last = readVoiceOverlayState(adb);
  }
  return last;
}

async function collapseNativeSheetToPill(adb: AdbClient): Promise<{ readonly collapsedToPill: boolean; readonly backPresses: number }> {
  let overlay = readVoiceOverlayState(adb);
  let backPresses = 0;
  for (let attempt = 0; attempt < 3; attempt++) {
    if (overlay.pillVisible && !overlay.sheetVisible) {
      const sheetOpen = findNodeByResourceId(dumpUiNodes(adb), "alpha_floating_sheet") !== undefined;
      if (!sheetOpen) return { collapsedToPill: true, backPresses };
    }
    adb.shellSafe("input keyevent KEYCODE_BACK");
    backPresses++;
    await pauseMs(900);
    overlay = readVoiceOverlayState(adb);
  }
  const sheetOpen = findNodeByResourceId(dumpUiNodes(adb), "alpha_floating_sheet") !== undefined;
  return { collapsedToPill: overlay.pillVisible && !overlay.sheetVisible && !sheetOpen, backPresses };
}

function observeSendTarget(adb: AdbClient, button: UiNode | undefined) {
  const frame = visibleKeyboardFrame(adb.shell("dumpsys window displays"));
  const method = adb.shellSafe("dumpsys input_method --user $(am get-current-user) | grep -E '^[[:space:]]*(mCurImeId=|Keyboard (theme|width|height) = )'");
  const activeIme = /^\s*mCurImeId=(\S+)$/m.exec(method)?.[1] ?? null;
  const keyboard = parseKeyboardDiagnostics(method);
  const navigation = adb.shell(NAVIGATION_MODE).trim();
  const density = Number((adb.shell("wm density").match(/(?:Physical|Override) density:\s*\d+/g)?.at(-1) ?? "").split(":")[1]?.trim());
  const keyboardHeightDp = frame && density > 0 ? (frame[3] - frame[1]) * 160 / density : null;
  const lookup = "cmd overlay lookup --user current com.android.inputmethod.latin com.android.inputmethod.latin:";
  const themeValue = adb.shellSafe(lookup + "integer/config_default_keyboard_theme").trim();
  const configuredTheme = /^\d+$/.test(themeValue) ? Number(themeValue) : null;
  const noticeValue = adb.shellSafe(lookup + "bool/config_show_suggest_contacts_notice").trim();
  const contactsNotice = noticeValue === "true" || noticeValue === "false" ? noticeValue === "true" : null;

  const buttonAboveKeyboard = button !== undefined && button.packageName === CORE_PACKAGE && button.clickable && frame !== undefined
    && button.bounds[0] >= 0 && button.bounds[1] >= 0 && button.bounds[2] > button.bounds[0] && button.bounds[3] > button.bounds[1]
    && button.bounds[3] <= frame[1];
  return { frame, densityDpi: density, activeIme, keyboardHeightDp, keyboard, configuredTheme, contactsNotice, navigation, button: button?.bounds, buttonAboveKeyboard };
}

/** The active LatinIME keyboard's non-content diagnostic fields, unknown on builds predating them. */
export function parseKeyboardDiagnostics(method: string) {
  const read = (pattern: RegExp) => {
    const value = pattern.exec(method)?.[1];
    return value === undefined ? null : Number(value);
  };
  return {
    theme: read(/^\s*Keyboard theme = (\d+)$/m),
    width: read(/^\s*Keyboard width = (\d+)$/m),
    height: read(/^\s*Keyboard height = (\d+)$/m),
  };
}

const positivePixels = Schema.Int.check(Schema.isGreaterThan(0));
const digest = Schema.String.check(Schema.isPattern(/^[a-f0-9]{64}$/));
const pixelMeasurements = Schema.Struct({
  schemaVersion: Schema.Literal(1), stage: Schema.Literal("public-launcher-ask-input"), home: Schema.String,
  bootIdSha256: digest,
  launcher: Schema.Struct({ activeSha256: digest, productSha256: digest, versionCode: Schema.Int.check(Schema.isGreaterThan(0)) }),
  conversationSheet: Schema.Literal(true), promptSubmitted: Schema.Literal(true), buttonAboveKeyboard: Schema.Literal(true),
  activeIme: Schema.String.check(Schema.isPattern(/^com\.android\.inputmethod\.latin\/(?:com\.android\.inputmethod\.latin)?\.LatinIME$/)),
  configuredTheme: Schema.Literal(4), contactsNotice: Schema.Literal(false), navigation: Schema.Literal("2"),
  keyboard: Schema.Struct({ theme: Schema.Literal(4), width: positivePixels, height: positivePixels }),
  frame: Schema.Tuple([Schema.Literal(0), positivePixels, Schema.Literal(1080), Schema.Literal(2424)]),
  densityDpi: Schema.Literal(420), keyboardHeightDp: Schema.Number,
  button: Schema.Tuple([Schema.Int, Schema.Int, positivePixels, positivePixels]),
});

/** The stock portrait Pixel 10a's compact IME occupied 898 px including suggestions and navigation. */
const compactPixelInput = Schema.makeFilter<typeof pixelMeasurements.Type>(
  ({ home, frame, densityDpi, keyboardHeightDp, keyboard, button: [left, top, right, bottom] }) => {
    const height = frame[3] - frame[1];
    return home.startsWith(CORE_PACKAGE + "/") && height <= 898 && keyboardHeightDp === height * 160 / densityDpi
      && keyboard.width <= frame[2] && keyboard.height <= height
      && left >= 0 && left < right && right <= frame[2] && top >= 0 && top < bottom && bottom <= frame[1];
  },
);

/** Recheck the same measured geometry when the release owner imports the device report. */
export const passedPixelInput = Schema.Struct({
  ...pixelMeasurements.fields, fingerprint: Schema.String, ok: Schema.Literal(true),
}).check(compactPixelInput);

function inputLauncher(adb: AdbClient) {
  const home = parseResolvedActivityComponent(adb.shell("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"));
  if (!home?.startsWith(CORE_PACKAGE + "/") || adb.shell("am get-current-user").trim() !== "0") {
    throw new Error("The public Alpha launcher must hold HOME for the primary owner");
  }
  const product = "/product/priv-app/AlphaPhone/AlphaPhone.apk";
  const paths = adb.shell(`pm path --user 0 ${CORE_PACKAGE}`).trim();
  const active = /^package:(\/[A-Za-z0-9_./~=+-]+\.apk)$/.exec(paths)?.[1];
  if (!active || (active !== product && !active.startsWith("/data/app/"))) throw new Error("Expected one installed Alpha launcher APK");
  const hash = (apk: string) => Schema.decodeUnknownSync(digest)(adb.shell(`sha256sum ${apk}`).trim().split(/\s+/)[0]);
  const activeSha256 = hash(active);
  const { versionCode } = parsePackageFacts(CORE_PACKAGE, adb.shell(`dumpsys package ${CORE_PACKAGE}`), paths);
  return { home, launcher: { activeSha256, productSha256: active === product ? activeSha256 : hash(product), versionCode } };
}

/** Runs the compact WebView sheet journey with the same shell access available on signed Pixel user builds. */
async function checkPublicLauncherInput(adb: AdbClient, outDir: string) {
  const readBoot = () => adb.shell("cat /proc/sys/kernel/random/boot_id").trim();
  const boot = readBoot();
  if (!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(boot)) throw new Error("Could not identify the Pixel boot");
  const { home, launcher } = inputLauncher(adb);
  adb.shell("input keyevent KEYCODE_WAKEUP");
  adb.shell("wm dismiss-keyguard");
  adb.shell("cmd statusbar collapse");
  adb.shell("input keyevent KEYCODE_HOME");
  const alphaNodes = (nodes: readonly UiNode[]) => nodes.filter((node) => node.packageName === CORE_PACKAGE);
  const control = (nodes: readonly UiNode[], label: string) => alphaNodes(nodes).find((node) =>
    node.clickable && (node.text === label || node.contentDesc === label));
  const observe = (found: (nodes: readonly UiNode[]) => boolean) => pollUiNodes(adb, found, 8000, 400, readAlphaInputWindow);
  const opener = (nodes: readonly UiNode[]) => control(nodes, "Open conversation");
  const field = (nodes: readonly UiNode[]) => alphaNodes(nodes).find((node) => node.editable && [node.contentDesc, node.hint, node.text].some((value) => value === "Message Alpha"));
  const sheet = (nodes: readonly UiNode[]) => control(nodes, "Expand chat") !== undefined;
  const homeNodes = await observe((nodes) => opener(nodes) !== undefined || sheet(nodes) || control(nodes, "Shrink chat") !== undefined);
  if (!sheet(homeNodes)) {
    const openButton = control(homeNodes, "Shrink chat") ?? opener(homeNodes);
    if (!openButton) throw new Error("Ask Alpha's conversation sheet could not be opened from Home");
    await tapNode(adb, openButton);
  }
  const sheetNodes = await observe((nodes) => sheet(nodes) && field(nodes) !== undefined);
  if (!sheet(sheetNodes)) throw new Error("Ask Alpha did not display the conversation sheet above Home");
  const editor = field(sheetNodes);
  if (!editor) throw new Error("Ask Alpha's Message Alpha editor did not open");
  if (editor.text && editor.text !== "Message Alpha" && editor.text !== editor.hint) throw new Error("Use a test conversation with an empty draft");
  await tapNode(adb, editor);
  const prompt = `Hello Alpha ${Date.now()}`;
  adb.shell(`input text "${formatAdbInputText(prompt)}"`);
  const draftSend = (nodes: readonly UiNode[]) => {
    const draft = alphaNodes(nodes).find((node) => node.editable && node.text === prompt);
    if (!draft) return undefined;
    const buttons = alphaNodes(nodes).filter((node) => node.clickable && (node.text === "Send" || node.contentDesc === "Send")
      && node.bounds[0] >= draft.bounds[2] && node.centerY >= draft.bounds[1] && node.centerY < draft.bounds[3]);
    return buttons.length === 1 ? buttons[0] : undefined;
  };
  const button = draftSend(await observe((nodes) => draftSend(nodes) !== undefined));
  const target = observeSendTarget(adb, button);
  let promptSubmitted = false;
  if (button && target.buttonAboveKeyboard) {
    adb.shell(`input tap ${button.centerX} ${button.centerY}`);
    const showsPrompt = (nodes: readonly UiNode[]) => !alphaNodes(nodes).some((node) => node.editable && node.text === prompt) && alphaNodes(nodes).some((node) =>
      !node.editable && (node.text === prompt || node.contentDesc === prompt));
    promptSubmitted = showsPrompt(await observe(showsPrompt));
  }
  const observation = {
    schemaVersion: 1,
    stage: "public-launcher-ask-input",
    home,
    launcher,
    bootIdSha256: createHash("sha256").update(boot).digest("hex"),
    conversationSheet: true,
    fingerprint: adb.shell("getprop ro.build.fingerprint").trim(),
    ...target,
    promptSubmitted,
  };
  const after = inputLauncher(adb);
  const report = { ...observation, ok: readBoot() === boot && home === after.home && launcher.versionCode === after.launcher.versionCode
    && launcher.activeSha256 === after.launcher.activeSha256 && launcher.productSha256 === after.launcher.productSha256
    && Schema.is(pixelMeasurements.check(compactPixelInput))(observation) };
  writeFileSync(join(outDir, "ask-input-report.json"), JSON.stringify(report, null, 2) + "\n");
  return report;
}

async function runStage4VoiceOverlay(adb: AdbClient, screenshots: PngAnalysis[]): Promise<StageOutcome> {
  const start = Date.now();
  const failures: string[] = [];

  adb.shellSafe("input keyevent KEYCODE_HOME");
  await pauseMs(1200);
  if (readVoiceOverlayState(adb).sheetVisible) {
    await collapseNativeSheetToPill(adb);
  }
  const homeOverlayWindow = await pollVoiceOverlayState(adb, (state) => state.pillVisible, 8000, 400);
  const pillShot = adb.screencap("overlay-ask-alpha-pill.png");
  screenshots.push(pillShot);
  const pillTransparency = analyzeOverlayTopHalfTransparency(readFileSync(pillShot.path));

  if (!homeOverlayWindow.pillVisible || homeOverlayWindow.centerX === null || homeOverlayWindow.centerY === null) {
    failures.push(`Native AskAlphaOverlay pill was not automatically visible over Launcher3 (visible=${String(homeOverlayWindow.visible)}, pill=${String(homeOverlayWindow.pillVisible)}, frame=${JSON.stringify(homeOverlayWindow.frame)})`);
  }
  if (!pillShot.nonBlank) failures.push("overlay-ask-alpha-pill.png appears blank");
  if (!pillTransparency.transparentOverBackdrop) {
    failures.push(
      `overlay-ask-alpha-pill.png top half looks opaque white (nearWhiteRatio=${String(pillTransparency.topHalfNearWhiteRatio)}, meanLuma=${String(pillTransparency.topHalfMeanLuma)})`,
    );
  }

  let sheetOpened = false;
  let promptSubmitted = false;
  let sendTarget: ReturnType<typeof observeSendTarget> | undefined;
  let liveReplyReceived = false;
  let replyPreview = "";
  if (homeOverlayWindow.pillVisible && homeOverlayWindow.centerX !== null && homeOverlayWindow.centerY !== null) {
    adb.shellSafe(`input tap ${String(homeOverlayWindow.centerX)} ${String(homeOverlayWindow.centerY)}`);
    await pauseMs(1000);
    const sheetNodes = await pollUiNodes(
      adb,
      (list) => findNodeByResourceId(list, "alpha_floating_sheet") !== undefined
        && findNodeByResourceId(list, "alpha_overlay_input") !== undefined,
      6000,
      400,
    );
    const inputNode = findNodeByResourceId(sheetNodes, "alpha_overlay_input") ?? sheetNodes.find((node) => node.editable);
    sheetOpened = findNodeByResourceId(sheetNodes, "alpha_floating_sheet") !== undefined && inputNode !== undefined;
    if (sheetOpened && inputNode) {
      const readOverlayMessageTexts = (nodes: readonly UiNode[]): readonly string[] => {
        const msgBox = findNodeByResourceId(nodes, "alpha_overlay_messages");
        const msgNodes = msgBox
          ? nodes.filter((node) =>
            !node.editable && node.text.trim().length > 0
            && node.bounds[1] >= msgBox.bounds[1]
            && node.bounds[3] <= msgBox.bounds[3],
          )
          : [];
        return msgNodes.map((node) => node.text.trim());
      };
      const baselineBubbleCount = readOverlayMessageTexts(sheetNodes).length;

      await tapNode(adb, inputNode, 500);
      await clearAndTypeText(adb, "Hello Alpha");
      await pauseMs(400);
      const readyNodes = await pollUiNodes(
        adb,
        (list) => findNodeByResourceId(list, "alpha_overlay_send") !== undefined,
        3000,
        350,
      );
      const sendBtn = findNodeByResourceId(readyNodes, "alpha_overlay_send");
      sendTarget = observeSendTarget(adb, sendBtn);
      if (sendBtn && sendTarget.buttonAboveKeyboard) {
        await tapNode(adb, sendBtn, 1500);
      } else {
        failures.push("The native Send button was unavailable above the visible Android keyboard");
      }

      const replyDeadline = Date.now() + 90_000;
      while (sendTarget.buttonAboveKeyboard && Date.now() < replyDeadline) {
        const current = dumpUiNodes(adb);
        const turn = extractCompletedOverlayReply(readOverlayMessageTexts(current), "Hello Alpha", baselineBubbleCount);
        if (turn.promptSubmitted) promptSubmitted = true;
        if (turn.promptSubmitted && !turn.thinking && turn.replyText !== null) {
          liveReplyReceived = true;
          replyPreview = turn.replyText;
          await pauseMs(600);
          break;
        }
        await pauseMs(2000);
      }
    } else {
      failures.push("Tapping AskAlphaOverlay pill did not open native alpha_floating_sheet with alpha_overlay_input");
    }
  }

  const chatShot = adb.screencap("overlay-ask-alpha-chat.png");
  screenshots.push(chatShot);
  if (!chatShot.nonBlank) failures.push("overlay-ask-alpha-chat.png appears blank");
  if (!promptSubmitted) failures.push("Native Ask Alpha sheet did not show submitted 'Hello Alpha' message");
  if (!liveReplyReceived) failures.push("Native Ask Alpha sheet did not render a live streaming local Gemma 4 reply in alpha_overlay_messages");

  const collapsedAfterChat = await collapseNativeSheetToPill(adb);
  if (!collapsedAfterChat.collapsedToPill) {
    failures.push(`KEYCODE_BACK did not collapse alpha_floating_sheet back to AskAlphaOverlay pill (backPresses=${String(collapsedAfterChat.backPresses)})`);
  }

  adb.shellSafe("input keyevent 219");
  const assistNodes = await pollUiNodes(
    adb,
    (list) => findNodeByResourceId(list, "alpha_floating_sheet") !== undefined,
    6000,
    400,
  );
  const assistExpanded = findNodeByResourceId(assistNodes, "alpha_floating_sheet") !== undefined && readVoiceOverlayState(adb).sheetVisible;
  if (!assistExpanded) {
    failures.push("KEYCODE_ASSIST did not expand native alpha_floating_sheet");
  }
  const collapsedAfterAssist = await collapseNativeSheetToPill(adb);
  if (!collapsedAfterAssist.collapsedToPill) {
    failures.push("Failed to collapse native sheet back to pill after KEYCODE_ASSIST");
  }

  adb.shellSafe("am start -W -n ai.alphacompute.notes/ai.alphacompute.thinapp.ThinAppActivity", 20_000);
  await pauseMs(1500);
  const notesOverlay = await pollVoiceOverlayState(adb, (state) => state.pillVisible, 6000, 400);
  const pillOverNotes = notesOverlay.pillVisible;
  const notesShot = adb.screencap("overlay-ask-alpha-over-notes.png");
  screenshots.push(notesShot);
  if (!pillOverNotes) failures.push("Native AskAlphaOverlay pill was not automatically visible over Notes");
  if (!notesShot.nonBlank) failures.push("overlay-ask-alpha-over-notes.png appears blank");

  const ok = failures.length === 0;
  return {
    stage: "4-voice-ask-alpha-overlay",
    ok,
    skipped: false,
    durationMs: Date.now() - start,
    summary: ok
      ? `Native floating pill always visible over Launcher3 (nearWhite=${String(pillTransparency.topHalfNearWhiteRatio)}) & Notes, streamed live Gemma 4 reply, collapsed back to pill, and responded to KEYCODE_ASSIST`
      : `${String(failures.length)} overlay check(s) failed`,
    details: {
      overHome: {
        window: homeOverlayWindow,
        pillShot,
        transparency: pillTransparency,
        sheetOpened,
        sendTarget,
        promptSubmitted,
        liveReplyReceived,
        replyPreview,
        chatShot,
        collapsedAfterChat,
        assistExpanded,
        collapsedAfterAssist,
      },
      overNotes: { pillOverNotes, shot: notesShot },
    },
    failures,
  };
}

async function runStage5LocalSelfTest(adb: AdbClient, options: CuttlefishE2eOptions): Promise<StageOutcome> {
  const start = Date.now();
  if (options.skipLocalSelfTest) {
    return {
      stage: "5-local-self-test",
      ok: true,
      skipped: true,
      durationMs: 0,
      summary: "Skipped via --skip-local-self-test",
      details: {},
      failures: [],
    };
  }
  const failures: string[] = [];
  const stageReceipts: Record<string, SelfTestStageReceipt | null> = {};

  for (const stageName of ["voice", "llm", "agent"] as const) {
    adb.shellSafe(`rm -f ${SELF_TEST_REPORT_PATH}`);
    adb.shellSafe(`am broadcast -n ${SELF_TEST_RECEIVER} -a ${SELF_TEST_ACTION} --es stage ${stageName}`, 20_000);
    const deadline = Date.now() + options.timeoutMs;
    let receipt: SelfTestStageReceipt | null = null;
    while (Date.now() < deadline) {
      const content = adb.shellSafe(`cat ${SELF_TEST_REPORT_PATH} 2>/dev/null || run-as ${CORE_PACKAGE} cat files/local-self-test-last.json 2>/dev/null`);
      const parsed = parseSelfTestReport(content);
      if (parsed && parsed.requestedStage === stageName) {
        receipt = parsed;
        break;
      }
      await pauseMs(2000);
    }
    stageReceipts[stageName] = receipt;
    if (!receipt) {
      failures.push(`Stage '${stageName}' timed out waiting for ${SELF_TEST_REPORT_PATH}`);
      continue;
    }
    if (stageName === "voice" && !receipt.voiceOk) failures.push("voice loopback stage reported ok=false");
    if (stageName === "llm") {
      if (!receipt.llmOk) failures.push("llm stage reported ok=false");
      if (receipt.embeddingPresent && (!receipt.embeddingOk || receipt.embeddingDims !== 384)) {
        failures.push(`BGE embedding failed (ok=${String(receipt.embeddingOk)}, dims=${String(receipt.embeddingDims)})`);
      }
    }
    if (stageName === "agent" && !receipt.agentOk) failures.push("agent stage reported ok=false");
  }

  const ok = failures.length === 0;
  return {
    stage: "5-local-self-test",
    ok,
    skipped: false,
    durationMs: Date.now() - start,
    summary: ok
      ? "Local voice (Paradee+VAD+Phonon-2), Gemma 4 + BGE-384, and zero-cloud Node 26 agent all passed"
      : `${String(failures.length)} local self-test stage(s) failed`,
    details: stageReceipts,
    failures,
  };
}

async function runStage6ThirdPartyControl(
  adb: AdbClient,
  display: { readonly width: number; readonly height: number },
  screenshots: PngAnalysis[],
): Promise<StageOutcome> {
  const start = Date.now();
  const failures: string[] = [];

  const preNodes = dumpUiNodes(adb);
  if (findNodeByResourceId(preNodes, "alpha_floating_sheet") !== undefined) {
    failures.push("Native Ask Alpha sheet was still expanded entering Stage 6");
  }

  let chosen = THIRD_PARTY_CANDIDATES[THIRD_PARTY_CANDIDATES.length - 1];
  for (const candidate of THIRD_PARTY_CANDIDATES) {
    const listed = adb.shellSafe(`pm list packages ${candidate.pkg}`);
    if (listed.split(/\r?\n/).includes(`package:${candidate.pkg}`)) {
      chosen = candidate;
      break;
    }
  }
  const targetPkg = chosen?.pkg ?? "com.android.documentsui";
  const launchCmd = chosen?.launchCmd ?? "monkey -p com.android.documentsui -c android.intent.category.LAUNCHER 1";

  if (adb.shellSafe("logcat -c && echo cleared").trim() !== "cleared") failures.push("Could not clear stale control telemetry");

  const launchOut = adb.shellSafe(launchCmd, 30_000);
  if (/error:/i.test(launchOut) && chosen?.fallbackCmd) {
    adb.shellSafe(chosen.fallbackCmd, 30_000);
  }
  await pauseMs(2200);
  await dismissPermissionDialogs(adb);
  const onboardingDismissed = await dismissOnboardingDialogs(adb);

  let previous: ControlTelemetryResult | undefined;
  const readTelemetry = () => {
    const log = adb.shellSafe("logcat -d -s AlphaAccessibilityService:* AlphaControlPolicy:*");
    previous = parseControlTelemetry(log, targetPkg, previous);
    return previous;
  };
  let observeDeadline = Date.now() + 8_000;
  while (Date.now() < observeDeadline) {
    if (readTelemetry().observedNodes > 0) break;
    await pauseMs(600);
  }
  if (readTelemetry().observedNodes === 0) {
    adb.shellSafe("settings put secure accessibility_enabled 0");
    await pauseMs(400);
    adb.shellSafe(`settings put secure enabled_accessibility_services ${ACCESSIBILITY_COMPONENT} && settings put secure accessibility_enabled 1`);
    observeDeadline = Date.now() + 6_000;
    while (Date.now() < observeDeadline) {
      if (readTelemetry().observedNodes > 0) break;
      await pauseMs(600);
    }
  }

  const midX = Math.round(display.width / 2);
  adb.shellSafe(`input swipe ${String(midX)} ${String(Math.round(display.height * 0.65))} ${String(midX)} ${String(Math.round(display.height * 0.30))} 260`);
  await pauseMs(800);
  const thirdPartyOverlay = readVoiceOverlayState(adb);
  const firefoxNodes = dumpUiNodes(adb);
  const sheetOverThirdParty = thirdPartyOverlay.sheetVisible || findNodeByResourceId(firefoxNodes, "alpha_floating_sheet") !== undefined;
  const pillOverThirdParty = thirdPartyOverlay.pillVisible;
  readTelemetry();
  const thirdPartyShot = adb.screencap("third-party-control.png");
  screenshots.push(thirdPartyShot);
  if (!thirdPartyShot.nonBlank) failures.push("third-party-control.png appears blank");
  if (sheetOverThirdParty) failures.push(`Ask Alpha sheet obscured ${targetPkg} in third-party-control.png`);

  adb.shellSafe("am start -W -a android.settings.SETTINGS", 20_000);
  await pauseMs(1200);
  let telemetry = readTelemetry();
  if (!telemetry.settingsObservedZeroNodes && !telemetry.settingsLeakedNodes) {
    adb.shellSafe("settings put secure accessibility_enabled 0");
    await pauseMs(400);
    adb.shellSafe(`settings put secure enabled_accessibility_services ${ACCESSIBILITY_COMPONENT} && settings put secure accessibility_enabled 1`);
  }
  const settingsDeadline = Date.now() + 14_000;
  while (Date.now() < settingsDeadline) {
    telemetry = readTelemetry();
    if (telemetry.passed || telemetry.settingsLeakedNodes || telemetry.selfOverlayCounted) break;
    await pauseMs(600);
  }

  const settingsNodes = dumpUiNodes(adb);
  const sheetOverSettings = findNodeByResourceId(settingsNodes, "alpha_floating_sheet") !== undefined;
  const blockedShot = adb.screencap("blocked-settings.png");
  screenshots.push(blockedShot);
  if (!blockedShot.nonBlank) failures.push("blocked-settings.png appears blank");
  if (sheetOverSettings) failures.push("Ask Alpha sheet obscured Android Settings in blocked-settings.png");

  telemetry = readTelemetry();
  failures.push(...telemetry.failures);
  const { selfOverlayCounted } = telemetry;

  const ok = failures.length === 0;
  return {
    stage: "6-third-party-control-and-refusal",
    ok,
    skipped: false,
    durationMs: Date.now() - start,
    summary: ok
      ? `Observed ${String(telemetry.observedNodes)} nodes in ${targetPkg} (pillOverApp=${String(pillOverThirdParty)}, selfOverlayCounted=false, onboardingSkipped=${String(onboardingDismissed)}) and refused com.android.settings (nodes=0)`
      : `${String(failures.length)} control/refusal check(s) failed`,
    details: { telemetry, onboardingDismissed, pillOverThirdParty, sheetOverThirdParty, selfOverlayCounted, sheetOverSettings, thirdPartyShot, blockedShot },
    failures,
  };
}

function runStage7CrashAuditAndContactSheet(
  adb: AdbClient,
  options: CuttlefishE2eOptions,
  baselineTombstones: readonly string[],
  screenshots: readonly PngAnalysis[],
  priorStages: readonly StageOutcome[],
  startedAt: string,
): { readonly stage7: StageOutcome; readonly report: CuttlefishE2eReport } {
  const start = Date.now();
  const failures: string[] = [];
  const fullLogcat = adb.shellSafe("logcat -d", 45_000);
  const finalTombstones = adb.shellSafe("ls -1 /data/tombstones 2>/dev/null").split(/\r?\n/).map((line) => line.trim()).filter((line) => line.length > 0);
  const audit = parseCrashAudit(fullLogcat, baselineTombstones, finalTombstones);
  const blankShots = screenshots.filter((shot) => !shot.nonBlank).map((shot) => shot.name);

  if (audit.fatalExceptions.length > 0) failures.push(`${String(audit.fatalExceptions.length)} FATAL EXCEPTION(s) found in logcat`);
  if (audit.alphaAnrs.length > 0) failures.push(`${String(audit.alphaAnrs.length)} Alpha ANR(s) found in logcat`);
  if (audit.newTombstones.length > 0) failures.push(`New tombstones created: ${audit.newTombstones.join(", ")}`);
  if (blankShots.length > 0) failures.push(`Blank screenshots: ${blankShots.join(", ")}`);

  const stage7: StageOutcome = {
    stage: "7-crash-anr-and-contact-sheet",
    ok: failures.length === 0,
    skipped: false,
    durationMs: Date.now() - start,
    summary: failures.length === 0
      ? `0 fatal exceptions, 0 ANRs, 0 new tombstones, ${String(screenshots.length)}/${String(screenshots.length)} screenshots non-blank`
      : `${String(failures.length)} audit issue(s) detected`,
    details: { audit, totalScreenshots: screenshots.length, blankShots },
    failures,
  };

  const allStages = [...priorStages, stage7];
  const allFailures = allStages.flatMap((stage) => stage.failures.map((item) => `[${stage.stage}] ${item}`));
  const finishedAt = new Date().toISOString();
  const contactSheetHtmlPath = join(options.outDir, "contact-sheet.html");
  let contactSheetPngPath: string | null = null;

  const draftReport: CuttlefishE2eReport = {
    schemaVersion: 1,
    startedAt,
    finishedAt,
    serial: options.serial,
    outDir: options.outDir,
    ok: allStages.every((stage) => stage.ok),
    stages: allStages,
    screenshots,
    contactSheetHtml: contactSheetHtmlPath,
    contactSheetPng: null,
    failures: allFailures,
  };

  mkdirSync(options.outDir, { recursive: true });
  writeFileSync(contactSheetHtmlPath, renderContactSheetHtml(draftReport), "utf8");

  if (screenshots.length > 0) {
    try {
      const pngOut = join(options.outDir, "contact-sheet.png");
      execFileSync(
        "magick",
        ["montage", ...screenshots.map((shot) => shot.path), "-geometry", "240x520+8+8", "-background", "#050505", pngOut],
        { stdio: ["ignore", "pipe", "pipe"], timeout: 45_000 },
      );
      contactSheetPngPath = pngOut;
    } catch {
      contactSheetPngPath = null;
    }
  }

  const finalReport: CuttlefishE2eReport = {
    ...draftReport,
    contactSheetPng: contactSheetPngPath,
  };
  writeFileSync(join(options.outDir, "cuttlefish-e2e-report.json"), `${JSON.stringify(finalReport, null, 2)}\n`, "utf8");
  return { stage7, report: finalReport };
}

/** Executes the full 7-stage Alpha NEXT Cuttlefish E2E verification suite. */
export async function runCuttlefishE2e(options: CuttlefishE2eOptions): Promise<CuttlefishE2eReport> {
  const startedAt = new Date().toISOString();
  const apps = loadSuiteApps();
  const adb = createAdbClient(options);
  mkdirSync(options.outDir, { recursive: true });

  adb.run(["wait-for-device"], 60_000);
  const baselineTombstones = adb.shellSafe("ls -1 /data/tombstones 2>/dev/null").split(/\r?\n/).map((line) => line.trim()).filter((line) => line.length > 0);
  const display = parseDisplaySize(adb.shellSafe("wm size"));
  const screenshots: PngAnalysis[] = [];

  const stage1 = runStage1OsInventory(adb, apps, options);
  const stage2 = await runStage2Launcher3(adb, apps, display, screenshots);
  const stage3 = await runStage3AllStandaloneApps(adb, apps, stage1.coreUid, stage1.uidByPkg, display, screenshots);
  const stage4 = await runStage4VoiceOverlay(adb, screenshots);
  const stage5 = await runStage5LocalSelfTest(adb, options);
  const stage6 = await runStage6ThirdPartyControl(adb, display, screenshots);

  const priorStages = [stage1.outcome, stage2, stage3, stage4, stage5, stage6];
  const { report } = runStage7CrashAuditAndContactSheet(adb, options, baselineTombstones, screenshots, priorStages, startedAt);
  return report;
}

async function main(): Promise<void> {
  const options = parseCuttlefishCliArgs(process.argv.slice(2));
  if (options.help) {
    process.stdout.write(`${USAGE}\n`);
    return;
  }
  if (options.dryRun) {
    const plan = buildDryRunPlan(options, options.nativeFirstBoot ? [] : loadSuiteApps());
    process.stdout.write(`${JSON.stringify(plan, null, 2)}\n`);
    return;
  }
  mkdirSync(options.outDir, { recursive: true });
  if (options.nativeFirstBoot) {
    const result = checkNativeFirstBoot(options.serial, createAdbClient(options).shellSafe);
    const report = `${JSON.stringify(result, null, 2)}\n`;
    writeFileSync(join(options.outDir, "native-first-boot.json"), report);
    process.stdout.write(report);
    if (!result.ok) process.exitCode = 1;
    return;
  }
  const report = options.askInput ? await checkPublicLauncherInput(createAdbClient(options), options.outDir) : await runCuttlefishE2e(options);
  process.stdout.write(`${JSON.stringify(report, null, 2)}\n`);
  if (!report.ok) {
    process.exitCode = 1;
  }
}

if (import.meta.main) {
  main().catch((error: unknown) => {
    const message = error instanceof Error ? error.message : String(error);
    process.stderr.write(`${message}\n`);
    process.exitCode = 1;
  });
}
