import { createHash, randomUUID } from "node:crypto";
import http, { type IncomingMessage, type ServerResponse } from "node:http";
import net, { type AddressInfo, type Socket } from "node:net";
import { pipeline, type Duplex } from "node:stream";
import { Option, Schema } from "effect";
import { type EmulatorWebSocket, acceptWebSocket } from "vibestack/emulate";

/** Single streaming HTTP turn path (STT -> LLM -> TTS over NDJSON). */
export const ALPHA_VOICE_TURN_PATH = "/api/v1/alpha/voice/turn";

/** Full-duplex streaming WebSocket voice path. */
export const ALPHA_VOICE_STREAM_PATH = "/api/v1/alpha/voice/stream";

/** Leading tag byte for binary PCM16 TTS audio frames on the voice WebSocket. */
export const VOICE_BINARY_AUDIO_TAG = 0x01;

const LOOPBACK_ORIGIN = /^https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/i;
const ABBREVIATION_MASK = /\b(?:Dr|Mr|Mrs|Ms|Prof|Sr|Jr|St|vs|etc|e\.g|i\.e|U\.S|a\.m|p\.m|Inc|Ltd|Ave|Blvd|Rd|No|Jan|Feb|Mar|Apr|Aug|Sep|Oct|Nov|Dec|Gov|Rep|Sen|Mt)\./gi;
const NUMERIC_PUNCTUATION = /(?<=\d)[.,:](?=\d)/g;
const LIST_INDEX_MASK = /(?:^|\n)\s*\d+\./g;

const CARTESIA_VERSIONS = {
  rest: "2025-04-16",
  sttWs: "2026-08-14",
  ttsWs: "2026-03-01",
  batchSttModel: "ink-whisper",
  realtimeSttModel: "ink-2",
} as const;

const LIMITS = {
  maxAudioBytes: 2 * 1024 * 1024,
  maxBodyBytes: 3 * 1024 * 1024,
  maxWsTextBytes: 128 * 1024,
  maxMessages: 40,
  maxMessagesBytes: 64 * 1024,
  maxTokens: 1024,
  defaultMaxTokens: 512,
  maxTtsChars: 4096,
  maxConcurrentPerKey: 2,
  maxConcurrentSocketsPerKey: 4,
  wsHelloTimeoutMs: 10_000,
  authCacheMaxEntries: 1024,
  authCacheTtlMs: 60_000,
  authCacheSoftTtlMs: 30_000,
  authCacheHardTtlMs: 120_000,
  maxSttBufferBytes: 2 * 1024 * 1024,
  maxSessionSttBytes: 16 * 1024 * 1024,
  maxClauseChars: 240,
  sttFinalizeTimeoutMs: 1_000,
  sttHttpTimeoutMs: 15_000,
  llmTimeoutMs: 30_000,
  ttsTimeoutMs: 20_000,
  ttsIdleRecycleMs: 25_000,
  defaultSampleRate: 16_000,
  allowedSampleRates: [8000, 16000, 22050, 24000, 44100] as readonly number[],
} as const;

/** Speech provider settings passed from `startCloud` into the local voice gateway. */
export interface AlphaVoiceGatewaySpeech {
  readonly baseUrl: string;
  readonly realtimeUrl: string;
  readonly apiKey: string;
  readonly defaultVoiceId: string;
  readonly voiceIds: readonly string[];
  readonly ttsModelId: string;
  readonly sttLanguage: string;
}

/** Seeded owner credential recognized directly by the local voice gateway. */
export interface AlphaVoiceGatewayOwner {
  readonly token: string;
  readonly accountId: string;
  readonly organizationId: string;
}

/** Startup configuration for {@link startAlphaVoiceGateway}. */
export interface AlphaVoiceGatewayOptions {
  readonly upstream: URL;
  readonly inferenceBaseUrl: string;
  readonly inferenceApiKey: string;
  readonly model: string;
  readonly speech?: AlphaVoiceGatewaySpeech;
  readonly owners: ReadonlyMap<string, AlphaVoiceGatewayOwner>;
}

/** Running loopback gateway handle fronting `elizaos-cloud serve` with Alpha's voice routes. */
export interface RunningAlphaVoiceGateway {
  readonly origin: string;
  stop(): Promise<void>;
}

interface VerifiedPrincipal {
  readonly userId: string;
  readonly organizationId: string;
}

interface OutboundSocket {
  readonly readyState: number;
  send(data: string | Uint8Array): void;
  close(code?: number, reason?: string): void;
  addEventListener(type: "open" | "close" | "error", listener: () => void): void;
  addEventListener(type: "message", listener: (event: { readonly data: unknown }) => void): void;
  removeEventListener(type: "open" | "close" | "error", listener: () => void): void;
  removeEventListener(type: "message", listener: (event: { readonly data: unknown }) => void): void;
}

class GatewayRefusal extends Error {
  readonly status: number;
  readonly code: string;
  readonly retryAfter: number;

  constructor(status: number, code: string, retryAfter = 0) {
    super(code);
    this.status = status;
    this.code = code;
    this.retryAfter = retryAfter;
  }
}

const encoder = new TextEncoder();
const decoder = new TextDecoder("utf-8", { fatal: true });

const chatMessageSchema = Schema.Struct({
  role: Schema.Literals(["system", "user", "assistant"]),
  content: Schema.String,
});
const turnIdField = Schema.String.check(Schema.isPattern(/^[A-Za-z0-9._:-]{1,64}$/));
const voiceIdField = Schema.String.check(Schema.isPattern(/^[A-Za-z0-9_-]{1,64}$/));

const turnRequestSchema = Schema.Struct({
  turnId: Schema.optional(turnIdField),
  audio: Schema.optional(Schema.Struct({
    pcm16Base64: Schema.String.check(Schema.isNonEmpty()),
    sampleRate: Schema.optional(Schema.Number),
  })),
  text: Schema.optional(Schema.String),
  messages: Schema.optional(Schema.Array(chatMessageSchema)),
  voiceId: Schema.optional(voiceIdField),
  tts: Schema.optional(Schema.Boolean),
  sampleRate: Schema.optional(Schema.Number),
  maxTokens: Schema.optional(Schema.Number),
});

const wsClientFrameSchema = Schema.Union([
  Schema.Struct({
    t: Schema.Literal("hello"),
    token: Schema.optional(Schema.String.check(Schema.isNonEmpty())),
    voiceId: Schema.optional(voiceIdField),
    sampleRate: Schema.optional(Schema.Number),
    inputSampleRate: Schema.optional(Schema.Number),
    tts: Schema.optional(Schema.Boolean),
  }),
  Schema.Struct({
    t: Schema.Literal("context"),
    turnId: Schema.optional(turnIdField),
    messages: Schema.optional(Schema.Array(chatMessageSchema)),
    voiceId: Schema.optional(voiceIdField),
    tts: Schema.optional(Schema.Boolean),
    maxTokens: Schema.optional(Schema.Number),
  }),
  Schema.Struct({
    t: Schema.Literal("commit"),
    turnId: Schema.optional(turnIdField),
    messages: Schema.optional(Schema.Array(chatMessageSchema)),
    text: Schema.optional(Schema.String),
    voiceId: Schema.optional(voiceIdField),
    tts: Schema.optional(Schema.Boolean),
    maxTokens: Schema.optional(Schema.Number),
  }),
  Schema.Struct({
    t: Schema.Literal("speak"),
    turnId: Schema.optional(turnIdField),
    text: Schema.String,
    voiceId: Schema.optional(voiceIdField),
  }),
  Schema.Struct({
    t: Schema.Literal("cancel"),
    turnId: Schema.optional(turnIdField),
    discardAudio: Schema.optional(Schema.Boolean),
  }),
]);

type ChatMessage = typeof chatMessageSchema.Type;
type WsClientFrame = typeof wsClientFrameSchema.Type;

function maskNonBoundaryPunctuation(text: string): string {
  return text
    .replace(ABBREVIATION_MASK, (match) => " ".repeat(match.length))
    .replace(LIST_INDEX_MASK, (match) => match.replace(/\d+\./, (num) => " ".repeat(num.length)))
    .replace(NUMERIC_PUNCTUATION, " ");
}

function suffixOverlap(haystack: string, needle: string): number {
  let width = Math.min(haystack.length, needle.length - 1);
  while (width > 0) {
    if (haystack.endsWith(needle.slice(0, width))) return width;
    width -= 1;
  }
  return 0;
}

class ReasoningTagFilter {
  private inside = false;
  private carry = "";
  private sawOutput = false;
  private stripLeadingAfterClose = false;

  accept(chunk: string): string {
    if (chunk === "") return "";
    this.carry += chunk;
    const emitted: string[] = [];
    while (this.carry.length > 0) {
      if (!this.inside && this.stripLeadingAfterClose && !this.sawOutput) {
        this.carry = this.carry.trimStart();
        if (this.carry.length === 0) break;
      }
      const normalized = this.carry.toLowerCase();
      if (this.inside) {
        const endPos = normalized.indexOf("</think>");
        if (endPos === -1) {
          const tailKeep = suffixOverlap(normalized, "</think>");
          this.carry = tailKeep === 0 ? "" : this.carry.slice(-tailKeep);
          break;
        }
        this.inside = false;
        const afterClose = this.carry.slice(endPos + 8);
        if (!this.sawOutput) {
          this.stripLeadingAfterClose = true;
          this.carry = afterClose.trimStart();
        } else {
          this.carry = afterClose;
        }
        continue;
      }
      const startPos = normalized.indexOf("<think>");
      const strayEndPos = normalized.indexOf("</think>");
      if (strayEndPos !== -1 && (startPos === -1 || strayEndPos < startPos)) {
        const leading = this.carry.slice(0, strayEndPos);
        if (this.sawOutput || leading.trim() !== "") {
          if (leading !== "") {
            emitted.push(leading);
            this.sawOutput = true;
            this.stripLeadingAfterClose = false;
          }
          this.carry = this.carry.slice(strayEndPos + 8);
        } else {
          this.stripLeadingAfterClose = true;
          this.carry = this.carry.slice(strayEndPos + 8).trimStart();
        }
        continue;
      }
      if (startPos !== -1) {
        const prefix = this.carry.slice(0, startPos);
        if (this.sawOutput || prefix.trim() !== "") {
          if (prefix.length > 0) {
            emitted.push(prefix);
            this.sawOutput = true;
            this.stripLeadingAfterClose = false;
          }
        } else {
          this.stripLeadingAfterClose = true;
        }
        this.carry = this.carry.slice(startPos + 7);
        this.inside = true;
        continue;
      }
      const tailKeep = Math.max(suffixOverlap(normalized, "<think>"), suffixOverlap(normalized, "</think>"));
      const readyLen = this.carry.length - tailKeep;
      if (readyLen > 0) {
        const segment = this.carry.slice(0, readyLen);
        if (!this.sawOutput && segment.trim() === "") break;
        emitted.push(segment);
        this.sawOutput = true;
        this.stripLeadingAfterClose = false;
        this.carry = this.carry.slice(readyLen);
      }
      break;
    }
    return emitted.join("");
  }

  finish(): string {
    const raw = this.inside ? "" : this.carry;
    const rest = this.stripLeadingAfterClose && !this.sawOutput ? raw.trimStart() : raw;
    this.carry = "";
    if (rest.length > 0) {
      this.sawOutput = true;
      this.stripLeadingAfterClose = false;
    }
    return rest;
  }
}

class ClauseSplitter {
  private buffer = "";
  private emittedChars = 0;
  private hasFlushedFirst = false;

  push(delta: string): ReadonlyArray<string> {
    if (delta.length === 0 || this.emittedChars >= LIMITS.maxTtsChars) return [];
    this.buffer += delta;
    const clauses: string[] = [];
    for (;;) {
      this.buffer = this.buffer.trimStart();
      if (this.buffer.length === 0) break;
      const cut = this.nextSplitIndex();
      if (cut < 0) break;
      const piece = this.takePiece(cut);
      if (piece.length > 0) {
        this.hasFlushedFirst = true;
        clauses.push(piece);
      }
      if (this.emittedChars >= LIMITS.maxTtsChars) {
        this.buffer = "";
        break;
      }
    }
    return clauses;
  }

  flush(): string {
    const trimmed = this.buffer.replace(/\s+/g, " ").trim();
    this.buffer = "";
    if (trimmed.length === 0 || this.emittedChars >= LIMITS.maxTtsChars) return "";
    const piece = trimmed.slice(0, LIMITS.maxTtsChars - this.emittedChars);
    this.emittedChars += piece.length;
    return piece;
  }

  private takePiece(endIndex: number): string {
    const raw = this.buffer.slice(0, endIndex).replace(/\s+/g, " ").trim();
    this.buffer = this.buffer.slice(endIndex).trimStart();
    if (raw.length === 0) return "";
    const piece = raw.slice(0, LIMITS.maxTtsChars - this.emittedChars);
    this.emittedChars += piece.length;
    return piece;
  }

  private nextSplitIndex(): number {
    const masked = maskNonBoundaryPunctuation(this.buffer);
    const sentence = /[.!?]\s/.exec(masked);
    if (sentence !== null && sentence.index > 0) return sentence.index + 1;
    if (!this.hasFlushedFirst && masked.length >= 8 && /(?:[!?]|(?<!\d|\.)\.)$/.test(masked)) {
      return masked.length;
    }
    if (this.buffer.length >= LIMITS.maxClauseChars) {
      const window = this.buffer.slice(0, LIMITS.maxClauseChars + 1);
      const lastWhitespace = Math.max(window.lastIndexOf(" "), window.lastIndexOf("\n"), window.lastIndexOf("\t"));
      return lastWhitespace > 0 ? lastWhitespace + 1 : LIMITS.maxClauseChars;
    }
    return -1;
  }
}

function combineWithTimeout(signal: AbortSignal, timeoutMs: number): AbortSignal {
  return AbortSignal.any([signal, AbortSignal.timeout(timeoutMs)]);
}

function validateLoopbackOrigin(header: string | undefined): string | undefined {
  if (header === undefined) return undefined;
  if (!LOOPBACK_ORIGIN.test(header)) throw new GatewayRefusal(403, "forbidden_origin");
  return header;
}

function decodeSchema<S extends Schema.ConstraintDecoder<unknown, never>>(schema: S, value: unknown): S["Type"] {
  const parsed = Schema.decodeUnknownOption(schema)(value);
  if (Option.isNone(parsed)) throw new GatewayRefusal(400, "invalid_payload");
  return parsed.value;
}

function bearerTokenOf(header: string | undefined): string | undefined {
  return /^Bearer\s+(\S{1,4096})$/i.exec(header ?? "")?.[1];
}

function sha256Hex(value: string): string {
  return createHash("sha256").update(value).digest("hex");
}

function validateSampleRate(raw: number | undefined): number {
  if (raw === undefined) return LIMITS.defaultSampleRate;
  if (!LIMITS.allowedSampleRates.includes(raw)) throw new GatewayRefusal(400, "invalid_sample_rate");
  return raw;
}

function validateVoiceId(raw: string | undefined, speech: AlphaVoiceGatewaySpeech | undefined): string {
  if (raw === undefined) return speech?.defaultVoiceId ?? "alpha-voice";
  if (!/^[A-Za-z0-9_-]{1,64}$/.test(raw)) throw new GatewayRefusal(400, "invalid_voice_id");
  if (speech && speech.voiceIds.length > 0 && !speech.voiceIds.includes(raw)) throw new GatewayRefusal(400, "invalid_voice_id");
  return raw;
}

function clampMaxTokens(raw: number | undefined): number {
  if (raw === undefined || !Number.isFinite(raw)) return LIMITS.defaultMaxTokens;
  return Math.max(1, Math.min(LIMITS.maxTokens, Math.floor(raw)));
}

function validateMessages(messages: ReadonlyArray<ChatMessage> | undefined): ReadonlyArray<ChatMessage> {
  if (messages === undefined) return [];
  if (messages.length > LIMITS.maxMessages) throw new GatewayRefusal(400, "too_many_messages");
  if (Buffer.byteLength(JSON.stringify(messages), "utf8") > LIMITS.maxMessagesBytes) {
    throw new GatewayRefusal(413, "messages_too_large");
  }
  return messages;
}

function decodeBoundedBase64(raw: string, maxBytes: number): Uint8Array<ArrayBuffer> {
  const trimmed = raw.trim();
  if (trimmed.length === 0 || trimmed.length % 4 !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(trimmed)) {
    throw new GatewayRefusal(400, "invalid_audio_base64");
  }
  const padding = trimmed.endsWith("==") ? 2 : trimmed.endsWith("=") ? 1 : 0;
  const decodedLength = (trimmed.length / 4) * 3 - padding;
  if (decodedLength > maxBytes) throw new GatewayRefusal(413, "audio_too_large");
  if (decodedLength === 0 || decodedLength % 2 !== 0) throw new GatewayRefusal(400, "invalid_pcm16");
  const buf = Buffer.from(trimmed, "base64");
  const copy = new Uint8Array(buf.byteLength);
  copy.set(buf);
  return copy;
}

function wrapPcm16Wav(pcm: Uint8Array, sampleRate: number): Uint8Array<ArrayBuffer> {
  const wav = new Uint8Array(44 + pcm.byteLength);
  const view = new DataView(wav.buffer);
  wav.set(encoder.encode("RIFF"), 0);
  view.setUint32(4, 36 + pcm.byteLength, true);
  wav.set(encoder.encode("WAVEfmt "), 8);
  view.setUint32(16, 16, true);
  view.setUint16(20, 1, true);
  view.setUint16(22, 1, true);
  view.setUint32(24, sampleRate, true);
  view.setUint32(28, sampleRate * 2, true);
  view.setUint16(32, 2, true);
  view.setUint16(34, 16, true);
  wav.set(encoder.encode("data"), 36);
  view.setUint32(40, pcm.byteLength, true);
  wav.set(pcm, 44);
  return wav;
}

function packBinaryAudioFrame(turnIdBytes: Uint8Array, pcm: Uint8Array): Uint8Array {
  const idLen = Math.min(64, turnIdBytes.byteLength);
  const frame = new Uint8Array(2 + idLen + pcm.byteLength);
  frame[0] = VOICE_BINARY_AUDIO_TAG;
  frame[1] = idLen;
  frame.set(turnIdBytes.subarray(0, idLen), 2);
  frame.set(pcm, 2 + idLen);
  return frame;
}

function buildConversationMessages(messages: ReadonlyArray<ChatMessage>, transcript: string): ReadonlyArray<ChatMessage> {
  const clean = transcript.trim();
  if (clean.length === 0) return messages;
  const last = messages[messages.length - 1];
  if (last?.role === "user" && last.content.trim() === clean) return messages;
  return [...messages, { role: "user", content: clean }];
}

function lastNonSystemIsUserMessage(messages: ReadonlyArray<ChatMessage>): boolean {
  for (let idx = messages.length - 1; idx >= 0; idx -= 1) {
    const entry = messages[idx];
    if (entry.role === "system") continue;
    return entry.role === "user" && entry.content.trim().length > 0;
  }
  return false;
}

async function readIncomingBounded(req: IncomingMessage, maxBytes: number): Promise<Buffer> {
  const declared = Number(req.headers["content-length"]);
  if (Number.isFinite(declared) && declared > maxBytes) throw new GatewayRefusal(413, "payload_too_large");
  const chunks: Buffer[] = [];
  let total = 0;
  for await (const chunk of req) {
    const buf = Buffer.isBuffer(chunk) ? chunk : Buffer.from(chunk as Uint8Array);
    total += buf.byteLength;
    if (total > maxBytes) throw new GatewayRefusal(413, "payload_too_large");
    chunks.push(buf);
  }
  return Buffer.concat(chunks);
}

function openNodeWebSocket(url: string, headers: Record<string, string>, signal?: AbortSignal): Promise<OutboundSocket> {
  if (signal?.aborted) return Promise.reject(new GatewayRefusal(499, "aborted"));
  const WsCtor = globalThis.WebSocket as unknown as new (u: string, opts?: { headers?: Record<string, string> }) => OutboundSocket;
  return new Promise<OutboundSocket>((resolve, reject) => {
    const socket = new WsCtor(url, { headers });
    let done = false;
    const release = () => {
      signal?.removeEventListener("abort", handleAbort);
      socket.removeEventListener("open", handleOpen);
      socket.removeEventListener("error", handleError);
      socket.removeEventListener("close", handleClose);
    };
    const handleAbort = () => {
      if (done) return;
      done = true;
      release();
      try {
        socket.close(1000, "aborted");
      } catch {
        void 0;
      }
      reject(new GatewayRefusal(499, "aborted"));
    };
    const handleOpen = () => {
      if (done) return;
      done = true;
      release();
      resolve(socket);
    };
    const handleError = () => {
      if (done) return;
      done = true;
      release();
      reject(new GatewayRefusal(502, "upstream_ws_failed"));
    };
    const handleClose = () => {
      if (done) return;
      done = true;
      release();
      reject(new GatewayRefusal(502, "upstream_ws_closed"));
    };
    signal?.addEventListener("abort", handleAbort, { once: true });
    socket.addEventListener("open", handleOpen);
    socket.addEventListener("error", handleError);
    socket.addEventListener("close", handleClose);
  });
}

function extractSseDelta(line: string): string | undefined {
  if (!line.startsWith("data:")) return undefined;
  const payload = line.slice(5).trim();
  if (payload === "" || payload === "[DONE]") return undefined;
  try {
    const parsed = JSON.parse(payload) as { choices?: ReadonlyArray<{ delta?: { content?: unknown } }> };
    const content = parsed.choices?.[0]?.delta?.content;
    return typeof content === "string" && content.length > 0 ? content : undefined;
  } catch {
    return undefined;
  }
}

async function readChatSse(response: Response, onDelta: (delta: string) => void, signal: AbortSignal): Promise<void> {
  const reader = response.body?.getReader();
  if (!reader) return;
  const streamDecoder = new TextDecoder();
  let pending = "";
  try {
    for (;;) {
      if (signal.aborted) {
        await reader.cancel();
        return;
      }
      const chunk = await reader.read();
      if (chunk.done) break;
      pending += streamDecoder.decode(chunk.value, { stream: true });
      let newline = pending.indexOf("\n");
      while (newline >= 0) {
        const delta = extractSseDelta(pending.slice(0, newline).trim());
        pending = pending.slice(newline + 1);
        newline = pending.indexOf("\n");
        if (delta !== undefined) onDelta(delta);
      }
    }
    pending += streamDecoder.decode();
    if (!signal.aborted && pending.trim().length > 0) {
      const trailing = extractSseDelta(pending.trim());
      if (trailing !== undefined) onDelta(trailing);
    }
  } finally {
    reader.releaseLock();
  }
}

async function runCartesiaStt(
  pcm: Uint8Array,
  sampleRate: number,
  speech: AlphaVoiceGatewaySpeech,
  signal: AbortSignal,
): Promise<string> {
  const form = new FormData();
  form.append("file", new Blob([wrapPcm16Wav(pcm, sampleRate)], { type: "audio/wav" }), "audio.wav");
  form.append("model", CARTESIA_VERSIONS.batchSttModel);
  form.append("language", speech.sttLanguage);
  const response = await fetch(`${speech.baseUrl.replace(/\/+$/, "")}/stt`, {
    method: "POST",
    headers: { "X-API-Key": speech.apiKey, "Cartesia-Version": CARTESIA_VERSIONS.rest },
    body: form,
    redirect: "manual",
    signal: combineWithTimeout(signal, LIMITS.sttHttpTimeoutMs),
  });
  if (!response.ok) {
    void response.body?.cancel().catch(() => undefined);
    throw new GatewayRefusal(502, "stt_failed");
  }
  const raw = (await response.json()) as { text?: unknown };
  return typeof raw.text === "string" ? raw.text.trim() : "";
}

async function runHttpTtsFallback(
  speech: AlphaVoiceGatewaySpeech,
  voiceId: string,
  sampleRate: number,
  transcript: string,
  signal: AbortSignal,
  onChunkBase64: (base64: string) => void,
): Promise<void> {
  if (transcript.trim().length === 0 || signal.aborted) return;
  let response: Response;
  try {
    response = await fetch(`${speech.baseUrl.replace(/\/+$/, "")}/tts/bytes`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-API-Key": speech.apiKey,
        "Cartesia-Version": CARTESIA_VERSIONS.rest,
      },
      body: JSON.stringify({
        model_id: speech.ttsModelId,
        transcript,
        voice: { mode: "id", id: voiceId },
        output_format: { container: "raw", encoding: "pcm_s16le", sample_rate: sampleRate },
      }),
      redirect: "manual",
      signal: combineWithTimeout(signal, LIMITS.ttsTimeoutMs),
    });
  } catch {
    return;
  }
  if (!response.ok) {
    void response.body?.cancel().catch(() => undefined);
    return;
  }
  const reader = response.body?.getReader();
  if (!reader) return;
  let halfSample = Buffer.alloc(0);
  try {
    for (;;) {
      if (signal.aborted) {
        await reader.cancel();
        return;
      }
      const chunk = await reader.read();
      if (chunk.done) break;
      const pcm = Buffer.concat([halfSample, chunk.value]);
      const wholeBytes = pcm.byteLength - (pcm.byteLength % 2);
      halfSample = pcm.subarray(wholeBytes);
      if (wholeBytes > 0) onChunkBase64(pcm.subarray(0, wholeBytes).toString("base64"));
    }
  } catch {
    return;
  } finally {
    reader.releaseLock();
  }
}

function gatewayLanguageCode(sttLanguage: string): string {
  const tag = sttLanguage.trim().split(/[-_]/)[0]?.toLowerCase() ?? "";
  return /^[a-z]{2,3}$/.test(tag) ? tag : "en";
}

function gatewayTtsWsUrl(speech: AlphaVoiceGatewaySpeech): string {
  return `${speech.realtimeUrl.replace(/\/+$/, "")}/tts/websocket?cartesia_version=${CARTESIA_VERSIONS.ttsWs}`;
}

function gatewayTtsWsHeaders(speech: AlphaVoiceGatewaySpeech): Record<string, string> {
  return { "X-API-Key": speech.apiKey, "Cartesia-Version": CARTESIA_VERSIONS.ttsWs };
}

interface TtsSession {
  preconnect(): void;
  sendClause(clause: string, isFinal: boolean): Promise<void>;
  cancel(): void;
  finish(): Promise<void>;
  close(): void;
}

interface SharedGatewayTts {
  readonly promise: Promise<OutboundSocket | undefined>;
  readonly onBroken?: (socket: OutboundSocket) => void;
  readonly onActivity?: () => void;
}

function createCartesiaTtsSession(
  speech: AlphaVoiceGatewaySpeech,
  contextId: string,
  voiceId: string,
  sampleRate: number,
  signal: AbortSignal,
  onChunkBase64: (base64: string) => void,
  sharedSocket?: SharedGatewayTts,
  preconnectedOwned?: Promise<OutboundSocket | undefined>,
): TtsSession {
  let socket: OutboundSocket | undefined;
  let ownedSocket = false;
  let attachedSocket: OutboundSocket | undefined;
  let socketPromise: Promise<OutboundSocket | undefined> | undefined;
  let sessionClosed = false;
  let fallbackMode = false;
  let gotAudio = false;
  let doneCleanly = false;
  const queuedClauses: string[] = [];
  let fallbackChain: Promise<void> = Promise.resolve();
  let doneResolve: (() => void) | undefined;
  const donePromise = new Promise<void>((resolve) => {
    doneResolve = resolve;
  });
  let resolved = false;
  const settleDone = () => {
    if (!resolved) {
      resolved = true;
      doneResolve?.();
    }
  };

  const queueHttpFallback = (spokenText: string) => {
    const clean = spokenText.replace(/\s+/g, " ").trim();
    if (clean.length === 0 || signal.aborted || sessionClosed) return;
    fallbackMode = true;
    fallbackChain = fallbackChain
      .then(() => runHttpTtsFallback(speech, voiceId, sampleRate, clean, signal, onChunkBase64))
      .catch(() => undefined);
  };

  const onSocketFailed = (ws: OutboundSocket | undefined) => {
    if (doneCleanly || signal.aborted || sessionClosed) {
      settleDone();
      return;
    }
    detach();
    if (ws && !ownedSocket) sharedSocket?.onBroken?.(ws);
    if (!gotAudio && queuedClauses.length > 0 && !fallbackMode) {
      queueHttpFallback(queuedClauses.join(" "));
    }
    fallbackMode = true;
    settleDone();
  };

  const onClosedOrError = () => onSocketFailed(socket);

  const onMessage = (event: { readonly data: unknown }) => {
    if (typeof event.data !== "string" || fallbackMode || signal.aborted || sessionClosed) return;
    try {
      const msg = JSON.parse(event.data) as { type?: unknown; context_id?: unknown; data?: unknown };
      if (msg.context_id !== undefined && msg.context_id !== contextId) return;
      if (msg.type === "chunk" && typeof msg.data === "string" && msg.data.length > 0) {
        gotAudio = true;
        sharedSocket?.onActivity?.();
        onChunkBase64(msg.data);
      }
      if (msg.type === "done") {
        doneCleanly = true;
        sharedSocket?.onActivity?.();
        settleDone();
        return;
      }
      if (msg.type === "error") onSocketFailed(socket);
    } catch {
      return;
    }
  };

  const detach = () => {
    if (!attachedSocket) return;
    attachedSocket.removeEventListener("message", onMessage);
    attachedSocket.removeEventListener("close", onClosedOrError);
    attachedSocket.removeEventListener("error", onClosedOrError);
    attachedSocket = undefined;
  };

  const attach = (ws: OutboundSocket) => {
    if (attachedSocket === ws) return;
    detach();
    attachedSocket = ws;
    ws.addEventListener("message", onMessage);
    ws.addEventListener("close", onClosedOrError);
    ws.addEventListener("error", onClosedOrError);
  };

  const bindOpened = (opened: OutboundSocket | undefined, isOwned: boolean): OutboundSocket | undefined => {
    if (!opened) {
      fallbackMode = true;
      settleDone();
      return undefined;
    }
    if (sessionClosed || signal.aborted) {
      if (isOwned && opened.readyState <= 1) {
        try {
          opened.close(1000, "aborted");
        } catch {
          void 0;
        }
      }
      return undefined;
    }
    socket = opened;
    ownedSocket = isOwned;
    attach(opened);
    return opened;
  };

  const ensureSocket = (): Promise<OutboundSocket | undefined> => {
    if (fallbackMode || signal.aborted || sessionClosed) return Promise.resolve(undefined);
    if (socket && socket.readyState === 1) return Promise.resolve(socket);
    if (!socketPromise) {
      if (sharedSocket) {
        socketPromise = sharedSocket.promise.then((opened) => bindOpened(opened, false)).catch(() => {
          fallbackMode = true;
          settleDone();
          return undefined;
        });
      } else if (preconnectedOwned) {
        socketPromise = preconnectedOwned.then((opened) => bindOpened(opened, true)).catch(() => {
          fallbackMode = true;
          settleDone();
          return undefined;
        });
      } else {
        socketPromise = openNodeWebSocket(
          gatewayTtsWsUrl(speech),
          gatewayTtsWsHeaders(speech),
          combineWithTimeout(signal, LIMITS.ttsTimeoutMs),
        ).then((opened) => bindOpened(opened, true)).catch(() => {
          fallbackMode = true;
          settleDone();
          return undefined;
        });
      }
    }
    return socketPromise;
  };

  const language = gatewayLanguageCode(speech.sttLanguage);

  return {
    preconnect(): void {
      void ensureSocket();
    },
    async sendClause(clause: string, isFinal: boolean): Promise<void> {
      if (signal.aborted || sessionClosed) return;
      const ws = await ensureSocket();
      if (ws && ws.readyState === 1 && !fallbackMode && !signal.aborted && !sessionClosed) {
        const clean = clause.replace(/\s+/g, " ").trim();
        const spoken = clean.length === 0 ? "" : isFinal ? clean : `${clean} `;
        try {
          if (clean.length > 0) queuedClauses.push(clean);
          sharedSocket?.onActivity?.();
          ws.send(JSON.stringify({
            model_id: speech.ttsModelId,
            transcript: spoken,
            voice: { mode: "id", id: voiceId },
            language,
            context_id: contextId,
            output_format: { container: "raw", encoding: "pcm_s16le", sample_rate: sampleRate },
            continue: !isFinal,
          }));
          return;
        } catch {
          onSocketFailed(ws);
          return;
        }
      }
      queueHttpFallback(clause);
    },
    cancel(): void {
      if (socket && socket.readyState === 1) {
        try {
          socket.send(JSON.stringify({ context_id: contextId, cancel: true }));
        } catch {
          if (!ownedSocket) sharedSocket?.onBroken?.(socket);
          settleDone();
        }
      }
      settleDone();
    },
    async finish(): Promise<void> {
      if (fallbackMode) {
        await fallbackChain;
        return;
      }
      if (!socket && !socketPromise) return;
      const deadline = combineWithTimeout(signal, LIMITS.ttsTimeoutMs);
      const onDeadline = () => settleDone();
      deadline.addEventListener("abort", onDeadline, { once: true });
      try {
        await donePromise;
      } finally {
        deadline.removeEventListener("abort", onDeadline);
      }
      if (fallbackMode) await fallbackChain;
    },
    close(): void {
      sessionClosed = true;
      settleDone();
      detach();
      if (socket && ownedSocket && socket.readyState <= 1) {
        try {
          socket.close(1000, "done");
        } catch {
          return;
        }
      }
    },
  };
}

interface GatewayPipelineInput {
  readonly options: AlphaVoiceGatewayOptions;
  readonly ttsContextId: string;
  readonly transcript: string;
  readonly messages: ReadonlyArray<ChatMessage>;
  readonly voiceId: string;
  readonly sampleRate: number;
  readonly ttsEnabled: boolean;
  readonly maxTokens: number;
  readonly signal: AbortSignal;
  readonly startedAt: number;
  readonly sharedTtsSocket?: SharedGatewayTts;
  readonly preconnectedTtsSocket?: Promise<OutboundSocket | undefined>;
  readonly onLlmDelta: (delta: string) => void;
  readonly onAudioBase64: (base64: string, seq: number) => void;
  readonly driveVisible?: (onVisible: (delta: string) => void) => Promise<number | undefined>;
}

interface GatewayPipelineResult {
  readonly text: string;
  readonly audioChunks: number;
  readonly llmFirstTokenMs: number;
  readonly ttsFirstAudioMs: number;
  readonly totalMs: number;
}

function buildDonePayload(
  type: "done" | "turn_done",
  turnId: string,
  transcript: string,
  sttMs: number,
  result: GatewayPipelineResult,
): Record<string, unknown> {
  return {
    t: type,
    turnId,
    transcript,
    text: result.text,
    audioChunks: result.audioChunks,
    timing: {
      sttMs,
      llmFirstTokenMs: result.llmFirstTokenMs,
      ttsFirstAudioMs: result.ttsFirstAudioMs,
      totalMs: result.totalMs,
    },
  };
}

async function streamGatewayModel(
  options: AlphaVoiceGatewayOptions,
  messages: ReadonlyArray<ChatMessage>,
  transcript: string,
  maxTokens: number,
  signal: AbortSignal,
  onVisible: (text: string) => void,
): Promise<void> {
  const llmSignal = combineWithTimeout(signal, LIMITS.llmTimeoutMs);
  const filter = new ReasoningTagFilter();
  const response = await fetch(`${options.inferenceBaseUrl.replace(/\/+$/, "")}/chat/completions`, {
    method: "POST",
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${options.inferenceApiKey}`,
    },
    body: JSON.stringify({
      model: options.model,
      messages: buildConversationMessages(messages, transcript),
      stream: true,
      max_tokens: maxTokens,
      reasoning_effort: "none",
    }),
    redirect: "manual",
    signal: llmSignal,
  });
  if (!response.ok) {
    void response.body?.cancel().catch(() => undefined);
    throw new GatewayRefusal(502, "llm_failed");
  }
  await readChatSse(response, (delta) => {
    if (signal.aborted) return;
    const text = filter.accept(delta);
    if (text.length > 0) onVisible(text);
  }, llmSignal);
  if (!signal.aborted) {
    const rest = filter.finish();
    if (rest.length > 0) onVisible(rest);
  }
}

async function runLlmAndTts(input: GatewayPipelineInput): Promise<GatewayPipelineResult> {
  const splitter = new ClauseSplitter();
  let fullText = "";
  let audioSeq = 0;
  let llmFirstTokenMs = -1;
  let ttsFirstAudioMs = -1;
  let sentAnyTts = false;
  let ttsWork: Promise<void> = Promise.resolve();

  const tts = input.ttsEnabled && input.options.speech
    ? createCartesiaTtsSession(
      input.options.speech,
      input.ttsContextId,
      input.voiceId,
      input.sampleRate,
      input.signal,
      (base64) => {
        if (input.signal.aborted) return;
        if (ttsFirstAudioMs < 0) ttsFirstAudioMs = Math.max(0, Date.now() - input.startedAt);
        input.onAudioBase64(base64, audioSeq++);
      },
      input.sharedTtsSocket,
      input.preconnectedTtsSocket,
    )
    : undefined;

  tts?.preconnect();

  const publishVisible = (visible: string) => {
    if (visible.length === 0 || input.signal.aborted) return;
    if (llmFirstTokenMs < 0) llmFirstTokenMs = Math.max(0, Date.now() - input.startedAt);
    fullText += visible;
    input.onLlmDelta(visible);
    if (!tts) return;
    for (const clause of splitter.push(visible)) {
      sentAnyTts = true;
      ttsWork = ttsWork.then(() => tts.sendClause(clause, false)).catch(() => undefined);
    }
  };

  const onAbort = () => tts?.cancel();
  input.signal.addEventListener("abort", onAbort, { once: true });
  try {
    if (input.driveVisible) {
      const preFirstMs = await input.driveVisible(publishVisible);
      if (preFirstMs !== undefined && preFirstMs >= 0) llmFirstTokenMs = preFirstMs;
    } else {
      await streamGatewayModel(
        input.options,
        input.messages,
        input.transcript,
        input.maxTokens,
        input.signal,
        publishVisible,
      );
    }

    if (tts && !input.signal.aborted) {
      const tail = splitter.flush();
      if (tail.length > 0 || sentAnyTts) {
        sentAnyTts = true;
        ttsWork = ttsWork.then(() => tts.sendClause(tail, true)).catch(() => undefined);
      }
      await ttsWork;
      if (sentAnyTts && !input.signal.aborted) await tts.finish();
    }
  } finally {
    input.signal.removeEventListener("abort", onAbort);
    await ttsWork.catch(() => undefined);
    tts?.close();
  }

  return {
    text: fullText,
    audioChunks: audioSeq,
    llmFirstTokenMs: llmFirstTokenMs < 0 ? 0 : llmFirstTokenMs,
    ttsFirstAudioMs: ttsFirstAudioMs < 0 ? 0 : ttsFirstAudioMs,
    totalMs: Math.max(0, Date.now() - input.startedAt),
  };
}

function writeJsonError(res: ServerResponse, status: number, code: string, origin: string | undefined, retryAfter = 0): void {
  if (res.headersSent || res.destroyed) return;
  const headers: Record<string, string> = {
    "Content-Type": "application/json",
    "Cache-Control": "no-store",
    "Referrer-Policy": "no-referrer",
    "X-Content-Type-Options": "nosniff",
    Vary: "Origin",
    ...(origin ? { "Access-Control-Allow-Origin": origin } : {}),
    ...(retryAfter > 0 ? { "Retry-After": String(retryAfter) } : {}),
  };
  res.writeHead(status, headers).end(JSON.stringify({ ok: false, error: code }));
}

function writeUpgradeError(socket: Duplex, status: number, code: string): void {
  if (socket.destroyed) return;
  const body = JSON.stringify({ ok: false, error: code });
  const reason = http.STATUS_CODES[status] ?? "Error";
  socket.write([
    `HTTP/1.1 ${status} ${reason}`,
    "Connection: close",
    "Cache-Control: no-store",
    "Content-Type: application/json",
    `Content-Length: ${Buffer.byteLength(body)}`,
    "",
    body,
  ].join("\r\n"));
  socket.end();
  socket.destroy();
}

function forwardHttpToUpstream(req: IncomingMessage, res: ServerResponse, upstream: URL): void {
  const forwarded = http.request(
    upstream,
    { method: req.method, path: req.url, headers: { ...req.headers, host: upstream.host } },
    (answer) => {
      res.writeHead(answer.statusCode ?? 502, answer.headers);
      pipeline(answer, res, () => undefined);
    },
  );
  forwarded.on("error", () => {
    if (res.destroyed) return;
    if (res.headersSent) res.destroy();
    else res.writeHead(502).end();
  });
  res.on("close", () => forwarded.destroy());
  req.pipe(forwarded);
}

/** Tunnel an HTTP Upgrade (WebSocket) request to an upstream plain-HTTP origin. */
export function tunnelUpgradeToUpstream(req: IncomingMessage, clientSocket: Duplex, head: Buffer, upstream: URL): void {
  const port = Number(upstream.port) || 80;
  const upstreamSocket: Socket = net.connect(port, upstream.hostname, () => {
    const lines = [`${req.method ?? "GET"} ${req.url ?? "/"} HTTP/1.1`];
    for (let index = 0; index < req.rawHeaders.length; index += 2) {
      const name = req.rawHeaders[index] ?? "";
      const value = req.rawHeaders[index + 1] ?? "";
      lines.push(name.toLowerCase() === "host" ? `Host: ${upstream.host}` : `${name}: ${value}`);
    }
    upstreamSocket.write(`${lines.join("\r\n")}\r\n\r\n`);
    if (head.byteLength > 0) upstreamSocket.write(head);
    upstreamSocket.pipe(clientSocket);
    clientSocket.pipe(upstreamSocket);
  });
  const teardown = () => {
    if (!upstreamSocket.destroyed) upstreamSocket.destroy();
    if (!clientSocket.destroyed) clientSocket.destroy();
  };
  upstreamSocket.on("error", teardown);
  clientSocket.on("error", teardown);
  upstreamSocket.on("end", teardown);
  clientSocket.on("end", teardown);
  upstreamSocket.on("close", teardown);
  clientSocket.on("close", teardown);
}

interface GatewayAuthEntry {
  readonly principal: VerifiedPrincipal;
  readonly softUntil: number;
  readonly hardUntil: number;
}

interface GatewayState {
  readonly options: AlphaVoiceGatewayOptions;
  readonly ownersByToken: ReadonlyMap<string, VerifiedPrincipal>;
  readonly authCache: Map<string, GatewayAuthEntry>;
  readonly authPending: Map<string, Promise<VerifiedPrincipal>>;
  readonly authRefreshing: Map<string, Promise<void>>;
  readonly activeTurns: Map<string, number>;
  readonly activeSocketCounts: Map<string, number>;
  readonly activeSockets: Set<EmulatorWebSocket>;
}

async function fetchGatewayPrincipal(upstreamOrigin: string, token: string): Promise<VerifiedPrincipal> {
  const answer = await fetch(`${upstreamOrigin}/api/v1/user`, {
    method: "GET",
    headers: { Authorization: `Bearer ${token}` },
    redirect: "manual",
  });
  if (!answer.ok) {
    void answer.body?.cancel().catch(() => undefined);
    if (answer.status >= 500) throw new GatewayRefusal(503, "auth_unavailable", 5);
    throw new GatewayRefusal(401, "invalid_credentials");
  }
  const raw = (await answer.json().catch(() => undefined)) as { data?: { id?: unknown; organization_id?: unknown } } | undefined;
  const userId = typeof raw?.data?.id === "string" ? raw.data.id : "";
  if (!userId) throw new GatewayRefusal(401, "invalid_credentials");
  return {
    userId,
    organizationId: typeof raw?.data?.organization_id === "string" ? raw.data.organization_id : "",
  };
}

function storeGatewayAuth(state: GatewayState, keyHash: string, principal: VerifiedPrincipal, now: number): void {
  state.authCache.delete(keyHash);
  if (state.authCache.size >= LIMITS.authCacheMaxEntries) {
    const oldest = state.authCache.keys().next().value;
    if (oldest !== undefined) state.authCache.delete(oldest);
  }
  state.authCache.set(keyHash, {
    principal,
    softUntil: now + LIMITS.authCacheSoftTtlMs,
    hardUntil: now + LIMITS.authCacheHardTtlMs,
  });
}

function backgroundRefreshGatewayAuth(state: GatewayState, keyHash: string, token: string): void {
  if (state.authRefreshing.has(keyHash)) return;
  const job = fetchGatewayPrincipal(state.options.upstream.origin, token)
    .then((principal) => storeGatewayAuth(state, keyHash, principal, Date.now()))
    .catch((err) => {
      if (err instanceof GatewayRefusal && (err.status === 401 || err.status === 403)) {
        state.authCache.delete(keyHash);
      }
    })
    .finally(() => {
      if (state.authRefreshing.get(keyHash) === job) state.authRefreshing.delete(keyHash);
    });
  state.authRefreshing.set(keyHash, job);
}

async function verifyGatewayBearer(
  state: GatewayState,
  token: string | undefined,
): Promise<{ readonly keyHash: string; readonly principal: VerifiedPrincipal }> {
  if (!token) throw new GatewayRefusal(401, "authentication_required");
  const keyHash = sha256Hex(`${state.options.upstream.origin}:${token}`);
  const seeded = state.ownersByToken.get(token);
  if (seeded) return { keyHash, principal: seeded };
  const now = Date.now();
  const cached = state.authCache.get(keyHash);
  if (cached && cached.hardUntil > now) {
    state.authCache.delete(keyHash);
    state.authCache.set(keyHash, cached);
    if (cached.softUntil <= now) backgroundRefreshGatewayAuth(state, keyHash, token);
    return { keyHash, principal: cached.principal };
  }
  if (cached) state.authCache.delete(keyHash);
  let pending = state.authPending.get(keyHash);
  if (!pending) {
    pending = fetchGatewayPrincipal(state.options.upstream.origin, token).finally(() => {
      if (state.authPending.get(keyHash) === pending) state.authPending.delete(keyHash);
    });
    state.authPending.set(keyHash, pending);
  }
  const principal = await pending;
  storeGatewayAuth(state, keyHash, principal, Date.now());
  return { keyHash, principal };
}

function acquireCounterSlot(
  counts: Map<string, number>,
  keyHash: string,
  limit: number,
  code: string,
): () => void {
  const current = counts.get(keyHash) ?? 0;
  if (current >= limit) throw new GatewayRefusal(429, code, 1);
  counts.set(keyHash, current + 1);
  let released = false;
  return () => {
    if (released) return;
    released = true;
    const next = (counts.get(keyHash) ?? 1) - 1;
    if (next <= 0) counts.delete(keyHash);
    else counts.set(keyHash, next);
  };
}

function acquireGatewaySlot(state: GatewayState, keyHash: string): () => void {
  return acquireCounterSlot(state.activeTurns, keyHash, LIMITS.maxConcurrentPerKey, "too_many_concurrent_turns");
}

function acquireGatewaySocketSlot(state: GatewayState, keyHash: string): () => void {
  return acquireCounterSlot(state.activeSocketCounts, keyHash, LIMITS.maxConcurrentSocketsPerKey, "too_many_voice_connections");
}

async function decodeGatewayTurnRequest(
  rawBytes: Buffer,
  contentTypeHeader: string | undefined,
): Promise<{
  readonly body: typeof turnRequestSchema.Type;
  readonly audioPcm: Uint8Array<ArrayBuffer> | undefined;
  readonly multipartRate: number | undefined;
}> {
  const contentType = (contentTypeHeader ?? "").toLowerCase();
  if (contentType.startsWith("multipart/form-data")) {
    let form: FormData;
    try {
      const wrapped = new Response(new Uint8Array(rawBytes), { headers: { "content-type": contentTypeHeader ?? "" } });
      form = await wrapped.formData();
    } catch {
      throw new GatewayRefusal(400, "invalid_payload");
    }
    const metaField = form.get("meta");
    let rawMeta: unknown = {};
    if (typeof metaField === "string" && metaField.trim().length > 0) {
      try {
        rawMeta = JSON.parse(metaField) as unknown;
      } catch {
        throw new GatewayRefusal(400, "invalid_json");
      }
    } else if (metaField instanceof Blob) {
      try {
        rawMeta = JSON.parse(decoder.decode(new Uint8Array(await metaField.arrayBuffer()))) as unknown;
      } catch {
        throw new GatewayRefusal(400, "invalid_json");
      }
    }
    const body = decodeSchema(turnRequestSchema, rawMeta);
    let audioPcm: Uint8Array<ArrayBuffer> | undefined;
    const audioField = form.get("audio");
    if (audioField instanceof Blob) {
      if (audioField.size > LIMITS.maxAudioBytes) throw new GatewayRefusal(413, "audio_too_large");
      const pcm = new Uint8Array(await audioField.arrayBuffer());
      if (pcm.byteLength === 0 || pcm.byteLength % 2 !== 0) throw new GatewayRefusal(400, "invalid_pcm16");
      audioPcm = pcm;
    } else if (body.audio) {
      audioPcm = decodeBoundedBase64(body.audio.pcm16Base64, LIMITS.maxAudioBytes);
    }
    const rateField = form.get("sampleRate");
    const parsedRate = typeof rateField === "string" && rateField.trim().length > 0 ? Number(rateField) : undefined;
    return { body, audioPcm, multipartRate: parsedRate !== undefined && Number.isFinite(parsedRate) ? parsedRate : undefined };
  }
  let parsedJson: unknown;
  try {
    parsedJson = JSON.parse(decoder.decode(rawBytes)) as unknown;
  } catch {
    throw new GatewayRefusal(400, "invalid_json");
  }
  const body = decodeSchema(turnRequestSchema, parsedJson);
  const audioPcm = body.audio ? decodeBoundedBase64(body.audio.pcm16Base64, LIMITS.maxAudioBytes) : undefined;
  return { body, audioPcm, multipartRate: undefined };
}

async function handleGatewayTurnHttp(state: GatewayState, req: IncomingMessage, res: ServerResponse): Promise<void> {
  let origin: string | undefined;
  try {
    origin = validateLoopbackOrigin(typeof req.headers.origin === "string" ? req.headers.origin : undefined);
    if (req.method === "OPTIONS") {
      res.writeHead(204, {
        "Cache-Control": "no-store",
        "Referrer-Policy": "no-referrer",
        "X-Content-Type-Options": "nosniff",
        Vary: "Origin",
        ...(origin ? { "Access-Control-Allow-Origin": origin } : {}),
        "Access-Control-Allow-Methods": "POST, OPTIONS",
        "Access-Control-Allow-Headers": "Authorization, Content-Type",
        "Access-Control-Expose-Headers": "Retry-After",
      }).end();
      return;
    }
    if (req.method !== "POST") {
      res.writeHead(405, { Allow: "POST, OPTIONS", "Cache-Control": "no-store" }).end();
      return;
    }
    const auth = await verifyGatewayBearer(state, bearerTokenOf(req.headers.authorization));
    const rawBytes = await readIncomingBounded(req, LIMITS.maxBodyBytes);
    const { body, audioPcm, multipartRate } = await decodeGatewayTurnRequest(
      rawBytes,
      typeof req.headers["content-type"] === "string" ? req.headers["content-type"] : undefined,
    );
    const messages = validateMessages(body.messages);
    const audioSampleRate = validateSampleRate(multipartRate ?? body.audio?.sampleRate ?? body.sampleRate);
    const outputSampleRate = validateSampleRate(body.sampleRate);
    const voiceId = validateVoiceId(body.voiceId, state.options.speech);
    const maxTokens = clampMaxTokens(body.maxTokens);
    const ttsEnabled = body.tts !== false;
    const textInput = body.text?.trim() ?? "";
    if (!audioPcm && textInput.length === 0 && !lastNonSystemIsUserMessage(messages)) throw new GatewayRefusal(400, "empty_turn");
    if ((audioPcm || ttsEnabled) && !state.options.speech) throw new GatewayRefusal(503, "speech_unconfigured", 15);

    const turnId = body.turnId ?? randomUUID();
    const ttsContextId = randomUUID();
    const releaseSlot = acquireGatewaySlot(state, auth.keyHash);
    const controller = new AbortController();
    res.on("close", () => {
      if (!res.writableEnded) controller.abort();
    });

    res.writeHead(200, {
      "Content-Type": "application/x-ndjson",
      "Cache-Control": "no-store",
      "Referrer-Policy": "no-referrer",
      "X-Content-Type-Options": "nosniff",
      Vary: "Origin",
      ...(origin ? { "Access-Control-Allow-Origin": origin } : {}),
    });
    const emit = (event: Record<string, unknown>) => {
      if (!res.destroyed && !res.writableEnded) res.write(`${JSON.stringify(event)}\n`);
    };

    const startedAt = Date.now();
    let preconnectedTts: Promise<OutboundSocket | undefined> | undefined;
    let preconnectedHandedOff = false;
    try {
      let transcript = textInput;
      let sttMs = 0;
      if (audioPcm && state.options.speech) {
        if (ttsEnabled) {
          preconnectedTts = openNodeWebSocket(
            gatewayTtsWsUrl(state.options.speech),
            gatewayTtsWsHeaders(state.options.speech),
            combineWithTimeout(controller.signal, LIMITS.ttsTimeoutMs),
          ).catch(() => undefined);
        }
        const sttStart = Date.now();
        transcript = await runCartesiaStt(audioPcm, audioSampleRate, state.options.speech, controller.signal);
        sttMs = Math.max(0, Date.now() - sttStart);
        if (controller.signal.aborted) return;
        emit({ t: "transcript", turnId, text: transcript, ms: sttMs });
      }
      if (transcript.trim().length === 0 && (audioPcm !== undefined || !lastNonSystemIsUserMessage(messages))) {
        emit({
          t: "done",
          turnId,
          transcript: "",
          text: "",
          audioChunks: 0,
          timing: { sttMs, llmFirstTokenMs: 0, ttsFirstAudioMs: 0, totalMs: Math.max(0, Date.now() - startedAt) },
        });
        return;
      }
      preconnectedHandedOff = true;
      const result = await runLlmAndTts({
        options: state.options,
        ttsContextId,
        transcript,
        messages,
        voiceId,
        sampleRate: outputSampleRate,
        ttsEnabled,
        maxTokens,
        signal: controller.signal,
        startedAt,
        preconnectedTtsSocket: preconnectedTts,
        onLlmDelta: (delta) => emit({ t: "llm_delta", turnId, delta }),
        onAudioBase64: (pcm16Base64, seq) => emit({ t: "audio_chunk", turnId, seq, pcm16Base64, sampleRate: outputSampleRate }),
      });
      if (!controller.signal.aborted) {
        emit(buildDonePayload("done", turnId, transcript, sttMs, result));
      }
    } catch (error) {
      if (!controller.signal.aborted) {
        emit({ t: "error", turnId, code: error instanceof GatewayRefusal ? error.code : "turn_failed" });
      }
    } finally {
      if (preconnectedTts && !preconnectedHandedOff) {
        void preconnectedTts.then((ws) => {
          if (ws && ws.readyState <= 1) {
            try {
              ws.close(1000, "unused");
            } catch {
              void 0;
            }
          }
        });
      }
      releaseSlot();
      if (!res.destroyed && !res.writableEnded) res.end();
    }
  } catch (error) {
    if (error instanceof GatewayRefusal) writeJsonError(res, error.status, error.code, origin, error.retryAfter);
    else writeJsonError(res, 503, "voice_unavailable", origin, 5);
  }
}

interface ArmedGatewayTurn {
  readonly turnId: string;
  readonly messages: ReadonlyArray<ChatMessage>;
  readonly voiceId: string;
  readonly ttsEnabled: boolean;
  readonly maxTokens: number;
}

interface SpeculativeGatewayTurn {
  readonly turnId: string;
  readonly armed: ArmedGatewayTurn;
  readonly normalizedTranscript: string;
  readonly controller: AbortController;
  readonly ttsContextId: string;
  readonly releaseSlot: () => void;
  readonly startedAt: number;
  readonly bufferedDeltas: string[];
  promoted: boolean;
  llmFirstTokenMs: number;
  llmError: Error | undefined;
  donePromise: Promise<void>;
  onPromotedDelta: ((delta: string) => void) | undefined;
}

interface WsSession {
  readonly state: GatewayState;
  readonly sessionAbort: AbortController;
  readonly sttWaiters: WeakMap<OutboundSocket, (transcript: string) => void>;
  auth: { readonly keyHash: string; readonly principal: VerifiedPrincipal } | undefined;
  releaseSocketSlot: (() => void) | undefined;
  clearHelloDeadline: (() => void) | undefined;
  voiceId: string;
  sampleRate: number;
  inputSampleRate: number;
  ttsEnabled: boolean;
  sttSocket: OutboundSocket | undefined;
  sttOpening: Promise<OutboundSocket | undefined> | undefined;
  sttGen: number;
  sttBuffer: Buffer[];
  sttBufferBytes: number;
  sttStreamedBytes: number;
  sessionSttBytes: number;
  sttInterim: string;
  sttFinal: string;
  finalizeEpoch: number;
  ttsSocket: OutboundSocket | undefined;
  ttsOpening: Promise<OutboundSocket | undefined> | undefined;
  ttsLastTouchedAt: number;
  armed: ArmedGatewayTurn | undefined;
  lastAutoTurnId: string | undefined;
  speculative: SpeculativeGatewayTurn | undefined;
  activeTurn: {
    readonly turnId: string;
    readonly ttsContextId: string;
    readonly controller: AbortController;
    readonly releaseSlot: () => void;
  } | undefined;
  awaitingTurnResetTurnId: string | undefined;
  closed: boolean;
  clientWs: EmulatorWebSocket | undefined;
}

function canonicalTranscript(value: string): string {
  return value.trim().toLowerCase().replace(/[.,!?;:]+$/g, "").replace(/\s+/g, " ");
}

function closeOutboundSilently(ws: OutboundSocket | undefined, code: number, reason: string): void {
  if (!ws || ws.readyState > 1) return;
  try {
    ws.close(code, reason);
  } catch {
    return;
  }
}

function sendSessionJson(session: WsSession, payload: Record<string, unknown>): void {
  if (session.clientWs?.isOpen) session.clientWs.sendText(JSON.stringify(payload));
}

function abortSessionSpeculative(session: WsSession): void {
  const spec = session.speculative;
  if (!spec) return;
  session.speculative = undefined;
  spec.onPromotedDelta = undefined;
  spec.controller.abort();
  spec.releaseSlot();
}

function rotateSessionStt(session: WsSession, reason: string, reopen: boolean): void {
  session.sttGen += 1;
  session.sttOpening = undefined;
  const old = session.sttSocket;
  session.sttSocket = undefined;
  if (old) {
    const waiter = session.sttWaiters.get(old);
    session.sttWaiters.delete(old);
    waiter?.("");
    closeOutboundSilently(old, 1000, reason);
  }
  if (reopen && !session.closed && session.state.options.speech && session.sessionSttBytes < LIMITS.maxSessionSttBytes) {
    void ensureSessionStt(session);
  }
}

function clearSessionSttState(session: WsSession, rotateIfStreamed = false): void {
  const streamed = session.sttStreamedBytes > 0;
  session.finalizeEpoch += 1;
  session.sttBuffer = [];
  session.sttBufferBytes = 0;
  session.sttStreamedBytes = 0;
  session.sttInterim = "";
  session.sttFinal = "";
  if (rotateIfStreamed && streamed) {
    rotateSessionStt(session, "cancelled", true);
  } else if (session.sttSocket) {
    const waiter = session.sttWaiters.get(session.sttSocket);
    session.sttWaiters.delete(session.sttSocket);
    waiter?.("");
  }
}

function dropSessionTts(session: WsSession, target: OutboundSocket | undefined, reason: string): void {
  if (!target) return;
  if (session.ttsSocket === target) {
    session.ttsSocket = undefined;
    session.ttsOpening = undefined;
  }
  closeOutboundSilently(target, 1000, reason);
}

function cancelSessionTurn(session: WsSession, emitCancelled: boolean, requestedTurnId?: string): void {
  if (!requestedTurnId || session.speculative?.turnId === requestedTurnId) {
    abortSessionSpeculative(session);
  }
  const current = session.activeTurn;
  if (current && (!requestedTurnId || current.turnId === requestedTurnId)) {
    session.activeTurn = undefined;
    current.controller.abort();
    current.releaseSlot();
    if (emitCancelled) sendSessionJson(session, { t: "cancelled", turnId: current.turnId });
    return;
  }
  if (emitCancelled) sendSessionJson(session, { t: "cancelled", ...(requestedTurnId ? { turnId: requestedTurnId } : {}) });
}

function ensureSessionWarmTts(session: WsSession): Promise<OutboundSocket | undefined> {
  const speech = session.state.options.speech;
  if (session.closed || session.sessionAbort.signal.aborted || !speech) return Promise.resolve(undefined);
  if (session.ttsSocket && session.ttsSocket.readyState === 1) {
    if (Date.now() - session.ttsLastTouchedAt > LIMITS.ttsIdleRecycleMs && !session.activeTurn) {
      dropSessionTts(session, session.ttsSocket, "idle_recycle");
    } else {
      return Promise.resolve(session.ttsSocket);
    }
  }
  session.ttsOpening ??= openNodeWebSocket(
    gatewayTtsWsUrl(speech),
    gatewayTtsWsHeaders(speech),
    combineWithTimeout(session.sessionAbort.signal, LIMITS.ttsTimeoutMs),
  ).then((opened) => {
    session.ttsOpening = undefined;
    if (session.closed || session.sessionAbort.signal.aborted) {
      closeOutboundSilently(opened, 1000, "closed");
      return undefined;
    }
    session.ttsSocket = opened;
    session.ttsLastTouchedAt = Date.now();
    opened.addEventListener("close", () => {
      if (session.ttsSocket === opened) session.ttsSocket = undefined;
    });
    opened.addEventListener("error", () => {
      dropSessionTts(session, opened, "error");
    });
    return opened;
  }).catch(() => {
    session.ttsOpening = undefined;
    return undefined;
  });
  return session.ttsOpening;
}

function gatewaySharedTts(session: WsSession): SharedGatewayTts {
  return {
    promise: ensureSessionWarmTts(session),
    onBroken: (broken: OutboundSocket) => dropSessionTts(session, broken, "broken"),
    onActivity: () => {
      session.ttsLastTouchedAt = Date.now();
    },
  };
}

function startSessionSpeculative(session: WsSession, armed: ArmedGatewayTurn, transcript: string): void {
  if (!session.auth || session.closed || session.activeTurn) return;
  const normalized = canonicalTranscript(transcript);
  if (normalized.length === 0) return;
  if (session.speculative?.normalizedTranscript === normalized && session.speculative.turnId === armed.turnId) return;
  abortSessionSpeculative(session);
  let releaseSlot: () => void;
  try {
    releaseSlot = acquireGatewaySlot(session.state, session.auth.keyHash);
  } catch {
    return;
  }
  if (armed.ttsEnabled && session.state.options.speech) void ensureSessionWarmTts(session);
  const controller = new AbortController();
  const startedAt = Date.now();
  const spec: SpeculativeGatewayTurn = {
    turnId: armed.turnId,
    armed,
    normalizedTranscript: normalized,
    controller,
    ttsContextId: randomUUID(),
    releaseSlot,
    startedAt,
    bufferedDeltas: [],
    promoted: false,
    llmFirstTokenMs: -1,
    llmError: undefined,
    donePromise: Promise.resolve(),
    onPromotedDelta: undefined,
  };
  spec.donePromise = streamGatewayModel(
    session.state.options,
    armed.messages,
    transcript,
    armed.maxTokens,
    controller.signal,
    (visible) => {
      if (controller.signal.aborted) return;
      if (spec.llmFirstTokenMs < 0) spec.llmFirstTokenMs = Math.max(0, Date.now() - startedAt);
      if (spec.promoted && spec.onPromotedDelta) spec.onPromotedDelta(visible);
      else spec.bufferedDeltas.push(visible);
    },
  ).catch((error) => {
    if (!controller.signal.aborted) spec.llmError = error instanceof Error ? error : new GatewayRefusal(502, "llm_failed");
  });
  session.speculative = spec;
}

function replayPromotedSpec(spec: SpeculativeGatewayTurn): (onVisible: (delta: string) => void) => Promise<number | undefined> {
  return async (publish) => {
    try {
      spec.promoted = true;
      spec.onPromotedDelta = publish;
      for (const delta of spec.bufferedDeltas.splice(0, spec.bufferedDeltas.length)) publish(delta);
      await spec.donePromise;
      if (spec.llmError !== undefined && !spec.controller.signal.aborted) throw spec.llmError;
      return spec.llmFirstTokenMs;
    } finally {
      spec.onPromotedDelta = undefined;
    }
  };
}

function acquireSessionSlotOrNotify(session: WsSession, keyHash: string, turnId: string): (() => void) | undefined {
  try {
    return acquireGatewaySlot(session.state, keyHash);
  } catch (error) {
    sendSessionJson(session, { t: "error", turnId, code: error instanceof GatewayRefusal ? error.code : "rate_limited" });
    return undefined;
  }
}

function reportSessionTurnFailure(session: WsSession, controller: AbortController, turnId: string, error: unknown): void {
  if (!controller.signal.aborted && !session.closed) {
    sendSessionJson(session, { t: "error", turnId, code: error instanceof GatewayRefusal ? error.code : "turn_failed" });
  }
}

async function runSessionTurn(
  session: WsSession,
  turnId: string,
  transcript: string,
  sttMs: number,
  messages: ReadonlyArray<ChatMessage>,
  turnVoiceId: string,
  turnTtsEnabled: boolean,
  maxTokens: number,
  fromAudio = false,
): Promise<void> {
  if (!session.auth || session.closed) return;
  if (turnTtsEnabled && !session.state.options.speech) {
    abortSessionSpeculative(session);
    sendSessionJson(session, { t: "error", turnId, code: "speech_unconfigured" });
    return;
  }
  if (transcript.trim().length === 0 && (fromAudio || !lastNonSystemIsUserMessage(messages))) {
    abortSessionSpeculative(session);
    session.sttStreamedBytes = 0;
    sendSessionJson(session, {
      t: "turn_done",
      turnId,
      transcript: "",
      text: "",
      audioChunks: 0,
      timing: { sttMs, llmFirstTokenMs: 0, ttsFirstAudioMs: 0, totalMs: sttMs },
    });
    return;
  }
  const normalized = canonicalTranscript(transcript);
  const candidate = session.speculative;
  const promotable = candidate !== undefined
    && !candidate.controller.signal.aborted
    && candidate.normalizedTranscript === normalized
    && candidate.armed.maxTokens === maxTokens
    && candidate.armed.messages.length === messages.length;
  let promoted: SpeculativeGatewayTurn | undefined;
  if (promotable && candidate) {
    session.speculative = undefined;
    promoted = candidate;
  } else {
    abortSessionSpeculative(session);
  }
  cancelSessionTurn(session, false);
  let releaseSlot: () => void;
  let controller: AbortController;
  let ttsContextId: string;
  let startedAt: number;
  if (promoted) {
    releaseSlot = promoted.releaseSlot;
    controller = promoted.controller;
    ttsContextId = promoted.ttsContextId;
    startedAt = promoted.startedAt;
  } else {
    const slot = acquireSessionSlotOrNotify(session, session.auth.keyHash, turnId);
    if (!slot) return;
    releaseSlot = slot;
    controller = new AbortController();
    ttsContextId = randomUUID();
    startedAt = Date.now();
  }
  const current = { turnId, ttsContextId, controller, releaseSlot };
  session.activeTurn = current;
  session.awaitingTurnResetTurnId = turnId;
  session.sttStreamedBytes = 0;
  const turnIdBytes = encoder.encode(turnId);
  try {
    const result = await runLlmAndTts({
      options: session.state.options,
      ttsContextId,
      transcript,
      messages,
      voiceId: turnVoiceId,
      sampleRate: session.sampleRate,
      ttsEnabled: turnTtsEnabled,
      maxTokens,
      signal: controller.signal,
      startedAt,
      sharedTtsSocket: turnTtsEnabled && session.state.options.speech ? gatewaySharedTts(session) : undefined,
      onLlmDelta: (delta) => sendSessionJson(session, { t: "llm_delta", turnId, delta }),
      onAudioBase64: (base64) => {
        if (controller.signal.aborted || session.closed || !session.clientWs?.isOpen) return;
        session.clientWs.sendBinary(packBinaryAudioFrame(turnIdBytes, Buffer.from(base64, "base64")));
      },
      ...(promoted ? { driveVisible: replayPromotedSpec(promoted) } : {}),
    });
    if (!controller.signal.aborted && !session.closed) {
      sendSessionJson(session, buildDonePayload("turn_done", turnId, transcript, sttMs, result));
    }
  } catch (error) {
    reportSessionTurnFailure(session, controller, turnId, error);
  } finally {
    if (session.activeTurn === current) session.activeTurn = undefined;
    releaseSlot();
  }
}

async function runSessionSpeak(
  session: WsSession,
  turnId: string,
  rawText: string,
  turnVoiceId: string,
): Promise<void> {
  const speech = session.state.options.speech;
  if (!session.auth || session.closed) return;
  const spoken = rawText.trim().slice(0, LIMITS.maxTtsChars);
  if (spoken.length === 0 || !session.ttsEnabled || !speech) {
    sendSessionJson(session, buildDonePayload("turn_done", turnId, "", 0, {
      text: spoken,
      audioChunks: 0,
      llmFirstTokenMs: 0,
      ttsFirstAudioMs: 0,
      totalMs: 0,
    }));
    return;
  }
  abortSessionSpeculative(session);
  cancelSessionTurn(session, false);
  const releaseSlot = acquireSessionSlotOrNotify(session, session.auth.keyHash, turnId);
  if (!releaseSlot) return;
  const controller = new AbortController();
  const ttsContextId = randomUUID();
  const startedAt = Date.now();
  const active = { turnId, ttsContextId, controller, releaseSlot };
  session.activeTurn = active;
  const idBytes = encoder.encode(turnId);
  let chunks = 0;
  let firstAudioMs = -1;
  const tts = createCartesiaTtsSession(
    speech,
    ttsContextId,
    turnVoiceId,
    session.sampleRate,
    controller.signal,
    (base64) => {
      if (controller.signal.aborted || session.closed || !session.clientWs?.isOpen) return;
      if (firstAudioMs < 0) firstAudioMs = Math.max(0, Date.now() - startedAt);
      chunks += 1;
      session.clientWs.sendBinary(packBinaryAudioFrame(idBytes, Buffer.from(base64, "base64")));
    },
    gatewaySharedTts(session),
  );
  const stopTts = () => tts.cancel();
  controller.signal.addEventListener("abort", stopTts, { once: true });
  try {
    await tts.sendClause(spoken, true);
    if (!controller.signal.aborted && !session.closed) await tts.finish();
    if (!controller.signal.aborted && !session.closed) {
      sendSessionJson(session, buildDonePayload("turn_done", turnId, "", 0, {
        text: spoken,
        audioChunks: chunks,
        llmFirstTokenMs: 0,
        ttsFirstAudioMs: firstAudioMs < 0 ? 0 : firstAudioMs,
        totalMs: Math.max(0, Date.now() - startedAt),
      }));
    }
  } catch (error) {
    reportSessionTurnFailure(session, controller, turnId, error);
  } finally {
    controller.signal.removeEventListener("abort", stopTts);
    tts.close();
    if (session.activeTurn === active) session.activeTurn = undefined;
    releaseSlot();
  }
}

function handleSessionSttMessage(session: WsSession, source: OutboundSocket, raw: string): void {
  let parsed: { type?: unknown; transcript?: unknown; text?: unknown };
  try {
    parsed = JSON.parse(raw) as { type?: unknown; transcript?: unknown; text?: unknown };
  } catch {
    return;
  }
  const text = typeof parsed.transcript === "string" ? parsed.transcript : typeof parsed.text === "string" ? parsed.text : "";
  const waiter = session.sttWaiters.get(source);
  const activeSocket = session.sttSocket === source;
  if (!activeSocket && !waiter) return;

  if (parsed.type === "turn.resume") {
    if (!activeSocket) return;
    abortSessionSpeculative(session);
    sendSessionJson(session, { t: "stt_resume" });
    return;
  }
  if (parsed.type === "turn.update" || parsed.type === "turn.eager_end") {
    if (!activeSocket) return;
    if (text.length > 0) {
      const suppressAuto = session.activeTurn !== undefined || session.awaitingTurnResetTurnId !== undefined;
      if (!suppressAuto) session.sttInterim = text;
      sendSessionJson(session, {
        t: "stt_interim",
        text,
        ...(parsed.type === "turn.eager_end" && !suppressAuto ? { eagerEndOfTurn: true } : {}),
      });
      if (parsed.type === "turn.eager_end" && !suppressAuto && session.armed) {
        startSessionSpeculative(session, session.armed, text);
      }
    }
    return;
  }
  if (parsed.type === "turn.end") {
    if (waiter) {
      session.sttWaiters.delete(source);
      sendSessionJson(session, { t: "stt_final", text, endOfTurn: true });
      waiter(text);
      return;
    }
    if (!activeSocket) return;
    if (session.activeTurn !== undefined || session.awaitingTurnResetTurnId !== undefined) {
      sendSessionJson(session, { t: "stt_final", text, endOfTurn: true });
      return;
    }
    if (session.armed && text.trim().length > 0) {
      const snapshot = session.armed;
      session.armed = undefined;
      session.sttFinal = "";
      session.sttInterim = "";
      session.lastAutoTurnId = snapshot.turnId;
      sendSessionJson(session, { t: "stt_final", text, endOfTurn: true, turnId: snapshot.turnId, autoCommitted: true });
      void runSessionTurn(session, snapshot.turnId, text, 0, snapshot.messages, snapshot.voiceId, snapshot.ttsEnabled, snapshot.maxTokens);
      return;
    }
    session.sttFinal = text;
    sendSessionJson(session, { t: "stt_final", text, endOfTurn: true });
  }
}

function ensureSessionStt(session: WsSession): Promise<OutboundSocket | undefined> {
  const speech = session.state.options.speech;
  if (session.closed || session.sessionAbort.signal.aborted || !speech) return Promise.resolve(undefined);
  if (session.sttSocket && session.sttSocket.readyState === 1) return Promise.resolve(session.sttSocket);
  if (session.sttOpening) return session.sttOpening;
  const gen = session.sttGen;
  const query = new URLSearchParams({
    model: CARTESIA_VERSIONS.realtimeSttModel,
    encoding: "pcm_s16le",
    sample_rate: String(session.inputSampleRate),
    cartesia_version: CARTESIA_VERSIONS.sttWs,
    turn_start_threshold: "0.5",
    turn_eager_end_threshold: "0.3",
    turn_end_threshold: "0.1",
    turn_end_timeout_ms: "8000",
  });
  const sttUrl = `${speech.realtimeUrl.replace(/\/+$/, "")}/stt/turns/websocket?${query.toString()}`;
  session.sttOpening = openNodeWebSocket(sttUrl, {
    "X-API-Key": speech.apiKey,
    "Cartesia-Version": CARTESIA_VERSIONS.sttWs,
  }, combineWithTimeout(session.sessionAbort.signal, LIMITS.sttHttpTimeoutMs)).then((opened) => {
    if (session.sttGen === gen) session.sttOpening = undefined;
    if (session.closed || session.sessionAbort.signal.aborted || session.sttGen !== gen) {
      closeOutboundSilently(opened, 1000, "closed");
      return undefined;
    }
    session.sttSocket = opened;
    opened.addEventListener("message", (event) => {
      if (typeof event.data === "string") handleSessionSttMessage(session, opened, event.data);
    });
    const releaseStt = (closeAfter: boolean) => {
      if (session.sttSocket === opened) session.sttSocket = undefined;
      const waiter = session.sttWaiters.get(opened);
      session.sttWaiters.delete(opened);
      waiter?.(session.sttFinal || session.sttInterim);
      if (closeAfter) closeOutboundSilently(opened, 1000, "error");
    };
    opened.addEventListener("close", () => releaseStt(false));
    opened.addEventListener("error", () => releaseStt(true));
    const queued = session.sttBuffer;
    session.sttBuffer = [];
    session.sttBufferBytes = 0;
    for (const frame of queued) {
      session.sttStreamedBytes += frame.byteLength;
      opened.send(frame);
    }
    return opened;
  }).catch(() => {
    if (session.sttGen === gen) session.sttOpening = undefined;
    if (!session.closed) sendSessionJson(session, { t: "error", code: "stt_connect_failed" });
    return undefined;
  });
  return session.sttOpening;
}

async function finalizeSessionStt(session: WsSession, epoch: number): Promise<{ readonly text: string; readonly sttMs: number; readonly closedSocket: boolean }> {
  const sttStart = Date.now();
  if (session.sttFinal.trim().length > 0) {
    return { text: session.sttFinal.trim(), sttMs: 0, closedSocket: false };
  }
  if (!session.sttSocket && !session.sttOpening && session.sttBufferBytes === 0) {
    return { text: session.sttInterim.trim(), sttMs: 0, closedSocket: false };
  }
  const opened = await ensureSessionStt(session);
  if (session.closed || session.finalizeEpoch !== epoch) {
    return { text: "", sttMs: Math.max(0, Date.now() - sttStart), closedSocket: false };
  }
  if (session.sttFinal.trim().length > 0) {
    return { text: session.sttFinal.trim(), sttMs: Math.max(0, Date.now() - sttStart), closedSocket: false };
  }
  if (!opened || opened.readyState !== 1) {
    return { text: (session.sttFinal || session.sttInterim).trim(), sttMs: Math.max(0, Date.now() - sttStart), closedSocket: false };
  }
  if (session.sttSocket === opened) session.sttSocket = undefined;
  const fallbackText = session.sttFinal || session.sttInterim;
  const deadline = AbortSignal.timeout(LIMITS.sttFinalizeTimeoutMs);
  const waited = new Promise<string>((resolve) => {
    const done = (transcript: string) => {
      deadline.removeEventListener("abort", onTimeout);
      session.sttWaiters.delete(opened);
      resolve(transcript);
    };
    const onTimeout = () => {
      if (session.sttWaiters.get(opened) === done) session.sttWaiters.delete(opened);
      closeOutboundSilently(opened, 1000, "finalize_timeout");
      resolve(session.sttFinal || session.sttInterim || fallbackText);
    };
    deadline.addEventListener("abort", onTimeout, { once: true });
    session.sttWaiters.set(opened, done);
  });
  try {
    opened.send(JSON.stringify({ type: "close" }));
  } catch {
    const waiter = session.sttWaiters.get(opened);
    session.sttWaiters.delete(opened);
    waiter?.(fallbackText);
  }
  return { text: (await waited).trim(), sttMs: Math.max(0, Date.now() - sttStart), closedSocket: true };
}

async function handleSessionControlFrame(session: WsSession, frame: WsClientFrame): Promise<void> {
  const speech = session.state.options.speech;
  if (frame.t === "hello") {
    if (!session.auth) {
      try {
        const verified = await verifyGatewayBearer(session.state, frame.token);
        if (session.closed) return;
        session.auth = verified;
      } catch (error) {
        const code = error instanceof GatewayRefusal ? error.code : "invalid_credentials";
        const closeCode = error instanceof GatewayRefusal && error.status >= 500 ? 1013 : 4401;
        sendSessionJson(session, { t: "error", code });
        session.clientWs?.close(closeCode, code);
        return;
      }
      session.clearHelloDeadline?.();
      session.clearHelloDeadline = undefined;
      try {
        session.releaseSocketSlot ??= acquireGatewaySocketSlot(session.state, session.auth.keyHash);
      } catch {
        sendSessionJson(session, { t: "error", code: "too_many_voice_connections" });
        session.clientWs?.close(4429, "too_many_voice_connections");
        return;
      }
    }
    const nextTts = frame.tts ?? session.ttsEnabled;
    if (nextTts && !speech) {
      sendSessionJson(session, { t: "error", code: "speech_unconfigured" });
      session.clientWs?.close(1013, "speech_unconfigured");
      return;
    }
    session.voiceId = validateVoiceId(frame.voiceId ?? session.voiceId, speech);
    session.sampleRate = validateSampleRate(frame.sampleRate ?? session.sampleRate);
    if (frame.inputSampleRate !== undefined) {
      const nextInputRate = validateSampleRate(frame.inputSampleRate);
      if (nextInputRate !== session.inputSampleRate && (session.sttSocket || session.sttOpening)) {
        rotateSessionStt(session, "sample_rate_changed", false);
      }
      session.inputSampleRate = nextInputRate;
    }
    session.ttsEnabled = nextTts;
    if (session.ttsEnabled && speech) void ensureSessionWarmTts(session);
    sendSessionJson(session, {
      t: "ready",
      pcm16Input: true,
      sampleRate: session.sampleRate,
      voiceId: session.voiceId,
      tts: session.ttsEnabled,
      speak: session.ttsEnabled && speech !== undefined,
    });
    return;
  }
  if (!session.auth) {
    sendSessionJson(session, { t: "error", code: "authentication_required" });
    session.clientWs?.close(4401, "authentication_required");
    return;
  }
  if (frame.t === "cancel") {
    const requestedTurnId = frame.turnId;
    const matchesArmed = !requestedTurnId || session.armed?.turnId === requestedTurnId;
    const otherTurnArmed = requestedTurnId !== undefined && session.armed !== undefined && session.armed.turnId !== requestedTurnId;
    const otherTurnActive = requestedTurnId !== undefined && session.activeTurn !== undefined && session.activeTurn.turnId !== requestedTurnId;
    const wasAwaitingReset = session.awaitingTurnResetTurnId !== undefined && (!requestedTurnId || session.awaitingTurnResetTurnId === requestedTurnId);
    if (matchesArmed) session.armed = undefined;
    if (!requestedTurnId || session.lastAutoTurnId === requestedTurnId) {
      session.lastAutoTurnId = undefined;
    }
    if (wasAwaitingReset) {
      session.awaitingTurnResetTurnId = undefined;
      if (frame.discardAudio === false) session.sttStreamedBytes = 0;
    }
    if (frame.discardAudio !== false && !otherTurnArmed && !otherTurnActive) {
      clearSessionSttState(session, true);
    }
    cancelSessionTurn(session, true, requestedTurnId);
    return;
  }
  if (frame.t === "speak") {
    const turnId = frame.turnId ?? randomUUID();
    const turnVoiceId = validateVoiceId(frame.voiceId ?? session.voiceId, speech);
    await runSessionSpeak(session, turnId, frame.text, turnVoiceId);
    return;
  }
  if (frame.t === "context") {
    if (session.awaitingTurnResetTurnId !== undefined && !session.activeTurn) {
      session.awaitingTurnResetTurnId = undefined;
      session.sttStreamedBytes = 0;
      session.sttFinal = "";
      session.sttInterim = "";
    }
    const armed: ArmedGatewayTurn = {
      turnId: frame.turnId ?? randomUUID(),
      messages: validateMessages(frame.messages ?? session.armed?.messages),
      voiceId: validateVoiceId(frame.voiceId ?? session.voiceId, speech),
      ttsEnabled: frame.tts ?? session.ttsEnabled,
      maxTokens: clampMaxTokens(frame.maxTokens),
    };
    session.armed = armed;
    session.sttFinal = "";
    if (armed.ttsEnabled && speech) {
      void ensureSessionWarmTts(session);
      if (session.ttsEnabled) void ensureSessionStt(session);
    }
    return;
  }
  if (
    (frame.turnId !== undefined && frame.turnId === session.lastAutoTurnId) ||
    (frame.turnId === undefined && session.lastAutoTurnId !== undefined && (
      session.activeTurn?.turnId === session.lastAutoTurnId ||
      (session.sttStreamedBytes === 0 && session.sttBufferBytes === 0 && !(frame.text?.trim()))
    ))
  ) {
    session.lastAutoTurnId = undefined;
    return;
  }
  session.lastAutoTurnId = undefined;
  if (session.awaitingTurnResetTurnId !== undefined && !session.activeTurn) {
    session.awaitingTurnResetTurnId = undefined;
  }
  const turnId = frame.turnId ?? session.armed?.turnId ?? randomUUID();
  const messages = frame.messages !== undefined ? validateMessages(frame.messages) : (session.armed?.messages ?? []);
  const turnVoiceId = validateVoiceId(frame.voiceId ?? session.armed?.voiceId ?? session.voiceId, speech);
  const turnTts = frame.tts ?? session.armed?.ttsEnabled ?? session.ttsEnabled;
  const maxTokens = clampMaxTokens(frame.maxTokens ?? session.armed?.maxTokens);
  session.armed = undefined;
  const explicitText = frame.text?.trim();
  if (explicitText !== undefined && explicitText.length > 0) {
    session.sttFinal = "";
    session.sttInterim = "";
    await runSessionTurn(session, turnId, explicitText, 0, messages, turnVoiceId, turnTts, maxTokens);
    return;
  }
  const hadAudio = session.sttStreamedBytes > 0 || session.sttBufferBytes > 0;
  const epoch = ++session.finalizeEpoch;
  const finalized = await finalizeSessionStt(session, epoch);
  if (session.closed || session.finalizeEpoch !== epoch) return;
  session.sttFinal = "";
  session.sttInterim = "";
  if (finalized.closedSocket && speech && session.sessionSttBytes > 0 && session.sessionSttBytes < LIMITS.maxSessionSttBytes) {
    void ensureSessionStt(session);
  }
  await runSessionTurn(session, turnId, finalized.text, finalized.sttMs, messages, turnVoiceId, turnTts, maxTokens, hadAudio);
}

async function handleGatewayStreamUpgrade(state: GatewayState, req: IncomingMessage, socket: Duplex, head: Buffer): Promise<void> {
  if (req.method !== "GET") {
    writeUpgradeError(socket, 405, "method_not_allowed");
    return;
  }
  try {
    validateLoopbackOrigin(typeof req.headers.origin === "string" ? req.headers.origin : undefined);
  } catch {
    writeUpgradeError(socket, 403, "forbidden_origin");
    return;
  }
  if (!req.headers["sec-websocket-key"]) {
    writeUpgradeError(socket, 400, "missing_websocket_key");
    return;
  }
  const headerToken = bearerTokenOf(req.headers.authorization);
  let initialAuth: { readonly keyHash: string; readonly principal: VerifiedPrincipal } | undefined;
  let initialReleaseSocketSlot: (() => void) | undefined;
  if (headerToken) {
    try {
      initialAuth = await verifyGatewayBearer(state, headerToken);
      if (socket.destroyed) return;
      initialReleaseSocketSlot = acquireGatewaySocketSlot(state, initialAuth.keyHash);
    } catch (error) {
      const status = error instanceof GatewayRefusal ? error.status : 401;
      writeUpgradeError(socket, status, error instanceof GatewayRefusal ? error.code : "invalid_credentials");
      return;
    }
  }
  const session: WsSession = {
    state,
    sessionAbort: new AbortController(),
    sttWaiters: new WeakMap(),
    auth: initialAuth,
    releaseSocketSlot: initialReleaseSocketSlot,
    clearHelloDeadline: undefined,
    voiceId: state.options.speech?.defaultVoiceId ?? "alpha-voice",
    sampleRate: LIMITS.defaultSampleRate,
    inputSampleRate: LIMITS.defaultSampleRate,
    ttsEnabled: state.options.speech !== undefined,
    sttSocket: undefined,
    sttOpening: undefined,
    sttGen: 0,
    sttBuffer: [],
    sttBufferBytes: 0,
    sttStreamedBytes: 0,
    sessionSttBytes: 0,
    sttInterim: "",
    sttFinal: "",
    finalizeEpoch: 0,
    ttsSocket: undefined,
    ttsOpening: undefined,
    ttsLastTouchedAt: 0,
    armed: undefined,
    lastAutoTurnId: undefined,
    speculative: undefined,
    activeTurn: undefined,
    awaitingTurnResetTurnId: undefined,
    closed: false,
    clientWs: undefined,
  };
  session.clientWs = acceptWebSocket(req, socket, {
    head,
    onBinary: (data) => {
      if (!session.auth) {
        sendSessionJson(session, { t: "error", code: "authentication_required" });
        session.clientWs?.close(4401, "authentication_required");
        return;
      }
      if (!state.options.speech) {
        sendSessionJson(session, { t: "error", code: "speech_unconfigured" });
        session.clientWs?.close(1013, "speech_unconfigured");
        return;
      }
      if (data.byteLength === 0 || (data.byteLength & 1) !== 0) {
        sendSessionJson(session, { t: "error", code: "invalid_pcm16" });
        return;
      }
      const duringActiveOrDrain = session.activeTurn !== undefined || session.awaitingTurnResetTurnId !== undefined;
      if (session.sessionSttBytes + data.byteLength > LIMITS.maxSessionSttBytes) {
        sendSessionJson(session, { t: "error", code: "audio_too_large" });
        session.clientWs?.close(1009, "audio_too_large");
        return;
      }
      if (duringActiveOrDrain) {
        if (session.sttBufferBytes + data.byteLength > LIMITS.maxSttBufferBytes) {
          sendSessionJson(session, { t: "error", code: "audio_too_large" });
          session.clientWs?.close(1009, "audio_too_large");
          return;
        }
        if (session.sttStreamedBytes + session.sttBufferBytes + data.byteLength > LIMITS.maxSttBufferBytes) {
          session.sttStreamedBytes = 0;
        }
      } else if (session.sttStreamedBytes + session.sttBufferBytes + data.byteLength > LIMITS.maxSttBufferBytes) {
        sendSessionJson(session, { t: "error", code: "audio_too_large" });
        session.clientWs?.close(1009, "audio_too_large");
        return;
      }
      if (!duringActiveOrDrain && session.sttStreamedBytes === 0 && session.sttBufferBytes === 0 && session.ttsEnabled) {
        void ensureSessionWarmTts(session);
      }
      session.sessionSttBytes += data.byteLength;
      if (session.sttSocket && session.sttSocket.readyState === 1) {
        session.sttStreamedBytes += data.byteLength;
        session.sttSocket.send(data);
        return;
      }
      session.sttBuffer.push(data);
      session.sttBufferBytes += data.byteLength;
      void ensureSessionStt(session);
    },
    onText: (text) => {
      if (text.length * 3 > LIMITS.maxWsTextBytes && Buffer.byteLength(text, "utf8") > LIMITS.maxWsTextBytes) {
        sendSessionJson(session, { t: "error", code: "frame_too_large" });
        return;
      }
      let parsed: WsClientFrame;
      try {
        parsed = decodeSchema(wsClientFrameSchema, JSON.parse(text) as unknown);
      } catch (error) {
        sendSessionJson(session, { t: "error", code: error instanceof GatewayRefusal ? error.code : "invalid_frame" });
        return;
      }
      void handleSessionControlFrame(session, parsed).catch((error) => {
        sendSessionJson(session, { t: "error", code: error instanceof GatewayRefusal ? error.code : "invalid_frame" });
      });
    },
    onClose: () => {
      session.closed = true;
      session.sessionAbort.abort();
      session.clearHelloDeadline?.();
      session.clearHelloDeadline = undefined;
      if (session.clientWs) state.activeSockets.delete(session.clientWs);
      try {
        clearSessionSttState(session, false);
        cancelSessionTurn(session, false);
      } finally {
        session.releaseSocketSlot?.();
        session.releaseSocketSlot = undefined;
        rotateSessionStt(session, "client_closed", false);
        dropSessionTts(session, session.ttsSocket, "client_closed");
      }
    },
  });
  if (!initialAuth) {
    const authDeadline = AbortSignal.timeout(LIMITS.wsHelloTimeoutMs);
    const onAuthExpired = () => {
      if (!session.closed && !session.auth) {
        sendSessionJson(session, { t: "error", code: "authentication_timeout" });
        session.clientWs?.close(4401, "authentication_timeout");
      }
    };
    authDeadline.addEventListener("abort", onAuthExpired, { once: true });
    session.clearHelloDeadline = () => authDeadline.removeEventListener("abort", onAuthExpired);
  }
  state.activeSockets.add(session.clientWs);
}

/**
 * Start a loopback HTTP + WebSocket gateway in front of `elizaos-cloud serve` that intercepts Alpha's streaming
 * voice endpoints (`/api/v1/alpha/voice/turn` and `/api/v1/alpha/voice/stream`) and forwards all other traffic upstream.
 */
export async function startAlphaVoiceGateway(options: AlphaVoiceGatewayOptions): Promise<RunningAlphaVoiceGateway> {
  const ownersByToken = new Map<string, VerifiedPrincipal>();
  for (const owner of options.owners.values()) {
    ownersByToken.set(owner.token, { userId: owner.accountId, organizationId: owner.organizationId });
  }
  const state: GatewayState = {
    options,
    ownersByToken,
    authCache: new Map(),
    authPending: new Map(),
    authRefreshing: new Map(),
    activeTurns: new Map(),
    activeSocketCounts: new Map(),
    activeSockets: new Set(),
  };

  const openConnections = new Set<Duplex>();
  const server = http.createServer((req, res) => {
    const pathname = new URL(req.url ?? "/", "http://127.0.0.1").pathname;
    if (pathname === ALPHA_VOICE_TURN_PATH) {
      void handleGatewayTurnHttp(state, req, res);
      return;
    }
    forwardHttpToUpstream(req, res, options.upstream);
  });
  server.on("connection", (conn) => {
    openConnections.add(conn);
    conn.once("close", () => openConnections.delete(conn));
  });

  server.on("upgrade", (req, socket, head) => {
    const pathname = new URL(req.url ?? "/", "http://127.0.0.1").pathname;
    if (pathname === ALPHA_VOICE_STREAM_PATH) {
      void handleGatewayStreamUpgrade(state, req, socket, head);
      return;
    }
    tunnelUpgradeToUpstream(req, socket, head, options.upstream);
  });

  await new Promise<void>((resolve) => server.listen(0, "127.0.0.1", () => resolve()));
  const address = server.address() as AddressInfo;
  return {
    origin: `http://127.0.0.1:${address.port}`,
    stop: async () => {
      for (const ws of [...state.activeSockets]) ws.close(1001, "shutdown");
      state.activeSockets.clear();
      for (const conn of [...openConnections]) {
        if (!conn.destroyed) conn.destroy();
      }
      openConnections.clear();
      await new Promise<void>((done) => {
        server.close(() => done());
        server.closeAllConnections();
      });
    },
  };
}
