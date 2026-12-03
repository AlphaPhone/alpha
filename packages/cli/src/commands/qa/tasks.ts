import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { scheduler } from "node:timers/promises";
import type { CliContext, CommandResult, FlagValues } from "../../runner.ts";
import { type Adb, adbFor, ALPHA_PACKAGE, isSerial, pressKey, readySerials, type ScreenPoint, tap, versionCode, wakeAndUnlock } from "./device-adb.ts";
import { openPage, type Page, type PageState } from "./device-page.ts";
import { type DeviceSession, runDeviceCase, steady, until } from "./device-run.ts";
import { agentStateDir } from "./device-store.ts";
import { endTalk, home, startTalk } from "./device-talk.ts";
import type { deviceFlags } from "./device.ts";
import type { QaCase } from "./matrix.ts";

/** The activity on top of the phone and the task that holds it. */
interface Front {
  readonly activity: string;
  readonly task: string;
}

/**
 * What one check of the task launcher found: `observed` records what the phone did where the outcome is the agent's
 * or the owner's to judge, rather than the launcher's.
 */
export interface TaskCheck {
  readonly name: string;
  readonly verdict: "pass" | "fail" | "observed";
  readonly reason: string;
  readonly front: Front;
  readonly view: string;
  readonly voice: string;
}

/** What `qa tasks` found on one phone. */
export interface TasksReport {
  readonly serial: string;
  readonly alphaVersion: string;
  readonly outDir: string;
  readonly checks: readonly TaskCheck[];
}

/** One phone and Alpha's page on it, with what the checks need between them. */
interface Run {
  readonly adb: Adb;
  readonly session: DeviceSession;
  readonly page: Page;
  readonly centre: ScreenPoint;
  readonly look: () => Promise<PageState>;
}

const HOME_ACTIVITY = `${ALPHA_PACKAGE}/.MainActivity`;
const APPS = ["Phone", "Messages", "Contacts", "Inbox", "Telegram", "Slack", "Calendar", "Clock", "Reminders", "Browser", "Camera", "Photos", "Maps", "Notes", "Files", "Workflows", "Wallet", "Settings"] as const;
const STANDALONE_CLOCK = "ai.alphacompute.clock/";
const TALK_STARTS = "Talk starts listening at Home";
const TALK_MOVED = "Talk when the owner switches app from Recents";
const CHAT_AT_HOME = "Ask Alpha in an app's task shows the chat begun at Home";
const TOLD_FRONT = "The agent is told the app whose task is in front";
const ANSWER_ELSEWHERE = "The agent's answer in another task";

/** The activity in front, read again after a dropped adb connection, which a phone reached over a network sees. */
async function frontOf(adb: Adb, attempt = 0): Promise<Front> {
  const read = await adb.shell("dumpsys activity activities | grep -m1 topResumedActivity").catch(async (dropped: unknown) => {
    if (attempt === 2) throw dropped;
    await scheduler.wait(1500);
    return undefined;
  });
  if (read === undefined) return frontOf(adb, attempt + 1);
  const [, activity = "", task = ""] = /\s(\S+\/\S+)\s+t(\d+)\}/.exec(read) ?? [];
  return { activity, task };
}

/** Clock opens the standalone Clock where the phone has it installed, on every launcher. */
const handedOff = (view: string, front: Front) => view === "Clock" && front.activity.startsWith(STANDALONE_CLOCK);

const appOf = (front: Front) => /\/\.views\.(\w+)$/.exec(front.activity)?.[1] ?? "";

async function appTasks(adb: Adb): Promise<number> {
  return (await adb.shell("dumpsys activity recents")).split("\n").filter((line) => /^\s*\* Recent #\d+: Task\{.* type=standard A=\d+:/.test(line) && line.includes(`:${ALPHA_PACKAGE}`)).length;
}

async function settle(run: Run, done: (state: PageState) => boolean): Promise<{ readonly front: Front; readonly state: PageState }> {
  const state = await until(run.look, done, 8000);
  return { front: await frontOf(run.adb), state };
}

function checked(name: string, held: boolean, reason: string, at: { readonly front: Front; readonly state: PageState }): TaskCheck {
  return { name, verdict: held ? "pass" : "fail", reason, front: at.front, view: at.state.drawn, voice: at.state.voice };
}

async function openTile(run: Run, view: string): Promise<{ readonly front: Front; readonly state: PageState }> {
  await home(run);
  const tile = (state: PageState) => state.tiles.find((one) => one.label === view)?.at;
  const at = tile(await steady(run.look, tile));
  if (at === undefined) throw new Error(`Home shows no ${view} tile.`);
  await tap(run.adb, at);
  const drawn = await settle(run, (state) => state.drawn === view);
  const end = performance.now() + 8000;
  let front = drawn.front;
  while (appOf(front) !== view && !handedOff(view, front) && performance.now() < end) {
    await scheduler.wait(400);
    front = await frontOf(run.adb);
  }
  return { front, state: drawn.state };
}

async function fromRecents(run: Run, act: (centre: ScreenPoint) => Promise<void>): Promise<void> {
  await pressKey(run.adb, "APP_SWITCH");
  const end = performance.now() + 8000;
  while (!(await frontOf(run.adb)).activity.endsWith("RecentsActivity") && performance.now() < end) await scheduler.wait(400);
  await scheduler.wait(1200);
  await act(run.centre);
  await scheduler.wait(2500);
}

function ask(prompt: string, startView: string): QaCase {
  return { id: `tasks-${startView.toLowerCase()}`, area: "tasks", prompt, startView, fixture: "", setup: {}, outward: false, expect: {}, device: { expect: {} } };
}

async function ownTasks(run: Run): Promise<TaskCheck> {
  await home(run);
  const shown = new Set((await run.look()).tiles.map((tile) => tile.label));
  const opened = APPS.filter((view) => shown.has(view));
  const seen: { readonly view: string; readonly front: Front; readonly state: PageState }[] = [];
  for (const view of opened) seen.push({ view, ...(await openTile(run, view)) });
  const own = seen.filter((one) => !handedOff(one.view, one.front));
  const wrong = own.filter((one) => appOf(one.front) !== one.view || one.state.drawn !== one.view);
  const tasks = new Set(own.map((one) => one.front.task));
  const last = seen.at(-1) ?? { front: await frontOf(run.adb), state: await run.look() };
  const handed = seen.filter((one) => handedOff(one.view, one.front)).map((one) => one.view);
  return checked("Each app opens in a task of its own", opened.length > 0 && wrong.length === 0 && tasks.size === own.length,
    wrong.length > 0 ? `${wrong.map((one) => `${one.view} opened ${one.front.activity} drawing ${one.state.drawn || "nothing"}`).join("; ")}`
      : `${own.map((one) => one.view).join(", ")} in ${String(tasks.size)} tasks of their own${handed.length > 0 ? `; ${handed.join(", ")} opened the standalone app` : ""}`, last);
}

async function recentsSwitch(run: Run): Promise<TaskCheck> {
  await home(run);
  await fromRecents(run, (centre) => tap(run.adb, centre));
  const at = await settle(run, (state) => state.drawn === "Settings");
  return checked("Recents brings an app's task forward, drawing that app", appOf(at.front) === "Settings" && at.state.drawn === "Settings", `the card in the middle, the app last opened, gave ${at.front.activity} drawing ${at.state.drawn}`, at);
}

async function backHome(run: Run): Promise<TaskCheck> {
  await pressKey(run.adb, "BACK");
  const at = await settle(run, (state) => state.drawn === "Home");
  return checked("Back leaves an app for Home", at.front.activity === HOME_ACTIVITY && at.state.drawn === "Home", `Back from Settings gave ${at.front.activity} drawing ${at.state.drawn}`, at);
}

async function flingCloses(run: Run): Promise<TaskCheck> {
  await openTile(run, "Notes");
  const before = await appTasks(run.adb);
  await fromRecents(run, (centre) => run.adb.shell(`input touchscreen swipe ${String(centre.x)} ${String(centre.y)} ${String(centre.x)} 20 120`).then(() => undefined));
  await home(run);
  const after = await appTasks(run.adb);
  const at = await settle(run, (state) => state.drawn === "Home");
  return checked("A fling in Recents closes one app's task", after === before - 1, `with Notes in front, app tasks in Recents went from ${String(before)} to ${String(after)}`, at);
}

async function chatAcrossTasks(run: Run): Promise<readonly TaskCheck[]> {
  const first = await runDeviceCase(run.session, ask("Please remember the word pineapple for me.", "Home"), true);
  const second = await runDeviceCase(run.session, ask("What word did I ask you to remember?", "Notes"), true);
  const at = { front: await frontOf(run.adb), state: await run.look() };
  const earlier = first.device?.turn?.messageId ?? "";
  const views = [first.device?.viewAtAsk ?? "", second.device?.viewAtAsk ?? ""].map((view) => view.toLowerCase());
  const unrun = [first, second].flatMap((one) => one.status === "error" ? [`"${one.prompt}" could not run: ${one.observed?.error ?? one.skipped ?? "no reason"}`] : []).join("; ");
  return [
    checked(CHAT_AT_HOME, earlier !== "" && at.state.messageIds.includes(earlier) && appOf(at.front) === "Notes",
      unrun || `in ${at.front.activity} the chat ${at.state.messageIds.includes(earlier) ? "holds" : "lacks"} Home's message ${earlier || "(none recorded)"}`, at),
    checked(TOLD_FRONT, views[0] === "home" && views[1] === "notes", unrun || `asked at Home it was told ${views[0] || "nothing"}, in Notes' task ${views[1] || "nothing"}`, at),
    { name: ANSWER_ELSEWHERE, verdict: "observed", reason: JSON.stringify((second.device?.turn?.reply || (second.device?.shownReplies ?? []).join(" ")).slice(0, 200)), front: at.front, view: at.state.drawn, voice: at.state.voice },
  ];
}

async function talkThroughMoves(run: Run): Promise<readonly TaskCheck[]> {
  const listening = { state: await startTalk(run), front: await frontOf(run.adb) };
  const startedOk = checked(TALK_STARTS, listening.state.voice === "Listening", `Talk shows ${listening.state.voice || "nothing"}`, listening);
  await fromRecents(run, (centre) => tap(run.adb, centre));
  const moved = { front: await frontOf(run.adb), state: await run.look() };
  const ended = moved.state.voice === "" ? "" : `; ${await endTalk(run)}`;
  return [startedOk, {
    name: TALK_MOVED, verdict: "observed",
    reason: `${moved.front.activity} drawing ${moved.state.drawn}; Talk shows ${moved.state.voice || "nothing"} (spec/app/voice/index.md: a move the conversation did not ask for ends Talk)${ended}`,
    front: moved.front, view: moved.state.drawn, voice: moved.state.voice,
  }];
}

/** Each check of the launcher with the titles of the rows it reports, so that a check that throws keeps its rows' names. */
const CHECKS: readonly { readonly titles: readonly [string, ...string[]]; readonly run: (run: Run) => Promise<TaskCheck | readonly TaskCheck[]> }[] = [
  { titles: ["Each app opens in a task of its own"], run: ownTasks },
  { titles: ["Recents brings an app's task forward, drawing that app"], run: recentsSwitch },
  { titles: ["Back leaves an app for Home"], run: backHome },
  { titles: ["A fling in Recents closes one app's task"], run: flingCloses },
  { titles: [CHAT_AT_HOME, TOLD_FRONT, ANSWER_ELSEWHERE], run: chatAcrossTasks },
  { titles: [TALK_STARTS, TALK_MOVED], run: talkThroughMoves },
];

/** Walks Alpha's task launcher on the phone: own tasks, Recents, Back, a fling, Ask Alpha's chat and context, and Talk. */
export async function runQaTasks(flags: FlagValues<typeof deviceFlags>, ctx: CliContext): Promise<CommandResult<TasksReport>> {
  const unused = (["area", "only", "matrix"] as const).filter((flag) => flags[flag] !== undefined);
  if (unused.length > 0) return { ok: false, exitCode: 2, message: `qa tasks runs every check of the launcher and takes no ${unused.map((flag) => `--${flag}`).join(" or ")}.` };
  const ready = await readySerials();
  const serial = flags.serial ?? (ready.length === 1 ? ready[0] : undefined);
  if (serial === undefined || !isSerial(serial) || !ready.includes(serial)) return { ok: false, exitCode: 2, message: `Pass --serial: adb lists ${ready.length === 0 ? "no ready device" : ready.join(", ")}.` };
  const adb = adbFor(serial);
  if (!(await wakeAndUnlock(adb))) return { ok: false, message: "The phone stayed locked after a swipe up." };
  const outDir = flags.out === undefined ? fs.mkdtempSync(path.join(os.tmpdir(), "alpha-qa-tasks-")) : path.resolve(ctx.cwd, flags.out);
  fs.mkdirSync(outDir, { recursive: true });
  const [, width = "1080", height = "2400"] = /(\d+)x(\d+)/.exec(await adb.shell("wm size")) ?? [];
  await pressKey(adb, "HOME");
  await scheduler.wait(1500);
  const page = await openPage(adb);
  const session: DeviceSession = { adb, rootDir: ctx.rootDir, outDir, stateDir: await agentStateDir(adb), timeoutMs: Number(flags.timeout ?? "120") * 1000 };
  const run: Run = { adb, session, page, centre: { x: Math.round(Number(width) / 2), y: Math.round(Number(height) * 0.45) }, look: () => page.look("", []) };
  const checks: TaskCheck[] = [];
  try {
    for (const check of CHECKS) {
      const found = await check.run(run).then((done) => [done].flat(), async (error: unknown) => {
        const front = await frontOf(adb);
        const reason = error instanceof Error ? error.message : String(error);
        return check.titles.map((name) => ({ name, verdict: "fail" as const, reason, front, view: "", voice: "" }));
      });
      checks.push(...found);
      if (!ctx.json) for (const one of found) ctx.io.writeErr(`[${one.verdict}] ${one.name}: ${one.reason}\n`);
    }
  } finally {
    await page.close();
  }
  const report: TasksReport = { serial, alphaVersion: await versionCode(adb, ALPHA_PACKAGE), outDir, checks };
  fs.writeFileSync(path.join(outDir, "tasks.json"), `${JSON.stringify(report, null, 2)}\n`);
  const failed = checks.filter((one) => one.verdict === "fail");
  const summary = `${String(checks.length - failed.length)} of ${String(checks.length)} held on ${serial} (Alpha ${report.alphaVersion}); tasks.json in ${outDir}`;
  return failed.length === 0 ? { ok: true, data: report, lines: [summary] } : { ok: false, message: summary, data: report };
}
