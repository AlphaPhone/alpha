import { pathToFileURL } from "node:url";
import { type Browser, chromium } from "playwright";
import { afterAll, beforeAll, expect, it, onTestFinished } from "vitest";

let browser: Browser;
beforeAll(async () => { browser = await chromium.launch(); });
afterAll(async () => { await browser?.close(); });

async function home() {
  const page = await browser.newPage({ viewport: { width: 375, height: 812 } });
  const errors: string[] = [];
  page.on("pageerror", error => errors.push(error.message));
  onTestFinished(async () => {
    await page.close();
    expect(errors).toEqual([]);
  });
  await page.clock.install({ time: new Date("2026-01-01T00:00:00Z") });
  await page.clock.pauseAt(new Date("2026-01-01T01:00:00Z"));
  const url = pathToFileURL(import.meta.dirname + "/../../../prototype/index.html");
  url.searchParams.set("build", "native");
  await page.goto(url.href);
  const phone = page.getByRole("main");
  const control = (id: string) => page.locator(`[data-proto-id="${id}"]`);
  const jump = (view: string) => page.getByRole("combobox", { name: "Jump to app" }).selectOption(view);
  return { page, phone, control, jump };
}

it(`Keeps app placement in the owner’s hands (spec/app/home/index.md, "Story: What Alpha's agent may do on Home")`, async () => {
  const { phone, control } = await home();
  const tiles = control("home-tile-grid").locator("[data-home-cell]");
  const order = () => tiles.evaluateAll(items => items.map(item => item.getAttribute("data-home-cell")));
  const before = await order();
  await control("home-options").click();
  await control("proto-ask-alpha").click();
  const prompt = phone.getByRole("textbox", { name: "Ask Alpha" });
  await prompt.fill("Remove the Notes tile from Home");
  await prompt.press("Enter");
  await phone.locator("[data-screen-reply]").last().waitFor();
  await phone.getByRole("button", { name: "Minimize Ask Alpha" }).click();
  expect(await order()).toEqual(before);
  expect(await control("apps-drawer").count()).toBe(0);
  await control("home-apps-list").click();
  const notes = control("drawer-open-view-notes");
  await notes.click({ button: "right" });
  await control("home-placement").click();
  expect(await order()).toEqual(before.filter(id => id !== "view:Notes"));

  await control("home-options").click();
  await control("home-apps-list").click();
  await notes.click({ button: "right" });
  await control("home-placement-cancel").click();
  expect(await control("home-tile-view-notes").count()).toBe(0);

  await control("home-options").click();
  await control("home-apps-list").click();
  await notes.click({ button: "right" });
  await control("home-placement").click();
  expect((await order()).at(-1)).toBe("view:Notes");
  await control("home-tile-btn-view-notes").click({ button: "right" });
  await control("home-tile-btn-view-phone").click();
  expect(await order()).toEqual(["view:Notes", ...before.filter(id => id !== "view:Notes")]);
  await control("home-tile-btn-view-notes").click();
  expect(await control("phone-frame").getAttribute("data-alpha-view")).toBe("Notes");
});

it('Opens Clock on the saved tab and stops showing a paused timer (spec/app/home/cards.md, "Story: See my running timer first")', async () => {
  const { page, phone, control, jump } = await home();
  await jump("Clock");
  const timers = phone.getByRole("tab", { name: "Timers" });
  await timers.click();
  await control("clk-tm-start-tm-1").click();
  await phone.getByRole("tab", { name: "Alarms" }).click();
  await jump("Home");
  const widget = control("home-widget-clock");
  expect(await widget.getAttribute("data-state")).toBe("Running");
  await widget.click();
  expect(await phone.getByRole("tab", { name: "Alarms" }).getAttribute("aria-selected")).toBe("true");
  await timers.click();
  await control("clk-tm-pause-tm-1").click();
  await jump("Home");
  expect(await widget.getAttribute("data-state")).toBe("Alarm");
  await widget.click();
  await control("clk-preset-1m").click();
  await jump("Home");
  await page.clock.runFor(60_000);
  expect(await widget.getAttribute("data-state")).toBe("Ringing");
});

it.each(["Telegram", "Signal", "Slack"])('Opens %s for its sole named unread source and Messages for a mix (spec/app/home/cards.md, "Story: Open my day from a card")', async app => {
  const { page, control } = await home();
  await control("home-widget-comms").click();
  expect(await control("phone-frame").getAttribute("data-alpha-view")).toBe("Messages");
  await page.evaluate(source => {
    type Row = { unread: number; muted: boolean; archived?: boolean; requestState?: string; kind?: string };
    type Demo = {
      comms: { smsThreads: { unread: boolean }[] };
      messaging: { tg: { chats: Row[] }; sl: { workspaces: { channels: Row[] }[] } };
      signal: { chats: Row[] };
    };
    const { AlphaProto } = window as unknown as { AlphaProto: { registerDomain(name: string, spec: object): void } };
    AlphaProto.registerDomain("single-unread-fixture", { scenarios: { happy(state: Demo) {
      for (const sms of state.comms.smsThreads) sms.unread = false;
      const channels = state.messaging.sl.workspaces.flatMap(w => w.channels);
      const rows = { Telegram: state.messaging.tg.chats, Slack: channels, Signal: state.signal.chats };
      for (const [name, list] of Object.entries(rows)) {
        for (const row of list) row.unread = name === source && !row.archived && !row.muted && row.kind !== "saved"
          && (name !== "Signal" || row.requestState === "accepted") ? 1 : 0;
      }
    } } });
  }, app);
  const scenario = page.getByRole("combobox", { name: "State scenario" });
  await scenario.selectOption("happy");
  await control("home-widget-comms").click();
  expect(await control("phone-frame").getAttribute("data-alpha-view")).toBe(app);
  await scenario.selectOption("signed-out");
  await control("home-widget-comms").click();
  expect(await control("phone-frame").getAttribute("data-alpha-view")).toBe("Messages");
});
