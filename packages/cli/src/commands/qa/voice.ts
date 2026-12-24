import { execFileSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { CliContext, CommandResult, FlagSpecs, FlagValues } from "../../runner.ts";
import { type Adb, adbFor, ALPHA_PACKAGE, isSerial, readySerials, versionCode, wakeAndUnlock } from "./device-adb.ts";
import { openPage, type Page } from "./device-page.ts";
import { endTalk } from "./device-talk.ts";
import type { deviceFlags } from "./device.ts";
import { ruleOf, type VoiceCase, voiceCases } from "./voice-cases.ts";
import { phoneZone } from "./voice-dumpsys.ts";
import { type HostAudio, type HostAudioState, takeHostAudio } from "./voice-host-audio.ts";
import { record, text } from "./device-data.ts";
import { grade, gradePair, groupOutcome, observe, percentile, phaseFor, type QuietRates, quietRates, type Route, signalsOf, talkEndedBetween, wordErrorRate } from "./voice-oracles.ts";
import { startRecorder, type VoiceRecord, type VoiceRecorder } from "./voice-recorder.ts";
import { phaseNow, restartTalk, runTrial, secondUnplayed, seeded, type TrialResult, type VoiceSession, VoiceRunStopped } from "./voice-run.ts";
import { stimulusPlaces } from "./voice-stimuli.ts";

/** The flags of `qa voice`, beside `serial` and `out` of `qa device`. */
export const voiceFlags = {
  cases: { kind: "string", description: "voice: comma-separated case ids of the voice matrix (default: all)" },
  reps: { kind: "string", description: "voice: reps of each case, 1 to 20 (default 5; case 24 runs once)" },
  seed: { kind: "string", description: "voice: seed of the placement jitter (default 7)" },
  calibrate: { kind: "boolean", description: "voice: first measure the owner's and a far TV's level while Talk listens" },
  baseline: { kind: "boolean", description: "voice: run only cases 24 and 1, the baseline of today's build" },
  "keep-audio": { kind: "boolean", description: "voice: keep this machine's microphone recording of each trial" },
  placement: { kind: "string", description: "voice: where the phone sits against this machine's speakers and microphone, written into the report (for example '40 cm in front of the left speaker, screen up')" },
  regrade: { kind: "string", description: "voice: grade the run in this directory again from its report.json and timeline.json, without the phone" },
} as const satisfies FlagSpecs;

const GOAL = "In Talk, Alpha stops speaking only when the owner says recognised words over it; sounds without words, sound tags and Alpha's own echo never stop it nor become a turn; a far TV should not interrupt it.";
const ASSISTANT_STREAMS = [3, 11] as const;

/** One stimulus of one case across its reps, as the report counts it, apart per recognizer where the case holds one to its own rule. */
export interface VoiceGroup {
  readonly caseId: string;
  readonly stimulus: string;
  readonly heldOn?: Route;
  readonly verdictKind: string;
  readonly outcome: "pass" | "fail" | "measured" | "invalid" | "unheard";
  readonly hushed: number;
  readonly turns: number;
  readonly valid: number;
  readonly unheard: number;
}

/** The owner's and a far voice's peak level on one recognizer's capture, from the trials that played them while Talk listened. */
export interface RouteLevels {
  readonly peakByLevel: Readonly<Record<string, readonly number[]>>;
  readonly ownerDbfs: number | undefined;
  readonly tvDbfs: number | undefined;
}

/**
 * The levels per recognizer, never mixed: the Cloud relay's level events and the phone recognizer's frame peaks are
 * different pipelines. The near-field gate applies only on the phone's own recognizer, so only its levels suggest one.
 */
export interface Calibration {
  readonly byRoute: Readonly<Record<string, RouteLevels>>;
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
  /** Turns of one or two words that are neither the clip's words nor Alpha's echo, which Alpha was not speaking to make: the recognizer's own. */
  readonly stray: readonly string[];
  /** Finals and turns that came once Alpha replied to the clip's turn, which the clip did not make. */
  readonly afterReply: { readonly finals: readonly string[]; readonly sent: readonly string[] };
  readonly wer: number | undefined;
  readonly finalAfterSoundMs: number | undefined;
  readonly peakDbfs: number | undefined;
}

/** What `qa voice` found on the phone. */
export interface VoiceQaReport {
  readonly goal: string;
  readonly serial: string;
  readonly alphaVersion: string;
  /** The eliza commit of this checkout's eliza.lock.json: the APK carries none, so it is the pin the run was made from, not proof of the APK's. */
  readonly elizaCommit: string;
  /** Where the phone sat against this machine's speakers, as the owner gave it with --placement. */
  readonly placement: string;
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
  readonly groups: { readonly pass: number; readonly fail: number; readonly measured: number; readonly invalid: number; readonly unheard: number; readonly list: readonly VoiceGroup[] };
  readonly latency: { readonly soFar: LatencySummary; readonly final: LatencySummary; readonly sound: LatencySummary };
  readonly quiet: Readonly<Record<string, QuietRates>>;
  readonly heard: readonly HeardClip[];
  readonly finalLag: Readonly<Record<string, FinalLag>>;
  /** The design's pass thresholds this run broke: hush latency and the pause between sentences against case 1's. */
  readonly thresholds: readonly string[];
  readonly soFar: { readonly count: number; readonly perMin: number };
}

/** How long a recognizer's finals took on one route: from the voice detector's speech end where it reports it, else from the stimulus's end. */
export interface FinalLag {
  readonly from: "speechEnd" | "soundEnd";
  readonly n: number;
  readonly p50: number | undefined;
  readonly p90: number | undefined;
  readonly max: number | undefined;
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

/** Sets the phone's volumes back as far as it still answers, and logs what it could not. */
function setVolumesBack(serial: string, volumes: Readonly<Record<string, number>>, log: (line: string) => void): void {
  for (const [stream, level] of Object.entries(volumes)) {
    if (!Number.isFinite(level)) continue;
    try {
      execFileSync("adb", ["-s", serial, "shell", `cmd audio set-volume ${stream} ${String(level)}`], { stdio: "ignore", timeout: 10_000 });
    } catch (error) {
      log(`[voice] could not set stream ${stream} back to ${String(level)}: ${String(error)}`);
    }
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

/** Every graded stimulus of `results`: each trial, and the second stimulus of a paired one. */
function trialsOf(results: readonly TrialResult[]): readonly TrialResult[] {
  return results.flatMap((one) => (one.then === undefined ? [one] : [one, { ...one, stimulus: one.then.stimulus, window: one.then.window, heard: one.then.heard, observation: one.then.observation, ...(one.then.script === undefined ? {} : { script: one.then.script }) }]));
}

function groupsOf(results: readonly TrialResult[]): readonly VoiceGroup[] {
  const keyOf = (one: TrialResult) => `${one.caseId}\u0000${one.stimulus}\u0000${one.heldOn ?? ""}`;
  const keys = [...new Set(results.map(keyOf))];
  return keys.map((key) => {
    const of = results.filter((one) => keyOf(one) === key);
    const first = of[0];
    const valid = of.filter((one) => one.verdict.outcome === "pass" || one.verdict.outcome === "fail");
    return {
      caseId: first?.caseId ?? "",
      stimulus: first?.stimulus ?? "",
      ...(first?.heldOn === undefined ? {} : { heldOn: first.heldOn }),
      verdictKind: first?.verdictKind ?? "hard",
      outcome: first === undefined ? "invalid" : groupOutcome(first.verdictKind, first.expect, of.map((one) => one.verdict)),
      hushed: valid.filter((one) => one.observation?.hushAt !== undefined).length,
      turns: valid.filter((one) => (one.observation?.sent.length ?? 0) > 0).length,
      valid: valid.length,
      unheard: of.filter((one) => one.verdict.outcome === "unheard").length,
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
      stray: seen?.strayTurns ?? [],
      afterReply: seen?.afterReply ?? { finals: [], sent: [] },
      wer: one.script === undefined ? undefined : Math.round(wordErrorRate(heardText, one.script) * 100) / 100,
      finalAfterSoundMs: seen?.finals[0]?.afterSoundMs,
      peakDbfs: seen?.peakDbfs,
    };
  });
}

const OWNER_LEVELS = ["words-normal", "sentence", "wait-what-time"] as const;

function calibrationOf(results: readonly TrialResult[]): Calibration {
  const levels = ["words-quiet", "words-normal", "words-loud", "sentence", "wait-what-time", "tv"];
  const routes = [...new Set(results.flatMap((one) => (one.observation?.route === undefined ? [] : [one.observation.route])))];
  const byRoute = Object.fromEntries(routes.map((route): [Route, RouteLevels] => {
    const peakByLevel = Object.fromEntries(levels.map((id) => [id, results.filter((one) => one.stimulus === id && one.placement === "Listening" && one.observation?.route === route).flatMap((one) => (one.observation?.peakDbfs === undefined ? [] : [one.observation.peakDbfs]))]));
    return [route, { peakByLevel, ownerDbfs: median(OWNER_LEVELS.flatMap((id) => peakByLevel[id] ?? [])), tvDbfs: median(peakByLevel.tv ?? []) }];
  }));
  const phone = byRoute.phone;
  const owner = phone?.ownerDbfs;
  const tv = phone?.tvDbfs;
  return { byRoute, suggestedNearFieldDb: owner === undefined || tv === undefined || owner <= tv ? undefined : Math.round(owner + tv) / 2 };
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
  const audioDir = path.join(outDir, "audio");
  const dropAudio = () => {
    if (!flags["keep-audio"]) fs.rmSync(audioDir, { recursive: true, force: true });
  };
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
  const abort = new AbortController();
  let interrupted: NodeJS.Signals | undefined;
  const onSignal = (signal: NodeJS.Signals) => {
    if (interrupted === undefined) {
      interrupted = signal;
      log(`[voice] ${signal}: ending Talk and setting the audio back; send it again to exit at once`);
      abort.abort(new VoiceRunStopped(`interrupted by ${signal}`));
      return;
    }
    host?.restore();
    setVolumesBack(flags.serial ?? "", volumesBefore, log);
    dropAudio();
    process.exit(signal === "SIGINT" ? 130 : 143);
  };
  process.on("SIGINT", onSignal);
  process.on("SIGTERM", onSignal);
  try {
    host = takeHostAudio();
    page = await openPage(adb);
    recorder = await startRecorder(page, abort.signal);
    talkWas = phaseNow(recorder);
    const session: VoiceSession = { adb, page, recorder, host, places, zone: await phoneZone(adb), random: seeded(seed), outDir, keepAudio: flags["keep-audio"], log, pid, alphaVersion, signal: abort.signal };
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
        if (qa.loudPhone === true) setVolumesBack(flags.serial, volumesBefore, log);
      }
    }
  } catch (error) {
    stopped = interrupted !== undefined ? `interrupted by ${interrupted}` : error instanceof Error ? error.message : String(error);
    log(`[voice] stopped: ${stopped}`);
  } finally {
    if (page !== undefined && recorder !== undefined && talkWas === "Off" && phaseNow(recorder) !== "Off") {
      const openPage = page;
      talkAfter = await endTalk({ adb, look: () => openPage.look("", []) }).catch((error: unknown) => `could not end Talk: ${String(error)}`);
    }
    await recorder?.close().catch(() => undefined);
    await page?.close().catch(() => undefined);
    hostAfter = host?.restore();
    setVolumesBack(flags.serial, volumesBefore, log);
    dropAudio();
    process.removeListener("SIGINT", onSignal);
    process.removeListener("SIGTERM", onSignal);
  }
  const records = recorder?.records() ?? [];
  fs.writeFileSync(path.join(outDir, "timeline.json"), `${JSON.stringify(records)}\n`);
  const restored = { host: hostAfter, hostBefore: host?.saved, phoneVolume: await readVolumes(adb).catch(() => ({})), talk: talkAfter || `Talk was ${talkWas} before the run` };
  return written(reportOf({ serial: flags.serial, alphaVersion, elizaCommit: elizaCommitOf(ctx.rootDir), placement: flags.placement ?? "unstated", outDir, seed, clockOffsetMs: recorder?.offsetMs ?? 0, stopped, restored }, results, records), "report.json");
}

/** The commit `eliza.lock.json` of the checkout at `root` pins. */
function elizaCommitOf(root: string): string {
  const lock = path.join(root, "eliza.lock.json");
  return fs.existsSync(lock) ? text(record(JSON.parse(fs.readFileSync(lock, "utf8")) as unknown).commit) : "";
}

/** What a report says besides its trials: the phone, the run and what was set back after it. */
type ReportHead = Pick<VoiceQaReport, "serial" | "alphaVersion" | "elizaCommit" | "placement" | "outDir" | "seed" | "clockOffsetMs" | "stopped" | "restored">;

const SO_FAR_P50_MS = 800;
const SO_FAR_P95_MS = 1200;
const FINAL_P95_MS = 1600;
const GAP_OVER_QUIET_MS = 150;

/** How long finals took on each route, from the voice detector's speech end where the route reports it. */
function finalLags(trials: readonly TrialResult[]): Readonly<Record<string, FinalLag>> {
  const routes = [...new Set(trials.map((one) => one.observation?.route ?? "unknown"))];
  return Object.fromEntries(routes.flatMap((route) => {
    const finals = trials.filter((one) => (one.observation?.route ?? "unknown") === route).flatMap((one) => one.observation?.finals ?? []);
    const fromSpeechEnd = finals.flatMap((one) => (one.fromSpeechEndMs === undefined ? [] : [one.fromSpeechEndMs]));
    const from = fromSpeechEnd.length > 0 ? "speechEnd" : "soundEnd";
    const values = from === "speechEnd" ? fromSpeechEnd : finals.map((one) => one.afterSoundMs);
    return values.length === 0 ? [] : [[route, { from, n: values.length, p50: percentile(values, 50), p90: percentile(values, 90), max: Math.max(...values) }] as const];
  }));
}

/** The pause between sentences in each never-hush trial over Alpha against case 1's on the same route, where both were measured. */
function gapBreaks(trials: readonly TrialResult[]): readonly string[] {
  const gapOf = (one: TrialResult) => (one.verdict.outcome === "pass" || one.verdict.outcome === "fail" ? one.observation?.playbackGapMaxMs : undefined);
  const quiet = (route: string) => trials.filter((one) => one.caseId === "1" && one.observation?.route === route).flatMap((one) => { const gap = gapOf(one); return gap === undefined ? [] : [gap]; });
  return trials.flatMap((one) => {
    const gap = gapOf(one);
    const route = one.observation?.route;
    if (gap === undefined || route === undefined || one.caseId === "1" || one.expect.hush !== "never" || !phaseFor(one.placement).includes("Speaking")) return [];
    const base = quiet(route);
    const limit = base.length === 0 ? undefined : Math.max(...base) + GAP_OVER_QUIET_MS;
    return limit !== undefined && gap > limit ? [`case ${one.caseId} ${one.stimulus} rep ${String(one.rep)}: a ${String(gap)} ms pause between sentences on the ${route} route, over case 1's ${String(limit - GAP_OVER_QUIET_MS)} ms + ${String(GAP_OVER_QUIET_MS)}`] : [];
  });
}

/** The report of `results`, with the measurements the recording `records` holds. */
function reportOf(head: ReportHead, results: readonly TrialResult[], records: readonly VoiceRecord[]): VoiceQaReport {
  const signals = signalsOf(records);
  const trials = trialsOf(results);
  const started = records.find((one) => one.kind === "result" && (one.name === "startCloudSpeech" || one.name === "startLiveCapture") && one.data.failed !== true);
  const routes = trials.reduce<Record<string, number>>((counted, one) => {
    const route = one.observation?.route ?? "unknown";
    return { ...counted, [route]: (counted[route] ?? 0) + 1 };
  }, {});
  const groups = groupsOf(results);
  const graded = (one: TrialResult) => one.verdict.outcome === "pass" || one.verdict.outcome === "fail";
  const hushes = (path: "soFar" | "final" | "sound") => trials.filter((one) => graded(one) && one.expect.hush === "must" && one.observation?.hushPath === path).flatMap((one) => (one.observation?.latencyMs === undefined ? [] : [one.observation.latencyMs]));
  const quiet = Object.fromEntries(results.flatMap((one) => (one.window === undefined || one.kind !== "Quiet" ? [] : [[`${one.caseId}-${String(one.rep)}-${one.observation?.route ?? "unknown"}`, quietRates(signals, one.window.onsetMs, one.window.onsetMs + one.window.soundMs)] as const])));
  const speakingMs = Object.values(quiet).reduce((sum, one) => sum + one.speakingMs, 0);
  const soFarCount = Object.values(quiet).reduce((sum, one) => sum + (one.perMinute.interims + one.perMinute.noWordInterims) * (one.speakingMs / 60_000), 0);
  const latency = { soFar: summary(hushes("soFar")), final: summary(hushes("final")), sound: summary(hushes("sound")) };
  const over = (name: string, value: number | undefined, limit: number) => (value !== undefined && value > limit ? [`${name} ${String(value)} ms is over ${String(limit)} ms`] : []);
  return {
    goal: GOAL,
    ...head,
    routes,
    echoCancelled: started === undefined ? undefined : started.data.echoCancelled === true,
    calibration: calibrationOf(results),
    cases: results,
    groups: { pass: groups.filter((one) => one.outcome === "pass").length, fail: groups.filter((one) => one.outcome === "fail").length, measured: groups.filter((one) => one.outcome === "measured").length, invalid: groups.filter((one) => one.outcome === "invalid").length, unheard: groups.filter((one) => one.outcome === "unheard").length, list: groups },
    latency,
    quiet,
    heard: heardClips(results),
    finalLag: finalLags(trials),
    thresholds: [...over("so-far hush p50", latency.soFar.p50, SO_FAR_P50_MS), ...over("so-far hush p95", latency.soFar.p95, SO_FAR_P95_MS), ...over("final-path hush p95", latency.final.p95, FINAL_P95_MS), ...gapBreaks(trials)],
    soFar: { count: Math.round(soFarCount), perMin: speakingMs === 0 ? 0 : Math.round((soFarCount / (speakingMs / 60_000)) * 100) / 100 },
  };
}

/** A group that keeps the run from passing: a failure, or a hard group no trial could grade. */
const blocks = (group: VoiceGroup) => group.outcome === "fail" || (group.verdictKind === "hard" && (group.outcome === "invalid" || group.outcome === "unheard"));

/** Writes `report` as `file` in its directory and says it in a few lines. */
function written(report: VoiceQaReport, file: string): CommandResult<VoiceQaReport> {
  fs.writeFileSync(path.join(report.outDir, file), `${JSON.stringify(report, null, 2)}\n`);
  const { groups, latency } = report;
  const lines = [
    `${String(report.cases.length)} trials on ${report.serial} (Alpha ${report.alphaVersion}, eliza ${report.elizaCommit.slice(0, 12) || "unknown"}, phone ${report.placement}, trials per speech route ${JSON.stringify(report.routes)}): ${String(groups.pass)} groups passed, ${String(groups.fail)} failed, ${String(groups.measured)} measured, ${String(groups.invalid)} invalid, ${String(groups.unheard)} unheard`,
    ...groups.list.filter(blocks).map((one) => `  ${one.outcome} ${one.caseId} ${one.stimulus}${one.heldOn === undefined ? "" : ` on ${one.heldOn}`}: hushed ${String(one.hushed)} of ${String(one.valid)} graded, turns ${String(one.turns)}, unheard ${String(one.unheard)}`),
    `hush latency: so-far p50 ${String(latency.soFar.p50 ?? "-")} p95 ${String(latency.soFar.p95 ?? "-")} ms (n ${String(latency.soFar.n)}); final p50 ${String(latency.final.p50 ?? "-")} p95 ${String(latency.final.p95 ?? "-")} ms (n ${String(latency.final.n)}); sound-only p50 ${String(latency.sound.p50 ?? "-")} ms (n ${String(latency.sound.n)})`,
    ...report.thresholds.map((one) => `  over threshold: ${one}`),
    `host audio set back: ${JSON.stringify(report.restored.host)} (was ${JSON.stringify(report.restored.hostBefore)}); phone volumes ${JSON.stringify(report.restored.phoneVolume)}`,
    ...(report.stopped === undefined ? [] : [`STOPPED: ${report.stopped}`]),
    `report ${path.join(report.outDir, file)}`,
  ];
  return report.stopped === undefined && !groups.list.some(blocks) && report.thresholds.length === 0 ? { ok: true, data: report, lines } : { ok: false, message: lines.join("\n"), data: report };
}

/**
 * Grades a run's recorded trials again with today's oracles and case matrix, from its report.json and timeline.json,
 * without the phone, into report.regraded.json beside them; a trial the matrix no longer holds keeps its recorded rule.
 */
function regrade(dir: string): CommandResult<VoiceQaReport> {
  const files = ["report.json", "timeline.json"].map((name) => path.join(dir, name));
  if (!files.every((file) => fs.existsSync(file))) return { ok: false, exitCode: 2, message: `--regrade needs a qa voice run directory holding report.json and timeline.json, not ${dir}.` };
  const [before, records] = files.map((file) => JSON.parse(fs.readFileSync(file, "utf8")) as unknown) as [VoiceQaReport, readonly VoiceRecord[]];
  const signals = signalsOf(records);
  const matrix = voiceCases(stimulusPlaces());
  const results = before.cases.map((one): TrialResult => {
    const { heldOn: _was, ...recorded } = one;
    if (one.window === undefined) return { ...recorded, verdict: { ...one.verdict, always: false } };
    const trial = matrix.find((qa) => qa.id === one.caseId)?.trials.find((each) => each.stimulus.id === one.stimulus);
    const observation = { ...observe(signals, undefined, one.window, one.script), osPaused: one.observation?.osPaused };
    const rule: ReturnType<typeof ruleOf> = trial === undefined ? { expect: one.expect, verdict: one.verdictKind } : ruleOf(trial, observation.route);
    const held = { expect: rule.expect, verdictKind: rule.verdict, ...(rule.heldOn === undefined ? {} : { heldOn: rule.heldOn }) };
    const first = grade(observation, { expect: rule.expect, placement: one.placement, quiet: one.kind === "Quiet", host: one.heard });
    if (one.then === undefined) return { ...recorded, ...held, observation, verdict: trial?.then === undefined ? first : secondUnplayed(first) };
    const thenSeen = observe(signals, undefined, one.then.window, one.then.script);
    const thenVerdict = grade(thenSeen, { expect: trial?.then?.expect ?? one.expect, placement: "MidSentence", quiet: false, host: one.then.heard });
    return { ...recorded, ...held, observation, then: { ...one.then, observation: thenSeen, verdict: thenVerdict }, verdict: gradePair(first, thenVerdict, thenSeen, { first: one.script ?? "", second: one.then.script ?? "" }, !talkEndedBetween(signals, one.window.onsetMs, one.then.window.onsetMs)) };
  });
  return written(reportOf({ serial: before.serial, alphaVersion: before.alphaVersion, elizaCommit: before.elizaCommit ?? "", placement: before.placement ?? "unstated", outDir: dir, seed: before.seed, clockOffsetMs: before.clockOffsetMs, stopped: before.stopped, restored: before.restored }, results, records), "report.regraded.json");
}
