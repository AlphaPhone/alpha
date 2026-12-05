// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review"
import { screenControlRun, type ScreenControl } from "@elizaos/agent";
import { flushSync } from "react-dom";
import { fillElement, isScreenTargetProtected, layerVisit, pressElement, screenSpot, screenWithheld, seeScreen, type SeenControl, type SeenScreen } from "./screen-dom.ts";

type OfferedControl = Pick<ScreenControl, "role" | "label" | "disabled" | "consequence"> & { readonly id?: string };
type Offer = { readonly protocol: "ai.alphacompute.screen.v1"; readonly view: string; readonly layer: string; readonly revision: number; readonly controls: readonly OfferedControl[] };
type Outcome = "applied" | "refused" | "uncertain" | "pending";
type Press = { readonly kind: "navigation"; readonly layer: string }
  | { readonly kind: "selection"; readonly element: HTMLElement; readonly value: ScreenControl["value"] };
type Action = { readonly kind: "fill" } | Press;
type Target = { readonly seen: SeenControl; readonly spot: string; readonly action: Action };
type Displayed = { readonly seen: SeenScreen; readonly anchor: Element; readonly layer: string; readonly visit?: number; readonly controls: readonly SeenControl[] };

const layerMarker = "data-alpha-thin-layer";
const controlMarker = "data-alpha-thin-control";
const maxOfferBytes = 8_192;
const maxControls = 60;

export interface ThinWebScreenBridge {
  read(): { readonly labels?: readonly string[]; readonly offer?: Offer } | null;
  perform(id: string, value?: string): Outcome;
  status(id: string): Outcome;
}

function shown(node: HTMLElement): Displayed | undefined {
  const seen = seeScreen(node.ownerDocument);
  const root = seen?.root;
  if (!seen || !root || !node.contains(root)) return undefined;
  const anchor = root.hasAttribute(layerMarker) ? root : seen.layer === undefined ? Array.from(root.querySelectorAll(`[${layerMarker}]`))
    .filter((entry) => entry.closest("[hidden],[inert],[aria-hidden='true'],[data-state='closed']") === null
      && (entry.checkVisibility?.() ?? entry.getClientRects().length > 0)).at(-1) : undefined;
  const layer = anchor?.getAttribute(layerMarker);
  if (!anchor || !layer || !/^[a-z][a-z0-9-]{0,79}$/u.test(layer)) return undefined;
  const visit = seen.layer === undefined ? undefined : layerVisit(root);
  if (seen.layer !== undefined && visit === undefined) return undefined;
  const controls = seen.controls.filter(({ element, near }) => near && anchor.contains(element) && element.hasAttribute(controlMarker)
    && !isScreenTargetProtected(element)).slice(0, maxControls);
  return { seen, anchor, layer, ...(visit === undefined ? {} : { visit }), controls };
}

function actionOf({ control, element }: SeenControl): Action | undefined {
  if (screenControlRun(control, false) !== "ControlRunsNow") return undefined;
  if (control.role === "field") return element.closest("[readonly],[aria-readonly='true']") === null ? { kind: "fill" } : undefined;
  const next = element.getAttribute(controlMarker);
  if (next) return { kind: "navigation", layer: next };
  if (((control.role === "option" || control.role === "tab") && control.value !== "selected") || control.role === "toggle") {
    return { kind: "selection", element, value: control.value };
  }
  return undefined;
}

function sameAction(one: Action, other: Action): boolean {
  if (one.kind === "navigation") return other.kind === one.kind && other.layer === one.layer;
  if (one.kind === "selection") return other.kind === one.kind && other.element === one.element && other.value === one.value;
  return other.kind === one.kind;
}

function pressedOn(screen: Displayed | undefined, press: Press): boolean {
  if (!screen) return false;
  if (press.kind === "navigation") return screen.layer === press.layer;
  const current = screen.controls.find(({ element }) => element === press.element);
  return current !== undefined && current.control.value !== press.value;
}

function legacyNotesLabels(displayed: Displayed): readonly string[] | undefined {
  if (displayed.layer !== "notes-list") return undefined;
  const header = displayed.anchor.querySelector("header");
  const labels = displayed.seen.controls.flatMap(({ control, element, near }) => near && header?.contains(element) && control.role === "button"
    && (control.label === "Notes options" || control.label === "New note") ? [control.label] : []);
  return ["Notes", ...new Set(labels)];
}

/** The exact current owner-annotated scope of an installed thin Alpha view, with at most one live offer. */
export function exposeThinWebScreen(node: HTMLElement, view: string): (() => void) | undefined {
  const host = node.ownerDocument.defaultView;
  const wireView = view.toLowerCase();
  if (!host || screenWithheld(wireView)) return undefined;
  const surface: Window & { alphaThinScreen?: ThinWebScreenBridge } = host;
  const current = () => node.isConnected && node.dataset.alphaView === view && node.ownerDocument.visibilityState === "visible" ? shown(node) : undefined;
  let revision = 0;
  let offered: { readonly displayed: Displayed; readonly expires: number; readonly handles: ReadonlyMap<string, Target> } | undefined;
  let pressed: { readonly id: string; readonly next: Press; readonly expires: number } | undefined;
  const observer = new MutationObserver(() => { offered = undefined; });
  const retire = () => { offered = undefined; observer.takeRecords(); };
  const leave = () => { retire(); pressed = undefined; };
  observer.observe(node, { subtree: true, childList: true, attributes: true,
    attributeFilter: ["aria-controls", "aria-disabled", "aria-expanded", "aria-hidden", "data-alpha-sensitive", layerMarker, controlMarker,
      "data-screen-withheld", "data-screen-withheld-view", "data-state", "disabled", "hidden", "inert"] });
  node.ownerDocument.addEventListener("visibilitychange", leave);

  const bridge: ThinWebScreenBridge = {
    read() {
      leave();
      const displayed = current();
      if (!displayed) return null;
      const labels = wireView === "notes" ? legacyNotesLabels(displayed) : undefined;
      const handles = new Map<string, Target>();
      const controls = displayed.controls.map((seen): OfferedControl => {
        const { role, label, disabled, consequence } = seen.control;
        const action = actionOf(seen);
        const id = action ? host.crypto.randomUUID() : undefined;
        if (action && id) handles.set(id, { seen, spot: screenSpot(displayed.seen, seen), action });
        return { role, label, ...(disabled === undefined ? {} : { disabled }), ...(consequence === undefined ? {} : { consequence }),
          ...(id === undefined ? {} : { id }) };
      });
      const candidate: Offer = { protocol: "ai.alphacompute.screen.v1", view: wireView, layer: displayed.layer, revision: ++revision, controls };
      while (controls.length > 0 && new TextEncoder().encode(JSON.stringify(candidate)).byteLength > maxOfferBytes) {
        const removed = controls.pop();
        if (removed?.id) handles.delete(removed.id);
      }
      const offer = controls.length > 0 ? candidate : undefined;
      if (offer) offered = { displayed, expires: host.performance.now() + 120_000, handles };
      return { ...(labels === undefined ? {} : { labels }), ...(offer === undefined ? {} : { offer }) };
    },
    perform(id, value) {
      if (observer.takeRecords().length !== 0) offered = undefined;
      const capture = offered;
      const target = typeof id === "string" ? capture?.handles.get(id) : undefined;
      if (!capture || !target) return "refused";
      retire();
      const screen = current();
      const live = screen?.controls.find(({ element }) => element === target.seen.element);
      const action = live && actionOf(live);
      if (!screen || !live || !action || screen.anchor !== capture.displayed.anchor || screen.layer !== capture.displayed.layer
        || screen.visit !== capture.displayed.visit || screen.seen.root !== capture.displayed.seen.root
        || live.control.label !== target.seen.control.label || live.control.role !== target.seen.control.role
        || !sameAction(action, target.action) || screenSpot(screen.seen, live) !== target.spot
        || host.performance.now() >= capture.expires) return "refused";
      if (action.kind === "fill") {
        if (typeof value !== "string" || /[\p{Cc}\u2028\u2029]/u.test(value)) return "refused";
        return flushSync(() => fillElement(live.element, value)) ? "applied" : "refused";
      }
      if (value !== undefined) return "refused";
      flushSync(() => pressElement(live.element));
      if (pressedOn(current(), action)) return "applied";
      pressed = { id, next: action, expires: host.performance.now() + 1_200 };
      return "pending";
    },
    status(id) {
      if (!pressed || id !== pressed.id) return "uncertain";
      if (host.performance.now() >= pressed.expires) {
        pressed = undefined;
        return "uncertain";
      }
      if (!pressedOn(current(), pressed.next)) return "pending";
      pressed = undefined;
      return "applied";
    },
  };
  surface.alphaThinScreen = bridge;
  return () => {
    leave();
    observer.disconnect();
    node.ownerDocument.removeEventListener("visibilitychange", leave);
    if (surface.alphaThinScreen === bridge) delete surface.alphaThinScreen;
  };
}
