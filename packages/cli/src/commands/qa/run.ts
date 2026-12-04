import fs from "node:fs";
import path from "node:path";
import { scheduler } from "node:timers/promises";
import { list, record, text } from "./device-data.ts";
import { type CaseResult, type Observed, judged } from "./evaluate.ts";
import { type QaCase, conversations, loadMatrix, pickCases } from "./matrix.ts";
import { packedFrom } from "./rebuild.ts";
import { ensureServices, stateOf } from "./services.ts";
import { inHeavySlot, locked, ran } from "./shell.ts";

export interface RunOptions {
  readonly root: string;
  readonly matrix: string;
  readonly area?: string;
  readonly only?: string;
  readonly jobs: number;
  readonly timeoutSeconds: number;
}

/** What one run of the matrix on this machine found. */
export interface RunReport {
  readonly model: string;
  /** Where each case's full record and the run's logs are kept. */
  readonly out: string;
  readonly problems: readonly string[];
  readonly results: readonly CaseResult[];
  readonly counts: Readonly<Record<CaseResult["status"], number>>;
  readonly ms: number;
}

/** The planned cases one page runs, as the run file of `apps/app/test/eliza` reads them. */
interface Planned extends Pick<QaCase, "id" | "prompt" | "startView" | "fixture" | "setup" | "after" | "replySource"> { readonly open?: string; readonly judged: boolean }

const seconds = (ms: number) => `${Math.round(ms / 1000)}s`;

/** One case's line for a person: its verdict, how long it took, and for a failure each check that failed with the reply. */
export function lineOf(result: CaseResult): string {
  const seen = result.observed;
  const head = `${result.status === "pass" ? "✓" : result.status === "skipped" ? "—" : "✗"} ${result.id}`;
  if (result.status === "skipped") return `${head}  skipped: ${result.skipped ?? ""}`;
  if (seen === undefined) return `${head}  ${result.checks.map((check) => check.reason).join("; ")}`;
  const facts = `views [${seen.views.slice(0, 4).join(", ")}] · actions [${seen.actions.join(", ")}] · operations [${seen.operations.join(", ")}] · card ${seen.card}`;
  if (result.status === "pass") {
    const left = result.checks.filter((check) => check.verdict === "unchecked").map((check) => check.name);
    return `${head}  ${seconds(seen.ms)}  ${facts}${left.length === 0 ? "" : `  (unchecked: ${left.join(", ")})`}`;
  }
  const failed = result.checks.filter((check) => check.verdict === "fail").map((check) => `    ${check.name}: ${check.reason}`);
  const reply = seen.reply === "" ? "" : `\n    reply: "${seen.reply.length > 300 ? `${seen.reply.slice(0, 300)}…` : seen.reply}"`;
  return `${head}  ${seconds(seen.ms)}  ${facts}\n${failed.join("\n")}${reply}\n    record: ${result.detail ?? ""}`;
}

function resultOf(one: QaCase, out: string, logTail: () => string): CaseResult {
  const file = path.join(out, `${one.id}.json`);
  const base = { id: one.id, area: one.area, prompt: one.prompt };
  if (!fs.existsSync(file)) {
    return { ...base, status: "error", checks: [{ name: "ran", verdict: "fail", reason: `the run ended before this case was recorded: ${logTail()}` }] };
  }
  const read = record(JSON.parse(fs.readFileSync(file, "utf8")));
  if (typeof read.skipped === "string") return { ...base, status: "skipped", checks: [], skipped: read.skipped };
  if (typeof read.error === "string") return { ...base, status: "error", checks: [{ name: "ran", verdict: "fail", reason: read.error }], detail: file };
  return judged(one, read.observed as Observed, file);
}

/**
 * Add to each case's record the model calls made while it ran, from the services' log of them: what the model was asked
 * for and which tools it called. A failed case during which the model provider answered 429, its rate limit, has no
 * verdict and becomes an error to run again; with pages running at once a call is pinned to a case only when that
 * case's own turn ended on the limit or with no reply.
 */
function withModelCalls(modelLog: string, results: readonly CaseResult[], exact: boolean): readonly CaseResult[] {
  if (!fs.existsSync(modelLog)) return results;
  const calls = fs.readFileSync(modelLog, "utf8").split("\n").flatMap((line) => {
    try {
      return line === "" ? [] : [record(JSON.parse(line))];
    } catch {
      return [];
    }
  });
  return results.map((result) => {
    if (result.detail === undefined || result.observed === undefined) return result;
    const { startedAt, ms, failureKind, reply } = result.observed;
    const during = calls.filter((call) => typeof call.startedAt === "number" && call.startedAt >= startedAt && call.startedAt <= startedAt + ms)
      .map((call) => ({ ms: call.ms, status: call.status, messages: call.messages, tools: call.tools, called: call.called, args: call.args, said: text(call.said).slice(0, 300), answered: list(call.answered).map((one) => text(one).slice(0, 300)) }));
    const read = record(JSON.parse(fs.readFileSync(result.detail, "utf8")));
    fs.writeFileSync(result.detail, `${JSON.stringify({ ...read, model: { exact, calls: during } }, null, 1)}\n`);
    const limited = during.some((call) => Number(call.status) === 429) && (exact || failureKind === "limit_reached" || reply === "");
    return result.status === "fail" && limited
      ? { ...result, status: "error", checks: [{ name: "model", verdict: "fail", reason: "the model provider answered 429, its rate limit, during this case, so it has no verdict: run it again" }, ...result.checks] }
      : result;
  });
}

/**
 * Put the chosen cases of the matrix to the real agent and model over the fake phone: each conversation on a page of
 * its own with an agent of its own, `jobs` pages at a time, every case judged against what was seen. Nothing is left
 * out in silence: a case that could not run is an error with why, and one the clock rules out is skipped with why.
 */
export async function run(options: RunOptions, said: (line: string) => void): Promise<RunReport | { readonly refused: string }> {
  const started = Date.now();
  const matrix = loadMatrix(options.matrix);
  if (options.area !== undefined && !matrix.cases.some((one) => one.area === options.area)) return { refused: `no cases in ${path.join(options.matrix, `${options.area}.json`)}; the areas are ${[...new Set(matrix.cases.map((one) => one.area))].join(", ")}` };
  const { picked, unknown } = pickCases(matrix.cases, options);
  if (unknown.length > 0) return { refused: `no case ${unknown.join("; ")}` };
  if (picked.length === 0) return { refused: "no case chosen; run without --only to list them" };
  const chosen = new Set(picked.map((one) => one.id));
  const talks = conversations(matrix.cases, chosen);
  const judgedOnce = new Set<string>();
  const planned: Planned[][] = talks.map((cases) => cases.map((one) => {
    const first = chosen.has(one.id) && !judgedOnce.has(one.id);
    if (first) judgedOnce.add(one.id);
    return {
      id: one.id, prompt: one.prompt, startView: one.startView, fixture: one.fixture, setup: one.setup,
      ...(one.after === undefined ? {} : { after: one.after }), ...(one.device.open === undefined ? {} : { open: one.device.open }),
      ...(one.replySource === undefined ? {} : { replySource: one.replySource }), judged: first,
    };
  }));
  for (const problem of matrix.problems) said(`[qa] matrix: ${problem}`);
  return locked("qa-trees.lock", true, async () => {
    const services = await ensureServices(options.root, said);
    const out = path.join(stateOf(options.root), "runs", new Date().toISOString().replace(/[:.]/gu, "-"));
    fs.mkdirSync(out, { recursive: true });
    const jobs = Math.max(1, Math.min(options.jobs, planned.length));
    const shares: Planned[][][] = Array.from({ length: jobs }, () => []);
    for (const [at, talk] of planned.toSorted((left, right) => right.length - left.length).entries()) shares[at % jobs]?.push(talk);
    const pack = path.join(options.root, "apps/agent/dist/bundle/manifest.json");
    if (!fs.existsSync(pack)) return { refused: "the agent pack is not built: run `pnpm cli qa rebuild`, or `pnpm cli qa rebuild --pin-pack` where this tree's eliza cannot be packed" };
    const from = packedFrom(options.root);
    said(`[qa] agent pack built ${fs.statSync(pack).mtime.toTimeString().slice(0, 8)} from ${from === undefined ? "an unknown eliza tree" : from.includes(".cache/alpha/eliza-pack") ? "the PINNED eliza's clone: it has none of this tree's eliza edits" : from}`);
    said(`[qa] ${picked.length} case${picked.length === 1 ? "" : "s"} in ${planned.length} conversation${planned.length === 1 ? "" : "s"} on ${jobs} page${jobs === 1 ? "" : "s"}; model ${services.model}; records in ${out}`);
    const byId = new Map(matrix.cases.map((one) => [one.id, one]));
    const logs = shares.map((_, at) => path.join(out, `vitest-${at}.log`));
    const logTail = () => logs.map((log) => {
      if (!fs.existsSync(log)) return "the page's Vitest wrote no log";
      const lines = fs.readFileSync(log, "utf8").split("\n").filter((line) => !/warning EK\d+|^\s*$/u.test(line));
      const compile = lines.filter((line) => /error TS\d+|SyntaxError|Cannot find module|Failed to resolve/u.test(line)).slice(0, 4);
      if (compile.length > 0) return `the tree does not compile: ${compile.join(" | ").slice(0, 1200)}`;
      return lines.filter((line) => !/^ {2}\S/u.test(line)).slice(-12).join(" | ").slice(-900);
    }).join(" || ");
    const told = new Set<string>();
    const tell = () => {
      const done = path.join(out, "done.jsonl");
      if (!fs.existsSync(done)) return;
      for (const line of fs.readFileSync(done, "utf8").split("\n")) {
        const id = line === "" ? "" : text(record(JSON.parse(line)).id);
        const one = byId.get(id);
        if (one === undefined || told.has(id)) continue;
        told.add(id);
        said(lineOf(resultOf(one, out, logTail)));
      }
    };
    let running = true;
    const watching = (async () => {
      while (running) {
        tell();
        await scheduler.wait(1_000);
      }
    })();
    await Promise.all(shares.map((share, at) => {
      const plan = path.join(out, `plan-${at}.json`);
      fs.writeFileSync(plan, JSON.stringify({ services: services.file, out, timeoutMs: options.timeoutSeconds * 1000, conversations: share }));
      const log = fs.createWriteStream(logs[at] ?? plan);
      return inHeavySlot(said, () => ran(path.join(options.root, "apps/app"), "pnpm", ["exec", "vitest", "run", "--config", "test/eliza/qa.config.ts", "test/eliza/qa.run.tsx"], (line) => log.write(`${line}\n`), { ALPHA_QA_PLAN: plan }))
        .finally(() => log.end());
    }));
    running = false;
    await watching;
    tell();
    const results = withModelCalls(services.modelLog, picked.map((one) => resultOf(one, out, logTail)), jobs === 1);
    for (const result of results) if (!told.has(result.id) || result.status === "error") said(lineOf(result));
    const counts = { pass: 0, fail: 0, error: 0, skipped: 0 };
    for (const result of results) counts[result.status] += 1;
    const report: RunReport = { model: services.model, out, problems: matrix.problems, results, counts, ms: Date.now() - started };
    fs.writeFileSync(path.join(out, "report.json"), `${JSON.stringify(report, null, 1)}\n`);
    return report;
  });
}
