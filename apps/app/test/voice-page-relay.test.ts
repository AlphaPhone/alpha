// @vitest-environment happy-dom
// spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"; spec/app/voice/index.md, "The microphone opens for the current session only, and a microphone that cannot open fails the conversation"; spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
import { Effect, Fiber, Layer, ManagedRuntime, Stream } from "effect";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CLOUD_TURN_GAP_MS } from "../src/platform/turnGap.ts";
import { createBrowserUnifiedVoice, encodePcm16Base64, PcmFrameAssembler, SpeechOnsetVad, StreamingPcmPlayer, VOICE_BINARY_AUDIO_TAG, VOICE_FRAME_BYTES, VOICE_FRAME_SAMPLES, VOICE_SAMPLE_RATE } from "../src/platform/unifiedVoice.ts";
import { browserVoiceBridge, classifyVoiceFault, phoneVoiceBridge, type UnifiedTurnInput, type VoiceEvent, VoiceBridge, type VoicePreview } from "../src/platform/voice.vibe";
import { notifyLocalSharedPreference } from "../src/platform/sharedStore.vibe";
import { scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

/** The relay socket of the page's own server, as the browser opens it: ready on hello, and the relay's turn events the test sends. */
class RelaySocket extends EventTarget {
  static readonly CONNECTING = 0;
  static readonly OPEN = 1;
  static last: RelaySocket | undefined;
  static all: RelaySocket[] = [];
  static holdReady = false;
  static holdUnified = false;
  static failUnifiedCold = false;
  readonly sentFrames: Array<{ readonly t?: string; readonly id?: string; readonly turnId?: string; readonly text?: string; readonly discardAudio?: boolean }> = [];
  readonly sentBinary: Uint8Array[] = [];
  readonly wireLog: Array<string> = [];
  readyState = RelaySocket.CONNECTING;
  binaryType = "blob";
  onopen: ((event: Event) => void) | null = null;
  onmessage: ((event: MessageEvent) => void) | null = null;
  onerror: ((event: Event) => void) | null = null;
  onclose: ((event: Event) => void) | null = null;
  /** @throws {never} */
  constructor(readonly url: string) {
    super();
    if (!url.includes("/api/v1/alpha/voice/stream")) RelaySocket.last = this;
    RelaySocket.all.push(this);
    const isUnified = url.includes("/api/v1/alpha/voice/stream");
    if (isUnified && RelaySocket.failUnifiedCold) {
      void Promise.resolve().then(() => this.dropConnection());
      return;
    }
    const held = isUnified ? (RelaySocket.holdReady || RelaySocket.holdUnified) : RelaySocket.holdReady;
    if (!held) {
      void Promise.resolve().then(() => this.openNow());
    }
  }
  /** @throws {never} */
  static byUrl(fragment: string): RelaySocket | undefined {
    return [...RelaySocket.all].reverse().find((ws) => ws.url.includes(fragment));
  }
  /** @throws {never} */
  openNow() {
    if (this.readyState !== RelaySocket.CONNECTING) return;
    this.readyState = RelaySocket.OPEN;
    const event = new Event("open");
    this.dispatchEvent(event);
  }
  /** @throws {never} */
  markReady() {
    this.frame({ t: "ready", version: 1, sampleRate: VOICE_SAMPLE_RATE, channels: 1 });
  }
  /** @throws {never} */
  send(data: unknown) {
    if (typeof data !== "string") {
      if (data instanceof Uint8Array) this.sentBinary.push(data.slice());
      else if (ArrayBuffer.isView(data)) this.sentBinary.push(new Uint8Array(data.buffer, data.byteOffset, data.byteLength).slice());
      this.wireLog.push("binary");
      return;
    }
    const parsed = JSON.parse(data) as { t?: string; id?: string; turnId?: string; text?: string };
    this.sentFrames.push(parsed);
    this.wireLog.push(`json:${parsed.t ?? "unknown"}`);
    const held = this.url.includes("/api/v1/alpha/voice/stream") ? (RelaySocket.holdReady || RelaySocket.holdUnified) : RelaySocket.holdReady;
    if (parsed.t === "hello" && !held) {
      void Promise.resolve().then(() => this.markReady());
    }
  }
  /** @throws {never} */
  frame(frame: unknown) {
    const event = Object.assign(new Event("message"), { data: JSON.stringify(frame) }) as MessageEvent;
    this.dispatchEvent(event);
  }
  /** @throws {never} */
  binary(data: ArrayBuffer) {
    const event = Object.assign(new Event("message"), { data }) as MessageEvent;
    this.dispatchEvent(event);
  }
  /** @throws {never} */
  dropConnection() {
    this.readyState = 3;
    const event = new Event("close");
    this.dispatchEvent(event);
  }
  /** @throws {never} */
  close() {
    this.readyState = 3;
  }
}

interface ScheduledSource {
  readonly startedAt: number;
  readonly duration: number;
  stopped: boolean;
  onended: (() => void) | null;
}

/** The browser's audio graph with scheduling and instant-stop tracking for zero-gap playback and barge-in verification. */
class PageAudio {
  static sources: ScheduledSource[] = [];
  static autoFinishPlayback = true;
  readonly audioWorklet = { addModule: () => Promise.resolve() };
  readonly destination = {};
  readonly currentTime = 0;
  /** @throws {never} */
  createMediaStreamSource() { return { connect: () => undefined }; }
  /** @throws {never} */
  createGain() { return { gain: { value: 1 }, connect: () => undefined }; }
  /** @throws {never} */
  createBuffer(_channels: number, length: number, sampleRate: number) {
    const channel = new Float32Array(length);
    return {
      duration: length / sampleRate,
      getChannelData: () => channel,
      copyToChannel: (src: Float32Array) => { channel.set(src.subarray(0, length)); },
    };
  }
  /** @throws {never} */
  createBufferSource() {
    let buffer: { readonly duration: number } | null = null;
    const record: ScheduledSource = { startedAt: 0, duration: 0, stopped: false, onended: null };
    const source = {
      get buffer() { return buffer; },
      set buffer(next: { readonly duration: number } | null) { buffer = next; },
      get onended() { return record.onended; },
      set onended(fn: (() => void) | null) { record.onended = fn; },
      connect: () => undefined,
      disconnect: () => undefined,
      start: (when = 0) => {
        Object.assign(record, { startedAt: when, duration: buffer?.duration ?? 0 });
        PageAudio.sources.push(record);
        if (PageAudio.autoFinishPlayback) {
          void Promise.resolve().then(() => {
            if (!record.stopped) record.onended?.();
          });
        }
      },
      stop: () => { record.stopped = true; },
    };
    return source;
  }
  /** @throws {never} */
  resume() { return Promise.resolve(); }
  /** @throws {never} */
  close() { return Promise.resolve(); }
}

/** The uplink worklet the page's relay feeds the microphone through, exposing its message handler for frame injection. */
class PageUplink {
  static last: PageUplink | undefined;
  readonly port: { onmessage: ((event: MessageEvent<{ pcm: Float32Array; sampleRate: number }>) => void) | null } = { onmessage: null };
  /** @throws {never} */
  constructor() {
    PageUplink.last = this;
  }
  /** @throws {never} */
  pushFrame(pcm: Float32Array, sampleRate = VOICE_SAMPLE_RATE) {
    this.port.onmessage?.({ data: { pcm, sampleRate } } as MessageEvent<{ pcm: Float32Array; sampleRate: number }>);
  }
}

const track = { readyState: "live", stop: () => undefined, getSettings: () => ({ echoCancellation: true }) };
const devices = Object.getOwnPropertyDescriptor(navigator, "mediaDevices");
let fetchOverride: ((url: string, init?: RequestInit) => Promise<Response>) | undefined;

function speechToneFrame(amplitude = 0.4, frequencyHz = 440): Float32Array {
  const frame = new Float32Array(VOICE_FRAME_SAMPLES);
  for (let i = 0; i < frame.length; i += 1) {
    frame[i] = amplitude * Math.sin((2 * Math.PI * frequencyHz * i) / VOICE_SAMPLE_RATE);
  }
  return frame;
}

function silenceFrame(amplitude = 0.001): Float32Array {
  return new Float32Array(VOICE_FRAME_SAMPLES).fill(amplitude);
}

function binaryAudioFrame(turnId: string, pcm: Uint8Array): ArrayBuffer {
  const idBytes = new TextEncoder().encode(turnId);
  const frame = new Uint8Array(2 + idBytes.length + pcm.byteLength);
  frame[0] = VOICE_BINARY_AUDIO_TAG;
  frame[1] = idBytes.length;
  frame.set(idBytes, 2);
  frame.set(pcm, 2 + idBytes.length);
  return frame.buffer;
}

function ndjsonResponse(lines: readonly string[]): Response {
  const encoder = new TextEncoder();
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      for (const line of lines) controller.enqueue(encoder.encode(`${line}\n`));
      controller.close();
    },
  });
  return new Response(stream, { status: 200, headers: { "content-type": "application/x-ndjson" } });
}

beforeEach(() => {
  RelaySocket.holdReady = false;
  RelaySocket.holdUnified = false;
  RelaySocket.failUnifiedCold = false;
  RelaySocket.all = [];
  PageAudio.sources = [];
  PageAudio.autoFinishPlayback = true;
  PageUplink.last = undefined;
  fetchOverride = undefined;
  document.head.append(Object.assign(document.createElement("meta"), { name: "alpha-cloud-speech", content: "/cloud" }));
  Object.defineProperty(navigator, "mediaDevices", { configurable: true, value: { getUserMedia: () => Promise.resolve({ getTracks: () => [track], getAudioTracks: () => [track] }) } });
  vi.stubGlobal("WebSocket", RelaySocket);
  vi.stubGlobal("AudioContext", PageAudio);
  vi.stubGlobal("AudioWorkletNode", PageUplink);
  vi.stubGlobal("fetch", (url: string, init?: RequestInit) => {
    if (fetchOverride !== undefined) return fetchOverride(url, init);
    return Promise.resolve(Response.json(
      url.endsWith("/consent") ? { consentNonce: "nonce-1" } : url.endsWith("/session") ? { version: 1, sessionId: "relay-1", token: "token-1" } : {},
    ));
  });
});

const opened: Array<ManagedRuntime.ManagedRuntime<VoiceBridge, never>> = [];
afterEach(async () => {
  for (const runtime of opened.splice(0)) await runtime.dispose();
  vi.unstubAllGlobals();
  RelaySocket.last = undefined;
  RelaySocket.all = [];
  RelaySocket.holdReady = false;
  RelaySocket.holdUnified = false;
  RelaySocket.failUnifiedCold = false;
  PageUplink.last = undefined;
  PageAudio.sources = [];
  fetchOverride = undefined;
  document.head.querySelectorAll('meta[name="alpha-cloud-speech"]').forEach((meta) => meta.remove());
  if (devices) Object.defineProperty(navigator, "mediaDevices", devices);
  else Reflect.deleteProperty(navigator, "mediaDevices");
});

const pause = (ms: number) => Effect.runPromise(Effect.sleep(ms));

async function waitForSocket(fragment: string): Promise<RelaySocket> {
  for (let attempt = 0; attempt < 24; attempt += 1) {
    const socket = RelaySocket.byUrl(fragment);
    if (socket !== undefined) return socket;
    await pause(0);
  }
  const socket = RelaySocket.byUrl(fragment);
  if (socket === undefined) throw new Error(`expected socket matching ${fragment}`);
  return socket;
}

/** The relay's turn events for what the owner says, on the socket the page opened. */
const relay = {
  speechStarts: () => RelaySocket.last?.frame({ t: "stt", event: { type: "start-of-turn" } }),
  speechEnds: (transcript: string) => RelaySocket.last?.frame({ t: "stt", event: { type: "end-of-turn", transcript } }),
};

async function attachBridgeEvents<R, E>(runtime: ManagedRuntime.ManagedRuntime<R, E>) {
  const events: VoiceEvent[] = [];
  const bridge = await runtime.runPromise(Effect.map(VoiceBridge, (service) => service) as Effect.Effect<VoiceBridge.Shape, never, R>);
  const fiber = runtime.runFork(Stream.runForEach(bridge.events, (event) => Effect.sync(() => void events.push(event))));
  await pause(0);
  return { bridge, events, fiber };
}

/** The page's voice bridge over its own relay, and every turn it sends from now on. */
async function pageBridge() {
  const runtime = ManagedRuntime.make(browserVoiceBridge);
  let sessionToStop = 1;
  opened.push(runtime);
  const { bridge, events, fiber } = await attachBridgeEvents(runtime);
  const run = <A>(work: Effect.Effect<A, unknown, unknown>) => runtime.runPromise(work as Effect.Effect<A>);
  return {
    events: () => events,
    sent: () => events.flatMap((event) => event.kind === "speechEnd" ? [event.text] : []),
    openMic: (session: number, preview?: VoicePreview) => {
      sessionToStop = session;
      return run(bridge.openMic(session, true, preview));
    },
    shut: (session: number) => run(bridge.shut(session)),
    closeMic: (session: number, keep: boolean, immediate?: boolean) => run(bridge.closeMic(session, keep, immediate)),
    flushTurn: (session: number) => run(bridge.flushTurn?.(session) ?? Effect.void),
    hasBufferedAudio: (session: number) => bridge.hasBufferedAudio?.(session) ?? false,
    armUnifiedContext: (session: number, turnId: string) => run(bridge.armUnifiedContext!(session, { turnId, messages: [], tts: true })),
    streamUnifiedTurn: (input: UnifiedTurnInput) => run(bridge.streamUnifiedTurn!(input)),
    playSentence: (session: number, turn: number, text: string) => run(bridge.playSentence(session, turn, text, false)),
    playCue: (session: number, turn: number, text: string, started?: () => void) => run(bridge.playCue(session, turn, text, started ?? (() => undefined))),
    hush: (turn: number) => run(bridge.hush(turn)),
    stop: async () => {
      await run(bridge.shut(sessionToStop));
      await runtime.runPromise(Fiber.interrupt(fiber));
    },
  };
}

describe("Talk in a page over its own relay (spec/app/voice/index.md, \"Story: Hold a spoken conversation\")", () => {
  const asked = "What is on my calendar tomorrow?";

  async function expectErrorAndStop(page: Awaited<ReturnType<typeof pageBridge>>) {
    expect(page.events().filter(event => event.kind === "ended")).toMatchObject([{ session: 1, reason: "error" }]);
    await page.stop();
  }

  async function expectSentOnce(page: Awaited<ReturnType<typeof pageBridge>>, extraWaitMs = 0) {
    expect(page.sent()).toEqual([]);
    await pause(CLOUD_TURN_GAP_MS + extraWaitMs);
    expect(page.sent()).toEqual([asked]);
    await pause(CLOUD_TURN_GAP_MS);
    expect(page.sent()).toEqual([asked]);
    await page.stop();
  }

  async function speakAndCloseInGap(keep: boolean) {
    RelaySocket.failUnifiedCold = true;
    const page = await pageBridge();
    await page.openMic(1);
    await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);
    relay.speechStarts();
    relay.speechEnds(asked);
    await pause(60);
    await page.closeMic(1, keep);
    return page;
  }

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"
  it("closing with keep=true (non-immediate) within the gap still sends the finished sentence once when the gap ends", async () => {
    const page = await speakAndCloseInGap(true);
    await expectSentOnce(page);
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"
  it("Mute and then Unmute within the gap drop the page's finished sentence, so nothing is sent", async () => {
    const page = await speakAndCloseInGap(false);
    await pause(30);
    await page.openMic(1);
    await pause(CLOUD_TURN_GAP_MS * 2);
    expect(page.sent()).toEqual([]);
    await page.stop();
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"
  it("closing with keep=true while the owner is still speaking keeps what the page heard, and sends it once when the gap after its final ends", async () => {
    RelaySocket.failUnifiedCold = true;
    const page = await pageBridge();
    await page.openMic(1);
    await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);
    relay.speechStarts();
    await pause(30);
    const closing = page.closeMic(1, true);
    await pause(0);
    relay.speechEnds(asked);
    await closing;
    await expectSentOnce(page, 50);
  });

  // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
  it("flushTurn and immediate closeMic flush held speech with zero TurnGap wait", async () => {
    RelaySocket.failUnifiedCold = true;
    const page = await pageBridge();
    await page.openMic(1);
    await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);
    relay.speechStarts();
    relay.speechEnds(asked);
    await page.flushTurn(1);
    await page.closeMic(1, true, true);
    await pause(0);
    expect(page.sent()).toEqual([asked]);
    await page.stop();
  });

  // spec/app/voice/index.md, "Alpha's reply is spoken a sentence at a time, sentences streamed before the reply is complete included, and only for the current turn"
  it("scopes page hush to the active playback turn and cancels all concurrent speech on that turn", async () => {
    const page = await pageBridge();
    await page.openMic(1);
    expect(RelaySocket.byUrl("/api/v1/voice/speech/ws")).toBeUndefined();

    const turnTwo = page.playSentence(1, 2, "Turn two reply.");
    const socket = await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);
    const turnTwoId = socket.sentFrames.find((frame) => frame.t === "tts" && frame.text === "Turn two reply.")?.id;
    expect(turnTwoId).toBeDefined();

    await page.hush(1);
    await pause(0);
    expect(socket.sentFrames.filter((frame) => frame.t === "cancel")).toEqual([]);

    await page.hush(2);
    await turnTwo.catch(() => undefined);
    expect(socket.sentFrames.filter((frame) => frame.t === "cancel").map((frame) => frame.id)).toEqual([turnTwoId]);

    const cue = page.playCue(1, 3, "Checking.");
    const reply = page.playSentence(1, 3, "Done.");
    await pause(0);
    const turnThreeIds = socket.sentFrames
      .filter((frame) => frame.t === "tts" && (frame.text === "Checking." || frame.text === "Done."))
      .map((frame) => frame.id);
    expect(turnThreeIds.length).toBe(2);

    await page.hush(3);
    await Promise.allSettled([cue, reply]);
    const cancelled = socket.sentFrames.filter((frame) => frame.t === "cancel").map((frame) => frame.id);
    expect(cancelled).toEqual(expect.arrayContaining(turnThreeIds));
    await page.stop();
  });

  // spec/app/voice/index.md, "The microphone opens for the current session only, and a microphone that cannot open fails the conversation"
  it("opens the microphone immediately before Cloud WS readiness, ring-buffers 32 ms PCM16 frames FIFO, flushes on ready, and falls back on cold pre-ready drop", async () => {
    RelaySocket.holdReady = true;
    const page = await pageBridge();
    const duplex = await page.openMic(1);
    expect(duplex).toBe(true);
    expect(PageUplink.last).toBeDefined();

    const frameA = new Float32Array(VOICE_FRAME_SAMPLES).fill(0.25);
    const frameB = new Float32Array(VOICE_FRAME_SAMPLES).fill(0.5);
    PageUplink.last?.pushFrame(frameA);
    PageUplink.last?.pushFrame(frameB);
    expect(page.hasBufferedAudio(1)).toBe(true);

    const unified = await waitForSocket("/api/v1/alpha/voice/stream");
    expect(RelaySocket.byUrl("/api/v1/voice/speech/ws")).toBeUndefined();
    expect(unified.readyState).toBe(RelaySocket.CONNECTING);
    expect(unified.sentBinary.length).toBe(0);

    unified.openNow();
    expect(unified.sentFrames.some((frame) => frame.t === "hello")).toBe(true);
    unified.markReady();
    expect(unified.sentBinary.length).toBe(2);
    const sentA = unified.sentBinary[0];
    const sentB = unified.sentBinary[1];
    expect(sentA?.byteLength).toBe(VOICE_FRAME_BYTES);
    expect(sentB?.byteLength).toBe(VOICE_FRAME_BYTES);
    if (sentA === undefined || sentB === undefined) throw new Error("expected two flushed binary frames");
    const firstSampleA = new DataView(sentA.buffer).getInt16(0, true);
    const firstSampleB = new DataView(sentB.buffer).getInt16(0, true);
    expect(firstSampleB).toBeGreaterThan(firstSampleA);
    await page.stop();

    const page2 = await pageBridge();
    await page2.openMic(2);
    PageUplink.last?.pushFrame(frameA);
    const unified2 = await waitForSocket("/api/v1/alpha/voice/stream");
    unified2.dropConnection();
    const legacyFallback = await waitForSocket("/api/v1/voice/speech/ws");
    expect(legacyFallback.readyState).toBe(RelaySocket.CONNECTING);
    legacyFallback.dropConnection();
    await pause(0);
    expect(page2.events().some((event) => event.kind === "ended" && event.session === 2)).toBe(true);
    await page2.stop();
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"
  it("streams unified full-duplex WS (llm_delta first + zero-gap binary PCM16), HTTP NDJSON fallback (Cloud Voice + Local Voice tts=false), and 404 fallback", async () => {
    const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
    new DataView(pcmChunk.buffer).setInt16(0, 4096, true);
    const pcmBase64 = encodePcm16Base64(pcmChunk);
    const requests: Array<Record<string, unknown>> = [];
    let statusOverride = 200;

    fetchOverride = (url, init) => {
      if (url.endsWith("/consent")) return Promise.resolve(Response.json({ consentNonce: "nonce-1" }));
      if (url.endsWith("/session")) return Promise.resolve(Response.json({ version: 1, sessionId: "relay-1", token: "token-1" }));
      if (url.endsWith("/api/v1/alpha/voice/turn")) {
        const body = typeof init?.body === "string" ? (JSON.parse(init.body) as Record<string, unknown>) : {};
        requests.push(body);
        if (statusOverride !== 200) return Promise.resolve(new Response("Not found", { status: statusOverride }));
        const turnId = typeof body.turnId === "string" ? body.turnId : "t-1";
        const withTts = body.tts === true;
        const lines = [
          ...(body.audio !== undefined ? [JSON.stringify({ t: "transcript", turnId, text: "Check my inbox", ms: 20 })] : []),
          JSON.stringify({ t: "llm_delta", turnId, delta: "You have " }),
          JSON.stringify({ t: "llm_delta", turnId, delta: "two messages." }),
          ...(withTts ? [
            JSON.stringify({ t: "audio_chunk", turnId, seq: 0, pcm16Base64: pcmBase64, sampleRate: VOICE_SAMPLE_RATE }),
            JSON.stringify({ t: "audio_chunk", turnId, seq: 1, pcm16Base64: pcmBase64, sampleRate: VOICE_SAMPLE_RATE }),
          ] : []),
          JSON.stringify({ t: "done", turnId, transcript: "Check my inbox", text: "You have two messages.", audioChunks: withTts ? 2 : 0 }),
        ];
        return Promise.resolve(ndjsonResponse(lines));
      }
      return Promise.resolve(Response.json({}));
    };

    const page = await pageBridge();
    await page.openMic(1);
    await pause(10);
    const unifiedWs = RelaySocket.byUrl("/api/v1/alpha/voice/stream");
    expect(unifiedWs).toBeDefined();

    const wsOrder: string[] = [];
    const wsTurn = page.streamUnifiedTurn({
      session: 1,
      turn: 1,
      turnId: "turn-ws-1",
      text: "Hello Alpha",
      messages: [],
      tts: true,
      onTextDelta: (delta) => wsOrder.push(`delta:${delta}`),
      onAudioStart: () => wsOrder.push("audioStart"),
      onAudioEnd: () => wsOrder.push("audioEnd"),
    });
    await pause(0);
    expect(unifiedWs?.sentFrames.some((frame) => frame.t === "commit" && frame.turnId === "turn-ws-1")).toBe(true);
    unifiedWs?.frame({ t: "llm_delta", turnId: "turn-ws-1", delta: "Hi there." });
    unifiedWs?.binary(binaryAudioFrame("turn-ws-1", pcmChunk));
    unifiedWs?.frame({ t: "turn_done", turnId: "turn-ws-1", transcript: "Hello Alpha", text: "Hi there.", audioChunks: 1 });
    expect(await wsTurn).toEqual({ transcript: "Hello Alpha", text: "Hi there.", playedAudio: true });
    expect(wsOrder.indexOf("delta:Hi there.")).toBeLessThan(wsOrder.indexOf("audioStart"));

    unifiedWs?.dropConnection();
    PageAudio.sources = [];
    PageUplink.last?.pushFrame(speechToneFrame(0.3));
    const order: string[] = [];
    const cloudOutcome = await page.streamUnifiedTurn({
      session: 1,
      turn: 2,
      turnId: "turn-cloud-2",
      messages: [],
      tts: true,
      onTranscript: (text) => order.push(`transcript:${text}`),
      onTextDelta: (delta) => order.push(`delta:${delta}`),
      onAudioStart: () => order.push("audioStart"),
      onAudioEnd: () => order.push("audioEnd"),
    });
    expect(cloudOutcome).toEqual({ transcript: "Check my inbox", text: "You have two messages.", playedAudio: true });
    expect(order.indexOf("delta:You have ")).toBeLessThan(order.indexOf("audioStart"));
    expect(requests[0]?.audio).toBeDefined();
    expect(PageAudio.sources.length).toBe(2);
    const firstSource = PageAudio.sources[0];
    expect(firstSource?.startedAt).toBe(0);
    if (firstSource === undefined) throw new Error("expected first scheduled audio source");
    expect(PageAudio.sources[1]?.startedAt).toBeCloseTo(firstSource.duration, 5);

    const localDeltas: string[] = [];
    const localOutcome = await page.streamUnifiedTurn({
      session: 1,
      turn: 3,
      turnId: "turn-local-3",
      text: "Check my inbox",
      messages: [],
      tts: false,
      onTextDelta: (delta) => localDeltas.push(delta),
    });
    expect(localOutcome).toEqual({ transcript: "Check my inbox", text: "You have two messages.", playedAudio: false });
    expect(localDeltas).toEqual(["You have ", "two messages."]);
    expect(requests[1]?.tts).toBe(false);

    statusOverride = 404;
    const fallbackOutcome = await page.streamUnifiedTurn({
      session: 1,
      turn: 4,
      turnId: "turn-fallback-4",
      text: "Fallback turn",
      messages: [],
      tts: false,
      onTextDelta: () => undefined,
    });
    expect(fallbackOutcome.fallbackToAgent).toBe(true);
    await page.stop();
  });

  // spec/app/voice/index.md, "The microphone opens for the current session only, and a microphone that cannot open fails the conversation"
  it("resamples 128-sample 48 kHz AudioWorklet blocks without dropping fractional samples across block boundaries", () => {
    const assembler = new PcmFrameAssembler(VOICE_FRAME_BYTES, VOICE_SAMPLE_RATE);
    const frames: Uint8Array[] = [];
    const block = new Float32Array(128).fill(0.25);
    for (let i = 0; i < 36; i += 1) {
      assembler.pushFloat32(block, 48_000, (frame) => frames.push(frame));
    }
    expect(frames.length).toBe(3);
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("triggers VoiceDetected barge-in on sustained speech over playback, cuts audio immediately, retains pre-roll, and ignores brief clicks", async () => {
    PageAudio.autoFinishPlayback = false;
    const page = await pageBridge();
    await page.openMic(1);

    const playing = page.playSentence(1, 1, "Once there was a lighthouse on a rocky coast.");
    const unifiedWs = await waitForSocket("/api/v1/alpha/voice/stream");
    const socket = await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);
    const utteranceId = socket.sentFrames.find((frame) => frame.t === "tts")?.id;
    expect(typeof utteranceId).toBe("string");
    const idBytes = new TextEncoder().encode(typeof utteranceId === "string" ? utteranceId : "");
    const binaryDownlink = new Uint8Array(2 + idBytes.length + VOICE_FRAME_BYTES);
    binaryDownlink[0] = 1;
    binaryDownlink[1] = idBytes.length;
    binaryDownlink.set(idBytes, 2);
    socket.dispatchEvent(Object.assign(new Event("message"), { data: binaryDownlink.buffer }));
    expect(PageAudio.sources.length).toBe(1);
    expect(PageAudio.sources[0]?.stopped).toBe(false);

    PageUplink.last?.pushFrame(silenceFrame());
    PageUplink.last?.pushFrame(speechToneFrame(0.45));
    PageUplink.last?.pushFrame(silenceFrame());
    expect(page.events().some((event) => event.kind === "bargeIn")).toBe(false);
    expect(PageAudio.sources[0]?.stopped).toBe(false);

    const binaryBefore = unifiedWs.sentBinary.length;
    for (let i = 0; i < 4; i += 1) PageUplink.last?.pushFrame(speechToneFrame(0.45));
    await pause(0);
    expect(PageAudio.sources[0]?.stopped).toBe(true);
    expect(socket.sentFrames.some((frame) => frame.t === "cancel" && frame.id === utteranceId)).toBe(true);
    expect(unifiedWs.sentBinary.length).toBeGreaterThan(binaryBefore);
    expect(page.events()).toContainEqual({ kind: "bargeIn", session: 1, heard: "VoiceDetected" });

    await page.hush(1);
    await Promise.allSettled([playing]);
    await page.stop();
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"; spec/app/voice/index.md, "A turn Cloud refuses because the account is out of funds ends voice quietly, as Stop does"
  it("a delayed cancel for a previous turn leaves the current HTTP fallback running", async () => {
    const signals: AbortSignal[] = [];
    fetchOverride = (_url, options) => {
      if (options?.signal) signals.push(options.signal);
      return Promise.resolve(new Response([
        '{"t":"error","turnId":"retired","code":"insufficient_credits"}',
        '{"t":"done","turnId":"fresh","text":"New answer"}',
      ].join("\n"), { status: 200 }));
    };
    const client = createBrowserUnifiedVoice("https://voice.test");
    try {
      const reply = client.streamTurn({ turnId: "fresh", messages: [], tts: false, text: "Latest draft", onTextDelta: () => undefined });
      client.cancelActiveTurn("retired");
      expect(signals[0]?.aborted).toBe(false);
      expect((await reply).text).toBe("New answer");
    } finally {
      await client.close();
    }
  });

  it("a cancelled HTTP stream cannot publish a transcript over the replacement draft", async () => {
    let cancelled = false;
    const pending = new ReadableStream<Uint8Array>({ cancel: () => { cancelled = true; } });
    fetchOverride = (_url, options) => {
      if (typeof options?.body !== "string") throw new Error("Expected a JSON voice request");
      const body: unknown = JSON.parse(options.body);
      if (!body || typeof body !== "object" || !("turnId" in body)) throw new Error("Missing voice turn");
      expect(["retired", "fresh"]).toContain(body.turnId);
      return Promise.resolve(new Response(body.turnId === "retired" ? pending : '{"t":"transcript","text":"New draft"}\n'));
    };
    const client = createBrowserUnifiedVoice("https://voice.test");
    const transcripts: string[] = [];
    const send = (turnId: string) => client.streamTurn({
      turnId, messages: [], tts: false, text: "Ready",
      onTranscript: (text) => transcripts.push(text), onTextDelta: () => undefined,
    });
    try {
      const old = send("retired").catch((error: unknown) => error);
      await pause(0);
      await send("fresh");
      expect(await old).toBeInstanceOf(Error);
      expect(cancelled).toBe(true);
      expect(transcripts).toEqual(["New draft"]);
    } finally {
      await client.close();
    }
  });

  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it.each([true, false])("keeps the current page connection but retires callbacks on replacement (explicit Stop %s)", async (stop) => {
    const page = await pageBridge();
    await page.openMic(1);
    const path = "/api/v1/alpha/voice/stream";
    const old = await waitForSocket(path);
    await pause(0);
    await page.closeMic(1, false);
    await page.openMic(1);
    expect(RelaySocket.byUrl(path)).toBe(old);
    expect(await page.armUnifiedContext(1, "reused")).toBe(true);
    if (stop) expect(await page.shut(1)).toBe(true);
    await page.openMic(2);
    const next = await waitForSocket(path);
    await pause(0);
    expect(next).not.toBe(old);
    expect(old.readyState).toBe(3);
    expect(next.sentFrames.some((frame) => frame.t === "context")).toBe(false);
    expect(await page.armUnifiedContext(2, "reused")).toBe(true);
    const before = page.events().length;
    old.frame({ t: "stt_final", turnId: "reused", text: "Old draft", endOfTurn: true, autoCommitted: true });
    old.frame({ t: "error", code: "insufficient_credits" });
    old.dropConnection();
    PageUplink.last?.pushFrame(speechToneFrame(0.25));
    expect(page.hasBufferedAudio(2)).toBe(true);
    await page.closeMic(1, false);
    expect(await page.shut(1)).toBe(true);
    expect(page.hasBufferedAudio(2)).toBe(true);
    await expect(page.streamUnifiedTurn({
      session: 1, turnId: "reused", messages: [], tts: true, onTextDelta: () => undefined,
    })).rejects.toBeDefined();
    await pause(0);
    expect(page.events().slice(before).some((event) => event.kind === "ended" || event.kind === "speechEnd")).toBe(false);
    expect(next.readyState).toBe(RelaySocket.OPEN);
    next.frame({ t: "stt_final", turnId: "reused", text: "Current draft", endOfTurn: true, autoCommitted: true });
    await pause(0);
    expect(page.sent()).toEqual(["Current draft"]);
    next.frame({ t: "error", code: "insufficient_credits" });
    await pause(0);
    expect(page.events().filter((event) => event.kind === "ended")).toEqual([
      expect.objectContaining({ session: 2, reason: "insufficient_credits" }),
    ]);
    await page.stop();
    expect(next.readyState).toBe(3);
  });

  it("adopts 0-RTT auto-committed browser turns without duplicate commit, survives rapid barge-in cascades, and surfaces idle insufficient_credits", async () => {
    PageAudio.autoFinishPlayback = false;
    const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
    new DataView(pcmChunk.buffer).setInt16(0, 5000, true);
    const page = await pageBridge();
    await page.openMic(1);
    const unifiedWs = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);

    expect(await page.armUnifiedContext(1, "auto-turn-1")).toBe(true);
    expect(unifiedWs.sentFrames.some((frame) => frame.t === "context" && frame.turnId === "auto-turn-1")).toBe(true);

    unifiedWs.frame({ t: "stt_final", text: "Retired draft", turnId: "retired", endOfTurn: true, autoCommitted: true });
    unifiedWs.frame({ t: "error", code: "insufficient_credits", turnId: "retired" });
    unifiedWs.frame({ t: "stt_final", text: "Hello Alpha", turnId: "auto-turn-1", endOfTurn: true, autoCommitted: true });
    unifiedWs.frame({ t: "llm_delta", turnId: "auto-turn-1", delta: "Hey there." });
    unifiedWs.binary(binaryAudioFrame("auto-turn-1", pcmChunk));
    unifiedWs.frame({ t: "turn_done", turnId: "auto-turn-1", transcript: "Hello Alpha", text: "Hey there.", audioChunks: 1 });
    await pause(0);
    expect(page.sent()).toEqual(["Hello Alpha"]);
    expect(page.events()).toContainEqual({ kind: "speechEnd", session: 1, text: "Hello Alpha", turnId: "auto-turn-1", autoCommitted: true });

    PageAudio.autoFinishPlayback = true;
    const commitsBefore = unifiedWs.sentFrames.filter((frame) => frame.t === "commit").length;
    const adoptedDeltas: string[] = [];
    const adopted = await page.streamUnifiedTurn({
      session: 1,
      turn: 1,
      turnId: "auto-turn-1",
      text: "Hello Alpha",
      messages: [],
      tts: true,
      onTextDelta: (delta) => adoptedDeltas.push(delta),
    });
    expect(adopted).toEqual({ transcript: "Hello Alpha", text: "Hey there.", playedAudio: true });
    expect(adoptedDeltas).toEqual(["Hey there."]);
    expect(unifiedWs.sentFrames.filter((frame) => frame.t === "commit").length).toBe(commitsBefore);

    PageAudio.autoFinishPlayback = false;
    for (const turnId of ["cascade-1", "cascade-2"]) {
      const active = page.streamUnifiedTurn({
        session: 1,
        turn: turnId === "cascade-1" ? 2 : 3,
        turnId,
        text: `Prompt ${turnId}`,
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      }).catch((err: unknown) => err);
      await pause(0);
      unifiedWs.binary(binaryAudioFrame(turnId, pcmChunk));
      for (let i = 0; i < 4; i += 1) PageUplink.last?.pushFrame(speechToneFrame(0.45));
      await pause(0);
      expect(await active).toBeInstanceOf(Error);
    }
    PageAudio.autoFinishPlayback = true;
    const finalTurn = page.streamUnifiedTurn({
      session: 1,
      turn: 4,
      turnId: "cascade-3",
      text: "Final prompt",
      messages: [],
      tts: true,
      onTextDelta: () => undefined,
    });
    await pause(0);
    unifiedWs.frame({ t: "error", turnId: "cascade-1", code: "insufficient_credits" });
    unifiedWs.frame({ t: "stt_final", text: "Cancelled draft", turnId: "cascade-2", endOfTurn: true });
    unifiedWs.frame({ t: "llm_delta", turnId: "cascade-3", delta: "All clear." });
    unifiedWs.binary(binaryAudioFrame("cascade-3", pcmChunk));
    unifiedWs.frame({ t: "turn_done", turnId: "cascade-3", transcript: "Final prompt", text: "All clear.", audioChunks: 1 });
    expect(await finalTurn).toEqual({ transcript: "Final prompt", text: "All clear.", playedAudio: true });
    expect(page.events().filter((event) => event.kind === "bargeIn" && event.heard === "VoiceDetected").length).toBe(2);

    unifiedWs.frame({ t: "error", turnId: "cascade-3", code: "insufficient_credits" });
    await pause(0);
    expect(page.sent()).toEqual(["Hello Alpha"]);
    expect(page.events().some((event) => event.kind === "ended")).toBe(false);
    unifiedWs.frame({ t: "error", code: "insufficient_credits", message: "Out of credits" });
    await pause(0);
    expect(page.events().some((event) => event.kind === "ended" && event.session === 1 && event.reason === "insufficient_credits")).toBe(true);
    await page.stop();
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("on unified WS barge-in, sends cancel before pushing pre-roll PCM16 frames to uplink", async () => {
    PageAudio.autoFinishPlayback = false;
    const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
    new DataView(pcmChunk.buffer).setInt16(0, 6000, true);

    const page = await pageBridge();
    await page.openMic(1);
    await pause(10);
    const unifiedWs = RelaySocket.byUrl("/api/v1/alpha/voice/stream")!;
    expect(unifiedWs).toBeDefined();

    const activeTurn = page.streamUnifiedTurn({
      session: 1,
      turn: 1,
      turnId: "turn-order-1",
      text: "Tell me a long story",
      messages: [],
      tts: true,
      onTextDelta: () => undefined,
    }).catch((err: unknown) => err);
    await pause(0);

    unifiedWs.binary(binaryAudioFrame("turn-order-1", pcmChunk));
    expect(PageAudio.sources.length).toBeGreaterThanOrEqual(1);

    const logMark = unifiedWs.wireLog.length;
    for (let i = 0; i < 4; i += 1) PageUplink.last?.pushFrame(speechToneFrame(0.45));
    await pause(0);

    const afterBarge = unifiedWs.wireLog.slice(logMark);
    const cancelIdx = afterBarge.indexOf("json:cancel");
    const firstPreRollBinaryIdx = afterBarge.indexOf("binary", cancelIdx + 1);
    const preRollFramesAfterCancel = afterBarge.slice(cancelIdx + 1).filter((entry) => entry === "binary").length;
    expect(cancelIdx).toBeGreaterThanOrEqual(0);
    expect(firstPreRollBinaryIdx).toBeGreaterThan(cancelIdx);
    expect(preRollFramesAfterCancel).toBeGreaterThanOrEqual(4);
    expect(page.events()).toContainEqual({ kind: "bargeIn", session: 1, heard: "VoiceDetected" });

    await activeTurn;
    await page.stop();
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("forwards echo-cancelled uplink and stt_interim during active unified turns for transcript barge-in without leaking preview while speaking", async () => {
    PageAudio.autoFinishPlayback = false;
    const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
    new DataView(pcmChunk.buffer).setInt16(0, 5000, true);
    const previews: string[] = [];
    const preview: VoicePreview = {
      retired: new AbortController().signal,
      show: (text: string) => { previews.push(text); },
      clear: () => undefined,
      retire: () => undefined,
    };

    const page = await pageBridge();
    expect(await page.openMic(1, preview)).toBe(true);
    const unifiedWs = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);

    const activeTurn = page.streamUnifiedTurn({
      session: 1,
      turn: 1,
      turnId: "turn-duplex-1",
      text: "Tell me about lighthouses",
      messages: [],
      tts: true,
      onTextDelta: () => undefined,
    }).catch((err: unknown) => err);
    await pause(0);

    unifiedWs.frame({ t: "llm_delta", turnId: "turn-duplex-1", delta: "Once there was a lighthouse on a rocky coast." });
    unifiedWs.binary(binaryAudioFrame("turn-duplex-1", pcmChunk));
    expect(PageAudio.sources.length).toBeGreaterThanOrEqual(1);

    const binaryBefore = unifiedWs.sentBinary.length;
    for (let i = 0; i < 4; i += 1) PageUplink.last?.pushFrame(speechToneFrame(0.01));
    await pause(0);
    expect(unifiedWs.sentBinary.length).toBe(binaryBefore + 4);
    expect(page.events().some((event) => event.kind === "bargeIn")).toBe(false);

    unifiedWs.frame({ t: "stt_interim", text: "Once there was a lighthouse" });
    await pause(0);
    expect(page.events().some((event) => event.kind === "bargeIn")).toBe(false);
    expect(previews).toEqual([]);

    unifiedWs.frame({ t: "stt_interim", text: "Wait a second check my calendar" });
    await pause(0);
    expect(page.events()).toContainEqual({ kind: "bargeIn", session: 1, heard: "Words" });
    expect(previews).toEqual([]);

    await page.hush(1);
    expect(await activeTurn).toBeInstanceOf(Error);
    expect(PageAudio.sources[0]?.stopped).toBe(true);
    expect(unifiedWs.sentFrames).toContainEqual({ t: "cancel", turnId: "turn-duplex-1", discardAudio: false });

    unifiedWs.frame({ t: "stt_final", text: "Wait a second check my calendar", endOfTurn: true });
    await pause(0);
    expect(page.sent()).toEqual(["Wait a second check my calendar"]);
    await page.stop();
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("flushes short and trailing streamed sentences into SpokenReference during playback so echoed short replies never self-interrupt", async () => {
    PageAudio.autoFinishPlayback = false;
    const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
    new DataView(pcmChunk.buffer).setInt16(0, 5000, true);

    const page = await pageBridge();
    expect(await page.openMic(1)).toBe(true);
    const unifiedWs = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);

    const activeTurn = page.streamUnifiedTurn({
      session: 1,
      turn: 1,
      turnId: "turn-short-echo-1",
      text: "Did it save?",
      messages: [],
      tts: true,
      onTextDelta: () => undefined,
    }).catch((err: unknown) => err);
    await pause(0);

    unifiedWs.frame({ t: "llm_delta", turnId: "turn-short-echo-1", delta: "Sure, " });
    unifiedWs.binary(binaryAudioFrame("turn-short-echo-1", pcmChunk));
    unifiedWs.frame({ t: "llm_delta", turnId: "turn-short-echo-1", delta: "that is done." });
    await pause(0);

    unifiedWs.frame({ t: "stt_interim", text: "Sure that is done" });
    unifiedWs.frame({ t: "stt_final", text: "Sure that is done", endOfTurn: true });
    await pause(0);
    expect(page.events().some((event) => event.kind === "bargeIn")).toBe(false);

    unifiedWs.frame({ t: "llm_delta", turnId: "turn-short-echo-1", delta: " All set now" });
    unifiedWs.frame({ t: "turn_done", turnId: "turn-short-echo-1", transcript: "Did it save?", text: "Sure, that is done. All set now", audioChunks: 1 });
    await pause(0);

    unifiedWs.frame({ t: "stt_interim", text: "All set now" });
    await pause(0);
    expect(page.events().some((event) => event.kind === "bargeIn")).toBe(false);

    unifiedWs.frame({ t: "stt_interim", text: "Wait check my calendar" });
    await pause(0);
    expect(page.events()).toContainEqual({ kind: "bargeIn", session: 1, heard: "Words" });

    await page.hush(1);
    expect(await activeTurn).toBeInstanceOf(Error);
    await page.stop();
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("treats omitted echoCancellation capability as duplex and suppresses playback uplink when echoCancellation is explicitly false", async () => {
    PageAudio.autoFinishPlayback = false;
    const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
    new DataView(pcmChunk.buffer).setInt16(0, 5000, true);

    const omittedTrack = { ...track, getSettings: () => ({}) };
    Object.defineProperty(navigator, "mediaDevices", {
      configurable: true,
      value: { getUserMedia: () => Promise.resolve({ getTracks: () => [omittedTrack], getAudioTracks: () => [omittedTrack] }) },
    });
    const duplexPage = await pageBridge();
    expect(await duplexPage.openMic(1)).toBe(true);
    const duplexWs = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);
    const duplexTurn = duplexPage.streamUnifiedTurn({
      session: 1,
      turn: 1,
      turnId: "turn-omitted-aec",
      text: "Hello",
      messages: [],
      tts: true,
      onTextDelta: () => undefined,
    }).catch((err: unknown) => err);
    await pause(0);
    duplexWs.binary(binaryAudioFrame("turn-omitted-aec", pcmChunk));
    const duplexBefore = duplexWs.sentBinary.length;
    PageUplink.last?.pushFrame(speechToneFrame(0.01));
    expect(duplexWs.sentBinary.length).toBe(duplexBefore + 1);
    await duplexPage.hush(1);
    await duplexTurn;
    await duplexPage.stop();

    const noAecTrack = { ...track, getSettings: () => ({ echoCancellation: false }) };
    Object.defineProperty(navigator, "mediaDevices", {
      configurable: true,
      value: { getUserMedia: () => Promise.resolve({ getTracks: () => [noAecTrack], getAudioTracks: () => [noAecTrack] }) },
    });
    const halfDuplexPage = await pageBridge();
    expect(await halfDuplexPage.openMic(2)).toBe(false);
    const halfDuplexWs = await waitForSocket("/api/v1/alpha/voice/stream");
    expect(halfDuplexWs).not.toBe(duplexWs);
    await pause(0);
    const halfDuplexTurn = halfDuplexPage.streamUnifiedTurn({
      session: 2,
      turn: 1,
      turnId: "turn-no-aec",
      text: "Hello",
      messages: [],
      tts: true,
      onTextDelta: () => undefined,
    }).catch((err: unknown) => err);
    await pause(0);
    halfDuplexWs.binary(binaryAudioFrame("turn-no-aec", pcmChunk));
    const halfDuplexBefore = halfDuplexWs.sentBinary.length;
    for (let i = 0; i < 4; i += 1) PageUplink.last?.pushFrame(speechToneFrame(0.45));
    await pause(0);
    expect(halfDuplexWs.sentBinary.length).toBe(halfDuplexBefore);
    expect(halfDuplexPage.events().some((event) => event.kind === "bargeIn")).toBe(false);
    await halfDuplexPage.hush(1);
    await halfDuplexTurn;
    await halfDuplexPage.stop();
  });

  // spec/app/voice/index.md, "The microphone opens for the current session only, and a microphone that cannot open fails the conversation"
  it("releases the microphone if the capture context cannot open", async () => {
    const stop = vi.fn();
    const microphone = { ...track, stop };
    Object.defineProperty(navigator, "mediaDevices", {
      configurable: true,
      value: { getUserMedia: () => {
        vi.stubGlobal("AudioContext", class { constructor() { throw new Error("Audio context limit"); } });
        return Promise.resolve({ getTracks: () => [microphone], getAudioTracks: () => [microphone] });
      } },
    });
    const page = await pageBridge();
    await expect(page.openMic(1)).rejects.toBeDefined();
    expect(stop).toHaveBeenCalledTimes(1);
    expect(PageUplink.last).toBeUndefined();
    await page.stop();
  });

  // spec/app/voice/index.md, "The microphone opens for the current session only, and a microphone that cannot open fails the conversation"
  it("stops live microphone tracks and detaches the uplink when the runtime closes", async () => {
    const stop = vi.fn();
    const microphone = { ...track, stop };
    Object.defineProperty(navigator, "mediaDevices", {
      configurable: true,
      value: { getUserMedia: () => Promise.resolve({ getTracks: () => [microphone], getAudioTracks: () => [microphone] }) },
    });
    const runtime = ManagedRuntime.make(Layer.provideMerge(browserVoiceBridge, fakeWorld(scene())));
    try {
      const bridge = await runtime.runPromise(VoiceBridge);
      await runtime.runPromise(bridge.openMic(1, true));
      expect(PageUplink.last?.port.onmessage).toBeTypeOf("function");
    } finally {
      await runtime.dispose();
    }
    expect(PageUplink.last?.port.onmessage).toBeNull();
    expect(stop).toHaveBeenCalledTimes(1);
  });

  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it.each(["missing", "ended", "during setup", "worklet failure"])("rejects a microphone that is %s before capture starts", async (loss) => {
    const input = { ...track, readyState: loss === "ended" ? "ended" : "live", stop: vi.fn() };
    Object.defineProperty(navigator, "mediaDevices", {
      configurable: true,
      value: { getUserMedia: () => Promise.resolve({ getTracks: () => [input], getAudioTracks: () => loss === "missing" ? [] : [input] }) },
    });
    vi.stubGlobal("AudioContext", class extends PageAudio {
      override readonly audioWorklet = {
        addModule: () => {
          if (loss === "worklet failure") return Promise.reject(new Error("Cannot attach audio worklet"));
          if (loss === "during setup") input.readyState = "ended";
          return Promise.resolve();
        },
      };
    });
    const page = await pageBridge();
    const opening = page.openMic(1);
    await expect(opening).rejects.toBeDefined();
    const failure = await opening.catch((cause: unknown) => cause);
    expect(classifyVoiceFault(failure, true)).toEqual({ fault: "NotTheNetwork", waitMs: 0 });
    expect(input.stop).toHaveBeenCalledTimes(1);
    expect(PageUplink.last).toBeUndefined();
    await page.stop();
  });

  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it.each(["track", "socket"])("ends only the affected microphone when the %s callback arrives first and rejects late callbacks", async (first) => {
    const input: typeof track & { onended: (() => void) | null } = { ...track, onended: null };
    const stop = vi.spyOn(input, "stop");
    let selected = input;
    Object.defineProperty(navigator, "mediaDevices", {
      configurable: true,
      value: { getUserMedia: () => {
        const next = selected;
        return Promise.resolve({ getTracks: () => [next], getAudioTracks: () => [next] });
      } },
    });
    const page = await pageBridge();
    await page.openMic(1);
    const retired = await waitForSocket("/api/v1/alpha/voice/stream");
    const lost = input.onended;
    if (lost === null) throw new Error("Missing microphone loss listener");
    input.readyState = "ended";
    if (first === "socket") retired.dropConnection();
    lost();
    retired.frame({ t: "stt_final", text: "Retired draft", endOfTurn: true });
    await pause(0);
    expect(stop).toHaveBeenCalledTimes(1);
    expect(input.onended).toBeNull();
    expect(PageUplink.last?.port.onmessage).toBeNull();
    expect(retired.readyState).toBe(3);
    expect(page.events().filter(event => event.kind === "ended")).toMatchObject([
      { session: 1, reason: "error", fault: "NotTheNetwork", waitMs: 0 },
    ]);
    selected = { ...track, onended: null };
    await page.openMic(2);
    lost();
    PageUplink.last?.pushFrame(speechToneFrame());
    await pause(0);
    expect(page.hasBufferedAudio(2)).toBe(true);
    expect(page.events().filter(event => event.kind === "ended")).toHaveLength(1);
    expect(page.sent()).toEqual([]);
    await page.stop();
  });

  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it("continues listening on the page relay once after an idle warm socket fails", async () => {
    const page = await pageBridge();
    await page.openMic(1);
    const ws = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);
    expect(await page.armUnifiedContext(1, "idle")).toBe(true);
    ws.onerror?.(new Event("error"));
    ws.dropConnection();
    const legacy = await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);
    ws.frame({ t: "stt_final", text: "Retired draft", endOfTurn: true });
    PageUplink.last?.pushFrame(speechToneFrame());
    expect(legacy.sentBinary).toHaveLength(1);
    expect(RelaySocket.all).toHaveLength(2);
    relay.speechStarts();
    relay.speechEnds(asked);
    await page.flushTurn(1);
    await pause(0);
    expect(page.sent()).toEqual([asked]);
    expect(page.events().some(event => event.kind === "ended")).toBe(false);
    vi.spyOn(legacy, "send").mockImplementationOnce(() => { throw new Error("Relay upload refused"); });
    PageUplink.last?.pushFrame(speechToneFrame());
    await pause(0);
    expect(PageUplink.last?.port.onmessage).toBeNull();
    await expectErrorAndStop(page);
  });

  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it.each(["close", "write", "buffered write"])("never forwards the tail of interrupted audio after a warm %s", async (loss) => {
    RelaySocket.holdUnified = loss === "buffered write";
    const page = await pageBridge();
    await page.openMic(1);
    const ws = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);
    if (loss === "close") {
      PageUplink.last?.pushFrame(speechToneFrame());
      expect(ws.sentBinary).toHaveLength(1);
      ws.dropConnection();
    } else {
      ws.openNow();
      vi.spyOn(ws, "send").mockImplementationOnce(() => { throw new Error("Upload refused"); });
      PageUplink.last?.pushFrame(speechToneFrame());
      if (loss === "buffered write") ws.markReady();
    }
    ws.dropConnection();
    ws.frame({ t: "stt_final", text: "Incomplete words", endOfTurn: true });
    await pause(0);
    expect(PageUplink.last?.port.onmessage).toBeNull();
    expect(page.hasBufferedAudio(1)).toBe(false);
    expect(RelaySocket.byUrl("/api/v1/voice/speech/ws")).toBeUndefined();
    expect(page.sent()).toEqual([]);
    await expectErrorAndStop(page);
  });

  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it.each(["consent", "session"])("retires a fallback relay stopped during %s", async (stage) => {
    RelaySocket.failUnifiedCold = true;
    const entered = Promise.withResolvers<void>();
    const response = Promise.withResolvers<Response>();
    const requests: string[] = [];
    const path = "/cloud/api/v1/voice/speech/";
    fetchOverride = async (url) => {
      requests.push(url);
      if (url === path + stage) {
        entered.resolve();
        return response.promise;
      }
      return Response.json({ consentNonce: "nonce-1" });
    };
    const page = await pageBridge();
    await page.openMic(1);
    await entered.promise;
    await page.stop();
    response.resolve(Response.json(stage === "consent"
      ? { consentNonce: "nonce-1" }
      : { version: 1, token: "token-1", sessionId: "retired" }));
    await pause(0);
    expect(requests).toEqual(stage === "consent"
      ? [path + "consent"]
      : [path + "consent", path + "session", path + "session/retired/revoke"]);
    expect(RelaySocket.byUrl("/api/v1/voice/speech/ws")).toBeUndefined();
  });

  // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"; spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
  it("cleans up Stop while getUserMedia is pending and gates hasBufferedAudio on speech energy peak", async () => {
    const gumGate = Promise.withResolvers<{ getTracks: () => (typeof track)[]; getAudioTracks: () => (typeof track)[] }>();
    let trackStopped = 0;
    const pendingTrack = {
      readyState: "live",
      stop: () => {
        trackStopped += 1;
        return undefined;
      },
      getSettings: () => ({ echoCancellation: true }),
    };
    Object.defineProperty(navigator, "mediaDevices", {
      configurable: true,
      value: { getUserMedia: () => gumGate.promise },
    });

    const page = await pageBridge();
    const opening = page.openMic(1);
    await pause(0);
    await page.stop();
    gumGate.resolve({ getTracks: () => [pendingTrack], getAudioTracks: () => [pendingTrack] });
    await opening.catch(() => undefined);
    await pause(10);
    expect(trackStopped).toBeGreaterThanOrEqual(1);
    expect(PageUplink.last).toBeUndefined();

    Object.defineProperty(navigator, "mediaDevices", {
      configurable: true,
      value: { getUserMedia: () => Promise.resolve({ getTracks: () => [track], getAudioTracks: () => [track] }) },
    });
    const page2 = await pageBridge();
    await page2.openMic(2);
    PageUplink.last?.pushFrame(silenceFrame(0.001));
    PageUplink.last?.pushFrame(silenceFrame(0.002));
    expect(page2.hasBufferedAudio(2)).toBe(false);
    PageUplink.last?.pushFrame(speechToneFrame(0.25));
    expect(page2.hasBufferedAudio(2)).toBe(true);
    // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
    await page2.flushTurn(2);
    expect(await page2.closeMic(2, true, true)).toMatchObject({ hasBufferedAudio: true });
    await pause(0);
    expect(page2.sent()).toEqual([]);
    await page2.stop();
  });
});

describe("Android unified voice bridge over ElizaCloudSpeech (spec/app/voice/index.md, \"Story: Hold a spoken conversation\"; spec/app/voice/index.md, \"Only admitted speech interrupts Alpha's thinking or spoken reply\")", () => {
  async function openAndroidUnifiedBridge() {
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.unifiedCloud = true;
    const runtime = ManagedRuntime.make(Layer.provideMerge(phoneVoiceBridge, fakeWorld(world)));
    const { bridge, events, fiber } = await attachBridgeEvents(runtime);
    return {
      world,
      runtime,
      bridge,
      events,
      dispose: async () => {
        await runtime.runPromise(Fiber.interrupt(fiber));
        await runtime.dispose();
      },
    };
  }

  it("starts recording immediately on startUnifiedVoice, streams llmDelta before audioStart, and fires VoiceDetected on native bargeIn", async () => {
    const { world, runtime, bridge, events, dispose } = await openAndroidUnifiedBridge();
    try {

      const duplex = await runtime.runPromise(bridge.openMic(1, true));
      expect(duplex).toBe(true);
      expect(world.voice.unifiedStarts.length).toBe(1);
      const sessionId = world.voice.activeMicSession!;
      expect(sessionId).toBeDefined();

      world.voice.emitUnified?.({ sessionId, type: "level", peak: 0.25 });
      expect(bridge.hasBufferedAudio?.(1)).toBe(true);

      const timeline: string[] = [];
      const turnPromise = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 1,
        turnId: "android-turn-1",
        text: "What time is it?",
        messages: [],
        tts: true,
        onTranscript: (text) => timeline.push(`transcript:${text}`),
        onTextDelta: (delta) => timeline.push(`delta:${delta}`),
        onAudioStart: () => timeline.push("audioStart"),
        onAudioEnd: () => timeline.push("audioEnd"),
      }));
      await pause(0);
      expect(world.voice.unifiedCommits).toEqual([{ sessionId, turnId: "android-turn-1", text: "What time is it?", tts: true }]);

      world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId: "android-turn-1", text: "What time is it?", endOfTurn: true });
      world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: "android-turn-1", delta: "It is noon." });
      world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: "android-turn-1" });
      world.voice.emitUnified?.({ sessionId, type: "audioEnd", turnId: "android-turn-1" });
      world.voice.emitUnified?.({ sessionId, type: "turnDone", turnId: "android-turn-1", transcript: "What time is it?", text: "It is noon." });

      const outcome = await turnPromise;
      expect(outcome).toEqual({ transcript: "What time is it?", text: "It is noon.", playedAudio: true });
      expect(timeline).toEqual(["transcript:What time is it?", "delta:It is noon.", "audioStart", "audioEnd"]);
      expect(events.some((event) => event.kind === "bargeIn" || event.kind === "speechEnd")).toBe(false);

      const bargeInTurn = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 2,
        turnId: "android-turn-2",
        text: "Tell me a long story",
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      })).catch((err: unknown) => err);
      await pause(0);
      world.voice.emitUnified?.({ sessionId, type: "bargeIn", reason: "voiceOnset", turnId: "android-turn-2", level: 0.4 });
      const interrupted = await bargeInTurn;
      expect(interrupted).toBeInstanceOf(Error);
      await pause(0);
      expect(events).toContainEqual({ kind: "bargeIn", session: 1, heard: "VoiceDetected" });

      const cancelsBeforeIdleHush = world.voice.unifiedCancels.length;
      await runtime.runPromise(bridge.hush(99));
      expect(world.voice.unifiedCancels.length).toBe(cancelsBeforeIdleHush);

      const guardedTurn = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 3,
        turnId: "android-turn-3",
        text: "Stale cancel check",
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      }));
      await pause(0);
      world.voice.emitUnified?.({ sessionId, type: "cancelled", turnId: "stale-turn-999" });
      await pause(0);
      world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: "android-turn-3", delta: "Still active." });
      world.voice.emitUnified?.({ sessionId, type: "turnDone", turnId: "android-turn-3", transcript: "Stale cancel check", text: "Still active." });
      expect(await guardedTurn).toEqual({ transcript: "Stale cancel check", text: "Still active.", playedAudio: false });

      expect(await runtime.runPromise(bridge.shut(1))).toBe(true);
      expect(world.voice.unifiedStops).toEqual([sessionId]);
    } finally {
      await dispose();
    }
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("streams Android Local Voice + Cloud LLM via ElizaCloudSpeech.streamUnifiedTextTurn without a browser meta tag and cancels cleanly on hush", async () => {
    document.head.querySelectorAll('meta[name="alpha-cloud-speech"]').forEach((meta) => meta.remove());
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.unifiedCloud = true;
    const runtime = ManagedRuntime.make(Layer.provideMerge(phoneVoiceBridge, fakeWorld(world)));
    try {
      const bridge = await runtime.runPromise(Effect.map(VoiceBridge, (service) => service));
      const deltas: string[] = [];
      const textTurn = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 1,
        turnId: "android-text-1",
        text: "Why is the sky blue?",
        messages: [],
        tts: false,
        onTextDelta: (delta) => deltas.push(delta),
      }));
      await pause(0);
      expect(world.voice.unifiedTextTurns).toEqual([
        { sessionId: "text:android-text-1", turnId: "android-text-1", text: "Why is the sky blue?", credentialId: world.voice.credentialId },
      ]);
      expect(world.voice.unifiedStarts.length).toBe(0);

      world.voice.emitUnified?.({ sessionId: "text:android-text-1", type: "llmDelta", turnId: "android-text-1", delta: "Rayleigh scattering " });
      world.voice.emitUnified?.({ sessionId: "text:android-text-1", type: "llmDelta", turnId: "android-text-1", delta: "favors blue light." });
      world.voice.emitUnified?.({ sessionId: "text:android-text-1", type: "turnDone", turnId: "android-text-1", transcript: "Why is the sky blue?", text: "Rayleigh scattering favors blue light." });
      expect(await textTurn).toEqual({ transcript: "Why is the sky blue?", text: "Rayleigh scattering favors blue light.", playedAudio: false });
      expect(deltas).toEqual(["Rayleigh scattering ", "favors blue light."]);

      const cancelledTextTurn = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 2,
        turnId: "android-text-2",
        text: "Explain relativity",
        messages: [],
        tts: false,
        onTextDelta: () => undefined,
      })).catch((err: unknown) => err);
      await pause(0);
      await runtime.runPromise(bridge.hush(2));
      expect(world.voice.unifiedTextCancels).toEqual(["android-text-2"]);
      expect(await cancelledTextTurn).toBeInstanceOf(Error);
    } finally {
      await runtime.dispose();
    }
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "A turn Cloud refuses because the account is out of funds ends voice quietly, as Stop does"
  it("handles Android 0-RTT auto-commit adoption, endpoint/interim/resume events, idle insufficient_credits, and toPhone teardown", async () => {
    const { world, runtime, bridge, events, dispose } = await openAndroidUnifiedBridge();
    const previews: string[] = [];
    const preview = { retired: new AbortController().signal, show: (text: string) => { previews.push(text); }, clear: () => undefined, retire: () => undefined };
    try {

      await runtime.runPromise(bridge.openMic(1, true, preview));
      const sessionId = world.voice.activeMicSession!;
      expect(await runtime.runPromise(bridge.armUnifiedContext!(1, { turnId: "android-auto-1", messages: [], tts: true }))).toBe(true);
      expect(world.voice.unifiedContexts).toEqual([{ sessionId, turnId: "android-auto-1", tts: true, messages: [] }]);

      world.voice.emitUnified?.({ sessionId, type: "sttInterim", text: "Check weather" });
      world.voice.emitUnified?.({ sessionId, type: "sttFinal", text: "Old draft", turnId: "retired", autoCommitted: true, endOfTurn: true });
      world.voice.emitUnified?.({ sessionId, type: "error", code: "insufficient_credits", turnId: "retired" });
      world.voice.emitUnified?.({ sessionId, type: "sttResume" });
      world.voice.emitUnified?.({ sessionId, type: "endpoint" });
      await pause(0);
      expect(previews).toContain("Check weather");
      expect(events).toContainEqual({ kind: "audioEndpoint", session: 1 });

      world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId: "android-auto-1", text: "Check weather", endOfTurn: true, autoCommitted: true });
      world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: "android-auto-1", delta: "Sunny today." });
      world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: "android-auto-1" });
      world.voice.emitUnified?.({ sessionId, type: "audioEnd", turnId: "android-auto-1" });
      world.voice.emitUnified?.({ sessionId, type: "turnDone", turnId: "android-auto-1", transcript: "Check weather", text: "Sunny today." });
      await pause(0);
      expect(events).toContainEqual({ kind: "speechEnd", session: 1, text: "Check weather", turnId: "android-auto-1", autoCommitted: true });

      const adoptedDeltas: string[] = [];
      const adopted = await runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 1,
        turnId: "android-auto-1",
        text: "Check weather",
        messages: [],
        tts: true,
        onTextDelta: (delta) => adoptedDeltas.push(delta),
      }));
      expect(adopted).toEqual({ transcript: "Check weather", text: "Sunny today.", playedAudio: true });
      expect(adoptedDeltas).toEqual(["Sunny today."]);
      expect(world.voice.unifiedCommits).toEqual([]);

      world.voice.emitUnified?.({ sessionId, type: "error", turnId: "android-auto-1", code: "insufficient_credits" });
      await pause(0);
      expect(events.filter((event) => event.kind === "speechEnd")).toHaveLength(1);
      expect(events.some((event) => event.kind === "ended")).toBe(false);
      world.voice.emitUnified?.({ sessionId, type: "error", code: "insufficient_credits", message: "No credits" });
      await pause(0);
      expect(events.some((event) => event.kind === "ended" && event.session === 1 && event.reason === "insufficient_credits")).toBe(true);

      await runtime.runPromise(bridge.toPhone(1, false));
      expect(world.voice.unifiedStops).toEqual([sessionId]);
    } finally {
      await dispose();
    }
  });

  // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
  it("preserves buffered browser audio across duplex immediate closeMic and openMic without emitting spurious empty speechEnd", async () => {
    RelaySocket.holdUnified = true;
    const requests: Array<Record<string, unknown>> = [];
    fetchOverride = (url, init) => {
      if (url.endsWith("/api/v1/alpha/voice/turn")) {
        const body = typeof init?.body === "string" ? (JSON.parse(init.body) as Record<string, unknown>) : {};
        requests.push(body);
        const turnId = typeof body.turnId === "string" ? body.turnId : "t-browser-send";
        return Promise.resolve(ndjsonResponse([
          JSON.stringify({ t: "transcript", turnId, text: "Hello browser voice", ms: 15 }),
          JSON.stringify({ t: "llm_delta", turnId, delta: "Hi there." }),
          JSON.stringify({ t: "done", turnId, transcript: "Hello browser voice", text: "Hi there.", audioChunks: 0 }),
        ]));
      }
      return Promise.resolve(Response.json({}));
    };

    const page = await pageBridge();
    const duplex = await page.openMic(1);
    expect(duplex).toBe(true);
    PageUplink.last?.pushFrame(speechToneFrame(0.35));
    expect(page.hasBufferedAudio(1)).toBe(true);

    const drain = await page.closeMic(1, true, true);
    await pause(0);
    expect(drain).toMatchObject({ hasBufferedAudio: true });
    expect(page.events().filter((event) => event.kind === "speechEnd" && event.text === "")).toEqual([]);

    const reopenedDuplex = await page.openMic(1);
    expect(reopenedDuplex).toBe(true);
    expect(page.hasBufferedAudio(1)).toBe(true);

    const outcome = await page.streamUnifiedTurn({
      session: 1,
      turn: 1,
      turnId: "browser-send-1",
      messages: [{ role: "system", content: "You are Alpha." }],
      tts: true,
      onTextDelta: () => undefined,
    });
    expect(outcome.transcript).toBe("Hello browser voice");
    expect(outcome.text).toBe("Hi there.");
    expect(requests.length).toBe(1);
    const audioPayload = requests[0].audio as { readonly pcm16Base64?: string } | undefined;
    expect(typeof audioPayload?.pcm16Base64).toBe("string");
    expect((audioPayload?.pcm16Base64 ?? "").length).toBeGreaterThan(0);

    const textOnlyOutcome = await page.streamUnifiedTurn({
      session: 0,
      turn: 0,
      turnId: "browser-text-only-1",
      text: "What is the capital of France?",
      messages: [{ role: "system", content: "You are Alpha." }],
      tts: false,
      onTextDelta: () => undefined,
    });
    expect(textOnlyOutcome.text).toBe("Hi there.");
    expect(requests.length).toBe(2);
    expect(requests[1].tts).toBe(false);
    expect(requests[1].text).toBe("What is the capital of France?");
    await page.stop();
  });

  // spec/app/voice/index.md, "Story: Hold a spoken conversation"
  it("falls back to legacy Cloud speech relay on Android when Cloud Voice is paired with local or own-key LLM mode", async () => {
    const { world, runtime, bridge, dispose } = await openAndroidUnifiedBridge();
    try {
      notifyLocalSharedPreference("alpha.llmMode", "local");
      await runtime.runPromise(bridge.invalidateCache());
      const duplex = await runtime.runPromise(bridge.openMic(1, true));
      expect(duplex).toBe(true);
      expect(world.voice.unifiedStarts).toEqual([]);
      expect(world.voice.startCloudSpeechCalls).toBe(1);
      await runtime.runPromise(bridge.shut(1));
    } finally {
      notifyLocalSharedPreference("alpha.llmMode", null);
      await dispose();
    }
  });

  // spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/assistant/reply.md, "Talk gives a short acknowledgment time to play before a phone action"
  it("speaks Opening Home cues audibly over the warm unified socket and never double-speaks short replies when turn_done races audioStart", async () => {
    const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
    new DataView(pcmChunk.buffer).setInt16(0, 4200, true);
    const page = await pageBridge();
    await page.openMic(1);
    const unifiedWs = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);
    unifiedWs.frame({ t: "ready", version: 1, sampleRate: VOICE_SAMPLE_RATE, channels: 1, speak: true });
    await pause(0);

    let cueAudible = 0;
    const cuePromise = page.playCue(1, 1, "Opening Home.", () => { cueAudible += 1; });
    await pause(0);
    const speakFrame = unifiedWs.sentFrames.find((frame) => frame.t === "speak" && frame.text === "Opening Home.");
    expect(speakFrame).toBeDefined();
    expect(RelaySocket.byUrl("/api/v1/voice/speech/ws")).toBeUndefined();
    const cueTurnId = speakFrame?.turnId ?? "";
    unifiedWs.binary(binaryAudioFrame(cueTurnId, pcmChunk));
    unifiedWs.frame({ t: "turn_done", turnId: cueTurnId, transcript: "", text: "Opening Home.", audioChunks: 1 });
    await cuePromise;
    expect(cueAudible).toBe(1);
    expect(PageAudio.sources.length).toBe(1);

    PageAudio.sources = [];
    const shortTurn = page.streamUnifiedTurn({
      session: 1,
      turn: 2,
      turnId: "short-once-2",
      text: "Thank you.",
      messages: [],
      tts: true,
      onTextDelta: () => undefined,
    });
    await pause(0);
    unifiedWs.frame({ t: "llm_delta", turnId: "short-once-2", delta: "You're welcome." });
    unifiedWs.binary(binaryAudioFrame("short-once-2", pcmChunk));
    unifiedWs.frame({ t: "turn_done", turnId: "short-once-2", transcript: "Thank you.", text: "You're welcome.", audioChunks: 1 });
    expect(await shortTurn).toEqual({ transcript: "Thank you.", text: "You're welcome.", playedAudio: true });
    expect(PageAudio.sources.length).toBe(1);
    await page.stop();

    const { world, runtime, bridge, dispose } = await openAndroidUnifiedBridge();
    try {
      await runtime.runPromise(bridge.openMic(1, true));
      const sessionId = world.voice.activeMicSession!;
      const androidShort = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 1,
        turnId: "android-short-1",
        text: "Thank you.",
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      }));
      await pause(0);
      world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: "android-short-1", delta: "You're welcome." });
      world.voice.emitUnified?.({ sessionId, type: "turnDone", turnId: "android-short-1", transcript: "Thank you.", text: "You're welcome.", audioChunks: 1 });
      expect(await androidShort).toEqual({ transcript: "Thank you.", text: "You're welcome.", playedAudio: true });
      await runtime.runPromise(bridge.shut(1));
    } finally {
      await dispose();
    }
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("keeps TurnGap open after full-duplex bargeIn so the interrupting sttFinal completes as speechEnd on Android and Browser unified voice", async () => {
    const android = await openAndroidUnifiedBridge();
    try {
      await android.runtime.runPromise(android.bridge.openMic(1, true));
      const sessionId = android.world.voice.activeMicSession!;
      const turn1 = android.runtime.runPromise(android.bridge.streamUnifiedTurn!({
        session: 1,
        turn: 1,
        turnId: "android-barge-turn-1",
        text: "Tell me a story",
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      })).catch((err: unknown) => err);
      await pause(0);
      android.world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: "android-barge-turn-1" });
      android.world.voice.emitUnified?.({ sessionId, type: "bargeIn", reason: "voiceOnset", turnId: "android-barge-turn-1", level: 0.4 });
      expect(await turn1).toBeInstanceOf(Error);
      await pause(0);
      android.world.voice.emitUnified?.({ sessionId, type: "sttFinal", text: "What time is it?", endOfTurn: true });
      await pause(0);
      expect(android.events).toContainEqual({ kind: "speechEnd", session: 1, text: "What time is it?" });
      await android.runtime.runPromise(android.bridge.shut(1));
    } finally {
      await android.dispose();
    }

    const page = await pageBridge();
    try {
      await page.openMic(1);
      const unifiedWs = await waitForSocket("/api/v1/alpha/voice/stream");
      await pause(0);
      const turnPromise = page.streamUnifiedTurn({
        session: 1,
        turn: 1,
        turnId: "browser-barge-turn-1",
        text: "Tell me a story",
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      }).catch((err: unknown) => err);
      await pause(0);
      PageAudio.autoFinishPlayback = false;
      const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
      new DataView(pcmChunk.buffer).setInt16(0, 3000, true);
      unifiedWs.binary(binaryAudioFrame("browser-barge-turn-1", pcmChunk));
      await pause(0);
      for (let i = 0; i < 6; i += 1) PageUplink.last?.pushFrame(speechToneFrame(0.35));
      expect(await turnPromise).toBeInstanceOf(Error);
      await pause(0);
      unifiedWs.frame({ t: "stt_final", text: "What time is it?", endOfTurn: true });
      await pause(0);
      expect(page.events()).toContainEqual({ kind: "speechEnd", session: 1, text: "What time is it?" });
    } finally {
      PageAudio.autoFinishPlayback = true;
      await page.stop();
    }
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("delivers sttInterim bargeIn during an active Android unified turn without showing interim preview while speaking", async () => {
    const { world, runtime, bridge, events, dispose } = await openAndroidUnifiedBridge();
    const previews: string[] = [];
    const preview: VoicePreview = {
      retired: new AbortController().signal,
      show: (text: string) => { previews.push(text); },
      clear: () => undefined,
      retire: () => undefined,
    };
    try {
      await runtime.runPromise(bridge.openMic(1, true, preview));
      const sessionId = world.voice.activeMicSession!;
      const activeTurn = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 1,
        turnId: "android-barge-1",
        text: "Tell me about planets",
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      })).catch((err: unknown) => err);
      await pause(0);

      world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: "android-barge-1", delta: "Mars is the fourth planet from the sun." });
      world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: "android-barge-1" });
      await pause(0);

      world.voice.emitUnified?.({ sessionId, type: "sttInterim", text: "Mars is the fourth planet" });
      await pause(0);
      expect(events.some((event) => event.kind === "bargeIn")).toBe(false);
      expect(previews).toEqual([]);

      world.voice.emitUnified?.({ sessionId, type: "sttInterim", text: "Wait check my messages" });
      await pause(0);
      expect(events).toContainEqual({ kind: "bargeIn", session: 1, heard: "Words" });
      expect(previews).toEqual([]);

      await runtime.runPromise(bridge.hush(1));
      expect(await activeTurn).toBeInstanceOf(Error);
      expect(world.voice.unifiedCancels.at(-1)).toEqual({ sessionId, turnId: "android-barge-1", discardAudio: false });

      world.voice.emitUnified?.({ sessionId, type: "sttInterim", text: "Wait check my messages please" });
      await pause(0);
      expect(previews).toEqual(["Wait check my messages please"]);
    } finally {
      await dispose();
    }
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("sends discardAudio: true on manual Android hush without user speech, preserves next-turn armed context, and suppresses echoed short trailing sentences", async () => {
    const { world, runtime, bridge, events, dispose } = await openAndroidUnifiedBridge();
    try {
      await runtime.runPromise(bridge.openMic(1, true));
      const sessionId = world.voice.activeMicSession!;
      const activeTurn = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 1,
        turnId: "android-echo-1",
        text: "Did it save?",
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      })).catch((err: unknown) => err);
      await pause(0);

      world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: "android-echo-1" });
      world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: "android-echo-1", delta: "All done now." });
      await pause(0);

      world.voice.emitUnified?.({ sessionId, type: "sttInterim", text: "All done now" });
      world.voice.emitUnified?.({ sessionId, type: "sttFinal", text: "All done now", endOfTurn: true });
      await pause(0);
      expect(events.some((event) => event.kind === "bargeIn")).toBe(false);

      expect(await runtime.runPromise(bridge.armUnifiedContext!(1, { turnId: "android-turn-2", messages: [], tts: true }))).toBe(true);
      await runtime.runPromise(bridge.hush(1));
      expect(await activeTurn).toBeInstanceOf(Error);
      expect(world.voice.unifiedCancels.at(-1)).toEqual({ sessionId, turnId: "android-echo-1", discardAudio: true });

      world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId: "android-turn-2", text: "Open my notes", endOfTurn: true, autoCommitted: true });
      await pause(0);
      expect(events).toContainEqual({ kind: "speechEnd", session: 1, text: "Open my notes", turnId: "android-turn-2", autoCommitted: true });
    } finally {
      await dispose();
    }
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("keeps TurnGap alive after VoiceDetected barge-in so subsequent sttFinal still delivers speechEnd on both Browser and Android", async () => {
    PageAudio.autoFinishPlayback = false;
    const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
    new DataView(pcmChunk.buffer).setInt16(0, 5000, true);

    const page = await pageBridge();
    expect(await page.openMic(1)).toBe(true);
    const unifiedWs = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);

    const browserTurn = page.streamUnifiedTurn({
      session: 1,
      turn: 1,
      turnId: "browser-vad-post-1",
      text: "Tell me a story",
      messages: [],
      tts: true,
      onTextDelta: () => undefined,
    }).catch((err: unknown) => err);
    await pause(0);
    unifiedWs.frame({ t: "llm_delta", turnId: "browser-vad-post-1", delta: "Once upon a time in a quiet valley." });
    unifiedWs.binary(binaryAudioFrame("browser-vad-post-1", pcmChunk));
    unifiedWs.frame({ t: "stt_interim", text: "Once upon a time" });
    for (let i = 0; i < 4; i += 1) PageUplink.last?.pushFrame(speechToneFrame(0.45));
    await pause(0);
    expect(await browserTurn).toBeInstanceOf(Error);
    expect(page.events()).toContainEqual({ kind: "bargeIn", session: 1, heard: "VoiceDetected" });

    unifiedWs.frame({ t: "stt_final", text: "Check tomorrow's weather", endOfTurn: true });
    await pause(0);
    expect(page.sent()).toEqual(["Check tomorrow's weather"]);
    await page.stop();

    const { world, runtime, bridge, events, dispose } = await openAndroidUnifiedBridge();
    try {
      await runtime.runPromise(bridge.openMic(1, true));
      const sessionId = world.voice.activeMicSession!;
      const androidTurn = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 1,
        turnId: "android-vad-post-1",
        text: "Tell me a story",
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      })).catch((err: unknown) => err);
      await pause(0);
      world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: "android-vad-post-1", delta: "Once upon a time in a quiet valley." });
      world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: "android-vad-post-1" });
      world.voice.emitUnified?.({ sessionId, type: "sttInterim", text: "Once upon a time" });
      world.voice.emitUnified?.({ sessionId, type: "bargeIn" });
      await pause(0);
      expect(await androidTurn).toBeInstanceOf(Error);
      expect(events).toContainEqual({ kind: "bargeIn", session: 1, heard: "VoiceDetected" });

      world.voice.emitUnified?.({ sessionId, type: "sttFinal", text: "Check tomorrow's weather", endOfTurn: true });
      await pause(0);
      expect(events).toContainEqual({ kind: "speechEnd", session: 1, text: "Check tomorrow's weather" });
    } finally {
      await dispose();
    }
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("routes StreamingPcmPlayer through MediaStreamAudioDestinationNode for AEC, gates SpeechOnsetVad on bandpass and playback RMS, and auto-reconnects unified WS after ready drops", async () => {
    const assembler = new PcmFrameAssembler(VOICE_FRAME_BYTES, VOICE_SAMPLE_RATE);
    const toPcm = (floats: Float32Array): Uint8Array => {
      let out = new Uint8Array(VOICE_FRAME_BYTES);
      assembler.reset();
      assembler.pushFloat32(floats, VOICE_SAMPLE_RATE, (frame) => { out = frame; });
      return out;
    };

    const vad = new SpeechOnsetVad({ minRmsThreshold: 0.06, floorMultiplier: 3.0 });
    const lowRumble = toPcm(speechToneFrame(0.14, 55));
    let triggeredOnRumble = false;
    for (let i = 0; i < 8; i += 1) {
      if (vad.observePcm16(lowRumble, true, 0)) triggeredOnRumble = true;
    }
    expect(triggeredOnRumble).toBe(false);

    vad.reset();
    const echoLeak = toPcm(speechToneFrame(0.16, 440));
    let triggeredOnEchoLeak = false;
    for (let i = 0; i < 10; i += 1) {
      if (vad.observePcm16(echoLeak, true, 0.35)) {
        triggeredOnEchoLeak = true;
      }
    }
    expect(triggeredOnEchoLeak).toBe(false);

    let destCreated = 0;
    let audioPlayed = 0;
    const savedAudioContext = globalThis.AudioContext;
    const savedAudio = globalThis.Audio;
    class AecPageAudio extends PageAudio {
      createMediaStreamDestination() {
        destCreated += 1;
        return { stream: { id: "aec-stream" } };
      }
    }
    class FakeAudioElement {
      srcObject: unknown = null;
      autoplay = false;
      play() {
        audioPlayed += 1;
        return Promise.resolve();
      }
      pause() { return undefined; }
    }
    vi.stubGlobal("AudioContext", AecPageAudio);
    vi.stubGlobal("Audio", FakeAudioElement);
    try {
      const player = new StreamingPcmPlayer();
      player.unlock();
      expect(destCreated).toBe(1);
      expect(audioPlayed).toBe(1);
      await player.close();
    } finally {
      vi.stubGlobal("AudioContext", savedAudioContext);
      vi.stubGlobal("Audio", savedAudio);
    }

    const scheduled: Array<() => void> = [];
    const client = createBrowserUnifiedVoice("/cloud", {
      reconnectClock: {
        set: (run) => {
          scheduled.push(run);
          return scheduled.length;
        },
        clear: () => undefined,
      },
      reconnectDelaysMs: [10, 20],
    });
    client.connectSocket();
    const ws1 = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);
    expect(client.isSocketReady()).toBe(true);
    ws1.dropConnection();
    expect(client.isUnavailable()).toBe(false);
    expect(scheduled.length).toBe(1);
    scheduled.shift()?.();
    const ws2 = await waitForSocket("/api/v1/alpha/voice/stream");
    expect(ws2).not.toBe(ws1);
    await pause(0);
    expect(client.isSocketReady()).toBe(true);
    await client.close();
  });

  // spec/app/voice/index.md, "Story: Hold a spoken conversation"
  it("cleanly stops unifiedAndroid and passes real credentialId on mid-session alpha.llmMode switch and exposes warmSocket on phoneVoiceBridge", async () => {
    const { world, runtime, bridge, dispose } = await openAndroidUnifiedBridge();
    try {
      expect(typeof bridge.warmSocket).toBe("function");
      await runtime.runPromise(bridge.openMic(1, true));
      expect(world.voice.unifiedStarts.length).toBe(1);
      const firstUnifiedId = world.voice.activeMicSession!;

      notifyLocalSharedPreference("alpha.llmMode", "local");
      await runtime.runPromise(bridge.invalidateCache());
      const duplexLocal = await runtime.runPromise(bridge.openMic(1, true));
      expect(duplexLocal).toBe(true);
      expect(world.voice.unifiedStops).toContain(firstUnifiedId);
      expect(world.voice.startCloudSpeechCalls).toBe(1);
      expect(world.voice.cloudStarts[0]?.credentialId).toBe(world.voice.credentialId);

      notifyLocalSharedPreference("alpha.llmMode", "cloud");
      await runtime.runPromise(bridge.invalidateCache());
      const duplexCloud = await runtime.runPromise(bridge.openMic(1, true));
      expect(duplexCloud).toBe(true);
      expect(world.voice.stopCloudSpeechCalls).toBe(1);
      expect(world.voice.unifiedStarts.length).toBe(2);
      expect(world.voice.unifiedStarts[1]?.credentialId).toBe(world.voice.credentialId);
      await runtime.runPromise(bridge.shut(1));
    } finally {
      notifyLocalSharedPreference("alpha.llmMode", null);
      await dispose();
    }
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("preserves discardAudio: false on hush after a synchronous short-word sttFinal barge-in on both Browser and Android", async () => {
    PageAudio.autoFinishPlayback = false;
    const pcmChunk = new Uint8Array(VOICE_FRAME_BYTES);
    new DataView(pcmChunk.buffer).setInt16(0, 5000, true);

    const page = await pageBridge();
    expect(await page.openMic(1)).toBe(true);
    const unifiedWs = await waitForSocket("/api/v1/alpha/voice/stream");
    await pause(0);

    const browserTurn = page.streamUnifiedTurn({
      session: 1,
      turn: 1,
      turnId: "browser-short-barge-1",
      text: "Read my digest",
      messages: [],
      tts: true,
      onTextDelta: () => undefined,
    }).catch((err: unknown) => err);
    await pause(0);
    unifiedWs.frame({ t: "llm_delta", turnId: "browser-short-barge-1", delta: "Here is your morning summary." });
    unifiedWs.binary(binaryAudioFrame("browser-short-barge-1", pcmChunk));
    unifiedWs.frame({ t: "stt_final", text: "Wait", endOfTurn: true });
    await pause(0);
    expect(page.events()).toContainEqual({ kind: "bargeIn", session: 1, heard: "Words" });
    expect(page.sent()).toEqual(["Wait"]);

    await page.hush(1);
    expect(await browserTurn).toBeInstanceOf(Error);
    expect(unifiedWs.sentFrames).toContainEqual({ t: "cancel", turnId: "browser-short-barge-1", discardAudio: false });
    await page.stop();

    const { world, runtime, bridge, events, dispose } = await openAndroidUnifiedBridge();
    try {
      await runtime.runPromise(bridge.openMic(1, true));
      const sessionId = world.voice.activeMicSession!;
      const androidTurn = runtime.runPromise(bridge.streamUnifiedTurn!({
        session: 1,
        turn: 1,
        turnId: "android-short-barge-1",
        text: "Read my digest",
        messages: [],
        tts: true,
        onTextDelta: () => undefined,
      })).catch((err: unknown) => err);
      await pause(0);
      world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: "android-short-barge-1", delta: "Here is your morning summary." });
      world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: "android-short-barge-1" });
      world.voice.emitUnified?.({ sessionId, type: "sttFinal", text: "Stop", endOfTurn: true });
      await pause(0);
      expect(events).toContainEqual({ kind: "bargeIn", session: 1, heard: "Words" });
      expect(events).toContainEqual({ kind: "speechEnd", session: 1, text: "Stop" });

      await runtime.runPromise(bridge.hush(1));
      expect(await androidTurn).toBeInstanceOf(Error);
      expect(world.voice.unifiedCancels.at(-1)).toEqual({ sessionId, turnId: "android-short-barge-1", discardAudio: false });
    } finally {
      await dispose();
    }
  });
});
