// @vitest-environment happy-dom
// spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/index.md, "The speech pipeline warms on startup, foreground return and account readiness without opening the microphone"; spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"; spec/app/voice/index.md, "Story: Go where the conversation takes me"; spec/app/voice/index.md, "A spoken reply says a written date, clock time, range and percentage in words"; spec/app/voice/index.md, "A turn Cloud refuses because the account is out of funds ends voice quietly, as Stop does"; spec/app/voice/dictation.md, "Story: Dictate instead of typing"
import { readTurnContext } from "@elizaos/agent";
import { type Context, Effect, Fiber, Layer, ManagedRuntime, Stream } from "effect";
import { TestClock } from "effect/testing";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import * as Plan from "../gen/app__account__plan.effect.vibe";
import * as Session from "../gen/app__account__session.effect.vibe";
import * as Shell from "../gen/app__shell.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import { AccountShelf, authorityOf } from "../src/account/bridge.vibe";
import { notifyLocalSharedPreference } from "../src/platform/sharedStore.vibe";
import { VoiceBridge, classifyVoiceFault, phoneVoiceBridge, refusedForFunds } from "../src/platform/voice.vibe";
import { CLOUD_TURN_GAP_MS } from "../src/platform/turnGap.ts";
import { together, untimed, whole } from "../src/runtime/reactor.vibe";
import { shell } from "../src/shell/shell.vibe";
import { needsResidentAgent, openDictation, placeOf, VoiceWords, voicing } from "../src/voice/voice.vibe";
import { normalizeSpokenDomains } from "../src/voice/spoken-domain.ts";
import { DictationClock } from "../src/voice/dictation-clock.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Toasts } from "../gen/app__notices__toasts.effect.vibe";
import { Machine as Chats } from "../gen/app__assistant__chats.effect.vibe";
import { Machine as Messages } from "../gen/app__messages.effect.vibe";
import { Machine as Phone } from "../gen/app__phone.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Dock } from "../gen/app__assistant__dock.effect.vibe";
import { Machine as Speaker } from "../gen/app__voice__output.effect.vibe";
import { Machine as Locator } from "../gen/app__assistant__context.effect.vibe";
import { Machine as Files } from "../gen/app__files.effect.vibe";
import { Machine as FilePreview } from "../gen/app__files__preview.effect.vibe";
import { Machine as Maps } from "../gen/app__maps.effect.vibe";
import { Machine as Preferences } from "../gen/app__settings__preferences.effect.vibe";
import * as Timers from "../gen/app__clock__timers.effect.vibe";
import type { Mount } from "../src/areas.ts";
import { dictate } from "../src/assistant/dictation.vibe";
import { Talk } from "../src/assistant/talk.vibe";
import { screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import assistant from "../src/assistant/index.tsx";
import files from "../src/files/index.tsx";
import maps from "../src/maps/index.tsx";
import type { Alpha } from "../src/runtime/area.tsx";
import { button, chatAction, closeAll, drawn, fill, later, only, open, press, seen, shownWords, underAct, until as drawnUntil } from "./alpha.tsx";
import { calendarThenReminders, untoldStep } from "./fakes/ask.ts";
import { memoryIndexedDB } from "./fakes/indexeddb.ts";
import { cloudRoute } from "./fakes/maps.ts";
import { publish } from "./fakes/platform.ts";
import { listenerCount, rejection } from "./fakes/phone.ts";
import { installSmsDefault, scene, type Scene } from "./fakes/scene.ts";
import { note, prepared } from "./fakes/notes.ts";
import { alsoPending, askedPage, textReview } from "./fakes/text-review.ts";
import { agentRequest } from "./fakes/calendar.ts";
import { fakeWorld } from "./fakes/world.vibe";
import * as From from "../src/runtime/senders.auth.vibe";
import { deviceReceipts, lastOwnerTurn, reviewProposal, submitTyped } from "./review-support.tsx";

type VoiceRuntime = ManagedRuntime.ManagedRuntime<
  Voice.Machine | VoiceWords | VoiceBridge | Shell.Machine,
  unknown
>;

const opened: VoiceRuntime[] = [];

const pressTalkKey = (key: "Enter" | "Escape") => drawn(() => {
  document.dispatchEvent(new KeyboardEvent("keydown", { key, bubbles: true, cancelable: true }));
});

function bootVoice(world: Scene, saved?: string, version: 2 | 3 = 2): VoiceRuntime {
  localStorage.clear();
  if (saved !== undefined) localStorage.setItem(`alpha/app/voice/index@${version}`, saved);
  const appLayer = Layer.provideMerge(
    whole(together(shell, voicing)),
    fakeWorld(world),
  ) as unknown as Layer.Layer<Voice.Machine | VoiceWords | VoiceBridge | Shell.Machine>;
  const runtime = ManagedRuntime.make(appLayer);
  opened.push(runtime);
  return runtime;
}

async function until<I, S>(
  runtime: VoiceRuntime,
  key: Context.Key<I, { readonly changes: Stream.Stream<S> }>,
  ok: (state: S) => boolean,
): Promise<void> {
  await runtime.runPromise(
    Effect.flatMap(key as unknown as Context.Key<Voice.Machine, { readonly changes: Stream.Stream<S> }>, (machine) =>
      Stream.runHead(Stream.filter(machine.changes, ok))),
  );
}

/** Let `ms` pass on the voice runtime's clock, then let what it woke settle. */
async function advance(runtime: VoiceRuntime, ms: number): Promise<void> {
  await (runtime as unknown as ManagedRuntime.ManagedRuntime<TestClock.TestClock, unknown>).runPromise(TestClock.adjust(ms));
  for (let i = 0; i < 50; i += 1) await runtime.runPromise(Effect.yieldNow);
}

async function untilCondition(runtime: VoiceRuntime, check: () => boolean, detail?: () => unknown): Promise<void> {
  for (let i = 0; i < 400; i += 1) {
    if (check()) return;
    await runtime.runPromise(Effect.yieldNow);
  }
  throw new Error(`Condition did not settle: ${JSON.stringify(detail?.())}`);
}

const readyToRecord = (state: Voice.Voice) => Voice.canStartRecording(state);

const getVoice = (runtime: VoiceRuntime) =>
  runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));

const sendVoice = (runtime: VoiceRuntime, event: Voice.Event) =>
  runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send(event)));

const getShell = (runtime: VoiceRuntime) =>
  runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.get()));

/** The toasts of the Alpha a journey started from its composer: its area runtime shares the app's. */
const getToasts = (runtime: VoiceRuntime) =>
  (runtime as unknown as ManagedRuntime.ManagedRuntime<Toasts, unknown>).runPromise(Effect.flatMap(Toasts, (m) => m.get()));

const sendShell = (runtime: VoiceRuntime, event: Shell.Event) =>
  runtime.runPromise(Effect.flatMap(Shell.Machine, (m) => m.send(event)));

async function startListening(world: Scene): Promise<VoiceRuntime> {
  const { alpha, area: runtime } = await onComposer(world);
  await drawnUntil(alpha, runtime, Conversation, (s) => s.ready);
  await drawnUntil(alpha, runtime, Composer, (s) => s.slot === "Open" && s.binding.owner > 0);
  await until(runtime, Voice.Machine, (s) => s.warmed);
  await sendVoice(runtime, { type: "permissionChanged", grant: "Granted" });
  await startLiveTurn(runtime);
  return runtime;
}

function gateAccountReads(world: Scene, gate: (read: number) => Promise<void> | undefined) {
  let reads = 0;
  world.voice.startupSignIn = {
    status: async ({ environment }) => {
      const { credentialId, userId, organizationId } = world.voice;
      const wait = gate(++reads);
      if (wait) await wait;
      return {
        environment, methodsKnown: true, email: true, sms: false, google: false, googleMode: "browser",
        account: { signedIn: true, userId, organizationId, credentialId, keyExpiresAt: 4_102_444_800_000 },
      };
    },
  };
  return () => reads;
}

// spec/app/voice/index.md, "The microphone opens for the current session only, and a microphone that cannot open fails the conversation"
it.each(["stop", "new session", "sign-in"])("drops a late Cloud microphone credential after %s", async (change) => {
  const world = { ...scene(), phone: true, signedIn: true };
  world.voice.unifiedCloud = true;
  const pending = Promise.withResolvers<void>();
  const reads = gateAccountReads(world, (read) => read === 1 ? pending.promise : undefined);
  const runtime = ManagedRuntime.make(Layer.provideMerge(phoneVoiceBridge, fakeWorld(world)));
  const bridge = await runtime.runPromise(VoiceBridge);
  try {
    const first = runtime.runPromiseExit(bridge.openMic(1, true));
    await vi.waitFor(() => expect(reads()).toBe(1));
    if (change === "sign-in") await runtime.runPromise(bridge.forgetAccount());
    else await runtime.runPromise(bridge.shut(1));
    if (change === "new session") await runtime.runPromise(bridge.openMic(2, true));
    const replacement = world.voice.activeMicSession;
    if (change === "new session") expect(replacement).toBeDefined();
    pending.resolve();
    expect((await first)._tag).toBe("Failure");
    expect(world.voice.unifiedStarts.map((start) => start.sessionId)).toEqual(replacement === undefined ? [] : [replacement]);
    expect(world.voice.unifiedStops).toEqual([]);
    expect(world.voice.activeMicSession).toBe(replacement);
  } finally {
    pending.resolve();
    await runtime.runPromise(bridge.shut(change === "new session" ? 2 : 1));
    await runtime.dispose();
  }
});

async function restoredProvider(world: Scene): Promise<VoiceRuntime> {
  const runtime = bootVoice(world, JSON.stringify({
    ...Voice.initial,
    permission: { grant: "Granted", asked: true },
    route: { ...Voice.initial.route, account: "OwnKey", key: 7, consent: true },
  }));
  await until(runtime, Voice.Machine, (s) => s.warmed && s.route.account === "OwnKey");
  return runtime;
}

async function startLiveTurn(runtime: VoiceRuntime): Promise<void> {
  await sendVoice(runtime, { type: "startTalking", now: untimed });
  await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
}

function waitForRecorder(runtime: VoiceRuntime, expected: Voice.Voice["recorder"]["stage"] | "Prepared") {
  const read = () => runtime.runSync(Effect.flatMap(Voice.Machine, (m) => m.get()));
  return untilCondition(runtime, () => expected === "Prepared" ? readyToRecord(read()) : read().recorder.stage === expected, () => {
    const { recorder, route, prompting, latched } = read();
    return { expected, recorder, account: route.account, prompting, latched };
  });
}

async function recordInComposer(runtime: VoiceRuntime, stage: "Starting" | "Recording" = "Recording"): Promise<void> {
  await sendVoice(runtime, { type: "openRecorder", target: "ComposerField" });
  await waitForRecorder(runtime, "Prepared");
  await sendVoice(runtime, { type: "startRecording" });
  await waitForRecorder(runtime, stage);
}

async function startComposerRecording(world: Scene, stage: "Starting" | "Recording" = "Recording"): Promise<VoiceRuntime> {
  const runtime = bootVoice(world);
  await until(runtime, Voice.Machine, (s) => s.warmed && (world.signedIn
    ? s.route.account === "CloudAccount" && s.route.key > 0 && s.route.consent
    : s.route.account === "SignedOut"));
  await sendVoice(runtime, { type: "permissionChanged", grant: "Granted" });
  await recordInComposer(runtime, stage);
  return runtime;
}

function speakUtterance(world: Scene, text: string): void {
  world.voice.hearFinal?.(text);
}

const preparedFor = (view: string) => (metadata: unknown) => [
  prepared(readTurnContext({ content: { metadata } }).voiceUi?.uiClientId ?? "", view, false),
];

async function askToOpenMessages(world: Scene, answer = "Opening Messages.") {
  const runtime = await startListening(world);
  await until(runtime, Conversation, (s) => s.observing && !s.context.sensitive && s.context.showing.tag === "Home");
  world.ask.nextActions = preparedFor("messages");
  world.ask.nextReplyChunks = [answer];
  world.ask.nextReplyProvisional = true;
  world.ask.nextReplySettled = true;
  return {
    runtime,
    heard: () => world.voice.played.map(({ text }) => text),
    route: () => world.notes.views.map(({ path }) => path),
  };
}

underAct();
afterEach(closeAll);
afterEach(async () => {
  while (opened.length > 0) {
    const rt = opened.pop();
    if (rt !== undefined) await rt.dispose();
  }
  localStorage.clear();
});

describe("Voice Bug 1 & Bug 3 journeys", () => {
  it('Keeps both speech choices with the owner (spec/app/voice/route.md, "Story: Choose where speech is processed")', async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    localStorage.setItem("alpha/app/voice/index@2", JSON.stringify({
      ...Voice.initial,
      permission: { grant: "Granted", asked: true },
      route: { ...Voice.initial.route, account: "OwnKey", key: 7 },
    }));
    const { alpha, area } = await talkingOnComposer(world, (state) => state.disclosing);
    expect(button("Use cloud speech")).toBeUndefined();
    for (const label of ["Use on-device speech", "Cancel Talk"]) {
      const words = `Press ${label}`;
      const offer = screenShown("home", 1, false, true, false, words);
      expect(offer?.description.controls.find((one) => one.label === label)).toMatchObject({ disabled: true });
      const visit = screenVisit(offer, words);
      for (const reviewed of [false, true]) {
        expect(screenRunNow({ type: "screen_press", label }, reviewed, visit)).toBe("ControlNotRun");
      }
    }
    expect(world.voice.startLiveCaptureCalls).toBe(0);
    await press("Use on-device speech");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.route.declined && !state.disclosing);
  });

  // spec/app/voice/index.md, "After a restart only the account and the owner's answer to the disclosure remain"
  it("retires a saved network conversation that had provider consent but no Cloud relay grant", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const route = { ...Voice.initial.route, account: "OwnKey", key: 7, consent: true };
    const permission = { grant: "Granted", asked: true };
    const old = { ...Voice.initial, phase: "Listening", session: 1, turn: 1, heard: true, network: true, mic: "On", engineHeld: true, permission, route };
    expect(Voice.parseState(old)).toBeUndefined();
    expect(Voice.parseState({ ...old, network: false })).toBeDefined();
    const runtime = bootVoice(world, JSON.stringify(old), 3);
    await until(runtime, Voice.Machine, (s) => s.warmed);
    expect(await getVoice(runtime)).toMatchObject({ phase: "Idle", mic: "Off", network: false, permission, route });
    expect(localStorage.getItem("alpha/app/voice/index@3.unreadable")).toBeNull();
    expect([world.voice.startLiveCaptureCalls, world.voice.startCloudSpeechCalls, world.voice.relayWarmups]).toEqual([0, 0, []]);
  });

  // spec/app/voice/index.md, "After a restart only the account and the owner's answer to the disclosure remain"
  it("retains Voice settings from before the recorder kept its preparation state", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const previous = JSON.stringify({
      ...Voice.initial,
      recorder: { stage: "Ready", field: "ComposerField", ticket: 4, clip: false, failure: "NoFailure", words: false, filled: 0 },
      permission: { grant: "Granted", asked: true },
      route: { ...Voice.initial.route, account: "OwnKey", key: 7, limited: true, consent: true, holdKey: 7, holdUntil: 600000 },
    });
    const runtime = bootVoice(world, previous);
    await until(runtime, Voice.Machine, (state) => state.warmed);
    const state = await getVoice(runtime);
    expect(state.recorder.stage).toBe("Closed");
    expect(state.permission.asked).toBe(true);
    expect(state.route).toEqual({ ...Voice.initial.route, account: "OwnKey", key: 7, consent: true });
    expect(localStorage.getItem("alpha/app/voice/index@2")).toBe(previous);
  });

  // spec/app/voice/index.md, "The speech pipeline warms on startup, foreground return and account readiness without opening the microphone"; spec/app/voice/index.md, "Starting asks for the microphone the first time, opens it once it is allowed, and holds the speech engine while talking"
  it("prewarms on startup and foreground, coalesces concurrent probes, holds the speech engine while talking, and warms cloud after consent", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    let releaseProbe: (() => void) | undefined;
    const probeWait = new Promise<void>((resolve) => { releaseProbe = resolve; });
    world.voice.probeGate = () => probeWait;

    const runtime = bootVoice(world);

    await until(runtime, Voice.Machine, (s) => s.warmed);
    await untilCondition(
      runtime,
      () => world.voice.warmSpeechOutputCalls === 1 && world.voice.localSpeechStatusCalls === 1 && world.voice.liveCaptureStatusCalls === 1,
      () => ({ warm: world.voice.warmSpeechOutputCalls, local: world.voice.localSpeechStatusCalls, live: world.voice.liveCaptureStatusCalls }),
    );
    const afterWarm = await getVoice(runtime);
    expect([afterWarm.phase, afterWarm.mic, afterWarm.prompting, world.voice.startLiveCaptureCalls, world.ask.warmUps, world.voice.relayWarmups]).toEqual([
      "Idle", "Off", false, 0, [], [],
    ]);

    const extraProbe = runtime.runPromise(Effect.flatMap(VoiceBridge, (b) => b.probeStatus(true)));
    releaseProbe?.();
    const probed = await extraProbe;
    expect(probed).toEqual({ ready: false, ttsReady: true, liveCapture: true });
    expect([world.voice.warmSpeechOutputCalls, world.voice.localSpeechStatusCalls, world.voice.liveCaptureStatusCalls]).toEqual([1, 1, 1]);

    const cached = await runtime.runPromise(Effect.flatMap(VoiceBridge, (b) => b.probeStatus(true)));
    expect(cached).toEqual({ ready: false, ttsReady: true, liveCapture: true });
    expect([world.voice.localSpeechStatusCalls, world.voice.liveCaptureStatusCalls]).toEqual([1, 1]);

    await sendVoice(runtime, { type: "permissionChanged", grant: "Granted" });
    await startLiveTurn(runtime);
    const listening = await getVoice(runtime);
    // spec/app/voice/index.md, "On-device Talk audio stays in the current owner's native capture and resident recognizer": opening the microphone checks the resident route again, beside the warm-up's cached probe.
    expect([listening.engineHeld, world.voice.engineHeld, world.voice.holdEngineCalls, world.voice.liveCaptureStatusCalls, world.voice.startLiveCaptureCalls]).toEqual([
      true, true, 1, 2, 1,
    ]);

    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");
    const stopped = await getVoice(runtime);
    expect([stopped.engineHeld, world.voice.engineHeld, world.voice.releaseEngineHoldCalls]).toEqual([false, false, 1]);

    world.voice.probeGate = undefined;
    await seen(false);
    await seen(true);
    await untilCondition(runtime, () => world.voice.warmSpeechOutputCalls === 2 && world.voice.liveCaptureStatusCalls === 3);

    world.signedIn = true;
    world.voice.signedInHere?.();
    await until(runtime, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    await sendVoice(runtime, { type: "returned" });
    await untilCondition(runtime, () => world.voice.relayWarmups.length >= 1);
    expect([world.ask.warmUps, [...new Set(world.voice.relayWarmups)], world.voice.startCloudSpeechCalls]).toEqual([[], ["production"], 0]);
  });

  // spec/app/voice/index.md, "The speech pipeline warms on startup, foreground return and account readiness without opening the microphone"
  it("keeps a restored provider grant on the phone even with a signed-in Cloud relay", async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    const runtime = await restoredProvider(world);
    await untilCondition(runtime, () => world.voice.warmSpeechOutputCalls > 0);
    expect([world.voice.startLiveCaptureCalls, world.voice.relayWarmups]).toEqual([0, []]);
    await startLiveTurn(runtime);
    const listening = await getVoice(runtime);
    expect([listening.network, world.voice.startLiveCaptureCalls, world.voice.startCloudSpeechCalls]).toEqual([false, 1, 0]);
    expect([world.voice.unifiedStarts, world.voice.unifiedContexts, world.voice.relayWarmups]).toEqual([[], [], []]);
    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");
    await recordInComposer(runtime);
    const recording = await getVoice(runtime);
    const ticket = recording.recorder.ticket;
    expect(Voice.stopRecording(recording, 0).out).toEqual([{ tag: "Transcribe", ticket, network: false, automatic: false }]);
    expect(Voice.recordingStopped(recording, ticket, true, 0).out).toEqual([{ tag: "Transcribe", ticket, network: false, automatic: true }]);
    const parked = Voice.recordingStopped(recording, ticket, false, 0).state;
    expect(Voice.canTranscribeAgain(parked, 0)).toBe(true);
    expect(Voice.transcribeAgain(parked, 0).out).toEqual([{ tag: "Transcribe", ticket: ticket + 1, network: false, automatic: false }]);
    world.voice.dictationTranscript = "Keep this here";
    await sendVoice(runtime, { type: "stopRecording", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Review");
    expect(world.voice.dictationClips).toHaveLength(1);
    expect([world.voice.startCloudSpeechCalls, world.voice.unifiedStarts, world.voice.relayWarmups]).toEqual([0, [], []]);
  });

  // spec/app/voice/index.md, "Signing in, out or to another account changes the route, invalidates warmup, and ends a running conversation"
  it("retires a restored provider conversation on owner switch without adopting the Cloud relay", async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.credentialId = "cred-first";
    const runtime = await restoredProvider(world);
    const observed = () => {
      const { phase, mic, latched, disclosing, route } = runtime.runSync(Effect.flatMap(Voice.Machine, (m) => m.get()));
      return { phase, mic, latched, disclosing, consent: route.consent, subscribed: listenerCount("ElizaSignIn", "signInSettled") };
    };
    await untilCondition(runtime, () => world.voice.signedInHere !== undefined && observed().subscribed > 0, observed);
    await startLiveTurn(runtime);
    expect(world.voice.activeMicSession).toBeDefined();
    world.voice.credentialId = "cred-second";
    world.voice.signedInHere?.();
    await untilCondition(runtime, () => {
      const { phase, mic } = observed();
      return phase === "Idle" && mic === "Off";
    }, observed);
    const retired = await getVoice(runtime);
    expect(retired.route).toMatchObject({ account: "OwnKey", key: 7, consent: false, declined: false });
    expect([world.voice.activeMicSession, world.voice.unifiedStarts, world.voice.relayWarmups]).toEqual([undefined, [], []]);
    expect(Voice.canStartTalking(retired, untimed)).toBe(true);
    await sendVoice(runtime, { type: "startTalking", now: untimed });
    await untilCondition(runtime, () => observed().disclosing, observed);
    expect([world.voice.startLiveCaptureCalls, world.voice.startCloudSpeechCalls]).toEqual([1, 0]);
  });

  // spec/app/voice/index.md, "Signing in, out or to another account changes the route, invalidates warmup, and ends a running conversation"
  it("retires provider Talk when sign-in settles during the first account read", async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    const first = Promise.withResolvers<void>();
    const reads = gateAccountReads(world, (read) => read === 1 ? first.promise : undefined);
    const runtime = await restoredProvider(world);
    try {
      await untilCondition(runtime, () => reads() > 0);
      await startLiveTurn(runtime);
      expect(world.voice.activeMicSession).toBeDefined();
      world.voice.credentialId = "cred-replaced";
      world.voice.signedInHere?.();
    } finally {
      first.resolve();
    }
    await untilCondition(runtime, () => reads() > 1 && world.voice.activeMicSession === undefined, () => ({ reads: reads() }));
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle" && s.mic === "Off");
    expect((await getVoice(runtime)).route).toMatchObject({ account: "OwnKey", key: 7, consent: false, declined: false });
    expect([world.voice.startCloudSpeechCalls, world.voice.unifiedStarts, world.voice.relayWarmups]).toEqual([0, [], []]);
  });

  // spec/app/voice/index.md, "Signing in, out or to another account changes the route, invalidates warmup, and ends a running conversation"
  it.each(["Starting", "Recording", "Transcribing", "Recorded", "Review"] as const)("discards the previous owner's %s dictation on account change", async (stage) => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.voice.dictationInFront = stage !== "Recorded";
    world.voice.dictationTranscript = "Previous owner's words";
    let cancelled = 0;
    world.voice.recordingCancelGate = () => { cancelled += 1; return Promise.resolve(); };
    const reply = Promise.withResolvers<void>();
    let pending = false;
    const hold = () => { pending = true; return reply.promise; };
    if (stage === "Starting") world.voice.recordingStartGate = hold;
    if (stage === "Transcribing") world.voice.transcriptionGate = hold;
    let runtime: VoiceRuntime;
    let before: Voice.Voice;
    try {
      runtime = await startComposerRecording(world, stage === "Starting" ? "Starting" : "Recording");
      await untilCondition(runtime, () => listenerCount("ElizaSignIn", "signInSettled") > 0);
      if (stage !== "Starting" && stage !== "Recording") world.voice.finishRecording?.();
      if (stage === "Starting" || stage === "Transcribing") await untilCondition(runtime, () => pending);
      await waitForRecorder(runtime, stage);
      before = await getVoice(runtime);
      expect(before.route.account).toBe("SignedOut");
      if (stage === "Review") expect(runtime.runSync(VoiceWords).memory.dictatedText).toBe("Previous owner's words");
      world.signedIn = true;
      world.voice.signedInHere?.();
      await waitForRecorder(runtime, "Closed");
    } finally {
      world.voice.recordingStartGate = undefined;
      world.voice.transcriptionGate = undefined;
      reply.resolve();
    }
    const { memory } = runtime.runSync(VoiceWords);
    const { ticket } = before.recorder;
    const { route } = await getVoice(runtime);
    expect(route.account).toBe("CloudAccount");
    expect(route.key).toBeGreaterThan(0);
    const changed = Voice.accountChanged(before, "CloudAccount", route.key);
    expect(changed.out).toEqual([{ tag: "Abandon", recording: ticket }]);
    expect(Voice.stepChangingAccountsDiscardsDictation(before, "accountChanged", changed.state, changed.out)).toBe(true);
    expect(Voice.stepChangingAccountsDiscardsDictation(before, "accountChanged", changed.state, [])).toBe(false);
    await untilCondition(runtime, () => cancelled === 1 && memory.dictatedText === "");
    const after = await getVoice(runtime);
    expect(after.recorder).toMatchObject({ ticket: ticket + 1, clip: false, words: false, filled: before.recorder.filled });
    expect(Voice.canRecordingStopped(after, ticket, true, 0)).toBe(false);
    expect(Voice.canTranscribed(after, ticket, "NoFailure")).toBe(false);
    expect(Voice.canTranscribeAgain(after, 0)).toBe(false);
    expect(Voice.canFill(after)).toBe(false);
    expect(memory.dictatedDurationMs).toBeUndefined();
    if (pending) {
      await recordInComposer(runtime);
      expect([memory.dictatedText, memory.dictatedDurationMs]).toEqual(["", undefined]);
      world.voice.dictationTranscript = "New owner's words";
      await sendVoice(runtime, { type: "stopRecording", now: untimed });
      await waitForRecorder(runtime, "Review");
      expect((await getVoice(runtime)).route).toEqual(route);
      expect(memory.dictatedText).toBe("New owner's words");
    }
  });

  // spec/app/voice/index.md, "Using the transcript fills the field dictation started in, and dictation never sends"
  it("fills only the originating editor and drops the clip exactly once for every dictation field", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    let cancelled = 0;
    world.voice.recordingCancelGate = () => { cancelled += 1; return Promise.resolve(); };
    const runtime = bootVoice(world);
    await until(runtime, Voice.Machine, (s) => s.warmed);
    await sendVoice(runtime, { type: "permissionChanged", grant: "Granted" });
    const edits: string[] = [];
    const expected: string[] = [];
    for (const field of ["ComposerField", "MessagesBar", "NoteField", "PhoneBar", "ContactsBar"] as const) {
      const recorder: Voice.Voice["recorder"] = {
        ...Voice.initial.recorder, field, stage: "Review", preparation: "Prepared", ticket: 4, clip: true, words: true,
      };
      const before = { ...Voice.initial, recorder };
      expect(Voice.canFill(before)).toBe(true);
      expect(Voice.canChooseNetworkSpeech(before, false)).toBe(false);
      const { state, out } = Voice.fill(before);
      expect(out).toEqual([{ tag: "Fill", field, filling: 1 }, { tag: "Abandon", recording: 4 }]);
      expect(Voice.stepDictationFillsItsOwnField(before, state, out)).toBe(true);
      expect(Voice.canFill(state)).toBe(false);

      const transcript = "Draft " + (expected.length + 1);
      world.voice.dictationTranscript = transcript;
      expected.push(field + ": " + transcript);
      expect(await runtime.runPromise(openDictation(field, (text) => Effect.sync(() => {
        edits.push(field + ": " + text);
      })))).toBe(true);
      await waitForRecorder(runtime, "Prepared");
      await sendVoice(runtime, { type: "startRecording" });
      await waitForRecorder(runtime, "Recording");
      await sendVoice(runtime, { type: "stopRecording", now: untimed });
      if (field !== "MessagesBar") {
        await waitForRecorder(runtime, "Review");
        expect(edits).toEqual(expected.slice(0, -1));
        await sendVoice(runtime, { type: "fill" });
      }
      await waitForRecorder(runtime, "Closed");
      await untilCondition(runtime, () => edits.length === expected.length && cancelled === expected.length);
      expect(edits).toEqual(expected);
      expect(runtime.runSync(VoiceWords).memory.dictatedText).toBe("");
      expect((await getVoice(runtime)).sent).toBe(0);
    }
  });

  // spec/app/voice/index.md, "Cloud's plan and rate limits are recorded on the route"
  it("uses the speech plugin's own refusals and bounded Retry-After for the current relay alone", () => {
    const voice = Voice.accountChanged(Voice.initial, "CloudAccount", 7).state;
    const live: Voice.Voice = { ...voice, phase: "Listening", network: true, mic: "On", session: 1, turn: 1,
      permission: { grant: "Granted", asked: true }, engineHeld: true };
    expect(refusedForFunds({ code: "voice-http-402" })).toBe(true);
    expect(refusedForFunds({ code: "voice-http-403" })).toBe(false);
    expect(refusedForFunds({ message: "not insufficient_credits" })).toBe(false);
    for (const [code, fault, wait] of [
      ["voice-http-401", "SignInNeeded", 0],
      ["voice-http-403", "AccountRefused", 600_000],
      ["voice-http-429", "RateLimited", 720_000],
    ] as const) {
      const error = { code, data: { retryAfterMs: 720_000 } };
      const { fault: classified, waitMs } = classifyVoiceFault(error, true);
      expect(classified).toBe(fault);
      expect(classifyVoiceFault(error, false)).toEqual({ fault: "NotTheNetwork", waitMs: 0 });
      expect(Voice.canSpeechFailed(live, 2, classified, waitMs, true, 100)).toBe(false);
      const after = Voice.speechFailed(live, 1, classified, waitMs, true, 100).state;
      expect(after.network).toBe(false);
      expect(after.route.holdUntil).toBe(wait ? wait + 100 : 0);
      expect(Voice.stepSpeechLimitsFollowTheCurrentRelay(live, "speechFailed", after)).toBe(true);
      if (wait) expect(Voice.onNetwork(after.route, wait + 99)).toBe(false);
      expect(Voice.onNetwork(after.route, wait + 100)).toBe(true);
      const phone = { ...live, network: false, route: after.route };
      expect(Voice.speechFailed(phone, 1, "NotTheNetwork", 0, false, 101).state.route).toEqual(after.route);
      expect(Voice.speechFailed(live, 1, classified, waitMs, false, 100).state.route.holdUntil).toBe(0);
    }
  });

  // spec/app/voice/index.md, "The owner can agree to network speech, or withdraw, in Settings while no conversation runs"
  it("accepts a choice only for an idle, released conversation and a real Cloud route", async () => {
    const cloud = Voice.accountChanged(Voice.initial, "CloudAccount", 7).state;
    const local = Voice.chooseNetworkSpeech(cloud, false);
    expect(Voice.onNetwork(local.route, 0)).toBe(false);
    expect(Voice.canChooseNetworkSpeech(local, true)).toBe(true);
    const allowed = Voice.chooseNetworkSpeech(local, true);
    expect(Voice.stepSettingsCannotGrantAnotherRoute(local, "chooseNetworkSpeech", allowed)).toBe(true);
    expect(Voice.onNetwork(allowed.route, 0)).toBe(true);
    expect(Voice.canChooseNetworkSpeech(Voice.initial, true)).toBe(false);
    for (const change of [{ phase: "Listening" }, { phase: "Stopping" }, { latched: true }, { prompting: true }] as const) {
      for (const agree of [true, false]) expect(Voice.canChooseNetworkSpeech({ ...cloud, ...change }, agree)).toBe(false);
    }

    const world = { ...scene(), phone: true, signedIn: true };
    const runtime = bootVoice(world);
    await until(runtime, Voice.Machine, (s) => s.warmed && s.route.account === "CloudAccount" && s.route.consent);
    await sendVoice(runtime, { type: "chooseNetworkSpeech", agree: false });
    await startLiveTurn(runtime);
    expect([world.voice.startLiveCaptureCalls, world.voice.startCloudSpeechCalls]).toEqual([1, 0]);
    await expect(sendVoice(runtime, { type: "chooseNetworkSpeech", agree: true })).rejects.toBeDefined();
    expect((await getVoice(runtime)).route.declined).toBe(true);
    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle" && !s.latched);
    await sendVoice(runtime, { type: "chooseNetworkSpeech", agree: true });
    await startLiveTurn(runtime);
    expect(world.voice.cloudStarts).toEqual([{ environment: "production", credentialId: world.voice.credentialId }]);
  });

  it("blocks Settings writes during Talk and saves a signed-out preference only after release", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await talkingOnComposer(world);
    const shelf = alpha.runtime.runSync(AccountShelf);
    const before = shelf.snapshot().voiceMode;
    const mode = before === "cloud" ? "local" : "cloud";
    const choose = () => alpha.runtime.runPromise(shelf.setVoiceMode(mode, true));
    expect(shelf.voiceChoice.get()?.busy()).toBe(true);
    expect(await choose()).toBe(false);
    expect(shelf.snapshot().voiceMode).toBe(before);
    await press("Open conversation");
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (v) => v.phase === "Idle" && !v.latched);
    await drawn(() => vi.waitFor(() => expect(shelf.voiceChoice.get()?.busy()).toBe(false)));
    await drawn(async () => { expect(await choose()).toBe(true); });
    expect(shelf.snapshot().voiceMode).toBe(mode);
    const current = area.runSync(Voice.Machine.use((m) => m.get()));
    expect(Voice.onNetwork(current.route, 0)).toBe(false);
    expect(world.voice.activeMicSession).toBeUndefined();
  });

  // spec/app/voice/route.md, "A hold belongs to the account or key it was placed for"
  it.each([false, true])("clears the old Cloud limit and service hold on a new sign-in even with the same numeric routing key (rate limited %s)", async (limited) => {
    const route = { ...Voice.initial.route, account: "CloudAccount" as const, key: 7, consent: true, limited: true, holdKey: 7, holdUntil: 60_000 };
    const previous = { ...Voice.initial, route };
    expect(Voice.onNetwork(route, 0)).toBe(false);
    for (const key of [7, 8]) {
      const fresh = Voice.accountChanged(previous, "CloudAccount", key).state;
      expect(fresh.route).toEqual({ ...Voice.initial.route, account: "CloudAccount", key, consent: true });
      expect(Voice.onNetwork(fresh.route, 0)).toBe(true);
    }
    expect(Voice.accountChanged(previous, "SignedOut", 0).state.route).toEqual(Voice.initial.route);

    const world = { ...scene(), phone: true, signedIn: true };
    const runtime = bootVoice(world);
    await until(runtime, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    await untilCondition(runtime, () => listenerCount("ElizaSignIn", "signInSettled") > 0);
    await startLiveTurn(runtime);
    const first = await getVoice(runtime);
    expect(first.network).toBe(true);
    if (limited) {
      const failed = await sendVoice(runtime, {
        type: "speechFailed", session: first.session, fault: "RateLimited", wait: 60_000, deviceReady: true, now: untimed,
      });
      expect(failed.state.route.holdKey).toBe(first.route.key);
      expect(failed.state.route.holdUntil).toBeGreaterThan(0);
    } else {
      world.voice.emitCloud?.({ sessionId: world.voice.activeMicSession ?? "", type: "error", code: "network_timeout" });
    }
    await until(runtime, Voice.Machine, (s) => s.mic === "On" && !s.network && s.route.holdUntil > 0);
    const held = (await getVoice(runtime)).route;
    expect(held).toEqual({ ...first.route, holdKey: first.route.key, holdUntil: world.now + 60_000 });
    expect(Voice.onNetwork(held, world.now)).toBe(false);

    world.voice.userId = "user-2";
    world.voice.signedInHere?.();
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle" && s.mic === "Off" && s.warmed);
    expect((await getVoice(runtime)).route).toEqual(first.route);
    expect(world.voice.activeMicSession).toBeUndefined();
    await startLiveTurn(runtime);
    expect([(await getVoice(runtime)).network, world.voice.startCloudSpeechCalls]).toEqual([true, 2]);
    expect(world.voice.cloudStarts.map((start) => start.credentialId)).toEqual([world.voice.credentialId, world.voice.credentialId]);
    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "Audio leaves the phone only on a route the owner agreed to"
  it("requires a Cloud grant for every relay effect, including a grant recovered after restart", async () => {
    const cloud: Voice.Voice = { ...Voice.initial, route: { ...Voice.initial.route, account: "CloudAccount", key: 7, consent: true } };
    const direct: Voice.Voice = { ...cloud, route: { ...cloud.route, account: "OwnKey" } };
    const effects: Voice.Effect[] = [
      { tag: "Prewarm", network: true },
      { tag: "Listen", session: 1, network: true },
      { tag: "Send", session: 1, turn: 1, network: true },
    ];
    for (const effect of effects) {
      expect(Voice.stepAudioLeavesOnlyWithConsent(cloud, cloud, [effect])).toBe(true);
      expect(Voice.stepAudioLeavesOnlyWithConsent(cloud, direct, [effect])).toBe(false);
      expect(Voice.stepAudioLeavesOnlyWithConsent(direct, cloud, [effect])).toBe(false);
      expect(Voice.stepAudioLeavesOnlyWithConsent({ ...cloud, route: { ...cloud.route, key: 8 } }, cloud, [effect])).toBe(false);
    }
    const forbidden: Voice.Effect = { tag: "Transcribe", ticket: 1, network: true, automatic: false };
    expect(Voice.stepAudioLeavesOnlyWithConsent(cloud, cloud, [forbidden])).toBe(false);
    expect(Voice.stepAudioLeavesOnlyWithConsent(direct, direct, [forbidden])).toBe(false);
    expect(Voice.onNetwork(cloud.route, 0)).toBe(true);
    expect(Voice.onNetwork({ ...cloud.route, key: 0 }, 0)).toBe(false);
    expect(Voice.onNetwork({ ...cloud.route, declined: true }, 0)).toBe(false);
    expect(Voice.onNetwork({ ...cloud.route, consent: false }, 0)).toBe(false);
    expect(Voice.onNetwork(direct.route, 0)).toBe(false);
    expect(Voice.onNetwork({ ...direct.route, account: "OwnKeyWithoutVoice" }, 0)).toBe(false);
    expect(Voice.alwaysANetworkConversationHasConsent({ ...direct, phase: "Listening", network: true })).toBe(false);
    expect(Voice.canChooseNetworkSpeech(direct, true)).toBe(false);
    const waiting = Voice.startTalking({ ...direct, route: { ...direct.route, consent: false } }, 0).state;
    expect(Voice.canAnswerDisclosure(waiting, true, 0)).toBe(false);
    expect(Voice.canAnswerDisclosure(waiting, false, 0)).toBe(true);

    const signedIn = bootVoice({ ...scene(), phone: true, signedIn: true });
    await until(signedIn, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    await sendVoice(signedIn, { type: "permissionChanged", grant: "Granted" });
    const granted = await getVoice(signedIn);
    await opened.pop()?.dispose();

    const world = { ...scene(), phone: true, signedIn: true };
    const restored = bootVoice(world, JSON.stringify(granted), 3);
    await untilCondition(restored, () => world.voice.relayWarmups.length > 0);
    expect(await getVoice(restored)).toMatchObject({ route: granted.route, phase: "Idle", mic: "Off", permission: granted.permission });
    expect(world.voice.cloudStarts).toEqual([]);
    await startLiveTurn(restored);
    expect((await getVoice(restored)).network).toBe(true);
    expect(world.voice.cloudStarts).toEqual([{ environment: "production", credentialId: world.voice.credentialId }]);
    await sendVoice(restored, { type: "stop", keyboard: false });
    await until(restored, Voice.Machine, (s) => s.phase === "Idle");
    await sendVoice(restored, { type: "chooseNetworkSpeech", agree: false });
    await startLiveTurn(restored);
    expect([(await getVoice(restored)).network, world.voice.startLiveCaptureCalls, world.voice.startCloudSpeechCalls]).toEqual([false, 1, 1]);
    await sendVoice(restored, { type: "stop", keyboard: false });
    await until(restored, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "Audio leaves the phone only on a route the owner agreed to"
  it("withholds a contradictory saved grant until the current sign-in is read", async () => {
    const cloud: Voice.Voice = { ...Voice.initial, route: { ...Voice.initial.route, account: "CloudAccount", key: 7, consent: true } };
    const world = { ...scene(), phone: true, signedIn: true };
    const pending = Promise.withResolvers<void>();
    const reads = gateAccountReads(world, () => pending.promise);
    const saved = { ...cloud, permission: { grant: "Granted", asked: true }, route: { ...cloud.route, declined: true } };
    const runtime = bootVoice(world, JSON.stringify(saved), 3);
    try {
      await until(runtime, Voice.Machine, (s) => s.warmed);
      await untilCondition(runtime, () => reads() > 0);
      expect((await getVoice(runtime)).route).toEqual(saved.route);
      await startLiveTurn(runtime);
      expect((await getVoice(runtime)).network).toBe(false);
      expect([world.voice.startLiveCaptureCalls, world.voice.cloudStarts, world.voice.unifiedStarts, world.voice.relayWarmups])
        .toEqual([1, [], [], []]);
    } finally {
      pending.resolve();
    }
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle" && s.warmed && s.route.key !== saved.route.key && s.route.consent);
    await startLiveTurn(runtime);
    expect(world.voice.cloudStarts).toEqual([{ environment: "production", credentialId: world.voice.credentialId }]);
  });

  it('returns quietly to idle when local Talk is unavailable before opening the microphone (spec/app/voice/index.md, "The microphone opens for the current session only, and a microphone that cannot open fails the conversation"; spec/app/voice/index.md, "A failed conversation ends quietly: why it failed is kept only until voice returns to idle, and nothing is shown")', async () => {
    const world = { ...scene(), phone: true };
    world.voice.nativeTransport = false;
    const runtime = bootVoice(world);
    await until(runtime, Voice.Machine, (s) => s.warmed);
    await sendVoice(runtime, { type: "permissionChanged", grant: "Granted" });
    const before = (await getVoice(runtime)).session;
    await sendVoice(runtime, { type: "startTalking", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.session > before && s.phase === "Idle");
    const stopped = await getVoice(runtime);
    expect([stopped.mic, stopped.failure, stopped.engineHeld, world.voice.activeMicSession, world.voice.startLiveCaptureCalls]).toEqual(["Off", "NoFailure", false, undefined, 0]);
  });

  it('recognizes the same recorded clip after a failed attempt (spec/app/voice/index.md, "Story: Dictate into a field")', async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.transcriptionFailures = 1;
    const runtime = await startComposerRecording(world);
    const recording = await getVoice(runtime);
    const ticket = recording.recorder.ticket;
    expect(Voice.onNetwork(recording.route, 0)).toBe(true);
    expect(Voice.stopRecording(recording, 0).out).toEqual([{ tag: "Transcribe", ticket, network: false, automatic: false }]);
    expect(Voice.recordingStopped(recording, ticket, true, 0).out).toEqual([{ tag: "Transcribe", ticket, network: false, automatic: true }]);
    await sendVoice(runtime, { type: "stopRecording", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Recorded");
    const failed = await getVoice(runtime);
    expect(failed.recorder.failure).toBe("Recognition");
    expect(Voice.transcribeAgain(failed, 0).out).toEqual([{ tag: "Transcribe", ticket: ticket + 1, network: false, automatic: false }]);
    await sendVoice(runtime, { type: "transcribeAgain", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Review");
    const reviewed = await getVoice(runtime);
    expect([reviewed.recorder.words, reviewed.sent]).toEqual([true, 0]);
    expect(world.voice.dictationClips).toHaveLength(2);
    expect(world.voice.dictationClips[0]).toBe(world.voice.dictationClips[1]);
    expect([world.voice.startCloudSpeechCalls, world.voice.unifiedStarts]).toEqual([0, []]);
    expect(runtime.runSync(VoiceWords).memory.dictatedDurationMs).toBe(59_000);
  });

  // spec/app/voice/index.md, "The phone transcribes dictation clips locally, including retries"
  it("recognizes one native completion even when a stale recording ID follows it before Start returns", async () => {
    const world = { ...scene(), phone: true };
    const runtime = await startComposerRecording(world);
    await sendVoice(runtime, { type: "closeRecorder" });

    world.voice.recordingStartGate = () => {
      world.voice.finishRecording?.();
      world.voice.emitLocal?.("recordingStopped", { recordingId: "retired-native-id", status: "failed" });
      return Promise.resolve();
    };
    await sendVoice(runtime, { type: "openRecorder", target: "ComposerField" });
    await until(runtime, Voice.Machine, readyToRecord);
    await sendVoice(runtime, { type: "startRecording" });
    await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Review");
    expect(world.voice.dictationClips).toEqual(["rec-2"]);
    expect((await getVoice(runtime)).sent).toBe(0);
  });

  // spec/app/voice/index.md, "The phone transcribes dictation clips locally, including retries"
  it("keeps a confirmed clip when obscured and never offers a recognition retry for a refused stop", async () => {
    const world = { ...scene(), phone: true };
    world.voice.dictationInFront = false;
    const runtime = await startComposerRecording(world);
    world.voice.finishRecording?.();
    await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Recorded");
    expect(world.voice.dictationClips).toEqual([]);
    world.voice.dictationInFront = true;
    await sendVoice(runtime, { type: "transcribeAgain", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Review");
    expect(world.voice.dictationClips).toEqual(["rec-1"]);

    await sendVoice(runtime, { type: "recordAgain" });
    world.voice.refuseRecordingStop = true;
    await sendVoice(runtime, { type: "startRecording" });
    await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Recording");
    await sendVoice(runtime, { type: "stopRecording", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Closed");
    const closed = await getVoice(runtime);
    expect([closed.recorder.clip, Voice.canTranscribeAgain(closed, untimed)]).toEqual([false, false]);
    expect(world.voice.dictationClips).toEqual(["rec-1"]);
  });

  // spec/app/voice/index.md, "Alpha's reply is spoken a sentence at a time, sentences streamed before the reply is complete included, and only for the current turn"; spec/app/voice/index.md, "A spoken reply says a written date, clock time, range and percentage in words"
  it("streams multi-sentence replies incrementally with append chaining, says dates and times in words, and returns to listening", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.nextReplyChunks = [
      "First sentence is ready. ",
      "Second sentence follows immediately! ",
      "Final sentence wraps up.",
    ];
    const runtime = await startListening(world);
    expect(world.ask.opened).toBe(0);

    speakUtterance(world, "Give me an update");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);

    expect(world.voice.spoken.map((one) => ({ text: one.text, append: one.append }))).toEqual([
      { text: "First sentence is ready.", append: false },
      { text: "Second sentence follows immediately!", append: true },
      { text: "Final sentence wraps up.", append: true },
    ]);
    expect(world.voice.engineHeld).toBe(true);
    expect([...world.ask.kept.values()].map((chat) => chat.title)).toEqual(["Ask Alpha"]);

    world.ask.nextReplyChunks = [
      "Sun, Nov 22:\n",
      "Dentist Mon, Nov 23 at 3:30 pm, about 5–10 minutes. ",
      "Then 9:05 to 10:00, and lunch at 12 pm. Battery is at 80%.",
    ];
    speakUtterance(world, "What is on my calendar");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 2 && s.turn === 3);
    expect(world.voice.spoken.slice(3).map((one) => one.text)).toEqual([
      "Sunday, November twenty-second.",
      "Dentist Monday, November twenty-third at three thirty P M, about 5 to 10 minutes.",
      "Then nine oh five to ten o'clock, and lunch at noon.",
      "Battery is at 80 percent.",
    ]);
    expect(world.ask.kept.get("c1")?.messages.at(-1)?.text).toBe("Sun, Nov 22:\nDentist Mon, Nov 23 at 3:30 pm, about 5–10 minutes. Then 9:05 to 10:00, and lunch at 12 pm. Battery is at 80%.");

    const withAbbreviations = ["Dentist Mon.", " Se", "pt. 0", "7 from 2 p.", " m. to", " 3 p.m. Bring 5–10.", " Call again at 4 P.M. ", "tomorrow!"];
    const spokenAbbreviations = ["Dentist Monday, September seventh from two P M to three P M.", "Bring 5 to 10.", "Call again at four P M tomorrow!"];
    for (const [index, provisional] of [false, true].entries()) {
      const from = world.voice.spoken.length;
      world.ask.nextReplyChunks = withAbbreviations;
      world.ask.nextReplyProvisional = provisional;
      speakUtterance(world, "Read me another day");
      await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 3 + index && s.turn === 4 + index);
      expect(world.voice.spoken.slice(from).map((one) => one.text)).toEqual(spokenAbbreviations);
      expect(world.ask.kept.get("c1")?.messages.at(-1)?.text).toBe(withAbbreviations.join(""));
    }

    const written = [
      "Ages 8-12 welcome. Pages 10-20.\n",
      "Standup at 9:00\n- 10:00 Review.\n",
      "Items 3\n- 5 left. ",
      "Call 555-123-4567 on 2026-11-24 at UTC+01:00, if you may 3 times.",
    ];
    const from = world.voice.spoken.length;
    world.ask.nextReplyChunks = written;
    speakUtterance(world, "Anything else");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 5 && s.turn === 6);
    expect(world.voice.spoken.slice(from).map((one) => one.text)).toEqual([
      "Ages 8 to 12 welcome.",
      "Pages 10 to 20.",
      "Standup at nine o'clock - ten o'clock Review.",
      "Items 3 - 5 left.",
      "Call 555-123-4567 on 2026-11-24 at UTC+01:00, if you may 3 times.",
    ]);
    expect(world.ask.kept.get("c1")?.messages.at(-1)?.text).toBe(written.join(""));

    // spec/app/assistant/reply.md, "The agent's turn tag is never drawn, copied, quoted, emailed or spoken, and a reply still being written holds back what may become one"
    const tagged = [[["Sure.\n[answer] Paris"], ["Sure.", "Paris"]], [["Paris. [answer]"], ["Paris."]], [["<promise> One sec."], ["One sec."]], [["[ans", "wer] Paris"], ["Paris"]], [["[answer", "](https://example.com) is a link."], ["answer is a link."]]] as const;
    for (const [index, [chunks, heard]] of tagged.entries()) {
      const before = world.voice.spoken.length;
      world.ask.nextReplyChunks = chunks;
      speakUtterance(world, "Capital of France");
      await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 6 + index && s.turn === 7 + index);
      expect(world.voice.spoken.slice(before).map((one) => one.text)).toEqual(heard);
    }
  });

  // spec/app/assistant/reply.md, "The planning label shows until the first settled text, and provisional text is neither shown nor spoken"
  it("says the reply the agent decided as soon as it arrives, before the stored reply, never its provisional text, and each sentence once", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const ready = Promise.withResolvers<void>();
    const done = Promise.withResolvers<void>();
    world.ask.nextReplyChunks = ["You're clear tomorrow. ", "Nothing is booked."];
    world.ask.nextReplyProvisional = true;
    world.ask.nextReplySettled = true;
    world.ask.holdReady = ready.promise;
    world.ask.holdDoneAfterReady = done.promise;
    const runtime = await startListening(world);
    try {
      speakUtterance(world, "What's on tomorrow");
      await untilCondition(runtime, () => world.voice.spoken.length === 1, () => world.voice.spoken);
      expect(world.voice.spoken.map((one) => one.text)).toEqual(["You're clear tomorrow."]);
      ready.resolve();
      done.resolve();
      await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
      expect(world.voice.spoken.map((one) => one.text)).toEqual(["You're clear tomorrow.", "Nothing is booked."]);
    } finally {
      ready.resolve();
      done.resolve();
    }
  });

  // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined"
  it("says nothing of a step the agent marked untold, never the provisional text it settled away from, and ends quietly while the chat shows the step's notice", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.nextReplyChunks = ["Your table ", "is booked."];
    world.ask.nextReplyProvisional = true;
    world.ask.nextReplySettledAs = "";
    world.ask.nextActions = () => [untoldStep("BOOK_TABLE")];
    const runtime = await startListening(world);
    speakUtterance(world, "Book a table at Nopa");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect([world.voice.spoken, world.ask.kept.get("c1")?.messages.at(-1)]).toEqual([[], { id: "m1a", role: "assistant", text: "", untold: ["BOOK_TABLE"] }]);
    const bubbles = () => [...document.querySelectorAll("section[aria-label='Ask Alpha'] [role=log] article")].map((line) => line.textContent ?? "");
    await drawn(() => vi.waitFor(() => expect(bubbles()).toEqual(["Book a table at Nopa", "Book table did not complete"])));
    expect(document.body.textContent?.includes("booked")).toBe(false);
    // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined": the notice draws once, in the transcript under its reply, and nothing of it shows on, near or under the message bar.
    const outsideTranscript = () => {
      const page = document.body.cloneNode(true) as HTMLElement;
      for (const log of page.querySelectorAll("[role=log]")) log.remove();
      return page.textContent ?? "";
    };
    expect([
      document.body.textContent?.split("did not complete").length,
      document.querySelector("section[aria-label='Ask Alpha'] [role=log]")?.textContent?.includes("Book table did not complete"),
      outsideTranscript().includes("did not complete"),
      [...document.querySelectorAll("textarea[data-alpha-composer]")].map((field) => Boolean(field.closest("[role=log]"))),
    ]).toEqual([2, true, false, [false]]);

    // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined": the resend of a dropped spoken turn answers the stored reply's text alone, so the chat takes its untold step from its history row.
    world.ask.nextDropsWith = { text: "", untold: ["HOLD_SEAT"] };
    speakUtterance(world, "Hold me a seat");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 2 && s.turn === 3);
    expect(world.voice.spoken).toEqual([]);
    await drawn(() => vi.waitFor(() => expect(bubbles()).toEqual(["Book a table at Nopa", "Book table did not complete", "Hold me a seat", "Hold seat did not complete"])));

    // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined": a spoken reply streamed with words that marks nothing makes no read of its history row.
    const held = ["Book a table at Nopa", "Book table did not complete", "Hold me a seat", "Hold seat did not complete"];
    const plainReads = world.ask.pageReads;
    world.ask.nextReplyChunks = ["Nopa opens at five."];
    speakUtterance(world, "When does Nopa open");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 3 && s.turn === 4);
    const opens = [...held, "When does Nopa open", "Nopa opens at five."];
    await drawn(() => vi.waitFor(() => expect(bubbles()).toEqual(opens)));
    expect([world.voice.spoken.map((one) => one.text), world.ask.pageReads]).toEqual([["Nopa opens at five."], plainReads]);

    // spec/app/assistant/reply.md, "Each step the agent marked untold draws Alpha's step notice under its reply, live and read again, and a reply with no text that marks one is answered, never declined": the resend of a dropped spoken turn whose stored reply has words answers those words alone; Talk speaks the words and nothing of the notice, which the chat takes from the reply's history row.
    world.ask.nextDropsWith = { text: "Here are two cafes near Nopa.", untold: ["BOOK_TABLE"] };
    speakUtterance(world, "Book Nopa and find cafes");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 4 && s.turn === 5);
    await drawn(() => vi.waitFor(() => expect(bubbles()).toEqual([...opens, "Book Nopa and find cafes", "Here are two cafes near Nopa.Book table did not complete"])));
    expect(world.voice.spoken.map((one) => one.text)).toEqual(["Nopa opens at five.", "Here are two cafes near Nopa."]);
  });

  // spec/app/assistant/reply.md, "Spoken action feedback starts at once and gives way to the reply within 2.5 s"
  it("says the agent's acknowledgment at once, before the reply it was waiting for, and only once", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.acknowledgment = "Let me check your calendar.";
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = ["You're clear tomorrow. ", "Nothing is booked."];
    const runtime = await startListening(world);

    speakUtterance(world, "What's on tomorrow");
    await untilCondition(runtime, () => world.voice.spoken.length === 1, () => world.voice.spoken);
    expect(world.voice.spoken.map((one) => ({ text: one.text, append: one.append }))).toEqual([{ text: "Let me check your calendar.", append: false }]);
    for (const release of [...world.ask.turns.values()]) release();
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect(world.voice.spoken.map((one) => ({ text: one.text, append: one.append }))).toEqual([
      { text: "Let me check your calendar.", append: false },
      { text: "You're clear tomorrow.", append: false },
      { text: "Nothing is booked.", append: true },
    ]);
    expect(world.ask.kept.get("c1")?.messages.at(-1)?.text).toBe("You're clear tomorrow. Nothing is booked.");
  });

  // spec/app/assistant/reply.md, "Spoken action feedback starts at once and gives way to the reply within 2.5 s"; spec/app/voice/index.md, "When the whole reply has been heard, Alpha listens for the next turn"
  it("over the Cloud relay, says the acknowledgment, keeps the turn while its tools run, then says the reply and listens again", async () => {
    const world = { ...scene(), phone: true };
    world.voice.onDevice = false;
    world.voice.relayEchoCancelled = false;
    world.ask.acknowledgment = "Let me check your calendar.";
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = ["You're clear tomorrow. ", "Nothing is booked."];
    const runtime = await startListening(world);
    expect([(await getVoice(runtime)).network, world.voice.startCloudSpeechCalls]).toEqual([true, 1]);

    const relay = world.voice.activeMicSession;
    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: "What's on tomorrow" });
    await advance(runtime, CLOUD_TURN_GAP_MS);
    await untilCondition(runtime, () => world.voice.spoken.length === 1, () => world.voice.spoken);
    // spec/app/voice/index.md, "Alpha's reply is spoken a sentence at a time, sentences streamed before the reply is complete included, and only for the current turn": a relay capture without the echo canceller stays closed while Alpha speaks; v119 held its Cloud streaming input through the reply.
    await until(runtime, Voice.Machine, (s) => (s.mic === "Off" && s.played === 1) || !Voice.talking(s));
    expect([(await getVoice(runtime)).phase, world.voice.spoken.map((one) => one.text), world.ask.turns.size, world.voice.stopCloudSpeechCalls, world.voice.activeMicSession !== undefined]).toEqual([
      "Speaking", ["Let me check your calendar."], 1, 0, true,
    ]);
    for (const release of [...world.ask.turns.values()]) release();
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect([world.voice.spoken.map((one) => one.text), world.ask.kept.get("c1")?.messages.at(-1)?.text, world.voice.activeMicSession !== undefined]).toEqual([
      ["Let me check your calendar.", "You're clear tomorrow.", "Nothing is booked."], "You're clear tomorrow. Nothing is booked.", true,
    ]);
  });

  async function beginCloudSpeaking(prompt: string, reply: string) {
    const world = { ...scene(), phone: true };
    world.voice.onDevice = false;
    const runtime = await startListening(world);
    const relay = world.voice.activeMicSession;
    const playing = Promise.withResolvers<void>();
    world.voice.cloudAudioHold = () => playing.promise;
    world.ask.nextReplyChunks = [reply];
    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: prompt });
    await advance(runtime, CLOUD_TURN_GAP_MS);
    await until(runtime, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.duplex);
    return { world, runtime, relay, playing, hushed: world.voice.hushCalls };
  }

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"; spec/app/voice/index.md, "Alpha's reply is spoken a sentence at a time, sentences streamed before the reply is complete included, and only for the current turn"
  it("over the Cloud relay, hushes Alpha once the owner's words are heard over its reply and sends them as the next turn, and never takes Alpha's own words for the owner's", async () => {
    const { world, runtime, relay, playing, hushed } = await beginCloudSpeaking("Tell me a story", "Once there was a lighthouse. What I know is that it stood on a quiet shore.");

    const expectIgnoredOverAlpha = async (finalText: string) => {
      world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: finalText });
      await advance(runtime, CLOUD_TURN_GAP_MS);
      expect([(await getVoice(runtime)).phase, world.voice.hushCalls, world.ask.said]).toEqual(["Speaking", hushed, ["Tell me a story"]]);
    };

    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    world.voice.emitCloud?.({ type: "transcript", sessionId: relay, text: "once there was a lighthouse", final: false });
    await expectIgnoredOverAlpha("Once there was a lighthouse.");

    // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply": an empty transcript, a sound tag or one stray word heard so far over Alpha never hushes it, as an empty one did on the owner's Pixel, and a stray word heard just before the owner's words is never joined to their turn.
    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    for (const heard of ["", "[Music]", "Okay."]) world.voice.emitCloud?.({ type: "transcript", sessionId: relay, text: heard, final: false });
    await expectIgnoredOverAlpha("(coughs)");

    world.ask.nextReplyChunks = ["It is noon."];
    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: "Okay." });
    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    world.voice.emitCloud?.({ type: "transcript", sessionId: relay, text: "wait what time is it", final: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.heard && s.mic === "On");
    await untilCondition(runtime, () => world.voice.hushCalls > hushed, () => ({ hushed, calls: world.voice.hushCalls }));
    expect(world.voice.hushCalls).toBeGreaterThan(hushed);
    playing.resolve();
    world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: "Once there was a lighthouse. Wait, what time is it" });
    world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: "Long anyone." });
    await advance(runtime, CLOUD_TURN_GAP_MS);
    await until(runtime, Voice.Machine, (s) => s.sent === 2);
    expect(world.ask.said).toEqual(["Tell me a story", "Wait, what time is it"]);
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it.each([
    {
      prompt: "Message Shaw",
      reply: "I found Shaw in your messages. Would you like me to send hello? Say yes or no.",
      echoedOpening: "found",
      answer: "Yes",
      nextReply: "Sent.",
    },
    {
      prompt: "Call Shaw",
      reply: "Want me to call Shaw?",
      echoedOpening: "Want",
      answer: "Wait",
      nextReply: "Okay, I'll wait.",
    },
  ])("passes the owner's one-word reply $answer within the echo tail while suppressing Alpha's echoed opening $echoedOpening", async ({
    prompt, reply, echoedOpening, answer, nextReply,
  }) => {
    const { world, runtime, relay, playing, hushed } = await beginCloudSpeaking(prompt, reply);
    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    world.voice.emitCloud?.({ type: "transcript", sessionId: relay, text: echoedOpening, final: false });
    await advance(runtime, 50);
    expect([(await getVoice(runtime)).phase, world.voice.hushCalls]).toEqual(["Speaking", hushed]);

    world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: echoedOpening });
    await advance(runtime, CLOUD_TURN_GAP_MS);
    expect([(await getVoice(runtime)).phase, world.voice.hushCalls, world.ask.said]).toEqual(["Speaking", hushed, [prompt]]);

    playing.resolve();
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    world.ask.nextReplyChunks = [nextReply];
    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: answer });
    await advance(runtime, CLOUD_TURN_GAP_MS);
    await until(runtime, Voice.Machine, (s) => s.sent === 2);
    expect(world.ask.said).toEqual([prompt, answer]);
  });

  // spec/app/voice/index.md, "A microphone that fails while Alpha thinks loses only itself, and Alpha's reply still comes"
  it("over the Cloud relay, still says the reply to a sent turn when the microphone opened while Alpha thinks fails", async () => {
    const world = { ...scene(), phone: true };
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = ["It is noon."];
    const runtime = await startListening(world);
    const relay = world.voice.activeMicSession;
    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: "What time is it" });
    await advance(runtime, CLOUD_TURN_GAP_MS);
    await until(runtime, Voice.Machine, (s) => s.phase === "Thinking" && s.mic === "On" && s.duplex);
    const sent = await getVoice(runtime);

    world.voice.emitCloud?.({ type: "error", sessionId: world.voice.activeMicSession ?? "", code: "unavailable" });
    await until(runtime, Voice.Machine, (s) => s.mic === "Off" || s.phase !== "Thinking");
    const failed = await getVoice(runtime);
    expect([failed.phase, failed.session, failed.turn, failed.sent, world.ask.turns.size]).toEqual(["Thinking", sent.session, sent.turn, sent.sent, 1]);

    for (const release of [...world.ask.turns.values()]) release();
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect([world.ask.said, world.voice.spoken.map((one) => one.text)]).toEqual([["What time is it"], ["It is noon."]]);
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"; spec/app/voice/index.md, "When the whole reply has been heard, Alpha listens for the next turn"
  it("on the phone's own recognizer, stays in Speaking until local playback ends, refuses leaked transcripts while speaking, and drops near-matching phonetic echoes like 'Top account.' for 'tap Accounts'", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const runtime = await startListening(world);
    const playing = Promise.withResolvers<void>();
    world.voice.playbackHold = () => playing.promise;
    world.ask.nextReplyChunks = ["To connect your email, open Settings, tap Accounts, then Add account."];

    speakUtterance(world, "How do I connect email?");
    await until(runtime, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.replied);
    for (let i = 0; i < 20; i += 1) await runtime.runPromise(Effect.yieldNow);
    expect((await getVoice(runtime)).phase).toBe("Speaking");

    speakUtterance(world, "Nothing");
    speakUtterance(world, "open Settings, tap Accounts");
    for (let i = 0; i < 20; i += 1) await runtime.runPromise(Effect.yieldNow);
    expect([(await getVoice(runtime)).phase, world.ask.said]).toEqual(["Speaking", ["How do I connect email?"]]);

    world.voice.emitLocal?.("liveCaptureFrames", {
      captureId: world.voice.activeMicSession,
      frames: [],
      vad: [{ type: "speech-start", timestampMs: Date.now() }],
      peak: 0.4,
    });
    world.voice.hearSoFar?.("wait");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    playing.resolve();
    world.voice.playbackHold = undefined;

    world.voice.hearFinal?.("Top account.", { turnId: "tail" });
    for (let i = 0; i < 20; i += 1) await runtime.runPromise(Effect.yieldNow);
    expect([(await getVoice(runtime)).phase, world.ask.said]).toEqual(["Listening", ["How do I connect email?"]]);

    world.ask.nextReplyChunks = ["It is noon."];
    speakUtterance(world, "What time is it");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
    expect(world.ask.said).toEqual(["How do I connect email?", "What time is it"]);
  });

  // spec/app/voice/index.md, "When the whole reply has been heard, Alpha listens for the next turn"
  it("returns to Listening instead of deadlocking when an appended local sentence resolves after its playback already ended", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.voice.appendToLastPlayback = true;
    const runtime = await startListening(world);
    const playing = Promise.withResolvers<void>();
    const secondSynthesis = Promise.withResolvers<void>();
    let synthCount = 0;
    world.voice.playbackHold = () => playing.promise;
    world.voice.synthesisGate = () => {
      synthCount += 1;
      return synthCount === 2 ? secondSynthesis.promise : Promise.resolve();
    };
    world.ask.nextReplyChunks = ["First sentence. ", "Second sentence."];

    speakUtterance(world, "Read both");
    await untilCondition(runtime, () => world.voice.spoken.length === 2, () => world.voice.spoken);
    expect(world.voice.played.length).toBe(1);
    playing.resolve();
    for (let i = 0; i < 20; i += 1) await runtime.runPromise(Effect.yieldNow);
    secondSynthesis.resolve();

    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect([world.voice.played.length, world.voice.spoken.map((one) => one.append)]).toEqual([1, [false, true]]);
  });

  // spec/app/assistant/reply.md, "Spoken action feedback starts at once and gives way to the reply within 2.5 s"
  it("drops an acknowledgment the reply overtakes before it is heard, and never says it after", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.acknowledgment = "Let me check your calendar.";
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = ["You're clear tomorrow."];
    const runtime = await startListening(world);
    const synthesis = Promise.withResolvers<void>();
    let first = true;
    world.voice.synthesisGate = () => {
      if (!first) return Promise.resolve();
      first = false;
      return synthesis.promise;
    };
    const hushed = world.voice.hushCalls;

    speakUtterance(world, "What's on tomorrow");
    await untilCondition(runtime, () => world.voice.spoken.length === 1, () => world.voice.spoken);
    for (const release of [...world.ask.turns.values()]) release();
    await untilCondition(runtime, () => world.voice.played.length === 1, () => world.voice.played);
    synthesis.resolve();
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 1 && s.turn === 2);
    for (let i = 0; i < 50; i += 1) await runtime.runPromise(Effect.yieldNow);
    expect([world.voice.played.map((one) => one.text), world.voice.hushCalls > hushed, world.voice.spoken.map((one) => one.append)]).toEqual([
      ["You're clear tomorrow."], true, [false, false],
    ]);
  });

  // spec/app/assistant/reply.md, "Spoken action feedback starts at once and gives way to the reply within 2.5 s"
  it("lets a heard acknowledgment finish before the reply, and cuts it when the reply has waited 2.5 s", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.acknowledgment = "Let me check your calendar.";
    const runtime = await startListening(world);
    const turn = async (asked: string, answer: string, sent: number, waits: (finish: () => void) => Promise<number>) => {
      const from = world.voice.played.length;
      const hushed = world.voice.hushCalls;
      world.ask.holdAfterTools = true;
      world.ask.nextReplyChunks = [answer];
      let finish = () => {};
      world.voice.playbackHold = () => new Promise<void>((resolve) => { finish = resolve; });
      speakUtterance(world, asked);
      await untilCondition(runtime, () => world.voice.played.length === from + 1, () => world.voice.played);
      world.voice.playbackHold = undefined;
      for (const release of [...world.ask.turns.values()]) release();
      await until(runtime, Voice.Machine, (s) => s.queued === 2 && s.replied);
      for (let i = 0; i < 50; i += 1) await runtime.runPromise(Effect.yieldNow);
      const held = await waits(finish);
      await untilCondition(runtime, () => world.voice.played.length === from + 2, () => world.voice.played);
      finish();
      await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === sent && s.turn === sent + 1);
      return { said: world.voice.played.slice(from).map((one) => one.text), cut: world.voice.hushCalls > hushed, held };
    };

    const longCue = await turn("What's on tomorrow", "You're clear tomorrow.", 1, async () => {
      await advance(runtime, 2_400);
      const heldAtBound = world.voice.played.length;
      await advance(runtime, 100);
      return heldAtBound;
    });
    const shortCue = await turn("Am I free Sunday", "Sunday is open.", 2, async (finish) => {
      await advance(runtime, 300);
      const heldWhileAudible = world.voice.played.length;
      finish();
      return heldWhileAudible;
    });
    expect(longCue).toEqual({ said: ["Let me check your calendar.", "You're clear tomorrow."], cut: true, held: 1 });
    expect(shortCue).toEqual({ said: ["Let me check your calendar.", "Sunday is open."], cut: false, held: 3 });
  });

  // spec/app/assistant/reply.md, "A turn accepts one brief acknowledgment before its first tool"
  it("says an acknowledgment that follows the agent's own streamed words, once, and then the reply from its start", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.acknowledgment = "Let me check your calendar.";
    const runtime = await startListening(world);
    const turn = async (asked: string, streamed: string, sent: number) => {
      const from = world.voice.played.length;
      world.ask.streamedBeforeAcknowledgment = streamed;
      world.ask.holdAfterTools = true;
      world.ask.nextReplyChunks = ["You're clear tomorrow. ", "Nothing is booked."];
      speakUtterance(world, asked);
      await untilCondition(runtime, () => world.voice.played.length === from + 1, () => world.voice.played);
      for (const release of [...world.ask.turns.values()]) release();
      await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === sent && s.turn === sent + 1);
      return world.voice.played.slice(from).map((one) => one.text);
    };

    expect(await turn("What's on tomorrow", "Checking", 1)).toEqual(["Let me check your calendar.", "You're clear tomorrow.", "Nothing is booked."]);
    expect(await turn("And Friday", "Let me check your calendar.", 2)).toEqual(["Let me check your calendar.", "You're clear tomorrow.", "Nothing is booked."]);
  });

  // spec/app/voice/index.md, "Alpha's reply is spoken a sentence at a time, sentences streamed before the reply is complete included, and only for the current turn"; spec/app/assistant/reply.md, "The settled reply is the whole final answer, shown and spoken, never the acknowledgment"
  it("holds back unclosed control tags while streaming and speaks rewritten shorter or longer settled replies in full", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const runtime = await startListening(world);

    world.ask.nextReplyChunks = ['Sure. [CALENDAR_APPROVAL title="Dr. Smith."', "] Want me to save it?"];
    speakUtterance(world, "Add a dentist visit");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 1 && s.turn === 2);
    expect(world.voice.played.map((one) => one.text)).toEqual(["Sure.", "Want me to save it?"]);

    const fromShorter = world.voice.played.length;
    world.ask.nextReplyChunks = ["Let me check the current time for you. "];
    world.ask.nextReplySettledAs = "It is 3:30 pm.";
    speakUtterance(world, "What time is it");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2 && s.turn === 3);
    expect(world.voice.played.slice(fromShorter).map((one) => one.text)).toContain("It is three thirty P M.");

    const fromLonger = world.voice.played.length;
    world.ask.nextReplyChunks = ["Let me check that for you. "];
    world.ask.nextReplySettledAs = "Opened quarterly-budget-report-2026-final.pdf in Files.";
    speakUtterance(world, "Open the quarterly budget");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 3 && s.turn === 4);
    expect(world.voice.played.slice(fromLonger).map((one) => one.text)).toContain("Opened quarterly-budget-report-2026-final.pdf in Files.");
  });

  // spec/app/assistant/reply.md, "Spoken action feedback starts at once and gives way to the reply within 2.5 s"
  it("never lets a dropped acknowledgment fiber clobber the first sentence when the reply arrives immediately", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.acknowledgment = "Let me check your calendar.";
    world.ask.nextReplyChunks = ["You're clear tomorrow."];
    const runtime = await startListening(world);

    speakUtterance(world, "What's on tomorrow");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 1 && s.turn === 2);
    for (let i = 0; i < 30; i += 1) await runtime.runPromise(Effect.yieldNow);
    expect(world.voice.played.map((one) => one.text)).toEqual(["You're clear tomorrow."]);
  });

  // spec/app/voice/index.md, "A turn Cloud refuses because the account is out of funds ends voice quietly, as Stop does"; spec/app/assistant/reply.md, "Out of funds is refused before any output, is never spoken, and offers only Manage plan"; spec/app/assistant/reply.md, "A failure refused before any output replaces the streamed text; any other failure is added after it"
  it("keeps listening after other refusals while recording the spoken turn and its failure, surfaces send failures without dropping the turn silently, and ends quietly when Cloud refuses a spoken turn for spent funds", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const runtime = await startListening(world);
    const board = await (runtime as unknown as ManagedRuntime.ManagedRuntime<Talk, unknown>).runPromise(Effect.map(Talk, (talk) => talk.board));

    board.lastSent = "Stale typed message";
    world.ask.refusal = { failureKind: "provider_issue", planAction: "retry" };
    speakUtterance(world, "What's the weather");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect([board.snapshot().failure?.kind, board.snapshot().failure?.fix, board.lastSent]).toEqual(["ProviderIssue", "RetryFix", "What's the weather"]);
    expect([...board.snapshot().pages.values()].flatMap((page) => page.lines).some((line) => line.mine && line.text === "What's the weather")).toBe(true);
    for (let i = 0; i < 30; i += 1) await runtime.runPromise(Effect.yieldNow);
    await press("Try again");
    expect(board.snapshot().typed).toBe("What's the weather");
    board.type("");

    world.ask.refusal = undefined;
    const keptConversation = world.ask.kept.get("c1");
    if (keptConversation !== undefined) world.ask.kept.delete("c1");
    speakUtterance(world, "Why can't you add a contact?");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 2 && s.turn === 3);
    expect([board.snapshot().failure?.kind, board.lastSent]).toEqual(["OtherFailure", "Why can't you add a contact?"]);
    expect([...board.snapshot().pages.values()].flatMap((page) => page.lines).some((line) => line.mine && line.text === "Why can't you add a contact?")).toBe(true);
    if (keptConversation !== undefined) world.ask.kept.set("c1", keptConversation);

    world.ask.refusal = { failureKind: "insufficient_credits", planAction: "funding" };
    speakUtterance(world, "And tomorrow");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 3 && s.turn === 4);

    expect([fundingRows(), (await getShell(runtime)).assistant]).toEqual([0, "Bar"]);
    world.ask.refusal = { failureKind: "insufficient_credits", cloudCode: "allowance_exhausted", planAction: "funding" };
    speakUtterance(world, "And Friday");
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");
    const ended = await getVoice(runtime);
    expect([ended.phase, ended.mic, ended.failure, ended.engineHeld, ended.sent, world.voice.engineHeld, world.voice.activeMicSession, world.voice.startLiveCaptureCalls, world.voice.spoken]).toEqual([
      "Idle", "Off", "NoFailure", false, 4, false, undefined, 5, [],
    ]);
    for (let i = 0; i < 30; i += 1) await runtime.runPromise(Effect.yieldNow);
    const toasts = await getToasts(runtime);
    expect([fundingRows(), button("Manage plan") !== undefined, toasts.issued, toasts.showing, (await getShell(runtime)).assistant]).toEqual([1, true, 0, false, "Sheet"]);

    await startLiveTurn(runtime);
    world.ask.refusal = undefined;
    speakUtterance(world, "And Saturday");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 5);
    for (let i = 0; i < 30; i += 1) await runtime.runPromise(Effect.yieldNow);
    expect([fundingRows(), button("Manage plan"), board.snapshot().failure]).toEqual([0, undefined, undefined]);
  });

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open": a reply ready before its turn ends is not spoken while the proposal waits, even when a later tool's progress replaced the proposal's own
  it("keeps Talk listening during a confirmed chat review and its decision, and never speaks the reply ready beside it", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "spoken-folder", { type: "files_folder_create", parent: "Download", name: "Review folder" });
    world.telephony.textReview = review;
    const { alpha } = await open(world, talkMounts);
    const area = assistant.runtime(alpha);
    await drawnUntil(alpha, area, Conversation, (state) => state.ready && state.observing);
    await drawnUntil(alpha, area, Composer, (state) => state.slot === "Open" && state.binding.owner > 0);
    await drawnUntil(alpha, alpha.runtime, Preferences, (state) => state.document.read.status === "Loaded");
    await drawn(() => alpha.runtime.runPromise(Preferences.use((machine) => machine.send({ type: "setAskFirst", askFirst: true, at: untimed }, From.owner))));
    await drawnUntil(alpha, alpha.runtime, Preferences, (state) => state.askFirst);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.mic === "On");
    world.ask.nextReplyChunks = ["Your Review folder is ready for you to look over."];
    world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: {
      proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true,
    } }, { action: "VIEWS", data: {} }];
    world.ask.nextReplyProvisional = true;
    world.ask.nextNewestProgressOnly = true;
    world.ask.holdDoneAfterReady = Promise.resolve();

    speakUtterance(world, "Create a Review folder in Downloads");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.mic === "On" && state.reviewPending);
    expect(document.body.textContent).toContain("Review in chat");
    expect([world.voice.engineHeld, world.voice.activeMicSession !== undefined, world.voice.spoken]).toEqual([true, true, []]);
    expect(review.claims).toEqual([]);

    const decision = Promise.withResolvers<void>();
    review.decisionGate = decision.promise;
    try {
      await press("Decline");
      await drawn(() => vi.waitFor(() => expect(button("Decline")?.disabled).toBe(true)));
      expect(document.body.textContent).toContain("Review in chat");
    } finally {
      decision.resolve();
    }
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.mic === "On" && !state.reviewPending);
    expect([button("Decline"), review.proposal.state, review.claims, world.voice.activeMicSession !== undefined]).toEqual([undefined, "rejected", [], true]);
    expect(document.body.textContent).not.toContain("Review in chat");
  });

  // spec/app/voice/index.md, "Story: Go where the conversation takes me"; spec/app/assistant/reply.md, "Talk gives a short acknowledgment time to play before a phone action"
  it.each(["finish", "stop", "move", "Android", "changed default", "Phone"] as const)("opens an exact app command after speech only while current across %s", async (event) => {
    const world = { ...scene(), phone: true, image: event !== "Android" && event !== "changed default", signedIn: false };
    const holders = installSmsDefault(world);
    const { runtime, heard, route } = await askToOpenMessages(world);
    const playback = Promise.withResolvers<void>();
    world.ask.stalled = true;
    world.voice.playbackHold = () => playback.promise;
    try {
      speakUtterance(world, event === "Phone" ? "Open Phone" : "Open Messages");
      await untilCondition(runtime, () => heard().length === 1);
      expect((await getShell(runtime)).trail).toEqual([]);
      expect(world.launcher.opened).toEqual([]);
      if (event === "changed default") holders[0] = "org.fixture.lookalike";
      if (event === "stop") await sendVoice(runtime, { type: "stop", keyboard: false });
      if (event === "move") await sendShell(runtime, { type: "openView", view: "Notes" });
    } finally {
      playback.resolve();
    }
    await until(runtime, Voice.Machine, (s) => event === "stop" ? s.phase === "Idle" : listening(s) && s.sent === 1 && s.claim === 0);
    const target = event === "move" ? "Notes" : event === "Phone" ? "Phone" : "Messages";
    expect(world.launcher.opened).toEqual([]);
    expect({ trail: (await getShell(runtime)).trail, heard: heard(), sent: world.ask.said, claims: route() })
      .toEqual({ trail: event === "stop" ? [] : [target], heard: ["Sure."], sent: [], claims: [] });
  });

  // spec/app/assistant/reply.md, "Story: Hear a brief acknowledgment and still get the whole answer"; spec/app/voice/index.md, "A stored reply for one app can open it before the stream ends"; spec/app/assistant/context.md, "Opening an app does not wait for a new position or Android status"
  it.each(["speech", "stream", "location", "location permission", "phone status"] as const)("acknowledges Open Messages before switching once, even with slow %s", async (slow) => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const context = Promise.withResolvers<void>();
    if (slow === "location") {
      world.maps.here = undefined;
      world.platform.network.answer = context.promise;
    }
    const { runtime, heard, route } = await askToOpenMessages(world);
    if (slow === "location permission") world.maps.permissionRead = () => context.promise;
    if (slow === "phone status") world.settings.gate = context.promise;
    const synthesis = Promise.withResolvers<void>();
    const playback = Promise.withResolvers<void>();
    const done = Promise.withResolvers<void>();
    world.ask.acknowledgeWithReady = "Sure.";
    world.ask.holdDoneAfterReady = done.promise;
    if (slow === "speech") {
      world.voice.synthesisGate = () => synthesis.promise;
      world.voice.playbackHold = () => playback.promise;
    }
    if (slow !== "stream") done.resolve();
    try {
      speakUtterance(world, "Could you open Messages?");
      await untilCondition(runtime, () => world.voice.spoken.length > 0 && world.notes.views.length > 0,
        () => ({ speech: world.voice.spoken, sent: world.ask.said, navigation: route() }));
      if (slow === "location") expect(world.platform.network.asked).toEqual([undefined]);
      if (slow === "speech") {
        await advance(runtime, 0);
        expect({ view: (await getShell(runtime)).trail, heard: heard(), navigation: route() }).toEqual({ view: [], heard: [], navigation: ["claim"] });
        synthesis.resolve();
        await untilCondition(runtime, () => heard().length > 0);
        await advance(runtime, 0);
        expect({ view: (await getShell(runtime)).trail, heard: heard() }).toEqual({ view: [], heard: ["Sure."] });
        playback.resolve();
      }
      await untilCondition(runtime, () => world.notes.views.length === 2, () => ({ heard: heard(), navigation: route() }));
      expect({ view: (await getShell(runtime)).trail, heard: heard() }).toEqual({ view: ["Messages"], heard: ["Sure."] });
    } finally {
      context.resolve();
      synthesis.resolve();
      playback.resolve();
      done.resolve();
    }
    await until(runtime, Voice.Machine, (s) => listening(s) && s.sent === 1 && s.claim === 0);
    expect({ navigation: route(), heard: heard(), chat: world.ask.kept.get("c1")?.messages.map(({ text }) => text) })
      .toEqual({ navigation: ["claim", "result"], heard: ["Sure."], chat: ["Could you open Messages?", "Opening Messages."] });
  });

  // spec/app/assistant/reply.md, "Talk gives a short acknowledgment time to play before a phone action"
  it.each(["synthesis", "playback"] as const)("opens Messages when stalled %s runs out of time and retires the cue", async (stage) => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const { runtime, heard, route } = await askToOpenMessages(world);
    const held = Promise.withResolvers<void>();
    const claim = Promise.withResolvers<void>();
    world.notes.viewClaimGate = claim.promise;
    if (stage === "synthesis") world.voice.synthesisGate = () => held.promise;
    else world.voice.playbackHold = () => held.promise;
    try {
      speakUtterance(world, "Could you open Messages?");
      await untilCondition(runtime, () => world.notes.views.length === 1 && (stage === "synthesis" ? world.voice.spoken : world.voice.played).length > 0);
      await advance(runtime, 300);
      claim.resolve();
      await advance(runtime, 0);
      await advance(runtime, (stage === "synthesis" ? 750 : 2500) - 301);
      expect({ view: (await getShell(runtime)).trail, navigation: route() }).toEqual({ view: [], navigation: ["claim"] });
      await advance(runtime, 1);
      await untilCondition(runtime, () => world.notes.views.length === 2);
      expect((await getShell(runtime)).trail).toEqual(["Messages"]);
    } finally {
      claim.resolve();
      held.resolve();
    }
    await until(runtime, Voice.Machine, (s) => listening(s) && s.sent === 1);
    await advance(runtime, 0);
    expect({ heard: heard(), playing: world.voice.sounding.size, navigation: route() })
      .toEqual({ heard: stage === "synthesis" ? [] : ["Sure."], playing: 0, navigation: ["claim", "result"] });
  });

  // spec/app/assistant/reply.md, "Talk gives a short acknowledgment time to play before a phone action"; spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
  it.each(["mute", "stop", "switch apps"] as const)("respects the owner's choice to %s while the opening acknowledgment is pending", async (event) => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const { runtime, heard, route } = await askToOpenMessages(world);
    const held = Promise.withResolvers<void>();
    world.voice.synthesisGate = () => held.promise;
    try {
      speakUtterance(world, "Could you open Messages?");
      await untilCondition(runtime, () => world.voice.spoken.length > 0 && world.notes.views.length === 1);
      await advance(runtime, 0);
      if (event === "mute") await sendVoice(runtime, { type: "setSpeakerMuted", muted: true });
      if (event === "stop") await sendVoice(runtime, { type: "stop", keyboard: false });
      if (event === "switch apps") await sendShell(runtime, { type: "openView", view: "Notes" });
      await untilCondition(runtime, () => world.notes.views.length === 2);
    } finally {
      held.resolve();
    }
    await until(runtime, Voice.Machine, (s) => event === "stop" ? s.phase === "Idle" : listening(s) && s.sent === 1);
    const target = event === "mute" ? ["Messages"] : event === "switch apps" ? ["Notes"] : [];
    expect({ view: (await getShell(runtime)).trail, navigation: route(), opened: world.notes.views.at(-1)?.body.success, heard: heard() })
      .toEqual({ view: target, navigation: ["claim", "result"], opened: event === "mute", heard: [] });
  });

  // spec/app/voice/index.md, "A stored reply for one app can open it before the stream ends"
  it.each(["refused", "more to say", "no action"] as const)("keeps the spoken outcome accurate when opening Messages has %s", async (caseName) => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const answer = caseName === "more to say" ? "Opening Messages. Your draft is still there." : "Opening Messages.";
    const { runtime, heard, route } = await askToOpenMessages(world, answer);
    world.notes.viewClaimRefused = caseName === "refused";
    if (caseName === "no action") world.ask.nextActions = () => [];
    const done = Promise.withResolvers<void>();
    world.ask.holdDoneAfterReady = done.promise;
    try {
      speakUtterance(world, "Could you open Messages?");
      if (caseName === "refused") await untilCondition(runtime, () => world.notes.views.length > 0);
      else await untilCondition(runtime, () => heard().length > 1);
    } finally {
      done.resolve();
    }
    await until(runtime, Voice.Machine, (s) => listening(s) && s.sent === 1);
    expect({ view: (await getShell(runtime)).trail, heard: heard(), navigation: route() }).toEqual({
      view: caseName === "more to say" ? ["Messages"] : [],
      heard: caseName === "refused" ? ["Sure.", "I couldn't open Messages."]
        : caseName === "more to say" ? ["Sure.", "Opening Messages.", "Your draft is still there."] : ["Sure.", "Opening Messages."],
      navigation: caseName === "refused" ? ["claim"] : caseName === "more to say" ? ["claim", "result"] : [],
    });
  });

  // spec/app/assistant/reply.md, "Story: Hear a brief acknowledgment and still get the whole answer"; spec/app/voice/index.md, "Story: Hold a spoken conversation"
  it.each([
    { ack: "I'll check the view.", answer: "Sure, opening your notes." },
    { ack: "I’ll check the view.", answer: "Opening Notes." },
  ] as const)("never speaks generic '$ack' view boilerplate and speaks the final reply cleanly", async ({ ack, answer }) => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const runtime = await startListening(world);
    await until(runtime, Conversation, (s) => s.observing && !s.context.sensitive && s.context.showing.tag === "Home");
    world.ask.nextActions = preparedFor("notes");
    world.ask.nextReplyChunks = [answer];
    world.ask.nextReplyProvisional = true;
    world.ask.nextReplySettled = true;
    world.ask.acknowledgeWithReady = ack;
    speakUtterance(world, "And the, can you open the notes, please?");
    await until(runtime, Voice.Machine, (s) => listening(s) && s.sent === 1 && s.claim === 0);
    const heard = world.voice.played.map(({ text }) => text);
    expect(heard).not.toContain(ack);
    expect(heard).toEqual([answer]);
    expect((await getShell(runtime)).trail).toEqual(["Notes"]);
  });

  // spec/app/voice/index.md, "An active voice conversation may ask the shell to open Home or any admitted screen"; spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"; spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha"
  it("keeps voice and mic open across agent navigation to an app, to Home, and to Home again without minimizing Ask Alpha, and across the owner's own switch of apps and Home", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const runtime = await startListening(world);
    // spec/app/assistant/context.md, "A spoken turn carries what a typed turn sent at that moment would, the view claim included"; spec/app/assistant/index.md, "A screen that changed takes a new revision and stops the turn in flight, unless the turn's own request brought it forward; an unchanged one is ignored": the turn is sent once this screen is told to an agent that takes it; raising the sheet tells nothing new, so its prepared view opens on that same screen.
    await until(runtime, Conversation, (s) => s.observing && !s.context.sensitive && s.context.revision > 0 && s.context.showing.tag === "Home");
    await sendShell(runtime, { type: "raise", detent: "Sheet" });

    world.ask.nextReplyChunks = ["Opening Calendar."];
    world.ask.nextActions = preparedFor("calendar");
    speakUtterance(world, "Open my calendar");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.followed === placeOf("Calendar") && s.claim === 0);
    expect(await getShell(runtime)).toMatchObject({ trail: ["Calendar"], assistant: "Sheet" });

    world.ask.nextReplyChunks = ["Back on Home."];
    world.ask.nextActions = preparedFor("home");
    speakUtterance(world, "Go home");
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.followed === placeOf(undefined) && s.claim === 0);
    expect(await getShell(runtime)).toMatchObject({ trail: [], assistant: "Sheet" });

    // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha": asked for Home with the sheet over Home, Talk keeps Sheet raised and keeps listening.
    const route = (await getShell(runtime)).route;
    world.ask.nextReplyChunks = ["Here is Home."];
    world.ask.nextActions = preparedFor("home");
    speakUtterance(world, "Go home");
    await until(runtime, Voice.Machine, (s) => s.sent === 3 && s.phase === "Listening" && s.mic === "On" && s.claim === 0);
    expect(await getShell(runtime)).toMatchObject({ trail: [], assistant: "Sheet", route });

    // spec/app/shell/index.md, "Agent navigation shows an admitted app or Home without minimizing Ask Alpha": Full over Home stays Full when opening Calendar.
    await sendShell(runtime, { type: "raise", detent: "Full" });
    world.ask.nextReplyChunks = ["Opening Calendar."];
    world.ask.nextActions = preparedFor("calendar");
    speakUtterance(world, "Open my calendar");
    await until(runtime, Voice.Machine, (s) => s.sent === 4 && s.phase === "Listening" && s.mic === "On" && s.followed === placeOf("Calendar") && s.claim === 0);
    expect(await getShell(runtime)).toMatchObject({ trail: ["Calendar"], assistant: "Full" });
    await sendShell(runtime, { type: "goBack" });
    await sendShell(runtime, { type: "goBack" });

    // spec/app/voice/index.md, "An active voice conversation may ask the shell to open Home or any admitted screen": the words of a reply never move the shell, even ones shaped as an old navigation tag; only what its actions prepared does.
    world.ask.nextReplyChunks = ["[NAVIGATE:Home] Back on Home."];
    speakUtterance(world, "Go home");
    await until(runtime, Voice.Machine, (s) => s.sent === 5 && s.phase === "Listening" && s.mic === "On" && s.claim === 0);
    expect(await getShell(runtime)).toMatchObject({ trail: ["Calendar"] });

    // spec/app/shell/index.md, "Opening an app shows it on top, with Ask Alpha where it was unless the full screen would hide the app"; spec/app/shell/index.md, "Home leaves every app and the drawer at once, and keeps Ask Alpha's sheet or typing over Home": the owner's own switch of apps and Home keep the sheet and Talk, and Home on Home lowers it with Talk still listening.
    await sendShell(runtime, { type: "raise", detent: "Sheet" });
    const switched = (await getShell(runtime)).route;
    await sendShell(runtime, { type: "openView", view: "Notes" });
    await sendShell(runtime, { type: "goHome" });
    await sendShell(runtime, { type: "goHome" });
    await until(runtime, Shell.Machine, (s) => s.route === switched + 3);
    expect(await getShell(runtime)).toMatchObject({ trail: [], assistant: "Bar" });
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.claim === 0);
    expect([(await getVoice(runtime)).sent, world.voice.engineHeld, world.voice.releaseEngineHoldCalls]).toEqual([5, true, 0]);

    await sendShell(runtime, { type: "raise", detent: "Sheet" });
    await sendShell(runtime, { type: "openView", view: "Clock" });
    expect(await getShell(runtime)).toMatchObject({ trail: ["Clock"], assistant: "Sheet" });
    await sendShell(runtime, { type: "goHome" });
    expect(await getShell(runtime)).toMatchObject({ trail: [], assistant: "Sheet" });
    world.ask.nextReplyChunks = ["Still here."];
    speakUtterance(world, "Are you still listening");
    await until(runtime, Voice.Machine, (s) => s.sent === 6 && s.phase === "Listening" && s.mic === "On");
  });
  // spec/app/voice/index.md, "A page served by Alpha's development server talks through that server's own Cloud speech relay, and a page that names none offers no Talk"
  it.each([false, true])("requires an owner restart after the relay loses its microphone with device speech available %s", async (onDevice) => {
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.onDevice = onDevice;
    const runtime = bootVoice(world);
    await until(runtime, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    await startLiveTurn(runtime);
    const listening = await getVoice(runtime);
    expect(listening.network).toBe(true);
    const sessionId = world.voice.activeMicSession;
    if (!sessionId) throw new Error("Expected an active relay microphone");
    world.voice.emitCloud?.({ type: "error", sessionId, code: "microphone-ended" });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle" || s.retryAt > 0 || s.session !== listening.session);
    await advance(runtime, 3_000);
    expect(await getVoice(runtime)).toMatchObject({
      phase: "Idle", mic: "Off", retryAt: 0, retries: 0, sent: 0, session: listening.session, route: listening.route,
    });
    expect(world.voice.activeMicSession).toBeUndefined();
    expect(world.voice.startCloudSpeechCalls).toBe(1);
    await startLiveTurn(runtime);
    expect(world.voice.startCloudSpeechCalls).toBe(2);
    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "The speech pipeline warms on startup, foreground return and account readiness without opening the microphone"; spec/app/voice/index.md, "Starting asks for the microphone the first time, opens it once it is allowed, and holds the speech engine while talking"; spec/app/voice/route.md, "Story: Choose where speech is processed"
  it("talks over Cloud speech on a phone with only the relay, under the signed-in key read again after a refused start, and warms the relay without waiting on it", async () => {
    const world = { ...scene(), phone: true };
    world.voice.onDevice = false;
    world.voice.relayWarmupHangs = true;
    world.voice.credentialId = "cred-owner-7";
    const runtime = bootVoice(world);
    expect(await runtime.runPromise(Effect.flatMap(VoiceBridge, (bridge) => bridge.available()))).toBe(true);

    await until(runtime, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    await untilCondition(runtime, () => world.voice.relayWarmups.length === 1, () => world.voice.relayWarmups);
    await sendVoice(runtime, { type: "returned" });
    await untilCondition(runtime, () => world.voice.relayWarmups.length === 2, () => world.voice.relayWarmups);
    expect([world.voice.relayWarmups, world.ask.warmUps]).toEqual([["production", "production"], []]);

    await sendVoice(runtime, { type: "startTalking", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    expect(world.voice.cloudStarts).toEqual([{ environment: "production", credentialId: "cred-owner-7" }]);
    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");

    world.voice.credentialId = "cred-owner-8";
    await sendVoice(runtime, { type: "startTalking", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.session === 2 && s.phase === "Idle" && s.failure === "NoFailure" && s.mic === "Off");
    await sendVoice(runtime, { type: "startTalking", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    expect(world.voice.cloudStarts.map((one) => one.credentialId)).toEqual(["cred-owner-7", "cred-owner-7", "cred-owner-8"]);
    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");

    world.signedIn = false;
    await sendVoice(runtime, { type: "returned" });
    await untilCondition(runtime, () => world.voice.relayWarmups.length === 3, () => world.voice.relayWarmups);
    await sendVoice(runtime, { type: "startTalking", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.session === 4 && s.phase === "Idle");
    expect([(await getVoice(runtime)).mic, world.voice.cloudStarts.length]).toEqual(["Off", 3]);
  });
});

/** Ask Alpha alone: the screen a spoken conversation from the composer draws. */
const talkMounts: Mount[] = [{ at: "assistant", load: () => import("../src/assistant/index.tsx") }];

const fundingLine = "Alpha Cloud couldn’t authorize this reply.";

/** How many messages in Ask Alpha's conversation read as the one out-of-funds line. */
const fundingRows = () => [...document.querySelectorAll("section[aria-label='Ask Alpha'] [role=log] article")].filter((row) => row.textContent?.includes(fundingLine)).length;

async function onComposer(world: Scene, ...otherMounts: Mount[]) {
  const { alpha } = await open(world, [...talkMounts, ...otherMounts]);
  return { alpha, area: assistant.runtime(alpha) };
}

const listening = (state: Voice.Voice) => state.phase === "Listening" && state.mic === "On";

async function endVoiceConversation(alpha: Alpha, area: ReturnType<typeof assistant.runtime>) {
  await press("Stop voice conversation");
  await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
}

/** Ask Alpha alone on `world`, with Talk tapped from its composer and `ready`, listening unless it says otherwise. */
async function talkingOnComposer(world: Scene, ready: (state: Voice.Voice) => boolean = listening) {
  const { alpha, area } = await onComposer(world);
  await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
  await drawnUntil(alpha, area, Composer, (state) => state.slot === "Open");
  await press("Talk");
  await drawnUntil(alpha, area, Voice.Machine, ready);
  return { alpha, area };
}

async function talkingWithTextComposer(world: Scene) {
  const { alpha, area } = await onComposer(world);
  await drawnUntil(alpha, area, Conversation, (state) => state.ready && state.observing);
  await drawnUntil(alpha, area, Composer, (state) => state.slot === "Open" && state.binding.owner > 0);
  await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
  await press("Talk");
  await drawnUntil(alpha, area, Voice.Machine, listening);
  return { alpha, area };
}

async function interruptStory(world: Scene, alpha: Alpha, area: ReturnType<typeof assistant.runtime>) {
  world.ask.acknowledgment = "Let me think of one.";
  world.ask.holdAfterTools = true;
  world.ask.holdAborts = true;
  world.ask.nextReplyChunks = ["Once there was a lighthouse."];
  speakUtterance(world, "Tell me a story");
  await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Speaking" && state.mic === "On" && state.queued > 0);
  world.voice.hearSoFar?.("wait");
  await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.heard);
  world.ask.acknowledgment = undefined;
}

/** Talk on `world`, stopped from its conversation once `meanwhile` has changed the phone, and quiet again. */
async function stoppedOnComposer(world: Scene, meanwhile: (talking: Awaited<ReturnType<typeof talkingOnComposer>>) => void | Promise<void>) {
  const { alpha, area } = await talkingOnComposer(world);
  await meanwhile({ alpha, area });
  await press("Open conversation");
  await press("Stop voice conversation");
  await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
  return { alpha, area };
}

/** Whether voice is closed by a stop not yet confirmed off, with neither Talk nor a new capture offered. */
async function closedByStop(world: Scene, area: ReturnType<typeof assistant.runtime>, starts = world.voice.startLiveCaptureCalls) {
  const state = await area.runPromise(Effect.flatMap(Voice.Machine, (voice) => voice.get()));
  return [state.latched, Voice.canStartTalking(state, 0), button("Talk"), world.voice.startLiveCaptureCalls - starts];
}

/** With the microphone off, Talk is offered and enabled, and a tap on it listens again. */
async function talksAgain(world: Scene, alpha: Alpha, area: ReturnType<typeof assistant.runtime>) {
  expect([world.voice.activeMicSession, button("Talk")?.disabled]).toEqual([undefined, false]);
  await press("Talk");
  await drawnUntil(alpha, area, Voice.Machine, listening);
}

/** Raise Ask Alpha to its sheet. */
const raiseSheet = (alpha: Alpha) => drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (machine) => machine.send({ type: "raise", detent: "Sheet" }))));

/** Ask Alpha alone on `world`, raised to its sheet once its composer is open. */
async function onSheet(world: Scene, ...otherMounts: Mount[]) {
  const { alpha, area } = await onComposer(world, ...otherMounts);
  await drawnUntil(alpha, area, Conversation, (state) => state.context.revision > 0);
  await drawnUntil(alpha, area, Composer, (state) => state.slot === "Open");
  await raiseSheet(alpha);
  return { alpha, area };
}

/** Open dictation from the composer, and wait until it is ready to record. */
async function dictating(alpha: Alpha, area: ReturnType<typeof assistant.runtime>) {
  await drawn(() => area.runPromise(dictate()));
  await drawnUntil(alpha, area, Voice.Machine, readyToRecord);
}

/** Bring Notes forward, as the shell does. */
const openNotes = (alpha: Alpha) => drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (machine) => machine.send({ type: "openView", view: "Notes" }))));

/** Focus Switch to keyboard and press it, as the owner does. */
async function switchToKeyboard() {
  await drawn(() => button("Switch to keyboard")?.focus());
  await press("Switch to keyboard");
}

/** Let the startup cover lift, as it does at the latest 2.5 s after start where Home is not drawn under it, before a step that checks nothing is on screen. */
async function coverLifted(alpha: Alpha) {
  const cover = () => document.querySelector('[role="status"][aria-label="Loading Alpha"]');
  for (let waited = 0; waited < 2500 && cover(); waited += 500) await later(alpha, 500);
  expect(cover()).toBeNull();
}

async function settleComposer(alpha: Alpha, check: () => boolean) {
  for (let turn = 0; turn < 400 && !check(); turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
  expect(check()).toBe(true);
}

async function startTalkWithAskFirstOff({ alpha, area }: Awaited<ReturnType<typeof onComposer>>) {
  await drawnUntil(alpha, alpha.runtime, Preferences, (s) => s.document.read.status === "Loaded" && !s.askFirst);
  await press("Talk");
  await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
}

describe("Talk from Ask Alpha's composer (spec/app/voice/index.md, \"Story: Hold a spoken conversation\")", () => {
  it.each([
    { name: "Home", view: undefined },
    { name: "Calendar", view: "Calendar" },
    { name: "Browser", view: "Browser" },
  ] as const)("draws the compact Talk waveform over $name during on-device speech", async ({ view }) => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await onComposer(world);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    if (view !== undefined) await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (machine) => machine.send({ type: "openView", view }))));
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.mic === "On");
    const waveform = () => document.querySelector("[data-alpha-pill-voice] [data-alpha-voice-animation]");
    expect(waveform()?.getAttribute("data-phase")).toBe("Listening");
    expect(waveform()?.children.length).toBe(5);

    await press("Mute microphone");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.muted && state.mic === "Off");
    expect(waveform()?.getAttribute("data-phase")).toBe("Muted");
    expect(world.voice.activeMicSession).toBeUndefined();

    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
    expect(waveform()).toBeNull();
  });

  it("a timer the agent starts and cancels, typed or by Talk, shows on Home and leaves it at once (spec/app/clock/timers.md, \"Story: Run multiple countdown timers\")", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await onComposer(world, ...only("home", "home/cards"));
    await drawnUntil(alpha, area, Conversation, (s) => s.ready);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
    const chip = () => document.querySelector("[aria-label^='Clock timer:']")?.getAttribute("aria-label");
    const agentTimer = (label: string, act: () => void) => () => {
      act();
      world.clock.version += 1;
      return [{ action: "CLOCK_TIMER", data: { text: label } }];
    };
    const agentDoes = (reply: string, actions: () => readonly unknown[]) => {
      world.ask.nextReplyChunks = [reply];
      world.ask.nextActions = actions;
    };
    const starts = (id: string) => agentTimer("Started", () => {
      world.clock.timers.push({ id, label: "", durationMs: 300_000, remainingMs: 300_000, status: "running",
        startedAtMs: world.now, endAtMs: world.now + 300_000, ringStartedAtMs: null, revision: 1, updatedAtMs: world.now });
    });
    const cancels = (id: string) => agentTimer("Cancelled", () => {
      world.clock.timers = world.clock.timers.filter((timer) => timer.id !== id);
      world.clock.deletedTimerIds.push(id);
    });

    const timersRead = (count: number) => drawn(() => vi.waitFor(() => expect(alpha.runtime.runSync(Timers.Machine.use((m) => m.get())).items).toHaveLength(count), { timeout: 10_000 }));
    const typed = async (words: string, send: number) => {
      await fill("Message Alpha", words);
      await press("Send");
      await drawnUntil(alpha, area, Conversation, (s) => s.turn.send.id === send && s.turn.reply === "Complete");
    };

    agentDoes("Your 5-minute timer is running.", starts("timer-1"));
    await typed("Set a timer for 5 minutes.", 1);
    await timersRead(1);
    await drawn(() => vi.waitFor(() => expect(chip()).toBe("Clock timer: Timer 05:00")));
    agentDoes("The timer is cancelled.", cancels("timer-1"));
    await typed("Cancel the timer.", 2);
    await timersRead(0);
    await drawn(() => vi.waitFor(() => expect(chip()).toBeUndefined()));

    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    agentDoes("Your 5-minute timer is running.", starts("timer-2"));
    speakUtterance(world, "Set a timer for 5 minutes.");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.phase === "Listening");
    await timersRead(1);
    await drawn(() => vi.waitFor(() => expect(chip()).toBe("Clock timer: Timer 05:00")));
    agentDoes("The timer is cancelled.", cancels("timer-2"));
    speakUtterance(world, "Cancel the timer.");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 2 && s.phase === "Listening");
    await timersRead(0);
    await drawn(() => vi.waitFor(() => expect(chip()).toBeUndefined()));
  });

  it("a Calendar change asked by Talk shows its card in the sheet and is made on Approve (spec/app/calendar/agent.md, \"The card shows in Ask Alpha too, under the reply that filed its request, typed or spoken\")", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await onSheet(world, ...only("assistant/calendar"));
    await drawnUntil(alpha, area, Conversation, (s) => s.ready);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
    const start = new Date(world.now + 86_400_000).toISOString();
    const end = new Date(world.now + 86_400_000 + 1_800_000).toISOString();
    world.ask.nextReplyChunks = ["I've proposed camera setup for tomorrow. It's waiting for your approval."];
    world.ask.nextActions = () => {
      world.calendar.approvals.push(agentRequest("approval-1", {
        action: "schedule_event", account: "owner", source: { calendarId: "eliza-calendar/primary" }, recurrence: null,
        fields: { title: "camera setup", description: "", location: "", startAt: start, endAt: end, isAllDay: false, timeZone: "UTC" },
      }));
      return [{ action: "CALENDAR", data: { subaction: "create_event", approvalRequestId: "approval-1" } }];
    };

    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    speakUtterance(world, "Put a 30 minute event called camera setup in that slot.");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1);
    await vi.waitFor(() => expect(button("Approve")).toBeDefined(), { timeout: 10_000 });
    expect(document.querySelector("section[aria-label='Calendar change']")?.textContent).toContain("camera setup");
    expect(world.calendar.writes).toEqual([]);
    await press("Approve");
    await drawn(() => vi.waitFor(() => expect(world.calendar.writes).toEqual(["approve approval-1", "create ev-camera-setup"]), { timeout: 10_000 }));
  });

  it('a failed typed reply\'s live notice goes once a later spoken turn is answered (spec/app/assistant/reply.md, "A failed reply offers the fix the agent named, and a limit reached shows its live wait, never sending the message again")', async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await onSheet(world);
    await drawnUntil(alpha, area, Conversation, (s) => s.ready);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
    const failureRow = () => document.querySelector("section[aria-label='Ask Alpha'] [role=log] [data-alpha-message-id='failure']");
    world.ask.refusal = { failureKind: "provider_issue", planAction: "retry" };
    await fill("Message Alpha", "Shaw walters");
    await press("Send");
    await drawnUntil(alpha, area, Conversation, (s) => s.turn.send.id === 1 && s.turn.reply === "Complete");
    await drawn(() => vi.waitFor(() => expect([failureRow() !== null, Boolean(button("Try again"))]).toEqual([true, true])));

    world.ask.refusal = undefined;
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    speakUtterance(world, "What is the weather like today?");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1);
    await drawn(() => vi.waitFor(() => expect(world.ask.said).toEqual(["Shaw walters", "What is the weather like today?"])));
    await drawn(() => vi.waitFor(() => expect([button("Try again"), button("Check for reply"), failureRow()]).toEqual([undefined, undefined, null])));
  });

  it("ends Talk for a call behind the call screen, quietly, and waits for the owner to start it again (spec/app/voice/index.md, \"A phone call ends Talk quietly, and only the owner starts it again\")", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const { alpha, area } = await onComposer(world, ...only("notice"));
    await drawnUntil(alpha, alpha.runtime, Phone, (state) => state.telecom === "NoCall");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.mic === "On");

    const issued = async () => (await alpha.runtime.runPromise(Effect.flatMap(Toasts, (toasts) => toasts.get()))).issued;
    const before = await issued();
    await seen(false);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle" && state.mic === "Off" && state.callNotice === "AwaitingCallCause");
    world.telephony.live = [{ id: "talk-interrupted", state: "active", connectedAt: world.now }];
    await drawn(() => world.telephony.report());
    await drawnUntil(alpha, alpha.runtime, Phone, (state) => state.telecom === "OrdinaryCall");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.callNotice === "CallNoticeOnReturn");
    world.telephony.live = [];
    await drawn(() => world.telephony.report());
    await drawnUntil(alpha, alpha.runtime, Phone, (state) => state.telecom === "NoCall");
    await seen(true);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle" && state.callNotice === "NoCallNotice");
    await drawn(() => undefined);
    expect([await issued() - before, document.body.textContent?.includes("phone call"), world.voice.startLiveCaptureCalls, world.voice.activeMicSession]).toEqual([0, false, 1, undefined]);

    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.mic === "On");
    expect(world.voice.startLiveCaptureCalls).toBe(2);

    const again = await issued();
    await seen(false);
    world.telephony.live = [{ id: "talk-shown-in-call", state: "active", connectedAt: world.now }];
    await drawn(() => world.telephony.report());
    await drawnUntil(alpha, alpha.runtime, Phone, (state) => state.telecom === "OrdinaryCall");
    await seen(true);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle" && state.mic === "Off" && state.callNotice === "NoCallNotice");
    await drawn(() => undefined);
    expect([await issued() - again, world.voice.activeMicSession]).toEqual([0, undefined]);
    world.telephony.live = [];
    await drawn(() => world.telephony.report());
    await drawnUntil(alpha, alpha.runtime, Phone, (state) => state.telecom === "NoCall");
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.mic === "On");
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
  });

  it("restores the local speaker before unrelated playback when Talk stops during a mute (spec/app/voice/index.md, \"Speaker mute is offered after the current speech bridge confirms gain control\")", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await onComposer(world);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.speaker === "SpeakerOn");
    expect(world.voice.speakerGainRequests).toEqual([false]);

    await press("Mute speaker");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.speaker === "SpeakerOff");
    expect(button("Unmute speaker")?.getAttribute("aria-pressed")).toBe("true");
    expect(world.voice.speakerMuted).toBe(true);
    expect(world.voice.activeMicSession).toBeDefined();
    await press("Unmute speaker");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.speaker === "SpeakerOn");

    const pending = Promise.withResolvers<void>();
    const began = Promise.withResolvers<void>();
    world.voice.speakerGainGate = async (muted) => {
      if (muted) {
        began.resolve();
        await pending.promise;
      }
    };
    try {
      await press("Mute speaker");
      await began.promise;
      expect(button("Mute speaker")?.disabled).toBe(true);
      await press("Stop voice conversation");
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Stopping");
      expect(world.voice.speakerGainRequests).toEqual([false, true, false, true]);
    } finally {
      pending.resolve();
    }
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
    expect(world.voice.speakerGainRequests).toEqual([false, true, false, true, false]);

    await area.runPromise(Effect.flatMap(VoiceBridge, (bridge) => Stream.runCollect(bridge.readAloud(1, "Another reading."))));
    expect(world.voice.speakerMutedAtPlayback).toEqual([false]);
  });

  // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"; spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
  it("offers Stop with no separate Send or keyboard control in Talk: Stop always cancels immediately, while sendTurn commits captured speech or recovers when empty", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await talkingOnComposer(world, (state) => listening(state) && state.speaker === "SpeakerOn");
    await press("Open conversation");
    const row = document.querySelector<HTMLElement>('section[aria-label="Voice conversation"]');
    expect(row).not.toBeNull();
    expect(button("Switch to keyboard")).toBeUndefined();
    expect(button("Send voice message")).toBeUndefined();
    expect([...row!.querySelectorAll("button")].map((control) => control.getAttribute("aria-label"))).toEqual([
      "Mute speaker", "Mute microphone", "Stop voice conversation",
    ]);
    expect(row!.textContent?.trim()).toBe("Listening");
    expect(row!.querySelector('[role="status"]')?.className).toContain("sr-only");
    await press("Mute speaker");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.speaker === "SpeakerOff");
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
    expect(world.voice.activeMicSession).toBeUndefined();
    expect(document.querySelector('section[aria-label="Voice conversation"]')).toBeNull();

    await talksAgain(world, alpha, area);
    const cancelledCapture = world.voice.activeMicSession;
    expect(cancelledCapture).toBeDefined();
    await drawn(() => world.voice.emitLocal?.("liveCaptureFrames", {
      captureId: cancelledCapture, frames: [], vad: [{ type: "speech-start", timestampMs: Date.now() }], peak: 0.4,
    }));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.heard);
    await drawn(() => world.voice.hearSoFar?.("Unsent words"));
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
    await drawn(() => speakUtterance(world, "Late final after stop"));
    expect([world.voice.activeMicSession, (await getVoice(area)).sent, world.ask.said]).toEqual([undefined, 0, []]);

    await talksAgain(world, alpha, area);
    const stopsBeforeEmptySend = world.voice.stopLiveCaptureCalls;
    await pressTalkKey("Enter");
    await drawnUntil(alpha, area, Voice.Machine, (state) => world.voice.stopLiveCaptureCalls > stopsBeforeEmptySend && state.phase === "Listening" && state.mic === "On" && !state.heard);
    expect([(await getVoice(area)).sent, world.ask.said]).toEqual([0, []]);

    const capture = world.voice.activeMicSession;
    expect(capture).toBeDefined();
    await drawn(() => world.voice.emitLocal?.("liveCaptureFrames", {
      captureId: capture, frames: [], vad: [{ type: "speech-start", timestampMs: Date.now() }], peak: 0.4,
    }));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.heard);
    const spoken = "What is on my calendar?";
    const turnBeforeSend = (await getVoice(area)).turn;
    const stopsBeforeSend = world.voice.stopLiveCaptureCalls;
    const closing = Promise.withResolvers<void>();
    world.voice.liveCaptureStopGate = () => closing.promise;
    try {
      await pressTalkKey("Enter");
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Transcribing" && state.mic === "Closing");
      await settleComposer(alpha, () => world.voice.stopLiveCaptureCalls > stopsBeforeSend);
      await drawn(() => speakUtterance(world, spoken));
    } finally {
      world.voice.liveCaptureStopGate = undefined;
      closing.resolve();
    }
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.sent === turnBeforeSend && state.mic === "On");
    expect(world.ask.said).toEqual([spoken]);
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
  });

  // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
  it("offers Talk again after a stop whose speech session the agent could not close, once the microphone and speech are off", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await stoppedOnComposer(world, () => { world.voice.agentClosesLiveCapture = false; });
    await talksAgain(world, alpha, area);
  });

  // spec/app/voice/index.md, "A stop that could not be confirmed keeps voice closed until the microphone and speech are confirmed off"
  it("keeps Talk and the microphone closed while the microphone is still held, and offers Talk again once a later ask confirms it off", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await stoppedOnComposer(world, () => { world.voice.liveCaptureReleaseFails = true; });
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.latched);
    const starts = world.voice.startLiveCaptureCalls;
    expect(await closedByStop(world, area, starts)).toEqual([true, false, undefined, 0]);

    await drawn(() => advance(area, Voice.releaseAgainMs));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.latched);
    expect(await closedByStop(world, area, starts)).toEqual([true, false, undefined, 0]);

    world.voice.liveCaptureReleaseFails = false;
    await seen(false);
    await seen(true);
    await drawnUntil(alpha, area, Voice.Machine, (state) => !state.latched);
    await talksAgain(world, alpha, area);
  });

  // spec/app/voice/index.md, "A stop that could not be confirmed keeps voice closed until the microphone and speech are confirmed off"
  it("offers Talk again without a return to the foreground once a microphone that let go late is asked again, less often each time", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await stoppedOnComposer(world, () => { world.voice.liveCaptureReleaseFails = true; });
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.latched);
    const asked = world.voice.stopLiveCaptureCalls;
    await drawn(() => advance(area, Voice.releaseAgainMs));
    await untilCondition(area, () => world.voice.stopLiveCaptureCalls === asked + 2);
    await drawn(() => advance(area, 0));
    const second = Voice.againAfter(Voice.releaseAgainMs);
    expect(second).toBeGreaterThan(Voice.releaseAgainMs);
    world.voice.liveCaptureReleaseFails = false;
    await drawn(() => advance(area, second - 1));
    expect(await closedByStop(world, area)).toEqual([true, false, undefined, 0]);
    await drawn(() => advance(area, 1));
    await drawnUntil(alpha, area, Voice.Machine, (state) => !state.latched);
    await talksAgain(world, alpha, area);
  });

  // spec/app/voice/index.md, "A heard turn waits for the send in hand, is sent once after it, and is given up quietly only after 30 s"; spec/app/voice/index.md, "A stop that could not be confirmed keeps voice closed until the microphone and speech are confirmed off"
  it("sends the first turn heard after a stop in the middle of a turn that could not be confirmed, once voice recovers", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await talkingOnComposer(world);
    world.ask.acknowledgment = "Let me look.";
    world.ask.holdAfterTools = true;
    speakUtterance(world, "Take your time");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Speaking" && state.mic === "On");
    world.voice.liveCaptureReleaseFails = true;
    await press("Open conversation");
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.latched);
    world.ask.acknowledgment = undefined;
    world.voice.liveCaptureReleaseFails = false;
    await drawn(() => advance(area, Voice.releaseAgainMs));
    await drawnUntil(alpha, area, Voice.Machine, (state) => !state.latched);
    await talksAgain(world, alpha, area);
    const spokenBefore = world.voice.spoken.length;
    const { sent } = await area.runPromise(Effect.flatMap(Voice.Machine, (machine) => machine.get()));
    speakUtterance(world, "Are you there");
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.sent > sent && state.turn > state.sent);
    expect([world.ask.said, world.voice.spoken.slice(spokenBefore).map(({ text }) => text)]).toEqual([["Take your time", "Are you there"], ["You said, Are you there"]]);
  });

  // spec/app/voice/index.md, "A heard turn waits for the send in hand, is sent once after it, and is given up quietly only after 30 s"; spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("sends a turn the owner says over Alpha once, after the turn it interrupted has let go of the agent", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await talkingOnComposer(world);
    await interruptStory(world, alpha, area);
    world.ask.nextReplyChunks = ["It is noon."];
    const spokenBefore = world.voice.spoken.length;
    speakUtterance(world, "What time is it");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Thinking" && state.sent === state.turn);
    for (let turn = 0; turn < 30; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    expect(world.ask.said).toEqual(["Tell me a story"]);

    world.ask.holdAborts = false;
    await drawn(() => { for (const release of world.ask.heldAborts.splice(0)) release(); });
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.turn > state.sent && state.sent > 1);
    expect([world.ask.said, world.voice.spoken.slice(spokenBefore).map(({ text }) => text)]).toEqual([["Tell me a story", "What time is it"], ["It is noon."]]);
  });

  // spec/app/voice/index.md, "A heard turn waits for the send in hand, is sent once after it, and is given up quietly only after 30 s"
  it("sends a turn heard while a typed message is still reaching the agent once, after it, and gives one up quietly only after 30 s", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await talkingWithTextComposer(world);
    world.ask.holdAfterTools = true;
    await fill("Message Alpha", "Typed first");
    await press("Send");
    await settleComposer(alpha, () => world.ask.turns.size === 1);
    speakUtterance(world, "Spoken second");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Thinking" && state.sent === state.turn);
    for (let turn = 0; turn < 30; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    expect([world.ask.said, world.voice.spoken]).toEqual([["Typed first"], []]);

    await drawn(() => [...world.ask.turns.values()][0]?.());
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.turn > state.sent && state.sent > 0);
    expect([world.ask.said, world.voice.spoken.map(({ text }) => text)]).toEqual([["Typed first", "Spoken second"], ["You said, Spoken second"]]);
    expect(world.ask.kept.get("c1")?.messages.filter(({ role }) => role === "user").map(({ text }) => text)).toEqual(["Typed first", "Spoken second"]);

    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, listening);
    world.ask.holdAfterTools = true;
    await fill("Message Alpha", "Typed again");
    await press("Send");
    await settleComposer(alpha, () => world.ask.turns.size === 1);
    speakUtterance(world, "Never sent");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Thinking");
    await drawn(() => advance(area, Voice.spokenTurnWaitMs - 1));
    expect((await area.runPromise(Effect.flatMap(Voice.Machine, (machine) => machine.get()))).phase).toBe("Thinking");
    await drawn(() => advance(area, 1));
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.turn > state.sent);
    await drawn(() => [...world.ask.turns.values()][0]?.());
    await drawnUntil(alpha, area, Conversation, (state) => state.turn.reply === "Complete");
    for (let turn = 0; turn < 30; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    expect([world.ask.said.slice(2), world.voice.spoken.length, (await getToasts(area as unknown as VoiceRuntime)).issued, document.querySelector("[data-alpha-voice-said]")]).toEqual([["Typed again"], 1, 0, null]);
  });

  it('speaks the opening before the first conversation is created and keeps the immediate answer separate (spec/app/assistant/reply.md, "Story: Hear a brief acknowledgment and still get the whole answer")', async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await talkingWithTextComposer(world);
    world.ask.holdCreates = true;
    world.ask.nextReplyChunks = ["Opened Notes."];
    speakUtterance(world, "Could you open Notes?");
    try {
      await settleComposer(alpha, () => world.ask.heldCreates.length === 1 && world.voice.played.length === 1);
      const cue = world.voice.played[0]?.text;
      expect(cue).toBe("Sure.");
      expect(world.ask.said).toEqual([]);
      world.ask.acknowledgment = cue;
    } finally {
      world.ask.holdCreates = false;
      await drawn(() => { for (const release of world.ask.heldCreates.splice(0)) release(); });
    }
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.sent === 1);
    expect(world.voice.played.map(({ text }) => text)).toEqual([world.ask.acknowledgment, "Opened Notes."]);
  });

  // spec/app/voice/index.md, "A heard turn waits for the send in hand, is sent once after it, and is given up quietly only after 30 s"
  it("sends a turn heard while a typed message waits for the conversation it asked for once, after the typed message", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await talkingWithTextComposer(world);
    world.ask.holdCreates = true;
    await fill("Message Alpha", "Typed first");
    await press("Send");
    await settleComposer(alpha, () => world.ask.heldCreates.length === 1);
    speakUtterance(world, "Spoken second");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Thinking" && state.sent === state.turn);
    for (let turn = 0; turn < 30; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    expect([world.ask.said, world.ask.heldCreates.length]).toEqual([[], 1]);

    world.ask.holdCreates = false;
    await drawn(() => { for (const release of world.ask.heldCreates.splice(0)) release(); });
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.turn > state.sent && state.sent > 0);
    expect([world.ask.said, world.ask.opened, world.voice.spoken.map(({ text }) => text)]).toEqual([["Typed first", "Spoken second"], 1, ["You said, Spoken second"]]);
    expect(world.ask.kept.get("c1")?.messages.filter(({ role }) => role === "user").map(({ text }) => text)).toEqual(["Typed first", "Spoken second"]);
  });

  // spec/app/voice/index.md, "A heard turn waits for the send in hand, is sent once after it, and is given up quietly only after 30 s"; spec/app/assistant/index.md, "Stored attachments are posted with their message, and a message whose attachments could not be stored never left"
  it("sends a turn heard while a typed message's attachment is still being stored once, after the typed message, also when the owner spoke over Alpha and sent it before the interrupted turn let go", async () => {
    const memory = memoryIndexedDB();
    const storing = { held: false, waiting: [] as (() => void)[] };
    vi.stubGlobal("indexedDB", {
      open(name: string) {
        if (!storing.held) return memory.open(name);
        const outer: { result: unknown; error: unknown; onsuccess: (() => void) | null; onerror: (() => void) | null; onupgradeneeded: (() => void) | null } =
          { result: undefined, error: null, onsuccess: null, onerror: null, onupgradeneeded: null };
        storing.waiting.push(() => {
          const inner = memory.open(name);
          inner.onupgradeneeded = () => { outer.result = inner.result; outer.onupgradeneeded?.(); };
          inner.onsuccess = () => { outer.result = inner.result; outer.onsuccess?.(); };
        });
        return outer;
      },
    });
    onTestFinished(() => { vi.unstubAllGlobals(); });
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.spokenFiles = [];
    world.files.texts["Documents/notes.txt"] = "Ten bytes.";
    const { alpha, area } = await onComposer(world, { at: "view:Files", load: () => import("../src/files/index.tsx") });
    const attachNotes = async () => {
      chatAction("Attach media");
      await expect.poll(() => document.querySelector('[aria-label="Attach files"]')).not.toBeNull();
      await drawn(() => [...document.querySelectorAll<HTMLButtonElement>('[aria-label="Attachment sources"] button')].find((item) => item.textContent === "Files")?.click());
      await expect.poll(() => button("Documents")).toBeDefined();
      await drawn(() => button("Documents")?.click());
      await expect.poll(() => button("notes.txt")?.disabled).toBe(false);
      await drawn(() => button("notes.txt")?.click());
      await expect.poll(() => button("Attach selected files")?.disabled).toBe(false);
      await drawn(() => button("Attach selected files")?.click());
      await drawnUntil(alpha, area, Composer, (state) => state.editor.files === 1);
    };
    await drawnUntil(alpha, area, Conversation, (state) => state.ready && state.observing);
    await drawnUntil(alpha, area, Composer, (state) => state.slot === "Open" && state.binding.owner > 0);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    await fill("Message Alpha", "Opening a chat");
    await press("Send");
    await drawnUntil(alpha, area, Conversation, (state) => state.turn.send.id === 1 && state.turn.reply === "Complete");
    await drawnUntil(alpha, area, Composer, (state) => state.away === "Free" && state.binding.conversation > 0);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, listening);
    await attachNotes();
    storing.held = true;
    await fill("Message Alpha", "Typed with a file");
    await press("Send");
    await settleComposer(alpha, () => storing.waiting.length > 0);
    speakUtterance(world, "Spoken after it");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Thinking" && state.sent === state.turn);
    for (let turn = 0; turn < 30; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    expect(world.ask.said).toEqual(["Opening a chat"]);

    storing.held = false;
    await drawn(() => { for (const release of storing.waiting.splice(0)) release(); });
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.turn > state.sent && state.sent > 0);
    expect([world.ask.said, world.voice.spoken.map(({ text }) => text)]).toEqual([["Opening a chat", "Typed with a file", "Spoken after it"], ["You said, Spoken after it"]]);
    expect(world.ask.kept.get("c1")?.messages.filter(({ role }) => role === "user").map(({ text }) => text)).toEqual(["Opening a chat", "Typed with a file", "Spoken after it"]);
    expect(world.ask.spokenFiles?.map(({ images }) => images?.map((image) => (image as { name?: string }).name))).toEqual([undefined, ["notes.txt"], undefined]);

    await attachNotes();
    await interruptStory(world, alpha, area);
    world.ask.holdAfterTools = false;
    const spokenBefore = world.voice.spoken.length;
    speakUtterance(world, "What time is it");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Thinking" && state.sent === state.turn);
    storing.held = true;
    await fill("Message Alpha", "Second with a file");
    await press("Send");
    await settleComposer(alpha, () => storing.waiting.length > 0);
    world.ask.holdAborts = false;
    await drawn(() => { for (const release of world.ask.heldAborts.splice(0)) release(); });
    for (let turn = 0; turn < 30; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    expect(world.ask.said.slice(3)).toEqual(["Tell me a story"]);

    storing.held = false;
    await drawn(() => { for (const release of storing.waiting.splice(0)) release(); });
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.turn > state.sent && world.ask.said.length === 6);
    expect([world.ask.said.slice(3), world.voice.spoken.slice(spokenBefore).map(({ text }) => text)]).toEqual([["Tell me a story", "Second with a file", "What time is it"], ["You said, What time is it"]]);
    expect(world.ask.spokenFiles?.slice(3).map(({ images }) => images?.map((image) => (image as { name?: string }).name))).toEqual([undefined, ["notes.txt"], undefined]);
  });

  // spec/app/voice/index.md, "A stop that could not be confirmed keeps voice closed until the microphone and speech are confirmed off"
  it("keeps voice closed when Alpha returns to the foreground while it is still asking whether the microphone is off", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await stoppedOnComposer(world, () => { world.voice.liveCaptureReleaseFails = true; });
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.latched);
    const slow = Promise.withResolvers<void>();
    world.voice.liveCaptureStopGate = () => slow.promise;
    const asked = world.voice.stopLiveCaptureCalls;
    await drawn(() => advance(area, Voice.releaseAgainMs));
    await untilCondition(area, () => world.voice.stopLiveCaptureCalls > asked);
    await seen(false);
    await seen(true);
    world.voice.liveCaptureStopGate = undefined;
    slow.resolve();
    await untilCondition(area, () => world.voice.stopLiveCaptureCalls > asked + 2);
    await drawn(() => advance(area, 0));
    expect([world.voice.activeMicSession === undefined, ...(await closedByStop(world, area))]).toEqual([false, true, false, undefined, 0]);
  });

  // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
  it("offers Talk again after a stop whose speaker volume could not be set back, and Talk listens once it can be", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await stoppedOnComposer(world, async (talking) => {
      await drawnUntil(talking.alpha, talking.area, Voice.Machine, (state) => state.speaker === "SpeakerOn");
      await press("Mute speaker");
      await drawnUntil(talking.alpha, talking.area, Voice.Machine, (state) => state.speaker === "SpeakerOff");
      world.voice.speakerGainGate = (muted) => muted ? Promise.resolve() : Promise.reject(new Error("Output gain unavailable"));
    });
    expect([world.voice.speakerMuted, (await getVoice(area)).latched, button("Talk")?.disabled]).toEqual([true, false, false]);
    world.voice.speakerGainGate = undefined;
    await talksAgain(world, alpha, area);
  });

  // spec/app/voice/index.md, "A stop that could not be confirmed keeps voice closed until the microphone and speech are confirmed off"
  it("never stops a reading the owner started while voice was closed by a speech stop, and offers Talk again once that stop is confirmed", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await stoppedOnComposer(world, () => { world.voice.playbackStopFails = true; });
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.latched);
    world.voice.playbackStopFails = false;
    const read = Promise.withResolvers<void>();
    world.voice.playbackHold = () => read.promise;
    const reading = area.runPromise(Effect.flatMap(VoiceBridge, (bridge) => Stream.runCollect(bridge.readAloud(1, "A page read aloud."))));
    await untilCondition(area, () => world.voice.played.some((one) => one.text === "A page read aloud."));
    const stops = world.voice.playbackStops.length;
    await drawn(() => advance(area, Voice.releaseAgainMs));
    expect([world.voice.playbackStops.slice(stops), ...(await closedByStop(world, area))]).toEqual([[], true, false, undefined, 0]);

    world.voice.playbackHold = undefined;
    read.resolve();
    await reading;
    await drawn(() => advance(area, Voice.againAfter(Voice.releaseAgainMs)));
    await drawnUntil(alpha, area, Voice.Machine, (state) => !state.latched);
    expect(world.voice.playbackStops.slice(stops)).toEqual([undefined]);
    await talksAgain(world, alpha, area);
  });

  // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
  it("offers Talk again after a stop the relay rejected while it was starting a session it then refused, and keeps voice closed for one it opened", async () => {
    const { world, alpha, area } = await openCloudVoiceSheet(false);
    const starting = Promise.withResolvers<void>();
    world.voice.cloudStartGate = () => starting.promise;
    world.voice.cloudStopFails = true;
    const starts = world.voice.startCloudSpeechCalls;
    await press("Talk");
    await untilCondition(area, () => world.voice.startCloudSpeechCalls > starts);
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle" && state.latched);
    starting.reject(rejection("Cloud speech could not connect", "connect"));
    world.voice.cloudStartGate = undefined;
    await drawn(() => advance(area, Voice.releaseAgainMs));
    await drawnUntil(alpha, area, Voice.Machine, (state) => !state.latched);

    world.voice.cloudStopFails = false;
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.network);
    world.voice.cloudStopFails = true;
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle" && state.latched);
    await drawn(() => advance(area, Voice.releaseAgainMs));
    expect([(await getVoice(area)).latched, button("Talk")]).toEqual([true, undefined]);
  });

  // spec/app/voice/index.md, "A stop that could not be confirmed keeps voice closed until the microphone and speech are confirmed off"
  it("keeps voice closed and retries stop when reopening Cloud speech fails after the relay started and stopCloudSpeech fails", async () => {
    const { world, alpha, area } = await openCloudVoiceSheet(false);
    world.voice.onDevice = false;
    world.voice.localReady = false;
    world.voice.liveCaptureAvailable = false;
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => listening(state) && state.network);
    const sessionId = world.voice.activeMicSession;
    expect(sessionId).toBeDefined();

    await press("Mute microphone");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.muted && state.mic === "Off");

    world.voice.cloudUnmuteGate = () => Promise.reject(rejection("Relay session unauthorized", "unauthorized"));
    world.voice.cloudStopFails = true;
    await press("Unmute microphone");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle" && state.latched);
    expect([world.voice.activeMicSession, button("Talk")]).toEqual([sessionId, undefined]);

    world.voice.cloudUnmuteGate = undefined;
    world.voice.cloudStopFails = false;
    await drawn(() => advance(area, Voice.releaseAgainMs));
    await drawnUntil(alpha, area, Voice.Machine, (state) => !state.latched);
    expect([world.voice.activeMicSession, button("Talk") !== undefined]).toEqual([undefined, true]);
  });

  it("keeps the speaker control hidden when the live bridge refuses gain (spec/app/voice/index.md, \"Speaker mute is offered after the current speech bridge confirms gain control\")", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.voice.speakerGainGate = () => Promise.reject(new Error("Output gain unavailable"));
    const { alpha, area } = await onComposer(world);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.speaker === "SpeakerUnavailable");
    expect(button("Mute speaker")).toBeUndefined();
    expect(button("Mute microphone")).toBeDefined();
    expect(world.voice.activeMicSession).toBeDefined();
  });

  it("keeps the resting Talk control visible but unavailable on a browser without speech", async () => {
    const world = scene();
    const { alpha } = await open(world, talkMounts);
    await drawnUntil(alpha, assistant.runtime(alpha), Voice.Machine, (state) => state.warmed);
    const talk = button("Talk");
    expect(talk?.disabled).toBe(true);
    await drawn(() => talk?.click());
    expect([world.voice.startLiveCaptureCalls, world.voice.startCloudSpeechCalls]).toEqual([0, 0]);
  });

  async function openCloudVoiceSheet(waitWarmup = false) {
    const world = { ...scene(), phone: true };
    world.voice.onDevice = false;
    world.voice.credentialId = "cred-owner-9";
    const { alpha, area } = await onComposer(world);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    if (waitWarmup) await settleComposer(alpha, () => world.voice.relayWarmups.length === 1);
    await drawnUntil(alpha, area, Conversation, (s) => s.ready && s.observing && s.context.revision > 0);
    await drawnUntil(alpha, area, Composer, (state) => state.slot === "Open");
    await raiseSheet(alpha);
    return { world, alpha, area };
  }

  // spec/app/voice/index.md, "Starting asks for the microphone the first time, opens it once it is allowed, and holds the speech engine while talking"; spec/app/voice/index.md, "Signing in, out or to another account changes the route, invalidates warmup, and ends a running conversation"; spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"; spec/app/assistant/dock.md, "While voice owns Ask Alpha, the sheet can still be dragged and a stowed pill stays stowed once voice ends"
  it("a signed-in owner taps Talk and talks over the relay under the account's key, Stop ends it, and after signing in to another account the first Talk speaks under the new key", async () => {
    const { world, alpha, area } = await openCloudVoiceSheet(true);

    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    await drawnUntil(alpha, area, Dock, (s) => s.voice);
    expect([world.voice.cloudStarts, world.voice.activeMicSession !== undefined, button("Talk")]).toEqual([
      [{ environment: "production", credentialId: "cred-owner-9" }], true, undefined,
    ]);

    // spec/app/voice/index.md, "What the owner says is shown as it is heard"
    const preview = () => document.querySelector('[aria-label="Heard so far, not sent"]')?.textContent;
    const sessionId = world.voice.activeMicSession;
    await drawn(() => {
      world.voice.emitCloud?.({ type: "speech-start", sessionId });
      world.voice.emitCloud?.({ type: "transcript", sessionId, text: "Looking up my calendar", final: false });
    });
    await settleComposer(alpha, () => preview() === "Looking up my calendar");
    expect(world.ask.said).toEqual([]);
    await press("Mute microphone");
    await settleComposer(alpha, () => preview() === undefined);
    await drawn(() => {
      world.voice.emitCloud?.({ type: "transcript", sessionId, text: "A retired capture", final: false });
      world.voice.emitCloud?.({ type: "speech-end", sessionId, text: "" });
    });
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.muted && state.mic === "Off");
    expect(preview()).toBeUndefined();

    // spec/app/voice/index.md, "Mute turns the microphone off and discards what was said and not yet sent, and unmuting opens it again only where Alpha listens"; spec/app/voice/index.md, "When the whole reply has been heard, Alpha listens for the next turn"
    await press("Unmute microphone");
    await drawnUntil(alpha, area, Voice.Machine, (state) => !state.muted && state.phase === "Listening" && state.mic === "On");
    expect(world.voice.activeMicSession).toBe(sessionId);
    const words = ["What is on my calendar?", "And tomorrow?"];
    for (const [index, text] of words.entries()) {
      await drawn(() => {
        world.voice.emitCloud?.({ type: "speech-start", sessionId });
        world.voice.emitCloud?.({ type: "speech-end", sessionId, text });
      });
      await later(alpha, CLOUD_TURN_GAP_MS);
      await drawnUntil(alpha, area, Voice.Machine, (state) =>
        state.sent === index + 1 && state.turn === index + 2 && state.phase === "Listening" && state.mic === "On");
    }
    expect(world.ask.said).toEqual(words);
    expect([world.voice.activeMicSession, world.voice.startCloudSpeechCalls]).toEqual([sessionId, 1]);

    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle" && s.mic === "Off");
    await drawnUntil(alpha, area, Dock, (s) => !s.voice);
    expect([world.voice.activeMicSession, world.voice.stopCloudSpeechCalls > 0, button("Talk") !== undefined]).toEqual([undefined, true, true]);

    world.voice.credentialId = "cred-owner-10";
    const before = (await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()))).route.key;
    await drawn(() => world.voice.signedInHere?.());
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.route.key !== before && s.route.consent && s.warmed);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    expect(world.voice.cloudStarts.map((one) => one.credentialId)).toEqual(["cred-owner-9", "cred-owner-10"]);
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");

    world.signedIn = false;
    await seen(false);
    await seen(true);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.route.account === "SignedOut" && !s.route.consent);
  });

  // spec/app/voice/index.md, "What the owner said shows at once as their message, with Alpha's working dots and then its reply under it, until the conversation records it"; spec/app/voice/index.md, "Mute turns the microphone off and discards what was said and not yet sent, and unmuting opens it again only where Alpha listens"; spec/app/voice/index.md, "Speaker mute is offered after the current speech bridge confirms gain control"
  it("draws a Talk turn as the Sunday demo build did: the speaker dimmed while connecting, what was said with working dots at once, and the relay microphone really closed, and shown paused, while Alpha answers", async () => {
    const { world, alpha, area } = await openCloudVoiceSheet(false);
    world.voice.relayEchoCancelled = false;

    const connected = Promise.withResolvers<void>();
    world.voice.cloudStartGate = () => connected.promise;
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Starting");
    const row = () => [...document.querySelectorAll<HTMLButtonElement>('section[aria-label="Voice conversation"] button')]
      .map((control) => `${control.getAttribute("aria-label")}${control.disabled ? " (dimmed)" : ""}`);
    expect(row()).toEqual(["Mute speaker (dimmed)", "Microphone status unconfirmed (dimmed)", "Stop voice conversation"]);
    connected.resolve();
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.speaker === "SpeakerOn");
    expect(row()).toEqual(["Mute speaker", "Mute microphone", "Stop voice conversation"]);

    const said = () => document.querySelector("[data-alpha-voice-said]")?.textContent;
    const dots = () => document.querySelector('[role="status"][aria-label="Sending"]');
    const asked = "What is on my calendar?";
    const recorded = () => [...document.querySelectorAll("[data-alpha-message-id]")].filter((one) => one.textContent?.includes(asked)).length;
    const done = Promise.withResolvers<void>();
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = ["Nothing is on your calendar today."];
    world.ask.holdDoneAfterReady = done.promise;
    // spec/app/assistant/chats.md, "A conversation made new here shows what it holds while its page is read": what was said and the dots stay in place, never loading rows, while the page of the conversation made for the first turn is read.
    world.ask.holdPages = true;
    const loadingRows = () => document.querySelector("section[aria-label='Ask Alpha'] [role=log] [aria-busy]");
    const sessionId = world.voice.activeMicSession;
    await drawn(() => {
      world.voice.emitCloud?.({ type: "speech-start", sessionId });
      world.voice.emitCloud?.({ type: "speech-end", sessionId, text: asked });
    });
    await later(alpha, CLOUD_TURN_GAP_MS);
    const mic = async () => {
      const control = button(/^(Mute microphone|Microphone paused while Alpha responds)$/);
      return { closed: (await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()))).mic !== "On", pressed: control?.getAttribute("aria-pressed") };
    };
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Thinking" && s.sent === 1);
    await settleComposer(alpha, () => world.ask.turns.size === 1);
    await drawnUntil(alpha, area, Chats, (s) => s.chosen > 0 && s.page.status === "Loading");
    expect([said(), dots() !== null, recorded(), loadingRows()]).toEqual([asked, true, 0, null]);
    world.ask.holdPages = false;
    for (const release of world.ask.heldPages.splice(0)) release();
    await drawnUntil(alpha, area, Chats, (s) => s.page.status === "Loaded");
    expect([said(), dots() !== null, recorded()]).toEqual([asked, true, 0]);
    expect(row()).toEqual(["Mute speaker", "Microphone paused while Alpha responds (dimmed)", "Stop voice conversation"]);

    expect(await mic()).toEqual({ closed: true, pressed: "true" });

    // spec/app/voice/index.md, "Alpha's reply is spoken a sentence at a time, sentences streamed before the reply is complete included, and only for the current turn": a relay capture without the echo canceller keeps the microphone closed through the whole reply, as v119 held it, so paused is true there.
    await drawn(() => [...world.ask.turns.values()][0]?.());
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.network);
    for (let turn = 0; turn < 15; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    // spec/app/voice/index.md, "What the owner said shows at once as their message, with Alpha's working dots and then its reply under it, until the conversation records it": once Alpha speaks, its reply's text has taken the dots' place, before the conversation records it (v119 45f6bed30 agent-adapter.ts:2253-2254).
    const replying = () => document.querySelector("[data-alpha-voice-reply]")?.textContent;
    expect([said(), dots() !== null, replying(), recorded()]).toEqual([asked, false, "Nothing is on your calendar today.", 0]);
    expect(row()).toEqual(["Mute speaker", "Microphone paused while Alpha responds (dimmed)", "Stop voice conversation"]);
    expect([await mic(), (await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()))).mic]).toEqual([{ closed: true, pressed: "true" }, "Off"]);

    done.resolve();
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.turn === 2 && s.mic === "On");
    await settleComposer(alpha, () => recorded() === 1);
    expect([said(), dots(), replying(), world.ask.said]).toEqual([undefined, null, undefined, [asked]]);
    expect(row()).toEqual(["Mute speaker", "Mute microphone", "Stop voice conversation"]);

    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "What the owner said shows at once as their message, with Alpha's working dots and then its reply under it, until the conversation records it"; spec/app/assistant/reply.md, "Spoken action feedback starts at once and gives way to the reply within 2.5 s"
  it("shows and speaks the acknowledgment and each new step once, then the reply before the conversation records it", async () => {
    const { world, alpha, area } = await openCloudVoiceSheet(false);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    const done = Promise.withResolvers<void>();
    world.ask.acknowledgment = "Let me check your calendar.";
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = ["Nothing is on your calendar today."];
    world.ask.holdDoneAfterReady = done.promise;
    const sessionId = world.voice.activeMicSession;
    await drawn(() => {
      world.voice.emitCloud?.({ type: "speech-start", sessionId });
      world.voice.emitCloud?.({ type: "speech-end", sessionId, text: "What is on my calendar?" });
    });
    await later(alpha, CLOUD_TURN_GAP_MS);
    const tail = () => ({
      dots: document.querySelector('[role="status"][aria-label="Sending"]') !== null,
      written: document.body.textContent?.includes("Let me check your calendar.") ?? false,
      reply: document.querySelector("[data-alpha-voice-reply]")?.textContent,
    });
    await settleComposer(alpha, () => world.voice.spoken.length === 1);
    for (let turn = 0; turn < 15; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    expect([world.voice.spoken.map((one) => one.text), tail()]).toEqual([["Let me check your calendar."], { dots: false, written: true, reply: undefined }]);
    const next = "I’ve finished that step in Calendar. Next I’ll check your reminders.";
    await drawn(() => { const step = [...world.ask.turns.values()][0]; step?.(calendarThenReminders); step?.(calendarThenReminders); });
    await settleComposer(alpha, () => world.voice.spoken.length === 2 && document.body.textContent?.includes(next) === true);
    expect(world.voice.spoken.map((one) => one.text)).toEqual(["Let me check your calendar.", next]);
    await drawn(() => [...world.ask.turns.values()][0]?.());
    await settleComposer(alpha, () => tail().reply !== undefined);
    expect(tail()).toEqual({ dots: false, written: false, reply: "Nothing is on your calendar today." });
    done.resolve();
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.turn === 2 && s.mic === "On");
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "What the owner says is shown as it is heard"
  it("over the Cloud relay, a pause inside a sentence keeps it one turn, as v119's long gap did, and a finished sentence is sent once the gap passes", async () => {
    const { world, alpha, area } = await openCloudVoiceSheet(false);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    const sessionId = world.voice.activeMicSession;
    const preview = () => document.querySelector('[aria-label="Heard so far, not sent"]')?.textContent;
    const state = () => area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
    const heard = (text: string) => drawn(() => {
      world.voice.emitCloud?.({ type: "speech-start", sessionId });
      world.voice.emitCloud?.({ type: "speech-end", sessionId, text });
    });

    // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically": the demo's D07 take, where the relay ends its turn at the pause after the checklist's name and the owner goes on.
    const name = "Make a checklist called shoot day checklist.";
    const items = "Pixel, pack the tripod plate, bring the blue notebook.";
    const opening = "Make a checklist";
    await drawn(() => {
      world.voice.emitCloud?.({ type: "speech-start", sessionId });
      world.voice.emitCloud?.({ type: "transcript", sessionId, text: opening, final: false });
    });
    await settleComposer(alpha, () => preview() === opening);
    await drawn(() => world.voice.emitCloud?.({ type: "transcript", sessionId, text: "Um.", final: false }));
    expect(preview()).toBe(opening);
    await drawn(() => world.voice.emitCloud?.({ type: "speech-end", sessionId, text: name }));
    await later(alpha, CLOUD_TURN_GAP_MS - 100);
    await settleComposer(alpha, () => preview() === name);
    expect([(await state()).sent, (await state()).phase, (await state()).mic, world.ask.said]).toEqual([0, "Listening", "On", []]);
    await heard(items);
    await later(alpha, CLOUD_TURN_GAP_MS - 100);
    expect([(await state()).sent, world.ask.said]).toEqual([0, []]);
    await later(alpha, 100);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.turn === 2 && s.phase === "Listening" && s.mic === "On");
    expect(world.ask.said).toEqual([`${name} ${items}`]);

    // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically": a finished sentence is sent once the gap passes, and not before.
    const asked = "What is on my calendar tomorrow?";
    await heard(asked);
    await later(alpha, CLOUD_TURN_GAP_MS - 1);
    expect([(await state()).sent, world.ask.said.length]).toEqual([1, 1]);
    await later(alpha, 1);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 2 && s.turn === 3 && s.phase === "Listening");
    expect(world.ask.said).toEqual([`${name} ${items}`, asked]);

    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
  });

  async function startCloudTalk() {
    const opened = await openCloudVoiceSheet(false);
    await press("Talk");
    await drawnUntil(opened.alpha, opened.area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    const sessionId = opened.world.voice.activeMicSession;
    const state = () => opened.area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
    const heard = (text: string) => drawn(() => {
      opened.world.voice.emitCloud?.({ type: "speech-start", sessionId });
      opened.world.voice.emitCloud?.({ type: "speech-end", sessionId, text });
    });
    return { ...opened, sessionId, state, heard };
  }

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"
  it("over the Cloud relay, speech that starts again within the gap holds the turn open until its own words end, then sends both as one turn", async () => {
    const { world, alpha, area, sessionId, state, heard } = await startCloudTalk();
    const name = "Make a checklist called shoot day checklist.";
    const items = "Pixel, pack the tripod plate, bring the blue notebook.";
    await heard(name);
    await later(alpha, CLOUD_TURN_GAP_MS - 200);
    // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically": the owner goes on before the gap ends, and is still speaking long after it would have ended; v119 cleared its timers on new speech (voice-assistant-session.ts:827-830).
    await drawn(() => world.voice.emitCloud?.({ type: "speech-start", sessionId }));
    await later(alpha, 2000);
    expect([(await state()).sent, (await state()).phase, world.ask.said]).toEqual([0, "Listening", []]);
    await finishJoinedCloudTurn(alpha, area, world, sessionId, `${name} ${items}`, items);
  });

  async function finishJoinedCloudTurn(
    alpha: Awaited<ReturnType<typeof startCloudTalk>>["alpha"],
    area: Awaited<ReturnType<typeof startCloudTalk>>["area"],
    world: Awaited<ReturnType<typeof startCloudTalk>>["world"],
    sessionId: Awaited<ReturnType<typeof startCloudTalk>>["sessionId"],
    expected: string,
    items: string,
  ) {
    await drawn(() => world.voice.emitCloud?.({ type: "speech-end", sessionId, text: items }));
    await later(alpha, CLOUD_TURN_GAP_MS);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.turn === 2 && s.phase === "Listening");
    expect(world.ask.said).toEqual([expected]);
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
  }

  async function withUnifiedPageFetch(
    handler: (url: string, body: Record<string, unknown>) => Response,
    run: () => Promise<void>,
  ) {
    const meta = Object.assign(document.createElement("meta"), { name: "alpha-cloud-speech", content: "/cloud" });
    document.head.append(meta);
    const priorDevices = Object.getOwnPropertyDescriptor(navigator, "mediaDevices");
    Object.defineProperty(navigator, "mediaDevices", { configurable: true, value: { getUserMedia: () => Promise.resolve({ getTracks: () => [], getAudioTracks: () => [] }) } });
    const originalFetch = globalThis.fetch;
    vi.stubGlobal("fetch", (input: string | URL | Request, init?: RequestInit) => {
      const url = typeof input === "string" ? input : input instanceof URL ? input.toString() : input.url;
      if (!url.endsWith("/api/v1/alpha/voice/turn")) return originalFetch(input, init);
      const body = typeof init?.body === "string" ? (JSON.parse(init.body) as Record<string, unknown>) : {};
      return Promise.resolve(handler(url, body));
    });
    try {
      await run();
    } finally {
      vi.unstubAllGlobals();
      meta.remove();
      if (priorDevices) Object.defineProperty(navigator, "mediaDevices", priorDevices);
      else Reflect.deleteProperty(navigator, "mediaDevices");
    }
  }

  // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"
  it("over the Cloud relay, committing within the gap sends the finished sentence immediately with zero gap wait, Alpha answers it, and Talk stays listening", async () => {
    const { world, alpha, area, state, heard } = await startCloudTalk();
    const asked = "What is on my calendar tomorrow?";
    await heard(asked);
    await pressTalkKey("Enter");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.turn === 2 && s.phase === "Listening" && s.mic === "On");
    const after = await state();
    expect([after.sent, after.mic, world.ask.said]).toEqual([1, "On", [asked]]);
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "What the owner says is shown as it is heard"
  it("over the Cloud relay, empty commit returns cleanly to Listening, and committing while speaking flushes interim words without waiting for silence", async () => {
    const { world, alpha, area, sessionId, state } = await startCloudTalk();
    const asked = "What is on my calendar tomorrow?";
    await pressTalkKey("Enter");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && !s.heard);
    expect([(await state()).sent, world.ask.said]).toEqual([0, []]);

    await drawn(() => {
      world.voice.emitCloud?.({ type: "speech-start", sessionId });
      world.voice.emitCloud?.({ type: "transcript", sessionId, text: asked, final: false });
    });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.heard);
    await pressTalkKey("Enter");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.turn === 2 && s.phase === "Listening" && s.mic === "On");
    expect(world.ask.said).toEqual([asked]);
    await endVoiceConversation(alpha, area);
  });

  // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
  it("over the Cloud relay, Stop while speaking or within the gap cancels immediately on the first press, discards speech, and sends nothing", async () => {
    const first = await startCloudTalk();
    await first.heard("What is on my calendar tomorrow?");
    await press("Stop voice conversation");
    await drawnUntil(first.alpha, first.area, Voice.Machine, (s) => s.phase === "Idle");
    await later(first.alpha, CLOUD_TURN_GAP_MS + 500);
    expect([(await first.state()).sent, first.world.ask.said]).toEqual([0, []]);

    await press("Talk");
    await drawnUntil(first.alpha, first.area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    const secondSession = first.world.voice.activeMicSession;
    await drawn(() => first.world.voice.emitCloud?.({ type: "speech-start", sessionId: secondSession }));
    await drawnUntil(first.alpha, first.area, Voice.Machine, (s) => s.heard);
    await press("Stop voice conversation");
    await drawnUntil(first.alpha, first.area, Voice.Machine, (s) => s.phase === "Idle");
    await drawn(() => first.world.voice.emitCloud?.({ type: "speech-end", sessionId: secondSession, text: "Late final after cancel" }));
    await later(first.alpha, CLOUD_TURN_GAP_MS + 500);
    expect([(await first.state()).sent, first.world.ask.said]).toEqual([0, []]);
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "Alpha's reply is spoken a sentence at a time, sentences streamed before the reply is complete included, and only for the current turn"
  it("in Local Voice + Cloud LLM mode, streams complete unified NDJSON sentences into local Paradee TTS without splitting mid-sentence on commas or stray newlines", async () => {
    const sentenceGate = Promise.withResolvers<void>();
    const restGate = Promise.withResolvers<void>();
    const encoder = new TextEncoder();
    const seenRequests: Array<{ readonly url: string; readonly body: Record<string, unknown> }> = [];
    const { world, alpha, area } = await openPhoneTalk(false);
    await raiseSheet(alpha);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    try {
      await withUnifiedPageFetch((url, body) => {
        seenRequests.push({ url, body });
        const turnId = typeof body.turnId === "string" ? body.turnId : "turn-1";
        const stream = new ReadableStream<Uint8Array>({
          async start(controller) {
            controller.enqueue(encoder.encode(`${JSON.stringify({ t: "llm_delta", turnId, delta: "Sunlight scatters across tiny air molecules,\nand " })}\n`));
            await sentenceGate.promise;
            controller.enqueue(encoder.encode(`${JSON.stringify({ t: "llm_delta", turnId, delta: "shorter blue waves reach our eyes. " })}\n`));
            await restGate.promise;
            controller.enqueue(encoder.encode(`${JSON.stringify({ t: "llm_delta", turnId, delta: "Look up at 3 pm." })}\n`));
            controller.enqueue(encoder.encode(`${JSON.stringify({
              t: "done",
              turnId,
              transcript: "Why is the sky blue?",
              text: "Sunlight scatters across tiny air molecules,\nand shorter blue waves reach our eyes. Look up at 3 pm.",
              audioChunks: 0,
            })}\n`));
            controller.close();
          },
        });
        return new Response(stream, { status: 200, headers: { "content-type": "application/x-ndjson" } });
      }, async () => {
        await drawn(() => speakUtterance(world, "Why is the sky blue?"));
        await settleComposer(alpha, () => document.querySelector("[data-alpha-voice-reply]")?.textContent?.includes("Sunlight scatters across tiny air molecules") === true);
        expect(world.voice.spoken).toEqual([]);

        sentenceGate.resolve();
        await settleComposer(alpha, () => world.voice.spoken.length === 1);
        expect(seenRequests.some((req) => req.url === "/cloud/api/v1/alpha/voice/turn" && req.body.tts === false && req.body.text === "Why is the sky blue?")).toBe(true);
        expect(world.voice.spoken).toEqual([
          { text: "Sunlight scatters across tiny air molecules, and shorter blue waves reach our eyes.", append: false, replace: true, channel: "local" },
        ]);
        expect(world.ask.said).toEqual([]);

        restGate.resolve();
        await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 1 && s.turn === 2);
        expect(world.voice.spoken).toEqual([
          { text: "Sunlight scatters across tiny air molecules, and shorter blue waves reach our eyes.", append: false, replace: true, channel: "local" },
          { text: "Look up at three P M.", append: true, replace: false, channel: "local" },
        ]);
        expect(world.ask.said).toEqual([]);
        await endVoiceConversation(alpha, area);
      });
    } finally {
      sentenceGate.resolve();
      restGate.resolve();
    }
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "Mute turns the microphone off and discards what was said and not yet sent, and unmuting opens it again only where Alpha listens"
  it("over the Cloud relay, Mute within the gap or while the owner is still speaking discards what they said, and speech after Unmute is a turn of its own", async () => {
    const { world, alpha, area, sessionId, state, heard } = await startCloudTalk();
    const dropped = "Make a checklist called shoot day checklist.";
    const asked = "What is on my calendar tomorrow?";
    const expectDroppedAndUnmute = async () => {
      await later(alpha, CLOUD_TURN_GAP_MS + 1000);
      expect([(await state()).sent, world.ask.said]).toEqual([0, []]);
      await press("Unmute microphone");
      await drawnUntil(alpha, area, Voice.Machine, (s) => !s.muted && s.mic === "On");
    };
    await heard(dropped);
    await later(alpha, 100);
    await press("Mute microphone");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.muted && s.mic === "Off" && !s.heard);
    await expectDroppedAndUnmute();

    await drawn(() => world.voice.emitCloud?.({ type: "speech-start", sessionId }));
    await later(alpha, 300);
    await press("Mute microphone");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.muted && !s.heard);
    await drawn(() => world.voice.emitCloud?.({ type: "speech-end", sessionId, text: dropped }));
    await expectDroppedAndUnmute();
    await heard(asked);
    await later(alpha, CLOUD_TURN_GAP_MS);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.turn === 2 && s.phase === "Listening");
    expect(world.ask.said).toEqual([asked]);
    await endVoiceConversation(alpha, area);
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "Talk keeps what it sends in the selected Ask Alpha conversation"
  it("routes needsResidentAgent accurately, passes settleUnified history to resident-agent follow-ups via metadata.recentVoiceTurns, and interleaves unified turns chronologically on reload", async () => {
    const conversational = [
      "How do musical notes work in a scale?",
      "Tell me about major historical events of Rome.",
      "How do you calculate cylinder volume with radius three?",
      "Explain how a lithium battery works.",
      "Let us call it a day and relax.",
      "Read me a short poem about winter.",
      "What is the volume of a sphere?",
      "What are the notes of a C major chord?",
      "Show me the history of Rome.",
      "Find out why the sky is blue.",
      "What is the current theory of dark matter?",
      "Explain open source licensing.",
      "What are the settings of Pride and Prejudice?",
    ];
    for (const phrase of conversational) expect(needsResidentAgent(phrase), phrase).toBe(false);

    const residentNeeded = [
      "What is the weather today?",
      "Give me today's breaking news.",
      "Turn up the volume.",
      "Check my battery level.",
      "Take a note about buying milk.",
      "Text Sarah that I am running late.",
      "Call Mom right now.",
      "Open my calendar.",
      "Remind me at five.",
      "What is on my screen?",
      "Save that for later.",
      "Head to photos.",
      "Jump to calendar.",
      "Navigate to settings.",
      "What is the price of bitcoin?",
      "Who am I?",
      "What's my balance?",
      "Open browsing history.",
      "Open display settings.",
    ];
    for (const phrase of residentNeeded) expect(needsResidentAgent(phrase), phrase).toBe(true);

    const { world, alpha, area } = await openPhoneTalk(false);
    const seenMetadata: unknown[] = [];
    world.ask.metadata = seenMetadata;
    await raiseSheet(alpha);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    await withUnifiedPageFetch((_url, body) => {
      const turnId = typeof body.turnId === "string" ? body.turnId : "turn-u1";
      const lines = [
        JSON.stringify({ t: "llm_delta", turnId, delta: "Blue light scatters more strongly across air molecules." }),
        JSON.stringify({ t: "done", turnId, transcript: "Why is the sky blue?", text: "Blue light scatters more strongly across air molecules.", audioChunks: 0 }),
      ];
      return new Response(`${lines.join("\n")}\n`, { status: 200, headers: { "content-type": "application/x-ndjson" } });
    }, async () => {
      await drawn(() => speakUtterance(world, "Why is the sky blue?"));
      await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 1 && s.turn === 2);
      expect(world.ask.said).toEqual([]);

      world.ask.nextReplyChunks = ["Saved to your notes."];
      await drawn(() => speakUtterance(world, "Save that to a note"));
      await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2 && s.turn === 3);
      expect(world.ask.said).toEqual(["Save that to a note"]);

      const lastMeta = seenMetadata.at(-1) as { readonly recentVoiceTurns?: ReadonlyArray<{ readonly role: string; readonly content: string }> } | undefined;
      expect(lastMeta?.recentVoiceTurns).toEqual([
        { role: "user", content: "Why is the sky blue?" },
        { role: "assistant", content: "Blue light scatters more strongly across air molecules." },
      ]);

      const board = await area.runPromise(Effect.map(Talk, (t) => t.board));
      const storedRecord = board.known(1);
      expect(storedRecord).toBeDefined();
      if (storedRecord !== undefined) {
        board.recordUnifiedTurn(storedRecord.record.id, [
          { id: "u-anchor-user", mine: true, text: "Anchored voice question" },
          { id: "u-anchor-reply", mine: false, text: "Anchored voice answer" },
        ], "srv-before");
        board.takeHistory(
          999,
          1,
          [
            { id: "srv-before", mine: true, text: "Earlier server message" },
            { id: "srv-after", mine: false, text: "Later server reply" },
          ],
          new Set(),
          {},
          [],
        );
        const orderedIds = board.page(999).map((line) => line.id);
        expect(orderedIds.indexOf("srv-before")).toBeLessThan(orderedIds.indexOf("u-anchor-user"));
        expect(orderedIds.indexOf("u-anchor-reply")).toBeLessThan(orderedIds.indexOf("srv-after"));
      }
      await endVoiceConversation(alpha, area);
    });
  });

  // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
  it("recovers cleanly on sendTurn in dead silence (utteranceEmpty), omits a separate Send button during Transcribing, and handles Enter/Escape shortcuts", async () => {
    const { world, alpha, area } = await openPhoneTalk(false);
    await raiseSheet(alpha);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");

    expect(button("Send voice message")).toBeUndefined();
    await pressTalkKey("Enter");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && !s.heard && s.sent === 0);
    expect(world.ask.said).toEqual([]);

    const stopGate = Promise.withResolvers<void>();
    world.voice.liveCaptureStopGate = () => stopGate.promise;
    await drawn(() => {
      world.voice.emitLocal?.("liveCaptureFrames", {
        captureId: world.voice.activeMicSession,
        peak: 0.45,
        vad: [{ type: "speech-start" }],
      });
      world.voice.hearSoFar?.("Commit with Enter key");
    });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.heard);

    await pressTalkKey("Enter");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Transcribing");
    expect(button("Send voice message")).toBeUndefined();
    expect(button("Stop voice conversation")?.disabled).toBe(false);

    await drawn(() => world.voice.hearFinal?.("Commit with Enter key"));
    world.voice.liveCaptureStopGate = undefined;
    stopGate.resolve();
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 1);
    expect(world.ask.said).toEqual(["Commit with Enter key"]);

    await pressTalkKey("Escape");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "Mute turns the microphone off and discards what was said and not yet sent, and unmuting opens it again only where Alpha listens"
  it("lets the owner shut the microphone the phone's recognizer keeps open while Alpha speaks, without ending Talk or the reply", async () => {
    const { world, alpha, area } = await openPhoneTalk(true);
    world.ask.acknowledgment = "Checking.";
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = ["Nothing is on your calendar today."];
    speakUtterance(world, "What is on my calendar?");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && !s.network && s.mic === "On");
    expect(button("Mute microphone")?.getAttribute("aria-pressed")).toBe("false");

    await press("Mute microphone");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.muted && s.mic !== "On" && s.mic !== "Opening");
    const state = await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
    expect([state.phase, button("Unmute microphone")?.getAttribute("aria-pressed")]).toEqual(["Speaking", "true"]);
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
  });

  const openPhoneTalk = async (talking: boolean, world = { ...scene(), phone: true, signedIn: false }, ...mounts: Mount[]) => {
    const { alpha, area } = await onComposer(world, ...mounts);
    await drawnUntil(alpha, area, Conversation, (s) => s.ready && s.observing);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
    if (talking) {
      await press("Talk");
      await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    }
    return { world, alpha, area };
  };

  // spec/app/assistant/context.md, "A spoken turn carries what a typed turn sent at that moment would, the view claim included"
  it("a spoken turn tells the agent the same screen a typed turn sent at that moment does, location and view claim included", async () => {
    const { world, alpha, area } = await openPhoneTalk(false, { ...scene(), phone: true, signedIn: false }, ...only("home", "home/cards"));
    world.ask.metadata = [];

    await fill("Message Alpha", "Describe my screen and current location");
    await press("Send");
    await drawnUntil(alpha, area, Conversation, (s) => s.turn.send.id === 1 && s.turn.reply === "Complete");
    await drawnUntil(alpha, area, Locator, (s) => s.gpsAt >= 0);
    await fill("Message Alpha", "And now?");
    await press("Send");
    await drawnUntil(alpha, area, Conversation, (s) => s.turn.send.id === 2 && s.turn.reply === "Complete");
    const typed = world.ask.metadata.at(-1);
    expect(typed).toMatchObject({ observation: { view: "home", sensitive: false, location: { latitude: 43.73, longitude: 7.42 } }, viewDelivery: "completed-action" });
    const typedScreen = readTurnContext({ content: { metadata: typed } }).screen;
    if (typeof typed !== "object" || typed === null || typedScreen === undefined) throw new Error("Expected the mounted Home screen");

    // spec/app/assistant/dock.md, "Sending from the bar opens the sheet, where the reply shows"
    await drawnUntil(alpha, area, Shell.Machine, (s) => s.assistant === "Sheet");
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    await drawn(() => vi.waitFor(() => expect([...world.platform.listening].some(({ topic }) => topic === "voice")).toBe(true)));
    const seenInterim = () => document.querySelector("[data-alpha-voice-interim]")?.textContent;
    const capture = world.voice.activeMicSession;
    const say = (sessionId: string | undefined, phase: string, extra = {}) => publish(world.platform, "voice", {
      type: "agent_event", stream: "voice-transcript",
      payload: { type: "voice-transcript", sessionId, turnId: "spoken-now", phase, ...extra },
    });
    const previousPosts = world.ask.said.length;
    await drawn(() => {
      say(capture, "speech-start");
      say(capture, "partial", { seq: 1, text: "[Music]" });
    });
    // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply": a sound tag is never shown as the owner's words.
    expect(seenInterim()).toBeUndefined();
    await drawn(() => {
      say(capture, "partial", { seq: 1, text: "And then" });
      say(capture, "partial", { seq: 1, text: "Duplicate partial" });
      say("an-earlier-capture", "partial", { seq: 2, text: "Outside the capture" });
    });
    await drawn(() => vi.waitFor(() => expect(seenInterim()).toBe("And then")));
    expect(world.ask.said).toHaveLength(previousPosts);
    speakUtterance(world, "And now?");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.phase === "Listening");
    expect(seenInterim()).toBeUndefined();
    expect([world.ask.said.at(-1), world.ask.metadata.length, world.ask.metadata.at(-1)]).toEqual([
      "And now?", 3, { ...typed, screen: { ...typedScreen, controls: typedScreen.controls.map((control) => ({ ...control, disabled: true })) } },
    ]);
    // spec/app/voice/index.md, "Talk keeps what it sends in the selected Ask Alpha conversation"
    expect(world.ask.opened).toBe(1);
    expect(world.ask.kept.get("c1")?.messages.slice(-2).map(({ role, text }) => ({ role, text }))).toEqual([
      { role: "user", text: "And now?" },
      { role: "assistant", text: "You said: And now?" },
    ]);

    // spec/app/voice/index.md, "An active voice conversation may ask the shell to open Home or any admitted screen"
    const shellState = () => alpha.runtime.runSync(Shell.Machine.use((machine) => machine.get()));
    const client = (typed as { viewClientId: string }).viewClientId;
    const binding = (viewId: string) => ({ requestId: `request-${viewId}`, clientId: client, viewId, viewType: "gui", installationId: "alpha" });
    world.ask.nextReplyChunks = ["Opening Calendar."];
    world.ask.nextActions = preparedFor("calendar");
    speakUtterance(world, "Open my calendar");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 2 && s.phase === "Listening" && s.mic === "On");
    expect(shellState().trail).toEqual(["Calendar"]);
    expect(world.notes.views).toEqual([
      { path: "claim", body: binding("calendar") },
      { path: "result", body: { ...binding("calendar"), claimId: "claim-1", success: true, result: { switched: true } } },
    ]);

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    const gate = Promise.withResolvers<void>();
    world.notes.viewClaimGate = gate.promise;
    try {
      await drawnUntil(alpha, area, Conversation, (s) => s.observing && s.context.showing.tag === "App" && s.context.showing.view === "Calendar");
      world.ask.nextReplyChunks = ["Opening Notes."];
      world.ask.nextActions = preparedFor("notes");
      speakUtterance(world, "Could you open Notes?");
      await drawn(() => vi.waitFor(() => expect(world.notes.views.at(-1)).toEqual({ path: "claim", body: binding("notes") }), { timeout: 10_000 }));
      await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((machine) => machine.send({ type: "openView", view: "Notes" }))));
    } finally {
      gate.resolve();
    }
    await drawn(() => vi.waitFor(() => expect(world.notes.views.at(-1)).toEqual({
      path: "result", body: { ...binding("notes"), claimId: "claim-3", success: false, result: { switched: false } },
    }), { timeout: 10_000 }));
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 3 && s.phase === "Listening" && s.mic === "On" && s.claim === 0 && s.followed === placeOf("Calendar"));
    expect(shellState()).toMatchObject({ trail: ["Calendar", "Notes"], assistant: "Sheet" });
  });

  async function sendScreenTurn(
    alpha: Awaited<ReturnType<typeof onComposer>>["alpha"],
    area: Awaited<ReturnType<typeof onComposer>>["area"],
    prompt: string,
    id: 1 | 2,
  ) {
    await drawnUntil(alpha, area, Composer, (state) => state.binding.owner > 0 && state.slot === "Open" && state.away === "Free");
    const field = () => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message Alpha"]');
    await expect.poll(() => field()?.disabled).toBe(false);
    await fill("Message Alpha", prompt);
    await expect.poll(() => [field()?.value, button("Send")?.disabled]).toEqual([prompt, false]);
    await press("Send");
    await drawnUntil(alpha, area, Conversation, (state) => state.turn.send.id === id && state.turn.reply === "Complete");
  }

  it('answers typed and spoken screen reads locally when the peer cannot take the current screen (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.noOptionalFields = true;
    // spec/app/assistant/context.md, "The day and the location go only to a peer that takes them, and a sensitive screen sends no optional field"
    world.maps.here = undefined;
    world.platform.network.failing = true;
    const network = Promise.withResolvers<void>();
    world.maps.networkAnswer = network.promise;
    const { alpha, area } = await onComposer(world);
    await drawnUntil(alpha, area, Conversation, (state) => state.ready && state.support.status === "Loaded" && !state.observing);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    const earlier = "Summarize the reminder list we discussed";
    const oldReply = "The Reminders sort menu has Sort by Title.";
    const unavailable = "I couldn’t see the active app screen. Reopen Ask Alpha and try again.";
    const answers = () => [...document.querySelectorAll("[role='log'] article")]
      .filter((message) => message.textContent?.includes(unavailable)).length;

    world.ask.nextReplyChunks = [oldReply];
    await sendScreenTurn(alpha, area, earlier, 1);
    network.resolve();
    expect(world.ask.kept.get("c1")?.messages.at(-1)?.text).toBe(oldReply);

    await sendScreenTurn(alpha, area, "Describe the screen", 2);
    await drawn(() => vi.waitFor(() => expect(answers()).toBe(1)));

    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, listening);
    speakUtterance(world, "What do you see?");
    await drawn(() => vi.waitFor(() => expect(answers()).toBe(2)));
    await drawnUntil(alpha, area, Voice.Machine, listening);
    expect(world.ask.said).toEqual([earlier]);
    expect(world.ask.kept.get("c1")?.messages.at(-1)?.text).toBe(oldReply);
  });

  it('answers typed and spoken screen reads from the current Calendar editor without sending or reading its draft value (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.calendar.granted = true;
    const { alpha, area } = await onComposer(world, { at: "view:Calendar", load: () => import("../src/calendar/index.tsx") });
    const earlier = "Summarize our reminders";
    const oldReply = "The Reminders sort menu has Sort by Title.";
    const draft = "Unsent private Calendar title";
    await drawnUntil(alpha, area, Conversation, (state) => state.ready && state.observing);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    world.ask.nextReplyChunks = [oldReply];
    await sendScreenTurn(alpha, area, earlier, 1);
    await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((machine) => machine.send({ type: "openView", view: "Calendar" }))));
    await drawnUntil(alpha, area, Conversation, (state) => state.observing && state.context.showing.tag === "App" && state.context.showing.view === "Calendar");
    await drawn(() => vi.waitFor(() => expect(button("New event")).toBeDefined()));
    await press("New event");
    await drawn(() => vi.waitFor(() => expect(document.querySelector('[data-alpha-subview="calendar-form"] input[aria-label="Title"]')).not.toBeNull()));
    await fill("Title", draft);

    const answers = () => [...document.querySelectorAll("[role='log'] article")]
      .map((message) => message.textContent ?? "").filter((message) => message.includes("Title (field)") && message.includes("Start time (field)"));
    await sendScreenTurn(alpha, area, "What do you see on screen?", 2);
    await drawn(() => vi.waitFor(() => expect(answers()).toHaveLength(1)));

    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, listening);
    for (const question of ["What controls are visible right now?", "Which fields are visible?", "Which panel is open and which fields are on it?"]) {
      const before = answers().length;
      const from = world.voice.spoken.length;
      speakUtterance(world, question);
      await drawn(() => vi.waitFor(() => expect(answers()).toHaveLength(before + 1)));
      await drawnUntil(alpha, area, Voice.Machine, listening);
      const reply = world.voice.spoken.slice(from).map(({ text }) => text).join(" ");
      expect(reply).toContain("Calendar");
      expect(reply).toContain("Title (field)");
    }
    const spoken = world.voice.spoken.map(({ text }) => text).join(" ");
    expect([...answers(), spoken].join(" ")).not.toMatch(/Unsent private Calendar title|Sort by Title/u);
    expect(world.ask.said).toEqual([earlier]);
    expect(world.ask.kept.get("c1")?.messages.at(-1)?.text).toBe(oldReply);

    const preparing = Promise.withResolvers<void>();
    const prepared = Promise.withResolvers<void>();
    const played = world.voice.played.length;
    world.voice.synthesisGate = () => {
      preparing.resolve();
      return prepared.promise;
    };
    try {
      speakUtterance(world, "Describe my screen");
      await drawn(() => preparing.promise);
      await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((machine) => machine.send({ type: "goHome" }))));
      await drawnUntil(alpha, area, Conversation, (state) => state.context.showing.tag === "Home");
    } finally {
      world.voice.synthesisGate = undefined;
      prepared.resolve();
    }
    await drawnUntil(alpha, area, Voice.Machine, listening);
    expect(world.voice.played).toHaveLength(played);
  });

  it('keeps an exact typed field or spoken button in a crowded Notes checklist after the owner names it (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.ask.metadata = [];
    const items = Array.from({ length: 60 }, (_, index) => ({ t: `Synthetic checklist item ${index + 1}`, done: false }));
    world.notes.notes = [note("crowded-checklist", "Crowded checklist", "", world.now, { kind: "list", data: { items } })];
    const value = "Revised synthetic item with a second clause";
    const field = "Item (60)";
    const toggle = "Check item 59";
    const review = textReview(world.notes.owner, "crowded-fill", { type: "screen_fill", label: field, value });
    world.telephony.textReview = review;
    const { alpha, area } = await onComposer(world, { at: "view:Notes", load: () => import("../src/notes/index.tsx") });
    await drawnUntil(alpha, area, Conversation, (state) => state.ready && state.observing);
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((machine) => machine.send({ type: "openView", view: "Notes" }))));
    await drawnUntil(alpha, area, Conversation, (state) => state.observing && state.context.showing.tag === "App" && state.context.showing.view === "Notes");
    await drawn(() => vi.waitFor(() => expect(button("Open Crowded checklist")).toBeDefined()));
    await press("Open Crowded checklist");
    const row = (index: number) => document.querySelectorAll<HTMLInputElement>('input[aria-label="Item"]').item(index);
    await drawn(() => vi.waitFor(() => expect(row(59)?.value).toBe(items[59]?.t)));
    await drawn(() => alpha.runtime.runPromise(Shell.Machine.use((machine) => machine.send({ type: "raise", detent: "Sheet" }))));
    await drawnUntil(alpha, area, Shell.Machine, (state) => state.assistant === "Sheet");
    const sent = () => readTurnContext({ content: { metadata: world.ask.metadata?.at(-1) } }).screen;
    const type = async (words: string, ticket: number) => {
      await drawnUntil(alpha, area, Composer, (state) => state.slot === "Open" && state.away === "Free");
      await submitTyped(alpha, area, words);
      await drawnUntil(alpha, area, Conversation, (state) => state.turn.send.id === ticket && state.turn.reply === "Complete");
    };
    await type("Summarize these checklist controls", 1);
    const ordinary = sent();
    expect(ordinary?.truncated).toBe(true);
    expect(ordinary?.controls.map(({ label }) => label)).not.toContain(field);
    expect(ordinary?.controls.map(({ label }) => label)).not.toContain(toggle);

    world.ask.nextReplyChunks = ["Review the checklist edit on your phone."];
    world.ask.nextActions = () => {
      review.proposal.payload.requestMessageId = lastOwnerTurn(world).messageId;
      return [reviewProposal("crowded-fill")];
    };
    await type(`Fill ${field} with ${value}`, 2);
    expect(sent()?.controls.filter(({ label }) => label === field)).toEqual([expect.objectContaining({ role: "field", label: field })]);
    expect(JSON.stringify(sent())).not.toContain(value);
    expect(row(59)?.value).toBe(items[59]?.t);
    await drawn(() => vi.waitFor(() => expect(button("Approve")).toBeDefined()));
    await press("Approve");
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "crowded-fill" })]);
    expect(row(59)?.value).toBe(value);
    expect(row(58)?.value).toBe(items[58]?.t);
    const checkItem = (label: string) => document.querySelector<HTMLButtonElement>(`button[data-screen-label="${label}"]`);
    await expect.poll(async () => {
      await later(alpha, 150);
      return [JSON.stringify(world.notes.notes[0]?.format?.data).includes(value), checkItem(toggle)?.disabled];
    }).toEqual([true, false]);

    world.ask.nextReplyChunks = ["Review the checklist change on your phone."];
    world.ask.nextActions = () => {
      alsoPending(review, "crowded-toggle", { type: "screen_press", label: toggle }, lastOwnerTurn(world).messageId);
      return [reviewProposal("crowded-toggle")];
    };
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, listening);
    await drawn(() => vi.waitFor(() => expect(checkItem(toggle)?.disabled).toBe(false)));
    const beforeSpeech = world.ask.said.length;
    await drawn(() => speakUtterance(world, `Press ${toggle}`));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && state.reviewPending && listening(state));
    expect(world.ask.said.slice(beforeSpeech)).toEqual([`Press ${toggle}`]);
    expect(sent()?.controls.filter(({ label }) => label === toggle)).toEqual([expect.objectContaining({ role: "toggle", label: toggle })]);
    expect(JSON.stringify(sent())).not.toContain(value);
    const mountedToggle = checkItem(toggle);
    expect(mountedToggle?.getAttribute("aria-checked")).toBe("false");
    await drawn(() => vi.waitFor(() => expect(button("Approve")).toBeDefined()));
    await press("Approve");
    await deviceReceipts(alpha, review).toEqual([
      expect.objectContaining({ outcome: "applied", operationId: "crowded-fill" }),
      expect.objectContaining({ outcome: "applied", operationId: "crowded-toggle" }),
    ]);
    expect(mountedToggle?.isConnected).toBe(true);
    await drawn(() => vi.waitFor(() => expect(mountedToggle?.getAttribute("aria-checked")).toBe("true")));
    expect(row(59)?.value).toBe(value);
  });

  async function openMessagesTalk(world: ReturnType<typeof scene>, extraMounts: readonly Mount[] = []) {
    world.ask.metadata = [];
    const { alpha, area } = await onComposer(world, { at: "view:Messages", load: () => import("../src/messages/index.tsx") }, ...extraMounts);
    await drawnUntil(alpha, area, Conversation, (state) => state.ready && state.observing);
    await drawnUntil(alpha, alpha.runtime, Preferences, (state) => state.document.read.status === "Loaded" && !state.askFirst);
    await expect.poll(() => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message Alpha"]')?.disabled).toBe(false);
    await fill("Message Alpha", "Start this chat");
    await expect.poll(() => button("Send")?.disabled).toBe(false);
    await press("Send");
    await drawnUntil(alpha, area, Conversation, (state) => state.turn.reply === "Complete");
    await drawnUntil(alpha, area, Chats, (state) => state.chosen > 0 && state.page.status === "Loaded");
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (machine) => machine.send({ type: "openView", view: "Messages" }))));
    await drawnUntil(alpha, alpha.runtime, Messages, (state) => state.front && state.sms.grant === "Granted" && state.list.status === "Loaded");
    await drawnUntil(alpha, alpha.runtime, Phone, (state) => state.telecom === "NoCall");
    expect(await alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (machine) => machine.get()))).toMatchObject({ trail: ["Messages"], assistant: "Sheet" });
    await drawnUntil(alpha, area, Conversation, (state) => state.context.showing.tag === "App" && state.context.showing.view === "Messages");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.mic === "On");
    return { alpha, area };
  }

  /** Talk listening over a Messages chat with SIM 1 chosen, and the agent's text proposal from `sim` waiting to be named. */
  async function talkOnMessages(sim = 1, extra: { readonly extraCapabilities?: readonly string[]; readonly mounts?: readonly Mount[] } = {}) {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const operation = { type: "sms_send", recipients: ["+14155550100"], body: "Meet upstairs.\nBring the keys.", subscriptionId: sim } as const;
    const review = textReview(world.notes.owner, "spoken-reviewed-sms", operation);
    review.extraCapabilities.push(...(extra.extraCapabilities ?? []));
    world.telephony.textReview = review;
    const { alpha, area } = await openMessagesTalk(world, extra.mounts);
    const room = [...world.ask.kept.values()].find((one) => one.messages.some((line) => line.text === "Start this chat"));
    if (room === undefined) throw new Error("The visible chat was not saved");
    return { world, operation, review, alpha, area, room };
  }

  function watchReviewPending(area: Awaited<ReturnType<typeof onComposer>>["area"]) {
    const observedReviewPending: boolean[] = [];
    const watch = area.runFork(
      Stream.runForEach(
        Stream.unwrap(Effect.map(Voice.Machine, (machine) => machine.changes)),
        (state) => Effect.sync(() => { observedReviewPending.push(state.reviewPending); }),
      ),
    );
    return { observedReviewPending, stopWatch: () => area.runPromise(Fiber.interrupt(watch)) };
  }

  const kept = (proposalId: string) => ({ action: "PROPOSE_DEVICE_ACTION", data: { proposalId, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } });

  const proposeText = (review: ReturnType<typeof textReview>) => () => [kept(review.proposal.id)];

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
  it.each([
    { utterance: "Could you let +1 415 555 0100 know to meet upstairs and bring the keys?", sim: 1, shown: true },
    { utterance: "Text +14155550100 saying Meet upstairs. Bring the keys.", sim: 2, shown: false },
  ])("takes a text review from what the agent proposed, never from my words, and says nothing of its own when it cannot show one: $utterance", async ({ utterance, sim, shown }) => {
    const { world, operation, review, alpha, area } = await talkOnMessages(sim, {
      extraCapabilities: ["files.browser.v1", "files.shown-target.v1", "browser.open-direct.v1"],
    });
    const declared: string[][] = [];
    const { observedReviewPending, stopWatch } = watchReviewPending(area);
    world.ask.nextReplyChunks = ["Review the text on your phone."];
    world.ask.nextActions = (_, capabilities) => {
      declared.push([...capabilities]);
      return capabilities.includes("sms.send.v1") ? proposeText(review)() : [];
    };
    const from = world.voice.spoken.length;
    try {
      await drawn(() => speakUtterance(world, utterance));
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && state.reviewPending === shown && state.phase === "Listening" && state.mic === "On");
    } finally {
      await stopWatch();
    }
    expect(declared.at(-1)).toContain("sms.send.v1");
    expect(world.ask.said.at(-1)).toBe(utterance);
    expect(button("Send this text") !== undefined).toBe(shown);
    if (shown) expect(document.body.textContent).toContain(operation.body);
    else expect(observedReviewPending).not.toContain(true);
    expect(world.voice.spoken.slice(from).map((one) => one.text)).toEqual([]);
    expect([review.decisions, review.claims, world.telephony.sent]).toEqual([[], [], []]);
  });

  async function openMessagesFilterTalk(setup?: (review: ReturnType<typeof textReview>) => void) {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const filter = { type: "files_filter", kind: "pdf", folder: "Download" } as const;
    const review = textReview(world.notes.owner, "messages-filter", filter);
    review.extraCapabilities.push("sms.send.v1");
    setup?.(review);
    world.telephony.textReview = review;
    const { alpha, area } = await openMessagesTalk(world, [{ at: "view:Files", load: () => import("../src/files/index.tsx") }]);
    return { world, review, alpha, area };
  }

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
  it("from Talk over Messages with a chosen SIM, speaks a direct Files result while keeping sms.send.v1 declared", async () => {
    const { world, review, alpha, area } = await openMessagesFilterTalk();

    const declared: string[][] = [];
    review.proposal.payload.requestMessageId = `m${world.ask.said.length + 1}u`;
    world.ask.nextReplyChunks = ["There is a Files request."];
    world.ask.nextActions = (_, capabilities) => {
      declared.push([...capabilities]);
      return [{ action: "PROPOSE_DEVICE_ACTION", data: {
        proposalId: "messages-filter", state: "pending", executed: false, awaitingDeviceExecution: true, directRequest: true, approvalRequired: false,
      } }];
    };
    const from = world.voice.spoken.length;
    await drawn(() => speakUtterance(world, "Show PDFs in Download"));
    await drawn(() => vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "messages-filter" })]), { timeout: 10_000 }));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && state.phase === "Listening" && state.mic === "On" && !state.reviewPending);
    expect(declared.at(-1)).toEqual(expect.arrayContaining(["sms.send.v1", "files.browser.v1", "files.shown-target.v1"]));
    expect(alpha.runtime.runSync(Shell.Machine.use((machine) => machine.get()))).toMatchObject({ trail: ["Messages", "Files"], assistant: "Sheet" });
    expect(world.voice.spoken.slice(from).some((said) => said.text.includes("Showing 1 item in Files"))).toBe(true);
  });

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
  it("from Talk over Messages with direct Files enabled, still shows non-Files review cards while omitting Files review cards", async () => {
    const { world, review, alpha, area } = await talkOnMessages(1, {
      extraCapabilities: ["sms.compose.v1", "sms.compose.v2", "files.browser.v1", "files.shown-target.v1"],
    });
    alsoPending(review, "kept-compose", { type: "sms_compose", query: "Maya", body: "Running late" });
    alsoPending(review, "kept-folder", { type: "files_folder_create", parent: "Download", name: "Review folder" });
    const declared: string[][] = [];
    world.ask.nextReplyChunks = ["Review this text on your phone."];
    world.ask.nextActions = (_, capabilities) => {
      declared.push([...capabilities]);
      return [kept("kept-compose"), kept("kept-folder")];
    };
    await drawn(() => speakUtterance(world, "Text Maya I am running late and make a folder."));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && state.reviewPending && state.phase === "Listening" && state.mic === "On");
    expect(declared.at(-1)).toEqual(expect.arrayContaining(["sms.send.v1", "sms.compose.v1", "sms.compose.v2", "files.browser.v1"]));
    expect(document.body.textContent).toContain("Review this text on your phone");
    expect(document.body.textContent).not.toContain("Create a folder");
  });

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
  it("from Talk over Messages, hushes an agent-flagged direct sms_send that never ran instead of speaking its claim", async () => {
    const { world, review, alpha, area } = await talkOnMessages(1, {
      extraCapabilities: ["files.browser.v1", "files.shown-target.v1", "browser.open-direct.v1"],
    });
    const { observedReviewPending, stopWatch } = watchReviewPending(area);
    review.proposal.payload.requestMessageId = `m${world.ask.said.length + 1}u`;
    world.ask.nextReplyChunks = ["Sending it now."];
    world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: {
      proposalId: review.proposal.id, state: "pending", executed: false, awaitingDeviceExecution: true, directRequest: true, approvalRequired: false,
    } }];
    const from = world.voice.spoken.length;
    try {
      await drawn(() => speakUtterance(world, "Text +14155550100 saying Meet upstairs."));
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && !state.reviewPending && state.phase === "Listening" && state.mic === "On");
    } finally {
      await stopWatch();
    }
    expect(button("Send this text")).toBeUndefined();
    expect(observedReviewPending).not.toContain(true);
    expect(world.voice.spoken.slice(from).map((one) => one.text)).toEqual([]);
    expect([review.decisions, review.claims, review.confirmations, review.receipts, world.telephony.sent]).toEqual([[], [], [], [], []]);

    world.ask.nextReplyChunks = ["They usually meet upstairs."];
    world.ask.nextActions = () => [];
    await drawn(() => speakUtterance(world, "Where do they usually meet?"));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 2 && state.phase === "Listening" && state.mic === "On" && !state.reviewPending);
    expect(world.voice.spoken.slice(from).map((one) => one.text)).toEqual(["They usually meet upstairs."]);
  });

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
  it("from Talk over Messages with a chosen SIM, speaks a direct Files result even when the reply also proposes an unshowable SMS review", async () => {
    const { world, review, alpha, area } = await openMessagesFilterTalk((r) => {
      alsoPending(r, "unshowable-sms", { type: "sms_send", recipients: ["+14155550100"], body: "Meet upstairs.", subscriptionId: 2 });
    });

    review.proposal.payload.requestMessageId = `m${world.ask.said.length + 1}u`;
    world.ask.nextReplyChunks = ["There is a Files request and a text."];
    world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: {
      proposalId: "messages-filter", state: "pending", executed: false, awaitingDeviceExecution: true, directRequest: true, approvalRequired: false,
    } }, kept("unshowable-sms")];
    const from = world.voice.spoken.length;
    await drawn(() => speakUtterance(world, "Show PDFs in Download and text +14155550100."));
    await drawn(() => vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "messages-filter" })]), { timeout: 10_000 }));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && state.phase === "Listening" && state.mic === "On" && !state.reviewPending);
    expect(world.voice.spoken.slice(from).some((said) => said.text.includes("Showing 1 item in Files"))).toBe(true);
    expect(button("Send this text")).toBeUndefined();
    expect(review.decisions).not.toContain("unshowable-sms");
    expect(review.claims).not.toContain("unshowable-sms");
    expect(world.telephony.sent).toEqual([]);
  });

  // spec/app/browser/index.md, "A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open"; spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
  it("from Talk over Messages, includes browser.open-direct.v1 only while Ask before Alpha acts is off", async () => {
    const { world, alpha, area } = await talkOnMessages(1, {
      extraCapabilities: ["files.browser.v1", "files.shown-target.v1", "browser.open-direct.v1"],
    });
    const declared: string[][] = [];
    world.ask.nextReplyChunks = ["Ready."];
    world.ask.nextActions = (_, capabilities) => {
      declared.push([...capabilities]);
      return [];
    };
    await drawn(() => speakUtterance(world, "Check the page."));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && state.phase === "Listening" && state.mic === "On");
    expect(declared[0]).toContain("browser.open-direct.v1");
    expect(declared[0]).toContain("sms.send.v1");

    await drawn(() => alpha.runtime.runPromise(Preferences.use((machine) => machine.send({ type: "setAskFirst", askFirst: true, at: untimed }, From.owner))));
    await drawnUntil(alpha, alpha.runtime, Preferences, (state) => state.askFirst);
    world.ask.nextReplyChunks = ["Ready again."];
    world.ask.nextActions = (_, capabilities) => {
      declared.push([...capabilities]);
      return [];
    };
    await drawn(() => speakUtterance(world, "Check the page again."));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 2 && state.phase === "Listening" && state.mic === "On");
    expect(declared[1]).not.toContain("browser.open-direct.v1");
    expect(declared[1]).toContain("sms.send.v1");
  });

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"; spec/app/contacts/agent.md, "Only the owner approves, only what is shown as it is now, and only when the phone has ruled out an emergency call"
  it.each([
    { answer: "Send this text.", by: "voice", again: true, outcome: "send" },
    { answer: "I think I want to send it.", by: "voice", again: true, outcome: "shown" },
    { answer: "Yep, go ahead and send the message to +1 (415) 555-0100.", by: "voice", again: true, outcome: "shown" },
    { answer: "No, don't send it.", by: "voice", again: false, outcome: "withdrawn" },
    { answer: "Send this text", by: "touch", again: false, outcome: "send" },
    { answer: "Decline", by: "touch", again: false, outcome: "decline" },
  ] as const)("decides the displayed text review only by touch, never by matching what I say: $by $answer", async ({ answer, by, again, outcome }) => {
    const { world, operation, review, alpha, area, room } = await talkOnMessages();
    world.ask.nextReplyChunks = ["Review the text on your phone."];
    world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: {
      proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true,
    } }];
    const text = "Text +14155550100 saying Meet upstairs. Bring the keys.";
    await drawn(() => speakUtterance(world, text));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && state.reviewPending && state.phase === "Listening" && state.mic === "On");
    expect(room.messages.some((line) => line.role === "user" && line.text === text)).toBe(true);
    expect(world.ask.metadata?.at(-1)).toMatchObject({ observation: { selectedObject: { kind: "sms-subscription", id: "1" } } });
    expect(button("Send this text")).toBeDefined();
    expect(document.body.textContent).toContain(operation.body);
    // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open": the recipient by the name Messages gives its number, with the number.
    expect(document.body.textContent).toContain("To: Maya Chen (415) 555-0100");
    expect([review.decisions, review.claims, world.telephony.sent]).toEqual([[], [], []]);

    const propose = () => [{ action: "PROPOSE_DEVICE_ACTION", data: {
      proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true,
    } }];
    const tapSend = () => confirmSentText(review);
    try {
      if (by === "voice") {
        // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open": the agent reads the words; when its reply names the same pending text again, that review is drawn again with its Send.
        world.ask.nextReplyChunks = ["Tap Send when you are ready."];
        world.ask.nextActions = again ? propose : () => [];
        await drawn(() => speakUtterance(world, answer));
        await drawnUntil(alpha, area, Voice.Machine, (state) =>
          state.sent === 2 && state.reviewPending === again && state.phase === "Listening" && state.mic === "On");
        expect([review.decisions, review.rejections, review.claims, review.confirmations, world.telephony.sent]).toEqual([[], [], [], [], []]);
        expect(button("Send this text") !== undefined).toBe(again);
        if (outcome === "send") {
          await tapSend();
          await drawnUntil(alpha, area, Voice.Machine, (state) =>
            state.sent === 2 && !state.reviewPending && state.phase === "Listening" && state.mic === "On");
        }
      } else {
        if (outcome === "send") await tapSend();
        else {
          await press(answer);
          await vi.waitFor(() => expect(review.proposal.state).toBe("rejected"));
        }
        await drawnUntil(alpha, area, Voice.Machine, (state) =>
          state.sent === 1 && !state.reviewPending && state.phase === "Listening" && state.mic === "On");
      }
    } finally {
      for (const confirmation of review.confirmations) confirmation.confirm();
    }
    expect(world.ask.said).toEqual(by === "voice" ? ["Start this chat", text, answer] : ["Start this chat", text]);
    expect(button("Send this text") !== undefined).toBe(outcome === "shown");
    expect([review.decisions, review.rejections, review.claims, world.telephony.sent]).toEqual(outcome === "send" ? [
      [review.proposal.id], [], [review.proposal.id], [{ operationId: review.proposal.id, recipients: [...operation.recipients], body: operation.body }],
    ] : outcome === "decline" ? [[], [review.proposal.id], [], []] : [[], [], [], []]);
    // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open": the decision shows as v119's result chip under the review, and is never spoken.
    await drawn(() => vi.waitFor(() => expect(document.querySelector("[data-alpha-device-receipt]")?.textContent)
      .toBe(outcome === "send" ? "Android accepted the text request." : outcome === "decline" ? "Declined" : undefined)));
  });

  async function confirmSentText(review: ReturnType<typeof textReview>) {
    await press("Send this text");
    await vi.waitFor(() => expect(review.confirmations).toHaveLength(1), { timeout: 12_000 });
    await drawn(() => review.confirmations[0]?.confirm());
    await vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: review.proposal.id })]));
  }

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"; spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"
  it("with Ask before Alpha acts on, sends nothing for what I say and exactly one text for my tap on Send", async () => {
    const { world, operation, review, alpha, area } = await talkOnMessages();
    await drawn(() => alpha.runtime.runPromise(Preferences.use((machine) => machine.send({ type: "setAskFirst", askFirst: true, at: untimed }, From.owner))));
    await drawnUntil(alpha, alpha.runtime, Preferences, (state) => state.askFirst);
    const propose = () => [kept(review.proposal.id)];
    world.ask.nextReplyChunks = ["Review the text on your phone."];
    world.ask.nextActions = propose;
    await drawn(() => speakUtterance(world, "Text +14155550100 saying Meet upstairs. Bring the keys."));
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && state.reviewPending && state.phase === "Listening" && state.mic === "On");
    for (const [at, answer] of ["Yes.", "Send it.", "Yes, send it now."].entries()) {
      world.ask.nextReplyChunks = ["Tap Send when you are ready."];
      world.ask.nextActions = propose;
      await drawn(() => speakUtterance(world, answer));
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === at + 2 && state.reviewPending && state.phase === "Listening" && state.mic === "On");
      expect([review.decisions, review.rejections, review.claims, review.confirmations, world.telephony.sent]).toEqual([[], [], [], [], []]);
      expect(button("Send this text")).toBeDefined();
    }
    try {
      await confirmSentText(review);
    } finally {
      for (const confirmation of review.confirmations) confirmation.confirm();
    }
    expect(world.telephony.sent).toEqual([{ operationId: review.proposal.id, recipients: [...operation.recipients], body: operation.body }]);
  });

  async function openSpokenBrowserWorld(url: string) {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const review = textReview(world.notes.owner, "spoken-page", { type: "browser_navigate", url });
    world.telephony.textReview = review;
    const { alpha, area } = await onComposer(world, { at: "view:Browser", load: () => import("../src/browser/index.tsx") });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
    return { world, review, alpha, area };
  }

  async function openFilesVoiceSession(world: ReturnType<typeof scene>) {
    const { alpha, area } = await onComposer(world, { at: "view:Files", load: () => import("../src/files/index.tsx") });
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (machine) => machine.send({ type: "openView", view: "Files" }))));
    await drawnUntil(alpha, area, Conversation, (s) => s.ready && s.observing && s.context.showing.tag === "App" && s.context.showing.view === "Files");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
    await drawnUntil(alpha, files.runtime(alpha), Files, (s) => s.access === "Granted" && s.storage.status === "Loaded");
    await startTalkWithAskFirstOff({ alpha, area });
    return { alpha, area };
  }

  // spec/app/browser/index.md, "A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open"
  it("opens from Talk, with no card, a page the spoken request asked for whole, and lowers Ask Alpha over it", async () => {
    const url = "https://www.alphacompute.ai/";
    const { world, review, alpha, area } = await openSpokenBrowserWorld(url);
    await startTalkWithAskFirstOff({ alpha, area });
    world.ask.nextReplyChunks = ["Opening alphacompute.ai."];
    world.ask.nextActions = (_, capabilities) => askedPage(review, `m${world.ask.said.length}u`, capabilities);
    speakUtterance(world, "Visit alphacompute.ai.");
    await drawnUntil(alpha, alpha.runtime, Shell.Machine, (s) => Shell.showing(s, "Browser") && s.assistant === "Bar");
    expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "spoken-page" })]);
    await vi.waitFor(() => expect([...world.browser.tabs.values()].some((tab) => tab.history[tab.at] === url)).toBe(true), { timeout: 10_000 });
    expect(button("Open")).toBeUndefined();
  });

  // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open"
  it.each([false, true])("away from Messages, hushes an unshowable text with a mismatched SIM instead of speaking its claim (askFirst: %s)", async (askFirst) => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    const operation = { type: "sms_send", recipients: ["+14155550100"], body: "Meet upstairs.", subscriptionId: 99 } as const;
    const review = textReview(world.notes.owner, "unshown-text", operation);
    world.telephony.textReview = review;
    const { alpha, area } = await onComposer(world, { at: "view:Browser", load: () => import("../src/browser/index.tsx") });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
    await drawnUntil(alpha, alpha.runtime, Preferences, (s) => s.document.read.status === "Loaded");
    if (askFirst) {
      await drawn(() => alpha.runtime.runPromise(Preferences.use((machine) => machine.send({ type: "setAskFirst", askFirst: true, at: untimed }, From.owner))));
      await drawnUntil(alpha, alpha.runtime, Preferences, (s) => s.askFirst);
    }
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    world.ask.nextReplyChunks = ["I've prepared the text. Tap Send to send it."];
    world.ask.nextActions = () => [kept("unshown-text")];
    const from = world.voice.spoken.length;
    await drawn(() => speakUtterance(world, "Text +1 415 555 0100 to meet upstairs."));
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1 && s.phase === "Listening" && s.mic === "On" && !s.reviewPending);
    await later(alpha, 500);
    expect(world.voice.spoken.slice(from).map((one) => one.text)).toEqual([]);
    expect(button("Send this text")).toBeUndefined();
    expect([review.decisions, review.claims, world.telephony.sent]).toEqual([[], [], []]);
    expect([...world.ask.kept.values()].some((room) => room.messages.some((line) => line.text === "I've prepared the text. Tap Send to send it."))).toBe(true);
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("I've prepared the text. Tap Send to send it.")));

    world.ask.nextReplyChunks = ["It is sunny today."];
    world.ask.nextActions = () => [];
    await drawn(() => speakUtterance(world, "What is the weather?"));
    await drawn(() => vi.waitFor(() => expect(world.voice.spoken.slice(from).map((one) => one.text)).toEqual(["It is sunny today."])));
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 2 && s.phase === "Listening" && s.mic === "On" && !s.reviewPending);

    world.ask.nextReplyChunks = ["Maya lands at six."];
    world.ask.nextActions = () => [kept("not-a-text")];
    await drawn(() => speakUtterance(world, "When does Maya land?"));
    await drawn(() => vi.waitFor(() => expect(world.voice.spoken.slice(from).map((one) => one.text)).toEqual(["It is sunny today.", "Maya lands at six."])));
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 3 && s.phase === "Listening" && s.mic === "On" && !s.reviewPending);

    // spec/app/voice/index.md, "A reply that needs the owner's review in chat keeps voice listening with the microphone open": a listed review of this phone that is not a text, shown as no card, is said in full.
    alsoPending(review, "listed-note", { type: "create_note", title: "Maya's flight", body: "Lands at six." });
    world.ask.nextReplyChunks = ["I've drafted a note about Maya's flight."];
    world.ask.nextActions = () => [kept("listed-note")];
    await drawn(() => speakUtterance(world, "Make a note of Maya's flight."));
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 4 && s.phase === "Listening" && s.mic === "On" && !s.reviewPending);
    await drawn(() => vi.waitFor(() => expect(world.voice.spoken.slice(from).map((one) => one.text)).toEqual(["It is sunny today.", "Maya lands at six.", "I've drafted a note about Maya's flight."])));
    expect([button("Approve"), review.decisions, review.claims]).toEqual([undefined, [], []]);
  });

  async function openAskFirstPageCard(url: string) {
    const { world, review, alpha, area } = await openSpokenBrowserWorld(url);
    await drawnUntil(alpha, alpha.runtime, Preferences, (s) => s.document.read.status === "Loaded");
    await drawn(() => alpha.runtime.runPromise(Preferences.use((machine) => machine.send({ type: "setAskFirst", askFirst: true, at: untimed }, From.owner))));
    await drawnUntil(alpha, alpha.runtime, Preferences, (s) => s.askFirst);
    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
    world.ask.nextReplyChunks = ["Opening alphacompute.ai."];
    world.ask.nextActions = (_, capabilities) => askedPage(review, `m${world.ask.said.length}u`, capabilities);
    speakUtterance(world, "Visit alphacompute.ai.");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.reviewPending);
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    return { world, review, alpha, area };
  }

  // spec/app/assistant/cards.md, "A phone step's result chip stands under the reply that offered it, and a reply that only offered the review gives way to it"; spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"
  it("declines a page's card from its last row: nothing opens, nothing is claimed, and the result chip says Declined", async () => {
    const url = "https://www.alphacompute.ai/";
    const { world, review, alpha } = await openAskFirstPageCard(url);
    const row = decline();
    expect(row).toHaveLength(1);
    expect(row[0]?.parentElement?.textContent).toBe("DeclineOpen");
    expect(document.body.textContent).not.toContain("Keep things as they are.");
    const from = world.voice.spoken.length;
    await drawn(() => row[0]?.click());
    await drawn(() => vi.waitFor(() => expect(review.proposal.state).toBe("rejected")));
    await drawn(() => vi.waitFor(() => expect(document.querySelector("[data-alpha-device-receipt]")?.textContent).toBe("Declined")));
    await later(alpha, 500);
    expect([review.claims, review.receipts]).toEqual([[], []]);
    expect([...world.browser.tabs.values()].some((tab) => tab.history[tab.at] === url)).toBe(false);
    expect(button("Open")).toBeUndefined();
    expect(world.voice.spoken.slice(from)).toEqual([]);
  });

  // spec/app/browser/index.md, "A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open"; spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"
  it("while Ask before Alpha acts is on, keeps a page the spoken request asked for whole on its card in chat until I choose Open", async () => {
    const url = "https://www.alphacompute.ai/";
    const { world, review, alpha } = await openAskFirstPageCard(url);
    await later(alpha, 500);
    expect([review.claims, review.receipts]).toEqual([[], []]);
    expect([...world.browser.tabs.values()].some((tab) => tab.history[tab.at] === url)).toBe(false);

    await press("Open");
    await vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "spoken-page" })]), { timeout: 10_000 });
    await vi.waitFor(() => expect([...world.browser.tabs.values()].some((tab) => tab.history[tab.at] === url)).toBe(true), { timeout: 10_000 });
  });

  async function awaitFilesPageCard(world: ReturnType<typeof scene>, alpha: Awaited<ReturnType<typeof onComposer>>["alpha"], area: Awaited<ReturnType<typeof onComposer>>["area"], phrase: string) {
    speakUtterance(world, phrase);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.reviewPending);
    expect(world.ask.metadata?.at(-1)).toMatchObject({ voiceUi: { agentActionMode: "direct-files-only-v1" } });
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    await later(alpha, 500);
  }

  // spec/app/files/index.md, "An explicit request to open or filter Files may act directly on the same idle Files view"; spec/app/browser/index.md, "A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open"
  it("from Talk over Files, shows the card of a page the agent keeps for my review, and opens it only on Open", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.ask.metadata = [];
    const url = "https://www.alphacompute.ai/";
    const review = textReview(world.notes.owner, "spoken-page", { type: "browser_navigate", url });
    world.telephony.textReview = review;
    const { alpha, area } = await openFilesVoiceSession(world);
    world.ask.nextReplyChunks = ["Here is a page for you to open."];
    world.ask.nextActions = () => askedPage(review, `m${world.ask.said.length}u`, []);
    await awaitFilesPageCard(world, alpha, area, "Find me a page about Alpha.");
    expect([review.claims, review.receipts]).toEqual([[], []]);

    await press("Open");
    await vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "spoken-page" })]), { timeout: 10_000 });
  });

  const decline = () => [...document.querySelectorAll("button")].filter((one) => one.textContent === "Decline");

  // spec/app/files/index.md, "An explicit request to open or filter Files may act directly on the same idle Files view"
  it("from Talk over Files, offers only the page's card: no Files, text or other card the reply kept for review", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.ask.metadata = [];
    const review = textReview(world.notes.owner, "kept-folder", { type: "files_folder_create", parent: "Download", name: "Review folder" });
    alsoPending(review, "kept-text", { type: "sms_compose", query: "Maya", body: "Running late" });
    alsoPending(review, "kept-page", { type: "browser_navigate", url: "https://www.alphacompute.ai/" });
    world.telephony.textReview = review;
    const { alpha, area } = await openFilesVoiceSession(world);
    world.ask.nextReplyChunks = ["Here is what I found for you to look over."];
    world.ask.nextActions = () => [kept("kept-folder"), kept("kept-text"), kept("kept-page")];
    await awaitFilesPageCard(world, alpha, area, "Make a Review folder, text Maya I am running late, and find me a page about Alpha.");
    expect(decline()).toHaveLength(1);
    expect(document.body.textContent).toContain("Open this page?");
    for (const title of ["Create a folder", "Send text", "Draft a text"]) expect(document.body.textContent).not.toContain(title);
    expect([review.decisions, review.claims]).toEqual([[], []]);
  });

  // spec/app/files/index.md, "An explicit request to open or filter Files may act directly on the same idle Files view"
  it("from Talk over Files, still says the Files result when the reply also offers a page's card", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.ask.metadata = [];
    const review = textReview(world.notes.owner, "asked-filter", { type: "files_filter", kind: "pdf", folder: "Download" });
    alsoPending(review, "kept-page", { type: "browser_navigate", url: "https://www.alphacompute.ai/" });
    world.telephony.textReview = review;
    const { alpha, area } = await openFilesVoiceSession(world);
    review.proposal.payload.requestMessageId = `m${world.ask.said.length + 1}u`;
    world.ask.nextReplyChunks = ["There is a Files action for this turn."];
    world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: {
      proposalId: "asked-filter", state: "pending", executed: false, awaitingDeviceExecution: true, directRequest: true, approvalRequired: false,
    } }, kept("kept-page")];
    speakUtterance(world, "only the pdfs in my downloads, and find me a page about Alpha");
    await drawn(() => vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "asked-filter" })]), { timeout: 10_000 }));
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    await drawn(() => vi.waitFor(() => expect(world.voice.spoken.some((said) => said.text.includes("Showing 1 item in Files"))).toBe(true)));
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.reviewPending);
    expect(document.body.textContent).toContain("Review in chat");
    expect(button("Open")).toBeDefined();
    expect(decline()).toHaveLength(1);
  });

  // spec/app/files/index.md, "An explicit request to open or filter Files may act directly on the same idle Files view"
  it("runs the agent's own terminal Files action from compact Talk, and nothing for a turn that proposes none", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.ask.metadata = [];
    world.ask.spokenFiles = [];
    const filter = { type: "files_filter", kind: "pdf", folder: "Download" } as const;
    const review = textReview(world.notes.owner, "other-filter", filter);
    world.telephony.textReview = review;
    const { alpha, area } = await openFilesVoiceSession(world);

    const speak = async (id: string, text: string, sent: number, proposes = true) => {
      review.proposal.id = id;
      review.proposal.state = "pending";
      review.proposal.payload.requestMessageId = `m${world.ask.said.length + 1}u`;
      world.ask.nextReplyChunks = [proposes ? "There is a Files action for this turn." : "It is a quarter past two."];
      world.ask.nextActions = () => proposes ? [{ action: "PROPOSE_DEVICE_ACTION", data: {
        proposalId: id, state: "pending", executed: false, awaitingDeviceExecution: true, directRequest: true, approvalRequired: false,
      } }] : [];
      speakUtterance(world, text);
      await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === sent && s.phase === "Listening" && s.mic === "On");
    };

    await speak("no-files-request", "What time is it?", 1, false);
    expect([review.claims, world.files.calls.includes("storageQuery")]).toEqual([[], false]);
    expect(world.ask.metadata?.at(-1)).toMatchObject({ voiceUi: { agentActionMode: "direct-files-only-v1" } });
    expect(world.voice.spoken.some((said) => said.text.includes("quarter past two"))).toBe(true);
    await speak("asked-filter", "only the pdfs in my downloads", 2);
    expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "asked-filter" })]);
    expect(world.ask.spokenFiles.at(-1)).toEqual({ channel: "VOICE_DM", images: undefined });
    expect(world.voice.spoken.some((said) => said.text.includes("Showing 1 item in Files"))).toBe(true);

    // spec/app/assistant/context.md, "A turn an agent refuses whole for a direct-request mode it does not know is sent once more without it"
    world.ask.knowsNoActionMode = true;
    const posted = world.ask.metadata.length;
    await speak("older-agent", "What time is it now?", 3, false);
    expect(world.ask.metadata.slice(posted).map((one) => (one as { voiceUi?: { agentActionMode?: string } } | undefined)?.voiceUi?.agentActionMode)).toEqual(["direct-files-only-v1", undefined]);
    expect(world.voice.spoken.filter((said) => said.text.includes("quarter past two"))).toHaveLength(2);
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "An exact spoken Files request may follow its own leased navigation once"
  it("follows a named Files request from Home and leaves an unpublished ordinal there", async () => {
    const world = { ...scene(), phone: true, image: true, signedIn: false };
    world.ask.metadata = [];
    const filter = { type: "files_filter", kind: "pdf", folder: "Download" } as const;
    const review = textReview(world.notes.owner, "ordinal", { type: "files_open", shown: 1 });
    world.telephony.textReview = review;
    const { alpha, area } = await onComposer(world, { at: "view:Files", load: () => import("../src/files/index.tsx") });
    await drawnUntil(alpha, area, Conversation, (s) => s.ready && s.observing && s.context.showing.tag === "Home");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
    await startTalkWithAskFirstOff({ alpha, area });

    const speak = async (id: string, text: string, sent: number) => {
      review.proposal.id = id;
      review.proposal.state = "pending";
      review.proposal.payload.requestMessageId = `m${world.ask.said.length + 1}u`;
      world.ask.nextReplyChunks = ["There is a Files request."];
      world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: {
        proposalId: id, state: "pending", executed: false, awaitingDeviceExecution: true, directRequest: true, approvalRequired: false,
      } }];
      speakUtterance(world, text);
      await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === sent && s.phase === "Listening" && s.mic === "On");
    };

    await speak("ordinal", "Open result 1", 1);
    expect(review.claims).toEqual([]);
    expect(alpha.runtime.runSync(Shell.Machine.use((machine) => machine.get())).trail).toEqual([]);
    expect(world.ask.metadata?.at(-1)).toMatchObject({ voiceUi: { agentActionMode: "direct-files-only-v1" } });

    review.proposal.payload.operation = filter;
    await speak("named-filter", "Show PDFs in Download", 2);
    expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "named-filter" })]);
    expect(alpha.runtime.runSync(Shell.Machine.use((machine) => machine.get()))).toMatchObject({ trail: ["Files"], assistant: "Bar" });
    expect(world.voice.spoken.some((said) => said.text.includes("Showing 1 item in Files"))).toBe(true);
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/assistant/context.md, "A turn asked while Files shows a readable document attaches it for that turn"; spec/app/files/preview.md, "A file that holds a verification code or another secret is never handed to Ask Alpha"; spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
  it.each([
    { text: "The shipment arrives on Wednesday", secret: false },
    { text: "Your verification code is 482913", secret: true },
  ])("attaches the open document's safe text to every spoken turn, whatever the words, and never its secret text ($secret)", async ({ text, secret }) => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.metadata = [];
    world.ask.spokenFiles = [];
    world.files.texts["Documents/notes.txt"] = text;
    const at = world.files.stored.findIndex((file) => file.path === "Documents/notes.txt");
    const record = world.files.stored[at];
    if (record === undefined) throw new Error("no text document");
    world.files.stored[at] = { ...record, size: text.length };
    const { alpha, area } = await onComposer(world, { at: "view:Files", load: () => import("../src/files/index.tsx") });
    const storage = files.runtime(alpha);
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell.Machine, (machine) => machine.send({ type: "openView", view: "Files" }))));
    await drawnUntil(alpha, area, Conversation, (state) => state.ready && state.observing && state.context.showing.tag === "App" && state.context.showing.view === "Files");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    await drawnUntil(alpha, storage, Files, (state) => state.storage.status === "Loaded");
    await press("Internal storage");
    await drawnUntil(alpha, storage, Files, (state) => state.listing.status === "Loaded" && state.trail.length === 1);
    await press("Documents");
    await drawnUntil(alpha, storage, Files, (state) => state.listing.status === "Loaded" && state.trail.length === 2);
    await press("notes.txt");
    await drawnUntil(alpha, storage, FilePreview, (state) => state.content.status === "Loaded" && state.secret === secret);

    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Listening" && state.mic === "On");
    const attached = { channel: "VOICE_DM", images: secret ? undefined : [{ data: btoa(text), mimeType: "text/plain", name: "notes.txt" }] };
    speakUtterance(world, "What should I do now?");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 1 && state.phase === "Listening" && state.mic === "On");
    expect(world.ask.spokenFiles?.at(-1)).toEqual(attached);
    if (!secret) expect(world.ask.metadata.at(-1)).toMatchObject({ observation: { view: "files", selectedObject: { kind: "document" } } });
    if (!secret) expect(world.ask.metadata.at(-1)).not.toMatchObject({ voiceUi: { agentActionMode: "direct-files-only-v1" } });

    speakUtterance(world, "Please summarize this file");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.sent === 2 && state.phase === "Listening");
    expect(world.ask.spokenFiles?.at(-1)).toEqual(attached);
    expect(JSON.stringify(world.ask.metadata)).not.toContain(text);
    await press("Stop voice conversation");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.phase === "Idle");
  });

  // spec/app/voice/index.md, "Starting asks for the microphone the first time, opens it once it is allowed, and holds the speech engine while talking"; spec/app/voice/index.md, "Audio leaves the phone only on a route the owner agreed to"; spec/app/voice/index.md, "A failed conversation ends quietly: why it failed is kept only until voice returns to idle, and nothing is shown"
  it("a signed-out owner's Talk ends quietly: voice returns to idle, nothing leaves the phone, nothing is shown, and Talk is offered again", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.voice.onDevice = false;
    const { alpha, area } = await onComposer(world);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
    await coverLifted(alpha);

    await press("Talk");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.session > 0 && s.phase === "Idle");
    const after = await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
    expect([after.mic, after.network, world.voice.cloudStarts, world.voice.relayWarmups, document.querySelector("[role=alertdialog], [role=alert], [role=note], [role=status]"), button("Talk") !== undefined]).toEqual([
      "Off", false, [], [], null, true,
    ]);
  });

  // spec/app/voice/dictation.md, "Recording starts from ready, and only the answer to that start opens it"; spec/app/voice/dictation.md, "A transcript with words is shown for review; no speech, an unavailable agent or a failed recognition keeps the clip"
  it("times the admitted composer recording and keeps the confirmed clip's length through a failed transcription", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await onSheet(world);
    await dictating(alpha, area);

    const confirmed = Promise.withResolvers<void>();
    world.voice.recordingStartGate = () => confirmed.promise;
    const clock = () => document.querySelector('[aria-label="Voice transcription"] .tabular-nums')?.textContent;
    const marks = () => document.querySelector('[aria-label="Recording activity"]')?.children.length ?? 0;
    try {
      await press("Start recording");
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Starting");
      await later(alpha, 1000);
      expect([clock(), marks()]).toEqual(["0:00", 0]);
    } finally {
      confirmed.resolve();
    }

    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Recording");
    await drawn(async () => {
      const observed = area.runSync(DictationClock);
      for (let turn = 0; turn < 400 && observed.snapshot().ticket === undefined; turn += 1) await area.runPromise(Effect.yieldNow);
      expect(observed.snapshot().ticket).toBeDefined();
    });
    expect(marks()).toBe(44);
    await later(alpha, 2000);
    expect(clock()).toBe("0:02");

    world.voice.transcriptionFailures = 1;
    await press("Stop recording");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Recorded");
    expect([clock(), marks()]).toEqual(["0:59", 0]);
    await press("Discard transcription");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Closed");
    await dictating(alpha, area);
    expect([clock(), marks()]).toEqual(["0:00", 0]);
    await press("Start recording");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Recording");
    expect(area.runSync(VoiceWords).memory.dictatedDurationMs).toBeUndefined();
    await press("Discard transcription");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Closed");
    expect(world.ask.said).toEqual([]);
  });

  // spec/app/voice/dictation.md, "Ask Alpha names recognition preparation and can start only after its recognition check succeeds"
  it.each([false, true])("names the actual on-device recognition readiness without opening capture (ready: %s)", async (ready) => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.voice.recognitionReady = ready;
    const reachedProbe = Promise.withResolvers<void>();
    const finishedProbe = Promise.withResolvers<void>();
    world.voice.recognitionProbeGate = () => { reachedProbe.resolve(); return finishedProbe.promise; };
    let recordings = 0;
    world.voice.recordingStartGate = () => { recordings += 1; return Promise.resolve(); };
    const { alpha } = await open(world, talkMounts);
    const area = assistant.runtime(alpha);
    await drawnUntil(alpha, area, Composer, (state) => state.slot === "Open");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.warmed);
    await raiseSheet(alpha);
    await fill("Message Alpha", "Original draft");
    await drawn(() => area.runPromise(dictate()));
    try {
      await reachedProbe.promise;
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.preparation === "Preparing");
      const { recorder } = await getVoice(area);
      await expect(sendVoice(area, { type: "recognitionChecked", ticket: recorder.ticket - 1, ready: true })).rejects.toBeDefined();
      expect(button("Preparing on-device speech")?.disabled).toBe(true);
      // spec/app/voice/dictation.md, "Ask Alpha names recognition preparation and can start only after its recognition check succeeds": the button shows no words while preparing
      expect(shownWords(button("Preparing on-device speech"))).toBe("");
      await press("Preparing on-device speech");
      expect(recordings).toBe(0);
    } finally {
      finishedProbe.resolve();
    }
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.preparation === (ready ? "Prepared" : "Unavailable"));
    if (ready) {
      expect(button("Start recording")?.disabled).toBe(false);
      expect(recordings).toBe(0);
      const opening = Promise.withResolvers<void>();
      world.voice.recordingStartGate = () => { recordings += 1; return opening.promise; };
      await press("Start recording");
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Starting");
      // spec/app/voice/dictation.md, "Ask Alpha names recognition preparation and can start only after its recognition check succeeds": nor while the microphone starts
      expect([button("Starting microphone")?.disabled, shownWords(button("Starting microphone"))]).toEqual([true, ""]);
      opening.resolve();
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Recording");
      expect(recordings).toBe(1);
      await press("Discard transcription");
    } else {
      // spec/app/voice/dictation.md, "Ask Alpha names recognition preparation and can start only after its recognition check succeeds": nor once on-device speech is unavailable
      expect([button("On-device speech unavailable")?.disabled, shownWords(button("On-device speech unavailable"))]).toEqual([true, ""]);
      await press("On-device speech unavailable");
      expect(recordings).toBe(0);
      await switchToKeyboard();
    }
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Closed");
    expect(document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]")?.value).toBe("Original draft");
    expect(world.ask.said).toEqual([]);
  });

  // spec/app/voice/index.md, "Story: Dictate into a field"; spec/app/voice/index.md, "Recording asks for the microphone the first time, like a conversation"; spec/app/voice/dictation.md, "A microphone failure ends dictation quietly and a failed transcription keeps its clip"
  it("a dictation the microphone refuses closes quietly and restores the composer's microphone control", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.voice.permission = "prompt";
    world.voice.grantOnRequest = false;
    const ownerRequested = Promise.withResolvers<void>();
    const ownerVerified = Promise.withResolvers<void>();
    world.notes.beforeOwnerCapabilities = () => {
      ownerRequested.resolve();
      return ownerVerified.promise;
    };
    const { alpha, area } = await onComposer(world);
    try {
      await ownerRequested.promise;
      await drawnUntil(alpha, area, Voice.Machine, (s) => s.warmed);
      await coverLifted(alpha);
      await settleComposer(alpha, () => button("Talk") !== undefined);
      const writing = await area.runPromise(Effect.flatMap(Composer, (m) => m.get()));
      expect(writing.slot).toBe("Closed");
      await drawn(() => area.runPromise(dictate()));
      expect([button("Start recording"), world.voice.permission]).toEqual([undefined, "prompt"]);
    } finally {
      delete world.notes.beforeOwnerCapabilities;
      await drawn(() => ownerVerified.resolve());
    }

    await drawnUntil(alpha, area, Composer, (s) => s.binding.owner > 0 && s.slot === "Open" && s.away === "Free");
    await raiseSheet(alpha);
    await drawn(() => document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]")?.focus());
    await dictating(alpha, area);
    expect(button("Start recording")?.disabled).toBe(false);
    await press("Start recording");
    await settleComposer(alpha, () => button("Talk") !== undefined);
    const after = await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
    expect([after.recorder.stage, after.permission.asked]).toEqual(["Closed", true]);
    expect([document.querySelector("[role=alertdialog], [role=alert], [role=note], [role=status], section[aria-label='Voice transcription']"), world.voice.permission]).toEqual([null, "denied"]);
  });

  // spec/app/voice/index.md, "A network failure moves the conversation to the phone at once: a turn not yet sent is not sent again, and a reply under way finishes in the phone's voice"
  // spec/app/voice/route.md, "Story: Keep talking when the network fails"
  it("falls back to on-device speech when Cloud speech fails during an active session", async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.onDevice = true;
    const runtime = bootVoice(world);
    await until(runtime, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);

    await sendVoice(runtime, { type: "startTalking", now: untimed });
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    const sessionId = world.voice.activeMicSession;
    expect(sessionId).toBeDefined();
    world.voice.emitCloud?.({ sessionId: sessionId ?? "", type: "error", code: "network_timeout" });

    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && !s.network && s.route.holdUntil > 0);
    const { route } = await getVoice(runtime);
    expect([route.holdKey, route.holdUntil]).toEqual([route.key, world.now + 60_000]);
    expect(world.voice.startLiveCaptureCalls).toBeGreaterThanOrEqual(1);
    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "A network failure moves the conversation to the phone at once: a turn not yet sent is not sent again, and a reply under way finishes in the phone's voice"
  it("finishes a reply in the phone's voice when Cloud speech fails while Alpha speaks, from the sentence it cut off, then listens on the phone", async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.onDevice = true;
    const runtime = await startListening(world);
    const started = await getVoice(runtime);
    expect([started.network, world.voice.startCloudSpeechCalls]).toEqual([true, 1]);
    const relay = world.voice.activeMicSession;
    world.voice.cloudAudioHold = () => new Promise<void>(() => undefined);
    world.ask.nextReplyChunks = ["The keeper climbed the stairs. ", "The lamp was still warm. ", "He lit it at dusk."];
    world.voice.emitCloud?.({ type: "speech-start", sessionId: relay });
    world.voice.emitCloud?.({ type: "speech-end", sessionId: relay, text: "Tell me a story" });
    await advance(runtime, CLOUD_TURN_GAP_MS);
    await untilCondition(runtime, () => world.voice.spoken.some((one) => one.channel === "cloud"), () => world.voice.spoken);
    await until(runtime, Voice.Machine, (s) => s.phase === "Speaking" && s.network);
    const localBefore = world.voice.startLiveCaptureCalls;

    await drawn(() => world.voice.emitCloud?.({ sessionId: relay ?? "", type: "error", code: "unavailable" }));
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && !s.network && s.route.holdUntil > 0);
    const after = await getVoice(runtime);
    expect([after.session, after.turn, after.sent, world.voice.startLiveCaptureCalls > localBefore, world.ask.said]).toEqual([started.session, started.turn + 1, 1, true, ["Tell me a story"]]);
    expect(world.voice.spoken.map((one) => `${one.channel}: ${one.text}`)).toEqual([
      "cloud: The keeper climbed the stairs.",
      "local: The keeper climbed the stairs.",
      "local: The lamp was still warm.",
      "local: He lit it at dusk.",
    ]);
    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");
  });

  // spec/app/voice/index.md, "Android's answer to the prompt opens the microphone, or ends the start quietly when it was denied"
  it("re-syncs microphone permission grant on foreground return after OS settings change", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.voice.permission = "denied";
    const { alpha, area } = await onComposer(world);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.permission.grant === "Denied");

    await seen(false);
    world.voice.permission = "granted";
    await seen(true);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.permission.grant === "Granted");
  });

  // spec/app/voice/index.md, "Stop shuts the conversation down, and a stop asked for the keyboard then hands it over"
  it("aborts a stalled voice turn and clears heard transcript when stopped", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    world.ask.stalled = true;
    const runtime = await startListening(world);
    world.voice.emitLocal?.("liveCaptureTranscript", {
      captureId: world.voice.activeMicSession,
      partial: "Halfway",
    });
    speakUtterance(world, "Take your time");
    await until(runtime, Voice.Machine, (s) => s.phase === "Thinking");
    await untilCondition(runtime, () => world.ask.turns.size === 1, () => world.ask.turns.size);

    await sendVoice(runtime, { type: "stop", keyboard: false });
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle");
    const words = await runtime.runPromise(Effect.flatMap(VoiceWords, (w) => Effect.sync(() => w.snapshot())));
    expect([world.ask.turns.size, words.heardText]).toEqual([0, ""]);
  });

  // spec/app/assistant/reply.md, "Spoken action feedback starts at once and gives way to the reply within 2.5 s"
  it("speaks acknowledgment cues at once and begins speaking the reply on reply_ready before done without duplicating on done", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const runtime = await startListening(world);

    let releaseDone: (() => void) | undefined;
    world.ask.acknowledgment = "Let me check.";
    world.ask.nextReplyChunks = ["You have no alarms set."];
    world.ask.nextReplyProvisional = true;
    world.ask.holdDoneAfterReady = new Promise<void>((resolve) => { releaseDone = resolve; });

    speakUtterance(world, "Check my alarms");
    await untilCondition(
      runtime,
      () => world.voice.spoken.some((entry) => entry.text.includes("You have no alarms set.")),
      () => world.voice.spoken,
    );
    expect(world.voice.spoken.map((entry) => ({ text: entry.text, append: entry.append }))).toEqual([
      { text: "Let me check.", append: false },
      { text: "You have no alarms set.", append: false },
    ]);

    releaseDone?.();
    await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect(world.voice.spoken.filter((entry) => entry.text.includes("You have no alarms set.")).length).toBe(1);
    world.ask.acknowledgment = undefined;
  });

  // spec/app/voice/index.md, "Closing the recorder abandons any recording or transcription it was waiting for"
  it.each(["ready", "confirmed", "view changed", "unconfirmed"] as const)("switches from dictation to the owning keyboard after closure (%s)", async (outcome) => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await onSheet(world);
    const editor = document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]");
    expect(editor).not.toBeNull();
    await fill("Message Alpha", "Draft stays here");
    await dictating(alpha, area);

    if (outcome !== "ready") {
      await press("Start recording");
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Recording");
    }
    const canceling = Promise.withResolvers<void>();
    const settled = Promise.withResolvers<void>();
    let called = false;
    world.voice.recordingCancelGate = async () => {
      called = true;
      canceling.resolve();
      await settled.promise;
      if (outcome === "unconfirmed") throw new Error("Microphone cleanup did not settle");
    };
    try {
      await switchToKeyboard();
      if (outcome !== "ready") {
        await canceling.promise;
        const state = await area.runPromise(Effect.flatMap(Voice.Machine, (machine) => machine.get()));
        expect(state.recorder.stage).toBe("Recording");
        expect(document.activeElement).not.toBe(editor);
        if (outcome === "view changed") {
          await openNotes(alpha);
        }
      }
    } finally {
      settled.resolve();
    }

    expect(called).toBe(outcome !== "ready");
    if (outcome === "unconfirmed") {
      await drawn(async () => { for (let turn = 0; turn < 20; turn += 1) await area.runPromise(Effect.yieldNow); });
      expect(button("Stop recording")).toBeDefined();
    } else {
      await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Closed");
    }
    if (outcome === "confirmed" || outcome === "ready") {
      expect(document.activeElement).toBe(editor);
      expect(editor?.value).toBe("Draft stays here");
    } else {
      expect(document.activeElement).not.toBe(editor);
    }
    expect(world.ask.said).toEqual([]);
  });

  // spec/app/voice/output.md, "Stopping, or losing what is read (another conversation, another screen, a hidden page, a closed chat), stops the reading"
  it("listens to the current reviewed words on the phone and never plays words edited during preparation", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await onSheet(world);
    await dictating(alpha, area);
    await press("Start recording");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Recording");
    await press("Stop recording");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Review");

    const preparing = Promise.withResolvers<void>();
    const settled = Promise.withResolvers<void>();
    world.voice.synthesisGate = async () => {
      preparing.resolve();
      await settled.promise;
    };
    try {
      await press("Listen to transcript");
      await preparing.promise;
      await drawnUntil(alpha, area, Speaker, (state) => state.stage === "Preparing");
      expect(button("Stop audio")).toBeDefined();
      await fill("Review transcript", "My revised words");
      await drawnUntil(alpha, area, Speaker, (state) => state.stage === "Silent" && state.outcome === "Stopped");
    } finally {
      world.voice.synthesisGate = undefined;
      settled.resolve();
    }
    expect(world.voice.speakerMutedAtPlayback).toEqual([]);
    await press("Listen to transcript");
    await drawnUntil(alpha, area, Speaker, (state) => state.stage === "Silent" && state.outcome === "Finished");
    expect(world.voice.spoken.map(({ text, channel }) => ({ text, channel }))).toEqual([
      { text: "Dictated note", channel: "local" }, { text: "My revised words", channel: "local" },
    ]);
    expect(world.voice.speakerMutedAtPlayback).toEqual([false]);
    expect(world.ask.said).toEqual([]);
  });

  // spec/app/voice/dictation.md, "After an unsuccessful recognition, the owner may type the transcript in Ask Alpha"
  it("types a kept clip's transcript after recognition fails and adds only the reviewed words to the draft", async () => {
    const world = { ...scene(), phone: true, signedIn: false };
    const { alpha, area } = await onSheet(world);
    await fill("Message Alpha", "Original draft");
    await dictating(alpha, area);
    await press("Start recording");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Recording");
    world.voice.transcriptionFailures = 1;
    await press("Stop recording");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Recorded");
    expect(button("Transcribe on this phone")).toBeDefined();
    expect(button("Record again")).toBeUndefined();
    await press("Type transcript instead");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Review");
    const review = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Review transcript"]');
    expect(review?.value).toBe("");
    expect(button("Use in draft")?.disabled).toBe(true);
    await fill("Review transcript", "Typed transcript");
    await press("Use in draft");
    await drawnUntil(alpha, area, Voice.Machine, (state) => state.recorder.stage === "Closed");
    expect(document.querySelector<HTMLTextAreaElement>("textarea[data-alpha-composer]")?.value).toBe("Original draft\nTyped transcript");
    expect(world.voice.dictationClips).toHaveLength(1);
    expect(world.ask.said).toEqual([]);
  });

  // spec/app/assistant/context.md, "A spoken turn carries what a typed turn sent at that moment would, the view claim included"; spec/app/voice/index.md, "An active voice conversation may ask the shell to open Home or any admitted screen"; spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"; spec/app/maps/index.md, "Story: Let the agent help with Maps"
  it.each(["Calendar", "Maps"] as const)("opens a spoken reply's prepared %s view through voice without ending the active conversation", async (view) => {
    const directions = view === "Maps";
    const world = { ...scene(), phone: true, signedIn: directions };
    const from = { latitude: 43.73, longitude: 7.42 };
    const to = { latitude: 43.731, longitude: 7.421 };
    if (directions) world.maps.routes = [cloudRoute("spoken-starbucks", from, to, 140, 3)];
    const { alpha, area } = await openPhoneTalk(true, world, ...(directions ? only("view:Maps") : []));

    const acknowledged = Promise.withResolvers<void>();
    if (directions) {
      world.ask.acknowledgment = "One second.";
      world.voice.cloudAudioHold = () => acknowledged.promise;
      world.ask.nextReplyChunks = ["Here are directions to Starbucks. Press Start in Maps."];
      world.ask.nextActions = () => [{
        action: "MAPS_NAVIGATION_START",
        data: { state: "handoff", travelMode: "drive", destination: { name: "Starbucks", provider: "eliza-cloud", providerPlaceId: "test:near-star", coordinates: to } },
      }];
    } else {
      world.ask.nextReplyChunks = ["Opening Calendar."];
      world.ask.nextActions = (metadata) => {
        const clientId = typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string"
          ? metadata.viewClientId : "";
        return [{ action: "VIEWS", data: { values: { navigationBinding: { requestId: "req-cal", clientId, viewId: view, viewType: "gui", installationId: "inst-1" } } } }];
      };
    }
    const request = directions ? "Give me directions to the nearest starbucks" : "Could you open Calendar?";
    if (directions) {
      const sessionId = world.voice.activeMicSession;
      expect([world.voice.startCloudSpeechCalls, sessionId !== undefined]).toEqual([1, true]);
      await drawn(() => {
        world.voice.emitCloud?.({ type: "speech-start", sessionId });
        world.voice.emitCloud?.({ type: "speech-end", sessionId, text: request });
      });
      await later(alpha, CLOUD_TURN_GAP_MS);
      try {
        await drawn(() => vi.waitFor(() => expect(world.ask.said).toEqual([request])));
        await drawn(() => untilCondition(area, () => world.voice.spoken.length > 0 && world.ask.kept.get("c1")?.messages.length === 2));
        await later(alpha, 0);
        expect({ spoken: world.voice.spoken.map(({ text }) => text), trail: (await getShell(area)).trail })
          .toEqual({ spoken: ["One second."], trail: [] });
      } finally {
        acknowledged.resolve();
      }
    } else {
      speakUtterance(world, request);
    }
    await drawnUntil(alpha, alpha.runtime, Shell.Machine, (s) => s.trail.at(-1) === view);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.followed === placeOf(view));
    if (directions) {
      expect(world.voice.spoken.map(({ text }) => text)).toEqual(["One second.", "Here are directions to Starbucks.", "Press Start in Maps."]);
      await drawnUntil(alpha, maps.runtime(alpha), Maps, (s) => s.directions && s.trip.route !== 0);
      expect(world.maps.asked.filter(({ path }) => path === "/api/v1/maps/routes").map(({ body }) => body)).toEqual([{ from, to, mode: "drive" }]);
      await expect.poll(async () => {
        await drawn(() => undefined);
        return [button("Start")?.disabled, world.maps.guidance.session];
      }, { timeout: 15_000 }).toEqual([false, undefined]);
    } else {
      expect(world.notes.views.some((entry) => entry.path === "result" && entry.body.success === true)).toBe(true);
    }
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "Alpha is speaking exactly while sentences of the current turn are queued"; spec/app/voice/index.md, "Interrupt stops Alpha speaking and listens for the next turn"
  it("ignores stale transcripts outside listening and prevents an interrupted turn from corrupting the next turn", async () => {
    const { world, alpha, area } = await openPhoneTalk(true);

    world.ask.acknowledgment = "Checking.";
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = ["Late turn one sentence."];
    speakUtterance(world, "First question");
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On");
    expect(world.ask.turns.size).toBe(1);

    await drawn(() => vi.waitFor(() => expect(world.voice.played.map((one) => one.text)).toContain("Checking.")));
    world.voice.emitLocal?.("liveCaptureTranscript", { captureId: world.voice.activeMicSession, final: { turnId: "stale", text: "Checking." } });
    for (let turn = 0; turn < 15; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    const { memory } = area.runSync(VoiceWords);
    expect(memory.heardText).toBeUndefined();

    await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send({ type: "interrupt" })));
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.turn === 2);
    for (let turn = 0; turn < 25; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    expect(world.ask.turns.size).toBe(0);

    memory.enqueueSentence(2, "Turn two sentence.");
    memory.enqueueSentence(1, "Late turn one sentence.");
    expect(memory.dequeueSentence(2)?.text).toBe("Turn two sentence.");
  });

  // spec/app/voice/index.md, "A turn Cloud refuses because the account is out of funds ends voice quietly, as Stop does"; spec/app/voice/index.md, "A failed conversation ends quietly: why it failed is kept only until voice returns to idle, and nothing is shown"; spec/app/assistant/reply.md, "Out of funds is refused before any output, is never spoken, and offers only Manage plan"
  it("ends real-time Talk quietly when Cloud asks for sign-in or refuses its stream or start for spent funds: no toast, one funds line in the chat until the next turn, and Talk is offered again", async () => {
    const world = { ...scene(), phone: true };
    world.voice.onDevice = false;
    world.voice.localReady = false;
    world.voice.liveCaptureAvailable = false;
    const { alpha, area } = await onComposer(world, ...only("notice"));
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    const toasts = () => alpha.runtime.runPromise(Effect.flatMap(Toasts, (m) => m.get()));
    const raised = (await toasts()).issued;
    const endsQuietly = async (step: string, lines: number) => {
      await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle" && s.mic === "Off");
      for (let turn = 0; turn < 10; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
      const after = await area.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
      const shown = await toasts();
      expect([step, after.failure, after.retries, shown.issued - raised, shown.showing, world.voice.activeMicSession, button("Talk") !== undefined, fundingRows(), button("Manage plan") !== undefined]).toEqual([
        step, "NoFailure", 0, 0, false, undefined, true, lines, lines > 0,
      ]);
    };
    const streamRefused = async (code: string, lines: number) => {
      await press("Talk");
      await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
      const sessionId = world.voice.activeMicSession;
      expect(sessionId).toBeDefined();
      await drawn(() => world.voice.emitCloud?.({ sessionId: sessionId ?? "", type: "error", code }));
      await endsQuietly(code, lines);
    };
    const startRefused = async (code = "insufficient_credits", lines = 1) => {
      const starts = world.voice.startCloudSpeechCalls;
      world.voice.cloudStartGate = () => Promise.reject(rejection("Cloud refused Talk", code));
      await press("Talk");
      await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase !== "Idle" || world.voice.startCloudSpeechCalls > starts);
      await endsQuietly(`start ${code}`, lines);
      world.voice.cloudStartGate = undefined;
      expect(world.voice.startCloudSpeechCalls).toBe(starts + 1);
    };

    await startRefused("unauthorized", 0);
    await streamRefused("unauthorized", 0);
    await startRefused("voice-http-401", 0);
    await startRefused("voice-http-402");
    await fill("Message Alpha", "Hello");
    await press("Send");
    await drawnUntil(alpha, area, Conversation, (s) => s.turn.send.id === 1 && s.turn.reply === "Complete");
    expect(fundingRows()).toBe(0);
    await streamRefused("insufficient_credits", 1);
    await startRefused();
  });
});

describe('Rejoin spoken domains in what voice hears (spec/app/voice/index.md, "Story: Hold a spoken conversation")', () => {
  it("rejoins STT-split spoken domains across common TLDs, schemes, subdomains, and emails", () => {
    const cases: ReadonlyArray<readonly [string, string]> = [
      ["alphacompute. AI", "alphacompute.ai"],
      ["Alphacompute. AI", "alphacompute.ai"],
      ["alphacompute. AI.", "alphacompute.ai."],
      ["Can you open alphacompute. AI in the browser, please?", "Can you open alphacompute.ai in the browser, please?"],
      ["Can you open alphacompute. AI, please?", "Can you open alphacompute.ai, please?"],
      ["Go to alphacompute. AI", "Go to alphacompute.ai"],
      ["Visit example. com", "Visit example.com"],
      ["Open example. Com", "Open example.com"],
      ["Open example. COM", "Open example.com"],
      ["Check docs.github. io", "Check docs.github.io"],
      ["Open www. alphacompute. AI", "Open www.alphacompute.ai"],
      ["Open https://alphacompute. AI", "Open https://alphacompute.ai"],
      ["Email alice@alphacompute. AI", "Email alice@alphacompute.ai"],
      ["Visit bbc. co. uk", "Visit bbc.co.uk"],
      ["Open bbc. Co. UK", "Open bbc.co.uk"],
      ["Open alphacompute. AI/docs", "Open alphacompute.ai/docs"],
      ["Send Bob alphacompute. AI", "Send Bob alphacompute.ai"],
      ["Try alphacompute. ai", "Try alphacompute.ai"],
      ["Check site. dev", "Check site.dev"],
      ["Open x. com", "Open x.com"],
      ["Compare example. com and alphacompute. AI", "Compare example.com and alphacompute.ai"],
    ];
    for (const [input, expected] of cases) {
      expect(normalizeSpokenDomains(input)).toBe(expected);
      expect(normalizeSpokenDomains(expected)).toBe(expected);
    }
  });

  it("never mangles normal two-sentence prose, abbreviations, numbers, file names or app names", () => {
    const unchanged: readonly string[] = [
      "",
      "Hello world",
      "I went home. A dog barked.",
      "Yes. It works.",
      "Good morning. AI is changing everything.",
      "I finished the report. AI helped me write it.",
      "We built Alpha. AI runs locally.",
      "Tell me about robotics. AI has improved a lot.",
      "I like robotics. AI and ML are cool.",
      "We study robotics. AI, ML, and math.",
      "Check the site. AI will summarize it.",
      "Open the door. AI is listening.",
      "Open Maps. AI, help me.",
      "Open Settings. AI, help me.",
      "Yes. AI.",
      "Hello. AI.",
      "Step 1. AI is ready.",
      "Release v1.2. AI works.",
      "U.S. AI policy",
      "Use a tool, e.g. app or web.",
      "Dr. AI is fictional.",
      "It works. In fact, yes.",
      "I tried. So what?",
      "Done. No problem.",
      "Nice. Fun times!",
      "We shipped. App crashed.",
      "Revenue rose. Net profit grew.",
      "I checked the docs. Org chart updated.",
      "Visit alphacompute.ai. It works.",
      "Visit https://alphacompute.ai. It works.",
      "Email alice@alphacompute.ai. In fact, send it now.",
      "See alphacompute.ai. AI is amazing.",
      "Open example.com. So fast!",
      "Open example.com. Me too.",
      "I used Node.js. It works.",
      "Open README.md. It explains setup.",
      "I like Node.js. AI rocks.",
      "alphacompute.\nAI",
      "alphacompute.ai",
    ];
    for (const sample of unchanged) {
      expect(normalizeSpokenDomains(sample)).toBe(sample);
    }
  });

  it("normalizes split spoken domains in Talk final transcripts while keeping prose intact", async () => {
    const heard = async (utterance: string) => {
      const world = { ...scene(), phone: true, signedIn: false };
      const runtime = bootVoice(world);
      await until(runtime, Voice.Machine, (s) => s.warmed);
      await sendVoice(runtime, { type: "permissionChanged", grant: "Granted" });
      await sendVoice(runtime, { type: "startTalking", now: untimed });
      await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On");
      speakUtterance(world, utterance);
      await until(runtime, Voice.Machine, (s) => s.phase === "Thinking");
      const { memory } = runtime.runSync(VoiceWords);
      return { heard: memory.heardText?.text, said: memory.saidSnapshot()?.text };
    };
    expect(await heard("Can you open alphacompute. AI in the browser, please?")).toEqual({
      heard: "Can you open alphacompute.ai in the browser, please?",
      said: "Can you open alphacompute.ai in the browser, please?",
    });
    expect(await heard("Good morning. AI is changing everything.")).toEqual({
      heard: "Good morning. AI is changing everything.",
      said: "Good morning. AI is changing everything.",
    });
  });
});

describe('Rejoin spoken domains in dictation (spec/app/voice/dictation.md, "Story: Dictate instead of typing")', () => {
  it("normalizes split spoken domains in Dictation recognition while preserving prose", async () => {
    const dictated = async (raw: string) => {
      const world = { ...scene(), phone: true, signedIn: false };
      world.voice.dictationTranscript = raw;
      const runtime = await startComposerRecording(world);
      await sendVoice(runtime, { type: "stopRecording", now: untimed });
      await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Review");
      return runtime.runSync(VoiceWords).memory.dictatedText;
    };
    expect(await dictated("Visit example. com and alphacompute. AI")).toBe("Visit example.com and alphacompute.ai");
    expect(await dictated("I went home. A dog barked.")).toBe("I went home. A dog barked.");
  });
});

describe('Voice follows in-app sign-out immediately (spec/app/voice/index.md, "Signing in, out or to another account changes the route, invalidates warmup, and ends a running conversation")', () => {
  function withAccount(world: Scene, current = Session.initial) {
    localStorage.clear();
    const appLayer = Layer.provideMerge(
      whole(together(shell, Session.machine(current), Plan.machine(), voicing)),
      fakeWorld(world),
    ) as unknown as Layer.Layer<Voice.Machine | VoiceWords | VoiceBridge | Shell.Machine | Session.Machine | Plan.Machine>;
    const runtime = ManagedRuntime.make(appLayer);
    opened.push(runtime);
    return runtime;
  }

  // spec/app/account/plan.md, "Story: Manage my plan when Cloud refuses for billing"; spec/app/voice/index.md, "A turn Cloud refuses because the account is out of funds ends voice quietly, as Stop does"
  it("applies a live speech refusal only to the sign-in that opened the relay, even before the bridge reports a changed key", async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.onDevice = false;
    world.voice.localReady = false;
    world.voice.liveCaptureAvailable = false;
    const runtime = withAccount(world, { ...Session.initial, account: 1, signIn: 1, authority: authorityOf(world.voice) });
    const sendSession = (event: Session.Event) => runtime.runPromise(Session.Machine.use((m) => m.send(event)));
    const plan = () => runtime.runPromise(Plan.Machine.use((m) => m.get()));
    const start = async () => {
      await sendVoice(runtime, { type: "startTalking", now: untimed });
      await until(runtime, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
      expect(world.voice.activeMicSession).toBeDefined();
      return world.voice.activeMicSession ?? "";
    };
    const refuse = async (sessionId: string) => {
      world.voice.emitCloud?.({ sessionId, type: "error", code: "insufficient_credits" });
      await until(runtime, Voice.Machine, (s) => s.phase === "Idle" && s.mic === "Off");
      expect((await getVoice(runtime)).failure).toBe("NoFailure");
    };
    await sendSession({ type: "restart" });
    await sendSession({ type: "signInRead", ticket: 1, ok: true, account: 1, authority: authorityOf(world.voice), endsAt: world.now + 86_400_000 });
    await until(runtime, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    await untilCondition(runtime, () => listenerCount("ElizaSignIn", "signInSettled") > 0);
    const original = await start();
    await sendSession({ type: "adopt" });
    const replacement = { ...world.voice, credentialId: "cred-replaced" };
    await sendSession({ type: "signInRead", ticket: 2, ok: true, account: 1, authority: authorityOf(replacement), endsAt: world.now + 86_400_000 });
    const before = await plan();
    await refuse(original);
    expect(await plan()).toEqual(before);
    await until(runtime, Voice.Machine, (s) => s.route.account === "SignedOut" && !s.route.consent);
    world.voice.credentialId = replacement.credentialId;
    world.voice.signedInHere?.();
    await until(runtime, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    await refuse(await start());
    expect(await plan()).toMatchObject({ standing: "Declined", refusal: "AllowanceUsed" });
  });

  it.each([
    ["Talk", true], ["dictation", true], ["Talk", false], ["dictation", false],
  ] as const)("ends local %s when Session replaces a credential without changing the speech route (initially known %s)", async (mode, known) => {
    const world = { ...scene(), phone: true, signedIn: true };
    const runtime = withAccount(world, { ...Session.initial, account: 1, signIn: 1, authority: "org:u1:cred1", known });
    localStorage.setItem("alpha.voiceMode", "local");
    const sendSession = (event: Session.Event) => runtime.runPromise(Session.Machine.use((m) => m.send(event)));
    await until(runtime, Voice.Machine, (s) => s.warmed && s.route.account === "SignedOut");
    await sendVoice(runtime, { type: "permissionChanged", grant: "Granted" });
    if (mode === "Talk") await startLiveTurn(runtime);
    else await recordInComposer(runtime);
    const check = async (ticket: number, authority: string) => {
      await sendSession({ type: "adopt" });
      await sendSession({ type: "signInRead", ticket, ok: true, account: 1, authority, endsAt: world.now + 86_400_000 });
    };
    if (known) await check(1, "org:u1:cred1");
    const kept = await getVoice(runtime);
    expect(mode === "Talk" ? kept.phase : kept.recorder.stage).toBe(mode === "Talk" ? "Listening" : "Recording");
    await check(known ? 2 : 1, "org:u1:cred2");
    await until(runtime, Voice.Machine, (s) => s.phase === "Idle" && s.mic === "Off" && s.recorder.stage === "Closed");
    expect((await getVoice(runtime)).route.account).toBe("SignedOut");
    expect([world.voice.startCloudSpeechCalls, world.voice.unifiedStarts, world.voice.relayWarmups]).toEqual([0, [], []]);
  });

  async function recordingWithAccount(world: Scene) {
    const runtime = withAccount(world, { ...Session.initial, account: 1, signIn: 1, authority: authorityOf(world.voice) });
    await until(runtime, Voice.Machine, (s) => s.warmed && s.route.account === "CloudAccount" && s.route.consent);
    await untilCondition(runtime, () => listenerCount("ElizaSignIn", "signInSettled") > 0);
    await sendVoice(runtime, { type: "permissionChanged", grant: "Granted" });
    await recordInComposer(runtime);
    return runtime;
  }

  // spec/app/voice/index.md, "Signing in, out or to another account changes the route, invalidates warmup, and ends a running conversation"
  it.each(["replacement", "withdrawal"] as const)("retires dictation on %s while a previous native account read is blocked", async (change) => {
    const world = { ...scene(), phone: true, signedIn: true };
    const reply = Promise.withResolvers<void>();
    let stall = false;
    let waiting = false;
    gateAccountReads(world, () => {
      if (!stall) return undefined;
      waiting = true;
      return reply.promise;
    });
    const runtime = await recordingWithAccount(world);
    const { ticket } = (await getVoice(runtime)).recorder;
    const current = () => runtime.runSync(Voice.Machine.use((m) => m.get()));
    try {
      stall = true;
      world.voice.signedInHere?.();
      await untilCondition(runtime, () => waiting);
      expect(current().recorder.stage).toBe("Recording");
      if (change === "replacement") {
        const authority = authorityOf({ ...world.voice, organizationId: "org-replaced" });
        const sendSession = (event: Session.Event) => runtime.runPromise(Session.Machine.use((m) => m.send(event)));
        await sendSession({ type: "adopt" });
        await sendSession({ type: "signInRead", ticket: 1, ok: true, account: 2, authority, endsAt: world.now + 86_400_000 });
      } else {
        notifyLocalSharedPreference("alpha.voiceMode", "local");
      }
      await untilCondition(runtime, () => current().recorder.stage === "Closed" && current().route.account === "SignedOut");
      expect(current().route.consent).toBe(false);
      expect(Voice.canRecordingStopped(current(), ticket, true, 0)).toBe(false);
      reply.resolve();
      await advance(runtime, 0);
      expect(current()).toMatchObject({ recorder: { stage: "Closed" }, route: { account: "SignedOut", consent: false } });
      expect(world.voice.dictationClips).toEqual([]);
    } finally {
      reply.resolve();
      if (change === "withdrawal") notifyLocalSharedPreference("alpha.voiceMode", null);
    }
  });

  it("retires Cloud dictation when the session changes owner before the phone reports the change", async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    const runtime = await recordingWithAccount(world);
    const prior = await getVoice(runtime);
    const next = { ...world.voice, organizationId: "org-replaced" };
    const sendSession = (event: Session.Event) => runtime.runPromise(Session.Machine.use((m) => m.send(event)));
    await sendSession({ type: "adopt" });
    await sendSession({ type: "signInRead", ticket: 1, ok: true, account: 2, authority: authorityOf(next), endsAt: world.now + 86_400_000 });
    await until(runtime, Voice.Machine, (s) => s.recorder.stage === "Closed" && s.route.account === "SignedOut" && s.warmed);
    const retired = await getVoice(runtime);
    expect(retired.route.consent).toBe(false);
    expect(Voice.canRecordingStopped(retired, prior.recorder.ticket, true, 0)).toBe(false);
    expect(world.voice.dictationClips).toEqual([]);
    world.voice.organizationId = next.organizationId;
    world.voice.signedInHere?.();
    await until(runtime, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent);
    expect((await getVoice(runtime)).recorder.stage).toBe("Closed");
  });

  it("forgets the Cloud account as soon as Session signs out without requiring a background/foreground cycle", async () => {
    const world = { ...scene(), phone: true, signedIn: true };
    const runtime = withAccount(world);

    await until(runtime, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.key > 0);
    const sendSession = (event: Session.Event) => runtime.runPromise(Session.Machine.use((m) => m.send(event)));
    await sendSession({ type: "restart" });
    await sendSession({ type: "signInRead", ticket: 1, ok: true, account: 1, authority: authorityOf(world.voice), endsAt: world.now + 86_400_000 });
    await sendSession({ type: "askSignOut" });
    await sendSession({ type: "confirmSignOut", busy: false, now: untimed });
    await sendSession({ type: "agentHeld", now: untimed });
    world.signedIn = false;
    await sendSession({ type: "signedOut", ticket: 1, removed: true });

    await until(runtime, Voice.Machine, (s) => s.route.account === "SignedOut" && s.route.key === 0);
  });
});

describe('Duplex unified voice transitions and 0-RTT auto-commit (spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence")', () => {
  async function startUnifiedComposer(options: { readonly holdOpen?: Promise<void>; readonly mounts?: Mount[] } = {}) {
    const world = { ...scene(), phone: true, signedIn: true };
    world.voice.unifiedCloud = true;
    if (options.holdOpen !== undefined) world.voice.unifiedStartGate = () => options.holdOpen!;
    const { alpha, area } = await onComposer(world, ...(options.mounts ?? []));
    await drawnUntil(alpha, area, Conversation, (s) => s.ready);
    await drawnUntil(alpha, area, Composer, (s) => s.slot === "Open" && s.binding.owner > 0);
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.route.account === "CloudAccount" && s.route.consent && s.warmed);
    await press("Talk");
    return { world, alpha, area };
  }

  async function waitArmedTurn(world: Scene, area: VoiceRuntime) {
    await untilCondition(area, () => world.voice.unifiedContexts.length === 1, () => world.voice.unifiedContexts);
    return { sessionId: world.voice.activeMicSession!, armedTurnId: world.voice.unifiedContexts[0].turnId! };
  }

  async function startArmedUnifiedComposer(options: { readonly holdOpen?: Promise<void>; readonly mounts?: Mount[] } = {}) {
    const started = await startUnifiedComposer(options);
    await drawnUntil(started.alpha, started.area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    const armed = await waitArmedTurn(started.world, started.area);
    return { ...started, ...armed };
  }

  // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"; spec/app/voice/index.md, "Talk keeps what it sends in the selected Ask Alpha conversation"
  it.each([
    { arrival: "during", level: true },
    { arrival: "after", level: true },
    { arrival: "after", level: false },
  ])("sends waveform-only audio once with level event $level and cloud final $arrival microphone close", async ({ arrival, level }) => {
    const { world, alpha, area } = await startUnifiedComposer();
    const { sessionId, armedTurnId: turnId } = await waitArmedTurn(world, area);
    const mute = Promise.withResolvers<{ hasBufferedAudio?: boolean }>();
    world.voice.unifiedMuteGate = () => mute.promise;
    const transcript = "What is two plus two?";
    const text = "Four.";
    const final = () => world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId, text: transcript, endOfTurn: true, autoCommitted: true });
    if (level) world.voice.emitUnified?.({ sessionId, type: "level", peak: 0.35 });
    await pressTalkKey("Enter");
    await untilCondition(area, () => world.voice.unifiedMutes.some((entry) => entry.muted));
    if (arrival === "during") await drawn(final);
    mute.resolve(level ? {} : { hasBufferedAudio: true });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.sent === 1 || s.phase === "Listening");
    expect((await getVoice(area)).sent).toBe(1);
    if (arrival === "after") {
      await untilCondition(area, () => world.voice.unifiedCommits.length > 0);
      expect(world.voice.unifiedCommits).toEqual([{ sessionId, turnId, text: undefined, tts: true }]);
      final();
    } else {
      expect(world.voice.unifiedCommits).toEqual([]);
    }
    world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId, delta: text });
    world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId });
    world.voice.emitUnified?.({ sessionId, type: "audioEnd", turnId });
    world.voice.emitUnified?.({ sessionId, type: "turnDone", turnId, transcript, text });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.turn === 2);
    const { board } = await area.runPromise(Talk);
    const saved = () => board.unifiedLinesFor(board.known(1)?.record.id ?? "");
    await untilCondition(area, () => saved().length >= 2);
    expect(saved().map((line) => line.text)).toEqual([transcript, text]);
    expect(world.ask.said).toEqual([]);
    await endVoiceConversation(alpha, area);
  });

  // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
  it("refuses sendTurn while mic is Opening and keeps mic On across direct duplex Cloud turnEnded", async () => {
    const openGate = Promise.withResolvers<void>();
    const { world, alpha, area } = await startUnifiedComposer({ holdOpen: openGate.promise });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Starting" && s.mic === "Opening");
    expect(Voice.canSendTurn(await getVoice(area))).toBe(false);

    openGate.resolve();
    world.voice.unifiedStartGate = undefined;
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    const liveListening = await getVoice(area);
    expect(Voice.canSendTurn(liveListening)).toBe(true);
    expect(Voice.canSendTurn({ ...liveListening, mic: "Opening" })).toBe(false);

    const phases: Array<readonly [string, string]> = [];
    const watch = area.runFork(Stream.runForEach(
      (await area.runPromise(Voice.Machine)).changes,
      (s) => Effect.sync(() => { phases.push([s.phase, s.mic]); }),
    ));
    const { sessionId, armedTurnId } = await waitArmedTurn(world, area);

    world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId: armedTurnId, text: "Tell me a quick joke", endOfTurn: true, autoCommitted: true });
    world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: armedTurnId, delta: "Why did the clock laugh?" });
    world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: armedTurnId });
    world.voice.emitUnified?.({ sessionId, type: "audioEnd", turnId: armedTurnId });
    world.voice.emitUnified?.({ sessionId, type: "turnDone", turnId: armedTurnId, transcript: "Tell me a quick joke", text: "Why did the clock laugh?" });

    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    await area.runPromise(Fiber.interrupt(watch));
    expect(phases.some(([phase]) => phase === "Transcribing")).toBe(false);
    expect(world.voice.unifiedCommits).toEqual([]);
    expect(world.voice.unifiedMutes).toEqual([]);
  });

  // spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"; spec/app/voice/index.md, "A turn Cloud refuses because the account is out of funds ends voice quietly, as Stop does"
  it("cancels a 0-RTT auto-committed turn for resident-agent actions, commits audio-only endpoint turns, and ends quietly on idle insufficient_credits", async () => {
    const { world, alpha, area } = await startUnifiedComposer({ mounts: only("notice") });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.network);
    const { sessionId, armedTurnId } = await waitArmedTurn(world, area);

    expect(needsResidentAgent("Check my calendar tomorrow")).toBe(true);
    world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId: armedTurnId, text: "Check my calendar tomorrow", endOfTurn: true, autoCommitted: true });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect(world.ask.said).toContain("Check my calendar tomorrow");
    expect(world.voice.unifiedCancels.some((entry) => entry.turnId === armedTurnId)).toBe(true);

    world.voice.emitUnified?.({ sessionId, type: "level", peak: 0.35 });
    world.voice.emitUnified?.({ sessionId, type: "endpoint" });
    await untilCondition(area, () => world.voice.unifiedCommits.length === 1, () => world.voice.unifiedCommits);
    const endpointTurnId = world.voice.unifiedCommits[0].turnId!;
    world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId: endpointTurnId, text: "What is two plus two?", endOfTurn: true });
    world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: endpointTurnId, delta: "Four." });
    world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: endpointTurnId });
    world.voice.emitUnified?.({ sessionId, type: "audioEnd", turnId: endpointTurnId });
    world.voice.emitUnified?.({ sessionId, type: "turnDone", turnId: endpointTurnId, transcript: "What is two plus two?", text: "Four." });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 2 && s.turn === 3);

    world.voice.emitUnified?.({ sessionId, type: "error", code: "insufficient_credits", message: "Account credits exhausted" });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Idle" && s.mic === "Off");
    const after = await getVoice(area);
    expect([after.failure, after.retries, fundingRows()]).toEqual(["NoFailure", 0, 1]);
  });

  // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
  it("keeps Android unified mic muted across duplex reopen until commitUnifiedVoice starts", async () => {
    const { world, alpha, area, sessionId } = await startArmedUnifiedComposer();

    const mute = Promise.withResolvers<{ hasBufferedAudio?: boolean }>();
    world.voice.unifiedMuteGate = () => mute.promise;
    world.voice.emitUnified?.({ sessionId, type: "level", peak: 0.35 });
    await pressTalkKey("Enter");
    await untilCondition(area, () => world.voice.unifiedMutes.some((m) => m.muted === true));
    mute.resolve({ hasBufferedAudio: true });
    await untilCondition(area, () => world.voice.unifiedCommits.length === 1, () => ({
      commits: world.voice.unifiedCommits,
      mutes: world.voice.unifiedMutes,
    }));
    const sendTurnId = world.voice.unifiedCommits[0].turnId!;
    expect(world.voice.unifiedCommits[0].text).toBeUndefined();
    expect(world.voice.unifiedMutes.map((m) => m.muted)).toEqual([true, false]);

    world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId: sendTurnId, text: "What is the capital of France?", endOfTurn: true });
    world.voice.emitUnified?.({ sessionId, type: "llmDelta", turnId: sendTurnId, delta: "Paris." });
    world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: sendTurnId });
    world.voice.emitUnified?.({ sessionId, type: "audioEnd", turnId: sendTurnId });
    world.voice.emitUnified?.({ sessionId, type: "turnDone", turnId: sendTurnId, transcript: "What is the capital of France?", text: "Paris." });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
  });

  // spec/app/voice/index.md, "An active voice conversation may ask the shell to open Home or any admitted screen"; spec/app/voice/index.md, "When the owner finishes speaking, the microphone closes, and only then is the turn sent, once and automatically"
  it("routes view-open, search, and live-info voice utterances to the resident agent, cancels auto-committed view opens, and interrupts raced unified audio on transcript fallback", async () => {
    for (const phrase of [
      "show the clock view",
      "show me the clock",
      "go to settings",
      "bring up drive",
      "switch to home view",
      "web search weather",
      "search restaurants",
      "what time is it in Tokyo",
    ]) {
      expect(needsResidentAgent(phrase), phrase).toBe(true);
    }
    for (const general of [
      "What is the capital of France?",
      "Tell me a quick joke",
      "What is binary search?",
      "Why did the clock laugh?",
    ]) {
      expect(needsResidentAgent(general), general).toBe(false);
    }

    const { world, alpha, area, sessionId, armedTurnId } = await startArmedUnifiedComposer();

    world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId: armedTurnId, text: "show me the clock", endOfTurn: true, autoCommitted: true });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect(world.ask.said).toContain("show me the clock");
    expect(world.voice.unifiedCancels.some((entry) => entry.turnId === armedTurnId)).toBe(true);

    world.voice.emitUnified?.({ sessionId, type: "level", peak: 0.35 });
    await pressTalkKey("Enter");
    await untilCondition(area, () => world.voice.unifiedCommits.length === 1, () => world.voice.unifiedCommits);
    const racedTurnId = world.voice.unifiedCommits[0].turnId!;
    world.voice.emitUnified?.({ sessionId, type: "audioStart", turnId: racedTurnId });
    world.voice.emitUnified?.({ sessionId, type: "sttFinal", turnId: racedTurnId, text: "web search weather", endOfTurn: true });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 2 && s.turn === 3);
    expect(world.ask.said).toContain("web search weather");
    expect(world.voice.unifiedCancels.some((entry) => entry.turnId === racedTurnId)).toBe(true);
  });

  // spec/app/voice/index.md, "Automatic audio endpointing while listening commits what was captured at once without waiting for silence"
  it("preserves interimText as fallback transcript when a buffered-audio unified Send fails before audio starts", async () => {
    const { world, alpha, area, sessionId } = await startArmedUnifiedComposer();

    world.voice.emitUnified?.({ sessionId, type: "level", peak: 0.35 });
    world.voice.emitUnified?.({ sessionId, type: "sttInterim", text: "Remind me to buy milk" });
    await pressTalkKey("Enter");
    await untilCondition(area, () => world.voice.unifiedCommits.length === 1, () => world.voice.unifiedCommits);
    const failedTurnId = world.voice.unifiedCommits[0].turnId!;
    world.voice.emitUnified?.({ sessionId, type: "error", turnId: failedTurnId, code: "upstream_unavailable", message: "Unified stream dropped" });
    await drawnUntil(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.sent === 1 && s.turn === 2);
    expect(world.ask.said).toContain("Remind me to buy milk");
  });
});
