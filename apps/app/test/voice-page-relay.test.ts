// @vitest-environment happy-dom
// spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"; spec/app/voice/index.md, "The microphone opens for the current session only, and a microphone that cannot open fails the conversation"; spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
import { Effect, Fiber, Layer, ManagedRuntime, Stream } from "effect";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { CLOUD_TURN_GAP_MS } from "../src/platform/turnGap.ts";
import { PcmFrameAssembler, VOICE_FRAME_BYTES, VOICE_FRAME_SAMPLES, VOICE_SAMPLE_RATE } from "../src/platform/unifiedVoice.ts";
import { browserVoiceBridge, classifyVoiceFault, phoneVoiceBridge, type VoiceEvent, type VoicePreview, VoiceBridge } from "../src/platform/voice.vibe";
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
    const socket = await waitForSocket("/api/v1/voice/speech/ws");
    expect(RelaySocket.byUrl("/api/v1/alpha/voice/stream")).toBeUndefined();

    const turnTwo = page.playSentence(1, 2, "Turn two reply.");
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
  it("opens the microphone immediately before Cloud WS readiness, ring-buffers 32 ms PCM16 frames FIFO, flushes on ready, and reports drop", async () => {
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

    const speech = await waitForSocket("/api/v1/voice/speech/ws");
    expect(RelaySocket.byUrl("/api/v1/alpha/voice/stream")).toBeUndefined();
    expect(speech.readyState).toBe(RelaySocket.CONNECTING);
    expect(speech.sentBinary.length).toBe(0);

    speech.openNow();
    speech.markReady();
    expect(speech.sentBinary.length).toBe(2);
    const sentA = speech.sentBinary[0];
    const sentB = speech.sentBinary[1];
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
    const speech2 = await waitForSocket("/api/v1/voice/speech/ws");
    speech2.dropConnection();
    await pause(0);
    expect(page2.events().some((event) => event.kind === "ended" && event.session === 2)).toBe(true);
    await page2.stop();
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
  function sendBinaryDownlink(socket: RelaySocket, utteranceId: string) {
    const idBytes = new TextEncoder().encode(utteranceId);
    const binaryDownlink = new Uint8Array(2 + idBytes.length + VOICE_FRAME_BYTES);
    binaryDownlink[0] = 1;
    binaryDownlink[1] = idBytes.length;
    binaryDownlink.set(idBytes, 2);
    socket.dispatchEvent(Object.assign(new Event("message"), { data: binaryDownlink.buffer }));
  }

  it("triggers VoiceDetected barge-in on sustained speech over playback, cuts audio immediately, and ignores brief clicks", async () => {
    PageAudio.autoFinishPlayback = false;
    const page = await pageBridge();
    await page.openMic(1);

    const playing = page.playSentence(1, 1, "Once there was a lighthouse on a rocky coast.");
    const socket = await waitForSocket("/api/v1/voice/speech/ws");
    expect(RelaySocket.byUrl("/api/v1/alpha/voice/stream")).toBeUndefined();
    await pause(0);
    const utteranceId = socket.sentFrames.find((frame) => frame.t === "tts")?.id;
    expect(typeof utteranceId).toBe("string");
    sendBinaryDownlink(socket, typeof utteranceId === "string" ? utteranceId : "");
    expect(PageAudio.sources.length).toBe(1);
    expect(PageAudio.sources[0]?.stopped).toBe(false);

    PageUplink.last?.pushFrame(silenceFrame());
    PageUplink.last?.pushFrame(speechToneFrame(0.45));
    PageUplink.last?.pushFrame(silenceFrame());
    expect(page.events().some((event) => event.kind === "bargeIn")).toBe(false);
    expect(PageAudio.sources[0]?.stopped).toBe(false);

    for (let i = 0; i < 4; i += 1) PageUplink.last?.pushFrame(speechToneFrame(0.45));
    await pause(0);
    expect(PageAudio.sources[0]?.stopped).toBe(true);
    expect(socket.sentFrames.some((frame) => frame.t === "cancel" && frame.id === utteranceId)).toBe(true);
    expect(page.events()).toContainEqual({ kind: "bargeIn", session: 1, heard: "VoiceDetected" });

    await page.hush(1);
    await Promise.allSettled([playing]);
    await page.stop();
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"; spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it("a stale complete frame for a retired utterance leaves the current page relay utterance running", async () => {
    PageAudio.autoFinishPlayback = false;
    const page = await pageBridge();
    await page.openMic(1);
    const socket = await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);

    const playing = page.playSentence(1, 2, "Fresh spoken answer.");
    await pause(0);
    const utteranceId = socket.sentFrames.find((frame) => frame.t === "tts")?.id ?? "";
    expect(utteranceId).not.toBe("");

    sendBinaryDownlink(socket, utteranceId);
    await pause(0);
    expect(PageAudio.sources[0]?.stopped).toBe(false);

    socket.frame({ t: "complete", id: "retired-utterance" });
    await pause(0);
    expect(PageAudio.sources[0]?.stopped).toBe(false);

    socket.frame({ t: "complete", id: utteranceId });
    PageAudio.sources[0]?.onended?.();
    await playing;
    await page.stop();
  });

  it("a retired speech relay socket cannot publish a transcript over the replacement session", async () => {
    const page = await pageBridge();
    await page.openMic(1);
    const retired = await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);

    await page.openMic(2);
    const fresh = await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);
    expect(fresh).not.toBe(retired);

    retired.frame({ t: "stt", event: { type: "start-of-turn" } });
    retired.frame({ t: "stt", event: { type: "end-of-turn", transcript: "Stale draft" } });
    await pause(0);

    fresh.frame({ t: "stt", event: { type: "start-of-turn" } });
    fresh.frame({ t: "stt", event: { type: "end-of-turn", transcript: "New draft" } });
    await page.flushTurn(2);
    await pause(0);

    expect(page.sent()).toEqual(["New draft"]);
    await page.stop();
  });

  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it.each([true, false])("retires the previous page relay socket on session replacement (explicit Stop %s)", async (stop) => {
    const page = await pageBridge();
    await page.openMic(1);
    const path = "/api/v1/voice/speech/ws";
    const old = await waitForSocket(path);
    await pause(0);
    if (stop) expect(await page.shut(1)).toBe(true);
    await page.openMic(2);
    const next = await waitForSocket(path);
    await pause(0);
    expect(next).not.toBe(old);
    expect(old.readyState).toBe(3);
    const before = page.events().length;
    old.dropConnection();
    await pause(0);
    expect(page.events().slice(before).some((event) => event.kind === "ended" || event.kind === "speechEnd")).toBe(false);
    expect(next.readyState).toBe(RelaySocket.OPEN);
    await page.stop();
    expect(next.readyState).toBe(3);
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
    const retired = await waitForSocket("/api/v1/voice/speech/ws");
    const lost = input.onended;
    if (lost === null) throw new Error("Missing microphone loss listener");
    input.readyState = "ended";
    if (first === "socket") retired.dropConnection();
    lost();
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
  it("detaches the uplink and reports error when page relay upload fails", async () => {
    const page = await pageBridge();
    await page.openMic(1);
    const speech = await waitForSocket("/api/v1/voice/speech/ws");
    await pause(0);
    expect(RelaySocket.byUrl("/api/v1/alpha/voice/stream")).toBeUndefined();
    PageUplink.last?.pushFrame(speechToneFrame());
    expect(speech.sentBinary).toHaveLength(1);
    relay.speechStarts();
    relay.speechEnds(asked);
    await page.flushTurn(1);
    await pause(0);
    expect(page.sent()).toEqual([asked]);
    expect(page.events().some(event => event.kind === "ended")).toBe(false);
    vi.spyOn(speech, "send").mockImplementationOnce(() => { throw new Error("Relay upload refused"); });
    PageUplink.last?.pushFrame(speechToneFrame());
    await pause(0);
    expect(PageUplink.last?.port.onmessage).toBeNull();
    await expectErrorAndStop(page);
  });

  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it.each(["consent", "session"])("retires a relay stopped during %s", async (stage) => {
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

describe("Android Cloud speech bridge over ElizaCloudSpeech (spec/app/voice/index.md, \"Story: Hold a spoken conversation\"; spec/app/voice/index.md, \"Only admitted speech interrupts Alpha's thinking or spoken reply\")", () => {
  it("opens ElizaCloudSpeech.startCloudSpeech in full-duplex mode, speaks via Cloud TTS even when unified methods exist, and tears down cleanly", async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.unifiedCloud = true;
    world.voice.relayEchoCancelled = true;
    const runtime = ManagedRuntime.make(Layer.provideMerge(phoneVoiceBridge, fakeWorld(world)));
    const { bridge, events, fiber } = await attachBridgeEvents(runtime);
    try {
      const duplex = await runtime.runPromise(bridge.openMic(1, true));
      expect(duplex).toBe(true);
      expect(world.voice.startCloudSpeechCalls).toBe(1);
      expect(world.voice.unifiedStarts).toEqual([]);
      const sessionId = world.voice.activeMicSession!;
      expect(sessionId).toBeDefined();

      await runtime.runPromise(bridge.playSentence(1, 1, "It is noon.", false));
      expect(world.voice.spoken).toEqual([
        { text: "It is noon.", append: false, replace: false, channel: "cloud" },
      ]);

      world.voice.emitCloud?.({ type: "speech-start", sessionId });
      world.voice.emitCloud?.({ type: "speech-end", sessionId, text: "Check weather" });
      await runtime.runPromise(bridge.flushTurn!(1));
      await pause(0);
      expect(events).toContainEqual({ kind: "speechEnd", session: 1, text: "Check weather" });

      expect(await runtime.runPromise(bridge.shut(1))).toBe(true);
      expect(world.voice.stopCloudSpeechCalls).toBe(1);
    } finally {
      await runtime.runPromise(Fiber.interrupt(fiber));
      await runtime.dispose();
    }
  });
});
