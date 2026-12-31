#!/usr/bin/env node
// spec/release/os.md, "A private bridge qualifies only the retained v1508 to public v1532 installation"; spec/app/image/index.md, "Story: Stage Alpha into an image"; spec/app/image/index.md, "Story: Keep the phone and messages on Alpha's phone"; spec/app/image/index.md, "Story: Let a handed-over phone update its launcher on its own"; spec/app/image/index.md, "Story: Update an Alpha Pixel by cable, and get back"; spec/app/image/index.md, "Story: Sign Alpha's releases with one key"; spec/release/os.md, "Story: Enrol the image's updater"; spec/release/os.md, "Story: Update an image by hand"; spec/release/os.md, "Story: Recover an image"; spec/release/os.md, "Story: Run the drills"; spec/release/os.md, "Enrolment is staged only with exactly the pinned profile, and staged disabled"; spec/release/os.md, "A production release enrols its updater only after a qualification that enabled it with every gate and drill passed, kept a known-good release of the pinned product and keys that wipes nothing, and applied a newer published release"; spec/release/os.md, "A drill's result is recorded by the release owner only once that drill has been run, and a failed drill takes back physical recovery and turns the updater off"
// spec/release/os.md, "A private Pixel qualification image requires every disabled-device drill and an applied published release"
import reviewedBridgeSources from "../aosp/pixel10a-bridge-sources.json" with { type: "json" };
import { isDeepStrictEqual } from "node:util";
import { execFileSync } from "node:child_process";
import { createHash, createHmac } from "node:crypto";
import { appendFileSync, copyFileSync, cpSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { crc32 } from "node:zlib";
import type * as ElizaOs from "@elizaos/os";
import { NATIVE_CAMERA_PACKAGE, checkPlatformModule, renderNativeSecureCameraOverlay, resolveAapt2Path, type CheckedPlatformModule } from "@repo/cli";
import { Data, Effect, Schema } from "effect";
import headlessRuntime from "../aosp/headless-runtime.json" with { type: "json" };
import keyManifest from "../aosp/signing/alpha-key-manifest.json" with { type: "json" };
import {
  alphaChannel, alphaPrivileged, channelIsAlphas, coreAccess, coreAdmitted, expectedHome, firstBootGrants, grantsAdmitted, homeAfterSetup, homeFallsTo, launcherProblems, listenerImage, ownersChoices, privilegedAdmitted, readsChannel,
  readsSourceLock, signerRecordAdmitted, stageProblems, type CoreShape, type HomeCandidate, type OtaCommand, type Patch, type Stage, type Target,
} from "../gen/app__image.ts";
import * as Os from "../gen/release__os.ts";
import { passedPixelInput } from "./cuttlefish-e2e.ts";
import { NATIVE_SUITE_APKS, type NativeSuiteApkSpec } from "./native-suite-apks.ts";
import type * as PixelSource from "./pixel-source.ts";
import { ReleaseRefused, checkImageUpdater, checkPilotUpdater, dispatch, ledger, osKept, parseLauncherOffer, runCli, sha256File } from "./release.ts";

export { NATIVE_SUITE_APKS, type NativeSuiteApkSpec };

const app = resolve(dirname(fileURLToPath(import.meta.url)), "..");

/** A path of this package, or of eliza's os package when it starts with `@elizaos/os/`. */
export const place = (relative: string) => relative.startsWith("@elizaos/os/") ? fileURLToPath(import.meta.resolve(relative)) : join(app, relative);
const json = (relative: string): unknown => JSON.parse(readFileSync(place(relative), "utf8"));

export class UsageError extends Data.TaggedError("UsageError")<{ readonly message: string }> {}
export class StageRefused extends Data.TaggedError("StageRefused")<{ readonly problems: readonly string[]; readonly message: string }> {}
export class InputUnreadable extends Data.TaggedError("InputUnreadable")<{ readonly message: string }> {}

/** Reads and checks done before any tool runs, as the failure they are. */
const attempt = <A>(read: () => A) => Effect.try({
  try: read,
  catch: (cause) => cause instanceof UsageError || cause instanceof StageRefused || cause instanceof ReleaseRefused ? cause : new InputUnreadable({ message: cause instanceof Error ? cause.message : String(cause) }),
});

let elizaOsPromise: Promise<typeof ElizaOs> | undefined;
const elizaOs = () => Effect.tryPromise({
  try: () => (elizaOsPromise ??= import("@elizaos/os").catch((cause: unknown) => {
    elizaOsPromise = undefined;
    throw cause;
  })),
  catch: (cause) => new InputUnreadable({ message: cause instanceof Error ? cause.message : String(cause) }),
});

let pixelSourcePromise: Promise<typeof PixelSource> | undefined;
const pixelSourceModule = () => Effect.tryPromise({
  try: () => (pixelSourcePromise ??= import("./pixel-source.ts").catch((cause: unknown) => {
    pixelSourcePromise = undefined;
    throw cause;
  })),
  catch: (cause) => new InputUnreadable({ message: cause instanceof Error ? cause.message : String(cause) }),
});

const PRODUCTS: Readonly<Record<Target, string>> = { Cuttlefish: "aosp/cuttlefish.json", Pixel10a: "aosp/pixel10a.json" };
const RELEASE = "aosp/pixel10a-release.json";
const CHANNEL = "aosp/pixel10a-ota-channel.json";
const KEY_MANIFEST = "aosp/signing/alpha-key-manifest.json";
const RELEASE_SIGNER = "aosp/signing/release-signer.json";
const SUITE_REGISTRY = "android/suite/apps.json";
const SUITE_CONTROL_BRIDGE_DIR = "aosp/control-bridge";
const SUITE_SANDBOXED_PLAY_DIR = "aosp/sandboxed-play";
const SUITE_LAUNCHER3_DIR = "aosp/launcher3";
const SUITE_THEMES_DIR = "aosp/themes";
const SUITE_HELIBOARD_DIR = "aosp/heliboard";
const SUITE_SEEDVAULT_DIR = "aosp/seedvault";
const SUITE_NATIVE_DIR = "aosp/native-suite";
const SUITE_BRANDING_DIR = "aosp/branding";
const SUITE_BRANDING_MAKEFILE = "aosp/branding/branding.mk";
const SUITE_BRANDING_LAUNCHER_POLICY_DIR = "aosp/branding/launcher-policy";
const SUITE_LAUNCHER_DIR = "launcher";
const SUITE_LAUNCHER_POLICY_DIR = "launcher-features";
const ALPHA_ROLES_OVERLAY_MODULE = "AlphaRolesOverlay";
const ALPHA_TELECOM_OVERLAY_MODULE = "AlphaTelecomOverlay";
const ALPHA_TELECOM_OVERLAY_PACKAGE = "ai.alphacompute.alpha.overlay.telecom";
const ALPHA_SUITE_PRIVAPP_PERMISSIONS_MODULE = "AlphaSuitePrivappPermissions";
const ALPHA_NATIVE_PHONE_PACKAGE = "ai.alphacompute.native.phone";
const ALPHA_NATIVE_PHONE_INCALL_CLASS = "com.android.incallui.InCallServiceImpl";
const ALPHA_NATIVE_PHONE_DIALER_CLASS = "ai.alphacompute.nativeapp.phone.PhoneActivity";
const ALPHA_NATIVE_MESSAGES_PACKAGE = "ai.alphacompute.native.messages";
const NATIVE_SUITE_MARKERS = [
  "native-suite/native-suite.mk",
  "alpha-suite/native-suite/native-suite.mk",
] as const;
const NATIVE_TELEPHONY_DEFAULTS = [
  { key: "config_defaultDialer", resource: "string/config_defaultDialer", expected: ALPHA_NATIVE_PHONE_PACKAGE },
  { key: "config_defaultSms", resource: "string/config_defaultSms", expected: ALPHA_NATIVE_MESSAGES_PACKAGE },
] as const;
const ALPHA_DEFAULT_ROLES: Readonly<Record<string, string>> = {
  BROWSER: "ai.alphacompute.browser",
  NOTES: "ai.alphacompute.notes",
};
const ALPHA_NATIVE_DEFAULT_ROLES: Readonly<Record<string, string>> = {
  BROWSER: "ai.alphacompute.native.browser",
  NOTES: "ai.alphacompute.native.notes",
  SYSTEM_GALLERY: "ai.alphacompute.native.photos",
};
const NATIVE_SUITE_REPLACED_SUITE_IDS = new Set([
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
const NATIVE_SUITE_FORBIDDEN_PRIVAPP = new Set([
  "android.permission.INSTALL_PACKAGES",
  "android.permission.DELETE_PACKAGES",
  "android.permission.INJECT_EVENTS",
  "android.permission.READ_FRAME_BUFFER",
  "android.permission.WRITE_SECURE_SETTINGS",
]);

const NATIVE_SUITE_STOCK_OVERRIDES = new Set(NATIVE_SUITE_APKS.flatMap((spec) => spec.overrides));
const FORBIDDEN_BINARY_EXTENSIONS = new Set([".apk", ".apex", ".jar", ".dex", ".so", ".vdex", ".odex"]);
const ANDROID_PACKAGE_ID = /^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*)+$/;
const HEX_64 = /^[0-9a-f]{64}$/;
const PRIVILEGED_SUITE_PERMISSIONS = new Set([
  "android.permission.INSTALL_SELF_UPDATES",
  "android.permission.READ_PRIVILEGED_PHONE_STATE",
  "android.permission.WRITE_SECURE_SETTINGS",
]);
const SUITE_STOCK_OVERRIDES: Readonly<Record<string, readonly string[]>> = {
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
const EXECUTABLE_NATIVE_LIBS = new Set([headlessRuntime.resident]);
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
  "pnpm aosp stage --target pixel10a --apk FILE --aosp-source DIR --output NEW_DIR [--purpose release|qualification] [--updater-build-date-utc UTC_SECONDS] [--development] [--descriptor FILE] [--factory-image FILE (pixel10a)] [--listener-apk FILE --listener-descriptor FILE [--listener-qualification FILE --listener-voice-host FILE --listener-voice-host-sha256 SHA256 --listener-models FILE --listener-models-sha256 SHA256]] [--patch chip|ops|assist|protected-power|soong-memory|sense-policy ...] [--aapt PATH] [--apksigner PATH]",
  "pnpm aosp source-request --aosp-source DIR --factory-image FILE",
  "pnpm aosp descriptor --apk-sha256 SHA256 --certificate-sha256 SHA256 --output NEW_FILE",
  "pnpm aosp ota check|apply|status|fallback|stock-archive|verify-stock|retain-known-good [eliza's operator options]",
  "pnpm aosp verify --target pixel10a|cuttlefish --serial SERIAL --user N --expected FILE [--adb PATH] [--out NEW_FILE]",
  "pnpm aosp sign --request FILE [--dry-run]",
  "pnpm aosp record --request FILE",
  "pnpm aosp field-offer",
  "pnpm aosp keys generate --output NEW_DIR --passphrase-file FILE [--organization NAME] [--only a,b] | keys decrypt --input DIR --output NEW_DIR --passphrase-file FILE [--only a,b]",
  "pnpm aosp enroll --checkout DIR --certificate PEM --product-makefile-sha256 HEX --receipt NEW_FILE [--purpose qualification] [--execute]",
  "pnpm aosp enrollment-check",
  "pnpm aosp qualification-check",
  "pnpm aosp review-ota-journal --journal PRIVATE_SDK_JOURNAL --device-salt PRIVATE_LAB_SALT --output NEW_REVIEW_FILE",
  "pnpm aosp sign-input-check --target-files FILE",
  "pnpm aosp pilot-input-check --target-files FILE [--aapt2 PATH]",
  "pnpm aosp publication-check --candidate SIGNED_RECORD [--prior PREVIOUS_SIGNED_RECORD]",
  "pnpm aosp os --ledger FILE stage | pass --gate GATE | enable | check --from RECORD|stock --to RECORD | start | interrupt | resume | finish | retain-known-good | fallback --to stock --image FILE | fallback --to known-good | drill --drill DRILL --passed|--failed",
  "pnpm aosp suite validate [--registry FILE] [--with-launcher3] [--with-control-bridge] [--with-sandboxed-play] [--with-themes] [--with-heliboard] [--with-seedvault] [--with-native-ui]",
  "pnpm aosp suite stage --target cuttlefish|pixel10a --output NEW_DIR --apks-dir DIR --aosp-source DIR [--registry FILE] [--native-apks-dir DIR] [--with-launcher3] [--with-control-bridge] [--with-sandboxed-play] [--with-themes] [--with-heliboard] [--with-seedvault] [--with-native-ui] [--require-release-signer] [--aapt PATH] [--apksigner PATH]",
  "pnpm aosp launcher-check --staged DIR --apk FILE --aosp-source DIR [--out PRODUCT_OUT] [--aapt PATH] [--aapt2 PATH]",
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

function imageTarget(name: string): Target {
  if (name === "pixel10a") return "Pixel10a";
  if (name === "cuttlefish") return "Cuttlefish";
  throw new UsageError({ message: "--target must be cuttlefish or pixel10a" });
}

/** The stage a command line asks for, read before any APK, descriptor or source. */
export function stageRequest(argv: readonly string[]) {
  const found = flags(argv, {
    valued: ["target", "apk", "aosp-source", "output", "descriptor", "factory-image", "listener-apk", "listener-descriptor", "listener-qualification", "listener-voice-host", "listener-voice-host-sha256", "listener-models", "listener-models-sha256", "aapt", "apksigner", "purpose", "updater-build-date-utc"],
    switches: ["development"],
    repeated: ["patch"],
  });
  const [targetName = "", apk = "", source = "", output = ""] = required(found, "target", "apk", "aosp-source", "output");
  const target = imageTarget(targetName);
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
// spec/app/image/index.md, "Story: Start a fresh phone with nothing to allow"
const alphaPermissions = { defaultPermissions: firstBootGrants, privilegedPermissions: alphaPrivileged };

/** The descriptor a stage installs: the reviewed one, or one described from a development APK, held to Alpha's first-boot grants and privileges. */
const launcherDescriptor = (found: Flags, stage: Stage, apk: string, apksigner: string) => Effect.gen(function* () {
  const { createDevelopmentLauncherDescriptor, validateDescriptor } = yield* elizaOs();
  const launcher = yield* launcherOf(stage.target);
  const supplied = found.values.descriptor;
  const descriptor = supplied === undefined
    ? { ...(yield* createDevelopmentLauncherDescriptor({ identity: { brand: "alpha", ...launcher }, apk, apksigner, development: true })), ...alphaPermissions }
    : yield* validateDescriptor(yield* attempt((): unknown => JSON.parse(readFileSync(supplied, "utf8"))));
  const problems: string[] = [];
  if (descriptor.packageName !== launcher.packageName || descriptor.moduleName !== launcher.moduleName) problems.push(`the descriptor is not Alpha's launcher ${launcher.packageName} (${launcher.moduleName})`);
  if (!grantsAdmitted([...(descriptor.defaultPermissions ?? [])])) problems.push(`its first-boot grants must be exactly ${JSON.stringify(firstBootGrants)}`);
  if (!privilegedAdmitted([...(descriptor.privilegedPermissions ?? [])])) problems.push(`its privileged permissions must be exactly ${JSON.stringify(alphaPrivileged)}`);
  if (problems.length) return yield* new StageRefused({ problems, message: `Refusing the launcher descriptor: ${problems.join("; ")}` });
  return { descriptor, launcher };
});

/** Writes Alpha's Pixel production launcher descriptor for a reviewed APK and its release certificate, with Alpha's first-boot grants and privileges. */
const productionDescriptor = (argv: readonly string[]) => Effect.gen(function* () {
  const { validateDescriptor } = yield* elizaOs();
  const found = yield* attempt(() => flags(argv, { valued: ["apk-sha256", "certificate-sha256", "output"] }));
  const [apkSha256 = "", certificateSha256 = "", output = ""] = yield* attempt(() => required(found, "apk-sha256", "certificate-sha256", "output"));
  const reviewed = yield* validateDescriptor({ schemaVersion: 1, brand: "alpha", ...(yield* launcherOf("Pixel10a")), apkSha256, certificateSha256, ...alphaPermissions });
  yield* attempt(() => writeFileSync(output, `${JSON.stringify(reviewed, null, 2)}\n`, { flag: "wx", mode: 0o600 }));
  return { descriptor: output, packageName: reviewed.packageName };
});

const pixelSource = (argv: readonly string[]) => Effect.gen(function* () {
  const { pixelSourceRequest } = yield* pixelSourceModule();
  return yield* attempt(() => {
    const found = flags(argv, { valued: ["aosp-source", "factory-image"] });
    const [sourceRoot = "", factory = ""] = required(found, "aosp-source", "factory-image");
    return pixelSourceRequest({ sourceRoot, factory });
  });
});

/** Verifies the complete source before admitting the secure camera overlay against that same inventory. */
export const stageCameraSource = (
  options: Parameters<typeof ElizaOs.verifySource>[0],
  files: { readonly inventory?: string; readonly contract?: string } = {},
) => Effect.gen(function* () {
  const { verifyDeviceSource, verifySecureCameraSource, verifySource } = yield* elizaOs();
  const checked = yield* (options.factory === undefined ? verifySource(options) : verifyDeviceSource(options));
  if (checked.state.verdict !== "Match" || checked.problems.length > 0) {
    return yield* new StageRefused({ problems: checked.problems, message: `The image source differs from its pinned inventory: ${checked.problems.join(", ")}` });
  }
  const reviewedOverrides = checked.state.lock.device.tag === "PhysicalDevice"
    ? yield* Effect.gen(function* () {
      const { pixelCameraOverrides } = yield* pixelSourceModule();
      return yield* attempt(() => pixelCameraOverrides({ state: checked.state, sourceRoot: options.sourceRoot }, files.inventory));
    })
    : [];
  return yield* verifySecureCameraSource(options.sourceRoot, { ...(files.contract === undefined ? {} : { contract: files.contract }), reviewedOverrides });
});

function singlePixelOtaKey(root: string, files: Readonly<Record<string, string>>) {
  const directory = "vendor/alphaphone/system-update-enrollment";
  const name = directory + "/enrollment.mk";
  const file = join(root, name);
  const base = directory + "/releasekey";
  const primary = `PRODUCT_OTA_PUBLIC_KEYS += ${base}.x509.pem\n`;
  const extra = `PRODUCT_EXTRA_OTA_KEYS += ${base}\nPRODUCT_EXTRA_RECOVERY_KEYS += ${base}\n`;
  const make = readFileSync(file, "utf8");
  const enrolled = sha256File(file);
  if (files[name] !== enrolled || !make.endsWith(primary + extra) ||
      make.match(/^PRODUCT_(?:EXTRA_RECOVERY_KEYS|EXTRA_OTA_KEYS|OTA_PUBLIC_KEYS)\b/gm)?.length !== 3) {
    throw new UsageError({ message: "The Pixel OTA certificate declarations differ from the enrolled product" });
  }
  const single = make.slice(0, -extra.length);
  writeFileSync(file, single);
  const digest = createHash("sha256").update(single).digest("hex");
  if (sha256File(file) !== digest) throw new UsageError({ message: "The staged Pixel OTA keys changed" });
  return { files: { ...files, [name]: digest }, sdkEnrollmentMakefileSha256: enrolled };
}

const stage = (argv: readonly string[]) => Effect.gen(function* () {
  const {
    aaptManifestTree, composeProduct, prepareProductContribution, requireClockProduct, stageLauncher, stageListener,
    systemUpdaterVersionCode, writeSecureCameraOverlay,
  } = yield* elizaOs();
  const { pixelImagePatches, pixelSourceRequest, sdkSourcePatch } = yield* pixelSourceModule();
  const { found, stage, apk, source, output: requestedOutput, speech } = yield* attempt(() => stageRequest(argv));
  const aapt = found.values.aapt ?? "aapt";
  const apksigner = found.values.apksigner ?? "apksigner";
  const { descriptor, launcher } = yield* launcherDescriptor(found, stage, apk, apksigner);
  if (stage.target === "Cuttlefish") return yield* new UsageError({ message: CUTTLEFISH_UPDATER_UNAVAILABLE });
  if (found.values.purpose !== undefined && found.values.purpose !== "release" && found.values.purpose !== "qualification") {
    return yield* new UsageError({ message: "--purpose must be release or qualification" });
  }
  const reviewed = yield* attempt(() => found.values.purpose === "qualification" ? reviewedPixelQualification(app) : reviewedPixelEnrollment(app));
  const buildDate = found.values["updater-build-date-utc"] === undefined ? Math.floor(Date.now() / 1000) : Number(found.values["updater-build-date-utc"]);
  const updaterVersion = systemUpdaterVersionCode(buildDate);
  if (updaterVersion === undefined) return yield* new UsageError({ message: "The OS build date must produce a supported Android updater version" });
  const production = stage.mode === "Production" || listenerImage(stage);
  const patches = yield* attempt(() => [...(stage.target === "Pixel10a" ? pixelImagePatches() : [sdkSourcePatch("soong-app-native")]),
    ...(found.repeated.patch ?? []).flatMap((name) => { const known = PATCHES[name]; return known === undefined ? [] : [patchReference(known.patch === "ProtectedPower" ? "power" : name, known.manifest, known.file)]; })]);
  const factory = found.values["factory-image"];
  const sourceOptions = yield* attempt(() => {
    if (factory !== undefined) return pixelSourceRequest({ sourceRoot: source, factory, patches });
    const file = place(SHARED_SOURCE_LOCK);
    return { profile: { name: "cuttlefish", file, sha256: sha256File(file) }, sourceRoot: source, patches };
  });
  const camera = yield* stageCameraSource(sourceOptions);
  const provisioning = launcherProvisioning(listenerImage(stage));
  const destination = resolve(requestedOutput);
  const scratch = yield* attempt(() => {
    if (existsSync(destination)) throw new UsageError({ message: `Stage output already exists: ${destination}` });
    mkdirSync(dirname(destination), { recursive: true });
    return mkdtempSync(join(dirname(destination), ".alpha-aosp-"));
  });
  return yield* Effect.ensuring(Effect.gen(function* () {
    const output = join(scratch, "vendor", "alphaphone");
    yield* attempt(() => mkdirSync(dirname(output), { recursive: true }));
    const descriptorFile = join(scratch, "launcher.json");
    yield* attempt(() => writeFileSync(descriptorFile, `${JSON.stringify(descriptor, null, 2)}\n`, { flag: "wx", mode: 0o600 }));
    const staged = yield* stageLauncher({
      descriptor: descriptorFile, apk, output, aapt, apksigner, development: !production,
      nativeAbi: NATIVE_ABI[stage.target], nativeInstall: "soong", deferSoong: true, provisioning,
    });
    const launcherApk = join(output, "Launcher.apk");
    const tree = yield* aaptManifestTree(launcherApk, { aapt });
    const contribution = yield* prepareProductContribution((features) => Effect.gen(function* () {
      if (stage.target === "Pixel10a") yield* attempt(() => stageStallionVerifiedBoot(source, features));
      yield* writeLauncherPolicy(features, launcher.packageName, tree);
      yield* attempt(() => {
        copyFileSync(place("aosp/branding/require-system-updater.mk"), join(features, "require-system-updater.mk"));
        appendFileSync(join(features, "product.mk"), `\n${PIXEL_UPDATER_REQUIRED}\n`);
      });
      yield* attempt(() => stageKeyboardAndNavigationDefaults(features));
      yield* requireClockProduct(features);
      yield* writeSecureCameraOverlay(features, camera.source);
      if (production) {
        const hostValues = yield* attempt(() => readFileSync(place(CAPABILITY_VALUES), "utf8"));
        yield* writeProductionImageProvisioning(features, launcher.packageName, hostValues);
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
    const composition = {
      output, descriptor: place(PRODUCTS[stage.target]), source: sourceOptions,
      purpose: production ? "Production" as const : "Development" as const, provisioning, contribution, aapt,
      updaterBuildDateUtc: buildDate,
    };
    const product = yield* composeProduct(composition);
    if (product.systemUpdater?.versionCode !== updaterVersion) {
      return yield* new UsageError({ message: "The staged Alpha OS needs a system updater version bound to its build date" });
    }
    const launcherPolicy = yield* refuseUnheldLauncher(output, launcherApk, source, aapt, launcher.packageName);
    const original = yield* applyReviewedPixelEnrollment(scratch, place("aosp/signing/public/releasekey.x509.pem"),
      reviewed, join(scratch, "sdk-enrollment.json"), true);
    if (original.outcome !== "EnrollmentWritten") return yield* new UsageError({ message: "The stage requires a written OS updater enrollment" });
    const enrollment = yield* attempt(() => {
      const receipt = { ...original, ...singlePixelOtaKey(scratch, original.files) };
      writeFileSync(join(output, "enrollment.json"), `${JSON.stringify(receipt, null, 2)}\n`, { flag: "wx", mode: 0o600 });
      return receipt;
    });
    yield* attempt(() => {
      if (existsSync(destination)) throw new UsageError({ message: `Stage output already exists: ${destination}` });
      renameSync(output, destination);
    });
    return { staged: staged.evidence, product, launcherPolicy, enrollment, claims: "staging only: not an image build, a boot, an update or acceptance" };
  }), Effect.sync(() => rmSync(scratch, { recursive: true, force: true })));
});

const mountOwners = new Map([
  ["system", "vbmeta_system"], ["system_dlkm", "vbmeta_system"], ["system_ext", "vbmeta_system"], ["product", "vbmeta_system"],
  ["vendor", "vbmeta_vendor"], ["vendor_dlkm", "vbmeta"], ["boot", "boot"], ["init_boot", "init_boot"],
]);

/** Stages the AVB board inputs and retains all non-AVB flags from the verified vendor and recovery mount tables. */
export function stageStallionVerifiedBoot(sourceRoot: string, features: string) {
  const output = join(features, "verified-boot");
  cpSync(fileURLToPath(new URL("../aosp/signing/stallion", import.meta.url)), output, { recursive: true, errorOnExist: true, force: false });
  appendFileSync(join(features, "product.mk"), "PRODUCT_ALLOWED_ANDROIDMK_FILES += vendor/alphaphone/brand/image-features/verified-boot/Android.mk\n");
  const vendor = join(sourceRoot, "vendor/google_devices/stallion/proprietary");
  const files = ["vendor/etc/fstab.zuma", "vendor/etc/fstab.zumapro", "vendor_ramdisk/system/etc/fstab.zuma",
    "vendor_ramdisk/system/etc/fstab.zumapro", "recovery/system/etc/recovery.fstab"];
  for (const source of files) {
    const seen = new Set<string>();
    const table = readFileSync(join(vendor, source), "utf8").split("\n").map((line) => {
      const block = /^\s*([^#\s]+)\s/.exec(line)?.[1];
      if (block === undefined) return line;
      const part = basename(block);
      const owner = mountOwners.get(part);
      if (owner === undefined) return line;
      if (!/,avb=vbmeta(?=,|\s|$)/.test(line)) throw new Error(`Unexpected AVB mount flags for ${block} in ${source}`);
      seen.add(part);
      return line.replace(/,avb=vbmeta(?=,|\s|$)/, `,avb=${owner}`);
    });
    if (seen.size !== mountOwners.size) throw new Error(`Incomplete AVB mount table in ${source}`);
    const target = join(output, source);
    mkdirSync(dirname(target), { recursive: true });
    writeFileSync(target, table.join("\n"), { flag: "wx" });
  }
}

const productionImageFeature = (target: string) => `${target}.image_provisioning`;
const productionImageFeatureXml = (target: string) => `<?xml version="1.0" encoding="utf-8"?>\n<permissions>\n    <feature name="${productionImageFeature(target)}" version="1" />\n</permissions>\n`;

/** Installs the image provisioning feature beside the package overlay after the SDK admits the release host. */
export const writeProductionImageProvisioning = (features: string, target: string, hostValues: string) => Effect.gen(function* () {
  const { writeImageProvisioningOverlay } = yield* elizaOs();
  yield* writeImageProvisioningOverlay(features, target, { mode: "StageProduction", hostValues, ...IMAGE_PROVISIONING });
  yield* attempt(() => {
    const name = `${productionImageFeature(target)}.xml`;
    writeFileSync(join(features, "image-capabilities", name), productionImageFeatureXml(target), { flag: "wx" });
    appendFileSync(join(features, "product.mk"),
      `\nalpha_image_provisioning_dir := $(patsubst %/,%,$(dir $(lastword $(filter %/product.mk,$(MAKEFILE_LIST)))))/image-capabilities\nPRODUCT_COPY_FILES += $(alpha_image_provisioning_dir)/${name}:$(TARGET_COPY_OUT_PRODUCT)/etc/permissions/${name}\n`);
  });
});

const GESTURE_NAV_OVERLAY = "com.android.internal.systemui.navbar.gestural";
const THREE_BUTTON_NAV_OVERLAY = "com.android.internal.systemui.navbar.threebutton";
/** Android's optional default (`?=`), which `post_process_props.py` renders as `=` on integrated images and deduplicates against `branding.mk`'s explicit `=` on `native_ui=true` suite images. */
const GESTURE_NAV_OVERLAY_PROP = `ro.boot.vendor.overlay.theme?=${GESTURE_NAV_OVERLAY}`;
const KEYBOARD_OVERLAY_DIR = "aosp/branding/keyboard-overlay";
const NAVIGATION_OVERLAY_DIR = "aosp/branding/navigation-overlay";
const LATIN_IME = {
  name: "LatinIME", packageName: "com.android.inputmethod.latin", apk: "app/LatinIME/LatinIME.apk",
  keys: ["alpha_keyboard_theme_build", "alpha_keyboard_theme_v1"],
} as const;
const SYSTEM_UI_APK = "priv-app/SystemUI/SystemUI.apk";
const LAUNCHER3_APK = "priv-app/Launcher3QuickStep/Launcher3QuickStep.apk";
/** The enrolled signer also checks the original migration keys. */
const PIXEL_INPUT_MIGRATIONS = [
  LATIN_IME,
  { name: "SystemUI", packageName: "com.android.systemui", apk: SYSTEM_UI_APK, keys: ["alpha_gesture_navigation_build", "alpha_gesture_navigation_v1"] },
] as const;
const inputPaths = (apk: string) => ["product", "system", "system_ext"].map(partition => join(partition, apk));
const LATIN_IME_APKS = inputPaths(LATIN_IME.apk);
const SYSTEM_UI_APKS = inputPaths(SYSTEM_UI_APK);
const LAUNCHER3_APKS = inputPaths(LAUNCHER3_APK);
const KEYBOARD_DEFAULT_THEME_RES = "integer/config_default_keyboard_theme";
const LATIN_IME_THEME_SOURCE = "packages/inputmethods/LatinIME/java/src/com/android/inputmethod/keyboard/KeyboardTheme.java";
const LAUNCHER3_HOME_BACK_ONLY_SOURCE = "packages/apps/Launcher3/quickstep/src/com/android/quickstep/RecentsAnimationDeviceState.java";
const SYSTEM_UI_SCREENSHOT_ACTION_SOURCE = "frameworks/base/packages/SystemUI/src/com/android/systemui/screenshot/ScreenshotActionsProvider.kt";
const HOME_BACK_ONLY_RES = "bool/config_alpha_home_back_only";
const HOME_HANDLE_DARK_RES = "color/navigation_bar_home_handle_dark_color";
const HOME_HANDLE_LIGHT_RES = "color/navigation_bar_home_handle_light_color";
const SCREENSHOT_ACTION_ENABLED_RES = "bool/config_alpha_screenshot_action_enabled";
const SCREENSHOT_HANDOFF = [
  "ai.alphacompute.action.ADD_SCREENSHOT_TO_CHAT",
  "ai.alphacompute.extra.SCREENSHOT_SOURCE_PACKAGE",
  "ai.alphacompute.extra.SCREENSHOT_CLAIM",
  "ai.alphacompute.extra.SCREENSHOT_AT",
] as const;
const TRANSPARENT_COLOR = "#00000000";
const KEYBOARD_DARK_BG_RES = "color/key_background_lxx_dark";
const KEYBOARD_CONTACTS_NOTICE_RES = "string/important_notice_suggest_contact_names";
const KEYBOARD_CONTACTS_NOTICE_ENABLED = "bool/config_show_suggest_contacts_notice";
const KEYBOARD_DARK_THEME_ID = "4";
const KEYBOARD_DARK_BG_COLOR = "#ff101010";

/** Stages Alpha's minimalist dark LatinIME overlay, Home/Back-only navigation policy with transparent gesture handle, and gesture-navigation boot default (keeping 3-button available in Settings). */
export function stageKeyboardAndNavigationDefaults(features: string): void {
  copyDirectoryTreeClean(place(KEYBOARD_OVERLAY_DIR), join(features, "keyboard-overlay"));
  copyDirectoryTreeClean(place(NAVIGATION_OVERLAY_DIR), join(features, "navigation-overlay"));
  appendFileSync(
    join(features, "product.mk"),
    [
      "",
      "alpha_keyboard_overlay_dir := $(patsubst %/,%,$(dir $(lastword $(filter %/product.mk,$(MAKEFILE_LIST)))))/keyboard-overlay",
      "PRODUCT_PACKAGE_OVERLAYS += $(alpha_keyboard_overlay_dir)",
      "PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += $(alpha_keyboard_overlay_dir)",
      "alpha_navigation_overlay_dir := $(patsubst %/,%,$(dir $(lastword $(filter %/product.mk,$(MAKEFILE_LIST)))))/navigation-overlay",
      "PRODUCT_PACKAGE_OVERLAYS += $(alpha_navigation_overlay_dir)",
      "PRODUCT_ENFORCE_RRO_EXCLUDED_OVERLAYS += $(alpha_navigation_overlay_dir)",
      "PRODUCT_PACKAGES += NavigationBarModeGesturalOverlay",
      `PRODUCT_PRODUCT_PROPERTIES += ${GESTURE_NAV_OVERLAY_PROP}`,
      "",
    ].join("\n"),
  );
}

/** Writes a static RRO targeting `com.android.server.telecom.resources` so Telecom binds Alpha's InCallService and dialer class when Alpha holds `config_defaultDialer`. */
function writeTelecomOverlay(overlayDir: string, inCallClass: string, dialerClass: string): void {
  const valuesDir = join(overlayDir, "res", "values");
  mkdirSync(valuesDir, { recursive: true });
  const bp = [
    "package {",
    '    default_applicable_licenses: ["Android-Apache-2.0"],',
    "}",
    "",
    "runtime_resource_overlay {",
    `    name: "${ALPHA_TELECOM_OVERLAY_MODULE}",`,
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
    `    package="${ALPHA_TELECOM_OVERLAY_PACKAGE}">`,
    '    <application android:hasCode="false" />',
    "    <overlay",
    '        android:targetPackage="com.android.server.telecom.resources"',
    '        android:isStatic="true"',
    '        android:priority="1000" />',
    "</manifest>",
    "",
  ].join("\n");
  const configXml = [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<resources>",
    `    <string name="incall_default_class" translatable="false">${inCallClass}</string>`,
    `    <string name="dialer_default_class" translatable="false">${dialerClass}</string>`,
    "</resources>",
    "",
  ].join("\n");
  writeFileSync(join(overlayDir, "Android.bp"), bp, { flag: "wx" });
  writeFileSync(join(overlayDir, "AndroidManifest.xml"), manifestXml, { flag: "wx" });
  writeFileSync(join(valuesDir, "config.xml"), configXml, { flag: "wx" });
}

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
  writeTelecomOverlay(
    join(output, "telephony-defaults", "telecom-overlay"),
    "com.android.incallui.InCallServiceImpl",
    `${packageName}.AlphaDialPadActivity`,
  );
  appendFileSync(join(output, "product.mk"),
    `\nalpha_telephony_defaults_dir := $(patsubst %/,%,$(dir $(lastword $(filter %/product.mk,$(MAKEFILE_LIST)))))/telephony-defaults\nPRODUCT_PACKAGE_OVERLAYS += $(alpha_telephony_defaults_dir)/overlay\nPRODUCT_PACKAGES += ${ALPHA_TELECOM_OVERLAY_MODULE}\n`);
  return config;
}

const CORE_PROVISIONING_CONFIG = "core-provisioning/overlay/frameworks/base/core/res/res/values/config.xml";

/** Writes a headless Alpha Core's framework defaults for the assistant and its own Autofill service, so Launcher3 keeps Home (spec/app/image/index.md). */
function writeHeadlessCoreProvisioning(output: string, packageName: string, autofillService: string): void {
  mkdirSync(dirname(join(output, CORE_PROVISIONING_CONFIG)), { recursive: true });
  writeFileSync(join(output, CORE_PROVISIONING_CONFIG), [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<resources>",
    `    <string name="config_defaultAssistant" translatable="false">${packageName}</string>`,
    `    <string name="config_defaultAutofillService" translatable="false">${packageName}/${autofillService}</string>`,
    "</resources>",
    "",
  ].join("\n"), { flag: "wx" });
  appendFileSync(join(output, "product.mk"),
    "\nalpha_core_provisioning_dir := $(patsubst %/,%,$(dir $(lastword $(filter %/product.mk,$(MAKEFILE_LIST)))))/core-provisioning\nPRODUCT_PACKAGE_OVERLAYS += $(alpha_core_provisioning_dir)/overlay\n");
}

type XmlTreeParser = Pick<typeof ElizaOs, "parseXmlTree" | "parseAaptAttributeValue">;

const coreShapeOf = (manifestTree: string, { parseXmlTree, parseAaptAttributeValue }: XmlTreeParser): CoreShape => {
  const manifest = parseXmlTree(manifestTree, { decodeAttribute: parseAaptAttributeValue }).children.find((node) => node.name === "manifest");
  const app = manifest?.children.find((node) => node.name === "application");
  const declaresHome = app?.children.some((node) => (node.name === "activity" || node.name === "activity-alias")
    && node.children.some((filter) => filter.name === "intent-filter" && named(filter, "category", HOME)));
  return declaresHome ? "HomeCore" : "HeadlessCore";
};

/** What every stage provisions for Alpha's launcher: Home, the assistant (the Sense listener's entry on a listener image, Alpha's voice interaction otherwise), Autofill, all-files access, the phone and messages handlers, and a lock screen left to the system. */
const launcherProvisioning = (listener: boolean) => ({
  assistant: listener ? { tag: "ListenerAssistant" as const, power: true } : { tag: "LauncherAssistant" as const },
  requires: { autofill: true, allFilesAccess: true },
  telephonyRoles: true,
  lockScreen: "SystemOwnsLockScreen" as const,
});

/** Writes, beside a staged launcher, the image feature, its notification, Do Not Disturb and power-save access, and Android's default dialer and SMS app unless native telephony owns those roles. */
const writeLauncherPolicy = (
  features: string,
  packageName: string,
  tree: string,
  options: { readonly telephonyDefaults?: boolean } = {},
) => Effect.gen(function* () {
  const { writeImageCapability, writeLauncherAccess } = yield* elizaOs();
  yield* writeImageCapability(features, packageName);
  yield* writeLauncherAccess(features, packageName, tree, { listener: `${packageName}.AlphaNotificationListener`, dndAccess: true, powerSaveExempt: true });
  if (options.telephonyDefaults ?? true) yield* attempt(() => writeTelephonyDefaults(features, packageName));
});

const IMAGE_SDK = 36;
const FRAMEWORK_RES = "system/framework/framework-res.apk";
const SETTINGS_PROVIDER = "system/priv-app/SettingsProvider/SettingsProvider.apk";
const LOCATION_MODE = "integer/def_location_mode";

const hasStagedNativeSuite = (staged: string): boolean => NATIVE_SUITE_MARKERS.some((rel) => existsSync(join(staged, rel)));

/** Verifies a staged native-UI suite names only Alpha's native Phone and Messages apps as Android's default dialer and SMS apps. */
function stagedNativeTelephonyProblems(staged: string): string[] {
  const uncommented = walkFiles(staged)
    .filter((file) => file.endsWith(".xml"))
    .map((file) => readFileSync(file, "utf8").replace(/<!--[\s\S]*?-->/g, ""));
  const problems: string[] = [];
  for (const { key, expected } of NATIVE_TELEPHONY_DEFAULTS) {
    const pattern = new RegExp(`<string name="${key}"[^>]*>([^<]*)</string>`, "g");
    const values = uncommented.flatMap((text) => [...text.matchAll(pattern)].map(([, value = ""]) => value.trim()));
    if (values.length === 0) problems.push(`the staged native-UI suite is missing ${key} (${expected})`);
    else if (values.some((value) => value !== expected)) problems.push(`the staged native-UI suite sets ${key} to ${JSON.stringify(values)}, expected only ${expected}`);
  }
  return problems;
}

/** Eliza's check of a staged launcher with Alpha's policy, every access an Alpha image gives and installing other apps left to the owner, and Alpha's own allow-list and first-boot grants (spec/app/image/index.md). */
const alphaLauncherHoldings = (options: { readonly staged: string; readonly apk: string; readonly aospSource: string; readonly aapt: string; readonly packageName: string; readonly core: CoreShape; readonly nativeSuite?: boolean }) => Effect.gen(function* () {
  const { launcherHoldings } = yield* elizaOs();
  const { core, nativeSuite = false, ...launcher } = options;
  const holdings = yield* launcherHoldings({ ...launcher, imageSdk: IMAGE_SDK, policy: { ownersChoices: [...ownersChoices], required: [...coreAccess(core, nativeSuite)] } });
  const alphas = launcherProblems({ held: holdings.problems.length === 0, allowList: [...holdings.allowList], grants: [...holdings.grants] }).filter((problem) => problem !== "HoldingRefused");
  const nativeTelephony = core === "HeadlessCore" && nativeSuite ? yield* attempt(() => stagedNativeTelephonyProblems(launcher.staged)) : [];
  return { ...holdings, problems: [...holdings.problems, ...alphas, ...nativeTelephony] };
});

/** What the built product gives Alpha: eliza's check of the launcher's install and framework defaults after every overlay, native telephony role defaults where staged, and location on by default. */
const builtLauncherProblems = (options: { readonly staged: string; readonly out: string; readonly apk: string; readonly aospSource: string; readonly aapt2: string; readonly launcher: Launcher; readonly core: CoreShape; readonly nativeSuite?: boolean }) => Effect.gen(function* () {
  const { appliedResources, builtLauncher } = yield* elizaOs();
  const { staged, out, apk, aospSource, aapt2, launcher, core, nativeSuite = false } = options;
  const built = yield* builtLauncher({ out, apk, aapt2, moduleName: launcher.moduleName, packageName: launcher.packageName, required: [...coreAccess(core, nativeSuite)] });
  const nativeTelephonyProblems: string[] = [];
  if (core === "HeadlessCore" && nativeSuite) {
    const read = yield* appliedResources({ out, aapt2, target: "android", base: FRAMEWORK_RES, resources: NATIVE_TELEPHONY_DEFAULTS.map((entry) => entry.resource) });
    for (const { resource, expected } of NATIVE_TELEPHONY_DEFAULTS) {
      const found = read.applied[resource];
      const value = found?.layers.at(-1)?.value ?? found?.base ?? "";
      const from = found?.layers.at(-1)?.overlay ?? FRAMEWORK_RES;
      if (value !== expected) nativeTelephonyProblems.push(`the built product's ${resource} is "${value}" from ${from}, not ${expected}`);
    }
  }
  const settings = yield* appliedResources({ out, aapt2, target: "com.android.providers.settings", base: SETTINGS_PROVIDER, resources: [LOCATION_MODE] });
  const location = settings.applied[LOCATION_MODE];
  const mode = location?.layers.at(-1)?.value ?? location?.base;
  const said = (problem: (typeof built.problems)[number]) => {
    switch (problem.tag) {
      case "LauncherNotInstalled": return `the built product has not the staged launcher at /product/priv-app/${launcher.moduleName}`;
      case "OverlayOrderUnread": return `the built product orders its overlays by ${built.unread.join(", ")}, which the check does not read`;
      case "DefaultLost": {
        const lost = built.defaults.find((entry) => entry.held === problem.held);
        return `the built product's ${lost?.resource ?? problem.held} is "${lost?.value ?? ""}" from ${lost?.from ?? "nowhere"}, not Alpha`;
      }
    }
  };
  const name = `${productionImageFeature(launcher.packageName)}.xml`;
  const features = join(staged, "brand/image-features");
  const makefile = join(features, "product.mk");
  const provisioned = existsSync(makefile) && readFileSync(makefile, "utf8").split("\n").includes(`PRODUCT_PACKAGES += ${IMAGE_PROVISIONING.module}`);
  const declaration = join(features, "image-capabilities/AndroidManifest.xml");
  const overlay = join(out, "product/overlay", `${IMAGE_PROVISIONING.module}.apk`);
  const markers = [join(features, "image-capabilities", name), join(out, "product/etc/permissions", name)];
  const policyMatches = [declaration, overlay].every((file) => existsSync(file) === provisioned)
    && markers.every((file) => existsSync(file) === provisioned && (!provisioned || readFileSync(file, "utf8") === productionImageFeatureXml(launcher.packageName)));
  const home = yield* builtHomeProblems(out, aapt2, launcher.packageName, core);
  const pixel = existsSync(join(staged, "physical-product.json"));
  const uxDefaults = yield* (pixel ? pixelInputProblems(out, aapt2)
    : builtKeyboardAndNavigationProblems(
      out,
      aapt2,
      yield* attempt(() => readsDefaultKeyboardTheme(aospSource)),
      yield* attempt(() => readsHomeBackOnly(aospSource)),
      yield* attempt(() => readsScreenshotAction(aospSource)),
    ));
  return [...built.problems.map(said), ...nativeTelephonyProblems, ...(mode === "3" ? [] : [`SettingsProvider def_location_mode is ${mode ?? "unread"}, not 3 (on)`]), ...(policyMatches ? [] : ["the built product's image provisioning feature differs from the staged policy"]), ...home, ...uxDefaults];
});

/** Whether the source's LatinIME selects its theme from `config_default_keyboard_theme`, which only `alpha-latinime-default-theme.patch` makes it do. */
const readsDefaultKeyboardTheme = (aospSource: string) => {
  const file = join(aospSource, LATIN_IME_THEME_SOURCE);
  return existsSync(file) && readFileSync(file, "utf8").includes("R.integer.config_default_keyboard_theme");
};

/** Whether the source's Launcher3 enforces `config_alpha_home_back_only`, which `alpha-launcher3-home-back-only.patch` wires. */
const readsHomeBackOnly = (aospSource: string) => {
  const file = join(aospSource, LAUNCHER3_HOME_BACK_ONLY_SOURCE);
  return existsSync(file) && readFileSync(file, "utf8").includes("R.bool.config_alpha_home_back_only");
};

/** Whether the source's SystemUI checks `config_alpha_screenshot_action_enabled`, which `alpha-screenshot-action.patch` wires. */
const readsScreenshotAction = (aospSource: string) => {
  const file = join(aospSource, SYSTEM_UI_SCREENSHOT_ACTION_SOURCE);
  return existsSync(file) && readFileSync(file, "utf8").includes("R.bool.config_alpha_screenshot_action_enabled");
};

/** Checks the packaged keyboard resources and the Android navigation defaults selected by the image. */
const builtKeyboardAndNavigationProblems = (out: string, aapt2: string, defaultThemeRead: boolean, homeBackOnlyRead: boolean, screenshotActionRead: boolean) => Effect.gen(function* () {
  const os = yield* elizaOs();
  const problems: string[] = [];
  const propFile = ["product/etc/build.prop", "product/build.prop"].map((rel) => join(out, rel)).find((file) => existsSync(file));
  if (propFile === undefined) {
    problems.push("the built product has no product/etc/build.prop declaring ro.boot.vendor.overlay.theme");
  } else {
    const entries = (yield* attempt(() => readFileSync(propFile, "utf8")))
      .split(/\r?\n/)
      .map((line) => line.trim())
      .filter((line) => line.startsWith("ro.boot.vendor.overlay.theme="))
      .map((line) => line.slice("ro.boot.vendor.overlay.theme=".length).split(";").map((item) => item.trim()).filter(Boolean));
    const effective = entries.at(-1) ?? [];
    if (entries.length !== 1 || !effective.includes(GESTURE_NAV_OVERLAY) || effective.includes(THREE_BUTTON_NAV_OVERLAY)) {
      problems.push(`product build.prop ro.boot.vendor.overlay.theme is ${entries.length === 0 ? "missing" : JSON.stringify(entries.map((row) => row.join(";")))}, expected ${GESTURE_NAV_OVERLAY}`);
    }
  }
  const gestureApk = join(out, "product/overlay/NavigationBarModeGestural/NavigationBarModeGesturalOverlay.apk");
  if (!existsSync(gestureApk)) {
    problems.push("the gestural navigation overlay APK is missing from the product image");
  } else {
    const manifest = yield* attempt(() => compiledManifest(aapt2, gestureApk, os));
    const overlay = manifest?.children.find((node) => node.name === "overlay");
    const table = yield* attempt(() => execFileSync(aapt2, ["dump", "resources", gestureApk], { encoding: "utf8" }));
    if (manifest?.attrs.package !== GESTURE_NAV_OVERLAY || overlay?.attrs.targetPackage !== "android"
      || overlay.attrs.category !== "com.android.internal.navigation_bar_mode"
      || !/^\s*resource 0x[\da-f]+ integer\/config_navBarInteractionMode[^\n]*\n\s*\(\) 2\s*$/m.test(table)) {
      problems.push("the product's gestural overlay must select Android navigation mode 2");
    }
  }
  const latinIme = LATIN_IME_APKS.find((rel) => existsSync(join(out, rel)));
  if (latinIme === undefined) {
    problems.push(`the built product has no LatinIME.apk at ${LATIN_IME_APKS.join(" or ")}`);
  } else {
    const keyboard = yield* os.appliedResources({
      out, aapt2, target: LATIN_IME.packageName, base: latinIme,
      resources: [KEYBOARD_DEFAULT_THEME_RES, KEYBOARD_DARK_BG_RES, KEYBOARD_CONTACTS_NOTICE_RES, KEYBOARD_CONTACTS_NOTICE_ENABLED],
    });
    const themeEntry = keyboard.applied[KEYBOARD_DEFAULT_THEME_RES];
    const theme = themeEntry?.layers.at(-1)?.value ?? themeEntry?.base;
    if (defaultThemeRead && theme !== KEYBOARD_DARK_THEME_ID) {
      problems.push(`LatinIME ${KEYBOARD_DEFAULT_THEME_RES} is ${theme ?? "unread"}, not ${KEYBOARD_DARK_THEME_ID} (Alpha dark)`);
    }
    const bgEntry = keyboard.applied[KEYBOARD_DARK_BG_RES];
    const bg = bgEntry?.layers.at(-1)?.value ?? bgEntry?.base;
    if (bg?.toLowerCase() !== KEYBOARD_DARK_BG_COLOR) {
      problems.push(`LatinIME ${KEYBOARD_DARK_BG_RES} is ${bg ?? "unread"}, not ${KEYBOARD_DARK_BG_COLOR} (Alpha minimalist dark keyboard)`);
    }
    const noticeEntry = keyboard.applied[KEYBOARD_CONTACTS_NOTICE_RES];
    const showNotice = keyboard.applied[KEYBOARD_CONTACTS_NOTICE_ENABLED];
    if (defaultThemeRead && (showNotice?.layers.at(-1)?.value ?? showNotice?.base) !== "false") {
      problems.push("LatinIME must disable the contact-name banner for every locale");
    }
    const notice = noticeEntry?.layers.at(-1)?.value ?? noticeEntry?.base;
    if (notice !== "") {
      problems.push(`LatinIME ${KEYBOARD_CONTACTS_NOTICE_RES} is ${JSON.stringify(notice ?? "unread")}, not "" (suppressed first-boot banner)`);
    }
  }
  const launcher3 = LAUNCHER3_APKS.find((rel) => existsSync(join(out, rel)));
  if (homeBackOnlyRead && launcher3 !== undefined) {
    const nav = yield* os.appliedResources({
      out, aapt2, target: STOCK_LAUNCHER3, base: launcher3,
      resources: [HOME_BACK_ONLY_RES],
    });
    const homeBackEntry = nav.applied[HOME_BACK_ONLY_RES];
    const homeBack = homeBackEntry?.layers.at(-1)?.value ?? homeBackEntry?.base;
    if (homeBack !== "true") {
      problems.push(`Launcher3 ${HOME_BACK_ONLY_RES} is ${homeBack ?? "unread"}, not true (Monolithic Home/Back-only gestures)`);
    }
  }
  const systemUis = SYSTEM_UI_APKS.filter((rel) => existsSync(join(out, rel)));
  if (screenshotActionRead && systemUis.length !== 1) {
    problems.push("The screenshot handoff needs exactly one SystemUI package");
    return problems;
  }
  const [systemUi] = systemUis;
  if (systemUi !== undefined) {
    const handle = yield* os.appliedResources({
      out, aapt2, target: "com.android.systemui", base: systemUi,
      resources: [HOME_HANDLE_DARK_RES, HOME_HANDLE_LIGHT_RES, SCREENSHOT_ACTION_ENABLED_RES],
    });
    for (const key of [HOME_HANDLE_DARK_RES, HOME_HANDLE_LIGHT_RES] as const) {
      const entry = handle.applied[key];
      const value = entry?.layers.at(-1)?.value ?? entry?.base;
      if (value !== undefined && value.toLowerCase() !== TRANSPARENT_COLOR) {
        problems.push(`SystemUI ${key} is ${value}, not ${TRANSPARENT_COLOR} (hidden gesture pill)`);
      }
    }
    if (screenshotActionRead) {
      const actionEntry = handle.applied[SCREENSHOT_ACTION_ENABLED_RES];
      const actionEnabled = actionEntry?.layers.at(-1)?.value ?? actionEntry?.base;
      if (actionEnabled !== "true") {
        problems.push(`SystemUI ${SCREENSHOT_ACTION_ENABLED_RES} is ${actionEnabled ?? "unread"}, not true (screenshot Add to chat action)`);
      } else {
        const missing = yield* attempt(() => missingDexString(join(out, systemUi), SCREENSHOT_HANDOFF));
        if (missing) problems.push(`SystemUI is missing its screenshot handoff (${missing})`);
      }
    }
  }
  return problems;
});

/** Checks short ASCII DEX strings with a one-byte length and a zero terminator. */
function missingDexString(apk: string, keys: readonly [string, ...string[]]) {
  const dex = execFileSync("unzip", ["-Z1", apk], { encoding: "utf8", maxBuffer: 8 << 20 })
    .split("\n").filter(name => /^classes\d*\.dex$/.test(name));
  const names = new Set(dex);
  if (!dex.every((_, i) => names.has(i === 0 ? "classes.dex" : `classes${i + 1}.dex`))) return keys[0];
  const missing = new Map(keys.map(key => [key, Buffer.concat([Buffer.of(key.length), Buffer.from(key), Buffer.of(0)])] as const));
  for (const name of dex) {
    const bytes = execFileSync("unzip", ["-p", apk, name], { maxBuffer: 128 << 20 });
    if (bytes.toString("latin1", 0, 4) !== "dex\n" || bytes[7] !== 0) continue;
    for (const [key, literal] of missing) if (bytes.includes(literal)) missing.delete(key);
    if (!missing.size) break;
  }
  return keys.find(key => missing.has(key));
}

const pixelInputProblems = (out: string, aapt2: string) => Effect.gen(function* () {
  const os = yield* elizaOs();
  const problems = yield* builtKeyboardAndNavigationProblems(out, aapt2, true, true, true);
  return yield* attempt(() => {
    for (const migration of PIXEL_INPUT_MIGRATIONS) {
      const files = inputPaths(migration.apk).map(file => join(out, file)).filter(file => existsSync(file));
      const [apk] = files;
      if (!apk || files.length !== 1) {
        problems.push(`Pixel image must have exactly one ${migration.name}`);
        continue;
      }
      const manifest = compiledManifest(aapt2, apk, os);
      const app = manifest?.children.find(node => node.name === "application");
      if (manifest?.attrs.package !== migration.packageName || manifest.attrs.split || !app || app.attrs.enabled === "false" || app.attrs.hasCode === "false") {
        problems.push(`Pixel ${migration.name} must be the enabled ${migration.packageName} package`);
        continue;
      }
      const missing = missingDexString(apk, migration.keys);
      if (missing) {
        problems.push(`Pixel ${migration.name} is missing its settings migration (${missing})`);
      }
    }
    return problems;
  });
});

const APP_PARTITIONS = ["system", "system_ext", "product", "vendor", "odm"];
const STOCK_LAUNCHER3 = "com.android.launcher3";
const PROVISION_HOME = "com.android.provision/com.android.provision.DefaultActivity";
const MAIN = "android.intent.action.MAIN";
const HOME = "android.intent.category.HOME";
const DEFAULT = "android.intent.category.DEFAULT";
const SETUP = "android.intent.category.SETUP_WIZARD";
const SETTINGS = "android.settings.SETTINGS";
type ManifestElement = ReturnType<typeof ElizaOs.parseXmlTree>;

function compiledManifest(aapt2: string, apk: string, { parseXmlTree, parseAaptAttributeValue }: XmlTreeParser) {
  const tree = execFileSync(aapt2, ["dump", "xmltree", "--file", "AndroidManifest.xml", apk], { encoding: "utf8", maxBuffer: 64 * 1024 * 1024 });
  return parseXmlTree(tree, { decodeAttribute: parseAaptAttributeValue }).children.find((node) => node.name === "manifest");
}

const named = (filter: ManifestElement, tag: string, name: string) =>
  filter.children.some((child) => child.name === tag && child.attrs.name === name);

const homeFilter = (filter: ManifestElement) =>
  filter.name === "intent-filter" && named(filter, "action", MAIN) && named(filter, "category", HOME) && named(filter, "category", DEFAULT);

const componentName = (pkg: string, name: string) =>
  `${pkg}/${name.startsWith(".") ? pkg + name : name.includes(".") ? name : `${pkg}.${name}`}`;

function* partitionApps(root: string) {
  for (const kind of ["app", "priv-app"]) {
    const directory = join(root, kind);
    if (!existsSync(directory)) continue;
    for (const module of readdirSync(directory, { withFileTypes: true })) {
      const location = join(directory, module.name);
      const apks = module.isDirectory() ? readdirSync(location).filter((file) => file.endsWith(".apk")).map((file) => join(location, file))
        : module.name.endsWith(".apk") ? [location] : [];
      for (const apk of apks) yield { apk, privileged: kind === "priv-app" };
    }
  }
}

function* productApps(out: string, aapt2: string) {
  const partitions = APP_PARTITIONS.filter((name) => existsSync(join(out, name)));
  let packaged = false;
  for (const partition of partitions) {
    const root = join(out, partition);
    yield* partitionApps(root);
    const modules = join(root, "apex");
    if (!existsSync(modules)) continue;
    for (const entry of readdirSync(modules, { withFileTypes: true })) {
      if (entry.isDirectory()) yield* partitionApps(join(modules, entry.name));
      else if (/\.c?apex$/.test(entry.name)) packaged = true;
    }
  }
  if (!packaged) return;
  const activated = mkdtempSync(join(tmpdir(), "alpha-home-apex-"));
  try {
    const activator = aapt2.includes("/") ? join(dirname(aapt2), "apexd_host") : "apexd_host";
    execFileSync(activator, ["--apex_path", activated, ...partitions.flatMap((name) => [`--${name}_path`, resolve(out, name)])]);
    for (const module of readdirSync(activated, { withFileTypes: true })) {
      if (module.isDirectory()) yield* partitionApps(join(activated, module.name));
    }
  } finally {
    rmSync(activated, { recursive: true, force: true });
  }
}

/** Reads the two empty-data intents used by Android's Home role from the installed manifests. */
const builtHomeProblems = (out: string, aapt2: string, packageName: string, core: CoreShape) => Effect.gen(function* () {
  const os = yield* elizaOs();
  return yield* attempt(() => {
    const homes = new Map<string, { pkg: string; candidate: HomeCandidate }>();
    const settings = new Map<string, { pkg: string; exported: boolean }>();
    const problems: string[] = [];
    for (const { apk, privileged } of productApps(out, aapt2)) {
      const manifest = compiledManifest(aapt2, apk, os);
    const pkg = manifest?.attrs.package;
    const app = manifest?.children.find((node) => node.name === "application");
    if (!pkg) {
      problems.push(`cannot read the installed package name in ${apk}`);
      continue;
    }
    if (!app || app.attrs.enabled === "false") continue;
    for (const activity of app.children.filter((node) => node.name === "activity" || node.name === "activity-alias")) {
      if (activity.attrs.enabled === "false") continue;
      const component = componentName(pkg, activity.attrs.name ?? "");
      const unsupported = (field: string) => problems.push(`cannot resolve ${component} for Home: ${field}`);
      for (const filter of activity.children.filter((node) => node.name === "intent-filter")) {
        const isHome = homeFilter(filter);
        const isSettings = named(filter, "action", SETTINGS) && named(filter, "category", DEFAULT);
        if (!isHome && !isSettings) continue;
        const data = filter.children.filter((child) => child.name === "data");
        if (data.some((child) => child.attrs.scheme || child.attrs.mimeType)) continue;
        if (data.some((child) => child.attrs.mimeGroup) || filter.children.some((child) => child.name === "uri-relative-filter-group")) {
          unsupported("conditional intent data");
          continue;
        }
        if (manifest?.attrs.split || !activity.attrs.name || [app, activity, filter].some((node) => node.attrs.featureFlag !== undefined)
          || [app, activity].some((node) => node.attrs.enabled !== undefined && node.attrs.enabled !== "true")
          || (activity.attrs.exported !== "true" && activity.attrs.exported !== "false")) {
          unsupported("split component or unresolved activity name, enabled state, feature flag or exported state");
          continue;
        }
        const exported = activity.attrs.exported === "true";
        if (isSettings) settings.set(component, { pkg, exported });
        if (!isHome) continue;
        const raw = filter.attrs.priority ?? "0";
        const priority = Number(raw);
        if (!/^-?\d+$/.test(raw) || !Number.isInteger(priority) || priority <= -2147483648 || priority > 2147483647
          || (priority > 0 && component !== PROVISION_HOME && filter.children.some((child) => child.name === "action" && ["android.intent.action.SEND", "android.intent.action.SENDTO", "android.intent.action.SEND_MULTIPLE", "android.intent.action.VIEW"].includes(child.attrs.name ?? "")))) {
          unsupported(`unsupported Home filter priority ${raw}`);
          continue;
        }
        const effective = privileged ? priority : Math.min(priority, 0);
        if (component === PROVISION_HOME && (!named(filter, "category", SETUP) || activity.name !== "activity")) {
          unsupported("Provision's Home is not its setup activity");
          continue;
        }
        const owner = component === PROVISION_HOME ? "ProvisionHome" : pkg === packageName ? "CoreHome" : pkg === STOCK_LAUNCHER3 ? "StockLauncher3" : "OtherHome";
        const prior = homes.get(component);
        if (prior !== undefined && prior.candidate.priority !== effective) unsupported("matching filters have different effective priorities");
        homes.set(component, { pkg, candidate: { owner, exported, priority: effective } });
      }
    }
  }
  const [handler] = settings.values();
  if (settings.size !== 1 || !handler?.exported) problems.push(`cannot identify the unique exported Settings handler: ${[...settings.keys()].join(", ") || "none"}`);
  if (problems.length) return problems;
  const eligible = [...homes].filter(([, { pkg }]) => pkg !== handler?.pkg);
  const candidates = eligible.map(([, { candidate }]) => candidate);
  const observed = eligible.map(([component, { candidate }]) => `${component} priority ${candidate.priority}`).join(", ") || "no Home activity";
  // spec/app/image/index.md, "Story: Start a fresh phone with nothing to allow"
  if (!homeFallsTo(candidates, "ProvisionHome")) problems.push(`before setup the built product's Home would not fall to Provision alone: ${observed}`);
  if (!homeFallsTo(homeAfterSetup(candidates), expectedHome(core))) problems.push(`after setup the built product's Home would not fall to ${expectedHome(core)} alone: ${observed}`);
  return problems;
  });
});

/** Refuses a stage whose launcher would not be a privileged product app holding everything it asks for. */
const refuseUnheldLauncher = (staged: string, apk: string, aospSource: string, aapt: string, packageName: string, core: CoreShape = "HomeCore", nativeSuite = false) => Effect.gen(function* () {
  const report = yield* alphaLauncherHoldings({ staged, apk, aospSource, aapt, packageName, core, nativeSuite });
  if (report.problems.length) return yield* new StageRefused({ problems: report.problems, message: `Refusing the staged launcher: ${report.problems.join(", ")}` });
  return report;
});

const launcherCheck = (argv: readonly string[]) => Effect.gen(function* () {
  const found = yield* attempt(() => flags(argv, { valued: ["staged", "apk", "aosp-source", "out", "aapt", "aapt2"] }));
  const [staged = "", apk = "", aospSource = ""] = yield* attempt(() => required(found, "staged", "apk", "aosp-source"));
  const launcher = yield* launcherOf("Pixel10a");
  const aapt = found.values.aapt ?? "aapt";
  const core = existsSync(join(staged, SUITE_LAUNCHER_POLICY_DIR, CORE_PROVISIONING_CONFIG))
    ? yield* Effect.gen(function* () {
      const os = yield* elizaOs();
      return coreShapeOf(yield* os.aaptManifestTree(apk, { aapt }), os);
    })
    : "HomeCore";
  const nativeSuite = hasStagedNativeSuite(staged);
  const report = yield* alphaLauncherHoldings({ staged, apk, aospSource, aapt, packageName: launcher.packageName, core, nativeSuite });
  const out = found.values.out;
  const built = out === undefined ? [] : yield* builtLauncherProblems({ staged, out, apk, aospSource, aapt2: found.values.aapt2 ?? "aapt2", launcher, core, nativeSuite });
  const problems = [...report.problems, ...built];
  if (problems.length) return yield* new StageRefused({ problems, message: `The launcher would not hold everything it asks for: ${problems.join("; ")}` });
  return { ...report, built: out !== undefined, claims: "staging and build-tree evidence only: not a boot, roles granted on a device or acceptance" };
});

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
  const { otaMain } = yield* elizaOs();
  return yield* otaMain(otaArguments(argv));
});

const verify = (argv: readonly string[]) => Effect.gen(function* () {
  const found = yield* attempt(() => flags(argv, { valued: ["target", "serial", "user", "expected", "adb", "out"] }));
  const [target = "", serial = "", user = "", expectedFile = ""] = yield* attempt(() => required(found, "target", "serial", "user", "expected"));
  if (target !== "pixel10a" && target !== "cuttlefish") return yield* new UsageError({ message: "--target must be pixel10a or cuttlefish" });
  const expected = yield* attempt((): unknown => JSON.parse(readFileSync(expectedFile, "utf8")));
  const { verifyImage } = yield* elizaOs();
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

/** Uses the image build identity to select the reviewed fleet or private qualification ledger. */
async function verifyPixelSigningUpdater(archive: string) {
  const props = execFileSync("unzip", ["-p", resolve(archive), "SYSTEM/build.prop"], { encoding: "utf8", maxBuffer: 1 << 20 });
  const ids = [...props.matchAll(/^ro\.build\.version\.incremental=([^\s]+)$/gm)];
  if (ids.length !== 1) throw new Error("Missing or ambiguous Pixel build number");
  const reviewed = /^alpha\.qual\.[1-9]\d*\.[1-9]\d*$/.test(ids[0]?.[1] ?? "") ? reviewedPixelQualification(app) : reviewedPixelEnrollment(app);
  return checkImageUpdater(archive, { ...reviewed, product: Os.pinned.product, device: Os.pinned.device });
}

const verifyPixelSigningInputs = (archive: string) => Effect.gen(function* () {
  yield* verifyArchiveInputDefaults(archive, resolveAapt2Path() ?? "aapt2");
  return yield* Effect.tryPromise({ try: () => verifyPixelSigningUpdater(archive), catch: cause => new InputUnreadable({ message: String(cause) }) });
});

const signInputCheck = (argv: readonly string[]) => Effect.gen(function* () {
  const [archive = ""] = yield* attempt(() => required(flags(argv, { valued: ["target-files"] }), "target-files"));
  return yield* verifyPixelSigningInputs(archive);
});

const sign = (argv: readonly string[]) => Effect.gen(function* () {
  const signer = yield* attempt(() => json(RELEASE_SIGNER));
  if (!signerRecordAdmitted({ rotation: typeof signer === "object" && signer !== null && Object.hasOwn(signer, "apkSigningRotation") }))
    return yield* new UsageError({ message: `${RELEASE_SIGNER} still has apkSigningRotation; Alpha signs with one key. Delete the apkSigningRotation object.` });
  const sources = keyManifest.keys.flatMap((key) => (key.apkSources ?? []).map((source) => ({ ...source, role: key.name })));
  const apkSourceCertificateSha256 = Object.fromEntries(sources.map((entry) => [entry.source, entry.certificateSha256]));
  const alpha = { descriptor: place(RELEASE), product: place(PRODUCTS.Pixel10a), channel: place(CHANNEL), keyManifest: place(KEY_MANIFEST), apkSourceCertificateSha256 };
  const { request, switches } = yield* attempt(() => requestOf(argv, ["dry-run"], Object.keys(alpha)));
  const { signRelease, signReleaseRequest } = yield* elizaOs();
  const options = yield* signReleaseRequest({ ...request, ...alpha }, switches.has("dry-run"));
  const remapped = sources.find(({ source, role }) => Object.hasOwn(options.keyMap, source) && options.keyMap[source] !== role);
  if (remapped) return yield* new UsageError({ message: `Pixel APK source ${remapped.source} must use its enrolled ${remapped.role} identity` });
  yield* verifyPixelSigningInputs(options.targetFiles);
  return yield* signRelease(options);
});

const record = (argv: readonly string[]) => Effect.gen(function* () {
  const { request } = yield* attempt(() => requestOf(argv, [], ["channel"]));
  const { writeReleaseRecord } = yield* elizaOs();
  return yield* writeReleaseRecord({ ...request, channel: place(CHANNEL) });
});

const keys = (argv: readonly string[]) => Effect.gen(function* () {
  const [command, ...rest] = argv;
  switch (command) {
    case "generate": {
      const { generate, parseArgs } = yield* elizaOs();
      const options = yield* Effect.mapError(parseArgs(rest.includes("--manifest") ? rest : [...rest, "--manifest", place(KEY_MANIFEST)]), (failure) => new UsageError({ message: failure.reason }));
      return yield* generate(options);
    }
    case "decrypt": {
      const found = yield* attempt(() => flags(rest, { valued: ["input", "output", "passphrase-file", "only"] }));
      const [input = "", output = "", passphraseFile = ""] = yield* attempt(() => required(found, "input", "output", "passphrase-file"));
      const { decrypt } = yield* elizaOs();
      return yield* decrypt({ input, output, passphraseFile, ...(found.values.only === undefined ? {} : { only: found.values.only }) });
    }
    default:
      return yield* new UsageError({ message: `keys takes generate or decrypt, not ${command ?? "nothing"}` });
  }
});

const enroll = (argv: readonly string[]) => Effect.gen(function* () {
  const found = yield* attempt(() => flags(argv, { valued: ["checkout", "certificate", "product-makefile-sha256", "receipt", "purpose"], switches: ["execute"] }));
  const [checkout = "", certificate = "", productMakefileSha256 = "", receipt = ""] = yield* attempt(() => required(found, "checkout", "certificate", "product-makefile-sha256", "receipt"));
  if (found.values.purpose !== undefined && found.values.purpose !== "qualification") return yield* new UsageError({ message: "--purpose accepts qualification" });
  const reviewed = yield* attempt(() => found.values.purpose === "qualification" ? reviewedPixelQualification(app) : reviewedPixelEnrollment(app));
  if (productMakefileSha256 !== reviewed.productMakefileSha256) {
    return yield* new UsageError({ message: "The Pixel enrollment applies to a different staged product makefile" });
  }
  return yield* applyReviewedPixelEnrollment(checkout, certificate, reviewed, receipt, found.switches.has("execute"));
});

const applyReviewedPixelEnrollment = (checkout: string, certificate: string, reviewed: ReturnType<typeof reviewedPixelEnrollment>, receipt: string, execute: boolean) => Effect.gen(function* () {
  const { enrollUpdater } = yield* elizaOs();
  const channel = { manifestUrl: reviewed.manifestUrl, hosts: reviewed.hosts, product: Os.pinned.product,
    device: Os.pinned.device, otaCertificateSha256: reviewed.certificateSha256 };
  return yield* enrollUpdater({ checkout, descriptor: place(PRODUCTS.Pixel10a), channel, certificate,
    productMakefileSha256: reviewed.productMakefileSha256, receipt, execute });
});

const GATES: Readonly<Record<string, Os.Gate>> = {
  "signed-image": "SignedImage", "channel": "ChannelGate", "trust": "Trust", "selinux": "Selinux", "engine": "Engine",
  "physical-recovery": "PhysicalRecovery", "cache-retention": "CacheRetention", "candidate-recovery": "CandidateRecovery",
};
const DRILLS: Readonly<Record<string, Os.Drill>> = {
  "signed-update": "SignedUpdate", "interrupted-update": "InterruptedUpdate", "compatible-rollback": "CompatibleRollback", "stock-recovery": "StockRecovery",
};

/** Binds the public updater profile to the actual product channel and enrolled signing identities. */
function enrolledProfile(root: string = app): Os.Profile {
  const channel = Schema.decodeUnknownSync(Schema.Struct({ product: Schema.String, device: Schema.String,
    otaCertificateSha256: Schema.String, avbPublicKeySha256: Schema.String, downgradeAllowed: Schema.Boolean,
  }))(JSON.parse(readFileSync(join(root, CHANNEL), "utf8")));
  return { ...Os.pinned, product: channel.product, device: channel.device, certificate: channel.otaCertificateSha256,
    avb: channel.avbPublicKeySha256, downgrade: channel.downgradeAllowed };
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
function reviewedEvidence(root: string, reference: typeof reviewFile.Type) {
  const file = join(root, reference.file);
  if (sha256File(file) !== reference.sha256) throw new UsageError({ message: `The reviewed enrollment file changed: ${reference.file}` });
  return file;
}

const executionId = Schema.String.check(Schema.isPattern(/^[1-9][0-9]{0,24}$/));
const sha1 = Schema.String.check(Schema.isPattern(/^[a-f0-9]{40}$/));
const positiveBytes = Schema.Number.check(Schema.isInt(), Schema.isGreaterThan(0));
const objectRef = Schema.Struct({ bucket: Schema.String, object: Schema.String, generation: executionId, bytes: positiveBytes, sha256: reviewDigest });
const protectedFile = Schema.Struct({ review: reviewFile, stored: objectRef });
const attemptOwner = Schema.Struct({ run: executionId, attempt: executionId, signAttempt: executionId, controllerCommit: sha1 });
const protectedSigning = Schema.Struct({ ...attemptOwner.fields, receipt: protectedFile });
const sourceIdentity = Schema.Struct({
  recordSha256: reviewDigest, otaSha256: reviewDigest, signedTargetsSha256: reviewDigest, fingerprint: Schema.String, payloadSha256: reviewDigest,
});
const historicalPacket = Schema.Struct({
  schema: Schema.Literal("alpha-pixel-historical-qualification/v1"), signer: protectedSigning, incrementalRecord: reviewFile,
  verification: reviewFile, publishedRelease: reviewFile,
  fullDrills: Schema.optionalKey(Schema.Struct({ correctedRecovery: reviewFile, compilerReceipt: protectedFile, cable: reviewFile, unattended: reviewFile })),
});
const bootReading = Schema.Struct({
  tag: Schema.Literal("OnAndroid"), device: Schema.Literal("stallion"), fingerprint: Schema.String,
  slot: Schema.Literals(["SlotA", "SlotB"]), selinux: Schema.Literal("Enforcing"), flashLocked: Schema.Boolean,
  verifiedBoot: Schema.Struct({ tag: Schema.Literal("BootRead"), booted: Schema.Literals(["Orange", "Yellow", "Green"]) }),
});
const fallbackSlots = Schema.Struct({ currentSlot: Schema.Literals(["SlotA", "SlotB"]), updatedUnconfirmed: Schema.Literal(true),
  originalBootable: Schema.Literal(true), snapshot: Schema.Literal("Snapshotted") });
const journalReading = Schema.Struct({
  schema: Schema.Literal(1), kind: Schema.Literal("aosp-ota-update-journal"),
  binding: Schema.Struct({ serial: Schema.String, channel: reviewDigest, installedRecord: reviewDigest, candidateRecord: reviewDigest, ota: reviewDigest }),
  state: Schema.Struct({ phase: Schema.String, start: Schema.Struct({ originalSlot: Schema.String, installedBuild: Schema.String, candidateBuild: Schema.String }) }),
  events: Schema.Array(Schema.Struct({ at: Schema.String, phase: Schema.String, observed: Schema.optionalKey(Schema.Unknown), note: Schema.optionalKey(Schema.String) })),
});
const deviceRead = Schema.Struct({ deviceSha256: reviewDigest, at: executionId, boot: bootReading, markerSha256: reviewDigest });
const preservingRead = Schema.Struct({ before: deviceRead, after: deviceRead });
const journalReview = Schema.Struct({ schema: Schema.Literal("alpha-private-ota-journal-review/v1"), rawSha256: reviewDigest,
  deviceSha256: reviewDigest, journal: journalReading });
type ReviewFile = typeof reviewFile.Type;
type PrivateObject = typeof objectRef.Type;
type ReadReviewed = (file: ReviewFile) => unknown;

function requireHistorical(ok: unknown, label: string): asserts ok {
  if (!ok) throw new UsageError({ message: `Historical Pixel qualification: ${label}` });
}

const signerIdentity = { ...attemptOwner.fields, commit: sha1, signerCommit: sha1, signerImageId: executionId, sdkCommit: sha1 };
const fullSigningReceipt = Schema.Struct({
  schema: Schema.Literal("alpha-pixel-signing/v1"), ...signerIdentity, buildAttempt: executionId, builderImageId: executionId, privateBridges: Schema.optionalKey(Schema.Array(Schema.Unknown)),
  privateBridgeSelection: Schema.optionalKey(Schema.String), enrollment: Schema.optionalKey(Schema.Struct({ qualificationSha256: reviewDigest, receipt: objectRef })),
  record: objectRef, ota: objectRef, targetFiles: objectRef, image: objectRef, launcherSha256: reviewDigest,
});
const historicalSigningReceipt = Schema.Struct({ schema: Schema.Literal("alpha-pixel-historical-signing/v1"), ...signerIdentity,
  privateBridgeSelection: Schema.Literal("original-v1508-v1532"), privateBridges: Schema.Tuple([Schema.Unknown]),
});

function protectedSignerBody(raw: typeof protectedSigning.Type, read: ReadReviewed) {
  const body = read(raw.receipt.review);
  const receipt = Schema.decodeUnknownSync(attemptOwner)(body);
  const ref = raw.receipt.stored;
  const retry = raw.signAttempt === raw.attempt ? "" : `/${raw.signAttempt}`;
  const bucket = ref.bucket === "alpha-aosp-lab-20261024-private-apks" ? "pixel-builds" :
    ref.bucket === "alpha-aosp-lab-20261024-pixel-qualification" ? "pixel-qualification" : "";
  requireHistorical(bucket !== "" && ref.object === `${bucket}/${raw.run}/${raw.attempt}${retry}/sign/receipt.json` &&
    ref.sha256 === raw.receipt.review.sha256 && receipt.run === raw.run && receipt.attempt === raw.attempt &&
    receipt.signAttempt === raw.signAttempt && receipt.controllerCommit === raw.controllerCommit, "protected signer receipt differs");
  return body;
}
function protectedPixelSigner(raw: typeof protectedSigning.Type, read: ReadReviewed) {
  return Schema.decodeUnknownSync(fullSigningReceipt)(protectedSignerBody(raw, read));
}

function preservedDevice(reading: typeof preservingRead.Type, source: string, target: string, device: string) {
  const { before, after } = reading;
  requireHistorical(before.deviceSha256 === device && after.deviceSha256 === device && before.markerSha256 === after.markerSha256 &&
    BigInt(after.at) > BigInt(before.at) && before.boot.fingerprint === source && after.boot.fingerprint === target &&
    before.boot.slot !== after.boot.slot && before.boot.flashLocked === after.boot.flashLocked &&
    before.boot.verifiedBoot.booted === after.boot.verifiedBoot.booted, "no preserving boot on the opposite slot");
}

function reviewedJournal(reference: ReviewFile, read: ReadReviewed, source: typeof sourceIdentity.Type, target: typeof sourceIdentity.Type,
  record: string, ota: string, channel: string, reading: typeof preservingRead.Type, phase: "Verified" | "RolledBack") {
  const review = Schema.decodeUnknownSync(journalReview)(read(reference));
  const { binding, state, events } = review.journal;
  const { before, after } = reading;
  requireHistorical(binding.serial === review.deviceSha256 && review.deviceSha256 === before.deviceSha256 && binding.channel === channel &&
    binding.installedRecord === source.recordSha256 && binding.candidateRecord === record && binding.ota === ota &&
    state.phase === phase && state.start.installedBuild === source.fingerprint && state.start.candidateBuild === target.fingerprint &&
    state.start.originalSlot === before.boot.slot && events.some(event => event.phase === "Sideloading" &&
      Schema.is(Schema.Struct({ tag: Schema.Literal("InSideload") }))(event.observed)) &&
    events.some(event => event.phase === "Transferred"), "SDK journal is not bound to the verified archive and installation");
  const firstBoot = events.find(event => event.phase === "AwaitingSideload" && Schema.is(bootReading)(event.observed));
  const verified = events.find(event => event.phase === "Verified" && Schema.is(bootReading)(event.observed));
  const initial = Schema.decodeUnknownSync(bootReading)(firstBoot?.observed);
  requireHistorical(initial.fingerprint === before.boot.fingerprint && initial.slot === before.boot.slot,
    "journal lacks the original Android boot");
  if (phase === "Verified") {
    const final = Schema.decodeUnknownSync(bootReading)(verified?.observed);
    requireHistorical(final.fingerprint === after.boot.fingerprint && final.slot === after.boot.slot && firstBoot && verified &&
      Number(before.at) <= Date.parse(firstBoot.at) && Date.parse(firstBoot.at) <= Date.parse(verified.at) &&
      Date.parse(verified.at) <= Number(after.at), "journal lacks the verified target Android boot");
  }
  return { device: before.deviceSha256, events, binding };
}

/** Emits the SDK journal fields used in owner review, keeping the serial and command diagnostics private. */
function reviewOtaJournal(argv: readonly string[]) {
  return attempt(() => {
    const found = flags(argv, { valued: ["journal", "output", "device-salt"] });
    const [file, out, saltFile] = required(found, "journal", "output", "device-salt");
    const bytes = readFileSync(file);
    const journal = Schema.decodeUnknownSync(journalReading)(JSON.parse(bytes.toString("utf8")));
    const salt = statSync(saltFile);
    requireHistorical(salt.isFile() && salt.size === 32 && (salt.mode & 0o077) === 0, "the private lab salt must be a private 32-byte file");
    const deviceSha256 = createHmac("sha256", readFileSync(saltFile)).update(journal.binding.serial).digest("hex");
    const rawSha256 = createHash("sha256").update(bytes).digest("hex");
    const events = journal.events.map(event => {
      const observed = Schema.is(bootReading)(event.observed) ? Schema.decodeUnknownSync(bootReading)(event.observed) :
        Schema.is(Schema.Struct({ tag: Schema.Literal("InSideload") }))(event.observed) ? { tag: "InSideload" } :
        Schema.is(fallbackSlots)(event.observed) ? Schema.decodeUnknownSync(fallbackSlots)(event.observed) : undefined;
      return { at: event.at, phase: event.phase, ...(observed && { observed }),
        ...(/intentionally interrupted|interrupted by (the )?operator/i.test(event.note ?? "") && { note: "operator interrupted sideload" }) };
    });
    const receipt = { schema: "alpha-private-ota-journal-review/v1", rawSha256, deviceSha256,
      journal: { ...journal, events, binding: { ...journal.binding, serial: deviceSha256 } } };
    writeFileSync(out, JSON.stringify(receipt, null, 2) + "\n", { flag: "wx", mode: 0o600 });
    return { output: out, deviceSha256, rawSha256 };
  });
}

const fullPackage = Schema.Struct({ signer: protectedSigning, record: reviewFile });
const knownSourceRecord = "0194e29e493c6412122fc8354deeda27b4e424076065d725c36b51f8a8d335ec";
const originalDrillChannel = "f4b031fdf20f441ee6e953534bb4ea122da3911f69504088cf85fa422f9b1dc1";
const historicalBucket = "alpha-aosp-lab-20261024-private-apks";
const originalKnownGoodFactory = { bucket: historicalBucket, object:"pixel-builds/48471311755/1/sign/fastboot-image.zip",
  generation:"1796909288875709",bytes:1897703026,sha256:"36a4da01c50d139dd178467906f285beebcbdbdf2a9ac0bf1251f6e25493183c" };
const originalKnownGoodSigner = { bucket: historicalBucket, object:"pixel-builds/48471311755/1/sign/receipt.json",
  generation:"1796909320361426",bytes:2767,sha256:"cd0493293c368488e5b3c1ab2ada7b0858f06333eb6baa83c0bfa7f8de9c53b0" };
const factoryRollback = Schema.Struct({ mechanism: Schema.Literal("signed-known-good-factory"), before:deviceRead,
  restored:Schema.Struct({ deviceSha256:reviewDigest,at:executionId,boot:bootReading,priorMarkerAbsent:Schema.Literal(true) }),
  flash:Schema.Struct({ ledgerSha256:reviewDigest,verificationLedgerSha256:reviewDigest,at:executionId,finishedAt:executionId,
    step:Schema.Literal("wipe-and-install-bound-factory"),stage:Schema.Literal("known-good"),factorySha256:reviewDigest,factoryBytes:positiveBytes,
    sourceRecordSha256:reviewDigest,targetRecordSha256:reviewDigest,otaCertificateSha256:reviewDigest,avbPublicKeySha256:reviewDigest,
    sourceVbmetaSha256:reviewDigest,restoredVbmetaSha256:reviewDigest,snapshot:Schema.Literal("none"),
    signedSource:Schema.Record(Schema.String,Schema.Int),signedTarget:Schema.Record(Schema.String,Schema.Int),
    hardwareGetvar:Schema.Record(Schema.String,Schema.NullOr(Schema.String.check(Schema.isPattern(/^(0x[\da-fA-F]+|\d+)$/)))) }) });

function verifiedFactoryRollback(restore: typeof factoryRollback.Type, installed: typeof deviceRead.Type, source: typeof sourceIdentity.Type,
  target: typeof sourceIdentity.Type) {
  const { before, restored, flash } = restore;
  requireHistorical(before.deviceSha256 === installed.deviceSha256 && restored.deviceSha256 === installed.deviceSha256 &&
    before.markerSha256 === installed.markerSha256 && before.boot.fingerprint === target.fingerprint && before.boot.slot === installed.boot.slot &&
    before.boot.verifiedBoot.booted === installed.boot.verifiedBoot.booted && before.boot.flashLocked === installed.boot.flashLocked &&
    restored.boot.fingerprint === source.fingerprint && restored.boot.flashLocked === before.boot.flashLocked &&
    restored.boot.verifiedBoot.booted === before.boot.verifiedBoot.booted && BigInt(installed.at) <= BigInt(before.at) &&
    BigInt(before.at) <= BigInt(flash.at) && BigInt(flash.at) < BigInt(flash.finishedAt) && BigInt(flash.finishedAt) < BigInt(restored.at),
    "known-good factory recovery requires the verified public target boot followed by the restored retained release on this spare");
  requireHistorical(flash.factorySha256 === originalKnownGoodFactory.sha256 && flash.factoryBytes === originalKnownGoodFactory.bytes &&
    flash.sourceRecordSha256 === target.recordSha256 && flash.targetRecordSha256 === source.recordSha256 &&
    flash.sourceVbmetaSha256 === "ca8c4ba2006ddce93ee6e5b466245bdb137d6ac0e41848b7a22a9d10640d1419" &&
    flash.restoredVbmetaSha256 === "384a0c8dfae4be390bbe8902802ef75f0b7ef3a60e641efdf453b67d8cdf0517" &&
    flash.otaCertificateSha256 === Os.pinned.certificate && flash.avbPublicKeySha256 === Os.pinned.avb &&
    flash.ledgerSha256 !== flash.verificationLedgerSha256, "known-good factory or separate verified AVB boot differs");
  const locations = ["0","1","2","3","4"];
  requireHistorical([flash.signedSource,flash.signedTarget,flash.hardwareGetvar].every(r => Object.keys(r).sort().join() === locations.join()) &&
    locations.every(k => flash.signedSource[k] === 1791158400 && flash.signedTarget[k] === flash.signedSource[k] &&
      (flash.hardwareGetvar[k] === null || BigInt(flash.hardwareGetvar[k]) <= BigInt(flash.signedTarget[k]))),
    "known-good factory may not lower an installed rollback floor");
}

const knownPublicFull = "5dc1957565831ce6358bd0465d87bb9869ebf8fc063672d1e32351f0e7cd2bc2";

function historicalQualification(purpose: "fleet" | "qualification", approval: {
  readonly knownGood: ReviewFile; readonly manifest: ReviewFile; readonly publication: { run: string; attempt: string; commit: string };
  readonly evidence: Readonly<Record<string, ReviewFile>>;
}, packetRef: ReviewFile, read: ReadReviewed, manifest: { readonly sha256: string; readonly buildFingerprint: string; readonly buildTimestamp: number }) {
  requireHistorical(approval.manifest.sha256 === "780da344e2d6ac82c1f3f30e427f71c92cc7fab938ab00c077cff213ae77bd1c" &&
    approval.publication.run === "48788653797" && approval.publication.attempt === "1" &&
    approval.publication.commit === "ec4b6ef2ebd4099dd1add969220b5e7264d752f3", "original public v1532 publisher and full manifest are required");
  const packet = Schema.decodeUnknownSync(historicalPacket)(read(packetRef));
  const body = protectedSignerBody(packet.signer, read);
  const schema = Schema.decodeUnknownSync(Schema.Struct({ schema: Schema.String }))(body).schema;
  const signer = schema === "alpha-pixel-historical-signing/v1"
    ? Schema.decodeUnknownSync(historicalSigningReceipt, { onExcessProperty: "error" })(body)
    : Schema.decodeUnknownSync(fullSigningReceipt)(body);
  if (signer.schema === "alpha-pixel-historical-signing/v1") requireHistorical(signer.commit === signer.controllerCommit, "the retained pair must be admitted on the protected controller revision");
  requireHistorical(packet.signer.receipt.stored.bucket === "alpha-aosp-lab-20261024-private-apks", "historical delta requires the protected production signer");
  const source = Schema.decodeUnknownSync(readReleaseSchema)(read(approval.knownGood));
  const target = Schema.decodeUnknownSync(readReleaseSchema)(read(packet.publishedRelease));
  const delta = Schema.decodeUnknownSync(readReleaseSchema)(read(packet.incrementalRecord));
  const proof = Schema.decodeUnknownSync(Schema.Struct({
    schema: Schema.Literal("alpha-pixel-bridge-verification/v1"), source: sourceIdentity, target: sourceIdentity, bridge: sourceIdentity,
    avbPublicKeySha256: reviewDigest, otaCertificateSha256: reviewDigest, minorVersion: positiveBytes, blockSize: Schema.Literal(4096),
    partitions: Schema.Array(Schema.Struct({ name: Schema.String, prior: imageDigest, target: imageDigest, sourceOperations: Schema.Number.check(Schema.isInt(), Schema.isGreaterThanOrEqualTo(0)),
      extents: Schema.Record(Schema.String, Schema.Struct({ start: Schema.Number.check(Schema.isInt(), Schema.isGreaterThanOrEqualTo(0)), blocks: positiveBytes })) })),
  }))(read(packet.verification));
  const checkIdentity = (observed: typeof sourceIdentity.Type, release: typeof readReleaseSchema.Type, ref: ReviewFile) =>
    observed.recordSha256 === ref.sha256 && observed.fingerprint === release.build.fingerprint &&
    observed.signedTargetsSha256 === release.artifacts.signedTargetFiles.sha256 && observed.otaSha256 === release.artifacts.ota.sha256 &&
    observed.payloadSha256 === release.payload.sha256 && release.certificates.releasekey === Os.pinned.certificate &&
    release.verifiedBoot.publicKeySha256 === Os.pinned.avb;
  requireHistorical(checkIdentity(proof.source, source, approval.knownGood) && checkIdentity(proof.target, target, packet.publishedRelease) &&
    checkIdentity(proof.bridge, delta, packet.incrementalRecord) && target.build.fingerprint === manifest.buildFingerprint &&
    Number(target.build.dateUtc) === manifest.buildTimestamp && proof.target.otaSha256 === manifest.sha256 &&
    proof.bridge.fingerprint === proof.target.fingerprint && proof.bridge.signedTargetsSha256 === proof.target.signedTargetsSha256 &&
    delta.artifacts.ota.type === "incremental" && source.artifacts.ota.type === "full" && target.artifacts.ota.type === "full" &&
    delta.artifacts.ota.incrementalFrom?.sha256 === proof.source.signedTargetsSha256 && delta.payload.metadata["pre-build"] === proof.source.fingerprint &&
    proof.otaCertificateSha256 === Os.pinned.certificate && proof.avbPublicKeySha256 === Os.pinned.avb,
  "retained source, canonical target and transport records do not match");
  requireHistorical(signer.privateBridgeSelection === "original-v1508-v1532" || signer.privateBridgeSelection === "field-and-original",
    "the protected signer did not request the original historical pair");
  const entries = Schema.decodeUnknownSync(Schema.Array(Schema.Struct({
    sourceRecord: objectRef, sourceTargets: objectRef, sourceOta: objectRef, targetFiles: objectRef,
    targetRecord: objectRef, targetOta: objectRef, ota: objectRef, record: objectRef, verification: objectRef,
  })))(signer.privateBridges);
  const prior = reviewedBridgeSources.sources.find(row => row.targetFiles.sha256 === reviewedBridgeSources.retainedPair.source);
  const next = reviewedBridgeSources.sources.find(row => row.targetFiles.sha256 === reviewedBridgeSources.retainedPair.target);
  requireHistorical(prior && next, "original source and target must be registered");
  const matches = entries.filter(e => isDeepStrictEqual(e.sourceRecord, prior.record) && isDeepStrictEqual(e.sourceTargets, prior.targetFiles) &&
    isDeepStrictEqual(e.sourceOta, prior.ota) && isDeepStrictEqual(e.targetRecord, next.record) && isDeepStrictEqual(e.targetFiles, next.targetFiles) &&
    isDeepStrictEqual(e.targetOta, next.ota) && e.sourceRecord.sha256 === proof.source.recordSha256 && e.targetRecord.sha256 === proof.target.recordSha256 &&
    e.sourceTargets.sha256 === proof.source.signedTargetsSha256 && e.targetFiles.sha256 === proof.target.signedTargetsSha256 &&
    e.sourceOta.sha256 === proof.source.otaSha256 && e.targetOta.sha256 === manifest.sha256);
  const bridge = matches[0];
  requireHistorical(bridge && matches.length === 1 && bridge.record.sha256 === packet.incrementalRecord.sha256 &&
    bridge.ota.sha256 === proof.bridge.otaSha256 && bridge.ota.bytes === delta.artifacts.ota.sizeBytes &&
    bridge.verification.sha256 === packet.verification.sha256, "protected signer did not record this exact private incremental");
  const owner = [signer.run, signer.attempt, ...(signer.attempt === signer.signAttempt ? [] : [signer.signAttempt])];
  const attemptKey = createHash("sha256").update(owner.join(":")).digest("hex").slice(0, 32);
  const prefix = `private/pixel-bridges/${proof.source.signedTargetsSha256}/${proof.target.signedTargetsSha256}/${attemptKey}/`;
  for (const [ref, name] of [[bridge.ota, "incremental.zip"], [bridge.record, "incremental.json"], [bridge.verification, "verification.json"]] as const) {
    requireHistorical(ref.bucket === "alpha-aosp-lab-20261024-private-apks" && ref.object === prefix + name, "wrong protected bridge namespace or attempt");
  }
  const identities = proof.partitions.map(p => [p.name, p.prior.sizeBytes, p.prior.sha256, p.target.sizeBytes, p.target.sha256].join("\t")).sort();
  requireHistorical(createHash("sha256").update(identities.join("\n") + "\n").digest("hex") === "1b6ccd5ee0b9ec3a98a63ecaeafa9d3111f587d7ae74773c501f92c0ae9596f1" &&
    proof.partitions.some(p => p.sourceOperations > 0), "source and target partition identities differ from the published full packages");
  const dynamic = ["product", "system", "system_dlkm", "system_ext", "vendor", "vendor_dlkm"];
  requireHistorical(proof.partitions.filter(p => dynamic.includes(p.name)).every(p =>
    ["hash_tree_data_extent", "hash_tree_extent", "fec_data_extent", "fec_extent"].every(key => {
      const extent = p.extents[key];
      return extent && extent.start + extent.blocks <= p.target.sizeBytes / proof.blockSize;
    })), "protected verification lacks bounded canonical verity on a dynamic partition");
  const drill = (name: string) => read(approval.evidence[name]);
  const signed = Schema.decodeUnknownSync(Schema.Struct({ drill: Schema.Literal("signed-update"), result: Schema.Literal("passed"),
    journal: reviewFile, device: preservingRead }))(drill("signed-update"));
  const device = signed.device.before.deviceSha256;
  preservedDevice(signed.device, proof.source.fingerprint, proof.target.fingerprint, device);
  const applied = reviewedJournal(signed.journal, read, proof.source, proof.target, proof.bridge.recordSha256, bridge.ota.sha256, originalDrillChannel, signed.device, "Verified");
  const interrupted = Schema.decodeUnknownSync(Schema.Struct({ drill: Schema.Literal("interrupted-update"), result: Schema.Literal("passed"),
    journal: reviewFile, returned: deviceRead }))(drill("interrupted-update"));
  requireHistorical(interrupted.journal.sha256 === signed.journal.sha256 && interrupted.returned.deviceSha256 === device &&
    interrupted.returned.markerSha256 === signed.device.before.markerSha256 && interrupted.returned.boot.fingerprint === proof.source.fingerprint &&
    interrupted.returned.boot.slot === signed.device.before.boot.slot && applied.events.some((event, i) => event.phase === "AwaitingSideload" &&
    event.note === "operator interrupted sideload" && Date.parse(event.at) <= Number(interrupted.returned.at) &&
    applied.events.slice(i + 1).some(after => after.phase === "Sideloading" && Number(interrupted.returned.at) <= Date.parse(after.at))),
  "interruption was not observed and resumed on the retained installation");
  const rollback = Schema.decodeUnknownSync(Schema.Struct({ drill:Schema.Literal("compatible-rollback"),result:Schema.Literal("passed"),
    recovery:Schema.Union([factoryRollback,Schema.Struct({mechanism:Schema.Literal("unconfirmed-slot"),journal:reviewFile,returned:deviceRead})]) }))(drill("compatible-rollback")).recovery;
  if (rollback.mechanism === "signed-known-good-factory") {
    verifiedFactoryRollback(rollback, signed.device.after, proof.source, proof.target);
  } else {
    const reverted = reviewedJournal(rollback.journal, read, proof.source, proof.target, proof.bridge.recordSha256, bridge.ota.sha256, originalDrillChannel, signed.device, "RolledBack");
    const reverting = reverted.events.findIndex(e => e.phase === "FallingBack" && Schema.is(fallbackSlots)(e.observed) &&
      e.observed.currentSlot !== rollback.returned.boot.slot);
    requireHistorical(reverting >= 0 && reverted.events.slice(0,reverting).some(e => e.phase === "Transferred") &&
      !reverted.events.some(e => e.phase === "Verified") && rollback.returned.deviceSha256 === device && rollback.returned.markerSha256 === signed.device.before.markerSha256 &&
      rollback.returned.boot.fingerprint === proof.source.fingerprint && rollback.returned.boot.slot === signed.device.before.boot.slot &&
      reverted.events.slice(reverting + 1).some(e => e.phase === "RolledBack" && Schema.is(bootReading)(e.observed) && e.observed.fingerprint === proof.source.fingerprint &&
        e.observed.slot === rollback.returned.boot.slot && Date.parse(e.at) <= Number(rollback.returned.at)), "no observed rollback to the retained slot and data");
  }
  const stock = Schema.decodeUnknownSync(Schema.Struct({ drill: Schema.Literal("stock-recovery"), result: Schema.Literal("passed"),
    device: Schema.Literal("stallion"), deviceSha256: reviewDigest, sourceRelease: Schema.Literal("alpha-v1508"), reviewedStockReceiptSha256: reviewDigest,
    factory: Schema.Struct({ sha256: reviewDigest, buildId: Schema.Literal("CP3A.261005.005") }),
    returnedToStock: Schema.Struct({ observedAt: Schema.String, fingerprint: Schema.String, bootComplete: Schema.Literal(true),
      verifiedBootDigest: reviewDigest, sdkObserved: bootReading, sdkProblems: Schema.Array(Schema.String) }), sourceEvidence: Schema.Record(Schema.String, reviewDigest),
  }))(drill("stock-recovery"));
  const stockLogs = Object.keys(stock.sourceEvidence);
  requireHistorical(stock.factory.sha256 === Os.stockFactoryImage && stock.deviceSha256 === device && stock.returnedToStock.sdkProblems.length === 0 &&
    stockLogs.some(name => name.startsWith("stock-flash-")) && stockLogs.some(name => name.startsWith("stock-verify-")) &&
    Number.isFinite(Date.parse(stock.returnedToStock.observedAt)) && stock.returnedToStock.fingerprint === stock.returnedToStock.sdkObserved.fingerprint &&
    /^google\/stallion\/stallion:17\/CP3A\.261005\.005\/[0-9]+:user\/release-keys$/.test(stock.returnedToStock.fingerprint),
    "stock recovery receipt does not show the pinned factory and observed stock boot");
  const signers = [packet.signer];
  const objects = [packet.signer.receipt.stored, bridge.record, bridge.ota, bridge.verification];
  if (rollback.mechanism === "signed-known-good-factory") objects.push(originalKnownGoodSigner, originalKnownGoodFactory);
  if (purpose === "fleet") verifyHistoricalFullDrills(packet.fullDrills, read, device, signers, objects);
  requireHistorical(Os.qualifiesRetainedBridge({ sourceRecord: proof.source.recordSha256, targetRecord: proof.target.recordSha256,
    publicFull: manifest.sha256, appliedArchive: bridge.ota.sha256, protectedSigner: true, partitionsVerified: true,
    preservingInstall: true, physicalDrills: true, slotRollback: rollback.mechanism === "unconfirmed-slot",
    wipedKnownGoodFactory: rollback.mechanism === "signed-known-good-factory", correctedCableFull: Boolean(packet.fullDrills) && purpose === "fleet",
    unattendedFull: Boolean(packet.fullDrills) && purpose === "fleet" }, purpose === "fleet"), "this historical application is not authorized");
  const uniqueSigners = [...new Map(signers.map(s => [s.receipt.review.sha256, s])).values()];
  const uniqueObjects = [...new Map(objects.map(o => [[o.bucket, o.object, o.generation].join("/"), o])).values()];
  return { signers: uniqueSigners.map(s => ({ run: s.run, attempt: s.attempt, signAttempt: s.signAttempt, controllerCommit: s.controllerCommit,
    receiptSha256: s.receipt.review.sha256, qualification: s.receipt.stored.bucket !== "alpha-aosp-lab-20261024-private-apks" })), objects: uniqueObjects };
}

const imageDigest = Schema.Struct({ sizeBytes: positiveBytes, sha256: reviewDigest });
const observedArtifact = Schema.Struct({ ...objectRef.fields, observedBytes: positiveBytes, observedSha256: reviewDigest });
const readReleaseSchema = Schema.Struct({
  build: Schema.Struct({ fingerprint: Schema.String, dateUtc: Schema.String }), certificates: Schema.Struct({ releasekey: reviewDigest }),
  verifiedBoot: Schema.Struct({ publicKeySha256: reviewDigest }), payload: Schema.Struct({ sha256: reviewDigest, metadata: Schema.Record(Schema.String, Schema.String) }),
  downgradeAllowed: Schema.Literal(false),
  artifacts: Schema.Struct({ signedTargetFiles: imageDigest, ota: Schema.Struct({ ...imageDigest.fields, type: Schema.Literals(["full", "incremental"]),
    incrementalFrom: Schema.NullOr(Schema.Struct({ sha256: reviewDigest })) }) }),
});

function verifyHistoricalFullDrills(full: typeof historicalPacket.Type["fullDrills"], read: ReadReviewed, device: string,
  signers: (typeof protectedSigning.Type)[], objects: PrivateObject[]) {
  requireHistorical(full && full.cable.sha256 !== full.unattended.sha256, "fleet enrollment needs separate full cable and unattended observations");
  const attestation = Schema.decodeUnknownSync(Schema.Struct({
    qualificationBasis: Schema.Literal("protected-compiler"), qualified: Schema.Literal(true), oldEngine: Schema.Literal(false), fingerprint: Schema.String, run: executionId,
    signReceiptSha256: reviewDigest, buildReceiptSha256: reviewDigest, vendorBootSha256: reviewDigest, otaVendorBootSha256: reviewDigest,
    patchManifestSha256: Schema.Literal("70e9c48da2223116ea256e5fc5ec5a05e26791c9675317b107aeadf5e8f655a7"),
    patchSha256: Schema.Literal("4d66038bd4ffcbbea2facd7e8db632fc8970cd6582ab62cf4bba42c0f8accc17"),
    compiledSourceSha256: Schema.Literal("4446c2868409fa0f73834a9fe63cfd7d6a3308be61d3271de70fcdd231712625"), sdkCommit: sha1, alphaCommit: sha1,
    engine: Schema.Struct({ elfSha256: reviewDigest, textSha256: reviewDigest, gnuBuildId: Schema.String.check(Schema.isPattern(/^[0-9a-f]{32,64}$/)),
      mappingDiagnostic: Schema.Literal(true), sideloadMain: Schema.Literal(true) }),
    symbolsSha256: reviewDigest, codeReferences: Schema.Array(Schema.Struct({ symbol: Schema.String, pc: Schema.String, instruction: Schema.String })),
    compilerObjects: Schema.Struct({ symbols: observedArtifact, postinstallSource: observedArtifact }),
    archives: Schema.Struct({ factory: observedArtifact, signedTargetFiles: observedArtifact, ota: observedArtifact, compilerTargetFiles: observedArtifact }),
  }))(read(full.correctedRecovery));
  requireHistorical(attestation.engine.elfSha256 !== "02a0f5bc2e9df6a514fd07d5012d7196b3203609488d515f5eb1d800402b3dce" &&
    attestation.otaVendorBootSha256 === attestation.vendorBootSha256, "full cable source recovery is uncorrected");
  const fullRead = Schema.Struct({ ...deviceRead.fields, bootIdSha256: reviewDigest });
  const common = { from: fullPackage, to: fullPackage, device: Schema.Struct({ before: fullRead, after: fullRead }),
    sourceInput: passedPixelInput, input: passedPixelInput };
  const cable = Schema.decodeUnknownSync(Schema.Struct({ ...common, mechanism: Schema.Literal("recovery-sideload-full"),
    journal: reviewFile, channel: reviewFile, recoveryAttestationSha256: reviewDigest }))(read(full.cable));
  const automatic = Schema.decodeUnknownSync(Schema.Struct({ ...common, mechanism: Schema.Literal("android-scheduled-update-engine-full"),
    enrollment: reviewFile, systemJob: Schema.Struct({ component: Schema.Literal("ai.eliza.systemupdater/.SystemUpdateJob"), jobId: Schema.Literal(20851),
      schedulerStartedAt: executionId, engineCompletedAt: executionId, archiveSha256: reviewDigest, manifestUrl: Schema.String,
      schedulerHistorySha256: reviewDigest, originTransferLogSha256: reviewDigest, engineStatusEvidenceSha256: reviewDigest,
      enteredRecovery: Schema.Literal(false), manuallyRequested: Schema.Literal(false), engineStatus: Schema.Literal("UPDATED_NEED_REBOOT") }),
  }))(read(full.unattended));
  const packageIdentity = (value: typeof fullPackage.Type) => {
    const signer = protectedPixelSigner(value.signer, read);
    const record = Schema.decodeUnknownSync(readReleaseSchema)(read(value.record));
    requireHistorical(record.artifacts.ota.type === "full" && record.artifacts.ota.incrementalFrom === null &&
      record.payload.metadata["ota-type"] === "AB" && record.payload.metadata["post-build"] === record.build.fingerprint &&
      record.payload.metadata["post-timestamp"] === record.build.dateUtc && !["ota-wipe", "ota-downgrade", "spl-downgrade", "pre-build"].some(k => Object.hasOwn(record.payload.metadata,k)) &&
      signer.record.sha256 === value.record.sha256 && signer.ota.sha256 === record.artifacts.ota.sha256 &&
      signer.ota.bytes === record.artifacts.ota.sizeBytes && signer.targetFiles.sha256 === record.artifacts.signedTargetFiles.sha256 &&
      record.certificates.releasekey === Os.pinned.certificate && record.verifiedBoot.publicKeySha256 === Os.pinned.avb,
    "full physical drill is not bound to the protected signed package");
    signers.push(value.signer);
    objects.push(value.signer.receipt.stored, signer.record, signer.ota);
    return { signer, build: record.build, fingerprint: record.build.fingerprint, recordSha256: value.record.sha256,
      otaSha256: signer.ota.sha256, signedTargetsSha256: signer.targetFiles.sha256, payloadSha256: record.payload.sha256 };
  };
  const compiler = Schema.decodeUnknownSync(Schema.Struct({ schema: Schema.Literal("alpha-pixel-build/v1"), run: executionId, attempt: executionId,
    buildAttempt: executionId, commit: sha1, sdkCommit: sha1, targetFiles: objectRef, recoveryEvidence: Schema.Struct({ symbols: objectRef, postinstallSource: objectRef }) }))(read(full.compilerReceipt.review));
  const from = packageIdentity(cable.from);
  const to = packageIdentity(cable.to);
  const objectMatches = (observed: typeof observedArtifact.Type, expected: PrivateObject) => observed.observedBytes === expected.bytes &&
    observed.observedSha256 === expected.sha256 && observed.sha256 === expected.sha256 && observed.bytes === expected.bytes &&
    observed.bucket === expected.bucket && observed.object === expected.object && observed.generation === expected.generation;
  const prefix = from.signer.ota.bucket === "alpha-aosp-lab-20261024-pixel-qualification" ? "pixel-qualification" : "pixel-builds";
  const retry = compiler.buildAttempt === compiler.attempt ? "" : "/" + compiler.buildAttempt;
  requireHistorical(compiler.run === from.signer.run && compiler.attempt === from.signer.attempt && compiler.buildAttempt === from.signer.buildAttempt &&
    compiler.commit === from.signer.commit && compiler.sdkCommit === from.signer.sdkCommit && full.compilerReceipt.review.sha256 === attestation.buildReceiptSha256 &&
    full.compilerReceipt.stored.sha256 === attestation.buildReceiptSha256 && full.compilerReceipt.stored.bucket === cable.from.signer.receipt.stored.bucket &&
    full.compilerReceipt.stored.object === `${prefix}/${compiler.run}/${compiler.attempt}${retry}/build/receipt.json` &&
    objectMatches(attestation.archives.compilerTargetFiles, compiler.targetFiles) &&
    objectMatches(attestation.compilerObjects.symbols, compiler.recoveryEvidence.symbols) && objectMatches(attestation.compilerObjects.postinstallSource, compiler.recoveryEvidence.postinstallSource) &&
    attestation.symbolsSha256 === compiler.recoveryEvidence.symbols.sha256 && attestation.compiledSourceSha256 === compiler.recoveryEvidence.postinstallSource.sha256 &&
    attestation.codeReferences.some(r => r.symbol.includes("PostinstallRunnerAction") && r.symbol.includes("PerformAction") &&
      /^0x[0-9a-f]+$/.test(r.pc) && (r.instruction === "ADR" || r.instruction === "ADRP+ADD")), "missing protected corrected compiler and executable evidence");
  objects.push(full.compilerReceipt.stored);
  requireHistorical(cable.recoveryAttestationSha256 === full.correctedRecovery.sha256 && cable.from.signer.receipt.review.sha256 === attestation.signReceiptSha256 &&
    from.signer.commit === attestation.alphaCommit && from.signer.sdkCommit === attestation.sdkCommit && from.signer.run === attestation.run &&
    attestation.fingerprint === from.fingerprint && ([[attestation.archives.factory,from.signer.image],
    [attestation.archives.signedTargetFiles,from.signer.targetFiles], [attestation.archives.ota,from.signer.ota]] as const).every(([a,b]) => objectMatches(a,b)) &&
    BigInt(to.build.dateUtc) > BigInt(from.build.dateUtc), "wrong corrected recovery source for cable-full observation");
  preservedDevice(cable.device, from.fingerprint, to.fingerprint, device);
  Schema.decodeUnknownSync(Schema.Struct({ product: Schema.Literal("alpha_stallion_phone"), device: Schema.Literal("stallion"),
    otaCertificateSha256: Schema.Literal(Os.pinned.certificate), avbPublicKeySha256: Schema.Literal(Os.pinned.avb),
    downgradeAllowed: Schema.Literal(false) }))(read(cable.channel));
  reviewedJournal(cable.journal, read, from, to, to.recordSha256, to.otaSha256, cable.channel.sha256, cable.device, "Verified");
  const autoFrom = packageIdentity(automatic.from);
  const autoTo = packageIdentity(automatic.to);
  const enrolled = autoFrom.signer.enrollment?.receipt;
  const sourceReceipt = automatic.from.signer.receipt.stored;
  const buildPrefix = sourceReceipt.object.split("/").slice(0, 3).join("/") +
    (autoFrom.signer.buildAttempt === autoFrom.signer.attempt ? "" : "/" + autoFrom.signer.buildAttempt);
  requireHistorical(enrolled && enrolled.bucket === sourceReceipt.bucket && enrolled.object === buildPrefix + "/build/enrollment.json" &&
    automatic.enrollment.sha256 === enrolled.sha256, "scheduled updater source lacks its protected enrollment receipt");
  const applied = Schema.decodeUnknownSync(Schema.Struct({ outcome: Schema.Literal("EnrollmentWritten"), product: Schema.Literal("alpha_stallion_phone"),
    device: Schema.Literal("stallion"), productMakefileBefore: reviewDigest, manifestUrl: Schema.String, otaCertificateSha256: Schema.Literal(Os.pinned.certificate) }))(read(automatic.enrollment));
  const manifestUrl = applied.manifestUrl === Os.pinned.manifest ? applied.manifestUrl : privateQualificationManifest(applied.manifestUrl);
  requireHistorical(automatic.systemJob.manifestUrl === manifestUrl, "scheduled updater observed a different feed from the enrolled source");
  objects.push(enrolled);
  preservedDevice(automatic.device, autoFrom.fingerprint, autoTo.fingerprint, device);
  const boots = new Set<string>();
  for (const [name, drill, source, target] of [["cable", cable, from, to], ["scheduled", automatic, autoFrom, autoTo]] as const) {
    for (const [reading, input, image] of [[drill.device.before, drill.sourceInput, source], [drill.device.after, drill.input, target]] as const) {
      requireHistorical(input.fingerprint === reading.boot.fingerprint && input.bootIdSha256 === reading.bootIdSha256 && !boots.has(input.bootIdSha256)
        && input.launcher.activeSha256 === image.signer.launcherSha256 && input.launcher.productSha256 === image.signer.launcherSha256,
        name + " keyboard and Send observations must match distinct installed boots and their signed launchers");
      boots.add(input.bootIdSha256);
    }
  }
  requireHistorical(BigInt(autoTo.build.dateUtc) > BigInt(autoFrom.build.dateUtc) && automatic.systemJob.archiveSha256 === autoTo.otaSha256 &&
    BigInt(automatic.device.before.at) <= BigInt(automatic.systemJob.schedulerStartedAt) &&
    BigInt(automatic.systemJob.schedulerStartedAt) < BigInt(automatic.systemJob.engineCompletedAt) &&
    BigInt(automatic.systemJob.engineCompletedAt) <= BigInt(automatic.device.after.at) &&
    (BigInt(automatic.device.after.at) < BigInt(cable.device.before.at) || BigInt(cable.device.after.at) < BigInt(automatic.device.before.at)),
  "unattended update_engine evidence does not identify a separate complete full update");
}

const installedInput = { bootIdSha256: reviewDigest, input: passedPixelInput };
const approvalFields = {
  schema: Schema.Literal(1), ledger: reviewFile, knownGood: reviewFile, manifest: reviewFile,
  sourceLockSha256: reviewDigest, productMakefileSha256: reviewDigest,
  publication: Schema.Struct({ run: executionId, attempt: executionId, commit: Schema.String.check(Schema.isPattern(/^[a-f0-9]{40}$/)) }),
  evidence: Schema.Record(Schema.String, reviewFile), historicalApply: Schema.optionalKey(reviewFile),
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
  const profile = enrolledProfile(root);
  if (!Os.isPinned(profile)) throw new UsageError({ message: "The configured Pixel product/channel signing identities differ from the production OS profile" });
  const manifestUrl = qualification === undefined ? profile.manifest : privateQualificationManifest(qualification.manifestUrl);
  const hosts = qualification === undefined ? profile.hosts.split(" ") : [new URL(manifestUrl).hostname];
  const evidenceNames = Object.keys(approval.evidence);
  const requiredEvidence = qualification === undefined ? [...Object.keys(GATES), ...Object.keys(DRILLS)] : Object.keys(DRILLS);
  if (evidenceNames.length !== requiredEvidence.length || !requiredEvidence.every((name) => Object.hasOwn(approval.evidence, name))) {
    throw new UsageError({ message: qualification === undefined ? "The Pixel enrollment must link each gate and every physical drill to reviewed evidence"
      : "The private Pixel qualification must link all four physical drills to reviewed evidence" });
  }
  const reviewed = (reference: typeof approval.ledger) => reviewedEvidence(root, reference);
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
  if (manifest.product !== Os.pinned.product || manifest.device !== Os.pinned.device || !osKept(manifest.url, asset, Os.stableOsChannelTag)
    || !/^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.zip$/.test(asset) || !Number.isSafeInteger(manifest.sizeBytes) || manifest.sizeBytes <= 0 || manifest.sizeBytes > Os.maxOsBytes
    || !Number.isSafeInteger(manifest.buildTimestamp) || manifest.buildTimestamp <= 0 || !publicProductionFingerprint(manifest.buildFingerprint)) {
    throw new UsageError({ message: "The reviewed OS publication does not name a production OTA of Alpha's channel" });
  }
  if (qualification !== undefined) {
    if (!Os.qualifiedForPrivateQualification(state, baseline, manifest.buildTimestamp)) {
      throw new UsageError({ message: "The replayed private qualification does not show four disabled-device drills and an applied public release" });
    }
    const publishesBaseline = manifest.buildTimestamp === baseline.build;
    const appliedEvidence = qualification.publishedRelease ?? (approval.historicalApply && Schema.decodeUnknownSync(historicalPacket)(load(reviewed(approval.historicalApply))).publishedRelease);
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
  const historical = approval.historicalApply && historicalQualification(purpose, approval, approval.historicalApply,
    ref => load(reviewed(ref)), manifest);
  if (!historical && purpose === "fleet") {
    const proof = Schema.decodeUnknownSync(Schema.Struct(installedInput))(load(reviewed(approval.evidence["signed-update"])));
    if (proof.input.fingerprint !== manifest.buildFingerprint || proof.input.bootIdSha256 !== proof.bootIdSha256 ||
        proof.input.launcher.activeSha256 !== proof.input.launcher.productSha256) {
      throw new UsageError({ message: "The signed update needs a passing keyboard and Send check on the observed production boot" });
    }
  }
  if (!historical && approval.knownGood.sha256 === knownSourceRecord && manifest.sha256 === knownPublicFull) {
    const actual = Schema.decodeUnknownSync(Schema.Struct({ journal: reviewFile }))(load(reviewed(approval.evidence["signed-update"])));
    const journal = Schema.decodeUnknownSync(journalReview)(load(reviewed(actual.journal))).journal;
    requireHistorical(journal.state.phase === "Verified" && journal.binding.installedRecord === knownSourceRecord &&
      journal.binding.ota === knownPublicFull && journal.binding.candidateRecord === "dea12da8a177c8b1826f217ae1bf2b865fb3d9f2ae66ab4bdd90238ce430a813" &&
      journal.state.start.installedBuild === release.build.fingerprint && journal.state.start.candidateBuild === manifest.buildFingerprint && journal.events.some(event =>
        event.phase === "Verified" && Schema.is(bootReading)(event.observed) && event.observed.fingerprint === manifest.buildFingerprint &&
        event.observed.slot !== journal.state.start.originalSlot), "canonical v1532 full was never verified on this spare");
  }
  const sourceLock = Schema.decodeUnknownSync(Schema.Struct({ sourceLock: Schema.Struct({ sha256: reviewDigest }) }))(load(join(root, RELEASE)));
  if (sourceLock.sourceLock.sha256 !== approval.sourceLockSha256) throw new UsageError({ message: "The Pixel enrollment applies to a different source lock" });
  return {
    qualificationSha256: createHash("sha256").update(bytes).digest("hex"), productMakefileSha256: approval.productMakefileSha256,
    manifestFile, manifestUrl, hosts, certificateSha256: profile.certificate,
    publishRun: approval.publication.run, publishAttempt: approval.publication.attempt, publishCommit: approval.publication.commit,
    ...(historical && { historical }),
  };
}

/** Replays the full reviewed fleet enrollment ledger and its evidence. */
export const reviewedPixelEnrollment = (root: string) => reviewedPixelRelease(root, "fleet");
/** Replays the disabled-device drills and their reviewed private qualification approval. */
export const reviewedPixelQualification = (root: string) => reviewedPixelRelease(root, "qualification");

const fieldApproval = Schema.Struct({
  schema: Schema.Literal(1), tag: Schema.String, publication: reviewFile, evidence: Schema.NonEmptyArray(reviewFile),
});
const fieldFingerprint = Schema.String.check(Schema.isPattern(/^Alpha\/alpha_stallion_phone\/stallion:17\/[A-Za-z0-9._-]+\/alpha\.[1-9][0-9]*\.[1-9][0-9]*:user\/release-keys$/));
const fieldSource = Schema.Struct({ fingerprint: fieldFingerprint, versionCode: Schema.Literal(37), sha256: reviewDigest });
const productionFieldBundle = Schema.Struct({
  schema: Schema.Literal("alpha-release-bundle/v1"), version: Schema.Int, pixel: Schema.Struct({ fingerprint: fieldFingerprint, buildNumber: Schema.String }),
  apk: Schema.Struct({ sha256: reviewDigest }),
  ota: Schema.Struct({ sha256: reviewDigest }), signedRecord: Schema.Struct({ sha256: reviewDigest }),
  systemUpdater: Schema.Struct({ packageName: Schema.Literal("ai.eliza.systemupdater"), versionCode: Schema.Int,
    certificateSha256: reviewDigest, sha256: reviewDigest, bytes: Schema.Int }),
});
const fieldObservation = Schema.Struct({
  schema: Schema.Literal(1), source: fieldSource, previousInput: Schema.Struct({
    keyboard: Schema.Struct({ theme: Schema.Literal(3) }), navigation: Schema.Literal("0"),
  }), installedUpdaterSha256: reviewDigest,
  confirmation: Schema.Literal("OwnerConfirmed"), osInstall: Schema.Literal("NativeUnattended"),
  targetFingerprint: Schema.String, appliedOtaSha256: reviewDigest, markerBefore: reviewDigest, markerAfter: reviewDigest,
  ...installedInput, laterLauncher: Schema.optionalKey(reviewFile),
});

/** Derives the field offer from the public production bundle and the reviewed physical result for each admitted source. */
export function reviewedFieldUpdater(root: string) {
  const approvalFile = join(root, "aosp/pixel10a-field-update.json");
  if (!existsSync(approvalFile)) return undefined;
  const approval = Schema.decodeUnknownSync(fieldApproval)(JSON.parse(readFileSync(approvalFile, "utf8")));
  const load = (ref: typeof reviewFile.Type): unknown => JSON.parse(readFileSync(reviewedEvidence(root, ref), "utf8"));
  const published = Schema.decodeUnknownSync(productionFieldBundle)(load(approval.publication));
  const updater = published.systemUpdater;
  const descriptor = Schema.decodeUnknownSync(Schema.Struct({ signer: Schema.Struct({ platformCertificateSha256: reviewDigest }) }))(
    JSON.parse(readFileSync(join(root, RELEASE), "utf8")));
  if (!publicProductionFingerprint(published.pixel.fingerprint) || !/^alpha\.[1-9][0-9]*\.[1-9][0-9]*$/.test(published.pixel.buildNumber) ||
      !published.pixel.fingerprint.endsWith("/" + published.pixel.buildNumber + ":user/release-keys") || published.version <= 0 ||
      (approval.tag !== "alpha-v" + published.version && approval.tag !== "alpha-os-" + published.pixel.buildNumber) || updater.versionCode <= 37 || updater.versionCode > 2147483647 ||
      updater.bytes <= 0 || updater.bytes > (16 << 20) || updater.certificateSha256 !== descriptor.signer.platformCertificateSha256) {
    throw new UsageError({ message: "The field offer requires an enrolled production Pixel updater" });
  }
  const boots = new Set<string>();
  const sources = approval.evidence.map(ref => {
    const result = Schema.decodeUnknownSync(fieldObservation)(load(ref));
    const { launcher } = result.input;
    const later = result.laterLauncher && parseLauncherOffer(readFileSync(reviewedEvidence(root, result.laterLauncher), "utf8"));
    const active = later ? later.signer && later.kept && later.offer.versionCode > published.version && later.offer.sha256 !== published.apk.sha256 &&
      launcher.versionCode === later.offer.versionCode && launcher.activeSha256 === later.offer.sha256 :
      launcher.versionCode === published.version && launcher.activeSha256 === published.apk.sha256;
    if (!active || launcher.productSha256 !== published.apk.sha256 || result.source.fingerprint === result.targetFingerprint ||
        result.input.bootIdSha256 !== result.bootIdSha256 || boots.has(result.bootIdSha256) ||
        result.installedUpdaterSha256 !== updater.sha256 || result.targetFingerprint !== published.pixel.fingerprint || result.input.fingerprint !== result.targetFingerprint ||
        result.appliedOtaSha256 !== published.ota.sha256 || result.markerBefore !== result.markerAfter) {
      throw new UsageError({ message: "Field evidence must show this confirmed updater, preserved data, and the published native OS on the same source" });
    }
    boots.add(result.bootIdSha256);
    return result.source;
  });
  if (new Set(sources.map(row => row.fingerprint)).size !== sources.length) throw new UsageError({ message: "Duplicate field source fingerprint" });
  reviewedPixelEnrollment(root);
  return { tag: approval.tag, bundleSha256: approval.publication.sha256, offer: { schema: 1, ...updater, sources } };
}

const fieldOffer = (argv: readonly string[]) => attempt(() => {
  flags(argv, { valued: [] });
  const offer = reviewedFieldUpdater(app);
  if (!offer) throw new UsageError({ message: "No production field updater has passed the source-device qualification" });
  return offer.offer;
});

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
  readonly assetsProfile: "core" | "suite" | "ocr";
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
  readonly themes: boolean;
  readonly heliboard?: boolean;
  readonly seedvault?: boolean;
  readonly nativeSuite?: boolean;
}

interface SuiteModuleStatus {
  readonly enabled: boolean;
  readonly present: boolean;
  readonly makefile: string | null;
  readonly makefileSha256: string | null;
  readonly blueprint: string | null;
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
    const assetsProfile = candidate.assetsProfile === "core" || candidate.assetsProfile === "suite" || candidate.assetsProfile === "ocr" ? candidate.assetsProfile : undefined;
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
    if (assetsProfile === undefined) problems.push(`apps[${index}].assetsProfile must be core, suite, or ocr`);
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

function checkModuleFiles(
  label: string,
  requiredFiles: readonly string[],
  enabled: boolean,
): { readonly present: boolean; readonly problems: string[] } {
  const missing = requiredFiles.filter((relative) => !existsSync(place(relative)));
  return {
    present: missing.length === 0,
    problems: enabled ? missing.map((relative) => `${label} missing ${relative}`) : [],
  };
}

type ModuleCheck = { readonly status: SuiteModuleStatus; readonly problems: readonly string[] };

function moduleCheck(enabled: boolean, present: boolean, makefile: string, blueprint: string, problems: readonly string[]): ModuleCheck {
  return {
    status: {
      enabled,
      present,
      makefile: present ? makefile : null,
      makefileSha256: present ? sha256File(place(makefile)) : null,
      blueprint: present ? blueprint : null,
    },
    problems,
  };
}

function validatePlatformModule(enabled: boolean, module: CheckedPlatformModule, signerHex: string): ModuleCheck {
  const directory = `aosp/${module}`;
  const { present, problems } = checkPlatformModule(module, place(directory), signerHex);
  return moduleCheck(enabled, present, `${directory}/${module}.mk`, `${directory}/Android.bp`, enabled ? problems : []);
}

function validateThemesModule(enabled: boolean): ModuleCheck {
  const makefile = `${SUITE_THEMES_DIR}/themes.mk`;
  const blueprint = `${SUITE_THEMES_DIR}/Android.bp`;
  const { present, problems } = checkModuleFiles("themes", [blueprint, makefile, `${SUITE_THEMES_DIR}/theme-packs.manifest.json`], enabled);
  if (enabled && present) {
    for (const file of walkFiles(place(SUITE_THEMES_DIR))) {
      if ([...FORBIDDEN_BINARY_EXTENSIONS].some((suffix) => file.toLowerCase().endsWith(suffix))) {
        problems.push(`themes must not contain binary artifact ${file}`);
      }
    }
  }
  return moduleCheck(enabled, present, makefile, blueprint, problems);
}

function validateNativeSuiteModule(enabled: boolean): ModuleCheck {
  const makefile = `${SUITE_NATIVE_DIR}/native-suite.mk`;
  const blueprint = `${SUITE_NATIVE_DIR}/Android.bp`;
  const privappFile = `${SUITE_NATIVE_DIR}/privapp-permissions-alpha-native-suite.xml`;
  const defaultPermsFile = `${SUITE_NATIVE_DIR}/default-permissions-alpha-native-suite.xml`;
  const provisionOobeManifest = `${SUITE_NATIVE_DIR}/patches/provision-oobe/manifest.json`;
  const provisionPrivappManifest = `${SUITE_NATIVE_DIR}/patches/provision-privapp/manifest.json`;
  const { present, problems } = checkModuleFiles(
    "native-suite",
    [blueprint, makefile, privappFile, defaultPermsFile, provisionOobeManifest, provisionPrivappManifest],
    enabled,
  );
  if (enabled) {
    if (NATIVE_SUITE_APKS.find((apk) => apk.moduleName === "AlphaCamera")?.applicationId !== NATIVE_CAMERA_PACKAGE) {
      problems.push("native-suite Camera package must match the secure camera overlay");
    }
    for (const file of walkFiles(place(SUITE_NATIVE_DIR))) {
      if ([...FORBIDDEN_BINARY_EXTENSIONS].some((suffix) => file.toLowerCase().endsWith(suffix))) {
        problems.push(`native-suite must not contain binary artifact ${file}`);
      }
    }
    if (present) {
      const bp = readFileSync(place(blueprint), "utf8");
      const mk = readFileSync(place(makefile), "utf8");
      const privapp = readFileSync(place(privappFile), "utf8");
      const defaultPerms = readFileSync(place(defaultPermsFile), "utf8");
      for (const spec of NATIVE_SUITE_APKS) {
        if (!bp.includes(`name: "${spec.moduleName}"`) || !bp.includes(`apk: "apks/${spec.apkName}"`)) {
          problems.push(`native-suite Android.bp missing module ${spec.moduleName}`);
        }
        if (!mk.includes(spec.moduleName)) {
          problems.push(`native-suite.mk missing ${spec.moduleName}`);
        }
      }
      if (!bp.includes('name: "AlphaNativeSuiteDefaultPermissions"')) {
        problems.push("native-suite Android.bp missing module AlphaNativeSuiteDefaultPermissions");
      }
      if (!mk.includes("AlphaNativeSuiteDefaultPermissions")) {
        problems.push("native-suite.mk missing AlphaNativeSuiteDefaultPermissions");
      }
      if (privapp.includes("com.google.android") || privapp.includes("com.android.vending")) {
        problems.push("native-suite privapp-permissions must never grant privileges to Google packages");
      }
      for (const forbidden of NATIVE_SUITE_FORBIDDEN_PRIVAPP) {
        if (privapp.includes(forbidden)) {
          problems.push(`native-suite privapp-permissions must not grant ${forbidden}`);
        }
      }
      if (defaultPerms.includes("com.google.android") || defaultPerms.includes("com.android.vending")) {
        problems.push("native-suite default-permissions must never grant permissions to Google packages");
      }
      if (defaultPerms.includes('fixed="true"')) {
        problems.push("native-suite default-permissions must remain user-revocable (fixed=\"false\")");
      }
      for (const choice of ownersChoices) {
        if (defaultPerms.includes(choice)) {
          problems.push(`native-suite default-permissions must not grant owner choice ${choice}`);
        }
      }
      for (const [label, manifestRel, expectedProject] of [
        ["provision-oobe", provisionOobeManifest, "packages/apps/Provision"],
        ["provision-privapp", provisionPrivappManifest, "frameworks/base"],
      ] as const) {
        const parsed = JSON.parse(readFileSync(place(manifestRel), "utf8")) as unknown;
        if (!isRecord(parsed) || parsed.project !== expectedProject || typeof parsed.patch !== "string" || typeof parsed.patchSha256 !== "string") {
          problems.push(`native-suite ${label} manifest has invalid schema or project`);
          continue;
        }
        const patchFile = join(dirname(place(manifestRel)), parsed.patch);
        if (!existsSync(patchFile) || sha256File(patchFile) !== parsed.patchSha256) {
          problems.push(`native-suite ${label} patch digest mismatch`);
          continue;
        }
        if (label === "provision-privapp") {
          const patchText = readFileSync(patchFile, "utf8");
          if (patchText.includes("com.google.android") || patchText.includes("com.android.vending")) {
            problems.push("native-suite provision-privapp must never grant privileges to Google packages");
          }
        }
      }
    }
  }
  return moduleCheck(enabled, present, makefile, blueprint, problems);
}

function validateLauncher3Module(enabled: boolean): ModuleCheck {
  const blueprint = `${SUITE_LAUNCHER3_DIR}/Android.bp`;
  const makefile = `${SUITE_LAUNCHER3_DIR}/launcher3.mk`;
  const hasBlueprint = existsSync(place(blueprint));
  const hasMakefile = existsSync(place(makefile));
  const problems: string[] = [];
  if (enabled && !hasBlueprint) problems.push(`launcher3 missing ${blueprint}`);
  return {
    status: {
      enabled,
      present: hasBlueprint,
      makefile: hasMakefile ? makefile : null,
      makefileSha256: hasMakefile ? sha256File(place(makefile)) : null,
      blueprint: hasBlueprint ? blueprint : null,
    },
    problems,
  };
}

function suiteModuleSelection(switches: ReadonlySet<string>, target: Target | undefined): SuiteModuleSelection {
  const explicit = [
    "with-launcher3",
    "with-control-bridge",
    "with-sandboxed-play",
    "with-themes",
    "with-heliboard",
    "with-seedvault",
    "with-native-ui",
  ].some((name) => switches.has(name));
  if (explicit) {
    return {
      launcher3: switches.has("with-launcher3"),
      controlBridge: switches.has("with-control-bridge"),
      sandboxedPlay: switches.has("with-sandboxed-play"),
      themes: switches.has("with-themes"),
      heliboard: switches.has("with-heliboard"),
      seedvault: switches.has("with-seedvault"),
      nativeSuite: switches.has("with-native-ui"),
    };
  }
  return {
    launcher3: existsSync(place(`${SUITE_LAUNCHER3_DIR}/Android.bp`)),
    controlBridge: true,
    sandboxedPlay: true,
    themes: existsSync(place(`${SUITE_THEMES_DIR}/Android.bp`)),
    heliboard: target !== "Pixel10a" && existsSync(place(`${SUITE_HELIBOARD_DIR}/Android.bp`)),
    seedvault: existsSync(place(`${SUITE_SEEDVAULT_DIR}/Android.bp`)),
    nativeSuite: false,
  };
}

function suiteModuleName(entry: SuiteAppEntry): string {
  if (entry.id === "core") return "AlphaPhone";
  const camel = entry.id
    .split("-")
    .map((part) => (part.length > 0 ? `${part[0]?.toUpperCase() ?? ""}${part.slice(1)}` : ""))
    .join("");
  return `Alpha${camel}App`;
}

function suiteAppIsPrivileged(entry: SuiteAppEntry): boolean {
  return entry.permissions.some((permission) => PRIVILEGED_SUITE_PERMISSIONS.has(permission));
}

function privilegedPermissionsForSuiteApp(entry: SuiteAppEntry): readonly string[] {
  return entry.permissions.filter((permission) => PRIVILEGED_SUITE_PERMISSIONS.has(permission));
}

/** The suite's own apps: every registry entry but core, which is Alpha's launcher and is staged as `pnpm aosp stage` stages it. */
const suiteOwnApps = (apps: readonly SuiteAppEntry[]) => apps.filter((entry) => entry.id !== "core");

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

function renderSuiteConfigFs(stagedLibraries: readonly StagedNativeLibrary[]): string {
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

function writeSuitePrivappPermissions(outputDir: string, apps: readonly SuiteAppEntry[]): readonly string[] {
  const privileged = apps.filter((entry) => suiteAppIsPrivileged(entry));
  if (privileged.length === 0) return [];
  mkdirSync(join(outputDir, "permissions"), { recursive: true });
  writeFileSync(join(outputDir, "permissions/privapp-permissions-alpha-suite.xml"), [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<permissions>",
    ...privileged.map((entry) => [
      `    <privapp-permissions package="${entry.applicationId}">`,
      ...privilegedPermissionsForSuiteApp(entry).map((permission) => `        <permission name="${permission}" />`),
      "    </privapp-permissions>",
    ].join("\n")),
    "</permissions>",
    "",
  ].join("\n"), { flag: "wx" });
  return ["permissions/privapp-permissions-alpha-suite.xml"];
}

const CUTTLEFISH_UPDATER_UNAVAILABLE = "Alpha Cuttlefish needs a qualified system update feed and matching OTA certificate before building an OS";
const PIXEL_UPDATER_REQUIRED = "include vendor/alphaphone/brand/image-features/require-system-updater.mk";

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
    "# Alpha Cuttlefish x86_64 phone product definition.",
    `$(error ${CUTTLEFISH_UPDATER_UNAVAILABLE})`,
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

function writeSuiteOverlayConfig(
  outputDir: string,
  modules: {
    readonly launcher3: SuiteModuleStatus;
    readonly sandboxedPlay: SuiteModuleStatus;
    readonly heliboard: SuiteModuleStatus;
  },
): string {
  const overlayConfigDir = join(outputDir, "overlay-config");
  mkdirSync(overlayConfigDir, { recursive: true });
  const hasBranding = existsSync(place(SUITE_BRANDING_MAKEFILE));
  const immutablePackages = [
    "android.auto_generated_rro_product__",
    ...(hasBranding ? ["ai.alphacompute.alpha.overlay.framework"] : []),
    "ai.alphacompute.alpha.overlay.roles",
    ALPHA_TELECOM_OVERLAY_PACKAGE,
    ...(modules.sandboxedPlay.enabled ? ["ai.alphacompute.alpha.overlay.webview"] : []),
    ...(modules.launcher3.enabled ? ["ai.alphacompute.alpha.overlay.launcher3"] : []),
    ...(modules.heliboard.enabled
      ? ["ai.alphacompute.alpha.overlay.heliboard.ime", "ai.alphacompute.alpha.overlay.heliboard.oled"]
      : []),
    ...(hasBranding
      ? [
        "ai.alphacompute.alpha.overlay.navigation",
        "ai.alphacompute.alpha.overlay.settingsprovider",
        "ai.alphacompute.alpha.overlay.settings",
        "ai.alphacompute.alpha.overlay.systemui",
      ]
      : []),
  ];
  const xml = [
    '<?xml version="1.0" encoding="utf-8"?>',
    "<config>",
    ...immutablePackages.map((pkg) => `    <overlay package="${pkg}" mutable="false" enabled="true" />`),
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
  modules: {
    readonly launcher3: SuiteModuleStatus;
    readonly controlBridge: SuiteModuleStatus;
    readonly sandboxedPlay: SuiteModuleStatus;
    readonly themes: SuiteModuleStatus;
    readonly heliboard: SuiteModuleStatus;
    readonly seedvault: SuiteModuleStatus;
    readonly nativeSuite: SuiteModuleStatus;
  },
  hasNatives: boolean,
): string {
  const own = suiteOwnApps(apps);
  const packages = [
    ...own.map((entry) => suiteModuleName(entry)),
    ALPHA_ROLES_OVERLAY_MODULE,
    ALPHA_TELECOM_OVERLAY_MODULE,
    ...(own.some((entry) => suiteAppIsPrivileged(entry)) ? [ALPHA_SUITE_PRIVAPP_PERMISSIONS_MODULE] : []),
    ...(modules.launcher3.enabled ? ["Launcher3QuickStep"] : []),
  ];
  const lines: string[] = [
    `# Alpha multi-APK suite product configuration (${target}).`,
    "alpha_suite_dir := $(patsubst %/,%,$(dir $(lastword $(MAKEFILE_LIST))))",
    target === "Pixel10a" ? PIXEL_UPDATER_REQUIRED : `$(error ${CUTTLEFISH_UPDATER_UNAVAILABLE})`,
    `$(call inherit-product, $(alpha_suite_dir)/${SUITE_LAUNCHER_DIR}/product.mk)`,
    `$(call inherit-product, $(alpha_suite_dir)/${SUITE_LAUNCHER_POLICY_DIR}/product.mk)`,
    "PRODUCT_PACKAGES += \\",
    ...packages.map((name, index) => `    ${name}${index + 1 < packages.length ? " \\" : ""}`),
    "PRODUCT_COPY_FILES += \\",
    "    $(alpha_suite_dir)/overlay-config/config.xml:$(TARGET_COPY_OUT_PRODUCT)/overlay/config/config.xml",
    ...(hasNatives ? ["TARGET_FS_CONFIG_GEN += $(alpha_suite_dir)/config.fs"] : []),
  ];
  if (existsSync(place(SUITE_BRANDING_MAKEFILE))) {
    lines.push("$(call inherit-product, $(alpha_suite_dir)/branding/branding.mk)");
  }
  if (existsSync(place(SUITE_BRANDING_LAUNCHER_POLICY_DIR))) {
    lines.push("SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += $(alpha_suite_dir)/branding/launcher-policy");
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
  if (modules.themes.enabled && modules.themes.makefile !== null) {
    lines.push("$(call inherit-product, $(alpha_suite_dir)/themes/themes.mk)");
  }
  if (modules.heliboard.enabled && modules.heliboard.makefile !== null) {
    lines.push("$(call inherit-product, $(alpha_suite_dir)/heliboard/heliboard.mk)");
  }
  if (modules.seedvault.enabled && modules.seedvault.makefile !== null) {
    lines.push("$(call inherit-product, $(alpha_suite_dir)/seedvault/seedvault.mk)");
  }
  if (modules.nativeSuite.enabled && modules.nativeSuite.makefile !== null) {
    lines.push("$(call inherit-product, $(alpha_suite_dir)/native-suite/native-suite.mk)");
  }
  return `${lines.join("\n")}\n`;
}

function renderSuiteBlueprint(
  apps: readonly SuiteAppEntry[],
  stagedLibraries: readonly StagedNativeLibrary[],
  withNativeUi = false,
): string {
  const nativeByApp = new Map<string, StagedNativeLibrary[]>();
  for (const library of stagedLibraries) {
    const existing = nativeByApp.get(library.appId) ?? [];
    existing.push(library);
    nativeByApp.set(library.appId, existing);
  }
  const own = suiteOwnApps(apps);
  const appBlocks = own.map((entry) => {
    const privileged = suiteAppIsPrivileged(entry);
    const appNative = nativeByApp.get(entry.id) ?? [];
    const requiredModules = [
      ...(privileged ? [ALPHA_SUITE_PRIVAPP_PERMISSIONS_MODULE] : []),
      ...appNative.map((library) => library.nativeModuleName),
    ];
    const baseOverrides = SUITE_STOCK_OVERRIDES[entry.id] ?? [];
    const overrides = withNativeUi
      ? baseOverrides.filter((name) => !NATIVE_SUITE_STOCK_OVERRIDES.has(name))
      : baseOverrides;
    return [
      "android_app_import {",
      `    name: "${suiteModuleName(entry)}",`,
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
  const etcBlocks = own.some((entry) => suiteAppIsPrivileged(entry)) ? [
    [
      "prebuilt_etc {",
      `    name: "${ALPHA_SUITE_PRIVAPP_PERMISSIONS_MODULE}",`,
      '    src: "permissions/privapp-permissions-alpha-suite.xml",',
      '    sub_dir: "permissions",',
      '    filename: "privapp-permissions-alpha-suite.xml",',
      "    product_specific: true,",
      "}",
    ].join("\n"),
  ] : [];
  const blocks = [
    'package {\n    default_applicable_licenses: ["Android-Apache-2.0"],\n}',
    ...appBlocks,
    ...nativeBlocks,
    ...etcBlocks,
  ];
  return `${blocks.join("\n\n")}\n`;
}

function writeAlphaRolesOverlay(
  outputDir: string,
  effectiveRoles: Readonly<Record<string, string>>,
): void {
  const rolesDir = join(outputDir, "roles");
  const valuesDir = join(rolesDir, "res", "values");
  mkdirSync(valuesDir, { recursive: true });
  const bp = [
    'package {',
    '    default_applicable_licenses: ["Android-Apache-2.0"],',
    '}',
    "",
    "runtime_resource_overlay {",
    `    name: "${ALPHA_ROLES_OVERLAY_MODULE}",`,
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
    `    <string name="config_defaultBrowser" translatable="false">${effectiveRoles.BROWSER}</string>`,
    `    <string name="config_defaultNotes" translatable="false">${effectiveRoles.NOTES}</string>`,
    '    <bool name="config_enableDefaultNotes">true</bool>',
    ...(effectiveRoles.DIALER !== undefined ? [`    <string name="config_defaultDialer" translatable="false">${effectiveRoles.DIALER}</string>`] : []),
    ...(effectiveRoles.SMS !== undefined ? [`    <string name="config_defaultSms" translatable="false">${effectiveRoles.SMS}</string>`] : []),
    ...(effectiveRoles.SYSTEM_GALLERY !== undefined ? [`    <string name="config_systemGallery" translatable="false">${effectiveRoles.SYSTEM_GALLERY}</string>`] : []),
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
  writeFileSync(jsonPath, `${JSON.stringify({ schemaVersion: 1, roles: effectiveRoles }, null, 2)}\n`, { flag: "wx" });
  if (effectiveRoles.DIALER === ALPHA_NATIVE_PHONE_PACKAGE) {
    writeTelecomOverlay(join(rolesDir, "telecom"), ALPHA_NATIVE_PHONE_INCALL_CLASS, ALPHA_NATIVE_PHONE_DIALER_CLASS);
  }
}

/** Rewrites Launcher3 partner_default_layout.xml in place for native-suite images, replacing skipped suite icons and ensuring AlphaAssistant is placed on page 0. */
export function renderNativePartnerDefaultLayout(baseXml: string): string {
  let updated = baseXml;
  for (const spec of NATIVE_SUITE_APKS) {
    if (spec.replacesSuitePackage === null || spec.launcherActivity === null) continue;
    const escapedSuitePkg = spec.replacesSuitePackage.replaceAll(".", "\\.");
    const pattern = new RegExp(
      `(<favorite\\s+className=")ai\\.alphacompute\\.suiteapp\\.SuiteAppActivity("\\s+packageName=")${escapedSuitePkg}(")`,
      "g",
    );
    updated = updated.replace(pattern, `$1${spec.launcherActivity}$2${spec.applicationId}$3`);
  }
  const assistant = NATIVE_SUITE_APKS.find((spec) => spec.moduleName === "AlphaAssistant");
  if (assistant !== undefined && assistant.launcherActivity !== null && !updated.includes(`packageName="${assistant.applicationId}"`)) {
    const pinnedAssistant = [
      "    <favorite",
      `        className="${assistant.launcherActivity}"`,
      `        packageName="${assistant.applicationId}"`,
      '        screen="0"',
      '        x="2"',
      '        y="3" />',
    ].join("\n");
    updated = updated.replace("</favorites>", `${pinnedAssistant}\n</favorites>`);
  }
  return updated;
}

function stageBrandingDirectory(output: string, withNativeUi: boolean): boolean {
  if (!existsSync(place(SUITE_BRANDING_DIR))) return false;
  copyDirectoryTreeClean(place(SUITE_BRANDING_DIR), join(output, "branding"));
  const audioMakefile = join(output, "branding/alpha-audio.mk");
  if (existsSync(audioMakefile)) {
    const expectedAudioFiles = [
      "branding/audio/Alpha_Ringtone.ogg",
      "branding/audio/Alpha_Notification.ogg",
      "branding/audio/Alpha_Alarm.ogg",
    ] as const;
    for (const relPath of expectedAudioFiles) {
      const audioFile = join(output, relPath);
      if (!existsSync(audioFile)) throw new Error(`Missing staged Alpha audio file: ${audioFile}`);
      const header = readFileSync(audioFile).subarray(0, 4).toString("ascii");
      if (header !== "OggS") throw new Error(`Invalid OGG header in staged Alpha audio file: ${audioFile}`);
    }
  }
  if (withNativeUi) {
    const secureCameraOverlay = join(
      output,
      "branding/overlay/frameworks/base/packages/SystemUI/res/values/alpha-secure-camera.xml",
    );
    if (!existsSync(secureCameraOverlay)) throw new Error(`Missing staged secure-camera overlay: ${secureCameraOverlay}`);
    writeFileSync(secureCameraOverlay, renderNativeSecureCameraOverlay(readFileSync(secureCameraOverlay, "utf8")));
  }
  return true;
}

function resolveNativeApkSource(nativeApksDir: string, spec: NativeSuiteApkSpec, sharedWithThinDir: boolean): string | undefined {
  const candidates = [
    spec.apkName,
    `${spec.applicationId}.apk`,
    ...spec.gradleAliases,
    ...(sharedWithThinDir ? [] : spec.isolatedAliases),
  ];
  for (const name of candidates) {
    const candidate = join(nativeApksDir, name);
    if (existsSync(candidate)) return candidate;
  }
  return undefined;
}

function readApkSignerSha256(apkFile: string, apksigner: string, label: string): string {
  let stdout: string;
  try {
    stdout = execFileSync(apksigner, ["verify", "--print-certs", apkFile], {
      encoding: "utf8",
      stdio: ["ignore", "pipe", "pipe"],
    });
  } catch (error) {
    const detail = error instanceof Error ? error.message : String(error);
    throw new StageRefused({
      problems: [`${label} failed apksigner verification: ${detail}`],
      message: `Refusing suite stage: ${label} failed apksigner verification`,
    });
  }
  const matches = [...stdout.matchAll(/Signer #\d+ certificate SHA-256 digest:\s*([0-9a-fA-F]{64})/gi)].map((m) => (m[1] ?? "").toLowerCase());
  if (matches.length !== 1 || matches[0] === undefined) {
    throw new StageRefused({
      problems: [`${label} must carry exactly one verified APK signer certificate (found ${matches.length})`],
      message: `Refusing suite stage: ${label} does not carry a single verified APK signer certificate`,
    });
  }
  return matches[0];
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
    ? [
      "launcher.apk",
      "launcher-debug.apk",
      "launcher-release.apk",
      "app-launcher-debug.apk",
      "app-launcher-release.apk",
      "alpha-launcher-debug.apk",
      "core.apk",
      "core-debug.apk",
      "core-release.apk",
      "app-core-debug.apk",
      "app-core-release.apk",
      "alpha-core-debug.apk",
      "ai.alphacompute.alphaphone.apk",
    ]
    : [`${appId}.apk`, `${appId}-debug.apk`, `${appId}-release.apk`, `alpha-suite-${appId}-release.apk`, `alpha-suite-${appId}-debug.apk`, `ai.alphacompute.${appId}.apk`];
  for (const name of candidates) {
    const candidate = join(apksDir, name);
    if (existsSync(candidate)) return candidate;
  }
  return undefined;
}

function readReleaseSignerSha256(): string {
  const raw = json(RELEASE_SIGNER);
  if (!isRecord(raw) || typeof raw.signerSha256 !== "string" || !HEX_64.test(raw.signerSha256)) {
    throw new InputUnreadable({ message: `${RELEASE_SIGNER} does not contain a valid signerSha256` });
  }
  return raw.signerSha256;
}

/** Validates the multi-APK suite registry and selected AOSP platform modules. */
export function validateSuiteState(options: { readonly registryFile?: string; readonly selection: SuiteModuleSelection }) {
  const registryPath = options.registryFile ?? place(SUITE_REGISTRY);
  if (!existsSync(registryPath)) {
    throw new StageRefused({ problems: [`missing suite registry ${registryPath}`], message: `Refusing suite command: missing ${registryPath}` });
  }
  const parsed = parseSuiteRegistry(JSON.parse(readFileSync(registryPath, "utf8")) as unknown);
  const signerHex = readReleaseSignerSha256();
  const launcher3 = validateLauncher3Module(options.selection.launcher3);
  const controlBridge = validatePlatformModule(options.selection.controlBridge, "control-bridge", signerHex);
  const sandboxedPlay = validatePlatformModule(options.selection.sandboxedPlay, "sandboxed-play", signerHex);
  const themes = validateThemesModule(options.selection.themes);
  const heliboard = validatePlatformModule(options.selection.heliboard === true, "heliboard", signerHex);
  const seedvault = validatePlatformModule(options.selection.seedvault === true, "seedvault", signerHex);
  const nativeSuite = validateNativeSuiteModule(options.selection.nativeSuite === true);
  const problems = [
    ...parsed.problems,
    ...launcher3.problems,
    ...controlBridge.problems,
    ...sandboxedPlay.problems,
    ...themes.problems,
    ...heliboard.problems,
    ...seedvault.problems,
    ...nativeSuite.problems,
  ];
  if (problems.length > 0 || parsed.registry === undefined) {
    throw new StageRefused({ problems, message: `Refusing Alpha suite: ${problems.join("; ")}` });
  }
  return {
    registryPath,
    registrySha256: sha256File(registryPath),
    signerSha256: signerHex,
    registry: parsed.registry,
    modules: {
      launcher3: launcher3.status,
      controlBridge: controlBridge.status,
      sandboxedPlay: sandboxedPlay.status,
      themes: themes.status,
      heliboard: heliboard.status,
      seedvault: seedvault.status,
      nativeSuite: nativeSuite.status,
    },
  };
}

const validateSuiteFor = (switches: ReadonlySet<string>, registryFile: string | undefined, target?: Target) => {
  const selection = suiteModuleSelection(switches, target);
  return validateSuiteState({
    ...(registryFile === undefined ? {} : { registryFile }),
    selection,
  });
};

/** Stages a headless Alpha Core APK (no CATEGORY_HOME) into the privileged launcher overlay directory when Launcher3 owns Home (spec/app/image/index.md). */
const stageHeadlessCore = (options: {
  readonly output: string; readonly apk: string; readonly target: Target;
  readonly descriptor: Readonly<Record<string, unknown>>; readonly tree: string;
}) => Effect.gen(function* () {
  const { manifestFacts, readNativeLibraries, renderOverlay, validateDescriptor } = yield* elizaOs();
  const valid = yield* validateDescriptor(options.descriptor);
  const facts = manifestFacts(options.tree);
  if (!facts.application.declared || facts.packageName !== valid.packageName) {
    return yield* new StageRefused({
      problems: [`headless core APK package ${facts.packageName ?? "unknown"} does not match ${valid.packageName}`],
      message: `Refusing suite stage: headless core APK must declare <application> for ${valid.packageName}`,
    });
  }
  const autofillService = facts.components.find((component) => component.tag === "service" && component.permission === "android.permission.BIND_AUTOFILL_SERVICE")?.name;
  if (autofillService === undefined) {
    return yield* new StageRefused({
      problems: ["headless core APK declares no Autofill service"],
      message: "Refusing suite stage: a headless core APK must declare a service protected by android.permission.BIND_AUTOFILL_SERVICE",
    });
  }
  const declared = new Set(facts.permissions);
  const missingPermissions = [...alphaPrivileged, ...firstBootGrants].filter((name) => !declared.has(name));
  if (missingPermissions.length > 0) {
    return yield* new StageRefused({
      problems: missingPermissions.map((name) => `headless core APK missing permission ${name}`),
      message: `Refusing suite stage: headless core APK does not declare ${missingPermissions.join(", ")}`,
    });
  }
  const abi = NATIVE_ABI[options.target];
  const abiTag = options.target === "Cuttlefish" ? "X86_64" : "Arm64";
  const arch = NATIVE_ARCH[options.target];
  const natives = yield* readNativeLibraries(yield* attempt(() => readFileSync(options.apk)), options.apk);
  const forAbi = natives.filter((entry) => entry.library.abi === abiTag);
  const invalidNatives = forAbi.filter((entry) => entry.library.check !== "EntryValid");
  if (invalidNatives.length > 0) {
    return yield* new StageRefused({
      problems: invalidNatives.map((entry) => `${entry.entry}: ${entry.library.check}`),
      message: `Refusing suite stage: invalid native library in headless core APK (${invalidNatives.map((entry) => entry.entry).join(", ")})`,
    });
  }
  const installed = new Set(forAbi.map((entry) => entry.library.name));
  const missing = Object.values(headlessRuntime).filter((name) => !installed.has(name));
  if (missing.length) {
    const problems = missing.map((name) => `headless core APK missing ${name} for ${abi}`);
    return yield* new StageRefused({ problems, message: `Refusing suite stage: ${problems.join("; ")}` });
  }
  const nativeOverlay = {
    abi,
    rule: "soong" as const,
    libraries: forAbi.map((entry) => ({ name: entry.library.name, sha256: entry.sha256 })),
  };
  const rendered = renderOverlay(valid, nativeOverlay);
  yield* attempt(() => {
    mkdirSync(options.output);
    copyFileSync(options.apk, join(options.output, "Launcher.apk"));
    for (const [relativePath, content] of Object.entries(rendered)) {
      const targetPath = join(options.output, relativePath);
      mkdirSync(dirname(targetPath), { recursive: true });
      writeFileSync(targetPath, content, { flag: "wx" });
    }
    for (const entry of forAbi) {
      const targetPath = join(options.output, `native-${arch}`, entry.library.name);
      mkdirSync(dirname(targetPath), { recursive: true });
      writeFileSync(targetPath, entry.data, { flag: "wx" });
    }
  });
  return {
    autofillService,
    evidence: {
      mode: "HeadlessCoreSuite" as const,
      packageName: valid.packageName,
      moduleName: valid.moduleName,
      apkSha256: valid.apkSha256,
      certificateSha256: valid.certificateSha256,
      nativeLibraries: forAbi.map((entry) => entry.library.name),
    },
  };
});

function effectiveSuiteApps<T extends { readonly id: string; readonly defaultRoles: readonly string[] }>(
  stagedApps: readonly T[],
  headlessCore: boolean,
  withNativeUi: boolean,
): readonly T[] {
  const dropped = new Set([
    ...(headlessCore ? ["ROLE_HOME"] : []),
    ...(headlessCore && withNativeUi ? ["ROLE_DIALER", "ROLE_SMS"] : []),
  ]);
  return dropped.size > 0
    ? stagedApps.map((app) => (app.id === "core" ? { ...app, defaultRoles: app.defaultRoles.filter((role) => !dropped.has(role)) } : app))
    : stagedApps;
}

/** Stages Alpha's launcher into a suite as `pnpm aosp stage` does, with the same descriptor, provisioning and policy, or a headless core that keeps every access but Home (and delegates Dialer/SMS to native Phone/Messages when `--with-native-ui` is enabled), and refuses it unless it holds everything it asks for. */
const stageSuiteLauncher = (options: {
  readonly output: string; readonly apk: string; readonly aospSource: string; readonly aapt: string; readonly apksigner: string;
  readonly target: Target; readonly moduleName: string; readonly packageName: string; readonly withLauncher3: boolean; readonly withNativeUi: boolean;
}) => Effect.gen(function* () {
  const os = yield* elizaOs();
  const sourceTree = yield* os.aaptManifestTree(options.apk, { aapt: options.aapt });
  const core = coreShapeOf(sourceTree, os);
  if (!coreAdmitted(core, options.withLauncher3)) {
    return yield* new StageRefused({
      problems: ["headless core APK requires --with-launcher3"],
      message: "Refusing suite stage: a headless core APK declares no CATEGORY_HOME activity and requires --with-launcher3",
    });
  }
  const descriptor = { ...(yield* os.createDevelopmentLauncherDescriptor({ identity: { brand: "alpha", moduleName: options.moduleName, packageName: options.packageName }, apk: options.apk, apksigner: options.apksigner, development: true })), ...alphaPermissions };
  const scratch = yield* attempt(() => mkdtempSync(join(tmpdir(), "alpha-suite-launcher-")));
  return yield* Effect.ensuring(Effect.gen(function* () {
    const launcherDir = join(options.output, SUITE_LAUNCHER_DIR);
    const policyDir = join(options.output, SUITE_LAUNCHER_POLICY_DIR);
    const nativeTelephony = core === "HeadlessCore" && options.withNativeUi;
    const uiRoles = options.withNativeUi ? ALPHA_NATIVE_DEFAULT_ROLES : ALPHA_DEFAULT_ROLES;
    const roleOverrides = nativeTelephony ? { ...uiRoles, DIALER: ALPHA_NATIVE_PHONE_PACKAGE, SMS: ALPHA_NATIVE_MESSAGES_PACKAGE } : uiRoles;
    yield* attempt(() => writeAlphaRolesOverlay(options.output, roleOverrides));
    const writePolicy = Effect.gen(function* () {
      yield* attempt(() => { mkdirSync(policyDir); writeFileSync(join(policyDir, "product.mk"), "", { flag: "wx" }); });
      yield* writeLauncherPolicy(policyDir, options.packageName, yield* os.aaptManifestTree(join(launcherDir, "Launcher.apk"), { aapt: options.aapt }), { telephonyDefaults: !nativeTelephony });
    });
    const evidence = core === "HeadlessCore"
      ? yield* Effect.gen(function* () {
        const staged = yield* stageHeadlessCore({ output: launcherDir, apk: options.apk, target: options.target, descriptor, tree: sourceTree });
        yield* writePolicy;
        yield* attempt(() => writeHeadlessCoreProvisioning(policyDir, options.packageName, staged.autofillService));
        return staged.evidence;
      })
      : yield* Effect.gen(function* () {
        const descriptorFile = join(scratch, "launcher.json");
        yield* attempt(() => writeFileSync(descriptorFile, `${JSON.stringify(descriptor, null, 2)}\n`, { flag: "wx", mode: 0o600 }));
        const staged = yield* os.stageLauncher({
          descriptor: descriptorFile, apk: options.apk, output: launcherDir, aapt: options.aapt, apksigner: options.apksigner, development: true,
          nativeAbi: NATIVE_ABI[options.target], nativeInstall: "soong", provisioning: launcherProvisioning(false),
        });
        yield* writePolicy;
        return staged.evidence;
      });
    const report = yield* refuseUnheldLauncher(options.output, options.apk, options.aospSource, options.aapt, options.packageName, core, options.withNativeUi);
    return { launcher: { evidence, apkSha256: descriptor.apkSha256, headlessCore: core === "HeadlessCore", ...report }, roleOverrides };
  }), Effect.sync(() => rmSync(scratch, { recursive: true, force: true })));
});

function resolveAndVerifyNativeApks(options: {
  readonly withNativeUi: boolean;
  readonly nativeApksDir: string;
  readonly sharedNativeDir: boolean;
  readonly coreApk: string;
  readonly apksigner: string;
  readonly requireReleaseSigner: boolean;
  readonly expectedReleaseSignerSha256: string;
}) {
  if (!options.withNativeUi) {
    if (options.requireReleaseSigner) {
      const coreSignerSha256 = readApkSignerSha256(options.coreApk, options.apksigner, "core APK");
      if (coreSignerSha256 !== options.expectedReleaseSignerSha256) {
        throw new StageRefused({
          problems: [`core APK signer ${coreSignerSha256} does not match release-signer.json ${options.expectedReleaseSignerSha256}`],
          message: `Refusing suite stage: core APK signer ${coreSignerSha256} does not match release-signer.json`,
        });
      }
    }
    return [];
  }
  const missing: string[] = [];
  const rows = NATIVE_SUITE_APKS.map((spec) => {
    const apkFile = resolveNativeApkSource(options.nativeApksDir, spec, options.sharedNativeDir);
    if (apkFile === undefined) missing.push(`missing native APK ${spec.apkName} in ${options.nativeApksDir}`);
    return {
      spec,
      apkFile: apkFile ?? "",
      apkSha256: apkFile !== undefined ? sha256File(apkFile) : "",
    };
  });
  if (missing.length > 0) {
    throw new StageRefused({ problems: missing, message: `Refusing suite stage: ${missing.join("; ")}` });
  }
  const coreSignerSha256 = readApkSignerSha256(options.coreApk, options.apksigner, "core APK");
  if (options.requireReleaseSigner && coreSignerSha256 !== options.expectedReleaseSignerSha256) {
    throw new StageRefused({
      problems: [`core APK signer ${coreSignerSha256} does not match release-signer.json ${options.expectedReleaseSignerSha256}`],
      message: `Refusing suite stage: core APK signer ${coreSignerSha256} does not match release-signer.json`,
    });
  }
  const signerProblems: string[] = [];
  const verified = rows.map((row) => {
    const certificateSha256 = readApkSignerSha256(row.apkFile, options.apksigner, `native APK ${row.spec.apkName}`);
    const matchesCoreSigner = certificateSha256 === coreSignerSha256;
    if (!matchesCoreSigner) {
      signerProblems.push(`native APK ${row.spec.apkName} signer ${certificateSha256} does not match Core signer ${coreSignerSha256}`);
    }
    return {
      ...row,
      certificateSha256,
      matchesCoreSigner,
      matchesReleaseSigner: certificateSha256 === options.expectedReleaseSignerSha256,
    };
  });
  if (signerProblems.length > 0) {
    throw new StageRefused({ problems: signerProblems, message: `Refusing suite stage: ${signerProblems.join("; ")}` });
  }
  return verified;
}

function stageNativeSuiteDirectory(
  output: string,
  resolvedNativeApks: readonly { readonly spec: NativeSuiteApkSpec; readonly apkFile: string }[],
): boolean {
  if (!existsSync(place(SUITE_NATIVE_DIR))) return false;
  const nativeOut = join(output, "native-suite");
  const nativeApksOut = join(nativeOut, "apks");
  mkdirSync(nativeApksOut, { recursive: true });
  for (const filename of [
    "Android.bp",
    "native-suite.mk",
    "privapp-permissions-alpha-native-suite.xml",
    "default-permissions-alpha-native-suite.xml",
  ]) {
    copyFileSync(place(`${SUITE_NATIVE_DIR}/${filename}`), join(nativeOut, filename));
  }
  for (const row of resolvedNativeApks) {
    copyFileSync(row.apkFile, join(nativeApksOut, row.spec.apkName));
  }
  return true;
}

const suite = (argv: readonly string[]) => Effect.gen(function* () {
  const [subcommand, ...rest] = argv;
  switch (subcommand) {
    case "validate": {
      const found = yield* attempt(() => flags(rest, {
        valued: ["registry"],
        switches: ["with-launcher3", "with-control-bridge", "with-sandboxed-play", "with-themes", "with-heliboard", "with-seedvault", "with-native-ui"],
      }));
      const checked = yield* attempt(() => validateSuiteFor(found.switches, found.values.registry));
      const withNativeUi = checked.modules.nativeSuite.enabled;
      const activeApps = withNativeUi
        ? checked.registry.apps.filter((entry) => !NATIVE_SUITE_REPLACED_SUITE_IDS.has(entry.id))
        : checked.registry.apps;
      return {
        valid: true,
        schemaVersion: checked.registry.schemaVersion,
        registrySha256: checked.registrySha256,
        signerSha256: checked.signerSha256,
        corePackage: checked.registry.corePackage,
        ipcPermission: checked.registry.ipcPermission,
        appCount: activeApps.length,
        suiteAppCount: activeApps.filter((entry) => entry.surface === "app").length,
        nativeAppCount: withNativeUi ? NATIVE_SUITE_APKS.length : 0,
        skippedSuiteAppIds: withNativeUi
          ? checked.registry.apps.filter((entry) => NATIVE_SUITE_REPLACED_SUITE_IDS.has(entry.id)).map((entry) => entry.id)
          : [],
        imageOnlyIds: activeApps.filter((entry) => entry.imageOnly).map((entry) => entry.id),
        modules: checked.modules,
      };
    }
    case "stage": {
      const found = yield* attempt(() => flags(rest, {
        valued: ["target", "output", "registry", "apks-dir", "native-apks-dir", "aosp-source", "aapt", "apksigner"],
        switches: ["with-launcher3", "with-control-bridge", "with-sandboxed-play", "with-themes", "with-heliboard", "with-seedvault", "with-native-ui", "require-release-signer"],
      }));
      const [targetName = "", output = "", apksDir = "", aospSource = ""] = yield* attempt(() => required(found, "target", "output", "apks-dir", "aosp-source"));
      const nativeApksDir = found.values["native-apks-dir"] ?? apksDir;
      const sharedNativeDir = resolve(nativeApksDir) === resolve(apksDir);
      const requireReleaseSigner = found.switches.has("require-release-signer");
      const aapt = found.values.aapt ?? "aapt";
      const apksigner = found.values.apksigner ?? "apksigner";
      const target = yield* attempt(() => imageTarget(targetName));
      if (target === "Pixel10a" && found.switches.has("with-heliboard")) {
        return yield* new UsageError({ message: "Alpha Pixel images use the compact dark LatinIME. Remove --with-heliboard." });
      }
      const checked = yield* attempt(() => validateSuiteFor(found.switches, found.values.registry, target));
      const withNativeUi = checked.modules.nativeSuite.enabled;
      if (existsSync(output)) {
        return yield* new UsageError({ message: `--output ${output} already exists; provide a new directory` });
      }
      const activeRegistryApps = withNativeUi
        ? checked.registry.apps.filter((entry) => !NATIVE_SUITE_REPLACED_SUITE_IDS.has(entry.id))
        : checked.registry.apps;
      const skippedSuiteAppIds = withNativeUi
        ? checked.registry.apps.filter((entry) => NATIVE_SUITE_REPLACED_SUITE_IDS.has(entry.id)).map((entry) => entry.id)
        : [];
      const resolvedApks = yield* attempt(() => {
        const missing: string[] = [];
        const rows = activeRegistryApps.map((entry) => {
          const apkFile = resolveStagedApkSource(apksDir, entry.id);
          if (apkFile === undefined) missing.push(entry.id === "core" ? `missing Alpha's launcher or core APK (launcher-debug.apk / core-debug.apk) in ${apksDir}` : `missing APK for ${entry.id} in ${apksDir}`);
          return {
            entry,
            apkFile,
            apkSha256: apkFile !== undefined ? sha256File(apkFile) : null,
          };
        });
        if (missing.length > 0) {
          throw new StageRefused({ problems: missing, message: `Refusing suite stage: ${missing.join("; ")}` });
        }
        return rows;
      });
      const coreApk = resolvedApks.find((row) => row.entry.id === "core")?.apkFile ?? "";
      const resolvedNativeApks = yield* attempt(() => resolveAndVerifyNativeApks({
        withNativeUi,
        nativeApksDir,
        sharedNativeDir,
        coreApk,
        apksigner,
        requireReleaseSigner,
        expectedReleaseSignerSha256: checked.signerSha256,
      }));
      const abi = NATIVE_ABI[target];
      const arch = NATIVE_ARCH[target];
      const extractedNative = yield* attempt(() => {
        const records: { readonly item: StagedNativeLibrary; readonly data: Buffer }[] = [];
        for (const { entry, apkFile } of resolvedApks) {
          if (apkFile === undefined || entry.id === "core") continue;
          const libs = extractStoredNativeLibraries(apkFile, abi);
          const moduleName = suiteModuleName(entry);
          const privileged = suiteAppIsPrivileged(entry);
          const dirKind = privileged ? "priv-app" : "app";
          for (const [index, lib] of libs.entries()) {
            records.push({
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
        return records;
      });
      const stagedNativeLibraries = extractedNative.map((record) => record.item);
      const stagedApps = resolvedApks.map(({ entry, apkSha256 }) => ({
        id: entry.id,
        moduleName: suiteModuleName(entry),
        applicationId: entry.applicationId,
        surface: entry.surface,
        privileged: entry.id === "core" || suiteAppIsPrivileged(entry),
        preprocessedNative: entry.id === "core" || stagedNativeLibraries.some((lib) => lib.appId === entry.id),
        imageOnly: entry.imageOnly,
        defaultRoles: entry.defaultRoles,
        apkSha256,
      }));
      const stagedNativeApps = resolvedNativeApks.map(({ spec, apkSha256, certificateSha256, matchesCoreSigner, matchesReleaseSigner }) => ({
        moduleName: spec.moduleName,
        apkName: spec.apkName,
        applicationId: spec.applicationId,
        partition: spec.partition,
        privileged: spec.privileged,
        overrides: spec.overrides,
        apkSha256,
        certificateSha256,
        matchesCoreSigner,
        matchesReleaseSigner,
      }));
      const makefileContent = renderSuiteMakefile(target, activeRegistryApps, checked.modules, stagedNativeLibraries.length > 0);
      const blueprintContent = renderSuiteBlueprint(activeRegistryApps, stagedNativeLibraries, withNativeUi);
      const configFsContent = renderSuiteConfigFs(stagedNativeLibraries);
      const stagedDirs: string[] = [];
      const stageOutputs = yield* attempt(() => {
        mkdirSync(output, { recursive: true });
        if (stageBrandingDirectory(output, withNativeUi)) {
          stagedDirs.push("branding");
        }
        if (checked.modules.launcher3.enabled && existsSync(place(SUITE_LAUNCHER3_DIR))) {
          copyDirectoryTreeClean(place(SUITE_LAUNCHER3_DIR), join(output, "launcher3"));
          if (withNativeUi) {
            const partnerLayoutPath = join(output, "launcher3/partner/res/xml/partner_default_layout.xml");
            if (existsSync(partnerLayoutPath)) {
              const baseLayout = readFileSync(partnerLayoutPath, "utf8");
              writeFileSync(partnerLayoutPath, renderNativePartnerDefaultLayout(baseLayout));
            }
          }
          stagedDirs.push("launcher3");
        }
        if (checked.modules.controlBridge.enabled && existsSync(place(SUITE_CONTROL_BRIDGE_DIR))) {
          copyDirectoryTreeClean(place(SUITE_CONTROL_BRIDGE_DIR), join(output, "control-bridge"));
          stagedDirs.push("control-bridge");
        }
        if (checked.modules.sandboxedPlay.enabled && existsSync(place(SUITE_SANDBOXED_PLAY_DIR))) {
          copyDirectoryTreeClean(place(SUITE_SANDBOXED_PLAY_DIR), join(output, "sandboxed-play"));
          stagedDirs.push("sandboxed-play");
        }
        if (checked.modules.themes.enabled && existsSync(place(SUITE_THEMES_DIR))) {
          copyDirectoryTreeClean(place(SUITE_THEMES_DIR), join(output, "themes"));
          stagedDirs.push("themes");
        }
        if (checked.modules.heliboard.enabled && existsSync(place(SUITE_HELIBOARD_DIR))) {
          copyDirectoryTreeClean(place(SUITE_HELIBOARD_DIR), join(output, "heliboard"));
          stagedDirs.push("heliboard");
        }
        if (checked.modules.seedvault.enabled && existsSync(place(SUITE_SEEDVAULT_DIR))) {
          copyDirectoryTreeClean(place(SUITE_SEEDVAULT_DIR), join(output, "seedvault"));
          stagedDirs.push("seedvault");
        }
        if (withNativeUi && stageNativeSuiteDirectory(output, resolvedNativeApks)) {
          stagedDirs.push("native-suite");
        }
        const apksOut = join(output, "apks");
        mkdirSync(apksOut, { recursive: true });
        for (const item of resolvedApks) {
          if (item.apkFile !== undefined && item.entry.id !== "core") copyFileSync(item.apkFile, join(apksOut, `${item.entry.id}.apk`));
        }
        stagedDirs.push("apks");
        if (extractedNative.length > 0) {
          for (const record of extractedNative) {
            const destination = join(output, record.item.src);
            mkdirSync(dirname(destination), { recursive: true });
            writeFileSync(destination, record.data, { flag: "wx" });
          }
          stagedDirs.push(`native-${arch}`);
        }
        const permissionFiles = writeSuitePrivappPermissions(output, suiteOwnApps(activeRegistryApps));
        if (permissionFiles.length > 0) stagedDirs.push("permissions");
        const overlayConfigFile = writeSuiteOverlayConfig(output, checked.modules);
        stagedDirs.push("overlay-config");
        const productFiles = target === "Cuttlefish" ? writeCuttlefishProductFiles(output) : null;
        return { permissionFiles, overlayConfigFile, productFiles };
      });
      const { launcher, roleOverrides } = yield* stageSuiteLauncher({ output, apk: coreApk, aospSource, aapt, apksigner, target, moduleName: "AlphaPhone", packageName: checked.registry.corePackage, withLauncher3: checked.modules.launcher3.enabled, withNativeUi });
      stagedDirs.push("roles", SUITE_LAUNCHER_DIR, SUITE_LAUNCHER_POLICY_DIR);
      const effectiveStagedApps = effectiveSuiteApps(stagedApps, launcher.headlessCore, withNativeUi);
      const manifest = {
        schemaVersion: 1,
        target,
        abi,
        arch,
        registrySha256: checked.registrySha256,
        signerSha256: checked.signerSha256,
        modules: checked.modules,
        stagedDirectories: stagedDirs,
        permissionFiles: stageOutputs.permissionFiles,
        overlayConfigFile: stageOutputs.overlayConfigFile,
        roleOverrides,
        launcher,
        nativeLibraries: stagedNativeLibraries,
        skippedSuiteAppIds,
        nativeApps: stagedNativeApps,
        apps: effectiveStagedApps,
        ...(target === "Cuttlefish" && { buildRefused: CUTTLEFISH_UPDATER_UNAVAILABLE }),
        claims: "suite staging only: not an image build, a boot, an update or acceptance",
      };
      yield* attempt(() => {
        writeFileSync(join(output, "alpha-suite.mk"), makefileContent, { flag: "wx" });
        writeFileSync(join(output, "Android.bp"), blueprintContent, { flag: "wx" });
        writeFileSync(join(output, "config.fs"), configFsContent, { flag: "wx" });
        writeFileSync(join(output, "suite-stage-manifest.json"), `${JSON.stringify(manifest, null, 2)}\n`, { flag: "wx" });
      });
      return {
        output,
        makefile: join(output, "alpha-suite.mk"),
        blueprint: join(output, "Android.bp"),
        configFs: join(output, "config.fs"),
        ...(stageOutputs.productFiles !== null
          ? {
            androidProducts: stageOutputs.productFiles.androidProducts,
            productMakefile: stageOutputs.productFiles.productMakefile,
          }
          : {}),
        manifestFile: join(output, "suite-stage-manifest.json"),
        ...manifest,
      };
    }
    default:
      return yield* new UsageError({ message: `suite takes validate or stage, not ${subcommand ?? "nothing"}` });
  }
});

const verifyArchiveInputDefaults = (archive: string, aapt2: string) => Effect.gen(function* () {
  const work = yield* attempt(() => mkdtempSync(join(tmpdir(), "alpha-pixel-input-")));
  yield* Effect.ensuring(Effect.gen(function* () {
    yield* attempt(() => {
      const entries = execFileSync("unzip", ["-Z1", archive], { encoding: "utf8", maxBuffer: 32 << 20 }).trimEnd().split("\n");
      if (entries.some(name => /\/(?:AlphaHeliBoardImeOverlay|HeliBoard)\.apk$/.test(name))) throw new Error("Pixel image contains a competing keyboard");
      for (const name of entries) {
        const member = /^(SYSTEM|VENDOR|ODM|OEM|PRODUCT|SYSTEM_EXT)\/(.+)$/.exec(name);
        if (!member) continue;
        const [, partition = "", relative = ""] = member;
        if (!/^(overlay\/.*\.(?:apk|xml)|(?:etc\/)?build\.prop)$/.test(relative) && relative !== LAUNCHER3_APK && !PIXEL_INPUT_MIGRATIONS.some(app => app.apk === relative)) continue;
        if (name === "PRODUCT/overlay/partition_order.xml" || name.endsWith("/overlay/config/config.xml")) throw new Error("Pixel overlay activation order cannot be verified");
        if (relative.split("/").some(part => !/^[\w.+-]+$/.test(part) || part === "." || part === "..")) throw new Error("Invalid Pixel archive path");
        const dest = join(work, partition.toLowerCase(), relative);
        mkdirSync(dirname(dest), { recursive: true });
        writeFileSync(dest, execFileSync("unzip", ["-p", archive, name], { maxBuffer: 256 << 20 }), { flag: "wx" });
      }
    });
    const problems = yield* pixelInputProblems(work, aapt2);
    if (problems.length) return yield* new StageRefused({ problems, message: problems.join("; ") });
  }), Effect.sync(() => rmSync(work, { recursive: true, force: true })));
});

const pilotInputCheck = (argv: readonly string[]) => Effect.gen(function* () {
  const found = yield* attempt(() => flags(argv, { valued: ["target-files", "aapt2"] }));
  const archive = found.values["target-files"];
  if (!archive) return yield* new UsageError({ message: "pilot-input-check needs --target-files FILE" });
  yield* verifyArchiveInputDefaults(archive, found.values.aapt2 ?? "aapt2");
  yield* Effect.tryPromise({ try: () => checkPilotUpdater(archive, found.values.aapt2), catch: cause => new InputUnreadable({ message: cause instanceof Error ? cause.message : String(cause) }) });
  return { verified: true };
});

const publicationCheck = (argv: readonly string[]) => Effect.gen(function* () {
  const found = yield* attempt(() => flags(argv, { valued: ["candidate", "prior"] }));
  const candidate = found.values.candidate;
  if (!candidate) return yield* new UsageError({ message: "publication-check needs --candidate FILE" });
  const channelFile = place(CHANNEL);
  const { loadCandidate, loadUpdate } = yield* elizaOs();
  if (found.values.prior) yield* loadUpdate(channelFile, found.values.prior, candidate);
  else yield* loadCandidate(channelFile, candidate);
  return { compatible: true };
});

const commands = { stage, "sign-input-check": signInputCheck, "pilot-input-check": pilotInputCheck, "publication-check": publicationCheck, "launcher-check": launcherCheck, "source-request": pixelSource, descriptor: productionDescriptor, ota, verify, sign, record, keys, enroll, "enrollment-check": enrollmentCheck, "qualification-check": qualificationCheck, "review-ota-journal": reviewOtaJournal, "field-offer": fieldOffer, os, suite } as const;

/** One `pnpm aosp` command, as an effect over Node's services. */
export const aosp = (argv: readonly string[]) => dispatch(commands, argv, (message) => new UsageError({ message }));

if (import.meta.main) await runCli(aosp(process.argv.slice(2)), USAGE, (failure) => failure instanceof UsageError);
