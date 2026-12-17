// spec/app/image/index.md, "Story: Stage Alpha into an image"; spec/app/image/index.md, "Story: Sign Alpha's releases with one key"; spec/release/os.md, "Story: Enrol the image's updater"
import { execFileSync, spawn, type ChildProcess } from "node:child_process";
import { createHash, X509Certificate } from "node:crypto";
import { closeSync, createWriteStream, existsSync, globSync, openAsBlob, openSync } from "node:fs";
import { request as httpRequest } from "node:http";
import { request as httpsRequest } from "node:https";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
import { chmod, cp, link, lstat, mkdir, mkdtemp, open, readFile, readdir, readlink, realpath, rename, rm, stat, statfs, symlink, writeFile } from "node:fs/promises";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { isDeepStrictEqual } from "node:util";
import { Effect, Fiber } from "effect";
import type * as ElizaOs from "@elizaos/os";
import { defineCommand } from "../runner.ts";
import { stageVerifiedPolicyRecord } from "./pixel-bundle.ts";
import { pixelPolicyImageLimit } from "./pixel-image-policy.ts";
import { completedPublication, pixelObjectPrefix, pixelOtaAttemptKey, stableOsHosts, stableOsManifest as releaseManifestUrl } from "./pixel-stable.ts";
import { pixelReleaseMapping, pixelReleaseMappingSha256, pixelSigningSources, type PixelReleaseMapping, type PixelSigningSources } from "./pixel-release-mapping.ts";
import { nativeDependencies, stageNativeDependencies, verifyNativeDependencies } from "./pixel-native-dependencies.ts";
import { readSingleApkSignerSha256, stagePixelNativeSuite, verifyPixelBootAnimation, verifyPixelNativeApks } from "./pixel-native-suite.ts";

const releaseBucket = "alpha-aosp-lab-20261024-private-apks";
const qualificationBucket = "alpha-aosp-lab-20261024-pixel-qualification";
const productName = "alpha_stallion_phone";
const deviceName = "stallion";
const workRoot = "/srv/alpha-release";
const aospRoot = "/srv/aosp";
const abfsBinDir = "/opt/alpha-abfs/bin";
const abfsCacheDevice = "/dev/disk/by-id/google-abfs-cache";
const abfsCacheRoot = "/srv/abfs-cache";
const abfsMountRoot = "/srv/aosp-abfs";
const alphaApp = "apps/app";
const otaTools = "/srv/releasetools";
const sha256 = /^[a-f0-9]{64}$/;
const commitSha = /^[a-f0-9]{40}$/;
const positiveId = /^[1-9][0-9]{0,24}$/;
const signingSecrets = [
  "ALPHA_OS_RELEASE_KEYS_PART1_B64", "ALPHA_OS_RELEASE_KEYS_PART2_B64", "ALPHA_OS_RELEASE_KEYS_PASSPHRASE",
  "ALPHA_APP_RELEASE_KEYSTORE_B64", "ALPHA_APP_RELEASE_KEYSTORE_PASSWORD",
  "ALPHA_OS_MODULE_KEYS_PART1_B64", "ALPHA_OS_MODULE_KEYS_PART2_B64", "ALPHA_OS_MODULE_KEYS_PASSPHRASE",
] as const;

type JsonRecord = Record<string, unknown>;
type Purpose = "release" | "qualification";
type ArtifactBucket = typeof releaseBucket | typeof qualificationBucket;
type Run = {
  readonly commit: string;
  readonly run: string;
  readonly attempt: string;
  readonly jobAttempt: string;
  readonly purpose: Purpose;
  readonly bucket: ArtifactBucket;
  readonly prefix: string;
};
type Request = {
  readonly run: Run;
} & ({
  readonly action: "build";
  readonly receipt: string;
  readonly nativeUi: boolean;
  readonly suiteApks: string | undefined;
} | {
  readonly action: "field" | "historical";
  readonly signer: string;
} | {
  readonly action: "sign";
  readonly receipt: string;
  readonly controllerCommit: string;
  readonly signer: string | undefined;
  readonly buildSha256: string;
  readonly launcherSha256: string;
});
type StoredArtifact = {
  readonly bucket: ArtifactBucket;
  readonly object: string;
  readonly generation: string;
  readonly bytes: number;
  readonly sha256: string;
};
type QualificationBinding =
  | { readonly purpose?: never; readonly qualificationSha256?: never }
  | { readonly purpose: "qualification"; readonly qualificationSha256: string };
type BuildReceipt = {
  readonly schema: "alpha-pixel-build/v1";
  readonly commit: string;
  readonly sdkCommit: string;
  readonly run: string;
  readonly attempt: string;
  readonly buildAttempt: string;
  readonly buildNumber: string;
  readonly launcherSha256: string;
  readonly sourceLockSha256: string;
  readonly targetFiles: StoredArtifact;
  readonly inputDefaultsTargetFilesSha256?: string;
  readonly recoveryEvidence?: { readonly symbols: StoredArtifact; readonly postinstallSource: StoredArtifact };
  readonly product: StoredArtifact;
  readonly mapping: PixelReleaseMapping;
  readonly mappingSha256: string;
  readonly nativeUi?: true;
  readonly suiteManifestSha256?: string;
  readonly suiteChecksums?: string;
  readonly enrollment: { readonly qualificationSha256: string; readonly receipt: StoredArtifact };
} & QualificationBinding;

function objectFrom(value: unknown, label: string): JsonRecord {
  if (typeof value !== "object" || value === null || Array.isArray(value)) throw new Error(`Invalid ${label}`);
  return value as JsonRecord;
}

async function readJson(file: string, label: string, reviewed?: string): Promise<JsonRecord> {
  if ((await stat(file)).size > 1024 * 1024) throw new Error(`${label} exceeds 1 MiB`);
  const bytes = await readFile(file);
  if (reviewed !== undefined && createHash("sha256").update(bytes).digest("hex") !== reviewed) {
    throw new Error(`${label} differs from the reviewed digest`);
  }
  return objectFrom(JSON.parse(bytes.toString("utf8")), label);
}

function stringFrom(value: unknown, pattern: RegExp, label: string): string {
  if (typeof value !== "string" || !pattern.test(value)) throw new Error(`Invalid ${label}`);
  return value;
}

function byteCount(value: unknown, label: string): number {
  if (typeof value !== "number" || !Number.isSafeInteger(value) || value <= 0) throw new Error(`Invalid ${label}`);
  return value;
}

function readRequest(flags: {
  readonly commit: string | undefined;
  readonly run: string | undefined;
  readonly attempt: string | undefined;
  readonly "job-attempt": string | undefined;
  readonly purpose: string | undefined;
  readonly delivery: string | undefined;
  readonly build: string | undefined;
  readonly "controller-commit": string | undefined;
  readonly "signer-provenance": string | undefined;
  readonly "build-sha256": string | undefined;
  readonly "launcher-sha256": string | undefined;
  readonly "native-ui": boolean;
  readonly "suite-apks": string | undefined;
}, positionals: readonly string[]): Request {
  const [action] = positionals;
  if (positionals.length !== 1 || (action !== "build" && action !== "sign" && action !== "historical" && action !== "field")) throw new Error("Choose exactly one Pixel release action: build, sign, field or historical");
  const commit = stringFrom(flags.commit, commitSha, "--commit");
  const run = stringFrom(flags.run, positiveId, "--run");
  const attempt = stringFrom(flags.attempt, positiveId, "--attempt");
  const jobAttempt = stringFrom(flags["job-attempt"] ?? attempt, positiveId, "--job-attempt");
  if (BigInt(jobAttempt) < BigInt(attempt)) throw new Error("--job-attempt cannot precede --attempt");
  const purpose = flags.purpose ?? "release";
  if (purpose !== "release" && purpose !== "qualification") throw new Error("--purpose must be release or qualification");
  const releaseRun = {
    commit, run, attempt, jobAttempt, purpose,
    bucket: purpose === "qualification" ? qualificationBucket : releaseBucket,
    prefix: pixelObjectPrefix(purpose, run, attempt, jobAttempt),
  } satisfies Run;
  if (action === "historical" || action === "field") {
    const signer = flags["signer-provenance"];
    if (!signer || purpose !== "release" || flags["native-ui"] || [flags.delivery, flags.build,
      flags["build-sha256"], flags["launcher-sha256"], flags["controller-commit"], flags["suite-apks"]].some(value => value !== undefined)) {
      throw new Error("The historical pair requires only protected signer provenance and the release run identity");
    }
    return { action, signer, run: releaseRun };
  }
  const receipt = action === "build" ? flags.delivery : flags.build;
  const other = action === "build" ? flags.build : flags.delivery;
  if (!receipt || other !== undefined) throw new Error(`pixel-release ${action} requires only ${action === "build" ? "--delivery" : "--build"}`);
  const request = { receipt, run: releaseRun };
  if (action === "sign") {
    if (flags["native-ui"] || flags["suite-apks"] !== undefined) {
      throw new Error("--native-ui and --suite-apks belong to pixel-release build");
    }
    return {
      ...request, action, signer: flags["signer-provenance"],
      controllerCommit: stringFrom(flags["controller-commit"] ?? commit, commitSha, "--controller-commit"),
      buildSha256: stringFrom(flags["build-sha256"], sha256, "--build-sha256"),
      launcherSha256: stringFrom(flags["launcher-sha256"], sha256, "--launcher-sha256"),
    };
  }
  if (flags["controller-commit"] !== undefined || flags["signer-provenance"] !== undefined) throw new Error("--controller-commit belongs to pixel-release sign");
  if (flags["build-sha256"] !== undefined || flags["launcher-sha256"] !== undefined) {
    throw new Error("--build-sha256 and --launcher-sha256 belong to pixel-release sign");
  }
  if (flags["native-ui"] !== (flags["suite-apks"] !== undefined)) {
    throw new Error("pixel-release build --native-ui requires --suite-apks DIR (and --suite-apks requires --native-ui)");
  }
  return { ...request, action, nativeUi: flags["native-ui"], suiteApks: flags["suite-apks"] };
}

function artifact(raw: JsonRecord, bucket: ArtifactBucket, object: string): StoredArtifact {
  if (raw.bucket !== bucket || raw.object !== object) throw new Error("Artifact is outside its expected private release location");
  return {
    bucket, object, generation: stringFrom(raw.generation, positiveId, "object generation"),
    bytes: byteCount(raw.bytes, "artifact size"), sha256: stringFrom(raw.sha256, sha256, "artifact digest"),
  };
}

async function readDelivery(file: string): Promise<StoredArtifact> {
  const raw = await readJson(file, "launcher delivery receipt");
  const number = byteCount(raw.number, "launcher version");
  const object = stringFrom(raw.object, /^delivered\/[1-9][0-9]*-[1-9][0-9]*\/alpha-phone-[1-9][0-9]*\.apk$/, "launcher delivery object");
  if (raw.public !== false || !object.endsWith(`/alpha-phone-${number}.apk`)) throw new Error("Launcher receipt is not an exact private delivery");
  return artifact(raw, releaseBucket, object);
}

function environment() {
  const env = { ...process.env };
  for (const secret of signingSecrets) delete env[secret];
  return env;
}

function capture(program: string, args: readonly string[], cwd: string): string {
  return execFileSync(program, args, { cwd, env: environment(), encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }).trim();
}

function runCommand(program: string, args: readonly string[], cwd: string, options: { readonly env?: NodeJS.ProcessEnv; readonly exactEnv?: boolean; readonly stdin?: 0 } = {}) {
  const { env, exactEnv = false, stdin = "ignore" } = options;
  execFileSync(program, args, { cwd, env: exactEnv ? (env ?? environment()) : { ...environment(), ...env }, stdio: [stdin, 2, 2] });
}

function spawnCommand(
  program: string,
  args: readonly string[],
  cwd: string,
  options: { readonly env?: NodeJS.ProcessEnv; readonly detached?: boolean } = {},
): ChildProcess {
  const { env, detached = false } = options;
  return spawn(program, args, {
    cwd,
    env: { ...environment(), ...env },
    stdio: ["ignore", 2, 2],
    detached,
  });
}

const pixelArchiveIsolationScript = [
  "exec 3<&0 </dev/null",
  "ulimit -c 0",
  'for scratch in /tmp /var/tmp /dev/shm; do',
  '  mount -t tmpfs -o mode=1777,nosuid,nodev,nosymfollow tmpfs "$scratch" 3<&-',
  'done',
  'exec setpriv --no-new-privs --bounding-set=-all --inh-caps=-all --ambient-caps=-all "$@" <&3 3<&-',
].join("\n");

function runPixelArchiveTool(program: string, args: readonly string[], cwd: string, stdin?: 0) {
  runCommand("unshare", ["--net", "--mount", "--propagation", "private", "--", "bash", "-e", "-c",
    pixelArchiveIsolationScript, "pixel-archive", program, ...args], cwd, { env: { TMPDIR: "/tmp", TMP: "/tmp", TEMP: "/tmp" }, stdin });
}

function killProcessTree(child: ChildProcess, signal: NodeJS.Signals) {
  const pid = child.pid;
  if (pid !== undefined) {
    try {
      process.kill(-pid, signal);
      return;
    } catch (err) {
      const code = typeof err === "object" && err !== null && "code" in err ? (err as { readonly code?: unknown }).code : undefined;
      if (code === "ESRCH") return;
    }
  }
  try {
    child.kill(signal);
  } catch {
    return;
  }
}

function runPixelArchiveToolAsync(
  program: string,
  args: readonly string[],
  cwd: string,
  options: { readonly signal?: AbortSignal } = {},
): Promise<void> {
  if (options.signal?.aborted) {
    return Promise.reject(new Error(`Pixel archive tool ${path.basename(program)} aborted before start`));
  }
  return new Promise((resolve, reject) => {
    let settled = false;
    let killFiber: Fiber.Fiber<void> | undefined;
    const finish = (err?: Error) => {
      if (settled) return;
      settled = true;
      options.signal?.removeEventListener("abort", onAbort);
      if (killFiber !== undefined) {
        void Effect.runPromise(Fiber.interrupt(killFiber));
        killFiber = undefined;
      }
      if (err) reject(err);
      else resolve();
    };
    const child = spawnCommand("unshare", ["--net", "--mount", "--propagation", "private", "--", "bash", "-e", "-c",
      pixelArchiveIsolationScript, "pixel-archive", program, ...args], cwd, {
      env: { TMPDIR: "/tmp", TMP: "/tmp", TEMP: "/tmp" },
      detached: true,
    });
    const onAbort = () => {
      if (child.exitCode === null && child.signalCode === null) {
        killProcessTree(child, "SIGTERM");
        killFiber = Effect.runFork(Effect.sleep("5 seconds").pipe(
          Effect.andThen(Effect.sync(() => {
            if (!settled && child.exitCode === null && child.signalCode === null) {
              killProcessTree(child, "SIGKILL");
            }
          })),
        ));
      }
    };
    options.signal?.addEventListener("abort", onAbort, { once: true });
    child.once("error", (err) => finish(err));
    child.once("close", (code, sig) => {
      if (code === 0) finish();
      else finish(new Error(`Pixel archive tool ${path.basename(program)} failed (${sig ?? `exit ${code ?? "unknown"}`})`));
    });
  });
}

/** Runs two independent async tasks concurrently and aborts the sibling on first failure, waiting for both to settle before rethrowing. */
export async function runFailClosedPair<A, B>(
  first: (signal: AbortSignal) => Promise<A>,
  second: (signal: AbortSignal) => Promise<B>,
): Promise<readonly [A, B]> {
  const controller = new AbortController();
  const guardedFirst = Promise.resolve().then(() => first(controller.signal)).catch((err: unknown) => {
    controller.abort();
    throw err;
  });
  const guardedSecond = Promise.resolve().then(() => second(controller.signal)).catch((err: unknown) => {
    controller.abort();
    throw err;
  });
  const [firstResult, secondResult] = await Promise.allSettled([guardedFirst, guardedSecond]);
  if (firstResult.status === "rejected") throw firstResult.reason;
  if (secondResult.status === "rejected") throw secondResult.reason;
  return [firstResult.value, secondResult.value] as const;
}

async function digest(file: string): Promise<string> {
  const hash = createHash("sha256");
  for await (const data of (await openAsBlob(file)).stream()) hash.update(data);
  return hash.digest("hex");
}

function formatFetchError(context: string, err: unknown): Error {
  const base = err instanceof Error ? err.message : String(err);
  const cause = err instanceof Error && "cause" in err ? (err as { readonly cause?: unknown }).cause : undefined;
  if (cause === undefined) return new Error(`${context}: ${base}`);
  const detail = cause instanceof Error
    ? [
      "code" in cause && typeof (cause as { readonly code?: unknown }).code === "string" ? (cause as { readonly code: string }).code : "",
      cause.message,
    ].filter(Boolean).join(": ")
    : typeof cause === "string" ? cause : JSON.stringify(cause);
  return new Error(`${context}: ${base}${detail ? ` (${detail})` : ""}`, { cause: err });
}

function isRetryableStatus(status: number): boolean {
  return status === 408 || status === 429 || (status >= 500 && status < 600);
}

export async function http1Fetch(input: Parameters<typeof fetch>[0], init?: RequestInit): Promise<Response> {
  const url = typeof input === "string" ? new URL(input) : input instanceof URL ? input : new URL(input.url);
  const transport = url.protocol === "https:" ? httpsRequest : url.protocol === "http:" ? httpRequest : undefined;
  if (!transport) throw new TypeError(`Unsupported protocol: ${url.protocol}`);
  if (init?.signal?.aborted) {
    throw init.signal.reason instanceof Error
      ? init.signal.reason
      : new DOMException("The operation was aborted.", "AbortError");
  }
  const method = (init?.method ?? "GET").toUpperCase();
  const redirect = init?.redirect ?? "follow";
  const headers: Record<string, string> = {};
  for (const [key, value] of new Headers(init?.headers)) headers[key] = value;
  let bodyChunk: Uint8Array | string | undefined;
  if (init?.body !== undefined && init.body !== null) {
    if (typeof init.body === "string") {
      bodyChunk = init.body;
    } else if (ArrayBuffer.isView(init.body)) {
      bodyChunk = new Uint8Array(init.body.buffer, init.body.byteOffset, init.body.byteLength);
    } else if (init.body instanceof ArrayBuffer) {
      bodyChunk = new Uint8Array(init.body);
    } else {
      throw new TypeError("Unsupported http1Fetch request body");
    }
  }
  return await new Promise<Response>((resolve, reject) => {
    const req = transport(url, {
      method,
      headers,
      agent: false,
      signal: init?.signal ?? undefined,
    }, (res) => {
      const status = res.statusCode ?? 500;
      if (redirect === "error" && status >= 300 && status < 400 && res.headers.location !== undefined) {
        res.resume();
        req.destroy();
        reject(new TypeError(`Unexpected redirect (${status})`));
        return;
      }
      const responseHeaders = new Headers();
      for (const [key, value] of Object.entries(res.headers)) {
        if (value === undefined) continue;
        if (Array.isArray(value)) {
          for (const item of value) responseHeaders.append(key, item);
        } else {
          responseHeaders.set(key, value);
        }
      }
      const isNullBody = method === "HEAD" || status === 204 || status === 205 || status === 304;
      if (isNullBody) {
        res.resume();
        resolve(new Response(null, { status, statusText: res.statusMessage ?? "", headers: responseHeaders }));
        return;
      }
      resolve(new Response(Readable.toWeb(res) as ReadableStream<Uint8Array>, {
        status,
        statusText: res.statusMessage ?? "",
        headers: responseHeaders,
      }));
    });
    req.on("error", reject);
    if (bodyChunk !== undefined) req.end(bodyChunk);
    else req.end();
  });
}

const builtinFetch = globalThis.fetch;

function defaultFetch(): typeof fetch {
  return globalThis.fetch === builtinFetch ? http1Fetch : globalThis.fetch;
}

async function fetchWithRetry(
  context: string,
  url: string | URL,
  init: RequestInit | (() => Promise<RequestInit>),
  fetchImpl: typeof fetch = defaultFetch(),
  maxAttempts = 6,
  retryDelayMs = 1_000,
): Promise<Response> {
  let lastErr: unknown;
  for (let attempt = 1; attempt <= maxAttempts; attempt++) {
    try {
      const requestInit = typeof init === "function" ? await init() : init;
      const response = await fetchImpl(url, requestInit);
      if (!isRetryableStatus(response.status) || attempt === maxAttempts) return response;
      await response.body?.cancel();
    } catch (err) {
      lastErr = err;
      if (attempt === maxAttempts) throw formatFetchError(context, err);
    }
    if (retryDelayMs > 0) await sleepMs(retryDelayMs * 2 ** (attempt - 1));
  }
  throw formatFetchError(context, lastErr);
}

let cachedStorageAuth: { readonly expiresAt: number; readonly promise: Promise<Record<string, string>> } | undefined;

async function storageAuthorization() {
  const now = Date.now();
  if (cachedStorageAuth && now < cachedStorageAuth.expiresAt) return cachedStorageAuth.promise;
  const promise = (async () => {
    const metadata = await fetchWithRetry(
      "Release VM metadata token fetch failed",
      "http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token",
      () => Promise.resolve({
        headers: { "Metadata-Flavor": "Google" },
        redirect: "error" as const,
        signal: AbortSignal.timeout(10_000),
      }),
    );
    if (!metadata.ok || metadata.headers.get("metadata-flavor") !== "Google") throw new Error("Release VM identity unavailable");
    const token = objectFrom(await metadata.json(), "VM identity").access_token;
    if (typeof token !== "string" || !token) throw new Error("Release VM access token unavailable");
    return { Authorization: `Bearer ${token}` };
  })();
  cachedStorageAuth = { expiresAt: now + 60_000, promise };
  try {
    return await promise;
  } catch (err) {
    cachedStorageAuth = undefined;
    throw err;
  }
}

async function download(input: StoredArtifact, dest: string) {
  const url = new URL(`https://storage.googleapis.com/storage/v1/b/${input.bucket}/o/${encodeURIComponent(input.object)}`);
  url.search = new URLSearchParams({ alt: "media", generation: input.generation }).toString();
  const response = await fetchWithRetry(
    `Private object read failed (${input.object})`,
    url,
    async () => ({ headers: await storageAuthorization(), redirect: "error" as const }),
  );
  if (!response.ok || !response.body) throw new Error(`Private object read failed (${response.status}): ${input.object}`);
  await pipeline(response.body, createWriteStream(dest, { flags: "wx", mode: 0o600 }));
  if ((await stat(dest)).size !== input.bytes || await digest(dest) !== input.sha256) {
    throw new Error(`Downloaded object differs from the reviewed artifact: ${input.object}`);
  }
}

const uploadChunkGranularity = 256 * 1024;
export const PIXEL_UPLOAD_CHUNK_BYTES = 64 * 1024 * 1024;

async function responseSnippet(response: Response): Promise<string> {
  try {
    const text = (await response.text()).replace(/\s+/g, " ").trim().slice(0, 200);
    return text ? ` (${text})` : "";
  } catch {
    return "";
  }
}

async function readChunk(
  handle: Awaited<ReturnType<typeof open>>,
  buffer: Uint8Array<ArrayBuffer>,
  offset: number,
  length: number,
): Promise<Uint8Array<ArrayBuffer>> {
  let filled = 0;
  while (filled < length) {
    const { bytesRead } = await handle.read(buffer, filled, length - filled, offset + filled);
    if (bytesRead === 0) throw new Error("Upload source truncated before expected size");
    filled += bytesRead;
  }
  return buffer.subarray(0, length);
}

export async function uploadResumableFile(options: {
  readonly file: string;
  readonly bucket: string;
  readonly object: string;
  readonly verifiedSha256?: string;
  readonly authorization: () => Promise<Record<string, string>>;
  readonly fetchImpl?: typeof fetch;
  readonly chunkBytes?: number;
  readonly retryDelayMs?: number;
}): Promise<{
  readonly bucket: string;
  readonly object: string;
  readonly generation: string;
  readonly bytes: number;
  readonly sha256: string;
}> {
  const fetchImpl = options.fetchImpl ?? defaultFetch();
  const chunkBytes = options.chunkBytes ?? PIXEL_UPLOAD_CHUNK_BYTES;
  const retryDelayMs = options.retryDelayMs ?? 1_000;
  if (!Number.isSafeInteger(chunkBytes) || chunkBytes < uploadChunkGranularity || chunkBytes % uploadChunkGranularity !== 0) {
    throw new Error(`Resumable upload chunk size must be a positive multiple of ${uploadChunkGranularity} bytes`);
  }
  const total = (await stat(options.file)).size;
  const local = { bytes: total, sha256: options.verifiedSha256 ?? await digest(options.file) };
  const url = new URL(`https://storage.googleapis.com/upload/storage/v1/b/${options.bucket}/o`);
  url.search = new URLSearchParams({ name: options.object, uploadType: "resumable", ifGenerationMatch: "0" }).toString();
  const start = await fetchWithRetry(
    `Private create-only upload start failed (${options.object})`,
    url,
    async () => ({
      method: "POST",
      redirect: "error" as const,
      headers: {
        ...await options.authorization(),
        "X-Upload-Content-Length": String(total),
        "Content-Length": "0",
      },
    }),
    fetchImpl,
    6,
    retryDelayMs,
  );
  const location = start.headers.get("location");
  if (!start.ok || !location || new URL(location).origin !== url.origin) {
    const detail = await responseSnippet(start);
    throw new Error(`Private create-only upload refused (${start.status}): ${options.object}${detail}`);
  }
  await start.body?.cancel();
  let uploaded: Response;
  if (total === 0) {
    uploaded = await fetchWithRetry(
      `Private object upload failed (${options.object})`,
      location,
      {
        method: "PUT",
        redirect: "error",
        headers: { "Content-Length": "0", "Content-Range": "bytes */0" },
        body: new Uint8Array(0),
      },
      fetchImpl,
      6,
      retryDelayMs,
    );
    if (!uploaded.ok) {
      const detail = await responseSnippet(uploaded);
      throw new Error(`Private object upload failed (${uploaded.status}): ${options.object}${detail}`);
    }
  } else {
    const handle = await open(options.file, "r");
    try {
      const scratch = new Uint8Array(Math.min(total, chunkBytes));
      let offset = 0;
      let completed: Response | undefined;
      let retriedOffset = -1;
      let networkRetries = 0;
      while (offset < total) {
        const end = Math.min(offset + chunkBytes, total);
        const chunk = await readChunk(handle, scratch, offset, end - offset);
        let response: Response;
        let retryableFailure: { readonly status: number; readonly detail: string } | undefined;
        try {
          response = await fetchImpl(location, {
            method: "PUT",
            redirect: "manual",
            headers: {
              "Content-Length": String(chunk.byteLength),
              "Content-Range": `bytes ${offset}-${end - 1}/${total}`,
            },
            body: chunk,
          });
          if (isRetryableStatus(response.status)) {
            if (networkRetries >= 6) {
              const detail = await responseSnippet(response);
              retryableFailure = { status: response.status, detail };
            } else {
              await response.body?.cancel();
            }
            throw new Error(`retryable HTTP ${response.status}`);
          }
        } catch (err) {
          networkRetries += 1;
          if (networkRetries > 6) {
            if (retryableFailure) {
              throw new Error(`Private object upload failed (${retryableFailure.status}): ${options.object}${retryableFailure.detail}`, { cause: err });
            }
            throw formatFetchError(`Private object upload chunk failed (${options.object}, offset ${offset}/${total})`, err);
          }
          if (retryDelayMs > 0) await sleepMs(retryDelayMs * 2 ** (networkRetries - 1));
          const probe = await fetchWithRetry(
            `Private object upload status probe failed (${options.object})`,
            location,
            {
              method: "PUT",
              redirect: "manual",
              headers: { "Content-Length": "0", "Content-Range": `bytes */${total}` },
            },
            fetchImpl,
            6,
            retryDelayMs,
          );
          if (probe.status === 200 || probe.status === 201) {
            completed = probe;
            offset = total;
            break;
          }
          if (probe.status !== 308) {
            const detail = await responseSnippet(probe);
            throw new Error(`Private object upload failed (${probe.status}): ${options.object}${detail}`, { cause: err });
          }
          await probe.body?.cancel();
          const probeRange = probe.headers.get("range");
          const probeLast = probeRange?.trim().match(/^bytes=0-([0-9]+)$/)?.[1];
          const probeNext = probeRange === null ? 0 : Number(probeLast) + 1;
          if (!Number.isSafeInteger(probeNext) || probeNext < 0 || probeNext >= total) {
            throw new Error(`Private object upload resume returned an invalid range: ${options.object}`, { cause: err });
          }
          offset = probeNext;
          continue;
        }
        networkRetries = 0;
        if (response.status >= 300 && response.status < 400 && (response.status !== 308 || response.headers.has("location"))) {
          await response.body?.cancel();
          throw new Error(`Private object upload refused redirect (${response.status}): ${options.object}`);
        }
        if (response.status === 308) {
          await response.body?.cancel();
          const range = response.headers.get("range");
          const lastByte = range?.trim().match(/^bytes=0-([0-9]+)$/)?.[1];
          const nextOffset = range === null ? 0 : Number(lastByte) + 1;
          if (!Number.isSafeInteger(nextOffset) || nextOffset < offset || nextOffset > end || nextOffset === total) {
            throw new Error(`Private object upload returned an invalid acknowledged range: ${options.object}`);
          }
          if (nextOffset === offset) {
            if (retriedOffset === offset) throw new Error(`Private object upload made no progress: ${options.object}`);
            retriedOffset = offset;
          }
          offset = nextOffset;
          continue;
        }
        if (end !== total || (response.status !== 200 && response.status !== 201)) {
          const detail = await responseSnippet(response);
          throw new Error(`Private object upload failed (${response.status}): ${options.object}${detail}`);
        }
        completed = response;
        offset = end;
      }
      if (!completed) throw new Error(`Private object upload ended without metadata: ${options.object}`);
      uploaded = completed;
    } finally {
      await handle.close();
    }
  }
  const metadata = objectFrom(await uploaded.json(), "stored object metadata");
  if (metadata.bucket !== options.bucket || metadata.name !== options.object || String(metadata.size) !== String(local.bytes)) {
    throw new Error(`Stored object differs from the uploaded artifact: ${options.object}`);
  }
  return {
    bucket: options.bucket,
    object: options.object,
    generation: stringFrom(metadata.generation, positiveId, "stored object generation"),
    ...local,
  };
}

async function upload(file: string, bucket: ArtifactBucket, object: string, verifiedSha256?: string): Promise<StoredArtifact> {
  const stored = await uploadResumableFile({ file, bucket, object, verifiedSha256, authorization: storageAuthorization });
  return { ...stored, bucket };
}

async function receipt<T>(location: string, bucket: ArtifactBucket, object: string, body: T) {
  await writeFile(location, `${JSON.stringify(body, null, 2)}\n`, { flag: "wx", mode: 0o600 });
  const stored = await upload(location, bucket, object);
  return { receipt: body, stored };
}

export type ImageUpdaterProfile = {
  readonly manifestUrl: string;
  readonly certificateSha256: string;
  readonly hosts: readonly string[];
  readonly product: string;
  readonly device: string;
};

type UpdaterEnrollment = ImageUpdaterProfile & {
  readonly qualificationSha256: string;
  readonly productMakefileSha256: string;
};

type GuestIdentity = {
  readonly root: string;
  readonly app: string;
  readonly factory: string;
  readonly sdkCommit: string;
  readonly sourceLockSha256: string;
  readonly signerSha256: string;
  readonly platformCertificateSha256: string;
  readonly signingSources: PixelSigningSources;
};
type Guest = GuestIdentity & { readonly purpose: Purpose; readonly enrollment: UpdaterEnrollment };

function qualificationManifestUrl(value: unknown) {
  const url = typeof value === "string" ? URL.parse(value) : null;
  if (url === null || url.href !== value || url.protocol !== "https:" || url.username || url.password || url.port ||
    url.search || url.hash || url.hostname === new URL(releaseManifestUrl).hostname) {
    throw new Error("Qualification needs the reviewed private HTTPS manifest URL");
  }
  return url.href;
}

type SignerIdentity = {
  readonly toolCommit: string;
  readonly productSdk: string;
  readonly signerImageId: string;
};
type SignerProvenance = SignerIdentity & {
  readonly privateBridgeSelection?: undefined;
  readonly builderImageId: string;
};
type RetainedSigner = SignerIdentity & { readonly privateBridgeSelection: "original-v1508-v1532" | "field" };

async function signerProvenance(file: string): Promise<SignerProvenance | RetainedSigner> {
  const raw = await readJson(file, "admitted Pixel signer provenance");
  const signerImageId = stringFrom(raw.signerImageId, positiveId, "observed enrolled signer image ID");
  const identity = { signerImageId, toolCommit: stringFrom(raw.toolCommit, commitSha, "enrolled signer commit"),
    productSdk: stringFrom(raw.productSdk, commitSha, "admitted product SDK") };
  const selection = raw.privateBridgeSelection;
  if (selection === "original-v1508-v1532" || selection === "field") {
    if (raw.builderImageId !== undefined) throw new Error("The retained pair has no compiler");
    return { ...identity, privateBridgeSelection: selection };
  }
  if (selection !== undefined) throw new Error("Unknown private Pixel bridge selection");
  const builderImageId = stringFrom(raw.builderImageId, positiveId, "observed compiler image ID");
  if (builderImageId === signerImageId) throw new Error("The enrolled signer and compiler require different boot images");
  return { ...identity, builderImageId };
}

async function readGuestIdentity(root: string, run: Run, checkout: string, independentSigner: boolean): Promise<GuestIdentity> {
  if (capture("git", ["rev-parse", "HEAD"], root) !== checkout) throw new Error("Guest Alpha commit differs from the reviewed main commit");
  if (!independentSigner && checkout !== run.commit && capture("git", ["rev-parse", "--verify", run.commit + "^{commit}"], root) !== run.commit) {
    throw new Error("The admitted Pixel product is absent from the signer checkout");
  }
  const app = path.join(root, alphaApp);
  const signingSources = pixelSigningSources(await readJson(path.join(app, "aosp/signing/alpha-key-manifest.json"), "Pixel key manifest"));
  const release = await readJson(path.join(app, "aosp/pixel10a-release.json"), "Pixel release descriptor");
  const channel = await readJson(path.join(app, "aosp/pixel10a-ota-channel.json"), "Pixel channel");
  const stock = objectFrom(objectFrom(channel.recovery, "Pixel recovery").stockFactoryImage, "stock factory image");
  const factory = path.join("/srv/factory", stringFrom(stock.filename, /^stallion-[a-z0-9.]+-factory-[a-f0-9]{8}\.zip$/, "factory filename"));
  const factorySha = stringFrom(stock.sha256, sha256, "factory SHA-256");
  if (await digest(factory) !== factorySha) throw new Error("Prepared Pixel factory archive differs from its release pin");
  const sdk = await readJson(path.join(root, "eliza.lock.json"), "Eliza pin");
  const sdkCommit = stringFrom(sdk.commit, commitSha, "Eliza commit");
  const sourceLock = path.join(root, ".eliza/packages/os/aosp/sources/pixel10a-stallion.json");
  const sourceLockSha256 = stringFrom(objectFrom(release.sourceLock, "release source lock").sha256, sha256, "source lock SHA-256");
  if (await digest(sourceLock) !== sourceLockSha256) throw new Error("Pixel source lock differs from its release pin");
  const launcher = await readJson(path.join(app, "aosp/signing/release-signer.json"), "launcher signer pin");
  const signerSha256 = stringFrom(launcher.signerSha256, sha256, "launcher signer SHA-256");
  const releaseSigner = objectFrom(release.signer, "Pixel release signer");
  const platformCertificateSha256 = stringFrom(releaseSigner.platformCertificateSha256, sha256, "Pixel platform certificate");
  if (releaseSigner.applicationCertificateSha256 !== signerSha256) {
    throw new Error("Pixel release descriptor does not pin the enrolled launcher certificate");
  }
  return { root, app, factory, sdkCommit, sourceLockSha256, signerSha256, platformCertificateSha256, signingSources };
}

async function readGuest(root: string, run: Run, checkout: string, independentSigner: boolean): Promise<Guest> {
  const base = await readGuestIdentity(root, run, checkout, independentSigner);
  const { app } = base;
  const purpose = run.purpose;
  const admission = purpose === "qualification" ? "qualification-check" : "enrollment-check";
  const admitted = objectFrom(JSON.parse(capture("pnpm", ["-s", "aosp", admission], app)), "reviewed Pixel enrollment");
  if (purpose === "release" && admitted.manifestUrl !== releaseManifestUrl) {
    throw new Error("Invalid production enrollment channel");
  }
  const historical = admitted.historical === undefined ? undefined : objectFrom(admitted.historical, "reviewed historical qualification");
  const inputs = historical?.objects;
  if (historical && (!Array.isArray(inputs) || inputs.length === 0 || inputs.length > 24)) throw new Error("Invalid private qualification evidence inventory");
  if (Array.isArray(inputs)) {
    for (const value of inputs) {
      const row = objectFrom(value, "private historical qualification object");
      const object = stringFrom(row.object, /^(?:pixel-builds\/48471311755\/1\/sign\/fastboot-image\.zip|pixel-(?:builds|qualification)\/[1-9]\d*\/[1-9]\d*(?:\/[1-9]\d*)?\/(?:build\/(?:receipt|enrollment)\.json|sign\/(?:receipt\.json|release-record\.json|ota\.zip))|signed\/os-ota\/[a-f0-9]{64}\/[a-f0-9]{32}\/ota\.zip|private\/pixel-bridges\/[a-f0-9]{64}\/[a-f0-9]{64}\/[a-f0-9]{32}\/(?:incremental\.zip|incremental\.json|verification\.json))$/, "qualification object path");
      artifact(row, object.startsWith("pixel-qualification/") ? qualificationBucket : releaseBucket, object);
    }
  }
  const manifestUrl = purpose === "qualification" ? qualificationManifestUrl(admitted.manifestUrl) : releaseManifestUrl;
  return { ...base, purpose, enrollment: {
    qualificationSha256: stringFrom(admitted.qualificationSha256, sha256, "enrollment approval SHA-256"),
    productMakefileSha256: stringFrom(admitted.productMakefileSha256, sha256, "enrollment makefile SHA-256"),
    manifestUrl, hosts: purpose === "release" ? stableOsHosts : [new URL(manifestUrl).hostname], product: productName, device: deviceName,
    certificateSha256: stringFrom(admitted.certificateSha256, sha256, "enrolled OS certificate"),
  } };
}

function buildNumber(run: Run) {
  return `alpha.${run.purpose === "qualification" ? "qual." : ""}${run.run}.${run.attempt}`;
}

function qualificationBinding(guest: Guest): QualificationBinding {
  return guest.purpose === "qualification" ? { purpose: guest.purpose, qualificationSha256: guest.enrollment.qualificationSha256 } : {};
}

/** Verifies the unique packaged launcher directly in the unsigned or signed target-files archive. */
export function verifyPixelLauncher(archive: string, expected: string, work: string) {
  const member = capture("unzip", ["-Z1", archive, "*/AlphaPhone.apk"], work);
  if (!/^(?:PRODUCT|SYSTEM|SYSTEM_EXT)\/priv-app\/AlphaPhone\/AlphaPhone\.apk$/.test(member)) throw new Error("Expected one privileged AlphaPhone launcher");
  const observed = capture("bash", ["-e", "-o", "pipefail", "-c", 'unzip -p "$1" "$2" | sha256sum', "launcher-digest", archive, member], work).split(/\s+/)[0];
  if (observed !== expected) throw new Error("Packaged launcher differs from the voice-qualified APK");
  return expected;
}

/** Binds the installed input defaults checked by launcher-check to the archive admitted for signing. */
export async function verifyPixelInputPackages(archive: string, out: string) {
  const entries = execFileSync("unzip", ["-Z1", archive], { encoding: "utf8", maxBuffer: 16 << 20 }).trimEnd().split("\n");
  if (entries.some(name => /\/(?:AlphaHeliBoardImeOverlay|HeliBoard)\.apk$/.test(name))) {
    throw new Error("The Pixel target files select a competing first-boot keyboard");
  }
  const apps = { LatinIME: "app/LatinIME/LatinIME.apk", SystemUI: "priv-app/SystemUI/SystemUI.apk" };
  const partitions = ["SYSTEM", "SYSTEM_EXT", "PRODUCT", "VENDOR", "ODM", "OEM"];
  const installed = new Map<string, string>();
  for (const partition of partitions) {
    const root = path.join(out, partition.toLowerCase());
    const overlays = path.join(root, "overlay");
    for (const relative of Object.values(apps)) {
      const apk = path.join(root, relative);
      if (existsSync(apk)) installed.set(`${partition}/${relative}`, apk);
    }
    if (existsSync(overlays)) {
      for (const name of await readdir(overlays, { recursive: true })) {
        if (/\.(apk|xml)$/.test(name)) installed.set(`${partition}/overlay/${name}`, path.join(overlays, name));
      }
    }
  }
  const prop = existsSync(path.join(out, "product/etc/build.prop")) ? "etc/build.prop" : "build.prop";
  installed.set(`PRODUCT/${prop}`, path.join(out, "product", prop));
  const inputs = entries.filter(name => name === "PRODUCT/etc/build.prop" || name === "PRODUCT/build.prop" ||
    (partitions.includes(name.split("/", 1)[0] ?? "") && /^[A-Z_]+\/overlay\/.*\.(apk|xml)$/.test(name)));
  for (const [name, relative] of Object.entries(apps)) {
    const paths = partitions.map(partition => `${partition}/${relative}`);
    const members = entries.filter(entry => paths.includes(entry));
    const [member] = members;
    if (members.length !== 1 || !member || !/^(?:SYSTEM|SYSTEM_EXT|PRODUCT)\//.test(member)) {
      throw new Error(`The Pixel target files require one packaged ${name}`);
    }
    inputs.push(member);
  }
  const gesture = "PRODUCT/overlay/NavigationBarModeGestural/NavigationBarModeGesturalOverlay.apk";
  if (!inputs.includes(gesture)) throw new Error(`Missing compiled input default ${gesture}`);
  for (const member of inputs) {
    const file = installed.get(member);
    if (!file || !/^[\w.+/-]+$/.test(member)) throw new Error(`Unexpected or duplicate input default ${member}`);
    installed.delete(member);
    const archived = capture("bash", ["-e", "-o", "pipefail", "-c", 'unzip -p "$1" "$2" | sha256sum', "input-defaults", archive, member], out).split(/\s+/)[0];
    if (archived !== await digest(file)) throw new Error(`Packaged input default differs from the inspected product: ${member}`);
  }
  if (installed.size) throw new Error(`Missing compiled input defaults: ${[...installed.keys()].join(", ")}`);
}

/** Reads the compiled updater resources in the exact target-files archive. */
async function verifyUpdaterEnrollment(archive: string, work: string, guest: Guest, run: Run, signedCopy?: string) {
  return verifyImageUpdater({ archive, work, profile: guest.enrollment,
    ...(guest.purpose === "qualification" ? { expectedIncremental: buildNumber(run) } : {}),
    ...(signedCopy === undefined ? {} : { output: signedCopy }) });
}

function isUpdaterVersionCode(code: unknown): code is number {
  return typeof code === "number" && Number.isSafeInteger(code) && code > 37 && code <= 2147483647;
}

/** Checks the privileged updater in the exact target files before an image is built or signed. */
export async function verifyImageUpdater({ archive, work, profile, expectedIncremental, output, aapt = "aapt" }: {
  readonly archive: string; readonly work: string; readonly profile: ImageUpdaterProfile;
  readonly expectedIncremental?: string; readonly output?: string; readonly aapt?: string;
}) {
  const props = capture("unzip", ["-p", "-UU", archive, "SYSTEM/build.prop"], work);
  const dates = props.split(/\r?\n/).filter((line) => line.startsWith("ro.build.date.utc="));
  const date = dates.length === 1 ? /^ro\.build\.date\.utc=([1-9][0-9]*)$/.exec(dates[0] ?? "")?.[1] : undefined;
  const os = await import("@elizaos/os");
  const expectedVersionCode = date === undefined ? undefined : os.systemUpdaterVersionCode(Number(date));
  if (!isUpdaterVersionCode(expectedVersionCode)) throw new Error("The Pixel build date cannot identify a strictly ordered Android updater version");
  if (expectedIncremental !== undefined) {
    const incrementals = props.split(/\r?\n/).filter((line) => line.startsWith("ro.build.version.incremental="));
    if (incrementals.length !== 1 || incrementals[0] !== `ro.build.version.incremental=${expectedIncremental}`) {
      throw new Error("Pixel qualification build number is missing or differs from this attempt");
    }
  }
  const entries = capture("unzip", ["-Z1", archive, "*/ElizaSystemUpdater.apk"], work).split("\n");
  const [entry] = entries;
  if (entries.length !== 1 || entry === undefined || !/^(?:SYSTEM|PRODUCT|SYSTEM_EXT)\/priv-app\/ElizaSystemUpdater\/ElizaSystemUpdater\.apk$/.test(entry)) {
    throw new Error("Expected one privileged ElizaSystemUpdater APK in the Pixel target files");
  }
  const apk = path.join(work, "enrollment-updater.apk");
  const bytes = execFileSync("unzip", ["-p", "-UU", archive, entry], { maxBuffer: 16 << 20, stdio: ["ignore", "pipe", "pipe"], env: environment() });
  await writeFile(apk, bytes, { flag: "wx", mode: 0o600 });
  try {
    verifyCompiledUpdater(os, apk, work, { ...profile, versionCode: expectedVersionCode }, aapt);
    if (output !== undefined) await link(apk, output);
    return entry;
  } finally {
    await rm(apk, { force: true });
  }
}

/** Verifies the package Android will replace on a historical production Pixel. */
export function verifiedUpdaterPackage(apk: string, work: string, platformCertificateSha256: string) {
  const badging = capture("aapt", ["dump", "badging", apk], work);
  const version = /^package: name='ai\.eliza\.systemupdater' versionCode='([1-9][0-9]*)'/m.exec(badging);
  const versionCode = Number(version?.[1]);
  if (!isUpdaterVersionCode(versionCode)) {
    throw new Error("Expected a system updater newer than the shipped Android 17 package");
  }
  const signerSha256 = readSingleApkSignerSha256(apk, "apksigner");
  if (signerSha256 !== platformCertificateSha256) throw new Error("System updater signer differs from the Pixel platform certificate");
  return { packageName: "ai.eliza.systemupdater", versionCode, signerSha256 };
}

type UpdaterManifestParser = Pick<typeof ElizaOs, "parseXmlTree" | "parseAaptAttributeValue">;
type UpdaterManifestNode = ReturnType<UpdaterManifestParser["parseXmlTree"]>;

function hasUpdaterFilter(component: UpdaterManifestNode, action: string, category?: string) {
  return component.children.some(filter => filter.name === "intent-filter" &&
    filter.children.every(child => child.name === "action" || child.name === "category") &&
    filter.children.some(child => child.name === "action" && child.attrs.name === action) &&
    (category === undefined || filter.children.some(child => child.name === "category" && child.attrs.name === category)));
}

function requireUpdaterComponents(parser: UpdaterManifestParser, tree: string, enabledResource: string) {
  const androidTree = tree.split("\n").filter(line => !/^\s*A: /.test(line) || /^\s*A: android:\w+\(0x01[0-9a-f]{6}\)=/.test(line)).join("\n");
  const roots = parser.parseXmlTree(androidTree, { decodeAttribute: parser.parseAaptAttributeValue }).children;
  const [manifest] = roots;
  const applications = manifest?.children.filter(child => child.name === "application") ?? [];
  const [app] = applications;
  if (roots.length !== 1 || manifest?.name !== "manifest" || applications.length !== 1 || !app ||
      ![undefined, "true", enabledResource].includes(app.attrs.enabled) ||
      (app.attrs.hasCode !== undefined && app.attrs.hasCode !== "true")) {
    throw new Error("The compiled Pixel updater requires one enabled application");
  }
  const sdks = manifest.children.filter(child => child.name === "uses-sdk");
  const sdk = sdks[0]?.attrs;
  const minimum = Number(sdk?.minSdkVersion);
  if (sdks.length !== 1 || !Number.isInteger(minimum) || minimum < 1 || minimum > 37 ||
      sdk?.targetSdkVersion !== "37" || (sdk.maxSdkVersion !== undefined && !(Number(sdk.maxSdkVersion) >= 37))) {
    throw new Error("The compiled Pixel updater must support Android 17 and target API 37");
  }
  for (const name of ["INTERNET", "ACCESS_NETWORK_STATE", "RECEIVE_BOOT_COMPLETED", "ACCESS_CACHE_FILESYSTEM", "REBOOT", "READ_PHONE_STATE"]) {
    if (!manifest.children.some(child => child.name === "uses-permission" && child.attrs.name === "android.permission." + name &&
        child.attrs.maxSdkVersion === undefined)) throw new Error("Missing compiled Pixel updater permission " + name);
  }
  const component = (kind: "activity" | "service" | "receiver", name: string, exported: boolean) => {
    const matches = app.children.filter(child => [name, "." + name, "ai.eliza.systemupdater." + name].includes(child.attrs.name ?? ""));
    const [node] = matches;
    if (matches.length !== 1 || node?.name !== kind || node.attrs.enabled !== enabledResource || node.attrs.exported !== String(exported)) {
      throw new Error("Invalid compiled Pixel updater component " + name);
    }
    return node;
  };
  const activity = component("activity", "UpdateActivity", true);
  if (activity.attrs.permission !== undefined || app.attrs.permission !== undefined ||
      !hasUpdaterFilter(activity, "android.settings.SYSTEM_UPDATE_SETTINGS", "android.intent.category.DEFAULT")) {
    throw new Error("Invalid compiled Pixel updater Settings activity");
  }
  if (component("service", "SystemUpdateJob", true).attrs.permission !== "android.permission.BIND_JOB_SERVICE") {
    throw new Error("Invalid compiled Pixel updater job permission");
  }
  const boot = component("receiver", "SystemUpdateJob$Boot", false);
  if (boot.attrs.permission !== undefined || !hasUpdaterFilter(boot, "android.intent.action.BOOT_COMPLETED") ||
      !hasUpdaterFilter(boot, "android.intent.action.MY_PACKAGE_REPLACED")) {
    throw new Error("Invalid compiled Pixel updater scheduling receiver");
  }
}

/** Reads the updater's actual APK manifest and resources on the build and signing hosts. */
export function verifyCompiledUpdater(parser: UpdaterManifestParser, apk: string, work: string, approval: ImageUpdaterProfile & { readonly versionCode: number }, aapt = "aapt") {
  const tree = capture(aapt, ["dump", "xmltree", apk, "AndroidManifest.xml"], work);
  const root = /(?:^|\n)  E: manifest [^\n]*\n((?:    A: [^\n]*(?:\n|$))+)/.exec(tree)?.[1] ?? "";
  const code = /^    A: android:versionCode\(0x0101021b\)=\(type 0x1[01]\)(0x[0-9a-f]+)$/m.exec(root)?.[1];
  if (!/^    A: package="ai\.eliza\.systemupdater"(?: |$)/m.test(root) || Number(code) !== approval.versionCode || /^    A: android:versionCodeMajor\(/m.test(root)) {
    throw new Error("The compiled Pixel updater package version differs from the OS build date");
  }
  const table = capture(aapt, ["dump", "--values", "resources", apk], work);
  const values = [...table.matchAll(/^[ \t]*resource (0x[0-9a-f]+) ai\.eliza\.systemupdater:bool\/os_update_enabled: (.+)$/gm)];
  const [enabled] = values;
  if (values.length !== 1 || !enabled?.[1] || !enabled[2]?.startsWith("t=0x12 d=0xffffffff ")) {
    throw new Error("The compiled OS updater must be enabled");
  }
  requireUpdaterComponents(parser, tree, "@" + enabled[1]);
  const identity = [...table.matchAll(/^[ \t]*resource 0x[0-9a-f]+ ai\.eliza\.systemupdater:string\/os_update_(manifest|ota_certificate|owner_certificate|product|device): ([^\r\n]*)\r?\n([^\r\n]*)$/gm)];
  const valueOf = (name: string) => {
    const resource = identity.find(([, resource, type]) => resource === name && type?.startsWith("t=0x03 "));
    return /\(string(?:8|16)\) "([^"\r\n]*)"$/.exec(resource?.[3] ?? "")?.[1];
  };
  if (valueOf("product") !== approval.product || valueOf("device") !== approval.device ||
      valueOf("manifest") !== approval.manifestUrl || valueOf("ota_certificate") !== approval.certificateSha256) {
    throw new Error("The compiled Pixel updater has different channel or certificate pins");
  }
  const arrays = [...table.matchAll(/^[ \t]*resource 0x[0-9a-f]+ ai\.eliza\.systemupdater:array\/os_update_hosts: <bag>[^\r\n]*\r?\n[ \t]*Parent=[^\r\n]*, Count=([0-9]+)\r?\n((?:[ \t]*#[^\r\n]*(?:\r?\n|$))*)/gm)];
  const hosts = [...(arrays[0]?.[2] ?? "").matchAll(/^[ \t]*#[0-9]+ \(Key=0x[0-9a-f]+\): \(string(?:8|16)\) "([a-z0-9.-]+)"\r?$/gm)].map(row => row[1]).sort();
  const expectedHosts = approval.hosts;
  if (arrays.length !== 1 || Number(arrays[0]?.[1]) !== expectedHosts.length || hosts.join() !== [...expectedHosts].sort().join()) {
    throw new Error("The compiled Pixel updater has a different download host list");
  }
  const owner = valueOf("owner_certificate");
  const der = Buffer.from(owner ?? "", "base64");
  if (identity.length !== 5 || der.length === 0 || der.toString("base64") !== owner ||
      createHash("sha256").update(der).digest("hex") !== approval.certificateSha256) {
    throw new Error("The compiled Pixel updater has a missing or mismatched owner certificate");
  }
}

async function confirmEnrollmentReceipt(approval: UpdaterEnrollment, file: string) {
  const evidence = await readJson(file, "applied enrollment receipt");
  if (evidence.outcome !== "EnrollmentWritten" || evidence.product !== productName || evidence.device !== deviceName
    || evidence.productMakefileBefore !== approval.productMakefileSha256 || evidence.manifestUrl !== approval.manifestUrl
    || !isDeepStrictEqual(evidence.hosts, approval.hosts) || evidence.otaCertificateSha256 !== approval.certificateSha256) {
    throw new Error("The applied Pixel enrollment differs from its approved identity");
  }
}

/** Holds a staged product to the reviewed source lock and launcher, staged with the updater disabled before any enrollment is applied. */
async function assertProductionStage(productFile: string, guest: Guest, launcherSha256: string) {
  const product = await readJson(productFile, "staged Pixel product");
  if (product.lunch !== "alpha_stallion_phone-cp2a-user" || product.sourceLock !== guest.sourceLockSha256 ||
      objectFrom(product.launcher, "staged launcher").apkSha256 !== launcherSha256 ||
      objectFrom(product.systemUpdater, "staged updater").enabled !== false) {
    throw new Error("Staged Pixel product differs from the reviewed release inputs, staged before enrollment with the updater disabled");
  }
}

const PIXEL_BUILD_MAKE_TARGETS = [
  "target-files-package",
  "apexd_host",
  "deapexer",
  "debugfs",
  "fsck.erofs",
  "dist",
] as const;

/** Returns the AOSP `m` command that builds the Pixel 10a target-files archive alongside the host APEX tools required by `launcher-check --out`. */
export function pixelBuildMakeCommand(): string {
  return `source build/envsetup.sh; lunch alpha_stallion_phone-cp2a-user; m ${PIXEL_BUILD_MAKE_TARGETS.join(" ")}`;
}

export const PIXEL_BUILD_DIST_DIR = "out/dist";

/** Returns the build environment for `m`, activating ABFS ninjago and deterministic host/user metadata when ABFS is mounted. */
export function pixelBuildEnvironment(options: {
  readonly buildNumber: string;
  readonly buildDateUtc: string;
  readonly distDir: string;
  readonly abfs: boolean;
}): Record<string, string> {
  return {
    BUILD_NUMBER: options.buildNumber,
    BUILD_DATETIME: options.buildDateUtc,
    DIST_DIR: options.distDir,
    ...(options.abfs ? {
      SOONG_NINJA: "ninjago",
      BUILD_HOSTNAME: "abfs-builder",
      BUILD_USERNAME: "abfs-builder",
      SKIP_ABFS_COERCE: "1",
    } : {}),
  };
}

/** Builds the strictly sanitized, deterministic environment passed to `m` so volatile host vars never bust ABFS ninjago cache keys. */
export function pixelBuildProcessEnvironment(options: {
  readonly baseEnv: NodeJS.ProcessEnv;
  readonly buildNumber: string;
  readonly buildDateUtc: string;
  readonly distDir?: string;
  readonly abfs: boolean;
}): Record<string, string> {
  const distDir = options.distDir ?? PIXEL_BUILD_DIST_DIR;
  const env: Record<string, string> = {
    PATH: options.baseEnv.PATH ?? "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
    HOME: options.baseEnv.HOME ?? "/root",
    USER: options.abfs ? "abfs-builder" : (options.baseEnv.USER ?? "root"),
    SHELL: "/bin/bash",
    TERM: "dumb",
    LANG: "C.UTF-8",
    LC_ALL: "C",
    TMPDIR: "/tmp",
    ...pixelBuildEnvironment({
      buildNumber: options.buildNumber,
      buildDateUtc: options.buildDateUtc,
      distDir,
      abfs: options.abfs,
    }),
  };
  if (options.baseEnv.JAVA_HOME) env.JAVA_HOME = options.baseEnv.JAVA_HOME;
  return env;
}

type AbfsTreeEntry =
  | { readonly path: string; readonly kind: "dir"; readonly hash: string }
  | { readonly path: string; readonly kind: "file"; readonly hash: string; readonly mode: number }
  | { readonly path: string; readonly kind: "symlink"; readonly target: string };

type AbfsTreeManifest = {
  readonly schema: "alpha-pixel-abfs-tree/v1";
  readonly sourceKey: string;
  readonly entries: readonly AbfsTreeEntry[];
};

export type AbfsOutManifest = {
  readonly schema: "alpha-pixel-abfs-out/v1";
  readonly outKey: string;
  readonly sourceKey: string;
  readonly purpose: Purpose;
  readonly nativeUi: boolean;
  readonly outHash: string;
  readonly buildNumber: string;
  readonly savedAt: string;
};

const abfsBinary = path.join(abfsBinDir, "abfs");
const abfsHashPattern = /^[0-9a-f]{40}$/;
export const ABFS_OUT_MIN_FREE_BYTES = 150 * 1024 * 1024 * 1024;
const abfsSkippedTopLevel = new Set([".ctrl", ".abfs.sock", ".abfs.socket", ".abfs.mount-details", ".abfs_mismatches", ".ninjago.conf", "out"]);
const abfsSkippedVendor = new Set(["alphaphone", "abfs"]);
const abfsOutSaveScrubPaths = [
  ".lock",
  "dist",
  "soong/.temp",
  "target/product/stallion/obj/PACKAGING/target_files_intermediates",
] as const;
const abfsOutRestoreScrubPaths = [
  ...abfsOutSaveScrubPaths,
  "soong/build_number.txt",
  "build_date.txt",
  "target/product/stallion/product.img",
  "target/product/stallion/system.img",
  "target/product/stallion/vbmeta.img",
  "target/product/stallion/vbmeta_system.img",
  "target/product/stallion/vbmeta_vendor.img",
  "target/product/stallion/product/priv-app/AlphaPhone",
  "target/product/stallion/product/priv-app/ElizaSystemUpdater",
  "target/product/stallion/system/priv-app/ElizaSystemUpdater",
  "target/product/stallion/system_ext/priv-app/ElizaSystemUpdater",
] as const;

/** Computes the cache key isolating persistent CASFS `out/` snapshots by source lock, purpose, and native-UI mode. */
export function abfsOutCacheKey(options: {
  readonly sourceKey: string;
  readonly purpose: Purpose;
  readonly nativeUi: boolean;
}): string {
  return createHash("sha256")
    .update(`alpha-pixel-abfs-out/v1\n${options.sourceKey}\n${productName}\n${options.purpose}\n${String(options.nativeUi)}`)
    .digest("hex");
}

/** Validates a cached CASFS `out/` manifest against the expected cache key, source key, purpose, and native-UI mode. */
export function parseAbfsOutManifest(
  raw: JsonRecord,
  expected: {
    readonly outKey: string;
    readonly sourceKey: string;
    readonly purpose: Purpose;
    readonly nativeUi: boolean;
  },
): AbfsOutManifest {
  if (
    raw.schema !== "alpha-pixel-abfs-out/v1" ||
    raw.outKey !== expected.outKey ||
    raw.sourceKey !== expected.sourceKey ||
    raw.purpose !== expected.purpose ||
    raw.nativeUi !== expected.nativeUi ||
    typeof raw.buildNumber !== "string" ||
    raw.buildNumber.length === 0 ||
    typeof raw.savedAt !== "string" ||
    raw.savedAt.length === 0
  ) {
    throw new Error("Invalid cached ABFS out manifest");
  }
  const outHash = stringFrom(raw.outHash, abfsHashPattern, "ABFS out hash");
  return {
    schema: "alpha-pixel-abfs-out/v1",
    outKey: expected.outKey,
    sourceKey: expected.sourceKey,
    purpose: expected.purpose,
    nativeUi: expected.nativeUi,
    outHash,
    buildNumber: raw.buildNumber,
    savedAt: raw.savedAt,
  };
}

async function scrubAbfsOutPaths(outDir: string, relativePaths: readonly string[]): Promise<void> {
  if (!existsSync(outDir)) return;
  for (const rel of relativePaths) {
    await rm(path.join(outDir, rel), { recursive: true, force: true });
  }
  for (const entry of await readdir(outDir)) {
    if (entry.startsWith("error.log")) {
      await rm(path.join(outDir, entry), { recursive: true, force: true });
    }
  }
}

async function pruneStaleAbfsOutManifests(stateDir: string, keepFile: string): Promise<void> {
  if (!existsSync(stateDir)) return;
  const keepName = path.basename(keepFile);
  for (const entry of await readdir(stateDir)) {
    if (entry.startsWith("out-") && entry.endsWith(".json") && entry !== keepName) {
      await rm(path.join(stateDir, entry), { force: true });
    }
  }
}

/** Restores a cached CASFS `out/` snapshot and scrubs volatile per-build artifacts, falling back cleanly on corruption or error. */
export async function restoreAbfsOutCache(options: {
  readonly manifestPath: string;
  readonly outDir: string;
  readonly expected: {
    readonly outKey: string;
    readonly sourceKey: string;
    readonly purpose: Purpose;
    readonly nativeUi: boolean;
  };
  readonly setHash: (hash: string, dir: string) => void;
  readonly log?: (message: string) => void;
}): Promise<boolean> {
  if (!existsSync(options.manifestPath)) return false;
  const log = options.log ?? logAbfs;
  try {
    const manifest = parseAbfsOutManifest(await readJson(options.manifestPath, "cached ABFS out manifest"), options.expected);
    log(`Restoring warm CASFS out/ (${options.expected.outKey.slice(0, 12)}, from ${manifest.buildNumber})`);
    await rm(options.outDir, { recursive: true, force: true });
    await mkdir(options.outDir, { recursive: true, mode: 0o755 });
    options.setHash(manifest.outHash, options.outDir);
    await scrubAbfsOutPaths(options.outDir, abfsOutRestoreScrubPaths);
    return true;
  } catch (err) {
    log(`Warm CASFS out/ restore failed, falling back to clean out/: ${err instanceof Error ? err.message : String(err)}`);
    await rm(options.manifestPath, { force: true });
    await rm(options.outDir, { recursive: true, force: true });
    return false;
  }
}

/** Snapshots a verified CASFS `out/` directory to a manifest after enforcing the free-space guard and scrubbing temporary build files. */
export async function saveAbfsOutCache(options: {
  readonly stateDir: string;
  readonly manifestPath: string;
  readonly outDir: string;
  readonly cacheRoot: string;
  readonly expected: {
    readonly outKey: string;
    readonly sourceKey: string;
    readonly purpose: Purpose;
    readonly nativeUi: boolean;
  };
  readonly buildNumber: string;
  readonly captureHash: (dir: string) => string;
  readonly freeBytes?: () => Promise<number>;
  readonly minFreeBytes?: number;
  readonly log?: (message: string) => void;
}): Promise<boolean> {
  const log = options.log ?? logAbfs;
  const minFreeBytes = options.minFreeBytes ?? ABFS_OUT_MIN_FREE_BYTES;
  try {
    if (!existsSync(options.outDir)) return false;
    const readFreeBytes = options.freeBytes ?? (async () => {
      const stats = await statfs(options.cacheRoot);
      return Number(stats.bavail) * Number(stats.bsize);
    });
    let available = await readFreeBytes();
    if (available < minFreeBytes) {
      await pruneStaleAbfsOutManifests(options.stateDir, options.manifestPath);
      available = await readFreeBytes();
      if (available < minFreeBytes) {
        log(`Skipping CASFS out/ snapshot: ${Math.floor(available / (1024 ** 3))} GiB free < ${Math.floor(minFreeBytes / (1024 ** 3))} GiB threshold`);
        return false;
      }
    }
    await scrubAbfsOutPaths(options.outDir, abfsOutSaveScrubPaths);
    const outHash = stringFrom(options.captureHash(options.outDir), abfsHashPattern, "CASFS out hash");
    const manifest: AbfsOutManifest = {
      schema: "alpha-pixel-abfs-out/v1",
      outKey: options.expected.outKey,
      sourceKey: options.expected.sourceKey,
      purpose: options.expected.purpose,
      nativeUi: options.expected.nativeUi,
      outHash,
      buildNumber: options.buildNumber,
      savedAt: new Date().toISOString(),
    };
    const tmpManifest = `${options.manifestPath}.${process.pid}.tmp`;
    await writeFile(tmpManifest, `${JSON.stringify(manifest, null, 2)}\n`, { mode: 0o600 });
    await rename(tmpManifest, options.manifestPath);
    log(`Saved warm CASFS out/ snapshot (${options.expected.outKey.slice(0, 12)}, hash ${outHash.slice(0, 12)})`);
    return true;
  } catch (err) {
    log(`Failed to save CASFS out/ snapshot (continuing with verified build): ${err instanceof Error ? err.message : String(err)}`);
    return false;
  }
}

/** Runs `runMake` and retries once on a clean `out/` if an incremental build with restored CASFS `out/` fails; returns whether the restored `out/` produced the build. */
export async function runPixelMakeWithAbfsFallback(options: {
  readonly restoredOut: boolean;
  readonly prepareDist: () => Promise<void>;
  readonly resetOut: () => Promise<void>;
  readonly runMake: () => void;
  readonly log?: (message: string) => void;
}): Promise<boolean> {
  const log = options.log ?? logAbfs;
  await options.prepareDist();
  try {
    options.runMake();
    return options.restoredOut;
  } catch (err) {
    if (!options.restoredOut) throw err;
    log(`Incremental build with restored CASFS out/ failed (${err instanceof Error ? err.message : String(err)}); retrying once with clean out/`);
    await options.resetOut();
    await options.prepareDist();
    options.runMake();
    return false;
  }
}

/** Runs post-build verification on a build and invalidates a restored CASFS `out/` manifest best-effort if any check fails so stale artifacts cannot poison future builds. */
export async function withRestoredOutVerificationGuard<T>(options: {
  readonly usedRestoredOut: boolean;
  readonly resetOut: () => Promise<void>;
  readonly verify: () => Promise<T>;
  readonly log?: (message: string) => void;
}): Promise<T> {
  const log = options.log ?? logAbfs;
  try {
    return await options.verify();
  } catch (err) {
    if (options.usedRestoredOut) {
      try {
        log("Post-build verification failed on restored CASFS out/; invalidating cached out/ manifest");
        await options.resetOut();
      } catch (resetErr) {
        log(`Failed to invalidate restored CASFS out/ manifest: ${resetErr instanceof Error ? resetErr.message : String(resetErr)}`);
      }
    }
    throw err;
  }
}

function abfsAvailable(): boolean {
  return process.env.ALPHA_PIXEL_ABFS !== "0" &&
    existsSync(abfsBinary) &&
    existsSync(path.join(abfsBinDir, "ninjago")) &&
    existsSync(abfsCacheDevice);
}

function abfsFlags(): readonly string[] {
  return [
    "--abfs-base-dir", path.join(abfsCacheRoot, "abfs"),
    "--local-only",
    "--cache-dir", path.join(abfsCacheRoot, "cache"),
    "--kv", `log-dir=${path.join(abfsCacheRoot, "logs")}`,
  ];
}

function runAbfs(args: readonly string[], cwd = "/") {
  runCommand(abfsBinary, [...abfsFlags(), ...args], cwd);
}

function captureAbfs(args: readonly string[], cwd = "/"): string {
  return capture(abfsBinary, [...abfsFlags(), ...args], cwd);
}

async function abfsSourceKey(guest: Guest): Promise<string> {
  const hash = createHash("sha256");
  hash.update(`alpha-pixel-abfs-source/v1\n${guest.sourceLockSha256}\n${guest.sdkCommit}\n`);
  for (const sdkPatch of ["soong-app-native", "recovery-postinstall-snapshots"] as const) {
    hash.update(await readFile(fileURLToPath(import.meta.resolve(`@elizaos/os/aosp/patches/${sdkPatch}/manifest.json`))));
    hash.update(await readFile(fileURLToPath(import.meta.resolve(`@elizaos/os/aosp/patches/${sdkPatch}/${sdkPatch}.patch`))));
  }
  const patchIndexFile = path.join(guest.app, "aosp/branding/pixel-image-patches.json");
  const patchIndexBytes = await readFile(patchIndexFile);
  hash.update(patchIndexBytes);
  const selected: unknown = JSON.parse(patchIndexBytes.toString("utf8"));
  if (!Array.isArray(selected)) throw new Error("Invalid pixel-image-patches.json");
  for (const rel of selected) {
    const patchRel = stringFrom(rel, /^[a-zA-Z0-9._/-]+$/, "Pixel image patch path");
    const patchFile = path.join(guest.app, "aosp/branding", patchRel);
    const manifestFile = path.join(path.dirname(patchFile), "manifest.json");
    hash.update(await readFile(manifestFile));
    hash.update(await readFile(patchFile));
  }
  const abfsManifest = path.join("/opt/alpha-abfs", "manifest.json");
  if (existsSync(abfsManifest)) hash.update(await readFile(abfsManifest));
  return hash.digest("hex");
}

function isSafeAbfsEntryPath(rel: string): boolean {
  if (!rel || rel.startsWith("/") || rel.includes("\0")) return false;
  const parts = rel.split("/");
  if (parts.length > 2) return false;
  if (parts.some((part) => !part || part === "." || part === "..")) return false;
  if (parts.length === 2 && parts[0] !== "vendor") return false;
  return true;
}

async function captureAbfsTreeManifest(mountRoot: string, sourceKey: string): Promise<AbfsTreeManifest> {
  const entries: AbfsTreeEntry[] = [];
  const collect = async (dirRel: string, skip: ReadonlySet<string>) => {
    const absDir = dirRel ? path.join(mountRoot, dirRel) : mountRoot;
    const names = (await readdir(absDir)).sort();
    for (const name of names) {
      if (skip.has(name)) continue;
      const rel = dirRel ? `${dirRel}/${name}` : name;
      if (dirRel === "" && name === "vendor") {
        await collect("vendor", abfsSkippedVendor);
        continue;
      }
      const full = path.join(mountRoot, rel);
      const info = await lstat(full);
      if (info.isSymbolicLink()) {
        entries.push({ path: rel, kind: "symlink", target: await readlink(full) });
      } else if (info.isDirectory()) {
        const hash = stringFrom(captureAbfs(["hash", full], mountRoot), abfsHashPattern, `CASFS dir hash for ${rel}`);
        entries.push({ path: rel, kind: "dir", hash });
      } else if (info.isFile()) {
        const hash = stringFrom(captureAbfs(["hash", full], mountRoot), abfsHashPattern, `CASFS file hash for ${rel}`);
        entries.push({ path: rel, kind: "file", hash, mode: info.mode & 0o777 });
      }
    }
  };
  await collect("", abfsSkippedTopLevel);
  return { schema: "alpha-pixel-abfs-tree/v1", sourceKey, entries };
}

export function parseAbfsTreeManifest(raw: JsonRecord, expectedKey: string): AbfsTreeManifest {
  if (raw.schema !== "alpha-pixel-abfs-tree/v1" || raw.sourceKey !== expectedKey || !Array.isArray(raw.entries)) {
    throw new Error("Invalid cached ABFS tree manifest");
  }
  const entries: AbfsTreeEntry[] = raw.entries.map((item) => {
    const row = objectFrom(item, "ABFS tree entry");
    const entryPath = stringFrom(row.path, /^[^\0]+$/, "ABFS entry path");
    if (!isSafeAbfsEntryPath(entryPath)) throw new Error(`Unsafe ABFS tree entry path: ${entryPath}`);
    if (row.kind === "dir") {
      return { path: entryPath, kind: "dir", hash: stringFrom(row.hash, abfsHashPattern, "ABFS dir hash") };
    }
    if (row.kind === "file") {
      const mode = typeof row.mode === "number" && Number.isSafeInteger(row.mode) && row.mode >= 0 && row.mode <= 0o777 ? row.mode : 0o644;
      return { path: entryPath, kind: "file", hash: stringFrom(row.hash, abfsHashPattern, "ABFS file hash"), mode };
    }
    if (row.kind === "symlink" && typeof row.target === "string" && row.target.length > 0) {
      return { path: entryPath, kind: "symlink", target: row.target };
    }
    throw new Error(`Invalid ABFS tree entry for ${entryPath}`);
  });
  return { schema: "alpha-pixel-abfs-tree/v1", sourceKey: expectedKey, entries };
}

async function restoreAbfsTreeManifest(mountRoot: string, manifest: AbfsTreeManifest) {
  for (const entry of manifest.entries) {
    const full = path.join(mountRoot, entry.path);
    await mkdir(path.dirname(full), { recursive: true });
    if (entry.kind === "dir") {
      await mkdir(full);
      runAbfs(["hash", "--set", entry.hash, full], mountRoot);
    } else if (entry.kind === "file") {
      await writeFile(full, "");
      await chmod(full, entry.mode);
      runAbfs(["hash", "--set", entry.hash, full], mountRoot);
    } else {
      await symlink(entry.target, full);
    }
  }
}

const abfsShardedDirs = new Set(["prebuilts", "frameworks", "packages", "system", "external", ".repo", "vendor"]);

async function runCommandAsync(program: string, args: readonly string[], cwd: string): Promise<void> {
  await new Promise<void>((resolve, reject) => {
    const child = spawnCommand(program, args, cwd);
    child.once("error", reject);
    child.once("exit", (code, signal) => {
      if (code === 0) resolve();
      else reject(new Error(`${program} exited with ${signal ? `signal ${signal}` : `code ${String(code)}`}`));
    });
  });
}

/** Copies a pristine AOSP tree into a mounted CASFS directory in parallel using POSIX `cp -RPp`, avoiding upstream `abfs importer`'s double-close bug. */
export async function importAbfsTree(sourceRoot: string, mountRoot: string, workers = 32): Promise<void> {
  const tasks: { readonly src: string; readonly dst: string }[] = [];
  const topNames = (await readdir(sourceRoot)).sort();
  for (const name of topNames) {
    if (abfsSkippedTopLevel.has(name)) continue;
    const src = path.join(sourceRoot, name);
    const dst = path.join(mountRoot, name);
    const info = await lstat(src);
    if (info.isDirectory() && abfsShardedDirs.has(name)) {
      await mkdir(dst, { recursive: true, mode: info.mode & 0o777 });
      const children = (await readdir(src)).sort();
      for (const child of children) {
        if (name === "vendor" && abfsSkippedVendor.has(child)) continue;
        tasks.push({ src: path.join(src, child), dst: path.join(dst, child) });
      }
    } else {
      tasks.push({ src, dst });
    }
  }
  let next = 0;
  let failure: Error | undefined;
  const concurrency = Math.max(1, Math.min(workers, tasks.length));
  await Promise.all(
    Array.from({ length: concurrency }, async () => {
      while (failure === undefined) {
        const index = next++;
        if (index >= tasks.length) return;
        const item = tasks[index];
        if (!item) return;
        try {
          await runCommandAsync("cp", ["-RPp", "--", item.src, item.dst], "/");
        } catch (err) {
          failure = err instanceof Error ? err : new Error(String(err));
          return;
        }
      }
    }),
  );
  if (failure !== undefined) throw failure;
}

function sleepMs(ms: number): Promise<void> {
  return Effect.runPromise(Effect.sleep(`${ms} millis`));
}

function logAbfs(message: string) {
  process.stderr.write(`[abfs] ${message}\n`);
}

async function waitForCacheman(child: ChildProcess, timeoutMs = 60_000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (child.exitCode !== null) throw new Error(`ABFS cacheman exited early with code ${child.exitCode}`);
    try {
      captureAbfs(["cacheman", "ping"]);
      return;
    } catch {
      await sleepMs(500);
    }
  }
  throw new Error("Timed out waiting for local-only ABFS cacheman to become ready");
}

async function stopCacheman(child: ChildProcess | undefined) {
  if (!child || child.exitCode !== null) return;
  const exited = new Promise<void>((resolve) => {
    child.once("exit", () => resolve());
  });
  child.kill("SIGINT");
  await Promise.race([exited, sleepMs(30_000)]);
  if (child.exitCode === null) {
    child.kill("SIGKILL");
    await Promise.race([exited, sleepMs(5_000)]);
  }
}

function unmountCasfsQuietly(mountRoot: string) {
  try {
    runAbfs(["unmount", mountRoot]);
    return;
  } catch {
    try {
      runCommand("umount", ["-l", mountRoot], "/");
    } catch {
      return;
    }
  }
}

async function withAbfsWorkspace<T>(
  guest: Guest,
  options: { readonly nativeUi: boolean },
  perform: (workspace: {
    readonly enabled: boolean;
    readonly buildRoot: string;
    readonly prepareForBuild: (stagedDir: string) => Promise<void>;
    readonly restoreOut: () => Promise<boolean>;
    readonly resetOut: () => Promise<void>;
    readonly saveOut: (buildNumber: string) => Promise<boolean>;
  }) => Promise<T>,
): Promise<T> {
  if (!abfsAvailable()) {
    return perform({
      enabled: false,
      buildRoot: aospRoot,
      prepareForBuild: () => Promise.resolve(),
      restoreOut: () => Promise.resolve(false),
      resetOut: () => Promise.resolve(),
      saveOut: () => Promise.resolve(false),
    });
  }

  let cacheMounted = false;
  let casfsMounted = false;
  let cacheman: ChildProcess | undefined;
  let logFd: number | undefined;

  const mountCasfsFresh = async () => {
    unmountCasfsQuietly(abfsMountRoot);
    await rm(abfsMountRoot, { recursive: true, force: true });
    await mkdir(abfsMountRoot, { recursive: true, mode: 0o755 });
    runAbfs(["casfs-mount", "--daemon", abfsMountRoot]);
    casfsMounted = true;
    const deadline = Date.now() + 30_000;
    while (Date.now() < deadline) {
      if (
        existsSync(path.join(abfsMountRoot, ".abfs.sock")) &&
        existsSync(path.join(abfsMountRoot, ".abfs.mount-details"))
      ) {
        try {
          stringFrom(captureAbfs(["hash", abfsMountRoot], abfsMountRoot), abfsHashPattern, "CASFS root hash");
          return;
        } catch {
          void 0;
        }
      }
      await sleepMs(250);
    }
    throw new Error("CASFS mount did not expose .abfs.sock, .abfs.mount-details, and root hash");
  };

  try {
    logAbfs("Enabling local-only CASFS + ninjago build acceleration on persistent cache disk");
    runCommand("modprobe", ["casfs"], "/");
    let fsType = "";
    try {
      fsType = capture("blkid", ["-s", "TYPE", "-o", "value", abfsCacheDevice], "/");
    } catch {
      fsType = "";
    }
    if (!fsType) {
      logAbfs(`Initializing ext4 filesystem on ${abfsCacheDevice}`);
      runCommand("mkfs.ext4", ["-q", "-m", "1", "-L", "alpha-abfs-cache", abfsCacheDevice], "/");
    }
    await mkdir(abfsCacheRoot, { recursive: true, mode: 0o755 });
    runCommand("mount", ["-o", "noatime,nosuid,nodev", abfsCacheDevice, abfsCacheRoot], "/");
    cacheMounted = true;
    for (const sub of ["abfs", "cache", "logs", "state"]) {
      await mkdir(path.join(abfsCacheRoot, sub), { recursive: true, mode: 0o755 });
    }
    runAbfs(["--kv", "ignore-soong-env-avail=true", "--write-to-config", "init"]);
    logFd = openSync(path.join(abfsCacheRoot, "logs/cacheman.log"), "a", 0o600);
    cacheman = spawn(abfsBinary, [...abfsFlags(), "cacheman", "run"], {
      cwd: "/",
      env: environment(),
      stdio: ["ignore", logFd, logFd],
    });
    await waitForCacheman(cacheman);

    const sourceKey = await abfsSourceKey(guest);
    const manifestPath = path.join(abfsCacheRoot, "state", `tree-${sourceKey}.json`);
    await mountCasfsFresh();
    let restored = false;
    if (existsSync(manifestPath)) {
      try {
        logAbfs(`Restoring warm CASFS source tree (${sourceKey.slice(0, 12)})`);
        const manifest = parseAbfsTreeManifest(await readJson(manifestPath, "cached ABFS tree manifest"), sourceKey);
        await restoreAbfsTreeManifest(abfsMountRoot, manifest);
        restored = true;
      } catch (err) {
        logAbfs(`Warm CASFS tree restore failed, re-importing clean source: ${err instanceof Error ? err.message : String(err)}`);
        await rm(manifestPath, { force: true });
        await mountCasfsFresh();
      }
    }
    if (!restored) {
      logAbfs(`Cold CASFS import of pristine ${aospRoot} (${sourceKey.slice(0, 12)})`);
      await importAbfsTree(aospRoot, abfsMountRoot);
      const manifest = await captureAbfsTreeManifest(abfsMountRoot, sourceKey);
      const tmpManifest = `${manifestPath}.${process.pid}.tmp`;
      await writeFile(tmpManifest, `${JSON.stringify(manifest, null, 2)}\n`, { mode: 0o600 });
      await rename(tmpManifest, manifestPath);
    }

    const stateDir = path.join(abfsCacheRoot, "state");
    const outKey = abfsOutCacheKey({ sourceKey, purpose: guest.purpose, nativeUi: options.nativeUi });
    const outManifestPath = path.join(stateDir, `out-${outKey}.json`);
    const outDir = path.join(abfsMountRoot, "out");
    const outExpected = { outKey, sourceKey, purpose: guest.purpose, nativeUi: options.nativeUi };

    return await perform({
      enabled: true,
      buildRoot: abfsMountRoot,
      prepareForBuild: async (stagedDir: string) => {
        const targetStaged = path.join(abfsMountRoot, "vendor/alphaphone");
        await rm(targetStaged, { recursive: true, force: true });
        await mkdir(path.dirname(targetStaged), { recursive: true, mode: 0o755 });
        await cp(stagedDir, targetStaged, { recursive: true, verbatimSymlinks: true });
        runAbfs(["setup", "--compiled", abfsBinDir, "--no-ares=true", abfsMountRoot], abfsMountRoot);
        const repoMountDetails = path.join(abfsMountRoot, ".repo/mount-details");
        await mkdir(path.dirname(repoMountDetails), { recursive: true, mode: 0o755 });
        await rm(repoMountDetails, { force: true });
        await symlink("../.abfs.mount-details", repoMountDetails);
      },
      restoreOut: () => restoreAbfsOutCache({
        manifestPath: outManifestPath,
        outDir,
        expected: outExpected,
        setHash: (hash, dir) => runAbfs(["hash", "--set", hash, dir], abfsMountRoot),
      }),
      resetOut: async () => {
        await rm(outManifestPath, { force: true });
        await rm(outDir, { recursive: true, force: true });
      },
      saveOut: (currentBuildNumber: string) => saveAbfsOutCache({
        stateDir,
        manifestPath: outManifestPath,
        outDir,
        cacheRoot: abfsCacheRoot,
        expected: outExpected,
        buildNumber: currentBuildNumber,
        captureHash: (dir) => captureAbfs(["hash", dir], abfsMountRoot),
      }),
    });
  } finally {
    if (casfsMounted) unmountCasfsQuietly(abfsMountRoot);
    await stopCacheman(cacheman);
    if (logFd !== undefined) closeSync(logFd);
    if (cacheMounted) {
      try {
        runCommand("sync", [], "/");
      } finally {
        try {
          runCommand("umount", [abfsCacheRoot], "/");
        } catch (err) {
          logAbfs(`Failed to cleanly unmount ${abfsCacheRoot}: ${err instanceof Error ? err.message : String(err)}`);
        }
      }
    }
  }
}

async function build(
  guest: Guest,
  run: Run,
  delivery: StoredArtifact,
  work: string,
  nativeSuiteDir: string | undefined,
) {
  const dependencies = nativeSuiteDir === undefined ? undefined : nativeDependencies(guest.root, guest.signingSources);
  const apk = path.join(work, "launcher.apk");
  await download(delivery, apk);
  const descriptor = path.join(work, "launcher-descriptor.json");
  runCommand("pnpm", ["--filter", "@repo/app", "aosp", "descriptor", "--apk-sha256", delivery.sha256,
    "--certificate-sha256", guest.signerSha256, "--output", descriptor], guest.root);
  const buildDateUtc = String(Math.floor(Date.now() / 1000));
  const staged = path.join(aospRoot, "vendor/alphaphone");
  return withAbfsWorkspace(guest, { nativeUi: nativeSuiteDir !== undefined }, async ({
    enabled: abfsActive, buildRoot, prepareForBuild, restoreOut, resetOut, saveOut,
  }) => {
    runCommand("pnpm", ["--filter", "@repo/app", "aosp", "stage", "--target", "pixel10a", "--apk", apk, "--descriptor", descriptor,
      "--aosp-source", aospRoot, "--factory-image", guest.factory, "--output", staged, "--updater-build-date-utc", buildDateUtc,
      ...(guest.purpose === "qualification" ? ["--purpose", guest.purpose] : [])], guest.root);
    const productFile = path.join(staged, "physical-product.json");
    await assertProductionStage(productFile, guest, delivery.sha256);
    const applied = path.join(staged, "enrollment.json");
    await confirmEnrollmentReceipt(guest.enrollment, applied);
    const nativeStage = nativeSuiteDir === undefined ? undefined : stagePixelNativeSuite({
      repoRoot: guest.root,
      stagedDir: staged,
      suiteApksDir: nativeSuiteDir,
      purpose: guest.purpose,
      aospRoot: buildRoot,
      aapt: "aapt",
      apksigner: "apksigner",
    });
    const effectiveApk = nativeStage?.headlessCoreApk ?? apk;
    const effectiveLauncherSha256 = nativeStage?.headlessCoreSha256 ?? delivery.sha256;
    if (nativeStage !== undefined) {
      await assertProductionStage(productFile, guest, effectiveLauncherSha256);
    }
    await prepareForBuild(staged);
    if (nativeStage !== undefined) {
      stageNativeDependencies(guest.root, buildRoot, runCommand);
    }
    const restoredOut = await restoreOut();
    const distEnv = abfsActive ? PIXEL_BUILD_DIST_DIR : path.join(work, "dist");
    const dist = path.resolve(buildRoot, distEnv);
    const number = buildNumber(run);
    const makeEnv = pixelBuildProcessEnvironment({
      baseEnv: environment(),
      buildNumber: number,
      buildDateUtc,
      distDir: distEnv,
      abfs: abfsActive,
    });
    try {
      const usedRestoredOut = await runPixelMakeWithAbfsFallback({
        restoredOut,
        prepareDist: async () => {
          await rm(dist, { recursive: true, force: true });
          await mkdir(path.dirname(dist), { recursive: true, mode: 0o755 });
          await mkdir(dist, { recursive: true, mode: 0o755 });
        },
        resetOut,
        runMake: () => runCommand("bash", ["-e", "-c", pixelBuildMakeCommand()], buildRoot, { env: makeEnv, exactEnv: true }),
      });
      const verified = await withRestoredOutVerificationGuard({
        usedRestoredOut,
        resetOut,
        verify: async () => {
          const targets = (await readdir(dist)).filter((entry) => /^alpha_stallion_phone-target_files-.+\.zip$/.test(entry));
          if (targets.length !== 1 || targets[0] === undefined) throw new Error("Expected one Pixel production target-files archive");
          const targetFiles = path.join(dist, targets[0]);
          const otaKey = capture("unzip", ["-p", targetFiles, "META/otakeys.txt"], guest.app);
          const misc = capture("unzip", ["-p", targetFiles, "META/misc_info.txt"], guest.app);
          if (otaKey !== "vendor/alphaphone/system-update-enrollment/releasekey.x509.pem" || /^extra_(?:ota|recovery)_keys=[ \t]*\S/m.test(misc)) {
            throw new Error("Pixel signing requires just the primary enrolled key for OTA and recovery");
          }
          const productOut = path.join(buildRoot, "out/target/product/stallion");
          const stagedInBuild = path.join(buildRoot, "vendor/alphaphone");
          runCommand("pnpm", ["--filter", "@repo/app", "aosp", "launcher-check", "--staged", stagedInBuild, "--apk", effectiveApk, "--aosp-source", buildRoot,
            "--out", productOut, "--aapt2", path.join(buildRoot, "out/host/linux-x86/bin/aapt2")], guest.root);
          await verifyUpdaterEnrollment(targetFiles, work, guest, run);
          const mapping = pixelReleaseMapping(targetFiles, guest.signingSources);
          if (dependencies) verifyNativeDependencies(targetFiles, dependencies, mapping, environment());
          await verifyPixelInputPackages(targetFiles, productOut);
          if (nativeStage) {
            verifyPixelBootAnimation(guest.root, targetFiles, nativeStage.bootAnimationSha256, environment());
            verifyPixelNativeApks(guest.root, targetFiles, nativeStage.suiteChecksums, effectiveLauncherSha256, environment());
          }
          const installedSymbols = path.join(productOut, "symbols/recovery/root/system/bin/update_engine_sideload");
          const moduleSymbols = existsSync(installedSymbols) ? [installedSymbols] : globSync(
            path.join(buildRoot, "out/soong/.intermediates/system/update_engine/update_engine_sideload/android_recovery_arm64*/unstripped/update_engine_sideload"),
          );
          const symbols = moduleSymbols.length === 1 ? moduleSymbols[0] : undefined;
          const sourceFile = "payload_consumer/postinstall_runner_action.cc";
          const postinstallSource = path.join(buildRoot, "system/update_engine", sourceFile);
          if (run.purpose === "qualification") {
            if (!symbols || !/\s\.symtab\s+SYMTAB\s/.test(capture("readelf", ["--wide", "--sections", symbols], work))) {
              throw new Error("Pixel qualification requires one unstripped update_engine_sideload recovery binary");
            }
            const manifest = fileURLToPath(import.meta.resolve("@elizaos/os/aosp/patches/recovery-postinstall-snapshots/manifest.json"));
            const patch = await readJson(manifest, "reviewed recovery patch");
            const files = Array.isArray(patch.files) ? patch.files.map(file => objectFrom(file, "reviewed recovery source")) : [];
            const matched = files.filter(file => file.path === sourceFile);
            if (matched.length !== 1 || matched[0]?.afterSha256 !== await digest(postinstallSource)) {
              throw new Error("Pixel qualification requires the reviewed postinstall recovery source");
            }
          }
          return { targetFiles, mapping, symbols, postinstallSource };
        },
      });
      const { targetFiles, mapping, symbols, postinstallSource } = verified;
      const storedTargets = await upload(targetFiles, run.bucket, `${run.prefix}/build/target-files.zip`);
      const productArtifact = await upload(productFile, run.bucket, `${run.prefix}/build/physical-product.json`);
      const enrollmentArtifact = await upload(applied, run.bucket, `${run.prefix}/build/enrollment.json`);
      const recoveryEvidence = symbols === undefined
        ? undefined
        : {
          symbols: await upload(symbols, run.bucket, `${run.prefix}/build/recovery/update_engine_sideload.symbols`),
          postinstallSource: await upload(postinstallSource, run.bucket, `${run.prefix}/build/recovery/postinstall_runner_action.cc`),
        };
      await saveOut(number);
      const body: BuildReceipt = {
        ...(recoveryEvidence === undefined ? {} : { recoveryEvidence }),
        schema: "alpha-pixel-build/v1", commit: run.commit, sdkCommit: guest.sdkCommit, run: run.run, attempt: run.attempt,
        buildAttempt: run.jobAttempt,
        ...qualificationBinding(guest),
        buildNumber: number, sourceLockSha256: guest.sourceLockSha256, launcherSha256: effectiveLauncherSha256,
        ...(nativeStage === undefined ? {} : { nativeUi: true as const, suiteManifestSha256: nativeStage.suiteManifestSha256, suiteChecksums: nativeStage.suiteChecksums }),
        mapping, mappingSha256: pixelReleaseMappingSha256(mapping),
        targetFiles: storedTargets, inputDefaultsTargetFilesSha256: storedTargets.sha256,
        product: productArtifact,
        enrollment: { qualificationSha256: guest.enrollment.qualificationSha256, receipt: enrollmentArtifact },
      };
      return receipt(path.join(workRoot, "build-receipt.json"), run.bucket, `${run.prefix}/build/receipt.json`, body);
    } finally {
      if (abfsActive) await rm(dist, { recursive: true, force: true });
    }
  });
}

function readMapping(value: unknown): PixelReleaseMapping {
  const raw = objectFrom(value, "reviewed signing mapping");
  const name = /^[a-z][a-z0-9_]*$/;
  const keyMap = Object.fromEntries(Object.entries(objectFrom(raw.keyMap, "APK key map")).map(([file, key]) =>
    [file, stringFrom(key, name, "APK signing key")]));
  const apexKeys = Object.fromEntries(Object.entries(objectFrom(raw.apexKeys, "APEX key map")).map(([file, value]) => {
    const keys = objectFrom(value, "APEX keys");
    return [file, { container: stringFrom(keys.container, name, "APEX container key"), payload: stringFrom(keys.payload, name, "APEX payload key") }];
  }));
  return { keyMap, apexKeys };
}

async function readBuild(file: string, request: Extract<Request, { readonly action: "sign" }>): Promise<BuildReceipt> {
  const { run } = request;
  const raw = await readJson(file, "Pixel build receipt", request.buildSha256);
  const schema = "alpha-pixel-build/v1";
  if (raw.schema !== schema || raw.commit !== run.commit || raw.run !== run.run || raw.attempt !== run.attempt ||
      raw.buildNumber !== buildNumber(run)) throw new Error("Build receipt is not from this exact Pixel release attempt");
  const buildAttempt = raw.buildAttempt === undefined ? run.attempt : stringFrom(raw.buildAttempt, positiveId, "build job attempt");
  if (BigInt(buildAttempt) < BigInt(run.attempt) || BigInt(buildAttempt) > BigInt(run.jobAttempt)) {
    throw new Error("Build receipt job attempt is outside this Pixel release attempt");
  }
  const buildPrefix = pixelObjectPrefix(run.purpose, run.run, run.attempt, buildAttempt);
  const expectedPurpose = run.purpose === "qualification" ? run.purpose : undefined;
  if (raw.purpose !== expectedPurpose || (expectedPurpose === undefined && raw.qualificationSha256 !== undefined)) {
    throw new Error("Build receipt purpose differs from this Pixel release attempt");
  }
  if (raw.launcherSha256 !== request.launcherSha256) throw new Error("Build receipt does not name the independently admitted launcher");
  if (raw.nativeUi !== undefined && raw.nativeUi !== true ||
      raw.nativeUi === undefined && (raw.suiteChecksums !== undefined || raw.suiteManifestSha256 !== undefined)) {
    throw new Error("Inconsistent native suite receipt");
  }
  const mapping = readMapping(raw.mapping);
  const mappingSha256 = stringFrom(raw.mappingSha256, sha256, "signing mapping digest");
  if (pixelReleaseMappingSha256(mapping) !== mappingSha256) throw new Error("Build receipt signing mapping digest mismatch");
  const enrolled = objectFrom(raw.enrollment, "build enrollment");
  const qualification: QualificationBinding = expectedPurpose === "qualification" ? {
    purpose: expectedPurpose,
    qualificationSha256: stringFrom(raw.qualificationSha256, sha256, "reviewed qualification plan digest"),
  } : {};
  if (qualification.purpose === "qualification" && qualification.qualificationSha256 !== enrolled.qualificationSha256) {
    throw new Error("Qualification plan and enrollment digests in the build receipt differ");
  }
  return {
    schema, commit: run.commit, run: run.run, attempt: run.attempt, buildAttempt, buildNumber: buildNumber(run),
    ...qualification,
    sdkCommit: stringFrom(raw.sdkCommit, commitSha, "SDK commit"),
    launcherSha256: request.launcherSha256,
    ...(raw.nativeUi === true ? {
      nativeUi: true as const,
      suiteManifestSha256: stringFrom(raw.suiteManifestSha256, sha256, "native suite manifest SHA-256"),
      suiteChecksums: stringFrom(raw.suiteChecksums, /^[A-Za-z0-9_.* \t\r\n-]{1,65536}$/, "native suite checksums"),
    } : {}),
    sourceLockSha256: stringFrom(raw.sourceLockSha256, sha256, "build source lock digest"),
    targetFiles: artifact(objectFrom(raw.targetFiles, "target-files receipt"), run.bucket, `${buildPrefix}/build/target-files.zip`),
    product: artifact(objectFrom(raw.product, "product receipt"), run.bucket, `${buildPrefix}/build/physical-product.json`),
    mapping, mappingSha256,
    enrollment: {
      qualificationSha256: stringFrom(enrolled.qualificationSha256, sha256, "build enrollment approval SHA-256"),
      receipt: artifact(objectFrom(enrolled.receipt, "applied enrollment receipt"), run.bucket, `${buildPrefix}/build/enrollment.json`),
    },
  };
}

function qualificationManifest(approval: UpdaterEnrollment, release: JsonRecord, fingerprint: string, number: string,
  ota: { readonly sha256: string; readonly bytes: number }) {
  const build = objectFrom(release.build, "qualification signed build");
  const metadata = objectFrom(objectFrom(release.payload, "qualification signed payload").metadata, "qualification signed OTA metadata");
  const certificates = objectFrom(release.certificates, "qualification release certificates");
  const timestamp = stringFrom(metadata["post-timestamp"], /^[1-9][0-9]{0,14}$/, "qualification OTA timestamp");
  if (release.product !== productName || release.device !== deviceName || certificates.releasekey !== approval.certificateSha256 ||
      metadata["pre-device"] !== deviceName || metadata["ota-type"] !== "AB" || metadata["post-build"] !== fingerprint ||
      metadata["post-build-incremental"] !== number || !fingerprint.endsWith(`/${number}:user/release-keys`) || build.dateUtc !== timestamp ||
      ["pre-build", "ota-wipe", "ota-downgrade"].some((field) => Object.hasOwn(metadata, field))) {
    throw new Error("Signed qualification OTA and release record disagree with the reviewed build or trust");
  }
  return {
    schema: 1, product: productName, device: deviceName, buildFingerprint: fingerprint, buildTimestamp: Number(timestamp),
    url: new URL(`/ota/${ota.sha256}.zip`, approval.manifestUrl).href, sha256: ota.sha256, sizeBytes: ota.bytes,
  };
}

async function loadBridgeRelease(item: unknown, work: string) {
  const prior = objectFrom(item, "previous Pixel release");
  const sourceCommit = stringFrom(prior.commit, commitSha, "previous release commit");
  const version = byteCount(prior.version, "previous public launcher version");
  const publishedBundleSha256 = stringFrom(prior.publishedBundleSha256, sha256, "previous public release bundle");
  const fingerprint = stringFrom(prior.fingerprint, /^Alpha\/alpha_stallion_phone\/stallion:17\/[^/\s]+\/alpha\.[1-9][0-9]*\.[1-9][0-9]*:user\/release-keys$/, "previous Pixel fingerprint");
  const number = fingerprint.split("/")[4]?.split(":")[0];
  if (!number) throw new Error("Incomplete signed Pixel release number");
  const [, rawRun, rawAttempt] = number.split(".");
  const releaseRun = stringFrom(rawRun, positiveId, "protected release run");
  const attempt = stringFrom(rawAttempt, positiveId, "protected release attempt");
  const signAttempt = stringFrom(prior.signAttempt ?? attempt, positiveId, "protected signing attempt");
  const prefix = pixelObjectPrefix("release", releaseRun, attempt, signAttempt) + "/sign/";
  const targets = artifact(objectFrom(prior.targetFiles, "source targets"), releaseBucket, `${prefix}signed-target-files.zip`);
  const record = artifact(objectFrom(prior.record, "source release record"), releaseBucket, `${prefix}release-record.json`);
  const otaRow = objectFrom(prior.ota, "source full OTA");
  const otaObject = stringFrom(otaRow.object, /^signed\/os-ota\/[0-9a-f]{64}\/[0-9a-f]{32}\/ota\.zip$/, "source OTA object");
  const ota = artifact(otaRow, releaseBucket, otaObject);
  if (otaObject.split("/")[2] !== ota.sha256) throw new Error("Source OTA storage path disagrees with its digest");
  const timestamp = byteCount(prior.timestamp, "source timestamp");
  const stem = path.join(work, `previous-${targets.sha256}`);
  const recordFile = `${stem}.json`;
  await download(record, recordFile);
  const previous = await readJson(recordFile, "source release record", record.sha256);
  const build = objectFrom(previous.build, "source build");
  const artifacts = objectFrom(previous.artifacts, "source artifacts");
  const signed = objectFrom(artifacts.signedTargetFiles, "source signed targets");
  const full = objectFrom(artifacts.ota, "source full OTA");
  if (previous.product !== productName || previous.device !== deviceName || build.fingerprint !== fingerprint ||
    Number(build.dateUtc) !== timestamp || signed.sha256 !== targets.sha256 || signed.sizeBytes !== targets.bytes ||
    full.type !== "full" || full.sha256 !== ota.sha256 || full.sizeBytes !== ota.bytes) throw new Error("Pinned source release records disagree");
  const otaFile = `${stem}-full.zip`;
  await download(targets, `${stem}.zip`);
  await download(ota, otaFile);
  return { version, sourceCommit, publishedBundleSha256, fingerprint, timestamp, targets, record, ota, recordFile, otaFile };
}

async function loadBridgeUnsigned(input: unknown, to: Awaited<ReturnType<typeof loadBridgeRelease>>, work: string, expected = to.targets.object.replace("/sign/signed-target-files.zip", "/build/target-files.zip")) {
  const unsignedTarget = artifact(objectFrom(input, "original unsigned target"),
    releaseBucket, expected);
  const historicRecord = await readJson(to.recordFile, "original target release record", to.record.sha256);
  if (objectFrom(historicRecord.inputs, "original target inputs").unsignedTargetFilesSha256 !== unsignedTarget.sha256) {
    throw new Error("The original unsigned target differs from the signed production release record");
  }
  await download(unsignedTarget, path.join(work, `previous-${unsignedTarget.sha256}-unsigned.zip`));
}

export async function publishedFieldPairs(app: string, work: string) {
  const policy = await readJson(path.join(app, "aosp/pixel10a-bridge-sources.json"), "reviewed field releases");
  if (policy.schema !== "alpha-pixel-bridge-sources/v1" || !Array.isArray(policy.fieldTargets) || policy.fieldTargets.length !== 1 || !Array.isArray(policy.sources)) {
    throw new Error("Field signing requires one reviewed published updater-enabled target");
  }
  const field = objectFrom(policy.fieldTargets[0], "reviewed field target");
  const pins = objectFrom(field.publication, "immutable stable publication");
  const ota = stringFrom(objectFrom(field.ota, "published OTA").sha256, sha256, "public OTA digest");
  const stage = await mkdtemp(path.join(work, "published-"));
  async function readReceipt(ref: unknown, expected: string) {
    const stored = artifact(objectFrom(ref, "protected publication receipt"), releaseBucket, expected);
    if (stored.bytes > 1024 * 1024) throw new Error("Oversized protected publication receipt");
    const location = path.join(stage, stored.sha256 + "-" + path.basename(path.dirname(expected)));
    await download(stored, location);
    return readJson(location, "protected publication receipt", stored.sha256);
  }
  const published = await completedPublication({ read: async name => {
    const ref = pins[name.split("/")[0] ?? ""];
    return readReceipt(ref, "pixel-stable-publications/v1/" + name + ".json");
  } }, ota);
  const { sign, build } = published;
  const run = stringFrom(sign.run, positiveId, "protected target run");
  const attempt = stringFrom(sign.attempt, positiveId, "protected release attempt");
  const signAttempt = stringFrom(field.signAttempt, positiveId, "reviewed signer attempt");
  const buildAttempt = stringFrom(build.buildAttempt ?? attempt, positiveId, "actual compiler attempt");
  const signedPrefix = pixelObjectPrefix("release", run, attempt, signAttempt);
  const builtPrefix = pixelObjectPrefix("release", run, attempt, buildAttempt);
  if (!isDeepStrictEqual(await readReceipt(field.signReceipt, signedPrefix + "/sign/receipt.json"), sign) ||
    !isDeepStrictEqual(await readReceipt(field.buildReceipt, builtPrefix + "/build/receipt.json"), build) ||
    sign.signAttempt !== signAttempt || field.controllerCommit !== sign.controllerCommit || field.commit !== sign.commit ||
    !isDeepStrictEqual(field.targetFiles, sign.targetFiles) || !isDeepStrictEqual(field.record, sign.record) ||
    !isDeepStrictEqual(field.ota, sign.ota) || !isDeepStrictEqual(field.unsignedTarget, build.targetFiles) ||
    field.fingerprint !== sign.fingerprint) throw new Error("Field target differs from the original production signing or publication");
  await stageVerifiedPolicyRecord(stage, path.resolve(app, "../.."), published, undefined, async (file, dir) => {
    await download({ ...file, bucket: releaseBucket }, path.join(dir, file.name));
  });
  const to = await loadBridgeRelease(field, work);
  await loadBridgeUnsigned(field.unsignedTarget, to, work, builtPrefix + "/build/target-files.zip");
  if (!Array.isArray(field.sources) || !field.sources.length || new Set(field.sources).size !== field.sources.length) throw new Error("Invalid approved field source inventory");
  const sources: readonly unknown[] = policy.sources;
  const pairs = [];
  for (const source of field.sources) {
    const row = sources.find(candidate => objectFrom(objectFrom(candidate, "source").targetFiles, "signed target files").sha256 === source);
    const from = await loadBridgeRelease(row, work);
    if (from.timestamp >= to.timestamp || from.targets.sha256 === to.targets.sha256 || from.ota.sha256 === to.ota.sha256) throw new Error("The published field target must advance each approved source");
    pairs.push({ from, to });
  }
  return { pairs, publication: pins, signReceipt: field.signReceipt };
}

async function historicalPair(app: string, work: string) {
  const policy = await readJson(path.join(app, "aosp/pixel10a-bridge-sources.json"), "previous Pixel releases");
  if (policy.schema !== "alpha-pixel-bridge-sources/v1" || !Array.isArray(policy.sources) || policy.sources.length !== 2) throw new Error("Unrecognized Pixel bridge policy");
  const loaded = [];
  for (const item of policy.sources) loaded.push(await loadBridgeRelease(item, work));
  const pair = objectFrom(policy.retainedPair, "reviewed historical bridge pair");
  const from = loaded.find((entry) => entry.targets.sha256 === pair.source);
  const to = loaded.find((entry) => entry.targets.sha256 === pair.target);
  if (!from || !to || from === to || from.timestamp >= to.timestamp) {
    throw new Error("Invalid historical Pixel bridge direction");
  }
  await loadBridgeUnsigned(pair.unsignedTarget, to, work);
  return { from, to };
}

async function preparedOtaTools(work: string) {
  const archive = path.join(otaTools, "otatools.zip");
  const enrolled = (await readFile(path.join(otaTools, "otatools.sha256"), "utf8")).trim().split(/\s+/)[0];
  if (await digest(archive) !== stringFrom(enrolled, sha256, "enrolled OTA tools SHA-256")) throw new Error("Signing tools do not match the prepared image pin");
  const tools = path.join(work, "tools");
  runCommand("unzip", ["-q", archive, "-d", tools], work);
  return tools;
}

type PreviousRelease = Awaited<ReturnType<typeof historicalPair>>["from"];
type BridgeTarget = Pick<PreviousRelease, "otaFile" | "ota" | "targets" | "fingerprint" | "recordFile" | "record"> & { commit: string };

async function retainBridge({ source, target, stem }: { source: PreviousRelease; target: BridgeTarget; stem: string },
  run: Run, work: string, tools: string, output: string) {
  const attemptKey = pixelOtaAttemptKey(run.run, run.attempt, run.jobAttempt);
  const incremental = path.join(output, `${stem}.zip`);
  const incrementalRecord = path.join(output, `${stem}.json`);
  const proof = path.join(work, `${stem}-verification.json`);
  runPixelArchiveTool(process.execPath, [path.join(import.meta.dirname, "pixel-image-policy.ts"), "bridge", source.otaFile, target.otaFile,
    incremental, source.recordFile, target.recordFile, incrementalRecord, path.join(tools, "bin"), work, proof], work);
  const checked = await readJson(proof, "private bridge proof");
  if (checked.schema !== "alpha-pixel-bridge-verification/v1") throw new Error("Unrecognized private Pixel bridge proof");
  const delta = await readJson(incrementalRecord, "SDK incremental release record");
  const deltaArtifacts = objectFrom(delta.artifacts, "SDK incremental artifacts");
  const deltaTarget = objectFrom(deltaArtifacts.signedTargetFiles, "SDK incremental target");
  const deltaOta = objectFrom(deltaArtifacts.ota, "SDK incremental OTA");
  const base = objectFrom(deltaOta.incrementalFrom, "SDK incremental source");
  const digest = stringFrom(deltaOta.sha256, sha256, "incremental OTA digest");
  if (deltaTarget.sha256 !== target.targets.sha256 || base.sha256 !== source.targets.sha256 || deltaOta.type !== "incremental" ||
    deltaOta.sizeBytes !== (await stat(incremental)).size) throw new Error("SDK incremental OTA does not bind the reviewed source and canonical target");
  const prefix = `private/pixel-bridges/${source.targets.sha256}/${target.targets.sha256}/${attemptKey}`;
  const otaArtifact = await upload(incremental, run.bucket, `${prefix}/incremental.zip`, digest);
  const recordArtifact = await upload(incrementalRecord, run.bucket, `${prefix}/incremental.json`);
  const verificationArtifact = await upload(proof, run.bucket, `${prefix}/verification.json`);
  return {
    sourceVersion: source.version, sourceCommit: source.sourceCommit, sourceBundleSha256: source.publishedBundleSha256, sourceFingerprint: source.fingerprint,
    sourceTargets: source.targets, sourceRecord: source.record, sourceOta: source.ota,
    targetCommit: target.commit, targetFingerprint: target.fingerprint, targetFiles: target.targets, targetRecord: target.record, targetOta: target.ota,
    ota: otaArtifact,
    record: recordArtifact,
    verification: verificationArtifact,
  };
}

function retainedPackage(from: PreviousRelease, to: PreviousRelease) {
  return { source: from, target: { ...to, commit: to.sourceCommit }, stem: `incremental-${from.targets.sha256}-${to.targets.sha256}` };
}

async function signPrivateIncrementals(guest: GuestIdentity, run: Run, signer: RetainedSigner, work: string) {
  if (guest.sdkCommit !== signer.productSdk) throw new Error("The protected signer must use the admitted SDK");
  const field = signer.privateBridgeSelection === "field" ? await publishedFieldPairs(guest.app, work) : undefined;
  const pairs = field?.pairs ?? [await historicalPair(guest.app, work)];
  if (!field && (pairs[0]?.from.version !== 1508 || pairs[0].to.version !== 1532)) throw new Error("The historical signer requires the original published pair");
  runPixelArchiveTool(process.execPath, [path.join(guest.app, "scripts/release.ts"), "pixel-sign-retained", "--work", work,
    "--selection", signer.privateBridgeSelection, "--signal-ready"], guest.app, 0);
  const privateBridges = [];
  for (const { from, to } of pairs) {
    const pair = retainedPackage(from, to);
    privateBridges.push(await retainBridge(pair, run, work, path.join(work, "tools"), path.join(work, pair.stem)));
  }
  return receipt(path.join(workRoot, "sign-receipt.json"), run.bucket, `${run.prefix}/sign/receipt.json`, {
    schema: field ? "alpha-pixel-field-signing/v1" : "alpha-pixel-historical-signing/v1",
    commit: run.commit, controllerCommit: run.commit, sdkCommit: guest.sdkCommit,
    signerCommit: signer.toolCommit, signerImageId: signer.signerImageId, run: run.run, attempt: run.attempt, signAttempt: run.jobAttempt,
    privateBridgeSelection: signer.privateBridgeSelection, privateBridges, ...(field && { publication: field.publication, targetSignerReceipt: field.signReceipt }),
  });
}

async function stageOtaPublicCertificate(guest: Guest, targetFiles: string) {
  const reference = "vendor/alphaphone/system-update-enrollment/releasekey.x509.pem";
  if (capture("unzip", ["-p", targetFiles, "META/otakeys.txt"], guest.app) !== reference) {
    throw new Error("The Pixel target does not name the enrolled OTA public certificate");
  }
  const certificate = new X509Certificate(await readFile(path.join(guest.app, "aosp/signing/public/releasekey.x509.pem")));
  if (createHash("sha256").update(certificate.raw).digest("hex") !== guest.enrollment.certificateSha256) {
    throw new Error("The reviewed Pixel OTA public certificate differs from the enabled updater");
  }
  const vendor = path.join(aospRoot, "vendor");
  if (await realpath(vendor) !== vendor) throw new Error("Unexpected Pixel vendor source location");
  const file = path.join(aospRoot, reference);
  await mkdir(path.dirname(path.dirname(file)), { mode: 0o700 });
  await mkdir(path.dirname(file), { mode: 0o700 });
  await writeFile(file, certificate.toString(), { mode: 0o400, flag: "wx" });
}

async function sign(guest: Guest, run: Run, controllerCommit: string, built: BuildReceipt, work: string, signer: SignerProvenance | undefined) {
  if (built.sdkCommit !== (signer?.productSdk ?? guest.sdkCommit) || built.sourceLockSha256 !== guest.sourceLockSha256) {
    throw new Error("Build receipt source differs from the prepared signing guest");
  }
  if ((guest.purpose === "qualification" || signer === undefined) && built.enrollment.qualificationSha256 !== guest.enrollment.qualificationSha256) {
    throw new Error("Build receipt enrollment differs from the approved main commit");
  }
  const targetFiles = path.join(work, "target-files.zip");
  const productFile = path.join(work, "physical-product.json");
  await download(built.targetFiles, targetFiles);
  const mapping = pixelReleaseMapping(targetFiles, guest.signingSources);
  if (pixelReleaseMappingSha256(mapping) !== built.mappingSha256) throw new Error("Signing mapping differs from the reviewed build receipt");
  const dependencies = built.nativeUi ? nativeDependencies(guest.root, guest.signingSources) : undefined;
  if (dependencies) verifyNativeDependencies(targetFiles, dependencies, mapping, environment());
  await download(built.product, productFile);
  await assertProductionStage(productFile, guest, built.launcherSha256);
  const applied = path.join(work, "enrollment.json");
  await download(built.enrollment.receipt, applied);
  await confirmEnrollmentReceipt(guest.enrollment, applied);
  await verifyUpdaterEnrollment(targetFiles, work, guest, run);
  await stageOtaPublicCertificate(guest, targetFiles);

  const tools = await preparedOtaTools(work);
  const request = path.join(work, "signing-request.json");
  const output = path.join(work, "signed");
  const source = capture("pnpm", ["-s", "aosp", "source-request", "--aosp-source", aospRoot, "--factory-image", guest.factory], guest.app);
  await writeFile(request, JSON.stringify({
    source: objectFrom(JSON.parse(source), "reviewed Pixel source request"),
    releasetools: path.join(tools, "bin"), targetFiles, targetFilesSha256: built.targetFiles.sha256, out: output,
    keyMap: mapping.keyMap, apexKeys: mapping.apexKeys,
  }), { flag: "wx", mode: 0o600 });
  if (built.suiteChecksums) verifyPixelNativeApks(guest.root, targetFiles, built.suiteChecksums, built.launcherSha256, environment());
  else verifyPixelLauncher(targetFiles, built.launcherSha256, work);
  runPixelArchiveTool(process.execPath, [path.join(guest.app, "scripts/release.ts"), "pixel-sign", "--request", request,
    "--scratch", "/dev/shm", ...(signer ? ["--signal-ready"] : [])], guest.app, 0);

  const signedFiles = path.join(output, "signed-target_files.zip");
  const signedImage = path.join(output, "fastboot-image.zip");
  const imgWork = path.join(work, "img-work");
  const verifyWork = path.join(work, "verify-work");
  await Promise.all([
    mkdir(imgWork, { mode: 0o700 }),
    mkdir(verifyWork, { mode: 0o700 }),
  ]);
  const { launcherSha256 } = built;
  const updaterApk = path.join(work, "signed-system-updater.apk");
  const signedRecordFile = path.join(output, "release-record.json");
  const attemptKey = pixelOtaAttemptKey(run.run, run.attempt, run.jobAttempt);
  const ota = path.join(output, "ota.zip");
  const [verified] = await runFailClosedPair(
    async (signal) => {
      await runPixelArchiveToolAsync(process.execPath, [path.join(guest.app, "scripts/aosp.ts"), "sign-input-check", "--target-files", signedFiles], guest.app, { signal });
      if (signal.aborted) throw new Error("Post-sign checks aborted after fastboot image failure");
      if (built.suiteChecksums) verifyPixelNativeApks(guest.root, signedFiles, built.suiteChecksums, launcherSha256, environment());
      else verifyPixelLauncher(signedFiles, launcherSha256, verifyWork);
      const entry = await verifyUpdaterEnrollment(signedFiles, verifyWork, guest, run, updaterApk);
      const updater = verifiedUpdaterPackage(updaterApk, verifyWork, guest.platformCertificateSha256);
      const release = await readJson(signedRecordFile, "signed Pixel release record");
      if (dependencies) verifyNativeDependencies(signedFiles, dependencies, mapping, environment(),
        objectFrom(release.certificates, "signed Pixel certificates"));
      const releaseBuild = objectFrom(release.build, "signed Pixel build");
      const fingerprint = stringFrom(releaseBuild.fingerprint, /^Alpha\/alpha_stallion_phone\/stallion:17\/\S+:user\/release-keys$/, "signed production fingerprint");
      if (releaseBuild.incremental !== built.buildNumber) throw new Error("Signed OS build number differs from the build receipt");
      const otaBytes = (await stat(ota)).size;
      const otaRecord = objectFrom(objectFrom(release.artifacts, "signed artifacts").ota, "signed OTA record");
      if (otaBytes <= 0 || otaBytes > pixelPolicyImageLimit || otaRecord.type !== "full" || otaRecord.sizeBytes !== otaBytes) {
        throw new Error("The signed full OTA size differs from its release record");
      }
      return { entry, updater, release, fingerprint, otaBytes, otaRecord };
    },
    (signal) => runPixelArchiveToolAsync(path.join(tools, "bin/img_from_target_files"), [signedFiles, signedImage], imgWork, { signal }),
  );
  const { entry, updater, release, fingerprint, otaBytes, otaRecord } = verified;
  const policyFile = path.join(work, "final-image-policy.json");
  runPixelArchiveTool("prlimit", [`--fsize=${pixelPolicyImageLimit}:${pixelPolicyImageLimit}`, "--", process.execPath,
    path.join(import.meta.dirname, "pixel-image-policy.ts"), signedFiles, signedImage, ota, signedRecordFile, path.join(tools, "bin"), work, policyFile], work);
  const finalImagePolicy = await readJson(policyFile, "verified final Pixel policy");
  const targetFilesSha256 = stringFrom(finalImagePolicy.targetFilesSha256, sha256, "checked target-files SHA-256");
  const factorySha256 = stringFrom(finalImagePolicy.factorySha256, sha256, "checked factory SHA-256");
  const otaSha256 = stringFrom(finalImagePolicy.otaSha256, sha256, "checked OTA SHA-256");
  const recordSha256 = stringFrom(finalImagePolicy.releaseRecordSha256, sha256, "checked release record SHA-256");
  const targets = objectFrom(objectFrom(release.artifacts, "signed artifacts").signedTargetFiles, "signed target-files record");
  if (otaSha256 !== otaRecord.sha256 || targetFilesSha256 !== targets.sha256 || (await stat(signedFiles)).size !== targets.sizeBytes) {
    throw new Error("Final Pixel artifacts differ from the signed release record");
  }
  let qualificationManifestFile: string | undefined;
  if (guest.purpose === "qualification") {
    qualificationManifestFile = path.join(output, "qualification-manifest.json");
    const manifest = qualificationManifest(guest.enrollment, release, fingerprint, built.buildNumber, {
      sha256: otaSha256, bytes: otaBytes,
    });
    await writeFile(qualificationManifestFile, `${JSON.stringify(manifest, null, 2)}\n`, { flag: "wx", mode: 0o600 });
  }
  const targetArtifact = await upload(signedFiles, run.bucket, `${run.prefix}/sign/signed-target-files.zip`, targetFilesSha256);
  const recordArtifact = await upload(signedRecordFile, run.bucket, `${run.prefix}/sign/release-record.json`, recordSha256);
  const otaArtifact = await upload(ota, run.bucket,
    guest.purpose === "qualification" ? `${run.prefix}/sign/ota.zip` : `signed/os-ota/${otaSha256}/${attemptKey}/ota.zip`, otaSha256);
  const updaterApkArtifact = await upload(updaterApk, run.bucket, `${run.prefix}/sign/system-updater.apk`);
  const imageArtifact = await upload(signedImage, run.bucket, `${run.prefix}/sign/fastboot-image.zip`, factorySha256);
  const avbArtifact = await upload(path.join(output, "avb_pkmd.bin"), run.bucket, `${run.prefix}/sign/avb_pkmd.bin`);
  const manifestArtifact = qualificationManifestFile === undefined
    ? undefined
    : await upload(qualificationManifestFile, run.bucket, `${run.prefix}/sign/qualification-manifest.json`);
  const body = {
    schema: "alpha-pixel-signing/v1", commit: run.commit, controllerCommit, sdkCommit: built.sdkCommit,
    ...(signer && { signerCommit: signer.toolCommit, signerSdkCommit: guest.sdkCommit,
      builderImageId: signer.builderImageId, signerImageId: signer.signerImageId }), run: run.run, attempt: run.attempt,
    buildAttempt: built.buildAttempt, signAttempt: run.jobAttempt,
    ...qualificationBinding(guest),
    buildNumber: built.buildNumber, fingerprint, launcherSha256, finalImagePolicy,
    ...(built.suiteChecksums ? {
      suiteManifestSha256: built.suiteManifestSha256,
      suiteChecksumsSha256: createHash("sha256").update(built.suiteChecksums).digest("hex"),
    } : {}),
    enrollment: built.enrollment,
    systemUpdater: { ...updater, entry, targetFilesSha256, apk: updaterApkArtifact },
    targetFiles: targetArtifact,
    image: imageArtifact,
    avb: avbArtifact,
    record: recordArtifact,
    ota: otaArtifact,
    ...(manifestArtifact === undefined ? {} : { manifest: manifestArtifact }),
  };
  return receipt(path.join(workRoot, "sign-receipt.json"), run.bucket, `${run.prefix}/sign/receipt.json`, body);
}

async function withReleaseDirectory<T>(action: Request["action"], perform: (work: string) => Promise<T>) {
  await mkdir(workRoot, { recursive: true, mode: 0o700 });
  const work = await mkdtemp(path.join(workRoot, `${action}-`));
  try {
    return await perform(work);
  } finally {
    await rm(work, { recursive: true, force: true });
  }
}

export const pixelReleaseCommand = defineCommand({
  name: "pixel-release",
  summary: "Build or sign a Pixel 10a image on its prepared release guest",
  usage: "pixel-release build --delivery FILE [--native-ui --suite-apks DIR] | sign --build FILE --build-sha256 SHA --launcher-sha256 SHA [--controller-commit SHA] | historical or field --signer-provenance FILE, each with --commit SHA --run ID --attempt ID [--job-attempt ID] [--purpose release|qualification]",
  flags: {
    delivery: { kind: "string", description: "Protected launcher delivery receipt" },
    build: { kind: "string", description: "Pixel build receipt from this release attempt" },
    "build-sha256": { kind: "string", description: "SHA-256 of the exact private build receipt" },
    "launcher-sha256": { kind: "string", description: "SHA-256 of the independently admitted published launcher" },
    commit: { kind: "string", description: "Admitted Pixel product commit" },
    "signer-provenance": { kind: "string", description: "Inputs from the independently enrolled signer workflow" },
    "controller-commit": { kind: "string", description: "Protected signer checkout, defaults to the product commit" },
    run: { kind: "string", description: "GitHub workflow run ID" },
    attempt: { kind: "string", description: "GitHub workflow run attempt" },
    "job-attempt": { kind: "string", description: "GitHub workflow run attempt for this build or sign job (defaults to --attempt)" },
    purpose: { kind: "string", description: "Release or private qualification output lane (default release)" },
    "native-ui": { kind: "boolean", description: "Opt-in normal-AOSP Alpha suite staging (Headless Core + Launcher3 + native/suite apps)" },
    "suite-apks": { kind: "string", description: "Directory of signed release-suite-apks outputs with SHA256SUMS.txt (requires --native-ui)" },
  },
  run: async ({ flags, positionals }, ctx) => {
    const request = readRequest(flags, positionals);
    const { run } = request;
    let data;
    if (!("receipt" in request)) {
      const signer = await signerProvenance(request.signer);
      if (signer.privateBridgeSelection !== (request.action === "historical" ? "original-v1508-v1532" : "field")) throw new Error("Private signing requires the same protected source selection");
      const guest = await readGuestIdentity(ctx.rootDir, run, signer.toolCommit, true);
      data = await withReleaseDirectory(request.action, work => signPrivateIncrementals(guest, run, signer, work));
    } else {
      const file = path.resolve(ctx.cwd, request.receipt);
      const input = request.action === "build"
        ? { kind: "build" as const, delivery: await readDelivery(file), suiteApks: request.suiteApks === undefined ? undefined : path.resolve(ctx.cwd, request.suiteApks) }
        : { kind: "sign" as const, receipt: await readBuild(file, request) };
      const signer = request.action === "sign" && request.signer !== undefined ? await signerProvenance(request.signer) : undefined;
      if (signer?.privateBridgeSelection !== undefined) throw new Error("The original pair must use the historical signer");
      const controller = request.action === "sign" ? request.controllerCommit : run.commit;
      const guest = await readGuest(ctx.rootDir, run, signer?.toolCommit ?? controller, signer !== undefined);
      data = input.kind === "build"
        ? await withReleaseDirectory(input.kind, work => build(guest, run, input.delivery, work, input.suiteApks))
        : await withReleaseDirectory(input.kind, work => sign(guest, run, controller, input.receipt, work, signer));
    }
    return { ok: true, data, lines: [`Pixel release receipt gs://${data.stored.bucket}/${data.stored.object}#${data.stored.generation}`] };
  },
});
