// spec/release/os.md, "Story: Publish a signed OS update"; spec/app/image/index.md, "Story: Stage Alpha into an image"
import { execFileSync, spawn } from "node:child_process";
import { createHash } from "node:crypto";
import { createReadStream, createWriteStream, existsSync } from "node:fs";
import { copyFile, link, mkdtemp, readFile, rm, stat, statfs, symlink, truncate, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import path from "node:path";
import { Transform } from "node:stream";
import { pipeline } from "node:stream/promises";
import { isDeepStrictEqual } from "node:util";
import { completedPublication, pixelObjectPrefix, pixelOtaAttemptKey, formatManifest, isVersionedPixelTag, publishStable, reservedStablePublication, stableOsHosts, stableOsManifest, stableOsTag as stableTag, stablePublicationReceipts, type PixelPublication } from "./pixel-stable.ts";
import { HEADLESS_CORE_APK_NAME, PIXEL_NATIVE_SUITE_ENTRIES, parseSuiteChecksums } from "./pixel-native-suite.ts";
import { defineCommand } from "../runner.ts";

const repo = "AlphaPhone/alpha";
const bucket = "alpha-aosp-lab-20261024-private-apks";
const githubLimit = 2 ** 31;
const partBytes = 2 ** 30;
const sha = /^[0-9a-f]{64}$/;
const commit = /^[0-9a-f]{40}$/;
const positive = /^[1-9][0-9]{0,24}$/;
const sourceName = "alpha-release-source.json";
const bundleName = "alpha-release-bundle.json";
const osAssetPattern = /^[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.zip$/;
const osChannelTagPattern = /^os-[A-Za-z0-9][A-Za-z0-9._-]{0,124}$/;
const productionFingerprint = /^Alpha\/alpha_stallion_phone\/stallion:17\/[A-Za-z0-9._-]+\/alpha\.[0-9]+\.[0-9]+:user\/release-keys$/;
const otaAssetUrl = /^https:\/\/github\.com\/AlphaPhone\/alpha\/releases\/download\/([^/]+)\/([A-Za-z0-9][A-Za-z0-9._-]{0,127}\.zip)$/;
const downloadPrefix = "https://github.com/" + repo + "/releases/download/";
const storageTokenTtlMs = 5 * 60_000;
type Json = Record<string, unknown>;
type Bytes = { bytes: number; sha256: string };
type File = Bytes & { name: string };
type ObjectFile = File & { object: string; generation: string };
type Release = { id: number; draft: boolean; tag: string; target: string };
type Asset = File & { id: number; state: string };

function record(x: unknown): Json {
  if (!x || typeof x !== "object" || Array.isArray(x)) throw new Error("Expected a release record");
  return x as Json;
}
function string(x: unknown, pattern: RegExp, what: string) {
  if (typeof x !== "string" || !pattern.test(x)) throw new Error("Invalid " + what);
  return x;
}
function number(x: unknown, what: string) {
  if (typeof x !== "number" || !Number.isSafeInteger(x) || x <= 0) throw new Error("Invalid " + what);
  return x;
}
async function json(file: string) {
  if ((await stat(file)).size > 1024 * 1024) throw new Error("Oversized release record");
  return record(JSON.parse(await readFile(file, "utf8")));
}
function stored(x: unknown, object: string, name: string): ObjectFile {
  const value = record(x);
  if (value.bucket !== bucket || value.object !== object) throw new Error("Unexpected production object");
  return { name, object, generation: string(value.generation, positive, "generation"),
    bytes: number(value.bytes, "object size"), sha256: string(value.sha256, sha, "object digest") };
}
function publicFile({ name, bytes, sha256 }: File): File { return { name, bytes, sha256 }; }
function hash(bytes: Buffer) { return createHash("sha256").update(bytes).digest("hex"); }
function github(args: string[], input?: Buffer) {
  return execFileSync("gh", args, { input, maxBuffer: 16 * 1024 * 1024, stdio: ["pipe", "pipe", "inherit"] });
}
function api(route: string, data?: Json, method = "POST") {
  return record(JSON.parse(github(["api", "repos/" + repo + "/" + route, ...(data ? ["-X", method, "--input", "-"] : [])],
    data ? Buffer.from(JSON.stringify(data)) : undefined).toString()));
}
function githubRows(args: string[]): Json[] {
  const out = github(args).toString().trim();
  return out ? out.split("\n").map(line => record(JSON.parse(line))) : [];
}
function rows(route: string, query: string): Json[] {
  return githubRows(["api", "--paginate", "repos/" + repo + "/" + route, "--jq", query]);
}
function releaseFor(root: string, tag: string, target: string): Release | undefined {
  const discovered: unknown = JSON.parse(execFileSync("python3", [path.join(root, "scripts/ci/app_update_producer.py"),
    "launcher-versioned-release", tag], { encoding: "utf8" }));
  const refs = rows("git/matching-refs/tags/" + tag, '.[] | select(.ref == "refs/tags/' + tag + '") | {ref}');
  if (refs.length) {
    if (refs.length !== 1) throw new Error("Ambiguous release tag");
    let object = record(api("git/ref/tags/" + tag).object);
    for (let depth = 0; object.type === "tag" && depth < 8; depth++) {
      object = record(api("git/tags/" + string(object.sha, commit, "annotated tag")).object);
    }
    if (object.type !== "commit" || object.sha !== target) throw new Error("Release Git tag points at another commit");
  }
  if (discovered === null) return undefined;
  const release = record(discovered);
  if (release.target_commitish !== target || typeof release.draft !== "boolean") throw new Error("Release target differs");
  if (!release.draft && refs.length !== 1) throw new Error("Published release lacks its exact tag");
  return { tag, target, id: number(release.id, "release ID"), draft: release.draft };
}
function assets(release: Release): Asset[] {
  return rows("releases/" + release.id + "/assets?per_page=100", ".[] | {id,name,state,size,digest}").map(a => {
    const name = string(a.name, /^[A-Za-z0-9][A-Za-z0-9._-]*$/, "asset name");
    const id = number(a.id, "asset ID");
    if (a.state === "starter" && a.size === 0 && a.digest === null) return { name, id, bytes: 0, state: "starter", sha256: "" };
    if (a.state !== "uploaded") throw new Error("Incomplete GitHub asset: " + name);
    return { name, id, state: "uploaded", bytes: number(a.size, "asset size"), sha256: string(a.digest, /^sha256:[0-9a-f]{64}$/, "GitHub asset digest").slice(7) };
  });
}
function smallAsset(list: Asset[], name: string) {
  const found = list.filter(a => a.name === name);
  if (found.length !== 1 || found[0].state !== "uploaded" || found[0].bytes > (name === bundleName || name === "release-record.json" ? 1024 * 1024 : 65536)) throw new Error("Missing verified " + name);
  const a = found[0];
  const raw = github(["api", "repos/" + repo + "/releases/assets/" + a.id, "-H", "Accept: application/octet-stream"]);
  if (raw.length !== a.bytes || hash(raw) !== a.sha256) throw new Error("Downloaded release record differs");
  return { raw, asset: publicFile(a), data: record(JSON.parse(raw.toString())) };
}
function pixelSourceCI(source: string, sourceRecord: Json, prior?: Json) {
  if (sourceRecord.sourceSha === source) return { run: String(sourceRecord.ciRun), attempt: number(sourceRecord.ciAttempt, "CI attempt") };
  const found = prior ? [{ id: Number(string(prior.run, positive, "prior CI run")), run_attempt: number(prior.attempt, "prior CI attempt") }] : rows("actions/workflows/ci.yml/runs?event=push&branch=main&head_sha=" + source + "&status=success&per_page=100",
    ".workflow_runs[] | {id,run_attempt}");
  for (const foundRun of found) {
    const run = String(number(foundRun.id, "CI run"));
    const attempt = number(foundRun.run_attempt, "CI attempt");
    const info = api("actions/runs/" + run + "/attempts/" + attempt);
    if (info.id === foundRun.id && info.run_attempt === attempt && info.path === ".github/workflows/ci.yml" &&
        info.event === "push" && info.head_branch === "main" && info.head_sha === source &&
        info.status === "completed" && info.conclusion === "success" &&
        record(info.repository).id === 1396333361 && record(info.head_repository).id === 1396333361) return { run, attempt };
  }
  throw new Error("No successful main push CI for the exact Pixel source");
}

export function pixelBundleInputs(input: { run: string; attempt: string; signAttempt?: string; source: string; sdk: string; inventory: string; avbSha: string;
  delivery: Json; build: Json; sign: Json; suite?: Json; manifest: Json }) {
  const { delivery, build, sign, suite, manifest } = input;
  const id = string(input.run, positive, "Pixel run");
  const attempt = string(input.attempt, positive, "admitted Pixel attempt");
  const expectedSignAttempt = input.signAttempt === undefined ? attempt : string(input.signAttempt, positive, "sign job attempt");
  if (BigInt(expectedSignAttempt) < BigInt(attempt)) throw new Error("Different Pixel production attempt");
  const source = string(input.source, commit, "Pixel source");
  const buildNumber = "alpha." + id + "." + attempt;
  for (const [receipt, schema] of [[build, "alpha-pixel-build/v1"], [sign, "alpha-pixel-signing/v1"]] as const) {
    if (receipt.schema !== schema || receipt.commit !== source || receipt.run !== id || receipt.attempt !== attempt ||
        receipt.sdkCommit !== string(input.sdk, commit, "reviewed SDK") || receipt.buildNumber !== buildNumber ||
        receipt.purpose !== undefined || receipt.qualificationSha256 !== undefined) throw new Error("Different Pixel production attempt");
  }
  const buildAttempt = build.buildAttempt === undefined ? attempt : string(build.buildAttempt, positive, "build job attempt");
  if (BigInt(buildAttempt) < BigInt(attempt) || BigInt(buildAttempt) > BigInt(expectedSignAttempt)) {
    throw new Error("Different Pixel production attempt");
  }
  let signObjectAttempt: string;
  if (sign.signAttempt === undefined && sign.buildAttempt === undefined) {
    if (buildAttempt !== attempt) throw new Error("Different Pixel production attempt");
    signObjectAttempt = attempt;
  } else {
    if (sign.signAttempt !== expectedSignAttempt || sign.buildAttempt !== buildAttempt) {
      throw new Error("Different Pixel production attempt");
    }
    signObjectAttempt = expectedSignAttempt;
  }
  if (build.sourceLockSha256 !== string(input.inventory, sha, "reviewed source inventory") || delivery.public !== false) {
    throw new Error("Different admitted source or launcher");
  }
  let nativeSuite;
  if (build.nativeUi === true) {
    if (suite === undefined || suite.schema !== "alpha-pixel-suite/v1") {
      throw new Error("Different admitted source or launcher");
    }
    const headlessCoreSha = string(suite.headlessCoreSha256, sha, "Headless Core digest");
    const signerSha256 = string(suite.signerSha256, sha, "suite signer");
    const checksumDigest = string(suite.suiteChecksumsSha256, sha, "admitted suite checksums SHA-256");
    const manifest = string(build.suiteManifestSha256, sha, "built suite manifest SHA-256");
    if (suite.sourceSha !== source || suite.versionCode !== String(delivery.number) ||
        suite.headlessCoreApk !== HEADLESS_CORE_APK_NAME || suite.apkCount !== PIXEL_NATIVE_SUITE_ENTRIES.length + 1 ||
        build.launcherSha256 !== headlessCoreSha || sign.launcherSha256 !== headlessCoreSha ||
        sign.suiteManifestSha256 !== manifest || sign.suiteChecksumsSha256 !== checksumDigest ||
        typeof build.suiteChecksums !== "string" || createHash("sha256").update(build.suiteChecksums).digest("hex") !== checksumDigest) {
      throw new Error("Different admitted source or launcher");
    }
    const checksums = parseSuiteChecksums(build.suiteChecksums);
    if (checksums.size !== suite.apkCount || checksums.get(HEADLESS_CORE_APK_NAME) !== headlessCoreSha ||
        PIXEL_NATIVE_SUITE_ENTRIES.some(entry => !checksums.has(entry.signedAsset))) {
      throw new Error("Different admitted source or launcher");
    }
    nativeSuite = { run: string(suite.run, positive, "native suite run"), attempt: string(suite.attempt, positive, "native suite attempt"),
      sourceSha: source, versionCode: suite.versionCode, apkCount: suite.apkCount, signerSha256, headlessCoreSha256: headlessCoreSha,
      suiteChecksumsSha256: checksumDigest, suiteManifestSha256: manifest };
  } else if (build.nativeUi === undefined) {
    if (suite !== undefined || build.suiteChecksums !== undefined || build.suiteManifestSha256 !== undefined ||
        sign.suiteChecksumsSha256 !== undefined || sign.suiteManifestSha256 !== undefined ||
        build.launcherSha256 !== delivery.sha256 || sign.launcherSha256 !== delivery.sha256) {
      throw new Error("Different admitted source or launcher");
    }
  } else {
    throw new Error("Different admitted source or launcher");
  }
  const version = number(delivery.number, "launcher version");
  if (version > 2100000000) throw new Error("Invalid launcher version");
  const apkName = "alpha-phone-" + version + ".apk";
  const apk = stored(delivery, string(delivery.object, new RegExp("^delivered/[1-9][0-9]*-[1-9][0-9]*/alpha-phone-" + version + "\\.apk$"), "signed delivery"), apkName);
  const prefix = pixelObjectPrefix("release", id, attempt, signObjectAttempt) + "/sign/";
  const image = stored(sign.image, prefix + "fastboot-image.zip", "alpha-pixel10a-" + buildNumber + "-fastboot.zip");
  const avb = stored(sign.avb, prefix + "avb_pkmd.bin", "avb_pkmd.bin");
  const fingerprint = string(sign.fingerprint, productionFingerprint, "production fingerprint");
  const otaSha = string(manifest.sha256, sha, "OTA digest");
  const key = pixelOtaAttemptKey(id, attempt, signObjectAttempt);
  const ota = stored(sign.ota, "signed/os-ota/" + otaSha + "/" + key + "/ota.zip", "ota.zip");
  if (manifest.schema !== 1 || manifest.device !== "stallion" || manifest.product !== "alpha_stallion_phone" ||
      !fingerprint.endsWith("/" + buildNumber + ":user/release-keys") || manifest.buildFingerprint !== fingerprint ||
      manifest.sizeBytes !== ota.bytes || ota.bytes >= githubLimit) throw new Error("Signed OTA differs from the published manifest");
  const url = string(manifest.url, otaAssetUrl, "canonical OTA URL");
  const urlParts = otaAssetUrl.exec(url);
  const otaTag = urlParts?.[1];
  const assetName = urlParts?.[2];
  // spec/release/index.md, "Story: Download the launcher and Pixel image for a version"
  const versionedTags = new Set(["alpha-v" + version, "alpha-os-" + buildNumber]);
  const hostedOnVersioned = otaTag !== undefined && versionedTags.has(otaTag) && isVersionedPixelTag(otaTag);
  if (!otaTag || !assetName || (!hostedOnVersioned && !osChannelTagPattern.test(otaTag)) || assetName === image.name) {
    throw new Error("Invalid canonical OTA URL");
  }
  if (avb.sha256 !== string(input.avbSha, sha, "enrolled AVB public key") || avb.bytes > 65536 || apk.bytes >= githubLimit ||
      Math.ceil(image.bytes / partBytes) + (sign.record === undefined ? 4 : 5) + (hostedOnVersioned ? 1 : 0) > 1000) {
    throw new Error("Unpublishable size or unenrolled AVB key");
  }
  const signedRecord = sign.record === undefined ? undefined : stored(sign.record, prefix + "release-record.json", "release-record.json");
  if (signedRecord && signedRecord.bytes > 1024 * 1024) throw new Error("Oversized signed Pixel release record");
  const systemUpdater = sign.systemUpdater === undefined ? undefined : fieldUpdater(sign, build, prefix);
  return { signedRecord, systemUpdater, nativeSuite, id, attempt, buildAttempt, signAttempt: expectedSignAttempt, source, version, buildNumber, fingerprint, apk, image, avb,
    ota: { ...ota, tag: otaTag, url, assetName, hostedOnVersioned } };
}

function fieldUpdater(sign: Json, build: Json, prefix: string) {
  const updater = record(sign.systemUpdater);
  const apk = stored(updater.apk, prefix + "system-updater.apk", "system-updater.apk");
  const targets = stored(sign.targetFiles, prefix + "signed-target-files.zip", "signed-target-files.zip");
  const versionCode = number(updater.versionCode, "updater version");
  if (!build.enrollment || !isDeepStrictEqual(build.enrollment, sign.enrollment)) throw new Error("Missing matching protected Pixel fleet enrollment");
  if (!sign.finalImagePolicy) throw new Error("Missing final Pixel factory and OTA policy verification");
  if (updater.targetFilesSha256 !== targets.sha256 ||
      updater.targetFilesSha256 !== record(sign.finalImagePolicy).targetFilesSha256 || updater.packageName !== "ai.eliza.systemupdater" ||
      versionCode <= 37 || versionCode > 2147483647 || apk.bytes > (16 << 20)) {
    throw new Error("The retained updater differs from the enrolled signed Pixel policy");
  }
  return { packageName: updater.packageName, certificateSha256: string(updater.signerSha256, sha, "updater certificate"),
    versionCode, sha256: apk.sha256, bytes: apk.bytes };
}

async function transfer(from: AsyncIterable<Uint8Array>, size: number, dest?: string): Promise<string> {
  const digest = createHash("sha256");
  let bytes = 0;
  const inspect = new Transform({ transform(chunk: Buffer, _, done) {
    bytes += chunk.length;
    if (bytes > size) return done(new Error("Release file exceeds its pinned length"));
    digest.update(chunk);
    done(null, dest ? chunk : undefined);
  } });
  if (dest) await pipeline(from, inspect, createWriteStream(dest, { flags: "wx", mode: 0o600 }));
  else await pipeline(from, inspect);
  if (bytes !== size) throw new Error("Truncated release file");
  return digest.digest("hex");
}

export async function bundleParts(file: File, dir: string, limit = githubLimit, width = partBytes): Promise<File[]> {
  if (file.bytes < limit) return [publicFile(file)];
  const parts: File[] = [];
  for (let i = Math.ceil(file.bytes / width); i > 0; i--) {
    const offset = (i - 1) * width;
    const bytes = Math.min(width, file.bytes - offset);
    const name = file.name + ".part" + String(i).padStart(3, "0");
    const sha256 = await transfer(createReadStream(path.join(dir, file.name), { start: offset, end: offset + bytes - 1 }), bytes, path.join(dir, name));
    parts.unshift({ name, bytes, sha256 });
    await truncate(path.join(dir, file.name), offset);
  }
  return parts;
}

async function runAll<T>(tasks: readonly Promise<T>[]): Promise<T[]> {
  const results = await Promise.allSettled(tasks);
  const failed = results.find((result): result is PromiseRejectedResult => result.status === "rejected");
  if (failed) throw failed.reason;
  return results.map(result => (result as PromiseFulfilledResult<T>).value);
}

function uploadAsset(releaseId: number, dir: string, file: File): Promise<void> {
  const url = "https://uploads.github.com/repos/" + repo + "/releases/" + releaseId + "/assets?name=" + encodeURIComponent(file.name);
  const args = ["api", "--method", "POST", url, "-H", "Content-Type: application/octet-stream", "-H", "Content-Length: " + file.bytes,
    "--input", path.join(dir, file.name), "--silent"];
  return new Promise((resolve, reject) => {
    const child = spawn("gh", args, { stdio: ["ignore", "ignore", "inherit"] });
    child.once("error", reject);
    child.once("close", (code, signal) => code === 0 ? resolve() : reject(new Error(`GitHub asset upload failed for ${file.name} (${signal ?? code})`)));
  });
}

function fastbootPartsKey(image: ObjectFile) {
  return `${image.object}\0${image.generation}\0${image.bytes}\0${image.sha256}`;
}

let cachedStorageToken: { readonly credentials: string; readonly token: string; readonly expiresAt: number } | undefined;

function storageToken() {
  const credentials = process.env.PIXEL_STORAGE_CREDENTIALS;
  if (credentials) {
    const now = Date.now();
    if (cachedStorageToken && cachedStorageToken.credentials === credentials && now < cachedStorageToken.expiresAt) {
      return cachedStorageToken.token;
    }
    const token = execFileSync("gcloud", ["auth", "application-default", "print-access-token",
      "--scopes=https://www.googleapis.com/auth/devstorage.read_write"], {
      env: { ...process.env, GOOGLE_APPLICATION_CREDENTIALS: credentials },
      encoding: "utf8", stdio: ["ignore", "pipe", "inherit"],
    }).trim();
    if (token) cachedStorageToken = { credentials, token, expiresAt: now + storageTokenTtlMs };
    return token;
  }
  if (!process.env.PIXEL_STORAGE_TOKEN) throw new Error("Missing protected storage identity");
  return process.env.PIXEL_STORAGE_TOKEN;
}

async function getObject(file: ObjectFile, dir: string) {
  const token = storageToken();
  const url = new URL("https://storage.googleapis.com/storage/v1/b/" + bucket + "/o/" + encodeURIComponent(file.object));
  url.search = new URLSearchParams({ alt: "media", generation: file.generation }).toString();
  const response = await fetch(url, { headers: { authorization: "Bearer " + token }, redirect: "error", signal: AbortSignal.timeout(45 * 60_000) });
  if (!response.ok || !response.body) throw new Error("Could not read the exact object generation (" + response.status + ")");
  if (await transfer(response.body, file.bytes, path.join(dir, file.name)) !== file.sha256) throw new Error("Private release object digest differs");
}

async function anonymous(tag: string, file: File) {
  let url = new URL("https://github.com/" + repo + "/releases/download/" + tag + "/" + file.name);
  const signal = AbortSignal.timeout(45 * 60_000);
  for (let hop = 0; hop <= 3; hop++) {
    if (url.protocol !== "https:" || url.port || url.username || url.password ||
        !stableOsHosts.includes(url.hostname)) throw new Error("Unapproved GitHub download redirect");
    const response = await fetch(url, { redirect: "manual", signal });
    if ([301, 302, 303, 307, 308].includes(response.status)) {
      const next = response.headers.get("location");
      await response.body?.cancel();
      if (!next) break;
      url = new URL(next, url);
      continue;
    }
    if (!response.ok || !response.body || await transfer(response.body, file.bytes) !== file.sha256) throw new Error("Public download differs: " + file.name);
    return;
  }
  throw new Error("Too many GitHub download redirects");
}

function compareAssets(actual: Asset[], expected: File[], complete: boolean) {
  const byName = new Map(expected.map(file => [file.name, file]));
  const seen = new Set<string>();
  for (const asset of actual) {
    const file = byName.get(asset.name);
    if (!file || file.bytes !== asset.bytes || file.sha256 !== asset.sha256 || asset.state !== "uploaded" || seen.has(asset.name))
      throw new Error("Unexpected or conflicting release asset: " + asset.name);
    seen.add(asset.name);
  }
  if (complete && seen.size !== expected.length) throw new Error("Incomplete public release");
  return seen;
}

async function readPublication(receipts: string, manifest: Json): Promise<PixelPublication> {
  const suitePath = path.join(receipts, "suite-receipt.json");
  return {
    pins: await json(path.join(receipts, "pins.json")),
    delivery: await json(path.join(receipts, "private-storage-receipt.json")),
    build: await json(path.join(receipts, "build-receipt.json")),
    sign: await json(path.join(receipts, "sign-receipt.json")),
    ...(existsSync(suitePath) ? { suite: await json(suitePath) } : {}),
    manifest,
  };
}

function bundleInputs({ pins, delivery, build, sign, suite, manifest }: PixelPublication) {
  return pixelBundleInputs({
    run: string(pins.run, positive, "Pixel run"), attempt: string(pins.attempt, positive, "receipt attempt"),
    signAttempt: string(pins.signAttempt, positive, "sign job attempt"),
    source: string(pins.source, commit, "Pixel source"), sdk: string(pins.sdk, commit, "reviewed SDK"),
    inventory: string(pins.inventory, sha, "source inventory"), avbSha: string(pins.avb, sha, "reviewed AVB digest"),
    delivery, build, sign, ...(suite === undefined ? {} : { suite }), manifest,
  });
}

function isStableOta(ota: { readonly tag: string; readonly hostedOnVersioned: boolean }) {
  return ota.tag === stableTag || ota.hostedOnVersioned;
}

async function readGreenRelease(dir: string, root: string, publication: PixelPublication) {
  const input = bundleInputs(publication);
  const { pins } = publication;
  const { apk, source, version } = input;
  const launcher = string(pins.launcher, commit, "published launcher source");
  const tag = "alpha-v" + version;
  if (input.nativeSuite) {
    const identity = await json(path.join(root, "apps/app/aosp/signing/release-signer.json"));
    if (input.nativeSuite.signerSha256 !== identity.signerSha256) throw new Error("Unenrolled native suite signer");
  }
  const green = releaseFor(root, tag, launcher);
  if (!green) throw new Error("No existing CI-created versioned launcher release");
  const marker = smallAsset(assets(green), sourceName);
  const markerFile = path.join(dir, sourceName);
  await writeFile(markerFile, marker.raw);
  const verified = record(JSON.parse(execFileSync("python3", [path.join(root, "scripts/ci/app_update_producer.py"),
    "launcher-verify-release-source", markerFile], { encoding: "utf8" })));
  if (verified.sourceSha !== launcher || verified.version !== version) throw new Error("Green draft differs from the admitted launcher");
  if (input.ota.object !== pins.otaObject || input.ota.generation !== pins.otaGeneration) throw new Error("Selected OTA generation differs from signed Pixel receipt");
  const attempt = { run: input.id, attempt: input.attempt, signAttempt: input.signAttempt };
  let targetTag = tag;
  let needsOsRelease = false;
  if (!green.draft) {
    const previous = smallAsset(assets(green), bundleName).data;
    const first = record(previous.pixel);
    if (previous.schema !== "alpha-release-bundle/v1" || previous.launcherSource !== launcher || previous.version !== version ||
        record(previous.apk).sha256 !== apk.sha256 || record(previous.apk).bytes !== apk.bytes) throw new Error("Existing release names another launcher");
    if (first.run !== attempt.run || first.attempt !== attempt.attempt) {
      targetTag = "alpha-os-" + input.buildNumber;
      needsOsRelease = true;
    }
  }
  return { input, launcher, tag, green, marker, verified, attempt, targetTag, needsOsRelease, source };
}

async function linkOrCopy(source: string, destination: string) {
  try { await symlink(source, destination); }
  catch {
    try { await link(source, destination); }
    catch { await copyFile(source, destination); }
  }
}

export async function stageVerifiedPolicyRecord(dir: string, root: string, publication: PixelPublication, input = bundleInputs(publication), readObject = getObject) {
  const { build, sign } = publication;
  if (!input.signedRecord || !sign.finalImagePolicy) throw new Error("Missing final Pixel factory and OTA policy verification");
  const proof = record(sign.finalImagePolicy);
  const signedTargets = stored(sign.targetFiles, path.posix.join(path.posix.dirname(input.image.object), "signed-target-files.zip"), "signed-target-files.zip");
  if (proof.schema !== 1 || proof.targetFilesSha256 !== signedTargets.sha256 || proof.factorySha256 !== input.image.sha256 ||
      proof.otaSha256 !== input.ota.sha256 || proof.releaseRecordSha256 !== input.signedRecord.sha256) {
    throw new Error("Final Pixel policy verification names different signed outputs");
  }
  await readObject(input.signedRecord, dir);
  const data = await json(path.join(dir, input.signedRecord.name));
  const checked = string(build.inputDefaultsTargetFilesSha256, sha, "keyboard and gesture input defaults evidence");
  const built = stored(build.targetFiles, pixelObjectPrefix("release", input.id, input.attempt, input.buildAttempt) + "/build/target-files.zip", "target-files.zip");
  if (checked !== built.sha256 || checked !== record(data.inputs).unsignedTargetFilesSha256) {
    throw new Error("Keyboard and gesture input defaults evidence names different target files");
  }
  if (!build.enrollment || !isDeepStrictEqual(build.enrollment, sign.enrollment)) {
    throw new Error("Missing matching protected Pixel fleet enrollment");
  }
  const enrollment = record(build.enrollment);
  string(enrollment.qualificationSha256, sha, "fleet enrollment approval digest");
  const applied = stored(enrollment.receipt, path.posix.join(path.posix.dirname(built.object), "enrollment.json"), "enrollment.json");
  if (applied.bytes > 65536) throw new Error("Oversized Pixel fleet enrollment receipt");
  await readObject(applied, dir);
  const written = await json(path.join(dir, applied.name));
  const channel = await json(path.join(root, "apps/app/aosp/pixel10a-ota-channel.json"));
  const cert = string(channel.otaCertificateSha256, sha, "fleet OTA certificate");
  if (written.schema !== 1 || written.outcome !== "EnrollmentWritten" || written.manifestUrl !== stableOsManifest ||
      written.product !== channel.product || written.device !== channel.device || written.otaCertificateSha256 !== cert ||
      record(data.certificates).releasekey !== cert || !isDeepStrictEqual(written.hosts, stableOsHosts)) {
    throw new Error("Applied Pixel updater enrollment differs from the fleet channel");
  }
  if (!input.systemUpdater) throw new Error("Missing retained system updater from the enrolled signed Pixel");
  if (input.systemUpdater.certificateSha256 !== record(data.certificates).platform) {
    throw new Error("The retained updater has a different platform certificate than the public OS");
  }
  const policies = record(data.macPermissions);
  const names = Object.keys(policies).sort();
  if (proof.policyCount !== names.length || !names.includes("SYSTEM/etc/selinux/plat_mac_permissions.xml") ||
      !names.every(name => /^(?:SYSTEM|PRODUCT|SYSTEM_EXT|VENDOR|ODM)\/(?:[a-z_]+\/)*etc\/selinux\/[\w.-]*mac_permissions\.xml$/.test(name))) {
    throw new Error("Invalid final Pixel policy inventory");
  }
  const ordered = Object.fromEntries(names.map(name => [name, string(policies[name], sha, "signed policy digest")]));
  if (proof.macPermissionsSha256 !== hash(Buffer.from(JSON.stringify(ordered)))) throw new Error("Final Pixel policy digest differs from the signed release record");
}

async function finalize(
  dir: string,
  root: string,
  publication: PixelPublication,
  operation: "check" | "publish" | "readback",
  localOta?: string,
  verifiedParts?: Map<string, readonly File[]>,
) {
  const { pins } = publication;
  const { input, launcher, green, marker, verified, attempt, targetTag, needsOsRelease, source } = await readGreenRelease(dir, root, publication);
  const { apk, avb, image, ota, version } = input;
  if (ota.hostedOnVersioned && ota.tag !== targetTag) {
    throw new Error("Signed OTA URL tag does not match its versioned Pixel release");
  }
  if (operation !== "readback") await stageVerifiedPolicyRecord(dir, root, publication, input);
  let release = green;
  if (needsOsRelease) {
    const found = releaseFor(root, targetTag, source);
    if (found) release = found;
    else if (operation === "check") {
      return { version, source, osCI: pixelSourceCI(source, verified), tag: targetTag, signedOta: ota.sha256 };
    } else {
      if (operation === "readback") throw new Error("The completed versioned Pixel release is missing");
      const posted = api("releases", { tag_name: targetTag, target_commitish: source, name: "Alpha Pixel 10a " + input.buildNumber, draft: true });
      const created = releaseFor(root, targetTag, source);
      if (!created?.draft || created.id !== posted.id) throw new Error("Could not create exact OS release draft");
      release = created;
    }
  }
  if (operation === "readback" && release.draft) throw new Error("The completed versioned Pixel release is no longer public");
  const current = assets(release);
  const oldCI = current.some(a => a.name === bundleName && a.state === "uploaded") ? record(record(smallAsset(current, bundleName).data.pixel).ci) : undefined;
  const osCI = pixelSourceCI(source, verified, oldCI);
  const records = input.signedRecord ? [input.signedRecord] : [];
  const otaAsset: File | undefined = ota.hostedOnVersioned ? { name: ota.assetName, bytes: ota.bytes, sha256: ota.sha256 } : undefined;
  const known = new Map<string, { bytes: number; sha256?: string }>(
    [marker.asset, publicFile(apk), publicFile(avb), ...records, ...(otaAsset ? [otaAsset] : [])].map(f => [f.name, f]),
  );
  if (image.bytes < githubLimit) known.set(image.name, image);
  else for (let offset = 0, i = 1; offset < image.bytes; offset += partBytes, i++) {
    known.set(image.name + ".part" + String(i).padStart(3, "0"), { bytes: Math.min(partBytes, image.bytes - offset) });
  }
  for (const item of current) {
    const fact = known.get(item.name);
    if (!fact && item.name !== bundleName) throw new Error("Unexpected asset in release draft: " + item.name);
    if (item.state === "starter") {
      if (!release.draft) throw new Error("A public release has an unfinished asset");
    } else if (fact && (fact.bytes !== item.bytes || (fact.sha256 !== undefined && fact.sha256 !== item.sha256))) {
      throw new Error("Conflicting release asset: " + item.name);
    }
  }
  if (operation === "check") return { version, source, osCI, tag: release.tag, signedOta: ota.sha256 };
  if (!ota.hostedOnVersioned) {
    await anonymous(ota.tag, { name: ota.assetName, bytes: ota.bytes, sha256: ota.sha256 });
  }
  const needOtaUpload = otaAsset !== undefined && release.draft && !current.some(a => a.name === otaAsset.name && a.state === "uploaded");
  const space = await statfs(dir, { bigint: true });
  const needed = BigInt(apk.bytes + image.bytes + avb.bytes + (input.signedRecord?.bytes ?? 0) +
    Math.min(image.bytes, partBytes) + (needOtaUpload && localOta === undefined ? ota.bytes : 0));
  if (space.bavail * space.bsize < needed) throw new Error("Insufficient space for the signed downloads");
  const downloads: Promise<void>[] = [apk, image, avb, ...(operation === "readback" ? records : [])].map(file => getObject(file, dir));
  if (needOtaUpload && otaAsset !== undefined) {
    downloads.push((async () => {
      if (localOta !== undefined) {
        if (await transfer(createReadStream(localOta), ota.bytes) !== ota.sha256) throw new Error("Local signed OTA differs from the signed receipt");
        await linkOrCopy(localOta, path.join(dir, otaAsset.name));
      } else {
        await getObject({ ...ota, name: otaAsset.name }, dir);
      }
    })());
  }
  await runAll(downloads);
  const parts = await bundleParts(image, dir);
  const index = {
    schema: "alpha-release-bundle/v1", version, launcherSource: launcher, launcherCI: { run: verified.ciRun, attempt: verified.ciAttempt },
    pixel: { ...attempt, source, sdk: pins.sdk, sourceInventorySha256: pins.inventory, ci: osCI, buildNumber: input.buildNumber, fingerprint: input.fingerprint,
      ...(publication.build.inputDefaultsTargetFilesSha256 === undefined ? {} : { inputDefaultsTargetFilesSha256: publication.build.inputDefaultsTargetFilesSha256 }) },
    ...(input.signedRecord ? { signedRecord: publicFile(input.signedRecord) } : {}),
    ...(input.nativeSuite && { nativeSuite: input.nativeSuite }),
    ...(input.systemUpdater && { systemUpdater: input.systemUpdater }),
    apk: publicFile(apk), fastboot: { ...publicFile(image), parts }, avb: publicFile(avb), ota: { url: ota.url, bytes: ota.bytes, sha256: ota.sha256 },
  };
  const out = Buffer.from(JSON.stringify(index, null, 2) + "\n");
  await writeFile(path.join(dir, bundleName), out);
  const expected = [
    marker.asset, publicFile(apk), ...parts, publicFile(avb), ...records.map(publicFile),
    ...(otaAsset ? [otaAsset] : []), { name: bundleName, bytes: out.length, sha256: hash(out) },
  ];
  const refresh = () => {
    const current = releaseFor(root, release.tag, release.target);
    if (current?.id !== release.id) throw new Error("Release identity changed before publication");
    return current;
  };
  const items = assets(release);
  const starters = items.filter(item => item.state === "starter");
  const seen = compareAssets(items.filter(item => item.state === "uploaded"), expected, !release.draft);
  if (starters.some(item => seen.has(item.name) || !expected.some(f => f.name === item.name))) {
    throw new Error("Unexpected unfinished asset outside the verified draft");
  }
  for (const item of starters) {
    if (!release.draft || !refresh().draft) throw new Error("Unexpected unfinished asset outside the verified draft");
    github(["api", "-X", "DELETE", "repos/" + repo + "/releases/assets/" + item.id]);
  }
  if (release.draft) {
    const missing = expected.filter(f => !seen.has(f.name));
    const indexFile = missing.find(f => f.name === bundleName);
    const contentFiles = missing.filter(f => f.name !== bundleName);
    if (contentFiles.length && refresh().draft) {
      await runAll(contentFiles.map(file => uploadAsset(release.id, dir, file)));
    }
    if (indexFile && refresh().draft) {
      await uploadAsset(release.id, dir, indexFile);
    }
    compareAssets(assets(release), expected, true);
  }
  if (release.draft && refresh().draft) {
    const how = parts.length === 1 ? "" : "\nJoin the fastboot parts in order with \x60cat " + image.name + ".part* > " + image.name + "\x60. Verify the complete ZIP against the index before flashing.\n";
    let native = "";
    if (input.nativeSuite) {
      native = "This Pixel image includes Launcher3, Headless Core and 21 native apps. ";
      const suite = releaseFor(root, "suite-v" + version, source);
      if (suite && !suite.draft) {
        const core = assets(suite).find(file => file.name === HEADLESS_CORE_APK_NAME);
        if (core?.state !== "uploaded" || core.sha256 !== input.nativeSuite.headlessCoreSha256) {
          throw new Error("The published Core download differs from the native Pixel release");
        }
        await anonymous(suite.tag, core);
        native += "[Download Headless Core v" + version + "](" + downloadPrefix + suite.tag + "/" + core.name + "). ";
      }
      native += "On native phones, installing the standalone launcher replaces Core.\n\n";
    }
    const body = "Signed Pixel 10a image " + input.buildNumber + ".\n\n" + native +
      "[Standalone launcher v" + version + " for other Android phones](" + downloadPrefix + release.tag + "/" + apk.name + ").\n\n" +
      "Launcher source \x60" + launcher + "\x60. Pixel source \x60" + source + "\x60.\n\n[Signed preserving OTA](" + ota.url + "). " +
      "File sizes, SHA-256 digests and source verification are in \x60" + bundleName + "\x60.\n" + how;
    api("releases/" + release.id, { draft: false, body, make_latest: "false" }, "PATCH");
  }
  const published = releaseFor(root, release.tag, release.target);
  if (!published || published.id !== release.id || published.draft) throw new Error("Expected a published release at the exact target");
  compareAssets(assets(published), expected, true);
  await runAll(expected.map(file => anonymous(published.tag, file)));
  verifiedParts?.set(fastbootPartsKey(image), parts);
  return { tag: published.tag, verified: expected.map(f => f.name), ota: index.ota };
}

const pointerName = "alpha-os-update.json";

function holdHistoricalDownload(root: string, historical: Release) {
  const tag = "pixel-installation-notice-20261211";
  const notice = findChannel(root, tag);
  if (!notice || api("releases/" + notice.id).prerelease !== false || assets(notice).length) {
    throw new Error("Historical Pixel image requires the asset-free installation notice as GitHub Latest");
  }
  const current = api("releases/latest");
  if (current.id === notice.id && current.tag_name === tag) return;
  if (current.id !== historical.id || current.tag_name !== historical.tag) throw new Error("GitHub Latest changed during historical readback");
  api("releases/" + notice.id, { make_latest: "true" }, "PATCH");
  const held = api("releases/latest");
  if (held.id !== notice.id || held.tag_name !== tag || assets(notice).length) throw new Error("Pixel installation notice did not read back");
}

async function markLatestDownload(root: string, dir: string, verifiedParts?: ReadonlyMap<string, readonly File[]>) {
  const query = `query($endCursor: String) {
    repository(owner: "AlphaPhone", name: "alpha") {
      releases(first: 100, after: $endCursor) {
        nodes { databaseId tagName tagCommit { oid } isDraft isPrerelease isLatest }
        pageInfo { hasNextPage endCursor }
      }
    }
  }`;
  const selection = `.data.repository.releases.nodes[] | select(.isDraft == false and .isPrerelease == false)
    | select(.tagName | test("^alpha-v[1-9][0-9]*$")) | . + {version: (.tagName[7:] | tonumber)}`;
  const numbered = githubRows(["api", "graphql", "--paginate", "-f", "query=" + query, "--jq", selection])
    .map(release => ({ release, version: number(release.version, "launcher version") }));
  const item = numbered.sort((a, b) => b.version - a.version)[0]?.release;
  if (!item) throw new Error("No public numbered release");
  const tag = string(item.tagName, /^alpha-v[1-9][0-9]*$/, "numbered release");
  const source = string(record(item.tagCommit).oid, commit, "launcher source");
  const release = releaseFor(root, tag, source);
  if (!release || release.draft || release.id !== item.databaseId) throw new Error("Latest numbered release identity changed");
  const files = assets(release);
  const { data: index, asset: indexAsset } = smallAsset(files, bundleName);
  const { data: marker, asset: markerAsset } = smallAsset(files, sourceName);
  if (index.schema !== "alpha-release-bundle/v1" || marker.schema !== "alpha-release-source/v1" ||
      tag !== "alpha-v" + number(index.version, "bundle version") || index.version !== marker.version ||
      index.launcherSource !== source || marker.sourceSha !== source) throw new Error("Latest numbered release has no matching signed bundle index");
  const indexedFile = (value: unknown): File => {
    const file = record(value);
    return { name: string(file.name, /^[A-Za-z0-9][A-Za-z0-9._-]*$/, "indexed asset name"),
      bytes: number(file.bytes, "indexed asset size"), sha256: string(file.sha256, sha, "indexed asset digest") };
  };
  const parts = record(index.fastboot).parts;
  if (!Array.isArray(parts) || !parts.length) throw new Error("Missing indexed fastboot download");
  const expected = [indexAsset, markerAsset, indexedFile(index.apk), indexedFile(index.avb), ...parts.map(indexedFile)];
  if (index.signedRecord !== undefined) expected.push(indexedFile(index.signedRecord));
  const ota = record(index.ota);
  const archive = otaAssetUrl.exec(string(ota.url, otaAssetUrl, "indexed OTA URL"));
  if (!archive || (archive[1] !== tag && !osChannelTagPattern.test(archive[1]))) throw new Error("Unexpected indexed OTA release");
  const otaFile = indexedFile({ ...ota, name: archive[2] });
  if (archive[1] === tag) expected.push(otaFile);
  else {
    const channel = findChannel(root, archive[1]);
    if (!channel) throw new Error("Missing indexed OTA channel");
    compareAssets(assets(channel).filter(file => file.name === otaFile.name), [otaFile], true);
  }
  compareAssets(files, expected, true);
  const publication = await completedPublication(stablePublicationReceipts(storageToken), otaFile.sha256);
  const input = bundleInputs(publication);
  const pixel = record(index.pixel);
  if (input.version !== index.version || publication.pins.launcher !== source || input.source !== pixel.source ||
      pixel.run !== input.id || pixel.attempt !== input.attempt || pixel.signAttempt !== input.signAttempt ||
      input.ota.url !== ota.url || input.ota.bytes !== otaFile.bytes ||
      !isDeepStrictEqual(index.nativeSuite, input.nativeSuite) ||
      !isDeepStrictEqual(index.systemUpdater, input.systemUpdater) ||
      pixel.inputDefaultsTargetFilesSha256 !== publication.build.inputDefaultsTargetFilesSha256 ||
      !isDeepStrictEqual(index.signedRecord, input.signedRecord && publicFile(input.signedRecord)) ||
      !isDeepStrictEqual([index.fastboot, index.apk, index.avb].map(indexedFile), [input.image, input.apk, input.avb].map(publicFile))) {
    throw new Error("Latest Pixel download differs from its protected stable publication");
  }
  if (!input.systemUpdater) return holdHistoricalDownload(root, release);
  const checked = string(pixel.inputDefaultsTargetFilesSha256, sha, "latest keyboard and gesture input defaults evidence");
  const signed = smallAsset(files, indexedFile(index.signedRecord).name).data;
  if (checked !== record(signed.inputs).unsignedTargetFilesSha256) throw new Error("Latest keyboard and gesture check names different target files");
  const work = await mkdtemp(path.join(dir, "latest-"));
  try {
    await stageVerifiedPolicyRecord(work, root, publication, input);
    let expectedParts = verifiedParts?.get(fastbootPartsKey(input.image));
    if (expectedParts === undefined) {
      if (input.image.bytes >= githubLimit) await getObject(input.image, work);
      expectedParts = await bundleParts(input.image, work);
    }
    if (!isDeepStrictEqual(parts.map(indexedFile), expectedParts)) {
      throw new Error("Latest Pixel factory parts differ from the verified signed image");
    }
  } finally { await rm(work, { recursive: true, force: true }); }
  if (item.isLatest === true && api("releases/latest").id === release.id) return;
  api("releases/" + release.id, { make_latest: "true" }, "PATCH");
  const latest = api("releases/latest");
  if (latest.id !== release.id || latest.tag_name !== tag) throw new Error("GitHub Latest does not identify the newest numbered bundle");
}

function findChannel(root: string, tag: string): Release | undefined {
  const found: unknown = JSON.parse(execFileSync("python3", [path.join(root, "scripts/ci/app_update_producer.py"), "launcher-versioned-release", tag], { encoding: "utf8" }));
  if (found === null) return undefined;
  const release = record(found);
  if (release.tag_name !== tag || release.draft !== false) throw new Error("Expected a public Pixel OS channel");
  return { id: number(release.id, "OS channel release ID"), tag, target: String(release.target_commitish), draft: false };
}

async function channelPointer(root: string, tag = stableTag) {
  const release = findChannel(root, tag);
  const files = release ? assets(release) : [];
  if (!files.some(file => file.name === pointerName)) {
    const url = "https://github.com/" + repo + "/releases/download/" + tag + "/" + pointerName;
    const publicPointer = await fetch(url, { redirect: "manual", signal: AbortSignal.timeout(30_000) });
    await publicPointer.body?.cancel();
    if (publicPointer.status !== 404) throw new Error("Could not confirm absence of the public OS manifest");
    if (release && tag !== stableTag) throw new Error("The existing pilot release has no public manifest to verify");
    return undefined;
  }
  const pointer = smallAsset(files, pointerName);
  if (tag === stableTag && hash(formatManifest(pointer.data)) !== pointer.asset.sha256) throw new Error("Stable manifest bytes differ from the canonical publication");
  await anonymous(tag, pointer.asset);
  return { ota: string(pointer.data.sha256, sha, "OS pointer digest"), manifest: pointer.data };
}

export async function openStable(root: string, source: string) {
  const released = rows("releases?per_page=100", '.[] | select(.draft == false and (.tag_name | test("^alpha-(v[0-9]+$|os-alpha[.])"))) | {id,tag_name}');
  if (released.length) throw new Error("A versioned Pixel release already exists. Reconcile its signed record before stable bootstrap");
  const legacy = await channelPointer(root, "os-pilot");
  const fingerprint = legacy?.manifest.buildFingerprint;
  if (legacy && (typeof fingerprint !== "string" || legacy.manifest.product !== "alpha_stallion_phone" || legacy.manifest.device !== "stallion" ||
    !/^Alpha\/alpha_stallion_phone\/stallion:[^/\s:]+\/[^/\s:]+\/[^/\s:]+:userdebug\/test-keys$/.test(fingerprint))) {
    throw new Error("The previous public OS manifest does not identify the test-key pilot. Reconcile its signed record before stable bootstrap");
  }
  const established = findChannel(root, stableTag);
  if (established) {
    if (assets(established).length) throw new Error("A nonempty stable release prevents a new bootstrap");
    return;
  }
  const refs = rows("git/matching-refs/tags/" + stableTag, '.[] | select(.ref == "refs/tags/os-stable") | {ref}');
  if (refs.length) throw new Error("Existing stable tag without its release");
  const created = api("releases", { tag_name: stableTag, name: "Alpha Pixel 10a OS updates", target_commitish: source, draft: false, make_latest: "false" });
  if (findChannel(root, stableTag)?.id !== created.id) throw new Error("Stable Pixel channel creation did not read back");
}

export type StableRolloutOptions = {
  readonly otaAssetName?: string;
  readonly manifestOut?: string;
  readonly runAppTool?: (script: string, args: string[]) => Buffer | void;
};

export async function stableRollout(
  dir: string,
  root: string,
  incoming: PixelPublication,
  incomingOta: string,
  options: StableRolloutOptions = {},
) {
  const app = path.join(root, "apps/app");
  const appTool = options.runAppTool ?? ((script: string, args: string[]) => execFileSync(process.execPath, [path.join(app, "scripts", script), ...args], {
    cwd: app, stdio: ["ignore", "pipe", "inherit"], maxBuffer: 2 * 1024 * 1024,
  }));
  const otaAssetName = options.otaAssetName;
  if (otaAssetName !== undefined && !osAssetPattern.test(otaAssetName)) {
    throw new Error("Invalid immutable OTA asset name");
  }
  const signedRecord = async (publication: PixelPublication) => {
    const input = bundleInputs(publication);
    if (!isStableOta(input.ota) || !input.signedRecord) throw new Error("Stable publication needs the protected signed Pixel release record");
    const work = await mkdtemp(path.join(dir, "record-"));
    await getObject(input.signedRecord, work);
    const file = path.join(work, input.signedRecord.name);
    const data = await json(file);
    const artifacts = record(data.artifacts);
    const artifact = record(artifacts.ota);
    const inputs = record(data.inputs);
    const built = stored(publication.build.targetFiles, pixelObjectPrefix("release", input.id, input.attempt, input.buildAttempt) + "/build/target-files.zip", "target-files.zip");
    const signed = stored(publication.sign.targetFiles, pixelObjectPrefix("release", input.id, input.attempt, input.signAttempt) + "/sign/signed-target-files.zip", "signed-target-files.zip");
    const build = record(data.build);
    if (inputs.sourceLockSha256 !== publication.pins.inventory || inputs.unsignedTargetFilesSha256 !== built.sha256 ||
      record(artifacts.signedTargetFiles).sha256 !== signed.sha256 || artifact.sha256 !== input.ota.sha256 || artifact.sizeBytes !== input.ota.bytes || artifact.type !== "full" ||
      build.fingerprint !== input.fingerprint || String(build.dateUtc) !== String(publication.manifest.buildTimestamp)) {
      throw new Error("Authenticated release record differs from the stable OTA");
    }
    return file;
  };
  let resolvedIncoming = incoming;
  const verifiedParts = new Map<string, readonly File[]>();
  const prepare = otaAssetName === undefined ? undefined : async (candidate: PixelPublication, prior?: PixelPublication) => {
    const work = await mkdtemp(path.join(dir, "manifest-"));
    try {
      const legacyUrl = downloadPrefix + stableTag + "/" + otaAssetName;
      const incomingSha = string(candidate.manifest.sha256, sha, "OTA digest");
      if (prior && prior.manifest.sha256 === incomingSha && prior.manifest.url === legacyUrl) {
        resolvedIncoming = { ...candidate, manifest: prior.manifest };
        return resolvedIncoming;
      }
      const { targetTag } = await readGreenRelease(work, root, candidate);
      const manifestPath = path.join(work, pointerName);
      appTool("release.ts", ["os-manifest", "--ota", incomingOta, "--asset", otaAssetName, "--tag", stableTag, "--archive-tag", targetTag, "--out", manifestPath]);
      resolvedIncoming = { ...candidate, manifest: await json(manifestPath) };
      if (options.manifestOut !== undefined) {
        await writeFile(options.manifestOut, formatManifest(resolvedIncoming.manifest));
      }
      return resolvedIncoming;
    } finally { await rm(work, { recursive: true, force: true }); }
  };
  const downloads = async (current: PixelPublication, operation: "publish" | "readback", previous?: PixelPublication) => {
    const work = await mkdtemp(path.join(dir, "publish-"));
    try {
      const input = bundleInputs(current);
      const manifestFile = path.join(work, pointerName);
      await writeFile(manifestFile, formatManifest(current.manifest), { flag: "wx" });
      const otaFor = async () => {
        if (input.ota.sha256 === resolvedIncoming.manifest.sha256) return incomingOta;
        const fetched = path.join(work, input.ota.name);
        if (!existsSync(fetched)) await getObject(input.ota, work);
        return fetched;
      };
      const advancePointer = async () => {
        if (operation !== "publish" || (await channelPointer(root))?.ota === input.ota.sha256) return;
        const otaFile = await otaFor();
        const ledger = path.join(work, "os-run.json");
        appTool("release.ts", ["os-publish", "--tag", stableTag, "--expected-pointer", previous ? hash(formatManifest(previous.manifest)) : "genesis",
          "--manifest", manifestFile, "--ota", otaFile, "--run", ledger, "--execute"]);
        if (input.ota.sha256 === resolvedIncoming.manifest.sha256 && existsSync(ledger)) {
          await copyFile(ledger, path.join(path.dirname(incomingOta), "os-run.json"));
        }
      };
      if (input.ota.hostedOnVersioned) {
        const localOta = operation === "publish" && input.ota.sha256 === resolvedIncoming.manifest.sha256 ? incomingOta : undefined;
        await finalize(work, root, current, operation, localOta, verifiedParts);
        await advancePointer();
        appTool("release.ts", ["os-status", "--tag", stableTag, "--manifest", manifestFile]);
        return;
      }
      await advancePointer();
      appTool("release.ts", ["os-status", "--tag", stableTag, "--manifest", manifestFile]);
      await finalize(work, root, current, operation, undefined, verifiedParts);
    } finally { await rm(work, { recursive: true, force: true }); }
  };
  const result = await publishStable(incoming, {
    receipts: stablePublicationReceipts(storageToken), channel: () => channelPointer(root),
    open: () => openStable(root, bundleInputs(resolvedIncoming).source),
    ...(prepare ? { prepare } : {}),
    async admit(current, previous) {
      const work = await mkdtemp(path.join(dir, "preflight-"));
      try {
        await finalize(work, root, current, "check");
        const file = await signedRecord(current);
        appTool("aosp.ts", ["publication-check", "--candidate", file, ...(previous ? ["--prior", await signedRecord(previous)] : [])]);
      } finally { await rm(work, { recursive: true, force: true }); }
    },
    publish: (current, prior) => downloads(current, "publish", prior),
    readback: current => downloads(current, "readback"),
  });
  await markLatestDownload(root, dir, verifiedParts);
  if (options.manifestOut !== undefined) {
    await writeFile(options.manifestOut, formatManifest(resolvedIncoming.manifest));
  }
  return result;
}

export const pixelBundleCommand = defineCommand({
  name: "pixel-bundle", summary: "Verify and publish a signed launcher and Pixel fastboot image",
  usage: "pixel-bundle --manifest FILE (--check-stable-claim PREDECESSOR | --receipts DIRECTORY [--check | --stable-ota FILE [--ota-asset NAME]]) --json", flags: {
    "check-stable-claim": { kind: "string", description: "Verify the protected pending publication before writing the stable pointer" },
    "stable-ota": { kind: "string", description: "Publish the protected Pixel attempt and recover its stable predecessor using this signed OTA" },
    "ota-asset": { kind: "string", description: "Immutable whole-OTA filename to publish on the versioned release and write to --manifest" },
    check: { kind: "boolean", description: "Verify the attributed production receipts before advancing the OTA pointer" },
    receipts: { kind: "string", description: "Directory of the authenticated Pixel attempt receipts and reviewed pins" },
    manifest: { kind: "string", description: "Manifest read back by the protected OS publisher (or output path when --ota-asset is set)" },
  },
  run: async ({ flags, positionals }, ctx) => {
    if (!flags.manifest || positionals.length) throw new Error("Provide the published OS manifest");
    if (flags["check-stable-claim"] !== undefined) {
      if (flags.check || flags.receipts || flags["stable-ota"] || flags["ota-asset"]) throw new Error("The stable claim uses the protected publication ledger");
      const manifestFile = path.resolve(ctx.cwd, flags.manifest);
      const publication = await reservedStablePublication(stablePublicationReceipts(storageToken), await json(manifestFile), flags["check-stable-claim"]);
      if (!(await readFile(manifestFile)).equals(formatManifest(publication.manifest))) throw new Error("Stable manifest bytes differ from the protected reservation");
      const work = await mkdtemp(path.join(tmpdir(), "pixel-stable-claim-"));
      try {
        await stageVerifiedPolicyRecord(work, ctx.rootDir, publication, bundleInputs(publication));
        return { ok: true, data: { sha256: publication.manifest.sha256 } };
      } finally { await rm(work, { recursive: true, force: true }); }
    }
    if (!flags.receipts) throw new Error("Provide the Pixel receipts and published OS manifest");
    if (flags["ota-asset"] && (!flags["stable-ota"] || flags.check)) throw new Error("--ota-asset requires --stable-ota without --check");
    const receipts = path.resolve(ctx.cwd, flags.receipts);
    const manifestPath = path.resolve(ctx.cwd, flags.manifest);
    const dir = await mkdtemp(path.join(receipts, "bundle-"));
    try {
      let initialManifest: Json;
      if (flags["ota-asset"] && flags["stable-ota"]) {
        const asset = string(flags["ota-asset"], osAssetPattern, "OTA asset name");
        const sign = await json(path.join(receipts, "sign-receipt.json"));
        const signedOta = record(sign.ota);
        initialManifest = {
          schema: 1,
          product: "alpha_stallion_phone",
          device: "stallion",
          url: downloadPrefix + stableTag + "/" + asset,
          sha256: string(signedOta.sha256, sha, "OTA digest"),
          sizeBytes: number(signedOta.bytes, "object size"),
          buildFingerprint: string(sign.fingerprint, productionFingerprint, "production fingerprint"),
        };
      } else {
        initialManifest = await json(manifestPath);
      }
      const input = await readPublication(receipts, initialManifest);
      if (!flags["stable-ota"] && !flags.check && isStableOta(bundleInputs(input).ota)) {
        throw new Error("Stable production publication requires --stable-ota and the protected predecessor");
      }
      if (flags["stable-ota"] && flags.check) throw new Error("Choose stable publication or a read-only check");
      return { ok: true, data: flags["stable-ota"]
        ? await stableRollout(dir, ctx.rootDir, input, path.resolve(ctx.cwd, flags["stable-ota"]),
          flags["ota-asset"] ? { otaAssetName: flags["ota-asset"], manifestOut: manifestPath } : {})
        : await finalize(dir, ctx.rootDir, input, flags.check ? "check" : "publish") };
    }
    finally { await rm(dir, { recursive: true, force: true }); }
  },
});
