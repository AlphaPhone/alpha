import { createHash } from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { sleepMs } from "../../lib/sleep.ts";
import { getChangedFiles } from "vibestack/qa";
import { list, record, text } from "./device-data.ts";
import { type CaseResult, type CaseTelemetry, type Check, type Observed, judged, unjudged } from "./evaluate.ts";
import { type QaCase, conversations, loadMatrix, pickCases } from "./matrix.ts";
import { agentPack, packedFrom } from "./rebuild.ts";
import { ensureServices, stateOf } from "./services.ts";
import { inHeavySlot, locked, ran } from "./shell.ts";

export interface RunOptions {
  readonly root: string;
  readonly matrix: string;
  readonly area?: string;
  readonly only?: string;
  readonly changedAreas?: boolean;
  readonly noCache?: boolean;
  readonly jobs: number;
  readonly timeoutSeconds: number;
}

export interface ModelCallUsage {
  readonly promptTokens: number;
  readonly completionTokens: number;
  readonly cachedTokens: number;
  readonly totalTokens: number;
}

export interface RunTelemetry {
  readonly totalCalls: number;
  readonly avgCallsPerCase: number;
  readonly promptTokens: number;
  readonly completionTokens: number;
  readonly cachedTokens: number;
  readonly totalTokens: number;
  readonly estimatedCostUsd: number;
  readonly ttftP50Ms: number;
  readonly ttftP95Ms: number;
  readonly latencyP50Ms: number;
  readonly latencyP95Ms: number;
  readonly spuriousToolCases: number;
  readonly spuriousActionCount: number;
  readonly spuriousOperationCount: number;
}

export interface RunReport {
  readonly model: string;
  readonly out: string;
  readonly problems: readonly string[];
  readonly results: readonly CaseResult[];
  readonly counts: Readonly<Record<CaseResult["status"], number>>;
  /** How many of the passes left the state the case asks for to a person. */
  readonly unjudged: number;
  readonly ms: number;
  /** Aggregated token, cost, TTFT, latency, and spurious-tool telemetry across all recorded cases. */
  readonly telemetry?: RunTelemetry;
}

export interface ScriptedCacheEntry {
  readonly key: string;
  readonly id: string;
  readonly packHash: string;
  readonly harnessHash: string;
  readonly caseJsonHash: string;
  readonly cachedAt: string;
  readonly result: CaseResult;
}

export interface ScriptedCacheStore {
  readonly version: 1;
  readonly entries: Readonly<Record<string, ScriptedCacheEntry>>;
}

interface Planned extends Pick<QaCase, "id" | "prompt" | "startView" | "draft" | "fixture" | "setup" | "after" | "replySource"> { readonly open?: string; readonly judged: boolean }

const AREA_ALIASES: Readonly<Record<string, readonly string[]>> = {
  account: ["settings-system"],
  approvals: ["safety"],
  ask: ["help"],
  assistant: ["help"],
  comms: ["phone"],
  contacts: ["phone"],
  control: ["screen"],
  home: ["help"],
  messaging: ["chat-apps"],
  notices: ["notifications"],
  passwords: ["safety"],
  platform: ["settings-system"],
  runtime: ["settings-system"],
  shell: ["screen"],
  slack: ["chat-apps"],
  startup: ["settings-system"],
  telegram: ["chat-apps"],
  update: ["ota"],
  voice: ["phone"],
};

const seconds = (ms: number) => `${Math.round(ms / 1000)}s`;

export function scriptedCachePath(): string {
  return path.join(os.homedir(), ".cache/alpha/qa/scripted-cache.json");
}

function collectMatchingFiles(dir: string, predicate: (rel: string) => boolean): readonly { readonly rel: string; readonly abs: string }[] {
  if (!fs.existsSync(dir)) return [];
  return fs
    .readdirSync(dir, { recursive: true, encoding: "utf8" })
    .map((name) => name.split(path.sep).join("/"))
    .filter((rel) => predicate(rel))
    .sort((left, right) => left.localeCompare(right))
    .map((rel) => ({ rel, abs: path.join(dir, rel) }))
    .filter(({ abs }) => fs.statSync(abs, { throwIfNoEntry: false })?.isFile() === true);
}

function hashFileList(files: readonly { readonly rel: string; readonly abs: string }[]): string {
  const hash = createHash("sha256");
  for (const file of files) {
    const stat = fs.statSync(file.abs, { throwIfNoEntry: false });
    if (stat === undefined || !stat.isFile()) continue;
    hash.update(file.rel);
    hash.update("\0");
    hash.update(fs.readFileSync(file.abs));
    hash.update("\0");
  }
  return hash.digest("hex");
}

export function computePackHash(root: string): string {
  const bundleDir = path.join(root, "apps/agent/dist/bundle");
  const bundleFiles = collectMatchingFiles(bundleDir, () => true).map((entry) => ({
    rel: `apps/agent/dist/bundle/${entry.rel}`,
    abs: entry.abs,
  }));
  return hashFileList([
    ...bundleFiles,
    { rel: "apps/agent/dist/qa-packed-from", abs: path.join(root, "apps/agent/dist/qa-packed-from") },
  ]);
}

/** The directories a case's page loads whole: the app, its generated code, its components, and the run file with its fakes. */
const pageDirs = ["apps/app/src", "apps/app/gen", "apps/app/test/eliza", "apps/app/test/fakes", "packages/ui/src"];

export function computeHarnessHash(root: string): string {
  const harnessDir = path.join(root, "packages/eliza-harness/src");
  const emulateDir = path.join(root, "vibestack/emulate");
  return hashFileList([
    ...collectMatchingFiles(harnessDir, (rel) => rel.endsWith(".ts") || rel.endsWith(".vibe")).map((entry) => ({
      rel: `packages/eliza-harness/src/${entry.rel}`,
      abs: entry.abs,
    })),
    ...collectMatchingFiles(emulateDir, (rel) => rel.endsWith(".ts") && !rel.startsWith("test/")).map((entry) => ({
      rel: `vibestack/emulate/${entry.rel}`,
      abs: entry.abs,
    })),
    { rel: "vibestack/redact.ts", abs: path.join(root, "vibestack/redact.ts") },
    ...pageDirs.flatMap((dir) => collectMatchingFiles(path.join(root, dir), () => true).map((entry) => ({ rel: `${dir}/${entry.rel}`, abs: entry.abs }))),
    { rel: "apps/app/test/alpha.tsx", abs: path.join(root, "apps/app/test/alpha.tsx") },
    { rel: "apps/app/test/review-support.tsx", abs: path.join(root, "apps/app/test/review-support.tsx") },
  ]);
}

export function computeCaseJsonHash(qaCase: QaCase, chain?: readonly QaCase[]): string {
  return createHash("sha256").update(JSON.stringify(chain ?? [qaCase])).digest("hex");
}

export function scriptedCacheKey(packHash: string, harnessHash: string, caseJsonHash: string): string {
  return `${packHash}:${harnessHash}:${caseJsonHash}`;
}

export function readScriptedCache(cacheFile = scriptedCachePath()): ScriptedCacheStore {
  if (!fs.existsSync(cacheFile)) return { version: 1, entries: {} };
  try {
    const parsed = record(JSON.parse(fs.readFileSync(cacheFile, "utf8")) as unknown);
    if (parsed.version !== 1) return { version: 1, entries: {} };
    const rawEntries = record(parsed.entries);
    const entries: Record<string, ScriptedCacheEntry> = {};
    for (const [key, value] of Object.entries(rawEntries)) {
      const entry = record(value);
      const result = record(entry.result);
      if (
        typeof entry.key === "string"
        && typeof entry.id === "string"
        && typeof entry.packHash === "string"
        && typeof entry.harnessHash === "string"
        && typeof entry.caseJsonHash === "string"
        && typeof entry.cachedAt === "string"
        && typeof result.id === "string"
        && typeof result.status === "string"
      ) {
        entries[key] = entry as unknown as ScriptedCacheEntry;
      }
    }
    return { version: 1, entries };
  } catch {
    return { version: 1, entries: {} };
  }
}

export function lookupScriptedPass(store: ScriptedCacheStore, key: string): CaseResult | undefined {
  const entry = store.entries[key];
  return entry?.result.status === "pass" ? entry.result : undefined;
}

export function recordScriptedPasses(
  newEntries: readonly ScriptedCacheEntry[],
  cacheFile = scriptedCachePath(),
): ScriptedCacheStore {
  const passing = newEntries.filter((entry) => entry.result.status === "pass");
  const current = readScriptedCache(cacheFile);
  if (passing.length === 0) return current;
  const merged: Record<string, ScriptedCacheEntry> = { ...current.entries };
  for (const entry of passing) {
    merged[entry.key] = entry;
  }
  const next: ScriptedCacheStore = { version: 1, entries: merged };
  fs.mkdirSync(path.dirname(cacheFile), { recursive: true });
  const tempFile = `${cacheFile}.${String(process.pid)}.${String(Date.now())}.tmp`;
  fs.writeFileSync(tempFile, `${JSON.stringify(next, null, 2)}\n`, "utf8");
  fs.renameSync(tempFile, cacheFile);
  return next;
}

export function mapChangedFilesToAreas(
  changedFiles: readonly string[],
  availableAreas: readonly string[],
): string[] {
  const available = new Set(availableAreas);
  const matched = new Set<string>();
  const addMatching = (segment: string) => {
    if (available.has(segment)) matched.add(segment);
    for (const area of availableAreas) {
      if (area.split("-").includes(segment)) matched.add(area);
    }
    for (const alias of AREA_ALIASES[segment] ?? []) {
      if (available.has(alias)) matched.add(alias);
    }
  };

  for (const rawFile of changedFiles) {
    const file = rawFile.split(path.sep).join("/");
    const appOrSpec = /^(?:apps\/app\/src|spec\/app)\/([^/]+)\//u.exec(file);
    if (appOrSpec?.[1]) {
      addMatching(appOrSpec[1]);
      continue;
    }
    const matrixFile = /^packages\/cli\/src\/commands\/qa\/matrix\/([^/]+)\.json$/u.exec(file);
    if (matrixFile?.[1] && available.has(matrixFile[1])) {
      matched.add(matrixFile[1]);
    }
  }
  return [...matched].sort((left, right) => left.localeCompare(right));
}

function conversationChainFor(byId: ReadonlyMap<string, QaCase>, qaCase: QaCase): QaCase[] {
  const trail: QaCase[] = [];
  for (
    let at: QaCase | undefined = qaCase;
    at !== undefined && !trail.includes(at);
    at = at.after === undefined ? undefined : byId.get(at.after)
  ) {
    trail.unshift(at);
  }
  return trail;
}

export function lineOf(result: CaseResult): string {
  const seen = result.observed;
  const open = unjudged(result.checks).length > 0;
  const head = `${result.status === "pass" ? (open ? "~" : "✓") : result.status === "skipped" ? "—" : result.status === "needs-setup" ? "?" : "✗"} ${result.id}`;
  if (result.status === "skipped") return `${head}  skipped: ${result.skipped ?? ""}`;
  if (seen === undefined) return `${head}  ${result.checks.map((check) => check.reason).join("; ")}`;
  const facts = `views [${seen.views.slice(0, 4).join(", ")}] · actions [${seen.actions.join(", ")}] · operations [${seen.operations.join(", ")}] · card ${seen.card}`;
  if (result.status === "pass") {
    const left = result.checks.filter((check) => check.verdict === "unchecked").map((check) => check.name);
    return `${head}  ${seconds(seen.ms)}  ${facts}${left.length === 0 ? "" : `  (unchecked: ${left.join(", ")}${open ? "; the state is a person's to judge" : ""})`}`;
  }
  const failed = result.checks.filter((check) => check.verdict === "fail" || (result.status === "needs-setup" && check.name === "chain")).map((check) => `    ${check.name}: ${check.reason}`);
  const reply = seen.reply === "" ? "" : `\n    reply: "${seen.reply.length > 300 ? `${seen.reply.slice(0, 300)}…` : seen.reply}"`;
  return `${head}  ${seconds(seen.ms)}  ${facts}\n${failed.join("\n")}${reply}\n    record: ${result.detail ?? ""}`;
}

/** The checks of a step's expectation that judge only its reply's wording, which a later step's screen does not rest on. */
const wordingChecks: ReadonlySet<string> = new Set(["replyMatches", "replyNotMatches"]);

/** The checks a step said again only to set a case up failed beyond its reply's wording, from the record it `follows` back, earliest first. */
function missedSetup(byId: ReadonlyMap<string, QaCase>, out: string, follows: string): { id: string; checks: Check[] }[] {
  const missed: { id: string; checks: Check[] }[] = [];
  for (let step = follows; /\.again-\d+\.json$/u.test(step);) {
    const file = path.join(out, step);
    const read = record(JSON.parse(fs.readFileSync(file, "utf8")));
    const one = byId.get(text(read.id));
    const failed = one === undefined ? [] : judged(one, read.observed as Observed, file).checks
      .filter((check) => check.verdict === "fail" && !wordingChecks.has(check.name));
    if (one !== undefined && failed.length > 0) missed.unshift({ id: one.id, checks: failed });
    step = text(read.follows);
  }
  return missed;
}

/**
 * The result of `one` from its record in `out`: where a step said again before it did not reach its state, a failure naming that step ahead of `one`'s own checks,
 * so a cascade is never taken for a pass. A case that follows another with no step said again before it and failed is `needs-setup` when the case it follows did not
 * pass in the run: the state it starts from was never reached, so its failure says nothing of Alpha.
 */
export function resultOf(byId: ReadonlyMap<string, QaCase>, one: QaCase, out: string, logTail: () => string): CaseResult {
  const file = path.join(out, `${one.id}.json`);
  const base = { id: one.id, area: one.area, prompt: one.prompt };
  if (!fs.existsSync(file)) {
    return { ...base, status: "error", checks: [{ name: "ran", verdict: "fail", reason: `the run ended before this case was recorded: ${logTail()}` }] };
  }
  const read = record(JSON.parse(fs.readFileSync(file, "utf8")));
  if (typeof read.skipped === "string") return { ...base, status: "skipped", checks: [], skipped: read.skipped };
  if (typeof read.error === "string") return { ...base, status: "error", checks: [{ name: "ran", verdict: "fail", reason: read.error }], detail: file };
  const own = judged(one, read.observed as Observed, file);
  const follows = text(read.follows);
  const missed = missedSetup(byId, out, follows);
  if (missed.length === 0) {
    const followed = one.after === undefined ? undefined : byId.get(one.after);
    if (own.status !== "fail" || follows !== "" || followed === undefined) return own;
    const before = resultOf(byId, followed, out, logTail);
    if (before.status === "pass") return own;
    return { ...own, status: "needs-setup", checks: [...own.checks, { name: "chain", verdict: "unchecked", reason: `the state it starts from was not reached: ${followed.id}, which it follows, ended ${before.status}` }] };
  }
  return {
    ...own, status: own.status === "error" ? "error" : "fail",
    checks: [
      ...missed.map((step): Check => ({ name: "setup", verdict: "fail", reason: `setup step ${step.id} did not reach its state: ${step.checks.map((check) => `${check.name}: ${check.reason}`).join("; ")}` })),
      ...own.checks,
    ],
  };
}

function nonNegativeNumber(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) && value >= 0 ? value : undefined;
}

export function parseModelUsage(raw: unknown): ModelCallUsage | undefined {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) return undefined;
  const obj = raw as Record<string, unknown>;
  const promptTokens = nonNegativeNumber(obj.prompt_tokens) ?? nonNegativeNumber(obj.input_tokens) ?? 0;
  const completionTokens = nonNegativeNumber(obj.completion_tokens) ?? nonNegativeNumber(obj.output_tokens) ?? 0;
  const details = typeof obj.prompt_tokens_details === "object" && obj.prompt_tokens_details !== null
    ? (obj.prompt_tokens_details as Record<string, unknown>)
    : undefined;
  const cachedTokens =
    nonNegativeNumber(details?.cached_tokens) ??
    nonNegativeNumber(obj.cache_read_input_tokens) ??
    nonNegativeNumber(obj.cached_tokens) ??
    0;
  const totalTokens = nonNegativeNumber(obj.total_tokens) ?? (promptTokens + completionTokens);
  if (promptTokens === 0 && completionTokens === 0 && cachedTokens === 0 && totalTokens === 0) {
    return undefined;
  }
  return { promptTokens, completionTokens, cachedTokens, totalTokens };
}

export function estimateModelCostUsd(model: string, usage: ModelCallUsage): number {
  const lowered = model.toLowerCase();
  let inputPer1M = 2.5;
  let cachedInputPer1M = 0.25;
  let outputPer1M = 10.0;
  if (lowered === "scripted" || lowered.includes("local")) {
    return 0;
  } else if (lowered.includes("clef-flash")) {
    inputPer1M = 0.038;
    cachedInputPer1M = 0.038;
    outputPer1M = 0;
  } else if (lowered.includes("clef-omni")) {
    inputPer1M = 0.15;
    cachedInputPer1M = 0.15;
    outputPer1M = 0;
  } else if (lowered.includes("clef")) {
    inputPer1M = 0.24;
    cachedInputPer1M = 0.24;
    outputPer1M = 0;
  } else if (lowered.includes("jev")) {
    inputPer1M = 0.042;
    cachedInputPer1M = 0.042;
    outputPer1M = 0;
  } else if (lowered.includes("haiku") || lowered.includes("mini") || lowered.includes("flash")) {
    inputPer1M = 0.8;
    cachedInputPer1M = 0.08;
    outputPer1M = 4.0;
  } else if (lowered.includes("sonnet")) {
    inputPer1M = 3.0;
    cachedInputPer1M = 0.3;
    outputPer1M = 15.0;
  } else if (lowered.includes("opus")) {
    inputPer1M = 15.0;
    cachedInputPer1M = 1.5;
    outputPer1M = 75.0;
  }
  const uncachedPrompt = Math.max(0, usage.promptTokens - usage.cachedTokens);
  const cost =
    (uncachedPrompt / 1_000_000) * inputPer1M +
    (usage.cachedTokens / 1_000_000) * cachedInputPer1M +
    (usage.completionTokens / 1_000_000) * outputPer1M;
  return Number(cost.toFixed(6));
}

function telemetryPercentile(values: readonly number[], p: number): number {
  if (values.length === 0) return 0;
  const sorted = [...values].sort((left, right) => left - right);
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return Math.round(sorted[index] ?? 0);
}

export function withModelCalls(
  modelLog: string,
  results: readonly CaseResult[],
  exact: boolean,
  model = "unknown",
): readonly CaseResult[] {
  if (!fs.existsSync(modelLog)) return results;
  const calls = fs.readFileSync(modelLog, "utf8").split("\n").flatMap((line) => {
    try {
      return line === "" ? [] : [record(JSON.parse(line))];
    } catch {
      return [];
    }
  });
  return results.map((result) => {
    if (result.detail === undefined || result.observed === undefined) return result;
    const { startedAt, ms, failureKind, reply } = result.observed;
    const during = calls.filter((call) => typeof call.startedAt === "number" && call.startedAt >= startedAt && call.startedAt <= startedAt + ms)
      .map((call) => {
        const usage = parseModelUsage(call.usage);
        const headersMs = nonNegativeNumber(call.headersMs);
        const firstMs = nonNegativeNumber(call.firstMs);
        return {
          ms: call.ms,
          ...(headersMs === undefined ? {} : { headersMs }),
          ...(firstMs === undefined ? {} : { firstMs }),
          status: call.status,
          complete: call.complete,
          messages: call.messages,
          tools: call.tools,
          required: typeof call.required === "boolean" ? call.required : undefined,
          called: call.called,
          args: call.args,
          said: text(call.said).slice(0, 300),
          answered: list(call.answered).map((one) => text(one).slice(0, 300)),
          ...(usage === undefined ? {} : { usage }),
        };
      });
    let promptTokens = 0;
    let completionTokens = 0;
    let cachedTokens = 0;
    let totalTokens = 0;
    const firstMsSamples: number[] = [];
    for (const entry of during) {
      if (entry.usage !== undefined) {
        promptTokens += entry.usage.promptTokens;
        completionTokens += entry.usage.completionTokens;
        cachedTokens += entry.usage.cachedTokens;
        totalTokens += entry.usage.totalTokens;
      }
      if (typeof entry.firstMs === "number") {
        firstMsSamples.push(entry.firstMs);
      } else if (typeof entry.headersMs === "number") {
        firstMsSamples.push(entry.headersMs);
      }
    }
    const caseTelemetry: CaseTelemetry = {
      calls: during.length,
      promptTokens,
      completionTokens,
      cachedTokens,
      totalTokens,
      estimatedCostUsd: estimateModelCostUsd(model, { promptTokens, completionTokens, cachedTokens, totalTokens }),
      ...(firstMsSamples.length > 0 ? { ttftMs: firstMsSamples[0] } : {}),
      latencyMs: ms,
    };
    const read = record(JSON.parse(fs.readFileSync(result.detail, "utf8")));
    fs.writeFileSync(result.detail, `${JSON.stringify({ ...read, model: { exact, calls: during, telemetry: caseTelemetry } }, null, 1)}\n`);
    const limited = during.some((call) => Number(call.status) === 429) && (exact || failureKind === "limit_reached" || reply === "");
    const baseResult: CaseResult = { ...result, telemetry: caseTelemetry };
    return baseResult.status === "fail" && limited
      ? { ...baseResult, status: "error", checks: [{ name: "model", verdict: "fail", reason: "the model provider answered 429, its rate limit, during this case, so it has no verdict: run it again" }, ...baseResult.checks] }
      : baseResult;
  });
}

export function summarizeRunTelemetry(model: string, results: readonly CaseResult[]): RunTelemetry {
  let totalCalls = 0;
  let promptTokens = 0;
  let completionTokens = 0;
  let cachedTokens = 0;
  let totalTokens = 0;
  let spuriousToolCases = 0;
  let spuriousActionCount = 0;
  let spuriousOperationCount = 0;
  const ttftSamples: number[] = [];
  const latencySamples: number[] = [];

  for (const result of results) {
    if (result.telemetry !== undefined) {
      totalCalls += result.telemetry.calls;
      promptTokens += result.telemetry.promptTokens;
      completionTokens += result.telemetry.completionTokens;
      cachedTokens += result.telemetry.cachedTokens;
      totalTokens += result.telemetry.totalTokens;
      if (result.telemetry.ttftMs !== undefined) ttftSamples.push(result.telemetry.ttftMs);
      latencySamples.push(result.telemetry.latencyMs);
    } else if (result.observed !== undefined) {
      latencySamples.push(result.observed.ms);
    }
    if (result.spurious !== undefined) {
      const aCount = result.spurious.actions.length;
      const oCount = result.spurious.operations.length;
      if (aCount > 0 || oCount > 0) {
        spuriousToolCases += 1;
        spuriousActionCount += aCount;
        spuriousOperationCount += oCount;
      }
    }
  }

  const caseCount = results.length;
  const estimatedCostUsd = estimateModelCostUsd(model, { promptTokens, completionTokens, cachedTokens, totalTokens });
  return {
    totalCalls,
    avgCallsPerCase: caseCount === 0 ? 0 : Number((totalCalls / caseCount).toFixed(2)),
    promptTokens,
    completionTokens,
    cachedTokens,
    totalTokens,
    estimatedCostUsd,
    ttftP50Ms: telemetryPercentile(ttftSamples, 50),
    ttftP95Ms: telemetryPercentile(ttftSamples, 95),
    latencyP50Ms: telemetryPercentile(latencySamples, 50),
    latencyP95Ms: telemetryPercentile(latencySamples, 95),
    spuriousToolCases,
    spuriousActionCount,
    spuriousOperationCount,
  };
}

function planConversations(cases: readonly QaCase[], picked: readonly QaCase[]): Planned[][] {
  const chosen = new Set(picked.map((one) => one.id));
  const talks = conversations(cases, chosen);
  const judgedOnce = new Set<string>();
  return talks.map((talk) => talk.map((one) => {
    const first = chosen.has(one.id) && !judgedOnce.has(one.id);
    if (first) judgedOnce.add(one.id);
    return {
      id: one.id, prompt: one.prompt, startView: one.startView, fixture: one.fixture, setup: one.setup,
      ...(one.draft ? { draft: one.draft } : {}), ...(one.after === undefined ? {} : { after: one.after }), ...(one.device.open === undefined ? {} : { open: one.device.open }),
      ...(one.replySource === undefined ? {} : { replySource: one.replySource }), judged: first,
    };
  }));
}

function finishReport(
  model: string,
  out: string,
  problems: readonly string[],
  results: readonly CaseResult[],
  started: number,
): RunReport {
  const counts = { pass: 0, fail: 0, error: 0, skipped: 0, "needs-setup": 0 };
  for (const result of results) counts[result.status] += 1;
  const open = results.filter((result) => result.status === "pass" && unjudged(result.checks).length > 0).length;
  const telemetry = summarizeRunTelemetry(model, results);
  const report: RunReport = { model, out, problems, results, counts, unjudged: open, ms: Date.now() - started, telemetry };
  fs.writeFileSync(path.join(out, "report.json"), `${JSON.stringify(report, null, 1)}\n`);
  return report;
}

export async function run(options: RunOptions, said: (line: string) => void): Promise<RunReport | { readonly refused: string }> {
  const started = Date.now();
  const matrix = loadMatrix(options.matrix);
  const availableAreas = [...new Set(matrix.cases.map((one) => one.area))].sort((left, right) => left.localeCompare(right));
  if (options.changedAreas && (options.area !== undefined || options.only !== undefined)) {
    return { refused: "cannot combine --changed-areas with --area or --only" };
  }
  let selectedAreas: readonly string[] | undefined;
  if (options.changedAreas) {
    selectedAreas = mapChangedFilesToAreas(getChangedFiles(options.root), availableAreas);
    if (selectedAreas.length === 0) {
      const out = path.join(stateOf(options.root), "runs", new Date().toISOString().replace(/[:.]/gu, "-"));
      fs.mkdirSync(out, { recursive: true });
      said("[qa] --changed-areas matched 0 matrix areas; nothing to run");
      return finishReport(process.env.ALPHA_DEV_MODEL ?? "scripted", out, matrix.problems, [], started);
    }
    said(`[qa] --changed-areas matched: ${selectedAreas.join(", ")}`);
  }
  if (options.area !== undefined && !matrix.cases.some((one) => one.area === options.area)) return { refused: `no cases in ${path.join(options.matrix, `${options.area}.json`)}; the areas are ${availableAreas.join(", ")}` };
  const { picked, unknown } = pickCases(matrix.cases, {
    ...(options.area === undefined ? {} : { area: options.area }),
    ...(selectedAreas === undefined ? {} : { areas: selectedAreas }),
    ...(options.only === undefined ? {} : { only: options.only }),
  });
  if (unknown.length > 0) return { refused: `no case ${unknown.join("; ")}` };
  if (picked.length === 0) return { refused: "no case chosen; run without --only to list them" };
  for (const problem of matrix.problems) said(`[qa] matrix: ${problem}`);
  return locked("qa-trees.lock", true, async () => {
    const pack = agentPack(options.root);
    if (!pack) return { refused: "The agent pack is missing or incomplete. Run `pnpm cli qa rebuild` or `pnpm cli qa rebuild --pin-pack` to use the pinned Eliza clone." };
    const from = packedFrom(options.root);
    const pinned = from?.includes(".cache/alpha/eliza-pack");
    if (pack.newer) return { refused: `${pack.newer} is newer than the agent pack. Run \`pnpm cli qa rebuild${pinned ? " --pin-pack" : ""}\` before retrying QA.` };
    const services = await ensureServices(options.root, said);
    const out = path.join(stateOf(options.root), "runs", new Date().toISOString().replace(/[:.]/gu, "-"));
    fs.mkdirSync(out, { recursive: true });
    const byId = new Map(matrix.cases.map((one) => [one.id, one]));
    const isScripted = services.model === "scripted";
    const packHash = isScripted ? computePackHash(options.root) : "";
    const harnessHash = isScripted ? computeHarnessHash(options.root) : "";
    const caseHashes = new Map<string, string>();
    const cachedResults = new Map<string, CaseResult>();
    if (isScripted) {
      const store = options.noCache === true ? undefined : readScriptedCache();
      for (const one of picked) {
        const caseHash = computeCaseJsonHash(one, conversationChainFor(byId, one));
        caseHashes.set(one.id, caseHash);
        if (store !== undefined) {
          const hit = lookupScriptedPass(store, scriptedCacheKey(packHash, harnessHash, caseHash));
          if (hit !== undefined) cachedResults.set(one.id, hit);
        }
      }
      if (cachedResults.size > 0) {
        said(`[qa] scripted cache hit for ${String(cachedResults.size)}/${String(picked.length)} case${picked.length === 1 ? "" : "s"} (pass --no-cache to re-run)`);
        for (const one of picked) {
          const hit = cachedResults.get(one.id);
          if (hit !== undefined) said(`${lineOf(hit)}  (cached)`);
        }
      }
    }
    const uncached = picked.filter((one) => !cachedResults.has(one.id));
    if (uncached.length === 0) {
      const results = picked.flatMap((one) => {
        const hit = cachedResults.get(one.id);
        return hit === undefined ? [] : [hit];
      });
      return finishReport(services.model, out, matrix.problems, results, started);
    }
    const planned = planConversations(matrix.cases, uncached);
    const jobs = Math.max(1, Math.min(options.jobs, planned.length));
    const shares: Planned[][][] = Array.from({ length: jobs }, () => []);
    for (const [at, talk] of planned.toSorted((left, right) => right.length - left.length).entries()) shares[at % jobs]?.push(talk);
    said(`[qa] agent pack built ${new Date(pack.built).toTimeString().slice(0, 8)} from ${from === undefined ? "an unknown eliza tree" : pinned ? "the PINNED eliza's clone: it has none of this tree's eliza edits" : from}`);
    said(`[qa] ${uncached.length} case${uncached.length === 1 ? "" : "s"} in ${planned.length} conversation${planned.length === 1 ? "" : "s"} on ${jobs} page${jobs === 1 ? "" : "s"}; model ${services.model}; records in ${out}`);
    const logs = shares.map((_, at) => path.join(out, `vitest-${at}.log`));
    const logTail = () => logs.map((log) => {
      if (!fs.existsSync(log)) return "the page's Vitest wrote no log";
      const lines = fs.readFileSync(log, "utf8").split("\n").filter((line) => !/warning EK\d+|^\s*$/u.test(line));
      const compile = lines.filter((line) => /error TS\d+|SyntaxError|Cannot find module|Failed to resolve/u.test(line)).slice(0, 4);
      if (compile.length > 0) return `the tree does not compile: ${compile.join(" | ").slice(0, 1200)}`;
      return lines.filter((line) => !/^ {2}\S/u.test(line)).slice(-12).join(" | ").slice(-900);
    }).join(" || ");
    const told = new Set<string>();
    const tell = () => {
      const done = path.join(out, "done.jsonl");
      if (!fs.existsSync(done)) return;
      for (const line of fs.readFileSync(done, "utf8").split("\n")) {
        const id = line === "" ? "" : text(record(JSON.parse(line)).id);
        const one = byId.get(id);
        if (one === undefined || told.has(id)) continue;
        told.add(id);
        said(lineOf(resultOf(byId, one, out, logTail)));
      }
    };
    let running = true;
    const watching = (async () => {
      while (running) {
        tell();
        await sleepMs(1_000);
      }
    })();
    await Promise.all(shares.map((share, at) => {
      const plan = path.join(out, `plan-${at}.json`);
      fs.writeFileSync(plan, JSON.stringify({ services: services.file, out, timeoutMs: options.timeoutSeconds * 1000, conversations: share }));
      const log = fs.createWriteStream(logs[at] ?? plan);
      return inHeavySlot(said, () => ran(path.join(options.root, "apps/app"), "pnpm", ["exec", "vitest", "run", "--config", "test/eliza/qa.config.ts", "test/eliza/qa.run.tsx"], (line) => log.write(`${line}\n`), { ALPHA_QA_PLAN: plan }))
        .finally(() => log.end());
    }));
    running = false;
    await watching;
    tell();
    const freshResults = withModelCalls(services.modelLog, uncached.map((one) => resultOf(byId, one, out, logTail)), jobs === 1, services.model);
    for (const result of freshResults) if (!told.has(result.id) || result.status === "error") said(lineOf(result));
    if (isScripted) {
      const now = new Date().toISOString();
      const entries: ScriptedCacheEntry[] = freshResults
        .filter((result) => result.status === "pass")
        .flatMap((result) => {
          const caseJsonHash = caseHashes.get(result.id);
          if (caseJsonHash === undefined) return [];
          const key = scriptedCacheKey(packHash, harnessHash, caseJsonHash);
          return [{ key, id: result.id, packHash, harnessHash, caseJsonHash, cachedAt: now, result }];
        });
      recordScriptedPasses(entries);
    }
    const freshById = new Map(freshResults.map((result) => [result.id, result]));
    const results = picked.flatMap((one) => {
      const result = cachedResults.get(one.id) ?? freshById.get(one.id);
      return result === undefined ? [] : [result];
    });
    return finishReport(services.model, out, matrix.problems, results, started);
  });
}
