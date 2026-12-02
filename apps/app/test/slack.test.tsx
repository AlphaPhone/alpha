// @vitest-environment happy-dom
import type { SlackConversationView, SlackMessageView } from "@elizaos/plugin-slack-client";
import { Effect } from "effect";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import home from "../src/home/index.tsx";
import { waiting } from "../src/home/waiting.vibe";
import { MessagingBridge } from "../src/messaging/bridge.vibe";
import { button, choose, closeAll, drawn, fill, goHome, later, only, open, press, pressOnTop, shownText, underAct, until } from "./alpha.tsx";
import { slackChanged, slackScene, tapNotice } from "./fakes/messaging.ts";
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

describe('Slack (spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Sign in to Slack again now that my agent holds it"; spec/app/slack/index.md, "Story: Open Slack from its notice"; spec/app/platform/index.md, "Story: Hear what my agent tells me on my phone")', () => {
  it("erases the phone's own sign-in, connects through the phone's browser, reads, writes, approves the agent's draft, opens what a notice is about and signs out", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "monolith");
    vi.stubEnv("VITE_ALPHA_VIEW", "");
    const world = { ...scene(), phone: true };
    const firstActivity = Promise.withResolvers<void>();
    world.slack.holdActivity = firstActivity.promise;
    onTestFinished(() => firstActivity.resolve());
    world.secrets.set("messaging-sessions:slack:v2", JSON.stringify("an old grant"));
    world.slack.conversations.set("T1", [
      conversation("C1", { name: "design", title: "design", unread: 2, mentions: 1 }),
      conversation("D1", { kind: "direct", name: "ana", title: "Ana Lima" }),
    ]);
    world.slack.messages.set("T1/C1", [
      message("1700000003.000100", "Reply in the thread", { threadTs: "1700000002.000100" }),
      message("1700000002.000100", "Can you review the mockups?", { replyCount: 1, latestReply: "1700000003.000100" }),
      message("1700000001.600000", "Thanks <@U2>, see <https://alpha.phone/specs|Specs>", { user: "U1", userName: "owner", own: true }),
      message("1700000001.300000", "See <https://alpha.phone/specs|Specs> &amp; ping <!here>", {
        reactions: [
          { name: "white_check_mark", count: 2, mine: false },
          { name: "+1::skin-tone-3", count: 1, mine: true },
          { name: "+1", count: 2, mine: true },
          { name: "thumbsup", count: 3, mine: true },
        ],
      }),
      message("1700000001.000100", "Morning all"),
    ]);
    world.slack.users.set("T1", [{ id: "U3", name: "ben", realName: "Ben Ito" }]);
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

    // spec/app/slack/index.md, "A search goes to the agent once typing pauses, and clearing it shows the conversations at once"
    await fill("Search Slack", "mock");
    await fill("Search Slack", "mockups");
    await later(alpha, 200);
    expect(world.slack.searched).toEqual([]);
    await later(alpha, 300);
    await vi.waitFor(() => expect(document.querySelector('[aria-label="Messages"]')?.textContent).toContain("Can you review the mockups?"));
    expect(world.slack.searched).toEqual(["mockups"]);
    await fill("Search Slack", "");
    await vi.waitFor(() => expect(shownText()).toContain("#design"));
    expect({ searched: world.slack.searched, matches: document.querySelector('[aria-label="Messages"]') }).toEqual({ searched: ["mockups"], matches: null });

    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("Can you review the mockups?"));
    expect(shownText()).toContain("Specs (https://alpha.phone/specs) & ping @here");
    expect(world.slack.marked).toEqual(["C1@1700000002.000100"]);
    const slackScroller = document.querySelector<HTMLElement>('[role="region"][aria-label="#design messages"]');
    expect(slackScroller).not.toBeNull();
    if (slackScroller) {
      Object.defineProperty(slackScroller, "scrollHeight", { configurable: true, value: 1000 });
      Object.defineProperty(slackScroller, "clientHeight", { configurable: true, value: 400 });
      slackScroller.scrollTop = 0;
      await drawn(() => slackScroller.dispatchEvent(new Event("scroll")));
      expect(slackScroller.getAttribute("data-away-from-bottom")).toBe("true");
      await press("Jump to latest");
      await drawn(() => slackScroller.dispatchEvent(new Event("scrollend")));
      await vi.waitFor(() => expect(slackScroller.scrollTop).toBe(1000));
      expect(slackScroller.getAttribute("data-away-from-bottom")).toBeNull();
      expect(document.activeElement).toBe(slackScroller);
    }
    const muted = () => world.slack.conversations.get("T1")?.find((one) => one.id === "C1")?.muted;
    await choose("Conversation options", "Mute conversation");
    await vi.waitFor(() => expect(muted()).toBe(true));
    await choose("Conversation options", "Unmute conversation");
    await vi.waitFor(() => expect(muted()).toBe(false));
    await choose("Message actions", "🔥");
    await vi.waitFor(() => expect(world.slack.messages.get("T1/C1")?.find((one) => one.ts === "1700000001.000100")?.reactions).toEqual([{ name: "fire", count: 1, mine: true }]));
    const reactionsOn = () => world.slack.messages.get("T1/C1")?.find((one) => one.ts === "1700000001.300000")?.reactions;
    await press("white check mark, 2");
    await vi.waitFor(() => expect(reactionsOn()?.find((one) => one.name === "white_check_mark")?.mine).toBe(true));
    await press("thumbs up, 1");
    await vi.waitFor(() => expect(reactionsOn()?.some((one) => one.name === "+1::skin-tone-3")).toBe(false));
    await press("thumbsup, 3");
    await vi.waitFor(() => expect(reactionsOn()?.filter((one) => one.name === "+1" || one.name === "thumbsup")).toEqual([
      { name: "+1", count: 2, mine: true },
    ]));
    await drawn(() => document.querySelector('article[aria-label^="owner at "] button[aria-label="Message actions"]')?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true })));
    await drawn(() => [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((one) => one.textContent === "Edit")?.click());
    const messageEditor = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message #design"]');
    expect(messageEditor?.value).toBe("Thanks <@U2>, see <https://alpha.phone/specs|Specs>");
    const editedMessage = "Thanks again <@U2>, see <https://alpha.phone/specs|Specs>";
    await fill("Message #design", editedMessage);
    await press("Save edit");
    await vi.waitFor(() => expect(world.slack.messages.get("T1/C1")?.find((one) => one.ts === "1700000001.600000")).toMatchObject({ text: editedMessage, edited: true }));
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

    const headsUp = "Heads up <!here>, see <https://alpha.phone/specs|Specs>";
    const onMyWay = "On my way <!here>, see <https://alpha.phone/specs|Specs>";
    world.slack.drafts = [
      { id: "d1", accountId: "T1", teamName: "Acme", channel: "D1", destination: "Ana Lima", text: onMyWay, revision: 1, phase: "open" },
      { id: "d2", accountId: "T1", teamName: "Acme", channel: "C1", destination: "#design", text: headsUp, revision: 1, phase: "open" },
    ];
    slackChanged(world.slack, { kind: "draft", accountId: "T1" });
    await drawn(() => firstActivity.resolve());
    const draftEditor = () => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message to Acme · Ana Lima"]');
    await vi.waitFor(() => expect(draftEditor()?.value).toBe(onMyWay));
    const editedDraft = "On my way soon <!here>, see <https://alpha.phone/specs|Specs>";
    await fill("Message to Acme · Ana Lima", editedDraft);
    await press("Send");
    await vi.waitFor(() => expect(world.slack.drafts[0]?.phase).toBe("sent"));
    expect(world.slack.posted.at(-1)).toEqual({ channel: "D1", text: editedDraft });
    await vi.waitFor(() => expect(document.querySelector('textarea[aria-label="Message to Acme · Ana Lima"]')).toBeNull());
    const uneditedDraft = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message to Acme · #design"]');
    expect(uneditedDraft?.value).toBe(headsUp);
    await press("Send");
    await vi.waitFor(() => expect(world.slack.drafts.find((one) => one.id === "d2")?.phase).toBe("sent"));
    expect(world.slack.posted.at(-1)).toEqual({ channel: "C1", text: headsUp });

    await choose("Slack options", "New message");
    await fill("Find a person", "ben");
    await vi.waitFor(() => expect(button(/Ben Ito/)).toBeDefined());
    await press(/Ben Ito/);
    await vi.waitFor(() => expect(shownText()).toContain("No messages yet"));
    await press("Back to conversations");

    // spec/app/slack/index.md, "A Slack notice opens its conversation in its workspace, and its thread for a reply in one, while the agent holds that workspace; any other opens the list where the drafts wait"
    await goHome(alpha);
    tapNotice(world.noticeTaps, "alphaphone://slack/conversations/T1/C1/1700000002.000100");
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");
    await vi.waitFor(() => expect({ thread: shownText().includes("Reply in the thread"), back: button("Back to channel") !== undefined, waiting: world.noticeTaps.pending }).toEqual({ thread: true, back: true, waiting: undefined }));
    const draft = "slack-draft-00000000-0000-4000-8000-000000000001";
    world.slack.drafts = [...world.slack.drafts, { id: draft, accountId: "T1", teamName: "Acme", channel: "C1", destination: "#design", text: "Joining in five", revision: 1, phase: "open" }];
    await goHome(alpha);
    tapNotice(world.noticeTaps, `alphaphone://slack/drafts/${draft}`);
    await vi.waitFor(() => expect({ draft: shownText().includes("Joining in five"), back: button("Back to channel"), waiting: world.noticeTaps.pending }).toEqual({ draft: true, back: undefined, waiting: undefined }));
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");
    await press("Decline");

    await choose("Slack options", "Sign out Acme");
    await pressOnTop("Sign out");
    await vi.waitFor(() => expect(shownText()).toContain("Connect Slack"));
    expect(world.slack.revoked).toEqual(["T1"]);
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
});
