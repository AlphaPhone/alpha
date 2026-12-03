import os from "node:os";
import path from "node:path";
import { defineCommand } from "../../runner.ts";
import { coverage, coverageLines, deviceReports, localReports, readQaList } from "./coverage.ts";
import { deviceFlags, runQaDevice } from "./device.ts";
import { lintMatrix } from "./lint.ts";
import { matrixDirectory } from "./matrix.ts";
import { rebuild } from "./rebuild.ts";
import { runQaTasks } from "./tasks.ts";
import { run } from "./run.ts";
import { runningServices, stopServices } from "./services.ts";
import { insideHeavy } from "./shell.ts";
import { qaSurface } from "./surface.ts";
import { runQaVoice, voiceFlags } from "./voice.ts";

/**
 * The QA lever: `run` puts the owner's QA matrix to the real agent and model over a fake phone on this machine,
 * `rebuild` brings what a run reads back in step with the source trees, `services` shows or stops the cloud and
 * agents runs share, `device` puts the matrix to the real phone, `tasks` walks the launcher that opens each app in its
 * own task on the real phone, `voice` plays spoken and non-word clips from this machine's speakers into the real
 * phone's microphone while Talk runs and grades when Alpha stops speaking, `lint` checks the matrix against the names
 * and keys a run can see, `coverage` maps each line of the owner's QA list to its cases and their latest local and
 * device results, and `surface` holds the matrix against the accounting of every button, flow, state and CRUD
 * operation a walk of the phone must show working.
 */
export const qaCommand = defineCommand({
  name: "qa",
  summary: "Run the QA matrix over the real agent with a fake phone, and rebuild what a run reads",
  usage: "pnpm cli qa <run|rebuild|services|device|tasks|voice|lint|coverage|surface> [options] [--json]",
  flags: {
    ...deviceFlags,
    ...voiceFlags,
    jobs: { kind: "string", description: "run: how many pages run cases at once, 1 to 4 (default 1)" },
    dry: { kind: "boolean", description: "rebuild: say what would be rebuilt, and build nothing" },
    "pin-pack": { kind: "boolean", description: "rebuild: build the agent pack from the pinned eliza's own clone, with none of this tree's eliza edits, for when this tree cannot be packed" },
    "wait-gen": { kind: "boolean", description: "rebuild: wait for the shared gen lock however long, where it would skip generating after 30 s" },
    stop: { kind: "boolean", description: "services: stop the lever's cloud and agents" },
    list: { kind: "string", description: "coverage: the owner's QA list, as Markdown or JSON (default packages/cli/src/commands/qa/qa-list.json)" },
    reports: { kind: "string", description: "coverage: comma-separated directories of qa device reports, each holding report.json or directories that do (default: the system temp directory)" },
  },
  run: async ({ flags, positionals }, ctx) => {
    const [sub] = positionals;
    if (sub === "device") return runQaDevice(flags, ctx);
    if (sub === "tasks") return runQaTasks(flags, ctx);
    if (sub === "voice") return runQaVoice(flags, ctx);
    if (sub === "lint") {
      const found = lintMatrix(ctx.rootDir, matrixDirectory(ctx.rootDir, ctx.cwd, flags.matrix));
      const summary = `${String(found.cases)} cases, ${String(found.problems.length)} problems`;
      return found.problems.length === 0 ? { ok: true, data: found, lines: [summary] } : { ok: false, message: [...found.problems, summary].join("\n"), data: found };
    }
    if (sub === "surface") return qaSurface(ctx.rootDir, matrixDirectory(ctx.rootDir, ctx.cwd, flags.matrix));
    if (sub === "coverage") {
      const qa = path.join(ctx.rootDir, "packages/cli/src/commands/qa");
      const known = readQaList(path.join(qa, "qa-list.json"), []);
      const found = coverage(
        flags.list === undefined ? known : readQaList(path.resolve(ctx.cwd, flags.list), known),
        flags.matrix === undefined ? path.join(qa, "matrix") : path.resolve(ctx.cwd, flags.matrix),
        localReports(),
        deviceReports((flags.reports ?? os.tmpdir()).split(",").filter((one) => one !== "").map((one) => path.resolve(ctx.cwd, one))),
      );
      const lines = coverageLines(found);
      return found.uncovered.length === 0 ? { ok: true, data: found, lines } : { ok: false, message: lines.join("\n"), data: found };
    }
    if ((sub === "rebuild" || sub === "run") && insideHeavy()) {
      return { ok: false, exitCode: 2, message: `Run "pnpm cli qa ${sub}" without "heavy": it takes a heavy slot for each of its own steps, after the locks they need.` };
    }
    if (sub === "rebuild") {
      const report = await rebuild(ctx.rootDir, flags.dry, flags["wait-gen"], flags["pin-pack"], (line) => ctx.io.writeErr(`${line}\n`));
      const lines = report.steps.length === 0 ? ["nothing to rebuild"] : report.steps.map((step) =>
        `${step.ran === undefined ? "•" : step.ran.ok ? "✓" : "✗"} ${step.step} (${step.why})${step.ran === undefined ? "" : ` ${Math.round(step.ran.ms / 1000)} s`}${step.tail === undefined ? "" : `\n${step.tail}`}`);
      return report.ok ? { ok: true, data: report, lines } : { ok: false, message: `rebuild failed\n${lines.join("\n")}`, data: report };
    }
    if (sub === "services") {
      if (flags.stop) {
        const stopped = await stopServices(ctx.rootDir);
        return { ok: true, data: { stopped }, lines: [stopped ? "stopped the QA services" : "no QA services were running"] };
      }
      const found = await runningServices(ctx.rootDir);
      const shown = found === undefined ? undefined : { pid: found.pid, model: found.model, startedAt: new Date(found.startedAt).toISOString(), modelLog: found.modelLog };
      return { ok: true, data: { running: shown ?? null }, lines: [shown === undefined ? "no QA services are running; a run starts them" : `QA services run as pid ${shown.pid} on model ${shown.model} since ${shown.startedAt}`] };
    }
    if (sub === "run") {
      const jobs = Number(flags.jobs ?? "1");
      const timeoutSeconds = Number(flags.timeout ?? "120");
      if (!Number.isInteger(jobs) || jobs < 1 || jobs > 4) return { ok: false, exitCode: 2, message: "--jobs is 1 to 4: each page is a Vitest process and an agent" };
      if (!Number.isFinite(timeoutSeconds) || timeoutSeconds < 10) return { ok: false, exitCode: 2, message: "--timeout is seconds, at least 10" };
      const report = await run({
        root: ctx.rootDir, matrix: matrixDirectory(ctx.rootDir, ctx.cwd, flags.matrix),
        ...(flags.area === undefined ? {} : { area: flags.area }), ...(flags.only === undefined ? {} : { only: flags.only }), jobs, timeoutSeconds,
      }, (line) => ctx.io.writeErr(`${line}\n`));
      if ("refused" in report) return { ok: false, exitCode: 2, message: report.refused };
      const { pass, fail, error, skipped } = report.counts;
      const summary = `${pass} passed, ${fail} failed, ${error} could not run, ${skipped} skipped of ${report.results.length} on model ${report.model} in ${Math.round(report.ms / 1000)} s; report ${path.join(report.out, "report.json")}`;
      return fail + error === 0 ? { ok: true, data: report.results, lines: [summary] } : { ok: false, message: summary, data: report.results };
    }
    return { ok: false, message: `Unknown qa subcommand "${sub ?? ""}": run, rebuild, services, device, tasks, voice, lint, coverage or surface`, exitCode: 2 };
  },
});
