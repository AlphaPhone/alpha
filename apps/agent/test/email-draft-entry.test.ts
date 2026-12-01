// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { describe, expect, it } from "vitest";
import { entrySource } from "../src/main.vibe";

interface FakeAction {
  readonly name: string;
  handler: (...args: unknown[]) => Promise<Record<string, unknown>>;
}

interface FakePlugin {
  readonly name: string;
  readonly actions: readonly FakeAction[];
}

describe("agent pack entry email draft handoff wrapper", () => {
  it("wraps @elizaos/plugin-inbox so INBOX_COMPOSE_EMAIL preserves values.emailDraft on data while keeping action identity", async () => {
    const source = entrySource(
      ["@elizaos/plugin-inbox", "@elizaos/plugin-workflow"],
      [],
      { name: "alpha-apps", module: "alphaAppsModuleWith" },
    );
    expect(source).toContain("withEmailDraftData(plugin0.default ?? plugin0.plugin)");
    expect(source).toContain("startedLater(plugin1.default ?? plugin1.plugin)");

    const start = source.indexOf("const wrappedComposeActions = new WeakSet()");
    const end = source.indexOf("const notesCleanup =");
    expect(start).toBeGreaterThan(-1);
    expect(end).toBeGreaterThan(start);

    const dir = mkdtempSync(path.join(tmpdir(), "alpha-email-entry-"));
    const modPath = path.join(dir, "wrapper.mjs");
    try {
      writeFileSync(modPath, `${source.slice(start, end)}\nexport { withEmailDraftData };\n`, "utf8");
      const loaded = await import(pathToFileURL(modPath).href) as { withEmailDraftData: (plugin: FakePlugin) => FakePlugin };
      const marker = new WeakMap<object, string>();
      const composeAction: FakeAction = {
        name: "INBOX_COMPOSE_EMAIL",
        handler: () => Promise.resolve({
          success: true,
          text: "The draft opens in the requesting phone's Inbox composer.",
          values: {
            mode: "local-compose",
            targetId: "inbox",
            emailDraft: {
              version: 1,
              requestMessageId: "00000000-0000-4000-8000-000000000001",
              to: ["bo@example.com"],
              subject: "Lunch",
              body: "Noon?",
            },
          },
          data: { actionName: "INBOX_COMPOSE_EMAIL" },
        }),
      };
      marker.set(composeAction, "inbox");

      const plugin: FakePlugin = { name: "@elizaos/plugin-inbox", actions: [composeAction] };
      const wrapped = loaded.withEmailDraftData(plugin);
      loaded.withEmailDraftData(wrapped);

      const action = wrapped.actions[0];
      expect(action).toBe(composeAction);
      expect(action !== undefined ? marker.get(action) : undefined).toBe("inbox");

      const result = await action?.handler();
      expect(result?.data).toEqual({
        actionName: "INBOX_COMPOSE_EMAIL",
        values: {
          mode: "local-compose",
          targetId: "inbox",
          emailDraft: {
            version: 1,
            requestMessageId: "00000000-0000-4000-8000-000000000001",
            to: ["bo@example.com"],
            subject: "Lunch",
            body: "Noon?",
          },
        },
      });
    } finally {
      rmSync(dir, { recursive: true, force: true });
    }
  });
});
