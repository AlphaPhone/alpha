import { createHash } from "node:crypto";
import { describe, expect, it, vi } from "vitest";
import { pixelBundleInputs } from "../src/commands/pixel-bundle.ts";
import { publishStable, stablePublicationReceipts, type PixelPublication } from "../src/commands/pixel-stable.ts";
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


describe('Resume a stable Pixel publication (spec/release/os.md, "Story: Publish a signed OS update")', () => {
  it("recovers an earlier protected publication before offering the next one, and refuses withdrawn, rewound or unavailable history", async () => {
    const objects = new Map<string, string>();
    const seen = new Set<string>();
    let unavailable = false;
    const storage = vi.spyOn(globalThis, "fetch").mockImplementation((resource, options) => {
      const rawUrl = typeof resource === "string" ? resource : resource instanceof URL ? resource.href : resource.url;
      const url = new URL(rawUrl);
      expect(new Headers(options?.headers).get("authorization")).toBe("Bearer test-publisher");
      if (unavailable) return Promise.resolve(new Response("", { status: 403 }));
      if (options?.method === "POST") {
        expect(url.searchParams.get("ifGenerationMatch")).toBe("0");
        const name = url.searchParams.get("name");
        if (!name || typeof options.body !== "string") return Promise.resolve(new Response("", { status: 400 }));
        if (objects.has(name)) return Promise.resolve(new Response("", { status: 403 }));
        objects.set(name, options.body);
        return Promise.resolve(new Response("{}"));
      }
      const value = objects.get(decodeURIComponent(url.pathname.split("/o/")[1]));
      return Promise.resolve(value === undefined ? new Response("", { status: 404 }) : new Response(value));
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
    const port = {
      receipts: stablePublicationReceipts(() => "test-publisher"),
      channel: () => Promise.resolve(live && { ota: String(live.manifest.sha256), manifest: live.manifest }),
      open: () => { bootstraps++; return Promise.resolve(); },
      readback: (current: PixelPublication) => {
        readbacks++;
        return seen.has(String(current.manifest.sha256))
          ? Promise.resolve()
          : Promise.reject(new Error("The published download is missing"));
      },
      admit: async (next: PixelPublication, prior?: PixelPublication) => {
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
    } finally { storage.mockRestore(); }
  });
});
