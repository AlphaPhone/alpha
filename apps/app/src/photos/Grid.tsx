// spec/app/photos/index.md, "While Photos is open, the owner can pinch the grid between three, four and five columns"
import type { Effect, ManagedRuntime } from "effect";
import { Check, Heart, Image, Play } from "lucide-react";
import { memo, useCallback, useMemo, useRef, useState, type FocusEvent, type KeyboardEvent, type MouseEvent, type RefCallback, type TouchEvent, type UIEvent } from "react";
import { Button, cn, dockClearance, focusRing } from "@repo/ui";
import type { Density } from "../../gen/app__photos.ts";
import { headingOf } from "../runtime/ui.tsx";
import { taken, type Row } from "./catalog.vibe";
import { thumbnailBatch, viewportThumbnails } from "./photos.vibe";

type Thumbnails = ReadonlyMap<number, string>;
type ThumbnailContext = Effect.Services<ReturnType<typeof viewportThumbnails>>;

const viewportInset = "192px 0px";
const thumbnailRoom = 144;

type GridObserver = {
  observe(line: HTMLDivElement, ids: string): void;
  forget(line: HTMLDivElement): void;
};

function useThumbnails(runtime: ManagedRuntime.ManagedRuntime<ThumbnailContext, unknown>, revision: number, trash: boolean) {
  const view = `${revision}:${trash}`;
  const [rendered, setRendered] = useState<{ scope: string; images: Thumbnails }>();
  const [visibleWindow, setVisibleWindow] = useState<{ scope: string; lines: ReadonlySet<number> | null }>();
  const observingRef = useRef<GridObserver | undefined>(undefined);
  const connect = useCallback((root: HTMLDivElement | null) => {
    if (!root) return;
    if (typeof IntersectionObserver === "undefined") {
      setVisibleWindow({ scope: view, lines: null });
      return;
    }
    const pane = root;
    if (pane.clientHeight === 0 || pane.clientWidth === 0) setVisibleWindow({ scope: view, lines: null });
    const active = new Map<Element, readonly number[]>();
    const membership = new WeakMap<Element, readonly number[]>();
    const pixels = new Map<number, string>();
    const attempts = new Map<number, number>();
    let closed = false;
    let reading = false;

    function publishWindow() {
      if (closed || pane.clientHeight === 0 || pane.clientWidth === 0) return;
      const next = new Set([...active.values()].flatMap(([first]) => first === undefined ? [] : [first]));
      setVisibleWindow((previous) => {
        if (previous?.scope === view && previous.lines && previous.lines.size === next.size
          && [...next].every((line) => previous.lines?.has(line))) return previous;
        return { scope: view, lines: next };
      });
    }
    function wanted(): Set<number> {
      return new Set([...active.values()].flat().slice(0, thumbnailRoom));
    }
    function publish() {
      setRendered({ scope: view, images: new Map(pixels) });
    }
    async function settle() {
      if (closed) return;
      const current = wanted();
      let removed = false;
      for (const id of pixels.keys()) if (!current.has(id)) { pixels.delete(id); removed = true; }
      for (const id of attempts.keys()) if (!current.has(id)) attempts.delete(id);
      if (removed) publish();
      if (reading) return;
      const missing = [...current].filter((id) => !pixels.has(id) && (attempts.get(id) ?? 0) < 2).slice(0, thumbnailBatch);
      if (missing.length === 0) return;
      reading = true;
      const read = await runtime.runPromiseExit(viewportThumbnails(missing, { revision, trash }));
      reading = false;
      if (closed) return;
      const latest = wanted();
      for (const id of missing) {
        if (!latest.has(id)) continue;
        const image = read._tag === "Success" ? read.value.get(id) : undefined;
        if (image) {
          pixels.set(id, image);
          attempts.delete(id);
        } else {
          attempts.set(id, (attempts.get(id) ?? 0) + 1);
        }
      }
      publish();
      void settle();
    }

    const observer = new IntersectionObserver((changes) => {
      if (closed) return;
      for (const change of changes) {
        const line = change.target;
        if (!change.isIntersecting || !line.isConnected) {
          active.delete(line);
        } else {
          active.set(line, membership.get(line) ?? []);
        }
      }
      publishWindow();
      void settle();
    }, { root, rootMargin: viewportInset });
    const resizer = typeof ResizeObserver === "undefined" ? undefined : new ResizeObserver(() => {
      if (closed || pane.clientHeight === 0 || pane.clientWidth === 0) return;
      if (active.size > 0) publishWindow();
    });
    resizer?.observe(pane);
    observingRef.current = {
      observe(line, ids) {
        membership.set(line, ids.split(",").map(Number).filter((id) => id > 0 && Number.isSafeInteger(id)));
        observer.observe(line);
      },
      forget: (line) => {
        observer.unobserve(line);
        if (active.delete(line)) publishWindow();
        void settle();
      },
    };
    for (const line of root.querySelectorAll<HTMLDivElement>("[data-alpha-grid-line]")) observingRef.current.observe(line, line.dataset.alphaGridLine ?? "");
    return () => {
      closed = true;
      observingRef.current = undefined;
      observer.disconnect();
      resizer?.disconnect();
      active.clear();
      pixels.clear();
      attempts.clear();
    };
  }, [runtime, revision, trash, view]);
  const observeLine = useCallback((line: HTMLDivElement | null, ids: string) => {
    if (!line) return;
    observingRef.current?.observe(line, ids);
    return () => observingRef.current?.forget(line);
  }, []);
  const visibleLines = visibleWindow?.scope === view ? visibleWindow.lines : undefined;
  return { connect, observeLine, visibleLines, images: rendered?.scope === view ? rendered.images : undefined };
}

type Placed = { readonly number: number; readonly row: Row; readonly captureTime?: string };
export type MediaGridScreen = (tile: Placed, position: number) => {
  readonly label: string;
  readonly destination: "photos-still-viewer" | "photos-clip-viewer";
  readonly bind: RefCallback<HTMLButtonElement>;
} | undefined;

/**
 * One line of the grid, which stays in flow at the same height between visible visits. Only a present line takes the
 * images, the selection and the time, so a line off screen is skipped whenever the window or a thumbnail batch changes.
 */
const ThumbnailLine = memo(function ThumbnailLine({ line, members, index, observe, style, present, images, selection, trashed, now, interactive, focus, screen }: {
  readonly line: readonly Placed[];
  readonly members: string;
  readonly index: number;
  readonly observe: (node: HTMLDivElement | null, members: string) => (() => void) | undefined;
  readonly style: string;
  readonly present: boolean;
  readonly images?: Thumbnails;
  readonly selection?: ReadonlySet<number>;
  readonly trashed: boolean;
  readonly now?: number;
  readonly interactive: boolean;
  readonly focus: (button: HTMLButtonElement | null) => void;
  readonly screen?: MediaGridScreen;
}) {
  const mark = useCallback((node: HTMLDivElement | null) => observe(node, members), [observe, members]);
  return <div ref={mark} data-alpha-grid-line={members} data-alpha-grid-start={screen ? index : undefined} className={cn("mb-0.5 grid gap-0.5 [content-visibility:auto]", style)}>
    {present ? line.map((tile, offset) =>
      <Tile key={tile.number} number={tile.number} row={tile.row} image={images?.get(tile.number)} selected={selection?.has(tile.number)} trashed={trashed} captureTime={tile.captureTime}
        daysLeft={now !== undefined && tile.row.kind === "phone" ? trashDaysLeft(tile.row.item.expiresAt, now) : undefined} interactive={interactive} focus={focus}
        privateLabels={screen !== undefined} position={index + offset + 1} screen={screen?.(tile, index + offset)} />)
      : <span aria-hidden className="aspect-square" />}
  </div>;
});

type TileProps = {
  readonly number: number;
  readonly row: Row;
  readonly image?: string;
  readonly selected?: boolean;
  readonly trashed: boolean;
  readonly daysLeft?: number;
  readonly captureTime?: string;
  readonly interactive: boolean;
  readonly focus: (button: HTMLButtonElement | null) => void;
  readonly privateLabels: boolean;
  readonly position: number;
  readonly screen?: ReturnType<MediaGridScreen>;
};

const timeOfDay = new Intl.DateTimeFormat(undefined, { timeStyle: "short" });

function timing(seconds: number): string {
  const whole = Math.max(0, Math.floor(seconds));
  return `${Math.floor(whole / 60)}:${String(whole % 60).padStart(2, "0")}`;
}

/** The start of the day `at` falls on, which day headings count back from: it moves once a day, so the grid regroups only then. */
export function startOfDay(at: number): number {
  return new Date(at).setHours(0, 0, 0, 0);
}

export function trashDaysLeft(expiresAt: number | undefined, now: number): number | undefined {
  return expiresAt !== undefined && Number.isFinite(expiresAt) && expiresAt > 0 ? Math.max(0, Math.ceil((expiresAt - now) / 86_400_000)) : undefined;
}

export function trashDaysLabel(days: number): string {
  return `${days} ${days === 1 ? "day" : "days"} left`;
}

const Tile = memo(function Tile({ number, row, image, selected, trashed, daysLeft, captureTime, interactive, focus, privateLabels, position, screen }: TileProps) {
  const video = row.kind === "phone" ? row.item.kind === "video" : row.item.mimeType.startsWith("video/");
  const kind = video ? "Video" : "Photo";
  const name = row.item.name?.trim() || (captureTime === undefined ? kind : `${kind}, ${captureTime}`);
  const starred = !trashed && row.item.favorite === true;
  const tile = {
    type: "button",
    "data-alpha-media-key": number,
    "aria-label": name,
    "aria-pressed": selected,
    "aria-description": daysLeft === undefined ? undefined : trashDaysLabel(daysLeft),
    disabled: !interactive,
    className: cn(focusRing, "relative grid aspect-square min-h-0 min-w-0 touch-pan-y place-items-center overflow-hidden bg-secondary focus-visible:z-10 focus-visible:-outline-offset-2"),
  } as const;
  const content = (
    <>
      {image ? <img src={image} loading="lazy" decoding="async" alt="" className={cn("absolute inset-0 size-full object-cover transition-transform duration-fast", selected && "scale-88 rounded-box")} /> : <Image aria-hidden className="size-6 text-muted-foreground" />}
      {starred && <span aria-label="Favorite"
        // eslint-disable-next-line better-tailwindcss/no-unknown-classes -- design.md, "Dark": favorites on an image keep the dark contrast surface in either theme
        className="dark absolute top-1.5 left-1.5 grid size-4.5 place-items-center rounded-full bg-background/75 text-foreground"><Heart aria-hidden className="size-3 fill-current" /></span>}
      {daysLeft !== undefined && <span aria-hidden
        // eslint-disable-next-line better-tailwindcss/no-unknown-classes -- design.md, "Dark": the expiry badge stays readable on a photo in either theme
        className="dark absolute bottom-1 left-1.5 rounded-sm bg-background/60 px-0.5 text-caption font-bold text-foreground">{daysLeft}d</span>}
      {video && <span data-screen-withheld={privateLabels ? "" : undefined}
        // eslint-disable-next-line better-tailwindcss/no-unknown-classes -- design.md, "Dark": video length stays white on a dark plate over any frame
        className="dark absolute right-1.5 bottom-1.25 flex items-center gap-0.75 rounded-lg bg-background/70 px-1 py-0.5 text-badge font-semibold text-foreground tabular-nums"><Play aria-hidden className="size-2.75 fill-current" />{timing(row.item.duration ?? 0)}</span>}
      {selected !== undefined && <span aria-hidden
        // eslint-disable-next-line better-tailwindcss/no-unknown-classes -- design.md, "Dark": selection mark keeps a white ring over any frame
        className={cn("dark absolute top-1.5 right-1.5 grid size-5.5 place-items-center rounded-full text-foreground", selected ? "bg-alpha ring-2 ring-foreground" : "bg-background/35 inset-ring-2 inset-ring-foreground")}>{selected && <Check className="size-3.5" />}</span>}
    </>
  );
  return screen ? (
    <button {...tile} ref={(button) => { focus(button); return screen.bind(button); }}
      data-story='spec/app/photos/viewer.md, "Story: Look at a photo or video"' data-quint="openItem"
      data-alpha-media-position={position} data-screen-label={screen.label} data-alpha-suite-control={screen.destination}
      data-screen-press-receipt="" data-screen-fully-visible="">{content}</button>
  ) : <button {...tile} ref={focus} data-screen-withheld={privateLabels ? "" : undefined}>{content}</button>;
});

const sizes = {
  Spacious: { columns: 3, style: "grid-cols-3 [contain-intrinsic-size:auto_33cqw]", larger: "Spacious", smaller: "Regular" },
  Regular: { columns: 4, style: "grid-cols-4 [contain-intrinsic-size:auto_25cqw]", larger: "Spacious", smaller: "Compact" },
  Compact: { columns: 5, style: "grid-cols-5 [contain-intrinsic-size:auto_20cqw]", larger: "Regular", smaller: "Compact" },
} as const satisfies Record<Density, { columns: number; style: string; larger: Density; smaller: Density }>;

function touchDistance(event: TouchEvent<HTMLDivElement>): number {
  if (event.touches.length !== 2) return 0;
  const [first, second] = [event.touches[0], event.touches[1]];
  return first && second ? Math.hypot(first.clientX - second.clientX, first.clientY - second.clientY) : 0;
}

interface MediaGridProps {
  readonly rows: readonly { readonly number: number; readonly row: Row }[];
  readonly selection?: ReadonlySet<number>;
  readonly grouped?: boolean;
  readonly density: Density;
  readonly runtime: ManagedRuntime.ManagedRuntime<ThumbnailContext, unknown>;
  readonly revision: number;
  readonly trash: boolean;
  readonly resize: (density: Density) => void;
  /** The start of Alpha's today, which the day headings count back from. */
  readonly day: number;
  /** Alpha's latest time, which Recently deleted counts the days left from. */
  readonly now?: number;
  readonly open?: (number: number, button?: HTMLButtonElement, trusted?: boolean) => void;
  readonly screen?: MediaGridScreen;
  readonly start?: (number: number) => void;
  readonly more?: () => void;
}

/** The file button an event reached, including touches and clicks on its contents. */
function mediaNumber(target: EventTarget | null): number | undefined {
  if (!(target instanceof Element)) return undefined;
  const number = Number(target.closest("button[data-alpha-media-key]")?.getAttribute("data-alpha-media-key"));
  return Number.isSafeInteger(number) && number > 0 ? number : undefined;
}

/** The most recent photos come first in a grid, with day headings in the Library. */
export const MediaGrid = memo(function MediaGrid({ rows, selection, grouped, density, runtime, revision, trash, resize, day, now, open, screen, start, more }: MediaGridProps) {
  const { connect, observeLine, visibleLines, images } = useThumbnails(runtime, revision, trash);
  const [focused, setFocused] = useState<number>();
  const [requested, setRequested] = useState<number>();
  const pendingFocusRef = useRef<number | undefined>(undefined);
  const focus = useCallback((button: HTMLButtonElement | null) => {
    if (!button || pendingFocusRef.current === undefined || mediaNumber(button) !== pendingFocusRef.current) return;
    pendingFocusRef.current = undefined;
    button.focus();
    setRequested(undefined);
  }, []);
  const pinchRef = useRef<{ distance: number; start: Density; ratio: number; shown: readonly HTMLElement[] } | undefined>(undefined);
  const anchorRef = useRef<{ density: Density; member: string; offset: number; focused: number | undefined } | undefined>(undefined);
  const placeAnchor = useCallback((section: HTMLElement | null) => {
    const saved = anchorRef.current;
    const pane = section?.parentElement;
    if (!pane || !saved || saved.density !== density) return;
    anchorRef.current = undefined;
    const line = Array.from(pane.querySelectorAll<HTMLElement>("[data-alpha-grid-line]")).find((one) =>
      one.dataset.alphaGridLine?.split(",").includes(saved.member));
    if (line) pane.scrollTop += line.getBoundingClientRect().top - pane.getBoundingClientRect().top - saved.offset;
    const doc = pane.ownerDocument;
    if (saved.focused !== undefined && doc.activeElement === doc.body) {
      pane.querySelector<HTMLButtonElement>(`button[data-alpha-media-key="${saved.focused}"]`)?.focus({ preventScroll: true });
    }
  }, [density]);
  const size = sizes[density];
  const groups = useMemo(() => {
    const byDay = new Map<string, Array<(typeof rows)[number] & { readonly captureTime?: string }>>();
    for (const item of rows) {
      const date = taken(item.row);
      const label = grouped && Number.isFinite(date) && date > 0 ? headingOf(date, day) : "";
      const group = byDay.get(label) ?? [];
      if (!byDay.has(label)) byDay.set(label, group);
      const timestamp = item.row.item.name?.trim() ? 0 : date;
      group.push(timestamp > 0 ? { ...item, captureTime: `${headingOf(timestamp, day, true)} ${timeOfDay.format(timestamp)}` } : item);
    }
    let offset = 0;
    return [...byDay].map(([label, items]) => ({
      label,
      items,
      lines: Array.from({ length: Math.ceil(items.length / size.columns) }, (_, at) => {
        const start = at * size.columns;
        const line = items.slice(start, start + size.columns);
        const members = line.map((item) => item.number).join(",");
        const index = offset;
        offset += line.length;
        return { line, members, index };
      }),
    }));
  }, [rows, grouped, day, size.columns]);
  const order = useMemo(() => groups.flatMap(({ items }) => items.map(({ number }) => number)), [groups]);
  function choose(event: MouseEvent<HTMLDivElement>, action: MediaGridProps["open"]) {
    if (action === undefined) return;
    const number = mediaNumber(event.target);
    if (number === undefined) return;
    if (event.type === "contextmenu") event.preventDefault();
    const button = event.target instanceof Element ? event.target.closest("button[data-alpha-media-key]") : null;
    action(number, button instanceof HTMLButtonElement ? button : undefined, event.isTrusted);
  }
  function tab(event: KeyboardEvent<HTMLDivElement>) {
    if (open === undefined || event.key !== "Tab" || event.altKey || event.ctrlKey || event.metaKey) return;
    const number = mediaNumber(event.target);
    const current = number === undefined
      ? (event.shiftKey && event.target instanceof HTMLElement && event.target.hasAttribute("data-alpha-grid-more") ? order.length : -1)
      : order.indexOf(number);
    if (current < 0) return;
    const next = order[current + (event.shiftKey ? -1 : 1)];
    if (next === undefined || event.currentTarget.querySelector(`button[data-alpha-media-key="${next}"]`)) return;
    event.preventDefault();
    pendingFocusRef.current = next;
    setRequested(next);
  }
  function focusLeft(event: FocusEvent<HTMLDivElement>) {
    if (event.currentTarget.contains(event.relatedTarget)) return;
    pendingFocusRef.current = undefined;
    setRequested(undefined);
    setFocused(undefined);
  }
  function startPinch(event: TouchEvent<HTMLDivElement>) {
    anchorRef.current = undefined;
    letGoPinch();
    const distance = touchDistance(event);
    const [first, second] = [event.touches[0], event.touches[1]];
    if (distance <= 0 || !first || !second) return;
    const pane = event.currentTarget;
    const frame = pane.getBoundingClientRect();
    const middle = { x: (first.clientX + second.clientX) / 2, y: (first.clientY + second.clientY) / 2 };
    const shown = Array.from(pane.children).flatMap((section) => {
      const box = section.getBoundingClientRect();
      return section instanceof HTMLElement && section.tagName === "SECTION" && box.bottom > frame.top && box.top < frame.bottom ? [{ section, box }] : [];
    });
    for (const { section, box } of shown) section.style.transformOrigin = `${middle.x - box.left}px ${middle.y - box.top}px`;
    pinchRef.current = { distance, start: density, ratio: 1, shown: shown.map(({ section }) => section) };
  }
  function movePinch(event: TouchEvent<HTMLDivElement>) {
    const pinch = pinchRef.current;
    const distance = touchDistance(event);
    if (!pinch || distance <= 0) return;
    pinch.ratio = distance / pinch.distance;
    const scale = String(Math.min(1.25, Math.max(0.8, pinch.ratio)));
    for (const section of pinch.shown) section.style.scale = scale;
  }
  function letGoPinch() {
    const pinch = pinchRef.current;
    pinchRef.current = undefined;
    for (const section of pinch?.shown ?? []) {
      section.style.scale = "";
      section.style.transformOrigin = "";
    }
    return pinch;
  }
  function endPinch(event: TouchEvent<HTMLDivElement>) {
    const pinch = letGoPinch();
    if (!pinch) return;
    const start = sizes[pinch.start];
    const changed = pinch.ratio > 1.25 ? start.larger : pinch.ratio < 0.8 ? start.smaller : pinch.start;
    if (changed === pinch.start) return;
    const pane = event.currentTarget;
    const top = pane.getBoundingClientRect().top;
    const line = Array.from(pane.querySelectorAll<HTMLElement>("[data-alpha-grid-line]")).find((one) =>
      one.getBoundingClientRect().bottom > top);
    const member = line?.dataset.alphaGridLine?.split(",", 1)[0];
    if (line && member) {
      anchorRef.current = { density: changed, member, offset: line.getBoundingClientRect().top - top,
        focused: mediaNumber(pane.ownerDocument.activeElement) };
    }
    resize(changed);
  }
  function scrolled(event: UIEvent<HTMLDivElement>) {
    const pane = event.currentTarget;
    if (pane.scrollHeight - pane.scrollTop - pane.clientHeight < pane.clientHeight / 2) more?.();
  }
  return (
    <div ref={connect} data-alpha-app-scroll="photos" data-screen-scrollport={screen ? "" : undefined}
      className={cn("min-h-0 flex-1 touch-pan-y overflow-y-auto px-3 [container-type:inline-size]", dockClearance)} onScroll={scrolled}
      onClick={(event) => choose(event, open)} onContextMenu={(event) => choose(event, start)}
      onFocus={(event) => setFocused(mediaNumber(event.target))} onBlur={focusLeft} onKeyDown={tab}
      onTouchStart={startPinch} onTouchMove={movePinch} onTouchEnd={endPinch} onTouchCancel={letGoPinch}>
      {groups.map(({ label, items, lines }, index) => (
        <section key={label} ref={index === 0 ? placeAnchor : undefined} aria-label={label || "Photos"}>
          {label && <header data-screen-sticky="" className="sticky top-0 z-10 -mx-3 flex items-baseline justify-between gap-2 bg-background px-4 pt-2.5 pb-2"><h2 className="text-base font-semibold">{label}</h2><span className="text-xs text-muted-foreground tabular-nums">{items.length}</span></header>}
          {lines.map(({ line, members, index }) => {
            const first = line[0]?.number ?? 0;
            const present = (visibleLines === undefined ? index < thumbnailBatch : visibleLines === null || visibleLines.has(first))
              || line.some(({ number }) => number === focused || number === requested);
            return <ThumbnailLine key={first} line={line} members={members} index={index} observe={observeLine} style={size.style} present={present} screen={screen}
              images={present ? images : undefined} selection={present ? selection : undefined} now={present ? now : undefined}
              trashed={trash} interactive={open !== undefined} focus={focus} />;
          })}
        </section>
      ))}
      {more && <Button variant="secondary" data-alpha-grid-more="" className="mx-auto mt-4 block rounded-full" onClick={more}>Show more</Button>}
    </div>
  );
});
