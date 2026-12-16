// spec/app/voice/index.md, "What voice asks the phone and the voice service to do"; spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
import type { CloudSpeechListenerHandle, CloudSpeechStarted, CloudStreamEvent, CloudStreamPort, SpeechSessionId } from "@elizaos/os-bridges";
import { pageCanResumeListening, relaysPageSpeech } from "../../gen/app__voice.ts";
import {
  BARGE_IN_PREROLL_BYTES,
  closeAecAudioSink,
  connectAecAudioSink,
  fadeOutGainNode,
  pcm16Rms,
  PcmFrameAssembler,
  PcmRingBuffer,
  SpeechOnsetVad,
  VOICE_FRAME_BYTES,
  VOICE_SAMPLE_RATE,
} from "./unifiedVoice.ts";

const PHRASE = 1_024;
const SPEECH_ENERGY_PEAK_THRESHOLD = 0.015;
const UPLINK_WORKLET_PATH = "/voice/uplink-worklet.js";
const identity = /^[A-Za-z0-9_-]{1,64}$/;
const speechPath = "/api/v1/voice/speech";
const TEXT_DECODER = new TextDecoder();
let workletPrewarmed = false;

/** Warm the browser cache for the audio uplink worklet module without opening the microphone. @throws {never} */
export function prewarmPageUplink(): void {
  if (workletPrewarmed || typeof fetch !== "function" || typeof window === "undefined") return;
  workletPrewarmed = true;
  void fetch(UPLINK_WORKLET_PATH, { cache: "force-cache" }).catch(() => {
    workletPrewarmed = false;
  });
}

type Listener = (event: CloudStreamEvent) => void;

interface Utterance {
  started: boolean;
  complete: boolean;
  playing: number;
  readonly sources: Set<AudioBufferSourceNode>;
}

interface Live {
  readonly sessionId: SpeechSessionId;
  socket: WebSocket | undefined;
  readonly microphone: MediaStream;
  readonly input: MediaStreamTrack;
  readonly connectionLost: () => void;
  readonly capture: AudioContext;
  output: AudioContext | undefined;
  gain: GainNode | undefined;
  turnGain: GainNode | undefined;
  audioSink: HTMLAudioElement | undefined;
  localPlaybackRms: number;
  readonly utterances: Map<string, Utterance>;
  readonly ring: PcmRingBuffer;
  readonly turnRing: PcmRingBuffer;
  readonly preRollRing: PcmRingBuffer;
  readonly assembler: PcmFrameAssembler;
  readonly vad: SpeechOnsetVad;
  readonly pendingOutgoing: string[];
  sourceNode: MediaStreamAudioSourceNode | undefined;
  workletNode: AudioWorkletNode | undefined;
  serverId: string | undefined;
  legacyStarted: boolean;
  streamedToUnified: boolean;
  hasSpeechEnergy: boolean;
  ready: boolean;
  muted: boolean;
  outputMuted: boolean;
  readonly echoCancelled: boolean;
  wasBargeInArmed: boolean;
  wasPlaybackActive: boolean;
  turn: boolean;
  heard: string;
  playhead: number;
  ended: boolean;
}

interface Minted {
  readonly version: number;
  readonly sessionId: string;
  readonly token: string;
}

/** Optional hooks connecting the page speech relay to unified streaming playback and voice-onset barge-in. */
export interface PageSpeechOptions {
  readonly isExternalPlaybackActive?: () => boolean;
  readonly getExternalPlaybackRms?: () => number;
  readonly isExternalTurnActive?: () => boolean;
  readonly preferUnifiedTransport?: () => boolean;
  readonly onUplinkFrame?: (frame: Uint8Array<ArrayBuffer>) => boolean;
  readonly onBargeIn?: (sessionId: SpeechSessionId) => void;
  readonly onLevel?: (peak: number) => void;
  readonly onInputLost?: () => void;
}

/** Page Cloud speech relay port extended with ring-buffer inspection and zero-latency playback stop. */
export interface PageSpeechRelay extends CloudStreamPort {
  /** @throws {never} */
  hasBufferedAudio(): boolean;
  /** @throws {never} */
  consumeBufferedAudio(): Uint8Array<ArrayBuffer>;
  /** @throws {never} */
  flushBufferedTo(emit: (frame: Uint8Array<ArrayBuffer>) => void): void;
  /** @throws {never} */
  discardBufferedAudio(): void;
  /** @throws {never} */
  stopAllPlayback(): void;
  /** @throws {never} */
  recoverSocket(interrupted: boolean): void;
  /** @throws {never} */
  muteCaptureOnly(muted: boolean): void;
  /** Whether the browser microphone capture session is live and active. @throws {never} */
  isLive(): boolean;
  /** Synthesize and play `text` via Cartesia Cloud TTS without opening the microphone. */
  speakText(text: string, signal: AbortSignal, onStarted?: () => void): Promise<boolean>;
  /** @throws {never} */
  resetVad(): void;
}

/** The server's own /cloud relay, which the dev server names in the page's head; undefined where it names none or any other path. @throws {never} */
export function pageSpeechBase(): string | undefined {
  if (typeof document === "undefined" || typeof navigator === "undefined" || navigator.mediaDevices?.getUserMedia === undefined) return undefined;
  const named = document.querySelector<HTMLMetaElement>('meta[name="alpha-cloud-speech"]')?.content ?? "";
  return relaysPageSpeech(named) ? named : undefined;
}

/** The page's microphone permission, or prompt where the browser cannot say. */
export async function pageMicrophone(request: boolean): Promise<"granted" | "denied" | "prompt"> {
  if (request) {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: true }).catch(() => undefined);
    for (const track of stream?.getTracks() ?? []) track.stop();
    return stream === undefined ? "denied" : "granted";
  }
  const status = await navigator.permissions?.query({ name: "microphone" }).catch(() => undefined);
  return status?.state ?? "prompt";
}

function floats(bytes: Uint8Array): Float32Array<ArrayBuffer> {
  const sampleCount = bytes.byteLength >> 1;
  const view = new DataView(bytes.buffer, bytes.byteOffset, sampleCount * 2);
  const out = new Float32Array(sampleCount);
  for (let i = 0; i < sampleCount; i += 1) {
    const value = view.getInt16(i * 2, true);
    out[i] = value < 0 ? value / 0x8000 : value / 0x7fff;
  }
  return out;
}

/** Split text into <= 1024-char phrases at word boundaries for Cloud TTS. */
export function speechPhrases(text: string): string[] {
  const parts: string[] = [];
  let start = 0;
  while (start < text.length) {
    let end = Math.min(text.length, start + PHRASE);
    if (end < text.length) {
      const space = text.lastIndexOf(" ", end - 1);
      if (space < start) throw new Error("Speech word is too long");
      end = space + 1;
    }
    const part = text.slice(start, end);
    if (part.trim() !== "") parts.push(part);
    start = end;
  }
  return parts;
}

type EmitEvent = (session: SpeechSessionId, event: Omit<CloudStreamEvent, "sessionId">) => void;

function isLocalPlaying(own: Live): boolean {
  for (const utterance of own.utterances.values()) if (utterance.playing > 0) return true;
  return false;
}

function ensureLegacyOutput(own: Live): { readonly output: AudioContext; readonly gain: GainNode } {
  if (own.output !== undefined && own.gain !== undefined) {
    if (own.output.state === "suspended") void own.output.resume().catch(() => undefined);
  } else {
    const output = new AudioContext();
    own.output = output;
    const gain = output.createGain();
    gain.gain.value = own.outputMuted ? 0 : 1;
    own.audioSink = connectAecAudioSink(output, gain);
    void output.resume().catch(() => undefined);
    own.gain = gain;
  }
  if (own.turnGain === undefined) {
    const turnGain = own.output.createGain();
    turnGain.gain.value = 1;
    turnGain.connect(own.gain);
    own.turnGain = turnGain;
  }
  return { output: own.output, gain: own.turnGain };
}

function stopLivePlayback(own: Live): void {
  const retiringGain = own.turnGain;
  own.turnGain = undefined;
  fadeOutGainNode(own.output, retiringGain);
  for (const utterance of own.utterances.values()) {
    for (const source of utterance.sources) {
      source.onended = null;
      try {
        source.stop();
        source.disconnect();
      } catch {
        continue;
      }
    }
    utterance.sources.clear();
    utterance.playing = 0;
  }
  own.playhead = own.output?.currentTime ?? 0;
  own.localPlaybackRms = 0;
  own.vad.reset();
}

function sendRelayFrame(own: Live, payload: string | Uint8Array<ArrayBuffer>): void {
  if (own.ended) return;
  if (own.socket?.readyState !== WebSocket.OPEN) return own.connectionLost();
  try {
    own.socket.send(payload);
  } catch {
    own.connectionLost();
  }
}

function sendOrQueueFrame(own: Live, payload: string): void {
  if (own.ended) return;
  if (own.ready) return sendRelayFrame(own, payload);
  own.pendingOutgoing.push(payload);
}

function flushLiveSocket(own: Live): void {
  if (own.ended || !own.ready) return;
  own.ring.drainFrames(VOICE_FRAME_BYTES, (frame) => sendRelayFrame(own, frame));
  if (own.pendingOutgoing.length > 0) {
    for (const frame of own.pendingOutgoing.splice(0)) sendRelayFrame(own, frame);
  }
}

function settleLiveUtterance(own: Live, id: string, utterance: Utterance, emit: EmitEvent): void {
  if (!utterance.complete || utterance.playing > 0 || own.utterances.get(id) !== utterance) return;
  own.utterances.delete(id);
  if (!isLocalPlaying(own)) {
    own.localPlaybackRms = 0;
    own.vad.reset();
  }
  emit(own.sessionId, { type: "audio-end", utteranceId: id });
}

function schedulePcmSource(
  output: AudioContext,
  gain: GainNode,
  pcm: Uint8Array,
  playhead: number,
  sources: Set<AudioBufferSourceNode>,
  onEnded: () => void,
): number {
  const samples = floats(pcm);
  const buffer = output.createBuffer(1, samples.length, VOICE_SAMPLE_RATE);
  buffer.copyToChannel(samples, 0);
  const source = output.createBufferSource();
  source.buffer = buffer;
  source.connect(gain);
  const at = Math.max(playhead, output.currentTime);
  sources.add(source);
  source.onended = () => {
    sources.delete(source);
    onEnded();
  };
  source.start(at);
  return at + buffer.duration;
}

function playLiveFrame(own: Live, frame: Uint8Array, emit: EmitEvent): void {
  const size = frame[1] ?? 0;
  const id = TEXT_DECODER.decode(frame.subarray(2, 2 + size));
  const utterance = own.utterances.get(id);
  const pcm = frame.subarray(2 + size);
  if (frame[0] !== 1 || utterance === undefined || pcm.byteLength < 2) return;
  const { output, gain } = ensureLegacyOutput(own);
  own.localPlaybackRms = Math.max(pcm16Rms(pcm), own.localPlaybackRms * 0.8);
  utterance.playing += 1;
  own.playhead = schedulePcmSource(output, gain, pcm, own.playhead, utterance.sources, () => {
    utterance.playing -= 1;
    settleLiveUtterance(own, id, utterance, emit);
  });
  if (!utterance.started) {
    utterance.started = true;
    own.vad.reset();
    emit(own.sessionId, { type: "audio-start", utteranceId: id });
  }
}

function handleLiveHeard(own: Live, type: string, transcript: string, emit: EmitEvent): void {
  if (type === "start-of-turn" && !own.turn) {
    own.turn = true;
    own.heard = "";
    emit(own.sessionId, { type: "speech-start" });
  } else if ((type === "transcript-update" || type === "eager-end-of-turn") && own.turn && transcript !== own.heard) {
    own.heard = transcript;
    emit(own.sessionId, { type: "transcript", text: transcript, final: false });
  } else if (type === "end-of-turn") {
    if (!own.turn) emit(own.sessionId, { type: "speech-start" });
    own.turn = false;
    own.heard = "";
    own.turnRing.clear();
    own.streamedToUnified = false;
    own.hasSpeechEnergy = false;
    emit(own.sessionId, { type: "speech-end", text: transcript, final: true });
  }
}

function revokeSession(base: string, serverId: string): void {
  void fetch(`${base}${speechPath}/session/${encodeURIComponent(serverId)}/revoke`, { method: "POST" }).catch(() => undefined);
}

function microphoneFailure(cause?: unknown): Error {
  if (cause instanceof Error && "code" in cause && cause.code === "session-changed") return cause;
  return Object.assign(new Error("Microphone unavailable"), { code: "microphone-unavailable" });
}

function closeLiveSession(own: Live, base: string, clearLive: () => void, emit: EmitEvent, code?: string): void {
  if (own.ended) return;
  own.ended = true;
  own.input.onended = null;
  clearLive();
  stopLivePlayback(own);
  own.utterances.clear();
  own.ring.clear();
  own.turnRing.clear();
  own.preRollRing.clear();
  own.streamedToUnified = false;
  own.hasSpeechEnergy = false;
  own.assembler.reset();
  own.pendingOutgoing.length = 0;
  if (own.workletNode !== undefined) {
    own.workletNode.port.onmessage = null;
    try {
      own.workletNode.disconnect?.();
    } catch {
      own.workletNode = undefined;
    }
    own.workletNode = undefined;
  }
  if (own.sourceNode !== undefined) {
    try {
      own.sourceNode.disconnect?.();
    } catch {
      own.sourceNode = undefined;
    }
    own.sourceNode = undefined;
  }
  for (const track of own.microphone.getTracks()) track.stop();
  if (own.socket !== undefined && (own.socket.readyState === WebSocket.OPEN || own.socket.readyState === WebSocket.CONNECTING)) {
    own.socket.close(1000);
  }
  void own.capture.close().catch(() => undefined);
  closeAecAudioSink(own.audioSink);
  own.audioSink = undefined;
  if (own.output !== undefined) void own.output.close().catch(() => undefined);
  if (own.serverId !== undefined) revokeSession(base, own.serverId);
  if (code !== undefined) emit(own.sessionId, { type: "error", code });
}

async function attachLiveUplink(own: Live, options: PageSpeechOptions): Promise<void> {
  await own.capture.audioWorklet.addModule(UPLINK_WORKLET_PATH);
  if (own.ended || own.input.readyState !== "live") return;
  const source = own.capture.createMediaStreamSource(own.microphone);
  const node = new AudioWorkletNode(own.capture, "eliza-voice-session-uplink");
  own.sourceNode = source;
  own.workletNode = node;
  node.port.onmessage = (message: MessageEvent<{ pcm: Float32Array; sampleRate: number }>) => {
    if (own.ended || own.input.readyState !== "live") return;
    if (own.muted) {
      options.onLevel?.(0);
      return;
    }
    const pcm = message.data.pcm;
    const sampleRate = message.data.sampleRate;
    own.assembler.pushFloat32(pcm, sampleRate, (frame, peak) => {
      if (own.ended || own.muted) return;
      options.onLevel?.(peak);
      own.preRollRing.push(frame);
      const localPlaying = isLocalPlaying(own);
      const externalPlaying = options.isExternalPlaybackActive?.() ?? false;
      const playbackActive = localPlaying || externalPlaying;
      const externalTurn = options.isExternalTurnActive?.() ?? false;
      const bargeInArmed = playbackActive || externalTurn;
      if (bargeInArmed !== own.wasBargeInArmed || playbackActive !== own.wasPlaybackActive) {
        own.wasBargeInArmed = bargeInArmed;
        own.wasPlaybackActive = playbackActive;
        own.vad.reset();
      }
      if (bargeInArmed) {
        const playbackAudible = playbackActive && !own.outputMuted;
        const allowDuplexUplink = own.echoCancelled || !playbackAudible;
        const playbackRms = playbackAudible
          ? Math.max(localPlaying ? own.localPlaybackRms : 0, externalPlaying ? (options.getExternalPlaybackRms?.() ?? 0) : 0)
          : 0;
        if (allowDuplexUplink && own.vad.observePcm16(frame, true, playbackRms)) {
          own.wasBargeInArmed = false;
          own.wasPlaybackActive = false;
          const preRoll = own.preRollRing.readAll();
          stopLivePlayback(own);
          const activeIds = [...own.utterances.keys()];
          own.utterances.clear();
          for (const utteranceId of activeIds) {
            sendOrQueueFrame(own, JSON.stringify({ t: "cancel", id: utteranceId }));
          }
          own.turnRing.clear();
          own.ring.clear();
          own.streamedToUnified = false;
          own.hasSpeechEnergy = false;
          options.onBargeIn?.(own.sessionId);
          if (preRoll.byteLength > 0) {
            own.hasSpeechEnergy = true;
            let allSent = false;
            if (options.onUplinkFrame !== undefined) {
              allSent = true;
              for (let offset = 0; offset < preRoll.byteLength; offset += VOICE_FRAME_BYTES) {
                const slice = preRoll.slice(offset, Math.min(offset + VOICE_FRAME_BYTES, preRoll.byteLength));
                if (!options.onUplinkFrame(slice)) {
                  if (own.ended) return;
                  own.turnRing.push(slice);
                  allSent = false;
                }
              }
              if (allSent) own.streamedToUnified = true;
            } else {
              own.turnRing.push(preRoll);
            }
            if (!allSent && own.legacyStarted) {
              own.ring.push(preRoll);
              flushLiveSocket(own);
            }
          }
          return;
        }
        if (!allowDuplexUplink) return;
        if (options.onUplinkFrame?.(frame) !== true && !own.ended && own.legacyStarted) {
          own.ring.push(frame);
          flushLiveSocket(own);
        }
        return;
      }
      own.vad.observePcm16(frame, false);
      if (peak >= SPEECH_ENERGY_PEAK_THRESHOLD) own.hasSpeechEnergy = true;
      if (options.onUplinkFrame?.(frame) === true) {
        own.streamedToUnified = true;
      } else if (!own.ended) {
        own.turnRing.push(frame);
        if (own.legacyStarted) {
          own.ring.push(frame);
          flushLiveSocket(own);
        }
      }
    });
  };
  source.connect(node);
}

async function mintSpeechSession(base: string, isCancelled: () => boolean): Promise<{ readonly session: Minted; readonly extend: boolean } | undefined> {
  const post = async (route: string, body: unknown) => {
    const answer = await fetch(`${base}${speechPath}/${route}`, {
      method: "POST",
      headers: { "content-type": "application/json" },
      body: JSON.stringify(body),
    });
    if (!answer.ok) throw Object.assign(new Error(`voice-http-${answer.status}`), { code: `voice-http-${answer.status}` });
    return { body: await answer.json() as Record<string, unknown>, extend: answer.headers.get("X-Eliza-Speech-Extend") === "1" };
  };
  const consent = await post("consent", {});
  if (isCancelled()) return undefined;
  const minted = await post("session", { consentNonce: consent.body.consentNonce });
  const session = minted.body as unknown as Minted;
  if (session.version !== 1 || typeof session.token !== "string" || typeof session.sessionId !== "string" || !identity.test(session.sessionId)) {
    throw Object.assign(new Error("Cloud speech minted no session"), { code: "connect" });
  }
  return { session, extend: minted.extend };
}

async function speakStandaloneText(base: string, text: string, signal: AbortSignal, onStarted?: () => void): Promise<boolean> {
  if (signal.aborted) return false;
  let parts: string[];
  try {
    parts = speechPhrases(text);
  } catch {
    return false;
  }
  if (parts.length === 0) return false;
  let output: AudioContext;
  let gain: GainNode;
  try {
    output = new AudioContext();
    gain = output.createGain();
    gain.gain.value = 1;
    gain.connect(output.destination);
    void output.resume().catch(() => undefined);
  } catch {
    return false;
  }
  let minted: { readonly session: Minted; readonly extend: boolean } | undefined;
  try {
    minted = await mintSpeechSession(base, () => signal.aborted);
  } catch {
    void output.close().catch(() => undefined);
    return false;
  }
  if (minted === undefined) {
    void output.close().catch(() => undefined);
    return false;
  }
  const { session, extend } = minted;
  if (signal.aborted) {
    revokeSession(base, session.sessionId);
    void output.close().catch(() => undefined);
    return false;
  }
  const utteranceId = `read_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 10)}`;
  return await new Promise<boolean>((resolve) => {
    const sources = new Set<AudioBufferSourceNode>();
    let playhead = 0;
    let playing = 0;
    let started = false;
    let complete = false;
    let settled = false;
    let socket: WebSocket | undefined;

    const finish = (ok: boolean) => {
      if (settled) return;
      settled = true;
      signal.removeEventListener("abort", onAbort);
      for (const source of sources) {
        source.onended = null;
        try {
          source.stop();
          source.disconnect();
        } catch {
          continue;
        }
      }
      sources.clear();
      if (!ok && socket?.readyState === WebSocket.OPEN) {
        try {
          socket.send(JSON.stringify({ t: "cancel", id: utteranceId }));
        } catch {
          socket = undefined;
        }
      }
      if (socket !== undefined && (socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CONNECTING)) {
        socket.close(1000);
      }
      void output.close().catch(() => undefined);
      revokeSession(base, session.sessionId);
      resolve(ok);
    };

    const onAbort = () => finish(false);
    signal.addEventListener("abort", onAbort, { once: true });

    const playChunk = (frame: Uint8Array) => {
      if (settled) return;
      const size = frame[1] ?? 0;
      const id = TEXT_DECODER.decode(frame.subarray(2, 2 + size));
      const pcm = frame.subarray(2 + size);
      if (frame[0] !== 1 || id !== utteranceId || pcm.byteLength < 2) return;
      if (output.state === "suspended") void output.resume().catch(() => undefined);
      playing += 1;
      playhead = schedulePcmSource(output, gain, pcm, playhead, sources, () => {
        playing -= 1;
        if (complete && playing === 0) finish(true);
      });
      if (!started) {
        started = true;
        onStarted?.();
      }
    };

    try {
      socket = new WebSocket(`${location.origin.replace(/^http/, "ws")}${base}${speechPath}/ws?sessionId=${encodeURIComponent(session.sessionId)}`);
      socket.binaryType = "arraybuffer";
    } catch {
      finish(false);
      return;
    }

    const hello = JSON.stringify({ t: "hello", token: session.token, errorReasons: true, ...(extend ? { extend: true } : {}) });
    socket.addEventListener("open", () => {
      if (settled) return;
      try {
        socket?.send(hello);
      } catch {
        finish(false);
      }
    }, { once: true });
    socket.addEventListener("message", (message: MessageEvent) => {
      if (settled) return;
      const data: unknown = message.data;
      if (data instanceof ArrayBuffer) return playChunk(new Uint8Array(data));
      if (ArrayBuffer.isView(data)) return playChunk(new Uint8Array(data.buffer, data.byteOffset, data.byteLength));
      let frame: { t?: string; version?: number; sampleRate?: number; channels?: number; id?: string };
      try {
        frame = JSON.parse(String(data)) as { t?: string; version?: number; sampleRate?: number; channels?: number; id?: string };
      } catch {
        return finish(false);
      }
      if (frame.t === "ready") {
        if (frame.version !== 1 || frame.sampleRate !== VOICE_SAMPLE_RATE || frame.channels !== 1) return finish(false);
        try {
          for (const part of parts) socket?.send(JSON.stringify({ t: "tts", id: utteranceId, text: part, flush: true }));
          socket?.send(JSON.stringify({ t: "finish", id: utteranceId }));
        } catch {
          finish(false);
        }
        return;
      }
      if (frame.t === "complete" && frame.id === utteranceId) {
        complete = true;
        if (playing === 0) finish(started);
        return;
      }
      if (frame.t === "error") finish(false);
    });
    socket.addEventListener("error", () => finish(false), { once: true });
    socket.addEventListener("close", () => finish(false), { once: true });
  });
}

function connectLegacySpeechSocket(
  own: Live,
  base: string,
  received: (own: Live, data: unknown) => void,
  close: (own: Live, code?: string) => void,
  onFailure?: (error: Error) => void,
  ttsOnly = false,
): Promise<void> {
  if (own.legacyStarted || own.ended) return Promise.resolve();
  own.legacyStarted = true;

  if (!ttsOnly) {
    const buffered = own.turnRing.readAll();
    if (buffered.byteLength > 0) own.ring.push(buffered);
  }
  return (async () => {
    const minted = await mintSpeechSession(base, () => own.ended);
    if (minted === undefined) return;
    const { session, extend } = minted;
    if (own.ended) return revokeSession(base, session.sessionId);
    own.serverId = session.sessionId;
    const socket = new WebSocket(`${location.origin.replace(/^http/, "ws")}${base}${speechPath}/ws?sessionId=${encodeURIComponent(session.sessionId)}`);
    socket.binaryType = "arraybuffer";
    own.socket = socket;
    const hello = JSON.stringify({ t: "hello", token: session.token, errorReasons: true, ...(extend ? { extend: true } : {}) });
    socket.addEventListener("message", (message: MessageEvent) => received(own, message.data));
    socket.addEventListener("open", () => sendRelayFrame(own, hello), { once: true });
    socket.addEventListener("error", own.connectionLost, { once: true });
    socket.addEventListener("close", own.connectionLost, { once: true });
  })().catch((failure: unknown) => {
    const err = failure instanceof Error ? failure : Object.assign(new Error(String(failure)), { code: "connect" });
    onFailure?.(err);
    if (!own.ended) {
      const code = typeof failure === "object" && failure !== null && "code" in failure && typeof failure.code === "string"
        ? failure.code
        : "connect";
      close(own, code);
    }
  });
}

/**
 * eliza's Cloud speech relay for a page, opening the microphone into a bounded 15 s 32 ms PCM16 ring buffer
 * immediately before the WebSocket handshake settles, playing downlink audio with zero playhead padding, and
 * running adaptive voice-onset barge-in over the echo-cancelled uplink stream.
 * @throws {never}
 */
export function pageSpeechRelay(base: string, options: PageSpeechOptions = {}): PageSpeechRelay {
  const listeners = new Set<Listener>();
  const stoppedSessions = new Set<SpeechSessionId>();
  let live: Live | undefined;
  let acquiring: { readonly sessionId: SpeechSessionId } | undefined;

  const emit: EmitEvent = (session, event) => {
    for (const listener of listeners) listener({ ...event, sessionId: session });
  };

  const close = (own: Live, code?: string) => closeLiveSession(own, base, () => { if (live === own) live = undefined; }, emit, code);

  const received = (own: Live, data: unknown) => {
    if (own.ended) return;
    if (data instanceof ArrayBuffer) return playLiveFrame(own, new Uint8Array(data), emit);
    if (ArrayBuffer.isView(data)) return playLiveFrame(own, new Uint8Array(data.buffer, data.byteOffset, data.byteLength), emit);
    const frame = JSON.parse(String(data)) as {
      t?: string;
      version?: number;
      sampleRate?: number;
      channels?: number;
      id?: string;
      code?: string;
      event?: { type?: string; transcript?: string };
    };
    if (frame.t === "ready") {
      if (frame.version === 1 && frame.sampleRate === VOICE_SAMPLE_RATE && frame.channels === 1) {
        own.ready = true;
        flushLiveSocket(own);
      } else {
        close(own, frame.code ?? "protocol");
      }
      return;
    }
    if (frame.t === "stt") {
      if (options.preferUnifiedTransport?.() === true && own.streamedToUnified) return;
      return handleLiveHeard(own, frame.event?.type ?? "", frame.event?.transcript ?? "", emit);
    }
    if (frame.t === "complete" && frame.id !== undefined) {
      const utterance = own.utterances.get(frame.id);
      if (utterance === undefined) return;
      utterance.complete = true;
      return settleLiveUtterance(own, frame.id, utterance, emit);
    }
    if (frame.t === "error") close(own, frame.code ?? "protocol");
  };

  const connectLegacySocket = (own: Live, onFailure?: (error: Error) => void, ttsOnly = false): Promise<void> =>
    connectLegacySpeechSocket(own, base, received, close, onFailure, ttsOnly);

  return {
    async startCloudSpeech({ sessionId, muted }): Promise<CloudSpeechStarted> {
      if (stoppedSessions.delete(sessionId)) {
        throw Object.assign(new Error("Cloud speech stopped"), { code: "session-changed" });
      }
      if (live !== undefined) close(live);
      const request = { sessionId };
      acquiring = request;
      let microphone: MediaStream | undefined;
      let input: MediaStreamTrack | undefined;
      let capture: AudioContext;
      try {
        microphone = await navigator.mediaDevices.getUserMedia({
          audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 },
        });
        if (acquiring !== request || stoppedSessions.delete(sessionId)) {
          throw Object.assign(new Error("Cloud speech stopped"), { code: "session-changed" });
        }
        input = microphone.getAudioTracks()[0];
        if (input?.readyState !== "live") throw new Error("Microphone unavailable");
        capture = new AudioContext();
      } catch (failure) {
        for (const track of microphone?.getTracks() ?? []) track.stop();
        throw microphoneFailure(failure);
      } finally {
        if (acquiring === request) acquiring = undefined;
      }
      const unifiedPreferred = options.preferUnifiedTransport?.() === true;
      const echoCancelled = input.getSettings().echoCancellation !== false;
      const own: Live = {
        sessionId,
        socket: undefined,
        microphone,
        input,
        connectionLost: () => close(own, own.input.readyState === "live" ? "connection-lost" : "microphone-ended"),
        capture,
        output: undefined,
        gain: undefined,
        turnGain: undefined,
        audioSink: undefined,
        localPlaybackRms: 0,
        utterances: new Map(),
        ring: new PcmRingBuffer(),
        turnRing: new PcmRingBuffer(),
        preRollRing: new PcmRingBuffer(BARGE_IN_PREROLL_BYTES),
        assembler: new PcmFrameAssembler(VOICE_FRAME_BYTES, VOICE_SAMPLE_RATE),
        vad: new SpeechOnsetVad({ minRmsThreshold: 0.03, floorMultiplier: 3.0 }),
        pendingOutgoing: [],
        sourceNode: undefined,
        workletNode: undefined,
        serverId: undefined,
        legacyStarted: false,
        streamedToUnified: false,
        hasSpeechEnergy: false,
        ready: false,
        muted: muted === true,
        outputMuted: false,
        echoCancelled,
        wasBargeInArmed: false,
        wasPlaybackActive: false,
        turn: false,
        heard: "",
        playhead: 0,
        ended: false,
      };
      live = own;
      input.onended = () => {
        if (own.ended) return;
        try { options.onInputLost?.(); } finally { close(own, "microphone-ended"); }
      };

      let socketFailure: Error | undefined;
      try {
        ensureLegacyOutput(own);
        const micReady = attachLiveUplink(own, options);
        if (!unifiedPreferred) void connectLegacySocket(own, (err) => { socketFailure = err; });
        await micReady;
      } catch (failure) {
        close(own);
        throw microphoneFailure(failure);
      }
      if (!unifiedPreferred) {
        for (let step = 0; step < 6 && own.socket === undefined && !own.ended; step += 1) {
          await Promise.resolve();
        }
      }
      if (socketFailure !== undefined) throw socketFailure;
      if (own.ended) throw Object.assign(new Error("Cloud speech stopped"), { code: "session-changed" });
      if (own.input.readyState !== "live") {
        close(own);
        throw microphoneFailure();
      }
      return { sessionId, sampleRate: VOICE_SAMPLE_RATE, echoCancelled: own.echoCancelled };
    },
    stopCloudSpeech({ sessionId }) {
      if (acquiring?.sessionId === sessionId) acquiring = undefined;
      if (live?.sessionId === sessionId) {
        close(live);
      } else {
        stoppedSessions.add(sessionId);
        if (stoppedSessions.size > 32) {
          const oldest = stoppedSessions.values().next().value;
          if (oldest !== undefined) stoppedSessions.delete(oldest);
        }
      }
      return Promise.resolve();
    },
    setCloudSpeechOutputMuted({ sessionId, muted }) {
      if (live?.sessionId === sessionId) {
        live.outputMuted = muted;
        if (live.gain !== undefined) live.gain.gain.value = muted ? 0 : 1;
      }
      return Promise.resolve();
    },
    setCloudSpeechMuted({ sessionId, muted }) {
      if (live?.sessionId === sessionId) {
        live.muted = muted;
        if (muted) live.vad.reset();
      }
      return Promise.resolve();
    },
    speakCloudSpeech({ sessionId, utteranceId, text }) {
      const own = live;
      if (own?.sessionId !== sessionId || own.ended) return Promise.reject(Object.assign(new Error("Cloud speech is not connected"), { code: "not-connected" }));
      if (!identity.test(utteranceId)) return Promise.reject(new Error("Invalid speech identity"));
      try {
        ensureLegacyOutput(own);
        if (!own.legacyStarted) void connectLegacySocket(own, undefined, options.preferUnifiedTransport?.() === true);
        own.utterances.set(utteranceId, { started: false, complete: false, playing: 0, sources: new Set() });
        for (const phrase of speechPhrases(text)) sendOrQueueFrame(own, JSON.stringify({ t: "tts", id: utteranceId, text: phrase, flush: true }));
        sendOrQueueFrame(own, JSON.stringify({ t: "finish", id: utteranceId }));
        return Promise.resolve();
      } catch (failure) {
        own.utterances.delete(utteranceId);
        return Promise.reject(failure instanceof Error ? failure : new Error("Cloud speech failed to send"));
      }
    },
    cancelCloudSpeech({ sessionId, utteranceId }) {
      const own = live;
      if (own?.sessionId !== sessionId) return Promise.resolve();
      const utterance = own.utterances.get(utteranceId);
      own.utterances.delete(utteranceId);
      for (const source of utterance?.sources ?? []) {
        source.onended = null;
        try {
          source.stop();
          source.disconnect();
        } catch {
          continue;
        }
      }
      own.playhead = own.output?.currentTime ?? 0;
      if (!isLocalPlaying(own)) own.vad.reset();
      sendOrQueueFrame(own, JSON.stringify({ t: "cancel", id: utteranceId }));
      return Promise.resolve();
    },
    addListener(_event, callback): Promise<CloudSpeechListenerHandle> {
      listeners.add(callback);
      return Promise.resolve({ remove: () => { listeners.delete(callback); return Promise.resolve(); } });
    },
    hasBufferedAudio: () => live !== undefined && !live.ended && live.hasSpeechEnergy && (live.turnRing.byteLength > 0 || live.streamedToUnified),
    consumeBufferedAudio(): Uint8Array<ArrayBuffer> {
      if (live === undefined || live.ended) return new Uint8Array(0);
      live.streamedToUnified = false;
      live.hasSpeechEnergy = false;
      return live.turnRing.drainAll();
    },
    flushBufferedTo(emit: (frame: Uint8Array<ArrayBuffer>) => void): void {
      if (live === undefined || live.ended || live.turnRing.byteLength === 0) return;
      live.turnRing.drainFrames(VOICE_FRAME_BYTES, (frame) => {
        emit(frame);
        if (live !== undefined) live.streamedToUnified = true;
      });
    },
    discardBufferedAudio(): void {
      if (live === undefined) return;
      live.turnRing.clear();
      live.streamedToUnified = false;
      live.hasSpeechEnergy = false;
    },
    stopAllPlayback: () => { if (live !== undefined && !live.ended) stopLivePlayback(live); },
    recoverSocket(interrupted: boolean): void {
      if (live === undefined || live.ended) return;
      if (!pageCanResumeListening(live.input.readyState === "live", interrupted, live.streamedToUnified && live.hasSpeechEnergy)) {
        live.connectionLost();
        return;
      }
      if (live.legacyStarted) return;
      try {
        ensureLegacyOutput(live);
      } catch {
        close(live, "connect");
        return;
      }
      void connectLegacySocket(live);
    },
    muteCaptureOnly: (muted) => {
      if (live === undefined || live.ended) return;
      live.muted = muted;
      if (muted) live.vad.reset();
    },
    isLive: () => live !== undefined && !live.ended && live.input.readyState === "live",
    speakText: (text, signal, onStarted) => speakStandaloneText(base, text, signal, onStarted),
    resetVad: () => { if (live !== undefined && !live.ended) live.vad.reset(); },
  };
}
