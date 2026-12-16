import http, { type IncomingMessage } from "node:http";
import type { Duplex } from "node:stream";
import { Effect } from "effect";
import {
  type EmulatorContext,
  type EmulatorWebSocket,
  type VoiceTranscriptMap,
  acceptWebSocket,
  asBoolean,
  asNumber,
  asRecord,
  asString,
  createEmulatorServer,
  createVoiceTranscriptMap,
  createWavFixture,
  pcm16Tone,
  sendBytes,
  sendJson,
} from "vibestack/emulate";

/** Default Cartesia voice advertised by Alpha Cloud's speech profile. */
export const DEFAULT_CARTESIA_VOICE_ID = "db6b0ed5-d5d3-463d-ae85-518a07d3c2b4";

/** Cartesia voice entry returned inside `GET /voices` (`{ data, has_more, next_page }`). */
export interface CartesiaVoice {
  readonly id: string;
  readonly name: string;
  readonly language: string;
  readonly description: string;
  readonly created_at: string;
  readonly is_owner: boolean;
  readonly is_public: boolean;
  readonly is_pro: boolean;
  readonly status: string;
  readonly mode: string;
  readonly gender: string;
  readonly country: string;
  readonly tagline: string;
  readonly access: { readonly type: string; readonly visibility: string };
  readonly accents: readonly { readonly accent: string; readonly locale: string; readonly is_native: boolean }[];
}

/** Recorded synthesis request held in the Cartesia emulator state. */
export interface RecordedSynthesis {
  readonly seq: number;
  readonly endpoint: "/tts/bytes" | "/tts/timestamps" | "/tts/websocket";
  readonly modelId: string;
  readonly voiceId: string;
  readonly transcript: string;
  readonly format: string;
  readonly contextId?: string;
  readonly continue?: boolean;
  readonly flush?: boolean;
  readonly maxBufferDelayMs?: number;
}

/** Recorded transcription request held in the Cartesia emulator state. */
export interface RecordedTranscription {
  readonly seq: number;
  readonly endpoint: "/stt" | "/stt/turns/websocket";
  readonly transcript: string;
  readonly bytes: number;
}

/** Startup options for {@link startCartesiaVoiceProvider}. */
export interface CartesiaVoiceOptions {
  readonly port?: number;
  readonly stateFile?: string;
  readonly apiKey?: string;
  readonly defaultTranscripts?: readonly string[];
  readonly voices?: readonly CartesiaVoice[];
}

/** Running loopback Cartesia HTTP+WebSocket voice emulator handle. */
export interface RunningCartesiaVoiceProvider {
  readonly origin: string;
  readonly wsOrigin: string;
  readonly port: number;
  readonly apiKey: string;
  stop(): Promise<void>;
}

interface CartesiaState {
  seq: number;
  readonly voices: CartesiaVoice[];
  readonly syntheses: RecordedSynthesis[];
  readonly transcriptions: RecordedTranscription[];
  readonly cancelledContexts: string[];
  readonly queuedTranscripts: string[];
  readonly transcripts: VoiceTranscriptMap;
}

interface TrackedSocket {
  readonly ws: EmulatorWebSocket;
  readonly namespace: string;
}

const DEFAULT_TRANSCRIPTS: readonly string[] = [
  "What is on my calendar today?",
  "Remind me to call Maya at three.",
  "Find coffee shops near me.",
];

const ID3_HEADER = Buffer.from([0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00]);

const DEFAULT_VOICES: readonly CartesiaVoice[] = [
  {
    id: DEFAULT_CARTESIA_VOICE_ID,
    name: "Skylar - Friendly Guide",
    language: "en",
    description: "Default deterministic Alpha voice fixture",
    created_at: "2026-03-31T17:37:05.961Z",
    is_owner: false,
    is_public: true,
    is_pro: false,
    status: "active",
    mode: "similarity",
    gender: "feminine",
    country: "US",
    tagline: "",
    access: { type: "public", visibility: "all" },
    accents: [{ accent: "general-american", locale: "en-US", is_native: true }],
  },
  {
    id: "a0e99841-438c-4a64-b679-ae501e7d6091",
    name: "Barbershop Man",
    language: "en",
    description: "Secondary deterministic voice fixture",
    created_at: "2026-03-31T17:37:05.961Z",
    is_owner: false,
    is_public: true,
    is_pro: false,
    status: "active",
    mode: "similarity",
    gender: "masculine",
    country: "US",
    tagline: "",
    access: { type: "public", visibility: "all" },
    accents: [{ accent: "general-american", locale: "en-US", is_native: true }],
  },
];

function createInitialState(options: CartesiaVoiceOptions): CartesiaState {
  return {
    seq: 0,
    voices: [...(options.voices ?? DEFAULT_VOICES)],
    syntheses: [],
    transcriptions: [],
    cancelledContexts: [],
    queuedTranscripts: [],
    transcripts: createVoiceTranscriptMap(options.defaultTranscripts ?? DEFAULT_TRANSCRIPTS),
  };
}

function deserializeCartesiaState(raw: unknown, options: CartesiaVoiceOptions): CartesiaState {
  const initial = createInitialState(options);
  const rec = asRecord(raw);
  if (!rec) return initial;
  return {
    seq: asNumber(rec.seq) ?? 0,
    voices: Array.isArray(rec.voices) ? (rec.voices as CartesiaVoice[]) : initial.voices,
    syntheses: Array.isArray(rec.syntheses) ? (rec.syntheses as RecordedSynthesis[]) : [],
    transcriptions: Array.isArray(rec.transcriptions) ? (rec.transcriptions as RecordedTranscription[]) : [],
    cancelledContexts: Array.isArray(rec.cancelledContexts) ? (rec.cancelledContexts as string[]) : [],
    queuedTranscripts: Array.isArray(rec.queuedTranscripts) ? (rec.queuedTranscripts as string[]) : [],
    transcripts: initial.transcripts,
  };
}

function authorizedKey(headers: Readonly<Record<string, string>>, url: URL, expectedKey: string): boolean {
  if (headers["x-api-key"] === expectedKey) return true;
  if (headers.authorization === `Bearer ${expectedKey}`) return true;
  return url.searchParams.get("api_key") === expectedKey;
}

function normalizeHeaders(raw: IncomingMessage["headers"]): Record<string, string> {
  const out: Record<string, string> = {};
  for (const [key, value] of Object.entries(raw)) {
    if (typeof value === "string") out[key.toLowerCase()] = value;
    else if (Array.isArray(value)) out[key.toLowerCase()] = value.join(", ");
  }
  return out;
}

function clampSampleRate(raw: number | undefined, fallback: number): number {
  if (raw === undefined) return fallback;
  return Math.max(1_000, Math.min(192_000, Math.round(raw)));
}

function buildAlignment(text: string): {
  readonly characters: readonly string[];
  readonly character_start_times_seconds: readonly number[];
  readonly character_end_times_seconds: readonly number[];
} {
  const characters = Array.from(text.length > 0 ? text : " ");
  const step = 0.04;
  return {
    characters,
    character_start_times_seconds: characters.map((_, index) => Number((index * step).toFixed(4))),
    character_end_times_seconds: characters.map((_, index) => Number(((index + 1) * step).toFixed(4))),
  };
}

function buildWords(transcript: string): readonly { readonly word: string; readonly start: number; readonly end: number }[] {
  const words = transcript.trim().split(/\s+/).filter((word) => word.length > 0);
  return words.map((word, index) => ({
    word,
    start: Number((index * 0.25).toFixed(3)),
    end: Number(((index + 1) * 0.25).toFixed(3)),
  }));
}

function nextTranscript(state: CartesiaState, audioBytes: Uint8Array): string {
  const queued = state.queuedTranscripts.shift();
  if (queued !== undefined) return queued;
  return state.transcripts.transcribe(audioBytes) ?? "Hello Alpha.";
}

function synthAudioBytes(
  transcript: string,
  container: string,
  sampleRate: number | undefined,
): { readonly bytes: Buffer; readonly contentType: string } {
  const durationMs = Math.max(120, Math.min(800, transcript.length * 18));
  if (container === "raw") {
    const rate = clampSampleRate(sampleRate, 16_000);
    return {
      bytes: pcm16Tone({ frequencyHz: 440, durationMs, sampleRate: rate }),
      contentType: "application/octet-stream",
    };
  }
  if (container === "mp3") {
    const rate = clampSampleRate(sampleRate, 16_000);
    const pcm = pcm16Tone({ frequencyHz: 440, durationMs, sampleRate: rate });
    return { bytes: Buffer.concat([ID3_HEADER, pcm]), contentType: "audio/mpeg" };
  }
  const rate = clampSampleRate(sampleRate, 44_100);
  return {
    bytes: createWavFixture({ sampleRate: rate, durationMs, frequencyHz: 440 }),
    contentType: "audio/wav",
  };
}

function parseTtsPayload(rawBody: unknown): {
  readonly transcript: string;
  readonly modelId: string;
  readonly voiceId: string;
  readonly container: string;
  readonly sampleRate?: number;
} {
  const body = asRecord(rawBody) ?? {};
  const voiceRec = asRecord(body.voice);
  const outputFormat = asRecord(body.output_format);
  return {
    transcript: asString(body.transcript) ?? "",
    modelId: asString(body.model_id) ?? "sonic-3.6",
    voiceId: asString(voiceRec?.id) ?? DEFAULT_CARTESIA_VOICE_ID,
    container: asString(outputFormat?.container) ?? "wav",
    sampleRate: asNumber(outputFormat?.sample_rate),
  };
}

function writeUpgradeError(
  socket: Duplex,
  status: number,
  body?: unknown,
  extraHeaders?: Readonly<Record<string, string>>,
): void {
  if (socket.destroyed) return;
  const reason = http.STATUS_CODES[status] ?? "Error";
  const payload = body === undefined ? Buffer.alloc(0) : Buffer.from(JSON.stringify(body), "utf8");
  const lines = [`HTTP/1.1 ${status} ${reason}`, "Connection: close"];
  if (payload.byteLength > 0) {
    lines.push("Content-Type: application/json; charset=utf-8");
    lines.push(`Content-Length: ${payload.byteLength}`);
  }
  if (extraHeaders) {
    for (const [k, v] of Object.entries(extraHeaders)) {
      lines.push(`${k}: ${v}`);
    }
  }
  socket.write(`${lines.join("\r\n")}\r\n\r\n`);
  if (payload.byteLength > 0) socket.write(payload);
  socket.end();
  socket.destroy();
}

function sendWsJson(ws: EmulatorWebSocket, payload: unknown): void {
  if (!ws.isOpen) return;
  ws.sendText(JSON.stringify(payload));
}

function handleTtsWsMessage(
  text: string,
  ws: EmulatorWebSocket,
  ctx: EmulatorContext<CartesiaState>,
): void {
  let message: Record<string, unknown> | undefined;
  try {
    message = asRecord(JSON.parse(text));
  } catch {
    sendWsJson(ws, { type: "error", error: "invalid_json" });
    return;
  }
  if (message === undefined) {
    sendWsJson(ws, { type: "error", error: "invalid_payload" });
    return;
  }
  const contextId = asString(message.context_id) ?? "ctx-default";
  const state = ctx.getState();
  if (state.cancelledContexts.includes(contextId)) return;
  if (message.cancel === true) {
    state.cancelledContexts.push(contextId);
    ctx.save();
    sendWsJson(ws, { type: "done", context_id: contextId });
    return;
  }
  const { transcript, modelId, voiceId, container, sampleRate } = parseTtsPayload(message);
  const wsContinue = asBoolean(message.continue);
  const wsFlush = asBoolean(message.flush);
  const wsMaxBufferDelayMs = asNumber(message.max_buffer_delay_ms);
  if (transcript.trim().length > 0) {
    const rate = clampSampleRate(sampleRate, 16_000);
    state.syntheses.push({
      seq: ++state.seq,
      endpoint: "/tts/websocket",
      modelId,
      voiceId,
      transcript,
      format: container === "raw" ? "pcm_s16le" : container,
      contextId,
      ...(wsContinue === undefined ? {} : { continue: wsContinue }),
      ...(wsFlush === undefined ? {} : { flush: wsFlush }),
      ...(wsMaxBufferDelayMs === undefined ? {} : { maxBufferDelayMs: wsMaxBufferDelayMs }),
    });
    ctx.save();
    const pcm = pcm16Tone({ frequencyHz: 440, durationMs: 120, sampleRate: rate });
    sendWsJson(ws, {
      type: "chunk",
      context_id: contextId,
      data: pcm.toString("base64"),
    });
  }
  if (message.flush === true) {
    sendWsJson(ws, { type: "flush_done", context_id: contextId });
  }
  if (message.continue === false) {
    sendWsJson(ws, { type: "done", context_id: contextId });
  }
}

async function handleCartesiaUpgrade(
  req: IncomingMessage,
  socket: Duplex,
  head: Buffer,
  ctx: EmulatorContext<CartesiaState>,
  apiKey: string,
  activeSockets: Set<TrackedSocket>,
): Promise<void> {
  const url = new URL(req.url ?? "/", "http://127.0.0.1");
  const headers = normalizeHeaders(req.headers);
  const query: Record<string, string> = {};
  for (const [key, value] of url.searchParams) {
    query[key] = value;
  }
  ctx.requests.record({
    method: "GET",
    url,
    pathname: url.pathname,
    namespace: ctx.namespace,
    cookies: {},
    query,
    headers,
    rawBytes: Buffer.alloc(0),
    rawBody: "",
    body: undefined,
    params: query,
  });

  const fault = ctx.faults.consume("GET", url.pathname, ctx.namespace);
  if (fault) {
    if (fault.delayMs && fault.delayMs > 0) {
      await Effect.runPromise(Effect.sleep(fault.delayMs));
      if (socket.destroyed) return;
    }
    if (fault.stall) return;
    if (fault.dropConnection) {
      socket.destroy();
      return;
    }
    if (fault.status !== undefined) {
      const responseHeaders: Record<string, string> = { ...(fault.headers ?? {}) };
      if (fault.retryAfter !== undefined) responseHeaders["Retry-After"] = String(fault.retryAfter);
      writeUpgradeError(socket, fault.status, fault.body ?? { error: `http_${fault.status}` }, responseHeaders);
      return;
    }
  }

  if (!headers["sec-websocket-key"] || !authorizedKey(headers, url, apiKey)) {
    writeUpgradeError(socket, 401, { error: "Unauthorized" });
    return;
  }
  const isTts = url.pathname === "/tts/websocket";
  const isStt = url.pathname === "/stt/turns/websocket" || url.pathname === "/stt/websocket";
  if (!isTts && !isStt) {
    writeUpgradeError(socket, 404, { error: "Not Found" });
    return;
  }

  const audioChunks: Buffer[] = [];
  const trackedRef: { entry?: TrackedSocket } = {};

  const flushSttTurn = (ws: EmulatorWebSocket): void => {
    if (audioChunks.length === 0) return;
    const pcm = Buffer.concat(audioChunks);
    audioChunks.length = 0;
    const state = ctx.getState();
    const transcript = nextTranscript(state, pcm);
    state.transcriptions.push({
      seq: ++state.seq,
      endpoint: "/stt/turns/websocket",
      transcript,
      bytes: pcm.byteLength,
    });
    ctx.save();
    sendWsJson(ws, { type: "turn.start" });
    sendWsJson(ws, { type: "turn.update", transcript });
    sendWsJson(ws, { type: "turn.end", transcript });
  };

  const ws = acceptWebSocket(req, socket, {
    head,
    onBinary: (data) => {
      if (isStt) audioChunks.push(data);
    },
    onText: (text, handle) => {
      if (isStt) {
        const trimmed = text.trim();
        let commandType: string | undefined;
        if (trimmed === "finalize" || trimmed === "done") {
          commandType = trimmed;
        } else {
          try {
            commandType = asString(asRecord(JSON.parse(trimmed))?.type);
          } catch {
            commandType = undefined;
          }
        }
        if (commandType === "finalize" || commandType === "flush") {
          flushSttTurn(handle);
        } else if (commandType === "close" || commandType === "done") {
          flushSttTurn(handle);
          handle.close(1000);
        }
        return;
      }
      handleTtsWsMessage(text, handle, ctx);
    },
    onClose: () => {
      if (trackedRef.entry !== undefined) activeSockets.delete(trackedRef.entry);
    },
  });

  trackedRef.entry = { ws, namespace: ctx.namespace };
  activeSockets.add(trackedRef.entry);
  if (isStt) {
    sendWsJson(ws, { type: "connected" });
  }
}

/**
 * Start a deterministic stateful Cartesia HTTP + WebSocket voice emulator at the network boundary:
 * `/voices`, `/tts/bytes`, `/tts/timestamps`, `/stt`, `/tts/websocket`, `/stt/turns/websocket`,
 * plus `/__control/{reset,requests,state,fault,transcript}`.
 */
export async function startCartesiaVoiceProvider(
  options: CartesiaVoiceOptions = {},
): Promise<RunningCartesiaVoiceProvider> {
  const apiKey = options.apiKey ?? "sk_car_test_local";
  const activeSockets = new Set<TrackedSocket>();

  const running = await createEmulatorServer<CartesiaState>({
    options: { port: options.port, stateFile: options.stateFile },
    createInitial: () => createInitialState(options),
    serializeState: (state) => {
      const { transcripts: _transcripts, ...snapshot } = state;
      return snapshot;
    },
    deserializeState: (raw) => deserializeCartesiaState(raw, options),
    onReset: (params, ctx) => {
      const resetAll = asBoolean(params.all) === true;
      for (const entry of [...activeSockets]) {
        if (resetAll || entry.namespace === ctx.namespace) {
          entry.ws.close(1000, "reset");
          activeSockets.delete(entry);
        }
      }
    },
    onControl: (parsed, res, ctx) => {
      if (parsed.pathname === "/__control/transcript" && parsed.method === "POST") {
        const text = asString(parsed.params.transcript ?? parsed.params.text);
        if (text === undefined || text.trim() === "") {
          sendJson(res, 400, { ok: false, error: "missing_transcript" });
          return true;
        }
        const state = ctx.getState();
        state.queuedTranscripts.push(text.trim());
        ctx.save();
        sendJson(res, 200, { ok: true, queued: state.queuedTranscripts.length });
        return true;
      }
      return false;
    },
    onRequest: (parsed, res, ctx) => {
      if (!authorizedKey(parsed.headers, parsed.url, apiKey)) {
        sendJson(res, 401, { error: "Unauthorized" });
        return;
      }
      const state = ctx.getState();

      if (parsed.method === "GET" && parsed.pathname === "/voices") {
        const limit = Math.max(1, asNumber(parsed.query.limit) ?? state.voices.length);
        const page = state.voices.slice(0, limit);
        const hasMore = state.voices.length > limit;
        sendJson(res, 200, {
          data: page,
          has_more: hasMore,
          next_page: hasMore ? state.voices[limit]?.id ?? "" : "",
        });
        return;
      }

      if (parsed.method === "POST" && (parsed.pathname === "/tts/bytes" || parsed.pathname === "/tts/timestamps")) {
        const { transcript, modelId, voiceId, container, sampleRate } = parseTtsPayload(parsed.body);
        if (transcript.trim() === "") {
          sendJson(res, 400, { error: "transcript is required" });
          return;
        }
        state.syntheses.push({
          seq: ++state.seq,
          endpoint: parsed.pathname,
          modelId,
          voiceId,
          transcript,
          format: container,
        });
        ctx.save();
        const { bytes, contentType } = synthAudioBytes(transcript, container, sampleRate);
        if (parsed.pathname === "/tts/bytes") {
          sendBytes(res, 200, bytes, contentType);
          return;
        }
        const line = JSON.stringify({
          audio_base64: bytes.toString("base64"),
          alignment: buildAlignment(transcript),
        });
        sendBytes(res, 200, Buffer.from(`${line}\n`, "utf8"), "application/x-ndjson; charset=utf-8");
        return;
      }

      if (parsed.method === "POST" && parsed.pathname === "/stt") {
        const payloadBytes = parsed.rawBytes;
        const transcript = nextTranscript(state, payloadBytes);
        state.transcriptions.push({
          seq: ++state.seq,
          endpoint: "/stt",
          transcript,
          bytes: payloadBytes.byteLength,
        });
        ctx.save();
        const words = buildWords(transcript);
        const duration = Math.max(0.5, words.length * 0.25);
        sendJson(res, 200, {
          text: transcript,
          language: "en",
          duration,
          words,
          segments: [{ text: transcript, start: 0, end: duration }],
        });
        return;
      }

      sendJson(res, 404, { error: "Not Found" });
    },
    onUpgrade: (req, socket, head, ctx) => handleCartesiaUpgrade(req, socket, head, ctx, apiKey, activeSockets),
  });

  return {
    origin: running.origin,
    wsOrigin: `ws://127.0.0.1:${running.port}`,
    port: running.port,
    apiKey,
    stop: async () => {
      for (const entry of [...activeSockets]) {
        entry.ws.close(1001, "shutdown");
      }
      activeSockets.clear();
      await running.stop();
    },
  };
}
