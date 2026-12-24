// @vitest-environment happy-dom
// spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
import { Effect } from "effect";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import type { Mount } from "../src/areas.ts";
import assistant from "../src/assistant/index.tsx";
import { closeAll, drawn, later, open, press, underAct, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import type { HeardAt } from "./fakes/voice.ts";

underAct();
afterEach(closeAll);

const talkMounts: Mount[] = [{ at: "assistant", load: () => import("../src/assistant/index.tsx") }];

const STORY = "Once there was a lighthouse.";

/** Talk on the phone's own recognizer, listening for the owner's first turn. */
async function talking() {
  const world = { ...scene(), phone: true, signedIn: false };
  const { alpha } = await open(world, talkMounts);
  const area = assistant.runtime(alpha);
  await until(alpha, area, Conversation, (s) => s.ready && s.observing);
  await until(alpha, area, Voice.Machine, (s) => s.warmed);
  await press("Talk");
  await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && !s.network);
  const hear = {
    soFar: (text: string, at?: HeardAt) => world.voice.hearSoFar?.(text, at),
    final: (text: string, at?: HeardAt) => world.voice.hearFinal?.(text, at),
  };
  const settle = async () => {
    for (let i = 0; i < 20; i += 1) await drawn(() => area.runPromise(Effect.yieldNow));
  };
  const voice = () => area.runPromise(Effect.flatMap(Voice.Machine, (machine) => machine.get()));
  return { world, alpha, area, hear, settle, voice };
}

/** Alpha saying its whole `reply` aloud, still playing, with the owner's microphone open over it. */
async function speaking(reply = STORY) {
  const talk = await talking();
  const { world, alpha, area, hear } = talk;
  const playing = Promise.withResolvers<void>();
  world.voice.playbackHold = () => playing.promise;
  world.ask.nextReplyChunks = [reply];
  hear.final("Tell me a story");
  await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.replied);
  return { ...talk, playing, hushed: world.voice.hushCalls };
}

type TalkHandle = Awaited<ReturnType<typeof talking>>;
type SpeakingHandle = Awaited<ReturnType<typeof speaking>>;

function appendedReply(world: TalkHandle["world"], holds: (sentence: number) => boolean) {
  world.voice.appendToLastPlayback = true;
  const playing = Promise.withResolvers<void>();
  world.voice.playbackHold = () => playing.promise;
  const held = Promise.withResolvers<void>();
  let synthesized = 0;
  world.voice.synthesisGate = () => (holds(++synthesized) ? held.promise : Promise.resolve());
  return { playing, held, synthesized: () => synthesized };
}

async function expectNextTurn(
  { world, alpha, area, hear }: Pick<TalkHandle, "world" | "alpha" | "area" | "hear">,
  spoken: string,
  expected = spoken,
  at?: HeardAt,
) {
  world.ask.nextReplyChunks = ["It is noon."];
  hear.final(spoken, at);
  await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
  expect(world.ask.said).toEqual(["Tell me a story", expected]);
}

async function expectUninterruptedReply(
  { world, alpha, area, settle, voice, playing, hushed }: SpeakingHandle,
  requireQuietHeard = false,
) {
  await settle();
  expect([(await voice()).phase, world.voice.hushCalls - hushed, world.ask.said]).toEqual(["Speaking", 0, ["Tell me a story"]]);

  playing.resolve();
  await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 1 && (!requireQuietHeard || !s.heard));
  expect(world.ask.said).toEqual(["Tell me a story"]);
}

async function expectInterruptedAndSent(
  talk: SpeakingHandle,
  partial: string,
  spoken: string,
  expected = spoken,
  at?: HeardAt,
) {
  talk.hear.soFar(partial, at);
  await until(talk.alpha, talk.area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
  talk.playing.resolve();
  await expectNextTurn(talk, spoken, expected, at);
}

describe("Talk on the phone's own recognizer (spec/app/voice/index.md, \"Story: Hold a spoken conversation\")", () => {
  it("hushes Alpha when the owner speaks over its reply, and takes what they said as the next turn", async () => {
    const talk = await talking();
    const { world, alpha, area, hear } = talk;
    expect(world.voice.liveCaptureBargeIn).toEqual([{ bargeIn: true, bargeInMs: 288 }]);

    world.ask.acknowledgment = "Let me think of one.";
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = [STORY];
    hear.final("Tell me a story");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.queued > 0);
    const hushed = world.voice.hushCalls;

    // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
    hear.soFar("wait");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    expect(world.voice.hushCalls).toBeGreaterThan(hushed);

    world.ask.holdAfterTools = false;
    world.ask.acknowledgment = undefined;
    for (const release of [...world.ask.turns.values()]) release();
    await expectNextTurn(talk, "What time is it");
  });
});

describe("Interrupting Alpha with admitted speech (spec/app/voice/index.md, \"Only admitted speech interrupts Alpha's thinking or spoken reply\")", () => {
  it("never stops Alpha for a sound without words or one or two stray words, and the reply ends by itself", async () => {
    const talk = await speaking();
    const { hear } = talk;
    for (const sound of ["", "[Music]", "(coughs)", "♪ ♪"]) hear.soFar(sound);
    hear.final("(laughs)");
    hear.soFar("Yeah.");
    hear.final("Yeah.");
    hear.final("Oh");
    hear.soFar("And very", { turnId: "knock" });
    hear.final("I can", { turnId: "knock" });
    hear.final("That's what", { turnId: "room", levelDbfs: -50 });
    await expectUninterruptedReply(talk, true);
  });

  it("never stops Alpha for its own echo, nor takes it as a turn", async () => {
    const talk = await speaking();
    const { hear } = talk;
    hear.soFar("lighthouse", { turnId: "echo-word" });
    hear.soFar("Once there was a lighthouse", { turnId: "echo" });
    hear.final("Once there was a lighthouse", { turnId: "echo" });
    await expectUninterruptedReply(talk);
  });

  it("hushes Alpha as soon as the owner's words are heard over it, before their final, and sends only the owner's words of that segment", async () => {
    const talk = await speaking();
    const { world, alpha, area, hear, playing, hushed } = talk;
    hear.soFar("wait what", { turnId: "owner" });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    expect([world.voice.hushCalls > hushed, world.ask.said]).toEqual([true, ["Tell me a story"]]);
    playing.resolve();
    await expectNextTurn(talk, "once there was wait what time is it", "wait what time is it", { turnId: "owner" });
  });

  it("silences the whole reply when the owner interrupts it, though its newest sentence still waits to be spoken", async () => {
    const talk = await talking();
    const { world, alpha, area, hear } = talk;
    const { playing, held: queued, synthesized } = appendedReply(world, (sentence) => sentence > 3);
    world.ask.nextReplyChunks = [MAREN];
    hear.final("Tell me a story");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.replied);
    await drawn(() => vi.waitFor(() => expect(synthesized()).toBeGreaterThan(3)));
    expect(world.voice.sounding.size).toBe(1);

    hear.soFar("wait what", { turnId: "owner" });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    expect(world.voice.sounding.size).toBe(0);
    queued.resolve();
    playing.resolve();
    await expectNextTurn(talk, "Wait, what time is it?", "Wait, what time is it?", { turnId: "owner" });
  });

  it("weighs each segment's final against what Alpha sounded when that segment began, though the next segment has begun", async () => {
    const talk = await talking();
    const { world, alpha, area, hear } = talk;
    world.voice.appendToLastPlayback = true;
    const segments: Array<() => void> = [];
    world.voice.segmentStartGate = () => new Promise<void>((resolve) => segments.push(resolve));
    const playing = Promise.withResolvers<void>();
    world.voice.playbackHold = () => playing.promise;
    world.ask.nextReplyChunks = ["I found three emails from Dana this morning about the trip. The first one asks about the budget. The second one is about the hotel. The third one is about the flights."];
    hear.final("Tell me a story");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.replied);
    await drawn(() => vi.waitFor(() => expect(segments.length).toBe(3)));
    const vadStart = () => world.voice.emitLocal?.("liveCaptureFrames", { captureId: world.voice.activeMicSession, vad: [{ type: "speech-start" }] });
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      vadStart();
      for (const sounds of segments) {
        vi.setSystemTime(Date.now() + 4000);
        sounds();
        await drawn(() => Promise.resolve());
      }
      vi.setSystemTime(Date.now() + 300);
      vadStart();
      hear.final("I found three emails from Dana this morning about the trip. The first one asks about the budget.", { turnId: "echo" });
      await expectUninterruptedReply({ ...talk, playing, hushed: world.voice.hushCalls });
    } finally {
      vi.useRealTimers();
    }
  });

  it("keeps a reply's later sentences as Alpha's own after its first has played thirty seconds", async () => {
    const talk = await talking();
    const { world, alpha, area, hear } = talk;
    const { playing, held: late, synthesized } = appendedReply(world, (sentence) => sentence === 3);
    world.ask.nextReplyChunks = ["Here is your summary. The first email is from Dana. The second email is from your landlord about the lease renewal."];
    hear.final("Tell me a story");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.replied);
    await drawn(() => vi.waitFor(() => expect(synthesized()).toBe(3)));
    await later(alpha, 31_000);
    late.resolve();
    await drawn(() => Promise.resolve());
    hear.soFar("from your landlord about the lease", { turnId: "echo" });
    await expectUninterruptedReply({ ...talk, playing, hushed: world.voice.hushCalls });
  });

  it("weighs the owner's word only against what Alpha is sounding, never a sentence still queued", async () => {
    const talk = await talking();
    const { world, alpha, area, hear } = talk;
    world.voice.appendToLastPlayback = true;
    world.voice.segmentStartGate = () => new Promise<void>(() => undefined);
    const playing = Promise.withResolvers<void>();
    world.voice.playbackHold = () => playing.promise;
    world.ask.nextReplyChunks = [MAREN];
    hear.final("Tell me a story");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.replied);
    await drawn(() => vi.waitFor(() => expect(world.voice.spoken.length).toBeGreaterThan(1)));

    hear.soFar("No.", { turnId: "owner" });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    playing.resolve();
    await expectNextTurn(talk, "No", "No", { turnId: "owner" });
  });

  it("takes a lone word that opens Alpha's reply as its echo only while that reply has just begun", async () => {
    const talk = await speaking("No problem. Once there was a lighthouse on a rocky coast.");
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      vi.setSystemTime(Date.now() + 5000);
      talk.world.ask.nextReplyChunks = ["It is noon."];
      talk.hear.final("No");
      await until(talk.alpha, talk.area, Voice.Machine, (s) => s.sent === 2);
      talk.playing.resolve();
      await until(talk.alpha, talk.area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
      expect([talk.world.voice.hushCalls > talk.hushed, talk.world.ask.said]).toEqual([true, ["Tell me a story", "No"]]);
    } finally {
      vi.useRealTimers();
    }
  });

  it("sends the owner's words that repeat what Alpha said sentences ago", async () => {
    const talk = await talking();
    const { world, alpha, area, hear } = talk;
    world.voice.appendToLastPlayback = true;
    const segments = Promise.withResolvers<void>();
    world.voice.segmentStartGate = () => segments.promise;
    const playing = Promise.withResolvers<void>();
    world.voice.playbackHold = () => playing.promise;
    world.ask.nextReplyChunks = ["I will set an alarm for seven. It rings in the kitchen. The kitchen is on the first floor."];
    hear.final("Tell me a story");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.replied);
    await drawn(() => vi.waitFor(() => expect(world.voice.spoken.length).toBe(3)));
    vi.useFakeTimers({ toFake: ["Date"] });
    try {
      vi.setSystemTime(Date.now() + 5000);
      segments.resolve();
      await drawn(() => Promise.resolve());
      vi.setSystemTime(Date.now() + 1000);
      world.voice.emitLocal?.("liveCaptureFrames", { captureId: world.voice.activeMicSession, vad: [{ type: "speech-start" }] });
      await expectInterruptedAndSent({ ...talk, playing, hushed: world.voice.hushCalls }, "set an alarm for eight", "Set an alarm for eight.", "Set an alarm for eight.", { turnId: "owner" });
    } finally {
      vi.useRealTimers();
    }
  });

  it("takes Alpha's stray word off the owner's words that interrupted it", async () => {
    const talk = await speaking("Captain Reyes climbed the stairs of the lighthouse.");
    await expectInterruptedAndSent(talk, "captain wait", "Captain Wait, what time? Is it?", "Wait, what time? Is it?", { turnId: "owner" });
  });

  it("interrupts on a word that asks Alpha to stop after another word", async () => {
    const talk = await speaking();
    await expectInterruptedAndSent(talk, "okay stop", "Okay, stop.", "Okay, stop.", { turnId: "owner", levelDbfs: -44 });
  });

  it("keeps the owner's own words that start as Alpha's did", async () => {
    const talk = await speaking("Do you want me to add it to your calendar? I can also set a reminder.");
    await expectInterruptedAndSent(talk, "do you know", "Do you know the time?");
  });

  it("interrupts on a short word heard only whole, when its final arrives", async () => {
    const { world, alpha, area, hear, playing, hushed } = await speaking();
    world.ask.nextReplyChunks = ["Stopped."];
    hear.final("Stop");
    await until(alpha, area, Voice.Machine, (s) => s.sent === 2);
    playing.resolve();
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
    expect([world.voice.hushCalls > hushed, world.ask.said]).toEqual([true, ["Tell me a story", "Stop"]]);
  });

  it("stops Alpha speaking for a filler, but never sends it nor a stray word heard after it, and the owner's next words are the turn", async () => {
    const talk = await speaking();
    const { world, alpha, area, hear, settle, playing, hushed } = talk;
    hear.soFar("um", { turnId: "filler", levelDbfs: -44 });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && !s.heard);
    expect(world.voice.hushCalls).toBeGreaterThan(hushed);
    playing.resolve();

    hear.final("Um, yeah.", { turnId: "filler" });
    await settle();
    expect(world.ask.said).toEqual(["Tell me a story"]);

    // spec/app/voice/index.md, "Story: Hold a spoken conversation": on iOS the engine closes the capture at each final and quiet end, and Alpha still hears what comes next.
    const host = (globalThis as { Capacitor?: { __alphaIOS?: boolean } }).Capacitor ??= {};
    host.__alphaIOS = true;
    onTestFinished(() => { delete host.__alphaIOS; });
    const capture = world.voice.activeMicSession;
    for (const closes of [
      () => hear.final("Um."),
      () => world.voice.emitLocal?.("liveCaptureEnded", { captureId: capture }),
    ]) {
      await drawn(() => { closes(); world.voice.activeMicSession = undefined; });
      await drawn(() => vi.waitFor(() => expect(world.voice.activeMicSession).toBe(capture)));
    }

    await expectNextTurn(talk, "What time is it");
  });

async function thinkingStory() {
  const talk = await talking();
  const { world, alpha, area, hear } = talk;
  const captures = world.voice.startLiveCaptureCalls;
  world.ask.holdAfterTools = true;
  world.ask.nextReplyChunks = [STORY];
  hear.final("Tell me a story");
  await until(alpha, area, Voice.Machine, (s) => s.phase === "Thinking" && s.mic === "On");
  await drawn(() => vi.waitFor(() => expect(world.ask.turns.size).toBe(1)));
  return { ...talk, captures };
}

  it("listens while Alpha thinks: a filler keeps the reply, and the owner's words give it up and start the next turn", async () => {
    const { world, alpha, area, hear, settle, voice, captures } = await thinkingStory();
    expect(world.voice.startLiveCaptureCalls - captures).toBe(1);

    hear.final("Hmm.");
    await settle();
    expect([(await voice()).phase, world.ask.turns.size, world.ask.said]).toEqual(["Thinking", 1, ["Tell me a story"]]);

    world.ask.nextReplyChunks = ["It is noon."];
    hear.final("Actually, what time is it", { levelDbfs: -39 });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
    expect([world.ask.said, world.voice.spoken.map((one) => one.text)]).toEqual([["Tell me a story", "Actually, what time is it"], ["It is noon."]]);
  });

  it("stops Alpha for the owner's words over it however quietly the phone hears them, as the Pixel heard \"Wait, what time is it?\" at -46 dBFS", async () => {
    const talk = await speaking();
    await expectInterruptedAndSent(talk, "wait what time", "Wait, what time is it?", "Wait, what time is it?", { turnId: "owner", levelDbfs: -46 });
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("immediately hushes Alpha and opens the next turn on sustained voice onset (VoiceDetected) while Speaking before any transcript arrives", async () => {
    const talk = await speaking();
    const { world, alpha, area, playing, hushed } = talk;
    expect(world.voice.sounding.size).toBe(1);

    world.voice.emitLocal?.("liveCaptureBargeIn", { captureId: world.voice.activeMicSession, reason: "voiceOnset", level: 0.35, atMs: Date.now() });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    expect([world.voice.hushCalls > hushed, world.voice.sounding.size, world.ask.said]).toEqual([true, 0, ["Tell me a story"]]);

    playing.resolve();
    await expectNextTurn(talk, "Wait, what time is it?");
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("immediately aborts Alpha while Thinking on sustained voice onset (VoiceDetected) and accepts the interrupting utterance", async () => {
    const talk = await thinkingStory();
    const { world, alpha, area } = talk;

    world.voice.emitLocal?.("liveCaptureBargeIn", { captureId: world.voice.activeMicSession, reason: "voiceOnset", level: 0.35, atMs: Date.now() });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    await drawn(() => vi.waitFor(() => expect(world.ask.turns.size).toBe(0)));

    world.ask.holdAfterTools = false;
    await expectNextTurn(talk, "Actually, what time is it?");
  });

  // spec/app/voice/index.md, "Only admitted speech interrupts Alpha's thinking or spoken reply"
  it("handles rapid multi-turn barge-in cascade cleanly across Turn 1, Turn 2, and Turn 3 without cross-talk", async () => {
    const talk = await speaking();
    const { world, alpha, area, hear, playing } = talk;
    const hushed1 = world.voice.hushCalls;

    world.voice.emitLocal?.("liveCaptureBargeIn", { captureId: world.voice.activeMicSession, reason: "voiceOnset", level: 0.4, atMs: Date.now() });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    expect(world.voice.hushCalls).toBeGreaterThan(hushed1);
    playing.resolve();

    const playing2 = Promise.withResolvers<void>();
    world.voice.playbackHold = () => playing2.promise;
    world.ask.nextReplyChunks = ["Second long reply about the harbor."];
    hear.final("Wait, tell me about the harbor");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.sent === 2);
    const hushed2 = world.voice.hushCalls;

    world.voice.emitLocal?.("liveCaptureBargeIn", { captureId: world.voice.activeMicSession, reason: "voiceOnset", level: 0.42, atMs: Date.now() });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    expect(world.voice.hushCalls).toBeGreaterThan(hushed2);
    playing2.resolve();
    world.voice.playbackHold = undefined;

    world.ask.nextReplyChunks = ["It is three o'clock."];
    hear.final("Never mind, what time is it");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 3 && s.mic === "On");
    expect(world.ask.said).toEqual(["Tell me a story", "Wait, tell me about the harbor", "Never mind, what time is it"]);
  });
});

const ELIAS = [
  "There was a lighthouse keeper named Elias who had tended the same rocky tower for thirty-one years, long after the light had been automated and no one truly needed him anymore.",
  "Every evening he climbed the one hundred and twelve iron steps to the lamp room, polished the great lens until it blazed, and lit the wick by hand out of pure habit.",
  "The sea around the island was called the Grinding Teeth, because the waves broke against the black rocks with a sound like something chewing on bone.",
  "Elias kept a logbook in which he recorded the weather, the ships that passed, and the names of the gulls that nested on the gallery rail.",
  "One winter a storm swallowed the supply boat whole, and Elias was left alone with his tinned food, his oil, and a radio that crackled with nothing but static.",
].join(" ");

const MAREN = [
  "There was a lighthouse keeper named Maren who arrived on the island in the spring of 1962, a young widow with a baby on her hip and a letter of appointment in her coat pocket.",
  "The previous keeper had vanished one foggy morning, his boots still by the door and his tea still warm, and no one ever found out where he went.",
  "Maren did not ask about him; she simply took over his rounds, his logbook, and his habit of leaving a single candle burning in the window for anyone who might be lost.",
  "The baby, a girl she called Wren, grew up climbing the spiral stairs before she could walk properly, and the gulls seemed to trust her the way they had trusted no one else.",
  "In the autumn of 1974, a fishing trawler ran aground on the southern rocks, and Maren rowed out alone in a storm to guide the crew to safety, losing two of her fingers to the cold in the process.",
].join(" ");

/** One answer of the phone's recognizer as the Pixel recorded it on build 832: so far or final, its words, its segment and its level. */
type Recorded = readonly ["soFar" | "final", string, string, number];

/** The owner's words spoken from the voice QA harness's speaker over Alpha's story, as the Pixel's recognizer heard them, each trial with what must be sent. */
const OWNER_OVER_ALPHA: ReadonlyArray<{ readonly trial: string; readonly reply: string; readonly heard: readonly Recorded[]; readonly sent: string }> = [
  { trial: "832-case2 case 2 rep 1", reply: ELIAS, heard: [["soFar", "Great.", "a", -45], ["final", "Wait, what time is it?", "a", -46]], sent: "Wait, what time is it?" },
  { trial: "832-levels case 2 rep 0", reply: MAREN, heard: [["soFar", "So", "a", -43], ["final", "So we", "a", -44], ["final", "Wait, what time is it?", "b", -46]], sent: "Wait, what time is it?" },
  { trial: "832-levels case 2 rep 1", reply: MAREN, heard: [["final", "Wait, what time is", "b", -42.5]], sent: "Wait, what time is" },
  { trial: "832-levels case 3 rep 0 stop", reply: MAREN, heard: [["final", "No.", "a", -42]], sent: "No." },
  { trial: "832-levels case 3 rep 1 wait", reply: MAREN, heard: [["soFar", "Wait.", "a", -40], ["final", "Wait", "a", -41.5]], sent: "Wait" },
  { trial: "832-levels case 3 rep 1 no", reply: MAREN, heard: [["soFar", "No.", "a", -26], ["final", "No", "a", -28.5]], sent: "No" },
];

/** What the Pixel's recognizer wrote over Alpha's story when no one spoke to the phone: empty segments, stray words and pairs. */
const NOT_THE_OWNER: readonly Recorded[] = [
  ["soFar", "", "a", -37.5], ["soFar", "", "a", -39.5], ["final", "", "a", -45.5],
  ["soFar", "Yeah.", "b", -44.5], ["final", "Yeah.", "b", -44.5],
  ["soFar", "", "c", -50], ["final", "And", "c", -51],
  ["soFar", "Yeah, so", "d", -37.5], ["final", "Yeah, okay.", "d", -39],
  ["final", "Might", "e", -45.5],
  ["soFar", "Shall we", "f", -43.5], ["final", "Shall we?", "f", -45],
  ["final", "But", "g", -48.5],
  ["final", "That's what", "h", -50.5],
];

function replay({ hear }: TalkHandle, trial: string, heard: readonly Recorded[]) {
  for (const [kind, text, segment, levelDbfs] of heard) hear[kind](text, { turnId: `${trial} ${segment}`, levelDbfs });
}

describe("Alpha's story heard over by the Pixel on build 832, replayed (spec/app/voice/index.md, \"Only admitted speech interrupts Alpha's thinking or spoken reply\")", () => {
  for (const { trial, reply, heard, sent } of OWNER_OVER_ALPHA) {
    it(`hushes Alpha and sends the owner's words of ${trial}`, async () => {
      const talk = await speaking(reply);
      const { world, alpha, area, playing, hushed } = talk;
      world.ask.nextReplyChunks = ["It is noon."];
      replay(talk, trial, heard);
      await until(alpha, area, Voice.Machine, (s) => s.sent === 2);
      playing.resolve();
      await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
      expect([world.voice.hushCalls > hushed, world.ask.said]).toEqual([true, ["Tell me a story", sent]]);
    });
  }

  it("keeps Alpha speaking through every empty segment, stray word and pair the Pixel heard with no one speaking to it", async () => {
    const talk = await speaking(MAREN);
    replay(talk, "room", NOT_THE_OWNER);
    await expectUninterruptedReply(talk, true);
  });
});

