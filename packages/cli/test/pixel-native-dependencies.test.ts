import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { nativeDependencies, stageNativeDependencies, verifyNativeDependencies } from "../src/commands/pixel-native-dependencies.ts";
import { pixelSigningSources } from "../src/commands/pixel-release-mapping.ts";

const source = "build/make/target/product/security/gmscompat_lib";
const role = "test_gmscompat_lib";
const sourcePin = "a".repeat(64);
const releasePin = "b".repeat(64);
const mapping = { keyMap: { [source]: role }, apexKeys: {} };
const sources = pixelSigningSources({ schemaVersion: 1, keys: [{
  name: role, kind: "x509-pk8", apkSources: [{ apk: "GmsCompatLib.apk", source, certificateSha256: sourcePin }],
}] });
const modules = [
  "SYSTEM/app/GmsCompat/GmsCompat.apk",
  "SYSTEM/app/GmsCompatLib/GmsCompatLib.apk",
  "SYSTEM/app/GmsCompatConfig/GmsCompatConfig.apk",
  "SYSTEM_EXT/priv-app/Seedvault/Seedvault.apk",
  "SYSTEM_EXT/app/LocalContactsBackup/LocalContactsBackup.apk",
];
const configuration = "pinned upstream config";
const hash = (data: string) => createHash("sha256").update(data).digest("hex");
let root: string;

function write(relative: string, data: string) {
  const file = path.join(root, relative);
  mkdirSync(path.dirname(file), { recursive: true });
  writeFileSync(file, data);
}

function targetFiles(entries: readonly string[], config = configuration) {
  for (const name of entries) write(name, name.endsWith("GmsCompatConfig.apk") ? config : "fixture");
  const archive = path.join(root, "target-files.zip");
  rmSync(archive, { force: true });
  execFileSync("zip", ["-q", archive, ...entries], { cwd: root });
  return archive;
}

describe("Pixel native release platform dependencies", () => {
  beforeEach(() => {
    root = mkdtempSync(path.join(tmpdir(), "pixel-native-release-"));
    write("apps/app/aosp/pixel10a-release.json", JSON.stringify({ signer: { releaseCertificates: { [role]: releasePin } } }));
    write("apps/app/aosp/sandboxed-play/gmscompat-pin.json", JSON.stringify({
      repositories: { GmsCompatConfig: { verifiedFiles: [{ path: "prebuilt/app-release.apk", sha256: hash(configuration) }] } },
    }));
  });
  afterEach(() => rmSync(root, { recursive: true, force: true }));

  it("refuses a missing module enrollment, descriptor certificate or upstream APK pin", () => {
    const missing = pixelSigningSources({ schemaVersion: 1, keys: [{
      name: "other", kind: "x509-pk8",
      apkSources: [{ apk: "Other.apk", source: "other", certificateSha256: sourcePin }],
    }] });
    expect(() => nativeDependencies(root, missing)).toThrow(/enrolled GmsCompatLib/);
    write("apps/app/aosp/sandboxed-play/gmscompat-pin.json", JSON.stringify({ repositories: { GmsCompatConfig: { verifiedFiles: [] } } }));
    expect(() => nativeDependencies(root, sources)).toThrow(/pinned GmsCompatConfig/);
    write("apps/app/aosp/pixel10a-release.json", JSON.stringify({ signer: { releaseCertificates: {} } }));
    expect(() => nativeDependencies(root, sources)).toThrow(/public release certificate/);
  });

  it("always requests the release signer and stops at the first unverified fetch", () => {
    const calls: string[][] = [];
    expect(() => stageNativeDependencies(root, "/aosp", (program, args) => {
      calls.push([program, ...args]);
      if (calls.length === 2) throw new Error("unverified backup");
    })).toThrow("unverified backup");
    expect(calls).toEqual([
      ["python3", "apps/app/aosp/sandboxed-play/fetch-gmscompat.py", "--release", "--aosp-root", "/aosp"],
      ["python3", "apps/app/aosp/seedvault/fetch-seedvault.py", "--aosp-root", "/aosp"],
    ]);
  });

  it("rejects omitted, duplicated and relocated modules as well as config substitution", () => {
    const expected = nativeDependencies(root, sources);
    const verify = (files: string[], config?: string) =>
      verifyNativeDependencies(targetFiles(files, config), expected, mapping, {});
    for (const module of modules) {
      expect(() => verify(modules.filter(file => file !== module))).toThrow(/exactly one/);
    }
    const moved = "PRODUCT/app/GmsCompat/GmsCompat.apk";
    expect(() => verify([moved, ...modules.slice(1)])).toThrow(/exactly one/);
    expect(() => verify([moved, ...modules])).toThrow(/exactly one/);
    expect(() => verify(modules, "substituted")).toThrow(/approved upstream APK/);
  });

  it("requires the mapped signer to have verified the enrolled identity before accepting signed files", () => {
    const expected = nativeDependencies(root, sources);
    const archive = targetFiles(modules);
    expect(() => verifyNativeDependencies(archive, expected, { keyMap: {}, apexKeys: {} }, {})).toThrow(/signing mapping/);
    expect(() => verifyNativeDependencies(archive, expected, mapping, {}, {})).toThrow(/framework signer/);
    expect(() => verifyNativeDependencies(archive, expected, mapping, {}, { [role]: sourcePin })).toThrow(/framework signer/);
    verifyNativeDependencies(archive, expected, mapping, {});
    verifyNativeDependencies(archive, expected, mapping, {}, { [role]: releasePin });
  });
});
