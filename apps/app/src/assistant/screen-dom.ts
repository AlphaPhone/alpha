// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
import type { ScreenControl, ScreenDescription } from "@elizaos/agent";
import { closedChoice, prepareNamedChoice } from "@repo/ui";

/** A control the view in front draws, with the element a press or fill reaches and whether it lies in the visible part of the screen. */
export interface SeenControl {
  readonly control: ScreenControl;
  readonly element: HTMLElement;
  readonly near: boolean;
  /** The accessible name before two controls with that name were numbered. */
  readonly sharedLabel?: string;
}

/** What the view in front draws: the chosen tab, the layer in front of the view, its first heading, its labeled controls in screen order and its visible text, and whether reading stopped before the end of a very large page. */
export interface SeenScreen {
  readonly root?: Element;
  readonly panel?: { readonly element: Element; readonly visit: number };
  readonly tab?: string;
  readonly layer?: string;
  readonly panelTitle?: string;
  readonly heading?: string;
  readonly controls: readonly SeenControl[];
  readonly text: string;
  readonly partial?: true;
}

export const walletSectionsLayer = "wallet-sections";
export const walletPassDraftLayer = "wallet-add-pass";
export const walletPassDetailLayer = "wallet-pass-detail";
export const walletReceiveLayer = "wallet-receive";
export const walletTransferDraftLayer = "wallet-transfer-draft";
export const walletPassDraftFields = ["Pass title", "Issuer", "Subtitle"] as const;
export const walletManualPassKinds = [
  ["BoardingPass", "Boarding pass"],
  ["EventTicket", "Event ticket"],
  ["LoyaltyCard", "Loyalty card"],
  ["MembershipCard", "Membership"],
  ["TransitPass", "Transit pass"],
] as const;
export const mapsCreditsLayer = "maps-credits";
export const workflowsClockLayer = "workflows-clock-alarms";
const workflowRepeatDay = /^Repeat on (?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)$/u;

export function workflowRepeatValue(view: string, layer: string, { role, label, value, disabled, consequence }: ScreenControl): "on" | "off" | undefined {
  return view === "workflows" && layer === workflowsClockLayer && role === "toggle" && workflowRepeatDay.test(label)
    && !disabled && consequence === undefined && (value === "on" || value === "off") ? value : undefined;
}

const contactsCardLayer = "contacts-detail";
const walletTabLabels = ["Crypto", "Passes & Cards"] as const;
const walletCloseSheets = new Map([
  [walletPassDetailLayer, { label: "Close pass", text: "Pass details" }],
  [walletReceiveLayer, { label: "Close receive", text: "Receive" }],
  [walletTransferDraftLayer, { label: "Close transfer draft", text: "Send" }],
]);
const withheldViews: ReadonlySet<string> = new Set(["passwords", "wallet", "approvals"]);
const withheldView = "[data-screen-withheld-view],[data-alpha-sensitive='true']";
const withheld = `[data-screen-withheld],${withheldView},[data-alpha-review],[data-alpha-review-send]`;
const beside = "[data-alpha-assistant-host],[data-alpha-top-alerts]";
const outside = `${beside},${withheld}`;
const away = "[inert]:not([data-screen-shown]),[aria-hidden='true'],[hidden]";
const coveredPage = "[data-alpha-shell-page][data-screen-lowers]";
const unseen = `${outside},${away},script,style,template,noscript,iframe,svg,canvas,video,audio,object,embed`;
const driveCover = "[data-alpha-drive] [data-alpha-covers-assistant]";
const layers = `[role='dialog'],[role='alertdialog'],[role='menu'],[role='listbox'],${driveCover}`;
const blocks = new Set(["ADDRESS", "ARTICLE", "ASIDE", "BLOCKQUOTE", "BR", "DD", "DIV", "DL", "DT", "FIELDSET", "FIGCAPTION", "FIGURE", "FOOTER", "FORM", "H1", "H2", "H3", "H4", "H5", "H6", "HEADER", "HR", "LI", "MAIN", "NAV", "OL", "P", "PRE", "SECTION", "TABLE", "TD", "TH", "TR", "UL", "LABEL"]);
const textInputs = new Set(["", "text", "search", "email", "url", "tel"]);
const typed = new Set([...textInputs, "number", "date", "time", "datetime-local", "month", "week"]);
const pressed = new Set(["button", "submit", "reset", "image"]);
const secretFill = /(?:^|\s)(?:(?:current-|new-)?password|one-time-code|cc-[^\s]+)(?:\s|$)/i;
const outwardWords = /^(?:send|resend|call|video call|dial|answer|accept|join|pay|buy|purchase|order|post|publish|share|forward|transfer|approve|allow|grant|authorize|submit|place call|reply all|invite|subscribe|upgrade|check ?out|open in (?:browser|another browser|external)|choose browser|leave private|unlock|reveal|copy password|export|redeem|add funds|manage billing|billing portal|finish payment|continue to stripe|verify code|confirm (?:send|call|pay|purchase|order|transfer|submit|sign in|second factor))\b|\b(?:send|call|pay|purchase|transfer)\b/i;
const destructiveWords = /^(?:delete|remove|erase|wipe|clear|empty|trash|move to trash|discard|uninstall|sign out|log out|disconnect|revoke|reset|factory reset|block|unsend|unsubscribe|deny|decline|end call|hang up|cancel (?:subscription|plan)|forget|permanently delete|(?:confirm|yes,?) (?:delete|remove|sign out|clear|reset|erase|revoke|disconnect))\b|\b(?:delete|erase|wipe|factory reset|sign out|log out)\b/i;
const headings = "h1,h2,h3,[role='heading']";
const groups = "form,fieldset,[role='group'],[role='row'],[role='listitem'],li,article,section,[role='dialog'],[role='alertdialog']";
const rows = "li,[role='row'],[role='listitem']";
const leaves = new Set(["INPUT", "TEXTAREA", "SELECT"]);
const textEditor = "[contenteditable]:not([contenteditable='false']),[role='textbox'],[role='searchbox'],[role='combobox'],[role='spinbutton']";
const labelUnits = 120;
const valueUnits = 200;
const textUnits = 2000;
const controlsMost = 80;
const screenBytes = 8192;
const elementsMost = 6000;
const besideMost = 6;
type VisitScope = "layer" | "mount";
const layerVisits = new WeakMap<Element, (scope: VisitScope) => number>();

/** The lifetime of a portal layer, including close and reopen that reuse its node. @throws {never} */
export function layerVisit(root: Element, scope: VisitScope = "layer"): number | undefined {
  if (root.getAttribute("data-state") === "closed" || root.hasAttribute("hidden")) return undefined;
  const earlier = layerVisits.get(root);
  if (earlier !== undefined) return earlier(scope);
  const Observer = root.ownerDocument.defaultView?.MutationObserver;
  if (Observer === undefined) return undefined;
  const visits = { layer: 0, mount: 0 };
  const record = (changes: MutationRecord[]) => {
    visits.layer += changes.length;
    for (const change of changes) if (change.attributeName !== "data-alpha-suite-layer") visits.mount++;
  };
  const observer = new Observer(record);
  const attributeFilter = ["data-state", "hidden", "data-alpha-suite-layer", "data-screen-observe-only"];
  if (root.hasAttribute("data-alpha-subview")) attributeFilter.push("data-alpha-subview", "inert", "aria-hidden");
  observer.observe(root, { attributes: true, attributeFilter });
  const current = (which: VisitScope) => { record(observer.takeRecords()); return visits[which]; };
  layerVisits.set(root, current);
  return current(scope);
}

/** The document Alpha draws in, or nothing where there is none. @throws {never} */
export function frontDocument(): Document | undefined {
  return typeof document === "undefined" ? undefined : document;
}

/** The mounted, visible subviews inside a screen root and the visits in which they were shown. @throws {never} */
export function screenSubviews(root: Element): ReadonlyMap<Element, number | undefined> {
  return new Map([...root.querySelectorAll("[data-alpha-subview]")]
    .filter((element) => element.closest(`${unseen},[data-secret]`) === null && rendered(element, "mounted"))
    .map((element) => [element, layerVisit(element)]));
}

/** A viewfinder setting the Camera itself assigned to its visible control. @throws {never} */
export function cameraSettingOf(element: HTMLElement): string | null {
  return element.closest("[data-alpha-camera-root]") === null ? null : element.getAttribute("data-alpha-camera-setting");
}
function frontShellPage(doc: Document): Element | undefined {
  return doc.querySelector("[data-alpha-shell-page]") ?? undefined;
}

/** Whether the foreground page has marked its visible contents private. @throws {never} */
export function privateScreenMounted(): boolean {
  const doc = frontDocument();
  return doc !== undefined && Boolean(frontShellPage(doc)?.querySelector(withheldView));
}

/** Whether `view` is one Alpha never describes or acts on for the agent. @throws {never} */
export function screenWithheld(view: string): boolean {
  return withheldViews.has(view.toLowerCase());
}

function plain(text: string): string {
  return text.toWellFormed().replace(/[\p{Cc}\u2028\u2029]+/gu, " ").replace(/\s+/g, " ").trim();
}

function cut(text: string, units: number): string {
  return text.length <= units ? text : `${text.slice(0, units - 1).toWellFormed().trimEnd()}…`;
}

function contents(element: Element): boolean {
  return element.ownerDocument.defaultView?.getComputedStyle(element).display === "contents";
}

function entering(element: Element): boolean {
  return element.getAnimations?.().some((motion) => {
    if (motion.playState !== "running" || !(motion.effect instanceof KeyframeEffect)) return false;
    const timing = motion.effect.getTiming();
    if (timing.delay !== 0 || timing.iterations !== 1 || timing.direction !== "normal" || motion.playbackRate <= 0) return false;
    const frames = motion.effect.getKeyframes();
    return frames[0]?.opacity === "0" && frames.at(-1)?.opacity === "1";
  }) ?? false;
}

function rendered(element: Element, scope: "visible" | "mounted" = "visible"): boolean {
  const checkOpacity = scope === "visible";
  if (typeof element.checkVisibility === "function") {
    if (element.checkVisibility({ checkVisibilityCSS: true, checkOpacity })) return true;
    if ((!checkOpacity || !element.checkVisibility({ checkVisibilityCSS: true })) && !contents(element)) return false;
  }
  const view = element.ownerDocument.defaultView;
  for (let at: Element | null = element; at !== null; at = at.parentElement) {
    const style = view?.getComputedStyle(at);
    if (style?.display === "none") return false;
    if (style?.display !== "contents" && (style?.contentVisibility === "hidden" || (checkOpacity && style?.opacity === "0" && !entering(at)))) return false;
    if (at === element && (style?.visibility === "hidden" || style?.visibility === "collapse")) return false;
  }
  return true;
}

function boxed(element: Element): boolean {
  if (typeof element.checkVisibility === "function") return element.checkVisibility() || contents(element);
  return element.ownerDocument.defaultView?.getComputedStyle(element).display !== "none";
}

/** The WebView reports the viewport and the drawn rectangle as independently rounded float32 coordinates. */
function viewportRoundingStep(edge: number): number {
  return 2 ** (Math.floor(Math.log2(Math.abs(edge))) - 23);
}

function inViewport(element: Element, complete = false): boolean {
  const view = element.ownerDocument.defaultView;
  const box = element.getBoundingClientRect();
  if (view === null || (box.width === 0 && box.height === 0)) return !complete;
  const viewport = view.visualViewport;
  let left = viewport?.offsetLeft ?? 0;
  let top = viewport?.offsetTop ?? 0;
  let right = left + (viewport?.width ?? view.innerWidth);
  let bottom = top + (viewport?.height ?? view.innerHeight);
  if (complete) {
    left -= viewportRoundingStep(left);
    top -= viewportRoundingStep(top);
    right += viewportRoundingStep(right);
    bottom += viewportRoundingStep(bottom);
  }
  const port = "[data-screen-scrollport]";
  let scroll = element.closest(port);
  if (complete && scroll) {
    const heading = element.closest("section")?.firstElementChild;
    if (heading?.hasAttribute("data-screen-sticky")) top = Math.max(top, heading.getBoundingClientRect().bottom);
  }
  while (scroll) {
    const clip = scroll.getBoundingClientRect();
    left = Math.max(left, clip.left);
    top = Math.max(top, clip.top);
    right = Math.min(right, clip.right);
    bottom = Math.min(bottom, clip.bottom);
    scroll = scroll.parentElement?.closest(port) ?? null;
  }
  if (right <= left || bottom <= top) return false;
  return complete
    ? box.width > 0 && box.height > 0 && box.top >= top && box.left >= left && box.bottom <= bottom && box.right <= right
    : box.bottom > top && box.right > left && box.top < bottom && box.left < right;
}

/** Whether the entire drawn element fits inside its scrollport and the window. @throws {never} */
export function screenFullyVisible(element: Element): boolean {
  return element.isConnected && rendered(element) && inViewport(element, true);
}

/** The two adjacent positions named by a Files document scanner control. */
export function scanPageMoveOf(label: string): { readonly from: number; readonly to: number } | undefined {
  const words = /^Move page ([1-9][0-9]?) (earlier|later)$/u.exec(label);
  if (words === null) return undefined;
  const from = Number(words[1]);
  const to = from + (words[2] === "earlier" ? -1 : 1);
  return from <= 20 && to >= 1 && to <= 20 ? { from, to } : undefined;
}

/** Whether a mounted image or player has a drawn area in the current view. */
export function screenMediaVisible(media: HTMLImageElement | HTMLVideoElement): boolean {
  const { width, height } = media.getBoundingClientRect();
  return width > 0 && height > 0 && !isScreenTargetProtected(media) && inViewport(media);
}

// spec/app/camera/index.md, "The last capture opens in Photos"
export function cameraCaptureDrawn(root: ParentNode, kind: "Still" | "Clip", uri: string): boolean {
  const selector = kind === "Clip" ? "video" : "[data-alpha-photo-frame] img";
  const media = root.querySelector(`[data-alpha-view="Photos"] [data-alpha-subview="photos-viewer"] ${selector}`);
  if (!(media instanceof HTMLImageElement || media instanceof HTMLVideoElement)
    || !screenMediaVisible(media) || media.getAttribute("src") !== uri || media.currentSrc !== media.src) return false;
  return media instanceof HTMLVideoElement ? media.readyState >= media.HAVE_CURRENT_DATA && media.videoWidth > 0 : media.naturalWidth > 0;
}

function visibleSurface(root: Element) {
  const withheldLabels = new Set<Element>();
  const privateField = (element: Element) => secret(element) || element.closest(outside) !== null;
  for (const label of root.querySelectorAll("label")) {
    if (label.control && privateField(label.control)) withheldLabels.add(label);
  }
  for (const field of root.querySelectorAll("[aria-labelledby]:not([role='tabpanel'])")) {
    if (privateField(field)) {
      for (const id of field.getAttribute("aria-labelledby")?.split(/\s+/) ?? []) {
        const label = root.ownerDocument.getElementById(id);
        if (label && root.contains(label)) withheldLabels.add(label);
      }
    }
  }

  function omitted(element: Element): boolean {
    return withheldLabels.has(element) || secret(element) || element.matches(unseen)
      || (element.hasAttribute("data-screen-fully-visible") && !screenFullyVisible(element));
  }

  function collect(node: Node, source?: "option" | "field"): string {
    if (node.nodeType === 3) return node.nodeValue ?? "";
    if (node.nodeType !== 1) return "";
    const element = node as Element;
    if (omitted(element) || leaves.has(element.tagName) || (source !== "field" && element.matches(textEditor))
      || (source !== "option" && !rendered(element))) return "";
    if (source === "option") {
      const style = element.ownerDocument.defaultView?.getComputedStyle(element);
      if (style?.display === "none" || style?.visibility === "hidden" || style?.visibility === "collapse") return "";
      if (element.hasAttribute("label")) return element.getAttribute("label") ?? "";
    }
    if (element.tagName === "IMG") return element.getAttribute("alt") ?? "";
    const parts = Array.from(element.childNodes, (child) => ({ text: collect(child), joined: child.nodeType === 3 && child.previousSibling?.nodeType === 3 }));
    return parts.map(({ text, joined }, at) => (at === 0 || joined ? text : ` ${text}`)).join("");
  }

  function words(element: Element | null | undefined, source?: "option" | "field"): string {
    if (!element || !root.contains(element)) return "";
    for (let at = element; at !== root && at.parentElement; at = at.parentElement) {
      if (omitted(at.parentElement) || at.parentElement.matches(textEditor)) return "";
    }
    return collect(element, source);
  }

  function referenced(element: Element): string {
    return plain((element.getAttribute("aria-labelledby") ?? "").split(/\s+/).filter(Boolean)
      .map((id) => words(root.ownerDocument.getElementById(id))).join(" "));
  }

  return { root, omitted, words, referenced };
}

type VisibleSurface = ReturnType<typeof visibleSurface>;

function secret(element: Element): boolean {
  const inputType = element.tagName === "INPUT" ? (element.getAttribute("type") ?? "").toLowerCase() : "";
  return (element instanceof HTMLInputElement && (element.type === "password" || element.type === "hidden" || element.type === "file"))
    || inputType === "password" || inputType === "hidden" || inputType === "file"
    || secretFill.test(element.getAttribute("autocomplete") ?? "")
    || element.hasAttribute("data-secret")
    || element.closest("[data-secret]") !== null;
}

/** Whether `element` is protected from screen automation (withheld, review surface, secret, or unrendered). @throws {never} */
export function isScreenTargetProtected(element: HTMLElement): boolean {
  const doc = element.ownerDocument;
  const page = frontShellPage(doc);
  if (page === undefined || page.querySelector(withheldView) !== null) return true;
  if (element.closest(outside) !== null || secret(element) || !rendered(element)) return true;
  for (let at: Element | null = element; at !== null && at !== page; at = at.parentElement) {
    if (at.hasAttribute("inert") || at.hasAttribute("hidden") || at.getAttribute("aria-hidden") === "true") return true;
  }
  return false;
}

/** Whether an owner control can be described without accepting an Ask Alpha action. @throws {never} */
export function screenObserveOnly(element: HTMLElement): boolean {
  return element.closest("[data-screen-observe-only]") !== null;
}

type Role = ScreenControl["role"];

function roleOf(element: Element): Role | undefined {
  const role = element.getAttribute("role");
  if (role === "switch" || role === "checkbox" || role === "menuitemcheckbox" || element.hasAttribute("aria-pressed")) return "toggle";
  if (role === "tab") return "tab";
  if (role === "option" || role === "radio" || role === "menuitemradio") return "option";
  if (role === "textbox" || role === "searchbox" || role === "combobox" || role === "spinbutton" || role === "slider") return "field";
  if (role === "button" || role === "menuitem") return "button";
  if (role === "link") return "link";
  if (element instanceof HTMLInputElement) {
    if (element.type === "checkbox") return "toggle";
    if (element.type === "radio") return "option";
    if (pressed.has(element.type)) return "button";
    return typed.has(element.type) || element.type === "range" ? "field" : undefined;
  }
  if (element instanceof HTMLTextAreaElement || element instanceof HTMLSelectElement) return "field";
  if (element instanceof HTMLButtonElement || element.tagName === "SUMMARY") return "button";
  if (element instanceof HTMLAnchorElement && element.hasAttribute("href")) return "link";
  if (element instanceof HTMLElement && element.isContentEditable && element.parentElement?.isContentEditable !== true) return "field";
  return undefined;
}

function labelled(element: HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement | HTMLButtonElement, surface: VisibleSurface): string {
  return plain(Array.from(new Set(element.labels ?? []), (label) => surface.words(label)).join(" "));
}

function labelOf(element: Element, role: Role, surface: VisibleSurface): string {
  const labelledPublicly = element instanceof HTMLButtonElement
    || ((element instanceof HTMLTextAreaElement || element instanceof HTMLInputElement) && element.hasAttribute("data-screen-value-withheld"));
  const publicLabel = labelledPublicly ? plain(element.dataset.screenLabel ?? "") : "";
  const stated = publicLabel || surface.referenced(element) || plain(element.getAttribute("aria-label") ?? "");
  if (stated !== "") return cut(stated, labelUnits);
  if (element instanceof HTMLInputElement || element instanceof HTMLTextAreaElement || element instanceof HTMLSelectElement) {
    const hint = "placeholder" in element ? plain(element.placeholder) : "";
    const shown = role === "button" ? plain(element.value) : "";
    return cut(labelled(element, surface) || shown || hint || plain(element.title) || plain(element.name), labelUnits);
  }
  if (element instanceof HTMLButtonElement && labelled(element, surface) !== "") return cut(labelled(element, surface), labelUnits);
  const hinted = element.getAttribute("aria-placeholder") ?? element.getAttribute("data-placeholder") ?? element.getAttribute("placeholder") ?? "";
  return cut(plain(role === "field" ? hinted : surface.words(element)) || plain(element.getAttribute("title") ?? ""), labelUnits);
}

function chosen(element: Element): boolean {
  return element.getAttribute("aria-selected") === "true" || element.getAttribute("aria-checked") === "true"
    || (element.getAttribute("aria-current") ?? "false") !== "false" || element.getAttribute("data-state") === "active"
    || (element instanceof HTMLInputElement && element.checked);
}

function valueOf(element: Element, role: Role, surface: VisibleSurface): string | undefined {
  if (role === "toggle") {
    if (element.hasAttribute("aria-pressed") && element.hasAttribute("data-screen-value-withheld")) return undefined;
    const stated = element.getAttribute("aria-checked") ?? element.getAttribute("aria-pressed");
    if (stated === "mixed") return "mixed";
    return stated === "true" || (stated === null && element instanceof HTMLInputElement && element.checked) ? "on" : "off";
  }
  if (role === "tab" || role === "option") return chosen(element) ? "selected" : undefined;
  if (element.hasAttribute("data-screen-value-withheld")) return undefined;
  if (element.tagName === "SUMMARY" && element.parentElement instanceof HTMLDetailsElement) {
    return element.parentElement.open ? "expanded" : "collapsed";
  }
  if (role === "button" && element instanceof HTMLButtonElement && element.hasAttribute("data-screen-label")) {
    const shown = plain(surface.words(element.querySelector("[data-screen-value]")));
    if (shown !== "") return cut(shown, valueUnits);
  }
  if (role !== "field") return undefined;
  if (element instanceof HTMLSelectElement) {
    const selected = element.selectedOptions[0];
    return cut(plain(surface.words(selected, "option")), valueUnits);
  }
  if (element instanceof HTMLInputElement || element instanceof HTMLTextAreaElement) return cut(plain(element.value), valueUnits);
  return cut(plain(element.getAttribute("aria-valuetext") ?? element.getAttribute("aria-valuenow") ?? surface.words(element, "field")), valueUnits);
}

/** Whether `element` takes no tap only because Ask Alpha stands at full height over the whole page it is on, which a press or fill lowers first; a page Talk covers beside Home stays out of reach. @throws {never} */
export function screenCovered(element: Element): boolean {
  return element.closest("[inert]")?.matches(coveredPage) === true;
}

function readOnlyField(element: Element): boolean {
  return element.closest("[readonly],[aria-readonly='true']") !== null;
}

function disabledOf(element: Element, role: Role): boolean {
  return element.matches(":disabled") || element.closest("[aria-disabled='true']") !== null
    || (role === "field" && readOnlyField(element))
    || (element.closest("[inert]") !== null && !screenCovered(element));
}

function consequenceOf(element: Element, role: Role, label: string): ScreenControl["consequence"] {
  if (element.getAttribute("data-consequence") === "none") return undefined;
  const marked = element.closest("[data-consequence]")?.getAttribute("data-consequence");
  if (marked === "outward" || marked === "destructive") return marked;
  if (role !== "button" && role !== "link" && role !== "toggle") return undefined;
  if (destructiveWords.test(label)) return "destructive";
  if (outwardWords.test(label)) return "outward";
  const address = element instanceof HTMLAnchorElement ? URL.parse(element.href) : null;
  return address !== null && !(/^https?:$/.test(address.protocol) && address.origin === element.ownerDocument.location?.origin) ? "outward" : undefined;
}

function controlOf(element: Element, surface: VisibleSurface, asks = false): SeenControl | undefined {
  const role = roleOf(element);
  if (role === undefined || !(element instanceof HTMLElement) || !rendered(element)) return undefined;
  const label = labelOf(element, role, surface);
  if (label === "") return undefined;
  const value = valueOf(element, role, surface);
  const consequence = consequenceOf(element, role, label);
  const near = inViewport(element);
  if ((!near && element.hasAttribute("data-screen-viewport-only"))
    || (element.hasAttribute("data-screen-fully-visible") && !screenFullyVisible(element))) return undefined;
  return {
    element, near,
    control: {
      role, label,
      ...(value === undefined ? {} : { value }),
      ...(disabledOf(element, role) ? { disabled: true as const } : {}),
      ...(consequence === undefined ? {} : { consequence }),
      ...(asks && role === "button" && consequence !== undefined ? { answers: true as const } : {}),
    },
  };
}

interface Reading {
  readonly controls?: SeenControl[];
  readonly asks?: boolean;
  readonly lines: string[];
  line: string;
  heading?: string;
  textLeft: number;
  controlsOnlyLeft: number;
  partial?: true;
}

function breakLine(reading: Reading): void {
  const line = plain(reading.line);
  if (line !== "" && reading.lines.at(-1) !== line) reading.lines.push(line);
  reading.line = "";
}

function readFrame(frame: HTMLIFrameElement, reading: Reading, quiet: boolean): void {
  if (quiet || reading.textLeft === 0 || frame.matches(`${away},${withheld}`) || secret(frame) || !rendered(frame)) return;
  let body: HTMLElement | null | undefined;
  try {
    body = frame.contentDocument?.body;
  } catch {
    return;
  }
  if (body === null || body === undefined) return;
  breakLine(reading);
  const inside: Reading = { lines: reading.lines, line: "", textLeft: reading.textLeft, controlsOnlyLeft: 0 };
  read(body, visibleSurface(body), inside, false);
  breakLine(inside);
  reading.textLeft = inside.textLeft;
}

/** The intersecting children of a long vertical list whose rows supply their own public control names. */
function visibleRows(element: Element): Element[] | undefined {
  if (element.getAttribute("data-screen-scrollport") !== "rows" || element.childElementCount <= controlsMost) return undefined;
  const box = element.getBoundingClientRect();
  if (box.height <= 0) return undefined;
  const children = element.children;
  let start = 0;
  let end = children.length;
  while (start < end) {
    const middle = Math.floor((start + end) / 2);
    if (children[middle].getBoundingClientRect().bottom <= box.top) start = middle + 1;
    else end = middle;
  }
  const visible: Element[] = [];
  for (let i = start; i < children.length && visible.length < controlsMost; i++) {
    const child = children[i];
    if (child.getBoundingClientRect().top >= box.bottom) break;
    visible.push(child);
  }
  return visible;
}

function read(node: Node, surface: VisibleSurface, reading: Reading, quiet: boolean): void {
  const controlsOnly = reading.textLeft === 0;
  if (node.nodeType === 3) {
    if (!quiet && !controlsOnly) reading.line += ` ${node.nodeValue ?? ""}`;
    return;
  }
  if (node.nodeType !== 1) return;
  if (controlsOnly) reading.controlsOnlyLeft -= 1;
  else reading.textLeft -= 1;
  const element = node as Element;
  if (element.tagName === "IFRAME" && element !== surface.root) return readFrame(element as HTMLIFrameElement, reading, quiet);
  if ((element === surface.root ? secret(element) : surface.omitted(element)) || !boxed(element)) return;
  const block = !controlsOnly && !quiet && blocks.has(element.tagName);
  if (block) breakLine(reading);
  const control = reading.controls === undefined ? undefined : controlOf(element, surface, reading.asks === true);
  if (control !== undefined) reading.controls?.push(control);
  const silent = controlsOnly || quiet || control !== undefined || !rendered(element);
  if (!silent && reading.heading === undefined && element.matches(headings)) reading.heading = cut(plain(surface.words(element)), labelUnits);
  if (element.tagName === "IMG" && !silent) reading.line += ` ${element.getAttribute("alt") ?? ""} `;
  const leaf = leaves.has(element.tagName) || control?.control.role === "field" || element.matches(textEditor);
  const windowed = leaf ? undefined : visibleRows(element);
  if (windowed) reading.partial = true;
  if (!leaf) for (const child of windowed ?? element.childNodes) {
    if (reading.textLeft === 0 && (reading.controlsOnlyLeft === 0 || reading.controls?.length === elementsMost)) break;
    read(child, surface, reading, silent);
  }
  if (block) breakLine(reading);
}

function menuTriggerLabel(layer: Element): string {
  const id = layer.getAttribute("aria-labelledby")?.trim();
  if (!id || layer.id === "") return "";
  const trigger = layer.ownerDocument.getElementById(id);
  const inert = layer.hasAttribute("data-alpha-menu-modal") ? "[inert]:not([data-alpha-shell-page][data-alpha-menu-background])" : "[inert]";
  if (!(trigger instanceof HTMLButtonElement) || !trigger.matches(":is([aria-haspopup='menu'],[aria-haspopup='dialog'])[aria-expanded='true']")
    || trigger.getAttribute("aria-controls") !== layer.id || trigger.closest(`${outside},[data-secret],[hidden],${inert}`) !== null
    || !rendered(trigger)) return "";
  return plain(trigger.getAttribute("aria-label") ?? "");
}

function layerName(layer: Element, surface: VisibleSurface): string {
  const stated = surface.referenced(layer) || plain(layer.getAttribute("aria-label") ?? "");
  if (layer.getAttribute("role") === "menu" || layer.hasAttribute("data-alpha-menu-dialog")) return cut(stated || menuTriggerLabel(layer) || "Menu", labelUnits);
  return cut(stated || Array.from(layer.querySelectorAll("h1,h2,h3,[role='heading']"), (heading) => plain(surface.words(heading))).find(Boolean) || "Dialog", labelUnits);
}

export function walletSections(page: ParentNode): Element | null {
  return page.querySelector("[data-alpha-wallet-root] [data-alpha-wallet-sections]");
}

function singleScreenButton(root: Element, selector: string, label: string): SeenControl[] {
  const [button, duplicate] = root.querySelectorAll(selector);
  const seen = button === undefined || duplicate !== undefined ? undefined : controlOf(button, visibleSurface(root));
  return seen?.near && !seen.control.disabled && seen.control.role === "button" && seen.control.label === label
    && seen.control.value === undefined && seen.control.consequence === undefined && !isScreenTargetProtected(seen.element) ? [seen] : [];
}

function driveScreen(drive: Element, front: Element | undefined): SeenScreen {
  const root = front ?? drive;
  if (!drive.contains(root) || root.closest(`${away},${withheld}`) !== null || !rendered(root)) return { controls: [], text: "" };
  const surface = visibleSurface(root);
  const navigation: SeenControl[] = [];
  let page: string | undefined;
  let section: string | undefined;
  for (const button of root.querySelectorAll("button[data-alpha-drive-navigation]")) {
    const seen = controlOf(button, surface);
    if (!seen?.near || isScreenTargetProtected(seen.element) || seen.control.consequence !== undefined) continue;
    const { role, label } = seen.control;
    if (button.matches('[aria-current="page"],[role="tab"][aria-selected="true"]')) {
      if (role === "tab") section = label;
      else page = label;
      continue;
    }
    if (role === "button" || role === "tab" || role === "toggle") navigation.push(seen);
  }
  const controls = toldApart(navigation);
  const tab = front === undefined && page ? [page, section].filter(Boolean).join(" · ") : undefined;
  return { root, layer: "Drive", ...(tab === undefined ? {} : { tab }), controls, text: tab ?? "" };
}

function walletScreen(page: Element, front: Element | undefined): SeenScreen {
  const unavailable = { controls: [], text: "" };
  if (front !== undefined) {
    if (!front.matches('[data-state="open"]') || front.closest(withheld) !== null) return unavailable;
    const layer = front.getAttribute("data-alpha-suite-layer") ?? "";
    const sheet = walletCloseSheets.get(layer);
    if (sheet !== undefined) {
      const { label, text } = sheet;
      return { root: front, layer, controls: singleScreenButton(front, `button[aria-label="${label}"][data-screen-press-receipt]`, label), text };
    }
    if (layer !== walletPassDraftLayer) return unavailable;
    const surface = visibleSurface(front);
    const fields = [
      ['button[aria-label="Close add pass"][data-screen-press-receipt]', "button", "Close add pass"],
      ...walletPassDraftFields.map((label) =>
        [`input[data-alpha-wallet-pass-field="${label}"][data-alpha-suite-control][data-screen-value-withheld]`, "field", label] as const),
    ] as const;
    const controls = fields.flatMap(([selector, role, label]) => {
      const [element, duplicate] = front.querySelectorAll(selector);
      const seen = element !== undefined && duplicate === undefined ? controlOf(element, surface) : undefined;
      return seen?.near && seen.control.role === role && seen.control.label === label && seen.control.value === undefined
        && seen.control.consequence === undefined && !isScreenTargetProtected(seen.element)
        && (role !== "field" || ownedFills.has(seen.element)) ? [seen] : [];
    });
    if (front.hasAttribute("data-alpha-wallet-empty-pass-kind-draft")) {
      for (const [kind, label] of walletManualPassKinds) {
        const [element, duplicate] = front.querySelectorAll(`button[data-alpha-wallet-pass-kind="${kind}"][data-alpha-suite-control][data-screen-press-receipt]`);
        const seen = element !== undefined && duplicate === undefined ? controlOf(element, surface) : undefined;
        if (seen?.near && !seen.control.disabled && seen.control.role === "toggle" && seen.control.label === label
          && seen.control.value === "off" && seen.control.consequence === undefined && !isScreenTargetProtected(seen.element)) controls.push(seen);
      }
    }
    return { root: front, layer: walletPassDraftLayer, controls, text: "Add to Passes" };
  }
  if (page.closest(away) !== null) return unavailable;
  const scope = walletSections(page);
  const list = scope?.querySelector('[role="tablist"]');
  if (scope === null || scope.getAttribute("data-state") !== "open" || list == null || !rendered(list)) return unavailable;
  const elements = [...list.querySelectorAll(":scope > button[role='tab']")];
  if (elements.length !== walletTabLabels.length) return unavailable;
  const surface = visibleSurface(list);
  const controls = elements.flatMap((element, index) => {
    const seen = controlOf(element, surface);
    return seen?.near && seen.control.role === "tab" && seen.control.label === walletTabLabels[index]
      && seen.control.consequence === undefined && !isScreenTargetProtected(seen.element) ? [seen] : [];
  });
  const [selected, second] = controls.filter(({ control }) => control.value === "selected");
  if (controls.length !== walletTabLabels.length || selected === undefined || second !== undefined) return unavailable;
  controls.push(...(selected.control.label === "Passes & Cards"
    ? singleScreenButton(scope, "button[data-alpha-wallet-add-pass]", "Add pass")
    : singleScreenButton(scope, "button[data-alpha-wallet-receive][data-screen-press-receipt]", "Receive")));
  return { root: scope, tab: selected.control.label, layer: walletSectionsLayer, controls, text: "Wallet sections" };
}

function notesRecoveryScreen(root: Element): SeenScreen {
  const layer = root.getAttribute("data-alpha-suite-layer");
  if (root.closest(`${away},${withheld}`) !== null || !screenFullyVisible(root)) return { controls: [], text: "" };
  if (layer === "notes-draft-conflict") return { root, layer, controls: [], text: "Note changed" };
  if (layer === "notes-draft-deleted") return { root, layer, controls: [], text: "Note deleted" };
  if (layer !== "notes-draft-discard-review") return { controls: [], text: "" };
  const controls = singleScreenButton(root, 'button[data-alpha-suite-control="notes-list"][data-screen-press-receipt]', "Keep draft");
  return { root, layer, controls, text: "Draft unreadable" };
}

function contactsCardScreen(card: Element): SeenScreen {
  if (!card.matches('[data-state="open"]') || card.closest(`${away},${withheld}`) !== null) return { controls: [], text: "" };
  const [button, second] = card.querySelectorAll('button[aria-label="Back to contacts"][data-screen-press-receipt]');
  const back = button === undefined || second !== undefined ? undefined : controlOf(button, visibleSurface(card));
  const controls = back?.near && back.control.role === "button" && back.control.label === "Back to contacts"
    && back.control.value === undefined && back.control.consequence === undefined && !back.control.disabled && !isScreenTargetProtected(back.element) ? [back] : [];
  return { root: card, layer: contactsCardLayer, controls, text: "Contact details" };
}

function mapsCreditsScreen(holder: Element): SeenScreen {
  const [button, second] = holder.querySelectorAll('button[aria-label="Map credits"][aria-expanded="true"]');
  const panel = holder.querySelector('[role="dialog"][aria-label="Map credits"]');
  if (holder.closest(`${away},${withheld}`) !== null || !button || second || !panel || !rendered(panel)
    || panel.id === "" || button.getAttribute("aria-controls") !== panel.id) return { controls: [], text: "" };
  const back = controlOf(button, visibleSurface(holder));
  const controls = back?.near && back.control.role === "button" && back.control.label === "Map credits"
    && back.control.value === undefined && back.control.consequence === undefined && !back.control.disabled && !isScreenTargetProtected(back.element) ? [back] : [];
  return { root: holder, layer: mapsCreditsLayer, controls, text: "Map credits" };
}

type ScreenRoot = Pick<SeenScreen, "root" | "panel">;

/** A backdrop can keep the same dismissal control while its panel closes or changes. @throws {never} */
export function sameScreenRoot(one: ScreenRoot, other: ScreenRoot): boolean {
  return one.root === other.root && one.panel?.element === other.panel?.element && one.panel?.visit === other.panel?.visit;
}

/** What the view in front of `doc` draws now, or nothing while no page is mounted or the view is withheld: no control and no text while a withheld layer, such as a review, stands in front or the page lies covered with no layer over it. @throws {never} */
export function seeScreen(doc: Document): SeenScreen | undefined {
  const page = frontShellPage(doc);
  if (page === undefined || page.querySelector(withheldView) !== null) return undefined;
  const floating = Array.from(doc.querySelectorAll(layers))
    .filter((layer) => !layer.matches("[data-alpha-menu-actions],[data-alpha-choice-list],:is([data-alpha-menu-dialog],[data-alpha-choice-dialog])[data-state='closed']")
      && layer.closest(beside) === null && layer.closest(away) === null && rendered(layer, "mounted"));
  const overlay = floating.findLast((layer) => !page.contains(layer))
    ?? floating.findLast((layer) => layer.matches(`[data-state],[aria-modal='true'],[data-screen-asks],${driveCover}`));
  const filePreview = page.querySelector('[data-alpha-subview="files-preview"]:is([data-alpha-files-local-preview],[data-alpha-suite-layer="files-preview-audio"],[data-alpha-suite-layer="files-preview-video"])');
  const front = overlay ?? (filePreview !== null && filePreview.closest(away) === null && rendered(filePreview, "mounted") ? filePreview : undefined);
  if ((front !== undefined && secret(front)) || !rendered(front ?? page)) return { controls: [], text: "" };
  const drive = page.querySelector("[data-alpha-drive]");
  if (drive !== null) return driveScreen(drive, front);
  if (page.querySelector("[data-alpha-wallet-root]") !== null) return walletScreen(page, front);
  if (front === undefined ? page.closest(away) !== null : front.closest(withheld) !== null) return { controls: [], text: "" };
  if (front === undefined) {
    const [notice, duplicate] = page.querySelectorAll("[data-alpha-notes-recovery]");
    if (notice) return duplicate ? { controls: [], text: "" } : notesRecoveryScreen(notice);
  }
  const contact = front === undefined ? page.querySelector("[data-alpha-contacts-card-screen]") : null;
  if (contact !== null) return contactsCardScreen(contact);
  const credits = front === undefined ? page.querySelector(`[data-alpha-suite-layer="${mapsCreditsLayer}"]`) : null;
  if (credits !== null) return mapsCreditsScreen(credits);
  const root = front?.parentElement?.hasAttribute("data-screen-backdrop") ? front.parentElement : front ?? page;
  let panel: SeenScreen["panel"];
  if (front !== undefined && front !== root) {
    const visit = layerVisit(front);
    if (visit === undefined) return { controls: [], text: "" };
    panel = { element: front, visit };
  }
  const asks = front !== undefined && front.hasAttribute("data-screen-asks");
  const rawControls: SeenControl[] = [];
  const reading: Reading = { controls: rawControls, asks, lines: [], line: "", textLeft: elementsMost, controlsOnlyLeft: elementsMost };
  const surface = visibleSurface(root);
  read(root, surface, reading, false);
  breakLine(reading);
  const controls = toldApart(rawControls);
  const tab = controls.find(({ control }) => control.role === "tab" && control.value === "selected")?.control.label;
  const panelTitle = front === undefined ? undefined : layerName(front, surface);
  return {
    root,
    ...(panel && { panel }),
    ...(tab === undefined ? {} : { tab }),
    ...(panelTitle === undefined ? {} : { layer: panelTitle, panelTitle }),
    ...(reading.heading === undefined || reading.heading === "" ? {} : { heading: reading.heading }),
    controls,
    text: reading.lines.join("\n"),
    ...(reading.textLeft === 0 || reading.partial ? { partial: true as const } : {}),
  };
}

/** Where `target` stands on `seen`, in the words its review card shows and its approval is bound to: the layer, tab and heading in front, the group it sits in (by its name or heading, or a row by its words), and the fields of that group with their values. @throws {never} */
export function screenSpot(seen: SeenScreen, target: SeenControl): string {
  if (target.element.closest("[data-alpha-drive]") !== null) return seen.tab ?? "Drive";
  if (walletCloseSheets.has(seen.layer ?? "")) return seen.text;
  const root = seen.root;
  const ancestor = target.element.parentElement?.closest(groups);
  const group = ancestor && root?.contains(ancestor) ? ancestor : undefined;
  const surface = root === undefined ? undefined : visibleSurface(root);
  const named = group === undefined || surface === undefined ? "" : surface.referenced(group) || plain(group.getAttribute("aria-label") ?? "")
    || plain(surface.words(group.querySelector(`${headings},h4,h5,h6,legend`))) || (group.matches(rows) ? cut(plain(surface.words(group)), valueUnits) : "");
  const fields = group === undefined ? [] : seen.controls
    .filter((one) => one !== target && one.control.role === "field" && group.contains(one.element)).slice(0, besideMost)
    .map(({ control }) => `${control.label}: ${control.value ?? ""}`);
  return [[seen.layer, seen.tab, seen.heading].filter((part) => part !== undefined).join(" · "), named, ...fields].filter((line) => line !== "").join("\n");
}

function toldApart(controls: readonly SeenControl[]): SeenControl[] {
  const key = (control: ScreenControl, label: string) => `${control.role === "field"} ${plain(label).toLowerCase()}`;
  const reserved = new Set(controls.map(({ control }) => key(control, control.label)));
  const next = new Map<string, number>();
  return controls.map((one) => {
    const { control } = one;
    const name = key(control, control.label);
    let number = next.get(name);
    if (number === undefined) {
      next.set(name, 2);
      return one;
    }
    let label: string;
    do {
      const suffix = ` (${number++})`;
      label = cut(control.label, labelUnits - suffix.length) + suffix;
    } while (reserved.has(key(control, label)));
    reserved.add(key(control, label));
    next.set(name, number);
    return { ...one, sharedLabel: control.label, control: { ...control, label } };
  });
}

const encoder = new TextEncoder();

/** The bounded description of `seen`, retaining the control the owner named and preferring controls in the viewport when space is limited. @throws {never} */
export function describeScreen(seen: SeenScreen, view: string, revision: number, requested?: SeenControl): ScreenDescription {
  const visibilityOrder = [...seen.controls.filter(({ near }) => near), ...seen.controls.filter(({ near }) => !near)];
  const priority = requested === undefined ? visibilityOrder : [requested, ...visibilityOrder.filter((one) => one !== requested)];
  const inScreenOrder = (count: number) => {
    const kept = new Set(priority.slice(0, count));
    return seen.controls.filter((one) => kept.has(one)).map(({ control }) => control);
  };
  const fitted = (controls: readonly ScreenControl[], text: string, truncated: boolean): ScreenDescription => ({
    view, revision,
    ...(seen.tab === undefined ? {} : { tab: seen.tab }),
    ...(seen.layer === undefined ? {} : { layer: seen.layer }),
    controls, text, truncated,
  });
  const whole = seen.text.toWellFormed();
  let controls = inScreenOrder(controlsMost);
  let text = whole.length <= textUnits ? whole : `${whole.slice(0, textUnits - 6).trimEnd()} [...]`;
  let description = fitted(controls, text, seen.partial === true || controls.length < seen.controls.length || text !== whole);
  while (encoder.encode(JSON.stringify(description)).byteLength > screenBytes) {
    if (text.length > 200) text = `${text.slice(0, Math.floor(text.length / 2)).trimEnd()} [...]`;
    else if (controls.length > 1) controls = inScreenOrder(Math.floor(controls.length * 3 / 4));
    else return fitted([], "", true);
    description = fitted(controls, text, true);
  }
  return description;
}

function pointer(element: HTMLElement, type: string): void {
  const view = element.ownerDocument.defaultView;
  const box = element.getBoundingClientRect();
  const init = { bubbles: true, cancelable: true, composed: true, button: 0, buttons: type.endsWith("down") ? 1 : 0, clientX: box.left + box.width / 2, clientY: box.top + box.height / 2, view };
  const Pointer = view?.PointerEvent;
  element.dispatchEvent(type.startsWith("pointer") && Pointer !== undefined
    ? new Pointer(type, { ...init, pointerId: 1, pointerType: "mouse", isPrimary: true })
    : new MouseEvent(type, init));
}

/** Presses `element` as a tap does: the pointer goes down and up on it, then it is clicked, so its own handlers decide what happens. @throws {never} */
export function pressElement(element: HTMLElement): void {
  pointer(element, "pointerdown");
  pointer(element, "mousedown");
  element.focus({ preventScroll: true });
  pointer(element, "pointerup");
  pointer(element, "mouseup");
  element.click();
}

type ScreenPressReceipt = false | (() => boolean) | { readonly destination: "photos" | "same-view"; readonly confirmed: () => boolean };
type PressReceiptSlot = { result?: Promise<ScreenPressReceipt> };
const pressReceipts = new WeakMap<HTMLElement, PressReceiptSlot>();
const controlVisits = new WeakMap<HTMLElement, { readonly visit: object | false }>();

/** Binds an owned control to its mounted visit, or keeps it owner-only while its view is settling. */
export function bindScreenControlVisit(element: HTMLElement, visit: object | false): () => void {
  const binding = { visit };
  controlVisits.set(element, binding);
  return () => { if (controlVisits.get(element) === binding) controlVisits.delete(element); };
}

/** The current app-owned visit of this control, when the app binds one. */
export function screenControlVisit(element: HTMLElement): object | false | undefined {
  return controlVisits.get(element)?.visit;
}

const fieldEdits = new WeakMap<HTMLElement, symbol>();

/** Retires fills for a field whose owner changed its draft, including changes made without typing. */
export function recordScreenFieldEdit(element: HTMLElement): void {
  if (fieldEdits.has(element)) fieldEdits.set(element, Symbol());
}

/** An edit identity local to the field, even when an edit restores the original text. @throws {never} */
export function screenFieldEdit(element: HTMLElement): symbol {
  const existing = fieldEdits.get(element);
  if (existing !== undefined) return existing;
  const first = Symbol();
  fieldEdits.set(element, first);
  const edited = () => recordScreenFieldEdit(element);
  for (const event of ["input", "change", "compositionstart"]) element.addEventListener(event, edited, true);
  return first;
}

/** Supplies the exact result of the owner handler reached by the current synthetic press. @throws {never} */
export function reportScreenPress(element: HTMLElement, result: Promise<ScreenPressReceipt>): void {
  const slot = pressReceipts.get(element);
  if (slot !== undefined && slot.result === undefined) slot.result = result;
  else void result.catch(() => undefined);
}

/** Runs an owner handler's screen-specific path only for a requested screen receipt. @throws {never} */
export function claimScreenPress(element: HTMLElement, run: () => Promise<ScreenPressReceipt>): boolean {
  const slot = pressReceipts.get(element);
  if (slot === undefined) return false;
  slot.result ??= run();
  return true;
}

/** Presses a control that requires its owner handler's receipt, when the control declares one. @throws {never} */
export function pressWithScreenReceipt(element: HTMLElement): Promise<ScreenPressReceipt> | undefined {
  if (!element.hasAttribute("data-screen-press-receipt")) return undefined;
  const slot: PressReceiptSlot = {};
  pressReceipts.set(element, slot);
  try {
    pressElement(element);
  } finally {
    pressReceipts.delete(element);
  }
  return slot.result ?? Promise.resolve(false);
}

function sameWords(one: string, other: string): boolean {
  return plain(one).toLowerCase() === plain(other).toLowerCase();
}

export interface OwnedScreenFill {
  readonly apply: () => void;
  readonly confirmed: () => boolean;
  readonly nextVisit?: object;
  readonly waitForReadback?: true;
  readonly retainedField?: true;
  readonly destinationLayer?: string;
  readonly acceptsTab?: true;
}

type PrepareScreenFill = (value: string) => OwnedScreenFill | undefined;
type PrepareScreenChoice = () => ReturnType<typeof closedChoice>;
const ownedFills = new WeakMap<HTMLElement, { prepare: PrepareScreenFill; prepareOpen?: PrepareScreenChoice }>();

/** Registers the mounted field's input, readback and optional picker opener. @throws {never} */
export function bindScreenFill(element: HTMLElement, prepare: PrepareScreenFill, prepareOpen?: PrepareScreenChoice): () => void {
  const binding = { prepare, prepareOpen };
  ownedFills.set(element, binding);
  return () => { if (ownedFills.get(element) === binding) ownedFills.delete(element); };
}

/** Only the mounted field can authorize opening its picker. @throws {never} */
export function closedScreenChoice(element: HTMLElement) {
  const binding = ownedFills.get(element);
  return binding === undefined ? closedChoice(element) : binding.prepareOpen?.();
}

/** Prepares a fill. Undefined selects the HTML path, and null records the mounted field's refusal. @throws {never} */
export function prepareOwnedScreenFill(element: HTMLElement, value: string): OwnedScreenFill | null | undefined {
  const binding = ownedFills.get(element);
  return binding === undefined ? prepareNamedChoice(element, value) : binding.prepare(value) ?? null;
}

function namedOption(select: HTMLSelectElement, value: string): HTMLOptionElement | undefined {
  if (select.multiple || disabledOf(select, "field") || !plain(value)) return undefined;
  const surface = visibleSurface(select);
  const options = Array.from(select.options);
  const [option, duplicate] = options.filter((entry) => sameWords(surface.words(entry, "option"), value));
  if (!option || duplicate || disabledOf(option, "option") || option.closest("optgroup[disabled]")) return undefined;
  return options.some((entry) => entry !== option && entry.value === option.value) ? undefined : option;
}

function fieldValue(element: HTMLElement, value: string): string | undefined {
  if (readOnlyField(element)) return undefined;
  if (element instanceof HTMLInputElement) {
    if (secret(element) || (!typed.has(element.type) && element.type !== "range")) return undefined;
    if (textInputs.has(element.type) && element.maxLength >= 0 && value.length > element.maxLength) return undefined;
    const detached = element.cloneNode();
    if (!(detached instanceof HTMLInputElement)) return undefined;
    detached.value = value;
    return detached.value === value ? value : undefined;
  }
  const text = value.replace(/\r\n?/g, "\n");
  if (element instanceof HTMLTextAreaElement) return element.maxLength < 0 || text.length <= element.maxLength ? text : undefined;
  return element.isContentEditable ? text : undefined;
}

/** Resolves the field value before typing and checks what the same input retains. @throws {never} */
export function prepareHtmlScreenFill(element: HTMLElement, value: string): { apply: () => boolean; confirmed: () => boolean } | undefined {
  const view = element.ownerDocument.defaultView;
  const select = element instanceof HTMLSelectElement ? element : undefined;
  const option = select && namedOption(select, value);
  const next = select ? option?.value : fieldValue(element, value);
  if (view === null || next === undefined) return undefined;
  const edit = screenFieldEdit(element);
  const visit = screenControlVisit(element);
  const focus = () => {
    element.focus({ preventScroll: true });
    return element.isConnected && edit === screenFieldEdit(element) && visit === screenControlVisit(element)
      && !disabledOf(element, "field") && !screenObserveOnly(element) && !isScreenTargetProtected(element);
  };
  if (element instanceof HTMLSelectElement || element instanceof HTMLInputElement || element instanceof HTMLTextAreaElement) {
    const proto = element instanceof HTMLSelectElement ? view.HTMLSelectElement.prototype
      : element instanceof HTMLInputElement ? view.HTMLInputElement.prototype : view.HTMLTextAreaElement.prototype;
    const descriptor = Object.getOwnPropertyDescriptor(proto, "value");
    if (!descriptor?.set) return undefined;
    const current = () => !select || (option?.value === next && namedOption(select, value) === option);
    return {
      apply: () => {
        const before = element.value;
        if (!focus() || element.value !== before || !current()) return false;
        descriptor.set?.call(element, next);
        element.dispatchEvent(new Event("input", { bubbles: true }));
        element.dispatchEvent(new Event("change", { bubbles: true }));
        return true;
      },
      confirmed: () => element.value === next && (!select || (select.selectedOptions[0] === option && current())),
    };
  }
  return {
    apply: () => {
      const before = element.textContent;
      if (!focus() || !element.isContentEditable || element.textContent !== before) return false;
      element.textContent = next;
      element.dispatchEvent(new InputEvent("input", { bubbles: true, inputType: "insertText", data: next }));
      return true;
    },
    confirmed: () => element.isContentEditable && element.textContent === next,
  };
}

/** Types into the field through its input handlers without submitting it. @throws {never} */
export function fillElement(element: HTMLElement, value: string): boolean {
  const fill = prepareHtmlScreenFill(element, value);
  return fill !== undefined && fill.apply() && fill.confirmed();
}
