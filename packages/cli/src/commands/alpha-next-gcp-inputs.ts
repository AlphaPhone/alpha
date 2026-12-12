import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import type { CliContext } from "../runner.ts";
import type { GcpAospFlags, GcpAospPlan } from "./alpha-next-gcp-aosp.ts";
import { resolveAapt2Path } from "./alpha-next-validate.ts";
import { launcherReleases } from "./ota/channel.ts";
import { findBinary } from "./alpha-next-walkthrough.ts";
import {
  assertHeadlessCoreManifest,
  HEADLESS_CORE_APK_NAME,
  PIXEL_NATIVE_SUITE_ENTRIES,
  readSingleApkSignerSha256,
  verifySuiteChecksums,
} from "./pixel-native-suite.ts";

export function record(value: unknown, label: string): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error(`Invalid ${label}`);
  return value as Record<string, unknown>;
}

export function readRecord(file: string): Record<string, unknown> {
  return record(JSON.parse(fs.readFileSync(file, "utf8")), file);
}

export function checked(value: unknown, pattern: RegExp, label: string): string {
  if (typeof value !== "string" || !pattern.test(value)) throw new Error(`Missing or invalid ${label}`);
  return value;
}

/** A fastboot archive may exceed the process's maximum Buffer size. */
export function digest(file: string): string {
  const fd = fs.openSync(file, "r");
  try {
    const hash = createHash("sha256");
    const buffer = Buffer.allocUnsafe(1024 * 1024);
    for (;;) {
      const size = fs.readSync(fd, buffer);
      if (size === 0) return hash.digest("hex");
      hash.update(buffer.subarray(0, size));
    }
  } finally {
    fs.closeSync(fd);
  }
}

const SHA = /^[a-f0-9]{64}$/;
const CORE = "ai.alphacompute.alphaphone";
const SUITE = [
  { asset: HEADLESS_CORE_APK_NAME, id: CORE, debug: "app-core-debug.apk" },
  ...PIXEL_NATIVE_SUITE_ENTRIES.map(({ signedAsset, applicationId }) => ({
    asset: signedAsset,
    id: applicationId,
    debug: applicationId.startsWith("ai.alphacompute.os.")
      ? signedAsset.replace("-release.apk", "-debug.apk")
      : `${applicationId.split(".").at(-1)}-debug.apk`,
  })),
];

function verifyPackage(apk: string, id: string, signer: string, aapt: string, apksigner: string, development: boolean) {
  if (readSingleApkSignerSha256(apk, apksigner) !== signer) throw new Error(`Unexpected signing certificate for ${path.basename(apk)}`);
  const badging = execFileSync(aapt, ["dump", "badging", apk], { encoding: "utf8" });
  if (/^package: name='([^']+)'/m.exec(badging)?.[1] !== id) throw new Error(`Expected ${id} in ${path.basename(apk)}`);
  if (/^application-debuggable\b/m.test(badging) !== development) throw new Error(`Wrong build type for ${id}`);
  return badging;
}

function verifiedSuite(root: string, suite: string, source: string) {
  const manifest = readRecord(path.join(suite, "build-manifest.json"));
  if (manifest.includeHeadlessCore !== true || manifest.headlessCoreApk !== HEADLESS_CORE_APK_NAME) {
    throw new Error("Signed suite must include Headless Core from a reviewed commit");
  }
  const suiteCommit = checked(manifest.sourceSha, /^[a-f0-9]{40}$/, "signed suite commit");
  execFileSync("git", ["merge-base", "--is-ancestor", suiteCommit, source], { cwd: root });
  const sums = verifySuiteChecksums(suite, SUITE.map(({ asset }) => asset));
  if (manifest.apkCount !== sums.size) throw new Error("Signed suite count differs from SHA256SUMS.txt");
  return sums;
}

function copyApk(from: string, to: string) {
  if (!fs.lstatSync(from).isFile()) throw new Error(`Expected a regular APK file at ${from}`);
  fs.copyFileSync(from, to, fs.constants.COPYFILE_EXCL);
}

function prepareLauncher(flags: GcpAospFlags, ctx: CliContext, inputs: string, signer: string, aapt: string, apksigner: string) {
  if (!flags.launcherApk || !flags.launcherManifest) throw new Error("Pixel needs --launcher-apk and --launcher-manifest");
  const published = launcherReleases(readRecord(path.resolve(ctx.cwd, flags.launcherManifest)));
  const row = published.rows?.find((entry) => entry.variant === "launcher" && entry.signerSha256 === signer);
  const launcher = path.join(inputs, "launcher.apk");
  copyApk(path.resolve(ctx.cwd, flags.launcherApk), launcher);
  const badging = verifyPackage(launcher, CORE, signer, aapt, apksigner, false);
  const version = /\bversionCode='([0-9]+)'/.exec(badging)?.[1];
  if (!row || version !== String(row.versionCode) || row.sizeBytes !== fs.statSync(launcher).size || row.sha256 !== digest(launcher)) {
    throw new Error("Pixel launcher does not match the signed app and published version, size and SHA-256");
  }
  const tree = execFileSync(aapt, ["dump", "xmltree", launcher, "--file", "AndroidManifest.xml"], { encoding: "utf8" });
  if (!tree.includes("android.intent.category.HOME")) throw new Error("Pixel product staging requires a HOME launcher base");
}

/** Restrict the debug certificate to the single signer verified for every staged Cuttlefish application. */
export function pinDevelopmentServiceSigner(stage: string) {
  const manifest = readRecord(path.join(stage, "suite-stage-manifest.json"));
  if (manifest.target !== "Cuttlefish" || manifest.abi !== "x86_64" || record(manifest.launcher, "launcher").headlessCore !== true
    || !Array.isArray(manifest.nativeApps) || manifest.nativeApps.length !== PIXEL_NATIVE_SUITE_ENTRIES.length) {
    throw new Error("Expected a complete Cuttlefish development stage");
  }
  const apps = manifest.nativeApps.map((app: unknown) => record(app, "native app"));
  const signer = checked(apps[0]?.certificateSha256, SHA, "Cuttlefish signer");
  const ids = new Set(apps.map((row) => row.applicationId));
  if (signer === manifest.signerSha256 || PIXEL_NATIVE_SUITE_ENTRIES.some((entry) => !ids.has(entry.applicationId))
    || apps.some((row) => row.matchesCoreSigner !== true || row.matchesReleaseSigner !== false || row.certificateSha256 !== signer)) {
    throw new Error("Expected one development signer for Core and all native apps");
  }
  const declaration = /(static final String ALPHA_DEBUG_SIGNER_HEX\s*=\s*")[a-f0-9]{64}(";)/g;
  const updates = [
    "control-bridge/src/ai/alphacompute/control/AlphaControlBridgeService.java",
    "sandboxed-play/installer/src/ai/alphacompute/playinstaller/AlphaPlayInstallerService.java",
  ].map((file) => {
    const service = path.join(stage, file);
    const original = fs.readFileSync(service, "utf8");
    if (Array.from(original.matchAll(declaration)).length !== 1) throw new Error("Missing unique staged debug signer pin");
    return { service, patched: original.replace(declaration, (_, prefix: string, suffix: string) => prefix + signer + suffix) };
  });
  for (const { service, patched } of updates) fs.writeFileSync(service, patched);
}

/** Archive the Git commit and selected verified inputs, excluding the working tree, history and local configuration. */
export function packInputs(flags: GcpAospFlags, ctx: CliContext, plan: GcpAospPlan, work: string) {
  if (!flags.apkDir) throw new Error("Provision requires --apk-dir with the native suite including Headless Core");
  const pixel = plan.target === "pixel10a";
  if (pixel && (!flags.launcherApk || !flags.launcherManifest)) throw new Error("Pixel needs --launcher-apk and --launcher-manifest");
  const suite = path.resolve(ctx.cwd, flags.apkDir);
  const source = execFileSync("git", ["rev-parse", "--verify", "HEAD"], { cwd: ctx.rootDir, encoding: "utf8" }).trim();
  const release = checked(readRecord(path.join(ctx.rootDir, "apps/app/aosp/signing/release-signer.json")).signerSha256, SHA, "release signer");
  const product = readRecord(path.join(ctx.rootDir, "apps/app/aosp/pixel10a-release.json"));
  if (release !== record(product.signer, "Pixel signer").applicationCertificateSha256) throw new Error("Inconsistent application certificate pins");

  const inputs = path.join(work, "inputs");
  const selected = path.join(inputs, "suite");
  fs.mkdirSync(selected, { recursive: true });
  const sums = plan.development ? undefined : verifiedSuite(ctx.rootDir, suite, source);
  const checksums = SUITE.map(({ asset, debug }) => {
    const sourceName = plan.development ? debug : asset;
    const dest = path.join(selected, asset);
    copyApk(path.join(suite, sourceName), dest);
    return `${sums?.get(asset) ?? digest(dest)}  ${asset}\n`;
  });
  fs.writeFileSync(path.join(selected, "SHA256SUMS.txt"), checksums.join(""));
  verifySuiteChecksums(selected, SUITE.map(({ asset }) => asset));

  const aapt = findBinary("aapt2") ?? resolveAapt2Path();
  if (!aapt) throw new Error("Install Android SDK Build Tools for aapt2 and apksigner preflight");
  const apksigner = path.join(path.dirname(aapt), "apksigner");
  const core = path.join(selected, HEADLESS_CORE_APK_NAME);
  const signer = plan.development ? readSingleApkSignerSha256(core, apksigner) : release;
  if (plan.development && signer === release) throw new Error("Development builds require a distinct debug signer");
  for (const { asset, id } of SUITE) verifyPackage(path.join(selected, asset), id, signer, aapt, apksigner, plan.development);
  assertHeadlessCoreManifest(core, aapt);
  const abi = pixel ? "arm64-v8a" : "x86_64";
  const entries = execFileSync("unzip", ["-Z1", core], { encoding: "utf8", maxBuffer: 16 * 1024 * 1024 });
  const inventory = readRecord(path.join(ctx.rootDir, "apps/app/aosp/headless-runtime.json"));
  const names = Object.values(inventory).map((name) => checked(name, /^lib[A-Za-z0-9_.+-]+\.so$/, "Headless Core runtime library"));
  if (!names.length || new Set(names).size !== names.length) throw new Error("Invalid Headless Core runtime inventory");
  const files = entries.split("\n");
  for (const name of names) {
    const entry = `lib/${abi}/${name}`;
    if (files.filter((file) => file === entry).length !== 1) throw new Error(`Headless Core requires exactly one ${entry}`);
  }
  if (pixel) prepareLauncher(flags, ctx, inputs, signer, aapt, apksigner);

  const objects = path.join(work, "objects");
  execFileSync("git", ["init", "--quiet", "--bare", objects]);
  execFileSync("git", ["fetch", "--quiet", "--depth=1", "--no-tags", ctx.rootDir, source], { cwd: objects });
  const bare = path.join(inputs, "source");
  fs.mkdirSync(bare);
  for (const file of ["objects", "shallow"]) {
    if (fs.existsSync(path.join(objects, file))) fs.renameSync(path.join(objects, file), path.join(bare, file));
  }
  const archive = path.join(work, "inputs.tar.gz");
  execFileSync("tar", ["-czf", archive, "-C", inputs, "."]);
  return { source, archive, inputsSha256: digest(archive) };
}
