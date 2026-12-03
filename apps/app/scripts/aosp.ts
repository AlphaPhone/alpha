#!/usr/bin/env node
// spec/app/image/index.md, "Story: Stage Alpha into an image"; spec/app/image/index.md, "Story: Keep the phone and messages on Alpha's phone"; spec/app/image/index.md, "Story: Let a handed-over phone update its launcher on its own"; spec/app/image/index.md, "Story: Update an Alpha Pixel by cable, and get back"; spec/app/image/index.md, "Story: Sign Alpha's releases with one key"; spec/release/os.md, "Story: Enrol the image's updater"; spec/release/os.md, "Story: Update an image by hand"; spec/release/os.md, "Story: Recover an image"; spec/release/os.md, "Story: Run the drills"; spec/release/os.md, "Enrolment is staged only with exactly the pinned profile, and staged disabled"; spec/release/os.md, "A production release enrols its updater only after a qualification that enabled it with every gate and drill passed, kept a known-good release of the pinned product and keys that wipes nothing, and applied a newer published release"; spec/release/os.md, "A drill's result is recorded by the release owner only once that drill has been run, and a failed drill takes back physical recovery and turns the updater off"
// spec/release/os.md, "A private Pixel qualification image requires every disabled-device drill and an applied published release"
import { createHash } from "node:crypto";
import { appendFileSync, copyFileSync, cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { crc32 } from "node:zlib";
import {
  aaptManifestTree, composeProduct, createDevelopmentLauncherDescriptor, decrypt, enrollUpdater, generate, otaMain, parseArgs, prepareProductContribution, provisioningComponents,
  requireClockProduct, signRelease, signReleaseRequest, stageLauncher, stageListener, validateDescriptor, verifyDeviceSource, verifyImage, verifySecureCameraSource,
  verifySource, writeImageCapability, writeImageProvisioningOverlay, writeReleaseRecord, writeRoleOverrides, writeSecureCameraOverlay,
} from "@elizaos/os";
import { Data, Effect, Schema } from "effect";
import {
  alphaChannel, alphaPrivileged, channelIsAlphas, firstBootGrants, grantsAdmitted, imageTelephony, listenerImage, privilegedAdmitted, provisionsHome, readsChannel,
  readsSourceLock, signerRecordAdmitted, stageProblems, type OtaCommand, type Patch, type Stage, type Target,
} from "../gen/app__image.ts";
import * as Os from "../gen/release__os.ts";
import { pixelCameraOverrides, pixelImagePatches, pixelSourceRequest, soongNativePatch } from "./pixel-source.ts";
import { ReleaseRefused, dispatch, ledger, osKept, runCli } from "./release.ts";

const app = resolve(dirname(fileURLToPath(import.meta.url)), "..");

/** A path of this package, or of eliza's os package when it starts with `@elizaos/os/`. */
export const place = (relative: string) => relative.startsWith("@elizaos/os/") ? fileURLToPath(import.meta.resolve(relative)) : join(app, relative);
const sha256File = (file: string) => createHash("sha256").update(readFileSync(file)).digest("hex");
const json = (relative: string): unknown => JSON.parse(readFileSync(place(relative), "utf8"));

export class UsageError extends Data.TaggedError("UsageError")<{ readonly message: string }> {}
export class StageRefused extends Data.TaggedError("StageRefused")<{ readonly problems: readonly string[]; readonly message: string }> {}
export class InputUnreadable extends Data.TaggedError("InputUnreadable")<{ readonly message: string }> {}

/** Reads and checks done before any tool runs, as the failure they are. */
const attempt = <A>(read: () => A) => Effect.try({
  try: read,
  catch: (cause) => cause instanceof UsageError || cause instanceof StageRefused || cause instanceof ReleaseRefused ? cause : new InputUnreadable({ message: cause instanceof Error ? cause.message : String(cause) }),
});

const PRODUCTS: Readonly<Record<Target, string>> = { Cuttlefish: "aosp/cuttlefish.json", Pixel10a: "aosp/pixel10a.json" };
const RELEASE = "aosp/pixel10a-release.json";
const CHANNEL = "aosp/pixel10a-ota-channel.json";
const KEY_MANIFEST = "aosp/signing/alpha-key-manifest.json";
const ENROLLMENT = "aosp/pilot-system-update-enrollment.json";
const RELEASE_SIGNER = "aosp/signing/release-signer.json";
const SUITE_REGISTRY = "android/suite/apps.json";
const SUITE_CONTROL_BRIDGE_DIR = "aosp/control-bridge";
const SUITE_SANDBOXED_PLAY_DIR = "aosp/sandboxed-play";
const SUITE_LAUNCHER3_DIR = "aosp/launcher3";
const SUITE_BRANDING_DIR = "aosp/branding";
const SUITE_BRANDING_MAKEFILE = "aosp/branding/branding.mk";
const SUITE_BRANDING_LAUNCHER_POLICY_DIR = "aosp/branding/launcher-policy";
const SUITE_CORE_LAUNCHER_DIR = "aosp/branding/core-launcher";
const SUITE_CORE_LAUNCHER_APPLY_SCRIPT = "aosp/branding/system-entry/apply.py";
const SUITE_NOTIFICATION_ASSISTANT_DIR = "aosp/notification-assistant";
const SUITE_THEMES_DIR = "aosp/themes";
const SUITE_NATIVE_SUITE_DIR = "aosp/native-suite";
const NATIVE_UI_MODULES = [
  "AlphaOsSettings",
  "AlphaOverlay",
  "AlphaAssistant",
  "AlphaPhone",
  "AlphaMessages",
  "AlphaNotes",
] as const;
const NATIVE_UI_REPLACED_SUITE_IDS = new Set(["phone", "messages", "notes"]);
const FORBIDDEN_NATIVE_PRIVAPP_PERMISSIONS = [
  "android.permission.INSTALL_PACKAGES",
  "android.permission.DELETE_PACKAGES",
  "android.permission.INJECT_EVENTS",
  "android.permission.READ_FRAME_BUFFER",
  "android.permission.WRITE_SECURE_SETTINGS",
] as const;
const CONTROL_BRIDGE_V1_METHODS = [
  "getProtocolVersion",
  "getCapabilities",
  "captureDisplay",
  "injectKeyEvent",
  "injectMotionEvent",
  "setAlphaAccessibilityEnabled",
] as const;
const CONTROL_BRIDGE_V2_METHODS = [
  "createVirtualDisplay",
  "releaseVirtualDisplay",
  "launchPackageOnDisplay",
  "listVirtualDisplays",
  "injectKeyEventOnDisplay",
  "injectMotionEventOnDisplay",
] as const;
const FORBIDDEN_NAS_PERMISSIONS = [
  "android.permission.INTERNET",
  "android.permission.WRITE_SECURE_SETTINGS",
  "android.permission.INSTALL_PACKAGES",
  "android.permission.DELETE_PACKAGES",
  "android.permission.READ_FRAME_BUFFER",
  "android.permission.READ_SMS",
  "android.permission.CALL_PHONE",
  "android.permission.READ_CALL_LOG",
  "android.permission.CAMERA",
  "android.permission.RECORD_AUDIO",
  "android.permission.ACCESS_FINE_LOCATION",
] as const;
const CURATED_THEME_SLUGS = [
  "ink-dark",
  "crisp-light",
  "tokyo-night",
  "gruvbox",
  "catppuccin",
  "everforest",
] as const;
const SUITE_SWITCHES = [
  "with-launcher3",
  "with-control-bridge",
  "with-sandboxed-play",
  "with-core-launcher",
  "with-notification-assistant",
  "with-themes",
  "with-native-ui",
  "full-alpha-next",
] as const;
const ALPHA_NEXT_ROLES_OVERLAY_MODULE = "AlphaNextRolesOverlay";
const ALPHA_SUITE_PRIVAPP_PERMISSIONS_MODULE = "AlphaSuitePrivappPermissions";
const ALPHA_SUITE_DEFAULT_PERMISSIONS_MODULE = "AlphaSuiteDefaultPermissions";
const ALPHA_HOME_PREFERRED_APP_MODULE = "AlphaHomePreferredApp";
const LAUNCHER3_HOME_COMPONENT = "com.android.launcher3/com.android.launcher3.uioverrides.QuickstepLauncher";
const ALPHA_NEXT_DEFAULT_ROLES: Readonly<Record<string, string>> = {
  HOME: "com.android.launcher3",
  ASSISTANT: "ai.alphacompute.alphaphone",
  DIALER: "ai.alphacompute.phone",
  SMS: "ai.alphacompute.messages",
  BROWSER: "ai.alphacompute.browser",
  NOTES: "ai.alphacompute.notes",
};
const ALPHA_NEXT_NATIVE_DEFAULT_ROLES: Readonly<Record<string, string>> = {
  HOME: "com.android.launcher3",
  ASSISTANT: "ai.alphacompute.native.assistant",
  DIALER: "ai.alphacompute.native.phone",
  SMS: "ai.alphacompute.native.messages",
  BROWSER: "ai.alphacompute.browser",
  NOTES: "ai.alphacompute.native.notes",
};
const FORBIDDEN_BINARY_EXTENSIONS = new Set([".apk", ".apex", ".jar", ".dex", ".so", ".vdex", ".odex"]);
const ANDROID_PACKAGE_ID = /^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$/;
const HEX_40 = /^[0-9a-f]{40}$/;
const HEX_64 = /^[0-9a-f]{64}$/;
const PRIVILEGED_SUITE_PERMISSIONS = new Set([
  "android.permission.INSTALL_SELF_UPDATES",
  "android.permission.READ_PRIVILEGED_PHONE_STATE",
  "android.permission.WRITE_SECURE_SETTINGS",
]);
const SUITE_STOCK_OVERRIDES: Readonly<Record<string, readonly string[]>> = {
  core: ["QuickSearchBox"],
  phone: ["Dialer"],
  messages: ["messaging"],
  contacts: ["Contacts"],
  calendar: ["Calendar"],
  clock: ["DeskClock"],
  camera: ["Camera2"],
  photos: ["Gallery2"],
  browser: ["Browser2"],
};
const CAPABILITY_VALUES = "android/app/src/main/res/values/aosp-capabilities.xml";
const STOCK_SOURCE_LOCK = "@elizaos/os/aosp/sources/pixel10a-stallion.json";
const SHARED_SOURCE_LOCK = "@elizaos/os/aosp/aosp.lock.json";
const LISTENER_CERTIFICATE = "aosp/signing/public/alphaphone_app.x509.pem";
const IMAGE_PROVISIONING = { module: "AlphaImageCapabilityOverlay", overlayable: "AlphaImageProvisioning", resource: "alpha_aosp_image_capability" };
const SENSE = { moduleName: "AlphaSense", componentPackage: "ai.alphacompute.alphaphone.sense", wakeNames: ["alpha"] };
const NATIVE_ABI: Readonly<Record<Target, "x86_64" | "arm64-v8a">> = { Cuttlefish: "x86_64", Pixel10a: "arm64-v8a" };
const NATIVE_ARCH: Readonly<Record<Target, "x86_64" | "arm64">> = { Cuttlefish: "x86_64", Pixel10a: "arm64" };
const NATIVE_ELF_MACHINE: Readonly<Record<"x86_64" | "arm64-v8a", number>> = { x86_64: 0x3e, "arm64-v8a": 0xb7 };
const JNI_LIBRARY_NAME = /^lib[A-Za-z0-9_.+-]+\.so$/;
const EXECUTABLE_NATIVE_LIBS = new Set(["libeliza_node.so"]);
const PLACEHOLDER = /^(unset|todo|tbd)$|placeholder/i;

const PATCHES: Readonly<Record<string, { readonly patch: Patch; readonly manifest: string; readonly file: string }>> = {
  "chip": { patch: "Chip", manifest: "@elizaos/os/aosp/sense/systemui/chip/manifest.json", file: "@elizaos/os/aosp/sense/systemui/chip/listening-chip.patch" },
  "ops": { patch: "Ops", manifest: "@elizaos/os/aosp/sense/systemui/manifest.json", file: "@elizaos/os/aosp/sense/systemui/microphone-ops.patch" },
  "assist": { patch: "Assist", manifest: "@elizaos/os/aosp/sense/systemui/assist/manifest.json", file: "@elizaos/os/aosp/sense/systemui/assist/assist-identity.patch" },
  "protected-power": { patch: "ProtectedPower", manifest: "@elizaos/os/aosp/sense/systemui/power/manifest.json", file: "@elizaos/os/aosp/sense/systemui/power/protected-power-voice.patch" },
  "soong-memory": { patch: "SoongMemory", manifest: "aosp/build-host/manifest.json", file: "aosp/build-host/soong-memory.patch" },
  "sense-policy": { patch: "SensePolicy", manifest: "aosp/branding/sense-policy/manifest.json", file: "aosp/branding/sense-policy/alpha-sense-policy.patch" },
};

const OTA_COMMANDS: Readonly<Record<string, OtaCommand>> = {
  "check": "Check", "apply": "Apply", "status": "Status", "fallback": "Fallback", "stock-archive": "StockArchive", "verify-stock": "VerifyStock", "retain-known-good": "RetainKnownGood",
};

const USAGE = [
  "pnpm aosp stage --target cuttlefish|pixel10a --apk FILE --aosp-source DIR --output NEW_DIR [--development [--owner-telephony]] [--descriptor FILE] [--factory-image FILE (pixel10a)] [--listener-apk FILE --listener-descriptor FILE [--listener-qualification FILE --listener-voice-host FILE --listener-voice-host-sha256 SHA256 --listener-models FILE --listener-models-sha256 SHA256]] [--patch chip|ops|assist|protected-power|soong-memory|sense-policy ...] [--aapt PATH] [--apksigner PATH]",
  "pnpm aosp source-request --aosp-source DIR --factory-image FILE",
  "pnpm aosp descriptor --apk-sha256 SHA256 --certificate-sha256 SHA256 --output NEW_FILE",
  "pnpm aosp ota check|apply|status|fallback|stock-archive|verify-stock|retain-known-good [eliza's operator options]",
  "pnpm aosp verify --target pixel10a|cuttlefish --serial SERIAL --user N --expected FILE [--adb PATH] [--out NEW_FILE]",
  "pnpm aosp sign --request FILE [--dry-run]",
  "pnpm aosp record --request FILE",
  "pnpm aosp keys generate --output NEW_DIR --passphrase-file FILE [--organization NAME] [--only a,b] | keys decrypt --input DIR --output NEW_DIR --passphrase-file FILE [--only a,b]",
  "pnpm aosp enroll --checkout DIR --certificate PEM --product-makefile-sha256 HEX --receipt NEW_FILE [--purpose qualification] [--execute]",
  "pnpm aosp enrollment-check",
  "pnpm aosp qualification-check",
  "pnpm aosp os --ledger FILE stage | pass --gate GATE | enable | check --from RECORD|stock --to RECORD | start | interrupt | resume | finish | retain-known-good | fallback --to stock --image FILE | fallback --to known-good | drill --drill DRILL --passed|--failed",
  "pnpm aosp suite validate [--registry FILE] [--with-launcher3] [--with-control-bridge] [--with-sandboxed-play] [--with-core-launcher] [--with-notification-assistant] [--with-themes] [--with-native-ui] [--full-alpha-next]",
  "pnpm aosp suite stage --target cuttlefish|pixel10a --output NEW_DIR [--registry FILE] [--apks-dir DIR] [--with-launcher3] [--with-control-bridge] [--with-sandboxed-play] [--with-core-launcher] [--with-notification-assistant] [--with-themes] [--with-native-ui] [--full-alpha-next]",
].join("\n");

interface Flags {
  readonly values: Readonly<Record<string, string>>;
  readonly switches: ReadonlySet<string>;
  readonly repeated: Readonly<Record<string, readonly string[]>>;
}

function flags(argv: readonly string[], spec: { readonly valued: readonly string[]; readonly switches?: readonly string[]; readonly repeated?: readonly string[] }): Flags {
  const values: Record<string, string> = {};
  const switches = new Set<string>();
  const repeated: Record<string, string[]> = {};
  for (let index = 0; index < argv.length; index++) {
    const argument = argv[index] ?? "";
    const name = argument.startsWith("--") ? argument.slice(2) : "";
    if (spec.switches?.includes(name)) {
      if (switches.has(name)) throw new UsageError({ message: `${argument} is given twice` });
      switches.add(name);
      continue;
    }
    const value = argv[index + 1];
    if (!spec.valued.includes(name) && !spec.repeated?.includes(name)) throw new UsageError({ message: `unknown argument ${argument}` });
    if (value === undefined || value === "" || value.startsWith("--")) throw new UsageError({ message: `${argument} needs a value` });
    index++;
    if (spec.repeated?.includes(name)) repeated[name] = [...(repeated[name] ?? []), value];
    else if (Object.hasOwn(values, name)) throw new UsageError({ message: `${argument} is given twice` });
    else values[name] = value;
  }
  return { values, switches, repeated };
}

function required(found: Flags, ...names: string[]): string[] {
  const missing = names.filter((name) => found.values[name] === undefined);
  if (missing.length) throw new UsageError({ message: `${missing.map((name) => `--${name}`).join(", ")} required` });
  return names.map((name) => found.values[name] ?? "");
}

function placeholders(value: unknown): number {
  if (typeof value === "string") return PLACEHOLDER.test(value.trim()) ? 1 : 0;
  if (Array.isArray(value)) return value.reduce((total: number, item: unknown) => total + placeholders(item), 0);
  if (typeof value === "object" && value !== null) return Object.entries(value).reduce((total, [key, item]) => total + (key === "description" ? 0 : placeholders(item)), 0);
  return 0;
}

/** Whether the target's product, with Pixel's release descriptor, has no field unset. */
const productComplete = (target: Target) =>
  (target === "Pixel10a" ? [PRODUCTS.Pixel10a, RELEASE] : [PRODUCTS.Cuttlefish]).every((relative) => placeholders(json(relative)) === 0);

const patchReference = (name: string, manifest: string, file: string) =>
  ({ name, manifestFile: place(manifest), manifestSha256: sha256File(place(manifest)), patchFile: place(file) });

/** The stage a command line asks for, read before any APK, descriptor or source. */
export function stageRequest(argv: readonly string[]) {
  const found = flags(argv, {
    valued: ["target", "apk", "aosp-source", "output", "descriptor", "factory-image", "listener-apk", "listener-descriptor", "listener-qualification", "listener-voice-host", "listener-voice-host-sha256", "listener-models", "listener-models-sha256", "aapt", "apksigner"],
    switches: ["development", "owner-telephony"],
    repeated: ["patch"],
  });
  const [targetName = "", apk = "", source = "", output = ""] = required(found, "target", "apk", "aosp-source", "output");
  if (targetName !== "cuttlefish" && targetName !== "pixel10a") throw new UsageError({ message: "--target must be cuttlefish or pixel10a" });
  const target: Target = targetName === "pixel10a" ? "Pixel10a" : "Cuttlefish";
  if (found.values["factory-image"] !== undefined && target !== "Pixel10a") throw new UsageError({ message: "--factory-image belongs to --target pixel10a" });
  if (target === "Pixel10a" && found.values["factory-image"] === undefined) throw new UsageError({ message: "--target pixel10a needs --factory-image" });
  if (found.values["listener-descriptor"] !== undefined && found.values["listener-apk"] === undefined) throw new UsageError({ message: "--listener-descriptor needs --listener-apk" });
  if (found.values["listener-qualification"] !== undefined && found.values["listener-apk"] === undefined) throw new UsageError({ message: "--listener-qualification needs --listener-apk" });
  if (found.values["listener-apk"] !== undefined && found.values["listener-descriptor"] === undefined && found.values["listener-qualification"] === undefined) {
    throw new UsageError({ message: "--listener-apk needs --listener-descriptor" });
  }
  const voiceHost = found.values["listener-voice-host"];
  const voiceHostHash = found.values["listener-voice-host-sha256"];
  const models = found.values["listener-models"];
  const modelsHash = found.values["listener-models-sha256"];
  const speech = voiceHost !== undefined && voiceHostHash !== undefined && models !== undefined && modelsHash !== undefined
    && /^[0-9a-f]{64}$/.test(voiceHostHash) && /^[0-9a-f]{64}$/.test(modelsHash)
    ? { voiceHost: { file: voiceHost, sha256: voiceHostHash }, models: { file: models, sha256: modelsHash } }
    : undefined;
  if ([voiceHost, voiceHostHash, models, modelsHash].some((input) => input !== undefined)
    && (speech === undefined || found.values["listener-apk"] === undefined))
    throw new UsageError({ message: "Listener speech needs its APK, both reviewed files, and their SHA-256 digests" });
  const named = found.repeated.patch ?? [];
  const unknown = named.filter((name) => !Object.hasOwn(PATCHES, name));
  if (unknown.length) throw new UsageError({ message: `--patch takes ${Object.keys(PATCHES).join(", ")}, not ${unknown.join(", ")}` });
  if (new Set(named).size !== named.length) throw new UsageError({ message: "a --patch is given twice" });
  const stage: Stage = {
    target,
    mode: found.switches.has("development") ? "Development" : "Production",
    descriptorReviewed: found.values.descriptor !== undefined,
    productComplete: productComplete(target),
    ownerTelephony: found.switches.has("owner-telephony"),
    listener: found.values["listener-apk"] !== undefined && found.values["listener-descriptor"] !== undefined,
    qualified: found.values["listener-qualification"] !== undefined,
    speechPinned: speech !== undefined,
    patches: named.flatMap((name) => PATCHES[name]?.patch ?? []),
    branding: false,
  };
  const problems = stageProblems(stage);
  if (problems.length) throw new StageRefused({ problems, message: `Refusing the ${stage.target} ${stage.mode} stage: ${problems.join(", ")}` });
  return { found, stage, apk, source, output, speech };
}

interface Launcher { readonly moduleName: string; readonly packageName: string }

const launcherOf = (target: Target) => attempt(() => (json(PRODUCTS[target]) as { readonly launcher: Launcher }).launcher);
const alphaPermissions = { defaultPermissions: firstBootGrants, privilegedPermissions: alphaPrivileged };

/** The descriptor a stage installs: the reviewed one, or one described from a development APK, held to Alpha's first-boot grants and privileges. */
const launcherDescriptor = (found: Flags, stage: Stage, apk: string, apksigner: string) => Effect.gen(function* () {
  const launcher = yield* launcherOf(stage.target);
  const supplied = found.values.descriptor;
  const descriptor = supplied === undefined
    ? { ...(yield* createDevelopmentLauncherDescriptor({ identity: { brand: "alpha", ...launcher }, apk, apksigner, development: true })), ...alphaPermissions }
    : yield* validateDescriptor(yield* attempt((): unknown => JSON.parse(readFileSync(supplied, "utf8"))));
  const problems: string[] = [];
  if (descriptor.packageName !== launcher.packageName || descriptor.moduleName !== launcher.moduleName) problems.push(`the descriptor is not Alpha's launcher ${launcher.packageName} (${launcher.moduleName})`);
  if (!grantsAdmitted([...(descriptor.defaultPermissions ?? [])])) problems.push(`its first-boot grants must be exactly ${JSON.stringify(firstBootGrants)}`);
  if (!privilegedAdmitted([...(descriptor.privilegedPermissions ?? [])])) problems.push(`its privileged permissions must be exactly ${JSON.stringify(alphaPrivileged)} or none`);
  if (problems.length) return yield* new StageRefused({ problems, message: `Refusing the launcher descriptor: ${problems.join("; ")}` });
  return { descriptor, launcher };
});

/** Writes Alpha's Pixel production launcher descriptor for a reviewed APK and its release certificate, with Alpha's first-boot grants and privileges. */
const productionDescriptor = (argv: readonly string[]) => Effect.gen(function* () {
  const found = yield* attempt(() => flags(argv, { valued: ["apk-sha256", "certificate-sha256", "output"] }));
  const [apkSha256 = "", certificateSha256 = "", output = ""] = yield* attempt(() => required(found, "apk-sha256", "certificate-sha256", "output"));
  const reviewed = yield* validateDescriptor({ schemaVersion: 1, brand: "alpha", ...(yield* launcherOf("Pixel10a")), apkSha256, certificateSha256, ...alphaPermissions });
  yield* attempt(() => writeFileSync(output, `${JSON.stringify(reviewed, null, 2)}\n`, { flag: "wx", mode: 0o600 }));
  return { descriptor: output, packageName: reviewed.packageName };
});

const pixelSource = (argv: readonly string[]) => attempt(() => {
  const found = flags(argv, { valued: ["aosp-source", "factory-image"] });
  const [sourceRoot = "", factory = ""] = required(found, "aosp-source", "factory-image");
  return pixelSourceRequest({ sourceRoot, factory });
});

/** Verifies the complete source before admitting the secure camera overlay against that same inventory. */
export const stageCameraSource = (
  options: Parameters<typeof verifySource>[0],
  files: { readonly inventory?: string; readonly contract?: string } = {},
) => Effect.gen(function* () {
  const checked = yield* (options.factory === undefined ? verifySource(options) : verifyDeviceSource(options));
  if (checked.state.verdict !== "Match" || checked.problems.length > 0) {
    return yield* new StageRefused({ problems: checked.problems, message: `The image source differs from its pinned inventory: ${checked.problems.join(", ")}` });
  }
  const reviewedOverrides = checked.state.lock.device.tag === "PhysicalDevice"
    ? yield* attempt(() => pixelCameraOverrides({ state: checked.state, sourceRoot: options.sourceRoot }, files.inventory))
    : [];
  return yield* verifySecureCameraSource(options.sourceRoot, { ...(files.contract === undefined ? {} : { contract: files.contract }), reviewedOverrides });
});

const stage = (argv: readonly string[]) => Effect.gen(function* () {
  const { found, stage, apk, source, output, speech } = yield* attempt(() => stageRequest(argv));
  const aapt = found.values.aapt ?? "aapt";
  const apksigner = found.values.apksigner ?? "apksigner";
  const { descriptor, launcher } = yield* launcherDescriptor(found, stage, apk, apksigner);
  const production = stage.mode === "Production" || listenerImage(stage);
  const patches = yield* attempt(() => [...(stage.target === "Pixel10a" ? pixelImagePatches() : [soongNativePatch()]),
    ...(found.repeated.patch ?? []).flatMap((name) => { const known = PATCHES[name]; return known === undefined ? [] : [patchReference(known.patch === "ProtectedPower" ? "power" : name, known.manifest, known.file)]; })]);
  const factory = found.values["factory-image"];
  const sourceOptions = yield* attempt(() => {
    if (factory !== undefined) return pixelSourceRequest({ sourceRoot: source, factory, patches });
    const file = place(SHARED_SOURCE_LOCK);
    return { profile: { name: "cuttlefish", file, sha256: sha256File(file) }, sourceRoot: source, patches };
  });
  const camera = yield* stageCameraSource(sourceOptions);
  const provisioning = {
    assistant: listenerImage(stage) ? { tag: "ListenerAssistant" as const, power: true } : { tag: "NoAssistant" as const },
    requires: { autofill: true, allFilesAccess: true },
    telephonyRoles: true,
    lockScreen: "SystemOwnsLockScreen" as const,
  };
  if (!imageTelephony(stage)) yield* provisioningComponents(yield* aaptManifestTree(apk, { aapt }), launcher.packageName, {
    assistant: { tag: "NoAssistant" },
    requires: { autofill: false, allFilesAccess: false },
    telephonyRoles: false,
    lockScreen: provisioning.lockScreen,
  });
  const scratch = yield* attempt(() => mkdtempSync(join(tmpdir(), "alpha-aosp-")));
  return yield* Effect.ensuring(Effect.gen(function* () {
    const descriptorFile = join(scratch, "launcher.json");
    yield* attempt(() => writeFileSync(descriptorFile, `${JSON.stringify(descriptor, null, 2)}\n`, { flag: "wx", mode: 0o600 }));
    const staged = yield* stageLauncher({
      descriptor: descriptorFile, apk, output, aapt, apksigner, development: !production,
      nativeAbi: NATIVE_ABI[stage.target], nativeInstall: "soong", deferSoong: true,
      ...(provisionsHome(stage) ? { provisioning } : {}),
    });
    const launcherApk = join(output, "Launcher.apk");
    const tree = yield* aaptManifestTree(launcherApk, { aapt });
    const contribution = yield* prepareProductContribution((features) => Effect.gen(function* () {
      yield* writeImageCapability(features, launcher.packageName);
      yield* requireClockProduct(features);
      yield* writeSecureCameraOverlay(features, camera.source);
      if (imageTelephony(stage)) {
        if (!provisionsHome(stage)) yield* writeRoleOverrides(features, launcher.packageName, (yield* provisioningComponents(tree, launcher.packageName, provisioning)).overrides);
        yield* attempt(() => writeTelephonyDefaults(features, launcher.packageName));
        const hostValues = yield* attempt(() => readFileSync(place(CAPABILITY_VALUES), "utf8"));
        yield* writeImageProvisioningOverlay(features, launcher.packageName, { mode: production ? "StageProduction" : "StageDevelopment", hostValues, ...IMAGE_PROVISIONING });
      }
      const listenerApk = found.values["listener-apk"];
      const listenerDescriptor = found.values["listener-descriptor"];
      const qualification = found.values["listener-qualification"];
      if (stage.listener && listenerApk !== undefined && listenerDescriptor !== undefined) yield* stageListener({
        output: features, launcher: { apk: launcherApk, descriptor: descriptorFile }, apk: listenerApk,
        descriptor: listenerDescriptor,
        ...(speech === undefined ? {} : { speech }),
        ...SENSE, policyCertificate: place(LISTENER_CERTIFICATE), sdkCommit: ((yield* attempt(() => json("../../eliza.lock.json"))) as { readonly commit: string }).commit,
        source: sourceOptions, production, aapt, apksigner,
        ...(qualification === undefined ? {} : { activation: provisioning, qualification: { file: qualification, sha256: yield* attempt(() => sha256File(qualification)) } }),
      });
    }));
    const product = yield* composeProduct({
      output, descriptor: place(PRODUCTS[stage.target]), source: sourceOptions,
      purpose: production ? "Production" : "Development", provisioning, contribution, aapt,
    });
    return { staged: staged.evidence, product, imageTelephony: imageTelephony(stage), claims: "staging only: not an image build, a boot, an update or acceptance" };
  }), Effect.sync(() => rmSync(scratch, { recursive: true, force: true })));
});

/** Names the launcher Android's default dialer and SMS app, which Android gives a role only while no app holds it, as on a freshly flashed phone. */
export function writeTelephonyDefaults(output: string, packageName: string): string {
  const config = "telephony-defaults/overlay/frameworks/base/core/res/res/values/config.xml";
  mkdirSync(dirname(join(output, config)), { recursive: true });
  writeFileSync(join(output, config), [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<resources>",
    `    <string name="config_defaultDialer" translatable="false">${packageName}</string>`,
    `    <string name="config_defaultSms" translatable="false">${packageName}</string>`,
    "</resources>",
    "",
  ].join("\n"), { flag: "wx" });
  appendFileSync(join(output, "product.mk"),
    "\nalpha_telephony_defaults_dir := $(patsubst %/,%,$(dir $(lastword $(filter %/product.mk,$(MAKEFILE_LIST)))))/telephony-defaults\nPRODUCT_PACKAGE_OVERLAYS += $(alpha_telephony_defaults_dir)/overlay\n");
  return config;
}

/** The operator's arguments, with Alpha's channel and the stallion stock source lock where the command reads one and none was given. */
export function otaArguments(argv: readonly string[]): string[] {
  const command = OTA_COMMANDS[argv[0] ?? ""];
  const args = [...argv];
  if (command === undefined) return args;
  if (readsChannel(command) && !args.includes("--channel")) args.push("--channel", place(CHANNEL));
  if (readsSourceLock(command) && !args.includes("--source-lock")) args.push("--source-lock", place(STOCK_SOURCE_LOCK));
  return args;
}

const ota = (argv: readonly string[]) => Effect.gen(function* () {
  if (argv.includes("--channel") || argv.includes("--source-lock")) {
    return yield* new UsageError({ message: "--channel and --source-lock are pinned by Alpha and cannot be overridden" });
  }
  const channel = (yield* attempt(() => json(CHANNEL))) as { readonly channel: string; readonly product: string; readonly device: string; readonly downgradeAllowed: boolean };
  if (!channelIsAlphas({ name: channel.channel, product: channel.product, device: channel.device, downgradeAllowed: channel.downgradeAllowed }))
    return yield* new UsageError({ message: `${CHANNEL} is not Alpha's channel ${JSON.stringify(alphaChannel)}` });
  return yield* otaMain(otaArguments(argv));
});

const verify = (argv: readonly string[]) => Effect.gen(function* () {
  const found = yield* attempt(() => flags(argv, { valued: ["target", "serial", "user", "expected", "adb", "out"] }));
  const [target = "", serial = "", user = "", expectedFile = ""] = yield* attempt(() => required(found, "target", "serial", "user", "expected"));
  if (target !== "pixel10a" && target !== "cuttlefish") return yield* new UsageError({ message: "--target must be pixel10a or cuttlefish" });
  const expected = yield* attempt((): unknown => JSON.parse(readFileSync(expectedFile, "utf8")));
  const report = yield* verifyImage({ target, serial, user, expected, ...(found.values.adb === undefined ? {} : { adb: found.values.adb }) });
  const out = found.values.out;
  if (out !== undefined) yield* attempt(() => writeFileSync(out, `${JSON.stringify(report, null, 2)}\n`, { flag: "wx", mode: 0o600 }));
  return report;
});

function requestOf(argv: readonly string[], switches: readonly string[], reserved: readonly string[]) {
  const found = flags(argv, { valued: ["request"], switches });
  const [file = ""] = required(found, "request");
  const parsed: unknown = JSON.parse(readFileSync(file, "utf8"));
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
    throw new UsageError({ message: `${file} must hold a JSON object` });
  }
  const request = parsed as Readonly<Record<string, unknown>>;
  const overridden = reserved.filter((key) => Object.hasOwn(request, key));
  if (overridden.length > 0) {
    throw new UsageError({ message: `${file} must not set Alpha-pinned field(s): ${overridden.join(", ")}` });
  }
  return { request, switches: found.switches };
}

const sign = (argv: readonly string[]) => Effect.gen(function* () {
  const signer = yield* attempt(() => json(RELEASE_SIGNER));
  if (!signerRecordAdmitted({ rotation: typeof signer === "object" && signer !== null && Object.hasOwn(signer, "apkSigningRotation") }))
    return yield* new UsageError({ message: `${RELEASE_SIGNER} still has apkSigningRotation; Alpha signs with one key. Delete the apkSigningRotation object.` });
  const alpha = { descriptor: place(RELEASE), product: place(PRODUCTS.Pixel10a), channel: place(CHANNEL), keyManifest: place(KEY_MANIFEST) };
  const { request, switches } = yield* attempt(() => requestOf(argv, ["dry-run"], Object.keys(alpha)));
  return yield* signRelease(yield* signReleaseRequest({ ...request, ...alpha }, switches.has("dry-run")));
});

const record = (argv: readonly string[]) => Effect.gen(function* () {
  const { request } = yield* attempt(() => requestOf(argv, [], ["channel"]));
  return yield* writeReleaseRecord({ ...request, channel: place(CHANNEL) });
});

const keys = (argv: readonly string[]) => Effect.gen(function* () {
  const [command, ...rest] = argv;
  switch (command) {
    case "generate": {
      const options = yield* Effect.mapError(parseArgs(rest.includes("--manifest") ? rest : [...rest, "--manifest", place(KEY_MANIFEST)]), (failure) => new UsageError({ message: failure.reason }));
      return yield* generate(options);
    }
    case "decrypt": {
      const found = yield* attempt(() => flags(rest, { valued: ["input", "output", "passphrase-file", "only"] }));
      const [input = "", output = "", passphraseFile = ""] = yield* attempt(() => required(found, "input", "output", "passphrase-file"));
      return yield* decrypt({ input, output, passphraseFile, ...(found.values.only === undefined ? {} : { only: found.values.only }) });
    }
    default:
      return yield* new UsageError({ message: `keys takes generate or decrypt, not ${command ?? "nothing"}` });
  }
});

const enroll = (argv: readonly string[]) => Effect.gen(function* () {
  const found = yield* attempt(() => flags(argv, { valued: ["checkout", "certificate", "product-makefile-sha256", "receipt", "purpose"], switches: ["execute"] }));
  const [checkout = "", certificate = "", productMakefileSha256 = "", receipt = ""] = yield* attempt(() => required(found, "checkout", "certificate", "product-makefile-sha256", "receipt"));
  if (found.values.purpose === "qualification") {
    const reviewed = yield* attempt(() => reviewedPixelQualification(app));
    if (productMakefileSha256 !== reviewed.productMakefileSha256) {
      return yield* new UsageError({ message: "The Pixel qualification applies to a different staged product makefile" });
    }
    const channel = { manifestUrl: reviewed.manifestUrl, hosts: [new URL(reviewed.manifestUrl).hostname], product: Os.pinned.product,
      device: Os.pinned.device, otaCertificateSha256: reviewed.certificateSha256 };
    return yield* enrollUpdater({ checkout, descriptor: place(PRODUCTS.Pixel10a), channel, certificate, productMakefileSha256, receipt, execute: found.switches.has("execute") });
  }
  if (found.values.purpose !== undefined) return yield* new UsageError({ message: "--purpose accepts qualification" });
  const profile = yield* attempt(() => enrolledProfile());
  if (!Os.isPinned(profile)) {
    return yield* new UsageError({ message: `${ENROLLMENT} does not match the OS spec's pinned profile` });
  }
  const pilot = (yield* attempt(() => json(ENROLLMENT))) as { readonly manifestUrl: string; readonly hosts: readonly string[]; readonly product: string; readonly device: string; readonly otaCertificateSha256: string };
  const channel = { manifestUrl: pilot.manifestUrl, hosts: pilot.hosts, product: pilot.product, device: pilot.device, otaCertificateSha256: pilot.otaCertificateSha256 };
  return yield* enrollUpdater({ checkout, descriptor: place(PRODUCTS.Pixel10a), channel, certificate, productMakefileSha256, receipt, execute: found.switches.has("execute") });
});

const GATES: Readonly<Record<string, Os.Gate>> = {
  "signed-image": "SignedImage", "channel": "ChannelGate", "trust": "Trust", "selinux": "Selinux", "engine": "Engine",
  "physical-recovery": "PhysicalRecovery", "cache-retention": "CacheRetention", "candidate-recovery": "CandidateRecovery",
};
const DRILLS: Readonly<Record<string, Os.Drill>> = {
  "signed-update": "SignedUpdate", "interrupted-update": "InterruptedUpdate", "compatible-rollback": "CompatibleRollback", "stock-recovery": "StockRecovery",
};

/** The profile the image's enrolment stages: the pilot enrolment's manifest, hosts, product, device and certificate, with the channel's verified-boot key. */
function enrolledProfile(): Os.Profile {
  const pilot = json(ENROLLMENT) as { readonly manifestUrl: string; readonly hosts: readonly string[]; readonly product: string; readonly device: string; readonly otaCertificateSha256: string; readonly rotatePlatformOrAVBKeys: boolean; readonly wipeData: boolean };
  const channel = json(CHANNEL) as { readonly avbPublicKeySha256: string; readonly downgradeAllowed: boolean };
  return {
    manifest: pilot.manifestUrl, hosts: pilot.hosts.join(" "), product: pilot.product, device: pilot.device,
    certificate: pilot.otaCertificateSha256, avb: channel.avbPublicKeySha256, rotate: pilot.rotatePlatformOrAVBKeys, wipe: pilot.wipeData, downgrade: channel.downgradeAllowed,
  };
}

function parseBuildDate(raw: unknown, file: string): number {
  const value = typeof raw === "number" ? raw : typeof raw === "string" && /^\d+$/.test(raw.trim()) ? Number(raw.trim()) : Number.NaN;
  if (!Number.isSafeInteger(value) || value <= 0) {
    throw new UsageError({ message: `Invalid build.dateUtc in ${file}: expected a positive integer epoch timestamp` });
  }
  return value;
}

function parseOtaWipe(raw: unknown): boolean {
  if (raw === undefined || raw === "") return false;
  if (typeof raw !== "string") return true;
  const normalized = raw.trim().toLowerCase();
  if (normalized === "no" || normalized === "false" || normalized === "0") return false;
  return true;
}

/** A signed release record as the OS spec reads it, or the stock image. */
function imageRecord(file: string): Os.ImageRecord {
  if (file === "stock") return Os.stock;
  const record = JSON.parse(readFileSync(file, "utf8")) as {
    readonly build: { readonly dateUtc: string | number }; readonly product: string; readonly device: string;
    readonly certificates: { readonly releasekey: string }; readonly verifiedBoot: { readonly publicKeySha256: string };
    readonly payload?: { readonly metadata?: Readonly<Record<string, string>> };
  };
  return {
    build: parseBuildDate(record.build.dateUtc, file), product: record.product, device: record.device, certificate: record.certificates.releasekey,
    avb: record.verifiedBoot.publicKeySha256, wipe: parseOtaWipe(record.payload?.metadata?.["ota-wipe"]),
  };
}

const REVIEWED_ENROLLMENT = "aosp/pixel10a-enrollment.json";
const REVIEWED_QUALIFICATION = "aosp/pixel10a-qualification.json";
const reviewDigest = Schema.String.check(Schema.isPattern(/^[a-f0-9]{64}$/));
const reviewFile = Schema.Struct({
  file: Schema.String.check(Schema.isPattern(/^aosp\/release-evidence\/[A-Za-z0-9][A-Za-z0-9_.-]*\.json$/)),
  sha256: reviewDigest,
});
const executionId = Schema.String.check(Schema.isPattern(/^[1-9][0-9]{0,24}$/));
const approvalFields = {
  schema: Schema.Literal(1), ledger: reviewFile, knownGood: reviewFile, manifest: reviewFile,
  sourceLockSha256: reviewDigest, productMakefileSha256: reviewDigest,
  publication: Schema.Struct({ run: executionId, attempt: executionId, commit: Schema.String.check(Schema.isPattern(/^[a-f0-9]{40}$/)) }),
  evidence: Schema.Record(Schema.String, reviewFile),
};
const readEnrollmentApproval = Schema.decodeUnknownSync(Schema.Struct(approvalFields), { onExcessProperty: "error" });
const readQualificationApproval = Schema.decodeUnknownSync(Schema.Struct({
  ...approvalFields, manifestUrl: Schema.String, publishedRelease: Schema.optionalKey(reviewFile),
}), { onExcessProperty: "error" });
const readDrillEvidence = Schema.decodeUnknownSync(Schema.Struct({
  schema: Schema.Literal(1), drill: Schema.String, result: Schema.Literal("passed"),
}));
const readReleaseIdentity = Schema.decodeUnknownSync(Schema.Struct({
  build: Schema.Struct({ fingerprint: Schema.String }), artifacts: Schema.Struct({ ota: Schema.Struct({ sha256: reviewDigest }) }),
}));

function privateQualificationManifest(value: string): string {
  const url = URL.parse(value);
  if (url === null || url.href !== value || url.protocol !== "https:" || url.port !== "" || url.username !== "" || url.password !== ""
    || url.search !== "" || url.hash !== "" || !/^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z][a-z0-9-]{0,62}$/.test(url.hostname)
    || Os.pinned.hosts.split(" ").some((host) => url.hostname === host || url.hostname.endsWith(`.${host}`))
    || /(?:^|\.)(?:github\.com|githubusercontent\.com|github\.io|githubassets\.com)$/.test(url.hostname)
    || !/^\/(?:[A-Za-z0-9][A-Za-z0-9._-]*\/)*[A-Za-z0-9][A-Za-z0-9._-]*\.json$/.test(url.pathname)) {
    throw new UsageError({ message: "The Pixel qualification needs a reviewed private HTTPS JSON manifest without credentials" });
  }
  return value;
}

const publicProductionFingerprint = (value: string) =>
  /^Alpha\/alpha_stallion_phone\/stallion:17\/\S+:user\/release-keys$/.test(value) && !value.includes("/alpha.qual.");

function reviewedPixelRelease(root: string, purpose: "fleet" | "qualification") {
  const approvedFile = join(root, purpose === "qualification" ? REVIEWED_QUALIFICATION : REVIEWED_ENROLLMENT);
  const bytes = readFileSync(approvedFile);
  const raw: unknown = JSON.parse(bytes.toString("utf8"));
  const qualification = purpose === "qualification" ? readQualificationApproval(raw) : undefined;
  const approval = qualification ?? readEnrollmentApproval(raw);
  const manifestUrl = qualification === undefined ? Os.pinned.manifest : privateQualificationManifest(qualification.manifestUrl);
  const evidenceNames = Object.keys(approval.evidence);
  const requiredEvidence = qualification === undefined ? [...Object.keys(GATES), ...Object.keys(DRILLS)] : Object.keys(DRILLS);
  if (evidenceNames.length !== requiredEvidence.length || !requiredEvidence.every((name) => Object.hasOwn(approval.evidence, name))) {
    throw new UsageError({ message: qualification === undefined ? "The Pixel enrollment must link each gate and every physical drill to reviewed evidence"
      : "The private Pixel qualification must link all four physical drills to reviewed evidence" });
  }
  const reviewed = (reference: typeof approval.ledger) => {
    const file = join(root, reference.file);
    if (sha256File(file) !== reference.sha256) throw new UsageError({ message: `The reviewed enrollment file changed: ${reference.file}` });
    return file;
  };
  const ledgerFile = reviewed(approval.ledger);
  const releaseFile = reviewed(approval.knownGood);
  const manifestFile = reviewed(approval.manifest);
  const load = (file: string): unknown => JSON.parse(readFileSync(file, "utf8"));
  for (const [name, reference] of Object.entries(approval.evidence)) {
    const evidence = load(reviewed(reference));
    if (qualification === undefined) Schema.decodeUnknownSync(Schema.Record(Schema.String, Schema.Unknown))(evidence);
    else if (readDrillEvidence(evidence).drill !== name) {
      throw new UsageError({ message: `The reviewed private qualification evidence does not name the ${name} drill` });
    }
  }
  const { taken } = Schema.decodeUnknownSync(Schema.Struct({ taken: Schema.Array(Schema.Unknown) }))(load(ledgerFile));
  let state = Os.initial;
  for (const input of taken) {
    const event = Os.parseEvent(input);
    if (event === undefined || !Os.enabled(state, event)) throw new UsageError({ message: "The reviewed OS enrollment ledger cannot be replayed" });
    if (qualification !== undefined && event.type === "enable") {
      throw new UsageError({ message: "The private qualification ledger must keep the updater disabled while the four drills are run" });
    }
    state = Os.step(state, event);
  }
  const baseline = imageRecord(releaseFile);
  const release = readReleaseIdentity(load(releaseFile));
  const channel = Schema.decodeUnknownSync(Schema.Struct({
    recovery: Schema.Struct({ knownGoodRelease: Schema.Struct({ buildFingerprint: Schema.String, otaSha256: reviewDigest, recordFile: Schema.String }) }),
    drills: Schema.Record(Schema.String, Schema.Literal("passed")),
  }))(load(join(root, CHANNEL)));
  const manifest = Schema.decodeUnknownSync(Schema.Struct({
    schema: Schema.Literal(1), product: Schema.String, device: Schema.String, url: Schema.String,
    buildFingerprint: Schema.String, buildTimestamp: Schema.Number, sizeBytes: Schema.Number, sha256: reviewDigest,
  }))(load(manifestFile));
  const knownGood = channel.recovery.knownGoodRelease;
  if (!publicProductionFingerprint(release.build.fingerprint) || knownGood.buildFingerprint !== release.build.fingerprint
    || knownGood.otaSha256 !== release.artifacts.ota.sha256 || knownGood.recordFile !== approval.knownGood.file
    || Object.keys(channel.drills).sort().join() !== Object.keys(Os.initial.drills).sort().join()) {
    throw new UsageError({ message: "The channel does not name the reviewed known-good production image with every drill passed" });
  }
  const asset = manifest.url.split("/").at(-1) ?? "";
  if (manifest.product !== Os.pinned.product || manifest.device !== Os.pinned.device || !osKept(manifest.url, asset)
    || !/^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.zip$/.test(asset) || !Number.isSafeInteger(manifest.sizeBytes) || manifest.sizeBytes <= 0 || manifest.sizeBytes > Os.maxOsBytes
    || !Number.isSafeInteger(manifest.buildTimestamp) || manifest.buildTimestamp <= 0 || !publicProductionFingerprint(manifest.buildFingerprint)) {
    throw new UsageError({ message: "The reviewed OS publication does not name a production OTA of Alpha's channel" });
  }
  if (qualification !== undefined) {
    if (!Os.qualifiedForPrivateQualification(state, baseline, manifest.buildTimestamp)) {
      throw new UsageError({ message: "The replayed private qualification does not show four disabled-device drills and an applied public release" });
    }
    const publishesBaseline = manifest.buildTimestamp === baseline.build;
    const appliedEvidence = qualification.publishedRelease;
    if (publishesBaseline && (release.build.fingerprint !== manifest.buildFingerprint || release.artifacts.ota.sha256 !== manifest.sha256)) {
      throw new UsageError({ message: "The public baseline publication differs from the retained known-good record" });
    }
    const publishedFile = appliedEvidence === undefined ? (publishesBaseline ? releaseFile : undefined) : reviewed(appliedEvidence);
    if (publishedFile === undefined) throw new UsageError({ message: "The newer public release needs a reviewed applied release record" });
    const published = readReleaseIdentity(load(publishedFile));
    const applied = imageRecord(publishedFile);
    if (published.build.fingerprint !== manifest.buildFingerprint || published.artifacts.ota.sha256 !== manifest.sha256
      || applied.build !== manifest.buildTimestamp || applied.product !== Os.pinned.product || applied.device !== Os.pinned.device
      || applied.certificate !== Os.pinned.certificate || applied.avb !== Os.pinned.avb || applied.wipe) {
      throw new UsageError({ message: "The applied release record differs from the reviewed public production publication" });
    }
  } else if (!Os.qualifiedForEnrollment(state, baseline, manifest.buildTimestamp)) {
    throw new UsageError({ message: "The replayed enrollment does not qualify the known-good image and the OTA applied during qualification" });
  }
  const sourceLock = Schema.decodeUnknownSync(Schema.Struct({ sourceLock: Schema.Struct({ sha256: reviewDigest }) }))(load(join(root, RELEASE)));
  if (sourceLock.sourceLock.sha256 !== approval.sourceLockSha256) throw new UsageError({ message: "The Pixel enrollment applies to a different source lock" });
  return {
    qualificationSha256: createHash("sha256").update(bytes).digest("hex"), productMakefileSha256: approval.productMakefileSha256,
    manifestFile, manifestUrl, certificateSha256: Os.pinned.certificate,
    publishRun: approval.publication.run, publishAttempt: approval.publication.attempt, publishCommit: approval.publication.commit,
  };
}

/** Replays the full reviewed fleet enrollment ledger and its evidence. */
export const reviewedPixelEnrollment = (root: string) => reviewedPixelRelease(root, "fleet");
/** Replays the disabled-device drills and their reviewed private qualification approval. */
export const reviewedPixelQualification = (root: string) => reviewedPixelRelease(root, "qualification");

const enrollmentCheck = (argv: readonly string[]) => attempt(() => {
  flags(argv, { valued: [] });
  return reviewedPixelEnrollment(app);
});

const qualificationCheck = (argv: readonly string[]) => attempt(() => {
  flags(argv, { valued: [] });
  return reviewedPixelQualification(app);
});

/** The OS event a command line names, read before the ledger is opened. */
function osEvent(argv: readonly string[]): Os.Event {
  const [name = "", ...rest] = argv;
  switch (name) {
    case "stage": return { type: "stage", profile: enrolledProfile() };
    case "enable": case "interrupt": case "resume": case "finish": return { type: name };
    case "start": return { type: "startApply" };
    case "retain-known-good": return { type: "retainKnownGood" };
    case "pass": {
      const gate = GATES[required(flags(rest, { valued: ["gate"] }), "gate")[0] ?? ""];
      if (gate === undefined) throw new UsageError({ message: `--gate takes ${Object.keys(GATES).join(", ")}` });
      return { type: "pass", gate };
    }
    case "check": {
      const [from = "", to = ""] = required(flags(rest, { valued: ["from", "to"] }), "from", "to");
      return { type: "check", base: imageRecord(from), goal: imageRecord(to) };
    }
    case "fallback": {
      const found = flags(rest, { valued: ["to", "image"] });
      const [to = ""] = required(found, "to");
      if (to !== "stock" && to !== "known-good") throw new UsageError({ message: "--to takes stock or known-good" });
      const image = found.values.image;
      if ((to === "stock") !== (image !== undefined)) throw new UsageError({ message: "--image names the stock factory image, and only for --to stock" });
      return { type: "fallback", toStock: to === "stock", image: image === undefined ? "" : sha256File(image) };
    }
    case "drill": {
      const found = flags(rest, { valued: ["drill"], switches: ["passed", "failed"] });
      const drill = DRILLS[required(found, "drill")[0] ?? ""];
      if (drill === undefined) throw new UsageError({ message: `--drill takes ${Object.keys(DRILLS).join(", ")}` });
      if (found.switches.has("passed") === found.switches.has("failed")) throw new UsageError({ message: "say --passed or --failed" });
      return { type: "recordDrill", drill, passed: found.switches.has("passed") };
    }
    default: throw new UsageError({ message: `os takes stage, pass, enable, check, start, interrupt, resume, finish, retain-known-good, fallback or drill, not ${name || "nothing"}` });
  }
}

/** The release owner's record of the image's updater, its gates, the updates applied by hand and the drills, each step held to the OS spec. */
const os = (argv: readonly string[]) => Effect.gen(function* () {
  const [flag, file, ...rest] = argv;
  if (flag !== "--ledger" || file === undefined) return yield* new UsageError({ message: "os needs --ledger FILE first" });
  const event = yield* attempt(() => osEvent(rest));
  return yield* attempt(() => ledger<Os.Os, Os.Event>(Os, file).take(event));
});

/** One app descriptor in `apps/app/android/suite/apps.json`. */
export interface SuiteAppEntry {
  readonly id: string;
  readonly view: string | null;
  readonly surface: "overlay" | "app";
  readonly applicationId: string;
  readonly label: string;
  readonly defaultRoles: readonly string[];
  readonly permissions: readonly string[];
  readonly allowedAgentRoutePrefixes: readonly string[];
  readonly allowedCloudRoutePrefixes: readonly string[];
  readonly allowedSecureStoreSlots: readonly string[];
  readonly assetsProfile: "core" | "thin" | "ocr";
  readonly imageOnly: boolean;
  readonly taskAffinity: string;
}

/** Parsed schema v1 multi-APK suite registry. */
export interface SuiteRegistry {
  readonly schemaVersion: 1;
  readonly corePackage: string;
  readonly ipcPermission: string;
  readonly apps: readonly SuiteAppEntry[];
}

/** Selection of optional AOSP platform modules wired into a suite stage. */
export interface SuiteModuleSelection {
  readonly launcher3: boolean;
  readonly controlBridge: boolean;
  readonly sandboxedPlay: boolean;
  readonly coreLauncher?: boolean;
  readonly notificationAssistant?: boolean;
  readonly themes?: boolean;
  readonly nativeUi?: boolean;
  readonly requireControlBridgeV2?: boolean;
}

interface SuiteModuleStatus {
  readonly enabled: boolean;
  readonly present: boolean;
  readonly makefile: string | null;
  readonly makefileSha256: string | null;
  readonly blueprint: string | null;
  readonly protocolVersion?: number | null;
  readonly v2Ready?: boolean;
  readonly patchManifest?: string | null;
  readonly patchFile?: string | null;
  readonly patchSha256?: string | null;
  readonly revision?: string | null;
  readonly overlayPackages?: readonly string[];
  readonly themePacks?: readonly string[];
  readonly nativeModules?: readonly string[];
}

interface SuiteModulesMap {
  readonly launcher3: SuiteModuleStatus;
  readonly controlBridge: SuiteModuleStatus;
  readonly sandboxedPlay: SuiteModuleStatus;
  readonly coreLauncher: SuiteModuleStatus;
  readonly notificationAssistant: SuiteModuleStatus;
  readonly themes: SuiteModuleStatus;
  readonly nativeUi: SuiteModuleStatus;
}

interface SuiteSourcePatch {
  readonly name: string;
  readonly project: string;
  readonly revision: string | null;
  readonly manifest: string | null;
  readonly patch: string;
  readonly patchSha256: string;
  readonly applyTool: string | null;
}

const isRecord = (value: unknown): value is Readonly<Record<string, unknown>> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

const isStringArray = (value: unknown): value is readonly string[] =>
  Array.isArray(value) && value.every((item) => typeof item === "string");

const walkFiles = (directory: string): string[] => {
  if (!existsSync(directory)) return [];
  const files: string[] = [];
  for (const entry of readdirSync(directory, { withFileTypes: true })) {
    const full = join(directory, entry.name);
    if (entry.isDirectory()) files.push(...walkFiles(full));
    else if (entry.isFile()) files.push(full);
  }
  return files;
};

/** Parses and validates `apps/app/android/suite/apps.json` into a typed registry. */
export function parseSuiteRegistry(raw: unknown): { readonly registry?: SuiteRegistry; readonly problems: readonly string[] } {
  const problems: string[] = [];
  if (!isRecord(raw)) return { problems: ["suite registry must be a JSON object"] };
  if (raw.schemaVersion !== 1) problems.push("suite registry schemaVersion must be 1");
  const corePackage = typeof raw.corePackage === "string" ? raw.corePackage : "";
  const ipcPermission = typeof raw.ipcPermission === "string" ? raw.ipcPermission : "";
  if (corePackage !== "ai.alphacompute.alphaphone") problems.push(`corePackage must be ai.alphacompute.alphaphone, got ${JSON.stringify(raw.corePackage)}`);
  if (ipcPermission !== "ai.alphacompute.permission.AGENT_IPC") problems.push(`ipcPermission must be ai.alphacompute.permission.AGENT_IPC, got ${JSON.stringify(raw.ipcPermission)}`);
  if (!Array.isArray(raw.apps) || raw.apps.length === 0) {
    problems.push("suite registry apps must be a non-empty array");
    return { problems };
  }
  const seenIds = new Set<string>();
  const seenPackages = new Set<string>();
  const parsedApps: SuiteAppEntry[] = [];
  for (const [index, candidate] of raw.apps.entries()) {
    if (!isRecord(candidate)) {
      problems.push(`apps[${index}] must be an object`);
      continue;
    }
    const id = typeof candidate.id === "string" ? candidate.id : "";
    const label = typeof candidate.label === "string" ? candidate.label : "";
    const applicationId = typeof candidate.applicationId === "string" ? candidate.applicationId : "";
    const taskAffinity = typeof candidate.taskAffinity === "string" ? candidate.taskAffinity : "";
    const surface = candidate.surface === "overlay" || candidate.surface === "app" ? candidate.surface : undefined;
    const assetsProfile = candidate.assetsProfile === "core" || candidate.assetsProfile === "thin" || candidate.assetsProfile === "ocr" ? candidate.assetsProfile : undefined;
    const view = candidate.view === null || typeof candidate.view === "string" ? candidate.view : undefined;
    const imageOnly = typeof candidate.imageOnly === "boolean" ? candidate.imageOnly : undefined;
    if (!/^[a-z][a-z0-9-]*$/.test(id)) problems.push(`apps[${index}].id is invalid: ${JSON.stringify(candidate.id)}`);
    else if (seenIds.has(id)) problems.push(`duplicate suite app id: ${id}`);
    else seenIds.add(id);
    if (!ANDROID_PACKAGE_ID.test(applicationId)) problems.push(`apps[${index}].applicationId is invalid: ${JSON.stringify(candidate.applicationId)}`);
    else if (seenPackages.has(applicationId)) problems.push(`duplicate applicationId: ${applicationId}`);
    else seenPackages.add(applicationId);
    if (label.trim() === "") problems.push(`apps[${index}].label must be non-empty`);
    if (surface === undefined) problems.push(`apps[${index}].surface must be overlay or app`);
    if (assetsProfile === undefined) problems.push(`apps[${index}].assetsProfile must be core, thin, or ocr`);
    if (view === undefined) problems.push(`apps[${index}].view must be a string or null`);
    else if (surface === "overlay" && view !== null) problems.push(`apps[${index}] overlay surface must have view: null`);
    else if (surface === "app" && (view === null || view.trim() === "")) problems.push(`apps[${index}] app surface must name a view`);
    if (imageOnly === undefined) problems.push(`apps[${index}].imageOnly must be boolean`);
    if (taskAffinity.trim() === "") problems.push(`apps[${index}].taskAffinity must be non-empty`);
    if (!isStringArray(candidate.defaultRoles)) problems.push(`apps[${index}].defaultRoles must be a string array`);
    if (!isStringArray(candidate.permissions)) problems.push(`apps[${index}].permissions must be a string array`);
    if (!isStringArray(candidate.allowedAgentRoutePrefixes)) problems.push(`apps[${index}].allowedAgentRoutePrefixes must be a string array`);
    if (!isStringArray(candidate.allowedCloudRoutePrefixes)) problems.push(`apps[${index}].allowedCloudRoutePrefixes must be a string array`);
    if (!isStringArray(candidate.allowedSecureStoreSlots)) problems.push(`apps[${index}].allowedSecureStoreSlots must be a string array`);
    if (surface !== undefined && assetsProfile !== undefined && view !== undefined && imageOnly !== undefined
      && isStringArray(candidate.defaultRoles) && isStringArray(candidate.permissions)
      && isStringArray(candidate.allowedAgentRoutePrefixes) && isStringArray(candidate.allowedCloudRoutePrefixes)
      && isStringArray(candidate.allowedSecureStoreSlots)) {
      parsedApps.push({
        id, view, surface, applicationId, label,
        defaultRoles: candidate.defaultRoles, permissions: candidate.permissions,
        allowedAgentRoutePrefixes: candidate.allowedAgentRoutePrefixes,
        allowedCloudRoutePrefixes: candidate.allowedCloudRoutePrefixes,
        allowedSecureStoreSlots: candidate.allowedSecureStoreSlots,
        assetsProfile, imageOnly, taskAffinity,
      });
    }
  }
  const coreEntry = parsedApps.find((entry) => entry.id === "core");
  if (coreEntry === undefined) problems.push("suite registry must include a core entry");
  else if (coreEntry.applicationId !== corePackage) problems.push(`core entry applicationId ${coreEntry.applicationId} does not match corePackage ${corePackage}`);
  if (problems.length > 0) return { problems };
  return { registry: { schemaVersion: 1, corePackage, ipcPermission, apps: parsedApps }, problems };
}

function signerBytesInSource(source: string, expectedHex: string): boolean {
  const bytes = [...source.matchAll(/\(byte\)\s*0x([0-9a-fA-F]{2})/g)].map((match) => (match[1] ?? "").toLowerCase());
  return bytes.length === 32 && bytes.join("") === expectedHex.toLowerCase();
}

function checkModuleFiles(
  label: string,
  requiredFiles: readonly string[],
  enabled: boolean,
  root: string = app,
): { readonly present: boolean; readonly problems: string[] } {
  const missing = requiredFiles.filter((relative) => !existsSync(join(root, relative)));
  return {
    present: missing.length === 0,
    problems: enabled ? missing.map((relative) => `${label} missing ${relative}`) : [],
  };
}

function collectForbiddenBinaries(directory: string, label: string): string[] {
  const problems: string[] = [];
  for (const file of walkFiles(directory)) {
    const lower = file.toLowerCase();
    if ([...FORBIDDEN_BINARY_EXTENSIONS].some((suffix) => lower.endsWith(suffix))) {
      problems.push(`${label} must not contain binary artifact ${file}`);
    }
  }
  return problems;
}

function parseOverlayManifestPackages(directory: string): readonly string[] {
  const packages = new Set<string>();
  for (const file of walkFiles(directory)) {
    if (!file.endsWith(".xml")) continue;
    const content = readFileSync(file, "utf8");
    if (!content.includes("<overlay")) continue;
    const match = /\bpackage="([^"]+)"/.exec(content);
    if (match?.[1]) packages.add(match[1]);
  }
  return [...packages].sort();
}

function parseBlueprintModuleNames(directory: string, moduleType: string): readonly string[] {
  const names = new Set<string>();
  const blockPattern = new RegExp(`${moduleType}\\s*\\{([\\s\\S]*?)\\}`, "g");
  for (const file of walkFiles(directory)) {
    if (basename(file) !== "Android.bp") continue;
    const content = readFileSync(file, "utf8");
    for (const block of content.matchAll(blockPattern)) {
      const nameMatch = /\bname\s*:\s*"([^"]+)"/.exec(block[1] ?? "");
      if (nameMatch?.[1]) names.add(nameMatch[1]);
    }
  }
  return [...names].sort();
}

function validateControlBridgeModule(
  enabled: boolean,
  signerHex: string,
  requireV2: boolean,
  root: string = app,
): { readonly status: SuiteModuleStatus; readonly problems: readonly string[] } {
  const makefile = `${SUITE_CONTROL_BRIDGE_DIR}/control-bridge.mk`;
  const blueprint = `${SUITE_CONTROL_BRIDGE_DIR}/Android.bp`;
  const aidlPath = `${SUITE_CONTROL_BRIDGE_DIR}/aidl/ai/alphacompute/control/IAlphaControlBridge.aidl`;
  const servicePath = `${SUITE_CONTROL_BRIDGE_DIR}/src/ai/alphacompute/control/AlphaControlBridgeService.java`;
  const requiredFiles = [
    blueprint,
    makefile,
    `${SUITE_CONTROL_BRIDGE_DIR}/AndroidManifest.xml`,
    `${SUITE_CONTROL_BRIDGE_DIR}/privapp-permissions-alpha-control.xml`,
    aidlPath,
    servicePath,
    `${SUITE_CONTROL_BRIDGE_DIR}/sepolicy/alpha_control_bridge.te`,
    `${SUITE_CONTROL_BRIDGE_DIR}/sepolicy/seapp_contexts`,
  ];
  const { present, problems } = checkModuleFiles("control-bridge", requiredFiles, enabled, root);
  let protocolVersion: number | null = null;
  let v2Ready = false;
  if (present) {
    const aidl = readFileSync(join(root, aidlPath), "utf8");
    const service = readFileSync(join(root, servicePath), "utf8");
    const versionMatch = /\bPROTOCOL_VERSION\s*=\s*(\d+)\b/.exec(service);
    protocolVersion = versionMatch?.[1] !== undefined ? Number(versionMatch[1]) : null;
    const missingV1Aidl = CONTROL_BRIDGE_V1_METHODS.filter((method) => !new RegExp(`\\b${method}\\s*\\(`).test(aidl));
    const presentV2Aidl = CONTROL_BRIDGE_V2_METHODS.filter((method) => new RegExp(`\\b${method}\\s*\\(`).test(aidl));
    const missingV2Aidl = CONTROL_BRIDGE_V2_METHODS.filter((method) => !presentV2Aidl.includes(method));
    const missingV2Service = CONTROL_BRIDGE_V2_METHODS.filter((method) => !new RegExp(`\\b${method}\\s*\\(`).test(service));
    v2Ready = protocolVersion !== null && protocolVersion >= 2 && missingV2Aidl.length === 0 && missingV2Service.length === 0;
    if (enabled) {
      const manifest = readFileSync(join(root, `${SUITE_CONTROL_BRIDGE_DIR}/AndroidManifest.xml`), "utf8");
      if (manifest.includes("android.permission.INTERNET")) problems.push("control-bridge manifest must not request INTERNET");
      if (manifest.includes("android:sharedUserId")) problems.push("control-bridge manifest must not declare android:sharedUserId");
      const sepolicy = readFileSync(join(root, `${SUITE_CONTROL_BRIDGE_DIR}/sepolicy/alpha_control_bridge.te`), "utf8");
      const deniesNetworkSockets = sepolicy.includes("neverallow alpha_control_bridge")
        && sepolicy.includes("tcp_socket")
        && sepolicy.includes("udp_socket")
        && !sepolicy.includes("net_domain(");
      if (!deniesNetworkSockets) {
        problems.push("control-bridge sepolicy must deny network sockets via neverallow");
      }
      if (!service.includes("CAPTURE_SECURE_LAYERS = false") || /CAPTURE_SECURE_LAYERS\s*=\s*true/.test(service)) {
        problems.push("control-bridge must hardcode CAPTURE_SECURE_LAYERS = false");
      }
      if (!signerBytesInSource(service, signerHex)) problems.push("control-bridge ALPHA_SIGNER_SHA256 does not match release-signer.json");
      if (missingV1Aidl.length > 0) problems.push(`control-bridge AIDL missing v1 methods: ${missingV1Aidl.join(", ")}`);
      const enforceV2 = requireV2 || (protocolVersion !== null && protocolVersion >= 2) || presentV2Aidl.length > 0;
      if (enforceV2) {
        if (protocolVersion === null || protocolVersion < 2) problems.push("control-bridge PROTOCOL_VERSION must be >= 2 for v2 AIDL");
        if (missingV2Aidl.length > 0) problems.push(`control-bridge v2 AIDL missing methods: ${missingV2Aidl.join(", ")}`);
        if (missingV2Service.length > 0) problems.push(`control-bridge service missing v2 implementations: ${missingV2Service.join(", ")}`);
      }
    }
  }
  return {
    status: {
      enabled,
      present,
      makefile: present ? makefile : null,
      makefileSha256: present ? sha256File(join(root, makefile)) : null,
      blueprint: present ? blueprint : null,
      protocolVersion,
      v2Ready,
    },
    problems,
  };
}

function validateSandboxedPlayModule(enabled: boolean, root: string = app): { readonly status: SuiteModuleStatus; readonly problems: readonly string[] } {
  const makefile = `${SUITE_SANDBOXED_PLAY_DIR}/sandboxed-play.mk`;
  const blueprint = `${SUITE_SANDBOXED_PLAY_DIR}/Android.bp`;
  const pinFile = `${SUITE_SANDBOXED_PLAY_DIR}/gmscompat-pin.json`;
  const requiredFiles = [
    blueprint,
    makefile,
    `${SUITE_SANDBOXED_PLAY_DIR}/privapp-permissions-alpha-play.xml`,
    pinFile,
    `${SUITE_SANDBOXED_PLAY_DIR}/manifests/AlphaWebViewConfigOverlay.xml`,
    `${SUITE_SANDBOXED_PLAY_DIR}/overlay/frameworks/base/core/res/res/xml/config_webview_packages.xml`,
    `${SUITE_SANDBOXED_PLAY_DIR}/installer/AndroidManifest.xml`,
    `${SUITE_SANDBOXED_PLAY_DIR}/installer/src/ai/alphacompute/playinstaller/PlayPackageVerifier.java`,
    `${SUITE_SANDBOXED_PLAY_DIR}/installer/src/ai/alphacompute/playinstaller/AlphaPlayInstallerService.java`,
  ];
  const { present, problems } = checkModuleFiles("sandboxed-play", requiredFiles, enabled, root);
  if (enabled) {
    problems.push(...collectForbiddenBinaries(join(root, SUITE_SANDBOXED_PLAY_DIR), "sandboxed-play"));
    if (present) {
      const privapp = readFileSync(join(root, `${SUITE_SANDBOXED_PLAY_DIR}/privapp-permissions-alpha-play.xml`), "utf8");
      if (privapp.includes("com.google.android") || privapp.includes("com.android.vending")) {
        problems.push("sandboxed-play privapp-permissions must never grant privileges to Google packages");
      }
      for (const match of privapp.matchAll(/<privapp-permissions\s+[^>]*package="([^"]+)"/g)) {
        if (match[1] !== "ai.alphacompute.playinstaller") {
          problems.push(`sandboxed-play privapp-permissions must only target ai.alphacompute.playinstaller, got ${match[1]}`);
        }
      }
      const pinRaw = JSON.parse(readFileSync(join(root, pinFile), "utf8")) as unknown;
      if (placeholders(pinRaw) > 0) problems.push("gmscompat-pin.json contains placeholder values");
      if (!isRecord(pinRaw) || pinRaw.schemaVersion !== 1 || pinRaw.failClosed !== true || pinRaw.proprietaryBinariesInRepo !== false) {
        problems.push("gmscompat-pin.json must declare schemaVersion 1, failClosed true, proprietaryBinariesInRepo false");
      } else if (!isRecord(pinRaw.repositories)) {
        problems.push("gmscompat-pin.json must declare repositories");
      } else {
        for (const key of ["GmsCompat", "GmsCompatConfig", "frameworksBaseGmsCompat"]) {
          const entry = pinRaw.repositories[key];
          if (!isRecord(entry) || typeof entry.commit !== "string" || !HEX_40.test(entry.commit) || !Array.isArray(entry.verifiedFiles) || entry.verifiedFiles.length === 0) {
            problems.push(`gmscompat-pin.json repository ${key} must pin a 40-char commit and verifiedFiles`);
            continue;
          }
          for (const verified of entry.verifiedFiles) {
            if (!isRecord(verified) || typeof verified.sha256 !== "string" || !HEX_64.test(verified.sha256)) {
              problems.push(`gmscompat-pin.json repository ${key} has invalid verifiedFiles sha256`);
            }
          }
        }
      }
    }
  }
  return {
    status: {
      enabled,
      present,
      makefile: present ? makefile : null,
      makefileSha256: present ? sha256File(join(root, makefile)) : null,
      blueprint: present ? blueprint : null,
    },
    problems,
  };
}

function validateLauncher3Module(enabled: boolean, root: string = app): { readonly status: SuiteModuleStatus; readonly problems: readonly string[] } {
  const blueprint = `${SUITE_LAUNCHER3_DIR}/Android.bp`;
  const makefile = `${SUITE_LAUNCHER3_DIR}/launcher3.mk`;
  const hasBlueprint = existsSync(join(root, blueprint));
  const hasMakefile = existsSync(join(root, makefile));
  const problems: string[] = [];
  if (enabled && !hasBlueprint) problems.push(`launcher3 missing ${blueprint}`);
  return {
    status: {
      enabled,
      present: hasBlueprint,
      makefile: hasMakefile ? makefile : null,
      makefileSha256: hasMakefile ? sha256File(join(root, makefile)) : null,
      blueprint: hasBlueprint ? blueprint : null,
    },
    problems,
  };
}

function validateCoreLauncherModule(enabled: boolean, root: string = app): { readonly status: SuiteModuleStatus; readonly problems: readonly string[] } {
  const manifestPath = `${SUITE_CORE_LAUNCHER_DIR}/manifest.json`;
  const inputsPath = `${SUITE_CORE_LAUNCHER_DIR}/SOURCE-INPUTS.json`;
  const patchPath = `${SUITE_CORE_LAUNCHER_DIR}/alpha-core-launcher.patch`;
  const requiredFiles = [
    manifestPath,
    inputsPath,
    patchPath,
    `${SUITE_CORE_LAUNCHER_DIR}/AlphaCoreLauncherPolicy.java`,
    `${SUITE_CORE_LAUNCHER_DIR}/AlphaQsDefaultsPolicy.java`,
    `${SUITE_CORE_LAUNCHER_DIR}/AlphaSharedStoragePolicy.java`,
    SUITE_CORE_LAUNCHER_APPLY_SCRIPT,
  ];
  const { present, problems } = checkModuleFiles("core-launcher", requiredFiles, enabled, root);
  let patchSha256: string | null = null;
  let revision: string | null = null;
  if (present) {
    patchSha256 = sha256File(join(root, patchPath));
    const manifestRaw = JSON.parse(readFileSync(join(root, manifestPath), "utf8")) as unknown;
    const inputsRaw = JSON.parse(readFileSync(join(root, inputsPath), "utf8")) as unknown;
    if (isRecord(manifestRaw) && typeof manifestRaw.revision === "string") revision = manifestRaw.revision;
    if (enabled) {
      if (!isRecord(manifestRaw) || manifestRaw.schema !== 1 || manifestRaw.project !== "frameworks/base"
        || typeof manifestRaw.revision !== "string" || !HEX_40.test(manifestRaw.revision)
        || manifestRaw.targetAppId !== "ai.alphacompute.alphaphone"
        || manifestRaw.patch !== "alpha-core-launcher.patch"
        || typeof manifestRaw.patchSha256 !== "string" || !HEX_64.test(manifestRaw.patchSha256)
        || !Array.isArray(manifestRaw.files) || manifestRaw.files.length === 0) {
        problems.push("core-launcher manifest.json has invalid schema, project, revision, targetAppId, or files");
      } else {
        if (manifestRaw.patchSha256 !== patchSha256) {
          problems.push("core-launcher alpha-core-launcher.patch SHA-256 differs from manifest.json");
        }
        if (!isRecord(inputsRaw) || inputsRaw.project !== manifestRaw.project || inputsRaw.revision !== manifestRaw.revision) {
          problems.push("core-launcher SOURCE-INPUTS.json project or revision differs from manifest.json");
        }
        const expectedHeaders: string[] = [];
        for (const entry of manifestRaw.files) {
          if (!isRecord(entry) || typeof entry.path !== "string" || typeof entry.afterSha256 !== "string" || !HEX_64.test(entry.afterSha256)) {
            problems.push("core-launcher manifest.json contains malformed file entry");
            continue;
          }
          expectedHeaders.push(entry.beforeSha256 === null ? "--- /dev/null" : `--- a/${entry.path}`, `+++ b/${entry.path}`);
          if (entry.new === true) {
            const bundled = join(root, SUITE_CORE_LAUNCHER_DIR, basename(entry.path));
            if (!existsSync(bundled) || sha256File(bundled) !== entry.afterSha256) {
              problems.push(`core-launcher bundled source ${basename(entry.path)} differs from manifest afterSha256`);
            }
          }
        }
        const actualHeaders = readFileSync(join(root, patchPath), "utf8")
          .split(/\r?\n/)
          .filter((line) => line.startsWith("--- ") || line.startsWith("+++ "));
        if (actualHeaders.join("\n") !== expectedHeaders.join("\n")) {
          problems.push("core-launcher patch diff headers do not match manifest.json file scope");
        }
      }
    }
  }
  return {
    status: {
      enabled,
      present,
      makefile: null,
      makefileSha256: null,
      blueprint: null,
      patchManifest: present ? manifestPath : null,
      patchFile: present ? patchPath : null,
      patchSha256,
      revision,
    },
    problems,
  };
}

function validateNotificationAssistantModule(enabled: boolean, root: string = app): { readonly status: SuiteModuleStatus; readonly problems: readonly string[] } {
  const dir = join(root, SUITE_NOTIFICATION_ASSISTANT_DIR);
  const blueprint = `${SUITE_NOTIFICATION_ASSISTANT_DIR}/Android.bp`;
  const makefile = `${SUITE_NOTIFICATION_ASSISTANT_DIR}/notification-assistant.mk`;
  const manifestPath = `${SUITE_NOTIFICATION_ASSISTANT_DIR}/AndroidManifest.xml`;
  const privappPath = `${SUITE_NOTIFICATION_ASSISTANT_DIR}/privapp-permissions-alpha-notification-assistant.xml`;
  const sepolicyPath = `${SUITE_NOTIFICATION_ASSISTANT_DIR}/sepolicy/alpha_notification_assistant.te`;
  const readmePath = `${SUITE_NOTIFICATION_ASSISTANT_DIR}/README.md`;
  const requiredFiles = [blueprint, manifestPath, privappPath, sepolicyPath, readmePath];
  const { present: basePresent, problems } = checkModuleFiles("notification-assistant", requiredFiles, enabled, root);
  const allFiles = walkFiles(dir);
  const serviceFiles = allFiles.filter((file) => basename(file) === "AlphaNotificationAssistantService.java");
  const hasService = serviceFiles.length > 0;
  if (enabled && !hasService) {
    problems.push(`notification-assistant missing ${SUITE_NOTIFICATION_ASSISTANT_DIR}/.../AlphaNotificationAssistantService.java`);
  }
  const present = basePresent && hasService;
  const hasMakefile = existsSync(join(root, makefile));
  const overlayPackages = present ? parseOverlayManifestPackages(dir) : [];
  if (enabled) {
    problems.push(...collectForbiddenBinaries(dir, "notification-assistant"));
    if (present) {
      const manifest = readFileSync(join(root, manifestPath), "utf8");
      if (manifest.includes("android:sharedUserId")) {
        problems.push("notification-assistant manifest must not declare android:sharedUserId");
      }
      if (!manifest.includes("android.permission.BIND_NOTIFICATION_ASSISTANT_SERVICE")
        || !manifest.includes("android.service.notification.NotificationAssistantService")) {
        problems.push("notification-assistant manifest must declare NotificationAssistantService protected by BIND_NOTIFICATION_ASSISTANT_SERVICE");
      }
      for (const forbidden of FORBIDDEN_NAS_PERMISSIONS) {
        if (manifest.includes(forbidden)) problems.push(`notification-assistant manifest must not request ${forbidden}`);
      }
      const privapp = readFileSync(join(root, privappPath), "utf8");
      if (privapp.includes("com.google.android") || privapp.includes("com.android.vending")) {
        problems.push("notification-assistant privapp-permissions must never grant privileges to Google packages");
      }
      for (const forbidden of FORBIDDEN_NAS_PERMISSIONS) {
        if (privapp.includes(forbidden)) problems.push(`notification-assistant privapp-permissions must not grant ${forbidden}`);
      }
      const sepolicy = readFileSync(join(root, sepolicyPath), "utf8");
      const deniesNasSockets = sepolicy.includes("neverallow alpha_notification_assistant")
        && sepolicy.includes("tcp_socket")
        && sepolicy.includes("udp_socket")
        && !sepolicy.includes("net_domain(");
      if (!deniesNasSockets) {
        problems.push("notification-assistant sepolicy must deny network sockets via neverallow without net_domain");
      }
      const xmlSources = allFiles.filter((file) => file.endsWith(".xml")).map((file) => readFileSync(file, "utf8"));
      const hasNasOverlayConfig = xmlSources.some(
        (xml) => xml.includes("config_defaultAssistantAccessComponent") && xml.includes("config_systemNotificationIntelligence"),
      );
      if (!hasNasOverlayConfig) {
        problems.push("notification-assistant must configure config_defaultAssistantAccessComponent and config_systemNotificationIntelligence overlay");
      }
      const codeSources = allFiles.filter((file) => /\.(?:java|kt)$/.test(file)).map((file) => readFileSync(file, "utf8"));
      const hasCodePrivacyGuard = codeSources.some((src) => /NotificationPrivacyFilter|redact|otp|2fa|sensitive/i.test(src));
      const readme = readFileSync(join(root, readmePath), "utf8");
      const hasPrivacyDocs = /privacy|redact|otp|2fa|sensitive/i.test(readme);
      if (!hasCodePrivacyGuard || !hasPrivacyDocs) {
        problems.push("notification-assistant must include fail-closed privacy redaction policy in service code and README");
      }
    }
  }
  return {
    status: {
      enabled,
      present,
      makefile: hasMakefile ? makefile : null,
      makefileSha256: hasMakefile ? sha256File(join(root, makefile)) : null,
      blueprint: existsSync(join(root, blueprint)) ? blueprint : null,
      overlayPackages,
    },
    problems,
  };
}

function validateThemesModule(enabled: boolean, root: string = app): { readonly status: SuiteModuleStatus; readonly problems: readonly string[] } {
  const dir = join(root, SUITE_THEMES_DIR);
  const blueprint = `${SUITE_THEMES_DIR}/Android.bp`;
  const makefile = `${SUITE_THEMES_DIR}/themes.mk`;
  const hasBlueprint = existsSync(join(root, blueprint));
  const hasMakefile = existsSync(join(root, makefile));
  const problems: string[] = [];
  if (enabled && !hasBlueprint) problems.push(`themes missing ${blueprint}`);
  const allFiles = walkFiles(dir);
  const overlayPackages = hasBlueprint ? parseOverlayManifestPackages(dir) : [];
  const discoveredSlugs: string[] = [];
  if (hasBlueprint) {
    const normalizedCorpus = [
      ...allFiles.map((file) => file.toLowerCase()),
      ...overlayPackages.map((pkg) => pkg.toLowerCase()),
      readFileSync(join(root, blueprint), "utf8").toLowerCase(),
    ].join("\n");
    for (const slug of CURATED_THEME_SLUGS) {
      const underscore = slug.replaceAll("-", "_");
      const compact = slug.replaceAll("-", "");
      if (normalizedCorpus.includes(slug) || normalizedCorpus.includes(underscore) || normalizedCorpus.includes(compact)) {
        discoveredSlugs.push(slug);
      }
    }
  }
  if (enabled) {
    problems.push(...collectForbiddenBinaries(dir, "themes"));
    if (hasBlueprint) {
      if (overlayPackages.length === 0) {
        problems.push("themes must contain generated RRO overlay manifests");
      }
      let colorXmlCount = 0;
      for (const file of allFiles) {
        if (file.endsWith(".xml")) {
          const xml = readFileSync(file, "utf8");
          if (xml.includes("android:sharedUserId")) problems.push(`themes manifest must not declare android:sharedUserId: ${file}`);
          if (/oklch\(/i.test(xml)) problems.push(`themes XML must contain compiled hex colors, not raw oklch(): ${file}`);
          if (xml.includes("<overlay")) {
            if (!xml.includes("android:targetPackage=")) problems.push(`themes RRO manifest missing android:targetPackage: ${file}`);
            if (!xml.includes('android:hasCode="false"')) problems.push(`themes RRO manifest must set android:hasCode="false": ${file}`);
          }
          if (basename(file) === "colors.xml") {
            colorXmlCount += 1;
            if (!/#[0-9a-fA-F]{6}(?:[0-9a-fA-F]{2})?/.test(xml)) {
              problems.push(`themes colors.xml contains no hex colors: ${file}`);
            }
          }
        } else if (file.endsWith(".json")) {
          const parsed = JSON.parse(readFileSync(file, "utf8")) as unknown;
          if (placeholders(parsed) > 0) problems.push(`themes metadata contains placeholder values: ${file}`);
        }
      }
      if (colorXmlCount === 0) {
        problems.push("themes must contain generated res/values/colors.xml resources");
      }
      const missingThemes = CURATED_THEME_SLUGS.filter((slug) => !discoveredSlugs.includes(slug));
      if (missingThemes.length > 0) {
        problems.push(`themes missing curated OKLCH theme packs: ${missingThemes.join(", ")}`);
      }
    }
  }
  return {
    status: {
      enabled,
      present: hasBlueprint && overlayPackages.length > 0,
      makefile: hasMakefile ? makefile : null,
      makefileSha256: hasMakefile ? sha256File(join(root, makefile)) : null,
      blueprint: hasBlueprint ? blueprint : null,
      overlayPackages,
      themePacks: discoveredSlugs,
    },
    problems,
  };
}

function validateNativeSuiteModule(enabled: boolean, root: string = app): { readonly status: SuiteModuleStatus; readonly problems: readonly string[] } {
  const dir = join(root, SUITE_NATIVE_SUITE_DIR);
  const blueprint = `${SUITE_NATIVE_SUITE_DIR}/Android.bp`;
  const makefile = `${SUITE_NATIVE_SUITE_DIR}/native-suite.mk`;
  const privappPath = `${SUITE_NATIVE_SUITE_DIR}/privapp-permissions-alpha-native-suite.xml`;
  const readmePath = `${SUITE_NATIVE_SUITE_DIR}/README.md`;
  const planTestPath = `${SUITE_NATIVE_SUITE_DIR}/test_native_suite_plan.py`;
  const requiredFiles = [blueprint, makefile, privappPath, readmePath, planTestPath];
  const { present, problems } = checkModuleFiles("native-suite", requiredFiles, enabled, root);
  const nativeModules = existsSync(join(root, blueprint))
    ? parseBlueprintModuleNames(dir, "android_app_import")
    : [];
  if (enabled) {
    problems.push(...collectForbiddenBinaries(dir, "native-suite"));
    if (present) {
      const missingModules = NATIVE_UI_MODULES.filter((name) => !nativeModules.includes(name));
      if (missingModules.length > 0) {
        problems.push(`native-suite Android.bp missing android_app_import modules: ${missingModules.join(", ")}`);
      }
      const mk = readFileSync(join(root, makefile), "utf8");
      const missingMkModules = NATIVE_UI_MODULES.filter((name) => !mk.includes(name));
      if (missingMkModules.length > 0) {
        problems.push(`native-suite native-suite.mk missing PRODUCT_PACKAGES entries: ${missingMkModules.join(", ")}`);
      }
      const privapp = readFileSync(join(root, privappPath), "utf8");
      if (privapp.includes("com.google.android") || privapp.includes("com.android.vending")) {
        problems.push("native-suite privapp-permissions must never grant privileges to Google packages");
      }
      if (privapp.includes("android:sharedUserId")) {
        problems.push("native-suite privapp-permissions must not declare android:sharedUserId");
      }
      for (const forbidden of FORBIDDEN_NATIVE_PRIVAPP_PERMISSIONS) {
        if (privapp.includes(forbidden)) {
          problems.push(`native-suite privapp-permissions must not grant ${forbidden}`);
        }
      }
    }
  }
  return {
    status: {
      enabled,
      present,
      makefile: present ? makefile : null,
      makefileSha256: present ? sha256File(join(root, makefile)) : null,
      blueprint: present ? blueprint : null,
      nativeModules,
    },
    problems,
  };
}

/** Resolves the modular AOSP suite selection from CLI switches. */
export function suiteModuleSelection(switches: ReadonlySet<string>, root: string = app): SuiteModuleSelection {
  if (switches.has("full-alpha-next")) {
    return {
      launcher3: true,
      controlBridge: true,
      sandboxedPlay: true,
      coreLauncher: true,
      notificationAssistant: true,
      themes: true,
      requireControlBridgeV2: true,
      ...(switches.has("with-native-ui") ? { nativeUi: true } : {}),
    };
  }
  const explicit = switches.has("with-launcher3")
    || switches.has("with-control-bridge")
    || switches.has("with-sandboxed-play")
    || switches.has("with-core-launcher")
    || switches.has("with-notification-assistant")
    || switches.has("with-themes")
    || switches.has("with-native-ui");
  if (explicit) {
    return {
      launcher3: switches.has("with-launcher3"),
      controlBridge: switches.has("with-control-bridge"),
      sandboxedPlay: switches.has("with-sandboxed-play"),
      coreLauncher: switches.has("with-core-launcher"),
      notificationAssistant: switches.has("with-notification-assistant"),
      themes: switches.has("with-themes"),
      ...(switches.has("with-native-ui") ? { nativeUi: true } : {}),
    };
  }
  return {
    launcher3: existsSync(join(root, `${SUITE_LAUNCHER3_DIR}/Android.bp`)),
    controlBridge: true,
    sandboxedPlay: true,
    coreLauncher: existsSync(join(root, `${SUITE_CORE_LAUNCHER_DIR}/manifest.json`)),
    notificationAssistant: existsSync(join(root, `${SUITE_NOTIFICATION_ASSISTANT_DIR}/Android.bp`)),
    themes: existsSync(join(root, `${SUITE_THEMES_DIR}/Android.bp`)),
  };
}

function suiteModuleName(entry: SuiteAppEntry, nativeUiEnabled: boolean = false): string {
  if (entry.id === "core") return nativeUiEnabled ? "AlphaCoreRuntime" : "AlphaPhone";
  const camel = entry.id
    .split("-")
    .map((part) => (part.length > 0 ? `${part[0]?.toUpperCase() ?? ""}${part.slice(1)}` : ""))
    .join("");
  return `Alpha${camel}App`;
}

function suiteAppIsPrivileged(entry: SuiteAppEntry): boolean {
  return entry.id === "core" || entry.permissions.some((permission) => PRIVILEGED_SUITE_PERMISSIONS.has(permission));
}

function privilegedPermissionsForSuiteApp(entry: SuiteAppEntry): readonly string[] {
  if (entry.id === "core") {
    return [
      ...new Set([
        ...alphaPrivileged,
        "android.permission.WRITE_SECURE_SETTINGS",
        "android.permission.SCHEDULE_EXACT_ALARM",
        "android.permission.CHANGE_OVERLAY_PACKAGES",
      ]),
    ];
  }
  return entry.permissions.filter((permission) => PRIVILEGED_SUITE_PERMISSIONS.has(permission));
}

interface ExtractedNativeLibrary {
  readonly name: string;
  readonly data: Buffer;
  readonly sha256: string;
}

interface StagedNativeLibrary {
  readonly appId: string;
  readonly moduleName: string;
  readonly nativeModuleName: string;
  readonly name: string;
  readonly src: string;
  readonly relativeInstallPath: string;
  readonly installPath: string;
  readonly mode: "0755" | "0644";
  readonly privileged: boolean;
  readonly sha256: string;
}

/** Extracts all stored ELF64 `lib/<abi>/*.so` entries from an APK, verifying CRC-32 and target ELF architecture. */
function extractStoredNativeLibraries(apkFile: string, abi: "x86_64" | "arm64-v8a"): readonly ExtractedNativeLibrary[] {
  const bytes = readFileSync(apkFile);
  const machine = NATIVE_ELF_MACHINE[abi];
  const fail = (reason: string): never => {
    throw new StageRefused({ problems: [`${apkFile}: ${reason}`], message: `Refusing suite stage: ${apkFile}: ${reason}` });
  };
  let eocd = -1;
  for (let at = bytes.length - 22; at >= Math.max(0, bytes.length - 22 - 0xffff); at--) {
    if (bytes.readUInt32LE(at) === 0x06054b50) {
      eocd = at;
      break;
    }
  }
  if (eocd < 0) fail("missing ZIP end-of-central-directory record");
  const count = bytes.readUInt16LE(eocd + 10);
  const size = bytes.readUInt32LE(eocd + 12);
  const offset = bytes.readUInt32LE(eocd + 16);
  if (count === 0xffff || size === 0xffffffff || offset === 0xffffffff) fail("ZIP64 APKs are not supported");
  if (offset + size > eocd) fail("ZIP central directory extends past EOCD");
  const prefix = `lib/${abi}/`;
  const seen = new Set<string>();
  const libraries: ExtractedNativeLibrary[] = [];
  let at = offset;
  for (let index = 0; index < count; index++) {
    if (at + 46 > offset + size || bytes.readUInt32LE(at) !== 0x02014b50) fail("malformed ZIP central directory");
    const flags = bytes.readUInt16LE(at + 8);
    const method = bytes.readUInt16LE(at + 10);
    const expectedCrc = bytes.readUInt32LE(at + 16);
    const compressed = bytes.readUInt32LE(at + 20);
    const uncompressed = bytes.readUInt32LE(at + 24);
    const nameLength = bytes.readUInt16LE(at + 28);
    const extraLength = bytes.readUInt16LE(at + 30);
    const commentLength = bytes.readUInt16LE(at + 32);
    const local = bytes.readUInt32LE(at + 42);
    const entryName = bytes.subarray(at + 46, at + 46 + nameLength).toString("utf8");
    at += 46 + nameLength + extraLength + commentLength;
    if (seen.has(entryName)) fail(`duplicate ZIP entry ${entryName}`);
    seen.add(entryName);
    if (!entryName.startsWith(prefix) || entryName.endsWith("/")) continue;
    const fileName = entryName.slice(prefix.length);
    if (!JNI_LIBRARY_NAME.test(fileName)) fail(`unexpected native library path ${entryName}`);
    if ((flags & 0x1) !== 0) fail(`${entryName} is encrypted`);
    if (method !== 0 || compressed !== uncompressed) fail(`${entryName} must be stored uncompressed`);
    if (uncompressed < 64 || uncompressed > 1024 ** 3) fail(`${entryName} has an invalid size`);
    if (local + 30 > bytes.length || bytes.readUInt32LE(local) !== 0x04034b50) fail(`${entryName} is missing its local header`);
    const start = local + 30 + bytes.readUInt16LE(local + 26) + bytes.readUInt16LE(local + 28);
    if (start + compressed > offset) fail(`${entryName} is truncated`);
    const data = bytes.subarray(start, start + compressed);
    if (crc32(data) !== expectedCrc) fail(`${entryName} failed CRC-32 verification`);
    if (data.readUInt32BE(0) !== 0x7f454c46 || data[4] !== 2 || data[5] !== 1 || data.readUInt16LE(18) !== machine) {
      fail(`${entryName} is not a little-endian ELF64 ${abi} library`);
    }
    libraries.push({
      name: fileName,
      data,
      sha256: createHash("sha256").update(data).digest("hex"),
    });
  }
  return libraries.sort((left, right) => (left.name < right.name ? -1 : left.name > right.name ? 1 : 0));
}

function renderSuiteConfigFs(
  target: Target,
  stagedLibraries: readonly StagedNativeLibrary[],
  nativeUiEnabled: boolean = false,
): string {
  if (stagedLibraries.length === 0) {
    const arch = NATIVE_ARCH[target];
    const coreModule = nativeUiEnabled ? "AlphaCoreRuntime" : "AlphaPhone";
    return [
      `[product/priv-app/${coreModule}/lib/${arch}/libeliza_node.so]`,
      "mode: 0755",
      "user: AID_ROOT",
      "group: AID_ROOT",
      "caps: 0",
      "",
    ].join("\n");
  }
  return `${stagedLibraries
    .map((library) => [
      `[${library.installPath}]`,
      `mode: ${library.mode}`,
      "user: AID_ROOT",
      "group: AID_ROOT",
      "caps: 0",
    ].join("\n"))
    .join("\n\n")}\n`;
}

function writeSuitePermissionsAndPreferredHome(outputDir: string, apps: readonly SuiteAppEntry[]): readonly string[] {
  const permissionsDir = join(outputDir, "permissions");
  const defaultPermissionsDir = join(outputDir, "default-permissions");
  const preferredAppsDir = join(outputDir, "preferred-apps");
  mkdirSync(permissionsDir, { recursive: true });
  mkdirSync(defaultPermissionsDir, { recursive: true });
  mkdirSync(preferredAppsDir, { recursive: true });

  const privappBlocks = apps
    .filter((entry) => suiteAppIsPrivileged(entry))
    .map((entry) => {
      const permissions = privilegedPermissionsForSuiteApp(entry);
      return [
        `    <privapp-permissions package="${entry.applicationId}">`,
        ...permissions.map((permission) => `        <permission name="${permission}" />`),
        "    </privapp-permissions>",
      ].join("\n");
    });
  const privappXml = [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<permissions>",
    ...privappBlocks,
    "</permissions>",
    "",
  ].join("\n");

  const corePackage = apps.find((entry) => entry.id === "core")?.applicationId ?? "ai.alphacompute.alphaphone";
  const defaultPermissionsXml = [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<exceptions>",
    `    <exception package="${corePackage}">`,
    ...firstBootGrants.map((permission) => `        <permission name="${permission}" fixed="false" />`),
    "    </exception>",
    "</exceptions>",
    "",
  ].join("\n");

  const preferredHomeXml = [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<preferred-activities>",
    `    <item name="${LAUNCHER3_HOME_COMPONENT}" match="100000" set="1">`,
    `        <set name="${LAUNCHER3_HOME_COMPONENT}" />`,
    "        <filter>",
    '            <action name="android.intent.action.MAIN" />',
    '            <cat name="android.intent.category.HOME" />',
    '            <cat name="android.intent.category.DEFAULT" />',
    "        </filter>",
    "    </item>",
    "</preferred-activities>",
    "",
  ].join("\n");

  writeFileSync(join(permissionsDir, "privapp-permissions-alpha-suite.xml"), privappXml, { flag: "wx" });
  writeFileSync(join(defaultPermissionsDir, "default-permissions-alpha-suite.xml"), defaultPermissionsXml, { flag: "wx" });
  writeFileSync(join(preferredAppsDir, "alpha-home.xml"), preferredHomeXml, { flag: "wx" });
  return [
    "permissions/privapp-permissions-alpha-suite.xml",
    "default-permissions/default-permissions-alpha-suite.xml",
    "preferred-apps/alpha-home.xml",
  ];
}

function writeCuttlefishProductFiles(outputDir: string): { readonly androidProducts: string; readonly productMakefile: string } {
  const androidProductsContent = [
    "PRODUCT_MAKEFILES := \\",
    "    $(LOCAL_DIR)/alpha_cf_x86_64_phone.mk",
    "",
    "COMMON_LUNCH_CHOICES := \\",
    "    alpha_cf_x86_64_phone-trunk_staging-userdebug \\",
    "    alpha_cf_x86_64_phone-cp2a-userdebug",
    "",
  ].join("\n");
  const productMakefileContent = [
    "# Alpha NEXT Cuttlefish x86_64 phone product definition.",
    "alpha_product_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))",
    "",
    "$(call inherit-product, $(SRC_TARGET_DIR)/product/core_64_bit_only.mk)",
    "$(call inherit-product, device/google/cuttlefish/vsoc_x86_64_only/phone/aosp_cf.mk)",
    "$(call inherit-product, $(alpha_product_dir)/alpha-suite.mk)",
    "",
    "PRODUCT_NAME := alpha_cf_x86_64_phone",
    "PRODUCT_DEVICE := vsoc_x86_64_only",
    "PRODUCT_BRAND := Alpha",
    "PRODUCT_MANUFACTURER := Alpha Compute",
    "PRODUCT_MODEL := Alpha Phone (Cuttlefish)",
    "PRODUCT_VIRTUAL_AB_COMPRESSION_METHOD := lz4",
    "",
  ].join("\n");
  const androidProducts = join(outputDir, "AndroidProducts.mk");
  const productMakefile = join(outputDir, "alpha_cf_x86_64_phone.mk");
  writeFileSync(androidProducts, androidProductsContent, { flag: "wx" });
  writeFileSync(productMakefile, productMakefileContent, { flag: "wx" });
  return { androidProducts, productMakefile };
}

function writePixel10aProductFiles(outputDir: string): { readonly androidProducts: string; readonly productMakefile: string } {
  const androidProductsContent = [
    "PRODUCT_MAKEFILES := \\",
    "    $(LOCAL_DIR)/alpha_stallion_phone.mk",
    "",
    "COMMON_LUNCH_CHOICES := \\",
    "    alpha_stallion_phone-cp2a-userdebug \\",
    "    alpha_stallion_phone-cp2a-user",
    "",
  ].join("\n");
  const productMakefileContent = [
    "# Alpha NEXT Pixel 10a (stallion) phone product definition.",
    "alpha_product_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))",
    "",
    "USE_STOCK_KERNEL := true",
    "$(call inherit-product, vendor/google_devices/stallion/stallion.mk)",
    "$(call inherit-product, $(alpha_product_dir)/alpha-suite.mk)",
    "",
    "PRODUCT_NAME := alpha_stallion_phone",
    "PRODUCT_DEVICE := stallion",
    "PRODUCT_BRAND := Alpha",
    "PRODUCT_MANUFACTURER := Google",
    "PRODUCT_MODEL := Alpha Phone Pixel 10a",
    "PRODUCT_VIRTUAL_AB_COMPRESSION_METHOD := lz4",
    "",
  ].join("\n");
  const androidProducts = join(outputDir, "AndroidProducts.mk");
  const productMakefile = join(outputDir, "alpha_stallion_phone.mk");
  writeFileSync(androidProducts, androidProductsContent, { flag: "wx" });
  writeFileSync(productMakefile, productMakefileContent, { flag: "wx" });
  return { androidProducts, productMakefile };
}

function writeSuiteOverlayConfig(
  outputDir: string,
  modules: SuiteModulesMap,
  root: string = app,
): string {
  const overlayConfigDir = join(outputDir, "overlay-config");
  mkdirSync(overlayConfigDir, { recursive: true });
  const hasBranding = existsSync(join(root, SUITE_BRANDING_MAKEFILE));
  const immutablePackages = [
    ...(hasBranding ? ["ai.alphacompute.alpha.overlay.framework"] : []),
    "ai.alphacompute.alpha.overlay.roles",
    ...(modules.sandboxedPlay.enabled ? ["ai.alphacompute.alpha.overlay.webview"] : []),
    ...(modules.launcher3.enabled ? ["ai.alphacompute.alpha.overlay.launcher3"] : []),
    ...(modules.notificationAssistant.enabled ? (modules.notificationAssistant.overlayPackages ?? []) : []),
    ...(hasBranding
      ? [
        "ai.alphacompute.alpha.overlay.settingsprovider",
        "ai.alphacompute.alpha.overlay.settings",
        "ai.alphacompute.alpha.overlay.systemui",
      ]
      : []),
  ];
  const uniqueImmutable = [...new Set(immutablePackages)];
  const mutableThemePackages = modules.themes.enabled
    ? (modules.themes.overlayPackages ?? []).filter((pkg) => !uniqueImmutable.includes(pkg))
    : [];
  const hasNavModeOverlays = modules.themes.enabled && existsSync(join(root, "aosp/branding/nav-mode/nav-mode.mk"));
  const xml = [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<config>",
    ...uniqueImmutable.map((pkg) => `    <overlay package="${pkg}" mutable="false" enabled="true" />`),
    ...mutableThemePackages.map((pkg) => `    <overlay package="${pkg}" mutable="true" enabled="false" />`),
    ...(hasNavModeOverlays
      ? [
        '    <overlay package="ai.alphacompute.alpha.navmode.stockrecents" mutable="true" enabled="true" />',
        '    <overlay package="ai.alphacompute.alpha.navmode.focusedhomeback" mutable="true" enabled="false" />',
      ]
      : []),
    '    <overlay package="com.android.internal.systemui.navbar.gestural" mutable="true" enabled="true" />',
    '    <overlay package="com.android.internal.systemui.navbar.threebutton" mutable="true" enabled="false" />',
    "</config>",
    "",
  ].join("\n");
  writeFileSync(join(overlayConfigDir, "config.xml"), xml, { flag: "wx" });
  return "overlay-config/config.xml";
}

function renderSuiteMakefile(
  target: Target,
  apps: readonly SuiteAppEntry[],
  modules: SuiteModulesMap,
  root: string = app,
): string {
  const nativeUiEnabled = modules.nativeUi.enabled;
  const packages = [
    ...apps.map((entry) => suiteModuleName(entry, nativeUiEnabled)),
    ALPHA_NEXT_ROLES_OVERLAY_MODULE,
    ALPHA_SUITE_PRIVAPP_PERMISSIONS_MODULE,
    ALPHA_SUITE_DEFAULT_PERMISSIONS_MODULE,
    ALPHA_HOME_PREFERRED_APP_MODULE,
    ...(modules.launcher3.enabled ? ["Launcher3QuickStep"] : []),
  ];
  const lines: string[] = [
    `# Alpha NEXT multi-APK suite product configuration (${target}).`,
    "alpha_suite_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))",
    "PRODUCT_PACKAGES += \\",
    ...packages.map((name, index) => `    ${name}${index + 1 < packages.length ? " \\" : ""}`),
    "PRODUCT_COPY_FILES += \\",
    "    $(alpha_suite_dir)/overlay-config/config.xml:$(TARGET_COPY_OUT_PRODUCT)/overlay/config/config.xml",
    "TARGET_FS_CONFIG_GEN += $(alpha_suite_dir)/config.fs",
  ];
  if (existsSync(join(root, SUITE_BRANDING_MAKEFILE))) {
    lines.push("$(call inherit-product, $(alpha_suite_dir)/branding/branding.mk)");
  }
  if (existsSync(join(root, SUITE_BRANDING_LAUNCHER_POLICY_DIR))) {
    lines.push("SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(alpha_suite_dir)/branding/launcher-policy");
  }
  if (modules.coreLauncher.enabled && modules.coreLauncher.patchManifest !== null && modules.coreLauncher.patchManifest !== undefined) {
    lines.push("ALPHA_CORE_LAUNCHER_PATCH_MANIFEST := $(alpha_suite_dir)/branding/core-launcher/manifest.json");
    lines.push("ALPHA_CORE_LAUNCHER_APPLY_SCRIPT := $(alpha_suite_dir)/branding/system-entry/apply.py");
  }
  if (modules.launcher3.enabled) {
    if (modules.launcher3.makefile !== null) {
      lines.push("$(call inherit-product, $(alpha_suite_dir)/launcher3/launcher3.mk)");
    } else {
      lines.push("PRODUCT_PACKAGES += AlphaLauncher3Overlay AlphaPartnerCustomization");
    }
  }
  if (modules.controlBridge.enabled && modules.controlBridge.makefile !== null) {
    lines.push("$(call inherit-product, $(alpha_suite_dir)/control-bridge/control-bridge.mk)");
  }
  if (modules.sandboxedPlay.enabled && modules.sandboxedPlay.makefile !== null) {
    lines.push("$(call inherit-product, $(alpha_suite_dir)/sandboxed-play/sandboxed-play.mk)");
  }
  if (modules.notificationAssistant.enabled) {
    if (modules.notificationAssistant.makefile !== null) {
      lines.push("$(call inherit-product, $(alpha_suite_dir)/notification-assistant/notification-assistant.mk)");
    } else {
      const nasModules = [
        ...parseBlueprintModuleNames(join(root, SUITE_NOTIFICATION_ASSISTANT_DIR), "android_app"),
        ...parseBlueprintModuleNames(join(root, SUITE_NOTIFICATION_ASSISTANT_DIR), "prebuilt_etc"),
        ...parseBlueprintModuleNames(join(root, SUITE_NOTIFICATION_ASSISTANT_DIR), "runtime_resource_overlay"),
      ];
      if (nasModules.length > 0) lines.push(`PRODUCT_PACKAGES += ${nasModules.join(" ")}`);
      lines.push("SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(alpha_suite_dir)/notification-assistant/sepolicy");
    }
  }
  if (modules.themes.enabled) {
    if (modules.themes.makefile !== null) {
      lines.push("$(call inherit-product, $(alpha_suite_dir)/themes/themes.mk)");
    } else {
      const themeModules = parseBlueprintModuleNames(join(root, SUITE_THEMES_DIR), "runtime_resource_overlay");
      if (themeModules.length > 0) lines.push(`PRODUCT_PACKAGES += ${themeModules.join(" ")}`);
    }
    if (existsSync(join(root, "aosp/branding/nav-mode/nav-mode.mk"))) {
      lines.push("$(call inherit-product, $(alpha_suite_dir)/branding/nav-mode/nav-mode.mk)");
    }
  }
  if (modules.nativeUi.enabled && modules.nativeUi.makefile !== null) {
    lines.push("$(call inherit-product, $(alpha_suite_dir)/native-suite/native-suite.mk)");
  }
  return `${lines.join("\n")}\n`;
}

function renderSuiteBlueprint(
  apps: readonly SuiteAppEntry[],
  stagedLibraries: readonly StagedNativeLibrary[],
  nativeUiEnabled: boolean = false,
): string {
  const nativeByApp = new Map<string, StagedNativeLibrary[]>();
  for (const library of stagedLibraries) {
    const existing = nativeByApp.get(library.appId) ?? [];
    existing.push(library);
    nativeByApp.set(library.appId, existing);
  }
  const appBlocks = apps.map((entry) => {
    const isCore = entry.id === "core";
    const privileged = suiteAppIsPrivileged(entry);
    const appNative = nativeByApp.get(entry.id) ?? [];
    const requiredModules = [
      ...(isCore
        ? [
          ALPHA_NEXT_ROLES_OVERLAY_MODULE,
          ALPHA_SUITE_PRIVAPP_PERMISSIONS_MODULE,
          ALPHA_SUITE_DEFAULT_PERMISSIONS_MODULE,
          ALPHA_HOME_PREFERRED_APP_MODULE,
        ]
        : privileged
          ? [ALPHA_SUITE_PRIVAPP_PERMISSIONS_MODULE]
          : []),
      ...appNative.map((library) => library.nativeModuleName),
    ];
    const overrides = nativeUiEnabled && isCore ? [] : (SUITE_STOCK_OVERRIDES[entry.id] ?? []);
    return [
      "android_app_import {",
      `    name: "${suiteModuleName(entry, nativeUiEnabled)}",`,
      `    apk: "apks/${entry.id}.apk",`,
      "    presigned: true,",
      "    preprocessed: true,",
      "    product_specific: true,",
      ...(privileged ? ["    privileged: true,"] : []),
      ...(overrides.length > 0
        ? [
          "    overrides: [",
          ...overrides.map((name) => `        "${name}",`),
          "    ],",
        ]
        : []),
      "    dex_preopt: {",
      "        enabled: false,",
      "    },",
      ...(requiredModules.length > 0
        ? [
          "    required: [",
          ...requiredModules.map((moduleName) => `        "${moduleName}",`),
          "    ],",
        ]
        : []),
      "}",
    ].join("\n");
  });
  const nativeBlocks = stagedLibraries.map((library) => [
    `${library.privileged ? "prebuilt_priv_app_native" : "prebuilt_app_native"} {`,
    `    name: "${library.nativeModuleName}",`,
    `    src: "${library.src}",`,
    `    filename: "${library.name}",`,
    `    relative_install_path: "${library.relativeInstallPath}",`,
    "    product_specific: true,",
    "}",
  ].join("\n"));
  const etcBlocks = [
    [
      "prebuilt_etc {",
      `    name: "${ALPHA_SUITE_PRIVAPP_PERMISSIONS_MODULE}",`,
      '    src: "permissions/privapp-permissions-alpha-suite.xml",',
      '    sub_dir: "permissions",',
      '    filename: "privapp-permissions-alpha-suite.xml",',
      "    product_specific: true,",
      "}",
    ].join("\n"),
    [
      "prebuilt_etc {",
      `    name: "${ALPHA_SUITE_DEFAULT_PERMISSIONS_MODULE}",`,
      '    src: "default-permissions/default-permissions-alpha-suite.xml",',
      '    sub_dir: "default-permissions",',
      '    filename: "default-permissions-alpha-suite.xml",',
      "    product_specific: true,",
      "}",
    ].join("\n"),
    [
      "prebuilt_etc {",
      `    name: "${ALPHA_HOME_PREFERRED_APP_MODULE}",`,
      '    src: "preferred-apps/alpha-home.xml",',
      '    sub_dir: "preferred-apps",',
      '    filename: "alpha-home.xml",',
      "    product_specific: true,",
      "}",
    ].join("\n"),
  ];
  const blocks = [
    'package {\n    default_applicable_licenses: ["Android-Apache-2.0"],\n}',
    ...appBlocks,
    ...nativeBlocks,
    ...etcBlocks,
  ];
  return `${blocks.join("\n\n")}\n`;
}

function writeAlphaNextRolesOverlay(
  outputDir: string,
  nativeUiEnabled: boolean = false,
): { readonly files: readonly string[]; readonly roles: Readonly<Record<string, string>> } {
  const defaultRoles = nativeUiEnabled ? ALPHA_NEXT_NATIVE_DEFAULT_ROLES : ALPHA_NEXT_DEFAULT_ROLES;
  const rolesDir = join(outputDir, "roles");
  const valuesDir = join(rolesDir, "res", "values");
  mkdirSync(valuesDir, { recursive: true });
  const bp = [
    'package {',
    '    default_applicable_licenses: ["Android-Apache-2.0"],',
    '}',
    "",
    "runtime_resource_overlay {",
    `    name: "${ALPHA_NEXT_ROLES_OVERLAY_MODULE}",`,
    '    manifest: "AndroidManifest.xml",',
    "    product_specific: true,",
    '    certificate: "platform",',
    '    sdk_version: "current",',
    '    resource_dirs: ["res"],',
    "}",
    "",
  ].join("\n");
  const manifestXml = [
    '<?xml version="1.0" encoding="utf-8"?>',
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android"',
    '    package="ai.alphacompute.alpha.overlay.roles">',
    '    <application android:hasCode="false" />',
    '    <overlay',
    '        android:targetPackage="android"',
    '        android:isStatic="true"',
    '        android:priority="1000" />',
    "</manifest>",
    "",
  ].join("\n");
  const configXml = [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<resources>",
    `    <string name="config_defaultAssistant" translatable="false">${defaultRoles.ASSISTANT}</string>`,
    `    <string name="config_defaultDialer" translatable="false">${defaultRoles.DIALER}</string>`,
    `    <string name="config_defaultSms" translatable="false">${defaultRoles.SMS}</string>`,
    `    <string name="config_defaultBrowser" translatable="false">${defaultRoles.BROWSER}</string>`,
    `    <string name="config_defaultNotes" translatable="false">${defaultRoles.NOTES}</string>`,
    "</resources>",
    "",
  ].join("\n");
  const bpPath = join(rolesDir, "Android.bp");
  const manifestPath = join(rolesDir, "AndroidManifest.xml");
  const configPath = join(valuesDir, "config.xml");
  const jsonPath = join(rolesDir, "roles-overrides.json");
  writeFileSync(bpPath, bp, { flag: "wx" });
  writeFileSync(manifestPath, manifestXml, { flag: "wx" });
  writeFileSync(configPath, configXml, { flag: "wx" });
  writeFileSync(jsonPath, `${JSON.stringify({ schemaVersion: 1, roles: defaultRoles }, null, 2)}\n`, { flag: "wx" });
  return {
    files: [
      "roles/Android.bp",
      "roles/AndroidManifest.xml",
      "roles/res/values/config.xml",
      "roles/roles-overrides.json",
    ],
    roles: defaultRoles,
  };
}

function copyDirectoryTreeClean(sourceDir: string, destinationDir: string): void {
  cpSync(sourceDir, destinationDir, {
    recursive: true,
    filter: (src) => {
      const normalized = src.replaceAll("\\", "/");
      return !normalized.includes("/__pycache__") && !normalized.endsWith(".pyc") && !normalized.endsWith("/.git");
    },
  });
}

function resolveStagedApkSource(apksDir: string, appId: string): string | undefined {
  const candidates = appId === "core"
    ? ["core.apk", "core-debug.apk", "app-core-debug.apk", "app-launcher-debug.apk", "launcher-debug.apk", "alpha-launcher-debug.apk", "ai.alphacompute.alphaphone.apk"]
    : [`${appId}.apk`, `${appId}-debug.apk`, `ai.alphacompute.${appId}.apk`];
  for (const name of candidates) {
    const candidate = join(apksDir, name);
    if (existsSync(candidate)) return candidate;
  }
  return undefined;
}

function readReleaseSignerSha256(root: string = app): string {
  const file = join(root, RELEASE_SIGNER);
  const raw = JSON.parse(readFileSync(file, "utf8")) as unknown;
  if (!isRecord(raw) || typeof raw.signerSha256 !== "string" || !HEX_64.test(raw.signerSha256)) {
    throw new InputUnreadable({ message: `${RELEASE_SIGNER} does not contain a valid signerSha256` });
  }
  return raw.signerSha256;
}

function collectSuiteSourcePatches(modules: SuiteModulesMap, root: string): readonly SuiteSourcePatch[] {
  const patches: SuiteSourcePatch[] = [];
  if (modules.coreLauncher.enabled && modules.coreLauncher.patchFile && modules.coreLauncher.patchSha256) {
    patches.push({
      name: "core-launcher",
      project: "frameworks/base",
      revision: modules.coreLauncher.revision ?? null,
      manifest: "branding/core-launcher/manifest.json",
      patch: "branding/core-launcher/alpha-core-launcher.patch",
      patchSha256: modules.coreLauncher.patchSha256,
      applyTool: "branding/system-entry/apply.py",
    });
  }
  const qsbPatch = join(root, `${SUITE_LAUNCHER3_DIR}/patches/alpha-qsb-ask-bar.patch`);
  if (modules.launcher3.enabled && existsSync(qsbPatch)) {
    patches.push({
      name: "launcher3-qsb-ask-bar",
      project: "packages/apps/Launcher3",
      revision: null,
      manifest: null,
      patch: "launcher3/patches/alpha-qsb-ask-bar.patch",
      patchSha256: sha256File(qsbPatch),
      applyTool: null,
    });
  }
  return patches;
}

/** Validates the multi-APK suite registry and selected AOSP platform modules. */
export function validateSuiteState(options: {
  readonly registryFile?: string;
  readonly selection: SuiteModuleSelection;
  readonly rootDir?: string;
  readonly signerSha256?: string;
}) {
  const root = options.rootDir ?? app;
  const registryPath = options.registryFile ?? join(root, SUITE_REGISTRY);
  if (!existsSync(registryPath)) {
    throw new StageRefused({ problems: [`missing suite registry ${registryPath}`], message: `Refusing suite command: missing ${registryPath}` });
  }
  const parsed = parseSuiteRegistry(JSON.parse(readFileSync(registryPath, "utf8")) as unknown);
  const signerHex = options.signerSha256 ?? readReleaseSignerSha256(root);
  const launcher3 = validateLauncher3Module(options.selection.launcher3, root);
  const controlBridge = validateControlBridgeModule(
    options.selection.controlBridge,
    signerHex,
    options.selection.requireControlBridgeV2 === true,
    root,
  );
  const sandboxedPlay = validateSandboxedPlayModule(options.selection.sandboxedPlay, root);
  const coreLauncher = validateCoreLauncherModule(options.selection.coreLauncher === true, root);
  const notificationAssistant = validateNotificationAssistantModule(options.selection.notificationAssistant === true, root);
  const themes = validateThemesModule(options.selection.themes === true, root);
  const nativeUi = validateNativeSuiteModule(options.selection.nativeUi === true, root);
  const problems = [
    ...parsed.problems,
    ...launcher3.problems,
    ...controlBridge.problems,
    ...sandboxedPlay.problems,
    ...coreLauncher.problems,
    ...notificationAssistant.problems,
    ...themes.problems,
    ...nativeUi.problems,
  ];
  if (problems.length > 0 || parsed.registry === undefined) {
    throw new StageRefused({ problems, message: `Refusing Alpha suite: ${problems.join("; ")}` });
  }
  const modules: SuiteModulesMap = {
    launcher3: launcher3.status,
    controlBridge: controlBridge.status,
    sandboxedPlay: sandboxedPlay.status,
    coreLauncher: coreLauncher.status,
    notificationAssistant: notificationAssistant.status,
    themes: themes.status,
    nativeUi: nativeUi.status,
  };
  return {
    registryPath,
    registrySha256: sha256File(registryPath),
    signerSha256: signerHex,
    registry: parsed.registry,
    modules,
  };
}

/** Stages a validated multi-APK Alpha NEXT suite into a fresh output directory. */
export function stageSuiteDirectory(options: {
  readonly target: Target;
  readonly output: string;
  readonly registryFile?: string;
  readonly apksDir?: string;
  readonly selection: SuiteModuleSelection;
  readonly rootDir?: string;
  readonly signerSha256?: string;
}) {
  const root = options.rootDir ?? app;
  const checked = validateSuiteState({
    ...(options.registryFile === undefined ? {} : { registryFile: options.registryFile }),
    selection: options.selection,
    rootDir: root,
    ...(options.signerSha256 === undefined ? {} : { signerSha256: options.signerSha256 }),
  });
  if (existsSync(options.output)) {
    throw new UsageError({ message: `--output ${options.output} already exists; provide a new directory` });
  }
  const nativeUiEnabled = checked.modules.nativeUi.enabled;
  const activeSuiteApps = nativeUiEnabled
    ? checked.registry.apps.filter((entry) => !NATIVE_UI_REPLACED_SUITE_IDS.has(entry.id))
    : checked.registry.apps;
  const missingApks: string[] = [];
  const resolvedApks = activeSuiteApps.map((entry) => {
    const apkFile = options.apksDir === undefined ? undefined : resolveStagedApkSource(options.apksDir, entry.id);
    if (options.apksDir !== undefined && apkFile === undefined) missingApks.push(`missing APK for ${entry.id} in ${options.apksDir}`);
    return { entry, apkFile, apkSha256: apkFile !== undefined ? sha256File(apkFile) : null };
  });
  if (missingApks.length > 0) {
    throw new StageRefused({ problems: missingApks, message: `Refusing suite stage: ${missingApks.join("; ")}` });
  }
  const abi = NATIVE_ABI[options.target];
  const arch = NATIVE_ARCH[options.target];
  const extractedNative: { readonly item: StagedNativeLibrary; readonly data: Buffer }[] = [];
  for (const { entry, apkFile } of resolvedApks) {
    if (apkFile === undefined) continue;
    const libs = extractStoredNativeLibraries(apkFile, abi);
    if (entry.id === "core" && libs.length === 0) {
      throw new StageRefused({
        problems: [`core APK has no lib/${abi}/*.so native libraries`],
        message: `Refusing suite stage: core APK has no lib/${abi}/*.so native libraries`,
      });
    }
    const moduleName = suiteModuleName(entry, nativeUiEnabled);
    const privileged = suiteAppIsPrivileged(entry);
    const dirKind = privileged ? "priv-app" : "app";
    for (const [index, lib] of libs.entries()) {
      extractedNative.push({
        item: {
          appId: entry.id,
          moduleName,
          nativeModuleName: `${moduleName}_native_${String(index)}`,
          name: lib.name,
          src: `native-${arch}/${entry.id}/${lib.name}`,
          relativeInstallPath: `${moduleName}/lib/${arch}`,
          installPath: `product/${dirKind}/${moduleName}/lib/${arch}/${lib.name}`,
          mode: EXECUTABLE_NATIVE_LIBS.has(lib.name) ? "0755" : "0644",
          privileged,
          sha256: lib.sha256,
        },
        data: lib.data,
      });
    }
  }
  const stagedNativeLibraries = extractedNative.map((record) => record.item);
  const stagedApps = resolvedApks.map(({ entry, apkSha256 }) => ({
    id: entry.id,
    moduleName: suiteModuleName(entry, nativeUiEnabled),
    applicationId: entry.applicationId,
    surface: entry.surface,
    privileged: suiteAppIsPrivileged(entry),
    preprocessedNative: entry.id === "core" || stagedNativeLibraries.some((lib) => lib.appId === entry.id),
    imageOnly: entry.imageOnly,
    defaultRoles: entry.defaultRoles,
    apkSha256,
  }));
  const makefileContent = renderSuiteMakefile(options.target, activeSuiteApps, checked.modules, root);
  const blueprintContent = renderSuiteBlueprint(activeSuiteApps, stagedNativeLibraries, nativeUiEnabled);
  const configFsContent = renderSuiteConfigFs(options.target, stagedNativeLibraries, nativeUiEnabled);
  const sourcePatches = collectSuiteSourcePatches(checked.modules, root);
  const stagedDirs: string[] = [];
  mkdirSync(options.output, { recursive: true });
  const copyTargets: readonly { readonly enabled: boolean; readonly rel: string; readonly dest: string }[] = [
    { enabled: true, rel: SUITE_BRANDING_DIR, dest: "branding" },
    { enabled: checked.modules.launcher3.enabled, rel: SUITE_LAUNCHER3_DIR, dest: "launcher3" },
    { enabled: checked.modules.controlBridge.enabled, rel: SUITE_CONTROL_BRIDGE_DIR, dest: "control-bridge" },
    { enabled: checked.modules.sandboxedPlay.enabled, rel: SUITE_SANDBOXED_PLAY_DIR, dest: "sandboxed-play" },
    { enabled: checked.modules.notificationAssistant.enabled, rel: SUITE_NOTIFICATION_ASSISTANT_DIR, dest: "notification-assistant" },
    { enabled: checked.modules.themes.enabled, rel: SUITE_THEMES_DIR, dest: "themes" },
    { enabled: checked.modules.nativeUi.enabled, rel: SUITE_NATIVE_SUITE_DIR, dest: "native-suite" },
  ];
  for (const item of copyTargets) {
    if (item.enabled && existsSync(join(root, item.rel))) {
      copyDirectoryTreeClean(join(root, item.rel), join(options.output, item.dest));
      stagedDirs.push(item.dest);
    }
  }
  if (options.apksDir !== undefined) {
    const apksOut = join(options.output, "apks");
    mkdirSync(apksOut, { recursive: true });
    for (const item of resolvedApks) {
      if (item.apkFile !== undefined) copyFileSync(item.apkFile, join(apksOut, `${item.entry.id}.apk`));
    }
    stagedDirs.push("apks");
  }
  if (extractedNative.length > 0) {
    for (const record of extractedNative) {
      const destination = join(options.output, record.item.src);
      mkdirSync(dirname(destination), { recursive: true });
      writeFileSync(destination, record.data, { flag: "wx" });
    }
    stagedDirs.push(`native-${arch}`);
  }
  const permissionFiles = writeSuitePermissionsAndPreferredHome(options.output, activeSuiteApps);
  stagedDirs.push("permissions", "default-permissions", "preferred-apps");
  const overlayConfigFile = writeSuiteOverlayConfig(options.output, checked.modules, root);
  stagedDirs.push("overlay-config");
  const roles = writeAlphaNextRolesOverlay(options.output, nativeUiEnabled);
  stagedDirs.push("roles");
  const productFiles = options.target === "Cuttlefish"
    ? writeCuttlefishProductFiles(options.output)
    : writePixel10aProductFiles(options.output);
  const manifest = {
    schemaVersion: 1,
    target: options.target,
    abi,
    arch,
    registrySha256: checked.registrySha256,
    signerSha256: checked.signerSha256,
    modules: checked.modules,
    sourcePatches,
    stagedDirectories: stagedDirs,
    permissionFiles,
    overlayConfigFile,
    roleOverrides: roles.roles,
    nativeLibraries: stagedNativeLibraries,
    apps: stagedApps,
    claims: "suite staging only: not an image build, a boot, an update or acceptance",
  };
  writeFileSync(join(options.output, "alpha-suite.mk"), makefileContent, { flag: "wx" });
  writeFileSync(join(options.output, "Android.bp"), blueprintContent, { flag: "wx" });
  writeFileSync(join(options.output, "config.fs"), configFsContent, { flag: "wx" });
  writeFileSync(join(options.output, "suite-stage-manifest.json"), `${JSON.stringify(manifest, null, 2)}\n`, { flag: "wx" });
  return {
    output: options.output,
    makefile: join(options.output, "alpha-suite.mk"),
    blueprint: join(options.output, "Android.bp"),
    configFs: join(options.output, "config.fs"),
    androidProducts: productFiles.androidProducts,
    productMakefile: productFiles.productMakefile,
    manifestFile: join(options.output, "suite-stage-manifest.json"),
    ...manifest,
  };
}

const validateSuiteFor = (switches: ReadonlySet<string>, registryFile: string | undefined) => {
  const selection = suiteModuleSelection(switches);
  return validateSuiteState({
    ...(registryFile === undefined ? {} : { registryFile }),
    selection,
  });
};

const suite = (argv: readonly string[]) => Effect.gen(function* () {
  const [subcommand, ...rest] = argv;
  switch (subcommand) {
    case "validate": {
      const found = yield* attempt(() => flags(rest, {
        valued: ["registry"],
        switches: SUITE_SWITCHES,
      }));
      const checked = yield* attempt(() => validateSuiteFor(found.switches, found.values.registry));
      return {
        valid: true,
        schemaVersion: checked.registry.schemaVersion,
        registrySha256: checked.registrySha256,
        signerSha256: checked.signerSha256,
        corePackage: checked.registry.corePackage,
        ipcPermission: checked.registry.ipcPermission,
        appCount: checked.registry.apps.length,
        thinAppCount: checked.registry.apps.filter((entry) => entry.surface === "app").length,
        imageOnlyIds: checked.registry.apps.filter((entry) => entry.imageOnly).map((entry) => entry.id),
        modules: checked.modules,
      };
    }
    case "stage": {
      const found = yield* attempt(() => flags(rest, {
        valued: ["target", "output", "registry", "apks-dir"],
        switches: SUITE_SWITCHES,
      }));
      const [targetName = "", output = ""] = yield* attempt(() => required(found, "target", "output"));
      if (targetName !== "cuttlefish" && targetName !== "pixel10a") {
        return yield* new UsageError({ message: "--target must be cuttlefish or pixel10a" });
      }
      const target: Target = targetName === "pixel10a" ? "Pixel10a" : "Cuttlefish";
      const selection = suiteModuleSelection(found.switches);
      return yield* attempt(() => stageSuiteDirectory({
        target,
        output,
        ...(found.values.registry === undefined ? {} : { registryFile: found.values.registry }),
        ...(found.values["apks-dir"] === undefined ? {} : { apksDir: found.values["apks-dir"] }),
        selection,
      }));
    }
    default:
      return yield* new UsageError({ message: `suite takes validate or stage, not ${subcommand ?? "nothing"}` });
  }
});

const commands = { stage, "source-request": pixelSource, descriptor: productionDescriptor, ota, verify, sign, record, keys, enroll, "enrollment-check": enrollmentCheck, "qualification-check": qualificationCheck, os, suite } as const;

/** One `pnpm aosp` command, as an effect over Node's services. */
export const aosp = (argv: readonly string[]) => dispatch(commands, argv, (message) => new UsageError({ message }));

if (import.meta.main) await runCli(aosp(process.argv.slice(2)), USAGE, (failure) => failure instanceof UsageError);
