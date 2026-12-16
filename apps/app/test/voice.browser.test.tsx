// spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"; spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
import type { CredentialId, EnvironmentName, SpeechSessionId, UtteranceId } from "@elizaos/os-bridges";
import { Effect } from "effect";
import { afterEach, expect, it } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { pageSpeechRelay } from "../src/platform/pageSpeech.ts";
import {
  AEC_WARMUP_FRAMES,
  BARGE_IN_PREROLL_BYTES,
  PcmRingBuffer,
  SpeechOnsetVad,
  StreamingPcmPlayer,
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

it("Chromium pageSpeechRelay streams binary PCM16 into live AudioContext, emits STT turns, and cuts on cancel", async () => {
  class BrowserRelaySocket extends EventTarget {
    static readonly CONNECTING = 0;
    static readonly OPEN = 1;
    static last: BrowserRelaySocket | undefined;
    readonly sentJson: Array<Record<string, unknown>> = [];
    readyState = BrowserRelaySocket.CONNECTING;
    binaryType = "arraybuffer";
    constructor(readonly url: string) {
      super();
      BrowserRelaySocket.last = this;
      void Promise.resolve().then(() => {
        this.readyState = BrowserRelaySocket.OPEN;
        this.dispatchEvent(new Event("open"));
      });
    }
    send(data: unknown) {
      if (typeof data !== "string") return;
      const parsed = JSON.parse(data) as Record<string, unknown>;
      this.sentJson.push(parsed);
      if (parsed.t === "hello") {
        void Promise.resolve().then(() => {
          this.deliverJson({ t: "ready", version: 1, sampleRate: VOICE_SAMPLE_RATE, channels: 1 });
        });
      }
    }
    deliverJson(payload: Record<string, unknown>) {
      this.dispatchEvent(new MessageEvent("message", { data: JSON.stringify(payload) }));
    }
    deliverAudio(utteranceId: string, pcm: Uint8Array<ArrayBuffer>) {
      const idBytes = new TextEncoder().encode(utteranceId);
      const frame = new Uint8Array(2 + idBytes.length + pcm.byteLength);
      frame[0] = 1;
      frame[1] = idBytes.length;
      frame.set(idBytes, 2);
      frame.set(pcm, 2 + idBytes.length);
      this.dispatchEvent(new MessageEvent("message", { data: frame.buffer }));
    }
    close() {
      this.readyState = 3;
    }
  }

  const originalWs = globalThis.WebSocket;
  const originalFetch = globalThis.fetch;
  const originalMediaDevices = navigator.mediaDevices;
  const micContext = new AudioContext();
  const micStream = micContext.createMediaStreamDestination().stream;
  Object.defineProperty(globalThis, "WebSocket", { configurable: true, value: BrowserRelaySocket });
  Object.defineProperty(globalThis, "fetch", {
    configurable: true,
    value: (input: RequestInfo | URL) => {
      const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
      if (url.endsWith("/api/v1/voice/speech/consent")) return Promise.resolve(Response.json({ consentNonce: "nonce-1" }));
      if (url.endsWith("/api/v1/voice/speech/session")) {
        return Promise.resolve(Response.json({ version: 1, sessionId: "srv-1", token: "tok-1" }));
      }
      if (url.includes("/revoke")) return Promise.resolve(Response.json({ ok: true }));
      return originalFetch(input);
    },
  });
  Object.defineProperty(navigator, "mediaDevices", {
    configurable: true,
    value: { getUserMedia: () => Promise.resolve(micStream) },
  });

  const relay = pageSpeechRelay("/cloud");
  const sessionId = "sess-1" as SpeechSessionId;
  const environment = "production" as EnvironmentName;
  const credentialId = "page" as CredentialId;
  const utteranceId = "utt-1" as UtteranceId;
  const events: string[] = [];
  const sub = await relay.addListener("cloudSpeechEvent", (event) => {
    const label = event.type === "speech-end" && typeof event.text === "string" ? `speech-end:${event.text}` : String(event.type);
    events.push(label);
  });
  try {
    relay.unlockAudio();
    await relay.startCloudSpeech({ sessionId, environment, credentialId, muted: false });
    const ws = BrowserRelaySocket.last;
    expect(ws).toBeDefined();
    expect(ws?.url).toContain("/api/v1/voice/speech/ws");

    ws?.deliverJson({ t: "stt", event: { type: "start-of-turn" } });
    ws?.deliverJson({ t: "stt", event: { type: "transcript-update", transcript: "What is the weather" } });
    ws?.deliverJson({ t: "stt", event: { type: "end-of-turn", transcript: "What is the weather?" } });
    expect(events).toEqual(["speech-start", "transcript", "speech-end:What is the weather?"]);

    await relay.speakCloudSpeech({ sessionId, utteranceId, text: "Sunny and clear." });
    ws?.deliverAudio("utt-1", pcm16Frame(0.2, 320, 4800));
    expect(events).toContain("audio-start");

    await relay.cancelCloudSpeech({ sessionId, utteranceId });
    expect(ws?.sentJson.some((frame) => frame.t === "cancel" && frame.id === "utt-1")).toBe(true);
    relay.stopAllPlayback();
    await relay.stopCloudSpeech({ sessionId });
    expect(ws?.readyState).toBe(3);
  } finally {
    await sub.remove();
    await relay.stopCloudSpeech({ sessionId });
    await micContext.close().catch(() => undefined);
    Object.defineProperty(globalThis, "WebSocket", { configurable: true, value: originalWs });
    Object.defineProperty(globalThis, "fetch", { configurable: true, value: originalFetch });
    Object.defineProperty(navigator, "mediaDevices", { configurable: true, value: originalMediaDevices });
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
