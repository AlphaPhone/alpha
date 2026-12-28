import type { Page } from "playwright";
import type { ClockScene } from "../../fakes/clock.ts";
import type { Scene } from "../../fakes/scene.ts";
import type { AreaFlows, Capture } from "../flow.ts";
import { launch, standalone } from "../steps.ts";
import { away, hold, homeOf } from "./shell.ts";

/** Add to Home only offers apps that aren't already on Home. */
export async function addToHome(page: Page, apps: readonly string[], shot?: Capture["shot"]) {
  if (apps.every((app) => standalone(page, app))) return;
  const home = homeOf(page);
  await home.locator("[data-home-tile]").first().waitFor();
  const missing: string[] = [];
  for (const app of apps) {
    if (!await home.locator(`[data-home-tile="view:${app}"]`).count()) missing.push(app);
  }
  if (!missing.length) return;
  await hold(page, home.locator("[data-home-tile]").first(), 900);
  await page.getByRole("button", { name: "Add to Home", exact: true }).click();
  const sheet = page.getByRole("dialog", { name: "Add to Home" });
  for (const app of missing) {
    const choice = sheet.getByRole("button", { name: app, exact: true });
    await choice.waitFor();
    await shot?.(`Add to Home offers ${app}`);
    await choice.click();
  }
  if (await sheet.isVisible()) await page.keyboard.press("Escape");
  await page.getByRole("button", { name: "Done" }).click();
}

export async function addAndOpenOnPhone(page: Page, shot: Capture["shot"], app: string, ready: string, timeout?: number) {
  if (!standalone(page, app)) {
    await addToHome(page, [app], shot);
    await shot(`${app} on Home`);
  }
  await launch(page, app);
  await page.getByText(ready).waitFor(timeout === undefined ? undefined : { timeout });
  await shot(`${app} opened on the phone`);
}

/** Clock opened on Alarms. */
async function openClock({ page, open }: Capture) {
  await addToHome(page, ["Clock"]);
  await open("Clock");
  await page.getByRole("tablist", { name: "Clock sections" }).waitFor();
  await tab(page, "Alarms");
}

const tab = (page: Page, name: string) => page.getByRole("tab", { name, exact: true }).click();
const tap = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).first().click();

async function chooseOption(page: Page, trigger: string | RegExp, name: string) {
  await tap(page, trigger);
  await page.getByRole("menuitem", { name, exact: true }).click();
}

/** An alarm the agent holds, at `minutesAhead` minutes from now on the wall clock. */
function alarmAhead(world: Scene, id: string, label: string, minutesAhead: number, daysMask = 0) {
  const at = new Date(Date.now() + minutesAhead * 60_000);
  const alarm: ClockScene["alarms"][number] = {
    id, hour: at.getHours(), minute: at.getMinutes(), daysMask, label, sound: "radar", vibrate: true, enabled: true, snoozeMinutes: 10,
    phase: "idle", fireAtMs: null, snoozeUntilMs: null, missed: false, revision: 1, updatedAtMs: Date.now(),
  };
  world.clock.alarms.push(alarm);
  world.clock.version += 1;
  world.clock.updatedAtMs = Date.now();
}

/** The page's clock taken over at the wall time, so that minutes can pass in a moment, and each alarm switched off and on so it is armed on that clock. */
async function heldTime(page: Page) {
  await page.clock.install();
  const switches = page.getByRole("switch", { name: /^Toggle alarm/ });
  for (let at = 0; at < (await switches.count()); at += 1) {
    await switches.nth(at).click();
    await switches.nth(at).click();
  }
}

/** A ready timer of `minutes` the agent holds. */
function timerHeld(world: Scene, id: string, label: string, minutes: number) {
  world.clock.timers.push({ id, label, durationMs: minutes * 60_000, remainingMs: minutes * 60_000, status: "ready", startedAtMs: null, endAtMs: null, ringStartedAtMs: null, revision: 1, updatedAtMs: Date.now() });
  world.clock.version += 1;
}

/** The first twenty-four cities of Clock's catalogue, each as the agent keeps a pinned one. */
const twentyFour = [
  ["New York", "United States", "America/New_York"], ["Los Angeles", "United States", "America/Los_Angeles"], ["Chicago", "United States", "America/Chicago"],
  ["Denver", "United States", "America/Denver"], ["Phoenix", "United States", "America/Phoenix"], ["San Francisco", "United States", "America/Los_Angeles"],
  ["Seattle", "United States", "America/Los_Angeles"], ["Miami", "United States", "America/New_York"], ["Boston", "United States", "America/New_York"],
  ["Atlanta", "United States", "America/New_York"], ["Dallas", "United States", "America/Chicago"], ["Houston", "United States", "America/Chicago"],
  ["Anchorage", "United States", "America/Anchorage"], ["Honolulu", "United States", "Pacific/Honolulu"], ["Toronto", "Canada", "America/Toronto"],
  ["Vancouver", "Canada", "America/Vancouver"], ["Montreal", "Canada", "America/Toronto"], ["Calgary", "Canada", "America/Edmonton"],
  ["Halifax", "Canada", "America/Halifax"], ["St. John's", "Canada", "America/St_Johns"], ["Mexico City", "Mexico", "America/Mexico_City"],
  ["Monterrey", "Mexico", "America/Monterrey"], ["Tijuana", "Mexico", "America/Tijuana"], ["Guatemala City", "Guatemala", "America/Guatemala"],
] as const;

const ringing = (page: Page, which: "alarm" | "timer") => page.getByRole("alertdialog", { name: `Ringing ${which}` });

export const clock: AreaFlows = {
  area: "clock",
  flows: [
    {
      id: "tabs-and-sheets",
      title: "Clock: four tabs, one sheet at a time, Back closes it first",
      stories: ['spec/app/clock/index.md, "Story: Move between Clock tabs and sheets"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await openClock(capture);
        await shot("Alarms, none set");
        await tap(page, "Add alarm");
        await page.getByRole("dialog").waitFor();
        await shot("the new alarm sheet over Alarms");
        await press("back");
        await page.getByRole("dialog").waitFor({ state: "detached" });
        await shot("Back closed the sheet, Clock stays");
        for (const name of ["Timers", "Stopwatch", "World"]) {
          await tab(page, name);
          await shot(`the ${name} tab`);
        }
        await tab(page, "Alarms");
        if (standalone(page, "Clock")) return;
        await press("back");
        await homeOf(page).first().waitFor();
        await shot("Back again left Clock for Home");
      },
    },
    {
      id: "manage-alarms",
      title: "Alarms: create, repeat, label, toggle, edit, delete with Undo",
      stories: ['spec/app/clock/alarms.md, "Story: Manage my alarms"'],
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await tap(page, "Add alarm");
        const sheet = page.getByRole("dialog");
        await sheet.getByRole("button", { name: "Weekdays" }).click();
        await sheet.getByLabel("Alarm label").fill("Morning workout");
        await shot("a new weekday alarm, labelled");
        await sheet.getByRole("button", { name: "Save" }).click();
        await sheet.waitFor({ state: "detached" });
        await shot("one alarm on the list");
        await page.getByRole("switch", { name: /^Toggle alarm/ }).first().click();
        await shot("the alarm switched off");
        await page.getByRole("switch", { name: /^Toggle alarm/ }).first().click();
        await tap(page, "Add alarm");
        await sheet.getByRole("button", { name: "Increase hour" }).click();
        await sheet.getByRole("button", { name: "Increase minute" }).click();
        await sheet.getByRole("button", { name: "Every day" }).click();
        await sheet.getByLabel("Alarm label").fill("Take the long medication with breakfast every single morning");
        await shot("a second alarm, every day, with a long label");
        await sheet.getByRole("combobox", { name: "Snooze duration" }).scrollIntoViewIfNeeded();
        await shot("below the label: sound, snooze and vibrate");
        await sheet.getByRole("combobox", { name: "Snooze duration" }).click();
        await shot("snooze lengths to pick from");
        await page.getByRole("option").last().click();
        await sheet.getByRole("button", { name: "Save" }).click();
        await sheet.waitFor({ state: "detached" });
        await shot("two alarms");
        await tap(page, /^Edit alarm 8:01/);
        await sheet.getByRole("combobox", { name: "Snooze duration" }).scrollIntoViewIfNeeded();
        await shot("the second alarm keeps the longer snooze it was saved with");
        await sheet.getByRole("button", { name: "Cancel" }).click();
        await sheet.waitFor({ state: "detached" });
        await tap(page, /^Edit alarm 7:00/);
        await sheet.waitFor();
        await shot("editing the first alarm");
        await sheet.getByRole("button", { name: "Weekends" }).click();
        await sheet.getByRole("button", { name: "Save" }).click();
        await sheet.waitFor({ state: "detached" });
        await shot("the first alarm now on weekends");
        await chooseOption(page, /^Alarm options 7:00/, "Delete");
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await shot("deleted, Undo offered");
        await tap(page, "Undo");
        await shot("Undo brought it back");
        await chooseOption(page, /^Alarm options 7:00/, "Delete");
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await chooseOption(page, /^Alarm options 8:01/, "Delete");
        await shot("a second deletion commits the first: Undo now for the second");
        await page.getByRole("button", { name: "Undo" }).waitFor({ state: "detached", timeout: 15_000 });
        await shot("the Undo window closed, both deletions kept");
      },
    },
    {
      id: "ring-alarm",
      requiresLauncher: "Checks an alarm ringing over Home and returns to Clock to inspect its snooze.",
      title: "An alarm rings over any app: mute, snooze, dismiss, missed",
      stories: [
        'spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"',
        'spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"',
      ],
      world(world) {
        alarmAhead(world, "alarm-ring", "Leave for the airport", 2);
        alarmAhead(world, "alarm-missed", "Water the plants", 30);
      },
      async run(capture) {
        const { page, shot, press } = capture;
        await openClock(capture);
        await heldTime(page);
        await shot("two alarms ahead");
        await press("home");
        await page.clock.fastForward("02:30");
        await ringing(page, "alarm").waitFor({ timeout: 30_000 });
        await shot("the alarm rings over Home");
        await tap(page, "Mute alarm sound");
        await shot("muted, still showing");
        await tap(page, "Snooze 10m");
        await ringing(page, "alarm").waitFor({ state: "detached" });
        await capture.open("Clock");
        await shot("snoozed on the Alarms list");
        await page.clock.fastForward("10:30");
        await ringing(page, "alarm").waitFor({ timeout: 30_000 });
        await shot("the snoozed alarm rings again");
        await tap(page, "Dismiss");
        await ringing(page, "alarm").waitFor({ state: "detached" });
        await shot("dismissed, the one-off alarm is off");
        await page.clock.fastForward("28:00");
        await ringing(page, "alarm").waitFor({ timeout: 30_000 });
        await shot("the second alarm rings");
        await page.clock.fastForward("10:30");
        await page.getByText(/^Missed alarm:/).waitFor({ timeout: 30_000 });
        await shot("unanswered for ten minutes: a missed alarm");
        await page.getByRole("button", { name: "Dismiss" }).first().click();
        await shot("the missed notice dismissed");
      },
    },
    {
      id: "alarm-over-timer",
      title: "A ringing alarm comes before a ringing timer",
      stories: ['spec/app/clock/index.md, "Story: Hear and prioritize ringing alerts"'],
      world(world) {
        alarmAhead(world, "alarm-first", "Standup", 2);
      },
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await heldTime(page);
        await tab(page, "Timers");
        await tap(page, "Start 1m timer");
        await page.clock.fastForward("02:30");
        await ringing(page, "alarm").waitFor({ timeout: 30_000 });
        await shot("alarm and timer ring: the alarm shows");
        await tap(page, "Dismiss");
        await ringing(page, "timer").waitFor();
        await shot("the alarm dismissed, the timer shows");
        await tap(page, "Stop");
        await shot("both settled");
      },
    },
    {
      id: "timers",
      requiresLauncher: "Adds time over Home and returns to Clock through the running timer card.",
      title: "Timers: several at once, pause, resume, +1:00, ring, Home card",
      stories: ['spec/app/clock/timers.md, "Story: Run multiple countdown timers"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await openClock(capture);
        await heldTime(page);
        await tab(page, "Timers");
        await shot("no active timers");
        await tap(page, "Start 1m timer");
        await tap(page, "Start 5m timer");
        await page.clock.fastForward("00:10");
        await shot("two timers running");
        await tap(page, "Pause 5m timer");
        await shot("the 5m timer paused");
        await tap(page, "Resume 5m timer");
        await tap(page, "New timer");
        const sheet = page.locator("[data-alpha-clock-sheet]");
        await sheet.getByLabel("Minutes", { exact: true }).fill("25");
        await sheet.getByLabel("Timer label").fill("Focus sprint");
        await shot("a custom timer");
        await sheet.getByRole("button", { name: "Start", exact: true }).click();
        await sheet.waitFor({ state: "detached" });
        await shot("three timers");
        await press("home");
        await shot("Home shows the running timer's card");
        await page.clock.fastForward("00:55");
        await ringing(page, "timer").waitFor({ timeout: 30_000 });
        await shot("the 1m timer rings over Home");
        await tap(page, "+1:00");
        await ringing(page, "timer").waitFor({ state: "detached" });
        await page.getByRole("button", { name: /^Clock timer:/ }).click();
        await shot("the card opens Timers, a minute added");
        await page.clock.fastForward("01:05");
        await ringing(page, "timer").waitFor({ timeout: 30_000 });
        await shot("it rings again in Clock");
        await tap(page, "Stop");
        await shot("stopped, back to ready");
        await page.getByRole("button", { name: /^Delete / }).first().click();
        await shot("a timer deleted");
      },
    },
    {
      id: "stopwatch",
      title: "Stopwatch: laps, fastest and slowest, pause, resume, reset",
      stories: ['spec/app/clock/stopwatch.md, "Story: Time laps with the stopwatch"'],
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await heldTime(page);
        await tab(page, "Stopwatch");
        await shot("stopwatch at zero");
        await tap(page, "Start");
        await page.clock.runFor(1500);
        await tap(page, "Lap");
        await page.clock.runFor(800);
        await tap(page, "Lap");
        await page.clock.runFor(2200);
        await tap(page, "Lap");
        await shot("three laps, fastest and slowest marked");
        await tap(page, "Pause");
        await shot("paused");
        await tap(page, "Resume");
        await page.clock.runFor(1200);
        await shot("resumed");
        await tap(page, "Pause");
        await tap(page, "Reset");
        await shot("reset");
      },
    },
    {
      id: "world",
      title: "World Clock: add, reorder and remove cities",
      stories: ['spec/app/clock/world.md, "Story: Track times around the world"'],
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await tab(page, "World");
        await shot("no pinned cities");
        for (const city of ["Tokyo", "London", "Hanoi"]) {
          await tap(page, "Add city");
          const sheet = page.getByRole("dialog");
          await sheet.getByLabel("Search cities").fill(city);
          if (city === "Tokyo") await shot("searching for a city");
          await sheet.getByRole("button", { name: new RegExp(city) }).first().click();
          await sheet.waitFor({ state: "detached" });
        }
        await shot("three cities");
        await tap(page, "Add city");
        await page.getByRole("dialog").getByLabel("Search cities").fill("zzzz");
        await shot("a search that finds no city");
        await page.getByRole("dialog").getByLabel("Search cities").fill("Tokyo");
        await shot("Tokyo is already pinned: Added, not offered again");
        await page.keyboard.press("Escape");
        await tap(page, "London options");
        const moveUp = page.getByRole("menuitem", { name: "Move up", exact: true });
        await moveUp.waitFor();
        await shot("London city options before moving up");
        await moveUp.click();
        await page.getByRole("button", { name: /^(London|Tokyo) options$/ }).first().and(page.getByRole("button", { name: "London options" })).waitFor();
        await shot("London moved up");
        await chooseOption(page, "Tokyo options", "Remove");
        await page.getByRole("button", { name: "Tokyo options" }).waitFor({ state: "hidden" });
        await shot("Tokyo removed");
      },
    },
    {
      id: "world-limit",
      title: "World Clock at twenty-four cities: no more can be added",
      stories: ['spec/app/clock/world.md, "Story: Track times around the world"'],
      world(world) {
        world.clock.world = twentyFour.map(([city, region, timeZone], order) => ({ id: `city-${String(order + 1)}`, city, region, timeZone, order }));
        world.clock.version += 1;
      },
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await tab(page, "World");
        await page.getByText("Guatemala City").first().waitFor();
        await shot("twenty-four pinned cities");
        await tap(page, "Add city");
        await page.getByRole("dialog").getByLabel("Search cities").fill("Lon");
        await shot("at the limit, searching for another city");
        await page.getByRole("dialog").getByRole("button", { name: /London/ }).first().click({ timeout: 5000 }).catch(() => undefined);
        await page.keyboard.press("Escape");
        await page.getByRole("dialog").waitFor({ state: "detached" }).catch(() => undefined);
        await page.getByText("London").first().scrollIntoViewIfNeeded().catch(() => undefined);
        await shot("London not added: the twenty-four cities unchanged");
      },
    },
    {
      id: "alarm-limit",
      title: "Sixty-four alarms: a new one cannot be saved",
      stories: ['spec/app/clock/alarms.md, "Story: Manage my alarms"'],
      world(world) {
        for (let at = 0; at < 64; at += 1) alarmAhead(world, `alarm-${String(at)}`, `Alarm ${String(at + 1)}`, 60 + at * 11, at % 3 === 0 ? 0b0111110 : 0);
      },
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await page.getByRole("switch", { name: /^Toggle alarm/ }).nth(63).waitFor();
        await shot("sixty-four alarms");
        await tap(page, "Add alarm");
        await page.getByRole("dialog").waitFor();
        await shot("at the limit the new alarm's Save is held back");
      },
    },
    {
      id: "timer-limit",
      title: "Sixteen timers: no more can be started",
      stories: ['spec/app/clock/timers.md, "Story: Run multiple countdown timers"'],
      world(world) {
        for (let at = 0; at < 16; at += 1) timerHeld(world, `timer-${String(at)}`, `Timer ${String(at + 1)}`, at + 2);
      },
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await tab(page, "Timers");
        await page.getByRole("button", { name: /^Delete / }).nth(15).waitFor();
        await shot("sixteen timers: the presets held back");
        await page.getByRole("button", { name: /^Delete / }).nth(15).scrollIntoViewIfNeeded();
        await shot("the sixteenth timer at the bottom");
      },
    },
    {
      id: "restart",
      title: "Clock after a restart: a repeating alarm moves on, a timed-out ring is missed, a finished timer rings",
      stories: ['spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"', 'spec/app/clock/timers.md, "Story: Run multiple countdown timers"'],
      world(world) {
        alarmAhead(world, "alarm-daily", "Take the medication", 2, 0b1111111);
        alarmAhead(world, "alarm-stretch", "Stand up and stretch", 4, 0b1111111);
        alarmAhead(world, "alarm-gym", "Pack the gym bag", 240);
      },
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await heldTime(page);
        await tab(page, "Timers");
        await tap(page, "Start 5m timer");
        await tab(page, "Alarms");
        await shot("three alarms and a 5m timer running");
        await page.clock.fastForward("02:30");
        await ringing(page, "alarm").waitFor({ timeout: 30_000 });
        await shot("the daily alarm rings, the timer still running");
        await tap(page, "Dismiss");
        await ringing(page, "alarm").waitFor({ state: "detached" });
        await shot("dismissed: the daily alarm stays on for tomorrow");
        await page.clock.fastForward("02:00");
        await ringing(page, "alarm").waitFor({ timeout: 30_000 });
        await tap(page, /^Snooze/);
        await ringing(page, "alarm").waitFor({ state: "detached" });
        await chooseOption(page, /^Alarm options .*Pack the gym bag$/, "Delete");
        await page.getByRole("button", { name: "Undo" }).waitFor();
        await shot("the second daily alarm snoozed, the gym bag alarm deleted with Undo held");
        await page.clock.setSystemTime(Date.now() + 40 * 60_000);
        await page.reload();
        await ringing(page, "timer").waitFor({ timeout: 60_000 });
        await shot("the 5m timer that ran out while closed rings");
        await ringing(page, "timer").getByRole("button", { name: "Stop", exact: true }).click();
        await ringing(page, "timer").waitFor({ state: "detached" });
        await tab(page, "Alarms");
        await page.getByText(/^Missed alarm: .*Stand up and stretch$/).waitFor();
        if (await ringing(page, "alarm").isVisible()) throw new Error("A timed-out snooze rang again after restart");
        await shot("forty minutes on, the snoozed alarm is missed");
        await page.getByRole("button", { name: /Alarm options .*Take the medication/ }).waitFor();
        if (await page.getByRole("button", { name: "Undo", exact: true }).isVisible()) throw new Error("Undo survived restarting Clock");
        await shot("the gym bag alarm's held Undo gone with the restart");
        await tab(page, "Timers");
        await shot("the timers after the restart");
      },
    },
    {
      id: "restart-missed",
      title: "Alpha closed while two alarms rang: reopened, both are missed, not ringing",
      stories: ['spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"'],
      world(world) {
        alarmAhead(world, "alarm-daily-ring", "Morning run", 2, 0b1111111);
        alarmAhead(world, "alarm-once-ring", "Catch the 7:40 train", 3);
        alarmAhead(world, "alarm-closed", "Call the dentist", 14);
        alarmAhead(world, "alarm-late", "Start the rice", 28);
      },
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await heldTime(page);
        await page.clock.fastForward("03:30");
        await ringing(page, "alarm").waitFor({ timeout: 30_000 });
        await shot("both alarms ringing, Alpha about to close");
        await page.clock.setSystemTime(Date.now() + 30 * 60_000);
        await page.reload();
        await page.getByRole("tablist", { name: "Clock sections" }).waitFor({ timeout: 60_000 });
        const alert = ringing(page, "alarm");
        await alert.getByText("Start the rice", { exact: true }).waitFor({ timeout: 30_000 });
        await shot("the alarm due two minutes ago rings on reopening");
        await alert.getByRole("button", { name: "Dismiss" }).click();
        await alert.waitFor({ state: "detached" });
        await tab(page, "Alarms");
        for (const title of ["Morning run", "Catch the 7:40 train", "Call the dentist"]) {
          await page.getByText(/^Missed alarm:/).filter({ hasText: title }).waitFor();
        }
        if (await alert.isVisible()) throw new Error("An expired alarm rang again");
        await shot("the two interrupted rings and the alarm due sixteen minutes ago are missed");
        await page.getByRole("switch", { name: /^Toggle alarm/ }).first().scrollIntoViewIfNeeded();
        await shot("the daily alarm on for tomorrow, the one-off alarm off");
      },
    },
    {
      id: "restart-while-ringing",
      title: "Restarted within ten minutes of a ring, and while a snooze is not yet due; a snoozed alarm dismissed from its row",
      stories: ['spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"'],
      world(world) {
        alarmAhead(world, "alarm-train", "Catch the 8:10 train", 2);
      },
      async run(capture) {
        const { page, shot } = capture;
        await openClock(capture);
        await heldTime(page);
        await page.clock.fastForward("02:30");
        await ringing(page, "alarm").waitFor({ timeout: 30_000 });
        await shot("the alarm rings");
        await page.clock.setSystemTime(Date.now() + 5 * 60_000);
        await page.reload();
        await ringing(page, "alarm").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1_000);
        await shot("restarted three minutes into the ring: still ringing");
        await tap(page, /^Snooze/);
        await ringing(page, "alarm").waitFor({ state: "detached" });
        await page.clock.setSystemTime(Date.now() + 8 * 60_000);
        await page.reload();
        await page.getByRole("tablist", { name: "Clock sections" }).waitFor({ timeout: 60_000 });
        await tab(page, "Alarms");
        await page.getByText(/^Snoozed/).first().waitFor({ timeout: 30_000 });
        await page.waitForTimeout(1_000);
        await shot("restarted while the snooze is not yet due: still snoozed, with its time");
        await page.getByRole("button", { name: "Dismiss" }).first().click();
        await page.getByText(/^Snoozed/).first().waitFor({ state: "detached" });
        await page.waitForTimeout(800);
        await shot("the snoozed alarm dismissed from its row before it rings again: off");
        await page.clock.fastForward("12:00");
        await page.waitForTimeout(2_000);
        await shot("past the snooze's time: nothing rings");
      },
    },
    {
      id: "agent-list-changed",
      title: "The agent's alarms changed while Alpha was away, and the agent not answering",
      stories: ['spec/app/clock/alarms.md, "Story: Ring, snooze, dismiss, and recover alarms"'],
      world(world) {
        alarmAhead(world, "alarm-run", "Morning run", 60);
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await openClock(capture);
        await page.waitForTimeout(800);
        await shot("one alarm, as the agent holds it");
        alarmAhead(world, "alarm-yoga", "Yoga class", 180);
        await away(page);
        await page.getByText("Yoga class").first().waitFor({ timeout: 30_000 });
        await page.waitForTimeout(800);
        await shot("back to the front: an alarm the agent set meanwhile (apps/agent/src/plugins/clock.ts 'Alarm set for') read in");
        world.clock.failStatus = 503;
        alarmAhead(world, "alarm-dentist", "Call the dentist", 240);
        await away(page);
        await page.waitForTimeout(2_000);
        await shot("back to the front with the agent not answering (503): the alarms kept here, its new one not read");
        await page.reload();
        await page.getByRole("tablist", { name: "Clock sections" }).waitFor({ timeout: 60_000 });
        await page.waitForTimeout(3_000);
        await tab(page, "Alarms");
        await page.getByText("Yoga class").first().waitFor();
        await shot("restarted with the agent still not answering: the alarms Alpha kept");
      },
    },
    {
      id: "home-card",
      requiresLauncher: "Opens Clock from the next alarm card on Home.",
      title: "The next alarm on Home's card, opening Clock",
      stories: ['spec/app/clock/alarms.md, "Story: Manage my alarms"'],
      world(world) {
        alarmAhead(world, "alarm-card", "Pick up the kids", 90, 0b0111110);
      },
      async run(capture) {
        const { page, shot } = capture;
        await page.getByRole("button", { name: /^Clock alarm:/ }).waitFor();
        await shot("Home with the next alarm's card");
        const row = page.getByRole("region", { name: "Your day" });
        const box = await row.boundingBox();
        if (box !== null) {
          await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
          await page.mouse.wheel(600, 0);
          await shot("the row scrolled to the alarm card");
        }
        await page.getByRole("button", { name: /^Clock alarm:/ }).click();
        await page.getByRole("tablist", { name: "Clock sections" }).waitFor();
        await shot("the card opened Clock on Alarms");
      },
    },
  ],
};
