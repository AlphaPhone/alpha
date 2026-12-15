// spec/app/image/index.md, "Story: Stage Alpha into an image"; spec/app/image/index.md, "Story: Sign Alpha's releases with one key"
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { copyFileSync, existsSync, lstatSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import path from "node:path";

/** Canonical signed Headless Core APK filename shared with release-suite-apks.yml. */
export const HEADLESS_CORE_APK_NAME = "alpha-core-headless-release.apk";

/** Canonical repo-relative source path for the Alpha NEXT default OLED wallpaper PNG. */
export const ALPHA_NEXT_WALLPAPER_SOURCE = "apps/app/aosp/wallpaper/alpha-next-wallpaper.png";

/** Staged AlphaFrameworkOverlay drawable path providing Android's boot default_wallpaper. */
export const FRAMEWORK_DEFAULT_WALLPAPER_REL = "branding/overlay/frameworks/base/core/res/res/drawable-nodpi/default_wallpaper.png";

/** Staged SystemUI overlay path configuring the double-tap power camera gesture target. */
export const SYSTEMUI_SECURE_CAMERA_OVERLAY_REL = "branding/overlay/frameworks/base/packages/SystemUI/res/values/alpha-secure-camera.xml";

/** Native camera package substituted into SystemUI secure-camera overlay for native-UI Pixel builds. */
export const NATIVE_CAMERA_PACKAGE = "ai.alphacompute.native.camera";

/** The full chat surface opens by its own action, independently of Home. */
export const NATIVE_ASSISTANT = {
  applicationId: "ai.alphacompute.native.assistant",
  activity: "ai.alphacompute.nativeapp.assistant.AssistantActivity",
  action: "ai.alphacompute.native.assistant.OPEN",
} as const;

/** Alpha OS platform modules staged alongside Launcher3 and the native app suite on Pixel 10a. */
export const PIXEL_NATIVE_PLATFORM_MODULES = [
  "control-bridge",
  "sandboxed-play",
  "themes",
  "seedvault",
] as const;

/** Pure-native Alpha NEXT APK descriptor for production Pixel 10a suite staging. */
export interface NativeSuiteEntry {
  readonly moduleName: string;
  readonly apkName: string;
  readonly signedAsset: string;
  readonly applicationId: string;
  readonly launcherActivity: string | null;
  readonly replacesThinPackage: string | null;
  readonly stockOverrides: readonly string[];
}

/** Non-overlapping thin-suite app entry parsed from apps/app/android/suite/apps.json. */
export interface ThinSuiteApp {
  readonly id: string;
  readonly applicationId: string;
  readonly permissions: readonly string[];
}

/** Extracted arm64 native shared library staged alongside a prebuilt APK. */
export interface ExtractedNativeLib {
  readonly name: string;
  readonly sha256: string;
  readonly executable: boolean;
}

/** Inputs required to layer normal-AOSP Alpha NEXT onto a staged Pixel 10a product. */
export interface PixelNativeSuiteStageOptions {
  readonly repoRoot: string;
  readonly stagedDir: string;
  readonly suiteApksDir: string;
  readonly purpose?: "release" | "qualification";
  readonly aospRoot?: string;
  readonly aapt: string;
  readonly apksigner: string;
}

/** Verified summary returned after staging Headless Core and the Alpha NEXT suite. */
export interface PixelNativeSuiteStageResult {
  readonly headlessCoreApk: string;
  readonly headlessCoreSha256: string;
  readonly signerSha256: string;
  readonly nativeApkCount: number;
  readonly thinApkCount: number;
  readonly skippedThinIds: readonly string[];
  readonly launcherForegroundPatch: "applied" | "already-applied" | "skipped";
  readonly screenshotActionPatch: "applied" | "already-applied" | "skipped";
  readonly launcherNoBouncePatch: "applied" | "already-applied" | "skipped";
  readonly launcherHotseatPatch: "applied" | "already-applied" | "skipped";
  readonly launcherHiddenHandlePatch: "applied" | "already-applied" | "skipped";
  readonly firstKeyboardPatch: "applied" | "already-applied" | "skipped";
  readonly nativeAppOpsPatch: "applied" | "already-applied" | "skipped";
  readonly provisionOobePatch: "applied" | "already-applied" | "skipped";
  readonly provisionPrivappPatch: "applied" | "already-applied" | "skipped";
  readonly wallpaperSha256: string;
  readonly bootAnimationSha256: string;
  readonly suiteChecksums: string;
  readonly suiteManifestFile: string;
  readonly suiteManifestSha256: string;
}

/** Verified dimensions and digest for a staged AOSP default_wallpaper PNG asset. */
export interface StagedDefaultWallpaper {
  readonly sha256: string;
  readonly bytes: number;
  readonly width: number;
  readonly height: number;
}

const CORE_PACKAGE = "ai.alphacompute.alphaphone";
const SCREENSHOT_ACTION_MANIFEST = "apps/app/aosp/branding/screenshot-action/manifest.json";
const LAUNCHER_NO_BOUNCE_MANIFEST = "apps/app/aosp/launcher3/patches/disable-discovery-bounce/manifest.json";
const LAUNCHER_HOTSEAT_MANIFEST = "apps/app/aosp/launcher3/patches/partner-hotseat-columns/manifest.json";
const LAUNCHER_HIDDEN_HANDLE_MANIFEST = "apps/app/aosp/branding/hidden-navigation-handle/manifest.json";
const FIRST_KEYBOARD_MANIFEST = "apps/app/aosp/heliboard/patches/first-boot/manifest.json";
const NATIVE_APPOPS_MANIFEST = "apps/app/aosp/native-suite/patches/native-appops/manifest.json";
const PROVISION_OOBE_MANIFEST = "apps/app/aosp/native-suite/patches/provision-oobe/manifest.json";
const PROVISION_PRIVAPP_MANIFEST = "apps/app/aosp/native-suite/patches/provision-privapp/manifest.json";
const PNG_SIGNATURE = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
const SHA256_RE = /^[0-9a-f]{64}$/;
const SAFE_APK_NAME_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.apk$/;
const SAFE_SO_NAME_RE = /^lib[A-Za-z0-9_.+-]+\.so$/;
const EXECUTABLE_LIBS = new Set(["libeliza_node.so", "libnode.so"]);
const REPLACED_THIN_IDS = new Set([
  "phone",
  "messages",
  "contacts",
  "browser",
  "inbox",
  "telegram",
  "slack",
  "calendar",
  "clock",
  "reminders",
  "camera",
  "photos",
  "maps",
  "notes",
  "files",
  "workflows",
  "wallet",
  "settings",
]);
const PRIVILEGED_PERMS = new Set([
  "android.permission.INSTALL_SELF_UPDATES",
  "android.permission.READ_PRIVILEGED_PHONE_STATE",
  "android.permission.WRITE_SECURE_SETTINGS",
]);
const THIN_STOCK_OVERRIDES: Readonly<Record<string, readonly string[]>> = {
  contacts: ["Contacts"],
  calendar: ["Calendar"],
  clock: ["DeskClock"],
  camera: ["Camera2"],
  photos: ["Gallery2"],
  browser: ["Browser2"],
};

/** All 21 pure-native Kotlin/Compose APKs shipped in normal-AOSP Alpha NEXT builds. */
export const PIXEL_NATIVE_SUITE_ENTRIES: readonly NativeSuiteEntry[] = [
  {
    moduleName: "AlphaOsSettings",
    apkName: "AlphaOsSettings.apk",
    signedAsset: "alpha-os-settings-release.apk",
    applicationId: "ai.alphacompute.os.settings",
    launcherActivity: "ai.alphacompute.os.settings.AlphaSettingsHubActivity",
    replacesThinPackage: "ai.alphacompute.settings",
    stockOverrides: [],
  },
  {
    moduleName: "AlphaOverlay",
    apkName: "AlphaOverlay.apk",
    signedAsset: "alpha-overlay-release.apk",
    applicationId: "ai.alphacompute.os.overlay",
    launcherActivity: null,
    replacesThinPackage: null,
    stockOverrides: [],
  },
  {
    moduleName: "AlphaAssistant",
    apkName: "AlphaAssistant.apk",
    signedAsset: "alpha-native-assistant-release.apk",
    applicationId: NATIVE_ASSISTANT.applicationId,
    launcherActivity: null,
    replacesThinPackage: null,
    stockOverrides: ["QuickSearchBox"],
  },
  {
    moduleName: "AlphaNativePhone",
    apkName: "AlphaNativePhone.apk",
    signedAsset: "alpha-native-phone-release.apk",
    applicationId: "ai.alphacompute.native.phone",
    launcherActivity: "ai.alphacompute.nativeapp.phone.PhoneActivity",
    replacesThinPackage: "ai.alphacompute.phone",
    stockOverrides: ["Dialer"],
  },
  {
    moduleName: "AlphaMessages",
    apkName: "AlphaMessages.apk",
    signedAsset: "alpha-native-messages-release.apk",
    applicationId: "ai.alphacompute.native.messages",
    launcherActivity: "ai.alphacompute.nativeapp.messages.MessagesActivity",
    replacesThinPackage: "ai.alphacompute.messages",
    stockOverrides: ["messaging"],
  },
  {
    moduleName: "AlphaNotes",
    apkName: "AlphaNotes.apk",
    signedAsset: "alpha-native-notes-release.apk",
    applicationId: "ai.alphacompute.native.notes",
    launcherActivity: "ai.alphacompute.nativeapp.notes.NotesActivity",
    replacesThinPackage: "ai.alphacompute.notes",
    stockOverrides: [],
  },
  {
    moduleName: "AlphaContacts",
    apkName: "AlphaContacts.apk",
    signedAsset: "alpha-native-contacts-release.apk",
    applicationId: "ai.alphacompute.native.contacts",
    launcherActivity: "ai.alphacompute.nativeapp.contacts.ContactsActivity",
    replacesThinPackage: "ai.alphacompute.contacts",
    stockOverrides: ["Contacts"],
  },
  {
    moduleName: "AlphaBrowser",
    apkName: "AlphaBrowser.apk",
    signedAsset: "alpha-native-browser-release.apk",
    applicationId: "ai.alphacompute.native.browser",
    launcherActivity: "ai.alphacompute.nativeapp.browser.BrowserActivity",
    replacesThinPackage: "ai.alphacompute.browser",
    stockOverrides: ["Browser2"],
  },
  {
    moduleName: "AlphaInbox",
    apkName: "AlphaInbox.apk",
    signedAsset: "alpha-native-inbox-release.apk",
    applicationId: "ai.alphacompute.native.inbox",
    launcherActivity: "ai.alphacompute.nativeapp.inbox.InboxActivity",
    replacesThinPackage: "ai.alphacompute.inbox",
    stockOverrides: [],
  },
  {
    moduleName: "AlphaTelegram",
    apkName: "AlphaTelegram.apk",
    signedAsset: "alpha-native-telegram-release.apk",
    applicationId: "ai.alphacompute.native.telegram",
    launcherActivity: "ai.alphacompute.nativeapp.telegram.TelegramActivity",
    replacesThinPackage: "ai.alphacompute.telegram",
    stockOverrides: [],
  },
  {
    moduleName: "AlphaSlack",
    apkName: "AlphaSlack.apk",
    signedAsset: "alpha-native-slack-release.apk",
    applicationId: "ai.alphacompute.native.slack",
    launcherActivity: "ai.alphacompute.nativeapp.slack.SlackActivity",
    replacesThinPackage: "ai.alphacompute.slack",
    stockOverrides: [],
  },
  {
    moduleName: "AlphaSignal",
    apkName: "AlphaSignal.apk",
    signedAsset: "alpha-native-signal-release.apk",
    applicationId: "ai.alphacompute.native.signal",
    launcherActivity: "ai.alphacompute.nativeapp.signal.SignalActivity",
    replacesThinPackage: null,
    stockOverrides: [],
  },
  {
    moduleName: "AlphaCalendar",
    apkName: "AlphaCalendar.apk",
    signedAsset: "alpha-native-calendar-release.apk",
    applicationId: "ai.alphacompute.native.calendar",
    launcherActivity: "ai.alphacompute.nativeapp.calendar.CalendarActivity",
    replacesThinPackage: "ai.alphacompute.calendar",
    stockOverrides: ["Calendar"],
  },
  {
    moduleName: "AlphaClock",
    apkName: "AlphaClock.apk",
    signedAsset: "alpha-native-clock-release.apk",
    applicationId: "ai.alphacompute.native.clock",
    launcherActivity: "ai.alphacompute.nativeapp.clock.ClockActivity",
    replacesThinPackage: "ai.alphacompute.clock",
    stockOverrides: ["DeskClock"],
  },
  {
    moduleName: "AlphaReminders",
    apkName: "AlphaReminders.apk",
    signedAsset: "alpha-native-reminders-release.apk",
    applicationId: "ai.alphacompute.native.reminders",
    launcherActivity: "ai.alphacompute.nativeapp.reminders.RemindersActivity",
    replacesThinPackage: "ai.alphacompute.reminders",
    stockOverrides: [],
  },
  {
    moduleName: "AlphaCamera",
    apkName: "AlphaCamera.apk",
    signedAsset: "alpha-native-camera-release.apk",
    applicationId: "ai.alphacompute.native.camera",
    launcherActivity: "ai.alphacompute.nativeapp.camera.CameraActivity",
    replacesThinPackage: "ai.alphacompute.camera",
    stockOverrides: ["Camera2"],
  },
  {
    moduleName: "AlphaPhotos",
    apkName: "AlphaPhotos.apk",
    signedAsset: "alpha-native-photos-release.apk",
    applicationId: "ai.alphacompute.native.photos",
    launcherActivity: "ai.alphacompute.nativeapp.photos.PhotosActivity",
    replacesThinPackage: "ai.alphacompute.photos",
    stockOverrides: ["Gallery2"],
  },
  {
    moduleName: "AlphaMaps",
    apkName: "AlphaMaps.apk",
    signedAsset: "alpha-native-maps-release.apk",
    applicationId: "ai.alphacompute.native.maps",
    launcherActivity: "ai.alphacompute.nativeapp.maps.MapsActivity",
    replacesThinPackage: "ai.alphacompute.maps",
    stockOverrides: [],
  },
  {
    moduleName: "AlphaFiles",
    apkName: "AlphaFiles.apk",
    signedAsset: "alpha-native-files-release.apk",
    applicationId: "ai.alphacompute.native.files",
    launcherActivity: "ai.alphacompute.nativeapp.files.FilesActivity",
    replacesThinPackage: "ai.alphacompute.files",
    stockOverrides: [],
  },
  {
    moduleName: "AlphaWorkflows",
    apkName: "AlphaWorkflows.apk",
    signedAsset: "alpha-native-workflows-release.apk",
    applicationId: "ai.alphacompute.native.workflows",
    launcherActivity: "ai.alphacompute.nativeapp.workflows.WorkflowsActivity",
    replacesThinPackage: "ai.alphacompute.workflows",
    stockOverrides: [],
  },
  {
    moduleName: "AlphaWallet",
    apkName: "AlphaWallet.apk",
    signedAsset: "alpha-native-wallet-release.apk",
    applicationId: "ai.alphacompute.native.wallet",
    launcherActivity: "ai.alphacompute.nativeapp.wallet.WalletActivity",
    replacesThinPackage: "ai.alphacompute.wallet",
    stockOverrides: [],
  },
];

const NATIVE_STOCK_OVERRIDES = new Set(PIXEL_NATIVE_SUITE_ENTRIES.flatMap((entry) => entry.stockOverrides));

function sha256Bytes(bytes: Buffer): string {
  return createHash("sha256").update(bytes).digest("hex");
}

function sha256File(filePath: string): string {
  return sha256Bytes(readFileSync(filePath));
}

function readJsonRecord(filePath: string, label: string): Record<string, unknown> {
  const parsed: unknown = JSON.parse(readFileSync(filePath, "utf8"));
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
    throw new Error(`Invalid ${label}: expected a JSON object`);
  }
  return parsed as Record<string, unknown>;
}

/** Parses a SHA256SUMS.txt manifest strictly into a basename-to-digest map. */
export function parseSuiteChecksums(raw: string): ReadonlyMap<string, string> {
  const entries = new Map<string, string>();
  const lines = raw.split(/\r?\n/).filter((line) => line.trim() !== "");
  if (lines.length === 0) throw new Error("Suite SHA256SUMS.txt is empty");
  for (const line of lines) {
    const match = /^([0-9a-f]{64})[ \t]+\*?([^\r\n]+)$/.exec(line);
    const digest = match?.[1];
    const name = match?.[2];
    if (digest === undefined || name === undefined || !SAFE_APK_NAME_RE.test(name)) {
      throw new Error(`Invalid suite checksum entry: ${line}`);
    }
    if (entries.has(name)) throw new Error(`Duplicate suite checksum entry: ${name}`);
    entries.set(name, digest);
  }
  return entries;
}

/** Verifies SHA256SUMS.txt integrity and confirms every required APK is covered and unchanged. */
export function verifySuiteChecksums(suiteDir: string, requiredFiles: readonly string[]): ReadonlyMap<string, string> {
  const checksumPath = path.join(suiteDir, "SHA256SUMS.txt");
  if (!existsSync(checksumPath)) throw new Error(`Missing suite checksum manifest: ${checksumPath}`);
  const expected = parseSuiteChecksums(readFileSync(checksumPath, "utf8"));
  for (const required of requiredFiles) {
    if (!expected.has(required)) throw new Error(`Suite SHA256SUMS.txt does not cover required APK ${required}`);
  }
  const verified = new Map<string, string>();
  for (const [name, digest] of expected) {
    const filePath = path.join(suiteDir, name);
    if (!existsSync(filePath) || !lstatSync(filePath).isFile()) {
      throw new Error(`Missing suite APK listed in SHA256SUMS.txt: ${name}`);
    }
    const actual = sha256File(filePath);
    if (actual !== digest) throw new Error(`SHA-256 mismatch for suite APK ${name}`);
    verified.set(name, actual);
  }
  return verified;
}

/** Verifies an APK carries exactly one apksigner certificate and returns its lowercase SHA-256. */
export function readSingleApkSignerSha256(apkFile: string, apksignerPath: string): string {
  const output = execFileSync(apksignerPath, ["verify", "--print-certs", apkFile], {
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
  });
  const matches = [...output.matchAll(/^Signer #[0-9]+ certificate SHA-256 digest:[ \t]*([0-9a-fA-F]{64})$/gm)];
  const digest = matches[0]?.[1]?.toLowerCase();
  if (matches.length !== 1 || digest === undefined || !SHA256_RE.test(digest)) {
    throw new Error(`APK ${path.basename(apkFile)} does not have exactly one verified signing certificate`);
  }
  return digest;
}

function suiteVersion(options: PixelNativeSuiteStageOptions): string | undefined {
  const file = path.join(options.suiteApksDir, "build-manifest.json");
  const release = options.purpose === "release";
  if (!existsSync(file)) {
    if (release) throw new Error("Missing suite build manifest for Pixel release");
    return undefined;
  }
  const { requestedVersionCode, resolvedVersion } = readJsonRecord(file, "suite build manifest");
  const code = release ? resolvedVersion : requestedVersionCode;
  if (!release && (code === undefined || code === "")) return undefined;
  if (typeof code !== "string" || !/^[1-9][0-9]{0,9}$/.test(code) || Number(code) > 2_100_000_000) {
    throw new Error(release ? "Invalid resolvedVersion in suite build manifest" : "Invalid requestedVersionCode in suite build manifest");
  }
  if (release && requestedVersionCode !== "" && requestedVersionCode !== code) {
    throw new Error("Requested and resolved suite versions disagree");
  }
  return code;
}

function verifySuiteIdentity(apk: string, applicationId: string, requested: string | undefined, aapt: string): void {
  const badging = execFileSync(aapt, ["dump", "badging", apk], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
  const identity = /^package: name='([^']+)' versionCode='([1-9][0-9]*)'/m.exec(badging);
  if (identity?.[1] !== applicationId) {
    throw new Error(`Suite APK ${path.basename(apk)} must declare package ${applicationId}`);
  }
  const entry = PIXEL_NATIVE_SUITE_ENTRIES.find(app => app.applicationId === applicationId);
  if (entry?.launcherActivity === null && /^launchable-activity:/m.test(badging)) {
    throw new Error(`Suite APK ${entry.apkName} must not expose a launcher icon`);
  }
  if (requested !== undefined && identity[2] !== requested) {
    throw new Error(`Suite APK ${path.basename(apk)} versionCode ${identity[2]} does not match requested ${requested}`);
  }
}

/** Confirms a Headless Core APK belongs to Alpha, declares Autofill, and declares no CATEGORY_HOME. */
export function assertHeadlessCoreManifest(apkFile: string, aaptPath: string): void {
  const isAapt2 = path.basename(aaptPath).startsWith("aapt2");
  const args = isAapt2
    ? ["dump", "xmltree", apkFile, "--file", "AndroidManifest.xml"]
    : ["dump", "xmltree", apkFile, "AndroidManifest.xml"];
  const xmlTree = execFileSync(aaptPath, args, { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
  if (!xmlTree.includes(`"${CORE_PACKAGE}"`)) {
    throw new Error(`Headless Core APK ${path.basename(apkFile)} does not declare package ${CORE_PACKAGE}`);
  }
  if (xmlTree.includes("android.intent.category.HOME")) {
    throw new Error(`Refusing Headless Core APK ${path.basename(apkFile)}: manifest declares CATEGORY_HOME`);
  }
  if (!xmlTree.includes("android.permission.BIND_AUTOFILL_SERVICE")) {
    throw new Error(`Headless Core APK ${path.basename(apkFile)} does not declare BIND_AUTOFILL_SERVICE`);
  }
}

/** Resolves a signed pure-native APK basename inside suiteDir, preferring release-suite-apks names. */
export function resolveSignedNativeApk(suiteDir: string, entry: NativeSuiteEntry): string {
  for (const candidate of [entry.signedAsset, entry.apkName]) {
    const full = path.join(suiteDir, candidate);
    if (existsSync(full) && lstatSync(full).isFile()) return candidate;
  }
  throw new Error(`Missing signed pure-native APK ${entry.signedAsset} (${entry.apkName}) in ${suiteDir}`);
}

/** Resolves a signed thin-suite APK basename inside suiteDir for a given suite app ID. */
export function resolveSignedThinApk(suiteDir: string, appId: string): string {
  for (const candidate of [`alpha-thin-${appId}-release.apk`, `${appId}-release.apk`, `${appId}.apk`]) {
    const full = path.join(suiteDir, candidate);
    if (existsSync(full) && lstatSync(full).isFile()) return candidate;
  }
  throw new Error(`Missing signed thin-suite APK alpha-thin-${appId}-release.apk in ${suiteDir}`);
}

/** Replaces thin app favorites with their native launcher activities. */
export function rewritePartnerLayoutForNative(xml: string): string {
  let rendered = xml;
  for (const entry of PIXEL_NATIVE_SUITE_ENTRIES) {
    if (entry.replacesThinPackage === null || entry.launcherActivity === null) continue;
    const escaped = entry.replacesThinPackage.replaceAll(".", "\\.");
    const pattern = new RegExp(
      `(<favorite\\s+className=")ai\\.alphacompute\\.thinapp\\.ThinAppActivity("\\s+packageName=")${escaped}(")`,
      "g",
    );
    rendered = rendered.replace(pattern, `$1${entry.launcherActivity}$2${entry.applicationId}$3`);
  }
  const layout = rendered.replace(/<!--[\s\S]*?-->/g, "");
  const favorites = layout.match(/<favorite\b[^>]*>/g) ?? [];
  for (const { applicationId, launcherActivity } of PIXEL_NATIVE_SUITE_ENTRIES) {
    if (launcherActivity !== null && !favorites.some((tag) =>
      tag.includes(`packageName="${applicationId}"`) && tag.includes(`className="${launcherActivity}"`))) {
      throw new Error(`Alpha Home partner layout is missing ${applicationId}/${launcherActivity}`);
    }
  }
  return rendered;
}

/** Rewrites SystemUI's staged alpha-secure-camera.xml gesture package to the pure-native Alpha Camera. */
export function renderNativeSecureCameraOverlay(xml: string): string {
  const pattern = /(<string\s+name="config_cameraGesturePackage"[^>]*>)[^<]+(<\/string>)/;
  if (!pattern.test(xml)) {
    throw new Error("alpha-secure-camera.xml is missing config_cameraGesturePackage");
  }
  return xml.replace(pattern, `$1${NATIVE_CAMERA_PACKAGE}$2`);
}

// spec/app/image/index.md, "The branding packet is staged only into a production Pixel 10a"
function stageBootAnimation(repoRoot: string, suiteOut: string): string {
  const zip = path.join(suiteOut, "branding/generated/bootanimation.zip");
  mkdirSync(path.dirname(zip), { recursive: true });
  const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin/java") : "java";
  execFileSync(java, [
    "-Djava.awt.headless=true", path.join(repoRoot, "apps/app/scripts/AlphaBootAnimation.java"),
    path.join(repoRoot, "packages/design-system/brand/mark.svg"),
    path.join(repoRoot, "apps/app/android/alpha-native/alpha-apps/reminders/src/main/res/font/denton.ttf"),
    zip,
  ], { stdio: ["ignore", "ignore", "pipe"] });
  execFileSync("unzip", ["-tqq", zip], { stdio: "pipe" });
  return sha256File(zip);
}

/** Validates the canonical Alpha OLED wallpaper PNG and stages it as AlphaFrameworkOverlay's default_wallpaper drawable. */
export function stageDefaultWallpaper(repoRoot: string, suiteOut: string): StagedDefaultWallpaper {
  const sourcePath = path.join(repoRoot, ALPHA_NEXT_WALLPAPER_SOURCE);
  if (!existsSync(sourcePath) || !lstatSync(sourcePath).isFile()) {
    throw new Error(`Missing Alpha NEXT default wallpaper PNG: ${sourcePath}`);
  }
  const bytes = readFileSync(sourcePath);
  if (bytes.length < 24 || !bytes.subarray(0, 8).equals(PNG_SIGNATURE) || bytes.subarray(12, 16).toString("ascii") !== "IHDR") {
    throw new Error(`Invalid PNG header in Alpha NEXT default wallpaper: ${sourcePath}`);
  }
  const width = bytes.readUInt32BE(16);
  const height = bytes.readUInt32BE(20);
  if (width === 0 || height === 0) {
    throw new Error(`Invalid PNG dimensions (${width}x${height}) in Alpha NEXT default wallpaper: ${sourcePath}`);
  }
  const destination = path.join(suiteOut, FRAMEWORK_DEFAULT_WALLPAPER_REL);
  mkdirSync(path.dirname(destination), { recursive: true });
  writeFileSync(destination, bytes);
  return { sha256: sha256Bytes(bytes), bytes: bytes.length, width, height };
}

/** Extracts arm64-v8a shared libraries from an APK into destinationDir and returns their digests. */
export function extractArm64StoredLibs(apkPath: string, destinationDir: string): readonly ExtractedNativeLib[] {
  const listing = execFileSync("unzip", ["-Z1", apkPath], {
    encoding: "utf8",
    maxBuffer: 16 << 20,
    stdio: ["ignore", "pipe", "pipe"],
  });
  const libs = listing
    .split(/\r?\n/)
    .filter((entry) => entry.startsWith("lib/arm64-v8a/") && entry.endsWith(".so"))
    .sort();
  const extracted: ExtractedNativeLib[] = [];
  for (const entry of libs) {
    const name = entry.slice("lib/arm64-v8a/".length);
    if (!SAFE_SO_NAME_RE.test(name)) throw new Error(`Invalid arm64 native library name in ${path.basename(apkPath)}: ${entry}`);
    const data = execFileSync("unzip", ["-p", apkPath, entry], {
      maxBuffer: 256 << 20,
      stdio: ["ignore", "pipe", "pipe"],
    });
    mkdirSync(destinationDir, { recursive: true });
    writeFileSync(path.join(destinationDir, name), data);
    extracted.push({ name, sha256: sha256Bytes(data), executable: EXECUTABLE_LIBS.has(name) });
  }
  return extracted;
}

function thinModuleName(appId: string): string {
  const pascal = appId
    .split("-")
    .map((part) => (part.length === 0 ? "" : `${part.slice(0, 1).toUpperCase()}${part.slice(1)}`))
    .join("");
  return `Alpha${pascal}`;
}

function readThinSuiteApps(repoRoot: string): { readonly active: readonly ThinSuiteApp[]; readonly skippedIds: readonly string[] } {
  const registryPath = path.join(repoRoot, "apps/app/android/suite/apps.json");
  const raw = readJsonRecord(registryPath, "suite registry");
  const apps = raw.apps;
  if (!Array.isArray(apps) || apps.length === 0) throw new Error("Suite registry apps array is empty");
  const active: ThinSuiteApp[] = [];
  const skippedIds: string[] = [];
  for (const item of apps) {
    if (typeof item !== "object" || item === null || Array.isArray(item)) throw new Error("Invalid suite app entry");
    const row = item as Record<string, unknown>;
    const id = typeof row.id === "string" ? row.id : "";
    const applicationId = typeof row.applicationId === "string" ? row.applicationId : "";
    const permissions = Array.isArray(row.permissions) && row.permissions.every((p): p is string => typeof p === "string") ? row.permissions : null;
    if (!/^[a-z][a-z0-9-]*$/.test(id) || applicationId === "" || permissions === null) {
      throw new Error(`Invalid suite app descriptor in ${registryPath}`);
    }
    if (id === "core") continue;
    if (REPLACED_THIN_IDS.has(id)) {
      skippedIds.push(id);
      continue;
    }
    active.push({ id, applicationId, permissions });
  }
  return { active, skippedIds };
}

export function verifyHeadlessRuntime(root: string, apk: string, abi: "arm64-v8a" | "x86_64"): void {
  const verifier = path.join(root, "apps/app/aosp/native-suite/verify_archived_apks.py");
  execFileSync("python3", [verifier, "--core-only", apk, abi], { stdio: ["ignore", "ignore", "pipe"] });
}

/** Check the two installed boot sequences against this build's native suite before upload. */
export function verifyPixelBootAnimation(repoRoot: string, archive: string, digest: string, env: NodeJS.ProcessEnv): void {
  if (!/^[a-f0-9]{64}$/.test(digest)) throw new Error("Missing staged Pixel boot animation digest");
  execFileSync("python3", [
    "-I", "-B", path.join(repoRoot, "apps/app/aosp/native-suite/verify_archived_apks.py"),
    "--boot-animation", archive, digest,
  ], { env, stdio: ["ignore", "ignore", "pipe"] });
}

/** Check each presigned app in place against the independently admitted release checksums. */
export function verifyPixelNativeApks(repoRoot: string, archive: string, checksums: string, launcher: string, env: NodeJS.ProcessEnv): void {
  const admitted = parseSuiteChecksums(checksums);
  if (admitted.get(HEADLESS_CORE_APK_NAME) !== launcher) throw new Error("Suite checksums do not match Headless Core");
  const expected = new Map<string, string>();
  function requireApk(moduleName: string, source: string, directory: string) {
    const name = `${directory}/${moduleName}/${moduleName}.apk`;
    const digest = admitted.get(source);
    if (digest === undefined || expected.has(name)) throw new Error(`Missing or ambiguous suite APK ${source}`);
    expected.set(name, digest);
  }
  requireApk("AlphaPhone", HEADLESS_CORE_APK_NAME, "PRODUCT/priv-app");
  for (const app of PIXEL_NATIVE_SUITE_ENTRIES) {
    const privileged = app.moduleName === "AlphaOsSettings" || app.moduleName === "AlphaOverlay";
    requireApk(app.moduleName, app.signedAsset, privileged ? "SYSTEM_EXT/priv-app" : "PRODUCT/app");
  }
  for (const app of readThinSuiteApps(repoRoot).active) {
    const privileged = app.permissions.some((permission) => PRIVILEGED_PERMS.has(permission));
    requireApk(thinModuleName(app.id), `alpha-thin-${app.id}-release.apk`, privileged ? "PRODUCT/priv-app" : "PRODUCT/app");
  }
  execFileSync("python3", [path.join(repoRoot, "apps/app/aosp/native-suite/verify_archived_apks.py"), archive, ...NATIVE_STOCK_OVERRIDES], {
    env, input: JSON.stringify(Object.fromEntries(expected)), stdio: ["pipe", "ignore", "pipe"],
  });
}

function copyTreeClean(sourceDir: string, targetDir: string): void {
  mkdirSync(targetDir, { recursive: true });
  for (const entry of readdirSync(sourceDir, { withFileTypes: true })) {
    if (entry.name === ".git" || entry.name === "__pycache__" || entry.name === "node_modules") continue;
    const src = path.join(sourceDir, entry.name);
    const dst = path.join(targetDir, entry.name);
    if (entry.isDirectory()) copyTreeClean(src, dst);
    else if (entry.isFile()) copyFileSync(src, dst);
  }
}

function rewriteCoreBlueprintAndFs(stagedDir: string, libs: readonly ExtractedNativeLib[], headlessSha256: string): void {
  const bpPath = path.join(stagedDir, "Android.bp");
  if (existsSync(bpPath)) {
    const currentBp = readFileSync(bpPath, "utf8");
    const stripped = currentBp.replace(/\nprebuilt_priv_app_native\s*\{[\s\S]*?\n\}\n/g, "\n");
    const nativeNames = libs.map((_, idx) => `AlphaPhone_native_${String(idx)}`);
    const requiredLine = nativeNames.length > 0 ? `    required: [${nativeNames.map((n) => `"${n}"`).join(", ")}],\n` : "";
    const updatedApp = stripped.replace(
      /(android_app_import\s*\{[\s\S]*?name:\s*"AlphaPhone",[\s\S]*?)(?:[ \t]*required:\s*\[[^\]]*\],\n)?([ \t]*dex_preopt:)/,
      `$1${requiredLine}$2`,
    );
    const nativeBlocks = libs
      .map((lib, idx) => [
        "",
        "prebuilt_priv_app_native {",
        `    name: "AlphaPhone_native_${String(idx)}",`,
        `    src: "native-arm64/${lib.name}",`,
        `    filename: "${lib.name}",`,
        '    relative_install_path: "AlphaPhone/lib/arm64",',
        "    product_specific: true,",
        "}",
      ].join("\n"))
      .join("\n");
    writeFileSync(bpPath, `${updatedApp.trimEnd()}${nativeBlocks}\n`);
  }
  const configFsPath = path.join(stagedDir, "config.fs");
  if (libs.length > 0) {
    const content = libs
      .map((lib) => `[product/priv-app/AlphaPhone/lib/arm64/${lib.name}]\nmode: ${lib.executable ? "0755" : "0644"}\nuser: AID_ROOT\ngroup: AID_ROOT\ncaps: 0\n\n`)
      .join("");
    writeFileSync(configFsPath, content);
  } else if (existsSync(configFsPath)) {
    rmSync(configFsPath, { force: true });
  }
  const nativeReportPath = path.join(stagedDir, "native-libraries.json");
  if (existsSync(nativeReportPath)) {
    const report = readJsonRecord(nativeReportPath, "native-libraries.json");
    report.apkSha256 = headlessSha256;
    report.libraries = libs.map((lib) => ({
      apkEntry: `lib/arm64-v8a/${lib.name}`,
      path: `native-arm64/${lib.name}`,
      installPath: `/product/priv-app/AlphaPhone/lib/arm64/${lib.name}`,
      mode: lib.executable ? "0755" : "0644",
      sha256: lib.sha256,
    }));
    writeFileSync(nativeReportPath, `${JSON.stringify(report, null, 2)}\n`);
  }
}

function applyHeadlessCoreToStage(stagedDir: string, headlessCoreApk: string, headlessCoreSha256: string): void {
  copyFileSync(headlessCoreApk, path.join(stagedDir, "Launcher.apk"));
  const nativeDir = path.join(stagedDir, "native-arm64");
  rmSync(nativeDir, { recursive: true, force: true });
  const coreLibs = extractArm64StoredLibs(headlessCoreApk, nativeDir);
  rewriteCoreBlueprintAndFs(stagedDir, coreLibs, headlessCoreSha256);

  const homeXml = path.join(stagedDir, "provisioning/preferred-apps/launcher-home.xml");
  if (existsSync(homeXml)) rmSync(homeXml, { force: true });
  const productMk = path.join(stagedDir, "product.mk");
  if (existsSync(productMk)) {
    const filtered = readFileSync(productMk, "utf8")
      .split(/\r?\n/)
      .filter((line) => !line.includes("preferred-apps/launcher-home.xml"))
      .join("\n");
    writeFileSync(productMk, filtered.endsWith("\n") ? filtered : `${filtered}\n`);
  }

  const telephonyDefaultsDir = path.join(stagedDir, "brand/image-features/telephony-defaults");
  if (existsSync(telephonyDefaultsDir)) rmSync(telephonyDefaultsDir, { recursive: true, force: true });
  const imageFeaturesMk = path.join(stagedDir, "brand/image-features/product.mk");
  if (existsSync(imageFeaturesMk)) {
    const filtered = readFileSync(imageFeaturesMk, "utf8")
      .split(/\r?\n/)
      .filter((line) => !line.includes("alpha_telephony_defaults_dir"))
      .join("\n");
    writeFileSync(imageFeaturesMk, filtered.endsWith("\n") ? filtered : `${filtered}\n`);
  }

  const provisioningConfig = path.join(stagedDir, "provisioning/overlay/frameworks/base/core/res/res/values/config.xml");
  if (existsSync(provisioningConfig)) {
    const markerPath = path.join(stagedDir, "launcher-features/core-provisioning/overlay/frameworks/base/core/res/res/values/config.xml");
    mkdirSync(path.dirname(markerPath), { recursive: true });
    copyFileSync(provisioningConfig, markerPath);
  }

  const physicalProductPath = path.join(stagedDir, "physical-product.json");
  const product = readJsonRecord(physicalProductPath, "physical-product.json");
  const launcher = product.launcher;
  if (typeof launcher !== "object" || launcher === null || Array.isArray(launcher)) {
    throw new Error("physical-product.json is missing launcher record");
  }
  (launcher as Record<string, unknown>).apkSha256 = headlessCoreSha256;
  writeFileSync(physicalProductPath, `${JSON.stringify(product, null, 2)}\n`);

  const launcherRecordPath = path.join(stagedDir, "launcher.json");
  if (existsSync(launcherRecordPath)) {
    const record = readJsonRecord(launcherRecordPath, "launcher.json");
    if (typeof record.descriptor === "object" && record.descriptor !== null) {
      (record.descriptor as Record<string, unknown>).apkSha256 = headlessCoreSha256;
    }
    if (typeof record.evidence === "object" && record.evidence !== null) {
      (record.evidence as Record<string, unknown>).apkSha256 = headlessCoreSha256;
    }
    writeFileSync(launcherRecordPath, `${JSON.stringify(record, null, 2)}\n`);
  }
}

function writeThinSuiteArtifacts(
  suiteOut: string,
  thinRows: readonly { readonly app: ThinSuiteApp; readonly libs: readonly ExtractedNativeLib[] }[],
): { readonly hasPrivapp: boolean; readonly hasNatives: boolean } {
  const privApps = thinRows.filter(({ app }) => app.permissions.some((perm) => PRIVILEGED_PERMS.has(perm)));
  const blocks: string[] = ['package {\n    default_applicable_licenses: ["Android-Apache-2.0"],\n}'];
  const fsEntries: string[] = [];

  for (const { app, libs } of thinRows) {
    const modName = thinModuleName(app.id);
    const privileged = app.permissions.some((perm) => PRIVILEGED_PERMS.has(perm));
    const overrides = (THIN_STOCK_OVERRIDES[app.id] ?? []).filter((name) => !NATIVE_STOCK_OVERRIDES.has(name));
    const nativeMods = libs.map((_, idx) => `${modName}_native_${String(idx)}`);
    const required = [...(privileged ? ["AlphaSuitePrivappPermissions"] : []), ...nativeMods];
    const lines = [
      "android_app_import {",
      `    name: "${modName}",`,
      `    apk: "apks/${app.id}.apk",`,
      "    presigned: true,",
      "    preprocessed: true,",
      "    product_specific: true,",
      ...(privileged ? ["    privileged: true,"] : []),
      ...(overrides.length > 0 ? ["    overrides: [", ...overrides.map((name) => `        "${name}",`), "    ],"] : []),
      "    dex_preopt: {",
      "        enabled: false,",
      "    },",
      ...(required.length > 0 ? ["    required: [", ...required.map((name) => `        "${name}",`), "    ],"] : []),
      "}",
    ];
    blocks.push(lines.join("\n"));

    for (const [idx, lib] of libs.entries()) {
      const rule = privileged ? "prebuilt_priv_app_native" : "prebuilt_app_native";
      const dirKind = privileged ? "priv-app" : "app";
      blocks.push([
        `${rule} {`,
        `    name: "${modName}_native_${String(idx)}",`,
        `    src: "native-arm64/${app.id}/${lib.name}",`,
        `    filename: "${lib.name}",`,
        `    relative_install_path: "${modName}/lib/arm64",`,
        "    product_specific: true,",
        "}",
      ].join("\n"));
      fsEntries.push(`[product/${dirKind}/${modName}/lib/arm64/${lib.name}]\nmode: ${lib.executable ? "0755" : "0644"}\nuser: AID_ROOT\ngroup: AID_ROOT\ncaps: 0\n`);
    }
  }

  if (privApps.length > 0) {
    mkdirSync(path.join(suiteOut, "permissions"), { recursive: true });
    const xmlLines = [
      '<?xml version="1.0" encoding="utf-8"?>',
      "<permissions>",
      ...privApps.flatMap(({ app }) => [
        `    <privapp-permissions package="${app.applicationId}">`,
        ...app.permissions.filter((perm) => PRIVILEGED_PERMS.has(perm)).map((perm) => `        <permission name="${perm}" />`),
        "    </privapp-permissions>",
      ]),
      "</permissions>",
      "",
    ];
    writeFileSync(path.join(suiteOut, "permissions/privapp-permissions-alpha-suite.xml"), xmlLines.join("\n"));
    blocks.push([
      "prebuilt_etc {",
      '    name: "AlphaSuitePrivappPermissions",',
      '    src: "permissions/privapp-permissions-alpha-suite.xml",',
      '    sub_dir: "permissions",',
      '    filename: "privapp-permissions-alpha-suite.xml",',
      "    product_specific: true,",
      "}",
    ].join("\n"));
  }

  writeFileSync(path.join(suiteOut, "Android.bp"), `${blocks.join("\n\n")}\n`);
  if (fsEntries.length > 0) writeFileSync(path.join(suiteOut, "config.fs"), `${fsEntries.join("\n")}\n`);
  return { hasPrivapp: privApps.length > 0, hasNatives: fsEntries.length > 0 };
}

function writeRolesOverlay(suiteOut: string): void {
  const rolesDir = path.join(suiteOut, "roles");
  mkdirSync(path.join(rolesDir, "res/values"), { recursive: true });
  writeFileSync(path.join(rolesDir, "Android.bp"), [
    "package {",
    '    default_applicable_licenses: ["Android-Apache-2.0"],',
    "}",
    "",
    "runtime_resource_overlay {",
    '    name: "AlphaNextRolesOverlay",',
    '    manifest: "AndroidManifest.xml",',
    "    product_specific: true,",
    '    certificate: "platform",',
    '    sdk_version: "current",',
    '    resource_dirs: ["res"],',
    "}",
    "",
  ].join("\n"));
  writeFileSync(path.join(rolesDir, "AndroidManifest.xml"), [
    '<?xml version="1.0" encoding="utf-8"?>',
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android"',
    '    package="ai.alphacompute.alpha.overlay.roles">',
    '    <application android:hasCode="false" />',
    '    <overlay android:targetPackage="android" android:isStatic="true" android:priority="1000" />',
    "</manifest>",
    "",
  ].join("\n"));
  writeFileSync(path.join(rolesDir, "res/values/config.xml"), [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<resources>",
    '    <string name="config_defaultBrowser" translatable="false">ai.alphacompute.native.browser</string>',
    '    <string name="config_defaultNotes" translatable="false">ai.alphacompute.native.notes</string>',
    '    <bool name="config_enableDefaultNotes">true</bool>',
    '    <string name="config_defaultDialer" translatable="false">ai.alphacompute.native.phone</string>',
    '    <string name="config_defaultSms" translatable="false">ai.alphacompute.native.messages</string>',
    '    <string name="config_systemGallery" translatable="false">ai.alphacompute.native.photos</string>',
    "</resources>",
    "",
  ].join("\n"));
}

function writeSuiteMakefile(suiteOut: string, thinApps: readonly ThinSuiteApp[], hasPrivapp: boolean, hasNatives: boolean): void {
  const packages = [
    ...thinApps.map((app) => thinModuleName(app.id)),
    "AlphaNextRolesOverlay",
    ...(hasPrivapp ? ["AlphaSuitePrivappPermissions"] : []),
    "Launcher3QuickStep",
  ];
  const lines = [
    "# Alpha NEXT normal-AOSP native-UI overlay for Pixel 10a (stallion).",
    "alpha_next_suite_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))",
    "PRODUCT_PACKAGES += \\",
    ...packages.map((name, idx) => `    ${name}${idx + 1 < packages.length ? " \\" : ""}`),
    ...(hasNatives ? ["TARGET_FS_CONFIG_GEN += $(alpha_next_suite_dir)/config.fs"] : []),
    "$(call inherit-product, $(alpha_next_suite_dir)/branding/branding.mk)",
    "SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(alpha_next_suite_dir)/branding/launcher-policy",
    "$(call inherit-product, $(alpha_next_suite_dir)/launcher3/launcher3.mk)",
    "$(call inherit-product, $(alpha_next_suite_dir)/control-bridge/control-bridge.mk)",
    "$(call inherit-product, $(alpha_next_suite_dir)/sandboxed-play/sandboxed-play.mk)",
    "$(call inherit-product, $(alpha_next_suite_dir)/themes/themes.mk)",
    "$(call inherit-product, $(alpha_next_suite_dir)/seedvault/seedvault.mk)",
    "$(call inherit-product, $(alpha_next_suite_dir)/native-suite/native-suite.mk)",
    "",
  ];
  writeFileSync(path.join(suiteOut, "alpha-suite.mk"), lines.join("\n"));
}

/** Applies a digest-pinned branding patch manifest onto an AOSP project tree idempotently. */
export function applyVerifiedSourcePatch(
  repoRoot: string,
  aospRoot: string,
  manifestRelPath: string,
): "applied" | "already-applied" {
  const manifestPath = path.join(repoRoot, manifestRelPath);
  const manifest = readJsonRecord(manifestPath, manifestRelPath);
  const project = typeof manifest.project === "string" ? manifest.project : "";
  const patchName = typeof manifest.patch === "string" ? manifest.patch : "";
  const patchSha256 = typeof manifest.patchSha256 === "string" ? manifest.patchSha256 : "";
  const rawFiles = manifest.files;
  if (!project || !patchName || !SHA256_RE.test(patchSha256) || !Array.isArray(rawFiles) || rawFiles.length === 0) {
    throw new Error(`Invalid source patch manifest: ${manifestRelPath}`);
  }
  const patchFile = path.join(path.dirname(manifestPath), patchName);
  if (!existsSync(patchFile) || sha256File(patchFile) !== patchSha256) {
    throw new Error(`Source patch digest mismatch for ${manifestRelPath}`);
  }
  const files = rawFiles.map((entry) => {
    if (typeof entry !== "object" || entry === null || Array.isArray(entry)) {
      throw new Error(`Invalid file entry in source patch manifest ${manifestRelPath}`);
    }
    const row = entry as Record<string, unknown>;
    const rel = typeof row.path === "string" ? row.path : "";
    const before = row.beforeSha256 === null ? null : typeof row.beforeSha256 === "string" ? row.beforeSha256 : undefined;
    const after = typeof row.afterSha256 === "string" ? row.afterSha256 : "";
    if (!rel || before === undefined || (before !== null && !SHA256_RE.test(before)) || !SHA256_RE.test(after)) {
      throw new Error(`Invalid file digest entry in source patch manifest ${manifestRelPath}`);
    }
    return { path: rel, beforeSha256: before, afterSha256: after };
  });
  const projectDir = path.join(aospRoot, project);
  const matches = (key: "beforeSha256" | "afterSha256") =>
    files.every((row) => {
      const target = path.join(projectDir, row.path);
      const expected = row[key];
      return expected === null ? !existsSync(target) : existsSync(target) && sha256File(target) === expected;
    });
  if (matches("afterSha256")) return "already-applied";
  if (!matches("beforeSha256")) {
    throw new Error(`AOSP project ${project} does not match reviewed preimage for ${manifestRelPath}`);
  }
  execFileSync("git", ["-C", projectDir, "apply", patchFile], {
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
  });
  if (!matches("afterSha256")) {
    throw new Error(`AOSP project ${project} failed postimage verification after applying ${manifestRelPath}`);
  }
  return "applied";
}

/** Platform modules whose sources are checked before they are staged into an image. */
export type CheckedPlatformModule = "control-bridge" | "sandboxed-play" | "heliboard" | "seedvault";

const PLATFORM_MODULE_FILES: Readonly<Record<CheckedPlatformModule, readonly string[]>> = {
  "control-bridge": [
    "Android.bp",
    "control-bridge.mk",
    "AndroidManifest.xml",
    "privapp-permissions-alpha-control.xml",
    "aidl/ai/alphacompute/control/IAlphaControlBridge.aidl",
    "src/ai/alphacompute/control/AlphaControlBridgeService.java",
    "sepolicy/alpha_control_bridge.te",
    "sepolicy/seapp_contexts",
  ],
  "sandboxed-play": [
    "Android.bp",
    "sandboxed-play.mk",
    "privapp-permissions-alpha-play.xml",
    "gmscompat-pin.json",
    "manifests/AlphaWebViewConfigOverlay.xml",
    "overlay/frameworks/base/core/res/res/xml/config_webview_packages.xml",
    "installer/AndroidManifest.xml",
    "installer/src/ai/alphacompute/playinstaller/PlayPackageVerifier.java",
    "installer/src/ai/alphacompute/playinstaller/AlphaPlayInstallerService.java",
  ],
  heliboard: [
    "Android.bp",
    "heliboard.mk",
    "heliboard-pin.json",
    "fetch-heliboard.py",
    "NOTICE",
    "manifests/AlphaHeliBoardImeOverlay.xml",
    "manifests/AlphaHeliBoardOledOverlay.xml",
    "overlay/frameworks/base/core/res/res/values/config.xml",
    "overlay/helium314/keyboard/res/values/colors.xml",
    "overlay/helium314/keyboard/res/values-night/colors.xml",
  ],
  seedvault: [
    "Android.bp",
    "seedvault.mk",
    "seedvault-pin.json",
    "fetch-seedvault.py",
    "privapp-permissions-seedvault.xml",
    "sysconfig-seedvault.xml",
    "manifests/AlphaSeedvaultBackupOverlay.xml",
    "overlay/frameworks/base/packages/SettingsProvider/res/values/defaults.xml",
  ],
};

const FORBIDDEN_BINARY_EXTENSIONS = [".apk", ".apex", ".jar", ".dex", ".so", ".vdex", ".odex"] as const;
const PLACEHOLDER = /^(unset|todo|tbd)$|placeholder/i;
const HEX_40 = /^[0-9a-f]{40}$/;

const isRecord = (value: unknown): value is Readonly<Record<string, unknown>> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

function placeholderCount(value: unknown): number {
  if (typeof value === "string") return PLACEHOLDER.test(value.trim()) ? 1 : 0;
  if (Array.isArray(value)) return value.reduce((total: number, item: unknown) => total + placeholderCount(item), 0);
  if (isRecord(value)) return Object.entries(value).reduce((total, [key, item]) => total + (key === "description" ? 0 : placeholderCount(item)), 0);
  return 0;
}

function signerBytesInSource(source: string, expectedHex: string): boolean {
  const bytes = [...source.matchAll(/\(byte\)\s*0x([0-9a-fA-F]{2})/g)].map((match) => (match[1] ?? "").toLowerCase());
  return bytes.length === 32 && bytes.join("") === expectedHex.toLowerCase();
}

function controlBridgeProblems(moduleDir: string, signerSha256: string): string[] {
  const read = (relative: string) => readFileSync(path.join(moduleDir, relative), "utf8");
  const problems: string[] = [];
  if (read("AndroidManifest.xml").includes("android.permission.INTERNET")) problems.push("control-bridge manifest must not request INTERNET");
  const sepolicy = read("sepolicy/alpha_control_bridge.te");
  if (!sepolicy.includes("neverallow alpha_control_bridge") || sepolicy.includes("net_domain(")) {
    problems.push("control-bridge sepolicy must deny network sockets via neverallow");
  }
  const service = read("src/ai/alphacompute/control/AlphaControlBridgeService.java");
  if (!service.includes("CAPTURE_SECURE_LAYERS = false")) problems.push("control-bridge must hardcode CAPTURE_SECURE_LAYERS = false");
  if (!signerBytesInSource(service, signerSha256)) problems.push("control-bridge ALPHA_SIGNER_SHA256 does not match release-signer.json");
  return problems;
}

function gmscompatPinProblems(pin: unknown): string[] {
  const problems = placeholderCount(pin) > 0 ? ["gmscompat-pin.json contains placeholder values"] : [];
  if (!isRecord(pin) || pin.schemaVersion !== 1 || pin.failClosed !== true || pin.proprietaryBinariesInRepo !== false) {
    return [...problems, "gmscompat-pin.json must declare schemaVersion 1, failClosed true, proprietaryBinariesInRepo false"];
  }
  if (!isRecord(pin.repositories)) return [...problems, "gmscompat-pin.json must declare repositories"];
  for (const key of ["GmsCompat", "GmsCompatConfig", "frameworksBaseGmsCompat"]) {
    const entry = pin.repositories[key];
    if (!isRecord(entry) || typeof entry.commit !== "string" || !HEX_40.test(entry.commit) || !Array.isArray(entry.verifiedFiles) || entry.verifiedFiles.length === 0) {
      problems.push(`gmscompat-pin.json repository ${key} must pin a 40-char commit and verifiedFiles`);
      continue;
    }
    for (const verified of entry.verifiedFiles as readonly unknown[]) {
      if (!isRecord(verified) || typeof verified.sha256 !== "string" || !SHA256_RE.test(verified.sha256)) {
        problems.push(`gmscompat-pin.json repository ${key} has invalid verifiedFiles sha256`);
      }
    }
  }
  return problems;
}

function sandboxedPlayProblems(moduleDir: string): string[] {
  const privapp = readFileSync(path.join(moduleDir, "privapp-permissions-alpha-play.xml"), "utf8");
  return [
    ...(privapp.includes("com.google.android") || privapp.includes("com.android.vending")
      ? ["sandboxed-play privapp-permissions must never grant privileges to Google packages"]
      : []),
    ...gmscompatPinProblems(JSON.parse(readFileSync(path.join(moduleDir, "gmscompat-pin.json"), "utf8")) as unknown),
  ];
}

function heliboardPinProblems(pin: unknown): string[] {
  const problems = placeholderCount(pin) > 0 ? ["heliboard-pin.json contains placeholder values"] : [];
  if (!isRecord(pin) || pin.schemaVersion !== 1 || pin.failClosed !== true || pin.binariesInRepo !== false) {
    return [...problems, "heliboard-pin.json must declare schemaVersion 1, failClosed true, binariesInRepo false"];
  }
  if (typeof pin.sourceCommit !== "string" || !HEX_40.test(pin.sourceCommit)) {
    problems.push("heliboard-pin.json must pin a 40-char sourceCommit");
  }
  if (!isRecord(pin.release)) return [...problems, "heliboard-pin.json must declare release"];
  const rel = pin.release;
  if (rel.packageName !== "helium314.keyboard") {
    problems.push("heliboard-pin.json release.packageName must be helium314.keyboard");
  }
  if (rel.imeComponent !== "helium314.keyboard/helium314.keyboard.latin.LatinIME") {
    problems.push("heliboard-pin.json release.imeComponent mismatch");
  }
  if (typeof rel.url !== "string" || !rel.url.startsWith("https://github.com/HeliBorg/HeliBoard/releases/download/")) {
    problems.push("heliboard-pin.json release.url must point to official HeliBoard GitHub releases");
  }
  if (typeof rel.apkSha256 !== "string" || !SHA256_RE.test(rel.apkSha256)) {
    problems.push("heliboard-pin.json release.apkSha256 must be a 64-char hex sha256");
  }
  if (typeof rel.signingCertSha256 !== "string" || !SHA256_RE.test(rel.signingCertSha256)) {
    problems.push("heliboard-pin.json release.signingCertSha256 must be a 64-char hex sha256");
  }
  if (!isRecord(pin.verificationPolicy) || pin.verificationPolicy.categoryHomeForbidden !== true
    || pin.verificationPolicy.internetPermissionForbidden !== true
    || pin.verificationPolicy.preserveLatinImeFallback !== true) {
    problems.push("heliboard-pin.json verificationPolicy must forbid CATEGORY_HOME and INTERNET and preserve LatinIME fallback");
  }
  return problems;
}

function heliboardProblems(moduleDir: string): string[] {
  const bp = readFileSync(path.join(moduleDir, "Android.bp"), "utf8");
  const problems: string[] = [];
  if (bp.includes("LatinIME")) {
    problems.push("heliboard Android.bp must preserve LatinIME fallback without overriding it");
  }
  const notice = readFileSync(path.join(moduleDir, "NOTICE"), "utf8");
  if (!notice.includes("GPL-3.0")) {
    problems.push("heliboard NOTICE must include GPL-3.0 license attribution");
  }
  return [
    ...problems,
    ...heliboardPinProblems(JSON.parse(readFileSync(path.join(moduleDir, "heliboard-pin.json"), "utf8")) as unknown),
  ];
}

function seedvaultPinProblems(pin: unknown): string[] {
  const problems = placeholderCount(pin) > 0 ? ["seedvault-pin.json contains placeholder values"] : [];
  if (!isRecord(pin) || pin.schemaVersion !== 1 || pin.failClosed !== true || pin.proprietaryBinariesInRepo !== false) {
    return [...problems, "seedvault-pin.json must declare schemaVersion 1, failClosed true, proprietaryBinariesInRepo false"];
  }
  if (pin.packageName !== "com.stevesoltys.seedvault") {
    problems.push("seedvault-pin.json packageName must be com.stevesoltys.seedvault");
  }
  if (pin.backupTransportService !== "com.stevesoltys.seedvault/.transport.ConfigurableBackupTransportService") {
    problems.push("seedvault-pin.json backupTransportService mismatch");
  }
  if (!isRecord(pin.repositories)) return [...problems, "seedvault-pin.json must declare repositories"];
  const entry = pin.repositories.Seedvault;
  if (!isRecord(entry) || typeof entry.commit !== "string" || !HEX_40.test(entry.commit)
    || !Array.isArray(entry.verifiedFiles) || entry.verifiedFiles.length === 0) {
    problems.push("seedvault-pin.json repository Seedvault must pin a 40-char commit and verifiedFiles");
    return problems;
  }
  for (const verified of entry.verifiedFiles as readonly unknown[]) {
    if (!isRecord(verified) || typeof verified.sha256 !== "string" || !SHA256_RE.test(verified.sha256)) {
      problems.push("seedvault-pin.json repository Seedvault has invalid verifiedFiles sha256");
    }
  }
  return problems;
}

function seedvaultProblems(moduleDir: string): string[] {
  const privapp = readFileSync(path.join(moduleDir, "privapp-permissions-seedvault.xml"), "utf8");
  const sysconfig = readFileSync(path.join(moduleDir, "sysconfig-seedvault.xml"), "utf8");
  const problems: string[] = [];
  if (privapp.includes("com.google.android") || privapp.includes("com.android.vending")) {
    problems.push("seedvault privapp-permissions must never grant privileges to Google packages");
  }
  if (!privapp.includes('package="com.stevesoltys.seedvault"')) {
    problems.push("seedvault privapp-permissions must declare com.stevesoltys.seedvault");
  }
  if (!sysconfig.includes("com.stevesoltys.seedvault/.transport.ConfigurableBackupTransportService")) {
    problems.push("seedvault sysconfig must whitelist ConfigurableBackupTransportService");
  }
  return [
    ...problems,
    ...seedvaultPinProblems(JSON.parse(readFileSync(path.join(moduleDir, "seedvault-pin.json"), "utf8")) as unknown),
  ];
}

/** Checks a platform module source directory: its files are all there, zero binaries in repo, and security invariants hold. */
export function checkPlatformModule(
  module: CheckedPlatformModule,
  moduleDir: string,
  signerSha256: string,
): { readonly present: boolean; readonly problems: readonly string[] } {
  const missing = PLATFORM_MODULE_FILES[module].filter((relative) => !existsSync(path.join(moduleDir, relative)));
  const forbidBinaries = module === "sandboxed-play" || module === "heliboard" || module === "seedvault";
  const binaries = forbidBinaries && existsSync(moduleDir)
    ? readdirSync(moduleDir, { recursive: true, withFileTypes: true })
      .filter((entry) => entry.isFile() && FORBIDDEN_BINARY_EXTENSIONS.some((suffix) => entry.name.toLowerCase().endsWith(suffix)))
      .map((entry) => `${module} must not contain binary artifact ${path.join(entry.parentPath, entry.name)}`)
    : [];
  const present = missing.length === 0;
  const content = !present
    ? []
    : module === "control-bridge"
      ? controlBridgeProblems(moduleDir, signerSha256)
      : module === "sandboxed-play"
        ? sandboxedPlayProblems(moduleDir)
        : module === "heliboard"
          ? heliboardProblems(moduleDir)
          : seedvaultProblems(moduleDir);
  return { present, problems: [...missing.map((relative) => `${module} missing ${relative}`), ...binaries, ...content] };
}

/** Verify the pinned Launcher3 revision, changed paths and complete preimage or postimage. */
export function applyLauncherForegroundPatch(repoRoot: string, aospRoot: string): "applied" | "already-applied" {
  const verifier = path.join(repoRoot, "apps/app/aosp/launcher3/patches/apply.py");
  const project = path.join(aospRoot, "packages/apps/Launcher3");
  const output = execFileSync("python3", ["-I", "-B", verifier, project, "--apply"], {
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
  });
  const receipt: unknown = JSON.parse(output);
  if (isRecord(receipt)) {
    if (receipt.state === "APPLIED_SOURCE_ONLY" && receipt.mutated === true) return "applied";
    if (receipt.state === "ALREADY_APPLIED_EXACTLY" && receipt.mutated === false) return "already-applied";
  }
  throw new Error("Launcher3 foreground action patch returned an invalid source receipt");
}

/** Apply the same digest-verified system patches to both native AOSP products. */
export function applyNativeSuitePatches(repoRoot: string, aospRoot: string | undefined) {
  const patch = (manifest: string) => aospRoot === undefined ? "skipped" as const : applyVerifiedSourcePatch(repoRoot, aospRoot, manifest);
  return {
    launcherForegroundPatch: aospRoot === undefined ? "skipped" as const : applyLauncherForegroundPatch(repoRoot, aospRoot),
    screenshotActionPatch: patch(SCREENSHOT_ACTION_MANIFEST),
    launcherNoBouncePatch: patch(LAUNCHER_NO_BOUNCE_MANIFEST),
    launcherHotseatPatch: patch(LAUNCHER_HOTSEAT_MANIFEST),
    launcherHiddenHandlePatch: patch(LAUNCHER_HIDDEN_HANDLE_MANIFEST),
    firstKeyboardPatch: patch(FIRST_KEYBOARD_MANIFEST),
    nativeAppOpsPatch: patch(NATIVE_APPOPS_MANIFEST),
    provisionOobePatch: patch(PROVISION_OOBE_MANIFEST),
    provisionPrivappPatch: patch(PROVISION_PRIVAPP_MANIFEST),
  };
}

function requirePixelEnrollment(repoRoot: string, staged: string): void {
  const vendor = "vendor/alphaphone/";
  const product = "alpha_stallion_phone.mk";
  const features = "brand/image-features/";
  const guard = "require-system-updater.mk";
  const enrollment = "system-update-enrollment/";
  const file = (name: string) => {
    const source = path.join(staged, name);
    if (!existsSync(source) || !lstatSync(source).isFile()) throw new Error(`Missing Pixel updater input: ${name}`);
    return source;
  };
  const make = readFileSync(file(product), "utf8");
  const include = `\n$(call inherit-product, ${vendor}${enrollment}enrollment.mk)\n`;
  const receipt = readJsonRecord(file("enrollment.json"), "Pixel enrollment receipt");
  file("system-updater/product.mk");
  if (receipt.schema !== 1 || receipt.outcome !== "EnrollmentWritten" || receipt.product !== "alpha_stallion_phone" ||
      receipt.device !== "stallion" || receipt.productMakefile !== vendor + product ||
      !make.split("\n").includes(`$(call inherit-product, ${vendor}${features}product.mk)`) ||
      !make.split("\n").includes(`$(call inherit-product, ${vendor}system-updater/product.mk)`) ||
      !make.endsWith(include) || receipt.productMakefileAfter !== sha256Bytes(Buffer.from(make)) ||
      receipt.productMakefileBefore !== sha256Bytes(Buffer.from(make.slice(0, -include.length)))) {
    throw new Error("Missing or stale Pixel updater enrollment");
  }
  const files = receipt.files;
  const expected = ["enrollment.mk", "releasekey.x509.pem", "overlay/vendor/alphaphone/system-updater/res/values/config.xml"];
  if (!isRecord(files) || Object.keys(files).length !== expected.length ||
      expected.some((name) => files[vendor + enrollment + name] !== sha256File(file(enrollment + name)))) {
    throw new Error("Pixel updater files differ from the enrollment receipt");
  }
  const policy = readFileSync(file(features + "product.mk"), "utf8");
  if (!policy.split("\n").includes("include " + vendor + features + guard) ||
      sha256File(file(features + guard)) !== sha256File(path.join(repoRoot, "apps/app/aosp/branding", guard))) {
    throw new Error("Staged Pixel is missing the reviewed updater build guard");
  }
}

/** Stages verified Headless Core, Launcher3, all 21 pure-native APKs, and SystemUI branding onto Pixel 10a. */
export function stagePixelNativeSuite(options: PixelNativeSuiteStageOptions): PixelNativeSuiteStageResult {
  const signerFile = path.join(options.repoRoot, "apps/app/aosp/signing/release-signer.json");
  const expectedSigner = readJsonRecord(signerFile, "release-signer.json").signerSha256;
  if (typeof expectedSigner !== "string" || !SHA256_RE.test(expectedSigner.toLowerCase())) {
    throw new Error("Invalid signerSha256 in release-signer.json");
  }
  const signerSha256 = expectedSigner.toLowerCase();
  const moduleProblems = (["control-bridge", "sandboxed-play", "seedvault"] as const)
    .flatMap((module) => checkPlatformModule(module, path.join(options.repoRoot, "apps/app/aosp", module), signerSha256).problems);
  if (moduleProblems.length > 0) throw new Error(`Refusing Pixel platform modules: ${moduleProblems.join("; ")}`);
  const { active: thinApps, skippedIds } = readThinSuiteApps(options.repoRoot);

  const headlessCoreApk = path.join(options.suiteApksDir, HEADLESS_CORE_APK_NAME);
  if (!existsSync(headlessCoreApk) || !lstatSync(headlessCoreApk).isFile()) {
    throw new Error(`Missing signed Headless Core APK ${HEADLESS_CORE_APK_NAME} in ${options.suiteApksDir}`);
  }
  const nativeSources = PIXEL_NATIVE_SUITE_ENTRIES.map((entry) => ({
    entry,
    filename: resolveSignedNativeApk(options.suiteApksDir, entry),
  }));
  const thinSources = thinApps.map((app) => ({
    app,
    filename: resolveSignedThinApk(options.suiteApksDir, app.id),
  }));
  const requiredNames = [
    HEADLESS_CORE_APK_NAME,
    ...nativeSources.map(({ filename }) => filename),
    ...thinSources.map(({ filename }) => filename),
  ];
  const digests = verifySuiteChecksums(options.suiteApksDir, requiredNames);

  for (const name of requiredNames) {
    const apkFile = path.join(options.suiteApksDir, name);
    const cert = readSingleApkSignerSha256(apkFile, options.apksigner);
    if (cert !== signerSha256) {
      throw new Error(`Suite APK ${name} signer ${cert} does not match release-signer.json ${signerSha256}`);
    }
  }
  const requested = suiteVersion(options);
  verifySuiteIdentity(headlessCoreApk, CORE_PACKAGE, requested, options.aapt);
  for (const { entry, filename } of nativeSources) {
    verifySuiteIdentity(path.join(options.suiteApksDir, filename), entry.applicationId, requested, options.aapt);
  }
  assertHeadlessCoreManifest(headlessCoreApk, options.aapt);

  requirePixelEnrollment(options.repoRoot, options.stagedDir);
  verifyHeadlessRuntime(options.repoRoot, headlessCoreApk, "arm64-v8a");
  const launcherDir = path.join(options.repoRoot, "apps/app/aosp/launcher3");
  const partnerLayout = "partner/res/xml/partner_default_layout.xml";
  const layout = rewritePartnerLayoutForNative(readFileSync(path.join(launcherDir, partnerLayout), "utf8"));
  const patches = applyNativeSuitePatches(options.repoRoot, options.aospRoot);

  const headlessCoreSha256 = digests.get(HEADLESS_CORE_APK_NAME);
  if (headlessCoreSha256 === undefined) throw new Error("Verified Headless Core digest missing");
  applyHeadlessCoreToStage(options.stagedDir, headlessCoreApk, headlessCoreSha256);

  const suiteOut = path.join(options.stagedDir, "alpha-next-suite");
  rmSync(suiteOut, { recursive: true, force: true });
  mkdirSync(suiteOut, { recursive: true });
  copyTreeClean(path.join(options.repoRoot, "apps/app/aosp/branding"), path.join(suiteOut, "branding"));
  const secureCameraOverlay = path.join(suiteOut, SYSTEMUI_SECURE_CAMERA_OVERLAY_REL);
  if (!existsSync(secureCameraOverlay)) {
    throw new Error(`Missing staged secure-camera overlay: ${secureCameraOverlay}`);
  }
  writeFileSync(secureCameraOverlay, renderNativeSecureCameraOverlay(readFileSync(secureCameraOverlay, "utf8")));
  const wallpaper = stageDefaultWallpaper(options.repoRoot, suiteOut);
  const bootAnimationSha256 = stageBootAnimation(options.repoRoot, suiteOut);
  copyTreeClean(launcherDir, path.join(suiteOut, "launcher3"));
  writeFileSync(path.join(suiteOut, "launcher3", partnerLayout), layout);
  for (const platformModule of PIXEL_NATIVE_PLATFORM_MODULES) {
    const srcModuleDir = path.join(options.repoRoot, "apps/app/aosp", platformModule);
    const bpFile = path.join(srcModuleDir, "Android.bp");
    const mkFile = path.join(srcModuleDir, `${platformModule}.mk`);
    if (!existsSync(bpFile) || !existsSync(mkFile)) {
      throw new Error(`Missing required AOSP platform module files in ${srcModuleDir}`);
    }
    copyTreeClean(srcModuleDir, path.join(suiteOut, platformModule));
  }

  const nativeOut = path.join(suiteOut, "native-suite");
  const nativeApksOut = path.join(nativeOut, "apks");
  mkdirSync(nativeApksOut, { recursive: true });
  for (const asset of [
    "Android.bp",
    "native-suite.mk",
    "privapp-permissions-alpha-native-suite.xml",
    "default-permissions-alpha-native-suite.xml",
  ]) {
    copyFileSync(path.join(options.repoRoot, "apps/app/aosp/native-suite", asset), path.join(nativeOut, asset));
  }
  for (const { entry, filename } of nativeSources) {
    copyFileSync(path.join(options.suiteApksDir, filename), path.join(nativeApksOut, entry.apkName));
  }

  const thinApksOut = path.join(suiteOut, "apks");
  mkdirSync(thinApksOut, { recursive: true });
  const thinRows = thinSources.map(({ app, filename }) => {
    const src = path.join(options.suiteApksDir, filename);
    copyFileSync(src, path.join(thinApksOut, `${app.id}.apk`));
    const libs = extractArm64StoredLibs(src, path.join(suiteOut, "native-arm64", app.id));
    return { app, libs };
  });
  const { hasPrivapp, hasNatives } = writeThinSuiteArtifacts(suiteOut, thinRows);
  writeRolesOverlay(suiteOut);
  writeSuiteMakefile(suiteOut, thinApps, hasPrivapp, hasNatives);

  const productMakefile = path.join(options.stagedDir, "brand/image-features/product.mk");
  if (!existsSync(productMakefile)) throw new Error(`Missing staged Pixel image features: ${productMakefile}`);
  const inheritLine = "$(call inherit-product, vendor/alphaphone/alpha-next-suite/alpha-suite.mk)";
  const productContent = readFileSync(productMakefile, "utf8");
  if (!productContent.includes(inheritLine)) {
    writeFileSync(productMakefile, `${productContent.trimEnd()}\n${inheritLine}\n`);
  }

  const manifestFile = path.join(suiteOut, "suite-manifest.json");
  const manifestBody = {
    schemaVersion: 1,
    signerSha256,
    ...patches,
    bootAnimationSha256,
    wallpaper: {
      source: ALPHA_NEXT_WALLPAPER_SOURCE,
      overlayDrawable: FRAMEWORK_DEFAULT_WALLPAPER_REL,
      sha256: wallpaper.sha256,
      bytes: wallpaper.bytes,
      width: wallpaper.width,
      height: wallpaper.height,
    },
    headlessCore: { filename: HEADLESS_CORE_APK_NAME, sha256: headlessCoreSha256 },
    cameraGesturePackage: NATIVE_CAMERA_PACKAGE,
    platformModules: [...PIXEL_NATIVE_PLATFORM_MODULES],
    nativeApks: nativeSources.map(({ entry, filename }) => ({
      moduleName: entry.moduleName,
      apkName: entry.apkName,
      sourceFilename: filename,
      sha256: digests.get(filename),
    })),
    thinApks: thinSources.map(({ app, filename }) => ({
      id: app.id,
      moduleName: thinModuleName(app.id),
      sourceFilename: filename,
      sha256: digests.get(filename),
    })),
    skippedThinIds: skippedIds,
  };
  writeFileSync(manifestFile, `${JSON.stringify(manifestBody, null, 2)}\n`);
  return {
    headlessCoreApk,
    headlessCoreSha256,
    signerSha256,
    nativeApkCount: nativeSources.length,
    thinApkCount: thinSources.length,
    skippedThinIds: skippedIds,
    ...patches,
    wallpaperSha256: wallpaper.sha256,
    bootAnimationSha256,
    suiteChecksums: readFileSync(path.join(options.suiteApksDir, "SHA256SUMS.txt"), "utf8"),
    suiteManifestFile: manifestFile,
    suiteManifestSha256: sha256File(manifestFile),
  };
}
