// spec/release/os.md, "Story: Publish a signed OS update"
import { createHash } from "node:crypto";
import { isDeepStrictEqual } from "node:util";

export const stableOsTag = "os-stable";
export const stableOsManifest = "https://github.com/AlphaPhone/alpha/releases/download/" + stableOsTag + "/alpha-os-update.json";
export const stableOsHosts: readonly string[] = ["github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"];

/** Awaits every concurrent task before throwing the first rejection, so child processes and streams finish before cleanup. */
export async function runAll<T>(tasks: readonly Promise<T>[]): Promise<T[]> {
  const results = await Promise.allSettled(tasks);
  const failed = results.find((result): result is PromiseRejectedResult => result.status === "rejected");
  if (failed) throw failed.reason;
  return results.map((result) => (result as PromiseFulfilledResult<T>).value);
}

export function pixelObjectPrefix(purpose: "release" | "qualification", run: string, attempt: string, jobAttempt: string): string {
  const root = purpose === "qualification" ? "pixel-qualification" : "pixel-builds";
  return jobAttempt === attempt ? `${root}/${run}/${attempt}` : `${root}/${run}/${attempt}/${jobAttempt}`;
}

export function pixelOtaAttemptKey(run: string, attempt: string, signAttempt: string): string {
  const scope = signAttempt === attempt ? `${run}:${attempt}` : `${run}:${attempt}:${signAttempt}`;
  return createHash("sha256").update(scope).digest("hex").slice(0, 32);
}

const versionedLauncherTag = /^alpha-v([1-9][0-9]{0,9})$/;
const versionedOsBuildTag = /^alpha-os-alpha\.[1-9][0-9]{0,24}\.[1-9][0-9]{0,24}$/;

/** Whether `tag` names a versioned Pixel release (`alpha-v<version>` or `alpha-os-alpha.<run>.<attempt>`). */
export function isVersionedPixelTag(tag: string): boolean {
  const launcher = versionedLauncherTag.exec(tag);
  if (launcher !== null) return Number(launcher[1]) <= 2_100_000_000;
  return versionedOsBuildTag.test(tag);
}

export type PixelPublication = {
  readonly manifest: Readonly<Record<string, unknown>>;
  readonly pins: Readonly<Record<string, unknown>>;
  readonly delivery: Readonly<Record<string, unknown>>;
  readonly build: Readonly<Record<string, unknown>>;
  readonly sign: Readonly<Record<string, unknown>>;
  readonly suite?: Readonly<Record<string, unknown>>;
};

type Claim = { readonly schema: 1; readonly parent: string; readonly publication: PixelPublication };
type Pointer = { readonly ota: string; readonly manifest: Readonly<Record<string, unknown>> };
type Receipts = {
  readonly read: (name: string) => Promise<unknown>;
  readonly create: (name: string, value: unknown) => Promise<void>;
};
type Port = {
  readonly receipts: Receipts;
  readonly channel: () => Promise<Pointer | undefined>;
  readonly open: () => Promise<void>;
  readonly prepare?: (incoming: PixelPublication, prior?: PixelPublication) => Promise<PixelPublication>;
  readonly admit: (current: PixelPublication, prior?: PixelPublication) => Promise<void>;
  readonly publish: (current: PixelPublication, observed?: PixelPublication) => Promise<void>;
  readonly readback: (current: PixelPublication) => Promise<void>;
};

const digest = /^[0-9a-f]{64}$/;
const genesis = "genesis";
const mismatch = () => new Error("The stable Pixel pointer differs from its protected publication history");

function object(value: unknown): Record<string, unknown> {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw mismatch();
  return value as Record<string, unknown>;
}

function ota(current: PixelPublication) {
  const value = current.manifest.sha256;
  if (typeof value !== "string" || !digest.test(value)) throw mismatch();
  return value;
}

function claimFor(value: unknown, parent: string): Claim {
  const raw = object(value);
  if (raw.schema !== 1 || raw.parent !== parent || (parent !== genesis && !digest.test(parent))) throw mismatch();
  const receipt = object(raw.publication);
  const publication = { pins: object(receipt.pins), delivery: object(receipt.delivery), build: object(receipt.build),
    sign: object(receipt.sign), ...(receipt.suite === undefined ? {} : { suite: object(receipt.suite) }), manifest: object(receipt.manifest) };
  if (ota(publication) === parent) throw mismatch();
  return { schema: 1, parent, publication };
}

function link(value: unknown) {
  const { parent } = object(value);
  if (typeof parent !== "string" || (parent !== genesis && !digest.test(parent))) throw mismatch();
  return parent;
}

/** Reads the protected receipts for an already published stable OTA. */
export async function completedPublication(receipts: Pick<Receipts, "read">, sha: string) {
  const parent = link(await receipts.read("parent/" + sha));
  const claim = claimFor(await receipts.read("next/" + parent), parent);
  if (ota(claim.publication) !== sha || link(await receipts.read("published/" + sha)) !== parent) throw mismatch();
  return claim.publication;
}

/** The manifest encoding whose digest identifies the pointer that was observed on GitHub. */
export const formatManifest = (manifest: Readonly<Record<string, unknown>>) => Buffer.from(JSON.stringify(manifest, null, 2) + "\n");

/** Resolves only the armed, incomplete publication for the exact requested stable pointer change. */
export async function reservedStablePublication(receipts: Pick<Receipts, "read">, manifest: PixelPublication["manifest"], expectedPointer: string) {
  const target = manifest.sha256;
  if (typeof target !== "string" || !digest.test(target) || (expectedPointer !== genesis && !digest.test(expectedPointer))) throw mismatch();
  const parent = link(await receipts.read("parent/" + target));
  const claim = claimFor(await receipts.read("next/" + parent), parent);
  if (!isDeepStrictEqual(claim.publication.manifest, manifest) || await receipts.read("published/" + target) !== undefined) throw mismatch();
  if (parent === genesis) {
    if (expectedPointer !== genesis) throw mismatch();
  } else {
    const predecessor = await completedPublication(receipts, parent);
    if (expectedPointer !== genesis && expectedPointer !== createHash("sha256").update(formatManifest(predecessor.manifest)).digest("hex")) throw mismatch();
  }
  return claim.publication;
}

/** Completes a reserved rollout, including downloaded assets, before another green build may take its place. */
export async function publishStable(incoming: PixelPublication, port: Port) {
  const { receipts } = port;
  const readNext = async (parent: string) => {
    const value = await receipts.read("next/" + parent);
    return value === undefined ? undefined : claimFor(value, parent);
  };
  const completed = async (claim: Claim) => {
    const value = await receipts.read("published/" + ota(claim.publication));
    if (value === undefined) return false;
    if (link(value) !== claim.parent) throw mismatch();
    return true;
  };
  let verified: string | undefined;
  const finish = async (claim: Claim, prior?: PixelPublication, admitted = false) => {
    const target = ota(claim.publication);
    if (!admitted) await port.admit(claim.publication, prior);
    const before = await port.channel();
    const armed = await receipts.read("parent/" + target);
    if (armed !== undefined && link(armed) !== claim.parent) throw mismatch();
    if (before) {
      const expected = before.ota === target ? claim.publication : prior;
      if (!isDeepStrictEqual(before.manifest, expected?.manifest)) throw mismatch();
    } else if (prior && armed === undefined) {
      throw mismatch();
    }
    await receipts.create("parent/" + target, { parent: claim.parent });
    await port.publish(claim.publication, before ? prior : undefined);
    const live = await port.channel();
    if (live?.ota !== target || !isDeepStrictEqual(live.manifest, claim.publication.manifest)) throw mismatch();
    await receipts.create("published/" + target, { parent: claim.parent });
    verified = target;
  };
  let live = await port.channel();
  let current: PixelPublication | undefined;
  if (live) {
    const parent = link(await receipts.read("parent/" + live.ota));
    const claim = await readNext(parent);
    if (!claim || ota(claim.publication) !== live.ota || !isDeepStrictEqual(claim.publication.manifest, live.manifest)) throw mismatch();
    if (!await completed(claim)) await finish(claim, parent === genesis ? undefined : await completedPublication(receipts, parent));
    current = claim.publication;
  }
  let parent = current ? ota(current) : genesis;
  let pending = await readNext(parent);
  if (!live) {
    const visited = new Set<string>();
    while (pending && await completed(pending)) {
      if (visited.has(parent)) throw mismatch();
      visited.add(parent);
      current = pending.publication;
      parent = ota(current);
      pending = await readNext(parent);
    }
    if (current && !pending) throw mismatch();
  }
  if (pending) {
    if (await completed(pending)) throw mismatch();
    await finish(pending, current);
    current = pending.publication;
    parent = ota(current);
  }
  const candidate = port.prepare ? await port.prepare(incoming, current) : incoming;
  if (current && parent === ota(candidate)) {
    if (!isDeepStrictEqual(current, candidate)) throw mismatch();
    if (verified !== parent) await port.readback(current);
    return { sha256: parent };
  }
  await port.admit(candidate, current);
  if (!current) await port.open();
  live = await port.channel();
  if (current ? !isDeepStrictEqual(live?.manifest, current.manifest) : live !== undefined) throw mismatch();
  const next: Claim = { schema: 1, parent, publication: candidate };
  await receipts.create("next/" + parent, next);
  await finish(next, current, true);
  return { sha256: ota(candidate) };
}

const bucket = "alpha-aosp-lab-20261024-private-apks";
const prefix = "pixel-stable-publications/v1/";
const base = "https://storage.googleapis.com";
const maxBytes = 131072;

/** Append-only records. Only a definitive missing object means the channel has no predecessor. */
export function stablePublicationReceipts(token: () => string): Receipts {
  const headers = () => ({ authorization: "Bearer " + token() });
  const read = async (name: string) => {
    const url = base + "/storage/v1/b/" + bucket + "/o/" + encodeURIComponent(prefix + name + ".json") + "?alt=media";
    const response = await fetch(url, { headers: headers(), redirect: "error", signal: AbortSignal.timeout(30000) });
    if (response.status === 404) return undefined;
    if (!response.ok || !response.body) throw new Error("Could not read protected stable history (" + response.status + ")");
    const chunks: Uint8Array[] = [];
    let length = 0;
    for await (const chunk of response.body) {
      length += chunk.length;
      if (length > maxBytes) throw mismatch();
      chunks.push(chunk);
    }
    return JSON.parse(Buffer.concat(chunks).toString("utf8")) as unknown;
  };
  return { read, async create(name, value) {
    const existing = await read(name);
    if (existing !== undefined) {
      if (!isDeepStrictEqual(existing, value)) throw new Error("Another Pixel release owns this stable publication reservation");
      return;
    }
    const url = new URL(base + "/upload/storage/v1/b/" + bucket + "/o");
    url.search = new URLSearchParams({ uploadType: "media", name: prefix + name + ".json", ifGenerationMatch: "0" }).toString();
    const body = JSON.stringify(value);
    if (Buffer.byteLength(body) > maxBytes) throw mismatch();
    const response = await fetch(url, { method: "POST", headers: { ...headers(), "content-type": "application/json" }, body,
      redirect: "error", signal: AbortSignal.timeout(30000) });
    await response.body?.cancel();
    if (!response.ok && response.status !== 403 && response.status !== 412) throw new Error("Could not reserve protected stable history (" + response.status + ")");
    const saved = await read(name);
    if (saved === undefined) throw new Error("Could not reserve protected stable history (" + response.status + ")");
    if (!isDeepStrictEqual(saved, value)) throw new Error("Another Pixel release owns this stable publication reservation");
  } };
}
