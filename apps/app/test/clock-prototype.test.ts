import { expect, it } from "vitest";
import { prototypePages } from "./prototype-page.ts";

const openPage = prototypePages();

async function clock(build = "native") {
  const page = await openPage("apps.html", build, "clock");
  const phone = page.getByRole("main");
  const control = (id: string) => phone.locator(`[data-proto-id="${id}"]`);
  const ring = phone.getByRole("alertdialog");
  const action = (name: string) => ring.locator(`[data-story][data-quint="${name}"]`);
  return { page, phone, control, ring, action };
}

it.each(["native", "launcher"])('Saves an edited disabled alarm without scheduling it in %s (spec/app/clock/alarms.md, "Editing an alarm replaces its wall settings, clears ringing or snooze state, and bumps its revision")', async build => {
  const { phone, control } = await clock(build);
  await phone.getByRole("tab", { name: "Alarms" }).click();
  await control("clk-alarm-open-al-3").click();
  await control("clk-ed-label").fill("Vitamins");
  await control("clk-ed-save").click();
  expect(await phone.getByRole("switch", { name: "Toggle Vitamins" }).getAttribute("aria-checked")).toBe("false");
});

it.each(["native", "launcher"])('Names the alarm that rings first in Clock and on Home in %s (spec/app/clock/alarms.md, "Story: Manage my alarms"; spec/app/home/cards.md, "Story: Open my day from a card")', async build => {
  const { page, phone, control } = await clock(build);
  await phone.getByRole("tab", { name: "Alarms" }).click();
  await control("clk-alarm-sw-al-1").click();
  expect(await control("clk-next-alarm-pill").innerText()).toMatch(/8:00 AM.*in 1d 22h/);
  await control("clk-alarm-sw-al-3").click();
  expect(await control("clk-next-alarm-pill").innerText()).toContain("9:30 AM");
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Home");
  expect(await control("home-widget-clock").or(control("home-card-alarm")).innerText()).toContain("9:30 AM");
});

it('Snoozes only a ringing alarm and protects the changed occurrence from an open editor (spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms")', async () => {
  const { page, control, ring, action } = await clock();
  await page.getByRole("combobox", { name: "State scenario" }).selectOption("ringing");
  await action("muteAlert").click();
  expect(await action("muteAlert").isDisabled()).toBe(true);
  await action("snooze").click();
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Clock");
  expect(await control("clk-al-snooze-al-1").count()).toBe(0);
  expect(await control("clk-al-dismiss-al-1").isVisible()).toBe(true);
  await control("clk-alarm-open-al-1").click();
  await control("clk-ed-label").fill("Changed while snoozing");
  await page.clock.runFor(599_000);
  expect(await ring.count()).toBe(0);
  await page.clock.runFor(1000);
  expect(await action("muteAlert").isEnabled()).toBe(true);
  await action("dismiss").click();
  await control("clk-ed-save").click();
  await control("clk-ed-delete").click();
  expect(await control("clk-ed-label").inputValue()).toBe("Changed while snoozing");
  await control("clk-ed-cancel").click();
  expect(await control("clk-alarm-sw-al-1").getAttribute("aria-checked")).toBe("true");
});

it('Preserves mute while a timer waits behind an alarm and releases it when the timer takes over (spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts")', async () => {
  const { page, phone, control, ring, action } = await clock();
  await page.getByRole("combobox", { name: "State scenario" }).selectOption("ringing");
  await action("snooze").click();
  await page.getByRole("combobox", { name: "Jump to app" }).selectOption("Clock");
  await phone.getByRole("tab", { name: "Timers" }).click();
  await page.clock.runFor(599_000);
  await control("clk-preset-1m").click();
  await page.clock.runFor(1000);
  await action("muteAlert").click();
  await page.clock.runFor(59_000);
  expect(await action("snooze").isEnabled()).toBe(true);
  expect(await action("muteAlert").isDisabled()).toBe(true);
  await action("dismiss").click();
  expect(await action("addTime").isEnabled()).toBe(true);
  await action("muteAlert").click();
  await action("dismiss").click();
  expect(await ring.count()).toBe(0);
});

it('Keeps timer actions reachable through scrolling and rotation and restores the base countdown (spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts")', async () => {
  const { page, phone, control, ring, action } = await clock();
  await phone.getByRole("tab", { name: "Timers" }).click();
  await control("clk-timer-new-btn").click();
  for (let i = 0; i < 5; i++) await control("clk-nt-m-Decrease").click();
  await control("clk-nt-s-Increase").click();
  await control("clk-nt-label").fill("تذكير بمراجعة مواعيد الغد مع الفريق قبل السفر ".repeat(8));
  await control("clk-nt-start").click();
  await page.clock.runFor(5000);
  await page.getByRole("combobox", { name: "Text size" }).selectOption("150%");
  await page.locator("html").evaluate(el => { el.setAttribute("dir", "rtl"); });
  for (const viewport of [{ width: 320, height: 640 }, { width: 640, height: 320 }]) {
    await page.setViewportSize(viewport);
    const details = ring.locator("[data-keep-scroll]");
    const targets = await ring.getByRole("button").evaluateAll(buttons => buttons.map(button => {
      const { x, y, width, height } = button.getBoundingClientRect();
      return { x: x + width / 2, y: y + height / 2 };
    }));
    expect(targets).toHaveLength(3);
    expect(await details.evaluate(el => {
      el.scrollTop = el.scrollHeight;
      return el.scrollTop;
    })).toBeGreaterThan(0);
    expect(await page.evaluate(points => points.map(({ x, y }) =>
      document.elementFromPoint(x, y)?.getAttribute("data-quint")), targets))
      .toEqual(["dismiss", "addTime", "muteAlert"]);
    await phone.getByRole("button", { name: "Open Ask Alpha" }).click({ trial: true });
  }
  await action("muteAlert").click();
  await action("addTime").click();
  expect(await ring.count()).toBe(0);
  await page.setViewportSize({ width: 375, height: 812 });
  const timer = phone.locator('[data-proto-id^="clk-timer-tm-"]').first();
  await timer.getByRole("button", { name: "Pause" }).click();
  await timer.getByRole("button", { name: "+1:00" }).click();
  await timer.getByRole("button", { name: "Reset" }).click();
  await timer.getByRole("button", { name: "Start" }).click();
  await page.clock.runFor(5000);
  expect(await action("muteAlert").isEnabled()).toBe(true);
  await action("dismiss").click();
  expect(await timer.getByRole("button", { name: "Start" }).isVisible()).toBe(true);
});
