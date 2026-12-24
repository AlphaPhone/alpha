import { execFileSync, spawn, spawnSync } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { once } from "node:events";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { Effect } from "effect";

interface Lock {
  readonly remote: string;
  readonly branch: string;
  readonly commit: string;
}

/** The eliza checkout Alpha's services run from: built once per pinned commit, outside every worktree. */
export interface Checkout {
  readonly commit: string;
  readonly root: string;
  /** `agent.mjs` and its PGlite files, as the device carries them. */
  readonly bundle: string;
  /** `packages/cloud-worker`, with the cloud's own command built to `dist/src/main.js`. */
  readonly cloud: string;
}

/** The repository root: the nearest directory above this file that holds `eliza.lock.json`, from `src/` and from `dist/src/` alike. */
export const repository =(function rootOf(directory: string): string {
  return fs.existsSync(path.join(directory, "eliza.lock.json")) || path.dirname(directory) === directory ? directory : rootOf(path.dirname(directory));
})(import.meta.dirname);

const lock = JSON.parse(fs.readFileSync(path.join(repository, "eliza.lock.json"), "utf8")) as Lock;

/** Resolve a cache directory from `overrideEnv` when non-blank, else `$XDG_CACHE_HOME/alpha/<segments>` (falling back to `~/.cache/alpha/<segments>` when `XDG_CACHE_HOME` is unset, blank, or relative). @throws {never} */
export function alphaCacheDir(overrideEnv: string, ...segments: readonly string[]): string {
  const override = process.env[overrideEnv]?.trim();
  if (override !== undefined && override.length > 0) return override;
  const xdg = process.env.XDG_CACHE_HOME?.trim();
  const base = xdg !== undefined && xdg.length > 0 && path.isAbsolute(xdg) ? xdg : path.join(os.homedir(), ".cache");
  return path.join(base, "alpha", ...segments);
}

/** @throws {never} */
export function checkout(): Checkout {
  const root = alphaCacheDir("ALPHA_ELIZA_DIR", "eliza-vibestack", lock.commit.slice(0, 12));
  return { commit: lock.commit, root, bundle: path.join(root, ".alpha/agent"), cloud: path.join(root, "packages/cloud-worker") };
}

const stamp = (at: Checkout) => path.join(at.root, ".alpha/ready.json");

const preparedPackages = [
  { name: "@elizaos/plugin-calendar-client", entry: "packages/plugin-calendar-client/dist/src/index.js" },
  { name: "@elizaos/plugin-calendar", entry: "packages/plugin-calendar/dist/src/index.js" },
  { name: "@elizaos/plugin-drive-client", entry: "packages/plugin-drive-client/dist/src/index.js" },
  { name: "@elizaos/plugin-drive", entry: "packages/plugin-drive/dist/src/index.js" },
  { name: "@elizaos/plugin-files-client", entry: "packages/plugin-files-client/dist/src/index.js" },
  { name: "@elizaos/plugin-inbox-client", entry: "packages/plugin-inbox-client/dist/src/index.js" },
  { name: "@elizaos/plugin-maps-client", entry: "packages/plugin-maps-client/dist/src/index.js" },
  { name: "@elizaos/plugin-notes-client", entry: "packages/plugin-notes-client/dist/src/index.js" },
  { name: "@elizaos/plugin-notes", entry: "packages/plugin-notes/dist/src/agent.js" },
  { name: "@elizaos/plugin-signal", entry: "packages/plugin-signal/dist/src/index.js" },
  { name: "@elizaos/plugin-signal-client", entry: "packages/plugin-signal-client/dist/src/index.js" },
  { name: "@elizaos/plugin-slack-client", entry: "packages/plugin-slack-client/dist/src/index.js" },
  { name: "@elizaos/plugin-telegram-client", entry: "packages/plugin-telegram-client/dist/src/index.js" },
  { name: "@elizaos/plugin-wallet-client", entry: "packages/plugin-wallet-client/dist/src/index.js" },
  { name: "@elizaos/plugin-web-search", entry: "packages/plugin-web-search/dist/src/index.js" },
  { name: "@elizaos/plugin-workflow-client", entry: "packages/plugin-workflow-client/dist/src/index.js" },
  { name: "@elizaos/plugin-workflow-worker", entry: "packages/plugin-workflow-worker/dist/src/index.js" },
];

interface ReadyStamp {
  readonly commit?: string;
  readonly clients?: readonly string[];
}

function readStamp(at: Checkout): ReadyStamp {
  const file = stamp(at);
  if (!fs.existsSync(file)) return {};
  try {
    const parsed: unknown = JSON.parse(fs.readFileSync(file, "utf8"));
    return typeof parsed === "object" && parsed !== null && !Array.isArray(parsed) ? parsed : {};
  } catch {
    return {};
  }
}

function missingPackages(at: Checkout, before: ReadyStamp) {
  return preparedPackages.filter(({ name, entry }) =>
    before.commit !== at.commit || before.clients?.includes(name) !== true || !fs.existsSync(path.join(at.root, entry)));
}

/** Read the current git HEAD commit hash of a checkout directory, if present. */
export function headCommit(root: string): string | undefined {
  if (!fs.existsSync(path.join(root, ".git"))) return undefined;
  try {
    return execFileSync("git", ["rev-parse", "HEAD"], { cwd: root, encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] }).trim();
  } catch {
    return undefined;
  }
}

/** Check whether a git checkout already contains the given commit object. */
export function hasCommit(root: string, commit: string): boolean {
  try {
    execFileSync("git", ["cat-file", "-e", `${commit}^{commit}`], {
      cwd: root,
      stdio: "ignore",
      env: { ...process.env, GIT_NO_LAZY_FETCH: "1" },
    });
    return true;
  } catch {
    return false;
  }
}

const versionOf = (file: string, name: string) => (JSON.parse(fs.readFileSync(file, "utf8")) as { dependencies?: Record<string, string> }).dependencies?.[name];

/**
 * `.eliza` at the repository root names the checkout, so that `link:` dependencies and tools find the pinned packages.
 * The page runs eliza's client on its own copy of Effect, so the two must be one version: a pin that moves eliza's
 * Effect is refused here, and not found out in a browser. Every clone that links a checkout is written down in it
 * (`.alpha/linked/`), since the checkouts are shared by every clone on the machine and `eliza-pin --prune` keeps one
 * while any of them still links it.
 */
function linked(at: Checkout) {
  const [theirs, ours] = [versionOf(path.join(at.root, "packages/agent/package.json"), "effect"), versionOf(path.join(repository, "package.json"), "effect")];
  if (theirs !== ours) throw new Error(`eliza ${at.commit.slice(0, 12)} is on effect ${theirs} and Alpha on ${ours}: move both together`);
  const clones = path.join(at.root, ".alpha/linked");
  fs.mkdirSync(clones, { recursive: true });
  fs.writeFileSync(path.join(clones, createHash("sha256").update(repository).digest("hex").slice(0, 16)), repository);
  const link = path.join(repository, ".eliza");
  try {
    if (fs.existsSync(link) && fs.realpathSync(link) === fs.realpathSync(at.root)) return;
  } catch {
    void 0;
  }
  const staged = `${link}.${process.pid}.${randomBytes(4).toString("hex")}.tmp`;
  try {
    fs.symlinkSync(at.root, staged, "dir");
    const existing = fs.lstatSync(link, { throwIfNoEntry: false });
    if (existing !== undefined && !existing.isSymbolicLink()) fs.rmSync(link, { recursive: true, force: true });
    fs.renameSync(staged, link);
  } catch (cause) {
    fs.rmSync(staged, { force: true });
    throw cause;
  }
}

/** The pinned commit's objects are present and no tracked file differs from it: a checkout trimmed or edited after its build is not one to use. */
function intact(at: Pick<Checkout, "commit" | "root">): boolean {
  if (!hasCommit(at.root, at.commit)) return false;
  try {
    execFileSync("git", ["diff", "--quiet", "--exit-code", at.commit, "--"], { cwd: at.root, stdio: "ignore" });
    return true;
  } catch {
    return false;
  }
}

export function ready(at: Checkout = checkout()): boolean {
  const before = readStamp(at);
  return baseReady(at, before) && missingPackages(at, before).length === 0;
}

function baseReady(at: Checkout, before: ReadyStamp): boolean {
  return before.commit === at.commit
    && headCommit(at.root) === at.commit
    && intact(at)
    && fs.existsSync(path.join(at.bundle, "agent.mjs"))
    && fs.existsSync(path.join(at.cloud, "dist/src/main.js"));
}

/** The checkout, or the command that makes it. */
export function prepared(): Checkout {
  const at = checkout();
  if (!ready(at)) throw new Error(`eliza ${at.commit.slice(0, 12)} is not built at ${at.root}: run \`pnpm eliza\` once (a few minutes; worktrees share the build)`);
  linked(at);
  return at;
}

export async function runWithEnv(cwd: string, env: NodeJS.ProcessEnv, command: string, ...args: string[]) {
  const started = Date.now();
  process.stdout.write(`$ ${command} ${args.join(" ")}\n`);
  const child = spawn(command, args, { cwd, stdio: "inherit", env: { ...process.env, ...env, CI: "1" } });
  await once(child, "close");
  if (child.exitCode !== 0) throw new Error(`${command} ${args.join(" ")} failed (${child.signalCode ?? child.exitCode})`);
  process.stdout.write(`  ${Math.round((Date.now() - started) / 1000)} s\n`);
}

export async function run(cwd: string, command: string, ...args: string[]) {
  await runWithEnv(cwd, {}, command, ...args);
}

function pidAlive(pid: number): boolean {
  if (!Number.isInteger(pid) || pid <= 0) return false;
  try {
    process.kill(pid, 0);
    return true;
  } catch (cause) {
    return (cause as NodeJS.ErrnoException).code === "EPERM";
  }
}

/** Only one worktree builds the checkout all of them share: the others wait for it, and then find it ready. */
export async function alone<A>(at: Pick<Checkout, "commit" | "root">, work: () => A | Promise<A>): Promise<A> {
  const lock = `${at.root}.building`;
  const ownerFile = path.join(lock, "owner.json");
  const token = randomBytes(12).toString("hex");
  fs.mkdirSync(path.dirname(at.root), { recursive: true });
  for (let waited = 0; ; waited += 1) {
    try {
      fs.mkdirSync(lock);
      fs.writeFileSync(ownerFile, JSON.stringify({ pid: process.pid, token }), { mode: 0o600 });
      break;
    } catch {
      void 0;
    }
    const stat = fs.statSync(lock, { throwIfNoEntry: false });
    let stale = stat !== undefined && Date.now() - stat.mtimeMs > 3_600_000;
    if (stat !== undefined && Date.now() - stat.mtimeMs > 5_000 && fs.existsSync(ownerFile)) {
      try {
        const holder = JSON.parse(fs.readFileSync(ownerFile, "utf8")) as { readonly pid?: number };
        if (typeof holder.pid === "number") stale = !pidAlive(holder.pid);
      } catch {
        void 0;
      }
    }
    if (stale) {
      const evicted = `${lock}.evicted-${randomBytes(4).toString("hex")}`;
      try {
        fs.renameSync(lock, evicted);
        fs.rmSync(evicted, { recursive: true, force: true });
      } catch {
        void 0;
      }
    }
    if (waited % 12 === 0) process.stdout.write(`another worktree is building eliza ${at.commit.slice(0, 12)}: waiting\n`);
    await Effect.runPromise(Effect.sleep(5_000));
  }
  try {
    return await work();
  } finally {
    try {
      const current = JSON.parse(fs.readFileSync(ownerFile, "utf8")) as { readonly token?: string };
      if (current.token === token) fs.rmSync(lock, { recursive: true, force: true });
    } catch {
      fs.rmSync(lock, { recursive: true, force: true });
    }
  }
}

/** Clone eliza at the pinned commit, install it, and build its packages and the agent bundle. Each step is skipped once it is done. */
export async function prepare() {
  const at = checkout();
  if (!ready(at)) await alone(at, () => build(at));
  linked(at);
  process.stdout.write(`eliza ${at.commit.slice(0, 12)} is ready at ${at.root}\n`);
}

async function build(at: Checkout) {
  const before = readStamp(at);
  const rebuildBase = !baseReady(at, before);
  const packages = rebuildBase ? preparedPackages : missingPackages(at, before);
  if (rebuildBase) await buildBase(at);
  else if (packages.length === 0) return;
  if (packages.length > 0) {
    await run(at.root, "pnpm", "-r", ...packages.flatMap(({ name }) => ["--filter", name]), "run", "build");
  }
  fs.writeFileSync(stamp(at), JSON.stringify({ commit: at.commit, clients: preparedPackages.map(({ name }) => name) }));
}

/** The checkout of another pin built last beside `at`: its pinned source can be used without contacting the remote. */
function lastBuilt(at: Pick<Checkout, "root">): string | undefined {
  const parent = path.dirname(at.root);
  const built = (root: string) => fs.statSync(path.join(root, ".alpha/ready.json"), { throwIfNoEntry: false })?.mtimeMs ?? 0;
  return fs.readdirSync(parent, { withFileTypes: true })
    .filter((entry) => entry.isDirectory() && /^[0-9a-f]{12}$/.test(entry.name))
    .map((entry) => path.join(parent, entry.name))
    .filter((root) => root !== at.root && fs.existsSync(path.join(root, ".git")) && built(root) > 0)
    .sort((a, b) => built(b) - built(a))[0];
}

type LockedBranch = Pick<Lock, "remote" | "branch">;
type SourcePin = Pick<Checkout, "root" | "commit">;

const branchScope = ({ remote, branch }: LockedBranch) =>
  `refs/alpha/upstream/${createHash("sha256").update(remote).digest("hex")}/${branch}`;

function gitRead(root: string, ...args: string[]): string | undefined {
  const answer = spawnSync("git", args, { cwd: root, encoding: "utf8", stdio: ["ignore", "pipe", "ignore"] });
  return answer.status === 0 ? answer.stdout.trim() : undefined;
}

function reachedTip({ root, commit }: SourcePin, upstream: LockedBranch): string | undefined {
  const scope = branchScope(upstream);
  const refs = [`${scope}/tip`];
  if (gitRead(root, "config", "--get", "remote.origin.url") === upstream.remote) refs.push(`refs/remotes/origin/${upstream.branch}`);
  for (const ref of refs) {
    const tip = gitRead(root, "rev-parse", "--verify", ref);
    if (tip && gitRead(root, "merge-base", "--is-ancestor", commit, tip) !== undefined) return tip;
  }
  if (headCommit(root) !== commit) return undefined;
  const receipt = `${scope}/pins/${commit}/`;
  const ref = gitRead(root, "for-each-ref", "--count=1", "--points-at", commit, "--format=%(refname)", receipt);
  const tip = ref?.slice(receipt.length);
  return ref?.startsWith(receipt) && tip && /^[0-9a-f]{40}$/.test(tip) ? tip : undefined;
}

/** Record only the exact pin that an owned cache has already verified against a real upstream tip. */
function carryBranch(at: SourcePin, seed: string, upstream: LockedBranch): boolean {
  const tip = reachedTip({ root: seed, commit: at.commit }, upstream);
  if (!tip || headCommit(at.root) !== at.commit) return false;
  return gitRead(at.root, "update-ref", `${branchScope(upstream)}/pins/${at.commit}/${tip}`, at.commit) !== undefined;
}

/** Use retained upstream history offline, or refresh the lock's own branch when a cached checkout lacks it. */
export function pinBranchMembership(at: SourcePin, upstream: LockedBranch = lock): "reached" | "absent" | "unavailable" {
  if (headCommit(at.root) !== at.commit) return "unavailable";
  if (reachedTip(at, upstream)) return "reached";
  const seed = lastBuilt(at);
  if (seed && carryBranch(at, seed, upstream)) return "reached";
  const shallow = gitRead(at.root, "rev-parse", "--is-shallow-repository") === "true";
  const fetched = gitRead(at.root, "fetch", "--no-tags", "--no-write-fetch-head", "--filter=tree:0",
    ...(shallow ? ["--unshallow"] : []), upstream.remote, `+refs/heads/${upstream.branch}:${branchScope(upstream)}/tip`);
  if (reachedTip(at, upstream)) return "reached";
  return fetched === undefined ? "unavailable" : "absent";
}

/** Materialize the exact SDK pin, including blobs omitted by an earlier partial clone. */
export async function checkoutSource(at: SourcePin, source = process.env.ALPHA_ELIZA_SOURCE ?? lock.remote, upstream: LockedBranch = lock) {
  const fetchExact = (from: string) => run(at.root, "git", "fetch", "-q", "--refetch", "--no-filter", "--no-tags", "--depth=1", from, at.commit);
  const fetchPin = async () => {
    try {
      await fetchExact(source);
    } catch {
      await run(at.root, "git", "fetch", "-q", "--refetch", "--no-tags", source, upstream.branch);
    }
  };
  let managedSeed: string | undefined;
  if (!fs.existsSync(path.join(at.root, ".git"))) {
    const parent = path.dirname(at.root);
    fs.mkdirSync(parent, { recursive: true });
    const local = fs.existsSync(source);
    const seed = source === upstream.remote ? lastBuilt(at) : undefined;
    if (local || (seed !== undefined && hasCommit(seed, at.commit))) {
      await run(parent, "git", "init", "-q", at.root);
      await run(at.root, "git", "remote", "add", "origin", local ? path.resolve(source) : source);
      if (!local && seed !== undefined) {
        try {
          await fetchExact(seed);
        } catch {
          await fetchPin();
        }
        managedSeed = seed;
      }
    } else {
      await run(parent, "git", "clone", "-q", "--no-checkout", "--filter=blob:none", "--branch", upstream.branch, source, at.root);
    }
  }
  const detach = async () => {
    await run(at.root, "git", "checkout", "-q", "--force", "--detach", at.commit);
    await run(at.root, "git", "diff", "--quiet", "--exit-code", at.commit, "--");
  };
  if (!hasCommit(at.root, at.commit)) await fetchPin();
  try {
    await detach();
  } catch {
    await fetchPin();
    await detach();
  }
  if (managedSeed) carryBranch(at, managedSeed, upstream);
}

/** Isolates tool timestamps from other installs and requires generation after the pin’s best-effort install hook. */
export async function installPinned(root: string, target: "shared" | "pack" | "seeded-pack") {
  const args = ["install", "--frozen-lockfile", "--package-import-method=copy"];
  if (target === "shared") {
    await run(root, "pnpm", ...args, "--prefer-offline");
  } else {
    const env = target === "seeded-pack" ? { VIBESTACK_SKIP_PREPARE: "1" } : {};
    try {
      await runWithEnv(root, env, "pnpm", ...args, "--offline");
    } catch {
      await runWithEnv(root, env, "pnpm", ...args, "--prefer-offline");
    }
  }
  if (target !== "seeded-pack") await run(root, "pnpm", "gen");
}

async function buildBase(at: Checkout) {
  fs.rmSync(stamp(at), { force: true });
  await checkoutSource(at);
  await installPinned(at.root, "shared");
  const basePackages = ["core", "core-node", "cloud", "agent", "os-bridges", "os", "agent-host", "cloud-worker"];
  await run(at.root, "pnpm", "-r", ...basePackages.flatMap((name) => ["--filter", `@elizaos/${name}`]), "run", "build");
  fs.rmSync(at.bundle, { recursive: true, force: true });
  const started = Date.now();
  const { buildAgentBundle } = await import(pathToFileURL(path.join(at.root, "packages/agent-host/dist/src/bundle/build.js")).href) as {
    buildAgentBundle: (options: { plugins: string[]; outDir: string; sourceCommit: string; sourceRoot: string }) => Promise<unknown>;
  };
  await buildAgentBundle({ plugins: [], outDir: at.bundle, sourceCommit: at.commit, sourceRoot: at.root });
  process.stdout.write(`agent bundle: ${Math.round((Date.now() - started) / 1000)} s\n`);
}

/** After `pnpm install`: link the checkout where it is built, and say the one command where it is not. Installing never builds it. */
export function link() {
  const at = checkout();
  if (ready(at)) return linked(at);
  process.stdout.write(`eliza ${at.commit.slice(0, 12)} is not built yet: run \`pnpm eliza\` once (a few minutes) before typecheck, test, build or dev\n`);
}

/** Before a command that needs the checkout: say the one command that makes it, and stop, where it is not built. */
export function required() {
  try { prepared(); } catch (cause) {
    process.stderr.write(`${cause instanceof Error ? cause.message : String(cause)}\n`);
    process.exitCode = 1;
  }
}
