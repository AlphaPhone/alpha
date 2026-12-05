// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review"
import { flushSync } from "react-dom";
import { fillElement, isScreenTargetProtected, pressElement, seeScreen, type SeenControl } from "./screen-dom.ts";

type NotesLayer = "notes-list" | "notes-options" | "notes-folder-draft";
type Behavior = { readonly role: "button"; readonly label: string; readonly next: NotesLayer }
  | { readonly role: "field"; readonly label: string };
type Target = { readonly behavior: Behavior; readonly found: SeenControl };
type Displayed = { readonly layer: NotesLayer; readonly root: Element; readonly labels?: readonly string[]; readonly targets: readonly Target[] };
type Handle = { readonly id: string; readonly role: Behavior["role"]; readonly label: string };
type Offer = { readonly protocol: "ai.alphacompute.screen.v1"; readonly view: "notes"; readonly layer: NotesLayer; readonly revision: number; readonly controls: readonly Handle[] };
type Outcome = "applied" | "refused" | "uncertain";

export interface ThinWebScreenBridge {
  read(): { readonly labels?: readonly string[]; readonly offer?: Offer } | null;
  perform(id: string, value?: string): Outcome;
}

const behavior: Readonly<Record<NotesLayer, readonly Behavior[]>> = {
  "notes-list": [{ role: "button", label: "Notes options", next: "notes-options" }],
  "notes-options": [{ role: "button", label: "New folder", next: "notes-folder-draft" }],
  "notes-folder-draft": [{ role: "field", label: "Folder name" }, { role: "button", label: "Cancel", next: "notes-list" }],
};

function displayedNotes(node: HTMLElement): Displayed | undefined {
  const seen = seeScreen(node.ownerDocument);
  const root = seen?.root;
  if (!seen || !root || !node.contains(root)) return undefined;
  const notes = node.querySelector("[data-alpha-shell-page] [data-alpha-subview='notes-list']:not([aria-busy='true'])");
  if (notes === null) return undefined;
  const header = notes.querySelector("header");
  const trigger = header?.querySelector("button[aria-label='Notes options']");
  const visibleFolder = notes.querySelector("[aria-label='Folder name']");
  let layer: NotesLayer;
  let scope: Element;
  if (seen.layer !== undefined) {
    if (root.id === "" || root.id !== trigger?.getAttribute("aria-controls")
      || !root.matches("[role='menu'][data-state='open']")) return undefined;
    layer = "notes-options";
    scope = root;
  } else {
    if (seen.heading !== "Notes" || !root.contains(notes) || !header) return undefined;
    const draft = visibleFolder?.closest("[data-alpha-notes-new-folder]");
    if (visibleFolder && !draft) return undefined;
    layer = draft ? "notes-folder-draft" : "notes-list";
    scope = draft ?? header;
  }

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

/** One-use handles for a currently visible, explicitly admitted standalone view. */
export function exposeThinWebScreen(node: HTMLElement, view: string): (() => void) | undefined {
  const host = node.ownerDocument.defaultView;
  if (!host || view !== "Notes") return undefined;
  const surface: Window & { alphaThinScreen?: ThinWebScreenBridge } = host;
  const current = () => node.isConnected && node.ownerDocument.visibilityState === "visible" ? displayedNotes(node) : undefined;
  let revision = 0;
  let offered: { readonly displayed: Displayed; readonly expires: number; readonly handles: ReadonlyMap<string, Target> } | undefined;
  const observer = new MutationObserver(() => { offered = undefined; });
  const retire = () => { offered = undefined; observer.takeRecords(); };
  observer.observe(node, { subtree: true, childList: true, attributes: true,
    attributeFilter: ["aria-controls", "aria-disabled", "aria-expanded", "aria-hidden", "data-alpha-sensitive", "data-screen-withheld",
      "data-screen-withheld-view", "data-state", "disabled", "hidden", "inert"] });
  node.ownerDocument.addEventListener("visibilitychange", retire);

  const bridge: ThinWebScreenBridge = {
    read() {
      retire();
      const displayed = current();
      if (!displayed) return null;
      const handles = new Map(displayed.targets.map((target) => [host.crypto.randomUUID(), target]));
      const controls = Array.from(handles, ([id, { behavior: { role, label } }]) => ({ id, role, label }));
      const offer: Offer | undefined = controls.length === 0 ? undefined : {
        protocol: "ai.alphacompute.screen.v1", view: "notes", layer: displayed.layer, revision: ++revision, controls,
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
      return current()?.layer === action.next ? "applied" : "uncertain";
    },
  };
  surface.alphaThinScreen = bridge;
  return () => {
    retire();
    observer.disconnect();
    node.ownerDocument.removeEventListener("visibilitychange", retire);
    if (surface.alphaThinScreen === bridge) delete surface.alphaThinScreen;
  };
}
