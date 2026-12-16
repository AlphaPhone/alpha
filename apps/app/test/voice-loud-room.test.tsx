// @vitest-environment happy-dom
// spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"; spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
import { afterEach, describe, expect, it, vi } from "vitest";
import { Effect, Fiber, Layer, ManagedRuntime, Stream } from "effect";
import { closeAll, later, open, press, underAct, until } from "./alpha.tsx";
import { scene, type Scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import type { Mount } from "../src/areas.ts";
import assistant from "../src/assistant/index.tsx";
import { CLOUD_TURN_GAP_MS } from "../src/platform/turnGap.ts";
import { phoneVoiceBridge, type VoiceEvent, type VoicePreview, VoiceBridge } from "../src/platform/voice.vibe";

underAct();
afterEach(closeAll);

const mounts: Mount[] = [{ at: "assistant", load: () => import("../src/assistant/index.tsx") }];

async function voiceState(area: ReturnType<typeof assistant.runtime>) {
  return area.runPromise(Effect.flatMap(Voice.Machine, (machine) => machine.get()));
}

async function openTalk(options: { readonly signedIn: boolean; readonly reply?: string; readonly holdAfterTools?: boolean }) {
  const world = { ...scene(), phone: true, signedIn: options.signedIn };
  if (options.reply !== undefined) world.ask.nextReplyChunks = [options.reply];
  if (options.holdAfterTools) world.ask.holdAfterTools = true;
  const mounted = await open(world, mounts);
  const area = assistant.runtime(mounted.alpha);
  await until(mounted.alpha, area, Conversation, ({ ready, observing }) => ready && observing);
  await until(mounted.alpha, area, Voice.Machine, ({ warmed }) => warmed);
  await press("Talk");
  await until(mounted.alpha, area, Voice.Machine, ({ phase, mic, network }) => mic === "On" && network === options.signedIn && phase === "Listening");
  return { world, alpha: mounted.alpha, area };
}

function releaseHeldAsk(world: Scene, nextReply?: string) {
  world.ask.acknowledgment = undefined;
  world.ask.holdAfterTools = false;
  for (const finish of [...world.ask.turns.values()]) finish();
  if (nextReply !== undefined) world.ask.nextReplyChunks = [nextReply];
}

function emitCloudLevels(world: Scene, sessionId: string | undefined, peak: number, count: number) {
  for (let i = 0; i < count; i += 1) world.voice.emitCloud?.({ type: "level", sessionId, peak });
}

function emitLocalLevels(world: Scene, captureId: string | undefined, peak: number, count: number, speechStart = false) {
  for (let i = 0; i < count; i += 1) {
    world.voice.emitLocal?.("liveCaptureFrames", {
      captureId,
      peak,
      ...(speechStart && i === 0 ? { vad: [{ type: "speech-start" }] } : {}),
    });
  }
}

async function startCloudSession(reply: string, options: { readonly holdAfterTools?: boolean; readonly ambientPeak?: number } = {}) {
  const { world, alpha, area } = await openTalk({ signedIn: true, reply, holdAfterTools: options.holdAfterTools });
  const sessionId = world.voice.activeMicSession;
  const playing = Promise.withResolvers<void>();
  world.voice.cloudAudioHold = () => playing.promise;
  if (options.ambientPeak !== undefined) {
    emitCloudLevels(world, sessionId, options.ambientPeak, 8);
    emitCloudLevels(world, sessionId, 0.45, 3);
  }
  world.voice.emitCloud?.({ type: "speech-start", sessionId });
  world.voice.emitCloud?.({ type: "speech-end", sessionId, text: "Tell me a story" });
  await later(alpha, CLOUD_TURN_GAP_MS);
  return { world, alpha, area, sessionId, playing };
}

async function emitIgnoredCloudSpeech(
  world: Scene,
  alpha: Awaited<ReturnType<typeof open>>["alpha"],
  area: ReturnType<typeof assistant.runtime>,
  sessionId: string | undefined,
  hushed: number,
  sample: { readonly peak?: number; readonly start?: boolean; readonly interim: string; readonly final: string },
) {
  if (sample.peak !== undefined) emitCloudLevels(world, sessionId, sample.peak, 5);
  if (sample.start !== false) world.voice.emitCloud?.({ type: "speech-start", sessionId });
  if (sample.peak !== undefined) emitCloudLevels(world, sessionId, sample.peak, 4);
  world.voice.emitCloud?.({ type: "transcript", sessionId, text: sample.interim, final: false });
  world.voice.emitCloud?.({ type: "speech-end", sessionId, text: sample.final });
  await later(alpha, CLOUD_TURN_GAP_MS);
  expect([(await voiceState(area)).phase, world.voice.hushCalls, world.ask.said]).toEqual(["Speaking", hushed, ["Tell me a story"]]);
}

async function withPhoneBridge<T>(world: Scene, run: (bridge: {
  readonly openMic: (session: number, preview?: VoicePreview) => Promise<boolean>;
  readonly closeMic: (session: number, keep: boolean) => Promise<void>;
  readonly flush: () => Promise<void>;
  readonly events: () => readonly VoiceEvent[];
}) => Promise<T>): Promise<T> {
  const runtime = ManagedRuntime.make(Layer.provideMerge(phoneVoiceBridge, fakeWorld(world)));
  const received: VoiceEvent[] = [];
  const flush = async () => {
    for (let i = 0; i < 10; i += 1) await runtime.runPromise(Effect.yieldNow);
  };
  try {
    const service = await runtime.runPromise(Effect.map(VoiceBridge, (bridge) => bridge));
    const fiber = runtime.runFork(Stream.runForEach(service.events, (event) => Effect.sync(() => void received.push(event))));
    await flush();
    const result = await run({
      openMic: (session, preview) => runtime.runPromise(service.openMic(session, false, preview)),
      closeMic: (session, keep) => runtime.runPromise(Effect.asVoid(service.closeMic(session, keep))),
      flush,
      events: () => received,
    });
    await flush();
    await runtime.runPromise(Fiber.interrupt(fiber));
    return result;
  } finally {
    await runtime.dispose();
  }
}

describe("Loud-room voice protection over Cloud Talk", () => {
  it("ignores sound tags over Alpha in a loud room while admitting the owner's barge-in", async () => {
    const { world, alpha, area, sessionId, playing } = await startCloudSession("Once there was a lighthouse on a rocky coast.", { ambientPeak: 0.1 });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.duplex);
    const hushed = world.voice.hushCalls;

    await emitIgnoredCloudSpeech(world, alpha, area, sessionId, hushed, {
      peak: 0.5,
      interim: "[Music]",
      final: "(coughs)",
    });

    world.ask.nextReplyChunks = ["It is noon."];
    emitCloudLevels(world, sessionId, 0.45, 4);
    world.voice.emitCloud?.({ type: "speech-start", sessionId });
    world.voice.emitCloud?.({ type: "transcript", sessionId, text: "what time is it", final: false });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.heard && s.mic === "On");
    expect(world.voice.hushCalls).toBeGreaterThan(hushed);
    playing.resolve();
    world.voice.emitCloud?.({ type: "speech-end", sessionId, text: "What time is it" });
    await later(alpha, CLOUD_TURN_GAP_MS);
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2);
    expect(world.ask.said).toEqual(["Tell me a story", "What time is it"]);
  });

  it("drops Alpha's own echo and stray words when speech-start opened while Thinking before Alpha began speaking", async () => {
    const { world, alpha, area, sessionId, playing } = await startCloudSession("Once there was a lighthouse on the hill.", { holdAfterTools: true });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Thinking");

    world.voice.emitCloud?.({ type: "speech-start", sessionId });
    releaseHeldAsk(world);
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On");

    await emitIgnoredCloudSpeech(world, alpha, area, sessionId, world.voice.hushCalls, {
      start: false,
      interim: "once there was a lighthouse",
      final: "Once there was a lighthouse.",
    });
    playing.resolve();
  });
});

describe("Loud-room voice protection, preview safety, and draining over Local Talk", () => {
  it("admits native barge-in in a loud room, commits immediately on Send, and cancels immediately on Stop", async () => {
    const { world, alpha, area } = await openTalk({ signedIn: false, reply: "Rain starts at six.", holdAfterTools: true });
    const captureId = world.voice.activeMicSession;
    emitLocalLevels(world, captureId, 0.1, 8);

    world.ask.acknowledgment = "Let me check that.";
    world.voice.hearFinal?.("[Music]", { turnId: "t1", levelDbfs: -15 });
    expect(world.ask.said).toEqual([]);

    emitLocalLevels(world, captureId, 0.45, 3, true);
    world.voice.hearFinal?.("Check the weather", { turnId: "t2", levelDbfs: -14 });
    await until(alpha, area, Voice.Machine, ({ phase, mic, queued }) => phase === "Speaking" && mic === "On" && queued > 0);
    const reopenedCaptureId = world.voice.activeMicSession;
    const hushed = world.voice.hushCalls;

    emitLocalLevels(world, reopenedCaptureId, 0.45, 4, true);
    world.voice.hearSoFar?.("wait what time", { turnId: "t4", levelDbfs: -14 });
    await until(alpha, area, Voice.Machine, ({ heard, mic, phase }) => heard && mic === "On" && phase === "Listening");
    expect(world.voice.hushCalls).toBeGreaterThan(hushed);

    releaseHeldAsk(world, "It is noon.");
    const stopsBeforeSend = world.voice.stopLiveCaptureCalls;
    const stopGate = Promise.withResolvers<void>();
    world.voice.liveCaptureStopGate = () => stopGate.promise;
    document.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
    await until(alpha, area, Voice.Machine, ({ phase, mic }) => phase === "Transcribing" && mic === "Closing");
    for (let i = 0; i < 40 && world.voice.stopLiveCaptureCalls === stopsBeforeSend; i += 1) await area.runPromise(Effect.yieldNow);
    world.voice.hearFinal?.("Wait what time is it", { turnId: "t4", levelDbfs: -14 });
    world.voice.liveCaptureStopGate = undefined;
    stopGate.resolve();
    await until(alpha, area, Voice.Machine, ({ phase, sent, mic }) => phase === "Listening" && sent === 2 && mic === "On");
    expect(world.ask.said).toEqual(["Check the weather", "Wait what time is it"]);

    const thirdCaptureId = world.voice.activeMicSession;
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      vi.setSystemTime(Date.now() + 1000);
      emitLocalLevels(world, thirdCaptureId, 0.45, 3, true);
      await until(alpha, area, Voice.Machine, ({ heard }) => heard);
      await press("Stop voice conversation");
      await until(alpha, area, Voice.Machine, ({ phase, sent }) => phase === "Idle" && sent === 2);
      expect(world.ask.said).toEqual(["Check the weather", "Wait what time is it"]);
    } finally {
      vi.useRealTimers();
    }
  });

  it("keeps native live preview alive through a final without words while Thinking and drains closeMic(keep=true)", async () => {
    const previewWorld = { ...scene(), phone: true, signedIn: false };
    let cleared = 0;
    let retired = false;
    const retiredSignal = new AbortController();
    const preview: VoicePreview = {
      show: () => undefined,
      clear: () => { cleared += 1; },
      retire: () => {
        retired = true;
        retiredSignal.abort();
      },
      retired: retiredSignal.signal,
    };
    await withPhoneBridge(previewWorld, async (bridge) => {
      await bridge.openMic(1, preview);
      previewWorld.voice.hearFinal?.("[Music]", { turnId: "sound-thinking" });
      expect([cleared, retired]).toEqual([1, false]);
      previewWorld.voice.hearFinal?.("What time is it", { turnId: "owner-turn", levelDbfs: -20 });
      expect(retired).toBe(true);
    });

    const runDrain = async (keep: boolean) => {
      const world = { ...scene(), phone: true, signedIn: false };
      const stopGate = Promise.withResolvers<void>();
      world.voice.liveCaptureStopGate = () => stopGate.promise;
      return withPhoneBridge(world, async (bridge) => {
        await bridge.openMic(1);
        const closing = bridge.closeMic(1, keep);
        await bridge.flush();
        world.voice.hearFinal?.("Finish my thought", { turnId: "drain-1", levelDbfs: -20 });
        stopGate.resolve();
        await closing;
        await bridge.flush();
        return bridge.events().flatMap((event) => event.kind === "speechEnd" ? [event.text] : []);
      });
    };

    expect(await runDrain(true)).toEqual(["Finish my thought"]);
    expect(await runDrain(false)).toEqual([]);
  });
});
