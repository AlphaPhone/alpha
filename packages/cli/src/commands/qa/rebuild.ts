import { execFileSync, spawnSync } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { stripVTControlCharacters } from "node:util";
import { stateOf } from "./services.ts";
import { LockBusy, type Ran, inHeavySlot, locked, ran } from "./shell.ts";

/**
 * The Telegram application identity the local pack is built with, as a phone build carries one: no real app's, so the
 * owner's Telegram is set up and signed out, and nothing reaches Telegram unless someone signs in, which the lever never does.
 */
const qaTelegramIdentity = { TELEGRAM_API_ID: "1", TELEGRAM_API_HASH: "0123456789abcdef0123456789abcdef" };

/** One workspace package of the eliza tree the lever builds from. */
interface ElizaPackage {
  readonly name: string;
  readonly dir: string;
  readonly builds: boolean;
  readonly needs: readonly string[];
  readonly imports: readonly string[];
}

/** Why a package of the eliza tree is rebuilt, or is not. */
export type Staleness =
  | { readonly kind: "fresh" }
  | { readonly kind: "edited"; readonly newest: string }
  | { readonly kind: "unbuilt" }
  | { readonly kind: "seeded"; readonly from: string };

/** One step of a rebuild, in the order it runs, with how it went. */
export interface RebuildStep {
  readonly step: string;
  readonly why: string;
  readonly ran?: Pick<Ran, "ok" | "code" | "ms">;
  readonly tail?: string;
}

export interface RebuildReport {
  readonly eliza: string;
  readonly steps: readonly RebuildStep[];
  readonly ok: boolean;
  readonly ms: number;
}

/** The eliza packages every launch of the pack and the page need built, beside the plugins the policy loads and the clients the app links. */
const always = ["@elizaos/core", "@elizaos/core-node", "@elizaos/cloud", "@elizaos/agent", "@elizaos/os-bridges", "@elizaos/os", "@elizaos/agent-host", "@elizaos/cloud-worker"];

const inputs = ["src", "gen", "package.json", "tsconfig.json", "tsconfig.build.json"];

function readJson(file: string): Record<string, unknown> {
  const parsed: unknown = JSON.parse(fs.readFileSync(file, "utf8"));
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) throw new Error(`${file} is not a JSON object`);
  return parsed as Record<string, unknown>;
}

const record = (value: unknown): Record<string, unknown> => (typeof value === "object" && value !== null && !Array.isArray(value) ? value as Record<string, unknown> : {});

function workspace(eliza: string): Map<string, ElizaPackage> {
  const found = new Map<string, ElizaPackage>();
  for (const entry of fs.readdirSync(path.join(eliza, "packages"), { withFileTypes: true })) {
    const dir = path.join(eliza, "packages", entry.name);
    if (!entry.isDirectory() || !fs.existsSync(path.join(dir, "package.json"))) continue;
    const manifest = readJson(path.join(dir, "package.json"));
    if (typeof manifest.name !== "string") continue;
    const inWorkspace = (named: unknown) => Object.entries(record(named)).flatMap(([name, range]) => typeof range === "string" && range.startsWith("workspace:") ? [name] : []);
    const imports = inWorkspace(manifest.dependencies);
    found.set(manifest.name, { name: manifest.name, dir, builds: typeof record(manifest.scripts).build === "string", needs: [...inWorkspace(manifest.devDependencies), ...imports], imports });
  }
  return found;
}

/** The eliza packages Alpha links by name, from the `link:` dependencies of `manifest` that point into `.eliza/packages`. */
function linked(manifest: string, names: ReadonlyMap<string, ElizaPackage>): string[] {
  const read = readJson(manifest);
  return Object.entries({ ...record(read.devDependencies), ...record(read.dependencies) })
    .flatMap(([name, range]) => typeof range === "string" && range.includes(".eliza/packages/") && names.has(name) ? [name] : []);
}

/** `roots` and every workspace package they need, each after the ones it needs. */
function ordered(roots: readonly string[], names: ReadonlyMap<string, ElizaPackage>): ElizaPackage[] {
  const placed = new Map<string, ElizaPackage>();
  const visiting = new Set<string>();
  const place = (name: string) => {
    const found = names.get(name);
    if (found === undefined || placed.has(name) || visiting.has(name)) return;
    visiting.add(name);
    for (const need of found.needs) place(need);
    visiting.delete(name);
    placed.set(name, found);
  };
  for (const root of roots) place(root);
  return [...placed.values()];
}

/** `roots` and every workspace package they import at run time, directly or through another. */
function imported(roots: readonly string[], names: ReadonlyMap<string, ElizaPackage>): ReadonlySet<string> {
  const reached = new Set<string>();
  const reach = (name: string) => {
    if (reached.has(name)) return;
    reached.add(name);
    for (const next of names.get(name)?.imports ?? []) reach(next);
  };
  for (const root of roots) reach(root);
  return reached;
}

/** The newest file under `targets`, files or directories, with its time. */
function newestUnder(targets: readonly string[]): { readonly file: string; readonly at: number } {
  let newest = { file: "", at: 0 };
  const visit = (target: string) => {
    const stat = fs.statSync(target, { throwIfNoEntry: false });
    if (stat === undefined) return;
    if (stat.isDirectory()) {
      for (const name of fs.readdirSync(target)) visit(path.join(target, name));
    } else if (stat.mtimeMs > newest.at) {
      newest = { file: target, at: stat.mtimeMs };
    }
  };
  for (const target of targets) visit(target);
  return newest;
}

export function agentPack(root: string): { readonly built: number; readonly newer: string | undefined } | undefined {
  const bundle = path.join(root, "apps/agent/dist/bundle");
  const manifest = fs.statSync(path.join(bundle, "manifest.json"), { throwIfNoEntry: false });
  const agent = fs.statSync(path.join(bundle, "agent.mjs"), { throwIfNoEntry: false });
  if (!manifest?.isFile() || !agent?.isFile()) return undefined;
  const built = Math.min(manifest.mtimeMs, agent.mtimeMs);
  const own = newestUnder(["apps/agent/src", "apps/agent/gen", "apps/agent/host", "apps/agent/package.json"].map((target) => path.join(root, target)));
  return { built, newer: own.at > built ? path.relative(root, own.file) : undefined };
}

/** The newest file among a package's build inputs: what a build would read. */
const newestInput = (dir: string) => newestUnder(inputs.map((input) => path.join(dir, input)));

/** When a package was last built: the time of the newest file its build wrote, or undefined where it has no build. */
const builtAt = (dir: string) => (fs.existsSync(path.join(dir, "dist")) ? newestUnder([path.join(dir, "dist")]).at : undefined);

/** Whether `dir` differs from the pinned `commit`, in a commit of this tree or outside one; a tree without that commit cannot show it does not. */
const edited = (eliza: string, commit: string, dir: string) => {
  const at = path.relative(eliza, dir);
  return spawnSync("git", ["diff", "--quiet", commit, "--", at], { cwd: eliza }).status !== 0
    || execFileSync("git", ["status", "--porcelain", "--", at], { cwd: eliza, encoding: "utf8" }).trim() !== "";
};

/**
 * Whether `found` must be built: it has no build, it was built from the pinned source by the pack's own clone and is
 * unedited here, so that build is taken, or a file a build reads is newer than its last build. A package that neither
 * tree has built, that is unedited and that no root imports, directly or through another, is read by no one, and is left alone.
 */
function staleness(eliza: string, commit: string, clone: string, found: ElizaPackage, named: boolean): Staleness {
  const built = builtAt(found.dir);
  if (built === undefined) {
    const from = path.join(clone, path.relative(eliza, found.dir), "dist");
    const changed = edited(eliza, commit, found.dir);
    if (fs.existsSync(from) && !changed) return { kind: "seeded", from };
    return named || changed ? { kind: "unbuilt" } : { kind: "fresh" };
  }
  const newest = newestInput(found.dir);
  return newest.at > built ? { kind: "edited", newest: path.relative(eliza, newest.file) } : { kind: "fresh" };
}

const importing = "import(require('node:url').pathToFileURL(process.argv[1]).href).catch((cause) => { if (cause instanceof SyntaxError) { console.error(cause.stack); process.exit(3); } });";

/**
 * Whether the JavaScript a build wrote can be read at all: its entry is imported in a process of its own, and a
 * SyntaxError anywhere it reaches fails the build, as the compiler passes text Node refuses, such as a raw line
 * separator inside a regular expression. Any other failure of the import is the package's own business at run time.
 * It answers nothing where the package has no entry to import.
 */
async function loads(dir: string): Promise<Ran | undefined> {
  const manifest = readJson(path.join(dir, "package.json"));
  const root = record(manifest.exports)["."];
  const named = typeof manifest.main === "string" ? manifest.main : typeof root === "string" ? root : record(root).import ?? record(root).default;
  const entry = typeof named === "string" ? path.join(dir, named) : "";
  if (!entry.endsWith(".js") || !fs.existsSync(entry)) return undefined;
  const result = await ran(dir, process.execPath, ["-e", importing, entry], () => undefined);
  return result.code === 3 ? { ...result, ok: false, tail: `the build wrote JavaScript Node cannot read:\n${result.tail}` } : undefined;
}

/** The lines of a failed step that say why: those that name an error or a refusal, then its last few, without the bundler's drawings. */
function telling(lines: readonly string[], tail: string): string {
  const plain = [...lines, ...tail.split("\n")].filter((line) => !/^[\s│╭╰─┬╯]*$/u.test(line) && !/IMPORT_IS_UNDEFINED|^\s*[│╭╰]|^\s*\d+ │/u.test(line));
  const reasons = plain.filter((line) => /error|refused|failed|cannot|could not|TS\d{4}/iu.test(line)).slice(-12);
  return [...new Set([...reasons, ...plain.slice(-6)])].map((line) => `  ${line.length > 700 ? `${line.slice(0, 700)}…` : line}`).join("\n");
}

/** Do `build`, which empties `dist` before it writes it, and put back what `dist` held, or nothing, where the build fails: a failed build never leaves less than there was, nor output a later rebuild takes for a build. */
async function keeping(dist: string, build: () => Promise<Ran>): Promise<Ran> {
  const kept = `${dist}.qa-kept`;
  fs.rmSync(kept, { recursive: true, force: true });
  if (fs.existsSync(dist)) fs.cpSync(dist, kept, { recursive: true, preserveTimestamps: true });
  const result = await build();
  if (!result.ok) {
    fs.rmSync(dist, { recursive: true, force: true });
    if (fs.existsSync(kept)) fs.renameSync(kept, dist);
  }
  fs.rmSync(kept, { recursive: true, force: true });
  return result;
}

/**
 * The spec owners of `root` whose generated code is behind their spec: an owner is a directory of `spec/`, behind when a
 * file of it is newer than the mark `stamps` holds for it. With no mark yet, `unmarked` says which: "edited" where only
 * an edit Git shows can put it behind (the pinned eliza, generated whole by `pnpm eliza`), "stale" where a merge or pull
 * can bring a spec its generated code predates (Alpha's tree). `whole` says a spec outside every owner's directory
 * changed, which every owner may read.
 */
function behind(root: string, stamps: string, unmarked: "edited" | "stale"): { readonly owners: readonly string[]; readonly whole: boolean } {
  const editedFiles = execFileSync("git", ["status", "--porcelain", "--", "spec"], { cwd: root, encoding: "utf8" }).split("\n").flatMap((line) => line.length > 3 ? [line.slice(3).trim()] : []);
  const editedOwners = new Set(editedFiles.map((file) => file.split("/")[1] ?? ""));
  const marked = (name: string) => fs.statSync(path.join(stamps, `${name}.stamp`), { throwIfNoEntry: false })?.mtimeMs;
  const stale = (name: string, target: string) => {
    const mark = marked(name);
    return mark === undefined ? unmarked === "stale" || editedOwners.has(name) : newestUnder([target]).at > mark;
  };
  const entries = fs.readdirSync(path.join(root, "spec"), { withFileTypes: true }).filter((entry) => entry.name !== "lock.json");
  return {
    owners: entries.filter((entry) => entry.isDirectory() && stale(entry.name, path.join(root, "spec", entry.name))).map((entry) => entry.name),
    whole: entries.some((entry) => !entry.isDirectory() && stale(entry.name, path.join(root, "spec", entry.name))),
  };
}

/** Mark each of `names` as generated as of `began`. */
function mark(stamps: string, names: readonly string[], began: Date) {
  fs.mkdirSync(stamps, { recursive: true });
  for (const name of names) {
    fs.writeFileSync(path.join(stamps, `${name}.stamp`), "");
    fs.utimesSync(path.join(stamps, `${name}.stamp`), began, began);
  }
}

/**
 * Bring what a run reads back in step with the two source trees: eliza's generated code where its spec changed, the
 * `dist` of each eliza package the page or the pack loads whose sources changed since it was built, Alpha's generated
 * code, and the agent pack, built from this eliza tree and not from the pack's own clone of the pin. A package whose
 * build fails, or writes JavaScript Node cannot read, keeps the build it had; the others and the pack are still built,
 * from what stands, as they are where a spec cannot be generated, and the rebuild as a whole fails. Generating waits half a minute for the lock
 * the agents share for it, and is skipped, and said so, where another holds it longer, unless `waitForGen`. `pinPack` builds
 * the pack from the pin's own clone instead, for when this tree's eliza cannot be packed. `dry` only says what would be done.
 */
export async function rebuild(root: string, dry: boolean, waitForGen: boolean, pinPack: boolean, said: (line: string) => void): Promise<RebuildReport> {
  const started = Date.now();
  const eliza = fs.realpathSync(process.env.ALPHA_ELIZA_DIR ?? path.join(root, ".eliza"));
  const lock = readJson(path.join(root, "eliza.lock.json"));
  const commit = typeof lock.commit === "string" ? lock.commit : "";
  const clone = path.join(os.homedir(), ".cache/alpha/eliza-pack", commit.slice(0, 12));
  const steps: RebuildStep[] = [];
  const names = workspace(eliza);
  const policy = record(readJson(path.join(root, "apps/agent/host/policy.json")).plugins);
  const plugins = (Array.isArray(policy.load) ? policy.load : []).filter((name): name is string => typeof name === "string" && names.has(name));
  const roots = [...always, ...plugins, ...linked(path.join(root, "apps/app/package.json"), names), ...linked(path.join(root, "apps/agent/package.json"), names)];
  const logs = path.join(stateOf(root), "rebuild");
  if (!dry) {
    fs.rmSync(logs, { recursive: true, force: true });
    fs.mkdirSync(logs, { recursive: true });
  }
  const done = async (step: string, why: string, work: (heard: (line: string) => void) => Promise<Ran>): Promise<boolean> => {
    if (dry) {
      steps.push({ step, why });
      return true;
    }
    said(`[qa rebuild] ${step}: ${why}`);
    const log = path.join(logs, `${String(steps.length).padStart(2, "0")}-${step.replace(/[^a-z0-9]+/giu, "-")}.log`);
    const lines: string[] = [];
    const result = await work((line) => lines.push(stripVTControlCharacters(line)));
    fs.writeFileSync(log, `${lines.join("\n")}\n`);
    steps.push({ step, why, ran: { ok: result.ok, code: result.code, ms: result.ms }, ...(result.ok ? {} : { tail: `${telling(lines, result.tail)}\n  full output: ${log}` }) });
    said(`[qa rebuild] ${step} ${result.ok ? "done" : "FAILED"} in ${Math.round(result.ms / 1000)} s`);
    return result.ok;
  };
  /**
   * Regenerate the code of each spec owner of `tree` that is behind its spec, one owner at a time under one hold of the
   * agents' gen lock, or all of it where a spec every owner may read changed or an owner cannot be generated alone. An
   * owner is marked as of when its generation began, so a spec edited meanwhile is behind again.
   */
  const generated = async (label: string, tree: string, stamps: string, unmarked: "edited" | "stale"): Promise<boolean> => {
    const stale = behind(tree, stamps, unmarked);
    if (stale.owners.length === 0 && !stale.whole) return true;
    const gen = (heard: (line: string) => void, ...more: string[]) => ran(tree, "node", ["vibestack/spec.ts", "gen", ...more], heard);
    const all = async () => {
      const began = new Date();
      const ok = await done(`${label} gen`, "a spec every owner may read changed, or an owner could not be generated alone", (heard) => gen(heard));
      if (ok && !dry) mark(stamps, fs.readdirSync(path.join(tree, "spec")).filter((name) => name !== "lock.json"), began);
      return ok;
    };
    const each = async () => {
      if (stale.whole) return all();
      for (const owner of stale.owners) {
        const began = new Date();
        const ok = await done(`${label} gen ${owner}`, `spec/${owner} changed since its code was last generated here`, (heard) => gen(heard, "--owner", owner));
        if (!ok) return all();
        if (!dry) mark(stamps, [owner], began);
      }
      return true;
    };
    if (dry) return each();
    try {
      return await locked("gen.lock", false, () => inHeavySlot(said, each), waitForGen ? undefined : 30);
    } catch (cause) {
      if (!(cause instanceof LockBusy)) throw cause;
      const what = stale.whole ? "every owner" : stale.owners.join(", ");
      steps.push({ step: `${label} gen skipped`, why: `spec of ${what} changed, and another holds the gen lock: the builds below read the generated code as it stands; pass --wait-gen to wait for the lock` });
      said(`[qa rebuild] ${label} gen skipped: another holds the gen lock (pass --wait-gen to wait)`);
      return true;
    }
  };
  const built = async () => {
    let failed = false;
    const read = imported(roots, names);
    for (const found of ordered(roots, names)) {
      if (!found.builds) continue;
      const state = staleness(eliza, commit, clone, found, read.has(found.name));
      if (state.kind === "fresh") continue;
      if (state.kind === "seeded") {
        if (!dry) {
          fs.cpSync(state.from, path.join(found.dir, "dist"), { recursive: true });
        }
        steps.push({ step: `take ${found.name}`, why: "unedited here, and built from the same commit by the pack's clone" });
        continue;
      }
      const ok = await done(`build ${found.name}`, state.kind === "unbuilt" ? "it has no build" : `${state.newest} is newer than its build`, (heard) => keeping(path.join(found.dir, "dist"), async () => {
        const compiled = await ran(found.dir, "pnpm", ["run", "build"], heard);
        return compiled.ok ? await loads(found.dir) ?? compiled : compiled;
      }));
      failed ||= !ok;
    }
    const pack = agentPack(root);
    const newer = ordered([...always, ...plugins], names)
      .filter((found) => (builtAt(found.dir) ?? 0) > (pack?.built ?? 0))
      .map((found) => path.relative(eliza, path.join(found.dir, "dist")));
    if (pack?.newer) newer.push(pack.newer);
    const source = pinPack ? clone : eliza;
    if (pack && newer.length === 0 && packedFrom(root) === source) return !failed;
    if (!dry && !pinPack) fs.writeFileSync(path.join(eliza, ".alpha/pack.json"), JSON.stringify({ commit, plugins: plugins.filter((name) => name.startsWith("@elizaos/plugin-")).sort() }));
    const why = pinPack ? "asked for the pack of the pinned eliza, with none of this tree's eliza edits"
      : !pack ? "the agent pack is missing or incomplete"
      : newer.length === 0 ? "the pack was last built from another eliza tree"
      : `${newer.slice(0, 4).join(", ")}${newer.length > 4 ? ` and ${newer.length - 4} more` : ""} changed since the pack was built`;
    const ok = await done("build the agent pack", why, (heard) => keeping(path.join(root, "apps/agent/dist"), () => ran(path.join(root, "apps/agent"), "pnpm", ["run", "build"], heard, pinPack ? qaTelegramIdentity : { ...qaTelegramIdentity, ALPHA_ELIZA_PACK_DIR: eliza })));
    if (ok && !dry) fs.writeFileSync(path.join(root, "apps/agent/dist/qa-packed-from"), source);
    return ok && !failed;
  };
  const work = async () => {
    if (!dry) keptOutOfCommits(eliza);
    const elizaGenerated = await generated("eliza", eliza, path.join(eliza, ".alpha/qa-gen"), "edited");
    const alphaGenerated = await generated("alpha", root, path.join(root, ".cache/qa-gen"), "stale");
    const allBuilt = await (dry ? built() : inHeavySlot(said, built));
    return elizaGenerated && alphaGenerated && allBuilt;
  };
  const ok = dry ? await work() : await locked("qa-trees.lock", false, work);
  return { eliza, steps, ok, ms: Date.now() - started };
}

/** The eliza tree the built agent pack was last packed from by a rebuild, if one packed it: this tree, or the pin's clone. */
export function packedFrom(root: string): string | undefined {
  const file = path.join(root, "apps/agent/dist/qa-packed-from");
  return fs.existsSync(file) ? fs.readFileSync(file, "utf8") : undefined;
}

/** Alpha's own files in the eliza tree (`.alpha/`: the agent pack, its stamps and generated marks), ignored by that tree's git through an ignore file of their own, so a commit there carries only eliza's source. */
function keptOutOfCommits(eliza: string): void {
  fs.mkdirSync(path.join(eliza, ".alpha"), { recursive: true });
  fs.writeFileSync(path.join(eliza, ".alpha/.gitignore"), "*\n");
}
