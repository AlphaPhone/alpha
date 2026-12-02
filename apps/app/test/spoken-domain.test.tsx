// @vitest-environment happy-dom
// spec/app/voice/index.md, "Story: Hold a spoken conversation"; spec/app/voice/dictation.md, "Story: Dictate instead of typing"
import { Effect, Layer, ManagedRuntime } from "effect";
import { describe, expect, it, onTestFinished } from "vitest";
import type * as Shell from "../gen/app__shell.effect.vibe";
import * as Voice from "../gen/app__voice.effect.vibe";
import type { VoiceBridge } from "../src/platform/voice.vibe";
import { together, untimed, whole } from "../src/runtime/reactor.vibe";
import { shell } from "../src/shell/shell.vibe";
import { normalizeSpokenDomains } from "../src/voice/spoken-domain.ts";
import { VoiceWords, voicing } from "../src/voice/voice.vibe";
import { scene, type Scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

type SpokenVoiceRuntime = ManagedRuntime.ManagedRuntime<
  Voice.Machine | VoiceWords | VoiceBridge | Shell.Machine,
  unknown
>;

function startVoiceRuntime(world: Scene): SpokenVoiceRuntime {
  localStorage.clear();
  const runtime = ManagedRuntime.make(Layer.provideMerge(whole(together(shell, voicing)), fakeWorld(world)));
  onTestFinished(async () => {
    await runtime.dispose();
    localStorage.clear();
  });
  return runtime;
}

async function waitForVoice(runtime: SpokenVoiceRuntime, predicate: (state: Voice.Voice) => boolean): Promise<Voice.Voice> {
  for (let i = 0; i < 400; i += 1) {
    const state = await runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
    if (predicate(state)) return state;
    await runtime.runPromise(Effect.yieldNow);
  }
  const last = await runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.get()));
  throw new Error(`Voice state did not settle: ${JSON.stringify(last)}`);
}

async function hearSpokenTurn(utterance: string, turnId: string): Promise<{ readonly heard: string | undefined; readonly said: string | undefined }> {
  const world = { ...scene(), phone: true, signedIn: false };
  const runtime = startVoiceRuntime(world);
  await waitForVoice(runtime, (s) => s.warmed);
  await runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send({ type: "permissionChanged", grant: "Granted" })));
  await runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send({ type: "startTalking", now: untimed })));
  await waitForVoice(runtime, (s) => s.phase === "Listening" && s.mic === "On");
  world.voice.emitLocal?.("liveCaptureTranscript", {
    captureId: world.voice.activeMicSession,
    final: { turnId, text: utterance, mode: "device" },
  });
  await waitForVoice(runtime, (s) => s.phase === "Thinking");
  const { memory } = await runtime.runPromise(VoiceWords);
  return { heard: memory.heardText?.text, said: memory.saidSnapshot()?.text };
}

async function dictateTranscript(raw: string): Promise<string> {
  const world = { ...scene(), phone: true, signedIn: false };
  world.voice.dictationTranscript = raw;
  const runtime = startVoiceRuntime(world);
  await waitForVoice(runtime, (s) => s.warmed);
  await runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send({ type: "permissionChanged", grant: "Granted" })));
  await runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send({ type: "openRecorder", target: "ComposerField" })));
  await waitForVoice(runtime, (s) => Voice.canStartRecording(s));
  await runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send({ type: "startRecording" })));
  await waitForVoice(runtime, (s) => s.recorder.stage === "Recording");
  await runtime.runPromise(Effect.flatMap(Voice.Machine, (m) => m.send({ type: "stopRecording", now: untimed })));
  await waitForVoice(runtime, (s) => s.recorder.stage === "Review");
  const { memory } = await runtime.runPromise(VoiceWords);
  return memory.dictatedText;
}

describe("normalizeSpokenDomains", () => {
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

  it("never mangles normal two-sentence prose, abbreviations, numbers, or app names", () => {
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
      "alphacompute.\nAI",
      "alphacompute.ai",
    ];
    for (const sample of unchanged) {
      expect(normalizeSpokenDomains(sample)).toBe(sample);
    }
  });
});

describe("Voice pipeline spoken-domain normalization", () => {
  it('normalizes split spoken domains in Talk final transcripts while keeping prose intact (spec/app/voice/index.md, "Story: Hold a spoken conversation")', async () => {
    const domain = await hearSpokenTurn("Can you open alphacompute. AI in the browser, please?", "t1");
    expect(domain).toEqual({
      heard: "Can you open alphacompute.ai in the browser, please?",
      said: "Can you open alphacompute.ai in the browser, please?",
    });

    const prose = await hearSpokenTurn("Good morning. AI is changing everything.", "t2");
    expect(prose).toEqual({
      heard: "Good morning. AI is changing everything.",
      said: "Good morning. AI is changing everything.",
    });
  });

  it('normalizes split spoken domains in Dictation recognition while preserving prose (spec/app/voice/dictation.md, "Story: Dictate instead of typing")', async () => {
    expect(await dictateTranscript("Visit example. com and alphacompute. AI")).toBe(
      "Visit example.com and alphacompute.ai",
    );
    expect(await dictateTranscript("I went home. A dog barked.")).toBe("I went home. A dog barked.");
  });
});
