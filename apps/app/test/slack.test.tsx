// @vitest-environment happy-dom
import type { SlackConversationView, SlackMessageView } from "@elizaos/plugin-slack-client";
import { Effect } from "effect";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import home from "../src/home/index.tsx";
import { waiting } from "../src/home/waiting.vibe";
import { MessagingBridge } from "../src/messaging/bridge.vibe";
import { button, choose, closeAll, drawn, fill, only, open, press, pressOnTop, shownText, underAct, until } from "./alpha.tsx";
import { slackChanged, slackScene } from "./fakes/messaging.ts";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(async () => {
  try { await closeAll(); } finally { vi.unstubAllEnvs(); }
});

const conversation = (id: string, patch: Partial<SlackConversationView>): SlackConversationView => ({
  id, kind: "channel", name: id, title: id, latestTs: "1700000002.000100", lastRead: "", counted: true, unread: 0, unreadAtLeast: false, mentions: 0, threadReplies: 0, muted: false, ...patch,
});
const message = (ts: string, text: string, patch: Partial<SlackMessageView> = {}): SlackMessageView => ({
  ts, user: "U2", userName: "ana", text, replyCount: 0, reactions: [], edited: false, own: false, ...patch,
});

describe('Slack (spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Sign in to Slack again now that my agent holds it")', () => {
  it("erases the phone's own sign-in, connects through the phone's browser, reads, writes, approves the agent's draft and signs out", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "monolith");
    vi.stubEnv("VITE_ALPHA_VIEW", "");
    const world = { ...scene(), phone: true };
    const firstActivity = Promise.withResolvers<void>();
    world.slack.holdActivity = firstActivity.promise;
    onTestFinished(() => firstActivity.resolve());
    world.secrets.set("messaging-sessions:slack:v2", JSON.stringify("an old grant"));
    world.slack.conversations.set("T1:U1", [
      conversation("C1", { name: "design", title: "design", unread: 2, mentions: 1 }),
      conversation("D1", { kind: "direct", name: "ana", title: "Ana Lima" }),
    ]);
    world.slack.messages.set("T1:U1/C1", [
      message("1700000003.000100", "Reply in the thread", { threadTs: "1700000002.000100" }),
      message("1700000002.000100", "Can you review the mockups?", { replyCount: 1, latestReply: "1700000003.000100" }),
      message("1700000001.000100", "Morning all"),
    ]);
    world.slack.users.set("T1:U1", [{ id: "U3", name: "ben", realName: "Ben Ito" }]);
    const { alpha } = await open(world, only("home", "view:Slack"));
    // spec/app/slack/index.md, "The phone erases the Slack sign-ins it kept itself, and Slack asks the owner to connect a workspace through the agent"
    await vi.waitFor(() => expect(world.secrets.has("messaging-sessions:slack:v2")).toBe(false));

    await until(alpha, home.runtime(alpha), Home, (state) => state.tiles.load.status === "Loaded");
    await press("Slack");
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");
    await vi.waitFor(() => expect(shownText()).toContain("Connect Slack"));
    await vi.waitFor(() => expect(world.slack.holdActivity).toBeUndefined());
    // spec/app/slack/index.md, "The phone hands the agent only the return of the sign-in the agent started, and only one that carries a code"
    world.slack.consent = "leaves";
    await press("Connect workspace");
    await vi.waitFor(() => expect(shownText()).toContain("Waiting for Slack"));
    await vi.waitFor(() => expect(world.slack.resumeConsent).toBeDefined());
    const lateBrowserReturn = world.slack.resumeConsent;
    const cancellation = Promise.withResolvers<void>();
    world.slack.holdConsentCancel = cancellation.promise;
    onTestFinished(() => cancellation.resolve());
    // spec/app/slack/index.md, "Android brings the owner back to the Slack surface that opened consent"
    await press("Cancel");
    await vi.waitFor(() => expect(world.slack.resumeConsent).toBeUndefined());
    const abandoned = [...world.slack.started];
    const accountReads = world.slack.accountReads;
    await drawn(() => lateBrowserReturn?.());
    expect({ pending: [...world.slack.started], accounts: world.slack.accounts, reads: world.slack.accountReads })
      .toEqual({ pending: abandoned, accounts: [], reads: accountReads });
    expect(shownText()).toContain("Connect Slack");
    await press("Connect workspace");
    await vi.waitFor(() => expect(world.slack.resumeConsent).toBeDefined());
    await drawn(() => cancellation.resolve());
    expect(shownText()).toContain("Waiting for Slack");
    await drawn(() => world.slack.resumeConsent?.());
    await vi.waitFor(() => expect(shownText()).toContain("Acme"));
    expect(world.slack.accounts.map((account) => account.teamName)).toEqual(["Acme"]);
    // spec/app/home/cards.md, "The Telegram and Slack cards show unread and mention counts with up to two preview rows, marked not up to date when stale, and are not drawn when disconnected or with nothing unread"
    const card = () => alpha.runtime.runSync(Effect.map(MessagingBridge, (bridge) => bridge.snapshot().cards.Slack));
    await vi.waitFor(() => expect(card()).toEqual({ connected: true, unread: 2, mentions: 1, rows: [{ title: "#design", detail: "1 mentioned you" }], current: true }));
    expect(waiting.snapshot().get("Slack")).toBe("2 unread");

    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("Can you review the mockups?"));
    expect(world.slack.marked).toEqual(["C1@1700000002.000100"]);
    await fill("Message #design", "Looking now");
    await press("Send");
    await vi.waitFor(() => expect(world.slack.posted).toEqual([{ channel: "C1", text: "Looking now" }]));
    await vi.waitFor(() => expect(shownText()).toContain("Looking now"));

    await press(/1 repl/);
    await vi.waitFor(() => expect(shownText()).toContain("Reply in the thread"));
    await fill("Reply…", "Thanks");
    await press("Send");
    await vi.waitFor(() => expect(world.slack.posted.at(-1)).toEqual({ channel: "C1", text: "Thanks", threadTs: "1700000002.000100", broadcast: false }));
    await press("Back to channel");
    await press("Back to conversations");

    // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
    const beforeDraft = world.slack.accountReads;
    world.slack.drafts = [{ id: "d1", accountId: "T1:U1", teamName: "Acme", channel: "D1", destination: "Ana Lima", text: "On my way", revision: 1, phase: "open" }];
    slackChanged(world.slack, { kind: "draft", accountId: "T1:U1" });
    await drawn(() => firstActivity.resolve());
    await vi.waitFor(() => expect(shownText()).toContain("On my way"));
    expect(world.slack.accountReads).toBe(beforeDraft + 1);
    await fill("Message to Acme · Ana Lima", "On my way, 5 min");
    await press("Send");
    await vi.waitFor(() => expect(world.slack.drafts[0]?.phase).toBe("sent"));
    expect(world.slack.posted.at(-1)).toEqual({ channel: "D1", text: "On my way, 5 min" });

    await press("New message");
    await fill("Find a person", "ben");
    await vi.waitFor(() => expect(button(/Ben Ito/)).toBeDefined());
    await press(/Ben Ito/);
    await vi.waitFor(() => expect(shownText()).toContain("No messages yet"));
    await press("Back to conversations");

    await choose("Slack options", "Sign out Acme");
    await pressOnTop("Sign out");
    await vi.waitFor(() => expect(shownText()).toContain("Connect Slack"));
    expect(world.slack.revoked).toEqual(["T1:U1"]);
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");
  });

  it("connects from the standalone Slack app through its own native callback", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "app");
    vi.stubEnv("VITE_ALPHA_VIEW", "Slack");
    const world = { ...scene(), phone: true, slack: slackScene("/oauth/standalone") };
    await open(world, only("view:Slack"));
    await vi.waitFor(() => expect(button("Connect workspace")).toBeDefined());
    await press("Connect workspace");
    await vi.waitFor(() => expect(shownText()).toContain("Acme"));
    expect(world.slack.accounts).toEqual([world.slack.joins]);
  });

  it('clears the native top safe area and collapses composer dock padding under a keyboard or thin app shell (spec/app/slack/index.md, "Story: See what changed in Slack while it is open")', async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "monolith");
    vi.stubEnv("VITE_ALPHA_VIEW", "");
    const world = { ...scene(), phone: true };
    world.slack.accounts = [world.slack.joins];
    world.slack.conversations.set("T1:U1", [conversation("C1", { name: "design", title: "design" })]);
    world.slack.messages.set("T1:U1/C1", [message("1700000001.000100", "Morning all")]);
    const { alpha } = await open(world, only("home", "view:Slack"));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Slack" }))));
    await vi.waitFor(() => expect(button(/^#design/)).toBeDefined());
    await press(/^#design/);
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-slack-conversation]")).not.toBeNull());

    const convEl = document.querySelector("[data-alpha-slack-conversation]");
    expect(convEl?.className).toContain("pt-[var(--alpha-safe-top)]");

    const fieldBox = document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message #design']")?.parentElement?.parentElement;
    expect(fieldBox?.className).not.toContain("pb-24");
    expect(fieldBox?.className).toContain("--alpha-dock-overlap");
    expect(fieldBox?.className).toContain("in-data-[alpha-covered]:pb-2");
    expect(fieldBox?.className).toContain("in-data-[alpha-native-keyboard=true]:pb-2");
    expect(fieldBox?.className).toContain("in-data-[alpha-surface=app]:pb-2");
  });
});
