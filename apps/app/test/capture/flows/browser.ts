import type { Page } from "playwright";
import { askedPage, textReview } from "../../fakes/text-review.ts";
import type { AreaFlows, Capture, Flow } from "../flow.ts";
import { control } from "./assistant.ts";

const button = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).first();
const tap = (page: Page, name: string | RegExp) => button(page, name).click();
const onTop = (page: Page, name: string) => page.getByRole("dialog").or(page.getByRole("alertdialog")).last().getByRole("button", { name, exact: true }).first().click();
/** The shown tab's frame, past the sentence Android's tab host draws in it while its page loads. */
const shown = (page: Page) => page.locator("[data-fake-browser-page]").filter({ hasNotText: "Loading page…" }).first().waitFor();

async function openBrowser({ page, open }: Capture) {
  await open("Browser");
  await button(page, /^Edit address|^Search or type address/).waitFor();
  await page.waitForTimeout(800);
}

async function go(page: Page, text: string) {
  const search = button(page, "Search or type address");
  await ((await search.isVisible()) ? search : button(page, /^Edit address/)).click();
  await page.getByLabel("Address", { exact: true }).fill(text);
  await page.getByLabel("Address", { exact: true }).press("Enter");
}

async function inMenu(page: Page, item: string) {
  await tap(page, "Menu");
  await button(page, item).click();
}

async function library(page: Page, tab: "History" | "Bookmarks") {
  await inMenu(page, "Library, bookmarks and history");
  await page.getByRole("tab", { name: tab }).click();
}

/** Every load from now on waits, loading, until `release` lets it commit. */
async function holdLoads({ onPhone }: Capture) {
  await onPhone((world) => {
    world.browser.hold = new Promise((resolve) => { (globalThis as { releaseLoads?: (value: unknown) => void }).releaseLoads = resolve; });
  });
}

async function release({ onPhone }: Capture) {
  await onPhone((world) => {
    world.browser.hold = undefined;
    (globalThis as { releaseLoads?: (value: unknown) => void }).releaseLoads?.(undefined);
  });
}

/** The tab host refuses `methods` from now on. */
const refuse = ({ onPhone }: Capture, ...methods: string[]) => onPhone((world, refused) => { world.browser.refusing = [...(refused as string[])]; }, methods);

/** The toast or notice that says `words`. */
const told = (page: Page, words: string) => page.getByText(words, { exact: true }).first().waitFor();

/** The native boundary of the page, where a flow holds a call back. */
interface Boundary {
  Capacitor: { nativePromise: (plugin: string, method: string, options: unknown) => Promise<unknown> };
  captureResume?: () => void;
}

/** Every call of the tab host's `method` from now on waits for `resume`. */
const stall = ({ onPhone }: Capture, method: string) => onPhone((_world, held) => {
  const native = globalThis as unknown as Boundary;
  const { nativePromise } = native.Capacitor;
  let waiting: Promise<void> | undefined = new Promise((resolve) => {
    native.captureResume = () => { waiting = undefined; resolve(); };
  });
  native.Capacitor.nativePromise = async (plugin, name, options) => {
    if (plugin === "AlphaBrowser" && name === held) await waiting;
    return nativePromise(plugin, name, options);
  };
}, method);

const resume = ({ onPhone }: Capture) => onPhone(() => { (globalThis as unknown as Boundary).captureResume?.(); });

/** The phone keeps the saved session through a restart of the page, and does not while a flow says it could not save or read it. */
const keptSession: NonNullable<Flow["phone"]> = (world) => {
  const kept = sessionStorage.getItem("capture-session");
  if (kept !== null) world.browser.saved = JSON.parse(kept) as typeof world.browser.saved;
  if (sessionStorage.getItem("capture-unread") !== null) world.browser.refusing = ["browsingState"];
  world.browser.beforeSave = (saved) => {
    if (sessionStorage.getItem("capture-unsaved") !== null) return Promise.reject(new Error("The phone could not save"));
    sessionStorage.setItem("capture-session", JSON.stringify(saved));
    return Promise.resolve();
  };
};

/** Whether the phone cannot save, or read, the session from now on. */
const flag = (page: Page, name: "capture-unsaved" | "capture-unread", on: boolean) => page.evaluate(([key, set]) => { if (set === "on") sessionStorage.setItem(key ?? "", "on"); else sessionStorage.removeItem(key ?? ""); }, [name, on ? "on" : "off"]);

async function restarted(page: Page) {
  await page.reload();
  await button(page, /^Edit address|^Search or type address/).waitFor({ timeout: 60_000 });
  await page.waitForTimeout(1500);
}

/** A site with no HTTPS connection. Typed as http, the phone's tab host loads its HTTPS form in its place (`AlphaBrowserPlugin.load`, `upgradedAddress`) and fails it as insecure, so the tab holds the https address and never commits. */
const insecureSite = "cafe.example";

/** The agent's BROWSER_OPEN refused: no operation, its code, and eliza's own words (plugin-browser `screen-open.vibe` and `proposal.vibe`, `REPLIES`). */
const refusedOpen = [{ action: "BROWSER_OPEN", data: { actionName: "BROWSER_OPEN", code: "DEVICE_BROWSER_NOT_REQUESTED" } }];

async function newTab(page: Page) {
  await tap(page, /^Tabs\b/);
  await tap(page, "New tab");
  if (await button(page, "Cancel editing").isVisible()) await tap(page, "Cancel editing");
}

export const browser: AreaFlows = {
  area: "browser",
  flows: [
    {
      id: "tabs",
      title: "Open, pick and close tabs",
      stories: [
        'spec/app/browser/index.md, "Story: Open, pick and close tabs"',
        'spec/app/browser/shared.md, "Story: Tell normal tabs from private tabs"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await shot("Browser on its saved tab");
        await tap(page, "Menu");
        await shot("the Browser menu");
        await capture.press("back");
        await tap(page, /^Tabs\b/);
        await shot("the tab switcher: one new tab at launch");
        await capture.press("back");
        await inMenu(page, "New private tab");
        await shot("a new private tab, address open");
        await tap(page, "Cancel editing");
        await shot("a blank private tab, its mark in the bar");
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await shot("a private page");
        await tap(page, /^Tabs\b/);
        await shot("switcher: a private tab beside normal ones");
        await tap(page, /^Close tab \d+, New tab$/);
        await shot("one tab closed");
        await page.locator("button[aria-current=true]").first().click();
        await shot("back on the tab picked");
      },
    },
    {
      id: "address",
      title: "Go where I typed: addresses, searches, refusals",
      stories: ['spec/app/browser/address.md, "Story: Go where I typed"'],
      async run(capture) {
        const { page, shot, press } = capture;
        await openBrowser(capture);
        await tap(page, /^Edit address|^Search or type address/);
        await shot("the address bar open, suggestions from history");
        await page.getByLabel("Address", { exact: true }).fill("keys");
        await shot("suggestions narrowed as I type");
        await page.getByLabel("Address", { exact: true }).fill("https://owner:example@private.example");
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await page.getByRole("alert").first().waitFor();
        await shot("an address with a password is refused");
        await page.getByLabel("Address", { exact: true }).fill(`https://news.example/${"a".repeat(8200)}`);
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await told(page, "This address is too long.");
        await shot("an address too long is refused");
        await tap(page, "Cancel editing");
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await shot("a secure page, its mark beside the address");
        await holdLoads(capture);
        await go(page, "keys in hardware");
        await page.getByRole("progressbar", { name: "Loading website" }).waitFor();
        await shot("a search under way");
        await release(capture);
        await go(page, "on device agents");
        await shown(page);
        await page.waitForTimeout(500);
        await shot("words typed become a search");
        await press("back");
        await shown(page);
        await shot("Back: the page before");
      },
    },
    {
      id: "load",
      title: "Watch a page load, fail and reload",
      stories: [
        'spec/app/browser/address.md, "Story: Watch a page load"',
        'spec/app/browser/share.md, "Story: Open the page in another browser"',
      ],
      phone: (world) => {
        world.browser.failing.set("plain.example", "insecure");
        world.browser.failing.set("down.example", "unreachable");
      },
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "plain.example");
        await shown(page);
        await shot("a site with no secure connection");
        await go(page, "down.example/today");
        await button(page, "Open in browser").waitFor();
        await shot("a page that could not load, another browser offered");
        await tap(page, "Open in browser");
        await page.waitForTimeout(500);
        await shot("handed to another browser: the page stays as it was");
        await onPhoneClear(capture);
        await inMenu(page, "Reload page");
        await shown(page);
        await shot("reloaded once the network is back");
        await holdLoads(capture);
        await go(page, "news.example/on-device-agents");
        await page.getByRole("progressbar", { name: "Loading website" }).waitFor();
        await shot("a page loading, Stop offered");
        await tap(page, "Stop loading");
        await page.getByText("Loading stopped. Reload from the menu to try again.").waitFor();
        await shot("the load stopped: the page says so, and to reload from the menu");
        await release(capture);
        await inMenu(page, "Reload page");
        await shown(page);
        await shot("the stopped page reloaded");
        await capture.onPhone((world) => {
          const shownTab = world.browser.shown?.id;
          if (shownTab !== undefined) world.browser.navigateFromPage?.(shownTab, "https://enclave.example/keys-in-hardware");
        });
        await page.getByText("enclave.example").first().waitFor();
        await page.waitForTimeout(500);
        await shot("the page went on to another by itself");
        await tap(page, "Previous page");
        await shown(page);
        await page.waitForTimeout(500);
        await shot("back: forward now offered");
        await tap(page, "Next page");
        await shown(page);
        await page.waitForTimeout(500);
        await shot("forward again");
        await refuse(capture, "openFailedPage");
        await capture.onPhone((world) => { world.browser.failing.set("down.example", "unreachable"); });
        await go(page, "down.example/today");
        await button(page, "Open in browser").waitFor();
        await tap(page, "Open in browser");
        await page.getByText(/other browser/).first().waitFor();
        await shot("the other browser could not open the failed page");
      },
    },
    {
      id: "private",
      title: "Browse privately and leave private browsing",
      stories: [
        'spec/app/browser/address.md, "Story: Browse privately"',
        'spec/app/browser/share.md, "Story: Open the page in another browser"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await inMenu(page, "New private tab");
        await page.getByLabel("Address", { exact: true }).fill("enclave.example/keys-in-hardware");
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await shown(page);
        await shot("a private page");
        await inMenu(page, "Open externally, passkeys unsupported here");
        await shot("leaving private browsing asks first");
        await onTop(page, "Cancel");
        await shot("cancelled: still private, the menu open");
        await capture.press("back");
        await inMenu(page, "Open externally, passkeys unsupported here");
        await onTop(page, "Choose browser");
        await page.waitForTimeout(500);
        await shot("handed to another browser after confirming: Alpha stays as it was");
        await refuse(capture, "openExternalBrowser");
        await inMenu(page, "Open externally, passkeys unsupported here");
        await onTop(page, "Choose browser");
        await told(page, "Could not open the browser. The page is still here.");
        await shot("the other browser could not open: the page is still here");
        await inMenu(page, "New tab");
        await tap(page, "Cancel editing");
        await inMenu(page, "Open externally, passkeys unsupported here");
        await told(page, "Load an HTTPS page before opening another browser.");
        await shot("a blank tab: load an HTTPS page first");
      },
    },
    {
      id: "find",
      title: "Find in page",
      stories: ['spec/app/browser/address.md, "Story: Find in page"'],
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await inMenu(page, "New tab");
        await tap(page, "Cancel editing");
        await inMenu(page, "Find in page");
        await page.getByText("Load a page before finding text in it.").waitFor();
        await shot("find on a blank tab: load a page first");
        await capture.press("back");
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await inMenu(page, "Find in page");
        await page.getByLabel("Find in page", { exact: true }).last().fill("agent");
        await page.getByText("1 of 4").waitFor();
        await shot("four matches, the first shown");
        await tap(page, "Next match");
        await page.getByText("2 of 4").waitFor();
        await shot("next match: 2 of 4");
        await tap(page, "Previous match");
        await tap(page, "Previous match");
        await page.getByText("4 of 4").waitFor();
        await shot("previous wraps round: 4 of 4");
        await page.getByLabel("Find in page", { exact: true }).last().fill("absent");
        await page.getByText("No matches").waitFor();
        await shot("no matches");
        await capture.press("back");
        await shot("find closed by Back");
      },
    },
    {
      id: "library",
      title: "Bookmarks and history",
      stories: [
        'spec/app/browser/library.md, "Story: Keep bookmarks"',
        'spec/app/browser/library.md, "Story: Look back through history"',
      ],
      async run(capture) {
        const { page, shot, press } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await inMenu(page, "Bookmark");
        await page.waitForTimeout(600);
        await tap(page, "Menu");
        await button(page, "Bookmarked").waitFor();
        await shot("bookmarked: the menu says so");
        await capture.press("back");
        await library(page, "Bookmarks");
        await shot("the bookmarks");
        await tap(page, "Remove bookmark Keys in the chip");
        await page.waitForTimeout(600);
        await shot("one bookmark removed");
        await page.getByRole("tab", { name: "History" }).click();
        await shot("the history");
        await tap(page, "Remove from history Keys in the chip");
        await page.waitForTimeout(800);
        await shot("one visit removed");
        await tap(page, "Clear history");
        await shot("clearing history: choose a range");
        await page.locator("#alpha-history-range").click();
        await page.getByRole("option", { name: "All time" }).click();
        await page.getByRole("group", { name: "Clear history options" }).getByRole("button", { name: "Clear history" }).click();
        await shot("clearing all history asks first");
        await onTop(page, "Clear history");
        await page.waitForTimeout(800);
        await shot("history cleared");
        await press("back");
      },
    },
    {
      id: "clear-all",
      title: "Clear all browsing data, and one site's data",
      stories: [
        'spec/app/browser/index.md, "Story: Clear all browsing data"',
        'spec/app/browser/site.md, "Story: Clear a site\'s data"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await inMenu(page, "Clear site data");
        await shot("clearing this site's data asks first");
        await onTop(page, "Clear data");
        await page.waitForTimeout(600);
        await shot("the site's data cleared");
        await refuse(capture, "clearSiteData");
        await inMenu(page, "Clear site data");
        await onTop(page, "Clear data");
        await told(page, "Could not clear data for news.example.");
        await shot("clearing the site's data failed: nothing forgotten");
        await refuse(capture);
        await inMenu(page, "New private tab");
        await tap(page, "Cancel editing");
        await library(page, "History");
        await tap(page, "Clear history");
        await tap(page, "Reset browser data");
        await shot("resetting all browsing data asks first");
        await onTop(page, "Clear data");
        await page.waitForTimeout(800);
        await shot("all browsing data cleared, the private tab kept");
        await tap(page, /^Tabs\b/);
        await shot("the tabs left after clearing");
      },
    },
    {
      id: "restart",
      title: "Keep my tabs and session through a restart",
      stories: [
        'spec/app/browser/index.md, "Story: Keep my tabs through a restart"',
        'spec/app/browser/index.md, "Story: Save the session"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await newTab(page);
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await inMenu(page, "New private tab");
        await tap(page, "Cancel editing");
        await tap(page, /^Tabs\b/);
        await shot("before the restart: two saved pages and a private tab");
        await page.reload();
        await button(page, /^Edit address|^Search or type address/).waitFor({ timeout: 60_000 });
        await page.waitForTimeout(800);
        await shot("after the restart: Browser again");
        await tap(page, /^Tabs\b/);
        await shot("the saved tabs back, the private one gone");
        await page.getByRole("button", { name: /Keys in the chip/ }).first().click();
        await shown(page);
        await shot("a restored tab loads when shown");
      },
    },
    {
      id: "share",
      title: "Share the page",
      stories: ['spec/app/browser/share.md, "Story: Share the page"'],
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await inMenu(page, "Share");
        await page.waitForTimeout(600);
        await shot("handed to Android's share sheet, which Android draws: the page stays");
        await inMenu(page, "Copy link");
        await page.waitForTimeout(400);
        await shot("link copied");
        await inMenu(page, "Email this page");
        await page.waitForTimeout(1200);
        await shot("the page offered to Inbox");
        await capture.press("home");
        await capture.open("Browser");
        await shown(page);
        await refuse(capture, "share");
        await inMenu(page, "Share");
        await told(page, "Could not open the share sheet.");
        await shot("the share sheet could not open");
        await inMenu(page, "New tab");
        await tap(page, "Cancel editing");
        await inMenu(page, "Share");
        await told(page, "Load a page before sharing it.");
        await shot("a blank tab: load a page before sharing");
      },
    },
    {
      id: "reading",
      title: "Ask Alpha about the page, review an excerpt, hear it read",
      stories: [
        'spec/app/browser/reading.md, "Story: Ask Alpha about the page"',
        'spec/app/browser/reading.md, "Story: Review an excerpt to ask about"',
        'spec/app/browser/reading.md, "Story: Hear the page read aloud"',
      ],
      phone: (world) => {
        world.browser.reviewQuestion = () => Promise.resolve({ text: "Keeping the model and its memory on the device changes the answer." });
        world.browser.reviewReading = () => Promise.resolve({ readingToken: "on-device-review" });
        world.voice.holdPagePlayback = true;
      },
      world(world) {
        world.ask.nextReplyChunks = ["The page argues that an agent kept on your phone keeps your data with you."];
      },
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await inMenu(page, "Ask about page");
        await page.getByRole("dialog", { name: "Ask about selected content" }).waitFor();
        await shot("an excerpt of the page to review");
        await page.getByLabel("Question about content").fill("What does it say about keeping data?");
        await shot("the question written");
        await tap(page, "Add to chat");
        await page.waitForTimeout(1200);
        await shot("the excerpt in Ask Alpha's draft");
        await tap(page, "Send");
        await page.waitForTimeout(3000);
        await shot("Alpha answers about the page");
        await capture.press("back");
        await inMenu(page, "Read aloud");
        await page.waitForTimeout(1500);
        await shot("the page being read aloud on the phone");
      },
    },
    {
      id: "agent-open",
      title: "Let the agent open a page",
      stories: ['spec/app/browser/index.md, "Story: Let the agent open a page"'],
      world(world) {
        world.ask.nextReplyChunks = ["It's on your screen to open."];
        world.ask.nextActions = (metadata) => [{
          action: "BROWSER_OPEN",
          data: { actionName: "BROWSER_OPEN", mode: "open", operation: { type: "browser_navigate", url: "https://enclave.example/keys-in-hardware" }, clientId: String((metadata as { viewClientId?: unknown }).viewClientId), atOnce: false },
        }];
      },
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await tap(page, "Open conversation");
        await page.getByLabel("Message Alpha").fill("show me the article about keys in the chip");
        await tap(page, "Send");
        await button(page, "Open").waitFor();
        await shot("the agent's page waits for my Open");
        await tap(page, "Open");
        await shown(page);
        await shot("the agent's page opened");
      },
    },
    {
      id: "tabs-limits",
      title: "Eight tabs, a tab a page opens, the last tab closed",
      stories: ['spec/app/browser/index.md, "Story: Open, pick and close tabs"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await onPhone((world) => {
          const opener = world.browser.shown?.id ?? "tab1";
          const next = Math.max(0, ...[...world.browser.tabs.keys()].map((id) => Number(id.replace(/\D/g, "")) || 0)) + 1;
          world.browser.openFromPage?.(opener, `tab${String(next)}`, "https://tables.example/nopa");
        });
        await page.getByText("tables.exa").first().waitFor();
        await page.waitForTimeout(800);
        await shot("a page opened a new tab, its address in the bar");
        await tap(page, /^Tabs\b/);
        await shot("the switcher with the page's tab");
        await capture.press("back");
        for (let open = 2; open < 8; open += 1) await newTab(page);
        await tap(page, /^Tabs\b/);
        await shot("eight tabs open: no more new tabs");
        await capture.press("back");
        await tap(page, "Menu");
        await shot("eight tabs: the menu offers no new tab");
        await capture.press("back");
        await tap(page, /^Tabs\b/);
        for (let left = 8; left > 1; left -= 1) await page.getByRole("button", { name: /^Close / }).last().click();
        await shot("one tab left, the one with a page");
        await page.getByRole("button", { name: /^Close / }).first().click();
        await page.waitForTimeout(500);
        await shot("the last tab closed: one new tab in its place");
        await refuse(capture, "create");
        await capture.press("back");
        await go(page, "news.example/on-device-agents");
        await page.waitForTimeout(1500);
        await shot("Android could not make the tab");
      },
    },
    {
      id: "library-edges",
      title: "Bookmarks refused, full, unread, damaged, or not saved",
      stories: ['spec/app/browser/library.md, "Story: Keep bookmarks"'],
      phone: (world) => {
        world.browser.bookmarks = Array.from({ length: 100 }, (_, at) => ({ url: `https://saved${String(at)}.example/`, title: `Saved page ${String(at + 1)}` }));
        world.browser.failing.set("cafe.example", "insecure");
      },
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, insecureSite);
        await page.waitForTimeout(800);
        await tap(page, "Menu");
        await page.waitForTimeout(1500);
        await tap(page, "Bookmark");
        await page.waitForTimeout(300);
        await shot("a site with no HTTPS connection cannot be bookmarked");
        await capture.press("back");
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await inMenu(page, "Bookmark");
        await page.waitForTimeout(300);
        await shot("a hundred bookmarks: the list is full");
        await capture.press("back");
        await refuse(capture, "setBookmark");
        await library(page, "Bookmarks");
        await shot("a hundred bookmarks listed");
        await tap(page, "Remove bookmark Saved page 1");
        await told(page, "Could not change the bookmark.");
        await shot("removing a bookmark failed: nothing changed");
        await capture.press("back");
        await refuse(capture, "bookmarks");
        await library(page, "Bookmarks");
        await page.getByText("Could not read the library").first().waitFor();
        await shot("the library could not be read: Retry offered");
        await refuse(capture, "bookmarks:damaged");
        await tap(page, "Retry");
        await page.waitForTimeout(800);
        await shot("the bookmark list damaged: read again");
      },
    },
    {
      id: "reading-states",
      title: "Reading a page: under way, cancelled, blocked, unavailable",
      stories: [
        'spec/app/browser/reading.md, "Story: Review an excerpt to ask about"',
        'spec/app/browser/reading.md, "Story: Hear the page read aloud"',
      ],
      phone: (world) => {
        world.browser.reviewQuestion = () => new Promise((resolve) => {
          (globalThis as { releaseReview?: () => void }).releaseReview = () => { resolve({ text: "Keys are created inside it and never read out." }); };
        });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openBrowser(capture);
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await inMenu(page, "Ask about page");
        await page.waitForTimeout(600);
        await shot("Ask chosen: Alpha's part of the screen, over which Android draws its own Ask about this page? dialog");
        await onPhone(() => { (globalThis as { releaseReview?: () => void }).releaseReview?.(); });
        await page.getByRole("dialog", { name: "Ask about selected content" }).waitFor();
        await shot("the excerpt ready to review");
        await onTop(page, "Cancel");
        await page.waitForTimeout(500);
        await shot("cancelled: back on the page");
        await onPhone((world) => {
          const refused = () => Promise.reject<never>(Object.assign(new Error("Reading unavailable on a sensitive or ambiguous page"), { code: "sensitive-page" }));
          world.browser.reviewQuestion = refused;
          world.browser.reviewReading = refused;
        });
        await inMenu(page, "Ask about page");
        await page.getByText(/may contain credentials/).first().waitFor();
        await shot("a page that may hold secrets: nothing handed over");
        await inMenu(page, "Read aloud");
        await page.waitForTimeout(1500);
        await shot("read aloud blocked on a page with secrets");
        await tap(page, "Menu");
        await page.waitForTimeout(500);
        await shot("the menu opened: the secrets notice shows only now, over it");
      },
    },
    {
      id: "reading-unavailable",
      title: "A phone that cannot read pages aloud",
      stories: ['spec/app/browser/reading.md, "Story: Hear the page read aloud"'],
      phone: (world) => {
        world.browser.readingAvailable = false;
      },
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await tap(page, "Menu");
        const unavailable = page.getByRole("note", { name: "Page reading unavailable" }).or(page.getByRole("button", { name: "Page reading unavailable" }));
        await unavailable.first().waitFor();
        await unavailable.first().scrollIntoViewIfNeeded();
        await shot("page reading unavailable on this phone");
      },
    },
    {
      id: "ask-in-front",
      title: "Ask Alpha about the page in front",
      stories: ['spec/app/browser/reading.md, "Story: Ask Alpha about the page"'],
      world(world) {
        world.ask.nextReplyChunks = ["This page says keys made in the secure enclave never leave the chip, so actions can be checked against your phone."];
      },
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await tap(page, "Open conversation");
        await page.getByLabel("Message Alpha").fill("what is this page about?");
        await shot("a question typed while the page is in front");
        await tap(page, "Send");
        await page.getByText("never leave the chip").first().waitFor({ timeout: 30_000 });
        await shot("Alpha answers from the page it read once");
      },
    },
    {
      id: "agent-at-once",
      title: "The agent opens the page my whole message asked for",
      stories: ['spec/app/browser/index.md, "Story: Let the agent open a page"'],
      world(world) {
        world.ask.nextReplyChunks = ["Opening it now."];
        world.ask.nextActions = (metadata) => [{
          action: "BROWSER_OPEN",
          data: { actionName: "BROWSER_OPEN", mode: "open", operation: { type: "browser_navigate", url: "https://tables.example/nopa" }, clientId: String((metadata as { viewClientId?: unknown }).viewClientId), atOnce: true },
        }];
      },
      async run(capture) {
        const { page, shot, world } = capture;
        await openBrowser(capture);
        await tap(page, "Open conversation");
        await page.getByLabel("Message Alpha").fill("open tables.example/nopa");
        await tap(page, "Send");
        await shown(page);
        await page.waitForTimeout(800);
        await shot("the page the whole message asked for, opened at once");
        await tap(page, /^Tabs\b/);
        await shot("the agent's page in its own tab");
        await capture.press("back");
        world.ask.nextReplyChunks = ["Opening plain.example."];
        world.ask.nextActions = (metadata) => [{
          action: "BROWSER_OPEN",
          data: { actionName: "BROWSER_OPEN", mode: "open", operation: { type: "browser_navigate", url: "https://plain.example/" }, clientId: String((metadata as { viewClientId?: unknown }).viewClientId), atOnce: true },
        }];
        await tap(page, "Open conversation");
        await page.getByLabel("Message Alpha").fill("open http://plain.example");
        await tap(page, "Send");
        await page.waitForTimeout(3000);
        await shot("an http address I asked for, handed over and opened as its HTTPS one");
      },
    },
    {
      id: "load-failed",
      title: "A page that fails says why, in the sentence Android's tab host draws (AlphaBrowserCopy.pageError), copied by the fake host",
      stories: ['spec/app/browser/address.md, "Story: Watch a page load"'],
      phone: (world) => {
        world.browser.failing.set("plain.example", "insecure");
        world.browser.failing.set("down.example", "unreachable");
      },
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "plain.example");
        await page.getByText("This site has no secure (HTTPS) connection, so it can’t be opened.").first().waitFor();
        await shot("no secure connection: the page's own failure message says why");
        await go(page, "down.example/today");
        await page.getByText("The page didn’t load. Check the address and connection, then reload.").first().waitFor();
        await shot("a page that could not load says so, another browser offered");
      },
    },
    {
      id: "load-more",
      title: "A page that gives itself a new address, and the tabs pages open",
      stories: [
        'spec/app/browser/address.md, "Story: Watch a page load"',
        'spec/app/browser/index.md, "Story: Open, pick and close tabs"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const opensATab = () => onPhone((world) => {
          const opener = world.browser.shown?.id ?? "tab1";
          const next = Math.max(0, ...[...world.browser.tabs.keys()].map((id) => Number(id.replace(/\D/g, "")) || 0)) + 1;
          world.browser.openFromPage?.(opener, `tab${String(next)}`, "https://tables.example/nopa");
        });
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await onPhone((world) => {
          const id = world.browser.shown?.id;
          if (id !== undefined) world.browser.readdressFromPage?.(id, "https://news.example/on-device-agents?part=2");
        });
        await page.getByText(/part=2/).first().waitFor();
        await shot("the page gave itself a new address: still shown, still secure");
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await page.waitForTimeout(500);
        await inMenu(page, "New private tab");
        await page.getByLabel("Address", { exact: true }).fill("news.example/on-device-agents");
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await shown(page);
        await page.waitForTimeout(500);
        await opensATab();
        await page.waitForTimeout(1500);
        await shot("a private page opened a tab: private too, and what it shows");
        await tap(page, /^Tabs\b/);
        await shot("the switcher: the tab it opened is private");
        await page.getByRole("button", { name: /Keys in the chip/ }).first().click();
        await shown(page);
        for (let at = 0; at < 8; at += 1) {
          await tap(page, /^Tabs\b/);
          if (!(await button(page, "New tab").isEnabled())) break;
          await tap(page, "New tab");
          if (await button(page, "Cancel editing").isVisible()) await tap(page, "Cancel editing");
        }
        if (!(await page.getByRole("button", { name: /Keys in the chip/ }).first().isVisible())) await tap(page, /^Tabs\b/);
        await page.getByRole("button", { name: /Keys in the chip/ }).first().click();
        await shown(page);
        await opensATab();
        await page.waitForTimeout(1500);
        await shot("with eight tabs open, a tab a page opens is closed again at once");
        await tap(page, /^Tabs\b/);
        await shot("the switcher still holds eight");
      },
    },
    {
      id: "restart-kept",
      title: "My tabs through a restart: saved, not saved, unread and read again",
      stories: [
        'spec/app/browser/index.md, "Story: Keep my tabs through a restart"',
        'spec/app/browser/index.md, "Story: Save the session"',
      ],
      phone: keptSession,
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await newTab(page);
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await inMenu(page, "New private tab");
        await tap(page, "Cancel editing");
        await page.waitForTimeout(1500);
        await tap(page, /^Tabs\b/);
        await shot("before the restart: two pages and a private tab, saved");
        await restarted(page);
        await tap(page, /^Tabs\b/);
        await shot("after the restart: both pages back, the private tab gone");
        await page.getByRole("button", { name: /^(New tab|The case)/ }).last().click();
        await shown(page);
        await page.waitForTimeout(500);
        await shot("a restored tab shown: it loads its page");
        await flag(page, "capture-unsaved", true);
        await newTab(page);
        await go(page, "cafe.example");
        await page.waitForTimeout(2000);
        await shot("a page whose session the phone could not save: nothing is said");
        await restarted(page);
        await tap(page, /^Tabs\b/);
        await shot("after the restart: the tab that was never saved is not back");
        await page.getByRole("button", { name: /Back to page/ }).click();
        await flag(page, "capture-unsaved", false);
        await flag(page, "capture-unread", true);
        await restarted(page);
        await shot("a launch that could not read the saved session: one new tab");
        await tap(page, /^Tabs\b/);
        await shot("browsing unsaved: none of the saved tabs");
        await tap(page, "Back to page");
        await go(page, "plain.example");
        await page.waitForTimeout(1200);
        await refuse(capture);
        await capture.press("home");
        await capture.open("Browser");
        await page.waitForTimeout(2000);
        await tap(page, /^Tabs\b/);
        await shot("opened again: the saved session read, its tabs joined the open one");
      },
    },
    {
      id: "agent-refused",
      title: "The agent's page refused, declined, out of date, or with no room for its tab",
      stories: ['spec/app/browser/index.md, "Story: Let the agent open a page"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const asks = async (url: string, atOnce: boolean, words: string, said: string) => {
          world.ask.nextReplyChunks = [words];
          world.ask.nextActions = (metadata) => [{
            action: "BROWSER_OPEN",
            data: { actionName: "BROWSER_OPEN", mode: "open", operation: { type: "browser_navigate", url }, clientId: String((metadata as { viewClientId?: unknown }).viewClientId), atOnce },
          }];
          if (await button(page, "Open conversation").isVisible()) await tap(page, "Open conversation");
          await page.getByLabel("Message Alpha").fill(said);
          await tap(page, "Send");
          await page.getByText(words, { exact: true }).last().waitFor({ timeout: 30_000 });
          await page.waitForTimeout(2000);
        };
        const refusedAs = async (words: string, said: string) => {
          world.ask.nextReplyChunks = [words];
          world.ask.nextActions = () => refusedOpen;
          if (await button(page, "Open conversation").isVisible()) await tap(page, "Open conversation");
          await page.getByLabel("Message Alpha").fill(said);
          await tap(page, "Send");
          await page.getByText(said, { exact: true }).last().waitFor();
          await page.getByText(words, { exact: true }).last().waitFor({ timeout: 30_000 });
          await page.waitForTimeout(2000);
        };
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await refusedAs("I didn't open that address.", "open ftp://plain.example/");
        await shot("an address that is not HTTPS: nothing opens");
        await refusedAs("Tell me the address, like example.com.", "open https://sam:secret@example.com/");
        await shot("an address with a password in it: nothing opens");
        await refusedAs("I didn't open that address.", "show me ftp://files.example/ then");
        await shot("an address that is not HTTPS leaves no card either");
        await asks("https://plain.example/", false, "It's on your screen to open.", "show me http://plain.example/");
        await button(page, "Open").waitFor();
        await shot("an http address is offered as its HTTPS one");
        await tap(page, "Cancel");
        await page.waitForTimeout(600);
        await asks("https://enclave.example/keys-in-hardware", false, "Here is the article, on your screen to open.", "show me the article about keys");
        await button(page, "Open").waitFor();
        await tap(page, "Cancel");
        await page.waitForTimeout(800);
        await shot("cancelled: nothing opens");
        await asks("https://enclave.example/keys-in-hardware", false, "Here it is again, to open.", "show me it again");
        await button(page, "Open").waitFor();
        await capture.press("home");
        await asksPast(capture);
        if (await button(page, "Minimize chat").isVisible()) await tap(page, "Minimize chat");
        await capture.open("Browser");
        await page.waitForTimeout(1500);
        await shot("I asked something else meanwhile: what Browser shows of its card");
        if (await button(page, "Open").isVisible()) {
          await tap(page, "Open");
          await page.waitForTimeout(1500);
          await shot("Open on a card out of date: nothing opens");
        }
        if (await button(page, "Minimize chat").isVisible()) await tap(page, "Minimize chat");
        for (let at = 0; at < 8; at += 1) {
          await tap(page, /^Tabs\b/);
          if (!(await button(page, "New tab").isEnabled())) break;
          await tap(page, "New tab");
          if (await button(page, "Cancel editing").isVisible()) await tap(page, "Cancel editing");
        }
        if (await button(page, "Back to page").isVisible()) await tap(page, "Back to page");
        await asks("https://enclave.example/keys-in-hardware", true, "Opening the article.", "open enclave.example/keys-in-hardware");
        await shot("eight tabs are open: the agent's page has no room and does not open");
      },
    },
    {
      id: "library-more",
      title: "Bookmarks not added, not removed, and none at all",
      stories: ['spec/app/browser/library.md, "Story: Keep bookmarks"'],
      phone: (world) => { world.browser.failing.set("cafe.example", "insecure"); },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openBrowser(capture);
        await go(page, insecureSite);
        await page.waitForTimeout(1200);
        await tap(page, "Menu");
        await page.waitForTimeout(1500);
        await tap(page, "Bookmark");
        await page.waitForTimeout(1500);
        await shot("Bookmark pressed on a site with no HTTPS connection: what is said");
        await capture.press("back");
        await inMenu(page, "New tab");
        await tap(page, "Cancel editing");
        await inMenu(page, "Bookmark");
        await page.waitForTimeout(800);
        await shot("Bookmark pressed on a tab with no page");
        await capture.press("back");
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await refuse(capture, "setBookmark");
        await inMenu(page, "Bookmark");
        await page.waitForTimeout(1200);
        await shot("a bookmark that could not be added: what is seen over the page");
        await tap(page, "Menu");
        await page.waitForTimeout(500);
        await shot("the menu opened again: not bookmarked, and why");
        await capture.press("back");
        await refuse(capture);
        await library(page, "Bookmarks");
        await tap(page, "Remove bookmark Keys in the chip");
        await page.waitForTimeout(800);
        await shot("no bookmarks");
        await capture.press("back");
        await onPhone((world) => { world.browser.bookmarks = Array.from({ length: 12 }, (_, at) => ({ url: `https://saved${String(at)}.example/`, title: `Saved page ${String(at + 1)}` })); });
        await library(page, "Bookmarks");
        await page.waitForTimeout(800);
        await refuse(capture, "setBookmark");
        await button(page, "Remove bookmark Saved page 8").scrollIntoViewIfNeeded();
        await tap(page, "Remove bookmark Saved page 8");
        await told(page, "Could not change the bookmark.");
        await shot("a removal that failed: page 8 is still in the list");
        await capture.press("back");
        await refuse(capture, "bookmarks:damaged");
        await library(page, "Bookmarks");
        await page.getByText("Could not read the library").first().waitFor();
        await shot("the bookmark list is damaged: no offer to replace it");
      },
    },
    {
      id: "ask-context",
      title: "What a question takes from the page in front, and what it leaves",
      stories: ['spec/app/browser/reading.md, "Story: Ask Alpha about the page"'],
      world(world) {
        world.ask.metadata = [];
        const answers = () => {
          const sent = world.ask.metadata?.at(-1);
          const told = JSON.stringify(sent ?? {});
          const given = /"browserPage":\{/.test(told);
          const title = /"browserPage":\{.*?"title":"([^"]*)"/.exec(told)?.[1] ?? "";
          const unread = /"withheld":"unreadable"/.test(told);
          return [!given ? "No page came with your question, so I can't say what it shows." : unread ? `I know the page is ${title}, and I can't see its text.` : `I was given the text of ${title}.`];
        };
        Object.defineProperty(world.ask, "nextReplyChunks", { get: answers, set: () => undefined, configurable: true, enumerable: true });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const asks = async (words: string, answer: RegExp) => {
          if (await button(page, "Open conversation").isVisible()) await tap(page, "Open conversation");
          await page.getByLabel("Message Alpha").fill(words);
          await tap(page, "Send");
          await page.getByText(answer).last().waitFor({ timeout: 30_000 });
          await page.waitForTimeout(800);
        };
        const reads = (how: string) => onPhone((world, kind) => {
          const unreadable = (guard: { url: string }) => ({ url: guard.url, title: "Keys in the chip", withheld: "unreadable" });
          world.browser.pageContext = kind === "sensitive" ? (guard) => Promise.resolve({ url: new URL(guard.url).origin, title: "Keys in the chip", withheld: "sensitive-page" })
            : kind === "unreadable" ? (guard) => Promise.resolve(unreadable(guard))
            : kind === "late" ? (guard) => new Promise((resolve) => { (globalThis as unknown as Boundary).captureResume = () => { resolve(unreadable(guard)); }; }) : undefined;
        }, how);
        await onPhone((world) => { world.browser.failing.set("cafe.example", "insecure"); });
        await openBrowser(capture);
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await asks("what is this page about?", /I was given the text/);
        await shot("a committed HTTPS page goes with the question");
        await reads("sensitive");
        await asks("and now?", /No page came/);
        await shot("a page that may hold secrets hands over nothing");
        await reads("unreadable");
        await asks("can you see it?", /I can't see its text/);
        await shot("a page this phone cannot read goes by address and title");
        await reads("late");
        await page.getByLabel("Message Alpha").fill("is it there yet?");
        await tap(page, "Send");
        await page.waitForTimeout(1000);
        await resume(capture);
        await page.getByText(/I can't see its text/).nth(1).waitFor({ timeout: 30_000 });
        await page.waitForTimeout(800);
        await shot("a page not read within a second goes by address and title");
        await reads("read");
        await tap(page, "Minimize chat");
        await inMenu(page, "New private tab");
        await page.getByLabel("Address", { exact: true }).fill("enclave.example/keys-in-hardware");
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await shown(page);
        await asks("and this private one?", /No page came/);
        await shot("a private tab hands over nothing");
        await tap(page, "Minimize chat");
        await inMenu(page, "New tab");
        await tap(page, "Cancel editing");
        await asks("what about this tab?", /No page came/);
        await shot("a blank tab hands over nothing");
        await tap(page, "Minimize chat");
        await go(page, insecureSite);
        await page.waitForTimeout(1200);
        await asks("is this page any good?", /No page came/);
        await shot("a site with no HTTPS connection hands over nothing");
        await tap(page, "Minimize chat");
        await holdLoads(capture);
        await go(page, "news.example/on-device-agents");
        await page.getByRole("progressbar", { name: "Loading website" }).waitFor();
        await asks("and while it loads?", /No page came/);
        await shot("a page still loading hands over nothing");
        await release(capture);
        await capture.press("home");
        await asks("and from Home?", /No page came/);
        await shot("asked from Home: no page goes with it");
        await tap(page, "Minimize chat");
        await capture.open("Settings");
        await page.getByRole("button", { name: /^Privacy/ }).first().click();
        await page.getByRole("switch", { name: /^Browser page for Alpha/ }).first().click();
        await page.waitForTimeout(1200);
        await page.getByRole("switch", { name: /^Browser page for Alpha/ }).first().scrollIntoViewIfNeeded();
        await shot("Browser page for Alpha switched off");
        await capture.press("home");
        await openBrowser(capture);
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await asks("one more time?", /No page came/);
        await shot("with Browser page for Alpha off, nothing goes with the question");
      },
    },
    {
      id: "reading-more",
      title: "An excerpt that is empty (the phone's isolated reader is unavailable), secret, unread, refused, changed or left",
      stories: [
        'spec/app/browser/reading.md, "Story: Review an excerpt to ask about"',
        'spec/app/browser/reading.md, "Story: Hear the page read aloud"',
      ],
      phone: (world) => {
        world.browser.reviewQuestion = () => Promise.reject(Object.assign(new Error("Isolated page reading is unavailable. Update Android System WebView, then reload this page."), { code: "isolated-world-unavailable" }));
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        const review = page.getByRole("dialog", { name: "Ask about selected content" });
        const reads = (how: string) => onPhone((world, kind) => {
          world.browser.reviewQuestion = kind === "failed" ? () => Promise.reject(new Error("Reading cancelled or page unavailable"))
            : kind === "held" ? () => new Promise(() => undefined)
            : () => Promise.resolve({ text: "Keys are created inside it and never read out." });
          world.browser.reviewReading = () => Promise.reject(new Error("Reading cancelled or page unavailable"));
        }, how);
        await openBrowser(capture);
        await inMenu(page, "New tab");
        await tap(page, "Cancel editing");
        await inMenu(page, "Ask about page");
        await page.getByText("Load a public HTTPS page before asking about it.").waitFor();
        await shot("Ask on a tab with no page: load one first");
        await inMenu(page, "Read aloud");
        await page.waitForTimeout(1000);
        await shot("Read aloud on a tab with no page");
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await inMenu(page, "Ask about page");
        await review.waitFor({ timeout: 10_000 });
        await shot("a page the phone's isolated reader cannot read: an empty excerpt to paste into");
        await page.getByLabel("Content excerpt").fill("The password is hunter2 and the API key is sk-live-1234567890abcdef");
        await page.waitForTimeout(400);
        await shot("an excerpt with secrets: remove them first");
        await tap(page, "Add to chat");
        await page.waitForTimeout(800);
        await shot("Add to chat pressed on secrets: nothing is added");
        await page.getByLabel("Content excerpt").fill("Keys are created inside it.");
        await page.getByLabel("Question about content").fill("");
        await page.waitForTimeout(400);
        await shot("no question: it cannot be added");
        await capture.press("back");
        await page.waitForTimeout(500);
        await shot("Back closes the review and adds nothing");
        await reads("read");
        await inMenu(page, "Ask about page");
        await review.waitFor();
        await onPhone((world) => {
          const id = world.browser.shown?.id ?? [...world.browser.tabs.keys()].at(-1);
          if (id !== undefined) world.browser.navigateFromPage?.(id, "https://news.example/on-device-agents");
        });
        await review.waitFor({ state: "detached" });
        await page.waitForTimeout(600);
        await shot("the page went on under the review: the review ended");
        await inMenu(page, "Ask about page");
        await review.waitFor();
        await capture.press("home");
        await capture.open("Browser");
        await page.waitForTimeout(800);
        await shot("Browser left and back: the review ended");
        await reads("failed");
        await inMenu(page, "Ask about page");
        await page.waitForTimeout(1500);
        await shot("a reading that failed: what is seen over the page");
        await tap(page, "Menu");
        await page.waitForTimeout(500);
        await shot("the menu opened: the notice that the reading failed");
        await tap(page, "Read aloud");
        await page.waitForTimeout(1500);
        await shot("Read aloud that failed: what is seen over the page");
        await reads("held");
        await inMenu(page, "Ask about page");
        await page.waitForTimeout(600);
        await tap(page, "Menu");
        await page.waitForTimeout(400);
        await shot("the menu opened while a reading is under way: the reading ended");
        await capture.press("back");
        await reads("read");
        await inMenu(page, "New private tab");
        await page.getByLabel("Address", { exact: true }).fill("enclave.example/keys-in-hardware");
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await shown(page);
        await inMenu(page, "Ask about page");
        await review.waitFor();
        await shot("an excerpt of a private page, reviewed when I choose it");
        await tap(page, "Add to chat");
        await page.waitForTimeout(1500);
        await shot("its words in Ask Alpha's draft, not sent");
      },
    },
    {
      id: "frames",
      title: "In a web browser: a page in a frame, blocked, stopped, and opened elsewhere",
      device: "browser",
      stories: [
        'spec/app/browser/address.md, "Story: Watch a page load"',
        'spec/app/browser/share.md, "Story: Open the page in another browser"',
        'spec/app/browser/share.md, "Story: Share the page"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const frame = page.frameLocator("iframe[title=Website]").first();
        let free = () => {};
        const held = new Promise<void>((resolve) => { free = resolve; });
        await page.context().route(/^https:\/\/(news|other|slow)\.example\//, async (route) => {
          if (new URL(route.request().url()).hostname === "slow.example") await held;
          await route.fulfill({ contentType: "text/html", headers: { "access-control-allow-origin": "*" }, body: webPage });
        });
        await openBrowser(capture);
        await shot("Browser in a web browser: a new tab");
        await go(page, "news.example/agents");
        await frame.getByText("The case for on-device agents").waitFor();
        await page.waitForTimeout(800);
        await shot("a page shown in its frame, with no secure mark");
        await tap(page, "Menu");
        await page.waitForTimeout(400);
        await shot("the web browser's menu");
        await capturePress(page);
        await frame.getByRole("link", { name: "Another page" }).click();
        await page.getByText("Page blocked").waitFor();
        await shot("another load of the frame: the page is blocked");
        await inMenu(page, "Reload page");
        await frame.getByText("The case for on-device agents").waitFor();
        await page.waitForTimeout(800);
        await shot("the requested address reloaded");
        await inMenu(page, "Copy link");
        await told(page, "Link copied");
        await shot("the page's address copied");
        await go(page, "slow.example/page");
        await page.getByRole("progressbar", { name: "Loading website" }).waitFor();
        await shot("a frame loading");
        await tap(page, "Stop loading");
        await page.getByText("Stopped").first().waitFor();
        await shot("the frame stopped");
        free();
        await page.waitForTimeout(1000);
        await shot("its late answer is refused");
        await inMenu(page, "New private tab");
        await page.getByLabel("Address", { exact: true }).fill("other.example/page");
        await page.getByLabel("Address", { exact: true }).press("Enter");
        await page.waitForTimeout(2000);
        await shot("a private page in its frame");
        await page.getByRole("button", { name: /Open in browser/ }).filter({ visible: true }).first().click();
        await page.getByText("Open private page?").waitFor();
        await shot("a private page leaves only when I confirm");
        await onTop(page, "Cancel");
        await page.waitForTimeout(500);
        await shot("cancelled: nothing opened");
        await page.evaluate(() => { window.open = () => null; });
        await page.getByRole("button", { name: /Open in browser/ }).filter({ visible: true }).first().click();
        await onTop(page, "Open in browser");
        await told(page, "Could not open the browser. The page is still here.");
        await shot("no other browser opened: the page is still here");
      },
    },
    {
      id: "read-aloud-web",
      title: "In a web browser: an excerpt to hear, edit, paste or refuse",
      device: "browser",
      stories: ['spec/app/browser/reading.md, "Story: Hear the page read aloud"', 'spec/app/browser/reading.md, "Story: Review an excerpt to ask about"'],
      async run(capture) {
        const { page, shot } = capture;
        const aloud = page.getByRole("dialog", { name: "Read page excerpt" });
        let held: Promise<void> | undefined;
        await page.context().route(/^https:\/\/(news|empty|secret)\.example\//, async (route) => {
          const host = new URL(route.request().url()).hostname;
          if (route.request().resourceType() === "fetch") {
            await held;
            if (host === "empty.example") { await route.abort(); return; }
          }
          await route.fulfill({ contentType: "text/html", headers: { "access-control-allow-origin": "*" }, body: host === "secret.example" ? "<main><form><input type=password name=password></form>Sign in</main>" : webPage });
        });
        const at = async (address: string) => {
          await go(page, address);
          await page.waitForTimeout(2500);
        };
        await openBrowser(capture);
        await at("news.example/agents");
        let free = () => {};
        held = new Promise<void>((resolve) => { free = resolve; });
        await inMenu(page, "Read aloud");
        await aloud.waitFor();
        await shot("the excerpt being read from the page");
        free();
        held = undefined;
        await page.waitForTimeout(1500);
        await shot("the excerpt to hear, in its editor");
        await page.getByLabel("Excerpt to read").fill("An assistant that lives on your phone.");
        await page.waitForTimeout(400);
        await shot("the excerpt edited");
        await tap(page, "Read locally");
        await page.waitForTimeout(1200);
        await shot("Read locally with no local speech: why it was not spoken");
        await page.getByLabel("Excerpt to read").fill("My password is hunter2 and the API key is sk-live-1234567890abcdef");
        await tap(page, "Read locally");
        await page.waitForTimeout(800);
        await shot("an excerpt with secrets: blocked");
        await onTop(page, "Close");
        await page.waitForTimeout(500);
        await shot("closed: back on the page");
        await inMenu(page, "Read aloud");
        await aloud.waitFor();
        await page.waitForTimeout(1500);
        await page.getByLabel("Excerpt to read").fill("");
        await tap(page, "Read locally");
        await page.waitForTimeout(600);
        await shot("an empty excerpt is not read");
        await onTop(page, "Close");
        await at("secret.example/sign-in");
        await inMenu(page, "Read aloud");
        await aloud.waitFor();
        await page.waitForTimeout(1500);
        await shot("a page that may hold a password: blocked");
        await onTop(page, "Close");
        await at("empty.example/page");
        await inMenu(page, "Read aloud");
        await aloud.waitFor();
        await page.waitForTimeout(1500);
        await shot("a page that cannot be read: paste an excerpt");
        await onTop(page, "Close");
        await inMenu(page, "Ask about page");
        await page.getByRole("dialog", { name: "Ask about selected content" }).waitFor();
        await shot("Ask about a page that cannot be read: an empty excerpt");
      },
    },
    {
      id: "share-more",
      title: "Sharing a page that changed, a clipboard refused, and no other browser",
      stories: [
        'spec/app/browser/share.md, "Story: Share the page"',
        'spec/app/browser/share.md, "Story: Open the page in another browser"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await tap(page, "Menu");
        await page.waitForTimeout(400);
        await onPhone((world) => {
          document.addEventListener("click", () => {
            const id = [...world.browser.tabs.values()].find((tab) => tab.committed)?.id;
            if (id !== undefined) world.browser.navigateFromPage?.(id, "https://enclave.example/keys-in-hardware");
          }, { capture: true, once: true });
        });
        await tap(page, "Share");
        await page.waitForTimeout(1500);
        await shot("the page went on as Share was sent: its answer says nothing");
        await tap(page, "Menu");
        await page.waitForTimeout(400);
        await onPhone((world) => {
          document.addEventListener("mouseup", () => {
            const id = [...world.browser.tabs.values()].find((tab) => tab.committed)?.id;
            if (id !== undefined) world.browser.navigateFromPage?.(id, "https://news.example/on-device-agents");
          }, { capture: true, once: true });
        });
        await tap(page, "Share");
        const refused = page.getByText(/The page changed before sharing|Load a page before sharing/).first();
        await refused.waitFor({ timeout: 4000 }).catch(() => undefined);
        await shot("the page went on as I lifted my finger: the page now shown is the one shared");
        await capture.press("back");
        await tap(page, "Menu");
        await page.waitForTimeout(400);
        await holdLoads(capture);
        await onPhone((world) => {
          const id = [...world.browser.tabs.values()].find((tab) => tab.committed)?.id;
          if (id !== undefined) world.browser.navigateFromPage?.(id, "https://enclave.example/keys-in-hardware");
        });
        await page.waitForTimeout(800);
        await tap(page, "Share");
        await refused.waitFor({ timeout: 4000 }).catch(() => undefined);
        await shot("the page went on under the open menu: it is not shared");
        await release(capture);
        await onPhone((world) => { world.settings.refusesCopy = true; });
        await capture.press("back");
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await inMenu(page, "Copy link");
        await told(page, "Clipboard unavailable");
        await shot("the clipboard refused the link");
        await onPhone((world) => { world.settings.refusesCopy = false; });
        await inMenu(page, "Copy link");
        await told(page, "Link copied");
        await shot("copied the next time: the confirmed send, said once");
        await onPhone((world) => { world.browser.failing.set("down.example", "unreachable"); });
        await refuse(capture, "openFailedPage:none");
        await go(page, "down.example/today");
        await button(page, "Open in browser").waitFor();
        await tap(page, "Open in browser");
        await told(page, "No other browser on this phone can open this page.");
        await shot("there is no other browser on this phone");
        await onPhoneClear(capture);
        await refuse(capture, "share");
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await inMenu(page, "Share");
        await told(page, "Could not open the share sheet.");
        await shot("the share sheet could not open: the page is still here");
      },
    },
    {
      id: "desktop-site",
      title: "The desktop version of a site, and back to the mobile one",
      stories: ['spec/app/browser/address.md, "Story: Watch a page load"'],
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await tap(page, "Menu");
        await button(page, "Request desktop site").scrollIntoViewIfNeeded();
        await shot("the menu's last row offers the desktop site");
        await holdLoads(capture);
        await button(page, "Request desktop site").click();
        await page.getByRole("progressbar", { name: "Loading website" }).waitFor();
        await shot("the page loading again as its desktop version");
        await release(capture);
        await page.getByRole("progressbar", { name: "Loading website" }).waitFor({ state: "detached" });
        await page.waitForTimeout(500);
        await shot("the page shown again");
        await tap(page, "Menu");
        await button(page, "Request mobile site").scrollIntoViewIfNeeded();
        await shot("the menu's last row now offers the mobile site");
      },
    },
    {
      id: "session-reading",
      title: "The saved session still being read",
      stories: ['spec/app/browser/index.md, "Story: Open, pick and close tabs"'],
      phone: () => {
        const page = globalThis as unknown as { Capacitor: object; captureResume?: () => void };
        type Native = (plugin: string, method: string, options: unknown) => Promise<unknown>;
        let native: Native | undefined;
        const waiting = new Promise<void>((resolve) => { page.captureResume = resolve; });
        Object.defineProperty(page.Capacitor, "nativePromise", {
          configurable: true,
          get: () => native && (async (plugin: string, method: string, options: unknown) => {
            if (plugin === "AlphaBrowser" && method === "browsingState") await waiting;
            return native?.(plugin, method, options);
          }),
          set: (given: Native) => { native = given; },
        });
      },
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await shot("Browser while the saved session is read");
        await tap(page, /^Tabs\b/);
        await shot("the switcher while it is read: no new tab, no private tab");
        await tap(page, /^Close /);
        await page.waitForTimeout(800);
        await shot("Close pressed while it is read: nothing closes, though the cross is drawn");
        await capture.press("back");
        await tap(page, "Menu");
        await page.waitForTimeout(400);
        await shot("the menu while it is read: no new tab, no private tab");
        await capture.press("back");
        await resume(capture);
        await page.waitForTimeout(800);
        await tap(page, /^Tabs\b/);
        await shot("the session read: a new tab and a private tab are offered");
      },
    },
    {
      id: "restart-full",
      title: "Opened again after a failed read, with too many tabs open for the saved ones",
      stories: ['spec/app/browser/index.md, "Story: Keep my tabs through a restart"'],
      phone: keptSession,
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await newTab(page);
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await page.waitForTimeout(1500);
        await flag(page, "capture-unread", true);
        await restarted(page);
        for (let open = 1; open < 7; open += 1) await newTab(page);
        await tap(page, /^Tabs\b/);
        await shot("a launch that could not read the saved session: seven tabs opened since");
        await tap(page, "Back to page");
        await refuse(capture);
        await capture.press("home");
        await capture.open("Browser");
        await page.waitForTimeout(2000);
        await tap(page, /^Tabs\b/);
        await shot("opened again: the two saved tabs do not fit, and none joins");
      },
    },
    {
      id: "restart-web",
      title: "In a web browser: the saved tabs back after a reload",
      device: "browser",
      stories: ['spec/app/browser/index.md, "Story: Keep my tabs through a restart"'],
      async run(capture) {
        const { page, shot } = capture;
        const frame = page.frameLocator("iframe[title=Website]").first();
        await page.context().route(/^https:\/\/(news|other)\.example\//, (route) => route.fulfill({ contentType: "text/html", headers: { "access-control-allow-origin": "*" }, body: webPage }));
        await openBrowser(capture);
        await go(page, "news.example/agents");
        await frame.getByText("The case for on-device agents").waitFor();
        await newTab(page);
        await go(page, "other.example/page");
        await page.waitForTimeout(2500);
        await tap(page, /^Tabs\b/);
        await shot("before the reload: two pages in two tabs");
        await page.reload();
        if (!(await button(page, /^Edit address|^Search or type address/).isVisible())) {
          await page.waitForTimeout(3000);
          if (!(await button(page, /^Edit address|^Search or type address/).isVisible())) await capture.open("Browser");
        }
        await button(page, /^Edit address|^Search or type address/).waitFor({ timeout: 60_000 });
        await page.waitForTimeout(1500);
        await shot("after the reload: Browser again");
        await tap(page, /^Tabs\b/);
        await shot("the saved tabs are back");
      },
    },
    {
      id: "save-retried",
      title: "A failed save of the session, tried again and landed",
      stories: ['spec/app/browser/index.md, "Story: Save the session"'],
      phone: keptSession,
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await page.waitForTimeout(1500);
        await flag(page, "capture-unsaved", true);
        await newTab(page);
        await go(page, "enclave.example/keys-in-hardware");
        await shown(page);
        await page.waitForTimeout(3000);
        await shot("a page whose session the phone could not save yet");
        await flag(page, "capture-unsaved", false);
        await page.waitForFunction(() => sessionStorage.getItem("capture-session")?.includes("keys-in-hardware\",") === true, undefined, { timeout: 70_000 });
        await page.waitForTimeout(800);
        await shot("the save tried again by itself and landed: nothing is said");
        await restarted(page);
        await tap(page, /^Tabs\b/);
        await shot("after a restart: the tab whose save was tried again is back");
      },
    },
    {
      id: "agent-spoken",
      title: "A page my whole spoken message asked for opens at once while Talk is on",
      stories: ['spec/app/browser/index.md, "Story: Let the agent open a page"'],
      world(world) {
        world.telephony.textReview = textReview(world.notes.owner, "spoken-page", { type: "browser_navigate", url: "https://enclave.example/keys-in-hardware" });
      },
      async run(capture) {
        const { page, shot, world, onPhone } = capture;
        const talking = async () => {
          await control(page, "Talk").click();
          await control(page, "Stop voice conversation").waitFor();
          await page.waitForTimeout(1500);
        };
        await talking();
        await onPhone((phone) => {
          const voice = phone.voice as unknown as { activeMicSession?: string; emitCloud?: (event: unknown) => void };
          voice.emitCloud?.({ type: "error", code: "forbidden", sessionId: voice.activeMicSession });
        });
        await page.waitForTimeout(2000);
        await control(page, "Stop voice conversation").click();
        await control(page, "Talk").waitFor();
        await page.waitForTimeout(800);
        await control(page, "Minimize chat").click();
        await page.waitForTimeout(1500);
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await talking();
        await shot("Talk over Browser, listening");
        const review = world.telephony.textReview;
        if (review === undefined) throw new Error("no page to open");
        world.ask.nextReplyChunks = ["Opening enclave.example."];
        world.ask.nextActions = (_metadata, capabilities) => askedPage(review, `m${String(world.ask.said.length)}u`, capabilities);
        await onPhone((phone, words) => {
          const voice = phone.voice as unknown as { activeMicSession?: string; emitLocal?: (event: string, data: unknown) => void };
          voice.emitLocal?.("liveCaptureTranscript", { captureId: voice.activeMicSession, final: { turnId: "turn-page", text: words, mode: "device" } });
        }, "Open enclave.example/keys-in-hardware");
        await page.getByText("enclave.example").first().waitFor({ timeout: 30_000 });
        await shown(page);
        await page.waitForTimeout(1500);
        await shot("the page my whole spoken message asked for, opened at once with Talk still on");
      },
    },
    {
      id: "agent-card-kept",
      title: "The agent's page on its card while I leave Browser, and through a restart",
      stories: ['spec/app/browser/index.md, "Story: Let the agent open a page"'],
      phone: keptSession,
      world(world) {
        world.ask.nextReplyChunks = ["It's on your screen to open."];
        world.ask.nextActions = (metadata) => [{
          action: "BROWSER_OPEN",
          data: { actionName: "BROWSER_OPEN", mode: "open", operation: { type: "browser_navigate", url: "https://enclave.example/keys-in-hardware" }, clientId: String((metadata as { viewClientId?: unknown }).viewClientId), atOnce: false },
        }];
      },
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await page.waitForTimeout(1500);
        await tap(page, "Open conversation");
        await page.getByLabel("Message Alpha").fill("show me the article about keys in the chip");
        await tap(page, "Send");
        await button(page, "Open").waitFor();
        await page.waitForTimeout(1000);
        await capture.press("home");
        await page.waitForTimeout(1200);
        await shot("Browser left with the agent's page waiting on its card: what Home shows");
        if (await button(page, "Minimize chat").isVisible()) await tap(page, "Minimize chat");
        await capture.open("Browser");
        await page.waitForTimeout(1500);
        await shot("Browser opened again: the card still waits");
        await restarted(page);
        await shown(page);
        await shot("after a restart: the card is gone, and nothing opened");
      },
    },
    {
      id: "library-read",
      title: "The library being read, and a bookmark opened from it",
      stories: ['spec/app/browser/library.md, "Story: Keep bookmarks"'],
      async run(capture) {
        const { page, shot } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await stall(capture, "bookmarks");
        await library(page, "Bookmarks");
        await page.waitForTimeout(600);
        await shot("the library being read: the spinner in place of the list");
        await resume(capture);
        await page.getByText("Keys in the chip").first().waitFor();
        await shot("the bookmarks read");
        await page.getByRole("button", { name: /^Keys in the chip/ }).first().click();
        await shown(page);
        await page.waitForTimeout(800);
        await shot("the bookmark opened from the list: its page shown");
      },
    },
    {
      id: "share-changed",
      title: "The page goes on by itself as Share closes the menu",
      stories: ['spec/app/browser/share.md, "Story: Share the page"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await tap(page, "Menu");
        await page.waitForTimeout(600);
        await onPhone((world) => {
          const native = globalThis as unknown as Boundary;
          const { nativePromise } = native.Capacitor;
          let moved = false;
          native.Capacitor.nativePromise = (plugin, method, options) => {
            const id = (options as { id?: string | null } | undefined)?.id;
            if (plugin === "AlphaBrowser" && method === "present" && typeof id === "string" && !moved) {
              moved = true;
              world.browser.navigateFromPage?.(id, "https://enclave.example/keys-in-hardware");
            }
            return nativePromise(plugin, method, options);
          };
        });
        await tap(page, "Share");
        await page.getByText(/The page changed before sharing/).first().waitFor({ timeout: 6000 }).catch(() => undefined);
        await shot("the page went on by itself as the menu closed for Share: what is said");
      },
    },
    {
      id: "share-email-lost",
      title: "An email that could not start: Inbox is reading its accounts again as Email is chosen",
      stories: ['spec/app/browser/share.md, "Story: Share the page"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const seen = (visible: boolean) => page.evaluate((now) => {
          Object.defineProperty(document, "visibilityState", { configurable: true, get: () => (now ? "visible" : "hidden") });
          Object.defineProperty(document, "hidden", { configurable: true, get: () => !now });
          document.dispatchEvent(new Event("visibilitychange"));
        }, visible);
        await capture.open("Inbox");
        await page.waitForTimeout(3000);
        await capture.press("home");
        await openBrowser(capture);
        await go(page, "news.example/on-device-agents");
        await shown(page);
        await tap(page, "Menu");
        await button(page, "Email this page").waitFor();
        await button(page, "Email this page").scrollIntoViewIfNeeded();
        world.inbox.stalled = true;
        await seen(false);
        await page.waitForTimeout(400);
        await seen(true);
        await page.waitForTimeout(2500);
        await shot("back in Alpha with the menu open: Email is still offered while Inbox reads its accounts again");
        if (await button(page, "Email this page").isVisible()) await tap(page, "Email this page");
        await page.getByText("Could not start an email with this link.").first().waitFor({ timeout: 4000 }).catch(() => undefined);
        await shot("Email chosen: what is said");
      },
    },
  ],
};

/** A page of the web as a site serves it: a title, some words and a link that loads another page in its place. */
const webPage = "<!doctype html><meta name=viewport content='width=device-width'><body style='margin:0;font:17px/1.6 Georgia,serif;padding:24px'><main><h1 style='font-weight:400'>The case for on-device agents</h1><p>An assistant that lives on your phone sees everything you do. The question is who else gets to see it.</p><p>Keeping the model and its memory on the device changes the answer.</p><p><a href='/another'>Another page</a></p></main></body>";

/** A press on Escape, which closes the menu in a web browser as Back does on the phone. */
const capturePress = (page: Page) => page.keyboard.press("Escape");

/** Another question sent while the agent's page waits on its card. */
async function asksPast({ page, world }: Capture) {
  world.ask.nextReplyChunks = ["It's four o'clock."];
  if (await button(page, "Open conversation").isVisible()) await tap(page, "Open conversation");
  await page.getByLabel("Message Alpha").fill("what time is it?").catch(() => undefined);
  if (await button(page, "Send").isVisible()) await tap(page, "Send");
  await page.waitForTimeout(3000);
}

async function onPhoneClear({ onPhone }: Capture) {
  await onPhone((world) => { world.browser.failing.clear(); });
}
