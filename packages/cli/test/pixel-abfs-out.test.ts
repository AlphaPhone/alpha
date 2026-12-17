import { existsSync, mkdirSync, writeFileSync } from "node:fs";
import { lstat, mkdir, mkdtemp, readFile, readlink, rm, symlink, writeFile } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { Effect } from "effect";
import { describe, expect, it } from "vitest";
import {
  ABFS_OUT_MIN_FREE_BYTES,
  PIXEL_BUILD_DIST_DIR,
  abfsOutCacheKey,
  importAbfsTree,
  parseAbfsOutManifest,
  pixelBuildProcessEnvironment,
  restoreAbfsOutCache,
  runFailClosedPair,
  runPixelMakeWithAbfsFallback,
  saveAbfsOutCache,
  uploadResumableFile,
  withRestoredOutVerificationGuard,
} from "../src/commands/pixel-release.ts";

async function withTempDir(run: (dir: string) => Promise<void>): Promise<void> {
  const dir = await mkdtemp(path.join(os.tmpdir(), "alpha-pixel-abfs-out-"));
  try {
    await run(dir);
  } finally {
    await rm(dir, { recursive: true, force: true });
  }
}

describe('Pixel ABFS persistent out/ cache, env hygiene, and parallel signing (spec/app/image/index.md, "Story: Stage Alpha into an image")', () => {
  it("sanitizes the build process environment with fixed DIST_DIR and strips volatile host variables", () => {
    const env = pixelBuildProcessEnvironment({
      baseEnv: {
        PATH: "/opt/alpha-abfs/bin:/usr/bin:/bin",
        HOME: "/root",
        USER: "operator",
        JAVA_HOME: "/usr/lib/jvm/java-21",
        INVOCATION_ID: "volatile-systemd-id",
        SSH_CONNECTION: "10.0.0.1 12345 10.0.0.2 22",
        GITHUB_RUN_ID: "99999",
        TMPDIR: "/tmp/random-12345",
        ALPHA_OS_RELEASE_KEYS_PART1_B64: "secret",
      },
      buildNumber: "alpha.42.1",
      buildDateUtc: "1797000000",
      abfs: true,
    });
    expect(env).toEqual({
      PATH: "/opt/alpha-abfs/bin:/usr/bin:/bin",
      HOME: "/root",
      USER: "abfs-builder",
      SHELL: "/bin/bash",
      TERM: "dumb",
      LANG: "C.UTF-8",
      LC_ALL: "C",
      TMPDIR: "/tmp",
      JAVA_HOME: "/usr/lib/jvm/java-21",
      BUILD_NUMBER: "alpha.42.1",
      BUILD_DATETIME: "1797000000",
      DIST_DIR: PIXEL_BUILD_DIST_DIR,
      SOONG_NINJA: "ninjago",
      BUILD_HOSTNAME: "abfs-builder",
      BUILD_USERNAME: "abfs-builder",
      SKIP_ABFS_COERCE: "1",
    });
    expect(PIXEL_BUILD_DIST_DIR).toBe("out/dist");
  });

  it("isolates ABFS out/ cache keys by sourceKey, purpose, and nativeUi and validates manifests strictly", () => {
    const sourceA = "a".repeat(64);
    const sourceB = "b".repeat(64);
    const releaseMono = abfsOutCacheKey({ sourceKey: sourceA, purpose: "release", nativeUi: false });
    const releaseNative = abfsOutCacheKey({ sourceKey: sourceA, purpose: "release", nativeUi: true });
    const qualMono = abfsOutCacheKey({ sourceKey: sourceA, purpose: "qualification", nativeUi: false });
    const otherSource = abfsOutCacheKey({ sourceKey: sourceB, purpose: "release", nativeUi: false });
    expect(new Set([releaseMono, releaseNative, qualMono, otherSource]).size).toBe(4);

    const hash = "0123456789abcdef0123456789abcdef01234567";
    const expected = { outKey: releaseMono, sourceKey: sourceA, purpose: "release" as const, nativeUi: false };
    expect(parseAbfsOutManifest({
      schema: "alpha-pixel-abfs-out/v1",
      ...expected,
      outHash: hash,
      buildNumber: "alpha.10.1",
      savedAt: "2026-12-16T00:00:00.000Z",
    }, expected)).toMatchObject({ outHash: hash, buildNumber: "alpha.10.1" });

    expect(() => parseAbfsOutManifest({
      schema: "alpha-pixel-abfs-out/v1",
      ...expected,
      purpose: "qualification",
      outHash: hash,
      buildNumber: "alpha.10.1",
      savedAt: "2026-12-16T00:00:00.000Z",
    }, expected)).toThrow("Invalid cached ABFS out manifest");

    expect(() => parseAbfsOutManifest({
      schema: "alpha-pixel-abfs-out/v1",
      ...expected,
      outHash: "not-a-sha1",
      buildNumber: "alpha.10.1",
      savedAt: "2026-12-16T00:00:00.000Z",
    }, expected)).toThrow();
  });

  it("restores cached CASFS out/, scrubs volatile identity files, and falls back cleanly on corruption or error", async () => {
    await withTempDir(async (dir) => {
      const sourceKey = "a".repeat(64);
      const outKey = abfsOutCacheKey({ sourceKey, purpose: "release", nativeUi: false });
      const expected = { outKey, sourceKey, purpose: "release" as const, nativeUi: false };
      const manifestPath = path.join(dir, `out-${outKey}.json`);
      const outDir = path.join(dir, "out");
      const hash = "abcdef0123456789abcdef0123456789abcdef01";

      await writeFile(manifestPath, JSON.stringify({
        schema: "alpha-pixel-abfs-out/v1",
        ...expected,
        outHash: hash,
        buildNumber: "alpha.50.1",
        savedAt: "2026-12-16T00:00:00.000Z",
      }));

      const restored = await restoreAbfsOutCache({
        manifestPath,
        outDir,
        expected,
        log: () => {},
        setHash: (givenHash, targetDir) => {
          expect(givenHash).toBe(hash);
          expect(targetDir).toBe(outDir);
          mkdirSync(path.join(targetDir, "dist"), { recursive: true });
          mkdirSync(path.join(targetDir, "soong/.temp"), { recursive: true });
          mkdirSync(path.join(targetDir, "soong/.intermediates/keep"), { recursive: true });
          mkdirSync(path.join(targetDir, "target/product/stallion/obj/PACKAGING/target_files_intermediates"), { recursive: true });
          mkdirSync(path.join(targetDir, "target/product/stallion/product/priv-app/AlphaPhone"), { recursive: true });
          mkdirSync(path.join(targetDir, "target/product/stallion/product/priv-app/ElizaSystemUpdater"), { recursive: true });
          writeFileSync(path.join(targetDir, "dist/old-target-files.zip"), "old-dist");
          writeFileSync(path.join(targetDir, ".lock"), "locked");
          writeFileSync(path.join(targetDir, "error.log.1"), "old error");
          writeFileSync(path.join(targetDir, "soong/build_number.txt"), "alpha.50.1");
          writeFileSync(path.join(targetDir, "build_date.txt"), "1797000000");
          writeFileSync(path.join(targetDir, "target/product/stallion/product.img"), "old");
          writeFileSync(path.join(targetDir, "target/product/stallion/vbmeta.img"), "old");
          writeFileSync(path.join(targetDir, "soong/.intermediates/keep/obj.o"), "reusable");
        },
      });
      expect(restored).toBe(true);
      expect(existsSync(path.join(outDir, ".lock"))).toBe(false);
      expect(existsSync(path.join(outDir, "dist"))).toBe(false);
      expect(existsSync(path.join(outDir, "error.log.1"))).toBe(false);
      expect(existsSync(path.join(outDir, "soong/.temp"))).toBe(false);
      expect(existsSync(path.join(outDir, "soong/build_number.txt"))).toBe(false);
      expect(existsSync(path.join(outDir, "build_date.txt"))).toBe(false);
      expect(existsSync(path.join(outDir, "target/product/stallion/obj/PACKAGING/target_files_intermediates"))).toBe(false);
      expect(existsSync(path.join(outDir, "target/product/stallion/product.img"))).toBe(false);
      expect(existsSync(path.join(outDir, "target/product/stallion/vbmeta.img"))).toBe(false);
      expect(existsSync(path.join(outDir, "target/product/stallion/product/priv-app/AlphaPhone"))).toBe(false);
      expect(existsSync(path.join(outDir, "target/product/stallion/product/priv-app/ElizaSystemUpdater"))).toBe(false);
      expect(existsSync(path.join(outDir, "soong/.intermediates/keep/obj.o"))).toBe(true);

      await writeFile(manifestPath, "{corrupt json");
      const badRestore = await restoreAbfsOutCache({
        manifestPath,
        outDir,
        expected,
        log: () => {},
        setHash: () => {
          throw new Error("should not be called");
        },
      });
      expect(badRestore).toBe(false);
      expect(existsSync(manifestPath)).toBe(false);
      expect(existsSync(outDir)).toBe(false);

      await writeFile(manifestPath, JSON.stringify({
        schema: "alpha-pixel-abfs-out/v1",
        ...expected,
        outHash: hash,
        buildNumber: "alpha.50.1",
        savedAt: "2026-12-16T00:00:00.000Z",
      }));
      const failedSetHash = await restoreAbfsOutCache({
        manifestPath,
        outDir,
        expected,
        log: () => {},
        setHash: () => {
          throw new Error("missing CAS blob");
        },
      });
      expect(failedSetHash).toBe(false);
      expect(existsSync(manifestPath)).toBe(false);
      expect(existsSync(outDir)).toBe(false);
    });
  });

  it("retries make once with clean out/ after a restored-out failure and invalidates restored out/ on post-build verification failure", async () => {
    const events: string[] = [];
    let attempts = 0;
    const usedRestoredAfterRetry = await runPixelMakeWithAbfsFallback({
      restoredOut: true,
      log: () => {},
      prepareDist: () => {
        events.push("prepareDist");
        return Promise.resolve();
      },
      resetOut: () => {
        events.push("resetOut");
        return Promise.resolve();
      },
      runMake: () => {
        attempts += 1;
        events.push(`make-${attempts}`);
        if (attempts === 1) throw new Error("stale incremental graph");
      },
    });
    expect(usedRestoredAfterRetry).toBe(false);
    expect(events).toEqual(["prepareDist", "make-1", "resetOut", "prepareDist", "make-2"]);

    const usedRestoredCleanSuccess = await runPixelMakeWithAbfsFallback({
      restoredOut: true,
      log: () => {},
      prepareDist: () => Promise.resolve(),
      resetOut: () => Promise.reject(new Error("must not reset")),
      runMake: () => {},
    });
    expect(usedRestoredCleanSuccess).toBe(true);

    let resetCalled = 0;
    await expect(withRestoredOutVerificationGuard({
      usedRestoredOut: true,
      log: () => {},
      resetOut: () => {
        resetCalled += 1;
        return Promise.resolve();
      },
      verify: () => Promise.reject(new Error("launcher-check failed on stale out")),
    })).rejects.toThrow("launcher-check failed on stale out");
    expect(resetCalled).toBe(1);

    await expect(withRestoredOutVerificationGuard({
      usedRestoredOut: true,
      log: () => {},
      resetOut: () => Promise.reject(new Error("reset failed")),
      verify: () => Promise.reject(new Error("original verification error")),
    })).rejects.toThrow("original verification error");

    let cleanResetCalled = 0;
    await expect(withRestoredOutVerificationGuard({
      usedRestoredOut: false,
      log: () => {},
      resetOut: () => {
        cleanResetCalled += 1;
        return Promise.resolve();
      },
      verify: () => Promise.reject(new Error("clean build verification failure")),
    })).rejects.toThrow("clean build verification failure");
    expect(cleanResetCalled).toBe(0);

    let cleanAttempts = 0;
    await expect(runPixelMakeWithAbfsFallback({
      restoredOut: false,
      log: () => {},
      prepareDist: () => Promise.resolve(),
      resetOut: () => Promise.reject(new Error("must not reset clean build")),
      runMake: () => {
        cleanAttempts += 1;
        throw new Error("real compile failure");
      },
    })).rejects.toThrow("real compile failure");
    expect(cleanAttempts).toBe(1);
  });

  it("saves verified CASFS out/ snapshots atomically and prunes stale manifests when free space is low", async () => {
    await withTempDir(async (dir) => {
      const stateDir = path.join(dir, "state");
      const outDir = path.join(dir, "out");
      await mkdir(stateDir, { recursive: true });
      await mkdir(path.join(outDir, "dist"), { recursive: true });
      await mkdir(path.join(outDir, "soong/.temp"), { recursive: true });
      await mkdir(path.join(outDir, "target/product/stallion/obj/PACKAGING/target_files_intermediates"), { recursive: true });
      await writeFile(path.join(outDir, "dist/target-files.zip"), "zip");
      await writeFile(path.join(outDir, ".lock"), "lock");
      await writeFile(path.join(outDir, "error.log"), "err");
      await writeFile(path.join(outDir, "keep.txt"), "ok");

      const sourceKey = "c".repeat(64);
      const outKey = abfsOutCacheKey({ sourceKey, purpose: "release", nativeUi: false });
      const expected = { outKey, sourceKey, purpose: "release" as const, nativeUi: false };
      const manifestPath = path.join(stateDir, `out-${outKey}.json`);
      const staleManifest = path.join(stateDir, `out-${"d".repeat(64)}.json`);
      await writeFile(staleManifest, "{}");

      const skipped = await saveAbfsOutCache({
        stateDir,
        manifestPath,
        outDir,
        cacheRoot: dir,
        expected,
        buildNumber: "alpha.60.1",
        freeBytes: () => Promise.resolve(ABFS_OUT_MIN_FREE_BYTES - 1),
        captureHash: () => {
          throw new Error("must not hash when disk is low");
        },
        log: () => {},
      });
      expect(skipped).toBe(false);
      expect(existsSync(staleManifest)).toBe(false);
      expect(existsSync(manifestPath)).toBe(false);

      const outHash = "1234567890abcdef1234567890abcdef12345678";
      const saved = await saveAbfsOutCache({
        stateDir,
        manifestPath,
        outDir,
        cacheRoot: dir,
        expected,
        buildNumber: "alpha.60.1",
        freeBytes: () => Promise.resolve(ABFS_OUT_MIN_FREE_BYTES),
        captureHash: () => outHash,
        log: () => {},
      });
      expect(saved).toBe(true);
      expect(existsSync(path.join(outDir, ".lock"))).toBe(false);
      expect(existsSync(path.join(outDir, "dist"))).toBe(false);
      expect(existsSync(path.join(outDir, "error.log"))).toBe(false);
      expect(existsSync(path.join(outDir, "soong/.temp"))).toBe(false);
      expect(existsSync(path.join(outDir, "target/product/stallion/obj/PACKAGING/target_files_intermediates"))).toBe(false);
      expect(existsSync(path.join(outDir, "keep.txt"))).toBe(true);
      const stored = JSON.parse(await readFile(manifestPath, "utf8")) as Record<string, unknown>;
      expect(parseAbfsOutManifest(stored, expected)).toMatchObject({ outHash, buildNumber: "alpha.60.1" });
    });
  });

  it("runs fail-closed concurrent pairs, aborting and waiting for the sibling before rethrowing", async () => {
    expect(await runFailClosedPair(() => Promise.resolve("checks-ok"), () => Promise.resolve("img-ok"))).toEqual(["checks-ok", "img-ok"]);

    let siblingAborted = false;
    let siblingSettled = false;
    await expect(runFailClosedPair(
      async () => {
        await Effect.runPromise(Effect.sleep("10 millis"));
        throw new Error("post-sign verification refused");
      },
      async (signal) => {
        await new Promise<void>((resolve) => {
          signal.addEventListener("abort", () => {
            siblingAborted = true;
            void Effect.runPromise(Effect.sleep("20 millis")).then(() => {
              siblingSettled = true;
              resolve();
            });
          }, { once: true });
        });
      },
    )).rejects.toThrow("post-sign verification refused");
    expect(siblingAborted).toBe(true);
    expect(siblingSettled).toBe(true);
  });

  it("imports a pristine AOSP tree in parallel, preserving symlinks and skipping out/ and vendor/alphaphone", async () => {
    await withTempDir(async (dir) => {
      const src = path.join(dir, "aosp");
      const dst = path.join(dir, "aosp-abfs");
      await mkdir(path.join(src, ".repo/manifests"), { recursive: true });
      await mkdir(path.join(src, "frameworks/base"), { recursive: true });
      await mkdir(path.join(src, "vendor/google_devices"), { recursive: true });
      await mkdir(path.join(src, "vendor/alphaphone"), { recursive: true });
      await mkdir(path.join(src, "out"), { recursive: true });
      await mkdir(dst, { recursive: true });

      await writeFile(path.join(src, ".repo/manifests/default.xml"), "<manifest/>", "utf8");
      await symlink("manifests/default.xml", path.join(src, ".repo/manifest.xml"));
      await writeFile(path.join(src, "frameworks/base/hello.txt"), "hello", "utf8");
      await writeFile(path.join(src, "vendor/google_devices/blob.bin"), "blob", "utf8");
      await writeFile(path.join(src, "vendor/alphaphone/skip.txt"), "skip", "utf8");
      await writeFile(path.join(src, "out/skip.txt"), "skip", "utf8");
      await writeFile(path.join(src, "Android.bp"), "// root", "utf8");

      await importAbfsTree(src, dst, 4);

      expect(await readFile(path.join(dst, "Android.bp"), "utf8")).toBe("// root");
      expect(await readFile(path.join(dst, "frameworks/base/hello.txt"), "utf8")).toBe("hello");
      expect(await readFile(path.join(dst, "vendor/google_devices/blob.bin"), "utf8")).toBe("blob");
      expect((await lstat(path.join(dst, ".repo/manifest.xml"))).isSymbolicLink()).toBe(true);
      expect(await readlink(path.join(dst, ".repo/manifest.xml"))).toBe("manifests/default.xml");
      expect(existsSync(path.join(dst, "vendor/alphaphone"))).toBe(false);
      expect(existsSync(path.join(dst, "out"))).toBe(false);
    });
  });

  it("retries transient resumable upload network errors and surfaces fetch error causes", async () => {
    await withTempDir(async (dir) => {
      const file = path.join(dir, "payload.bin");
      const content = Buffer.alloc(300 * 1024, 0x61);
      await writeFile(file, content);

      let postAttempts = 0;
      let putAttempts = 0;
      const fakeFetch: typeof fetch = (_input, init) => {
        if (init?.method === "POST") {
          postAttempts += 1;
          if (postAttempts === 1) {
            return Promise.reject(Object.assign(new TypeError("fetch failed"), { cause: Object.assign(new Error("socket hang up"), { code: "ECONNRESET" }) }));
          }
          return Promise.resolve(new Response(null, { status: 200, headers: { location: "https://storage.googleapis.com/upload/session/1" } }));
        }
        putAttempts += 1;
        const headers = new Headers(init?.headers);
        const range = headers.get("Content-Range") ?? "";
        if (putAttempts === 1) {
          return Promise.reject(Object.assign(new TypeError("fetch failed"), { cause: Object.assign(new Error("reset"), { code: "ECONNRESET" }) }));
        }
        if (range.startsWith("bytes */")) {
          return Promise.resolve(new Response(null, { status: 308 }));
        }
        if (range === `bytes 0-${256 * 1024 - 1}/${content.length}`) {
          return Promise.resolve(new Response(null, { status: 308, headers: { range: `bytes=0-${256 * 1024 - 1}` } }));
        }
        return Promise.resolve(new Response(JSON.stringify({ bucket: "b", name: "o", generation: "42", size: String(content.length) }), { status: 200 }));
      };

      const stored = await uploadResumableFile({
        file,
        bucket: "b",
        object: "o",
        authorization: () => Promise.resolve({ Authorization: "Bearer tok" }),
        fetchImpl: fakeFetch,
        chunkBytes: 256 * 1024,
        retryDelayMs: 0,
      });
      expect(stored.generation).toBe("42");
      expect(stored.bytes).toBe(content.length);
      expect(postAttempts).toBe(2);
      expect(putAttempts).toBe(4);

      const alwaysFail: typeof fetch = () =>
        Promise.reject(Object.assign(new TypeError("fetch failed"), { cause: Object.assign(new Error("closed"), { code: "ECONNRESET" }) }));
      await expect(uploadResumableFile({
        file,
        bucket: "b",
        object: "o",
        authorization: () => Promise.resolve({ Authorization: "Bearer tok" }),
        fetchImpl: alwaysFail,
        chunkBytes: 256 * 1024,
        retryDelayMs: 0,
      })).rejects.toThrow("ECONNRESET");
    });
  }, 30_000);
});
