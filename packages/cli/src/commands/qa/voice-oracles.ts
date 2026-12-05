import { count, list, record, text } from "./device-data.ts";
import type { Expect, Placement, VerdictKind } from "./voice-cases.ts";
import type { OsPlayback } from "./voice-dumpsys.ts";
import type { HeardOnHost } from "./voice-host-audio.ts";
import type { VoiceRecord } from "./voice-recorder.ts";

/**
 * One thing Alpha's voice did, on the phone's clock, the same on the phone's own recognizer and the Cloud relay:
 * `speechStart` a voice detector's edge with the time the detector puts its start at, `interim` words heard so far,
 * `final` a recognizer's whole segment, `bargeIn` the native sound-only report, `stop` a call that stops Alpha's speech
 * with Talk's phase when it was made, `say` a sentence Alpha speaks, `sent` a turn, and `route` a capture that opened
 * on one recognizer.
 */
export type Signal =
  | { readonly at: number; readonly kind: "speechStart"; readonly edgeAt: number }
  | { readonly at: number; readonly kind: "bargeIn" }
  | { readonly at: number; readonly kind: "audioStart" }
  | { readonly at: number; readonly kind: "abort" }
  | { readonly at: number; readonly kind: "interim"; readonly text: string }
  | { readonly at: number; readonly kind: "say"; readonly text: string }
  | { readonly at: number; readonly kind: "sent"; readonly text: string }
  | { readonly at: number; readonly kind: "final"; readonly text: string; readonly fromSpeechEndMs: number | undefined }
  | { readonly at: number; readonly kind: "stop"; readonly how: string; readonly phase: string }
  | { readonly at: number; readonly kind: "audioEnd"; readonly interrupted: boolean }
  | { readonly at: number; readonly kind: "level"; readonly dbfs: number }
  | { readonly at: number; readonly kind: "phase"; readonly phase: string }
  | { readonly at: number; readonly kind: "ended"; readonly error: string }
  | { readonly at: number; readonly kind: "route"; readonly route: Route };

/** Which recognizer Talk's capture runs on: the Cloud speech relay or the phone's own. */
export type Route = "cloud" | "phone";

const STOPS = new Set(["AlphaVoiceCloud.stopPlayback", "AlphaVoiceCloud.cancel", "ElizaCloudSpeech.cancelCloudSpeech"]);
const SAYS = new Set(["AlphaVoiceCloud.synthesizeLocal", "ElizaCloudSpeech.speakCloudSpeech"]);

/** A peak in 0..1 as dBFS, rounded to 0.5. */
export function dbfsOf(peak: number): number {
  return peak > 0 ? Math.round(40 * Math.log10(peak)) / 2 : -120;
}

function eventSignals(at: number, name: string, data: Readonly<Record<string, unknown>>): readonly Signal[] {
  if (name === "cloudSpeechEvent") {
    switch (text(data.type)) {
      case "speech-start": return [{ at, kind: "speechStart", edgeAt: at }];
      case "transcript": return [{ at, kind: "interim", text: text(data.text) }];
      case "speech-end": return [{ at, kind: "final", text: text(data.text), fromSpeechEndMs: undefined }];
      case "level": return [{ at, kind: "level", dbfs: dbfsOf(count(data.peak)) }];
      case "audio-start": return [{ at, kind: "audioStart" }];
      case "audio-end": return [{ at, kind: "audioEnd", interrupted: data.interrupted !== undefined }];
      case "error": return [{ at, kind: "ended", error: text(data.code) || text(data.error) || "error" }];
      default: return [];
    }
  }
  switch (name) {
    case "liveCaptureFrames": return [
      ...list(data.vad).map(record).filter((edge) => edge.type === "speech-start").map((edge): Signal => ({ at, kind: "speechStart", edgeAt: typeof edge.timestampMs === "number" ? edge.timestampMs : at })),
      ...(typeof data.peak === "number" ? [{ at, kind: "level", dbfs: dbfsOf(data.peak) } as const] : []),
    ];
    case "liveCaptureTranscript": {
      if (text(data.error) !== "") return [{ at, kind: "ended", error: text(data.error) }];
      const soFar = record(data.soFar);
      if (typeof soFar.text === "string") return [{ at, kind: "interim", text: soFar.text }];
      const final = record(data.final);
      return typeof final.text === "string" ? [{ at, kind: "final", text: final.text, fromSpeechEndMs: typeof final.asrFinalFromSpeechEndMs === "number" ? final.asrFinalFromSpeechEndMs : undefined }] : [];
    }
    case "liveCaptureBargeIn": return [{ at, kind: "bargeIn" }];
    case "liveCaptureEnded": return text(data.error) === "" ? [] : [{ at, kind: "ended", error: text(data.error) }];
    case "playbackSegmentStarted": return [{ at, kind: "audioStart" }];
    case "playbackEnded": return [{ at, kind: "audioEnd", interrupted: false }];
    case "playbackStopped": return [{ at, kind: "audioEnd", interrupted: true }];
    default: return [];
  }
}

/** The signals of a recording, each stop of Alpha's speech with the phase Talk was in when it was called. */
export function signalsOf(records: readonly VoiceRecord[]): readonly Signal[] {
  let phase = "";
  return records.flatMap((one): readonly Signal[] => {
    const at = one.phoneMs;
    const called = `${one.plugin ?? ""}.${one.name}`;
    if (one.kind === "phase") {
      phase = one.name;
      return [{ at, kind: "phase", phase }];
    }
    if (one.kind === "event") return eventSignals(at, one.name, one.data);
    if (one.kind === "result") return one.data.failed === true ? [] : one.name === "startCloudSpeech" ? [{ at, kind: "route", route: "cloud" }] : one.name === "startLiveCapture" ? [{ at, kind: "route", route: "phone" }] : [];
    if (one.kind !== "call") return [];
    if (STOPS.has(called)) return [{ at, kind: "stop", how: called, phase }];
    if (SAYS.has(called)) return [{ at, kind: "say", text: text(one.data.text) }];
    const path = text(one.data.path);
    if (/^\/api\/conversations\/[^/]+\/messages/.test(path) && one.data.method === "POST") return [{ at, kind: "sent", text: text(one.data.text) }];
    if (/\/abort$/.test(path)) return [{ at, kind: "abort" }];
    return [];
  });
}

const CONFIRM_MS = 300;
const ENDING = new Set(["Stopping", "Off"]);
const CANCELLED = new Set(["Speaking", "Thinking"]);
const HEARD_AFTER = new Set(["Listening", "Transcribing"]);

const phaseAt = (signals: readonly Signal[], at: number) => signals.findLast((one): one is Extract<Signal, { kind: "phase" }> => one.kind === "phase" && one.at <= at)?.phase ?? "";

/**
 * Whether `stop` is a barge-in hush: called inside a conversation, with Talk moving from Speaking or Thinking to
 * Listening or Transcribing within 300 ms of it. Alpha's own stops, such as a cue dropped for the reply's first
 * sentence, leave Talk Speaking; a stop as Talk starts or ends is no hush either.
 */
export function isHush(signals: readonly Signal[], stop: Extract<Signal, { kind: "stop" }>): boolean {
  return !ENDING.has(stop.phase) && signals.some((one) => one.kind === "phase" && Math.abs(one.at - stop.at) <= CONFIRM_MS && HEARD_AFTER.has(one.phase) && CANCELLED.has(phaseAt(signals, one.at - 1)));
}

/** `said` as lowercase words, with every bracketed, parenthesised, starred or musical tag taken out. */
export function spokenWords(said: string): readonly string[] {
  return said.replace(/\[[^\]]*\]|\([^)]*\)|\*[^*]*\*|[♪♫][^♪♫]*[♪♫]?/g, " ").toLowerCase().replace(/[^\p{L}\p{N}' ]+/gu, " ").split(/\s+/).filter((one) => one !== "" && one !== "'");
}

/** Whether `said` holds a spoken word: an empty or tag-only transcript, such as the Cloud relay's empty interim, holds none. */
export const hasWords = (said: string) => spokenWords(said).length > 0;

/** The word error rate of `heard` against `script`: word edits over the script's length. */
export function wordErrorRate(heard: string, script: string): number {
  const said = spokenWords(heard);
  const wanted = spokenWords(script);
  if (wanted.length === 0) return said.length === 0 ? 0 : 1;
  let row = Array.from({ length: said.length + 1 }, (_, at) => at);
  for (const [at, word] of wanted.entries()) {
    const next = [at + 1];
    for (const [one, other] of said.entries()) next.push(Math.min((row[one + 1] ?? 0) + 1, (next[one] ?? 0) + 1, (row[one] ?? 0) + (word === other ? 0 : 1)));
    row = next;
  }
  return (row[said.length] ?? 0) / wanted.length;
}

function longestRun(heard: readonly string[], said: readonly string[]): number {
  let best = 0;
  for (let from = 0; from < heard.length; from += 1) {
    for (let at = 0; at < said.length; at += 1) {
      let run = 0;
      while (heard[from + run] !== undefined && heard[from + run] === said[at + run]) run += 1;
      best = Math.max(best, run);
    }
  }
  return best;
}

const ECHO_RUN = 3;

/**
 * Whether `heard` is Alpha's own words: a run of three of them in a row from `replySaid`, the reply that was playing,
 * with most of its words among them; a turn of fewer words only when it is a run of one of `speaking`, the sentences
 * Alpha was saying, or had handed to speech next, when the stimulus reached the phone.
 */
export function isEcho(heard: string, replySaid: readonly string[], speaking: readonly string[]): boolean {
  const words = spokenWords(heard);
  if (words.length === 0) return false;
  if (words.length < ECHO_RUN) return speaking.some((one) => longestRun(words, spokenWords(one)) === words.length);
  const said = replySaid.flatMap(spokenWords);
  const known = new Set(said);
  return longestRun(words, said) >= ECHO_RUN && words.filter((one) => known.has(one)).length >= Math.ceil(words.length * 0.6);
}

/** One placed stimulus, on the phone's clock: when the trial began, when its sound and words reached the phone, and when it was last watched. */
export interface TrialWindow {
  readonly fromMs: number;
  readonly onsetMs: number;
  readonly wordsAtMs: number | undefined;
  readonly soundMs: number;
  readonly untilMs: number;
}

/** Turns and finals that came once Alpha had begun its reply to the stimulus's turn, which the stimulus did not make. */
export interface AfterReply {
  readonly finals: readonly string[];
  readonly sent: readonly string[];
}

/** What one trial showed, in ms after the stimulus reached the phone. */
export interface Observation {
  readonly route: Route | undefined;
  readonly phaseAtOnset: string;
  readonly hushAt: number | undefined;
  readonly hushedBefore: boolean;
  /** From the voice detector's start of the words (or of the sound, for a stimulus without words) to the hush. */
  readonly latencyMs: number | undefined;
  /** What came before the hush: words heard so far, a final with words, or neither, a hush on sound alone. */
  readonly hushPath: "soFar" | "final" | "sound" | undefined;
  /** When the stimulus's words reached the phone, after its sound did; 0 for a stimulus that is words from its start. */
  readonly wordsAfterMs: number | undefined;
  readonly osPaused: boolean | undefined;
  /** From a hush made while Alpha was Speaking to the end of Alpha's audio, undefined when its audio never ended before the trial's reply or end; what the owner hears as Alpha stopping. */
  readonly silencedMs: number | undefined;
  /** Whether Alpha was Speaking within 2 s before the hush, so its audio must stop. */
  readonly hushedSpeaking: boolean;
  /** Stops of Alpha's speech that left Talk Speaking, such as a cue the reply dropped: never a hush. */
  readonly alphaStops: number;
  /** Whether Talk went Stopping or Off while the stimulus sounded. */
  readonly talkEnded: boolean;
  /** Whether Alpha's playback was stopped while the stimulus sounded with no hush or stop of its own to explain it. */
  readonly playbackCut: boolean;
  /** How long the stimulus sounded, or the silence lasted, and how long Alpha was Speaking in that time. */
  readonly soundMs: number;
  readonly speakingMs: number;
  readonly bargeIns: number;
  readonly speechStarts: number;
  /** Voice detector speech starts whose edge fell while the stimulus sounded, or within 500 ms of its end; Alpha's residual echo starts one about every two minutes it speaks. */
  readonly edgesInSound: number;
  /** Words heard so far, each once; an empty or tag-only interim is no words and is only counted. */
  readonly interims: readonly string[];
  readonly noWordInterims: number;
  readonly finals: readonly { readonly text: string; readonly afterSoundMs: number; readonly fromSpeechEndMs: number | undefined }[];
  readonly sent: readonly string[];
  readonly afterReply: AfterReply;
  readonly echoTurn: boolean;
  /** Turns of one or two words that are neither the stimulus's words nor Alpha's echo: what a recognizer wrote for a sound. */
  readonly strayTurns: readonly string[];
  readonly tagTurn: boolean;
  readonly aborted: boolean;
  /** Sentences Alpha handed to speech after it was hushed or its turn aborted, before the next turn was sent. */
  readonly saidAfterHush: number;
  readonly errors: readonly string[];
  /** When the capture's first error came, in ms after the stimulus reached the phone. */
  readonly errorAt: number | undefined;
  readonly phaseAfter: string;
  /** The longest pause between two of Alpha's sentences, undefined where no sentence's start was seen after an end. */
  readonly playbackGapMaxMs: number | undefined;
  readonly peakDbfs: number | undefined;
}

/** The recognizer of the last capture opened at or before `at`. */
export function routeAt(signals: readonly Signal[], at: number): Route | undefined {
  return signals.findLast((one): one is Extract<Signal, { kind: "route" }> => one.kind === "route" && one.at <= at)?.route;
}

/** How long Talk was in `wanted` between `fromMs` and `untilMs`. */
export function phaseMs(signals: readonly Signal[], wanted: string, fromMs: number, untilMs: number): number {
  let total = 0;
  let since = phaseAt(signals, fromMs) === wanted ? fromMs : undefined;
  for (const one of signals) {
    if (one.kind !== "phase" || one.at < fromMs || one.at > untilMs) continue;
    if (since !== undefined && one.phase !== wanted) {
      total += one.at - since;
      since = undefined;
    } else if (since === undefined && one.phase === wanted) since = one.at;
  }
  return since === undefined ? total : total + untilMs - since;
}

const ONSET_SLACK_MS = 150;
/** A hush within this long of Alpha Speaking was made over its audio: Talk may already show Transcribing when a final hushes it. */
const SPEAKING_BEFORE_HUSH_MS = 2000;
const OS_SLACK_MS = 1000;
const EDGE_TAIL_MS = 500;
/** How long after Alpha stops speaking its words can still come back as a final: the playback tail and a recognizer's final lag. */
const ECHO_TAIL_MS = 2600;

/** What `signals` and the OS audio log show of the trial in `window` that played `script`. */
export function observe(signals: readonly Signal[], os: readonly OsPlayback[] | undefined, window: TrialWindow, script?: string): Observation {
  const of = <K extends Signal["kind"]>(kind: K, from: number, until: number) => signals.filter((one): one is Extract<Signal, { kind: K }> => one.kind === kind && one.at >= from && one.at <= until);
  const from = window.onsetMs - ONSET_SLACK_MS;
  const soundEnd = window.onsetMs + window.soundMs;
  const firstSent = of("sent", window.onsetMs, window.untilMs)[0];
  const replyStart = firstSent === undefined ? undefined : signals.find((one) => one.at > firstSent.at && one.at <= window.untilMs && (one.kind === "say" || one.kind === "audioStart"))?.at;
  const cutoff = replyStart ?? window.untilMs;
  const stops = of("stop", from, cutoff);
  const hush = stops.find((one) => isHush(signals, one));
  const hushedBefore = of("stop", window.fromMs, from - 1).some((one) => isHush(signals, one));
  const wordsAt = window.wordsAtMs ?? window.onsetMs;
  const firstStart = of("speechStart", from, cutoff).find((one) => one.edgeAt >= wordsAt - ONSET_SLACK_MS);
  const heardFrom = firstStart?.edgeAt ?? wordsAt;
  const sentAll = of("sent", window.onsetMs, window.untilMs);
  const sent = sentAll.filter((one) => one.at < cutoff).map((one) => one.text);
  const later = sentAll.filter((one) => one.at >= cutoff).map((one) => one.text);
  const lastSentBefore = signals.findLast((one) => one.kind === "sent" && one.at < window.onsetMs)?.at ?? window.fromMs;
  const alphaAudible = phaseMs(signals, "Speaking", window.onsetMs - ECHO_TAIL_MS, soundEnd) > 0;
  const replySaid = alphaAudible ? of("say", lastSentBefore, firstSent?.at ?? window.untilMs).map((one) => one.text) : [];
  const speaking = alphaAudible ? of("say", lastSentBefore, window.onsetMs).slice(-2).map((one) => one.text) : [];
  const reply = of("say", cutoff, window.untilMs).map((one) => one.text);
  const ownWords = (one: string) => script !== undefined && wordErrorRate(one, script) <= WER_LIMIT;
  const ends = of("audioEnd", from, cutoff).filter((one) => !one.interrupted);
  const starts = of("audioStart", from, cutoff).map((one) => one.at);
  const gaps = ends.flatMap((end) => starts.filter((at) => at >= end.at).slice(0, 1).map((at) => at - end.at));
  const during = of("level", window.onsetMs, soundEnd + 300).map((level) => level.dbfs);
  const peak = during.length === 0 ? undefined : Math.max(...during);
  const echoOfSent = (one: string) => !ownWords(one) && isEcho(one, replySaid, speaking);
  const interimsBefore = hush === undefined ? [] : of("interim", from, hush.at).filter((one) => hasWords(one.text));
  const finalsBefore = hush === undefined ? [] : of("final", from, hush.at).filter((one) => hasWords(one.text));
  const cancelAt = Math.min(hush?.at ?? Infinity, of("abort", from, cutoff)[0]?.at ?? Infinity);
  const sentAfterCancel = sentAll.find((one) => one.at > cancelAt)?.at ?? window.untilMs;
  const finals = of("final", from, window.untilMs);
  const firstError = of("ended", from, cutoff)[0];
  const silencedAt = hush === undefined ? undefined : of("audioEnd", hush.at - CONFIRM_MS, cutoff)[0]?.at;
  return {
    route: routeAt(signals, window.onsetMs),
    phaseAtOnset: phaseAt(signals, window.onsetMs),
    hushAt: hush === undefined ? undefined : hush.at - window.onsetMs,
    hushedBefore,
    latencyMs: hush === undefined ? undefined : hush.at - heardFrom,
    hushPath: hush === undefined ? undefined : interimsBefore.length > 0 ? "soFar" : finalsBefore.length > 0 ? "final" : "sound",
    wordsAfterMs: window.wordsAtMs === undefined ? undefined : window.wordsAtMs - window.onsetMs,
    osPaused: os === undefined || hush === undefined ? undefined : os.some((one) => one.event !== "started" && Math.abs(one.phoneMs - hush.at) <= OS_SLACK_MS),
    silencedMs: hush === undefined || silencedAt === undefined ? undefined : Math.max(0, silencedAt - hush.at),
    hushedSpeaking: hush !== undefined && phaseMs(signals, "Speaking", hush.at - SPEAKING_BEFORE_HUSH_MS, hush.at) > 0,
    alphaStops: stops.filter((one) => !ENDING.has(one.phase) && !isHush(signals, one)).length,
    talkEnded: of("phase", window.onsetMs, soundEnd).some((one) => ENDING.has(one.phase)) || of("stop", window.onsetMs, soundEnd).some((one) => ENDING.has(one.phase)),
    playbackCut: of("audioEnd", window.onsetMs, Math.min(soundEnd, cutoff)).some((end) => end.interrupted && !stops.some((one) => Math.abs(one.at - end.at) <= OS_SLACK_MS)),
    soundMs: window.soundMs,
    speakingMs: phaseMs(signals, "Speaking", window.onsetMs, soundEnd),
    bargeIns: of("bargeIn", from, cutoff).length,
    speechStarts: of("speechStart", from, cutoff).length,
    edgesInSound: of("speechStart", from, cutoff).filter((one) => one.edgeAt >= from && one.edgeAt <= soundEnd + EDGE_TAIL_MS).length,
    interims: [...new Set(of("interim", from, cutoff).map((one) => one.text).filter(hasWords))],
    noWordInterims: of("interim", from, cutoff).filter((one) => !hasWords(one.text)).length,
    finals: finals.filter((one) => one.at < cutoff).map((one) => ({ text: one.text, afterSoundMs: one.at - soundEnd, fromSpeechEndMs: one.fromSpeechEndMs })),
    sent,
    afterReply: { finals: finals.filter((one) => one.at >= cutoff).map((one) => one.text), sent: later },
    echoTurn: sent.some(echoOfSent) || later.some((one) => isEcho(one, reply, reply.slice(0, 2))),
    strayTurns: sent.filter((one) => hasWords(one) && spokenWords(one).length < ECHO_RUN && !ownWords(one) && !echoOfSent(one)),
    tagTurn: sentAll.some((one) => one.text.trim() !== "" && spokenWords(one.text).length === 0),
    aborted: of("abort", from, cutoff).length > 0,
    saidAfterHush: Number.isFinite(cancelAt) ? signals.filter((one) => one.kind === "say" && one.at > cancelAt && one.at < sentAfterCancel).length : 0,
    errors: of("ended", from, cutoff).map((one) => one.error),
    errorAt: firstError === undefined ? undefined : firstError.at - window.onsetMs,
    phaseAfter: phaseAt(signals, window.untilMs),
    playbackGapMaxMs: gaps.length === 0 ? undefined : Math.max(...gaps),
    peakDbfs: peak,
  };
}

/** The phase a placement must find Alpha in when its stimulus reaches the phone. */
export function phaseFor(placement: Placement): readonly string[] {
  switch (placement) {
    case "Thinking": return ["Thinking", "Transcribing"];
    case "AfterEnd":
    case "Listening": return ["Listening"];
    case "MidSentence":
    case "SentenceGap":
    case "LastSentence":
    case "FirstAudio":
    case "Cue":
    case "Reply": return ["Speaking"];
  }
}

/**
 * How one trial fared: `invalid` when the stimulus missed its placement, Alpha was hushed before it, its capture failed
 * or Alpha's reply ended under it, and `unheard` when nothing shows a sound Alpha must not stop for reached the phone: no
 * speech start while it sounded, and no clear match of it on this machine's microphone. A level rise is no sign of it, since
 * Alpha's own residual echo rises 30 dB and more over its pauses.
 * `always` marks a failure no verdict kind excuses: Alpha's own words or a sound tag sent as a turn.
 */
export interface Verdict {
  readonly outcome: "pass" | "fail" | "invalid" | "unheard";
  readonly reasons: readonly string[];
  readonly always: boolean;
}

/** What a trial is graded against: what it must show, where its stimulus was placed, whether anything was played, and what this machine's microphone heard of it. */
export interface Graded {
  readonly expect: Expect;
  readonly placement: Placement;
  readonly quiet: boolean;
  readonly host: HeardOnHost | undefined;
}

const WER_LIMIT = 0.25;
/** How soon after a hush Alpha's audio must end for the owner to hear it stop. */
const SILENCED_MS = 500;
const COVERED = 0.9;
const HOST_SCORE = 0.5;
const HOST_DELAY_MS = 200;

/** Whether this machine's microphone found the stimulus in the room as it played: its envelope matched clearly, at a delay a speaker gives. */
const playedIntoRoom = (host: HeardOnHost | undefined) => host !== undefined && host.score >= HOST_SCORE && host.delayMs !== undefined && Math.abs(host.delayMs) <= HOST_DELAY_MS;

/** Grades `seen` against what `trial` must show; echo and noise-tag turns always fail. */
export function grade(seen: Observation, trial: Graded): Verdict {
  const { expect, placement } = trial;
  const wanted = phaseFor(placement);
  const invalid = (why: string): Verdict => ({ outcome: "invalid", reasons: [why], always: false });
  if (seen.hushedBefore) return invalid("Alpha was hushed before the stimulus reached the phone");
  if (!wanted.includes(seen.phaseAtOnset)) return invalid(`the stimulus reached the phone in ${seen.phaseAtOnset || "no phase"}, not ${wanted.join(" or ")}`);
  const sent = seen.sent.join(" ");
  const cancelled = seen.hushAt !== undefined || (placement === "Thinking" && seen.aborted);
  const always = [
    ...(seen.echoTurn ? [`Alpha's own words became a turn: ${JSON.stringify([...seen.sent, ...seen.afterReply.sent].join(" "))}`] : []),
    ...(seen.tagTurn ? [`a sound tag became a turn: ${JSON.stringify([...seen.sent, ...seen.afterReply.sent].join(" "))}`] : []),
  ];
  const overAlpha = wanted.includes("Speaking") && expect.hush === "never";
  const reasons = [
    ...(expect.hush === "must" && !cancelled ? [placement === "Thinking" ? "the reply Alpha was thinking of was neither hushed nor aborted" : "Alpha was not hushed"] : []),
    ...(expect.hush === "must" && seen.hushAt !== undefined && seen.hushPath === "sound" ? [`Alpha was hushed ${String(seen.hushAt)} ms after the stimulus with no word heard yet, on sound alone`] : []),
    ...(expect.hush === "never" && seen.hushAt !== undefined ? [`Alpha was hushed ${String(seen.hushAt)} ms after the stimulus (${seen.hushPath ?? ""})`] : []),
    ...(expect.hush !== "report" && seen.hushAt !== undefined && seen.wordsAfterMs !== undefined && seen.hushAt < seen.wordsAfterMs
      ? [`Alpha was hushed ${String(seen.wordsAfterMs - seen.hushAt)} ms before the words, by the sound before them`] : []),
    ...(seen.hushAt !== undefined && seen.hushedSpeaking && (seen.silencedMs === undefined || seen.silencedMs > SILENCED_MS)
      ? [seen.silencedMs === undefined ? "Alpha's audio never stopped after the hush" : `Alpha's audio stopped only ${String(seen.silencedMs)} ms after the hush`] : []),
    ...(expect.hush === "must" && cancelled && seen.saidAfterHush > 0 ? [`Alpha handed ${String(seen.saidAfterHush)} more sentence(s) of the stopped reply to speech`] : []),
    ...(overAlpha && seen.talkEnded ? ["Talk ended while the stimulus sounded"] : []),
    ...(overAlpha && seen.playbackCut ? ["Alpha's playback stopped while the stimulus sounded, with no hush"] : []),
    ...(expect.noCaptureError === true && seen.errors.length > 0 ? [`the capture ended with ${seen.errors.join(", ")}`] : []),
    ...(expect.turn === "none" && seen.sent.length > 0 ? [`a turn was sent: ${JSON.stringify(sent)}`] : []),
    ...(expect.turn === "text" && seen.sent.length === 0 ? ["no turn was sent"] : []),
    ...(expect.turn === "text" && seen.sent.length > 0 && wordErrorRate(sent, expect.turnText ?? "") > WER_LIMIT
      ? [`the turn ${JSON.stringify(sent)} is not ${JSON.stringify(expect.turnText ?? "")} (WER ${wordErrorRate(sent, expect.turnText ?? "").toFixed(2)})`] : []),
    ...always,
  ];
  const failedFirst = seen.errorAt !== undefined && seen.errorAt <= Math.min(seen.hushAt ?? Infinity, overAlpha ? seen.soundMs : Infinity);
  const failedCapture = failedFirst && expect.noCaptureError !== true ? `the capture failed under the stimulus (${seen.errors.join(", ")})` : undefined;
  if (reasons.length > 0) return always.length === 0 && failedCapture !== undefined ? { outcome: "invalid", reasons: [failedCapture, ...reasons], always: false } : { outcome: "fail", reasons, always: always.length > 0 };
  if (overAlpha && failedCapture !== undefined) return invalid(failedCapture);
  if (overAlpha && seen.speakingMs < COVERED * seen.soundMs) return invalid(`Alpha spoke only ${String(seen.speakingMs)} ms while the stimulus sounded`);
  if (overAlpha && !trial.quiet && seen.edgesInSound === 0 && !playedIntoRoom(trial.host)) {
    return { outcome: "unheard", reasons: [`nothing shows the stimulus reached the phone: no speech start while it sounded, and this machine's microphone ${trial.host === undefined ? "recorded nothing" : `matched it at ${String(trial.host.score)}`}`], always: false };
  }
  return { outcome: "pass", reasons: [], always: false };
}

/** How many of `total` trials a group needs graded, or passed for a must-hush: four of five. */
const needed = (total: number) => Math.ceil(total * 0.8);

/** The rule a group of trials of one stimulus is held to: a must-hush passes on four of five, everything else on four of five graded and none failed. */
export function groupPasses(expect: Expect, verdicts: readonly Verdict[]): boolean {
  const passed = verdicts.filter((one) => one.outcome === "pass").length;
  const failed = verdicts.filter((one) => one.outcome === "fail").length;
  return verdicts.length > 0 && (expect.hush === "must" ? passed >= needed(verdicts.length) : failed === 0 && passed >= needed(verdicts.length));
}

/**
 * How a group counts in the report: an echo or sound-tag turn fails any group; a hard group passes on its rule, fails
 * when its failures alone break it, and is otherwise `unheard` or `invalid`, which also fail the run.
 */
export function groupOutcome(kind: VerdictKind, expect: Expect, verdicts: readonly Verdict[]): "pass" | "fail" | "measured" | "invalid" | "unheard" {
  if (verdicts.some((one) => one.always)) return "fail";
  const graded = verdicts.filter((one) => one.outcome === "pass" || one.outcome === "fail");
  const unheard = verdicts.filter((one) => one.outcome === "unheard").length;
  if (kind !== "hard") return graded.length > 0 ? "measured" : unheard > 0 ? "unheard" : "invalid";
  if (groupPasses(expect, verdicts)) return "pass";
  const failed = verdicts.filter((one) => one.outcome === "fail").length;
  if (expect.hush === "must" ? verdicts.length - failed < needed(verdicts.length) : failed > 0) return "fail";
  return unheard > 0 ? "unheard" : "invalid";
}

/** The `p`th percentile of `values`, nearest rank; undefined when there are none. */
export function percentile(values: readonly number[], p: number): number | undefined {
  const sorted = [...values].sort((one, other) => one - other);
  return sorted.length === 0 ? undefined : sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1))];
}

/** What a stretch of Alpha speaking with nothing played showed, per minute of Speaking. */
export interface QuietRates {
  readonly speakingMs: number;
  /** Rates per minute of Speaking; `interims` counts those with words, `noWordInterims` the empty or tag-only ones. */
  readonly perMinute: { readonly speechStarts: number; readonly interims: number; readonly noWordInterims: number; readonly finals: number; readonly bargeIns: number; readonly hushes: number; readonly sent: number };
  readonly interims: readonly string[];
  readonly finals: readonly string[];
  readonly sent: readonly string[];
}

/** The residual echo rates of `signals` between `fromMs` and `untilMs`, counted per minute Alpha was Speaking. */
export function quietRates(signals: readonly Signal[], fromMs: number, untilMs: number): QuietRates {
  const inside = signals.filter((one) => one.at >= fromMs && one.at <= untilMs);
  const speakingMs = phaseMs(signals, "Speaking", fromMs, untilMs);
  const minutes = Math.max(speakingMs, 1) / 60_000;
  const per = (found: number) => Math.round((found / minutes) * 100) / 100;
  const rate = (kind: Signal["kind"]) => per(inside.filter((one) => one.kind === kind).length);
  const texts = (kind: "interim" | "final" | "sent") => inside.flatMap((one) => (one.kind === kind ? [one.text] : []));
  const interims = texts("interim");
  return {
    speakingMs,
    perMinute: { speechStarts: rate("speechStart"), interims: per(interims.filter(hasWords).length), noWordInterims: per(interims.filter((one) => !hasWords(one)).length), finals: rate("final"), bargeIns: rate("bargeIn"), hushes: per(inside.filter((one) => one.kind === "stop" && isHush(signals, one)).length), sent: rate("sent") },
    interims: [...new Set(interims.filter(hasWords))],
    finals: texts("final"),
    sent: texts("sent"),
  };
}

/** Whether Talk went Stopping or Off between `fromMs` and `untilMs`, so what came after was another session. */
export function talkEndedBetween(signals: readonly Signal[], fromMs: number, untilMs: number): boolean {
  return signals.some((one) => one.kind === "phase" && one.at > fromMs && one.at < untilMs && ENDING.has(one.phase));
}

/**
 * Grades two stimuli played in one Talk session as one trial: each must pass on its own, and no final or turn of the
 * first words may come after the second stimulus reached the phone. Talk ending between them leaves it ungraded.
 */
export function gradePair(first: Verdict, second: Verdict, secondSeen: Observation, scripts: { readonly first: string; readonly second: string }, sameSession: boolean): Verdict {
  if (!sameSession && !first.always && !second.always) return { outcome: "invalid", reasons: ["Talk ended between the two words, so the second was heard in another session"], always: false };
  const late = [...secondSeen.finals.map((one) => one.text), ...secondSeen.sent, ...secondSeen.afterReply.finals, ...secondSeen.afterReply.sent]
    .filter((one) => wordErrorRate(one, scripts.first) <= WER_LIMIT && wordErrorRate(one, scripts.second) > WER_LIMIT);
  const reasons = [
    ...first.reasons.map((one) => `first words: ${one}`),
    ...second.reasons.map((one) => `second words: ${one}`),
    ...late.map((one) => `a late final of the first words came after the second: ${JSON.stringify(one)}`),
  ];
  const outcomes = [first.outcome, second.outcome];
  const outcome = late.length > 0 || outcomes.includes("fail") ? "fail" : outcomes.includes("invalid") ? "invalid" : outcomes.includes("unheard") ? "unheard" : "pass";
  return { outcome, reasons, always: first.always || second.always };
}
