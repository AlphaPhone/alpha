import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { scheduler } from "node:timers/promises";
import { type CliContext, type CommandResult, defineCommand } from "../../runner.ts";
import { type Adb, adbFor, ALPHA_PACKAGE, isSerial, readySerials } from "../qa/device-adb.ts";
import { list, record, text } from "../qa/device-data.ts";
import { inHeavySlot, insideHeavy, ran } from "../qa/shell.ts";
import { alphaPid, type Devtools, type DevtoolsEvent, evaluate, openDevtools, shown } from "./devtools.ts";
import { ALPHA_FILES, clearTree, extractedManifest, notDebugBuild, pinnedWorker, type Pushed, pushedTrees, pushTree, restartAlpha, runningAgent } from "./phone.ts";

/** One line the page logged, threw or had the WebView report. */
interface ConsoleLine {
  readonly kind: "console" | "exception" | "log";
  readonly level: string;
  readonly text: string;
  readonly source: string;
}

/** How the page took a pushed page: reloaded it, switched to it, or not at all because Alpha was not running. */
type PageTaken = "reloaded" | "switched" | "not running";

function consoleLine({ method, params }: DevtoolsEvent): ConsoleLine | undefined {
  if (method === "Runtime.consoleAPICalled") {
    const frame = record(list(record(params.stackTrace).callFrames)[0]);
    return { kind: "console", level: text(params.type), text: list(params.args).map(shown).join(" "), source: frame.url === undefined ? "" : `${text(frame.url)}:${String(frame.lineNumber)}` };
  }
  if (method === "Runtime.exceptionThrown") {
    const details = record(params.exceptionDetails);
    return { kind: "exception", level: "error", text: shown(details.exception) || text(details.text), source: `${text(details.url)}:${String(details.lineNumber)}` };
  }
  if (method === "Log.entryAdded") {
    const entry = record(params.entry);
    return { kind: "log", level: text(entry.level), text: text(entry.text), source: text(entry.url) };
  }
  return undefined;
}

const said = (line: ConsoleLine) => `${line.level.padEnd(7)} ${line.text}${line.source === "" ? "" : `  (${line.source})`}`;

function wholeNumber(flag: string | undefined, fallback: number, name: string): number {
  const value = Number(flag ?? fallback);
  if (!Number.isInteger(value) || value < 1) throw new Error(`--${name} takes a whole number above 0, not "${String(flag)}".`);
  return value;
}

async function phoneFor(serial: string | undefined): Promise<Adb | string> {
  const ready = await readySerials();
  const chosen = serial ?? (ready.length === 1 ? ready[0] : undefined);
  if (chosen === undefined || !isSerial(chosen)) return `Pass --serial: adb lists ${ready.length === 0 ? "no ready device" : ready.join(", ")}.`;
  return ready.includes(chosen) ? adbFor(chosen) : `adb does not list ${chosen} as a ready device.`;
}

function inSlot<A>(say: (line: string) => void, work: () => Promise<A>): Promise<A> {
  return insideHeavy() ? work() : inHeavySlot(say, work);
}

async function logs(adb: Adb, lines: number): Promise<CommandResult> {
  const pid = await alphaPid(adb);
  const logcat = pid === undefined ? [] : (await adb.shell(`logcat -d -v threadtime --pid=${String(pid)} -t ${String(lines)}`)).split("\n").filter((line) => line !== "" && !line.startsWith("--------- beginning of"));
  const runtime = `${ALPHA_FILES}/agent-runtime`;
  const [file = "", ...agent] = (await adb.root(`cd ${runtime} 2>/dev/null && f=$(ls -t agent.log local-agent.log 2>/dev/null | head -1) && [ -n "$f" ] && echo "$f" && tail -n ${String(lines)} "$f" || true`)).split("\n").filter(Boolean);
  const agentLog = file === "" ? null : `${runtime}/${file}`;
  return {
    ok: true,
    data: { serial: adb.serial, pid: pid ?? null, logcat, agentLog, agent },
    lines: [`== logcat of ${ALPHA_PACKAGE}${pid === undefined ? ": not running" : ` (pid ${String(pid)})`}`, ...logcat, `== ${agentLog ?? "no agent log"}`, ...agent],
  };
}

async function consoleFor(adb: Adb, seconds: number, ctx: CliContext): Promise<CommandResult> {
  const devtools = await openDevtools(adb);
  const heard: ConsoleLine[] = [];
  devtools.listen((event) => {
    const line = consoleLine(event);
    if (line === undefined) return;
    heard.push(line);
    if (!ctx.json) ctx.io.writeOut(`${said(line)}\n`);
  });
  try {
    await devtools.call("Runtime.enable");
    await devtools.call("Log.enable");
    await scheduler.wait(seconds * 1000);
  } finally {
    await devtools.close();
  }
  return { ok: true, data: { serial: adb.serial, seconds, lines: heard }, lines: [`${String(heard.length)} lines from Alpha's page in ${String(seconds)} s`] };
}

async function onPage<A>(adb: Adb, work: (devtools: Devtools) => Promise<A>): Promise<A> {
  const devtools = await openDevtools(adb);
  try {
    return await work(devtools);
  } finally {
    await devtools.close();
  }
}

/** Has the running page serve `dir`: reloads it where it already does, or points the bridge at it. With no `dir` it goes back to the APK's page. */
async function showPage(adb: Adb, dir: string | undefined): Promise<PageTaken> {
  if (await alphaPid(adb) === undefined) return "not running";
  const target = JSON.stringify(dir ?? "public");
  const swap = dir === undefined ? `web("setServerAssetPath", { path: ${target} })` : `web("setServerBasePath", { path: ${target} })`;
  const taken = await onPage(adb, (devtools) => evaluate(devtools, `(async () => {
    const web = (name, options) => window.Capacitor.nativePromise("WebView", name, options);
    const { path } = await web("getServerBasePath");
    if (path === ${target}) { location.reload(); return "reloaded"; }
    await ${swap};
    return "switched";
  })()`));
  return taken === "reloaded" ? "reloaded" : "switched";
}

async function web(adb: Adb, ctx: CliContext, watch: boolean): Promise<CommandResult> {
  const say = (line: string) => ctx.io.writeErr(`${line}\n`);
  const dir = `${ALPHA_FILES}/${pushedTrees.web.dir}`;
  const once = async (): Promise<CommandResult> => {
    const built = await inSlot(say, () => ran(ctx.rootDir, "pnpm", ["--filter", "@repo/app", "android", "web"], say));
    if (!built.ok) return { ok: false, message: `The page did not build:\n${built.tail}` };
    await pushTree(adb, ctx.rootDir, "web");
    const page = await showPage(adb, dir);
    return { ok: true, data: { serial: adb.serial, dir, buildMs: built.ms, page }, lines: [`built the page in ${String(Math.round(built.ms / 1000))} s, pushed it to ${dir}, page ${page}`] };
  };
  if (!watch) return once();
  const sources = [path.join(ctx.rootDir, "apps/app/src"), path.join(ctx.rootDir, "apps/app/public"),
    ...fs.readdirSync(path.join(ctx.rootDir, "packages")).filter((name) => name !== "cli").map((name) => path.join(ctx.rootDir, "packages", name, "src"))].filter((dir) => fs.existsSync(dir));
  let changed = false;
  let stopped = false;
  let wake = () => {};
  const watchers = sources.map((source) => fs.watch(source, { recursive: true }, () => { changed = true; wake(); }));
  process.once("SIGINT", () => { stopped = true; wake(); });
  let last = await once();
  for (;;) {
    ctx.io.writeOut(`${last.ok ? (last.lines ?? []).join("\n") : last.message}\nwatching ${String(sources.length)} source trees; Ctrl-C stops\n`);
    await new Promise<void>((resolve) => { wake = resolve; if (changed || stopped) resolve(); });
    if (stopped) break;
    await scheduler.wait(300);
    changed = false;
    last = await once();
  }
  for (const watcher of watchers) watcher.close();
  return last;
}

const serviceRefusal = "Only the zero-cloud local runner (local AI, signed out of Alpha Cloud) takes a pushed agent; eliza's AgentService, which runs whenever Alpha is signed in, starts the APK's.";

async function agent(adb: Adb, ctx: CliContext): Promise<CommandResult> {
  const before = await runningAgent(adb, 0);
  if (before?.runner === "service") return { ok: false, exitCode: 2, message: `Alpha's agent runs under eliza's AgentService (${before.script}). ${serviceRefusal}` };
  const say = (line: string) => ctx.io.writeErr(`${line}\n`);
  const built = await inSlot(say, () => ran(ctx.rootDir, "pnpm", ["--filter", "@repo/app", "android", "pack"], say));
  if (!built.ok) return { ok: false, message: `The agent pack did not build:\n${built.tail}` };
  const packed = pinnedWorker(fs.readFileSync(path.join(ctx.rootDir, pushedTrees.agent.source, "manifest.json"), "utf8"));
  const installed = pinnedWorker(await extractedManifest(adb));
  if (installed !== undefined && packed !== installed) {
    return { ok: false, message: `The pack pins workflow worker ${packed ?? "(none)"}, and the phone's APK carries ${installed}: a pushed agent runs the APK's worker, so install a debug APK built from this tree.` };
  }
  await pushTree(adb, ctx.rootDir, "agent");
  return restarted(adb, true);
}

async function restarted(adb: Adb, pushed: boolean): Promise<CommandResult> {
  await restartAlpha(adb);
  const running = await runningAgent(adb, 120);
  const dev = running?.script.includes(`/files/${pushedTrees.agent.dir}/`) === true;
  const data = { serial: adb.serial, running: running ?? null, pushedAgentRunning: dev };
  if (running === undefined) return { ok: false, data, message: "Restarted Alpha, and no agent started within 120 s: see pnpm cli device logs." };
  if (dev === pushed) return { ok: true, data, lines: [`restarted Alpha; its ${running.runner} agent runs ${running.script}`] };
  return { ok: false, data, message: `Restarted Alpha, and its agent runs ${running.script}. ${serviceRefusal}` };
}

const subcommands = ["logs", "console", "eval", "reload", "shot", "web", "agent"] as const;

/**
 * The phone loop: read what Alpha on a phone logs, prints and shows, and put a page or agent built from this tree on a
 * debug build of it without building an APK.
 */
export const deviceCommand = defineCommand({
  name: "device",
  summary: "Read Alpha's logs, console and screen on a phone, and push this tree's page or agent to a debug build",
  usage: "pnpm cli device <logs|console|eval <expression>|reload|shot|web [--watch]|agent> [--serial SERIAL] [--clear] [--json]",
  flags: {
    serial: { kind: "string", description: "adb serial of the phone (default: the one ready device)" },
    lines: { kind: "string", description: "logs: how many lines of logcat and of the agent log (default 200)" },
    seconds: { kind: "string", description: "console: how long to listen (default 10)" },
    out: { kind: "string", description: "shot: the PNG to write (default: a new file in the system temp directory)" },
    watch: { kind: "boolean", description: "web: build and push again whenever the app's or a package's source changes" },
    clear: { kind: "boolean", description: "web, agent: remove the pushed page or agent, so Alpha takes the APK's own again" },
  },
  run: async ({ flags, positionals }, ctx) => {
    const [sub, ...rest] = positionals;
    if (!subcommands.some((one) => one === sub)) return { ok: false, exitCode: 2, message: `Unknown device subcommand "${sub ?? ""}": ${subcommands.join(", ")}` };
    const adb = await phoneFor(flags.serial);
    if (typeof adb === "string") return { ok: false, exitCode: 2, message: adb };
    if (sub === "logs") return logs(adb, wholeNumber(flags.lines, 200, "lines"));
    if (sub === "console") return consoleFor(adb, wholeNumber(flags.seconds, 10, "seconds"), ctx);
    if (sub === "eval") {
      if (rest.length === 0) return { ok: false, exitCode: 2, message: "Pass the expression: pnpm cli device eval 'document.title'" };
      const value = await onPage(adb, (devtools) => evaluate(devtools, rest.join(" ")));
      return { ok: true, data: { serial: adb.serial, value: value ?? null }, lines: [typeof value === "string" ? value : JSON.stringify(value) ?? "undefined"] };
    }
    if (sub === "reload") {
      await onPage(adb, (devtools) => devtools.call("Page.reload", { ignoreCache: true }));
      return { ok: true, data: { serial: adb.serial }, lines: ["reloaded Alpha's page"] };
    }
    if (sub === "shot") {
      const file = flags.out === undefined ? path.join(os.tmpdir(), `alpha-${adb.serial.replaceAll(":", "_")}-${String(Date.now())}.png`) : path.resolve(ctx.cwd, flags.out);
      await adb.capture("screencap -p", file);
      const bytes = fs.statSync(file).size;
      return { ok: true, data: { serial: adb.serial, file, bytes }, lines: [`${file} (${String(bytes)} bytes)`] };
    }
    const kind: Pushed = sub === "web" ? "web" : "agent";
    const refused = await notDebugBuild(adb, kind);
    if (refused !== undefined) return { ok: false, exitCode: 2, message: refused };
    if (flags.clear) {
      await clearTree(adb, kind);
      if (kind === "agent") return restarted(adb, false);
      const page = await showPage(adb, undefined);
      return { ok: true, data: { serial: adb.serial, page }, lines: [`removed the pushed page; Alpha's page ${page === "not running" ? "is not running" : "serves the APK's again"}`] };
    }
    return kind === "web" ? web(adb, ctx, flags.watch) : agent(adb, ctx);
  },
});
