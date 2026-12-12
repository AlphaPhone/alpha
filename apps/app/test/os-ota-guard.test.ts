// spec/release/os.md, "Story: Publish a signed OS update"
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { Effect, Exit } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import * as Os from "../gen/release__os.ts";
import {
  type ChannelPort,
  type OsManifestWire,
  type OsPilotEnrollmentRecord,
  ReleaseRefused,
  assertOsChannelEnrollmentCompatible,
  checkOsChannelStatus,
  createGithubOsChannel,
  isCompatibleOsBuildTransition,
  ledger,
  osArchiveTagOf,
  osArchiveUrl,
  osBuildVariant,
  osChannelTagValid,
  osKept,
  osManifestFacts,
  osManifestUrl,
  publishOsRelease,
  release,
  versionedOsArchiveTagValid,
} from "../scripts/release.ts";

const APP_DIR = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const REPO_ROOT = resolve(APP_DIR, "../..");
const PILOT_ENROLLMENT_PATH = join(APP_DIR, "aosp/pilot-system-update-enrollment.json");
const PUBLISH_WORKFLOW_PATH = join(REPO_ROOT, ".github/workflows/release-os-ota-publish.yml");

const TEST_KEYS_FP_LIVE =
  "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/alpha_wireless_delivery_20261113_15:userdebug/test-keys";
const TEST_KEYS_FP_NEXT =
  "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/alpha_wireless_delivery_20261205_1:userdebug/test-keys";
const RELEASE_KEYS_FP =
  "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/alpha.47400748471.1:user/release-keys";

const sha256Hex = (data: Uint8Array) => createHash("sha256").update(data).digest("hex");
const encodeJson = (value: unknown) => new TextEncoder().encode(`${JSON.stringify(value, null, 2)}\n`);

function failureMessage(exit: Exit.Exit<unknown, unknown>): string {
  if (Exit.isSuccess(exit)) return "";
  return JSON.stringify(exit.cause);
}

function makeFakeOsChannel(tag: string, seed: Record<string, Uint8Array> = {}, peers: ReadonlyMap<string, ReadonlyMap<string, Uint8Array>> = new Map()) {
  const files = new Map<string, Uint8Array>(Object.entries(seed));
  const uploaded: string[] = [];
  const base = "https://github.com/AlphaPhone/alpha/releases/download/";
  const prefix = osManifestUrl(tag).slice(0, osManifestUrl(tag).lastIndexOf("/") + 1);
  const port: ChannelPort = {
    assets: Effect.sync(() => new Map([...files].map(([name, bytes]) => [name, sha256Hex(bytes)]))),
    upload: (sourcePath, name, clobber) => Effect.suspend(() => {
      if (!clobber && files.has(name)) {
        return Effect.fail(new ReleaseRefused({ message: `asset ${name} already exists` }));
      }
      files.set(name, new Uint8Array(readFileSync(sourcePath)));
      uploaded.push(name);
      return Effect.void;
    }),
    read: (url, bound) => Effect.suspend(() => {
      let data: Uint8Array | undefined;
      if (url.startsWith(prefix)) {
        data = files.get(url.slice(prefix.length));
      } else if (url.startsWith(base)) {
        const rest = url.slice(base.length);
        const slash = rest.indexOf("/");
        if (slash > 0) data = peers.get(rest.slice(0, slash))?.get(rest.slice(slash + 1));
      } else {
        return Effect.fail(new ReleaseRefused({ message: `unexpected channel URL ${url}`, httpStatus: 404 }));
      }
      if (data === undefined) {
        return Effect.fail(new ReleaseRefused({ message: `missing ${url}`, httpStatus: 404 }));
      }
      if (data.length > bound) {
        return Effect.fail(new ReleaseRefused({ message: `asset ${url} exceeds bound` }));
      }
      return Effect.succeed({ bytes: data, size: data.length, sha256: sha256Hex(data), redirects: 1 });
    }),
    recordFile: join(APP_DIR, "aosp/signing/release-signer.json"),
  };
  return { files, uploaded, port };
}

function buildSignedOtaFixture(workDir: string, stem: string, buildFingerprint: string, timestamp: number, keyFile: string, certFile: string) {
  const tree = join(workDir, `${stem}-tree`);
  mkdirSync(join(tree, "META-INF/com/android"), { recursive: true });
  writeFileSync(
    join(tree, "META-INF/com/android/metadata"),
    `ota-type=AB\npre-device=stallion\npost-build=${buildFingerprint}\npost-timestamp=${timestamp}\n`,
  );
  writeFileSync(join(tree, "payload.bin"), `ota-bytes-${stem}-${timestamp}`);
  const rawZip = join(workDir, `${stem}-raw.zip`);
  execFileSync("zip", ["-qrX", rawZip, "."], { cwd: tree });
  const rawBytes = readFileSync(rawZip);
  const zipBody = rawBytes.subarray(0, rawBytes.length - 2);
  const bodyFile = join(workDir, `${stem}-body.bin`);
  const cmsFile = join(workDir, `${stem}-cms.der`);
  writeFileSync(bodyFile, zipBody);
  execFileSync(
    "openssl",
    ["cms", "-sign", "-binary", "-in", bodyFile, "-signer", certFile, "-inkey", keyFile, "-outform", "DER", "-out", cmsFile, "-noattr"],
    { stdio: "ignore" },
  );
  const cmsDer = readFileSync(cmsFile);
  const trailerLen = cmsDer.length + 6;
  const commentLenBuf = Buffer.alloc(2);
  commentLenBuf.writeUInt16LE(trailerLen, 0);
  const footerBuf = Buffer.alloc(6);
  footerBuf.writeUInt16LE(trailerLen, 0);
  footerBuf.writeUInt16LE(0xffff, 2);
  footerBuf.writeUInt16LE(trailerLen, 4);
  const signedPath = join(workDir, `${stem}.zip`);
  writeFileSync(signedPath, Buffer.concat([zipBody, commentLenBuf, cmsDer, footerBuf]));
  return signedPath;
}

const tempDirs: string[] = [];
const makeWorkDir = () => {
  const dir = mkdtempSync(join(tmpdir(), "alpha-os-ota-guard-"));
  tempDirs.push(dir);
  return dir;
};

afterEach(() => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop();
    if (dir !== undefined) rmSync(dir, { recursive: true, force: true });
  }
});

describe("OS OTA cross-key channel guards (#2391)", () => {
  it("parses build variants and refuses cross-key or cross-type transitions", () => {
    expect(osBuildVariant(TEST_KEYS_FP_LIVE)).toEqual({
      buildType: "userdebug",
      buildTags: "test-keys",
      flavor: "userdebug/test-keys",
    });
    expect(osBuildVariant(RELEASE_KEYS_FP)).toEqual({
      buildType: "user",
      buildTags: "release-keys",
      flavor: "user/release-keys",
    });
    expect(osBuildVariant("Alpha/alpha_stallion_phone/stallion:17/no-suffix")).toBeUndefined();
    expect(osBuildVariant(` ${RELEASE_KEYS_FP}`)).toBeUndefined();

    expect(isCompatibleOsBuildTransition(TEST_KEYS_FP_LIVE, TEST_KEYS_FP_NEXT)).toBe(true);
    expect(isCompatibleOsBuildTransition(RELEASE_KEYS_FP, RELEASE_KEYS_FP.replace(".1:", ".2:"))).toBe(true);
    expect(isCompatibleOsBuildTransition(TEST_KEYS_FP_LIVE, RELEASE_KEYS_FP)).toBe(false);
    expect(isCompatibleOsBuildTransition(RELEASE_KEYS_FP, TEST_KEYS_FP_LIVE)).toBe(false);
    expect(
      isCompatibleOsBuildTransition(
        "Alpha/alpha_stallion_phone/stallion:17/CP2A/1:user/test-keys",
        RELEASE_KEYS_FP,
      ),
    ).toBe(false);
    expect(
      isCompatibleOsBuildTransition(
        "Alpha/alpha_stallion_phone/stallion:17/CP2A/1:userdebug/release-keys",
        RELEASE_KEYS_FP,
      ),
    ).toBe(false);
  });

  it("validates os-* channel tags and binds osKept strictly to the target tag", () => {
    expect(osChannelTagValid("os-pilot")).toBe(true);
    expect(osChannelTagValid("os-stable")).toBe(true);
    expect(osChannelTagValid("os-prod.1")).toBe(true);
    expect(osChannelTagValid("app-stable-alphacompute")).toBe(false);
    expect(osChannelTagValid("alpha-v1378")).toBe(false);
    expect(osChannelTagValid("os-")).toBe(false);
    expect(osChannelTagValid("../os-pilot")).toBe(false);

    const stableUrl = osArchiveUrl("alpha-os-1.zip", undefined, "os-stable");
    expect(osKept(stableUrl, "alpha-os-1.zip", "os-stable")).toBe(true);
    expect(osKept(stableUrl, "alpha-os-1.zip", "os-pilot")).toBe(false);
    expect(osArchiveTagOf(stableUrl, "alpha-os-1.zip", "os-stable")).toBe("os-stable");

    const versionedUrl = osArchiveUrl("alpha-os-1.zip", undefined, "alpha-v1400");
    const osBuildUrl = osArchiveUrl("alpha-os-2.zip", undefined, "alpha-os-alpha.901.1");
    expect(versionedOsArchiveTagValid("alpha-v1400")).toBe(true);
    expect(versionedOsArchiveTagValid("alpha-os-alpha.901.1")).toBe(true);
    expect(versionedOsArchiveTagValid("alpha-v0")).toBe(false);
    expect(versionedOsArchiveTagValid("alpha-v2100000001")).toBe(false);
    expect(versionedOsArchiveTagValid("app-stable-alphacompute")).toBe(false);
    expect(osArchiveTagOf(versionedUrl, "alpha-os-1.zip", "os-stable")).toBe("alpha-v1400");
    expect(osArchiveTagOf(osBuildUrl, "alpha-os-2.zip", "os-stable")).toBe("alpha-os-alpha.901.1");
    expect(osKept(versionedUrl, "alpha-os-1.zip", "os-stable")).toBe(true);
    expect(osKept(osBuildUrl, "alpha-os-2.zip", "os-stable")).toBe(true);
    expect(osKept(versionedUrl, "alpha-os-1.zip", "os-pilot")).toBe(false);
    expect(osKept(osArchiveUrl("alpha-os-1.zip", undefined, "app-stable-alphacompute"), "alpha-os-1.zip", "os-stable")).toBe(false);
    expect(osKept(osArchiveUrl("alpha-os-1.zip", "someone/alpha", "alpha-v1400"), "alpha-os-1.zip", "os-stable")).toBe(false);
  });

  it("enforces pilot-system-update-enrollment.json against release-keys on os-pilot while allowing os-stable", () => {
    const pilotEnrollment = JSON.parse(readFileSync(PILOT_ENROLLMENT_PATH, "utf8")) as OsPilotEnrollmentRecord;

    expect(() => assertOsChannelEnrollmentCompatible("os-pilot", RELEASE_KEYS_FP, pilotEnrollment)).toThrow(
      /userdebug\/test-keys.*user\/release-keys/,
    );
    expect(() => assertOsChannelEnrollmentCompatible("os-pilot", TEST_KEYS_FP_NEXT, pilotEnrollment)).not.toThrow();
    expect(() => assertOsChannelEnrollmentCompatible("os-stable", RELEASE_KEYS_FP, pilotEnrollment)).not.toThrow();
    expect(() =>
      assertOsChannelEnrollmentCompatible("os-pilot", RELEASE_KEYS_FP, {
        ...pilotEnrollment,
        rotatePlatformOrAVBKeys: true,
      }),
    ).not.toThrow();
  });

  it('requires the checked signing attempt and exact storage generation for a changed pilot offer (spec/release/os.md, "Story: Publish a signed OS update")', () => {
    const work = mkdtempSync(join(tmpdir(), "alpha-pilot-delivery-"));
    try {
      const target = "a".repeat(64), digest = "b".repeat(64), commit = "c".repeat(40);
      const bucket = "alpha-aosp-lab-20261024-private-apks", object = `signed/os-ota/${target}/${"d".repeat(32)}/ota.zip`;
      const asset = "preserving-os-ota-delivery-42-2";
      const manifest = join(work, "manifest.json");
      writeFileSync(manifest, encodeJson({ buildFingerprint: TEST_KEYS_FP_NEXT, sizeBytes: 55, sha256: digest }));
      const storage = { object, generation: "78", bytes: 55, bucket };
      const repo = { id: 1396333361 };
      writeFileSync(join(work, "gh"), ["#!/usr/bin/env python3", "import json,pathlib,sys", "root=pathlib.Path(__file__).parent",
        "route=sys.argv[-1].split('repos/AlphaPhone/alpha/',1)[1]", "if route.endswith('/zip'): sys.stdout.buffer.write((root/'receipt.zip').read_bytes())",
        "else: print(json.loads((root/'routes.json').read_text())[route])", ""].join("\n"), { mode: 0o755 });
      const offer = (inputDefaultsTargetFilesSha256: string | undefined, generation: string, updaterTargetFilesSha256: string | null = target, schema = "alpha-preserving-os-ota/v1") => {
        writeFileSync(join(work, "private-storage-receipt.json"), encodeJson({ schema, privateStorage: storage,
          inputDefaultsTargetFilesSha256, ...(updaterTargetFilesSha256 && { updaterTargetFilesSha256 }), outputObject: object, bytes: 55, sha256: digest, targetFingerprint: TEST_KEYS_FP_NEXT, wipeData: false, platformAPEXOrAVBKeysRotated: false }));
        rmSync(join(work, "receipt.zip"), { force: true });
        execFileSync("zip", ["-q", "receipt.zip", "private-storage-receipt.json"], { cwd: work });
        const archive = readFileSync(join(work, "receipt.zip")), archiveSha = sha256Hex(archive);
        writeFileSync(join(work, "routes.json"), encodeJson({
          "actions/runs/42/attempts/2": JSON.stringify({ id: 42, run_attempt: 2, event: "workflow_dispatch", path: ".github/workflows/release-os-ota-signing.yml", head_branch: "main", head_sha: commit, status: "completed", conclusion: "success", repository: repo, head_repository: repo }),
          "git/ref/heads/main": JSON.stringify({ object: { sha: commit } }),
          "actions/runs/42/attempts/2/jobs?per_page=100": JSON.stringify({ total_count: 1, jobs: [{ id: 43, name: "sign", conclusion: "success", steps: [{ number: 8, name: "Run actions/upload-artifact@v5", status: "completed", conclusion: "success" }] }] }),
          "actions/jobs/43/steps/8/logs": `2026-12-01T00:00:00Z Artifact ${asset}.zip successfully finalized. Artifact ID 44\n2026-12-01T00:00:00Z SHA256 digest of uploaded artifact zip is ${archiveSha}`,
          "actions/artifacts/44": JSON.stringify({ id: 44, name: asset, expired: false, size_in_bytes: archive.length, digest: `sha256:${archiveSha}`, workflow_run: { id: 42, repository_id: repo.id, head_repository_id: repo.id, head_branch: "main", head_sha: commit } }),
        }));
        return () => execFileSync("python3", [join(REPO_ROOT, "scripts/ci/app_update_producer.py"), "verify-pilot-delivery", "42/2", manifest, object, generation],
          { env: { ...process.env, PATH: `${work}:${process.env.PATH}` }, stdio: "pipe" });
      };
      expect(offer(target, "78")).not.toThrow();
      expect(offer(undefined, "78")).toThrow(/requires a signed OTA/);
      expect(offer(target, "78", null)).toThrow(/requires a signed OTA/);
      expect(offer(target, "78", digest)).toThrow(/requires a signed OTA/);
      expect(offer(target, "78", target, "alpha-pixel-historical-signing/v1")).toThrow(/requires a signed OTA/);
      expect(offer(target, "79")).toThrow(/different stored object or generation/);
    } finally { rmSync(work, { recursive: true, force: true }); }
  });

  it("blocks cross-key publishOsRelease in both directions and allows same-key or dedicated-tag publication", async () => {
    const work = makeWorkDir();
    const keyFile = join(work, "test-ota.key");
    const certFile = join(work, "test-ota.pem");
    execFileSync(
      "openssl",
      ["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", keyFile, "-out", certFile, "-subj", "/CN=Alpha Guard Test", "-days", "1"],
      { stdio: "ignore" },
    );
    const certSha = sha256Hex(execFileSync("openssl", ["x509", "-in", certFile, "-outform", "DER"]));

    const livePilotManifest: OsManifestWire = {
      schema: 1,
      product: "alpha_stallion_phone",
      device: "stallion",
      url: osArchiveUrl("alpha-os-20261113-15.zip", undefined, "os-pilot"),
      sha256: "1".repeat(64),
      sizeBytes: 1234,
      buildFingerprint: TEST_KEYS_FP_LIVE,
      buildTimestamp: 1794600000,
    };

    const releaseZip = buildSignedOtaFixture(work, "release-keys", RELEASE_KEYS_FP, 1796200001, keyFile, certFile);
    const releaseBytes = readFileSync(releaseZip);
    const releaseForPilot: OsManifestWire = {
      schema: 1,
      product: "alpha_stallion_phone",
      device: "stallion",
      url: osArchiveUrl("alpha-os-release-1.zip", undefined, "os-pilot"),
      sha256: sha256Hex(releaseBytes),
      sizeBytes: releaseBytes.length,
      buildFingerprint: RELEASE_KEYS_FP,
      buildTimestamp: 1796200001,
    };
    const releaseForPilotFile = join(work, "release-for-pilot.json");
    writeFileSync(releaseForPilotFile, encodeJson(releaseForPilot));

    const livePilotBytes = encodeJson(livePilotManifest);
    const pilotChannel = makeFakeOsChannel("os-pilot", { "alpha-os-update.json": livePilotBytes });
    const blockedPilotRun = ledger<Os.Os, Os.Event>(Os, join(work, "blocked-pilot.json"));
    const blockedPilot = await Effect.runPromiseExit(
      publishOsRelease({
        run: blockedPilotRun,
        port: pilotChannel.port,
        ota: releaseZip,
        manifestFile: releaseForPilotFile,
        assetName: "alpha-os-release-1.zip",
        manifest: releaseForPilot,
        modelManifest: osManifestFacts(releaseForPilot, 0, true),
        tag: "os-pilot",
      }),
    );
    expect(Exit.isFailure(blockedPilot)).toBe(true);
    expect(failureMessage(blockedPilot)).toContain("refusing cross-key OS publication to os-pilot");
    expect(pilotChannel.uploaded).toEqual([]);
    expect(sha256Hex(pilotChannel.files.get("alpha-os-update.json") ?? new Uint8Array())).toBe(sha256Hex(livePilotBytes));
    expect(blockedPilotRun.history).toEqual([]);

    const missingFpBytes = encodeJson({ ...livePilotManifest, buildFingerprint: undefined });
    const missingFpChannel = makeFakeOsChannel("os-pilot", { "alpha-os-update.json": missingFpBytes });
    const missingFpExit = await Effect.runPromiseExit(
      publishOsRelease({
        run: ledger<Os.Os, Os.Event>(Os, join(work, "missing-fp.json")),
        port: missingFpChannel.port,
        ota: releaseZip,
        manifestFile: releaseForPilotFile,
        assetName: "alpha-os-release-1.zip",
        manifest: releaseForPilot,
        modelManifest: osManifestFacts(releaseForPilot, 0, true),
        tag: "os-pilot",
      }),
    );
    expect(Exit.isFailure(missingFpExit)).toBe(true);
    expect(missingFpChannel.uploaded).toEqual([]);

    const testKeysZip = buildSignedOtaFixture(work, "test-keys-next", TEST_KEYS_FP_NEXT, 1796200002, keyFile, certFile);
    const testKeysBytes = readFileSync(testKeysZip);
    const testKeysManifest: OsManifestWire = {
      schema: 1,
      product: "alpha_stallion_phone",
      device: "stallion",
      url: osArchiveUrl("alpha-os-pilot-next.zip", undefined, "os-pilot"),
      sha256: sha256Hex(testKeysBytes),
      sizeBytes: testKeysBytes.length,
      buildFingerprint: TEST_KEYS_FP_NEXT,
      buildTimestamp: 1796200002,
    };
    const testKeysManifestFile = join(work, "test-keys-next.json");
    writeFileSync(testKeysManifestFile, encodeJson(testKeysManifest));
    const publishPilot = (port: ChannelPort) => Effect.runPromiseExit(publishOsRelease({
      run: ledger<Os.Os, Os.Event>(Os, join(work, "pilot-same-key.json")), port,
      ota: testKeysZip, manifestFile: testKeysManifestFile, assetName: "alpha-os-pilot-next.zip",
      manifest: testKeysManifest, modelManifest: osManifestFacts(testKeysManifest, 0, true), tag: "os-pilot",
    }));
    const unverified = await publishPilot({ ...createGithubOsChannel("os-pilot"), ...pilotChannel.port });
    expect(failureMessage(unverified)).toContain("verify-pilot-delivery");
    expect(pilotChannel.uploaded).toEqual([]);
    const pilotAllowed = await publishPilot(pilotChannel.port);
    expect(Exit.isSuccess(pilotAllowed)).toBe(true);
    expect(pilotChannel.uploaded).toEqual(["alpha-os-pilot-next.zip", "alpha-os-update.json"]);

    const stableManifest: OsManifestWire = {
      ...releaseForPilot,
      url: osArchiveUrl("alpha-os-release-1.zip", undefined, "os-stable"),
    };
    const stableManifestFile = join(work, "release-for-stable.json");
    writeFileSync(stableManifestFile, encodeJson(stableManifest));
    const stableChannel = makeFakeOsChannel("os-stable");
    const stableArgs = {
      run: ledger<Os.Os, Os.Event>(Os, join(work, "reserved-stable.json")), port: stableChannel.port, ota: releaseZip,
      manifestFile: stableManifestFile, assetName: "alpha-os-release-1.zip", manifest: stableManifest,
      modelManifest: osManifestFacts(stableManifest, 0, true), tag: "os-stable",
    };
    expect(failureMessage(await Effect.runPromiseExit(publishOsRelease(stableArgs)))).toContain("protected stable predecessor");
    expect(failureMessage(await Effect.runPromiseExit(publishOsRelease({ ...stableArgs, expectedPointer: "f".repeat(64) })))).toContain("reserved predecessor");
    expect(stableChannel.uploaded).toEqual([]);
    const stablePublished = await Effect.runPromiseExit(
      publishOsRelease({
        run: ledger<Os.Os, Os.Event>(Os, join(work, "stable-publish.json")),
        port: stableChannel.port,
        ota: releaseZip,
        manifestFile: stableManifestFile,
        assetName: "alpha-os-release-1.zip",
        manifest: stableManifest,
        modelManifest: osManifestFacts(stableManifest, 0, true),
        tag: "os-stable", expectedPointer: "genesis",
      }),
    );
    expect(Exit.isSuccess(stablePublished)).toBe(true);

    const stableStatus = await Effect.runPromiseExit(
      checkOsChannelStatus({
        port: stableChannel.port,
        tag: "os-stable",
        minTimestamp: 1796200001,
        expectedCert: certSha,
        expectedManifestSha256: sha256Hex(readFileSync(stableManifestFile)),
      }),
    );
    expect(Exit.isSuccess(stableStatus)).toBe(true);

    const reverseManifest: OsManifestWire = {
      ...testKeysManifest,
      url: osArchiveUrl("alpha-os-pilot-next.zip", undefined, "os-stable"),
      buildTimestamp: 1796200099,
    };
    const reverseManifestFile = join(work, "reverse-for-stable.json");
    writeFileSync(reverseManifestFile, encodeJson(reverseManifest));
    const reverseBlocked = await Effect.runPromiseExit(
      publishOsRelease({
        run: ledger<Os.Os, Os.Event>(Os, join(work, "reverse-blocked.json")),
        port: stableChannel.port,
        ota: testKeysZip,
        manifestFile: reverseManifestFile,
        assetName: "alpha-os-pilot-next.zip",
        manifest: reverseManifest,
        modelManifest: osManifestFacts(reverseManifest, 0, true),
        tag: "os-stable", expectedPointer: sha256Hex(readFileSync(stableManifestFile)),
      }),
    );
    expect(Exit.isFailure(reverseBlocked)).toBe(true);
    expect(failureMessage(reverseBlocked)).toContain("refusing cross-key OS publication to os-stable");
    expect(stableChannel.uploaded).toEqual(["alpha-os-release-1.zip", "alpha-os-update.json"]);
  });

  it("refuses cross-key pilot publish and invalid tags at the release CLI boundary", async () => {
    const work = makeWorkDir();
    const dummyOta = join(work, "dummy.zip");
    writeFileSync(dummyOta, "not-inspected-before-guard");
    const releaseManifest: OsManifestWire = {
      schema: 1,
      product: "alpha_stallion_phone",
      device: "stallion",
      url: osArchiveUrl("alpha-os-release-1.zip", undefined, "os-pilot"),
      sha256: "2".repeat(64),
      sizeBytes: 24,
      buildFingerprint: RELEASE_KEYS_FP,
      buildTimestamp: 1796200001,
    };
    const manifestFile = join(work, "manifest.json");
    writeFileSync(manifestFile, encodeJson(releaseManifest));
    const emptyPilot = makeFakeOsChannel("os-pilot");

    const cliExit = await Effect.runPromiseExit(
      release(
        [
          "os-publish",
          "--run",
          join(work, "cli-run.json"),
          "--ota",
          dummyOta,
          "--manifest",
          manifestFile,
          "--tag",
          "os-pilot",
          "--enrollment",
          PILOT_ENROLLMENT_PATH,
          "--execute",
        ],
        emptyPilot.port,
      ),
    );
    expect(Exit.isFailure(cliExit)).toBe(true);
    expect(failureMessage(cliExit)).toContain("rotatePlatformOrAVBKeys=false");
    expect(emptyPilot.uploaded).toEqual([]);

    const badTagExit = await Effect.runPromiseExit(
      release(
        [
          "os-publish",
          "--run",
          join(work, "bad-tag.json"),
          "--ota",
          dummyOta,
          "--manifest",
          manifestFile,
          "--tag",
          "app-stable-alphacompute",
        ],
        emptyPilot.port,
      ),
    );
    expect(Exit.isFailure(badTagExit)).toBe(true);
    expect(failureMessage(badTagExit)).toContain("os-*");

    for (const tag of ["os-extra", "os-pilot"]) {
      const file = join(work, `${tag}-standalone.json`);
      writeFileSync(file, encodeJson({ ...releaseManifest, url: osArchiveUrl("alpha-os-release-1.zip", undefined, tag) }));
      const refused = await Effect.runPromiseExit(release(["os-publish", "--run", join(work, "raw.json"), "--ota", dummyOta,
        "--manifest", file, "--tag", tag, "--execute"], emptyPilot.port));
      expect(failureMessage(refused)).toContain(`ineligible for ${tag}`);
    }

    const wrongTagUrlExit = await Effect.runPromiseExit(
      release(
        [
          "os-publish",
          "--run",
          join(work, "wrong-tag.json"),
          "--ota",
          dummyOta,
          "--manifest",
          manifestFile,
          "--tag",
          "os-stable",
        ],
        emptyPilot.port,
      ),
    );
    expect(Exit.isFailure(wrongTagUrlExit)).toBe(true);
    expect(failureMessage(wrongTagUrlExit)).toContain("kept os-stable asset");
  });

  it("keeps os-stable at one manifest asset across consecutive versioned whole OTA releases (#2454)", async () => {
    const work = makeWorkDir();
    const keyFile = join(work, "stable-ota.key");
    const certFile = join(work, "stable-ota.pem");
    execFileSync(
      "openssl",
      ["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-keyout", keyFile, "-out", certFile, "-subj", "/CN=Alpha Stable Test", "-days", "1"],
      { stdio: "ignore" },
    );
    const certSha = sha256Hex(execFileSync("openssl", ["x509", "-in", certFile, "-outform", "DER"]));

    const fp1 = "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/alpha.901.1:user/release-keys";
    const fp2 = "Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/alpha.902.1:user/release-keys";
    const ota1Path = buildSignedOtaFixture(work, "alpha-os-901-1", fp1, 1796300001, keyFile, certFile);
    const ota2Path = buildSignedOtaFixture(work, "alpha-os-902-1", fp2, 1796300002, keyFile, certFile);
    const ota1Bytes = readFileSync(ota1Path);
    const ota2Bytes = readFileSync(ota2Path);

    const badArchiveTag = await Effect.runPromiseExit(
      release(["os-manifest", "--ota", ota1Path, "--asset", "alpha-os-901-1.zip", "--tag", "os-pilot", "--archive-tag", "alpha-v1400", "--out", join(work, "bad-pilot.json")]),
    );
    expect(Exit.isFailure(badArchiveTag)).toBe(true);
    expect(failureMessage(badArchiveTag)).toContain("--archive-tag must name a versioned Pixel release");

    const badStableArchiveTag = await Effect.runPromiseExit(
      release(["os-manifest", "--ota", ota1Path, "--asset", "alpha-os-901-1.zip", "--tag", "os-stable", "--archive-tag", "app-stable-alphacompute", "--out", join(work, "bad-stable.json")]),
    );
    expect(Exit.isFailure(badStableArchiveTag)).toBe(true);

    const release1Files = new Map<string, Uint8Array>();
    const release2Files = new Map<string, Uint8Array>([["alpha-os-902-1.zip", ota2Bytes]]);
    const peers = new Map<string, ReadonlyMap<string, Uint8Array>>([
      ["alpha-v1400", release1Files],
      ["alpha-v1401", release2Files],
    ]);
    const stable = makeFakeOsChannel("os-stable", {}, peers);
    const release1Channel = makeFakeOsChannel("alpha-v1400");
    const release2Channel = makeFakeOsChannel("alpha-v1401", { "alpha-os-902-1.zip": ota2Bytes });

    const manifest1: OsManifestWire = {
      schema: 1, product: "alpha_stallion_phone", device: "stallion",
      url: osArchiveUrl("alpha-os-901-1.zip", undefined, "alpha-v1400"),
      sha256: sha256Hex(ota1Bytes), sizeBytes: ota1Bytes.length,
      buildFingerprint: fp1, buildTimestamp: 1796300001,
    };
    const manifest1File = join(work, "manifest-1.json");
    writeFileSync(manifest1File, encodeJson(manifest1));

    const publishVersioned = (ledgerName: string, archivePort: ChannelPort, ota: string, manifestFile: string, assetName: string, manifest: OsManifestWire, expectedPointer: string) =>
      Effect.runPromiseExit(
        publishOsRelease({
          run: ledger<Os.Os, Os.Event>(Os, join(work, ledgerName)),
          port: stable.port, archivePort, ota, manifestFile, assetName, manifest,
          modelManifest: osManifestFacts(manifest, 0, true), tag: "os-stable", expectedPointer,
        }),
      );

    const missingArchiveExit = await publishVersioned("missing-1.json", release1Channel.port, ota1Path, manifest1File, "alpha-os-901-1.zip", manifest1, "genesis");
    expect(Exit.isFailure(missingArchiveExit)).toBe(true);
    expect(failureMessage(missingArchiveExit)).toContain("versioned release alpha-v1400 does not hold");
    expect(stable.uploaded).toEqual([]);

    release1Files.set("alpha-os-901-1.zip", ota1Bytes);
    release1Channel.files.set("alpha-os-901-1.zip", ota1Bytes);

    const publish1 = await publishVersioned("run-1.json", release1Channel.port, ota1Path, manifest1File, "alpha-os-901-1.zip", manifest1, "genesis");
    expect(Exit.isSuccess(publish1)).toBe(true);
    expect(stable.uploaded).toEqual(["alpha-os-update.json"]);
    expect([...stable.files.keys()]).toEqual(["alpha-os-update.json"]);

    const status1 = await Effect.runPromiseExit(
      checkOsChannelStatus({
        port: stable.port, tag: "os-stable", minTimestamp: 1796300001,
        expectedCert: certSha, expectedManifestSha256: sha256Hex(readFileSync(manifest1File)),
      }),
    );
    expect(Exit.isSuccess(status1)).toBe(true);

    const manifest2: OsManifestWire = {
      schema: 1, product: "alpha_stallion_phone", device: "stallion",
      url: osArchiveUrl("alpha-os-902-1.zip", undefined, "alpha-v1401"),
      sha256: sha256Hex(ota2Bytes), sizeBytes: ota2Bytes.length,
      buildFingerprint: fp2, buildTimestamp: 1796300002,
    };
    const manifest2File = join(work, "manifest-2.json");
    writeFileSync(manifest2File, encodeJson(manifest2));

    const publish2 = await publishVersioned("run-2.json", release2Channel.port, ota2Path, manifest2File, "alpha-os-902-1.zip", manifest2, sha256Hex(readFileSync(manifest1File)));
    expect(Exit.isSuccess(publish2)).toBe(true);
    expect(stable.uploaded).toEqual(["alpha-os-update.json", "alpha-os-update.json"]);
    expect([...stable.files.keys()]).toEqual(["alpha-os-update.json"]);

    const status2 = await Effect.runPromiseExit(
      checkOsChannelStatus({
        port: stable.port, tag: "os-stable", minTimestamp: 1796300002,
        expectedCert: certSha, expectedManifestSha256: sha256Hex(readFileSync(manifest2File)),
      }),
    );
    expect(Exit.isSuccess(status2)).toBe(true);

    const refetch1 = await Effect.runPromise(stable.port.read(manifest1.url, Os.maxOsBytes));
    const refetch2 = await Effect.runPromise(stable.port.read(manifest2.url, Os.maxOsBytes));
    expect({ size: refetch1.size, sha256: refetch1.sha256 }).toEqual({ size: ota1Bytes.length, sha256: sha256Hex(ota1Bytes) });
    expect({ size: refetch2.size, sha256: refetch2.sha256 }).toEqual({ size: ota2Bytes.length, sha256: sha256Hex(ota2Bytes) });
  });

  it("wires channel_tag, versioned production OTA asset routing and pilot enrollment guard into release-os-ota-publish.yml", () => {
    const workflow = readFileSync(PUBLISH_WORKFLOW_PATH, "utf8");
    expect(workflow).toContain("channel_tag:");
    expect(workflow).toContain('[[ "$OS_CHANNEL_TAG" == os-pilot ]]');
    expect(workflow).toContain('--tag "$OS_CHANNEL_TAG"');
    expect(workflow).toContain('--ota-asset "$OS_ASSET_NAME"');
    expect(workflow).toContain("--enrollment aosp/pilot-system-update-enrollment.json");
  });
});
