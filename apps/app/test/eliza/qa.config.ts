import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import tailwindcss from "@tailwindcss/vite";
import { project } from "vibestack/testing/vitest";
import { defineConfig, mergeConfig } from "vitest/config";

const root = path.join(import.meta.dirname, "../..");
const base = project({ root, tests: ["test/eliza/qa.run.tsx"], plugins: [tailwindcss()], generated: false });
const checkout = fs.realpathSync.native(path.join(root, "../../.eliza"));
const cacheKey = createHash("sha256").update(checkout).update(fs.readFileSync(path.join(root, "../../eliza.lock.json"))).digest("hex");
const eliza = new RegExp(`^${checkout.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}`);

/**
 * The QA lever's one run file (`pnpm cli qa run`), on the app's own Vitest project as its journeys run (vitest.config.ts):
 * the same transforms, the same module cache and eliza's clients on the app's one copy of Effect and of Capacitor. It
 * has no global setup, since the lever's services outlive a run, and no test of the app is among its files.
 */
export default defineConfig(async (env) => mergeConfig(typeof base === "function" ? await base(env) : await base, {
  resolve: { dedupe: ["effect", "vibelang-runtime", "@capacitor/core"] },
  test: {
    fsModuleCachePath: `.cache/vitest/modules/${cacheKey}`,
    env: { ELIZA_DEV_ALLOW_TEST_MOCKS: "1" },
    setupFiles: ["./test/fakes/system-startup.ts"],
    server: { deps: { inline: [eliza] } },
    testTimeout: 3_600_000,
    hookTimeout: 600_000,
  },
}));
