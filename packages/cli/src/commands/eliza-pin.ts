// spec/app/image/licences.md, "Story: Ship what Alpha is built from, with its licences"
import { execFileSync, spawn } from "node:child_process";
import { randomBytes } from "node:crypto";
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

type Kept = "pinned by a worktree" | "linked by a clone" | "building" | "newest";

interface ElizaPruneReport {
  readonly store: string;
  readonly applied: boolean;
  readonly kept: readonly { readonly name: string; readonly why: Kept }[];
  readonly removed: readonly string[];
}

/** The checkouts any worktree of this repository links as `.eliza` or pins in its `eliza.lock.json`, by their directory's name. */
function pinnedByWorktrees(rootDir: string): ReadonlySet<string> {
  const trees = execFileSync("git", ["worktree", "list", "--porcelain"], { cwd: rootDir, encoding: "utf8" })
    .split("\n").flatMap((line) => line.startsWith("worktree ") ? [line.slice("worktree ".length)] : []);
  return new Set(trees.flatMap((tree) => {
    const [linked, lockFile] = [path.join(tree, ".eliza"), path.join(tree, "eliza.lock.json")];
    return [
      ...fs.existsSync(linked) ? [path.basename(fs.realpathSync(linked))] : [],
      ...fs.existsSync(lockFile) ? [parseLock(fs.readFileSync(lockFile, "utf8")).commit.slice(0, 12)] : [],
    ];
  }));
}

/** Whether a clone that `pnpm eliza` recorded in `checkout` (`.alpha/linked/`) still links it as its `.eliza`, wherever on the machine that clone is. */
function linkedByAClone(checkout: string): boolean {
  const clones = path.join(checkout, ".alpha/linked");
  if (!fs.existsSync(clones)) return false;
  return fs.readdirSync(clones).some((name) => {
    const link = path.join(fs.readFileSync(path.join(clones, name), "utf8").trim(), ".eliza");
    return fs.existsSync(link) && fs.realpathSync(link) === checkout;
  });
}

/** Whether `<checkout>.building` is held: its holder is alive, or it changed within the hour, as `pnpm eliza`'s own lock counts it. */
function building(checkout: string): boolean {
  const lock = `${checkout}.building`;
  const stat = fs.statSync(lock, { throwIfNoEntry: false });
  if (stat === undefined) return false;
  const owner = path.join(lock, "owner.json");
  const holder: unknown = fs.existsSync(owner) ? JSON.parse(fs.readFileSync(owner, "utf8")) : undefined;
  const pid = typeof holder === "object" && holder !== null && "pid" in holder && typeof holder.pid === "number" ? holder.pid : undefined;
  return pid === undefined ? Date.now() - stat.mtimeMs < 3_600_000 : alive(pid);
}

function alive(pid: number): boolean {
  try {
    process.kill(pid, 0);
    return true;
  } catch (cause) {
    return (cause as NodeJS.ErrnoException).code === "EPERM";
  }
}

/** The agent packs (`~/.cache/alpha/eliza-pack`) whose git borrows the objects of `checkout`: they go with it. */
function packsOn(store: string, checkout: string): readonly string[] {
  const packs = path.join(path.dirname(store), "eliza-pack");
  if (!fs.existsSync(packs)) return [];
  return fs.readdirSync(packs).map((name) => path.join(packs, name)).filter((pack) => {
    const alternates = path.join(pack, ".git/objects/info/alternates");
    return fs.existsSync(alternates) && fs.readFileSync(alternates, "utf8").split("\n").some((line) => fs.existsSync(line) && fs.realpathSync(line).startsWith(`${checkout}${path.sep}`));
  });
}

/**
 * The pinned checkouts `pnpm eliza` built beside this worktree's, each a few GB: every one a worktree pins, another clone
 * on the machine still links or one is still building stays, and so do the `keep` built last; the rest, and the agent packs that borrow their objects, go
 * when `apply` says so. Each is first renamed aside, so that no one finds it half removed.
 */
function prune(rootDir: string, keep: number, apply: boolean): ElizaPruneReport {
  const store = path.dirname(fs.realpathSync(path.join(rootDir, ".eliza")));
  const pinned = pinnedByWorktrees(rootDir);
  const built = (root: string) => fs.statSync(path.join(root, ".alpha/ready.json"), { throwIfNoEntry: false })?.mtimeMs ?? 0;
  const checkouts = fs.readdirSync(store, { withFileTypes: true })
    .filter((entry) => entry.isDirectory() && /^[0-9a-f]{12}$/.test(entry.name))
    .map((entry) => ({ name: entry.name, root: path.join(store, entry.name) }))
    .sort((a, b) => built(b.root) - built(a.root));
  const newest = new Set(checkouts.filter(({ root }) => built(root) > 0).slice(0, keep).map(({ name }) => name));
  const why = ({ name, root }: { name: string; root: string }): Kept | undefined =>
    pinned.has(name) ? "pinned by a worktree" : linkedByAClone(root) ? "linked by a clone" : building(root) ? "building" : newest.has(name) ? "newest" : undefined;
  const kept = checkouts.flatMap((checkout) => {
    const reason = why(checkout);
    return reason === undefined ? [] : [{ name: checkout.name, why: reason }];
  });
  const removed = [...new Set(checkouts.filter((checkout) => why(checkout) === undefined).flatMap(({ root }) => [...packsOn(store, root), root]))];
  if (apply) {
    for (const root of removed) {
      const aside = `${root}.pruning-${randomBytes(4).toString("hex")}`;
      fs.renameSync(root, aside);
      fs.rmSync(aside, { recursive: true, force: true });
    }
  }
  return { store, applied: apply, kept, removed };
}

const lockText = (lock: ElizaLock) => `${JSON.stringify({ remote: lock.remote, branch: lock.branch, commit: lock.commit }, null, 2)}\n`;

export const elizaPinCommand = defineCommand({
  name: "eliza-pin",
  summary: "Advance eliza.lock.json, build the pin with pnpm eliza and regenerate the third-party notices",
  usage: "pnpm cli eliza-pin [--commit SHA] [--json]\n       pnpm cli eliza-pin --prune [--keep N] [--apply] [--json]",
  flags: {
    commit: { kind: "string", description: "The 40-character commit to pin (default: the newest commit of the pinned branch)" },
    prune: { kind: "boolean", description: "Instead of moving the pin, list the built checkouts of other pins that no worktree needs" },
    keep: { kind: "string", description: "With --prune: how many checkouts built last to keep besides the pinned ones (default 2)" },
    apply: { kind: "boolean", description: "With --prune: remove what it lists (default: only list it)" },
  },
  async run({ flags }, ctx) {
    if (flags.prune) {
      const keep = Number(flags.keep ?? "2");
      if (!Number.isInteger(keep) || keep < 0) return { ok: false, message: `--keep needs a whole number, not ${flags.keep ?? ""}`, exitCode: 2 };
      const report = prune(ctx.rootDir, keep, flags.apply);
      return {
        ok: true,
        data: report,
        lines: [
          ...report.kept.map(({ name, why }) => `keep    ${name} (${why})`),
          ...report.removed.map((root) => `${report.applied ? "removed" : "remove "} ${root}`),
          report.applied || report.removed.length === 0 ? `${report.store}: ${report.kept.length} kept` : "nothing removed yet: --apply removes the list above",
        ],
      };
    }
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
    const failed = await pnpm(ctx.rootDir, ["--filter", "@repo/app", "licences"]);
    if (failed !== undefined) return { ok: false, message: `the pin is ${wanted.slice(0, 12)}, but the third-party notices were not regenerated: ${failed}` };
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
