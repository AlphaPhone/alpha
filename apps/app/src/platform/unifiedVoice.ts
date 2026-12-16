// spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
import type { TurnClock } from "./turnGap.ts";

/** Target uplink and default downlink PCM16 sample rate in Hertz. */
export const VOICE_SAMPLE_RATE = 16_000;

/** Samples per 32 ms PCM16 voice frame at 16 kHz. */
export const VOICE_FRAME_SAMPLES = 512;

/** Bytes per 32 ms mono PCM16 voice frame at 16 kHz. */
export const VOICE_FRAME_BYTES = VOICE_FRAME_SAMPLES * 2;

/** Maximum bounded ring-buffer capacity: 15 seconds of 16 kHz mono PCM16 (480 KB). */
export const VOICE_RING_BUFFER_BYTES = VOICE_SAMPLE_RATE * 2 * 15;

/** Pre-roll PCM16 audio retained on voice-onset barge-in: 400 ms at 16 kHz mono (12.8 KB). */
export const BARGE_IN_PREROLL_BYTES = Math.floor(VOICE_SAMPLE_RATE * 2 * 0.4);

/** Leading tag byte for binary PCM16 TTS frames on the Alpha unified voice WebSocket. */
export const VOICE_BINARY_AUDIO_TAG = 0x01;

/** Single-request streaming HTTP NDJSON path for unified STT -> LLM -> TTS and Local STT -> Cloud LLM turns. */
export const ALPHA_VOICE_TURN_PATH = "/api/v1/alpha/voice/turn";

/** Full-duplex streaming WebSocket path for unified voice sessions. */
export const ALPHA_VOICE_STREAM_PATH = "/api/v1/alpha/voice/stream";

const UTF8_DECODER = new TextDecoder();

/** One chat turn passed to the unified voice pipeline. */
export interface UnifiedVoiceMessage {
  readonly role: "system" | "user" | "assistant";
  readonly content: string;
}

/** Structured error thrown when Alpha Cloud refuses or fails a unified voice turn. */
export interface UnifiedVoiceError {
  readonly status?: number;
  readonly code: string;
  readonly retryAfter?: number;
  readonly message: string;
}

/** Input for streaming a single unified voice turn over HTTP NDJSON or WebSocket. */
export interface UnifiedVoiceRequest {
  readonly turnId: string;
  readonly text?: string;
  readonly audioPcm16?: Uint8Array<ArrayBuffer>;
  readonly audioSampleRate?: number;
  readonly messages: ReadonlyArray<UnifiedVoiceMessage>;
  readonly tts: boolean;
  readonly voiceId?: string;
  readonly maxTokens?: number;
  readonly signal?: AbortSignal;
  readonly player?: StreamingPcmPlayer;
  readonly onTranscript?: (text: string) => void;
  readonly onTextDelta: (delta: string) => void;
  readonly onTextDone?: () => void;
  readonly onAudioStart?: () => void;
  readonly onAudioEnd?: () => void;
}

/** Result returned when a unified voice turn completes or requests fallback to the resident agent. */
export interface UnifiedVoiceOutcome {
  readonly transcript: string;
  readonly text: string;
  readonly playedAudio: boolean;
  readonly fallbackToAgent?: boolean;
}

/** Convert an HTTP base URL or path to its matching WebSocket base URL. @throws {never} */
export function unifiedSocketOrigin(base: string): string {
  const clean = base.replace(/\/+$/, "");
  if (clean.startsWith("http://") || clean.startsWith("https://")) return clean.replace(/^http/, "ws");
  const pageOrigin = typeof window !== "undefined" ? window.location.origin : "http://localhost";
  const prefix = clean.startsWith("/") ? clean : `/${clean}`;
  return `${pageOrigin.replace(/^http/, "ws")}${prefix}`;
}

/** Join a base path or origin with a leading-slash API path without duplicate slashes. @throws {never} */
export function joinVoiceUrl(base: string, path: string): string {
  return `${base.replace(/\/+$/, "")}${path}`;
}

/** Encode PCM16 bytes to base64 in 32 KB chunks without overflowing argument stacks. @throws {never} */
export function encodePcm16Base64(bytes: Uint8Array): string {
  if (bytes.byteLength === 0) return "";
  const parts: string[] = [];
  const stride = 0x8000;
  for (let offset = 0; offset < bytes.byteLength; offset += stride) {
    const slice = bytes.subarray(offset, Math.min(offset + stride, bytes.byteLength));
    parts.push(String.fromCharCode(...slice));
  }
  return btoa(parts.join(""));
}

/** Decode base64 PCM16 bytes directly into a Uint8Array without intermediate arrays. @throws {never} */
export function decodePcm16Base64(raw: string): Uint8Array<ArrayBuffer> {
  const binary = atob(raw);
  const bytes = new Uint8Array(binary.length);
  for (let index = 0; index < binary.length; index += 1) bytes[index] = binary.charCodeAt(index);
  return bytes;
}

/** Parse a binary WebSocket TTS frame `[0x01, turnIdLen, ...turnIdUtf8, ...pcm16Le]`. @throws {never} */
export function parseBinaryAudioFrame(
  data: ArrayBuffer | Uint8Array,
): { readonly turnId: string; readonly pcm16: Uint8Array<ArrayBuffer> } | undefined {
  const bytes = data instanceof Uint8Array ? data : new Uint8Array(data);
  if (bytes.byteLength < 2 || bytes[0] !== VOICE_BINARY_AUDIO_TAG) return undefined;
  const idLen = bytes[1] ?? 0;
  if (bytes.byteLength < 2 + idLen) return undefined;
  const turnId = UTF8_DECODER.decode(bytes.subarray(2, 2 + idLen));
  const pcm16 = bytes.slice(2 + idLen);
  return { turnId, pcm16 };
}

/**
 * Bounded circular FIFO ring buffer for 16 kHz mono PCM16 audio.
 * Holds up to 15 seconds (480 KB) with O(chunk) writes and zero reallocations.
 */
export class PcmRingBuffer {
  readonly #buffer: Uint8Array<ArrayBuffer>;
  readonly #capacity: number;
  #head = 0;
  #size = 0;

  /** @throws {never} */
  constructor(capacityBytes: number = VOICE_RING_BUFFER_BYTES) {
    this.#capacity = Math.max(VOICE_FRAME_BYTES, capacityBytes);
    this.#buffer = new Uint8Array(this.#capacity);
  }

  /** Number of unread PCM16 bytes currently stored in FIFO order. */
  get byteLength(): number {
    return this.#size;
  }

  /** Total ring capacity in bytes. */
  get capacity(): number {
    return this.#capacity;
  }

  /** Append PCM16 bytes, evicting the oldest bytes when full. @throws {never} */
  push(chunk: Uint8Array): void {
    const incoming = chunk.byteLength;
    if (incoming === 0) return;
    if (incoming >= this.#capacity) {
      this.#buffer.set(chunk.subarray(incoming - this.#capacity), 0);
      this.#head = 0;
      this.#size = this.#capacity;
      return;
    }
    const overflow = this.#size + incoming - this.#capacity;
    if (overflow > 0) {
      this.#head = (this.#head + overflow) % this.#capacity;
      this.#size -= overflow;
    }
    const tail = (this.#head + this.#size) % this.#capacity;
    const first = Math.min(incoming, this.#capacity - tail);
    this.#buffer.set(chunk.subarray(0, first), tail);
    if (first < incoming) this.#buffer.set(chunk.subarray(first), 0);
    this.#size += incoming;
  }

  /** Read all buffered bytes in FIFO order without emptying the ring. @throws {never} */
  readAll(): Uint8Array<ArrayBuffer> {
    if (this.#size === 0) return new Uint8Array(0);
    const out = new Uint8Array(this.#size);
    const first = Math.min(this.#size, this.#capacity - this.#head);
    out.set(this.#buffer.subarray(this.#head, this.#head + first), 0);
    if (first < this.#size) out.set(this.#buffer.subarray(0, this.#size - first), first);
    return out;
  }

  /** Drain all buffered bytes in FIFO order and reset read pointers. @throws {never} */
  drainAll(): Uint8Array<ArrayBuffer> {
    const out = this.readAll();
    this.#head = 0;
    this.#size = 0;
    return out;
  }

  /** Emit full fixed-size frames in FIFO order without flattening the entire ring. @throws {never} */
  drainFrames(frameBytes: number, emit: (frame: Uint8Array<ArrayBuffer>) => void): void {
    const stride = Math.max(2, frameBytes);
    while (this.#size >= stride) {
      const frame = new Uint8Array(stride);
      const first = Math.min(stride, this.#capacity - this.#head);
      frame.set(this.#buffer.subarray(this.#head, this.#head + first), 0);
      if (first < stride) frame.set(this.#buffer.subarray(0, stride - first), first);
      this.#head = (this.#head + stride) % this.#capacity;
      this.#size -= stride;
      emit(frame);
    }
  }

  /** Keep only the newest `maxBytes` of audio (e.g. 400 ms barge-in pre-roll) and return a copy. @throws {never} */
  retainTail(maxBytes: number): Uint8Array<ArrayBuffer> {
    const keep = Math.max(0, Math.min(this.#size, maxBytes - (maxBytes % 2)));
    if (keep === 0) {
      this.#head = 0;
      this.#size = 0;
      return new Uint8Array(0);
    }
    const skip = this.#size - keep;
    this.#head = (this.#head + skip) % this.#capacity;
    this.#size = keep;
    return this.readAll();
  }

  /** Zero-fill backing memory and discard all buffered audio. @throws {never} */
  clear(): void {
    this.#buffer.fill(0);
    this.#head = 0;
    this.#size = 0;
  }
}

/**
 * Resamples browser Float32 audio worklet blocks into fixed 32 ms (1,024-byte) 16 kHz mono PCM16 frames
 * without quadratic array reallocations.
 */
export class PcmFrameAssembler {
  readonly #frameBytes: number;
  readonly #targetRate: number;
  readonly #scratch: Uint8Array<ArrayBuffer>;
  readonly #view: DataView;
  #offset = 0;
  #phase = 0;
  #prevSample = 0;
  #hasPrev = false;

  /** @throws {never} */
  constructor(frameBytes: number = VOICE_FRAME_BYTES, targetRate: number = VOICE_SAMPLE_RATE) {
    this.#frameBytes = Math.max(2, frameBytes - (frameBytes % 2));
    this.#targetRate = targetRate;
    this.#scratch = new Uint8Array(this.#frameBytes);
    this.#view = new DataView(this.#scratch.buffer);
  }

  /** Resample `samples` at `fromRate` into 16 kHz Int16 LE with continuous cross-block phase and invoke `onFrame` for each complete frame. @throws {never} */
  pushFloat32(samples: Float32Array, fromRate: number, onFrame: (frame: Uint8Array<ArrayBuffer>, peak: number) => void): void {
    if (samples.length === 0) return;
    let peak = 0;
    for (let index = 0; index < samples.length; index += 1) {
      const magnitude = Math.abs(samples[index] ?? 0);
      if (magnitude > peak) peak = magnitude;
    }
    const ratio = fromRate > 0 ? fromRate / this.#targetRate : 1;
    const emitSample = (value: number): void => {
      const clamped = Math.max(-1, Math.min(1, value));
      const int16 = clamped < 0 ? Math.round(clamped * 0x8000) : Math.round(clamped * 0x7fff);
      this.#view.setInt16(this.#offset, int16, true);
      this.#offset += 2;
      if (this.#offset >= this.#frameBytes) {
        onFrame(this.#scratch.slice(), peak);
        this.#offset = 0;
      }
    };

    if (ratio === 1) {
      for (let index = 0; index < samples.length; index += 1) emitSample(samples[index] ?? 0);
      this.#prevSample = samples[samples.length - 1] ?? 0;
      this.#hasPrev = true;
      this.#phase = 0;
      return;
    }

    if (!this.#hasPrev && this.#phase < 0) this.#phase = 0;
    const limit = samples.length - 1;
    while (this.#phase <= limit) {
      const left = Math.floor(this.#phase);
      const frac = this.#phase - left;
      const s0 = left < 0 ? this.#prevSample : (samples[left] ?? 0);
      const right = left + 1;
      const s1 = right <= limit ? (samples[right] ?? s0) : s0;
      emitSample(s0 + (s1 - s0) * frac);
      this.#phase += ratio;
    }
    this.#prevSample = samples[limit] ?? 0;
    this.#hasPrev = true;
    this.#phase -= samples.length;
  }

  /** Discard any partial in-progress frame and reset resampler phase. @throws {never} */
  reset(): void {
    this.#offset = 0;
    this.#phase = 0;
    this.#prevSample = 0;
    this.#hasPrev = false;
  }
}

/** Configuration bounds for lightweight adaptive voice-onset barge-in detection. */
/** Playback-onset AEC convergence warmup duration (ms) matching Android `AlphaVoiceVad.AEC_WARMUP_MS`. */
export const AEC_WARMUP_MS = 160;

/** Number of 32 ms uplink frames spanned by the playback-onset AEC warmup window. */
export const AEC_WARMUP_FRAMES = Math.ceil((AEC_WARMUP_MS * VOICE_SAMPLE_RATE) / (VOICE_FRAME_SAMPLES * 1000));

/** Elevated RMS threshold enforced during playback-onset AEC warmup so TTS transients do not self-trigger barge-in. */
const WARMUP_BARGE_IN_RMS = 0.18;

export interface SpeechOnsetVadOptions {
  readonly requiredFrames?: number;
  readonly minRmsThreshold?: number;
  readonly floorMultiplier?: number;
  readonly playbackLeakFactor?: number;
  readonly warmupFrames?: number;
  readonly warmupRmsFloor?: number;
  readonly warmupRmsThreshold?: number;
}

/**
 * Adaptive speech-onset detector operating on 32 ms PCM16 frames from an AEC-filtered mic stream.
 * Applies a 250-3600 Hz speech bandpass, AEC warmup floor, and playback-RMS leak gating before
 * triggering barge-in once per playback turn.
 */
export class SpeechOnsetVad {
  readonly #requiredFrames: number;
  readonly #minRmsThreshold: number;
  readonly #floorMultiplier: number;
  readonly #playbackLeakFactor: number;
  readonly #warmupFrames: number;
  readonly #warmupRmsFloor: number;
  #noiseFloor = 0.008;
  #echoFloor = 0;
  #consecutiveActive = 0;
  #latched = false;
  #wasPlaying = false;
  #wasAudioOutputActive = false;
  #audioOutputFrames = 0;
  #prevIn = 0;
  #hpPrev = 0;
  #lpPrev = 0;

  /** @throws {never} */
  constructor(options: SpeechOnsetVadOptions = {}) {
    this.#requiredFrames = Math.max(1, options.requiredFrames ?? 4);
    this.#minRmsThreshold = options.minRmsThreshold ?? 0.022;
    this.#floorMultiplier = options.floorMultiplier ?? 2.8;
    this.#playbackLeakFactor = options.playbackLeakFactor ?? 0.45;
    this.#warmupFrames = Math.max(0, options.warmupFrames ?? 5);
    this.#warmupRmsFloor = options.warmupRmsFloor ?? options.warmupRmsThreshold ?? WARMUP_BARGE_IN_RMS;
  }

  /** Reset consecutive-frame streak, latch, playback warmup counter, and echo floor when playback starts or stops. @throws {never} */
  reset(): void {
    this.#consecutiveActive = 0;
    this.#latched = false;
    this.#wasPlaying = false;
    this.#wasAudioOutputActive = false;
    this.#echoFloor = 0;
    this.#audioOutputFrames = 0;
    this.#prevIn = 0;
    this.#hpPrev = 0;
    this.#lpPrev = 0;
  }

  /**
   * Inspect one 32 ms PCM16 LE frame while `playbackActive` indicates whether barge-in detection is armed
   * and `audioOutputActive` indicates whether TTS audio is actively playing through the speaker.
   * Returns `true` on the exact frame where sustained voice onset crosses the barge-in threshold.
   * @throws {never}
   */
  observePcm16(frame: Uint8Array, playbackActive: boolean, playbackRmsOrAudioActive: number | boolean = 0): boolean {
    const playbackRms = typeof playbackRmsOrAudioActive === "number" ? playbackRmsOrAudioActive : 0;
    const audioOutputActive = typeof playbackRmsOrAudioActive === "boolean" ? playbackRmsOrAudioActive : playbackRms > 0;
    const sampleCount = Math.floor(frame.byteLength / 2);
    if (sampleCount < 2) return false;
    if (playbackActive && !this.#wasPlaying) {
      this.#consecutiveActive = 0;
    } else if (!playbackActive && this.#wasPlaying) {
      this.#consecutiveActive = 0;
      this.#latched = false;
    }
    this.#wasPlaying = playbackActive;
    if (audioOutputActive && !this.#wasAudioOutputActive) {
      this.#audioOutputFrames = 0;
      this.#consecutiveActive = 0;
    } else if (!audioOutputActive && this.#wasAudioOutputActive) {
      this.#audioOutputFrames = 0;
    }
    this.#wasAudioOutputActive = audioOutputActive;
    if (audioOutputActive) this.#audioOutputFrames += 1;

    const view = new DataView(frame.buffer, frame.byteOffset, sampleCount * 2);
    let sumSq = 0;
    let crossings = 0;
    let prevFiltered = 0;
    let prevIn = this.#prevIn;
    let hpPrev = this.#hpPrev;
    let lpPrev = this.#lpPrev;
    for (let index = 0; index < sampleCount; index += 1) {
      const raw = view.getInt16(index * 2, true) / 32768;
      const hp = raw - prevIn + 0.90 * hpPrev;
      const lp = lpPrev + 0.65 * (hp - lpPrev);
      prevIn = raw;
      hpPrev = hp;
      lpPrev = lp;
      if (index > 0 && ((lp >= 0 && prevFiltered < 0) || (lp < 0 && prevFiltered >= 0))) crossings += 1;
      sumSq += lp * lp;
      prevFiltered = lp;
    }
    this.#prevIn = prevIn;
    this.#hpPrev = hpPrev;
    this.#lpPrev = lpPrev;

    const rms = Math.sqrt(sumSq / sampleCount);
    const zcr = crossings / (sampleCount - 1);
    const inWarmup = playbackActive && audioOutputActive && this.#audioOutputFrames <= this.#warmupFrames;
    const leakFloor = playbackActive && playbackRms > 0 ? playbackRms * this.#playbackLeakFactor : 0;
    const warmupFloor = inWarmup ? this.#warmupRmsFloor : 0;
    const echoGate = audioOutputActive ? this.#echoFloor * 2.0 : 0;
    const threshold = Math.max(this.#minRmsThreshold, this.#noiseFloor * this.#floorMultiplier, leakFloor, warmupFloor, echoGate);
    const speechLike = rms >= threshold && zcr >= 0.012 && zcr <= 0.42;

    if (!speechLike) {
      if (audioOutputActive) {
        const clamped = Math.min(0.028, rms);
        if (inWarmup) {
          this.#echoFloor = Math.min(0.028, this.#echoFloor * 0.97 + clamped * 0.03);
        } else {
          const alpha = clamped < this.#echoFloor ? 0.15 : 0.03;
          this.#echoFloor = this.#echoFloor === 0 ? clamped : Math.min(0.028, this.#echoFloor * (1 - alpha) + clamped * alpha);
        }
      } else if (!playbackActive) {
        const alpha = rms < this.#noiseFloor ? 0.15 : 0.03;
        this.#noiseFloor = Math.max(0.004, Math.min(0.025, this.#noiseFloor * (1 - alpha) + rms * alpha));
      }
      this.#consecutiveActive = 0;
      return false;
    }
    if (!playbackActive) {
      this.#consecutiveActive = 0;
      return false;
    }
    if (this.#latched) return false;
    this.#consecutiveActive += 1;
    if (this.#consecutiveActive >= this.#requiredFrames) {
      this.#latched = true;
      return true;
    }
    return false;
  }
}

/** Route an AudioContext gain node through a MediaStreamDestination + HTMLAudioElement when supported so Chromium feeds WebRTC AEC. @throws {never} */
export function connectAecAudioSink(context: AudioContext, gain: GainNode): HTMLAudioElement | undefined {
  if (typeof context.createMediaStreamDestination === "function" && typeof Audio !== "undefined") {
    try {
      const dest = context.createMediaStreamDestination();
      gain.connect(dest);
      const element = new Audio();
      element.autoplay = true;
      element.srcObject = dest.stream;
      void element.play?.().catch(() => undefined);
      return element;
    } catch {
      gain.connect(context.destination);
      return undefined;
    }
  }
  gain.connect(context.destination);
  return undefined;
}

/** Release an HTMLAudioElement sink created by `connectAecAudioSink`. @throws {never} */
export function closeAecAudioSink(sink: HTMLAudioElement | undefined): void {
  if (sink === undefined) return;
  try {
    sink.pause?.();
    sink.srcObject = null;
  } catch {
    return;
  }
}

/** Smoothly ramp down and disconnect a retired per-turn GainNode to eliminate barge-in click/pop artifacts. @throws {never} */
export function fadeOutGainNode(context: AudioContext | undefined, gain: GainNode | undefined): void {
  if (gain === undefined) return;
  try {
    const now = context?.currentTime ?? 0;
    const param = gain.gain;
    if (typeof param.cancelScheduledValues === "function" && typeof param.linearRampToValueAtTime === "function") {
      param.cancelScheduledValues(now);
      param.setValueAtTime?.(param.value, now);
      param.linearRampToValueAtTime(0, now + 0.005);
    } else {
      param.value = 0;
    }
    gain.disconnect?.();
  } catch {
    return;
  }
}

/** Compute normalized PCM16 LE RMS in [0, 1] for playback leak gating. @throws {never} */
export function pcm16Rms(bytes: Uint8Array): number {
  const sampleCount = Math.floor(bytes.byteLength / 2);
  if (sampleCount === 0) return 0;
  const view = new DataView(bytes.buffer, bytes.byteOffset, sampleCount * 2);
  let sumSq = 0;
  for (let index = 0; index < sampleCount; index += 1) {
    const norm = view.getInt16(index * 2, true) / 32768;
    sumSq += norm * norm;
  }
  return Math.sqrt(sumSq / sampleCount);
}

/**
 * Zero-gap Web Audio PCM16 queue that schedules back-to-back AudioBufferSourceNodes at
 * `Math.max(playhead, currentTime)` without artificial padding and stops cleanly via per-turn gain ramp.
 */
export class StreamingPcmPlayer {
  #context: AudioContext | undefined;
  #masterGain: GainNode | undefined;
  #turnGain: GainNode | undefined;
  #audioSink: HTMLAudioElement | undefined;
  #playhead = 0;
  #playbackRms = 0;
  #muted = false;
  #started = false;
  #streamComplete = false;
  #turnGen = 0;
  #onStart: (() => void) | undefined;
  #onEnd: (() => void) | undefined;
  #drainResolve: (() => void) | undefined;
  readonly #sources = new Set<AudioBufferSourceNode>();

  /** Whether any TTS audio buffer is currently sounding or queued to play. */
  get playing(): boolean {
    return this.#sources.size > 0;
  }

  /** Recent output RMS in [0, 1] while playback is active, or 0 when silent/muted. */
  get playbackRms(): number {
    return this.#muted || this.#sources.size === 0 ? 0 : this.#playbackRms;
  }

  /** Whether playback is routed through a MediaStream `<audio>` element for Chromium WebRTC AEC reference. */
  get aecRouted(): boolean {
    return this.#audioSink !== undefined;
  }

  /** Whether speaker output is currently muted. */
  get muted(): boolean {
    return this.#muted;
  }

  /** Eagerly create and resume the underlying AudioContext inside a user gesture to avoid browser autoplay silence. @throws {never} */
  unlock(): void {
    this.#ensureContext();
  }

  /** Prepare lifecycle callbacks for a new streaming reply turn. @throws {never} */
  beginTurn(onStart?: () => void, onEnd?: () => void): void {
    if (this.#sources.size > 0) this.stopNow();
    this.#turnGen += 1;
    this.#started = false;
    this.#streamComplete = false;
    this.#playbackRms = 0;
    this.#onStart = onStart;
    this.#onEnd = onEnd;
    this.#drainResolve = undefined;
  }

  /** Mute or unmute playback gain immediately. @throws {never} */
  setMuted(muted: boolean): void {
    this.#muted = muted;
    if (this.#masterGain !== undefined) this.#masterGain.gain.value = muted ? 0 : 1;
  }

  /** Queue one mono Int16 LE PCM chunk for immediate, gapless playback. @throws {never} */
  enqueuePcm16(pcmBytes: Uint8Array, sampleRate: number = VOICE_SAMPLE_RATE): void {
    const sampleCount = Math.floor(pcmBytes.byteLength / 2);
    if (sampleCount === 0) return;
    const output = this.#ensureContext();
    const turnGain = this.#ensureTurnGain();
    if (output === undefined || turnGain === undefined) return;
    const rate = sampleRate > 0 ? sampleRate : VOICE_SAMPLE_RATE;
    const buffer = output.createBuffer(1, sampleCount, rate);
    const channel = buffer.getChannelData(0);
    const view = new DataView(pcmBytes.buffer, pcmBytes.byteOffset, sampleCount * 2);
    let sumSq = 0;
    for (let index = 0; index < sampleCount; index += 1) {
      const sample = view.getInt16(index * 2, true) / 32768;
      channel[index] = sample;
      sumSq += sample * sample;
    }
    const chunkRms = Math.sqrt(sumSq / sampleCount);
    this.#playbackRms = Math.max(chunkRms, this.#playbackRms * 0.8);

    const source = output.createBufferSource();
    source.buffer = buffer;
    source.connect(turnGain);
    const at = Math.max(this.#playhead, output.currentTime);
    this.#playhead = at + buffer.duration;
    this.#sources.add(source);

    if (!this.#started) {
      this.#started = true;
      this.#onStart?.();
    }

    const gen = this.#turnGen;
    source.onended = () => {
      this.#sources.delete(source);
      if (gen !== this.#turnGen) return;
      if (this.#sources.size === 0 && this.#streamComplete) {
        this.#finishTurn();
      }
    };
    source.start(at);
  }

  /** Signal that no more audio chunks will arrive for the current turn. @throws {never} */
  markStreamComplete(): void {
    this.#streamComplete = true;
    if (this.#sources.size === 0) this.#finishTurn();
  }

  /** Resolve once every queued audio chunk for the current turn finishes or is stopped. */
  waitForDrain(): Promise<void> {
    if (this.#streamComplete && this.#sources.size === 0) return Promise.resolve();
    return new Promise<void>((resolve) => {
      const previous = this.#drainResolve;
      this.#drainResolve = () => {
        previous?.();
        resolve();
      };
    });
  }

  /** Cut audio immediately without pops by ramping/disconnecting the per-turn gain node, stopping every queued source, and resetting the playhead. @throws {never} */
  stopNow(): void {
    this.#turnGen += 1;
    const retiringGain = this.#turnGain;
    this.#turnGain = undefined;
    fadeOutGainNode(this.#context, retiringGain);
    const active = [...this.#sources];
    this.#sources.clear();
    for (const source of active) {
      source.onended = null;
      try {
        source.stop();
        source.disconnect();
      } catch {
        continue;
      }
    }
    this.#playhead = this.#context?.currentTime ?? 0;
    this.#playbackRms = 0;
    this.#streamComplete = true;
    this.#finishTurn();
  }

  /** Stop all playback and release the underlying AudioContext and AEC audio element. */
  async close(): Promise<void> {
    this.stopNow();
    const sink = this.#audioSink;
    this.#audioSink = undefined;
    closeAecAudioSink(sink);
    const context = this.#context;
    this.#context = undefined;
    this.#masterGain = undefined;
    this.#turnGain = undefined;
    if (context !== undefined) await context.close().catch(() => undefined);
  }

  #ensureContext(): AudioContext | undefined {
    if (typeof AudioContext === "undefined") return undefined;
    if (this.#context === undefined) {
      const context = new AudioContext();
      const masterGain = context.createGain();
      masterGain.gain.value = this.#muted ? 0 : 1;
      this.#audioSink = connectAecAudioSink(context, masterGain);
      void context.resume?.().catch(() => undefined);
      this.#context = context;
      this.#masterGain = masterGain;
    } else if (this.#context.state === "suspended") {
      void this.#context.resume?.().catch(() => undefined);
    }
    return this.#context;
  }

  #ensureTurnGain(): GainNode | undefined {
    if (this.#turnGain !== undefined) return this.#turnGain;
    if (this.#context === undefined || this.#masterGain === undefined) return undefined;
    const gain = this.#context.createGain();
    gain.gain.value = 1;
    gain.connect(this.#masterGain);
    this.#turnGain = gain;
    return gain;
  }

  #finishTurn(): void {
    const wasStarted = this.#started;
    const end = this.#onEnd;
    const resolve = this.#drainResolve;
    this.#started = false;
    this.#playbackRms = 0;
    this.#onStart = undefined;
    this.#onEnd = undefined;
    this.#drainResolve = undefined;
    if (wasStarted) end?.();
    resolve?.();
  }
}

function asObject(value: unknown): Record<string, unknown> | undefined {
  return typeof value === "object" && value !== null ? (value as Record<string, unknown>) : undefined;
}

function makeUnifiedError(status: number | undefined, code: string, message: string, retryAfter?: number): Error & UnifiedVoiceError {
  return Object.assign(new Error(message), {
    ...(status === undefined ? {} : { status }),
    code,
    ...(retryAfter === undefined ? {} : { retryAfter }),
  });
}

/**
 * Execute a single uncached streaming turn against `POST /api/v1/alpha/voice/turn` over NDJSON.
 * Supports both Cloud Voice + Cloud LLM (`tts: true`, audio or text) and Local Voice + Cloud LLM (`tts: false`, text).
 */
export async function streamUnifiedVoiceHttp(
  base: string,
  request: UnifiedVoiceRequest,
): Promise<UnifiedVoiceOutcome> {
  const requireLive = () => {
    if (request.signal?.aborted) throw makeUnifiedError(undefined, "cancelled", "Unified voice turn cancelled");
  };
  requireLive();
  const url = joinVoiceUrl(base, ALPHA_VOICE_TURN_PATH);
  const body: Record<string, unknown> = {
    turnId: request.turnId,
    messages: request.messages,
    tts: request.tts,
    sampleRate: VOICE_SAMPLE_RATE,
  };
  if (request.text !== undefined && request.text.trim() !== "") body.text = request.text.trim();
  if (request.audioPcm16 !== undefined && request.audioPcm16.byteLength > 0) {
    body.audio = {
      pcm16Base64: encodePcm16Base64(request.audioPcm16),
      sampleRate: request.audioSampleRate ?? VOICE_SAMPLE_RATE,
    };
  }
  if (request.voiceId !== undefined) body.voiceId = request.voiceId;
  if (request.maxTokens !== undefined) body.maxTokens = request.maxTokens;

  const response = await fetch(url, {
    method: "POST",
    headers: { "Content-Type": "application/json", Accept: "application/x-ndjson" },
    body: JSON.stringify(body),
    signal: request.signal,
  });

  if (request.signal?.aborted) {
    void response.body?.cancel().catch(() => undefined);
    requireLive();
  }
  if (response.status === 404 || response.status === 405 || response.status === 501) {
    return { transcript: request.text ?? "", text: "", playedAudio: false, fallbackToAgent: true };
  }

  if (!response.ok) {
    const retryHeader = Number(response.headers.get("retry-after"));
    const retryAfter = Number.isFinite(retryHeader) && retryHeader > 0 ? retryHeader : undefined;
    let code = `http_${response.status}`;
    try {
      const parsed = asObject(await response.json());
      if (typeof parsed?.error === "string" && parsed.error !== "") code = parsed.error;
    } catch {
      code = `http_${response.status}`;
    }
    requireLive();
    throw makeUnifiedError(response.status, code, `Unified voice turn refused (${response.status}: ${code})`, retryAfter);
  }

  const reader = response.body?.getReader();
  if (reader === undefined) {
    return { transcript: request.text ?? "", text: "", playedAudio: false, fallbackToAgent: true };
  }

  const player = request.tts ? request.player : undefined;
  let playedAudio = false;
  player?.beginTurn(
    () => {
      playedAudio = true;
      request.onAudioStart?.();
    },
    () => {
      request.onAudioEnd?.();
    },
  );

  const decoder = new TextDecoder();
  let pending = "";
  let transcript = request.text?.trim() ?? "";
  let text = "";

  const processLine = (line: string): void => {
    const trimmed = line.trim();
    if (trimmed === "") return;
    let parsed: Record<string, unknown> | undefined;
    try {
      parsed = asObject(JSON.parse(trimmed));
    } catch {
      return;
    }
    if (parsed === undefined || (typeof parsed.turnId === "string" && parsed.turnId !== "" && parsed.turnId !== request.turnId)) return;
    requireLive();
    const kind = parsed.t;
    if (kind === "transcript" && typeof parsed.text === "string") {
      transcript = parsed.text;
      request.onTranscript?.(parsed.text);
      return;
    }
    if (kind === "llm_delta" && typeof parsed.delta === "string" && parsed.delta.length > 0) {
      text += parsed.delta;
      request.onTextDelta(parsed.delta);
      return;
    }
    if (kind === "audio_chunk" && player !== undefined && typeof parsed.pcm16Base64 === "string") {
      const sampleRate = typeof parsed.sampleRate === "number" ? parsed.sampleRate : VOICE_SAMPLE_RATE;
      playedAudio = true;
      player.enqueuePcm16(decodePcm16Base64(parsed.pcm16Base64), sampleRate);
      return;
    }
    if (kind === "done") {
      if (typeof parsed.transcript === "string" && parsed.transcript !== "") transcript = parsed.transcript;
      if (typeof parsed.text === "string" && parsed.text !== "") text = parsed.text;
      if (player !== undefined && typeof parsed.audioChunks === "number" && parsed.audioChunks > 0) playedAudio = true;
      request.onTextDone?.();
      return;
    }
    if (kind === "error") {
      const code = typeof parsed.code === "string" ? parsed.code : "turn_failed";
      throw makeUnifiedError(undefined, code, typeof parsed.message === "string" ? parsed.message : code);
    }
  };

  const onAbort = (): void => {
    void reader.cancel().catch(() => undefined);
    player?.stopNow();
  };
  request.signal?.addEventListener("abort", onAbort, { once: true });

  try {
    for (;;) {
      requireLive();
      const chunk = await reader.read();
      requireLive();
      if (chunk.done) break;
      pending += decoder.decode(chunk.value, { stream: true });
      let newline = pending.indexOf("\n");
      while (newline >= 0) {
        const line = pending.slice(0, newline);
        pending = pending.slice(newline + 1);
        newline = pending.indexOf("\n");
        processLine(line);
      }
    }
    if (pending.trim() !== "") processLine(pending);
    requireLive();
    if (player !== undefined) {
      player.markStreamComplete();
      await player.waitForDrain();
      requireLive();
    }
    return { transcript, text, playedAudio };
  } catch (failure) {
    if (!request.signal?.aborted) player?.stopNow();
    throw failure;
  } finally {
    request.signal?.removeEventListener("abort", onAbort);
    reader.releaseLock();
  }
}

/** Ahead-of-time conversation context pushed over `/api/v1/alpha/voice/stream` while listening so the server can auto-commit at 0 ms on `turn.end`. */
export interface UnifiedContextRequest {
  readonly turnId: string;
  readonly messages: ReadonlyArray<UnifiedVoiceMessage>;
  readonly voiceId?: string;
  readonly tts?: boolean;
  readonly maxTokens?: number;
}

/** Shared STT and session callbacks exposed by browser unified voice transport. */
export interface UnifiedSttCallbacks {
  readonly onSttInterim?: (text: string) => void;
  readonly onSttFinal?: (text: string, endOfTurn: boolean, turnId?: string, autoCommitted?: boolean) => void;
  readonly onSttResume?: () => void;
  readonly onSessionError?: (error: Error & UnifiedVoiceError) => void;
}

/** Optional configuration for `createBrowserUnifiedVoice`. */
export interface BrowserUnifiedVoiceOptions extends UnifiedSttCallbacks {
  readonly sharedPlayer?: StreamingPcmPlayer;
  readonly reconnectClock?: TurnClock;
  readonly reconnectDelaysMs?: readonly number[];
  readonly onReady?: () => void;
  readonly onSocketFallback?: (interrupted: boolean) => void;
}

/** Input for speaking a direct cue or sentence over the warm unified voice WebSocket. */
export interface UnifiedSpeakRequest {
  readonly turnId: string;
  readonly text: string;
  readonly voiceId?: string;
  readonly signal?: AbortSignal;
  readonly onAudioStart?: () => void;
  readonly onAudioEnd?: () => void;
}

/** Browser-side unified voice transport managing persistent WS `/api/v1/alpha/voice/stream`, HTTP NDJSON fallback, and gapless playback. */
export interface BrowserUnifiedVoice {
  readonly player: StreamingPcmPlayer;
  /** @throws {never} */
  isSocketReady(): boolean;
  /** Whether the warm unified WebSocket is ready and supports direct `{ t: "speak" }` TTS playback. @throws {never} */
  canSpeakDirectly(): boolean;
  /** @throws {never} */
  isUnavailable(): boolean;
  /** @throws {never} */
  connectSocket(voiceId?: string): void;
  /** @throws {never} */
  sendContext(context: UnifiedContextRequest): boolean;
  /** @throws {never} */
  pushUplinkFrame(pcm16Frame: Uint8Array<ArrayBuffer>): boolean;
  /** @throws {never} */
  flushBufferedAudio(ring: PcmRingBuffer): void;
  streamTurn(request: UnifiedVoiceRequest & { readonly bufferedAudio?: () => Uint8Array<ArrayBuffer> }): Promise<UnifiedVoiceOutcome>;
  /** Speak a short cue or sentence directly over the warm unified WebSocket using the unlocked player. */
  speakText(request: UnifiedSpeakRequest): Promise<boolean>;
  /** @throws {never} */
  cancelActiveTurn(turnId?: string, discardAudio?: boolean): void;
  /** Cancel any buffered auto-committed server turn without disturbing unrelated playback. @throws {never} */
  cancelAutoTurn(): void;
  /** @throws {never} */
  setOutputMuted(muted: boolean): void;
  /** Retire this conversation without losing the page's unlocked audio context. @throws {never} */
  retireSession(): void;
  close(): Promise<void>;
}

interface PendingWsTurn {
  readonly turnId: string;
  readonly tts: boolean;
  readonly onTranscript?: (text: string) => void;
  readonly onTextDelta: (delta: string) => void;
  readonly onTextDone?: () => void;
  readonly resolve: (outcome: UnifiedVoiceOutcome) => void;
  readonly reject: (reason: unknown) => void;
  cleanup?: () => void;
  awaitingTranscript: boolean;
  transcript: string;
  text: string;
  playedAudio: boolean;
  receivedAudio: boolean;
  draining: boolean;
  settled: boolean;
}

interface AutoCommittedBuffer {
  readonly turnId: string;
  transcript: string;
  readonly deltas: string[];
  readonly audio: Array<{ readonly pcm16: Uint8Array<ArrayBuffer>; readonly sampleRate: number }>;
  done?: { readonly transcript: string; readonly text: string; readonly audioChunks?: number };
  error?: Error & UnifiedVoiceError;
}

interface WsMessageContext extends UnifiedSttCallbacks {
  readonly player: StreamingPcmPlayer;
  readonly getSampleRate: () => number;
  readonly setReady: (sampleRate?: number, canSpeak?: boolean) => void;
  readonly getActiveTurn: () => PendingWsTurn | undefined;
  readonly getArmedTurnId: () => string | undefined;
  readonly retireContext: (turnId: string | undefined) => void;
  readonly getAutoBuffer: () => AutoCommittedBuffer | undefined;
  readonly beginAutoBuffer: (turnId: string, transcript: string) => void;
  readonly clearActiveTurn: (turn: PendingWsTurn) => void;
  readonly failActiveTurn: (reason: Error & UnifiedVoiceError) => void;
}

function settleWsTurnDone(turn: PendingWsTurn, ctx: WsMessageContext): void {
  turn.onTextDone?.();
  if (turn.tts) {
    turn.draining = true;
    ctx.player.markStreamComplete();
    void ctx.player.waitForDrain().then(() => {
      if (turn.settled) return;
      turn.settled = true;
      ctx.clearActiveTurn(turn);
      turn.cleanup?.();
      turn.resolve({ transcript: turn.transcript, text: turn.text, playedAudio: turn.playedAudio || turn.receivedAudio });
    });
    return;
  }
  turn.settled = true;
  ctx.clearActiveTurn(turn);
  turn.cleanup?.();
  turn.resolve({ transcript: turn.transcript, text: turn.text, playedAudio: false });
}

function parseWsError(parsed: Record<string, unknown>): Error & UnifiedVoiceError {
  const code = typeof parsed.code === "string" && parsed.code !== "" ? parsed.code : "turn_failed";
  const status = typeof parsed.status === "number" ? parsed.status : undefined;
  const retryAfter = typeof parsed.retryAfterMs === "number" && Number.isFinite(parsed.retryAfterMs)
    ? parsed.retryAfterMs / 1000
    : typeof parsed.retryAfter === "number" && Number.isFinite(parsed.retryAfter)
      ? parsed.retryAfter
      : undefined;
  const message = typeof parsed.message === "string" && parsed.message !== "" ? parsed.message : code;
  return makeUnifiedError(status, code, message, retryAfter);
}

function handleWsServerMessage(data: unknown, ctx: WsMessageContext): void {
  if (data instanceof ArrayBuffer || ArrayBuffer.isView(data)) {
    const bytes = data instanceof ArrayBuffer
      ? new Uint8Array(data)
      : new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
    const frame = parseBinaryAudioFrame(bytes);
    if (frame === undefined) return;
    const turn = ctx.getActiveTurn();
    if (turn !== undefined && !turn.settled && !turn.draining && turn.tts && frame.turnId === turn.turnId) {
      turn.awaitingTranscript = false;
      turn.receivedAudio = true;
      ctx.player.enqueuePcm16(frame.pcm16, ctx.getSampleRate());
      return;
    }
    const auto = ctx.getAutoBuffer();
    if (auto !== undefined && frame.turnId === auto.turnId) {
      auto.audio.push({ pcm16: frame.pcm16, sampleRate: ctx.getSampleRate() });
    }
    return;
  }
  if (typeof data !== "string") return;
  let parsed: Record<string, unknown> | undefined;
  try {
    parsed = asObject(JSON.parse(data));
  } catch {
    return;
  }
  if (parsed === undefined) return;
  const kind = parsed.t;
  if (kind === "ready") {
    ctx.setReady(
      typeof parsed.sampleRate === "number" && parsed.sampleRate > 0 ? parsed.sampleRate : undefined,
      parsed.speak === true,
    );
    return;
  }
  if (kind === "stt_resume") {
    ctx.onSttResume?.();
    return;
  }
  const turn = ctx.getActiveTurn();
  if (kind === "stt_interim" && typeof parsed.text === "string") {
    ctx.onSttInterim?.(parsed.text);
    return;
  }
  if (kind === "stt_final" && typeof parsed.text === "string") {
    const msgTurnId = typeof parsed.turnId === "string" && parsed.turnId !== "" ? parsed.turnId : undefined;
    const matchesActive = turn !== undefined && !turn.settled && !turn.draining
      && (msgTurnId === turn.turnId || (msgTurnId === undefined && turn.awaitingTranscript));
    if (matchesActive) {
      turn.awaitingTranscript = false;
      turn.transcript = parsed.text;
      turn.onTranscript?.(parsed.text);
      return;
    }
    if (msgTurnId !== undefined && msgTurnId !== ctx.getArmedTurnId()) return;
    const autoCommitted = parsed.autoCommitted === true;
    const turnId = autoCommitted ? msgTurnId ?? ctx.getArmedTurnId() : msgTurnId;
    if (autoCommitted && turnId !== undefined) ctx.beginAutoBuffer(turnId, parsed.text);
    ctx.onSttFinal?.(parsed.text, parsed.endOfTurn !== false, turnId, autoCommitted);
    return;
  }
  if (kind === "llm_delta" && typeof parsed.delta === "string") {
    if (turn !== undefined && !turn.settled && !turn.draining && parsed.turnId === turn.turnId) {
      turn.awaitingTranscript = false;
      turn.text += parsed.delta;
      turn.onTextDelta(parsed.delta);
      return;
    }
    const auto = ctx.getAutoBuffer();
    if (auto !== undefined && parsed.turnId === auto.turnId) auto.deltas.push(parsed.delta);
    return;
  }
  if (kind === "turn_done") {
    const audioChunks = typeof parsed.audioChunks === "number" ? parsed.audioChunks : undefined;
    if (turn !== undefined && !turn.settled && !turn.draining && parsed.turnId === turn.turnId) {
      if (typeof parsed.transcript === "string" && parsed.transcript !== "") turn.transcript = parsed.transcript;
      if (typeof parsed.text === "string" && parsed.text !== "") turn.text = parsed.text;
      if (turn.tts && audioChunks !== undefined && audioChunks > 0) turn.receivedAudio = true;
      settleWsTurnDone(turn, ctx);
      return;
    }
    const auto = ctx.getAutoBuffer();
    if (auto !== undefined && parsed.turnId === auto.turnId) {
      auto.done = {
        transcript: typeof parsed.transcript === "string" ? parsed.transcript : auto.transcript,
        text: typeof parsed.text === "string" ? parsed.text : auto.deltas.join(""),
        ...(audioChunks === undefined ? {} : { audioChunks }),
      };
    }
    return;
  }
  if (kind === "cancelled") {
    const msgTurnId = typeof parsed.turnId === "string" && parsed.turnId !== "" ? parsed.turnId : undefined;
    ctx.retireContext(msgTurnId);
    if (turn !== undefined && !turn.settled && (msgTurnId === undefined || msgTurnId === turn.turnId)) {
      ctx.failActiveTurn(makeUnifiedError(undefined, "cancelled", "Unified voice turn cancelled"));
    }
    return;
  }
  if (kind === "error") {
    const err = parseWsError(parsed);
    const msgTurnId = typeof parsed.turnId === "string" && parsed.turnId !== "" ? parsed.turnId : undefined;
    if (turn !== undefined && !turn.settled && (msgTurnId === undefined || msgTurnId === turn.turnId)) {
      if (msgTurnId !== undefined && turn.draining) return;
      ctx.failActiveTurn(err);
      return;
    }
    const auto = ctx.getAutoBuffer();
    if (auto !== undefined && msgTurnId !== undefined && msgTurnId === auto.turnId) {
      auto.error = err;
      return;
    }
    if (msgTurnId !== undefined && msgTurnId !== ctx.getArmedTurnId()) return;
    ctx.retireContext(msgTurnId);
    ctx.onSessionError?.(err);
  }
}

function adoptAutoCommittedTurn(
  request: UnifiedVoiceRequest,
  matchedAuto: AutoCommittedBuffer,
  messageCtx: WsMessageContext,
  setActiveTurn: (turn: PendingWsTurn) => void,
  cancelTurn: (turnId: string) => void,
): Promise<UnifiedVoiceOutcome> {
  return new Promise<UnifiedVoiceOutcome>((resolve, reject) => {
    if (matchedAuto.error !== undefined) {
      reject(matchedAuto.error);
      return;
    }
    const pending: PendingWsTurn = {
      turnId: request.turnId,
      tts: true,
      onTranscript: request.onTranscript,
      onTextDelta: request.onTextDelta,
      onTextDone: request.onTextDone,
      resolve,
      reject,
      awaitingTranscript: false,
      transcript: matchedAuto.transcript || request.text?.trim() || "",
      text: "",
      playedAudio: false,
      receivedAudio: matchedAuto.audio.length > 0 || (matchedAuto.done?.audioChunks ?? 0) > 0,
      draining: false,
      settled: false,
    };
    setActiveTurn(pending);
    messageCtx.player.beginTurn(
      () => {
        pending.playedAudio = true;
        request.onAudioStart?.();
      },
      () => {
        request.onAudioEnd?.();
      },
    );
    const onAbort = () => cancelTurn(request.turnId);
    pending.cleanup = () => request.signal?.removeEventListener("abort", onAbort);
    request.signal?.addEventListener("abort", onAbort, { once: true });
    for (const delta of matchedAuto.deltas) {
      pending.text += delta;
      request.onTextDelta(delta);
    }
    for (const chunk of matchedAuto.audio) {
      messageCtx.player.enqueuePcm16(chunk.pcm16, chunk.sampleRate);
    }
    if (matchedAuto.done !== undefined) {
      if (matchedAuto.done.transcript !== "") pending.transcript = matchedAuto.done.transcript;
      if (matchedAuto.done.text !== "") pending.text = matchedAuto.done.text;
      settleWsTurnDone(pending, messageCtx);
    }
  });
}

function httpVoiceTurns(base: string, player: StreamingPcmPlayer) {
  let active: { turnId: string; abort: AbortController } | undefined;
  return {
    cancel: (turnId?: string) => {
      if (active === undefined || (turnId !== undefined && active.turnId !== turnId)) return false;
      active.abort.abort();
      active = undefined;
      return true;
    },
    stream: async (request: UnifiedVoiceRequest): Promise<UnifiedVoiceOutcome> => {
      const abort = new AbortController();
      active = { turnId: request.turnId, abort };
      const forwardAbort = () => abort.abort();
      if (request.signal?.aborted) forwardAbort();
      else request.signal?.addEventListener("abort", forwardAbort, { once: true });
      try {
        return await streamUnifiedVoiceHttp(base, { ...request, signal: abort.signal, player: request.tts ? player : undefined });
      } finally {
        request.signal?.removeEventListener("abort", forwardAbort);
        if (active?.abort === abort) active = undefined;
      }
    },
  };
}

interface WsCommitHost {
  readonly streamHttp: (request: UnifiedVoiceRequest) => Promise<UnifiedVoiceOutcome>;
  readonly player: StreamingPcmPlayer;
  readonly sendJson: (payload: Record<string, unknown>) => boolean;
  readonly pushUplinkFrame: (frame: Uint8Array<ArrayBuffer>) => boolean;
  readonly setActiveWsTurn: (turn: PendingWsTurn | undefined) => void;
  readonly cancelActiveTurn: (turnId?: string) => void;
}

function armPendingWsTurn(
  host: Pick<WsCommitHost, "player" | "setActiveWsTurn" | "cancelActiveTurn">,
  pending: PendingWsTurn,
  request: Pick<UnifiedSpeakRequest, "turnId" | "signal" | "onAudioStart" | "onAudioEnd">,
): () => void {
  host.setActiveWsTurn(pending);
  host.player.beginTurn(
    () => {
      pending.playedAudio = true;
      request.onAudioStart?.();
    },
    () => {
      request.onAudioEnd?.();
    },
  );
  const onAbort = () => host.cancelActiveTurn(request.turnId);
  const cleanup = () => request.signal?.removeEventListener("abort", onAbort);
  pending.cleanup = cleanup;
  request.signal?.addEventListener("abort", onAbort, { once: true });
  return cleanup;
}

function startWsCommitTurn(
  host: WsCommitHost,
  request: UnifiedVoiceRequest & { readonly bufferedAudio?: () => Uint8Array<ArrayBuffer> },
): Promise<UnifiedVoiceOutcome> {
  const buffered = request.audioPcm16 ?? request.bufferedAudio?.();
  if (buffered !== undefined && buffered.byteLength > 0 && (request.text === undefined || request.text.trim() === "")) {
    for (let offset = 0; offset < buffered.byteLength; offset += VOICE_FRAME_BYTES) {
      if (!host.pushUplinkFrame(buffered.subarray(offset, Math.min(offset + VOICE_FRAME_BYTES, buffered.byteLength)))) {
        return Promise.reject(makeUnifiedError(undefined, "transport", "Voice upload interrupted"));
      }
    }
  }
  return new Promise<UnifiedVoiceOutcome>((resolve, reject) => {
    const hasText = request.text !== undefined && request.text.trim() !== "";
    const pending: PendingWsTurn = {
      turnId: request.turnId,
      tts: true,
      onTranscript: request.onTranscript,
      onTextDelta: request.onTextDelta,
      onTextDone: request.onTextDone,
      resolve,
      reject,
      awaitingTranscript: !hasText,
      transcript: request.text?.trim() ?? "",
      text: "",
      playedAudio: false,
      receivedAudio: false,
      draining: false,
      settled: false,
    };
    const cleanup = armPendingWsTurn(host, pending, request);
    const sent = host.sendJson({
      t: "commit",
      turnId: request.turnId,
      messages: request.messages,
      ...(hasText ? { text: request.text?.trim() } : {}),
      ...(request.voiceId === undefined ? {} : { voiceId: request.voiceId }),
      tts: true,
      ...(request.maxTokens === undefined ? {} : { maxTokens: request.maxTokens }),
    });
    if (!sent) {
      cleanup();
      pending.settled = true;
      host.setActiveWsTurn(undefined);
      void host.streamHttp({ ...request, audioPcm16: buffered }).then(resolve, reject);
    }
  });
}

function startWsSpeakTurn(
  host: Pick<WsCommitHost, "player" | "sendJson" | "setActiveWsTurn" | "cancelActiveTurn">,
  request: UnifiedSpeakRequest,
  trimmed: string,
): Promise<boolean> {
  return new Promise<boolean>((resolve, reject) => {
    const pending: PendingWsTurn = {
      turnId: request.turnId,
      tts: true,
      onTextDelta: () => undefined,
      resolve: (outcome) => resolve(outcome.playedAudio),
      reject,
      awaitingTranscript: false,
      transcript: "",
      text: trimmed,
      playedAudio: false,
      receivedAudio: false,
      draining: false,
      settled: false,
    };
    const cleanup = armPendingWsTurn(host, pending, request);
    const sent = host.sendJson({
      t: "speak",
      turnId: request.turnId,
      text: trimmed,
      ...(request.voiceId === undefined ? {} : { voiceId: request.voiceId }),
    });
    if (!sent) {
      pending.settled = true;
      host.setActiveWsTurn(undefined);
      cleanup();
      resolve(false);
    }
  });
}

function formatContextFrame(context: UnifiedContextRequest): Record<string, unknown> {
  return {
    t: "context",
    turnId: context.turnId,
    messages: context.messages,
    ...(context.voiceId === undefined ? {} : { voiceId: context.voiceId }),
    ...(context.tts === undefined ? {} : { tts: context.tts }),
    ...(context.maxTokens === undefined ? {} : { maxTokens: context.maxTokens }),
  };
}

const DEFAULT_RECONNECT_DELAYS_MS: readonly number[] = [500, 1_500, 4_000];

interface ReconnectScheduler {
  readonly markReady: () => void;
  readonly onDisconnect: (onRetry: () => void) => boolean;
  readonly clearTimer: () => void;
  readonly reset: () => void;
}

function createReconnectScheduler(clock: TurnClock | undefined, delays: readonly number[]): ReconnectScheduler {
  let everReady = false;
  let attempts = 0;
  let handle: unknown;
  const clearTimer = (): void => {
    if (handle === undefined) return;
    clock?.clear(handle);
    handle = undefined;
  };
  return {
    markReady: () => {
      clearTimer();
      everReady = true;
      attempts = 0;
    },
    onDisconnect: (onRetry) => {
      if (!everReady || attempts >= delays.length) return false;
      const delayMs = delays[attempts] ?? 500;
      attempts += 1;
      clearTimer();
      if (clock !== undefined) {
        handle = clock.set(() => {
          handle = undefined;
          onRetry();
        }, delayMs);
      }
      return true;
    },
    clearTimer,
    reset: () => {
      clearTimer();
      everReady = false;
      attempts = 0;
    },
  };
}

/**
 * Create a browser unified voice client over `/api/v1/alpha/voice/stream` (WS) and `/api/v1/alpha/voice/turn` (HTTP NDJSON).
 * Automatically falls back to HTTP NDJSON whenever the WebSocket is not ready or when `tts: false` (Local Voice + Cloud LLM),
 * and reconnects with bounded exponential backoff after transient post-ready disconnects.
 * @throws {never}
 */
export function createBrowserUnifiedVoice(base: string, options: BrowserUnifiedVoiceOptions = {}): BrowserUnifiedVoice {
  const player = options.sharedPlayer ?? new StreamingPcmPlayer();
  const reconnect = createReconnectScheduler(options.reconnectClock, options.reconnectDelaysMs ?? DEFAULT_RECONNECT_DELAYS_MS);
  let socket: WebSocket | undefined;
  let socketReady = false;
  let socketSpeak = false;
  let unavailable = false;
  let lastVoiceId: string | undefined;
  let outputSampleRate = VOICE_SAMPLE_RATE;
  const http = httpVoiceTurns(base, player);
  let activeWsTurn: PendingWsTurn | undefined;
  let pendingContext: UnifiedContextRequest | undefined;
  let autoBuffer: AutoCommittedBuffer | undefined;
  let closed = false;

  const sendJson = (payload: Record<string, unknown>): boolean => {
    if (socket === undefined || socket.readyState !== WebSocket.OPEN) return false;
    try {
      socket.send(JSON.stringify(payload));
      return true;
    } catch {
      return false;
    }
  };

  const sendContextPayload = (context: UnifiedContextRequest): boolean => sendJson(formatContextFrame(context));

  const failActiveWsTurn = (reason: unknown): void => {
    const turn = activeWsTurn;
    if (turn === undefined || turn.settled) return;
    turn.settled = true;
    activeWsTurn = undefined;
    turn.cleanup?.();
    player.stopNow();
    turn.reject(reason);
  };

  const messageCtx: WsMessageContext = {
    player,
    getSampleRate: () => outputSampleRate,
    setReady: (rate, canSpeak) => {
      reconnect.markReady();
      socketReady = true;
      socketSpeak = canSpeak === true;
      unavailable = false;
      if (rate !== undefined) outputSampleRate = rate;
      if (pendingContext !== undefined) sendContextPayload(pendingContext);
      options.onReady?.();
    },
    onSttInterim: options.onSttInterim,
    onSttFinal: options.onSttFinal,
    onSttResume: options.onSttResume,
    onSessionError: options.onSessionError,
    getActiveTurn: () => activeWsTurn,
    getArmedTurnId: () => pendingContext?.turnId,
    retireContext: (turnId) => {
      if (turnId === undefined || pendingContext?.turnId === turnId) pendingContext = undefined;
      if (turnId === undefined || autoBuffer?.turnId === turnId) autoBuffer = undefined;
    },
    getAutoBuffer: () => autoBuffer,
    beginAutoBuffer: (turnId, transcript) => {
      pendingContext = undefined;
      autoBuffer = { turnId, transcript, deltas: [], audio: [] };
    },
    clearActiveTurn: (turn) => {
      if (activeWsTurn === turn) activeWsTurn = undefined;
    },
    failActiveTurn: failActiveWsTurn,
  };

  const loseSocket = (ws: WebSocket, failedWrite = false): void => {
    if (socket !== ws || closed) return;
    const interrupted = failedWrite || activeWsTurn !== undefined || autoBuffer !== undefined;
    socket = undefined;
    socketReady = false;
    socketSpeak = false;
    pendingContext = undefined;
    autoBuffer = undefined;
    if (!reconnect.onDisconnect(() => connectSocket(lastVoiceId))) unavailable = true;
    failActiveWsTurn(makeUnifiedError(undefined, "transport", "Unified voice connection lost"));
    options.onSocketFallback?.(interrupted);
    if (ws.readyState <= WebSocket.OPEN) ws.close();
  };

  const attachSocket = (ws: WebSocket, voiceId?: string): void => {
    ws.binaryType = "arraybuffer";
    ws.onopen = () => {
      if (socket !== ws || closed) { ws.close(); return; }
      const sent = sendJson({
        t: "hello",
        sampleRate: VOICE_SAMPLE_RATE,
        inputSampleRate: VOICE_SAMPLE_RATE,
        tts: true,
        ...(voiceId === undefined ? {} : { voiceId }),
      });
      if (!sent) loseSocket(ws);
    };
    ws.onmessage = (event) => { if (socket === ws && !closed) handleWsServerMessage(event.data, messageCtx); };
    ws.onerror = () => loseSocket(ws);
    ws.onclose = () => loseSocket(ws);
  };

  const connectSocket = (voiceId?: string): void => {
    if (closed || unavailable || typeof WebSocket === "undefined") return;
    if (socket !== undefined && (socket.readyState === WebSocket.CONNECTING || socket.readyState === WebSocket.OPEN)) return;
    reconnect.clearTimer();
    if (voiceId !== undefined) lastVoiceId = voiceId;
    socketReady = false;
    socketSpeak = false;
    try {
      const ws = new WebSocket(`${unifiedSocketOrigin(base)}${ALPHA_VOICE_STREAM_PATH}`);
      socket = ws;
      attachSocket(ws, lastVoiceId);
    } catch {
      socket = undefined;
      socketReady = false;
      socketSpeak = false;
      unavailable = true;
      options.onSocketFallback?.(false);
    }
  };

  const sendContext = (context: UnifiedContextRequest): boolean => {
    if (closed || unavailable) return false;
    pendingContext = context;
    if (!socketReady || socket === undefined || socket.readyState !== WebSocket.OPEN) return false;
    return sendContextPayload(context);
  };

  const pushUplinkFrame = (pcm16Frame: Uint8Array<ArrayBuffer>): boolean => {
    const ws = socket;
    if (!socketReady || ws === undefined) return false;
    if (ws.readyState !== WebSocket.OPEN) {
      loseSocket(ws, true);
      return false;
    }
    try {
      ws.send(pcm16Frame);
      return true;
    } catch {
      loseSocket(ws, true);
      return false;
    }
  };

  const flushBufferedAudio = (ring: PcmRingBuffer): void => {
    if (!socketReady || socket === undefined || socket.readyState !== WebSocket.OPEN) return;
    ring.drainFrames(VOICE_FRAME_BYTES, (frame) => {
      pushUplinkFrame(frame);
    });
  };

  const cancelActiveTurn = (turnId?: string, discardAudio = true): void => {
    const cancelledHttp = http.cancel(turnId);
    if (turnId === undefined || pendingContext?.turnId === turnId) pendingContext = undefined;
    if (autoBuffer !== undefined && (turnId === undefined || autoBuffer.turnId === turnId)) {
      const target = autoBuffer.turnId;
      autoBuffer = undefined;
      sendJson({ t: "cancel", turnId: target, ...(discardAudio ? {} : { discardAudio: false }) });
    }
    if (activeWsTurn !== undefined && (turnId === undefined || activeWsTurn.turnId === turnId)) {
      const targetId = activeWsTurn.turnId;
      sendJson({ t: "cancel", turnId: targetId, ...(discardAudio ? {} : { discardAudio: false }) });
      failActiveWsTurn(makeUnifiedError(undefined, "cancelled", "Unified voice turn cancelled"));
      return;
    }
    if (turnId === undefined || cancelledHttp) player.stopNow();
  };

  const cancelAutoTurn = (): void => {
    if (autoBuffer === undefined) return;
    const target = autoBuffer.turnId;
    autoBuffer = undefined;
    if (pendingContext?.turnId === target) pendingContext = undefined;
    sendJson({ t: "cancel", turnId: target });
  };

  const canSpeakDirectly = (): boolean =>
    !closed && !unavailable && socketReady && socketSpeak && socket !== undefined && socket.readyState === WebSocket.OPEN;

  const speakText = (request: UnifiedSpeakRequest): Promise<boolean> => {
    if (!canSpeakDirectly()) return Promise.resolve(false);
    const trimmed = request.text.trim();
    if (trimmed === "") return Promise.resolve(false);
    if (request.signal?.aborted) return Promise.reject(makeUnifiedError(undefined, "cancelled", "Unified speech cancelled"));
    cancelActiveTurn();
    return startWsSpeakTurn({
      player,
      sendJson,
      setActiveWsTurn: (turn) => { activeWsTurn = turn; },
      cancelActiveTurn,
    }, request, trimmed);
  };

  const streamTurn = async (
    request: UnifiedVoiceRequest & { readonly bufferedAudio?: () => Uint8Array<ArrayBuffer> },
  ): Promise<UnifiedVoiceOutcome> => {
    const matchedAuto = request.tts && autoBuffer !== undefined && autoBuffer.turnId === request.turnId ? autoBuffer : undefined;
    if (matchedAuto !== undefined) {
      autoBuffer = undefined;
      pendingContext = undefined;
    } else {
      cancelActiveTurn();
    }
    if (request.signal?.aborted) {
      if (matchedAuto !== undefined) sendJson({ t: "cancel", turnId: matchedAuto.turnId });
      throw makeUnifiedError(undefined, "cancelled", "Unified voice turn cancelled");
    }

    if (matchedAuto !== undefined) {
      return adoptAutoCommittedTurn(request, matchedAuto, messageCtx, (turn) => { activeWsTurn = turn; }, cancelActiveTurn);
    }

    if (request.tts && socketReady && socket !== undefined && socket.readyState === WebSocket.OPEN) {
      pendingContext = undefined;
      return startWsCommitTurn({
        streamHttp: http.stream,
        player,
        sendJson,
        pushUplinkFrame,
        setActiveWsTurn: (turn) => { activeWsTurn = turn; },
        cancelActiveTurn,
      }, request);
    }

    const audioPcm16 = request.tts && (request.text === undefined || request.text.trim() === "")
      ? (request.audioPcm16 ?? request.bufferedAudio?.())
      : undefined;
    return http.stream({ ...request, audioPcm16 });
  };

  const closeWsQuietly = (ws: WebSocket | undefined, code?: number, reason?: string): void => {
    if (ws === undefined || ws.readyState > WebSocket.OPEN) return;
    try { ws.close(code, reason); } catch { return; }
  };

  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  const retireSession = (): void => {
    reconnect.reset();
    cancelActiveTurn();
    const ws = socket;
    socket = undefined;
    socketReady = false;
    socketSpeak = false;
    unavailable = false;
    outputSampleRate = VOICE_SAMPLE_RATE;
    closeWsQuietly(ws, 1000, "closed");
  };

  return {
    player,
    isSocketReady: () => socketReady,
    canSpeakDirectly,
    isUnavailable: () => unavailable,
    connectSocket,
    sendContext,
    pushUplinkFrame,
    flushBufferedAudio,
    streamTurn,
    speakText,
    cancelActiveTurn,
    cancelAutoTurn,
    setOutputMuted: (muted) => player.setMuted(muted),
    retireSession,
    close: async () => {
      closed = true;
      retireSession();
      await player.close();
    },
  };
}
