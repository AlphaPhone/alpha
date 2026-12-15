import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { type LauncherRow, coreManifestPin, coreManifestUrl, launcherManifestUrl, launcherReleases, osManifestUrl, readChannelManifest } from "./channel.ts";
import { adb, inspectApk, installedApkIdentity, listConnectedDevices } from "./emulator.ts";

const PACKAGE = "ai.alphacompute.alphaphone";
const SYSTEM_UPDATER = "ai.eliza.systemupdater";

/** The launcher or Headless Core as Android has it installed on the phone. */
export interface InstalledLauncher {
  readonly variant: Awaited<ReturnType<typeof installedApkIdentity>>["variant"];
  readonly updateManifestSha256?: string | null;
  readonly versionCode: number;
  readonly signerSha256: string;
  readonly sha256: string;
  /** The version of the copy the image carries, when the installed launcher is an update over it. */
  readonly preinstalledVersionCode: number | null;
  readonly installer: string;
  /** Whether Android granted the privileged permission that lets Alpha update itself without a prompt. */
  readonly selfUpdatePermission: boolean;
  /** A debuggable build may read a manifest address other than the public channel's. */
  readonly debuggable: boolean;
}

/** Where the installed launcher stands against what the channel serves now. */
export type LauncherVerdict =
  | { readonly kind: "unknown-variant" }
  | { readonly kind: "no-compatible-variant" }
  | { readonly kind: "channel-unreadable"; readonly error: string }
  | { readonly kind: "other-signer"; readonly channelVersionCode: number; readonly channelSignerSha256: string }
  | { readonly kind: "update-offered"; readonly channelVersionCode: number }
  | { readonly kind: "current"; readonly channelVersionCode: number; readonly sameArtifact: boolean }
  | { readonly kind: "ahead"; readonly channelVersionCode: number };

/** The OS image the phone runs, and whether it carries a working system updater. */
export interface InstalledOs {
  readonly fingerprint: string;
  readonly product: string;
  readonly device: string;
  readonly buildTimestamp: number;
  readonly verifiedBootState: string;
  readonly updater: "absent" | "disabled" | "enabled";
  readonly manifestUrl: string | null;
}

/** Where the installed OS stands against what the OS channel serves now. */
export type OsVerdict =
  | { readonly kind: "no-updater" }
  | { readonly kind: "updater-disabled" }
  | { readonly kind: "other-channel"; readonly manifestUrl: string }
  | { readonly kind: "channel-unreadable"; readonly error: string }
  | { readonly kind: "other-product"; readonly channelProduct: string; readonly channelDevice: string }
  | { readonly kind: "update-offered"; readonly channelBuildTimestamp: number; readonly channelFingerprint: string }
  | { readonly kind: "different-build"; readonly channelFingerprint: string }
  | { readonly kind: "current" }
  | { readonly kind: "ahead"; readonly channelBuildTimestamp: number };

export type Standing = "pass" | "warn" | "fail";

export interface DeviceOtaReport {
  readonly ok: boolean;
  readonly serial: string;
  readonly launcher: {
    readonly manifestUrl: string;
    readonly installed: InstalledLauncher;
    readonly verdict: LauncherVerdict;
    readonly standing: Standing;
    readonly summary: string;
  };
  readonly os: {
    readonly manifestUrl: string;
    readonly installed: InstalledOs;
    readonly verdict: OsVerdict;
    readonly standing: Standing;
    readonly summary: string;
  };
}

const short = (digest: string) => `${digest.slice(0, 12)}…`;

async function shell(serial: string, command: string): Promise<string> {
  try {
    return (await adb(serial, ["shell", command], 30_000)).trim();
  } catch {
    return "";
  }
}

async function readInstalledLauncher(serial: string): Promise<InstalledLauncher> {
  const dump = await adb(serial, ["shell", "dumpsys", "package", PACKAGE], 30_000);
  const apkPath = /^package:(\/\S+\.apk)$/m.exec(await adb(serial, ["shell", "pm", "path", PACKAGE], 30_000))?.[1];
  if (apkPath === undefined) throw new Error(`${PACKAGE} is not installed on ${serial}`);
  const scratch = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-ota-device-"));
  try {
    const local = path.join(scratch, "installed.apk");
    await adb(serial, ["pull", apkPath, local], 600_000);
    const apk = inspectApk(local);
    const preinstalled = /Hidden system packages:[\s\S]*?versionCode=(\d+)/.exec(dump)?.[1];
    return {
      ...await installedApkIdentity(local),
      versionCode: apk.versionCode,
      signerSha256: apk.signerSha256,
      sha256: apk.sha256,
      preinstalledVersionCode: preinstalled === undefined ? null : Number(preinstalled),
      installer: /installerPackageName=(\S+)/.exec(dump)?.[1] ?? "null",
      selfUpdatePermission: /android\.permission\.INSTALL_SELF_UPDATES: granted=true/.test(dump),
      debuggable: /flags=\[[^\]]*\bDEBUGGABLE\b/.test(dump),
    };
  } finally {
    fs.rmSync(scratch, { recursive: true, force: true });
  }
}

function launcherVerdict(installed: InstalledLauncher, rows: readonly LauncherRow[]): LauncherVerdict {
  if (installed.variant === "unknown") return { kind: "unknown-variant" };
  const compatible = rows.filter((row) => row.variant === installed.variant);
  const mine = compatible.find((row) => row.signerSha256 === installed.signerSha256);
  if (mine !== undefined) {
    if (mine.versionCode > installed.versionCode) return { kind: "update-offered", channelVersionCode: mine.versionCode };
    if (mine.versionCode < installed.versionCode) return { kind: "ahead", channelVersionCode: mine.versionCode };
    return { kind: "current", channelVersionCode: mine.versionCode, sameArtifact: mine.sha256 === installed.sha256 };
  }
  const newest = compatible.toSorted((a, b) => b.versionCode - a.versionCode)[0];
  return newest === undefined
    ? { kind: "no-compatible-variant" }
    : { kind: "other-signer", channelVersionCode: newest.versionCode, channelSignerSha256: newest.signerSha256 };
}

function launcherSummary(installed: InstalledLauncher, verdict: LauncherVerdict): { readonly standing: Standing; readonly summary: string } {
  const mine = `v${installed.versionCode} signed ${short(installed.signerSha256)}`;
  const how = installed.selfUpdatePermission
    ? "without a prompt (INSTALL_SELF_UPDATES granted)"
    : `with Android's confirmation unless Alpha is its own installer (installer of record: ${installed.installer})`;
  switch (verdict.kind) {
    case "unknown-variant":
      return { standing: "fail", summary: `Could not identify the installed Alpha app variant for ${mine}.` };
    case "no-compatible-variant":
      return { standing: "fail", summary: `The channel has no ${installed.variant} release for ${mine}.` };
    case "channel-unreadable":
      return { standing: "fail", summary: `${mine}: the app channel could not be read (${verdict.error})` };
    case "other-signer": {
      const base = installed.preinstalledVersionCode === null
        ? "Check whether Android lists Alpha as a system app. Back up the app data before replacing a user-installed Alpha with the signed release APK. Uninstalling clears its app data. A system Alpha with this signer needs an image containing the release APK."
        : `Its preinstalled copy (v${installed.preinstalledVersionCode}) has the same signer, as Android requires of an update to a system app, so only an image whose preinstalled Alpha is signed by the channel's key puts this phone back on the channel.`;
      return {
        standing: "fail",
        summary: `${mine} takes no ${installed.variant} update: the channel's v${verdict.channelVersionCode} is signed ${short(verdict.channelSignerSha256)}, and Android refuses an update signed by another key. ${base}`,
      };
    }
    case "update-offered":
      if (installed.variant === "core") {
        const offer = `${mine} matches Core v${verdict.channelVersionCode}. Companion apps need a separate check.`;
        if (!installed.selfUpdatePermission) {
          return { standing: "warn", summary: `${offer} Silent installation is unverified. Check Android’s confirmation in native Settings.` };
        }
        return { standing: "pass", summary: `${offer} Android granted self-update permission.` };
      }
      return { standing: "pass", summary: `${mine} is on the channel and is offered v${verdict.channelVersionCode}, ${how}` };
    case "current":
      return {
        standing: verdict.sameArtifact ? "pass" : "warn",
        summary: verdict.sameArtifact
          ? `${mine} is the channel's current release, byte for byte`
          : `${mine} has the channel's version and signer but is not the channel's artifact; it is offered nothing until the channel moves past v${verdict.channelVersionCode}`,
      };
    case "ahead":
      return { standing: "warn", summary: `${mine} is newer than the channel's v${verdict.channelVersionCode}; it is offered nothing until the channel moves past it` };
    default: {
      const _exhaustive: never = verdict;
      return _exhaustive;
    }
  }
}

async function readInstalledOs(serial: string): Promise<InstalledOs> {
  const prop = (name: string) => shell(serial, `getprop ${name}`);
  const present = (await shell(serial, `pm path ${SYSTEM_UPDATER}`)).startsWith("package:");
  const screen = await shell(serial, "cmd package resolve-activity --brief -a android.settings.SYSTEM_UPDATE_SETTINGS");
  const enabled = present && screen.split(/\r?\n/).some((line) => line.trim().startsWith(`${SYSTEM_UPDATER}/`));
  const manifest = enabled ? await shell(serial, `cmd overlay lookup --user 0 ${SYSTEM_UPDATER} ${SYSTEM_UPDATER}:string/os_update_manifest`) : "";
  return {
    fingerprint: await prop("ro.build.fingerprint"),
    product: await prop("ro.product.name"),
    device: await prop("ro.product.device"),
    buildTimestamp: Number(await prop("ro.build.date.utc")) || 0,
    verifiedBootState: await prop("ro.boot.verifiedbootstate"),
    updater: !present ? "absent" : enabled ? "enabled" : "disabled",
    manifestUrl: URL.canParse(manifest) ? manifest : null,
  };
}

interface OsRelease {
  readonly product: string;
  readonly device: string;
  readonly buildFingerprint: string;
  readonly buildTimestamp: number;
}

function isOsRelease(value: unknown): value is OsRelease {
  if (typeof value !== "object" || value === null) return false;
  const row = value as Record<string, unknown>;
  return typeof row.product === "string" && typeof row.device === "string" && typeof row.buildFingerprint === "string"
    && typeof row.buildTimestamp === "number" && Number.isSafeInteger(row.buildTimestamp) && row.buildTimestamp > 0;
}

async function osVerdict(installed: InstalledOs, channelUrl: string): Promise<OsVerdict> {
  if (installed.updater === "absent") return { kind: "no-updater" };
  if (installed.updater === "disabled") return { kind: "updater-disabled" };
  if (installed.manifestUrl !== channelUrl) return { kind: "other-channel", manifestUrl: installed.manifestUrl ?? "" };
  const read = await readChannelManifest("os", channelUrl);
  if (!isOsRelease(read.parsed)) return { kind: "channel-unreadable", error: read.error ?? "the OS manifest names no product, device, fingerprint and build time" };
  return compareOsBuild(installed, read.parsed);
}

export function compareOsBuild(installed: InstalledOs, offered: OsRelease): OsVerdict {
  if (offered.product !== installed.product || offered.device !== installed.device) {
    return { kind: "other-product", channelProduct: offered.product, channelDevice: offered.device };
  }
  if (offered.buildTimestamp > installed.buildTimestamp) {
    return { kind: "update-offered", channelBuildTimestamp: offered.buildTimestamp, channelFingerprint: offered.buildFingerprint };
  }
  if (offered.buildTimestamp < installed.buildTimestamp) return { kind: "ahead", channelBuildTimestamp: offered.buildTimestamp };
  return offered.buildFingerprint === installed.fingerprint
    ? { kind: "current" }
    : { kind: "different-build", channelFingerprint: offered.buildFingerprint };
}

function osSummary(installed: InstalledOs, verdict: OsVerdict): { readonly standing: Standing; readonly summary: string } {
  const mine = `${installed.fingerprint} (boot state ${installed.verifiedBootState || "unknown"})`;
  switch (verdict.kind) {
    case "no-updater":
      return { standing: "fail", summary: `${mine} has no Alpha system updater installed.` };
    case "updater-disabled":
      return { standing: "fail", summary: `${mine} has no active Alpha system updater. Check enrollment for this build.` };
    case "other-channel":
      return { standing: "warn", summary: `${mine} is enrolled in a different OS channel (${verdict.manifestUrl || "no manifest"})` };
    case "channel-unreadable":
      return { standing: "fail", summary: `${mine}: the OS channel could not be read (${verdict.error})` };
    case "other-product":
      return { standing: "warn", summary: `${mine}: the OS channel serves ${verdict.channelProduct}/${verdict.channelDevice}, another product` };
    case "update-offered":
      return { standing: "pass", summary: `${mine} is offered ${verdict.channelFingerprint}` };
    case "different-build":
      return { standing: "fail", summary: `${mine} and ${verdict.channelFingerprint} have the same build time but different fingerprints. Android requires a newer build.` };
    case "current":
      return { standing: "pass", summary: `${mine} is the OS channel's current build` };
    case "ahead":
      return { standing: "warn", summary: `${mine} is newer than the OS channel's build of ${new Date(verdict.channelBuildTimestamp * 1000).toISOString().slice(0, 10)}; it is offered nothing until the channel moves past it` };
    default: {
      const _exhaustive: never = verdict;
      return _exhaustive;
    }
  }
}

/** Legacy Core builds still read the original endpoint. Reporting the new offer there would promise an unreachable update. */
export function installedManifestUrl(installed: InstalledLauncher): string {
  return installed.variant === "core" && installed.updateManifestSha256 === coreManifestPin ? coreManifestUrl : launcherManifestUrl;
}

/** Compares the installed app with the same variant and signer in the public feed. */
export function launcherReport(installed: InstalledLauncher, manifest: Awaited<ReturnType<typeof readChannelManifest>>): DeviceOtaReport["launcher"] {
  const releases = manifest.parsed === undefined ? { error: manifest.error ?? "unreadable" } : launcherReleases(manifest.parsed);
  const verdict: LauncherVerdict = releases.rows === undefined
    ? { kind: "channel-unreadable", error: releases.error ?? "unreadable" }
    : launcherVerdict(installed, releases.rows);
  return { manifestUrl: installedManifestUrl(installed), installed, verdict, ...launcherSummary(installed, verdict) };
}

/** An installed updater may be disabled even when a newer public OS image exists. */
export async function osReportForDevice(installed: InstalledOs, manifestUrl: string): Promise<DeviceOtaReport["os"]> {
  const verdict = await osVerdict(installed, manifestUrl);
  return { manifestUrl, installed, verdict, ...osSummary(installed, verdict) };
}

/** Reads a connected phone, without changing it, and says whether it can take what each update channel serves now. */
export async function runOtaDevice(options: { readonly rootDir: string; readonly serial?: string | undefined }): Promise<DeviceOtaReport> {
  const connected = await listConnectedDevices();
  const serial = options.serial ?? (connected.length === 1 ? connected[0] : undefined);
  if (serial === undefined) throw new Error(`Pass --serial <id>: adb reports ${connected.length} connected devices`);
  const installed = await readInstalledLauncher(serial);
  const launcher = launcherReport(installed, await readChannelManifest("launcher", installedManifestUrl(installed)));
  const system = await readInstalledOs(serial);
  const channelUrl = osManifestUrl(options.rootDir, system.manifestUrl);
  const osReport = await osReportForDevice(system, channelUrl);
  return { ok: launcher.standing !== "fail" && osReport.standing !== "fail", serial, launcher, os: osReport };
}
