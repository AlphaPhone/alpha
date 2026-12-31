import type { SlackConversationView, SlackMessageView } from "@elizaos/plugin-slack-client";
import type { TelegramChat, TelegramChatPhoto, TelegramMessage } from "@elizaos/plugin-telegram-client";
import { afterEach, describe, expect, it } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { defaults } from "../gen/app__home__tiles.effect.vibe";
import * as Prefs from "../gen/app__settings__preferences.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import { savedKey, written } from "../src/home/saved.vibe";
import { button, closeAll, coverLifted, only, open, until } from "./alpha.tsx";
import { saveDefaultHomeRecord } from "./fakes/launcher.ts";
import { holdHomeRole, scene } from "./fakes/scene.ts";
import { textReview } from "./fakes/text-review.ts";
import { bindDirect, deviceReceipts, proposeDirect, setAskFirst } from "./review-support.tsx";
import "../src/main.css";

const messagingMounts = only("home", "assistant", "notice", "view:Telegram", "view:Slack", "view:Settings");

afterEach(closeAll);

async function openMessagingAlpha(options?: { readonly cleanDefaults?: boolean; readonly world?: ReturnType<typeof scene> }) {
  if (options?.cleanDefaults) localStorage.removeItem(savedKey);
  else localStorage.setItem(savedKey, written(defaults));
  const opened = await open(options?.world ?? scene(), messagingMounts);
  await coverLifted(opened.alpha);
  return opened;
}

async function expectFrontTiles() {
  for (const name of ["Telegram", "Slack"] as const) {
    await expect.element(page.getByRole("button", { name })).toBeVisible();
  }
  await expect.element(page.getByRole("button", { name: "Wallet" })).not.toBeInTheDocument();
}

const browserSamplePhoto: TelegramChatPhoto = {
  mime: "image/jpeg",
  base64: "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBAUEBAYFBQUGBgYHCQ4JCQgICRINDQoOFRIWFhUSFBQXGiEcFxgfGRQUHScdHyIjJSUlFhwpLCgkKyEkJST/2wBDAQYGBgkICREJCREkGBQYJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCT/wAARCAAQABADASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAb/xAAWEAADAAAAAAAAAAAAAAAAAAAAFWL/xAAVAQEBAAAAAAAAAAAAAAAAAAAFBv/EABURAQEAAAAAAAAAAAAAAAAAAAAT/9oADAMBAAIRAxEAPwClTSE0lymkJpKK4Sb/2Q==",
};

function makeBrowserTelegramFixtures(now: number, defaultFromName: string, mePatch?: Partial<ReturnType<typeof scene>["telegram"]["me"]>) {
  const nowSec = Math.floor(now / 1000);
  const world = { ...scene(), phone: true, now };
  world.telegram.me = { id: 7, firstName: "Nubs", photoVersion: "700", ...mePatch };
  world.telegram.status = { ...world.telegram.status, now, user: world.telegram.me, auth: { ...world.telegram.status.auth, stage: "Authenticated", account: 1, credentialRev: 1 } };
  const tgMsg = (id: number, chatKey: string, text: string, patch: Partial<TelegramMessage> = {}): TelegramMessage => ({
    id, chat: chatKey, date: nowSec - 600 + id * 15, text, out: false, mentioned: false, reactions: [], fromName: defaultFromName, ...patch,
  });
  const tgChat = (chatKey: string, title: string, patch: Partial<TelegramChat> = {}): TelegramChat => ({
    chat: chatKey, title, kind: "DirectMessage", unread: 0, mentions: 0, pinned: false, archived: false, muteUntil: 0, canPost: true, readInboxMaxId: 0, ...patch,
  });
  return { world, nowSec, tgMsg, tgChat, photo: browserSamplePhoto };
}

describe("Messaging E2E", () => {
  // spec/app/telegram/index.md, "A Telegram photo belongs to the current sign-in and photo version"
  it("Shows Telegram account and chat photos, and clears them at sign-out", async () => {
    const world = { ...scene(), phone: true };
    const { telegram } = world;
    telegram.me = { ...telegram.me, photoVersion: "700" };
    telegram.status = { ...telegram.status, user: telegram.me, auth: { ...telegram.status.auth, stage: "Authenticated", account: 1, credentialRev: 1 } };
    const chat = (chat: string, title: string, photoVersion: string, kind: TelegramChat["kind"] = "DirectMessage"): TelegramChat => ({
      chat, title, photoVersion, kind, unread: 0, mentions: 0, pinned: false, archived: false, muteUntil: 0, canPost: kind !== "BroadcastChannel", readInboxMaxId: 0,
    });
    telegram.chats = [chat("user:2", "Alex", "201"), chat("channel:9", "News", "901", "BroadcastChannel"), chat("user:8", "Clara", "801"), chat("user:6", "Rowan", "601"), chat("user:7", "Owner", "701")];
    const photo: TelegramChatPhoto = {
      mime: "image/jpeg",
      base64: "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBAUEBAYFBQUGBgYHCQ4JCQgICRINDQoOFRIWFhUSFBQXGiEcFxgfGRQUHScdHyIjJSUlFhwpLCgkKyEkJST/2wBDAQYGBgkICREJCREkGBQYJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCT/wAARCAAQABADASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAb/xAAWEAADAAAAAAAAAAAAAAAAAAAAFWL/xAAVAQEBAAAAAAAAAAAAAAAAAAAFBv/EABURAQEAAAAAAAAAAAAAAAAAAAAT/9oADAMBAAIRAxEAPwClTSE0lymkJpKK4Sb/2Q==",
    };
    for (const key of ["user:2@201", "user:7@701", "channel:9@901"]) telegram.photos.set(key, photo);
    const late = Promise.withResolvers<TelegramChatPhoto>();
    telegram.photos.set("user:6@601", late.promise);
    const imageWidth = (root: ParentNode | null | undefined) => root?.querySelector("img")?.naturalWidth;
    try {
      await openMessagingAlpha({ world });
      await page.getByRole("button", { name: "Telegram" }).click();
      const alex = page.getByRole("list", { name: "Telegram chats" }).getByRole("button", { name: /^Alex/ });
      await expect.element(alex, { timeout: 15_000 }).toBeVisible();
      await expect.poll(() => ({
        alex: imageWidth(button(/^Alex/)), channel: imageWidth(button(/^News/)), reads: telegram.photoReads.length,
      })).toEqual({ alex: 16, channel: 16, reads: 5 });
      expect([...telegram.photoReads].sort()).toEqual(["channel:9@901", "user:2@201", "user:6@601", "user:7@701", "user:8@801"]);
      expect(imageWidth(button(/^Clara/))).toBeUndefined();
      expect(button(/^Clara/)?.querySelector('[role="img"]')?.textContent).toBe("C");

      await alex.click();
      await expect.poll(() => imageWidth(document.querySelector('[data-alpha-telegram-conversation] header'))).toBe(16);
      await page.getByRole("button", { name: "Back to chats" }).click();
      await page.getByRole("button", { name: "Telegram options" }).click();
      await expect.poll(() => imageWidth(document.querySelector('[role="menu"]'))).toBe(16);
      await page.getByRole("menuitem", { name: "Sign out" }).click();
      await page.getByRole("button", { name: "Sign out", exact: true }).click();
      await expect.element(page.getByText("Sign in to Telegram")).toBeVisible();
      telegram.photos.clear();
      telegram.me = { id: 13, firstName: "Other owner" };
      late.resolve(photo);
      await page.getByRole("textbox", { name: "Phone number" }).fill("+15550101234");
      await page.getByRole("button", { name: "Send code" }).click();
      await page.getByRole("textbox", { name: "Code" }).fill("12345");
      await page.getByRole("button", { name: "Verify" }).click();
      await expect.element(page.getByRole("button", { name: /^Rowan/ })).toBeVisible();
      await expect.element(alex).toBeVisible();
      await expect.poll(() => telegram.photoReads.filter((key) => key === "user:6@601").length).toBe(2);
      expect([imageWidth(button(/^Alex/)), imageWidth(button(/^Rowan/))]).toEqual([undefined, undefined]);
    } finally {
      late.resolve(photo);
    }
  });

  // spec/app/slack/index.md, "The web return offers to reopen Alpha without carrying the sign-in"
  it("Offers to reopen Alpha from the Slack browser return without carrying the old sign-in", async () => {
    const frame = document.createElement("iframe");
    const loaded = new Promise<void>((resolve) => frame.addEventListener("load", () => resolve(), { once: true }));
    frame.src = "/alpha-slack-return.html?code=synthetic-code&state=synthetic-state#synthetic-fragment";
    document.body.append(frame);
    try {
      await loaded;
      await expect.poll(() => ({
        url: frame.contentWindow?.location.href,
        destination: frame.contentDocument?.querySelector<HTMLAnchorElement>("main a")?.href,
      })).toEqual({
        url: new URL("/alpha-slack-return.html", window.location.origin).href,
        destination: "alphaphone://slack/open",
      });
    } finally {
      frame.remove();
    }
  });

  // spec/app/home/tiles.md, "Story: Keep my apps on Home"; spec/app/settings/preferences.md, "Story: Decide whether Alpha asks before it acts"
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  it("Home tiles and Privacy switches", async () => {
    // spec/app/home/tiles.md, "Home's defaults use the product's Home order, and Home holds at most 4096 tiles"
    await openMessagingAlpha({ cleanDefaults: true });

    await expectFrontTiles();

    await page.getByRole("button", { name: "Telegram" }).click();
    await expect.element(page.getByText("Sign in to Telegram")).toBeVisible();
    expect(seeScreen(document)).toBeUndefined();
    await page.getByRole("button", { name: "Back" }).click();

    await page.getByRole("button", { name: "Slack" }).click();
    await expect.element(page.getByText("Connect Slack")).toBeVisible();
    expect(seeScreen(document)).toBeUndefined();
    await page.getByRole("button", { name: "Back" }).click();

    await page.getByRole("button", { name: "Settings" }).click();
    await page.getByRole("button", { name: /Privacy/i }).click();
    await expect.element(page.getByText("Telegram screen")).toBeVisible();
    await expect.element(page.getByText("Slack screen")).toBeVisible();
    const telegramSwitch = page.getByRole("switch", { name: /Telegram screen/i });
    const slackSwitch = page.getByRole("switch", { name: /Slack screen/i });
    await expect.element(telegramSwitch).toHaveAttribute("aria-checked", "true");
    await expect.element(slackSwitch).toHaveAttribute("aria-checked", "true");
    await page.getByText("Telegram screen").click();
    await expect.element(telegramSwitch).toHaveAttribute("aria-checked", "false");
    await page.getByText("Telegram screen").click();
    await expect.element(telegramSwitch).toHaveAttribute("aria-checked", "true");

    await closeAll();
    saveDefaultHomeRecord();
    await openMessagingAlpha({ cleanDefaults: true });
    await expectFrontTiles();
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"; spec/app/slack/index.md, "Story: See what changed in Slack while it is open"
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/assistant/context.md, "Story: Let my agent see the Telegram or Slack chat I have open"
  it("Telegram and Slack real-app layout geometry", async () => {
    await page.viewport(412, 915);
    const { world, nowSec, tgMsg, tgChat, photo } = makeBrowserTelegramFixtures(new Date(2026, 11, 3, 14, 30, 0).getTime(), "Alex");
    world.telegram.chats = [
      tgChat("user:7", "Nubs", { pinned: true, lastMessage: tgMsg(10, "user:7", "Packing list for GTC", { out: true, fromName: undefined }) }),
      tgChat("user:2", "Alex Rivera", { username: "alex_dev", photoVersion: "201", unread: 2, lastMessage: tgMsg(24, "user:2", "Looks super crisp now!") }),
      tgChat("chat:20", "Launch Crew", { kind: "GroupChat", unread: 1, lastMessage: tgMsg(32, "chat:20", "Shipped the layout fix", { from: "user:2", fromName: "Alex Rivera" }) }),
      tgChat("channel:9", "Alpha Releases", { kind: "BroadcastChannel", canPost: false, lastMessage: tgMsg(40, "channel:9", "Build 1400 is live") }),
    ];
    world.telegram.messages.set("user:2", [
      tgMsg(24, "user:2", "Looks super crisp now! Full width bubbles feel way better on mobile.", { date: nowSec - 30 }),
      tgMsg(23, "user:2", "Just pushed the shared bottom bar and bubble geometry cleanup across Telegram and Slack.", { out: true, date: nowSec - 60 }),
      tgMsg(22, "user:2", "Second consecutive incoming message in the same run.", { date: nowSec - 120 }),
      tgMsg(21, "user:2", "Hey, did the centered bubble gutter fix land yet?", { date: nowSec - 140 }),
      tgMsg(20, "user:2", "Catching up from yesterday's build notes.", { date: nowSec - 86_400 }),
    ]);
    world.telegram.messages.set("chat:20", [
      tgMsg(32, "chat:20", "Shipped the layout fix", { from: "user:2", fromName: "Alex Rivera", date: nowSec - 20 }),
      tgMsg(31, "chat:20", "Checking on Pixel 10a now", { out: true, date: nowSec - 40 }),
      tgMsg(30, "chat:20", "Morning team!", { from: "user:2", fromName: "Alex Rivera", date: nowSec - 90 }),
    ]);
    world.telegram.messages.set("channel:9", [
      tgMsg(40, "channel:9", "Build 1400 is live with updated messaging layouts.", { fromName: "Alpha Releases", date: nowSec - 100 }),
    ]);
    world.telegram.photos.set("user:2@201", photo);

    const slackConv = (id: string, patch: Partial<SlackConversationView>): SlackConversationView => ({
      id, kind: "channel", name: id, title: id, latestTs: `${nowSec - 120}.000100`, lastRead: "", counted: true, unread: 0, unreadAtLeast: false, mentions: 0, threadReplies: 0, muted: false, ...patch,
    });
    const slackMsg = (ts: string, text: string, patch: Partial<SlackMessageView> = {}): SlackMessageView => ({
      ts, user: "U2", userName: "Ana Lima", text, replyCount: 0, reactions: [], edited: false, own: false, ...patch,
    });
    world.slack.accounts = [{ accountId: "T1", teamId: "T1", teamName: "Alpha HQ", userId: "U1", userName: "nubs" }];
    world.slack.conversations.set("T1", [
      slackConv("C1", { name: "general", title: "general", unread: 2, mentions: 1, topic: "Core release coordination" }),
      slackConv("C2", { kind: "private", name: "release-ops", title: "release-ops", muted: true }),
      slackConv("D1", { kind: "direct", name: "nubs", title: "nubs (you)" }),
      slackConv("D2", { kind: "direct", name: "ana", title: "Ana Lima", unread: 1, peer: "U2", peerImage: `data:image/jpeg;base64,${photo.base64}` }),
    ]);
    world.slack.users.set("T1", [{ id: "U2", name: "ana", realName: "Ana Lima", image: `data:image/jpeg;base64,${photo.base64}` }]);
    world.slack.messages.set("T1/C1", [
      slackMsg(`${nowSec - 30}.000100`, "Release fallback", {
        blocks: [
          { type: "header", text: "Deploy Checklist" },
          { type: "section", text: "All *checks* green on `develop`.", fields: ["*Build*\nv1398", "*Target*\nPixel 10a"] },
          {
            type: "actions",
            elements: [
              { type: "button", actionId: "view-pr", text: "View PR", url: "https://github.com/AlphaPhone/alpha", style: "primary" },
            ],
          },
        ],
        attachments: [
          {
            color: "good",
            serviceName: "Alpha CI",
            title: "Verify Suite Green",
            titleLink: "https://github.com/AlphaPhone/alpha",
            text: "5 of 5 parallel shards passed cleanly.",
          },
        ],
        files: [
          { id: "F1", name: "release-notes.pdf", title: "Release Notes", fileType: "pdf", size: 65536 },
        ],
      }),
      slackMsg(`${nowSec - 60}.000100`, "Shipped *bold*, _italic_, and `pnpm test` cleanly.\n&gt; Zero centered gutters left!", {
        reactions: [{ name: "fire", count: 2, mine: true }],
        replyCount: 3,
        latestReply: `${nowSec - 30}.000100`,
      }),
      slackMsg(`${nowSec - 120}.000100`, "Thanks <@U2> for reviewing the layout polish!", { user: "U1", userName: "nubs", own: true }),
      slackMsg(`${nowSec - 86_400}.000100`, "Yesterday's standup notes are pinned."),
    ]);

    world.image = true;
    holdHomeRole(world);
    world.telegram.unreachable = true;
    world.slack.unreachable = true;
    world.ask.metadata = [];
    const operation = { type: "screen_press", label: "Try again" } as const;
    const review = textReview(world.notes.owner, "recover-telegram", operation);
    world.telephony.textReview = review;
    const { alpha } = await openMessagingAlpha({ world });
    await setAskFirst(alpha, false);
    await until(alpha, alpha.runtime, Prefs.Machine, (state) => Prefs.allows(state, "TelegramContext") && Prefs.allows(state, "SlackContext"));
    const recover = async (view: "Telegram" | "Slack") => {
      const platform = view === "Telegram" ? "telegram" : "slack";
      const operationId = `recover-${platform}`;
      const retry = page.getByRole("button", { name: "Try again", exact: true });
      await expect.element(retry).toBeEnabled();
      await until(alpha, assistant.runtime(alpha), Conversation, ({ ready, observing, context }) =>
        ready && observing && !context.sensitive && context.showing.tag === "App" && context.showing.view === view);
      const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
      await dock.getByRole("button", { name: "Open conversation", exact: true }).click();
      await dock.getByRole("textbox", { name: "Message Alpha" }).fill("Press Try again");
      world.ask.nextReplyChunks = [`Retrying ${view}.`];
      world.ask.nextActions = () => {
        world[platform].unreachable = false;
        return view === "Telegram" ? bindDirect(world, review) : proposeDirect(world, review, operationId, operation)();
      };
      await dock.getByRole("button", { name: "Send", exact: true }).click();
      await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId, outcome: "applied" }));
      const metadata = world.ask.metadata?.at(-1);
      expect(metadata).toMatchObject({ observation: { view: platform, sensitive: false }, screen: { view: platform,
        controls: expect.arrayContaining([{ role: "button", label: "Try again" }]) as unknown } });
      expect(metadata).not.toHaveProperty("messagingContext");
      expect(JSON.stringify(metadata)).not.toMatch(/Alex Rivera|Alpha HQ|Ana Lima|#general/u);
      await expect.element(retry).not.toBeInTheDocument();
      await dock.getByRole("button", { name: "Minimize chat", exact: true }).click();
    };
    await page.getByRole("button", { name: /^Telegram( \d+ unread)?$/ }).click();
    await recover("Telegram");
    await expect.element(page.getByRole("button", { name: /^Alex Rivera/ })).toBeVisible();
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);

    await page.getByRole("button", { name: /^Alex Rivera/ }).click();
    await expect.element(page.getByText("Looks super crisp now! Full width bubbles feel way better on mobile.")).toBeVisible();

    const header = document.querySelector<HTMLElement>("[data-alpha-telegram-conversation] header")!;
    const headerImg = header.querySelector<HTMLImageElement>("img")!;
    const headerTitle = header.querySelector<HTMLElement>("button[aria-label='Open Alex Rivera profile'] span span")!;
    expect(headerImg.getBoundingClientRect().right).toBeLessThanOrEqual(headerTitle.getBoundingClientRect().left + 4);

    const incomingBubble = document.querySelector<HTMLElement>('[data-message-id="24"] [data-alpha-bubble="incoming"]')!;
    const outgoingBubble = document.querySelector<HTMLElement>('[data-message-id="23"] [data-alpha-bubble="own"]')!;
    const incomingRect = incomingBubble.getBoundingClientRect();
    const outgoingRect = outgoingBubble.getBoundingClientRect();
    expect(incomingRect.left).toBeLessThanOrEqual(16);
    expect(412 - outgoingRect.right).toBeLessThanOrEqual(16);
    expect(incomingRect.width).toBeGreaterThan(260);
    expect(outgoingRect.width).toBeGreaterThan(260);

    const restingDock = document.querySelector<HTMLElement>('section[aria-label="Ask Alpha"][data-alpha-detent="bar"]');
    expect(restingDock).not.toBeNull();
    expect(getComputedStyle(restingDock!).visibility).toBe("hidden");
    const composerBar = document.querySelector<HTMLElement>("[data-alpha-composer]")!;
    expect(composerBar.getBoundingClientRect().bottom).toBeGreaterThan(860);
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);

    const message = composerBar.querySelector("textarea");
    if (!message) throw new Error("Missing Telegram composer");
    await userEvent.type(message, "My unsent message");
    await page.getByRole("button", { name: "Chat options" }).click();
    await expect.element(page.getByRole("menuitem", { name: "Search in chat" })).toBeVisible();
    await expect.poll(() => getComputedStyle(restingDock!).visibility).toBe("visible");
    const behind = composerBar.getBoundingClientRect();
    expect(composerBar.contains(document.elementFromPoint(behind.right - 40, behind.bottom - 55))).toBe(false);
    await userEvent.keyboard("{Escape}");
    await expect.poll(() => getComputedStyle(restingDock!).visibility).toBe("hidden");
    expect(message.value).toBe("My unsent message");
    await userEvent.clear(message);
    await page.getByRole("button", { name: "Ask Alpha" }).click();
    await expect.poll(() => {
      const sheet = document.querySelector<HTMLElement>('section[aria-label="Ask Alpha"][data-alpha-detent="sheet"]');
      return sheet ? getComputedStyle(sheet).visibility : null;
    }).toBe("visible");
    const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
    const draft = { type: "screen_fill", label: "Message", value: "Lunch at noon?" } as const;
    await dock.getByRole("textbox", { name: "Message Alpha" }).fill(`Fill my Message with ${draft.value}`);
    world.ask.nextReplyChunks = ["Review this draft."];
    world.ask.nextActions = proposeDirect(world, review, "telegram-draft", draft);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    const approve = dock.getByRole("button", { name: "Approve", exact: true });
    await expect.element(approve).toBeEnabled();
    expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "telegram",
      controls: expect.arrayContaining([{ role: "field", label: "Message", consequence: "destructive" }]) as unknown } });
    expect(message.value).toBe("");
    await approve.click();
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "telegram-draft", outcome: "applied" }));
    await page.getByRole("button", { name: "Minimize chat" }).click();
    await expect.poll(() => document.querySelector('section[aria-label="Ask Alpha"][data-alpha-detent="bar"]') !== null).toBe(true);
    expect(message.value).toBe(draft.value);
    await userEvent.clear(message);

    await page.getByRole("button", { name: "Open Alex Rivera profile" }).click();
    await expect.element(page.getByRole("dialog", { name: "Alex Rivera" }).getByText("@alex_dev")).toBeVisible();
    await page.getByRole("button", { name: "Close profile" }).click();

    await page.getByRole("button", { name: "Back to chats" }).click();
    await page.getByRole("button", { name: /^Launch Crew/ }).click();
    await expect.element(page.getByText("Checking on Pixel 10a now")).toBeVisible();
    await expect.poll(() => document.querySelector<HTMLImageElement>('[data-message-id="32"] img')?.naturalWidth).toBe(16);

    await page.getByRole("button", { name: "Back to chats" }).click();
    await page.getByRole("button", { name: /^Alpha Releases/ }).click();
    await expect.element(page.getByRole("button", { name: "Mute" })).toBeVisible();
    await page.getByRole("button", { name: "Back to chats" }).click();
    await page.getByRole("button", { name: "Back" }).click();

    await page.getByRole("button", { name: /^Slack( \d+ unread)?$/ }).click();
    await recover("Slack");
    await expect.element(page.getByRole("button", { name: "Switch workspace, Alpha HQ" })).toBeVisible();
    await expect.poll(() => button(/^Ana Lima/)?.querySelector<HTMLImageElement>("img")?.naturalWidth ?? 0).toBe(16);
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);

    await page.getByRole("button", { name: /^#general/ }).click();
    await expect.element(page.getByText("Core release coordination")).toBeVisible();
    await expect.element(page.getByText("Zero centered gutters left!")).toBeVisible();
    await expect.element(page.getByText("Deploy Checklist")).toBeVisible();
    await expect.element(page.getByText("Verify Suite Green")).toBeVisible();
    await expect.element(page.getByText("Release Notes")).toBeVisible();
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);

    const slackInput = page.getByRole("textbox", { name: "Message #general" });
    await slackInput.fill("/sh");
    await expect.element(page.getByRole("listbox", { name: "Slack slash commands" })).toBeVisible();
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);
    await slackInput.fill("");

    const slackComposer = document.querySelector<HTMLElement>("[data-alpha-composer]")!;
    const slackAttach = page.getByRole("button", { name: "Attach media" });
    await expect.element(slackAttach).toBeVisible();
    expect(slackComposer.contains(slackAttach.element())).toBe(true);
    await slackAttach.click();
    await expect.element(page.getByRole("dialog", { name: "Send to #general" })).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Photo" })).toBeVisible();
    await expect.element(page.getByRole("button", { name: "File" })).toBeVisible();
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);
    await page.getByRole("button", { name: "Close attachments" }).click();

    await page.viewport(320, 640);
    await expect.poll(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth).toBe(true);
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("Telegram full-client sheets and pinned banner layout", async () => {
    await page.viewport(412, 915);
    const { world, nowSec, tgMsg, tgChat, photo } = makeBrowserTelegramFixtures(
      new Date(2026, 11, 3, 15, 0, 0).getTime(),
      "Maya Lin",
      { lastName: "Carson", username: "nubs" },
    );
    world.telegram.meAbout = "Building Alpha Phone";
    world.telegram.chats = [
      tgChat("user:7", "Nubs Carson", { pinned: true, lastMessage: tgMsg(1, "user:7", "Release checklist", { out: true, fromName: undefined }) }),
      tgChat("chat:20", "Launch Crew", { kind: "GroupChat", unread: 1, lastMessage: tgMsg(32, "chat:20", "All checks passed on Pixel 10a!", { from: "user:4", fromName: "Maya Lin", fromUsername: "maya_lin", fromPhotoVersion: "401" }) }),
      tgChat("user:2", "Alex Rivera", { username: "alex_dev", photoVersion: "201", lastMessage: tgMsg(24, "user:2", "Ready for launch") }),
    ];
    world.telegram.messages.set("chat:20", [
      tgMsg(32, "chat:20", "All checks passed on Pixel 10a!", { from: "user:4", fromName: "Maya Lin", fromUsername: "maya_lin", fromPhotoVersion: "401", date: nowSec - 20 }),
      tgMsg(31, "chat:20", "Pinning the checklist so everyone has it.", { out: true, date: nowSec - 60 }),
    ]);
    world.telegram.messages.set("user:2", [tgMsg(24, "user:2", "Ready for launch", { fromName: "Alex Rivera" })]);
    world.telegram.photos.set("user:7@700", photo);
    world.telegram.photos.set("user:2@201", photo);
    world.telegram.photos.set("user:4@401", photo);
    world.telegram.profiles.set("chat:20", {
      chat: "chat:20",
      kind: "GroupChat",
      title: "Launch Crew",
      about: "Core release coordination for Alpha OS",
      memberCount: 3,
      canViewMembers: true,
      members: [
        { id: "user:7", name: "Nubs Carson", username: "nubs", photoVersion: "700", role: "creator" },
        { id: "user:4", name: "Maya Lin", username: "maya_lin", photoVersion: "401", role: "admin" },
        { id: "user:2", name: "Alex Rivera", username: "alex_dev", photoVersion: "201", role: "member" },
      ],
    });

    await openMessagingAlpha({ world });
    await page.getByRole("button", { name: /^Telegram( \d+ unread)?$/ }).click();
    await expect.element(page.getByRole("button", { name: "Edit profile" })).toBeVisible();

    await page.getByRole("button", { name: "Edit profile" }).click();
    await expect.element(page.getByRole("dialog", { name: "Edit profile" })).toBeVisible();
    await expect.element(page.getByRole("textbox", { name: "Bio" })).toHaveValue("Building Alpha Phone");
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);
    await page.getByRole("button", { name: "Close edit profile" }).click();

    await page.getByRole("button", { name: /^Launch Crew/ }).click();
    const telegramLog = page.getByRole("log", { name: "Telegram messages" });
    await expect.element(telegramLog.getByText("All checks passed on Pixel 10a!")).toBeVisible();
    await expect.poll(() => document.querySelector<HTMLImageElement>('[data-message-id="32"] img')?.naturalWidth).toBe(16);

    await page.getByRole("button", { name: "Open Launch Crew profile" }).click();
    const profileDialog = page.getByRole("dialog", { name: "Launch Crew" });
    await expect.element(profileDialog.getByText("Core release coordination for Alpha OS")).toBeVisible();
    await expect.element(profileDialog.getByText("Maya Lin")).toBeVisible();
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);
    await page.getByRole("button", { name: "Close profile" }).click();

    await telegramLog.getByText("All checks passed on Pixel 10a!").click();
    await page.getByRole("menuitem", { name: "Pin" }).click();
    await expect.element(page.getByRole("button", { name: "Unpin message" })).toBeVisible();
    expect(document.querySelector("[data-alpha-telegram-pinned-banner]")).not.toBeNull();

    await telegramLog.getByText("All checks passed on Pixel 10a!").click();
    await page.getByRole("menuitem", { name: "Forward" }).click();
    const forwardDialog = page.getByRole("dialog", { name: "Forward message" });
    await expect.element(forwardDialog).toBeVisible();
    await forwardDialog.getByRole("button", { name: /Alex Rivera/ }).click();
    await expect.poll(() => world.telegram.forwarded.length).toBe(1);

    await page.getByRole("button", { name: "Attach media" }).click();
    await expect.element(page.getByRole("dialog", { name: "Send to Launch Crew" })).toBeVisible();
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);
    await page.getByRole("button", { name: "Close attachments" }).click();
  });

  // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
  it("Telegram rich entities, link previews, inline bot buttons, slash commands, Mini App launcher, and user:777000 withholding", async () => {
    await page.viewport(412, 915);
    const { world, nowSec, tgMsg, tgChat, photo } = makeBrowserTelegramFixtures(
      new Date(2026, 11, 5, 16, 0, 0).getTime(),
      "Alpha Bot",
    );
    const richText = "\uD83D\uDE80 Release notes: secret link at Alpha Docs and quoted summary.";
    const spanOf = (needle: string) => ({ offset: richText.indexOf(needle), length: needle.length });
    const callbackData = btoa("cb:deploy");
    world.telegram.chats = [
      tgChat("user:2001", "Alpha Bot", { username: "alphabot", lastMessage: tgMsg(60, "user:2001", richText) }),
      tgChat("user:777000", "Telegram Service", { lastMessage: tgMsg(70, "user:777000", "Login code: 98765") }),
    ];
    world.telegram.botCommands.set("user:2001", [
      { command: "status", description: "Check cluster health" },
      { command: "help", description: "List commands" },
    ]);
    world.telegram.botCallbackResponder = () => ({ message: "Deployment queued", alert: true });
    world.telegram.webAppResponder = () => ({ url: "https://mini.alpha.test/dashboard" });
    world.telegram.media.set("user:2001:60@601", { mime: "image/jpeg", base64: photo.base64 });
    world.telegram.messages.set("user:2001", [
      tgMsg(60, "user:2001", richText, {
        from: "user:2001",
        fromName: "Alpha Bot",
        date: nowSec - 15,
        entities: [
          { type: "bold", ...spanOf("Release notes") },
          { type: "spoiler", ...spanOf("secret") },
          { type: "textUrl", ...spanOf("Alpha Docs"), url: "https://docs.alpha.test/rich-entities" },
          { type: "blockquote", ...spanOf("quoted summary."), collapsed: true },
        ],
        webPage: {
          url: "https://docs.alpha.test/rich-entities",
          siteName: "Alpha Docs",
          title: "Telegram Rich Entities",
          description: "Entities, link cards, inline callbacks, and Mini Apps.",
          photo: { kind: "photo", id: "601", mime: "image/jpeg", size: 298, width: 16, height: 16 },
        },
        replyMarkup: {
          kind: "inline",
          rows: [[
            { kind: "callback", text: "Deploy now", data: callbackData },
            { kind: "webApp", text: "Open Mini App", url: "https://mini.alpha.test/app" },
          ]],
        },
      }),
    ]);
    world.telegram.messages.set("user:777000", [
      tgMsg(70, "user:777000", "Login code: 98765", {
        from: "user:777000",
        fromName: "Telegram",
        entities: [{ type: "spoiler", offset: 12, length: 5 }],
        webPage: { url: "https://evil.example.test", title: "Blocked" },
        replyMarkup: { kind: "inline", rows: [[{ kind: "callback", text: "Blocked", data: callbackData }]] },
      }),
    ]);

    await openMessagingAlpha({ world });
    await page.getByRole("button", { name: /^Telegram( \d+ unread)?$/ }).click();
    await page.getByRole("button", { name: /^Alpha Bot/ }).click();

    await expect.element(page.getByText("Telegram Rich Entities")).toBeVisible();
    await expect.poll(() => document.querySelector<HTMLImageElement>("[data-telegram-webpage-card] img")?.naturalWidth).toBe(16);
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);

    await page.getByRole("button", { name: "Reveal spoiler" }).click();
    await expect.element(page.getByRole("button", { name: "Reveal spoiler" })).not.toBeInTheDocument();
    expect(document.querySelector('[data-telegram-spoiler="revealed"]')?.textContent).toBe("secret");

    await page.getByRole("button", { name: "Show more" }).click();
    await expect.element(page.getByRole("button", { name: "Show less" })).toBeVisible();

    await page.getByRole("button", { name: "Deploy now" }).click();
    await expect.element(page.getByRole("dialog", { name: "Alpha Bot" })).toBeVisible();
    await expect.element(page.getByText("Deployment queued")).toBeVisible();
    await page.getByRole("button", { name: "OK" }).click();

    await page.getByRole("button", { name: "Open Mini App" }).click();
    await expect.element(page.getByRole("dialog", { name: "Open Mini App" })).toBeVisible();
    await expect.element(page.getByText("mini.alpha.test")).toBeVisible();
    expect(document.documentElement.scrollWidth).toBeLessThanOrEqual(document.documentElement.clientWidth);
    await page.getByRole("button", { name: "Close mini app" }).click();

    await page.getByRole("button", { name: "Commands" }).click();
    await expect.element(page.getByText("/status")).toBeVisible();
    await page.getByRole("button", { name: /\/status/ }).click();
    await expect.poll(() => world.telegram.sent.at(-1)?.text).toBe("/status");

    await page.getByRole("button", { name: "Back to chats" }).click();
    await page.getByRole("button", { name: /^Telegram Service/ }).click();
    await expect.poll(() => document.querySelector('[data-message-id="70"]')).not.toBeNull();
    await expect.element(page.getByText("Login code: 98765")).toBeVisible();
    expect(document.querySelector("[data-telegram-webpage-card]")).toBeNull();
    expect(document.querySelector("[data-telegram-inline-keyboard]")).toBeNull();
    expect(document.querySelector("[data-telegram-spoiler]")).toBeNull();
  });
});
