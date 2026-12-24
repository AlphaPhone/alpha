#!/usr/bin/env node
// spec/release/index.md, "Story: Build a candidate"; spec/release/index.md, "Story: Sign a release"; spec/release/index.md, "Story: Publish a release"; spec/release/index.md, "A build is a candidate only when its verification recorded it distributable: no test mocks, the production bundle audit passed, Alpha's one signer, the runtime packaged with its notices, an on-device voice slot, and for an image its platform certificate"; spec/release/index.md, "An APK is admitted to the channel only as Alpha's launcher, first signed by Alpha's one key, at the candidate's version, not debuggable, of at most 2 GiB, and with only the entries a release may hold"; spec/release/index.md, "Phones read the launcher channel from the stable release of Alpha's repository, AlphaPhone/alpha, known by its permanent id; APKs kept under alternate repository slugs stay valid"; spec/release/index.md, "The anonymous download must return the exact size and digest before anything else moves"; spec/release/index.md, "The manifest is moved only after the download was verified, with the APK still in the channel's final inventory, the channel unchanged since publishing began, and the version above the floor and the published version as they are then"; spec/release/pilot.md, "Story: Update a pilot phone by cable"; spec/release/index.md, "Story: Read back a phone that updated itself"; spec/release/index.md, "A candidate is built only from an eliza pin that the branch its lock names reaches, by a compare made for exactly that pin"; spec/release/index.md, "The protected keys are proven to be the enrolled ones: each of the 23 OS certificates, the two verified-boot keys and Alpha's app key pairs with its committed public identity, none is a test key, and no two are the same"; spec/release/os.md, "Story: Sign a preserving OS update"; spec/release/os.md, "Story: Publish a signed OS update"; spec/release/os.md, "Story: Recover an image"
import pixelChannel from "../aosp/pixel10a-ota-channel.json" with { type: "json" };
import reviewedBridgeSources from "../aosp/pixel10a-bridge-sources.json" with { type: "json" };
import { admitPixelArchiveLayout, admittedPixelToolArguments } from "./pixel-archive.ts";
import { execFileSync, spawnSync } from "node:child_process";
import { constants as cryptoConstants, createHash, createPrivateKey, randomBytes, sign as signBytes, verify as verifyBytes, X509Certificate } from "node:crypto";
import { closeSync, constants, copyFileSync, createWriteStream, existsSync, fstatSync, linkSync, lstatSync, mkdirSync, mkdtempSync, openSync, readFileSync, readSync, readdirSync, readlinkSync, realpathSync, renameSync, rmSync, statSync, symlinkSync, writeFileSync, writeSync } from "node:fs";
import https from "node:https";
import { availableParallelism, homedir, tmpdir } from "node:os";
import { performance } from "node:perf_hooks";
import { gunzipSync } from "node:zlib";
import { basename, dirname, isAbsolute, join, resolve } from "node:path";
import { isDeepStrictEqual } from "node:util";
import { fileURLToPath } from "node:url";
import * as NodeServices from "@effect/platform-node/NodeServices";
import type * as ElizaOs from "@elizaos/os";
import type { AppliedCandidateChallenge } from "@elizaos/os";
import { alphaApkIdentity, resolveAapt2Path, verifyImageUpdater, type ImageUpdaterProfile } from "@repo/cli";
import { Data, Effect, Schema } from "effect";
import pilotUpdater from "../aosp/pilot-system-update-enrollment.json" with { type: "json" };
import keyManifest from "../aosp/signing/alpha-key-manifest.json" with { type: "json" };
import type { verify } from "./android.ts";
import * as Channel from "../gen/release.ts";
import {
  type Apk, type Blockers, type Compare, type Custody, type Readback, admitted, channelHealthy, channelManifest, channelRepository, channelRepositoryId, channelTag, clear, distributable,
  alternateRepositories, minimumReleaseCode, manifestNamed, maxApkBytes, custodyProven, retainedFloor, fallbackChannelTag, updatedItself, upstreamBlocks,
} from "../gen/release.ts";
import * as Pilot from "../gen/release__pilot.ts";
import * as Os from "../gen/release__os.ts";
import {
  type OsBuild, type OsManifest, type OsPlan, type OsSigned, maxOsBytes, maxOsRedirects, osImageAdmitted,
  osChannelHealthy, osChannelManifest, osChannelRepository, osChannelRepositoryId, osChannelTag, osAlternateRepositories,
  osManifestValid, osPlanAdmitted, osSignedKept,
} from "../gen/release__os.ts";

const app = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const SIGNER = join(app, "aosp/signing/release-signer.json");
const PACKAGE = "ai.alphacompute.alphaphone";
const KEYSTORE_PASSWORD = "ALPHA_APP_RELEASE_KEYSTORE_PASSWORD";
const PILOT_LOCKS = join(homedir(), ".local", "state", "alpha-pilot");
const ELIZA_LOCK = join(app, "../../eliza.lock.json");

export class UsageError extends Data.TaggedError("UsageError")<{ readonly message: string }> {}
export class ReleaseRefused extends Data.TaggedError("ReleaseRefused")<{ readonly message: string; readonly httpStatus?: number }> {}

const USAGE = [
  "pnpm release channel",
  "pnpm release blockers --apk-manifest FILE [--platform-certificate HEX]",
  "pnpm release admit --apk FILE --version N",
  "pnpm release manifest --apk FILE --version N [--notes TEXT] --out NEW_FILE   (notes of at most 500 characters)",
  "pnpm release upstream --out NEW_FILE",
  "pnpm release candidate --run FILE --number N --attempt N --apk-manifest FILE --upstream FILE [--platform-certificate HEX]",
  "pnpm release rerun|abandon --run FILE",
  "pnpm release mirror --run FILE --apk UNSIGNED --to DIR",
  "pnpm release plan --run FILE --apk UNSIGNED --out NEW_FILE",
  "pnpm release review --run FILE --plan FILE --plan-sha256 HEX",
  "pnpm release sign --run FILE --plan FILE --apk UNSIGNED --out NEW_FILE --keystore FILE --key-label LABEL [--apksigner PATH]",
  "pnpm release deliver --run FILE --apk SIGNED --apk-manifest FILE --to DIR",
  "pnpm release publish --run FILE --apk SIGNED --manifest FILE [--execute|--reconcile]",
  "pnpm release record --run FILE --manifest FILE",
  "pnpm release status",
  "pnpm release pilot --serial SERIAL --apk FILE --version N --record NEW_FILE [--stock-home PACKAGE/ACTIVITY]",
  "pnpm release readback --serial SERIAL --record NEW_FILE [--unattended] [--before FILE]",
  "pnpm release custody --out NEW_FILE [--scratch TMPFS_DIR]",
  "pnpm release pixel-sign --request FILE [--scratch TMPFS_DIR] < PROTECTED_KEY_STREAM",
  "pnpm release pixel-sign-retained --work DIR --selection original-v1508-v1532|field < PROTECTED_OTA_KEY_STREAM",
  "pnpm release pixel-resolve --challenge FILE --action finish-superseded|recover-withdrawn --applied-sha256 HEX --challenge-sha256 HEX --out NEW_FILE",
  "pnpm release os-plan --plan FILE --plan-sha256 HEX",
  "pnpm release os-sign --plan FILE --plan-sha256 HEX --target-files FILE --ota-tools FILE --work NEW_DIR [--scratch TMPFS_DIR]",
  "pnpm release os-manifest --ota FILE --asset NAME --out NEW_FILE [--receipt FILE] [--tag TAG] [--archive-tag TAG]",
  "pnpm release os-publish --run FILE --ota FILE --manifest FILE [--tag TAG] [--enrollment FILE] [--expected-pointer genesis|SHA256] [--pilot-signing RUN/ATTEMPT] [--execute]",
  "pnpm release os-status [--run FILE] [--min-timestamp N] [--manifest FILE] [--tag TAG]",
].join("\n");

const OS_CHANNEL_TAG = /^os-[A-Za-z0-9][A-Za-z0-9._-]{0,124}$/;
const VERSIONED_LAUNCHER_TAG = /^alpha-v([1-9][0-9]{0,9})$/;
const VERSIONED_OS_BUILD_TAG = /^alpha-os-alpha\.[1-9][0-9]{0,24}\.[1-9][0-9]{0,24}$/;
/** Whether `tag` names a dedicated OS OTA release channel (`os-*`), excluding launcher and versioned release tags. */
export const osChannelTagValid = (tag: string) => OS_CHANNEL_TAG.test(tag);
/** Whether `tag` names a versioned Pixel release that may hold a durable production whole OTA archive. */
export const versionedOsArchiveTagValid = (tag: string) => {
  const launcher = VERSIONED_LAUNCHER_TAG.exec(tag);
  if (launcher !== null) return Number(launcher[1]) <= 2_100_000_000;
  return VERSIONED_OS_BUILD_TAG.test(tag);
};

/** The manifest phones read, at the release of the channel's tag. */
export const manifestUrl = (tag: string = channelTag) => `https://github.com/${channelRepository}/releases/download/${tag}/${channelManifest}`;
/** Where the APK of `version` is kept on the channel. */
export const apkUrl = (version: number, repository: string = channelRepository, tag: string = channelTag) =>
  `https://github.com/${repository}/releases/download/${tag}/alpha-phone-${version}.apk`;
/** Whether `url` is an APK of `version` that the channel or an alternate name of its repository keeps. */
export const kept = (url: string, version: number) =>
  [channelRepository, ...alternateRepositories].some((repository) => [channelTag, fallbackChannelTag].some((tag) => url === apkUrl(version, repository, tag)));
/** The OS manifest phones read, at the release of the OS channel's tag. */
export const osManifestUrl = (tag: string = osChannelTag) => `https://github.com/${osChannelRepository}/releases/download/${tag}/${osChannelManifest}`;
/** Where the OS archive `asset` is kept on a release tag. */
export const osArchiveUrl = (asset: string, repository: string = osChannelRepository, tag: string = osChannelTag) =>
  `https://github.com/${repository}/releases/download/${tag}/${asset}`;
/** The GitHub release tag holding `asset` for `tag` (`tag` itself, or a versioned Pixel release for `os-stable`). */
export function osArchiveTagOf(url: string, asset: string, tag: string = osChannelTag): string | undefined {
  if ([osChannelRepository, ...osAlternateRepositories].some((repository) => url === osArchiveUrl(asset, repository, tag))) {
    return tag;
  }
  if (tag !== Os.stableOsChannelTag) return undefined;
  const prefix = `https://github.com/${osChannelRepository}/releases/download/`;
  const suffix = `/${asset}`;
  if (!url.startsWith(prefix) || !url.endsWith(suffix)) return undefined;
  const archiveTag = url.slice(prefix.length, url.length - suffix.length);
  return versionedOsArchiveTagValid(archiveTag) ? archiveTag : undefined;
}
/** Whether `url` is an OS archive of `asset` kept on `tag` (or, for `os-stable`, on its versioned Pixel release). */
export const osKept = (url: string, asset: string, tag: string = osChannelTag) =>
  osArchiveTagOf(url, asset, tag) !== undefined;

const sha256 = (bytes: Uint8Array) => createHash("sha256").update(bytes).digest("hex");
const hours = () => Math.floor(Date.now() / 3_600_000);

interface SignerRecord { readonly signerSha256: string; readonly lastRelease?: { readonly versionCode: number | null; readonly versionName?: string | null; readonly recordedAt?: string | null }; readonly apkSigningRotation?: unknown }
const signerRecord = (file: string = SIGNER) => JSON.parse(readFileSync(file, "utf8")) as SignerRecord;
/** The release signer Alpha enrolled: its one key. */
const reviewedSigner = () => signerRecord().signerSha256;

/** The rules of one machine of the spec, as gen derives them. */
interface Rules<S, E> {
  readonly initial: S;
  readonly parseState: (kept: unknown) => S | undefined;
  readonly enabled: (state: S, event: E) => boolean;
  readonly step: (state: S, event: E) => S;
}

/**
 * One machine of the spec kept in `file`: the state it reached and every event taken, written as each is taken.
 * An event its rules refuse is never taken, and nothing in the file changes.
 */
export function ledger<S, E extends { readonly type: string }>(rules: Rules<S, E>, file: string) {
  const kept = existsSync(file) ? JSON.parse(readFileSync(file, "utf8")) as { readonly state?: unknown; readonly taken?: readonly unknown[] } : {};
  const read = kept.state === undefined ? rules.initial : rules.parseState(kept.state);
  if (read === undefined) throw new ReleaseRefused({ message: `${file} holds no state the spec allows` });
  let state: S = read;
  const taken = [...(kept.taken ?? [])];
  return {
    get state() { return state; },
    get history(): readonly unknown[] { return taken; },
    can: (event: E) => rules.enabled(state, event),
    take(event: E) {
      if (!rules.enabled(state, event)) throw new ReleaseRefused({ message: `the spec refuses ${JSON.stringify(event)} from ${JSON.stringify(state)}` });
      state = rules.step(state, event);
      taken.push(event);
      writeFileSync(`${file}.partial`, `${JSON.stringify({ state, taken }, null, 2)}\n`);
      renameSync(`${file}.partial`, file);
      return state;
    },
  };
}

/**
 * Each reason eliza's judgement of a verify row gives, as the blocker the release spec names. An unsigned candidate is
 * not yet signed or recorded distributable; those two are judged once it is signed.
 */
export function blockersOf(reasons: readonly string[], signed: boolean): Blockers {
  const any = (...names: string[]) => reasons.some((reason) => names.includes(reason));
  return {
    mocks: any("TestMocksBuild"),
    audit: any("BundleNotAudited") || (signed && any("NotRecordedDistributable")),
    signer: any("SignerNotReviewed") || (signed && any("Unsigned")),
    runtime: any("RuntimeNotPackaged", "ProfileUnknown"),
    notices: any("RuntimeNoticesMissing", "LicenceUnrecorded", "LicenceBlocks"),
    voice: any("VoiceNotRecorded", "OnDeviceVoiceMissing", "VoiceAssetsUnverified", "VoiceUnqualified", "CloudPackagesVoice", "QaReceiptNotPassed"),
    platform: any("ImageCertificateUnreviewed"),
    upstream: false,
  };
}

/** The eliza source the build reads: a remote, the branch the pin follows, and the commit it pins. */
export interface Lock { readonly remote: string; readonly branch: string; readonly commit: string }

/** A recorded compare of a pin with its branch: the lock it was made for, and what GitHub answered. */
export interface UpstreamRecord extends Lock { readonly status: string; readonly mergeBase: string }

const elizaLock = (file: string = ELIZA_LOCK): Lock => {
  const { remote, branch, commit } = JSON.parse(readFileSync(file, "utf8")) as Partial<Lock>;
  if (typeof remote !== "string" || typeof branch !== "string" || typeof commit !== "string" || !/^[0-9a-f]{40}$/.test(commit)) throw new ReleaseRefused({ message: `${file} names no remote, branch and commit` });
  return { remote, branch, commit };
};

/** The pin-to-branch comparison's second page retains its merge base and omits the first page's file diffs. */
export function compareUrl(lock: Lock) {
  const repository = /^https:\/\/github\.com\/([\w.-]+\/[\w.-]+?)(?:\.git)?$/.exec(lock.remote)?.[1];
  if (repository === undefined) throw new ReleaseRefused({ message: `${lock.remote} is not a GitHub repository` });
  return `https://api.github.com/repos/${repository}/compare/${lock.commit}...${encodeURIComponent(lock.branch)}?per_page=1&page=2`;
}

/** Whether `record` is a compare made for exactly `lock`, and whether the branch contains the pinned commit. */
export function compared(record: Partial<UpstreamRecord>, lock: Lock): Compare {
  return {
    forThePin: record.remote === lock.remote && record.branch === lock.branch && record.commit === lock.commit,
    reached: record.mergeBase === lock.commit && (record.status === "identical" || record.status === "ahead"),
  };
}

function flags(argv: readonly string[], valued: readonly string[], switches: readonly string[] = []) {
  const values: Record<string, string> = {};
  const on = new Set<string>();
  for (let index = 0; index < argv.length; index++) {
    const name = (argv[index] ?? "").replace(/^--/, "");
    if (argv[index] === "--") continue;
    if (switches.includes(name)) { on.add(name); continue; }
    const value = argv[index + 1];
    if (!valued.includes(name) || value === undefined || value.startsWith("--")) throw new UsageError({ message: `unknown or empty argument ${argv[index]}` });
    values[name] = value;
    index++;
  }
  const need = (...names: string[]) => names.map((name) => {
    const value = values[name];
    if (value === undefined) throw new UsageError({ message: `--${name} required` });
    return value;
  });
  return { values, on, need };
}

const attempt = <A>(read: () => A) => Effect.try({ try: read, catch: (cause) => cause instanceof UsageError || cause instanceof ReleaseRefused ? cause : new ReleaseRefused({ message: cause instanceof Error ? cause.message : String(cause) }) });

const whole = (text: string, name: string) => {
  const number = Number(text);
  if (!Number.isSafeInteger(number) || number <= 0) throw new UsageError({ message: `--${name} must be a positive whole number` });
  return number;
};

let elizaOsModule: typeof ElizaOs | undefined;
let elizaOsPromise: Promise<typeof ElizaOs> | undefined;

async function loadElizaOs(): Promise<typeof ElizaOs> {
  if (elizaOsModule !== undefined) return elizaOsModule;
  elizaOsPromise ??= import("@elizaos/os").then(
    (loaded) => {
      elizaOsModule = loaded;
      return loaded;
    },
    (cause: unknown) => {
      elizaOsPromise = undefined;
      throw cause;
    },
  );
  return elizaOsPromise;
}

const elizaOs = () => Effect.tryPromise({ try: loadElizaOs, catch: refused });

function requireLoadedElizaOs(): typeof ElizaOs {
  if (elizaOsModule === undefined) {
    throw new ReleaseRefused({ message: "@elizaos/os must be loaded before calling pilotUpdate" });
  }
  return elizaOsModule;
}

if (process.env.VITEST) {
  await loadElizaOs().catch(() => undefined);
}

/**
 * What every release row of the verification's APK manifest (`pnpm android verify`) blocks, together; none at all is a
 * blocker of its own. The debug APK beside it is never distributed, so its debug signer blocks nothing here.
 */
const recordedBlockers = (file: string, platform: string | undefined, signed: boolean) => Effect.gen(function* () {
  const { apkReleaseBlockers } = yield* elizaOs();
  return yield* attempt(() => {
    const recorded = JSON.parse(readFileSync(file, "utf8")) as Partial<Pick<ReturnType<typeof verify>, "results">>;
    const review = { reviewedSigner: reviewedSigner(), ...(platform === undefined ? {} : { image: { platformCertificateSha256: platform } }) };
    const rows = (recorded.results ?? []).filter((row) => row.mode === "release").map((row) => blockersOf(apkReleaseBlockers(row, review), signed));
    const all = rows.reduce<Blockers>((sum, row) => ({
      mocks: sum.mocks || row.mocks, audit: sum.audit || row.audit, signer: sum.signer || row.signer, runtime: sum.runtime || row.runtime,
      notices: sum.notices || row.notices, voice: sum.voice || row.voice, platform: sum.platform || row.platform, upstream: sum.upstream || row.upstream,
    }), clear);
    return { rows: rows.length, blockers: rows.length === 0 ? { ...clear, audit: true } : all };
  });
});

/** The facts the admission rule reads from the APK's own bytes, never from a record of it. */
const apkFacts = (file: string) => Effect.gen(function* () {
  const {
    aaptManifestTree, listAndroidArtifactEntries, manifestFacts, parseAaptAttributeValue, parseXmlTree,
    readApkBuildFlags, readApkSignerDigest, snapshotAndroidArtifact,
  } = yield* elizaOs();
  const snapshot = yield* snapshotAndroidArtifact(file, { maxArtifactBytes: maxApkBytes });
  const tree = yield* aaptManifestTree(file);
  const facts = manifestFacts(tree);
  const identity = alphaApkIdentity(tree, { parseXmlTree, parseAaptAttributeValue });
  const signer = yield* readApkSignerDigest(file);
  const entries = yield* Effect.exit(listAndroidArtifactEntries(file, { artifactBytes: snapshot.bytes }));
  const flagged = yield* readApkBuildFlags(file, { artifactBytes: snapshot.bytes });
  const apk: Apk = {
    launcher: facts.packageName === PACKAGE && identity.variant === "launcher" && identity.home,
    signer: signer === reviewedSigner(),
    version: facts.versionCode ?? 0,
    debuggable: facts.application.debuggable !== null,
    bytes: snapshot.sizeBytes,
    entries: entries._tag === "Success" && flagged === "MocksOff",
  };
  return { apk, sha256: snapshot.sha256, signer, versionName: facts.versionName ?? "" };
});

const admit = (file: string, version: number) => Effect.gen(function* () {
  const read = yield* apkFacts(file);
  if (!admitted(read.apk, version)) return yield* new ReleaseRefused({ message: `${file} is not admitted to the channel as version ${version}: ${JSON.stringify(read.apk)}` });
  return read;
});

interface PilotDelivery {
  readonly attempt: string | undefined;
  readonly object: string | undefined;
  readonly generation: string | undefined;
}

/** The most a manifest or a compare read from the network may hold. */
const MANIFEST_BYTES = 64 * 1024;
const REDIRECTS = 5;

/** What an anonymous read of an address served: its size, digest, redirect count, and bytes when read whole. */
export interface Served { readonly size: number; readonly sha256: string; readonly bytes: Uint8Array; readonly redirects?: number }

/**
 * Alpha's channel as a release reads and writes it: the names of the assets its GitHub release keeps, an upload
 * under one name, and what anyone reads from an address, read no further than `bound` bytes. `recordFile` is where
 * the last recorded release is kept.
 */
export interface ChannelPort {
  readonly checkPilotDelivery?: (manifestFile: string, receipt?: PilotDelivery) => Effect.Effect<unknown, ReleaseRefused>;
  readonly assets: Effect.Effect<ReadonlyMap<string, string | null>, ReleaseRefused>;
  readonly upload: (file: string, name: string, clobber: boolean) => Effect.Effect<unknown, ReleaseRefused>;
  readonly read: (url: string, bound: number) => Effect.Effect<Served, ReleaseRefused>;
  readonly download?: (url: string, bound: number, destination: string) => Effect.Effect<Served, ReleaseRefused>;
  readonly recordFile: string;
}

const refused = (cause: unknown) => new ReleaseRefused({ message: cause instanceof Error ? cause.message : String(cause) });

const IDLE_TIMEOUT_MS = 30_000;
const GITHUB_RELEASE_HOSTS = new Set(Os.pinned.hosts.split(" "));

/** Whether `url` is read anonymously: HTTPS, with neither a user nor a password. */
const anonymous = (url: string) => {
  const at = URL.canParse(url) ? new URL(url) : undefined;
  return at !== undefined && at.protocol === "https:" && at.username === "" && at.password === "";
};

function singleHttpsHop(
  target: string | Lock,
  bound: number,
  destination?: string,
): Promise<{ readonly statusCode: number; readonly location: string | null; readonly served?: Served }> {
  const url = typeof target === "string" ? target : compareUrl(target);
  const headers: Record<string, string> = { "user-agent": "AlphaPhone-release", "cache-control": "no-cache, no-store", "accept-encoding": "identity" };
  if (typeof target !== "string" && process.env.GH_TOKEN) headers.authorization = `Bearer ${process.env.GH_TOKEN}`;
  return new Promise((resolvePromise, rejectPromise) => {
    let settled = false;
    let sink: ReturnType<typeof createWriteStream> | undefined;
    const req = https.request(
      url,
      { method: "GET", headers, timeout: IDLE_TIMEOUT_MS },
      (res) => {
        const statusCode = res.statusCode ?? 0;
        const location = typeof res.headers.location === "string" ? res.headers.location : null;
        if (statusCode >= 300 && statusCode < 400 && location !== null) {
          res.resume();
          if (!settled) {
            settled = true;
            resolvePromise({ statusCode, location });
          }
          return;
        }
        if (statusCode < 200 || statusCode >= 300) {
          res.resume();
          fail(new ReleaseRefused({ message: `${url} answered ${statusCode}`, httpStatus: statusCode }));
          return;
        }
        const hash = createHash("sha256");
        const kept: Uint8Array[] = [];
        sink = destination !== undefined ? createWriteStream(destination, { flags: "wx", mode: 0o600 }) : undefined;
        let size = 0;
        sink?.on("error", (err) => fail(err));
        res.on("data", (chunk: Buffer) => {
          if (settled) return;
          size += chunk.length;
          if (size > bound) {
            fail(new Error(`${url} serves more than ${bound} bytes`));
            return;
          }
          hash.update(chunk);
          if (sink !== undefined) {
            if (!sink.write(chunk)) {
              res.pause();
              sink.once("drain", () => { if (!settled) res.resume(); });
            }
          } else if (bound <= MANIFEST_BYTES) {
            kept.push(chunk);
          }
        });
        res.on("end", () => {
          if (settled) return;
          const finish = () => {
            if (settled) return;
            settled = true;
            resolvePromise({ statusCode, location, served: { size, sha256: hash.digest("hex"), bytes: Buffer.concat(kept) } });
          };
          if (sink !== undefined) {
            sink.end(finish);
          } else {
            finish();
          }
        });
        res.on("close", () => {
          if (!settled && !res.complete) fail(new Error(`${url} connection closed prematurely`));
        });
        res.on("error", (err) => fail(err));
      },
    );
    const fail = (err: Error) => {
      if (settled) return;
      settled = true;
      req.destroy();
      sink?.destroy();
      if (destination !== undefined) rmSync(destination, { force: true });
      rejectPromise(err);
    };
    req.on("timeout", () => fail(new Error(`${url} stalled for more than ${IDLE_TIMEOUT_MS}ms`)));
    req.on("error", (err) => fail(err));
    req.end();
  });
}

/**
 * What `url` serves to anyone: over HTTPS only, through at most `maxHops` redirects that stay HTTPS, carry no
 * credentials, and stay within `allowedHosts` when given, hashed as it streams with an idle socket timeout.
 */
const anonymousRead = (
  url: string,
  bound: number,
  options: { readonly allowedHosts?: ReadonlySet<string>; readonly maxHops?: number; readonly destination?: string } = {},
) => Effect.tryPromise({
  try: async () => {
    const maxHops = options.maxHops ?? REDIRECTS;
    let at = url;
    for (let hop = 0; hop <= maxHops; hop++) {
      if (!anonymous(at)) throw new Error(`${at} is not an anonymous HTTPS address`);
      const parsed = new URL(at);
      if (options.allowedHosts !== undefined && !options.allowedHosts.has(parsed.hostname.toLowerCase())) {
        throw new Error(`${parsed.hostname} is outside the allowed channel host set`);
      }
      const answer = await singleHttpsHop(at, bound, options.destination);
      if (answer.statusCode >= 300 && answer.statusCode < 400 && answer.location !== null) {
        if (hop === maxHops) throw new Error(`${url} redirects more than ${maxHops} times`);
        at = new URL(answer.location, at).href;
        continue;
      }
      if (answer.served === undefined) throw new Error(`${at} returned no body`);
      return { ...answer.served, redirects: hop };
    }
    throw new Error(`${url} redirects more than ${maxHops} times`);
  },
  catch: (cause) => cause instanceof ReleaseRefused ? cause : refused(cause),
});

const gh = (...args: string[]) => Effect.try({ try: () => execFileSync("gh", args, { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"] }), catch: refused });

const decodeReleaseAsset = Schema.decodeUnknownSync(Schema.fromJsonString(Schema.Tuple([Schema.String, Schema.NullOr(Schema.String)])));

/** The control characters a phone does not show in a version name. */
const controlled = (name: string) => [...name].some((character) => (character.codePointAt(0) ?? 0) <= 0x1f || character.codePointAt(0) === 0x7f);

const validAssetName = (name: string) =>
  name !== "" &&
  name !== "." &&
  name !== ".." &&
  basename(name) === name &&
  !name.includes("/") &&
  !name.includes("\\") &&
  !name.includes("#") &&
  !controlled(name);

function stageAssetFile(source: string, name: string): { readonly path: string; readonly cleanup: () => void } {
  if (!statSync(source, { throwIfNoEntry: false })?.isFile()) {
    throw new Error(`upload source is not a readable file: ${source}`);
  }
  if (basename(source) === name) return { path: source, cleanup: () => undefined };
  const stageDir = mkdtempSync(join(tmpdir(), "alpha-release-upload-"));
  const staged = join(stageDir, name);
  try {
    if (staged.includes("#")) throw new Error("staged upload path must not contain '#'");
    try {
      symlinkSync(source, staged);
    } catch {
      try {
        linkSync(source, staged);
      } catch {
        copyFileSync(source, staged);
      }
    }
  } catch (cause) {
    rmSync(stageDir, { recursive: true, force: true });
    throw cause;
  }
  return {
    path: staged,
    cleanup: () => { rmSync(stageDir, { recursive: true, force: true }); },
  };
}

/** A GitHub release channel port pinned to `repo`, `repoId`, `tag`, and optional host allowlist, staging uploads under `name`. */
export function githubChannelFor(
  tag: string,
  repo: string = channelRepository,
  repoId: number = channelRepositoryId,
  policy: Pick<NonNullable<Parameters<typeof anonymousRead>[2]>, "allowedHosts" | "maxHops"> = {},
  runGh: (...args: string[]) => Effect.Effect<string, ReleaseRefused> = gh,
): ChannelPort {
  const repoFlag = `--repo=${repo}`;
  return {
    ...(repoId === osChannelRepositoryId && tag === osChannelTag ? {
      checkPilotDelivery: (manifestFile: string, receipt?: PilotDelivery) => Effect.try({ try: () => execFileSync("python3", [
        resolve(app, "../../scripts/ci/app_update_producer.py"), "verify-pilot-delivery", receipt?.attempt ?? "",
        resolve(manifestFile), receipt?.object ?? "", receipt?.generation ?? "",
      ], { stdio: ["ignore", "ignore", "pipe"] }), catch: refused }),
    } : {}),
    assets: Effect.gen(function* () {
      const id = (yield* runGh("release", "view", tag, repoFlag, "--json", "databaseId", "--jq", ".databaseId")).trim();
      if (!/^[1-9][0-9]*$/.test(id)) return yield* new ReleaseRefused({ message: `GitHub returned an invalid release ID for ${tag}` });
      const rows = yield* runGh("api", `repos/${repo}/releases/${id}/assets?per_page=100`, "--paginate", "--jq", ".[] | [.name,.digest] | @json");
      return yield* Effect.try({ try: () => {
        const assets = new Map<string, string | null>();
        for (const row of rows.trim().split("\n").filter(Boolean)) {
          const [name, digest] = decodeReleaseAsset(row);
          if (assets.has(name)) throw new Error(`GitHub listed ${name} more than once`);
          assets.set(name, /^sha256:([a-f0-9]{64})$/.exec(digest ?? "")?.[1] ?? null);
        }
        return assets;
      }, catch: refused });
    }).pipe(Effect.mapError((failure) => {
      const status = /\(HTTP (\d{3})\)/.exec(failure.message)?.[1];
      return status ? new ReleaseRefused({ message: failure.message, httpStatus: Number(status) }) : failure;
    })),
    upload: (file, name, clobber) => Effect.gen(function* () {
      if (!validAssetName(name)) {
        return yield* new ReleaseRefused({ message: `upload asset name must be a single clean filename: ${JSON.stringify(name)}` });
      }
      const resolved = resolve(file);
      if (resolved.includes("#")) return yield* new ReleaseRefused({ message: "upload file paths must not contain '#'" });
      const actualId = Number((yield* runGh("api", `repos/${repo}`, "--jq", ".id")).trim());
      if (actualId !== repoId) {
        return yield* new ReleaseRefused({ message: `${repo} resolved to repository id ${actualId}, expected ${repoId}` });
      }
      return yield* Effect.acquireUseRelease(
        Effect.try({ try: () => stageAssetFile(resolved, name), catch: refused }),
        (staged) => runGh("release", "upload", tag, ...(clobber ? ["--clobber"] : []), repoFlag, "--", staged.path),
        (staged) => Effect.sync(() => { staged.cleanup(); }),
      );
    }),
    read: (url, bound) => anonymousRead(url, bound, policy),
    download: (url, bound, destination) => anonymousRead(url, bound, { ...policy, destination }),
    recordFile: SIGNER,
  };
}

/** Builds the launcher GitHub release channel over `runGh`. */
export function createGithubChannel(runGh: (...args: string[]) => Effect.Effect<string, ReleaseRefused> = gh): ChannelPort {
  return githubChannelFor(channelTag, channelRepository, channelRepositoryId, {}, runGh);
}

/** The launcher channel on GitHub: its stable release through `gh`, and what anyone downloads from it. */
export const githubChannel: ChannelPort = createGithubChannel();
const launcherReadbackChannel = githubChannelFor(channelTag, channelRepository, channelRepositoryId, { allowedHosts: GITHUB_RELEASE_HOSTS });
/** Builds an OS GitHub release channel port for `tag` over `runGh`. */
export function createGithubOsChannel(tag: string = osChannelTag, runGh: (...args: string[]) => Effect.Effect<string, ReleaseRefused> = gh): ChannelPort {
  return githubChannelFor(tag, osChannelRepository, osChannelRepositoryId, { allowedHosts: GITHUB_RELEASE_HOSTS, maxHops: maxOsRedirects }, runGh);
}
/** The default OS channel on GitHub: its `os-pilot` release through `gh`, and what anyone downloads from it. */
export const githubOsChannel: ChannelPort = createGithubOsChannel(osChannelTag);

const text = (served: Served) => new TextDecoder().decode(served.bytes);

/** Anonymous response at the URL installed phones use. Only a missing asset may start an empty channel. */
const launcherPointer = (port: ChannelPort) => Effect.gen(function* () {
  const served = yield* Effect.catch(port.read(manifestUrl(), MANIFEST_BYTES), (error) =>
    error.httpStatus === 404 ? Effect.succeed(undefined) : Effect.fail(error));
  if (served === undefined) {
    if ((yield* port.assets).has(channelManifest)) return yield* new ReleaseRefused({ message: "the listed launcher manifest was not served", httpStatus: 404 });
    return { version: 0, digest: undefined };
  }
  const parsed = yield* attempt((): unknown => JSON.parse(text(served)));
  if (typeof parsed !== "object" || parsed === null || !("versionCode" in parsed) || typeof parsed.versionCode !== "number" ||
      !Number.isSafeInteger(parsed.versionCode) || parsed.versionCode < 1) {
    return yield* new ReleaseRefused({ message: "the channel manifest has no positive versionCode" });
  }
  return { version: parsed.versionCode, digest: served.sha256 };
});

/** The versions of the APKs the channel keeps, `alpha-phone-<version>.apk`, whoever uploaded them. */
const retainedVersions = (names: readonly string[]) =>
  names.flatMap((name) => /^alpha-phone-([1-9][0-9]{0,9})\.apk$/.exec(name)?.[1] ?? []).map(Number).filter((version) => version <= 2_100_000_000);

/** Whether a keystore is held as the protected environment holds it: an absolute, owner-only file outside every Git tree, with its password given. */
function guardedKeystore(file: string) {
  const stat = isAbsolute(file) ? lstatSync(file, { throwIfNoEntry: false }) : undefined;
  if (stat === undefined || !stat.isFile() || (stat.mode & 0o077) !== 0 || !process.env[KEYSTORE_PASSWORD]) return false;
  for (let directory = dirname(realpathSync(file)); ; directory = dirname(directory)) {
    if (existsSync(join(directory, ".git"))) return false;
    if (dirname(directory) === directory) return true;
  }
}

/** A plan the reviewer read: the run, attempt and exact unsigned APK it signs, with Alpha's one signer. */
interface Plan { readonly number: number; readonly attempt: number; readonly unsignedSha256: string; readonly signerSha256: string; readonly packageName: string }

export const launcherLedger = (file: string) => ledger<Channel.Channel, Channel.Event>({
  ...Channel,
  parseState(value: unknown) {
    if (typeof value === "object" && value !== null && "stage" in value && value.stage === "Delivered"
      && "qualifiedAt" in value && value.qualifiedAt === 0) {
      const { qualifiedAt: _retired, ...delivered } = value;
      return Channel.parseState(delivered);
    }
    return Channel.parseState(value);
  },
}, file);

type LauncherPublication = {
  readonly run: ReturnType<typeof launcherLedger>; readonly port: ChannelPort; readonly apk: string; readonly manifestFile: string;
  readonly read: { readonly sha256: string; readonly apk: Apk };
};

function replayedPublication(run: LauncherPublication["run"]): boolean {
  let state = Channel.initial;
  let moved = false;
  for (const raw of run.history) {
    const event = Channel.parseEvent(raw);
    if (event === undefined || !Channel.enabled(state, event)) return false;
    state = Channel.step(state, event);
    if (event.type === "beginPointerMove" || event.type === "movePointer") moved = true;
    else if (event.type !== "readBack" && event.type !== "confirmPublication" && event.type !== "record") moved = false;
  }
  return moved && isDeepStrictEqual(state, run.state);
}

const launcherInventory = (port: ChannelPort, number: number) => Effect.gen(function* () {
  const name = `alpha-phone-${number}.apk`;
  const assets = yield* port.assets;
  return { present: assets.has(name), apkDigest: assets.get(name), manifestDigest: assets.get(channelManifest),
    otherFloor: retainedFloor(retainedVersions([...assets.keys()].filter((asset) => asset !== name))) };
});

const manifestReadbackDelays = [5_000, 10_000, 15_000, ...Array<number>(19).fill(30_000)];
const transientChannelRead = (error: ReleaseRefused | UsageError) =>
  error._tag === "ReleaseRefused" && (error.httpStatus === 404 || error.httpStatus === 429 || (error.httpStatus !== undefined && error.httpStatus >= 500 && error.httpStatus < 600));

const readPublishedApk = (port: ChannelPort, number: number, size: number) => Effect.gen(function* () {
  const read = port.read(apkUrl(number), size);
  for (const delay of manifestReadbackDelays) {
    const served = yield* Effect.catch(read, (error) => transientChannelRead(error) ? Effect.succeed(undefined) : Effect.fail(error));
    if (served !== undefined) return served;
    yield* Effect.sleep(delay);
  }
  return yield* read;
});

const exactLauncherApk = ({ port, run, read }: LauncherPublication) => Effect.gen(function* () {
  const served = yield* readPublishedApk(port, run.state.number, maxApkBytes);
  return served.size === read.apk.bytes && served.sha256 === read.sha256;
});

type ExpectedLauncher = { readonly number: number; readonly manifestDigest: string; readonly apkDigest: string };
type LauncherObservation = { readonly kind: "exact" }
  | { readonly kind: "pending" | "conflict"; readonly reason: string; readonly named?: number };

const observeLauncherChannel = (port: ChannelPort, expected: ExpectedLauncher): Effect.Effect<LauncherObservation, ReleaseRefused | UsageError> =>
  Effect.gen(function* () {
    const pointer = yield* launcherPointer(port);
    if (pointer.version > expected.number) return { kind: "conflict", reason: `the public channel advanced to ${pointer.version}`, named: pointer.version } as const;
    if (pointer.version === expected.number && pointer.digest !== expected.manifestDigest) {
      return { kind: "conflict", reason: `the public manifest for ${expected.number} has a different SHA-256` } as const;
    }
    const origin = yield* launcherInventory(port, expected.number);
    if (origin.otherFloor >= expected.number) return { kind: "conflict", reason: `GitHub retains newer APK ${origin.otherFloor}` } as const;
    if (origin.apkDigest && origin.apkDigest !== expected.apkDigest) return { kind: "conflict", reason: `GitHub retained a different APK for ${expected.number}` } as const;
    if (pointer.version < expected.number) return { kind: "pending", reason: `the public manifest names ${pointer.version}`, named: pointer.version } as const;
    if (!origin.apkDigest) return { kind: "pending", reason: `GitHub has no APK digest for ${expected.number}` } as const;
    if (origin.manifestDigest !== expected.manifestDigest) return { kind: "pending", reason: `the GitHub manifest digest is ${origin.manifestDigest ?? "unavailable"}` } as const;
    return { kind: "exact" } as const;
  });

const waitForLauncherChannel = (port: ChannelPort, expected: ExpectedLauncher, delays: readonly number[] = manifestReadbackDelays) =>
  Effect.gen(function* () {
    const observe = Effect.catch(observeLauncherChannel(port, expected), (error) => transientChannelRead(error)
      ? Effect.succeed({ kind: "pending", reason: error.message } as const) : Effect.fail(error));
    let result: LauncherObservation = yield* observe;
    for (const delay of delays) {
      if (result.kind !== "pending") break;
      yield* Effect.sleep(delay);
      result = yield* observe;
    }
    return result;
  });

/** Confirms a protected publication from its original event history and fresh, read-only channel evidence. */
export const reconcilePublication = (publication: LauncherPublication) => Effect.gen(function* () {
  const { run, port, manifestFile } = publication;
  const { number, stage } = run.state;
  if ((stage !== "Verified" && stage !== "Published" && stage !== "Recorded") || !replayedPublication(run)) {
    return yield* new ReleaseRefused({ message: "the release history does not prove a previous pointer move for this candidate" });
  }
  const digest = yield* attempt(() => sha256File(manifestFile));
  if (!(yield* exactLauncherApk(publication))) return yield* new ReleaseRefused({ message: "the retained APK differs from the admitted APK" });
  const channel = yield* waitForLauncherChannel(port, { number, manifestDigest: digest, apkDigest: publication.read.sha256 });
  if (channel.kind !== "exact") return yield* new ReleaseRefused({ message: `cannot confirm archived launcher ${number}: ${channel.reason}` });
  if (stage === "Verified") return yield* attempt(() => run.take({ type: "confirmPublication", priorMove: true, exact: true }));
  if (!run.state.pointerRead) return yield* attempt(() => run.take({ type: "readBack", named: number }));
  return run.state;
});

/** Uploads the delivered APK and moves the pointer once, then waits for the ordinary anonymous URL to serve the exact manifest. */
export const publishRelease = (publication: LauncherPublication, delays: readonly number[] = manifestReadbackDelays) => Effect.gen(function* () {
  const { run, port, apk, manifestFile, read } = publication;
  const number = run.state.number;
  const name = `alpha-phone-${number}.apk`;
  const initial = yield* launcherPointer(port);
  const inventory = yield* launcherInventory(port, number);
  const digest = yield* attempt(() => sha256File(manifestFile));
  if (initial.version === number || inventory.manifestDigest === digest) {
    return yield* new ReleaseRefused({ message: "the candidate manifest is already present; use --reconcile with the original publish ledger" });
  }
  for (const version of [initial.version, inventory.otherFloor])
    if (run.can({ type: "retainElsewhere", version })) yield* attempt(() => run.take({ type: "retainElsewhere", version }));
  if (run.state.stage !== "Verified") {
    const existing = inventory.present;
    const upload = { type: "upload" as const, now: hours(), existing, apk: read.apk };
    if (!run.can(upload)) return yield* new ReleaseRefused({ message: `the spec refuses the upload of ${number}: ${JSON.stringify(run.state)}` });
    if (!existing) yield* port.upload(apk, name, false);
    yield* attempt(() => run.take(upload));
    const exact = yield* exactLauncherApk(publication);
    yield* attempt(() => run.take({ type: "verifyDownload", exact }));
    if (!exact) return yield* new ReleaseRefused({ message: "the anonymous download is not the admitted APK; the manifest is not moved" });
  } else if (!(yield* exactLauncherApk(publication))) {
    return yield* new ReleaseRefused({ message: "the anonymous download is not the admitted APK; the manifest is not moved" });
  }
  const final = yield* launcherInventory(port, number);
  const before = yield* launcherPointer(port);
  const move = { type: "movePointer" as const, present: final.present && final.apkDigest === read.sha256, unchanged: final.otherFloor < number &&
    before.digest === initial.digest && final.manifestDigest === initial.digest };
  if (!run.can(move)) return yield* new ReleaseRefused({ message: `the manifest is not moved: ${JSON.stringify(move)} at ${JSON.stringify(run.state)}` });
  yield* attempt(() => run.take({ ...move, type: "beginPointerMove" }));
  yield* port.upload(manifestFile, channelManifest, true);
  yield* attempt(() => run.take(move));
  const channel = yield* waitForLauncherChannel(port, { number, manifestDigest: digest, apkDigest: read.sha256 }, delays);
  if (channel.kind === "exact") return yield* attempt(() => run.take({ type: "readBack", named: number }));
  const observation = channel.named === undefined ? undefined : { type: "readBack" as const, named: channel.named };
  if (observation && run.can(observation)) yield* attempt(() => run.take(observation));
  return yield* new ReleaseRefused({ message: `could not confirm published launcher ${number}: ${channel.reason}; keep the ledger for --reconcile` });
});

/** Wire representation of `alpha-os-update.json` read by Android's `UpdateChannel`. */
export interface OsManifestWire {
  readonly schema: 1;
  readonly product: string;
  readonly device: string;
  readonly url: string;
  readonly sha256: string;
  readonly sizeBytes: number;
  readonly buildFingerprint: string;
  readonly buildTimestamp: number;
}

const OS_ASSET_NAME = /^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.zip$/;
const OS_BUILD_VARIANT = /^[^\s:/]+\/[^\s:/]+\/[^\s:/]+:[^\s:/]+\/[^\s:/]+\/[^\s:/]+:([A-Za-z0-9._-]+)\/([A-Za-z0-9._,-]+)$/;

/** Parsed `:<build-type>/<build-tags>` identity from an Android build fingerprint. */
export interface OsBuildVariant {
  readonly buildType: string;
  readonly buildTags: string;
  readonly flavor: string;
}

/** Extracts the trailing `:<build-type>/<build-tags>` suffix (such as `user/release-keys` or `userdebug/test-keys`) from a build fingerprint. */
export function osBuildVariant(fingerprint: string): OsBuildVariant | undefined {
  if (fingerprint.trim() !== fingerprint || /\s/.test(fingerprint)) return undefined;
  const match = OS_BUILD_VARIANT.exec(fingerprint);
  if (match === null) return undefined;
  const [, buildType = "", buildTags = ""] = match;
  return { buildType, buildTags, flavor: `${buildType}/${buildTags}` };
}

/**
 * Returns true only when both OS fingerprints parse valid `:<build-type>/<build-tags>` suffixes and share
 * the exact same build type and signing key tags (refusing `userdebug/test-keys` <-> `user/release-keys` cross-key OTAs).
 */
export function isCompatibleOsBuildTransition(liveFingerprint: string, candidateFingerprint: string): boolean {
  const live = osBuildVariant(liveFingerprint);
  const candidate = osBuildVariant(candidateFingerprint);
  return live !== undefined && candidate !== undefined && live.buildType === candidate.buildType && live.buildTags === candidate.buildTags;
}

/** Subset of `pilot-system-update-enrollment.json` checked before publishing onto an enrolled OS channel tag. */
export interface OsPilotEnrollmentRecord {
  readonly manifestUrl?: string;
  readonly enrolledBuildFingerprint?: string;
  readonly rotatePlatformOrAVBKeys?: boolean;
}

/**
 * Refuses publishing a cross-key candidate (for example `user/release-keys`) onto a channel pinned by a
 * non-rotating pilot enrollment descriptor (for example `os-pilot` carrying `userdebug/test-keys` phones),
 * even if the live channel manifest is temporarily absent.
 */
export function assertOsChannelEnrollmentCompatible(
  tag: string,
  candidateFingerprint: string,
  enrollment: OsPilotEnrollmentRecord,
): void {
  if (enrollment.rotatePlatformOrAVBKeys !== false) return;
  if (enrollment.manifestUrl !== osManifestUrl(tag)) return;
  const enrolled = typeof enrollment.enrolledBuildFingerprint === "string" ? enrollment.enrolledBuildFingerprint : "";
  if (!isCompatibleOsBuildTransition(enrolled, candidateFingerprint)) {
    const enrolledFlavor = osBuildVariant(enrolled)?.flavor ?? "unknown";
    const candidateFlavor = osBuildVariant(candidateFingerprint)?.flavor ?? "unknown";
    throw new ReleaseRefused({
      message: `OS channel ${tag} is pinned by pilot enrollment to ${enrolledFlavor} (${enrolled}) with rotatePlatformOrAVBKeys=false and refuses cross-key ${candidateFlavor} (${candidateFingerprint})`,
    });
  }
}

const osRunOf = (file: string) => ledger<Os.Os, Os.Event>(Os, file);

type OsPointer =
  | { readonly kind: "Absent" }
  | { readonly kind: "Named"; readonly timestamp: number; readonly sha256: string; readonly buildFingerprint?: string };

const readOsPointer = (port: ChannelPort, tag: string = osChannelTag): Effect.Effect<OsPointer, ReleaseRefused | UsageError> => Effect.gen(function* () {
  const read = yield* Effect.catch(port.read(osManifestUrl(tag), MANIFEST_BYTES), (failure) =>
    failure.httpStatus === 404 ? Effect.succeed(undefined) : Effect.fail(failure));
  if (read === undefined) {
    if ((yield* port.assets).has(osChannelManifest)) {
      return yield* new ReleaseRefused({ message: "the listed OS manifest could not be read anonymously", httpStatus: 404 });
    }
    return { kind: "Absent" };
  }
  if ((read.redirects ?? 0) > maxOsRedirects) {
    return yield* new ReleaseRefused({ message: "the OS manifest exceeded the channel redirect limit" });
  }
  const parsed = yield* attempt((): unknown => JSON.parse(text(read)));
  const timestamp = typeof parsed === "object" && parsed !== null && "buildTimestamp" in parsed ? parsed.buildTimestamp : undefined;
  if (typeof timestamp !== "number" || !Number.isSafeInteger(timestamp) || timestamp <= 0) {
    return yield* new ReleaseRefused({ message: "the live OS manifest does not name a positive integer build timestamp" });
  }
  const rawFingerprint = typeof parsed === "object" && parsed !== null && "buildFingerprint" in parsed ? parsed.buildFingerprint : undefined;
  if (rawFingerprint !== undefined && typeof rawFingerprint !== "string") {
    return yield* new ReleaseRefused({ message: "the live OS manifest has a non-string buildFingerprint" });
  }
  const buildFingerprint = typeof rawFingerprint === "string" && rawFingerprint !== "" ? rawFingerprint : undefined;
  return { kind: "Named", timestamp, sha256: read.sha256, ...(buildFingerprint === undefined ? {} : { buildFingerprint }) };
});

const waitForPublishedOsPointer = (port: ChannelPort, tag: string, before: OsPointer, timestamp: number, delays: readonly number[]) => Effect.gen(function* () {
  for (const delay of delays) {
    const observed = yield* Effect.catch(readOsPointer(port, tag), (error) =>
      transientChannelRead(error) ? Effect.succeed(undefined) : Effect.fail(error));
    if (observed?.kind === "Named" && (observed.timestamp === timestamp || before.kind === "Absent" || observed.sha256 !== before.sha256)) return observed;
    if (delay > 0) yield* Effect.sleep(delay);
  }
  return yield* readOsPointer(port, tag);
});

/** Translates a candidate or live OS manifest into the domain facts `spec/release/os.md` checks. */
export function osManifestFacts(
  manifest: Partial<OsManifestWire>,
  redirects: number,
  signedByEnrolled: boolean,
  wipes = false,
  downgrades = false,
): OsManifest {
  const rawUrl = typeof manifest.url === "string" ? manifest.url : "";
  const parsedUrl = URL.canParse(rawUrl) ? new URL(rawUrl) : undefined;
  const https = parsedUrl !== undefined && parsedUrl.protocol === "https:";
  const credentials = parsedUrl !== undefined && (parsedUrl.username !== "" || parsedUrl.password !== "");
  const allowedHost = parsedUrl !== undefined && GITHUB_RELEASE_HOSTS.has(parsedUrl.hostname.toLowerCase());
  const bytes = typeof manifest.sizeBytes === "number" && Number.isSafeInteger(manifest.sizeBytes) ? manifest.sizeBytes : 0;
  const timestamp = typeof manifest.buildTimestamp === "number" && Number.isSafeInteger(manifest.buildTimestamp) ? manifest.buildTimestamp : 0;
  return {
    schema: typeof manifest.schema === "number" && Number.isSafeInteger(manifest.schema) ? manifest.schema : 0,
    product: typeof manifest.product === "string" ? manifest.product : "",
    device: typeof manifest.device === "string" ? manifest.device : "",
    https,
    credentials,
    allowedHost,
    redirects,
    sha256Valid: typeof manifest.sha256 === "string" && HEX.test(manifest.sha256),
    bytes,
    fingerprintValid: typeof manifest.buildFingerprint === "string" && OS_FINGERPRINT.test(manifest.buildFingerprint) && !qualificationBuild.test(manifest.buildFingerprint),
    timestamp,
    signedByEnrolled,
    wipes,
    downgrades,
  };
}

const qualificationBuild = /(?:^|[|,/])alpha\.qual\./;

function requireGithubOtaSize(file: string) {
  if (statSync(file).size >= 2 ** 31) throw new ReleaseRefused({ message: "GitHub requires the complete preserving OTA to be smaller than 2 GiB" });
}

/** Reads the authenticated OTA identity for the public channel and excludes private qualification images. */
export function inspectOsOtaArchive(file: string, expectedCert: string = Os.pinned.certificate) {
  requireGithubOtaSize(file);
  const scratch = mkdtempSync(join(tmpdir(), "alpha-os-verify-"));
  try {
    const metadata = fieldsOf(unzipText(file, "META-INF/com/android/metadata"));
    const signer = wholeFileSigner(file, scratch);
    const postBuild = metadata["post-build"] ?? "";
    if (qualificationBuild.test(postBuild) || qualificationBuild.test(metadata["post-build-incremental"] ?? "")) {
      throw new ReleaseRefused({ message: "A private Pixel qualification image cannot enter the public OS channel" });
    }
    const rawTime = metadata["post-timestamp"] ?? "";
    const postTimestamp = /^[1-9][0-9]{0,18}$/.test(rawTime) ? Number(rawTime) : 0;
    const wipes = Object.hasOwn(metadata, "ota-wipe");
    const downgrades = Object.hasOwn(metadata, "ota-downgrade");
    const abType = metadata["ota-type"] === "AB";
    const preDevice = metadata["pre-device"] ?? "";
    const sha = sha256File(file);
    const sizeBytes = statSync(file).size;
    return {
      sha256: sha,
      sizeBytes,
      signer,
      enrolled: signer !== "" && signer === expectedCert,
      abType,
      preDevice,
      postBuild,
      postTimestamp,
      wipes,
      downgrades,
    };
  } finally {
    rmSync(scratch, { recursive: true, force: true });
  }
}

/**
 * Publishes an admitted signed OS OTA archive to the OS channel: observes the current pointer timestamp,
 * uploads the archive immutably (or verifies it is already retained on its versioned release for `os-stable`),
 * verifies anonymous HTTPS download within the redirect cap, moves `alpha-os-update.json` only after
 * verification, and reads it back.
 */
export const publishOsRelease = ({ run, port, archivePort, ota, manifestFile, assetName, manifest, modelManifest, tag = osChannelTag, expectedPointer, pilotDelivery }: {
  readonly run: ReturnType<typeof osRunOf>;
  readonly port: ChannelPort;
  readonly archivePort?: ChannelPort | undefined;
  readonly ota: string;
  readonly manifestFile: string;
  readonly assetName: string;
  readonly manifest: OsManifestWire;
  readonly modelManifest: OsManifest;
  readonly tag?: string;
  readonly expectedPointer?: string | undefined;
  readonly pilotDelivery?: PilotDelivery;
}, delays: readonly number[] = manifestReadbackDelays) => Effect.gen(function* () {
  if (!osChannelTagValid(tag)) {
    return yield* new ReleaseRefused({ message: `OS channel tag must match os-*, not ${JSON.stringify(tag)}` });
  }
  const archiveTag = osArchiveTagOf(manifest.url, assetName, tag);
  if (archiveTag === undefined) {
    return yield* new ReleaseRefused({ message: `OS manifest URL ${manifest.url} does not name a kept ${tag} asset` });
  }
  const externalArchive = archiveTag !== tag;
  const assetPort = archivePort ?? port;
  yield* attempt(() => requireGithubOtaSize(ota));
  const expectedSha256 = yield* attempt(() => sha256File(manifestFile));
  const before = yield* readOsPointer(port, tag);
  if (port.checkPilotDelivery && (before.kind !== "Named" || before.sha256 !== expectedSha256)) {
    yield* port.checkPilotDelivery(manifestFile, pilotDelivery);
  }
  if (tag === Os.stableOsChannelTag && (!expectedPointer || !/^(genesis|[a-f0-9]{64})$/.test(expectedPointer))) {
    return yield* new ReleaseRefused({ message: "Production publication requires the protected stable predecessor" });
  }
  if (!Os.osPredecessorMatches(tag, expectedPointer ?? "", before.kind === "Named" ? before.sha256 : "genesis")) {
    return yield* new ReleaseRefused({ message: "The live OS pointer differs from the reserved predecessor" });
  }
  if (before.kind === "Named" && (before.buildFingerprint === undefined || !isCompatibleOsBuildTransition(before.buildFingerprint, manifest.buildFingerprint))) {
    const liveFlavor = before.buildFingerprint === undefined ? "missing" : (osBuildVariant(before.buildFingerprint)?.flavor ?? "unknown");
    const candidateFlavor = osBuildVariant(manifest.buildFingerprint)?.flavor ?? "unknown";
    return yield* new ReleaseRefused({
      message: `refusing cross-key OS publication to ${tag}: live manifest serves ${liveFlavor} (${before.buildFingerprint ?? "missing buildFingerprint"}), candidate is ${candidateFlavor} (${manifest.buildFingerprint})`,
    });
  }
  const observe = { type: "observeOsPointer" as const, observedTimestamp: before.kind === "Named" ? before.timestamp : 0 };
  if (run.can(observe)) yield* attempt(() => run.take(observe));

  const pendingReadBack = run.state.channel.stage === "OsPublished" && !run.state.channel.pointerRead;
  const resuming = pendingReadBack || run.state.channel.stage === "OsVerified";
  if (resuming) {
    if (run.state.channel.candidateTimestamp !== manifest.buildTimestamp) {
      return yield* new ReleaseRefused({ message: "the OS publication ledger belongs to another candidate timestamp" });
    }
  } else if (externalArchive) {
    const retained = (yield* assetPort.assets).get(assetName) === manifest.sha256;
    if (!retained) {
      return yield* new ReleaseRefused({ message: `versioned release ${archiveTag} does not hold the verified OS archive ${assetName}` });
    }
    const upload = { type: "uploadOs" as const, manifest: modelManifest, existing: true };
    if (!run.can(upload)) return yield* new ReleaseRefused({ message: `the OS spec refuses uploading ${assetName}: ${JSON.stringify(run.state.channel)}` });
    yield* attempt(() => run.take(upload));
  } else {
    const existing = (yield* port.assets).has(assetName);
    const upload = { type: "uploadOs" as const, manifest: modelManifest, existing };
    if (!run.can(upload)) return yield* new ReleaseRefused({ message: `the OS spec refuses uploading ${assetName}: ${JSON.stringify(run.state.channel)}` });
    if (!existing) yield* port.upload(ota, assetName, false);
    yield* attempt(() => run.take(upload));
  }

  const served = yield* port.read(manifest.url, maxOsBytes);
  const exact = served.size === manifest.sizeBytes && served.sha256 === manifest.sha256 && (served.redirects ?? 0) <= maxOsRedirects;
  if (!resuming) yield* attempt(() => run.take({ type: "verifyOsDownload", exact }));
  if (!exact) return yield* new ReleaseRefused({ message: "the anonymous OS download did not match size, digest and redirect cap; the manifest is not moved" });

  if (!pendingReadBack) {
    const assets = yield* assetPort.assets;
    const present = externalArchive ? assets.get(assetName) === manifest.sha256 : assets.has(assetName);
    const current = yield* readOsPointer(port, tag);
    const unchanged = current.kind === "Absent" ? before.kind === "Absent"
      : before.kind === "Named" && current.timestamp === before.timestamp && current.sha256 === before.sha256;
    const move = { type: "moveOsPointer" as const, present, unchanged };
    if (!run.can(move)) return yield* new ReleaseRefused({ message: `the OS manifest is not moved: ${JSON.stringify(move)} at ${JSON.stringify(run.state.channel)}` });
    yield* port.upload(manifestFile, osChannelManifest, current.kind === "Named");
    yield* attempt(() => run.take(move));
  }

  const after = yield* waitForPublishedOsPointer(port, tag, before, manifest.buildTimestamp, delays);
  const exactPointer = after.kind === "Named" && after.timestamp === manifest.buildTimestamp && after.sha256 === expectedSha256;
  if (after.kind === "Named" && after.timestamp === manifest.buildTimestamp && !exactPointer) {
    return yield* new ReleaseRefused({ message: "the live OS manifest has the candidate timestamp but different bytes" });
  }
  const readBack = { type: "readBackOs" as const, namedTimestamp: after.kind === "Named" ? after.timestamp : 0 };
  if (run.can(readBack)) yield* attempt(() => run.take(readBack));
  if (!exactPointer || run.state.channel.stage !== "OsPublished" || !run.state.channel.pointerRead) {
    return yield* new ReleaseRefused({ message: `the expected OS manifest is not live: ${JSON.stringify(run.state.channel)}` });
  }
  return run.state;
});

/** Verifies the live OS channel manifest, anonymous archive download, whole-file CMS signer, metadata, redirect cap, and timestamp floor. */
export const checkOsChannelStatus = ({ port, tag = osChannelTag, minTimestamp = 0, expectedCert = Os.pinned.certificate, expectedManifestSha256 }: {
  readonly port: ChannelPort;
  readonly tag?: string;
  readonly minTimestamp?: number;
  readonly expectedCert?: string;
  readonly expectedManifestSha256?: string;
}) => Effect.gen(function* () {
  if (!osChannelTagValid(tag)) {
    return yield* new ReleaseRefused({ message: `OS channel tag must match os-*, not ${JSON.stringify(tag)}` });
  }
  const manifestRead = yield* port.read(osManifestUrl(tag), MANIFEST_BYTES);
  if (expectedManifestSha256 !== undefined && manifestRead.sha256 !== expectedManifestSha256) {
    return yield* new ReleaseRefused({ message: "the live OS manifest differs from the expected bytes" });
  }
  const manifestRedirects = manifestRead.redirects ?? 0;
  const manifest = yield* attempt(() => JSON.parse(text(manifestRead)) as Partial<OsManifestWire>);
  const assetName = typeof manifest.url === "string" ? manifest.url.split("/").at(-1) ?? "" : "";
  const keptAsset = OS_ASSET_NAME.test(assetName) && osKept(manifest.url ?? "", assetName, tag);
  return yield* Effect.acquireUseRelease(attempt(() => mkdtempSync(join(tmpdir(), "alpha-os-status-"))), (scratch) => Effect.gen(function* () {
    const archiveFile = join(scratch, "ota.zip");
    const served = port.download !== undefined
      ? yield* port.download(manifest.url ?? "", maxOsBytes, archiveFile)
      : yield* port.read(manifest.url ?? "", maxOsBytes);
    if (port.download === undefined) {
      if (served.bytes.length !== served.size) {
        return yield* new ReleaseRefused({ message: "OS channel port returned no archive bytes to verify whole-file signature" });
      }
      yield* attempt(() => writeFileSync(archiveFile, served.bytes));
    }
    const archiveRedirects = served.redirects ?? 0;
    const exact = served.size === manifest.sizeBytes && served.sha256 === manifest.sha256;
    const inspected = yield* attempt(() => inspectOsOtaArchive(archiveFile, expectedCert));
    const verifiedArchive = exact
      && inspected.enrolled
      && inspected.abType
      && inspected.preDevice === Os.pinned.device
      && inspected.postBuild === manifest.buildFingerprint
      && inspected.postTimestamp === manifest.buildTimestamp;
    const worstRedirects = Math.max(manifestRedirects, archiveRedirects);
    const facts = osManifestFacts(manifest, worstRedirects, verifiedArchive, inspected.wipes, inspected.downgrades);
    const healthy = keptAsset && verifiedArchive && osChannelHealthy(facts, minTimestamp);
    if (!healthy) {
      return yield* new ReleaseRefused({
        message: `the OS channel is not healthy: ${JSON.stringify({ keptAsset, exact, verifiedArchive, minTimestamp, manifestRedirects, archiveRedirects, facts })}`,
      });
    }
    return {
      product: manifest.product,
      device: manifest.device,
      buildFingerprint: manifest.buildFingerprint,
      buildTimestamp: manifest.buildTimestamp,
      assetName,
      sizeBytes: manifest.sizeBytes,
      sha256: manifest.sha256,
      signer: inspected.signer,
      manifestRedirects,
      archiveRedirects,
      healthy: true,
    };
  }), (scratch) => Effect.sync(() => { rmSync(scratch, { recursive: true, force: true }); }));
});

const commands = {
  channel: (_argv: readonly string[], _port: ChannelPort) => Effect.succeed({ repository: channelRepository, repositoryId: channelRepositoryId, tag: channelTag, manifestUrl: manifestUrl() }),
  blockers: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["apk-manifest", "platform-certificate"]));
    const [file = ""] = yield* attempt(() => found.need("apk-manifest"));
    const { rows, blockers } = yield* recordedBlockers(file, found.values["platform-certificate"], true);
    if (!distributable(blockers)) return yield* new ReleaseRefused({ message: `not distributable: ${JSON.stringify(blockers)}` });
    return { distributable: true, rows, blockers };
  }),
  admit: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["apk", "version"]));
    const [file = "", version = ""] = yield* attempt(() => found.need("apk", "version"));
    return yield* admit(file, yield* attempt(() => whole(version, "version")));
  }),
  manifest: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["apk", "version", "notes", "out"]));
    const [file = "", version = "", out = ""] = yield* attempt(() => found.need("apk", "version", "out"));
    const number = yield* attempt(() => whole(version, "version"));
    const notes = found.values.notes;
    const shown = (name: string) => manifestNamed([...name].length, controlled(name), [...(notes ?? "")].length);
    if (!shown("1")) return yield* new UsageError({ message: `phones show notes of at most 500 characters, not ${[...(notes ?? "")].length}` });
    const read = yield* admit(file, number);
    if (!shown(read.versionName)) return yield* new ReleaseRefused({ message: `phones show a version name of 1 to 64 characters with no control character, not ${JSON.stringify(read.versionName)}` });
    const manifest = {
      schema: "alpha-update/v1", versionCode: number, versionName: read.versionName, ...(notes === undefined ? {} : { notes }),
      variant: "launcher", signerSha256: reviewedSigner(), apkUrl: apkUrl(number), sha256: read.sha256, sizeBytes: read.apk.bytes,
    };
    yield* attempt(() => writeFileSync(out, `${JSON.stringify(manifest, null, 2)}\n`, { flag: "wx" }));
    return manifest;
  }),
  upstream: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const [out = ""] = yield* attempt(() => flags(argv, ["out"]).need("out"));
    const lock = yield* attempt(() => elizaLock());
    const { served } = yield* Effect.tryPromise({ try: () => singleHttpsHop(lock, MANIFEST_BYTES), catch: (cause) => cause instanceof ReleaseRefused ? cause : refused(cause) });
    if (!served) return yield* new ReleaseRefused({ message: "GitHub redirected the source comparison" });
    const answer = yield* attempt(() => JSON.parse(text(served)) as { readonly status?: string; readonly merge_base_commit?: { readonly sha?: string } });
    const record: UpstreamRecord = { ...lock, status: answer.status ?? "", mergeBase: answer.merge_base_commit?.sha ?? "" };
    yield* attempt(() => writeFileSync(out, `${JSON.stringify(record, null, 2)}\n`, { flag: "wx" }));
    if (upstreamBlocks(compared(record, lock))) return yield* new ReleaseRefused({ message: `${lock.branch} does not reach the eliza pin ${lock.commit}; the compare is ${out}` });
    return record;
  }),
  candidate: (argv: readonly string[], port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["run", "number", "attempt", "apk-manifest", "upstream", "platform-certificate"]));
    const [file = "", number = "", tried = "", recorded = "", upstream = ""] = yield* attempt(() => found.need("run", "number", "attempt", "apk-manifest", "upstream"));
    const reached = compared(yield* attempt(() => JSON.parse(readFileSync(upstream, "utf8")) as Partial<UpstreamRecord>), yield* attempt(() => elizaLock()));
    const event = { type: "build" as const, number: yield* attempt(() => whole(number, "number")), attempt: yield* attempt(() => whole(tried, "attempt")),
      blockers: { ...(yield* recordedBlockers(recorded, found.values["platform-certificate"], false)).blockers, upstream: upstreamBlocks(reached) } };
    const run = yield* attempt(() => launcherLedger(file));
    const lastRecorded = (yield* attempt(() => signerRecord(port.recordFile))).lastRelease?.versionCode ?? 0;
    for (const version of [lastRecorded, retainedFloor(retainedVersions([...(yield* port.assets).keys()]))])
      if (run.can({ type: "retainElsewhere", version })) yield* attempt(() => run.take({ type: "retainElsewhere", version }));
    if (!distributable(event.blockers)) {
      const refusal = { type: "refuseBuild" as const, number: event.number, blockers: event.blockers };
      if (run.can(refusal)) yield* attempt(() => run.take(refusal));
      return yield* new ReleaseRefused({ message: `${event.number} is no candidate, and its number is spent: ${JSON.stringify(event.blockers)}` });
    }
    return yield* attempt(() => run.take(event));
  }),
  rerun: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const [file = ""] = yield* attempt(() => flags(argv, ["run"]).need("run"));
    return yield* attempt(() => launcherLedger(file).take({ type: "rerun" }));
  }),
  abandon: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const [file = ""] = yield* attempt(() => flags(argv, ["run"]).need("run"));
    return yield* attempt(() => launcherLedger(file).take({ type: "abandon" }));
  }),
  mirror: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const [file = "", apk = "", to = ""] = yield* attempt(() => flags(argv, ["run", "apk", "to"]).need("run", "apk", "to"));
    const run = yield* attempt(() => launcherLedger(file));
    return yield* attempt(() => {
      const target = join(to, `alpha-phone-${run.state.number}-unsigned.apk`);
      const existing = existsSync(target);
      const event = { type: "mirror" as const, existing, sameBytes: existing && sha256File(target) === sha256File(apk) };
      if (!run.can(event)) throw new ReleaseRefused({ message: `${target} already holds other bytes, or no candidate waits to be mirrored` });
      if (!existing) {
        mkdirSync(to, { recursive: true });
        copyFileSync(apk, target, constants.COPYFILE_EXCL);
        if (sha256File(target) !== sha256File(apk)) throw new ReleaseRefused({ message: `${target} did not read back as ${apk}` });
      }
      return { mirrored: target, sha256: sha256File(target), state: run.take(event) };
    });
  }),
  plan: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const [file = "", apk = "", out = ""] = yield* attempt(() => flags(argv, ["run", "apk", "out"]).need("run", "apk", "out"));
    const run = yield* attempt(() => launcherLedger(file));
    return yield* attempt(() => {
      const event = { type: "makePlan" as const, attempt: run.state.attempt };
      if (!run.can(event)) throw new ReleaseRefused({ message: "no mirrored candidate waits for a plan" });
      const plan: Plan = { number: run.state.number, attempt: run.state.attempt, unsignedSha256: sha256File(apk), signerSha256: reviewedSigner(), packageName: PACKAGE };
      writeFileSync(out, `${JSON.stringify(plan, null, 2)}\n`, { flag: "wx" });
      return { plan, planSha256: sha256File(out), state: run.take(event) };
    });
  }),
  review: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const [file = "", planFile = "", approved = ""] = yield* attempt(() => flags(argv, ["run", "plan", "plan-sha256"]).need("run", "plan", "plan-sha256"));
    const run = yield* attempt(() => launcherLedger(file));
    return yield* attempt(() => {
      const plan = JSON.parse(readFileSync(planFile, "utf8")) as Plan;
      if (sha256File(planFile) !== approved || plan.attempt !== run.state.plan || plan.number !== run.state.number)
        throw new ReleaseRefused({ message: `${planFile} is not the plan reviewed as ${approved} for run ${run.state.number} attempt ${run.state.plan}` });
      return run.take({ type: "review" });
    });
  }),
  sign: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["run", "plan", "apk", "out", "keystore", "key-label", "apksigner"]));
    const [file = "", planFile = "", apk = "", out = "", keystore = "", label = ""] = yield* attempt(() => found.need("run", "plan", "apk", "out", "keystore", "key-label"));
    const run = yield* attempt(() => launcherLedger(file));
    const plan = yield* attempt(() => JSON.parse(readFileSync(planFile, "utf8")) as Plan);
    const guarded = yield* attempt(() => guardedKeystore(keystore));
    const rotation = yield* attempt(() => Object.hasOwn(signerRecord(), "apkSigningRotation"));
    if (!run.can({ type: "sign", guarded, signers: 1, rotation }))
      return yield* new ReleaseRefused({ message: guarded ? "signing needs the reviewed plan of this attempt" : `signing needs the protected keystore and ${KEYSTORE_PASSWORD}` });
    if (plan.attempt !== run.state.attempt || plan.unsignedSha256 !== (yield* attempt(() => sha256File(apk))) || plan.signerSha256 !== reviewedSigner())
      return yield* new ReleaseRefused({ message: `${apk} is not the APK ${planFile} plans to sign` });
    const partial = `${out}.partial`;
    const signed = spawnSync(found.values.apksigner ?? "apksigner", [
      "sign", "--ks", keystore, "--ks-type", "PKCS12", "--ks-key-alias", label, "--ks-pass", `env:${KEYSTORE_PASSWORD}`, "--key-pass", `env:${KEYSTORE_PASSWORD}`,
      "--v4-signing-enabled", "false", "--out", partial, apk,
    ], { encoding: "utf8" });
    if (signed.status !== 0) return yield* new ReleaseRefused({ message: `apksigner could not sign ${apk}: ${(signed.stderr || signed.stdout).trim().split("\n").at(-1) ?? ""}` });
    const { readApkSignerDigest } = yield* elizaOs();
    const signer = yield* Effect.option(readApkSignerDigest(partial));
    const signers = signer._tag === "Some" ? 1 : 0;
    if (signer._tag === "Some" && signer.value !== plan.signerSha256) {
      yield* attempt(() => rmSync(partial, { force: true }));
      return yield* new ReleaseRefused({ message: `${apk} was signed by ${signer.value}, not Alpha's one key ${plan.signerSha256}` });
    }
    const state = yield* attempt(() => run.take({ type: "sign", guarded, signers, rotation }));
    yield* attempt(() => state.stage === "Signed" ? renameSync(partial, out) : rmSync(partial, { force: true }));
    return { signed: state.stage === "Signed" ? out : undefined, state };
  }),
  deliver: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const [file = "", apk = "", recorded = "", to = ""] = yield* attempt(() => flags(argv, ["run", "apk", "apk-manifest", "to"]).need("run", "apk", "apk-manifest", "to"));
    const run = yield* attempt(() => launcherLedger(file));
    if (!run.can({ type: "deliver", now: hours() })) return yield* new ReleaseRefused({ message: "no signed release waits to be delivered" });
    const verified = (yield* recordedBlockers(recorded, undefined, true)).blockers;
    if (!distributable(verified)) return yield* new ReleaseRefused({ message: `the signed build is not recorded distributable: ${JSON.stringify(verified)}` });
    const read = yield* admit(apk, run.state.number);
    return yield* attempt(() => {
      mkdirSync(to, { recursive: true });
      const target = join(to, `alpha-phone-${run.state.number}.apk`);
      copyFileSync(apk, target, constants.COPYFILE_EXCL);
      const state = run.take({ type: "deliver", now: hours() });
      const receipt = { number: state.number, attempt: state.attempt, sha256: read.sha256, sizeBytes: read.apk.bytes, deliveredAt: state.deliveredAt, expiresAt: state.deliveredAt + Channel.receiptHours };
      writeFileSync(join(to, "receipt.json"), `${JSON.stringify(receipt, null, 2)}\n`, { flag: "wx" });
      return { delivered: target, receipt, state };
    });
  }),
  publish: (argv: readonly string[], port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["run", "apk", "manifest"], ["execute", "reconcile"]));
    const [file = "", apk = "", manifestFile = ""] = yield* attempt(() => found.need("run", "apk", "manifest"));
    const run = yield* attempt(() => launcherLedger(file));
    const number = run.state.number;
    const read = yield* admit(apk, number);
    const { offer: manifest, signer } = yield* attempt(() => parseLauncherOffer(readFileSync(manifestFile, "utf8")));
    if (!signer || manifest.apkUrl !== apkUrl(number) || manifest.sha256 !== read.sha256 || manifest.sizeBytes !== read.apk.bytes || manifest.versionCode !== number)
      return yield* new ReleaseRefused({ message: "the manifest does not name exactly this APK" });
    const plan = { upload: `alpha-phone-${number}.apk`, verify: apkUrl(number), then: manifestUrl() };
    const publication = { run, port, apk, manifestFile, read: { sha256: read.sha256, apk: read.apk } };
    if (found.on.has("reconcile")) {
      if (found.on.has("execute")) return yield* new ReleaseRefused({ message: "choose --reconcile or --execute" });
      return { plan, reconciled: true, state: yield* reconcilePublication(publication) };
    }
    if (!found.on.has("execute")) return { plan, executed: false };
    return { plan, executed: true, state: yield* publishRelease(publication) };
  }),
  record: (argv: readonly string[], port: ChannelPort) => Effect.gen(function* () {
    const [file = "", manifestFile = ""] = yield* attempt(() => flags(argv, ["run", "manifest"]).need("run", "manifest"));
    const run = yield* attempt(() => launcherLedger(file));
    const { number, stage } = run.state;
    const bytes = yield* attempt(() => readFileSync(manifestFile));
    const offered = yield* attempt(() => parseLauncherOffer(bytes.toString("utf8")));
    const { offer: manifest } = offered;
    const versionName = "versionName" in manifest ? manifest.versionName : null;
    if ((stage !== "Recorded" && !run.can({ type: "record" })) || !replayedPublication(run) || manifest.versionCode !== number ||
        manifest.apkUrl !== apkUrl(number) || !offered.signer || (versionName !== null && typeof versionName !== "string")) {
      return yield* new ReleaseRefused({ message: "the protected ledger and archived manifest do not authorize this release for recording" });
    }
    const served = yield* readPublishedApk(port, number, manifest.sizeBytes);
    const exact = exactOfferBytes(manifest, served);
    if (!exact) return yield* new ReleaseRefused({ message: "the anonymously served APK does not match the publication being recorded" });
    const channel = yield* waitForLauncherChannel(port, { number, manifestDigest: sha256(bytes), apkDigest: manifest.sha256 });
    if (channel.kind !== "exact") return yield* new ReleaseRefused({ message: `cannot record launcher ${number}: ${channel.reason}` });
    return yield* attempt(() => {
      const signer = signerRecord(port.recordFile);
      healthyLauncher({ ...offered, exact }, signer.lastRelease?.versionCode ?? 0);
      const lastRelease = signer.lastRelease?.versionCode === number && signer.lastRelease.versionName === versionName &&
        signer.lastRelease.recordedAt ? signer.lastRelease : { versionCode: number, versionName, recordedAt: new Date().toISOString().slice(0, 10) };
      if (!isDeepStrictEqual(lastRelease, signer.lastRelease)) {
        const partial = `${port.recordFile}.${randomBytes(8).toString("hex")}.partial`;
        try {
          writeFileSync(partial, `${JSON.stringify({ ...signer, lastRelease }, null, 2)}\n`, { flag: "wx" });
          renameSync(partial, port.recordFile);
        } finally {
          rmSync(partial, { force: true });
        }
      }
      const state = stage === "Recorded" ? run.state : run.take({ type: "record" });
      return { lastRelease, state };
    });
  }),
  status: (_argv: readonly string[], port: ChannelPort) => Effect.gen(function* () {
    const observed = yield* publicOffer(port);
    return yield* attempt(() => healthyLauncher(observed, signerRecord(port.recordFile).lastRelease?.versionCode ?? 0));
  }),
  pilot: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["serial", "apk", "version", "record", "stock-home"]));
    const [serial = "", file = "", version = "", out = ""] = yield* attempt(() => found.need("serial", "apk", "version", "record"));
    const read = yield* admit(file, yield* attempt(() => whole(version, "version")));
    const adb: Adb = (args) => execFileSync("adb", ["-s", serial, ...args], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"], timeout: 600_000 });
    const scratch = yield* attempt(() => join(dirname(resolve(out)), `.installed-${randomBytes(8).toString("hex")}.apk`));
    const path = /^package:(\/\S+\.apk)$/m.exec(yield* attempt(() => adb(["shell", "pm", "path", PACKAGE])))?.[1];
    if (path === undefined) return yield* new ReleaseRefused({ message: "Alpha is not installed on this phone" });
    const { apkUpdateAdmission, readApkSignerDigest } = yield* elizaOs();
    const installedSigner = yield* Effect.ensuring(
      Effect.flatMap(attempt(() => adb(["pull", path, scratch])), () => readApkSignerDigest(scratch)),
      Effect.sync(() => rmSync(scratch, { force: true })),
    );
    const installed = yield* attempt(() => packageFacts(adb(["shell", "dumpsys", "package", PACKAGE])));
    const problems = apkUpdateAdmission({ installedVersionCode: installed.versionCode, installedSigner, newVersionCode: read.apk.version, newSigner: read.signer });
    if (problems.length > 0) return yield* new ReleaseRefused({ message: `the pilot update is refused: ${problems.join(", ")}` });
    const update = yield* attempt(() => pilotUpdate({ adb, serial, apk: { file, sha256: read.sha256, versionCode: read.apk.version }, stockHome: found.values["stock-home"] }));
    yield* attempt(() => writeFileSync(out, `${JSON.stringify(update, null, 2)}\n`, { flag: "wx" }));
    if (!Pilot.runPassed(update.state)) return yield* new ReleaseRefused({ message: `the pilot update did not pass; its record is ${out}` });
    return update;
  }),
  readback: (argv: readonly string[], port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["serial", "record", "before"], ["unattended"]));
    const [serial = "", out = ""] = yield* attempt(() => found.need("serial", "record"));
    const adb: Adb = (args) => execFileSync("adb", ["-s", serial, ...args], { encoding: "utf8", stdio: ["ignore", "pipe", "pipe"], timeout: 120_000, maxBuffer: 16 * 1024 * 1024 });
    const { offer, signer, kept, exact } = yield* publicOffer(port);
    if (!signer || !kept || !exact) return yield* new ReleaseRefused({ message: `the channel's offer is not an APK of Alpha's one key served exactly as described: ${JSON.stringify(offer)}` });
    const before = found.values.before === undefined ? undefined : yield* attempt(() => (JSON.parse(readFileSync(found.values.before ?? "", "utf8")) as { readonly observed: Observed }).observed);
    const unattended = found.on.has("unattended");
    if (unattended && found.values.before !== undefined && !before) return yield* new UsageError({ message: "the unattended baseline must contain an observed phone" });
    const read = yield* attempt(() => readBack({ adb, offer, before, unattended }));
    yield* attempt(() => writeFileSync(out, `${JSON.stringify(read, null, 2)}\n`, { flag: "wx" }));
    if ((read.readback !== undefined || read.unattended) && !read.passed) return yield* new ReleaseRefused({ message: read.unattended
      ? `the unattended readback was ${read.unattended.method}; its record is ${out}`
      : `the phone did not update itself to ${offer.versionCode}; its record is ${out}` });
    return read;
  }),
  custody: (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["out", "scratch"]));
    const [out = ""] = yield* attempt(() => found.need("out"));
    const secrets = Object.fromEntries(CUSTODY_SECRETS.map((name) => [name, process.env[name] ?? ""]));
    for (const name of CUSTODY_SECRETS) delete process.env[name];
    const proof = yield* attempt(() => custodyProof({ secrets, enrolled: enrolledKeys(), scratch: found.values.scratch ?? "/dev/shm" }));
    yield* attempt(() => writeFileSync(out, `${JSON.stringify(proof, null, 2)}\n`, { flag: "wx" }));
    if (!custodyProven(proof.custody)) return yield* new ReleaseRefused({ message: `the protected keys are not the enrolled ones; the proof is ${out}` });
    return proof;
  }),
  "pixel-sign": (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["request", "scratch"], ["signal-ready"]));
    const [file = ""] = yield* attempt(() => found.need("request"));
    for (const name of CUSTODY_SECRETS) delete process.env[name];
    const scratch = found.values.scratch ?? "/dev/shm";
    yield* attempt(() => requirePixelSigningHost(scratch));
    const request = yield* attempt(() => pixelSigningRequest(file));
    yield* admitPixelTargetFiles(request.targetFiles);
    yield* attempt(() => execFileSync(process.execPath, [join(app, "scripts/aosp.ts"), "sign-input-check", "--target-files", request.targetFiles], { stdio: ["ignore", "ignore", "pipe"] }));
    if (found.on.has("signal-ready")) yield* attempt(() => writeFileSync("/srv/alpha-release/keys-ready", "ready\n", { flag: "wx", mode: 0o600 }));
    return yield* attempt(() => signPixelRelease(request, scratch));
  }),
  "pixel-sign-retained": (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["work", "selection"], ["signal-ready"]));
    const [work = "", selection = ""] = yield* attempt(() => found.need("work", "selection"));
    const factory = join("/srv/factory", pixelChannel.recovery.stockFactoryImage.filename);
    const scratch = "/dev/shm";
    for (const name of CUSTODY_SECRETS) delete process.env[name];
    yield* attempt(() => requirePixelSigningHost(scratch));
    const digest = Schema.String.check(Schema.isPattern(/^[a-f0-9]{64}$/));
    const artifact = Schema.Struct({ sha256: digest });
    const archived = Schema.Struct({ targetFiles: artifact, record: artifact, ota: artifact });
    const release = (row: typeof archived.Type) => {
      const stem = join(work, `previous-${row.targetFiles.sha256}`);
      return { targets: { file: stem + ".zip", sha256: row.targetFiles.sha256 }, record: { file: stem + ".json", sha256: row.record.sha256 },
        ota: { file: stem + "-full.zip", sha256: row.ota.sha256 } };
    };
    const source = (sha: string) => {
      const row = reviewedBridgeSources.sources.find(item => item.targetFiles.sha256 === sha);
      if (!row) return refuse("the retained source is absent from reviewed releases");
      return release(row);
    };
    const reviewed = yield* attempt(() => {
      if (selection === "field") {
        const policy = Schema.decodeUnknownSync(Schema.Tuple([Schema.Struct({ ...archived.fields, sources: Schema.Array(digest), unsignedTarget: artifact })]))(reviewedBridgeSources.fieldTargets);
        const [target] = policy;
        if (!target.sources.length || new Set(target.sources).size !== target.sources.length) return refuse("the field target requires distinct approved source releases");
        return target.sources.map(sha => ({ source: source(sha), target: release(target), unsignedTarget: target.unsignedTarget.sha256 }));
      }
      if (selection !== "original-v1508-v1532") return refuse("unknown retained source selection");
      const pair = reviewedBridgeSources.retainedPair;
      return [{ source: source(pair.source), target: source(pair.target), unsignedTarget: pair.unsignedTarget.sha256 }];
    });
    for (const pair of reviewed) for (const entry of [pair.source, pair.target]) yield* admitPixelTargetFiles(entry.targets.file);
    const tools = yield* attempt(() => {
      const archive = "/srv/releasetools/otatools.zip";
      const expected = readFileSync("/srv/releasetools/otatools.sha256", "utf8").trim();
      if (!HEX.test(expected) || sha256File(archive) !== expected) return refuse("the OTA tools differ from the protected signer image pin");
      const unpacked = unpackTools(archive, join(work, "tools"));
      return prepareRetainedPackager(unpacked, expected, reviewed.map((pair) => pair.target.targets.file));
    });
    if (found.on.has("signal-ready")) yield* attempt(() => writeFileSync("/srv/alpha-release/keys-ready", "ready\n", { flag: "wx", mode: 0o600 }));
    return yield* Effect.tryPromise({ try: () => withOsUpdateKey(
      pixelSigningSecrets(0, undefined, CUSTODY_SECRETS.slice(0, 3)), scratch, async ({ directory, certificateSha256 }) => {
        const { packageRetainedIncremental } = await loadElizaOs();
        const packages = [];
        for (const { source, target, unsignedTarget } of reviewed) {
          const packaged = await Effect.runPromise(packageRetainedIncremental({
            source, target, unsignedTarget: { file: join(work, `previous-${unsignedTarget}-unsigned.zip`), sha256: unsignedTarget },
            channel: join(app, "aosp/pixel10a-ota-channel.json"), factory, keysDir: directory, releasetools: tools,
            out: join(work, `incremental-${source.targets.sha256}-${target.targets.sha256}`),
          }).pipe(Effect.provide(NodeServices.layer)));
          if (wholeFileSigner(packaged.ota, work) !== certificateSha256) return refuse("the retained OTA lacks the enrolled whole-file signature");
          packages.push(packaged);
        }
        return packages;
      }), catch: refused });
  }),
  "pixel-resolve": (argv: readonly string[], _port: ChannelPort) => resolvePixelCandidate(argv),
  "os-plan": (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["plan", "plan-sha256"]));
    const [file = "", reviewed = ""] = yield* attempt(() => found.need("plan", "plan-sha256"));
    const { plan, facts } = yield* attempt(() => osPlanOf(readFileSync(file), reviewed, toolsPin()));
    if (!osPlanAdmitted({ ...facts, inputs: true })) return yield* new ReleaseRefused({ message: `the OS signing plan is not admitted: ${JSON.stringify(facts)}` });
    return { admitted: true, targetFiles: plan.targetFiles, otaTools: plan.otaTools, outputObject: plan.outputObject };
  }),
  "os-sign": (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["plan", "plan-sha256", "target-files", "ota-tools", "work", "scratch"]));
    const [file = "", reviewed = "", target = "", tools = "", work = ""] = yield* attempt(() => found.need("plan", "plan-sha256", "target-files", "ota-tools", "work"));
    const secrets = Object.fromEntries(CUSTODY_SECRETS.slice(0, 3).map((name) => [name, process.env[name] ?? ""]));
    for (const name of CUSTODY_SECRETS.slice(0, 3)) delete process.env[name];
    return yield* Effect.tryPromise({ try: () => signOsUpdate({ plan: readFileSync(file), reviewed, target, tools, work, secrets, scratch: found.values.scratch ?? "/dev/shm" }), catch: refused });
  }),
  "os-manifest": (argv: readonly string[], _port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["ota", "asset", "out", "receipt", "tag", "archive-tag"]));
    const [ota = "", asset = "", out = ""] = yield* attempt(() => found.need("ota", "asset", "out"));
    if (!OS_ASSET_NAME.test(asset)) return yield* new UsageError({ message: `--asset must be a safe .zip filename, not ${JSON.stringify(asset)}` });
    const tag = found.values.tag ?? osChannelTag;
    if (!osChannelTagValid(tag)) return yield* new UsageError({ message: `--tag must name an os-* release channel, not ${JSON.stringify(tag)}` });
    const archiveTag = found.values["archive-tag"] ?? tag;
    if (archiveTag !== tag && (tag !== Os.stableOsChannelTag || !versionedOsArchiveTagValid(archiveTag))) {
      return yield* new UsageError({ message: `--archive-tag must name a versioned Pixel release on ${Os.stableOsChannelTag}, not ${JSON.stringify(archiveTag)}` });
    }
    const inspected = yield* attempt(() => inspectOsOtaArchive(ota));
    if (!inspected.enrolled || !inspected.abType || inspected.preDevice !== Os.pinned.device) {
      return yield* new ReleaseRefused({ message: `OS archive ${ota} is not an enrolled A/B update for ${Os.pinned.device}` });
    }
    const receiptFile = found.values.receipt;
    if (receiptFile !== undefined) {
      const receipt = yield* attempt(() => JSON.parse(readFileSync(receiptFile, "utf8")) as {
        readonly sha256?: string; readonly bytes?: number; readonly targetFingerprint?: string; readonly otaCertificateSha256?: string;
      });
      if (receipt.sha256 !== inspected.sha256 || receipt.bytes !== inspected.sizeBytes
          || receipt.targetFingerprint !== inspected.postBuild || receipt.otaCertificateSha256 !== Os.pinned.certificate) {
        return yield* new ReleaseRefused({ message: `${ota} disagrees with signing receipt ${receiptFile}` });
      }
    }
    const manifest: OsManifestWire = {
      schema: 1,
      product: Os.pinned.product,
      device: Os.pinned.device,
      url: osArchiveUrl(asset, osChannelRepository, archiveTag),
      sha256: inspected.sha256,
      sizeBytes: inspected.sizeBytes,
      buildFingerprint: inspected.postBuild,
      buildTimestamp: inspected.postTimestamp,
    };
    const facts = osManifestFacts(manifest, 0, inspected.enrolled, inspected.wipes, inspected.downgrades);
    if (!osManifestValid(facts)) {
      return yield* new ReleaseRefused({ message: `OS manifest refused by spec: ${JSON.stringify(facts)}` });
    }
    yield* attempt(() => writeFileSync(out, `${JSON.stringify(manifest, null, 2)}\n`, { flag: "wx" }));
    return manifest;
  }),
  "os-publish": (argv: readonly string[], port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["run", "ota", "manifest", "tag", "enrollment", "expected-pointer", "pilot-signing", "pilot-object", "pilot-generation"], ["execute"]));
    const [file = "", ota = "", manifestFile = ""] = yield* attempt(() => found.need("run", "ota", "manifest"));
    const tag = found.values.tag ?? osChannelTag;
    if (!osChannelTagValid(tag)) return yield* new UsageError({ message: `--tag must name an os-* release channel, not ${JSON.stringify(tag)}` });
    const manifest = yield* attempt(() => JSON.parse(readFileSync(manifestFile, "utf8")) as OsManifestWire);
    const assetName = manifest.url.split("/").at(-1) ?? "";
    const archiveTag = OS_ASSET_NAME.test(assetName) ? osArchiveTagOf(manifest.url, assetName, tag) : undefined;
    if (archiveTag === undefined) {
      return yield* new ReleaseRefused({ message: `OS manifest URL ${manifest.url} does not name a kept ${tag} asset` });
    }
    const enrollmentFile = found.values.enrollment;
    if (enrollmentFile !== undefined) {
      const enrollment = yield* attempt(() => JSON.parse(readFileSync(enrollmentFile, "utf8")) as OsPilotEnrollmentRecord);
      yield* attempt(() => assertOsChannelEnrollmentCompatible(tag, manifest.buildFingerprint, enrollment));
    }
    const flavor = osBuildVariant(manifest.buildFingerprint)?.flavor ?? "unknown";
    if (!Os.osChannelAcceptsFlavor(tag, flavor)) {
      return yield* new ReleaseRefused({ message: `OS signing flavor ${flavor} is ineligible for ${tag}` });
    }
    const inspected = yield* attempt(() => inspectOsOtaArchive(ota));
    if (!inspected.enrolled || !inspected.abType || inspected.preDevice !== Os.pinned.device
        || manifest.sha256 !== inspected.sha256 || manifest.sizeBytes !== inspected.sizeBytes
        || manifest.buildFingerprint !== inspected.postBuild || manifest.buildTimestamp !== inspected.postTimestamp) {
      return yield* new ReleaseRefused({ message: "the OS manifest does not match the verified enrolled OS archive" });
    }
    const modelManifest = osManifestFacts(manifest, 0, inspected.enrolled, inspected.wipes, inspected.downgrades);
    if (!osManifestValid(modelManifest)) {
      return yield* new ReleaseRefused({ message: `OS manifest refused by spec: ${JSON.stringify(modelManifest)}` });
    }
    const plan = { ...(archiveTag === tag ? { upload: assetName } : { archiveTag }), verify: manifest.url, then: osManifestUrl(tag) };
    if (!found.on.has("execute")) return { plan, executed: false };
    if (tag === Os.stableOsChannelTag) {
      const previous = found.values["expected-pointer"];
      if (!previous) return yield* new ReleaseRefused({ message: "Production publication requires the protected stable predecessor" });
      yield* attempt(() => execFileSync(process.execPath, [resolve(app, "../../packages/cli/src/main.ts"), "pixel-bundle",
        "--check-stable-claim", previous, "--manifest", resolve(manifestFile), "--json"], { stdio: ["ignore", "ignore", "inherit"] }));
    }
    const osPort = port === githubChannel ? (tag === osChannelTag ? githubOsChannel : createGithubOsChannel(tag)) : port;
    const archivePort = port === githubChannel && archiveTag !== tag ? createGithubOsChannel(archiveTag) : undefined;
    const run = yield* attempt(() => osRunOf(file));
    return { plan, executed: true, state: yield* publishOsRelease({ run, port: osPort, archivePort, ota, manifestFile, assetName, manifest, modelManifest, tag, expectedPointer: found.values["expected-pointer"],
      pilotDelivery: { attempt: found.values["pilot-signing"], object: found.values["pilot-object"], generation: found.values["pilot-generation"] } }) };
  }),
  "os-status": (argv: readonly string[], port: ChannelPort) => Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["run", "min-timestamp", "manifest", "tag"]));
    const tag = found.values.tag ?? osChannelTag;
    if (!osChannelTagValid(tag)) return yield* new UsageError({ message: `--tag must name an os-* release channel, not ${JSON.stringify(tag)}` });
    let minTimestamp = 0;
    if (found.values.run !== undefined) {
      const runState = yield* attempt(() => osRunOf(found.values.run ?? "").state);
      minTimestamp = Math.max(minTimestamp, runState.channel.pointerTimestamp);
    }
    if (found.values["min-timestamp"] !== undefined) {
      minTimestamp = Math.max(minTimestamp, yield* attempt(() => whole(found.values["min-timestamp"] ?? "", "min-timestamp")));
    }
    const osPort = port === githubChannel ? (tag === osChannelTag ? githubOsChannel : createGithubOsChannel(tag)) : port;
    const manifestFile = found.values.manifest;
    const expectedManifest = manifestFile === undefined ? {} : { expectedManifestSha256: yield* attempt(() => sha256File(manifestFile)) };
    return yield* checkOsChannelStatus({ port: osPort, tag, minTimestamp, ...expectedManifest });
  }),
} as const;

/** The phone's adb shell, for one serial: a command's output, or a thrown failure. */
export type Adb = (args: readonly string[]) => string;

const HOME_ROLE = "android.app.role.HOME";
const component = /^[A-Za-z][\w.]*\/[\w.$]+$/;
const WALK = 'find . -type f ! -path "./cache/*" ! -path "./code_cache/*" -exec sha256sum {} + ; echo "READBACK_EXIT=$?"';
const AGENT_RUNNING = /Detached agent health check passed|adopting it \(no relaunch\)|Agent health restored|Detached agent health restored/;
const AGENT_REFUSED = /Private IPC recovery refused/;

/** What dumpsys says of the installed package: its version and the identity an in-place update keeps. */
export function packageFacts(dump: string, user = "0") {
  const [global = "", ...users] = dump.split(/^[ \t]*User (\d+):[^\r\n]*/m);
  const stamp = /^[ \t]*firstInstallTime=(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}(?:\.\d+)?)[ \t]*\r?$/m;
  const profile = users.find((section, index) => index % 2 === 1 && users[index - 1] === user && /^[ \t]*firstInstallTime=/m.test(section));
  const fallback = users.some((section) => /^[ \t]*firstInstallTime=/m.test(section)) ? "" : global;
  const firstInstall = stamp.exec(profile ?? fallback)?.[1] ?? "";
  const appId = /^[ \t]*(?:appId|userId)=([1-9]\d{0,4})(?=\s|$)/m.exec(global)?.[1];
  const uid = appId && /^(0|[1-9]\d{0,4})$/.test(user) ? String(Number(user) * 100_000 + Number(appId)) : "";
  return { versionCode: Number(/^[ \t]*versionCode=(\d+)\b/m.exec(dump)?.[1] ?? Number.NaN), identity: { uid, firstInstall } };
}

const hasInstallIdentity = ({ uid, firstInstall }: Observed["identity"]) => uid !== "" && firstInstall !== "";

const quiet = (adb: Adb, args: readonly string[]) => { try { return adb(args); } catch (failure) { return failure instanceof Error ? failure.message : String(failure); } };

/** Who holds Home for `user`, as the pilot spec names it. */
function homeOf(adb: Adb, user: string): { readonly home: Pilot.Home; readonly holders: readonly string[]; readonly activity: string } {
  const holders = adb(["shell", "cmd", "role", "get-role-holders", "--user", user, HOME_ROLE]).trim().split(/[;\s]+/).filter(Boolean).sort();
  const activity = adb(["shell", "cmd", "package", "resolve-activity", "--user", user, "--brief", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME"]).trim().split(/\r?\n/).at(-1)?.trim() ?? "";
  const [holder] = holders;
  const single = holders.length === 1 && holder !== undefined && activity.startsWith(`${holder}/`);
  return { home: !single ? "SplitHome" : holder === PACKAGE ? "AlphaHome" : "StockHome", holders, activity };
}

/** A stock Home to hand Home to while Alpha is replaced: the one asked for, or the only one installed. */
function stockHomeOf(adb: Adb, user: string, asked: string | undefined) {
  const listed = adb(["shell", "cmd", "package", "query-activities", "--brief", "--user", user, "-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME"]);
  const candidates = [...new Set(listed.split(/\r?\n/).map((line) => line.trim()).filter((line) =>
    component.test(line) && !line.startsWith(`${PACKAGE}/`) && !/^com\.android\.settings\/.*FallbackHome$/.test(line)))];
  const stock = asked ?? (candidates.length === 1 ? candidates[0] : undefined);
  if (stock === undefined || !candidates.includes(stock)) throw new ReleaseRefused({ message: `Alpha holds Home; pass --stock-home with one of ${JSON.stringify(candidates)}` });
  return stock;
}

/** Alpha's own processes, its integrity export's aside. */
function running(adb: Adb) {
  return adb(["shell", "ps", "-A", "-o", "PID,NAME"]).split(/\r?\n/).slice(1).map((row) => row.trim().split(/\s+/)[1] ?? "")
    .filter((name) => name === PACKAGE || (name.startsWith(`${PACKAGE}:`) && name !== `${PACKAGE}:integrity`));
}

/**
 * Starts Alpha and waits on the resident agent's own log, from the start on, for its first word of running or of a
 * refusal: logcat itself waits and ends at that line, or the adb call's own time limit ends it with neither.
 */
function startedAgent(adb: Adb, user: string): Pilot.Agent {
  const since = adb(["shell", "date", "+%s"]).trim();
  adb(["shell", "am", "start", "-W", "--user", user, "-n", `${PACKAGE}/.MainActivity`]);
  const word = `${AGENT_RUNNING.source}|${AGENT_REFUSED.source}`;
  const log = quiet(adb, ["shell", "logcat", "-v", "epoch", "-T", `${since}.000`, "-s", "ElizaAgent:V", "-e", `'${word}'`, "-m", "1"]);
  if (AGENT_REFUSED.test(log)) return "RefusedStart";
  if (AGENT_RUNNING.test(log)) return "Running";
  return running(adb).includes(PACKAGE) && !/AlphaAgentService/.test(adb(["shell", "dumpsys", "activity", "services", PACKAGE])) ? "NotVerified" : "NotRunning";
}

/** Claims the phone named by `serial` for one run, until the returned release is called. */
function claimed(locks: string, serial: string) {
  mkdirSync(locks, { recursive: true, mode: 0o700 });
  const lock = join(locks, `${sha256(new TextEncoder().encode(serial))}.lock`);
  try { writeFileSync(lock, `${process.pid}\n`, { flag: "wx" }); }
  catch { throw new ReleaseRefused({ message: `another pilot run holds this phone (${lock})` }); }
  return () => rmSync(lock, { force: true });
}

interface PilotRequest {
  readonly adb: Adb;
  readonly serial: string;
  readonly apk: { readonly file: string; readonly sha256: string; readonly versionCode: number };
  readonly stockHome?: string | undefined;
  readonly locks?: string;
}

/**
 * One pilot update of the phone `adb` reaches, every step taken through the pilot spec's rules: it claims the phone,
 * hands Home to the stock launcher while Alpha holds it, reads Alpha's data, installs in place, reads it back,
 * restores Home and starts the agent only after a clean result. Its record says what each step found.
 */
export function pilotUpdate({ adb, serial, apk, stockHome, locks = PILOT_LOCKS }: PilotRequest) {
  const release = claimed(locks, serial);
  let state = Pilot.initial;
  const taken: Pilot.Event[] = [];
  const failures: string[] = [];
  const can = (event: Pilot.Event) => Pilot.enabled(state, event);
  const take = (event: Pilot.Event) => {
    if (!can(event)) throw new ReleaseRefused({ message: `the pilot spec refuses ${JSON.stringify(event)} from ${JSON.stringify(state)}` });
    state = Pilot.step(state, event);
    taken.push(event);
  };
  const failed = (failure: unknown) => failures.push(failure instanceof Error ? failure.message : String(failure));
  const { apkUpdateReceipt, integrityQuery, readbackInventory } = requireLoadedElizaOs();
  const nonce = randomBytes(32).toString("hex");
  const inventory = () => readbackInventory(
    quiet(adb, ["shell", "run-as", PACKAGE, "sh", "-c", `'${WALK}'`]),
    quiet(adb, Effect.runSync(integrityQuery(`${PACKAGE}.integrity`, nonce))),
  );
  let receipt: ReturnType<typeof ElizaOs.apkUpdateReceipt> | undefined;
  try {
    const user = adb(["shell", "am", "get-current-user"]).trim();
    const original = homeOf(adb, user);
    const observe = () => { const now = homeOf(adb, user).home; if (can({ type: "observeHome", home: now })) take({ type: "observeHome", home: now }); };
    take({ type: "claim", alphaHome: original.home === "AlphaHome" });
    const before = packageFacts(adb(["shell", "dumpsys", "package", PACKAGE]), user);
    if (!hasInstallIdentity(before.identity)) throw new ReleaseRefused({ message: "Could not read Alpha's install identity before the pilot update" });
    try {
      if (original.home === "AlphaHome") {
        const stock = stockHomeOf(adb, user, stockHome);
        try {
          adb(["shell", "cmd", "role", "add-role-holder", "--user", user, HOME_ROLE, stock.split("/")[0] ?? ""]);
          adb(["shell", "cmd", "package", "set-home-activity", "--user", user, stock]);
        } finally { take({ type: "handOff", confirmed: homeOf(adb, user).home === "StockHome" }); }
      }
      observe();
      adb(["shell", "am", "force-stop", PACKAGE]);
      if (running(adb).length > 0) throw new ReleaseRefused({ message: "Alpha kept running before its data was read" });
      const dataBefore = inventory();
      const evidence: Pilot.Evidence = dataBefore.tag === "InventoryRead" ? "Inventory" : dataBefore.tag === "InventoryUnavailable" ? "PackageOnly" : "NoEvidence";
      if (!can({ type: "readBefore", evidence })) throw new ReleaseRefused({ message: `the data could not be read before installing (${evidence}, Home ${homeOf(adb, user).home})` });
      take({ type: "readBefore", evidence });
      observe();
      if (!can({ type: "dispatch" })) throw new ReleaseRefused({ message: "the stock launcher no longer holds Home; nothing was installed" });
      take({ type: "dispatch" });
      let returned = true;
      try { adb(["install", "-r", apk.file]); } catch (failure) { returned = false; failed(failure); }
      take({ type: "installerReturned", returned });
      if (returned) {
        observe();
        const after = packageFacts(adb(["shell", "dumpsys", "package", PACKAGE]), user);
        if (!hasInstallIdentity(after.identity)) throw new ReleaseRefused({ message: "Could not read Alpha's install identity after the pilot update" });
        const path = /^package:(\/\S+\.apk)$/m.exec(adb(["shell", "pm", "path", "--user", user, PACKAGE]))?.[1] ?? "";
        const installed = /^([0-9a-f]{64})\b/.exec(adb(["shell", "sha256sum", path]).trim())?.[1] ?? "";
        receipt = apkUpdateReceipt({
          candidate: { sha256: apk.sha256, versionCode: apk.versionCode }, installed: { sha256: installed, versionCode: after.versionCode },
          before: before.identity, after: after.identity, dataBefore, dataAfter: evidence === "Inventory" ? inventory() : dataBefore,
        });
        take({ type: "verifyReadback", matches: receipt.passed });
      }
    } catch (failure) {
      failed(failure);
      if (can({ type: "stopEarly" })) take({ type: "stopEarly" });
      if (can({ type: "installerReturned", returned: false })) take({ type: "installerReturned", returned: false });
      if (can({ type: "verifyReadback", matches: false })) take({ type: "verifyReadback", matches: false });
    }
    quiet(adb, ["shell", "am", "force-stop", PACKAGE]);
    take({ type: "finishStop", stopped: running(adb).length === 0 });
    if (state.moved) {
      quiet(adb, ["shell", "cmd", "role", "add-role-holder", "--user", user, HOME_ROLE, PACKAGE]);
      quiet(adb, ["shell", "cmd", "package", "set-home-activity", "--user", user, original.activity]);
    }
    const restored = homeOf(adb, user);
    take({ type: "restoreHome", restored: restored.home === "AlphaHome" && restored.activity === original.activity, home: restored.home });
    if (can({ type: "startAgent", agent: "Running" })) take({ type: "startAgent", agent: startedAgent(adb, user) });
    else take({ type: "skipStart" });
    take({ type: "recordRun" });
    take({ type: "release" });
  } finally {
    release();
  }
  return { state, taken, receipt, failures };
}

const launcherOffer = Schema.Struct({
  schema: Schema.Literal("alpha-update/v1"), variant: Schema.Literal("launcher"),
  versionCode: Schema.Int, sha256: Schema.String, sizeBytes: Schema.Int, apkUrl: Schema.String, signerSha256: Schema.String,
});
/** The channel's public launcher offer, retained in the phone's before and after records. */
export type Offer = Omit<typeof launcherOffer.Type, "schema" | "variant">;
const isLauncherOffer = Schema.is(launcherOffer);

export function parseLauncherOffer(source: string) {
  const offer: unknown = JSON.parse(source);
  if (!isLauncherOffer(offer) || offer.versionCode < 1 || offer.sizeBytes < 1 || offer.sizeBytes > maxApkBytes || !HEX.test(offer.sha256)) {
    throw new ReleaseRefused({ message: "the channel is not healthy: the launcher offer is malformed" });
  }
  return { offer, signer: offer.signerSha256 === reviewedSigner(), kept: kept(offer.apkUrl, offer.versionCode) };
}

const exactOfferBytes = (offer: Offer, served: Served | undefined) => served?.size === offer.sizeBytes && served.sha256 === offer.sha256;

function healthyLauncher(observed: ReturnType<typeof parseLauncherOffer> & { readonly exact: boolean }, recorded: number) {
  const { offer, signer, kept, exact } = observed;
  const facts = { launcher: offer.variant === "launcher", signer, version: offer.versionCode, recorded, kept, exact };
  if (!channelHealthy(facts)) throw new ReleaseRefused({ message: `the channel is not healthy: ${JSON.stringify({ ...facts, minimumReleaseCode })}` });
  return { versionCode: offer.versionCode, ...facts };
}

const publicOffer = (port: ChannelPort) => Effect.gen(function* () {
  const manifest = yield* port.read(manifestUrl(), MANIFEST_BYTES);
  const offered = yield* attempt(() => parseLauncherOffer(text(manifest)));
  const served = offered.kept && offered.signer ? yield* port.read(offered.offer.apkUrl, offered.offer.sizeBytes) : undefined;
  return { ...offered, exact: exactOfferBytes(offered.offer, served) };
});

interface InstallerWindow {
  readonly device: string;
  readonly deviceClass: "Device" | "Emulator";
  readonly signer: string;
  readonly atMillis: number;
  readonly sessionIds: readonly string[];
}

function installerHistory(adb: Adb, user: string) {
  try {
    const dump = adb(["shell", "dumpsys", "package", "installs"]);
    const start = dump.indexOf("Active install sessions:");
    const end = dump.indexOf("Legacy install sessions:", start);
    if (start < 0 || end < 0 || !dump.slice(start, end).includes("Historical install sessions:")) return undefined;
    const section = dump.slice(start, end);
    const sessions = Array.from(section.matchAll(/^  (?:(?:Active|Finalized|Historical) )?Session (\d+):[ \t]*\r?\n((?:[ \t]{4}[^\r\n]*(?:\r?\n|$))+)/gm), (match) => {
      const fields = (match[2] ?? "").replace(/^[ \t]{4}/gm, "").replace(/\r?\n/g, "");
      const value = (key: string) => new RegExp(`(?:^|\\s)${key}=([^\\s]+)`).exec(fields)?.[1];
      return { id: match[1] ?? "", value };
    });
    if (sessions.length !== (section.match(/^  [^\r\n]*Session \d+:/gm) ?? []).length) return undefined;
    const serial = adb(["shell", "getprop", "ro.serialno"]).trim();
    const androidId = adb(["shell", "settings", "--user", user, "get", "secure", "android_id"]).trim();
    const qemu = adb(["shell", "getprop", "ro.kernel.qemu"]).trim();
    if (!/^[a-z0-9._-]+$/i.test(serial) || /^(?:unknown|null)$/i.test(serial) || !/^[0-9a-f]{1,16}$/i.test(androidId)
      || /^0+$/.test(androidId) || !["", "0", "1"].includes(qemu)) return undefined;
    const deviceClass = qemu === "1" ? "Emulator" : "Device";
    const identity = [deviceClass, serial, androidId];
    if (deviceClass === "Emulator") {
      const transport = adb(["get-serialno"]).trim();
      const boot = adb(["shell", "cat", "/proc/sys/kernel/random/boot_id"]).trim();
      if (!transport || transport === "unknown" || !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(boot)) return undefined;
      identity.push(transport, boot);
    }
    const links = adb(["shell", "pm", "get-app-links", "--user", user, PACKAGE]);
    const signer = /^\s*Signatures: \[((?:[0-9A-F]{2}:){31}[0-9A-F]{2})\]\s*$/im.exec(links)?.[1]?.replaceAll(":", "").toLowerCase();
    const atMillis = Number(adb(["shell", "date", "+%s%3N"]).trim());
    if (!signer || !Number.isSafeInteger(atMillis) || atMillis <= 0) return undefined;
    const window: InstallerWindow = { device: sha256(Buffer.from(JSON.stringify(identity))), deviceClass, signer, atMillis, sessionIds: sessions.map((session) => session.id) };
    return { window, sessions };
  } catch { return undefined; }
}

/** Correlates one new successful Android session with Alpha's purpose-bound referrer and Android's actual confirmation record. */
function installEvidence(before: Observed, offer: Offer, readback: Readback, user: string, installer: string, history: ReturnType<typeof installerHistory>) {
  const baseline = before.installerWindow;
  const unknown = { method: "Indeterminate", sessionId: null } as const;
  if (!history || !baseline || !readback.sameInstall || installer !== PACKAGE || history.window.device !== baseline.device
    || history.window.signer !== offer.signerSha256 || baseline.signer !== offer.signerSha256 || !Number.isSafeInteger(baseline.atMillis)
    || baseline.atMillis <= 0 || baseline.atMillis >= history.window.atMillis || !Array.isArray(baseline.sessionIds)
    || !/^[0-9a-f]{64}$/.test(before.sha256) || !Number.isSafeInteger(before.versionCode) || before.versionCode <= 0) return unknown;
  const matches = history.sessions.filter(({ id, value }) => {
    const created = Number(value("createdMillis"));
    const committed = Number(value("committedMillis"));
    return !baseline.sessionIds.includes(id) && created > baseline.atMillis && committed >= created && committed <= history.window.atMillis
      && value("userId") === user && value("mAppPackageName") === PACKAGE && value("mCommitted") === "true"
      && value("mFinalStatus") === "1" && value("mSessionApplied") === "true" && value("mSessionFailed") === "false";
  });
  const [session] = matches;
  if (matches.length !== 1 || !session) return unknown;
  const { value } = session;
  if (value("mOriginalInstallerPackageName") !== PACKAGE || value("installInitiatingPackageName") !== PACKAGE
    || value("installerPackageName") !== PACKAGE || value("mInstallerUid") !== before.identity.uid
    || value("mOriginalInstallerUid") !== before.identity.uid || value("sizeBytes") !== String(offer.sizeBytes)) return unknown;
  const referrer = value("referrerUri") ?? "";
  const prefix = `alpha-update://${PACKAGE}/${offer.versionCode}/${offer.sha256}/${offer.signerSha256}/`;
  const purpose = referrer.startsWith(prefix) && /^\d+\/intent(\/automatic)?$/.exec(referrer.slice(prefix.length));
  const accepted = value("mPermissionsManuallyAccepted");
  const previous = before.offer;
  const previousPublicOffer = previous && Number.isSafeInteger(previous.versionCode) && previous.versionCode < offer.versionCode
    && (before.versionCode < previous.versionCode || (before.versionCode === previous.versionCode && before.sha256 === previous.sha256))
    && /^[0-9a-f]{64}$/.test(previous.sha256) && Number.isSafeInteger(previous.sizeBytes) && previous.sizeBytes > 0 && previous.sizeBytes <= maxApkBytes
    && previous.signerSha256 === offer.signerSha256 && kept(previous.apkUrl, previous.versionCode);
  const requested = !purpose ? "Indeterminate" : purpose[1] ? "Automatic" : "Manual";
  const confirmation = accepted === "true" ? "OwnerConfirmed" : accepted === "false" ? "WithoutConfirmation" : "ConfirmationUnknown";
  const requireUserAction = value("requireUserAction");
  if (!requireUserAction || !["NOT_REQUIRED", "REQUIRED", "UNSPECIFIED"].includes(requireUserAction)) return unknown;
  const method = Channel.observedInstallMethod(readback, previousPublicOffer, true, requested, confirmation, requireUserAction === "NOT_REQUIRED");
  return { method, sessionId: session.id, requested, confirmation, requireUserAction, referrer,
    createdMillis: Number(value("createdMillis")), committedMillis: Number(value("committedMillis")) };
}

/** One read of the phone and the offer, made without changing either. */
export interface Observed {
  readonly offer: Offer;
  readonly versionCode: number;
  readonly identity: { readonly uid: string; readonly firstInstall: string };
  readonly initiator: string;
  readonly installerWindow?: InstallerWindow;
  readonly sha256: string;
  readonly home: { readonly holders: readonly string[]; readonly activity: string };
}

/**
 * Reads, by cable and without changing anything, what a phone runs and who holds its Home, beside the offer. Given
 * the read made before the phone took the offer, it also judges whether the phone updated itself.
 */
export function readBack({ adb, offer, before, unattended = false }: { readonly adb: Adb; readonly offer: Offer; readonly before?: Observed | undefined; readonly unattended?: boolean }) {
  const user = adb(["shell", "am", "get-current-user"]).trim();
  const dump = adb(["shell", "dumpsys", "package", PACKAGE]);
  const facts = packageFacts(dump, user);
  const path = /^package:(\/\S+\.apk)$/m.exec(adb(["shell", "pm", "path", "--user", user, PACKAGE]))?.[1] ?? "";
  const home = homeOf(adb, user);
  const history = unattended ? installerHistory(adb, user) : undefined;
  const observed: Observed = {
    ...(history ? { installerWindow: history.window } : {}),
    offer, versionCode: facts.versionCode, identity: facts.identity,
    initiator: /(?:installInitiatingPackageName|initiatingPackageName)=([^\s,}]+)/.exec(dump)?.[1] ?? "",
    sha256: path === "" ? "" : /^([0-9a-f]{64})\b/.exec(adb(["shell", "sha256sum", path]).trim())?.[1] ?? "",
    home: { holders: home.holders, activity: home.activity },
  };
  if (before === undefined) return unattended && !history
    ? { observed, readback: undefined, unattended: { method: "Indeterminate", sessionId: null } as const, passed: false }
    : { observed, readback: undefined, passed: false };
  const readback: Readback = {
    sameInstall: hasInstallIdentity(observed.identity)
      && observed.identity.uid === before.identity?.uid && observed.identity.firstInstall === before.identity.firstInstall,
    advanced: before.versionCode < offer.versionCode && observed.versionCode === offer.versionCode,
    exact: observed.sha256 === offer.sha256,
    selfInitiated: observed.initiator === PACKAGE,
    homeKept: home.home === "AlphaHome" && JSON.stringify(observed.home) === JSON.stringify(before.home),
    offerKept: JSON.stringify(offer) === JSON.stringify(before.offer),
  };
  if (unattended) {
    const installer = /^\s*installerPackageName=(\S+)/m.exec(dump)?.[1] ?? "";
    const evidence = installEvidence(before, offer, readback, user, installer, history);
    return { observed, readback, unattended: evidence, passed: evidence.method === "Automatic" };
  }
  return { observed, readback, passed: updatedItself(readback) };
}

const OS_CERTIFICATES = ["releasekey", "platform", "shared", "media", "networkstack", "sdk_sandbox", "bluetooth", "nfc", "apex"] as const;
const AVB_KEYS = ["apex_payload", "avb"] as const;
const KEY_ARCHIVE = new Set(["fingerprints.json", "avb_pkmd.bin", ...OS_CERTIFICATES.flatMap((name) => [`${name}.pk8.enc`, `${name}.x509.pem`]),
  ...AVB_KEYS.flatMap((name) => [`${name}.avbpubkey`, `${name}.pem.enc`, `${name}.pub.pem`])]);
const MODULE_SECRETS = ["ALPHA_OS_MODULE_KEYS_PART1_B64", "ALPHA_OS_MODULE_KEYS_PART2_B64", "ALPHA_OS_MODULE_KEYS_PASSPHRASE"] as const;
const CUSTODY_SECRETS = ["ALPHA_OS_RELEASE_KEYS_PART1_B64", "ALPHA_OS_RELEASE_KEYS_PART2_B64", "ALPHA_OS_RELEASE_KEYS_PASSPHRASE", "ALPHA_APP_RELEASE_KEYSTORE_B64", KEYSTORE_PASSWORD, ...MODULE_SECRETS] as const;
const KEYSTORE_ALIAS = "alpha-release";

/** The identities Alpha enrolled: the expected digests, the app signer, each key's size, and the directory of committed public identities. */
export interface Enrolled {
  readonly certificates: Readonly<Record<string, string>>;
  readonly avbSha256: string;
  readonly appSigner: string;
  readonly bits: Readonly<Record<string, number>>;
  readonly publicDirectory: string;
}

const enrolledKeys = (): Enrolled => {
  const expected = JSON.parse(readFileSync(join(app, "aosp/signing/os-custody-expected.json"), "utf8")) as {
    readonly schemaVersion?: number; readonly osCertificateSha256: Record<string, string>; readonly avbPublicKeySha256: string; readonly appSignerSha256: string;
  };
  const sourceCertificates = new Set(keyManifest.keys.flatMap((key) => (key.apkSources ?? []).map((input) => input.certificateSha256)));
  if (expected.schemaVersion !== 1 || Object.keys(expected.osCertificateSha256).length !== OS_CERTIFICATES.length || expected.appSignerSha256 !== reviewedSigner())
    throw new ReleaseRefused({ message: "the custody record does not match Alpha's enrolled keys" });
  const certificates = { ...expected.osCertificateSha256 };
  for (const key of keyManifest.keys) {
    if (key.kind !== "x509-pk8" || key.name === "alphaphone_app" || OS_CERTIFICATES.some((name) => key.name === name)) continue;
    if (!/^[a-z][a-z0-9_]*$/.test(key.name) || Object.hasOwn(certificates, key.name) || key.bits !== 4096 || !key.certificateSha256 || !HEX.test(key.certificateSha256) || sourceCertificates.has(key.certificateSha256)) {
      return refuse("invalid module APK key enrollment");
    }
    certificates[key.name] = key.certificateSha256;
  }
  if (Object.keys(certificates).length + AVB_KEYS.length + 1 !== Channel.custodyKeys) return refuse("incomplete OS certificate enrollment");
  return { certificates, avbSha256: expected.avbPublicKeySha256, appSigner: expected.appSignerSha256,
    bits: Object.fromEntries(keyManifest.keys.map((key) => [key.name, key.bits])), publicDirectory: join(app, "aosp/signing/public") };
};

const refuse = (what: string): never => { throw new ReleaseRefused({ message: `release custody: ${what}` }); };

/** openssl over `input`, the password only in its environment. */
const openssl = (args: readonly string[], input?: Uint8Array, password?: string) => execFileSync("openssl", args, {
  ...(input === undefined ? {} : { input }), timeout: 30_000, maxBuffer: 1 << 20, stdio: ["pipe", "pipe", "pipe"],
  env: { PATH: process.env.PATH ?? "/usr/bin:/bin", LC_ALL: "C", ...(password === undefined ? {} : { ALPHA_PROOF_PASSWORD: password }) },
});

/** The key archive's files, each named once, regular and small; anything else refuses it. */
function keyArchive(compressed: Buffer, remember?: (bytes: Buffer) => void, expected = KEY_ARCHIVE) {
  const bytes = gunzipSync(compressed, { maxOutputLength: 512 * 1024 });
  remember?.(bytes);
  const files = new Map<string, Buffer>();
  const moduleArchive = expected !== KEY_ARCHIVE;
  let ended = false;
  for (let at = 0; at + 512 <= bytes.length;) {
    const header = bytes.subarray(at, at + 512);
    if (header.every((byte) => byte === 0)) {
      ended = true;
      if (moduleArchive && (bytes.length % 512 !== 0 || bytes.length - at < 1024 || !bytes.subarray(at).every((byte) => byte === 0))) {
        refuse("the module key archive has an invalid terminator");
      }
      break;
    }
    const field = (from: number, to: number) => header.subarray(from, to).toString("utf8").replace(/\0.*$/s, "").trim();
    const [name, size, type] = [field(0, 100), Number.parseInt(field(124, 136) || "0", 8), String.fromCharCode(header[156] ?? 0)];
    const body = bytes.subarray(at + 512, at + 512 + size);
    at += 512 + Math.ceil(size / 512) * 512;
    if (!moduleArchive && (type === "x" || type === "g")) continue;
    if (moduleArchive) {
      const checksum = header.reduce((sum, byte, index) => sum + (index >= 148 && index < 156 ? 32 : byte), 0);
      if (checksum !== Number.parseInt(field(148, 156), 8) || name.includes("/") || field(345, 500) !== "" || field(157, 257) !== "") {
        refuse("the module key archive must contain only valid flat regular files");
      }
    }
    if (!expected.has(name) || files.has(name) || (type !== "0" && type !== "\0") || size <= 0 || size > 32 * 1024 || body.length !== size) refuse(`the key archive holds an unexpected entry ${name}`);
    files.set(name, body);
  }
  if (moduleArchive && !ended) refuse("the module key archive lacks its terminator");
  if (files.size !== expected.size) refuse("the key archive lacks an entry");
  return files;
}

const decoded = (text: string) => {
  const bytes = Buffer.from(text, "base64");
  if (text.length === 0 || text.length > 48 * 1024 || bytes.toString("base64").replace(/=+$/, "") !== text.replace(/\s+/g, "").replace(/=+$/, "")) refuse("a secret is not base64");
  return bytes;
};

function modulePacket(secrets: CustodyInput["secrets"], enrolled: Enrolled) {
  const names = Object.keys(enrolled.certificates).filter((name) => !OS_CERTIFICATES.some((base) => name === base));
  if (names.length + OS_CERTIFICATES.length + AVB_KEYS.length + 1 !== Channel.custodyKeys) return refuse("incomplete module APK key enrollment");
  const [part1, part2, password] = MODULE_SECRETS;
  const passphrase = secrets[password];
  if (!passphrase) return refuse("the module APK key password is missing");
  const expected = new Set(names.map((name) => `${name}.pk8.enc`));
  const files = keyArchive(Buffer.concat([decoded(secrets[part1] ?? ""), decoded(secrets[part2] ?? "")]), undefined, expected);
  return { names, files, passphrase };
}

function modulePrivateKey(packet: ReturnType<typeof modulePacket>, name: string) {
  const encrypted = packet.files.get(`${name}.pk8.enc`) ?? refuse(`the module key archive lacks ${name}`);
  const pem = openssl(["pkcs8", "-inform", "DER", "-passin", "env:ALPHA_PROOF_PASSWORD"], encrypted, packet.passphrase);
  try { return createPrivateKey(pem); } finally { pem.fill(0); }
}

const nowInSeconds = () => Math.floor(Date.now() / 1000);
const resolutionFingerprint = (fingerprint: string) => OS_FINGERPRINT.test(fingerprint) && fingerprint.endsWith(":user/release-keys");

function readResolutionChallenge(file: string) {
  const input = openSync(file, constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK);
  try {
    if (!fstatSync(input).isFile()) return refuse("the owner resolution challenge must be a regular file");
    const bytes = Buffer.alloc(2049);
    let size = 0;
    while (size < bytes.length) {
      const count = readSync(input, bytes, size, bytes.length - size, null);
      if (count === 0) break;
      size += count;
    }
    if (size === 0 || size === bytes.length) return refuse("the owner resolution challenge exceeds its permitted input");
    return bytes.subarray(0, size);
  } finally {
    closeSync(input);
  }
}

function signResolution(bytes: Buffer, reviewed: AppliedCandidateChallenge, enrolled: Enrolled) {
  if (process.platform !== "linux" || readFileSync("/proc/swaps", "utf8").trim().split("\n").length !== 1 ||
      !/^Max core file size\s+0\s+0\s+bytes\s*$/m.test(readFileSync("/proc/self/limits", "utf8")) ||
      readFileSync("/proc/sys/kernel/core_pattern", "utf8").trim().startsWith("|")) {
    return refuse("Pixel owner resolution signing requires Linux with swap and core dumps disabled");
  }
  if (reviewed.expiresAt <= nowInSeconds()) return refuse("the owner resolution challenge expired");
  const [first, second, password] = CUSTODY_SECRETS;
  const [part1, part2, passphrase] = [first, second, password].map((name) => process.env[name] ?? "");
  for (const name of [first, second, password]) delete process.env[name];
  if (!part1 || !part2 || !passphrase) return refuse("the OS release key packet is incomplete");
  const sensitive: Buffer[] = [];
  const remember = (buffer: Buffer) => {
    sensitive.push(buffer);
    return buffer;
  };
  try {
    const compressed = remember(Buffer.concat([remember(decoded(part1)), remember(decoded(part2))]));
    const archive = keyArchive(compressed, remember);
    const certificate = new X509Certificate(archive.get("releasekey.x509.pem") ?? Buffer.alloc(0));
    const committed = new X509Certificate(readFileSync(join(enrolled.publicDirectory, "releasekey.x509.pem")));
    const expected = enrolled.certificates.releasekey;
    const key = createPrivateKey({ key: archive.get("releasekey.pk8.enc") ?? Buffer.alloc(0), type: "pkcs8",
      format: "der", passphrase: remember(Buffer.from(passphrase, "utf8")) });
    if (expected !== Os.pinned.certificate || sha256(certificate.raw) !== expected || !certificate.raw.equals(committed.raw) ||
      key.asymmetricKeyType !== "rsa" || key.asymmetricKeyDetails?.modulusLength !== enrolled.bits.releasekey || !certificate.checkPrivateKey(key)) {
      return refuse("the owner resolution key is not the enrolled OS release key");
    }
    if (reviewed.expiresAt <= nowInSeconds()) return refuse("the owner resolution challenge expired");
    const padding = cryptoConstants.RSA_PKCS1_PADDING;
    const signature = signBytes("sha256", bytes, { key, padding });
    if (!verifyBytes("sha256", bytes, { key: committed.publicKey, padding }, signature)) {
      return refuse("the owner resolution signature did not verify");
    }
    return signature;
  } catch (cause) {
    if (cause instanceof ReleaseRefused) throw cause;
    return refuse("the enrolled OS resolution key could not sign and verify the reviewed challenge");
  } finally {
    for (const buffer of sensitive) buffer.fill(0);
  }
}

function resolvePixelCandidate(argv: readonly string[]) {
  return Effect.gen(function* () {
    const found = yield* attempt(() => flags(argv, ["challenge", "action", "applied-sha256", "challenge-sha256", "out"]));
    const [file = "", action = "", applied = "", reviewedSha256 = "", out = ""] =
      yield* attempt(() => found.need("challenge", "action", "applied-sha256", "challenge-sha256", "out"));
    if ((action !== "finish-superseded" && action !== "recover-withdrawn") || !HEX.test(applied) || !HEX.test(reviewedSha256)) {
      return yield* new UsageError({ message: "Supply the reviewed owner resolution action and both SHA-256 digests" });
    }
    const bytes = yield* attempt(() => readResolutionChallenge(file));
    return yield* Effect.ensuring(Effect.gen(function* () {
      if (sha256(bytes) !== reviewedSha256) return yield* new ReleaseRefused({ message: "the owner resolution challenge differs from the reviewed digest" });
      const { reviewAppliedCandidateChallenge } = yield* elizaOs();
      const reviewed = yield* reviewAppliedCandidateChallenge(bytes, nowInSeconds()).pipe(
        Effect.mapError(() => new ReleaseRefused({ message: "the SDK refused the owner resolution challenge" })),
      );
      if (reviewed.action !== action || reviewed.appliedSha256 !== applied || reviewed.product !== Os.pinned.product ||
        reviewed.device !== Os.pinned.device || !resolutionFingerprint(reviewed.sourceFingerprint) || !resolutionFingerprint(reviewed.targetFingerprint) ||
        (reviewed.successor !== undefined && !resolutionFingerprint(reviewed.successor.fingerprint))) {
        return yield* new ReleaseRefused({ message: "the owner resolution challenge does not match the reviewed Alpha action and build" });
      }
      yield* attempt(() => {
        if (existsSync(out)) return refuse("the owner resolution signature already exists");
        const signature = signResolution(bytes, reviewed, enrolledKeys());
        if (reviewed.expiresAt <= nowInSeconds()) return refuse("the owner resolution challenge expired");
        writeFileSync(out, signature, { flag: "wx", mode: 0o600 });
      });
      return { signed: true };
    }), Effect.sync(() => { bytes.fill(0); }));
  });
}

const publicOf = (privateKey: Buffer) => { openssl(["pkey", "-check", "-noout"], privateKey); return openssl(["pkey", "-pubout", "-outform", "DER"], privateKey); };
const identityOf = (certificate: Buffer) => ({
  publicKey: openssl(["pkey", "-pubin", "-outform", "DER"], openssl(["x509", "-pubkey", "-noout"], certificate)),
  sha256: sha256(openssl(["x509", "-outform", "DER"], certificate)),
});

const inverse = (value: bigint, modulus: bigint) => {
  let [a, b, x, y] = [value % modulus, modulus, 1n, 0n];
  while (b !== 0n) { const q = a / b; [a, b, x, y] = [b, a - q * b, y, x - q * y]; }
  return ((x % modulus) + modulus) % modulus;
};
const bigEndian = (value: bigint, bytes: number) => Buffer.from(value.toString(16).padStart(bytes * 2, "0"), "hex");

/** AVB's public key metadata for an RSA key of `bits`: its header, then n and R squared modulo n. */
export function avbMetadata(publicKey: Buffer, bits: number) {
  if (!/^Exponent: 65537 \(0x10001\)$/m.test(openssl(["rsa", "-pubin", "-inform", "DER", "-text", "-noout"], publicKey).toString())) refuse("a verified-boot key's exponent is not 65537");
  const n = BigInt(`0x${openssl(["rsa", "-pubin", "-inform", "DER", "-modulus", "-noout"], publicKey).toString().trim().replace(/^Modulus=/, "")}`);
  if (n.toString(2).length !== bits || ![2048, 4096, 8192].includes(bits)) refuse("a verified-boot key has another size than its manifest");
  const word = 1n << 32n;
  const header = Buffer.alloc(8);
  header.writeUInt32BE(bits, 0);
  header.writeUInt32BE(Number((word - inverse(n, word)) % word), 4);
  return Buffer.concat([header, bigEndian(n, bits / 8), bigEndian((1n << BigInt(2 * bits)) % n, bits / 8)]);
}

/**
 * Proves the protected keys are the enrolled ones: each private key pairs with its public identity, which is the one
 * Alpha enrolled and committed, none is a test key, and no two are the same. Secrets stay in memory and in `scratch`,
 * a memory-backed directory removed at the end; the proof records only public digests.
 */
export function custodyProof({ secrets, enrolled, scratch }: CustodyInput) {
  const [part1 = "", part2 = "", passphrase = "", keystore = "", password = ""] = CUSTODY_SECRETS.map((name) => secrets[name] ?? "");
  if (passphrase === "" || password === "") refuse("a key password is missing");
  const files = keyArchive(Buffer.concat([decoded(part1), decoded(part2)]));
  const fingerprints = JSON.parse((files.get("fingerprints.json") ?? Buffer.alloc(0)).toString("utf8")) as {
    readonly schemaVersion?: number; readonly testKeys?: boolean; readonly keys?: readonly { readonly name: string; readonly kind?: string; readonly certificateSha256?: string; readonly avbPublicKeySha256?: string }[];
  };
  const entries = new Map((fingerprints.keys ?? []).map((key) => [key.name, key]));
  if (entries.size !== (fingerprints.keys ?? []).length) refuse("fingerprints.json repeats a key");
  const committed = (name: string) => readFileSync(join(enrolled.publicDirectory, name));
  const directory = realpathSync(scratch);
  const stage = join(directory, `alpha-release-proof-${randomBytes(8).toString("hex")}`);
  mkdirSync(stage, { mode: 0o700 });
  const keys: { readonly name: string; readonly publicKey: Buffer; readonly enrolled: boolean }[] = [];
  try {
    const decrypted = (file: string, encoding: "DER" | "PEM") => {
      const encrypted = join(stage, file);
      writeFileSync(encrypted, files.get(file) ?? Buffer.alloc(0), { mode: 0o600 });
      return publicOf(openssl(["pkcs8", "-inform", encoding, "-in", encrypted, "-passin", "env:ALPHA_PROOF_PASSWORD"], undefined, passphrase));
    };
    for (const name of OS_CERTIFICATES) {
      const certificate = files.get(`${name}.x509.pem`) ?? Buffer.alloc(0);
      const identity = identityOf(certificate);
      const entry = entries.get(name);
      const paired = decrypted(`${name}.pk8.enc`, "DER").equals(identity.publicKey);
      keys.push({ name, publicKey: identity.publicKey, enrolled: paired && entry?.kind === "x509-pk8" && identity.sha256 === enrolled.certificates[name]
        && identity.sha256 === entry.certificateSha256 && identityOf(committed(`${name}.x509.pem`)).sha256 === identity.sha256 });
    }
    const modules = modulePacket(secrets, enrolled);
    for (const name of modules.names) {
      const certificate = new X509Certificate(committed(`${name}.x509.pem`));
      const privateKey = modulePrivateKey(modules, name);
      const publicKey = certificate.publicKey.export({ format: "der", type: "spki" });
      keys.push({ name, publicKey, enrolled: certificate.checkPrivateKey(privateKey) && privateKey.asymmetricKeyType === "rsa"
        && privateKey.asymmetricKeyDetails?.modulusLength === enrolled.bits[name] && sha256(certificate.raw) === enrolled.certificates[name] });
    }
    for (const name of AVB_KEYS) {
      const publicKey = openssl(["pkey", "-pubin", "-outform", "DER"], files.get(`${name}.pub.pem`));
      const metadata = avbMetadata(publicKey, enrolled.bits[name] ?? 0);
      const entry = entries.get(name);
      const pairs = decrypted(`${name}.pem.enc`, "PEM").equals(publicKey) && metadata.equals(files.get(`${name}.avbpubkey`) ?? Buffer.alloc(0));
      const known = entry?.kind === "avb-rsa" && sha256(metadata) === entry.avbPublicKeySha256
        && (name === "avb" ? metadata.equals(files.get("avb_pkmd.bin") ?? Buffer.alloc(0)) && sha256(metadata) === enrolled.avbSha256 && metadata.equals(committed("avb_pkmd.bin"))
          : metadata.equals(committed("apex_payload.avbpubkey")));
      keys.push({ name, publicKey, enrolled: pairs && known });
    }
    const store = join(stage, "app.p12");
    writeFileSync(store, decoded(keystore), { mode: 0o600 });
    const read = (...more: string[]) => openssl(["pkcs12", "-in", store, "-passin", "env:ALPHA_PROOF_PASSWORD", ...more], undefined, password);
    const [certificate, privateKey] = [read("-clcerts", "-nokeys"), read("-nocerts", "-noenc")];
    const alias = new RegExp(`^\\s*friendlyName: ${KEYSTORE_ALIAS}\\s*$`, "m");
    const single = alias.test(certificate.toString()) && alias.test(privateKey.toString())
      && certificate.toString().split("-----BEGIN CERTIFICATE-----").length === 2 && privateKey.toString().split("-----BEGIN PRIVATE KEY-----").length === 2;
    const app = identityOf(certificate);
    const appEntry = entries.get("alphaphone_app");
    keys.push({ name: "alphaphone_app", publicKey: app.publicKey, enrolled: single && app.sha256 === enrolled.appSigner
      && (appEntry === undefined || appEntry.certificateSha256 === enrolled.appSigner)
      && publicOf(privateKey).equals(app.publicKey) && identityOf(committed("alphaphone_app.x509.pem")).sha256 === app.sha256 });
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }
  const custody: Custody = {
    pairs: keys.length, matching: keys.filter((key) => key.enrolled).length,
    distinct: new Set(keys.map((key) => sha256(key.publicKey))).size === keys.length,
    testKeys: fingerprints.schemaVersion !== 1 || fingerprints.testKeys !== false,
  };
  return { custody, keys: keys.map((key) => ({ name: key.name, publicKeySha256: sha256(key.publicKey), enrolled: key.enrolled })), signedImageProduced: false, deviceQualified: false };
}

interface CustodyInput {
  readonly secrets: Readonly<Record<string, string>>;
  readonly enrolled: Enrolled;
  readonly scratch: string;
}

/** Opens the enrolled OS keys for a single signing operation. Alpha's launcher stays presigned. */
export function withPixelSigningKeys<T>(input: CustodyInput, sign: (directory: string, proof: ReturnType<typeof custodyProof>) => T): T {
  const proof = custodyProof(input);
  if (!custodyProven(proof.custody)) refuse("the Pixel signing keys are not the enrolled keys");
  const [part1 = "", part2 = "", passphrase = ""] = CUSTODY_SECRETS.slice(0, 3).map((name) => input.secrets[name] ?? "");
  const archive = keyArchive(Buffer.concat([decoded(part1), decoded(part2)]));
  const stage = mkdtempSync(join(realpathSync(input.scratch), "alpha-pixel-sign-"));
  try {
    const keep = (name: string, bytes: Buffer) => writeFileSync(join(stage, name), bytes, { mode: 0o600, flag: "wx" });
    const archived = (name: string) => archive.get(name) ?? refuse(`the key archive lacks ${name}`);
    const unlock = (name: string, encoding: "DER" | "PEM") => openssl(["pkcs8", "-inform", encoding, "-passin", "env:ALPHA_PROOF_PASSWORD"], archived(`${name}.enc`), passphrase);
    for (const name of OS_CERTIFICATES) {
      const key = unlock(`${name}.pk8`, "DER");
      try {
        const der = openssl(["pkcs8", "-topk8", "-nocrypt", "-outform", "DER"], key);
        try { keep(`${name}.pk8`, der); }
        finally { der.fill(0); }
      }
      finally { key.fill(0); }
      keep(`${name}.x509.pem`, readFileSync(join(input.enrolled.publicDirectory, `${name}.x509.pem`)));
    }
    const modules = modulePacket(input.secrets, input.enrolled);
    for (const name of modules.names) {
      const privateKey = modulePrivateKey(modules, name);
      const der = privateKey.export({ type: "pkcs8", format: "der" });
      try { keep(`${name}.pk8`, der); } finally { der.fill(0); }
      keep(`${name}.x509.pem`, readFileSync(join(input.enrolled.publicDirectory, `${name}.x509.pem`)));
    }
    for (const name of AVB_KEYS) {
      const key = unlock(`${name}.pem`, "PEM");
      try { keep(`${name}.pem`, key); }
      finally { key.fill(0); }
      for (const suffix of ["pub.pem", "avbpubkey"]) {
        const file = `${name}.${suffix}`;
        keep(file, archived(file));
      }
    }
    keep("avb_pkmd.bin", readFileSync(join(input.enrolled.publicDirectory, "avb_pkmd.bin")));
    return sign(stage, proof);
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }
}

const PIXEL_KEY_PACKET_LIMIT = 256 * 1024;
const PIXEL_KEY_RETRY_MS = 25;
const PIXEL_KEY_WAIT_MS = 5 * 60_000;

const errnoCode = (cause: unknown): string | undefined =>
  typeof cause === "object" && cause !== null && "code" in cause && typeof cause.code === "string" ? cause.code : undefined;

function readPacketFromFd(
  fd: number,
  packet: Buffer,
  options: { readonly retryMs?: number; readonly timeoutMs?: number } = {},
) {
  const retryMs = options.retryMs ?? PIXEL_KEY_RETRY_MS;
  const timeoutMs = options.timeoutMs ?? PIXEL_KEY_WAIT_MS;
  const deadline = performance.now() + timeoutMs;
  const pause = new Int32Array(new SharedArrayBuffer(4));
  let size = 0;
  while (size < packet.length) {
    let count: number;
    try {
      count = readSync(fd, packet, size, packet.length - size, null);
    } catch (cause) {
      const code = errnoCode(cause);
      if (code === "EINTR") continue;
      if (code === "EAGAIN" || code === "EWOULDBLOCK") {
        const remaining = Math.ceil(deadline - performance.now());
        if (remaining <= 0) return refuse("timed out waiting for the Pixel signing key packet");
        Atomics.wait(pause, 0, 0, Math.max(1, Math.min(retryMs, remaining)));
        continue;
      }
      throw cause;
    }
    if (count === 0) break;
    size += count;
  }
  return size;
}

/** Reads the exact protected packet from the pipe after the signing process is isolated. */
export function pixelSigningSecrets(
  fd = 0,
  options?: { readonly retryMs?: number; readonly timeoutMs?: number },
  names: readonly string[] = CUSTODY_SECRETS,
) {
  const packet = Buffer.alloc(PIXEL_KEY_PACKET_LIMIT + 1);
  try {
    const size = readPacketFromFd(fd, packet, options);
    if (size === packet.length) return refuse("the Pixel signing key packet is too large");
    let input: unknown;
    try { input = JSON.parse(packet.toString("utf8", 0, size)); }
    catch { return refuse("the Pixel signing key packet is invalid"); }
    if (input === null || typeof input !== "object" || Array.isArray(input)) return refuse("the Pixel signing key packet is invalid");
    const entries = new Map<string, unknown>(Object.entries(input));
    if (entries.size !== names.length) return refuse("the Pixel signing key packet is incomplete");
    return Object.fromEntries(names.map((name) => {
      const entry = entries.get(name);
      if (typeof entry !== "string" || entry === "") return refuse("the Pixel signing key packet is incomplete");
      return [name, entry] as const;
    }));
  } finally {
    packet.fill(0);
  }
}

/** The last lines of a diagnostics file, read from at most its final 16 KiB. */
function tail(file: string) {
  const handle = openSync(file, "r");
  try {
    const size = statSync(file).size;
    const buffer = Buffer.alloc(Math.min(size, 16 * 1024));
    readSync(handle, buffer, 0, buffer.length, size - buffer.length);
    return buffer.toString("utf8").trimEnd().split("\n").slice(-40).join("\n");
  } finally {
    closeSync(handle);
  }
}

function requirePixelSigningHost(scratch: string) {
  if (process.platform !== "linux" || execFileSync("stat", ["-f", "-c", "%T", scratch], { encoding: "utf8" }).trim() !== "tmpfs") {
    return refuse("Pixel signing requires Linux and a memory-backed scratch directory");
  }
  if (readFileSync("/proc/swaps", "utf8").trim().split("\n").length !== 1
    || !/^Max core file size\s+0\s+0\s+bytes\s*$/m.test(readFileSync("/proc/self/limits", "utf8"))
    || readFileSync("/proc/sys/kernel/core_pattern", "utf8").trim().startsWith("|")) {
    return refuse("Pixel signing requires disabled swap and core dumps");
  }
  for (const directory of [scratch, "/tmp", "/var/tmp"]) {
    const options = execFileSync("findmnt", ["-n", "-o", "VFS-OPTIONS", "-T", directory], { encoding: "utf8" }).trim().split(",");
    if (!options.includes("nosymfollow")) return refuse("Pixel archive extraction needs a private no-follow filesystem");
  }
}

/** Admits the full-image request and selects the APK verifier installed by the signer image. */
export function pixelSigningRequest(file: string) {
  const request: unknown = JSON.parse(readFileSync(file, "utf8"));
  if (request === null || typeof request !== "object" || Array.isArray(request)
    || ["keysDir", "managed", "apksigner", "incrementalFrom", "additionalIncrementalSources", "retainedIncremental", "bridgeSourceDigests", "packReviewedHistoricalPair", "descriptor", "product", "channel", "keyManifest", "apkSourceCertificateSha256"].some((field) => Object.hasOwn(request, field))
    || !("targetFiles" in request) || typeof request.targetFiles !== "string" || !("out" in request) || typeof request.out !== "string"
    || !("targetFilesSha256" in request) || typeof request.targetFilesSha256 !== "string" || !HEX.test(request.targetFilesSha256)) {
    throw new UsageError({ message: "supply a full Pixel signing request without signer, executable or policy overrides" });
  }
  const targetFiles = resolve(request.targetFiles);
  if (sha256File(targetFiles) !== request.targetFilesSha256) return refuse("the Pixel target-files differ from the admitted digest");
  const out = resolve(request.out);
  if (existsSync(out)) return refuse("the Pixel release output already exists");
  return { ...request, targetFiles, out, apksigner: "/usr/local/bin/apksigner" };
}

/** Opens the signing packet after the production target has passed SDK and Alpha admission. */
function signPixelRelease(request: ReturnType<typeof pixelSigningRequest>, scratch: string) {
  const { out } = request;
  return withPixelSigningKeys({ secrets: pixelSigningSecrets(), enrolled: enrolledKeys(), scratch }, (keysDir) => {
    const requestFile = join(keysDir, "request.json");
    const temporary = join(keysDir, "tools");
    mkdirSync(temporary, { mode: 0o700 });
    const workspace = mkdtempSync(join(dirname(out), ".alpha-signed-pixel-"));
    try {
      const pending = join(workspace, "release");
      const threads = Math.min(64, Math.max(1, availableParallelism()));
      writeFileSync(requestFile, JSON.stringify({ ...request, keysDir, out: pending, threads }), { mode: 0o600, flag: "wx" });
      const log = join(temporary, "signing.log");
      const diagnostics = openSync(log, "wx", 0o600);
      const result = spawnSync(process.execPath, [join(app, "scripts/aosp.ts"), "sign", "--request", requestFile], {
        env: { PATH: process.env.PATH ?? "/usr/bin:/bin", JAVA_HOME: process.env.JAVA_HOME, LC_ALL: "C", TMPDIR: temporary, TMP: temporary, TEMP: temporary, JAVA_TOOL_OPTIONS: `-Djava.io.tmpdir=${temporary}` },
        stdio: ["ignore", "ignore", diagnostics], timeout: 4 * 60 * 60_000,
      });
      closeSync(diagnostics);
      if (result.status !== 0) refuse(`Pixel signing did not complete (${result.signal ?? `exit ${result.status}`}); its last diagnostics:\n${tail(log)}`);
      const signed: unknown = JSON.parse(readFileSync(join(pending, "release-record.json"), "utf8"));
      if (signed === null || typeof signed !== "object" || !("build" in signed) || signed.build === null || typeof signed.build !== "object"
        || !("fingerprint" in signed.build) || typeof signed.build.fingerprint !== "string" || !OS_FINGERPRINT.test(signed.build.fingerprint)
        || !signed.build.fingerprint.endsWith(":user/release-keys")) {
        return refuse("the signed Pixel record does not name a user/release-keys build");
      }
      if (existsSync(out)) return refuse("the Pixel release output already exists");
      renameSync(pending, out);
      return { record: join(out, "release-record.json"), fingerprint: signed.build.fingerprint };
    } finally {
      rmSync(workspace, { recursive: true, force: true });
    }
  });
}

const OTA_TOOLS = join(app, "aosp/signing/ota-tools.json");
const OS_BUCKET = "alpha-aosp-lab-20261024-private-apks";
const OS_FINGERPRINT = /^Alpha\/alpha_stallion_phone\/stallion:17\/\S{1,512}$/;
const COMMIT = /^[0-9a-f]{40}$/;
const HEX = /^[0-9a-f]{64}$/;
const TRUST_PARTITIONS = new Set(["userdata", "metadata", "persist", "frp", "misc", "avb_custom_key"]);

/** One object of Alpha's private storage, pinned to its generation, size and digest. */
interface Stored { readonly bucket: string; readonly object: string; readonly generation: string; readonly bytes: number; readonly sha256: string }

/** A plan to sign a preserving pilot update of the OS: the build and the commits that made it, the tools, and where the signed update goes. */
export interface OsSigningPlan {
  readonly schema: string; readonly purpose: string; readonly sourceCommit: string; readonly sdkCommit: string;
  readonly targetFiles: Stored; readonly otaTools: Stored; readonly outputObject: string;
  readonly product: string; readonly device: string; readonly targetFingerprint: string; readonly buildTimestamp: number;
}

/** A build the release owner reviewed for preserving updates, by its bytes and the commits that produced it. */
interface ReviewedTarget {
  readonly targetFilesSha256: string; readonly sourceCommit: string; readonly sdkCommit: string; readonly targetFingerprint: string; readonly buildTimestamp: number;
  readonly apkSignerMappingsSha256?: string; readonly otaPostTimestamp?: number;
}

/** The OTA tools Alpha reviewed: their bytes, the producers allowed, the APK signers and verified-boot keys a build must keep, and the reviewed builds. */
export interface ToolsPin {
  readonly schema: number; readonly sha256: string; readonly allowedProducerCommits: readonly string[]; readonly apkSignerMappingsSha256: string;
  readonly avbKeyConfigurationSha256: string; readonly qualified: boolean; readonly reviewedTargets: readonly ReviewedTarget[];
}

const toolsPin = (): ToolsPin => JSON.parse(readFileSync(OTA_TOOLS, "utf8")) as ToolsPin;

/** The SHA-256 of a file of any size, read a megabyte at a time. */
export function sha256File(file: string) {
  const hash = createHash("sha256");
  const handle = openSync(file, "r");
  try {
    const buffer = Buffer.alloc(1 << 20);
    for (let count; (count = readSync(handle, buffer, 0, buffer.length, null)) > 0;) hash.update(buffer.subarray(0, count));
  } finally {
    closeSync(handle);
  }
  return hash.digest("hex");
}

const storedIn = (value: Partial<Stored> | undefined, prefix: string, maximum: number) => value !== undefined
  && Object.keys(value).sort().join() === "bucket,bytes,generation,object,sha256" && value.bucket === OS_BUCKET && HEX.test(value.sha256 ?? "")
  && value.object === `unsigned/${prefix}/${value.sha256}.zip` && /^[1-9][0-9]{0,24}$/.test(value.generation ?? "")
  && Number.isSafeInteger(value.bytes) && (value.bytes ?? 0) > 0 && (value.bytes ?? 0) <= maximum;

/** The reviewed builds whose bytes and producer `plan` names exactly. */
const bindings = (plan: Partial<OsSigningPlan>, pin: ToolsPin) => (pin.reviewedTargets ?? []).filter((target) =>
  target.targetFilesSha256 === plan.targetFiles?.sha256 && target.sourceCommit === plan.sourceCommit && target.sdkCommit === plan.sdkCommit
  && target.targetFingerprint === plan.targetFingerprint && target.buildTimestamp === plan.buildTimestamp);

/** The plan read from its exact text, refused unless that text has the digest the release owner reviewed, and what the rule reads of it. */
export function osPlanOf(text: Uint8Array, reviewed: string, pin: ToolsPin, inputs = false) {
  if (!HEX.test(reviewed) || sha256(text) !== reviewed) throw new ReleaseRefused({ message: "the OS signing plan is not the text that was reviewed" });
  const plan = JSON.parse(new TextDecoder().decode(text)) as Partial<OsSigningPlan>;
  const fields = "buildTimestamp,device,otaTools,outputObject,product,purpose,schema,sdkCommit,sourceCommit,targetFiles,targetFingerprint";
  const facts: OsPlan = {
    reviewed: bindings(plan, pin).length,
    producer: pin.schema === 1 && pin.qualified === true && (pin.allowedProducerCommits ?? []).includes(plan.sourceCommit ?? "") && COMMIT.test(plan.sdkCommit ?? ""),
    tools: HEX.test(pin.sha256 ?? "") && plan.otaTools?.sha256 === pin.sha256 && storedIn(plan.otaTools, "os-tools", 3 * 1024 ** 3),
    product: Object.keys(plan).sort().join() === fields && plan.schema === "alpha-preserving-os-ota-signing/v1" && plan.purpose === "pilot-no-platform-key-rotation"
      && plan.product === "alpha_stallion_phone" && plan.device === "stallion" && OS_FINGERPRINT.test(plan.targetFingerprint ?? "")
      && Number.isSafeInteger(plan.buildTimestamp) && (plan.buildTimestamp ?? 0) > 0,
    output: storedIn(plan.targetFiles, "os", 12 * 1024 ** 3) && new RegExp(`^signed/os-ota/${plan.targetFiles?.sha256}/[0-9a-f]{32}/ota\\.zip$`).test(plan.outputObject ?? ""),
    inputs,
  };
  return { plan: plan as OsSigningPlan, facts, binding: bindings(plan, pin)[0] };
}

const unzipText = (zip: string, name: string) => {
  const bytes = execFileSync("unzip", ["-p", "-UU", zip, name], { maxBuffer: 1 << 20, stdio: ["ignore", "pipe", "pipe"] });
  return bytes.toString("utf8");
};

/** A properties file as its fields, refused when one is named twice. */
function fieldsOf(text: string) {
  const fields: Record<string, string> = {};
  for (const line of text.split(/\r?\n/)) {
    if (line.startsWith("#") || !line.includes("=")) continue;
    const at = line.indexOf("=");
    const name = line.slice(0, at);
    if (Object.hasOwn(fields, name)) throw new ReleaseRefused({ message: `${name} is named twice in an OS build's metadata` });
    fields[name] = line.slice(at + 1);
  }
  return fields;
}

const canonical = (value: unknown): string => Array.isArray(value) ? `[${value.map(canonical).join(",")}]`
  : typeof value === "object" && value !== null ? `{${Object.keys(value).sort().map((key) => `${JSON.stringify(key)}:${canonical((value as Record<string, unknown>)[key])}`).join(",")}}`
    : JSON.stringify(value);

const unsafeName = (name: string) => name.startsWith("/") || name.includes("\\") || name.split("/").includes("..");

const osArchiveNames = (zip: string) => execFileSync("unzip", ["-Z1", zip], {
  maxBuffer: 16 << 20, encoding: "utf8", stdio: ["ignore", "pipe", "pipe"],
}).split("\n").filter((name) => name !== "");

/** Admits target files for a full OTA. AOSP's fixed META/liblz4.so entry is reserved for incremental OTAs. */
export function admitPixelTargetFiles(zip: string) {
  return elizaOs().pipe(
    Effect.flatMap(({ releaseArchiveEntries }) => releaseArchiveEntries(zip)),
    Effect.mapError((cause) => new ReleaseRefused({ message: cause._tag === "SigningRefused" ? cause.reason : cause.message })),
    Effect.flatMap((names) => attempt(() => ({ names, misc: pixelMiscInfo(zip) }))),
    Effect.tap(({ names, misc }) => Effect.tryPromise({ try: () => admitPixelArchiveLayout(zip, names, misc, "full"), catch: refused })),
    Effect.flatMap(({ names, misc }) => attempt(() => {
      if (names.some((name) => name !== "META/liblz4.so" && /^META\/.*\.(?:py[co]?|sh|so|jar|zip)$/i.test(name))) {
        return refuse("the Pixel archive carries executable signing metadata");
      }
      const extension = misc.tool_extensions ?? "";
      if ((extension !== "" && extension !== "vendor/google_devices/stallion/../common") || misc.avb_avbtool !== "avbtool"
        || (misc.ext_mkuserimg !== undefined && misc.ext_mkuserimg !== "mkuserimg_mke2fs")
        || Object.entries(misc).some(([name, value]) => name.endsWith("_args") && !admittedPixelToolArguments(name, value))
        || Object.entries(misc).some(([name, value]) => /signing[_-]helper|payload[_-]signer|extra[_-]signapk|enable[_-]lz4diff/.test(`${name}=${value}`.replace(/["'\\]/g, "")))) {
        return refuse("the Pixel archive selects an unreviewed signing tool or hook");
      }
      const partitions = unzipText(zip, "META/ab_partitions.txt").trim().split(/\r?\n/);
      if (misc.ab_update !== "true" || partitions.some((name) => TRUST_PARTITIONS.has(name) || !/^[a-z][a-z0-9_]*$/.test(name))) {
        return refuse("the Pixel target-files must preserve data and device trust partitions");
      }
      const system = fieldsOf(unzipText(zip, "SYSTEM/build.prop"));
      if ((system["ro.build.type"] ?? system["ro.system.build.type"]) !== "user") return refuse("the Pixel target-files must be a user build");
    })),
    Effect.provide(NodeServices.layer),
  );
}

function pixelMiscInfo(zip: string) {
  return fieldsOf(unzipText(zip, "META/misc_info.txt").split(/\r?\n/).map((line) => line.trim().replace(/\s*=\s*/, "=")).join("\n"));
}

/** What the rule reads of the unsigned build: whether it keeps its keys, replaces nothing it must not, brings no hook, and is the planned build. */
export async function osBuildOf(zip: string, plan: OsSigningPlan, pin: ToolsPin, binding: ReviewedTarget | undefined) {
  const names = osArchiveNames(zip);
  if (new Set(names).size !== names.length || names.some(unsafeName)) throw new ReleaseRefused({ message: "the OS build's archive names an entry twice or outside itself" });
  const misc = pixelMiscInfo(zip);
  await admitPixelArchiveLayout(zip, names, misc, "preserving");
  const partitions = unzipText(zip, "META/ab_partitions.txt").split(/\r?\n/).map((line) => line.trim()).filter((line) => line !== "");
  const signers: Record<string, { certificate: string | null; private_key: string | null }> = {};
  for (const line of unzipText(zip, "META/apkcerts.txt").split(/\r?\n/)) {
    const values = Object.fromEntries([...line.matchAll(/(\w+)="([^"]*)"/g)].map(([, name, value]) => [name, value]));
    if (values.name === undefined) continue;
    if (Object.hasOwn(signers, values.name)) throw new ReleaseRefused({ message: `${values.name} has two signer rows` });
    signers[values.name] = { certificate: values.certificate ?? null, private_key: values.private_key ?? null };
  }
  const avb = Object.fromEntries(Object.entries(misc).filter(([name]) => name.startsWith("avb_") && /_(key_path|algorithm|rollback_index_location)$/.test(name)));
  const product = fieldsOf(unzipText(zip, "PRODUCT/etc/build.prop"));
  const system = binding?.otaPostTimestamp === undefined ? {} : fieldsOf(unzipText(zip, "SYSTEM/build.prop"));
  const build: OsBuild = {
    signersKept: sha256(Buffer.from(canonical(signers))) === (binding?.apkSignerMappingsSha256 ?? pin.apkSignerMappingsSha256),
    bootKeysKept: sha256(Buffer.from(canonical(avb))) === pin.avbKeyConfigurationSha256,
    abUpdate: misc.ab_update === "true",
    dataPartitions: partitions.length === 0 || partitions.some((name) => TRUST_PARTITIONS.has(name) || !/^[a-z][a-z0-9_]*$/.test(name)),
    hooks: names.some((name) => name.startsWith("META/") && /\.pyc?$/.test(name)),
    identity: binding !== undefined && (product["ro.build.fingerprint"] ?? product["ro.product.build.fingerprint"]) === plan.targetFingerprint
      && Number(product["ro.build.date.utc"] ?? product["ro.product.build.date.utc"]) === plan.buildTimestamp
      && (binding.otaPostTimestamp === undefined || system["ro.build.date.utc"] === String(binding.otaPostTimestamp)),
  };
  const updaterOnReviewedChannel = names.some(name => name.endsWith("/ElizaSystemUpdater.apk")) && await checkPilotUpdater(zip);
  return { build, updaterOnReviewedChannel, postTime: binding?.otaPostTimestamp ?? plan.buildTimestamp };
}

/** Reads the application's actual compiled updater before an installer receives signing keys. */
export async function checkImageUpdater(archive: string, profile: ImageUpdaterProfile, aapt2 = resolveAapt2Path()) {
  const work = mkdtempSync(join(tmpdir(), "alpha-updater-admission-"));
  try {
    await verifyImageUpdater({ archive: resolve(archive), work, profile, aapt: aapt2 ? join(dirname(aapt2), "aapt") : "aapt" });
    return true;
  } finally { rmSync(work, { recursive: true, force: true }); }
}

/** Uses the channel and trust identity already enrolled on the preserving pilot phones. */
export const checkPilotUpdater = (archive: string, aapt2?: string) => checkImageUpdater(archive,
  { ...pilotUpdater, certificateSha256: pilotUpdater.otaCertificateSha256 }, aapt2);

/** Install the device-FEC entry point beside the original Android 17 tools, before any key is requested. */
export function prepareRetainedPackager(root: string, imagePin: string, targets: readonly string[]) {
  const inputs = JSON.parse(readFileSync(join(app, "../../infra/pixel-release/image/inputs.json"), "utf8")) as { tools: string };
  if (!HEX.test(imagePin) || imagePin !== inputs.tools) return refuse("the protected signer image needs the reviewed Pixel OTA tools");
  if (!targets.length || targets.some((file) => {
    const build = fieldsOf(unzipText(file, "SYSTEM/build.prop"));
    return build["ro.build.version.release"] !== "17" || build["ro.build.version.sdk"] !== "37";
  })) return refuse("the retained Pixel packager requires an Android 17 target");
  const name = "ota_from_target_files";
  const bin = join(root, "bin");
  const binary = join(bin, name);
  for (const path of [root, bin, binary]) {
    const info = lstatSync(path);
    if (info.uid !== process.getuid?.() || realpathSync(path) !== path || (info.mode & (path === root ? 0o077 : 0o022)) !== 0 ||
        (path === binary ? !info.isFile() || info.nlink !== 1 || !(info.mode & 0o100) : !info.isDirectory())) {
      return refuse("the retained Pixel tool must be an owned executable in its private tools directory");
    }
  }
  const entry = join(root, "retained-bin");
  mkdirSync(entry, { mode: 0o700 });
  const tool = join(entry, name);
  if (!/^\/[\w./+-]+$/.test(process.execPath)) return refuse("the signer needs an absolute Node interpreter path");
  const launcher = Buffer.concat([Buffer.from(`#!${process.execPath}\n`), readFileSync(join(app, "scripts/pixel-retained-ota.mjs"))]);
  writeFileSync(tool, launcher, { flag: "wx", mode: 0o500 });
  if (!launcher.equals(readFileSync(tool))) return refuse("the retained Pixel launcher changed during installation");
  return entry;
}

/** The OTA tools unpacked into `directory`, refused when an entry or a link would land outside it. */
function unpackTools(zip: string, directory: string) {
  const names = osArchiveNames(zip);
  if (names.length > 30_000 || new Set(names).size !== names.length || names.some(unsafeName)) throw new ReleaseRefused({ message: "the OTA tools' archive names an entry twice or outside itself" });
  mkdirSync(directory, { mode: 0o700 });
  execFileSync("unzip", ["-q", zip, "-d", directory], { stdio: ["ignore", "ignore", "pipe"], timeout: 1_800_000 });
  const root = realpathSync(directory);
  const walk = (at: string): void => {
    for (const entry of readdirSync(at, { withFileTypes: true })) {
      const path = join(at, entry.name);
      if (entry.isSymbolicLink() && !resolve(dirname(path), readlinkSync(path)).startsWith(`${root}/`)) throw new ReleaseRefused({ message: `${entry.name} in the OTA tools links outside them` });
      if (entry.isDirectory()) walk(path);
    }
  };
  walk(root);
  if (!existsSync(join(root, "bin/ota_from_target_files"))) throw new ReleaseRefused({ message: "the OTA tools hold no ota_from_target_files" });
  return root;
}

/** The certificate digest of the one signer of a signed update's whole-file signature, or none where it is not signed so. */
export function wholeFileSigner(file: string, scratch: string) {
  const size = statSync(file).size;
  if (size < 28) return "";
  const handle = openSync(file, "r");
  const [signature, content, certificates] = [join(scratch, "signature.der"), join(scratch, "content.bin"), join(scratch, "signer.pem")];
  try {
    const read = (length: number, at: number) => { const bytes = Buffer.alloc(length); readSync(handle, bytes, 0, length, at); return bytes; };
    const footer = read(6, size - 6);
    const [start, marker, comment] = [footer.readUInt16LE(0), footer.readUInt16LE(2), footer.readUInt16LE(4)];
    if (marker !== 0xffff || start <= 6 || start > comment || comment + 22 >= size) return "";
    const end = read(comment + 22, size - comment - 22);
    if (end.readUInt32LE(0) !== 0x06054b50 || end.subarray(4).includes(Buffer.from([0x50, 0x4b, 0x05, 0x06]))) return "";
    writeFileSync(signature, read(start - 6, size - start));
    const out = openSync(content, "wx", 0o600);
    try {
      const chunk = Buffer.alloc(1 << 20);
      for (let at = 0, left = size - comment - 2; left > 0;) {
        const count = readSync(handle, chunk, 0, Math.min(chunk.length, left), at);
        if (count <= 0) return "";
        writeSync(out, chunk, 0, count);
        at += count;
        left -= count;
      }
    } finally {
      closeSync(out);
    }
    execFileSync("openssl", ["cms", "-verify", "-binary", "-inform", "DER", "-in", signature, "-content", content, "-noverify", "-out", "/dev/null", "-certsout", certificates], { stdio: "ignore", timeout: 900_000 });
    const pem = readFileSync(certificates);
    return pem.toString().split("-----BEGIN CERTIFICATE-----").length === 2 ? identityOf(pem).sha256 : "";
  } catch {
    return "";
  } finally {
    closeSync(handle);
    for (const one of [signature, content, certificates]) rmSync(one, { force: true });
  }
}

/** What the rule reads of a signed update: its signer, and the build, time, wipe and downgrade its metadata names. */
export function osSignedOf(file: string, plan: OsSigningPlan, postTime: number, expected: string, scratch: string): OsSigned {
  const signer = wholeFileSigner(file, scratch);
  const metadata = fieldsOf(unzipText(file, "META-INF/com/android/metadata"));
  return {
    enrolled: signer !== "" && signer === expected, oneSigner: signer !== "",
    postBuild: metadata["ota-type"] === "AB" && metadata["pre-device"] === plan.device && metadata["post-build"] === plan.targetFingerprint,
    postTime: metadata["post-timestamp"] === String(postTime),
    wipes: Object.hasOwn(metadata, "ota-wipe"), downgrades: Object.hasOwn(metadata, "ota-downgrade"),
  };
}

async function withOsUpdateKey<T>(secrets: Readonly<Record<string, string>>, scratch: string,
  sign: (key: { directory: string; prefix: string; bits: number; certificateSha256: string }) => T | Promise<T>): Promise<T> {
  if (execFileSync("stat", ["-f", "-c", "%T", scratch], { encoding: "utf8" }).trim() !== "tmpfs") throw new ReleaseRefused({ message: `${scratch} is not memory that never reaches a disk` });
  const [part1 = "", part2 = "", passphrase = ""] = CUSTODY_SECRETS.slice(0, 3).map((name) => secrets[name] ?? "");
  const files = keyArchive(Buffer.concat([decoded(part1), decoded(part2)]));
  const certificate = files.get("releasekey.x509.pem") ?? Buffer.alloc(0);
  const identity = identityOf(certificate);
  const expected = (JSON.parse(readFileSync(join(app, "aosp/signing/os-custody-expected.json"), "utf8")) as { readonly osCertificateSha256: Readonly<Record<string, string>> }).osCertificateSha256.releasekey;
  const bits = (JSON.parse(readFileSync(join(app, "aosp/signing/alpha-key-manifest.json"), "utf8")) as { readonly keys: readonly { readonly name: string; readonly bits: number }[] }).keys.find((key) => key.name === "releasekey")?.bits ?? 0;
  if (identity.sha256 !== expected) throw new ReleaseRefused({ message: "the OS release certificate is not the enrolled one" });
  const stage = join(realpathSync(scratch), `alpha-os-ota-${randomBytes(8).toString("hex")}`);
  mkdirSync(stage, { mode: 0o700 });
  try {
    const encrypted = join(stage, "releasekey.pk8.enc");
    writeFileSync(encrypted, files.get("releasekey.pk8.enc") ?? Buffer.alloc(0), { mode: 0o600 });
    const key = openssl(["pkcs8", "-inform", "DER", "-in", encrypted, "-passin", "env:ALPHA_PROOF_PASSWORD"], undefined, passphrase);
    if (!publicOf(key).equals(identity.publicKey)) throw new ReleaseRefused({ message: "the OS release key does not pair with its certificate" });
    if (!new RegExp(`Public-Key: \\(${bits} bit\\)`).test(openssl(["pkey", "-pubin", "-inform", "DER", "-text", "-noout"], identity.publicKey).toString())) throw new ReleaseRefused({ message: "the OS release key has another size than its manifest" });
    const prefix = join(stage, "releasekey");
    writeFileSync(`${prefix}.x509.pem`, certificate, { mode: 0o600 });
    writeFileSync(`${prefix}.pem`, key, { mode: 0o600 });
    writeFileSync(`${prefix}.pk8`, openssl(["pkcs8", "-topk8", "-nocrypt", "-outform", "DER"], key), { mode: 0o600 });
    return await sign({ directory: stage, prefix, bits, certificateSha256: identity.sha256 });
  } finally {
    rmSync(stage, { recursive: true, force: true });
  }
}

/**
 * Signs a preserving pilot update of the OS from the reviewed plan, on the exact build and tools it names, with the
 * enrolled release key read only into `scratch`, a memory-backed directory; keeps the signed update in `work` with a
 * receipt only when it is signed whole by that key for the planned build, and wipes and downgrades nothing.
 */
export async function signOsUpdate({ plan: text, reviewed, target, tools, work, secrets, scratch }: {
  readonly plan: Uint8Array; readonly reviewed: string; readonly target: string; readonly tools: string; readonly work: string;
  readonly secrets: Readonly<Record<string, string>>; readonly scratch: string;
}) {
  const pin = toolsPin();
  const inputs = sha256File(target) === osPlanOf(text, reviewed, pin).plan.targetFiles.sha256 && sha256File(tools) === pin.sha256;
  const { plan, facts, binding } = osPlanOf(text, reviewed, pin, inputs);
  if (!osPlanAdmitted(facts)) throw new ReleaseRefused({ message: `the OS signing plan is not admitted: ${JSON.stringify(facts)}` });
  const { build, updaterOnReviewedChannel, postTime } = await osBuildOf(target, plan, pin, binding);
  if (!osImageAdmitted(build, updaterOnReviewedChannel)) throw new ReleaseRefused({ message: `the OS build is not one a preserving update may be signed from: ${JSON.stringify({ ...build, updaterOnReviewedChannel })}` });
  mkdirSync(work, { mode: 0o700 });
  const toolsAt = unpackTools(tools, join(work, "tools"));
  const output = join(work, "ota.zip");
  const expected = await withOsUpdateKey(secrets, scratch, ({ prefix, bits, certificateSha256 }) => {
    mkdirSync(join(work, "tmp"), { mode: 0o700 });
    const signer = ["pkeyutl", "-sign", "-inkey", `${prefix}.pem`, "-pkeyopt", "digest:sha256"].join(" ");
    const run = spawnSync(join(toolsAt, "bin/ota_from_target_files"), ["-k", prefix, "--payload_signer", "/usr/bin/openssl", "--payload_signer_args", signer,
      "--payload_signer_maximum_signature_size", String(bits / 8), target, output], {
      env: { PATH: `${join(toolsAt, "bin")}:/usr/bin:/bin`, JAVA_HOME: process.env.JAVA_HOME ?? "", TMPDIR: join(work, "tmp"), LC_ALL: "C" },
      stdio: ["ignore", "ignore", "ignore"], timeout: 7_200_000,
    });
    if (run.status !== 0) throw new ReleaseRefused({ message: "ota_from_target_files did not sign the update" });
    return certificateSha256;
  });
  const signed = osSignedOf(output, plan, postTime, expected, work);
  if (!osSignedKept(signed)) throw new ReleaseRefused({ message: `the signed OS update is not kept: ${JSON.stringify(signed)}` });
  const receipt = {
    schema: "alpha-preserving-os-ota/v1", updaterTargetFilesSha256: plan.targetFiles.sha256, sourceCommit: plan.sourceCommit, targetFingerprint: plan.targetFingerprint, otaCertificateSha256: expected,
    sha256: sha256File(output), bytes: statSync(output).size, outputObject: plan.outputObject, platformAPEXOrAVBKeysRotated: false, wipeData: false,
    releaseQualified: false, deviceQualified: false,
  };
  writeFileSync(join(work, "signing-receipt.json"), `${JSON.stringify(receipt, null, 2)}\n`, { flag: "wx" });
  return receipt;
}

/** Dispatches one named command from `table` over Node's services. */
export function dispatch(table: Readonly<Record<string, (argv: readonly string[]) => Effect.Effect<unknown, unknown, NodeServices.NodeServices>>>, argv: readonly string[], usage: (message: string) => unknown) {
  return Effect.suspend(() => {
    const [command = "", ...rest] = argv[0] === "--" ? argv.slice(1) : argv;
    const handler = Object.hasOwn(table, command) ? table[command] : undefined;
    if (handler === undefined) return Effect.fail(usage(command === "" ? "a command is required" : `unknown command ${command}`));
    return handler(rest);
  }).pipe(Effect.provide(NodeServices.layer));
}

/** Runs an Effect CLI program, printing JSON on success and diagnostics on failure. */
export async function runCli(program: Effect.Effect<unknown, unknown, never>, usage: string, isUsage: (error: unknown) => boolean) {
  const outcome = await Effect.runPromiseExit(program);
  if (outcome._tag === "Success") process.stdout.write(`${JSON.stringify(outcome.value, null, 2)}\n`);
  else {
    const reason = outcome.cause.reasons[0];
    const failure: unknown = reason?._tag === "Fail" ? reason.error : outcome.cause;
    const detail = typeof failure === "object" && failure !== null && "reason" in failure && typeof failure.reason === "string" ? failure.reason
      : failure instanceof Error ? failure.message : String(failure);
    process.stderr.write(`${isUsage(failure) ? `${detail}\n\n${usage}` : detail}\n`);
    process.exitCode = isUsage(failure) ? 2 : 1;
  }
}

/** One `pnpm release` command over `port`, GitHub's channel unless a journey gives its own, as an effect over Node's services. */
export const release = (argv: readonly string[], port?: ChannelPort) =>
  dispatch(Object.fromEntries(Object.entries(commands).map(([name, command]) => {
    const channel = port ?? (name === "status" || name === "readback" ? launcherReadbackChannel : githubChannel);
    return [name, (rest: readonly string[]) => command(rest, channel)];
  })), argv, (message) => new UsageError({ message }));

if (import.meta.main) await runCli(release(process.argv.slice(2)), USAGE, (failure) => failure instanceof UsageError);
