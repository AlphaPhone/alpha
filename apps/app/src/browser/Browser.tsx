// spec/app/browser/index.md, "Story: Open, pick and close tabs"; spec/app/browser/index.md, "Story: Let the agent open a page"; spec/app/browser/share.md, "Story: Share the page"; spec/app/browser/share.md, "Story: Open the page in another browser"; spec/app/browser/address.md, "Story: Go where I typed"; spec/app/browser/address.md, "Story: Watch a page load"; spec/app/browser/address.md, "Story: Browse privately"
// spec/app/browser/library.md, "Story: Keep bookmarks"
import { Button, BrowserAddressBar, type BrowserAddressChoice, BrowserAddressChoices, BrowserErrorOverlay, BrowserFindBar, BrowserBar, BrowserLibrary, type BrowserLibraryProps, type BrowserMenuItem, BrowserMenu, BrowserNewTab, BrowserProgressBar, BrowserReview, type BrowserSite, type BrowserTabCard, BrowserTabs, ConfirmDialog, Mark, PrivateMark } from "@repo/ui";
import { type BrowserPageBinding, type BrowserPageGuard, browserNavigationId, sensitiveReadingUrl } from "@elizaos/os-bridges";
import { AudioLines, ChevronLeft, Clock, ExternalLink, Link, Lock, Plus, RotateCw, Search, Share2, Star } from "lucide-react";
import { Effect, Exit, Option } from "effect";
import { use, useCallback, useRef, useState, useSyncExternalStore } from "react";
import { canCancelErase, canConfirmErase, canOpenTab, canPick, openTab } from "../../gen/app__browser.ts";
import type { Browser as State } from "../../gen/app__browser.ts";
import { useMachine } from "../../gen/app__browser.react.ts";
import { Machine } from "../../gen/app__browser.effect.vibe";
import { addressHint, showsTheLock, verdict } from "../../gen/app__browser__address.ts";
import { Machine as PageMachine } from "../../gen/app__browser__address.effect.vibe";
import type { Kind } from "../../gen/app__browser__shared.ts";
import { useMachine as usePage } from "../../gen/app__browser__address.react.ts";
import { Machine as LibraryMachine } from "../../gen/app__browser__library.effect.vibe";
import { useMachine as useLibrary } from "../../gen/app__browser__library.react.ts";
import { askRead, type Library as LibraryState } from "../../gen/app__browser__library.ts";
import { useMachine as useReader } from "../../gen/app__browser__reading.react.ts";
import type { Machine as ReaderMachine } from "../../gen/app__browser__reading.effect.vibe";
import { busy as sharingPage } from "../../gen/app__browser__share.ts";
import { Machine as ShareMachine } from "../../gen/app__browser__share.effect.vibe";
import type { Machine as SiteMachine } from "../../gen/app__browser__site.effect.vibe";
import { useMachine as useShare } from "../../gen/app__browser__share.react.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import type { Shell as ShellState } from "../../gen/app__shell.ts";
import type { Machine as Shell } from "../../gen/app__shell.effect.vibe";
import { type BrowserDownloadsHandoff, browserPresentationTicket, browserPresentedAfter, nativeFindSteps, SafariExtension, stepFind, TabHost, waitForBrowserPresentation } from "../platform/index.vibe";
import type { Alpha, Resident } from "../runtime/ui.tsx";
import { Time } from "../runtime/index.vibe";
import { AppBack } from "../shell/ui.tsx";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, isScreenTargetProtected, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { suiteScreenConfirmation, suiteScreenDestination, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import { desktopPreview } from "../shell/index.vibe";
import { StandaloneView } from "../surface.ts";
import type { ManagedRuntime } from "effect";
import { Reviewing, approve, decline } from "./agent.vibe";
import { Pages, type PageRuntime, addressOf, browserInFront, overPageChrome, idOf, inputOf, openDownloads, openFindFromMenu, openPasswords, placed } from "./browser.vibe";
import { LibraryRows, cancelHistory, editHistory, markPage, setMark } from "./library.vibe";
import { askAboutPage, PageReading, reviewPage, SENSITIVE_READING_MESSAGE } from "./reading.vibe";
import { SharePages, cancelExternal, confirmExternal, offerShare } from "./share.vibe";
import type { SiteRows } from "./site.vibe";
import { openSavedLogin } from "./autofill.vibe";
import { offerOf } from "../../gen/app__browser__autofill.ts";
import type { Machine as AutofillMachine } from "../../gen/app__browser__autofill.effect.vibe";
import { useMachine as useAutofill } from "../../gen/app__browser__autofill.react.ts";
import type { Machine as SafariCopilotMachine } from "../../gen/app__browser__safariCopilot.effect.vibe";
import type { SafariCopilotShelf } from "./safariCopilot.vibe";
import { SafariCopilotPanel } from "./SafariCopilotPanel.tsx";
import { BrowserReadingSheet } from "./BrowserReadingSheet.tsx";

export interface BrowserProps {
  /** Provides the Browser's tabs and each tab's page, `browser` of browser.vibe, over the resident machines and the phone's tab host. */
  runtime: ManagedRuntime.ManagedRuntime<Machine | Pages | LibraryMachine | LibraryRows | ReaderMachine | PageReading | ShareMachine | SharePages | Reviewing | SiteMachine | SiteRows | AutofillMachine | SafariCopilotMachine | SafariCopilotShelf | TabHost | BrowserDownloadsHandoff | Shell | Resident, unknown>;
  alpha: Alpha;
}

const loadLibrary = (runtime: BrowserProps["runtime"]) => runtime.runPromise(Effect.ignore(
  Effect.flatMap(LibraryMachine, (machine) => machine.send({ type: "askRead" })),
));

/** A page's address as the bar shows it: its host, and the rest after it. */
function addressParts(href: string | undefined): { host: string; path: string } {
  if (href === undefined || href === "") return { host: "", path: "" };
  const url = URL.parse(href);
  if (url === null) return { host: href, path: "" };
  const path = url.pathname + url.search;
  return { host: url.host, path };
}

/** Up to 8 recent visited and bookmarked sites for the normal new-tab Speed Dial, deduped by host. */
function speedDialSites(
  privateTab: boolean,
  bookmarks: readonly { readonly url: string }[],
  history: readonly { readonly url: string }[],
): BrowserSite[] {
  if (privateTab) return [];
  const seen = new Set<string>();
  const sites: BrowserSite[] = [];
  for (const url of [...bookmarks.map((entry) => entry.url), ...history.map((entry) => entry.url)]) {
    const parsed = URL.parse(url);
    if (!parsed || (parsed.protocol !== "https:" && parsed.protocol !== "http:") || parsed.hostname === "") continue;
    const host = (parsed.protocol === "http:" ? "http://" : "") + parsed.hostname.toLowerCase().replace(/^www\./, "") + (parsed.port ? `:${parsed.port}` : "");
    if (seen.has(host)) continue;
    seen.add(host);
    sites.push({ host, url: parsed.href });
    if (sites.length >= 8) break;
  }
  return sites;
}

/**
 * The Browser: the bar over the tab shown, with its address, back and forward, the open tabs and the menu, and the
 * page beneath it, which the phone's tab host draws where the screen marks its place.
 * @model spec/app/browser/index.md
 */
export function Browser({ runtime, alpha }: BrowserProps) {
  const { state } = useMachine(runtime);
  if (!state) return null;
  const page = runtime.runSync(Effect.flatMap(Pages, (pages) => pages.of(state.selected)));
  return <Tab key={state.selected} runtime={runtime} alpha={alpha} tabs={state} page={page} />;
}

/** Where Ask Alpha rests, which changes what of a page below Alpha is Alpha's to touch. */
const assistantOf = (shell: ShellState | undefined) => shell?.assistant;

function BrowserPagePlace({ runtime }: Pick<BrowserProps, "runtime">) {
  // spec/app/browser/index.md, "Story: Open, pick and close tabs"
  useSyncExternalStore(desktopPreview.subscribe, desktopPreview.snapshot, () => undefined);
  // spec/app/browser/address.md, "The find bar opens over a shown page": Ask Alpha rising or resting changes what of a page below Alpha is Alpha's to touch, so the page is placed again.
  const { state: assistant } = useShell(runtime, assistantOf);
  const attach = useCallback((place: HTMLDivElement | null) => {
    if (!place) return;
    const notify = () => { void runtime.runPromise(placed); };
    notify();
    const observer = typeof ResizeObserver === "undefined" ? undefined : new ResizeObserver(notify);
    observer?.observe(place);
    const viewport = typeof window === "undefined" ? null : window.visualViewport;
    viewport?.addEventListener("resize", notify);
    viewport?.addEventListener("scroll", notify);
    if (typeof window !== "undefined") window.addEventListener("resize", notify);
    const root = place.ownerDocument;
    const below = () => root.documentElement.dataset.alphaBrowserUnder !== undefined;
    const sized = typeof ResizeObserver === "undefined" ? undefined : new ResizeObserver(() => { if (below()) notify(); });
    const moved = typeof MutationObserver === "undefined" ? undefined : new MutationObserver(() => { if (below()) notify(); });
    let carrying = new Set<Element>();
    const measureChrome = () => {
      sized?.disconnect();
      moved?.disconnect();
      carrying = new Set();
      for (const element of root.querySelectorAll(overPageChrome)) {
        sized?.observe(element);
        for (let node: Element | null = element; node && node !== root.body && !carrying.has(node); node = node.parentElement) {
          carrying.add(node);
          moved?.observe(node, { attributes: true, attributeFilter: ["class", "style"] });
        }
      }
    };
    const holdsChrome = (node: Node) => node instanceof Element && (node.matches(overPageChrome) || node.querySelector(overPageChrome) !== null);
    const chromeIn = (node: Node) => node instanceof Element && (node.closest(overPageChrome) !== null || node.querySelector(overPageChrome) !== null);
    const changed = typeof MutationObserver === "undefined" ? undefined : new MutationObserver((records) => {
      if (!records.some((record) => record.type === "attributes" ? chromeIn(record.target) : [...record.addedNodes, ...record.removedNodes].some(holdsChrome))) return;
      measureChrome();
      if (below()) notify();
    });
    changed?.observe(root.body, { subtree: true, childList: true, attributes: true, attributeFilter: ["hidden", "inert", "aria-hidden"] });
    measureChrome();
    const settled = (event: Event) => { if (below() && event.target instanceof Element && carrying.has(event.target)) notify(); };
    for (const type of ["transitionend", "animationend"]) root.addEventListener(type, settled, true);
    return () => {
      observer?.disconnect();
      sized?.disconnect();
      moved?.disconnect();
      changed?.disconnect();
      for (const type of ["transitionend", "animationend"]) root.removeEventListener(type, settled, true);
      viewport?.removeEventListener("resize", notify);
      viewport?.removeEventListener("scroll", notify);
      if (typeof window !== "undefined") window.removeEventListener("resize", notify);
    };
  }, [runtime]);
  // spec/app/browser/address.md, "The find bar opens over a shown page": the page keeps its full place and the find bar is drawn over it.
  return <div key={assistant} data-alpha-browser-page="" aria-hidden ref={attach} className="absolute inset-x-0 top-0 bottom-0" />;
}

type FailedAddress = Pick<BrowserPageGuard, "session" | "url"> & { readonly failure: string };
type AddressPage = BrowserPageBinding | FailedAddress;
type AddressDraft = { readonly text: string; readonly revision: number; readonly page: AddressPage | undefined };

interface BrowserThinInput {
  readonly runtime: BrowserProps["runtime"];
  readonly tabs: State;
  readonly page: PageRuntime;
  readonly state: NonNullable<ReturnType<typeof usePage>["state"]>;
  readonly browserCan: ReturnType<typeof useMachine>["can"];
  readonly libraryState: ReturnType<typeof useLibrary>["state"];
  readonly shareState: ReturnType<typeof useShare>["state"];
  readonly pages: Effect.Success<typeof Pages>;
  readonly pagesRevision: number;
  readonly tabHost: Effect.Success<typeof TabHost>;
  readonly review: Effect.Success<typeof PageReading>["review"];
  readonly reviewed: unknown;
  readonly native: boolean;
  readonly hasLibrary: boolean;
  readonly standalone: boolean;
  readonly editing: boolean;
  readonly findShown: boolean;
  readonly finding: string;
  readonly screenWithheld: boolean;
  readonly shownAddress: string | undefined;
  readonly nativePage: ReturnType<Effect.Success<typeof TabHost>["session"]["info"]>;
  readonly draft: AddressDraft;
  readonly changeDraft: (text: string) => void;
  readonly seek: (text: string) => void;
}

type RetainedBrowserTab = {
  readonly number: number;
  readonly load: number;
  readonly page: PageRuntime;
  readonly session: string;
} & (
  | { readonly layer: "browser-page"; readonly binding: BrowserPageBinding }
  | { readonly layer: "browser-blank"; readonly restore: number }
);

type BrowserTabHost = Pick<BrowserThinInput, "runtime" | "pages" | "tabHost">;
type RetainedTabSource = BrowserTabHost & Pick<BrowserThinInput, "review" | "standalone"> & {
  readonly tabs: State;
  readonly current: RetainedBrowserTab;
};

function settledBlank({ runtime, pages, tabHost }: BrowserTabHost, tabs: State, tab: number, session: string): boolean {
  const id = idOf(tab);
  return tabs.hydrated && tabs.erasing === "Kept" && tabs.open.includes(tab)
    && !tabs.native.includes(tab) && !tabs.privates.includes(tab) && Option.isNone(runtime.runSync(pages.aimed(tab)))
    && tabHost.session.owns({ session }) && !tabHost.session.has(id)
    && tabHost.session.creation(id) === undefined && tabHost.session.info(id) === undefined;
}

function retainedBrowserTab(source: BrowserTabHost, state: State, number: number): RetainedBrowserTab | undefined {
  const { runtime, pages, tabHost } = source;
  if (!state.open.includes(number) || state.privates.includes(number)) return undefined;
  const session = tabHost.session.session;
  const native = state.native.includes(number);
  if (!native && !settledBlank(source, state, number, session)) return undefined;
  const page = runtime.runSync(pages.of(number));
  const { phase, kind, load, secure, finding } = page.runSync(Effect.flatMap(PageMachine, (model) => model.get()));
  if (kind !== "Normal" || finding) return undefined;
  if (!native) return phase === "Blank"
    ? { layer: "browser-blank", number, load, page, session, restore: state.restore.ticket } : undefined;
  const id = idOf(number);
  const binding = tabHost.session.pageBinding(id, { https: true });
  if (phase !== "Shown" || !secure || binding?.navigation === undefined || sensitiveReadingUrl(binding.url)
    || tabHost.session.info(id)?.loading !== false) return undefined;
  return { layer: "browser-page", number, load, page, session, binding };
}

function blankTabVisit(tab: number, restore: number, load: number): string {
  return JSON.stringify(["blank", tab, restore, load]);
}

function retainedTabMark(tab: RetainedBrowserTab): string {
  return tab.layer === "browser-blank" ? blankTabVisit(tab.number, tab.restore, tab.load)
    : JSON.stringify([tab.number, tab.load, tab.binding.navigation]);
}

function matchesRetainedTab(source: RetainedTabSource, state: State, expected: RetainedBrowserTab): boolean {
  const actual = retainedBrowserTab(source, state, expected.number);
  if (actual?.page !== expected.page || actual.load !== expected.load || actual.session !== expected.session) return false;
  if (expected.layer === "browser-blank") return actual.layer === expected.layer && actual.restore === expected.restore;
  return actual.layer === expected.layer && actual.binding.revision === expected.binding.revision
    && actual.binding.navigation === expected.binding.navigation && actual.binding.url === expected.binding.url;
}

function captureRetainedTab(source: RetainedTabSource, button: HTMLButtonElement, target: RetainedBrowserTab, position: number) {
  const { runtime, review, tabs, current } = source;
  const origin = button.closest('[data-alpha-suite-layer="browser-switcher"]');
  const cards = button.closest("[data-alpha-browser-tab-cards]");
  const shell = origin?.closest("[data-alpha-shell-page]");
  if (!origin || !cards || !shell) return undefined;
  const event = { type: "pick", tab: target.number } as const;
  const read = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const ordinary = (live: State) => live.hydrated && live.erasing === "Kept" && live.restore.ticket === tabs.restore.ticket
    && live.issued === tabs.issued && live.open.length === tabs.open.length && live.open.every((one, at) => one === tabs.open[at])
    && live.privates.length === tabs.privates.length && live.privates.every((one) => tabs.privates.includes(one))
    && runtime.runSync(browserInFront()) && review.held === undefined
    && !runtime.runSync(Effect.flatMap(ShareMachine, (share) => share.get())).handoff.showing;
  const guard = (live: State) => ordinary(live) && live.layer === "Switcher" && live.selected === current.number
    && live.open[position] === target.number && canPick(live, target.number)
    && origin.getAttribute("data-alpha-suite-ready") === retainedTabMark(current)
    && origin.contains(cards) && !button.disabled && !isScreenTargetProtected(button)
    && suiteScreenRowAt(cards, button, position)
    && matchesRetainedTab(source, live, current) && matchesRetainedTab(source, live, target);
  if (!guard(read())) return undefined;
  const ticket = browserPresentationTicket();
  const { session } = target;
  const id = target.layer === "browser-blank" ? null : idOf(target.number);
  const remainsSelected = () => {
    const live = read();
    return ordinary(live) && live.layer === "Uncovered" && live.selected === target.number
      && matchesRetainedTab(source, live, current) && matchesRetainedTab(source, live, target);
  };
  let accepted = false;
  return {
    async open() {
      accepted = Exit.isSuccess(await runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(event, guard))));
      return accepted;
    },
    awaitPresentation: () => runtime.runPromise(waitForBrowserPresentation(session, id, ticket, remainsSelected)),
    arrived(anchor: Element) {
      if (!accepted || origin.isConnected || cards.isConnected || anchor.closest("[data-alpha-shell-page]") !== shell
        || anchor.getAttribute("data-alpha-suite-layer") !== target.layer
        || anchor.getAttribute("data-alpha-suite-ready") !== retainedTabMark(target)
        || !browserPresentedAfter(session, id, ticket) || !remainsSelected()) return false;
      if (target.layer === "browser-blank") {
        const search = anchor.querySelector<HTMLInputElement>('input[type="search"][data-alpha-suite-control]');
        return search !== null && !search.disabled && !isScreenTargetProtected(search) && screenFullyVisible(search);
      }
      const bounds = anchor.querySelector("[data-alpha-browser-page]")?.getBoundingClientRect();
      return bounds !== undefined && bounds.width > 0 && bounds.height > 0;
    },
  };
}

const retainedTabVisits = new WeakMap<HTMLButtonElement, { key: string; current: PageRuntime; target: PageRuntime }>();
const retainedTabPresses = new WeakMap<HTMLButtonElement, () => Promise<boolean>>();

function retainedTabControl(
  source: RetainedTabSource, number: number, position: number, ownerPick: () => void,
): BrowserTabCard["screen"] {
  if (position >= 8 || !canPick(source.tabs, number)) return undefined;
  const target = retainedBrowserTab(source, source.tabs, number);
  if (target === undefined) return undefined;
  const identity = (tab: RetainedBrowserTab) => [retainedTabMark(tab), tab.session, tab.layer === "browser-page" ? tab.binding.revision : null];
  const { current, tabs } = source;
  const key = JSON.stringify([identity(current), identity(target), position, tabs.restore.ticket, tabs.issued, tabs.open, tabs.privates]);
  return {
    label: `Open tab in position ${position + 1}`,
    destination: target.layer,
    bind(button) {
      if (button === null) return undefined;
      if (!source.standalone) {
        const previous = retainedTabVisits.get(button);
        const visit = previous?.key === key && previous.current === current.page && previous.target === target.page
          ? previous : { key, current: current.page, target: target.page };
        retainedTabVisits.set(button, visit);
        return bindScreenControlVisit(button, visit);
      }
      return suiteScreenDestination(button, () => {
        const capture = captureRetainedTab(source, button, target, position);
        if (capture === undefined) return undefined;
        retainedTabPresses.set(button, () => capture.open());
        return (anchor) => capture.arrived(anchor);
      }, key, "read");
    },
    press({ currentTarget: button, isTrusted }) {
      const openThin = retainedTabPresses.get(button);
      retainedTabPresses.delete(button);
      if (openThin !== undefined && !isTrusted) {
        void openThin();
        return;
      }
      if (claimScreenPress(button, async () => {
        const capture = captureRetainedTab(source, button, target, position);
        if (capture === undefined || !await capture.open() || !await capture.awaitPresentation()) return false;
        return () => {
          const front = seeScreen(button.ownerDocument)?.root;
          const selector = `[data-alpha-suite-layer="${target.layer}"]`;
          const anchor = front?.matches(selector) ? front : front?.querySelector(selector);
          return anchor !== undefined && anchor !== null && capture.arrived(anchor);
        };
      })) return;
      ownerPick();
    },
  };
}

function useBrowserThinBindings({
  runtime, tabs, page, state, browserCan, libraryState, shareState, pages, pagesRevision, tabHost, review, reviewed,
  native, hasLibrary, standalone, editing, findShown, finding, screenWithheld, shownAddress, nativePage, draft, changeDraft, seek,
}: BrowserThinInput) {
  const browserRootRef = useRef<HTMLDivElement>(null);
  const tab = tabs.selected;
  const thinBlank = state.phase === "Blank" && !screenWithheld && shownAddress === undefined;
  const thinSearch = thinBlank && tabs.layer === "Uncovered";
  const committed = !screenWithheld && tabs.erasing === "Kept"
    && state.phase === "Shown" && state.secure && shownAddress !== undefined && nativePage?.navigation !== undefined;
  const loadedControls = committed && !state.finding;
  const tabId = idOf(tab);
  const session = tabHost.session.session;
  const sameBlank = (current: State) => current.restore.ticket === tabs.restore.ticket
    && settledBlank({ runtime, pages, tabHost }, current, tab, session);
  const available = standalone && shareState?.handoff.showing !== true && reviewed === undefined && review.held === undefined;
  const blank = available && native && tabHost.web === undefined && thinBlank && sameBlank(tabs);
  const blankEdit = blank && thinSearch && browserCan({ type: "cover", layer: "Address" });
  const committedPage = available && hasLibrary && committed
    ? tabHost.session.pageBinding(tabId, { https: true }) : undefined;
  const loadedPage = loadedControls ? committedPage : undefined;
  const findPage = findShown ? committedPage : undefined;
  const findSteps = findPage?.navigation !== undefined && nativeFindSteps() && state.find.status === "Loaded"
    && state.matches > 1 && state.position > 0 && state.position <= state.matches && finding !== "";
  const failureAt = (current: State, shown: BrowserThinInput["state"], sharing: BrowserThinInput["shareState"]): FailedAddress | undefined => {
    if (shown.phase !== "Failed" || shown.kind !== "Normal" || !standalone || !native || tabHost.web !== undefined
      || !current.hydrated || current.erasing !== "Kept" || current.selected !== tab
      || current.privates.includes(tab) || (current.layer !== "Uncovered" && current.layer !== "Address")
      || !sharing || sharingPage(sharing) || reviewed !== undefined || review.held !== undefined || screenWithheld) return;
    const { session } = tabHost;
    const info = session.info(tabId);
    if (!current.native.includes(tab)) {
      if (info || session.has(tabId) || session.creation(tabId) !== undefined) return;
      const url = Option.getOrUndefined(runtime.runSync(pages.aimed(tab)));
      if (!url?.startsWith("https://") || url !== shownAddress) return;
      return { failure: JSON.stringify([tab, current.restore.ticket, shown.load, "unavailable"]), session: session.session, url };
    }
    if (!info || !session.has(tabId) || session.isPrivate(tabId) || info.session !== session.session || info.id !== tabId
      || info.private !== false || info.loading !== false || info.committed !== false || !info.error
      || info.navigation === undefined || browserNavigationId(info.navigation) <= 0
      || !info.url?.startsWith("https://") || info.url !== shownAddress) return;
    const failure = JSON.stringify([tab, current.restore.ticket, shown.load, info.navigation, session.revision(tabId)]);
    return { failure, session: session.session, url: info.url };
  };
  const failed = failureAt(tabs, state, shareState);
  const addressTarget = loadedPage ?? failed;
  const sameFailure = (captured: FailedAddress, next: FailedAddress | undefined) =>
    next?.failure === captured.failure && next.session === captured.session && next.url === captured.url;
  const addressPage = editing && draft.page !== undefined && ("failure" in draft.page
    ? sameFailure(draft.page, failed)
    : loadedPage !== undefined && tabHost.session.current(draft.page, tabId)) ? draft.page : undefined;
  const loadedVisit = failed?.failure ?? (committed ? JSON.stringify([tab, state.load, nativePage?.navigation]) : undefined);
  const surface = blank
    ? { returnTo: "browser-blank", visit: blankTabVisit(tab, tabs.restore.ticket, state.load) } as const
    : loadedPage !== undefined && loadedVisit !== undefined ? { returnTo: "browser-page", visit: loadedVisit, page: loadedPage } as const : undefined;
  const surfaceSource = surface && JSON.stringify([surface.visit, session, loadedPage?.revision, tabs.layer, tabs.issued]);
  const menuInFront = surface !== undefined && tabs.layer === "Menu" && browserCan({ type: "cover", layer: "Library" });
  const libraryInFront = surface !== undefined && tabs.layer === "Library" && libraryState?.confirming === false;
  const loading = available && native && !screenWithheld && tabs.hydrated && tabs.erasing === "Kept" && tabs.layer === "Uncovered"
    && state.phase === "Loading" && nativePage?.private === false && nativePage.loading;
  const loadedLayer = loading ? "browser-loading" : findPage !== undefined ? "browser-find" : addressPage !== undefined ? "browser-loaded-address"
    : libraryInFront ? "browser-library"
    : failed && tabs.layer === "Uncovered" ? "browser-failed" : !loadedControls ? undefined
    : tabs.layer === "Uncovered" ? "browser-page" : tabs.layer === "Switcher" ? "browser-switcher" : undefined;
  const currentTabVisit = (root: HTMLElement, layer: State["layer"]) => {
    if (browserRootRef.current !== root) return undefined;
    const [current, sharing] = runtime.runSync(Effect.all([
      Effect.flatMap(Machine, (tabs) => tabs.get()), Effect.flatMap(ShareMachine, (share) => share.get()),
    ]));
    const shown = page.runSync(Effect.flatMap(PageMachine, (model) => model.get()));
    const ready = !sharing.handoff.showing && review.held === undefined && current.selected === tab && current.layer === layer && current.erasing === "Kept"
      && shown.load === state.load && !current.privates.includes(tab);
    return ready ? { tabs: current, page: shown, sharing } : undefined;
  };
  const currentLoadedVisit = (root: HTMLElement, captured: BrowserPageBinding, layer: State["layer"], finding = false) => {
    if (root.dataset.alphaSuiteReady !== loadedVisit) return undefined;
    const current = currentTabVisit(root, layer);
    return current?.page.phase === "Shown" && current.page.secure && current.page.finding === finding
      && tabHost.session.current(captured, tabId) ? current : undefined;
  };
  const currentSurface = (root: HTMLElement, layer: State["layer"]) => {
    if (surface === undefined || root.dataset.alphaSuiteReady !== surface.visit || !runtime.runSync(browserInFront())) return undefined;
    if (surface.returnTo === "browser-page") return currentLoadedVisit(root, surface.page, layer);
    const current = currentTabVisit(root, layer);
    return current?.page.phase === "Blank" && sameBlank(current.tabs) ? current : undefined;
  };
  const bindMenuDestination = (to: "Menu" | "Uncovered" | "Library" | "Find") => (button: HTMLButtonElement | null) => {
    if (button === null || surface === undefined) return;
    return suiteScreenDestination(button, () => {
      const root = browserRootRef.current;
      if (root === null || !root.contains(button) || !currentSurface(root, tabs.layer)) return undefined;
      if (tabs.layer === "Menu" && to === "Uncovered") {
        const box = button.getBoundingClientRect();
        if (button.ownerDocument.elementFromPoint(box.left + Math.min(8, box.width / 2), box.top + box.height / 2) !== button) return undefined;
      }
      if (to === "Find") return surface.returnTo === "browser-page" ? (anchor) =>
        anchor === root && currentLoadedVisit(root, surface.page, "Uncovered", true) !== undefined
          && anchor.querySelector('input[type="search"][data-alpha-suite-control]') !== null : undefined;
      return (anchor) => (to === "Menu" ? root.contains(anchor) : anchor === root) && currentSurface(root, to) !== undefined;
    }, surfaceSource, to === "Find" ? "layout" : undefined);
  };
  const bindBlankEdit = (button: HTMLButtonElement | null) => {
    if (button === null || !blankEdit) return undefined;
    return suiteScreenDestination(button, () => {
      const root = browserRootRef.current;
      if (root === null || !root.contains(button) || !currentSurface(root, "Uncovered")) return undefined;
      return (anchor) => root.contains(anchor) && !button.isConnected && currentSurface(root, "Address") !== undefined
        && anchor.getAttribute("data-alpha-browser-address-tab") === String(tab)
        && anchor.getAttribute("data-alpha-draft-revision") === String(draft.revision + 1)
        && anchor.querySelector<HTMLInputElement>("input[data-alpha-suite-control]")?.value === "";
    }, JSON.stringify([surfaceSource, draft.revision]));
  };
  const currentAddress = (root: HTMLElement, captured: AddressPage, layer: "Uncovered" | "Address") => {
    if (!("failure" in captured)) return currentLoadedVisit(root, captured, layer) !== undefined;
    const current = currentTabVisit(root, layer);
    return current !== undefined && root.dataset.alphaSuiteReady === captured.failure
      && sameFailure(captured, failureAt(current.tabs, current.page, current.sharing));
  };
  const bindAddressDestination = (element: HTMLButtonElement | null, captured: AddressPage, from: "Uncovered" | "Address") => {
    if (element === null) return;
    return suiteScreenDestination(element, () => {
      const root = browserRootRef.current;
      if (root === null || !currentAddress(root, captured, from)) return undefined;
      const to = from === "Uncovered" ? "Address" : "Uncovered";
      return (anchor) => anchor === root && currentAddress(root, captured, to);
    });
  };
  const bindAddressField = (input: HTMLInputElement | null) => {
    if (input === null || addressPage === undefined) return;
    return bindScreenFill(input, (text) => {
      const root = browserRootRef.current;
      if (root === null || input.value !== draft.text || !currentAddress(root, addressPage, "Address")) return undefined;
      return {
        apply: () => changeDraft(text),
        confirmed: () => input.value === text && currentAddress(root, addressPage, "Address"),
      };
    });
  };
  const bindAddressClear = (button: HTMLButtonElement | null) => {
    if (button === null || (addressPage === undefined && !thinBlank) || draft.text === "") return;
    return suiteScreenDestination(button, () => {
      const root = browserRootRef.current;
      const input = button.form?.querySelector<HTMLInputElement>("input[data-screen-value-withheld]");
      const editor = button.closest<HTMLElement>("[data-alpha-draft-revision]");
      if (root === null || !input || editor === null) return undefined;
      const current = () => {
        if (addressPage !== undefined) return currentAddress(root, addressPage, "Address");
        const info = tabHost.web === undefined ? tabHost.session.info(tabId) : tabHost.web.info(tabId);
        return editor.dataset.alphaBrowserAddressTab === String(tab) && currentTabVisit(root, "Address")?.page.phase === "Blank"
          && info?.url === undefined && tabHost.session.pageBinding(tabId) === undefined;
      };
      const destination = addressPage === undefined ? editor : root;
      const rendered = (revision: number, text: string) => root.contains(editor) && editor.contains(button)
        && button.form?.contains(input) === true && editor.dataset.alphaDraftRevision === String(revision)
        && input.value === text && current();
      return rendered(draft.revision, draft.text)
        ? (anchor) => anchor === destination && rendered(draft.revision + 1, "") : undefined;
    });
  };
  const bindNewTab = (button: HTMLButtonElement | null) => {
    const source = tabs.layer;
    if (button === null || surface === undefined || (source !== "Switcher" && source !== "Menu")) return;
    return suiteScreenDestination(button, () => {
      const root = browserRootRef.current;
      const before = root === null ? undefined : currentSurface(root, source)?.tabs;
      if (before === undefined || !canOpenTab(before, "Normal")) return undefined;
      const started = openTab(before, "Normal");
      return (anchor) => {
        if (anchor.getAttribute("data-alpha-browser-address-tab") !== String(started.selected)
          || anchor.querySelector<HTMLInputElement>("input[data-alpha-suite-control]")?.value !== "") return false;
        const current = runtime.runSync(Effect.flatMap(Machine, (tabs) => tabs.get()));
        const keepsOpen = current.open.length === started.open.length && started.open.every((tab) => current.open.includes(tab));
        const keepsPrivate = current.privates.length === started.privates.length && started.privates.every((tab) => current.privates.includes(tab));
        if (current.layer !== started.layer || current.selected !== started.selected || current.issued !== started.issued
          || current.erasing !== "Kept" || !keepsOpen || !keepsPrivate || !tabHost.session.owns({ session })) return false;
        if (surface.returnTo === "browser-blank") return sameBlank(current);
        const retained = tabHost.session.pageBinding(tabId, { https: true });
        return retained?.revision === surface.page.revision && retained.navigation === surface.page.navigation && retained.url === surface.page.url;
      };
    }, surfaceSource);
  };
  const bindFindField = (input: HTMLInputElement | null) => {
    if (input === null || findPage === undefined) return;
    return bindScreenFill(input, (text) => {
      const root = browserRootRef.current;
      if (root === null || input.value !== finding || runtime.runSync(pages.sought(tab)) !== finding) return undefined;
      const before = currentLoadedVisit(root, findPage, "Uncovered", true)?.page;
      if (before === undefined) return undefined;
      return {
        apply: () => seek(text),
        confirmed: () => {
          const current = currentLoadedVisit(root, findPage, "Uncovered", true)?.page;
          return input.value === text && runtime.runSync(pages.sought(tab)) === text && current !== undefined
            && (text === "" ? current.find.status === "Idle" && current.matches === 0 && current.position === 0
              : current.find.ticket === before.find.ticket + 1);
        },
      };
    });
  };
  const bindFindClose = (button: HTMLButtonElement | null) => {
    if (button === null || findPage === undefined) return;
    return suiteScreenDestination(button, () => {
      const root = browserRootRef.current;
      if (root === null || currentLoadedVisit(root, findPage, "Uncovered", true) === undefined) return undefined;
      return (anchor) => anchor === root && currentLoadedVisit(root, findPage, "Uncovered") !== undefined
        && runtime.runSync(pages.sought(tab)) === "";
    }, undefined, "layout");
  };
  const bindFindStep = (button: HTMLButtonElement | null, forward: boolean) => {
    if (button === null || !findSteps || findPage?.navigation === undefined) return;
    const root = browserRootRef.current;
    const bar = button.closest('[role="search"]');
    const input = bar?.querySelector<HTMLInputElement>('input[type="search"]');
    const status = bar?.querySelector('[role="status"]');
    if (root === null || bar == null || input == null || status == null) return;
    const { position: index, matches: count } = state;
    const ticket = state.find.ticket;
    const next = ((index - 1 + (forward ? 1 : -1) + count) % count) + 1;
    const rendered = (position: number) => {
      const live = currentLoadedVisit(root, findPage, "Uncovered", true)?.page;
      return root.contains(bar) && bar.contains(button) && bar.contains(input) && bar.contains(status)
        && input.value === finding && runtime.runSync(pages.sought(tab)) === finding && pages.version() === pagesRevision
        && live?.find.status === "Loaded" && live.find.ticket === ticket && live.matches === count
        && live.position === position && status.textContent === `${position} of ${count}`;
    };
    const move = { id: tabId, navigation: findPage.navigation, ticket, index, count, forward };
    return suiteScreenConfirmation(button, JSON.stringify([loadedVisit, pagesRevision, ticket, index, count, forward]), async (press) => {
      if (!rendered(index)) return false;
      let movement: Promise<boolean> | undefined;
      if (!press(() => { movement = runtime.runPromise(stepFind(move)); }) || !await movement) return false;
      return () => rendered(next);
    });
  };
  return {
    browserRootRef, thinBlank, thinSearch, blankEdit, surface, addressTarget, findPage, addressPage, loadedLayer, menuInFront, loadedVisit, currentSurface,
    bindMenuDestination, bindBlankEdit, bindAddressDestination, bindAddressField, bindAddressClear, bindNewTab,
    bindFindField, bindFindClose, findSteps, bindFindStep,
  };
}

function Tab({ runtime, alpha, tabs, page }: BrowserProps & { tabs: State; page: PageRuntime }) {
  const { state, can, send } = usePage(page);
  if (!state) return null;
  return <OpenTab runtime={runtime} alpha={alpha} tabs={tabs} page={page} state={state} can={can} send={send} />;
}

type OpenTabProps = BrowserProps & {
  tabs: State;
  page: PageRuntime;
  state: NonNullable<ReturnType<typeof usePage>["state"]>;
  can: ReturnType<typeof usePage>["can"];
  send: ReturnType<typeof usePage>["send"];
};

function buildBrowserTabCards(
  tabs: State,
  tab: number,
  tabHost: Parameters<typeof useBrowserThinBindings>[0]["tabHost"],
  retainedSource: RetainedTabSource | undefined,
  pickTab: (one: number) => void,
): BrowserTabCard[] {
  return tabs.open.map((one, position): BrowserTabCard => {
    const known = tabHost.web === undefined ? tabHost.session.info(idOf(one)) : tabHost.web.info(idOf(one));
    const address = known?.url;
    const cardPrivate = tabs.privates.includes(one);
    const blank = cardPrivate ? "New private tab" : "New tab";
    const screen = retainedSource && retainedTabControl(retainedSource, one, position, () => pickTab(one));
    return { id: one, title: known?.title || address || blank, where: `${cardPrivate ? "Private · " : ""}${address ?? ""}`, current: one === tab, private: cardPrivate,
      ...(screen === undefined ? {} : { screen }) };
  });
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function browserDraftRef<Draft extends { readonly text: string }>(draft: Draft, replace: (text: string) => Draft, change: (next: Draft) => void) {
  return (element: HTMLInputElement | HTMLButtonElement | null) => {
    if (!element) return;
    const release = bindScreenControlVisit(element, draft);
    if (!(element instanceof HTMLInputElement)) return release;
    const unfill = bindScreenFill(element, (text) => {
      if (element.value !== draft.text || /[\r\n]/u.test(text)) return undefined;
      const nextVisit = replace(text);
      return { nextVisit, apply: () => change(nextVisit), confirmed: () => element.value === text };
    });
    return () => { unfill(); release(); };
  };
}

type BrowserTabSurfaceProps = {
  runtime: BrowserProps["runtime"];
  state: OpenTabProps["state"];
  tabs: State;
  editing: boolean;
  findShown: boolean;
  privateTab: boolean;
  thinSearch: boolean;
  toolbarVisit: string | undefined;
  privateNotice: string | undefined;
  safariCopilotAvailable: boolean;
  refusal: { readonly from: "Address" | "NewTab"; readonly message: string } | undefined;
  recentSites: BrowserSite[];
  unavailable: boolean;
  shownAddress: string | undefined;
  nativeError: string | undefined;
  onRetry: (() => void) | undefined;
  onClearRefusal: () => void;
  onSubmit: (query: string) => void;
  onSearch: (() => void) | undefined;
};

function BrowserTabSurface({
  runtime, state, tabs, editing, findShown, privateTab, thinSearch, toolbarVisit, privateNotice, safariCopilotAvailable, refusal, recentSites, unavailable, shownAddress, nativeError, onRetry, onClearRefusal, onSubmit, onSearch,
}: BrowserTabSurfaceProps) {
  return (
    <div inert={tabs.layer !== "Uncovered"} data-alpha-subview={toolbarVisit} className="relative flex min-h-0 flex-1 flex-col overflow-y-auto">
      {state.phase === "Blank"
        ? <>
            <BrowserNewTab
              private={privateTab}
              thinSearch={thinSearch}
              privateNotice={privateNotice}
              compact={!privateTab && safariCopilotAvailable}
              refusal={state.refused && !editing && refusal?.from === "NewTab" ? refusal.message : undefined}
              recent={recentSites}
              onOpen={onSubmit}
              queryRef={toolbarVisit === undefined ? undefined : (draft, change) => browserDraftRef(draft, (text) => ({ text }), change)}
              onQueryChange={onClearRefusal}
              onSubmit={onSubmit}
              onSearch={onSearch}
            />
            {!privateTab && <SafariCopilotPanel runtime={runtime} />}
          </>
        : unavailable ? (
            <BrowserErrorOverlay title="Page unavailable" message="This page could not be opened right now." url={shownAddress} onRetry={onRetry} />
          )
        : <>
            <BrowserPagePlace key={findShown ? "finding" : "page"} runtime={runtime} />
            {state.phase === "Failed" && (
              <BrowserErrorOverlay overlay title="Page unavailable" message={nativeError || "This page could not be loaded right now."} url={shownAddress} onRetry={onRetry} />
            )}
          </>}
    </div>
  );
}

function OpenTab({ runtime, alpha, tabs, page, state, can, send }: OpenTabProps) {
  const standalone = use(StandaloneView) === "Browser";
  const browser = useMachine(runtime);
  const library = useLibrary(runtime);
  const share = useShare(runtime);
  const reader = useReader(runtime);
  const pages = runtime.runSync(Pages);
  const libraryRows = runtime.runSync(LibraryRows);
  const pagesRevision = useSyncExternalStore(pages.subscribe, pages.version, pages.version);
  const bookmarks = useSyncExternalStore(libraryRows.subscribe, libraryRows.snapshot, libraryRows.snapshot);
  const [draft, setDraft] = useState<AddressDraft>({ text: "", revision: 0, page: undefined });
  const [refusal, setRefusal] = useState<{ readonly from: "Address" | "NewTab"; readonly message: string }>();
  const replaceDraft = (current: AddressDraft, text: string) => ({ ...current, text, revision: current.revision + 1 });
  const changeDraft = (next: (current: AddressDraft) => AddressDraft) => { setDraft(next); setRefusal(undefined); };
  const typeAddress = (text: string) => changeDraft((current) => replaceDraft(current, text));
  const bindDraft = browserDraftRef(draft, (text) => replaceDraft(draft, text),
    (next) => changeDraft((current) => current === draft ? next : current));
  const { review, support } = runtime.runSync(PageReading);
  const readingSupport = useSyncExternalStore(support.subscribe, support.snapshot, support.snapshot);
  const tab = tabs.selected;
  const finding = runtime.runSync(pages.sought(tab));
  const findShown = state.finding && tabs.layer === "Uncovered";
  const tabHost = runtime.runSync(TabHost);
  const nativePage = tabHost.web === undefined ? tabHost.session.info(idOf(tab)) : undefined;
  const shown = nativePage ?? tabHost.web?.info(idOf(tab));
  const unavailable = state.phase === "Failed" && !tabs.native.includes(tab) && shown === undefined;
  const shownAddress = unavailable ? Option.getOrUndefined(runtime.runSync(pages.aimed(tab))) : shown?.url;
  const { host, path } = addressParts(shownAddress);
  const editing = tabs.layer === "Address";
  const native = Option.isSome(tabHost.plugin);
  const hasLibrary = native || tabHost.web !== undefined;
  // spec/app/browser/share.md, "Only an unreachable HTTPS address makes a failed page leave, and only from a normal tab": the offer is drawn under the bar, never near Ask Alpha; a failed page has no secure mark, so only a stranded page is offered here.
  const elsewhere = { type: "openExternally", kind: state.kind, secure: false } as const;
  const offerElsewhere = state.phase === "Failed" && share.can(elsewhere);
  // spec/app/browser/shared.md, "Story: Tell normal tabs from private tabs"
  const privateTab = state.kind === "Private";
  const readSuggestions = () => hasLibrary ? loadLibrary(runtime) : undefined;
  const cover = (layer: State["layer"]) => (browser.can({ type: "cover", layer }) ? () => void browser.send({ type: "cover", layer }) : undefined);
  const uncover = () => { if (browser.can({ type: "uncover" })) void browser.send({ type: "uncover" }); };
  const leading = <AppBack alpha={alpha} standaloneHide />;
  const submit = (text: string, from: "Address" | "NewTab" = "Address") => {
    const input = inputOf(text);
    if (!can({ type: "submit", i: input })) return;
    const outcome = verdict(input);
    if (outcome === "Refuse") {
      setRefusal({
        from,
        message: input.tooLong ? "Address too long" : input.userInfo ? "Remove the username or password from this address." : "Enter a valid URL",
      });
      void send({ type: "submit", i: input });
      return;
    }
    setRefusal(undefined);
    void runtime.runPromise(pages.aim(tab, addressOf(text, outcome === "Search")))
      .then(() => send({ type: "submit", i: input }))
      .then(() => { if (browser.can({ type: "uncover" })) return browser.send({ type: "uncover" }); });
  };
  const tell = (event: Parameters<typeof browser.send>[0]) => (browser.can(event) ? () => void browser.send(event) : undefined);
  const openLibrary = () => {
    if (!browser.can({ type: "cover", layer: "Library" })) return;
    void browser.send({ type: "cover", layer: "Library" }).then(() => loadLibrary(runtime));
  };
  const others = tabs.open.filter((one) => one !== tab);
  const opening = (kind: Kind) => (canOpenTab(tabs, kind) ? () => {
    void browser.send({ type: "openTab", kind }).then(readSuggestions);
  } : undefined);
  const binding = tabs.layer === "Menu" && state.phase === "Shown"
    ? tabHost.web === undefined ? tabHost.session.pageBinding(idOf(tab)) : tabHost.web.current(idOf(tab), state.load)
    : undefined;
  const canShare = share.can({ type: "openPanel", ready: binding !== undefined });
  const reviewed = share.state?.handoff.showing
    ? runtime.runSync(Effect.map(SharePages, ({ external }) => external.page))
    : undefined;
  const booked = binding !== undefined && bookmarks.some((entry) => entry.url === binding.url);
  const canBookmark = library.can(booked ? { type: "unmark" } : { type: "mark", secure: state.secure, userInfo: false });
  const chooseBookmark = () => {
    if (!binding) {
      if (library.can({ type: "mark", secure: false, userInfo: false })) void library.send({ type: "mark", secure: false, userInfo: false });
      return;
    }
    void runtime.runPromise(markPage(binding, !booked)).then((sent) => { if (sent && browser.can({ type: "uncover" })) void browser.send({ type: "uncover" }); });
  };
  const menu = () => void browser.send({ type: "cover", layer: "Menu" }).then(() => {
    if (hasLibrary && (tabHost.web !== undefined || library.state?.read.status !== "Loaded")) void loadLibrary(runtime);
  });
  const libraryNotice = ({ NotSecure: "HTTPS only", Full: "Bookmarks full", Failed: "Couldn't update bookmark", HistoryFailed: "Couldn't update history" } as Record<string, string>)[library.state?.notice ?? ""];
  const readingPage = review.held;
  const readingNotice = readingPage?.purpose === "Aloud" ? undefined : reader.state?.phase === "Blocked" ? SENSITIVE_READING_MESSAGE : reader.state?.phase === "Unavailable"
    ? readingPage === undefined && reader.state.purpose === "Ask" ? "HTTPS page required" : "Page reading unavailable" : undefined;
  const seek = (text: string) => {
    const change = { type: "typeFind", empty: text === "" } as const;
    if (!can(change)) return;
    runtime.runSync(pages.seek(tab, text));
    void send(change);
  };
  const closeFind = () => {
    if (!can({ type: "closeFind" })) return;
    runtime.runSync(pages.seek(tab, ""));
    void send({ type: "closeFind" });
  };
  const ownerFindStep = (forward: boolean) => {
    runtime.runSync(pages.notify());
    void send({ type: "findNext", forward });
  };
  const findStatus = finding === "" ? "" : state.find.status === "Loading" ? "Searching…" : state.matches > 0 ? `${state.position} of ${state.matches}` : "No matches";
  const safariCopilotAvailable = runtime.runSync(SafariExtension).present;
  const privateNotice = tabHost.web === undefined ? undefined : "Not saved in history";
  const fullOverlay = tabs.layer === "Library" || tabs.layer === "Switcher";
  const screenWithheld = privateTab || (shownAddress !== undefined && sensitiveReadingUrl(shownAddress));
  const thin = useBrowserThinBindings({
    runtime, tabs, page, state, browserCan: browser.can, libraryState: library.state, shareState: share.state, pages, pagesRevision, tabHost, review, reviewed,
    native, hasLibrary, standalone, editing, findShown, finding, screenWithheld, shownAddress, nativePage, draft, changeDraft: typeAddress, seek,
  });
  const {
    browserRootRef, thinBlank, thinSearch, blankEdit, surface, addressTarget, findPage, addressPage, loadedLayer, menuInFront, loadedVisit, currentSurface,
    bindMenuDestination, bindBlankEdit, bindAddressDestination, bindAddressField, bindAddressClear, bindNewTab,
    bindFindField, bindFindClose, findSteps, bindFindStep,
  } = thin;
  const currentRetained = native && tabHost.web === undefined && (tabs.layer === "Switcher" || tabs.layer === "Uncovered") && !screenWithheld
    && tabs.hydrated && tabs.erasing === "Kept" && share.state?.handoff.showing !== true && reviewed === undefined && review.held === undefined
    ? retainedBrowserTab({ runtime, pages, tabHost }, tabs, tab) : undefined;
  const retainedLayer = currentRetained && (tabs.layer === "Switcher" ? "browser-switcher" : currentRetained.layer);
  const retainedVisit = currentRetained === undefined ? undefined : retainedTabMark(currentRetained);
  const toolbarVisit = standalone ? undefined : JSON.stringify([
    "browser-toolbar", tab, tabs.restore.ticket, state.load, state.phase, tabs.layer,
    nativePage?.navigation, nativePage && tabHost.session.revision(idOf(tab)),
  ]);
  const retainedSource = currentRetained === undefined || tabs.layer !== "Switcher" ? undefined
    : { runtime, tabs, pages, tabHost, review, standalone, current: currentRetained };
  const recentSites = state.phase === "Blank" ? speedDialSites(privateTab, bookmarks, runtime.runSync(pages.history())) : [];
  const retryFailedPage = state.phase === "Failed" && can({ type: "reload" }) ? () => void send({ type: "reload" }) : undefined;
  const pickTab = (one: number) => tell(one === tab ? { type: "uncover" } : { type: "pick", tab: one })?.();
  const cards = buildBrowserTabCards(tabs, tab, tabHost, retainedSource, pickTab);
  const edit = () => { setRefusal(undefined); setDraft((current) => ({ text: shownAddress ?? "", revision: current.revision + 1, page: addressTarget })); void browser.send({ type: "cover", layer: "Address" }).then(readSuggestions); };
  const offered: BrowserMenuItem[] = [];
  if (native || can({ type: "reload" })) offered.push({ label: "Reload", name: "Reload page", icon: <RotateCw />, onSelect: () => { void browser.send({ type: "uncover" }).then(() => can({ type: "reload" }) ? send({ type: "reload" }) : undefined); } });
  if (canOpenTab(tabs, "Normal")) offered.push({ label: "New tab", icon: <Plus />, onSelect: () => opening("Normal")?.(),
    thin: menuInFront ? { layer: "browser-address", ref: bindNewTab } : undefined });
  if (canOpenTab(tabs, "Private")) offered.push({ label: "Private tab", name: "New private tab", icon: <PrivateMark aria-hidden className="size-5" />, onSelect: () => opening("Private")?.() });
  if (hasLibrary) offered.push({ label: booked ? "Bookmarked" : "Bookmark", icon: <Star fill={booked ? "currentColor" : "none"} />, disabled: !canBookmark, onSelect: chooseBookmark }, { label: "Library", name: "Library, bookmarks and history", icon: <Clock />, onSelect: openLibrary, thin: menuInFront ? { layer: "browser-library", ref: bindMenuDestination("Library") } : undefined });
  if (native) offered.push({ label: "Find in page", icon: <Search />, onSelect: () => void runtime.runPromise(openFindFromMenu(tab)), thin: menuInFront && surface?.returnTo === "browser-page" ? { layer: "browser-find", ref: bindMenuDestination("Find") } : undefined });
  if (canShare && (native || binding !== undefined)) offered.push(native ? { label: "Share", icon: <Share2 />, onSelect: () => void runtime.runPromise(offerShare("System", binding)) } : { label: "Copy link", icon: <Link />, onSelect: () => void runtime.runPromise(offerShare("Copy", binding)) });
  offered.push({ label: "Passwords", name: "Password manager", icon: <Lock />, onSelect: () => void runtime.runPromise(openPasswords) });
  // spec/app/browser/reading.md, "Story: Hear the page read aloud"
  if (native && binding !== undefined && state.secure) offered.push(readingSupport === "unavailable"
    ? { label: "Read aloud", name: "Page reading unavailable", icon: <AudioLines />, reason: "This Android System WebView cannot read a page privately." }
    : { label: "Read aloud", icon: <AudioLines />, onSelect: () => void runtime.runPromise(reviewPage(tab, "OnPhone")) });
  if (!privateTab && (native || binding !== undefined)) offered.push({ label: "Ask", name: "Ask about page", icon: <Mark aria-hidden className="size-5" />, onSelect: () => void runtime.runPromise(askAboutPage(tab)) });
  return (
    <div ref={browserRootRef} data-screen-withheld-view={screenWithheld ? "" : undefined}
      data-alpha-suite-layer={thinSearch ? "browser-blank" : loadedLayer ?? retainedLayer}
      data-alpha-suite-describe={loadedLayer === "browser-loading" ? "" : undefined}
      data-alpha-suite-ready={surface?.visit ?? loadedVisit ?? retainedVisit} className="flex min-h-0 flex-1 flex-col pt-[var(--alpha-safe-top)] in-data-[alpha-launcher]:pt-[max(0px,calc(var(--alpha-safe-top)-2.75rem))]">
    <div className="relative flex min-h-0 flex-1 flex-col">
      <div inert={fullOverlay} aria-hidden={fullOverlay || undefined} data-alpha-subview={toolbarVisit} className="shrink-0">
        {editing
          ? <BrowserAddressBar leading={leading} value={draft.text} draftRef={standalone ? undefined : bindDraft}
              thinAddress={thinBlank ? { returnTo: "browser-blank", tab, revision: draft.revision, clearRef: bindAddressClear }
                : addressPage !== undefined && loadedVisit !== undefined ? {
                    returnTo: "failure" in addressPage ? "browser-failed" : "browser-page", visit: loadedVisit, revision: draft.revision, fieldRef: bindAddressField, clearRef: bindAddressClear,
                    cancelRef: (element) => bindAddressDestination(element, addressPage, "Address"),
                  } : undefined}
              onValueChange={typeAddress} onSubmit={() => submit(draft.text, "Address")} onCancel={() => { setRefusal(undefined); uncover(); }} />
          : <BrowserBar
              leading={leading}
              host={host}
              path={path}
              hint={addressHint(state)}
              secure={showsTheLock(state, native)}
              private={privateTab}
              tabs={tabs.open.length}
              onEdit={browser.can({ type: "cover", layer: "Address" }) ? edit : undefined}
              thinEdit={blankEdit ? { layer: "browser-address", ref: bindBlankEdit }
                : addressTarget !== undefined && (loadedLayer === "browser-page" || loadedLayer === "browser-failed") && loadedVisit !== undefined
                  ? { layer: "browser-loaded-address", visit: loadedVisit, ref: (element) => bindAddressDestination(element, addressTarget, "Uncovered") } : undefined}
              onStop={can({ type: "stop" }) ? () => void send({ type: "stop" }) : undefined}
              onBack={can({ type: "goBack" }) ? () => void send({ type: "goBack" }) : undefined}
              onForward={can({ type: "goForward" }) ? () => void send({ type: "goForward" }) : undefined}
              onTabs={cover("Switcher")}
              thinTabs={thinSearch}
              thinTabsVisit={loadedLayer === "browser-page" ? loadedVisit : undefined}
              thinMenu={surface && tabs.layer === "Uncovered" ? bindMenuDestination("Menu") : undefined}
              onMenu={tabs.layer === "Menu" ? uncover : browser.can({ type: "cover", layer: "Menu" }) ? menu : undefined}
            />}
        {state.phase === "Loading" && <BrowserProgressBar progress={nativePage?.progress} />}
        {offerElsewhere && (
          <div className="flex shrink-0 justify-center px-4 py-2">
            <Button variant="outline" consequence="outward" onClick={() => void share.send(elsewhere)}>Open in browser<ExternalLink aria-hidden className="size-4" /></Button>
          </div>
        )}
        {native && !privateTab && state.phase === "Shown" && state.secure && tabs.layer === "Uncovered" && tabs.erasing === "Kept"
          && <BrowserAutofillPill runtime={runtime} tab={tab} />}
      </div>
      <BrowserTabSurface
        runtime={runtime} state={state} tabs={tabs} editing={editing} findShown={findShown} privateTab={privateTab}
        thinSearch={thinSearch} toolbarVisit={toolbarVisit} privateNotice={privateNotice} safariCopilotAvailable={safariCopilotAvailable}
        refusal={refusal} recentSites={recentSites} unavailable={unavailable} shownAddress={shownAddress}
        nativeError={nativePage?.error} onRetry={retryFailedPage} onClearRefusal={() => setRefusal(undefined)}
        onSubmit={(query) => submit(query, "NewTab")} onSearch={browser.can({ type: "cover", layer: "Address" }) ? edit : undefined}
      />
      <div aria-hidden className="pointer-events-none absolute inset-x-0 bottom-0 z-10 h-32.5 bg-linear-to-b from-transparent to-background to-70%" />
      {editing && <AddressChoices runtime={runtime} query={draft.text} privateTab={privateTab} privateNotice={privateNotice} refusal={state.refused && refusal?.from === "Address" ? refusal.message : undefined} onOpen={submit} />}
      {findShown && (
        <BrowserFindBar value={finding} onValueChange={seek} status={findStatus}
          thin={findPage === undefined ? undefined : {
            revision: pagesRevision, fieldRef: bindFindField, closeRef: bindFindClose,
            ...(findSteps ? { previousRef: (button) => bindFindStep(button, false), nextRef: (button) => bindFindStep(button, true) } : {}),
          }}
          onPrevious={can({ type: "findNext", forward: false }) ? () => ownerFindStep(false) : undefined}
          onNext={can({ type: "findNext", forward: true }) ? () => ownerFindStep(true) : undefined}
          onClose={closeFind} />
      )}
      {tabs.layer === "Menu" && <BrowserMenu items={offered} onClose={uncover}
        thinClose={menuInFront && surface ? { returnTo: surface.returnTo, ref: bindMenuDestination("Uncovered") } : undefined} />}
      {tabs.layer === "Library" && <Library runtime={runtime} onBack={uncover} onOpen={submit} onResetData={tell({ type: "askErase" })}
        askHistoryRange={!standalone && !screenWithheld}
        thin={loadedLayer === "browser-library" && surface ? {
          returnTo: surface.returnTo, visit: surface.visit, backRef: bindMenuDestination("Uncovered"),
          current: (root) => currentSurface(root, "Library") !== undefined,
        } : undefined} />}
      {libraryNotice && <p role="status" className="pointer-events-none absolute top-16 right-4 left-4 z-toast rounded-full bg-card px-5 py-3 text-center text-base shadow-menu">{libraryNotice}</p>}
      {readingNotice && <p role="status" className="pointer-events-none absolute top-16 right-4 left-4 z-toast rounded-full bg-card px-5 py-3 text-center text-base shadow-menu">{readingNotice}</p>}
      {tabs.layer === "Switcher" && (
        <BrowserTabs
          leading={<Button variant="ghost" size="icon" aria-label="Back to page"
            data-alpha-suite-control={thinBlank ? "browser-blank" : loadedLayer === "browser-switcher" ? "browser-page" : undefined}
            data-alpha-suite-ready={loadedVisit} disabled={!browser.can({ type: "uncover" })} onClick={uncover}><ChevronLeft /></Button>}
          tabs={cards}
          thinTabs={thinBlank && retainedSource === undefined}
          thinNew={surface === undefined ? undefined : bindNewTab}
          onPick={pickTab}
          onClose={(one) => tell({ type: "closeTab", tab: one, instead: one === tab ? (others.at(-1) ?? one) : tab })?.()}
          onNew={opening("Normal")}
          onNewPrivate={opening("Private")}
        />
      )}
      <PrivatePageReview runtime={runtime} reviewed={reviewed} />
      <AgentPageCard runtime={runtime} />
      <BrowserReadingSheet runtime={runtime} />
      <BrowserReview open={tabs.erasing === "Asked"} screen="asks" title="Clear browsing data?" confirmLabel="Clear data" destructive
        onConfirm={() => { if (canConfirmErase(tabs)) void browser.send({ type: "confirmErase" }); }}
        onCancel={() => { if (canCancelErase(tabs)) void browser.send({ type: "cancelErase" }); }}>
        {native ? "History, cookies, and tabs" : "History and tabs"}
      </BrowserReview>
    </div>
    </div>
  );
}

function BrowserAutofillPill({ runtime, tab }: Pick<BrowserProps, "runtime"> & { tab: number }) {
  const { state, can, send } = useAutofill(runtime);
  if (state === undefined || state.tab !== tab) return null;
  const offer = offerOf(state);
  if (offer.tag !== "OfferLogin") return null;
  const dismiss = { type: "dismissOffer", ticket: state.ticket } as const;
  return (
    <div data-screen-withheld="" className="flex shrink-0 items-center justify-center gap-2 px-4 py-1.5">
      <Button variant="outline" size="sm" onClick={() => void runtime.runPromise(openSavedLogin(state.ticket))}>
        <Lock aria-hidden className="size-3.5" />Fill {offer.host} login
      </Button>
      {can(dismiss) && (
        <Button variant="ghost" size="sm" aria-label="Dismiss login autofill"
          data-story='spec/app/browser/autofill.md, "Story: Offer saved login autofill on a committed HTTPS site"'
          data-quint="dismissOffer" onClick={() => void send(dismiss)}>
          Dismiss
        </Button>
      )}
    </div>
  );
}

function PrivatePageReview({ runtime, reviewed }: Pick<BrowserProps, "runtime"> & {
  reviewed: Effect.Success<typeof SharePages>["external"]["page"];
}) {
  const nativeReview = reviewed !== undefined && !("load" in reviewed) ? reviewed : undefined;
  const onConfirm = () => void runtime.runPromise(confirmExternal());
  const onCancel = () => void runtime.runPromise(cancelExternal());
  return (
    <>
      <ConfirmDialog open={reviewed !== undefined && "load" in reviewed} title="Open private page?" confirmLabel="Open in browser"
        onConfirm={onConfirm} onCancel={onCancel}>
        The other browser may save {reviewed ? URL.parse(reviewed.url)?.host ?? reviewed.url : "this page"} in its history.
      </ConfirmDialog>
      <BrowserReview open={nativeReview !== undefined} title="Leave private browsing?" confirmLabel="Choose browser"
        onConfirm={onConfirm} onCancel={onCancel}>
        {nativeReview ? `Open ${URL.parse(nativeReview.url)?.hostname ?? nativeReview.url} externally?\n${nativeReview.url}` : undefined}
      </BrowserReview>
    </>
  );
}

function AgentPageCard({ runtime }: Pick<BrowserProps, "runtime">) {
  const held = runtime.runSync(Reviewing);
  const page = useSyncExternalStore((listener) => held.subscribe(listener), () => held.get(), () => held.get());
  const address = addressParts(page?.operation.url);
  return (
    <BrowserReview open={page !== undefined} screen="withheld" title="Open this page?" confirmLabel="Open"
      onConfirm={() => void runtime.runPromise(approve)}
      onCancel={() => void runtime.runPromise(decline)}>
      {address.host}{address.path}
    </BrowserReview>
  );
}

function AddressChoices({ runtime, query, privateTab, privateNotice, refusal, onOpen }: Pick<BrowserProps, "runtime"> & {
  query: string;
  privateTab: boolean;
  privateNotice?: string;
  refusal?: string;
  onOpen: (url: string) => void;
}) {
  const { state } = useLibrary(runtime);
  const pages = runtime.runSync(Pages);
  const rows = runtime.runSync(LibraryRows);
  useSyncExternalStore(pages.subscribe, pages.version, pages.version);
  const storedBookmarks = useSyncExternalStore(rows.subscribe, rows.snapshot, rows.snapshot);
  const bookmarks = state === undefined ? [] : storedBookmarks;
  const history = privateTab ? [] : runtime.runSync(pages.history()).map(({ url }) => url);
  const saved = new Set(bookmarks.map(({ url }) => url));
  const seeking = query.trim().toLocaleLowerCase();
  const choices = [...new Set([...saved, ...history])].filter((url) => url.toLocaleLowerCase().includes(seeking)).slice(0, 8)
    .flatMap((url): BrowserAddressChoice[] => {
      const address = URL.parse(url);
      if (!address) return [];
      return [{ url, kind: saved.has(url) ? "bookmark" : "history", title: address.hostname, detail: address.pathname + address.search + address.hash }];
    });
  return <BrowserAddressChoices choices={choices} privateTab={privateTab} privateNotice={privateNotice} refusal={refusal} onOpen={onOpen} />;
}

const minute = 60_000;

/** The time ranges history clears over, the shortest first. */
const historyRanges = [
  { id: "15-minutes", label: "Last 15 minutes", duration: 15 * minute },
  { id: "hour", label: "Last hour", duration: 60 * minute },
  { id: "day", label: "Last day", duration: 24 * 60 * minute },
  { id: "week", label: "Last week", duration: 7 * 24 * 60 * minute },
  { id: "year", label: "Last year", duration: 365 * 24 * 60 * minute },
  { id: "all", label: "All time", duration: undefined },
] as const;

type HistoryRange = typeof historyRanges[number];

type LibraryVisit = Pick<NonNullable<BrowserLibraryProps["thin"]>, "returnTo" | "visit" | "backRef"> & {
  readonly current: (root: HTMLElement) => boolean;
};
type LibraryRetry = { readonly source: (state: LibraryState) => boolean; accepted: boolean };
const retryRead = { type: "askRead" } as const;
const shownLibraryRead = ({ ticket, status }: LibraryState["read"]) => JSON.stringify([ticket, status]);

function Library({ runtime, onBack, onOpen, onResetData, askHistoryRange, thin }: Pick<BrowserProps, "runtime"> & {
  askHistoryRange: boolean;
  onBack: () => void; onOpen: (url: string) => void; onResetData?: () => void; thin?: LibraryVisit;
}) {
  const { state, can, send } = useLibrary(runtime);
  const [clearing, setClearing] = useState<HistoryRange>(historyRanges[0]);
  const pages = runtime.runSync(Pages);
  const rows = runtime.runSync(LibraryRows);
  useSyncExternalStore(pages.subscribe, pages.version, pages.version);
  const bookmarks = useSyncExternalStore(rows.subscribe, rows.snapshot, rows.snapshot);
  const history = runtime.runSync(pages.history());
  const titles = new Map(bookmarks.map((entry) => [entry.url, entry.title]));
  const reviewing = state?.confirming === true;
  let pendingRetry: LibraryRetry | undefined;
  const canRetry = can(retryRead);
  const failedRead = canRetry && state?.read.status === "Failed" && !state.damaged ? state : undefined;
  const retryRef = (button: HTMLButtonElement | null) => {
    if (button === null || thin === undefined || failedRead === undefined) return undefined;
    const before = failedRead.read;
    const nextTicket = askRead(failedRead).state.read.ticket;
    const current = () => runtime.runSync(Effect.flatMap(LibraryMachine, (machine) => machine.get()));
    return suiteScreenDestination(button, () => {
      const root = button.closest<HTMLElement>("[data-alpha-suite-layer='browser-library']");
      const pane = button.closest<HTMLElement>("[data-browser-library-read]");
      if (root === null || pane === null) return undefined;
      const shown = (read: LibraryState["read"]) => root.contains(pane) && pane.getClientRects().length > 0
        && thin.current(root) && pane.dataset.browserLibraryRead === shownLibraryRead(read);
      const source = (model: LibraryState) => model.read.ticket === before.ticket && model.read.status === "Failed"
        && !model.damaged && !model.confirming && shown(before);
      if (!source(current())) return undefined;
      const retry = { source, accepted: false };
      pendingRetry = retry;
      return (anchor) => {
        if (anchor !== root || !retry.accepted) return false;
        const result = current();
        return result.read.ticket === nextTicket && !result.confirming
          && (result.read.status === "Loaded" || result.read.status === "Failed") && shown(result.read);
      };
    }, JSON.stringify([thin.visit, before.ticket]));
  };
  const retry = () => {
    const pending = pendingRetry;
    pendingRetry = undefined;
    void runtime.runPromiseExit(Effect.flatMap(LibraryMachine, (machine) => machine.send(retryRead, pending?.source))).then((exit) => {
      if (pending !== undefined && Exit.isSuccess(exit)) pending.accepted = true;
    });
  };
  // spec/app/browser/library.md, "Clearing history asks first, and can be cancelled"
  const clearHistory = Effect.gen(function* () {
    const since = clearing.duration === undefined ? undefined : (yield* (yield* Time).now()) - clearing.duration;
    const sent = yield* editHistory(since === undefined ? "all" : { since });
    if (!sent) yield* cancelHistory();
  });
  return <>
    <BrowserLibrary section={state?.section ?? "Bookmarks"}
      onSection={(section) => { if (can({ type: "showSection", section })) void send({ type: "showSection", section }); }}
      bookmarks={bookmarks} history={history.map(({ url, title }) => ({ url, title: title ?? titles.get(url) }))}
      loading={state === undefined || state.read.status === "Loading" || state.read.status === "Idle"}
      failed={state?.read.status === "Failed"} onBack={onBack} onOpen={onOpen} onDownloads={() => void runtime.runPromise(openDownloads)}
      thin={thin === undefined ? undefined : {
        returnTo: thin.returnTo, backRef: thin.backRef, visit: thin.visit, read: state === undefined ? undefined : shownLibraryRead(state.read),
        retry: failedRead === undefined ? undefined : { ref: retryRef, visit: thin.visit },
      }}
      onRemoveBookmark={can({ type: "unmark" }) ? (entry) => void runtime.runPromise(setMark(entry, false)) : undefined}
      onRemoveHistory={can({ type: "removeVisit" }) || reviewing ? ({ url }) => {
        if (!can({ type: "removeVisit" })) return;
        const exact = history.find((row) => row.url === url);
        if (exact) void runtime.runPromise(editHistory(exact.stamp));
      } : undefined}
      historyRanges={historyRanges} askHistoryRange={askHistoryRange}
      onClearHistory={can({ type: "askClear" }) || reviewing ? (id) => {
        if (!can({ type: "askClear" })) return;
        setClearing(historyRanges.find((range) => range.id === id) ?? historyRanges[0]);
        void send({ type: "askClear" });
      } : undefined}
      onResetData={onResetData}
      onRetry={canRetry ? retry : undefined} />
    <BrowserReview open={reviewing} screen="asks" title="Clear history?" confirmLabel="Clear history" destructive
      onConfirm={() => void runtime.runPromise(clearHistory)}
      onCancel={() => { if (can({ type: "cancelClear" })) void send({ type: "cancelClear" }); }}>
      {clearing.duration === undefined ? "All browsing history" : clearing.label}
    </BrowserReview>
  </>;
}
