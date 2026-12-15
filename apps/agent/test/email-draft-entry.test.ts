// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import type { AgentPlugin } from "@elizaos/agent-host";
import { describe, expect, it } from "vitest";
import { entrySource } from "../src/main.vibe";
import { withInboxReads } from "../src/plugins/inbox.vibe";

function inboxRead(handler: NonNullable<AgentPlugin["actions"]>[number]["handler"]) {
  const plugin: AgentPlugin = {
    name: "@elizaos/plugin-inbox", description: "Inbox",
    actions: [{ name: "INBOX_READ", description: "Read mail", validate: () => Promise.resolve(true), handler }],
  };
  const read = withInboxReads(plugin).actions?.[0];
  if (!read) throw new Error("Missing Inbox read");
  return read;
}

describe("agent pack entry inbox wrapper", () => {
  it("bounds reply candidates to preview evidence without claiming a reply or changing the read (spec/agent/index.md, \"Inbox reads today's incoming mail or important reply candidates through the connected account\")", async () => {
    const data = { messages: [{ from: "Robin", subject: "Permit", snippet: "Submit the form by Monday." }] };
    const mail = { success: true, text: "Robin - Permit", data };
    const refusal = { success: false, text: "Read access unavailable." };
    const calls: unknown[] = [];
    let connected = true;
    const read = inboxRead((_runtime, _message, _state, options) => {
      calls.push(options?.parameters);
      return Promise.resolve(connected ? mail : refusal);
    });
    const ask = (parameters: Record<string, string | number>) => read.handler(undefined as never, undefined as never, undefined, { parameters });
    const candidates = { purpose: "reply-needed", limit: 9, account: "one" };
    const result = await ask(candidates);
    expect(result.text).toContain("Up to 9 results for important Inbox reply candidates.");
    expect(result.text).toContain("From the Gmail previews");
    expect(result.text).toContain("Do not infer that a reply is required");
    expect(result.text).toContain("did not check Sent");
    expect(result.text).toContain(mail.text);
    expect(result.data).toBe(data);
    expect(result.userFacingText).toBeUndefined();
    expect(result.turnComplete).toBeUndefined();
    const sent = { limit: 5, query: "in:sent" };
    expect(await ask(sent)).toBe(mail);
    connected = false;
    expect(await ask(candidates)).toBe(refusal);
    const bounded = { ...candidates, query: "in:inbox is:important" };
    expect(calls).toEqual([bounded, sent, bounded]);
  });

  it.each([
    ["2026-03-08", "2026-03-08T05:00Z", "2026-03-09T04:00Z"],
    ["2026-11-01", "2026-11-01T04:00Z", "2026-11-02T05:00Z"],
  ])("uses the incoming question's day across midnight on %s (spec/agent/index.md, \"Inbox reads today's incoming mail or important reply candidates through the connected account\")", async (date, start, end) => {
    const calls: unknown[] = [];
    const read = inboxRead((_runtime, _message, _state, options) => {
      calls.push(options?.parameters);
      return Promise.resolve({ success: true, text: "Read." });
    });
    const observation = { view: "home", revision: 1, sensitive: false, timeZone: "America/New_York" };
    const message = { createdAt: Date.parse(end) - 1, content: { text: "Who emailed me today?", metadata: { observation } } };
    const parameters = { purpose: "today", limit: 5, window: "today" };
    const result = await read.handler(undefined as never, message as never, undefined, { parameters });
    expect(calls).toEqual([{ purpose: "today", limit: 5, query: `-in:sent -in:drafts after:${Date.parse(start) / 1000} before:${Date.parse(end) / 1000}` }]);
    expect(result.text).toContain(`incoming mail for ${date} (America/New_York)`);
  });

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
