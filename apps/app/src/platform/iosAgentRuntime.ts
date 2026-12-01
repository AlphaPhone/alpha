// spec/app/platform/index.md, "Story: Talk to the resident agent"
import {
  AgentRuntime,
  registerAsyncContextStorageFactory,
  type Action,
  type ActionResult,
  type AsyncContextStorage,
  type Character,
  type IDatabaseAdapter,
  type IAgentRuntime,
  type Memory,
  type Plugin,
  type Provider,
  type State,
  type UUID,
} from "@elizaos/core";
import type { ClockSound, ReminderItemRecord, ReminderListColor, ReminderListIcon, ReminderPriority, ReminderRecurrence } from "@repo/launcher-records";
import { plugin as capacitorPlugin } from "./capacitor.ts";
import {
  IosClockStore,
  IosConversationStore,
  IosElizaDatabaseAdapter,
  IosNotesStore,
  IosRemindersStore,
  makeUuid,
  type IosStoredMessage,
} from "./iosAgentStores.ts";

/** Pure native Apple FoundationModels & NaturalLanguage inference Capacitor bridge (zero agent logic). */
export interface AppleFoundationModelPlugin {
  isAvailable(): Promise<{ readonly available: boolean; readonly engine: string; readonly modelId: string }>;
  generate(options: {
    readonly systemPrompt?: string;
    readonly prompt: string;
    readonly maxTokens?: number;
    readonly temperature?: number;
  }): Promise<{ readonly text: string; readonly engine: string; readonly available: boolean; readonly finishReason: string }>;
  generateStream(options: {
    readonly id: string;
    readonly systemPrompt?: string;
    readonly prompt: string;
    readonly maxTokens?: number;
    readonly temperature?: number;
  }): Promise<{ readonly id: string; readonly started: boolean }>;
  abort(options: { readonly id: string }): Promise<{ readonly aborted: boolean }>;
  embed(options: { readonly text: string }): Promise<{ readonly vector: readonly number[] }>;
  addListener(
    eventName: "streamDelta" | "streamDone",
    listener: (payload: Record<string, unknown>) => void,
  ): Promise<{ remove(): Promise<void> }>;
}

/** Optional native Photo Graph plugin methods consumed by the `alpha-photo-memory` Eliza plugin. */
interface NativePhotoGraphBridge {
  searchMemory(options: { readonly query: string; readonly limit?: number }): Promise<{ readonly records?: ReadonlyArray<Record<string, unknown>> }>;
  getInsights(): Promise<{
    readonly insights?: Record<string, unknown>;
    readonly totalCount?: number;
    readonly totalSpendFormatted?: string;
    readonly [key: string]: unknown;
  }>;
  askMemory(options: { readonly question: string; readonly limit?: number }): Promise<{
    readonly answer?: string;
    readonly engineUsed?: string;
    readonly engine?: string;
    readonly citedRecords?: ReadonlyArray<Record<string, unknown>>;
  }>;
}

/** Optional native Safari Extension plugin methods consumed by the `alpha-safari-copilot` Eliza plugin. */
interface NativeSafariBridge {
  getStatus(): Promise<Record<string, unknown>>;
  getCapturedPages(options?: { readonly query?: string; readonly limit?: number }): Promise<{ readonly pages?: ReadonlyArray<Record<string, unknown>> }>;
}

/** Generic JSON response envelope returned by the in-process iOS ElizaOS agent router. */
export interface IosAgentHttpResponse {
  readonly status: number;
  readonly data: unknown;
}

/** Input route forwarded into the in-process iOS ElizaOS agent router. */
export interface IosAgentRouteInput {
  readonly method: string;
  readonly path: string;
  readonly body?: Record<string, unknown>;
  readonly headers?: Readonly<Record<string, string>>;
}

/** Structured tool call returned by `ElizaLocalLlm` on stream completion. */
export interface ElizaLocalLlmToolCall {
  readonly id: string;
  readonly name: string;
  readonly argumentsJSON: string;
  readonly arguments?: Record<string, unknown>;
}

/** Single model entry returned by the native `ElizaLocalLlm.getCatalog()` Capacitor bridge. */
export interface ElizaLocalLlmModelEntry {
  readonly id: string;
  readonly name: string;
  readonly family: string;
  readonly role?: "chat" | "embedding";
  readonly license?: string;
  readonly sizeBytes: number;
  readonly minRamBytes: number;
  readonly minRamMb?: number;
  readonly eligible: boolean;
  readonly fitsRam?: boolean;
  readonly fitsDisk?: boolean;
  readonly fitReason?: string;
  readonly state:
    | "active"
    | "loading"
    | "downloaded"
    | "downloading"
    | "verifying"
    | "partial"
    | "not_downloaded"
    | "failed"
    | "cancelled";
  readonly downloadedBytes: number;
  readonly progress?: number;
  readonly active: boolean;
  readonly recommended?: boolean;
  readonly description: string;
  readonly error?: string | null;
}

/** Catalog response returned by the native `ElizaLocalLlm.getCatalog()` bridge. */
export interface ElizaLocalLlmCatalogResponse {
  readonly models: readonly ElizaLocalLlmModelEntry[];
  readonly deviceRamBytes: number;
  readonly freeDiskBytes: number;
  readonly engineAvailable: boolean;
  readonly activeModelId?: string | null;
  readonly defaultModelId?: string;
}

/** Live status snapshot returned by the native `ElizaLocalLlm.getStatus()` bridge. */
export interface ElizaLocalLlmStatusResponse {
  readonly engineAvailable: boolean;
  readonly activeModelId: string | null;
  readonly state: string;
  readonly loadingProgress: number;
  readonly error: string | null;
}

/** Progress event payload emitted by `ElizaLocalLlm` during resumable GGUF downloads. */
export interface ElizaLocalLlmDownloadProgressEvent {
  readonly modelId: string;
  readonly downloadedBytes: number;
  readonly totalBytes: number;
  readonly progress: number;
  readonly phase: string;
  readonly error?: string | null;
}

/** Native Apple Metal `llama.cpp` GGUF inference Capacitor bridge (`ElizaLocalLlm`). */
export interface ElizaLocalLlmPlugin {
  getCatalog(): Promise<ElizaLocalLlmCatalogResponse>;
  getStatus(): Promise<ElizaLocalLlmStatusResponse>;
  downloadModel(options: { readonly modelId: string }): Promise<{ readonly ok: boolean; readonly started?: boolean; readonly error?: string }>;
  cancelDownload(options: { readonly modelId: string }): Promise<{ readonly ok: boolean; readonly cancelled?: boolean }>;
  activateModel(options: { readonly modelId: string }): Promise<{ readonly ok: boolean; readonly modelId?: string; readonly state?: string }>;
  unloadModel(): Promise<{ readonly ok: boolean }>;
  deleteModel(options: { readonly modelId: string }): Promise<{ readonly ok: boolean }>;
  generateStream(options: {
    readonly streamId: string;
    readonly messages?: ReadonlyArray<{ readonly role: string; readonly content: string }>;
    readonly systemPrompt?: string;
    readonly prompt?: string;
    readonly maxTokens?: number;
    readonly temperature?: number;
    readonly tools?: ReadonlyArray<Record<string, unknown>>;
  }): Promise<{ readonly streamId?: string; readonly id?: string; readonly started: boolean }>;
  abort(options: { readonly streamId: string }): Promise<{ readonly aborted: boolean }>;
  embed(options: { readonly text: string }): Promise<{ readonly vector: readonly number[] }>;
  addListener(
    eventName: "downloadProgress" | "streamDelta" | "streamDone" | "streamError",
    listener: (payload: Record<string, unknown>) => void,
  ): Promise<{ remove(): Promise<void> }>;
}

/** Optional native iOS QR code scanner Capacitor bridge (`ElizaQrScanner`). */
export interface ElizaQrScannerPlugin {
  isAvailable?(): Promise<{ readonly available: boolean }>;
  scan(): Promise<{ readonly ok: boolean; readonly code?: string; readonly cancelled?: boolean; readonly error?: string }>;
}

/** Validated AlphaMac pairing payload decoded from an `alpha-pair://v1` URI. */
export interface AlphaPairingPayload {
  readonly version: 1;
  readonly url: string;
  readonly token: string;
  readonly name: string;
}

/** Result of parsing an untrusted `alpha-pair://v1` pairing link. */
export type AlphaPairingParseResult =
  | { readonly ok: true; readonly payload: AlphaPairingPayload }
  | { readonly ok: false; readonly error: string };

/** Injectable native bridges for deterministic unit testing and iOS Capacitor execution. */
export interface IosAgentRuntimeDeps {
  readonly foundationModel?: AppleFoundationModelPlugin;
  readonly localLlm?: ElizaLocalLlmPlugin;
  readonly photoGraph?: NativePhotoGraphBridge;
  readonly safari?: NativeSafariBridge;
  readonly notes?: IosNotesStore;
  readonly clock?: IosClockStore;
  readonly reminders?: IosRemindersStore;
  readonly conversations?: IosConversationStore;
}

const ALPHA_CHARACTER: Character = {
  name: "Alpha",
  system:
    "You are Alpha, an on-device ElizaOS (@elizaos/core) personal assistant running privately on this iPhone using Apple FoundationModels (Apple Intelligence on-device). " +
    "Never claim to be GPT, GPT-4, GPT-5, ChatGPT, OpenAI, or Claude. " +
    "Answer concisely, accurately, and naturally in voice-friendly sentences using the live context from the owner's Notes, Clock, Reminders, Photo Memory Graph, and Safari Co-Pilot.",
  bio: [
    "Privacy-first ElizaOS assistant running natively on iPhone.",
    "Uses Apple FoundationModels as its on-device model provider inside @elizaos/core.",
  ],
  templates: {},
  messageExamples: [],
  postExamples: [],
  topics: ["personal memory", "notes", "reminders", "clock", "photos", "safari"],
  adjectives: ["concise", "helpful", "private", "grounded"],
  plugins: [],
  secrets: {},
};

const VIEW_ALIASES: ReadonlyArray<{ readonly id: string; readonly label: string; readonly patterns: readonly string[] }> = [
  { id: "home", label: "Home", patterns: ["home", "home screen", "launcher", "start screen"] },
  { id: "notes", label: "Notes", patterns: ["notes", "note", "sticky notes"] },
  { id: "photos", label: "Photos", patterns: ["photos", "photo", "photo graph", "gallery", "screenshots", "memory graph"] },
  { id: "clock", label: "Clock", patterns: ["clock", "alarms", "timers", "world clock", "stopwatch"] },
  { id: "reminders", label: "Reminders", patterns: ["reminders", "reminder", "tasks", "to do", "todo"] },
  { id: "browser", label: "Browser", patterns: ["browser", "safari", "web", "co-pilot", "copilot"] },
  { id: "calendar", label: "Calendar", patterns: ["calendar", "schedule", "events"] },
  { id: "settings", label: "Settings", patterns: ["settings", "preferences", "config"] },
  { id: "account", label: "Account", patterns: ["account", "ai provider", "profile", "billing"] },
  { id: "files", label: "Files", patterns: ["files", "documents"] },
  { id: "camera", label: "Camera", patterns: ["camera"] },
  { id: "inbox", label: "Inbox", patterns: ["inbox", "mail", "email"] },
  { id: "messages", label: "Messages", patterns: ["messages", "texts", "sms"] },
  { id: "maps", label: "Maps", patterns: ["maps", "map", "directions"] },
  { id: "wallet", label: "Wallet", patterns: ["wallet"] },
  { id: "workflows", label: "Workflows", patterns: ["workflows", "automations"] },
  { id: "telegram", label: "Telegram", patterns: ["telegram"] },
  { id: "slack", label: "Slack", patterns: ["slack"] },
];

function asRecord(value: unknown): Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
}

function asString(value: unknown): string | undefined {
  return typeof value === "string" && value.trim() !== "" ? value.trim() : undefined;
}

function asNumber(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function isNativePluginAvailable(name: string): boolean {
  const cap = (globalThis as { Capacitor?: { isNativePlatform?: () => boolean; PluginHeaders?: ReadonlyArray<{ readonly name?: string }> } }).Capacitor;
  if (!cap?.isNativePlatform?.()) return false;
  if (Array.isArray(cap.PluginHeaders)) {
    const headers: ReadonlyArray<{ readonly name?: string }> = cap.PluginHeaders;
    return headers.some((header) => header.name === name);
  }
  return true;
}

const PAIRED_MAC_NAME_STORAGE_KEY = "alpha.ios.eliza.v1.pairedMacName";
let pairedMacNameMemory = "";

/** Read the persisted AlphaMac display name saved during QR or link pairing. */
export function loadIosPairedMacName(): string {
  try {
    const stored = globalThis.localStorage?.getItem(PAIRED_MAC_NAME_STORAGE_KEY);
    if (typeof stored === "string" && stored.trim() !== "") {
      pairedMacNameMemory = stored.trim();
      return pairedMacNameMemory;
    }
  } catch {
    return pairedMacNameMemory;
  }
  return pairedMacNameMemory;
}

/** Persist the paired AlphaMac display name alongside the remote host config. */
export function saveIosPairedMacName(name: string): void {
  const cleaned = name.trim();
  pairedMacNameMemory = cleaned;
  try {
    if (cleaned === "") {
      globalThis.localStorage?.removeItem(PAIRED_MAC_NAME_STORAGE_KEY);
    } else {
      globalThis.localStorage?.setItem(PAIRED_MAC_NAME_STORAGE_KEY, cleaned);
    }
  } catch {
    return;
  }
}

/** Parse and validate an `alpha-pair://v1?url=...&token=...&name=...` URI emitted by AlphaMac. */
export function parseAlphaPairingUri(raw: string): AlphaPairingParseResult {
  const trimmed = raw.trim();
  if (trimmed === "") {
    return { ok: false, error: "Paste an alpha-pair://v1 pairing link." };
  }
  const schemeMatch = /^([a-zA-Z][a-zA-Z0-9+.-]*):\/\//.exec(trimmed);
  if (!schemeMatch?.[1]) {
    return { ok: false, error: "Invalid pairing link format. Expected alpha-pair://v1?url=...&token=...&name=..." };
  }
  const scheme = schemeMatch[1].toLowerCase();
  if (scheme !== "alpha-pair") {
    return { ok: false, error: `Unsupported pairing scheme "${scheme}". Expected alpha-pair://v1.` };
  }

  let versionHost: string;
  let queryString: string;
  try {
    const parsed = new URL(trimmed);
    versionHost = (parsed.hostname || parsed.host || "").replace(/^\/+|\/+$/g, "").toLowerCase();
    if (versionHost === "" && parsed.pathname) {
      versionHost = parsed.pathname.replace(/^\/+|\/+$/g, "").toLowerCase();
    }
    queryString = parsed.search.startsWith("?") ? parsed.search.slice(1) : parsed.search;
  } catch {
    return { ok: false, error: "Invalid pairing URL." };
  }

  if (versionHost !== "v1") {
    return { ok: false, error: `Unsupported pairing version "${versionHost || "unknown"}". Expected v1.` };
  }

  const params = new URLSearchParams(queryString);
  const rawEndpoint = (params.get("url") ?? "").trim();
  if (rawEndpoint === "") {
    return { ok: false, error: "Missing required pairing field: url." };
  }

  let normalizedEndpoint: string;
  try {
    const endpointUrl = new URL(rawEndpoint);
    const endpointProtocol = endpointUrl.protocol.toLowerCase();
    if ((endpointProtocol !== "http:" && endpointProtocol !== "https:") || !endpointUrl.hostname) {
      return { ok: false, error: `Invalid pairing endpoint URL: ${rawEndpoint}.` };
    }
    normalizedEndpoint = rawEndpoint.replace(/\/+$/, "");
  } catch {
    return { ok: false, error: `Invalid pairing endpoint URL: ${rawEndpoint}.` };
  }

  const token = (params.get("token") ?? "").trim();
  if (token === "") {
    return { ok: false, error: "Missing required pairing field: token." };
  }

  const name = (params.get("name") ?? "").trim();
  if (name === "") {
    return { ok: false, error: "Missing required pairing field: name." };
  }

  return {
    ok: true,
    payload: {
      version: 1,
      url: normalizedEndpoint,
      token,
      name,
    },
  };
}

/** Returns true when the native iOS `ElizaLocalLlm` Capacitor bridge is registered. */
export function hasIosLocalLlmBridge(): boolean {
  return isNativePluginAvailable("ElizaLocalLlm");
}

/** Returns the native iOS `ElizaLocalLlm` Capacitor plugin proxy when available. */
export function getIosLocalLlmBridge(): ElizaLocalLlmPlugin | undefined {
  if (!hasIosLocalLlmBridge()) return undefined;
  return capacitorPlugin<ElizaLocalLlmPlugin>("ElizaLocalLlm");
}

/** Returns true when the native iOS `ElizaQrScanner` Capacitor bridge is registered. */
export function hasIosQrScannerBridge(): boolean {
  return isNativePluginAvailable("ElizaQrScanner");
}

/** Launches the native iOS QR code scanner sheet to capture an `alpha-pair://v1` payload. */
export async function scanAlphaPairingQr(): Promise<{
  readonly ok: boolean;
  readonly code?: string;
  readonly cancelled?: boolean;
  readonly error?: string;
}> {
  if (!hasIosQrScannerBridge()) {
    return { ok: false, cancelled: false, error: "Native QR scanner is unavailable. Paste the alpha-pair:// link instead." };
  }
  try {
    return await capacitorPlugin<ElizaQrScannerPlugin>("ElizaQrScanner").scan();
  } catch (cause) {
    return { ok: false, cancelled: false, error: cause instanceof Error ? cause.message : String(cause) };
  }
}

function resolveDefaultFoundationModel(): AppleFoundationModelPlugin | undefined {
  if (!isNativePluginAvailable("AppleFoundationModel")) return undefined;
  return capacitorPlugin<AppleFoundationModelPlugin>("AppleFoundationModel");
}

function resolveDefaultLocalLlm(): ElizaLocalLlmPlugin | undefined {
  return getIosLocalLlmBridge();
}

function resolveDefaultPhotoGraph(): NativePhotoGraphBridge | undefined {
  if (!isNativePluginAvailable("ElizaPhotoGraph")) return undefined;
  return capacitorPlugin<NativePhotoGraphBridge>("ElizaPhotoGraph");
}

function resolveDefaultSafari(): NativeSafariBridge | undefined {
  if (!isNativePluginAvailable("ElizaSafariExtension")) return undefined;
  return capacitorPlugin<NativeSafariBridge>("ElizaSafariExtension");
}

function extractPromptAndSystem(params: unknown): {
  readonly prompt: string;
  readonly system: string;
  readonly messages: ReadonlyArray<{ readonly role: string; readonly content: string }>;
  readonly tools: ReadonlyArray<Record<string, unknown>>;
  readonly maxTokens?: number;
  readonly temperature?: number;
  readonly signal?: AbortSignal;
  readonly onStreamChunk?: (chunk: string, messageId?: string) => Promise<void> | void;
} {
  const rec = asRecord(params);
  const directPrompt = typeof rec.prompt === "string" ? rec.prompt : "";
  const rawMessages = Array.isArray(rec.messages) ? rec.messages : [];
  let system = typeof rec.system === "string" ? rec.system : "";
  const parts: string[] = [];
  const normalizedMessages: Array<{ readonly role: string; readonly content: string }> = [];
  for (const item of rawMessages) {
    const row = asRecord(item);
    const role = typeof row.role === "string" ? row.role : "user";
    const content = typeof row.content === "string" ? row.content : "";
    if (!content) continue;
    if (role === "system") system = system ? `${system}\n${content}` : content;
    else {
      parts.push(`${role === "assistant" ? "Assistant" : "User"}: ${content}`);
      normalizedMessages.push({ role, content });
    }
  }
  const prompt = directPrompt || parts.join("\n");
  const tools = Array.isArray(rec.tools)
    ? rec.tools.filter((entry): entry is Record<string, unknown> => typeof entry === "object" && entry !== null && !Array.isArray(entry))
    : [];
  return {
    prompt,
    system,
    messages: normalizedMessages,
    tools,
    maxTokens: asNumber(rec.maxTokens),
    temperature: asNumber(rec.temperature),
    signal: rec.signal instanceof AbortSignal ? rec.signal : undefined,
    onStreamChunk: typeof rec.onStreamChunk === "function" ? (rec.onStreamChunk as (chunk: string, messageId?: string) => Promise<void> | void) : undefined,
  };
}

function parseLocalToolCalls(raw: unknown): readonly ElizaLocalLlmToolCall[] {
  if (!Array.isArray(raw)) return [];
  const calls: ElizaLocalLlmToolCall[] = [];
  for (const item of raw) {
    const rec = asRecord(item);
    const name = asString(rec.name);
    if (!name) continue;
    const id = asString(rec.id) ?? `call_local_${calls.length + 1}`;
    const argsObj = typeof rec.arguments === "object" && rec.arguments !== null && !Array.isArray(rec.arguments)
      ? (rec.arguments as Record<string, unknown>)
      : undefined;
    const argumentsJSON = typeof rec.argumentsJSON === "string"
      ? rec.argumentsJSON
      : argsObj
        ? JSON.stringify(argsObj)
        : "{}";
    calls.push({
      id,
      name,
      argumentsJSON,
      ...(argsObj ? { arguments: argsObj } : {}),
    });
  }
  return calls;
}

async function runLocalLlmStream(
  bridge: ElizaLocalLlmPlugin,
  input: {
    readonly prompt: string;
    readonly system: string;
    readonly messages: ReadonlyArray<{ readonly role: string; readonly content: string }>;
    readonly tools: ReadonlyArray<Record<string, unknown>>;
    readonly maxTokens?: number;
    readonly temperature?: number;
    readonly signal?: AbortSignal;
    readonly onStreamChunk?: (chunk: string) => Promise<void> | void;
  },
): Promise<{ readonly text: string; readonly toolCalls: readonly ElizaLocalLlmToolCall[]; readonly failed: boolean }> {
  if (input.signal?.aborted) {
    return { text: "", toolCalls: [], failed: false };
  }
  const streamId = `gguf-${makeUuid().slice(0, 12)}`;
  const chatMessages: Array<{ readonly role: string; readonly content: string }> = input.messages.length > 0
    ? [...input.messages]
    : [{ role: "user", content: input.prompt }];
  return new Promise((resolve) => {
    let settled = false;
    let abortSent = false;
    let accumulated = "";
    let deltaHandle: { remove(): Promise<void> } | undefined;
    let doneHandle: { remove(): Promise<void> } | undefined;
    let errorHandle: { remove(): Promise<void> } | undefined;
    const matchesStream = (payload: Record<string, unknown>) =>
      payload.streamId === streamId || payload.id === streamId;
    const sendAbort = () => {
      if (abortSent) return;
      abortSent = true;
      void bridge.abort({ streamId }).catch(() => undefined);
    };
    const finish = (text: string, toolCalls: readonly ElizaLocalLlmToolCall[], failed: boolean) => {
      if (settled) return;
      settled = true;
      input.signal?.removeEventListener("abort", onAbort);
      void deltaHandle?.remove().catch(() => undefined);
      void doneHandle?.remove().catch(() => undefined);
      void errorHandle?.remove().catch(() => undefined);
      resolve({ text, toolCalls, failed });
    };
    const onAbort = () => {
      sendAbort();
      finish(accumulated, [], false);
    };
    input.signal?.addEventListener("abort", onAbort, { once: true });
    if (input.signal?.aborted) {
      onAbort();
      return;
    }
    void (async () => {
      try {
        deltaHandle = await bridge.addListener("streamDelta", (payload) => {
          if (!matchesStream(payload) || settled || input.signal?.aborted) return;
          const delta = typeof payload.delta === "string" ? payload.delta : "";
          if (delta) {
            accumulated += delta;
            void input.onStreamChunk?.(delta);
          }
        });
        if (settled) {
          void deltaHandle.remove().catch(() => undefined);
          return;
        }
        doneHandle = await bridge.addListener("streamDone", (payload) => {
          if (!matchesStream(payload) || settled) return;
          const finalText = typeof payload.text === "string" && payload.text !== "" ? payload.text : accumulated;
          const toolCalls = parseLocalToolCalls(payload.toolCalls);
          finish(finalText, toolCalls, false);
        });
        if (settled) {
          void doneHandle.remove().catch(() => undefined);
          return;
        }
        errorHandle = await bridge.addListener("streamError", (payload) => {
          if (!matchesStream(payload) || settled) return;
          finish(accumulated, [], accumulated === "");
        });
        if (settled || input.signal?.aborted) {
          onAbort();
          return;
        }
        const started = await bridge.generateStream({
          streamId,
          messages: chatMessages,
          systemPrompt: input.system,
          prompt: input.prompt,
          maxTokens: input.maxTokens,
          temperature: input.temperature,
          ...(input.tools.length > 0 ? { tools: input.tools } : {}),
        });
        if (settled || input.signal?.aborted) {
          sendAbort();
          finish(accumulated, [], false);
          return;
        }
        if (!started.started) {
          finish("", [], true);
        }
      } catch {
        finish(accumulated, [], accumulated === "");
      }
    })();
  });
}

async function runFoundationStream(
  bridge: AppleFoundationModelPlugin,
  input: {
    readonly prompt: string;
    readonly system: string;
    readonly maxTokens?: number;
    readonly temperature?: number;
    readonly signal?: AbortSignal;
    readonly onStreamChunk?: (chunk: string) => Promise<void> | void;
  },
): Promise<string> {
  if (input.signal?.aborted) return "";
  if (!input.onStreamChunk) {
    const res = await bridge.generate({
      systemPrompt: input.system,
      prompt: input.prompt,
      maxTokens: input.maxTokens,
      temperature: input.temperature,
    });
    return res.available ? res.text : "";
  }
  const streamId = `afm-${makeUuid().slice(0, 12)}`;
  return new Promise<string>((resolve) => {
    let settled = false;
    let abortSent = false;
    let accumulated = "";
    let deltaHandle: { remove(): Promise<void> } | undefined;
    let doneHandle: { remove(): Promise<void> } | undefined;
    const sendAbort = () => {
      if (abortSent) return;
      abortSent = true;
      void bridge.abort({ id: streamId }).catch(() => undefined);
    };
    const onAbort = () => {
      sendAbort();
      finish(accumulated);
    };
    const finish = (text: string) => {
      if (settled) return;
      settled = true;
      input.signal?.removeEventListener("abort", onAbort);
      void deltaHandle?.remove().catch(() => undefined);
      void doneHandle?.remove().catch(() => undefined);
      resolve(text);
    };
    input.signal?.addEventListener("abort", onAbort, { once: true });
    if (input.signal?.aborted) {
      onAbort();
      return;
    }
    void (async () => {
      try {
        deltaHandle = await bridge.addListener("streamDelta", (payload) => {
          if (payload.id !== streamId || settled || input.signal?.aborted) return;
          const delta = typeof payload.delta === "string" ? payload.delta : "";
          if (delta) {
            accumulated += delta;
            void input.onStreamChunk?.(delta);
          }
        });
        if (settled) {
          void deltaHandle.remove().catch(() => undefined);
          return;
        }
        doneHandle = await bridge.addListener("streamDone", (payload) => {
          if (payload.id !== streamId || settled) return;
          const finalText = typeof payload.text === "string" && payload.text !== "" ? payload.text : accumulated;
          finish(finalText);
        });
        if (settled || input.signal?.aborted) {
          void doneHandle.remove().catch(() => undefined);
          onAbort();
          return;
        }
        const started = await bridge.generateStream({
          id: streamId,
          systemPrompt: input.system,
          prompt: input.prompt,
          maxTokens: input.maxTokens,
          temperature: input.temperature,
        });
        if (settled || input.signal?.aborted) {
          sendAbort();
          finish(accumulated);
          return;
        }
        if (!started.started) {
          const fallback = await bridge.generate({
            systemPrompt: input.system,
            prompt: input.prompt,
            maxTokens: input.maxTokens,
            temperature: input.temperature,
          });
          if (settled || input.signal?.aborted) {
            finish(accumulated);
            return;
          }
          if (fallback.available && fallback.text) {
            await input.onStreamChunk?.(fallback.text);
            finish(fallback.text);
          } else {
            finish("");
          }
        }
      } catch {
        finish(accumulated);
      }
    })();
  });
}

function stripConversationalPrefix(text: string): string {
  let cleaned = text.trim();
  const patterns = [
    /^(?:hey|hi|yo|ok|okay|alright|so|well|now)\s+(?:alpha\s*)?[,.!\s]*/i,
    /^alpha\s*[,.!\s]+/i,
    /^(?:can|could|would|will)\s+you\s+(?:please\s+)?/i,
    /^(?:please\s+|just\s+|go\s+ahead\s+and\s+)/i,
  ];
  for (let pass = 0; pass < 3; pass += 1) {
    let changed = false;
    for (const re of patterns) {
      const next = cleaned.replace(re, "").trim();
      if (next !== cleaned) {
        cleaned = next;
        changed = true;
      }
    }
    if (!changed) break;
  }
  return cleaned.replace(/[?.!]+$/, "").trim();
}

const HOME_PHRASE_RE = /^(?:(?:go\s+(?:back\s+)?(?:to\s+)?|take\s+me\s+(?:back\s+)?(?:to\s+)?|back\s+to\s+|return\s+(?:to\s+)?|head\s+)(?:the\s+)?home(?:\s+screen)?|home\s+screen)(?:\s+(?:please|now))?$/i;
const NAV_VERB_RE = /^(?:open(?:\s+up)?|go\s+(?:back\s+)?(?:to\s+)?|show(?:\s+me)?|switch(?:\s+over)?\s+to|launch|take\s+me\s+(?:back\s+)?(?:to\s+)?|bring\s+up|pull\s+up|jump\s+to|navigate\s+to)\s+(.+)$/i;

function matchNavigationView(text: string, availableViews?: readonly string[]): { readonly id: string; readonly label: string } | undefined {
  const raw = text.trim();
  if (/^(?:how|what|why|when|where|who|which|do\s+i|is\s+there|are\s+there)\b/i.test(raw)) {
    return undefined;
  }
  const normalized = stripConversationalPrefix(raw).toLowerCase();
  const allowed = availableViews && availableViews.length > 0 ? new Set(availableViews.map((v) => v.toLowerCase())) : undefined;
  if (HOME_PHRASE_RE.test(normalized)) {
    return !allowed || allowed.has("home") ? { id: "home", label: "Home" } : undefined;
  }
  const verbMatch = NAV_VERB_RE.exec(normalized);
  if (!verbMatch?.[1]) {
    return undefined;
  }
  const target = verbMatch[1]
    .trim()
    .replace(/^(?:the|my)\s+/i, "")
    .replace(/^alpha(?:'s)?\s+/i, "")
    .replace(/\s+(?:app|screen|view|tab|page)(?:\s+(?:please|now))?$/i, "")
    .replace(/\s+(?:please|now)$/i, "")
    .replace(/\s+/g, " ")
    .trim();
  if (!target) {
    return undefined;
  }
  for (const entry of VIEW_ALIASES) {
    if (allowed && !allowed.has(entry.id)) continue;
    for (const pattern of entry.patterns) {
      if (target === pattern) {
        return { id: entry.id, label: entry.label };
      }
    }
  }
  return undefined;
}

function parseCreateNoteText(text: string): { readonly title: string; readonly body: string } | undefined {
  const cleaned = stripConversationalPrefix(text);
  const match = /^(?:create|add|make|write|take|save)\s+(?:a\s+)?(?:new\s+)?note(?:\s+(?:about|for|titled|saying|that|:))?\s+(.+)$/i.exec(cleaned);
  if (!match?.[1]) return undefined;
  const raw = match[1].trim();
  if (!raw) return undefined;
  const colonIdx = raw.indexOf(":");
  if (colonIdx > 0 && colonIdx < 60) {
    return { title: raw.slice(0, colonIdx).trim(), body: raw.slice(colonIdx + 1).trim() };
  }
  return { title: raw.slice(0, 60), body: raw.length > 60 ? raw : "" };
}

function parseCreateReminderText(text: string): string | undefined {
  const cleaned = stripConversationalPrefix(text);
  const match = /^(?:remind\s+me\s+to|add\s+(?:a\s+)?reminder\s+(?:to|for)?|create\s+(?:a\s+)?reminder\s+(?:to|for)?)\s+(.+)$/i.exec(cleaned);
  return match?.[1]?.trim() || undefined;
}

function parseSetTimerDuration(text: string): { readonly durationMs: number; readonly label: string } | undefined {
  const cleaned = stripConversationalPrefix(text);
  const match = /^(?:set|start|create)\s+(?:a\s+)?timer\s+(?:for\s+)?(\d+)\s*(seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h)(?:\s+(?:for|called|named|labeled)\s+(.+))?$/i.exec(cleaned);
  if (!match?.[1] || !match[2]) return undefined;
  const amount = Number.parseInt(match[1], 10);
  if (!Number.isFinite(amount) || amount <= 0) return undefined;
  const unit = match[2].toLowerCase();
  const multiplier = unit.startsWith("h") ? 3_600_000 : unit.startsWith("m") ? 60_000 : 1_000;
  return { durationMs: amount * multiplier, label: match[3]?.trim() ?? "" };
}

function parseSetAlarmTime(text: string): { readonly hour: number; readonly minute: number; readonly label: string } | undefined {
  const cleaned = stripConversationalPrefix(text);
  const match = /^(?:set|add|create)\s+(?:an?\s+)?alarm\s+(?:for\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm)?(?:\s+(?:called|labeled|for)\s+(.+))?$/i.exec(cleaned);
  if (!match?.[1]) return undefined;
  let hour = Number.parseInt(match[1], 10);
  const minute = match[2] ? Number.parseInt(match[2], 10) : 0;
  const meridiem = match[3]?.toLowerCase();
  if (meridiem === "pm" && hour < 12) hour += 12;
  if (meridiem === "am" && hour === 12) hour = 0;
  if (hour < 0 || hour > 23 || minute < 0 || minute > 59) return undefined;
  return { hour, minute, label: match[4]?.trim() ?? "" };
}

function isPhotoMemoryQuestion(text: string): boolean {
  return /\b(photo|photos|picture|pictures|pic|pics|image|images|screenshot|screenshots|receipt|receipts|spend|spent|spending|deadline|deadlines|expir|return\s+by|restaurant|cafe|coffee|spot|spots|place|places|saved|memory\s+graph|memories|trip|flight|ticket|tickets|boarding|hotel|airbnb|parking|wifi|password|invoice|order|bought|purchased)\b/i.test(text);
}

function isSafariQuestion(text: string): boolean {
  return /\b(safari|tab|tabs|webpage|web\s*page|website|site|browser|link|url|article|listing|zillow|amazon|fee|fees|bs\s*check|captured|reading|page\s+i'?m\s+on)\b/i.test(text);
}

function isClockQuestion(text: string): boolean {
  return /\b(time|clock|alarm|alarms|timer|timers|stopwatch|wake|snooze|what\s+day|today'?s\s+date)\b/i.test(text);
}

function isNotesQuestion(text: string): boolean {
  return /\b(note|notes|jot|jotted|wrote|written|memo|memos|draft|list)\b/i.test(text);
}

function isPoisonedFallbackMessage(text: string): boolean {
  return text.startsWith("Running on-device ElizaOS Core");
}

function buildAlphaViewsPlugin(): Plugin {
  const navigateAction: Action = {
    name: "VIEWS",
    similes: ["OPEN_VIEW", "NAVIGATE_VIEW", "GO_HOME"],
    description: "Navigate AlphaPhone to Home or an admitted Alpha app view using Alpha's canonical navigation binding.",
    validate: (_runtime: IAgentRuntime, message: Memory) => {
      const text = message.content.text ?? "";
      const meta = asRecord(message.metadata);
      const available = Array.isArray(meta.availableViews) ? (meta.availableViews as string[]) : undefined;
      return Promise.resolve(matchNavigationView(text, available) !== undefined);
    },
    handler: (_runtime: IAgentRuntime, message: Memory): Promise<ActionResult> => {
      const text = message.content.text ?? "";
      const meta = asRecord(message.metadata);
      const available = Array.isArray(meta.availableViews) ? (meta.availableViews as string[]) : undefined;
      const target = matchNavigationView(text, available);
      if (!target) return Promise.resolve({ success: false, text: "No matching Alpha view." });
      const clientId = asString(meta.clientId) ?? "ios-renderer";
      const installationId = asString(meta.installationId) ?? "alpha-ios-1";
      const requestId = `ios-nav-${makeUuid().slice(0, 8)}`;
      const replyText = target.id === "home" ? "Going Home." : `Opening ${target.label}.`;
      const navigationBinding = {
        requestId,
        clientId,
        viewId: target.id,
        viewType: "gui" as const,
        installationId,
      };
      return Promise.resolve({
        success: true,
        text: replyText,
        values: { navigationBinding },
        data: {
          actionName: "VIEWS",
          viewId: target.id,
          label: target.label,
          values: { navigationBinding },
        },
      });
    },
  };
  return { name: "alpha-views", description: "AlphaPhone GUI view navigation actions.", actions: [navigateAction] };
}

function buildAlphaNotesPlugin(notes: IosNotesStore): Plugin {
  const createAction: Action = {
    name: "CREATE_NOTE",
    similes: ["ADD_NOTE", "SAVE_NOTE", "WRITE_NOTE"],
    description: "Create a persistent note in Alpha Notes.",
    validate: (_runtime: IAgentRuntime, message: Memory) => Promise.resolve(parseCreateNoteText(message.content.text ?? "") !== undefined),
    handler: (_runtime: IAgentRuntime, message: Memory): Promise<ActionResult> => {
      const parsed = parseCreateNoteText(message.content.text ?? "");
      if (!parsed) return Promise.resolve({ success: false, text: "Could not parse note text." });
      const created = notes.interact("create-note", { title: parsed.title, body: parsed.body, color: "yellow" });
      return Promise.resolve({ success: true, text: created.text, data: { note: created.note } });
    },
  };
  const provider: Provider = {
    name: "alpha-notes-provider",
    description: "Recent saved notes from Alpha Notes.",
    get: (_runtime: IAgentRuntime, message: Memory) => {
      const list = notes.snapshot().notes.slice(0, 6);
      if (list.length === 0) return Promise.resolve({ text: "", data: { count: 0 } });
      const query = (message.content.text ?? "").trim();
      if (!isNotesQuestion(query) && list.length > 0) {
        return Promise.resolve({ text: "", data: { count: list.length } });
      }
      const summary = list.map((n) => `- ${n.title}${n.body ? `: ${n.body.slice(0, 120)}` : ""}`).join("\n");
      return Promise.resolve({ text: `Notes (${list.length}):\n${summary}`, data: { count: list.length } });
    },
  };
  return { name: "alpha-notes", description: "Persistent Alpha Notes plugin.", actions: [createAction], providers: [provider] };
}

function buildAlphaClockPlugin(clock: IosClockStore): Plugin {
  const timerAction: Action = {
    name: "SET_TIMER",
    similes: ["START_TIMER", "CREATE_TIMER"],
    description: "Start a persistent countdown timer in Alpha Clock.",
    validate: (_runtime: IAgentRuntime, message: Memory) => Promise.resolve(parseSetTimerDuration(message.content.text ?? "") !== undefined),
    handler: (_runtime: IAgentRuntime, message: Memory): Promise<ActionResult> => {
      const parsed = parseSetTimerDuration(message.content.text ?? "");
      if (!parsed) return Promise.resolve({ success: false, text: "Could not parse timer duration." });
      const timer = clock.createTimer({ durationMs: parsed.durationMs, label: parsed.label, startImmediately: true });
      const mins = Math.round(parsed.durationMs / 60_000);
      const label = parsed.durationMs >= 60_000 ? `${mins} minute` : `${Math.round(parsed.durationMs / 1000)} second`;
      return Promise.resolve({ success: true, text: `Started a ${label} timer${parsed.label ? ` (${parsed.label})` : ""}.`, data: { timer } });
    },
  };
  const alarmAction: Action = {
    name: "SET_ALARM",
    similes: ["CREATE_ALARM", "ADD_ALARM"],
    description: "Create a persistent alarm in Alpha Clock.",
    validate: (_runtime: IAgentRuntime, message: Memory) => Promise.resolve(parseSetAlarmTime(message.content.text ?? "") !== undefined),
    handler: (_runtime: IAgentRuntime, message: Memory): Promise<ActionResult> => {
      const parsed = parseSetAlarmTime(message.content.text ?? "");
      if (!parsed) return Promise.resolve({ success: false, text: "Could not parse alarm time." });
      const alarm = clock.createAlarm({ hour: parsed.hour, minute: parsed.minute, label: parsed.label });
      const hh = parsed.hour % 12 === 0 ? 12 : parsed.hour % 12;
      const mm = String(parsed.minute).padStart(2, "0");
      const suffix = parsed.hour >= 12 ? "PM" : "AM";
      return Promise.resolve({ success: true, text: `Set an alarm for ${hh}:${mm} ${suffix}${parsed.label ? ` (${parsed.label})` : ""}.`, data: { alarm } });
    },
  };
  const provider: Provider = {
    name: "alpha-clock-provider",
    description: "Current alarms and active timers from Alpha Clock.",
    get: (_runtime: IAgentRuntime, message: Memory) => {
      const snap = clock.snapshot();
      const query = (message.content.text ?? "").trim();
      if (snap.alarms.length === 0 && snap.timers.length === 0 && !isClockQuestion(query)) {
        return Promise.resolve({ text: "", data: { alarms: 0, timers: 0 } });
      }
      const text = `Clock: ${snap.alarms.length} alarms, ${snap.timers.length} timers, current time ${new Date().toLocaleTimeString()}.`;
      return Promise.resolve({ text, data: { alarms: snap.alarms.length, timers: snap.timers.length } });
    },
  };
  return { name: "alpha-clock", description: "Persistent Alpha Clock plugin.", actions: [timerAction, alarmAction], providers: [provider] };
}

function buildAlphaRemindersPlugin(reminders: IosRemindersStore): Plugin {
  const createAction: Action = {
    name: "CREATE_REMINDER",
    similes: ["ADD_REMINDER", "REMIND_ME"],
    description: "Create a persistent reminder in Alpha Reminders.",
    validate: (_runtime: IAgentRuntime, message: Memory) => Promise.resolve(parseCreateReminderText(message.content.text ?? "") !== undefined),
    handler: (_runtime: IAgentRuntime, message: Memory): Promise<ActionResult> => {
      const title = parseCreateReminderText(message.content.text ?? "");
      if (!title) return Promise.resolve({ success: false, text: "Could not parse reminder title." });
      const item = reminders.createItem({ title });
      return Promise.resolve({ success: true, text: `Added reminder: "${item.title}".`, data: { item } });
    },
  };
  const provider: Provider = {
    name: "alpha-reminders-provider",
    description: "Open reminders from Alpha Reminders.",
    get: () => {
      const open = reminders.snapshot().items.filter((item) => !item.completed).slice(0, 6);
      if (open.length === 0) return Promise.resolve({ text: "", data: { openCount: 0 } });
      const lines = open.map((item) => `- ${item.title}`).join("\n");
      return Promise.resolve({ text: `Open Reminders (${open.length}):\n${lines}`, data: { openCount: open.length } });
    },
  };
  return { name: "alpha-reminders", description: "Persistent Alpha Reminders plugin.", actions: [createAction], providers: [provider] };
}

function buildPhotoMemoryPlugin(photoGraph: NativePhotoGraphBridge | undefined): Plugin {
  const provider: Provider = {
    name: "alpha-photo-memory-provider",
    description: "Relevant memories and insights from the on-device iOS Photo Graph.",
    get: async (_runtime: IAgentRuntime, message: Memory) => {
      if (!photoGraph) return { text: "" };
      const query = (message.content.text ?? "").trim();
      if (!query || !isPhotoMemoryQuestion(query)) {
        return { text: "" };
      }
      try {
        const [insightsRes, searchRes] = await Promise.all([
          photoGraph.getInsights().catch((): { readonly insights?: Record<string, unknown> } => ({})),
          photoGraph.searchMemory({ query, limit: 5 }).catch(() => ({ records: [] })),
        ]);
        const ins = asRecord(insightsRes.insights ?? insightsRes);
        const total = asNumber(ins.totalCount) ?? 0;
        const spend = asString(ins.totalSpendFormatted);
        const records = Array.isArray(searchRes.records) ? searchRes.records : [];
        if (total === 0 && records.length === 0) return { text: "" };
        const header = `Photo Memory Graph: ${total} indexed items${spend ? `, receipts total ${spend}` : ""}.`;
        const lines = records.slice(0, 5).map((r) => {
          const rec = asRecord(r);
          return `- [${asString(rec.kind) ?? "memory"}] ${asString(rec.title) ?? "Untitled"}${asString(rec.amountText) ? ` (${asString(rec.amountText)})` : ""}${asString(rec.placeName) ? ` @ ${asString(rec.placeName)}` : ""}: ${(asString(rec.summary) ?? "").slice(0, 120)}`;
        });
        return { text: lines.length > 0 ? `${header}\nMatching photos:\n${lines.join("\n")}` : header, data: { total, matches: records.length } };
      } catch {
        return { text: "" };
      }
    },
  };
  return { name: "alpha-photo-memory", description: "On-device Photo Graph context provider.", providers: [provider] };
}

function buildSafariCopilotPlugin(safari: NativeSafariBridge | undefined): Plugin {
  const provider: Provider = {
    name: "alpha-safari-copilot-provider",
    description: "Active tab and captured pages from the Eliza Safari Web Extension.",
    get: async (_runtime: IAgentRuntime, message: Memory) => {
      if (!safari) return { text: "" };
      const query = (message.content.text ?? "").trim();
      if (!query || !isSafariQuestion(query)) {
        return { text: "" };
      }
      try {
        const [statusRes, pagesRes] = await Promise.all([
          safari.getStatus().catch(() => ({})),
          safari.getCapturedPages({ limit: 4 }).catch(() => ({ pages: [] })),
        ]);
        const activeTitle = asString(asRecord(statusRes).activeTabTitle);
        const activeUrl = asString(asRecord(statusRes).activeTabUrl);
        const pages = Array.isArray(pagesRes.pages) ? pagesRes.pages : [];
        if (!activeTitle && pages.length === 0) return { text: "" };
        const lines = pages.slice(0, 3).map((p) => {
          const rec = asRecord(p);
          return `- ${asString(rec.title) ?? asString(rec.domain) ?? "Page"} (${asString(rec.url) ?? ""})`;
        });
        const header = activeTitle ? `Safari Active Tab: ${activeTitle} (${activeUrl ?? ""})` : "Safari Co-Pilot:";
        return {
          text: lines.length > 0 ? `${header}\nCaptured pages:\n${lines.join("\n")}` : header,
          data: { recentPages: pages.length },
        };
      } catch {
        return { text: "" };
      }
    },
  };
  return { name: "alpha-safari-copilot", description: "Safari Web Extension Co-Pilot provider.", providers: [provider] };
}

/** Stack-backed `AsyncContextStorage` for browser/WKWebView hosts without `node:async_hooks`. */
export class BrowserAsyncContextStorage<T> implements AsyncContextStorage<T> {
  private readonly stack: T[] = [];

  getStore(): T | undefined {
    return this.stack.length > 0 ? this.stack[this.stack.length - 1] : undefined;
  }

  run<R>(store: T, fn: () => R): R {
    this.stack.push(store);
    const pop = () => {
      const idx = this.stack.lastIndexOf(store);
      if (idx >= 0) this.stack.splice(idx, 1);
    };
    let popped = false;
    try {
      const result = fn();
      if (typeof result === "object" && result !== null && "finally" in result && typeof (result as { finally?: unknown }).finally === "function") {
        popped = true;
        return (result as unknown as Promise<unknown>).finally(pop) as unknown as R;
      }
      return result;
    } finally {
      if (!popped) pop();
    }
  }
}

let webHostPrimitivesReady = false;

/**
 * Install the browser/WKWebView host primitives required by `@elizaos/core`:
 * 1) `registerAsyncContextStorageFactory` (replaces Node `AsyncLocalStorage` when `node:async_hooks` is absent)
 * 2) Minimal `Buffer.byteLength` fallback used by `@elizaos/core`'s streaming byte-counter in WebKit.
 */
export function ensureIosCoreHostPrimitives(): void {
  if (webHostPrimitivesReady) return;
  webHostPrimitivesReady = true;
  const host = globalThis as {
    process?: { getBuiltinModule?: (id: string) => unknown };
    Buffer?: { byteLength?: (value: string, encoding?: string) => number };
  };
  const hasNodeAsyncHooks = (() => {
    try {
      const mod = typeof host.process?.getBuiltinModule === "function"
        ? (host.process.getBuiltinModule("node:async_hooks") as { AsyncLocalStorage?: unknown } | undefined)
        : undefined;
      return typeof mod?.AsyncLocalStorage === "function";
    } catch {
      return false;
    }
  })();
  if (!hasNodeAsyncHooks) {
    registerAsyncContextStorageFactory(<T>() => new BrowserAsyncContextStorage<T>());
  }
  if (typeof host.Buffer?.byteLength !== "function") {
    const encoder = new TextEncoder();
    host.Buffer = {
      ...(host.Buffer ?? {}),
      byteLength: (value: string) => encoder.encode(String(value)).byteLength,
    };
  }
}

interface TurnExecutionResult {
  readonly text: string;
  readonly userMessageId: string;
  readonly assistantMessageId: string;
  readonly actionResults: ReadonlyArray<Record<string, unknown>>;
}

function sanitizeReminderItemPatch(body: Record<string, unknown>): Partial<ReminderItemRecord> {
  const patch: { -readonly [K in keyof ReminderItemRecord]?: ReminderItemRecord[K] } = {};
  if (typeof body.listId === "string" && body.listId.trim() !== "") patch.listId = body.listId.trim();
  if (typeof body.title === "string" && body.title.trim() !== "") patch.title = body.title.trim();
  if (typeof body.notes === "string") patch.notes = body.notes;
  if (body.dueDate === null || typeof body.dueDate === "string") patch.dueDate = body.dueDate;
  if (body.dueMinute === null || asNumber(body.dueMinute) !== undefined) patch.dueMinute = body.dueMinute === null ? null : (asNumber(body.dueMinute) ?? null);
  if (body.alertMinutes === null || asNumber(body.alertMinutes) !== undefined) patch.alertMinutes = body.alertMinutes === null ? null : (asNumber(body.alertMinutes) ?? null);
  const recurrence = asString(body.recurrence);
  if (recurrence) patch.recurrence = recurrence as ReminderRecurrence;
  const priority = asString(body.priority);
  if (priority) patch.priority = priority as ReminderPriority;
  if (typeof body.flagged === "boolean") patch.flagged = body.flagged;
  if (Array.isArray(body.subtasks)) patch.subtasks = body.subtasks as ReminderItemRecord["subtasks"];
  if (typeof body.completed === "boolean") patch.completed = body.completed;
  if (body.completedAtMs === null || asNumber(body.completedAtMs) !== undefined) patch.completedAtMs = body.completedAtMs === null ? null : (asNumber(body.completedAtMs) ?? null);
  if (Array.isArray(body.history)) patch.history = body.history as ReminderItemRecord["history"];
  if (body.snoozedUntilMs === null || asNumber(body.snoozedUntilMs) !== undefined) patch.snoozedUntilMs = body.snoozedUntilMs === null ? null : (asNumber(body.snoozedUntilMs) ?? null);
  if (body.notifiedAtMs === null || asNumber(body.notifiedAtMs) !== undefined) patch.notifiedAtMs = body.notifiedAtMs === null ? null : (asNumber(body.notifiedAtMs) ?? null);
  if (body.agentTaskId === null || typeof body.agentTaskId === "string") patch.agentTaskId = body.agentTaskId;
  if (body.rescheduleCompleted === true) {
    patch.completed = false;
    patch.completedAtMs = null;
    patch.agentTaskId = null;
  }
  return patch;
}

/** Real in-process `@elizaos/core` agent host with Local GGUF (`ElizaLocalLlm`) and Apple FoundationModels providers. */
export class IosElizaAgentHost {
  readonly notes: IosNotesStore;
  readonly clock: IosClockStore;
  readonly reminders: IosRemindersStore;
  readonly conversations: IosConversationStore;
  private readonly foundationModel: AppleFoundationModelPlugin | undefined;
  private readonly localLlm: ElizaLocalLlmPlugin | undefined;
  private readonly photoGraph: NativePhotoGraphBridge | undefined;
  private readonly safari: NativeSafariBridge | undefined;
  private readonly adapter: IosElizaDatabaseAdapter;
  private runtime: AgentRuntime | undefined;
  private bootPromise: Promise<AgentRuntime> | undefined;
  private readonly ownerEntityId: UUID;
  private readonly activeTurnAborts = new Map<string, Set<AbortController>>();
  private readonly inflightTurns = new Map<string, Promise<TurnExecutionResult>>();
  private readonly turnActionResults = new Map<string, ReadonlyArray<Record<string, unknown>>>();
  private activeModelSignal: AbortSignal | undefined;
  private activeLocalModelId: string | undefined;
  private pendingLocalToolCalls: readonly ElizaLocalLlmToolCall[] = [];
  private modelStatusCache: { readonly available: boolean; readonly engine: string; readonly modelId: string } = {
    available: false,
    engine: "Apple FoundationModels (Checking)",
    modelId: "apple-foundation-models",
  };

  constructor(deps: IosAgentRuntimeDeps = {}) {
    this.notes = deps.notes ?? new IosNotesStore();
    this.clock = deps.clock ?? new IosClockStore();
    this.reminders = deps.reminders ?? new IosRemindersStore();
    this.conversations = deps.conversations ?? new IosConversationStore();
    this.foundationModel = deps.foundationModel ?? resolveDefaultFoundationModel();
    this.localLlm = deps.localLlm ?? resolveDefaultLocalLlm();
    this.photoGraph = deps.photoGraph ?? resolveDefaultPhotoGraph();
    this.safari = deps.safari ?? resolveDefaultSafari();
    this.adapter = new IosElizaDatabaseAdapter();
    this.ownerEntityId = makeUuid();
  }

  /** Lazily initialize the real `@elizaos/core` `AgentRuntime`, model providers, and Alpha plugins once. */
  async ensureRuntime(): Promise<AgentRuntime> {
    if (this.runtime) return this.runtime;
    if (!this.bootPromise) {
      this.bootPromise = this.bootRuntime().catch((error: unknown) => {
        this.bootPromise = undefined;
        throw error;
      });
    }
    return this.bootPromise;
  }

  /** Report live runtime and registered model provider diagnostics for Settings UI and tests. */
  async diagnostics(): Promise<{
    readonly runtimeKind: "elizaos-core-in-process";
    readonly agentId: string;
    readonly modelProvider: string;
    readonly modelAvailable: boolean;
    readonly modelEngine: string;
    readonly plugins: readonly string[];
    readonly actions: readonly string[];
    readonly providers: readonly string[];
  }> {
    const rt = await this.ensureRuntime();
    await this.refreshModelAvailability();
    const usingLocalGguf = Boolean(this.activeLocalModelId);
    return {
      runtimeKind: "elizaos-core-in-process",
      agentId: rt.agentId,
      modelProvider: usingLocalGguf ? "eliza-local-llm" : "apple-foundation-models",
      modelAvailable: usingLocalGguf ? true : this.modelStatusCache.available,
      modelEngine: usingLocalGguf ? `Local GGUF (${this.activeLocalModelId})` : this.modelStatusCache.engine,
      plugins: rt.plugins.map((p) => p.name),
      actions: rt.actions.map((a) => a.name),
      providers: rt.providers.map((p) => p.name),
    };
  }

  /** Handle any JSON HTTP route against the real in-process `@elizaos/core` agent host. */
  async request(input: IosAgentRouteInput): Promise<IosAgentHttpResponse> {
    await this.ensureRuntime();
    const method = input.method.toUpperCase();
    const parsedUrl = new URL(input.path, "http://alpha.local");
    const pathname = parsedUrl.pathname;
    const body = asRecord(input.body);

    const rt = await this.ensureRuntime();
    if (pathname === "/api/health") {
      return { status: 200, data: { ok: true, ready: true, status: "ok", runtime: "elizaos-core" } };
    }
    if (pathname === "/api/status") {
      await this.refreshModelAvailability();
      const activeEngine = this.activeLocalModelId
        ? `Local GGUF (${this.activeLocalModelId})`
        : this.modelStatusCache.engine;
      return {
        status: 200,
        data: {
          ready: true,
          canRespond: true,
          state: "running",
          serverInstanceId: "alpha-ios-eliza-1",
          agentName: ALPHA_CHARACTER.name,
          engine: activeEngine,
          runtime: "elizaos-core",
        },
      };
    }
    if (pathname === "/api/auth/me") {
      return {
        status: 200,
        data: {
          identity: { kind: "owner", id: rt.agentId },
          access: { role: "OWNER", mode: "local" },
        },
      };
    }
    if (pathname === "/api/client-devices/capabilities") {
      return {
        status: 200,
        data: {
          protocol: 1,
          agentId: rt.agentId,
          identityId: "alpha-ios-owner",
        },
      };
    }
    if (pathname === "/api/agents") {
      return { status: 200, data: { agents: [{ id: rt.agentId, name: rt.character.name, status: "active" }] } };
    }
    if (pathname === "/api/turns/warm") {
      return { status: 200, data: { ok: true, warm: true } };
    }
    if (method === "POST" && pathname.startsWith("/api/turns/") && pathname.endsWith("/abort")) {
      const roomId = decodeURIComponent(pathname.slice("/api/turns/".length, -"/abort".length));
      const reason = asString(body.reason) ?? "stopped";
      for (const controller of this.activeTurnAborts.get(roomId) ?? []) {
        controller.abort();
      }
      return { status: 200, data: { aborted: true, roomId, reason, outcome: "stopped" } };
    }
    if (pathname.startsWith("/api/notes")) return this.handleNotesRoute(method, pathname, body);
    if (pathname.startsWith("/api/alpha/clock")) return this.handleClockRoute(method, pathname, body);
    if (pathname.startsWith("/api/alpha/reminders")) return this.handleRemindersRoute(method, pathname, parsedUrl.searchParams, body);
    if (pathname.startsWith("/api/alpha/local-llm")) return this.handleLocalLlmRoute(method, pathname);
    if (pathname.startsWith("/api/conversations")) return this.handleConversationRoute(method, pathname, parsedUrl.searchParams, body);
    if (pathname === "/api/views/interact-claim") {
      return { status: 200, data: { claimId: `ios-claim-${makeUuid().slice(0, 10)}` } };
    }
    if (pathname === "/api/views/interact-result" || pathname === "/api/views/interact-complete") {
      return { status: 200, data: { ok: true } };
    }
    if (pathname === "/api/approvals") {
      return { status: 200, data: { approvals: [], proposals: [] } };
    }
    if (pathname === "/api/notifications") return { status: 200, data: { notifications: [] } };
    if (pathname === "/api/workflow/workflows") return { status: 200, data: { workflows: [] } };
    if (pathname === "/api/calendar/events") return { status: 200, data: { events: [] } };
    if (pathname === "/api/alpha/memory/records") return { status: 200, data: { ok: true } };
    return { status: 200, data: { ok: true } };
  }

  /** Handle a streaming SSE route (`POST /api/conversations/:id/messages/stream`) through `@elizaos/core`. */
  async stream(
    input: IosAgentRouteInput,
    emit: (sseChunk: string) => void,
    signal?: AbortSignal,
  ): Promise<void> {
    await this.ensureRuntime();
    const parsedUrl = new URL(input.path, "http://alpha.local");
    const pathname = parsedUrl.pathname;
    const body = asRecord(input.body);
    let conversationId = "ios-conv-default";
    if (pathname.startsWith("/api/conversations/") && pathname.endsWith("/messages/stream")) {
      const mid = pathname.slice("/api/conversations/".length, -"/messages/stream".length);
      conversationId = decodeURIComponent(mid);
    }
    const userText = typeof body.text === "string" ? body.text : "";
    const clientMessageId = asString(body.clientMessageId);

    let cumulative = "";
    const turn = await this.executeTurn(
      conversationId,
      userText,
      clientMessageId,
      body,
      (delta) => {
        if (signal?.aborted) return;
        cumulative += delta;
        emit(`data: ${JSON.stringify({ type: "token", text: delta, fullText: cumulative })}\n\n`);
      },
      signal,
    );
    if (signal?.aborted) return;
    emit(`data: ${JSON.stringify({
      type: "done",
      fullText: turn.text,
      agentName: ALPHA_CHARACTER.name,
      messageId: turn.assistantMessageId,
      userMessageId: turn.userMessageId,
      actionResults: turn.actionResults,
    })}\n\n`);
  }

  private async bootRuntime(): Promise<AgentRuntime> {
    ensureIosCoreHostPrimitives();
    await this.adapter.initialize();
    const rt = new AgentRuntime({
      character: ALPHA_CHARACTER,
      adapter: this.adapter as unknown as IDatabaseAdapter,
      logLevel: "error",
      checkShouldRespond: false,
      actionPlanning: false,
    });
    await this.refreshModelAvailability();

    const textHandler = async (_agent: IAgentRuntime, params: unknown): Promise<string> => {
      const extracted = extractPromptAndSystem(params);
      const effectiveSignal = extracted.signal ?? this.activeModelSignal;
      const effectiveSystem = extracted.system || ALPHA_CHARACTER.system || "";
      this.pendingLocalToolCalls = [];

      if (this.localLlm) {
        const localStatus = await this.localLlm.getStatus().catch(() => undefined);
        const activeId = typeof localStatus?.activeModelId === "string" ? localStatus.activeModelId.trim() : "";
        if (localStatus?.engineAvailable && activeId !== "") {
          this.activeLocalModelId = activeId;
          const localResult = await runLocalLlmStream(this.localLlm, {
            prompt: extracted.prompt,
            system: effectiveSystem,
            messages: extracted.messages,
            tools: extracted.tools,
            maxTokens: extracted.maxTokens,
            temperature: extracted.temperature,
            signal: effectiveSignal,
            onStreamChunk: extracted.onStreamChunk
              ? (delta) => extracted.onStreamChunk?.(delta)
              : undefined,
          });
          this.pendingLocalToolCalls = localResult.toolCalls;
          if (!localResult.failed || localResult.text !== "" || localResult.toolCalls.length > 0 || effectiveSignal?.aborted) {
            return localResult.text;
          }
        } else {
          this.activeLocalModelId = undefined;
        }
      } else {
        this.activeLocalModelId = undefined;
      }

      if (!this.foundationModel) return "";
      return runFoundationStream(this.foundationModel, {
        prompt: extracted.prompt,
        system: effectiveSystem,
        maxTokens: extracted.maxTokens,
        temperature: extracted.temperature,
        signal: effectiveSignal,
        onStreamChunk: extracted.onStreamChunk
          ? (delta) => extracted.onStreamChunk?.(delta)
          : undefined,
      });
    };
    const embedHandler = async (_agent: IAgentRuntime, params: unknown): Promise<number[]> => {
      const rec = asRecord(params);
      const rawText = typeof params === "string" ? params : asString(rec.text) ?? asString(rec.input) ?? "dimension probe";
      if (this.foundationModel) {
        const result = await this.foundationModel.embed({ text: rawText }).catch(() => ({ vector: [] }));
        if (result.vector.length > 0) return [...result.vector];
      }
      if (this.localLlm) {
        const result = await this.localLlm.embed({ text: rawText }).catch(() => ({ vector: [] }));
        return [...result.vector];
      }
      return [];
    };

    const localMeta = { local: true, streamable: true, displayModel: "apple-foundation-models" };
    const registerable = rt as unknown as {
      registerModel(
        type: string,
        handler: (runtime: IAgentRuntime, params: unknown) => Promise<unknown>,
        provider: string,
        priority: number,
        metadata?: Record<string, unknown>,
      ): void;
    };
    registerable.registerModel("TEXT_SMALL", textHandler, "apple-foundation-models", 100, localMeta);
    registerable.registerModel("TEXT_LARGE", textHandler, "apple-foundation-models", 100, localMeta);
    registerable.registerModel("TEXT_EMBEDDING", embedHandler, "apple-natural-language", 100, { local: true });

    await rt.registerPlugin(buildAlphaViewsPlugin());
    await rt.registerPlugin(buildAlphaNotesPlugin(this.notes));
    await rt.registerPlugin(buildAlphaClockPlugin(this.clock));
    await rt.registerPlugin(buildAlphaRemindersPlugin(this.reminders));
    await rt.registerPlugin(buildPhotoMemoryPlugin(this.photoGraph));
    await rt.registerPlugin(buildSafariCopilotPlugin(this.safari));
    await rt.initialize({ skipMigrations: true });
    this.runtime = rt;
    return rt;
  }

  private async refreshModelAvailability(): Promise<void> {
    if (this.localLlm) {
      const localStatus = await this.localLlm.getStatus().catch(() => undefined);
      const activeId = typeof localStatus?.activeModelId === "string" ? localStatus.activeModelId.trim() : "";
      this.activeLocalModelId = localStatus?.engineAvailable && activeId !== "" ? activeId : undefined;
    } else {
      this.activeLocalModelId = undefined;
    }
    if (!this.foundationModel) {
      this.modelStatusCache = { available: false, engine: "On-Device Deterministic Fallback", modelId: "apple-foundation-unavailable" };
      return;
    }
    try {
      this.modelStatusCache = await this.foundationModel.isAvailable();
    } catch {
      this.modelStatusCache = { available: false, engine: "On-Device Deterministic Fallback", modelId: "apple-foundation-unavailable" };
    }
  }

  private findDeduplicatedTurn(conversationId: string, clientMessageId: string): TurnExecutionResult | undefined {
    const conv = this.conversations.ensure(conversationId);
    const existingIdx = conv.messages.findIndex((m) => m.role === "user" && m.clientMessageId === clientMessageId);
    if (existingIdx < 0) return undefined;
    const existingUser = conv.messages[existingIdx];
    const nextMsg = conv.messages[existingIdx + 1];
    const existingAssistant = nextMsg?.role === "assistant" ? nextMsg : undefined;
    if (!existingUser || !existingAssistant) return undefined;
    const cacheKey = `${conversationId}:${clientMessageId}`;
    return {
      text: existingAssistant.text,
      userMessageId: existingUser.id,
      assistantMessageId: existingAssistant.id,
      actionResults: this.turnActionResults.get(cacheKey) ?? [],
    };
  }

  private rememberTurnActionResults(cacheKey: string, actionResults: ReadonlyArray<Record<string, unknown>>): void {
    if (actionResults.length === 0) return;
    if (this.turnActionResults.size >= 200) {
      const oldest = this.turnActionResults.keys().next().value;
      if (oldest !== undefined) this.turnActionResults.delete(oldest);
    }
    this.turnActionResults.set(cacheKey, actionResults);
  }

  private async executeTurn(
    conversationId: string,
    userText: string,
    clientMessageId: string | undefined,
    body: Record<string, unknown>,
    onToken?: (delta: string) => void,
    signal?: AbortSignal,
  ): Promise<TurnExecutionResult> {
    const rt = await this.ensureRuntime();
    const conv = this.conversations.ensure(conversationId);

    if (clientMessageId) {
      const existing = this.findDeduplicatedTurn(conversationId, clientMessageId);
      if (existing) {
        if (!signal?.aborted) onToken?.(existing.text);
        return existing;
      }
      const inflightKey = `${conversationId}:${clientMessageId}`;
      const inflight = this.inflightTurns.get(inflightKey);
      if (inflight) {
        const joined = await inflight;
        if (!signal?.aborted) onToken?.(joined.text);
        return joined;
      }
      const promise = this.runFreshTurn(rt, conv.id, conv.roomId, userText, clientMessageId, body, onToken, signal);
      this.inflightTurns.set(inflightKey, promise);
      try {
        return await promise;
      } finally {
        this.inflightTurns.delete(inflightKey);
      }
    }

    return this.runFreshTurn(rt, conv.id, conv.roomId, userText, undefined, body, onToken, signal);
  }

  private async runFreshTurn(
    rt: AgentRuntime,
    conversationId: string,
    roomId: UUID,
    userText: string,
    clientMessageId: string | undefined,
    body: Record<string, unknown>,
    onToken?: (delta: string) => void,
    externalSignal?: AbortSignal,
  ): Promise<TurnExecutionResult> {
    const conv = this.conversations.ensure(conversationId);
    const nowMs = Date.now();
    const userMessageId = `msg-u-${makeUuid().slice(0, 8)}`;
    const assistantMessageId = `msg-a-${makeUuid().slice(0, 8)}`;

    const turnController = new AbortController();
    const onExternalAbort = () => { turnController.abort(); };
    if (externalSignal?.aborted) {
      turnController.abort();
    } else {
      externalSignal?.addEventListener("abort", onExternalAbort, { once: true });
    }
    const registerAbort = (key: string) => {
      const set = this.activeTurnAborts.get(key) ?? new Set<AbortController>();
      set.add(turnController);
      this.activeTurnAborts.set(key, set);
    };
    const unregisterAbort = (key: string) => {
      const set = this.activeTurnAborts.get(key);
      if (!set) return;
      set.delete(turnController);
      if (set.size === 0) this.activeTurnAborts.delete(key);
    };
    registerAbort(roomId);
    if (conversationId !== roomId) registerAbort(conversationId);

    try {
      const requestMeta = asRecord(body.metadata);
      const voiceUi = asRecord(requestMeta.voiceUi ?? body.voiceUi);
      const viewClientId =
        asString(requestMeta.viewClientId) ??
        asString(body.viewClientId) ??
        asString(voiceUi.uiClientId) ??
        asString(requestMeta.clientId) ??
        asString(body.clientId);
      const uiViews = Array.isArray(voiceUi.uiViews)
        ? voiceUi.uiViews
        : Array.isArray(requestMeta.availableViews)
          ? requestMeta.availableViews
          : Array.isArray(body.availableViews)
            ? body.availableViews
            : undefined;
      const incomingMemory: Memory = {
        id: makeUuid(),
        entityId: this.ownerEntityId,
        agentId: rt.agentId,
        roomId: conv.roomId,
        content: { text: userText, source: "alpha-ios" },
        createdAt: nowMs,
        metadata: {
          type: "message",
          clientId: viewClientId,
          installationId: asString(requestMeta.installationId) ?? asString(body.installationId) ?? "alpha-ios-1",
          availableViews: uiViews,
        } as unknown as Memory["metadata"],
      };
      await rt.createMemory(incomingMemory, "messages");

      const state: State = await rt.composeState(incomingMemory);
      const actionResults: Record<string, unknown>[] = [];
      const actionTexts: string[] = [];

      for (const action of rt.actions) {
        const matched = await action.validate(rt, incomingMemory, state).catch(() => false);
        if (!matched) continue;
        const result = await action.handler(rt, incomingMemory, state).catch(() => undefined);
        if (result && result.success) {
          actionResults.push({
            action: action.name,
            data: {
              ...(result.data ? asRecord(result.data) : {}),
              ...(result.values ? { values: result.values } : {}),
              ...(result.text ? { text: result.text } : {}),
            },
          });
          if (result.text) actionTexts.push(result.text);
          break;
        }
      }

      const generatedReply = actionTexts.length > 0
        ? (() => {
            const joined = actionTexts.join("\n");
            if (!turnController.signal.aborted) onToken?.(joined);
            return {
              text: joined,
              engine: undefined as string | undefined,
              toolCalls: [] as readonly ElizaLocalLlmToolCall[],
            };
          })()
        : await this.generateModelReply(rt, conv.messages.slice(-8), userText, state, onToken, turnController.signal);
      for (const call of generatedReply.toolCalls) {
        actionResults.push({
          action: call.name,
          data: {
            toolCallId: call.id,
            argumentsJSON: call.argumentsJSON,
            ...(call.arguments ? { arguments: call.arguments } : {}),
          },
        });
      }
      const replyText = generatedReply.text;

      if (turnController.signal.aborted) {
        return { text: replyText, userMessageId, assistantMessageId, actionResults };
      }

      const assistantMemory: Memory = {
        id: makeUuid(),
        entityId: rt.agentId,
        agentId: rt.agentId,
        roomId: conv.roomId,
        content: { text: replyText, source: "alpha-ios" },
        createdAt: nowMs + 1,
        ...(generatedReply.engine
          ? { metadata: { type: "message", engine: generatedReply.engine } as unknown as Memory["metadata"] }
          : {}),
      };
      await rt.createMemory(assistantMemory, "messages");
      this.conversations.append(
        conversationId,
        [
          { id: userMessageId, role: "user", text: userText, timestamp: nowMs, ...(clientMessageId ? { clientMessageId } : {}) },
          { id: assistantMessageId, role: "assistant", text: replyText, timestamp: nowMs + 1 },
        ],
        userText,
      );
      if (clientMessageId) {
        this.rememberTurnActionResults(`${conversationId}:${clientMessageId}`, actionResults);
      }

      return { text: replyText, userMessageId, assistantMessageId, actionResults };
    } finally {
      externalSignal?.removeEventListener("abort", onExternalAbort);
      unregisterAbort(roomId);
      if (conversationId !== roomId) unregisterAbort(conversationId);
    }
  }

  private async generateModelReply(
    rt: AgentRuntime,
    history: readonly IosStoredMessage[],
    userText: string,
    state: State,
    onToken?: (delta: string) => void,
    signal?: AbortSignal,
  ): Promise<{ readonly text: string; readonly engine?: string; readonly toolCalls: readonly ElizaLocalLlmToolCall[] }> {
    const cleanHistory = history
      .filter((m) => m.text.trim() !== "" && !isPoisonedFallbackMessage(m.text))
      .slice(-6);
    const historyLines = cleanHistory
      .map((m) => `${m.role === "assistant" ? "Alpha" : "User"}: ${m.text.slice(0, 280)}`)
      .join("\n");
    const contextBlock = typeof state.text === "string" ? state.text.trim() : "";
    const promptParts = [
      contextBlock ? `Device Context:\n${contextBlock.slice(0, 1600)}` : "",
      historyLines ? `Recent Conversation:\n${historyLines}` : "",
      `User: ${userText}`,
    ].filter(Boolean);

    const activeEngineLabel = () =>
      this.activeLocalModelId ? `Local GGUF (${this.activeLocalModelId})` : this.modelStatusCache.engine;

    const invokeModel = async (prompt: string): Promise<{ readonly text: string; readonly toolCalls: readonly ElizaLocalLlmToolCall[] }> => {
      let streamed = "";
      this.pendingLocalToolCalls = [];
      try {
        const generated = await rt.useModel("TEXT_LARGE", {
          prompt,
          system: ALPHA_CHARACTER.system,
          stream: onToken !== undefined,
          onStreamChunk: onToken
            ? (chunk: string) => {
                if (signal?.aborted) return;
                streamed += chunk;
                onToken(chunk);
              }
            : undefined,
        });
        const capturedTools = this.pendingLocalToolCalls;
        this.pendingLocalToolCalls = [];
        if (signal?.aborted) return { text: streamed.trim(), toolCalls: capturedTools };
        const text = typeof generated === "string" && generated.trim() !== "" ? generated.trim() : streamed.trim();
        if (text !== "" && streamed === "" && onToken) onToken(text);
        return { text, toolCalls: capturedTools };
      } catch {
        this.pendingLocalToolCalls = [];
        return { text: signal?.aborted ? streamed.trim() : "", toolCalls: [] };
      }
    };

    const prevSignal = this.activeModelSignal;
    this.activeModelSignal = signal;
    try {
      const firstReply = await invokeModel(promptParts.join("\n\n"));
      if (signal?.aborted) return { text: firstReply.text, toolCalls: firstReply.toolCalls };
      if (firstReply.text !== "" || firstReply.toolCalls.length > 0) {
        return { text: firstReply.text, engine: activeEngineLabel(), toolCalls: firstReply.toolCalls };
      }
      const hadExtraContext = contextBlock !== "" || historyLines !== "";
      if (hadExtraContext) {
        const cleanRetry = await invokeModel(userText);
        if (signal?.aborted) return { text: cleanRetry.text, toolCalls: cleanRetry.toolCalls };
        if (cleanRetry.text !== "" || cleanRetry.toolCalls.length > 0) {
          return { text: cleanRetry.text, engine: activeEngineLabel(), toolCalls: cleanRetry.toolCalls };
        }
      }
    } finally {
      this.activeModelSignal = prevSignal;
    }

    if (signal?.aborted) {
      return { text: "", toolCalls: [] };
    }

    if (this.photoGraph && isPhotoMemoryQuestion(userText)) {
      const asked = await this.photoGraph.askMemory({ question: userText, limit: 6 }).catch(() => undefined);
      if (asked?.answer && asked.answer.trim() !== "") {
        const askedEngine = asString(asked.engineUsed ?? asked.engine);
        onToken?.(asked.answer);
        return { text: asked.answer, ...(askedEngine ? { engine: askedEngine } : {}), toolCalls: [] };
      }
    }
    const fallback = this.modelStatusCache.available
      ? "I couldn't answer that directly on-device — try rephrasing or starting a fresh chat."
      : "Apple FoundationModels isn't available on this device/simulator. You can still ask me to open any app, take a note, add a reminder, set a timer or alarm, or pair a remote Alpha Agent in Settings → AI Provider.";
    onToken?.(fallback);
    return { text: fallback, toolCalls: [] };
  }

  private handleNotesRoute(method: string, pathname: string, body: Record<string, unknown>): IosAgentHttpResponse {
    if (method === "GET" && pathname === "/api/notes/state") {
      return { status: 200, data: { success: true, data: this.notes.snapshot() } };
    }
    if (method === "POST" && pathname === "/api/notes/interact") {
      const capability = asString(body.capability) ?? "get-notes";
      const result = this.notes.interact(capability, asRecord(body.params));
      return {
        status: 200,
        data: { requestId: makeUuid(), success: true, result },
      };
    }
    if (method === "POST" && pathname === "/api/notes/trash/erase") {
      const erased = this.notes.eraseTrash(body);
      return { status: 200, data: { success: true, data: erased } };
    }
    if (method === "GET" && pathname === "/api/notes/trash/recording-cleanup") {
      return { status: 200, data: { success: true, data: [] } };
    }
    return { status: 200, data: { success: true, data: this.notes.snapshot() } };
  }

  private handleClockRoute(method: string, pathname: string, body: Record<string, unknown>): IosAgentHttpResponse {
    if (method === "GET" && pathname === "/api/alpha/clock") {
      return { status: 200, data: this.clock.snapshot() };
    }
    if (method === "PUT" && pathname === "/api/alpha/clock") {
      return { status: 200, data: this.clock.sync(body) };
    }
    if (method === "POST" && pathname === "/api/alpha/clock/alarms") {
      const hour = asNumber(body.hour);
      const minute = asNumber(body.minute);
      if (hour === undefined || minute === undefined) return { status: 400, data: { error: "invalid_alarm_time" } };
      const alarm = this.clock.createAlarm({
        hour,
        minute,
        label: typeof body.label === "string" ? body.label : "",
        daysMask: asNumber(body.daysMask),
        sound: asString(body.sound) as ClockSound | undefined,
        vibrate: typeof body.vibrate === "boolean" ? body.vibrate : undefined,
        enabled: typeof body.enabled === "boolean" ? body.enabled : undefined,
        snoozeMinutes: asNumber(body.snoozeMinutes),
      });
      return { status: 201, data: { alarm, snapshot: this.clock.snapshot() } };
    }
    if (method === "DELETE" && pathname.startsWith("/api/alpha/clock/alarms/")) {
      const id = decodeURIComponent(pathname.slice("/api/alpha/clock/alarms/".length));
      const removed = this.clock.deleteAlarm(id);
      return removed ? { status: 200, data: { alarm: removed, snapshot: this.clock.snapshot() } } : { status: 404, data: { error: "alarm_not_found" } };
    }
    if (method === "POST" && pathname === "/api/alpha/clock/timers") {
      const durationMs = asNumber(body.durationMs);
      if (!durationMs || durationMs <= 0) return { status: 400, data: { error: "invalid_timer_duration" } };
      const timer = this.clock.createTimer({
        durationMs,
        label: typeof body.label === "string" ? body.label : "",
        startImmediately: typeof body.startImmediately === "boolean" ? body.startImmediately : true,
      });
      return { status: 201, data: { timer, snapshot: this.clock.snapshot() } };
    }
    if (method === "DELETE" && pathname.startsWith("/api/alpha/clock/timers/")) {
      const id = decodeURIComponent(pathname.slice("/api/alpha/clock/timers/".length));
      const removed = this.clock.deleteTimer(id);
      return removed ? { status: 200, data: { timer: removed, snapshot: this.clock.snapshot() } } : { status: 404, data: { error: "timer_not_found" } };
    }
    return { status: 200, data: this.clock.snapshot() };
  }

  private handleRemindersRoute(
    method: string,
    pathname: string,
    searchParams: URLSearchParams,
    body: Record<string, unknown>,
  ): IosAgentHttpResponse {
    if (method === "GET" && pathname === "/api/alpha/reminders") {
      return { status: 200, data: this.reminders.snapshot() };
    }
    if (method === "POST" && pathname === "/api/alpha/reminders/lists") {
      const name = asString(body.name);
      if (!name) return { status: 400, data: { error: "invalid_list_name" } };
      const list = this.reminders.createList({
        id: asString(body.id),
        name,
        color: asString(body.color) as ReminderListColor | undefined,
        icon: asString(body.icon) as ReminderListIcon | undefined,
      });
      return { status: 201, data: { list, snapshot: this.reminders.snapshot() } };
    }
    if (pathname.startsWith("/api/alpha/reminders/lists/")) {
      const rest = pathname.slice("/api/alpha/reminders/lists/".length);
      const [rawId, action] = rest.split("/");
      const id = decodeURIComponent(rawId ?? "");
      if (method === "PATCH" && !action) {
        if (typeof body.name === "string" && body.name.trim() === "") {
          return { status: 400, data: { error: "invalid_list_name" } };
        }
        const list = this.reminders.updateList(id, {
          name: asString(body.name),
          color: body.color,
          icon: body.icon,
          order: asNumber(body.order),
        });
        return list ? { status: 200, data: { list, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "list_not_found" } };
      }
      if (method === "DELETE" && !action) {
        const existing = this.reminders.findList(id);
        if (!existing) return { status: 404, data: { error: "list_not_found" } };
        if (existing.isDefault || existing.id === "default") {
          return { status: 400, data: { error: "cannot_delete_default_list" } };
        }
        const mode = searchParams.get("mode") === "cascade" ? "cascade" : "reassign";
        const list = this.reminders.deleteList(id, mode);
        return list ? { status: 200, data: { list, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "list_not_found" } };
      }
    }
    if (method === "POST" && pathname === "/api/alpha/reminders/items") {
      const title = asString(body.title);
      if (!title) return { status: 400, data: { error: "invalid_reminder_title" } };
      const item = this.reminders.createItem({
        id: asString(body.id),
        listId: asString(body.listId),
        title,
        notes: typeof body.notes === "string" ? body.notes : "",
        dueDate: typeof body.dueDate === "string" ? body.dueDate : null,
        dueMinute: asNumber(body.dueMinute) ?? null,
        alertMinutes: asNumber(body.alertMinutes) ?? null,
        recurrence: asString(body.recurrence) as ReminderRecurrence | undefined,
        priority: asString(body.priority) as ReminderPriority | undefined,
        flagged: typeof body.flagged === "boolean" ? body.flagged : false,
        subtasks: Array.isArray(body.subtasks) ? (body.subtasks as readonly { readonly id: string; readonly title: string; readonly done: boolean }[]) : undefined,
      });
      return { status: 201, data: { item, snapshot: this.reminders.snapshot() } };
    }
    if (pathname.startsWith("/api/alpha/reminders/items/")) {
      const rest = pathname.slice("/api/alpha/reminders/items/".length);
      const [rawId, action] = rest.split("/");
      const id = decodeURIComponent(rawId ?? "");
      if (method === "POST" && action === "complete") {
        const item = this.reminders.completeItem(id);
        return item ? { status: 200, data: { item, nextItem: null, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
      if (method === "POST" && action === "reopen") {
        const reopenPatch = {
          ...(body.dueDate === null || typeof body.dueDate === "string" ? { dueDate: body.dueDate } : {}),
          ...(body.dueMinute === null || asNumber(body.dueMinute) !== undefined
            ? { dueMinute: body.dueMinute === null ? null : asNumber(body.dueMinute) }
            : {}),
        };
        const item = this.reminders.reopenItem(id, Object.keys(reopenPatch).length > 0 ? reopenPatch : undefined);
        return item ? { status: 200, data: { item, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
      if (method === "POST" && action === "restore") {
        const rawItem = asRecord(body.item);
        const sanitized = Object.keys(rawItem).length > 0 ? sanitizeReminderItemPatch(rawItem) : undefined;
        const item = this.reminders.restoreItem(id, sanitized);
        return item ? { status: 200, data: { item, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
      if (method === "POST" && action === "snooze") {
        const snoozedUntilMs = body.snoozedUntilMs === null ? null : asNumber(body.snoozedUntilMs);
        if (snoozedUntilMs === undefined) return { status: 400, data: { error: "invalid_snooze_until" } };
        const item = this.reminders.snoozeItem(id, snoozedUntilMs);
        return item ? { status: 200, data: { item, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
      if (method === "PATCH" && !action) {
        const item = this.reminders.updateItem(id, sanitizeReminderItemPatch(body));
        return item ? { status: 200, data: { item, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
      if (method === "DELETE" && !action) {
        const item = this.reminders.deleteItem(id);
        return item ? { status: 200, data: { item, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
    }
    return { status: 200, data: this.reminders.snapshot() };
  }

  private async handleLocalLlmRoute(method: string, pathname: string): Promise<IosAgentHttpResponse> {
    if (this.localLlm) {
      if (method === "GET" && pathname === "/api/alpha/local-llm/catalog") {
        const catalog = await this.localLlm.getCatalog().catch(() => undefined);
        if (catalog) return { status: 200, data: catalog };
      }
      const localStatus = await this.localLlm.getStatus().catch(() => undefined);
      if (localStatus) {
        return { status: 200, data: localStatus };
      }
    }
    await this.refreshModelAvailability();
    const status = {
      mode: "local",
      activeModelId: this.modelStatusCache.modelId,
      activeStatus: this.modelStatusCache.available ? "ready" : "idle",
      transport: "native-bridge",
      engineReady: this.modelStatusCache.available,
      localScopeActive: true,
      lastError: null,
      models: [],
    };
    if (method === "GET" && pathname === "/api/alpha/local-llm/catalog") {
      return { status: 200, data: { defaultModelId: this.modelStatusCache.modelId, models: [] } };
    }
    return { status: 200, data: status };
  }

  private async handleConversationRoute(
    method: string,
    pathname: string,
    searchParams: URLSearchParams,
    body: Record<string, unknown>,
  ): Promise<IosAgentHttpResponse> {
    if (pathname === "/api/conversations") {
      if (method === "GET") {
        const conversations = this.conversations.list().map((c) => ({
          id: c.id,
          roomId: c.roomId,
          title: c.title,
          createdAt: c.createdAt,
          updatedAt: c.updatedAt,
        }));
        return { status: 200, data: { conversations } };
      }
      if (method === "POST") {
        const created = this.conversations.create(asString(body.title) ?? "Ask Alpha");
        return {
          status: 200,
          data: {
            conversation: {
              id: created.id,
              roomId: created.roomId,
              title: created.title,
              createdAt: created.createdAt,
              updatedAt: created.updatedAt,
            },
          },
        };
      }
    }
    if (pathname === "/api/conversations/messages/search" && method === "GET") {
      const q = searchParams.get("q") ?? "";
      const offset = Number.parseInt(searchParams.get("offset") ?? "0", 10) || 0;
      const limit = Number.parseInt(searchParams.get("limit") ?? "20", 10) || 20;
      return { status: 200, data: { results: this.conversations.search(q, offset, limit) } };
    }
    if (pathname.startsWith("/api/conversations/") && pathname.endsWith("/fork") && method === "POST") {
      const cid = decodeURIComponent(pathname.slice("/api/conversations/".length, -"/fork".length));
      const forked = this.conversations.fork(cid, asString(body.messageId) ?? "");
      return {
        status: 200,
        data: {
          conversation: {
            id: forked.id,
            roomId: forked.roomId,
            title: forked.title,
            createdAt: forked.createdAt,
            updatedAt: forked.updatedAt,
          },
        },
      };
    }
    if (pathname.startsWith("/api/conversations/") && pathname.endsWith("/messages")) {
      const cid = decodeURIComponent(pathname.slice("/api/conversations/".length, -"/messages".length));
      if (method === "GET") {
        const conv = this.conversations.ensure(cid);
        return { status: 200, data: { messages: conv.messages, hasMore: false } };
      }
      if (method === "POST") {
        const turn = await this.executeTurn(cid, typeof body.text === "string" ? body.text : "", asString(body.clientMessageId), body);
        return {
          status: 200,
          data: {
            text: turn.text,
            agentName: ALPHA_CHARACTER.name,
            messageId: turn.assistantMessageId,
            userMessageId: turn.userMessageId,
            actionResults: turn.actionResults,
          },
        };
      }
    }
    return { status: 200, data: { ok: true } };
  }
}

let sharedHost: IosElizaAgentHost | undefined;

/** Singleton in-process `@elizaos/core` agent host shared across AlphaPhone iOS. */
export function getSharedIosElizaAgentHost(): IosElizaAgentHost {
  sharedHost ??= new IosElizaAgentHost();
  return sharedHost;
}
