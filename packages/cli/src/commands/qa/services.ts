import { spawn } from "node:child_process";
import { createHash } from "node:crypto";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { sleepMs } from "../../lib/sleep.ts";
import { record, text } from "./device-data.ts";
import { locked } from "./shell.ts";

/** What the lever reads of its running services (`packages/eliza-harness/src/qa.ts`, `QaServices`). */
export interface RunningServices {
  readonly file: string;
  readonly pid: number;
  readonly control: string;
  readonly token: string;
  readonly model: string;
  readonly modelLog: string;
  readonly built: string;
  readonly startedAt: number;
  /** Whether this call started them, and how long that took. */
  readonly startedMs?: number;
}

/** Where this worktree's QA services keep their state, and each run its records: outside the repository. */
export const stateOf = (root: string) => path.join(os.homedir(), ".cache/alpha/qa", createHash("sha256").update(fs.realpathSync(root)).digest("hex").slice(0, 12));

const mtime = (file: string) => fs.statSync(file, { throwIfNoEntry: false })?.mtimeMs ?? 0;

function maxMtimeIn(dir: string, predicate: (rel: string) => boolean): number {
  if (!fs.existsSync(dir)) return 0;
  const times = fs
    .readdirSync(dir, { recursive: true, encoding: "utf8" })
    .filter((name) => predicate(name.split(path.sep).join("/")))
    .map((name) => mtime(path.join(dir, name)));
  return Math.max(0, ...times);
}

export function builtFrom(root: string): string {
  const elizaLink = path.join(root, ".eliza");
  const cloudWorker = fs.existsSync(elizaLink)
    ? mtime(path.join(fs.realpathSync(elizaLink), "packages/cloud-worker/dist/src/main.js"))
    : 0;
  const harness = maxMtimeIn(
    path.join(root, "packages/eliza-harness/src"),
    (rel) => rel.endsWith(".ts") || rel.endsWith(".vibe"),
  );
  const emulate = maxMtimeIn(
    path.join(root, "vibestack/emulate"),
    (rel) => rel.endsWith(".ts") && !rel.startsWith("test/"),
  );
  const redact = mtime(path.join(root, "vibestack/redact.ts"));
  return JSON.stringify([cloudWorker, harness, emulate, redact, process.env.ALPHA_DEV_MODEL,
    process.env.ALPHA_DEV_TRAJECTORIES, process.env.NODE_ENV]);
}

function read(file: string): RunningServices | undefined {
  if (!fs.existsSync(file)) return undefined;
  const told = record(JSON.parse(fs.readFileSync(file, "utf8")));
  const pid = typeof told.pid === "number" ? told.pid : 0;
  return { file, pid, control: text(told.control), token: text(told.token), model: text(told.model), modelLog: text(told.modelLog), built: text(told.built), startedAt: typeof told.startedAt === "number" ? told.startedAt : 0 };
}

async function asked(services: RunningServices, method: string, route: string): Promise<boolean> {
  try {
    const answer = await fetch(`${services.control}${route}`, { method, headers: { authorization: `Bearer ${services.token}` }, signal: AbortSignal.timeout(5_000) });
    return answer.ok;
  } catch {
    return false;
  }
}

/** The services of this worktree if they are running and answer. */
export async function runningServices(root: string): Promise<RunningServices | undefined> {
  const found = read(path.join(stateOf(root), "services.json"));
  return found !== undefined && await asked(found, "GET", "/health") ? found : undefined;
}

/** Stop this worktree's services, and say whether any were running. */
export async function stopServices(root: string): Promise<boolean> {
  const found = await runningServices(root);
  if (found === undefined) return false;
  await asked(found, "POST", "/stop");
  for (let waited = 0; waited < 100 && fs.existsSync(found.file); waited += 1) await sleepMs(200);
  return true;
}

/**
 * The services a run uses, started where they are not running or were started on another build: eliza's cloud with one
 * funded owner over the real model `ALPHA_DEV_MODEL` names, or the scripted one, kept running between runs so a rerun
 * starts in seconds. They stop by themselves after 45 idle minutes.
 */
export function ensureServices(root: string, said: (line: string) => void): Promise<RunningServices> {
  return locked("qa-services.lock", false, () => startedServices(root, said));
}

async function startedServices(root: string, said: (line: string) => void): Promise<RunningServices> {
  const state = stateOf(root);
  const built = builtFrom(root);
  const found = await runningServices(root);
  if (found !== undefined && found.built === built) return found;
  if (found !== undefined) {
    said("[qa] the services were started on another build: restarting them");
    await stopServices(root);
  }
  const started = Date.now();
  said(`[qa] starting the services (eliza's cloud, model ${process.env.ALPHA_DEV_MODEL ?? "scripted"}): about a minute`);
  fs.mkdirSync(path.dirname(state), { recursive: true });
  const log = `${state}.log`;
  const file = path.join(state, "services.json");
  for (let attempt = 1; ; attempt += 1) {
    const out = fs.openSync(log, "w");
    const child = spawn(process.execPath, [path.join(root, "packages/eliza-harness/src/qa.ts")], {
      cwd: root, detached: true, stdio: ["ignore", out, out], env: { ...process.env, ALPHA_QA_STATE: state, ALPHA_QA_BUILT: built },
    });
    child.unref();
    fs.closeSync(out);
    while (child.exitCode === null && child.signalCode === null) {
      await sleepMs(500);
      const ready = read(file);
      if (ready !== undefined && ready.pid === child.pid && await asked(ready, "GET", "/health")) return { ...ready, startedMs: Date.now() - started };
      if (Date.now() - started > 420_000) throw new Error(`the QA services did not start in 7 minutes: see ${log}`);
    }
    const why = fs.readFileSync(log, "utf8").split("\n").filter((line) => /Error|error/u.test(line)).slice(0, 3).join(" | ").slice(0, 600);
    if (attempt === 2) throw new Error(`the QA services stopped while starting, twice (${child.exitCode ?? child.signalCode}): ${why}; see ${log}`);
    said(`[qa] the services stopped while starting (${why.slice(0, 200)}): starting them once more`);
  }
}
