import { createHash } from "node:crypto";
import { realpathSync } from "node:fs";
import { checkout } from "@repo/eliza-harness";
import { project } from "vibestack/testing/vitest";
import { defineConfig, mergeConfig } from "vitest/config";

/** eliza's client runs as this package's own code, on its one copy of Effect, so the schemas it exports decode here. */
const linked = (directory: string) => new RegExp(`^${RegExp.escape(directory)}`);

const base = project({ root: import.meta.dirname });

export default defineConfig(async (env) => {
  const root = realpathSync.native(new URL("../../.eliza", import.meta.url));
  const elizaCache = createHash("sha256").update(JSON.stringify([checkout().commit, root])).digest("hex");
  return mergeConfig(typeof base === "function" ? await base(env) : await base, {
    resolve: { dedupe: ["effect", "vibelang-runtime"] },
    test: {
      fsModuleCachePath: `.cache/vitest/modules/${elizaCache}`,
      server: { deps: { inline: [linked(root)] } },
    },
  });
});
