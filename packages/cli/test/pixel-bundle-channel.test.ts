import { createHash } from "node:crypto";
import { describe, expect, it } from "vitest";
import { pixelBundleInputs } from "../src/commands/pixel-bundle.ts";
import { pixelObjectPrefix, pixelOtaAttemptKey } from "../src/commands/pixel-release.ts";

const shaOf = (text: string) => createHash("sha256").update(text).digest("hex");

function bundleFixture(manifestUrl: string) {
  const run = "901";
  const attempt = "1";
  const signAttempt = "1";
  const source = "a".repeat(40);
  const sdk = "b".repeat(40);
  const inventory = "c".repeat(64);
  const avbSha = shaOf("enrolled-avb-key");
  const apkSha = shaOf("launcher-apk");
  const imageSha = shaOf("fastboot-image");
  const otaSha = shaOf("release-keys-ota");
  const buildNumber = `alpha.${run}.${attempt}`;
  const fingerprint = `Alpha/alpha_stallion_phone/stallion:17/CP2A.260605.016/${buildNumber}:user/release-keys`;
  const prefix = `${pixelObjectPrefix("release", run, attempt, signAttempt)}/sign/`;
  const otaKey = pixelOtaAttemptKey(run, attempt, signAttempt);
  return {
    run,
    attempt,
    signAttempt,
    source,
    sdk,
    inventory,
    avbSha,
    delivery: {
      bucket: "alpha-aosp-lab-20261024-private-apks",
      object: "delivered/55-1/alpha-phone-1400.apk",
      generation: "11",
      bytes: 2048,
      sha256: apkSha,
      number: 1400,
      public: false,
    },
    build: {
      schema: "alpha-pixel-build/v1",
      commit: source,
      sdkCommit: sdk,
      run,
      attempt,
      buildNumber,
      sourceLockSha256: inventory,
      launcherSha256: apkSha,
    },
    sign: {
      schema: "alpha-pixel-signing/v1",
      commit: source,
      sdkCommit: sdk,
      run,
      attempt,
      buildNumber,
      fingerprint,
      launcherSha256: apkSha,
      image: {
        bucket: "alpha-aosp-lab-20261024-private-apks",
        object: `${prefix}fastboot-image.zip`,
        generation: "12",
        bytes: 4096,
        sha256: imageSha,
      },
      avb: {
        bucket: "alpha-aosp-lab-20261024-private-apks",
        object: `${prefix}avb_pkmd.bin`,
        generation: "13",
        bytes: 1024,
        sha256: avbSha,
      },
      ota: {
        bucket: "alpha-aosp-lab-20261024-private-apks",
        object: `signed/os-ota/${otaSha}/${otaKey}/ota.zip`,
        generation: "14",
        bytes: 8192,
        sha256: otaSha,
      },
    },
    manifest: {
      schema: 1,
      product: "alpha_stallion_phone",
      device: "stallion",
      url: manifestUrl,
      sha256: otaSha,
      sizeBytes: 8192,
      buildFingerprint: fingerprint,
      buildTimestamp: 1796100001,
    },
  };
}

describe("pixel-bundle OS channel tag validation", () => {
  it("accepts dedicated os-* production tags as well as os-pilot", () => {
    const stable = pixelBundleInputs(
      bundleFixture("https://github.com/AlphaPhone/alpha/releases/download/os-stable/alpha-os-901-1.zip"),
    );
    expect(stable.ota.tag).toBe("os-stable");
    expect(stable.ota.url).toBe("https://github.com/AlphaPhone/alpha/releases/download/os-stable/alpha-os-901-1.zip");

    const pilot = pixelBundleInputs(
      bundleFixture("https://github.com/AlphaPhone/alpha/releases/download/os-pilot/alpha-os-901-1.zip"),
    );
    expect(pilot.ota.tag).toBe("os-pilot");
  });

  it("rejects non-OS channel tags and malformed download URLs", () => {
    const badUrls = [
      "https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-os-901-1.zip",
      "https://github.com/AlphaPhone/alpha/releases/download/alpha-v1400/alpha-os-901-1.zip",
      "https://github.com/AlphaPhone/alpha/releases/download/os-/alpha-os-901-1.zip",
      "https://github.com/AlphaPhone/alpha/releases/download/os-stable/nested/alpha-os-901-1.zip",
      "https://example.com/AlphaPhone/alpha/releases/download/os-stable/alpha-os-901-1.zip",
    ];
    for (const url of badUrls) {
      expect(() => pixelBundleInputs(bundleFixture(url)), url).toThrow(/canonical OTA URL/);
    }
  });
});
