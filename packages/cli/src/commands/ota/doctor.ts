import { coreManifestUrl } from "./channel.ts";
import fs from "node:fs";
import path from "node:path";
import { stableOsManifest } from "../pixel-stable.ts";

export type DoctorStatus = "pass" | "warn" | "fail";

export interface DoctorCheck {
  readonly id: string;
  readonly status: DoctorStatus;
  readonly summary: string;
  readonly detail?: string;
}

export interface DoctorReport {
  readonly ok: boolean;
  readonly passed: number;
  readonly warnings: number;
  readonly failed: number;
  readonly checks: readonly DoctorCheck[];
}

function readText(filePath: string): string | undefined {
  if (!fs.existsSync(filePath)) return undefined;
  return fs.readFileSync(filePath, "utf8");
}

function readJson(filePath: string): Record<string, unknown> | undefined {
  const raw = readText(filePath);
  if (raw === undefined) return undefined;
  const parsed: unknown = JSON.parse(raw);
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) return undefined;
  return parsed as Record<string, unknown>;
}

function matchStringVal(text: string, name: string): string | undefined {
  return new RegExp(`pure val ${name}\\s*=\\s*"([^"]+)"`).exec(text)?.[1];
}

function matchIntVal(text: string, name: string): number | undefined {
  const raw = new RegExp(`pure val ${name}\\s*=\\s*(\\d+)`).exec(text)?.[1];
  return raw === undefined ? undefined : Number(raw);
}

function checkLauncherChannel(rootDir: string): DoctorCheck {
  const spec = readText(path.join(rootDir, "spec/release/index.md")) ?? "";
  const cap = readText(path.join(rootDir, "apps/app/capacitor.config.ts")) ?? "";
  const host = readJson(path.join(rootDir, "apps/app/android/host.json"));
  const repo = matchStringVal(spec, "channelRepository");
  const repoId = matchIntVal(spec, "channelRepositoryId");
  const tag = matchStringVal(spec, "channelTag");
  const manifest = matchStringVal(spec, "channelManifest");
  const expectedUrl = repo && tag && manifest
    ? `https://github.com/${repo}/releases/download/${tag}/${manifest}`
    : undefined;
  const coreUrl = /coreUpdateManifestUrl\s*=\s*"([^"]+)"/.exec(cap)?.[1];
  const capUrl = /updateManifestUrl\s*=\s*"([^"]+)"/.exec(cap)?.[1];
  const fields = Array.isArray(host?.buildConfigFields) ? host.buildConfigFields : [];
  const hostField = fields.find(
    (entry): entry is Record<string, unknown> =>
      typeof entry === "object" && entry !== null && (entry as Record<string, unknown>).name === "ALPHA_UPDATE_MANIFEST_URL",
  );
  const hostUrl = typeof hostField?.value === "string" ? hostField.value : undefined;
  const keepsEarlier = spec.includes('"eliza-research/alpha"') && spec.includes('"eliza-research/alphaphone"');
  const issues: string[] = [];
  if (repo !== "AlphaPhone/alpha") issues.push(`spec channelRepository is ${String(repo)}, expected AlphaPhone/alpha`);
  if (repoId !== 1396333361) issues.push(`spec channelRepositoryId is ${String(repoId)}, expected 1396333361`);
  if (!keepsEarlier) issues.push("spec earlierRepositories must keep eliza-research/alpha and eliza-research/alphaphone");
  if (coreUrl !== coreManifestUrl || coreUrl === expectedUrl) issues.push("Core must pin its own public manifest");
  if (expectedUrl === undefined || capUrl !== expectedUrl) issues.push(`capacitor.config.ts updateManifestUrl (${String(capUrl)}) differs from spec (${String(expectedUrl)})`);
  if (expectedUrl === undefined || hostUrl !== expectedUrl) issues.push(`android/host.json ALPHA_UPDATE_MANIFEST_URL (${String(hostUrl)}) differs from spec (${String(expectedUrl)})`);
  if (issues.length > 0) {
    return { id: "launcher-channel-url", status: "fail", summary: "Launcher channel URLs or aliases disagree", detail: issues.join("; ") };
  }
  return { id: "launcher-channel-url", status: "pass", summary: `Launcher channel aligned on ${expectedUrl}` };
}

function checkOsChannel(rootDir: string): DoctorCheck {
  const osSpec = readText(path.join(rootDir, "spec/release/os.md")) ?? "";
  const enrollment = readJson(path.join(rootDir, "apps/app/aosp/pilot-system-update-enrollment.json"));
  const specManifest = /manifest:\s*"([^"]+)"/.exec(osSpec)?.[1];
  const specCert = /certificate:\s*"([0-9a-f]{64})"/.exec(osSpec)?.[1];
  const enrollManifest = typeof enrollment?.manifestUrl === "string" ? enrollment.manifestUrl : undefined;
  const enrollCert = typeof enrollment?.otaCertificateSha256 === "string" ? enrollment.otaCertificateSha256 : undefined;
  const expected = "https://github.com/AlphaPhone/alpha/releases/download/os-pilot/alpha-os-update.json";
  const issues: string[] = [];
  if (specManifest !== stableOsManifest) issues.push(`spec/release/os.md pinned manifest is ${String(specManifest)}`);
  if (enrollManifest !== expected) issues.push(`pilot-system-update-enrollment.json manifestUrl is ${String(enrollManifest)}`);
  if (!specCert || specCert !== enrollCert) issues.push("OS OTA certificate digest disagrees between spec/release/os.md and pilot-system-update-enrollment.json");
  if (issues.length > 0) {
    return { id: "os-channel-url", status: "fail", summary: "AOSP OS channel enrollment disagrees with spec", detail: issues.join("; ") };
  }
  return { id: "os-channel-url", status: "pass", summary: `Production OS enrollment uses ${stableOsManifest}, and the existing pilot uses ${expected}` };
}

function checkProducerScript(rootDir: string): DoctorCheck {
  const producer = readText(path.join(rootDir, "scripts/ci/app_update_producer.py")) ?? "";
  const issues: string[] = [];
  if (!producer.includes("REPOSITORY_ID = 1396333361")) issues.push("missing REPOSITORY_ID = 1396333361");
  if (!producer.includes('"alphaphone/alpha"')) issues.push("does not admit alphaphone/alpha");
  if (!producer.includes('"eliza-research/alpha"')) issues.push("does not retain eliza-research/alpha compatibility");
  if (producer.includes('["full_name"].lower() == REPOSITORY')) issues.push("still compares full_name strictly against single REPOSITORY string");
  if (issues.length > 0) {
    return { id: "producer-repo-id", status: "fail", summary: "app_update_producer.py repository check needs update", detail: issues.join("; ") };
  }
  return { id: "producer-repo-id", status: "pass", summary: "app_update_producer.py binds repo ID 1396333361 and admits AlphaPhone/alpha + earlier names" };
}

function checkReleaseSigner(rootDir: string): DoctorCheck {
  const signer = readJson(path.join(rootDir, "apps/app/aosp/signing/release-signer.json"));
  const custody = readJson(path.join(rootDir, "apps/app/aosp/signing/os-custody-expected.json"));
  const issues: string[] = [];
  if (!signer || !custody) {
    return { id: "release-signer-record", status: "fail", summary: "Release signer or custody record is missing" };
  }
  if ("apkSigningRotation" in signer) issues.push("retired apkSigningRotation field present in release-signer.json");
  if (signer.signerSha256 !== custody.appSignerSha256) issues.push("release-signer.json signerSha256 differs from os-custody-expected.json appSignerSha256");
  if (issues.length > 0) {
    return { id: "release-signer-record", status: "fail", summary: "Release signer record check failed", detail: issues.join("; ") };
  }
  return { id: "release-signer-record", status: "pass", summary: "Single enrolled app signer matches custody record with no key rotation" };
}

function checkReleaseWorkflows(rootDir: string): readonly DoctorCheck[] {
  const launcher = readText(path.join(rootDir, ".github/workflows/release.yml")) ?? "";
  const launcherIssues: string[] = [];
  if (!launcher.includes("inputs.operation == 'deliver'") || !launcher.includes("inputs.operation == 'publish'")) {
    launcherIssues.push("missing split deliver/publish dispatch operations");
  }
  if (!launcher.includes("android verify --release-only")) launcherIssues.push("missing --release-only on pnpm android verify");
  if (!launcher.includes("github.repository_id == '1396333361'")) launcherIssues.push("missing repository_id guard on protected jobs");
  for (const job of ["publish", "reconcile"]) {
    const body = new RegExp(`^  ${job}:\\s*\\n((?: {4}[^\\n]*\\n|\\n)*)`, "m").exec(launcher)?.[1];
    if (!body?.match(/^ +pnpm -s release record --run /m)) launcherIssues.push(`missing the final release health check and record in ${job}`);
  }
  if (!launcher.includes("setup-java") || !launcher.includes("setup-android")) launcherIssues.push("missing JDK/Android SDK setup");
  const launcherCheck: DoctorCheck = launcherIssues.length > 0
    ? { id: "release-workflow", status: "fail", summary: "release.yml has missing release-safety steps", detail: launcherIssues.join("; ") }
    : { id: "release-workflow", status: "pass", summary: "release.yml splits deliver and publish with SDK, Eliza, --release-only verification and a final channel health check when recording" };

  const osPublish = readText(path.join(rootDir, ".github/workflows/release-os-ota-publish.yml"));
  const osIssues: string[] = [];
  if (osPublish === undefined) {
    osIssues.push("workflow file missing");
  } else {
    if (!osPublish.includes("github.repository_id == '1396333361'")) osIssues.push("missing repository_id guard");
    if (!osPublish.includes("release os-manifest")) osIssues.push("missing release os-manifest");
    if (!osPublish.includes("release os-publish")) osIssues.push("missing release os-publish");
    if (!osPublish.includes("release os-status")) osIssues.push("missing release os-status");
  }
  const osCheck: DoctorCheck = osIssues.length > 0
    ? { id: "os-publish-workflow", status: "fail", summary: "release-os-ota-publish.yml is incomplete", detail: osIssues.join("; ") }
    : { id: "os-publish-workflow", status: "pass", summary: "release-os-ota-publish.yml runs os-manifest, os-publish and os-status under repo ID guard" };

  return [launcherCheck, osCheck];
}

function checkUpstreamInstallSelfUpdates(rootDir: string): DoctorCheck {
  const lock = readJson(path.join(rootDir, "eliza.lock.json"));
  const commit = typeof lock?.commit === "string" ? lock.commit.slice(0, 12) : "unknown";
  const staging = readText(path.join(rootDir, ".eliza/spec/os/image/staging.md"));
  const overlay = readText(path.join(rootDir, ".eliza/packages/os/aosp/stage-launcher-overlay.ts"));
  if (staging === undefined || overlay === undefined) {
    return { id: "upstream-install-self-updates", status: "warn", summary: `.eliza checkout absent (pin ${commit}); run pnpm eliza to verify INSTALL_SELF_UPDATES` };
  }
  const admittedInSpec = staging.includes("android.permission.INSTALL_SELF_UPDATES");
  const admittedInOverlay = overlay.includes("android.permission.INSTALL_SELF_UPDATES");
  if (!admittedInSpec || !admittedInOverlay) {
    return {
      id: "upstream-install-self-updates",
      status: "warn",
      summary: `Pinned .eliza (${commit}) does not yet admit INSTALL_SELF_UPDATES in AOSP staging`,
      detail: `staging.md=${String(admittedInSpec)}, stage-launcher-overlay.ts=${String(admittedInOverlay)}; merge upstream PR and advance eliza.lock.json`,
    };
  }
  return { id: "upstream-install-self-updates", status: "pass", summary: `Pinned .eliza (${commit}) admits INSTALL_SELF_UPDATES in AOSP staging` };
}

function checkOsRecoveryDrills(rootDir: string): DoctorCheck {
  const channel = readJson(path.join(rootDir, "apps/app/aosp/pixel10a-ota-channel.json"));
  if (!channel) {
    return { id: "os-recovery-drills", status: "fail", summary: "apps/app/aosp/pixel10a-ota-channel.json is missing" };
  }
  const drills = typeof channel.drills === "object" && channel.drills !== null ? (channel.drills as Record<string, unknown>) : {};
  const pending = Object.entries(drills).filter(([, state]) => state !== "passed").map(([name, state]) => `${name}=${String(state)}`);
  if (pending.length > 0) {
    return {
      id: "os-recovery-drills",
      status: "warn",
      summary: "Pixel 10a OS recovery drills not yet complete (updater remains safely disabled)",
      detail: pending.join(", "),
    };
  }
  return { id: "os-recovery-drills", status: "pass", summary: "All four Pixel 10a physical recovery drills passed" };
}

/** Audits monorepo OTA configuration, release workflows, signer alignment, and upstream AOSP staging readiness. */
export function runOtaDoctor(rootDir: string): DoctorReport {
  const checks: readonly DoctorCheck[] = [
    checkLauncherChannel(rootDir),
    checkOsChannel(rootDir),
    checkProducerScript(rootDir),
    checkReleaseSigner(rootDir),
    ...checkReleaseWorkflows(rootDir),
    checkUpstreamInstallSelfUpdates(rootDir),
    checkOsRecoveryDrills(rootDir),
  ];
  const passed = checks.filter((check) => check.status === "pass").length;
  const warnings = checks.filter((check) => check.status === "warn").length;
  const failed = checks.filter((check) => check.status === "fail").length;
  return { ok: failed === 0, passed, warnings, failed, checks };
}
