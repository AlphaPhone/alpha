import { expect, it } from "vitest";
import { prototypePages } from "./prototype-page.ts";

const openPage = prototypePages();

async function home() {
  const page = await openPage("index.html", "native");
  const phone = page.getByRole("main");
  const control = (id: string) => page.locator(`[data-proto-id="${id}"]`);
  const jump = (view: string) => page.getByRole("combobox", { name: "Jump to app" }).selectOption(view);
  return { page, phone, control, jump };
}

it('Restores an app after the last tile leaves launcher Home (spec/app/home/index.md, "Story: Edit Home")', async () => {
  const page = await openPage("index.html", "launcher");
  const phone = page.getByRole("main");
  const edit = phone.getByRole("button", { name: "Edit Home", exact: true });
  expect(await edit.count()).toBe(0);
  await page.getByRole("combobox", { name: "State scenario" }).selectOption("edit-home");
  const remove = phone.getByRole("button", { name: /^Remove / });
  await remove.first().waitFor();
  for (let left = await remove.count(); left > 0; left -= 1) await remove.first().press("Enter");
  await phone.getByRole("button", { name: "Done", exact: true }).click();
  await edit.and(phone.locator('[data-story][data-quint="beginEditing"]')).click();
  expect(await edit.count()).toBe(0);
  await phone.getByRole("button", { name: "Add to Home", exact: true }).click();
  const sheet = phone.getByRole("dialog", { name: "Add to Home" });
  await sheet.getByRole("button", { name: "Notes", exact: true }).click();
  await sheet.getByRole("button", { name: "Close Add to Home" }).click();
  await phone.getByRole("button", { name: "Done", exact: true }).click();
  expect(await edit.count()).toBe(0);
  expect(await phone.locator("[data-home-tile]").count()).toBe(1);
  expect(await phone.locator("[data-home-tile]").getAttribute("data-home-tile")).toBe("view:Notes");
});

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
