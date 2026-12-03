import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { CliContext, CommandResult, FlagSpecs, FlagValues } from "../../runner.ts";
import { type Adb, adbFor, ALPHA_PACKAGE, isSerial, readySerials, versionCode, wakeAndUnlock } from "./device-adb.ts";
import { openPage, type Page } from "./device-page.ts";
import { endTalk } from "./device-talk.ts";
import type { deviceFlags } from "./device.ts";
import { type VoiceCase, voiceCases } from "./voice-cases.ts";
import { phoneZone } from "./voice-dumpsys.ts";
import { type HostAudio, type HostAudioState, takeHostAudio } from "./voice-host-audio.ts";
import { grade, groupOutcome, observe, percentile, type QuietRates, quietRates, signalsOf, wordErrorRate } from "./voice-oracles.ts";
import { startRecorder, type VoiceRecord, type VoiceRecorder } from "./voice-recorder.ts";
import { phaseNow, restartTalk, runTrial, seeded, type TrialResult, type VoiceSession, VoiceRunStopped } from "./voice-run.ts";
import { stimulusPlaces } from "./voice-stimuli.ts";

/** The flags of `qa voice`, beside `serial` and `out` of `qa device`. */
export const voiceFlags = {
  cases: { kind: "string", description: "voice: comma-separated case ids of the voice matrix (default: all)" },
  reps: { kind: "string", description: "voice: reps of each case, 1 to 20 (default 5; case 24 runs once)" },
  seed: { kind: "string", description: "voice: seed of the placement jitter (default 7)" },
  calibrate: { kind: "boolean", description: "voice: first measure the owner's and a far TV's level while Talk listens" },
  baseline: { kind: "boolean", description: "voice: run only cases 24 and 1, the baseline of today's build" },
  "keep-audio": { kind: "boolean", description: "voice: keep this machine's microphone recording of each trial" },
  regrade: { kind: "string", description: "voice: grade the run in this directory again from its report.json and timeline.json, without the phone" },
} as const satisfies FlagSpecs;

const GOAL = "In Talk, Alpha stops speaking only when the owner says recognised words over it; sounds without words, sound tags and Alpha's own echo never stop it nor become a turn; a far TV should not interrupt it.";
const ASSISTANT_STREAMS = [3, 11] as const;

/** One stimulus of one case across its reps, as the report counts it. */
export interface VoiceGroup {
  readonly caseId: string;
  readonly stimulus: string;
  readonly outcome: "pass" | "fail" | "measured" | "invalid";
  readonly hushed: number;
  readonly turns: number;
  readonly valid: number;
}

/** The owner's and a far voice's level at the phone, from the trials that played them while Talk listened. */
export interface Calibration {
  readonly peakByLevel: Readonly<Record<string, readonly number[]>>;
  readonly ownerDbfs: number | undefined;
  readonly tvDbfs: number | undefined;
  readonly suggestedNearFieldDb: number | undefined;
}

/** What the recognizer wrote for one clip played while Talk listened. */
export interface HeardClip {
  readonly stimulus: string;
  readonly route: string;
  readonly kind: string;
  readonly interims: readonly string[];
  readonly finals: readonly string[];
  readonly sent: readonly string[];
  readonly wer: number | undefined;
  readonly finalAfterSoundMs: number | undefined;
  readonly peakDbfs: number | undefined;
}

/** What `qa voice` found on the phone. */
export interface VoiceQaReport {
  readonly goal: string;
  readonly serial: string;
  readonly alphaVersion: string;
  /** Trials per recognizer the capture ran on when the stimulus reached the phone: the Cloud relay falls back to the phone's own when it fails. */
  readonly routes: Readonly<Record<string, number>>;
  readonly echoCancelled: boolean | undefined;
  readonly outDir: string;
  readonly seed: number;
  readonly clockOffsetMs: number;
  readonly stopped: string | undefined;
  readonly calibration: Calibration;
  readonly restored: { readonly host: HostAudioState | undefined; readonly hostBefore: HostAudioState | undefined; readonly phoneVolume: Readonly<Record<string, number>>; readonly talk: string };
  readonly cases: readonly TrialResult[];
  readonly groups: { readonly pass: number; readonly fail: number; readonly measured: number; readonly invalid: number; readonly list: readonly VoiceGroup[] };
  readonly latency: { readonly soFar: LatencySummary; readonly final: LatencySummary; readonly sound: LatencySummary };
  readonly quiet: Readonly<Record<string, QuietRates>>;
  readonly heard: readonly HeardClip[];
  readonly finalLag: { readonly p50: number | undefined; readonly p90: number | undefined; readonly fromSpeechEnd: readonly number[]; readonly afterSound: readonly number[] };
  readonly soFar: { readonly count: number; readonly perMin: number };
}

/** The spread of hush latencies on one path. */
export interface LatencySummary {
  readonly n: number;
  readonly p50: number | undefined;
  readonly p95: number | undefined;
}

const summary = (values: readonly number[]): LatencySummary => ({ n: values.length, p50: percentile(values, 50), p95: percentile(values, 95) });
const median = (values: readonly number[]) => percentile(values, 50);

async function readVolumes(adb: Adb): Promise<Record<string, number>> {
  const said = await Promise.all(ASSISTANT_STREAMS.map(async (stream) => [String(stream), Number(/-> (\d+)/.exec(await adb.shell(`cmd audio get-stream-volume ${String(stream)}`))?.[1] ?? Number.NaN)] as const));
  return Object.fromEntries(said);
}

async function loudest(adb: Adb): Promise<void> {
  for (const stream of ASSISTANT_STREAMS) {
    const most = /-> (\d+)/.exec(await adb.shell(`cmd audio get-max-volume ${String(stream)}`))?.[1];
    if (most !== undefined) await adb.shell(`cmd audio set-volume ${String(stream)} ${most}`);
  }
}

function setVolumesSync(serial: string, volumes: Readonly<Record<string, number>>): void {
  for (const [stream, level] of Object.entries(volumes)) {
    if (Number.isFinite(level)) execFileSync("adb", ["-s", serial, "shell", `cmd audio set-volume ${stream} ${String(level)}`], { stdio: "ignore", timeout: 10_000 });
  }
}

/** Why the phone cannot be driven by this lever, or undefined when it can. */
async function refusal(adb: Adb): Promise<string | undefined> {
  const type = (await adb.shell("getprop ro.build.type")).trim();
  if (type !== "userdebug" && type !== "eng") return `The phone is a ${type || "unknown"} build; qa voice needs userdebug or eng.`;
  const pid = (await adb.shell(`pidof ${ALPHA_PACKAGE}`)).trim().split(/\s+/)[0] ?? "";
  if (!/^\d+$/.test(pid)) return `${ALPHA_PACKAGE} is not running.`;
  if (!(await adb.shell("cat /proc/net/unix")).includes(`@webview_devtools_remote_${pid}`)) return `Alpha's WebView offers no debugging socket (webview_devtools_remote_${pid}).`;
  return undefined;
}

function chosenCases(all: readonly VoiceCase[], flags: FlagValues<typeof voiceFlags>): readonly VoiceCase[] | string {
  const wanted = flags.baseline ? ["24", "1"] : flags.cases === undefined ? all.map((one) => one.id) : flags.cases.split(",").map((one) => one.trim()).filter(Boolean);
  const unknown = wanted.filter((id) => !all.some((one) => one.id === id));
  if (unknown.length > 0) return `Unknown voice case ${unknown.join(", ")}: the cases are ${all.map((one) => one.id).join(", ")}.`;
  return wanted.flatMap((id) => all.filter((one) => one.id === id));
}

function groupsOf(results: readonly TrialResult[]): readonly VoiceGroup[] {
  const keys = [...new Set(results.map((one) => `${one.caseId}\u0000${one.stimulus}`))];
  return keys.map((key) => {
    const of = results.filter((one) => `${one.caseId}\u0000${one.stimulus}` === key);
    const first = of[0];
    const valid = of.filter((one) => one.verdict.outcome !== "invalid");
    return {
      caseId: first?.caseId ?? "",
      stimulus: first?.stimulus ?? "",
      outcome: first === undefined ? "invalid" : groupOutcome(first.verdictKind, first.expect, of.map((one) => one.verdict)),
      hushed: valid.filter((one) => one.observation?.hushAt !== undefined).length,
      turns: valid.filter((one) => (one.observation?.sent.length ?? 0) > 0).length,
      valid: valid.length,
    };
  });
}

function heardClips(results: readonly TrialResult[]): readonly HeardClip[] {
  return results.filter((one) => one.placement === "Listening" && one.observation !== undefined).map((one) => {
    const seen = one.observation;
    const heardText = seen === undefined ? "" : (seen.sent.length > 0 ? seen.sent : seen.finals.map((final) => final.text)).join(" ");
    return {
      stimulus: one.stimulus,
      route: seen?.route ?? "unknown",
      kind: one.kind,
      interims: seen?.interims ?? [],
      finals: seen?.finals.map((final) => final.text) ?? [],
      sent: seen?.sent ?? [],
      wer: one.script === undefined ? undefined : Math.round(wordErrorRate(heardText, one.script) * 100) / 100,
      finalAfterSoundMs: seen?.finals[0]?.afterSoundMs,
      peakDbfs: seen?.peakDbfs,
    };
  });
}

function calibrationOf(results: readonly TrialResult[]): Calibration {
  const levels = ["words-quiet", "words-normal", "words-loud", "sentence", "wait-what-time", "tv"];
  const peakByLevel = Object.fromEntries(levels.map((id) => [id, results.filter((one) => one.stimulus === id && one.placement === "Listening").flatMap((one) => (one.observation?.peakDbfs === undefined ? [] : [one.observation.peakDbfs]))]));
  const ownerDbfs = median([...(peakByLevel["words-normal"] ?? []), ...(peakByLevel.sentence ?? []), ...(peakByLevel["wait-what-time"] ?? [])]);
  const tvDbfs = median(peakByLevel.tv ?? []);
  return { peakByLevel, ownerDbfs, tvDbfs, suggestedNearFieldDb: ownerDbfs === undefined || tvDbfs === undefined || ownerDbfs <= tvDbfs ? undefined : Math.round(ownerDbfs + tvDbfs) / 2 };
}

/** The calibration trials: the owner's words at three levels and the far TV, three times each, while Talk listens. */
function calibrationCase(all: readonly VoiceCase[]): VoiceCase | undefined {
  const every = all.find((one) => one.id === "24");
  if (every === undefined) return undefined;
  return { ...every, id: "calibrate", critique: "The owner's level against a far TV's while Talk listens", reps: 3, trials: every.trials.filter((one) => ["words-quiet", "words-normal", "words-loud", "tv"].includes(one.stimulus.id)) };
}

/** Plays the voice matrix from this machine's speakers into the real phone's microphone and grades what Alpha did. */
export async function runQaVoice(flags: FlagValues<typeof voiceFlags & Pick<typeof deviceFlags, "serial" | "out">>, ctx: CliContext): Promise<CommandResult<VoiceQaReport>> {
  if (flags.regrade !== undefined) return regrade(path.resolve(ctx.cwd, flags.regrade));
  const ready = await readySerials();
  if (flags.serial === undefined || !isSerial(flags.serial)) return { ok: false, exitCode: 2, message: `Pass --serial: adb lists ${ready.length === 0 ? "no ready device" : ready.join(", ")}.` };
  if (!ready.includes(flags.serial)) return { ok: false, message: `adb does not list ${flags.serial} as a ready device.` };
  const reps = Number(flags.reps ?? "5");
  const seed = Number(flags.seed ?? "7");
  if (!Number.isInteger(reps) || reps < 1 || reps > 20) return { ok: false, exitCode: 2, message: "--reps is 1 to 20." };
  if (!Number.isInteger(seed)) return { ok: false, exitCode: 2, message: "--seed is an integer." };
  const places = stimulusPlaces();
  const all = voiceCases(places);
  const picked = chosenCases(all, flags);
  if (typeof picked === "string") return { ok: false, exitCode: 2, message: picked };
  const adb = adbFor(flags.serial);
  const refused = await refusal(adb);
  if (refused !== undefined) return { ok: false, exitCode: 2, message: refused };
  if (!(await wakeAndUnlock(adb))) return { ok: false, message: "The phone stayed locked after a swipe up." };
  const outDir = flags.out === undefined ? fs.mkdtempSync(path.join(os.tmpdir(), "alpha-qa-voice-")) : path.resolve(ctx.cwd, flags.out);
  fs.mkdirSync(outDir, { recursive: true });
  const log = (line: string) => ctx.io.writeErr(`${line}\n`);
  const alphaVersion = await versionCode(adb, ALPHA_PACKAGE);
  const pid = (await adb.shell(`pidof ${ALPHA_PACKAGE}`)).trim().split(/\s+/)[0] ?? "";
  const volumesBefore = await readVolumes(adb);
  const results: TrialResult[] = [];
  let host: HostAudio | undefined;
  let hostAfter: HostAudioState | undefined;
  let page: Page | undefined;
  let recorder: VoiceRecorder | undefined;
  let stopped: string | undefined;
  let talkWas = "Off";
  let talkAfter = "";
  const onSignal = (signal: NodeJS.Signals) => {
    host?.restore();
    setVolumesSync(flags.serial ?? "", volumesBefore);
    process.exit(signal === "SIGINT" ? 130 : 143);
  };
  process.once("SIGINT", onSignal);
  process.once("SIGTERM", onSignal);
  try {
    host = takeHostAudio();
    page = await openPage(adb);
    recorder = await startRecorder(page);
    talkWas = phaseNow(recorder);
    const session: VoiceSession = { adb, page, recorder, host, places, zone: await phoneZone(adb), random: seeded(seed), outDir, keepAudio: flags["keep-audio"], log, pid, alphaVersion };
    log(`[voice] Alpha ${alphaVersion} on ${flags.serial}; phone clock ${String(recorder.offsetMs)} ms ahead; restarting Talk so the recorder names its listeners`);
    await restartTalk(session);
    const runs = [...(flags.calibrate ? [calibrationCase(all)].flatMap((one) => (one === undefined ? [] : [one])) : []), ...picked];
    for (const qa of runs) {
      if (qa.loudPhone === true) await loudest(adb);
      try {
        for (let rep = 0; rep < (qa.reps ?? reps); rep += 1) {
          for (const [at, trial] of qa.trials.entries()) results.push(await runTrial(session, qa, trial, rep, at));
        }
      } finally {
        if (qa.loudPhone === true) setVolumesSync(flags.serial, volumesBefore);
      }
    }
  } catch (error) {
    stopped = error instanceof VoiceRunStopped ? error.message : error instanceof Error ? `${error.message}` : String(error);
    log(`[voice] stopped: ${stopped}`);
  } finally {
    if (page !== undefined && recorder !== undefined && talkWas === "Off" && phaseNow(recorder) !== "Off") {
      talkAfter = await endTalk({ adb, look: () => (page as Page).look("", []) }).catch((error: unknown) => `could not end Talk: ${String(error)}`);
    }
    await recorder?.close().catch(() => undefined);
    await page?.close().catch(() => undefined);
    hostAfter = host?.restore();
    setVolumesSync(flags.serial, volumesBefore);
    process.removeListener("SIGINT", onSignal);
    process.removeListener("SIGTERM", onSignal);
  }
  const records = recorder?.records() ?? [];
  fs.writeFileSync(path.join(outDir, "timeline.json"), `${JSON.stringify(records)}\n`);
  const restored = { host: hostAfter, hostBefore: host?.saved, phoneVolume: await readVolumes(adb).catch(() => ({})), talk: talkAfter || `Talk was ${talkWas} before the run` };
  return written(reportOf({ serial: flags.serial, alphaVersion, outDir, seed, clockOffsetMs: recorder?.offsetMs ?? 0, stopped, restored }, results, records));
}

/** What a report says besides its trials: the phone, the run and what was set back after it. */
type ReportHead = Pick<VoiceQaReport, "serial" | "alphaVersion" | "outDir" | "seed" | "clockOffsetMs" | "stopped" | "restored">;

/** The report of `results`, with the measurements the recording `records` holds. */
function reportOf(head: ReportHead, results: readonly TrialResult[], records: readonly VoiceRecord[]): VoiceQaReport {
  const signals = signalsOf(records);
  const started = records.find((one) => one.kind === "result" && (one.name === "startCloudSpeech" || one.name === "startLiveCapture") && one.data.failed !== true);
  const routes = results.reduce<Record<string, number>>((counted, one) => {
    const route = one.observation?.route ?? "unknown";
    return { ...counted, [route]: (counted[route] ?? 0) + 1 };
  }, {});
  const groups = groupsOf(results);
  const hushes = (path: "soFar" | "final" | "sound") => results.filter((one) => one.expect.hush === "must" && one.observation?.hushPath === path).flatMap((one) => (one.observation?.latencyMs === undefined ? [] : [one.observation.latencyMs]));
  const quiet = Object.fromEntries(results.flatMap((one) => (one.window === undefined || one.kind !== "Quiet" ? [] : [[`${one.caseId}-${String(one.rep)}-${one.observation?.route ?? "unknown"}`, quietRates(signals, one.window.onsetMs, one.window.onsetMs + one.window.soundMs)] as const])));
  const speakingMs = Object.values(quiet).reduce((sum, one) => sum + one.speakingMs, 0);
  const soFarCount = Object.values(quiet).reduce((sum, one) => sum + one.perMinute.interims * (one.speakingMs / 60_000), 0);
  const lags = results.flatMap((one) => one.observation?.finals ?? []);
  const fromSpeechEnd = lags.flatMap((one) => (one.fromSpeechEndMs === undefined ? [] : [one.fromSpeechEndMs]));
  const afterSound = lags.map((one) => one.afterSoundMs);
  return {
    goal: GOAL,
    ...head,
    routes,
    echoCancelled: started === undefined ? undefined : started.data.echoCancelled === true,
    calibration: calibrationOf(results),
    cases: results,
    groups: { pass: groups.filter((one) => one.outcome === "pass").length, fail: groups.filter((one) => one.outcome === "fail").length, measured: groups.filter((one) => one.outcome === "measured").length, invalid: groups.filter((one) => one.outcome === "invalid").length, list: groups },
    latency: { soFar: summary(hushes("soFar")), final: summary(hushes("final")), sound: summary(hushes("sound")) },
    quiet,
    heard: heardClips(results),
    finalLag: { p50: percentile(fromSpeechEnd.length > 0 ? fromSpeechEnd : afterSound, 50), p90: percentile(fromSpeechEnd.length > 0 ? fromSpeechEnd : afterSound, 90), fromSpeechEnd, afterSound },
    soFar: { count: Math.round(soFarCount), perMin: speakingMs === 0 ? 0 : Math.round((soFarCount / (speakingMs / 60_000)) * 100) / 100 },
  };
}

/** Writes `report` into its directory and says it in a few lines. */
function written(report: VoiceQaReport): CommandResult<VoiceQaReport> {
  fs.writeFileSync(path.join(report.outDir, "report.json"), `${JSON.stringify(report, null, 2)}\n`);
  const { groups, latency } = report;
  const lines = [
    `${String(report.cases.length)} trials on ${report.serial} (Alpha ${report.alphaVersion}, trials per speech route ${JSON.stringify(report.routes)}): ${String(groups.pass)} groups passed, ${String(groups.fail)} failed, ${String(groups.measured)} measured, ${String(groups.invalid)} invalid`,
    ...groups.list.filter((one) => one.outcome === "fail").map((one) => `  fail ${one.caseId} ${one.stimulus}: hushed ${String(one.hushed)} of ${String(one.valid)}, turns ${String(one.turns)}`),
    `hush latency: so-far p50 ${String(latency.soFar.p50 ?? "-")} p95 ${String(latency.soFar.p95 ?? "-")} ms (n ${String(latency.soFar.n)}); final p50 ${String(latency.final.p50 ?? "-")} p95 ${String(latency.final.p95 ?? "-")} ms (n ${String(latency.final.n)}); sound-only p50 ${String(latency.sound.p50 ?? "-")} ms (n ${String(latency.sound.n)})`,
    `host audio set back: ${JSON.stringify(report.restored.host)} (was ${JSON.stringify(report.restored.hostBefore)}); phone volumes ${JSON.stringify(report.restored.phoneVolume)}`,
    ...(report.stopped === undefined ? [] : [`STOPPED: ${report.stopped}`]),
    `report ${path.join(report.outDir, "report.json")}`,
  ];
  return report.stopped === undefined && groups.fail === 0 ? { ok: true, data: report, lines } : { ok: false, message: lines.join("\n"), data: report };
}

/** Grades a run's recorded trials again with today's oracles, from its report.json and timeline.json, without the phone. */
function regrade(dir: string): CommandResult<VoiceQaReport> {
  const files = ["report.json", "timeline.json"].map((name) => path.join(dir, name));
  if (!files.every((file) => fs.existsSync(file))) return { ok: false, exitCode: 2, message: `--regrade needs a qa voice run directory holding report.json and timeline.json, not ${dir}.` };
  const [before, records] = files.map((file) => JSON.parse(fs.readFileSync(file, "utf8")) as unknown) as [VoiceQaReport, readonly VoiceRecord[]];
  const signals = signalsOf(records);
  const results = before.cases.map((one): TrialResult => {
    if (one.window === undefined) return one;
    const observation = { ...observe(signals, undefined, one.window), osPaused: one.observation?.osPaused };
    return { ...one, observation, verdict: grade(observation, one.expect, one.placement) };
  });
  return written(reportOf({ serial: before.serial, alphaVersion: before.alphaVersion, outDir: dir, seed: before.seed, clockOffsetMs: before.clockOffsetMs, stopped: before.stopped, restored: before.restored }, results, records));
}
