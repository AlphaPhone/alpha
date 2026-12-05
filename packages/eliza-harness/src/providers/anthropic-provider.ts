import type { IncomingHttpHeaders, ServerResponse } from "node:http";
import {
  type EmulatorContext,
  type FaultRule,
  type ParsedRequest,
  asBoolean,
  asNumber,
  asRecord,
  asString,
  createEmulatorServer,
  randomToken,
  sendJson,
} from "vibestack/emulate";

function asArray(value: unknown): unknown[] | undefined {
  return Array.isArray(value) ? value : undefined;
}

/** Default `anthropic-version` header accepted by the Anthropic Messages API. */
export const DEFAULT_ANTHROPIC_VERSION = "2023-06-01";

/** Anthropic model metadata returned by `GET /v1/models` and `GET /v1/models/:id`. */
export interface AnthropicModel {
  readonly id: string;
  readonly type: "model";
  readonly display_name: string;
  readonly created_at: string;
}

/** Seeded Claude models advertised by the local Anthropic emulator. */
export const DEFAULT_ANTHROPIC_MODELS: readonly AnthropicModel[] = [
  {
    id: "claude-sonnet-4-6",
    type: "model",
    display_name: "Claude Sonnet 4.6",
    created_at: "2026-02-17T00:00:00Z",
  },
  {
    id: "claude-opus-4-6",
    type: "model",
    display_name: "Claude Opus 4.6",
    created_at: "2026-02-05T00:00:00Z",
  },
  {
    id: "claude-haiku-4-5-20251001",
    type: "model",
    display_name: "Claude Haiku 4.5",
    created_at: "2025-10-01T00:00:00Z",
  },
];

/** Content block returned inside an Anthropic Messages response. */
export type AnthropicContentBlock =
  | { readonly type: "text"; readonly text: string }
  | {
      readonly type: "tool_use";
      readonly id: string;
      readonly name: string;
      readonly input: Record<string, unknown>;
    };

/** Scripted turn queued via `POST /__control/script` or `defaultReplies`. */
export type AnthropicScriptedReply =
  | { readonly kind: "text"; readonly text: string; readonly stopReason?: "end_turn" | "max_tokens" }
  | {
      readonly kind: "tool_use";
      readonly id?: string;
      readonly name: string;
      readonly input: Record<string, unknown>;
      readonly text?: string;
    }
  | {
      readonly kind: "blocks";
      readonly content: readonly AnthropicContentBlock[];
      readonly stopReason?: "end_turn" | "tool_use" | "max_tokens";
    }
  | {
      readonly kind: "error";
      readonly status: number;
      readonly errorType: string;
      readonly message: string;
      readonly retryAfter?: number;
    };

/** Recorded `POST /v1/messages` request held in emulator state for inspection. */
export interface RecordedAnthropicMessage {
  readonly seq: number;
  readonly id: string;
  readonly model: string;
  readonly stream: boolean;
  readonly maxTokens: number;
  readonly system?: string;
  readonly messageCount: number;
  readonly toolNames: readonly string[];
  readonly lastUserText: string;
  readonly stopReason: string;
}

/** Startup configuration for {@link startAnthropicProvider}. */
export interface AnthropicProviderOptions {
  readonly port?: number;
  readonly stateFile?: string;
  readonly apiKey?: string;
  readonly models?: readonly AnthropicModel[];
  readonly defaultReplies?: readonly AnthropicScriptedReply[];
}

/** Running loopback Anthropic Messages API emulator handle. */
export interface RunningAnthropicProvider {
  readonly origin: string;
  readonly port: number;
  readonly apiKey: string;
  stop(): Promise<void>;
}

interface AnthropicState {
  seq: number;
  readonly models: AnthropicModel[];
  readonly queue: AnthropicScriptedReply[];
  readonly recorded: RecordedAnthropicMessage[];
}

const MAX_RECORDED = 200;

function sendAnthropicError(
  res: ServerResponse,
  status: number,
  errorType: string,
  message: string,
  retryAfter?: number,
): void {
  const headers: Record<string, string> = {};
  if (retryAfter !== undefined && Number.isFinite(retryAfter) && retryAfter >= 0) {
    headers["retry-after"] = String(Math.ceil(retryAfter));
  }
  sendJson(
    res,
    status,
    { type: "error", error: { type: errorType, message } },
    headers,
  );
}

function defaultAnthropicFaultBody(fault: FaultRule): unknown {
  if (fault.status === 429) {
    return {
      type: "error",
      error: { type: "rate_limit_error", message: "Number of request tokens has exceeded your per-minute rate limit." },
    };
  }
  if (fault.status === 529) {
    return {
      type: "error",
      error: { type: "overloaded_error", message: "Anthropic API is temporarily overloaded." },
    };
  }
  if (fault.status === 401) {
    return {
      type: "error",
      error: { type: "authentication_error", message: "Invalid x-api-key header." },
    };
  }
  return {
    type: "error",
    error: { type: "api_error", message: `Injected HTTP ${String(fault.status)} error.` },
  };
}

function authorizedKey(headers: IncomingHttpHeaders, expectedKey: string): boolean {
  const direct = headers["x-api-key"];
  if (typeof direct === "string" && direct.trim() === expectedKey) return true;
  const auth = headers.authorization;
  if (typeof auth === "string") {
    const match = /^Bearer\s+(\S+)$/i.exec(auth.trim());
    if (match?.[1] === expectedKey) return true;
  }
  return false;
}

function extractTextFromContent(content: unknown): string {
  if (typeof content === "string") return content;
  const blocks = asArray(content);
  if (!blocks) return "";
  const parts: string[] = [];
  for (const item of blocks) {
    const block = asRecord(item);
    if (!block) continue;
    const blockType = asString(block.type);
    if (blockType === "text") {
      const text = asString(block.text);
      if (text) parts.push(text);
    } else if (blockType === "tool_result") {
      const nested = extractTextFromContent(block.content);
      if (nested) parts.push(nested);
    }
  }
  return parts.join("\n").trim();
}

function extractSystemText(raw: unknown): string | undefined {
  if (typeof raw === "string") return raw;
  const text = extractTextFromContent(raw);
  return text === "" ? undefined : text;
}

function estimateTokens(text: string): number {
  const trimmed = text.trim();
  if (trimmed === "") return 1;
  return Math.max(1, Math.ceil(trimmed.length / 4));
}

function parseScriptedReply(raw: unknown): AnthropicScriptedReply | undefined {
  const obj = asRecord(raw);
  if (!obj) return undefined;
  const kind = asString(obj.kind);
  if (kind === "text") {
    const text = asString(obj.text);
    if (text === undefined) return undefined;
    const stop = asString(obj.stopReason);
    const stopReason = stop === "max_tokens" ? "max_tokens" : "end_turn";
    return { kind: "text", text, stopReason };
  }
  if (kind === "tool_use") {
    const name = asString(obj.name);
    const input = asRecord(obj.input);
    if (!name || !input) return undefined;
    const id = asString(obj.id);
    const text = asString(obj.text);
    return { kind: "tool_use", name, input, ...(id ? { id } : {}), ...(text ? { text } : {}) };
  }
  if (kind === "blocks") {
    const rawBlocks = asArray(obj.content);
    if (!rawBlocks || rawBlocks.length === 0) return undefined;
    const content: AnthropicContentBlock[] = [];
    for (const entry of rawBlocks) {
      const block = asRecord(entry);
      const blockType = asString(block?.type);
      if (blockType === "text") {
        const text = asString(block?.text);
        if (text === undefined) return undefined;
        content.push({ type: "text", text });
      } else if (blockType === "tool_use") {
        const id = asString(block?.id) ?? randomToken("toolu_", 12);
        const name = asString(block?.name);
        const input = asRecord(block?.input);
        if (!name || !input) return undefined;
        content.push({ type: "tool_use", id, name, input });
      } else {
        return undefined;
      }
    }
    const stop = asString(obj.stopReason);
    const stopReason = stop === "tool_use" || stop === "max_tokens" ? stop : "end_turn";
    return { kind: "blocks", content, stopReason };
  }
  if (kind === "error") {
    const status = asNumber(obj.status);
    const errorType = asString(obj.errorType);
    const message = asString(obj.message);
    if (status === undefined || !errorType || !message) return undefined;
    const retryAfter = asNumber(obj.retryAfter);
    return {
      kind: "error",
      status,
      errorType,
      message,
      ...(retryAfter !== undefined ? { retryAfter } : {}),
    };
  }
  return undefined;
}

function buildBlocksForReply(
  reply: AnthropicScriptedReply | undefined,
  lastUserText: string,
): { readonly content: AnthropicContentBlock[]; readonly stopReason: "end_turn" | "tool_use" | "max_tokens" } {
  if (!reply) {
    const echo = lastUserText === "" ? "Acknowledged." : `Echo: ${lastUserText}`;
    return { content: [{ type: "text", text: echo }], stopReason: "end_turn" };
  }
  if (reply.kind === "text") {
    return { content: [{ type: "text", text: reply.text }], stopReason: reply.stopReason ?? "end_turn" };
  }
  if (reply.kind === "tool_use") {
    const blocks: AnthropicContentBlock[] = [];
    if (reply.text) blocks.push({ type: "text", text: reply.text });
    blocks.push({
      type: "tool_use",
      id: reply.id ?? randomToken("toolu_", 12),
      name: reply.name,
      input: reply.input,
    });
    return { content: blocks, stopReason: "tool_use" };
  }
  if (reply.kind === "blocks") {
    return { content: [...reply.content], stopReason: reply.stopReason ?? "end_turn" };
  }
  return { content: [{ type: "text", text: "" }], stopReason: "end_turn" };
}

function chunkString(text: string, size: number): string[] {
  if (text === "") return [""];
  const chunks: string[] = [];
  for (let i = 0; i < text.length; i += size) {
    chunks.push(text.slice(i, i + size));
  }
  return chunks;
}

function writeSseEvent(res: ServerResponse, event: string, data: unknown): void {
  res.write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
}

function sendAnthropicStream(
  res: ServerResponse,
  messageId: string,
  model: string,
  content: readonly AnthropicContentBlock[],
  stopReason: string,
  inputTokens: number,
  outputTokens: number,
): void {
  res.writeHead(200, {
    "content-type": "text/event-stream; charset=utf-8",
    "cache-control": "no-cache, no-transform",
    connection: "keep-alive",
  });
  writeSseEvent(res, "message_start", {
    type: "message_start",
    message: {
      id: messageId,
      type: "message",
      role: "assistant",
      model,
      content: [],
      stop_reason: null,
      stop_sequence: null,
      usage: { input_tokens: inputTokens, output_tokens: 0 },
    },
  });
  writeSseEvent(res, "ping", { type: "ping" });

  for (const [index, block] of content.entries()) {
    if (block.type === "text") {
      writeSseEvent(res, "content_block_start", {
        type: "content_block_start",
        index,
        content_block: { type: "text", text: "" },
      });
      for (const piece of chunkString(block.text, 24)) {
        writeSseEvent(res, "content_block_delta", {
          type: "content_block_delta",
          index,
          delta: { type: "text_delta", text: piece },
        });
      }
      writeSseEvent(res, "content_block_stop", { type: "content_block_stop", index });
    } else {
      writeSseEvent(res, "content_block_start", {
        type: "content_block_start",
        index,
        content_block: { type: "tool_use", id: block.id, name: block.name, input: {} },
      });
      for (const piece of chunkString(JSON.stringify(block.input), 32)) {
        writeSseEvent(res, "content_block_delta", {
          type: "content_block_delta",
          index,
          delta: { type: "input_json_delta", partial_json: piece },
        });
      }
      writeSseEvent(res, "content_block_stop", { type: "content_block_stop", index });
    }
  }

  writeSseEvent(res, "message_delta", {
    type: "message_delta",
    delta: { stop_reason: stopReason, stop_sequence: null },
    usage: { output_tokens: outputTokens },
  });
  writeSseEvent(res, "message_stop", { type: "message_stop" });
  res.end();
}

function handleAnthropicControl(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<AnthropicState>,
): boolean {
  if (parsed.pathname === "/__control/script" && parsed.method === "POST") {
    const state = ctx.getState();
    const rawList = asArray(parsed.params.replies);
    const items = rawList ?? (parsed.params.reply !== undefined ? [parsed.params.reply] : [parsed.params]);
    const queued: AnthropicScriptedReply[] = [];
    for (const item of items) {
      const reply = parseScriptedReply(item);
      if (!reply) {
        sendJson(res, 400, { ok: false, error: "invalid_scripted_reply" });
        return true;
      }
      queued.push(reply);
    }
    state.queue.push(...queued);
    ctx.save();
    sendJson(res, 200, { ok: true, queued: state.queue.length });
    return true;
  }

  if (parsed.pathname === "/__control/messages" && parsed.method === "GET") {
    const state = ctx.getState();
    sendJson(res, 200, { ok: true, messages: state.recorded });
    return true;
  }

  return false;
}

function handleCountTokens(parsed: ParsedRequest, res: ServerResponse): void {
  if (parsed.method !== "POST") {
    sendAnthropicError(res, 405, "invalid_request_error", "Method not allowed.");
    return;
  }
  const body = asRecord(parsed.body);
  const model = asString(body?.model);
  const messages = asArray(body?.messages);
  if (!model || !messages || messages.length === 0) {
    sendAnthropicError(res, 400, "invalid_request_error", "model and non-empty messages are required.");
    return;
  }
  const systemText = extractSystemText(body?.system) ?? "";
  const messageText = messages
    .map((entry) => extractTextFromContent(asRecord(entry)?.content))
    .join("\n");
  sendJson(res, 200, { input_tokens: estimateTokens(`${systemText}\n${messageText}`) });
}

function handleCreateMessage(
  parsed: ParsedRequest,
  res: ServerResponse,
  ctx: EmulatorContext<AnthropicState>,
): void {
  if (parsed.method !== "POST") {
    sendAnthropicError(res, 405, "invalid_request_error", "Method not allowed.");
    return;
  }
  const body = asRecord(parsed.body);
  if (!body) {
    sendAnthropicError(res, 400, "invalid_request_error", "Request body must be a JSON object.");
    return;
  }
  const model = asString(body.model);
  const maxTokens = asNumber(body.max_tokens);
  const messages = asArray(body.messages);
  if (!model || maxTokens === undefined || !Number.isInteger(maxTokens) || maxTokens <= 0 || !messages || messages.length === 0) {
    sendAnthropicError(res, 400, "invalid_request_error", "model, positive integer max_tokens, and non-empty messages are required.");
    return;
  }

  const stream = asBoolean(body.stream) === true;
  const system = extractSystemText(body.system);
  const tools = asArray(body.tools) ?? [];
  const toolNames = tools
    .map((item) => asString(asRecord(item)?.name))
    .filter((name): name is string => Boolean(name));

  let lastUserText = "";
  let inputText = system ?? "";
  for (const item of messages) {
    const msg = asRecord(item);
    const text = extractTextFromContent(msg?.content);
    inputText += `\n${text}`;
    if (asString(msg?.role) === "user") lastUserText = text;
  }

  const state = ctx.getState();
  const next = state.queue.shift();
  if (next?.kind === "error") {
    ctx.save();
    sendAnthropicError(res, next.status, next.errorType, next.message, next.retryAfter);
    return;
  }

  const { content, stopReason } = buildBlocksForReply(next, lastUserText);
  const seq = ++state.seq;
  const messageId = `msg_local_${String(seq).padStart(4, "0")}`;
  const inputTokens = estimateTokens(inputText);
  const outputText = content
    .map((block) => (block.type === "text" ? block.text : JSON.stringify(block.input)))
    .join(" ");
  const outputTokens = estimateTokens(outputText);

  state.recorded.push({
    seq,
    id: messageId,
    model,
    stream,
    maxTokens,
    ...(system !== undefined ? { system } : {}),
    messageCount: messages.length,
    toolNames,
    lastUserText,
    stopReason,
  });
  if (state.recorded.length > MAX_RECORDED) {
    state.recorded.splice(0, state.recorded.length - MAX_RECORDED);
  }
  ctx.save();

  if (stream) {
    sendAnthropicStream(res, messageId, model, content, stopReason, inputTokens, outputTokens);
    return;
  }

  sendJson(res, 200, {
    id: messageId,
    type: "message",
    role: "assistant",
    model,
    content,
    stop_reason: stopReason,
    stop_sequence: null,
    usage: { input_tokens: inputTokens, output_tokens: outputTokens },
  });
}

function handleModels(parsed: ParsedRequest, res: ServerResponse, state: AnthropicState): void {
  if (parsed.method !== "GET") {
    sendAnthropicError(res, 405, "invalid_request_error", "Method not allowed.");
    return;
  }
  if (parsed.pathname === "/v1/models") {
    const first = state.models[0]?.id ?? null;
    const last = state.models[state.models.length - 1]?.id ?? null;
    sendJson(res, 200, { data: state.models, has_more: false, first_id: first, last_id: last });
    return;
  }
  const modelId = decodeURIComponent(parsed.pathname.slice("/v1/models/".length));
  const found = state.models.find((item) => item.id === modelId);
  if (!found) {
    sendAnthropicError(res, 404, "not_found_error", `model: ${modelId}`);
    return;
  }
  sendJson(res, 200, found);
}

/** Start a stateful loopback Anthropic Messages API (`/v1/messages`, `/v1/models`, SSE, `tool_use`, faults) emulator. */
export async function startAnthropicProvider(
  options: AnthropicProviderOptions = {},
): Promise<RunningAnthropicProvider> {
  const apiKey = options.apiKey ?? "sk-ant-local-test-key";
  const initialModels = [...(options.models ?? DEFAULT_ANTHROPIC_MODELS)];
  const initialQueue = [...(options.defaultReplies ?? [])];

  const running = await createEmulatorServer<AnthropicState>({
    options: { port: options.port, stateFile: options.stateFile },
    createInitial: () => ({
      seq: 0,
      models: initialModels.map((model) => ({ ...model })),
      queue: initialQueue.map((item) => ({ ...item })),
      recorded: [],
    }),
    preflightHeaders: () => "x-api-key, anthropic-version, content-type, authorization, x-vibestack-namespace",
    defaultFaultBody: defaultAnthropicFaultBody,
    onControl: handleAnthropicControl,
    onRequest: (parsed, res, ctx) => {
      if (!authorizedKey(parsed.headers, apiKey)) {
        sendAnthropicError(res, 401, "authentication_error", "invalid x-api-key");
        return;
      }
      const version = parsed.headers["anthropic-version"];
      if (typeof version !== "string" || version.trim() === "") {
        sendAnthropicError(res, 400, "invalid_request_error", "anthropic-version header is required.");
        return;
      }

      if (parsed.pathname === "/v1/models" || parsed.pathname.startsWith("/v1/models/")) {
        handleModels(parsed, res, ctx.getState());
        return;
      }
      if (parsed.pathname === "/v1/messages/count_tokens") {
        handleCountTokens(parsed, res);
        return;
      }
      if (parsed.pathname === "/v1/messages") {
        handleCreateMessage(parsed, res, ctx);
        return;
      }
      sendAnthropicError(res, 404, "not_found_error", `Unknown path: ${parsed.pathname}`);
    },
  });

  return {
    origin: running.origin,
    port: running.port,
    apiKey,
    stop: () => running.stop(),
  };
}
