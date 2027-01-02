// spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
import { screenControlRun, type ScreenControl } from "@elizaos/agent";
import { choiceOptionReadback, closedChoice } from "@repo/ui";
import { useRef, useState } from "react";
import { flushSync } from "react-dom";
import { available, initial, type View } from "../../gen/app__shell.ts";
import type { CameraCaptureDescriptor } from "../platform/index.vibe";
import { onImageCheck } from "../shell/index.vibe";
import { bindScreenControlVisit, bindScreenFill, cameraSettingOf, isScreenTargetProtected, layerVisit, prepareHtmlScreenFill, prepareOwnedScreenFill, pressElement, sameScreenRoot, scanPageMoveOf, screenControlVisit, screenFieldEdit, screenFullyVisible, screenObserveOnly, screenSpot, screenWithheld, seeScreen, walletPassDetailLayer, walletPassDraftLayer, walletReceiveLayer, walletSectionsLayer, walletTransferDraftLayer, workflowRepeatValue, type SeenControl, type SeenScreen } from "./screen-dom.ts";

type OfferedControl = Pick<ScreenControl, "role" | "label" | "disabled" | "consequence" | "value"> & { readonly id?: string };
type Offer = { readonly protocol: "ai.alphacompute.screen.v1"; readonly view: string; readonly layer: string; readonly revision: number; readonly controls: readonly OfferedControl[] };
type ReviewOffer = Pick<Offer, "layer" | "revision"> & { readonly controls: readonly { readonly id: string; readonly label: string }[] };
type Outcome = "applied" | "refused" | "uncertain" | "pending";
type Prepared = { readonly status: "prepared"; readonly reviewNonce: string; readonly reviewTitle: string; readonly reviewDetail: string };
type PrepareOutcome = Prepared | "pending" | "refused";
type ReviewPlan = {
  readonly title: string;
  readonly detail: string;
  readonly perform: (current: () => Promise<boolean>) => Promise<Exclude<Outcome, "pending"> | ((anchor: Element) => boolean)>;
};
type ReviewBinding = { readonly draft: object; readonly prepare: () => Promise<ReviewPlan | undefined> };
type ConfirmPress = (press: (dispatch?: () => void) => boolean, current: () => boolean) => Promise<boolean | (() => boolean)>;
type Confirmation = { readonly witness: string; readonly confirm: ConfirmPress };
type CameraCaptureBinding = { readonly visit: string; readonly capture: () => CameraCaptureDescriptor | undefined };
type CameraReturnBinding = { readonly witness: string; readonly press: (nonce: string) => Promise<boolean> };
type DestinationReadback = () => ((anchor: Element) => boolean) | undefined;
type Destination = {
  readonly capture: DestinationReadback;
  readonly source?: string | object;
  readonly settlement?: "local-draft" | "read" | "layout";
  readonly alternateLayer?: string;
};
type Press = { readonly kind: "navigation"; readonly layer: string; readonly witness: string | null; readonly destination: Destination | undefined }
  | { readonly kind: "openChoice"; readonly choice: NonNullable<ReturnType<typeof closedChoice>> }
  | { readonly kind: "selection"; readonly element: HTMLElement; readonly value: ScreenControl["value"] };
type Action = { readonly kind: "fill"; readonly value: ScreenControl["value"]; readonly visit?: object; readonly edit: symbol } | Press
  | { readonly kind: "confirmation"; readonly binding: Confirmation }
  | { readonly kind: "cameraCapture"; readonly binding: CameraCaptureBinding }
  | { readonly kind: "cameraReturn"; readonly binding: CameraReturnBinding };
type Target = { readonly seen: SeenControl; readonly spot: string; readonly action: Action; readonly ownerReview: boolean };
type SuiteControl = SeenControl & { readonly choice?: ReturnType<typeof closedChoice> };
type Displayed = { readonly seen: SeenScreen; readonly anchor: Element; readonly layer: string; readonly visit?: number; readonly controls: readonly SuiteControl[] };
type ScreenVisit = Pick<Displayed, "anchor" | "layer" | "visit"> & { readonly seen: Pick<SeenScreen, "root" | "panel"> };
type Readback = {
  readonly id: string;
  readonly expires: number;
  result: { readonly kind: "checking"; readonly confirmed: (screen: Displayed) => boolean; readonly source?: ScreenVisit }
    | { readonly kind: "applied"; readonly visit: ScreenVisit };
};

export const automationDraftLayer = "workflows-automation-draft";
export const workflowRenameEditedLayer = "workflows-rename-edited";
export const inboxResponseLayers = { Reply: "inbox-reply", ReplyAll: "inbox-reply-all", Forward: "inbox-forward" } as const;
const inboxResponses: ReadonlySet<string> = new Set(Object.values(inboxResponseLayers));
const layerMarker = "data-alpha-suite-layer";
const controlMarker = "data-alpha-suite-control";
const rowSelector = "[data-alpha-suite-row]";
const descriptionMarker = "data-alpha-suite-describe";
const readinessMarker = "data-alpha-suite-ready";
const notesScopeBoundary = `[${layerMarker}],[${descriptionMarker}],[${readinessMarker}],` +
  "[data-alpha-sensitive],[data-alpha-draft],[data-screen-withheld],[data-screen-withheld-view],[role='dialog']";
const actionTurnLimitMillis = 180_000;
const maxOfferBytes = 8_192;
const maxControls = 60;
const checklistItemLabel = /^Item(?: \((?:[2-9]|[1-9][0-9]{1,8})\))?$/u;
const checklistTickLabel = /^(?:Check|Uncheck) item [1-9][0-9]{0,8}$/u;
const reviews = new WeakMap<Element, ReviewBinding>();
const confirmations = new WeakMap<Element, Confirmation>();
const destinations = new WeakMap<Element, Destination>();
const cameraCaptures = new WeakMap<Element, CameraCaptureBinding>();
const cameraReturns = new WeakMap<HTMLButtonElement, CameraReturnBinding>();

/** Binds an already saved capture to its visible Camera thumbnail. The descriptor stays on the phone. */
export function suiteCameraCapture(element: HTMLButtonElement, visit: string, capture: CameraCaptureBinding["capture"]): () => void {
  const binding = { visit, capture };
  cameraCaptures.set(element, binding);
  return () => { if (cameraCaptures.get(element) === binding) cameraCaptures.delete(element); };
}

/** Binds the exact borrowed viewer's Back button to its one-use native return witness. */
export function suiteCameraReturn(element: HTMLButtonElement, witness: string, press: CameraReturnBinding["press"]): () => void {
  const binding = { witness, press };
  cameraReturns.set(element, binding);
  return () => { if (cameraReturns.get(element) === binding) cameraReturns.delete(element); };
}

/** Binds the mounted destination to the control. An exact source keeps the binding current through an equivalent redraw. */
export function suiteScreenDestination(
  element: HTMLElement, capture: DestinationReadback, source?: Destination["source"], settlement?: Destination["settlement"],
  alternateLayer?: Destination["alternateLayer"],
): () => void {
  const binding = { capture, source, settlement, alternateLayer };
  destinations.set(element, binding);
  return () => { if (destinations.get(element) === binding) destinations.delete(element); };
}

/** Reuses the owner's local search. Only the mounted query revision can edit or clear the list. */
export function suiteListSearch({ layer, visit, query, change, current }: {
  readonly layer: "notes-list" | "workflows-list";
  readonly visit: object;
  readonly query: string;
  readonly change: (value: string) => void;
  readonly current: () => boolean;
}) {
  const field = (input: HTMLInputElement | null) => {
    if (!input) return;
    const release = bindScreenControlVisit(input, visit);
    const unbind = bindScreenFill(input, (value) => {
      if (value.length > 4_000 || /[\p{Cc}\p{Cs}\u2028\u2029]/u.test(value) || input.value !== query || !current()) return undefined;
      return { apply: () => change(value), confirmed: () => current() && input.value === value };
    });
    return () => { unbind(); release(); };
  };
  const clear = (button: HTMLButtonElement | null) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const list = button.closest(`[${layerMarker}='${layer}']`);
      const input = list?.querySelector<HTMLInputElement>(`input[type="search"][${controlMarker}]`);
      if (!input || !query || input.value !== query || screenControlVisit(input) !== visit || !current()) return undefined;
      return (anchor) => anchor === list && current() && anchor.contains(input) && input.value === "" && !button.isConnected;
    }, visit);
  };
  return {
    field: { ref: field, "data-alpha-suite-control": "", "data-screen-value-withheld": "", "data-screen-fully-visible": "" },
    clear: { ref: clear, "data-alpha-suite-control": layer, "data-screen-fully-visible": "", "data-consequence": "none" as const },
  };
}

/** Offers a menu opener and confirms its own visible panel on the same visit. */
export function suiteScreenMenu({ layer, source, current }: {
  readonly layer: "clock-options" | "inbox-message-actions" | "photos-viewer-actions" | "slack-options" | "slack-conversation-options" | "telegram-options";
  readonly source: NonNullable<Destination["source"]>;
  readonly current: (trigger: HTMLButtonElement) => boolean;
}) {
  const ref = (trigger: HTMLButtonElement | null) => {
    if (!trigger) return;
    return suiteScreenDestination(trigger, () => {
      if (trigger.getAttribute("aria-expanded") !== "false" || !screenFullyVisible(trigger) || !current(trigger)) return undefined;
      return (menu) => trigger.isConnected && trigger.getAttribute("aria-expanded") === "true"
        && menu.id !== "" && trigger.getAttribute("aria-controls") === menu.id
        && menu.matches("[data-state='open']:is([role='menu'],[role='dialog'][data-alpha-menu-dialog])")
        && screenFullyVisible(menu) && current(trigger);
    }, source, layer === "clock-options" || layer === "inbox-message-actions" ? "layout" : undefined);
  };
  return {
    trigger: { ref, [controlMarker]: layer },
    menu: { [layerMarker]: layer, [descriptionMarker]: "" },
  };
}

/** An untouched local sheet can return only to the empty composer that opened it. */
export function useChatSheet(
  layer: "slack-info" | "slack-attachments" | "telegram-attachments" | "messages-attachments",
  visit: string | undefined,
  current: () => boolean,
) {
  const composer = layer === "messages-attachments" ? "messages-conversation"
    : layer === "telegram-attachments" ? "telegram-composer" : "slack-composer";
  const trigger = useRef<HTMLButtonElement | null>(null);
  const close = useRef<HTMLButtonElement | null>(null);
  const capture = (button: HTMLButtonElement | null) => {
    const chat = button?.closest(`[${layerMarker}='${composer}']`);
    const field = chat?.querySelector<HTMLTextAreaElement>(`textarea[${controlMarker}]`);
    if (!button || !chat || !field || field.value !== "" || button.disabled || button.getAttribute(controlMarker) !== layer
      || visit === undefined || !current()) return undefined;
    return { visit, chat, button, field };
  };
  type Source = NonNullable<ReturnType<typeof capture>>;
  const [opened, setOpened] = useState<Source | "owner">();
  const same = (source: Source) => source.visit === visit && source.chat.isConnected && source.chat.contains(source.button)
    && source.chat.contains(source.field) && !source.button.disabled && source.field.value === "" && current();
  const bindTrigger = (button: HTMLButtonElement | null) => {
    trigger.current = button;
    if (!button) return;
    const unbind = suiteScreenDestination(button, () => {
      const source = capture(button);
      if (!source) return undefined;
      return (anchor) => same(source) && anchor.matches("[role='dialog'][data-state='open']")
        && close.current !== null && anchor.contains(close.current) && screenFullyVisible(close.current);
    }, visit);
    return () => { trigger.current = null; unbind(); };
  };
  const bindClose = (button: HTMLButtonElement | null) => {
    close.current = button;
    if (!button || !opened || opened === "owner") return;
    const unbind = suiteScreenDestination(button, () => {
      const sheet = button.closest("[role='dialog'][data-state='open']");
      if (!sheet || !same(opened)) return undefined;
      return (anchor) => !sheet.isConnected && anchor === opened.chat && same(opened)
        && opened.field.hasAttribute(controlMarker) && opened.button.getAttribute(controlMarker) === layer;
    }, opened);
    return () => { close.current = null; unbind(); };
  };
  return {
    open: opened !== undefined,
    onOpen: () => setOpened(capture(trigger.current) ?? "owner"),
    onOwnerOpen: () => setOpened("owner"),
    onClose: () => setOpened(undefined),
    trigger: !opened && visit !== undefined ? { ref: bindTrigger, [controlMarker]: layer } : undefined,
    close: opened && opened !== "owner" && opened.visit === visit
      ? { layer, button: { ref: bindClose, [controlMarker]: composer }, takeOver: () => setOpened("owner") } : undefined,
  };
}

/** The drawn row still occupies its captured position in this suite layer. */
export function suiteScreenRowAt(layer: Element, row: Element, index: number): boolean {
  return layer.querySelectorAll(rowSelector).item(index) === row && screenFullyVisible(row);
}

/** The mounted control's own handler. A returned readback waits for the same screen to show its outcome. */
export function suiteScreenConfirmation(element: HTMLButtonElement, witness: string, confirm: ConfirmPress): () => void {
  const binding: Confirmation = { witness, confirm };
  confirmations.set(element, binding);
  return () => { if (confirmations.get(element) === binding) confirmations.delete(element); };
}

/** Binds the actual confirm control to its rendered owner draft and one existing owner action. */
export function suiteScreenReview(element: HTMLElement, draft: object, prepare: ReviewBinding["prepare"]): () => void {
  const binding: ReviewBinding = { draft, prepare };
  reviews.set(element, binding);
  return () => { if (reviews.get(element) === binding) reviews.delete(element); };
}

export interface SuiteWebScreenBridge {
  read(): { readonly labels?: readonly string[]; readonly offer?: Offer; readonly reviewOffer?: ReviewOffer } | null;
  perform(id: string, value?: string, reviewed?: true): Outcome;
  status(id: string): Outcome;
  prepare(id: string): PrepareOutcome;
  reviewStatus(id: string): PrepareOutcome;
  commit(nonce: string): Outcome;
  prepareCameraCapture(id: string): CameraCaptureDescriptor | null;
  cameraCaptureCurrent(id: string): boolean;
  performCameraReturn(id: string, nonce: string): "pending" | "refused";
}

// spec/app/maps/index.md, "Story: Look at a place"
export function sheetAtRest(root: HTMLElement, pane: HTMLElement) {
  const sheet = pane.getBoundingClientRect();
  return pane.offsetParent === root && sheet.height > 0 && Math.abs(sheet.bottom - root.getBoundingClientRect().bottom) <= 1;
}

function shown(node: HTMLElement, view: string): Displayed | undefined {
  const seen = seeScreen(node.ownerDocument);
  const root = seen?.root;
  if (!seen || !root || !node.contains(root)
    || (view === "wallet" && seen.layer !== walletSectionsLayer && seen.layer !== walletPassDraftLayer
      && seen.layer !== walletPassDetailLayer && seen.layer !== walletReceiveLayer && seen.layer !== walletTransferDraftLayer)) return undefined;
  const anchor = root.hasAttribute(layerMarker) ? root : seen.layer === undefined ? Array.from(root.querySelectorAll(`[${layerMarker}]`))
    .filter((entry) => entry.closest("[hidden],[inert],[aria-hidden='true'],[data-state='closed']") === null
      && (entry.checkVisibility?.() ?? entry.getClientRects().length > 0)).at(-1) : undefined;
  const layer = anchor?.getAttribute(layerMarker);
  if (!anchor || !layer || !layer.startsWith(`${view}-`) || !/^[a-z][a-z0-9-]{0,79}$/u.test(layer)) return undefined;
  if (layer === "maps-place" && (!(anchor instanceof HTMLElement) || !anchor.parentElement?.matches("section[aria-label='Maps']")
    || !sheetAtRest(anchor.parentElement, anchor))) return undefined;
  if (view === "reminders" && anchor.getAttribute("aria-busy") === "true") return undefined;
  if (anchor.getAttribute(descriptionMarker) === "notice" && !screenFullyVisible(anchor)) return undefined;
  const visit = seen.layer === undefined ? undefined : layerVisit(root);
  if (seen.layer !== undefined && visit === undefined) return undefined;
  const listbox = anchor.getAttribute("role") === "listbox" ? anchor.getBoundingClientRect() : undefined;
  const inView = seen.controls.filter(({ element, near }) => {
    if (!near || !anchor.contains(element) || !element.hasAttribute(controlMarker) || isScreenTargetProtected(element)) return false;
    const row = element.closest(rowSelector);
    if (row !== null && !screenFullyVisible(row)) return false;
    if (listbox === undefined) return true;
    const box = element.getBoundingClientRect();
    return box.left < listbox.right && box.right > listbox.left && box.top < listbox.bottom && box.bottom > listbox.top;
  });
  const visible = (layer === "notes-list" || layer === "workflows-list") && !inView.some(({ element }) => element.matches("input[type='search']"))
    ? inView.filter(({ control, sharedLabel }) => (sharedLabel ?? control.label) !== "Clear search")
    : inView;
  const close = layer === "maps-place" && anchor.matches("section[aria-label='Place details'][data-alpha-maps-place-visit]")
    && visible.find(({ control, element }) => control.role === "button" && control.label === "Close place" && !control.disabled
      && screenFullyVisible(element));
  if (close) {
    const credits = seen.controls.find(({ element, near, control }) => near && control.role === "button" && control.label === "Map credits"
      && element.matches("button[data-alpha-suite-control='maps-credits'][aria-expanded='false']")
      && element.closest("section[aria-label='Maps']") === anchor.parentElement && destinations.has(element)
      && !isScreenTargetProtected(element) && screenFullyVisible(element));
    if (credits) visible.push(credits);
    const back = seen.controls.find(({ element, near, control }) => near && control.role === "button" && control.label === "Back"
      && element.matches("form[role='search'] > button[data-alpha-suite-control]")
      && element.closest("section[aria-label='Maps']") === anchor.parentElement && destinations.has(element)
      && element.getAttribute(controlMarker) === close.element.getAttribute(controlMarker)
      && !isScreenTargetProtected(element) && screenFullyVisible(element));
    if (back) visible.push(back);
  } else if (layer === "maps-place") {
    const share = visible.findIndex(({ control }) => control.label === "Share");
    if (share >= 0) visible.splice(share, 1);
  }
  const controls = layer !== "clock-alarm-draft" || seen.partial ? visible : visible.flatMap((field): SuiteControl[] => {
    const { control, element } = field;
    if (control.role !== "field" || control.disabled || control.consequence !== undefined || field.sharedLabel !== undefined
      || screenObserveOnly(element) || screenControlVisit(element) === false) return [field];
    const choice = closedChoice(element);
    if (!choice || seen.controls.some((other) => other !== field && (other.sharedLabel ?? other.control.label) === control.label)) return [field];
    return [field, { ...field, choice, control: { role: "button", label: control.label } }];
  });
  return { seen, anchor, layer, ...(visit === undefined ? {} : { visit }), controls: controls.slice(0, maxControls) };
}

function actionOf({ control, element, choice }: SuiteControl, ownerReview: boolean): Action | undefined {
  if (screenObserveOnly(element) || screenControlRun(control, ownerReview) !== "ControlRunsNow") return undefined;
  if (choice !== undefined) return { kind: "openChoice", choice };
  if (control.role === "field") {
    const visit = screenControlVisit(element);
    return visit !== false ? { kind: "fill", value: control.value, visit, edit: screenFieldEdit(element) } : undefined;
  }
  const cameraCapture = cameraCaptures.get(element);
  if (cameraCapture !== undefined) return { kind: "cameraCapture", binding: cameraCapture };
  const cameraReturn = element instanceof HTMLButtonElement ? cameraReturns.get(element) : undefined;
  if (cameraReturn !== undefined) return { kind: "cameraReturn", binding: cameraReturn };
  const binding = confirmations.get(element);
  if (binding !== undefined || cameraSettingOf(element) !== null) {
    return binding !== undefined && control.value !== "selected" ? { kind: "confirmation", binding } : undefined;
  }
  const next = element.getAttribute(controlMarker);
  if (next) return { kind: "navigation", layer: next, witness: element.getAttribute(readinessMarker), destination: destinations.get(element) };
  if (((control.role === "option" || control.role === "tab") && control.value !== "selected") || control.role === "toggle"
    || (element.tagName === "SUMMARY" && (control.value === "expanded" || control.value === "collapsed"))) {
    return { kind: "selection", element, value: control.value };
  }
  return undefined;
}

function preparedConsequence(view: string, layer: string, label: string): "destructive" | "outward" {
  return (view === "workflows" && layer === "workflows-generated-draft" && label === "Use draft")
    || (view === "clock" && layer === "clock-city-options" && label === "Remove")
    || (view === "clock" && layer === "clock-alarm-edit" && label === "Cancel") ? "destructive" : "outward";
}

function sameAction(one: Action, other: Action): boolean {
  if (one.kind === "openChoice") return other.kind === one.kind && other.choice.owner === one.choice.owner;
  if (one.kind === "cameraCapture") return other.kind === one.kind && other.binding.visit === one.binding.visit;
  if (one.kind === "confirmation" || one.kind === "cameraReturn") return other.kind === one.kind && other.binding.witness === one.binding.witness;
  if (one.kind === "navigation") {
    if (other.kind !== one.kind || other.layer !== one.layer || other.witness !== one.witness) return false;
    const previous = one.destination;
    const current = other.destination;
    if (previous?.settlement !== current?.settlement || previous?.alternateLayer !== current?.alternateLayer) return false;
    return previous?.source !== undefined || current?.source !== undefined
      ? previous?.source === current?.source
      : previous?.capture === current?.capture;
  }
  if (one.kind === "selection") return other.kind === one.kind && other.element === one.element && other.value === one.value;
  return other.kind === one.kind && other.value === one.value && other.visit === one.visit && other.edit === one.edit;
}

function pressedOn(screen: Displayed, press: Press, from: Displayed): boolean {
  if (press.kind === "openChoice") return press.choice.opened(screen.seen.root);
  if (press.kind === "navigation") {
    return (screen.layer === press.layer || screen.layer === press.destination?.alternateLayer) && (press.witness === null
      || (screen.anchor === from.anchor && screen.anchor.getAttribute(readinessMarker) === press.witness));
  }
  const current = screen.controls.find(({ element }) => element === press.element);
  return current !== undefined && current.control.value !== press.value;
}

function storedNotesLabels(displayed: Displayed): readonly string[] | undefined {
  if (displayed.layer !== "notes-list") return undefined;
  const header = displayed.anchor.querySelector("header");
  const labels = displayed.seen.controls.flatMap(({ control, element, near }) => near && header?.contains(element) && control.role === "button"
    && (control.label === "Notes options" || control.label === "New note") ? [control.label] : []);
  return ["Notes", ...new Set(labels)];
}

function prepareField(view: string, layer: string, live: SuiteControl, value: string, reviewed: boolean) {
  const hasLineFeedOrTab = /[\t\n]/u.test(value);
  if (hasLineFeedOrTab && !(live.element instanceof HTMLTextAreaElement)) return null;
  const owned = prepareOwnedScreenFill(live.element, value);
  if (owned === null) return null;
  if (view === "inbox" && (layer === "inbox-compose" || inboxResponses.has(layer))) {
    const message = live.control.label === "Message";
    if (!owned?.retainedField || (hasLineFeedOrTab && !message)
      || (!reviewed && (layer !== "inbox-compose" || (!message && live.control.label !== "Subject")))) return null;
  } else if (hasLineFeedOrTab && owned !== undefined && (!owned.acceptsTab || value.includes("\n"))) return null;
  if (view === "messages" && reviewed && !owned?.retainedField) return null;
  return owned;
}

function ownerReviewConsequence(view: string, layer: string, { role, label }: ScreenControl): ScreenControl["consequence"] {
  if (view === "inbox" && (layer === "inbox-compose" || inboxResponses.has(layer)) && role === "field"
    && (label === "To" || label === "Cc" || label === "Bcc")) return "outward";
  if (view === "inbox" && inboxResponses.has(layer) && role === "field" && (label === "Subject" || label === "Message")) return "destructive";
  if (view === "inbox" && (layer === "inbox-search" || layer === "inbox-list") && role === "button"
    && /^Open email in position [1-9][0-9]{0,8}$/u.test(label)) return "destructive";
  if (view === "reminders" && layer === "reminders-task-list" && role === "button"
    && /^Select list in position (?:[1-9]|[12][0-9]|3[0-2])$/u.test(label)) return "destructive";
  if (view === "clock" && layer === "clock-alarm-edit" && role === "field" && label === "Alarm label") return "destructive";
  if (view === "workflows" && layer === workflowRenameEditedLayer
    && ((role === "field" && label === "Workflow name") || (role === "button" && label === "Cancel"))) return "destructive";
  if (view === "workflows" && layer === automationDraftLayer
    && ((role === "field" && (label === "Name" || label === "Instructions" || label === "Time"))
      || (role === "button" && label === "Cancel"))) return "destructive";
  if (view === "contacts" && (layer === "contacts-new" || layer === "contacts-edit") && role === "button" && label === "Cancel") return "destructive";
  if (view === "notes" && (layer === "notes-editor" || layer === "notes-checklist-draft") && role === "button" && label === "Done") return "destructive";
  if (view === "notes" && layer === "notes-checklist-draft" && role === "button"
    && (label === "Back to notes" || label === "Turn into text")) return "destructive";
  if (view === "notes" && layer === "notes-checklist-draft" && role === "field"
    && (label === "Title" || checklistItemLabel.test(label))) return "outward";
  if (view === "notes" && layer === "notes-checklist-draft" && role === "toggle" && checklistTickLabel.test(label)) return "destructive";
  if (view === "notes" && layer === "notes-editor") {
    if (role === "field" && (label === "Title" || label === "Note")) return "outward";
    if (role === "button" && label === "Back to notes") return "destructive";
  }
  if (view === "files" && layer === "files-scan-document" && role === "button" && scanPageMoveOf(label) !== undefined) return "destructive";
  if (view === "maps" && layer === "maps-place-name" && role === "field" && label === "Place name") return "destructive";
  if (view === "messages" && (layer === "messages-conversation" || layer === "messages-new") && role === "field" && label === "Message") return "destructive";
  return undefined;
}

function isMessageComposer(view: string, layer: string): boolean {
  return (view === "slack" && layer === "slack-composer") || (view === "telegram" && layer === "telegram-composer");
}

function messageField({ control, element }: SeenControl): boolean {
  return control.role === "field" && element instanceof HTMLTextAreaElement && element.placeholder === "Message";
}

const composerBacks = new Map([
  ["telegram", { label: "Back to chats", layer: "telegram-chat-filters" }],
  ["slack", { label: "Back to conversations", layer: "slack-sections" }],
]);

function composerControl(view: string, seen: SeenControl): boolean {
  if (messageField(seen)) return true;
  const back = composerBacks.get(view);
  const destination = seen.element.getAttribute(controlMarker);
  return seen.control.role === "button" && destinations.has(seen.element)
    && ((back !== undefined && seen.control.label === back.label && destination === back.layer)
      || (seen.control.label === "Attach media" && destination === view + "-attachments")
      || (view === "slack" && seen.control.label === "Conversation info" && destination === "slack-info")
      || (view === "telegram" && seen.control.label === "Chat options" && destination === "telegram-chat-options")
      || (view === "slack" && seen.control.label === "Conversation options" && destination === "slack-conversation-options"));
}

function draftValues(displayed: Displayed): string {
  return JSON.stringify(displayed.controls.flatMap(({ control, element }) =>
    control.role === "field" && (element instanceof HTMLInputElement || element instanceof HTMLTextAreaElement)
      ? [{ label: control.label, value: element.value }] : []));
}

function matchesVisit(screen: Displayed, visit: ScreenVisit): boolean {
  return screen.anchor === visit.anchor && screen.layer === visit.layer
    && screen.visit === visit.visit && sameScreenRoot(screen.seen, visit.seen);
}

function notesNeighborsChanged(shelf: Element, button: Element, record: MutationRecord): boolean {
  if (!shelf.contains(record.target) || button.contains(record.target)) return false;
  if (record.type === "attributes") return record.attributeName === controlMarker
    && ((record.target instanceof HTMLButtonElement && record.target.hasAttribute("data-alpha-notes-row"))
      || ((record.target instanceof HTMLInputElement || record.target instanceof HTMLButtonElement)
        && record.target.closest("[data-alpha-notes-search]") !== null));
  return record.type === "childList"
    && [...record.addedNodes, ...record.removedNodes].every((entry) =>
      !(entry instanceof Element) || (!entry.contains(button) && !entry.matches(notesScopeBoundary)
        && entry.querySelector(notesScopeBoundary) === null));
}

type SuiteWebScreenRead = NonNullable<ReturnType<SuiteWebScreenBridge["read"]>>;
type ReviewTarget = { readonly seen: SeenControl; readonly binding: ReviewBinding };
type Capture = {
  readonly displayed: Displayed;
  readonly expires: number;
  readonly handles: ReadonlyMap<string, Target>;
  readonly review: ReadonlyMap<string, ReviewTarget>;
  readonly draft?: string;
  readonly retained?: { readonly handle: readonly [string, Target]; readonly unaffected: (record: MutationRecord) => boolean };
};

// spec/app/notes/index.md, "Opening Notes, or trying again, reads the owner's notes"
function emptyNotesRefresh({ displayed, handles }: Capture, records: readonly MutationRecord[]): boolean {
  if (displayed.layer !== "notes-list") return false;
  const button = Array.from(handles.values()).find(({ seen, action, ownerReview }) =>
    !ownerReview && seen.control.label === "New note" && action.kind === "navigation" && action.layer === "notes-editor")?.seen.element;
  const group = button?.parentElement;
  return !!group?.hasAttribute("data-alpha-notes-empty-actions") && displayed.anchor.contains(group)
    && records.every(({ type, target, attributeName }) => type === "attributes" && target instanceof HTMLButtonElement
      && target.parentElement === group && (attributeName === "disabled" || (target === button && attributeName === controlMarker)));
}

function retainedNavigation({ anchor, layer }: Displayed, handles: ReadonlyMap<string, Target>): Capture["retained"] {
  if (layer !== "notes-list" && layer !== "slack-new-dm") return undefined;
  const notes = layer === "notes-list";
  const handle = Array.from(handles).find(([, { seen, action, ownerReview }]) =>
    !ownerReview && seen.control.role === "button" && action.kind === "navigation"
    && (notes ? seen.control.label === "Notes options" && action.layer === "notes-options"
      : seen.control.label === "Close new message" && action.layer === "slack-sections"));
  if (!handle) return undefined;
  const button = handle[1].seen.element;
  if (notes) return { handle, unaffected: (record) => notesNeighborsChanged(anchor, button, record) };
  const people = anchor.querySelector("[data-alpha-slack-people][data-screen-withheld]");
  if (!people || people.contains(button)) return undefined;
  return { handle, unaffected: (record) => record.type === "childList" && anchor.contains(people) && people.contains(record.target) };
}

const publicTabSelections: ReadonlyMap<string, readonly string[]> = new Map([
  ["browser-library", ["Bookmarks", "History"]],
  ["clock-world", ["World"]],
  ["clock-alarms", ["Alarms"]],
  ["clock-timers", ["Timers"]],
  ["clock-stopwatch", ["Stopwatch"]],
  ["phone-tabs", ["Recents", "Keypad"]],
  ["phone-keypad", ["Keypad"]],
  ["photos-sections", ["Library", "Albums"]],
  ["slack-sections", ["All", "Unread", "Mentions", "Channels", "DMs"]],
  ["telegram-chat-filters", ["All", "Unread", "Personal", "Groups", "Channels"]],
]);

function selectedPublicTab({ layer, seen }: Displayed): SeenControl | undefined {
  const labels = publicTabSelections.get(layer);
  if (!labels || seen.partial) return undefined;
  const [tab, second] = seen.controls.filter(({ control }) => control.role === "tab" && control.value === "selected");
  if (!tab || second || tab.sharedLabel !== undefined || tab.control.disabled || tab.control.consequence !== undefined
    || tab.element.getAttribute(controlMarker) !== "" || tab.element.hasAttribute("data-screen-value-withheld")) return undefined;
  return labels.includes(tab.control.label) ? tab : undefined;
}

function buildSuiteRead(
  host: Window,
  wireView: string,
  displayed: Displayed,
  revision: number,
): { readonly capture: Capture | undefined; readonly response: SuiteWebScreenRead } {
  const labels = wireView === "notes" ? storedNotesLabels(displayed) : undefined;
  const handles = new Map<string, Target>();
  const review = new Map<string, ReviewTarget>();
  const messageComposer = isMessageComposer(wireView, displayed.layer);
  const selectedTab = selectedPublicTab(displayed);
  const controls = displayed.controls.map((seen): OfferedControl => {
    const { role, disabled } = seen.control;
    if (displayed.layer === "clock-timers" && role === "button"
      && seen.element.matches("button[data-screen-observe-only][data-screen-label]")) {
      return { role: "option", label: seen.control.label, ...(disabled ? { disabled } : {}) };
    }
    const draftField = messageComposer && messageField(seen);
    const label = draftField ? "Message" : seen.control.label;
    const reviewed = draftField ? "destructive" : ownerReviewConsequence(wireView, displayed.layer, seen.control);
    const consequence = reviewed ?? seen.control.consequence;
    const selected = seen === selectedTab || (wireView === "wallet" && displayed.layer === walletSectionsLayer && seen.control.value === "selected");
    const action = selected ? undefined : actionOf(seen, reviewed !== undefined);
    const id = action ? host.crypto.randomUUID() : undefined;
    if (action && id) handles.set(id, { seen, spot: screenSpot(displayed.seen, seen), action, ownerReview: reviewed !== undefined });
    const binding = role === "button" && consequence === preparedConsequence(wireView, displayed.layer, label)
      && screenControlRun(seen.control, true) === "ControlRunsNow"
      ? reviews.get(seen.element) : undefined;
    if (binding) review.set(host.crypto.randomUUID(), { seen, binding });
    const repeat = action?.kind === "confirmation" ? workflowRepeatValue(wireView, displayed.layer, seen.control) : undefined;
    const value = selected ? "selected" : repeat;
    return { role, label, ...(disabled === undefined ? {} : { disabled }), ...(consequence === undefined ? {} : { consequence }),
      ...(value === undefined ? {} : { value }),
      ...(id === undefined ? {} : { id }) };
  });
  const candidate: Offer = { protocol: "ai.alphacompute.screen.v1", view: wireView, layer: displayed.layer, revision, controls };
  while (controls.length > 0 && new TextEncoder().encode(JSON.stringify(candidate)).byteLength > maxOfferBytes) {
    const removed = controls.pop();
    if (removed?.id) handles.delete(removed.id);
  }
  const offer = controls.length > 0 || displayed.anchor.hasAttribute(descriptionMarker) ? candidate : undefined;
  const reviewControls = Array.from(review, ([id, target]) => ({ id, label: target.seen.control.label }))
    .filter(({ label }) => controls.some((control) => control.label === label && control.role === "button" && !control.disabled
      && control.consequence === preparedConsequence(wireView, displayed.layer, label)));
  const alarmReview = wireView === "clock" && displayed.layer === "clock-alarm-edit";
  const reviewLabels = new Set(reviewControls.map(({ label }) => label));
  const admitsReviews = alarmReview
    ? reviewControls.length > 0 && reviewLabels.size === reviewControls.length
      && Array.from(reviewLabels).every((label) => label === "Cancel" || label === "Save")
    : reviewControls.length === 1;
  const reviewOffer = offer === undefined || !admitsReviews ? undefined : { revision: offer.revision, layer: offer.layer, controls: reviewControls };
  const draft = Array.from(handles.values()).some(({ ownerReview }) => ownerReview) ? draftValues(displayed) : undefined;
  const retained = retainedNavigation(displayed, handles);
  const capture = offer === undefined ? undefined : {
    displayed, expires: host.performance.now() + actionTurnLimitMillis, handles, review: reviewOffer ? review : new Map(),
    ...(draft === undefined ? {} : { draft }),
    ...(retained === undefined ? {} : { retained }),
  };
  const response = { ...(labels === undefined ? {} : { labels }), ...(offer === undefined ? {} : { offer }), ...(reviewOffer === undefined ? {} : { reviewOffer }) };
  return { capture, response };
}

/** Retire old offers synchronously and withhold controls until the latest provisioning check succeeds. */
function watchSuiteView(node: HTMLElement, view: View, host: Window, leave: () => void) {
  const wireView = view.toLowerCase();
  let checking: (() => void) | undefined;
  const current = () => {
    if (!node.isConnected || node.dataset.alphaView !== view || node.ownerDocument.visibilityState !== "visible") return undefined;
    const display = shown(node, wireView);
    return checking === undefined || display?.layer === `${wireView}-image-unavailable` ? display : undefined;
  };
  const recheck = (change: Event) => {
    leave();
    checking?.();
    checking = onImageCheck(change, (image, contacts) => {
      if (available({ ...initial, image, contacts }, view)) checking = undefined;
    });
  };
  const imageOnly = !available(initial, view);
  let visible = node.ownerDocument.visibilityState === "visible";
  const onVisibility = (change: Event) => {
    const wasVisible = visible;
    visible = node.ownerDocument.visibilityState === "visible";
    if (imageOnly && visible && !wasVisible) recheck(change);
    else leave();
  };
  node.ownerDocument.addEventListener("visibilitychange", onVisibility);
  if (imageOnly) host.addEventListener("alpha-image-provisioning", recheck);
  const close = () => {
    node.ownerDocument.removeEventListener("visibilitychange", onVisibility);
    host.removeEventListener("alpha-image-provisioning", recheck);
    checking?.();
  };
  return { current, close };
}

/** The exact current owner-annotated scope of an installed suite Alpha view, with at most one live offer. */
export function exposeSuiteWebScreen(node: HTMLElement, view: View): (() => void) | undefined {
  const host = node.ownerDocument.defaultView;
  const wireView = view.toLowerCase();
  if (!host || (wireView !== "wallet" && screenWithheld(wireView))) return undefined;
  const surface: Window & { alphaSuiteScreen?: SuiteWebScreenBridge } = host;
  let revision = 0;
  let offered: Capture | undefined;
  let cameraCapture: { readonly id: string; readonly descriptor: CameraCaptureDescriptor; readonly current: () => CameraCaptureDescriptor | undefined } | undefined;
  let readback: Readback | undefined;
  let preparing: { readonly id: string; readonly nonce: string; readonly current: (requireEnabled?: boolean) => boolean; plan: ReviewPlan | "refused" | undefined } | undefined;
  let settling: { readonly id: string; outcome: Outcome } | undefined;
  const retireChanged = (records: readonly MutationRecord[]) => {
    if (offered === undefined || records.length === 0 || emptyNotesRefresh(offered, records)) return;
    const { displayed, retained } = offered;
    offered = retained && displayed.anchor.isConnected && records.every(retained.unaffected)
      ? { ...offered, handles: new Map([retained.handle]), review: new Map() } : undefined;
  };
  const observer = new MutationObserver(retireChanged);
  const retire = () => { offered = undefined; observer.takeRecords(); };
  const leave = () => { retire(); readback = undefined; preparing = undefined; settling = undefined; cameraCapture = undefined; };
  const { current, close } = watchSuiteView(node, view, host, leave);
  const sameVisit = (screen: Displayed, capture: Capture): boolean =>
    matchesVisit(screen, capture.displayed)
    && host.performance.now() < capture.expires;
  const status = (id: string): Outcome => {
    if (settling?.id === id) return settling.outcome;
    if (readback?.id !== id) return "uncertain";
    const latest = current();
    const { result } = readback;
    const heldVisit = result.kind === "applied" ? result.visit : result.source;
    if (host.performance.now() >= readback.expires || (heldVisit !== undefined && (!latest || !matchesVisit(latest, heldVisit)))) {
      readback = undefined;
      return "uncertain";
    }
    if (result.kind === "applied") return "applied";
    if (!latest || !result.confirmed(latest)) return "pending";
    const { anchor, layer, visit, seen } = latest;
    readback.result = { kind: "applied", visit: { anchor, layer, ...(visit === undefined ? {} : { visit }), seen: { root: seen.root, ...(seen.panel && { panel: seen.panel }) } } };
    return "applied";
  };
  const confirmReadback = (id: string, confirmed: (screen: Displayed) => boolean, wait = 1_200, source?: ScreenVisit): Outcome => {
    readback = { id, expires: host.performance.now() + wait, result: { kind: "checking", confirmed, ...(source === undefined ? {} : { source }) } };
    return status(id);
  };
  observer.observe(node, { subtree: true, childList: true, attributes: true,
    attributeFilter: ["aria-controls", "aria-disabled", "aria-expanded", "aria-hidden", "aria-readonly", "aria-selected", "data-alpha-draft", "data-alpha-draft-revision",
      "data-alpha-sensitive", layerMarker, controlMarker, descriptionMarker, readinessMarker, "data-screen-observe-only",
      "data-screen-withheld", "data-screen-withheld-view", "data-state", "disabled", "hidden", "inert", "open", "placeholder", "readonly"] });
  const bridge: SuiteWebScreenBridge = {
    read() {
      leave();
      const displayed = current();
      if (!displayed) return null;
      const messageComposer = isMessageComposer(wireView, displayed.layer);
      if (messageComposer && (displayed.controls.length > (wireView === "slack" ? 5 : 4)
        || new Set(displayed.controls.map(({ control }) => control.label)).size !== displayed.controls.length
        || displayed.controls.filter(messageField).length !== 1 || !displayed.controls.every((seen) => composerControl(wireView, seen)))) return null;
      const { capture, response } = buildSuiteRead(host, wireView, displayed, ++revision);
      offered = capture;
      return response;
    },
    perform(id, value, reviewed) {
      retireChanged(observer.takeRecords());
      const capture = offered;
      const target = typeof id === "string" ? capture?.handles.get(id) : undefined;
      if (!capture || !target || target.ownerReview !== (reviewed === true)) return "refused";
      retire();
      const screen = current();
      const live = screen?.controls.find(({ element, control }) => element === target.seen.element && control.role === target.seen.control.role);
      const action = live && actionOf(live, target.ownerReview);
      if (!screen || !live || !action || !sameVisit(screen, capture)
        || (isMessageComposer(wireView, screen.layer) && !composerControl(wireView, live))
        || (target.ownerReview && draftValues(screen) !== capture.draft)
        || live.control.label !== target.seen.control.label
        || !sameAction(action, target.action) || screenSpot(screen.seen, live) !== target.spot) return "refused";
      if (action.kind === "cameraCapture" || action.kind === "cameraReturn") return "refused";
      if (action.kind === "fill") {
        if (typeof value !== "string" || /[^\P{Cc}\t\n]|[\u2028\u2029]/u.test(value)) return "refused";
        const owned = prepareField(wireView, screen.layer, live, value, target.ownerReview);
        if (owned === null || screenFieldEdit(live.element) !== action.edit) return "refused";
        const fieldIsCurrent = (latest: Displayed) => sameVisit(latest, capture)
          && latest.controls.some(({ element }) => element === live.element);
        if (owned !== undefined) {
          flushSync(owned.apply);
          if (owned.destinationLayer !== undefined) {
            return confirmReadback(id, (latest) => latest.layer === owned.destinationLayer && latest.anchor === capture.displayed.anchor
              && latest.seen.root === capture.displayed.seen.root && !isScreenTargetProtected(live.element)
              && latest.controls.some(({ element, control }) => element === live.element && control.role === "field"
                && control.label === live.control.label && !control.disabled) && owned.confirmed(), 4_000);
          }
          if (owned.retainedField) {
            return confirmReadback(id, (latest) => latest.anchor.contains(live.element)
              && !isScreenTargetProtected(live.element) && owned.confirmed(), 4_000, capture.displayed);
          }
          return confirmReadback(id, (latest) => fieldIsCurrent(latest) && owned.confirmed());
        }
        const field = prepareHtmlScreenFill(live.element, value);
        if (!field || !flushSync(field.apply)) return "refused";
        return confirmReadback(id, (latest) => fieldIsCurrent(latest) && !isScreenTargetProtected(live.element) && field.confirmed());
      }
      if (value !== undefined) return "refused";
      if (action.kind === "confirmation") {
        const claimed: NonNullable<typeof settling> = { id, outcome: "pending" };
        settling = claimed;
        const currentVisit = () => {
          const latest = current();
          return settling === claimed && latest !== undefined && sameVisit(latest, capture) ? latest : undefined;
        };
        const stillCurrent = () => currentVisit()?.controls.some(({ element }) => element === live.element) === true;
        let dispatched = false;
        const press = (dispatch?: () => void) => {
          const latest = currentVisit();
          const control = latest?.controls.find(({ element }) => element === live.element);
          const running = control && actionOf(control, target.ownerReview);
          if (dispatched || !latest || !control || control.control.label !== live.control.label || !running
            || !sameAction(running, action) || screenSpot(latest.seen, control) !== target.spot) return false;
          dispatched = true;
          flushSync(dispatch ?? (() => pressElement(control.element)));
          return true;
        };
        void action.binding.confirm(press, stillCurrent).then((result) => {
          if (typeof result !== "function") {
            claimed.outcome = result && stillCurrent() ? "applied" : dispatched ? "uncertain" : "refused";
            return;
          }
          if (!dispatched || !stillCurrent()) {
            claimed.outcome = dispatched ? "uncertain" : "refused";
            return;
          }
          settling = undefined;
          confirmReadback(id, (arrived) => sameVisit(arrived, capture)
            && arrived.controls.some(({ element }) => element === live.element) && result(), 4_000, capture.displayed);
        }, () => { claimed.outcome = "uncertain"; });
        return "pending";
      }
      const chose = choiceOptionReadback(live.element);
      const destination = action.kind === "navigation" ? action.destination?.capture : undefined;
      const arrived = destination?.();
      if (destination !== undefined && arrived === undefined) return "refused";
      flushSync(() => pressElement(live.element));
      return confirmReadback(id, (latest) => pressedOn(latest, action, capture.displayed) && (chose?.(latest.anchor) ?? true)
        && (arrived?.(latest.anchor) ?? true),
        action.kind === "navigation" && (action.witness !== null || action.destination?.settlement !== undefined) ? 4_000 : undefined);
    },
    status,
    prepareCameraCapture(id) {
      retireChanged(observer.takeRecords());
      const capture = offered;
      const target = typeof id === "string" ? capture?.handles.get(id) : undefined;
      if (wireView !== "camera" || !capture || capture.displayed.layer !== "camera-mode" || !target
        || target.ownerReview || target.action.kind !== "cameraCapture") return null;
      const stillMounted = () => {
        const screen = current();
        const live = screen?.controls.find(({ element }) => element === target.seen.element);
        const action = live && actionOf(live, false);
        return screen && live && sameVisit(screen, capture) && live.control.role === "button" && live.control.label === target.seen.control.label
          && action?.kind === "cameraCapture" && sameAction(action, target.action) && screenSpot(screen.seen, live) === target.spot
          ? action.binding.capture() : undefined;
      };
      const descriptor = stillMounted();
      if (descriptor === undefined) return null;
      retire();
      cameraCapture = { id, descriptor, current: stillMounted };
      return descriptor;
    },
    cameraCaptureCurrent(id) {
      if (!cameraCapture || cameraCapture.id !== id) return false;
      const before = cameraCapture.descriptor;
      const now = cameraCapture.current();
      return now !== undefined && now.kind === before.kind && now.path === before.path && now.libraryId === before.libraryId;
    },
    performCameraReturn(id, nonce) {
      retireChanged(observer.takeRecords());
      const capture = offered;
      const target = typeof id === "string" ? capture?.handles.get(id) : undefined;
      if (wireView !== "photos" || !capture || !target || target.ownerReview
        || !["photos-camera-photo", "photos-camera-video"].includes(capture.displayed.layer)
        || target.action.kind !== "cameraReturn" || target.seen.control.label !== "Back to Camera"
        || typeof nonce !== "string" || !/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/u.test(nonce)) return "refused";
      const screen = current();
      const live = screen?.controls.find(({ element }) => element === target.seen.element);
      const action = live && actionOf(live, false);
      if (!screen || !live || !sameVisit(screen, capture) || live.control.role !== "button" || live.control.label !== "Back to Camera"
        || action?.kind !== "cameraReturn" || !sameAction(action, target.action) || screenSpot(screen.seen, live) !== target.spot
        || !screenFullyVisible(live.element)) return "refused";
      retire();
      void action.binding.press(nonce).catch(() => false);
      return "pending";
    },
    prepare(id) {
      retireChanged(observer.takeRecords());
      const capture = offered;
      const target = typeof id === "string" ? capture?.review.get(id) : undefined;
      if (!capture || !target) return "refused";
      retire();
      const currentTarget = (requireEnabled = true) => {
        const screen = current();
        return !!screen && sameVisit(screen, capture)
          && reviews.get(target.seen.element)?.draft === target.binding.draft
          && screen.controls.some(({ element, control }) => element === target.seen.element && control.role === "button"
            && control.label === target.seen.control.label && control.consequence === preparedConsequence(wireView, screen.layer, control.label)
            && (!requireEnabled || screenControlRun(control, true) === "ControlRunsNow"));
      };
      if (!currentTarget()) return "refused";
      const pending: NonNullable<typeof preparing> = { id, nonce: host.crypto.randomUUID(), current: currentTarget, plan: undefined };
      preparing = pending;
      void target.binding.prepare().then((plan) => {
        pending.plan = plan !== undefined && pending.current() ? plan : "refused";
      }, () => { pending.plan = "refused"; });
      return "pending";
    },
    reviewStatus(id) {
      const pending = preparing;
      if (!pending || id !== pending.id || !pending.current() || pending.plan === "refused") return "refused";
      if (!pending.plan) return "pending";
      return { status: "prepared", reviewNonce: pending.nonce, reviewTitle: pending.plan.title, reviewDetail: pending.plan.detail };
    },
    commit(nonce) {
      const pending = preparing;
      if (!pending || nonce !== pending.nonce || !pending.plan || pending.plan === "refused" || !pending.current()) return "refused";
      preparing = undefined;
      const claimed: NonNullable<typeof settling> = { id: nonce, outcome: "pending" };
      settling = claimed;
      void pending.plan.perform(() => new Promise((resolve) => resolve(settling === claimed && pending.current(false)))).then(
        (outcome) => {
          if (typeof outcome !== "function") {
            claimed.outcome = outcome;
          } else if (settling === claimed) {
            settling = undefined;
            confirmReadback(nonce, (latest) => outcome(latest.anchor), 4_000);
          }
        }, () => { claimed.outcome = "uncertain"; },
      );
      return "pending";
    },
  };
  surface.alphaSuiteScreen = bridge;
  return () => {
    leave();
    observer.disconnect();
    close();
    if (surface.alphaSuiteScreen === bridge) delete surface.alphaSuiteScreen;
  };
}
