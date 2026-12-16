import { createHash } from "node:crypto";
import { describe, expect, it, vi } from "vitest";
import { PIXEL_NATIVE_SUITE_ENTRIES } from "../src/commands/pixel-native-suite.ts";
import { pixelBundleInputs } from "../src/commands/pixel-bundle.ts";
import { isVersionedPixelTag, publishStable, stablePublicationReceipts, type PixelPublication } from "../src/commands/pixel-stable.ts";
import { pixelObjectPrefix, pixelOtaAttemptKey } from "../src/commands/pixel-stable.ts";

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
  it("accepts own versioned release tags, dedicated os-* production tags and os-pilot", () => {
    const versioned = pixelBundleInputs(
      bundleFixture("https://github.com/AlphaPhone/alpha/releases/download/alpha-v1400/alpha-os-901-1.zip"),
    );
    expect(versioned.ota.tag).toBe("alpha-v1400");
    expect(versioned.ota.assetName).toBe("alpha-os-901-1.zip");
    expect(versioned.ota.hostedOnVersioned).toBe(true);

    const osBuild = pixelBundleInputs(
      bundleFixture("https://github.com/AlphaPhone/alpha/releases/download/alpha-os-alpha.901.1/alpha-os-901-1.zip"),
    );
    expect(osBuild.ota.tag).toBe("alpha-os-alpha.901.1");
    expect(osBuild.ota.hostedOnVersioned).toBe(true);

    const stable = pixelBundleInputs(
      bundleFixture("https://github.com/AlphaPhone/alpha/releases/download/os-stable/alpha-os-901-1.zip"),
    );
    expect(stable.ota.tag).toBe("os-stable");
    expect(stable.ota.hostedOnVersioned).toBe(false);
    expect(stable.ota.url).toBe("https://github.com/AlphaPhone/alpha/releases/download/os-stable/alpha-os-901-1.zip");

    const pilot = pixelBundleInputs(
      bundleFixture("https://github.com/AlphaPhone/alpha/releases/download/os-pilot/alpha-os-901-1.zip"),
    );
    expect(pilot.ota.tag).toBe("os-pilot");
    expect(pilot.ota.hostedOnVersioned).toBe(false);

    expect(isVersionedPixelTag("alpha-v1400")).toBe(true);
    expect(isVersionedPixelTag("alpha-os-alpha.901.1")).toBe(true);
    expect(isVersionedPixelTag("os-stable")).toBe(false);
    expect(isVersionedPixelTag("alpha-v0")).toBe(false);
  });

  it("rejects mismatched versioned tags, non-OS channel tags, fastboot asset collisions and malformed URLs", () => {
    const badUrls = [
      "https://github.com/AlphaPhone/alpha/releases/download/app-stable-alphacompute/alpha-os-901-1.zip",
      "https://github.com/AlphaPhone/alpha/releases/download/alpha-v1401/alpha-os-901-1.zip",
      "https://github.com/AlphaPhone/alpha/releases/download/alpha-os-alpha.902.1/alpha-os-901-1.zip",
      "https://github.com/AlphaPhone/alpha/releases/download/alpha-v1400/alpha-pixel10a-alpha.901.1-fastboot.zip",
      "https://github.com/AlphaPhone/alpha/releases/download/os-/alpha-os-901-1.zip",
      "https://github.com/AlphaPhone/alpha/releases/download/os-stable/nested/alpha-os-901-1.zip",
      "https://example.com/AlphaPhone/alpha/releases/download/os-stable/alpha-os-901-1.zip",
    ];
    for (const url of badUrls) {
      expect(() => pixelBundleInputs(bundleFixture(url)), url).toThrow(/canonical OTA URL/);
    }
  });

  it("authenticates nativeUi builds against suite-receipt.json headlessCoreSha256 and refuses mismatched or stray suite receipts", () => {
    const base = bundleFixture("https://github.com/AlphaPhone/alpha/releases/download/alpha-v1400/alpha-os-901-1.zip");
    const headlessCoreSha = shaOf("headless-core-apk");
    const suiteChecksums = `${headlessCoreSha}  alpha-core-headless-release.apk\n` +
      PIXEL_NATIVE_SUITE_ENTRIES.map(({ signedAsset }) => `${shaOf(signedAsset)}  ${signedAsset}\n`).join("");
    const suiteChecksumsSha256 = shaOf(suiteChecksums);
    const suiteManifestSha256 = shaOf("staged suite");
    const suite = {
      schema: "alpha-pixel-suite/v1",
      run: "48099492775",
      attempt: "1",
      sourceSha: base.source,
      versionCode: String(base.delivery.number),
      signerSha256: shaOf("alpha-release-signer"),
      headlessCoreApk: "alpha-core-headless-release.apk",
      headlessCoreSha256: headlessCoreSha, suiteChecksumsSha256,
      apkCount: 22,
    };
    const nativeInput = {
      ...base,
      build: { ...base.build, nativeUi: true as const, launcherSha256: headlessCoreSha, suiteChecksums, suiteManifestSha256 },
      sign: { ...base.sign, launcherSha256: headlessCoreSha, suiteChecksumsSha256, suiteManifestSha256 },
      suite,
    };
    const parsed = pixelBundleInputs(nativeInput);
    expect(parsed.apk.sha256).toBe(base.delivery.sha256);
    expect(parsed.nativeSuite?.headlessCoreSha256).toBe(headlessCoreSha);
    for (const mismatch of [{ sourceSha: "f".repeat(40) }, { versionCode: "1401" }, { apkCount: 23 }, { headlessCoreApk: "alpha-phone.apk" }]) {
      expect(() => pixelBundleInputs({ ...nativeInput, suite: { ...suite, ...mismatch } })).toThrow(/Different admitted/);
    }
    expect(parsed.ota.tag).toBe("alpha-v1400");

    expect(() => pixelBundleInputs({ ...nativeInput, sign: { ...nativeInput.sign, suiteManifestSha256: shaOf("other") } })).toThrow(/Different admitted/);
    expect(() => pixelBundleInputs({ ...nativeInput, build: { ...nativeInput.build, suiteChecksums: "tampered" } })).toThrow(/Different admitted/);
    expect(() => pixelBundleInputs({ ...nativeInput, suite: { ...suite, suiteChecksumsSha256: shaOf("other") } })).toThrow(/Different admitted/);
    expect(() => pixelBundleInputs({ ...nativeInput, suite: undefined })).toThrow(/Different admitted source or launcher/);
    expect(() => pixelBundleInputs({ ...nativeInput, suite: { ...suite, schema: "wrong/v1" } })).toThrow(/Different admitted source or launcher/);
    expect(() => pixelBundleInputs({ ...nativeInput, suite: { ...suite, headlessCoreSha256: shaOf("other-core") } })).toThrow(/Different admitted source or launcher/);
    expect(() => pixelBundleInputs({ ...nativeInput, sign: { ...base.sign, launcherSha256: base.delivery.sha256 } })).toThrow(/Different admitted source or launcher/);
    expect(() => pixelBundleInputs({ ...base, suite })).toThrow(/Different admitted source or launcher/);
    expect(() => pixelBundleInputs({ ...base, build: { ...base.build, nativeUi: false } })).toThrow(/Different admitted source or launcher/);
  });
});


describe('Resume a stable Pixel publication (spec/release/os.md, "Story: Publish a signed OS update")', () => {
  it("recovers an earlier protected publication before offering the next one, and refuses withdrawn, rewound or unavailable history", async () => {
    const objects = new Map<string, string>();
    const seen = new Set<string>();
    let unavailable = false;
    const reply = (body: string, status = 200) => Promise.resolve(new Response(body, { status }));
    const storage = vi.spyOn(globalThis, "fetch").mockImplementation((resource, options) => {
      const url = new URL(resource instanceof Request ? resource.url : resource);
      expect(new Headers(options?.headers).get("authorization")).toBe("Bearer test-publisher");
      if (unavailable) return reply("", 403);
      if (options?.method === "POST") {
        expect(url.searchParams.get("ifGenerationMatch")).toBe("0");
        const name = url.searchParams.get("name");
        if (!name || typeof options.body !== "string") return reply("", 400);
        if (objects.has(name)) return reply("", 403);
        objects.set(name, options.body);
        return reply("{}");
      }
      const value = objects.get(decodeURIComponent(url.pathname.split("/o/")[1]));
      return value === undefined ? reply("", 404) : reply(value);
    });
    const candidate = (build: number): PixelPublication => ({
      manifest: { sha256: shaOf("signed-" + build), buildTimestamp: build }, pins: {}, delivery: {}, build: {}, sign: {},
    });
    const first = candidate(1), second = candidate(2), third = candidate(3), fourth = candidate(4);
    let live: PixelPublication | undefined;
    let fail = "";
    let readbacks = 0;
    let bootstraps = 0;
    let enterRace: (() => void) | undefined;
    let raceBarrier: Promise<void> | undefined;
    let raced = 0;
    const published: number[] = [];
    const admittedBuilds: number[] = [];
    const port = {
      receipts: stablePublicationReceipts(() => "test-publisher"),
      channel: () => Promise.resolve(live && { ota: String(live.manifest.sha256), manifest: live.manifest }),
      open: () => { bootstraps++; return Promise.resolve(); },
      readback: (current: PixelPublication) => {
        readbacks++;
        return seen.has(String(current.manifest.sha256)) ? Promise.resolve() : Promise.reject(new Error("The published download is missing"));
      },
      admit: async (next: PixelPublication, prior?: PixelPublication) => {
        admittedBuilds.push(Number(next.manifest.buildTimestamp));
        if (raceBarrier && prior === undefined) throw new Error("Concurrent bootstrap was not expected");
        if (raceBarrier && raced < 2) {
          raced++;
          if (raced === 2) enterRace?.();
          await raceBarrier;
        }
        if (prior && Number(next.manifest.buildTimestamp) <= Number(prior.manifest.buildTimestamp)) throw new Error("SDK refused stale release");
      },
      publish: (next: PixelPublication) => {
        if (fail === "delete pointer") { live = undefined; return Promise.reject(new Error(fail)); }
        live = next;
        if (fail === "interrupted bundle") return Promise.reject(new Error(fail));
        if (!seen.has(String(next.manifest.sha256))) published.push(Number(next.manifest.buildTimestamp));
        seen.add(String(next.manifest.sha256));
        return Promise.resolve();
      },
    };
    try {
      unavailable = true;
      await expect(publishStable(first, port)).rejects.toThrow("403");
      expect(bootstraps).toBe(0);
      unavailable = false;
      fail = "interrupted bundle";
      await expect(publishStable(first, port)).rejects.toThrow(fail);
      expect(live).toEqual(first);
      fail = "";
      await publishStable(second, port);
      expect(published).toEqual([1, 2]);
      expect(bootstraps).toBe(1);
      fail = "delete pointer";
      await expect(publishStable(third, port)).rejects.toThrow(fail);
      expect(live).toBeUndefined();
      fail = "";
      await publishStable(fourth, port);
      expect(published).toEqual([1, 2, 3, 4]);
      await publishStable(fourth, port);
      expect(readbacks).toBe(1);
      seen.delete(String(fourth.manifest.sha256));
      await expect(publishStable(fourth, port)).rejects.toThrow("The published download is missing");
      expect(published).toEqual([1, 2, 3, 4]);
      seen.add(String(fourth.manifest.sha256));
      expect(bootstraps).toBe(1);
      live = first;
      await expect(publishStable(candidate(5), port)).rejects.toThrow("protected publication history");
      live = undefined;
      await expect(publishStable(candidate(5), port)).rejects.toThrow("protected publication history");
      expect(published).toEqual([1, 2, 3, 4]);
      live = fourth;
      await expect(publishStable(second, port)).rejects.toThrow("SDK refused stale release");
      live = { ...fourth, manifest: { ...fourth.manifest, buildTimestamp: 99 } };
      await expect(publishStable(candidate(5), port)).rejects.toThrow("protected publication history");
      live = fourth;
      raceBarrier = new Promise(resolve => { enterRace = resolve; });
      const contenders = await Promise.allSettled([publishStable(candidate(5), port), publishStable(candidate(6), port)]);
      expect(contenders.map(result => result.status).sort()).toEqual(["fulfilled", "rejected"]);
      expect(published.slice(0, 4)).toEqual([1, 2, 3, 4]);
      expect(published).toHaveLength(5);
      await publishStable(candidate(7), port);
      expect(published.at(-1)).toBe(7);

      const preparedUrls: string[] = [];
      const resolved = await publishStable(candidate(8), {
        ...port,
        prepare: (incoming, prior) => {
          expect(prior?.manifest.buildTimestamp).toBe(7);
          const url = "https://github.com/AlphaPhone/alpha/releases/download/alpha-v1408/alpha-os-8-1.zip";
          preparedUrls.push(url);
          return Promise.resolve({ ...incoming, manifest: { ...incoming.manifest, url } });
        },
      });
      expect(resolved.sha256).toBe(candidate(8).manifest.sha256);
      expect(preparedUrls).toEqual(["https://github.com/AlphaPhone/alpha/releases/download/alpha-v1408/alpha-os-8-1.zip"]);
      expect(live?.manifest.url).toBe(preparedUrls[0]);

      const nativeSuite = { schema: "alpha-pixel-suite/v1", headlessCoreSha256: shaOf("headless-core-9") };
      const nativeCandidate: PixelPublication = { ...candidate(9), suite: nativeSuite };
      admittedBuilds.length = 0;
      await publishStable(nativeCandidate, port);
      expect(admittedBuilds).toEqual([9]);
      expect(live?.suite).toEqual(nativeSuite);
      await publishStable(nativeCandidate, port);
      expect(readbacks).toBe(3);
    } finally { storage.mockRestore(); }
  });
});
