import { createHash, randomBytes } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { Effect, Schema } from "effect";
import { alone, alphaCacheDir, checkout, checkoutSource, headCommit, repository, run, runWithEnv } from "./checkout.ts";

/**
 * A private clone of the pinned eliza that the agent pack is built from, as Alpha's old phone build prepared its own
 * copy of the pinned source: the shared checkout every worktree links as `.eliza` is never written, and the plugins the
 * pack carries are built here, with an entry package inside the clone that names them.
 */
export interface Pack {
  readonly commit: string;
  readonly root: string;
  /** Each workspace package of the clone by its name, with its directory. */
  readonly packages: ReadonlyMap<string, string>;
}

/** The name of the one package the pack's entry is, inside the clone. */
export const packEntryName = "@repo/agent-pack-entry";

const always = ["@elizaos/core", "@elizaos/core-node", "@elizaos/cloud", "@elizaos/agent", "@elizaos/os-bridges", "@elizaos/os", "@elizaos/agent-host"];
const workflowPlugin = "@elizaos/plugin-workflow";
const workerBuilder = "@elizaos/plugin-workflow-worker";
export const workerBuilderEntry = "packages/plugin-workflow-worker/dist/src/index.js";
const sha256Of = (bytes: string | Buffer) => createHash("sha256").update(bytes).digest("hex");
const worktreeKey = sha256Of(repository).slice(0, 12);

/** Where the pack's clone for `commit` lives, shared across worktrees like `.eliza`, outside `node_modules` and outside the repo. @throws {never} */
export function packRoot(commit = checkout().commit): string {
  return alphaCacheDir("ALPHA_ELIZA_PACK_DIR", "eliza-pack", commit.slice(0, 12));
}

const stampOf = (root: string) => path.join(root, ".alpha/pack.json");

interface Stamp {
  readonly commit?: string;
  readonly plugins?: readonly string[];
}

function stamped(root: string): Stamp {
  try {
    return JSON.parse(fs.readFileSync(stampOf(root), "utf8")) as Stamp;
  } catch {
    return {};
  }
}

/** The clone holds `commit` with every one of `plugins` built. @throws {never} */
export function packReady(plugins: readonly string[], commit = checkout().commit): boolean {
  const root = packRoot(commit);
  const stamp = stamped(root);
  return stamp.commit === commit
    && plugins.every((name) => stamp.plugins?.includes(name) === true)
    && (!plugins.includes(workflowPlugin) || fs.existsSync(path.join(root, workerBuilderEntry)))
    && headCommit(root) === commit;
}

function workspace(root: string): Map<string, string> {
  const found = new Map<string, string>();
  const packages = path.join(root, "packages");
  for (const directory of fs.readdirSync(packages)) {
    const manifest = path.join(packages, directory, "package.json");
    if (!fs.existsSync(manifest)) continue;
    const name = (JSON.parse(fs.readFileSync(manifest, "utf8")) as { name?: string }).name;
    if (name !== undefined) found.set(name, path.join(packages, directory));
  }
  return found;
}

async function install(root: string, skipPrepare = false) {
  const args = ["install", "--frozen-lockfile", "--package-import-method=copy"];
  const env = skipPrepare ? { VIBESTACK_SKIP_PREPARE: "1" } : {};
  try {
    await runWithEnv(root, env, "pnpm", ...args, "--offline");
  } catch {
    await runWithEnv(root, env, "pnpm", ...args, "--prefer-offline");
  }
}

function copyTreeIfPresent(from: string, to: string): boolean {
  if (!fs.existsSync(from)) return false;
  fs.rmSync(to, { recursive: true, force: true });
  fs.mkdirSync(path.dirname(to), { recursive: true });
  fs.cpSync(from, to, { recursive: true, force: true });
  return true;
}

export function seedPreparedArtifacts(shared: string, root: string, commit: string): boolean {
  if (path.resolve(shared) === path.resolve(root)) return false;
  const readyFile = path.join(shared, ".alpha/ready.json");
  if (!fs.existsSync(readyFile) || !fs.existsSync(path.join(shared, "dist/spec.js")) || !fs.existsSync(path.join(shared, "gen"))) {
    return false;
  }
  let readyCommit: string | undefined;
  try {
    readyCommit = (JSON.parse(fs.readFileSync(readyFile, "utf8")) as { commit?: string }).commit;
  } catch {
    return false;
  }
  if (readyCommit !== commit || headCommit(shared) !== commit) return false;
  copyTreeIfPresent(path.join(shared, "dist"), path.join(root, "dist"));
  copyTreeIfPresent(path.join(shared, "gen"), path.join(root, "gen"));
  copyTreeIfPresent(path.join(shared, "vibestack/studio/gen"), path.join(root, "vibestack/studio/gen"));
  copyTreeIfPresent(path.join(shared, "vibestack/studio/dist"), path.join(root, "vibestack/studio/dist"));
  copyTreeIfPresent(path.join(shared, "packages/design-system/generated"), path.join(root, "packages/design-system/generated"));
  for (const scope of ["packages", "apps"]) {
    const scopeDir = path.join(shared, scope);
    if (!fs.existsSync(scopeDir)) continue;
    for (const entry of fs.readdirSync(scopeDir, { withFileTypes: true })) {
      if (!entry.isDirectory()) continue;
      copyTreeIfPresent(path.join(scopeDir, entry.name, "gen"), path.join(root, scope, entry.name, "gen"));
    }
  }
  return true;
}

function seedSpecCache(shared: string, root: string) {
  const from = path.join(shared, ".spec-cache");
  if (!fs.existsSync(from)) return;
  const to = path.join(root, ".spec-cache");
  fs.mkdirSync(to, { recursive: true });
  for (const name of fs.readdirSync(from)) {
    if (!name.startsWith("action-")) continue;
    const dest = path.join(to, name);
    if (!fs.existsSync(dest)) fs.copyFileSync(path.join(from, name), dest);
  }
}

async function prepare(root: string, commit: string, plugins: readonly string[]) {
  if (packReady(plugins, commit)) return;
  const shared = checkout().root;
  const source = process.env.ALPHA_ELIZA_SOURCE ?? (fs.existsSync(path.join(shared, ".git")) ? shared : undefined);
  await checkoutSource({ root, commit }, source);
  const before = stamped(root);
  if (before.commit !== commit) {
    const seeded = seedPreparedArtifacts(shared, root, commit);
    if (!seeded) seedSpecCache(shared, root);
    await install(root, seeded);
  }
  const names = workspace(root);
  const unknown = plugins.filter((name) => !names.has(name));
  if (unknown.length > 0) throw new Error(`eliza ${commit.slice(0, 12)} has no package ${unknown.join(", ")}`);
  const built = [...always, ...plugins, ...(plugins.includes(workflowPlugin) ? [workerBuilder] : [])];
  await run(root, "pnpm", "-r", "--workspace-concurrency=2", ...built.flatMap((name) => ["--filter", `${name}...`]), "run", "build");
  fs.mkdirSync(path.dirname(stampOf(root)), { recursive: true });
  fs.writeFileSync(stampOf(root), JSON.stringify({ commit, plugins: [...new Set([...(before.commit === commit ? before.plugins ?? [] : []), ...plugins])].sort() }));
}

/** The pack's clone at the pinned commit with `plugins` built in it, made once per worktree and commit, and only by one process at a time. */
export async function packCheckout(plugins: readonly string[]): Promise<Pack> {
  const { commit } = checkout();
  const root = packRoot(commit);
  if (!packReady(plugins, commit)) await alone({ commit, root }, () => prepare(root, commit, plugins));
  return { commit, root, packages: workspace(root) };
}

/** A compiled Alpha product plugin staged inside the pack entry's `node_modules`. */
export interface ProductPackage {
  readonly name: string;
  readonly dir: string;
}

function copyProductJs(fromDir: string, toDir: string): void {
  fs.mkdirSync(toDir, { recursive: true });
  for (const entry of fs.readdirSync(fromDir, { withFileTypes: true })) {
    const src = path.join(fromDir, entry.name);
    const dest = path.join(toDir, entry.name);
    if (entry.isDirectory()) {
      copyProductJs(src, dest);
    } else if (entry.isFile() && entry.name.endsWith(".js")) {
      fs.copyFileSync(src, dest);
    }
  }
}

const entryManifest = () => `${JSON.stringify({ name: packEntryName, version: "0.0.0", private: true, type: "module" }, null, 2)}\n`;
const productManifest = (name: string) => `${JSON.stringify({ name, version: "0.1.0", private: true, type: "module", main: "./index.js" }, null, 2)}\n`;

/** True when `name` and `digest` match the exact `package.json` `stagePackEntry` writes for Alpha's own entry or product plugin. */
export function isAlphaPackManifest(name: string, digest: string, productPlugin?: string): boolean {
  const expected = name === packEntryName
    ? entryManifest()
    : productPlugin !== undefined && name === productPlugin
      ? productManifest(productPlugin)
      : undefined;
  return expected !== undefined && sha256Of(expected) === digest;
}

/**
 * Write the pack's entry package inside the clone: its `package.json`, `entry.js` with `source`, and each `@elizaos`
 * package of the clone linked in its `node_modules`, so the entry's imports resolve to the clone's own packages.
 * When `product` is given, its compiled JS files are staged as a local package inside `node_modules`.
 * The whole package replaces the last one at once. Returns the entry file.
 */
export function stagePackEntry(pack: Pack, source: string, product?: ProductPackage): string {
  const parent = path.join(pack.root, ".alpha");
  fs.mkdirSync(parent, { recursive: true });
  const target = path.join(parent, `pack-entry-${worktreeKey}`);
  const staging = fs.mkdtempSync(path.join(parent, ".pack-entry-"));
  const backup = `${target}.prev-${randomBytes(4).toString("hex")}`;
  let movedBackup = false;
  try {
    fs.writeFileSync(path.join(staging, "package.json"), entryManifest());
    fs.writeFileSync(path.join(staging, "entry.js"), source);
    const scope = path.join(staging, "node_modules/@elizaos");
    fs.mkdirSync(scope, { recursive: true });
    for (const [name, directory] of pack.packages) {
      if (name.startsWith("@elizaos/")) fs.symlinkSync(path.relative(scope, directory), path.join(scope, name.slice("@elizaos/".length)), "dir");
    }
    if (product !== undefined) {
      const productTarget = path.join(staging, "node_modules", product.name);
      copyProductJs(product.dir, productTarget);
      fs.writeFileSync(
        path.join(productTarget, "package.json"),
        productManifest(product.name),
      );
      const generated = path.join(product.dir, "..", "..", "gen");
      if (fs.existsSync(generated)) {
        fs.mkdirSync(path.join(staging, "gen"), { recursive: true });
        for (const entry of fs.readdirSync(generated)) {
          if (entry.endsWith(".js")) fs.copyFileSync(path.join(generated, entry), path.join(staging, "gen", entry));
        }
      }
    }
    if (fs.existsSync(target)) {
      fs.renameSync(target, backup);
      movedBackup = true;
    }
    fs.renameSync(staging, target);
    if (movedBackup) fs.rmSync(backup, { recursive: true, force: true });
  } catch (cause) {
    if (movedBackup && !fs.existsSync(target) && fs.existsSync(backup)) {
      try { fs.renameSync(backup, target); } catch { void 0; }
    }
    fs.rmSync(staging, { recursive: true, force: true });
    throw cause;
  }
  return path.join(target, "entry.js");
}

/** The pack `pnpm --filter @repo/agent build` wrote: its bundle, and the policy its launch carries. */
export const packDist = path.join(repository, "apps/agent/dist");

/** The same pinned source and lock are checked before and after building the worker artifact. */
export function workerSourceIdentity({ root, commit }: { readonly root: string; readonly commit: string }) {
  if (headCommit(root) !== commit) throw new Error("the workflow worker source changed from the pinned commit");
  return {
    sourceStampSha256: sha256Of(commit),
    lockSha256: sha256Of(fs.readFileSync(path.join(root, "pnpm-lock.yaml"))),
  };
}

const decodeWorker = Schema.decodeUnknownSync(Schema.fromJsonString(Schema.Struct({
  executable: Schema.Trimmed.check(Schema.isMinLength(1)),
  sha256: Schema.String.check(Schema.isPattern(/^[a-f0-9]{64}$/)),
})));

function workflowWorkerIn(runtimeDir: string) {
  const { executable, sha256 } = decodeWorker(fs.readFileSync(path.join(runtimeDir, "workflow-worker.json"), "utf8"));
  const executablePath = fs.realpathSync(path.resolve(runtimeDir, executable));
  const relative = path.relative(fs.realpathSync(runtimeDir), executablePath);
  if (path.isAbsolute(executable) || relative === "" || relative === ".." || relative.startsWith(`..${path.sep}`) || path.isAbsolute(relative)) {
    throw new Error("the workflow worker executable is outside its directory");
  }
  const actualSha256 = sha256Of(fs.readFileSync(executablePath));
  if (actualSha256 !== sha256) throw new Error(`workflow worker digest mismatch: expected ${sha256}, got ${actualSha256}`);
  return { runtimeDir, executable, sha256: actualSha256 };
}

/** Restoring the manifest selects one complete worker generation, even when the cache overlays an older pack. */
export function workflowWorkers(dist: string, sourceCommit: string) {
  const source = path.join(dist, "workers", sha256Of(sourceCommit));
  const manifest = path.join(source, "manifest.json");
  const directory = (bytes: Buffer) => path.join(source, sha256Of(bytes));
  return {
    async publish(build: (output: string) => Promise<unknown>, verifyExisting: (output: string) => Promise<unknown>) {
      const staging = fs.mkdtempSync(path.join(dist, ".worker-"));
      try {
        const output = path.join(staging, "worker");
        await build(output);
        const bytes = fs.readFileSync(path.join(output, "manifest.json"));
        const target = directory(bytes);
        fs.mkdirSync(path.dirname(target), { recursive: true });
        try {
          fs.renameSync(output, target);
        } catch (cause) {
          if (!(cause instanceof Error && "code" in cause && (cause.code === "EEXIST" || cause.code === "ENOTEMPTY"))) throw cause;
          if (!fs.readFileSync(path.join(target, "manifest.json")).equals(bytes)) {
            throw new Error("The existing workflow worker manifest differs from its generation", { cause });
          }
          await verifyExisting(target);
        }
        const next = path.join(staging, "manifest.json");
        fs.writeFileSync(next, bytes);
        fs.renameSync(next, manifest);
      } finally {
        fs.rmSync(staging, { recursive: true, force: true });
      }
    },
    read() {
      const bytes = fs.readFileSync(manifest);
      const target = directory(bytes);
      if (!fs.readFileSync(path.join(target, "manifest.json")).equals(bytes)) throw new Error("The packaged workflow worker manifest differs from its generation");
      return workflowWorkerIn(target);
    },
  };
}

const defaultWorkflowWorkers = workflowWorkers(packDist, checkout().commit);
export const publishWorkflowWorker: typeof defaultWorkflowWorkers.publish = (build, verifyExisting) =>
  defaultWorkflowWorkers.publish(build, verifyExisting);

/** The current source's SDK verifies the full selected worker before a Node launch or Android staging. */
export async function packagedWorkflowWorker(dist = packDist) {
  const at = checkout();
  const worker = workflowWorkers(dist, at.commit).read();
  const sdk = await import(pathToFileURL(path.join(at.root, workerBuilderEntry)).href) as {
    verifyWorkerArtifact: (directory: string, expected: ReturnType<typeof workerSourceIdentity>) => Effect.Effect<unknown, unknown>;
  };
  await Effect.runPromise(sdk.verifyWorkerArtifact(worker.runtimeDir, workerSourceIdentity(at)));
  return worker;
}

/**
 * What a launch of the built pack names: the bundle, the phone's character, the policy's allowed actions and plugins (load list and product), the workflow
 * worker artifact the phone stages beside the bundle, and the host context revision and views the phone's launch carries.
 * @throws {Error} where the pack is not built
 */
export async function builtPack() {
  const read = (file: string) => {
    try {
      return JSON.parse(fs.readFileSync(path.join(packDist, file), "utf8")) as unknown;
    } catch {
      throw new Error(`the agent pack is not built at ${packDist}: run \`pnpm --filter @repo/agent build\``);
    }
  };
  const manifest = read("bundle/manifest.json") as { workflowWorkerSha256?: string };
  const host = read("host/host.json") as { hostContextRevision?: number; views?: unknown[] };
  const policy = read("host/policy.json") as { actions: { allowed: string[] }; plugins: { load: string[]; product?: string } };
  if (typeof manifest.workflowWorkerSha256 !== "string" || manifest.workflowWorkerSha256 === "") {
    throw new Error("the agent pack pins no workflow worker");
  }
  const workflowWorker = await packagedWorkflowWorker();
  if (workflowWorker.sha256 !== manifest.workflowWorkerSha256) {
    throw new Error(`workflow worker digest mismatch: expected ${manifest.workflowWorkerSha256}, got ${workflowWorker.sha256}`);
  }
  return {
    bundle: path.join(packDist, "bundle/agent.mjs"),
    character: read("host/character.json") as { name: string; system: string },
    policy: { actions: { allowed: policy.actions.allowed }, plugins: policy.plugins },
    workflowWorker,
    ...(host.hostContextRevision === undefined ? {} : { hostContextRevision: host.hostContextRevision }),
    ...(host.views === undefined ? {} : { views: host.views }),
  };
}
