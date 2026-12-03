// A directory lock for processes on one machine: the holder's pid is written
// before the lock becomes visible (atomic rename), and the holder touches the
// lock while it lives, so only a lock whose holder is gone, or that nobody
// touched for `staleMs` (a reused pid), is taken over. One waiter at a time
// breaks a stale lock, deciding again once it alone may, so a lock another
// waiter has just taken over is never broken in its place. A lock is moved
// aside before it is removed: a rename onto the emptied directory would
// otherwise take the lock while it is half removed.
import fs from "node:fs";
import path from "node:path";

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));
const BREAKER_STALE_MS = 10_000;
const CONTENTION_CODES = new Set(["EEXIST", "ENOTEMPTY", "EBUSY", "EISDIR"]);
const unique = (lock: string) => `${lock}.${process.pid}.${Math.random().toString(36).slice(2, 8)}`;

/** Marks a lock as held now: a waiter takes its lock with the time it last waited, not the time it began to. */
const touch = (dir: string) => { const at = new Date(); try { fs.utimesSync(dir, at, at); } catch { /* removed under us */ } };

function holderAlive(pid: number): boolean {
  if (!Number.isSafeInteger(pid) || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (error) {
    return (error as NodeJS.ErrnoException).code === "EPERM";
  }
}

function isContentionError(error: unknown): boolean {
  const code = (error as NodeJS.ErrnoException | undefined)?.code;
  if (!code) return false;
  if (CONTENTION_CODES.has(code)) return true;
  return process.platform === "win32" && (code === "EPERM" || code === "EACCES");
}

function removeUnchecked(lock: string) {
  const aside = `${unique(lock)}.gone`;
  try { fs.renameSync(lock, aside); } catch { return; }
  fs.rmSync(aside, { recursive: true, force: true });
}

function readOwner(lock: string): string | undefined {
  try { return fs.readFileSync(path.join(lock, "owner"), "utf8"); } catch { return undefined; }
}

async function withBreakerLock(lock: string, body: () => void): Promise<void> {
  const breaker = `${lock}.break`;
  for (;;) {
    try {
      fs.mkdirSync(breaker);
      break;
    } catch (error) {
      const code = (error as NodeJS.ErrnoException | undefined)?.code;
      if (code !== "EEXIST") throw error;
      try { if (Date.now() - fs.statSync(breaker).mtimeMs > BREAKER_STALE_MS) fs.rmdirSync(breaker); } catch { /* released meanwhile */ }
      await sleep(20);
    }
  }
  try {
    body();
  } finally {
    fs.rmSync(breaker, { recursive: true, force: true });
  }
}

function isStale(lock: string, staleMs: number): boolean | null {
  try {
    const rawPid = fs.readFileSync(path.join(lock, "pid"), "utf8").trim();
    const holder = /^\d+$/.test(rawPid) ? Number(rawPid) : NaN;
    if (!holderAlive(holder)) return true;
    return Date.now() - fs.statSync(lock).mtimeMs > staleMs;
  } catch { return null; }
}

export async function withLock<T>(lock: string, body: () => T | Promise<T>, staleMs = 60 * 60_000): Promise<T> {
  fs.mkdirSync(path.dirname(lock), { recursive: true });
  const scratch = unique(lock);
  const owner = `${process.pid}:${Date.now()}:${Math.random().toString(36).slice(2, 10)}`;
  fs.mkdirSync(scratch);
  fs.writeFileSync(path.join(scratch, "pid"), String(process.pid));
  fs.writeFileSync(path.join(scratch, "owner"), owner);
  let acquired = false;
  let waitMs = 25;
  try {
    for (;;) {
      try {
        touch(scratch);
        fs.renameSync(scratch, lock);
        acquired = true;
        break;
      } catch (error) {
        if (!isContentionError(error)) throw error;
      }
      const stale = isStale(lock, staleMs);
      if (stale === null || !stale) {
        await sleep(waitMs);
        waitMs = Math.min(250, waitMs * 2);
        continue;
      }
      await withBreakerLock(lock, () => {
        if (isStale(lock, staleMs)) removeUnchecked(lock);
      });
      waitMs = 25;
    }
  } finally {
    if (!acquired) fs.rmSync(scratch, { recursive: true, force: true });
  }
  const refreshMs = Math.min(60_000, Math.max(10, Math.floor(staleMs / 4)));
  const heartbeat = setInterval(() => {
    try {
      if (readOwner(lock) === owner) touch(lock);
    } catch { /* lock released or replaced */ }
  }, refreshMs);
  heartbeat.unref();
  try { return await body(); } finally {
    clearInterval(heartbeat);
    try {
      await withBreakerLock(lock, () => {
        if (readOwner(lock) === owner) removeUnchecked(lock);
      });
    } catch { /* parent dir removed */ }
  }
}
