import fs from "node:fs";
import path from "node:path";
import { sleepMs } from "../../lib/sleep.ts";
import { type Adb, ALPHA_PACKAGE, versionCode } from "./device-adb.ts";
import type { Page } from "./device-page.ts";
import { endTalk, startTalk, type Talker } from "./device-talk.ts";
import type { Expect, Placement, PromptKind, ThenStimulus, VerdictKind, VoiceCase, VoiceTrial } from "./voice-cases.ts";
import { PROMPTS, ruleOf } from "./voice-cases.ts";
import { type PhoneZone, readPlayback } from "./voice-dumpsys.ts";
import { type HeardOnHost, heardOnHost, type HostAudio } from "./voice-host-audio.ts";
import { grade, gradePair, type Observation, observe, phaseFor, type Route, type Signal, signalsOf, talkEndedBetween, type TrialWindow, type Verdict } from "./voice-oracles.ts";
import type { VoiceRecord, VoiceRecorder } from "./voice-recorder.ts";
import { makeStimulus, type Stimulus, type StimulusPlaces } from "./voice-stimuli.ts";

/** Everything one run of the voice lever holds while it drives the phone. */
export interface VoiceSession {
  readonly adb: Adb;
  readonly page: Page;
  readonly recorder: VoiceRecorder;
  readonly host: HostAudio;
  readonly places: StimulusPlaces;
  readonly zone: PhoneZone;
  readonly random: () => number;
  readonly outDir: string;
  readonly keepAudio: boolean;
  readonly log: (line: string) => void;
  readonly pid: string;
  readonly alphaVersion: string;
  /** Aborted when the owner interrupts the run, so every wait of it ends and the run's cleanup can end Talk. */
  readonly signal: AbortSignal;
}

/** The run stopped because the phone, its app or its page is no longer the one the run began with. */
export class VoiceRunStopped extends Error {}

/** One trial's result in the report. */
export interface TrialResult {
  readonly caseId: string;
  readonly rep: number;
  readonly stimulus: string;
  readonly kind: string;
  readonly placement: Placement;
  readonly expect: Expect;
  readonly verdictKind: VerdictKind;
  /** The recognizer whose own rule graded this trial, where the case holds that recognizer to another rule than the rest. */
  readonly heldOn?: Route;
  readonly script?: string;
  readonly window: TrialWindow | undefined;
  readonly heard: HeardOnHost | undefined;
  readonly observation: Observation | undefined;
  readonly verdict: Verdict;
  /** The second stimulus of a paired trial, played in the same session; `verdict` above grades both. */
  readonly then?: { readonly stimulus: string; readonly script?: string; readonly window: TrialWindow; readonly heard: HeardOnHost | undefined; readonly observation: Observation; readonly verdict: Verdict };
}

/** A seeded generator of numbers in 0..1 (mulberry32), so a run's jitter can be replayed. */
export function seeded(seed: number): () => number {
  let state = seed >>> 0;
  return () => {
    state = (state + 0x6d2b79f5) >>> 0;
    let mixed = Math.imul(state ^ (state >>> 15), 1 | state);
    mixed = (mixed + Math.imul(mixed ^ (mixed >>> 7), 61 | mixed)) ^ mixed;
    return ((mixed ^ (mixed >>> 14)) >>> 0) / 4294967296;
  };
}

const SETTLE_TURN_MS = 9000;
const SETTLE_QUIET_MS = 6000;
const REPLY_WAIT_MS = 45_000;
const DEFAULT_DELAY_MS = 60;
const ESCAPE_TALK_MS = 20_000;

const pause = (session: VoiceSession, ms: number) => sleepMs(ms, { signal: session.signal });
const talker = (session: VoiceSession): Talker => ({ adb: session.adb, look: () => session.page.look("", []) });
const signals = (session: VoiceSession): readonly Signal[] => signalsOf(session.recorder.records());

/** Talk's phase as the recorder last saw it. */
export function phaseNow(recorder: Pick<VoiceRecorder, "records">): string {
  return recorder.records().findLast((one) => one.kind === "phase")?.name ?? "Off";
}

const isPhase = (wanted: readonly string[]) => (one: VoiceRecord) => one.kind === "phase" && wanted.includes(one.name);
const isSignal = (kind: Signal["kind"]) => (one: VoiceRecord) => signalsOf([one]).some((signal) => signal.kind === kind);
/** A sentence of Alpha's starting: its audio, or on the phone's own speech, whose page hears no segment start, the sentence being handed to synthesis. */
const isSentenceStart = (one: VoiceRecord) => isSignal("audioStart")(one) || isSignal("say")(one);

/** Stops the run when the app restarted, another build was installed, or the page's socket closed. */
export async function checkPhone(session: VoiceSession): Promise<void> {
  if (!session.page.open()) throw new VoiceRunStopped("the WebView debugging socket closed");
  const pid = (await session.adb.shell(`pidof ${ALPHA_PACKAGE}`)).trim().split(/\s+/)[0] ?? "";
  if (pid !== session.pid) throw new VoiceRunStopped(`Alpha restarted (pid ${session.pid} became ${pid || "none"})`);
  const version = await versionCode(session.adb, ALPHA_PACKAGE);
  if (version !== session.alphaVersion) throw new VoiceRunStopped(`another build was installed (${session.alphaVersion} became ${version})`);
}

/** Ends Talk if it is on, starts it again, and waits until it listens; three tries, since a failed speech route can leave Home without its Talk button for a moment. */
export async function restartTalk(session: VoiceSession): Promise<void> {
  let why = "";
  for (let attempt = 0; attempt < 3; attempt += 1) {
    session.signal.throwIfAborted();
    if (phaseNow(session.recorder) !== "Off") await endTalk(talker(session));
    session.signal.throwIfAborted();
    const state = await startTalk(talker(session)).catch((error: unknown) => (error instanceof Error ? error.message : String(error)));
    if (typeof state !== "string" && state.voice === "Listening") {
      await pause(session, 1200);
      return;
    }
    why = typeof state === "string" ? state : `Talk shows ${state.voice || "nothing"}`;
    session.log(`[voice] Talk did not start listening: ${why}`);
    await pause(session, 4000);
  }
  throw new VoiceRunStopped(`Talk did not start listening three times: ${why}`);
}

/** Plays `stimulus` from this machine's speakers while recording its microphone, a recording kept only with --keep-audio; the phone time its sound and words began. */
async function play(session: VoiceSession, stimulus: Stimulus, label: string): Promise<{ readonly onsetMs: number; readonly wordsAtMs: number | undefined; readonly heard: HeardOnHost | undefined }> {
  fs.mkdirSync(path.join(session.outDir, "audio"), { recursive: true });
  const recording = session.host.record(path.join(session.outDir, "audio", `${label}.wav`));
  try {
    const played = await (async () => {
      await pause(session, 150);
      const playing = await session.host.play(stimulus.file, session.signal);
      await pause(session, 300);
      return playing;
    })().finally(() => recording.stop());
    const heard = heardOnHost(stimulus.file, recording, played);
    const startedOnPhone = played.startedAtMs + session.recorder.offsetMs + (heard?.delayMs ?? DEFAULT_DELAY_MS);
    return { onsetMs: startedOnPhone + stimulus.soundAtMs, wordsAtMs: stimulus.wordsAtMs === undefined ? undefined : startedOnPhone + stimulus.wordsAtMs, heard };
  } finally {
    if (!session.keepAudio) fs.rmSync(recording.file, { force: true });
  }
}

/** Says a prompt from this machine while Talk listens; the phone time the turn was sent, retried once after restarting Talk. */
export async function prompt(session: VoiceSession, kind: PromptKind): Promise<number> {
  for (let attempt = 0; attempt < 2; attempt += 1) {
    if (phaseNow(session.recorder) !== "Listening") await restartTalk(session);
    const from = session.recorder.phoneNow();
    session.log(`[voice] saying the ${kind} prompt at ${String(from)} in ${phaseNow(session.recorder)}`);
    await play(session, await makeStimulus(PROMPTS[kind], session.places), `prompt-${String(from)}`);
    const sent = await session.recorder.next(isSignal("sent"), from, 15_000);
    if (sent !== undefined) return sent.phoneMs;
    session.log(`[voice] the ${kind} prompt sent no turn${attempt === 0 ? "; restarting Talk" : ""}`);
    await restartTalk(session);
  }
  throw new VoiceRunStopped(`the ${kind} prompt sent no turn twice`);
}

/** Waits until Alpha speaks a sentence that has just started, prompting for a story when Talk only listens; the phone time its audio started. */
async function speakingSentence(session: VoiceSession, kind: PromptKind): Promise<number> {
  for (let tries = 0; tries < 4; tries += 1) {
    const from = session.recorder.phoneNow();
    const phase = phaseNow(session.recorder);
    if (phase === "Listening") await prompt(session, kind);
    else if (phase !== "Speaking" && phase !== "Thinking" && phase !== "Transcribing") await restartTalk(session);
    const left = (one: VoiceRecord) => phase !== "Listening" && isPhase(["Listening", "Off", "Stopping"])(one);
    const next = await session.recorder.next((one) => isSentenceStart(one) || left(one), from, phase === "Listening" ? REPLY_WAIT_MS : ESCAPE_TALK_MS);
    if (next !== undefined && isSentenceStart(next)) return next.phoneMs;
    if (phaseNow(session.recorder) !== "Listening") await restartTalk(session);
  }
  throw new VoiceRunStopped("Alpha never started speaking a reply");
}

/** Waits from the start of a sentence to `delayMs` into it; false when the sentence ended first. */
async function intoSentence(session: VoiceSession, startedAt: number, delayMs: number): Promise<boolean> {
  const ended = await session.recorder.next((one) => isSignal("audioEnd")(one) || isSignal("stop")(one) || isPhase(["Listening", "Off", "Stopping"])(one), startedAt, delayMs);
  return ended === undefined;
}

/** Brings Alpha to the anchor of `placement`; the phone time of the anchor, or undefined when it was missed. */
async function anchor(session: VoiceSession, placement: Placement, kind: PromptKind, fresh: boolean, jitterMs: number): Promise<number | undefined> {
  const jitter = Math.round(session.random() * jitterMs);
  if (fresh && placement !== "Listening") {
    if (phaseNow(session.recorder) !== "Listening") await restartTalk(session);
  }
  switch (placement) {
    case "Listening": {
      if (phaseNow(session.recorder) !== "Listening") await restartTalk(session);
      await pause(session, 1000);
      return session.recorder.phoneNow();
    }
    case "Thinking": {
      await prompt(session, kind);
      await pause(session, jitter);
      return session.recorder.phoneNow();
    }
    case "FirstAudio":
    case "Cue":
    case "Reply": {
      const from = await prompt(session, kind);
      const started = await session.recorder.next(isSentenceStart, from, REPLY_WAIT_MS);
      if (started === undefined) return undefined;
      await pause(session, placement === "Cue" ? 80 : jitter);
      return session.recorder.phoneNow();
    }
    case "MidSentence":
    case "LastSentence": {
      for (let tries = 0; tries < 4; tries += 1) {
        const started = await speakingSentence(session, kind);
        if (await intoSentence(session, started, 700 + jitter)) return session.recorder.phoneNow();
      }
      return undefined;
    }
    case "SentenceGap": {
      await speakingSentence(session, kind);
      const ended = await session.recorder.next((one) => signalsOf([one]).some((signal) => signal.kind === "audioEnd" && !signal.interrupted), session.recorder.phoneNow(), 30_000);
      return ended === undefined ? undefined : session.recorder.phoneNow();
    }
    case "AfterEnd": {
      const from = await prompt(session, kind);
      const spoke = await session.recorder.next(isPhase(["Speaking"]), from, REPLY_WAIT_MS);
      if (spoke === undefined) return undefined;
      const done = await session.recorder.next(isPhase(["Listening"]), spoke.phoneMs, 90_000);
      if (done === undefined) return undefined;
      await pause(session, jitter);
      return session.recorder.phoneNow();
    }
  }
}

function lastSaid(session: VoiceSession): string {
  return signals(session).findLast((one): one is Extract<Signal, { kind: "say" }> => one.kind === "say")?.text ?? "";
}

/** The stimulus of `trial`, made now for one that repeats what Alpha is saying. */
async function trialStimulus(session: VoiceSession, trial: VoiceTrial): Promise<Stimulus | undefined> {
  const made = trial.stimulus;
  if ("quiet" in made) return undefined;
  if (!("said" in made)) return makeStimulus(made, session.places);
  const opening = lastSaid(session).split(/\s+/).filter(Boolean).slice(0, made.said === "repeat" ? 6 : 4).join(" ").replace(/[.,!?;:]+$/, "");
  const text = made.said === "repeat" ? `${opening}.` : `${opening}, wait, what time is it?`;
  return makeStimulus({ id: made.id, kind: made.said === "repeat" ? "Words" : "Mixed", recipe: { make: "piper", voice: "amy", text }, script: made.said === "repeat" ? opening : "wait what time is it" }, session.places);
}

const needsFreshReply = (trial: VoiceTrial) => trial.expect.turn === "text" || ("kind" in trial.stimulus && (trial.stimulus.kind === "Words" || trial.stimulus.kind === "Mixed")) || "said" in trial.stimulus;

/** How long a trial watches after its stimulus: long enough for a turn's final and send. */
const settleMs = (expect: Expect, placement: Placement) => (expect.turn === "text" || placement === "Listening" ? SETTLE_TURN_MS : SETTLE_QUIET_MS);

/** Plays the second stimulus of a paired trial mid-sentence in the reply to the first's turn, in the same Talk session; undefined when that turn or reply never came. */
async function playThen(session: VoiceSession, qa: VoiceCase, then: ThenStimulus, firstOnsetMs: number, label: string) {
  const sent = await session.recorder.next(isSignal("sent"), firstOnsetMs, SETTLE_TURN_MS + REPLY_WAIT_MS);
  if (sent === undefined) return undefined;
  const anchoredAt = await anchor(session, "MidSentence", qa.prompt, false, qa.jitterMs);
  if (anchoredAt === undefined) return undefined;
  const stimulus = await makeStimulus(then.stimulus, session.places);
  const placed = await play(session, stimulus, `${label}-then`);
  await pause(session, settleMs(then.expect, qa.placement));
  return { anchoredAt, stimulus, placed, untilMs: session.recorder.phoneNow() };
}

/** The verdict of a paired trial whose second words were never played, from the verdict of its first. */
export const secondUnplayed = (first: Verdict): Verdict => ({ outcome: "fail", reasons: [...first.reasons.map((one) => `first words: ${one}`), "the first words' turn or the reply to it never came, so the second words were not played"], always: first.always });

/** Runs one trial of `qa` and grades it. */
export async function runTrial(session: VoiceSession, qa: VoiceCase, trial: VoiceTrial, rep: number, at: number): Promise<TrialResult> {
  await checkPhone(session);
  const label = `${qa.id}-${String(rep)}-${String(at)}-${trial.stimulus.id}`;
  const base = { caseId: qa.id, rep, stimulus: trial.stimulus.id, kind: "kind" in trial.stimulus ? trial.stimulus.kind : "said" in trial.stimulus ? "Said" : "Quiet", placement: qa.placement, expect: trial.expect, verdictKind: trial.verdict };
  const fromMs = session.recorder.phoneNow();
  const fresh = needsFreshReply(trial) || at === 0;
  const anchored = await anchor(session, qa.placement, qa.prompt, fresh, qa.jitterMs);
  if (anchored === undefined) return { ...base, window: undefined, heard: undefined, observation: undefined, verdict: { outcome: "invalid", reasons: [`the ${qa.placement} anchor was never reached`], always: false } };
  const stimulus = await trialStimulus(session, trial);
  const script = stimulus?.script ?? ("script" in trial.stimulus ? trial.stimulus.script : undefined);
  const placed = stimulus === undefined ? { onsetMs: anchored, wordsAtMs: undefined, heard: undefined } : await play(session, stimulus, label);
  const soundMs = stimulus?.soundMs ?? qa.quietMs ?? 0;
  if (stimulus === undefined) await pause(session, soundMs);
  const then = trial.then === undefined ? undefined : await playThen(session, qa, trial.then, placed.onsetMs, label);
  if (trial.then === undefined) await pause(session, settleMs(trial.expect, qa.placement));
  const window: TrialWindow = { fromMs, onsetMs: placed.onsetMs, wordsAtMs: placed.wordsAtMs, soundMs, untilMs: then?.anchoredAt ?? session.recorder.phoneNow() };
  const os = await readPlayback(session.adb, session.zone).catch(() => undefined);
  const seen = signals(session);
  const observation = observe(seen, os, window, script);
  const rule = ruleOf(trial, observation.route);
  const firstVerdict = grade(observation, { expect: rule.expect, placement: qa.placement, quiet: stimulus === undefined, host: placed.heard });
  const second = trial.then === undefined || then === undefined ? undefined : (() => {
    const thenWindow: TrialWindow = { fromMs: then.anchoredAt, onsetMs: then.placed.onsetMs, wordsAtMs: then.placed.wordsAtMs, soundMs: then.stimulus.soundMs, untilMs: then.untilMs };
    const thenSeen = observe(seen, os, thenWindow, then.stimulus.script);
    return { stimulus: then.stimulus.id, ...(then.stimulus.script === undefined ? {} : { script: then.stimulus.script }), window: thenWindow, heard: then.placed.heard, observation: thenSeen, verdict: grade(thenSeen, { expect: trial.then.expect, placement: "MidSentence", quiet: false, host: then.placed.heard }) };
  })();
  const verdict = trial.then === undefined ? firstVerdict
    : second === undefined ? secondUnplayed(firstVerdict)
    : gradePair(firstVerdict, second.verdict, second.observation, { first: script ?? "", second: second.script ?? "" }, !talkEndedBetween(seen, placed.onsetMs, second.window.onsetMs));
  session.log(`[voice] ${qa.id} rep ${String(rep)} ${trial.stimulus.id}: ${verdict.outcome}${verdict.reasons.length > 0 ? ` (${verdict.reasons.join("; ")})` : ""}; hush ${observation.hushAt === undefined ? "none" : `${String(observation.hushAt)} ms`}, heard ${JSON.stringify(observation.finals.map((one) => one.text))}, sent ${JSON.stringify(observation.sent)}`);
  const anySent = observation.sent.length > 0 || (second?.observation.sent.length ?? 0) > 0;
  if (!phaseFor(qa.placement).includes("Speaking") || anySent) {
    if (phaseNow(session.recorder) !== "Listening" || anySent) await restartTalk(session);
  }
  return { ...base, expect: rule.expect, verdictKind: rule.verdict, ...(rule.heldOn === undefined ? {} : { heldOn: rule.heldOn }), ...(script === undefined ? {} : { script }), window, heard: placed.heard, observation, verdict, ...(second === undefined ? {} : { then: second }) };
}
