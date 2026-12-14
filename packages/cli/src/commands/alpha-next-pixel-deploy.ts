import { execFileSync } from "node:child_process";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import type { CliContext } from "../runner.ts";
import { PIXEL_NATIVE_SUITE_ENTRIES } from "./pixel-native-suite.ts";
import { buildEmulatorPlan, type ControlTelemetryInspection } from "./alpha-next-emulator.ts";

/** Result of one live execution stage during `pixel-deploy --execute`. */
export interface PixelDeployStageResult {
  readonly stage: string;
  readonly status: "passed" | "failed" | "skipped";
  readonly detail: string;
}

/** CLI flags for `pnpm cli alpha-next pixel-deploy`. */
export interface PixelDeployFlags {
  readonly serial: string | undefined;
  readonly apkDir: string | undefined;
  readonly modelsDir: string | undefined;
  readonly out: string | undefined;
  readonly dryRun: boolean;
  readonly execute: boolean;
}

/** Parsed summary of an installed AlphaCore package on a Pixel device. */
export interface InstalledCoreSummary {
  readonly installed: boolean;
  readonly versionCode: number | null;
  readonly versionName: string | null;
  readonly codePath: string | null;
  readonly isSystemPrivApp: boolean;
  readonly certSha256: string | null;
}

/** Local APK candidates by filename. The thin list includes every APK except the Core candidate. */
export interface LocalSuiteApkSummary {
  readonly coreApkPath: string | null;
  readonly coreVersionCode: number | null;
  readonly coreCertSha256: string | null;
  readonly thinApkPaths: readonly string[];
}

/** One discovered on-device GGUF model artifact mapped from host cache to Pixel storage. */
export interface DiscoveredLocalModel {
  readonly role: "chat" | "mtp" | "vision" | "embedding";
  readonly modelId: string;
  readonly fileName: string;
  readonly localPath: string;
  readonly deviceRelativePath: string;
  readonly devicePath: string;
  readonly sizeBytes: number;
}

/** Parsed verdict of `ai.alphacompute.action.LOCAL_SELF_TEST` from `files/local-self-test-last.json` or logcat. */
export interface LocalSelfTestResult {
  readonly completed: boolean;
  readonly passed: boolean;
  readonly llmOk: boolean;
  readonly voiceOk: boolean;
  readonly agentOk: boolean;
  readonly totalLatencyMs: number | null;
  readonly coldLatencyMs: number | null;
  readonly warmLatencyMs: number | null;
  readonly tokensPerSecond: number | null;
  readonly warmTokensPerSecond: number | null;
  readonly llmText: string | null;
  readonly warmText: string | null;
  readonly embeddingOk: boolean | null;
  readonly embeddingDims: number | null;
  readonly embeddingLatencyMs: number | null;
  readonly voiceTranscript: string | null;
  readonly ttsLatencyMs: number | null;
  readonly asrLatencyMs: number | null;
  readonly vadMaxProb: number | null;
  readonly zeroCloudCredentials: boolean | null;
  readonly streamChunks: number | null;
  readonly replyPreview: string | null;
  readonly agentLatencyMs: number | null;
  readonly summary: string | null;
}

/** On-device reversible backup paths for a preinstalled `/product/priv-app/AlphaPhone` version. */
export interface CoreBackupPaths {
  readonly apkPath: string;
  readonly libDir: string;
}

/** Summary of launching and verifying all standalone thin Alpha APKs on a Pixel device. */
export interface ThinAppSuiteCheck {
  readonly passed: boolean;
  readonly total: number;
  readonly distinctUids: number;
  readonly crashes: number;
  readonly ipcOk: number;
  readonly failures: readonly string[];
}

/** Read-only hardware and software state of a connected Pixel 10a (`stallion`). */
export interface PixelDeviceInspection {
  readonly serial: string;
  readonly connected: boolean;
  readonly deviceCodename: string | null;
  readonly displayId: string | null;
  readonly buildType: string | null;
  readonly isDebuggable: boolean;
  readonly isUserdebug: boolean;
  readonly bootloaderUnlocked: boolean;
  readonly verityMode: string | null;
  readonly installedCore: InstalledCoreSummary;
  /** Dry-run observations of package names only. Null lists mean the owner installation could not be checked. */
  readonly nativePackages?: {
    readonly userId: 0;
    readonly expectedCount: number;
    readonly installed: readonly string[] | null;
    readonly missing: readonly string[] | null;
  };
}

/** Compatibility analysis between installed Pixel 10a `AlphaPhone` and local Alpha NEXT APKs. */
export interface PixelCompatibilityReport {
  readonly directAdbInstallPossible: boolean;
  readonly overlayfsRemountAvailable: boolean;
  readonly certMismatch: boolean;
  readonly versionDowngrade: boolean;
  readonly systemPrivAppBlock: boolean;
  readonly minRequiredVersionCode: number | null;
  readonly modelsReady: boolean;
  readonly warnings: readonly string[];
}

/** Structured report returned by `pnpm cli alpha-next pixel-deploy`. */
export interface PixelDeployReport {
  readonly subcommand: "pixel-deploy";
  readonly mode: "dry-run" | "execute";
  readonly executed: boolean;
  readonly modelsDir: string;
  readonly screenshotDir: string;
  readonly device: PixelDeviceInspection;
  readonly localApks: LocalSuiteApkSummary;
  readonly discoveredModels: readonly DiscoveredLocalModel[];
  readonly compatibility: PixelCompatibilityReport;
  readonly steps: readonly string[];
  readonly stages?: readonly PixelDeployStageResult[];
  readonly selfTest?: LocalSelfTestResult | null;
  readonly thinAppsCheck?: ThinAppSuiteCheck | null;
  readonly controlCheck?: ControlTelemetryInspection | null;
  readonly screenshots?: readonly string[];
  readonly backupPath?: string;
}

/** Canonical AlphaCore Android package name. */
export const CORE_PACKAGE = "ai.alphacompute.alphaphone";
/** Android package identifier of the Alpha OS updater. */
export const SYSTEM_UPDATER_PACKAGE = "ai.eliza.systemupdater";
export const PIXEL_UPDATE_ENGINE_STATUS = "timeout 5 update_engine_client --follow 2>&1 | grep -m 1 -F 'onStatusUpdate(' || true";
export const PIXEL_UPDATE_ENGINE_IDLE = "onStatusUpdate(UPDATE_STATUS_IDLE (0),";
/** Default curated local LLM model identifier. */
export const DEFAULT_LOCAL_MODEL_ID = "gemma-4-e2b-it-q4";
/** Default curated local embedding model identifier. */
export const DEFAULT_EMBEDDING_MODEL_ID = "bge-small-en-v1.5";
/** Canonical on-device root for `AlphaLocalModelManager` (`getNoBackupFilesDir()/local-models`). */
export const LOCAL_MODELS_DEVICE_ROOT = `/data/user/0/${CORE_PACKAGE}/no_backup/local-models`;
/** Canonical on-device self-test JSON output written by `AlphaLocalSelfTestReceiver`. */
export const SELF_TEST_REPORT_DEVICE_PATH = `/data/user/0/${CORE_PACKAGE}/files/local-self-test-last.json`;
/** Canonical on-device cloud credential directory temporarily backed up during zero-cloud verification. */
export const CORE_AUTH_DEVICE_DIR = `/data/user/0/${CORE_PACKAGE}/files/auth`;
/** On-device temporary backup path for `files/auth` during zero-cloud Stage C verification. */
export const CORE_AUTH_BACKUP_DIR = "/data/local/tmp/AlphaPhone.auth.bak";
/** Explicit broadcast component for `AlphaLocalSelfTestReceiver`. */
export const SELF_TEST_RECEIVER_COMPONENT = `${CORE_PACKAGE}/.AlphaLocalSelfTestReceiver`;
/** Explicit Android accessibility service component for `AlphaAccessibilityService`. */
export const ACCESSIBILITY_SERVICE_COMPONENT = `${CORE_PACKAGE}/ai.alphacompute.control.AlphaAccessibilityService`;
/** Explicit Android voice interaction service component for `AlphaVoiceInteractionService`. */
export const VOICE_INTERACTION_SERVICE_COMPONENT = `${CORE_PACKAGE}/${CORE_PACKAGE}.overlay.AlphaVoiceInteractionService`;

/** Compute deterministic reversible backup paths under `/data/local/tmp/` for an installed `AlphaPhone` versionCode. */
export function resolveBackupPaths(installedVersionCode: number | null): CoreBackupPaths {
  const tag = installedVersionCode !== null && Number.isFinite(installedVersionCode) && installedVersionCode > 0
    ? `v${String(Math.trunc(installedVersionCode))}`
    : "v0";
  return {
    apkPath: `/data/local/tmp/AlphaPhone.${tag}.bak.apk`,
    libDir: `/data/local/tmp/AlphaPhone.${tag}.bak.lib`,
  };
}

const DEFAULT_PIXEL_SERIAL = "67091JEA313850";
const DEFAULT_MODELS_DIR = "/home/shaw/.cache/alpha/models";
const DEFAULT_SCREENSHOT_DIR = "/home/shaw/.gemini/antigravity-cli/brain/240cfcd2-998f-4931-9d15-b9f86c648ec5/pixel10a";

function normalizeSha256(raw: string | null): string | null {
  if (!raw) return null;
  const cleaned = raw.replaceAll(":", "").trim().toLowerCase();
  return /^[0-9a-f]{64}$/.test(cleaned) ? cleaned : null;
}

/** Parse versionCode, codePath, system/priv-app status, and SHA-256 cert from `dumpsys package`. */
export function parsePixelPackageSummary(dumpOutput: string): InstalledCoreSummary {
  if (!dumpOutput.includes(`Package [${CORE_PACKAGE}]`) && !dumpOutput.includes("versionCode=")) {
    return {
      installed: false,
      versionCode: null,
      versionName: null,
      codePath: null,
      isSystemPrivApp: false,
      certSha256: null,
    };
  }
  const versionMatch = /versionCode=(\d+)/.exec(dumpOutput);
  const versionNameMatch = /versionName=([^\s]+)/.exec(dumpOutput);
  const codePathMatch = /codePath=([^\s]+)/.exec(dumpOutput);
  const sigMatch = /Signatures:\s*\[([0-9A-Fa-f:]{95})\]/.exec(dumpOutput);
  const codePath = codePathMatch?.[1] ?? null;
  const isSystemPrivApp = Boolean(
    (codePath && (codePath.includes("/priv-app/") || codePath.startsWith("/product/") || codePath.startsWith("/system")))
    || dumpOutput.includes("PRIVILEGED"),
  );
  return {
    installed: true,
    versionCode: versionMatch?.[1] ? Number(versionMatch[1]) : null,
    versionName: versionNameMatch?.[1] ?? null,
    codePath,
    isSystemPrivApp,
    certSha256: normalizeSha256(sigMatch?.[1] ?? null),
  };
}

/** Discover downloaded GGUF models in `modelsDir` and map them to `AlphaLocalModelManager` paths. */
export function discoverLocalModels(modelsDir: string): readonly DiscoveredLocalModel[] {
  if (!fs.existsSync(modelsDir)) return [];
  const entries = fs.readdirSync(modelsDir).filter((name) => name.endsWith(".gguf")).sort();
  const discovered: DiscoveredLocalModel[] = [];

  for (const fileName of entries) {
    const localPath = path.join(modelsDir, fileName);
    const stat = fs.statSync(localPath);
    if (!stat.isFile() || stat.size <= 0) continue;

    let role: DiscoveredLocalModel["role"] | null = null;
    let modelId: string | null = null;
    let deviceRelativePath: string | null = null;

    if (/^gemma-4-E2B-it-.*\.gguf$/i.test(fileName)) {
      role = "chat";
      modelId = DEFAULT_LOCAL_MODEL_ID;
      deviceRelativePath = `${DEFAULT_LOCAL_MODEL_ID}/text/${fileName}`;
    } else if (/^mtp-gemma-4-E2B-it-.*\.gguf$/i.test(fileName)) {
      role = "mtp";
      modelId = DEFAULT_LOCAL_MODEL_ID;
      deviceRelativePath = `${DEFAULT_LOCAL_MODEL_ID}/mtp/${fileName}`;
    } else if (/^mmproj-gemma-4-E2B-it-.*\.gguf$/i.test(fileName)) {
      role = "vision";
      modelId = DEFAULT_LOCAL_MODEL_ID;
      deviceRelativePath = `${DEFAULT_LOCAL_MODEL_ID}/vision/${fileName}`;
    } else if (/^bge-small-en-v1\.5.*\.gguf$/i.test(fileName)) {
      role = "embedding";
      modelId = DEFAULT_EMBEDDING_MODEL_ID;
      deviceRelativePath = `${DEFAULT_EMBEDDING_MODEL_ID}/text/${fileName}`;
    }

    if (role && modelId && deviceRelativePath) {
      discovered.push({
        role,
        modelId,
        fileName,
        localPath,
        deviceRelativePath,
        devicePath: `${LOCAL_MODELS_DEVICE_ROOT}/${deviceRelativePath}`,
        sizeBytes: stat.size,
      });
    }
  }
  return discovered;
}

/** Render `AlphaLocalModelManager` `state.json` naming the staged Gemma 4 model ready, leaving where the AI runs to the owner and their sign-in. */
export function renderLocalModelStateJson(activeModelId = DEFAULT_LOCAL_MODEL_ID): string {
  return `${JSON.stringify({
    activeModelId,
    activeStatus: "ready",
  }, null, 2)}\n`;
}

/** Render `installed-models.json` documenting every GGUF staged on-device with byte lengths. */
export function renderInstalledModelsManifest(models: readonly DiscoveredLocalModel[]): string {
  return `${JSON.stringify({
    schemaVersion: 1,
    mode: "local",
    activeModelId: DEFAULT_LOCAL_MODEL_ID,
    models: models.map((item) => ({
      role: item.role,
      modelId: item.modelId,
      fileName: item.fileName,
      relativePath: item.deviceRelativePath,
      sizeBytes: item.sizeBytes,
      sha256: item.sizeBytes <= 1024 * 1024 && fs.existsSync(item.localPath)
        ? crypto.createHash("sha256").update(fs.readFileSync(item.localPath)).digest("hex")
        : null,
    })),
  }, null, 2)}\n`;
}

function parseSelfTestObject(parsed: Record<string, unknown>): LocalSelfTestResult | null {
  const stage = typeof parsed.stage === "string" ? parsed.stage : null;
  const hasSummaryFields = stage === "summary"
    || (typeof parsed.llmOk === "boolean" && typeof parsed.voiceOk === "boolean");
  if (!hasSummaryFields && typeof parsed.ok !== "boolean" && typeof parsed.passed !== "boolean") {
    return null;
  }
  if (stage !== null && stage !== "summary") {
    return null;
  }
  const asObj = (val: unknown): Record<string, unknown> | null => (
    typeof val === "object" && val !== null ? (val as Record<string, unknown>) : null
  );
  const llmObj = asObj(parsed.llm);
  const embedObj = asObj(llmObj?.embedding ?? parsed.embedding);
  const voiceObj = asObj(parsed.voice);
  const agentObj = asObj(parsed.agent);
  const llmOk = parsed.llmOk === true || llmObj?.ok === true;
  const voiceOk = parsed.voiceOk === true || voiceObj?.ok === true;
  const agentOk = parsed.agentOk === true || agentObj?.ok === true;
  const explicitOk = parsed.ok === true || parsed.passed === true;
  const passed = explicitOk || (llmOk && voiceOk && agentOk);
  const numOrNull = (val: unknown): number | null => (typeof val === "number" && Number.isFinite(val) ? val : null);
  const strOrNull = (val: unknown): string | null => (typeof val === "string" && val.length > 0 ? val : null);
  const boolOrNull = (val: unknown): boolean | null => (typeof val === "boolean" ? val : null);
  const coldLatencyMs = numOrNull(llmObj?.coldLatencyMs) ?? numOrNull(llmObj?.latencyMs);
  const warmLatencyMs = numOrNull(llmObj?.warmLatencyMs);
  const warmTokensPerSecond = numOrNull(llmObj?.warmTokensPerSecond);
  const tokensPerSecond = warmTokensPerSecond ?? numOrNull(llmObj?.tokensPerSecond);
  const llmText = strOrNull(llmObj?.text) ?? strOrNull(llmObj?.coldText);
  const warmText = strOrNull(llmObj?.warmText);
  const embeddingOk = boolOrNull(llmObj?.embeddingOk) ?? boolOrNull(embedObj?.ok);
  const embeddingDims = numOrNull(llmObj?.embeddingDims) ?? numOrNull(embedObj?.dimensions);
  const embeddingLatencyMs = numOrNull(llmObj?.embeddingLatencyMs) ?? numOrNull(embedObj?.latencyMs);
  const voiceTranscript = strOrNull(voiceObj?.transcript);
  const ttsLatencyMs = numOrNull(voiceObj?.ttsLatencyMs);
  const asrLatencyMs = numOrNull(voiceObj?.asrLatencyMs);
  const vadMaxProb = numOrNull(voiceObj?.vadMaxProb);
  const zeroCloudCredentials = boolOrNull(agentObj?.zeroCloudCredentials);
  const streamChunks = numOrNull(agentObj?.streamChunks);
  const replyPreview = strOrNull(agentObj?.replyPreview);
  const agentLatencyMs = numOrNull(agentObj?.latencyMs);
  const totalLatencyMs = numOrNull(parsed.totalLatencyMs);
  const computedSummary = formatSelfTestSummary({
    tokensPerSecond,
    warmLatencyMs,
    embeddingOk,
    embeddingDims,
    voiceTranscript,
    zeroCloudCredentials,
    streamChunks,
  });
  const summary = strOrNull(parsed.summary) ?? (computedSummary.length > 0 ? computedSummary : null);
  return {
    completed: true,
    passed,
    llmOk,
    voiceOk,
    agentOk,
    totalLatencyMs,
    coldLatencyMs,
    warmLatencyMs,
    tokensPerSecond,
    warmTokensPerSecond,
    llmText,
    warmText,
    embeddingOk,
    embeddingDims,
    embeddingLatencyMs,
    voiceTranscript,
    ttsLatencyMs,
    asrLatencyMs,
    vadMaxProb,
    zeroCloudCredentials,
    streamChunks,
    replyPreview,
    agentLatencyMs,
    summary,
  };
}

function formatSelfTestSummary(metrics: {
  readonly tokensPerSecond: number | null;
  readonly warmLatencyMs: number | null;
  readonly embeddingOk: boolean | null;
  readonly embeddingDims: number | null;
  readonly voiceTranscript: string | null;
  readonly zeroCloudCredentials: boolean | null;
  readonly streamChunks: number | null;
}): string {
  return [
    metrics.tokensPerSecond !== null ? `tok/s=${String(metrics.tokensPerSecond)}` : null,
    metrics.warmLatencyMs !== null ? `warmMs=${String(metrics.warmLatencyMs)}` : null,
    metrics.embeddingOk !== null
      ? `bge=${String(metrics.embeddingOk)}${metrics.embeddingDims !== null ? `(${String(metrics.embeddingDims)}d)` : ""}`
      : null,
    metrics.voiceTranscript ? `asr="${metrics.voiceTranscript}"` : null,
    metrics.zeroCloudCredentials !== null ? `zeroCloud=${String(metrics.zeroCloudCredentials)}` : null,
    metrics.streamChunks !== null ? `streamChunks=${String(metrics.streamChunks)}` : null,
  ].filter(Boolean).join(" ");
}

/** Merge independent `voice`, `llm`, and `agent` self-test verdicts into one authoritative combined result. */
export function mergeLocalSelfTestStages(stages: {
  readonly voice: LocalSelfTestResult;
  readonly llm: LocalSelfTestResult;
  readonly agent: LocalSelfTestResult;
}): LocalSelfTestResult {
  const { voice, llm, agent } = stages;
  const completed = voice.completed && llm.completed && agent.completed;
  const voiceOk = voice.completed && voice.voiceOk;
  const llmOk = llm.completed && llm.llmOk;
  const agentOk = agent.completed && agent.agentOk;
  const latencies = [voice.totalLatencyMs, llm.totalLatencyMs, agent.totalLatencyMs]
    .filter((value): value is number => value !== null);
  const totalLatencyMs = latencies.length > 0 ? latencies.reduce((acc, value) => acc + value, 0) : null;
  const tokensPerSecond = llm.warmTokensPerSecond ?? llm.tokensPerSecond;
  const summary = formatSelfTestSummary({
    tokensPerSecond,
    warmLatencyMs: llm.warmLatencyMs,
    embeddingOk: llm.embeddingOk,
    embeddingDims: llm.embeddingDims,
    voiceTranscript: voice.voiceTranscript,
    zeroCloudCredentials: agent.zeroCloudCredentials,
    streamChunks: agent.streamChunks,
  });
  return {
    completed,
    passed: completed && voiceOk && llmOk && agentOk,
    llmOk,
    voiceOk,
    agentOk,
    totalLatencyMs,
    coldLatencyMs: llm.coldLatencyMs,
    warmLatencyMs: llm.warmLatencyMs,
    tokensPerSecond,
    warmTokensPerSecond: llm.warmTokensPerSecond,
    llmText: llm.llmText,
    warmText: llm.warmText,
    embeddingOk: llm.embeddingOk,
    embeddingDims: llm.embeddingDims,
    embeddingLatencyMs: llm.embeddingLatencyMs,
    voiceTranscript: voice.voiceTranscript,
    ttsLatencyMs: voice.ttsLatencyMs,
    asrLatencyMs: voice.asrLatencyMs,
    vadMaxProb: voice.vadMaxProb,
    zeroCloudCredentials: agent.zeroCloudCredentials,
    streamChunks: agent.streamChunks,
    replyPreview: agent.replyPreview,
    agentLatencyMs: agent.agentLatencyMs,
    summary: summary.length > 0 ? summary : null,
  };
}

/** Parse structured `AlphaLocalSelfTestReceiver` JSON report file or logcat output into a verdict. */
export function inspectLocalSelfTestLog(rawOutput: string): LocalSelfTestResult {
  const trimmed = rawOutput.trim();
  if (trimmed.startsWith("{")) {
    try {
      const parsed = JSON.parse(trimmed) as Record<string, unknown>;
      const verdict = parseSelfTestObject(parsed);
      if (verdict) return verdict;
    } catch {
      return parseSelfTestLines(rawOutput);
    }
  }
  return parseSelfTestLines(rawOutput);
}

function emptySelfTestResult(): LocalSelfTestResult {
  return {
    completed: false,
    passed: false,
    llmOk: false,
    voiceOk: false,
    agentOk: false,
    totalLatencyMs: null,
    coldLatencyMs: null,
    warmLatencyMs: null,
    tokensPerSecond: null,
    warmTokensPerSecond: null,
    llmText: null,
    warmText: null,
    embeddingOk: null,
    embeddingDims: null,
    embeddingLatencyMs: null,
    voiceTranscript: null,
    ttsLatencyMs: null,
    asrLatencyMs: null,
    vadMaxProb: null,
    zeroCloudCredentials: null,
    streamChunks: null,
    replyPreview: null,
    agentLatencyMs: null,
    summary: null,
  };
}

function parseSelfTestLines(rawOutput: string): LocalSelfTestResult {
  const lines = rawOutput.split(/\r?\n/).reverse();
  for (const line of lines) {
    const jsonStart = line.indexOf("{");
    if (jsonStart < 0) continue;
    try {
      const parsed = JSON.parse(line.slice(jsonStart)) as Record<string, unknown>;
      const verdict = parseSelfTestObject(parsed);
      if (verdict) return verdict;
    } catch {
      continue;
    }
  }
  return emptySelfTestResult();
}

/** Evaluate whether local Alpha NEXT APKs & models can deploy onto the target Pixel 10a. */
export function evaluatePixelCompatibility(
  device: PixelDeviceInspection,
  localApks: LocalSuiteApkSummary,
  discoveredModels: readonly DiscoveredLocalModel[] = [],
): PixelCompatibilityReport {
  const warnings: string[] = [];
  const installed = device.installedCore;
  const certMismatch = Boolean(
    installed.certSha256 && localApks.coreCertSha256 && installed.certSha256 !== localApks.coreCertSha256,
  );
  const versionDowngrade = Boolean(
    installed.versionCode !== null
    && localApks.coreVersionCode !== null
    && (localApks.coreVersionCode < installed.versionCode
      || (localApks.coreVersionCode === installed.versionCode && certMismatch)),
  );
  const systemPrivAppBlock = installed.installed && installed.isSystemPrivApp && certMismatch;
  const minRequiredVersionCode = installed.versionCode !== null ? installed.versionCode + 1 : null;
  const hasChatModel = discoveredModels.some((item) => item.role === "chat");

  if (!device.connected) {
    warnings.push(device.nativePackages
      ? "No verified Pixel owner connection. Showing a static deployment plan."
      : `Pixel device ${device.serial} is not connected over ADB; showing static deployment plan.`);
  }
  if (certMismatch) {
    warnings.push(
      `Signing cert mismatch: installed ${CORE_PACKAGE} uses ${installed.certSha256?.slice(0, 12) ?? "unknown"} while local APK uses ${localApks.coreCertSha256?.slice(0, 12) ?? "unknown"} (requires userdebug overlayfs swap or shared keystore).`,
    );
  }
  if (versionDowngrade && installed.versionCode !== null && localApks.coreVersionCode !== null) {
    warnings.push(
      `Version downgrade blocked: local AlphaCore versionCode (${String(localApks.coreVersionCode)}) <= installed versionCode (${String(installed.versionCode)}). Rebuild with versionCode >= ${String(installed.versionCode + 1)}.`,
    );
  }
  if (systemPrivAppBlock) {
    const backup = resolveBackupPaths(installed.versionCode);
    warnings.push(
      `Preinstalled privileged system package at ${installed.codePath ?? "/product/priv-app/AlphaPhone"} requires userdebug overlayfs remount (backed up first to ${backup.apkPath}).`,
    );
  }
  if (localApks.thinApkPaths.length < 18) {
    warnings.push(device.nativePackages
      ? `Found ${String(localApks.thinApkPaths.length)} local APK candidates for the legacy 18-app deployment. Check their package identities before deploying.`
      : `Only ${String(localApks.thinApkPaths.length)}/18 thin APKs discovered locally; build the full 18-app suite before deploying.`);
  }
  if (!hasChatModel) {
    warnings.push("Primary Gemma 4 E2B GGUF not found in --models-dir; download models before offline --execute.");
  }

  const directAdbInstallPossible = !certMismatch && !versionDowngrade && localApks.coreApkPath !== null;
  const overlayfsRemountAvailable = device.isUserdebug && device.isDebuggable && device.bootloaderUnlocked;

  return {
    directAdbInstallPossible,
    overlayfsRemountAvailable,
    certMismatch,
    versionDowngrade,
    systemPrivAppBlock,
    minRequiredVersionCode,
    modelsReady: hasChatModel,
    warnings,
  };
}

/** Build the ordered, explicit command sequence to deploy all-local Alpha NEXT onto Pixel 10a. */
export function buildPixelDeploySteps(
  serial: string,
  localApks: LocalSuiteApkSummary,
  compatibility: PixelCompatibilityReport,
  discoveredModels: readonly DiscoveredLocalModel[] = [],
  screenshotDir = DEFAULT_SCREENSHOT_DIR,
): readonly string[] {
  const adb = `adb -s ${serial}`;
  const coreApk = localApks.coreApkPath ?? "apps/app/artifacts/launcher-debug.apk";
  const installedVc = compatibility.minRequiredVersionCode !== null ? compatibility.minRequiredVersionCode - 1 : null;
  const minVc = compatibility.minRequiredVersionCode ?? 710;
  const backup = resolveBackupPaths(installedVc);
  const steps: string[] = [];

  if (compatibility.versionDowngrade) {
    steps.push(`# Bump AlphaCore & thin suite versionCode >= ${String(minVc)} and rebuild signed with one shared keystore`);
  }
  steps.push(
    `${adb} shell "test -f ${backup.apkPath} || cp /product/priv-app/AlphaPhone/AlphaPhone.apk ${backup.apkPath}"`,
  );

  if (compatibility.systemPrivAppBlock || compatibility.certMismatch) {
    steps.push(
      `${adb} root`,
      `${adb} shell "${PIXEL_UPDATE_ENGINE_STATUS}" | grep -Fq '${PIXEL_UPDATE_ENGINE_IDLE}' || exit 1`,
      `${adb} disable-verity`,
      `${adb} reboot`,
      `${adb} wait-for-device`,
      `${adb} root`,
      `${adb} remount`,
      `${adb} push ${coreApk} /product/priv-app/AlphaPhone/AlphaPhone.apk`,
      `${adb} shell chmod 0644 /product/priv-app/AlphaPhone/AlphaPhone.apk`,
      `${adb} shell restorecon -RF /product/priv-app/AlphaPhone`,
      `${adb} reboot`,
      `${adb} wait-for-device`,
    );
  } else {
    steps.push(`${adb} install -r -g ${coreApk}`);
  }

  for (const thinApk of localApks.thinApkPaths) {
    steps.push(`${adb} install -r -g ${thinApk}`);
  }

  for (const model of discoveredModels) {
    steps.push(`${adb} push ${model.localPath} ${model.devicePath}`);
  }

  steps.push(
    `${adb} shell "chown -R <coreUid>:<coreUid> ${LOCAL_MODELS_DEVICE_ROOT} && restorecon -R ${LOCAL_MODELS_DEVICE_ROOT}"`,
    `${adb} shell cmd role set-bypassing-role-qualification true`,
    `${adb} shell cmd role add-role-holder --user 0 android.app.role.HOME ${CORE_PACKAGE}`,
    `${adb} shell cmd role add-role-holder --user 0 android.app.role.ASSISTANT ${CORE_PACKAGE}`,
    `${adb} shell cmd role add-role-holder --user 0 android.app.role.DIALER ${CORE_PACKAGE}`,
    `${adb} shell cmd role add-role-holder --user 0 android.app.role.SMS ${CORE_PACKAGE}`,
    `${adb} shell cmd role add-role-holder --user 0 android.app.role.BROWSER ai.alphacompute.browser`,
    `${adb} shell cmd role set-bypassing-role-qualification false`,
    `${adb} shell settings put secure voice_interaction_service ${CORE_PACKAGE}/${CORE_PACKAGE}.overlay.AlphaVoiceInteractionService`,
    `${adb} shell settings put secure enabled_accessibility_services ${CORE_PACKAGE}/ai.alphacompute.control.AlphaAccessibilityService`,
    `${adb} shell settings put secure accessibility_enabled 1`,
    `${adb} shell "test -d ${CORE_AUTH_DEVICE_DIR} && (test -d ${CORE_AUTH_BACKUP_DIR} || cp -a ${CORE_AUTH_DEVICE_DIR} ${CORE_AUTH_BACKUP_DIR}) && rm -rf ${CORE_AUTH_DEVICE_DIR} || true"`,
    `${adb} shell am broadcast -a ai.alphacompute.action.LOCAL_SELF_TEST -n ${SELF_TEST_RECEIVER_COMPONENT} --es stage voice`,
    `${adb} shell am broadcast -a ai.alphacompute.action.LOCAL_SELF_TEST -n ${SELF_TEST_RECEIVER_COMPONENT} --es stage llm`,
    `${adb} shell am broadcast -a ai.alphacompute.action.LOCAL_SELF_TEST -n ${SELF_TEST_RECEIVER_COMPONENT} --es stage agent`,
    `${adb} shell cat ${SELF_TEST_REPORT_DEVICE_PATH}`,
    `${adb} shell "test -d ${CORE_AUTH_BACKUP_DIR} && cp -a ${CORE_AUTH_BACKUP_DIR} ${CORE_AUTH_DEVICE_DIR} && chown -R <coreUid>:<coreUid> ${CORE_AUTH_DEVICE_DIR} && restorecon -R ${CORE_AUTH_DEVICE_DIR} || true"`,
    `${adb} exec-out screencap -p > ${path.join(screenshotDir, "home.png")}`,
  );

  return steps;
}

function findBuildTool(sdkRoot: string | null, toolName: string): string | null {
  if (!sdkRoot) return null;
  const buildToolsDir = path.join(sdkRoot, "build-tools");
  if (!fs.existsSync(buildToolsDir)) return null;
  const versions = fs.readdirSync(buildToolsDir).sort().reverse();
  for (const version of versions) {
    const candidate = path.join(buildToolsDir, version, toolName);
    if (fs.existsSync(candidate)) return candidate;
  }
  return null;
}

function inspectLocalApks(
  rootDir: string,
  discoveredApks: readonly string[],
  sdkRoot: string | null,
): LocalSuiteApkSummary {
  const coreRel = discoveredApks.find((rel) => /launcher|alphaphone|core/i.test(path.basename(rel))) ?? null;
  const thinRel = discoveredApks.filter((rel) => rel !== coreRel);
  const aapt2 = findBuildTool(sdkRoot, "aapt2");
  const apksigner = findBuildTool(sdkRoot, "apksigner");

  let coreVersionCode: number | null = null;
  let coreCertSha256: string | null = null;
  if (coreRel) {
    const coreAbs = path.join(rootDir, coreRel);
    if (aapt2) {
      try {
        const badging = execFileSync(aapt2, ["dump", "badging", coreAbs], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
        const vcMatch = /versionCode='(\d+)'/.exec(badging);
        coreVersionCode = vcMatch?.[1] ? Number(vcMatch[1]) : null;
      } catch {
        coreVersionCode = null;
      }
    }
    if (apksigner) {
      try {
        const certs = execFileSync(apksigner, ["verify", "--print-certs", coreAbs], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
        const shaMatch = /SHA-256 digest:\s*([0-9a-fA-F]{64})/.exec(certs);
        coreCertSha256 = normalizeSha256(shaMatch?.[1] ?? null);
      } catch {
        coreCertSha256 = null;
      }
    }
  }

  return {
    coreApkPath: coreRel,
    coreVersionCode,
    coreCertSha256,
    thinApkPaths: thinRel,
  };
}

function emptyDeviceInspection(serial: string): PixelDeviceInspection {
  return {
    serial,
    connected: false,
    deviceCodename: null,
    displayId: null,
    buildType: null,
    isDebuggable: false,
    isUserdebug: false,
    bootloaderUnlocked: false,
    verityMode: null,
    installedCore: {
      installed: false,
      versionCode: null,
      versionName: null,
      codePath: null,
      isSystemPrivApp: false,
      certSha256: null,
    },
  };
}

// spec/app/image/index.md, "Story: Stage Alpha into an image"
function nativePackages(packages?: ReadonlySet<string>): NonNullable<PixelDeviceInspection["nativePackages"]> {
  const expected = PIXEL_NATIVE_SUITE_ENTRIES.map((app) => app.applicationId);
  return {
    userId: 0,
    expectedCount: expected.length,
    installed: packages ? expected.filter((id) => packages.has(id)) : null,
    missing: packages ? expected.filter((id) => !packages.has(id)) : null,
  };
}

function inspectPixelDeviceReadOnly(adbPath: string | null, serial: string, dryRun: boolean): PixelDeviceInspection {
  const unavailable = () => ({
    ...emptyDeviceInspection(serial),
    ...(dryRun ? { nativePackages: nativePackages() } : {}),
  });
  if (!adbPath) return unavailable();
  try {
    const devices = execFileSync(adbPath, ["devices"], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] });
    const connected = devices.split(/\r?\n/).some((line) => {
      if (!dryRun) return line.trim().startsWith(`${serial}\tdevice`) || line.trim().startsWith(`${serial} `);
      const [id, state] = line.trim().split(/\s+/);
      return id === serial && state === "device";
    });
    if (!connected) return unavailable();
    const shell = (...args: string[]) => execFileSync(adbPath, ["-s", serial, "shell", ...args], {
      encoding: "utf8",
      maxBuffer: 10 * 1024 * 1024,
      stdio: ["ignore", "pipe", "pipe"],
    }).trim();
    const readProp = (prop: string) => shell("getprop", prop) || null;
    const deviceCodename = readProp("ro.product.device");
    const owner = () => readProp("ro.serialno") === serial && shell("am", "get-current-user") === "0";
    if (dryRun && (deviceCodename !== "stallion" || !owner())) return unavailable();
    const displayId = readProp("ro.build.display.id");
    const buildType = readProp("ro.build.type");
    const debuggable = readProp("ro.debuggable");
    const flashLocked = readProp("ro.boot.flash.locked");
    const verityMode = readProp("ro.boot.veritymode");
    const pkgDump = shell("dumpsys", "package", CORE_PACKAGE);
    let packages: Set<string> | undefined;
    if (dryRun) {
      try {
        const list = shell("pm", "list", "packages", "--user", "0", "ai.alphacompute.");
        const rows = list ? list.split(/\r?\n/) : [];
        if (rows.every((row) => /^package:[a-zA-Z0-9_.]+$/.test(row))) {
          packages = new Set(rows.map((row) => row.slice("package:".length)));
        }
      } catch {
        packages = undefined;
      }
      if (!owner() || readProp("ro.product.device") !== deviceCodename) return unavailable();
    }
    return {
      serial,
      connected: true,
      deviceCodename,
      displayId,
      buildType,
      isDebuggable: debuggable === "1",
      isUserdebug: buildType === "userdebug" || buildType === "eng",
      bootloaderUnlocked: flashLocked === "0",
      verityMode,
      installedCore: parsePixelPackageSummary(pkgDump),
      ...(dryRun ? { nativePackages: nativePackages(packages) } : {}),
    };
  } catch {
    return unavailable();
  }
}

/** Computed read-only deployment plan inputs before dry-run reporting or live execution. */
export interface PreparedPixelDeployPlan {
  readonly serial: string;
  readonly modelsDir: string;
  readonly screenshotDir: string;
  readonly adbPath: string | null;
  readonly device: PixelDeviceInspection;
  readonly localApks: LocalSuiteApkSummary;
  readonly discoveredModels: readonly DiscoveredLocalModel[];
  readonly compatibility: PixelCompatibilityReport;
  readonly steps: readonly string[];
}

/** Collect read-only Pixel 10a device, APK, and local model state for `pixel-deploy`. */
export function preparePixelDeployPlan(flags: PixelDeployFlags, ctx: CliContext): PreparedPixelDeployPlan {
  const dryRun = flags.dryRun || !flags.execute;
  const inspect = !dryRun || (flags.serial !== undefined && /^[A-Za-z0-9_-]+$/.test(flags.serial));
  const serial = inspect ? (flags.serial ?? DEFAULT_PIXEL_SERIAL) : "SERIAL";
  const modelsDir = flags.modelsDir ? path.resolve(ctx.cwd, flags.modelsDir) : DEFAULT_MODELS_DIR;
  const screenshotDir = flags.out ? path.resolve(ctx.cwd, flags.out) : DEFAULT_SCREENSHOT_DIR;
  const emuPlan = buildEmulatorPlan({
    dryRun: true,
    apkDir: flags.apkDir,
    avd: undefined,
    serial: undefined,
    timeout: undefined,
  }, ctx);
  const device = inspectPixelDeviceReadOnly(inspect ? emuPlan.adbPath : null, serial, dryRun);
  const localApks = inspectLocalApks(ctx.rootDir, emuPlan.discoveredApks, emuPlan.sdkRoot);
  const discoveredModels = discoverLocalModels(modelsDir);
  const compatibility = evaluatePixelCompatibility(device, localApks, discoveredModels);
  const steps = buildPixelDeploySteps(serial, localApks, compatibility, discoveredModels, screenshotDir);
  return {
    serial,
    modelsDir,
    screenshotDir,
    adbPath: emuPlan.adbPath,
    device,
    localApks,
    discoveredModels,
    compatibility,
    steps,
  };
}
