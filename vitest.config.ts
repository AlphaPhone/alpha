// The tools' own tests: vibestack/{testing,stories,design,emulate,qa,remote}/test. Mirrored gen/*.effect.vibe adapters are tested by their owning packages.
import { defineConfig } from "vitest/config";
import { project } from "./vibestack/testing/vitest.ts";

const base = project({
  root: import.meta.dirname,
  tests: [
    "vibestack/testing/test/*.test.ts",
    "vibestack/stories/test/*.test.ts",
    "vibestack/design/test/*.test.ts",
    "vibestack/emulate/test/*.test.ts",
    "vibestack/qa/test/*.test.ts",
    "vibestack/remote/test/*.test.ts",
    "test/*.test.ts",
  ],
  generated: false,
});

export default defineConfig(async (env) => {
  const config = typeof base === "function" ? await base(env) : await base;
  return { ...config, test: { ...config.test, maxConcurrency: 6 } };
});
