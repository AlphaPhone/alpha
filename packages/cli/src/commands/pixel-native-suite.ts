// spec/app/image/index.md, "Story: Stage Alpha into an image"; spec/app/image/index.md, "Story: Sign Alpha's releases with one key"
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { copyFileSync, existsSync, lstatSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import path from "node:path";

/** Canonical signed Headless Core APK filename shared with release-suite-apks.yml. */
export const HEADLESS_CORE_APK_NAME = "alpha-core-headless-release.apk";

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

/** Canonical pinned metadata path for official third-party Signal preinstall. */
export const THIRD_PARTY_SIGNAL_PIN_PATH = "apps/app/aosp/third-party/signal-pin.json";

/** Pinned metadata for an official presigned third-party APK staged on /product. */
export interface ThirdPartyApkPin {
  readonly schema: 1;
  readonly id: string;
  readonly moduleName: string;
  readonly packageName: string;
  readonly launcherActivity: string;
  readonly versionCode: number;
  readonly versionName: string;
  readonly apkFilename: string;
  readonly url: string;
  readonly sha256: string;
  readonly signerSha256: string;
  readonly signerSha256s: readonly string[];
}

/** Verified third-party APK summary recorded in suite-manifest.json. */
export interface StagedThirdPartyApkSummary {
  readonly id: string;
  readonly moduleName: string;
  readonly packageName: string;
  readonly versionCode: number;
  readonly versionName: string;
  readonly sha256: string;
  readonly signerSha256s: readonly string[];
  readonly nativeLibCount: number;
}

/** Launcher3 partner_default_layout.xml favorite entry. */
export interface PartnerLayoutFavorite {
  readonly packageName: string;
  readonly className: string;
  readonly screen: number;
  readonly x: number;
  readonly y: number;
}

/** Inputs required to layer normal-AOSP Alpha NEXT onto a staged Pixel 10a product. */
export interface PixelNativeSuiteStageOptions {
  readonly repoRoot: string;
  readonly stagedDir: string;
  readonly suiteApksDir: string;
  readonly aospRoot?: string;
  readonly thirdPartySignalPinPath?: string;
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
  readonly thirdPartyApks: readonly StagedThirdPartyApkSummary[];
  readonly skippedThinIds: readonly string[];
  readonly screenshotActionPatch: "applied" | "already-applied" | "skipped";
  readonly suiteManifestFile: string;
  readonly suiteManifestSha256: string;
}

const CORE_PACKAGE = "ai.alphacompute.alphaphone";
const SCREENSHOT_ACTION_MANIFEST = "apps/app/aosp/branding/screenshot-action/manifest.json";
const SIGNAL_SYSCONFIG_SOURCE = "apps/app/aosp/third-party/sysconfig/signal-power-save.xml";
const SIGNAL_SYSCONFIG_MODULE = "AlphaThirdPartySignalSysconfig";
const SHA256_RE = /^[0-9a-f]{64}$/;
const SAFE_APK_NAME_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.apk$/;
const SAFE_SO_NAME_RE = /^lib[A-Za-z0-9_.+-]+\.so$/;
const SAFE_MODULE_NAME_RE = /^[A-Z][A-Za-z0-9_]{1,63}$/;
const SAFE_PACKAGE_NAME_RE = /^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$/;
const SAFE_ACTIVITY_NAME_RE = /^[A-Za-z_][A-Za-z0-9_.]*$/;
const EXECUTABLE_LIBS = new Set(["libeliza_node.so", "libnode.so"]);
const REPLACED_THIN_IDS = new Set(["phone", "messages", "notes", "settings"]);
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

/** The 6 pure-native Kotlin/Compose APKs shipped in normal-AOSP Alpha NEXT builds. */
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
    applicationId: "ai.alphacompute.native.assistant",
    launcherActivity: "ai.alphacompute.nativeapp.assistant.AssistantActivity",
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
    stockOverrides: ["Dialer", "Contacts"],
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

/** Verifies an APK carries one or more apksigner certificates (including v3.1 rotation) and returns sorted SHA-256 digests. */
export function readVerifiedApkSignerSha256s(apkFile: string, apksignerPath: string): readonly string[] {
  const output = execFileSync(apksignerPath, ["verify", "--print-certs", apkFile], {
    encoding: "utf8",
    stdio: ["ignore", "pipe", "pipe"],
  });
  const matches = [...output.matchAll(/^Signer (?:#[0-9]+|\([^)]+\)) certificate SHA-256 digest:[ \t]*([0-9a-fA-F]{64})$/gm)];
  const digests = matches.map((match) => (match[1] ?? "").toLowerCase()).filter((digest) => SHA256_RE.test(digest));
  if (digests.length === 0 || digests.length !== matches.length) {
    throw new Error(`APK ${path.basename(apkFile)} has no verified apksigner SHA-256 certificates`);
  }
  return [...digests].sort();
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

function readManifestXmlTree(apkFile: string, aaptPath: string): string {
  const isAapt2 = path.basename(aaptPath).startsWith("aapt2");
  const args = isAapt2
    ? ["dump", "xmltree", apkFile, "--file", "AndroidManifest.xml"]
    : ["dump", "xmltree", apkFile, "AndroidManifest.xml"];
  return execFileSync(aaptPath, args, { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
}

/** Confirms a Headless Core APK belongs to Alpha, declares Autofill, and declares no CATEGORY_HOME. */
export function assertHeadlessCoreManifest(apkFile: string, aaptPath: string): void {
  const xmlTree = readManifestXmlTree(apkFile, aaptPath);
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

/** Reads and strictly validates the pinned third-party Signal APK metadata JSON. */
export function readThirdPartySignalPin(pinFilePath: string): ThirdPartyApkPin {
  const raw = readJsonRecord(pinFilePath, path.basename(pinFilePath));
  const id = typeof raw.id === "string" ? raw.id : "";
  const moduleName = typeof raw.moduleName === "string" ? raw.moduleName : "";
  const packageName = typeof raw.packageName === "string" ? raw.packageName : "";
  const launcherActivity = typeof raw.launcherActivity === "string" ? raw.launcherActivity : "";
  const versionCode = typeof raw.versionCode === "number" ? raw.versionCode : -1;
  const versionName = typeof raw.versionName === "string" ? raw.versionName : "";
  const apkFilename = typeof raw.apkFilename === "string" ? raw.apkFilename : "";
  const url = typeof raw.url === "string" ? raw.url : "";
  const sha256 = typeof raw.sha256 === "string" ? raw.sha256.toLowerCase() : "";
  const signerSha256 = typeof raw.signerSha256 === "string" ? raw.signerSha256.toLowerCase() : "";
  const rawSigners = Array.isArray(raw.signerSha256s) && raw.signerSha256s.every((v): v is string => typeof v === "string")
    ? raw.signerSha256s.map((v) => v.toLowerCase())
    : [];
  const uniqueSigners = [...new Set(rawSigners)];
  if (
    raw.schema !== 1 ||
    id !== "signal" ||
    !SAFE_MODULE_NAME_RE.test(moduleName) ||
    !SAFE_PACKAGE_NAME_RE.test(packageName) ||
    !SAFE_ACTIVITY_NAME_RE.test(launcherActivity) ||
    !Number.isInteger(versionCode) ||
    versionCode <= 0 ||
    versionName.trim() === "" ||
    !SAFE_APK_NAME_RE.test(apkFilename) ||
    !url.startsWith("https://updates.signal.org/") ||
    !SHA256_RE.test(sha256) ||
    !SHA256_RE.test(signerSha256) ||
    uniqueSigners.length === 0 ||
    uniqueSigners.length !== rawSigners.length ||
    !uniqueSigners.every((digest) => SHA256_RE.test(digest)) ||
    !uniqueSigners.includes(signerSha256)
  ) {
    throw new Error(`Invalid third-party Signal pin manifest: ${pinFilePath}`);
  }
  return {
    schema: 1,
    id,
    moduleName,
    packageName,
    launcherActivity,
    versionCode,
    versionName,
    apkFilename,
    url,
    sha256,
    signerSha256,
    signerSha256s: uniqueSigners,
  };
}

function assertThirdPartyApkManifest(apkFile: string, aaptPath: string, pin: ThirdPartyApkPin): void {
  const xmlTree = readManifestXmlTree(apkFile, aaptPath);
  if (!xmlTree.includes(`"${pin.packageName}"`)) {
    throw new Error(`Third-party APK ${path.basename(apkFile)} does not declare package ${pin.packageName}`);
  }
  if (xmlTree.includes("android.intent.category.HOME")) {
    throw new Error(`Refusing third-party APK ${path.basename(apkFile)}: manifest declares CATEGORY_HOME`);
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

function appendPartnerFavorite(xml: string, favorite: PartnerLayoutFavorite): string {
  if (xml.includes(`packageName="${favorite.packageName}"`)) return xml;
  const block = [
    "    <favorite",
    `        className="${favorite.className}"`,
    `        packageName="${favorite.packageName}"`,
    `        screen="${String(favorite.screen)}"`,
    `        x="${String(favorite.x)}"`,
    `        y="${String(favorite.y)}" />`,
    "</favorites>",
  ].join("\n");
  return xml.replace("</favorites>", block);
}

/** Rewrites Launcher3 partner_default_layout.xml favorites for the pure-native apps, AlphaAssistant, and third-party apps. */
export function rewritePartnerLayoutForNative(
  xml: string,
  extraFavorites: readonly PartnerLayoutFavorite[] = [],
): string {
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
  const assistant = PIXEL_NATIVE_SUITE_ENTRIES.find((entry) => entry.moduleName === "AlphaAssistant");
  if (assistant !== undefined && assistant.launcherActivity !== null) {
    rendered = appendPartnerFavorite(rendered, {
      packageName: assistant.applicationId,
      className: assistant.launcherActivity,
      screen: 0,
      x: 2,
      y: 4,
    });
  }
  for (const favorite of extraFavorites) {
    rendered = appendPartnerFavorite(rendered, favorite);
  }
  return rendered;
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
  if (active.length === 0) throw new Error("Expected at least one non-overlapping thin suite app");
  return { active, skippedIds };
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

function appendNativeLibBlocks(
  blocks: string[],
  fsEntries: string[],
  modName: string,
  appId: string,
  privileged: boolean,
  libs: readonly ExtractedNativeLib[],
): void {
  const rule = privileged ? "prebuilt_priv_app_native" : "prebuilt_app_native";
  const dirKind = privileged ? "priv-app" : "app";
  for (const [idx, lib] of libs.entries()) {
    blocks.push([
      `${rule} {`,
      `    name: "${modName}_native_${String(idx)}",`,
      `    src: "native-arm64/${appId}/${lib.name}",`,
      `    filename: "${lib.name}",`,
      `    relative_install_path: "${modName}/lib/arm64",`,
      "    product_specific: true,",
      "}",
    ].join("\n"));
    fsEntries.push(`[product/${dirKind}/${modName}/lib/arm64/${lib.name}]\nmode: ${lib.executable ? "0755" : "0644"}\nuser: AID_ROOT\ngroup: AID_ROOT\ncaps: 0\n`);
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
    appendNativeLibBlocks(blocks, fsEntries, modName, app.id, privileged, libs);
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
    '    <string name="config_defaultBrowser" translatable="false">ai.alphacompute.browser</string>',
    '    <string name="config_defaultNotes" translatable="false">ai.alphacompute.native.notes</string>',
    "</resources>",
    "",
  ].join("\n"));
}

function stageThirdPartySignal(
  options: PixelNativeSuiteStageOptions,
  suiteOut: string,
): { readonly pin: ThirdPartyApkPin; readonly summary: StagedThirdPartyApkSummary } {
  const pinPath = options.thirdPartySignalPinPath ?? path.join(options.repoRoot, THIRD_PARTY_SIGNAL_PIN_PATH);
  const pin = readThirdPartySignalPin(pinPath);
  const thirdPartySourceDir = path.join(options.suiteApksDir, "third-party");
  const digests = verifySuiteChecksums(thirdPartySourceDir, [pin.apkFilename]);
  const actualSha256 = digests.get(pin.apkFilename);
  if (actualSha256 !== pin.sha256) {
    throw new Error(`Third-party APK ${pin.apkFilename} SHA-256 ${actualSha256 ?? "missing"} does not match ${pin.sha256}`);
  }
  const sourceApk = path.join(thirdPartySourceDir, pin.apkFilename);
  const actualSigners = readVerifiedApkSignerSha256s(sourceApk, options.apksigner);
  const expectedSigners = [...pin.signerSha256s].sort();
  if (
    actualSigners.length !== expectedSigners.length ||
    actualSigners.some((digest, idx) => digest !== expectedSigners[idx])
  ) {
    throw new Error(`Third-party APK ${pin.apkFilename} signer set does not match pinned Signal certificates`);
  }
  assertThirdPartyApkManifest(sourceApk, options.aapt, pin);

  const sysconfigSrc = path.join(options.repoRoot, SIGNAL_SYSCONFIG_SOURCE);
  if (!existsSync(sysconfigSrc) || !lstatSync(sysconfigSrc).isFile()) {
    throw new Error(`Missing Signal power-save sysconfig file: ${sysconfigSrc}`);
  }

  const thirdPartyOut = path.join(suiteOut, "third-party");
  const apksOut = path.join(thirdPartyOut, "apks");
  const sysconfigOut = path.join(thirdPartyOut, "sysconfig");
  mkdirSync(apksOut, { recursive: true });
  mkdirSync(sysconfigOut, { recursive: true });
  copyFileSync(sourceApk, path.join(apksOut, `${pin.moduleName}.apk`));
  copyFileSync(sysconfigSrc, path.join(sysconfigOut, "signal-power-save.xml"));

  const libs = extractArm64StoredLibs(sourceApk, path.join(thirdPartyOut, "native-arm64", pin.id));
  const nativeMods = libs.map((_, idx) => `${pin.moduleName}_native_${String(idx)}`);
  const required = [SIGNAL_SYSCONFIG_MODULE, ...nativeMods];
  const blocks: string[] = [
    'package {\n    default_applicable_licenses: ["Android-Apache-2.0"],\n}',
    [
      "prebuilt_etc {",
      `    name: "${SIGNAL_SYSCONFIG_MODULE}",`,
      '    src: "sysconfig/signal-power-save.xml",',
      '    sub_dir: "sysconfig",',
      '    filename: "signal-power-save.xml",',
      "    product_specific: true,",
      "}",
    ].join("\n"),
    [
      "android_app_import {",
      `    name: "${pin.moduleName}",`,
      `    apk: "apks/${pin.moduleName}.apk",`,
      "    presigned: true,",
      "    preprocessed: true,",
      "    product_specific: true,",
      "    dex_preopt: {",
      "        enabled: false,",
      "    },",
      "    required: [",
      ...required.map((name) => `        "${name}",`),
      "    ],",
      "}",
    ].join("\n"),
  ];
  const fsEntries: string[] = [];
  appendNativeLibBlocks(blocks, fsEntries, pin.moduleName, pin.id, false, libs);
  writeFileSync(path.join(thirdPartyOut, "Android.bp"), `${blocks.join("\n\n")}\n`);
  if (fsEntries.length > 0) writeFileSync(path.join(thirdPartyOut, "config.fs"), `${fsEntries.join("\n")}\n`);

  const mkLines = [
    "# Pinned official third-party APKs staged onto /product for Alpha NEXT.",
    "alpha_third_party_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))",
    "PRODUCT_PACKAGES += \\",
    `    ${pin.moduleName} \\`,
    `    ${SIGNAL_SYSCONFIG_MODULE}`,
    ...(fsEntries.length > 0 ? ["TARGET_FS_CONFIG_GEN += $(alpha_third_party_dir)/config.fs"] : []),
    "",
  ];
  writeFileSync(path.join(thirdPartyOut, "third-party.mk"), mkLines.join("\n"));

  return {
    pin,
    summary: {
      id: pin.id,
      moduleName: pin.moduleName,
      packageName: pin.packageName,
      versionCode: pin.versionCode,
      versionName: pin.versionName,
      sha256: actualSha256,
      signerSha256s: expectedSigners,
      nativeLibCount: libs.length,
    },
  };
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
    "$(call inherit-product, $(alpha_next_suite_dir)/native-suite/native-suite.mk)",
    "$(call inherit-product, $(alpha_next_suite_dir)/third-party/third-party.mk)",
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

/** Stages verified Headless Core, Launcher3, 6 pure-native APKs, 14 thin APKs, and SystemUI branding onto Pixel 10a. */
export function stagePixelNativeSuite(options: PixelNativeSuiteStageOptions): PixelNativeSuiteStageResult {
  const signerFile = path.join(options.repoRoot, "apps/app/aosp/signing/release-signer.json");
  const expectedSigner = readJsonRecord(signerFile, "release-signer.json").signerSha256;
  if (typeof expectedSigner !== "string" || !SHA256_RE.test(expectedSigner.toLowerCase())) {
    throw new Error("Invalid signerSha256 in release-signer.json");
  }
  const signerSha256 = expectedSigner.toLowerCase();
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
  assertHeadlessCoreManifest(headlessCoreApk, options.aapt);

  const screenshotActionPatch = options.aospRoot === undefined
    ? "skipped"
    : applyVerifiedSourcePatch(options.repoRoot, options.aospRoot, SCREENSHOT_ACTION_MANIFEST);

  const headlessCoreSha256 = digests.get(HEADLESS_CORE_APK_NAME);
  if (headlessCoreSha256 === undefined) throw new Error("Verified Headless Core digest missing");
  applyHeadlessCoreToStage(options.stagedDir, headlessCoreApk, headlessCoreSha256);

  const suiteOut = path.join(options.stagedDir, "alpha-next-suite");
  rmSync(suiteOut, { recursive: true, force: true });
  mkdirSync(suiteOut, { recursive: true });
  const stagedSignal = stageThirdPartySignal(options, suiteOut);
  copyTreeClean(path.join(options.repoRoot, "apps/app/aosp/branding"), path.join(suiteOut, "branding"));
  copyTreeClean(path.join(options.repoRoot, "apps/app/aosp/launcher3"), path.join(suiteOut, "launcher3"));
  const partnerLayout = path.join(suiteOut, "launcher3/partner/res/xml/partner_default_layout.xml");
  if (existsSync(partnerLayout)) {
    writeFileSync(
      partnerLayout,
      rewritePartnerLayoutForNative(readFileSync(partnerLayout, "utf8"), [
        {
          packageName: stagedSignal.pin.packageName,
          className: stagedSignal.pin.launcherActivity,
          screen: 0,
          x: 3,
          y: 4,
        },
      ]),
    );
  }

  const nativeOut = path.join(suiteOut, "native-suite");
  const nativeApksOut = path.join(nativeOut, "apks");
  mkdirSync(nativeApksOut, { recursive: true });
  for (const asset of ["Android.bp", "native-suite.mk", "privapp-permissions-alpha-native-suite.xml"]) {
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

  const productMakefile = path.join(options.stagedDir, "alpha_stallion_phone.mk");
  if (!existsSync(productMakefile)) throw new Error(`Missing staged Pixel product makefile: ${productMakefile}`);
  const inheritLine = "$(call inherit-product, vendor/alphaphone/alpha-next-suite/alpha-suite.mk)";
  const productContent = readFileSync(productMakefile, "utf8");
  if (!productContent.includes(inheritLine)) {
    writeFileSync(productMakefile, `${productContent.trimEnd()}\n${inheritLine}\n`);
  }

  const manifestFile = path.join(suiteOut, "suite-manifest.json");
  const manifestBody = {
    schemaVersion: 1,
    signerSha256,
    screenshotActionPatch,
    headlessCore: { filename: HEADLESS_CORE_APK_NAME, sha256: headlessCoreSha256 },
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
    thirdPartyApks: [stagedSignal.summary],
    skippedThinIds: skippedIds,
  };
  writeFileSync(manifestFile, `${JSON.stringify(manifestBody, null, 2)}\n`);
  return {
    headlessCoreApk,
    headlessCoreSha256,
    signerSha256,
    nativeApkCount: nativeSources.length,
    thinApkCount: thinSources.length,
    thirdPartyApks: [stagedSignal.summary],
    skippedThinIds: skippedIds,
    screenshotActionPatch,
    suiteManifestFile: manifestFile,
    suiteManifestSha256: sha256File(manifestFile),
  };
}
