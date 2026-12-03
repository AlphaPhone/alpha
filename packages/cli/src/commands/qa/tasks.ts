import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { scheduler } from "node:timers/promises";
import type { CliContext, CommandResult, FlagValues } from "../../runner.ts";
import { type Adb, adbFor, ALPHA_PACKAGE, isSerial, pressKey, readySerials, type ScreenPoint, tap, versionCode, wakeAndUnlock } from "./device-adb.ts";
import { openPage, type Page, type PageState } from "./device-page.ts";
import { type DeviceSession, runDeviceCase, steady, until } from "./device-run.ts";
import { agentStateDir } from "./device-store.ts";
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
const OPENED = ["Notes", "Calendar", "Settings"] as const;

async function frontOf(adb: Adb): Promise<Front> {
  const [, activity = "", task = ""] = /\s(\S+\/\S+)\s+t(\d+)\}/.exec(await adb.shell("dumpsys activity activities | grep -m1 topResumedActivity")) ?? [];
  return { activity, task };
}

const appOf = (front: Front) => /\/\.views\.(\w+)$/.exec(front.activity)?.[1] ?? "";

async function appTasks(adb: Adb): Promise<number> {
  return (await adb.shell("dumpsys activity recents")).split("\n").filter((line) => line.includes(`type=standard A=`) && line.includes(`:${ALPHA_PACKAGE}`)).length;
}

async function settle(run: Run, done: (state: PageState) => boolean): Promise<{ readonly front: Front; readonly state: PageState }> {
  const state = await until(run.look, done, 8000);
  return { front: await frontOf(run.adb), state };
}

function checked(name: string, held: boolean, reason: string, at: { readonly front: Front; readonly state: PageState }): TaskCheck {
  return { name, verdict: held ? "pass" : "fail", reason, front: at.front, view: at.state.drawn, voice: at.state.voice };
}

async function home(run: Run): Promise<void> {
  await pressKey(run.adb, "HOME");
  await settle(run, (state) => state.drawn === "Home");
}

async function openTile(run: Run, view: string): Promise<{ readonly front: Front; readonly state: PageState }> {
  await home(run);
  const tile = (state: PageState) => state.tiles.find((one) => one.label === view)?.at;
  const at = tile(await steady(run.look, tile));
  if (at === undefined) throw new Error(`Home shows no ${view} tile.`);
  await tap(run.adb, at);
  return settle(run, (state) => state.drawn === view);
}

async function fromRecents(run: Run, act: (centre: ScreenPoint) => Promise<void>): Promise<void> {
  await pressKey(run.adb, "APP_SWITCH");
  await scheduler.wait(2500);
  await act(run.centre);
  await scheduler.wait(2500);
}

function ask(prompt: string, startView: string): QaCase {
  return { id: `tasks-${startView.toLowerCase()}`, area: "tasks", prompt, startView, fixture: "", setup: {}, outward: false, expect: {}, device: { expect: {} } };
}

async function ownTasks(run: Run): Promise<TaskCheck> {
  const seen: { readonly view: string; readonly front: Front; readonly state: PageState }[] = [];
  for (const view of OPENED) seen.push({ view, ...(await openTile(run, view)) });
  const wrong = seen.filter((one) => appOf(one.front) !== one.view || one.state.drawn !== one.view);
  const tasks = new Set(seen.map((one) => one.front.task));
  const last = seen.at(-1) ?? { front: await frontOf(run.adb), state: await run.look() };
  return checked("Each app opens in a task of its own", wrong.length === 0 && tasks.size === OPENED.length,
    wrong.length > 0 ? `${wrong.map((one) => `${one.view} opened ${one.front.activity} drawing ${one.state.drawn || "nothing"}`).join("; ")}` : `${OPENED.join(", ")} in tasks ${[...tasks].join(", ")}`, last);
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
  await home(run);
  const before = await appTasks(run.adb);
  await fromRecents(run, (centre) => run.adb.shell(`input touchscreen swipe ${String(centre.x)} ${String(centre.y)} ${String(centre.x)} 20 120`).then(() => undefined));
  await home(run);
  const after = await appTasks(run.adb);
  const at = await settle(run, (state) => state.drawn === "Home");
  return checked("A fling in Recents closes one app's task", after === before - 1, `app tasks in Recents went from ${String(before)} to ${String(after)}`, at);
}

async function chatAcrossTasks(run: Run): Promise<readonly TaskCheck[]> {
  const first = await runDeviceCase(run.session, ask("Please remember the word pineapple for me.", "Home"), true);
  const second = await runDeviceCase(run.session, ask("What word did I ask you to remember?", "Notes"), true);
  const at = { front: await frontOf(run.adb), state: await run.look() };
  const earlier = first.device?.turn?.messageId ?? "";
  const views = [first.device?.viewAtAsk ?? "", second.device?.viewAtAsk ?? ""].map((view) => view.toLowerCase());
  const unrun = [first, second].flatMap((one) => one.status === "error" ? [`"${one.prompt}" could not run: ${one.observed?.error ?? one.skipped ?? "no reason"}`] : []).join("; ");
  return [
    checked("Ask Alpha in an app's task shows the chat begun at Home", earlier !== "" && at.state.messageIds.includes(earlier) && appOf(at.front) === "Notes",
      unrun || `in ${at.front.activity} the chat ${at.state.messageIds.includes(earlier) ? "holds" : "lacks"} Home's message ${earlier || "(none recorded)"}`, at),
    checked("The agent is told the app whose task is in front", views[0] === "home" && views[1] === "notes", unrun || `asked at Home it was told ${views[0] || "nothing"}, in Notes' task ${views[1] || "nothing"}`, at),
    { name: "The agent's answer in another task", verdict: "observed", reason: JSON.stringify((second.device?.turn?.reply || (second.device?.shownReplies ?? []).join(" ")).slice(0, 200)), front: at.front, view: at.state.drawn, voice: at.state.voice },
  ];
}

async function talkThroughMoves(run: Run): Promise<readonly TaskCheck[]> {
  await home(run);
  const talk = (await steady(run.look, (state) => state.talk?.at)).talk;
  if (talk === undefined) throw new Error("Ask Alpha shows no Talk button at Home.");
  await tap(run.adb, talk.at);
  const listening = await settle(run, (state) => state.voice === "Listening");
  const startedOk = checked("Talk starts listening at Home", listening.state.voice === "Listening", `Talk shows ${listening.state.voice || "nothing"}`, listening);
  await fromRecents(run, (centre) => tap(run.adb, centre));
  const moved = { front: await frontOf(run.adb), state: await run.look() };
  return [startedOk, {
    name: "Talk when the owner switches app from Recents", verdict: "observed",
    reason: `${moved.front.activity} drawing ${moved.state.drawn}; Talk shows ${moved.state.voice || "nothing"} (spec/app/voice/index.md: a move the conversation did not ask for ends Talk)`,
    front: moved.front, view: moved.state.drawn, voice: moved.state.voice,
  }];
}

const CHECKS: readonly ((run: Run) => Promise<TaskCheck | readonly TaskCheck[]>)[] = [ownTasks, recentsSwitch, backHome, flingCloses, chatAcrossTasks, talkThroughMoves];

/** Walks Alpha's task launcher on the phone: own tasks, Recents, Back, a fling, Ask Alpha's chat and context, and Talk. */
export async function runQaTasks(flags: FlagValues<typeof deviceFlags>, ctx: CliContext): Promise<CommandResult<TasksReport>> {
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
      const found = await check(run).then((done) => [done].flat(), async (error: unknown) => [{
        name: check.name, verdict: "fail" as const, reason: error instanceof Error ? error.message : String(error), front: await frontOf(adb), view: "", voice: "",
      }]);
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
