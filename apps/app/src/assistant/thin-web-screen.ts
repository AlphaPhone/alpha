// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review"
import { flushSync } from "react-dom";
import { fillElement, isScreenTargetProtected, pressElement, seeScreen, type SeenControl, type SeenScreen } from "./screen-dom.ts";

type Layer = "notes-list" | "notes-options" | "notes-folder-draft" | "clock-world" | "clock-add-city";
type Behavior = { readonly role: "button"; readonly label: string; readonly next: Layer }
  | { readonly role: "field"; readonly label: string };
type Target = { readonly behavior: Behavior; readonly found: SeenControl };
type Displayed = { readonly layer: Layer; readonly root: Element; readonly labels?: readonly string[]; readonly targets: readonly Target[] };
type Handle = { readonly id: string; readonly role: Behavior["role"]; readonly label: string };
type Offer = { readonly protocol: "ai.alphacompute.screen.v1"; readonly view: "notes" | "clock"; readonly layer: Layer; readonly revision: number; readonly controls: readonly Handle[] };
type Outcome = "applied" | "refused" | "uncertain" | "pending";

export interface ThinWebScreenBridge {
  read(): { readonly labels?: readonly string[]; readonly offer?: Offer } | null;
  perform(id: string, value?: string): Outcome;
  status(id: string): Outcome;
}

const behavior: Readonly<Record<Layer, readonly Behavior[]>> = {
  "notes-list": [{ role: "button", label: "Notes options", next: "notes-options" }],
  "notes-options": [{ role: "button", label: "New folder", next: "notes-folder-draft" }],
  "notes-folder-draft": [{ role: "field", label: "Folder name" }, { role: "button", label: "Cancel", next: "notes-list" }],
  "clock-world": [{ role: "button", label: "Add city", next: "clock-add-city" }],
  "clock-add-city": [{ role: "field", label: "Search cities" }],
};

function offeredControls(seen: SeenScreen, layer: Layer, scope: Element): Displayed {
  const controls = seen.controls.filter(({ element, near }) => near && scope.contains(element));
  const targets = behavior[layer].flatMap((expected) => {
    const found = controls.filter(({ control }) => control.role === expected.role && control.label === expected.label);
    const one = found.length === 1 ? found[0] : undefined;
    return one && one.control.disabled !== true && one.control.consequence === undefined && !isScreenTargetProtected(one.element)
      ? [{ behavior: expected, found: one }] : [];
  });
  const labels = layer === "notes-list" ? ["Notes", ...new Set(controls.flatMap(({ control }) =>
    control.role === "button" && (control.label === "New note" || control.label === "Notes options") ? [control.label] : []))] : undefined;
  return { layer, root: scope, ...(labels === undefined ? {} : { labels }), targets };
}

function displayedNotes(node: HTMLElement, seen: SeenScreen, root: Element): Displayed | undefined {
  const notes = node.querySelector("[data-alpha-shell-page] [data-alpha-subview='notes-list']:not([aria-busy='true'])");
  if (notes === null) return undefined;
  const header = notes.querySelector("header");
  const trigger = header?.querySelector("button[aria-label='Notes options']");
  const visibleFolder = notes.querySelector("[aria-label='Folder name']");
  if (seen.layer !== undefined) {
    if (root.id === "" || root.id !== trigger?.getAttribute("aria-controls")
      || !root.matches("[role='menu'][data-state='open']")) return undefined;
    return offeredControls(seen, "notes-options", root);
  }
  if (seen.heading !== "Notes" || !root.contains(notes) || !header) return undefined;
  const draft = visibleFolder?.closest("[data-alpha-notes-new-folder]");
  if (visibleFolder && !draft) return undefined;
  return draft ? offeredControls(seen, "notes-folder-draft", draft) : offeredControls(seen, "notes-list", header);
}

function displayedClock(seen: SeenScreen, root: Element): Displayed | undefined {
  if (seen.layer !== undefined) {
    return root.matches("[data-alpha-clock-city-picker][data-state='open']")
      ? offeredControls(seen, "clock-add-city", root) : undefined;
  }
  const world = root.querySelector("[data-alpha-clock-world]");
  return seen.tab === "World" && world ? offeredControls(seen, "clock-world", world) : undefined;
}

/** One-use handles for a currently visible, explicitly admitted standalone view. */
export function exposeThinWebScreen(node: HTMLElement, view: string): (() => void) | undefined {
  const host = node.ownerDocument.defaultView;
  if (!host || (view !== "Notes" && view !== "Clock")) return undefined;
  const wireView = view === "Notes" ? "notes" : "clock";
  const surface: Window & { alphaThinScreen?: ThinWebScreenBridge } = host;
  const current = () => {
    if (!node.isConnected || node.ownerDocument.visibilityState !== "visible") return undefined;
    const seen = seeScreen(node.ownerDocument);
    if (!seen?.root || !node.contains(seen.root)) return undefined;
    return view === "Notes" ? displayedNotes(node, seen, seen.root) : displayedClock(seen, seen.root);
  };
  let revision = 0;
  let offered: { readonly displayed: Displayed; readonly expires: number; readonly handles: ReadonlyMap<string, Target> } | undefined;
  let pressed: { readonly id: string; readonly next: Layer; readonly expires: number } | undefined;
  const observer = new MutationObserver(() => { offered = undefined; });
  const retire = () => { offered = undefined; observer.takeRecords(); };
  const leave = () => { retire(); pressed = undefined; };
  observer.observe(node, { subtree: true, childList: true, attributes: true,
    attributeFilter: ["aria-controls", "aria-disabled", "aria-expanded", "aria-hidden", "data-alpha-sensitive", "data-screen-withheld",
      "data-screen-withheld-view", "data-state", "disabled", "hidden", "inert"] });
  node.ownerDocument.addEventListener("visibilitychange", leave);

  const bridge: ThinWebScreenBridge = {
    read() {
      leave();
      const displayed = current();
      if (!displayed) return null;
      const handles = new Map(displayed.targets.map((target) => [host.crypto.randomUUID(), target]));
      const controls = Array.from(handles, ([id, { behavior: { role, label } }]) => ({ id, role, label }));
      const offer: Offer | undefined = controls.length === 0 ? undefined : {
        protocol: "ai.alphacompute.screen.v1", view: wireView, layer: displayed.layer, revision: ++revision, controls,
      };
      if (offer) offered = { displayed, expires: host.performance.now() + 120_000, handles };
      return { ...(displayed.labels === undefined ? {} : { labels: displayed.labels }), ...(offer === undefined ? {} : { offer }) };
    },
    perform(id, value) {
      if (observer.takeRecords().length !== 0) offered = undefined;
      const capture = offered;
      const target = typeof id === "string" ? capture?.handles.get(id) : undefined;
      if (!capture || !target) return "refused";
      retire();
      const screen = current();
      const live = screen?.targets.find(({ found }) => found.element === target.found.element);
      if (!screen || screen.root !== capture.displayed.root || screen.layer !== capture.displayed.layer
        || live?.behavior !== target.behavior || host.performance.now() >= capture.expires) return "refused";
      const { behavior: action, found } = live;
      if (action.role === "field") {
        if (typeof value !== "string" || /[\p{Cc}\u2028\u2029]/u.test(value)) return "refused";
        return flushSync(() => fillElement(found.element, value)) ? "applied" : "refused";
      }
      if (value !== undefined) return "refused";
      flushSync(() => pressElement(found.element));
      if (current()?.layer === action.next) return "applied";
      pressed = { id, next: action.next, expires: host.performance.now() + 1_200 };
      return "pending";
    },
    status(id) {
      if (!pressed || id !== pressed.id) return "uncertain";
      if (host.performance.now() >= pressed.expires) {
        pressed = undefined;
        return "uncertain";
      }
      if (current()?.layer !== pressed.next) return "pending";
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
