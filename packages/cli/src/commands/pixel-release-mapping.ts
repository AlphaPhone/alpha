import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { realpathSync } from "node:fs";

import keyManifest from "../../../../apps/app/aosp/signing/alpha-key-manifest.json" with { type: "json" };

export type PixelReleaseMapping = {
  readonly keyMap: Readonly<Record<string, string>>;
  readonly apexKeys: Readonly<Record<string, { readonly container: string; readonly payload: string }>>;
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
const sourceKeys = new Map<string, string>(["build/make/target/product/security", "build/target/product/security"].flatMap((directory) =>
  Object.entries(developmentKeys).map(([source, key]): [string, string] => [`${directory}/${source}`, key]),
));
const enrolledSources = keyManifest.keys.flatMap((key) =>
  (key.apkSources ?? []).map((input) => ({ ...input, key: key.name })));
const moduleSources = new Map(enrolledSources.flatMap((input) =>
  "apk" in input && typeof input.apk === "string" ? [[input.apk, input.source] as const] : []));
const pinnedSources = new Set(enrolledSources.map((input) => input.source));
if (pinnedSources.size !== enrolledSources.length) throw new Error("A Pixel source certificate has multiple signing roles");
for (const { source, key } of enrolledSources) sourceKeys.set(source, key);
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

function apkKey(name: string, row: Readonly<Record<string, string>>) {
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

export function pixelReleaseMapping(targetFiles: string): PixelReleaseMapping {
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
      const found = apkKey(name, row);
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
      if (row.partition !== "system" && row.partition !== "system_ext" && row.partition !== "product" && row.partition !== "vendor") continue;
      const source = row.certificate?.replace(/\.x509\.pem$/, "");
      if (!moduleSources.has(name) && (source === undefined || !pinnedSources.has(source))) continue;
      const found = apkKey(name, row);
      if (found !== undefined) keyMap.set(found.source, found.key);
    }
  }
  return { keyMap: ordered(keyMap), apexKeys: ordered(apexKeys) };
}

export function pixelReleaseMappingSha256(mapping: PixelReleaseMapping): string {
  const apexKeys = Object.entries(mapping.apexKeys).map(([key, { container, payload }]) => [key, { container, payload }] as const);
  return createHash("sha256").update(JSON.stringify({ keyMap: ordered(Object.entries(mapping.keyMap)), apexKeys: ordered(apexKeys) })).digest("hex");
}
