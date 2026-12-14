import { spawn } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import readline from "node:readline";

/** How one command of a lever step ended: its exit code, how long it took, and the end of what it printed. */
export interface Ran {
  readonly command: string;
  readonly ok: boolean;
  readonly code: number | null;
  readonly ms: number;
  readonly tail: string;
}

const tailLines = 60;

/** Run `command` in `cwd`, handing each line it prints to `said`, and answer how it ended; it never throws for a failing command. */
export function ran(cwd: string, command: string, args: readonly string[], said: (line: string) => void, env: Readonly<Record<string, string | undefined>> = {}): Promise<Ran> {
  const started = Date.now();
  const shown = `${command} ${args.join(" ")}`;
  return new Promise((done) => {
    const child = spawn(command, [...args], { cwd, env: { ...process.env, CI: "1", FORCE_COLOR: "0", NO_COLOR: "1", ...env }, stdio: ["ignore", "pipe", "pipe"] });
    const last: string[] = [];
    for (const stream of [child.stdout, child.stderr]) {
      readline.createInterface({ input: stream }).on("line", (line) => {
        last.push(line);
        if (last.length > tailLines) last.shift();
        said(line);
      });
    }
    const ended = (code: number | null) => done({ command: shown, ok: code === 0, code, ms: Date.now() - started, tail: last.join("\n") });
    child.once("error", (cause) => { last.push(cause.message); ended(null); });
    child.once("close", ended);
  });
}

const heavyScript = path.join(os.homedir(), ".cache/alpha/heavy");

async function whileHeld<A>(
  command: string,
  args: readonly string[],
  onClose: () => Error,
  work: () => Promise<A>,
  onHeld?: () => void,
): Promise<A> {
  const holder = spawn(command, [...args, "sh", "-c", "echo held; cat >/dev/null"], { stdio: ["pipe", "pipe", "ignore"] });
  try {
    await new Promise<void>((held, refused) => {
      holder.stdout.once("data", () => held());
      holder.once("error", refused);
      holder.once("close", () => refused(onClose()));
    });
    onHeld?.();
    return await work();
  } finally {
    holder.stdin.end();
  }
}

/**
 * Do `work` while holding one of the machine's heavy slots, where the machine has them (`~/.cache/alpha/heavy`): the
 * memory-heavy commands of one lever step run in it one after another, so a step waits for a slot once. It is taken
 * after any lock the step holds, which is the order every agent on the machine takes them in.
 */
export async function inHeavySlot<A>(said: (line: string) => void, work: () => Promise<A>): Promise<A> {
  if (!fs.existsSync(heavyScript)) return work();
  const waited = Date.now();
  return whileHeld(
    heavyScript,
    [],
    () => new Error("the heavy slot holder ended before it held a slot"),
    work,
    () => {
      if (Date.now() - waited > 5_000) said(`[qa] waited ${Math.round((Date.now() - waited) / 1000)} s for a heavy slot`);
    },
  );
}

/** Whether this process already runs inside a heavy slot: a lever command takes its own slot per step, and inside one it would wait for locks while holding it. */
export function insideHeavy(): boolean {
  for (let pid = process.ppid, depth = 0; pid > 1 && depth < 12; depth += 1) {
    let words: string[];
    let parent: number;
    try {
      words = fs.readFileSync(`/proc/${pid}/cmdline`, "utf8").split("\0");
      parent = Number(/^\d+ \(.*\) \S (\d+)/su.exec(fs.readFileSync(`/proc/${pid}/stat`, "utf8"))?.[1] ?? 0);
    } catch {
      return false;
    }
    if (words.some((word) => word === heavyScript || word === "heavy" || word.endsWith("/heavy"))) return true;
    pid = parent;
  }
  return false;
}

/** Where the machine's shared locks are kept: the ones every agent working on these trees takes. */
export const locks = path.join(os.homedir(), ".cache/alpha/locks");

/** A lock another holder kept for longer than the caller would wait. */
export class LockBusy extends Error {}

const darwinLock = `
import fcntl, os, sys, time
file, mode, wait, *command = sys.argv[1:]
lock = open(file, "a")
operation = fcntl.LOCK_SH if mode == "-s" else fcntl.LOCK_EX
if not wait:
    fcntl.flock(lock, operation)
else:
    deadline = time.monotonic() + float(wait)
    while True:
        try:
            fcntl.flock(lock, operation | fcntl.LOCK_NB)
            break
        except BlockingIOError:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                sys.exit(1)
            time.sleep(min(remaining, 0.05))
os.set_inheritable(lock.fileno(), True)
os.execvp(command[0], command)
`;

/**
 * Do `work` while holding the lock file `name` of the shared locks, alone or `shared` with other holders, as `flock`
 * holds it: a rebuild holds the trees alone, a run shares them, and regenerating `gen/` holds the lock the agents agreed
 * on. With `waitSeconds` it waits no longer than that, and fails with `LockBusy`.
 * @throws {LockBusy} where the lock was not had in `waitSeconds`
 */
export async function locked<A>(name: string, shared: boolean, work: () => Promise<A>, waitSeconds?: number): Promise<A> {
  fs.mkdirSync(locks, { recursive: true });
  const mode = shared ? "-s" : "-x";
  const file = path.join(locks, name);
  const wait = waitSeconds?.toString() ?? "";
  const darwin = process.platform === "darwin";
  return whileHeld(
    darwin ? "python3" : "flock",
    darwin ? ["-c", darwinLock, file, mode, wait] : [mode, ...(wait ? ["-w", wait] : []), file],
    () => new LockBusy(`${name} is held by another`),
    work,
  );
}
