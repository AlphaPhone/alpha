// @vitest-environment happy-dom
import type { SlackConversationView, SlackMessageView } from "@elizaos/plugin-slack-client";
import { Effect } from "effect";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import home from "../src/home/index.tsx";
import { waiting } from "../src/home/waiting.vibe";
import { MessagingBridge } from "../src/messaging/bridge.vibe";
import { button, choose, closeAll, drawn, fill, goHome, hardware, heard, input, later, only, open, press, pressOnTop, shownText, underAct, until } from "./alpha.tsx";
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
const saying = (words: string) => [...document.querySelectorAll("article p")].map(heard).find((line) => line.includes(words));

describe('Slack (spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"; spec/app/slack/index.md, "Story: Sign in to Slack again now that my agent holds it"; spec/app/slack/index.md, "Story: Open Slack from its notice"; spec/app/platform/index.md, "Story: Hear what my agent tells me on my phone")', () => {
  it("erases the phone's own sign-in, connects through the phone's browser, reads, writes, approves the agent's draft, opens what a notice is about and signs out", async () => {
    vi.stubEnv("VITE_ALPHA_SURFACE", "monolith");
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
          { name: "constructor", count: 1, mine: false },
          { name: "__proto__", count: 1, mine: false },
        ],
      }),
      message("1700000001.000100", "Morning <@U3> and <@U8>"),
    ]);
    world.slack.users.set("T1", [{ id: "U3", name: "ben", realName: "Ben Ito" }, { id: "U2", name: "ana", realName: "Ana Lima" }]);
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
    expect(shownText()).toContain("Specs & ping @here");
    expect(document.querySelector<HTMLAnchorElement>('article a[href="https://alpha.phone/specs"]')?.textContent).toBe("Specs");
    expect(world.slack.marked).toEqual(["C1@1700000002.000100"]);
    // spec/app/slack/index.md, "A mention reads as the person the workspace's directory names, as the label Slack gave it until then, and never as their member id; only a person the directory found opens a profile"
    await vi.waitFor(() => expect([saying("Thanks"), saying("Morning")]).toEqual(["Thanks @Ana Lima, see Specs", "Morning @Ben Ito and @unknown member"]));
    expect({ asked: [...world.slack.userLookups].sort(), opensUnknown: button("@unknown member") }).toEqual({ asked: ["u2", "u3", "u8"], opensUnknown: undefined });
    await press("@Ben Ito");
    await vi.waitFor(() => expect(shownText()).toContain("@ben"));
    await pressOnTop("Message");
    await vi.waitFor(() => expect(shownText()).toContain("No messages yet"));
    await press("Back to conversations");
    await press(/^#design/);
    // spec/app/slack/index.md, "The phone asks the agent's directory about each member a shown message mentions once per workspace, and keeps its answer"
    await vi.waitFor(() => expect(saying("Morning")).toBe("Morning @Ben Ito and @unknown member"));
    expect(world.slack.userLookups).toHaveLength(3);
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
    expect(channelEditor?.value).toBe("Thanks @Ana Lima, see <https://alpha.phone/specs|Specs>");
    await fill("Message #design", "Thanks again @Ana Lima, see <https://alpha.phone/specs|Specs>");
    await press("Save edit");
    await vi.waitFor(() => expect(world.slack.messages.get("T1/C1")?.find((one) => one.ts === "1700000001.600000")).toMatchObject({ text: "Thanks again <@U2>, see <https://alpha.phone/specs|Specs>", edited: true }));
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
    vi.stubEnv("VITE_ALPHA_SURFACE", "monolith");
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
    vi.stubEnv("VITE_ALPHA_SURFACE", "monolith");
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
    vi.stubEnv("VITE_ALPHA_SURFACE", "monolith");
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
    await choose("Slack options", "New message");
    await fill("Find a person", "b");
    await fill("Find a person", "ben");
    await vi.waitFor(() => expect(button(/Ben Ito/)).toBeDefined());
    await drawn(() => slowUsers.resolve());
    await drawn(() => Promise.resolve());
    expect(button(/Bella Chen/)).toBeUndefined();
    await pressOnTop("Close new message");
    await choose("Slack options", "New message");
    await vi.waitFor(() => expect(input("Find a person")?.value).toBe(""));
    expect(shownText()).toContain("Search your workspace");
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
  it("groups All into Channels and Direct messages, opens Workspaces and New message directly from the header, renders safe mrkdwn with cached avatars, and uses a unified bottom bar", async () => {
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
    expect(document.querySelector('[data-alpha-unified-composer]')).not.toBeNull();
  });

  // spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"
  it("opens the unified attach sheet from the Slack composer, rejects files over 4 MB, and uploads photos and thread files", async () => {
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
    vi.stubEnv("VITE_ALPHA_SURFACE", "monolith");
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
    await vi.waitFor(() => expect(shownText()).toContain("Starter message for deep link"));
    expect(shownText()).toContain("Deep-linked thread reply stays intact");
    expect(document.querySelector("[data-alpha-slack-thread-starter]")).not.toBeNull();
  });

  // spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/slack/index.md, "Story: Know who a message mentions"
  it("renders rich mrkdwn, clickable channel chips, safe links, files, unfurl embeds, Block Kit buttons, sender profiles, and slash commands", async () => {
    const sampleImg = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkmP+/HgAEtAI1xQ0x2QAAAABJRU5ErkJggg==";
    const world = { ...scene(), phone: true };
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Alpha HQ", userId: "U1", userName: "nubs" }];
    world.slack.conversations.set("T1", [
      conversation("C1", {
        name: "design",
        title: "design",
        topic: "Mobile polish sprint",
        purpose: "Design reviews",
        memberCount: 14,
      } as Partial<SlackConversationView>),
      conversation("C2", { name: "release-ops", title: "release-ops" }),
      conversation("D1", { kind: "direct", name: "ana", title: "Ana Lima", peer: "U2", peerImage: sampleImg } as Partial<SlackConversationView>),
    ]);
    world.slack.users.set("T1", [
      { id: "U2", name: "ana", realName: "Ana Lima", image: sampleImg, title: "Staff Design Engineer", statusText: "Reviewing specs", statusEmoji: ":sparkles:" } as never,
      { id: "U4", name: "releasebot", realName: "Release Bot", image: sampleImg, isBot: true } as never,
    ]);
    world.slack.messages.set("T1/C1", [
      message(
        "1700000005.000100",
        "Check <#C2|release-ops>, <!here>, <https://alpha.phone/docs|Docs>, <javascript:alert(1)|BadJs>, <data:text/html,x|BadData>\n&gt; Quote one\n&gt; Quote two\n```ts\nconst ready = true;\n```",
        {
          user: "U2",
          userName: "Ana Lima",
          userImage: sampleImg,
          files: [
            { id: "F1", name: "hero.png", title: "Hero Mockup", mimeType: "image/png", fileType: "png", size: 2048, thumbUrl: sampleImg, width: 100, height: 100 },
            { id: "F2", name: "checklist.pdf", title: "Checklist PDF", mimeType: "application/pdf", fileType: "pdf", size: 8192, permalink: "https://alpha.phone/checklist.pdf" },
          ],
          attachments: [
            {
              color: "good",
              authorName: "AlphaPhone",
              title: "Release v1383",
              titleLink: "https://alpha.phone/releases/1383",
              text: "Checks green across mobile layouts.",
              imageUrl: "data:image/svg+xml;base64,PHN2Zy8+",
              fields: [{ title: "Status", value: "Passing", short: true }],
              footer: "Alpha CI",
            },
          ],
          blocks: [
            { type: "header", text: "Deploy Gate" },
            {
              type: "section",
              text: "Approved by <@U4>",
              accessory: { type: "button", actionId: "view_ci", text: "Open CI", url: "https://alpha.phone/ci" },
            },
            { type: "divider" },
            {
              type: "actions",
              elements: [
                {
                  type: "button",
                  actionId: "approve_btn",
                  text: "Approve",
                  style: "primary",
                  confirm: { title: "Confirm deploy?", text: "Proceed with v1383?", confirm: "Yes", deny: "No" },
                },
              ],
            },
          ],
        } as Partial<SlackMessageView>,
      ),
    ]);
    world.slack.messages.set("T1/C2", [message("1700000006.000100", "Inside release-ops channel")]);

    await openSlackOnPhone(world, () => expect(shownText()).toContain("#design"));
    expect(document.querySelector('button[aria-label^="Ana Lima"] img')?.getAttribute("src") ?? button(/^Ana Lima/)?.querySelector("img")?.getAttribute("src")).toBe(sampleImg);

    await press(/^#design/);
    await vi.waitFor(() => expect(shownText()).toContain("Deploy Gate"));
    expect(shownText()).toContain("Mobile polish sprint");
    expect(document.querySelectorAll("[data-slack-quote]")).toHaveLength(1);
    expect(document.querySelector("[data-slack-broadcast]")?.textContent).toBe("@here");
    expect(document.querySelector("[data-slack-codeblock] code")?.textContent).toBe("const ready = true;");
    expect(document.querySelector<HTMLAnchorElement>('article a[href="https://alpha.phone/docs"]')?.textContent).toBe("Docs");
    expect(document.querySelector('article a[href^="javascript:"]')).toBeNull();
    expect(document.querySelector('article a[href^="data:"]')).toBeNull();
    expect(document.querySelector('article img[src^="data:image/svg+xml"]')).toBeNull();
    expect(shownText()).toContain("BadJs");
    expect(shownText()).toContain("Hero Mockup");
    expect(shownText()).toContain("Checklist PDF");
    expect(shownText()).toContain("Release v1383");
    await vi.waitFor(() => expect(shownText()).toContain("@Release Bot"));

    await press("Approve");
    await vi.waitFor(() => expect(shownText()).toContain("Confirm deploy?"));
    await pressOnTop("Yes");
    await vi.waitFor(() => expect(shownText()).toContain("Open in Slack"));

    await press("Open Ana Lima profile");
    await vi.waitFor(() => expect(shownText()).toContain("Staff Design Engineer"));
    expect(shownText()).toContain("Reviewing specs");
    await pressOnTop("Close profile");

    await fill("Message #design", "/to");
    await vi.waitFor(() => expect(document.querySelector("[data-alpha-slack-commands]")).not.toBeNull());
    await fill("Message #design", "/topic Shipped rich Slack UI");
    await drawn(() => document.querySelector<HTMLButtonElement>('[data-alpha-slack-conversation] button[aria-label="Send"]')?.click());
    await vi.waitFor(() => expect(world.slack.executedCommands).toHaveLength(1));
    expect(world.slack.executedCommands[0]).toMatchObject({ accountId: "T1", channel: "C1", command: "topic", text: "Shipped rich Slack UI" });
    await vi.waitFor(() => expect(shownText()).toContain("Shipped rich Slack UI"));

    await drawn(() => document.querySelector<HTMLButtonElement>('[data-slack-channel-chip="C2"]')?.click());
    await vi.waitFor(() => expect(shownText()).toContain("Inside release-ops channel"));
  });
});
