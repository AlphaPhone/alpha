#!/usr/bin/env node
// spec/app/image/index.md, "Story: Stage Alpha into an image"; spec/agent/index.md, "Story: Build the pack only from the pinned eliza"; spec/agent/index.md, "The launch names the pack's pinned workflow worker, and the agent refuses any other with its configuration code"
import { createHash } from "node:crypto";
import { execFileSync, spawnSync } from "node:child_process";
import { constants, copyFileSync, existsSync, lstatSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, renameSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { delimiter, dirname, join, relative, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import * as NodeServices from "@effect/platform-node/NodeServices";
import { generateAndroidHost, stageRuntimePayload } from "@elizaos/os";
import { packagedWorkflowWorker, pinBranchMembership, prepared } from "@repo/eliza-harness";
import { Effect, Layer } from "effect";
import { FetchHttpClient } from "effect/http";
import { androidPaths, coreUpdateManifestUrl, identity, production, signInCallbackPath, updateManifestUrl } from "../capacitor.config.ts";
import { releaseBlockedByLicences } from "../gen/app__image__licences.ts";
import { assertSafeZipEntry, buildTool, deployDisabled, keepGzipAssets } from "./apk-tools.ts";
import { reviewedFieldUpdater } from "./aosp.ts";
import { inventory as licenceInventory } from "./licences.ts";
import { localOcrAssets } from "./ocr-assets.ts";

export const app = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const root = resolve(app, "../..");
const android = join(app, androidPaths.project);
const artifacts = join(app, "artifacts");
const agentPack = join(root, "apps/agent");
const DEFAULT_FLAVOR = "launcher";
const speechTools = "cmake/3.22.1/bin";
const VALID_FLAVORS = new Set(["launcher", "core"]);
const abis = ["arm64-v8a", "x86_64"] as const;
const releaseAbis = ["arm64-v8a"] as const;
const voiceAssets = "assets/paradee-voice/v1/";
const nodeLicence = "assets/agent/notices/node/LICENSE";
const nodeLicenceBySource = new Map([
  ["a7f6204ff63b6a2cd274d48903285abb86ed53a99070e532d4c2fd787457d9e6", "8e603aa87c70d36e497004f0dec63111511cb61b7d65ace12e10ea791599286c"],
]);
const mockSwitches = ["ELIZA_DEV_ALLOW_TEST_MOCKS", "VITE_ELIZA_DEV_ALLOW_TEST_MOCKS", "ALPHA_FAKES", "ALPHA_PHONE", "SPEC_TESTS"];
const surfaceOverrides = ["VITE_ALPHA_SURFACE", "VITE_ALPHA_VIEW"];
const signingNames = ["ELIZAOS_KEYSTORE_PATH", "ELIZAOS_KEYSTORE_PASSWORD", "ELIZAOS_KEY_ALIAS", "ELIZAOS_KEY_PASSWORD"];
const TELEGRAM_API_ID_PATTERN = /^[1-9][0-9]*$/;
const TELEGRAM_API_HASH_PATTERN = /^[0-9a-fA-F]{32}$/;
const usage = "Usage: node scripts/android.ts <pin|inputs [--release]|pack [--without-telegram]|stage|web [--view-tasks]|serve PORT|host|build [--release] [--release-only] [--view-tasks] [--without-telegram] [--flavor launcher|core]|verify [--debug-only|--release-only] [--without-telegram] [--flavor launcher|core]|audit DIR>";

function resolveFlavor(explicit?: string, env: NodeJS.ProcessEnv = process.env): string {
  const candidate = (explicit ?? env.ALPHA_FLAVOR ?? DEFAULT_FLAVOR).trim();
  if (!VALID_FLAVORS.has(candidate)) {
    throw new Error(`Unsupported Android flavor "${candidate}" (expected launcher or core)`);
  }
  return candidate;
}
const JAVA_HOME_CANDIDATES = [
  "/opt/homebrew/opt/openjdk@21",
  "/usr/local/opt/openjdk@21",
  "/usr/lib/jvm/temurin-21-jdk-amd64",
  "/usr/lib/jvm/java-21-openjdk-amd64",
  "/usr/lib/jvm/java-21-openjdk",
];
const RELEASE_SIGNER_FILE = join(app, "aosp/signing/release-signer.json");
const SIGN_IN_OWNED_PREFIXES = ["/api/public/", "/api/v1/api-keys/"];
const publishedDelibes = {
  filename: "delibes-8m-eses.gguf",
  apk: "https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-phone-114.apk",
  apkBytes: 576_256_512,
  offset: 485_778_460,
  bytes: 31_275_328,
  sha256: "3b635dc24a8952254066daad77ff64aa08368a8b5a689abf4be05bdf2b0afe51",
};

const sha256 = (bytes: Uint8Array | string) => createHash("sha256").update(bytes).digest("hex");
const readJson = (file: string): unknown => JSON.parse(readFileSync(file, "utf8"));
const record = (value: unknown): Record<string, unknown> => typeof value === "object" && value !== null && !Array.isArray(value) ? value as Record<string, unknown> : {};
const writeJson = (file: string, value: unknown) => {
  mkdirSync(dirname(file), { recursive: true });
  writeFileSync(file, `${JSON.stringify(value, null, 2)}\n`);
};
const git = (cwd: string, ...args: string[]) => execFileSync("git", args, { cwd, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }).trim();

function defaultJavaHome(): string {
  for (const candidate of JAVA_HOME_CANDIDATES) {
    if (existsSync(join(candidate, "bin/java"))) return candidate;
  }
  return JAVA_HOME_CANDIDATES[JAVA_HOME_CANDIDATES.length - 1] ?? "/usr/lib/jvm/java-21-openjdk";
}

function unexpectedDirtyLines(cwd: string, ignoredUntracked: RegExp): string[] {
  const status = git(cwd, "status", "--porcelain");
  if (status === "") return [];
  return status.split(/\r?\n/).filter((line) => line !== "" && !ignoredUntracked.test(line));
}

function releaseSignerMeta(): { readonly signerSha256: string; readonly versionCode: number } {
  const data = record(readJson(RELEASE_SIGNER_FILE));
  const signerSha256 = typeof data.signerSha256 === "string" ? data.signerSha256 : "";
  const versionCode = typeof data.versionCode === "number" && Number.isSafeInteger(data.versionCode) && data.versionCode > 0 ? data.versionCode : 121;
  return { signerSha256, versionCode };
}

/** The environment every build step runs in: integrated launcher surface, never test mocks, Java and the Android SDK found. */
export function environment(base: NodeJS.ProcessEnv = process.env): NodeJS.ProcessEnv {
  const env: NodeJS.ProcessEnv = { ...base };
  for (const name of [...mockSwitches, ...surfaceOverrides]) delete env[name];
  if ((env.ELIZAOS_VERSION_CODE ?? "").trim() === "" && (base.ALPHA_VERSION_CODE ?? "").trim() !== "") {
    env.ELIZAOS_VERSION_CODE = base.ALPHA_VERSION_CODE?.trim();
  }
  env.ANDROID_HOME = base.ANDROID_HOME ?? base.ANDROID_SDK_ROOT ?? join(process.env.HOME ?? "", "Android/Sdk");
  const bin = join(env.ANDROID_HOME, speechTools);
  const search = base.PATH ? base.PATH.split(delimiter) : [];
  env.PATH = [bin, ...search.filter((entry) => entry !== bin)].join(delimiter);
  env.JAVA_HOME = base.JAVA_HOME ?? defaultJavaHome();
  env.ANDROID_USER_HOME = join(android, ".android-user");
  return env;
}

function run(command: string, args: readonly string[], options: { cwd?: string; env?: NodeJS.ProcessEnv } = {}) {
  const result = spawnSync(command, [...args], { cwd: options.cwd ?? app, env: options.env ?? environment(), stdio: "inherit" });
  if (result.error) throw result.error;
  if (result.status !== 0) throw new Error(`${command} ${args.join(" ")} exited with ${result.status ?? result.signal}`);
}

const platform = Layer.mergeAll(NodeServices.layer, FetchHttpClient.layer);
type PlatformServices = Layer.Success<typeof platform>;
const runEffect = <A, E>(program: Effect.Effect<A, E, PlatformServices>): Promise<A> =>
  Effect.runPromise(Effect.provide(program, platform));

interface Problem { readonly input: string; readonly problem: string; readonly fix: string }

/** eliza.lock.json pins a commit of eliza's develop line, built and linked as `.eliza`, with no edit in its source. */
export function pinProblems(): Problem[] {
  const lock = record(readJson(join(root, "eliza.lock.json")));
  const commit = typeof lock.commit === "string" ? lock.commit : "";
  const problems: Problem[] = [];
  if (lock.branch !== "develop") problems.push({ input: "eliza.lock.json", problem: `branch is ${String(lock.branch)}, not develop`, fix: "Pin a reviewed commit of eliza develop" });
  let checkout: string;
  try {
    checkout = prepared().root;
  } catch (refused) {
    return [...problems, { input: ".eliza", problem: refused instanceof Error ? refused.message : String(refused), fix: "pnpm eliza" }];
  }
  const head = git(checkout, "rev-parse", "HEAD");
  if (head !== commit) problems.push({ input: ".eliza", problem: `the checkout is at ${head}, the lock pins ${commit}`, fix: "pnpm eliza" });
  if (unexpectedDirtyLines(checkout, /^\?\? (?:\.alpha\/|.*\/\.cxx\/)/).length > 0) {
    problems.push({ input: ".eliza", problem: "the pinned checkout has edits or untracked files", fix: "Never edit the pinned checkout; land the change upstream and repin" });
  }
  const membership = pinBranchMembership({ root: checkout, commit });
  if (membership === "absent") problems.push({ input: "eliza.lock.json", problem: `${commit} is not on eliza's upstream develop`, fix: "Pin a reviewed commit reached by eliza develop" });
  if (membership === "unavailable") problems.push({ input: "eliza.lock.json", problem: `Cannot verify the upstream develop history for ${commit}`, fix: "Restore access to the upstream in eliza.lock.json and retry" });
  return problems;
}

/** What is missing, half-configured or malformed in the build's Telegram registration, matching release.yml; a build for a phone (`required`) must carry it. */
export function telegramRegistrationProblem(env: NodeJS.ProcessEnv = environment(), required = false): Problem | undefined {
  const id = (env.TELEGRAM_API_ID ?? "").trim();
  const hash = (env.TELEGRAM_API_HASH ?? "").trim();
  if (id === "" && hash === "") {
    return required ? {
      input: "Telegram registration",
      problem: "TELEGRAM_API_ID and TELEGRAM_API_HASH are unset; a phone build without them ships with Telegram sign-in disabled",
      fix: "Set TELEGRAM_API_ID and TELEGRAM_API_HASH as release.yml does, or pass --without-telegram for a build no phone installs",
    } : undefined;
  }
  if (id === "" || hash === "") {
    const missing = id === "" ? "TELEGRAM_API_ID" : "TELEGRAM_API_HASH";
    const present = id === "" ? "TELEGRAM_API_HASH" : "TELEGRAM_API_ID";
    return {
      input: "Telegram registration",
      problem: `${present} is set without ${missing}; Telegram sign-in will be dropped from the agent pack`,
      fix: "Set both TELEGRAM_API_ID (positive integer) and TELEGRAM_API_HASH (32 hex characters), or unset both",
    };
  }
  if (!TELEGRAM_API_ID_PATTERN.test(id) || !TELEGRAM_API_HASH_PATTERN.test(hash)) {
    return {
      input: "Telegram registration",
      problem: "TELEGRAM_API_ID must be a positive integer and TELEGRAM_API_HASH must be 32 hex characters",
      fix: "Set a valid TELEGRAM_API_ID and TELEGRAM_API_HASH, or unset both",
    };
  }
  return undefined;
}

const telegramRegistered = /\[\s*"TELEGRAM_API_ID"\s*,\s*"[1-9][0-9]*"\s*,\s*false\s*\]\s*,\s*\[\s*"TELEGRAM_API_HASH"\s*,\s*"[0-9a-fA-F]{32}"\s*,\s*true\s*\]/;

/** Whether a built agent entry (`agent.mjs`) hands Telegram's module the build's registration. */
export function carriesTelegramRegistration(agentEntry: string): boolean {
  return telegramRegistered.test(agentEntry);
}

/** Loud warning when neither Telegram registration variable is set, so local builds cannot drop Telegram sign-in silently. */
export function telegramRegistrationWarning(env: NodeJS.ProcessEnv = environment()): string | undefined {
  const id = (env.TELEGRAM_API_ID ?? "").trim();
  const hash = (env.TELEGRAM_API_HASH ?? "").trim();
  if (id !== "" || hash !== "") return undefined;
  return "WARNING Telegram registration: TELEGRAM_API_ID and TELEGRAM_API_HASH are unset; this build will ship with Telegram sign-in disabled. Set both before building if you want Telegram sign-in.";
}

function warnTelegramRegistration(env: NodeJS.ProcessEnv): void {
  const warning = telegramRegistrationWarning(env);
  if (warning !== undefined) process.stderr.write(`${warning}\n`);
}

/** Everything the APK build needs before Gradle runs, with the command that supplies what is missing. */
export function inputProblems(env: NodeJS.ProcessEnv = environment(), telegramRequired = false): Problem[] {
  const problems = pinProblems();
  const sdk = env.ANDROID_HOME ?? "";
  if (!existsSync(join(env.JAVA_HOME ?? "", "bin/java"))) problems.push({ input: "JDK 21", problem: `no java under JAVA_HOME ${env.JAVA_HOME}`, fix: "Set JAVA_HOME to a JDK 21" });
  for (const tool of ["build-tools/36.0.0/apksigner", "build-tools/36.0.0/aapt", "build-tools/36.0.0/zipalign", "platforms/android-36/android.jar"])
    if (!existsSync(join(sdk, tool))) problems.push({ input: "Android SDK", problem: `${tool} is missing under ${sdk}`, fix: "sdkmanager 'build-tools;36.0.0' 'platforms;android-36'" });
  if (!existsSync(join(sdk, "ndk/28.2.13676358/source.properties")) || ["cmake", "ninja"].some((tool) => !existsSync(join(sdk, speechTools, tool))))
    problems.push({ input: "Local speech toolchain", problem: "the pinned NDK, CMake or Ninja is missing", fix: "sdkmanager 'ndk;28.2.13676358' 'cmake;3.22.1'" });
  if (env.ELIZA_INFERENCE_ENGINE_DIR && !existsSync(join(env.ELIZA_INFERENCE_ENGINE_DIR, "tools/omnivoice/CMakeLists.txt")))
    problems.push({ input: "Local speech engine", problem: "the supplied engine checkout does not exist", fix: "Unset ELIZA_INFERENCE_ENGINE_DIR or point it at the engine in .eliza/packages/os/android/local-inference/engine.lock.json" });
  const set = signingNames.filter((name) => (env[name] ?? "").trim() !== "");
  if (set.length > 0 && set.length < signingNames.length) problems.push({ input: "release signing", problem: `only ${set.join(", ")} are set`, fix: `Set all of ${signingNames.join(", ")} or none` });
  const telegram = telegramRegistrationProblem(env, telegramRequired);
  if (telegram !== undefined) problems.push(telegram);
  return problems;
}

function refuseOn(problems: readonly Problem[]) {
  if (problems.length === 0) return;
  for (const { input, problem, fix } of problems) process.stderr.write(`MISSING ${input}: ${problem}. Run: ${fix}\n`);
  process.exitCode = 2;
  throw new Error(`${problems.length} Android build input(s) missing`);
}

function voiceDirectory() {
  return join(android, ".cache", "voice", prepared().commit);
}

function voiceRecord(directory: string) {
  const at = prepared();
  const module = join(at.root, "packages/os/android/local-inference");
  const expectedEngine = record(record(readJson(join(module, "engine.lock.json"))).engine).commit;
  const receipt = record(readJson(join(directory, "build-record.json")));
  if (receipt.sourceCommit !== at.commit || receipt.nativeCommit !== expectedEngine || !Array.isArray(receipt.files)) {
    throw new Error("The local speech build receipt differs from the pinned Eliza source and engine");
  }
  return receipt.files.map(record);
}

/** Seed Eliza's cache with the verified, uncompressed Delibes model member in Alpha v114. */
async function verifiedDelibesCache(module: string): Promise<string | undefined> {
  const pin = record(record(readJson(join(module, "inputs.json"))).spanish);
  const model = publishedDelibes;
  if (pin.enabled !== true || pin.path !== `tts/paradee/${model.filename}` || pin.bytes !== model.bytes || pin.sha256 !== model.sha256) return undefined;

  const cache = join(android, ".cache", "voice-models", model.sha256);
  const target = join(cache, model.filename);
  const cached = lstatSync(target, { throwIfNoEntry: false });
  if (cached?.isFile() && cached.size === model.bytes && sha256(readFileSync(target)) === model.sha256) return cache;

  const range = `${model.offset}-${model.offset + model.bytes - 1}`;
  const response = await fetch(model.apk, {
    headers: { Range: `bytes=${range}`, "Accept-Encoding": "identity" },
    signal: AbortSignal.timeout(90_000),
  });
  const body = response.body;
  if (response.status !== 206 || response.headers.get("content-range") !== `bytes ${range}/${model.apkBytes}` || body === null) {
    await body?.cancel();
    throw new Error("Alpha v114 did not return the exact Delibes model byte range");
  }
  const bytes = new Uint8Array(model.bytes);
  let downloaded = 0;
  const reader = body.getReader();
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      if (value.byteLength > bytes.byteLength - downloaded) throw new Error("The Delibes model exceeded its pinned size");
      bytes.set(value, downloaded);
      downloaded += value.byteLength;
    }
  } finally {
    await reader.cancel().catch(() => undefined);
    reader.releaseLock();
  }
  if (downloaded !== model.bytes || sha256(bytes) !== model.sha256) throw new Error("The Delibes model does not match its pinned size and SHA-256");

  mkdirSync(cache, { recursive: true });
  const temporary = mkdtempSync(join(cache, ".partial-"));
  try {
    const pending = join(temporary, "model");
    writeFileSync(pending, bytes);
    renameSync(pending, target);
  } finally {
    rmSync(temporary, { recursive: true, force: true });
  }
  return cache;
}

async function stageVoice(env: NodeJS.ProcessEnv) {
  const at = prepared();
  const module = join(at.root, "packages/os/android/local-inference");
  const engineLock = record(record(readJson(join(module, "engine.lock.json"))).engine);
  const expectedEngine = String(engineLock.commit);
  const engine = resolve(env.ELIZA_INFERENCE_ENGINE_DIR ?? join(android, ".cache", "voice-engine", expectedEngine));
  if (!env.ELIZA_INFERENCE_ENGINE_DIR && !existsSync(join(engine, "tools/omnivoice/CMakeLists.txt"))) {
    mkdirSync(engine, { recursive: true });
    run("git", ["init", "--quiet", engine], { env });
    run("git", ["fetch", "--no-tags", "--depth=1", String(engineLock.repository), expectedEngine], { cwd: engine, env });
    run("git", ["checkout", "--detach", expectedEngine], { cwd: engine, env });
  }
  if (git(engine, "rev-parse", "HEAD") !== expectedEngine || unexpectedDirtyLines(engine, /^\?\? (?:build\/|.*\.cxx\/)/).length > 0) {
    throw new Error("Local speech needs the clean engine revision recorded in Eliza's engine.lock.json");
  }
  const directory = voiceDirectory();
  if (!existsSync(join(directory, "build-record.json"))) {
    const modelCache = await verifiedDelibesCache(module);
    run(process.execPath, [
      join(module, "scripts/build-native.ts"), "--workspace", join(android, ".cache", "voice-work", expectedEngine), "--out", directory,
      ...(modelCache === undefined ? [] : ["--model-cache", modelCache]),
    ], { env: { ...env, ELIZA_INFERENCE_ENGINE_DIR: engine } });
  }
  voiceRecord(directory);
  return { engine, directory };
}

/** Alpha's agent pack (apps/agent), built from the pinned eliza for the production cloud. */
export function buildPack(env: NodeJS.ProcessEnv = environment(), telegramRequired = false) {
  const telegram = telegramRegistrationProblem(env, telegramRequired);
  if (telegram !== undefined) refuseOn([telegram]);
  run(process.execPath, [join(root, "vibestack/spec.ts"), "tasks", "@repo/agent#build"], { cwd: root, env });
}

const packBundle = () => join(agentPack, "dist/bundle");
const packHost = () => join(agentPack, "dist/host");

/** The exact workflow worker carried in the built agent pack. */
async function workflowWorker() {
  const { runtimeDir, executable } = await packagedWorkflowWorker();
  return { dir: runtimeDir, executable };
}

const nodeLock = () => record(readJson(join(prepared().root, "packages/os/aosp/runtime/node.lock.json")));

/** Cache only complete archives from the pinned GETs. The SDK checks both the archive and the extracted library. */
export function runtimeArchiveFetch(entries: unknown, cache: string, download = globalThis.fetch): typeof globalThis.fetch {
  const pins = new Map<string, string>();
  for (const entry of Array.isArray(entries) ? entries.map(record) : []) {
    const { url, archiveSha256 } = entry;
    if (typeof url === "string" && typeof archiveSha256 === "string" && /^[a-f0-9]{64}$/.test(archiveSha256)) {
      pins.set(url, archiveSha256);
    }
  }
  return async (input, init) => {
    const url = typeof input === "string" ? input : input instanceof URL ? input.href : undefined;
    const digest = init?.method === "GET" && url !== undefined ? pins.get(url) : undefined;
    if (!digest) return download(input, init);
    init?.signal?.throwIfAborted();
    const target = join(cache, digest);
    if (lstatSync(target, { throwIfNoEntry: false })?.isFile()) {
      const saved = readFileSync(target);
      if (sha256(saved) === digest) return new Response(saved);
    }
    const response = await download(input, init);
    if (response.status !== 200) return response;
    const bytes = new Uint8Array(await response.arrayBuffer());
    if (sha256(bytes) === digest) {
      mkdirSync(cache, { recursive: true });
      const temporary = mkdtempSync(join(cache, ".partial-"));
      try {
        const pending = join(temporary, "archive");
        writeFileSync(pending, bytes);
        renameSync(pending, target);
      } finally {
        rmSync(temporary, { recursive: true, force: true });
      }
    }
    return new Response(bytes);
  };
}

/** The staged runtime payload: libeliza_node.so per ABI, agent.mjs, its manifest and inventory, for the bundle the pack built. */
export async function stageRuntime(targetAbis: readonly (typeof abis)[number][] = abis): Promise<string> {
  const bundle = packBundle();
  const entry = join(bundle, "agent.mjs");
  const manifestFile = join(bundle, "manifest.json");
  if (!existsSync(entry) || !existsSync(manifestFile)) throw new Error("The agent pack is not built: node scripts/android.ts pack");
  const worker = await workflowWorker();
  const workerManifest = readFileSync(join(worker.dir, "manifest.json"));
  const digest = createHash("sha256")
    .update(prepared().commit)
    .update("\0")
    .update(targetAbis.join(","))
    .update("\0")
    .update(readFileSync(entry))
    .update("\0")
    .update(readFileSync(manifestFile))
    .update("\0")
    .update(worker.executable)
    .update("\0")
    .update(workerManifest)
    .digest("hex")
    .slice(0, 16);
  const runtimes = join(android, "runtime");
  const output = join(runtimes, digest);
  if (!existsSync(join(output, "android/app/src/main/assets/agent/inventory.json"))) {
    rmSync(output, { recursive: true, force: true });
    try {
      const archives = runtimeArchiveFetch(nodeLock().entries, join(android, ".cache", "node-archives"));
      const payload = stageRuntimePayload({ abi: [...targetAbis], bundleDir: bundle, workflowWorker: worker, output });
      await runEffect(Effect.provideService(payload, FetchHttpClient.Fetch, archives));
    } catch (cause) {
      const failure = record(cause);
      if (failure._tag !== "PayloadRefused" || typeof failure.reason !== "string") throw cause;
      const subject = typeof failure.subject === "string" && failure.subject !== "" ? ` (${failure.subject})` : "";
      throw new Error(`Android runtime payload refused: ${failure.reason}${subject}`, { cause });
    }
  }
  const data = join(android, "agent");
  mkdirSync(data, { recursive: true });
  for (const file of ["host.json", "character.json", "policy.json"]) copyFileSync(join(packHost(), file), join(data, file));
  return output;
}

/** How the launcher shows its apps: all in its one page, or each in a task of its own that Recents lists. */
export type LauncherMode = "integrated" | "tasks";

/** Serves the page a launcher APK builds, as Vite's development server with hot replacement, for a debug Alpha that `pnpm cli device serve` pointed at `port`. */
export function serveWeb(port: number) {
  run("pnpm", ["exec", "vite", "--mode", "android", "--host", "127.0.0.1", "--port", String(port), "--strictPort"], {
    env: { ...environment(), VITE_ALPHA_SURFACE: "", VITE_ALPHA_VIEW: "" },
  });
}

/** The page, built with the test mocks off for the launcher's `mode`, and the record that says so. */
export function buildWeb(mode: LauncherMode = "integrated") {
  run("pnpm", ["run", "build", "--mode", "android", "--outDir", androidPaths.web, "--emptyOutDir"], {
    env: { ...environment(), NODE_ENV: "production", VITE_ALPHA_SURFACE: mode === "tasks" ? "launcher" : "", VITE_ALPHA_VIEW: "" },
  });
  writeJson(join(app, androidPaths.web, "build-flags.json"), { testMocks: false, launcher: mode });
}

const REQUIRED_DIRECTIVES: readonly (readonly [string, readonly string[]])[] = [
  ["default-src", ["'self'"]],
  ["script-src", ["'self'", "'wasm-unsafe-eval'"]],
  ["object-src", ["'none'"]],
  ["base-uri", ["'none'"]],
];
const DEVELOPMENT_TEXT = [
  "10.0.2.2", "127.0.0.1:", "http://localhost:", "ALPHA_FAKES", "/test/fakes/", "/__control/",
  "api-staging.eliza.app", "cloud-staging.eliza.app", "staging.eliza.app", "staging.alphacompute.cc",
  "api-staging.alphaphone.dev", "cloud-staging.alphaphone.dev",
  "xoxp-alpha-team-owner-initial", "xoxp-design-guild-owner-initial", "tg-sess-initial-owner",
  "Maya Chen", "Ben Ortiz", "Harbour Cafe", "Harbour Gallery",
];
const TEST_ONLY_PATH = /(?:^|\/)(?:fixtures?(?:[.-][^/]*)?\.(?:js|mjs|css|json)|[^/]+\.meta(?:[.-][^/]*)?\.js|[^/]+\.stories(?:[.-][^/]*)?\.js|storybook-static\/|mockServiceWorker\.js$)/i;
const ENGINE_PATH = /\.(?:onnx|ort|gguf|tflite|safetensors|pte)$|onnxruntime|ort-wasm|sherpa|k2fsa/i;
const TEXT_FILE = /\.(?:html?|js|mjs|cjs|css|json|txt|svg|xml|webmanifest)$/i;
const REQUIRED_INTEGRATED_MOUNTS = ["view:Telegram", "view:Slack", "view:Wallet"] as const;

function parseCsp(policy: string): Map<string, readonly string[]> {
  const directives = new Map<string, readonly string[]>();
  for (const part of policy.split(";")) {
    const tokens = part.trim().split(/\s+/).filter(Boolean);
    const name = tokens[0]?.toLowerCase();
    if (name !== undefined && !directives.has(name)) directives.set(name, tokens.slice(1));
  }
  return directives;
}

function scanDirectoryEntries(directory: string): { readonly files: string[]; readonly symlinks: string[] } {
  const files: string[] = [];
  const symlinks: string[] = [];
  for (const name of readdirSync(directory, { recursive: true, encoding: "utf8" })) {
    const normalized = name.split("\\").join("/");
    const stat = lstatSync(join(directory, name));
    if (stat.isSymbolicLink()) symlinks.push(normalized);
    else if (stat.isFile()) files.push(normalized);
  }
  return { files, symlinks };
}

/** What in a built page shows a mock, fixture or developer surface: the production bundle audit. */
export function auditBundle(directory: string): string[] {
  if (!existsSync(join(directory, "index.html"))) return [`${directory} holds no index.html`];
  const findings: string[] = [];
  const flags = existsSync(join(directory, "build-flags.json")) ? record(readJson(join(directory, "build-flags.json"))) : undefined;
  if (flags?.testMocks !== false) findings.push("build-flags.json does not record testMocks:false");
  const html = readFileSync(join(directory, "index.html"), "utf8");
  const policy = /<meta\s+http-equiv="Content-Security-Policy"\s+content="([^"]*)"/i.exec(html)?.[1]?.replaceAll("&#39;", "'");
  if (policy === undefined) findings.push("index.html carries no Content-Security-Policy");
  else {
    const parsed = parseCsp(policy);
    for (const [name, requiredTokens] of REQUIRED_DIRECTIVES) {
      const tokens = parsed.get(name);
      if (tokens === undefined || requiredTokens.some((token) => !tokens.includes(token))) {
        findings.push(`the Content-Security-Policy lacks ${name} ${requiredTokens.join(" ")}`);
      }
    }
    for (const [name, tokens] of parsed) {
      if (tokens.includes("'unsafe-eval'")) findings.push(`the Content-Security-Policy allows 'unsafe-eval' in ${name}`);
    }
    if (parsed.get("script-src")?.includes("'unsafe-inline'") === true) {
      findings.push("the Content-Security-Policy allows 'unsafe-inline' in script-src");
    }
  }
  for (const [name, expected] of localOcrAssets()) {
    const location = join(directory, "ocr", name);
    const stat = lstatSync(location, { throwIfNoEntry: false });
    if (stat === undefined || !stat.isFile() || !readFileSync(location).equals(expected.bytes)) {
      findings.push(`ocr/${name}: missing or differs from the locked OCR dependency`);
    }
  }
  const terms = join(directory, "ocr/tessdata-LICENSE.txt");
  const termsStat = lstatSync(terms, { throwIfNoEntry: false });
  if (termsStat === undefined || !termsStat.isFile() || !readFileSync(terms).equals(readFileSync(join(app, "public/ocr/tessdata-LICENSE.txt")))) {
    findings.push("ocr/tessdata-LICENSE.txt: missing or differs from the packaged training data license");
  }
  const { files, symlinks } = scanDirectoryEntries(directory);
  const foundMounts = new Set<string>();
  for (const symlink of symlinks) findings.push(`${symlink}: symbolic link in production bundle`);
  for (const file of files) {
    if (file.endsWith(".map")) findings.push(`${file}: source map`);
    if (TEST_ONLY_PATH.test(file)) findings.push(`${file}: test-only module`);
    if (ENGINE_PATH.test(file)) findings.push(`${file}: on-device inference engine or model`);
    if (!TEXT_FILE.test(file)) continue;
    const text = readFileSync(join(directory, file), "utf8");
    if (/\.(?:js|mjs|cjs)$/i.test(file)) {
      for (const mount of REQUIRED_INTEGRATED_MOUNTS) if (text.includes(mount)) foundMounts.add(mount);
    }
    for (const marker of DEVELOPMENT_TEXT) if (text.includes(marker)) findings.push(`${file}: ${marker}`);
    if (/xoxb-[A-Za-z0-9]/.test(text)) findings.push(`${file}: Slack bot token literal`);
  }
  for (const mount of REQUIRED_INTEGRATED_MOUNTS) {
    if (!foundMounts.has(mount)) findings.push(`integrated launcher bundle lacks ${mount}`);
  }
  return findings;
}

/** android/host.json with this checkout's identity, cloud and App Link host. */
export function hostProfile(flavor = DEFAULT_FLAVOR) {
  const manifestUrl = resolveFlavor(flavor) === "core" ? coreUpdateManifestUrl : updateManifestUrl;
  const profile = record(readJson(join(android, "host.json")));
  const placeholders = record(profile.manifestPlaceholders);
  const fields: readonly unknown[] = Array.isArray(profile.buildConfigFields) ? (profile.buildConfigFields as readonly unknown[]) : [];
  const computed = [
    { name: "CLOUD_API_ORIGIN", type: "String", value: production.cloud },
    { name: "CLOUD_APP_LINK_HOST", type: "String", value: production.appLinkHost },
    { name: "ALPHA_UPDATE_MANIFEST_URL", type: "String", value: manifestUrl },
  ];
  return {
    ...profile,
    manifestPlaceholders: { ...placeholders, appLinkHost: production.appLinkHost, signInCallbackPath, alphaUpdateChannel: "public", alphaUpdateManifestSha256: `sha256:${sha256(manifestUrl)}` },
    buildConfigFields: [...fields.filter((field) => !computed.some((own) => own.name === record(field).name)), ...computed],
  };
}

const MARKER = ".eliza-consumer-host.json";

export function retirePreviousRuntimes(runtimes: string, active: string) {
  if (dirname(active) !== runtimes || !existsSync(join(active, "android/app/src/main/assets/agent/inventory.json"))) return;
  for (const entry of readdirSync(runtimes, { withFileTypes: true })) {
    if (!entry.isDirectory() || !/^[0-9a-f]{16}$/.test(entry.name)) continue;
    const directory = join(runtimes, entry.name);
    if (directory !== active) rmSync(directory, { recursive: true, force: true });
  }
}

/** Writes the Gradle host eliza's generator owns beside Alpha's authored sources in android/. */
export async function generateHost(runtime: string, flavor = DEFAULT_FLAVOR) {
  const marker = join(android, MARKER);
  if (!existsSync(marker)) writeJson(marker, { schema: 2, output: androidPaths.project, appId: identity.appId, files: [] });
  const version = String(record(readJson(join(app, "package.json"))).version);
  const envCode = Number(process.env.ELIZAOS_VERSION_CODE ?? process.env.ALPHA_VERSION_CODE ?? "");
  const versionCode = Number.isSafeInteger(envCode) && envCode > 0 ? envCode : releaseSignerMeta().versionCode;
  const host = await runEffect(generateAndroidHost({
    consumerRoot: app,
    dependencyRoot: join(app, "node_modules"),
    output: android,
    identity: { appId: identity.appId, appName: identity.appName, version, versionCode },
    profile: hostProfile(flavor),
    runtime,
  })).catch((cause: unknown) => {
    const failure = record(cause);
    if (failure._tag !== "HostInputRefused" || typeof failure.reason !== "string") throw cause;
    const subject = typeof failure.place === "string" ? ` (${failure.place})` : "";
    throw new Error(`Android host input refused${subject}: ${failure.reason}`, { cause });
  });
  writeJson(join(android, "app/src/main/assets/capacitor.plugins.json"), []);
  retirePreviousRuntimes(join(android, "runtime"), runtime);
  return host;
}

interface BuildConsumer {
  buildAndroidConsumer(options: Record<string, unknown>): { files: readonly string[] };
}

const consumerModule: string = "@elizaos/os/android/build-consumer.mjs";

interface ReleaseOnlyBuildOptions {
  readonly root: string;
  readonly project: string;
  readonly output: string;
  readonly variant: string;
  readonly environment: NodeJS.ProcessEnv;
  readonly metadata: Record<string, unknown>;
  readonly prepareSteps: readonly (
    | { readonly command: string; readonly args: readonly string[] }
    | (() => void)
  )[];
  readonly verifyCommand: { readonly command: string; readonly args: readonly string[] };
  readonly runCommand?: (command: string, args: readonly string[], options: { cwd?: string; env?: NodeJS.ProcessEnv }) => void;
}

/** Gradle argv for `--release-only`: assembles only the `arm64-v8a` release APK and skips `lintVital` (verified in CI). */
export function releaseOnlyGradleArgs(flavor: string): readonly string[] {
  const variant = resolveFlavor(flavor);
  const capitalized = `${variant[0]?.toUpperCase() ?? ""}${variant.slice(1)}`;
  return [
    "--no-daemon",
    "-PelizaSpeechBridgeCapacitor=true",
    `-PelizaParadeeAbis=${releaseAbis.join(",")}`,
    `:app:assemble${capitalized}Release`,
    "-x",
    `:app:lintVital${capitalized}Release`,
  ];
}

/** Runs a release-only Gradle build with the same isolated staging, signing, build-config, and verification guarantees as `buildAndroidConsumer`. */
export function buildReleaseOnlyConsumer({
  root: consumerRoot,
  project,
  output,
  variant,
  environment: buildEnv,
  metadata,
  prepareSteps,
  verifyCommand,
  runCommand = run,
}: ReleaseOnlyBuildOptions): { readonly files: readonly string[] } {
  const resolvedVariant = resolveFlavor(variant, buildEnv);
  const projectDirectory = join(consumerRoot, project);
  const outputs = join(projectDirectory, "app/build/outputs");
  const outputDirectory = join(consumerRoot, output);
  const signingRequested = signingNames.every((name) => typeof buildEnv[name] === "string" && buildEnv[name].trim() !== "");
  for (const step of prepareSteps) {
    if (typeof step === "function") step();
    else runCommand(step.command, step.args, { cwd: consumerRoot, env: buildEnv });
  }
  rmSync(join(outputs, "apk", resolvedVariant, "release"), { recursive: true, force: true });
  rmSync(join(outputs, "mapping", `${resolvedVariant}Release`), { recursive: true, force: true });
  rmSync(join(outputDirectory, "mapping"), { recursive: true, force: true });
  rmSync(join(outputDirectory, "instrumentation"), { recursive: true, force: true });
  rmSync(join(outputDirectory, `${resolvedVariant}-debug.apk`), { force: true });
  const manifest = join(outputDirectory, "apk-manifest.json");
  rmSync(manifest, { force: true });
  runCommand("./gradlew", releaseOnlyGradleArgs(resolvedVariant), { cwd: projectDirectory, env: buildEnv });
  const releaseDirectory = join(outputs, "apk", resolvedVariant, "release");
  const signed = existsSync(join(releaseDirectory, `app-${resolvedVariant}-release.apk`));
  if (signingRequested && !signed) {
    throw new Error(`${signingNames.join(", ")} are set but Gradle produced an unsigned ${resolvedVariant} release`);
  }
  const apkName = `${resolvedVariant}-release${signed ? "" : "-unsigned"}.apk`;
  const apkSource = join(releaseDirectory, `app-${apkName}`);
  if (!existsSync(apkSource) || !lstatSync(apkSource).isFile()) {
    throw new Error("Android APK output is not a file");
  }
  mkdirSync(outputDirectory, { recursive: true });
  const recordFile = join(outputDirectory, "build-config.json");
  rmSync(recordFile, { force: true });
  rmSync(join(outputDirectory, `${resolvedVariant}-release${signed ? "-unsigned" : ""}.apk`), { force: true });
  const apkTarget = join(outputDirectory, apkName);
  rmSync(apkTarget, { force: true });
  copyFileSync(apkSource, apkTarget, constants.COPYFILE_FICLONE);
  const mappingSource = join(outputs, "mapping", `${resolvedVariant}Release`, "mapping.txt");
  if (existsSync(mappingSource)) {
    mkdirSync(join(outputDirectory, "mapping"), { recursive: true });
    const mappingTarget = join(outputDirectory, "mapping", `${resolvedVariant}-release-mapping.txt`);
    rmSync(mappingTarget, { force: true });
    copyFileSync(mappingSource, mappingTarget, constants.COPYFILE_FICLONE);
  }
  const pendingRecord = join(outputDirectory, ".build-config.json.pending");
  writeFileSync(pendingRecord, `${JSON.stringify(metadata, null, 2)}\n`);
  renameSync(pendingRecord, recordFile);
  rmSync(manifest, { force: true });
  runCommand(verifyCommand.command, verifyCommand.args, { cwd: consumerRoot, env: buildEnv });
  if (!existsSync(manifest) || !lstatSync(manifest).isFile()) {
    throw new Error("Android verification manifest is missing");
  }
  return { files: [apkTarget] };
}

/** Both distributions of the launcher, or with `releaseOnly` only the verified `arm64-v8a` release APK and its mapping, carrying Telegram's registration unless `withoutTelegram`. */
export async function build(
  release: boolean,
  flavor?: string,
  mode: LauncherMode = "integrated",
  withoutTelegram = false,
  options: { readonly releaseOnly?: boolean } = {},
) {
  const releaseOnly = options.releaseOnly === true;
  if (releaseOnly && !release) throw new Error("--release-only requires a release build");
  const env = environment();
  const variant = resolveFlavor(flavor, env);
  const telegramRequired = release && !withoutTelegram;
  refuseOn(inputProblems(env, telegramRequired));
  warnTelegramRegistration(env);
  run(process.execPath, [join(app, "scripts/licences.ts")], { env });
  const voice = await stageVoice(env);
  buildPack(env, telegramRequired);
  const runtime = await stageRuntime(releaseOnly ? releaseAbis : abis);
  buildWeb(mode);
  const findings = auditBundle(join(app, androidPaths.web));
  if (findings.length > 0) throw new Error(`The production bundle audit failed:\n${findings.join("\n")}`);
  const host = await generateHost(runtime, variant);
  process.stdout.write(`Generated the ${host.appId} Android host (${host.files.length} files, Gradle ${host.toolchain})\n`);
  const buildEnv: NodeJS.ProcessEnv = {
    ...env,
    ORG_GRADLE_PROJECT_elizaInferenceEngineDir: voice.engine,
    ORG_GRADLE_PROJECT_elizaParadeeNativeDir: voice.directory,
  };
  const prepareSteps = [
    { command: join(app, "node_modules/.bin/cap"), args: ["copy", "android"] },
    () => keepGzipAssets(join(app, androidPaths.project, "app/src/main/assets/public")),
  ] as const;
  const metadata = {
    createdAt: new Date().toISOString(), testMocks: false, release, ...(releaseOnly ? { releaseOnly: true } : {}),
    applicationId: identity.appId, variant,
    cloud: production.cloud, versionOverride: { code: env.ELIZAOS_VERSION_CODE ?? null, name: env.ELIZAOS_VERSION_NAME ?? null },
    alphaCommit: git(root, "rev-parse", "HEAD"), elizaCommit: String(record(readJson(join(root, "eliza.lock.json"))).commit),
  };
  const verifyArgs = [
    fileURLToPath(import.meta.url), "verify", "--flavor", variant,
    ...(releaseOnly ? ["--release-only"] : release ? [] : ["--debug-only"]),
    ...(telegramRequired ? [] : ["--without-telegram"]),
  ];
  if (releaseOnly) {
    buildReleaseOnlyConsumer({
      root: app,
      project: androidPaths.project,
      output: "artifacts",
      variant,
      environment: buildEnv,
      metadata,
      prepareSteps,
      verifyCommand: { command: process.execPath, args: verifyArgs },
    });
  } else {
    const consumer = (await import(consumerModule)) as BuildConsumer;
    consumer.buildAndroidConsumer({
      root: app,
      environment: buildEnv,
      variants: [variant],
      release,
      lint: false,
      androidTest: true,
      daemon: false,
      project: androidPaths.project,
      output: "artifacts",
      androidTestOutput: "instrumentation",
      mappings: release,
      signing: { environment: signingNames },
      gradleArguments: ["-PelizaSpeechBridgeCapacitor=true", `-PelizaParadeeAbis=${abis.join(",")}`],
      prepare: [...prepareSteps],
      record: { name: "build-config.json", metadata },
      verify: { command: process.execPath, args: verifyArgs },
    });
  }
  if (!release) for (const name of [`${variant}-release.apk`, `${variant}-release-unsigned.apk`, `mapping/${variant}-release-mapping.txt`]) rmSync(join(artifacts, name), { force: true });
  mkdirSync(join(artifacts, "sbom"), { recursive: true });
  rmSync(join(artifacts, "sbom/alpha.cdx.json"), { force: true });
  run(process.execPath, [join(app, "scripts/licences.ts"), "--sbom", join(artifacts, "sbom/alpha.cdx.json")], { env });
}

const INFERENCE_ENTRY = /\.(gguf|onnx|ort|tflite|safetensors|pte|task)$|(^|\/)lib[^/]*(llama|ggml|mtmd|onnxruntime|sherpa|whisper|piper|executorch|elizainference|omnivoice)[^/]*\.so|(^|\/)llama(-omnivoice)?-server$|^assets\/([^/]+\/)*models?\//i;
const SHARED_REQUIRED_CLASSES = [
  ...["AlphaDevicePlugin", "AlphaCloudSpeechPlugin", "AlphaLocalSpeechPlugin", "AlphaBrowserPlugin", "AlphaCarrierSetupPlugin", "AlphaCallStatePlugin",
    "AlphaOngoingCallPlugin", "AlphaAgentService", "AlphaCalendarPlugin", "AlphaTelephonyPlugin", "AlphaContactsPlugin", "AlphaResetPlugin", "AlphaActionJournalPlugin",
    "AlphaFilesPlugin", "AlphaSelectedDocumentsPlugin", "AlphaInboxAttachmentsPlugin", "AlphaPhotoLibraryPlugin", "AlphaPhotosPlugin", "AlphaPhotosPermissionsPlugin",
    "AlphaMediaEnrollmentPlugin", "AlphaScanPlugin"].map((name) => `Lai/alphacompute/alphaphone/${name};`),
  "Lai/alphacompute/alphaphone/slack/AlphaSlackOAuthPlugin;",
  "Lai/eliza/plugins/camera/CameraPlugin;",
  "Lai/eliza/plugins/filesystem/FilesPlugin;",
  "Lai/eliza/plugins/signin/SignInCallbackActivity;",
  ...["PermittedPhotosPlugin", "PermittedMediaCatalog", "OwnedPhotoEdits", "OwnedVideoPlayback", "OwnedCaptures",
    "SelectedDocuments", "DocumentDestinations"].map((name) => `Lai/eliza/plugins/media/${name};`),
] as const;

/** DEX class descriptors required in the built APK for the selected flavor. */
export function requiredClasses(variant: string): readonly string[] {
  return variant === "core"
    ? [...SHARED_REQUIRED_CLASSES, "Lai/alphacompute/alphaphone/AlphaHeadlessNoticeActivity;"]
    : [...SHARED_REQUIRED_CLASSES, "Lai/alphacompute/alphaphone/AlphaSlackReturnActivity;"];
}
/** The directories only the debug build's `AlphaDevBuild` reads a pushed page, development server and agent from; a release dex names none. */
const DEV_ONLY_DIRECTORIES = ["alpha-dev-web", "alpha-dev-server", "alpha-dev-agent"];


interface Row {
  readonly mode: "debug" | "release";
  readonly variant: string;
  readonly flavor: string;
  readonly file: string;
  readonly name: string;
  readonly sha256: string;
  readonly bytes: number;
  readonly signed: boolean;
  readonly signerSha256: string | null;
  readonly debuggable: boolean;
  readonly versionCode: number;
  readonly versionName: string;
  readonly abis: readonly string[];
  readonly testMocks: false;
  readonly bundleAudit: "passed";
  readonly runtime: "PACKAGED";
  readonly runtimeNotices: boolean;
  readonly runtimeProfile: "native";
  readonly voiceHost: { readonly packaged: boolean; readonly differences: readonly string[]; readonly qualified: boolean };
  readonly licenceBlockers: readonly string[];
  readonly distributable: boolean;
  readonly blockers: readonly string[];
}

export function verifyCloudRoutes(name: string, capacitor: Record<string, unknown>): void {
  const cloud = record(record(capacitor.plugins).ElizaCloud);
  const groups = Array.isArray(cloud.routes) ? cloud.routes : [];
  if (groups.length === 0) throw new Error(`${name} carries no ElizaCloud.routes table`);
  for (const item of groups) {
    const group = record(item);
    if (!Array.isArray(group.prefixes) || group.prefixes.length === 0 ||
        group.prefixes.some((prefix) => typeof prefix !== "string" || !prefix.startsWith("/")) ||
        typeof group.id !== "string" || !Array.isArray(group.routes) || group.routes.length === 0) {
      throw new Error(`${name} carries a malformed ElizaCloud route group`);
    }
    for (const entry of group.routes) {
      const route = record(entry);
      const routePath = route.path;
      if (typeof route.method !== "string" || route.method === "" ||
          typeof routePath !== "string" || !routePath.startsWith("/")) {
        throw new Error(`${name} carries a malformed ElizaCloud route`);
      }
      if (SIGN_IN_OWNED_PREFIXES.some((prefix) => routePath === prefix.slice(0, -1) || routePath.startsWith(prefix))) {
        throw new Error(`${name} puts sign-in-owned route ${routePath} in ElizaCloud.routes`);
      }
    }
  }
}

function verifyApkSignature(file: string, name: string, mode: "debug" | "release", env: NodeJS.ProcessEnv): { readonly signed: boolean; readonly signerSha256: string | null } {
  const result = spawnSync(buildTool("apksigner", env), ["verify", "--print-certs", file], { encoding: "utf8" });
  if (result.error) throw result.error;
  const output = `${result.stdout ?? ""}\n${result.stderr ?? ""}`;
  if (result.status !== 0) {
    const unsignedOutput = /DOES NOT VERIFY|No JAR signatures|Missing META-INF|No APK Signature Scheme/i.test(output);
    if (mode === "release" && unsignedOutput) return { signed: false, signerSha256: null };
    throw new Error(`${name} failed apksigner verification: ${output.trim()}`);
  }
  if (/Signer #2\b/.test(output)) throw new Error(`${name} carries multiple signers (Signer #2 present)`);
  const matches = [...output.matchAll(/Signer #(\d+) certificate SHA-256 digest:\s*([0-9a-fA-F]{64})/g)];
  if (matches.length !== 1 || matches[0]?.[1] !== "1" || matches[0][2] === undefined) {
    throw new Error(`${name} has no single verifiable Signer #1 digest`);
  }
  const signerSha256 = matches[0][2].toLowerCase();
  if (mode === "release") {
    const expected = releaseSignerMeta().signerSha256.toLowerCase();
    if (expected !== "" && signerSha256 !== expected) {
      throw new Error(`${name} is signed by ${signerSha256}, not Alpha's enrolled signer ${expected}`);
    }
  }
  return { signed: true, signerSha256 };
}

function currentLicenceBlockers(): readonly string[] {
  const found = licenceInventory();
  if (!releaseBlockedByLicences([...found.openSourceFlags], found.fontCheck)) return [];
  const blockers: string[] = [];
  if (found.fontCheck !== "FontResolved") blockers.push(`font-check:${found.fontCheck}`);
  if (releaseBlockedByLicences([...found.openSourceFlags], "FontResolved")) {
    for (const flag of found.openSourceFlags) blockers.push(`open-source:${flag}`);
  }
  return blockers;
}

/** Checks inventoried APK bytes against the locked Node source's license and the pinned binary for each packaged ABI. */
function recordedRuntimeNotices({ entries, listed, packagedAbis }: {
  readonly entries: readonly string[];
  readonly listed: readonly Record<string, unknown>[];
  readonly packagedAbis: readonly string[];
}): boolean {
  const notices = listed.filter((row) => row.path === nodeLicence);
  if (notices.length !== 1 || entries.filter((entry) => entry === nodeLicence).length !== 1) return false;
  const lock = nodeLock();
  const expected = typeof lock.sourceSha256 === "string" ? nodeLicenceBySource.get(lock.sourceSha256) : undefined;
  if (expected === undefined || notices[0]?.sha256 !== expected || !Array.isArray(lock.entries)) return false;
  const pinned = lock.entries.map(record);
  return packagedAbis.every((abi) => {
    const binaries = listed.filter((row) => row.path === `lib/${abi}/libeliza_node.so`);
    const candidates = pinned.filter((row) => row.abi === abi);
    const binaryDigest = candidates[0]?.sha256;
    return binaries.length === 1 && candidates.length === 1 && typeof binaryDigest === "string" && binaries[0]?.sha256 === binaryDigest;
  });
}

/** One APK, checked: identity, version, payload, page audit and classes. Throws on the first broken rule. */
export function checkApk(file: string, mode: "debug" | "release", env: NodeJS.ProcessEnv = environment(), options: { readonly allowMissingVoiceReceipt?: boolean; readonly flavor?: string; readonly withoutTelegram?: boolean } = {}): Row {
  const variant = resolveFlavor(options.flavor, env);
  const name = relative(artifacts, file);
  const bytes = readFileSync(file);
  const aapt = buildTool("aapt", env);
  const badging = execFileSync(aapt, ["dump", "badging", file], { encoding: "utf8", maxBuffer: 64 * 1024 * 1024 });
  const packageLine = /^package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'/m.exec(badging);
  if (packageLine === null || packageLine[1] !== identity.appId) throw new Error(`${name} is not ${identity.appId}`);
  const versionCode = Number(packageLine[2]);
  const expected = env.ELIZAOS_VERSION_CODE ?? env.ALPHA_VERSION_CODE;
  if (expected !== undefined && expected !== "" && versionCode !== Number(expected)) throw new Error(`${name} has versionCode ${versionCode}, not ELIZAOS_VERSION_CODE ${expected}`);
  const debuggable = badging.includes("application-debuggable");
  if (debuggable !== (mode === "debug")) throw new Error(`${name} is ${debuggable ? "" : "not "}debuggable`);
  const entries = execFileSync(aapt, ["list", file], { encoding: "utf8", maxBuffer: 256 * 1024 * 1024 }).split("\n").filter((entry) => entry !== "");
  const bunLibraries = entries.filter((entry) => /^lib\/[^/]+\/libeliza_bun\.so$/.test(entry));
  if (bunLibraries.length > 0) throw new Error(`${name} carries the Bun runtime: ${bunLibraries.join(", ")}`);
  const abiList = entries.flatMap((entry) => /^lib\/([^/]+)\/libeliza_node\.so$/.exec(entry)?.slice(1) ?? []);
  const wantedAbis = mode === "release" ? ["arm64-v8a"] : [...abis];
  if (abiList.slice().sort().join() !== wantedAbis.slice().sort().join()) throw new Error(`${name} carries libeliza_node.so for ${abiList.join(", ") || "no ABI"}, not ${wantedAbis.join(", ")}`);
  const read = (entry: string, limit = 1024 * 1024 * 1024) => {
    assertSafeZipEntry(entry);
    return execFileSync("unzip", ["-p", file, entry], { maxBuffer: limit });
  };
  const fieldPrefix = "assets/alpha-system-update/";
  const fieldAssets = entries.filter(entry => entry.startsWith(fieldPrefix) && !entry.endsWith("/")).sort();
  const field = variant === "launcher" && mode === "release" ? reviewedFieldUpdater(app) : undefined;
  const metadata = fieldPrefix + "offer.json", installer = fieldPrefix + "system-updater.apk";
  if (fieldAssets.join("\n") !== (field ? [metadata, installer].join("\n") : "")) throw new Error(`${name} differs from the approved field updater file inventory`);
  if (field) {
    const published = execFileSync("curl", ["--fail", "--silent", "--show-error", "--location", "--proto", "=https", "--proto-redir", "=https",
      "--retry", "2", "--max-time", "30", "--max-filesize", "1048576", `https://github.com/AlphaPhone/alpha/releases/download/${field.tag}/alpha-release-bundle.json`],
      { maxBuffer: 1 << 20 });
    if (sha256(published) !== field.bundleSha256) throw new Error(`${name}'s field updater references a different public Pixel release`);
    const packaged = read(installer, field.offer.bytes);
    if (packaged.byteLength !== field.offer.bytes || sha256(packaged) !== field.offer.sha256 ||
        read(metadata, 65536).toString("utf8") !== JSON.stringify(field.offer, null, 2) + "\n") {
      throw new Error(`${name} carries a field updater different from the qualified production offer`);
    }
  }
  const voiceFiles = new Set<string>();
  const voiceDir = voiceDirectory();
  const hasVoiceReceipt = existsSync(join(voiceDir, "build-record.json"));
  if (hasVoiceReceipt || options.allowMissingVoiceReceipt !== true) {
    for (const row of voiceRecord(voiceDir)) {
      const source = String(row.path);
      const library = /^jniLibs\/([^/]+)\/libelizainference\.so$/.exec(source);
      if (library && !wantedAbis.includes(library[1] ?? "")) continue;
      if (!source.startsWith(voiceAssets) && library === null) continue;
      const entryPath = library ? source.replace(/^jniLibs\//, "lib/") : source;
      assertSafeZipEntry(entryPath);
      if (voiceFiles.has(entryPath)) throw new Error(`The local speech build receipt lists a duplicate path: ${entryPath}`);
      voiceFiles.add(entryPath);
      if (!entries.includes(entryPath) || sha256(read(entryPath)) !== row.sha256) throw new Error(`${name}'s ${entryPath} differs from its local speech receipt`);
    }
  } else {
    for (const entry of entries) {
      if (entry.startsWith(voiceAssets) || wantedAbis.some((abi) => entry === `lib/${abi}/libelizainference.so`)) {
        voiceFiles.add(entry);
      }
    }
  }
  if (!voiceFiles.has(`${voiceAssets}manifest.json`) || ![...voiceFiles].some((entryPath) => entryPath.startsWith(`${voiceAssets}asr/`) && entryPath.endsWith(".gguf"))
      || ![...voiceFiles].some((entryPath) => entryPath.startsWith(`${voiceAssets}tts/`) && entryPath.endsWith(".gguf"))
      || wantedAbis.some((abi) => !voiceFiles.has(`lib/${abi}/libelizainference.so`) || !entries.includes(`lib/${abi}/libparadeevoicejni.so`))) {
    throw new Error(`${name} lacks the packaged local speech engine or models`);
  }
  const unexpected = entries.filter((entry) => INFERENCE_ENTRY.test(entry) && !voiceFiles.has(entry));
  if (unexpected.length > 0) throw new Error(`${name} carries unrecorded inference files: ${unexpected.join(", ")}`);
  const inventory = record(JSON.parse(read("assets/agent/inventory.json").toString("utf8")));
  const listed = Array.isArray(inventory.files) ? inventory.files.map(record) : [];
  for (const required of ["assets/agent/agent.mjs", "assets/agent/manifest.json"]) if (!listed.some((row) => row.path === required)) throw new Error(`${name}'s inventory lists no ${required}`);
  if (mode === "release" && options.withoutTelegram !== true && !carriesTelegramRegistration(read("assets/agent/agent.mjs").toString("utf8"))) {
    throw new Error(`${name}'s agent carries no Telegram registration, so Telegram sign-in would be disabled on the phone: rebuild with TELEGRAM_API_ID and TELEGRAM_API_HASH set`);
  }
  for (const row of listed) {
    const entryPath = String(row.path);
    if (entryPath.startsWith("lib/") && !wantedAbis.some((abi) => entryPath.startsWith(`lib/${abi}/`))) continue;
    if (!entries.includes(entryPath)) throw new Error(`${name} lacks its inventoried ${entryPath}`);
    if (sha256(read(entryPath)) !== row.sha256) throw new Error(`${name}'s ${entryPath} differs from its inventory`);
  }
  const runtimeNotices = recordedRuntimeNotices({ entries, listed, packagedAbis: wantedAbis });
  for (const data of ["host.json", "character.json", "policy.json"]) if (!entries.includes(`assets/agent/${data}`)) throw new Error(`${name} carries no agent ${data}`);
  const pluginManifest = "assets/capacitor.plugins.json";
  if (!entries.includes(pluginManifest)) throw new Error(`${name} lacks the Capacitor plugin discovery manifest`);
  const discovered: unknown = JSON.parse(read(pluginManifest).toString("utf8"));
  if (!Array.isArray(discovered) || discovered.length !== 0) throw new Error(`${name} carries discovered plugins outside the Android host registration`);
  const capacitor = record(JSON.parse(read("assets/capacitor.config.json").toString("utf8")));
  const signIn = record(record(capacitor.plugins).ElizaSignIn);
  if (signIn.testEnvironments !== false) throw new Error(`${name} registers test cloud environments`);
  verifyCloudRoutes(name, capacitor);
  const environments: unknown = signIn.environments;
  const registration = Array.isArray(environments) && environments.length === 1 ? record(environments[0]) : {};
  if (signIn.clientId !== identity.appId || signIn.googleMode !== "browser" || registration.name !== "production"
      || registration.apiOrigin !== production.cloud || registration.appLinkHost !== production.appLinkHost
      || registration.redirectPath !== signInCallbackPath) {
    throw new Error(`${name} lacks the production Alpha Cloud sign-in registration`);
  }
  const page = mkdtempSync(join(tmpdir(), "alpha-apk-page-"));
  try {
    execFileSync("unzip", ["-q", file, "assets/public/*", "-d", page]);
    const findings = auditBundle(join(page, "assets/public"));
    if (findings.length > 0) throw new Error(`${name}'s page fails the production bundle audit:\n${findings.join("\n")}`);
  } finally {
    rmSync(page, { recursive: true, force: true });
  }
  const classes = execFileSync(buildTool("dexdump", env), [file], { encoding: "utf8", maxBuffer: 1024 * 1024 * 1024, stdio: ["ignore", "pipe", "ignore"] });
  const missing = requiredClasses(variant).filter((descriptor) => !classes.includes(`Class descriptor  : '${descriptor}'`));
  if (missing.length > 0) throw new Error(`${name} lacks ${missing.join(", ")}`);
  const dex = entries.filter((entry) => /^classes\d*\.dex$/.test(entry)).map((entry) => read(entry));
  const devOnly = DEV_ONLY_DIRECTORIES.filter((directory) => dex.some((bytes) => bytes.includes(directory)));
  if (mode === "release" && devOnly.length > 0) throw new Error(`${name} carries the debug build's pushed page and agent loader (${devOnly.join(", ")})`);
  if (mode === "debug" && devOnly.length !== DEV_ONLY_DIRECTORIES.length) throw new Error(`${name} lacks the debug build's pushed page and agent loader`);
  if (!deployDisabled(file, env)) throw new Error(`${name} lets a page persist another page to serve: its config.xml does not set DisableDeploy`);
  const { signed, signerSha256 } = verifyApkSignature(file, name, mode, env);
  const allRuntimeNotices = runtimeNotices && entries.includes("assets/public/licenses/THIRD_PARTY_NOTICES.txt") && entries.includes("assets/public/licenses/third-party-notices.json");
  const licenceBlockers = currentLicenceBlockers();
  const blockers = [
    ...(mode === "debug" ? ["debug build"] : []),
    ...(signed ? [] : ["unsigned release"]),
    ...(allRuntimeNotices ? [] : ["Node runtime notices missing or unverified"]),
    ...licenceBlockers,
  ];
  return {
    mode, variant, flavor: variant, file: name, name, sha256: sha256(bytes), bytes: bytes.byteLength, signed, signerSha256, debuggable, versionCode, versionName: packageLine[3] ?? "",
    abis: abiList, testMocks: false, bundleAudit: "passed", runtime: "PACKAGED", runtimeNotices: allRuntimeNotices, runtimeProfile: "native",
    voiceHost: { packaged: true, differences: [], qualified: true }, licenceBlockers,
    distributable: blockers.length === 0, blockers,
  };
}

/** Writes the APK manifest after checking both variants or the selected build. */
export function verify(
  env: NodeJS.ProcessEnv = environment(),
  options: { readonly releaseOnly?: boolean; readonly debugOnly?: never; readonly flavor?: string; readonly withoutTelegram?: boolean } | { readonly debugOnly: true; readonly releaseOnly?: never; readonly flavor?: string; readonly withoutTelegram?: never } = {},
) {
  const variant = resolveFlavor(options.flavor, env);
  const debug = join(artifacts, `${variant}-debug.apk`);
  const release = [`${variant}-release.apk`, `${variant}-release-unsigned.apk`].map((name) => join(artifacts, name)).filter((file) => existsSync(file));
  const results: ReturnType<typeof checkApk>[] = [];
  if (!options.releaseOnly) {
    if (!existsSync(debug)) throw new Error(`artifacts/${variant}-debug.apk is missing`);
    results.push(checkApk(debug, "debug", env, { flavor: variant }));
  }
  if (!options.debugOnly) {
    const [file] = release;
    if (release.length !== 1 || file === undefined) throw new Error(`artifacts/ must hold exactly one ${variant} release APK, holds ${release.length}`);
    results.push(checkApk(file, "release", env, { allowMissingVoiceReceipt: options.releaseOnly === true, flavor: variant, withoutTelegram: options.withoutTelegram === true }));
  }
  if (new Set(results.map((row) => row.versionCode)).size !== 1) throw new Error("The debug and release APKs have different version codes");
  const tests = join(artifacts, "instrumentation", `${variant}-androidTest.apk`);
  const manifest = {
    schema: 1, applicationId: identity.appId, variant, testMocks: false,
    version: { code: results[0]?.versionCode ?? 0, name: results[0]?.versionName ?? "" },
    instrumentation: existsSync(tests) ? { file: relative(artifacts, tests), sha256: sha256(readFileSync(tests)) } : null,
    results,
  };
  writeJson(join(artifacts, "apk-manifest.json"), manifest);
  for (const row of results) process.stdout.write(`${row.mode} ${row.file} versionCode ${row.versionCode} ${row.abis.join(",")} ${row.signed ? `signed ${row.signerSha256}` : "unsigned"}, page audit passed, runtime packaged, Node notices ${row.runtimeNotices ? "verified" : "unverified"}\n`);
  return manifest;
}

function parseFlavorFlag(args: readonly string[], allowedFlags: ReadonlySet<string>): { readonly flavor?: string; readonly flags: ReadonlySet<string> } {
  const flags = new Set<string>();
  let flavor: string | undefined;
  for (let index = 0; index < args.length; index++) {
    const arg = args[index] ?? "";
    if (arg === "--flavor") {
      const value = args[index + 1];
      if (value === undefined || value.startsWith("--")) throw new Error(usage);
      flavor = value;
      index++;
    } else if (arg.startsWith("--flavor=")) {
      flavor = arg.slice("--flavor=".length);
    } else if (allowedFlags.has(arg)) {
      flags.add(arg);
    } else {
      throw new Error(usage);
    }
  }
  return { flavor, flags };
}

/** Parses `android.ts build` flags; `--release-only` implies a release build without debug or instrumentation APKs. */
export function parseBuildOptions(args: readonly string[]): {
  readonly release: boolean;
  readonly releaseOnly: boolean;
  readonly flavor?: string;
  readonly mode: LauncherMode;
  readonly withoutTelegram: boolean;
} {
  const parsed = parseFlavorFlag(args, new Set(["--release", "--release-only", "--view-tasks", "--without-telegram"]));
  const releaseOnly = parsed.flags.has("--release-only");
  return {
    release: parsed.flags.has("--release") || releaseOnly,
    releaseOnly,
    ...(parsed.flavor === undefined ? {} : { flavor: parsed.flavor }),
    mode: parsed.flags.has("--view-tasks") ? "tasks" : "integrated",
    withoutTelegram: parsed.flags.has("--without-telegram"),
  };
}

async function main(argv: readonly string[]) {
  const [command, ...rest] = argv;
  switch (command) {
    case "inputs": {
      const env = environment();
      const problems = inputProblems(env, parseFlavorFlag(rest, new Set(["--release"])).flags.has("--release"));
      for (const { input, problem, fix } of problems) process.stdout.write(`MISSING ${input}: ${problem}. Run: ${fix}\n`);
      warnTelegramRegistration(env);
      if (problems.length === 0) process.stdout.write(`Every Android build input is present for eliza ${String(record(readJson(join(root, "eliza.lock.json"))).commit)}\n`);
      return problems.length === 0 ? 0 : 2;
    }
    case "pin":
      refuseOn(pinProblems());
      process.stdout.write(`The pinned eliza ${prepared().commit} is clean and on eliza's origin/develop\n`);
      return 0;
    case "pack": {
      const env = environment();
      const withoutTelegram = parseFlavorFlag(rest, new Set(["--without-telegram"])).flags.has("--without-telegram");
      refuseOn(pinProblems());
      warnTelegramRegistration(env);
      buildPack(env, !withoutTelegram);
      return 0;
    }
    case "stage":
      process.stdout.write(`Staged the agent runtime in ${relative(app, await stageRuntime())}\n`);
      return 0;
    case "web":
      buildWeb(parseFlavorFlag(rest, new Set(["--view-tasks"])).flags.has("--view-tasks") ? "tasks" : "integrated");
      return auditOutcome(join(app, androidPaths.web));
    case "serve": {
      const port = Number(rest[0]);
      if (!Number.isInteger(port) || port < 1024 || port > 65535) throw new Error(usage);
      serveWeb(port);
      return 0;
    }
    case "audit":
      return auditOutcome(resolve(rest[0] ?? join(app, androidPaths.web)));
    case "host": {
      const host = await generateHost(await stageRuntime(), resolveFlavor());
      process.stdout.write(`Generated the ${host.appId} Android host (${host.files.length} files, Gradle ${host.toolchain})\n`);
      return 0;
    }
    case "build": {
      const parsed = parseBuildOptions(rest);
      await build(parsed.release, parsed.flavor, parsed.mode, parsed.withoutTelegram, { releaseOnly: parsed.releaseOnly });
      return 0;
    }
    case "verify": {
      const parsed = parseFlavorFlag(rest, new Set(["--release-only", "--debug-only", "--without-telegram"]));
      if (parsed.flags.has("--release-only") && parsed.flags.has("--debug-only")) throw new Error(usage);
      verify(
        environment(),
        parsed.flags.has("--debug-only")
          ? { debugOnly: true, flavor: parsed.flavor }
          : { releaseOnly: parsed.flags.has("--release-only"), flavor: parsed.flavor, withoutTelegram: parsed.flags.has("--without-telegram") },
      );
      return 0;
    }
    default:
      process.stderr.write(`${usage}\n`);
      return 2;
  }
}

function auditOutcome(directory: string) {
  const findings = auditBundle(directory);
  for (const finding of findings) process.stderr.write(`DENY ${finding}\n`);
  if (findings.length === 0) process.stdout.write(`PASS ${relative(app, directory) || "."}: no mock, fixture or developer surface\n`);
  return findings.length === 0 ? 0 : 1;
}

if (import.meta.main) {
  try {
    process.exitCode = await main(process.argv.slice(2)) || process.exitCode;
  } catch (error) {
    process.stderr.write(`${error instanceof Error ? error.message : String(error)}\n`);
    process.exitCode ||= 1;
  }
}
