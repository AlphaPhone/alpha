import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { entry, recall, store } from "../cache.ts";
import { cacheDirectory } from "../config.ts";
import { emitRustOwner, isGenInWorkspace, isWorkspaceManifest, parseWorkspaceMemberDirs } from "../gen/rust.ts";
import { policyLintStageFailure } from "../lint-polyglot.ts";
import { exec, writeWhole } from "../run.ts";
import type { TestProfile } from "../testing/profile.ts";
import { digest, readRawCargoPackageName } from "../util.ts";
import {
  collectOwnerFiles,
  computeOwnerFastStamps,
  computeOwnerFingerprint,
  findBinaryIn,
  finishVerifyOutcome,
  isFormatSkipped,
  probeToolVersion,
  runCargoCommand,
  runGroupedReplayBatch,
  runVerifyTool,
} from "./shared.ts";
import type {
  ReplayRequest,
  StageOutcome,
  TargetBackend,
  TargetFingerprint,
  TestRequest,
  TypecheckRequest,
  VerifyRequest,
} from "./types.ts";

const RUST_EXTENSIONS = [".rs"] as const;
const RUST_MANIFESTS = ["Cargo.toml"] as const;
const RUST_LOCKFILES = ["Cargo.lock"] as const;
const RUST_IGNORE_DIRS = ["target"] as const;

const SKIP_DIRS = new Set(["target", ".git", "node_modules", ".spec-cache", ".turbo"]);

const STRICT_CLIPPY_FLAGS = [
  "-D", "warnings",
  "-D", "clippy::unwrap_used",
  "-D", "clippy::expect_used",
  "-D", "clippy::panic",
  "-D", "clippy::todo",
  "-D", "clippy::unimplemented",
  "-D", "clippy::dbg_macro",
  "-D", "clippy::exit",
  "-D", "clippy::mem_forget",
  "-D", "clippy::await_holding_lock",
  "-D", "clippy::undocumented_unsafe_blocks",
  "-D", "clippy::too_many_lines",
] as const;

const STRICT_CLIPPY_TEST_FALLBACK_FLAGS = [
  "-D", "warnings",
  "-D", "clippy::todo",
  "-D", "clippy::unimplemented",
  "-D", "clippy::dbg_macro",
  "-D", "clippy::exit",
  "-D", "clippy::mem_forget",
  "-D", "clippy::await_holding_lock",
  "-D", "clippy::undocumented_unsafe_blocks",
] as const;

const STRICT_CLIPPY_LIB_PRINT_FLAGS = [
  "-D", "clippy::print_stdout",
  "-D", "clippy::print_stderr",
] as const;

const CLIPPY_TEST_ALLOW_KEYS = [
  "allow-unwrap-in-tests",
  "allow-expect-in-tests",
  "allow-panic-in-tests",
  "allow-dbg-in-tests",
] as const;

const CLIPPY_MAX_LINES_THRESHOLD = 250;
const NIGHTLY_PROPTEST_CASES = "512";

const RUST_CONFIG_FILES = new Set([
  "Cargo.toml",
  "Cargo.lock",
  "rust-toolchain.toml",
  "rust-toolchain",
  "clippy.toml",
  ".clippy.toml",
  "rustfmt.toml",
  ".rustfmt.toml",
  "deny.toml",
]);

const RUST_STAMP_BINS = [
  "rustc",
  "cargo",
  "cargo-clippy",
  "rustfmt",
  "cargo-nextest",
  "cargo-audit",
  "cargo-deny",
  "cargo-kani",
  "verus",
] as const;

const isRustFile = (name: string): boolean => name.endsWith(".rs") || RUST_CONFIG_FILES.has(name);

function isRustTestFile(relPosixPath: string): boolean {
  return /(?:^|\/)tests\/.*\.rs$/.test(relPosixPath) || /_test\.rs$/.test(relPosixPath);
}

function cargoExtraDirs(): string[] {
  return [path.join(os.homedir(), ".cargo", "bin")];
}

function findRustBin(name: string): string | undefined {
  return findBinaryIn(name, cargoExtraDirs());
}

export { isWorkspaceManifest };

export function resolveUserCargoFmtArgs(ownerDir: string, ownerManifest: string): string[] | undefined {
  if (!isWorkspaceManifest(ownerManifest)) {
    return ["fmt", "--manifest-path", ownerManifest, "--", "--check"];
  }
  const genDir = path.resolve(ownerDir, "gen");
  const members = parseWorkspaceMemberDirs(ownerDir, ownerManifest);
  if (members.length === 0) {
    return ["fmt", "--all", "--", "--check"];
  }
  const userMembers = members.filter((d) => path.resolve(d) !== genDir);
  if (userMembers.length === 0) return undefined;
  const pkgs = userMembers
    .map((d) => readRawCargoPackageName(path.join(d, "Cargo.toml")))
    .filter((name): name is string => Boolean(name));
  if (pkgs.length === 0) return ["fmt", "--all", "--", "--check"];
  return ["fmt", "--check", ...pkgs.flatMap((pkg) => ["-p", pkg])];
}

export function ensureClippyConfDir(root: string, ownerDir: string): string | undefined {
  let userContent = "";
  for (const name of ["clippy.toml", ".clippy.toml"]) {
    const candidate = path.join(ownerDir, name);
    if (fs.existsSync(candidate)) {
      try {
        userContent = fs.readFileSync(candidate, "utf8");
      } catch {
        return undefined;
      }
      break;
    }
  }
  for (const key of CLIPPY_TEST_ALLOW_KEYS) {
    if (new RegExp(`^\\s*${key}\\s*=\\s*false\\b`, "m").test(userContent)) {
      return undefined;
    }
  }
  const missingLines = CLIPPY_TEST_ALLOW_KEYS
    .filter((key) => !new RegExp(`^\\s*${key}\\s*=`, "m").test(userContent))
    .map((key) => `${key} = true`);
  if (!/^\s*too-many-lines-threshold\s*=/m.test(userContent)) {
    missingLines.push(`too-many-lines-threshold = ${CLIPPY_MAX_LINES_THRESHOLD}`);
  }
  const merged = userContent
    ? `${userContent.trimEnd()}\n${missingLines.length ? `${missingLines.join("\n")}\n` : ""}`
    : `${missingLines.join("\n")}\n`;
  const confDir = path.join(cacheDirectory(root), "clippy");
  const confFile = path.join(confDir, "clippy.toml");
  const existing = fs.existsSync(confFile) ? fs.readFileSync(confFile, "utf8") : undefined;
  if (existing !== merged) writeWhole(confFile, merged);
  return confDir;
}

export function workspaceHasDoctests(ownerDir: string): boolean {
  const genPrefix = `${path.resolve(ownerDir, "gen")}${path.sep}`;
  for (const file of collectRustFiles(ownerDir)) {
    if (!file.endsWith(".rs")) continue;
    const abs = path.resolve(file);
    if (abs.startsWith(genPrefix)) continue;
    const rel = path.relative(ownerDir, abs).replaceAll(path.sep, "/");
    if (isRustTestFile(rel)) continue;
    try {
      if (/^\s*\/\/[/!]\s*```/m.test(fs.readFileSync(abs, "utf8"))) return true;
    } catch {
      continue;
    }
  }
  return false;
}

function packageHasLibTarget(pkgDir: string): boolean {
  if (fs.existsSync(path.join(pkgDir, "src", "lib.rs"))) return true;
  const manifestPath = path.join(pkgDir, "Cargo.toml");
  if (!fs.existsSync(manifestPath)) return false;
  try {
    return /^\s*\[lib\]/m.test(fs.readFileSync(manifestPath, "utf8"));
  } catch {
    return false;
  }
}

function hasRustLibTarget(ownerDir: string, ownerManifest: string, hasOwner: boolean, hasGen: boolean): boolean {
  if (!hasOwner) return hasGen && packageHasLibTarget(path.join(ownerDir, "gen"));
  if (!isWorkspaceManifest(ownerManifest)) return packageHasLibTarget(ownerDir);
  const members = parseWorkspaceMemberDirs(ownerDir, ownerManifest);
  if (members.length === 0) return packageHasLibTarget(ownerDir);
  return members.some((memberDir) => packageHasLibTarget(memberDir));
}

function collectRustFiles(dir: string): string[] {
  const collected = new Set(collectOwnerFiles(dir, SKIP_DIRS, isRustFile));
  const checkCargoConfig = (baseDir: string) => {
    for (const rel of [".cargo/config.toml", ".cargo/config"]) {
      const candidate = path.join(baseDir, rel);
      if (fs.existsSync(candidate)) collected.add(candidate);
    }
  };
  checkCargoConfig(dir);
  const manifestPath = path.join(dir, "Cargo.toml");
  if (fs.existsSync(manifestPath) && isWorkspaceManifest(manifestPath)) {
    for (const memberDir of parseWorkspaceMemberDirs(dir, manifestPath)) {
      checkCargoConfig(memberDir);
    }
  }
  return [...collected].sort((a, b) => a.localeCompare(b));
}

function rustFastStamps(root: string, ownerDir: string, clock?: { maxCtimeMs: number }): readonly [string, string][] {
  const genPrefix = `${path.resolve(ownerDir, "gen")}${path.sep}`;
  const allFiles = collectRustFiles(ownerDir);
  const nonGen: string[] = [];
  const genFiles: string[] = [];
  for (const file of allFiles) {
    if (path.resolve(file).startsWith(genPrefix)) genFiles.push(file);
    else nonGen.push(file);
  }
  const bins = RUST_STAMP_BINS.map((name) => ({ name, path: findRustBin(name) }));
  return [
    ...computeOwnerFastStamps(root, nonGen, clock, bins),
    ...computeOwnerFastStamps(root, genFiles, undefined),
  ];
}

function rustInputFingerprint(ownerDir: string, kind: "types" | "tests" | "driver", mode: TestProfile): string | undefined {
  let files = collectRustFiles(ownerDir);
  if (kind === "driver") {
    files = files.filter((file) => !isRustTestFile(path.relative(ownerDir, file).replaceAll(path.sep, "/")));
  }
  return computeOwnerFingerprint(ownerDir, files, "rust-v4", kind, mode);
}

function wireJsonLine(value: unknown): string {
  return JSON.stringify(value, (_k, v) => (typeof v === "bigint" ? v.toString() : v));
}

function toolVersion(cmd: string, args: string[], cwd: string): Promise<string | undefined> {
  return probeToolVersion(findRustBin(cmd), args, cwd);
}

async function fingerprintRust(ownerDir: string): Promise<TargetFingerprint> {
  const cwd = fs.existsSync(ownerDir) ? ownerDir : process.cwd();
  const auditBin = findRustBin("cargo-audit");
  const denyBin = findRustBin("cargo-deny");
  const [rustcVer, cargoVer, clippyVer, rustfmtVer, nextestVer, kaniVer, verusVer, auditVer, denyVer] = await Promise.all([
    toolVersion("rustc", ["--version"], cwd),
    toolVersion("cargo", ["--version"], cwd),
    toolVersion("cargo", ["clippy", "--version"], cwd),
    findRustBin("rustfmt") ? toolVersion("rustfmt", ["--version"], cwd) : Promise.resolve(undefined),
    findRustBin("cargo-nextest") ? toolVersion("cargo", ["nextest", "--version"], cwd) : Promise.resolve(undefined),
    findRustBin("cargo-kani") ? toolVersion("cargo", ["kani", "--version"], cwd) : Promise.resolve(undefined),
    findRustBin("verus") ? toolVersion("verus", ["--version"], cwd) : Promise.resolve(undefined),
    auditBin ? probeToolVersion(auditBin, ["audit", "--version"], cwd) : Promise.resolve(undefined),
    denyBin ? probeToolVersion(denyBin, ["deny", "--version"], cwd) : Promise.resolve(undefined),
  ]);
  const extra: Record<string, string> = {};
  if (cargoVer) extra.cargo = cargoVer;
  if (clippyVer) extra.clippy = clippyVer;
  if (rustfmtVer) extra.rustfmt = rustfmtVer;
  if (nextestVer) extra.nextest = nextestVer;
  if (kaniVer) extra.kani = kaniVer;
  if (verusVer) extra.verus = verusVer;
  if (auditVer) extra.audit = auditVer;
  if (denyVer) extra.deny = denyVer;
  return {
    id: "rust",
    version: rustcVer ?? "unknown",
    extra,
  };
}

interface RustReplayItem {
  readonly req: ReplayRequest;
  readonly traceContent: string;
  readonly kept: Awaited<ReturnType<typeof entry>> | undefined;
  readonly okSummary: string;
  readonly resolve: (outcome: StageOutcome) => void;
}

const rustReplayQueues = new Map<string, { items: RustReplayItem[]; scheduled: boolean }>();

function resolveRustReplayArgs(ownerDir: string): { args: string[]; manifest: string } | undefined {
  const { ownerManifest, genManifest, hasOwner, hasGen } = resolveRustManifests(ownerDir);
  if (!hasGen) return undefined;
  if (hasOwner && isWorkspaceManifest(ownerManifest) && isGenInWorkspace(ownerDir, ownerManifest)) {
    const genPkg = readRawCargoPackageName(genManifest);
    if (genPkg) {
      return {
        args: ["test", "-p", genPkg, "--test", "replay", "--", "--nocapture"],
        manifest: genManifest,
      };
    }
  }
  return {
    args: ["test", "--manifest-path", genManifest, "--test", "replay", "--", "--nocapture"],
    manifest: genManifest,
  };
}

async function runRustReplayItems(items: readonly RustReplayItem[]): Promise<void> {
  if (items.length === 0) return;
  const first = items[0]!.req;
  const resolved = resolveRustReplayArgs(first.ownerDir);
  if (!resolved) {
    const missing = path.join(first.ownerDir, "gen", "Cargo.toml");
    for (const item of items) {
      item.resolve({ ok: false, summary: `no generated Rust crate found at ${missing}` });
    }
    return;
  }

  const combinedContent = items.map((i) => i.traceContent).join("");
  const label = items.length === 1
    ? first.spec.name
    : `batch-${digest(items.map((i) => i.req.spec.name).join(",")).slice(0, 10)}`;
  const tracePath = path.join(cacheDirectory(first.root), `replay-rust-${label}.jsonl`);
  writeWhole(tracePath, combinedContent);

  const env: NodeJS.ProcessEnv = {
    VIBESTACK_REPLAY_TRACES: tracePath,
    ...(first.wireRoundtrip ? { VIBESTACK_WIRE_ROUNDTRIP: "1" } : {}),
  };
  const r = await runCargoCommand(resolved.args, first.ownerDir, env, first.memory.actionSignal);
  if (r.ok) {
    for (const item of items) {
      if (item.kept) store(item.req.memory, item.kept, true);
      item.resolve({ ok: true, summary: item.okSummary, cacheable: true });
    }
    return;
  }

  if (items.length === 1) {
    items[0]!.resolve({
      ok: false,
      summary: `generated Rust core disagreed with Quint on ${first.spec.name}`,
      detail: r.output,
      cacheable: false,
    });
    return;
  }

  for (const item of items) {
    const singlePath = path.join(cacheDirectory(item.req.root), `replay-rust-${item.req.spec.name}.jsonl`);
    writeWhole(singlePath, item.traceContent);
    const singleEnv: NodeJS.ProcessEnv = {
      VIBESTACK_REPLAY_TRACES: singlePath,
      ...(item.req.wireRoundtrip ? { VIBESTACK_WIRE_ROUNDTRIP: "1" } : {}),
    };
    const sr = await runCargoCommand(resolved.args, item.req.ownerDir, singleEnv, item.req.memory.actionSignal);
    if (sr.ok) {
      if (item.kept) store(item.req.memory, item.kept, true);
      item.resolve({ ok: true, summary: item.okSummary, cacheable: true });
    } else {
      item.resolve({
        ok: false,
        summary: `generated Rust core disagreed with Quint on ${item.req.spec.name}`,
        detail: sr.output,
        cacheable: false,
      });
    }
  }
}

async function prepareRustReplayItem(req: ReplayRequest): Promise<
  | { readonly immediate: StageOutcome }
  | { readonly traceContent: string; readonly kept: Awaited<ReturnType<typeof entry>> | undefined; readonly okSummary: string }
> {
  const manifest = path.join(req.ownerDir, "gen", "Cargo.toml");
  if (!fs.existsSync(manifest)) {
    return { immediate: { ok: false, summary: `no generated Rust crate found at ${manifest}` } };
  }
  const lines = req.traces.map((trace) => wireJsonLine({ module: req.spec.name, trace }));
  const traceContent = `${lines.join("\n")}\n`;
  const traceHash = digest(traceContent);
  const fp = await fingerprintRust(req.ownerDir);
  const genInputs = computeOwnerFingerprint(
    path.join(req.ownerDir, "gen"),
    collectOwnerFiles(path.join(req.ownerDir, "gen"), SKIP_DIRS, (name) => name.endsWith(".rs") || name === "Cargo.toml"),
    "rust-replay-v1",
    "tests",
    "normal",
  );
  const relOwner = path.relative(req.root, req.ownerDir).replaceAll(path.sep, "/");
  const kept = genInputs
    ? await entry(req.root, "action", `rust-replay:${relOwner}:${req.spec.name}`, {
      format: "rust-replay-v1",
      fp: JSON.stringify(fp),
      inputs: genInputs,
      traceHash,
      wireRoundtrip: String(Boolean(req.wireRoundtrip)),
    }, false)
    : undefined;
  const okSummary = `generated Rust agrees with Quint on ${req.traces.length} traces${req.wireRoundtrip ? " (with JSON wire roundtrip)" : ""}`;
  if (kept && recall<boolean>(req.memory, kept)) {
    return { immediate: { ok: true, summary: `${okSummary} (cached)`, cacheable: true } };
  }
  return { traceContent, kept, okSummary };
}

export async function replayRustBatch(reqs: readonly ReplayRequest[]): Promise<StageOutcome[]> {
  return runGroupedReplayBatch(reqs, prepareRustReplayItem, runRustReplayItems);
}

async function replayRustOwner(req: ReplayRequest): Promise<StageOutcome> {
  const prep = await prepareRustReplayItem(req);
  if ("immediate" in prep) return prep.immediate;
  const key = `${path.resolve(req.ownerDir)}\0${Boolean(req.wireRoundtrip)}`;
  return new Promise<StageOutcome>((resolve) => {
    let queue = rustReplayQueues.get(key);
    if (!queue) {
      queue = { items: [], scheduled: false };
      rustReplayQueues.set(key, queue);
    }
    queue.items.push({ req, ...prep, resolve });
    if (!queue.scheduled) {
      queue.scheduled = true;
      setTimeout(() => {
        const active = rustReplayQueues.get(key);
        rustReplayQueues.delete(key);
        if (active && active.items.length > 0) {
          void runRustReplayItems(active.items);
        }
      }, 0);
    }
  });
}

function resolveRustManifests(ownerDir: string) {
  const ownerManifest = path.join(ownerDir, "Cargo.toml");
  const genManifest = path.join(ownerDir, "gen", "Cargo.toml");
  return {
    ownerManifest,
    genManifest,
    hasOwner: fs.existsSync(ownerManifest),
    hasGen: fs.existsSync(genManifest),
  };
}

export async function runStrictCargoClippy(opts: {
  readonly targetFlags: readonly string[];
  readonly ownerDir: string;
  readonly clippyConfDir?: string;
  readonly denyLibPrint?: boolean;
  readonly subject: string;
  readonly testSubject: string;
  readonly signal?: AbortSignal;
}): Promise<StageOutcome | undefined> {
  const clippyEnv = opts.clippyConfDir ? { CLIPPY_CONF_DIR: opts.clippyConfDir } : undefined;
  if (opts.clippyConfDir) {
    const single = await runCargoCommand(
      ["clippy", ...opts.targetFlags, "--all-targets", "--", ...STRICT_CLIPPY_FLAGS],
      opts.ownerDir,
      clippyEnv,
      opts.signal,
    );
    if (!single.ok) {
      return {
        ok: false,
        summary: `${opts.subject} failed strict cargo clippy (--all-targets)`,
        detail: single.output,
        cacheable: false,
      };
    }
  } else {
    const strictClippy = await runCargoCommand(
      ["clippy", ...opts.targetFlags, "--lib", "--bins", "--", ...STRICT_CLIPPY_FLAGS],
      opts.ownerDir,
      undefined,
      opts.signal,
    );
    if (!strictClippy.ok) {
      return {
        ok: false,
        summary: `${opts.subject} failed strict cargo clippy (--lib --bins)`,
        detail: strictClippy.output,
        cacheable: false,
      };
    }
    const testsClippy = await runCargoCommand(
      ["clippy", ...opts.targetFlags, "--tests", "--", ...STRICT_CLIPPY_TEST_FALLBACK_FLAGS],
      opts.ownerDir,
      undefined,
      opts.signal,
    );
    if (!testsClippy.ok) {
      return {
        ok: false,
        summary: `${opts.testSubject} failed cargo clippy (--tests)`,
        detail: testsClippy.output,
        cacheable: false,
      };
    }
  }
  if (opts.denyLibPrint) {
    const libPrint = await runCargoCommand(
      ["clippy", ...opts.targetFlags, "--lib", "--", ...STRICT_CLIPPY_FLAGS, ...STRICT_CLIPPY_LIB_PRINT_FLAGS],
      opts.ownerDir,
      clippyEnv,
      opts.signal,
    );
    if (!libPrint.ok) {
      return {
        ok: false,
        summary: `${opts.subject} failed strict cargo clippy (--lib print bans)`,
        detail: libPrint.output,
        cacheable: false,
      };
    }
  }
  return undefined;
}

function resolveVerusTargetFiles(ownerDir: string): string[] {
  const ownerManifest = path.join(ownerDir, "Cargo.toml");
  const pickRoot = (dir: string): string | undefined => {
    const libRs = path.join(dir, "src", "lib.rs");
    if (fs.existsSync(libRs)) return libRs;
    const mainRs = path.join(dir, "src", "main.rs");
    if (fs.existsSync(mainRs)) return mainRs;
    return undefined;
  };
  if (fs.existsSync(ownerManifest) && isWorkspaceManifest(ownerManifest)) {
    const genDir = path.resolve(ownerDir, "gen");
    const targets: string[] = [];
    for (const memberDir of parseWorkspaceMemberDirs(ownerDir, ownerManifest)) {
      if (path.resolve(memberDir) === genDir) continue;
      const rootFile = pickRoot(memberDir);
      if (rootFile) targets.push(rootFile);
    }
    if (targets.length > 0) return targets;
  }
  const single = pickRoot(ownerDir);
  return single ? [single] : [];
}

const KANI_HARNESS_RE = /#\[\s*(?:kani::proof\b|cfg\s*\(\s*kani\s*\))/;

function dirHasKaniHarnesses(dir: string, excludedAbsDirs: ReadonlySet<string> = new Set()): boolean {
  if (!fs.existsSync(dir)) return false;
  const resolvedDir = path.resolve(dir);
  for (const rel of collectOwnerFiles(resolvedDir, SKIP_DIRS, (name) => name.endsWith(".rs"))) {
    const abs = path.resolve(resolvedDir, rel);
    let excluded = false;
    for (const ex of excludedAbsDirs) {
      if (abs === ex || abs.startsWith(`${ex}${path.sep}`)) {
        excluded = true;
        break;
      }
    }
    if (excluded) continue;
    try {
      if (KANI_HARNESS_RE.test(fs.readFileSync(abs, "utf8"))) return true;
    } catch {
      continue;
    }
  }
  return false;
}

export interface KaniInvocation {
  readonly args: string[];
  readonly label: string;
}

export function resolveKaniTargetInvocations(ownerDir: string): KaniInvocation[] {
  const { ownerManifest, genManifest, hasOwner, hasGen } = resolveRustManifests(ownerDir);
  const genDir = path.resolve(ownerDir, "gen");
  const invocations: KaniInvocation[] = [];

  if (hasOwner && isWorkspaceManifest(ownerManifest)) {
    const memberDirs = parseWorkspaceMemberDirs(ownerDir, ownerManifest);
    const excludedForRoot = new Set<string>([genDir, ...memberDirs.map((d) => path.resolve(d))]);
    const workspacePkgs: string[] = [];
    const seenPkgs = new Set<string>();
    const addPkg = (manifestPath: string) => {
      const pkg = readRawCargoPackageName(manifestPath);
      if (pkg && !seenPkgs.has(pkg)) {
        seenPkgs.add(pkg);
        workspacePkgs.push(pkg);
      }
    };
    const rootPkg = readRawCargoPackageName(ownerManifest);
    if (rootPkg && dirHasKaniHarnesses(ownerDir, excludedForRoot)) {
      addPkg(ownerManifest);
    }
    for (const memberDir of memberDirs) {
      if (dirHasKaniHarnesses(memberDir)) {
        addPkg(path.join(memberDir, "Cargo.toml"));
      }
    }
    if (workspacePkgs.length > 0) {
      invocations.push({
        args: ["kani", ...workspacePkgs.flatMap((pkg) => ["-p", pkg])],
        label: workspacePkgs.join(", "),
      });
    }
    if (hasGen && !isGenInWorkspace(ownerDir, ownerManifest) && dirHasKaniHarnesses(genDir)) {
      invocations.push({
        args: ["kani", "--manifest-path", genManifest],
        label: readRawCargoPackageName(genManifest) ?? "gen",
      });
    }
    return invocations;
  }

  if (hasOwner && dirHasKaniHarnesses(ownerDir, new Set([genDir]))) {
    invocations.push({
      args: ["kani", "--manifest-path", ownerManifest],
      label: readRawCargoPackageName(ownerManifest) ?? "crate",
    });
  }
  if (hasGen && dirHasKaniHarnesses(genDir)) {
    invocations.push({
      args: ["kani", "--manifest-path", genManifest],
      label: readRawCargoPackageName(genManifest) ?? "gen",
    });
  }
  return invocations;
}

export async function runKaniOrVerusVerify(opts: {
  readonly mode: "kani" | "verus";
  readonly req: VerifyRequest;
  readonly kept: Awaited<ReturnType<typeof entry>> | undefined;
  readonly allowMissingLocally: boolean;
  readonly kaniArgs: string[];
  readonly kaniInvocations?: readonly KaniInvocation[];
}): Promise<StageOutcome> {
  const { mode, req, kept, allowMissingLocally, kaniArgs, kaniInvocations } = opts;
  if (mode === "kani") {
    if (!findRustBin("cargo-kani")) {
      const strict = !allowMissingLocally || Boolean(process.env.CI);
      return {
        ok: !strict,
        summary: strict
          ? "cargo-kani is not installed"
          : "Kani skipped (not installed; install with `cargo install --locked kani-verifier && cargo kani setup`)",
        detail: "Install Kani with `cargo install --locked kani-verifier && cargo kani setup`, or set `stages.verify` to `\"none\"`.",
        cacheable: false,
      };
    }
    if (kaniInvocations !== undefined && kaniInvocations.length === 0) {
      return {
        ok: false,
        summary: "no Kani harnesses (#[cfg(kani)] / #[kani::proof]) found",
        detail: "Add #[kani::proof] harnesses in a workspace crate or emit generated Kani proofs in gen/, or set `stages.verify` to `\"none\"`.",
        cacheable: false,
      };
    }
    if (kept && recall<boolean>(req.memory, kept)) {
      return { ok: true, summary: "Kani proofs verified (cached)", detail: "", cacheable: true };
    }
    const runs = kaniInvocations ?? [{ args: kaniArgs, label: "" }];
    const labels: string[] = [];
    for (const inv of runs) {
      const r = await runCargoCommand(inv.args, req.ownerDir, undefined, req.memory.actionSignal);
      if (!r.ok) {
        return finishVerifyOutcome(
          false,
          r.output,
          "Kani proofs verified",
          inv.label ? `Kani verification failed (${inv.label})` : "Kani verification failed",
          () => {},
        );
      }
      if (inv.label) labels.push(inv.label);
    }
    if (kept) store(req.memory, kept, true);
    return {
      ok: true,
      summary: labels.length > 0 ? `Kani proofs verified (${labels.join("; ")})` : "Kani proofs verified",
      detail: "",
      cacheable: true,
    };
  }

  const verusExe = findRustBin("verus");
  if (!verusExe) {
    const strict = !allowMissingLocally || Boolean(process.env.CI);
    return {
      ok: !strict,
      summary: strict ? "verus is not installed" : "Verus skipped (not installed)",
      detail: "Install Verus and ensure `verus` is on PATH, or set `stages.verify` to `\"none\"`.",
      cacheable: false,
    };
  }
  const targetFiles = resolveVerusTargetFiles(req.ownerDir);
  if (targetFiles.length === 0) {
    return { ok: false, summary: "no src/lib.rs or src/main.rs found for Verus verification", cacheable: false };
  }
  if (kept && recall<boolean>(req.memory, kept)) {
    return { ok: true, summary: "Verus proofs verified (cached)", detail: "", cacheable: true };
  }
  let lastOutcome: StageOutcome | undefined;
  for (const targetFile of targetFiles) {
    const outcome = await runVerifyTool(
      verusExe,
      [targetFile],
      req.ownerDir,
      "Verus proofs verified",
      "Verus verification failed",
      req.memory.actionSignal,
    );
    if (!outcome.ok) return outcome;
    lastOutcome = outcome;
  }
  if (kept) store(req.memory, kept, true);
  return lastOutcome ?? { ok: true, summary: "Verus proofs verified", detail: "", cacheable: true };
}

const RUST_ADVISORY_RE = /RUSTSEC-\d+-\d+|vulnerabilit(?:y|ies)\s+found|advisories\s+FAILED|\bCrate:\s|\bTitle:\s|\bunsound\b|\byanked\b/i;
const RUST_AUDIT_OFFLINE_RE = /couldn't fetch|failed to fetch|could not resolve|unable to connect|network|advisory[- ]db|git error|no advisory|couldn't open|failed to load advisory|offline/i;

function isRustAuditOfflineSkip(output: string): boolean {
  return !RUST_ADVISORY_RE.test(output) && RUST_AUDIT_OFFLINE_RE.test(output);
}

async function runRustAdvisoryTool(
  bin: string,
  args: string[],
  ownerDir: string,
  summary: string,
  required: boolean,
  signal?: AbortSignal,
): Promise<StageOutcome | undefined> {
  const r = await exec(bin, args, ownerDir, process.env, undefined, signal);
  const out = `${r.stdout}\n${r.stderr}${r.stopped ? `\n${r.stopped}` : ""}`.trim();
  if ((r.status !== 0 || r.stopped) && (required || !isRustAuditOfflineSkip(out))) {
    return { ok: false, summary, detail: out, cacheable: false };
  }
  return undefined;
}

async function runRustAuditCheck(
  ownerDir: string,
  signal?: AbortSignal,
  opts: { readonly required?: boolean; readonly requireDeny?: boolean } = {},
): Promise<StageOutcome | undefined> {
  const required = Boolean(opts.required);
  const requireDeny = Boolean(opts.requireDeny);
  const auditBin = findRustBin("cargo-audit");
  const denyBin = findRustBin("cargo-deny");

  if (requireDeny && !denyBin) {
    return {
      ok: false,
      summary: "cargo-deny is required by deny.toml but not installed",
      detail: "Install cargo-deny (`cargo install --locked cargo-deny` or `vibestack doctor --install`) or set `stages.audit` to `\"skip\"`.",
      cacheable: false,
    };
  }
  if (required && !auditBin && !denyBin) {
    return {
      ok: false,
      summary: "cargo-audit or cargo-deny is required but neither is installed",
      detail: "Install cargo-audit (`cargo install --locked cargo-audit`) or cargo-deny (`cargo install --locked cargo-deny`).",
      cacheable: false,
    };
  }

  if (auditBin) {
    const cargoHome = process.env.CARGO_HOME || path.join(os.homedir(), ".cargo");
    const hasLocalDb = fs.existsSync(path.join(cargoHome, "advisory-db"));
    const args = ["audit", ...(hasLocalDb || process.env.VIBESTACK_OFFLINE ? ["--no-fetch"] : [])];
    const failure = await runRustAdvisoryTool(auditBin, args, ownerDir, "Rust crate failed cargo audit", required, signal);
    if (failure) return failure;
  }

  if (denyBin && (!auditBin || requireDeny || fs.existsSync(path.join(ownerDir, "deny.toml")))) {
    const args = ["deny", "check", "advisories", ...(process.env.VIBESTACK_OFFLINE ? ["--offline"] : [])];
    const failure = await runRustAdvisoryTool(denyBin, args, ownerDir, "Rust crate failed cargo deny check advisories", required || requireDeny, signal);
    if (failure) return failure;
  }

  return undefined;
}

function buildRustTestEnv(mode: TestProfile): NodeJS.ProcessEnv | undefined {
  if (mode !== "nightly") return undefined;
  return {
    VIBESTACK_NIGHTLY: "1",
    PROPTEST_CASES: process.env.PROPTEST_CASES || NIGHTLY_PROPTEST_CASES,
  };
}

function appendRustWorkerArgs(args: string[], isNextest: boolean, maxWorkers: number | undefined): void {
  if (!maxWorkers || !Number.isInteger(maxWorkers) || maxWorkers < 1) return;
  const count = String(maxWorkers);
  if (isNextest) {
    args.push("--build-jobs", count, "--test-threads", count);
  } else {
    args.push("-j", count, "--", `--test-threads=${count}`);
  }
}

function missingFrozenCargoLockOutcome(lockLabel = "Cargo.lock"): StageOutcome {
  return {
    ok: false,
    summary: `${lockLabel} is missing under --frozen`,
    detail: `Generate and commit ${lockLabel} (e.g. run \`cargo generate-lockfile\`) before running a frozen check.`,
    cacheable: false,
  };
}

async function typecheckRustOwner(req: TypecheckRequest): Promise<StageOutcome | undefined> {
  const { ownerManifest, genManifest, hasOwner, hasGen } = resolveRustManifests(req.ownerDir);
  if (!hasOwner && !hasGen) return undefined;

  const frozen = Boolean(req.frozen);
  const skipFormat = isFormatSkipped(req.owner.stages);
  const skipAudit = req.owner.stages.audit === "skip";
  const auditRequired = !skipAudit && req.owner.stages.verify === "audit";
  const hasDenyToml = fs.existsSync(path.join(req.ownerDir, "deny.toml"));
  const hasCargoLock = hasOwner && fs.existsSync(path.join(req.ownerDir, "Cargo.lock"));
  if (frozen && hasOwner && !hasCargoLock) return missingFrozenCargoLockOutcome();
  if (auditRequired && hasOwner && !hasCargoLock) {
    return {
      ok: false,
      summary: "Cargo.lock is required for Rust advisory audit",
      detail: "Generate Cargo.lock before running `stages.verify = \"audit\"`.",
      cacheable: false,
    };
  }
  const useLocked = frozen && hasCargoLock;
  const fp = await fingerprintRust(req.ownerDir);
  const inputs = rustInputFingerprint(req.ownerDir, "types", "normal");
  const kept = inputs
    ? await entry(req.root, "types", req.dirPrefix, {
      format: "rust-types-v5",
      fp: JSON.stringify(fp),
      inputs,
      skipFormat: String(skipFormat),
      skipAudit: String(skipAudit),
      auditRequired: String(auditRequired),
      hasDenyToml: String(hasDenyToml),
      frozen: String(frozen),
    })
    : undefined;
  if (kept && recall<boolean>(req.memory, kept)) {
    return {
      ok: true,
      summary: "Rust crate passes policy lint and cargo clippy",
      detail: "",
      cacheable: true,
    };
  }

  const targetFlags = [
    ...(hasOwner
      ? (isWorkspaceManifest(ownerManifest) ? ["--workspace"] : ["--manifest-path", ownerManifest])
      : ["--manifest-path", genManifest]),
    ...(useLocked ? ["--locked"] : []),
  ];

  const fmtArgs = !skipFormat && hasOwner
    ? resolveUserCargoFmtArgs(req.ownerDir, ownerManifest)
    : undefined;
  if (fmtArgs && !findRustBin("rustfmt")) {
    return {
      ok: false,
      summary: "rustfmt is not installed",
      detail: "Install rustfmt with `rustup component add rustfmt` or set `stages.format` to `\"skip\"`.",
      cacheable: false,
    };
  }
  const clippyConfDir = ensureClippyConfDir(req.root, req.ownerDir);
  const denyLibPrint = hasRustLibTarget(req.ownerDir, ownerManifest, hasOwner, hasGen);

  const [policyFailure, fmtRes, clippyFailure, auditFailure] = await Promise.all([
    policyLintStageFailure(req.ownerDir, "rust"),
    fmtArgs ? runCargoCommand(fmtArgs, req.ownerDir, undefined, req.memory.actionSignal) : Promise.resolve(undefined),
    runStrictCargoClippy({
      targetFlags,
      ownerDir: req.ownerDir,
      clippyConfDir,
      denyLibPrint,
      subject: "Rust crate",
      testSubject: "Rust tests",
      signal: req.memory.actionSignal,
    }),
    !skipAudit && hasCargoLock
      ? runRustAuditCheck(req.ownerDir, req.memory.actionSignal, {
        required: auditRequired,
        requireDeny: hasDenyToml,
      })
      : Promise.resolve(undefined),
  ]);

  if (policyFailure) return policyFailure;
  if (fmtRes && !fmtRes.ok) {
    return {
      ok: false,
      summary: "Rust crate failed cargo fmt --check",
      detail: fmtRes.output,
      cacheable: false,
    };
  }
  if (clippyFailure) return clippyFailure;
  if (auditFailure) return auditFailure;

  if (kept) store(req.memory, kept, true);
  return {
    ok: true,
    summary: "Rust crate passes policy lint and cargo clippy",
    detail: "",
    cacheable: true,
  };
}

function rustTestSubcommand(): string[] {
  return findRustBin("cargo-nextest") ? ["nextest", "run", "--no-tests=warn"] : ["test"];
}

async function testRustOwner(req: TestRequest): Promise<StageOutcome | undefined> {
  const { ownerManifest, genManifest, hasOwner, hasGen } = resolveRustManifests(req.ownerDir);
  const wantsProptest = req.owner.faces.proptest !== false;
  const hasGenProps = hasGen && wantsProptest && fs.existsSync(path.join(req.ownerDir, "gen", "tests", "properties.rs"));
  if (!hasOwner && !hasGenProps) return undefined;

  const frozen = Boolean(req.frozen);
  const hasCargoLock = hasOwner && fs.existsSync(path.join(req.ownerDir, "Cargo.lock"));
  if (frozen && hasOwner && !hasCargoLock) return missingFrozenCargoLockOutcome();
  const useLocked = frozen && hasCargoLock;
  const testEnv = buildRustTestEnv(req.mode);

  const fp = await fingerprintRust(req.ownerDir);
  const inputs = rustInputFingerprint(req.ownerDir, "tests", req.mode);
  const kept = !req.fresh && inputs
    ? await entry(req.root, "tests", req.dirPrefix, {
      format: "rust-tests-v5",
      fp: JSON.stringify(fp),
      inputs,
      mode: req.mode,
      proptest: String(wantsProptest),
      proptestCases: testEnv?.PROPTEST_CASES ?? "",
      frozen: String(frozen),
    })
    : undefined;
  if (kept && recall<boolean>(req.memory, kept)) {
    return { ok: true, summary: "Rust tests pass (cached)", detail: "", cacheable: true };
  }

  const subcmd = rustTestSubcommand();
  const isNextest = subcmd[0] === "nextest";
  const isWorkspace = hasOwner && isWorkspaceManifest(ownerManifest);
  const genIncludedInWorkspace = isWorkspace && isGenInWorkspace(req.ownerDir, ownerManifest);
  const hasDoctests = hasOwner && workspaceHasDoctests(req.ownerDir);

  if (hasOwner) {
    const args = isWorkspace ? [...subcmd, "--workspace"] : [...subcmd, "--manifest-path", ownerManifest];
    if (useLocked) args.push("--locked");
    if (!isNextest && !hasDoctests) {
      args.push("--all-targets");
    }
    appendRustWorkerArgs(args, isNextest, req.maxWorkers);
    const r = await runCargoCommand(args, req.ownerDir, testEnv, req.memory.actionSignal);
    if (!r.ok) {
      return { ok: false, summary: "Rust tests failed", detail: r.output, cacheable: false };
    }
    if (isNextest && hasDoctests) {
      const docArgs = isWorkspace ? ["test", "--workspace", "--doc"] : ["test", "--manifest-path", ownerManifest, "--doc"];
      if (useLocked) docArgs.push("--locked");
      appendRustWorkerArgs(docArgs, false, req.maxWorkers);
      const docRes = await runCargoCommand(docArgs, req.ownerDir, testEnv, req.memory.actionSignal);
      if (!docRes.ok) {
        return { ok: false, summary: "Rust doctests failed", detail: docRes.output, cacheable: false };
      }
    }
  }

  if (hasGenProps && !genIncludedInWorkspace) {
    const hasGenLock = fs.existsSync(path.join(req.ownerDir, "gen", "Cargo.lock"));
    if (frozen && !hasGenLock) return missingFrozenCargoLockOutcome("gen/Cargo.lock");
    const genArgs = [...subcmd, "--manifest-path", genManifest, ...(frozen && hasGenLock ? ["--locked"] : []), "--test", "properties"];
    appendRustWorkerArgs(genArgs, isNextest, req.maxWorkers);
    const propRes = await runCargoCommand(genArgs, req.ownerDir, testEnv, req.memory.actionSignal);
    if (!propRes.ok) {
      return { ok: false, summary: "Rust generated property tests failed", detail: propRes.output, cacheable: false };
    }
  }

  if (kept) store(req.memory, kept, true);
  return {
    ok: true,
    summary: `Rust tests pass${isNextest ? (hasDoctests ? " (nextest + doctests)" : " (nextest)") : ""}`,
    detail: "",
    cacheable: true,
  };
}

async function verifyRustOwner(req: VerifyRequest): Promise<StageOutcome | undefined> {
  const mode = req.owner.stages.verify;
  if (mode !== "kani" && mode !== "verus" && mode !== "audit") return undefined;

  const fp = await fingerprintRust(req.ownerDir);
  const inputs = rustInputFingerprint(req.ownerDir, "types", "normal");
  const kaniInvocations = mode === "kani" ? resolveKaniTargetInvocations(req.ownerDir) : undefined;
  const kept = inputs
    ? await entry(req.root, "action", `rust-verify:${req.dirPrefix}`, {
      format: `rust-verify-${mode}-v2`,
      fp: JSON.stringify(fp),
      inputs,
      ...(kaniInvocations ? { kaniTargets: kaniInvocations.map((i) => i.args.join(" ")).join(";") } : {}),
    }, false)
    : undefined;
  if (mode === "audit") {
    if (!fs.existsSync(path.join(req.ownerDir, "Cargo.lock"))) {
      return {
        ok: false,
        summary: "Cargo.lock is required for Rust advisory audit",
        detail: "Generate Cargo.lock before running `stages.verify = \"audit\"`.",
        cacheable: false,
      };
    }
    if (kept && recall<boolean>(req.memory, kept)) {
      return { ok: true, summary: "Rust advisories verified (cached)", detail: "", cacheable: true };
    }
    const failure = await runRustAuditCheck(req.ownerDir, req.memory.actionSignal, {
      required: true,
      requireDeny: fs.existsSync(path.join(req.ownerDir, "deny.toml")),
    });
    if (failure) return failure;
    if (kept) store(req.memory, kept, true);
    return { ok: true, summary: "Rust advisories verified", detail: "", cacheable: true };
  }
  const ownerManifest = path.join(req.ownerDir, "Cargo.toml");
  const kaniArgs = fs.existsSync(ownerManifest) && isWorkspaceManifest(ownerManifest) ? ["kani", "--workspace"] : ["kani"];
  return runKaniOrVerusVerify({ mode, req, kept, allowMissingLocally: false, kaniArgs, kaniInvocations });
}

export const rustTarget: TargetBackend = {
  id: "rust",
  label: "Rust",
  mode: "native-core",
  extensions: RUST_EXTENSIONS,
  manifestFiles: RUST_MANIFESTS,
  lockFiles: RUST_LOCKFILES,
  ignoreDirs: RUST_IGNORE_DIRS,
  emitOwner: emitRustOwner,
  replay: replayRustOwner,
  typecheck: typecheckRustOwner,
  runTests: testRustOwner,
  verify: verifyRustOwner,
  fingerprint: fingerprintRust,
  fastStamps: rustFastStamps,
  inputFingerprint: rustInputFingerprint,
  isTestFile: isRustTestFile,
};
