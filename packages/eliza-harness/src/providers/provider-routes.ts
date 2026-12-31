import { randomBytes } from "node:crypto";
import fs from "node:fs";
import http, { type ClientRequest, type IncomingMessage, type ServerResponse } from "node:http";
import https from "node:https";
import type { AddressInfo } from "node:net";
import os from "node:os";
import { pipeline } from "node:stream";
import { Effect } from "effect";
import { PayloadTooLargeError } from "vibestack/emulate";
import { type DevTrajectoryStore, handleTrajectoryRoute } from "../dev-trajectories.ts";
import type { googleGmailFake } from "./google-gmail.ts";
import type { googleMapsFake } from "./google-maps.ts";

/** What the model answers next: the pieces of a reply, or one piece and then nothing until the caller gives up. */
export type Reply =
  | { readonly kind: "text"; readonly parts: readonly string[] }
  | { readonly kind: "stall"; readonly first: string }
  | { readonly kind: "tool"; readonly name: string; readonly input: unknown; readonly descriptionIncludes?: string };

/**
 * A real model the local cloud's provider forwards every call to, in place of the scripted one: an OpenAI-compatible
 * endpoint, the model it is asked for, the output cap the cloud holds for a call that names none, and a key sent only
 * to that endpoint. A local model that needs no authentication has a null key.
 */
export interface RealModel {
  readonly baseUrl: string;
  readonly model: string;
  readonly defaultMaxTokens: number;
  readonly key: string | null;
}

/** The scripted model's id, which no provider serves: the one model the local cloud offers where it is given no real one. */
export const scriptedModel = "alpha-chat";

/** Default maximum request body size accepted by the local provider and mail broker listeners. */
export const DEFAULT_MAX_BODY_BYTES = 4 * 1024 * 1024;

/** The two plans the cloud sells, as its payment provider's catalog lists them: the cloud checks them before it serves billing. */
export const plans = {
  plus_monthly: { name: "Alpha Plus", priceId: "price_plus", productId: "prod_plus", unitAmount: 3_000 },
  pro_monthly: { name: "Alpha Pro", priceId: "price_pro", productId: "prod_pro", unitAmount: 10_000 },
};

/** Local Stripe test-mode secret key accepted by the catalog emulator. */
export const paymentKey = "sk_test_local";

const MAX_ASKED_SYSTEMS = 100;
const MAX_ASKED_PER_SYSTEM = 200;
const CATALOG_CREATED_AT = 1_790_000_000;

interface Message { readonly role: string; readonly content?: unknown }
interface Tool { readonly type: string; readonly function: { readonly name: string; readonly strict?: boolean; readonly description?: string; readonly parameters?: unknown } }

interface CallTiming {
  readonly kind: "model";
  readonly startedAt: number;
  readonly headersMs: number | undefined;
  readonly firstMs: number | undefined;
  readonly ms: number;
  readonly status: number | undefined;
  readonly complete: boolean;
  readonly messages: number;
  readonly tools: number;
  readonly required: boolean;
  readonly called: string[];
  readonly answered: string[];
  readonly said: string;
  readonly args: string[];
  readonly usage: unknown;
}

type Delta = { content?: unknown; reasoning?: unknown; reasoning_content?: unknown; tool_calls?: { index?: unknown; function?: { name?: unknown; arguments?: unknown } }[] };
type Choice = { delta?: Delta; message?: Delta };

class InvalidJsonError extends Error {
  constructor() {
    super("invalid_json");
    this.name = "InvalidJsonError";
  }
}

const standaloneHostNote = /^Note from the agent host(?:, not the person)?: /u;
const plannerMessageTimestamp = /^\[message_at=[^\]]*\]\s*/u;
const ownerWords = (text: string) =>
  text
    .replace(plannerMessageTimestamp, "")
    .split(/(?:^|\n+)(?:Note from the agent host\b|\[(?:ctx\b|mode=|turn\b))/u, 1)[0]
    .trimEnd();
const repeated = (said: string) => `[answer] You said: ${ownerWords(said)}`;

/** Pause mid-link so the resident can release the completed first line while it still holds the unfinished word for privacy checks. */
const unfinishedLink = "\n\nhttps://example.test/shared/documents/3ae8a2f9-91bc-471a-a50e-92bdfe6cbd6d/revisions/720c22cf-84f3-47a3-a356-4f353544329b/preview#section-";

interface Script { readonly prompt?: string; readonly reply: Reply }

/** A contact in a scripted request has a different reference in each resident session. Match all other text exactly. */
function scriptedReply({ prompt, reply }: Script, received: string | undefined): Reply | undefined {
  if (prompt === undefined || prompt === received) return reply;
  if (!received || !prompt.includes("__ELIZA_CONTACT_")) return undefined;
  const contact = /__ELIZA_CONTACT_[\da-f]{8,}_\d+__/gu;
  const [slot, extra] = prompt.match(contact) ?? [];
  const [reference, other] = received.match(contact) ?? [];
  if (!slot || extra || !reference || other || prompt.replace(slot, reference) !== received) return undefined;
  if (reply.kind === "text") return { ...reply, parts: reply.parts.map((part) => part.replaceAll(slot, reference)) };
  if (reply.kind === "stall") return { ...reply, first: reply.first.replaceAll(slot, reference) };
  const input: unknown = JSON.parse(JSON.stringify(reply.input, (_, value: unknown) => value === slot ? reference : value));
  return { ...reply, input };
}

const uniformTools = (tools: readonly Tool[]): Tool[] =>
  tools.every((tool) => tool.function.strict === true) ? [...tools] : tools.map(({ function: { strict: _strict, ...declared }, ...tool }) => ({ ...tool, function: declared }));

/** llama.cpp b9000's grammar parser rejects a repetition that expands to this many rules. */
const LLAMA_REPETITION_THRESHOLD = 2_000;

function loopbackSchema(schema: unknown): unknown {
  if (Array.isArray(schema)) return schema.map(loopbackSchema);
  if (schema === null || typeof schema !== "object") return schema;
  const result: Record<string, unknown> = { ...schema };
  for (const [key, value] of Object.entries(result)) {
    if (["properties", "patternProperties", "$defs", "definitions"].includes(key) && value !== null && typeof value === "object" && !Array.isArray(value)) {
      result[key] = Object.fromEntries(Object.entries(value).map(([name, child]) => [name, loopbackSchema(child)]));
    } else if (["items", "prefixItems", "additionalProperties", "allOf", "oneOf", "anyOf"].includes(key)) {
      result[key] = loopbackSchema(value);
    }
  }
  const { maxLength, description } = result;
  if (typeof maxLength === "number" && maxLength >= LLAMA_REPETITION_THRESHOLD) {
    delete result.maxLength;
    result.description = `${typeof description === "string" && description ? `${description} ` : ""}Maximum length: ${String(maxLength)} characters.`;
  }
  return result;
}

function loopbackTool(tool: Tool): Tool {
  const { parameters } = tool.function;
  return parameters === undefined ? tool : { ...tool, function: { ...tool.function, parameters: loopbackSchema(parameters) } };
}

function isLoopbackHost(hostname: string): boolean {
  return hostname === "127.0.0.1" || hostname === "localhost" || hostname === "::1" || hostname === "[::1]";
}

function answeredBefore(messages: unknown): string[] {
  if (!Array.isArray(messages)) return [];
  const told: string[] = [];
  for (const message of (messages as { role?: unknown; content?: unknown }[]).toReversed()) {
    if (message.role !== "tool") break;
    told.unshift(typeof message.content === "string" ? message.content.slice(0, 600) : JSON.stringify(message.content).slice(0, 600));
  }
  return told;
}

const carries = (part: Delta | undefined) =>
  part !== undefined && ([part.content, part.reasoning, part.reasoning_content].some((one) => typeof one === "string" && one !== "") || (part.tool_calls?.length ?? 0) > 0);

function noted(
  log: string,
  input: Record<string, unknown>,
  startedAt: number,
  upstream: ClientRequest,
  trajectories?: DevTrajectoryStore,
) {
  const called = new Set<string>();
  const args = new Map<number, string>();
  let answer: IncomingMessage | undefined;
  let headersMs: number | undefined;
  let firstMs: number | undefined;
  let usage: unknown;
  let said = "";
  let pending = "";
  let streamed = false;
  const read = (json: string) => {
    let body: { choices?: Choice[]; usage?: unknown };
    try { body = JSON.parse(json) as typeof body; } catch { return; }
    for (const choice of body.choices ?? []) {
      const part = choice.delta ?? choice.message;
      if (firstMs === undefined && carries(part)) firstMs = Date.now() - startedAt;
      if (typeof part?.content === "string" && said.length < 600) said += part.content;
      for (const [at, call] of (part?.tool_calls ?? []).entries()) {
        if (typeof call.function?.name === "string") called.add(call.function.name);
        const index = typeof call.index === "number" ? call.index : at;
        if (typeof call.function?.arguments === "string") args.set(index, `${args.get(index) ?? ""}${call.function.arguments}`.slice(0, 300));
      }
    }
    if (body.usage !== undefined && body.usage !== null) usage = body.usage;
  };
  const lines = (text: string) => {
    pending += text;
    const done = pending.split("\n");
    pending = done.pop() ?? "";
    for (const line of done) if (line.startsWith("data:") && line.slice(5).trim() !== "[DONE]") read(line.slice(5).trim());
  };
  const write = () => {
    if (streamed) lines("\n");
    else read(pending);
    const messages = Array.isArray(input.messages) ? input.messages.length : 0;
    const tools = Array.isArray(input.tools) ? input.tools.length : 0;
    const row: CallTiming = { kind: "model", startedAt, headersMs, firstMs, ms: Date.now() - startedAt, status: answer?.statusCode, complete: answer?.complete ?? false, messages, tools, required: input.tool_choice === "required", called: [...called], answered: answeredBefore(input.messages), said: said.slice(0, 600), args: [...args.values()], usage };
    if (log !== os.devNull) fs.appendFileSync(log, `${JSON.stringify(row)}\n`);
    if (trajectories !== undefined) {
      const inputMessages = Array.isArray(input.messages) ? (input.messages as Message[]) : [];
      const sysMsg = inputMessages.find((m) => m.role === "system")?.content;
      const inputTools = Array.isArray(input.tools) ? (input.tools as Tool[]) : [];
      trajectories.recordModelCall({
        model: typeof input.model === "string" ? input.model : scriptedModel,
        startedAt,
        executionTimeMs: row.ms,
        systemPrompt: typeof sysMsg === "string" ? sysMsg : "",
        messages: inputMessages,
        tools: inputTools,
        called: [...called],
        usage,
      });
    }
  };
  upstream.on("close", () => {
    if (answer === undefined) write();
  });
  return (heard: IncomingMessage) => {
    answer = heard;
    headersMs = Date.now() - startedAt;
    streamed = String(heard.headers["content-type"] ?? "").includes("text/event-stream");
    heard.on("data", (part: Buffer) => {
      if (streamed) lines(part.toString("utf8"));
      else pending += part.toString("utf8");
    });
    heard.on("close", write);
  };
}

function forwarded(real: RealModel, input: Record<string, unknown>, outgoing: ServerResponse, attempt = 0, trajectories?: DevTrajectoryStore) {
  const startedAt = Date.now();
  const tools = input.tools as readonly Tool[] | undefined;
  const url = new URL(`${real.baseUrl}/chat/completions`);
  const local = url.protocol === "http:" && isLoopbackHost(url.hostname);
  if (url.username || url.password || (!local && (real.key === null || url.protocol !== "https:"))) {
    outgoing.writeHead(400, { "content-type": "application/json" }).end(JSON.stringify({ error: { type: "invalid_request_error", message: "Refusing invalid model upstream" } }));
    return;
  }
  const headers = { "content-type": "application/json", ...(real.key === null ? {} : { authorization: `Bearer ${real.key}` }) };
  const upstream = (url.protocol === "https:" ? https : http).request(url, { method: "POST", headers }, (answer) => {
    heard?.(answer);
    const wait = answer.headers["retry-after"];
    if (answer.statusCode === 429 && attempt === 0 && !outgoing.destroyed) {
      answer.resume();
      const seconds = Number(wait);
      void Effect.runPromise(Effect.sleep(Math.min(Number.isFinite(seconds) && seconds > 0 ? seconds * 1000 : 30_000, 45_000))).then(() => {
        if (!outgoing.destroyed) forwarded(real, input, outgoing, attempt + 1, trajectories);
      });
      return;
    }
    outgoing.writeHead(answer.statusCode ?? 502, { "content-type": answer.headers["content-type"] ?? "application/json", "cache-control": "no-store", ...(wait === undefined ? {} : { "retry-after": wait }) }).flushHeaders();
    pipeline(answer, outgoing, () => undefined);
  });
  const declared = tools === undefined ? undefined : uniformTools(tools);
  const payload = { ...input, model: real.model, tools: local && real.key === null ? declared?.map(loopbackTool) : declared };
  const timing = process.env.ALPHA_MODEL_TIMING_LOG;
  const heard = timing || trajectories
    ? noted(timing || os.devNull, payload, startedAt, upstream, trajectories)
    : undefined;
  upstream.on("error", (cause) => {
    if (outgoing.destroyed) return;
    if (outgoing.headersSent) return void outgoing.destroy();
    outgoing.writeHead(502, { "content-type": "application/json" }).end(JSON.stringify({ error: { type: "upstream_unreachable", message: cause.message } }));
  });
  outgoing.on("close", () => upstream.destroy());
  upstream.end(JSON.stringify(payload));
}

function stripeProduct(plan: (typeof plans)[keyof typeof plans]) {
  return {
    id: plan.productId,
    object: "product",
    active: true,
    attributes: [],
    created: CATALOG_CREATED_AT,
    default_price: plan.priceId,
    description: null,
    images: [],
    livemode: false,
    marketing_features: [],
    metadata: {},
    name: plan.name,
    package_dimensions: null,
    shippable: null,
    statement_descriptor: null,
    tax_code: null,
    tax_details: null,
    type: "service",
    unit_label: null,
    updated: CATALOG_CREATED_AT,
    url: null,
  };
}

function stripePrice(plan: (typeof plans)[keyof typeof plans]) {
  return {
    id: plan.priceId,
    object: "price",
    active: true,
    billing_scheme: "per_unit",
    created: CATALOG_CREATED_AT,
    currency: "usd",
    custom_unit_amount: null,
    livemode: false,
    lookup_key: null,
    metadata: {},
    nickname: null,
    product: plan.productId,
    recurring: {
      interval: "month",
      interval_count: 1,
      meter: null,
      trial_period_days: null,
      usage_type: "licensed",
    },
    tax_behavior: "unspecified",
    tiers_mode: null,
    transform_quantity: null,
    type: "recurring",
    unit_amount: plan.unitAmount,
    unit_amount_decimal: String(plan.unitAmount),
  };
}

function parseListLimit(query: URLSearchParams | undefined, fallback: number): number {
  const raw = query?.get("limit");
  if (!raw) return fallback;
  const parsed = Number(raw);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : fallback;
}

function catalogued(route: string, authorization: string | undefined, query?: URLSearchParams): [number, unknown] {
  if (authorization !== `Bearer ${paymentKey}`) return [401, { error: { type: "invalid_request_error" } }];
  const planList = Object.values(plans);
  if (route === "/v1/products") {
    const limit = parseListLimit(query, planList.length);
    const items = planList.map(stripeProduct);
    return [200, { object: "list", data: items.slice(0, limit), has_more: items.length > limit, url: "/v1/products" }];
  }
  if (route === "/v1/prices") {
    const limit = parseListLimit(query, planList.length);
    const items = planList.map(stripePrice);
    return [200, { object: "list", data: items.slice(0, limit), has_more: items.length > limit, url: "/v1/prices" }];
  }
  for (const plan of planList) {
    if (route === `/v1/prices/${plan.priceId}`) return [200, stripePrice(plan)];
    if (route === `/v1/products/${plan.productId}`) return [200, stripeProduct(plan)];
  }
  return [404, { error: { type: "invalid_request_error", message: "no such object" } }];
}

function modelsList(modelId: string) {
  return {
    object: "list",
    data: [{ id: modelId, object: "model", created: 0, owned_by: "Cerebras" }],
  };
}

/** Read an incoming HTTP stream up to `maxBytes`, throwing {@link PayloadTooLargeError} on overflow. */
export async function readBoundedBytes(incoming: IncomingMessage, maxBytes = DEFAULT_MAX_BODY_BYTES): Promise<Buffer> {
  const declared = Number(incoming.headers["content-length"]);
  if (Number.isFinite(declared) && declared > maxBytes) {
    incoming.resume();
    throw new PayloadTooLargeError(maxBytes);
  }
  const chunks: Buffer[] = [];
  let total = 0;
  for await (const chunk of incoming) {
    const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk), "utf8");
    total += buf.byteLength;
    if (total > maxBytes) {
      incoming.resume();
      throw new PayloadTooLargeError(maxBytes);
    }
    chunks.push(buf);
  }
  return Buffer.concat(chunks);
}

/**
 * The model, billing catalog, Maps, and Google provider listener for the local cloud: serves OpenAI/Cerebras-compatible
 * `/v1/models` and `/v1/chat/completions`, read-only Stripe `/stripe/v1/{products,prices}`, operator controls, and
 * optional Maps and Gmail fakes under bounded request sizes.
 */
export async function startProvider(
  key: string,
  real: RealModel | undefined,
  maps: ReturnType<typeof googleMapsFake> | undefined,
  gmail: ReturnType<typeof googleGmailFake> | undefined,
  maxBodyBytes = DEFAULT_MAX_BODY_BYTES,
  trajectories?: DevTrajectoryStore,
) {
  const replies = new Map<string, Script[]>();
  const asked = new Map<string, Message[][]>();
  const listed = <A>(lists: Map<string, A[]>, system: string): A[] => {
    const existing = lists.get(system);
    if (existing !== undefined) return existing;
    const created: A[] = [];
    lists.set(system, created);
    return created;
  };
  const scripted = (system: string) => [...replies.keys()].filter((character) => system.startsWith(character)).sort((a, b) => b.length - a.length)[0] ?? system;
  const heard = (character: string) => [...asked].filter(([system]) => system.startsWith(character)).flatMap(([, calls]) => calls);
  const frame = (data: unknown) => `data: ${typeof data === "string" ? data : JSON.stringify(data)}\n\n`;
  const usage = (messages: readonly Message[], text: string) => {
    const promptTokens = JSON.stringify(messages).length;
    return { prompt_tokens: promptTokens, completion_tokens: text.length, total_tokens: promptTokens + text.length };
  };
  const json = (outgoing: ServerResponse, status: number, data: unknown, extraHeaders?: Record<string, string>) =>
    void outgoing.writeHead(status, { "content-type": "application/json", ...extraHeaders }).end(JSON.stringify(data));
  const readText = async (incoming: IncomingMessage) => (await readBoundedBytes(incoming, maxBodyBytes)).toString("utf8");
  const readJson = async (incoming: IncomingMessage) => {
    const text = await readText(incoming);
    if (text === "") return {};
    try {
      const parsed: unknown = JSON.parse(text);
      if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) throw new InvalidJsonError();
      return parsed as Record<string, unknown>;
    } catch (cause) {
      if (cause instanceof InvalidJsonError) throw cause;
      throw new InvalidJsonError();
    }
  };
  function completed(input: Record<string, unknown>, outgoing: ServerResponse) {
    const startedAt = Date.now();
    const messages = (input.messages ?? []) as Message[];
    const character = messages.find((message) => message.role === "system")?.content;
    const system = typeof character === "string" ? character : "";
    if (real !== undefined) return forwarded(real, input, outgoing, 0, trajectories);
    if (!asked.has(system) && asked.size >= MAX_ASKED_SYSTEMS) {
      const oldest = asked.keys().next().value;
      if (oldest !== undefined) asked.delete(oldest);
    }
    const recorded = listed(asked, system);
    recorded.push(messages);
    if (recorded.length > MAX_ASKED_PER_SYSTEM) recorded.splice(0, recorded.length - MAX_ASKED_PER_SYSTEM);
    const userMessages = messages.filter(({ role }) => role === "user");
    const owner = userMessages.findLast(({ content }) => typeof content !== "string" || !standaloneHostNote.test(content));
    const content = (owner ?? userMessages.at(-1))?.content;
    const last = Array.isArray(content)
      ? content.flatMap((part: unknown) => typeof part === "object" && part !== null && "type" in part && part.type === "text"
        && "text" in part && typeof part.text === "string" ? [part.text] : []).join("\n")
      : content;
    const pending = replies.get(scripted(system)) ?? [];
    const prompt = typeof last === "string" ? ownerWords(last) : undefined;
    let queued: Reply | undefined;
    for (const [index, entry] of pending.entries()) {
      const matched = scriptedReply(entry, prompt);
      if (!matched) continue;
      if (matched.kind === "stall" && input.stream !== true) break;
      queued = matched;
      pending.splice(index, 1);
      break;
    }
    const reply = queued ?? { kind: "text", parts: [typeof last === "string" ? repeated(last) : `You said: ${JSON.stringify(last)}`] };
    if (reply.kind === "tool" && reply.descriptionIncludes !== undefined) {
      const tools = input.tools as readonly Tool[] | undefined;
      const description = tools?.find((tool) => tool.function.name === reply.name)?.function.description;
      const discovered = reply.name === "run_action"
        ? messages.filter(({ role }) => role === "tool").map(({ content }) => (typeof content === "string" ? content : JSON.stringify(content))).join("\n")
        : undefined;
      if (!description?.includes(reply.descriptionIncludes) && !discovered?.includes(reply.descriptionIncludes)) {
        return json(outgoing, 400, { error: { message: `${reply.name} did not offer the expected instructions.` } });
      }
    }
    const parts = reply.kind === "text" ? reply.parts : reply.kind === "stall" ? [reply.first, unfinishedLink] : [];
    const text = parts.join("");
    const tool = reply.kind === "tool"
      ? { id: "call-local", type: "function", function: { name: reply.name, arguments: JSON.stringify(reply.input) } }
      : undefined;
    const reason = tool === undefined ? "stop" : "tool_calls";
    const named = { id: "chatcmpl-local", created: CATALOG_CREATED_AT, model: typeof input.model === "string" ? input.model : scriptedModel };
    const computedUsage = usage(messages, text);
    if (trajectories !== undefined) {
      const inputTools = Array.isArray(input.tools) ? (input.tools as Tool[]) : [];
      trajectories.recordModelCall({
        model: named.model,
        startedAt,
        executionTimeMs: Date.now() - startedAt,
        systemPrompt: system,
        messages,
        tools: inputTools,
        called: tool === undefined ? [] : [tool.function.name],
        usage: computedUsage,
      });
    }
    if (input.stream !== true) {
      return json(outgoing, 200, { ...named, object: "chat.completion", choices: [{ index: 0, message: { role: "assistant", content: tool === undefined ? text : null, ...(tool === undefined ? {} : { tool_calls: [tool] }) }, finish_reason: reason }], usage: computedUsage });
    }
    const piece = (delta: object, finish: string | null) => frame({ ...named, object: "chat.completion.chunk", choices: [{ index: 0, delta, finish_reason: finish }] });
    outgoing.writeHead(200, { "content-type": "text/event-stream", "cache-control": "no-store" }).flushHeaders();
    outgoing.write(piece({ role: "assistant", content: "" }, null));
    for (const part of parts) outgoing.write(piece({ content: part }, null));
    if (reply.kind === "stall") return;
    if (tool !== undefined) outgoing.write(piece({ tool_calls: [{ index: 0, ...tool }] }, null));
    outgoing.write(piece({}, reason));
    outgoing.write(frame({ ...named, object: "chat.completion.chunk", choices: [], usage: computedUsage }));
    outgoing.end(frame("[DONE]"));
  }
  const endpoint = real?.key === null ? new URL(real.baseUrl) : undefined;
  const localPath = endpoint?.protocol === "http:" && isLoopbackHost(endpoint.hostname) && !endpoint.username && !endpoint.password
    ? "/local/" + randomBytes(24).toString("base64url") : undefined;
  const server = http.createServer((incoming, outgoing) => void (async () => {
    const method = (incoming.method ?? "GET").toUpperCase();
    const url = new URL(incoming.url ?? "/", "http://provider");
    if (maps !== undefined && url.pathname.startsWith("/maps/")) {
      const text = await readText(incoming);
      const answer = maps(method, new URL(url.pathname.slice("/maps".length) + url.search, url), incoming.headers, text);
      if (answer === undefined) return json(outgoing, 404, { error: { code: 404, status: "NOT_FOUND" } });
      return void outgoing.writeHead(answer.status, { "content-type": answer.type }).end(answer.body);
    }
    if (gmail !== undefined && url.pathname.startsWith("/google/")) {
      const text = await readText(incoming);
      const answer = gmail(method, new URL(url.pathname.slice("/google".length) + url.search, url), incoming.headers, text);
      if (answer === undefined) return json(outgoing, 404, { error: { code: 404, status: "NOT_FOUND" } });
      return void outgoing.writeHead(answer.status, { "content-type": answer.type, ...(answer.location === undefined ? {} : { location: answer.location }) }).end(answer.body);
    }
    if (trajectories !== undefined && (url.pathname === "/api/trajectories" || url.pathname.startsWith("/api/trajectories/"))) {
      if (!key || incoming.headers.authorization !== `Bearer ${key}`) return json(outgoing, 401, { error: "unauthorized" });
      const body = method === "POST" ? await readJson(incoming) : undefined;
      const trajAnswer = handleTrajectoryRoute(method, url.pathname, trajectories, body);
      if (trajAnswer !== undefined) return json(outgoing, trajAnswer.status, trajAnswer.body, { "cache-control": "no-store" });
    }
    if (url.pathname === "/operator/model") {
      if (method !== "POST") return json(outgoing, 405, { error: { type: "invalid_request_error", message: "method_not_allowed" } }, { allow: "POST" });
      if (real !== undefined) return json(outgoing, 403, { error: "disabled_in_real_model_mode" });
      const body = await readJson(incoming);
      const prompt = typeof body.prompt === "string" ? body.prompt : undefined;
      return json(outgoing, 200, { scripted: listed(replies, String(body.system)).push({ prompt, reply: body.reply as Reply }) });
    }
    if (url.pathname === "/operator/asked") {
      if (method !== "GET") return json(outgoing, 405, { error: { type: "invalid_request_error", message: "method_not_allowed" } }, { allow: "GET" });
      if (real !== undefined) return json(outgoing, 403, { error: "disabled_in_real_model_mode" });
      return json(outgoing, 200, heard(url.searchParams.get("system") ?? ""));
    }
    if (url.pathname.startsWith("/stripe/")) {
      if (method !== "GET") return json(outgoing, 405, { error: { type: "invalid_request_error", message: "method_not_allowed" } }, { allow: "GET" });
      return json(outgoing, ...catalogued(url.pathname.slice("/stripe".length), incoming.headers.authorization, url.searchParams));
    }
    if (url.pathname === "/v1/models") {
      if (method !== "GET") return json(outgoing, 405, { error: { type: "invalid_request_error", message: "method_not_allowed" } }, { allow: "GET" });
      if (incoming.headers.authorization !== `Bearer ${key}`) return json(outgoing, 401, { error: { type: "authentication_error", message: "bad key" } });
      return json(outgoing, 200, modelsList(real?.model ?? scriptedModel));
    }
    if (localPath && url.pathname === localPath + "/v1/chat/completions" && method === "POST") {
      return completed(await readJson(incoming), outgoing);
    }
    if (url.pathname === "/v1/chat/completions") {
      if (method !== "POST") return json(outgoing, 405, { error: { type: "invalid_request_error", message: "method_not_allowed" } }, { allow: "POST" });
      if (incoming.headers.authorization !== `Bearer ${key}`) return json(outgoing, 401, { error: { type: "authentication_error", message: "bad key" } });
      return completed(await readJson(incoming), outgoing);
    }
    return json(outgoing, 404, { error: { type: "invalid_request_error", message: "no such route" } });
  })().catch((cause: unknown) => {
    if (cause instanceof PayloadTooLargeError) {
      json(outgoing, 413, { error: { type: "invalid_request_error", message: "payload_too_large" } }, { connection: "close" });
      return;
    }
    if (cause instanceof InvalidJsonError) {
      json(outgoing, 400, { error: { type: "invalid_request_error", message: "invalid_json" } });
      return;
    }
    json(outgoing, 500, { error: String(cause) });
  }));
  const port = await new Promise<number>((done) => server.listen(0, "127.0.0.1", () => done((server.address() as AddressInfo).port)));
  const origin = `http://127.0.0.1:${port}`;
  return {
    origin,
    localInference: localPath && origin + localPath,
    stop: () => new Promise<void>((done) => { server.close(() => done()); server.closeAllConnections(); }),
  };
}
