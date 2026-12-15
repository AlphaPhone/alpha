import "./page-first.ts";
import { closedChoice } from "@repo/ui";
import { currentSurface, parseView } from "../../src/surface.ts";
import type { ThinWebScreenBridge } from "../../src/assistant/thin-web-screen.ts";
import type { PhotoLook } from "../../src/platform/photoCanvas.vibe";
import { type AuditedTarget, type ControlAudit, type ControlGap, privateFileMenu, withheldDialog } from "../capture/flow.ts";
import { developedRecording } from "./notes.ts";
import { privateCommsLayer, verifiedPrivateComms } from "../capture/private-comms.ts";
import { plugIn, pressButton } from "./phone.ts";
import type { EditPicture, PhotoEdit } from "./photos.ts";
import { plugins } from "./plugins.ts";
import { servedUnder } from "./routes.ts";
import { scene } from "./scene.ts";
import { alphaChannels } from "./settings.ts";
import { developTelephony } from "./telephony.ts";

const targets = "button,input:not([type=hidden]),textarea,select,summary,a[href],[contenteditable]:not([contenteditable=false]),"
  + "[role=button],[role=link],[role=menuitem],[role=menuitemcheckbox],[role=menuitemradio],[role=switch],[role=checkbox],[role=radio],"
  + "[role=option],[role=tab],[role=slider],[role=textbox],[role=searchbox],[role=combobox],[role=spinbutton],[aria-pressed]";
const fields = "textarea,select,[role=textbox],[role=searchbox],[role=combobox],[role=spinbutton],[role=slider],"
  + "input:not([type=button],[type=submit],[type=reset],[type=image],[type=checkbox],[type=radio])";

function touchTarget(element: HTMLElement, overlay = false): DOMRect | undefined {
  if (element.closest("[hidden],[inert],[aria-hidden=true]") || (!overlay && element.closest("[data-alpha-assistant-host],[data-alpha-top-alerts]"))
    || !element.checkVisibility({ checkOpacity: true, checkVisibilityCSS: true })) return undefined;
  const box = element.getBoundingClientRect();
  const left = Math.max(0, box.left);
  const top = Math.max(0, box.top);
  const width = Math.min(innerWidth, box.right) - left;
  const height = Math.min(innerHeight, box.bottom) - top;
  if (width <= 0 || height <= 0) return undefined;
  const hit = (x: number, y: number) => document.elementFromPoint(left + x * width, top + y * height)?.closest(targets) === element;
  return hit(0.5, 0.5) || hit(0.1, 0.5) || hit(0.9, 0.5) || hit(0.5, 0.1) || hit(0.5, 0.9) ? box : undefined;
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
/** Named requests on the front page, or one standalone read. No proposed action is dispatched. */
async function auditControls(): Promise<ControlAudit> {
  const surface = currentSurface().mode;
  const standalone = surface === "app";
  const page = document.querySelector("[data-alpha-shell-page]");
  const app = standalone ? page?.closest("[data-alpha-surface=app]") : page?.querySelector("[data-alpha-view]");
  const view: ControlAudit["view"] = parseView(app?.getAttribute("data-alpha-view")) ?? (page?.querySelector("[data-alpha-home-layer]:not([inert])") ? "Home" : null);
  const counts = { direct: 0, answer: 0, review: 0, absent: 0, ambiguous: 0, ownerOnly: 0, protected: 0, selected: 0, partial: 0, disabled: 0 };
  const gaps: ControlAudit["gaps"][number][] = [];
  const takesBack = document.documentElement.dataset.alphaCanGoBack === "true" || !!document.querySelector("[data-alpha-app-back]");
  const result = { surface, view, counts, gaps, takesBack, namedOnly: 0 };
  const launcher = surface === "monolith" || surface === "launcher";
  const visible = (selector: string) => document.querySelector(selector)?.checkVisibility({ checkVisibilityCSS: true }) === true;
  const waiting = launcher && !view && visible('[role=status][aria-label="Loading Alpha"]');
  const firstRun = launcher && !view && page?.querySelector("[data-alpha-first-run][data-screen-withheld-view]");
  const assistantOnly = launcher && view === "Home" && visible("[data-alpha-assistant-surface]");
  const withheld = (check?: (item: HTMLElement) => boolean): ControlAudit => {
    for (const item of document.querySelectorAll<HTMLElement>(targets)) {
      if (!touchTarget(item)) continue;
      if (check && !check(item)) throw new Error("A live control escaped the private sign-in view");
      counts[item.closest("[data-screen-observe-only]") ? "ownerOnly" : "protected"]++;
    }
    return { ...result, status: "protected", ...(waiting && !firstRun ? { startupPrivacy: "loading" as const } : {}) };
  };
  if (surface === "overlay" && !page && visible('[data-alpha-surface="overlay"]')) {
    const { isScreenTargetProtected, seeScreen } = await import("../../src/assistant/screen-dom.ts");
    const buttons = document.querySelectorAll<HTMLElement>('[data-alpha-surface="overlay"] [data-alpha-top-alerts] :is([data-alpha-control-banner],[data-alpha-control-lease-request]) button');
    if (seeScreen(document) !== undefined || Array.from(buttons).some((button) => !isScreenTargetProtected(button))) {
      throw new Error("The assistant can see its own control overlay");
    }
    if (!buttons.length || Array.from(buttons).some((button) => !touchTarget(button, true))) return { ...result, status: "unavailable" };
    counts.protected = buttons.length;
    return { ...result, status: "protected" };
  }
  if (launcher && !page && (waiting || visible("[data-alpha-other-instance]") || visible("[data-alpha-recovery] [role=alertdialog][data-screen-observe-only]"))) {
    return withheld();
  }
  if ((!view && !waiting && !firstRun) || !page || (standalone && world.launcher.finishedTasks > 0)) return { ...result, status: "unavailable" };
  const [dom, { screenReadCommand, screenSensitive, screenShown, screenVisit, screenRunNow }] = await Promise.all([
    import("../../src/assistant/screen-dom.ts"), import("../../src/assistant/screen-control.vibe"),
  ]);
  if (firstRun || waiting || assistantOnly) {
    const offer = screenShown("home", 1, false, true, false);
    if (firstRun ? offer !== undefined : screenReadCommand("What am I looking at?", offer)?.kind !== "unavailable") {
      throw new Error("A private startup screen exposed a screen offer");
    }
    if (firstRun && firstRun.matches('[data-alpha-first-run="sign-in"]')) {
      if (dom.seeScreen(document) !== undefined || screenReadCommand("What am I looking at?", offer)?.kind !== "unavailable") {
        throw new Error("The assistant can read sign-in");
      }
      for (const [words, action] of [
        ["Press Send code", { type: "screen_press", label: "Send code" }],
        ["Fill Code with example", { type: "screen_fill", label: "Code", value: "example" }],
      ] as const) {
        const named = screenShown("home", 1, false, true, false, words);
        if (named !== undefined || screenRunNow(action, false, screenVisit(named, words)) !== "ControlNotRun") {
          throw new Error("The assistant can act on sign-in");
        }
      }
      return { ...withheld((item) => firstRun.contains(item) && dom.isScreenTargetProtected(item)), startupPrivacy: "sign-in" };
    }
    return withheld();
  }
  if (!view) return { ...result, status: "unavailable" };
  const name = view.toLowerCase();
  if (screenSensitive(name, !!page.querySelector("[data-screen-withheld-view],[data-alpha-sensitive=true]"))) return { ...result, status: "protected" };
  const seen = dom.seeScreen(document);
  const menu = seen?.layer && seen.root?.matches("[role=menu],[data-alpha-menu-dialog]") ? seen.root : undefined;
  const host: Window & { alphaThinScreen?: ThinWebScreenBridge } = window;
  const thin = standalone ? host.alphaThinScreen?.read() : undefined;
  const reviewWaits = !!document.querySelector("[data-alpha-review]");
  const initial = standalone ? undefined : screenShown(name, 1, false, true, reviewWaits);
  const available = standalone ? thin?.offer?.view === name && thin.offer.layer !== `${name}-image-unavailable`
    : screenReadCommand("What am I looking at?", initial)?.kind === "describe";
  function classify(element: HTMLElement, fill: boolean): Exclude<keyof ControlAudit["counts"], ControlGap["kind"]> | ControlGap {
    if (dom.isScreenTargetProtected(element)) return "protected";
    if (element.matches(":disabled") || element.closest("[aria-disabled=true]") || (fill && element.closest("[readonly],[aria-readonly=true]"))) return "disabled";
    if (dom.screenObserveOnly(element) || dom.screenControlVisit(element) === false) return "ownerOnly";
    const seenControl = seen?.controls.find((one) => one.element === element)?.control;
    if (element.matches("[aria-current=page],[aria-selected=true],[role=radio][aria-checked=true],input[type=radio]:checked")
      || (seenControl?.value === "selected" && (seenControl.role === "tab" || seenControl.role === "option"))) return "selected";
    if (!seenControl && (name === "wallet" || element.closest("[data-alpha-contacts-card-screen]")
      || (name === "drive" && !element.hasAttribute("data-alpha-drive-navigation")))) return "protected";
    const row = standalone && element.closest("[data-alpha-thin-row]");
    if (!dom.screenFullyVisible(element) || (row && !dom.screenFullyVisible(row))) return "partial";
    if (!available) return { kind: "absent", reason: "no-offer" };
    if (!seenControl) return { kind: "absent", reason: "not-seen" };
    const role = !fill && closedChoice(element) ? "button" : seenControl.role;
    if ((role === "field") !== fill) return { kind: "absent", reason: "wrong-role" };
    const label = standalone && element instanceof HTMLTextAreaElement && element.placeholder === "Message"
      && (thin?.offer?.layer === "slack-composer" || thin?.offer?.layer === "telegram-composer") ? element.placeholder : seenControl.label;
    const words = fill ? `Fill ${label} with example` : `Press ${label}`;
    const captured = standalone ? undefined : screenShown(name, 1, false, true, reviewWaits, words);
    const offered = thin?.offer?.controls ?? captured?.description.controls ?? [];
    const [match, duplicate] = offered.filter((one) => (one.role === "field") === fill && one.label.toLowerCase() === label.toLowerCase());
    if (duplicate) return { kind: "ambiguous" };
    if (standalone && !element.hasAttribute("data-alpha-thin-control")) return { kind: "absent", reason: "unbound" };
    if (!match) return { kind: "absent", reason: "not-offered" };
    if (match.role !== role || match.label !== label) return { kind: "absent", reason: "mismatch" };
    if (match.disabled) return { kind: "absent", reason: "disabled-offer" };
    if (standalone) {
      if (match.role === "button" && thin?.reviewOffer?.controls.some((one) => one.label === label)) return "review";
      if (!("id" in match && match.id)) return { kind: "absent", reason: "no-action" };
      return match.consequence ? "review" : "direct";
    }
    if (captured?.place?.kind !== "dom" || !captured.place.exposed.has(element)) return { kind: "absent", reason: "not-exposed" };
    const visit = screenVisit(captured, words);
    const run = screenRunNow(fill ? { type: "screen_fill", label, value: "example" } : { type: "screen_press", label }, false, visit);
    return run === "ControlRunsNow" ? "direct" : run === "ControlNeedsReview" ? "review" : run === "ControlAnswers" ? "answer" : { kind: "absent", reason: "refused" };
  }
  const privateLayer = standalone ? privateCommsLayer(page, view) : null;
  const fileMenu = view === "Files" ? document.querySelector(privateFileMenu) : null;
  if (fileMenu && (available || (standalone && thin !== null))) throw new Error("A private file menu exposed a screen or lost its bridge");
  const checkDialog = !available && (!standalone || thin === null);
  const touched: AuditedTarget[] = [];
  for (const element of document.querySelectorAll<HTMLElement>(targets)) {
    const box = touchTarget(element);
    if (!box) continue;
    for (const fill of closedChoice(element) ? [true, false] : [element.matches(fields) || element.isContentEditable]) {
      const outcome = classify(element, fill);
      const kind = typeof outcome === "string" ? outcome : outcome.kind;
      counts[kind]++;
      if (privateLayer || checkDialog) touched.push({ element, kind });
      if (initial?.place?.kind === "dom" && (kind === "direct" || kind === "answer" || kind === "review")
        && !initial.place.exposed.has(element)) result.namedOnly++;
      if (typeof outcome !== "string") {
        gaps.push({
          ...outcome, role: fill ? "fill" : "press",
          ...(menu && page.contains(element) && !menu.contains(element) ? { behindMenu: true } : {}),
          bounds: [Math.round(box.x), Math.round(box.y), Math.round(box.width), Math.round(box.height)],
        });
      }
    }
  }
  if (privateLayer) {
    if (available || thin !== null) throw new Error("A private communication exposed a standalone screen or lost its bridge");
    return { ...result, status: verifiedPrivateComms(privateLayer, page, thin, seen, touched) ? "protected" : "unavailable" };
  }
  const status = available ? "ok" : withheldDialog(seen, touched, fileMenu) ? "protected" : "unavailable";
  return { ...result, ...(initial && { truncated: initial.description.truncated }), status };
}

/** `picture` as the phone's editor makes it, by the same drawing Alpha's own editor uses; `picture` itself where nothing is asked. */
async function edited(picture: EditPicture, { rotation = 0, filter = "none", cropRect }: PhotoEdit): Promise<EditPicture> {
  if (rotation === 0 && filter === "none" && cropRect === undefined) return picture;
  const { photoLooks, renderBrowserPhoto } = await import("../../src/platform/photoCanvas.vibe");
  const look = Object.keys(photoLooks).find((name): name is PhotoLook => name === filter);
  if (look === undefined) throw new Error("Unknown photo filter");
  const { file, width, height } = await renderBrowserPhoto(await (await fetch(picture.image)).blob(), { turns: rotation / 90, look, ...(cropRect === undefined ? {} : { crop: cropRect }) });
  const bytes = Array.from(new Uint8Array(await file.arrayBuffer()), (byte) => String.fromCharCode(byte)).join("");
  return { image: `data:${file.type};base64,${btoa(bytes)}`, width, height };
}

const base = scene();
const now = Date.now();
base.files.drawsPages = true;
base.files.now = now;
base.files.stored.forEach((one, at) => { one.modified = now - at * 26 * 3_600_000; });
base.photos.access = { scope: "full", images: "full", videos: "full" };
base.notes.audio.set(developedRecording.audioId, { noteId: developedRecording.noteId, durationMs: developedRecording.durationMs });
base.settings.channels = alphaChannels;
/** Android's one CAMERA grant, which Alpha's facts and its access prompts read as Camera does. */
const cameraGrant: PropertyDescriptor = { get: () => base.camera.permission, set: (grant: typeof base.camera.permission) => { base.camera.permission = grant; }, enumerable: true };
Object.defineProperty(base.settings.permissionStates, "camera", cameraGrant);
Object.defineProperty(base.settings.hostFacts.permissions, "Camera", {
  get: () => base.camera.permission === "granted", set: (granted: boolean) => { base.camera.permission = granted ? "granted" : "denied"; }, enumerable: true,
});
base.calendar.rowIds = true;
base.calendar.withoutDeletions = true;
base.photos.catalogPages = true;
base.photos.drawsEdit = edited;
base.files.numbersBeforeExtension = true;
base.files.tellsOwnWrites = true;
const world = { ...base, phone: true, image: true, telephony: { ...developTelephony(now), holdMmsSubmission: true } };
Object.defineProperty(world, "now", { get: () => Date.now(), set: () => {}, enumerable: true, configurable: true });
/** The capture's hold on the fake phone (`test/capture/`): it shapes the world before the phone plugs in, then reaches it and the phone's buttons. */
const capture = globalThis as { alphaCapturePrepare?: (phone: typeof world) => void; alphaCapture?: { world: typeof world; pressButton: typeof pressButton; auditControls: typeof auditControls } };
capture.alphaCapturePrepare?.(world);
capture.alphaCapture = { world, pressButton, auditControls };
plugIn(plugins(world, { agent: servedUnder("/agent"), cloud: servedUnder("/cloud") }));
