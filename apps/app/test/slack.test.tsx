// @vitest-environment happy-dom
import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import type { SlackConversationView, SlackMessageView } from "@elizaos/plugin-slack-client";
import { Effect } from "effect";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { mounts } from "../src/areas.ts";
import { screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import home from "../src/home/index.tsx";
import { waiting } from "../src/home/waiting.vibe";
import { MessagingBridge } from "../src/messaging/bridge.vibe";
import { mountsFor } from "../src/surface.ts";
import { button, choose, closeAll, drawn, fill, goHome, hardware, heard, input, later, only, open, openOver, press, pressOnTop, shownText, underAct, until } from "./alpha.tsx";
import { slackChanged, slackScene, tapNotice } from "./fakes/messaging.ts";
import { scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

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
const saying = (words: string) => [...document.querySelectorAll("article p")].map(heard).find((line) => line.includes(words));

describe('Slack (spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"; spec/app/slack/index.md, "Story: Sign in to Slack through my agent"; spec/app/slack/index.md, "Story: Open Slack from its notice"; spec/app/platform/index.md, "Story: Hear what my agent tells me on my phone")', () => {
  it("erases the phone's own sign-in, connects through the phone's browser, reads, writes, approves the agent's draft, opens what a notice is about and signs out", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "integrated");
    vi.stubEnv("VITE_ALPHA_VIEW", "");
    const world = { ...scene(), phone: true };
    const firstActivity = Promise.withResolvers<void>();
    const sendSlack = (selector: string) => drawn(() => {
      const send = document.querySelector<HTMLButtonElement>(selector);
      if (send === null || send.disabled) throw new Error("The selected Slack send button is unavailable");
      send.click();
    });
    const composerSend = '[data-alpha-slack-conversation] button[aria-label="Send"]';
    world.slack.holdActivity = firstActivity.promise;
    onTestFinished(() => firstActivity.resolve());
    world.secrets.set("messaging-sessions:slack:v2", JSON.stringify("a stored grant"));
    world.slack.conversations.set("T1", [
      conversation("C1", { name: "design", title: "design", unread: 2, mentions: 1 }),
      conversation("D1", { kind: "direct", name: "ana", title: "Ana Lima" }),
    ]);
    world.slack.messages.set("T1/C1", [
      message("1700000003.000100", "Reply in the thread", { threadTs: "1700000002.000100" }),
      message("1700000002.000100", "Can you review the mockups?", { replyCount: 1, latestReply: "1700000003.000100" }),
      message("1700000001.600000", "Thanks <@U2> and <@USLACKBOT>, see <https://alpha.phone/specs|Specs>", { user: "U1", userName: "owner", own: true }),
      message("1700000001.300000", "See <https://alpha.phone/specs|Specs> &amp; ping <!here>", {
        reactions: [
          { name: "white_check_mark", count: 2, mine: false },
          { name: "+1::skin-tone-3", count: 1, mine: true },
          { name: "+1", count: 2, mine: true },
          { name: "thumbsup", count: 3, mine: true },
          { name: "constructor", count: 1, mine: false },
          { name: "__proto__", count: 1, mine: false },
        ],
      }),
      message("1700000001.000100", "Morning <@U3> and <@U8>"),
    ]);
    world.slack.users.set("T1", [{ id: "U3", name: "ben", realName: "Ben Ito" }, { id: "U2", name: "ana", realName: "Ana Lima" }]);
    const { alpha } = await open(world, only("home", "view:Slack"));
    // spec/app/slack/index.md, "The phone clears device-stored Slack sign-in slots, and Slack asks the owner to connect a workspace through the agent"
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
    // spec/app/home/cards.md, "Telegram, Slack and Signal show unread counts and up to two previews only for connected accounts with unread rows, and label stale data"
    const card = () => alpha.runtime.runSync(Effect.map(MessagingBridge, (bridge) => bridge.snapshot().cards.Slack));
    await vi.waitFor(() => expect(card()).toEqual({ connected: true, unread: 2, mentions: 1, rows: [{ title: "#design", detail: "1 mentioned you" }], current: true }));
    expect(waiting.snapshot().get("Slack")).toBe("2 unread");

    // spec/app/slack/index.md, "While Slack is open the phone asks the agent what changed after the newest event it saw, and never goes back"
    const headsUp = "Heads up <!here>, see <https://alpha.phone/specs|Specs>";
    const onMyWay = "On my way <!here>, see <https://alpha.phone/specs|Specs>";
    const draftEditor = () => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message to Acme · Ana Lima"]');
    expect(draftEditor()).toBeNull();
    world.slack.drafts = [
      { id: "d1", accountId: "T1", teamName: "Acme", channel: "D1", destination: "Ana Lima", text: onMyWay, revision: 1, phase: "open" },
      { id: "d2", accountId: "T1", teamName: "Acme", channel: "C1", destination: "#design", text: headsUp, revision: 1, phase: "open" },
    ];
    slackChanged(world.slack, { kind: "draft", accountId: "T1" });
    await drawn(() => firstActivity.resolve());
    await vi.waitFor(async () => {
      await drawn(() => undefined);
      expect(draftEditor()?.value).toBe(onMyWay);
    });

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
    // spec/app/slack/index.md, "A mention reads as the person the workspace's directory names, as the label Slack gave it until then, and never as their member id; only a person the directory found opens a profile"
    await vi.waitFor(() => expect([saying("Thanks"), saying("Morning")]).toEqual(["Thanks @Ana Lima and @Slackbot, see Specs (https://alpha.phone/specs)", "Morning @Ben Ito and @unknown member"]));
    expect({ asked: [...world.slack.userLookups].sort(), opensUnknown: button("@unknown member") }).toEqual({ asked: ["u2", "u3", "u8", "uslackbot"], opensUnknown: undefined });
    await press("@Ben Ito");
    await vi.waitFor(() => expect(shownText()).toContain("@ben"));
    await pressOnTop("Message");
    await vi.waitFor(() => expect(shownText()).toContain("No messages yet"));
    await press("Back to conversations");
    await press(/^#design/);
    // spec/app/slack/index.md, "The phone asks the agent's directory about each member a shown message mentions once per workspace, and keeps its answer"
    await vi.waitFor(() => expect(saying("Morning")).toBe("Morning @Ben Ito and @unknown member"));
    expect(world.slack.userLookups).toHaveLength(4);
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
    await choose("Message actions", "🎉");
    await vi.waitFor(() => expect(world.slack.messages.get("T1/C1")?.find((one) => one.ts === "1700000001.000100")?.reactions).toEqual([{ name: "fire", count: 1, mine: true }, { name: "tada", count: 1, mine: true }]));
    const reactionsOn = () => world.slack.messages.get("T1/C1")?.find((one) => one.ts === "1700000001.300000")?.reactions;
    await vi.waitFor(() => expect(shownText()).toContain(":__proto__:"));
    await press("constructor, 1");
    await vi.waitFor(() => expect(reactionsOn()?.find((one) => one.name === "constructor")?.mine).toBe(true));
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
    const channelEditor = document.querySelector<HTMLTextAreaElement>('[data-alpha-slack-conversation] textarea[aria-label="Message #design"]');
    expect(channelEditor?.value).toBe("Thanks @Ana Lima and @Slackbot, see <https://alpha.phone/specs|Specs>");
    await fill("Message #design", "Thanks again @Ana Lima and @Slackbot, see <https://alpha.phone/specs|Specs>");
    await press("Save edit");
    await vi.waitFor(() => expect(world.slack.messages.get("T1/C1")?.find((one) => one.ts === "1700000001.600000")).toMatchObject({ text: "Thanks again <@U2> and <@USLACKBOT>, see <https://alpha.phone/specs|Specs>", edited: true }));
    await fill("Message #design", "Looking now");
    await sendSlack(composerSend);
    await vi.waitFor(() => expect(world.slack.posted).toEqual([{ channel: "C1", text: "Looking now" }]));
    await vi.waitFor(() => expect(shownText()).toContain("Looking now"));

    await press(/1 repl/);
    await vi.waitFor(() => expect(shownText()).toContain("Reply in the thread"));
    await fill("Reply…", "Thanks");
    await sendSlack(composerSend);
    await vi.waitFor(() => expect(world.slack.posted.at(-1)).toEqual({ channel: "C1", text: "Thanks", threadTs: "1700000002.000100", broadcast: false }));
    await press("Back to channel");
    await press("Back to conversations");

    await vi.waitFor(() => expect(draftEditor()?.value).toBe(onMyWay));
    const editedDraft = "On my way soon <!here>, see <https://alpha.phone/specs|Specs>";
    await fill("Message to Acme · Ana Lima", editedDraft);
    await sendSlack('[data-alpha-review="d1"] [data-alpha-review-send]');
    await vi.waitFor(() => expect(world.slack.drafts[0]?.phase).toBe("sent"));
    expect(world.slack.posted.at(-1)).toEqual({ channel: "D1", text: editedDraft });
    await vi.waitFor(() => expect(document.querySelector('textarea[aria-label="Message to Acme · Ana Lima"]')).toBeNull());
    const uneditedDraft = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message to Acme · #design"]');
    expect(uneditedDraft?.value).toBe(headsUp);
    await sendSlack('[data-alpha-review="d2"] [data-alpha-review-send]');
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

  // spec/app/slack/index.md, "A Slack notice opens its conversation in its workspace, and its thread for a reply in one, while the agent holds that workspace; any other opens the list where the drafts wait"
  it("opens the thread or direct message a tapped notice names when the tap started Alpha", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "integrated");
    vi.stubEnv("VITE_ALPHA_VIEW", "");
    const world = { ...scene(), phone: true };
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    world.slack.conversations.set("T1", [conversation("C1", { name: "design", title: "design" }), conversation("D1", { kind: "direct", name: "ana", title: "Ana Lima" })]);
    world.slack.messages.set("T1/C1", [
      message("1700000003.000100", "Reply in the thread", { threadTs: "1700000002.000100" }),
      message("1700000002.000100", "Can you review the mockups?", { replyCount: 1, latestReply: "1700000003.000100" }),
    ]);
    world.slack.messages.set("T1/D1", [message("1700000004.000100", "Lunch at noon?")]);
    tapNotice(world.noticeTaps, "alphaphone://slack/conversations/T1/C1/1700000002.000100");
    const { alpha } = await open(world, only("home", "view:Slack"));
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");
    await vi.waitFor(() => expect({ thread: shownText().includes("Reply in the thread"), back: button("Back to channel") !== undefined, waiting: world.noticeTaps.pending }).toEqual({ thread: true, back: true, waiting: undefined }));
    await goHome(alpha);
    tapNotice(world.noticeTaps, "alphaphone://slack/conversations/T1/D1");
    await vi.waitFor(() => expect({ direct: shownText().includes("Lunch at noon?"), back: button("Back to conversations") !== undefined, waiting: world.noticeTaps.pending }).toEqual({ direct: true, back: true, waiting: undefined }));
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");
  });

  // spec/app/slack/index.md, "A Slack notice opens its conversation in its workspace, and its thread for a reply in one, while the agent holds that workspace; any other opens the list where the drafts wait"
  it("opens a second workspace's thread from a cold-start notice while the first workspace's list is still loading", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "integrated");
    vi.stubEnv("VITE_ALPHA_VIEW", "");
    const world = { ...scene(), phone: true };
    const firstList = Promise.withResolvers<void>();
    onTestFinished(() => firstList.resolve());
    world.slack.holdConversations = new Map([["T1", firstList.promise]]);
    world.slack.accounts = [
      { accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" },
      { accountId: "T2", teamId: "T2", teamName: "Beta", userId: "U9", userName: "owner" },
    ];
    world.slack.conversations.set("T1", [conversation("C1", { name: "design", title: "design" })]);
    world.slack.conversations.set("T2", [conversation("C2", { name: "shipping", title: "shipping" })]);
    world.slack.messages.set("T2/C2", [
      message("1700000006.000100", "Beta thread reply", { threadTs: "1700000005.000100" }),
      message("1700000005.000100", "Shipping checklist", { replyCount: 1, latestReply: "1700000006.000100" }),
    ]);
    tapNotice(world.noticeTaps, "alphaphone://slack/conversations/T2/C2/1700000005.000100");
    const { alpha } = await open(world, only("home", "view:Slack"));
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");
    await vi.waitFor(() => expect({ thread: shownText().includes("Beta thread reply"), back: button("Back to channel") !== undefined, waiting: world.noticeTaps.pending }).toEqual({ thread: true, back: true, waiting: undefined }));
    firstList.resolve();
    await drawn(() => undefined);
    expect(shownText()).toContain("Beta thread reply");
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

  async function enterSlack(alpha: Awaited<ReturnType<typeof open>>["alpha"], ready: () => void) {
    await press(/^Slack/);
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");
    await vi.waitFor(ready);
  }

  async function openSlackOnPhone(world: ReturnType<typeof scene>, ready: () => void) {
    vi.stubEnv("VITE_ALPHA_SURFACE", "integrated");
    vi.stubEnv("VITE_ALPHA_VIEW", "");
    const opened = await open(world, only("home", "view:Slack"));
    await until(opened.alpha, home.runtime(opened.alpha), Home, (state) => state.tiles.load.status === "Loaded");
    await enterSlack(opened.alpha, ready);
    return opened;
  }

  it("switches to a newly added workspace, clears add-workspace errors and back-cancels, and falls back to the remaining workspace after sign-out", async () => {
    const world = { ...scene(), phone: true };
    const acme = { accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" };
    const beta = { accountId: "T2", teamId: "T2", teamName: "Beta", userId: "U9", userName: "owner" };
    world.slack.accounts = [acme];
    world.slack.joins = beta;
    world.slack.conversations.set("T1", [conversation("C1", { name: "design", title: "design", unread: 1 })]);
    world.slack.conversations.set("T2", [conversation("C2", { name: "shipping", title: "shipping", unread: 2 })]);
    const { alpha } = await openSlackOnPhone(world, () => expect(shownText()).toContain("#design"));

    // spec/app/slack/index.md, "The phone hands the agent only the return of the sign-in the agent started, and only one that carries a code"
    world.slack.consent = "denies";
    await choose("Slack options", "Add workspace");
    await vi.waitFor(() => expect(shownText()).toContain("Slack sign-in was canceled."));
    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("No messages yet"));
    await press("Back to conversations");
    await vi.waitFor(() => expect(shownText()).toContain("#design"));
    expect(shownText()).not.toContain("Slack sign-in was canceled.");

    // spec/app/slack/index.md, "Android brings the owner back to the Slack surface that opened consent"
    world.slack.consent = "leaves";
    await choose("Slack options", "Add workspace");
    await vi.waitFor(() => expect(shownText()).toContain("Waiting for Slack"));
    await vi.waitFor(() => expect(world.slack.resumeConsent).toBeDefined());
    await hardware("back");
    await vi.waitFor(() => expect(world.slack.resumeConsent).toBeUndefined());
    await vi.waitFor(() => expect(shownText()).toContain("#design"));
    expect(shownText()).not.toContain("Waiting for Slack");
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");

    await choose("Slack options", "Add workspace");
    await vi.waitFor(() => expect(world.slack.resumeConsent).toBeDefined());
    await press("Back");
    await vi.waitFor(() => expect(world.slack.resumeConsent).toBeUndefined());
    await vi.waitFor(() => expect(shownText()).toContain("#design"));

    world.slack.consent = "approves";
    await choose("Slack options", "Add workspace");
    await vi.waitFor(() => expect(shownText()).toContain("Beta"));
    await vi.waitFor(() => expect(shownText()).toContain("#shipping"));

    await choose("Slack options", "Sign out Beta");
    await pressOnTop("Sign out");
    await vi.waitFor(() => expect(shownText()).toContain("Acme"));
    await vi.waitFor(() => expect(shownText()).toContain("#design"));
    expect(shownText()).not.toContain("#shipping");
    expect(world.slack.revoked).toEqual(["T2"]);
    expect(waiting.snapshot().get("Slack")).toBe("1 unread");
  });

  it("clears stale messages across conversations, resets thread composer state on hardware back, formats DM search results without #, and drops stale people lookups", async () => {
    const world = { ...scene(), phone: true };
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    world.slack.conversations.set("T1", [
      conversation("C1", { name: "design", title: "design" }),
      conversation("C2", { name: "eng", title: "eng" }),
      conversation("D1", { kind: "direct", name: "ana", title: "Ana Lima" }),
      conversation("G1", { kind: "group", name: "mpdm-alice--bob-1", title: "mpdm-alice--bob-1" }),
    ]);
    world.slack.messages.set("T1/C1", [
      message("1700000003.000100", "Thread reply 1", { threadTs: "1700000002.000100" }),
      message("1700000002.000100", "Mockups v1", { replyCount: 1, latestReply: "1700000003.000100" }),
      message("1700000001.500000", "Coffee mockup"),
    ]);
    world.slack.messages.set("T1/C2", [message("1700000004.000100", "Build green")]);
    world.slack.messages.set("T1/D1", [message("1700000005.000100", "Coffee at noon?", { user: "U1", userName: "owner", own: true })]);
    world.slack.messages.set("T1/G1", [message("1700000006.000100", "Coffee sync?")]);
    world.slack.users.set("T1", [
      { id: "U3", name: "ben", realName: "Ben Ito" },
      { id: "U4", name: "bella", realName: "Bella Chen" },
    ]);
    const { alpha } = await openSlackOnPhone(world, () => expect(shownText()).toContain("#design"));

    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("Mockups v1"));
    await press(/1 repl/);
    await vi.waitFor(() => expect(shownText()).toContain("Thread reply 1"));
    await fill("Reply…", "Stale thread draft");
    await hardware("back");
    await vi.waitFor(() => expect(shownText()).toContain("Mockups v1"));
    expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message #design"]')?.value).toBe("");

    await press("Back to conversations");
    await vi.waitFor(() => expect(shownText()).toContain("#eng"));
    const pendingHistory = Promise.withResolvers<void>();
    world.slack.holdHistory = pendingHistory.promise;
    onTestFinished(() => pendingHistory.resolve());
    await press(/^#eng/);
    await vi.waitFor(() => expect(shownText()).toContain("#eng"));
    expect(shownText()).not.toContain("Mockups v1");
    await drawn(() => pendingHistory.resolve());
    await vi.waitFor(() => expect(shownText()).toContain("Build green"));

    await press("Back to conversations");
    await fill("Search Slack", "coffee");
    await later(alpha, 500);
    await vi.waitFor(() => expect(shownText()).toContain("#design · ana"));
    expect(shownText()).toContain("ana · owner");
    expect(shownText()).toContain("alice, bob · ana");
    expect(shownText()).not.toContain("#ana");
    expect(shownText()).not.toContain("#mpdm-");
    await hardware("back");
    await vi.waitFor(() => expect(input("Search Slack")?.value).toBe(""));

    const slowUsers = Promise.withResolvers<void>();
    world.slack.holdUsers = new Map([["b", slowUsers.promise]]);
    onTestFinished(() => slowUsers.resolve());
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    await choose("Slack options", "New message");
    await fill("Find a person", "b");
    const finder = () => screenShown("slack", 1, false, true, false);
    const first = finder();
    const available = (offer: ReturnType<typeof finder>) => [
      screenRunNow({ type: "screen_fill", label: "Find a person", value: "next" }, false, screenVisit(offer, "Fill Find a person with next")),
      screenRunNow({ type: "screen_press", label: "Close new message" }, false, screenVisit(offer, "Press Close new message")),
    ];
    expect(available(first)).toEqual(["ControlRunsNow", "ControlRunsNow"]);
    await fill("Find a person", "ben");
    await vi.waitFor(() => expect(button(/Ben Ito/)).toBeDefined());
    expect(available(first)).toEqual(["ControlNotRun", "ControlNotRun"]);
    const withMatches = finder();
    expect(available(withMatches)).toEqual(["ControlRunsNow", "ControlRunsNow"]);
    expect(JSON.stringify(withMatches?.description)).not.toMatch(/ben|ito|U3\b|Acme/iu);
    await drawn(() => slowUsers.resolve());
    await drawn(() => Promise.resolve());
    expect(button(/Bella Chen/)).toBeUndefined();
    const secondLookup = Promise.withResolvers<void>();
    onTestFinished(() => secondLookup.resolve());
    world.slack.holdUsers.set("bella", secondLookup.promise);
    await fill("Find a person", "bella");
    await vi.waitFor(() => expect(world.slack.holdUsers?.has("bella")).toBe(false));
    expect(button(/Ben Ito/)).toBeUndefined();
    await drawn(() => secondLookup.resolve());
    await vi.waitFor(() => expect(button(/Bella Chen/)).toBeDefined());
    await pressOnTop("Close new message");
    await choose("Slack options", "New message");
    await vi.waitFor(() => expect(input("Find a person")?.value).toBe(""));
    expect(shownText()).toContain("Search your workspace");
    expect(available(withMatches)).toEqual(["ControlNotRun", "ControlNotRun"]);
    const previousOwner = Promise.withResolvers<void>();
    onTestFinished(() => previousOwner.resolve());
    world.slack.holdUsers.set("ito", previousOwner.promise);
    await fill("Find a person", "ito");
    await vi.waitFor(() => expect(world.slack.holdUsers?.has("ito")).toBe(false));
    const held = finder();
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Next team", userId: "U5", userName: "next" }];
    slackChanged(world.slack, { kind: "accounts", accountId: "T1" });
    await later(alpha, 4500);
    await vi.waitFor(() => expect(shownText()).toContain("Next team"));
    expect(available(held)).toEqual(["ControlNotRun", "ControlNotRun"]);
    expect(input("Find a person")).toBeNull();
    await drawn(() => previousOwner.resolve());
    await vi.waitFor(() => expect(world.slack.userLookups).toContain("ito"));
    await choose("Slack options", "New message");
    await vi.waitFor(() => expect(input("Find a person")?.value).toBe(""));
    expect(button(/Ben Ito/)).toBeUndefined();
  });

  it("cancels first-time sign-in on hardware back, locks draft send while in flight, and shows honest failure on a refused draft", async () => {
    const world = { ...scene(), phone: true };
    world.slack.consent = "leaves";
    world.slack.conversations.set("T1", [conversation("C1", { name: "design", title: "design" })]);
    const { alpha } = await openSlackOnPhone(world, () => expect(button("Connect workspace")).toBeDefined());

    // spec/app/slack/index.md, "Android brings the owner back to the Slack surface that opened consent"
    await press("Connect workspace");
    await vi.waitFor(() => expect(shownText()).toContain("Waiting for Slack"));
    await vi.waitFor(() => expect(world.slack.resumeConsent).toBeDefined());
    await hardware("back");
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.length === 0);
    await vi.waitFor(() => expect(world.slack.resumeConsent).toBeUndefined());

    world.slack.consent = "closes";
    await enterSlack(alpha, () => expect(button("Connect workspace")).toBeDefined());
    expect(shownText()).not.toContain("Waiting for Slack");
    await press("Connect workspace");
    await vi.waitFor(() => expect(shownText()).toContain("Browser closed before Slack returned. If you just signed in to Slack, try connecting again to approve Alpha."));
    expect(shownText()).not.toContain("Waiting for Slack");
    world.slack.consent = "approves";
    await press("Connect workspace");
    await vi.waitFor(() => expect(shownText()).toContain("Acme"));

    const draftText = "Deploy now <!here>";
    world.slack.drafts = [
      { id: "d-fail", accountId: "T1", teamName: "Acme", channel: "C1", destination: "#design", text: draftText, revision: 1, phase: "open" },
    ];
    world.slack.approvePhase = "not_sent";
    const pendingApprove = Promise.withResolvers<void>();
    world.slack.holdApprove = pendingApprove.promise;
    onTestFinished(() => pendingApprove.resolve());
    slackChanged(world.slack, { kind: "draft", accountId: "T1" });
    await later(alpha, 4500);
    await vi.waitFor(() => expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message to Acme · #design"]')?.value).toBe(draftText));

    await press("Send");
    await vi.waitFor(() => expect(button("Send")?.getAttribute("aria-busy")).toBe("true"));
    await press("Send");
    expect(world.slack.approveCalls).toBe(1);
    await drawn(() => pendingApprove.resolve());

    await vi.waitFor(() => expect(shownText()).toContain("Slack didn’t send this message."));
    expect(shownText()).toContain(draftText);
    expect(button("Send")).toBeUndefined();
    await press("Decline");
    await vi.waitFor(() => expect(shownText()).not.toContain("Slack didn’t send this message."));
  });

  it("shows waiting drafts while a conversation or thread is open, approves or declines them in place, and keeps dismissed failures hidden across back navigation", async () => {
    const world = { ...scene(), phone: true };
    const camilla = conversation("D1", { kind: "direct", name: "camilla", title: "Camilla" });
    const threadMessages = [
      message("1700000003.000100", "Thread reply 1", { threadTs: "1700000002.000100" }),
      message("1700000002.000100", "Mockups ready", { replyCount: 1, latestReply: "1700000003.000100" }),
    ];
    world.slack.messages.set("T1/C1", threadMessages);
    world.slack.conversations.set("T1", [camilla, conversation("C1", { name: "design", title: "design" })]);
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    const { alpha } = await openSlackOnPhone(world, () => expect(shownText()).toContain("Camilla"));

    await press(/^#design/);
    await vi.waitFor(() => expect(button("Back to conversations")).toBeDefined());
    expect(shownText()).toContain("Mockups ready");

    world.slack.drafts = [
      { id: "d-conv", accountId: "T1", teamName: "Acme", channel: "D1", destination: "Camilla", text: "hello", revision: 1, phase: "open" },
    ];
    slackChanged(world.slack, { kind: "draft", accountId: "T1" });
    await later(alpha, 4500);
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-slack-conversation] [data-alpha-review="d-conv"]')).not.toBeNull());
    await fill("Message to Acme · Camilla", "hello from channel");
    await drawn(() => document.querySelector<HTMLButtonElement>('[data-alpha-review="d-conv"] [data-alpha-review-send]')?.click());
    await vi.waitFor(() => expect(world.slack.drafts.find((one) => one.id === "d-conv")?.phase).toBe("sent"));
    expect(world.slack.posted.at(-1)).toEqual({ channel: "D1", text: "hello from channel" });
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-review="d-conv"]')).toBeNull());
    expect(shownText()).toContain("Mockups ready");

    await press(/1 repl/);
    await vi.waitFor(() => expect(shownText()).toContain("Thread reply 1"));
    world.slack.drafts = [
      ...world.slack.drafts,
      { id: "d-thread", accountId: "T1", teamName: "Acme", channel: "C1", destination: "#design", text: "Joining thread", threadTs: "1700000002.000100", revision: 1, phase: "open" },
    ];
    slackChanged(world.slack, { kind: "draft", accountId: "T1" });
    await later(alpha, 4500);
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-slack-conversation] [data-alpha-review="d-thread"]')).not.toBeNull());
    await press("Decline");
    await vi.waitFor(() => expect(world.slack.drafts.find((one) => one.id === "d-thread")?.phase).toBe("declined"));
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-review="d-thread"]')).toBeNull());

    await press("Back to channel");
    await vi.waitFor(() => expect(shownText()).toContain("Mockups ready"));
    world.slack.drafts = [
      ...world.slack.drafts,
      { id: "d-failed", accountId: "T1", teamName: "Acme", channel: "C1", destination: "#design", text: "Retry later", revision: 1, phase: "not_sent" },
    ];
    slackChanged(world.slack, { kind: "draft", accountId: "T1" });
    await later(alpha, 4500);
    await vi.waitFor(() => expect(shownText()).toContain("Slack didn’t send this message."));
    await press("Decline");
    await vi.waitFor(() => expect(shownText()).not.toContain("Slack didn’t send this message."));
    await press("Back to conversations");
    await vi.waitFor(() => expect(shownText()).toContain("#design"));
    expect(shownText()).not.toContain("Slack didn’t send this message.");
    expect(shownText()).not.toContain("Retry later");
    const backSvg = document.querySelector<SVGElement>("header button[aria-label='Back'] svg");
    expect(backSvg?.classList.contains("lucide-chevron-left")).toBe(true);
    expect(backSvg?.classList.contains("lucide-arrow-left")).toBe(false);
  });

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"
  it("groups All into Channels and Direct messages, opens Workspaces and New message directly from the header, renders safe mrkdwn with cached avatars, and uses the shared bottom bar", async () => {
    const sampleImg = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkmP+/HgAEtAI1xQ0x2QAAAABJRU5ErkJggg==";
    const world = { ...scene(), phone: true };
    world.slack.accounts = [
      { accountId: "W1", teamId: "W1", teamName: "Alpha HQ", userId: "U1", userName: "nubs" },
      { accountId: "W2", teamId: "W2", teamName: "Delta Lab", userId: "U9", userName: "nubs" },
    ];
    world.slack.conversations.set("W1", [
      conversation("C1", { name: "design", title: "design", unread: 1 }),
      conversation("D1", { kind: "direct", name: "nubs", title: "nubs (you)" }),
    ]);
    world.slack.conversations.set("W2", [conversation("C2", { name: "ops", title: "ops" })]);
    world.slack.users.set("W1", [{ id: "U2", name: "ana", realName: "Ana Lima", image: sampleImg }]);
    world.slack.messages.set("W1/C1", [
      message("1700000004.000100", "Ship *bold*, _italic_, ~old~, `pnpm test`, &lt;script&gt;alert(1)&lt;/script&gt;\n&gt; quoted line\n```\nconst x = 1\n```", {
        user: "U2",
        userName: "Ana Lima",
        reactions: [{ name: "fire", count: 1, mine: false }],
      }),
      message("1700000002.000100", "Ping <@U2> about snake_case_token", { user: "U2", userName: "Ana Lima" }),
    ]);

    await openSlackOnPhone(world, () => expect(shownText()).toContain("#design"));

    expect(document.querySelector('ul[aria-label="Channels"]')).not.toBeNull();
    expect(document.querySelector('ul[aria-label="Direct messages"]')).not.toBeNull();
    expect(button(/^nubs \(you\)/)?.querySelector('[role="img"]')?.textContent).toBe("N");

    await press("Switch workspace, Alpha HQ");
    await vi.waitFor(() => expect(shownText()).toContain("Delta Lab"));
    expect(button("Add workspace")).toBeDefined();
    await pressOnTop("Close workspaces");

    await press("New message");
    await vi.waitFor(() => expect(input("Find a person")).not.toBeNull());
    await pressOnTop("Close new message");

    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("snake_case_token"));

    const log = document.querySelector<HTMLElement>('[role="log"][aria-label="Slack messages"]');
    expect(log?.className).not.toContain("divide-y");
    expect(document.querySelector('[data-alpha-date-divider]')).not.toBeNull();
    expect(document.querySelector("article strong")?.textContent).toBe("bold");
    expect(document.querySelector("article em")?.textContent).toBe("italic");
    expect(document.querySelector("article del")?.textContent).toBe("old");
    expect([...document.querySelectorAll("article code")].map((el) => el.textContent)).toEqual(["pnpm test", "const x = 1"]);
    expect(shownText()).toContain("<script>alert(1)</script>");
    expect(document.querySelector("article script")).toBeNull();
    expect(document.querySelector("article em")?.textContent).not.toContain("case");

    const composerField = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message #design"]');
    expect(composerField?.placeholder).toBe("Message");
    expect(document.documentElement.hasAttribute("data-alpha-covers-dock")).toBe(true);
    expect(document.querySelector('button[aria-label="Add reaction"]')).not.toBeNull();

    await press("Open #design info");
    await vi.waitFor(() => expect(shownText()).toContain("Public channel"));
    expect(button("Mute conversation")).toBeDefined();
    await pressOnTop("Close channel info");

    await drawn(() => document.querySelector<HTMLElement>('article[aria-label^="Ana Lima at "]')?.click());
    await vi.waitFor(() => expect([...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].some((one) => one.textContent === "Reply in thread")).toBe(true));
    expect([...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].some((one) => one.textContent === "Copy")).toBe(true);
    await drawn(() => [...document.querySelectorAll<HTMLElement>('[role="menuitem"]')].find((one) => one.textContent === "Reply in thread")?.click());
    await vi.waitFor(() => expect(button("Back to channel")).toBeDefined());
    expect(shownText()).not.toContain("Also send to");
    expect(document.querySelector('[role="checkbox"]')).toBeNull();
    expect(document.querySelector('[data-alpha-composer]')).not.toBeNull();
  });

  // spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  it("opens the attach sheet from the Slack composer, rejects files over 4 MB, and uploads photos and thread files", async () => {
    const world = { ...scene(), phone: true };
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    world.slack.conversations.set("T1", [conversation("C1", { name: "design", title: "design" })]);
    world.slack.messages.set("T1/C1", [
      message("1700000002.000100", "Share the latest screenshots here", { replyCount: 1, latestReply: "1700000003.000100" }),
      message("1700000003.000100", "Thread started", { threadTs: "1700000002.000100" }),
    ]);

    await openSlackOnPhone(world, () => expect(shownText()).toContain("#design"));
    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("Share the latest screenshots here"));

    await press("Attach media");
    await vi.waitFor(() => expect(document.querySelector('[data-alpha-attach-sheet="slack"]')).not.toBeNull());
    expect(button("Photo")).toBeDefined();
    expect(button("File")).toBeDefined();
    expect(shownText()).toContain("Max 4 MB per attachment");

    const read = Promise.withResolvers<ArrayBuffer>();
    const previous = new File(["old"], "retired.txt", { type: "text/plain" });
    Object.defineProperty(previous, "arrayBuffer", { value: () => read.promise });
    const earlier = document.querySelector<HTMLInputElement>('input[aria-label="Choose file"]');
    if (!earlier) throw new Error("Missing file chooser");
    await drawn(() => {
      Object.defineProperty(earlier, "files", { configurable: true, value: [previous] });
      earlier.dispatchEvent(new Event("change", { bubbles: true }));
    });
    await pressOnTop("Close attachments");
    await press("Attach media");
    await vi.waitFor(() => expect(button("File")).toBeDefined());

    const fileInput = document.querySelector<HTMLInputElement>('input[type="file"][aria-label="Choose file"]');
    expect(fileInput).not.toBeNull();
    const oversized = new File([new Uint8Array(4 * 1024 * 1024 + 1)], "huge.pdf", { type: "application/pdf" });
    await drawn(() => {
      Object.defineProperty(fileInput!, "files", { configurable: true, value: [oversized] });
      fileInput!.dispatchEvent(new Event("change", { bubbles: true }));
    });
    await vi.waitFor(() => expect(shownText()).toContain("Attachments must be 4 MB or smaller."));

    const photoInput = document.querySelector<HTMLInputElement>('input[type="file"][aria-label="Choose photo"]');
    expect(photoInput).not.toBeNull();
    const tinyPng = Uint8Array.from(atob("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkmP+/HgAEtAI1xQ0x2QAAAABJRU5ErkJggg=="), (c) => c.charCodeAt(0));
    await drawn(() => {
      Object.defineProperty(photoInput!, "files", { configurable: true, value: [new File([tinyPng], "mockup.png", { type: "image/png" })] });
      photoInput!.dispatchEvent(new Event("change", { bubbles: true }));
    });
    await vi.waitFor(() => expect(shownText()).toContain("mockup.png"));
    await fill("Caption", "Updated hero mockup");
    await drawn(() => read.resolve(new Uint8Array([111, 108, 100]).buffer));
    await pressOnTop("Send photo");

    await vi.waitFor(() => expect(world.slack.uploadedFiles).toHaveLength(1));
    expect(world.slack.uploadedFiles[0]).toMatchObject({
      accountId: "T1",
      channelId: "C1",
      fileName: "mockup.png",
      mimeType: "image/png",
      comment: "Updated hero mockup",
    });
    await vi.waitFor(() => expect(shownText()).toContain("Updated hero mockup (mockup.png)"));

    await press(/1 repl/);
    await vi.waitFor(() => expect(shownText()).toContain("Thread started"));
    await press("Attach media");
    await vi.waitFor(() => expect(shownText()).toContain("Replying in #design thread"));

    const threadFileInput = document.querySelector<HTMLInputElement>('input[type="file"][aria-label="Choose file"]');
    await drawn(() => {
      Object.defineProperty(threadFileInput!, "files", { configurable: true, value: [new File(["hello world"], "notes.txt", { type: "text/plain" })] });
      threadFileInput!.dispatchEvent(new Event("change", { bubbles: true }));
    });
    await vi.waitFor(() => expect(shownText()).toContain("notes.txt"));
    await pressOnTop("Send file");

    await vi.waitFor(() => expect(world.slack.uploadedFiles).toHaveLength(2));
    expect(world.slack.uploadedFiles[1]).toMatchObject({
      accountId: "T1",
      channelId: "C1",
      fileName: "notes.txt",
      mimeType: "text/plain",
      threadTs: "1700000002.000100",
    });
  });

  // spec/app/slack/index.md, "A Slack notice opens its conversation in its workspace, and its thread for a reply in one, while the agent holds that workspace; any other opens the list where the drafts wait"
  it("preserves thread replies when history finishes after replies on a cold-start thread deep-link", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "integrated");
    vi.stubEnv("VITE_ALPHA_VIEW", "");
    const world = { ...scene(), phone: true };
    const slowHistory = Promise.withResolvers<void>();
    onTestFinished(() => slowHistory.resolve());
    world.slack.holdHistory = slowHistory.promise;
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    world.slack.conversations.set("T1", [conversation("C1", { name: "design", title: "design" })]);
    world.slack.messages.set("T1/C1", [
      message("1700000003.000100", "Deep-linked thread reply stays intact", { threadTs: "1700000002.000100" }),
      message("1700000002.000100", "Starter message for deep link", { replyCount: 1, latestReply: "1700000003.000100" }),
    ]);
    tapNotice(world.noticeTaps, "alphaphone://slack/conversations/T1/C1/1700000002.000100");
    const { alpha } = await open(world, only("home", "view:Slack"));
    await until(alpha, alpha.runtime, Shell, (state) => state.trail.at(-1) === "Slack");
    await vi.waitFor(() => expect(shownText()).toContain("Deep-linked thread reply stays intact"));
    await drawn(() => slowHistory.resolve());
    await vi.waitFor(() => expect(world.slack.marked).toEqual(["C1@1700000002.000100"]));
    expect(shownText()).toContain("Deep-linked thread reply stays intact");
  });

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"
  it("renders rich Block Kit blocks, link unfurls, file previews, and sender profiles while dropping unsafe URLs", async () => {
    const world = { ...scene(), phone: true };
    const openSpy = vi.spyOn(window, "open").mockImplementation(() => null);
    onTestFinished(() => openSpy.mockRestore());
    const avatarUrl = "https://cdn.example.test/avatars/ben.png";
    const peerAvatarUrl = "https://cdn.example.test/avatars/ana.png";
    const previewImg = "https://cdn.example.test/images/release-graph.png";
    const thumbImg = "https://cdn.example.test/thumbs/spec-sheet.png";
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    world.slack.conversations.set("T1", [
      conversation("C1", {
        name: "releases",
        title: "releases",
        topic: "Daily release coordination",
        purpose: "Shipping notes and build alerts",
        memberCount: 14,
      }),
      conversation("D1", {
        kind: "direct",
        name: "ana",
        title: "Ana Lima",
        peer: "U2",
        peerImage: peerAvatarUrl,
      }),
    ]);
    world.slack.users.set("T1", [
      {
        id: "U3",
        name: "releasebot",
        realName: "Release Bot",
        image: avatarUrl,
        title: "Release Automation",
        statusEmoji: ":rocket:",
        statusText: "Shipping v1398",
        isBot: true,
      },
      {
        id: "U2",
        name: "ana",
        realName: "Ana Lima",
        image: peerAvatarUrl,
        title: "Design Lead",
      },
    ]);
    world.slack.messages.set("T1/C1", [
      message("1700000010.000100", "Fallback notification text", {
        user: "U3",
        userName: "Release Bot",
        userImage: avatarUrl,
        permalink: "https://acme.slack.com/archives/C1/p1700000010000100",
        blocks: [
          { type: "header", blockId: "b-hdr", text: "Release v1398 Summary" },
          {
            type: "section",
            blockId: "b-sec",
            text: "Triggered by <@U3> for *production* rollout.",
            fields: ["*Channel*\n#releases", "*Status*\nGreen"],
            accessory: {
              type: "image",
              imageUrl: thumbImg,
              altText: "Build badge",
            },
          },
          { type: "divider", blockId: "b-div" },
          {
            type: "context",
            blockId: "b-ctx",
            elements: [
              { type: "image", imageUrl: avatarUrl, altText: "Bot icon" },
              { type: "text", text: "Verified on `main`" },
            ],
          },
          {
            type: "image",
            blockId: "b-img",
            imageUrl: previewImg,
            altText: "Latency chart",
            title: "Build Metrics",
          },
          {
            type: "actions",
            blockId: "b-act",
            elements: [
              {
                type: "button",
                actionId: "open-dashboard",
                text: "Open Dashboard",
                url: "https://status.example.test/builds/1398",
                style: "primary",
              },
              {
                type: "button",
                actionId: "rollback-release",
                text: "Rollback Release",
                url: "https://status.example.test/rollback/1398",
                style: "danger",
                confirm: {
                  title: "Rollback v1398?",
                  text: "This opens the rollback runbook.",
                  confirm: "Open rollback",
                  deny: "Keep live",
                },
              },
              {
                type: "button",
                actionId: "unsafe-btn",
                text: "Unsafe Link",
                url: "javascript:alert(1)",
              },
            ],
          },
        ],
        attachments: [
          {
            color: "good",
            pretext: "Unfurled preview below",
            serviceName: "GitHub",
            authorName: "Alpha Release",
            authorLink: "https://github.com/AlphaPhone",
            title: "AlphaPhone/alpha#2489",
            titleLink: "https://github.com/AlphaPhone/alpha/pull/2489",
            text: "Validate launcher offers before download",
            fields: [
              { title: "Checks", value: "17/17 passing", short: true },
              { title: "Target", value: "develop", short: true },
            ],
            footer: "GitHub Pull Request",
          },
          {
            title: "Blocked Credential Link",
            titleLink: "https://user:secret@evil.example.test/phish",
            imageUrl: "http://insecure.example.test/pixel.png",
            fallback: "Safe fallback body",
          },
        ],
        files: [
          {
            id: "F-spec",
            name: "release-notes.pdf",
            title: "Release Notes v1398",
            fileType: "pdf",
            size: 204800,
            permalink: "https://files.example.test/release-notes.pdf",
            thumbUrl: thumbImg,
          },
        ],
      }),
    ]);

    await openSlackOnPhone(world, () => expect(shownText()).toContain("#releases"));

    expect(button(/^Ana Lima/)).toBeDefined();

    await press(/^#releases/);
    await vi.waitFor(() => expect(shownText()).toContain("Release v1398 Summary"));
    expect(shownText()).toContain("Daily release coordination");
    expect(shownText()).toContain("Unfurled preview below");
    expect(shownText()).toContain("AlphaPhone/alpha#2489");
    expect(shownText()).toContain("17/17 passing");
    expect(shownText()).toContain("Release Notes v1398");
    expect(shownText()).toContain("PDF - 200.0 KB");
    expect(shownText()).not.toContain("Fallback notification text");

    const dashboardLink = [...document.querySelectorAll<HTMLAnchorElement>("article a")].find((a) => a.textContent?.includes("Open Dashboard"));
    expect(dashboardLink?.href).toBe("https://status.example.test/builds/1398");
    const prLink = [...document.querySelectorAll<HTMLAnchorElement>("article a")].find((a) => a.textContent === "AlphaPhone/alpha#2489");
    expect(prLink?.href).toBe("https://github.com/AlphaPhone/alpha/pull/2489");
    const fileLink = [...document.querySelectorAll<HTMLAnchorElement>("article a")].find((a) => a.textContent?.includes("Release Notes v1398"));
    expect(fileLink?.href).toBe("https://files.example.test/release-notes.pdf");

    expect([...document.querySelectorAll<HTMLAnchorElement>("article a")].some((a) => a.href.includes("javascript:") || a.href.includes("evil.example.test"))).toBe(false);
    expect([...document.querySelectorAll<HTMLImageElement>("article img")].some((img) => img.src.startsWith("http://"))).toBe(false);
    const chartImg = document.querySelector<HTMLImageElement>('article img[alt="Latency chart"]');
    expect(chartImg?.getAttribute("src")).toBe(previewImg);

    await press("Open #releases info");
    await vi.waitFor(() => expect(shownText()).toContain("14 members"));
    expect(shownText()).toContain("Shipping notes and build alerts");
    await pressOnTop("Close channel info");

    await vi.waitFor(() => expect(button("@Release Bot")).toBeDefined());
    await press("@Release Bot");
    await vi.waitFor(() => expect(shownText()).toContain("Release Automation"));
    expect(shownText()).toContain("Shipping v1398");
    expect(shownText()).toContain("Bot");
    await pressOnTop("Close profile");

    await press("Rollback Release");
    await vi.waitFor(() => expect(shownText()).toContain("Rollback v1398?"));
    await pressOnTop("Open rollback");
    expect(openSpy).toHaveBeenCalledWith("https://status.example.test/rollback/1398", "_blank", "noopener,noreferrer");

    await press("Unsafe Link");
    expect(openSpy).toHaveBeenCalledWith("https://acme.slack.com/archives/C1/p1700000010000100", "_blank", "noopener,noreferrer");
  });

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  it("keeps the pages the owner loaded and shows the whole of a long thread as changes arrive", async () => {
    const world = { ...scene(), phone: true };
    const numbered = (count: number, name: string) => Array.from({ length: count }, (_, index) => `${name}-${index + 1}`);
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    world.slack.conversations.set("T1", numbered(60, "room").map((name) => conversation(name, { name, title: name })));
    world.slack.messages.set("T1/room-1", [
      ...numbered(60, "reply").map((text, index) => message(`17000010${String(index + 10)}.000100`, text, { threadTs: "1700001000.000100" })).reverse(),
      message("1700001000.000100", "Long thread", { threadTs: "1700001000.000100", replyCount: 60, latestReply: "1700001069.000100" }),
      ...numbered(60, "note").map((text, index) => message(`17000000${String(index + 10)}.000100`, text)).reverse(),
    ]);
    const { alpha } = await openSlackOnPhone(world, () => expect(shownText()).toContain("#room-50"));
    const changed = async (channel?: string) => {
      slackChanged(world.slack, { kind: channel === undefined ? "counts" : "message", accountId: "T1", ...(channel === undefined ? {} : { channel }) });
      await later(alpha, 4500);
    };
    await later(alpha, 4500);
    await press("Load more");
    await vi.waitFor(() => expect(shownText()).toContain("#room-60"));
    world.slack.conversations.set("T1", (world.slack.conversations.get("T1") ?? []).map((one) => one.id === "room-2" ? { ...one, name: "renamed", title: "renamed" } : one));
    await changed();
    await vi.waitFor(() => expect(shownText()).toContain("#renamed"));
    expect(shownText()).toContain("#room-60");

    await press(/^#room-1(?!\d)/);
    await vi.waitFor(() => expect(shownText()).toContain("note-60"));
    const slowPage = Promise.withResolvers<void>();
    onTestFinished(() => slowPage.resolve());
    world.slack.holdHistory = slowPage.promise;
    await press("Load older messages");
    await press("Load older messages");
    const timesShown = (words: string) => [...document.querySelectorAll("article p")].filter((line) => heard(line) === words).length;
    await vi.waitFor(() => expect(timesShown("note-5")).toBe(1));
    await drawn(() => slowPage.resolve());
    await later(alpha, 0);
    expect(timesShown("note-5")).toBe(1);
    world.slack.messages.set("T1/room-1", [message("1700002000.000100", "Newest note"), ...(world.slack.messages.get("T1/room-1") ?? [])]);
    await changed("room-1");
    await vi.waitFor(() => expect(shownText()).toContain("Newest note"));
    expect(shownText()).toContain("note-5");
    await vi.waitFor(() => expect(world.slack.marked).toEqual(["room-1@1700001000.000100", "room-1@1700002000.000100"]));
    world.slack.refusesMarks = true;
    world.slack.messages.set("T1/room-1", [message("1700003000.000100", "Unmarkable note"), ...(world.slack.messages.get("T1/room-1") ?? [])]);
    await changed("room-1");
    await vi.waitFor(() => expect(world.slack.marked).toContain("room-1@1700003000.000100"));
    await later(alpha, 4500);
    await later(alpha, 4500);
    expect(world.slack.marked.filter((mark) => mark === "room-1@1700003000.000100")).toHaveLength(1);
    await choose("Message actions", "🔥");
    await vi.waitFor(() => expect(button("fire, 1")).toBeDefined());
    expect(shownText()).toContain("note-5");

    await press(/60 repl/);
    await vi.waitFor(() => expect(shownText()).toContain("reply-60"));
    await fill("Reply…", "Joining late");
    await press("Send");
    await vi.waitFor(() => expect(shownText()).toContain("Joining late"));
  });

  it("filters the Slack slash command tray, runs built-in workspace commands, refuses invalid ones, and exits on /leave", async () => {
    const world = { ...scene(), phone: true };
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    world.slack.conversations.set("T1", [
      conversation("C1", { name: "design", title: "design", topic: "Initial topic" }),
      conversation("C2", { name: "general", title: "general" }),
    ]);
    world.slack.messages.set("T1/C1", [
      message("1700000001.000100", "Welcome to design"),
      message("1700000000.000100", "<@UANN> and <@UANNA>: Q&amp;A at 3 &lt; 4", { user: "U1", userName: "owner", own: true }),
    ]);
    world.slack.users.set("T1", [{ id: "UANN", name: "ann", realName: "Ann" }, { id: "UANNA", name: "anna", realName: "Anna" }]);
    const sendSlack = () => drawn(() => {
      const send = document.querySelector<HTMLButtonElement>('[data-alpha-slack-conversation] button[aria-label="Send"]');
      if (send === null || send.disabled) throw new Error("Send button unavailable");
      send.click();
    });

    await openSlackOnPhone(world, () => expect(shownText()).toContain("#design"));
    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("Initial topic"));

    await fill("Message #design", "/to");
    await vi.waitFor(() => expect(document.querySelector('[role="listbox"][aria-label="Slack slash commands"]')).not.toBeNull());
    const topicOption = [...document.querySelectorAll<HTMLButtonElement>('[role="option"]')].find((el) => el.textContent?.includes("/topic"));
    expect(topicOption).toBeDefined();
    await drawn(() => topicOption!.click());
    expect(document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message #design"]')?.value).toBe("/topic ");

    await fill("Message #design", "/topic Ship rich Slack UI");
    await sendSlack();
    await vi.waitFor(() => expect(shownText()).toContain("Updated channel topic."));
    await vi.waitFor(() => expect(shownText()).toContain("Ship rich Slack UI"));
    expect(world.slack.ranCommands.at(-1)).toEqual({ accountId: "T1", channel: "C1", command: "topic", text: "Ship rich Slack UI" });

    await fill("Message #design", "/me verifies slash commands");
    await sendSlack();
    await vi.waitFor(() => expect(shownText()).toContain("verifies slash commands"));

    await fill("Message #design", "/shrug works cleanly");
    await sendSlack();
    await vi.waitFor(() => expect(shownText()).toContain("works cleanly"));

    await fill("Message #design", "/mute");
    await sendSlack();
    await vi.waitFor(() => expect(shownText()).toContain("Muted conversation."));
    expect(shownText()).toContain("Muted");

    await fill("Message #design", "/unmute");
    await sendSlack();
    await vi.waitFor(() => expect(shownText()).toContain("Unmuted conversation."));

    const commandsBeforeInvalid = world.slack.ranCommands.length;
    await fill("Message #design", "/topic");
    await sendSlack();
    await vi.waitFor(() => expect(shownText()).toContain("/topic requires text (/topic <text>)."));
    expect(world.slack.ranCommands.length).toBe(commandsBeforeInvalid);

    await fill("Message #design", "/deploy prod");
    await sendSlack();
    await vi.waitFor(() => expect(shownText()).toContain("Unknown command /deploy."));
    expect(world.slack.ranCommands.length).toBe(commandsBeforeInvalid);
    const composer = () => document.querySelector<HTMLTextAreaElement>('[data-alpha-slack-conversation] textarea[aria-label="Message #design"]');
    expect(composer()?.value).toBe("/deploy prod");

    world.slack.refusesPosts = true;
    await fill("Message #design", "Only admins may post");
    await sendSlack();
    await vi.waitFor(() => expect(shownText()).toContain("Not sent"));
    expect(composer()?.value).toBe("Only admins may post");
    await fill("Message #design", "");

    // spec/app/slack/index.md, "A mention reads as the person the workspace's directory names, as the label Slack gave it until then, and never as their member id; only a person the directory found opens a profile"
    const mine = () => world.slack.messages.get("T1/C1")?.find((one) => one.ts === "1700000000.000100")?.text;
    await drawn(() => document.querySelector('article[aria-label^="owner at "] button[aria-label="Message actions"]')?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true })));
    await drawn(() => [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((one) => one.textContent === "Edit")?.click());
    expect(composer()?.value).toBe("@Ann and @Anna: Q&A at 3 < 4");
    await drawn(() => {
      const field = composer();
      if (field === null) throw new Error("The Slack composer is unavailable");
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, "value")?.set?.call(field, "@Anna: Q&A at 3 < 4");
      field.setSelectionRange(0, 0);
      field.dispatchEvent(new Event("input", { bubbles: true }));
    });
    await press("Save edit");
    await vi.waitFor(() => expect({ draft: composer()?.value, saves: button("Save edit") !== undefined }).toEqual({ draft: "@Anna: Q&A at 3 < 4", saves: true }));
    expect(shownText()).toContain("Slack refused the edit.");
    world.slack.refusesPosts = false;
    await press("Save edit");
    await vi.waitFor(() => expect(mine()).toBe("<@UANNA>: Q&amp;A at 3 &lt; 4"));
    await vi.waitFor(() => expect(shownText()).not.toContain("Slack refused the edit."));

    const slowPost = Promise.withResolvers<void>();
    onTestFinished(() => slowPost.resolve());
    world.slack.holdPost = slowPost.promise;
    world.slack.refusesPosts = true;
    await fill("Message #design", "Answered late");
    await sendSlack();
    await press("Back to conversations");
    await press(/^#general/);
    await fill("Message #general", "Next");
    await drawn(() => slowPost.resolve());
    await vi.waitFor(() => expect(document.querySelector<HTMLButtonElement>('[data-alpha-slack-conversation] button[aria-label="Send"]')?.disabled).toBe(false));
    expect(shownText()).not.toContain("Not sent");
    await press("Back to conversations");
    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("Not sent"));
    world.slack.refusesPosts = false;
    await choose("Message actions", "🔥");
    await vi.waitFor(() => expect(button("fire, 1")).toBeDefined());
    expect(shownText()).toContain("Not sent");

    await fill("Message #design", "/leave");
    await sendSlack();
    await vi.waitFor(() => expect(shownText()).toContain("#general"));
    expect(shownText()).not.toContain("#design");
  });

  it("exits the loading spinner with a retry state when the agent is unreachable and hides the dead root back button in standalone mode", async () => {
    const world = { ...scene(), phone: true };
    world.slack.unreachable = true;
    const surface = { mode: "app", view: "Slack" } as const;
    await openOver(fakeWorld(world), mountsFor(surface, mounts), { surface, world });
    await vi.waitFor(() => expect(shownText()).toContain("Slack unreachable"));
    expect(document.querySelector('[aria-label="Loading Slack"]')).toBeNull();
    expect(button("Try again")).toBeDefined();
    expect(button(/^Back/)).toBeUndefined();

    world.slack.unreachable = false;
    await press("Try again");
    await vi.waitFor(() => expect(shownText()).toContain("Connect Slack"));
    expect(shownText()).not.toContain("Slack unreachable");
    expect(button(/^Back/)).toBeUndefined();
  });

  it("opens a Slack system DM by its peer and keeps similarly named people and channels separate", async () => {
    const world = { ...scene(), phone: true };
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    world.slack.conversations.set("T1", [
      conversation("D1", { kind: "direct", title: "USLACK", peer: "USLACK" }),
      conversation("D2", { kind: "direct", name: "USLACKBOT", title: "USLACKBOT", peer: "USLACKBOT", unread: 1 }),
      conversation("D3", { kind: "direct", title: "USLACKBOT", peer: "U8" }),
      conversation("D4", { kind: "direct", title: "constructor", peer: "U9" }),
      conversation("C1", { name: "uslackbot", title: "uslackbot" }),
    ]);
    world.slack.messages.set("T1/D2", [message("1700000002.000100", "Welcome <@USLACK> and <@USLACKBOT|Helper>", {
      user: "USLACKBOT", userName: "USLACKBOT",
    })]);
    const { alpha } = await openSlackOnPhone(world, () => expect(button(/^Slackbot/)).toBeDefined());
    for (const label of [/^USLACKBOT/, /^constructor/, /^#uslackbot/]) expect(button(label)).toBeDefined();
    await fill("Search Slack", "Welcome");
    await later(alpha, 500);
    await vi.waitFor(() => expect(button(/^Slackbot.*Welcome/)).toBeDefined());
    await press(/^Slackbot.*Welcome/);
    await vi.waitFor(() => expect(saying("Welcome")).toBe("Welcome @Slack and @Helper"));
    await vi.waitFor(() => expect(world.slack.marked).toContain("D2@1700000002.000100"));
    expect(button("@Helper")).toBeUndefined();
  });

  // spec/app/slack/index.md, "Typing keeps the Slack composer flush at the bottom, and sending scrolls all the way to the newest message"
  it("keeps the Slack composer flush at the bottom when typing and scrolls all the way to the bottom on send even when scrolled up", async () => {
    const world = { ...scene(), phone: true };
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Acme", userId: "U1", userName: "owner" }];
    world.slack.conversations.set("T1", [conversation("C1", { name: "design", title: "design" })]);
    world.slack.messages.set("T1/C1", [
      message("1700000001.000100", "First message"),
      message("1700000002.000100", "Second message"),
    ]);

    await openSlackOnPhone(world, () => expect(shownText()).toContain("#design"));
    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("Second message"));

    const composer = document.querySelector<HTMLElement>("[data-alpha-composer]");
    expect(composer).not.toBeNull();
    expect(composer?.className).toContain("focus-within:pb-2");
    expect(composer?.className).toContain("in-data-[alpha-field-keyboard]:pb-2");
    expect(composer?.className).toContain("in-data-[alpha-covered]:pb-2");
    expect(composer?.className).toContain("in-data-[alpha-native-keyboard=true]:pb-2");
    expect(composer?.className).toContain("in-data-[alpha-surface=app]:pb-2");

    const mainCss = readFileSync(resolve(import.meta.dirname, "../src/main.css"), "utf8");
    expect(mainCss).not.toContain("[data-alpha-unified-composer]");
    expect(mainCss).not.toContain("[data-alpha-composer]:focus-within");
    expect(mainCss).toContain('html:has([data-alpha-slack-conversation] [data-alpha-composer]) [data-alpha-surface="app"]');
    expect(mainCss).toContain('html:has([data-alpha-slack-conversation] [data-alpha-composer]) [data-alpha-surface="app"]:not([data-alpha-view="Camera"], [data-alpha-view="Maps"]) [data-alpha-shell-page]');

    const scroller = document.querySelector<HTMLDivElement>("[data-alpha-chat-scroller]");
    expect(scroller).not.toBeNull();
    let virtualHeight = 1200;
    Object.defineProperty(scroller!, "clientHeight", { configurable: true, get: () => 400 });
    Object.defineProperty(scroller!, "scrollHeight", {
      configurable: true,
      get: () => virtualHeight + document.querySelectorAll("article").length * 120,
    });

    scroller!.scrollTop = 100;
    scroller!.dispatchEvent(new Event("scroll"));
    expect(scroller!.scrollTop).toBe(100);

    await fill("Message #design", "Newest sent message");
    await press("Send");
    await vi.waitFor(() => expect(shownText()).toContain("Newest sent message"));
    await vi.waitFor(() => expect(scroller!.scrollTop).toBe(scroller!.scrollHeight));

    virtualHeight = 1600;
    const field = document.querySelector<HTMLTextAreaElement>('textarea[aria-label="Message #design"]');
    await drawn(() => field?.focus());
    await vi.waitFor(() => expect(scroller!.scrollTop).toBe(scroller!.scrollHeight));
  });
});
