// spec/app/platform/index.md, "Story: Talk to the resident agent"
import {
  AgentRuntime,
  registerAsyncContextStorageFactory,
  type Action,
  type ActionParameter,
  type ActionParameters,
  type ActionResult,
  type AsyncContextStorage,
  type Character,
  type HandlerOptions,
  type IDatabaseAdapter,
  type IAgentRuntime,
  type JSONSchema,
  type Memory,
  type Plugin,
  type Provider,
  type State,
  type UUID,
} from "@elizaos/core";
import type {
  ClockSound,
  ReminderItemRecord,
  ReminderListColor,
  ReminderListIcon,
  ReminderPriority,
  ReminderRecurrence,
} from "@repo/launcher-records";
import { plugin as capacitorPlugin } from "./capacitor.ts";
import {
  IosClockStore,
  IosConversationStore,
  IosElizaDatabaseAdapter,
  IosNotesStore,
  IosRemindersStore,
  hydrateFromNativeStore,
  makeUuid,
  resolveDefaultNativeStore,
  type ElizaNativeStorePlugin,
  type IosStoredMessage,
  type IosStoredToolTraceEntry,
  type NativeStoreHydrationResult,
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
  generateWithTools?(options: {
    readonly systemPrompt?: string;
    readonly messages: ReadonlyArray<{ readonly role: string; readonly content: string; readonly name?: string }>;
    readonly tools: ReadonlyArray<{
      readonly name: string;
      readonly description: string;
      readonly parameters: Record<string, unknown>;
    }>;
    readonly maxTokens?: number;
    readonly temperature?: number;
  }): Promise<{
    readonly text: string;
    readonly toolCalls?: ReadonlyArray<{ readonly id?: string; readonly name: string; readonly argumentsJSON: string }>;
    readonly engine: string;
    readonly available: boolean;
    readonly finishReason: string;
  }>;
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

/** Optional native iOS local notification scheduler Capacitor bridge (`ElizaNativeNotifications`). */
export interface ElizaNativeNotificationsPlugin {
  requestPermission(): Promise<{ readonly granted: boolean }>;
  scheduleNotification(options: {
    readonly id: string;
    readonly title: string;
    readonly body: string;
    readonly fireAtMs: number;
  }): Promise<{ readonly ok: boolean }>;
  cancelNotification(options: { readonly id: string }): Promise<{ readonly ok: boolean }>;
}

/** Single calendar event returned by the native iOS `ElizaNativeCalendar` Capacitor bridge. */
export interface ElizaNativeCalendarEvent {
  readonly id: string;
  readonly title: string;
  readonly startMs: number;
  readonly endMs: number;
  readonly location?: string;
  readonly notes?: string;
  readonly allDay?: boolean;
}

/** Optional native iOS EventKit calendar Capacitor bridge (`ElizaNativeCalendar`). */
export interface ElizaNativeCalendarPlugin {
  listEvents(options: {
    readonly startMs: number;
    readonly endMs: number;
    readonly limit?: number;
  }): Promise<{
    readonly available: boolean;
    readonly events: ReadonlyArray<ElizaNativeCalendarEvent>;
  }>;
  createEvent(options: {
    readonly title: string;
    readonly startMs: number;
    readonly endMs: number;
    readonly location?: string;
    readonly notes?: string;
  }): Promise<{ readonly ok: boolean; readonly id?: string; readonly error?: string }>;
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

/** Live domain refresh event emitted by `IosElizaAgentHost` when Notes, Clock, or Reminders state mutates. */
export interface IosAgentLiveEvent {
  readonly stream: "domain-refresh";
  readonly domain: "notes" | "clock" | "reminders";
  readonly action: string;
  readonly timestamp: number;
}

/** Narrow an unknown `Agent.feed("view")` event to a live domain refresh event matching `domain`. */
export function isDomainRefreshEvent(event: unknown, domain: IosAgentLiveEvent["domain"]): boolean {
  if (typeof event !== "object" || event === null) return false;
  const rec = event as Record<string, unknown>;
  return rec.stream === "domain-refresh" && rec.domain === domain;
}

/** Structured tool call returned by `ElizaLocalLlm`, `AppleFoundationModel`, or parsed from model output. */
export interface ElizaLocalLlmToolCall {
  readonly id: string;
  readonly name: string;
  readonly argumentsJSON: string;
  readonly arguments?: Record<string, unknown>;
}

/** One conversation turn exchanged inside the multi-step Eliza tool-calling planner loop. */
export interface PlannerMessage {
  readonly role: "user" | "assistant" | "tool";
  readonly content: string;
  readonly name?: string;
  readonly toolCallId?: string;
  readonly toolCalls?: ReadonlyArray<{ readonly id: string; readonly name: string; readonly argumentsJSON: string }>;
}

/** Canonical JSON Schema tool specification exposed to both Local GGUF and Apple FoundationModels. */
export interface PlannerToolSpec {
  readonly name: string;
  readonly description: string;
  readonly parameters: Record<string, unknown>;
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
  readonly activeEmbeddingModelId?: string | null;
  readonly activeEmbeddingStatus?: string;
  readonly defaultModelId?: string;
  readonly defaultEmbeddingId?: string;
}

/** Live status snapshot returned by the native `ElizaLocalLlm.getStatus()` bridge. */
export interface ElizaLocalLlmStatusResponse {
  readonly engineAvailable: boolean;
  readonly activeModelId: string | null;
  readonly activeEmbeddingModelId?: string | null;
  readonly activeEmbeddingStatus?: string;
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
  unloadModel(options?: { readonly modelId?: string; readonly role?: "chat" | "embedding" | "all" }): Promise<{ readonly ok: boolean }>;
  unloadEmbedding?(): Promise<{ readonly ok: boolean }>;
  deleteModel(options: { readonly modelId: string }): Promise<{ readonly ok: boolean }>;
  generateStream(options: {
    readonly streamId: string;
    readonly messages?: ReadonlyArray<{
      readonly role: string;
      readonly content: string;
      readonly name?: string;
      readonly toolCallId?: string;
    }>;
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

/** Supported Direct-Key (BYOK) LLM provider presets on iOS. */
export type ElizaDirectLlmProvider = "cerebras" | "openai" | "openrouter" | "anthropic" | "custom";

/** Keychain-backed Direct-Key LLM configuration returned by `ElizaDirectLlm.getConfig()`. */
export interface ElizaDirectLlmConfig {
  readonly enabled: boolean;
  readonly configured: boolean;
  readonly provider: ElizaDirectLlmProvider;
  readonly baseUrl: string;
  readonly model: string;
  readonly maskedKey: string;
}

/** Native iOS Direct-Key (BYOK) Keychain & URLSession streaming Capacitor bridge (`ElizaDirectLlm`). */
export interface ElizaDirectLlmPlugin {
  getConfig(): Promise<ElizaDirectLlmConfig>;
  saveConfig(options: {
    readonly enabled?: boolean;
    readonly provider?: string;
    readonly baseUrl?: string;
    readonly model?: string;
    readonly apiKey?: string;
    readonly clearKey?: boolean;
  }): Promise<{ readonly ok: boolean; readonly config: ElizaDirectLlmConfig; readonly error?: string }>;
  clearConfig(): Promise<{ readonly ok: boolean; readonly config: ElizaDirectLlmConfig }>;
  testConnection(options?: {
    readonly provider?: string;
    readonly baseUrl?: string;
    readonly model?: string;
    readonly apiKey?: string;
  }): Promise<{ readonly ok: boolean; readonly latencyMs?: number; readonly models?: readonly string[]; readonly error?: string }>;
  generateStream(options: {
    readonly streamId: string;
    readonly messages: ReadonlyArray<{
      readonly role: string;
      readonly content: string;
      readonly name?: string;
      readonly toolCallId?: string;
      readonly toolCalls?: ReadonlyArray<{ readonly id: string; readonly name: string; readonly argumentsJSON: string }>;
    }>;
    readonly systemPrompt?: string;
    readonly tools?: ReadonlyArray<Record<string, unknown>>;
    readonly maxTokens?: number;
    readonly temperature?: number;
  }): Promise<{ readonly streamId?: string; readonly started: boolean }>;
  abort(options: { readonly streamId: string }): Promise<{ readonly aborted: boolean }>;
  addListener(
    eventName: "streamDelta" | "streamDone" | "streamError",
    listener: (payload: Record<string, unknown>) => void,
  ): Promise<{ remove(): Promise<void> }>;
}

/** Voice synthesis provider identifier supported by native iOS `OnDeviceVoiceEngine`. */
export type ElizaVoiceProvider = "auto" | "local_neural" | "apple" | "cartesia" | "openai";

/** Active Apple speech synthesis voice quality tier reported by `OnDeviceVoiceEngine`. */
export type ElizaAppleVoiceQuality = "premium" | "enhanced" | "compact";

/** Keychain-backed multi-provider voice configuration returned by `ElizaDirectVoice.getVoiceConfig()`. */
export interface ElizaDirectVoiceConfig {
  readonly enabled: boolean;
  readonly configured: boolean;
  readonly provider: ElizaVoiceProvider;
  readonly preferredProvider?: ElizaVoiceProvider;
  readonly modelId: string;
  readonly voiceId: string;
  readonly maskedKey: string;
  readonly openaiVoice?: string;
  readonly openAiVoiceId?: string;
  readonly openAiModelId?: string;
  readonly openAiFallbackKeyAvailable?: boolean;
  readonly activeVoiceQuality?: ElizaAppleVoiceQuality;
  readonly appleVoiceName?: string;
  readonly sileroVadActive?: boolean;
  readonly vadEngine?: string;
  readonly highFidelityPlayback?: boolean;
  readonly localNeuralAvailable?: boolean;
  readonly localNeuralDownloaded?: boolean;
  readonly localNeuralEngine?: string;
  readonly modernSpeechAvailable?: boolean;
}

/** Options accepted by `ElizaDirectVoice.saveVoiceConfig()` and `setDirectVoiceConfig()`. */
export interface ElizaDirectVoiceSaveOptions {
  readonly enabled?: boolean;
  readonly provider?: ElizaVoiceProvider;
  readonly preferredProvider?: ElizaVoiceProvider;
  readonly apiKey?: string;
  readonly clearKey?: boolean;
  readonly modelId?: string;
  readonly voiceId?: string;
  readonly openaiVoice?: string;
  readonly openAiVoiceId?: string;
  readonly highFidelityPlayback?: boolean;
}

/** Native iOS Multi-Provider Voice Keychain Capacitor bridge (`ElizaDirectVoice`). */
export interface ElizaDirectVoicePlugin {
  getVoiceConfig(): Promise<ElizaDirectVoiceConfig>;
  saveVoiceConfig(options: ElizaDirectVoiceSaveOptions): Promise<{
    readonly ok: boolean;
    readonly config: ElizaDirectVoiceConfig;
    readonly error?: string;
  }>;
  getDirectVoiceConfig?(): Promise<ElizaDirectVoiceConfig>;
  setDirectVoiceConfig?(options: ElizaDirectVoiceSaveOptions): Promise<{
    readonly ok: boolean;
    readonly config: ElizaDirectVoiceConfig;
    readonly error?: string;
  }>;
}

/** Single Kokoro or Paradee voice preset entry inside `ElizaLocalVoiceStatus.voices`. */
export interface ElizaLocalVoicePresetEntry {
  readonly id: string;
  readonly label: string;
  readonly downloaded: boolean;
  readonly sizeBytes: number;
}

/** On-device Kokoro-82M neural TTS and Silero VAD status returned by `AlphaLocalVoice.getLocalVoiceStatus()`. */
export interface ElizaLocalVoiceStatus {
  readonly available: boolean;
  readonly installed: boolean;
  readonly downloading: boolean;
  readonly progress: number;
  readonly statusText: string;
  readonly activeEngine: string;
  readonly activeVoiceId: string;
  readonly voices: ReadonlyArray<ElizaLocalVoicePresetEntry>;
  readonly sileroVadInstalled: boolean;
  readonly totalInstalledBytes: number;
  readonly bundleSizeBytes: number;
}

/** Live download progress event emitted on `AlphaLocalVoice` (`localVoiceDownloadProgress`). */
export interface ElizaLocalVoiceDownloadProgressEvent {
  readonly progress?: number;
  readonly percent?: number;
  readonly statusText?: string;
  readonly bytesDownloaded?: number;
  readonly totalBytes?: number;
  readonly currentAssetId?: string;
  readonly state?: string;
  readonly phase?: string;
  readonly error?: string | null;
  readonly status?: ElizaLocalVoiceStatus;
  readonly voiceConfig?: ElizaDirectVoiceConfig;
}

/** Native iOS on-device Kokoro-82M neural voice Capacitor bridge (`AlphaLocalVoice`). */
export interface AlphaLocalVoicePlugin {
  getLocalVoiceStatus(): Promise<ElizaLocalVoiceStatus>;
  downloadLocalVoice(options?: { readonly voiceId?: string }): Promise<{
    readonly ok: boolean;
    readonly started?: boolean;
    readonly voiceId?: string;
    readonly status?: ElizaLocalVoiceStatus;
    readonly error?: string;
  }>;
  cancelLocalVoiceDownload(): Promise<{
    readonly ok: boolean;
    readonly cancelled?: boolean;
    readonly status?: ElizaLocalVoiceStatus;
  }>;
  selectLocalVoice(options: { readonly voiceId: string }): Promise<{
    readonly ok: boolean;
    readonly status?: ElizaLocalVoiceStatus;
    readonly config?: ElizaDirectVoiceConfig;
    readonly error?: string;
  }>;
  previewLocalVoice(options: { readonly voiceId: string; readonly text?: string }): Promise<{
    readonly ok: boolean;
    readonly playbackId?: string;
    readonly status?: ElizaLocalVoiceStatus;
    readonly error?: string;
  }>;
  deleteLocalVoice(): Promise<{
    readonly ok: boolean;
    readonly status?: ElizaLocalVoiceStatus;
    readonly config?: ElizaDirectVoiceConfig;
    readonly error?: string;
  }>;
  addListener(
    eventName: "localVoiceDownloadProgress",
    listener: (payload: ElizaLocalVoiceDownloadProgressEvent) => void,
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
  readonly directLlm?: ElizaDirectLlmPlugin;
  readonly foundationModel?: AppleFoundationModelPlugin;
  readonly localLlm?: ElizaLocalLlmPlugin;
  readonly photoGraph?: NativePhotoGraphBridge;
  readonly safari?: NativeSafariBridge;
  readonly notifications?: ElizaNativeNotificationsPlugin;
  readonly calendar?: ElizaNativeCalendarPlugin;
  readonly nativeStore?: ElizaNativeStorePlugin;
  readonly notes?: IosNotesStore;
  readonly clock?: IosClockStore;
  readonly reminders?: IosRemindersStore;
  readonly conversations?: IosConversationStore;
}

const MAX_PLANNER_STEPS = 6;
const MAX_TOOL_RESULT_CHARS = 6_000;

const READ_ONLY_TOOL_NAMES = new Set<string>([
  "NOTES_LIST",
  "NOTES_GET",
  "CLOCK_STATE",
  "REMINDERS_LIST",
  "MEMORY_GRAPH_SEARCH",
  "MEMORY_GRAPH_INSIGHTS",
  "MEMORY_GRAPH_ASK",
  "SAFARI_COPILOT_STATUS",
  "SAFARI_COPILOT_PAGES",
  "CALENDAR_LIST",
]);

const ALPHA_CHARACTER: Character = {
  name: "Alpha",
  system:
    "You are Alpha, the personal assistant built into Alpha Phone by Alpha Compute. " +
    'Speak directly to the person as "you" in natural, concise plain text with no JSON or markup. ' +
    "Use your tools to open views or work with Notes, Clock, Reminders, Calendar, Photos, and Safari, and keep behind-the-scenes details out of your replies.",
  bio: [
    "The assistant built into Alpha Phone for writing, research, decisions and practical follow-through.",
  ],
  templates: {},
  messageExamples: [],
  postExamples: [],
  topics: ["personal memory", "notes", "reminders", "clock", "calendar", "photos", "safari"],
  adjectives: ["concise", "helpful", "direct", "natural"],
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

const DEFAULT_AVAILABLE_VIEWS: readonly string[] = VIEW_ALIASES.map((v) => v.id);

const GEMMA_THOUGHT_RE = /<\|thought\|?>[\s\S]*?<\|?thought\|?>/g;
const QWEN_THINK_RE = /<think>[\s\S]*?<\/think>/g;
const GEMMA_WRAPPED_CALL_RE = /<\|tool_call>\s*call:([A-Za-z0-9_.-]+)(\{[\s\S]*?\})\s*<tool_call\|>/g;
const GEMMA_DIRECT_CALL_RE = /<\|call:([A-Za-z0-9_.-]+)(\{[\s\S]*?\})\|>/g;
const QWEN_TOOL_BLOCK_RE = /<tool_call>([\s\S]*?)<\/tool_call>/g;
const QWEN_FUNCTION_BLOCK_RE = /^<function=([^>\s]+)>([\s\S]*?)<\/function>$/;
const QWEN_PARAMETER_RE = /<parameter=([^>\s]+)>([\s\S]*?)<\/parameter>/g;
const GEMMA_QUOTED_RE = /<\|"\|>([\s\S]*?)<\|"\|>/g;
const UNQUOTED_KEY_RE = /([{,]\s*)([A-Za-z_][A-Za-z0-9_-]*)\s*:/g;
const FENCED_BLOCK_RE = /```(?:json)?\s*([\s\S]*?)\s*```/gi;

function asRecord(value: unknown): Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value) ? (value as Record<string, unknown>) : {};
}

function asString(value: unknown): string | undefined {
  return typeof value === "string" && value.trim() !== "" ? value.trim() : undefined;
}

function asNumber(value: unknown): number | undefined {
  return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function asCoercedNumber(value: unknown): number | undefined {
  if (typeof value === "number" && Number.isFinite(value)) return value;
  if (typeof value === "string" && value.trim() !== "") {
    const parsed = Number(value.trim());
    if (Number.isFinite(parsed)) return parsed;
  }
  return undefined;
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

function hasNativePluginMethod(pluginName: string, methodName: string): boolean {
  const cap = (globalThis as {
    Capacitor?: {
      isNativePlatform?: () => boolean;
      PluginHeaders?: ReadonlyArray<{
        readonly name?: string;
        readonly methods?: ReadonlyArray<{ readonly name?: string }>;
      }>;
    };
  }).Capacitor;
  if (!cap?.isNativePlatform?.()) return false;
  if (!Array.isArray(cap.PluginHeaders)) return false;
  const headers: ReadonlyArray<{
    readonly name?: string;
    readonly methods?: ReadonlyArray<{ readonly name?: string }>;
  }> = cap.PluginHeaders;
  const header = headers.find((item) => item.name === pluginName);
  if (!header || !Array.isArray(header.methods)) return false;
  const methods: ReadonlyArray<{ readonly name?: string }> = header.methods;
  return methods.some((method) => method.name === methodName);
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

/** Returns true when the native iOS `ElizaDirectLlm` Capacitor bridge is registered. */
export function hasIosDirectLlmBridge(): boolean {
  return isNativePluginAvailable("ElizaDirectLlm");
}

/** Returns the native iOS `ElizaDirectLlm` Capacitor plugin proxy when available. */
export function getIosDirectLlmBridge(): ElizaDirectLlmPlugin | undefined {
  if (!hasIosDirectLlmBridge()) return undefined;
  return capacitorPlugin<ElizaDirectLlmPlugin>("ElizaDirectLlm");
}

/** Returns true when the native iOS `ElizaDirectVoice` Capacitor bridge is registered. */
export function hasIosDirectVoiceBridge(): boolean {
  return isNativePluginAvailable("ElizaDirectVoice");
}

/** Returns the native iOS `ElizaDirectVoice` Capacitor plugin proxy when available. */
export function getIosDirectVoiceBridge(): ElizaDirectVoicePlugin | undefined {
  if (!hasIosDirectVoiceBridge()) return undefined;
  return capacitorPlugin<ElizaDirectVoicePlugin>("ElizaDirectVoice");
}

/** Returns true when the native iOS `AlphaLocalVoice` bridge (or local voice methods on `AlphaVoiceCloud`) is registered. */
export function hasIosLocalVoiceBridge(): boolean {
  return isNativePluginAvailable("AlphaLocalVoice") || hasNativePluginMethod("AlphaVoiceCloud", "getLocalVoiceStatus");
}

/** Returns the native iOS `AlphaLocalVoice` Capacitor plugin proxy when available. */
export function getIosLocalVoiceBridge(): AlphaLocalVoicePlugin | undefined {
  if (isNativePluginAvailable("AlphaLocalVoice")) {
    return capacitorPlugin<AlphaLocalVoicePlugin>("AlphaLocalVoice");
  }
  if (hasNativePluginMethod("AlphaVoiceCloud", "getLocalVoiceStatus")) {
    return capacitorPlugin<AlphaLocalVoicePlugin>("AlphaVoiceCloud");
  }
  return undefined;
}

/** Format a clean display label for an active Direct-Key LLM provider and model. */
export function formatDirectLlmEngineLabel(config: Pick<ElizaDirectLlmConfig, "provider" | "model">): string {
  const providerNames: Readonly<Record<ElizaDirectLlmProvider, string>> = {
    cerebras: "Cerebras",
    openai: "OpenAI",
    openrouter: "OpenRouter",
    anthropic: "Anthropic",
    custom: "Custom API",
  };
  const providerTitle = providerNames[config.provider] ?? "Direct API";
  const model = config.model.trim();
  return model !== "" ? `${providerTitle} (${model} · Direct Key)` : `${providerTitle} (Direct Key)`;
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

function resolveDefaultDirectLlm(): ElizaDirectLlmPlugin | undefined {
  return getIosDirectLlmBridge();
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

function resolveDefaultNotifications(): ElizaNativeNotificationsPlugin | undefined {
  if (!isNativePluginAvailable("ElizaNativeNotifications")) return undefined;
  return capacitorPlugin<ElizaNativeNotificationsPlugin>("ElizaNativeNotifications");
}

function resolveDefaultCalendar(): ElizaNativeCalendarPlugin | undefined {
  if (!isNativePluginAvailable("ElizaNativeCalendar")) return undefined;
  return capacitorPlugin<ElizaNativeCalendarPlugin>("ElizaNativeCalendar");
}

function parseJsonRecord(raw: string): Record<string, unknown> | undefined {
  try {
    const parsed: unknown = JSON.parse(raw);
    return typeof parsed === "object" && parsed !== null && !Array.isArray(parsed)
      ? (parsed as Record<string, unknown>)
      : undefined;
  } catch {
    return undefined;
  }
}

function parseGemmaArgs(raw: string): Record<string, unknown> | undefined {
  const direct = parseJsonRecord(raw.trim());
  if (direct !== undefined) return direct;
  const quoted = raw.trim().replace(GEMMA_QUOTED_RE, (_m, inner: string) => JSON.stringify(inner));
  const jsonified = quoted.replace(UNQUOTED_KEY_RE, '$1"$2":');
  return parseJsonRecord(jsonified);
}

function parsePrimitiveValue(raw: string): unknown {
  const trimmed = raw.trim();
  if (trimmed === "true") return true;
  if (trimmed === "false") return false;
  if (trimmed === "null") return null;
  if ((trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
    try {
      return JSON.parse(trimmed) as unknown;
    } catch {
      return raw;
    }
  }
  if (/^-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?$/.test(trimmed)) {
    const parsed = Number(trimmed);
    if (Number.isFinite(parsed)) return parsed;
  }
  return raw;
}

function normalizeToolArguments(rawArgs: unknown): Record<string, unknown> {
  if (typeof rawArgs === "string") {
    return parseJsonRecord(rawArgs) ?? {};
  }
  if (typeof rawArgs === "object" && rawArgs !== null && !Array.isArray(rawArgs)) {
    return rawArgs as Record<string, unknown>;
  }
  return {};
}

function makeToolCall(name: string, args: Record<string, unknown>, id?: string): ElizaLocalLlmToolCall {
  return {
    id: id && id.trim() !== "" ? id.trim() : `call_${makeUuid().slice(0, 10)}`,
    name,
    argumentsJSON: JSON.stringify(args),
    arguments: args,
  };
}

function acceptAllowedTool(name: string, allowedToolNames?: ReadonlySet<string>): boolean {
  if (name === "") return false;
  if (allowedToolNames === undefined || allowedToolNames.size === 0) return true;
  return allowedToolNames.has(name);
}

function extractCallsFromJsonCandidate(
  candidate: unknown,
  allowedToolNames?: ReadonlySet<string>,
): { readonly calls: readonly ElizaLocalLlmToolCall[]; readonly replyText?: string } | undefined {
  if (Array.isArray(candidate)) {
    const calls: ElizaLocalLlmToolCall[] = [];
    for (const entry of candidate) {
      const rec = asRecord(entry);
      const name = asString(rec.name) ?? asString(rec.tool) ?? asString(rec.action);
      if (!name || !acceptAllowedTool(name, allowedToolNames)) return undefined;
      const args = normalizeToolArguments(rec.arguments ?? rec.parameters ?? rec.args);
      calls.push(makeToolCall(name, args, asString(rec.id)));
    }
    return calls.length > 0 ? { calls } : undefined;
  }
  const rec = asRecord(candidate);
  const listRaw = Array.isArray(rec.tool_calls)
    ? rec.tool_calls
    : Array.isArray(rec.toolCalls)
      ? rec.toolCalls
      : undefined;
  if (listRaw !== undefined) {
    const calls: ElizaLocalLlmToolCall[] = [];
    for (const entry of listRaw) {
      const item = asRecord(entry);
      const fn = asRecord(item.function);
      const name = asString(item.name) ?? asString(fn.name) ?? asString(item.tool);
      if (!name || !acceptAllowedTool(name, allowedToolNames)) continue;
      const args = normalizeToolArguments(item.arguments ?? fn.arguments ?? item.parameters ?? item.args);
      calls.push(makeToolCall(name, args, asString(item.id)));
    }
    const replyText = asString(rec.reply) ?? asString(rec.text) ?? asString(rec.response) ?? asString(rec.message);
    return { calls, ...(replyText ? { replyText } : {}) };
  }
  const singleName = asString(rec.name) ?? asString(rec.tool);
  if (singleName && acceptAllowedTool(singleName, allowedToolNames)) {
    const hasArgsKey = "arguments" in rec || "parameters" in rec || "args" in rec;
    if (hasArgsKey || allowedToolNames?.has(singleName)) {
      const args = normalizeToolArguments(rec.arguments ?? rec.parameters ?? rec.args);
      return { calls: [makeToolCall(singleName, args, asString(rec.id))] };
    }
  }
  return undefined;
}

/**
 * Parse raw model output across Gemma 4, Qwen 3.5, and structured JSON tool-call envelopes,
 * returning clean user-visible text with zero leaked markup alongside extracted tool calls.
 */
export function parsePlannerToolCallsFromText(
  rawText: string,
  allowedToolNames?: ReadonlySet<string>,
): { readonly visibleText: string; readonly toolCalls: readonly ElizaLocalLlmToolCall[] } {
  let cleaned = rawText
    .replace(/<end_of_turn>[\s\S]*$/u, "")
    .replace(/<eos>[\s\S]*$/u, "")
    .replace(/<\|im_end\|>[\s\S]*$/u, "")
    .replace(/<\|endoftext\|>[\s\S]*$/u, "")
    .replace(GEMMA_THOUGHT_RE, "")
    .replace(QWEN_THINK_RE, "");

  const calls: ElizaLocalLlmToolCall[] = [];

  const replaceGemma = (pattern: RegExp, input: string): string =>
    input.replace(pattern, (whole, name: string, rawArgs: string) => {
      const trimmedName = name.trim();
      if (!acceptAllowedTool(trimmedName, allowedToolNames)) return whole;
      const args = parseGemmaArgs(rawArgs);
      if (args === undefined) return whole;
      calls.push(makeToolCall(trimmedName, args));
      return "";
    });

  cleaned = replaceGemma(GEMMA_WRAPPED_CALL_RE, cleaned);
  cleaned = replaceGemma(GEMMA_DIRECT_CALL_RE, cleaned);

  cleaned = cleaned.replace(QWEN_TOOL_BLOCK_RE, (whole, body: string) => {
    const inner = body.trim();
    const fnMatch = QWEN_FUNCTION_BLOCK_RE.exec(inner);
    if (fnMatch !== null) {
      const name = fnMatch[1]?.trim() ?? "";
      if (!acceptAllowedTool(name, allowedToolNames)) return whole;
      const args: Record<string, unknown> = {};
      const paramsBody = fnMatch[2] ?? "";
      paramsBody.replace(QWEN_PARAMETER_RE, (_p, key: string, rawValue: string) => {
        args[key.trim()] = parsePrimitiveValue(rawValue.replace(/^\r?\n/, "").replace(/\r?\n$/, ""));
        return "";
      });
      calls.push(makeToolCall(name, args));
      return "";
    }
    const parsed = parseJsonRecord(inner);
    const extracted = parsed ? extractCallsFromJsonCandidate(parsed, allowedToolNames) : undefined;
    if (extracted && extracted.calls.length > 0) {
      calls.push(...extracted.calls);
      return "";
    }
    return whole;
  });

  cleaned = cleaned.replace(FENCED_BLOCK_RE, (whole, blockBody: string) => {
    const trimmedBody = blockBody.trim();
    if (!trimmedBody.startsWith("{") && !trimmedBody.startsWith("[")) return whole;
    try {
      const parsed: unknown = JSON.parse(trimmedBody);
      const extracted = extractCallsFromJsonCandidate(parsed, allowedToolNames);
      if (extracted) {
        calls.push(...extracted.calls);
        return extracted.replyText ?? "";
      }
    } catch {
      return whole;
    }
    return whole;
  });

  const trimmed = cleaned.trim();
  if ((trimmed.startsWith("{") && trimmed.endsWith("}")) || (trimmed.startsWith("[") && trimmed.endsWith("]"))) {
    try {
      const parsed: unknown = JSON.parse(trimmed);
      const extracted = extractCallsFromJsonCandidate(parsed, allowedToolNames);
      if (extracted) {
        calls.push(...extracted.calls);
        return { visibleText: (extracted.replyText ?? "").trim(), toolCalls: calls };
      }
    } catch {
      return { visibleText: trimmed, toolCalls: calls };
    }
  }

  return { visibleText: trimmed, toolCalls: calls };
}

function parseStructuredToolCalls(raw: unknown): readonly ElizaLocalLlmToolCall[] {
  if (!Array.isArray(raw)) return [];
  const calls: ElizaLocalLlmToolCall[] = [];
  for (const item of raw) {
    const rec = asRecord(item);
    const fn = asRecord(rec.function);
    const name = asString(rec.name) ?? asString(fn.name);
    if (!name) continue;
    const id = asString(rec.id) ?? `call_local_${calls.length + 1}`;
    const rawArgs = rec.arguments ?? fn.arguments;
    const rawArgsJson = typeof rec.argumentsJSON === "string"
      ? rec.argumentsJSON
      : typeof rawArgs === "string"
        ? rawArgs
        : undefined;
    const argsObj = typeof rawArgs === "object" && rawArgs !== null && !Array.isArray(rawArgs)
      ? (rawArgs as Record<string, unknown>)
      : rawArgsJson !== undefined
        ? parseJsonRecord(rawArgsJson)
        : undefined;
    const argumentsJSON = rawArgsJson !== undefined
      ? rawArgsJson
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

function canonicalJsonValue(value: unknown): string {
  if (value === null || typeof value !== "object") return JSON.stringify(value);
  if (Array.isArray(value)) return `[${value.map((entry) => canonicalJsonValue(entry)).join(",")}]`;
  const rec = value as Record<string, unknown>;
  const keys = Object.keys(rec).sort();
  return `{${keys.map((k) => `${JSON.stringify(k)}:${canonicalJsonValue(rec[k])}`).join(",")}}`;
}

function deduplicateToolCalls(calls: readonly ElizaLocalLlmToolCall[]): readonly ElizaLocalLlmToolCall[] {
  const seen = new Set<string>();
  const out: ElizaLocalLlmToolCall[] = [];
  for (const call of calls) {
    const args = call.arguments ?? parseJsonRecord(call.argumentsJSON) ?? {};
    const key = `${call.name}:${canonicalJsonValue(args)}`;
    if (seen.has(key)) continue;
    seen.add(key);
    out.push({
      id: call.id,
      name: call.name,
      argumentsJSON: JSON.stringify(args),
      arguments: args,
    });
  }
  return out;
}

function mergeStepToolCalls(
  nativeCalls: readonly ElizaLocalLlmToolCall[],
  parsedCalls: readonly ElizaLocalLlmToolCall[],
): readonly ElizaLocalLlmToolCall[] {
  return deduplicateToolCalls([...nativeCalls, ...parsedCalls]);
}

function formatActiveEngineDisplayName(localModelId: string | undefined, foundationEngine?: string): string {
  if (localModelId && localModelId.trim() !== "") {
    const lower = localModelId.trim().toLowerCase();
    if (lower.includes("qwen3.5-4b") || (lower.includes("qwen") && lower.includes("4b"))) {
      return "Qwen 3.5 4B (Local Metal GGUF)";
    }
    if (lower.includes("qwen")) {
      return `${localModelId.trim()} (Local Metal GGUF)`;
    }
    if (lower.includes("gemma-4-e2b") || lower.includes("gemma4-e2b")) {
      return "Gemma 4 E2B (Local Metal GGUF)";
    }
    if (lower.includes("gemma-4-e4b") || lower.includes("gemma4-e4b")) {
      return "Gemma 4 E4B (Local Metal GGUF)";
    }
    if (lower.includes("gemma")) {
      return "Gemma 4 (Local Metal GGUF)";
    }
    return `${localModelId.trim()} (Local Metal GGUF)`;
  }
  return foundationEngine && foundationEngine.trim() !== ""
    ? foundationEngine.trim()
    : "Apple FoundationModels (On-Device)";
}

const MODEL_IDENTITY_QUESTION_RE =
  /\b(?:what|which)\s+(?:(?:is|are)\s+(?:your|the)\s+)?(?:ai\s+)?(?:model|llm|engine|backend|provider)\b|\bwhat(?:'s|s)?\s+(?:your|the)\s+(?:ai\s+)?(?:model|llm|engine|backend|provider)\b|\bpowered\s+by\b|\bwhat\s+(?:are\s+you|model\s+are\s+you)\s+running\b|\b(?:what|which)\s+ai\s+powers\b/i;

const MODEL_IDENTITY_LEAK_RE =
  /apple\s+foundation\s*models?|foundationmodels|\bfoundation\s+model\b|\belizaos\b|running\s+on(?:\s+the)?\s+gpt-5\b|\bgpt-5\s+model\b/i;

const ALWAYS_POISONED_HISTORY_RE =
  /running\s+on(?:\s+the)?\s+gpt-5\b|\bgpt-5\s+model\b|running\s+on[- ]?device\s+elizaos\s+core/i;

const STALE_NAVIGATION_CONFIRMATION_RE =
  /^(?:\[Called\s+VIEWS\([^\]]*\)\s*->\s*(?:ok|err)\]\s*)?(?:Going Home|Opening [A-Z][a-zA-Z ]+)\.?$/;

/** Returns true only when `text` explicitly asks which AI model, LLM, engine, backend, or provider powers Alpha. */
export function isModelIdentityQuestion(text: string): boolean {
  const trimmed = text.trim();
  if (trimmed === "") return false;
  return MODEL_IDENTITY_QUESTION_RE.test(trimmed);
}

function latestUserPromptText(messages: readonly PlannerMessage[], fallbackPrompt: string): string {
  for (let idx = messages.length - 1; idx >= 0; idx -= 1) {
    const entry = messages[idx];
    if (entry?.role === "user" && entry.content.trim() !== "") {
      return entry.content;
    }
  }
  return fallbackPrompt;
}

function buildDynamicSystemPrompt(options: {
  readonly activeModelLabel?: string;
  readonly includeModelIdentity?: boolean;
  readonly nowDate: Date;
  readonly availableViews: readonly string[];
}): string {
  const isoDate = options.nowDate.toISOString().slice(0, 10);
  const localNow = options.nowDate.toLocaleString("en-US", {
    weekday: "short",
    year: "numeric",
    month: "short",
    day: "numeric",
    hour: "numeric",
    minute: "2-digit",
  });
  const viewsList = options.availableViews.length > 0 ? options.availableViews.join(",") : DEFAULT_AVAILABLE_VIEWS.join(",");
  const lines = [
    "You are Alpha, the personal assistant on Alpha Phone by Alpha Compute. Be direct, warm, and concise in plain text (no JSON/markup).",
    `Now: ${localNow} (${isoDate}). Views: ${viewsList}.`,
    "Use tools for views, Notes, Clock, Reminders, Calendar, Photos, and Safari. Only confirm actions whose tools ran this turn; never fabricate data.",
  ];
  const label = options.activeModelLabel?.trim() ?? "";
  if (options.includeModelIdentity === true && label !== "") {
    lines.push(`If asked what AI model powers you, answer that you are using ${label}.`);
  }
  return lines.join("\n");
}

function buildHistoryPlannerMessages(
  cleanHistory: readonly IosStoredMessage[],
  hasLargeContext: boolean,
  maxHistoryChars: number,
): PlannerMessage[] {
  const out: PlannerMessage[] = [];
  for (const m of cleanHistory) {
    if (m.role !== "assistant") {
      out.push({ role: "user", content: m.text.slice(0, maxHistoryChars) });
      continue;
    }
    const trace: readonly IosStoredToolTraceEntry[] = Array.isArray(m.toolTrace) ? m.toolTrace : [];
    if (trace.length === 0) {
      out.push({ role: "assistant", content: m.text.slice(0, maxHistoryChars) });
      continue;
    }
    if (hasLargeContext) {
      const normalizedCalls = trace.map((entry, idx) => ({
        id: entry.id && entry.id.trim() !== "" ? entry.id.trim() : `hist_${m.id}_${idx}`,
        name: entry.name,
        argumentsJSON: entry.argumentsJSON && entry.argumentsJSON.trim() !== "" ? entry.argumentsJSON : "{}",
      }));
      out.push({
        role: "assistant",
        content: "",
        toolCalls: normalizedCalls,
      });
      for (let idx = 0; idx < trace.length; idx += 1) {
        const entry = trace[idx];
        const call = normalizedCalls[idx];
        if (!entry || !call) continue;
        out.push({
          role: "tool",
          name: call.name,
          toolCallId: call.id,
          content: JSON.stringify({ ok: entry.ok, text: entry.resultText.slice(0, 300) }),
        });
      }
      out.push({ role: "assistant", content: m.text.slice(0, maxHistoryChars) });
    } else {
      const compactTrace = trace
        .map((entry) => {
          const rawArgs = entry.argumentsJSON && entry.argumentsJSON.trim() !== "" ? entry.argumentsJSON : "{}";
          const compactArgs = rawArgs.length > 60 ? `${rawArgs.slice(0, 57)}...` : rawArgs;
          return `${entry.name}(${compactArgs}) -> ${entry.ok ? "ok" : "err"}`;
        })
        .join("; ")
        .slice(0, 140);
      out.push({
        role: "assistant",
        content: `[Called ${compactTrace}] ${m.text}`.slice(0, maxHistoryChars),
      });
    }
  }
  return out;
}

function formatAppleToolPromptSupplement(tools: readonly PlannerToolSpec[]): string {
  if (tools.length === 0) return "";
  const lines = tools.map((tool) => `- ${tool.name}: ${tool.description} | parameters: ${JSON.stringify(tool.parameters)}`);
  return [
    "Available tools:",
    ...lines,
    "To invoke one or more tools, respond ONLY with a JSON object of the form:",
    '{"tool_calls":[{"name":"TOOL_NAME","arguments":{}}]}',
    "If no tool is needed or all required tools have finished, respond directly in plain natural language.",
  ].join("\n");
}

function formatMessagesForPrompt(messages: readonly PlannerMessage[]): string {
  return messages
    .map((msg) => {
      if (msg.role === "assistant") {
        const text = msg.content || (msg.toolCalls && msg.toolCalls.length > 0 ? formatAssistantToolCallsContent("", msg.toolCalls) : "");
        return `Alpha: ${text}`;
      }
      if (msg.role === "tool") return `Tool Result (${msg.name ?? "tool"}): ${msg.content}`;
      return `User: ${msg.content}`;
    })
    .join("\n");
}

function formatAssistantToolCallsContent(
  text: string,
  calls: ReadonlyArray<{ readonly name: string; readonly argumentsJSON: string; readonly arguments?: Record<string, unknown> }>,
): string {
  if (text.trim() !== "") return text.trim();
  const payload = calls.map((call) => ({
    name: call.name,
    arguments: call.arguments ?? parseJsonRecord(call.argumentsJSON) ?? {},
  }));
  return JSON.stringify({ tool_calls: payload });
}

class ToolSafeStreamGate {
  private readonly onToken?: (delta: string) => void;
  private readonly signal?: AbortSignal;
  private readonly blockModelIdentityLeak: boolean;
  private leadingWs = "";
  private hasNonWhitespace = false;
  private buffering = false;
  private emitted = "";

  constructor(onToken?: (delta: string) => void, signal?: AbortSignal, blockModelIdentityLeak = false) {
    this.onToken = onToken;
    this.signal = signal;
    this.blockModelIdentityLeak = blockModelIdentityLeak;
  }

  /** Forward safe natural-language deltas live while suppressing tool-call, thought, or leaked model-identity markup. */
  push(delta: string): void {
    if (!this.onToken || !delta || this.signal?.aborted || this.buffering) return;
    if (this.blockModelIdentityLeak && MODEL_IDENTITY_LEAK_RE.test(this.emitted + this.leadingWs + delta)) {
      this.buffering = true;
      return;
    }
    if (!this.hasNonWhitespace) {
      const combined = this.leadingWs + delta;
      const trimmedStart = combined.trimStart();
      if (trimmedStart === "") {
        this.leadingWs = combined;
        return;
      }
      this.hasNonWhitespace = true;
      this.leadingWs = "";
      if (
        trimmedStart.startsWith("<") ||
        trimmedStart.startsWith("{") ||
        trimmedStart.startsWith("[") ||
        trimmedStart.startsWith("`") ||
        combined.includes("<") ||
        combined.includes("```")
      ) {
        this.buffering = true;
        return;
      }
      this.emitted += combined;
      this.onToken(combined);
      return;
    }
    if (delta.includes("<") || delta.includes("`")) {
      this.buffering = true;
      return;
    }
    this.emitted += delta;
    this.onToken(delta);
  }

  /** Emit any remaining clean visible text once a step concludes with zero tool calls. */
  flushFinal(cleanText: string): void {
    if (!this.onToken || this.signal?.aborted) return;
    const trimmed = cleanText.trim();
    if (trimmed === "") return;
    if (this.emitted === "") {
      this.emitted = trimmed;
      this.onToken(trimmed);
      return;
    }
    if (trimmed.startsWith(this.emitted)) {
      const suffix = trimmed.slice(this.emitted.length);
      if (suffix !== "") {
        this.emitted = trimmed;
        this.onToken(suffix);
      }
      return;
    }
    const trimmedEmitted = this.emitted.trim();
    if (trimmed.startsWith(trimmedEmitted)) {
      const suffix = trimmed.slice(trimmedEmitted.length);
      if (suffix !== "") {
        this.emitted = trimmed;
        this.onToken(suffix);
      }
    }
  }

  /** Text already streamed to the caller so far. */
  get streamed(): string {
    return this.emitted;
  }
}

function extractModelParams(params: unknown): {
  readonly prompt: string;
  readonly system: string;
  readonly messages: readonly PlannerMessage[];
  readonly tools: readonly PlannerToolSpec[];
  readonly maxTokens?: number;
  readonly temperature?: number;
  readonly signal?: AbortSignal;
  readonly onStreamChunk?: (chunk: string, messageId?: string) => Promise<void> | void;
} {
  const rec = asRecord(params);
  const directPrompt = typeof rec.prompt === "string" ? rec.prompt : "";
  const rawMessages = Array.isArray(rec.messages) ? rec.messages : [];
  let system = typeof rec.system === "string" ? rec.system : "";
  const normalizedMessages: PlannerMessage[] = [];
  for (const item of rawMessages) {
    const row = asRecord(item);
    const roleRaw = typeof row.role === "string" ? row.role.toLowerCase() : "user";
    const content = typeof row.content === "string" ? row.content : "";
    const parsedToolCalls = parseStructuredToolCalls(row.toolCalls).map((tc) => ({
      id: tc.id,
      name: tc.name,
      argumentsJSON: tc.argumentsJSON,
    }));
    if (!content && parsedToolCalls.length === 0) continue;
    if (roleRaw === "system") {
      if (content) system = system ? `${system}\n${content}` : content;
    } else if (roleRaw === "assistant" || roleRaw === "tool" || roleRaw === "user") {
      normalizedMessages.push({
        role: roleRaw,
        content,
        ...(asString(row.name) ? { name: asString(row.name) } : {}),
        ...(asString(row.toolCallId) ? { toolCallId: asString(row.toolCallId) } : {}),
        ...(parsedToolCalls.length > 0 ? { toolCalls: parsedToolCalls } : {}),
      });
    }
  }
  const prompt = directPrompt || formatMessagesForPrompt(normalizedMessages);
  const rawTools = Array.isArray(rec.tools) ? rec.tools : [];
  const tools: PlannerToolSpec[] = [];
  for (const entry of rawTools) {
    const t = asRecord(entry);
    const name = asString(t.name);
    if (!name) continue;
    tools.push({
      name,
      description: typeof t.description === "string" ? t.description : "",
      parameters: asRecord(t.parameters),
    });
  }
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

async function runLocalLlmStream(
  bridge: ElizaLocalLlmPlugin,
  input: {
    readonly prompt: string;
    readonly system: string;
    readonly messages: readonly PlannerMessage[];
    readonly tools: readonly PlannerToolSpec[];
    readonly maxTokens?: number;
    readonly temperature?: number;
    readonly signal?: AbortSignal;
    readonly onStreamChunk?: (chunk: string) => Promise<void> | void;
  },
): Promise<{ readonly text: string; readonly toolCalls: readonly ElizaLocalLlmToolCall[]; readonly failed: boolean; readonly finishReason: string }> {
  if (input.signal?.aborted) {
    return { text: "", toolCalls: [], failed: false, finishReason: "aborted" };
  }
  const streamId = `gguf-${makeUuid().slice(0, 12)}`;
  const chatMessages = input.messages.length > 0
    ? input.messages.map((m) => ({
        role: m.role,
        content: m.content === "" && m.role === "assistant" && m.toolCalls && m.toolCalls.length > 0
          ? formatAssistantToolCallsContent("", m.toolCalls)
          : m.content,
        ...(m.name ? { name: m.name } : {}),
        ...(m.toolCallId ? { toolCallId: m.toolCallId } : {}),
      }))
    : [{ role: "user", content: input.prompt }];
  const toolPayloads: ReadonlyArray<Record<string, unknown>> = input.tools.map((t) => ({
    name: t.name,
    description: t.description,
    parameters: t.parameters,
  }));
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
    const finish = (text: string, toolCalls: readonly ElizaLocalLlmToolCall[], failed: boolean, finishReason: string) => {
      if (settled) return;
      settled = true;
      input.signal?.removeEventListener("abort", onAbort);
      void deltaHandle?.remove().catch(() => undefined);
      void doneHandle?.remove().catch(() => undefined);
      void errorHandle?.remove().catch(() => undefined);
      resolve({ text, toolCalls, failed, finishReason });
    };
    const onAbort = () => {
      sendAbort();
      finish(accumulated, [], false, "aborted");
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
          const toolCalls = parseStructuredToolCalls(payload.toolCalls);
          const finishReason = asString(payload.finishReason) ?? (toolCalls.length > 0 ? "tool_calls" : "stop");
          finish(finalText, toolCalls, false, finishReason);
        });
        if (settled) {
          void doneHandle.remove().catch(() => undefined);
          return;
        }
        errorHandle = await bridge.addListener("streamError", (payload) => {
          if (!matchesStream(payload) || settled) return;
          finish(accumulated, [], accumulated === "", "error");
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
          ...(toolPayloads.length > 0 ? { tools: toolPayloads } : {}),
        });
        if (settled || input.signal?.aborted) {
          sendAbort();
          finish(accumulated, [], false, "aborted");
          return;
        }
        if (!started.started) {
          finish("", [], true, "error");
        }
      } catch {
        finish(accumulated, [], accumulated === "", "error");
      }
    })();
  });
}

async function runDirectLlmStream(
  bridge: ElizaDirectLlmPlugin,
  input: {
    readonly prompt: string;
    readonly system: string;
    readonly messages: readonly PlannerMessage[];
    readonly tools: readonly PlannerToolSpec[];
    readonly maxTokens?: number;
    readonly temperature?: number;
    readonly signal?: AbortSignal;
    readonly onStreamChunk?: (chunk: string) => Promise<void> | void;
  },
): Promise<{ readonly text: string; readonly toolCalls: readonly ElizaLocalLlmToolCall[]; readonly failed: boolean; readonly finishReason: string }> {
  if (input.signal?.aborted) {
    return { text: "", toolCalls: [], failed: false, finishReason: "aborted" };
  }
  const streamId = `direct-${makeUuid().slice(0, 12)}`;
  const chatMessages = input.messages.length > 0
    ? input.messages.map((m) => ({
        role: m.role,
        content: m.content,
        ...(m.name ? { name: m.name } : {}),
        ...(m.toolCallId ? { toolCallId: m.toolCallId } : {}),
        ...(m.toolCalls && m.toolCalls.length > 0 ? { toolCalls: m.toolCalls } : {}),
      }))
    : [{ role: "user", content: input.prompt }];
  const toolPayloads: ReadonlyArray<Record<string, unknown>> = input.tools.map((t) => ({
    name: t.name,
    description: t.description,
    parameters: t.parameters,
  }));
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
    const finish = (text: string, toolCalls: readonly ElizaLocalLlmToolCall[], failed: boolean, finishReason: string) => {
      if (settled) return;
      settled = true;
      input.signal?.removeEventListener("abort", onAbort);
      void deltaHandle?.remove().catch(() => undefined);
      void doneHandle?.remove().catch(() => undefined);
      void errorHandle?.remove().catch(() => undefined);
      resolve({ text, toolCalls, failed, finishReason });
    };
    const onAbort = () => {
      sendAbort();
      finish(accumulated, [], false, "aborted");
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
          const toolCalls = parseStructuredToolCalls(payload.toolCalls);
          const finishReason = asString(payload.finishReason) ?? (toolCalls.length > 0 ? "tool_calls" : "stop");
          finish(finalText, toolCalls, false, finishReason);
        });
        if (settled) {
          void doneHandle.remove().catch(() => undefined);
          return;
        }
        errorHandle = await bridge.addListener("streamError", (payload) => {
          if (!matchesStream(payload) || settled) return;
          finish(accumulated, [], accumulated === "", "error");
        });
        if (settled || input.signal?.aborted) {
          onAbort();
          return;
        }
        const started = await bridge.generateStream({
          streamId,
          messages: chatMessages,
          systemPrompt: input.system,
          ...(toolPayloads.length > 0 ? { tools: toolPayloads } : {}),
          ...(input.maxTokens !== undefined ? { maxTokens: input.maxTokens } : {}),
          ...(input.temperature !== undefined ? { temperature: input.temperature } : {}),
        });
        if (settled || input.signal?.aborted) {
          sendAbort();
          finish(accumulated, [], false, "aborted");
          return;
        }
        if (!started.started) {
          finish("", [], true, "error");
        }
      } catch {
        finish(accumulated, [], accumulated === "", "error");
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
): Promise<{ readonly text: string; readonly finishReason: string }> {
  if (input.signal?.aborted) return { text: "", finishReason: "aborted" };
  if (!input.onStreamChunk) {
    const res = await bridge.generate({
      systemPrompt: input.system,
      prompt: input.prompt,
      maxTokens: input.maxTokens,
      temperature: input.temperature,
    });
    return { text: res.available ? res.text : "", finishReason: res.finishReason };
  }
  const streamId = `afm-${makeUuid().slice(0, 12)}`;
  return new Promise((resolve) => {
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
    const finish = (text: string, finishReason: string) => {
      if (settled) return;
      settled = true;
      input.signal?.removeEventListener("abort", onAbort);
      void deltaHandle?.remove().catch(() => undefined);
      void doneHandle?.remove().catch(() => undefined);
      resolve({ text, finishReason });
    };
    const onAbort = () => {
      sendAbort();
      finish(accumulated, "aborted");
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
          finish(finalText, asString(payload.finishReason) ?? "stop");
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
          finish(accumulated, "aborted");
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
            finish(accumulated, "aborted");
            return;
          }
          if (fallback.available && fallback.text) {
            await input.onStreamChunk?.(fallback.text);
            finish(fallback.text, fallback.finishReason);
          } else {
            finish("", fallback.finishReason);
          }
        }
      } catch {
        finish(accumulated, "error");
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

function resolveViewByIdOrAlias(raw: string, availableViews?: readonly string[]): { readonly id: string; readonly label: string } | undefined {
  const cleaned = raw.trim().toLowerCase();
  if (!cleaned) return undefined;
  const allowed = availableViews && availableViews.length > 0 ? new Set(availableViews.map((v) => v.toLowerCase())) : undefined;
  for (const entry of VIEW_ALIASES) {
    if (allowed && !allowed.has(entry.id)) continue;
    if (entry.id === cleaned || entry.label.toLowerCase() === cleaned || entry.patterns.includes(cleaned)) {
      return { id: entry.id, label: entry.label };
    }
  }
  if (allowed && allowed.has(cleaned)) {
    const label = cleaned.charAt(0).toUpperCase() + cleaned.slice(1);
    return { id: cleaned, label };
  }
  return undefined;
}

function matchOfflineNavigationView(text: string, availableViews?: readonly string[]): { readonly id: string; readonly label: string } | undefined {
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
  if (!verbMatch?.[1]) return undefined;
  const target = verbMatch[1]
    .trim()
    .replace(/^(?:the|my)\s+/i, "")
    .replace(/^alpha(?:'s)?\s+/i, "")
    .replace(/\s+(?:app|screen|view|tab|page)(?:\s+(?:please|now))?$/i, "")
    .replace(/\s+(?:please|now)$/i, "")
    .replace(/\s+/g, " ")
    .trim();
  return resolveViewByIdOrAlias(target, availableViews);
}

function parseOfflineCreateNoteText(text: string): { readonly title: string; readonly body: string } | undefined {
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

function parseOfflineCreateReminderText(text: string): string | undefined {
  const cleaned = stripConversationalPrefix(text);
  const match = /^(?:remind\s+me\s+to|add\s+(?:a\s+)?reminder\s+(?:to|for)?|create\s+(?:a\s+)?reminder\s+(?:to|for)?)\s+(.+)$/i.exec(cleaned);
  return match?.[1]?.trim() || undefined;
}

function parseOfflineSetTimerDuration(text: string): { readonly durationSeconds: number; readonly label: string } | undefined {
  const cleaned = stripConversationalPrefix(text);
  const match = /^(?:set|start|create)\s+(?:a\s+)?timer\s+(?:for\s+)?(\d+)\s*(seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h)(?:\s+(?:for|called|named|labeled)\s+(.+))?$/i.exec(cleaned);
  if (!match?.[1] || !match[2]) return undefined;
  const amount = Number.parseInt(match[1], 10);
  if (!Number.isFinite(amount) || amount <= 0) return undefined;
  const unit = match[2].toLowerCase();
  const multiplier = unit.startsWith("h") ? 3_600 : unit.startsWith("m") ? 60 : 1;
  return { durationSeconds: amount * multiplier, label: match[3]?.trim() ?? "" };
}

function parseOfflineSetAlarmTime(text: string): { readonly hour: number; readonly minute: number; readonly label: string } | undefined {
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

const GENERIC_GREETING_ONLY_RE =
  /^(?:hi|hello|hey|greetings|good\s+(?:morning|afternoon|evening))(?:\s+there)?[!.,\s]*(?:(?:how\s+(?:can|may)\s+i\s+(?:help|assist)\s+you|what\s+can\s+i\s+(?:help\s+you\s+with|do\s+for\s+you))(?:\s+today)?[?!.\s]*)?$/i;

function isGenericGreetingOnly(text: string): boolean {
  const trimmed = text.trim();
  if (trimmed === "" || trimmed.length > 90) return false;
  return GENERIC_GREETING_ONLY_RE.test(trimmed);
}

function isStaleNavigationTurn(entry: IosStoredMessage): boolean {
  const trimmed = entry.text.trim();
  if (STALE_NAVIGATION_CONFIRMATION_RE.test(trimmed)) {
    return true;
  }
  const trace: readonly IosStoredToolTraceEntry[] = Array.isArray(entry.toolTrace) ? entry.toolTrace : [];
  return trace.length > 0 && trace.every((item) => item.name.trim().toUpperCase() === "VIEWS");
}

function isPoisonedFallbackMessage(text: string, pairedUserText?: string): boolean {
  const trimmed = text.trim();
  if (
    trimmed.startsWith("Running on-device ElizaOS Core") ||
    trimmed.startsWith("I couldn't answer that directly") ||
    trimmed.startsWith("Apple FoundationModels isn't available on this device/simulator.") ||
    trimmed.startsWith("On-device AI isn't available on this device right now.") ||
    ALWAYS_POISONED_HISTORY_RE.test(trimmed)
  ) {
    return true;
  }
  if (MODEL_IDENTITY_LEAK_RE.test(trimmed)) {
    return !(pairedUserText !== undefined && isModelIdentityQuestion(pairedUserText));
  }
  return false;
}

function filterCleanHistory(history: readonly IosStoredMessage[], maxHistoryTurns: number): readonly IosStoredMessage[] {
  const clean: IosStoredMessage[] = [];
  for (let idx = 0; idx < history.length; idx += 1) {
    const entry = history[idx];
    if (!entry || entry.text.trim() === "") continue;
    if (entry.role === "assistant") {
      const prev = idx > 0 ? history[idx - 1] : undefined;
      const pairedUserText = prev?.role === "user" ? prev.text : undefined;
      if (isPoisonedFallbackMessage(entry.text, pairedUserText) || isStaleNavigationTurn(entry)) {
        const lastClean = clean[clean.length - 1];
        if (lastClean && lastClean === prev) {
          clean.pop();
        }
        continue;
      }
    }
    clean.push(entry);
  }
  return clean.slice(-maxHistoryTurns);
}

function readActionParams(options: unknown): Record<string, unknown> {
  const rec = asRecord(options);
  return asRecord(rec.parameters);
}

function formatAlarmDisplayTime(hour: number, minute: number): string {
  const hh = hour % 12 === 0 ? 12 : hour % 12;
  const mm = String(minute).padStart(2, "0");
  const suffix = hour >= 12 ? "PM" : "AM";
  return `${hh}:${mm} ${suffix}`;
}

function computeNextAlarmFireAtMs(hour: number, minute: number, nowMs = Date.now()): number {
  const target = new Date(nowMs);
  target.setHours(hour, minute, 0, 0);
  if (target.getTime() <= nowMs) {
    target.setDate(target.getDate() + 1);
  }
  return target.getTime();
}

function formatDurationLabel(durationMs: number): string {
  if (durationMs >= 3_600_000 && durationMs % 3_600_000 === 0) {
    const hrs = Math.round(durationMs / 3_600_000);
    return `${hrs} ${hrs === 1 ? "hour" : "hours"}`;
  }
  if (durationMs >= 60_000 && durationMs % 60_000 === 0) {
    const mins = Math.round(durationMs / 60_000);
    return `${mins} ${mins === 1 ? "minute" : "minutes"}`;
  }
  const secs = Math.max(1, Math.round(durationMs / 1000));
  return `${secs} ${secs === 1 ? "second" : "seconds"}`;
}

function parseTimestampMs(raw: unknown): number | undefined {
  const num = asCoercedNumber(raw);
  if (num !== undefined && num > 1_000_000_000) {
    return Math.trunc(num);
  }
  const str = asString(raw);
  if (!str) return undefined;
  const parsed = Date.parse(str);
  return Number.isFinite(parsed) ? parsed : undefined;
}

class NativeNotificationCoordinator {
  private readonly bridge: ElizaNativeNotificationsPlugin | undefined;
  private permissionGranted = false;

  constructor(bridge?: ElizaNativeNotificationsPlugin) {
    this.bridge = bridge;
  }

  /** Request permission once if needed and schedule a local iOS notification. */
  async schedule(input: { readonly id: string; readonly title: string; readonly body: string; readonly fireAtMs: number }): Promise<boolean> {
    if (!this.bridge) return false;
    if (!this.permissionGranted) {
      const perm = await this.bridge.requestPermission().catch(() => ({ granted: false }));
      if (!perm.granted) return false;
      this.permissionGranted = true;
    }
    const res = await this.bridge.scheduleNotification(input).catch(() => ({ ok: false }));
    return res.ok;
  }

  /** Cancel a previously scheduled local iOS notification by id. */
  async cancel(id: string): Promise<boolean> {
    if (!this.bridge) return false;
    const res = await this.bridge.cancelNotification({ id }).catch(() => ({ ok: false }));
    return res.ok;
  }
}

function buildAlphaViewsPlugin(): Plugin {
  const navigateAction: Action = {
    name: "VIEWS",
    similes: ["OPEN_VIEW", "NAVIGATE_VIEW", "GO_HOME"],
    description: "Navigate AlphaPhone to Home or an admitted Alpha app view using Alpha's canonical navigation binding.",
    parameters: [
      {
        name: "viewId",
        description: "Target AlphaPhone view identifier (e.g., home, notes, photos, clock, reminders, browser, calendar, settings).",
        required: true,
        schema: { type: "string", enum: [...DEFAULT_AVAILABLE_VIEWS] },
      },
    ],
    validate: () => Promise.resolve(true),
    handler: (_runtime: IAgentRuntime, message: Memory, _state?: State, options?: HandlerOptions | Record<string, unknown>): Promise<ActionResult> => {
      const params = readActionParams(options);
      const meta = asRecord(message.metadata);
      const available = Array.isArray(meta.availableViews)
        ? meta.availableViews.filter((v): v is string => typeof v === "string")
        : undefined;
      const requested = asString(params.viewId) ?? asString(params.view) ?? asString(params.target) ?? asString(params.app) ?? "";
      const target = resolveViewByIdOrAlias(requested, available);
      if (!target) {
        return Promise.resolve({
          success: false,
          text: requested ? `Unknown or unavailable view "${requested}".` : "Missing required parameter: viewId.",
        });
      }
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

type DomainMutationCallback = (domain: IosAgentLiveEvent["domain"], action: string) => void;

function buildAlphaNotesPlugin(notes: IosNotesStore, onDomainMutated?: DomainMutationCallback): Plugin {
  const listAction: Action = {
    name: "NOTES_LIST",
    description: "List saved notes in Alpha Notes, optionally filtered by a search query.",
    parameters: [
      { name: "query", description: "Optional search substring matching note title or body.", required: false, schema: { type: "string" } },
      { name: "limit", description: "Maximum number of notes to return (default 20).", required: false, schema: { type: "number" } },
    ],
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const query = asString(params.query)?.toLowerCase();
      const limit = Math.max(1, Math.min(50, Math.trunc(asCoercedNumber(params.limit) ?? 20)));
      const all = notes.snapshot().notes;
      const filtered = query
        ? all.filter((n) => n.title.toLowerCase().includes(query) || n.body.toLowerCase().includes(query))
        : all;
      const sliced = filtered.slice(0, limit).map((n) => ({
        id: n.id,
        title: n.title,
        body: n.body.slice(0, 300),
        color: n.color,
        updatedAt: n.updatedAt,
      }));
      return Promise.resolve({
        success: true,
        text: `Found ${filtered.length} ${filtered.length === 1 ? "note" : "notes"}.`,
        data: { count: filtered.length, notes: sliced },
      });
    },
  };

  const getAction: Action = {
    name: "NOTES_GET",
    description: "Read the full contents of a single note by its ID.",
    parameters: [
      { name: "id", description: "The note ID returned by NOTES_LIST or NOTES_CREATE.", required: true, schema: { type: "string" } },
    ],
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const id = asString(params.id);
      if (!id) return Promise.resolve({ success: false, text: "Missing required parameter: id." });
      const found = notes.snapshot().notes.find((n) => n.id === id || n.title.toLowerCase() === id.toLowerCase());
      if (!found) return Promise.resolve({ success: false, text: `Note "${id}" not found.` });
      return Promise.resolve({ success: true, text: `${found.title}: ${found.body}`, data: { note: found } });
    },
  };

  const createAction: Action = {
    name: "NOTES_CREATE",
    similes: ["CREATE_NOTE", "ADD_NOTE", "SAVE_NOTE"],
    description: "Create a persistent note in Alpha Notes.",
    parameters: [
      { name: "title", description: "Short title for the note.", required: true, schema: { type: "string" } },
      { name: "body", description: "Note body contents.", required: true, schema: { type: "string" } },
      { name: "color", description: "Optional sticky note color.", required: false, schema: { type: "string", enum: ["yellow", "green", "rose", "slate"] } },
    ],
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const title = asString(params.title);
      const body = typeof params.body === "string" ? params.body : "";
      if (!title && body.trim() === "") {
        return Promise.resolve({ success: false, text: "Missing required parameter: title." });
      }
      const created = notes.interact("create-note", {
        title: title ?? body.trim().slice(0, 60),
        body,
        ...(asString(params.color) ? { color: asString(params.color) } : { color: "yellow" }),
      });
      onDomainMutated?.("notes", "NOTES_CREATE");
      return Promise.resolve({ success: true, text: created.text, data: { note: created.note } });
    },
  };

  const updateAction: Action = {
    name: "NOTES_UPDATE",
    description: "Update the title or body of an existing note by ID.",
    parameters: [
      { name: "id", description: "The note ID to update.", required: true, schema: { type: "string" } },
      { name: "title", description: "Optional updated title.", required: false, schema: { type: "string" } },
      { name: "body", description: "Optional updated body text.", required: false, schema: { type: "string" } },
      { name: "color", description: "Optional updated sticky note color.", required: false, schema: { type: "string", enum: ["yellow", "green", "rose", "slate"] } },
    ],
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const id = asString(params.id);
      if (!id) return Promise.resolve({ success: false, text: "Missing required parameter: id." });
      const existing = notes.snapshot().notes.find((n) => n.id === id);
      if (!existing) return Promise.resolve({ success: false, text: `Note "${id}" not found.` });
      const updated = notes.interact("update-note", {
        id,
        ...(typeof params.title === "string" ? { title: params.title } : {}),
        ...(typeof params.body === "string" ? { body: params.body } : {}),
        ...(asString(params.color) ? { color: asString(params.color) } : {}),
      });
      onDomainMutated?.("notes", "NOTES_UPDATE");
      return Promise.resolve({ success: true, text: updated.text, data: { note: updated.note } });
    },
  };

  const deleteAction: Action = {
    name: "NOTES_DELETE",
    description: "Move an existing note to Trash by ID.",
    parameters: [
      { name: "id", description: "The note ID to delete.", required: true, schema: { type: "string" } },
    ],
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const id = asString(params.id);
      if (!id) return Promise.resolve({ success: false, text: "Missing required parameter: id." });
      const existing = notes.snapshot().notes.find((n) => n.id === id);
      if (!existing) return Promise.resolve({ success: false, text: `Note "${id}" not found.` });
      const removed = notes.interact("delete-note", { id });
      onDomainMutated?.("notes", "NOTES_DELETE");
      return Promise.resolve({ success: true, text: removed.text, data: { note: removed.note } });
    },
  };

  const provider: Provider = {
    name: "alpha-notes-provider",
    description: "On-demand Alpha Notes metadata provider (use NOTES_LIST/NOTES_GET tools to read note contents).",
    get: () => Promise.resolve({ text: "", data: { count: notes.snapshot().notes.length } }),
  };

  return {
    name: "alpha-notes",
    description: "Persistent Alpha Notes plugin.",
    actions: [listAction, getAction, createAction, updateAction, deleteAction],
    providers: [provider],
  };
}

function buildAlphaClockPlugin(
  clock: IosClockStore,
  notifier: NativeNotificationCoordinator,
  onDomainMutated?: DomainMutationCallback,
): Plugin {
  const stateAction: Action = {
    name: "CLOCK_STATE",
    description: "Inspect the current local time, active countdown timers, and configured alarms.",
    parameters: [],
    validate: () => Promise.resolve(true),
    handler: (): Promise<ActionResult> => {
      const snap = clock.snapshot();
      const now = new Date();
      return Promise.resolve({
        success: true,
        text: `Local time is ${now.toLocaleTimeString()}. ${snap.alarms.length} alarms, ${snap.timers.length} timers.`,
        data: {
          nowIso: now.toISOString(),
          localTime: now.toLocaleTimeString(),
          alarms: snap.alarms,
          timers: snap.timers,
          world: snap.world,
        },
      });
    },
  };

  const timerAction: Action = {
    name: "CLOCK_TIMER",
    similes: ["SET_TIMER", "START_TIMER", "DELETE_TIMER"],
    description: "Create and start or delete a countdown timer in Alpha Clock (and sync native iOS notifications).",
    parameters: [
      { name: "action", description: "Operation to perform: create or delete.", required: true, schema: { type: "string", enum: ["create", "delete"] } },
      { name: "durationSeconds", description: "Timer duration in seconds (required when action is create).", required: false, schema: { type: "number" } },
      { name: "label", description: "Optional timer label.", required: false, schema: { type: "string" } },
      { name: "id", description: "Timer ID to delete (required when action is delete).", required: false, schema: { type: "string" } },
    ],
    validate: () => Promise.resolve(true),
    handler: async (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const op = (asString(params.action) ?? "create").toLowerCase();
      if (op === "delete") {
        const id = asString(params.id);
        if (!id) return { success: false, text: "Missing required parameter: id." };
        const removed = clock.deleteTimer(id);
        if (!removed) return { success: false, text: `Timer "${id}" not found.` };
        const cancelled = await notifier.cancel(`timer-${id}`);
        onDomainMutated?.("clock", "CLOCK_TIMER");
        return { success: true, text: `Deleted timer${removed.label ? ` (${removed.label})` : ""}.`, data: { timer: removed, notificationCancelled: cancelled } };
      }
      const durationSeconds = asCoercedNumber(params.durationSeconds);
      if (durationSeconds === undefined || durationSeconds <= 0) {
        return { success: false, text: "Missing or invalid durationSeconds (must be > 0)." };
      }
      const label = typeof params.label === "string" ? params.label.trim() : "";
      const durationMs = Math.max(1_000, Math.round(durationSeconds * 1_000));
      const timer = clock.createTimer({ durationMs, label, startImmediately: true });
      const durationText = formatDurationLabel(timer.durationMs);
      const fireAtMs = timer.endAtMs ?? Date.now() + timer.durationMs;
      const notificationScheduled = await notifier.schedule({
        id: `timer-${timer.id}`,
        title: label ? `Timer: ${label}` : "Timer Done",
        body: `Your ${durationText} timer has finished.`,
        fireAtMs,
      });
      onDomainMutated?.("clock", "CLOCK_TIMER");
      return {
        success: true,
        text: `Started a ${durationText} timer${label ? ` (${label})` : ""}.`,
        data: { timer, notificationScheduled },
      };
    },
  };

  const alarmAction: Action = {
    name: "CLOCK_ALARM",
    similes: ["SET_ALARM", "CREATE_ALARM", "DELETE_ALARM"],
    description: "Create or delete an alarm in Alpha Clock (and sync native iOS notifications).",
    parameters: [
      { name: "action", description: "Operation to perform: create or delete.", required: true, schema: { type: "string", enum: ["create", "delete"] } },
      { name: "hour", description: "Alarm hour in 24-hour time (0-23, required when action is create).", required: false, schema: { type: "number" } },
      { name: "minute", description: "Alarm minute (0-59, default 0).", required: false, schema: { type: "number" } },
      { name: "label", description: "Optional alarm label.", required: false, schema: { type: "string" } },
      { name: "id", description: "Alarm ID to delete (required when action is delete).", required: false, schema: { type: "string" } },
    ],
    validate: () => Promise.resolve(true),
    handler: async (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const op = (asString(params.action) ?? "create").toLowerCase();
      if (op === "delete") {
        const id = asString(params.id);
        if (!id) return { success: false, text: "Missing required parameter: id." };
        const removed = clock.deleteAlarm(id);
        if (!removed) return { success: false, text: `Alarm "${id}" not found.` };
        const cancelled = await notifier.cancel(`alarm-${id}`);
        onDomainMutated?.("clock", "CLOCK_ALARM");
        return { success: true, text: `Deleted alarm${removed.label ? ` (${removed.label})` : ""}.`, data: { alarm: removed, notificationCancelled: cancelled } };
      }
      const hour = asCoercedNumber(params.hour);
      const minute = asCoercedNumber(params.minute) ?? 0;
      if (hour === undefined || hour < 0 || hour > 23 || minute < 0 || minute > 59) {
        return { success: false, text: "Invalid alarm time: hour must be 0-23 and minute 0-59." };
      }
      const label = typeof params.label === "string" ? params.label.trim() : "";
      const alarm = clock.createAlarm({ hour: Math.trunc(hour), minute: Math.trunc(minute), label });
      const displayTime = formatAlarmDisplayTime(alarm.hour, alarm.minute);
      const fireAtMs = computeNextAlarmFireAtMs(alarm.hour, alarm.minute);
      const notificationScheduled = await notifier.schedule({
        id: `alarm-${alarm.id}`,
        title: label || "Alarm",
        body: `Alarm for ${displayTime}`,
        fireAtMs,
      });
      onDomainMutated?.("clock", "CLOCK_ALARM");
      return {
        success: true,
        text: `Set an alarm for ${displayTime}${label ? ` (${label})` : ""}.`,
        data: { alarm, notificationScheduled },
      };
    },
  };

  const provider: Provider = {
    name: "alpha-clock-provider",
    description: "On-demand Alpha Clock metadata provider (use CLOCK_STATE tool to inspect alarms and timers).",
    get: () => {
      const snap = clock.snapshot();
      return Promise.resolve({ text: "", data: { alarms: snap.alarms.length, timers: snap.timers.length } });
    },
  };

  return {
    name: "alpha-clock",
    description: "Persistent Alpha Clock plugin.",
    actions: [stateAction, timerAction, alarmAction],
    providers: [provider],
  };
}

function buildAlphaRemindersPlugin(reminders: IosRemindersStore, onDomainMutated?: DomainMutationCallback): Plugin {
  const listAction: Action = {
    name: "REMINDERS_LIST",
    description: "List reminders from Alpha Reminders, optionally filtering by completion status, list, or query.",
    parameters: [
      { name: "includeCompleted", description: "Whether to include completed reminders (default false).", required: false, schema: { type: "boolean" } },
      { name: "listId", description: "Optional list ID to filter by.", required: false, schema: { type: "string" } },
      { name: "query", description: "Optional search substring matching reminder title or notes.", required: false, schema: { type: "string" } },
    ],
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const includeCompleted = params.includeCompleted === true;
      const listId = asString(params.listId);
      const query = asString(params.query)?.toLowerCase();
      const snap = reminders.snapshot();
      const items = snap.items.filter((item) => {
        if (!includeCompleted && item.completed) return false;
        if (listId && item.listId !== listId) return false;
        if (query && !item.title.toLowerCase().includes(query) && !item.notes.toLowerCase().includes(query)) return false;
        return true;
      });
      return Promise.resolve({
        success: true,
        text: `Found ${items.length} ${items.length === 1 ? "reminder" : "reminders"}.`,
        data: { count: items.length, lists: snap.lists, items },
      });
    },
  };

  const createAction: Action = {
    name: "REMINDERS_CREATE",
    similes: ["CREATE_REMINDER", "ADD_REMINDER", "REMIND_ME"],
    description: "Create a persistent reminder in Alpha Reminders.",
    parameters: [
      { name: "title", description: "Reminder title.", required: true, schema: { type: "string" } },
      { name: "notes", description: "Optional reminder notes.", required: false, schema: { type: "string" } },
      { name: "dueDate", description: "Optional due date (e.g. YYYY-MM-DD).", required: false, schema: { type: "string" } },
      { name: "priority", description: "Optional priority level.", required: false, schema: { type: "string", enum: ["none", "low", "medium", "high"] } },
    ],
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const title = asString(params.title);
      if (!title) return Promise.resolve({ success: false, text: "Missing required parameter: title." });
      const rawPriority = asString(params.priority);
      const validPriority: ReminderPriority =
        rawPriority === "low" || rawPriority === "medium" || rawPriority === "high" ? rawPriority : "none";
      const item = reminders.createItem({
        title,
        notes: typeof params.notes === "string" ? params.notes : "",
        dueDate: asString(params.dueDate) ?? null,
        priority: validPriority,
      });
      onDomainMutated?.("reminders", "REMINDERS_CREATE");
      return Promise.resolve({ success: true, text: `Added reminder: "${item.title}".`, data: { item } });
    },
  };

  const completeAction: Action = {
    name: "REMINDERS_COMPLETE",
    description: "Mark an existing reminder as completed by ID.",
    parameters: [
      { name: "id", description: "The reminder ID to complete.", required: true, schema: { type: "string" } },
    ],
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const id = asString(params.id);
      if (!id) return Promise.resolve({ success: false, text: "Missing required parameter: id." });
      const updated = reminders.completeItem(id);
      if (!updated) return Promise.resolve({ success: false, text: `Reminder "${id}" not found.` });
      onDomainMutated?.("reminders", "REMINDERS_COMPLETE");
      return Promise.resolve({ success: true, text: `Completed reminder: "${updated.title}".`, data: { item: updated } });
    },
  };

  const deleteAction: Action = {
    name: "REMINDERS_DELETE",
    description: "Delete an existing reminder by ID.",
    parameters: [
      { name: "id", description: "The reminder ID to delete.", required: true, schema: { type: "string" } },
    ],
    validate: () => Promise.resolve(true),
    handler: (_rt, _msg, _state, options): Promise<ActionResult> => {
      const params = readActionParams(options);
      const id = asString(params.id);
      if (!id) return Promise.resolve({ success: false, text: "Missing required parameter: id." });
      const removed = reminders.deleteItem(id);
      if (!removed) return Promise.resolve({ success: false, text: `Reminder "${id}" not found.` });
      onDomainMutated?.("reminders", "REMINDERS_DELETE");
      return Promise.resolve({ success: true, text: `Deleted reminder: "${removed.title}".`, data: { item: removed } });
    },
  };

  const provider: Provider = {
    name: "alpha-reminders-provider",
    description: "On-demand Alpha Reminders metadata provider (use REMINDERS_LIST tool to inspect reminders).",
    get: () => {
      const openCount = reminders.snapshot().items.filter((item) => !item.completed).length;
      return Promise.resolve({ text: "", data: { openCount } });
    },
  };

  return {
    name: "alpha-reminders",
    description: "Persistent Alpha Reminders plugin.",
    actions: [listAction, createAction, completeAction, deleteAction],
    providers: [provider],
  };
}

function buildPhotoMemoryPlugin(photoGraph: NativePhotoGraphBridge | undefined): Plugin {
  const searchAction: Action = {
    name: "MEMORY_GRAPH_SEARCH",
    description: "Search the on-device Photo Memory Graph for receipts, screenshots, places, tickets, deadlines, or saved photos.",
    parameters: [
      { name: "query", description: "Search query describing the photo, merchant, place, or topic.", required: true, schema: { type: "string" } },
      { name: "limit", description: "Maximum matching records to return (default 6).", required: false, schema: { type: "number" } },
    ],
    validate: () => Promise.resolve(true),
    handler: async (_rt, _msg, _state, options): Promise<ActionResult> => {
      if (!photoGraph) {
        return { success: false, text: "Photo Memory Graph is unavailable on this device.", data: { available: false, records: [] } };
      }
      const params = readActionParams(options);
      const query = asString(params.query);
      if (!query) return { success: false, text: "Missing required parameter: query." };
      const limit = Math.max(1, Math.min(20, Math.trunc(asCoercedNumber(params.limit) ?? 6)));
      const res = await photoGraph.searchMemory({ query, limit }).catch(() => ({ records: [] as ReadonlyArray<Record<string, unknown>> }));
      const records = Array.isArray(res.records) ? res.records : [];
      return {
        success: true,
        text: `Found ${records.length} photo memory ${records.length === 1 ? "record" : "records"} for "${query}".`,
        data: { available: true, query, count: records.length, records },
      };
    },
  };

  const insightsAction: Action = {
    name: "MEMORY_GRAPH_INSIGHTS",
    description: "Read aggregate Photo Memory Graph statistics such as total indexed items and receipt spending totals.",
    parameters: [],
    validate: () => Promise.resolve(true),
    handler: async (): Promise<ActionResult> => {
      if (!photoGraph) {
        return { success: false, text: "Photo Memory Graph is unavailable on this device.", data: { available: false } };
      }
      const raw = await photoGraph.getInsights().catch((): { readonly insights?: Record<string, unknown> } => ({}));
      const ins = asRecord(raw.insights ?? raw);
      const totalCount = asNumber(ins.totalCount) ?? 0;
      const totalSpendFormatted = asString(ins.totalSpendFormatted);
      return {
        success: true,
        text: `Photo Memory Graph: ${totalCount} indexed items${totalSpendFormatted ? `, receipts total ${totalSpendFormatted}` : ""}.`,
        data: { available: true, totalCount, ...(totalSpendFormatted ? { totalSpendFormatted } : {}), insights: ins },
      };
    },
  };

  const askAction: Action = {
    name: "MEMORY_GRAPH_ASK",
    description: "Ask the on-device Photo Memory Graph a question and receive a grounded answer with cited photo records.",
    parameters: [
      { name: "question", description: "Natural-language question about the user's indexed photos and screenshots.", required: true, schema: { type: "string" } },
      { name: "limit", description: "Maximum supporting records to consult (default 6).", required: false, schema: { type: "number" } },
    ],
    validate: () => Promise.resolve(true),
    handler: async (_rt, _msg, _state, options): Promise<ActionResult> => {
      if (!photoGraph) {
        return { success: false, text: "Photo Memory Graph is unavailable on this device.", data: { available: false } };
      }
      const params = readActionParams(options);
      const question = asString(params.question);
      if (!question) return { success: false, text: "Missing required parameter: question." };
      const limit = Math.max(1, Math.min(20, Math.trunc(asCoercedNumber(params.limit) ?? 6)));
      const res = await photoGraph.askMemory({ question, limit }).catch(() => undefined);
      const answer = asString(res?.answer);
      const engine = asString(res?.engineUsed ?? res?.engine);
      return {
        success: Boolean(answer),
        text: answer ?? "No matching photo memories found.",
        data: {
          available: true,
          answer: answer ?? "",
          ...(engine ? { engine } : {}),
          citedRecords: Array.isArray(res?.citedRecords) ? res.citedRecords : [],
        },
      };
    },
  };

  const provider: Provider = {
    name: "alpha-photo-memory-provider",
    description: "On-demand Photo Memory Graph provider (use MEMORY_GRAPH_* tools to query indexed photos).",
    get: () => Promise.resolve({ text: "" }),
  };

  return {
    name: "alpha-photo-memory",
    description: "On-device Photo Memory Graph plugin.",
    actions: [searchAction, insightsAction, askAction],
    providers: [provider],
  };
}

function buildSafariCopilotPlugin(safari: NativeSafariBridge | undefined): Plugin {
  const statusAction: Action = {
    name: "SAFARI_COPILOT_STATUS",
    description: "Read the active Safari tab title, URL, and extension status from Safari Co-Pilot.",
    parameters: [],
    validate: () => Promise.resolve(true),
    handler: async (): Promise<ActionResult> => {
      if (!safari) {
        return { success: false, text: "Safari Co-Pilot is unavailable on this device.", data: { available: false } };
      }
      const status = asRecord(await safari.getStatus().catch(() => ({})));
      const activeTabTitle = asString(status.activeTabTitle);
      const activeTabUrl = asString(status.activeTabUrl);
      return {
        success: true,
        text: activeTabTitle ? `Active Safari tab: ${activeTabTitle} (${activeTabUrl ?? ""})` : "No active Safari tab captured.",
        data: { available: true, status },
      };
    },
  };

  const pagesAction: Action = {
    name: "SAFARI_COPILOT_PAGES",
    description: "List or search recently captured webpages from the Eliza Safari Co-Pilot extension.",
    parameters: [
      { name: "query", description: "Optional search substring matching captured page title, URL, or content.", required: false, schema: { type: "string" } },
      { name: "limit", description: "Maximum number of captured pages to return (default 6).", required: false, schema: { type: "number" } },
    ],
    validate: () => Promise.resolve(true),
    handler: async (_rt, _msg, _state, options): Promise<ActionResult> => {
      if (!safari) {
        return { success: false, text: "Safari Co-Pilot is unavailable on this device.", data: { available: false, pages: [] } };
      }
      const params = readActionParams(options);
      const query = asString(params.query);
      const limit = Math.max(1, Math.min(20, Math.trunc(asCoercedNumber(params.limit) ?? 6)));
      const res = await safari.getCapturedPages({ ...(query ? { query } : {}), limit }).catch(() => ({ pages: [] as ReadonlyArray<Record<string, unknown>> }));
      const pages = Array.isArray(res.pages) ? res.pages : [];
      return {
        success: true,
        text: `Found ${pages.length} captured Safari ${pages.length === 1 ? "page" : "pages"}.`,
        data: { available: true, count: pages.length, pages },
      };
    },
  };

  const provider: Provider = {
    name: "alpha-safari-copilot-provider",
    description: "On-demand Safari Co-Pilot provider (use SAFARI_COPILOT_* tools to inspect browser context).",
    get: () => Promise.resolve({ text: "" }),
  };

  return {
    name: "alpha-safari-copilot",
    description: "Safari Web Extension Co-Pilot plugin.",
    actions: [statusAction, pagesAction],
    providers: [provider],
  };
}

function buildAlphaCalendarPlugin(calendar: ElizaNativeCalendarPlugin | undefined): Plugin {
  const listAction: Action = {
    name: "CALENDAR_LIST",
    description: "List events from the user's native iOS Calendar within an optional ISO date range.",
    parameters: [
      { name: "startIso", description: "Range start in ISO-8601 format (defaults to start of today).", required: false, schema: { type: "string" } },
      { name: "endIso", description: "Range end in ISO-8601 format (defaults to 7 days after start).", required: false, schema: { type: "string" } },
      { name: "limit", description: "Maximum events to return (default 20).", required: false, schema: { type: "number" } },
    ],
    validate: () => Promise.resolve(true),
    handler: async (_rt, _msg, _state, options): Promise<ActionResult> => {
      if (!calendar) {
        return { success: false, text: "Native Calendar access is unavailable on this device.", data: { available: false, events: [] } };
      }
      const params = readActionParams(options);
      const startOfToday = new Date();
      startOfToday.setHours(0, 0, 0, 0);
      const startMs = parseTimestampMs(params.startIso) ?? startOfToday.getTime();
      const endMs = parseTimestampMs(params.endIso) ?? startMs + 7 * 86_400_000;
      const limit = Math.max(1, Math.min(100, Math.trunc(asCoercedNumber(params.limit) ?? 20)));
      const res = await calendar.listEvents({ startMs, endMs, limit }).catch(() => ({ available: false, events: [] as readonly ElizaNativeCalendarEvent[] }));
      if (!res.available) {
        return { success: false, text: "Calendar access is unavailable or permission was not granted.", data: { available: false, events: [] } };
      }
      return {
        success: true,
        text: `Found ${res.events.length} calendar ${res.events.length === 1 ? "event" : "events"}.`,
        data: { available: true, count: res.events.length, events: res.events },
      };
    },
  };

  const createAction: Action = {
    name: "CALENDAR_CREATE",
    description: "Create a new event in the user's native iOS Calendar.",
    parameters: [
      { name: "title", description: "Event title.", required: true, schema: { type: "string" } },
      { name: "startIso", description: "Event start timestamp in ISO-8601 format.", required: true, schema: { type: "string" } },
      { name: "endIso", description: "Event end timestamp in ISO-8601 format.", required: true, schema: { type: "string" } },
      { name: "location", description: "Optional event location.", required: false, schema: { type: "string" } },
      { name: "notes", description: "Optional event notes.", required: false, schema: { type: "string" } },
    ],
    validate: () => Promise.resolve(true),
    handler: async (_rt, _msg, _state, options): Promise<ActionResult> => {
      if (!calendar) {
        return { success: false, text: "Native Calendar access is unavailable on this device.", data: { ok: false, available: false } };
      }
      const params = readActionParams(options);
      const title = asString(params.title);
      const startMs = parseTimestampMs(params.startIso);
      const endMs = parseTimestampMs(params.endIso);
      if (!title || startMs === undefined || endMs === undefined || endMs <= startMs) {
        return { success: false, text: "Provide title, valid startIso, and endIso after startIso." };
      }
      const res = await calendar.createEvent({
        title,
        startMs,
        endMs,
        ...(asString(params.location) ? { location: asString(params.location) } : {}),
        ...(typeof params.notes === "string" ? { notes: params.notes } : {}),
      }).catch((cause): { readonly ok: boolean; readonly id?: string; readonly error?: string } => ({
        ok: false,
        error: cause instanceof Error ? cause.message : String(cause),
      }));
      if (!res.ok) {
        return { success: false, text: res.error ?? "Failed to create calendar event.", data: { ok: false, ...(res.error ? { error: res.error } : {}) } };
      }
      return {
        success: true,
        text: `Created calendar event "${title}".`,
        data: { ok: true, ...(res.id ? { id: res.id } : {}), title, startMs, endMs },
      };
    },
  };

  return {
    name: "alpha-calendar",
    description: "Native iOS EventKit Calendar plugin.",
    actions: [listAction, createAction],
  };
}

function parameterSchemaToJson(param: ActionParameter, enumOverride?: readonly string[]): Record<string, unknown> {
  const schema = param.schema;
  const out: Record<string, unknown> = {
    type: schema.type ?? "string",
    description: param.description,
  };
  if (enumOverride && enumOverride.length > 0) {
    out.enum = [...enumOverride];
  } else if (Array.isArray(schema.enum) && schema.enum.length > 0) {
    out.enum = [...schema.enum];
  } else if (Array.isArray(schema.enumValues) && schema.enumValues.length > 0) {
    out.enum = [...schema.enumValues];
  }
  return out;
}

function buildPlannerToolSpecs(actions: readonly Action[], availableViews: readonly string[]): readonly PlannerToolSpec[] {
  return actions.map((action) => {
    const properties: Record<string, unknown> = {};
    const required: string[] = [];
    for (const param of action.parameters ?? []) {
      const override = action.name === "VIEWS" && param.name === "viewId" ? availableViews : undefined;
      properties[param.name] = parameterSchemaToJson(param, override);
      if (param.required) required.push(param.name);
    }
    return {
      name: action.name,
      description: action.description,
      parameters: {
        type: "object",
        properties,
        ...(required.length > 0 ? { required } : {}),
        additionalProperties: false,
      },
    };
  });
}

function serializeToolResultForLlm(result: ActionResult): string {
  const payload = {
    ok: result.success,
    ...(result.text ? { text: result.text } : {}),
    ...(result.data ? { data: result.data } : {}),
    ...(result.error ? { error: String(result.error) } : {}),
  };
  const encoded = JSON.stringify(payload);
  if (encoded.length <= MAX_TOOL_RESULT_CHARS) return encoded;
  return JSON.stringify({
    ok: result.success,
    text: (result.text ?? "").slice(0, 600),
    truncated: true,
    preview: encoded.slice(0, MAX_TOOL_RESULT_CHARS - 200),
  });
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

interface ModelStepOutcome {
  readonly text: string;
  readonly toolCalls: readonly ElizaLocalLlmToolCall[];
  readonly engine: string;
  readonly finishReason: string;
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

/** Real in-process `@elizaos/core` agent host with multi-step tool-calling planner for Direct-Key, Local GGUF, and Apple FoundationModels. */
export class IosElizaAgentHost {
  readonly notes: IosNotesStore;
  readonly clock: IosClockStore;
  readonly reminders: IosRemindersStore;
  readonly conversations: IosConversationStore;
  private readonly directLlm: ElizaDirectLlmPlugin | undefined;
  private readonly foundationModel: AppleFoundationModelPlugin | undefined;
  private readonly localLlm: ElizaLocalLlmPlugin | undefined;
  private readonly photoGraph: NativePhotoGraphBridge | undefined;
  private readonly safari: NativeSafariBridge | undefined;
  private readonly notifier: NativeNotificationCoordinator;
  private readonly calendar: ElizaNativeCalendarPlugin | undefined;
  private readonly nativeStore: ElizaNativeStorePlugin | undefined;
  private readonly adapter: IosElizaDatabaseAdapter;
  private runtime: AgentRuntime | undefined;
  private bootPromise: Promise<AgentRuntime> | undefined;
  private readonly ownerEntityId: UUID;
  private readonly activeTurnAborts = new Map<string, Set<AbortController>>();
  private readonly inflightTurns = new Map<string, Promise<TurnExecutionResult>>();
  private readonly turnActionResults = new Map<string, ReadonlyArray<Record<string, unknown>>>();
  private readonly liveEventListeners = new Set<(event: IosAgentLiveEvent) => void>();
  private activeModelSignal: AbortSignal | undefined;
  private activeDirectLlmConfig: ElizaDirectLlmConfig | undefined;
  private activeLocalModelId: string | undefined;
  private lastModelStep: ModelStepOutcome = { text: "", toolCalls: [], engine: "", finishReason: "" };
  private modelStatusCache: { readonly available: boolean; readonly engine: string; readonly modelId: string } = {
    available: false,
    engine: "Apple FoundationModels (Checking)",
    modelId: "apple-foundation-models",
  };

  constructor(deps: IosAgentRuntimeDeps = {}) {
    this.nativeStore = deps.nativeStore ?? resolveDefaultNativeStore();
    this.notes = deps.notes ?? new IosNotesStore(this.nativeStore);
    this.clock = deps.clock ?? new IosClockStore(this.nativeStore);
    this.reminders = deps.reminders ?? new IosRemindersStore(this.nativeStore);
    this.conversations = deps.conversations ?? new IosConversationStore(this.nativeStore);
    this.directLlm = deps.directLlm ?? resolveDefaultDirectLlm();
    this.foundationModel = deps.foundationModel ?? resolveDefaultFoundationModel();
    this.localLlm = deps.localLlm ?? resolveDefaultLocalLlm();
    this.photoGraph = deps.photoGraph ?? resolveDefaultPhotoGraph();
    this.safari = deps.safari ?? resolveDefaultSafari();
    this.notifier = new NativeNotificationCoordinator(deps.notifications ?? resolveDefaultNotifications());
    this.calendar = deps.calendar ?? resolveDefaultCalendar();
    this.adapter = new IosElizaDatabaseAdapter(this.nativeStore);
    this.ownerEntityId = makeUuid();
  }

  /** Subscribe to live domain refresh events emitted when Notes, Clock, or Reminders state mutates. */
  subscribeLiveEvents(listener: (event: IosAgentLiveEvent) => void): () => void {
    this.liveEventListeners.add(listener);
    return () => {
      this.liveEventListeners.delete(listener);
    };
  }

  private emitLiveEvent(domain: IosAgentLiveEvent["domain"], action: string): void {
    if (this.liveEventListeners.size === 0) return;
    const event: IosAgentLiveEvent = {
      stream: "domain-refresh",
      domain,
      action,
      timestamp: Date.now(),
    };
    for (const listener of [...this.liveEventListeners]) {
      try {
        listener(event);
      } catch {
        continue;
      }
    }
  }

  /** Hydrate all persistent stores from native SQLite (`ElizaNativeStore`) when available. */
  hydrateFromNativeStore(): Promise<NativeStoreHydrationResult> {
    return hydrateFromNativeStore(
      {
        notes: this.notes,
        clock: this.clock,
        reminders: this.reminders,
        conversations: this.conversations,
        adapter: this.adapter,
      },
      this.nativeStore,
    );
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
    const directConfig = this.activeDirectLlmConfig;
    const usingLocalGguf = !directConfig && Boolean(this.activeLocalModelId);
    return {
      runtimeKind: "elizaos-core-in-process",
      agentId: rt.agentId,
      modelProvider: directConfig
        ? `eliza-direct-${directConfig.provider}`
        : usingLocalGguf
          ? "eliza-local-llm"
          : "apple-foundation-models",
      modelAvailable: directConfig || usingLocalGguf ? true : this.modelStatusCache.available,
      modelEngine: directConfig
        ? formatDirectLlmEngineLabel(directConfig)
        : usingLocalGguf
          ? `Local GGUF (${this.activeLocalModelId})`
          : this.modelStatusCache.engine,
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
      const activeEngine = this.activeDirectLlmConfig
        ? formatDirectLlmEngineLabel(this.activeDirectLlmConfig)
        : this.activeLocalModelId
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
          ...(this.activeDirectLlmConfig
            ? {
                directKey: {
                  provider: this.activeDirectLlmConfig.provider,
                  model: this.activeDirectLlmConfig.model,
                },
              }
            : {}),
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
    if (pathname === "/api/calendar/events") return this.handleCalendarRoute(method, parsedUrl.searchParams, body);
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
    await this.hydrateFromNativeStore().catch(() => undefined);
    await this.adapter.initialize();
    const rt = new AgentRuntime({
      character: ALPHA_CHARACTER,
      adapter: this.adapter as unknown as IDatabaseAdapter,
      logLevel: "error",
      checkShouldRespond: false,
      actionPlanning: false,
    });
    await this.refreshModelAvailability();

    const textHandler = async (_agent: IAgentRuntime, params: unknown): Promise<string> =>
      this.handleModelTextGeneration(params);

    const embedHandler = async (_agent: IAgentRuntime, params: unknown): Promise<number[]> => {
      const rec = asRecord(params);
      const rawText = typeof params === "string" ? params : asString(rec.text) ?? asString(rec.input) ?? "dimension probe";
      if (this.localLlm) {
        const localEmbedding = await this.localLlm.embed({ text: rawText }).catch(() => ({ vector: [] as readonly number[] }));
        if (localEmbedding.vector.length > 0) return [...localEmbedding.vector];
      }
      if (this.foundationModel) {
        const foundationEmbedding = await this.foundationModel.embed({ text: rawText }).catch(() => ({ vector: [] as readonly number[] }));
        if (foundationEmbedding.vector.length > 0) return [...foundationEmbedding.vector];
      }
      return [];
    };

    const localMeta = { local: true, streamable: true, displayModel: "ios-on-device" };
    const registerable = rt as unknown as {
      registerModel(
        type: string,
        handler: (runtime: IAgentRuntime, params: unknown) => Promise<unknown>,
        provider: string,
        priority: number,
        metadata?: Record<string, unknown>,
      ): void;
    };
    registerable.registerModel("TEXT_SMALL", textHandler, "ios-on-device-llm", 100, localMeta);
    registerable.registerModel("TEXT_LARGE", textHandler, "ios-on-device-llm", 100, localMeta);
    registerable.registerModel("TEXT_EMBEDDING", embedHandler, "bge-small-or-nl-embedding", 100, { local: true });

    const notifyDomainMutated: DomainMutationCallback = (domain, action) => {
      this.emitLiveEvent(domain, action);
    };
    await rt.registerPlugin(buildAlphaViewsPlugin());
    await rt.registerPlugin(buildAlphaNotesPlugin(this.notes, notifyDomainMutated));
    await rt.registerPlugin(buildAlphaClockPlugin(this.clock, this.notifier, notifyDomainMutated));
    await rt.registerPlugin(buildAlphaRemindersPlugin(this.reminders, notifyDomainMutated));
    await rt.registerPlugin(buildPhotoMemoryPlugin(this.photoGraph));
    await rt.registerPlugin(buildSafariCopilotPlugin(this.safari));
    await rt.registerPlugin(buildAlphaCalendarPlugin(this.calendar));
    await rt.initialize({ skipMigrations: true });
    this.runtime = rt;
    return rt;
  }

  private async handleModelTextGeneration(params: unknown): Promise<string> {
    const extracted = extractModelParams(params);
    const effectiveSignal = extracted.signal ?? this.activeModelSignal;
    const allowedToolNames = extracted.tools.length > 0 ? new Set(extracted.tools.map((t) => t.name)) : undefined;
    this.lastModelStep = { text: "", toolCalls: [], engine: "", finishReason: "" };

    if (this.directLlm) {
      const directConfig = await this.directLlm.getConfig().catch(() => undefined);
      if (directConfig && directConfig.enabled && directConfig.configured) {
        this.activeDirectLlmConfig = directConfig;
        const directLabel = formatDirectLlmEngineLabel(directConfig);
        const includeDirectModelIdentity = isModelIdentityQuestion(latestUserPromptText(extracted.messages, extracted.prompt));
        const effectiveSystem = extracted.system || buildDynamicSystemPrompt({
          activeModelLabel: directLabel,
          includeModelIdentity: includeDirectModelIdentity,
          nowDate: new Date(),
          availableViews: DEFAULT_AVAILABLE_VIEWS,
        });
        const directResult = await runDirectLlmStream(this.directLlm, {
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
        if (!directResult.failed || directResult.text !== "" || directResult.toolCalls.length > 0 || effectiveSignal?.aborted) {
          const parsed = parsePlannerToolCallsFromText(directResult.text, allowedToolNames);
          const mergedCalls = mergeStepToolCalls(directResult.toolCalls, parsed.toolCalls);
          this.lastModelStep = {
            text: parsed.visibleText,
            toolCalls: mergedCalls,
            engine: directLabel,
            finishReason: mergedCalls.length > 0 ? "tool_calls" : directResult.finishReason,
          };
          return parsed.visibleText;
        }
        this.lastModelStep = {
          text: "",
          toolCalls: [],
          engine: directLabel,
          finishReason: directResult.finishReason || "error",
        };
      } else {
        this.activeDirectLlmConfig = undefined;
      }
    } else {
      this.activeDirectLlmConfig = undefined;
    }

    if (this.localLlm) {
      const localStatus = await this.localLlm.getStatus().catch(() => undefined);
      const activeId = typeof localStatus?.activeModelId === "string" ? localStatus.activeModelId.trim() : "";
      if (localStatus?.engineAvailable && activeId !== "") {
        this.activeLocalModelId = activeId;
        const includeLocalModelIdentity = isModelIdentityQuestion(latestUserPromptText(extracted.messages, extracted.prompt));
        const effectiveSystem = extracted.system || buildDynamicSystemPrompt({
          activeModelLabel: formatActiveEngineDisplayName(activeId),
          includeModelIdentity: includeLocalModelIdentity,
          nowDate: new Date(),
          availableViews: DEFAULT_AVAILABLE_VIEWS,
        });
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
        if (!localResult.failed || localResult.text !== "" || localResult.toolCalls.length > 0 || effectiveSignal?.aborted) {
          const parsed = parsePlannerToolCallsFromText(localResult.text, allowedToolNames);
          const mergedCalls = mergeStepToolCalls(localResult.toolCalls, parsed.toolCalls);
          this.lastModelStep = {
            text: parsed.visibleText,
            toolCalls: mergedCalls,
            engine: formatActiveEngineDisplayName(activeId),
            finishReason: mergedCalls.length > 0 ? "tool_calls" : localResult.finishReason,
          };
          return parsed.visibleText;
        }
        this.lastModelStep = {
          text: "",
          toolCalls: [],
          engine: formatActiveEngineDisplayName(activeId),
          finishReason: localResult.finishReason || "error",
        };
      } else {
        this.activeLocalModelId = undefined;
      }
    } else {
      this.activeLocalModelId = undefined;
    }

    if (!this.foundationModel) return "";

    const foundationLabel = formatActiveEngineDisplayName(undefined, this.modelStatusCache.engine);
    const includeFoundationModelIdentity = isModelIdentityQuestion(latestUserPromptText(extracted.messages, extracted.prompt));
    const baseSystem = extracted.system || buildDynamicSystemPrompt({
      activeModelLabel: foundationLabel,
      includeModelIdentity: includeFoundationModelIdentity,
      nowDate: new Date(),
      availableViews: DEFAULT_AVAILABLE_VIEWS,
    });

    if (extracted.tools.length > 0 && typeof this.foundationModel.generateWithTools === "function") {
      const res = await this.foundationModel.generateWithTools({
        systemPrompt: baseSystem,
        messages: extracted.messages.length > 0
          ? extracted.messages.map((m) => ({ role: m.role, content: m.content, ...(m.name ? { name: m.name } : {}) }))
          : [{ role: "user", content: extracted.prompt }],
        tools: extracted.tools,
        maxTokens: extracted.maxTokens,
        temperature: extracted.temperature,
      }).catch(() => ({
        text: "",
        toolCalls: undefined,
        engine: foundationLabel,
        available: false,
        finishReason: "error",
      }));
      if (effectiveSignal?.aborted) return "";
      const nativeCalls = parseStructuredToolCalls(res.toolCalls);
      const parsed = parsePlannerToolCallsFromText(res.available ? res.text : "", allowedToolNames);
      const mergedCalls = mergeStepToolCalls(nativeCalls, parsed.toolCalls);
      this.lastModelStep = {
        text: parsed.visibleText,
        toolCalls: mergedCalls,
        engine: res.engine || foundationLabel,
        finishReason: mergedCalls.length > 0 ? "tool_calls" : res.finishReason,
      };
      if (mergedCalls.length === 0 && parsed.visibleText !== "" && extracted.onStreamChunk) {
        await extracted.onStreamChunk(parsed.visibleText);
      }
      return parsed.visibleText;
    }

    const toolSupplement = formatAppleToolPromptSupplement(extracted.tools);
    const promptSystem = toolSupplement ? `${baseSystem}\n\n${toolSupplement}` : baseSystem;
    const afmRes = await runFoundationStream(this.foundationModel, {
      prompt: extracted.prompt,
      system: promptSystem,
      maxTokens: extracted.maxTokens,
      temperature: extracted.temperature,
      signal: effectiveSignal,
      onStreamChunk: extracted.onStreamChunk
        ? (delta) => extracted.onStreamChunk?.(delta)
        : undefined,
    });
    const parsed = parsePlannerToolCallsFromText(afmRes.text, allowedToolNames);
    this.lastModelStep = {
      text: parsed.visibleText,
      toolCalls: parsed.toolCalls,
      engine: foundationLabel,
      finishReason: parsed.toolCalls.length > 0 ? "tool_calls" : afmRes.finishReason,
    };
    return parsed.visibleText;
  }

  private async refreshModelAvailability(): Promise<void> {
    if (this.directLlm) {
      const directConfig = await this.directLlm.getConfig().catch(() => undefined);
      this.activeDirectLlmConfig = directConfig && directConfig.enabled && directConfig.configured
        ? directConfig
        : undefined;
    } else {
      this.activeDirectLlmConfig = undefined;
    }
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
      const rawUiViews = Array.isArray(voiceUi.uiViews)
        ? voiceUi.uiViews
        : Array.isArray(requestMeta.availableViews)
          ? requestMeta.availableViews
          : Array.isArray(body.availableViews)
            ? body.availableViews
            : undefined;
      const availableViews = rawUiViews && rawUiViews.length > 0
        ? rawUiViews.filter((v): v is string => typeof v === "string" && v.trim() !== "")
        : DEFAULT_AVAILABLE_VIEWS;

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
          availableViews,
        } as unknown as Memory["metadata"],
      };
      await rt.createMemory(incomingMemory, "messages");

      const state: State = await rt.composeState(incomingMemory);
      await this.refreshModelAvailability();
      const directActive = Boolean(this.activeDirectLlmConfig);
      const localActive = Boolean(this.activeLocalModelId);
      const foundationAvailable = Boolean(this.foundationModel && this.modelStatusCache.available);

      const planned = directActive || localActive || foundationAvailable
        ? await this.planTurn({
            rt,
            history: conv.messages.slice(-24),
            userText,
            incomingMemory,
            state,
            availableViews,
            onToken,
            signal: turnController.signal,
          })
        : await this.runOfflineDeterministicFallback({
            rt,
            userText,
            incomingMemory,
            state,
            availableViews,
            onToken,
            signal: turnController.signal,
          });

      if (turnController.signal.aborted) {
        return { text: planned.text, userMessageId, assistantMessageId, actionResults: planned.actionResults };
      }

      const assistantMemory: Memory = {
        id: makeUuid(),
        entityId: rt.agentId,
        agentId: rt.agentId,
        roomId: conv.roomId,
        content: { text: planned.text, source: "alpha-ios" },
        createdAt: nowMs + 1,
        ...(planned.engine
          ? { metadata: { type: "message", engine: planned.engine } as unknown as Memory["metadata"] }
          : {}),
      };
      await rt.createMemory(assistantMemory, "messages");
      this.conversations.append(
        conversationId,
        [
          { id: userMessageId, role: "user", text: userText, timestamp: nowMs, ...(clientMessageId ? { clientMessageId } : {}) },
          {
            id: assistantMessageId,
            role: "assistant",
            text: planned.text,
            timestamp: nowMs + 1,
            ...(planned.toolTrace && planned.toolTrace.length > 0 ? { toolTrace: planned.toolTrace } : {}),
          },
        ],
        userText,
      );
      if (clientMessageId) {
        this.rememberTurnActionResults(`${conversationId}:${clientMessageId}`, planned.actionResults);
      }

      return { text: planned.text, userMessageId, assistantMessageId, actionResults: planned.actionResults };
    } finally {
      externalSignal?.removeEventListener("abort", onExternalAbort);
      unregisterAbort(roomId);
      if (conversationId !== roomId) unregisterAbort(conversationId);
    }
  }

  private async planTurn(input: {
    readonly rt: AgentRuntime;
    readonly history: readonly IosStoredMessage[];
    readonly userText: string;
    readonly incomingMemory: Memory;
    readonly state: State;
    readonly availableViews: readonly string[];
    readonly onToken?: (delta: string) => void;
    readonly signal?: AbortSignal;
  }): Promise<{
    readonly text: string;
    readonly engine?: string;
    readonly actionResults: ReadonlyArray<Record<string, unknown>>;
    readonly toolTrace?: ReadonlyArray<IosStoredToolTraceEntry>;
  }> {
    const toolSpecs = buildPlannerToolSpecs(input.rt.actions, input.availableViews);
    const actionMap = new Map<string, Action>(input.rt.actions.map((a) => [a.name, a]));
    const usingDirectKey = Boolean(this.activeDirectLlmConfig);
    const usingLocalGguf = !usingDirectKey && Boolean(this.activeLocalModelId);
    const hasLargeContext = usingDirectKey || usingLocalGguf;
    const maxHistoryTurns = hasLargeContext ? 8 : 4;
    const maxHistoryChars = hasLargeContext ? 400 : 240;
    const cleanHistory = filterCleanHistory(input.history, maxHistoryTurns);
    const currentUserMessage: PlannerMessage = { role: "user", content: input.userText };
    const messages: PlannerMessage[] = [
      ...buildHistoryPlannerMessages(cleanHistory, hasLargeContext, maxHistoryChars),
      currentUserMessage,
    ];
    let turnStartIdx = messages.length - 1;
    const askModelIdentity = isModelIdentityQuestion(input.userText);
    const activeLabel = this.activeDirectLlmConfig
      ? formatDirectLlmEngineLabel(this.activeDirectLlmConfig)
      : formatActiveEngineDisplayName(this.activeLocalModelId, this.modelStatusCache.engine);
    const systemPrompt = buildDynamicSystemPrompt({
      activeModelLabel: activeLabel,
      includeModelIdentity: askModelIdentity,
      nowDate: new Date(),
      availableViews: input.availableViews,
    });

    const actionResults: Record<string, unknown>[] = [];
    const toolTrace: IosStoredToolTraceEntry[] = [];
    const executedSummaries: string[] = [];
    let hasReadToolExecuted = false;
    let usedEngine: string | undefined;
    let finalReply = "";
    let reachedNaturalStop = false;
    let prevStepCallSignature = "";
    let leakRetryUsed = false;

    const prevSignal = this.activeModelSignal;
    this.activeModelSignal = input.signal;
    try {
      for (let step = 0; step < MAX_PLANNER_STEPS; step += 1) {
        if (input.signal?.aborted) {
          return { text: finalReply, engine: usedEngine, actionResults };
        }
        const deferMutationReplyStream = step > 0 && executedSummaries.length > 0 && !hasReadToolExecuted;
        const stepTemperature = step === 0 && toolSpecs.length > 0 ? 0 : 0.25;
        const gate = new ToolSafeStreamGate(input.onToken, input.signal, !askModelIdentity);
        let stepOutcome = await this.invokePlannerModelStep({
          rt: input.rt,
          systemPrompt,
          messages,
          tools: toolSpecs,
          temperature: stepTemperature,
          stream: input.onToken !== undefined,
          onDelta: deferMutationReplyStream ? () => undefined : (delta) => gate.push(delta),
          signal: input.signal,
        });
        if (stepOutcome.engine) usedEngine = stepOutcome.engine;
        if (input.signal?.aborted) {
          return { text: gate.streamed.trim() || stepOutcome.text, engine: usedEngine, actionResults };
        }

        if (stepOutcome.toolCalls.length === 0 && stepOutcome.text === "" && step === 0) {
          if (stepOutcome.finishReason === "guardrail") {
            const recovered = await this.runGuardrailCleanRetry(input.rt, systemPrompt, input.userText, input.onToken, input.signal);
            if (recovered.text !== "") {
              finalReply = recovered.text;
              usedEngine = recovered.engine || usedEngine;
              reachedNaturalStop = true;
            }
            break;
          }
          const compactGate = new ToolSafeStreamGate(input.onToken, input.signal, !askModelIdentity);
          const compactOutcome = await this.invokePlannerModelStep({
            rt: input.rt,
            systemPrompt,
            messages: [currentUserMessage],
            tools: toolSpecs,
            temperature: toolSpecs.length > 0 ? 0 : 0.25,
            stream: input.onToken !== undefined,
            onDelta: (delta) => compactGate.push(delta),
            signal: input.signal,
          });
          if (compactOutcome.engine) usedEngine = compactOutcome.engine;
          if (input.signal?.aborted) {
            return { text: compactGate.streamed.trim() || compactOutcome.text, engine: usedEngine, actionResults };
          }
          messages.splice(0, messages.length, currentUserMessage);
          turnStartIdx = 0;
          if (compactOutcome.toolCalls.length > 0) {
            stepOutcome = compactOutcome;
          } else if (compactOutcome.text !== "") {
            const guarded = await this.finalizeTextWithLeakGuard({
              rt: input.rt,
              systemPrompt,
              candidateText: compactOutcome.text,
              gate: compactGate,
              askModelIdentity,
              leakRetryUsed,
              retryMessages: [currentUserMessage],
              retryDirectPrompt: input.userText,
              onToken: input.onToken,
              signal: input.signal,
            });
            leakRetryUsed = guarded.leakRetryUsed;
            if (guarded.engine) usedEngine = guarded.engine;
            finalReply = guarded.text;
            reachedNaturalStop = true;
            break;
          } else if (compactOutcome.finishReason === "guardrail") {
            const recovered = await this.runGuardrailCleanRetry(input.rt, systemPrompt, input.userText, input.onToken, input.signal);
            if (recovered.text !== "") {
              finalReply = recovered.text;
              usedEngine = recovered.engine || usedEngine;
              reachedNaturalStop = true;
            }
            break;
          } else {
            break;
          }
        }

        if (stepOutcome.toolCalls.length === 0) {
          if (stepOutcome.text !== "") {
            if (deferMutationReplyStream && isGenericGreetingOnly(stepOutcome.text)) {
              finalReply = executedSummaries.join(" ");
              input.onToken?.(finalReply);
              reachedNaturalStop = true;
              break;
            }
            const guarded = await this.finalizeTextWithLeakGuard({
              rt: input.rt,
              systemPrompt,
              candidateText: stepOutcome.text,
              gate,
              askModelIdentity,
              leakRetryUsed,
              retryMessages: actionResults.length > 0 ? messages.slice(turnStartIdx) : [currentUserMessage],
              retryDirectPrompt: actionResults.length > 0 ? undefined : input.userText,
              deterministicFallback: deferMutationReplyStream ? executedSummaries.join(" ") : undefined,
              onToken: input.onToken,
              signal: input.signal,
            });
            leakRetryUsed = guarded.leakRetryUsed;
            if (guarded.engine) usedEngine = guarded.engine;
            finalReply = guarded.text;
            reachedNaturalStop = true;
            break;
          }
          if (step > 0 && executedSummaries.length > 0 && !hasReadToolExecuted) {
            finalReply = executedSummaries.join(" ");
            input.onToken?.(finalReply);
            reachedNaturalStop = true;
          }
          break;
        }

        const dedupedCalls = deduplicateToolCalls(stepOutcome.toolCalls);
        const stepSignature = dedupedCalls.map((c) => `${c.name}:${c.argumentsJSON}`).join("|");
        if (stepSignature !== "" && stepSignature === prevStepCallSignature) {
          break;
        }
        prevStepCallSignature = stepSignature;
        messages.push({
          role: "assistant",
          content: usingDirectKey ? stepOutcome.text.trim() : formatAssistantToolCallsContent(stepOutcome.text, dedupedCalls),
          toolCalls: dedupedCalls.map((call) => ({ id: call.id, name: call.name, argumentsJSON: call.argumentsJSON })),
        });

        const batchResults = await this.executeToolBatch({
          rt: input.rt,
          calls: dedupedCalls,
          actionMap,
          incomingMemory: input.incomingMemory,
          state: input.state,
          signal: input.signal,
        });
        for (const entry of batchResults) {
          actionResults.push(entry.recorded);
          toolTrace.push({
            id: entry.toolCallId,
            name: entry.toolName,
            argumentsJSON: entry.argumentsJSON,
            resultText: entry.resultText.slice(0, 300),
            ok: entry.success,
          });
          if (READ_ONLY_TOOL_NAMES.has(entry.toolName)) hasReadToolExecuted = true;
          if (entry.summaryText) executedSummaries.push(entry.summaryText);
          messages.push({
            role: "tool",
            name: entry.toolName,
            toolCallId: entry.toolCallId,
            content: entry.toolContent,
          });
        }

        if (
          !hasLargeContext &&
          step === 0 &&
          batchResults.length === 1 &&
          batchResults[0]?.toolName === "VIEWS" &&
          batchResults[0].success &&
          batchResults[0].summaryText !== ""
        ) {
          finalReply = batchResults[0].summaryText;
          input.onToken?.(finalReply);
          reachedNaturalStop = true;
          break;
        }
      }

      if (!reachedNaturalStop && !input.signal?.aborted && actionResults.length > 0) {
        const summarized = await this.runPostLoopSummaryStep({
          rt: input.rt,
          systemPrompt,
          messages,
          turnStartIdx,
          hasLargeContext,
          executedSummaries,
          hasReadToolExecuted,
          askModelIdentity,
          leakRetryUsed,
          onToken: input.onToken,
          signal: input.signal,
        });
        if (summarized.engine) usedEngine = summarized.engine;
        finalReply = summarized.text;
      }
    } finally {
      this.activeModelSignal = prevSignal;
    }

    if (input.signal?.aborted) {
      return { text: finalReply, engine: usedEngine, actionResults, ...(toolTrace.length > 0 ? { toolTrace } : {}) };
    }
    if (finalReply === "") {
      finalReply = executedSummaries.length > 0
        ? executedSummaries.join(" ")
        : "I couldn't answer that directly on-device — try rephrasing or starting a fresh chat.";
      input.onToken?.(finalReply);
    }
    return { text: finalReply, engine: usedEngine, actionResults, ...(toolTrace.length > 0 ? { toolTrace } : {}) };
  }

  private async finalizeTextWithLeakGuard(input: {
    readonly rt: AgentRuntime;
    readonly systemPrompt: string;
    readonly candidateText: string;
    readonly gate: ToolSafeStreamGate;
    readonly askModelIdentity: boolean;
    readonly leakRetryUsed: boolean;
    readonly retryMessages: readonly PlannerMessage[];
    readonly retryDirectPrompt?: string;
    readonly deterministicFallback?: string;
    readonly onToken?: (delta: string) => void;
    readonly signal?: AbortSignal;
  }): Promise<{ readonly text: string; readonly engine?: string; readonly leakRetryUsed: boolean }> {
    if (!input.askModelIdentity && !input.leakRetryUsed && MODEL_IDENTITY_LEAK_RE.test(input.candidateText)) {
      if (input.deterministicFallback && input.deterministicFallback !== "") {
        if (input.gate.streamed === "") input.onToken?.(input.deterministicFallback);
        return { text: input.deterministicFallback, leakRetryUsed: true };
      }
      const retryOnToken = input.gate.streamed === "" ? input.onToken : undefined;
      const recovered = await this.runModelIdentityLeakCleanRetry(
        input.rt,
        input.systemPrompt,
        input.retryMessages,
        input.retryDirectPrompt,
        retryOnToken,
        input.signal,
      );
      if (recovered.text !== "") {
        return { text: recovered.text, ...(recovered.engine ? { engine: recovered.engine } : {}), leakRetryUsed: true };
      }
      input.gate.flushFinal(input.candidateText);
      return { text: input.candidateText, ...(recovered.engine ? { engine: recovered.engine } : {}), leakRetryUsed: true };
    }
    input.gate.flushFinal(input.candidateText);
    return { text: input.candidateText, leakRetryUsed: input.leakRetryUsed };
  }

  private async runPostLoopSummaryStep(input: {
    readonly rt: AgentRuntime;
    readonly systemPrompt: string;
    readonly messages: readonly PlannerMessage[];
    readonly turnStartIdx: number;
    readonly hasLargeContext: boolean;
    readonly executedSummaries: readonly string[];
    readonly hasReadToolExecuted: boolean;
    readonly askModelIdentity: boolean;
    readonly leakRetryUsed: boolean;
    readonly onToken?: (delta: string) => void;
    readonly signal?: AbortSignal;
  }): Promise<{ readonly text: string; readonly engine?: string }> {
    const turnMessages = input.messages.slice(input.turnStartIdx);
    const summaryContext = input.hasLargeContext ? input.messages : turnMessages;
    const summaryPrompt: PlannerMessage = { role: "user", content: "Summarize the completed actions and findings above concisely for the user." };
    const deferSummaryStream = input.executedSummaries.length > 0 && !input.hasReadToolExecuted;
    const summaryGate = new ToolSafeStreamGate(input.onToken, input.signal, !input.askModelIdentity);
    const summaryStep = await this.invokePlannerModelStep({
      rt: input.rt,
      systemPrompt: input.systemPrompt,
      messages: [...summaryContext, summaryPrompt],
      tools: [],
      temperature: 0.25,
      stream: input.onToken !== undefined,
      onDelta: deferSummaryStream ? () => undefined : (delta) => summaryGate.push(delta),
      signal: input.signal,
    });
    let engine = summaryStep.engine || undefined;
    if (summaryStep.text !== "" && !(deferSummaryStream && isGenericGreetingOnly(summaryStep.text))) {
      const guarded = await this.finalizeTextWithLeakGuard({
        rt: input.rt,
        systemPrompt: input.systemPrompt,
        candidateText: summaryStep.text,
        gate: summaryGate,
        askModelIdentity: input.askModelIdentity,
        leakRetryUsed: input.leakRetryUsed,
        retryMessages: [...turnMessages, summaryPrompt],
        deterministicFallback: deferSummaryStream ? input.executedSummaries.join(" ") : undefined,
        onToken: input.onToken,
        signal: input.signal,
      });
      if (guarded.engine) engine = guarded.engine;
      return { text: guarded.text, ...(engine ? { engine } : {}) };
    }
    if (input.executedSummaries.length > 0) {
      const joined = input.executedSummaries.join(" ");
      input.onToken?.(joined);
      return { text: joined, ...(engine ? { engine } : {}) };
    }
    return { text: "", ...(engine ? { engine } : {}) };
  }

  private async invokePlannerModelStep(input: {
    readonly rt: AgentRuntime;
    readonly systemPrompt: string;
    readonly messages: readonly PlannerMessage[];
    readonly tools: readonly PlannerToolSpec[];
    readonly temperature: number;
    readonly stream: boolean;
    readonly onDelta: (delta: string) => void;
    readonly signal?: AbortSignal;
    readonly directPrompt?: string;
  }): Promise<ModelStepOutcome> {
    this.lastModelStep = { text: "", toolCalls: [], engine: "", finishReason: "" };
    try {
      const generated = await input.rt.useModel("TEXT_LARGE", {
        prompt: input.directPrompt ?? formatMessagesForPrompt(input.messages),
        messages: input.messages.map((m) => ({
          role: m.role,
          content: m.content,
          ...(m.name ? { name: m.name } : {}),
          ...(m.toolCallId ? { toolCallId: m.toolCallId } : {}),
          ...(m.toolCalls && m.toolCalls.length > 0
            ? {
                toolCalls: m.toolCalls.map((tc) => ({
                  id: tc.id,
                  name: tc.name,
                  arguments: tc.argumentsJSON,
                })),
              }
            : {}),
        })),
        system: input.systemPrompt,
        tools: input.tools.map((t) => ({
          name: t.name,
          description: t.description,
          parameters: t.parameters as JSONSchema,
        })),
        temperature: input.temperature,
        stream: input.stream,
        onStreamChunk: input.stream ? (chunk: string) => { input.onDelta(chunk); } : undefined,
      });
      const step = this.lastModelStep;
      const fallbackText = typeof generated === "string" ? generated.trim() : "";
      return {
        text: step.text !== "" ? step.text : fallbackText,
        toolCalls: step.toolCalls,
        engine: step.engine,
        finishReason: step.finishReason,
      };
    } catch {
      return { text: "", toolCalls: [], engine: "", finishReason: "error" };
    }
  }

  private async runGuardrailCleanRetry(
    rt: AgentRuntime,
    systemPrompt: string,
    userText: string,
    onToken?: (delta: string) => void,
    signal?: AbortSignal,
  ): Promise<{ readonly text: string; readonly engine: string }> {
    const gate = new ToolSafeStreamGate(onToken, signal);
    const retryStep = await this.invokePlannerModelStep({
      rt,
      systemPrompt,
      messages: [{ role: "user", content: userText }],
      directPrompt: userText,
      tools: [],
      temperature: 0.25,
      stream: onToken !== undefined,
      onDelta: (delta) => gate.push(delta),
      signal,
    });
    if (retryStep.text !== "") {
      gate.flushFinal(retryStep.text);
    }
    return { text: retryStep.text, engine: retryStep.engine };
  }

  private async runModelIdentityLeakCleanRetry(
    rt: AgentRuntime,
    systemPrompt: string,
    messages: readonly PlannerMessage[],
    directPrompt: string | undefined,
    onToken?: (delta: string) => void,
    signal?: AbortSignal,
  ): Promise<{ readonly text: string; readonly engine: string }> {
    const gate = new ToolSafeStreamGate(onToken, signal);
    const retryStep = await this.invokePlannerModelStep({
      rt,
      systemPrompt,
      messages,
      ...(directPrompt !== undefined ? { directPrompt } : {}),
      tools: [],
      temperature: 0.25,
      stream: onToken !== undefined,
      onDelta: (delta) => gate.push(delta),
      signal,
    });
    if (retryStep.text !== "") {
      gate.flushFinal(retryStep.text);
    }
    return { text: retryStep.text, engine: retryStep.engine };
  }

  private async executeToolBatch(input: {
    readonly rt: AgentRuntime;
    readonly calls: readonly ElizaLocalLlmToolCall[];
    readonly actionMap: ReadonlyMap<string, Action>;
    readonly incomingMemory: Memory;
    readonly state: State;
    readonly signal?: AbortSignal;
  }): Promise<ReadonlyArray<{
    readonly toolName: string;
    readonly toolCallId: string;
    readonly argumentsJSON: string;
    readonly toolContent: string;
    readonly recorded: Record<string, unknown>;
    readonly summaryText: string;
    readonly resultText: string;
    readonly success: boolean;
  }>> {
    const results: Array<{
      readonly toolName: string;
      readonly toolCallId: string;
      readonly argumentsJSON: string;
      readonly toolContent: string;
      readonly recorded: Record<string, unknown>;
      readonly summaryText: string;
      readonly resultText: string;
      readonly success: boolean;
    }> = [];
    let idx = 0;
    while (idx < input.calls.length) {
      const current = input.calls[idx];
      if (!current) break;
      if (READ_ONLY_TOOL_NAMES.has(current.name)) {
        const readBatch: ElizaLocalLlmToolCall[] = [];
        while (idx < input.calls.length) {
          const candidate = input.calls[idx];
          if (!candidate || !READ_ONLY_TOOL_NAMES.has(candidate.name)) break;
          readBatch.push(candidate);
          idx += 1;
        }
        const batchOut = await Promise.all(
          readBatch.map((call) => this.executeSingleToolCall(input.rt, call, input.actionMap, input.incomingMemory, input.state, input.signal)),
        );
        results.push(...batchOut);
      } else {
        const one = await this.executeSingleToolCall(input.rt, current, input.actionMap, input.incomingMemory, input.state, input.signal);
        results.push(one);
        idx += 1;
      }
    }
    return results;
  }

  private async executeSingleToolCall(
    rt: AgentRuntime,
    call: ElizaLocalLlmToolCall,
    actionMap: ReadonlyMap<string, Action>,
    incomingMemory: Memory,
    state: State,
    signal?: AbortSignal,
  ): Promise<{
    readonly toolName: string;
    readonly toolCallId: string;
    readonly argumentsJSON: string;
    readonly toolContent: string;
    readonly recorded: Record<string, unknown>;
    readonly summaryText: string;
    readonly resultText: string;
    readonly success: boolean;
  }> {
    const parsedArgs = call.arguments ?? parseJsonRecord(call.argumentsJSON) ?? {};
    const action = actionMap.get(call.name);
    if (!action) {
      const errorMsg = `Unknown tool "${call.name}".`;
      return {
        toolName: call.name,
        toolCallId: call.id,
        argumentsJSON: call.argumentsJSON,
        toolContent: JSON.stringify({ ok: false, error: errorMsg }),
        recorded: {
          action: call.name,
          data: {
            toolCallId: call.id,
            argumentsJSON: call.argumentsJSON,
            arguments: parsedArgs,
            success: false,
            error: errorMsg,
          },
        },
        summaryText: "",
        resultText: errorMsg,
        success: false,
      };
    }

    const handlerOptions: HandlerOptions = {
      abortSignal: signal,
      parameters: parsedArgs as ActionParameters,
    };
    const actionResult = await action.handler(rt, incomingMemory, state, handlerOptions).catch((cause): ActionResult => ({
      success: false,
      text: cause instanceof Error ? cause.message : String(cause),
      error: cause instanceof Error ? cause.message : String(cause),
    }));

    const resultText = actionResult.text ?? (actionResult.error ? String(actionResult.error) : "");
    return {
      toolName: action.name,
      toolCallId: call.id,
      argumentsJSON: call.argumentsJSON,
      toolContent: serializeToolResultForLlm(actionResult),
      recorded: {
        action: action.name,
        data: {
          toolCallId: call.id,
          arguments: parsedArgs,
          ...(actionResult.data ? asRecord(actionResult.data) : {}),
          ...(actionResult.values ? { values: actionResult.values } : {}),
          ...(actionResult.text ? { text: actionResult.text } : {}),
          success: actionResult.success,
        },
      },
      summaryText: actionResult.success && actionResult.text ? actionResult.text : "",
      resultText,
      success: actionResult.success,
    };
  }

  private async runOfflineDeterministicFallback(input: {
    readonly rt: AgentRuntime;
    readonly userText: string;
    readonly incomingMemory: Memory;
    readonly state: State;
    readonly availableViews: readonly string[];
    readonly onToken?: (delta: string) => void;
    readonly signal?: AbortSignal;
  }): Promise<{
    readonly text: string;
    readonly engine?: string;
    readonly actionResults: ReadonlyArray<Record<string, unknown>>;
    readonly toolTrace?: ReadonlyArray<IosStoredToolTraceEntry>;
  }> {
    const actionMap = new Map<string, Action>(input.rt.actions.map((a) => [a.name, a]));
    const offlineCall = this.matchOfflineCommand(input.userText, input.availableViews);
    if (offlineCall) {
      const executed = await this.executeSingleToolCall(
        input.rt,
        offlineCall,
        actionMap,
        input.incomingMemory,
        input.state,
        input.signal,
      );
      const replyText = executed.summaryText || "Done.";
      if (!input.signal?.aborted) input.onToken?.(replyText);
      return {
        text: replyText,
        actionResults: [executed.recorded],
        toolTrace: [
          {
            id: executed.toolCallId,
            name: executed.toolName,
            argumentsJSON: executed.argumentsJSON,
            resultText: executed.resultText.slice(0, 300),
            ok: executed.success,
          },
        ],
      };
    }

    if (this.photoGraph && isPhotoMemoryQuestion(input.userText)) {
      const asked = await this.photoGraph.askMemory({ question: input.userText, limit: 6 }).catch(() => undefined);
      if (asked?.answer && asked.answer.trim() !== "") {
        const askedEngine = asString(asked.engineUsed ?? asked.engine);
        if (!input.signal?.aborted) input.onToken?.(asked.answer);
        return { text: asked.answer, ...(askedEngine ? { engine: askedEngine } : {}), actionResults: [] };
      }
    }

    const fallback =
      "On-device AI isn't available on this device right now. You can still ask me to open any app, take a note, add a reminder, set a timer or alarm, or configure a provider in Settings.";
    if (!input.signal?.aborted) input.onToken?.(fallback);
    return { text: fallback, actionResults: [] };
  }

  private matchOfflineCommand(text: string, availableViews: readonly string[]): ElizaLocalLlmToolCall | undefined {
    const navTarget = matchOfflineNavigationView(text, availableViews);
    if (navTarget) return makeToolCall("VIEWS", { viewId: navTarget.id });

    const noteParsed = parseOfflineCreateNoteText(text);
    if (noteParsed) return makeToolCall("NOTES_CREATE", { title: noteParsed.title, body: noteParsed.body, color: "yellow" });

    const reminderTitle = parseOfflineCreateReminderText(text);
    if (reminderTitle) return makeToolCall("REMINDERS_CREATE", { title: reminderTitle });

    const timerParsed = parseOfflineSetTimerDuration(text);
    if (timerParsed) {
      return makeToolCall("CLOCK_TIMER", {
        action: "create",
        durationSeconds: timerParsed.durationSeconds,
        ...(timerParsed.label ? { label: timerParsed.label } : {}),
      });
    }

    const alarmParsed = parseOfflineSetAlarmTime(text);
    if (alarmParsed) {
      return makeToolCall("CLOCK_ALARM", {
        action: "create",
        hour: alarmParsed.hour,
        minute: alarmParsed.minute,
        ...(alarmParsed.label ? { label: alarmParsed.label } : {}),
      });
    }

    return undefined;
  }

  private async handleCalendarRoute(
    method: string,
    searchParams: URLSearchParams,
    body: Record<string, unknown>,
  ): Promise<IosAgentHttpResponse> {
    if (!this.calendar) {
      return { status: 200, data: { available: false, events: [] } };
    }
    if (method === "GET") {
      const startOfToday = new Date();
      startOfToday.setHours(0, 0, 0, 0);
      const startMs = parseTimestampMs(searchParams.get("startMs") ?? searchParams.get("start")) ?? startOfToday.getTime();
      const endMs = parseTimestampMs(searchParams.get("endMs") ?? searchParams.get("end")) ?? startMs + 30 * 86_400_000;
      const limit = Math.max(1, Math.min(200, Math.trunc(asCoercedNumber(searchParams.get("limit")) ?? 50)));
      const res = await this.calendar.listEvents({ startMs, endMs, limit }).catch(() => ({ available: false, events: [] as readonly ElizaNativeCalendarEvent[] }));
      return { status: 200, data: { available: res.available, events: res.events } };
    }
    if (method === "POST") {
      const title = asString(body.title);
      const startMs = parseTimestampMs(body.startMs ?? body.startIso);
      const endMs = parseTimestampMs(body.endMs ?? body.endIso);
      if (!title || startMs === undefined || endMs === undefined || endMs <= startMs) {
        return { status: 400, data: { ok: false, error: "invalid_calendar_event" } };
      }
      const res = await this.calendar.createEvent({
        title,
        startMs,
        endMs,
        ...(asString(body.location) ? { location: asString(body.location) } : {}),
        ...(typeof body.notes === "string" ? { notes: body.notes } : {}),
      }).catch((cause) => ({ ok: false, error: cause instanceof Error ? cause.message : String(cause) }));
      return { status: res.ok ? 201 : 400, data: res };
    }
    return { status: 200, data: { available: true, events: [] } };
  }

  private handleNotesRoute(method: string, pathname: string, body: Record<string, unknown>): IosAgentHttpResponse {
    if (method === "GET" && pathname === "/api/notes/state") {
      return { status: 200, data: { success: true, data: this.notes.snapshot() } };
    }
    if (method === "POST" && pathname === "/api/notes/interact") {
      const capability = asString(body.capability) ?? "get-notes";
      const result = this.notes.interact(capability, asRecord(body.params));
      if (
        capability === "create-note" ||
        capability === "update-note" ||
        capability === "delete-note" ||
        capability === "restore-note"
      ) {
        this.emitLiveEvent("notes", capability);
      }
      return {
        status: 200,
        data: { requestId: makeUuid(), success: true, result },
      };
    }
    if (method === "POST" && pathname === "/api/notes/trash/erase") {
      const erased = this.notes.eraseTrash(body);
      if (erased.erased > 0) this.emitLiveEvent("notes", "erase-trash");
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
      if (alarm.enabled) {
        void this.notifier.schedule({
          id: `alarm-${alarm.id}`,
          title: alarm.label || "Alarm",
          body: `Alarm for ${formatAlarmDisplayTime(alarm.hour, alarm.minute)}`,
          fireAtMs: computeNextAlarmFireAtMs(alarm.hour, alarm.minute),
        }).catch(() => undefined);
      }
      this.emitLiveEvent("clock", "clock-alarm-create");
      return { status: 201, data: { alarm, snapshot: this.clock.snapshot() } };
    }
    if (method === "DELETE" && pathname.startsWith("/api/alpha/clock/alarms/")) {
      const id = decodeURIComponent(pathname.slice("/api/alpha/clock/alarms/".length));
      const removed = this.clock.deleteAlarm(id);
      if (removed) {
        void this.notifier.cancel(`alarm-${id}`).catch(() => undefined);
        this.emitLiveEvent("clock", "clock-alarm-delete");
      }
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
      if (timer.status === "running") {
        void this.notifier.schedule({
          id: `timer-${timer.id}`,
          title: timer.label ? `Timer: ${timer.label}` : "Timer Done",
          body: `Your ${formatDurationLabel(timer.durationMs)} timer has finished.`,
          fireAtMs: timer.endAtMs ?? Date.now() + timer.durationMs,
        }).catch(() => undefined);
      }
      this.emitLiveEvent("clock", "clock-timer-create");
      return { status: 201, data: { timer, snapshot: this.clock.snapshot() } };
    }
    if (method === "DELETE" && pathname.startsWith("/api/alpha/clock/timers/")) {
      const id = decodeURIComponent(pathname.slice("/api/alpha/clock/timers/".length));
      const removed = this.clock.deleteTimer(id);
      if (removed) {
        void this.notifier.cancel(`timer-${id}`).catch(() => undefined);
        this.emitLiveEvent("clock", "clock-timer-delete");
      }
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
      this.emitLiveEvent("reminders", "reminder-list-create");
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
        if (list) this.emitLiveEvent("reminders", "reminder-list-update");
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
        if (list) this.emitLiveEvent("reminders", "reminder-list-delete");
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
      this.emitLiveEvent("reminders", "reminder-item-create");
      return { status: 201, data: { item, snapshot: this.reminders.snapshot() } };
    }
    if (pathname.startsWith("/api/alpha/reminders/items/")) {
      const rest = pathname.slice("/api/alpha/reminders/items/".length);
      const [rawId, action] = rest.split("/");
      const id = decodeURIComponent(rawId ?? "");
      if (method === "POST" && action === "complete") {
        const item = this.reminders.completeItem(id);
        if (item) this.emitLiveEvent("reminders", "reminder-item-complete");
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
        if (item) this.emitLiveEvent("reminders", "reminder-item-reopen");
        return item ? { status: 200, data: { item, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
      if (method === "POST" && action === "restore") {
        const rawItem = asRecord(body.item);
        const sanitized = Object.keys(rawItem).length > 0 ? sanitizeReminderItemPatch(rawItem) : undefined;
        const item = this.reminders.restoreItem(id, sanitized);
        if (item) this.emitLiveEvent("reminders", "reminder-item-restore");
        return item ? { status: 200, data: { item, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
      if (method === "POST" && action === "snooze") {
        const snoozedUntilMs = body.snoozedUntilMs === null ? null : asNumber(body.snoozedUntilMs);
        if (snoozedUntilMs === undefined) return { status: 400, data: { error: "invalid_snooze_until" } };
        const item = this.reminders.snoozeItem(id, snoozedUntilMs);
        if (item) this.emitLiveEvent("reminders", "reminder-item-snooze");
        return item ? { status: 200, data: { item, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
      if (method === "PATCH" && !action) {
        const item = this.reminders.updateItem(id, sanitizeReminderItemPatch(body));
        if (item) this.emitLiveEvent("reminders", "reminder-item-update");
        return item ? { status: 200, data: { item, snapshot: this.reminders.snapshot() } } : { status: 404, data: { error: "reminder_not_found" } };
      }
      if (method === "DELETE" && !action) {
        const item = this.reminders.deleteItem(id);
        if (item) this.emitLiveEvent("reminders", "reminder-item-delete");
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
