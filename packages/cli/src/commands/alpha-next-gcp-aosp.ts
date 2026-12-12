import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { CliContext, CommandResult } from "../runner.ts";
import { checked, digest, inspectInputs, readRecord, record } from "./alpha-next-gcp-inputs.ts";
import { findBinary } from "./alpha-next-walkthrough.ts";

/** Validated action modes for `pnpm cli alpha-next gcp-aosp`. */
export type GcpAospAction = "plan" | "bootstrap-script" | "provision" | "fetch" | "teardown";

/** Validated AOSP device targets for `pnpm cli alpha-next gcp-aosp`. */
export type GcpAospTarget = "pixel10a" | "cuttlefish";

/** CLI flags for `pnpm cli alpha-next gcp-aosp`. */
export interface GcpAospFlags {
  readonly action: GcpAospAction;
  readonly target?: GcpAospTarget | undefined;
  readonly instance?: string | undefined;
  readonly builderImage?: string | undefined;
  readonly builderImageId?: string | undefined;
  readonly serviceAccount?: string | undefined;
  readonly launcherApk?: string | undefined;
  readonly launcherManifest?: string | undefined;
  readonly development?: boolean | undefined;
  readonly apkDir?: string | undefined;
  readonly receipt?: string | undefined;
  readonly project: string | undefined;
  readonly zone: string | undefined;
  readonly diskType?: string | undefined;
  readonly machine: string | undefined;
  readonly bucket: string | undefined;
  readonly spot: boolean;
  readonly dryRun: boolean;
  readonly nativePlan?: boolean | undefined;
}

/** Sizing and cost profile for a GCP AOSP build machine type. */
export interface GcpMachineProfile {
  readonly machineType: string;
  readonly vcpus: number;
  readonly ramGb: number;
  readonly diskGb: number;
  readonly estimatedBuildMinutes: number;
  readonly hourlySpotUsd: number;
  readonly hourlyOnDemandUsd: number;
  readonly estimatedBuildUsd: number;
}

/** Deterministic GCP AOSP build plan for Pixel 10a (`alpha_stallion_phone`) or Cuttlefish (`alpha_cf_x86_64_phone`). */
export interface GcpAospPlan {
  readonly action: GcpAospAction;
  readonly target: GcpAospTarget;
  readonly instanceName: string;
  readonly project: string;
  readonly zone: string;
  readonly bucket: string;
  readonly spot: boolean;
  readonly lunchTarget: string;
  readonly aospTag: string;
  readonly deviceCodename: string;
  readonly factoryImageFilename: string;
  readonly factoryImageSha256: string;
  readonly gmsCompatRepos: readonly {
    readonly name: string;
    readonly commit: string;
    readonly targetPath: string;
  }[];
  readonly machine: GcpMachineProfile;
  readonly gcloudPath: string | null;
  readonly gcloudAvailable: boolean;
  readonly image: { readonly kind: "protected-release"; readonly workflow: string }
    | { readonly kind: "unavailable"; readonly reason: string };
  readonly native?: {
    readonly development: boolean;
    readonly diskType: string;
    readonly nestedVirtualization: boolean;
    readonly builderImage?: string | undefined;
    readonly builderImageId?: string | undefined;
    readonly serviceAccount?: string | undefined;
    readonly inputs?: ReturnType<typeof inspectInputs> | undefined;
  };
  readonly commands: {
    readonly sshTunnel: readonly string[];
    readonly teardown: readonly string[];
  };
}

/** Structured report returned by `pnpm cli alpha-next gcp-aosp`. */
export interface GcpAospReport {
  readonly subcommand: "gcp-aosp";
  readonly action: GcpAospAction;
  readonly mode: "dry-run" | "live";
  readonly executed: boolean;
  readonly plan: GcpAospPlan;
}

const DEFAULT_PROJECT = "alpha-aosp-build";
const DEFAULT_ZONE = "us-central1-a";
const DEFAULT_MACHINE = "c3-standard-44";
const DEFAULT_BUCKET = "gs://alpha-next-aosp-artifacts";
const DEFAULT_INSTANCE_NAME = "alpha-next-stallion-builder";
const DEFAULT_LUNCH_TARGET = "alpha_stallion_phone-cp2a-userdebug";

const CUTTLEFISH_DEFAULT_PROJECT = "elizaos-pixel11-20260825";
const CUTTLEFISH_DEFAULT_ZONE = "us-east1-b";
const CUTTLEFISH_DEFAULT_MACHINE = "n2-highmem-64";
const CUTTLEFISH_DEFAULT_INSTANCE_NAME = "elizaos-pixel11-builder";
const CUTTLEFISH_DEFAULT_LUNCH_TARGET = "alpha_cf_x86_64_phone-trunk_staging-userdebug";

const IMAGE = /^https:\/\/www\.googleapis\.com\/compute\/v1\/projects\/([a-z][a-z0-9-]{4,28}[a-z0-9])\/global\/images\/(alpha-pixel-builder-[a-f0-9]{40})$/;
const ID = /^[1-9][0-9]*$/;
const SHA = /^[a-f0-9]{64}$/;
const COMMIT = /^[a-f0-9]{40}$/;
const OWNER = /^[a-f0-9]{32}$/;
const WORD = /^[a-zA-Z0-9][a-zA-Z0-9_.-]*$/;

const MACHINE_PROFILES: Readonly<Record<string, Omit<GcpMachineProfile, "estimatedBuildUsd">>> = {
  "c3-standard-44": {
    machineType: "c3-standard-44",
    vcpus: 44,
    ramGb: 176,
    diskGb: 1000,
    estimatedBuildMinutes: 65,
    hourlySpotUsd: 0.65,
    hourlyOnDemandUsd: 2.1,
  },
  "c3-standard-88": {
    machineType: "c3-standard-88",
    vcpus: 88,
    ramGb: 352,
    diskGb: 1000,
    estimatedBuildMinutes: 42,
    hourlySpotUsd: 1.3,
    hourlyOnDemandUsd: 4.2,
  },
  "n2-standard-64": {
    machineType: "n2-standard-64",
    vcpus: 64,
    ramGb: 256,
    diskGb: 1000,
    estimatedBuildMinutes: 55,
    hourlySpotUsd: 0.9,
    hourlyOnDemandUsd: 3.1,
  },
  "n2-highmem-32": {
    machineType: "n2-highmem-32",
    vcpus: 32,
    ramGb: 256,
    diskGb: 1500,
    estimatedBuildMinutes: 80,
    hourlySpotUsd: 0.625,
    hourlyOnDemandUsd: 2.09,
  },
  "n2-highmem-64": {
    machineType: "n2-highmem-64",
    vcpus: 64,
    ramGb: 512,
    diskGb: 1500,
    estimatedBuildMinutes: 40,
    hourlySpotUsd: 1.25,
    hourlyOnDemandUsd: 4.18,
  },
};

/** Validate whether a positional argument is a supported `gcp-aosp` action. */
export function isGcpAospAction(value: string): value is GcpAospAction {
  return value === "plan"
    || value === "bootstrap-script"
    || value === "provision"
    || value === "fetch"
    || value === "teardown";
}

/** Validate whether `--target` is a supported `gcp-aosp` device target. */
export function isGcpAospTarget(value: string): value is GcpAospTarget {
  return value === "pixel10a" || value === "cuttlefish";
}

function findGcloudBinary(): string | null {
  const onPath = findBinary("gcloud");
  if (onPath !== null) return onPath;
  const userGcloud = path.join(os.homedir(), ".local/share/google-cloud-sdk/bin/gcloud");
  return fs.existsSync(userGcloud) ? userGcloud : null;
}

function readJsonRecord(filePath: string): Record<string, unknown> {
  if (!fs.existsSync(filePath)) return {};
  try {
    const parsed: unknown = JSON.parse(fs.readFileSync(filePath, "utf8"));
    return typeof parsed === "object" && parsed !== null && !Array.isArray(parsed)
      ? parsed as Record<string, unknown>
      : {};
  } catch {
    return {};
  }
}

function resolveMachineProfile(machineType: string, spot: boolean): GcpMachineProfile {
  const base = MACHINE_PROFILES[machineType] ?? {
    machineType,
    vcpus: 44,
    ramGb: 176,
    diskGb: 1000,
    estimatedBuildMinutes: 65,
    hourlySpotUsd: 0.65,
    hourlyOnDemandUsd: 2.1,
  };
  const hours = base.estimatedBuildMinutes / 60;
  const diskCost = 0.25;
  const rate = spot ? base.hourlySpotUsd : base.hourlyOnDemandUsd;
  const estimatedBuildUsd = Math.round((hours * rate + diskCost) * 100) / 100;
  return { ...base, estimatedBuildUsd };
}

function normalizeBucket(raw: string | undefined): string {
  const trimmed = (raw ?? DEFAULT_BUCKET).trim().replace(/\/+$/, "");
  return trimmed.startsWith("gs://") ? trimmed : `gs://${trimmed}`;
}

function extractPinMetadata(rootDir: string, target: GcpAospTarget): {
  readonly aospTag: string;
  readonly deviceCodename: string;
  readonly lunchTarget: string;
  readonly factoryImageFilename: string;
  readonly factoryImageSha256: string;
  readonly gmsCompatRepos: readonly { readonly name: string; readonly commit: string; readonly targetPath: string }[];
} {
  const aospLock = readJsonRecord(path.join(rootDir, ".eliza/packages/os/aosp/aosp.lock.json"));
  const profiles = (aospLock.profiles ?? {}) as Record<string, Record<string, unknown>>;
  const selectedProfile = target === "cuttlefish" ? (profiles.cuttlefish ?? profiles.pixel10a ?? {}) : (profiles.pixel10a ?? {});
  const manifest = (selectedProfile.manifest ?? {}) as Record<string, unknown>;
  const gmsPin = readJsonRecord(path.join(rootDir, "apps/app/aosp/sandboxed-play/gmscompat-pin.json"));
  const gmsReposRaw = (gmsPin.repositories ?? {}) as Record<string, Record<string, unknown>>;

  const gmsCompatRepos = ["GmsCompat", "GmsCompatConfig", "frameworksBaseGmsCompat"]
    .map((name) => {
      const entry = gmsReposRaw[name] ?? {};
      return {
        name,
        commit: typeof entry.commit === "string" ? entry.commit : "",
        targetPath: typeof entry.targetPath === "string" ? entry.targetPath : "",
      };
    })
    .filter((entry) => entry.commit !== "");

  if (target === "cuttlefish") {
    const cfConfig = readJsonRecord(path.join(rootDir, "apps/app/aosp/cuttlefish.json"));
    const productName = typeof cfConfig.productName === "string" ? cfConfig.productName : "alpha_cf_x86_64_phone";
    const releaseConfig = typeof cfConfig.releaseConfig === "string" ? cfConfig.releaseConfig : "trunk_staging";
    return {
      aospTag: typeof manifest.tag === "string" ? manifest.tag : "android-17.0.0_r1",
      deviceCodename: "vsoc_x86_64_only",
      lunchTarget: `${productName}-${releaseConfig}-userdebug`,
      factoryImageFilename: "",
      factoryImageSha256: "",
      gmsCompatRepos,
    };
  }

  const release = readJsonRecord(path.join(rootDir, "apps/app/aosp/pixel10a-release.json"));
  const releaseDevice = (release.device ?? {}) as Record<string, unknown>;
  const releaseLunch = (release.lunch ?? {}) as Record<string, unknown>;
  const channel = readJsonRecord(path.join(rootDir, "apps/app/aosp/pixel10a-ota-channel.json"));
  const recovery = (channel.recovery ?? {}) as Record<string, Record<string, unknown>>;
  const factory = recovery.stockFactoryImage ?? {};

  return {
    aospTag: typeof manifest.tag === "string" ? manifest.tag : "android-17.0.0_r1",
    deviceCodename: typeof releaseDevice.codename === "string" ? releaseDevice.codename : "stallion",
    lunchTarget: typeof releaseLunch.development === "string" ? releaseLunch.development : DEFAULT_LUNCH_TARGET,
    factoryImageFilename: typeof factory.filename === "string" ? factory.filename : "stallion-cp3a.261005.005-factory-d1d25502.zip",
    factoryImageSha256: typeof factory.sha256 === "string" ? factory.sha256 : "",
    gmsCompatRepos,
  };
}

function nativePinMetadata(root: string, target: GcpAospTarget) {
  const read = (file: string) => readRecord(path.join(root, "apps/app/aosp", file));
  const catalog = path.join(root, ".eliza/packages/os/aosp/aosp.lock.json");
  const release = read("pixel10a-release.json");
  const lock = record(release.sourceLock, "Pixel source lock");
  if (digest(catalog) !== lock.catalogSha256) throw new Error("Prepared builder source catalog differs from the Pixel release pin");
  const profiles = record(readRecord(catalog).profiles, "AOSP profiles");
  const profile = record(profiles[target], target);
  const aospTag = checked(record(profile.manifest, "AOSP manifest").tag, WORD, "AOSP tag");
  const repos = record(read("sandboxed-play/gmscompat-pin.json").repositories, "GmsCompat pins");
  const gmsCompatRepos = ["GmsCompat", "GmsCompatConfig", "frameworksBaseGmsCompat"].map((name) => {
    const repo = record(repos[name], name);
    return { name, commit: checked(repo.commit, COMMIT, name), targetPath: checked(repo.targetPath, /^[A-Za-z0-9/_-]+$/, name) };
  });
  if (target === "cuttlefish") {
    const cf = read("cuttlefish.json");
    const product = checked(cf.productName, WORD, "Cuttlefish product");
    const config = checked(cf.releaseConfig, WORD, "Cuttlefish config");
    return { aospTag, gmsCompatRepos, deviceCodename: "vsoc_x86_64_only", lunchTarget: `${product}-${config}-userdebug`,
      factoryImageFilename: "", factoryImageSha256: "" };
  }
  const recovery = record(read("pixel10a-ota-channel.json").recovery, "Pixel recovery");
  const factory = record(recovery.stockFactoryImage, "factory image");
  return {
    aospTag, gmsCompatRepos,
    deviceCodename: checked(record(release.device, "device").codename, WORD, "Pixel codename"),
    lunchTarget: checked(record(release.lunch, "lunch").development, /^[a-z0-9_]+-[a-z0-9_]+-userdebug$/, "Pixel development lunch"),
    factoryImageFilename: checked(factory.filename, /^stallion-[a-z0-9.]+-factory-[a-f0-9]{8}\.zip$/, "factory filename"),
    factoryImageSha256: checked(factory.sha256, SHA, "factory SHA-256"),
  };
}

function bucketUri(raw: string) {
  const name = raw.replace(/^gs:\/\//, "").replace(/\/+$/, "");
  checked(name, /^[a-z0-9][a-z0-9._-]{1,220}[a-z0-9](?:\/[A-Za-z0-9_-][A-Za-z0-9._-]*)*$/, "--bucket");
  return `gs://${name}`;
}

function nativeProfile(flags: GcpAospFlags, ctx: CliContext, target: GcpAospTarget, machine: GcpMachineProfile) {
  const development = flags.development ?? false;
  if (development && target !== "cuttlefish") throw new Error("--development is restricted to --target cuttlefish");
  const diskType = flags.diskType ?? "pd-ssd";
  if (diskType !== "pd-ssd" && diskType !== "pd-standard") throw new Error("Invalid --disk-type");
  if (machine.machineType.startsWith("c3-") && diskType === "pd-standard") throw new Error("Choose an N2 machine with --disk-type pd-standard");
  const builderImage = flags.builderImage === undefined ? undefined : checked(flags.builderImage, IMAGE, "--builder-image from pixel-host");
  const builderImageId = flags.builderImageId === undefined ? undefined : checked(flags.builderImageId, ID, "--builder-image-id");
  const serviceAccount = flags.serviceAccount === undefined ? undefined :
    checked(flags.serviceAccount, /^[a-z][a-z0-9-]{4,28}[a-z0-9]@[a-z][a-z0-9-]+\.iam\.gserviceaccount\.com$/, "--service-account for builds");
  const inputs = flags.apkDir === undefined && flags.launcherApk === undefined && flags.launcherManifest === undefined
    ? undefined : inspectInputs(flags, ctx, target, development);
  return { development, diskType, nestedVirtualization: target === "cuttlefish", builderImage, builderImageId, serviceAccount, inputs };
}

/** Build the deterministic GCP AOSP build plan for Pixel 10a (`alpha_stallion_phone`) or Cuttlefish (`alpha_cf_x86_64_phone`). */
export function buildGcpAospPlan(flags: GcpAospFlags, ctx: CliContext): GcpAospPlan {
  const target: GcpAospTarget = flags.target ?? "pixel10a";
  const isCuttlefish = target === "cuttlefish";
  const native = flags.nativePlan === true && flags.action === "plan";
  const owned = flags.action === "teardown" && flags.instance !== undefined;
  const instanceName = native || owned
    ? checked(flags.instance ?? `alpha-next-${target}-builder`, /^[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$/, "--instance")
    : isCuttlefish ? CUTTLEFISH_DEFAULT_INSTANCE_NAME : DEFAULT_INSTANCE_NAME;
  const project = flags.project ?? (isCuttlefish && !native ? CUTTLEFISH_DEFAULT_PROJECT : DEFAULT_PROJECT);
  const zone = flags.zone ?? (isCuttlefish || native ? CUTTLEFISH_DEFAULT_ZONE : DEFAULT_ZONE);
  if (native || owned) {
    checked(project, /^[a-z][a-z0-9-]{4,28}[a-z0-9]$/, "--project");
    checked(zone, /^[a-z]+-[a-z]+[0-9]+-[a-z]$/, "--zone");
  }
  const bucket = native ? bucketUri(flags.bucket ?? DEFAULT_BUCKET) : normalizeBucket(flags.bucket);
  const machineType = flags.machine ?? (isCuttlefish || native ? CUTTLEFISH_DEFAULT_MACHINE : DEFAULT_MACHINE);
  if (native && !Object.hasOwn(MACHINE_PROFILES, machineType)) throw new Error(`Unknown --machine profile ${machineType}`);
  const machine = resolveMachineProfile(machineType, flags.spot);
  const meta = native ? nativePinMetadata(ctx.rootDir, target) : extractPinMetadata(ctx.rootDir, target);
  const gcloudPath = findGcloudBinary();
  const sshTunnel = [
    "gcloud",
    "compute",
    "ssh",
    instanceName,
    `--project=${project}`,
    `--zone=${zone}`,
    "--",
    "-N",
    "-L",
    "16520:127.0.0.1:6520",
    "-L",
    "8443:127.0.0.1:8443",
  ];

  const teardown = [
    "gcloud",
    "compute",
    "instances",
    isCuttlefish && !owned ? "stop" : "delete",
    instanceName,
    `--project=${project}`,
    `--zone=${zone}`,
    "--quiet",
  ];

  return {
    action: flags.action,
    target,
    instanceName,
    project,
    zone,
    bucket,
    spot: flags.spot,
    lunchTarget: meta.lunchTarget || (isCuttlefish ? CUTTLEFISH_DEFAULT_LUNCH_TARGET : DEFAULT_LUNCH_TARGET),
    aospTag: meta.aospTag,
    deviceCodename: meta.deviceCodename,
    factoryImageFilename: meta.factoryImageFilename,
    factoryImageSha256: meta.factoryImageSha256,
    gmsCompatRepos: meta.gmsCompatRepos,
    machine: native ? { ...machine, diskGb: 1500 } : machine,
    ...(native ? { native: nativeProfile(flags, ctx, target, machine) } : {}),
    gcloudPath,
    gcloudAvailable: gcloudPath !== null,
    image: isCuttlefish
      ? { kind: "unavailable", reason: "Cuttlefish has no reviewed system update channel and platform certificate." }
      : { kind: "protected-release", workflow: "https://github.com/AlphaPhone/alpha/actions/workflows/release-pixel.yml" },
    commands: { sshTunnel, teardown },
  };
}

function teardownOwnedInstance(flags: GcpAospFlags, ctx: CliContext, plan: GcpAospPlan, gcloud: string) {
  if (!flags.instance || !flags.project || !flags.zone) throw new Error("Live teardown requires explicit --project, --zone and --instance with an ownership receipt");
  const file = path.resolve(ctx.cwd, flags.receipt ?? `${plan.instanceName}.alpha-next.json`);
  if (!fs.existsSync(file)) throw new Error(`Missing native VM ownership receipt at ${file}. Use --receipt to specify the original receipt.`);
  const receipt = readRecord(file);
  if (receipt.instanceName !== plan.instanceName || receipt.project !== plan.project || receipt.zone !== plan.zone
    || receipt.target !== plan.target || (flags.bucket !== undefined && receipt.bucket !== bucketUri(flags.bucket))) {
    throw new Error("Build ownership receipt does not match the requested target");
  }
  const owner = checked(receipt.owner, OWNER, "receipt owner");
  const savedId = checked(receipt.instanceId, ID, "receipt instance ID");
  checked(receipt.sourceCommit, COMMIT, "receipt commit");
  checked(receipt.inputsSha256, SHA, "receipt archive digest");
  checked(receipt.builderImage, IMAGE, "receipt compiler image");
  checked(receipt.builderImageId, ID, "receipt image ID");
  checked(receipt.aospTag, WORD, "receipt AOSP tag");
  checked(receipt.lunchTarget, WORD, "receipt lunch target");
  checked(receipt.deviceCodename, WORD, "receipt device");
  bucketUri(checked(receipt.bucket, /^gs:\/\//, "receipt bucket"));
  const description = execFileSync(gcloud, ["compute", "instances", "describe", plan.instanceName,
    `--project=${plan.project}`, `--zone=${plan.zone}`, "--format=json(id,metadata.items)"],
    { cwd: ctx.cwd, encoding: "utf8", stdio: ["ignore", "pipe", "inherit"] });
  const info = record(JSON.parse(description), "instance");
  const items = record(info.metadata, "instance ownership metadata").items;
  const matches = (key: string, expected: string) => {
    if (!Array.isArray(items)) return false;
    const rows = items.map((item: unknown) => record(item, "metadata item")).filter((item) => item.key === key);
    return rows.length === 1 && rows[0]?.value === expected;
  };
  if (!matches("alpha-build-owner", owner) || !matches("alpha-build-target", plan.target)) {
    throw new Error("Refusing to operate on a VM with different build ownership metadata");
  }
  if (checked(info.id, ID, "instance ID") !== savedId) throw new Error("Refusing teardown of a replacement instance");
  execFileSync(gcloud, plan.commands.teardown.slice(1), { cwd: ctx.cwd, stdio: "inherit" });
}

/** Execute `pnpm cli alpha-next gcp-aosp [plan|bootstrap-script|provision|fetch|teardown]`. */
export function runGcpAosp(
  flags: GcpAospFlags,
  ctx: CliContext,
): CommandResult<GcpAospReport> {
  let plan: GcpAospPlan;
  try {
    plan = buildGcpAospPlan(flags, ctx);
  } catch (error) {
    return { ok: false, message: error instanceof Error ? error.message : String(error) };
  }
  const status = plan.image.kind === "protected-release"
    ? `Build Pixel images with the protected release-pixel workflow. Select the published launcher run and attempt at ${plan.image.workflow}.`
    : plan.image.reason;
  const report: GcpAospReport = {
    subcommand: "gcp-aosp",
    action: flags.action,
    mode: flags.action === "plan" || flags.dryRun ? "dry-run" : "live",
    executed: false,
    plan,
  };
  if (flags.action === "plan") {
    if (plan.native) {
      const lines = [status, `Native plan only: ${plan.project}/${plan.zone}/${plan.instanceName} (${plan.machine.machineType}, ${plan.lunchTarget})`];
      if (plan.native.inputs) lines.push(`Verified ${plan.native.inputs.apkCount} native APKs for ${plan.native.inputs.abi}`);
      return { ok: true, data: report, lines };
    }
    return { ok: true, data: report, lines: [status, `Existing VM: ${plan.project}/${plan.zone}/${plan.instanceName}`] };
  }
  if (flags.action !== "teardown") {
    return { ok: false, message: status, data: report };
  }
  if (flags.nativePlan) return { ok: false, message: "--native-plan is only valid for plan", data: report };
  const command = plan.commands.teardown;
  if (flags.dryRun) {
    return { ok: true, data: report, lines: [command.join(" ")] };
  }
  if (!plan.gcloudPath) {
    return { ok: false, message: `gcloud CLI not found in PATH. Install Google Cloud SDK or rerun with --dry-run. Command: ${command.join(" ")}`, data: report };
  }
  try {
    teardownOwnedInstance(flags, ctx, plan, plan.gcloudPath);
  } catch (error) {
    return { ok: false, message: error instanceof Error ? error.message : String(error), data: report };
  }
  return { ok: true, data: { ...report, executed: true }, lines: [`Tore down ${plan.instanceName}.`] };
}
