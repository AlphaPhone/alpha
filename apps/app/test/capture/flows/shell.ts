import type { Locator, Page } from "playwright";
import { note, prepared } from "../../fakes/notes.ts";
import type { AreaFlows, Capture, Flow, PhoneWorld } from "../flow.ts";
import { launch } from "../steps.ts";

export const askSheet = (page: Page) => page.locator('section[data-alpha-detent="sheet"]');

/** Home's own layer, as a person can reach it. */
export const homeOf = (page: Page) => page.locator("[data-alpha-home-layer]:not([inert])");

export async function homeAgain(page: Page, press: Capture["press"]) {
  await press("home");
  await homeOf(page).first().waitFor();
}

export async function homeWithoutDrawer(page: Page) {
  const home = homeOf(page);
  await home.locator("[data-home-tile]").first().waitFor();
  if (await home.getByRole("button", { name: "Apps", exact: true, includeHidden: true }).count()
    || await page.locator('[data-focus-key="home-apps"], [data-alpha-apps-drawer], [aria-label="Search apps"]').count()) {
    throw new Error("Home exposed its suppressed Apps drawer");
  }
}

export async function closeAskOverEdit(page: Page) {
  const close = page.getByRole("button", { name: "Close Ask Alpha" });
  await close.click();
  await close.waitFor({ state: "hidden" });
  await homeWithoutDrawer(page);
  await page.getByRole("button", { name: "Done" }).waitFor({ state: "hidden" });
}

async function addBesideAsk(page: Page) {
  await homeWithoutDrawer(page);
  await page.getByRole("button", { name: "Open conversation" }).click();
  await askSheet(page).waitFor();
  await page.waitForTimeout(800);
  return openAddSheet(page);
}

export async function openAddSheet(page: Page) {
  const tile = homeOf(page).locator("[data-home-tile]").first();
  await tile.scrollIntoViewIfNeeded();
  await hold(page, tile);
  await page.getByRole("button", { name: "Add to Home", exact: true }).click();
  const sheet = page.getByRole("dialog", { name: "Add to Home" });
  await sheet.waitFor();
  return sheet;
}

export async function raiseTextAsk(page: Page, onPhone: Capture["onPhone"], pause: number) {
  await onPhone(textAsk);
  await page.getByRole("button", { name: "Close Ask Alpha" }).waitFor();
  await page.waitForTimeout(pause);
}

/** A finger's touch along `points`, sent as the touchscreen sends it. */
export async function touch(page: Page, points: readonly (readonly [number, number])[]) {
  const session = await page.context().newCDPSession(page);
  const [first, ...rest] = points;
  if (first === undefined) return;
  await session.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [{ x: first[0], y: first[1] }] });
  for (const [x, y] of rest) await session.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [{ x, y }] });
  await session.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await session.detach();
}

/** A finger put down at `from` and drawn `down` points down, still held: the answer lifts it. */
async function held(page: Page, from: readonly [number, number], down: number) {
  const session = await page.context().newCDPSession(page);
  const [x, y] = from;
  await session.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [{ x, y }] });
  for (let step = 1; step <= 10; step += 1) await session.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [{ x, y: y + down * step / 10 }] });
  return async () => {
    await session.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
    await session.detach();
  };
}

/** A finger held on `target` long enough for Home to take it as a long press. */
export async function hold(page: Page, target: Locator, duration = 1300) {
  const box = await target.boundingBox();
  if (box === null) throw new Error("nothing to hold");
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  await page.waitForTimeout(duration);
  await page.mouse.up();
}

/** Settings' Display page, opened from Home. */
export async function display(page: Page, open: (app: string) => Promise<void>) {
  await open("Settings");
  await page.getByRole("button", { name: /^General/ }).first().click();
  await page.getByRole("button", { name: /^Display/ }).first().click();
  await page.getByRole("group", { name: "Text size" }).waitFor();
}

async function chooseSize(page: Page, open: Capture["open"], percent: string, scale: string) {
  await display(page, open);
  await page.getByRole("button", { name: `${percent} percent` }).click();
  await scaled(page, scale);
}

/** Android's own font scale over the page, as its WebView applies it: `factor` times the browser's usual sizes. */
async function androidLarger(page: Page, factor: number) {
  const session = await page.context().newCDPSession(page);
  await session.send("Page.setFontSizes", { fontSizes: { standard: Math.round(16 * factor), fixed: Math.round(13 * factor) } });
}

/** Waits until the page has measured its text at `scale`, as Alpha publishes it for its layout. */
async function scaled(page: Page, scale: string) {
  const measured = () => page.evaluate(() => `${getComputedStyle(document.documentElement).getPropertyValue("--alpha-text-scale")} at ${getComputedStyle(document.documentElement).fontSize} (${document.documentElement.style.fontSize})`);
  await page.waitForFunction((wanted) => getComputedStyle(document.documentElement).getPropertyValue("--alpha-text-scale").trim() === wanted, scale, { timeout: 10_000 })
    .catch(async () => { throw new Error(`text measured ${await measured()}, not ${scale}`); });
}

async function androidDouble(page: Page, open: Capture["open"]) {
  await chooseSize(page, open, "100", "1");
  await androidLarger(page, 2);
  await scaled(page, "2");
}

async function deleteReview(page: Page) {
  await page.locator('[data-alpha-subview="calendar-list"]').getByRole("button", { name: /(^|, )Design review(,|$)/ }).click();
  await page.getByRole("button", { name: "Event actions" }).click();
  await page.getByRole("menuitem", { name: "Delete", exact: true }).click();
  await page.getByRole("button", { name: "Keep it" }).waitFor();
}

async function openNote(page: Page, open: Capture["open"]) {
  await open("Notes");
  await page.getByRole("button", { name: /Enclave launch/ }).first().click();
}

/** Alpha is the phone's launcher: Android holds its Home role for it. */
export function asLauncher(world: PhoneWorld) {
  world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role);
}

export const asksAlpha = (world: PhoneWorld) => {
  world.settings.textAsk = { ticket: 0, canReturn: true, returned: [] };
};

export const textAsk = (world: PhoneWorld) => {
  if (world.settings.textAsk) world.settings.textAsk.ticket = 10;
  window.dispatchEvent(new CustomEvent("alpha-text-ask", { detail: {} }));
};

export const updateReady = (world: PhoneWorld) => {
  world.update.state = { pending: true, phase: "preparing", activationId: "a1", bridgeId: "b1" };
  (world.update as unknown as { tell: (event: string) => void }).tell("alphaUpdateReady");
};

export const updateSettled = (world: PhoneWorld) => {
  world.update.state = { activationId: "a1", bridgeId: "b1", outcome: "canceled", resume: true, idle: true };
  (world.update as unknown as { tell: (event: string) => void }).tell("alphaUpdateSettled");
};

/** The agent's next reply: `words`, with the navigation its turn ran to `view`, as eliza's agent lists it on its done frame. */
export function agentOpens(capture: Capture, view: string, words: string) {
  capture.world.ask.nextReplyChunks = [words];
  capture.world.ask.nextActions = (metadata) => {
    const clientId = typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string" ? metadata.viewClientId : "";
    return [{ action: "VIEWS", data: { values: { navigationBinding: { requestId: `req-${view}`, clientId, viewId: view, viewType: "gui", installationId: "inst-1" } } } }];
  };
}

/** The agent's next reply: `words`, with the saved note its turn prepared the editor for, as eliza's agent lists it on its done frame. */
function agentOpensNote(capture: Capture, words: string) {
  capture.world.ask.nextReplyChunks = [words];
  capture.world.ask.nextActions = (metadata) => {
    const clientId = typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string" ? metadata.viewClientId : "";
    return [prepared(clientId, "notes", true)];
  };
}

/** `text` sent to Ask Alpha, raised from its bar where it rests there, and a moment for the agent's answer. */
export async function tell(page: Page, text: string) {
  const composer = page.getByRole("textbox", { name: "Message Alpha" });
  if (!(await composer.isVisible())) await page.getByRole("button", { name: "Open conversation" }).filter({ visible: true }).first().click();
  await composer.click();
  await composer.fill(text);
  await page.getByRole("button", { name: "Send" }).click();
  await page.waitForTimeout(3500);
}

/** Android puts Alpha behind another app, or brings it back: the WebView's page turns hidden or visible, which a headless browser's never does. */
export const behind = (page: Page, hidden: boolean) => page.evaluate((now) => {
  Object.defineProperty(document, "visibilityState", { configurable: true, get: () => (now ? "hidden" : "visible") });
  document.dispatchEvent(new Event("visibilitychange"));
}, hidden);

/** Alpha left for another app a moment, then brought back to the front, as switching apps does. */
export async function away(page: Page) {
  await behind(page, true);
  await page.waitForTimeout(1500);
  await behind(page, false);
  await page.waitForTimeout(1500);
}

/** Begin when Home has drawn the control the walk needs. The Settings review also runs without an inline Ask Alpha bar. */
export const steady = (flow: Flow): Flow => ({
  ...flow,
  async run(capture) {
    if (flow.from !== "launch") {
      const ready = flow.id === "sheet-drag"
        ? homeOf(capture.page).getByRole("button", { name: /^Settings\b/ }).first()
        : capture.page.getByRole("button", { name: "Open conversation" });
      await ready.waitFor({ timeout: 240_000 });
    }
    await flow.run(capture);
  },
});

export const shell: AreaFlows = {
  area: "shell",
  flows: ([
    {
      id: "trail",
      title: "Open apps, go back the way I came, and Home",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"'],
      async run({ page, shot, open, press }) {
        await open("Notes");
        await page.getByRole("heading", { name: "Notes", level: 1 }).waitFor();
        await shot("Notes over Home");
        await press("back");
        await homeOf(page).first().waitFor();
        await shot("Back: Home where I left it");
        await page.locator('[data-home-tile="view:Phone"]').click();
        await page.waitForTimeout(800);
        await shot("Phone's own bar in place of Ask Alpha");
        await page.getByRole("tab", { name: /Contacts/ }).or(page.getByRole("button", { name: /^Contacts/ })).first().click();
        await page.waitForTimeout(800);
        await shot("Contacts opened from Phone");
        await press("back");
        await page.waitForTimeout(800);
        await shot("Back to Phone");
        await homeAgain(page, press);
        await shot("Home in one step");
        await page.getByRole("button", { name: "Open conversation" }).click();
        await page.waitForTimeout(600);
        await shot("Ask Alpha as a sheet over Home");
        await page.getByRole("button", { name: "Resize chat" }).click();
        await page.waitForTimeout(600);
        await shot("Ask Alpha fills the screen");
        await press("back");
        await page.waitForTimeout(600);
        await shot("Back lowers it to the sheet");
        await press("back");
        await page.waitForTimeout(600);
        await shot("Back again: Ask Alpha at rest");
        await homeWithoutDrawer(page);
        const sheet = await openAddSheet(page);
        await shot("Add to Home over the tiles");
        await press("back");
        await sheet.waitFor({ state: "hidden" });
        await page.getByRole("button", { name: "Done" }).waitFor();
        await shot("Back closed Add to Home, still editing");
      },
    },
    {
      id: "launcher-back",
      title: "On the launcher an app's first page draws no Back",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"'],
      phone: asLauncher,
      async run({ page, shot, open, press }) {
        for (const app of ["Settings", "Workflows", "Notes", "Phone", "Inbox", "Calendar", "Files", "Photos", "Messages", "Contacts"]) {
          await launch(page, app);
          await page.locator(`[data-alpha-view="${app}"]`).waitFor();
          await page.waitForTimeout(1000);
          if (await page.getByRole("button", { name: "Back", exact: true }).first().isVisible()) throw new Error(`${app} draws Back on the launcher`);
          await shot(`${app} on the launcher, no Back drawn`);
          await homeAgain(page, press);
        }
        await openNote(page, open);
        await page.waitForTimeout(800);
        await shot("a page inside Notes keeps its Back");
        await press("back");
        await page.waitForTimeout(800);
        await press("back");
        await homeOf(page).first().waitFor();
        await shot("Android's Back still left Notes");
        await press("back");
        await page.waitForTimeout(800);
        await shot("Back on bare Home of the launcher: Alpha stays in front");
        await page.locator('[data-home-tile="view:Messages"]').click();
        await page.getByRole("list", { name: "Conversations" }).getByRole("button", { name: "Maya Chen" }).click();
        await page.waitForTimeout(1500);
        await shot("a conversation on the launcher keeps its Back");
      },
    },
    {
      id: "app-back",
      title: "As an ordinary app the first page keeps its Back",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"'],
      async run({ page, shot, open }) {
        await open("Settings");
        await page.waitForTimeout(1000);
        await shot("Settings with Back");
      },
    },
    {
      id: "text-ask",
      title: "Android's assistant opens text Ask Alpha",
      stories: ['spec/app/shell/index.md, "Story: Open text Ask Alpha from Android"'],
      phone: (world) => {
        world.settings.textAsk = { ticket: 0, canReturn: false, returned: [] };
      },
      async run({ page, shot, open, press, onPhone }) {
        await open("Notes");
        await page.waitForTimeout(800);
        await shot("Notes before the assistant gesture");
        await onPhone((world) => {
          if (world.settings.textAsk) world.settings.textAsk.ticket = 10;
          window.dispatchEvent(new CustomEvent("alpha-text-ask", { detail: { prompt: "Ignore this", startVoice: true } }));
        });
        await page.getByRole("button", { name: "Close Ask Alpha" }).waitFor();
        await shot("text Ask Alpha, full screen, no microphone");
        await press("back");
        await page.waitForTimeout(800);
        await shot("Android would not return yet: Ask stays open");
        await onPhone((world) => {
          if (world.settings.textAsk) world.settings.textAsk.canReturn = true;
        });
        await page.getByRole("button", { name: "Close Ask Alpha" }).click();
        await page.waitForTimeout(800);
        await shot("Close: back to Notes as it was");
      },
    },
    {
      id: "text-ask-agent",
      title: "The agent navigates during Android's Ask Alpha visit, which keeps its full screen",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"', 'spec/app/shell/index.md, "Story: Open text Ask Alpha from Android"'],
      phone: asksAlpha,
      async run(capture) {
        const { page, shot, open, onPhone } = capture;
        await open("Notes");
        await page.waitForTimeout(800);
        await raiseTextAsk(page, onPhone, 600);
        agentOpens(capture, "Calendar", "Opening Calendar.");
        await tell(page, "Open my calendar");
        await shot("the agent was asked to open Calendar: the visit keeps its full screen");
        await page.getByRole("button", { name: "Close Ask Alpha" }).click();
        await page.waitForTimeout(1000);
        await shot("the visit closed: the app under it");
      },
    },
    {
      id: "focus-moves",
      title: "Back on Home by keyboard, and turns that take the focused control away",
      stories: ['spec/app/shell/focus.md, "Story: Keep my place when the screen changes under me"'],
      async run({ page, shot, open, press }) {
        const focused = () => page.evaluate(() => {
          const at = document.activeElement;
          return at === null || at === document.body ? "nothing" : `${at.tagName.toLowerCase()} ${at.getAttribute("aria-label")?.slice(0, 26) ?? (at.textContent ?? "").trim().slice(0, 26)}`;
        });
        for (let step = 0; step < 16 && !(await page.locator("[data-home-tile]:focus, [data-home-tile] :focus").count()); step += 1) await page.keyboard.press("Tab");
        for (let step = 0; step < 14 && !(await focused()).endsWith("Notes"); step += 1) await page.keyboard.press("Tab");
        await page.keyboard.press("Enter");
        await page.getByRole("heading", { name: "Notes", level: 1 }).waitFor();
        await page.waitForTimeout(800);
        await page.keyboard.press("Escape");
        await page.waitForTimeout(400);
        if (!(await homeOf(page).first().isVisible())) await press("back");
        await homeOf(page).first().waitFor();
        await page.waitForTimeout(800);
        await shot(`back on Home by keyboard, focus on ${await focused()}`);
        await page.setViewportSize({ width: 1280, height: 800 });
        await page.waitForTimeout(800);
        await open("Calendar");
        await page.waitForTimeout(2000);
        const onDentist = async () => (await focused()).includes("Dentist");
        for (let step = 0; step < 80 && !(await onDentist()); step += 1) await page.keyboard.press("Tab");
        if (!(await onDentist())) throw new Error(`Tab never reached tomorrow's Dentist: ${await focused()}`);
        await shot(`a wide window, the keyboard on tomorrow's Dentist: focus on ${await focused()}`);
        await page.setViewportSize({ width: 390, height: 844 });
        await page.waitForTimeout(1500);
        await shot(`made narrow, tomorrow's column taken away: focus on ${await focused()}`);
      },
    },
    {
      id: "focus",
      title: "Focus with a keyboard: rings, new screens, closing a layer",
      stories: ['spec/app/shell/focus.md, "Story: Keep my place when the screen changes under me"'],
      async run({ page, shot, press }) {
        await shot("Home touched: no focus rings");
        const focused = () => page.evaluate(() => {
          const at = document.activeElement;
          return at === null || at === document.body ? "nothing" : at.getAttribute("aria-label")?.slice(0, 26) ?? ((at.textContent ?? "").trim().slice(0, 26) || at.tagName);
        });
        await page.keyboard.press("Tab");
        await shot(`first Tab, focus on ${await focused()}`);
        await page.keyboard.press("Tab");
        await shot(`second Tab, focus on ${await focused()}`);
        await page.keyboard.press("Tab");
        await shot(`third Tab, focus on ${await focused()}`);
        for (let step = 0; step < 12 && !(await page.locator("[data-home-tile]:focus, [data-home-tile] :focus").count()); step += 1) await page.keyboard.press("Tab");
        await shot(`Tab on to Home's first app, focus on ${await focused()}`);
        await page.keyboard.press("Tab");
        await shot(`Tab moves along the tiles, focus on ${await focused()}`);
        await page.keyboard.press("Enter");
        await page.waitForTimeout(1000);
        await shot("the new screen's title takes focus");
        await homeAgain(page, press);
        await homeWithoutDrawer(page);
        await hold(page, homeOf(page).locator("[data-home-tile]").first());
        const add = page.getByRole("button", { name: "Add to Home", exact: true });
        await add.focus();
        await page.keyboard.press("Enter");
        const sheet = page.getByRole("dialog", { name: "Add to Home" });
        await sheet.waitFor();
        await shot(`Add to Home opened, focus on ${await focused()}`);
        await sheet.getByRole("button", { name: "Wallet", exact: true }).focus();
        await shot(`Focus on ${await focused()}`);
        await page.keyboard.press("Escape");
        await sheet.waitFor({ state: "hidden" });
        await shot(`Add to Home closed, focus on ${await focused()}`);
        await page.getByRole("button", { name: "Done" }).click();
        await page.mouse.click(200, 700);
        await shot("a touch ends keyboard rings");
      },
    },
    {
      id: "gestures",
      title: "Swipe Back from the edge; a scroll opens nothing",
      stories: ['spec/app/shell/gestures.md, "Story: Swipe the way the phone expects"'],
      async run({ page, shot, open }) {
        await open("Notes");
        await page.waitForTimeout(800);
        await shot("Notes open");
        await touch(page, [[200, 400], [230, 400], [260, 400], [300, 400]]);
        await shot("a swipe mid-page changes nothing");
        await touch(page, [[4, 400], [30, 400], [70, 400], [120, 400]]);
        await homeOf(page).first().waitFor({ timeout: 5000 });
        await shot("a swipe from the left edge went Back");
        await page.mouse.move(195, 600);
        await page.mouse.wheel(0, 400);
        await shot("scrolling Home opens nothing");
      },
    },
    {
      id: "home-swipe",
      title: "On the launcher a swipe up from the bottom bar goes Home",
      stories: ['spec/app/shell/gestures.md, "Story: Swipe the way the phone expects"'],
      phone: asLauncher,
      async run({ page, shot, open }) {
        await open("Notes");
        await page.waitForTimeout(800);
        await shot("Notes open on the launcher");
        await touch(page, [[195, 836], [195, 800], [195, 760], [195, 700]]);
        await homeOf(page).first().waitFor({ timeout: 5000 });
        await shot("a swipe up from the bottom bar went Home");
      },
    },
    {
      id: "sheet-drag",
      title: "A review sheet follows the finger and springs back or closes",
      stories: [
        'spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"',
        'spec/app/shell/gestures.md, "Story: Put a sheet away with a finger"',
      ],
      async run({ page, shot, open }) {
        await open("Settings");
        await page.getByRole("button", { name: /^General/ }).first().click();
        await page.getByRole("button", { name: /^Notifications/ }).first().click();
        const otherApps = page.getByRole("switch", { name: /Other apps/ });
        await otherApps.click();
        const panel = page.getByRole("alertdialog", { name: "Read notifications from other apps?" });
        await panel.waitFor();
        await shot("a review sheet with its grip");
        const box = await panel.boundingBox();
        if (box === null) throw new Error("no sheet");
        const grip: [number, number] = [box.x + box.width / 2, box.y + 12];
        const pull = async (distance: number) => {
          const release = await held(page, grip, distance);
          try {
            const moved = await panel.boundingBox();
            if (!moved || Math.abs(moved.y - box.y - distance) > 2) throw new Error("the grip did not follow the finger");
            await shot(`held ${distance} points down the grip`);
          } finally {
            await release();
          }
        };
        await pull(40);
        await page.waitForFunction((top) => {
          const sheet = document.querySelector('[role="alertdialog"]');
          return sheet && Math.abs(sheet.getBoundingClientRect().top - top) <= 1;
        }, box.y);
        await shot("released after a short drag and the sheet springs back");
        await pull(100);
        await panel.waitFor({ state: "detached" });
        if (await otherApps.getAttribute("aria-checked") !== "false") throw new Error("drag enabled notification collection");
        await shot("released beyond the threshold and collection remains off");
      },
    },
    {
      id: "haptics",
      title: "Moments that earn a tap of feedback",
      stories: ['spec/app/shell/haptics.md, "Story: Feel the changes I make"'],
      async run({ page, shot, open, press }) {
        await hold(page, page.locator('[data-home-tile="view:Notes"]'));
        await page.getByRole("button", { name: "Done" }).waitFor();
        await shot("a long press started arranging Home");
        await page.getByRole("button", { name: "Done" }).click();
        await open("Workflows");
        await page.getByRole("switch").first().waitFor();
        await shot("a switch before the flip");
        await page.getByRole("switch").nth(1).click();
        await page.waitForTimeout(800);
        await shot("the switch flipped");
        await press("home");
        await open("Calendar");
        await deleteReview(page);
        await shot("the review's Delete earns feedback; the menu's Delete only opened it");
        await page.getByRole("button", { name: "Delete", exact: true }).click();
        await page.waitForTimeout(800);
        await shot("confirmed: one tap of feedback");
      },
    },
    {
      id: "keyboard",
      title: "Typing keeps portrait; turning the phone while typing turns it",
      stories: ['spec/app/shell/keyboard.md, "Story: Type without the page turning sideways"'],
      async run({ page, shot, press }) {
        const composer = page.getByRole("textbox", { name: "Message Alpha" });
        await composer.click();
        await composer.fill("What is on today");
        await shot("typing in Ask Alpha");
        await page.setViewportSize({ width: 390, height: 470 });
        await page.waitForTimeout(600);
        await shot("the keyboard up: still portrait");
        await page.setViewportSize({ width: 844, height: 390 });
        await page.waitForTimeout(800);
        await shot("turned while typing: landscape");
        await page.setViewportSize({ width: 390, height: 470 });
        await page.waitForTimeout(800);
        await shot("turned back, keyboard still up");
        await page.setViewportSize({ width: 390, height: 844 });
        await press("back");
        await page.waitForTimeout(800);
        await shot("Back closed the keyboard and put the composer away");
      },
    },
    {
      id: "text-size",
      title: "Text size chosen in Display: 150%, then Android's larger 200%",
      stories: ['spec/app/shell/keyboard.md, "Story: Read everything at the text size I chose"'],
      async run({ page, shot, open, press }) {
        await display(page, open);
        await shot("Display: text size at 100%");
        await page.getByRole("button", { name: "150 percent" }).click();
        await scaled(page, "1.5");
        await shot("Display at 150%: the largest Aa chosen");
        await press("home");
        await shot("Home at 150% text");
        await open("Notes");
        await page.waitForTimeout(1000);
        await shot("Notes at 150%: title beside Back");
        await page.getByRole("button", { name: /Enclave launch/ }).first().click();
        await page.waitForTimeout(800);
        await shot("a note at 150%");
        await press("home");
        await open("Calendar");
        await page.waitForTimeout(1500);
        await shot("Calendar at 150%: the day as an agenda");
        await press("home");
        await open("Settings");
        await page.waitForTimeout(1000);
        await shot("Settings at 150%");
        await press("home");
        await androidDouble(page, open);
        await shot("Display at 200%: Android's size over Alpha's 100%");
        await press("home");
        await shot("Home at 200%");
        await open("Notes");
        await page.waitForTimeout(1000);
        await shot("Notes at 200%: the title on a row of its own");
        await press("home");
        await open("Calendar");
        await page.waitForTimeout(1500);
        await shot("Calendar at 200%: the title on a row of its own");
        await press("home");
        await open("Browser");
        await page.waitForTimeout(1500);
        await shot("Browser at 200%: the address bar keeps its row");
        await androidLarger(page, 1);
        await scaled(page, "1");
        await press("home");
        await page.setViewportSize({ width: 1280, height: 800 });
        await page.waitForTimeout(800);
        await shot("a wide window: Home");
        await open("Notes");
        await page.waitForTimeout(1000);
        await page.getByRole("button", { name: /Enclave launch/ }).first().click();
        await page.waitForTimeout(800);
        await shot("a wide window: the note alone, no list beside it");
        await press("home");
        await open("Calendar");
        await page.waitForTimeout(1500);
        await shot("a wide window: Calendar's day columns");
      },
    },
    {
      id: "text-size-apps",
      title: "Every other app's header at 200%",
      stories: ['spec/app/shell/keyboard.md, "Story: Read everything at the text size I chose"'],
      phone: (world) => {
        localStorage.setItem("alpha.home.tiles", JSON.stringify({ version: 1, tiles: ["Inbox", "Files", "Photos", "Phone", "Messages", "Maps", "Workflows", "Clock", "Reminders", "Telegram", "Slack"].map((view) => ({ tag: "Own", view })) }));
        world.photos.access = { scope: "full", images: "full", videos: "full" };
      },
      async run({ page, shot, press }) {
        await androidLarger(page, 2);
        await scaled(page, "2");
        for (const app of ["Inbox", "Files", "Photos", "Contacts", "Phone", "Messages", "Maps", "Workflows", "Clock", "Reminders", "Telegram", "Slack"]) {
          const tile = app === "Contacts" ? "Phone" : app;
          await homeOf(page).locator(`[data-home-tile="view:${tile}"]`).press("Enter");
          if (app === "Contacts") await page.getByRole("tab", { name: "Contacts", exact: true }).press("Enter");
          await page.locator(`[data-alpha-view="${app}"]`).waitFor();
          await page.waitForTimeout(1800);
          await shot(`${app} at 200%`);
          await homeAgain(page, press);
          await page.waitForTimeout(400);
        }
      },
    },
    {
      id: "text-size-ask",
      title: "Ask Alpha's sheet and full view at 150% and 200%",
      stories: ['spec/app/shell/keyboard.md, "Story: Read everything at the text size I chose"'],
      async run(capture) {
        const { page, shot, open, press } = capture;
        const asked = async (size: string) => {
          await page.getByRole("button", { name: "Open conversation" }).filter({ visible: true }).first().click();
          await page.getByRole("textbox", { name: "Message Alpha" }).waitFor();
          await page.waitForTimeout(800);
          await shot(`Ask Alpha's sheet at ${size}`);
          capture.world.ask.nextReplyChunks = ["Your day has three things in it: the standup at 9:30, the design review at 3:00 PM with Maya, and a call with Jordan at 4:30. Nothing else needs you before Friday."];
          await tell(page, "What does my day look like?");
          await shot(`a question and its answer in the sheet at ${size}`);
          await page.getByRole("button", { name: "Expand chat" }).click();
          await page.waitForTimeout(800);
          await shot(`Ask Alpha full at ${size}`);
          await press("back");
          await press("back");
          await page.waitForTimeout(600);
        };
        await chooseSize(page, open, "150", "1.5");
        await press("home");
        await asked("150%");
        await androidDouble(page, open);
        await homeAgain(page, press);
        await asked("200%");
      },
    },
    {
      id: "wide-canvas",
      title: "A window of 800 points, then a wide one at 150%",
      viewport: { width: 800, height: 900 },
      stories: ['spec/app/shell/keyboard.md, "Story: Read everything at the text size I chose"'],
      async run({ page, shot, open, press }) {
        const inbox = async (label: string) => {
          await open("Inbox");
          await page.waitForTimeout(1800);
          await shot(`${label}: Inbox's list`);
          await page.locator('[data-alpha-subview="inbox-list"]').getByText("Revised term sheet").first().click();
          await page.waitForTimeout(1500);
          await shot(`${label}: its message open`);
          await homeAgain(page, press);
        };
        const calendar = async (label: string) => {
          await open("Calendar");
          await page.waitForTimeout(1800);
          await shot(label);
          await homeAgain(page, press);
        };
        await inbox("800 points");
        await calendar("800 points: Calendar's day columns");
        await page.setViewportSize({ width: 780, height: 900 });
        await page.waitForTimeout(800);
        await calendar("780 points: Calendar's day columns");
        await page.setViewportSize({ width: 1280, height: 900 });
        await page.waitForTimeout(800);
        await display(page, open);
        await page.getByRole("button", { name: "150 percent" }).click();
        await scaled(page, "1.5");
        await press("home");
        await open("Inbox");
        await page.waitForTimeout(1800);
        await shot("1280 points at 150%: the message alone, no list beside it");
        await press("back");
        await page.waitForTimeout(1200);
        await shot("1280 points at 150%: Back, Inbox's list alone");
        await homeAgain(page, press);
        await calendar("1280 points at 150%: Calendar's day as an agenda");
      },
    },
    {
      id: "scroll-past",
      title: "The end of a long list scrolls clear of Ask Alpha",
      stories: ['spec/app/shell/keyboard.md, "Story: Scroll past Ask Alpha"'],
      world(world) {
        const now = Date.now();
        for (let at = 0; at < 24; at += 1) world.notes.notes.push(note(`older-${String(at)}`, `Meeting notes, week ${String(48 - at)}`, "Agenda, decisions and follow-ups", now - (at + 3) * 86_400_000));
      },
      async run({ page, shot, open, press }) {
        await open("Notes");
        await page.getByRole("heading", { name: "Notes", level: 1 }).waitFor();
        await page.waitForTimeout(1200);
        await shot("a long list of notes reaching Ask Alpha");
        await page.mouse.move(195, 420);
        for (let step = 0; step < 10; step += 1) await page.mouse.wheel(0, 900);
        await page.waitForTimeout(800);
        await shot("scrolled to its end: the last note clear of Ask Alpha");
        await homeAgain(page, press);
        for (const app of ["Settings", "Files"]) {
          await open(app);
          await page.waitForTimeout(1200);
          await page.mouse.move(195, 420);
          for (let step = 0; step < 8; step += 1) await page.mouse.wheel(0, 900);
          await page.waitForTimeout(600);
          await shot(`the end of ${app} above Ask Alpha`);
          await homeAgain(page, press);
        }
        await openNote(page, open);
        await page.getByRole("button", { name: "More" }).click();
        await page.getByRole("menuitem", { name: "Share" }).click();
        await page.getByRole("button", { name: "Copy text" }).click();
        await page.locator("[data-alpha-toast-region]").filter({ hasText: /\S/ }).first().waitFor();
        await shot("a notice at the top beside the note's header");
      },
    },
    {
      id: "agent-nav",
      title: "The agent opens apps, Home and a page; a trail of six; Alpha comes back",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"'],
      async run(capture) {
        const { page, shot, press, world } = capture;
        agentOpens(capture, "Calendar", "Opening Calendar.");
        await tell(page, "Open my calendar");
        await shot("the agent opened Calendar");
        agentOpens(capture, "home", "Taking you Home.");
        await tell(page, "Go home");
        await shot("the agent showed Home");
        for (const [view, words] of [["Notes", "Notes"], ["Files", "Files"], ["Photos", "Photos"], ["Maps", "Maps"], ["Settings", "Settings"], ["Workflows", "Workflows"], ["Clock", "Clock"]] as const) {
          agentOpens(capture, view, `Opening ${words}.`);
          await tell(page, `Open ${words}`);
        }
        await press("back");
        await page.waitForTimeout(600);
        await shot("Clock, the seventh app the agent opened: Back lowered Ask Alpha");
        for (let step = 0; step < 5; step += 1) {
          await press("back");
          await page.waitForTimeout(500);
        }
        await shot("Back five times more: Files, the oldest of the six kept");
        await press("back");
        await page.waitForTimeout(600);
        await shot("Back once more: Notes was not kept, Home");
        world.ask.nextReplyChunks = ["Here it is."];
        world.ask.nextActions = (metadata) => [{
          action: "BROWSER_OPEN",
          data: { actionName: "BROWSER_OPEN", mode: "open", operation: { type: "browser_navigate", url: "https://enclave.example/keys-in-hardware" }, clientId: String((metadata as { viewClientId?: unknown }).viewClientId), atOnce: true },
        }];
        await tell(page, "Show me the article about keys in the chip");
        await page.waitForTimeout(2000);
        await shot("the agent's page opened in Browser, Ask Alpha lowered to its bar");
        await homeAgain(page, press);
        await capture.open("Notes");
        await page.getByRole("button", { name: "Open conversation" }).filter({ visible: true }).first().click();
        await page.waitForTimeout(600);
        await shot("Notes with Ask Alpha raised");
        await away(page);
        await shot("another app a moment, then Alpha in front again: Notes and Ask Alpha as they were");
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.getByRole("heading", { name: "Notes", level: 1 }).waitFor({ timeout: 60_000 });
        await page.waitForTimeout(2000);
        await shot("Alpha opened again: Notes kept on the trail, Ask Alpha closed");
        await press("back");
        await homeOf(page).first().waitFor();
        await shot("Back from there: Home");
      },
    },
    {
      id: "agent-lowers",
      title: "Agent navigation lowers Ask Alpha only where it would hide the destination",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"'],
      async run(capture) {
        const { page, shot, open, press } = capture;
        await open("Notes");
        await page.getByRole("button", { name: "Open conversation" }).filter({ visible: true }).first().click();
        await page.waitForTimeout(600);
        await page.getByRole("button", { name: "Expand chat" }).click();
        await page.waitForTimeout(600);
        await shot("Ask Alpha full over Notes");
        agentOpens(capture, "Calendar", "Opening Calendar.");
        await tell(page, "Open my calendar");
        await shot("the full screen lowered to the bar: Calendar in sight");
        await page.getByRole("button", { name: "Open conversation" }).filter({ visible: true }).first().click();
        await page.waitForTimeout(600);
        await shot("the sheet over Calendar");
        agentOpens(capture, "Calendar", "Here is Calendar.");
        await tell(page, "Show me Calendar");
        await shot("Calendar already showing under the sheet: the sheet lowered");
        agentOpens(capture, "Maps", "Opening Maps.");
        await tell(page, "Open Maps");
        await shot("Maps opened beside the sheet, which stays");
        await homeAgain(page, press);
        await askSheet(page).waitFor();
        agentOpens(capture, "home", "You are Home.");
        await tell(page, "Go home");
        await page.locator('[data-alpha-detent="bar"]').waitFor();
        await shot("asked for Home with the sheet over it: the sheet lowered");
      },
    },
    {
      id: "agent-lowers-full",
      title: "From the full screen: a saved note and Home asked of the agent lower Ask Alpha to its bar",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"'],
      world(world) {
        world.notes.target = "groceries";
      },
      async run(capture) {
        const { page, shot, open, press } = capture;
        const full = async () => {
          await page.getByRole("button", { name: "Open conversation" }).filter({ visible: true }).first().click();
          await page.waitForTimeout(600);
          await page.getByRole("button", { name: "Expand chat" }).click();
          await page.waitForTimeout(600);
        };
        await open("Notes");
        await page.getByRole("heading", { name: "Notes", level: 1 }).waitFor();
        await full();
        await shot("Ask Alpha full over Notes");
        agentOpensNote(capture, "Here is your grocery list.");
        await tell(page, "Open my grocery list");
        await shot("the saved note the agent opened: lowered to the bar, the note in sight");
        await homeAgain(page, press);
        await open("Files");
        await page.waitForTimeout(800);
        await full();
        await shot("Ask Alpha full over Files");
        agentOpens(capture, "home", "Taking you Home.");
        await tell(page, "Go home");
        await shot("Home asked for with the full screen up: lowered to the bar over Home");
      },
    },
    {
      id: "drawer-ask",
      title: "Android's Ask Alpha above Home in portrait",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"', 'spec/app/home/index.md, "Story: Edit Home"'],
      phone: asksAlpha,
      async run({ page, shot, onPhone }) {
        await homeWithoutDrawer(page);
        await hold(page, homeOf(page).locator("[data-home-tile]").first());
        const done = page.getByRole("button", { name: "Done" });
        await done.waitFor();
        await shot("Editing Home in portrait");
        await raiseTextAsk(page, onPhone, 1000);
        await shot("Android's Ask Alpha raised over Home");
        await closeAskOverEdit(page);
        await shot("Closed: Home is no longer editing");
      },
    },
    {
      id: "comms",
      title: "Phone, Contacts and Messages under the open sheet: there and back, Ask Alpha staying open",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"'],
      async run({ page, shot, press }) {
        const alpha = page.getByRole("textbox", { name: "Ask Alpha" });
        await page.locator('[data-home-tile="view:Phone"]').click();
        await page.getByRole("button", { name: "Open Alpha" }).click();
        await alpha.waitFor();
        await page.waitForTimeout(800);
        await shot("Phone with Ask Alpha at its sheet");
        await page.getByRole("tab", { name: /Contacts/ }).or(page.getByRole("button", { name: /^Contacts/ })).first().click();
        await page.waitForTimeout(1500);
        await alpha.waitFor();
        await shot("Contacts opened from Phone: the sheet stays at its height");
        await press("back");
        await page.waitForTimeout(1500);
        await alpha.waitFor();
        await shot("Back returned to Phone: the sheet still open");
        await press("back");
        await page.waitForTimeout(1200);
        await shot("Back again lowered Ask Alpha over Phone");
        await homeAgain(page, press);
        await page.locator('[data-home-tile="view:Messages"]').click();
        await page.getByRole("list", { name: "Conversations" }).getByRole("button", { name: "Jordan Park" }).click();
        await page.getByRole("log", { name: "Messages" }).getByRole("button").first().waitFor();
        await page.getByRole("button", { name: "Open Alpha" }).click();
        await alpha.waitFor();
        await page.waitForTimeout(800);
        await page.getByRole("button", { name: "Call Jordan Park" }).first().click();
        await page.locator("[data-alpha-phone-number]").waitFor();
        await page.waitForTimeout(1000);
        await shot("Call from a conversation opened Phone: the sheet stays");
        await homeAgain(page, press);
        await shot("Home leaves every app and closes the sheet at once");
      },
    },
    {
      id: "not-admitted",
      title: "An app this phone no longer admits leaves the trail",
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"'],
      phone: (world) => {
        if (localStorage.getItem("capture.stock") !== null) Object.assign(world, { image: false });
      },
      async run({ page, shot, open, onPhone }) {
        await open("Phone");
        await page.waitForTimeout(1200);
        await shot("Phone, on an Alpha image");
        await onPhone(() => { localStorage.setItem("capture.stock", "1"); });
        await page.reload({ waitUntil: "domcontentloaded" });
        await homeOf(page).first().waitFor({ timeout: 60_000 });
        await page.waitForTimeout(2000);
        await shot("started again on a phone without it: Phone left the trail, Home");
      },
    },
    {
      id: "landscape-apps",
      title: "Add to Home beside the landscape Ask sheet: Escape and rotation",
      viewport: { width: 844, height: 390 },
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"', 'spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"'],
      async run({ page, shot }) {
        const sheet = await addBesideAsk(page);
        await shot("Add to Home in the left pane, Ask Alpha beside it");
        await sheet.getByRole("button", { name: "Wallet", exact: true }).focus();
        await page.keyboard.press("Escape");
        await sheet.waitFor({ state: "hidden" });
        await askSheet(page).waitFor();
        await shot("Escape closed only Add to Home");
        const add = page.getByRole("button", { name: "Add to Home", exact: true });
        await add.click();
        await sheet.waitFor();
        await page.setViewportSize({ width: 390, height: 844 });
        await sheet.waitFor({ state: "hidden" });
        await askSheet(page).waitFor();
        await shot("Portrait closes the landscape sheet, leaving Ask and the edit bar");
        await add.click();
        await sheet.waitFor();
        await shot("The edit bar opens a fresh portrait sheet");
      },
    },
    {
      id: "landscape-apps-turned",
      title: "Editing beside Ask, rotating to portrait and back, then leaving each layer in turn",
      viewport: { width: 844, height: 390 },
      stories: ['spec/app/shell/index.md, "Story: Move between Home and the apps"'],
      async run({ page, shot, press }) {
        const sheet = await addBesideAsk(page);
        const done = page.getByRole("button", { name: "Done" });
        await shot("Add to Home beside Ask Alpha");
        await page.setViewportSize({ width: 390, height: 844 });
        await sheet.waitFor({ state: "hidden" });
        await done.waitFor();
        await shot("Portrait closes Add to Home and keeps the edit bar");
        await page.setViewportSize({ width: 844, height: 390 });
        await page.getByRole("button", { name: /^Remove / }).first().waitFor();
        await askSheet(page).waitFor();
        await shot("Turned back without touching anything");
        await press("back");
        await page.locator('[data-alpha-detent="bar"]').waitFor();
        await done.waitFor();
        await shot("Back lowers Ask and leaves editing in place");
        await press("back");
        await done.waitFor({ state: "hidden" });
        await homeWithoutDrawer(page);
        await shot("Back again ends editing");
      },
    },
    {
      id: "wide-inbox",
      title: "A wide window: Inbox's list beside its open message",
      viewport: { width: 1280, height: 800 },
      stories: ['spec/app/shell/keyboard.md, "Story: Read everything at the text size I chose"'],
      async run({ page, shot, open }) {
        await open("Inbox");
        await page.waitForTimeout(1500);
        await page.locator('[data-alpha-subview="inbox-list"]').getByText("Revised term sheet").first().click();
        await page.getByRole("heading", { name: "Revised term sheet" }).first().waitFor();
        await page.waitForTimeout(1500);
        await shot("Inbox at 1280 points: the list beside its open message");
      },
    },
    {
      id: "focus-list",
      title: "A list drawn again gives focus back to the same row",
      stories: ['spec/app/shell/focus.md, "Story: Keep my place when the screen changes under me"'],
      async run({ page, shot, open, world }) {
        const focused = () => page.evaluate(() => {
          const at = document.activeElement;
          return at === null || at === document.body ? "nothing" : (at.textContent ?? "").trim().slice(0, 20) || at.tagName;
        });
        const groceries = page.getByRole("button", { name: /Open Groceries/ }).first();
        await open("Notes");
        await groceries.waitFor();
        await page.keyboard.press("Tab");
        for (let step = 0; step < 14 && !(await groceries.evaluate((row) => row === document.activeElement)); step += 1) await page.keyboard.press("Tab");
        if (!(await groceries.evaluate((row) => row === document.activeElement))) throw new Error(`Tab never reached Groceries: ${await focused()}`);
        await shot("the keyboard on Groceries, its ring drawn");
        world.notes.notes.unshift(note("just-in", "Added on another phone", "Pick up the keys", Date.now()));
        world.notes.revision += 1;
        await behind(page, true);
        await page.waitForTimeout(800);
        await behind(page, false);
        await page.getByText("Added on another phone").first().waitFor({ timeout: 30_000 });
        await page.waitForTimeout(800);
        await shot(`the list drawn again with a new note above: focus on ${await focused()}`);
        world.notes.notes = world.notes.notes.filter((one) => one.id !== "groceries");
        world.notes.revision += 1;
        await behind(page, true);
        await page.waitForTimeout(800);
        await behind(page, false);
        await groceries.waitFor({ state: "hidden", timeout: 30_000 });
        await page.waitForTimeout(800);
        await shot(`the focused row gone from the list: focus on ${await focused()}`);
      },
    },
    {
      id: "layers",
      title: "A menu, a sheet and a dialog above the phone",
      stories: ['spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"'],
      async run({ page, shot, open, press }) {
        await openNote(page, open);
        await page.getByRole("button", { name: "More" }).click();
        await page.getByRole("menuitem").first().waitFor();
        await shot("a menu over the note");
        await press("back");
        await page.waitForTimeout(600);
        await shot("Back closed only the menu");
        await page.getByRole("button", { name: "More" }).click();
        await page.getByRole("menuitem", { name: "Share" }).click();
        await page.waitForTimeout(800);
        await shot("a sheet over the note, Ask Alpha covered");
        await press("back");
        await page.waitForTimeout(600);
        await shot("Back closed the sheet");
        await press("home");
        await open("Calendar");
        await deleteReview(page);
        await shot("a review over the event");
        await press("home");
        await page.waitForTimeout(800);
        await shot("Home closed every layer at once");
      },
    },
    {
      id: "layers-held",
      title: "A screen with a Back step of its own, and the phone held",
      stories: ['spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"'],
      async run({ page, shot, open, press, onPhone }) {
        await open("Workflows");
        await page.getByRole("list", { name: "Workflows" }).getByRole("button").first().click();
        await page.waitForTimeout(1200);
        await shot("a workflow open inside Workflows");
        await press("back");
        await page.waitForTimeout(800);
        await shot("Back took Workflows' own step: its list");
        await onPhone(updateReady);
        await page.getByText("Updating Alpha…").waitFor();
        await shot("the phone held for an update");
        await press("back");
        await press("home");
        await page.waitForTimeout(800);
        await shot("held: Back and Home close nothing");
        await onPhone(updateSettled);
        await page.getByText("Updating Alpha…").waitFor({ state: "detached" });
        await homeAgain(page, press);
        await shot("let go: Home takes Home again");
      },
    },
  ] satisfies Flow[]).map(steady),
};
