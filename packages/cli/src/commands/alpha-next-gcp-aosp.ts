import { execFileSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { CliContext, CommandResult } from "../runner.ts";
import { checked, digest, packInputs, readRecord, record } from "./alpha-next-gcp-inputs.ts";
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
  readonly out: string | undefined;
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
  readonly development: boolean;
  readonly receiptPath: string;
  readonly scriptPath: string;
  readonly builderImage: string;
  readonly builderImageId: string;
  readonly sourceCommit: string;
  readonly inputsSha256: string;
  readonly owner: string;
  readonly artifacts: readonly string[];
  readonly outputPrefix: string;
  readonly requiredFlags: readonly string[];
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
  readonly commands: {
    readonly provision: readonly string[];
    readonly startInstance: readonly string[];
    readonly sshTunnel: readonly string[];
    readonly fetch: readonly string[];
    readonly flashLocal: readonly string[];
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
  readonly bootstrapScript?: string;
  readonly scriptPath?: string;
}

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
    diskGb: 1500,
    estimatedBuildMinutes: 65,
    hourlySpotUsd: 0.65,
    hourlyOnDemandUsd: 2.1,
  },
  "c3-standard-88": {
    machineType: "c3-standard-88",
    vcpus: 88,
    ramGb: 352,
    diskGb: 1500,
    estimatedBuildMinutes: 42,
    hourlySpotUsd: 1.3,
    hourlyOnDemandUsd: 4.2,
  },
  "n2-standard-64": {
    machineType: "n2-standard-64",
    vcpus: 64,
    ramGb: 256,
    diskGb: 1500,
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

function resolveMachineProfile(machineType: string, spot: boolean): GcpMachineProfile {
  const base = Object.hasOwn(MACHINE_PROFILES, machineType) ? MACHINE_PROFILES[machineType] : undefined;
  if (!base) throw new Error(`Unknown --machine profile ${machineType}`);
  const hours = base.estimatedBuildMinutes / 60;
  const diskCost = 0.25;
  const rate = spot ? base.hourlySpotUsd : base.hourlyOnDemandUsd;
  const estimatedBuildUsd = Math.round((hours * rate + diskCost) * 100) / 100;
  return { ...base, estimatedBuildUsd };
}

function extractPinMetadata(root: string, target: GcpAospTarget) {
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

interface BuildIdentity {
  readonly owner: string;
  readonly sourceCommit: string;
  readonly inputsSha256: string;
  readonly pins?: ReturnType<typeof extractPinMetadata>;
}

function explicitInstance(flags: GcpAospFlags) {
  if (!flags.instance || !flags.project || !flags.zone) throw new Error("Live GCP actions require explicit --project, --zone and --instance");
  return checked(flags.instance, /^[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$/, "--instance");
}

/** Plans use visibly incomplete placeholders until an input archive has been verified. */
export function buildGcpAospPlan(flags: GcpAospFlags, ctx: CliContext, build?: BuildIdentity): GcpAospPlan {
  const target = flags.target ?? "pixel10a";
  const cf = target === "cuttlefish";
  const development = flags.development ?? false;
  if (development && !cf) throw new Error("--development is restricted to --target cuttlefish");
  const meta = build?.pins ?? extractPinMetadata(ctx.rootDir, target);
  const instanceName = checked(flags.instance ?? `alpha-next-${target}-builder`, /^[a-z](?:[a-z0-9-]{0,61}[a-z0-9])?$/, "--instance");
  const project = checked(flags.project ?? "alpha-aosp-build", /^[a-z][a-z0-9-]{4,28}[a-z0-9]$/, "--project");
  const zone = checked(flags.zone ?? "us-east1-b", /^[a-z]+-[a-z]+[0-9]+-[a-z]$/, "--zone");
  const bucket = bucketUri(flags.bucket ?? "gs://alpha-next-aosp-artifacts");
  const diskType = flags.diskType ?? "pd-ssd";
  if (diskType !== "pd-ssd" && diskType !== "pd-standard") throw new Error("Invalid --disk-type");
  const machine = resolveMachineProfile(flags.machine ?? "n2-highmem-64", flags.spot);
  if (machine.machineType.startsWith("c3-") && diskType === "pd-standard") throw new Error("Choose an N2 machine with --disk-type pd-standard");
  const builderImage = flags.builderImage === undefined ? "<builder-image>" : checked(flags.builderImage, IMAGE, "--builder-image from pixel-host");
  const builderImageId = flags.builderImageId === undefined ? "<builder-image-id>" : checked(flags.builderImageId, ID, "--builder-image-id");
  const serviceAccount = flags.serviceAccount === undefined ? "<service-account>" :
    checked(flags.serviceAccount, /^[a-z][a-z0-9-]{4,28}[a-z0-9]@[a-z][a-z0-9-]+\.iam\.gserviceaccount\.com$/, "--service-account for builds");
  const receiptPath = path.resolve(ctx.cwd, flags.receipt ?? `${instanceName}.alpha-next.json`);
  const scriptPath = path.resolve(ctx.cwd, flags.out ?? `${instanceName}.${target}.bootstrap.sh`);
  if (/[,\r\n]/.test(scriptPath)) throw new Error("Invalid startup script path");
  const gcloudPath = findGcloudBinary();
  const owner = build?.owner ?? "<build-owner>";
  const sourceCommit = build?.sourceCommit ?? "<source-commit>";
  const inputsSha256 = build?.inputsSha256 ?? "<inputs-sha256>";
  const outputPrefix = `${bucket}/${target}/${instanceName}/${owner}`;
  const requiredFlags = ["--project", "--zone", "--instance",
    ...(flags.action === "teardown" || flags.action === "fetch" ? [] :
      ["--bucket", "--builder-image", "--builder-image-id", "--service-account", "--apk-dir", ...(cf ? [] : ["--launcher-apk", "--launcher-manifest"])])];
  const place = [`--project=${project}`, `--zone=${zone}`];
  const provision = [
    "gcloud", "compute", "instances", "create", instanceName, ...place,
    `--machine-type=${machine.machineType}`, `--image=${builderImage}`, `--boot-disk-size=${String(machine.diskGb)}GB`,
    `--boot-disk-type=${diskType}`, "--scopes=storage-rw", `--service-account=${serviceAccount}`,
    "--shielded-secure-boot", "--shielded-vtpm", "--shielded-integrity-monitoring",
    "--no-restart-on-failure", "--max-run-duration=11h", "--instance-termination-action=DELETE",
    ...(cf ? ["--enable-nested-virtualization"] : []),
    ...(flags.spot ? ["--provisioning-model=SPOT"] : []),
    `--metadata=enable-oslogin=TRUE,block-project-ssh-keys=TRUE,alpha-build-owner=${owner},alpha-build-target=${target}`,
    `--metadata-from-file=startup-script=${scriptPath}`,
  ];
  const startInstance = ["gcloud", "compute", "instances", "start", instanceName, ...place];
  const sshTunnel = ["gcloud", "compute", "ssh", instanceName, ...place, "--", "-N", "-L", "16520:127.0.0.1:6520", "-L", "8443:127.0.0.1:8443"];
  const stem = `alpha-next-${cf ? "cuttlefish" : meta.deviceCodename}`;
  const artifacts = [`${stem}-img.zip`, ...(cf ? ["cvd-host_package.tar.gz"] : []), `${stem}-build-manifest.json`];
  const outputDir = `./out-${target}/${instanceName}-${owner}/`;
  const fetch = ["gcloud", "storage", "cp", ...artifacts.map((name) => `${outputPrefix}/${name}`), outputDir];
  const flashLocal = cf ? [
    `cd ${outputDir}`, "command -v cvd", "tar -xzf cvd-host_package.tar.gz", `unzip ${stem}-img.zip`,
    'ANDROID_HOST_OUT="$PWD" ANDROID_PRODUCT_OUT="$PWD" cvd start --start_webrtc=true --daemon',
  ] : [
    'adb -s "${ALPHA_PIXEL_SERIAL:?select the test Pixel}" reboot bootloader',
    `fastboot -s "\${ALPHA_PIXEL_SERIAL:?select the test Pixel}" update ${outputDir}${stem}-img.zip`,
  ];
  const teardown = ["gcloud", "compute", "instances", "delete", instanceName, ...place];
  return {
    action: flags.action, target, development, instanceName, project, zone, bucket, spot: flags.spot, machine,
    builderImage, builderImageId, receiptPath, scriptPath, sourceCommit, inputsSha256, owner,
    outputPrefix, requiredFlags, artifacts, ...meta, gcloudPath, gcloudAvailable: gcloudPath !== null,
    commands: { provision, startInstance, sshTunnel, fetch, flashLocal, teardown },
  };
}

/** Render an unattended native build for a disposable, prepared compiler disk. */
export function renderGcpBootstrapScript(plan: GcpAospPlan): string {
  const variables = {
    TARGET: plan.target, DEVELOPMENT: String(plan.development), AOSP_TAG: plan.aospTag, LUNCH_TARGET: plan.lunchTarget,
    FACTORY_ZIP: plan.factoryImageFilename, FACTORY_SHA256: plan.factoryImageSha256,
    SOURCE_COMMIT: plan.sourceCommit, INPUTS_SHA256: plan.inputsSha256,
    PREFIX: plan.outputPrefix.slice("gs://".length), BUILD_OWNER: plan.owner,
    JOBS: String(plan.machine.vcpus), GOMEMLIMIT: `${String(Math.floor(plan.machine.ramGb * 0.75))}GiB`,
  };
  return [
    "#!/usr/bin/env bash",
    "set -euo pipefail",
    ...Object.entries(variables).map(([name, value]) => `${name}='${value.replaceAll("'", "'\\''")}'`),
    fs.readFileSync(new URL("./alpha-next-gcp-guest.sh", import.meta.url), "utf8"),
  ].join("\n");
}

function writeNew(file: string, data: string, mode: number) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, data, { flag: "wx", mode });
}

function gcloud(plan: GcpAospPlan, args: readonly string[], cwd: string) {
  if (!plan.gcloudPath) throw new Error("Install the gcloud CLI or rerun with --dry-run");
  return execFileSync(plan.gcloudPath, args, { cwd, encoding: "utf8", stdio: ["ignore", "pipe", "inherit"] }).trim();
}

function place(plan: GcpAospPlan) {
  return [`--project=${plan.project}`, `--zone=${plan.zone}`];
}

function ownedInstance(plan: GcpAospPlan, cwd: string) {
  const description = gcloud(plan, ["compute", "instances", "describe", plan.instanceName, ...place(plan), "--format=json(id,metadata.items)"], cwd);
  const info = record(JSON.parse(description), "instance");
  const items = record(info.metadata, "instance ownership metadata").items;
  const matches = (key: string, expected: string) => {
    if (!Array.isArray(items)) return false;
    const rows = items.map((item: unknown) => record(item, "metadata item")).filter((item) => item.key === key);
    return rows.length === 1 && rows[0]?.value === expected;
  };
  if (!matches("alpha-build-owner", plan.owner) || !matches("alpha-build-target", plan.target)) {
    throw new Error("Refusing to operate on a VM with different build ownership metadata");
  }
  return checked(info.id, ID, "instance ID");
}

function provision(flags: GcpAospFlags, ctx: CliContext, preview: GcpAospPlan): GcpAospPlan {
  explicitInstance(flags);
  if (!flags.builderImage || !flags.builderImageId || !flags.serviceAccount || !flags.bucket) {
    throw new Error(`Provision requires ${preview.requiredFlags.join(", ")}`);
  }
  if (fs.existsSync(preview.receiptPath) || fs.existsSync(preview.scriptPath)) throw new Error("Use new receipt and startup script paths");
  const work = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-native-build-"));
  try {
    const { source, archive, inputsSha256 } = packInputs(flags, ctx, preview, work);
    const owner = randomBytes(16).toString("hex");
    const plan = buildGcpAospPlan(flags, ctx, { owner, sourceCommit: source, inputsSha256 });
    const image = IMAGE.exec(plan.builderImage);
    if (!image?.[1] || !image[2]) throw new Error("Invalid compiler image");
    const actualId = gcloud(plan, ["compute", "images", "describe", image[2], `--project=${image[1]}`, "--format=value(id)"], ctx.cwd);
    if (actualId !== plan.builderImageId) throw new Error("Compiler image ID does not match the pixel-host pin");

    writeNew(plan.scriptPath, renderGcpBootstrapScript(plan), 0o700);
    const receipt = {
      development: plan.development, aospTag: plan.aospTag, lunchTarget: plan.lunchTarget, deviceCodename: plan.deviceCodename,
      owner, sourceCommit: source, inputsSha256, instanceName: plan.instanceName, project: plan.project,
      zone: plan.zone, target: plan.target, bucket: plan.bucket, builderImage: plan.builderImage, builderImageId: plan.builderImageId,
    };
    writeNew(plan.receiptPath, JSON.stringify(receipt) + "\n", 0o600);
    gcloud(plan, ["storage", "cp", "--if-generation-match=0", archive, `${plan.outputPrefix}/inputs.tar.gz`], ctx.cwd);
    gcloud(plan, plan.commands.provision.slice(1), ctx.cwd);
    const instanceId = ownedInstance(plan, ctx.cwd);
    const tmpReceipt = `${plan.receiptPath}.${owner}`;
    writeNew(tmpReceipt, JSON.stringify({ ...receipt, instanceId }) + "\n", 0o600);
    fs.renameSync(tmpReceipt, plan.receiptPath);
    const diskId = gcloud(plan, ["compute", "disks", "describe", plan.instanceName, ...place(plan), "--format=value(sourceImageId)"], ctx.cwd);
    if (diskId !== plan.builderImageId) {
      teardown(plan, instanceId, ctx.cwd);
      throw new Error("Unexpected compiler boot disk image ID. Deleted the owned VM");
    }
    return plan;
  } finally {
    fs.rmSync(work, { recursive: true, force: true });
  }
}

function teardown(plan: GcpAospPlan, savedId: unknown, cwd: string) {
  const observedId = ownedInstance(plan, cwd);
  if (savedId !== undefined && observedId !== savedId) throw new Error("Refusing teardown of a replacement instance");
  gcloud(plan, [...plan.commands.teardown.slice(1), "--quiet"], cwd);
}

function fetchBuild(plan: GcpAospPlan, cwd: string) {
  const output = path.resolve(cwd, plan.commands.fetch.at(-1) ?? "");
  if (fs.existsSync(output)) throw new Error(`Refusing to replace ${output}`);
  fs.mkdirSync(path.dirname(output), { recursive: true });
  const temp = fs.mkdtempSync(path.join(path.dirname(output), ".fetch-"));
  try {
    gcloud(plan, [...plan.commands.fetch.slice(1, -1), temp + path.sep], cwd);
    const manifest = readRecord(path.join(temp, plan.artifacts.at(-1) ?? ""));
    if (manifest.development !== plan.development || manifest.sourceCommit !== plan.sourceCommit || manifest.inputsSha256 !== plan.inputsSha256 || manifest.owner !== plan.owner
      || manifest.aospTag !== plan.aospTag || manifest.lunch !== plan.lunchTarget) {
      throw new Error("Build manifest does not match this native build");
    }
    for (const name of plan.artifacts.slice(0, -1)) {
      if (digest(path.join(temp, name)) !== (name.endsWith(".zip") ? manifest.imageSha256 : manifest.hostSha256)) {
        throw new Error(`Fetched ${name} SHA-256 mismatch`);
      }
    }
    fs.renameSync(temp, output);
  } finally {
    fs.rmSync(temp, { recursive: true, force: true });
  }
}

function resumeBuild(flags: GcpAospFlags, ctx: CliContext): GcpAospPlan {
  const instanceName = explicitInstance(flags);
  const receipt = readRecord(path.resolve(ctx.cwd, flags.receipt ?? `${instanceName}.alpha-next.json`));
  if (receipt.instanceName !== instanceName || receipt.project !== flags.project || receipt.zone !== flags.zone
    || receipt.target !== (flags.target ?? "pixel10a") || (flags.bucket !== undefined && receipt.bucket !== bucketUri(flags.bucket))) {
    throw new Error("Build ownership receipt does not match the requested target");
  }
  const plan = buildGcpAospPlan({
    ...flags, development: receipt.development === true, bucket: checked(receipt.bucket, /^gs:\/\//, "receipt bucket"),
    builderImage: checked(receipt.builderImage, IMAGE, "receipt compiler image"),
    builderImageId: checked(receipt.builderImageId, ID, "receipt image ID"),
  }, ctx, {
    sourceCommit: checked(receipt.sourceCommit, COMMIT, "receipt commit"),
    inputsSha256: checked(receipt.inputsSha256, SHA, "receipt archive digest"),
    owner: checked(receipt.owner, OWNER, "receipt owner"),
    pins: {
      aospTag: checked(receipt.aospTag, WORD, "receipt AOSP tag"),
      lunchTarget: checked(receipt.lunchTarget, WORD, "receipt lunch target"),
      deviceCodename: checked(receipt.deviceCodename, WORD, "receipt device"),
      factoryImageFilename: "", factoryImageSha256: "", gmsCompatRepos: [],
    },
  });
  if (flags.action === "teardown") teardown(plan, receipt.instanceId, ctx.cwd);
  else fetchBuild(plan, ctx.cwd);
  return plan;
}

/** Execute or preview a native AOSP build. No cloud action is taken for plan or dry run. */
export function runGcpAosp(flags: GcpAospFlags, ctx: CliContext): CommandResult<GcpAospReport> {
  try {
    const action = flags.action;
    const dry = action === "plan" || flags.dryRun;
    const preview = !dry && (action === "teardown" || action === "fetch") ? resumeBuild(flags, ctx) : buildGcpAospPlan(flags, ctx);
    const script = action === "bootstrap-script" || (action === "provision" && dry) ? renderGcpBootstrapScript(preview) : undefined;
    const writeScript = action === "bootstrap-script" && !dry && !!flags.out;
    if (writeScript && script) writeNew(preview.scriptPath, script, 0o700);
    const live = !dry && action !== "bootstrap-script";
    const plan = live && action === "provision" ? provision(flags, ctx, preview) : preview;
    const lines = [
      `alpha-next gcp-aosp ${action} (${dry ? "dry-run" : "live"})  ${plan.lunchTarget}  ${plan.aospTag}`,
      `  instance: ${plan.project}/${plan.zone}/${plan.instanceName}  receipt: ${plan.receiptPath}`,
    ];
    if (action === "plan" || action === "provision") {
      lines.push(
        `  ${plan.machine.machineType}  estimate: ~${String(plan.machine.estimatedBuildMinutes)} min, ~$${plan.machine.estimatedBuildUsd.toFixed(2)} (${plan.spot ? "Spot" : "On-Demand"})`,
        `  live inputs: ${plan.requiredFlags.join(" ")}`,
        `  private source and APK archive: ${plan.outputPrefix}/inputs.tar.gz`,
      );
    }
    if (action === "bootstrap-script") lines.push(writeScript ? `  wrote template: ${plan.scriptPath}` : script ?? "");
    if (action === "fetch" && live) lines.push(`  verified: ${plan.commands.fetch.at(-1)}`);
    return { ok: true, data: {
      subcommand: "gcp-aosp", action, mode: dry ? "dry-run" : "live", executed: live || writeScript, plan,
      ...(script ? { bootstrapScript: script } : {}),
      ...(writeScript || (live && action === "provision") ? { scriptPath: plan.scriptPath } : {}),
    }, lines };
  } catch (error) {
    return { ok: false, message: error instanceof Error ? error.message : String(error) };
  }
}
