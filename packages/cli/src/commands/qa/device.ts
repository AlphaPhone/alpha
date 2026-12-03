import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import type { CliContext, CommandResult, FlagSpecs, FlagValues } from "../../runner.ts";
import { adbFor, ALPHA_PACKAGE, isSerial, readySerials, versionCode } from "./device-adb.ts";
import { type DeviceCaseResult, runDeviceCase } from "./device-run.ts";
import { agentStateDir } from "./device-store.ts";
import { conversations, loadMatrix, matrixDirectory } from "./matrix.ts";

/** What one run of the matrix on the phone found. */
export interface DeviceQaReport {
  readonly serial: string;
  readonly alphaVersion: string;
  readonly outDir: string;
  readonly problems: readonly string[];
  readonly counts: Readonly<Record<DeviceCaseResult["status"], number>>;
  readonly results: readonly DeviceCaseResult[];
}

/** The flags of `qa device`; `qa run` reads area, only, timeout and matrix too. */
export const deviceFlags = {
  area: { kind: "string", description: "Only this area's cases (matrix/<area>.json)" },
  only: { kind: "string", description: "Only this case id, after the cases it follows" },
  serial: { kind: "string", description: "device: adb serial of the phone (default: the one ready device)" },
  out: { kind: "string", description: "device: directory for screenshots and report.json (default: a new one under the system temp directory)" },
  timeout: { kind: "string", description: "Seconds to wait for a reply to settle (default: 120)" },
  matrix: { kind: "string", description: "Directory of matrix files (default: packages/cli/src/commands/qa/matrix)" },
} as const satisfies FlagSpecs;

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
  const picked = flags.only === undefined ? matrix.cases.filter((one) => flags.area === undefined || one.area === flags.area) : matrix.cases.filter((one) => one.id === flags.only);
  if (picked.length === 0) return { ok: false, exitCode: 2, message: `No case in ${matrixDir} matches${flags.area ? ` --area ${flags.area}` : ""}${flags.only ? ` --only ${flags.only}` : ""}.` };
  const chosen = new Set(picked.map((one) => one.id));
  const outDir = flags.out === undefined ? fs.mkdtempSync(path.join(os.tmpdir(), "alpha-qa-device-")) : path.resolve(ctx.cwd, flags.out);
  fs.mkdirSync(outDir, { recursive: true });
  const adb = adbFor(serial);
  const session = { adb, rootDir: ctx.rootDir, outDir, stateDir: await agentStateDir(adb), timeoutMs };
  const results = new Map<string, DeviceCaseResult>();
  for (const problem of matrix.problems) ctx.io.writeErr(`[qa] matrix: ${problem}\n`);
  for (const talk of conversations(matrix.cases, chosen)) {
    let broken: string | undefined;
    for (const [at, qa] of talk.entries()) {
      const result: DeviceCaseResult = broken === undefined
        ? await runDeviceCase(session, qa, at === 0)
        : { id: qa.id, area: qa.area, prompt: qa.prompt, status: "skipped", checks: [], skipped: `It follows ${broken}, which could not run.` };
      if (result.status === "error") broken = qa.id;
      if (!chosen.has(qa.id) || results.has(qa.id)) continue;
      results.set(qa.id, result);
      if (!ctx.json) ctx.io.writeErr(`${line(result)}\n`);
    }
  }
  const found = [...results.values()];
  const tally = (status: DeviceCaseResult["status"]) => found.filter((result) => result.status === status).length;
  const counts = { pass: tally("pass"), fail: tally("fail"), error: tally("error"), skipped: tally("skipped") };
  const report: DeviceQaReport = { serial, alphaVersion: await versionCode(adb, ALPHA_PACKAGE), outDir, problems: matrix.problems, counts, results: found };
  fs.writeFileSync(path.join(outDir, "report.json"), `${JSON.stringify(report, null, 2)}\n`);
  const leaving = found.filter((result) => (result.leftovers ?? []).length > 0).length;
  const summary = `${String(counts.pass)} passed, ${String(counts.fail)} failed, ${String(counts.error)} could not run, ${String(counts.skipped)} skipped of ${String(found.length)} on ${serial} (Alpha ${report.alphaVersion}); ${String(leaving)} left something on the phone; screenshots and report.json in ${outDir}`;
  return counts.pass === found.length ? { ok: true, data: report, lines: [summary] } : { ok: false, message: summary, data: report };
}
