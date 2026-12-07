import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { realpathSync } from "node:fs";

export type PixelReleaseMapping = {
  readonly keyMap: Readonly<Record<string, string>>;
  readonly apexKeys: Readonly<Record<string, { readonly container: string; readonly payload: string }>>;
};

export type PixelSigningSources = {
  readonly sourceKeys: ReadonlyMap<string, string>;
  readonly moduleSources: ReadonlyMap<string, string>;
  readonly pinnedSources: ReadonlySet<string>;
};

const developmentKeys = {
  testkey: "releasekey",
  devkey: "releasekey",
  platform: "platform",
  shared: "shared",
  media: "media",
  networkstack: "networkstack",
  sdk_sandbox: "sdk_sandbox",
  bluetooth: "bluetooth",
  nfc: "nfc",
};
const developmentSourceKeys = ["build/make/target/product/security", "build/target/product/security"].flatMap((directory) =>
  Object.entries(developmentKeys).map(([source, key]): [string, string] => [`${directory}/${source}`, key]),
);
const apexReleaseKeys = { container: "apex", payload: "apex_payload" };
const signingPathCharacters = /^[A-Za-z0-9._+/-]+$/;
const archivePathCharacters = /^[A-Za-z0-9._+@[\]/-]+$/;

function archiveText(archive: string, option: "-Z1" | "-p", maxBuffer: number, member?: string): string {
  return execFileSync("unzip", member === undefined ? [option, archive] : [option, archive, member], {
    encoding: "utf8", maxBuffer, stdio: ["ignore", "pipe", "pipe"],
  });
}

function relativePath(name: string, allowed: RegExp): boolean {
  return allowed.test(name) && name.split("/").every((part) => part !== "" && part !== "." && part !== "..");
}

export function pixelSigningSources(manifest: unknown): PixelSigningSources {
  if (typeof manifest !== "object" || manifest === null || !("schemaVersion" in manifest) || manifest.schemaVersion !== 1
    || !("keys" in manifest) || !Array.isArray(manifest.keys)) throw new Error("Invalid Pixel key manifest");
  const keys: readonly unknown[] = manifest.keys;
  const sourceKeys = new Map(developmentSourceKeys);
  const moduleSources = new Map<string, string>();
  const pinnedSources = new Set<string>();
  for (const key of keys) {
    if (typeof key !== "object" || key === null) throw new Error("Invalid Pixel key role");
    if (!("apkSources" in key)) continue;
    if (!("kind" in key) || key.kind !== "x509-pk8" || !("name" in key) || typeof key.name !== "string"
      || !/^[a-z][a-z0-9_]*$/.test(key.name) || !Array.isArray(key.apkSources)) throw new Error("Invalid Pixel APK signing role");
    const entries: readonly unknown[] = key.apkSources;
    for (const entry of entries) {
      if (typeof entry !== "object" || entry === null || !("source" in entry) || typeof entry.source !== "string"
        || !relativePath(entry.source, signingPathCharacters) || !("certificateSha256" in entry) || typeof entry.certificateSha256 !== "string"
        || !/^[0-9a-f]{64}$/.test(entry.certificateSha256)) throw new Error("Invalid Pixel APK source certificate");
      if (pinnedSources.has(entry.source)) throw new Error("A Pixel source certificate has multiple signing roles");
      pinnedSources.add(entry.source);
      sourceKeys.set(entry.source, key.name);
      if ("apk" in entry) {
        if (typeof entry.apk !== "string" || !/^[A-Za-z0-9][A-Za-z0-9._+-]*\.apk$/.test(entry.apk) || moduleSources.has(entry.apk)) {
          throw new Error("Invalid or duplicate Pixel module APK");
        }
        moduleSources.set(entry.apk, entry.source);
      }
    }
  }
  if (moduleSources.size === 0) throw new Error("The Pixel key manifest has no module APK policy");
  return { sourceKeys, moduleSources, pinnedSources };
}

function packageRows(archive: string, member: string) {
  const packages = new Map<string, Readonly<Record<string, string>>>();
  for (const line of archiveText(archive, "-p", 2 * 1024 * 1024, member).split(/\r?\n/)) {
    if (line.trim() === "" || line.startsWith("#")) continue;
    const fields = /([A-Za-z_]+)="([^"\r\n]*)"/g;
    const values = [...line.matchAll(fields)].map((match): [string, string] => [match[1] ?? "", match[2] ?? ""]);
    const row = new Map(values);
    const name = row.get("name");
    if (row.size !== values.length || line.replace(fields, "").trim() !== "" ||
        name === undefined || !/^[A-Za-z0-9][A-Za-z0-9._+-]*$/.test(name) || packages.has(name)) {
      throw new Error(`Invalid or duplicate package metadata in ${member}`);
    }
    packages.set(name, Object.fromEntries(row));
  }
  return packages;
}

function ordered<T>(entries: Iterable<readonly [string, T]>): Record<string, T> {
  return Object.fromEntries([...entries].sort(([left], [right]) => left < right ? -1 : left > right ? 1 : 0));
}

function apkKey(name: string, row: Readonly<Record<string, string>>, { sourceKeys, moduleSources }: PixelSigningSources) {
  const { certificate, private_key: privateKey } = row;
  const moduleSource = moduleSources.get(name);
  if (moduleSource !== undefined && certificate !== `${moduleSource}.x509.pem`) throw new Error(`APK ${name} differs from its enrolled module source`);
  if (certificate === "PRESIGNED" && (privateKey === "" || privateKey === "PRESIGNED")) return undefined;
  const source = certificate?.replace(/\.x509\.pem$/, "");
  const key = source === undefined ? undefined : sourceKeys.get(source);
  if (source === undefined || certificate !== `${source}.x509.pem` || privateKey !== `${source}.pk8` || key === undefined) {
    throw new Error(`APK ${name} has an unreviewed source certificate or private-key declaration`);
  }
  return { source, key };
}

function apexKey(name: string, row: Readonly<Record<string, string>>) {
  const fields = [
    [row.public_key, ".avbpubkey"], [row.private_key, ".pem"],
    [row.container_certificate, ".x509.pem"], [row.container_private_key, ".pk8"],
  ] as const;
  if (fields.every(([file]) => file === "PRESIGNED")) return undefined;
  if (!fields.every(([file, suffix]) => file !== undefined && relativePath(file, signingPathCharacters) && file.endsWith(suffix))) {
    throw new Error(`APEX ${name} has invalid or partly presigned key declarations`);
  }
  return apexReleaseKeys;
}

export function pixelReleaseMapping(targetFiles: string, signingSources: PixelSigningSources): PixelReleaseMapping {
  const { moduleSources, pinnedSources } = signingSources;
  const archive = realpathSync(targetFiles);
  const entries = archiveText(archive, "-Z1", 16 * 1024 * 1024).split(/\r?\n/).filter(Boolean);
  const listed = new Set(entries);
  if (listed.size !== entries.length || !entries.every((name) => relativePath(name.replace(/\/$/, ""), archivePathCharacters))) {
    throw new Error("Pixel target-files has duplicate or unsafe ZIP paths");
  }
  const apk = packageRows(archive, "META/apkcerts.txt");
  const apex = listed.has("META/apexkeys.txt") ? packageRows(archive, "META/apexkeys.txt") : new Map<string, Readonly<Record<string, string>>>();
  const keyMap = new Map<string, string>();
  const apexKeys = new Map<string, typeof apexReleaseKeys>();
  const packaged = entries.filter((name) => /\.(apk|apex|capex)$/.test(name));
  if (packaged.length === 0) throw new Error("Pixel target-files contains no APK or APEX packages");
  for (const entry of packaged) {
    const name = entry.slice(entry.lastIndexOf("/") + 1);
    if (name.endsWith(".apk")) {
      const row = apk.get(name);
      if (row === undefined) throw new Error(`APK ${name} is missing target-files metadata`);
      const found = apkKey(name, row, signingSources);
      if (found !== undefined) keyMap.set(found.source, found.key);
    } else {
      const label = apex.has(name) ? name : name.replace(/\.capex$/, ".apex");
      const row = apex.get(label);
      if (row === undefined) throw new Error(`APEX ${name} is missing target-files metadata`);
      const found = apexKey(label, row);
      if (found !== undefined) apexKeys.set(label, found);
    }
  }
  if (apexKeys.size > 0) {
    for (const [name, row] of apk) {
      const devicePartition = ["system", "system_ext", "product", "vendor"].includes(row.partition ?? "");
      const source = row.certificate?.replace(/\.x509\.pem$/, "");
      if (!moduleSources.has(name) && (!devicePartition || source === undefined || !pinnedSources.has(source))) continue;
      const found = apkKey(name, row, signingSources);
      if (found !== undefined) keyMap.set(found.source, found.key);
    }
  }
  return { keyMap: ordered(keyMap), apexKeys: ordered(apexKeys) };
}

export function pixelReleaseMappingSha256(mapping: PixelReleaseMapping): string {
  const apexKeys = Object.entries(mapping.apexKeys).map(([key, { container, payload }]) => [key, { container, payload }] as const);
  return createHash("sha256").update(JSON.stringify({ keyMap: ordered(Object.entries(mapping.keyMap)), apexKeys: ordered(apexKeys) })).digest("hex");
}
