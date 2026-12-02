// @vitest-environment happy-dom
import type { SlackConversationView, SlackMessageView } from "@elizaos/plugin-slack-client";
import { afterEach, describe, expect, it, vi } from "vitest";
import { button, choose, closeAll, drawn, only, open, press, shownText, underAct } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(async () => {
  try { await closeAll(); } finally { vi.unstubAllEnvs(); }
});

function makeSlackFixture() {
  const world = { ...scene(), phone: true };
  const channel: SlackConversationView = {
    id: "C-POLISH",
    kind: "channel",
    name: "product",
    title: "product",
    latestTs: "1700000020.000100",
    lastRead: "",
    counted: true,
    unread: 3,
    unreadAtLeast: false,
    mentions: 2,
    threadReplies: 0,
    muted: false,
  };
  const dm: SlackConversationView = {
    id: "D-POLISH",
    kind: "direct",
    name: "mira",
    title: "Mira Sol",
    latestTs: "1700000010.000100",
    lastRead: "",
    counted: true,
    unread: 1,
    unreadAtLeast: false,
    mentions: 0,
    threadReplies: 0,
    muted: false,
  };
  const incoming: SlackMessageView = {
    ts: "1700000015.000100",
    user: "U-MIRA",
    userName: "mira",
    text: "Ship the 3-dot message menu",
    replyCount: 0,
    reactions: [],
    edited: false,
    own: false,
  };
  const outgoing: SlackMessageView = {
    ts: "1700000020.000100",
    user: "U1",
    userName: "owner",
    text: "Clean header and filter tabs ready",
    replyCount: 0,
    reactions: [],
    edited: false,
    own: true,
  };
  world.slack.accounts = [world.slack.joins];
  world.slack.conversations.set("T1:U1", [channel, dm]);
  world.slack.messages.set("T1:U1/C-POLISH", [outgoing, incoming]);
  return world;
}

describe('Slack UI cleanup (spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open")', () => {
  // spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"
  it("omits agent sign-in copy on Connect and exposes New message inside the single 3-dot Slack options menu", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "app");
    vi.stubEnv("VITE_ALPHA_VIEW", "Slack");
    const disconnected = { ...scene(), phone: true };
    await open(disconnected, only("view:Slack"));
    await vi.waitFor(() => expect(shownText()).toContain("Connect Slack"));
    expect(shownText()).not.toContain("Your agent keeps this sign-in");
    await closeAll();

    const world = makeSlackFixture();
    await open(world, only("view:Slack"));
    await vi.waitFor(() => expect(shownText()).toContain("Acme"));

    expect(button("New message")).toBeUndefined();
    expect(button("Slack options")).toBeDefined();

    const tablist = document.querySelector<HTMLElement>('[role="tablist"][aria-label="Slack sections"]');
    expect(tablist?.className).toContain("overflow-x-auto");
    expect(tablist?.className).toContain("flex-nowrap");
    const tabs = [...(tablist?.querySelectorAll<HTMLElement>('[role="tab"]') ?? [])];
    expect(tabs.map((tab) => tab.textContent?.trim())).toEqual(["All", "Unread2", "Mentions1", "Channels", "DMs"]);
    expect(tabs.every((tab) => tab.className.includes("shrink-0"))).toBe(true);

    await choose("Slack options", "New message");
    await vi.waitFor(() => expect(shownText()).toContain("New message"));
  });

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  it("moves conversation mute into 3-dot Conversation options and replaces per-message button spam with a 3-dot Message actions menu", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "app");
    vi.stubEnv("VITE_ALPHA_VIEW", "Slack");
    const copied: string[] = [];
    const writeText = vi.fn((value: string) => {
      copied.push(value);
      return Promise.resolve();
    });
    const originalClipboard = navigator.clipboard;
    Object.defineProperty(navigator, "clipboard", { configurable: true, value: { writeText } });
    try {
      const world = makeSlackFixture();
      await open(world, only("view:Slack"));
      await vi.waitFor(() => expect(shownText()).toContain("#product"));

      await press(/^#product/);
      await vi.waitFor(() => expect(shownText()).toContain("Ship the 3-dot message menu"));

      expect(button("Mute conversation")).toBeUndefined();
      expect(button("Unmute conversation")).toBeUndefined();
      expect(button("Conversation options")).toBeDefined();

      await choose("Conversation options", "Mute conversation");
      await vi.waitFor(() => expect(world.slack.conversations.get("T1:U1")?.find((c) => c.id === "C-POLISH")?.muted).toBe(true));

      expect(button("Reply")).toBeUndefined();
      expect(button("React")).toBeUndefined();
      expect(button("Edit")).toBeUndefined();
      expect(button("Delete")).toBeUndefined();

      const actionTriggers = [...document.querySelectorAll<HTMLButtonElement>('button[aria-label="Message actions"]')];
      expect(actionTriggers).toHaveLength(2);

      await drawn(() => {
        actionTriggers[0]?.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowDown", bubbles: true }));
      });
      await vi.waitFor(() => expect(document.querySelectorAll('[role="menuitem"]').length).toBeGreaterThanOrEqual(7));
      const fireItem = document.querySelector<HTMLElement>('[role="menuitem"][aria-label="React with Fire"]');
      expect(fireItem).not.toBeNull();
      await drawn(() => { fireItem?.click(); });
      await vi.waitFor(() => {
        const msg = world.slack.messages.get("T1:U1/C-POLISH")?.find((one) => one.ts === "1700000015.000100");
        expect(msg?.reactions).toEqual([{ name: "fire", count: 1, mine: true }]);
      });
      await vi.waitFor(() => expect(shownText()).toContain("🔥"));

      await drawn(() => {
        actionTriggers[1]?.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowDown", bubbles: true }));
      });
      const copyItem = await vi.waitFor(() => {
        const found = [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((one) => one.textContent === "Copy");
        expect(found).toBeDefined();
        return found;
      });
      await drawn(() => { copyItem?.click(); });
      expect(copied).toEqual(["Clean header and filter tabs ready"]);
    } finally {
      Object.defineProperty(navigator, "clipboard", { configurable: true, value: originalClipboard });
    }
  });
});
