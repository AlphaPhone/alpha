// spec/app/browser/index.md, "Story: Open, pick and close tabs"; spec/app/browser/address.md, "Story: Watch a page load"
import type { BrowserBookmarkList, BrowserPageGuard, BrowserSavedState, BrowserTabHostPlugin, BrowserTabNotice, BrowserTabState } from "@elizaos/os-bridges";
import { type Faked, plugin, rejection } from "./phone.ts";

interface TabEvents {
  stateChanged: BrowserTabState;
  tabOpened: { session: string; id: string; opener?: string; private?: boolean };
  tabClosed: { session: string; id: string };
  findResult: { session: string; id: string; navigation?: string; ticket?: number; cleared?: boolean; index?: number; count?: number; done?: boolean };
  showDownloads: { session: string };
  openWebLink: { url: string };
  readingOverlay: Record<string, unknown>;
  notice: BrowserTabNotice;
}

/** One native tab of the fake tab host: its web view's history and what it shows. */
interface Held {
  readonly id: string;
  readonly private: boolean;
  readonly history: string[];
  at: number;
  sequence: number;
  navigation: number;
  loading: boolean;
  committed: boolean;
  /** The host's failure sentence for the load, or empty. */
  error: string;
  /** The HTTPS address another browser may reach, set only for a normal tab's https page the network failed. */
  elsewhere: string;
  /** The matches of what is being found, and the one stood on. */
  matches: number;
  match: number;
  findTicket: number | undefined;
  findNavigation: string | undefined;
  /** Whether the tab currently requests the desktop site. */
  desktop: boolean;
}

/** What the fake phone's tab host keeps, as `AlphaBrowserPlugin` keeps it: its saved session, bookmarks and the tabs it holds. */
export interface BrowserScene {
  saved: BrowserSavedState;
  holdRestore?: Promise<unknown>;
  holdPresentation?: (id: string | null) => Promise<void> | undefined;
  beforeSave?: (saved: BrowserSavedState) => Promise<void>;
  reviewQuestion?: (page: BrowserPageGuard) => Promise<{ text: string }>;
  reviewReading?: BrowserTabHostPlugin["reviewReading"];
  /** What the host answers of the page in front for one chat turn, in place of the page's own words. */
  pageContext?: (page: BrowserPageGuard) => Promise<Record<string, unknown>>;
  pages?: ReadonlyMap<string, { readonly title: string; readonly markup: string }>;
  /** The address a page's own search field opens for the words, or none where the page at `url` has no search field; every page has one where this is not set. */
  siteSearch?: (url: string, query: string) => string | undefined;
  readingAvailable: boolean;
  pageTitle?: (url: string) => string | undefined;
  bookmarks: { url: string; title?: string }[];
  readonly tabs: Map<string, Held>;
  /** The tab drawn and where, as `present` last placed it. */
  shown: { id: string; x: number; y: number; width: number; height: number } | undefined;
  /** Where `present` last drew the shown page: above Alpha's WebView, or below it, where Alpha draws its controls over the page. */
  layer: "above-host" | "below-host";
  /** Alpha's places over the shown page, as `present` last left them to Alpha. */
  hostRects: readonly { x: number; y: number; width: number; height: number; cornerRadius: number }[];
  /** Every call the page made, by method. */
  readonly calls: string[];
  readonly shared: BrowserPageGuard[];
  readonly handedOff: (BrowserPageGuard & { readonly privateConfirmed?: boolean })[];
  showInFiles: (() => void) | undefined;
  openWebLink?: (url: string) => void;
  emitReadingOverlay?: (event: Record<string, unknown>) => void;
  /** The host telling the owner `message` about its first tab, in this launch's session or the one named. */
  emitNotice?: (message: string, from?: string) => void;
  respondReading?: (options: { readonly session: string; readonly requestId: string; readonly approved: boolean }) => Promise<void>;
  navigateFromPage?: (id: string, url: string) => void;
  /** A page of tab `opener` opening `url` in a new tab `id`, as a link with a target does. */
  openFromPage?: (opener: string, id: string, url: string) => void;
  /** The page of tab `id` closing its own tab. */
  closeFromPage?: (id: string) => void;
  /** The committed page of tab `id` replacing its own address, as a single-page site does. */
  readdressFromPage?: (id: string, url: string) => void;
  /** A load commits only once this settles: while it waits, the page is loading. */
  hold?: Promise<unknown>;
  holdBookmarks?: Promise<unknown>;
  /** Methods the tab host rejects outright. */
  refusing?: string[];
  /** Hosts whose pages fail: `unreachable` as the network fails, `insecure` as a site with no HTTPS connection. */
  readonly failing: Map<string, "unreachable" | "insecure">;
  /** The addresses `openFailedPage` opened in another browser. */
  readonly elsewhere: string[];
  /** When true, `find`/`findNext` hold back their automatic `findResult` reply so tests can emit custom replies. */
  holdFindReply?: boolean;
  findStepSupport?: boolean;
  holdFindStepPaint?: Promise<void>;
  rejectFindStepWithMatchingResult?: boolean;
  emitFindResult?: (event: TabEvents["findResult"]) => void;
}

/** Fixture photographs, served beside the fakes. */
const enclaveImage = new URL("./img/enclave.webp", import.meta.url).href;
const newsImage = new URL("./img/news.webp", import.meta.url).href;
const nopaImage = new URL("./img/nopa.webp", import.meta.url).href;

const news = "https://news.example/on-device-agents";
const enclave = "https://enclave.example/keys-in-hardware";
const book = "https://tables.example/nopa";

/** Reference fixture pages: what a site there draws, by its address. */
const sites: Record<string, { title: string; snip: string; draw: () => string }> = {
  [news]: { title: "The case for on-device agents", snip: "An assistant that lives on your phone sees everything you do. The question is who else gets to see it.", draw: () => article(newsImage, "The case for on-device agents", "news.example · 6 min", [
    "An assistant that lives on your phone sees everything you do. The question is who else gets to see it. Keeping the model and its memory on the device changes the answer.",
    "When the agent runs next to your data, it can act without sending your inbox or calendar anywhere. It also stays useful with no signal.",
    `${link(enclave, "Hardware-held keys")} make the agent accountable to one person: its owner. Every action it takes can be signed and checked later.`,
    "The interface should get quieter, not louder. Fewer screens, one conversation, and the right card at the right moment.",
    `Try it: ask an agent to ${link(book, "book dinner at Nopa")} and watch it stop before it pays.`,
  ]) },
  [enclave]: { title: "Keys in the chip", snip: "A secure enclave is a small, sealed part of the processor. Keys are created inside it and never read out.", draw: () => article(enclaveImage, "Keys that never leave the chip", "enclave.example · 4 min", [
    "A secure enclave is a small, sealed part of the processor. Keys are created inside it and can be used there, but never read out.",
    "When an agent signs an action with one of those keys, anyone can check that it came from your device, and only your device.",
    "That makes the phone the root of trust, not a server you have to believe.",
    `More on why this matters: ${link(news, "the case for on-device agents")}.`,
  ]) },
  [book]: { title: "Nopa · Book a table", snip: "Californian, wood-fired. 560 Divisadero St. Tables tonight from 6:00.", draw: () => booking() },
};

const style = (rules: Record<string, string>) => Object.entries(rules).map(([name, value]) => `${name}:${value}`).join(";");
const paragraph = style({ "font-size": "16px", "line-height": "1.6", margin: "16px 0 0" });
const escapeHtml = (value: string) => value.replace(/[&<>"']/g, (ch) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", "\"": "&quot;", "'": "&#39;" }[ch] ?? ch));

function link(href: string, words: string): string {
  return `<a href="${href}" style="${style({ color: "var(--primary)", "text-decoration": "underline", "text-underline-offset": "3px" })}">${words}</a>`;
}

function article(image: string, title: string, byline: string, paragraphs: string[]): string {
  return `<div style="${style({ height: "210px", background: `url(${image}) center / cover no-repeat` })}"></div>
<div style="${style({ padding: "24px 24px 140px" })}">
<h2 style="${style({ margin: "0", "font-family": "var(--font-display)", "font-size": "36px", "line-height": "1.05", "font-weight": "300", "letter-spacing": "-.01em" })}">${title}</h2>
<div style="${style({ color: "var(--muted-foreground)", "margin-top": "12px", "font-size": "13px" })}">${byline}</div>
${paragraphs.map((text, at) => `<p style="${paragraph}${at === 0 ? ";margin-top:22px" : ""}">${text}</p>`).join("\n")}
</div>`;
}

/** A 24-unit stroke icon for fixture pages. */
const icon = (size: number, paths: string) => `<svg viewBox="0 0 24 24" aria-hidden="true" style="${style({ width: `${size}px`, height: `${size}px`, fill: "none", stroke: "currentColor", "stroke-width": "2", "stroke-linecap": "round", "stroke-linejoin": "round", "flex-shrink": "0" })}">${paths}</svg>`;

function booking(): string {
  const chip = (words: string, on = false) => `<button style="${style({ flex: "1", height: "46px", "border-radius": "23px", "font-size": "14.5px", "font-weight": "600", border: "0", background: on ? "var(--primary)" : "var(--secondary)", color: on ? "var(--primary-foreground)" : "var(--foreground)" })}">${words}</button>`;
  const time = (words: string) => `<button aria-label="${words} PM" style="${style({ height: "44px", "border-radius": "22px", "font-size": "14.5px", "font-weight": "600", border: "0", background: "var(--secondary)", color: "var(--foreground)" })}">${words}</button>`;
  const field = (words: string, top: string) => `<input placeholder="${words}" aria-label="${words}" style="${style({ display: "block", width: "100%", "box-sizing": "border-box", height: "50px", "margin-top": top, "border-radius": "16px", border: "0", background: "var(--secondary)", color: "var(--foreground)", padding: "0 16px", "font-size": "16px" })}">`;
  const step = (label: string, paths: string) => `<button aria-label="${label}" style="${style({ width: "44px", height: "44px", display: "flex", "align-items": "center", "justify-content": "center", border: "0", background: "transparent", color: "var(--foreground)" })}">${icon(18, paths)}</button>`;
  return `<div style="${style({ position: "relative", height: "128px", background: `url(${nopaImage}) center / cover no-repeat`, overflow: "hidden" })}">
<div style="${style({ position: "absolute", inset: "0", background: "linear-gradient(to top, rgba(0,0,0,.45), transparent 60%)" })}"></div>
<div style="${style({ position: "absolute", right: "30px", bottom: "22px", "font-family": "var(--font-display)", "font-size": "34px", color: "#fff" })}">nopa</div></div>
<div style="${style({ padding: "18px 22px 140px" })}">
<h2 style="${style({ margin: "0", "font-family": "var(--font-display)", "font-size": "34px", "line-height": "1.05", "font-weight": "300" })}">Nopa</h2>
<div style="${style({ color: "var(--muted-foreground)", "margin-top": "6px", "font-size": "13.5px" })}">Californian · 560 Divisadero St</div>
<div style="${style({ display: "flex", "align-items": "center", "margin-top": "18px" })}"><span style="${style({ "flex-grow": "1", "font-size": "16px", "font-weight": "600" })}">Guests</span>
<div style="${style({ display: "flex", "align-items": "center", gap: "4px", "border-radius": "24px", background: "var(--secondary)", padding: "2px" })}">${step("Fewer guests", `<path d="M5 12h14"/>`)}<span style="${style({ "min-width": "22px", "text-align": "center", "font-size": "17px", "font-weight": "700" })}">2</span>${step("More guests", `<path d="M5 12h14"/><path d="M12 5v14"/>`)}</div></div>
<div style="${style({ display: "flex", gap: "8px", "margin-top": "12px" })}">${chip("Tonight", true)}${chip("Tomorrow")}${chip("Fri")}</div>
<div style="${style({ display: "grid", "grid-template-columns": "repeat(3, minmax(0, 1fr))", gap: "8px", "margin-top": "10px" })}">${["6:00", "6:30", "7:00", "7:30", "8:00", "8:30"].map(time).join("")}</div>
${field("Name", "14px")}${field("Phone", "8px")}
<button disabled aria-label="Book table" style="${style({ width: "100%", height: "52px", "margin-top": "14px", "border-radius": "26px", "font-size": "16px", "font-weight": "600", border: "0", background: "var(--accent)", color: "var(--muted-foreground)" })}">Book table</button>
</div>`;
}

function searched(query: string): string {
  const rows = Object.entries(sites).map(([href, site]) => {
    const url = new URL(href);
    return `<a href="${href}" style="${style({ display: "block", padding: "16px 4px", "border-bottom": "1px solid var(--border)", color: "inherit", "text-decoration": "none" })}">
<div style="${style({ "font-size": "12.5px", color: "var(--muted-foreground)" })}">${url.host}${url.pathname}</div>
<div style="${style({ "font-size": "18px", "font-weight": "600", color: "var(--primary)", "margin-top": "4px" })}">${site.title}</div>
<div style="${style({ "font-size": "14px", color: "var(--muted-foreground)", "line-height": "1.45", "margin-top": "4px" })}">${site.snip}</div></a>`;
  });
  return `<div style="${style({ padding: "10px 20px 140px" })}"><div style="${style({ "font-family": "var(--font-display)", "font-size": "30px", "line-height": "1.15", padding: "0 4px 8px" })}">${escapeHtml(query)}</div>${rows.join("")}</div>`;
}

function generic(url: URL): string {
  const name = (url.hostname.split(".")[0] ?? "").replace(/-/g, " ");
  const named = name.charAt(0).toUpperCase() + name.slice(1);
  const host = escapeHtml(url.host);
  const words = url.searchParams.get("q") ?? url.searchParams.get("search");
  const results = words === null ? "" : `<p style="${style({ "margin-top": "16px", "font-size": "16px" })}">Search results for “${escapeHtml(words)}” on ${escapeHtml(named)}</p>`;
  const links = [["about", "About"], ["hours", "Hours & location"], ["contact", "Contact"]].map(([path, label]) => `<a href="https://${host}/${path}" aria-label="${label}" style="${style({ display: "flex", "align-items": "center", gap: "12px", "min-height": "56px", "border-bottom": "1px solid var(--border)", "text-decoration": "none" })}"><span style="${style({ "flex-grow": "1", "font-size": "16px", "font-weight": "600", color: "var(--primary)" })}">${label}</span><span style="${style({ display: "flex", color: "var(--muted-foreground)" })}">${icon(16, `<path d="m9 18 6-6-6-6"/>`)}</span></a>`);
  return `<div style="${style({ position: "relative", height: "170px", background: "var(--secondary)", overflow: "hidden" })}"><div style="${style({ position: "absolute", left: "24px", bottom: "-40px", width: "150px", height: "150px", "border-radius": "75px", background: "var(--accent)" })}"></div><div style="${style({ position: "absolute", right: "28px", top: "34px", "font-family": "var(--font-display)", "font-size": "76px", "line-height": "1", color: "var(--muted-foreground)" })}">${escapeHtml(named.charAt(0))}</div></div>
<div style="${style({ padding: "22px 24px 140px" })}"><h2 style="${style({ margin: "0", "font-family": "var(--font-display)", "font-size": "34px", "line-height": "1.05", "font-weight": "300" })}">${escapeHtml(named)}</h2>
<div style="${style({ color: "var(--muted-foreground)", "margin-top": "8px", "font-size": "13px" })}">${host}</div>${results}
<div style="${style({ "margin-top": "20px", "border-top": "1px solid var(--border)" })}">${links.join("")}</div></div>`;
}

/** What a page is called, as its document's title says. */
function titleOf(href: string): string {
  const url = URL.parse(href);
  if (url === null) return href;
  if (url.hostname === "www.google.com") return `${url.searchParams.get("q") ?? ""} - Google Search`;
  return sites[href]?.title ?? url.hostname;
}

/** What a page says, without its markup. */
const textOf = (html: string) => html.replace(/<[^>]*>/g, " ");

function drawn(href: string): string {
  const url = URL.parse(href);
  if (url === null) return "";
  if (url.hostname === "www.google.com") return searched(url.searchParams.get("q") ?? "");
  return sites[href]?.draw() ?? generic(url);
}

export function browserScene(): BrowserScene {
  return {
    saved: { history: [news, enclave, book], tabs: [{ id: "tab1", url: news, title: sites[news]?.title ?? "" }, { id: "tab2", url: enclave, title: sites[enclave]?.title ?? "" }], cur: "tab1" },
    bookmarks: [{ url: enclave, title: sites[enclave]?.title ?? "" }],
    tabs: new Map(),
    readingAvailable: true,
    shown: undefined,
    layer: "above-host",
    hostRects: [],
    calls: [],
    failing: new Map(),
    elsewhere: [],
    shared: [],
    handedOff: [],
    showInFiles: undefined,
  };
}

const surface = "data-fake-browser-page";

/** `AlphaBrowserPlugin.fail`'s reason for each failure, and the sentence `AlphaBrowserCopy.pageError` draws in the tab's frame for it. */
const failures = {
  insecure: { reason: "This site has no secure (HTTPS) connection.", drawn: "This site has no secure (HTTPS) connection, so it can’t be opened." },
  unreachable: { reason: "Page could not load. Check the address and connection, then reload.", drawn: "The page didn’t load. Check the address and connection, then reload." },
};
/** The reason a page stopped before it committed, which `AlphaBrowserCopy.pageError` draws as it is. */
const stopped = "Loading stopped. Reload from the menu to try again.";
/** `AlphaBrowserCopy.OPEN_ELSEWHERE`, the failed page's own native button. */
const openElsewhere = "Open in another browser";
const failureDrawn = (reason: string) => Object.values(failures).find((one) => one.reason === reason)?.drawn ?? (reason === stopped ? stopped : "The page didn’t load. Reload to try again.");

/** `AlphaBrowserCopy.LOADING`, what the tab's frame reads until its page commits. */
const loadingDrawn = "Loading page…";

/** The tab's frame as `AlphaBrowserPlugin.showStatus` draws it: the sentence, and a failure's own button where another browser may reach the page. The button is Android's, so the page's accessibility tree holds no part of it. */
function statusView(tab: Held): HTMLElement {
  const view = document.createElement("div");
  view.setAttribute("style", style({ "box-sizing": "border-box", height: "100%", padding: "9px", background: "#fafafa", color: "#222", font: "14px sans-serif" }));
  view.append(Object.assign(document.createElement("div"), { textContent: tab.error === "" ? loadingDrawn : failureDrawn(tab.error) }));
  if (tab.elsewhere !== "") {
    const button = document.createElement("div");
    button.textContent = openElsewhere;
    button.setAttribute("aria-hidden", "true");
    button.setAttribute("style", style({ display: "inline-flex", "align-items": "center", "box-sizing": "border-box", "min-height": "36px", margin: "6px 4px", padding: "0 8px", "border-radius": "2px", background: "#d6d7d7", color: "#000" }));
    view.append(button);
  }
  return view;
}

/**
 * `AlphaBrowserPlugin.java`, the `AlphaBrowser` tab host: native tabs in one session, each a web view that loads,
 * commits and moves through its history, emitting `stateChanged` as it goes. `present` draws the shown tab's page
 * over the place the Browser marks, as Android lays the web view there; here it draws the fixture reference pages.
 */
export function alphaBrowser(world: BrowserScene): Faked {
  return plugin<Omit<BrowserTabHostPlugin, "stepFind"> & {
    openFailedPage(options: BrowserPageGuard): Promise<void>;
    pageContext(options: BrowserPageGuard): Promise<Record<string, unknown>>;
    searchSite(options: BrowserPageGuard & { readonly query: string }): Promise<{ readonly submitted: boolean; readonly ready: boolean }>;
    setDesktopSite(options: { readonly session: string; readonly id: string; readonly enabled: boolean }): Promise<BrowserTabState>;
    respondReading(options: { readonly session: string; readonly requestId: string; readonly approved: boolean }): Promise<void>;
  }, TabEvents>((emit, onUnplug) => {
    let session = "";
    let active = true;
    const markupOf = (url: string) => world.pages?.get(url)?.markup ?? drawn(url);
    const documentTitle = (url: string) => world.pages?.get(url)?.title ?? titleOf(url);
    world.openWebLink = (url) => emit("openWebLink", { url });
    world.emitFindResult = (event) => emit("findResult", event);
    world.emitReadingOverlay = (event) => emit("readingOverlay", { session, ...event });
    world.emitNotice = (message, from = session) => emit("notice", { session: from, id: [...world.tabs.keys()][0] ?? "", message });
    const stateOf = (tab: Held): BrowserTabState => {
      const url = tab.history[tab.at];
      return {
        session, id: tab.id, sequence: tab.sequence, navigation: String(tab.navigation),
        ...(url === undefined ? {} : { url, title: world.pageTitle?.(url) ?? documentTitle(url) }),
        loading: tab.loading, committed: tab.committed, progress: tab.loading ? 30 : 100,
        canBack: tab.at > 0, canForward: tab.at < tab.history.length - 1, private: tab.private, error: tab.error,
        ...(tab.elsewhere === "" ? {} : { elsewhereUrl: tab.elsewhere }),
      };
    };
    const found = (tab: Held, paint = Promise.resolve()) => {
      if (world.holdFindReply) return;
      const navigation = tab.findNavigation ?? String(tab.navigation);
      const ticket = tab.findTicket;
      const index = tab.match;
      const count = tab.matches;
      void paint.then(() => {
        if (!active) return;
        emit("findResult", { session, id: tab.id, navigation, ...(ticket === undefined ? {} : { ticket }), index, count, done: true });
      });
    };
    const nextMatch = (tab: Held, forward: boolean) => ((tab.match - 1 + (forward ? 1 : -1) + tab.matches) % tab.matches) + 1;
    const moveMatch = (tab: Held, forward: boolean, paint?: Promise<void>) => {
      if (tab.matches > 0) tab.match = nextMatch(tab, forward);
      found(tab, paint);
    };
    const told = (tab: Held) => {
      if (!active) return;
      tab.sequence += 1;
      emit("stateChanged", stateOf(tab));
    };
    const draw = () => {
      if (typeof document === "undefined") return;
      document.querySelector(`[${surface}]`)?.remove();
      if (!active) return;
      const shown = world.shown;
      const tab = shown === undefined ? undefined : world.tabs.get(shown.id);
      const url = tab?.history[tab.at];
      if (shown === undefined || tab === undefined || url === undefined) return;
      const page = document.createElement("div");
      page.setAttribute(surface, tab.id);
      page.setAttribute("data-screen-withheld", "");
      const holes = world.layer === "below-host" ? world.hostRects.map((one) => `M${one.x - shown.x} ${one.y - shown.y}h${one.width}v${one.height}h${-one.width}Z`) : [];
      page.setAttribute("style", style({ position: "fixed", left: `${shown.x}px`, top: `${shown.y}px`, width: `${shown.width}px`, height: `${shown.height}px`, "overflow-y": "auto", "z-index": "1", background: "var(--background)", color: "var(--foreground)", "font-family": "var(--font-sans)", "line-height": "normal",
        ...(holes.length === 0 ? {} : { "clip-path": `path(evenodd, '${[`M0 0H${shown.width}V${shown.height}H0Z`, ...holes].join(" ")}')` }) }));
      if (tab.committed) page.innerHTML = markupOf(url);
      else page.append(statusView(tab));
      page.addEventListener("click", (event) => {
        const anchor = (event.target as Element | null)?.closest("a");
        if (anchor === null || anchor === undefined) return;
        event.preventDefault();
        go(tab, anchor.href);
      });
      document.body.append(page);
    };
    onUnplug?.(() => {
      active = false;
      world.shown = undefined;
      delete world.openWebLink;
      world.showInFiles = undefined;
      delete world.emitFindResult;
      if (typeof document !== "undefined") document.querySelector(`[${surface}]`)?.remove();
    });
    const refuses = (method: string) => world.refusing?.includes(method) === true;
    const commit = (tab: Held, navigation: number) => void (world.hold ?? Promise.resolve()).then(() => {
      if (!active || tab.navigation !== navigation || !tab.loading || !world.tabs.has(tab.id)) return;
      const url = tab.history[tab.at] ?? "";
      tab.loading = false;
      const failing = world.failing.get(URL.parse(url)?.host ?? "");
      if (failing !== undefined) {
        tab.error = failures[failing].reason;
        tab.elsewhere = failing === "unreachable" && !tab.private && url.startsWith("https://") ? url : "";
        told(tab);
        draw();
        return;
      }
      tab.committed = true;
      told(tab);
      draw();
    });
    /** Start a load of the tab's address: the frame reads that it loads in place of the page or the failure it showed. */
    const beginLoad = (tab: Held) => {
      tab.navigation += 1;
      tab.loading = true;
      tab.committed = false;
      tab.error = "";
      tab.elsewhere = "";
      tab.findTicket = undefined;
      tab.findNavigation = undefined;
      told(tab);
      draw();
      commit(tab, tab.navigation);
    };
    const go = (tab: Held, url: string) => {
      tab.history.splice(tab.at + 1, Infinity, url);
      tab.at = tab.history.length - 1;
      beginLoad(tab);
    };
    world.navigateFromPage = (id, url) => {
      const tab = world.tabs.get(id);
      if (tab) go(tab, url);
    };
    world.readdressFromPage = (id, url) => {
      const tab = world.tabs.get(id);
      if (tab === undefined) return;
      tab.history[tab.at] = url;
      told(tab);
    };
    world.openFromPage = (opener, id, url) => {
      const tab: Held = { id, private: world.tabs.get(opener)?.private === true, history: [], at: -1, sequence: 0, navigation: 0, loading: false, committed: false, matches: 0, match: 0, findTicket: undefined, findNavigation: undefined, desktop: false, error: "", elsewhere: "" };
      world.tabs.set(id, tab);
      emit("tabOpened", { session, id, opener, private: tab.private });
      go(tab, url);
    };
    world.closeFromPage = (id) => {
      world.tabs.delete(id);
      emit("tabClosed", { session, id });
    };
    const held = (options: { session: string; id: string }) => {
      world.calls.push("tab");
      const tab = world.tabs.get(options.id);
      if (options.session !== session || tab === undefined) throw rejection("Unknown browser tab");
      return tab;
    };
    /** The state of the page `page` guards while it is still that committed page, and the one shown where `shown` holds. */
    const guardedPage = (page: BrowserPageGuard, shown = false): BrowserTabState | undefined => {
      const tab = stateOf(held(page));
      const same = tab.committed && !tab.loading && tab.url === page.url && tab.navigation === page.navigation;
      return same && (!shown || world.shown?.id === page.id) ? tab : undefined;
    };
    const listed = (): BrowserBookmarkList => ({ urls: world.bookmarks.map((one) => one.url), entries: world.bookmarks });
    return {
      create: ({ session: asked, id, private: privateTab }) => {
        world.calls.push("create");
        if (refuses("create")) return Promise.reject(rejection("Could not create the tab"));
        session = asked;
        const tab: Held = { id, private: privateTab === true, history: [], at: -1, sequence: 0, navigation: 0, loading: false, committed: false, matches: 0, match: 0, findTicket: undefined, findNavigation: undefined, desktop: false, error: "", elsewhere: "" };
        world.tabs.set(id, tab);
        return Promise.resolve(stateOf(tab));
      },
      navigate: (options) => {
        const tab = held(options);
        go(tab, options.url);
        return Promise.resolve(stateOf(tab));
      },
      command: (options) => {
        const tab = held(options);
        if (options.command === "stop") {
          Object.assign(tab, { loading: false }, tab.committed ? {} : { error: stopped, elsewhere: "" });
          told(tab);
          draw();
          return Promise.resolve(stateOf(tab));
        }
        if (tab.history.length === 0) return Promise.resolve(stateOf(tab));
        const step = options.command === "back" ? -1 : options.command === "forward" ? 1 : 0;
        tab.at = Math.max(0, Math.min(tab.history.length - 1, tab.at + step));
        beginLoad(tab);
        return Promise.resolve(stateOf(tab));
      },
      present: async (options) => {
        world.calls.push("present");
        const heldPresentation = world.holdPresentation?.(options.id);
        if (heldPresentation !== undefined) await heldPresentation;
        world.shown = options.id === null ? undefined : { id: options.id, x: options.x, y: options.y, width: options.width, height: options.height };
        world.layer = options.id !== null && "layer" in options && options.layer === "below-host" ? "below-host" : "above-host";
        world.hostRects = world.layer === "below-host" && "hostRects" in options && Array.isArray(options.hostRects) ? options.hostRects : [];
        draw();
      },
      close: (options) => {
        world.calls.push("close");
        world.tabs.delete(options.id);
        if (world.shown?.id === options.id) world.shown = undefined;
        draw();
        return Promise.resolve();
      },
      find: (options) => {
        const tab = held(options);
        const navigation = String(tab.navigation);
        if (options.ticket !== undefined && (!Number.isSafeInteger(options.ticket) || options.ticket <= 0 || options.navigation !== navigation)) {
          return Promise.reject(rejection("Invalid find ticket or navigation"));
        }
        const text = textOf(markupOf(tab.history[tab.at] ?? "")).toLowerCase();
        const query = options.query.toLowerCase();
        if (query === "") {
          tab.findTicket = undefined;
          tab.findNavigation = undefined;
          tab.matches = 0;
          tab.match = 0;
          return Promise.resolve(stateOf(tab));
        }
        tab.findTicket = options.ticket;
        tab.findNavigation = navigation;
        tab.matches = text.split(query).length - 1;
        tab.match = tab.matches > 0 ? 1 : 0;
        found(tab);
        return Promise.resolve(stateOf(tab));
      },
      findNext: (options) => {
        const tab = held(options);
        if (tab.findTicket === undefined && tab.findNavigation === undefined) return Promise.resolve(stateOf(tab));
        moveMatch(tab, options.forward !== false);
        return Promise.resolve(stateOf(tab));
      },
      ...(world.findStepSupport ? {
        stepFind: (options: { readonly session: string; readonly id: string; readonly navigation: string;
          readonly ticket: number; readonly index: number; readonly count: number; readonly forward: boolean }) => {
          const tab = held(options);
          const current = world.shown?.id === tab.id && !tab.private && tab.committed && !tab.loading
            && tab.findNavigation === options.navigation && tab.findTicket === options.ticket
            && tab.match === options.index && tab.matches === options.count && tab.matches > 1;
          if (!current) return Promise.resolve({ applied: false });
          if (world.rejectFindStepWithMatchingResult) {
            emit("findResult", { session, id: tab.id, navigation: options.navigation, ticket: options.ticket,
              index: nextMatch(tab, options.forward), count: tab.matches, done: true });
            return Promise.resolve({ applied: false });
          }
          world.calls.push("stepFind");
          moveMatch(tab, options.forward, world.holdFindStepPaint);
          return Promise.resolve({ applied: true });
        },
      } : {}),
      clearFind: (options) => {
        const tab = held(options);
        tab.findTicket = undefined;
        tab.findNavigation = undefined;
        tab.matches = 0;
        tab.match = 0;
        emit("findResult", { session, id: tab.id, navigation: String(tab.navigation), cleared: true });
        return Promise.resolve(stateOf(tab));
      },
      bookmarks: () => {
        world.calls.push("bookmarks");
        return Promise.resolve(world.holdBookmarks).then(() => {
          if (refuses("bookmarks:damaged")) throw rejection("Saved bookmarks are damaged", "bookmarks-damaged");
          if (refuses("bookmarks")) throw rejection("Could not read bookmarks");
          return listed();
        });
      },
      replaceBookmarks: () => {
        if (refuses("replaceBookmarks")) return Promise.reject(rejection("Could not replace bookmarks"));
        world.bookmarks = [];
        world.refusing = world.refusing?.filter((method) => method !== "bookmarks:damaged");
        return Promise.resolve(listed());
      },
      setBookmark: ({ url, saved, title }) => {
        if (refuses("setBookmark")) return Promise.reject(rejection("Could not save bookmarks"));
        world.bookmarks = saved ? [{ url, ...(title === undefined ? {} : { title }) }, ...world.bookmarks.filter((one) => one.url !== url)] : world.bookmarks.filter((one) => one.url !== url);
        return Promise.resolve(listed());
      },
      browsingState: ({ session: asked }) => {
        world.calls.push("browsingState");
        session = asked;
        if (refuses("browsingState")) return Promise.reject(rejection("Could not read the session"));
        return Promise.resolve(world.holdRestore).then(() => world.saved);
      },
      saveBrowsingState: async ({ session: asked, ...saved }) => {
        world.calls.push("saveBrowsingState");
        session = asked;
        await world.beforeSave?.(saved);
        world.saved = saved;
        return saved;
      },
      clearBrowsingData: () => {
        const closed = [...world.tabs.values()].filter((tab) => !tab.private).map((tab) => tab.id);
        for (const id of closed) world.tabs.delete(id);
        if (world.shown !== undefined && closed.includes(world.shown.id)) world.shown = undefined;
        world.saved = { history: [], tabs: [], cur: "" };
        draw();
        return Promise.resolve({ closed });
      },
      clearSiteData: (options) => {
        const tab = held(options);
        if (!("navigation" in options) || options.navigation !== String(tab.navigation) ||
            !tab.committed || tab.loading || options.url !== tab.history[tab.at]) {
          return Promise.reject(rejection("The reviewed page changed"));
        }
        const parsed = URL.parse(options.url);
        if (parsed === null || refuses("clearSiteData")) return Promise.reject(rejection("Invalid site address"));
        world.calls.push("clearSiteData");
        return Promise.resolve({ site: parsed.host });
      },
      readingSupport: () => Promise.resolve({ available: world.readingAvailable }),
      reviewQuestion: (page) => {
        if (guardedPage(page, true) === undefined) return Promise.reject(rejection("The Browser page changed"));
        return world.reviewQuestion?.(page) ?? Promise.reject(rejection("Reading unavailable"));
      },
      reviewReading: (page) => {
        if (guardedPage(page, true) === undefined) return Promise.reject(rejection("The Browser page changed"));
        return world.reviewReading?.(page) ?? Promise.reject(rejection("Reading unavailable"));
      },
      cancelReading: () => { world.calls.push("cancelReading"); return Promise.resolve(); },
      respondReading: (options: { readonly session: string; readonly requestId: string; readonly approved: boolean }) => {
        world.calls.push(`respondReading:${options.requestId}:${options.approved ? "approve" : "cancel"}`);
        return world.respondReading?.(options) ?? Promise.resolve();
      },
      share: (options) => {
        const tab = guardedPage(options);
        if (tab === undefined || refuses("share")) return Promise.reject(rejection("The Browser page changed"));
        world.shared.push(options);
        return Promise.resolve(tab);
      },
      /** AlphaBrowserPlugin.pageContext: the text the owner can see of the guarded page, for one chat turn (spec/app/browser/reading.md). */
      pageContext: (options: BrowserPageGuard) => {
        if (guardedPage(options) === undefined) return Promise.reject(rejection("The Browser page changed"));
        world.calls.push("pageContext");
        if (world.pageContext !== undefined) return world.pageContext(options);
        const text = textOf(markupOf(options.url)).replace(/\s+/g, " ").trim().slice(0, 6000);
        return Promise.resolve({ url: options.url, title: documentTitle(options.url), text, truncated: false });
      },
      /** AlphaBrowserPlugin.searchSite: the words go in the page's own search field, whose form opens the site's answer to them. */
      searchSite: (options) => {
        const page = guardedPage(options);
        if (page?.private !== false || !options.url.startsWith("https://")) return Promise.reject(rejection("The Browser page changed"));
        const tab = held(options);
        world.calls.push("searchSite");
        const url = options.url;
        const answer = world.siteSearch === undefined ? `${new URL(url).origin}/search?q=${encodeURIComponent(options.query)}` : world.siteSearch(url, options.query);
        if (answer === undefined) return Promise.resolve({ submitted: false, ready: !tab.loading });
        go(tab, answer);
        return Promise.resolve({ submitted: true, ready: true });
      },
      openExternalBrowser: (request) => {
        const tab = held(request);
        if (world.shown?.id !== tab.id || !tab.committed || tab.loading || request.navigation !== String(tab.navigation) ||
            request.url !== tab.history[tab.at] || (tab.private && !request.privateConfirmed) || refuses("openExternalBrowser")) {
          return Promise.reject(rejection("The page changed"));
        }
        world.handedOff.push(request);
        return Promise.resolve();
      },
      openFailedPage: (options) => {
        const tab = held(options);
        if (refuses("openFailedPage:none")) return Promise.reject(rejection("No other installed browser can open this page."));
        if (tab.elsewhere === "" || tab.elsewhere !== options.url || String(tab.navigation) !== options.navigation || refuses("openFailedPage")) return Promise.reject(rejection("The page changed. Try again from the page."));
        world.elsewhere.push(options.url);
        return Promise.resolve();
      },
      setDesktopSite: (options) => {
        const tab = held(options);
        world.calls.push("setDesktopSite");
        tab.desktop = options.enabled;
        if (tab.committed && tab.history[tab.at] !== undefined) {
          tab.navigation += 1;
          tab.loading = true;
          tab.committed = false;
          told(tab);
          commit(tab, tab.navigation);
        } else {
          told(tab);
        }
        return Promise.resolve(stateOf(tab));
      },
      downloads: ({ session: requested }) => {
        world.calls.push("downloads");
        world.showInFiles = () => {
          world.showInFiles = undefined;
          emit("showDownloads", { session: requested });
        };
        return Promise.resolve();
      },
      loginFillStatus: () => Promise.resolve({ available: false }),
    };
  });
}
