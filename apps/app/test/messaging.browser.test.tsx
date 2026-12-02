import type { TelegramChat, TelegramChatPhoto } from "@elizaos/plugin-telegram-client";
import { afterEach, describe, expect, it } from "vitest";
import { page } from "vitest/browser";
import { defaults } from "../gen/app__home__tiles.effect.vibe";
import { savedKey, written } from "../src/home/saved.vibe";
import { button, closeAll, coverLifted, only, openOver } from "./alpha.tsx";
import { saveEarlierDefaultHome } from "./fakes/launcher.ts";
import { scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";
import "../src/main.css";

const messagingMounts = only("home", "assistant", "notice", "view:Telegram", "view:Slack", "view:Settings");

afterEach(closeAll);

/**
 * Alpha with its default Home tiles, including Telegram and Slack
 * (spec/app/home/tiles.md, "Home's defaults use the product's Home order, and Home holds at most 4096 tiles").
 */
async function openMessagingAlpha(options?: { readonly cleanDefaults?: boolean; readonly world?: ReturnType<typeof scene> }) {
  if (options?.cleanDefaults) localStorage.removeItem(savedKey);
  else localStorage.setItem(savedKey, written(defaults));
  const opened = await openOver(fakeWorld(options?.world ?? scene()), messagingMounts);
  await coverLifted(opened.alpha);
  return opened;
}

async function expectFrontTiles() {
  for (const name of ["Telegram", "Slack"] as const) {
    await expect.element(page.getByRole("button", { name })).toBeVisible();
  }
  await expect.element(page.getByRole("button", { name: "Wallet" })).not.toBeInTheDocument();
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
      await expect.poll(() => ({
        alex: imageWidth(button(/^Alex/)), channel: imageWidth(button(/^News/)), reads: telegram.photoReads.length,
      })).toEqual({ alex: 16, channel: 16, reads: 5 });
      expect(imageWidth(button(/^Clara/))).toBeUndefined();
      expect(button(/^Clara/)?.querySelector('[role="img"]')?.textContent).toBe("C");

      await page.getByRole("button", { name: /^Alex/ }).click();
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
  it("Home tiles and Privacy switches", async () => {
    await openMessagingAlpha({ cleanDefaults: true });

    await expectFrontTiles();

    await page.getByRole("button", { name: "Telegram" }).click();
    await expect.element(page.getByText("Sign in to Telegram")).toBeVisible();
    await page.getByRole("button", { name: "Back" }).click();

    await page.getByRole("button", { name: "Slack" }).click();
    await expect.element(page.getByText("Connect Slack")).toBeVisible();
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
    saveEarlierDefaultHome();
    await openMessagingAlpha({ cleanDefaults: true });
    await expectFrontTiles();
  });
});
