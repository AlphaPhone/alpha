// spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"

/** Target uplink and default downlink PCM16 sample rate in Hertz. */
export const VOICE_SAMPLE_RATE = 16_000;

/** Samples per 32 ms PCM16 voice frame at 16 kHz. */
export const VOICE_FRAME_SAMPLES = 512;

/** Bytes per 32 ms mono PCM16 voice frame at 16 kHz. */
export const VOICE_FRAME_BYTES = VOICE_FRAME_SAMPLES * 2;

/** Maximum bounded ring-buffer capacity: 15 seconds of 16 kHz mono PCM16 (480 KB). */
const VOICE_RING_BUFFER_BYTES = VOICE_SAMPLE_RATE * 2 * 15;

/** Pre-roll PCM16 audio retained on voice-onset barge-in: 400 ms at 16 kHz mono (12.8 KB). */
export const BARGE_IN_PREROLL_BYTES = Math.floor(VOICE_SAMPLE_RATE * 2 * 0.4);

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
const AEC_WARMUP_MS = 160;
export const AEC_WARMUP_FRAMES = Math.ceil((AEC_WARMUP_MS * VOICE_SAMPLE_RATE) / (VOICE_FRAME_SAMPLES * 1000));

/** Elevated RMS threshold enforced during playback-onset AEC warmup so TTS transients do not self-trigger barge-in. */
const WARMUP_BARGE_IN_RMS = 0.18;

interface SpeechOnsetVadOptions {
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
