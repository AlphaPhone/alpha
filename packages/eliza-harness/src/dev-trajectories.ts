import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { Option, Schema } from "effect";

export const DEV_TRAJECTORY_PLUGIN_ID = "@elizaos/plugin-trajectory-logger" as const;

const phaseSchema = Schema.Literals(["HANDLE", "PLAN", "ACTION", "EVALUATE", "PRE_TURN"]);
export type TrajectoryPhase = typeof phaseSchema.Type;

const usageSchema = Schema.Struct({
  promptTokens: Schema.Number,
  completionTokens: Schema.Number,
  cacheReadInputTokens: Schema.Number,
});
export type DevTrajectoryUsage = typeof usageSchema.Type;

const callSchema = Schema.Struct({
  id: Schema.String,
  trajectoryId: Schema.String,
  phase: phaseSchema,
  model: Schema.String,
  startedAt: Schema.Number,
  executionTimeMs: Schema.Number,
  systemPromptBytes: Schema.Number,
  promptBytes: Schema.Number,
  messagesCount: Schema.Number,
  toolNames: Schema.Array(Schema.String),
  toolsBytes: Schema.Number,
  toolsSha256: Schema.String,
  called: Schema.Array(Schema.String),
  usage: usageSchema,
  rawSystemPrompt: Schema.String,
  rawPrompt: Schema.String,
});
export type DevTrajectoryCall = typeof callSchema.Type;
const decodeCall = Schema.decodeUnknownOption(Schema.fromJsonString(callSchema));

export interface DevTrajectoryRecord {
  readonly id: string;
  readonly startedAt: number;
  readonly updatedAt: number;
  readonly phases: readonly TrajectoryPhase[];
  readonly calls: readonly DevTrajectoryCall[];
  readonly totalPromptBytes: number;
  readonly totalPromptTokens: number;
  readonly totalCompletionTokens: number;
  readonly totalCacheReadTokens: number;
  readonly uniqueToolsHashes: readonly string[];
}

export interface PolicyWithPlugins {
  readonly plugins?: {
    readonly load?: readonly string[];
    readonly [key: string]: unknown;
  };
  readonly [key: string]: unknown;
}

export function isDevTrajectoriesEnabled(
  env: Readonly<Record<string, string | undefined>> = process.env,
): boolean {
  if (env.NODE_ENV === "production") return false;
  const raw = (env.ALPHA_DEV_TRAJECTORIES ?? "").trim().toLowerCase();
  return raw === "1" || raw === "true" || raw === "yes";
}

export function withDevTrajectoryPolicy<T extends PolicyWithPlugins>(policy: T, enabled: boolean): T {
  if (!enabled) return policy;
  const rawLoad = policy.plugins?.load;
  const currentLoad: readonly string[] = Array.isArray(rawLoad)
    ? rawLoad.filter((item): item is string => typeof item === "string")
    : [];
  if (currentLoad.includes(DEV_TRAJECTORY_PLUGIN_ID)) return policy;
  return {
    ...policy,
    plugins: {
      ...(policy.plugins ?? {}),
      load: [...currentLoad, DEV_TRAJECTORY_PLUGIN_ID],
    },
  };
}

export function sha256Hex(input: string): string {
  return createHash("sha256").update(input).digest("hex");
}

export function inferTrajectoryPhase(
  systemPrompt: string,
  messages: readonly { readonly role: string; readonly content?: unknown }[],
  toolsCount: number,
  called: readonly string[],
): TrajectoryPhase {
  const sysLower = systemPrompt.toLowerCase();
  if (sysLower.includes("evaluator") || sysLower.includes("owner_travel") || sysLower.includes("owner_timezone")) {
    return "EVALUATE";
  }
  if (sysLower.includes("calendar agenda") || sysLower.includes("pre-turn") || sysLower.includes("classify whether")) {
    return "PRE_TURN";
  }
  if (called.length > 0) return "PLAN";
  if (messages.some((m) => m.role === "tool")) return "ACTION";
  return toolsCount > 0 ? "HANDLE" : "EVALUATE";
}

export function extractTrajectoryUsage(raw: unknown): DevTrajectoryUsage {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) {
    return { promptTokens: 0, completionTokens: 0, cacheReadInputTokens: 0 };
  }
  const obj = raw as Record<string, unknown>;
  const num = (value: unknown): number =>
    typeof value === "number" && Number.isFinite(value) && value >= 0 ? Math.round(value) : 0;
  const details = typeof obj.prompt_tokens_details === "object" && obj.prompt_tokens_details !== null
    ? (obj.prompt_tokens_details as Record<string, unknown>)
    : undefined;
  return {
    promptTokens: num(obj.prompt_tokens) || num(obj.input_tokens),
    completionTokens: num(obj.completion_tokens) || num(obj.output_tokens),
    cacheReadInputTokens:
      num(details?.cached_tokens) ||
      num(obj.cache_read_input_tokens) ||
      num(obj.cached_tokens),
  };
}

function summarizeTrajectory(id: string, calls: readonly DevTrajectoryCall[]): DevTrajectoryRecord {
  const phases = [...new Set(calls.map((c) => c.phase))];
  const uniqueToolsHashes = [...new Set(calls.map((c) => c.toolsSha256))];
  return {
    id,
    startedAt: calls[0]?.startedAt ?? 0,
    updatedAt: calls[calls.length - 1]?.startedAt ?? 0,
    phases,
    calls,
    totalPromptBytes: calls.reduce((sum, c) => sum + c.promptBytes, 0),
    totalPromptTokens: calls.reduce((sum, c) => sum + c.usage.promptTokens, 0),
    totalCompletionTokens: calls.reduce((sum, c) => sum + c.usage.completionTokens, 0),
    totalCacheReadTokens: calls.reduce((sum, c) => sum + c.usage.cacheReadInputTokens, 0),
    uniqueToolsHashes,
  };
}

function appendPrivateCall(file: string, call: DevTrajectoryCall): void {
  fs.mkdirSync(path.dirname(file), { recursive: true, mode: 0o700 });
  const { O_CREAT, O_APPEND, O_WRONLY, O_NOFOLLOW, O_NONBLOCK } = fs.constants;
  const fd = fs.openSync(file, O_CREAT | O_APPEND | O_WRONLY | O_NOFOLLOW | O_NONBLOCK, 0o600);
  try {
    const stat = fs.fstatSync(fd);
    if (!stat.isFile() || stat.nlink !== 1) throw new Error("A trajectory log must be a private file.");
    fs.fchmodSync(fd, 0o600);
    fs.appendFileSync(fd, JSON.stringify(call) + "\n");
  } finally {
    fs.closeSync(fd);
  }
}

export class DevTrajectoryStore {
  private readonly records = new Map<string, DevTrajectoryCall[]>();
  private readonly order: string[] = [];
  private currentId: string | undefined;
  private callCounter = 0;
  private readonly maxTrajectories: number;
  private readonly persistPath?: string;

  constructor(options: { readonly maxTrajectories?: number; readonly persistPath?: string } = {}) {
    this.maxTrajectories = Math.max(1, options.maxTrajectories ?? 200);
    this.persistPath = options.persistPath;
  }

  startTrajectory(explicitId?: string): string {
    const id = explicitId ?? `traj-${Date.now()}-${this.order.length + 1}`;
    if (!this.records.has(id)) {
      this.records.set(id, []);
      this.order.push(id);
      if (this.order.length > this.maxTrajectories) {
        const evicted = this.order.shift();
        if (evicted !== undefined) this.records.delete(evicted);
      }
    }
    this.currentId = id;
    return id;
  }

  recordModelCall(input: {
    readonly trajectoryId?: string;
    readonly model: string;
    readonly startedAt: number;
    readonly executionTimeMs: number;
    readonly systemPrompt: string;
    readonly messages: readonly { readonly role: string; readonly content?: unknown }[];
    readonly tools: readonly { readonly function?: { readonly name?: string } }[];
    readonly called: readonly string[];
    readonly usage?: unknown;
    readonly phase?: TrajectoryPhase;
  }): DevTrajectoryCall {
    const trajectoryId = input.trajectoryId ?? this.currentId ?? this.startTrajectory();
    if (!this.records.has(trajectoryId)) {
      this.startTrajectory(trajectoryId);
    }
    const rawPrompt = JSON.stringify(input.messages);
    const toolsJson = JSON.stringify(input.tools);
    const toolNames = input.tools
      .map((tool) => tool.function?.name)
      .filter((name): name is string => typeof name === "string" && name.length > 0);
    const phase = input.phase ?? inferTrajectoryPhase(input.systemPrompt, input.messages, input.tools.length, input.called);
    this.callCounter += 1;
    const entry: DevTrajectoryCall = {
      id: `call-${this.callCounter}`,
      trajectoryId,
      phase,
      model: input.model,
      startedAt: input.startedAt,
      executionTimeMs: Math.max(0, Math.round(input.executionTimeMs)),
      systemPromptBytes: Buffer.byteLength(input.systemPrompt, "utf8"),
      promptBytes: Buffer.byteLength(rawPrompt, "utf8"),
      messagesCount: input.messages.length,
      toolNames,
      toolsBytes: Buffer.byteLength(toolsJson, "utf8"),
      toolsSha256: sha256Hex(toolsJson),
      called: [...input.called],
      usage: extractTrajectoryUsage(input.usage),
      rawSystemPrompt: input.systemPrompt,
      rawPrompt,
    };
    this.records.get(trajectoryId)?.push(entry);
    this.currentId = trajectoryId;
    if (this.persistPath !== undefined) appendPrivateCall(this.persistPath, entry);
    return entry;
  }

  list(): readonly DevTrajectoryRecord[] {
    return this.order.flatMap((id) => {
      const calls = this.records.get(id);
      return calls === undefined ? [] : [summarizeTrajectory(id, calls)];
    });
  }

  current(): DevTrajectoryRecord | null {
    if (this.currentId === undefined) return null;
    const calls = this.records.get(this.currentId);
    return calls === undefined ? null : summarizeTrajectory(this.currentId, calls);
  }

  get(id: string): DevTrajectoryRecord | null {
    const calls = this.records.get(id);
    return calls === undefined ? null : summarizeTrajectory(id, calls);
  }
}

export interface TrajectoryHttpAnswer {
  readonly status: number;
  readonly body: unknown;
}

export function handleTrajectoryRoute(
  method: string,
  pathname: string,
  store: DevTrajectoryStore,
  body?: Readonly<Record<string, unknown>>,
): TrajectoryHttpAnswer | undefined {
  if (pathname !== "/api/trajectories" && !pathname.startsWith("/api/trajectories/")) {
    return undefined;
  }
  if (method === "POST" && pathname === "/api/trajectories/start") {
    const requestedId = typeof body?.id === "string" && body.id.trim().length > 0 ? body.id.trim() : undefined;
    const id = store.startTrajectory(requestedId);
    return { status: 200, body: { id } };
  }
  if (method !== "GET") {
    return { status: 405, body: { error: "method_not_allowed" } };
  }
  if (pathname === "/api/trajectories") {
    const trajectories = store.list();
    return { status: 200, body: { trajectories, total: trajectories.length } };
  }
  if (pathname === "/api/trajectories/current") {
    return { status: 200, body: { trajectory: store.current() } };
  }
  let id: string;
  try {
    id = decodeURIComponent(pathname.slice("/api/trajectories/".length));
  } catch {
    return { status: 400, body: { error: "invalid_trajectory_id" } };
  }
  if (id.length === 0 || id.includes("/")) {
    return { status: 404, body: { error: "not_found" } };
  }
  const trajectory = store.get(id);
  if (trajectory === null) {
    return { status: 404, body: { error: "trajectory_not_found" } };
  }
  return { status: 200, body: { trajectory } };
}

export function readTrajectoriesFromJsonl(filePath: string): readonly DevTrajectoryRecord[] {
  if (!fs.existsSync(filePath)) return [];
  const grouped = new Map<string, DevTrajectoryCall[]>();
  for (const line of fs.readFileSync(filePath, "utf8").split("\n")) {
    const parsed = decodeCall(line);
    if (Option.isNone(parsed)) continue;
    const call = parsed.value;
    const calls = grouped.get(call.trajectoryId);
    if (calls === undefined) grouped.set(call.trajectoryId, [call]);
    else calls.push(call);
  }
  return Array.from(grouped, ([id, calls]) => summarizeTrajectory(id, calls));
}
