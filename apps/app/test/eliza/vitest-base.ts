import { createHash } from "node:crypto";
import fs from "node:fs";
import path from "node:path";
import tailwindcss from "@tailwindcss/vite";
import { project } from "vibestack/testing/vitest";
import { defineConfig, mergeConfig, type ViteUserConfig } from "vitest/config";

/** Shared Vitest configuration for `@repo/app` and its QA runner over the linked `.eliza` checkout. */
export function appVitestConfig(
  root: string,
  options: { readonly tests?: readonly string[]; readonly generated?: boolean; readonly test?: ViteUserConfig["test"] } = {},
) {
  const base = project({
    root,
    plugins: [tailwindcss()],
    ...(options.tests === undefined ? {} : { tests: [...options.tests] }),
    ...(options.generated === undefined ? {} : { generated: options.generated }),
  });
  const checkout = fs.realpathSync.native(path.join(root, "../../.eliza"));
  const cacheKey = createHash("sha256").update(checkout).update(fs.readFileSync(path.join(root, "../../eliza.lock.json"))).digest("hex");
  const eliza = new RegExp(`^${checkout.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}`);
  return defineConfig(async (env) => mergeConfig(typeof base === "function" ? await base(env) : await base, {
    resolve: { dedupe: ["effect", "vibelang-runtime", "@capacitor/core"] },
    test: {
      fsModuleCachePath: `.cache/vitest/modules/${cacheKey}`,
      env: { ELIZA_DEV_ALLOW_TEST_MOCKS: "1" },
      setupFiles: ["./test/fakes/system-startup.ts"],
      server: { deps: { inline: [eliza] } },
      ...options.test,
    },
  }));
}
