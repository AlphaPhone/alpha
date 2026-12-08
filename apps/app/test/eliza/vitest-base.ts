import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import tailwindcss from "@tailwindcss/vite";
import { project } from "vibestack/testing/vitest";
import { localOcr } from "../../scripts/ocr-assets.ts";
import { defineConfig, mergeConfig, type Plugin, type ViteUserConfig } from "vitest/config";

/**
 * Each fork compiles the app and eliza's clients on its own, so the forks are bounded by memory as well as by cores:
 * one per 3 GiB the process may use (a container's or a remote box's limit, where one is set), and never more than
 * Vitest's own default of a core less than the machine has.
 */
const memory = Math.min(os.totalmem(), process.constrainedMemory() || Number.POSITIVE_INFINITY);
const maxWorkers = Math.max(1, Math.min(os.availableParallelism() - 1, Math.floor(memory / 3 / 2 ** 30)));

/**
 * Shared Vitest configuration for `@repo/app` and its QA runner over the linked `.eliza` checkout. Vitest runs eliza's
 * files as this package's own, not as a dependency Node loads, and caches each transformed module under its path and
 * its source: a file of eliza's is under its checkout's path, so a new pin is a new entry, but one of Alpha's that
 * imports `@elizaos/…` is cached with that checkout's layout written into its imports. Such a file's key names the
 * checkout and the pin too, and every other file of Alpha's keeps its entry across pins.
 */
export function appVitestConfig(
  root: string,
  options: { readonly tests?: readonly string[]; readonly generated?: boolean; readonly test?: ViteUserConfig["test"] } = {},
) {
  const base = project({
    root,
    plugins: [tailwindcss(), localOcr()],
    ...(options.tests === undefined ? {} : { tests: [...options.tests] }),
    ...(options.generated === undefined ? {} : { generated: options.generated }),
  });
  const checkout = fs.realpathSync.native(path.join(root, "../../.eliza"));
  const pin = fs.readFileSync(path.join(root, "../../eliza.lock.json"), "utf8");
  const eliza = new RegExp(`^${checkout.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}`);
  const linkedEliza = {
    name: "alpha-linked-eliza",
    configureVitest({ defineCacheKeyGenerator }) {
      defineCacheKeyGenerator(({ sourceCode }) => sourceCode.includes("@elizaos/") ? `${checkout}\0${pin}` : undefined);
    },
  } satisfies Plugin;
  return defineConfig(async (env) => mergeConfig(typeof base === "function" ? await base(env) : await base, {
    plugins: [linkedEliza],
    resolve: { dedupe: ["effect", "vibelang-runtime", "@capacitor/core"] },
    test: {
      maxWorkers,
      env: { ELIZA_DEV_ALLOW_TEST_MOCKS: "1" },
      setupFiles: ["./test/fakes/system-startup.ts"],
      server: { deps: { inline: [eliza] } },
      ...options.test,
    },
  }));
}
