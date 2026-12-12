import { pathToFileURL } from "node:url";
import { type Browser, chromium } from "playwright";
import { afterAll, beforeAll, expect, it, onTestFinished } from "vitest";

let browser: Browser;
beforeAll(async () => { browser = await chromium.launch(); });
afterAll(async () => { await browser?.close(); });

async function preview(file: string) {
  const page = await browser.newPage({ viewport: { width: 375, height: 812 } });
  const errors: string[] = [];
  page.on("pageerror", (error) => errors.push(error.message));
  onTestFinished(async () => {
    await page.close();
    expect(errors).toEqual([]);
  });
  const root = pathToFileURL(import.meta.dirname + "/../../../prototype/");
  await page.goto(new URL(file + ".html", root).href);
  const phone = page.getByRole("main");
  const action = (name: string) => phone.locator(`[data-story][data-quint="${name}"]`);
  return { action, phone, page };
}

it('Opens Calendar from the agenda (spec/app/home/cards.md, "Story: Open my day from a card")', async () => {
  const { action, phone } = await preview("index");
  await action("openCard").click();
  await phone.locator('[data-alpha-view="Calendar"]').waitFor();
});

it('Returns from the drawer preview and opens Notes from Home (spec/app/home/index.md, "Story: Open an app")', async () => {
  const { action, phone } = await preview("apps");
  await phone.getByRole("button", { name: "Close apps" }).click();
  await action("tilesShown").getByRole("button", { name: "Notes", exact: true }).click();
  await phone.locator('[data-alpha-view="Notes"]').waitFor();
});

it('Reviews the newest missed morning digest and requests it once (spec/app/digests/schedules.md, "Story: Run a missed digest")', async () => {
  const { action, phone } = await preview("index");
  const button = (name: string) => phone.getByRole("button", { name, exact: true });
  await button("Workflows").click();
  await button("Add to Workflows").click();
  await phone.getByRole("button", { name: /^Scheduled digest/ }).click();
  const morning = phone.getByRole("button", { name: /^Morning digest/ });
  const evening = phone.getByRole("button", { name: /^Evening digest/ });
  const offer = action("reviewRunNow").and(button("Run missed digest"));
  const results = phone.locator('[data-proto-id="wf-dig-results"]');
  await results.getByText(/Missed Today/).waitFor();
  const kept = await results.innerText();
  await evening.click();
  await button("Resume").waitFor();
  expect(await button("Run missed digest").count()).toBe(0);
  await morning.click();
  await offer.waitFor();
  await button("Pause").click();
  await phone.getByRole("dialog").getByRole("button", { name: "Pause" }).click();
  expect(await button("Run missed digest").count()).toBe(0);
  await button("Resume").click();
  await phone.getByRole("dialog").getByRole("button", { name: "Resume" }).click();
  await offer.waitFor();
  await button("Schedule digest").click();
  expect(await button("Run missed digest").count()).toBe(0);
  await button("Cancel").click();
  await offer.click();
  const review = phone.getByRole("dialog", { name: "Run missed “Morning digest” now?" });
  await review.getByText("Runs missed digest once.").waitFor();
  expect(await offer.count()).toBe(0);
  await action("cancelRunNow").and(button("Cancel")).click();
  await offer.click();
  expect(await results.innerText()).toBe(kept);
  await action("confirmRunNow").and(button("Run now")).click();
  await phone.getByText("Morning digest requested", { exact: true }).waitFor();
  expect(await review.count()).toBe(0);
  await evening.click();
  await morning.click();
  expect(await button("Run missed digest").count()).toBe(0);
  expect(await results.innerText()).toBe(kept);
});

it('Offers to send only a nonblank draft (spec/app/assistant/composer.md, "Story: Keep what I am writing")', async () => {
  const { action, phone } = await preview("assistant");
  const field = action("edit").and(phone.getByRole("textbox", { name: "Ask Alpha" }));
  const composer = phone.locator('[data-proto-id="asst-composer"]');
  const send = composer.getByRole("button", { name: "Send", exact: true });
  await field.fill("Meet at noon");
  await send.waitFor();
  await field.fill("   ");
  await send.waitFor({ state: "hidden" });
  await composer.getByRole("button", { name: "Talk to Alpha" }).waitFor();
});

it('Moves to the next request after each decision (spec/app/approvals/proposal.md, "Story: Decide"; spec/app/approvals/index.md, "Story: One action at a time")', async () => {
  const { action, phone } = await preview("approvals");
  const approve = action("approve");
  const decline = action("decline");
  const first = await approve.getAttribute("data-req-id");
  await decline.and(phone.getByRole("button", { name: "Decline" })).click();
  const next = await approve.getAttribute("data-req-id");
  expect(next).not.toBe(first);
  await approve.click();
  expect(new Set([first, next, await decline.getAttribute("data-req-id")]).size).toBe(3);
});

it('Keeps the session when signing out is cancelled (spec/app/account/session.md, "Story: Sign out")', async () => {
  const { action, phone } = await preview("account");
  const signOut = action("askSignOut").and(phone.getByRole("button", { name: "Sign out", exact: true }));
  await signOut.click();
  await phone.getByRole("button", { name: "Keep signed in" }).click();
  await signOut.waitFor();
});

it('Leaves search and starts a new draft (spec/app/inbox/index.md, "Story: See my mail"; spec/app/inbox/drafts.md, "Story: Write a message")', async () => {
  const { action, phone } = await preview("inbox");
  await action("openSearch").click();
  await phone.getByRole("searchbox", { name: "Search mail" }).fill("budget");
  await phone.getByRole("button", { name: "Back to inbox" }).click();
  await action("compose").click();
  await phone.getByRole("textbox", { name: "Message body" }).fill("Review the budget");
});

it('Opens Drive navigation and searches the suggested files (spec/app/drive/index.md, "Story: Browse my Google Drive")', async () => {
  const { action, phone, page } = await preview("drive");
  await action("openDrawer").click();
  await phone.getByRole("navigation", { name: "Drive navigation" }).waitFor();
  await page.reload();
  await action("openSearch").click();
  await phone.getByRole("searchbox", { name: "Search in Drive" }).fill("Budget");
  await phone.locator('[data-proto-id="drive-search-results"]').getByText("Q4 Budget & Forecast", { exact: true }).waitFor();
});

it('Searches linked chats and withholds them while linking (spec/app/signal/index.md, "Story: Link and use my Signal account on my phone")', async () => {
  const { action, page } = await preview("signal");
  const chats = action("signalShowsChats");
  await chats.getByRole("button", { name: "Search Signal" }).click();
  await chats.getByRole("searchbox", { name: "Search Signal" }).fill("Maya");
  await chats.locator('[data-proto-id="signal-chat-row-sig-maya"]').waitFor();
  await page.goto(page.url() + "#signal-onboarding");
  await page.locator('[data-proto-id="signal-onboarding"]').waitFor();
  expect(await chats.count()).toBe(0);
});
