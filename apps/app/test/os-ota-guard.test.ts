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
  isCompatibleOsBuildTransition,
  ledger,
  osArchiveUrl,
  osBuildVariant,
  osChannelTagValid,
  osKept,
  osManifestFacts,
  osManifestUrl,
  publishOsRelease,
  release,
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

function makeFakeOsChannel(tag: string, seed: Record<string, Uint8Array> = {}) {
  const files = new Map<string, Uint8Array>(Object.entries(seed));
  const uploaded: string[] = [];
  const prefix = osManifestUrl(tag).slice(0, osManifestUrl(tag).lastIndexOf("/") + 1);
  const port: ChannelPort = {
    listed: Effect.sync(() => [...files.keys()]),
    assetDigest: (name) => Effect.sync(() => {
      const content = files.get(name);
      return content === undefined ? undefined : sha256Hex(content);
    }),
    upload: (sourcePath, name, clobber) => Effect.suspend(() => {
      if (!clobber && files.has(name)) {
        return Effect.fail(new ReleaseRefused({ message: `asset ${name} already exists` }));
      }
      files.set(name, new Uint8Array(readFileSync(sourcePath)));
      uploaded.push(name);
      return Effect.void;
    }),
    read: (url, bound) => Effect.suspend(() => {
      if (!url.startsWith(prefix)) {
        return Effect.fail(new ReleaseRefused({ message: `unexpected channel URL ${url}`, httpStatus: 404 }));
      }
      const asset = url.slice(prefix.length);
      const data = files.get(asset);
      if (data === undefined) {
        return Effect.fail(new ReleaseRefused({ message: `missing ${asset}`, httpStatus: 404 }));
      }
      if (data.length > bound) {
        return Effect.fail(new ReleaseRefused({ message: `asset ${asset} exceeds bound` }));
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
    const pilotAllowed = await Effect.runPromiseExit(
      publishOsRelease({
        run: ledger<Os.Os, Os.Event>(Os, join(work, "pilot-same-key.json")),
        port: pilotChannel.port,
        ota: testKeysZip,
        manifestFile: testKeysManifestFile,
        assetName: "alpha-os-pilot-next.zip",
        manifest: testKeysManifest,
        modelManifest: osManifestFacts(testKeysManifest, 0, true),
        tag: "os-pilot",
      }),
    );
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

  it("wires channel_tag and pilot enrollment guard into release-os-ota-publish.yml", () => {
    const workflow = readFileSync(PUBLISH_WORKFLOW_PATH, "utf8");
    expect(workflow).toContain("channel_tag:");
    expect(workflow).toContain('^os-[A-Za-z0-9][A-Za-z0-9._-]{0,124}$');
    expect(workflow).toContain('--tag "$OS_CHANNEL_TAG"');
    expect(workflow).toContain("--enrollment aosp/pilot-system-update-enrollment.json");
  });
});
