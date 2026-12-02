import { fileURLToPath } from "node:url";
import type {} from "@vitest/browser-playwright";
import { appVitestConfig } from "./test/eliza/vitest-base.ts";

/**
 * The journeys over eliza's real agent and cloud ask the run's setup for them (@repo/eliza-harness/owned). eliza's clients are
 * linked from their own checkout: as in the page (vite.config.ts), they run on this package's one copy of Effect and
 * of Capacitor, so that a schema or an error of theirs is one Alpha's code can read. Chromium's page connects only once
 * Vite's first dependency optimization has scanned and bundled every browser journey's imports, which compiles the
 * project's `.vibe` sources once; on a cold cache and a busy CI runner that takes over Vitest's minute (72 s in run
 * 45913123689), so the browser journeys wait up to three minutes for it.
 */
export default appVitestConfig(import.meta.dirname, {
  test: {
    globalSetup: [fileURLToPath(import.meta.resolve("@repo/eliza-harness"))],
    browser: {
      connectTimeout: 180_000,
    },
  },
});
