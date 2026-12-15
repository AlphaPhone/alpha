import { createHash } from "node:crypto";
import fs from "node:fs";
import https from "node:https";
import path from "node:path";
import { stableOsHosts, stableOsManifest } from "../pixel-stable.ts";

export type ChannelKind = "launcher" | "os" | "all";

export interface HttpProbe {
  readonly finalUrl: string;
  readonly statusCode: number;
  readonly redirects: number;
  readonly hops: readonly string[];
  readonly contentLength: number | null;
  readonly bytesRead: number;
  readonly sha256: string | null;
  readonly body: Buffer;
}

export interface ChannelCheckReport {
  readonly kind: "launcher" | "os";
  readonly manifestUrl: string;
  readonly ok: boolean;
  readonly errors: readonly string[];
  readonly manifestRedirects: number;
  readonly artifactRedirects: number | null;
  readonly version: string | number | null;
  readonly artifactUrl: string | null;
  readonly expectedBytes: number | null;
  readonly observedBytes: number | null;
  readonly expectedSha256: string | null;
  readonly observedSha256: string | null;
  readonly downloaded: boolean;
}

const HEX64 = /^[0-9a-f]{64}$/;
const MANIFEST_LIMIT = 64 * 1024;
const MAX_LAUNCHER_BYTES = 2 * 1024 * 1024 * 1024;
const MAX_OS_BYTES = 12 * 1024 * 1024 * 1024;
const LAUNCHER_MAX_REDIRECTS = 5;
const OS_MAX_REDIRECTS = 3;
const REQUEST_TIMEOUT_MS = 30_000;

function loadJsonObject(filePath: string): Record<string, unknown> | undefined {
  try {
    const raw = JSON.parse(fs.readFileSync(filePath, "utf8")) as unknown;
    return raw !== null && typeof raw === "object" && !Array.isArray(raw) ? (raw as Record<string, unknown>) : undefined;
  } catch {
    return undefined;
  }
}

function assertAnonymousHttps(rawUrl: string): URL {
  const parsed = URL.parse(rawUrl);
  if (parsed === null || parsed.protocol !== "https:" || parsed.username !== "" || parsed.password !== "") {
    throw new Error(`${rawUrl} is not an anonymous HTTPS URL`);
  }
  return parsed;
}

function singleHttpsRequest(options: {
  readonly url: URL;
  readonly method: "GET" | "HEAD";
  readonly ca?: Buffer | undefined;
  readonly maxBytes: number;
  readonly keepBody: boolean;
  readonly hashBody: boolean;
}): Promise<{
  readonly statusCode: number;
  readonly location: string | null;
  readonly contentLength: number | null;
  readonly bytesRead: number;
  readonly sha256: string | null;
  readonly body: Buffer;
}> {
  return new Promise((resolve, reject) => {
    const req = https.request(
      options.url,
      {
        method: options.method,
        ...(options.ca !== undefined ? { ca: options.ca } : {}),
        headers: { "cache-control": "no-store", "accept-encoding": "identity" },
        timeout: REQUEST_TIMEOUT_MS,
      },
      (res) => {
        const statusCode = res.statusCode ?? 0;
        const location = typeof res.headers.location === "string" ? res.headers.location : null;
        const rawLength = res.headers["content-length"];
        const parsedLength = typeof rawLength === "string" && /^\d+$/.test(rawLength) ? Number(rawLength) : null;
        if (statusCode >= 300 && statusCode < 400 && location !== null) {
          res.resume();
          resolve({ statusCode, location, contentLength: parsedLength, bytesRead: 0, sha256: null, body: Buffer.alloc(0) });
          return;
        }
        if (options.method === "HEAD") {
          res.resume();
          resolve({ statusCode, location, contentLength: parsedLength, bytesRead: 0, sha256: null, body: Buffer.alloc(0) });
          return;
        }
        const chunks: Buffer[] = [];
        const hash = options.hashBody ? createHash("sha256") : undefined;
        let bytesRead = 0;
        let settled = false;
        res.on("data", (chunk: Buffer) => {
          if (settled) return;
          bytesRead += chunk.length;
          if (bytesRead > options.maxBytes) {
            settled = true;
            req.destroy();
            reject(new Error(`${options.url.href} exceeded byte bound ${options.maxBytes}`));
            return;
          }
          hash?.update(chunk);
          if (options.keepBody) chunks.push(chunk);
        });
        res.on("end", () => {
          if (settled) return;
          settled = true;
          resolve({
            statusCode,
            location,
            contentLength: parsedLength,
            bytesRead,
            sha256: hash ? hash.digest("hex") : null,
            body: options.keepBody ? Buffer.concat(chunks) : Buffer.alloc(0),
          });
        });
        res.on("error", (err) => {
          if (!settled) {
            settled = true;
            reject(err);
          }
        });
      },
    );
    req.on("timeout", () => {
      req.destroy(new Error(`Request timed out for ${options.url.href}`));
    });
    req.on("error", reject);
    req.end();
  });
}

/** Performs an anonymous HTTPS fetch following redirects manually up to `maxRedirects`. */
export async function anonymousHttpsFetch(options: {
  readonly url: string;
  readonly method: "GET" | "HEAD";
  readonly maxRedirects: number;
  readonly maxBytes: number;
  readonly keepBody: boolean;
  readonly hashBody: boolean;
  readonly allowedHosts?: ReadonlySet<string> | undefined;
  readonly ca?: Buffer | undefined;
}): Promise<HttpProbe> {
  let current = assertAnonymousHttps(options.url);
  const hops: string[] = [current.href];
  for (let redirects = 0; redirects <= options.maxRedirects; redirects++) {
    if (options.allowedHosts && !options.allowedHosts.has(current.hostname.toLowerCase())) {
      throw new Error(`Host ${current.hostname} is outside the allowed channel host set`);
    }
    const response = await singleHttpsRequest({
      url: current,
      method: options.method,
      ca: options.ca,
      maxBytes: options.maxBytes,
      keepBody: options.keepBody,
      hashBody: options.hashBody,
    });
    if (response.statusCode >= 300 && response.statusCode < 400 && response.location !== null) {
      if (redirects === options.maxRedirects) {
        throw new Error(`${options.url} exceeded redirect limit ${options.maxRedirects}`);
      }
      current = assertAnonymousHttps(new URL(response.location, current).href);
      hops.push(current.href);
      continue;
    }
    if (response.statusCode < 200 || response.statusCode >= 300) {
      throw new Error(`${current.href} answered HTTP ${response.statusCode}`);
    }
    return {
      finalUrl: current.href,
      statusCode: response.statusCode,
      redirects,
      hops,
      contentLength: response.contentLength,
      bytesRead: response.bytesRead,
      sha256: response.sha256,
      body: response.body,
    };
  }
  throw new Error(`${options.url} exceeded redirect limit ${options.maxRedirects}`);
}

export interface LauncherRow {
  readonly schema: "alpha-update/v1";
  readonly versionCode: number;
  readonly versionName?: string;
  readonly notes?: string;
  readonly variant: string;
  readonly signerSha256: string;
  readonly apkUrl: string;
  readonly sha256: string;
  readonly sizeBytes: number;
}

function isLauncherRow(value: unknown): value is LauncherRow {
  if (typeof value !== "object" || value === null || Array.isArray(value)) return false;
  const row = value as Record<string, unknown>;
  return row.schema === "alpha-update/v1"
    && typeof row.versionCode === "number" && Number.isSafeInteger(row.versionCode) && row.versionCode > 0
    && typeof row.variant === "string"
    && typeof row.signerSha256 === "string" && HEX64.test(row.signerSha256)
    && typeof row.apkUrl === "string" && row.apkUrl.length > 0 && row.apkUrl.length <= 2048
    && typeof row.sha256 === "string" && HEX64.test(row.sha256)
    && typeof row.sizeBytes === "number" && Number.isSafeInteger(row.sizeBytes) && row.sizeBytes > 0 && row.sizeBytes <= MAX_LAUNCHER_BYTES;
}

/** The releases of a launcher manifest, one per variant and signing root, or why the manifest is not complete. */
export function launcherReleases(raw: unknown): { readonly rows?: readonly LauncherRow[]; readonly error?: string } {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) {
    return { error: "Launcher manifest is not a JSON object" };
  }
  const obj = raw as Record<string, unknown>;
  const candidates: unknown[] = obj.schema === "alpha-update/index-v1" && Array.isArray(obj.releases)
    ? obj.releases
    : [raw];
  if (candidates.length === 0 || candidates.length > 16) {
    return { error: `Launcher manifest must list 1..16 releases, found ${candidates.length}` };
  }
  const rows: LauncherRow[] = [];
  const seenKinds = new Set<string>();
  for (const item of candidates) {
    if (!isLauncherRow(item)) return { error: "Launcher manifest contains a malformed release entry" };
    const key = `${item.variant}:${item.signerSha256}`;
    if (seenKinds.has(key)) return { error: `Launcher manifest repeats variant/signer entry ${key}` };
    seenKinds.add(key);
    rows.push(item);
  }
  return { rows };
}

function selectLauncherRelease(raw: unknown, expectedSigner: string | undefined): { readonly row?: LauncherRow; readonly error?: string } {
  const { rows, error } = launcherReleases(raw);
  if (rows === undefined) return { error: error ?? "Invalid launcher manifest" };
  const match = rows.find((row) => row.variant === "launcher" && (expectedSigner === undefined || row.signerSha256 === expectedSigner));
  if (!match) {
    return { error: `No launcher release found matching enrolled signer ${expectedSigner ?? "(any)"}` };
  }
  if (match.versionName !== undefined && (match.versionName.length < 1 || match.versionName.length > 64)) {
    return { error: "versionName must be 1..64 characters" };
  }
  if (match.notes !== undefined && match.notes.length > 500) {
    return { error: "notes must be at most 500 characters" };
  }
  return { row: match };
}

function channelFailure(
  kind: "launcher" | "os",
  manifestUrl: string,
  download: boolean,
  errors: readonly string[],
  manifestRedirects = 0,
  partial?: {
    readonly version?: number | null;
    readonly artifactUrl?: string | null;
    readonly expectedBytes?: number | null;
    readonly expectedSha256?: string | null;
  },
): ChannelCheckReport {
  return {
    kind,
    manifestUrl,
    ok: false,
    errors,
    manifestRedirects,
    artifactRedirects: null,
    version: partial?.version ?? null,
    artifactUrl: partial?.artifactUrl ?? null,
    expectedBytes: partial?.expectedBytes ?? null,
    observedBytes: null,
    expectedSha256: partial?.expectedSha256 ?? null,
    observedSha256: null,
    downloaded: download,
  };
}

async function fetchManifestJson(options: {
  readonly kind: "launcher" | "os";
  readonly manifestUrl: string;
  readonly maxRedirects: number;
  readonly download: boolean;
  readonly allowedHosts?: ReadonlySet<string> | undefined;
  readonly ca?: Buffer | undefined;
}): Promise<{ readonly ok: true; readonly parsed: unknown; readonly redirects: number } | { readonly ok: false; readonly report: ChannelCheckReport }> {
  let probe: HttpProbe;
  try {
    probe = await anonymousHttpsFetch({
      url: options.manifestUrl,
      method: "GET",
      maxRedirects: options.maxRedirects,
      maxBytes: MANIFEST_LIMIT,
      keepBody: true,
      hashBody: true,
      allowedHosts: options.allowedHosts,
      ca: options.ca,
    });
  } catch (error: unknown) {
    return { ok: false, report: channelFailure(options.kind, options.manifestUrl, options.download, [error instanceof Error ? error.message : String(error)]) };
  }
  try {
    return { ok: true, parsed: JSON.parse(probe.body.toString("utf8")) as unknown, redirects: probe.redirects };
  } catch {
    return { ok: false, report: channelFailure(options.kind, options.manifestUrl, options.download, [`${options.kind} manifest is not valid JSON`], probe.redirects) };
  }
}

async function verifyArtifact(options: {
  readonly kind: "launcher" | "os";
  readonly label: string;
  readonly manifestUrl: string;
  readonly manifestRedirects: number;
  readonly version: number;
  readonly artifactUrl: string;
  readonly expectedBytes: number;
  readonly expectedSha256: string;
  readonly maxRedirects: number;
  readonly maxBytes: number;
  readonly download: boolean;
  readonly allowedHosts?: ReadonlySet<string> | undefined;
  readonly ca?: Buffer | undefined;
}): Promise<ChannelCheckReport> {
  const errors: string[] = [];
  try {
    const probe = await anonymousHttpsFetch({
      url: options.artifactUrl,
      method: options.download ? "GET" : "HEAD",
      maxRedirects: options.maxRedirects,
      maxBytes: options.maxBytes,
      keepBody: false,
      hashBody: options.download,
      allowedHosts: options.allowedHosts,
      ca: options.ca,
    });
    const observedBytes = options.download ? probe.bytesRead : probe.contentLength;
    if (!options.download && observedBytes === null) {
      errors.push(`${options.label} HEAD response omitted Content-Length; rerun with --download to verify size`);
    } else if (observedBytes !== null && observedBytes !== options.expectedBytes) {
      errors.push(`${options.label} size mismatch: expected ${options.expectedBytes}, observed ${observedBytes}`);
    }
    if (options.download && probe.sha256 !== options.expectedSha256) {
      errors.push(`${options.label} SHA-256 mismatch: expected ${options.expectedSha256}, observed ${String(probe.sha256)}`);
    }
    return {
      kind: options.kind,
      manifestUrl: options.manifestUrl,
      ok: errors.length === 0,
      errors,
      manifestRedirects: options.manifestRedirects,
      artifactRedirects: probe.redirects,
      version: options.version,
      artifactUrl: options.artifactUrl,
      expectedBytes: options.expectedBytes,
      observedBytes,
      expectedSha256: options.expectedSha256,
      observedSha256: probe.sha256,
      downloaded: options.download,
    };
  } catch (error: unknown) {
    errors.push(error instanceof Error ? error.message : String(error));
    return channelFailure(options.kind, options.manifestUrl, options.download, errors, options.manifestRedirects, {
      version: options.version,
      artifactUrl: options.artifactUrl,
      expectedBytes: options.expectedBytes,
      expectedSha256: options.expectedSha256,
    });
  }
}

async function verifyLauncherChannel(options: {
  readonly rootDir: string;
  readonly manifestUrl: string;
  readonly download: boolean;
  readonly ca?: Buffer | undefined;
}): Promise<ChannelCheckReport> {
  const signerDoc = loadJsonObject(path.join(options.rootDir, "apps/app/aosp/signing/release-signer.json"));
  const expectedSigner = typeof signerDoc?.signerSha256 === "string" ? signerDoc.signerSha256 : undefined;
  const loaded = await fetchManifestJson({
    kind: "launcher",
    manifestUrl: options.manifestUrl,
    maxRedirects: LAUNCHER_MAX_REDIRECTS,
    download: options.download,
    ca: options.ca,
  });
  if (!loaded.ok) return loaded.report;
  const selected = selectLauncherRelease(loaded.parsed, expectedSigner);
  if (!selected.row) {
    return channelFailure("launcher", options.manifestUrl, options.download, [selected.error ?? "Invalid launcher manifest"], loaded.redirects);
  }
  const row = selected.row;
  return verifyArtifact({
    kind: "launcher",
    label: "APK",
    manifestUrl: options.manifestUrl,
    manifestRedirects: loaded.redirects,
    version: row.versionCode,
    artifactUrl: row.apkUrl,
    expectedBytes: row.sizeBytes,
    expectedSha256: row.sha256,
    maxRedirects: LAUNCHER_MAX_REDIRECTS,
    maxBytes: MAX_LAUNCHER_BYTES,
    download: options.download,
    ca: options.ca,
  });
}

async function verifyOsChannel(options: {
  readonly rootDir: string;
  readonly manifestUrl: string;
  readonly download: boolean;
  readonly ca?: Buffer | undefined;
}): Promise<ChannelCheckReport> {
  const errors: string[] = [];
  const enrollment = loadJsonObject(path.join(options.rootDir, "apps/app/aosp/pilot-system-update-enrollment.json"));
  const expectedProduct = typeof enrollment?.product === "string" ? enrollment.product : "alpha_stallion_phone";
  const expectedDevice = typeof enrollment?.device === "string" ? enrollment.device : "stallion";
  const stable = options.manifestUrl === stableOsManifest;
  const rawHosts = stable ? stableOsHosts : Array.isArray(enrollment?.hosts) ? enrollment.hosts.filter((h): h is string => typeof h === "string") : [];
  const allowedHosts = (stable || options.ca === undefined) && rawHosts.length > 0
    ? new Set(rawHosts.map((host) => host.toLowerCase()))
    : undefined;
  const loaded = await fetchManifestJson({
    kind: "os",
    manifestUrl: options.manifestUrl,
    maxRedirects: OS_MAX_REDIRECTS,
    download: options.download,
    allowedHosts,
    ca: options.ca,
  });
  if (!loaded.ok) return loaded.report;
  if (typeof loaded.parsed !== "object" || loaded.parsed === null || Array.isArray(loaded.parsed)) {
    return channelFailure("os", options.manifestUrl, options.download, ["OS manifest is not a JSON object"], loaded.redirects);
  }
  const obj = loaded.parsed as Record<string, unknown>;
  if (obj.schema !== 1) errors.push(`Expected schema=1, got ${String(obj.schema)}`);
  if (obj.product !== expectedProduct) errors.push(`Expected product=${expectedProduct}, got ${String(obj.product)}`);
  if (obj.device !== expectedDevice) errors.push(`Expected device=${expectedDevice}, got ${String(obj.device)}`);
  const url = typeof obj.url === "string" ? obj.url : "";
  const sha256 = typeof obj.sha256 === "string" ? obj.sha256 : "";
  const sizeBytes = typeof obj.sizeBytes === "number" && Number.isSafeInteger(obj.sizeBytes) ? obj.sizeBytes : 0;
  const fingerprint = typeof obj.buildFingerprint === "string" ? obj.buildFingerprint : "";
  const timestamp = typeof obj.buildTimestamp === "number" && Number.isSafeInteger(obj.buildTimestamp) ? obj.buildTimestamp : 0;
  if (!HEX64.test(sha256)) errors.push("OS manifest sha256 is invalid");
  if (sizeBytes <= 0 || sizeBytes > MAX_OS_BYTES) errors.push("OS manifest sizeBytes is out of range");
  if (fingerprint.length === 0 || fingerprint.length > 4096) errors.push("OS manifest buildFingerprint is invalid");
  if (timestamp <= 0) errors.push("OS manifest buildTimestamp is invalid");
  if (url.length === 0) errors.push("OS manifest url is missing");
  if (errors.length > 0) {
    return channelFailure("os", options.manifestUrl, options.download, errors, loaded.redirects, {
      version: timestamp > 0 ? timestamp : null,
      artifactUrl: url || null,
      expectedBytes: sizeBytes > 0 ? sizeBytes : null,
      expectedSha256: HEX64.test(sha256) ? sha256 : null,
    });
  }
  return verifyArtifact({
    kind: "os",
    label: "OS archive",
    manifestUrl: options.manifestUrl,
    manifestRedirects: loaded.redirects,
    version: timestamp,
    artifactUrl: url,
    expectedBytes: sizeBytes,
    expectedSha256: sha256,
    maxRedirects: OS_MAX_REDIRECTS,
    maxBytes: MAX_OS_BYTES,
    download: options.download,
    allowedHosts,
    ca: options.ca,
  });
}

/** Core and launcher share their application id and signing root. Only the manifest pinned into an APK applies. */
export const coreManifestUrl = "https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute-core/alpha-update-stable.json";
export const coreManifestPin = `sha256:${createHash("sha256").update(coreManifestUrl).digest("hex")}`;
export const launcherManifestUrl = "https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-update-stable.json";

/** Selects the existing pilot only for a handset that is enrolled in that channel. */
export function osManifestUrl(rootDir: string, installed?: string | null): string {
  const enrollment = loadJsonObject(path.join(rootDir, "apps/app/aosp/pilot-system-update-enrollment.json"));
  return typeof installed === "string" && installed === enrollment?.manifestUrl ? installed : stableOsManifest;
}

/** Reads a channel's manifest anonymously, as a phone does, and returns its JSON or why it could not be read. */
export async function readChannelManifest(kind: "launcher" | "os", manifestUrl: string): Promise<{ readonly parsed?: unknown; readonly error?: string }> {
  const loaded = await fetchManifestJson({ kind, manifestUrl, maxRedirects: kind === "launcher" ? LAUNCHER_MAX_REDIRECTS : OS_MAX_REDIRECTS, download: false });
  return loaded.ok ? { parsed: loaded.parsed } : { error: loaded.report.errors.join("; ") };
}

/** Verifies launcher and/or AOSP OS OTA channels anonymously over HTTPS as a phone does. */
export async function runVerifyChannel(options: {
  readonly rootDir: string;
  readonly kind: ChannelKind;
  readonly manifestUrlOverride?: string | undefined;
  readonly download: boolean;
  readonly caCertPath?: string | undefined;
}): Promise<{ readonly ok: boolean; readonly reports: readonly ChannelCheckReport[] }> {
  const ca = options.caCertPath !== undefined ? fs.readFileSync(options.caCertPath) : undefined;
  const reports: ChannelCheckReport[] = [];
  if (options.kind === "launcher" || options.kind === "all") {
    reports.push(await verifyLauncherChannel({
      rootDir: options.rootDir,
      manifestUrl: options.kind === "launcher" && options.manifestUrlOverride ? options.manifestUrlOverride : launcherManifestUrl,
      download: options.download,
      ca,
    }));
  }
  if (options.kind === "os" || options.kind === "all") {
    reports.push(await verifyOsChannel({
      rootDir: options.rootDir,
      manifestUrl: options.kind === "os" && options.manifestUrlOverride ? options.manifestUrlOverride : osManifestUrl(options.rootDir),
      download: options.download,
      ca,
    }));
  }
  return { ok: reports.every((report) => report.ok), reports };
}
