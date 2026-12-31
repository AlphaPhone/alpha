import { type ComponentProps, useCallback, useRef } from "react";
import tokens from "@repo/design-system/tokens.json" with { type: "json" };
import { cn } from "../../lib/cn.ts";

export type MapsSheetProps = Omit<ComponentProps<"section">, "ref"> & {
  /** How tall the sheet stands from the foot of the screen: pixels, or a CSS length such as `calc(100% - 104px)`. */
  height: number | string;
  /** A sheet with a limit grows from its preferred height to this length, then scrolls within it. */
  growTo?: string;
};

/** The highest a sheet stands: under the search field. */
export const mapsSheetLimit = "calc(100% - max(104px, var(--alpha-safe-top, 0px) + 5.5rem))";

/** The design system's slow standard motion, as a Web Animation's timing. */
const glideTiming = { duration: Number.parseFloat(tokens.motion.duration.slow), easing: tokens.motion.ease.standard };

const reducedMotion = () => typeof window !== "undefined" && window.matchMedia?.("(prefers-reduced-motion: reduce)").matches === true;

/** How far `node` is drawn below where its layout puts it: a glide still on its way, or a finger dragging it. */
const shifted = (node: HTMLElement) => Number.parseFloat(getComputedStyle(node).getPropertyValue("translate").split(" ")[1] ?? "") || 0;

const glides = new WeakMap<Element, Animation>();

/** Moves `node` from `offset` pixels below its place back into it, on the compositor; at once where motion is reduced. */
function glideFrom(node: HTMLElement, offset: number): void {
  glides.get(node)?.cancel();
  node.style.translate = "";
  if (offset === 0 || typeof node.animate !== "function" || reducedMotion()) return;
  const motion = node.animate([{ translate: `0 ${offset}px` }, { translate: "0 0" }], glideTiming);
  motion.finished.catch(() => undefined);
  glides.set(node, motion);
}

/** Glides `node`, dragged by a finger that has let go, from where the finger left it back into its place. */
export function glideBack(node: HTMLElement): void {
  if (node.style.translate !== "") glideFrom(node, shifted(node));
}

/** Stops `node`'s glide where it is drawn, so a finger that grabs it mid-glide moves it from there; returns that offset. */
export function holdGlide(node: HTMLElement): number {
  const offset = shifted(node);
  glides.get(node)?.cancel();
  glides.delete(node);
  node.style.translate = offset === 0 ? "" : `0 ${offset}px`;
  return offset;
}

/**
 * A ref for an element standing over the foot of the map that glides to its new place whenever `at`, where it stands,
 * changes: its height or offset is laid out once, and the move is played as a translate from where it was drawn, so
 * the map under it is never laid out again while it moves.
 */
export function useGlide(at: unknown) {
  const seenRef = useRef<{ readonly at: unknown; readonly rise: number } | undefined>(undefined);
  return useCallback((node: HTMLElement | null) => {
    if (node === null) return;
    const parent = node.offsetParent;
    const rise = () => (parent instanceof HTMLElement ? parent.clientHeight : 0) - node.offsetTop;
    const before = seenRef.current;
    const now = rise();
    seenRef.current = { at, rise: now };
    if (before !== undefined && before.at !== at && before.rise !== now) glideFrom(node, now - before.rise + shifted(node));
    if (typeof ResizeObserver === "undefined") return;
    const watcher = new ResizeObserver(() => { seenRef.current = { at, rise: rise() }; });
    watcher.observe(node);
    if (parent instanceof HTMLElement) watcher.observe(parent);
    return () => watcher.disconnect();
  }, [at]);
}

/** The sheet that rises over the foot of the map: the search, a place or its directions. */
export function MapsSheet({ height, growTo, className, style, children, ...props }: MapsSheetProps) {
  const size = typeof height === "number" ? `${height}px` : height;
  const sizing = growTo === undefined ? { height, maxHeight: mapsSheetLimit } : { minHeight: `min(${size}, ${growTo})`, maxHeight: growTo };
  const glideRef = useGlide(size);
  return (
    <section
      ref={glideRef}
      style={{ ...style, ...sizing }}
      className={cn(
        "absolute inset-x-0 bottom-0 z-20 flex flex-col rounded-t-sheet border-t border-border/60 bg-popover text-popover-foreground shadow-sheet motion-safe:animate-rise after:absolute after:inset-x-0 after:top-full after:h-dvh after:bg-popover dark:border-border dark:shadow-sheet-dark",
        className,
      )}
      {...props}
    >
      <div className="flex min-h-0 flex-1 flex-col overflow-hidden rounded-t-sheet">{children}</div>
    </section>
  );
}
