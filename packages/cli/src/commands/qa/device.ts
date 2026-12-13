import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { CliContext, CommandResult, FlagSpecs, FlagValues } from "../../runner.ts";
import { type Adb, adbFor, ALPHA_PACKAGE, pickSerial, versionCode } from "./device-adb.ts";
import { list, record, text } from "./device-data.ts";
import { type DeviceCaseResult, leftoversOf, runDeviceCase } from "./device-run.ts";
import { type PhoneSettings, readSettings, restoreSettings, type SideEffect, sideEffectsOf } from "./device-settings.ts";
import { agentStateDir, phoneClock } from "./device-store.ts";
import { unjudged } from "./evaluate.ts";
import { clockClause, deviceConversations, loadMatrix, matrixDirectory, pickCases, type QaCase } from "./matrix.ts";

/** A case's result in the report, with the Alpha version it ran on, since reruns into one directory add to it. */
export type ReportedCase = DeviceCaseResult & { readonly alphaVersion: string };

type AttemptEffect = SideEffect & { readonly attempt: number };
type DeviceAttempt = Pick<DeviceCaseResult, "id" | "status" | "leftovers"> & {
  readonly attempt: number;
  readonly forCase: string;
  readonly role: "selected" | "prerequisite" | "repeat";
};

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
  /** Every turn of the latest run in order. Missing leftovers means no turn was read. */
  readonly attempts: readonly DeviceAttempt[];
  /** Possible writes in the latest run, including prerequisite and repeated turns. */
  readonly sideEffects: readonly AttemptEffect[];
}

const STATUSES = ["pass", "fail", "error", "skipped", "needs-setup"] as const satisfies readonly DeviceCaseResult["status"][];

/** The results an earlier run left in `file`, kept unless this run says the same case again. */
export function earlierResults(file: string, serial: string): readonly ReportedCase[] {
  const entry = fs.lstatSync(file, { throwIfNoEntry: false });
  if (!entry) return [];
  if (!entry.isFile()) throw new Error("The QA report must be a regular file.");
  const { results, alphaVersion, serial: prior } = record(JSON.parse(fs.readFileSync(file, "utf8")) as unknown);
  if (prior !== serial) throw new Error("This QA directory belongs to a different or unknown device. Choose a separate --out directory.");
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
export function dropScreenshots(result: DeviceCaseResult, outDir: string) {
  const prefix = result.id.replace(/[^A-Za-z0-9._-]+/g, "_") + ".";
  for (const file of [result.device?.screenshot, result.device?.viewScreenshot, result.device?.reviewScreenshot]) {
    if (typeof file !== "string" || path.dirname(file) !== outDir) continue;
    const name = path.basename(file);
    if (!name.startsWith(prefix) || !/^\d{4}-\d\d-\d\dT\d\d-\d\d-\d\d-\d{3}Z\.(?:(?:view|review)\.)?png$/.test(name.slice(prefix.length))) continue;
    if (fs.lstatSync(file, { throwIfNoEntry: false })?.isFile()) fs.rmSync(file, { force: true });
  }
}

/** Retains a full result once per selected case and a compact record of every turn, including those with no score. */
export function deviceRunEvidence(chosen: ReadonlySet<string>, outDir: string) {
  const results = new Map<string, DeviceCaseResult>();
  const attempts: DeviceAttempt[] = [];
  const sideEffects: AttemptEffect[] = [];
  function add(result: DeviceCaseResult, forCase: string): boolean {
    const { id, status } = result;
    const role = !chosen.has(id) ? "prerequisite" : results.has(id) ? "repeat" : "selected";
    const turn = result.device?.turn;
    const attempt = attempts.length + 1;
    attempts.push({ attempt, id, forCase, role, status, ...(turn === undefined ? {} : { leftovers: leftoversOf(turn, false) }) });
    for (const { what, detail } of sideEffectsOf([result])) {
      sideEffects.push({ attempt, id, what, detail: role === "selected" ? detail : undefined });
    }
    if (role !== "selected") {
      dropScreenshots(result, outDir);
      return false;
    }
    results.set(id, result);
    return true;
  }
  const lit = () => attempts.some((one) => one.leftovers?.some((left) => /torch|flashlight/i.test(left)));
  let saved = false;
  return {
    results, attempts, sideEffects, add, lit,
    save(report: DeviceQaReport) {
      using scratch = fs.mkdtempDisposableSync(path.join(outDir, ".qa-"));
      const next = path.join(scratch.path, "report.json");
      fs.writeFileSync(next, JSON.stringify(report, null, 2) + "\n", { mode: 0o600 });
      fs.renameSync(next, path.join(outDir, "report.json"));
      saved = true;
    },
    [Symbol.dispose]() {
      if (!saved) for (const result of results.values()) dropScreenshots(result, outDir);
    },
  };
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
  const phoneFound = await pickSerial(flags.serial);
  if ("refused" in phoneFound) return { ok: false, ...(phoneFound.usage ? { exitCode: 2 } : {}), message: phoneFound.refused };
  const { serial } = phoneFound;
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
  const file = path.join(outDir, "report.json");
  const earlier = earlierResults(file, serial);
  const adb = adbFor(serial);
  const session = { adb, rootDir: ctx.rootDir, outDir, stateDir: await agentStateDir(adb), timeoutMs };
  const alphaVersion = await versionCode(adb, ALPHA_PACKAGE);
  const before = await readSettings(adb);
  using evidence = deviceRunEvidence(chosen, outDir);
  const { results, attempts, sideEffects, add, lit } = evidence;
  for (const problem of matrix.problems) ctx.io.writeErr(`[qa] matrix: ${problem}\n`);
  let settings: DeviceQaReport["settings"];
  try {
    for (const talk of deviceConversations(matrix.cases, chosen)) {
      let broken: string | undefined;
      for (const [at, qa] of talk.entries()) {
        const result: DeviceCaseResult = broken === undefined
          ? heldBack(qa) ?? await outOfHours(adb, qa) ?? await runDeviceCase(session, qa, at === 0)
          : { id: qa.id, area: qa.area, prompt: qa.prompt, status: "skipped", checks: [], skipped: `It follows ${broken}, which could not run.` };
        if (result.status === "error" || result.status === "needs-setup" || result.status === "skipped") broken = qa.id;
        if (add(result, talk.at(-1)?.id ?? qa.id) && !ctx.json) ctx.io.writeErr(`${line(result)}\n`);
      }
    }
  } finally {
    settings = { before, ...(await restoreSettings(adb, before, lit()).catch(() => ({
      changed: [], notRestored: ["Settings restoration failed. Check the phone manually."],
    }))) };
  }
  const order = new Map(matrix.cases.map((one, at) => [one.id, at]));
  const latest = new Map([...earlier, ...[...results.values()].map((result) => ({ ...result, alphaVersion }))].map((one) => [one.id, one]));
  const reported = [...latest.values()].sort((one, other) => (order.get(one.id) ?? order.size) - (order.get(other.id) ?? order.size));
  const tally = (of: readonly DeviceCaseResult[]) => Object.fromEntries(STATUSES.map((status) => [status, of.filter((result) => result.status === status).length])) as Record<DeviceCaseResult["status"], number>;
  const counts = tally(reported);
  const report: DeviceQaReport = { serial, alphaVersion, outDir, problems: matrix.problems, counts, results: reported, settings, attempts, sideEffects };
  evidence.save(report);
  for (const replaced of earlier.filter((one) => results.has(one.id))) dropScreenshots(replaced, outDir);
  const open = (of: readonly DeviceCaseResult[]) => of.filter((result) => result.status === "pass" && unjudged(result.checks).length > 0).length;
  const said = (of: Record<DeviceCaseResult["status"], number>, total: number, left: number) =>
    `${String(of.pass)} passed (${String(left)} with the state left to a person), ${String(of.fail)} failed, ${String(of["needs-setup"])} need setup, ${String(of.error)} could not run, ${String(of.skipped)} skipped of ${String(total)}`;
  const run = tally([...results.values()]);
  const summary = [
    `${said(run, results.size, open([...results.values()]))} on ${serial} (Alpha ${alphaVersion}); screenshots in ${outDir}`,
    `report.json holds the latest result of ${String(reported.length)} cases: ${said(counts, reported.length, open(reported))}`,
    settings.changed.length === 0 ? "No settings changes were recorded." : "Changed settings include " + settings.changed.join(", "),
    ...(settings.notRestored.length === 0 ? [] : ["Unrestored or unverified settings include " + settings.notRestored.join(", ")]),
    `${String(sideEffects.length)} possible changes on the phone or in the agent this run, listed in report.json sideEffects`,
    `${String(attempts.filter((one) => one.leftovers?.length).length)} turns with possible leftovers, ${String(attempts.filter((one) => one.status !== "skipped" && !one.leftovers).length)} without a turn record, listed in report.json attempts`,
  ];
  return run.pass === results.size && settings.notRestored.length === 0 ? { ok: true, data: report, lines: summary } : { ok: false, message: summary.join("\n"), data: report };
}
