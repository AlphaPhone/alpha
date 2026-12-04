// spec/app/platform/index.md, "Story: Talk to the resident agent"
import { type Effect, Stream } from "effect";
import { plugin as capacitorPlugin, isNativePluginAvailable } from "./capacitor.ts";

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
export interface NativePhotoGraphBridge {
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
export interface NativeSafariBridge {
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

/** `periodic` merged with a `refresh` each time the resident agent's view feed says `domain` changed; a failing feed only ends the merged refreshes. */
export function withDomainRefreshes<A, E, R, B, E2, R2>(
  periodic: Stream.Stream<A, E, R>,
  view: Stream.Stream<unknown, unknown>,
  domain: IosAgentLiveEvent["domain"],
  refresh: () => Effect.Effect<B, E2, R2>,
): Stream.Stream<A | B, E | E2, R | R2> {
  const liveEvents = Stream.mapEffect(
    Stream.filter(Stream.catch(view, () => Stream.empty), (event) => isDomainRefreshEvent(event, domain)),
    () => refresh(),
  );
  return Stream.merge(periodic, liveEvents);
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
