// @vitest-environment happy-dom
// spec/app/voice/index.md, "Only the owner's words interrupt Alpha, thinking or speaking; a sound without words, a voice far from the phone, or Alpha's own voice never does"
import { Effect } from "effect";
import { afterEach, describe, expect, it, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import type { Mount } from "../src/areas.ts";
import assistant from "../src/assistant/index.tsx";
import { closeAll, drawn, open, press, underAct, until } from "./alpha.tsx";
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

describe("Talk on the phone's own recognizer (spec/app/voice/index.md, \"Story: Hold a spoken conversation\")", () => {
  it("hushes Alpha when the owner speaks over its reply, and takes what they said as the next turn, as v119's on-device open mic did", async () => {
    const { world, alpha, area, hear } = await talking();
    expect(world.voice.liveCaptureBargeIn).toEqual([{ bargeIn: true, bargeInMs: 288 }]);

    world.ask.acknowledgment = "Let me think of one.";
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = [STORY];
    hear.final("Tell me a story");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Speaking" && s.mic === "On" && s.queued > 0);
    const hushed = world.voice.hushCalls;

    // spec/app/voice/index.md, "Only the owner's words interrupt Alpha, thinking or speaking; a sound without words, a voice far from the phone, or Alpha's own voice never does": the recognizer hears the owner's words over Alpha (45f6bed30 prototype/voice-adapter.ts:885-889), and Alpha stops speaking at once.
    hear.soFar("wait");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    expect(world.voice.hushCalls).toBeGreaterThan(hushed);

    world.ask.holdAfterTools = false;
    world.ask.acknowledgment = undefined;
    for (const release of [...world.ask.turns.values()]) release();
    world.ask.nextReplyChunks = ["It is noon."];
    hear.final("What time is it");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
    expect(world.ask.said).toEqual(["Tell me a story", "What time is it"]);
  });
});

describe("Only the owner's words interrupt Alpha (spec/app/voice/index.md, \"Only the owner's words interrupt Alpha, thinking or speaking; a sound without words, a voice far from the phone, or Alpha's own voice never does\")", () => {
  it("never stops Alpha for a sound without words or one or two stray words, and the reply ends by itself", async () => {
    const { world, alpha, area, hear, settle, voice, playing, hushed } = await speaking();
    for (const sound of ["", "[Music]", "(coughs)", "♪ ♪"]) hear.soFar(sound);
    hear.final("(laughs)");
    hear.soFar("Yeah.");
    hear.final("Yeah.");
    hear.final("Oh");
    hear.soFar("And very", { turnId: "knock" });
    hear.final("I can", { turnId: "knock" });
    await settle();
    expect([(await voice()).phase, world.voice.hushCalls - hushed, world.ask.said]).toEqual(["Speaking", 0, ["Tell me a story"]]);

    playing.resolve();
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 1 && !s.heard);
    expect(world.ask.said).toEqual(["Tell me a story"]);
  });

  it("never stops Alpha for its own echo, nor takes it as a turn", async () => {
    const { world, alpha, area, hear, settle, voice, playing, hushed } = await speaking();
    hear.soFar("Once there was a lighthouse", { turnId: "echo" });
    hear.final("Once there was a lighthouse", { turnId: "echo" });
    await settle();
    expect([(await voice()).phase, world.voice.hushCalls - hushed, world.ask.said]).toEqual(["Speaking", 0, ["Tell me a story"]]);

    playing.resolve();
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 1);
    expect(world.ask.said).toEqual(["Tell me a story"]);
  });

  it("hushes Alpha as soon as the owner's words are heard over it, before their final, and sends only the owner's words of that segment", async () => {
    const { world, alpha, area, hear, playing, hushed } = await speaking();
    hear.soFar("wait what", { turnId: "owner" });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    expect([world.voice.hushCalls > hushed, world.ask.said]).toEqual([true, ["Tell me a story"]]);
    playing.resolve();

    world.ask.nextReplyChunks = ["It is noon."];
    hear.final("once there was wait what time is it", { turnId: "owner" });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
    expect(world.ask.said).toEqual(["Tell me a story", "wait what time is it"]);
  });

  it("takes Alpha's stray word off the owner's words that interrupted it", async () => {
    const { world, alpha, area, hear, playing } = await speaking("Captain Reyes climbed the stairs of the lighthouse.");
    hear.soFar("captain wait", { turnId: "owner" });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    playing.resolve();

    world.ask.nextReplyChunks = ["It is noon."];
    hear.final("Captain Wait, what time? Is it?", { turnId: "owner" });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
    expect(world.ask.said).toEqual(["Tell me a story", "Wait, what time? Is it?"]);
  });

  it("keeps the owner's own words that start as Alpha's did", async () => {
    const { world, alpha, area, hear, playing } = await speaking("Do you want me to add it to your calendar? I can also set a reminder.");
    hear.soFar("do you know");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && s.heard);
    playing.resolve();

    world.ask.nextReplyChunks = ["It is noon."];
    hear.final("Do you know the time?");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
    expect(world.ask.said).toEqual(["Tell me a story", "Do you know the time?"]);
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
    const { world, alpha, area, hear, settle, playing, hushed } = await speaking();
    hear.soFar("um", { turnId: "filler" });
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.mic === "On" && !s.heard);
    expect(world.voice.hushCalls).toBeGreaterThan(hushed);
    playing.resolve();

    hear.final("Um, yeah.", { turnId: "filler" });
    await settle();
    expect(world.ask.said).toEqual(["Tell me a story"]);

    world.ask.nextReplyChunks = ["It is noon."];
    hear.final("What time is it");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
    expect(world.ask.said).toEqual(["Tell me a story", "What time is it"]);
  });

  it("listens while Alpha thinks: a filler keeps the reply, and the owner's words give it up and start the next turn", async () => {
    const { world, alpha, area, hear, settle, voice } = await talking();
    const captures = world.voice.startLiveCaptureCalls;
    world.ask.holdAfterTools = true;
    world.ask.nextReplyChunks = [STORY];
    hear.final("Tell me a story");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Thinking" && s.mic === "On");
    await drawn(() => vi.waitFor(() => expect(world.ask.turns.size).toBe(1)));
    expect(world.voice.startLiveCaptureCalls - captures).toBe(1);

    hear.final("Hmm.");
    await settle();
    expect([(await voice()).phase, world.ask.turns.size, world.ask.said]).toEqual(["Thinking", 1, ["Tell me a story"]]);

    world.ask.nextReplyChunks = ["It is noon."];
    hear.final("Actually, what time is it");
    await until(alpha, area, Voice.Machine, (s) => s.phase === "Listening" && s.sent === 2);
    expect([world.ask.said, world.voice.spoken.map((one) => one.text)]).toEqual([["Tell me a story", "Actually, what time is it"], ["It is noon."]]);
  });

  it("does not stop Alpha for words heard far from the phone", async () => {
    const { world, hear, settle, voice, hushed } = await speaking();
    hear.soFar("and now the weather", { turnId: "television", levelDbfs: -55 });
    hear.final("And now the weather.", { turnId: "television", levelDbfs: -55 });
    await settle();
    expect([(await voice()).phase, world.voice.hushCalls - hushed, world.ask.said]).toEqual(["Speaking", 0, ["Tell me a story"]]);
  });
});
