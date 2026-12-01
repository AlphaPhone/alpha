import { afterEach, describe, expect, it } from "vitest";
import { page } from "vitest/browser";
import { defaults } from "../gen/app__home__tiles.effect.vibe";
import { savedKey, written } from "../src/home/saved.vibe";
import { closeAll, coverLifted, only, openOver } from "./alpha.tsx";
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
async function openMessagingAlpha(options?: { readonly cleanDefaults?: boolean }) {
  if (options?.cleanDefaults) localStorage.removeItem(savedKey);
  else localStorage.setItem(savedKey, written(defaults));
  const opened = await openOver(fakeWorld(scene()), messagingMounts);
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
