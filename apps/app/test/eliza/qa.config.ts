import path from "node:path";
import { appVitestConfig } from "./vitest-base.ts";

const root = path.join(import.meta.dirname, "../..");

/**
 * The QA lever's one run file (`pnpm cli qa run`), on the app's own Vitest project as its journeys run (vitest.config.ts):
 * the same transforms, the same module cache and eliza's clients on the app's one copy of Effect and of Capacitor. It
 * has no global setup, since the lever's services outlive a run, and no test of the app is among its files.
 */
export default appVitestConfig(root, {
  tests: ["test/eliza/qa.run.tsx"],
  generated: false,
  test: {
    setupFiles: ["./test/fakes/system-startup.ts"],
    testTimeout: 3_600_000,
    hookTimeout: 600_000,
  },
});
