import type { Locator, Page } from "playwright";
import type { FakeEvent } from "../../fakes/calendar.ts";
import type { AreaFlows, Capture, Flow, PhoneWorld } from "../flow.ts";
import { agentOpens, tell } from "./shell.ts";

/** Home's own layer, as a person can reach it. */
const homeOf = (page: Page) => page.locator("[data-alpha-home-layer]:not([inert])");

/** The tile of `id` on Home: `view:Notes`, or `app:` and an installed app's package and activity. */
const tileOf = (page: Page, id: string) => page.locator(`[data-home-tile="${id}"]`);

/** A finger held on `target` long enough for Home to take it as a long press. */
async function hold(page: Page, target: Locator) {
  const box = await target.boundingBox();
  if (box === null) throw new Error("nothing to hold");
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  await page.waitForTimeout(1300);
  await page.mouse.up();
}

/** `target` dragged onto `onto` with the finger down the whole way, with `midway` run while it is still held. */
async function drag(page: Page, target: Locator, onto: Locator, midway: () => Promise<void>) {
  const from = await target.boundingBox();
  const to = await onto.boundingBox();
  if (from === null || to === null) throw new Error("nothing to drag");
  await page.mouse.move(from.x + from.width / 2, from.y + from.height / 2);
  await page.mouse.down();
  await page.mouse.move(from.x + from.width / 2 + 20, from.y + from.height / 2 + 10, { steps: 4 });
  await page.mouse.move(to.x + to.width / 2, to.y + to.height / 2, { steps: 12 });
  await midway();
  await page.mouse.up();
}

/** A finger's touch along `points`, sent as the touchscreen sends it. */
async function touch(page: Page, points: readonly (readonly [number, number])[]) {
  const session = await page.context().newCDPSession(page);
  const [first, ...rest] = points;
  if (first === undefined) return;
  await session.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [{ x: first[0], y: first[1] }] });
  for (const [x, y] of rest) await session.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [{ x, y }] });
  await session.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await session.detach();
}

/** A pull down on bare Home, from below the status band. */
export const pull = (page: Page) => touch(page, [[300, 640], [300, 660], [300, 690], [300, 720], [300, 760]]);

/** The card row scrolled with a finger's wheel until `found` is in sight. */
async function inSight(page: Page, found: Locator) {
  const box = await page.getByRole("region", { name: "Your day" }).boundingBox();
  if (box === null) throw new Error("Home draws no row of cards");
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  for (let step = 0; step < 12; step += 1) {
    const at = await found.boundingBox();
    if (at !== null && at.x >= 0 && at.x + at.width <= box.x + box.width + 1) return;
    await page.mouse.wheel(at !== null && at.x < 0 ? -260 : 260, 0);
    await page.waitForTimeout(300);
  }
}

/** Alpha is the phone's launcher: Android holds its Home role for it. */
function asLauncher(world: PhoneWorld) {
  world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role);
}

/** Home saved with Notes and the phone's Clock and Mail beside Phone and Messages. */
function withInstalledTiles(world: PhoneWorld) {
  localStorage.setItem("alpha.home.tiles", JSON.stringify({ version: 1, tiles: [
    { tag: "Own", view: "Phone" }, { tag: "Own", view: "Messages" }, { tag: "Own", view: "Notes" },
    { tag: "Installed", app: "org.fixture.clock/org.fixture.clock.Main" }, { tag: "Installed", app: "org.fixture.mail/org.fixture.mail.Main" },
  ] }));
  world.launcher.apps.push({ packageName: "org.fixture.weather", activityName: "org.fixture.weather.Main", label: "Weather Forecast and Radar Live" });
}

/** A reminder the agent keeps for today, `minutes` from now, with no alert of its own so that no banner rings over Home. */
function reminderToday(id: string, title: string, minutes: number) {
  const now = Date.now();
  const due = new Date(now + minutes * 60_000);
  const date = `${String(due.getFullYear())}-${String(due.getMonth() + 1).padStart(2, "0")}-${String(due.getDate()).padStart(2, "0")}`;
  return {
    id, listId: "default", title, notes: "", dueDate: date, dueMinute: due.getHours() * 60 + due.getMinutes(), alertMinutes: null,
    recurrence: "none" as const, priority: "none" as const, flagged: false, subtasks: [], completed: false, completedAtMs: null, snoozedUntilMs: null,
    notifiedAtMs: null, agentTaskId: null, revision: 1, createdAtMs: now, updatedAtMs: now,
  };
}

/** The card of Home's row whose name starts with `name`. */
const cardOf = (page: Page, name: RegExp) => page.getByRole("region", { name: "Your day" }).getByRole("button", { name });

/** A train of the agent's calendar from 11:20 tonight to half past two, made from `first`. */
function lateTrain(first: FakeEvent | undefined): FakeEvent {
  if (first === undefined) throw new Error("the agent's calendar holds no event to copy");
  const late = new Date();
  late.setHours(23, 20, 0, 0);
  return { ...first, id: "late-train", externalId: "late-train", title: "Night train to Lyon", startAt: late.toISOString(), endAt: new Date(late.getTime() + 190 * 60_000).toISOString() };
}

/** Alpha started again at 11:57 tonight, on a clock the flow moves. */
async function nearMidnight({ page, home: toHome }: Capture) {
  const late = new Date();
  late.setHours(23, 57, 0, 0);
  await page.clock.install({ time: late });
  await page.reload({ waitUntil: "domcontentloaded" });
  await toHome();
}

/** Ask Alpha's sheet raised over Home from its bar. */
async function raiseAsk(page: Page) {
  await page.getByRole("button", { name: "Open conversation" }).first().click();
  await page.getByRole("textbox", { name: "Message Alpha" }).waitFor();
  await page.waitForTimeout(700);
}

/** `flow`, begun only once Home has drawn Ask Alpha's bar, so that a slow first page is not taken for a missing control. */
const steady = (flow: Flow): Flow => ({
  ...flow,
  async run(capture) {
    if (flow.from !== "launch") await capture.page.getByRole("button", { name: "Open conversation" }).waitFor({ timeout: 240_000 });
    await flow.run(capture);
  },
});

export const home: AreaFlows = {
  area: "home",
  flows: ([
    {
      id: "glance",
      title: "Home at a glance",
      stories: [
        'spec/app/home/index.md, "Story: Start Home"',
        'spec/app/home/index.md, "Story: See the apps on this phone"',
        'spec/app/home/tiles.md, "Story: See what waits in an app"',
        'spec/app/home/cards.md, "Story: See my day at a glance"',
        'spec/app/home/cards.md, "Story: The agenda card"',
        'spec/app/home/cards.md, "Story: The other cards"',
      ],
      async run({ page, shot }) {
        await shot("Home");
        const row = page.getByRole("region", { name: "Your day" });
        const box = await row.boundingBox();
        if (box === null) throw new Error("Home draws no row of cards");
        await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
        for (const label of ["the second card", "the third card", "the fourth card", "the last card"]) {
          await page.mouse.wheel(300, 0);
          await shot(label);
        }
      },
    },
    {
      id: "edit",
      title: "Edit Home: rearrange, remove, add back, Done",
      stories: [
        'spec/app/home/index.md, "Story: Edit Home"',
        'spec/app/home/index.md, "Story: Keep my apps on Home"',
        'spec/app/home/tiles.md, "Story: Keep my apps on Home"',
        'spec/app/home/tiles.md, "Story: See what waits in an app"',
        'spec/app/home/index.md, "Story: Start Home"',
      ],
      async run({ page, shot, home: toHome, press }) {
        await hold(page, tileOf(page, "view:Notes"));
        await page.getByRole("button", { name: "Done" }).waitFor();
        await shot("editing Home, no badges");
        await drag(page, tileOf(page, "view:Notes"), tileOf(page, "view:Phone"), () => shot("dragging Notes over Phone"));
        await shot("Notes moved to the front");
        await page.getByRole("button", { name: "Remove Camera" }).click({ force: true });
        await page.getByRole("button", { name: "Remove Browser" }).click({ force: true });
        await shot("Camera and Browser removed");
        await page.getByRole("button", { name: "Add to Home" }).click();
        const sheet = page.getByRole("dialog", { name: "Add to Home" });
        await sheet.waitFor();
        await shot("Add to Home lists what Home lacks");
        await sheet.getByRole("button", { name: "Camera", exact: true }).click();
        await shot("Camera back at the end, sheet still open");
        await press("back");
        await sheet.waitFor({ state: "hidden" });
        await shot("Back closed the sheet, still editing");
        await page.keyboard.press("Tab");
        await tileOf(page, "view:Messages").focus();
        await page.keyboard.press("ArrowRight");
        await shot("Messages moved with the arrow keys");
        await page.getByRole("button", { name: "Done" }).click();
        await shot("Done: Home as arranged, badges back");
        await page.reload({ waitUntil: "domcontentloaded" });
        await toHome();
        await shot("after a restart Home comes back as arranged");
        await hold(page, tileOf(page, "view:Notes"));
        await page.getByRole("button", { name: "Done" }).waitFor();
        await press("back");
        await page.getByRole("button", { name: "Done" }).waitFor({ state: "hidden" });
        await shot("Back ended editing");
      },
    },
    {
      id: "add-all",
      title: "Add Clock, Reminders, Wallet, Telegram and Slack to Home",
      stories: [
        'spec/app/home/index.md, "Story: Keep my apps on Home"',
        'spec/app/home/index.md, "Story: Edit Home"',
        'spec/app/home/tiles.md, "Story: See what waits in an app"',
      ],
      async run({ page, shot }) {
        await hold(page, tileOf(page, "view:Settings"));
        await page.getByRole("button", { name: "Add to Home" }).click();
        const sheet = page.getByRole("dialog", { name: "Add to Home" });
        await sheet.waitFor();
        await shot("Add to Home: Alpha's apps not on Home");
        for (const app of ["Clock", "Reminders", "Wallet", "Telegram"]) await sheet.getByRole("button", { name: app, exact: true }).click();
        await shot("one app left to add");
        await sheet.getByRole("button", { name: "Slack", exact: true }).click();
        await sheet.waitFor({ state: "hidden" });
        await shot("nothing left: the sheet closed");
        await shot("Add to Home has nothing to offer");
        await page.getByRole("button", { name: "Done" }).click();
        await page.mouse.move(195, 600);
        await page.mouse.wheel(0, 800);
        await shot("Home with every app, Telegram and Slack not connected: no badge");
      },
    },
    {
      id: "save-trouble",
      title: "Home's saved tiles unreadable, then a change not saved",
      stories: [
        'spec/app/home/tiles.md, "Story: Keep my apps on Home"',
        'spec/app/home/index.md, "Story: Keep my apps on Home"',
        'spec/app/home/index.md, "Story: Hear what went wrong where I am"',
        'spec/app/home/index.md, "Story: Start Home"',
        'spec/kit/attempt.md, "Story: Do something outside, once"',
      ],
      phone: () => {
        localStorage.setItem("alpha.home.tiles", "{not a record");
      },
      async run({ page, shot, onPhone }) {
        await shot("unreadable saved Home: defaults, and a notice");
        await onPhone(() => {
          const original = Object.getOwnPropertyDescriptor(Storage.prototype, "setItem")?.value as (this: Storage, key: string, value: string) => void;
          Storage.prototype.setItem = function setItem(this: Storage, key: string, value: string) {
            if (key === "alpha.home.tiles") throw new DOMException("The phone's storage is full", "QuotaExceededError");
            original.call(this, key, value);
          };
        });
        await hold(page, tileOf(page, "view:Notes"));
        await page.getByRole("button", { name: "Done" }).waitFor();
        await page.getByRole("button", { name: "Remove Maps" }).click({ force: true });
        await shot("Maps not saved: put back, told in the edit bar");
        await page.waitForTimeout(2500);
        await shot("edit bar after the notice");
      },
    },
    {
      id: "apps-search",
      title: "Apps: search by name, then open one",
      stories: ['spec/app/home/drawer.md, "Story: Find an installed app by name"'],
      async run({ page, shot, press }) {
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        const drawer = page.getByRole("dialog", { name: "Apps" });
        await drawer.waitFor();
        await shot("Apps");
        const search = drawer.getByRole("searchbox", { name: "Search apps" });
        await search.fill("re");
        await shot("searching re");
        await search.fill("zzz");
        await shot("no app matches");
        await search.fill("wal");
        await drawer.getByRole("button", { name: /Wallet/ }).first().click();
        await drawer.waitFor({ state: "hidden" });
        await shot("Wallet opened from Apps");
        await press("home");
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await drawer.waitFor();
        await shot("Apps again: the search cleared");
      },
    },
    {
      id: "open-own",
      title: "Open Alpha's own apps from their tiles",
      stories: ['spec/app/home/index.md, "Story: Open an app"'],
      async run({ page, shot, press }) {
        for (const app of ["Notes", "Calendar", "Files"]) {
          await page.locator(`[data-home-tile="view:${app}"]`).click();
          await page.waitForTimeout(1000);
          await shot(`${app} opened from its tile`);
          await press("home");
          await homeOf(page).first().waitFor();
        }
      },
    },
    {
      id: "apps-drawer",
      title: "Apps: the phone's apps, a menu, App info, Add to Home",
      stories: [
        'spec/app/home/index.md, "Story: Find an installed app in Apps"',
        'spec/app/home/drawer.md, "Story: Act on an installed app from its menu"',
        'spec/app/home/apps.md, "Story: Know what is installed"',
        'spec/app/home/android.md, "Story: Ask Android one thing at a time"',
      ],
      phone: (world) => {
        world.launcher.apps.push(
          { packageName: "org.fixture.weather", activityName: "org.fixture.weather.Main", label: "Weather Forecast and Radar Live" },
          { packageName: "org.fixture.bank", activityName: "org.fixture.bank.Main", label: "Bank" },
        );
      },
      async run({ page, shot, press }) {
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        const drawer = page.getByRole("dialog", { name: "Apps" });
        await drawer.waitFor();
        await shot("Apps: the phone's apps and Alpha's not on Home");
        const search = drawer.getByRole("searchbox", { name: "Search apps" });
        await search.fill("clo");
        await shot("searching clo");
        await search.fill("org.fixture.mail");
        await shot("found by its package");
        await search.fill("zzz");
        await shot("no app matches");
        await search.fill("");
        await hold(page, drawer.getByRole("button", { name: /^Open Clock org\.fixture\.clock/ }));
        const menu = page.getByRole("menu", { name: "Clock" });
        await menu.waitFor();
        await shot("Clock's menu: Add to Home and App info");
        await menu.getByRole("menuitem", { name: "App info" }).click();
        await shot("App info handed to Android");
        await hold(page, drawer.getByRole("button", { name: /^Open Clock org\.fixture\.clock/ }));
        await page.getByRole("menu", { name: "Clock" }).getByRole("menuitem", { name: "Add to Home" }).click();
        await drawer.waitFor({ state: "hidden" });
        await shot("Clock added to Home");
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await drawer.waitFor();
        await hold(page, drawer.getByRole("button", { name: /^Open Clock org\.fixture\.clock/ }));
        await page.getByRole("menu", { name: "Clock" }).waitFor();
        await shot("Clock's menu says On Home");
        await press("back");
        await shot("Back closed the menu, Apps stays");
        await search.fill("wal");
        await drawer.getByRole("button", { name: /^Open Wallet/ }).click();
        await drawer.waitFor({ state: "hidden" });
        await shot("Wallet opened from Apps");
        await press("home");
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await drawer.waitFor();
        await shot("Apps again: search cleared");
      },
    },
    {
      id: "apps-unreadable",
      title: "Apps could not be read, then Try again",
      stories: [
        'spec/app/home/index.md, "Story: Find an installed app in Apps"',
        'spec/app/home/index.md, "Story: Hear what went wrong where I am"',
        'spec/kit/read.md, "Story: Read from outside"',
      ],
      phone: (world) => {
        world.launcher.unlisted = true;
      },
      async run({ page, shot, onPhone }) {
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        const drawer = page.getByRole("dialog", { name: "Apps" });
        await drawer.getByText("Apps could not be read.").waitFor();
        await shot("Apps could not be read, Try again");
        await drawer.getByRole("button", { name: "Try again" }).click();
        await page.waitForTimeout(1500);
        await shot("Try again: still unreadable");
        await onPhone((world) => {
          world.launcher.unlisted = false;
        });
        await drawer.getByRole("button", { name: "Try again" }).click();
        await drawer.getByRole("button", { name: /^Open Clock org\.fixture\.clock/ }).waitFor();
        await shot("Try again once Android answers: the phone's apps listed");
      },
    },
    {
      id: "apps-empty",
      title: "Apps with nothing to list",
      stories: ['spec/app/home/index.md, "Story: Find an installed app in Apps"'],
      phone: (world) => {
        localStorage.setItem("alpha.home.tiles", JSON.stringify({ version: 1, tiles: ["Phone", "Messages", "Contacts", "Inbox", "Calendar", "Browser", "Camera", "Photos", "Maps", "Notes", "Files", "Workflows", "Settings", "Clock", "Reminders", "Wallet", "Telegram", "Slack"].map((view) => ({ tag: "Own", view })) }));
        world.launcher.apps = [];
      },
      async run({ page, shot }) {
        await shot("every one of Alpha's apps on Home");
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        const drawer = page.getByRole("dialog", { name: "Apps" });
        await drawer.getByText("No apps").waitFor();
        await shot("Apps: No apps");
      },
    },
    {
      id: "installed-tiles",
      title: "The phone's apps on Home: open, refused, gone and back",
      stories: [
        'spec/app/home/index.md, "Story: Open an app"',
        'spec/app/home/index.md, "Story: See the apps on this phone"',
        'spec/app/home/apps.md, "Story: Know what is installed"',
        'spec/app/home/index.md, "Story: Hear what went wrong where I am"',
        'spec/app/home/android.md, "Story: Ask Android one thing at a time"',
      ],
      phone: withInstalledTiles,
      async run({ page, shot, onPhone }) {
        const clock = tileOf(page, "app:org.fixture.clock/org.fixture.clock.Main");
        await clock.waitFor();
        await shot("Home with the phone's Clock and Mail");
        await clock.click();
        await shot("Clock handed to Android, nothing said");
        await onPhone((world) => {
          world.launcher.refusing.set("org.fixture.clock", "disabled");
        });
        await clock.click();
        await page.locator("[data-alpha-toast-region]").filter({ hasText: /Clock/ }).first().waitFor();
        await shot("Android refused: Clock is turned off");
        await onPhone((world) => {
          world.launcher.apps = world.launcher.apps.filter((app) => app.packageName !== "org.fixture.mail");
          world.launcher.changed();
        });
        await tileOf(page, "app:org.fixture.mail/org.fixture.mail.Main").waitFor({ state: "hidden" });
        await shot("Mail uninstalled: its tile leaves Home");
        await onPhone((world) => {
          world.launcher.apps.push({ packageName: "org.fixture.mail", activityName: "org.fixture.mail.Main", label: "Mail" });
          world.launcher.changed();
        });
        await tileOf(page, "app:org.fixture.mail/org.fixture.mail.Main").waitFor();
        await shot("Mail back in its place");
        await onPhone((world) => {
          world.launcher.unlisted = true;
          world.launcher.changed();
        });
        await page.waitForTimeout(1500);
        await shot("apps could not be read: installed tiles leave, and Home says so");
      },
    },
    {
      id: "drawer-notice",
      title: "A refused opening told inside Apps",
      stories: [
        'spec/app/home/index.md, "Story: Hear what went wrong where I am"',
        'spec/app/home/index.md, "Story: Open an app"',
      ],
      phone: (world) => {
        world.launcher.refusing.set("org.fixture.clock", "failed");
      },
      async run({ page, shot, press }) {
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        const drawer = page.getByRole("dialog", { name: "Apps" });
        await drawer.getByRole("button", { name: /^Open Clock org\.fixture\.clock/ }).click();
        await drawer.getByText(/Couldn't open Clock/).waitFor();
        await shot("Couldn't open Clock, said in Apps");
        await press("back");
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await drawer.waitFor();
        await shot("Apps reopened without the old notice");
      },
    },
    {
      id: "pull-down",
      title: "Pull down on Home for Android's notifications",
      stories: [
        'spec/app/home/index.md, "Story: Pull down for notifications"',
        'spec/app/home/android.md, "Story: Ask Android one thing at a time"',
        'spec/app/home/index.md, "Story: Hear what went wrong where I am"',
      ],
      phone: asLauncher,
      async run({ page, shot, onPhone }) {
        await shot("Home as the phone's launcher");
        await pull(page);
        await shot("pulled: Android opened its shade, Alpha says nothing");
        await onPhone((world) => {
          world.launcher.shade = "silent";
        });
        await pull(page);
        await page.waitForTimeout(5600);
        await page.locator("[data-alpha-toast-region]").filter({ hasText: /notifications/ }).first().waitFor();
        await shot("Android did not answer in five seconds");
        await onPhone((world) => {
          world.launcher.shade = "unsupported";
        });
        await page.waitForTimeout(9000);
        await pull(page);
        await page.waitForTimeout(800);
        await shot("Android could not open its shade");
        await onPhone((world) => {
          world.launcher.shade = "opened";
          document.documentElement.setAttribute("data-alpha-locked", "");
        });
        await page.waitForTimeout(9000);
        const asked = await page.evaluate(() => (globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.launcher.shades);
        await pull(page);
        await page.locator("[data-alpha-toast-region]").filter({ hasText: /nlock/ }).first().waitFor();
        const after = await page.evaluate(() => (globalThis as unknown as { alphaCapture: { world: PhoneWorld } }).alphaCapture.world.launcher.shades);
        if (after !== asked) throw new Error("a pull on a locked phone asked Android for its shade");
        await shot("a pull on a locked phone: unlock first, Android not asked");
      },
    },
    {
      id: "open-from-cards",
      title: "Open my day from each card",
      stories: [
        'spec/app/home/cards.md, "Story: Open my day from a card"',
        'spec/app/home/cards.md, "Story: The other cards"',
      ],
      async run({ page, shot, press }) {
        const cards = page.getByRole("region", { name: "Your day" }).getByRole("button");
        const count = await cards.count();
        for (let at = 0; at < count; at += 1) {
          await inSight(page, cards.nth(at));
          await shot(`card ${String(at + 1)} in sight`);
          await cards.nth(at).click();
          await page.waitForTimeout(1000);
          await shot(`card ${String(at + 1)} opened its app`);
          await press("home");
          await homeOf(page).first().waitFor();
          await page.waitForTimeout(600);
        }
      },
    },
    {
      id: "cards-stale",
      title: "The agent's calendar cannot be read",
      stories: [
        'spec/app/home/cards.md, "Story: See my day at a glance"',
        'spec/app/home/cards.md, "Story: The agenda card"',
        'spec/kit/read.md, "Story: Read from outside"',
      ],
      async run({ page, shot, home: toHome }) {
        await page.route("**/api/lifeops/calendar/**", (route) => route.fulfill({ status: 503, body: "{}" }));
        await page.reload({ waitUntil: "domcontentloaded" });
        await toHome();
        await page.waitForTimeout(3000);
        await shot("agent calendar unreadable after a restart: no agenda card");
        await page.unroute("**/api/lifeops/calendar/**");
        await page.reload({ waitUntil: "domcontentloaded" });
        await toHome();
        await page.waitForTimeout(3000);
        await shot("read again: the agenda is back");
      },
    },
    {
      id: "agenda-overdue",
      title: "The agenda leads with an overdue reminder, the next event under it",
      stories: [
        'spec/app/home/cards.md, "Story: The agenda card"',
        'spec/app/home/cards.md, "Story: See my day at a glance"',
        'spec/app/home/cards.md, "Story: Open my day from a card"',
      ],
      world(world) {
        world.reminders.items.push(reminderToday("rem-overdue", "Call the dentist", -45), reminderToday("rem-later", "Buy stamps", 240));
        world.reminders.version = 1;
      },
      async run({ page, shot, press }) {
        const card = cardOf(page, /^Open overdue reminder:/);
        await card.waitFor({ timeout: 30_000 });
        await shot("the agenda: overdue reminder, and Next under it");
        await card.click();
        await page.waitForTimeout(1500);
        await shot("the overdue reminder's card opened Calendar");
        await press("home");
        await homeOf(page).first().waitFor();
      },
    },
    {
      id: "agenda-overdue-behind",
      title: "An overdue reminder leads while the agent's calendar cannot be read",
      stories: ['spec/app/home/cards.md, "Story: The agenda card"'],
      world(world) {
        world.reminders.items.push(reminderToday("rem-overdue", "Call the dentist", -45));
        world.reminders.version = 1;
      },
      async run(capture) {
        const { page, shot } = capture;
        await page.route("**/api/lifeops/calendar/**", (route) => route.abort("connectionreset"));
        await page.reload({ waitUntil: "domcontentloaded" });
        await capture.home();
        await cardOf(page, /^Open overdue reminder:/).waitFor({ timeout: 30_000 });
        await page.waitForTimeout(4000);
        await shot("the agent's calendar could not be read: the overdue reminder's card has no mark");
      },
    },
    {
      id: "agenda-reminder",
      title: "A reminder not yet due leads the agenda, and the same while the agent's calendar cannot be read",
      stories: ['spec/app/home/cards.md, "Story: The agenda card"'],
      world(world) {
        world.calendar.events.splice(0);
        world.reminders.items.push(reminderToday("rem-later", "Buy stamps", 60));
        world.reminders.version = 1;
      },
      async run(capture) {
        const { page, shot } = capture;
        const card = cardOf(page, /Buy stamps/);
        await card.waitFor({ timeout: 30_000 });
        await shot("a reminder not yet due leads: its day, Reminder beside it");
        await page.route("**/api/lifeops/calendar/**", (route) => route.abort("connectionreset"));
        await page.reload({ waitUntil: "domcontentloaded" });
        await capture.home();
        await card.waitFor({ timeout: 30_000 });
        await page.waitForTimeout(4000);
        await shot("the agent's calendar could not be read: the reminder marked");
      },
    },
    {
      id: "agenda-google-unread",
      title: "Google cannot be reached for a moment and the agent's own calendar is empty: the agenda forgets what it read (the agent answers unavailable, plugin-calendar routes.vibe:104 and host.vibe:163)",
      stories: ['spec/app/home/cards.md, "Story: See my day at a glance"', 'spec/app/home/cards.md, "Story: The agenda card"'],
      async run(capture) {
        const { page, shot, world } = capture;
        world.calendar.events.splice(0, world.calendar.events.length, { ...lateTrain(world.calendar.events[0]), provider: "google" });
        await nearMidnight(capture);
        await cardOf(page, /^Open calendar event: Night train/).waitFor({ timeout: 60_000 });
        await shot("11:57 PM: the train on Google's calendar leads");
        world.calendar.feedState = "unavailable";
        world.calendar.events.splice(0);
        await page.clock.fastForward("04:00");
        await cardOf(page, /^Open calendar event: Night train/).waitFor({ state: "hidden", timeout: 30_000 });
        await page.waitForTimeout(1500);
        await shot("past midnight, Google unreachable: the train still running is gone from the agenda");
      },
    },
    {
      id: "missed-twice",
      title: "Two new missed calls from one number",
      stories: ['spec/app/home/cards.md, "Story: The other cards"'],
      phone: (world) => {
        const [first] = world.telephony.calls;
        if (first !== undefined) world.telephony.calls.push({ ...first, id: 91, date: first.date - 9 * 60_000 });
      },
      async run({ page, shot }) {
        const card = cardOf(page, /^Open Phone/).first();
        await card.waitFor({ timeout: 30_000 });
        await inSight(page, card);
        await shot("the Phone card: one number's two missed calls as one row, Missed · 2");
      },
    },
    {
      id: "apps-profiles",
      title: "Apps of a work and a private profile in the drawer",
      stories: ['spec/app/home/index.md, "Story: Find an installed app in Apps"'],
      phone: (world) => {
        const [clock] = world.launcher.apps;
        if (clock === undefined) return;
        world.launcher.apps.push({ ...clock, user: "10", profile: "work" },
          { packageName: "org.fixture.sheets", activityName: "org.fixture.sheets.Main", label: "Sheets", user: "10", profile: "work" },
          { packageName: "org.fixture.diary", activityName: "org.fixture.diary.Main", label: "Diary", user: "11", profile: "private", locked: true });
      },
      async run({ page, shot, onPhone }) {
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        const drawer = page.getByRole("dialog", { name: "Apps" });
        await drawer.getByRole("button", { name: /Diary/ }).waitFor();
        await shot("a work profile's apps named Work, a locked private space's Private, locked");
        await onPhone((world) => {
          world.launcher.apps.push({ packageName: "org.fixture.sheets", activityName: "org.fixture.sheets.Main", label: "Sheets", user: "12", profile: "work" });
          world.launcher.changed();
        });
        await drawer.getByRole("button", { name: /Sheets.*profile 12/ }).waitFor();
        await shot("the same app in two work profiles, told apart by its profile");
      },
    },
    {
      id: "apps-add-unsaved",
      title: "Add to Home from an app's menu, and the phone's storage full",
      stories: ['spec/app/home/index.md, "Story: Find an installed app in Apps"', 'spec/app/home/index.md, "Story: Hear what went wrong where I am"'],
      async run({ page, shot, onPhone }) {
        await onPhone(() => {
          const original = Object.getOwnPropertyDescriptor(Storage.prototype, "setItem")?.value as (this: Storage, key: string, value: string) => void;
          Storage.prototype.setItem = function setItem(this: Storage, key: string, value: string) {
            if (key === "alpha.home.tiles") throw new DOMException("The phone's storage is full", "QuotaExceededError");
            original.call(this, key, value);
          };
        });
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        const drawer = page.getByRole("dialog", { name: "Apps" });
        const clock = drawer.getByRole("button", { name: /^Open Clock org\.fixture\.clock/ });
        await hold(page, clock);
        await page.getByRole("menu", { name: "Clock" }).getByRole("menuitem", { name: "Add to Home" }).click();
        await page.waitForTimeout(800);
        await shot("Add to Home could not be saved: Apps closed, and told over Home");
        await page.waitForTimeout(1000);
        if (!(await drawer.isVisible())) await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await hold(page, clock);
        await page.getByRole("menu", { name: "Clock" }).waitFor();
        await shot("Clock's menu still offers Add to Home: it is not on Home");
      },
    },
    {
      id: "agenda-midnight",
      title: "Past midnight the agenda is kept, marked not up to date, then read again",
      stories: [
        'spec/app/home/cards.md, "Story: See my day at a glance"',
        'spec/app/home/cards.md, "Story: The agenda card"',
        'spec/app/home/cards.md, "Story: Open my day from a card"',
        'spec/kit/read.md, "Story: Read from outside"',
      ],
      world(world) {
        const late = new Date();
        late.setHours(23, 0, 0, 0);
        const first = world.calendar.events[0];
        if (first === undefined) throw new Error("the agent's calendar holds no event to copy");
        world.calendar.events.push({ ...first, id: "late-train", externalId: "late-train", title: "Night train to Lyon", startAt: late.toISOString(), endAt: new Date(late.getTime() + 2.5 * 3_600_000).toISOString() });
      },
      async run(capture) {
        const { page, shot, world, press } = capture;
        const late = new Date();
        late.setHours(23, 57, 0, 0);
        await page.clock.install({ time: late });
        await page.reload({ waitUntil: "domcontentloaded" });
        await capture.home();
        const card = cardOf(page, /^Open calendar event: Night train/);
        await card.waitFor({ timeout: 60_000 });
        await shot("11:57 PM: the night train, read tonight");
        world.calendar.silent = true;
        await page.clock.fastForward("04:00");
        await page.getByText(/^Not updated since/).first().waitFor({ timeout: 20_000 });
        await shot("past midnight, the new read unanswered: Not updated since");
        await page.clock.fastForward("01:00");
        await page.getByText("Open Calendar to retry").first().waitFor({ timeout: 30_000 });
        await shot("the read ran out: Open Calendar to retry");
        world.calendar.silent = false;
        await card.click();
        await page.waitForTimeout(2000);
        await shot("the card opened Calendar and asked again");
        await press("home");
        await homeOf(page).first().waitFor();
        await page.waitForTimeout(2000);
        await shot("read again: the agenda up to date");
      },
    },
    {
      id: "brief-and-mail",
      title: "The brief card, and a mail card not up to date",
      stories: [
        'spec/app/home/cards.md, "Story: The other cards"',
        'spec/app/home/cards.md, "Story: Open my day from a card"',
      ],
      phone: (world) => {
        const at = (hours: number) => new Date(Date.now() - hours * 3_600_000).toISOString();
        const row = (cursor: number, status: string, output: string, hours: number) => ({ cursor, runId: `run-${String(cursor)}`, workflowId: "workflow", workflowVersionId: "version", templateVersion: "template",
          scheduledAt: at(hours), startedAt: at(hours), completedAt: at(hours), source: {}, status, output, error: null });
        (world.workflows as unknown as { nativeDigests: unknown }).nativeDigests = {
          snapshot: { rows: [row(1, "finished", "Good morning. Today: the 1:1 with Maya at 10:00 and the design review at 3:00 PM.", 2)], backgroundEnabled: false, noticesAllowed: false, lease: "native-digest-lease", support: "nativeScheduled" },
          incoming: undefined,
          manualLeases: [],
        };
      },
      async run(capture) {
        const { page, shot, press, open } = capture;
        const brief = cardOf(page, /^Open Latest brief|^Latest brief/).or(page.getByRole("region", { name: "Your day" }).getByRole("button").filter({ hasText: /^Latest brief/ })).first();
        await brief.waitFor({ timeout: 30_000 });
        await inSight(page, brief);
        await shot("the brief card: the brief that ran");
        await brief.click();
        await page.waitForTimeout(1500);
        await shot("the brief card opened Workflows");
        await press("home");
        await open("Inbox");
        await page.waitForTimeout(2500);
        await page.route((url) => url.pathname.includes("/gmail/"), (route) => route.fulfill({ status: 503, body: "{}" }));
        await page.getByRole("button", { name: "Refresh", exact: true }).first().click();
        await page.waitForTimeout(2500);
        await shot("Refresh could not read the mail again");
        await press("home");
        await homeOf(page).first().waitFor();
        const mail = page.getByRole("region", { name: "Your day" }).getByRole("button").filter({ hasText: /unread/ }).first();
        await inSight(page, mail);
        await page.waitForTimeout(800);
        await shot("the mail card: not up to date, open to retry");
      },
    },
    {
      id: "landscape",
      title: "A landscape phone: Home beside the Ask sheet",
      viewport: { width: 844, height: 390 },
      stories: [
        'spec/app/home/index.md, "Story: Open an app"',
        'spec/app/home/index.md, "Story: Edit Home"',
        'spec/app/home/index.md, "Story: Find an installed app in Apps"',
        'spec/app/home/cards.md, "Story: Open my day from a card"',
        'spec/app/shell/index.md, "Story: Move between Home and the apps"',
        'spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"',
      ],
      phone: (world) => {
        localStorage.setItem("alpha.home.tiles", JSON.stringify({ version: 1, tiles: [
          { tag: "Installed", app: "org.fixture.clock/org.fixture.clock.Main" }, { tag: "Own", view: "Notes" }, { tag: "Own", view: "Workflows" },
          { tag: "Own", view: "Phone" }, { tag: "Own", view: "Messages" }, { tag: "Own", view: "Settings" },
        ] }));
        world.launcher.apps.push({ packageName: "org.fixture.weather", activityName: "org.fixture.weather.Main", label: "Weather" });
      },
      async run({ page, shot, press }) {
        await shot("Home on a landscape phone");
        await raiseAsk(page);
        await shot("the Ask sheet beside Home");
        await hold(page, tileOf(page, "view:Notes"));
        await page.getByRole("button", { name: "Done" }).waitFor();
        await shot("a long press beside the quiet Ask sheet: editing");
        await page.getByRole("button", { name: "Add to Home" }).click();
        const sheet = page.getByRole("dialog", { name: "Add to Home" });
        await sheet.waitFor();
        await shot("Add to Home beside Ask: Ask Alpha still usable");
        await page.getByRole("textbox", { name: "Message Alpha" }).click();
        await sheet.waitFor({ state: "hidden" });
        await page.getByRole("button", { name: "Done" }).waitFor({ state: "hidden" });
        await shot("a press on Ask Alpha closed the sheet; the edit waits underneath");
        await press("back");
        await press("back");
        await page.waitForTimeout(600);
        await raiseAsk(page);
        await tileOf(page, "app:org.fixture.clock/org.fixture.clock.Main").click();
        await page.waitForTimeout(800);
        await shot("Clock handed to Android beside Ask: Ask stays");
        await tileOf(page, "view:Notes").click();
        await page.getByRole("heading", { name: "Notes", level: 1 }).waitFor();
        await page.waitForTimeout(800);
        await shot("Notes opened beside Ask: Ask Alpha lowered to rest");
        await press("home");
        await homeOf(page).first().waitFor();
        await raiseAsk(page);
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        const drawer = page.getByRole("dialog", { name: "Apps" });
        await drawer.waitFor();
        await shot("Apps beside the Ask sheet");
        await drawer.getByRole("button", { name: "Close apps" }).click();
        await drawer.waitFor({ state: "hidden" });
        await shot("Apps closed: Ask still open");
        const flows = page.getByRole("region", { name: "Your day" }).getByRole("button").filter({ hasText: /Monthly statement|workflow/i }).first();
        await inSight(page, flows);
        await shot("the Workflows card beside the Ask sheet");
        await flows.click();
        await page.waitForTimeout(1500);
        await shot("the card opened Workflows from beside Ask");
      },
    },
    {
      id: "edit-ends",
      title: "Ask Alpha keeps the edit; Android's Ask Alpha and an app end it",
      stories: ['spec/app/home/index.md, "Story: Edit Home"'],
      phone: (world) => {
        world.settings.textAsk = { ticket: 0, canReturn: true, returned: [] };
      },
      async run(capture) {
        const { page, shot, press, onPhone } = capture;
        const done = page.getByRole("button", { name: "Done" });
        const edit = async () => {
          await hold(page, tileOf(page, "view:Notes"));
          await done.waitFor();
        };
        await edit();
        await shot("editing Home: no Apps tile, so Apps cannot open over the edit");
        await raiseAsk(page);
        await shot("Ask Alpha raised over the edit, its controls covered");
        await press("back");
        await done.waitFor();
        await shot("Back lowered Ask Alpha: still editing");
        await onPhone((world) => {
          if (world.settings.textAsk) world.settings.textAsk.ticket = 10;
          window.dispatchEvent(new CustomEvent("alpha-text-ask", { detail: {} }));
        });
        await page.getByRole("button", { name: "Close Ask Alpha" }).waitFor();
        await page.waitForTimeout(600);
        await shot("Android's Ask Alpha over Home");
        await page.getByRole("button", { name: "Close Ask Alpha" }).click();
        await page.getByRole("button", { name: "Close Ask Alpha" }).waitFor({ state: "hidden" });
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).waitFor();
        await page.waitForTimeout(600);
        await shot("closed: editing has ended, the badges and the Apps tile back");
        await edit();
        agentOpens(capture, "Calendar", "Opening Calendar.");
        await tell(page, "Open my calendar");
        await shot("the agent opened Calendar over the edit");
        await press("home");
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).waitFor();
        await page.waitForTimeout(600);
        await shot("Home again: the app opened ended the edit");
      },
    },
    ...([
      { id: "agenda-access-off", title: "Calendar access off: the agenda leaves nothing of the phone's calendar behind", off: "phone", left: "past midnight, Android's calendar access off: nothing of the phone's calendar left, the agent's leads" },
      { id: "agenda-no-account", title: "Google disconnected: the agenda leaves nothing of it behind (the agent's read is then complete over its own calendar, plugin-calendar host.vibe:173)", off: "agent", left: "past midnight, Google disconnected: nothing of it left, the phone's event leads" },
    ] as const).map(({ id, title, off, left }): Flow => ({
      id,
      title,
      stories: ['spec/app/home/cards.md, "Story: See my day at a glance"', 'spec/app/home/cards.md, "Story: The agenda card"'],
      phone: off === "phone" ? (world) => {
        const begin = new Date().setHours(23, 10, 0, 0);
        world.calendar.granted = true;
        world.calendar.phoneEvents.push({ id: "p1", calendarId: "local", title: "Late film at the Roxy", begin, end: begin + 2.5 * 3_600_000, allDay: false, recurring: false });
      } : (world) => {
        const begin = new Date().setHours(23, 40, 0, 0);
        world.calendar.granted = true;
        world.calendar.phoneEvents.push({ id: "p1", calendarId: "local", title: "Late film at the Roxy", begin, end: begin + 2.5 * 3_600_000, allDay: false, recurring: false });
      },
      async run(capture) {
        const { page, shot, world, onPhone } = capture;
        const train = lateTrain(world.calendar.events[0]);
        world.calendar.events.splice(0, world.calendar.events.length, off === "phone" ? train : { ...train, provider: "google" });
        await nearMidnight(capture);
        const agent = cardOf(page, /^Open calendar event: Night train/);
        const phone = cardOf(page, /^Open calendar event: Late film/);
        const [before, after] = off === "phone" ? [phone, agent] : [agent, phone];
        await before.waitFor({ timeout: 60_000 });
        await shot(off === "phone" ? "11:57 PM: both calendars read, the phone's film leads" : "11:57 PM: both calendars read, the agent's train leads");
        if (off === "phone") await onPhone((phoneWorld) => { phoneWorld.calendar.granted = false; });
        else world.calendar.events.splice(0);
        await page.clock.fastForward("04:00");
        await after.waitFor({ timeout: 30_000 });
        await page.waitForTimeout(1500);
        await shot(left);
      },
    })),
    {
      id: "agenda-marks",
      title: "The agenda marked not up to date, said in full beside an all-day event",
      stories: [
        'spec/app/home/cards.md, "Story: See my day at a glance"',
        'spec/app/home/cards.md, "Story: The agenda card"',
      ],
      world(world) {
        const day = (off: number) => {
          const at = new Date(Date.now() + off * 86_400_000);
          return `${String(at.getFullYear())}-${String(at.getMonth() + 1).padStart(2, "0")}-${String(at.getDate()).padStart(2, "0")}T00:00:00.000Z`;
        };
        const first = world.calendar.events[0];
        if (first === undefined) throw new Error("the agent's calendar holds no event to copy");
        world.calendar.events.splice(0, world.calendar.events.length, { ...first, id: "fair", externalId: "fair", title: "Harvest fair", isAllDay: true, startAt: day(0), endAt: day(2) });
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await nearMidnight(capture);
        const card = cardOf(page, /^Open calendar event: Harvest fair/);
        await card.waitFor({ timeout: 60_000 });
        await shot("11:57 PM: an all-day event, read today");
        world.calendar.silent = true;
        await page.clock.fastForward("04:00");
        await page.getByText(/^Not updated since/).first().waitFor({ timeout: 20_000 });
        await shot("past midnight, the new read unanswered: Not updated since, in full");
        await page.clock.fastForward("01:00");
        await page.getByText("Open Calendar to retry").first().waitFor({ timeout: 30_000 });
        await shot("the read ran out: Open Calendar to retry, in full");
      },
    },
    {
      id: "agenda-moves-on",
      title: "An event ends and the agenda moves on to the next",
      stories: ['spec/app/home/cards.md, "Story: The agenda card"', 'spec/app/home/cards.md, "Story: See my day at a glance"'],
      world(world) {
        const first = world.calendar.events[0];
        if (first === undefined) throw new Error("the agent's calendar holds no event to copy");
        const at = (minutes: number) => new Date(Date.now() + minutes * 60_000).toISOString();
        world.calendar.events.splice(0, world.calendar.events.length,
          { ...first, id: "now", externalId: "now", title: "Design review", startAt: at(-20), endAt: at(20) },
          { ...first, id: "next", externalId: "next", title: "Call with Jordan", startAt: at(45), endAt: at(75) });
      },
      async run(capture) {
        const { page, shot } = capture;
        await page.clock.install();
        await page.reload({ waitUntil: "domcontentloaded" });
        await capture.home();
        await cardOf(page, /^Open calendar event: Design review/).waitFor({ timeout: 60_000 });
        await shot("Design review, under way");
        await page.clock.fastForward("22:00");
        await cardOf(page, /^Open calendar event: Call with Jordan/).waitFor({ timeout: 30_000 });
        await shot("twenty-two minutes on: it ended, the next event leads");
      },
    },
    {
      id: "agenda-left-off",
      title: "The agenda leaves off a completed reminder and a hidden calendar's events",
      stories: ['spec/app/home/cards.md, "Story: The agenda card"'],
      world(world) {
        world.reminders.items.push(reminderToday("rem-dentist", "Call the dentist", -45), reminderToday("rem-stamps", "Buy stamps", -20));
        world.reminders.version = 1;
      },
      phone: (world) => {
        const begin = Date.now() - 20 * 60_000;
        world.calendar.granted = true;
        world.calendar.phoneEvents.push({ id: "p1", calendarId: "local", title: "Piano lesson", begin, end: begin + 90 * 60_000, allDay: false, recurring: false });
      },
      async run(capture) {
        const { page, shot, press, open } = capture;
        const overdue = cardOf(page, /^Open overdue reminder:/);
        await overdue.waitFor({ timeout: 30_000 });
        await shot("two overdue reminders, and what comes next under the first");
        for (const [title, label] of [["Call the dentist", "one completed: the other leads alone"], ["Buy stamps", "both completed: neither is on the card, the event under way leads"]] as const) {
          await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
          await page.getByRole("dialog", { name: "Apps" }).getByRole("button", { name: /Reminders/ }).first().click();
          const complete = page.getByRole("button", { name: `Complete ${title}` }).or(page.getByRole("checkbox", { name: `Complete ${title}` })).first();
          const overdueView = page.getByRole("button", { name: /Overdue$/ }).first();
          await overdueView.or(complete).first().waitFor();
          if (await overdueView.isVisible()) await overdueView.click();
          await complete.click();
          await page.waitForTimeout(1500);
          await press("home");
          await homeOf(page).first().waitFor();
          await page.waitForTimeout(1200);
          await shot(label);
        }
        await page.setViewportSize({ width: 1024, height: 768 });
        await page.waitForTimeout(1500);
        await open("Calendar");
        await page.waitForTimeout(1500);
        await page.getByRole("button", { name: /^Choose date/ }).first().click();
        const calendars = page.getByRole("dialog", { name: "Calendars" });
        await page.getByRole("button", { name: "Calendars", exact: true }).first().click();
        await calendars.waitFor();
        await shot("Calendar's Calendars: the phone's and the agent's, shown");
        const switches = calendars.getByRole("switch");
        await calendars.getByRole("switch", { name: /Phone/ }).or(switches.last()).first().click();
        await page.waitForTimeout(600);
        await shot("the phone's calendar hidden");
        await press("home");
        await page.setViewportSize({ width: 390, height: 844 });
        await homeOf(page).first().waitFor();
        await page.waitForTimeout(1500);
        await shot("Home: the hidden calendar's event is left off the agenda");
      },
    },
    {
      id: "cards-marked",
      title: "Workflows stale and partly unavailable; mail updating; a brief whose run failed",
      stories: ['spec/app/home/cards.md, "Story: The other cards"'],
      phone: (world) => {
        const at = new Date(Date.now() - 2 * 3_600_000).toISOString();
        (world.workflows as unknown as { nativeDigests: unknown }).nativeDigests = {
          snapshot: { rows: [{ cursor: 1, runId: "run-1", workflowId: "workflow", workflowVersionId: "version", templateVersion: "template", scheduledAt: at, startedAt: at, completedAt: at, source: {}, status: "failed", output: "The morning brief could not run: the calendar did not answer.", error: null }], backgroundEnabled: false, noticesAllowed: false, lease: "native-digest-lease", support: "nativeScheduled" },
          incoming: undefined,
          manualLeases: [],
        };
      },
      async run(capture) {
        const { page, shot, press, open, world } = capture;
        const row = page.getByRole("region", { name: "Your day" });
        const brief = row.getByRole("button").filter({ hasText: /^Latest brief/ }).first();
        await brief.waitFor({ timeout: 30_000 });
        await inSight(page, brief);
        await shot("the brief card: its run failed");
        const there = async () => {
          await open("Files");
          await page.waitForTimeout(800);
          await press("home");
          await homeOf(page).first().waitFor();
          await page.waitForTimeout(2500);
        };
        const flows = row.getByRole("button").filter({ hasText: /Desk check/ }).first();
        await inSight(page, flows);
        await shot("the Workflows card, up to date");
        world.workflows.failingPrompts = true;
        world.workflows.created.push({ ...world.workflows.statement, id: "water-plants", versionId: "water-plants-v1", name: "Water the plants", active: true });
        await there();
        const partly = row.getByRole("button").filter({ hasText: "Some unavailable" }).first();
        await partly.waitFor({ timeout: 15_000 });
        await inSight(page, partly);
        await shot("only its prompts could not be read: Some unavailable");
        await page.route((url) => /\/agent\/api\/(workflow\/(workflows|removed-workflows)|triggers|scheduled-tasks)$/.test(url.pathname), (route) => route.fulfill({ status: 503, json: {} }));
        await there();
        const stale = row.getByRole("button").filter({ hasText: "Stale" }).first();
        await stale.waitFor({ timeout: 15_000 });
        await inSight(page, stale);
        await shot("nothing could be read again: Stale, with what was read");
        let release: () => void = () => undefined;
        const gate = new Promise<void>((done) => { release = done; });
        await page.route("**/gmail/search**", async (route) => {
          await gate;
          await route.continue().catch(() => undefined);
        });
        await open("Inbox");
        await page.waitForTimeout(1500);
        await page.getByRole("button", { name: "Refresh", exact: true }).first().click();
        await page.waitForTimeout(800);
        await press("home");
        await homeOf(page).first().waitFor();
        const mail = row.getByRole("button", { name: /^Open Inbox/ }).first();
        await inSight(page, mail);
        await shot("the mail card while Inbox reads its page: Updating email");
        release();
        await page.waitForTimeout(2500);
        await shot("read: which account, and when");
      },
    },
    {
      id: "cards-more",
      title: "More than a card lists: mail past Inbox's page, and workflows past two",
      stories: ['spec/app/home/cards.md, "Story: The other cards"'],
      world(world) {
        const first = world.inbox.mail[0];
        if (first === undefined) throw new Error("the inbox holds no mail to copy");
        for (let at = 0; at < 60; at += 1) world.inbox.mail.push({ ...first, card: { ...first.card, id: `older-${String(at)}`, threadId: `older-${String(at)}`, subject: `Weekly digest ${String(at + 1)}` } });
        for (const name of ["Water the plants", "Receipts to Files", "Evening recap"]) world.workflows.created.push({ ...world.workflows.statement, id: name, versionId: `${name}-v1`, name, active: true });
      },
      async run({ page, shot }) {
        const row = page.getByRole("region", { name: "Your day" });
        const mail = row.getByRole("button", { name: /^Open Inbox/ }).first();
        await mail.waitFor({ timeout: 30_000 });
        await page.waitForTimeout(1500);
        await inSight(page, mail);
        await shot("unread past the page: a count and more, Recent email");
        const flows = row.getByRole("button").filter({ hasText: /\+\d+ more/ }).first();
        await inSight(page, flows);
        await shot("the first two enabled workflows, and how many more");
      },
    },
    {
      id: "landscape-cards",
      title: "The brief and mail cards beside the landscape Ask sheet",
      viewport: { width: 844, height: 390 },
      stories: ['spec/app/home/cards.md, "Story: Open my day from a card"'],
      phone: (world) => {
        const at = new Date(Date.now() - 2 * 3_600_000).toISOString();
        (world.workflows as unknown as { nativeDigests: unknown }).nativeDigests = {
          snapshot: { rows: [{ cursor: 1, runId: "run-1", workflowId: "workflow", workflowVersionId: "version", templateVersion: "template", scheduledAt: at, startedAt: at, completedAt: at, source: {}, status: "finished", output: "Good morning. Today: the 1:1 with Maya at 10:00.", error: null }], backgroundEnabled: false, noticesAllowed: false, lease: "native-digest-lease", support: "nativeScheduled" },
          incoming: undefined,
          manualLeases: [],
        };
      },
      async run({ page, shot, press }) {
        const row = page.getByRole("region", { name: "Your day" });
        const cards = [
          [row.getByRole("button").filter({ hasText: /^Latest brief/ }).first(), "brief", "Workflows"],
          [row.getByRole("button", { name: /^Open Inbox/ }).first(), "mail", "Inbox"],
        ] as const;
        for (const [card, name, app] of cards) {
          await raiseAsk(page);
          await card.waitFor({ timeout: 30_000 });
          await inSight(page, card);
          await shot(`the ${name} card beside the Ask sheet`);
          await card.click();
          await page.waitForTimeout(1500);
          await shot(`it opened ${app}, with Ask Alpha at rest`);
          await press("home");
          await homeOf(page).first().waitFor();
          await page.waitForTimeout(600);
        }
        await raiseAsk(page);
        const agenda = row.getByRole("button", { name: /^Open calendar event/ }).first();
        await inSight(page, agenda);
        await agenda.click({ force: true, timeout: 5000 }).catch(() => undefined);
        await page.waitForTimeout(800);
        await shot("the agenda tapped beside the Ask sheet: it stays put, only Workflows, the brief and mail open from there");
      },
    },
    {
      id: "apps-reading",
      title: "Apps while Android is still listing the phone's apps",
      stories: [
        'spec/app/home/index.md, "Story: Find an installed app in Apps"',
        'spec/kit/read.md, "Story: Read from outside"',
      ],
      phone: () => {
        const page = globalThis as unknown as { Capacitor: object; captureHolds: boolean; captureHeld: (() => void)[] };
        type Native = (plugin: string, method: string, options: unknown) => Promise<unknown>;
        let native: Native | undefined;
        page.captureHolds = true;
        page.captureHeld = [];
        Object.defineProperty(page.Capacitor, "nativePromise", {
          configurable: true,
          get: () => native && (async (plugin: string, method: string, options: unknown) => {
            if (plugin === "ElizaSystem" && method === "listLauncherApps" && page.captureHolds) await new Promise<void>((done) => page.captureHeld.push(done));
            return native?.(plugin, method, options);
          }),
          set: (given: Native) => { native = given; },
        });
      },
      async run({ page, shot, onPhone }) {
        const drawer = page.getByRole("dialog", { name: "Apps" });
        const answer = () => onPhone(() => {
          const held = globalThis as unknown as { captureHolds: boolean; captureHeld: (() => void)[] };
          held.captureHolds = false;
          for (const done of held.captureHeld.splice(0)) done();
        });
        await homeOf(page).getByRole("button", { name: "Apps", exact: true }).click();
        await drawer.waitFor();
        await page.waitForTimeout(1500);
        const busy = await drawer.locator("[aria-busy=true]").count();
        await shot(`Android has not listed the apps yet (${String(busy)} busy): only Alpha's own, and no word that it is reading`);
        await drawer.getByRole("searchbox", { name: "Search apps" }).fill("clo");
        await shot("searching while it reads");
        await drawer.getByRole("searchbox", { name: "Search apps" }).fill("");
        await answer();
        await drawer.getByRole("button", { name: /^Open Clock org\.fixture\.clock/ }).waitFor();
        await shot("Android answered: the phone's apps listed");
        await onPhone((world) => {
          (globalThis as unknown as { captureHolds: boolean }).captureHolds = true;
          world.launcher.apps.push({ packageName: "org.fixture.bank", activityName: "org.fixture.bank.Main", label: "Bank" });
          world.launcher.changed();
        });
        await page.waitForTimeout(1500);
        await shot("read again: the last list stays until Android answers");
        await answer();
        await drawer.getByRole("button", { name: /^Open Bank/ }).waitFor();
        await shot("answered: Bank listed");
      },
    },
    {
      id: "empty-home",
      title: "An app gone across a restart, and a Home with no tiles",
      stories: [
        'spec/app/home/tiles.md, "Story: Keep my apps on Home"',
        'spec/app/home/index.md, "Story: Keep my apps on Home"',
      ],
      phone: (world) => {
        if (localStorage.getItem("alpha.home.tiles") === null) {
          localStorage.setItem("alpha.home.tiles", JSON.stringify({ version: 1, tiles: [
            { tag: "Own", view: "Phone" }, { tag: "Own", view: "Messages" }, { tag: "Installed", app: "org.fixture.mail/org.fixture.mail.Main" },
            { tag: "Own", view: "Notes" }, { tag: "Installed", app: "org.fixture.clock/org.fixture.clock.Main" },
          ] }));
        }
        if (localStorage.getItem("capture.mail-gone") !== null) world.launcher.apps = world.launcher.apps.filter((app) => app.packageName !== "org.fixture.mail");
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const mail = tileOf(page, "app:org.fixture.mail/org.fixture.mail.Main");
        await mail.waitFor();
        await shot("Home with the phone's Mail between Messages and Notes");
        await onPhone((world) => {
          localStorage.setItem("capture.mail-gone", "1");
          world.launcher.apps = world.launcher.apps.filter((app) => app.packageName !== "org.fixture.mail");
          world.launcher.changed();
        });
        await mail.waitFor({ state: "hidden" });
        await page.reload({ waitUntil: "domcontentloaded" });
        await capture.home();
        await page.waitForTimeout(1500);
        await shot("after a restart Mail is still gone");
        await onPhone((world) => {
          localStorage.removeItem("capture.mail-gone");
          world.launcher.apps.push({ packageName: "org.fixture.mail", activityName: "org.fixture.mail.Main", label: "Mail" });
          world.launcher.changed();
        });
        await mail.waitFor();
        await shot("Mail back after the restart, in the place it kept");
        await hold(page, tileOf(page, "view:Notes"));
        await page.getByRole("button", { name: "Done" }).waitFor();
        const remove = page.getByRole("button", { name: /^Remove / });
        for (let step = 0; step < 30 && (await remove.count()) > 0; step += 1) await remove.first().click({ force: true });
        await shot("every tile removed while editing");
        await page.getByRole("button", { name: "Done" }).click();
        await page.waitForTimeout(800);
        await shot("Done: a Home with no tiles but Apps");
        await page.reload({ waitUntil: "domcontentloaded" });
        await capture.home();
        await page.waitForTimeout(1500);
        await shot("after a restart Home is still empty");
      },
    },
    {
      id: "no-cards",
      title: "A quiet day: no events, nothing waiting",
      stories: [
        'spec/app/home/cards.md, "Story: See my day at a glance"',
        'spec/app/home/cards.md, "Story: The other cards"',
        'spec/app/home/tiles.md, "Story: See what waits in an app"',
      ],
      world(world) {
        world.calendar.events.splice(0);
        world.inbox.google = undefined;
        world.workflows.prompts.clear();
        world.workflows.tasks.splice(0);
      },
      phone: (world) => {
        world.calendar.events.splice(0);
        world.telephony.calls = [];
        world.telephony.texts = [];
        world.telephony.voicemails = [];
      },
      async run({ shot }) {
        await shot("Home with no cards and no badges");
      },
    },
    {
      id: "assistant-only",
      title: "Alpha as the assistant alone",
      stories: ['spec/app/home/index.md, "Story: Start Home"'],
      from: "launch",
      phone: (world) => {
        world.launcher.assistant = true;
      },
      async run({ page, shot }) {
        const skip = page.getByRole("button", { name: "Skip", exact: true });
        await skip.or(page.getByRole("textbox", { name: "Message Alpha" })).first().waitFor({ timeout: 240_000 });
        for (let step = 0; step < 12 && await skip.isVisible(); step += 1) {
          await skip.click();
          await page.waitForTimeout(400);
        }
        await page.waitForTimeout(1500);
        if (await page.locator("[data-home-tile]").count() > 0) throw new Error("Home still draws its tiles: Alpha was not presented as the assistant alone");
        await shot("assistant alone: no tile, no card");
      },
    },
    {
      id: "browser",
      title: "Home in a plain browser",
      device: "browser",
      stories: [
        'spec/app/home/index.md, "Story: Start Home"',
        'spec/app/home/index.md, "Story: See the apps on this phone"',
      ],
      async run({ page, shot }) {
        await shot("Home in a browser: no Phone, Messages, Contacts or Apps");
        await hold(page, tileOf(page, "view:Notes"));
        await page.waitForTimeout(500);
        await shot("a long press edits nothing in a browser");
      },
    },
    {
      id: "agent",
      title: "Ask Alpha over Home: the agent leaves Home alone",
      stories: [
        'spec/app/home/index.md, "Story: What Alpha\'s agent may do on Home"',
        'spec/kit/actor.md, "Story: Check who sent an event"',
      ],
      async run({ page, shot }) {
        const composer = page.getByRole("textbox", { name: "Message Alpha" });
        await composer.click();
        await composer.fill("Move Notes to the front of Home and open Clock");
        await shot("asking the agent to rearrange Home");
        await page.getByRole("button", { name: "Send" }).click();
        await page.waitForTimeout(4000);
        await shot("the agent answered");
        await page.keyboard.press("Escape");
        await page.waitForTimeout(500);
        await shot("Home as the owner left it");
      },
    },
  ] satisfies Flow[]).map(steady),
};
