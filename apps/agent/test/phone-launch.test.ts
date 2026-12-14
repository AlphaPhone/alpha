// spec/agent/index.md, "A proposed device step goes through eliza's device-action module, and the phone says which steps it takes"
import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
import { launchFor, startRun } from "./phone.ts";

it("starts the test agent with Android's host context so owner proposals are visible", async () => {
  const run = await startRun();
  try {
    for (const extra of [undefined, { persistMemory: false }]) {
      const state = run.place(extra === undefined ? "ordinary" : "custom");
      const file = await launchFor(run.cloud, run.key, state, extra);
      expect(JSON.parse(readFileSync(file, "utf8"))).toMatchObject({ callerRole: "owner", hostContextRevision: 1 });
    }
  } finally {
    await run.stop();
  }
}, 90_000);
