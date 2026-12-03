// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { AgentPlugin } from "@elizaos/agent-host";
import { describe, expect, it } from "vitest";
import { entrySource } from "../src/main.vibe";
import { withInboxReads } from "../src/plugins/inbox.vibe";

describe("agent pack entry inbox wrapper", () => {
  it("wraps @elizaos/plugin-inbox with withInboxReads while keeping INBOX_COMPOSE_EMAIL identity and draft data intact", async () => {
    const source = entrySource(
      ["@elizaos/plugin-inbox", "@elizaos/plugin-workflow"],
      [],
      { name: "alpha-apps", module: "alphaAppsModuleWith" },
    );
    expect(source).toContain("withInboxReads(plugin0.default ?? plugin0.plugin)");
    expect(source).toContain("startedLater(plugin1.default ?? plugin1.plugin)");

    const marker = new WeakMap<object, string>();
    const emailDraft = {
      version: 1,
      requestMessageId: "00000000-0000-4000-8000-000000000001",
      to: ["bo@example.com"],
      subject: "Lunch",
      body: "Noon?",
    };
    const composeAction = {
      name: "INBOX_COMPOSE_EMAIL",
      description: "Compose an email draft",
      validate: () => Promise.resolve(true),
      handler: () => Promise.resolve({
        success: true,
        text: "The draft opens in the requesting phone's Inbox composer.",
        values: { mode: "local-compose", targetId: "inbox", emailDraft },
        data: { actionName: "INBOX_COMPOSE_EMAIL", values: { mode: "local-compose", targetId: "inbox", emailDraft } },
      }),
    };
    marker.set(composeAction, "inbox");

    const plugin = { name: "@elizaos/plugin-inbox", description: "Inbox", actions: [composeAction] } as unknown as AgentPlugin;
    const wrapped = withInboxReads(plugin);
    withInboxReads(wrapped);

    const action = wrapped.actions?.[0];
    expect(action).toBe(composeAction);
    expect(action !== undefined ? marker.get(action) : undefined).toBe("inbox");

    const result = await action?.handler(undefined as never, undefined as never);
    expect(result?.data).toEqual({
      actionName: "INBOX_COMPOSE_EMAIL",
      values: { mode: "local-compose", targetId: "inbox", emailDraft },
    });
  });
});
