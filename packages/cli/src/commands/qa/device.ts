import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { CliContext, CommandResult, FlagSpecs, FlagValues } from "../../runner.ts";
import { type Adb, adbFor, ALPHA_PACKAGE, isSerial, readySerials, versionCode } from "./device-adb.ts";
import { list, record, text } from "./device-data.ts";
import { type DeviceCaseResult, runDeviceCase } from "./device-run.ts";
import { type PhoneSettings, readSettings, restoreSettings, type SideEffect, sideEffectsOf } from "./device-settings.ts";
import { agentStateDir, phoneClock } from "./device-store.ts";
import { unjudged } from "./evaluate.ts";
import { clockClause, conversations, loadMatrix, matrixDirectory, pickCases, type QaCase } from "./matrix.ts";

/** A case's result in the report, with the Alpha version it ran on, since reruns into one directory add to it. */
export type ReportedCase = DeviceCaseResult & { readonly alphaVersion: string };

/** What the runs of the matrix into one directory found on the phone: the latest result of every case run there. */
export interface DeviceQaReport {
  readonly serial: string;
  readonly alphaVersion: string;
  readonly outDir: string;
  readonly problems: readonly string[];
  readonly counts: Readonly<Record<DeviceCaseResult["status"], number>>;
  readonly results: readonly ReportedCase[];
  /** The owner's settings before the latest run, what it changed, and what could not be set back after it. */
  readonly settings: { readonly before: PhoneSettings; readonly changed: readonly string[]; readonly notRestored: readonly string[] };
  /** What the latest run left on the phone or in the agent, for the owner to keep or remove. */
  readonly sideEffects: readonly SideEffect[];
}

const STATUSES = ["pass", "fail", "error", "skipped", "needs-setup"] as const satisfies readonly DeviceCaseResult["status"][];

/** The results an earlier run left in `file`, kept unless this run says the same case again. */
function earlierResults(file: string): readonly ReportedCase[] {
  if (!fs.existsSync(file)) return [];
  const { results, alphaVersion } = record(JSON.parse(fs.readFileSync(file, "utf8")) as unknown);
  return list(results).filter((one): one is ReportedCase => typeof record(one).id === "string" && STATUSES.includes(record(one).status as DeviceCaseResult["status"]))
    .map((one) => ({ ...one, alphaVersion: text(one.alphaVersion) || text(alphaVersion) }));
}

/** The flags of `qa device`; `qa run` reads area, only, timeout and matrix too. */
export const deviceFlags = {
  area: { kind: "string", description: "Only this area's cases (matrix/<area>.json)" },
  only: { kind: "string", description: "Only these case ids, comma-separated, each after the cases it follows" },
  serial: { kind: "string", description: "device: adb serial of the phone (default: the one ready device)" },
  out: { kind: "string", description: "device: directory for screenshots and report.json (default: a new one under the system temp directory)" },
  timeout: { kind: "string", description: "Seconds to wait for a reply to settle (default: 120)" },
  matrix: { kind: "string", description: "Directory of matrix files (default: packages/cli/src/commands/qa/matrix)" },
} as const satisfies FlagSpecs;

/** Removes the screenshots of `result`, a record the report does not keep, so no picture outlives its record. */
function dropScreenshots(result: DeviceCaseResult) {
  for (const file of [result.device?.screenshot, result.device?.viewScreenshot, result.device?.reviewScreenshot]) if (file !== undefined) fs.rmSync(file, { force: true });
}

/** `qa` as skipped where the time of day its fixture asks for does not hold on the phone's clock, which keeps the phone's own time zone. */
async function outOfHours(adb: Adb, qa: QaCase): Promise<DeviceCaseResult | undefined> {
  const wanted = clockClause(qa.fixture);
  if (wanted === undefined) return undefined;
  const clock = await phoneClock(adb);
  return wanted.holds(clock.minutes) ? undefined : { id: qa.id, area: qa.area, prompt: qa.prompt, status: "skipped", checks: [], skipped: `its fixture needs "${wanted.clause}", and the phone's clock reads ${clock.reads}` };
}

/** A case the matrix says the owner's own phone never hears, skipped with its reason. */
function heldBack(qa: QaCase): DeviceCaseResult | undefined {
  return qa.device.skip === undefined ? undefined : { id: qa.id, area: qa.area, prompt: qa.prompt, status: "skipped", checks: [], skipped: qa.device.skip };
}

function line(result: DeviceCaseResult): string {
  const seen = result.observed;
  const did = [...(seen?.actions ?? []), ...(result.device?.turn?.operations ?? []).map((operation) => `${operation.type}:${operation.phase}`)].join(", ");
  const cards = (seen?.cards ?? []).map((card) => `"${card.title}" ${card.ended}`).join(", ");
  const head = `[${result.status.toUpperCase()}] ${result.id}: ${JSON.stringify(result.prompt)} -> ${[...new Set(seen?.views ?? [])].slice(0, 6).join(" / ") || "?"}${did ? ` did ${did}` : ""}${cards ? ` card ${cards}` : ""} reply ${JSON.stringify((seen?.reply ?? "").replaceAll("\n", " ").slice(0, 140))}`;
  return [head, ...(result.skipped === undefined ? [] : [`    ${result.skipped}`]), ...(result.leftovers ?? []).map((left) => `    left on the phone: ${left}`), ...result.checks.filter((check) => check.verdict === "fail").map((check) => `    x ${check.name}: ${check.reason}`)].join("\n");
}

/** Says the chosen matrix cases to Ask Alpha on the real phone, one after another, and never approves a card. */
export async function runQaDevice(flags: FlagValues<typeof deviceFlags>, ctx: CliContext): Promise<CommandResult<DeviceQaReport>> {
  const ready = await readySerials();
  const serial = flags.serial ?? (ready.length === 1 ? ready[0] : undefined);
  if (serial === undefined || !isSerial(serial)) return { ok: false, exitCode: 2, message: `Pass --serial: adb lists ${ready.length === 0 ? "no ready device" : ready.join(", ")}.` };
  if (!ready.includes(serial)) return { ok: false, message: `adb does not list ${serial} as a ready device.` };
  const timeoutMs = Number(flags.timeout ?? "120") * 1000;
  if (!Number.isFinite(timeoutMs) || timeoutMs <= 0) return { ok: false, exitCode: 2, message: `--timeout takes seconds, not "${String(flags.timeout)}".` };
  const matrixDir = matrixDirectory(ctx.rootDir, ctx.cwd, flags.matrix);
  const matrix = loadMatrix(matrixDir);
  const { picked, unknown } = pickCases(matrix.cases, { ...(flags.area === undefined ? {} : { area: flags.area }), ...(flags.only === undefined ? {} : { only: flags.only }) });
  if (unknown.length > 0) return { ok: false, exitCode: 2, message: `No case ${unknown.join("; ")} in ${matrixDir}.` };
  if (picked.length === 0) return { ok: false, exitCode: 2, message: `No case in ${matrixDir} matches${flags.area ? ` --area ${flags.area}` : ""}${flags.only ? ` --only ${flags.only}` : ""}.` };
  const chosen = new Set(picked.map((one) => one.id));
  const outDir = flags.out === undefined ? fs.mkdtempSync(path.join(os.tmpdir(), "alpha-qa-device-")) : path.resolve(ctx.cwd, flags.out);
  fs.mkdirSync(outDir, { recursive: true });
  const adb = adbFor(serial);
  const session = { adb, rootDir: ctx.rootDir, outDir, stateDir: await agentStateDir(adb), timeoutMs };
  const alphaVersion = await versionCode(adb, ALPHA_PACKAGE);
  const before = await readSettings(adb);
  const results = new Map<string, DeviceCaseResult>();
  for (const problem of matrix.problems) ctx.io.writeErr(`[qa] matrix: ${problem}\n`);
  for (const talk of conversations(matrix.cases, chosen)) {
    let broken: string | undefined;
    for (const [at, qa] of talk.entries()) {
      const result: DeviceCaseResult = broken === undefined
        ? heldBack(qa) ?? await outOfHours(adb, qa) ?? await runDeviceCase(session, qa, at === 0)
        : { id: qa.id, area: qa.area, prompt: qa.prompt, status: "skipped", checks: [], skipped: `It follows ${broken}, which could not run.` };
      if (result.status === "error" || result.status === "needs-setup" || result.status === "skipped") broken = qa.id;
      if (!chosen.has(qa.id) || results.has(qa.id)) {
        dropScreenshots(result);
        continue;
      }
      results.set(qa.id, result);
      if (!ctx.json) ctx.io.writeErr(`${line(result)}\n`);
    }
  }
  const lit = [...results.values()].some((result) => (result.leftovers ?? []).some((left) => /torch|flashlight/i.test(left)));
  const settings = { before, ...(await restoreSettings(adb, before, lit)) };
  const file = path.join(outDir, "report.json");
  const order = new Map(matrix.cases.map((one, at) => [one.id, at]));
  const earlier = earlierResults(file);
  for (const replaced of earlier.filter((one) => results.has(one.id))) dropScreenshots(replaced);
  const latest = new Map([...earlier, ...[...results.values()].map((result) => ({ ...result, alphaVersion }))].map((one) => [one.id, one]));
  const reported = [...latest.values()].sort((one, other) => (order.get(one.id) ?? order.size) - (order.get(other.id) ?? order.size));
  const tally = (of: readonly DeviceCaseResult[]) => Object.fromEntries(STATUSES.map((status) => [status, of.filter((result) => result.status === status).length])) as Record<DeviceCaseResult["status"], number>;
  const counts = tally(reported);
  const report: DeviceQaReport = { serial, alphaVersion, outDir, problems: matrix.problems, counts, results: reported, settings, sideEffects: sideEffectsOf(reported) };
  fs.writeFileSync(file, `${JSON.stringify(report, null, 2)}\n`);
  const open = (of: readonly DeviceCaseResult[]) => of.filter((result) => result.status === "pass" && unjudged(result.checks).length > 0).length;
  const said = (of: Record<DeviceCaseResult["status"], number>, total: number, left: number) =>
    `${String(of.pass)} passed (${String(left)} with the state left to a person), ${String(of.fail)} failed, ${String(of["needs-setup"])} need setup, ${String(of.error)} could not run, ${String(of.skipped)} skipped of ${String(total)}`;
  const run = tally([...results.values()]);
  const summary = [
    `${said(run, results.size, open([...results.values()]))} on ${serial} (Alpha ${alphaVersion}); screenshots in ${outDir}`,
    `report.json holds the latest result of ${String(reported.length)} cases: ${said(counts, reported.length, open(reported))}`,
    settings.changed.length === 0 ? "the run changed none of the owner's settings" : `settings the run changed: ${settings.changed.join("; ")}${settings.notRestored.length === 0 ? ", all set back" : `; NOT set back: ${settings.notRestored.join("; ")}`}`,
    `${String(report.sideEffects.length)} side effects left on the phone or in the agent, listed in report.json sideEffects`,
    `${String([...results.values()].filter((result) => (result.leftovers ?? []).length > 0).length)} cases of this run left something on the phone, listed in each result's leftovers`,
  ];
  return run.pass === results.size ? { ok: true, data: report, lines: summary } : { ok: false, message: summary.join("\n"), data: report };
}
