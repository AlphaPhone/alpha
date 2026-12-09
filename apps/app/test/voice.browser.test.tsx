// spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"; spec/app/voice/index.md, "Pressing Send while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
import { Effect } from "effect";
import { afterEach, expect, it } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import {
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

    const cutStart = performance.now();
    player.stopNow();
    const cutElapsedMs = performance.now() - cutStart;
    expect(player.playing).toBe(false);
    expect(ended).toBe(1);
    expect(cutElapsedMs).toBeLessThan(50);

    const retained = preRoll.readAll();
    expect(retained.byteLength).toBeGreaterThanOrEqual(VOICE_FRAME_BYTES * 4);
    expect(retained.byteLength).toBeLessThanOrEqual(BARGE_IN_PREROLL_BYTES);
    preRoll.clear();
    expect(preRoll.byteLength).toBe(0);
  } finally {
    await player.close();
  }
});

it("Chromium TalkControls 360px touch targets, Send slot stability, Enter and Escape", async () => {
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
  await expect.element(sendBtn).toBeVisible();

  const stopRect = stopBtn.element().getBoundingClientRect();
  const sendRect = sendBtn.element().getBoundingClientRect();
  expect(stopRect.width).toBeGreaterThanOrEqual(44);
  expect(stopRect.height).toBeGreaterThanOrEqual(44);
  expect(sendRect.width).toBeGreaterThanOrEqual(44);
  expect(sendRect.height).toBeGreaterThanOrEqual(44);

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
  await expect.element(sendBtn).toBeVisible();
  await expect.element(sendBtn).toBeDisabled();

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
