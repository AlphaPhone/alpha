import { execFile, spawn } from "node:child_process";
import fs from "node:fs";
import { pipeline } from "node:stream/promises";
import { sleepMs } from "../../lib/sleep.ts";
import { promisify } from "node:util";

const run = promisify(execFile);

function defaultDisplay(displays: string) {
  return displays.split(/(?=^\s*Display: mDisplayId=)/m).find((block) => /^\s*Display: mDisplayId=0\b/.test(block));
}

function visibleInset(display: string | undefined, type: "ime" | "navigationBars") {
  const state = display?.split("WindowInsetsStateController")[1]?.split("Control map:")[0];
  const sources = /^\s*InsetsSource\s+id=\S+\s+type=(ime|navigationBars)\s+frame=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\][^\n]*?\bvisible=true\b/gm;
  const match = [...(state ?? "").matchAll(sources)].find((source) => source[1] === type);
  if (!match) return undefined;
  const frame: readonly [number, number, number, number] = [Number(match[2]), Number(match[3]), Number(match[4]), Number(match[5])];
  return frame[2] > frame[0] && frame[3] > frame[1] ? frame : undefined;
}

/** The visible Android IME on the default display, in the same screen coordinates as a physical tap. */
export function visibleKeyboardFrame(displays: string) {
  return visibleInset(defaultDisplay(displays), "ime");
}

/** A docked keyboard and its focused owner, observed together on the default display. */
export function focusedKeyboard(displays: string, title: string) {
  const display = defaultDisplay(displays);
  const focus = display?.match(/^[ \t]*mCurrentFocus=.*$/gm);
  if (focus?.length !== 1) return undefined;
  const owner = /^mCurrentFocus=Window\{([0-9a-f]+) u0 ([^}]+)\}$/.exec(focus[0].trim());
  if (owner?.[2] !== title) return undefined;
  const ime = visibleInset(display, "ime");
  const navigation = visibleInset(display, "navigationBars");
  if (!ime || !navigation || ime[1] >= navigation[1] || ime[3] < navigation[1]) return undefined;
  return { token: owner[1], ime, navigation };
}

/** The process, resident and capture are separate lifetimes. A recording may move between surfaces. */
export function voiceIdentity(field: (name: string) => string | undefined) {
  const pid = field("pid"), interaction = field("interactionGeneration"), epoch = field("servingEpoch"), capture = field("voiceGeneration");
  if (!pid || !/^[1-9]\d*$/.test(pid) || !interaction || !/^\d+$/.test(interaction) ||
      !epoch || !/^\d+$/.test(epoch) || !capture || !/^\d+$/.test(capture)) return undefined;
  return { owner: [pid, interaction, epoch].join("/"), capture: BigInt(capture) };
}

/** Only the first capture after Talk belongs to this run. A lost session never becomes current again. */
export function followVoice(initial: NonNullable<ReturnType<typeof voiceIdentity>>) {
  let phase: "waiting" | "current" | "lost" = "waiting";
  return (now: ReturnType<typeof voiceIdentity>) => {
    if (phase === "lost" || !now || now.owner !== initial.owner) phase = "lost";
    else if (now.capture === initial.capture + 1n) phase = "current";
    else if (phase !== "waiting" || now.capture !== initial.capture) phase = "lost";
    return phase;
  };
}

/** The Alpha launcher's package on the phone. */
export const ALPHA_PACKAGE = "ai.alphacompute.alphaphone";

/** An adb serial that is safe to pass on a command line. */
export type Serial = string & { readonly __brand: "Serial" };

/** Whether `input` names one adb device and nothing else. */
export function isSerial(input: string): input is Serial {
  return /^[A-Za-z0-9._:-]+$/.test(input);
}

/** A point of the phone's screen, in device pixels. */
export interface ScreenPoint {
  readonly x: number;
  readonly y: number;
}

/** One phone, reached over adb. */
export interface Adb {
  readonly serial: Serial;
  /** Runs `command` in the phone's shell and returns what it printed. */
  readonly shell: (command: string) => Promise<string>;
  /** Runs `command` as root in the phone's shell. */
  readonly root: (command: string) => Promise<string>;
  /** Writes what `command` prints, byte for byte, into `file`. */
  readonly capture: (command: string, file: string) => Promise<void>;
  /** Runs adb itself with `args` for this phone. */
  readonly host: (args: readonly string[]) => Promise<string>;
}

/** `text` as one word of the phone's shell. */
export function shellWord(text: string): string {
  return `'${text.replaceAll("'", `'\\''`)}'`;
}

/** The argument with which `input text` types exactly `text`, when its key map can. */
export function inputTextArgument(text: string): string | undefined {
  if (!/^[\x20-\x7e]+$/.test(text) || text.includes("%s")) return undefined;
  return text.replaceAll(" ", "%s");
}

/** The serials adb lists as ready devices. */
export async function readySerials(): Promise<readonly string[]> {
  const { stdout } = await run("adb", ["devices"]);
  return stdout.split("\n").slice(1).map((line) => line.trim().split(/\s+/)).filter(([, state]) => state === "device").map(([serial]) => serial ?? "");
}

/** The phone a QA command drives: `wanted`, or the one ready device; otherwise why there is none. */
export async function pickSerial(wanted: string | undefined): Promise<{ readonly serial: Serial } | { readonly refused: string; readonly usage: boolean }> {
  const ready = await readySerials();
  const serial = wanted ?? (ready.length === 1 ? ready[0] : undefined);
  if (serial === undefined || !isSerial(serial)) return { refused: `Pass --serial: adb lists ${ready.length === 0 ? "no ready device" : ready.join(", ")}.`, usage: true };
  if (!ready.includes(serial)) return { refused: `adb does not list ${serial} as a ready device.`, usage: false };
  return { serial };
}

/** The phone `serial` names. */
export function adbFor(serial: Serial): Adb {
  const host = async (args: readonly string[]) => (await run("adb", ["-s", serial, ...args], { maxBuffer: 64 << 20 })).stdout;
  const shell = (command: string) => host(["shell", command]);
  return {
    serial,
    host,
    shell,
    root: (command) => shell(`su 0 sh -c ${shellWord(command)}`),
    capture: async (command, file) => {
      const child = spawn("adb", ["-s", serial, "exec-out", command], { stdio: ["ignore", "pipe", "ignore"] });
      const exited = new Promise<number | null>((resolve, reject) => {
        child.on("error", reject);
        child.on("close", resolve);
      });
      await pipeline(child.stdout, fs.createWriteStream(file));
      const code = await exited;
      if (code !== 0) throw new Error(`adb exec-out exited ${String(code)} for "${command.slice(0, 60)}"`);
    },
  };
}

/** Taps the screen at `point`. */
export async function tap(adb: Adb, point: ScreenPoint): Promise<void> {
  await adb.shell(`input tap ${String(Math.round(point.x))} ${String(Math.round(point.y))}`);
}

/** Presses one Android key, by its KEYCODE name. */
export async function pressKey(adb: Adb, key: "HOME" | "WAKEUP" | "SLEEP" | "ENTER" | "DEL" | "BACK" | "APP_SWITCH"): Promise<void> {
  await adb.shell(`input keyevent KEYCODE_${key}`);
}

/** Wakes the phone and swipes its PIN-less lock screen away; false when it stays locked. */
export async function wakeAndUnlock(adb: Adb): Promise<boolean> {
  const locked = async () => /isKeyguardShowing=true/.test(await adb.shell("dumpsys window | grep -E 'isKeyguardShowing'"));
  if (!/mWakefulness=Awake/.test(await adb.shell("dumpsys power | grep 'mWakefulness='"))) {
    await pressKey(adb, "WAKEUP");
    await sleepMs(1000);
  }
  if (!(await locked())) return true;
  const [, width = "1080", height = "2400"] = /(\d+)x(\d+)/.exec(await adb.shell("wm size")) ?? [];
  const middle = Math.round(Number(width) / 2);
  await adb.shell(`input swipe ${String(middle)} ${String(Math.round(Number(height) * 0.82))} ${String(middle)} ${String(Math.round(Number(height) * 0.25))} 200`);
  await sleepMs(1500);
  return !(await locked());
}

/** The window that has the phone's focus, as `package/activity`. */
export async function focusedWindow(adb: Adb): Promise<string> {
  return /mCurrentFocus=Window\{\S+ \S+ ([^}\s]+)\}/.exec(await adb.shell("dumpsys window | grep mCurrentFocus"))?.[1] ?? "";
}

/** The installed version code of `name`, as the phone reports it. */
export async function versionCode(adb: Adb, name: string): Promise<string> {
  return /versionCode=(\d+)/.exec(await adb.shell(`dumpsys package ${name} | grep versionCode`))?.[1] ?? "";
}
