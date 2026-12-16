// spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"; spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
import { Effect } from "effect";
import { afterEach, expect, it } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import {
  AEC_WARMUP_FRAMES,
  BARGE_IN_PREROLL_BYTES,
  createBrowserUnifiedVoice,
  PcmRingBuffer,
  SpeechOnsetVad,
  StreamingPcmPlayer,
  VOICE_BINARY_AUDIO_TAG,
  VOICE_FRAME_BYTES,
  VOICE_FRAME_SAMPLES,
  VOICE_SAMPLE_RATE,
} from "../src/platform/unifiedVoice.ts";
import { closeAll, coverLifted, only, open, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import "../src/main.css";

afterEach(closeAll);

function pcm16Frame(amplitude: number, frequencyHz = 440, sampleCount = VOICE_FRAME_SAMPLES): Uint8Array<ArrayBuffer> {
  const bytes = new Uint8Array(new ArrayBuffer(sampleCount * 2));
  const view = new DataView(bytes.buffer);
  for (let i = 0; i < sampleCount; i += 1) {
    const sample = Math.max(-1, Math.min(1, amplitude * Math.sin((2 * Math.PI * frequencyHz * i) / VOICE_SAMPLE_RATE)));
    view.setInt16(i * 2, Math.round(sample * 32767), true);
  }
  return bytes;
}

function silentPcm16Frame(): Uint8Array<ArrayBuffer> {
  return new Uint8Array(new ArrayBuffer(VOICE_FRAME_BYTES));
}

it("Chromium AudioContext playback cuts on SpeechOnsetVad barge-in with pre-roll", async () => {
  const player = new StreamingPcmPlayer();
  const vad = new SpeechOnsetVad({ requiredFrames: 4 });
  const preRoll = new PcmRingBuffer(BARGE_IN_PREROLL_BYTES);
  let started = 0;
  let ended = 0;

  try {
    player.unlock();
    player.beginTurn(
      () => { started += 1; },
      () => { ended += 1; },
    );

    const toneChunk = pcm16Frame(0.25, 320, 4800);
    player.enqueuePcm16(toneChunk, VOICE_SAMPLE_RATE);
    player.enqueuePcm16(toneChunk, VOICE_SAMPLE_RATE);
    expect(started).toBe(1);
    expect(player.playing).toBe(true);

    const silence = silentPcm16Frame();
    const voice = pcm16Frame(0.45, 440);
    preRoll.push(silence);
    expect(vad.observePcm16(silence, player.playing)).toBe(false);
    preRoll.push(voice);
    expect(vad.observePcm16(voice, player.playing)).toBe(false);
    preRoll.push(silence);
    expect(vad.observePcm16(silence, player.playing)).toBe(false);
    expect(player.playing).toBe(true);

    let triggeredAt = -1;
    for (let i = 0; i < 4; i += 1) {
      preRoll.push(voice);
      if (vad.observePcm16(voice, player.playing)) {
        triggeredAt = i;
        break;
      }
    }
    expect(triggeredAt).toBe(3);

    player.stopNow();
    expect(player.playing).toBe(false);
    expect(ended).toBe(1);

    const retained = preRoll.readAll();
    expect(retained.byteLength).toBeGreaterThanOrEqual(VOICE_FRAME_BYTES * 4);
    expect(retained.byteLength).toBeLessThanOrEqual(BARGE_IN_PREROLL_BYTES);
    preRoll.clear();
    expect(preRoll.byteLength).toBe(0);
  } finally {
    await player.close();
  }
});

it("Chromium TalkControls 360px touch targets, no separate Send button, Enter and Escape", async () => {
  await page.viewport(360, 780);
  const world = { ...scene(), phone: true, signedIn: false };
  const { alpha } = await open(world, only("home", "assistant", "notice"));
  const area = assistant.runtime(alpha);
  await until(alpha, area, Conversation, ({ ready, observing }) => ready && observing);
  await until(alpha, area, Voice.Machine, ({ warmed }) => warmed);
  await coverLifted(alpha);

  await page.getByRole("button", { name: "Talk", exact: true }).click();
  await until(alpha, area, Voice.Machine, ({ phase, mic }) => phase === "Listening" && mic === "On");
  await page.getByRole("button", { name: "Open conversation", exact: true }).click();

  const stopBtn = page.getByRole("button", { name: "Stop voice conversation", exact: true });
  const sendBtn = page.getByRole("button", { name: "Send voice message", exact: true });
  await expect.element(stopBtn).toBeVisible();
  expect(sendBtn.elements()).toHaveLength(0);

  const stopRect = stopBtn.element().getBoundingClientRect();
  expect(stopRect.width).toBeGreaterThanOrEqual(44);
  expect(stopRect.height).toBeGreaterThanOrEqual(44);

  const stopGate = Promise.withResolvers<void>();
  world.voice.liveCaptureStopGate = () => stopGate.promise;
  world.voice.emitLocal?.("liveCaptureFrames", {
    captureId: world.voice.activeMicSession,
    peak: 0.42,
    vad: [{ type: "speech-start" }],
  });
  world.voice.hearSoFar?.("What is the capital of France?");
  await until(alpha, area, Voice.Machine, ({ heard }) => heard);

  if (document.activeElement instanceof HTMLElement) document.activeElement.blur();
  await userEvent.keyboard("{Enter}");
  await until(alpha, area, Voice.Machine, ({ phase }) => phase === "Transcribing");
  await expect.element(stopBtn).toBeVisible();
  await expect.element(stopBtn).toBeEnabled();
  expect(sendBtn.elements()).toHaveLength(0);

  world.voice.hearFinal?.("What is the capital of France?");
  world.voice.liveCaptureStopGate = undefined;
  stopGate.resolve();
  await until(alpha, area, Voice.Machine, ({ phase, sent }) => phase === "Listening" && sent === 1);
  expect(world.ask.said).toEqual(["What is the capital of France?"]);

  await userEvent.keyboard("{Escape}");
  await until(alpha, area, Voice.Machine, ({ phase }) => phase === "Idle");
  const finalVoice = await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
  expect(finalVoice.phase).toBe("Idle");
});

it("Chromium unified WS streams binary PCM16 into live AudioContext, adopts 0-RTT auto-commit, and cuts on barge-in", async () => {
  class BrowserUnifiedSocket extends EventTarget {
    static readonly CONNECTING = 0;
    static readonly OPEN = 1;
    static last: BrowserUnifiedSocket | undefined;
    readonly sentJson: Array<Record<string, unknown>> = [];
    readyState = BrowserUnifiedSocket.CONNECTING;
    binaryType = "arraybuffer";
    onopen: ((event: Event) => void) | null = null;
    onmessage: ((event: MessageEvent) => void) | null = null;
    onerror: ((event: Event) => void) | null = null;
    onclose: ((event: Event) => void) | null = null;
    constructor(readonly url: string) {
      super();
      BrowserUnifiedSocket.last = this;
      void Promise.resolve().then(() => {
        this.readyState = BrowserUnifiedSocket.OPEN;
        this.onopen?.(new Event("open"));
      });
    }
    send(data: unknown) {
      if (typeof data !== "string") return;
      const parsed = JSON.parse(data) as Record<string, unknown>;
      this.sentJson.push(parsed);
      if (parsed.t === "hello") {
        void Promise.resolve().then(() => {
          this.onmessage?.(Object.assign(new Event("message"), {
            data: JSON.stringify({ t: "ready", sampleRate: VOICE_SAMPLE_RATE }),
          }) as MessageEvent);
        });
      }
    }
    deliverJson(payload: Record<string, unknown>) {
      this.onmessage?.(Object.assign(new Event("message"), { data: JSON.stringify(payload) }) as MessageEvent);
    }
    deliverAudio(turnId: string, pcm: Uint8Array<ArrayBuffer>) {
      const idBytes = new TextEncoder().encode(turnId);
      const frame = new Uint8Array(2 + idBytes.length + pcm.byteLength);
      frame[0] = VOICE_BINARY_AUDIO_TAG;
      frame[1] = idBytes.length;
      frame.set(idBytes, 2);
      frame.set(pcm, 2 + idBytes.length);
      this.onmessage?.(Object.assign(new Event("message"), { data: frame.buffer }) as MessageEvent);
    }
    close() {
      this.readyState = 3;
    }
  }

  const originalWs = globalThis.WebSocket;
  const ready = Promise.withResolvers<void>();
  Object.defineProperty(globalThis, "WebSocket", { configurable: true, value: BrowserUnifiedSocket });
  const unified = createBrowserUnifiedVoice("/cloud", { onReady: () => ready.resolve() });
  const vad = new SpeechOnsetVad({ requiredFrames: 4 });
  try {
    unified.player.unlock();
    unified.connectSocket();
    await ready.promise;
    const ws = BrowserUnifiedSocket.last;
    expect(ws).toBeDefined();

    expect(unified.sendContext({ turnId: "auto-1", messages: [{ role: "system", content: "Be brief." }], tts: true })).toBe(true);
    expect(ws?.sentJson.some((frame) => frame.t === "context" && frame.turnId === "auto-1")).toBe(true);

    const commitsBefore = ws?.sentJson.filter((frame) => frame.t === "commit").length ?? 0;
    ws?.deliverJson({ t: "stt_final", text: "What is the weather?", endOfTurn: true, turnId: "auto-1", autoCommitted: true });
    ws?.deliverJson({ t: "llm_delta", turnId: "auto-1", delta: "Sunny and clear." });
    ws?.deliverAudio("auto-1", pcm16Frame(0.2, 320, 4800));

    const timeline: string[] = [];
    const adopted = unified.streamTurn({
      turnId: "auto-1",
      text: "What is the weather?",
      messages: [{ role: "system", content: "Be brief." }],
      tts: true,
      onTextDelta: (delta) => timeline.push(`delta:${delta}`),
      onAudioStart: () => timeline.push("audioStart"),
      onAudioEnd: () => timeline.push("audioEnd"),
    });
    expect(ws?.sentJson.filter((frame) => frame.t === "commit").length ?? 0).toBe(commitsBefore);
    expect(unified.player.playing).toBe(true);
    expect(timeline.indexOf("delta:Sunny and clear.")).toBeLessThan(timeline.indexOf("audioStart"));

    const voice = pcm16Frame(0.45, 440);
    let barged = false;
    for (let i = 0; i < 4; i += 1) {
      if (vad.observePcm16(voice, unified.player.playing)) barged = true;
    }
    expect(barged).toBe(true);
    unified.cancelActiveTurn("auto-1");
    expect(unified.player.playing).toBe(false);
    expect(ws?.sentJson.some((frame) => frame.t === "cancel" && frame.turnId === "auto-1")).toBe(true);
    await expect(adopted).rejects.toThrow(/cancelled/i);
  } finally {
    await unified.close();
    Object.defineProperty(globalThis, "WebSocket", { configurable: true, value: originalWs });
  }
});

// spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
it("Chromium SpeechOnsetVad enforces playback-onset AEC warmup, rejects steady playback echo without ratcheting ambient noise floor, and resets cleanly across turns", () => {
  const vad = new SpeechOnsetVad({ requiredFrames: 4 });
  const onsetLeakage = pcm16Frame(0.12, 320);
  for (let i = 0; i < AEC_WARMUP_FRAMES; i += 1) {
    expect(vad.observePcm16(onsetLeakage, true, true)).toBe(false);
  }

  const steadyEcho = pcm16Frame(0.02, 320);
  for (let i = 0; i < 60; i += 1) {
    expect(vad.observePcm16(steadyEcho, true, true)).toBe(false);
  }

  const conversationalSpeech = pcm16Frame(0.08, 440);
  let turn1TriggeredAt = -1;
  for (let i = 0; i < 4; i += 1) {
    if (vad.observePcm16(conversationalSpeech, true, true)) {
      turn1TriggeredAt = i;
      break;
    }
  }
  expect(turn1TriggeredAt).toBe(3);

  vad.reset();
  let thinkingTriggeredAt = -1;
  for (let i = 0; i < 4; i += 1) {
    if (vad.observePcm16(pcm16Frame(0.05, 440), true, false)) {
      thinkingTriggeredAt = i;
      break;
    }
  }
  expect(thinkingTriggeredAt).toBe(3);

  vad.reset();
  for (let i = 0; i < AEC_WARMUP_FRAMES; i += 1) {
    expect(vad.observePcm16(onsetLeakage, true, true)).toBe(false);
  }
  const softerSpeech = pcm16Frame(0.05, 440);
  let turn2TriggeredAt = -1;
  for (let i = 0; i < 4; i += 1) {
    if (vad.observePcm16(softerSpeech, true, true)) {
      turn2TriggeredAt = i;
      break;
    }
  }
  expect(turn2TriggeredAt).toBe(3);
});
