import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";
import tailwindcss from "@tailwindcss/vite";
import type {} from "@vitest/browser-playwright";
import { project } from "vibestack/testing/vitest";
import { defineConfig, mergeConfig, type Plugin } from "vitest/config";

const base = project({ root: import.meta.dirname, plugins: [tailwindcss()] });
const checkout = fs.realpathSync.native(path.join(import.meta.dirname, "../../.eliza"));

/**
 * Where the linked eliza packages really are, and how the module cache keeps up with them. Vitest runs their files as
 * this package's own, not as a dependency Node loads, and caches each transformed module under its path and its
 * source: a file of eliza's is under its checkout's path, so a new pin is a new entry, but one of Alpha's that imports
 * `@elizaos/…` is cached with that checkout's path written into its imports. Such a file's key names the checkout too,
 * and every other file of Alpha's keeps its entry across pins.
 */
export const linkedEliza = {
  inline: new RegExp(`^${checkout.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}`),
  plugin: {
    name: "alpha-linked-eliza",
    configureVitest({ defineCacheKeyGenerator }) {
      defineCacheKeyGenerator(({ sourceCode }) => sourceCode.includes("@elizaos/") ? checkout : undefined);
    },
  } satisfies Plugin,
};

/**
 * Each fork compiles the app and eliza's clients on its own, so the forks are bounded by memory as well as by cores:
 * one per 3 GiB, and never more than Vitest's own default of a core less than the machine has.
 */
const maxWorkers = Math.max(1, Math.min(os.availableParallelism() - 1, Math.floor(os.totalmem() / 3 / 2 ** 30)));

/**
 * The journeys over eliza's real agent and cloud ask the run's setup for them (@repo/eliza-harness/owned). eliza's clients are
 * linked from their own checkout: as in the page (vite.config.ts), they run on this package's one copy of Effect and
 * of Capacitor, so that a schema or an error of theirs is one Alpha's code can read. Chromium's page connects only once
 * Vite's first dependency optimization has scanned and bundled every browser journey's imports, which compiles the
 * project's `.vibe` sources once; on a cold cache and a busy CI runner that takes over Vitest's minute (72 s in run
 * 45913123689), so the browser journeys wait up to three minutes for it.
 */
export default defineConfig(async (env) => mergeConfig(typeof base === "function" ? await base(env) : await base, {
  plugins: [linkedEliza.plugin],
  resolve: { dedupe: ["effect", "vibelang-runtime", "@capacitor/core"] },
  test: {
    maxWorkers,
    env: { ELIZA_DEV_ALLOW_TEST_MOCKS: "1" },
    globalSetup: [fileURLToPath(import.meta.resolve("@repo/eliza-harness"))],
    setupFiles: ["./test/fakes/system-startup.ts"],
    server: { deps: { inline: [linkedEliza.inline] } },
    browser: {
      connectTimeout: 180_000,
    },
  },
}));
