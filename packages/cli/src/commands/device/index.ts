import { spawn } from "node:child_process";
import { once } from "node:events";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { sleepMs } from "../../lib/sleep.ts";
import { type CliContext, type CommandResult, defineCommand } from "../../runner.ts";
import { type Adb, adbFor, ALPHA_PACKAGE, isSerial, readySerials } from "../qa/device-adb.ts";
import { count, list, record, text } from "../qa/device-data.ts";
import { inHeavySlot, insideHeavy, ran } from "../qa/shell.ts";
import { alphaPid, type Devtools, type DevtoolsEvent, evaluate, openDevtools, shown } from "./devtools.ts";
import { gesturesFrom, pan } from "./pan.ts";
import { ALPHA_FILES, apkOnlyChanges, clearTree, notDebugBuild, type Pushed, pushedTrees, pushTree, restartAlpha, runningAgent } from "./phone.ts";

/** One line the page logged, threw or had the WebView report. */
interface ConsoleLine {
  readonly kind: "console" | "exception" | "log";
  readonly level: string;
  readonly text: string;
  readonly source: string;
}

/** How the page took a pushed page: reloaded it, switched to it, or not at all because Alpha was not running. */
type PageTaken = "reloaded" | "switched" | "not running";

/** The line `event` says, at its 1-based line of the source: DevTools counts lines from 0. */
export function consoleLine({ method, params }: DevtoolsEvent): ConsoleLine | undefined {
  if (method === "Runtime.consoleAPICalled") {
    const frame = record(list(record(params.stackTrace).callFrames)[0]);
    return { kind: "console", level: text(params.type), text: list(params.args).map(shown).join(" "), source: frame.url === undefined ? "" : `${text(frame.url)}:${String(count(frame.lineNumber) + 1)}` };
  }
  if (method === "Runtime.exceptionThrown") {
    const details = record(params.exceptionDetails);
    return { kind: "exception", level: "error", text: shown(details.exception) || text(details.text), source: `${text(details.url)}:${String(count(details.lineNumber) + 1)}` };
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
    await sleepMs(seconds * 1000);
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

/**
 * Has the running page serve `dir`: reloads it where it already does, or points the bridge at it. With no `dir` it goes
 * back to the APK's page. The switch is not awaited: the bridge navigates away before its answer reaches the old page.
 */
async function showPage(adb: Adb, dir: string | undefined): Promise<PageTaken> {
  if (await alphaPid(adb) === undefined) return "not running";
  const target = dir ?? "public";
  return onPage(adb, async (devtools): Promise<PageTaken> => {
    const serving = record(await evaluate(devtools, `await window.Capacitor.nativePromise("WebView", "getServerBasePath")`)).path;
    if (serving === target) {
      await devtools.call("Page.reload", { ignoreCache: true });
      return "reloaded";
    }
    const swap = dir === undefined ? "setServerAssetPath" : "setServerBasePath";
    await evaluate(devtools, `void window.Capacitor.nativePromise("WebView", "${swap}", { path: ${JSON.stringify(target)} })`);
    return "switched";
  });
}

async function web(adb: Adb, ctx: CliContext, watch: boolean): Promise<CommandResult> {
  const say = (line: string) => ctx.io.writeErr(`${line}\n`);
  const dir = `${ALPHA_FILES}/${pushedTrees.web.dir}`;
  const once = async (): Promise<CommandResult> => {
    const built = await inSlot(say, () => ran(ctx.rootDir, "pnpm", ["--filter", "@repo/app", "android", "web"], say));
    if (!built.ok) return { ok: false, message: `The page did not build:\n${built.tail}` };
    await pushTree(adb, ctx.rootDir, "web");
    const page = await showPage(adb, dir);
    return { ok: true, data: { serial: adb.serial, dir, buildMs: built.ms, page }, lines: [`built the page in ${String(Math.round(built.ms / 1000))} s, pushed it to ${dir}, page ${page}`, overlayKeepsApkPage] };
  };
  if (!watch) return once();
  const attempt = () => once().catch((failure: unknown): CommandResult => ({ ok: false, message: failure instanceof Error ? failure.message : String(failure) }));
  const sources = [path.join(ctx.rootDir, "apps/app/src"), path.join(ctx.rootDir, "apps/app/public"),
    ...fs.readdirSync(path.join(ctx.rootDir, "packages")).filter((name) => name !== "cli").map((name) => path.join(ctx.rootDir, "packages", name, "src"))].filter((dir) => fs.existsSync(dir));
  let changed = false;
  let stopped = false;
  let wake = () => {};
  const stop = () => { stopped = true; wake(); };
  const watchers = sources.map((source) => fs.watch(source, { recursive: true }, () => { changed = true; wake(); }));
  process.once("SIGINT", stop);
  try {
    let last = await attempt();
    for (;;) {
      ctx.io.writeOut(`${last.ok ? (last.lines ?? []).join("\n") : last.message}\nwatching ${String(sources.length)} source trees; Ctrl-C stops\n`);
      await new Promise<void>((resolve) => { wake = resolve; if (changed || stopped) resolve(); });
      if (stopped) return last;
      await sleepMs(300);
      changed = false;
      last = await attempt();
    }
  } finally {
    process.off("SIGINT", stop);
    for (const watcher of watchers) watcher.close();
  }
}

/** The port of the development server `device serve` runs, on this machine and, through `adb reverse`, on the phone; `pnpm dev` keeps 5173. */
const DEV_SERVER_PORT = 5180;

/**
 * Runs a Vite development server on this machine until Ctrl-C and, once it answers, points a debug Alpha's bridge at it,
 * so a saved component reaches the phone's page by Fast Refresh with its state kept (Vite's `vibelangHmrGuard` stops a save
 * whose `.vibe` importers compile to the same JavaScript from reloading it); a save that changes a `.vibe` module's
 * output, or one to a module that exports more than components, reloads the page. The bridge takes the APK's own configuration with
 * `server.url` on the server, reached through `adb reverse`; the page keeps the phone's agent and plugins, at the
 * server's origin. The server's output goes to stderr, so stdout holds only the command's result.
 */
async function serve(adb: Adb, ctx: CliContext): Promise<CommandResult> {
  const port = String(DEV_SERVER_PORT);
  const origin = `http://localhost:${port}`;
  const answers = () => fetch(`http://127.0.0.1:${port}/`).then(() => true, () => false);
  if (await answers()) return { ok: false, exitCode: 2, message: `Something already answers on port ${port} (ss -ltnp 'sport = :${port}' names it); stop it first, or Alpha would load another server's page. Alpha's page is unchanged.` };
  const server = spawn("pnpm", ["--filter", "@repo/app", "android", "serve", port], { cwd: ctx.rootDir, stdio: ["ignore", 2, 2] });
  const ended: { exit?: number | null } = {};
  const stopped = once(server, "close").then(([code]) => { ended.exit = typeof code === "number" ? code : null; });
  const keep = () => {};
  process.on("SIGINT", keep);
  try {
    for (let waited = 0; ended.exit === undefined && !(await answers()); waited++) {
      if (waited >= 300) {
        server.kill("SIGINT");
        await stopped;
        return { ok: false, message: `The development server did not answer on port ${port} within 300 s; Alpha's page is unchanged.` };
      }
      await sleepMs(1000);
    }
    if (ended.exit !== undefined) return { ok: false, data: { serial: adb.serial, origin, exit: ended.exit }, message: `The development server exited ${String(ended.exit)} before it answered (is port ${port} taken?); Alpha's page is unchanged.` };
    const apkConfig = record(JSON.parse(await adb.shell(`unzip -p "$(pm path ${ALPHA_PACKAGE} | grep -m1 '/base\\.apk$' | cut -d: -f2)" assets/capacitor.config.json`)));
    const staged = path.join(ctx.rootDir, pushedTrees.server.source);
    fs.mkdirSync(staged, { recursive: true });
    fs.writeFileSync(path.join(staged, "capacitor.config.json"), JSON.stringify({ ...apkConfig, server: { ...record(apkConfig.server), url: origin, cleartext: true } }));
    await pushTree(adb, ctx.rootDir, "server");
    await adb.host(["reverse", `tcp:${port}`, `tcp:${port}`]);
    await restartAlpha(adb);
    ctx.io.writeErr(`Alpha's page loads from ${origin}; Ctrl-C stops the server, and pnpm cli device serve --clear goes back to the APK's page.\n${overlayKeepsApkPage}\n`);
    await stopped;
    const exit = ended.exit ?? null;
    if (exit !== null && exit !== 0 && exit !== 130) return { ok: false, data: { serial: adb.serial, origin, exit }, message: `The development server exited ${String(exit)}; Alpha's page still loads from ${origin} until pnpm cli device serve --clear.` };
    return { ok: true, data: { serial: adb.serial, origin, exit }, lines: [`the development server stopped; Alpha's page still loads from ${origin} until pnpm cli device serve --clear`] };
  } finally {
    process.off("SIGINT", keep);
  }
}

const overlayKeepsApkPage = "The Ask Alpha voice overlay keeps the APK's page until an APK is installed.";

const serviceRefusal = "Only the zero-cloud local runner (local AI, signed out of Alpha Cloud) takes a pushed agent; eliza's AgentService, which runs whenever Alpha is signed in, starts the APK's.";

async function agent(adb: Adb, ctx: CliContext): Promise<CommandResult> {
  const before = await runningAgent(adb, 0);
  if (before?.runner === "service") return { ok: false, exitCode: 2, message: `Alpha's agent runs under eliza's AgentService (${before.script}). ${serviceRefusal}` };
  const say = (line: string) => ctx.io.writeErr(`${line}\n`);
  const built = await inSlot(say, () => ran(ctx.rootDir, "pnpm", ["--filter", "@repo/app", "android", "pack"], say));
  if (!built.ok) return { ok: false, message: `The agent pack did not build:\n${built.tail}` };
  const changed = await apkOnlyChanges(adb, ctx.rootDir);
  if (changed.length > 0) {
    return { ok: false, data: { serial: adb.serial, apkOnlyChanges: changed }, message: `The pack changes ${changed.join(", ")}, which a pushed agent takes from the phone's APK: install a debug APK built from this tree.` };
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

const subcommands = ["logs", "console", "eval", "reload", "shot", "pan", "web", "serve", "agent"] as const;

/**
 * The phone loop: read what Alpha on a phone logs, prints and shows, and put a page or agent built from this tree on a
 * debug build of it without building an APK, or serve the page to it with hot replacement.
 */
export const deviceCommand = defineCommand({
  name: "device",
  summary: "Read Alpha's logs, console and screen on a phone, and push or serve this tree's page, or push its agent, to a debug build",
  usage: "pnpm cli device <logs|console|eval <expression>|reload|shot|pan [--launch PACKAGE] [--gestures left,right,…]|web [--watch]|serve|agent> [--serial SERIAL] [--clear] [--json]",
  flags: {
    serial: { kind: "string", description: "adb serial of the phone (default: the one ready device)" },
    lines: { kind: "string", description: "logs: how many lines of logcat and of the agent log (default 200)" },
    seconds: { kind: "string", description: "console: how long to listen (default 10)" },
    out: { kind: "string", description: "shot: the PNG to write (default: a new file in the system temp directory)" },
    watch: { kind: "boolean", description: "web: build and push again whenever the app's or a package's source changes" },
    clear: { kind: "boolean", description: "web, serve, agent: remove the pushed page, server or agent, so Alpha takes the APK's own again" },
    launch: { kind: "string", description: "pan: the package to open first, such as com.google.android.apps.maps (default: measure the app in front)" },
    gestures: { kind: "string", description: "pan: the moves to make, a comma list of left, right, up, down, zoom-in (default left,left,right,right,up,down,zoom-in)" },
    label: { kind: "string", description: "pan: the name to report for the app measured" },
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
    if (sub === "pan") {
      const chosen = gesturesFrom(flags.gestures);
      return typeof chosen === "string" ? { ok: false, exitCode: 2, message: chosen } : pan(adb, chosen, flags.launch, flags.label);
    }
    const kind: Pushed = sub === "web" ? "web" : sub === "serve" ? "server" : "agent";
    const refused = await notDebugBuild(adb, kind);
    if (refused !== undefined) return { ok: false, exitCode: 2, message: refused };
    if (flags.clear) {
      await clearTree(adb, kind);
      if (kind === "agent") return restarted(adb, false);
      if (kind === "server") {
        await adb.host(["reverse", "--remove", `tcp:${String(DEV_SERVER_PORT)}`]).catch(() => "");
        await restartAlpha(adb);
        return { ok: true, data: { serial: adb.serial }, lines: ["removed the development server's configuration; Alpha restarted on the APK's page"] };
      }
      const page = await showPage(adb, undefined);
      return { ok: true, data: { serial: adb.serial, page }, lines: [`removed the pushed page; Alpha's page ${page === "not running" ? "is not running" : "serves the APK's again"}`] };
    }
    return kind === "web" ? web(adb, ctx, flags.watch) : kind === "server" ? serve(adb, ctx) : agent(adb, ctx);
  },
});
