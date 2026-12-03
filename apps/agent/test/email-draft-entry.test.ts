// spec/agent/index.md, "Story: Run Alpha's agent on the phone"; spec/agent/index.md, "Inbox reads today's incoming mail or important reply candidates through the connected account"
import type { AgentPlugin } from "@elizaos/agent-host";
import { describe, expect, it } from "vitest";
import { entrySource } from "../src/main.vibe";
import { withInboxReads } from "../src/plugins/inbox.vibe";
import type { AgentAction } from "../src/plugins/types.ts";

type Handle = (...args: Parameters<AgentAction["handler"]>) => ReturnType<AgentAction["handler"]>;

describe("agent pack entry Inbox wrapper", () => {
  it("wraps @elizaos/plugin-inbox with the phone's Inbox reads and leaves INBOX_COMPOSE_EMAIL's draft handoff as Eliza returns it", async () => {
    const source = entrySource(
      ["@elizaos/plugin-inbox", "@elizaos/plugin-workflow"],
      [],
      { name: "alpha-apps", module: "alphaAppsModuleWith" },
    );
    expect(source).toContain("withInboxReads(plugin0.default ?? plugin0.plugin)");
    expect(source).toContain("startedLater(plugin1.default ?? plugin1.plugin)");

    const values = {
      mode: "local-compose",
      targetId: "inbox",
      emailDraft: { version: 1, requestMessageId: "00000000-0000-4000-8000-000000000001", to: ["bo@example.com"], subject: "Lunch", body: "Noon?" },
    };
    const answer = { success: true, text: "The draft opens in the requesting phone's Inbox composer.", values, data: { actionName: "INBOX_COMPOSE_EMAIL", values } };
    const compose = { name: "INBOX_COMPOSE_EMAIL", description: "Compose", similes: [], examples: [], validate: () => Promise.resolve(true), handler: () => Promise.resolve(answer) } as unknown as AgentAction;
    const read = { ...compose, name: "INBOX_READ", description: "Read" } as AgentAction;
    const composeHandler = compose.handler;
    const plugin = withInboxReads(withInboxReads({ name: "@elizaos/plugin-inbox", description: "Inbox", actions: [read, compose] } as AgentPlugin));

    expect(plugin.actions?.[1]).toBe(compose);
    expect(compose.handler).toBe(composeHandler);
    expect(await (compose.handler as Handle)(...([] as unknown as Parameters<Handle>))).toEqual(answer);
    expect(plugin.actions?.[0]?.parameters?.filter(({ name }) => name === "purpose")).toHaveLength(1);
  });
});
