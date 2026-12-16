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
interface SpeechOnsetVadOptions {
  readonly requiredFrames?: number;
  readonly minRmsThreshold?: number;
  readonly floorMultiplier?: number;
}

/**
 * Adaptive speech-onset detector operating on 32 ms PCM16 frames from an AEC-filtered mic stream.
 * Requires sustained speech energy (default 4 consecutive frames ≈ 128 ms) within the human voice
 * zero-crossing band before triggering barge-in once per playback turn.
 */
export class SpeechOnsetVad {
  readonly #requiredFrames: number;
  readonly #minRmsThreshold: number;
  readonly #floorMultiplier: number;
  #noiseFloor = 0.008;
  #consecutiveActive = 0;
  #latched = false;

  /** @throws {never} */
  constructor(options: SpeechOnsetVadOptions = {}) {
    this.#requiredFrames = Math.max(1, options.requiredFrames ?? 4);
    this.#minRmsThreshold = options.minRmsThreshold ?? 0.022;
    this.#floorMultiplier = options.floorMultiplier ?? 2.8;
  }

  /** Reset consecutive-frame streak and latch when playback stops or a new playback turn starts. @throws {never} */
  reset(): void {
    this.#consecutiveActive = 0;
    this.#latched = false;
  }

  /**
   * Inspect one 32 ms PCM16 LE frame while `playbackActive` indicates whether Alpha is currently speaking.
   * Returns `true` on the exact frame where sustained voice onset crosses the barge-in threshold.
   * @throws {never}
   */
  observePcm16(frame: Uint8Array, playbackActive: boolean): boolean {
    const sampleCount = Math.floor(frame.byteLength / 2);
    if (sampleCount < 2) return false;
    const view = new DataView(frame.buffer, frame.byteOffset, sampleCount * 2);
    let sumSq = 0;
    let crossings = 0;
    let prev = view.getInt16(0, true);
    const firstNorm = prev / 32768;
    sumSq += firstNorm * firstNorm;
    for (let index = 1; index < sampleCount; index += 1) {
      const sample = view.getInt16(index * 2, true);
      if ((sample >= 0 && prev < 0) || (sample < 0 && prev >= 0)) crossings += 1;
      const norm = sample / 32768;
      sumSq += norm * norm;
      prev = sample;
    }
    const rms = Math.sqrt(sumSq / sampleCount);
    const zcr = crossings / (sampleCount - 1);
    const threshold = Math.max(this.#minRmsThreshold, this.#noiseFloor * this.#floorMultiplier);
    const speechLike = rms >= threshold && zcr >= 0.012 && zcr <= 0.42;

    if (!speechLike) {
      const alpha = rms < this.#noiseFloor ? 0.15 : 0.03;
      this.#noiseFloor = Math.max(0.004, Math.min(0.06, this.#noiseFloor * (1 - alpha) + rms * alpha));
      this.#consecutiveActive = 0;
      return false;
    }
    if (!playbackActive || this.#latched) return false;
    this.#consecutiveActive += 1;
    if (this.#consecutiveActive >= this.#requiredFrames) {
      this.#latched = true;
      return true;
    }
    return false;
  }
}

/**
 * Zero-gap Web Audio PCM16 queue that schedules back-to-back AudioBufferSourceNodes at
 * `Math.max(playhead, currentTime)` without artificial padding and stops in under 10 ms on barge-in.
 */
export class StreamingPcmPlayer {
  #context: AudioContext | undefined;
  #gain: GainNode | undefined;
  #playhead = 0;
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
    this.#onStart = onStart;
    this.#onEnd = onEnd;
    this.#drainResolve = undefined;
  }

  /** Mute or unmute playback gain immediately. @throws {never} */
  setMuted(muted: boolean): void {
    this.#muted = muted;
    if (this.#gain !== undefined) this.#gain.gain.value = muted ? 0 : 1;
  }

  /** Queue one mono Int16 LE PCM chunk for immediate, gapless playback. @throws {never} */
  enqueuePcm16(pcmBytes: Uint8Array, sampleRate: number = VOICE_SAMPLE_RATE): void {
    const sampleCount = Math.floor(pcmBytes.byteLength / 2);
    if (sampleCount === 0) return;
    const output = this.#ensureContext();
    if (output === undefined || this.#gain === undefined) return;
    const rate = sampleRate > 0 ? sampleRate : VOICE_SAMPLE_RATE;
    const buffer = output.createBuffer(1, sampleCount, rate);
    const channel = buffer.getChannelData(0);
    const view = new DataView(pcmBytes.buffer, pcmBytes.byteOffset, sampleCount * 2);
    for (let index = 0; index < sampleCount; index += 1) channel[index] = view.getInt16(index * 2, true) / 32768;

    const source = output.createBufferSource();
    source.buffer = buffer;
    source.connect(this.#gain);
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

  /** Cut audio immediately (<10 ms) by zeroing gain, stopping every queued source, and resetting the playhead. @throws {never} */
  stopNow(): void {
    this.#turnGen += 1;
    if (this.#gain !== undefined) this.#gain.gain.value = 0;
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
    if (this.#gain !== undefined) this.#gain.gain.value = this.#muted ? 0 : 1;
    this.#streamComplete = true;
    this.#finishTurn();
  }

  /** Stop all playback and release the underlying AudioContext. */
  async close(): Promise<void> {
    this.stopNow();
    const context = this.#context;
    this.#context = undefined;
    this.#gain = undefined;
    if (context !== undefined) await context.close().catch(() => undefined);
  }

  #ensureContext(): AudioContext | undefined {
    if (typeof AudioContext === "undefined") return undefined;
    if (this.#context === undefined) {
      const context = new AudioContext();
      const gain = context.createGain();
      gain.gain.value = this.#muted ? 0 : 1;
      gain.connect(context.destination);
      void context.resume?.().catch(() => undefined);
      this.#context = context;
      this.#gain = gain;
    } else if (this.#context.state === "suspended") {
      void this.#context.resume?.().catch(() => undefined);
    }
    return this.#context;
  }

  #finishTurn(): void {
    const wasStarted = this.#started;
    const end = this.#onEnd;
    const resolve = this.#drainResolve;
    this.#started = false;
    this.#onStart = undefined;
    this.#onEnd = undefined;
    this.#drainResolve = undefined;
    if (wasStarted) end?.();
    resolve?.();
  }
}
