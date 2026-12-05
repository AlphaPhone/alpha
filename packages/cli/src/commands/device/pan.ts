import { execFile } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { scheduler } from "node:timers/promises";
import { promisify } from "node:util";
import type { CommandResult } from "../../runner.ts";
import { type Adb, focusedWindow, shellWord } from "../qa/device-adb.ts";

const run = promisify(execFile);

/** One move a person makes on a map: a drag one way, or a double tap that zooms in. */
export type Gesture = "left" | "right" | "up" | "down" | "zoom-in";

const gestures: readonly Gesture[] = ["left", "right", "up", "down", "zoom-in"];

/** The moves `pan` makes when none are named: drags that reach new ground, drags back over seen ground, and a zoom. */
export const defaultGestures: readonly Gesture[] = ["left", "left", "right", "right", "up", "down", "zoom-in"];

/** One frame screenrecord wrote: when, and what share of its pixels changed from the frame before. */
export interface Frame {
  readonly at: number;
  readonly changed: number;
}

/** How long one gesture kept the screen changing. */
export interface Settled {
  readonly gesture: Gesture;
  readonly movedAtMs: number | null;
  readonly settledAtMs: number | null;
  readonly afterLiftMs: number | null;
  readonly frames: number;
}

const swipeMs = 300;
const moving = 0.02;
const still = 0.004;

/** The gestures `--gestures` names, or why it names none. */
export function gesturesFrom(flag: string | undefined): readonly Gesture[] | string {
  if (flag === undefined) return defaultGestures;
  const named = flag.split(",").map((one) => one.trim()).filter(Boolean);
  const unknown = named.filter((one) => !gestures.some((known) => known === one));
  if (named.length === 0 || unknown.length > 0) return `--gestures takes a comma list of ${gestures.join(", ")}, not "${flag}".`;
  return named.filter((one): one is Gesture => gestures.some((known) => known === one));
}

/** When the screen first moved under `gesture`, when it last changed, and how long after the finger lifted it kept changing. */
export function settled(gesture: Gesture, frames: readonly Frame[]): Settled {
  const moved = frames.find((frame) => frame.changed >= moving);
  const last = [...frames].reverse().find((frame) => frame.changed >= still);
  const movedAtMs = moved === undefined ? null : Math.round(moved.at * 1000);
  const settledAtMs = last === undefined ? null : Math.round(last.at * 1000);
  const lift = movedAtMs === null ? null : movedAtMs + (gesture === "zoom-in" ? 0 : swipeMs);
  const afterLiftMs = lift === null || settledAtMs === null ? null : Math.max(0, settledAtMs - lift);
  return { gesture, movedAtMs, settledAtMs, afterLiftMs, frames: frames.length };
}

/** The middle value of `values`, or null when there are none. */
export function median(values: readonly number[]): number | null {
  if (values.length === 0) return null;
  const sorted = [...values].sort((a, b) => a - b);
  const half = Math.floor(sorted.length / 2);
  return sorted.length % 2 === 1 ? sorted[half] ?? null : Math.round(((sorted[half - 1] ?? 0) + (sorted[half] ?? 0)) / 2);
}

function inputFor(gesture: Gesture, width: number, height: number): string {
  const [x, y] = [Math.round(width / 2), Math.round(height / 2)];
  const reach = Math.round(width * 0.35);
  const swipe = (dx: number, dy: number) => `input swipe ${String(x - dx)} ${String(y - dy)} ${String(x + dx)} ${String(y + dy)} ${String(swipeMs)}`;
  if (gesture === "left") return swipe(-reach, 0);
  if (gesture === "right") return swipe(reach, 0);
  if (gesture === "up") return swipe(0, -reach);
  if (gesture === "down") return swipe(0, reach);
  return `input tap ${String(x)} ${String(y)}; input tap ${String(x)} ${String(y)}`;
}

async function screenSize(adb: Adb): Promise<{ width: number; height: number }> {
  const sizes = [...(await adb.shell("wm size")).matchAll(/(\d+)x(\d+)/g)];
  const [, width = "1080", height = "2400"] = sizes.at(-1) ?? [];
  return { width: Number(width), height: Number(height) };
}

export async function framesOf(video: string): Promise<readonly Frame[]> {
  const probed = await run("ffprobe", ["-v", "error", "-select_streams", "v:0", "-show_entries", "frame=pts_time", "-of", "csv=p=0", video], { maxBuffer: 16 << 20 });
  const times = probed.stdout.split("\n").map((line) => Number(line.trim().replace(/,$/, ""))).filter((at) => Number.isFinite(at) && at >= 0);
  const [w, h] = [72, 160];
  const pixels = await run("ffmpeg", ["-v", "error", "-i", video, "-fps_mode", "passthrough", "-vf", `scale=${String(w)}:${String(h)},format=gray`, "-f", "rawvideo", "-"], { encoding: "buffer", maxBuffer: 256 << 20 });
  const size = w * h;
  const count = Math.min(times.length, Math.floor(pixels.stdout.length / size));
  const first = times[0] ?? 0;
  return Array.from({ length: count }, (_, index) => {
    if (index === 0) return { at: 0, changed: 0 };
    let differ = 0;
    for (let at = 0; at < size; at += 1) if (Math.abs((pixels.stdout[index * size + at] ?? 0) - (pixels.stdout[(index - 1) * size + at] ?? 0)) > 16) differ += 1;
    return { at: (times[index] ?? first) - first, changed: differ / size };
  });
}

async function measure(adb: Adb, gesture: Gesture, size: { width: number; height: number }, dir: string, index: number): Promise<Settled> {
  const remote = `/data/local/tmp/alpha-pan-${String(index)}.mp4`;
  await adb.shell(`rm -f ${remote}; (screenrecord --time-limit 7 --bit-rate 12000000 ${remote} &) ; sleep 1; ${inputFor(gesture, size.width, size.height)}; sleep 7`);
  await scheduler.wait(500);
  const local = path.join(dir, `${String(index)}-${gesture}.mp4`);
  await adb.host(["pull", remote, local]);
  await adb.shell(`rm -f ${remote}`);
  return settled(gesture, await framesOf(local));
}

/**
 * Makes the same drags and zoom on whatever map app is in front of the phone, records the screen through each, and
 * reports how long the screen kept changing after the finger lifted: the time a person waits for the map to fill in.
 * The same moves on Alpha's Maps and on another maps app compare the two on one phone and one network.
 */
export async function pan(adb: Adb, chosen: readonly Gesture[], launch: string | undefined, label: string | undefined): Promise<CommandResult> {
  if (launch !== undefined) {
    await adb.shell(`monkey -p ${shellWord(launch)} -c android.intent.category.LAUNCHER 1`);
    await scheduler.wait(6000);
  }
  const window = await focusedWindow(adb);
  const size = await screenSize(adb);
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "alpha-pan-"));
  const results: Settled[] = [];
  for (const [index, gesture] of chosen.entries()) {
    results.push(await measure(adb, gesture, size, dir, index));
    await scheduler.wait(1500);
  }
  const waits = results.map((one) => one.afterLiftMs).filter((ms): ms is number => ms !== null);
  const name = label ?? launch ?? window;
  const data = { serial: adb.serial, app: name, window, screen: size, videos: dir, medianAfterLiftMs: median(waits), worstAfterLiftMs: waits.length === 0 ? null : Math.max(...waits), gestures: results };
  return {
    ok: true,
    data,
    lines: [
      `${name} on ${adb.serial}: after the finger lifts, the map kept changing for a median ${String(data.medianAfterLiftMs ?? "?")} ms (worst ${String(data.worstAfterLiftMs ?? "?")} ms) over ${String(waits.length)} of ${String(results.length)} moves`,
      ...results.map((one) => `  ${one.gesture.padEnd(8)} ${one.afterLiftMs === null ? "no motion seen" : `${String(one.afterLiftMs)} ms after lift`}  (${String(one.frames)} frames)`),
      `  recordings: ${dir}`,
    ],
  };
}
