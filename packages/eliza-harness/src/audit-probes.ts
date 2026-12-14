import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import {
  type DevTrajectoryCall,
  type DevTrajectoryRecord,
  DevTrajectoryStore,
  readTrajectoriesFromJsonl,
  sha256Hex,
} from "./dev-trajectories.ts";
import { scriptedModel, startProvider } from "./providers/provider-routes.ts";

export type AuditMode = "loopback" | "live";
export type DecisionProviderOption = "clef-2" | "clef-flash" | "clef-omni" | "jev";

export interface DeviceLogBody {
  readonly modelType?: string;
  readonly systemPrompt?: string;
  readonly prompt?: string;
  readonly tools?: readonly unknown[];
  readonly maxTokens?: number;
  readonly usage?: {
    readonly promptTokens?: number;
    readonly completionTokens?: number;
    readonly cacheReadInputTokens?: number;
    readonly prompt_tokens?: number;
    readonly completion_tokens?: number;
    readonly prompt_tokens_details?: { readonly cached_tokens?: number };
  };
  readonly executionTime?: number;
  readonly provider?: string;
  readonly response?: string;
  readonly probeId?: string;
  readonly turnIndex?: number;
  readonly screenView?: string;
  readonly historyCompacted?: boolean;
  readonly evaluator?: string;
  readonly called?: readonly string[];
  readonly toolRecordBytes?: number;
}

export interface DeviceLogRecord {
  readonly id: string;
  readonly collection: string;
  readonly createdAt: number;
  readonly body: DeviceLogBody;
}

export interface AuditProbeOptions {
  readonly mode?: AuditMode;
  readonly stateDir?: string;
  readonly agentOrigin?: string;
  readonly agentToken?: string;
  readonly providerOrigin?: string;
  readonly model?: string;
  readonly decisionProvider?: DecisionProviderOption;
  readonly json?: boolean;
}

export interface ProbeATurnSample {
  readonly turn: number;
  readonly view: string;
  readonly promptBytes: number;
  readonly boilerplateCount: number;
  readonly cacheReadInputTokens: number;
}

export interface ProbeAResult {
  readonly turns: readonly ProbeATurnSample[];
  readonly firstTurnBytes: number;
  readonly lastTurnBytes: number;
  readonly growthRatio: number;
  readonly compactionFired: boolean;
  readonly blindspotDetected: boolean;
}

export interface ProbeBResult {
  readonly prompts: readonly string[];
  readonly toolHashes: readonly string[];
  readonly uniqueToolHashes: number;
  readonly cacheBustTransitions: number;
  readonly cacheReadTokensPerTurn: readonly number[];
}

export interface ProbeCResult {
  readonly prompts: readonly string[];
  readonly spuriousTextSmallCalls: number;
  readonly spuriousEvaluators: readonly string[];
  readonly windowMs: number;
}

export interface ProbeDResult {
  readonly prompt: string;
  readonly largeModelHops: number;
  readonly toolSequence: readonly string[];
  readonly persistedToolRecordBytes: number;
}

export interface ProbeEResult {
  readonly prompt: string;
  readonly startView: string;
  readonly preTurnTextSmallCalls: number;
  readonly wastedPromptBytes: number;
}

export interface ProbeFResult {
  readonly logRowCount: number;
  readonly totalLogBytes: number;
  readonly avgBytesPerTurn: number;
  readonly projectedMbPer100Turns: number;
}

export interface AuditProbeReport {
  readonly generatedAt: string;
  readonly mode: AuditMode;
  readonly model: string;
  readonly decisionProvider?: DecisionProviderOption;
  readonly trajectoryCount: number;
  readonly totalCapturedCalls: number;
  readonly probeA: ProbeAResult;
  readonly probeB: ProbeBResult;
  readonly probeC: ProbeCResult;
  readonly probeD: ProbeDResult;
  readonly probeE: ProbeEResult;
  readonly probeF: ProbeFResult;
}

const STATIC_SCREEN_NOTE_SENTINEL = "Note from the agent host:";
const PROBE_A_VIEWS = ["Home", "Inbox", "Calendar", "Notes", "Maps", "Settings"] as const;
const PROBE_B_PROMPTS = ["set a timer for 2 min", "what do you see?", "open calendar"] as const;
const PROBE_C_PROMPTS = ["go back home", "directions to Central Park"] as const;
const PROBE_D_PROMPT = "check my recent Slack messages";
const PROBE_E_PROMPT = "set a 5 minute timer";

function cacheReadOf(body: DeviceLogBody): number {
  return (
    body.usage?.cacheReadInputTokens ??
    body.usage?.prompt_tokens_details?.cached_tokens ??
    0
  );
}

function countOccurrences(haystack: string, needle: string): number {
  if (needle.length === 0) return 0;
  let count = 0;
  let offset = 0;
  while (true) {
    const found = haystack.indexOf(needle, offset);
    if (found < 0) break;
    count += 1;
    offset = found + needle.length;
  }
  return count;
}

function hashTools(tools: readonly unknown[] | undefined): string {
  return sha256Hex(JSON.stringify(tools ?? [])).slice(0, 16);
}

function extractToolMessageBytes(rawPrompt: string): number {
  try {
    const parsed: unknown = JSON.parse(rawPrompt);
    if (!Array.isArray(parsed)) return 0;
    let maxBytes = 0;
    for (const item of parsed as readonly unknown[]) {
      if (typeof item !== "object" || item === null) continue;
      const record = item as { readonly role?: unknown; readonly content?: unknown };
      if (record.role === "tool" && record.content !== undefined) {
        const content = typeof record.content === "string" ? record.content : JSON.stringify(record.content);
        maxBytes = Math.max(maxBytes, Buffer.byteLength(content, "utf8"));
      }
    }
    return maxBytes;
  } catch {
    return 0;
  }
}

function extractEvaluatorName(systemPrompt: string): string {
  const match = /\b(PERSONAL_ASSISTANT_[A-Z0-9_]+|OWNER_[A-Z0-9_]+)\b/u.exec(systemPrompt);
  return match?.[1] ?? "POST_TURN_EVALUATOR";
}

function trajectoryCallsForProbe(
  trajectories: readonly DevTrajectoryRecord[],
  probeId: string,
  fallbackMatcher: (call: DevTrajectoryCall) => boolean,
): readonly DevTrajectoryCall[] {
  const byId = trajectories.find((t) => t.id === `probe-${probeId}`);
  if (byId !== undefined && byId.calls.length > 0) {
    return byId.calls;
  }
  return trajectories.flatMap((t) => t.calls).filter(fallbackMatcher);
}

function logRowsForProbe(
  logs: readonly DeviceLogRecord[],
  probeId: string,
  fallbackMatcher: (row: DeviceLogRecord) => boolean,
): readonly DeviceLogRecord[] {
  const explicit = logs.filter((row) => row.body.probeId === probeId);
  if (explicit.length > 0) return explicit;
  return logs.filter(fallbackMatcher);
}

export function analyzeDeviceLogRecords(
  rows: readonly DeviceLogRecord[],
  trajectories: readonly DevTrajectoryRecord[],
  meta: {
    readonly mode: AuditMode;
    readonly model: string;
    readonly decisionProvider?: DecisionProviderOption;
  },
): AuditProbeReport {
  const logs = rows.filter((row) => row.collection === "logs");
  const allTrajectoryCalls = trajectories.flatMap((t) => t.calls);

  const probeARows = logRowsForProbe(logs, "A", (r) =>
    typeof r.body.screenView === "string" && PROBE_A_VIEWS.includes(r.body.screenView as (typeof PROBE_A_VIEWS)[number]),
  ).toSorted((left, right) => (left.body.turnIndex ?? left.createdAt) - (right.body.turnIndex ?? right.createdAt));
  const probeACalls = trajectoryCallsForProbe(trajectories, "A", (c) =>
    PROBE_A_VIEWS.some((v) => c.rawPrompt.includes(`on ${v}`)),
  );
  const probeATurns: ProbeATurnSample[] = probeARows.length > 0
    ? probeARows.map((row, idx) => {
        const prompt = row.body.prompt ?? "";
        return {
          turn: row.body.turnIndex ?? idx + 1,
          view: row.body.screenView ?? PROBE_A_VIEWS[idx] ?? "Unknown",
          promptBytes: Buffer.byteLength(prompt, "utf8"),
          boilerplateCount: countOccurrences(prompt, STATIC_SCREEN_NOTE_SENTINEL),
          cacheReadInputTokens: cacheReadOf(row.body),
        };
      })
    : probeACalls.map((call, idx) => ({
        turn: idx + 1,
        view: PROBE_A_VIEWS[idx] ?? "Unknown",
        promptBytes: call.promptBytes,
        boilerplateCount: countOccurrences(call.rawPrompt, STATIC_SCREEN_NOTE_SENTINEL),
        cacheReadInputTokens: call.usage.cacheReadInputTokens,
      }));
  const firstTurnBytes = probeATurns[0]?.promptBytes ?? 0;
  const lastTurnBytes = probeATurns[probeATurns.length - 1]?.promptBytes ?? 0;
  const growthRatio = firstTurnBytes > 0 ? Number((lastTurnBytes / firstTurnBytes).toFixed(2)) : 0;
  const compactionFired = probeARows.some((row) => row.body.historyCompacted === true);
  const blindspotDetected = !compactionFired && firstTurnBytes > 0 && lastTurnBytes > firstTurnBytes * 2;

  const probeBRows = logRowsForProbe(logs, "B", (r) =>
    PROBE_B_PROMPTS.some((p) => (r.body.prompt ?? "").includes(p)),
  ).toSorted((left, right) => (left.body.turnIndex ?? left.createdAt) - (right.body.turnIndex ?? right.createdAt));
  const probeBCalls = trajectoryCallsForProbe(trajectories, "B", (c) =>
    PROBE_B_PROMPTS.some((p) => c.rawPrompt.includes(p)),
  );
  const toolHashes = probeBRows.length > 0
    ? probeBRows.map((row) => hashTools(row.body.tools))
    : probeBCalls.map((call) => call.toolsSha256.slice(0, 16));
  const cacheReadTokensPerTurn = probeBRows.length > 0
    ? probeBRows.map((row) => cacheReadOf(row.body))
    : probeBCalls.map((call) => call.usage.cacheReadInputTokens);
  let cacheBustTransitions = 0;
  for (let i = 1; i < toolHashes.length; i += 1) {
    if (toolHashes[i] !== toolHashes[i - 1]) cacheBustTransitions += 1;
  }

  const probeCRows = logRowsForProbe(logs, "C", (r) =>
    PROBE_C_PROMPTS.some((p) => (r.body.prompt ?? "").includes(p)),
  );
  const probeCCalls = trajectoryCallsForProbe(trajectories, "C", (c) =>
    PROBE_C_PROMPTS.some((p) => c.rawPrompt.includes(p)),
  );
  let spuriousTextSmallCalls: number;
  let spuriousEvaluators: string[];
  if (probeCRows.length > 0) {
    const replyRows = probeCRows.filter((row) => row.body.modelType === "useModel:TEXT_LARGE");
    const evalRows = probeCRows.filter((row) => {
      if (row.body.modelType !== "useModel:TEXT_SMALL") return false;
      if (replyRows.length === 0) return true;
      return replyRows.some((reply) => row.createdAt >= reply.createdAt && row.createdAt - reply.createdAt <= 2_000);
    });
    spuriousTextSmallCalls = evalRows.length;
    spuriousEvaluators = [
      ...new Set(
        evalRows
          .map((row) => row.body.evaluator ?? extractEvaluatorName(row.body.systemPrompt ?? ""))
          .filter((name) => name.length > 0),
      ),
    ];
  } else {
    const evalCalls = probeCCalls.filter((c) => c.phase === "EVALUATE");
    spuriousTextSmallCalls = evalCalls.length;
    spuriousEvaluators = [...new Set(evalCalls.map((c) => extractEvaluatorName(c.rawSystemPrompt)))];
  }

  const probeDRows = logRowsForProbe(logs, "D", (r) => (r.body.prompt ?? "").includes(PROBE_D_PROMPT))
    .toSorted((left, right) => left.createdAt - right.createdAt);
  const probeDCalls = trajectoryCallsForProbe(trajectories, "D", (c) => c.rawPrompt.includes(PROBE_D_PROMPT));
  let largeModelHops: number;
  let toolSequence: string[];
  let persistedToolRecordBytes: number;
  if (probeDRows.length > 0) {
    const large = probeDRows.filter((row) => row.body.modelType === "useModel:TEXT_LARGE");
    largeModelHops = large.length;
    toolSequence = large.flatMap((row) => row.body.called ?? []);
    persistedToolRecordBytes = probeDRows.reduce(
      (max, row) => Math.max(max, row.body.toolRecordBytes ?? extractToolMessageBytes(row.body.prompt ?? "")),
      0,
    );
  } else {
    const nonEval = probeDCalls.filter((c) => c.phase !== "EVALUATE" && c.phase !== "PRE_TURN");
    largeModelHops = nonEval.length;
    toolSequence = nonEval.flatMap((c) => c.called);
    persistedToolRecordBytes = nonEval.reduce(
      (max, c) => Math.max(max, extractToolMessageBytes(c.rawPrompt)),
      0,
    );
  }

  const probeERows = logRowsForProbe(logs, "E", (r) => (r.body.prompt ?? "").includes(PROBE_E_PROMPT));
  const probeECalls = trajectoryCallsForProbe(trajectories, "E", (c) => c.rawPrompt.includes(PROBE_E_PROMPT));
  let preTurnTextSmallCalls: number;
  let wastedPromptBytes: number;
  if (probeERows.length > 0) {
    const preTurn = probeERows.filter((row) => row.body.modelType === "useModel:TEXT_SMALL");
    preTurnTextSmallCalls = preTurn.length;
    wastedPromptBytes = preTurn.reduce(
      (sum, row) => sum + Buffer.byteLength(row.body.prompt ?? "", "utf8") + Buffer.byteLength(row.body.systemPrompt ?? "", "utf8"),
      0,
    );
  } else {
    const preTurn = probeECalls.filter((c) => c.phase === "PRE_TURN");
    preTurnTextSmallCalls = preTurn.length;
    wastedPromptBytes = preTurn.reduce((sum, c) => sum + c.promptBytes + c.systemPromptBytes, 0);
  }

  const probeFRows = logRowsForProbe(logs, "F", (r) => (r.body.prompt ?? "").includes("Retention probe turn"));
  const probeFCalls = trajectoryCallsForProbe(trajectories, "F", (c) => c.rawPrompt.includes("Retention probe turn"));
  let logRowCount: number;
  let totalLogBytes: number;
  if (probeFRows.length > 0 || logs.length > 0) {
    const scopeRows = probeFRows.length > 0 ? probeFRows : logs;
    logRowCount = scopeRows.length;
    totalLogBytes = scopeRows.reduce((sum, row) => sum + Buffer.byteLength(JSON.stringify(row), "utf8"), 0);
  } else {
    const scopeCalls = probeFCalls.length > 0 ? probeFCalls : allTrajectoryCalls;
    logRowCount = scopeCalls.length;
    totalLogBytes = scopeCalls.reduce((sum, call) => sum + Buffer.byteLength(JSON.stringify(call), "utf8"), 0);
  }
  const avgBytesPerTurn = logRowCount > 0 ? Math.round(totalLogBytes / logRowCount) : 0;
  const projectedMbPer100Turns = Number(((avgBytesPerTurn * 100) / (1024 * 1024)).toFixed(3));

  return {
    generatedAt: new Date().toISOString(),
    mode: meta.mode,
    model: meta.model,
    ...(meta.decisionProvider === undefined ? {} : { decisionProvider: meta.decisionProvider }),
    trajectoryCount: trajectories.length,
    totalCapturedCalls: allTrajectoryCalls.length,
    probeA: {
      turns: probeATurns,
      firstTurnBytes,
      lastTurnBytes,
      growthRatio,
      compactionFired,
      blindspotDetected,
    },
    probeB: {
      prompts: [...PROBE_B_PROMPTS],
      toolHashes,
      uniqueToolHashes: new Set(toolHashes).size,
      cacheBustTransitions,
      cacheReadTokensPerTurn,
    },
    probeC: {
      prompts: [...PROBE_C_PROMPTS],
      spuriousTextSmallCalls,
      spuriousEvaluators,
      windowMs: 2_000,
    },
    probeD: {
      prompt: PROBE_D_PROMPT,
      largeModelHops,
      toolSequence,
      persistedToolRecordBytes,
    },
    probeE: {
      prompt: PROBE_E_PROMPT,
      startView: "Calendar",
      preTurnTextSmallCalls,
      wastedPromptBytes,
    },
    probeF: {
      logRowCount,
      totalLogBytes,
      avgBytesPerTurn,
      projectedMbPer100Turns,
    },
  };
}

export function readDeviceLogRecordsFromJsonl(filePath: string): readonly DeviceLogRecord[] {
  if (!fs.existsSync(filePath)) return [];
  return fs
    .readFileSync(filePath, "utf8")
    .split("\n")
    .flatMap((line) => {
      const trimmed = line.trim();
      if (trimmed.length === 0) return [];
      try {
        const parsed = JSON.parse(trimmed) as DeviceLogRecord;
        return typeof parsed.collection === "string" && typeof parsed.body === "object" && parsed.body !== null
          ? [parsed]
          : [];
      } catch {
        return [];
      }
    });
}

async function postChatCompletion(
  origin: string,
  key: string,
  payload: {
    readonly model: string;
    readonly messages: readonly { readonly role: string; readonly content: string }[];
    readonly tools?: readonly { readonly type: "function"; readonly function: { readonly name: string; readonly description: string } }[];
  },
): Promise<{ readonly usage?: DeviceLogBody["usage"]; readonly replyText: string; readonly called: readonly string[] }> {
  const response = await fetch(`${origin}/v1/chat/completions`, {
    method: "POST",
    headers: {
      authorization: `Bearer ${key}`,
      "content-type": "application/json",
    },
    body: JSON.stringify({ ...payload, stream: false }),
  });
  if (!response.ok) {
    throw new Error(`Provider chat completion failed with HTTP ${response.status}`);
  }
  const data = (await response.json()) as {
    readonly usage?: DeviceLogBody["usage"];
    readonly choices?: readonly {
      readonly message?: {
        readonly content?: string | null;
        readonly tool_calls?: readonly { readonly function?: { readonly name?: string } }[];
      };
    }[];
  };
  const msg = data.choices?.[0]?.message;
  const called = (msg?.tool_calls ?? [])
    .map((tc) => tc.function?.name)
    .filter((name): name is string => typeof name === "string");
  return {
    usage: data.usage,
    replyText: msg?.content ?? "",
    called,
  };
}

async function fetchJson<T>(url: string, headers: Record<string, string> = {}): Promise<T> {
  const res = await fetch(url, { headers });
  if (!res.ok) throw new Error(`GET ${url} failed with HTTP ${res.status}`);
  return (await res.json()) as T;
}

async function startNamedTrajectory(origin: string, id: string): Promise<void> {
  const res = await fetch(`${origin.replace(/\/+$/, "")}/api/trajectories/start`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ id }),
  });
  if (!res.ok) {
    throw new Error(`POST ${origin}/api/trajectories/start failed with HTTP ${res.status}`);
  }
}

async function sendLiveAgentTurn(
  agentOrigin: string,
  conversationId: string,
  text: string,
  view: string,
  token?: string,
): Promise<void> {
  const headers: Record<string, string> = {
    "content-type": "application/json",
    ...(token === undefined ? {} : { authorization: `Bearer ${token}` }),
  };
  const res = await fetch(`${agentOrigin.replace(/\/+$/, "")}/api/conversations/${encodeURIComponent(conversationId)}/messages`, {
    method: "POST",
    headers,
    body: JSON.stringify({
      text,
      metadata: {
        observation: {
          view,
          sensitive: false,
        },
      },
    }),
  });
  if (!res.ok) {
    throw new Error(`POST /api/conversations/${conversationId}/messages failed with HTTP ${res.status}`);
  }
}

async function createLiveConversation(agentOrigin: string, title: string, token?: string): Promise<string> {
  const headers: Record<string, string> = {
    "content-type": "application/json",
    ...(token === undefined ? {} : { authorization: `Bearer ${token}` }),
  };
  const res = await fetch(`${agentOrigin.replace(/\/+$/, "")}/api/conversations`, {
    method: "POST",
    headers,
    body: JSON.stringify({ title }),
  });
  if (!res.ok) {
    throw new Error(`POST /api/conversations failed with HTTP ${res.status}`);
  }
  const body = (await res.json()) as { readonly id?: string; readonly conversation?: { readonly id?: string } };
  const id = body.id ?? body.conversation?.id;
  if (typeof id !== "string" || id.length === 0) {
    throw new Error("POST /api/conversations did not return a conversation id.");
  }
  return id;
}

const BASE_TOOLS = [
  { type: "function" as const, function: { name: "CLOCK_TIMER", description: "Start or stop a countdown timer." } },
  { type: "function" as const, function: { name: "VIEWS", description: "Switch foreground Alpha OS view." } },
  { type: "function" as const, function: { name: "tool_search", description: "Search deferred app tools." } },
  { type: "function" as const, function: { name: "run_action", description: "Invoke a discovered deferred tool." } },
];

const SCREEN_MUTATED_TOOLS = [
  ...BASE_TOOLS,
  { type: "function" as const, function: { name: "PROPOSE_DEVICE_ACTION", description: "Dynamic screen-turn control tool injected by pre_model hook." } },
];

async function runLoopbackProbes(options: AuditProbeOptions): Promise<AuditProbeReport> {
  const key = "audit-loopback-key";
  const model = options.model ?? scriptedModel;
  const trajectories = new DevTrajectoryStore();
  const provider = await startProvider(key, undefined, undefined, undefined, undefined, trajectories);
  const logRows: DeviceLogRecord[] = [];
  let rowSeq = 0;

  const pushLog = (body: DeviceLogBody, createdAt = Date.now()) => {
    rowSeq += 1;
    logRows.push({
      id: `log-${rowSeq}`,
      collection: "logs",
      createdAt,
      body,
    });
  };

  try {
    const systemPrompt = "You are Alpha, the resident phone assistant. Follow deterministic safety and privacy rules.";

    await startNamedTrajectory(provider.origin, "probe-A");
    const historyA: { role: string; content: string }[] = [{ role: "system", content: systemPrompt }];
    for (let i = 0; i < PROBE_A_VIEWS.length; i += 1) {
      const view = PROBE_A_VIEWS[i];
      const screenDump = `${STATIC_SCREEN_NOTE_SENTINEL} Current foreground screen context [${view}] visible=${"x".repeat(420)} location=SanFrancisco chatHeight=720`;
      historyA.push({ role: "user", content: `Turn ${i + 1} on ${view}\n${screenDump}` });
      const res = await postChatCompletion(provider.origin, key, { model, messages: historyA, tools: BASE_TOOLS });
      historyA.push({ role: "assistant", content: res.replyText });
      pushLog({
        probeId: "A",
        turnIndex: i + 1,
        screenView: view,
        modelType: "useModel:TEXT_LARGE",
        systemPrompt,
        prompt: JSON.stringify(historyA),
        tools: BASE_TOOLS,
        usage: { ...res.usage, cacheReadInputTokens: i === 0 ? 0 : 120 },
        historyCompacted: false,
        executionTime: 18,
      });
    }

    await startNamedTrajectory(provider.origin, "probe-B");
    const probeBToolSets = [BASE_TOOLS, SCREEN_MUTATED_TOOLS, BASE_TOOLS] as const;
    for (let i = 0; i < PROBE_B_PROMPTS.length; i += 1) {
      const promptText = PROBE_B_PROMPTS[i];
      const tools = probeBToolSets[i];
      const msgs = [
        { role: "system", content: systemPrompt },
        { role: "user", content: promptText },
      ];
      const res = await postChatCompletion(provider.origin, key, { model, messages: msgs, tools });
      pushLog({
        probeId: "B",
        turnIndex: i + 1,
        screenView: "Home",
        modelType: "useModel:TEXT_LARGE",
        systemPrompt,
        prompt: JSON.stringify(msgs),
        tools,
        usage: { ...res.usage, cacheReadInputTokens: i === 0 ? 600 : 0 },
        executionTime: 14,
      });
    }

    await startNamedTrajectory(provider.origin, "probe-C");
    for (let i = 0; i < PROBE_C_PROMPTS.length; i += 1) {
      const promptText = PROBE_C_PROMPTS[i];
      const now = Date.now();
      const msgs = [
        { role: "system", content: systemPrompt },
        { role: "user", content: promptText },
      ];
      const res = await postChatCompletion(provider.origin, key, { model, messages: msgs, tools: BASE_TOOLS });
      pushLog({
        probeId: "C",
        turnIndex: i + 1,
        modelType: "useModel:TEXT_LARGE",
        systemPrompt,
        prompt: JSON.stringify(msgs),
        tools: BASE_TOOLS,
        usage: res.usage,
        executionTime: 12,
      }, now);
      const evalName = i === 0 ? "PERSONAL_ASSISTANT_OWNER_TRAVEL" : "PERSONAL_ASSISTANT_OWNER_TIMEZONE";
      const evalSystem = `Post-turn evaluator ${evalName}`;
      const evalMsgs = [
        { role: "system", content: evalSystem },
        { role: "user", content: `Evaluate travel/timezone update for: ${promptText}` },
      ];
      const evalRes = await postChatCompletion(provider.origin, key, { model, messages: evalMsgs });
      pushLog({
        probeId: "C",
        turnIndex: i + 1,
        modelType: "useModel:TEXT_SMALL",
        evaluator: evalName,
        systemPrompt: evalSystem,
        prompt: JSON.stringify(evalMsgs),
        usage: evalRes.usage,
        executionTime: 9,
      }, now + 250);
    }

    await startNamedTrajectory(provider.origin, "probe-D");
    const hopSteps: readonly { readonly called: readonly string[]; readonly toolResult?: string }[] = [
      { called: ["tool_search"] },
      { called: ["run_action"], toolResult: JSON.stringify({ tools: ["SLACK_READ_MESSAGES"], schema: "s".repeat(900) }) },
      { called: [], toolResult: JSON.stringify({ messages: [{ channel: "#eng", text: "Tests are green." }] }) },
    ];
    const msgsD: { role: string; content: string }[] = [
      { role: "system", content: systemPrompt },
      { role: "user", content: PROBE_D_PROMPT },
    ];
    for (let i = 0; i < hopSteps.length; i += 1) {
      const step = hopSteps[i];
      if (step.toolResult !== undefined) {
        msgsD.push({ role: "tool", content: step.toolResult });
      }
      const res = await postChatCompletion(provider.origin, key, { model, messages: msgsD, tools: BASE_TOOLS });
      pushLog({
        probeId: "D",
        turnIndex: i + 1,
        modelType: "useModel:TEXT_LARGE",
        systemPrompt,
        prompt: JSON.stringify(msgsD),
        tools: BASE_TOOLS,
        called: step.called,
        toolRecordBytes: step.toolResult === undefined ? 0 : Buffer.byteLength(step.toolResult, "utf8"),
        usage: res.usage,
        executionTime: 16,
      });
    }

    await startNamedTrajectory(provider.origin, "probe-E");
    const agendaSystem = "Calendar agenda pre-turn classifier: determine if turn needs calendar_read_day.";
    const agendaMsgs = [
      { role: "system", content: agendaSystem },
      { role: "user", content: `Foreground view=Calendar. User prompt: ${PROBE_E_PROMPT}` },
    ];
    const agendaRes = await postChatCompletion(provider.origin, key, { model, messages: agendaMsgs });
    pushLog({
      probeId: "E",
      turnIndex: 1,
      screenView: "Calendar",
      modelType: "useModel:TEXT_SMALL",
      systemPrompt: agendaSystem,
      prompt: JSON.stringify(agendaMsgs),
      usage: agendaRes.usage,
      executionTime: 8,
    });
    const timerMsgs = [
      { role: "system", content: systemPrompt },
      { role: "user", content: PROBE_E_PROMPT },
    ];
    const timerRes = await postChatCompletion(provider.origin, key, { model, messages: timerMsgs, tools: BASE_TOOLS });
    pushLog({
      probeId: "E",
      turnIndex: 2,
      screenView: "Calendar",
      modelType: "useModel:TEXT_LARGE",
      systemPrompt,
      prompt: JSON.stringify(timerMsgs),
      tools: BASE_TOOLS,
      called: ["CLOCK_TIMER"],
      usage: timerRes.usage,
      executionTime: 15,
    });

    await startNamedTrajectory(provider.origin, "probe-F");
    for (let i = 1; i <= 10; i += 1) {
      const msgsF = [
        { role: "system", content: systemPrompt },
        { role: "user", content: `Retention probe turn ${i}: ${"payload ".repeat(35)}` },
      ];
      const res = await postChatCompletion(provider.origin, key, { model, messages: msgsF, tools: BASE_TOOLS });
      pushLog({
        probeId: "F",
        turnIndex: i,
        modelType: "useModel:TEXT_LARGE",
        systemPrompt,
        prompt: JSON.stringify(msgsF),
        tools: BASE_TOOLS,
        usage: res.usage,
        response: res.replyText,
        executionTime: 11,
      });
    }

    const fetched = await fetchJson<{ readonly trajectories: readonly DevTrajectoryRecord[] }>(
      `${provider.origin}/api/trajectories`,
    );
    return analyzeDeviceLogRecords(logRows, fetched.trajectories, {
      mode: "loopback",
      model,
      decisionProvider: options.decisionProvider,
    });
  } finally {
    await provider.stop();
  }
}

async function runLiveProbes(options: AuditProbeOptions): Promise<AuditProbeReport> {
  const model = options.model ?? process.env.ALPHA_DEV_MODEL ?? "live";

  if (options.agentOrigin !== undefined) {
    const startProbe = async (probeId: string) => {
      if (options.providerOrigin !== undefined) {
        await startNamedTrajectory(options.providerOrigin, `probe-${probeId}`);
      }
    };

    await startProbe("A");
    const convA = await createLiveConversation(options.agentOrigin, "audit-probe-A", options.agentToken);
    for (let i = 0; i < PROBE_A_VIEWS.length; i += 1) {
      const view = PROBE_A_VIEWS[i];
      await sendLiveAgentTurn(options.agentOrigin, convA, `Turn ${i + 1} on ${view}`, view, options.agentToken);
    }

    await startProbe("B");
    const convB = await createLiveConversation(options.agentOrigin, "audit-probe-B", options.agentToken);
    for (const prompt of PROBE_B_PROMPTS) {
      await sendLiveAgentTurn(options.agentOrigin, convB, prompt, "Home", options.agentToken);
    }

    await startProbe("C");
    const convC = await createLiveConversation(options.agentOrigin, "audit-probe-C", options.agentToken);
    for (const prompt of PROBE_C_PROMPTS) {
      await sendLiveAgentTurn(options.agentOrigin, convC, prompt, "Home", options.agentToken);
    }

    await startProbe("D");
    const convD = await createLiveConversation(options.agentOrigin, "audit-probe-D", options.agentToken);
    await sendLiveAgentTurn(options.agentOrigin, convD, PROBE_D_PROMPT, "Home", options.agentToken);

    await startProbe("E");
    const convE = await createLiveConversation(options.agentOrigin, "audit-probe-E", options.agentToken);
    await sendLiveAgentTurn(options.agentOrigin, convE, PROBE_E_PROMPT, "Calendar", options.agentToken);

    await startProbe("F");
    const convF = await createLiveConversation(options.agentOrigin, "audit-probe-F", options.agentToken);
    for (let i = 1; i <= 10; i += 1) {
      await sendLiveAgentTurn(options.agentOrigin, convF, `Retention probe turn ${i}`, "Home", options.agentToken);
    }
  }

  let rows: readonly DeviceLogRecord[] = [];
  let trajectories: readonly DevTrajectoryRecord[] = [];

  if (options.stateDir !== undefined) {
    const logCandidates = [
      path.join(options.stateDir, "device-logs.jsonl"),
      path.join(options.stateDir, "logs.jsonl"),
    ];
    for (const candidate of logCandidates) {
      if (fs.existsSync(candidate)) {
        rows = readDeviceLogRecordsFromJsonl(candidate);
        break;
      }
    }
    const trajCandidates = [
      path.join(options.stateDir, "trajectories.jsonl"),
      path.join(options.stateDir, "harness", "trajectories.jsonl"),
    ];
    for (const candidate of trajCandidates) {
      if (fs.existsSync(candidate)) {
        trajectories = readTrajectoriesFromJsonl(candidate);
        break;
      }
    }
  }

  if (options.providerOrigin !== undefined) {
    const fetched = await fetchJson<{ readonly trajectories: readonly DevTrajectoryRecord[] }>(
      `${options.providerOrigin.replace(/\/+$/, "")}/api/trajectories`,
    );
    trajectories = fetched.trajectories;
  } else if (trajectories.length === 0 && options.agentOrigin !== undefined) {
    const headers: Record<string, string> =
      options.agentToken === undefined ? {} : { authorization: `Bearer ${options.agentToken}` };
    const fetched = await fetchJson<{ readonly trajectories: readonly DevTrajectoryRecord[] }>(
      `${options.agentOrigin.replace(/\/+$/, "")}/api/trajectories`,
      headers,
    );
    trajectories = fetched.trajectories;
  }

  return analyzeDeviceLogRecords(rows, trajectories, {
    mode: "live",
    model,
    decisionProvider: options.decisionProvider,
  });
}

export async function runAuditProbes(options: AuditProbeOptions = {}): Promise<AuditProbeReport> {
  const mode: AuditMode = options.mode ?? "loopback";
  return mode === "live" ? runLiveProbes(options) : runLoopbackProbes(options);
}

export function formatAuditProbeMarkdown(report: AuditProbeReport): string {
  const lines: string[] = [
    `# Alpha Live Dev-Mode Trajectory & Raw-Input Probe Report (${report.mode}, model=${report.model}${report.decisionProvider === undefined ? "" : `, decision=${report.decisionProvider}`})`,
    "",
    `- Captured trajectories: ${report.trajectoryCount}`,
    `- Total captured model calls: ${report.totalCapturedCalls}`,
    "",
    "| Probe | Target Metric | Observed Value | Finding |",
    "| --- | --- | --- | --- |",
    `| Probe A | wireText O(N) prompt growth (6 views) | ${report.probeA.firstTurnBytes}B -> ${report.probeA.lastTurnBytes}B (${report.probeA.growthRatio}x), compacted=${String(report.probeA.compactionFired)} | ${report.probeA.blindspotDetected ? "BLINDSPOT_DETECTED" : "BOUNDED"} |`,
    `| Probe B | pre_model tool-hash stability (3 Home turns) | ${report.probeB.uniqueToolHashes} unique hashes, ${report.probeB.cacheBustTransitions} bust transitions | ${report.probeB.cacheBustTransitions > 0 ? "CACHE_THRASH" : "PREFIX_STABLE"} |`,
    `| Probe C | Stage 3 evaluator false positives (2s window) | ${report.probeC.spuriousTextSmallCalls} TEXT_SMALL calls (${report.probeC.spuriousEvaluators.join(", ") || "none"}) | ${report.probeC.spuriousTextSmallCalls > 0 ? "SPURIOUS_EVALUATORS" : "CLEAN"} |`,
    `| Probe D | Deferred 3-hop tax (Slack read) | ${report.probeD.largeModelHops} TEXT_LARGE hops (${report.probeD.toolSequence.join(" -> ") || "direct"}), toolRecord=${report.probeD.persistedToolRecordBytes}B | ${report.probeD.largeModelHops >= 3 ? "THREE_HOP_TAX" : "COMPACT"} |`,
    `| Probe E | Calendar pre-turn TEXT_SMALL waste | ${report.probeE.preTurnTextSmallCalls} pre-turn calls, ${report.probeE.wastedPromptBytes}B wasted | ${report.probeE.preTurnTextSmallCalls > 0 ? "WASTED_PRE_TURN" : "CLEAN"} |`,
    `| Probe F | Stage 4 logs growth (${report.probeF.logRowCount} rows) | ${report.probeF.totalLogBytes}B total (${report.probeF.avgBytesPerTurn}B/turn, ~${report.probeF.projectedMbPer100Turns} MB / 100 turns) | RETENTION_AUDIT |`,
  ];
  return lines.join("\n");
}

export function parseAuditProbeArgs(argv: readonly string[]): AuditProbeOptions {
  const flag = (name: string): string | undefined => {
    const idx = argv.indexOf(name);
    return idx >= 0 ? argv[idx + 1] : undefined;
  };
  const modeRaw = flag("--mode");
  const mode: AuditMode = modeRaw === "live" ? "live" : "loopback";
  const decisionRaw = flag("--decision-provider");
  const decisionProvider: DecisionProviderOption | undefined =
    decisionRaw === "clef-2" || decisionRaw === "clef-flash" || decisionRaw === "clef-omni" || decisionRaw === "jev"
      ? decisionRaw
      : undefined;
  return {
    mode,
    ...(flag("--state") === undefined ? {} : { stateDir: flag("--state") }),
    ...(flag("--agent-origin") === undefined ? {} : { agentOrigin: flag("--agent-origin") }),
    ...(flag("--agent-token") === undefined ? {} : { agentToken: flag("--agent-token") }),
    ...(flag("--provider-origin") === undefined ? {} : { providerOrigin: flag("--provider-origin") }),
    ...(flag("--model") === undefined ? {} : { model: flag("--model") }),
    ...(decisionProvider === undefined ? {} : { decisionProvider }),
    json: argv.includes("--json"),
  };
}

async function main(): Promise<void> {
  const options = parseAuditProbeArgs(process.argv.slice(2));
  const report = await runAuditProbes(options);
  if (options.json === true) {
    process.stdout.write(`${JSON.stringify(report, null, 2)}\n`);
  } else {
    process.stdout.write(`${formatAuditProbeMarkdown(report)}\n`);
  }
}

const isEntrypoint = process.argv[1] !== undefined && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (isEntrypoint) {
  void main();
}
