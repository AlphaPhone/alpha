// spec/app/image/licences.md, "Story: Ship what Alpha is built from, with its licences"
import { execFileSync, spawn } from "node:child_process";
import { once } from "node:events";
import fs from "node:fs";
import path from "node:path";
import { defineCommand } from "../runner.ts";

type Commit = string & { readonly __brand: "Commit" };

interface ElizaLock {
  readonly remote: string;
  readonly branch: string;
  readonly commit: Commit;
}

interface ElizaPinReport {
  readonly branch: string;
  readonly from: Commit;
  readonly to: Commit;
  readonly moved: boolean;
  readonly written: readonly string[];
}

const isCommit = (value: string): value is Commit => /^[0-9a-f]{40}$/.test(value);

function parseLock(text: string): ElizaLock {
  const parsed: unknown = JSON.parse(text);
  if (typeof parsed !== "object" || parsed === null) throw new Error("eliza.lock.json is not an object");
  const { remote, branch, commit } = parsed as Record<string, unknown>;
  if (typeof remote !== "string" || typeof branch !== "string" || typeof commit !== "string" || !isCommit(commit)) {
    throw new Error("eliza.lock.json needs a remote, a branch and a 40-character commit");
  }
  return { remote, branch, commit };
}

function newestOf(lock: ElizaLock): Commit {
  const head = execFileSync("git", ["ls-remote", lock.remote, `refs/heads/${lock.branch}`], { encoding: "utf8" }).split(/\s/)[0] ?? "";
  if (!isCommit(head)) throw new Error(`${lock.remote} has no branch ${lock.branch}`);
  return head;
}

async function pnpm(rootDir: string, args: readonly string[]): Promise<string | undefined> {
  const child = spawn("pnpm", args, { cwd: rootDir, stdio: ["ignore", process.stderr, process.stderr] });
  const [code] = (await once(child, "close")) as [number | null];
  return code === 0 ? undefined : `pnpm ${args.join(" ")} exited ${String(code)}`;
}

const lockText = (lock: ElizaLock) => `${JSON.stringify({ remote: lock.remote, branch: lock.branch, commit: lock.commit }, null, 2)}\n`;

export const elizaPinCommand = defineCommand({
  name: "eliza-pin",
  summary: "Advance eliza.lock.json, build the pin with pnpm eliza and regenerate the third-party notices",
  usage: "pnpm cli eliza-pin [--commit SHA] [--json]",
  flags: {
    commit: { kind: "string", description: "The 40-character commit to pin (default: the newest commit of the pinned branch)" },
  },
  async run({ flags }, ctx) {
    const lockFile = path.join(ctx.rootDir, "eliza.lock.json");
    const before = parseLock(fs.readFileSync(lockFile, "utf8"));
    const wanted = flags.commit ?? newestOf(before);
    if (!isCommit(wanted)) return { ok: false, message: `--commit needs a full 40-character commit, not ${wanted}`, exitCode: 2 };
    const after: ElizaLock = { ...before, commit: wanted };
    fs.writeFileSync(lockFile, lockText(after));
    const built = await pnpm(ctx.rootDir, ["eliza"]);
    if (built !== undefined) {
      fs.writeFileSync(lockFile, lockText(before));
      return { ok: false, message: `eliza ${wanted.slice(0, 12)} does not build (${built}): the pin stays at ${before.commit.slice(0, 12)}` };
    }
    const failed = await pnpm(ctx.rootDir, ["--filter", "@repo/app", "licences"]) ?? await pnpm(ctx.rootDir, ["--filter", "@repo/app", "licences", "--check"]);
    if (failed !== undefined) return { ok: false, message: `the pin is ${wanted.slice(0, 12)}, but the third-party notices are not current: ${failed}` };
    const report: ElizaPinReport = {
      branch: before.branch,
      from: before.commit,
      to: wanted,
      moved: wanted !== before.commit,
      written: ["eliza.lock.json", "apps/app/public/licenses/third-party-notices.json", "apps/app/public/licenses/THIRD_PARTY_NOTICES.txt"],
    };
    return {
      ok: true,
      data: report,
      lines: [
        `eliza ${before.branch} ${before.commit.slice(0, 12)} → ${wanted.slice(0, 12)}; the third-party notices name it`,
        `commit together: ${report.written.join(", ")}`,
      ],
    };
  },
});
