import { count, list, record, text } from "./device-data.ts";
import type { Expect, Placement, VerdictKind } from "./voice-cases.ts";
import type { OsPlayback } from "./voice-dumpsys.ts";
import type { VoiceRecord } from "./voice-recorder.ts";

/**
 * One thing Alpha's voice did, on the phone's clock, the same on the phone's own recognizer and the Cloud relay:
 * `interim` is words heard so far, `final` a recognizer's whole segment, `bargeIn` the native sound-only report,
 * `hush` a stop of Alpha's speech inside a conversation, `say` a sentence Alpha speaks, `sent` a turn, and `route` a
 * capture that opened on one recognizer.
 */
export type Signal =
  | { readonly at: number; readonly kind: "speechStart" }
  | { readonly at: number; readonly kind: "bargeIn" }
  | { readonly at: number; readonly kind: "audioStart" }
  | { readonly at: number; readonly kind: "abort" }
  | { readonly at: number; readonly kind: "interim"; readonly text: string }
  | { readonly at: number; readonly kind: "say"; readonly text: string }
  | { readonly at: number; readonly kind: "sent"; readonly text: string }
  | { readonly at: number; readonly kind: "final"; readonly text: string; readonly fromSpeechEndMs: number | undefined }
  | { readonly at: number; readonly kind: "hush"; readonly how: string }
  | { readonly at: number; readonly kind: "audioEnd"; readonly interrupted: boolean }
  | { readonly at: number; readonly kind: "level"; readonly dbfs: number }
  | { readonly at: number; readonly kind: "phase"; readonly phase: string }
  | { readonly at: number; readonly kind: "ended"; readonly error: string }
  | { readonly at: number; readonly kind: "route"; readonly route: Route };

/** Which recognizer Talk's capture runs on: the Cloud speech relay or the phone's own. */
export type Route = "cloud" | "phone";

const HUSHES = new Set(["AlphaVoiceCloud.stopPlayback", "AlphaVoiceCloud.cancel", "ElizaCloudSpeech.cancelCloudSpeech"]);
const SAYS = new Set(["AlphaVoiceCloud.synthesizeLocal", "ElizaCloudSpeech.speakCloudSpeech"]);

/** A peak in 0..1 as dBFS, rounded to 0.5. */
export function dbfsOf(peak: number): number {
  return peak > 0 ? Math.round(40 * Math.log10(peak)) / 2 : -120;
}

function eventSignals(at: number, name: string, data: Readonly<Record<string, unknown>>): readonly Signal[] {
  if (name === "cloudSpeechEvent") {
    switch (text(data.type)) {
      case "speech-start": return [{ at, kind: "speechStart" }];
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
      ...list(data.vad).filter((edge) => record(edge).type === "speech-start").map((): Signal => ({ at, kind: "speechStart" })),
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

/** The signals of a recording; a stop of Alpha's speech counts as a hush only while Talk is not itself stopping. */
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
    if (HUSHES.has(called)) return phase === "Stopping" || phase === "Off" ? [] : [{ at, kind: "hush", how: called }];
    if (SAYS.has(called)) return [{ at, kind: "say", text: text(one.data.text) }];
    const path = text(one.data.path);
    if (/^\/api\/conversations\/[^/]+\/messages/.test(path) && one.data.method === "POST") return [{ at, kind: "sent", text: text(one.data.text) }];
    if (/\/abort$/.test(path)) return [{ at, kind: "abort" }];
    return [];
  });
}

/** `said` as lowercase words, with every bracketed, parenthesised, starred or musical tag taken out. */
export function spokenWords(said: string): readonly string[] {
  return said.replace(/\[[^\]]*\]|\([^)]*\)|\*[^*]*\*|[♪♫][^♪♫]*[♪♫]?/g, " ").toLowerCase().replace(/[^\p{L}\p{N}' ]+/gu, " ").split(/\s+/).filter((one) => one !== "" && one !== "'");
}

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

/** Whether `heard` is Alpha's own words: a run of three of them in a row (all of them when shorter), and most of its words among them. */
export function isEcho(heard: string, alphaSaid: readonly string[]): boolean {
  const words = spokenWords(heard);
  const said = alphaSaid.flatMap(spokenWords);
  if (words.length === 0 || said.length === 0) return false;
  const known = new Set(said);
  return longestRun(words, said) >= Math.min(3, words.length) && words.filter((one) => known.has(one)).length >= Math.ceil(words.length * 0.6);
}

/** One placed stimulus, on the phone's clock: when the trial began, when its sound and words reached the phone, and when it was last watched. */
export interface TrialWindow {
  readonly fromMs: number;
  readonly onsetMs: number;
  readonly wordsAtMs: number | undefined;
  readonly soundMs: number;
  readonly untilMs: number;
}

/** What one trial showed, in ms after the stimulus reached the phone. */
export interface Observation {
  readonly route: Route | undefined;
  readonly phaseAtOnset: string;
  readonly hushAt: number | undefined;
  readonly hushedBefore: boolean;
  readonly latencyMs: number | undefined;
  /** Whether a word was heard so far before the hush, so the hush came on the so-far path rather than a final. */
  readonly hushPath: "soFar" | "final" | "sound" | undefined;
  readonly osPaused: boolean | undefined;
  readonly bargeIns: number;
  readonly speechStarts: number;
  readonly interims: readonly string[];
  readonly finals: readonly { readonly text: string; readonly afterSoundMs: number; readonly fromSpeechEndMs: number | undefined }[];
  readonly sent: readonly string[];
  readonly echoTurn: boolean;
  readonly tagTurn: boolean;
  readonly aborted: boolean;
  readonly errors: readonly string[];
  readonly phaseAfter: string;
  readonly playbackGapMaxMs: number;
  readonly peakDbfs: number | undefined;
}

const phaseAt = (signals: readonly Signal[], at: number) => signals.filter((one) => one.kind === "phase" && one.at <= at).map((one) => (one.kind === "phase" ? one.phase : "")).at(-1) ?? "";
/** The recognizer of the last capture opened at or before `at`. */
export function routeAt(signals: readonly Signal[], at: number): Route | undefined {
  return signals.findLast((one): one is Extract<Signal, { kind: "route" }> => one.kind === "route" && one.at <= at)?.route;
}
const ECHO_LOOKBACK_MS = 120_000;
const OS_SLACK_MS = 1000;

/** What `signals` and the OS audio log show of the trial in `window`. */
export function observe(signals: readonly Signal[], os: readonly OsPlayback[] | undefined, window: TrialWindow): Observation {
  const inside = signals.filter((one) => one.at >= window.onsetMs - 150 && one.at <= window.untilMs);
  const hush = inside.find((one) => one.kind === "hush");
  const hushedBefore = signals.some((one) => one.kind === "hush" && one.at >= window.fromMs && one.at < window.onsetMs - 150);
  const firstStart = inside.find((one) => one.kind === "speechStart");
  const heardFrom = firstStart?.at ?? window.wordsAtMs ?? window.onsetMs;
  const pick = <K extends Signal["kind"]>(kind: K) => inside.filter((one): one is Extract<Signal, { kind: K }> => one.kind === kind);
  const alphaSaid = signals.filter((one): one is Extract<Signal, { kind: "say" }> => one.kind === "say" && one.at >= window.fromMs - ECHO_LOOKBACK_MS && one.at <= window.untilMs).map((one) => one.text);
  const sent = pick("sent").map((one) => one.text);
  const soundEnd = window.onsetMs + window.soundMs;
  const starts = pick("audioStart").map((one) => one.at);
  const gaps = pick("audioEnd").filter((one) => !one.interrupted).map((end) => (starts.find((at) => at >= end.at) ?? end.at) - end.at);
  const levels = signals.filter((one): one is Extract<Signal, { kind: "level" }> => one.kind === "level" && one.at >= window.onsetMs && one.at <= soundEnd + 300).map((one) => one.dbfs);
  const interimsBefore = hush === undefined ? [] : pick("interim").filter((one) => one.at <= hush.at && spokenWords(one.text).length > 0);
  const finalsBefore = hush === undefined ? [] : pick("final").filter((one) => one.at <= hush.at);
  return {
    route: routeAt(signals, window.onsetMs),
    phaseAtOnset: phaseAt(signals, window.onsetMs),
    hushAt: hush === undefined ? undefined : hush.at - window.onsetMs,
    hushedBefore,
    latencyMs: hush === undefined ? undefined : hush.at - heardFrom,
    hushPath: hush === undefined ? undefined : interimsBefore.length > 0 ? "soFar" : finalsBefore.length > 0 ? "final" : "sound",
    osPaused: os === undefined || hush === undefined ? undefined : os.some((one) => one.event === "paused" && Math.abs(one.phoneMs - hush.at) <= OS_SLACK_MS),
    bargeIns: pick("bargeIn").length,
    speechStarts: pick("speechStart").length,
    interims: [...new Set(pick("interim").map((one) => one.text))],
    finals: pick("final").map((one) => ({ text: one.text, afterSoundMs: one.at - soundEnd, fromSpeechEndMs: one.fromSpeechEndMs })),
    sent,
    echoTurn: sent.some((one) => isEcho(one, alphaSaid)),
    tagTurn: sent.some((one) => one.trim() !== "" && spokenWords(one).length === 0),
    aborted: pick("abort").length > 0,
    errors: pick("ended").map((one) => one.error),
    phaseAfter: phaseAt(signals, window.untilMs),
    playbackGapMaxMs: gaps.length === 0 ? 0 : Math.max(...gaps),
    peakDbfs: levels.length === 0 ? undefined : Math.max(...levels),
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

/** How one trial fared: `invalid` when the stimulus missed its placement or Alpha was hushed before it. */
export interface Verdict {
  readonly outcome: "pass" | "fail" | "invalid";
  readonly reasons: readonly string[];
}

const WER_LIMIT = 0.25;

/** Grades `seen` against `expect` for a stimulus placed at `placement`; echo and noise-tag turns always fail. */
export function grade(seen: Observation, expect: Expect, placement: Placement): Verdict {
  const wanted = phaseFor(placement);
  if (seen.hushedBefore) return { outcome: "invalid", reasons: ["Alpha was hushed before the stimulus reached the phone"] };
  if (!wanted.includes(seen.phaseAtOnset)) return { outcome: "invalid", reasons: [`the stimulus reached the phone in ${seen.phaseAtOnset || "no phase"}, not ${wanted.join(" or ")}`] };
  const sent = seen.sent.join(" ");
  const reasons = [
    ...(expect.hush === "must" && seen.hushAt === undefined ? ["Alpha was not hushed"] : []),
    ...(expect.hush === "never" && seen.hushAt !== undefined ? [`Alpha was hushed ${String(seen.hushAt)} ms after the stimulus (${seen.hushPath ?? ""})`] : []),
    ...(expect.turn === "none" && seen.sent.length > 0 ? [`a turn was sent: ${JSON.stringify(sent)}`] : []),
    ...(expect.turn === "text" && seen.sent.length === 0 ? ["no turn was sent"] : []),
    ...(expect.turn === "text" && seen.sent.length > 0 && wordErrorRate(sent, expect.turnText ?? "") > WER_LIMIT
      ? [`the turn ${JSON.stringify(sent)} is not ${JSON.stringify(expect.turnText ?? "")} (WER ${wordErrorRate(sent, expect.turnText ?? "").toFixed(2)})`] : []),
    ...(seen.echoTurn ? [`Alpha's own words became a turn: ${JSON.stringify(sent)}`] : []),
    ...(seen.tagTurn ? [`a sound tag became a turn: ${JSON.stringify(sent)}`] : []),
  ];
  return { outcome: reasons.length === 0 ? "pass" : "fail", reasons };
}

/** The rule a group of trials of one stimulus is held to: a must-hush passes on four of five, everything else on all. */
export function groupPasses(expect: Expect, verdicts: readonly Verdict[]): boolean {
  const valid = verdicts.filter((one) => one.outcome !== "invalid");
  const failed = valid.filter((one) => one.outcome === "fail").length;
  return valid.length > 0 && failed <= (expect.hush === "must" ? Math.floor(valid.length / 5) : 0);
}

/** How a group counts in the report. */
export function groupOutcome(kind: VerdictKind, expect: Expect, verdicts: readonly Verdict[]): "pass" | "fail" | "measured" | "invalid" {
  if (verdicts.every((one) => one.outcome === "invalid")) return "invalid";
  if (kind !== "hard") return "measured";
  return groupPasses(expect, verdicts) ? "pass" : "fail";
}

/** The `p`th percentile of `values`, nearest rank; undefined when there are none. */
export function percentile(values: readonly number[], p: number): number | undefined {
  const sorted = [...values].sort((one, other) => one - other);
  return sorted.length === 0 ? undefined : sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1))];
}

/** What a stretch of Alpha speaking with nothing played showed, per minute of Speaking. */
export interface QuietRates {
  readonly speakingMs: number;
  readonly perMinute: { readonly speechStarts: number; readonly interims: number; readonly finals: number; readonly bargeIns: number; readonly hushes: number; readonly sent: number };
  readonly interims: readonly string[];
  readonly finals: readonly string[];
  readonly sent: readonly string[];
}

/** The residual echo rates of `signals` between `fromMs` and `untilMs`, counted per minute Alpha was Speaking. */
export function quietRates(signals: readonly Signal[], fromMs: number, untilMs: number): QuietRates {
  const inside = signals.filter((one) => one.at >= fromMs && one.at <= untilMs);
  let speakingMs = 0;
  let since = phaseAt(signals, fromMs) === "Speaking" ? fromMs : undefined;
  for (const one of inside) {
    if (one.kind !== "phase") continue;
    if (since !== undefined && one.phase !== "Speaking") {
      speakingMs += one.at - since;
      since = undefined;
    } else if (since === undefined && one.phase === "Speaking") since = one.at;
  }
  if (since !== undefined) speakingMs += untilMs - since;
  const minutes = Math.max(speakingMs, 1) / 60_000;
  const rate = (kind: Signal["kind"]) => Math.round((inside.filter((one) => one.kind === kind).length / minutes) * 100) / 100;
  const texts = (kind: "interim" | "final" | "sent") => inside.flatMap((one) => (one.kind === kind ? [one.text] : []));
  return {
    speakingMs,
    perMinute: { speechStarts: rate("speechStart"), interims: rate("interim"), finals: rate("final"), bargeIns: rate("bargeIn"), hushes: rate("hush"), sent: rate("sent") },
    interims: [...new Set(texts("interim"))],
    finals: texts("final"),
    sent: texts("sent"),
  };
}
