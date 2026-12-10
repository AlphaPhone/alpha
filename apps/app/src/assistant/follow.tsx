// spec/app/assistant/dock.md, "Story: Drag Ask Alpha where I want it"; spec/app/assistant/dock.md, "A short, slow pull of the bar or the pill leaves Ask Alpha where it was"; spec/app/assistant/dock.md, "A drag released asks the shell once for where it landed, and keeps a sheet's height"; spec/app/assistant/dock.md, "A sheet keeps the share of the screen it was left at"; spec/app/assistant/dock.md, "While the keyboard covers the composer, a sheet rests at least 300 points tall, and never taller than the full screen"; spec/app/assistant/dock.md, "A keyboard closed while typing puts Ask Alpha back on the bar"
import {
  type AssistantPull, type AssistantRelease, barDismissPaint, useAssistantBarDrag, type ChatDrag, CLOSE_FADE_MS, CLOSE_MS, CLOSED_COMPOSER_BLOCK, dockOpacity, dragPaint, FALLBACK_BAR, FLOOR_GAP,
  moveDrag, PANEL_TRANSITION, pressDrag, RESIZE_TRANSITION, restingHeight, revealFrames, rowReveal, SHEET_EASE, sheetBounds, TAP_SLOP,
} from "@repo/ui";
import { type CSSProperties, type ReactNode, type RefObject, useCallback, useRef, useState } from "react";
import { flushSync } from "react-dom";
import { isOpen, keyboardResting, keptShare, landing, shareScale, stays } from "../../gen/app__assistant__dock.ts";
import type { useMachine as useDock } from "../../gen/app__assistant__dock.react.ts";
import type { Canvas } from "../../gen/app__shell__keyboard.ts";
import { untimed } from "../runtime/index.vibe";

type Detent = Parameters<typeof isOpen>[0];
type Form = "open" | "bar" | "pill";
/**
 * What a drag paints besides the sheet, read once from the sheet as drawn for the drag: its header and the height above
 * which the header shows, the bar or pill under it, and, where the sheet is held laid out at the drag's tallest height,
 * its column and composer, which keep where they rest as its edge moves.
 */
type Painting = { header: HTMLElement | null; fit: number; underlay: HTMLElement | null; column: HTMLElement | null; composer: HTMLElement | null };
/** A press on Ask Alpha: where the finger went down, from which form, and v119's drag geometry (45f6bed30 chat-overlay-motion-adapter.ts:235-259). */
type Held = { y: number; form: Form; start: Detent; drag: ChatDrag; painting?: Painting };
/** What a drag draws: the sheet under the finger, then, once released, the sheet settling until Ask Alpha reaches where it landed. */
type Painted = ReturnType<typeof dragPaint>;
/** A drag drawn, released or not: `hold`, the tallest height of the drag, which the sheet is laid out at while the finger moves it, or none where its height follows the finger. */
type Live = { form: Form; start: Detent; drawn: boolean; painted: Painted; hold?: number; landed?: { detent: Detent; kept: number } };
/** A sheet shrinking onto the bar: from a tap (v119 resizeForTap, :530-546) or a drag released onto it (v119 retire, :613-651). */
type Leaving = { tap: boolean; height?: number; opacity?: number };
/** A sheet growing to where it rests: from the bar after a tap (v119 resizeForTap, :516-529), or from where a drag left it (v119 retire, :630-634). */
type Growing = { from?: number | "shown" };
type Seen = { detent: Detent; growing?: Growing; leaving?: Leaving };

/** v119's RESIZE_TRANSITION for a tap that opens the sheet, less its corners, which v119 drew rounded from the start, and its height, which the sheet's slide carries. */
const openingTransition = RESIZE_TRANSITION.split(", ").filter((part) => !part.startsWith("border-radius") && !part.startsWith("height")).join(", ");

/** v119's PANEL_TRANSITION while a drag's height is carried by a Web Animation to a height the page lays out, such as the fitted sheet or the full screen. */
const settlingTransition = PANEL_TRANSITION.split(", ").filter((part) => !part.startsWith("height")).join(", ");

/** Whether the page runs Web Animations, which carry a sheet's opening and closing; a page without them changes at once. */
const reducedMotion = () => typeof window !== "undefined" && window.matchMedia?.("(prefers-reduced-motion: reduce)").matches === true;
const animates = () => typeof HTMLElement !== "undefined" && typeof HTMLElement.prototype.animate === "function" && !reducedMotion();

/** v119 composerBlock (:297-305): the sheet's composer, from its top to the sheet's bottom edge. */
function composerBlock(section: HTMLElement) {
  const composer = section.lastElementChild;
  return composer ? section.getBoundingClientRect().bottom - composer.getBoundingClientRect().top : CLOSED_COMPOSER_BLOCK;
}

/** The height a sheet needs above its composer before its header shows: the top spacer and the header itself. */
function headerFit(section: HTMLElement, block: number) {
  const header = section.querySelector<HTMLElement>("[data-alpha-chat-header]");
  return block + (header?.offsetTop ?? 0) + (header?.offsetHeight ?? 0);
}

/**
 * What a drag of `section` paints besides it, read once as the sheet is drawn for the drag: the header shows once the
 * sheet is taller than its top edge, the header and the composer under the conversation, which a hidden composer takes
 * no room in.
 * @throws {never}
 */
function paintingOf(section: HTMLElement): Painting {
  const header = section.querySelector<HTMLElement>("[data-alpha-chat-header]");
  const column = section.firstElementChild instanceof HTMLElement ? section.firstElementChild : null;
  const composer = section.lastElementChild instanceof HTMLElement && section.lastElementChild !== column ? section.lastElementChild : null;
  const border = section.offsetHeight - section.clientHeight;
  return { header, fit: border + (header?.offsetTop ?? 0) + (header?.offsetHeight ?? 0) + (composer?.offsetHeight ?? 0), underlay: document.querySelector<HTMLElement>("[data-alpha-underlay]"), column, composer };
}

/**
 * v119's direct paint of a drag (paintChatMotion, :793-836): the sheet's height, opacity and corners, the header hidden
 * until it fits (revealRows, :281-295), and the bar or pill under an open sheet showing as the sheet hands over to it.
 * It only writes styles: what it needs of the layout was read once for the drag. A sheet held laid out at `hold` is
 * moved, never laid out again: it slides down by what it lacks of that height, its column and composer keep where they
 * rest and its header rides its top edge, as `slide` draws a tap's change, so a move costs no layout.
 */
function paint(section: HTMLElement | null, held: Held, hold: number | undefined) {
  if (!section) return;
  const { height, opacity, radius } = dragPaint(held.drag);
  const painting = held.painting ?? paintingOf(section);
  held.painting = painting;
  section.style.transition = "none";
  if (hold === undefined) section.style.height = `${height}px`;
  else {
    const off = hold - height;
    section.style.transform = `translateY(${off}px)`;
    painting.header?.style.setProperty("transform", `translateY(${off}px)`);
    for (const part of [painting.column, painting.composer]) part?.style.setProperty("transform", `translateY(${-off}px)`);
  }
  section.style.opacity = String(opacity);
  section.style.borderRadius = radius;
  if (painting.header) painting.header.style.opacity = String(rowReveal(height - painting.fit));
  if (painting.underlay) painting.underlay.style.opacity = String(dockOpacity(held.drag));
}

/**
 * The sheet as it was drawn when it was put away, left over the bar as v119 left its panel over the bar already in place
 * (resizeForTap, :530-546; retire, :613-651): a copy that takes no input, scrolled and filled as the sheet was, so the
 * bar under it is Ask Alpha at once and keeps its own controls, never the sheet's. v119 had one field, which a tap or a
 * released drag moved to the bar at once (retire clears the drag before the state, :864-877; the one editor, :1346), so a
 * sheet a tap put away shrinks with its field empty over the bar's own words, and one a drag put away falls with no
 * composer at all, as v119's panel lost its composer once the drag let go (retire, :613-651; panelComposer, :969-986, model.js:6444).
 * A message out of the conversation's view is copied as an empty row of its height, so a long conversation is not drawn twice.
 * It is marked with the detent the sheet was drawn at, so its host places it where it places the sheet.
 */
function ghostOf(section: HTMLElement, composer: boolean) {
  const log = section.querySelector<HTMLElement>('[role="log"]');
  const view = log?.getBoundingClientRect();
  const hidden = new Map<Node, number>();
  if (view) {
    for (const row of section.querySelectorAll<HTMLElement>("[data-alpha-message-id]")) {
      const box = row.getBoundingClientRect();
      if (box.bottom < view.top || box.top > view.bottom) hidden.set(row, box.height);
    }
  }
  const copy = (node: Node): Node => {
    const shell = node.cloneNode(false);
    const height = hidden.get(node);
    if (height !== undefined && shell instanceof HTMLElement) shell.style.height = `${height}px`;
    else for (const child of node.childNodes) shell.appendChild(copy(child));
    return shell;
  };
  const ghost = copy(section) as HTMLElement;
  for (const named of [ghost, ...ghost.querySelectorAll("[id], [aria-label]")]) {
    named.removeAttribute("id");
    named.removeAttribute("aria-label");
  }
  ghost.setAttribute("data-alpha-ghost", section.getAttribute("data-alpha-detent") ?? "");
  ghost.removeAttribute("data-alpha-detent");
  ghost.setAttribute("aria-hidden", "true");
  ghost.inert = true;
  ghost.style.pointerEvents = "none";
  for (const field of ghost.querySelectorAll("textarea")) {
    field.value = "";
    field.placeholder = "";
  }
  if (!composer) ghost.lastElementChild?.remove();
  section.after(ghost);
  const scrolled = [section.firstElementChild, log];
  const copies = [ghost.firstElementChild, ghost.querySelector('[role="log"]')];
  scrolled.forEach((element, at) => {
    const copy = copies[at];
    if (element && copy && element.scrollTop) copy.scrollTop = element.scrollTop;
  });
  return ghost;
}

/** Ends a sheet's motions where they stand. */
function stop(owner: RefObject<Animation[]>) {
  const motions = owner.current;
  owner.current = [];
  for (const motion of motions) {
    motion.finished.catch(() => undefined);
    motion.cancel();
  }
}

/**
 * v119's 420 ms change of a sheet's height (resizeForTap, :507-548; retire, :613-651), drawn on the compositor: `sheet`
 * stays laid out at the taller of the two heights, held there while it shrinks, and moves, while its column and its
 * composer keep where they rest and its header rides its top edge, so the conversation shows as the edge passes over it
 * and the sheet is never laid out or painted again on the way.
 */
function slide(sheet: HTMLElement, from: number, to: number, timing: KeyframeAnimationOptions): Animation[] {
  const laid = sheet.getBoundingClientRect().height;
  const held = Math.max(laid, from);
  const moved = (sign: number): Keyframe[] => [from, to].map((height) => ({ transform: `translateY(${sign * (held - height)}px)` }));
  const column = sheet.firstElementChild;
  const composer = sheet.lastElementChild === column ? null : sheet.lastElementChild;
  const header = sheet.querySelector("[data-alpha-chat-header]");
  const hold = { height: `${held}px`, minHeight: "0px", maxHeight: "none" };
  sheet.setAttribute("data-alpha-sliding", "");
  return [
    ...(held > laid ? [sheet.animate([hold, hold], timing)] : []),
    sheet.animate(moved(1), timing),
    ...[column, composer].flatMap((part) => (part ? [part.animate(moved(-1), timing)] : [])),
    ...(header ? [header.animate(moved(1), timing)] : []),
  ];
}

/** Whether the owner asked for reduced motion, matching AssistantComposer's dock entrance check. */

/** Clears inline styles applied while dragging the resting bar downward. */
function clearBarDismiss(bar: HTMLElement) {
  bar.style.removeProperty("transition");
  bar.style.removeProperty("animation");
  bar.style.removeProperty("transform");
  bar.style.removeProperty("opacity");
}

/** COA:339-346 direct paint for pulling the resting bar down toward the pill: follows the finger downward and fades out. */
function paintBarDismiss(paintedBar: RefObject<HTMLElement | null>, d: ChatDrag) {
  const bar = document.querySelector<HTMLElement>("[data-alpha-input-bar]");
  if (paintedBar.current && paintedBar.current !== bar) {
    clearBarDismiss(paintedBar.current);
    paintedBar.current = null;
  }
  if (!bar) return;
  const dismiss = barDismissPaint(d);
  if (!dismiss) {
    clearBarDismiss(bar);
    paintedBar.current = null;
    return;
  }
  paintedBar.current = bar;
  bar.style.transition = "none";
  bar.style.animation = "none";
  bar.style.transform = `translateY(${dismiss.translateY}px)`;
  bar.style.opacity = String(dismiss.opacity);
}

/** Clears downward bar-drag styling on the exact element painted; if `spring` is true, eases the bar smoothly back to rest. */
function unpaintBar(paintedBar: RefObject<HTMLElement | null>, spring = false) {
  const bar = paintedBar.current ?? document.querySelector<HTMLElement>("[data-alpha-input-bar]");
  paintedBar.current = null;
  if (!bar) return;
  const fromTransform = bar.style.transform;
  const fromOpacity = bar.style.opacity;
  clearBarDismiss(bar);
  if (spring && (fromTransform || fromOpacity) && animates()) {
    const motion = bar.animate(
      [{ transform: fromTransform || "none", opacity: fromOpacity ? Number(fromOpacity) : 1 }, { transform: "none", opacity: 1 }],
      { duration: 240, easing: SHEET_EASE },
    );
    motion.finished.catch(() => undefined);
  }
}

/**
 * v119 retire (:613-651): the header and the bar or pill under the sheet shown in place again. The sheet's own height,
 * opacity and corners go back with the render that ends the drag, which drew them too.
 */
function unpaint(section: HTMLElement | null, paintedBar: RefObject<HTMLElement | null>, springBar = false, keepBar = false) {
  document.querySelector<HTMLElement>("[data-alpha-underlay]")?.style.removeProperty("opacity");
  section?.querySelector<HTMLElement>("[data-alpha-chat-header]")?.style.removeProperty("opacity");
  unhold(section);
  if (!keepBar) unpaintBar(paintedBar, springBar);
}

/** The sheet let go of the layout a drag held it at: its edge, column, composer and header back where the page lays them out. */
function unhold(section: HTMLElement | null) {
  if (!section) return;
  section.removeAttribute("data-alpha-sliding");
  for (const part of [section, section.firstElementChild, section.lastElementChild, section.querySelector("[data-alpha-chat-header]")]) {
    if (part instanceof HTMLElement) part.style.removeProperty("transform");
  }
}

/**
 * The sheet following the finger as v119's did (45f6bed30 chat-overlay-motion-adapter.ts). A press notes Ask Alpha's form and
 * the floor (the input bar's height plus 28, :1037-1039); each move past the 8 point slop paints the sheet directly,
 * without a render; the release settles on v119's 420 ms curve, a short slow pull from the bar or the pill goes
 * nowhere, and a sheet put away by a drag or a tap shrinks onto the bar under it before the bar takes its place.
 */
export function useSheetFollow({ send, kept, canvas, detent, pill, comms, voice, canLand }: {
  send: ReturnType<typeof useDock>["send"];
  /** The share of the screen a sheet was left at. */
  kept: number;
  /** Whether the keyboard covers the composer, and the height it leaves visible. */
  canvas: Pick<Canvas, "covered" | "visible"> | undefined;
  detent: Detent;
  pill: boolean;
  comms: boolean;
  voice: boolean;
  canLand: (detent: Detent) => boolean;
}) {
  const [live, setLive] = useState<Live | undefined>(undefined);
  const [seen, setSeen] = useState<Seen>({ detent });
  const heldRef = useRef<Held | undefined>(undefined);
  const sectionRef = useRef<HTMLElement | null>(null);
  const shownRef = useRef(0);
  const motionsRef = useRef<Animation[]>([]);
  const ghostRef = useRef<HTMLElement | undefined>(undefined);
  const paintedBarRef = useRef<HTMLElement | null>(null);
  /**
   * A bar pulled down to stow keeps the finger's paint until the commit that draws it as something else, the white pill, clears
   * it, as v119's bar left with the drag (COA:640-648), so it never shows at rest for a frame first. The watch runs
   * before the next frame is painted; a refused release drops the paint, and a new press takes it back.
   */
  const tuckingRef = useRef<MutationObserver | undefined>(undefined);
  const stopTucking = () => {
    tuckingRef.current?.disconnect();
    tuckingRef.current = undefined;
  };
  const handOver = () => {
    stopTucking();
    unpaintBar(paintedBarRef, false);
  };
  if (seen.detent !== detent) {
    const tap = live === undefined && !voice && !comms && animates();
    const leaving = seen.leaving ?? (tap && isOpen(seen.detent) && detent === "Bar" ? { tap: true } : undefined);
    setSeen({
      detent,
      growing: leaving ? undefined : !tap || !isOpen(detent) ? seen.growing : isOpen(seen.detent) ? { from: "shown" } : {},
      leaving,
    });
  }
  const settle = (from: Painted) => {
    setLive(undefined);
    if (animates()) setSeen((s) => ({ ...s, growing: { from: from.height } }));
  };
  if (live?.landed && (detent !== live.start || (detent === live.landed.detent && kept === live.landed.kept))) settle(live.painted);
  const covered = canvas?.covered === true;
  const viewport = (canvas?.covered && canvas.visible > 0 ? canvas.visible : window.innerHeight) - (comms ? 52 : 0);
  const done = (springBar = false) => {
    heldRef.current = undefined;
    unpaint(sectionRef.current, paintedBarRef, springBar, tuckingRef.current !== undefined);
    setLive(undefined);
  };
  const drop = () => {
    stopTucking();
    done(true);
    void send({ type: "shift", now: untimed });
  };
  /** v119's floor (chat-overlay-motion-adapter.ts:1037-1039): the input bar's height where one is drawn at the press, else 62, plus 28. */
  const floorOf = () => (document.querySelector<HTMLElement>("[data-alpha-input-bar]")?.clientHeight || FALLBACK_BAR) + FLOOR_GAP;
  const gesture: AssistantPull = {
    onPress: ({ y }) => {
      if (paintedBarRef.current) handOver();
      const form: Form = isOpen(detent) ? "open" : pill ? "pill" : "bar";
      const floor = floorOf();
      const shown = sectionRef.current?.getBoundingClientRect().height ?? 0;
      shownRef.current = shown;
      heldRef.current = { y, form, start: detent, drag: pressDrag(form, shown, floor, viewport) };
      setLive(undefined);
      void send({ type: "press", detent, now: untimed });
    },
    onDrag: ({ y }) => {
      const held = heldRef.current;
      if (!held) return;
      const first = !held.drag.moved;
      if (first && voice) return;
      const opening = first && held.drag.open && motionsRef.current.length > 0 ? sectionRef.current : null;
      if (opening) {
        const transform = getComputedStyle(opening).transform;
        const offset = transform === "none" ? 0 : new DOMMatrixReadOnly(transform).m42;
        held.drag.start = opening.getBoundingClientRect().height - offset;
      }
      if (!moveDrag(held.drag, y - held.y)) return;
      if (opening) stop(motionsRef);
      if (first) void send({ type: "drag" });
      const drawn = held.form === "open" || held.drag.height > 0;
      const hold = comms || !animates() ? undefined : Math.max(held.drag.full, held.drag.floor);
      if (first || drawn !== live?.drawn) {
        unhold(sectionRef.current);
        // eslint-disable-next-line @eslint-react/dom-no-flush-sync -- v119 drew the sheet for the first move before the next frame (chat-overlay-motion-adapter.ts:836), so the bar never shows under the finger's first paint
        flushSync(() => {
          if (opening) setSeen((s) => ({ ...s, growing: undefined }));
          setLive({ form: held.form, start: held.start, drawn, painted: dragPaint(held.drag), hold });
        });
        held.painting = undefined;
        if (drawn && hold !== undefined) sectionRef.current?.setAttribute("data-alpha-sliding", "");
      }
      if (drawn) {
        unpaintBar(paintedBarRef, false);
        paint(sectionRef.current, held, hold);
      } else if (held.form === "bar") {
        paintBarDismiss(paintedBarRef, held.drag);
      }
    },
    onRelease: ({ direction, flick, quick, travel, y }: AssistantRelease) => {
      const held = heldRef.current;
      if (held && !held.drag.moved && !voice && moveDrag(held.drag, y - held.y)) void send({ type: "drag" });
      if (!held || !held.drag.moved || stays(held.start, held.form === "pill", Math.round(travel), quick)) return drop();
      const d = held.drag;
      const full = d.full;
      const height = Math.round(d.height);
      const landed = landing(held.start, direction === "up" ? "Up" : "Down", flick, height, d.floor, full);
      if (landed.detent !== held.start && !canLand(landed.detent)) return drop();
      heldRef.current = undefined;
      void send({ type: "release", direction: direction === "up" ? "Up" : "Down", flick, height, floor: d.floor, full, now: untimed }).then((sent) => {
        if (sent._tag === "Success" || heldRef.current !== undefined) return;
        setSeen((s) => ({ ...s, leaving: undefined }));
        drop();
      });
      if (held.form === "bar" && !isOpen(landed.detent) && document.activeElement instanceof HTMLTextAreaElement && document.activeElement.matches("[data-alpha-composer]")) {
        document.activeElement.blur();
      }
      const painted = dragPaint(d);
      // spec/app/assistant/dock.md, "Pulled down from the bar or from typing, Ask Alpha rests on the bar"
      const tucking = paintedBarRef.current;
      stopTucking();
      if (!comms && held.form === "bar" && direction === "down" && !isOpen(held.start) && !isOpen(landed.detent) && tucking && !tucking.hasAttribute("data-alpha-pill") && typeof MutationObserver !== "undefined") {
        const watch = new MutationObserver(handOver);
        watch.observe(tucking, { attributes: true, attributeFilter: ["data-alpha-pill", "data-alpha-input-bar", "hidden"] });
        tuckingRef.current = watch;
      }
      unpaint(sectionRef.current, paintedBarRef, false, tuckingRef.current !== undefined);
      if (held.form === "open" && !isOpen(landed.detent) && !comms && animates()) {
        setSeen((s) => ({ ...s, growing: undefined, leaving: { tap: false, height: painted.height, opacity: painted.opacity } }));
        setLive(undefined);
        return;
      }
      const next = { detent: landed.detent, kept: landed.detent === "Sheet" ? keptShare(landed.height, full) : landed.detent === "Full" ? kept : 0 };
      if (!isOpen(held.start) && !isOpen(landed.detent) && painted.height === 0) return done();
      if (next.detent === held.start && next.kept === kept) {
        if (painted.height === 0) return done();
        heldRef.current = undefined;
        return settle(painted);
      }
      setLive({ form: held.form, start: held.start, drawn: true, painted, hold: live?.hold, landed: next });
    },
    onCancel: drop,
  };

  const growing = seen.growing;
  const leaving = seen.leaving;
  /** A sheet put away is handed to the bar once Ask Alpha rests there, and not before, so it never shows open again. */
  const handing = leaving && !isOpen(detent) ? leaving : undefined;
  /** v119 resizeForTap (:507-548) and retire (:613-651), run once on the sheet as it is drawn for the change. */
  const animate = useCallback((element: HTMLElement | null) => {
    sectionRef.current = element;
    if (!element || !animates()) return;
    stop(motionsRef);
    element.removeAttribute("data-alpha-sliding");
    const drawnHeight = element.getBoundingClientRect().height;
    if (!growing && !handing) {
      shownRef.current = drawnHeight;
      return;
    }
    const header = element.querySelector<HTMLElement>("[data-alpha-chat-header]");
    const block = composerBlock(element);
    const fit = headerFit(element, block);
    const resize: KeyframeAnimationOptions = { duration: 420, easing: SHEET_EASE, fill: "forwards" };
    const finish = () => setSeen((s) => ({ ...s, growing: undefined, leaving: undefined }));
    if (growing) {
      ghostRef.current?.remove();
      const from = growing.from === "shown" ? shownRef.current : growing.from ?? block;
      if (Math.abs(drawnHeight - from) < 2) {
        shownRef.current = drawnHeight;
        finish();
        return;
      }
      const [grow, ...rest] = slide(element, from, drawnHeight, resize);
      const motions = [grow, ...rest, ...(header ? [header.animate(revealFrames(from, drawnHeight, fit), { duration: resize.duration, easing: "linear" })] : [])];
      motionsRef.current = motions;
      const settled = () => {
        if (motionsRef.current !== motions) return;
        stop(motionsRef);
        element.removeAttribute("data-alpha-sliding");
        finish();
      };
      grow?.finished.then(settled, settled);
      return;
    }
    if (!handing) return;
    const from = handing.height ?? drawnHeight;
    const to = handing.tap ? block : 0;
    const ghost = ghostOf(element, handing.tap);
    ghostRef.current?.remove();
    ghostRef.current = ghost;
    const ghostHeader = ghost.querySelector<HTMLElement>("[data-alpha-chat-header]");
    slide(ghost, from, to, resize);
    ghostHeader?.animate(revealFrames(from, to, handing.tap ? fit : headerFit(element, 0)), { duration: resize.duration, easing: "linear", fill: "forwards" });
    const fade = handing.tap
      ? ghost.animate([{ opacity: 1 }, { opacity: 0 }], { duration: CLOSE_FADE_MS, delay: CLOSE_MS - CLOSE_FADE_MS, easing: "linear", fill: "forwards" })
      : ghost.animate([{ opacity: handing.opacity ?? 1 }, { opacity: 0 }], { duration: 200, easing: "ease", fill: "forwards" });
    const gone = () => ghost.remove();
    fade.finished.then(gone, gone);
    finish();
  }, [growing, handing]);

  const { full, half } = sheetBounds(viewport);
  const keptHeight = detent === "Sheet" && kept > 0 ? restingHeight(kept / shareScale, full, half) : undefined;
  const resting = keptHeight === undefined ? undefined : covered ? keyboardResting(keptHeight, full) : keptHeight;
  const style: CSSProperties = live?.drawn
    ? live.landed || live.hold === undefined
      ? { transition: live.landed ? live.hold === undefined ? PANEL_TRANSITION : settlingTransition : "none", height: live.painted.height, opacity: live.painted.opacity, borderRadius: live.painted.radius }
      : { transition: "none", height: live.hold, minHeight: 0, maxHeight: "none", opacity: live.painted.opacity, borderRadius: live.painted.radius }
    : leaving
      ? { transition: "none", ...(leaving.height === undefined ? {} : { height: leaving.height, opacity: leaving.opacity }) }
      : isOpen(detent) ? { transition: growing && growing.from === undefined ? openingTransition : settlingTransition, ...(resting === undefined ? {} : { height: resting }) } : {};
  return {
    /** A drag or a settle draws the sheet, whatever Ask Alpha's detent says. */
    drawn: live?.drawn === true || leaving !== undefined,
    /** The bar or pill under a sheet pulled down onto it or shrinking onto it. */
    underlay: (live?.form === "open" && !live.landed) || leaving !== undefined,
    leaving: leaving !== undefined,
    style,
    ref: animate,
    gesture,
    done,
  };
}

/**
 * v119's chat scrim over the page outside an open sheet (scrimSw, :1284-1338): a tap, or a press that moves past the
 * slop and is then followed wherever it goes, lowers Ask Alpha when it ends. While the bar is typed in, it only leaves
 * the field, whose blur rests Ask Alpha once, so a second step Back never leaves the app.
 */
export function ChatScrim({ typing, field, onLower }: { typing: boolean; field: RefObject<HTMLTextAreaElement | null>; onLower: () => void }) {
  const pressRef = useRef<{ pointer: number; x: number; y: number; moved: boolean } | undefined>(undefined);
  const attachTouchGuard = useCallback((element: HTMLDivElement | null) => {
    if (!element) return;
    const blockGhostClick = (event: TouchEvent) => {
      if (event.cancelable) event.preventDefault();
    };
    const onEscape = (event: KeyboardEvent) => {
      if (event.key !== "Escape" || event.defaultPrevented) return;
      const doc = element.ownerDocument;
      const node = event.target instanceof Element ? event.target : doc.activeElement;
      if (node instanceof Element && node.closest("[role=dialog],[role=alertdialog],[role=menu]")) return;
      event.preventDefault();
      if (typing && field.current !== null && doc.activeElement === field.current) return field.current.blur();
      onLower();
    };
    element.addEventListener("touchstart", blockGhostClick, { passive: false });
    element.addEventListener("touchend", blockGhostClick, { passive: false });
    element.ownerDocument.addEventListener("keydown", onEscape);
    return () => {
      element.removeEventListener("touchstart", blockGhostClick);
      element.removeEventListener("touchend", blockGhostClick);
      element.ownerDocument.removeEventListener("keydown", onEscape);
    };
  }, [field, onLower, typing]);
  return (
    <div
      ref={attachTouchGuard}
      aria-hidden
      data-alpha-chat-scrim=""
      className="fixed inset-0 z-dock touch-none"
      onClick={(event) => {
        event.preventDefault();
        event.stopPropagation();
      }}
      onPointerDown={(event) => {
        event.preventDefault();
        if (!event.isPrimary) return;
        pressRef.current = { pointer: event.pointerId, x: event.clientX, y: event.clientY, moved: false };
      }}
      onPointerMove={(event) => {
        const press = pressRef.current;
        if (!press || press.pointer !== event.pointerId || press.moved || Math.hypot(event.clientX - press.x, event.clientY - press.y) < TAP_SLOP) return;
        press.moved = true;
        try {
          event.currentTarget.setPointerCapture(event.pointerId);
        } catch {
          return;
        }
      }}
      onPointerUp={(event) => {
        if (pressRef.current?.pointer !== event.pointerId) return;
        pressRef.current = undefined;
        const typed = field.current;
        if (typing && typed !== null && typed.ownerDocument.activeElement === typed) return typed.blur();
        onLower();
      }}
      onPointerCancel={() => { pressRef.current = undefined; }}
    />
  );
}

/** The strip above a full-screen sheet, which as v119's strip (template.html:4449) is also its handle: a drag down from it lowers the sheet, and its own taps stay taps. */
export function DragStrip({ gesture, children }: { gesture: AssistantPull; children: ReactNode }) {
  const drag = useAssistantBarDrag({ onStart: gesture.onPress, onDrag: gesture.onDrag, onRelease: gesture.onRelease, onCancel: gesture.onCancel, from: "strip" });
  return <div data-alpha-strip="" className="touch-none" {...drag}>{children}</div>;
}
