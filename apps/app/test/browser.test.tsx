// @vitest-environment happy-dom
import type { ScreenDescription } from "@elizaos/agent";
import { Effect } from "effect";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Tabs } from "../gen/app__browser.effect.vibe";
import { Machine as Autofill, offerOf } from "../gen/app__browser__autofill.effect.vibe";
import { Machine as Page } from "../gen/app__browser__address.effect.vibe";
import { verdict } from "../gen/app__browser__address.ts";
import { Machine as Library } from "../gen/app__browser__library.effect.vibe";
import { Machine as Settings } from "../gen/app__settings.effect.vibe";
import { allows, Machine as Preferences } from "../gen/app__settings__preferences.effect.vibe";
import { Machine as Reader } from "../gen/app__browser__reading.effect.vibe";
import { Machine as Share } from "../gen/app__browser__share.effect.vibe";
import { Machine as Site } from "../gen/app__browser__site.effect.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { Machine as Offering } from "../gen/app__inbox__suggestion.effect.vibe";
import { Machine as Shell, showing } from "../gen/app__shell.effect.vibe";
import { Machine as Speaker } from "../gen/app__voice__output.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { Views } from "../src/assistant/views.vibe";
import { type ScreenOperation, screenAction, screenReadCommand, screenReadReply, screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { runBrowserControl } from "../src/browser/agent.vibe";
import { Pages, inputOf, openFindFromMenu, toggleDesktopSite } from "../src/browser/browser.vibe";
import browser from "../src/browser/index.tsx";
import { PageReading, reviewPage, SENSITIVE_READING_MESSAGE } from "../src/browser/reading.vibe";
import { offerNativeHandoff, offerShare } from "../src/browser/share.vibe";
import { clearSiteShown, siteShown } from "../src/browser/site.vibe";
import type { Alpha } from "../src/runtime/area.tsx";
import * as From from "../src/runtime/senders.auth.vibe";
import home from "../src/home/index.tsx";
import inbox from "../src/inbox/index.tsx";
import { Offers } from "../src/inbox/suggestion.vibe";
import { say } from "../src/notices/toasts.vibe";
import { TabHost } from "../src/platform/browser.vibe";
import { button, closeAll, drawn, fill, hardware, input, later, layOutNativePage, only, open, openOver, press, pressOnTop, readInboxFirst, seen, typeInto, underAct, until } from "./alpha.tsx";
import { memoryIndexedDB } from "./fakes/indexeddb.ts";
import { prepared } from "./fakes/notes.ts";
import { publish } from "./fakes/platform.ts";
import { scene } from "./fakes/scene.ts";
import { alsoPending, askedPage, textReview } from "./fakes/text-review.ts";
import { fakeWorld } from "./fakes/world.vibe";
import { bindDirect, deviceReceipts, proposeDirect } from "./review-support.tsx";
import { isScreenTargetProtected, seeScreen } from "../src/assistant/screen-dom.ts";

underAct();
afterEach(closeAll);

type BrowserRuntime = ReturnType<typeof browser.runtime>;

/** The tab the Browser shows. */
const selectedTab = (runtime: BrowserRuntime) => runtime.runSync(Effect.map(Effect.flatMap(Tabs, (m) => m.get()), (s) => s.selected));

/** The page `tab` shows: by default the selected tab's. */
const selectedPage = (runtime: BrowserRuntime, tab = selectedTab(runtime)) => runtime.runSync(Effect.flatMap(Pages, (pages) => pages.of(tab)));

/** Alpha on an Alpha image with the Browser on screen. */
/** Whether the phone gives a touch at (x, y) to the page, as `HostRect.pageOwnsPoint` decides it below Alpha. */
function pageOwns(shown: { shown?: { x: number; y: number; width: number; height: number }; hostRects: readonly { x: number; y: number; width: number; height: number; cornerRadius: number }[] }, x: number, y: number): boolean {
  const page = shown.shown;
  if (page === undefined || x < page.x || y < page.y || x >= page.x + page.width || y >= page.y + page.height) return false;
  return !shown.hostRects.some((rect) => {
    if (x < rect.x || x > rect.x + rect.width || y < rect.y || y > rect.y + rect.height) return false;
    const radius = Math.min(rect.cornerRadius, rect.width / 2, rect.height / 2);
    const cx = Math.min(Math.max(x, rect.x + radius), rect.x + rect.width - radius), cy = Math.min(Math.max(y, rect.y + radius), rect.y + rect.height - radius);
    return (x - cx) ** 2 + (y - cy) ** 2 <= radius ** 2;
  });
}

async function onBrowser(world = { ...scene(), phone: true, image: true }, notices = false) {
  const running = await open(world, notices ? only("home", "notice", "view:Browser") : only("home", "view:Browser"));
  await until(running.alpha, home.runtime(running.alpha), Home, (h) => h.tiles.load.status === "Loaded");
  const runtime = browser.runtime(running.alpha);
  await press("Browser");
  return { ...running, world, runtime };
}

/** The Browser opened from Home, once its tabs are read back. */
async function onHydratedBrowser(world = { ...scene(), phone: true, image: true }) {
  const opened = await onBrowser(world);
  await until(opened.alpha, opened.runtime, Tabs, (s) => s.hydrated);
  return opened;
}

/** Ask Alpha and the Browser on `world`, once Ask Alpha's composer is open and its conversation ready. */
async function askingBeside(world: ReturnType<typeof scene>) {
  const { alpha } = await open(world, only("home", "assistant", "view:Browser"));
  const ask = assistant.runtime(alpha);
  const runtime = browser.runtime(alpha);
  await until(alpha, ask, Composer, (s) => s.slot === "Open");
  await until(alpha, ask, Conversation, (s) => s.ready);
  return { alpha, ask, runtime };
}

/** The Browser opened from Home with Ask Alpha mounted beside it, once its tabs are read back. */
async function browserBeside(world: ReturnType<typeof scene>) {
  const { alpha, runtime } = await askingBeside(world);
  await press("Browser");
  await until(alpha, runtime, Tabs, (s) => s.hydrated);
  return { alpha, runtime };
}

/** The agent's BROWSER_OPEN of `url`, for the view that asked as `metadata` names it, marked to open at once when the owner's whole message asked for it. */
const openAction = (url: string, metadata: unknown, atOnce = false) => ({
  action: "BROWSER_OPEN",
  data: { actionName: "BROWSER_OPEN", mode: "open", operation: { type: "browser_navigate", url }, clientId: String((metadata as { viewClientId?: unknown }).viewClientId), atOnce },
});

// spec/app/settings/preferences.md, "Alpha shares the phone's location, the Browser page open, or Telegram, Slack or Signal screen context with a chat turn, and changes Gmail, Calendar or Drive, only when the phone read that the owner allowed it"
async function sharePage(alpha: Alpha, on: boolean) {
  await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Preferences, (prefs) => prefs.send({ type: "setShare", share: "BrowserPage", on, at: 0 }, From.owner))));
  await until(alpha, alpha.runtime, Preferences, (s) => allows(s, "BrowserPage") === on);
}

/** Send `text` from Ask Alpha's composer, and wait until its reply completes. */
async function sendFromComposer(alpha: Alpha, ask: ReturnType<typeof assistant.runtime>, text: string) {
  const composer = () => document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
  const turn = (await ask.runPromise(Effect.flatMap(Conversation, (c) => c.get()))).turn.send.id + 1;
  await drawn(() => vi.waitFor(() => expect(composer()).not.toBeNull()));
  if (composer()?.hidden) await press("Type");
  await fill("Message Alpha", text);
  await press("Send");
  await until(alpha, ask, Conversation, (c) => c.turn.send.id === turn && c.turn.reply === "Complete");
}

/** Alpha on an Alpha image with the Browser on screen and Ask Alpha's bar over it. */
async function askingOnBrowser(world = { ...scene(), phone: true, image: true }) {
  const running = await open(world, only("home", "assistant", "notice", "view:Browser"));
  await until(running.alpha, home.runtime(running.alpha), Home, (h) => h.tiles.load.status === "Loaded");
  const runtime = browser.runtime(running.alpha);
  await press("Browser");
  await until(running.alpha, runtime, Tabs, (s) => s.hydrated);
  const asking = assistant.runtime(running.alpha);
  await until(running.alpha, asking, Conversation, (c) => c.ready && c.context.showing.tag === "App");
  return { ...running, world, runtime, asking };
}

/** Ask Alpha from the bar over the Browser, and wait for the reply to end. */
async function ask(running: Pick<Awaited<ReturnType<typeof askingOnBrowser>>, "alpha" | "asking" | "world">, text: string) {
  const { alpha, asking, world } = running;
  world.ask.metadata = [];
  await drawn(() => {
    const box = [...document.querySelectorAll("textarea")].find((one) => one.getAttribute("aria-label") === "Message Alpha");
    if (!box) throw new Error("no composer");
    typeInto(box, text);
  });
  await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await until(alpha, asking, Conversation, (c) => c.turn.reply === "Complete" && (world.ask.metadata?.length ?? 0) > 0);
  return world.ask.metadata?.[0] as {
    screen?: ScreenDescription;
    observation?: { view?: string; selectedObject?: { kind?: string; id?: string; revision?: string } };
    browserPage?: { url?: string; title?: string; text?: string; withheld?: string; selection?: string; links?: readonly { text: string; url: string }[]; tabId?: string; revision?: string };
  } | undefined;
}

async function committedAddress(runtime: ReturnType<typeof browser.runtime>, tabs: ReturnType<typeof scene>["browser"]["tabs"]) {
  const state = await runtime.runPromise(Effect.flatMap(Tabs, (model) => model.get()));
  const tab = tabs.get(`tab${state.selected}`);
  return state.agent === 0 && tab?.committed ? tab.history[tab.at] : undefined;
}

const go = (text: string, kind: "normal" | "private" = "normal") => drawn(async () => {
  if (kind === "private") {
    await press("Menu");
    await pressOnTop("New private tab");
  } else if (!document.querySelector('input[aria-label="Address"]')) {
    await press(/^Edit address/);
  }
  await fill("Address", text);
  const form = document.querySelector<HTMLFormElement>("form[role=search]");
  if (!form) throw new Error("no address field");
  form.requestSubmit();
});

/** Go to `text` in a `kind` tab and wait until its page is shown over HTTPS: the tab and its page. */
async function goSecure(alpha: Alpha, runtime: BrowserRuntime, text: string, kind: "normal" | "private" = "normal") {
  await go(text, kind);
  const tab = selectedTab(runtime);
  const page = selectedPage(runtime, tab);
  await until(alpha, page, Page, (p) => p.phase === "Shown" && p.secure);
  return { tab, page };
}

async function openFindBar(alpha: Alpha, runtime: BrowserRuntime, tab: number, page: ReturnType<typeof selectedPage>) {
  await press("Menu");
  expect(await runtime.runPromise(openFindFromMenu(tab))).toBe(true);
  await until(alpha, page, Page, (p) => p.finding);
}

const placeNative = () => {
  const surface = document.querySelector<HTMLElement>("[data-alpha-browser-page]");
  if (!surface) throw new Error("Browser has no native page slot");
  Object.defineProperty(surface, "getBoundingClientRect", { value: () => new DOMRect(0, 104, 390, 650) });
};

/** Open the history range with the keyboard and pick the named option. */
const historyRange = async (label: string) => {
  const trigger = button("Time range");
  await drawn(() => trigger?.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowDown", bubbles: true, cancelable: true })));
  await pressOnTop(label);
  await vi.waitFor(() => expect(trigger?.textContent).toBe(label));
};

/** The Clear history button under the time range, not the trash button that opens it. */
const clearHistoryOver = () => drawn(() => {
  const found = [...document.querySelectorAll("[role=group][aria-label='Clear history options'] button")].find((one) => one.textContent === "Clear history");
  if (!(found instanceof HTMLButtonElement)) throw new Error("no Clear history under the time range");
  found.click();
});

const libraryTab = (name: "History" | "Bookmarks") => drawn(() => {
  const tab = button(name);
  if (!tab) throw new Error(`no Library tab ${name}`);
  tab.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, button: 0 }));
});

async function askResetBrowserData(alpha: Alpha, runtime: BrowserRuntime) {
  await press("Menu");
  await press("Library, bookmarks and history");
  await libraryTab("History");
  await press("Clear history");
  await press("Reset browser data");
  await until(alpha, runtime, Tabs, (s) => s.erasing === "Asked" && s.layer === "Uncovered");
}

const askClearAll = async (alpha: Awaited<ReturnType<typeof onBrowser>>["alpha"], runtime: ReturnType<typeof browser.runtime>, choice: "Cancel" | "Clear data") => {
  if (!button("Reset browser data")) {
    await press("Menu");
    await press("Library, bookmarks and history");
    await libraryTab("History");
    await press("Clear history");
  }
  await press("Reset browser data");
  await until(alpha, runtime, Tabs, (s) => s.erasing === "Asked");
  await press(choice);
  await until(alpha, runtime, Tabs, (s) => s.erasing === "Kept");
};

async function openHydratedPhoneBrowser() {
  const world = { ...scene(), phone: true, image: true };
  return { ...(await onHydratedBrowser(world)), world };
}

describe("The Browser on a phone", () => {
  it("Opens the saved Library (spec/app/browser/library.md, \"Story: Keep bookmarks\"; spec/app/browser/library.md, \"Story: Look back through history\"; spec/app/browser/address.md, \"Story: Go where I typed\")", async () => {
    const { alpha, runtime, world, asking } = await askingOnBrowser();
    // spec/app/browser/address.md, "A tab with no page says "Search or address" in its bar, a private tab as a normal one, and only the private mark tells them apart"
    expect(button(/^Edit address/)?.textContent).toBe("Edit addressSearch or address");
    await press(/^Edit address/);
    await until(alpha, runtime, Library, (s) => s.read.status === "Loaded");
    const suggestions = () => document.querySelector("[aria-label='Address suggestions']");
    expect(suggestions()?.textContent).toContain("/on-device-agents");
    await drawn(() => fill("Address", "keys"));
    expect(suggestions()?.textContent).toContain("/keys-in-hardware");
    expect(suggestions()?.textContent).not.toContain("/on-device-agents");
    await press("Cancel editing");
    await press("Menu");
    await until(alpha, runtime, Library, (s) => s.read.status === "Loaded");
    await press("Bookmark");
    await until(alpha, runtime, Library, (s) => s.notice === "NotSecure");
    expect(world.browser.bookmarks.map((one) => one.url)).toEqual(["https://enclave.example/keys-in-hardware"]);
    await press("Library, bookmarks and history");
    await until(alpha, runtime, Library, (s) => s.read.status === "Loaded");
    await libraryTab("History");
    expect([...document.querySelectorAll("button")].some((row) => row.textContent?.includes("news.example/on-device-agents"))).toBe(true);
    // spec/app/browser/library.md, "The Library lists every bookmark and every page of history, one plain list each, with no search and no day headings"
    const listed = () => document.querySelector("[role=tabpanel][data-state=active]");
    expect([listed()?.querySelectorAll("input, [role=search], h2, h3").length, listed()?.querySelectorAll("li").length])
      .toEqual([0, runtime.runSync(Library.use((machine) => machine.get())).history]);
    await libraryTab("Bookmarks");
    const bookmark = [...document.querySelectorAll("button")].find((row) => row.textContent?.includes("Keys in the chip"));
    if (!bookmark) throw new Error("saved bookmark is missing");
    await drawn(() => bookmark.click());
    const page = selectedPage(runtime);
    await until(alpha, page, Page, (s) => s.phase === "Shown");
    expect([...world.browser.tabs.values()].map((one) => one.history[one.at])).toEqual(["https://enclave.example/keys-in-hardware"]);

    await press("Menu");
    await press("Bookmarked");
    await until(alpha, runtime, Library, (s) => s.job === "Idle" && s.marks === 0);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Uncovered");
    expect(world.browser.bookmarks).toEqual([]);
    await press("Menu");
    await press("Bookmark");
    await until(alpha, runtime, Library, (s) => s.job === "Idle" && s.marks === 1);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Uncovered");
    expect(world.browser.bookmarks.map((one) => one.url)).toEqual(["https://enclave.example/keys-in-hardware"]);

    await press("Menu");
    await press("Library, bookmarks and history");
    await until(alpha, runtime, Library, (s) => s.read.status === "Loaded");
    const remove = [...document.querySelectorAll("button")].find((row) => row.getAttribute("aria-label")?.startsWith("Remove bookmark "));
    if (!remove) throw new Error("bookmark removal control is missing");
    await drawn(() => remove.click());
    await until(alpha, runtime, Library, (s) => s.job === "Idle" && s.marks === 0);
    expect(world.browser.bookmarks).toEqual([]);

    await libraryTab("History");
    const kept = "https://enclave.example/keys-in-hardware";
    const other = "https://tables.example/nopa";
    await press("Remove from history The case for on-device agents");
    await later(alpha, 2000);
    await until(alpha, runtime, Library, (s) => s.job === "Idle" && s.history === 2);
    expect(world.browser.saved.history).toEqual([kept, other]);

    // spec/app/browser/library.md, "Clearing history asks first, and can be cancelled"
    await press("Clear history");
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    layOutNativePage((node) => {
      if (node.matches("[role=listbox]")) return new DOMRect(20, 100, 320, 300);
      if (node.matches("[role=option]") && node.parentElement) {
        const row = [...node.parentElement.children].indexOf(node);
        return new DOMRect(20, 100 + row * 48, 320, 48);
      }
      return undefined;
    });
    const shown = (words?: string) => {
      const { context, observing } = asking.runSync(Effect.flatMap(Conversation, (machine) => machine.get()));
      return screenShown("browser", context.revision, context.sensitive, observing, false, words);
    };
    const selectedRange = () => shown()?.description.controls.find(({ label }) => label === "Time range");
    const actOnRange = async (operation: ScreenOperation) => {
      const words = operation.type === "screen_fill" ? `Fill ${operation.label} with ${operation.value}` : `Press ${operation.label}`;
      const visit = screenVisit(shown(words), words);
      const run = () => asking.runPromise(screenAction(operation, () => Promise.resolve(true), false, visit));
      let receipt: ReturnType<typeof run> | undefined;
      await drawn(() => { receipt = run(); });
      await later(alpha, 150);
      return receipt;
    };
    const range = { type: "screen_fill", label: "Time range" } as const;
    const openRange = { type: "screen_press", label: "Time range" } as const;
    const chooseWeek = { type: "screen_press", label: "Last week" } as const;
    expect(selectedRange()).toMatchObject({ role: "field", value: "Last 15 minutes" });
    expect(await actOnRange({ ...range, value: "Last day" })).toEqual({ kind: "applied" });
    for (const value of ["Last w", "week"]) {
      expect(await actOnRange({ ...range, value })).toMatchObject({ kind: "refused" });
    }
    expect(selectedRange()?.value).toBe("Last day");
    expect(shown("Press Time range")?.description.controls).toContainEqual({ role: "button", label: "Time range" });
    expect(await actOnRange(openRange)).toEqual({ kind: "applied" });
    const options = shown("Press Last week");
    expect(options?.description.controls).toContainEqual({ role: "option", label: "Last day", value: "selected" });
    const visit = screenVisit(options, "Press Last week");
    expect(screenRunNow(chooseWeek, false, visit)).toBe("ControlRunsNow");
    expect(await actOnRange({ type: "screen_press", label: "Close Time range" })).toEqual({ kind: "applied" });
    expect(selectedRange()?.value).toBe("Last day");
    expect(await actOnRange(openRange)).toEqual({ kind: "applied" });
    expect(screenRunNow(chooseWeek, false, visit)).toBe("ControlNotRun");
    expect(await actOnRange(chooseWeek)).toEqual({ kind: "applied" });
    expect(selectedRange()?.value).toBe("Last week");
    expect(runtime.runSync(Library.use((machine) => machine.get()))).toMatchObject({ confirming: false, history: 2, job: "Idle" });
    expect(world.browser.saved.history).toEqual([kept, other]);
    await historyRange("All time");
    await clearHistoryOver();
    await until(alpha, runtime, Library, (s) => s.confirming);
    await hardware("back");
    await until(alpha, runtime, Library, (s) => !s.confirming);
    expect(world.browser.saved.history).toEqual([kept, other]);

    const entered = Promise.withResolvers<void>();
    const release = Promise.withResolvers<void>();
    world.browser.beforeSave = async (snapshot) => {
      if (snapshot.history.length > 0) return;
      entered.resolve();
      await release.promise;
    };
    try {
      await clearHistoryOver();
      await pressOnTop("Clear history");
      await later(alpha, 2000);
      await entered.promise;
      await press("Back to page");
      const load = page.runSync(Page.use((machine) => machine.get())).load;
      await go(kept);
      await until(alpha, page, Page, (s) => s.phase === "Shown" && s.load > load);
    } finally { release.resolve(); }
    await until(alpha, runtime, Library, (s) => s.job === "Idle" && s.history === 1);
    await later(alpha, 2000);
    await until(alpha, runtime, Tabs, (s) => !s.stale && !s.writing);
    expect(world.browser.saved.history).toEqual([kept]);
  });

  it("Open a page and watch it load (spec/app/browser/address.md, \"Story: Go where I typed\"; spec/app/browser/address.md, \"Story: Watch a page load\"; spec/app/browser/address.md, \"Story: Find in page\"; spec/app/browser/share.md, \"Story: Share the page\")", async () => {
    const { alpha, runtime, world } = await onBrowser();
    // spec/app/browser/index.md, "A launch reads the saved session, and may ask again after a failed read"
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    const startSearch = () => document.querySelector<HTMLInputElement>('input[aria-label="Search Google or type a URL"]');
    expect([
      world.browser.calls.includes("browsingState"),
      Boolean(document.querySelector('[role="img"][aria-label="Google"]')),
      Boolean(startSearch()),
    ]).toEqual([true, true, true]);

    // spec/app/browser/address.md, "Submitting text opens it, searches for it or says why not, and blank text is not submitted"
    const history = [...world.browser.tabs.values()].map((one) => [...one.history]);
    await fill("Search Google or type a URL", "https://owner:example@private.example");
    await drawn(() => { startSearch()?.form?.requestSubmit(); });
    expect(document.querySelector("[role='alert']")?.textContent).toContain("Remove the username or password from this address.");
    expect([...world.browser.tabs.values()].map((one) => one.history)).toEqual(history);
    await press("Clear search");
    expect(document.querySelector("[role='alert']")).toBeNull();

    await go("https://owner:example@private.example");
    expect(document.querySelector("[role='alert']")?.textContent).toContain("Remove the username or password from this address.");
    expect([...world.browser.tabs.values()].map((one) => one.history)).toEqual(history);
    await press("Cancel editing");
    expect(document.querySelector("[role='alert']")).toBeNull();
    // spec/app/browser/address.md, "Only the latest load of the page commits it or fails it"; spec/app/browser/address.md, "The secure mark shows only on a page that committed over HTTPS"; spec/app/browser/address.md, "The secure mark is drawn only in the phone's own Browser, beside a page that committed over HTTPS"
    const { tab, page } = await goSecure(alpha, runtime, "news.example/on-device-agents");
    expect([...world.browser.tabs.values()].map((one) => one.history)).toEqual([["https://news.example/on-device-agents"]]);
    expect(Boolean(document.querySelector("[aria-label='Secure connection']"))).toBe(true);

    placeNative();
    await press("Menu");
    await press("Share");
    await until(alpha, runtime, Share, (s) => s.sent === 1 && s.delivery.tag === "NoDelivery");
    expect(world.browser.shared.map(({ id, url, navigation }) => [id, url, navigation])).toEqual([
      [`tab${tab}`, "https://news.example/on-device-agents", "1"],
    ]);
    await press("Menu");
    const binding = runtime.runSync(Effect.map(TabHost, (h) => h.session.pageBinding(`tab${tab}`)));
    await runtime.runPromise(offerShare("Copy", binding));
    await until(alpha, runtime, Share, (s) => s.notice === "Copied");
    expect(world.settings.copied).toEqual(["https://news.example/on-device-agents"]);

    // spec/app/browser/site.md, "Clearing a site's data needs a loaded site, and runs one at a time"; spec/app/browser/site.md, "Cleared data remembers the site that was cleared; a clearing that fails changes nothing"
    const clearable = runtime.runSync(siteShown());
    expect(clearable?.host).toBe("news.example");
    expect(world.browser.calls.includes("clearSiteData")).toBe(false);
    expect(await runtime.runPromise(clearSiteShown(clearable!))).toBe(true);
    await until(alpha, runtime, Site, (s) => s.clear === 1 && !s.clearing);
    expect(world.browser.calls.includes("clearSiteData")).toBe(true);

    // spec/app/browser/address.md, "Typing searches the page, and clearing the text clears the search"; spec/app/browser/address.md, "Only the answer to the latest search counts"
    await openFindBar(alpha, runtime, tab, page);
    await fill("Find in page", "agent");
    const status = () => document.querySelector('[role="search"][aria-label="Find in page"] [role="status"]')?.textContent;
    await drawn(() => vi.waitFor(() => expect(status()).toBe("1 of 4")));
    await press("Next match");
    await drawn(() => vi.waitFor(() => expect(status()).toBe("2 of 4")));
    await press("Previous match");
    await drawn(() => vi.waitFor(() => expect(status()).toBe("1 of 4")));
    await fill("Find in page", "absent");
    await drawn(() => vi.waitFor(() => expect(status()).toBe("No matches")));
    // spec/app/browser/address.md, "Closing the find bar clears the search"
    await press("Close find in page");
    await until(alpha, page, Page, (p) => !p.finding && p.matches === 0);

    // spec/app/browser/address.md, "Back and forward move through the tab's own pages"
    await go("enclave.example/keys-in-hardware");
    await until(alpha, page, Page, (p) => p.phase === "Shown" && p.behind === 1);
    await hardware("back");
    await until(alpha, page, Page, (p) => p.phase === "Shown" && p.behind === 0 && p.ahead === 1);
    expect([...world.browser.tabs.values()].map((one) => one.history[one.at])).toEqual(["https://news.example/on-device-agents"]);

    // spec/app/browser/address.md, "Text that is too long, or names a user or a password, is refused; an http or https address opens when it has a host; anything else is a search unless it reads as a host"
    await go("on device agents");
    await until(alpha, page, Page, (p) => p.phase === "Shown" && p.behind === 1);
    expect([...world.browser.tabs.values()].map((one) => one.history.at(-1))).toEqual(["https://www.google.com/search?q=on%20device%20agents"]);
  });

  it('Searches Google directly from the new tab start view (spec/app/browser/address.md, "Story: Go where I typed")', async () => {
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const world = { ...scene(), phone: true, image: true };
    const query = { type: "screen_fill", label: "Search Google or type a URL", value: "orchid care" } as const;
    const clear = { type: "screen_press", label: "Clear search" } as const;
    const search = { type: "screen_press", label: "Search" } as const;
    const edit = textReview(world.notes.owner, "fill-new-tab", query);
    world.telephony.textReview = edit;
    const running = await askingOnBrowser(world);
    const { alpha, runtime } = running;
    const searchInput = () => input(query.label);
    expect([Boolean(document.querySelector('[role="img"][aria-label="Google"]')), Boolean(searchInput())]).toEqual([true, true]);

    world.ask.nextReplyChunks = ["Filling the search field."];
    world.ask.nextActions = () => bindDirect(world, edit);
    await ask(running, `Fill ${query.label} with ${query.value}`);
    await deviceReceipts(alpha, edit).toContainEqual(expect.objectContaining({ operationId: edit.proposal.id, outcome: "applied" }));
    expect(searchInput()?.value).toBe(query.value);
    const shown = screenShown("browser", 1, false, true, false, "Press Search");
    expect(JSON.stringify(shown?.description)).not.toContain(query.value);
    const earlier = screenVisit(shown, "Press Search");
    expect(screenRunNow(query, false, earlier)).toBe("ControlRunsNow");
    expect(screenRunNow(clear, false, earlier)).toBe("ControlRunsNow");
    expect(screenRunNow(search, false, earlier)).toBe("ControlNeedsReview");
    expect(screenRunNow(search, true, earlier)).toBe("ControlRunsNow");
    await fill(query.label, "owner draft");
    expect(screenRunNow(query, false, earlier)).toBe("ControlNotRun");
    expect(screenRunNow(clear, false, earlier)).toBe("ControlNotRun");
    expect(screenRunNow(search, true, earlier)).toBe("ControlNotRun");
    await fill(query.label, query.value);
    expect(screenRunNow(search, true, earlier)).toBe("ControlNotRun");
    world.ask.nextReplyChunks = ["Clearing the search field."];
    world.ask.nextActions = proposeDirect(world, edit, "clear-new-tab", clear);
    const turn = await ask(running, "Press Clear search");
    expect(JSON.stringify(turn?.screen)).not.toContain(query.value);
    await deviceReceipts(alpha, edit).toContainEqual(expect.objectContaining({ operationId: "clear-new-tab", outcome: "applied" }));
    expect(searchInput()?.value).toBe("");
    await fill(query.label, "pixel 10a");
    await press("Search");
    const tab = selectedTab(runtime);
    const page = selectedPage(runtime, tab);
    await until(alpha, page, Page, (p) => p.phase === "Shown" && p.secure);
    expect([...world.browser.tabs.values()].map((one) => one.history)).toEqual([["https://www.google.com/search?q=pixel%2010a"]]);
  });

  it.each([
    "https://enclave.example/keys-in-hardware",
    "https://news.example/on-device-agents",
  ])(`Keeps site data if the page moves to %s while clearing is reviewed (spec/app/browser/site.md, "Clearing a site's data needs a loaded site, and runs one at a time")`, async (target) => {
    const { alpha, runtime, world } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    const { tab, page } = await goSecure(alpha, runtime, "news.example/on-device-agents");
    const initial = page.runSync(Effect.flatMap(Page, (m) => m.get()));
    const clearable = runtime.runSync(siteShown());
    expect(clearable?.host).toBe("news.example");
    await drawn(() => { world.browser.navigateFromPage?.(`tab${tab}`, target); });
    await until(alpha, page, Page, (p) => p.phase === "Shown" && p.load > initial.load);
    expect(await runtime.runPromise(clearSiteShown(clearable!))).toBe(false);
    expect(world.browser.calls).not.toContain("clearSiteData");
    expect(runtime.runSync(Effect.flatMap(Site, (m) => m.get())).clear).toBe(0);
  });

  it("Draws the find bar over the full-size page (spec/app/browser/address.md, \"The find bar opens over a shown page\")", async () => {
    const { alpha, runtime, world } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    layOutNativePage((node) => {
      if (node.hasAttribute("data-alpha-browser-page")) return node.classList.contains("top-12.5") ? new DOMRect(0, 154, 390, 600) : new DOMRect(0, 104, 390, 650);
      if (node.matches('[role="search"][aria-label="Find in page"]')) return new DOMRect(10, 106, 370, 52);
      return undefined;
    });
    const { tab, page } = await goSecure(alpha, runtime, "news.example/on-device-agents");
    const full = { id: `tab${tab}`, x: 0, y: 104, width: 390, height: 650 };
    await drawn(() => vi.waitFor(() => expect(world.browser.shown).toEqual(full)));
    // spec/app/browser/address.md, "The find bar opens over a shown page": a shown page is drawn below Alpha, whose surface clears over it, so Ask Alpha's bar is drawn over the page
    expect([world.browser.layer, world.browser.hostRects]).toEqual(["below-host", []]);
    expect(document.documentElement.dataset.alphaBrowserUnder).toBe("");

    await press("Menu");
    // spec/app/browser/index.md, "One layer at a time covers the page, and Back uncovers it": the page stays drawn behind the menu, all of it Alpha's to touch
    await drawn(() => vi.waitFor(() => expect([world.browser.layer, world.browser.hostRects]).toEqual(["below-host", [{ x: 0, y: 104, width: 390, height: 650, cornerRadius: 0 }]])));
    expect(world.browser.shown).toEqual(full);
    expect(await runtime.runPromise(openFindFromMenu(tab))).toBe(true);
    await until(alpha, page, Page, (p) => p.finding);
    // spec/app/browser/address.md, "The find bar opens over a shown page"
    await drawn(() => vi.waitFor(() => expect([world.browser.layer, world.browser.hostRects]).toEqual(["below-host", [{ x: 10, y: 106, width: 370, height: 52, cornerRadius: 0 }]])));
    expect(world.browser.shown).toEqual(full);
    expect(document.documentElement.dataset.alphaBrowserUnder).toBe("");
    expect(["top", "bottom"].map((side) => document.documentElement.style.getPropertyValue(`--alpha-browser-under-${side}`))).toEqual(["104px", "754px"]);
    // spec/app/browser/address.md, "The find bar opens over a shown page": only the bar is Alpha's to touch; beside it and just under it, where its shadow falls, the touch reaches the page
    expect([[200, 130], [5, 130], [385, 130], [200, 170], [200, 600]].map(([x, y]) => pageOwns(world.browser, x ?? 0, y ?? 0))).toEqual([false, true, true, true, true]);

    // spec/app/browser/address.md, "The find bar opens over a shown page": all of the page is Alpha's while Ask Alpha is raised over it
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "raise", detent: "Sheet" }))));
    await drawn(() => vi.waitFor(() => expect([world.browser.layer, world.browser.hostRects]).toEqual(["below-host", [{ x: 0, y: 104, width: 390, height: 650, cornerRadius: 0 }]])));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }, (before) => before.assistant === "Sheet"))));
    await drawn(() => vi.waitFor(() => expect(world.browser.hostRects).toEqual([{ x: 10, y: 106, width: 370, height: 52, cornerRadius: 0 }])));

    await press("Close find in page");
    await until(alpha, page, Page, (p) => !p.finding);
    await drawn(() => vi.waitFor(() => expect([world.browser.layer, world.browser.hostRects]).toEqual(["below-host", []])));
    expect(world.browser.shown).toEqual(full);
    expect(document.documentElement.dataset.alphaBrowserUnder).toBe("");
  });

  async function openFindBelowHost(alpha: Awaited<ReturnType<typeof onBrowser>>["alpha"], runtime: Awaited<ReturnType<typeof onBrowser>>["runtime"], extra?: (node: Element) => DOMRect | undefined) {
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    layOutNativePage((node) => {
      if (node.hasAttribute("data-alpha-browser-page")) return new DOMRect(0, 104, 390, 650);
      if (node.matches('[role="search"][aria-label="Find in page"]')) return new DOMRect(10, 106, 370, 52);
      return extra?.(node);
    });
    const { tab, page } = await goSecure(alpha, runtime, "news.example/on-device-agents");
    await openFindBar(alpha, runtime, tab, page);
  }

  it("Measures Alpha's chrome again while it changes over a page below Alpha (spec/app/browser/address.md, \"The find bar opens over a shown page\")", async () => {
    const { alpha, runtime, world } = await onBrowser(undefined, true);
    await openFindBelowHost(alpha, runtime, (node) =>
      node.matches("[data-host-chrome]") && node.textContent === "Saved" ? new DOMRect(95, 170, 200, 48) : undefined);
    const bar = { x: 10, y: 106, width: 370, height: 52, cornerRadius: 0 };
    await drawn(() => vi.waitFor(() => expect([world.browser.layer, world.browser.hostRects]).toEqual(["below-host", [bar]])));

    // spec/app/browser/address.md, "The find bar opens over a shown page": a toast that appears over the page is Alpha's to touch at once
    await drawn(() => alpha.runtime.runPromise(say("Saved")));
    await drawn(() => vi.waitFor(() => expect(world.browser.hostRects).toEqual([bar, { x: 95, y: 170, width: 200, height: 48, cornerRadius: 0 }])));
    expect(pageOwns(world.browser, 195, 194)).toBe(false);

    // spec/app/browser/address.md, "The find bar opens over a shown page": once it has gone, its place is the page's again
    await later(alpha, 1_900);
    await drawn(() => vi.waitFor(() => expect(world.browser.hostRects).toEqual([bar])));
    expect(pageOwns(world.browser, 195, 194)).toBe(true);
  });

  it("Keeps Home hidden under a page below Alpha (spec/app/browser/address.md, \"The find bar opens over a shown page\")", async () => {
    const { alpha, runtime, world } = await onBrowser();
    await openFindBelowHost(alpha, runtime);
    await drawn(() => vi.waitFor(() => expect(world.browser.layer).toBe("below-host")));
    // spec/app/browser/address.md, "The find bar opens over a shown page": while the page is below, Home's layer is never drawn over it, even as the Browser rises over Home
    const home = document.querySelector("[data-alpha-home-layer]");
    expect(home?.className).toMatch(/(^|\s)(invisible|in-data-\[alpha-browser-under\]:invisible)(\s|$)/);
    expect(document.documentElement.dataset.alphaBrowserUnder).toBe("");
  });

  it('Explains unavailable Android page reading (spec/app/browser/reading.md, "An explicit reading starts from the current committed HTTPS page")', async () => {
    const world = { ...scene(), phone: true, image: true };
    world.browser.readingAvailable = false;
    const { alpha, runtime } = await onHydratedBrowser(world);
    await goSecure(alpha, runtime, "https://example.test/article");
    placeNative();
    await press("Menu");
    await vi.waitFor(() => expect(document.querySelector('[role="note"][aria-label="Page reading unavailable"]')?.textContent).toContain("Android System WebView"));
    expect(button("Read aloud")).toBeUndefined();
    await runtime.runPromise(reviewPage(selectedTab(runtime), "OnPhone"));
    await until(alpha, runtime, Reader, (state) => state.phase === "Unavailable");
    expect(world.voice.spokenPages).toEqual([]);
  });

  it.each(["normal", "private"] as const)("Reads the selected page aloud through the phone's opaque approval (spec/app/browser/reading.md, \"Story: Hear the page read aloud\") on a %s tab", async (kind) => {
    const world = { ...scene(), phone: true, image: true };
    let reviewOwner: string | undefined;
    let reviewSession: string | undefined;
    world.browser.reviewReading = (page) => {
      expect(page).toMatchObject({ url: "https://example.test/article", execution: "device" });
      reviewOwner = page.ownerId;
      reviewSession = page.sessionId;
      return Promise.resolve({ readingToken: "on-device-review" });
    };
    const { alpha, runtime } = await browserBeside(world);
    const { tab } = await goSecure(alpha, runtime, "https://example.test/article", kind);
    placeNative();
    const readPage = async () => {
      await press("Menu");
      await until(alpha, runtime, Tabs, (state) => state.layer === "Menu" && state.selected === tab);
      await pressOnTop("Read aloud");
    };
    const speaking = assistant.runtime(alpha);
    const cancellations = () => world.browser.calls.filter((call) => call === "cancelReading").length;
    await readPage();
    await until(alpha, speaking, Speaker, (state) => state.text === "Page" && state.stage === "Silent" && !state.retiring);
    expect(speaking.runSync(Speaker.use((machine) => machine.get())).outcome).toBe("Finished");
    await until(alpha, runtime, Reader, (state) => state.phase === "Idle");
    expect(world.voice.spokenPages).toHaveLength(1);
    if (kind === "private") expect(world.browser.saved.history).not.toContain("https://example.test/article");
    expect(world.voice.spoken).toEqual([]);
    const requestId: unknown = expect.any(String);
    expect(world.voice.spokenPages).toEqual([{ readingToken: "on-device-review", ownerId: reviewOwner, sessionId: reviewSession, requestId }]);
    expect(cancellations()).toBe(1);

    world.voice.holdPagePlayback = true;
    await readPage();
    await until(alpha, speaking, Speaker, (state) => state.text === "Page" && state.stage === "Playing");
    const [earlier, active] = world.voice.spokenPages;
    const emit = world.voice.emitLocal;
    if (!earlier || !active || !emit) throw new Error("Missing native Browser playback");
    expect(active.requestId).not.toBe(earlier.requestId);
    // spec/app/browser/reading.md, "Story: Hear the page read aloud": the native dialog stops its reading without navigation.
    await drawn(() => emit("playbackStopped", { requestId: earlier.requestId }));
    expect(speaking.runSync(Speaker.use((machine) => machine.get())).stage).toBe("Playing");
    expect(cancellations()).toBe(1);
    await drawn(() => emit("playbackStopped", { requestId: active.requestId }));
    await until(alpha, speaking, Speaker, (state) => state.stage === "Silent" && !state.retiring);
    await until(alpha, runtime, Reader, (state) => state.phase === "Idle");
    expect(cancellations()).toBe(2);
  });

  it('Shows the Browser menu with Find and attaches the open page as an inline Ask Alpha chip without modal dialogs (spec/app/browser/reading.md, "Story: Ask Alpha about the page"; spec/app/browser/share.md, "Story: Share the page"; spec/app/browser/address.md, "Story: Find in page")', async () => {
    const world = { ...scene(), phone: true, image: true };
    world.browser.pageTitle = (url) => url === "https://example.test/article" ? "Example Article" : undefined;
    let modalReads = 0;
    world.browser.reviewQuestion = () => {
      modalReads += 1;
      return Promise.resolve({ text: "should not be called" });
    };
    let pageMode: "visible" | "sensitive" = "visible";
    world.browser.pageContext = ({ url }) => Promise.resolve(pageMode === "sensitive"
      ? { url, title: "Sign in", withheld: "sensitive-page" }
      : { url, title: "Example Article", text: "Clean article excerpt for Ask Alpha.", truncated: true, pageWorld: true });
    const { alpha } = await open(world, only("home", "assistant", "notice", "view:Browser"));
    const askRuntime = assistant.runtime(alpha);
    const runtime = browser.runtime(alpha);
    await until(alpha, askRuntime, Composer, (s) => s.slot === "Open");
    await until(alpha, askRuntime, Conversation, (s) => s.ready);
    await press("Browser");
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    await goSecure(alpha, runtime, "https://example.test/article", "normal");
    placeNative();

    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    const toolbar = screenVisit(screenShown("browser", 1, false, true, false), "Press Menu");
    const openMenu = { type: "screen_press", label: "Menu" } as const;
    expect(screenRunNow(openMenu, false, toolbar)).toBe("ControlRunsNow");
    await press("Menu");
    expect(screenRunNow(openMenu, true, toolbar)).toBe("ControlNotRun");
    const panel = document.querySelector<HTMLElement>("[role='dialog'][aria-label='Browser menu']");
    if (!panel) throw new Error("Browser menu did not open");
    Object.defineProperty(panel, "getBoundingClientRect", { value: () => new DOMRect(144, 98, 236, 512) });
    const menuItems = [...panel.querySelectorAll("button")].map((item, index) => {
      Object.defineProperty(item, "getBoundingClientRect", { value: () => new DOMRect(150, 104 + 50 * index, 224, 50) });
      return item.getAttribute("aria-label") ?? item.textContent?.trim() ?? "";
    });
    expect(menuItems).toEqual([
      "Reload page",
      "New tab",
      "New private tab",
      "Bookmark",
      "Library, bookmarks and history",
      "Find in page",
      "Share",
      "Password manager",
      "Read aloud",
      "Ask about page",
    ]);
    const menu = screenShown("browser", 1, false, true, false);
    expect(menu?.description.layer).toBe("Browser menu");
    expect(menu?.description.controls.map(({ label }) => label)).toEqual(["Close menu", ...menuItems]);
    const question = screenReadCommand("Which menu is open?", menu);
    if (!question) throw new Error("Expected a local Browser menu reply");
    expect(screenReadReply(question, true)).toBe("Browser menu is open.");
    await pressOnTop("Ask about page");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    expect(screenReadReply(question, true)).not.toContain("Browser menu");
    expect(modalReads).toBe(0);
    expect(document.querySelector("[role='dialog'][aria-label='Ask about selected content']")).toBeNull();
    expect(document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.value).toBe("");
    await drawn(() => vi.waitFor(() => expect(button("Remove Example Article - example.test")).toBeDefined()));

    const lowerAsk = async () => {
      await hardware("back");
      await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Bar");
    };
    const askFromBar = async () => {
      await lowerAsk();
      await press("Menu");
      await pressOnTop("Ask about page");
    };

    await press("Remove Example Article - example.test");
    await drawn(() => vi.waitFor(() => expect(button("Remove Example Article - example.test")).toBeUndefined()));

    await askFromBar();
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    await drawn(() => vi.waitFor(() => expect(button("Remove Example Article - example.test")).toBeDefined()));

    world.ask.metadata = [];
    world.ask.said.length = 0;
    world.ask.nextReplyChunks = ["It summarizes the article."];
    await sendFromComposer(alpha, askRuntime, "What does this say?");
    expect(world.ask.said.at(-1)).toBe("What does this say?");
    const sentMeta = world.ask.metadata.at(-1) as { browserPage?: { url?: string; text?: string } } | undefined;
    expect(sentMeta?.browserPage).toMatchObject({ url: "https://example.test/article", text: "Clean article excerpt for Ask Alpha.", truncated: true, pageWorld: true });
    await drawn(() => vi.waitFor(() => expect(button("Remove Example Article - example.test")).toBeUndefined()));

    // spec/app/assistant/index.md, "An explicit voice mode command can answer on this phone"
    await sharePage(alpha, false);
    await askFromBar();
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    await sendFromComposer(alpha, askRuntime, "Use local voice");
    expect(world.ask.said).toEqual(["What does this say?", "Use local voice"]);
    expect(world.ask.metadata.at(-1)).toMatchObject({ browserPage: { url: "https://example.test/article", text: "Clean article excerpt for Ask Alpha." } });

    pageMode = "sensitive";
    await askFromBar();
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain(SENSITIVE_READING_MESSAGE)));
    expect(button("Remove Example Article - example.test")).toBeUndefined();

    // spec/app/assistant/context.md, "The day and the location go only to a peer that takes them, and a sensitive screen sends no optional field"
    pageMode = "visible";
    await press("Menu");
    await pressOnTop("Ask about page");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    await lowerAsk();
    await goSecure(alpha, runtime, "https://example.test/private-doc", "private");
    await press("Menu");
    expect(button("Ask about page")).toBeUndefined();
    await press("Close menu");
    const turn = (await askRuntime.runPromise(Effect.flatMap(Conversation, (c) => c.get()))).turn.send.id + 1;
    const beforePrivate = world.ask.metadata.length;
    await fill("Message Alpha", "Summarize my attachment");
    await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    await until(alpha, askRuntime, Conversation, (s) => s.turn.send.id === turn);
    await until(alpha, askRuntime, Composer, (s) => s.away === "Free" && !s.unsettled);
    expect(world.ask.metadata).toHaveLength(beforePrivate);
    expect(document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']")?.value).toBe("Summarize my attachment");
    await press("Remove Example Article - example.test");
    await drawn(() => vi.waitFor(() => expect(button("Remove Example Article - example.test")).toBeUndefined()));
    await closeAll();

    vi.stubGlobal("indexedDB", memoryIndexedDB());
    onTestFinished(() => { vi.unstubAllGlobals(); });
    const webWorld = { ...scene(), phone: false, image: false };
    const webApp = await open(webWorld, only("home", "view:Browser"));
    await until(webApp.alpha, home.runtime(webApp.alpha), Home, (s) => s.tiles.load.status === "Loaded");
    await press("Browser");
    const webRuntime = browser.runtime(webApp.alpha);
    await until(webApp.alpha, webRuntime, Tabs, (s) => s.hydrated);
    await go("example.com");
    await drawn(() => {
      const frame = document.querySelector("iframe");
      if (!frame) throw new Error("no web iframe");
      frame.dispatchEvent(new Event("load"));
    });
    await until(webApp.alpha, selectedPage(webRuntime), Page, (p) => p.phase === "Shown");
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const webScreen = screenShown("browser", 1, false, true, false);
    expect(JSON.stringify(webScreen?.description)).not.toContain("example.com");
    expect(screenRunNow({ type: "screen_press", label: "Edit address" }, false, screenVisit(webScreen, "Press Edit address"))).toBe("ControlRunsNow");
    await press("Menu");
    expect(button("Copy link")).toBeDefined();
    expect(button("Share")).toBeUndefined();
  });

  it.each([false, true])('Opens Password manager and returns through Settings (spec/app/settings/index.md, "The owner can open Password manager from the Browser menu") on phone %s', async (phone) => {
    vi.stubGlobal("indexedDB", memoryIndexedDB());
    onTestFinished(() => { vi.unstubAllGlobals(); });
    const world = { ...scene(), phone, image: phone };
    const { alpha } = await open(world, only("home", "view:Browser", "view:Settings"));
    await until(alpha, home.runtime(alpha), Home, (s) => s.tiles.load.status === "Loaded");
    await press("Browser");
    await until(alpha, browser.runtime(alpha), Tabs, (s) => s.hydrated);
    await press("Menu");
    await press("Password manager");
    await until(alpha, alpha.runtime, Settings, (s) => s.page === "BrowserPasswordsPage");
    if (phone) {
      await drawn(() => vi.waitFor(() => expect(button("Unlock")).toBeDefined()));
      await press("Unlock");
      await drawn(() => vi.waitFor(() => expect(button("Add password")).toBeDefined()));
    } else {
      expect(document.body.textContent).toContain("Proton Pass");
      expect(button("Unlock")).toBeUndefined();
    }
    await press("Back to Settings");
    await until(alpha, alpha.runtime, Settings, (s) => s.page === "Top");
    await drawn(() => vi.waitFor(() => expect(world.settings.passwordsUnlocked).toBe(false)));
    expect(world.settings.opened).toEqual([]);
    await hardware("back");
    expect(document.querySelector('input[aria-label="Search Google or type a URL"]')).not.toBeNull();
  });

  it('Only opens a private HTTPS page after the owner confirms it (spec/app/browser/share.md, "Story: Open the page in another browser")', async () => {
    const { alpha, runtime, world } = await onBrowser(undefined, true);
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    await press("Menu");
    expect(await runtime.runPromise(openFindFromMenu(selectedTab(runtime)))).toBe(false);
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("Load a page before finding text in it.")));
    expect(button("Close find in page")).toBeUndefined();
    await later(alpha, 10000);
    await runtime.runPromise(offerNativeHandoff(undefined));
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("Load an HTTPS page before opening another browser.")));
    expect(button("Close menu")).toBeDefined();
    expect(world.browser.handedOff).toEqual([]);
    await press("New private tab");
    await until(alpha, runtime, Tabs, (s) => s.privates.length === 1 && s.layer === "Address");
    await drawn(async () => {
      await fill("Address", "enclave.example/keys-in-hardware");
      document.querySelector<HTMLFormElement>("form[role=search]")?.requestSubmit();
    });
    const selected = runtime.runSync(Effect.flatMap(Tabs, (m) => m.get())).selected;
    const page = runtime.runSync(Effect.flatMap(Pages, (pages) => pages.of(selected)));
    await until(alpha, page, Page, (p) => p.phase === "Shown" && p.secure);
    placeNative();
    const binding = runtime.runSync(Effect.map(TabHost, (h) => h.session.pageBinding(`tab${selected}`, { https: true })));
    await press("Menu");
    expect(screenShown("browser", 1, false, true, false)).toBeUndefined();
    await runtime.runPromise(offerNativeHandoff(binding));
    await until(alpha, runtime, Share, (s) => s.handoff.showing);
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Leave private browsing?");
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("https://enclave.example/keys-in-hardware");
    expect(world.browser.handedOff).toEqual([]);
    await press("Cancel");
    await until(alpha, runtime, Share, (s) => !s.handoff.showing);
    expect(world.browser.handedOff).toEqual([]);

    await runtime.runPromise(offerNativeHandoff(binding));
    await until(alpha, runtime, Share, (s) => s.handoff.showing);
    await press("Choose browser");
    await until(alpha, runtime, Share, (s) => s.confirmed && !s.launching);
    expect(world.browser.handedOff.map(({ url, privateConfirmed }) => [url, privateConfirmed])).toEqual([
      ["https://enclave.example/keys-in-hardware", true],
    ]);
  });

  it("Open, pick and close tabs (spec/app/browser/index.md, \"Story: Open, pick and close tabs\"; spec/app/browser/index.md, \"Story: Clear all browsing data\")", async () => {
    const { alpha, runtime, world } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    await go("news.example/on-device-agents");
    // spec/app/browser/index.md, "A new tab, normal or private, opens on top while fewer than eight are open"
    await press("Menu");
    await press("New private tab");
    // spec/app/browser/shared.md, "Story: Tell normal tabs from private tabs"
    await until(alpha, runtime, Tabs, (s) => s.open.length === 2 && s.privates.length === 1 && s.layer === "Address");
    expect(document.querySelector("[aria-label='Address suggestions']")?.textContent).not.toContain("/on-device-agents");
    // spec/app/browser/address.md, "A tab with no page says "Search or address" in its bar, a private tab as a normal one, and only the private mark tells them apart"
    await press("Cancel editing");
    await until(alpha, runtime, Tabs, (s) => s.layer === "Uncovered");
    expect([button(/^Edit address/)?.textContent, Boolean(button(/^Edit address/)?.querySelector("[aria-label='Private tab']"))]).toEqual(["Edit addressSearch or address", true]);
    await press(/^Edit address/);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Address");
    await drawn(async () => {
      await fill("Address", "enclave.example/keys-in-hardware");
      document.querySelector<HTMLFormElement>("form[role=search]")?.requestSubmit();
    });
    await until(alpha, runtime, Tabs, (s) => s.native.length === 2);
    // spec/app/browser/address.md, "Story: Browse privately"
    const privatePage = selectedPage(runtime, selectedTab(runtime));
    await until(alpha, privatePage, Page, (p) => p.phase === "Shown");
    expect(privatePage.runSync(Page.use((m) => m.get())).kind).toBe("Private");
    expect([...world.browser.tabs.values()].map((one) => one.private)).toEqual([false, true]);
    expect(screenShown("browser", 1, false, true, false)).toBeUndefined();
    // spec/app/browser/index.md, "Picking another open tab shows it and uncovers the page"
    await press(/^Tabs\b/);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Switcher");
    const selected = document.querySelector<HTMLButtonElement>("button[aria-current=true]");
    if (!selected) throw new Error("no active tab card");
    await drawn(() => selected.click());
    await until(alpha, runtime, Tabs, (s) => s.layer === "Uncovered" && s.privates.includes(s.selected));
    await press(/^Tabs\b/);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Switcher");
    const original = [...document.querySelectorAll("button")].find((control) => control.textContent?.startsWith("The case for on-device agents"));
    if (!original) throw new Error("no original tab card");
    await drawn(() => original.click());
    await until(alpha, runtime, Tabs, (s) => s.layer === "Uncovered" && s.selected === s.open[0]);
    // spec/app/browser/index.md, "Closing a tab closes its native tab, shows another open tab if it was the one shown, and leaves one new tab when it was the last"
    await press(/^Tabs\b/);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Switcher");
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    const switcher = screenShown("browser", 2, false, true, false)?.description;
    expect(switcher?.controls.map(({ label }) => label)).toContain("Close current tab");
    expect(JSON.stringify(switcher)).not.toMatch(/enclave\.example|keys-in-hardware|Keys in the chip/u);
    expect(button("Close tab 2, Keys in the chip")).toBeDefined();
    await press("Close current tab");
    await until(alpha, runtime, Tabs, (s) => s.open.length === 1 && s.selected === s.privates[0]);
    expect(world.browser.tabs.size).toBe(1);
    // spec/app/browser/index.md, "Cleared data takes every normal tab and the saved session with it, and keeps the private tabs"
    await hardware("back");
    // spec/app/browser/index.md, "Clearing is asked for from the Library's history, and confirmed or cancelled"
    await askResetBrowserData(alpha, runtime);
    await press("Clear data");
    await until(alpha, runtime, Tabs, (s) => s.erasing === "Kept" && s.privates.length === 1 && s.kept.length === 0);
  });

  it('Keeps WebView links out of device actions while allowing the owner to navigate (spec/app/browser/reading.md, "Story: Ask Alpha about the page")', async () => {
    layOutNativePage(new DOMRect(0, 64, 412, 700));
    const { alpha, runtime, world } = await onHydratedBrowser();
    const { tab, page } = await goSecure(alpha, runtime, "news.example/on-device-agents");
    await expect.poll(() => world.browser.shown?.id).toBe(`tab${tab}`);
    const link = document.querySelector<HTMLAnchorElement>('[data-fake-browser-page] a[href="https://enclave.example/keys-in-hardware"]');
    if (!link) throw new Error("Missing the article link");
    expect(isScreenTargetProtected(link)).toBe(true);
    const offer = screenShown("browser", 1, false, true, false, "Press Hardware-held keys");
    expect(offer?.description.controls.some((one) => one.label === "Hardware-held keys")).toBe(false);
    await drawn(() => link.click());
    await until(alpha, page, Page, (p) => p.phase === "Shown" && p.behind === 1);
    expect(await committedAddress(runtime, world.browser.tabs)).toBe("https://enclave.example/keys-in-hardware");
  });

  it('Hides the native page while Clear browsing data is open (spec/app/browser/index.md, "Story: Clear all browsing data")', async () => {
    layOutNativePage(new DOMRect(0, 52, 390, 680));
    const { alpha, runtime, world } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    const { tab } = await goSecure(alpha, runtime, "news.example/on-device-agents");
    await expect.poll(() => world.browser.shown?.id).toBe(`tab${tab}`);
    await askResetBrowserData(alpha, runtime);
    await expect.poll(() => world.browser.shown).toBeUndefined();
    await press("Cancel");
    await until(alpha, runtime, Tabs, (s) => s.erasing === "Kept");
    await expect.poll(() => world.browser.shown?.id).toBe(`tab${tab}`);
  });

  it("Open the page in another browser (spec/app/browser/share.md, \"Story: Open the page in another browser\")", async () => {
    const { alpha, runtime, world } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    world.browser.failing.set("plain.example", "insecure");
    world.browser.failing.set("down.example", "unreachable");
    // spec/app/browser/share.md, "Only an unreachable HTTPS address makes a failed page leave, and only from a normal tab": an http-only site has no way out.
    await go("plain.example");
    const page = selectedPage(runtime);
    await until(alpha, page, Page, (p) => p.phase === "Failed");
    expect(button("Open in browser")).toBeUndefined();

    await go("down.example/today");
    await until(alpha, page, Page, (p) => p.phase === "Failed");
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const failed = screenShown("browser", 1, false, true, false)?.description;
    expect(failed?.controls).toContainEqual({ role: "button", label: "Edit address" });
    expect(JSON.stringify(failed)).not.toMatch(/down\.example|\/today|Check the address and connection/u);
    const offer = button("Open in browser");
    const place = document.querySelector("[data-alpha-browser-page]");
    expect(offer !== undefined && place !== null && (offer.compareDocumentPosition(place) & Node.DOCUMENT_POSITION_FOLLOWING) !== 0).toBe(true);
    await press("Open in browser");
    await until(alpha, page, Page, () => world.browser.elsewhere.length === 1);
    expect(world.browser.elsewhere).toEqual(["https://down.example/today"]);

    // spec/app/browser/share.md, "The next load of the page ends the offer for a failed page"
    world.browser.failing.clear();
    await go("news.example/on-device-agents");
    await until(alpha, page, Page, (p) => p.phase === "Shown");
    expect(button("Open in browser")).toBeUndefined();
  });

  it("Email the page (spec/app/browser/share.md, \"Choosing where to send the page sends it once, if it is still the page the panel opened on, and closes the panel\"; spec/app/inbox/suggestion.md, \"Alpha suggests text only for a draft; the owner hands text over from elsewhere in Alpha into a draft, a new reply or a new email; either replaces an offer not yet used\")", async () => {
    const world = { ...scene(), phone: true, image: true };
    const { alpha } = await open(world, only("home", "notice", "view:Browser", "view:Inbox"));
    await until(alpha, home.runtime(alpha), Home, (h) => h.tiles.load.status === "Loaded");
    const letters = inbox.runtime(alpha);
    await readInboxFirst(alpha, letters);
    await press("Browser");
    const runtime = browser.runtime(alpha);
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    await go("news.example/on-device-agents");
    await until(alpha, selectedPage(runtime), Page, (p) => p.phase === "Shown");
    await press("Menu");
    const emailBinding = runtime.runSync(Effect.map(TabHost, (h) => h.session.pageBinding(`tab${selectedTab(runtime)}`)));
    await runtime.runPromise(offerShare("Email", emailBinding));
    // spec/app/inbox/suggestion.md, "Only the owner is shown it, against the draft as it is now; showing it again after the draft changed shows it against the change": the link waits in Inbox for the owner's review.
    await until(alpha, letters, Offering, (s) => s.text !== 0);
    const offered = letters.runSync(Effect.flatMap(Offering, (machine) => machine.get()));
    expect(letters.runSync(Effect.map(Offers, (offers) => offers.text(offered.text)))).toBe("https://news.example/on-device-agents");
    expect(world.inbox.drafts.size).toBe(0);
  });

  it("Let my agent read the page I have open in Browser (spec/app/assistant/context.md, \"Story: Let my agent read the page I have open in Browser\")", async () => {
    const world = { ...scene(), phone: true, image: true };
    const edit = textReview(world.notes.owner, "edit-blank-address", { type: "screen_press", label: "Edit address" });
    world.telephony.textReview = edit;
    const running = await askingOnBrowser(world);
    const { alpha, runtime } = running;
    layOutNativePage(new DOMRect(0, 64, 412, 700));
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    world.ask.nextReplyChunks = ["Opening the address editor."];
    world.ask.nextActions = () => bindDirect(world, edit);
    await ask(running, "Press Edit address");
    await deviceReceipts(alpha, edit).toContainEqual(expect.objectContaining({ operationId: edit.proposal.id, outcome: "applied" }));
    await until(alpha, runtime, Tabs, (s) => s.layer === "Address");
    const fillBlank = async (value: string, ownerEdit?: string) => {
      const { asking } = running;
      const { context, observing } = asking.runSync(Effect.flatMap(Conversation, (machine) => machine.get()));
      const words = `Fill Address with ${value}`;
      const shown = screenShown("browser", context.revision, context.sensitive, observing, false, words);
      const operation = { type: "screen_fill", label: "Address", value } as const;
      const run = () => asking.runPromise(screenAction(operation, () => Promise.resolve(true), false, screenVisit(shown, words)));
      let receipt: ReturnType<typeof run> | undefined;
      await drawn(async () => {
        receipt = run();
        await later(alpha, 200);
      });
      expect(input("Address")?.value).toBe(value);
      if (ownerEdit !== undefined) {
        await fill("Address", ownerEdit);
        await fill("Address", value);
      }
      await later(alpha, 150);
      return receipt;
    };
    expect(await fillBlank("orchid.invalid")).toEqual({ kind: "applied" });
    expect(await fillBlank("maple.invalid", "owner.invalid")).toBeUndefined();
    expect(input("Address")?.value).toBe("maple.invalid");
    expect([...world.browser.tabs.values()].flatMap((item) => item.history)).toEqual([]);
    await go("news.example/on-device-agents");
    const tab = selectedTab(runtime);
    await until(alpha, selectedPage(runtime, tab), Page, (p) => p.phase === "Shown");

    // spec/app/assistant/context.md, "A turn carries the page Browser hands it for the tab in front, beside the observation, only to a peer that declares it"
    const shown = await ask(running, "Summarize this page");
    expect(shown?.observation?.view).toBe("browser");
    /** eliza binds the page to the tab the observation selects: the same session-qualified tab id and revision. */
    const selected = shown?.observation?.selectedObject;
    expect(selected?.kind).toBe("browser-tab");
    expect(selected?.id).toMatch(new RegExp(`:tab${tab}$`));
    expect(shown?.browserPage).toMatchObject({ url: "https://news.example/on-device-agents", tabId: selected?.id, revision: selected?.revision });
    expect(shown?.browserPage?.text).toContain("agent");

    // spec/app/browser/reading.md, "A read shares up to 6,000 characters with the address and title, labels text reported by page scripts as unverified, and shares only the address and title when unreadable"
    // spec/app/browser/reading.md, "A page that may hold a password, a payment or a code hands over nothing, nor does a read that failed or came too late"
    const url = "https://news.example/on-device-agents";
    const replies: Record<string, unknown>[] = [
      { url, title: "The case for on-device agents", text: "   \n\t ", truncated: false },
      { url, title: "The case for on-device agents", text: "Hydrated article body", truncated: false, pageWorld: true, selection: "Page claim", links: [{ text: "Story", url: "https://news.example/reported" }] },
      { url, title: "The case for on-device agents", text: "", truncated: false, links: [{ text: "Read story", url: "https://news.example/story" }] },
      { url: "https://news.example", title: "The case for on-device agents", withheld: "sensitive-page" },
    ];
    let reads = 0;
    world.browser.pageContext = () => Promise.resolve(replies[reads++] ?? replies.at(-1)!);

    const empty = await ask(running, "Summarize this page");
    expect(empty?.browserPage).toMatchObject({ url, title: "The case for on-device agents", withheld: "unreadable" });
    expect(empty?.browserPage?.text).toBeUndefined();

    const hydrated = await ask(running, "Try summarizing again");
    expect(hydrated?.browserPage).toMatchObject({ url, title: "The case for on-device agents", text: "Hydrated article body", pageWorld: true });
    expect(hydrated?.browserPage).not.toHaveProperty("links");
    expect(hydrated?.browserPage).not.toHaveProperty("selection");
    expect(hydrated?.browserPage?.withheld).toBeUndefined();

    const withLinks = await ask(running, "What links are here?");
    expect(withLinks?.browserPage).toMatchObject({ url, links: [{ text: "Read story", url: "https://news.example/story" }] });
    expect(withLinks?.browserPage?.withheld).toBeUndefined();

    const sensitive = await ask(running, "Read this sign-in page");
    expect(sensitive?.browserPage).toBeUndefined();
    expect(reads).toBe(4);

    const pendingRead = async () => {
      const reading = Promise.withResolvers<void>();
      const captured = Promise.withResolvers<Record<string, unknown>>();
      world.browser.pageContext = () => {
        reading.resolve();
        return captured.promise;
      };
      const turn = ask(running, "Summarize the web page in front of me");
      await reading.promise;
      return { turn, resolve: captured.resolve };
    };
    // spec/app/settings/preferences.md, "Alpha shares the phone's location, the Browser page open, or Telegram, Slack or Signal screen context with a chat turn, and changes Gmail, Calendar or Drive, only when the phone read that the owner allowed it"
    const revoked = await pendingRead();
    await sharePage(alpha, false);
    revoked.resolve({ url, title: "Article", text: "No longer shared", truncated: false });
    const unshared = await revoked.turn;
    expect(unshared?.observation?.view).toBe("browser");
    expect(unshared?.browserPage).toBeUndefined();
    expect(unshared?.observation?.selectedObject).toBeUndefined();
    await sharePage(alpha, true);

    const editAddress = { type: "screen_press", label: "Edit address" } as const;
    const visit = (words: string) => screenVisit(screenShown("browser", 1, false, true, false, words), words);
    const original = visit("Press Edit address");
    expect(screenRunNow(editAddress, false, original)).toBe("ControlRunsNow");
    const whenPageChanged = await pendingRead();
    const load = selectedPage(runtime, tab).runSync(Effect.flatMap(Page, (page) => Effect.map(page.get(), (state) => state.load)));
    await drawn(() => world.browser.navigateFromPage?.(`tab${tab}`, "https://enclave.example/keys-in-hardware"));
    await until(alpha, selectedPage(runtime, tab), Page, (p) => p.phase === "Shown" && p.load > load);
    whenPageChanged.resolve({ url, title: "Original page", text: "The original document is no longer showing.", truncated: false });
    const changed = await whenPageChanged.turn;
    expect(changed?.browserPage).toBeUndefined();
    expect(changed?.observation?.selectedObject).toBeUndefined();
    world.browser.pageContext = undefined;
    expect(screenRunNow(editAddress, false, original)).toBe("ControlNotRun");

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    const request = async (operationId: string, operation: ScreenOperation) => {
      world.ask.nextReplyChunks = ["Editing the local address draft."];
      world.ask.nextActions = proposeDirect(world, edit, operationId, operation);
      const words = operation.type === "screen_fill" ? `Fill ${operation.label} with ${operation.value}` : `Press ${operation.label}`;
      const turn = await ask(running, words);
      await deviceReceipts(alpha, edit).toContainEqual(expect.objectContaining({ operationId, outcome: "applied" }));
      expect(turn?.screen?.controls).toContainEqual({ label: operation.label, role: operation.type === "screen_fill" ? "field" : "button" });
      expect(JSON.stringify(turn?.screen)).not.toMatch(/news\.example|on-device-agents|enclave\.example|keys-in-hardware|orchid\.invalid/u);
    };
    const current = "https://enclave.example/keys-in-hardware";
    const fillAddress = { type: "screen_fill", label: "Address", value: "orchid.invalid" } as const;
    const clear = { type: "screen_press", label: "Clear address" } as const;
    await request("edit-loaded-address", editAddress);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Address");
    expect(input("Address")?.value).toBe(current);
    await until(alpha, runtime, Library, (s) => s.read.status === "Loaded");
    const earlier = visit("Press Clear address");
    expect(screenRunNow(clear, false, earlier)).toBe("ControlRunsNow");
    expect(screenRunNow(fillAddress, false, earlier)).toBe("ControlRunsNow");
    await fill("Address", "keys");
    expect(document.querySelector("[aria-label='Address suggestions']")?.textContent).toContain("/keys-in-hardware");
    expect(screenRunNow(clear, false, earlier)).toBe("ControlNotRun");
    expect(screenRunNow(fillAddress, false, earlier)).toBe("ControlNotRun");
    await request("fill-loaded-address", fillAddress);
    expect(input("Address")?.value).toBe(fillAddress.value);
    await request("clear-loaded-address", clear);
    expect(input("Address")?.value).toBe("");
    await request("cancel-loaded-address", { type: "screen_press", label: "Cancel editing" });
    await until(alpha, runtime, Tabs, (s) => s.layer === "Uncovered" && s.selected === tab);
    expect(input("Address")).toBeNull();
    expect(await committedAddress(runtime, world.browser.tabs)).toBe(current);
    const beforeChange = visit("Press Edit address");
    expect(screenRunNow(editAddress, false, beforeChange)).toBe("ControlRunsNow");
    await drawn(() => world.browser.readdressFromPage?.(`tab${tab}`, "https://enclave.example/next-section"));
    await vi.waitFor(() => expect(button(/^Edit address/)?.textContent).toContain("next-section"));
    expect(screenRunNow(editAddress, false, beforeChange)).toBe("ControlNotRun");

    // spec/app/browser/reading.md, "A question asked while Browser is the open screen reads the tab in front once, only when it is a normal tab whose HTTPS page has committed and Browser page for Alpha is on"
    await press("Menu");
    await press("New private tab");
    await until(alpha, runtime, Tabs, (s) => s.privates.includes(s.selected));
    await go("news.example/on-device-agents");
    await until(alpha, selectedPage(runtime), Page, (p) => p.phase === "Shown");
    // spec/app/assistant/context.md, "The day and the location go only to a peer that takes them, and a sensitive screen sends no optional field"
    const withheld = await ask(running, "Summarize this page for my notes");
    expect(withheld).toMatchObject({ observation: { view: "browser", sensitive: true } });
    expect(withheld?.browserPage).toBeUndefined();
    for (const key of ["screen", "notesFolders", "phoneStatus", "observation.location", "observation.selectedObject", "observation.chatHeight"]) {
      expect(withheld).not.toHaveProperty(key);
    }
  });

  it("History is kept through a restart (spec/app/browser/library.md, \"Story: Look back through history\"; spec/app/browser/index.md, \"Story: Save the session\")", async () => {
    const first = await onBrowser();
    await until(first.alpha, first.runtime, Tabs, (s) => s.hydrated);
    await go("enclave.example/keys-in-hardware");
    await until(first.alpha, selectedPage(first.runtime), Page, (p) => p.phase === "Shown");
    // spec/app/browser/index.md, "A stale session is written once it has been read, one write at a time, and never while browsing data is being cleared": the session written keeps history.
    await until(first.alpha, first.runtime, Tabs, (s) => !s.stale && first.world.browser.saved.history[0] === "https://enclave.example/keys-in-hardware");
    const kept = [...first.world.browser.saved.history];
    expect(kept.length).toBeGreaterThan(0);

    await closeAll();
    const again = await onBrowser(first.world);
    await until(again.alpha, again.runtime, Tabs, (s) => s.hydrated);
    expect(again.runtime.runSync(Effect.flatMap(Pages, (pages) => pages.history())).map((row) => row.url)).toEqual(kept);
  });

  it(`The agent's page opens only on my Open on the Browser's card, even an address I typed, and a card left from an earlier request never opens (spec/app/browser/index.md, "Story: Let the agent open a page"; spec/app/browser/index.md, "When the agent opens a new tab, it opens one normal tab at a time for an HTTPS address without a user name or password"; spec/app/browser/index.md, "The agent gives its tab up when it is done"; spec/app/assistant/index.md, "A complete reply may open one view, once, while the screen it was asked from still shows")`, async () => {
    const world = { ...scene(), phone: true, image: true };
    const { alpha, ask, runtime } = await askingBeside(world);
    const refused = { action: "BROWSER_OPEN", data: { actionName: "BROWSER_OPEN", code: "DEVICE_BROWSER_NOT_REQUESTED" } };
    const asked = async (text: string, url?: string, refusedAfter = false) => {
      world.ask.nextReplyChunks = [url === undefined ? "Sure." : "It's on your screen to open."];
      world.ask.nextActions = (metadata) => [...(url === undefined ? [] : [openAction(url, metadata)]), ...(refusedAfter ? [refused] : [])];
      await sendFromComposer(alpha, ask, text);
    };
    const front = () => committedAddress(runtime, world.browser.tabs);

    const shown = async () => (await runtime.runPromise(Effect.flatMap(Tabs, (t) => t.get())));
    await asked("open example.com and open http://example.com:8080", "https://example.com/", true);
    await drawn(() => vi.waitFor(async () => expect(showing(await alpha.runtime.runPromise(Effect.flatMap(Shell, (sh) => sh.get())), "Browser")).toBe(true)));
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    expect(document.body.textContent).toContain("example.com");
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card": the review of the agent's own page is withheld from it.
    expect(seeScreen(document)).toMatchObject({ controls: [], text: "" });
    const typed = await shown();
    await later(alpha, 500);
    expect([(await shown()).open.length, (await shown()).agent, [...world.browser.tabs.values()].some((tab) => tab.history[tab.at] === "https://example.com/")]).toEqual([typed.open.length, 0, false]);
    await press("Open");
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeUndefined()));
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe("https://example.com/"), { timeout: 10_000 }));

    await asked("open the Wikipedia article about the Eiffel Tower", "https://en.wikipedia.org/wiki/Eiffel_Tower");
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    const before = (await shown()).open.length;
    await press("Cancel");
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeUndefined()));
    expect((await shown()).open.length).toBe(before);

    const eiffel = "https://en.wikipedia.org/wiki/Eiffel_Tower";
    await asked("open the Wikipedia article about the Eiffel Tower", eiffel);
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    await asked("open example.org", "https://example.org/");
    /** The operation cards' text: the owner's own words name example.org too, so the test waits for a card itself to name the newer page. */
    const card = () => [...document.querySelectorAll("[aria-label='Operation details']")].map((details) => details.textContent ?? "");
    await drawn(() => vi.waitFor(() => expect(card().some((text) => text.includes("example.org"))).toBe(true)));
    expect(document.body.textContent).not.toContain("en.wikipedia.org/wiki/Eiffel_Tower");
    await press("Open");
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe("https://example.org/"), { timeout: 10_000 }));
    expect(button("Open")).toBeUndefined();

    await asked("open the Wikipedia article about the Eiffel Tower", eiffel);
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    await asked("thanks");
    const settled = (await shown()).open.length;
    await press("Open");
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeUndefined()));
    await later(alpha, 500);
    expect([(await shown()).open.length, await front()]).toEqual([settled, "https://example.org/"]);

    await asked("open the Wikipedia article about the Eiffel Tower", eiffel);
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    await press("Open");
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe("https://en.wikipedia.org/wiki/Eiffel_Tower"), { timeout: 10_000 }));

    const tabs = () => [...world.browser.tabs.values()].map((one) => one.history[one.at]);
    const kept = tabs();
    await asked("open https://owner:secret@example.org", "https://owner:secret@example.org/");
    await later(alpha, 500);
    expect(button("Open")).toBeUndefined();
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe("https://en.wikipedia.org/wiki/Eiffel_Tower")));
    expect(tabs()).toEqual(kept);
  });

  it(`After I open the agent's page, my next question takes that page with it (spec/app/browser/index.md, "Story: Let the agent open a page"; spec/app/browser/reading.md, "A question asked while Browser is the open screen reads the tab in front once, only when it is a normal tab whose HTTPS page has committed and Browser page for Alpha is on"; spec/app/assistant/context.md, "A turn carries the page Browser hands it for the tab in front, beside the observation, only to a peer that declares it")`, async () => {
    layOutNativePage(new DOMRect(0, 120, 390, 600));
    const world = { ...scene(), phone: true, image: true };
    const { alpha, ask, runtime } = await askingBeside(world);
    const url = "https://example.com/";
    const asked = async (text: string, page?: string) => {
      world.ask.nextReplyChunks = [page === undefined ? "It is an example domain." : "It's on your screen to open."];
      world.ask.nextActions = (metadata) => page === undefined ? [] : [openAction(page, metadata)];
      await sendFromComposer(alpha, ask, text);
    };
    const front = () => committedAddress(runtime, world.browser.tabs);

    await asked("Open example.com", url);
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    await press("Open");
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe(url), { timeout: 10_000 }));
    world.ask.metadata = [];
    await asked("Summarize this page.");
    const told = world.ask.metadata.at(-1) as { observation?: { view?: string }; browserPage?: { url?: string; title?: string; text?: string } } | undefined;
    expect(told?.observation?.view).toBe("browser");
    expect(told?.browserPage).toEqual(expect.objectContaining({ url, title: "example.com" }));
    expect(told?.browserPage?.text).toContain("Example");
  });

  async function askEnrolledProposal(options: {
    proposalId: string;
    url: string;
    prompt: string;
    reply: string;
    waitPrefs?: (s: { document: { read: { status: string } }; askFirst: boolean }) => boolean;
    directRequest: boolean;
    forced?: boolean;
    waitCard: boolean;
    alsoCloses?: string;
  }) {
    const world = { ...scene(), phone: true, image: true };
    const review = textReview(world.notes.owner, options.proposalId, { type: "browser_navigate", url: options.url });
    const alsoCloses = options.alsoCloses;
    if (alsoCloses !== undefined) {
      alsoPending(review, "tab-close", { type: "browser_tab_close", target: alsoCloses });
      review.extraCapabilities.push("browser.tabs.v1");
    }
    world.telephony.textReview = review;
    const { alpha } = await open(world, only("home", "assistant", "view:Browser"));
    const ask = assistant.runtime(alpha);
    const runtime = browser.runtime(alpha);
    await until(alpha, ask, Conversation, (s) => s.ready);
    if (options.waitPrefs) await until(alpha, alpha.runtime, Preferences, options.waitPrefs);
    await press("Open conversation");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    const front = () => committedAddress(runtime, world.browser.tabs);
    const reads = review.pendingReads;
    world.ask.nextReplyChunks = [options.reply];
    world.ask.nextActions = (_, capabilities) => (options.directRequest
      ? askedPage(review, `m${world.ask.said.length}u`, options.forced ? ["browser.open-direct.v1"] : capabilities)
      : [options.proposalId, ...(alsoCloses === undefined ? [] : ["tab-close"])].map((proposalId) => ({
        action: "PROPOSE_DEVICE_ACTION",
        data: { proposalId, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true },
      })));
    await fill("Message Alpha", options.prompt);
    await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    if (options.waitCard) {
      await until(alpha, ask, Conversation, (s) => review.pendingReads > reads && s.turn.reply === "Complete");
      await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    }
    return { world, review, alpha, front };
  }

  it(`On an enrolled phone, the agent's page proposal opens in Browser only on Open in Ask Alpha's card, and the reply's other card then says it was withdrawn (spec/app/browser/index.md, "Story: Let the agent open a page"; spec/app/browser/index.md, "When the agent opens a new tab, it opens one normal tab at a time for an HTTPS address without a user name or password"; spec/app/assistant/cards.md, "A phone step's review is live only on the screen its reply was asked from, and once that screen changes an undecided one says it was withdrawn")`, async () => {
    const url = "https://en.wikipedia.org/wiki/Eiffel_Tower";
    const { world, review, alpha, front } = await askEnrolledProposal({
      proposalId: "page-open",
      url,
      prompt: "Open the Wikipedia article about the Eiffel Tower",
      reply: "Review this request on your phone before it can run.",
      directRequest: false,
      waitCard: true,
      alsoCloses: "Felines - Wikipedia",
    });
    expect(document.body.textContent).toContain("en.wikipedia.org/wiki/Eiffel_Tower");
    await drawn(() => vi.waitFor(() => expect(button("Approve")).toBeDefined()));
    expect(review.decisions).toEqual([]);
    expect([...world.browser.tabs.values()].some((tab) => tab.history[tab.at] === url)).toBe(false);

    await press("Open");
    await vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "page-open" })]), { timeout: 10_000 });
    expect(showing(await alpha.runtime.runPromise(Effect.flatMap(Shell, (sh) => sh.get())), "Browser")).toBe(true);
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe(url), { timeout: 10_000 }));
    await press("Open conversation");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("Felines - Wikipedia. Withdrawn because the screen changed. Ask again from this screen.")));
    expect([button("Approve"), review.receipts.length]).toEqual([undefined, 1]);
  });

  it('A page handed to standalone Browser waits for Open unless the owner already asked for that address (spec/app/browser/index.md, "A page the owner\'s whole message asked for opens at once, typed or spoken, and any other page waits for the owner\'s Open")', async () => {
    // spec/app/browser/index.md, "A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open"
    const world = { ...scene(), phone: true };
    const { alpha } = await openOver(fakeWorld(world), only("view:Browser"), { world, surface: { mode: "app", view: "Browser" } });
    const runtime = browser.runtime(alpha);
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    const dispatch = (payload: Record<string, unknown>) => drawn(() => {
      window.dispatchEvent(new CustomEvent("alpha-intent", {
        detail: { uri: "alpha://browser/open", payload: JSON.stringify({ view: "Browser", ...payload }) },
      }));
    });
    const front = (url: string) => drawn(() => vi.waitFor(async () => expect(await committedAddress(runtime, world.browser.tabs)).toBe(url)));
    const article = "https://en.wikipedia.org/w/index.php?search=felines";
    await dispatch({ action: "browser_open", url: article, atOnce: false });
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    expect([...world.browser.tabs.values()].some((tab) => tab.history.includes(article))).toBe(false);
    await press("Open");
    await front(article);

    const google = "https://google.com/";
    await dispatch({ action: "browser_open", url: google, atOnce: true });
    await front(google);
    expect(button("Open")).toBeUndefined();

    const inboxLink = "https://example.test/article";
    await dispatch({ action: "open_link", url: inboxLink, from: "Inbox" });
    await front(inboxLink);
  });

  it(`Opens Browser on request, searches Wikipedia, reads each newly shown page, returns to the Wikipedia tab, goes to Google in it and shows the history and the bookmarks (spec/app/assistant/index.md, "Story: Let Alpha open what it is talking about"; spec/app/browser/library.md, "The Library shows Bookmarks or History, first Bookmarks, and its segments or an agent's view of one of them pick which"; spec/agent/index.md, "The launch names Home and every Alpha app but Notes and Browser as a view the agent may show, by the id the phone opens it by"; spec/app/browser/index.md, "Story: Let the agent open a page"; spec/app/browser/index.md, "An open not asked for in a new tab loads in the normal tab the owner is looking at"; spec/app/browser/index.md, "Story: Open, pick and close tabs"; spec/app/assistant/context.md, "Story: Let my agent read the page I have open in Browser")`, async () => {
    const wikipediaSite = "https://wikipedia.com/";
    const wikipedia = "https://en.wikipedia.org/w/index.php?search=felines";
    const google = "https://google.com/";
    const unrelated = "https://www.google.com/search?q=wikipedia";
    const world = { ...scene(), phone: true, image: true };
    world.browser.saved = { ...world.browser.saved, cur: "tab1", tabs: [{ id: "tab1", url: unrelated, title: "Wikipedia - Google Search" }] };
    world.browser.siteSearch = (site, query) => site === wikipediaSite && query === "felines" ? wikipedia : undefined;
    world.browser.pageContext = ({ url }) => Promise.resolve(url === wikipedia
      ? { url, title: "Feline - Wikipedia", text: "Felinae includes domestic cats and smaller wild cats.", truncated: false }
      : { url, title: "Google", text: "Google Search. Images. Privacy. Terms.", truncated: false });
    const command = (id: string, operation: Parameters<typeof textReview>[2]) => {
      const review = textReview(world.notes.owner, id, operation);
      review.extraCapabilities = ["files.browser.v1", "files.shown-target.v1", "browser.open-direct.v1", "browser.open-new-tab.v1", "browser.search.v1", "browser.tabs.v1"];
      world.telephony.textReview = review;
      return review;
    };
    const search = command("wikipedia-search", { type: "browser_search", site: wikipediaSite, query: "felines" });
    const { alpha, ask: asking, runtime } = await askingBeside(world);
    layOutNativePage(new DOMRect(0, 64, 412, 700));
    await until(alpha, alpha.runtime, Preferences, (s) => s.document.read.status === "Loaded" && !s.askFirst);
    await press("Open conversation");

    world.ask.nextReplyChunks = ["Opening Browser."];
    world.ask.nextActions = (metadata) => (typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string"
      ? [prepared(metadata.viewClientId, "browser", false)]
      : []);
    await sendFromComposer(alpha, asking, "Could you open the browser?");
    await until(alpha, alpha.runtime, Shell, (s) => showing(s, "Browser"));
    await until(alpha, runtime, Tabs, (s) => s.hydrated);

    const offer = (review: ReturnType<typeof textReview>) => {
      world.ask.nextReplyChunks = ["Doing that in Browser."];
      world.ask.nextActions = (_, capabilities) => askedPage(review, `m${world.ask.said.length}u`, capabilities);
    };
    const front = () => committedAddress(runtime, world.browser.tabs);
    const committed = (url: string) => drawn(() => vi.waitFor(async () => expect(await front()).toBe(url), { timeout: 10_000 }));
    const tabIds = () => runtime.runSync(Effect.flatMap(Tabs, (tabs) => tabs.get())).open;
    const settled = (review: ReturnType<typeof textReview>) =>
      vi.waitFor(() => expect(review.receipts).toContainEqual(expect.objectContaining({ operationId: review.proposal.id, outcome: "applied" })), { timeout: 10_000 });
    const sheet = async () => {
      if (button("Open conversation") !== undefined) await press("Open conversation");
      await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    };

    await sheet();
    const startTab = selectedTab(runtime);
    const beforeSearch = tabIds();
    offer(search);
    await sendFromComposer(alpha, asking, "Go to wikipedia.com and search for felines");
    await until(alpha, runtime, Tabs, (s) => s.selected !== startTab);
    await until(alpha, selectedPage(runtime), Page, (p) => p.phase === "Shown");
    await later(alpha, 600);
    await settled(search);
    await committed(wikipedia);
    const wikipediaTab = selectedTab(runtime);
    expect(tabIds()).toEqual([...beforeSearch, wikipediaTab]);

    const context = { alpha, asking, world };
    expect(await ask(context, "Can you summarize the page")).toMatchObject({
      browserPage: { url: wikipedia, title: "Feline - Wikipedia", text: "Felinae includes domestic cats and smaller wild cats." },
    });

    await sheet();
    const beforeGoogle = tabIds();
    const newTab = command("google-tab", { type: "browser_navigate", url: google, newTab: true });
    offer(newTab);
    await sendFromComposer(alpha, asking, "Make a new tab and go to google.com");
    await settled(newTab);
    await committed(google);
    const googleTab = selectedTab(runtime);
    expect(tabIds()).toEqual([...beforeGoogle, googleTab]);

    expect(await ask(context, "What on you see on screen?")).toMatchObject({
      browserPage: { url: google, title: "Google", text: "Google Search. Images. Privacy. Terms." },
    });

    await sheet();
    const switched = command("switch-to-wikipedia", { type: "browser_tab_switch", target: "wikipedia" });
    offer(switched);
    await sendFromComposer(alpha, asking, "Can you switch back to the wikipedia tab");
    await settled(switched);
    await committed(wikipedia);
    expect(selectedTab(runtime)).toBe(wikipediaTab);
    expect(tabIds()).toEqual([...beforeGoogle, googleTab]);

    await sheet();
    const inFront = command("google-in-front", { type: "browser_navigate", url: google });
    offer(inFront);
    await sendFromComposer(alpha, asking, "Go to google.com");
    await settled(inFront);
    await committed(google);
    expect([selectedTab(runtime), tabIds()]).toEqual([wikipediaTab, [...beforeGoogle, googleTab]]);

    const shownList = () => document.querySelector("[aria-label='Browser library'] [aria-selected='true']")?.textContent;
    const library = async (text: string, viewId: string, section: "Bookmarks" | "History") => {
      await sheet();
      world.ask.nextReplyChunks = ["Here it is."];
      world.ask.nextActions = (metadata) => (typeof metadata === "object" && metadata !== null && "viewClientId" in metadata && typeof metadata.viewClientId === "string"
        ? [prepared(metadata.viewClientId, viewId, false)]
        : []);
      await sendFromComposer(alpha, asking, text);
      await until(alpha, runtime, Tabs, (s) => s.layer === "Library");
      await until(alpha, runtime, Library, (s) => s.section === section && s.read.status === "Loaded");
      await drawn(() => vi.waitFor(() => expect(shownList()).toBe(section)));
    };
    await library("What sites did I visit today?", "browser-history", "History");
    expect(runtime.runSync(Effect.flatMap(Pages, (pages) => pages.history())).map(({ url }) => url)).toEqual(expect.arrayContaining([wikipedia, google]));
    await library("Show my bookmarks", "bookmarks", "Bookmarks");
    expect(tabIds()).toEqual([...beforeGoogle, googleTab]);
  });

  it(`A page my whole message asked for opens at once, with no card, and Ask Alpha lowers to its bar over it; a page I did not ask for whole still waits for my Open (spec/app/browser/index.md, "A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open"; spec/app/shell/index.md, "A page the agent opens in Browser lowers Ask Alpha to its bar"; spec/app/browser/index.md, "When the agent opens a new tab, it opens one normal tab at a time for an HTTPS address without a user name or password")`, async () => {
    const world = { ...scene(), phone: true, image: true };
    const { alpha, ask, runtime } = await askingBeside(world);
    await until(alpha, alpha.runtime, Preferences, (s) => s.document.read.status === "Loaded" && !s.askFirst);
    const front = () => committedAddress(runtime, world.browser.tabs);
    const shell = () => alpha.runtime.runPromise(Effect.flatMap(Shell, (sh) => sh.get()));
    const asked = async (text: string, url: string, atOnce: boolean) => {
      world.ask.nextReplyChunks = ["Opening it."];
      world.ask.nextActions = (metadata) => [openAction(url, metadata, atOnce)];
      await sendFromComposer(alpha, ask, text);
    };
    await asked("Open https://www.alphacompute.ai/ in Browser.", "https://www.alphacompute.ai/", true);
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe("https://www.alphacompute.ai/"), { timeout: 10_000 }));
    expect(button("Open")).toBeUndefined();
    await until(alpha, alpha.runtime, Shell, (s) => showing(s, "Browser") && s.assistant === "Bar");

    await press("Open conversation");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    await asked("open the Wikipedia article about the Eiffel Tower", "https://en.wikipedia.org/wiki/Eiffel_Tower", false);
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    await later(alpha, 500);
    expect([await front(), (await shell()).assistant]).toEqual(["https://www.alphacompute.ai/", "Sheet"]);
    await press("Open");
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe("https://en.wikipedia.org/wiki/Eiffel_Tower"), { timeout: 10_000 }));
    await until(alpha, alpha.runtime, Shell, (s) => showing(s, "Browser") && s.assistant === "Bar");
  });

  it(`On an enrolled phone, a page proposal my whole message asked for opens at once through the approvals path, with no card, and Ask Alpha lowers to its bar (spec/app/browser/index.md, "A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open"; spec/app/shell/index.md, "A page the agent opens in Browser lowers Ask Alpha to its bar")`, async () => {
    const url = "https://www.alphacompute.ai/";
    const { review, alpha, front } = await askEnrolledProposal({
      proposalId: "page-asked",
      url,
      prompt: "Open https://www.alphacompute.ai/ in Browser.",
      reply: "Opening alphacompute.ai.",
      waitPrefs: (s) => s.document.read.status === "Loaded" && !s.askFirst,
      directRequest: true,
      waitCard: false,
    });
    await vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "page-asked" })]), { timeout: 10_000 });
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe(url), { timeout: 10_000 }));
    expect(button("Open")).toBeUndefined();
    await until(alpha, alpha.runtime, Shell, (s) => showing(s, "Browser") && s.assistant === "Bar");
  });

  const askingFirst = [
    { name: "Ask before Alpha acts is on", kept: JSON.stringify({ askFirst: true, images: true, shares: [] }), status: "Loaded" },
    { name: "the phone could not read the preferences", kept: "not the owner's choices", status: "Failed" },
  ] as const;

  // spec/app/browser/index.md, "A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open"; spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"
  it.each(askingFirst)("While $name, a page my whole message asked for waits for my Open on the Browser's card and Ask Alpha stays up (spec/app/browser/index.md, \"A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open\"; spec/app/settings/preferences.md, \"Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts\")", async ({ kept, status }) => {
    localStorage.setItem("alpha.preferences", kept);
    onTestFinished(() => localStorage.removeItem("alpha.preferences"));
    const world = { ...scene(), phone: true, image: true };
    const { alpha, ask, runtime } = await askingBeside(world);
    await until(alpha, alpha.runtime, Preferences, (s) => s.document.read.status === status && s.askFirst);
    const url = "https://www.alphacompute.ai/";
    const front = () => committedAddress(runtime, world.browser.tabs);
    world.ask.nextReplyChunks = ["Opening it."];
    world.ask.nextActions = (metadata) => [openAction(url, metadata, true)];
    await sendFromComposer(alpha, ask, "Open https://www.alphacompute.ai/ in Browser.");
    await drawn(() => vi.waitFor(() => expect(button("Open")).toBeDefined()));
    await later(alpha, 500);
    expect(await front()).not.toBe(url);
    expect((await alpha.runtime.runPromise(Effect.flatMap(Shell, (sh) => sh.get()))).assistant).not.toBe("Bar");
    await press("Open");
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe(url), { timeout: 10_000 }));
  });

  /** Each way the agent may answer while the phone asks first: as it grounds the turn the phone sent, or still marked to run at once, as for a turn sent before asking first came on. */
  const askingFirstAnswers = askingFirst.flatMap((one) => [
    { ...one, answer: "as the agent grounds it", forced: false },
    { ...one, answer: "even marked to run at once", forced: true },
  ]);

  // spec/app/browser/index.md, "A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open"; spec/app/settings/preferences.md, "Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts"
  it.each(askingFirstAnswers)("On an enrolled phone while $name, a page proposal my whole message asked for, $answer, runs only on Open in Ask Alpha's card (spec/app/browser/index.md, \"A page the owner's whole message asked for opens at once, typed or spoken, and any other page waits for the owner's Open\"; spec/app/settings/preferences.md, \"Ask before Alpha acts covers the agent's actions on the web, with the camera, in Photos and Files, its reading of the latest texter's number and its text drafts\")", async ({ kept, status, forced }) => {
    localStorage.setItem("alpha.preferences", kept);
    onTestFinished(() => localStorage.removeItem("alpha.preferences"));
    const url = "https://www.alphacompute.ai/";
    const { world, review, alpha, front } = await askEnrolledProposal({
      proposalId: "page-asked",
      url,
      prompt: "Open https://www.alphacompute.ai/ in Browser.",
      reply: "Opening alphacompute.ai.",
      waitPrefs: (s) => s.document.read.status === status && s.askFirst,
      directRequest: true,
      forced,
      waitCard: true,
    });
    await later(alpha, 500);
    expect(review.receipts).toEqual([]);
    expect([...world.browser.tabs.values()].some((tab) => tab.history[tab.at] === url)).toBe(false);

    await press("Open");
    await vi.waitFor(() => expect(review.receipts).toEqual([expect.objectContaining({ outcome: "applied", operationId: "page-asked" })]), { timeout: 10_000 });
    await drawn(() => vi.waitFor(async () => expect(await front()).toBe(url), { timeout: 10_000 }));
  });

  // spec/app/browser/address.md, "Story: Watch a page load"; spec/app/browser/address.md, "Reload loads a shown, failed or stopped page again"
  it("Toggles desktop site per native tab from the Browser menu", async () => {
    const { world, runtime } = await openHydratedPhoneBrowser();
    await go("example.com");
    await vi.waitFor(async () => expect(await committedAddress(runtime, world.browser.tabs)).toBe("https://example.com"));
    const firstTab = (await runtime.runPromise(Effect.flatMap(Tabs, (model) => model.get()))).selected;
    const firstId = `tab${firstTab}`;
    expect(world.browser.tabs.get(firstId)?.desktop).toBe(false);

    expect(await runtime.runPromise(toggleDesktopSite(firstTab))).toBe(true);
    await vi.waitFor(() => expect(world.browser.tabs.get(firstId)?.desktop).toBe(true));
    await vi.waitFor(async () => expect(await committedAddress(runtime, world.browser.tabs)).toBe("https://example.com"));

    expect(await runtime.runPromise(toggleDesktopSite(firstTab))).toBe(true);
    await vi.waitFor(() => expect(world.browser.tabs.get(firstId)?.desktop).toBe(false));
    expect(world.browser.calls.filter((call) => call === "setDesktopSite")).toHaveLength(2);
  });

  it('Opens explicit IPv4 web addresses and refuses invalid ports (spec/app/browser/address.md, "Text that is too long, or names a user or a password, is refused; an http or https address opens when it has a host; anything else is a search unless it reads as a host")', async () => {
    expect([
      verdict(inputOf("http://127.0.0.1")),
      verdict(inputOf("https://1.1.1.1")),
      verdict(inputOf("http://192.168.1.1:8080/status")),
      verdict(inputOf("127.0.0.1")),
      verdict(inputOf("https://example.com:99999")),
      verdict(inputOf("https://[::::]")),
    ]).toEqual(["Open", "Open", "Open", "Search", "Refuse", "Refuse"]);
    const { alpha, runtime, world } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    await go("http://127.0.0.1");
    const page = selectedPage(runtime);
    await until(alpha, page, Page, (p) => p.phase === "Shown");
    expect([...world.browser.tabs.values()].map((one) => one.history[one.at])).toEqual(["http://127.0.0.1"]);
  });

  it('Advances the find-in-page match indicator on Next match (spec/app/browser/address.md, "Story: Find in page")', async () => {
    const { alpha, runtime } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    await go("news.example/on-device-agents");
    const tab = selectedTab(runtime);
    const page = selectedPage(runtime, tab);
    await until(alpha, page, Page, (p) => p.phase === "Shown");
    await openFindBar(alpha, runtime, tab, page);
    await fill("Find in page", "the");
    await until(alpha, page, Page, (p) => p.find.status === "Loaded" && p.matches > 1);
    const total = page.runSync(Page.use((m) => m.get())).matches;
    expect(document.body.textContent).toContain(`1 of ${total}`);
    await press("Next match");
    await expect.poll(() => document.body.textContent).toContain(`2 of ${total}`);
  });

  it('Does not create a native tab when load is refused on a non-selected tab (spec/app/browser/index.md, "A tab gets its native tab when it is the one shown and loads a page, and loses it if Android cannot make one")', async () => {
    const { alpha, runtime, world } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    const first = selectedTab(runtime);
    await press("Menu");
    await press("New tab");
    await until(alpha, runtime, Tabs, (s) => s.open.length === 2 && s.selected !== first);
    const page = runtime.runSync(Effect.flatMap(Pages, (pages) => pages.of(first)));
    await runtime.runPromise(Effect.flatMap(Pages, (pages) => pages.aim(first, "https://news.example/on-device-agents")));
    await page.runPromise(Page.use((m) => m.send({ type: "submit", i: inputOf("https://news.example/on-device-agents") })));
    await until(alpha, page, Page, (p) => p.phase !== "Loading");
    expect([page.runSync(Page.use((m) => m.get())).phase, world.browser.tabs.has(`tab${first}`)]).toEqual(["Failed", false]);
  });

  it('Keeps Library history in sync with normal visits and Clear all browsing data (spec/app/browser/library.md, "Clearing all browsing data empties history at once"; spec/app/browser/library.md, "A page that commits in a normal tab is counted in history, which keeps the newest hundred")', async () => {
    const { alpha, runtime } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    await press("Menu");
    await press("Library, bookmarks and history");
    await until(alpha, runtime, Library, (s) => s.read.status === "Loaded" && s.history === 3);
    await hardware("back");
    await go("https://alpha.example/fresh-visit");
    const tab = selectedTab(runtime);
    const page = selectedPage(runtime, tab);
    await until(alpha, page, Page, (p) => p.phase === "Shown");
    await until(alpha, runtime, Library, (s) => s.history === 4);
    await askClearAll(alpha, runtime, "Cancel");
    expect(runtime.runSync(Library.use((m) => m.get())).history).toBe(4);
    await askClearAll(alpha, runtime, "Clear data");
    await until(alpha, runtime, Library, (s) => s.history === 0);
    expect(runtime.runSync(Effect.map(TabHost, (host) => host.session.info(`tab${tab}`)))).toBeUndefined();
  });

  // spec/app/browser/reading.md, "Story: Review an excerpt to ask about"; spec/app/browser/reading.md, "The latest reading gives the page's excerpt to review, or finds the page may be sensitive and refuses it, or fails"
  it("Retries a transient empty Browser excerpt capture within the turn budget before giving up", async () => {
    const world = { ...scene(), phone: true, image: true };
    let attempts = 0;
    world.browser.reviewQuestion = () => {
      attempts += 1;
      return Promise.resolve({ text: attempts === 1 ? "" : "Settled article body after retry." });
    };
    const { alpha, runtime } = await browserBeside(world);
    await go("https://example.test/article", "normal");
    const tab = runtime.runSync(Tabs.use((tabs) => tabs.get())).selected;
    const page = runtime.runSync(Effect.flatMap(Pages, (pages) => pages.of(tab)));
    await until(alpha, page, Page, (state) => state.phase === "Shown" && state.secure);
    placeNative();
    await press("Menu");
    await runtime.runPromise(reviewPage(tab, "Ask"));
    await later(alpha, 250);
    await until(alpha, runtime, Reader, (s) => s.phase === "Reviewing");
    expect(attempts).toBe(2);
    expect(runtime.runSync(Effect.map(PageReading, ({ review }) => review.held?.excerpt))).toBe("Settled article body after retry.");
  });

  it('Opens Android web links in a normal tab once restore settles, without double-submitting or opening unsafe links (spec/app/browser/index.md, "A new tab, normal or private, opens on top while fewer than eight are open")', async () => {
    const { alpha, runtime, world } = await onBrowser();
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    await press("Menu");
    await press("New private tab");
    await until(alpha, runtime, Tabs, (s) => s.privates.includes(s.selected));
    await go("enclave.example/keys-in-hardware");
    const privateTab = selectedTab(runtime);
    await until(alpha, selectedPage(runtime, privateTab), Page, (p) => p.phase === "Shown");

    await drawn(() => {
      world.browser.openWebLink?.("javascript:alert(1)");
      world.browser.openWebLink?.("https://user:pass@news.example/secret");
      world.browser.openWebLink?.("https://news.example/on-device-agents");
      world.browser.openWebLink?.("http://plain.example/today");
    });

    await expect.poll(() => committedAddress(runtime, world.browser.tabs)).toBe("http://plain.example/today");
    const tabs = runtime.runSync(Tabs.use((m) => m.get()));
    expect(tabs.privates).toEqual([privateTab]);
    expect(tabs.layer).toBe("Uncovered");
    expect(selectedPage(runtime, tabs.selected).runSync(Page.use((m) => m.get())).load).toBe(1);
    expect([...world.browser.tabs.values()].map((tab) => [tab.private, tab.history[tab.at], tab.history.length])).toEqual([
      [true, "https://enclave.example/keys-in-hardware", 1],
      [false, "https://news.example/on-device-agents", 1],
      [false, "http://plain.example/today", 1],
    ]);
  });

  it('Opens external Android ACTION_VIEW URLs on both cold start and warm onNewIntent (spec/app/browser/index.md, "A new tab, normal or private, opens on top while fewer than eight are open")', async () => {
    const holder = window as unknown as { __alphaPendingBrowserIntent?: unknown };
    holder.__alphaPendingBrowserIntent = { action: "android.intent.action.VIEW", url: "https://example.com" };
    try {
      const { alpha, runtime } = await onHydratedBrowser();
      const firstTab = selectedTab(runtime);
      const firstPage = selectedPage(runtime, firstTab);
      await until(alpha, firstPage, Page, (p) => p.phase === "Shown");
      expect(runtime.runSync(Effect.map(TabHost, (host) => host.session.info(`tab${firstTab}`)?.url))).toBe("https://example.com/");

      window.dispatchEvent(new CustomEvent("alpha-browser-view-intent", {
        detail: { action: "android.intent.action.VIEW", url: "https://example.org/docs" },
      }));
      await until(alpha, runtime, Tabs, (s) => s.selected !== firstTab);
      const secondTab = selectedTab(runtime);
      const secondPage = selectedPage(runtime, secondTab);
      await until(alpha, secondPage, Page, (p) => p.phase === "Shown");
      expect(runtime.runSync(Effect.map(TabHost, (host) => host.session.info(`tab${secondTab}`)?.url))).toBe("https://example.org/docs");
    } finally {
      delete holder.__alphaPendingBrowserIntent;
    }
  });

  it('Ignores stale find-in-page tickets and mismatched navigations until the latest search answers (spec/app/browser/address.md, "Only the answer to the latest search counts")', async () => {
    const { alpha, runtime, world } = await onHydratedBrowser();
    const { tab, page } = await goSecure(alpha, runtime, "news.example/on-device-agents");
    await openFindBar(alpha, runtime, tab, page);
    await fill("Find in page", "agent");
    await until(alpha, page, Page, (p) => p.find.status === "Loaded" && p.matches === 4);
    const firstTicket = page.runSync(Page.use((m) => m.get())).find.ticket;

    const host = runtime.runSync(Effect.map(TabHost, (h) => h));
    const tabId = `tab${tab}`;
    const navigation = host.session.info(tabId)?.navigation;
    expect(navigation).toBeDefined();
    world.browser.holdFindReply = true;
    await fill("Find in page", "device");
    await until(alpha, page, Page, (p) => p.find.status === "Loading" && p.find.ticket !== firstTicket);
    const latestTicket = page.runSync(Page.use((m) => m.get())).find.ticket;

    await drawn(() => {
      world.browser.emitFindResult?.({ session: host.session.session, id: tabId, navigation, ticket: firstTicket, count: 4, index: 2, done: true });
      world.browser.emitFindResult?.({ session: host.session.session, id: tabId, navigation: "9999", ticket: latestTicket, count: 9, index: 1, done: true });
      world.browser.emitFindResult?.({ session: host.session.session, id: tabId, navigation, count: 9, index: 1, done: true });
    });
    expect(page.runSync(Page.use((m) => m.get())).find.status).toBe("Loading");

    await drawn(() => {
      world.browser.emitFindResult?.({ session: host.session.session, id: tabId, navigation, ticket: latestTicket, count: 2, index: 1, done: true });
    });
    await until(alpha, page, Page, (p) => p.find.status === "Loaded" && p.matches === 2 && p.position === 1);
    expect(document.querySelector('[role="search"][aria-label="Find in page"] [role="status"]')?.textContent).toBe("1 of 2");
  });

  it('Marks underlying Browser bar inert while fullscreen Library or Tabs Switcher covers it (spec/app/browser/index.md, "Story: Open, pick and close tabs"; spec/app/browser/library.md, "Story: Keep bookmarks")', async () => {
    const { alpha, runtime } = await openHydratedPhoneBrowser();
    const barButton = () => button(/^Edit address/);
    expect(barButton()?.closest("[inert]")).toBeNull();

    const assertInertWhile = async (layer: "Library" | "Switcher", openLayer: () => Promise<void>) => {
      await openLayer();
      await until(alpha, runtime, Tabs, (s) => s.layer === layer);
      expect(barButton()?.closest("[inert]")).not.toBeNull();
      await press("Back to page");
      await until(alpha, runtime, Tabs, (s) => s.layer === "Uncovered");
      expect(barButton()?.closest("[inert]")).toBeNull();
    };

    await assertInertWhile("Library", async () => {
      await press("Menu");
      await press("Library, bookmarks and history");
    });
    await assertInertWhile("Switcher", () => press(/^Tabs,/));
  });

  it(`Handles BROWSER_BACK, BROWSER_FORWARD, BROWSER_RELOAD view-interact commands on the observed tab and refuses stale revisions (spec/app/browser/address.md, "Back and forward move through the tab's own pages")`, async () => {
    const { alpha, asking, runtime, world } = await askingOnBrowser();
    const tab = selectedTab(runtime);
    const page = selectedPage(runtime, tab);
    layOutNativePage(new DOMRect(0, 64, 412, 700));
    await go("news.example/on-device-agents");
    await until(alpha, page, Page, (p) => p.phase === "Shown");
    await go("enclave.example/keys-in-hardware");
    await until(alpha, page, Page, (p) => p.phase === "Shown" && p.behind === 1);

    const clientId = asking.runSync(Effect.map(Views, (views) => views.clientId));
    await vi.waitFor(() => expect([...world.platform.listening].some((one) => one.topic === "view" && one.clientId === clientId)).toBe(true));
    const host = runtime.runSync(Effect.map(TabHost, (h) => h));
    const selection = host.session.selection(`tab${tab}`);
    expect(selection).toBeDefined();

    const sendCommand = (requestId: string, subaction: "back" | "forward" | "reload", observedSelection?: { id: string; revision: string }) => {
      publish(world.platform, "view", {
        stream: "view-interact",
        payload: {
          clientId,
          frame: {
            type: "view:interact",
            installationId: world.notes.owner,
            viewId: "browser",
            viewType: "gui",
            capability: "browser-command",
            params: { command: { subaction }, ...(observedSelection === undefined ? {} : { selection: observedSelection }) },
            requestId,
          },
        },
      });
    };

    sendCommand("req-stale", "back", { id: selection!.id, revision: "stale-revision" });
    await vi.waitFor(() => expect(world.notes.views.some((entry) => entry.path === "result" && entry.body.requestId === "req-stale")).toBe(true));
    const staleResult = world.notes.views.find((entry) => entry.path === "result" && entry.body.requestId === "req-stale");
    expect(staleResult?.body.result).toMatchObject({ ok: false, code: "STALE_REF" });
    expect(await committedAddress(runtime, world.browser.tabs)).toBe("https://enclave.example/keys-in-hardware");

    sendCommand("req-back", "back", { id: selection!.id, revision: selection!.revision });
    await vi.waitFor(() => expect(world.notes.views.some((entry) => entry.path === "result" && entry.body.requestId === "req-back")).toBe(true));
    const backResult = world.notes.views.find((entry) => entry.path === "result" && entry.body.requestId === "req-back");
    expect(backResult?.body.result).toEqual({ ok: true, data: { dispatched: true, completed: false, requiresReadback: false } });
    await until(alpha, selectedPage(runtime, tab), Page, (p) => p.phase === "Shown" && p.ahead === 1);
    expect(await committedAddress(runtime, world.browser.tabs)).toBe("https://news.example/on-device-agents");

    sendCommand("req-forward", "forward");
    await vi.waitFor(() => expect(world.notes.views.some((entry) => entry.path === "result" && entry.body.requestId === "req-forward")).toBe(true));
    await until(alpha, selectedPage(runtime, tab), Page, (p) => p.phase === "Shown" && p.behind === 1);
    expect(await committedAddress(runtime, world.browser.tabs)).toBe("https://enclave.example/keys-in-hardware");

    sendCommand("req-reload", "reload");
    await vi.waitFor(() => expect(world.notes.views.some((entry) => entry.path === "result" && entry.body.requestId === "req-reload")).toBe(true));
    const reloadResult = world.notes.views.find((entry) => entry.path === "result" && entry.body.requestId === "req-reload");
    expect(reloadResult?.body.result).toEqual({ ok: true, data: { dispatched: true, completed: false, requiresReadback: false } });
  });

  it(`Executes approved Browser control operations (search, tabs, switcher, find, history, single-tab close) and refuses close-all (spec/app/browser/index.md, "Story: Open, pick and close tabs"; spec/app/browser/index.md, "The agent searches, opens, switches, lists and closes tabs and moves through a tab's pages only as the owner's own taps would"; spec/app/browser/address.md, "Story: Find in page")`, async () => {
    const world = { ...scene(), phone: true, image: true };
    const review = textReview(world.notes.owner, "browser-search-review", { type: "browser_search", query: "alpha phone" });
    world.telephony.textReview = review;
    const { alpha, ask: askRuntime, runtime } = await askingBeside(world);
    world.ask.nextReplyChunks = ["Ready to search the web."];
    world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
    await press("Open conversation");
    await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
    await sendFromComposer(alpha, askRuntime, "Search the web for alpha phone");
    await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("Search the web")));
    await press("Approve");
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    await vi.waitFor(async () => expect(await committedAddress(runtime, world.browser.tabs)).toBe("https://www.google.com/search?q=alpha%20phone"), { timeout: 10_000 });
    const searchTab = selectedTab(runtime);
    const alwaysCurrent = () => Promise.resolve(true);

    expect(await runtime.runPromise(runBrowserControl({ type: "browser_tab_new", private: true }, alwaysCurrent))).toBe(true);
    const privateTab = selectedTab(runtime);
    expect(privateTab).not.toBe(searchTab);
    expect(runtime.runSync(Effect.flatMap(Tabs, (m) => m.get())).privates).toContain(privateTab);

    expect(await runtime.runPromise(runBrowserControl({ type: "browser_tabs_show" }, alwaysCurrent))).toBe(true);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Switcher");

    expect(await runtime.runPromise(runBrowserControl({ type: "browser_tab_switch", target: "google" }, alwaysCurrent))).toBe(true);
    await until(alpha, runtime, Tabs, (s) => s.selected === searchTab && s.layer === "Uncovered");

    await go("news.example/on-device-agents");
    await until(alpha, selectedPage(runtime, searchTab), Page, (p) => p.phase === "Shown" && p.behind === 1);
    expect(await runtime.runPromise(runBrowserControl({ type: "browser_find", text: "agent" }, alwaysCurrent))).toBe(true);
    await until(alpha, selectedPage(runtime, searchTab), Page, (p) => p.finding && p.find.status === "Loaded" && p.matches === 4);

    expect(await runtime.runPromise(runBrowserControl({ type: "browser_history", action: "back" }, alwaysCurrent))).toBe(true);
    await until(alpha, selectedPage(runtime, searchTab), Page, (p) => p.phase === "Shown" && p.ahead === 1);
    expect(await committedAddress(runtime, world.browser.tabs)).toBe("https://www.google.com/search?q=alpha%20phone");

    expect(await runtime.runPromise(runBrowserControl({ type: "browser_tab_close", all: true }, alwaysCurrent))).toBe(false);
    expect(await runtime.runPromise(runBrowserControl({ type: "browser_tab_close", target: String(runtime.runSync(Effect.flatMap(Tabs, (m) => m.get())).open.indexOf(privateTab) + 1) }, alwaysCurrent))).toBe(true);
    await until(alpha, runtime, Tabs, (s) => !s.open.includes(privateTab));

    expect(await runtime.runPromise(runBrowserControl({ type: "browser_tab_switch", target: "the reddit tab" }, alwaysCurrent))).toBe(true);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Switcher" && s.selected === searchTab);
    expect(await runtime.runPromise(runBrowserControl({ type: "browser_tab_new" }, alwaysCurrent))).toBe(true);
    const otherGoogle = await goSecure(alpha, runtime, "https://www.google.com/");
    expect(await runtime.runPromise(runBrowserControl({ type: "browser_tab_switch", target: "the google.com tab" }, alwaysCurrent))).toBe(true);
    await until(alpha, runtime, Tabs, (s) => s.layer === "Switcher" && s.selected === otherGoogle.tab);
    expect(await runtime.runPromise(runBrowserControl({ type: "browser_tab_close", target: "google" }, alwaysCurrent))).toBe(false);
  });

  it(`Cancelling the native page reading dialog ends the reading cleanly without an unavailable banner (spec/app/browser/reading.md, "Cancel, Back, Alpha going to the background and the page loading something else all end the reading, and sending nothing")`, async () => {
    const world = { ...scene(), phone: true, image: true };
    world.browser.reviewQuestion = () => Promise.reject(Object.assign(new Error("Reading cancelled"), { code: "reading-cancelled" }));
    const { alpha, runtime } = await askingOnBrowser(world);
    await goSecure(alpha, runtime, "https://example.test/article", "normal");
    placeNative();
    await press("Menu");
    await runtime.runPromise(reviewPage(selectedTab(runtime), "Ask"));
    await until(alpha, runtime, Reader, (state) => state.phase === "Idle");
    expect(document.body.textContent).not.toContain("Page reading unavailable");
  });

  it(`Offers a boolean-only login autofill pill on committed HTTPS normal tabs and hides it on dismiss or private tabs (spec/app/browser/autofill.md, "Story: Offer saved login autofill on a committed HTTPS site")`, async () => {
    const world = { ...scene(), phone: true, image: true };
    world.settings.matchedLoginOrigins.push("https://news.example");
    vi.stubGlobal("indexedDB", memoryIndexedDB());
    onTestFinished(() => { vi.unstubAllGlobals(); });
    const { alpha } = await open(world, only("home", "view:Browser", "view:Settings"));
    await until(alpha, home.runtime(alpha), Home, (h) => h.tiles.load.status === "Loaded");
    const runtime = browser.runtime(alpha);
    await press("Browser");
    await until(alpha, runtime, Tabs, (s) => s.hydrated);
    const waiting = Promise.withResolvers<void>();
    const release = Promise.withResolvers<void>();
    world.settings.beforeLoginMatch = async () => {
      waiting.resolve();
      await release.promise;
    };
    try {
      await goSecure(alpha, runtime, "https://news.example/on-device-agents", "normal");
      await waiting.promise;
      await seen(false);
      await until(alpha, runtime, Autofill, (s) => !s.uncovered && !s.probing && s.origin === "");
      world.settings.matchedLoginOrigins.length = 0;
      world.settings.beforeLoginMatch = undefined;
      await seen(true);
      await until(alpha, runtime, Autofill, (s) => !!s.httpsDocument && !s.probing && !s.matched);
    } finally { release.resolve(); }
    expect(button(/Fill news\.example login/)).toBeUndefined();
    world.settings.matchedLoginOrigins.push("https://news.example");
    const tab = selectedTab(runtime);
    await drawn(() => world.browser.navigateFromPage?.(`tab${tab}`, "https://news.example/another"));
    await until(alpha, runtime, Autofill, (s) => offerOf(s).tag === "OfferLogin");
    await vi.waitFor(() => expect(button(/Fill news\.example login/)).toBeDefined());
    const fill = button(/Fill news\.example login/);
    if (!fill) throw new Error("Missing login offer");
    expect(isScreenTargetProtected(fill)).toBe(true);
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "raise", detent: "Sheet" }))));
    await until(alpha, runtime, Autofill, (s) => !s.uncovered && !s.matched && !s.probing);
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }))));
    await until(alpha, runtime, Autofill, (s) => offerOf(s).tag === "OfferLogin");
    await press(/Fill news\.example login/);
    await until(alpha, alpha.runtime, Settings, (s) => s.page === "BrowserPasswordsPage");
    await until(alpha, runtime, Autofill, (s) => !s.uncovered && !s.matched && !s.probing);
    await press("Back to Settings");
    await hardware("back");
    await until(alpha, runtime, Autofill, (s) => offerOf(s).tag === "OfferLogin");

    await press("Dismiss login autofill");
    await until(alpha, runtime, Autofill, (s) => s.dismissed && offerOf(s).tag === "NoOffer");
    expect(button(/Fill news\.example login/)).toBeUndefined();

    await goSecure(alpha, runtime, "https://news.example/on-device-agents", "private");
    await until(alpha, runtime, Autofill, (s) => s.privateTab && !s.probing && offerOf(s).tag === "NoOffer");
    expect(button(/Fill news\.example login/)).toBeUndefined();
  });

  it(`Shows a determinate progress bar while loading, a Speed Dial on new tabs, and a Retry error overlay when a page fails (spec/app/browser/address.md, "Story: Watch a page load"; spec/app/browser/address.md, "Reload loads a shown, failed or stopped page again"; spec/app/browser/library.md, "Story: Keep bookmarks")`, async () => {
    const world = { ...scene(), phone: true, image: true };
    const { alpha, runtime } = await onHydratedBrowser(world);
    const hold = Promise.withResolvers<void>();
    world.browser.hold = hold.promise;
    await go("news.example/on-device-agents");
    const page = selectedPage(runtime);
    await until(alpha, page, Page, (p) => p.phase === "Loading");
    const bar = document.querySelector('[role="progressbar"][aria-label="Loading website"]');
    expect(bar?.getAttribute("aria-valuenow")).toBe("30");
    expect(bar?.getAttribute("aria-valuemin")).toBe("0");
    expect(bar?.getAttribute("aria-valuemax")).toBe("100");
    hold.resolve();
    world.browser.hold = undefined;
    await until(alpha, page, Page, (p) => p.phase === "Shown");

    await press("Menu");
    await press("New tab");
    await until(alpha, runtime, Tabs, (s) => s.open.length === 2);
    await press("Cancel editing");
    await until(alpha, runtime, Tabs, (s) => s.layer === "Uncovered");
    const dial = document.querySelector('nav[aria-label="Recent sites"]');
    expect(dial).not.toBeNull();
    const newsTile = button("news.example");
    expect(newsTile).toBeDefined();
    expect(newsTile?.textContent).toContain("N");
    await press("news.example");
    await until(alpha, selectedPage(runtime), Page, (p) => p.phase === "Shown");

    await press("Menu");
    await press("New private tab");
    await until(alpha, runtime, Tabs, (s) => s.open.length === 3);
    await press("Cancel editing");
    await until(alpha, runtime, Tabs, (s) => s.layer === "Uncovered");
    expect(document.querySelector('nav[aria-label="Recent sites"]')).toBeNull();

    world.browser.failing.set("down.example", "unreachable");
    await go("down.example/today");
    const failedPage = selectedPage(runtime);
    await until(alpha, failedPage, Page, (p) => p.phase === "Failed");
    expect(document.body.textContent).toContain("Page unavailable");
    expect(document.body.textContent).toContain("down.example/today");
    expect(button("Retry")).toBeDefined();

    world.browser.failing.clear();
    await press("Retry");
    await until(alpha, failedPage, Page, (p) => p.phase === "Shown");
    expect(button("Retry")).toBeUndefined();
  });
});
