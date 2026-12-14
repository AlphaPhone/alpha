import fs from "node:fs";
import path from "node:path";
import { project } from "vibestack/testing/vitest";
import type { Plugin } from "vitest/config";

const root = import.meta.dirname;
const checkout = fs.realpathSync.native(path.join(root, "../../.eliza"));
const pin = fs.readFileSync(path.join(root, "../../eliza.lock.json"), "utf8");

const linkedEliza = {
  name: "alpha-cli-linked-eliza",
  configureVitest({ defineCacheKeyGenerator }) {
    defineCacheKeyGenerator(({ sourceCode }) => sourceCode.includes("@elizaos/") ? `${checkout}\0${pin}` : undefined);
  },
} satisfies Plugin;

export default project({ root, plugins: [linkedEliza] });
