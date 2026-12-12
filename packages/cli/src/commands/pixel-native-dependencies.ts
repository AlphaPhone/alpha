// spec/app/image/index.md, "Story: Stage Alpha into an image"; spec/app/image/index.md, "Story: Sign Alpha's releases with one key"
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import path from "node:path";
import { applyVerifiedSourcePatch } from "./pixel-native-suite.ts";
import type { PixelReleaseMapping, PixelSigningSources } from "./pixel-release-mapping.ts";

const source = "build/make/target/product/security/gmscompat_lib";
const config = "SYSTEM/app/GmsCompatConfig/GmsCompatConfig.apk";
const required = [
  "SYSTEM/app/GmsCompat/GmsCompat.apk",
  "SYSTEM/app/GmsCompatLib/GmsCompatLib.apk",
  config,
  "SYSTEM_EXT/priv-app/Seedvault/Seedvault.apk",
  "SYSTEM_EXT/app/LocalContactsBackup/LocalContactsBackup.apk",
] as const;

type NativeDependencies = {
  readonly role: string;
  readonly releaseCertificate: string;
  readonly configApk: string;
};

/** Require the same independently enrolled source and final identities on the builder and signer. */
export function nativeDependencies(root: string, sources: PixelSigningSources): NativeDependencies {
  const role = sources.sourceKeys.get(source);
  if (!role || !sources.pinnedSources.has(source) || sources.moduleSources.get("GmsCompatLib.apk") !== source) {
    throw new Error("Pixel native release requires an enrolled GmsCompatLib.apk module and a pinned source certificate");
  }
  const aosp = path.join(root, "apps/app/aosp");
  const descriptor = JSON.parse(readFileSync(path.join(aosp, "pixel10a-release.json"), "utf8")) as {
    readonly signer: { readonly releaseCertificates: Readonly<Record<string, string>> };
  };
  const releaseCertificate = descriptor.signer.releaseCertificates[role];
  if (typeof releaseCertificate !== "string" || !/^[0-9a-f]{64}$/.test(releaseCertificate)) {
    throw new Error("GmsCompatLib requires an approved public release certificate in the Pixel descriptor");
  }
  const pins = JSON.parse(readFileSync(path.join(aosp, "sandboxed-play/gmscompat-pin.json"), "utf8")) as {
    readonly repositories: { readonly GmsCompatConfig: {
      readonly verifiedFiles: readonly { readonly path: string; readonly sha256: string }[];
    } };
  };
  const matches = pins.repositories.GmsCompatConfig.verifiedFiles.filter(file => file.path === "prebuilt/app-release.apk");
  const configApk = matches[0]?.sha256;
  if (matches.length !== 1 || typeof configApk !== "string" || !/^[0-9a-f]{64}$/.test(configApk)) {
    throw new Error("Pixel native release requires one pinned GmsCompatConfig APK");
  }
  return { role, releaseCertificate, configApk };
}

/** Native release guests alone use this path. Fetchers verify every approved input before the build. */
export function stageNativeDependencies(root: string, aosp: string,
  run: (program: string, args: readonly string[], cwd: string) => void) {
  const base = "apps/app/aosp/";
  run("python3", [base + "sandboxed-play/fetch-gmscompat.py", "--release", "--aosp-root", aosp], root);
  run("python3", [base + "seedvault/fetch-seedvault.py", "--aosp-root", aosp], root);
  applyVerifiedSourcePatch(root, aosp, base + "sandboxed-play/appsearch.json");
  applyVerifiedSourcePatch(root, aosp, base + "sandboxed-play/generic-image.json");
}

/** The signer verifies every mapped APK before issuing the certificate record. The upstream
 * config is presigned, so bind its exact bytes to the source pin separately. */
export function verifyNativeDependencies(archive: string, expected: NativeDependencies,
  mapping: PixelReleaseMapping, env: NodeJS.ProcessEnv, signedCertificates?: Readonly<Record<string, unknown>>) {
  if (mapping.keyMap[source] !== expected.role) throw new Error("GmsCompatLib missing from the approved Pixel signing mapping");
  if (signedCertificates && signedCertificates[expected.role] !== expected.releaseCertificate) {
    throw new Error("Signed GmsCompatLib differs from the enrolled framework signer");
  }
  const entries = execFileSync("unzip", ["-Z1", archive], { env, encoding: "utf8", maxBuffer: 16 << 20 }).split(/\r?\n/);
  for (const entry of required) {
    const names = entries.filter(name => path.posix.basename(name) === path.posix.basename(entry));
    if (names.length !== 1 || names[0] !== entry) throw new Error("Pixel native target files require exactly one " + entry);
  }
  const bytes = execFileSync("unzip", ["-p", "-UU", archive, config], { env, maxBuffer: 4 << 20 });
  if (createHash("sha256").update(bytes).digest("hex") !== expected.configApk) {
    throw new Error("Packaged GmsCompatConfig differs from its approved upstream APK");
  }
}
