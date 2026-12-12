import { type ComponentProps, type KeyboardEvent, type PointerEvent, type ReactNode, useRef } from "react";
import { LayoutGrid } from "lucide-react";
import { cn } from "../../lib/cn.ts";
import { HomeTile } from "./HomeTile.tsx";
import { type LauncherHold, launcherPressSlop } from "./launcherPress.ts";

/** One tile Home shows: one of Alpha's own apps or an installed app, named by the launcher's own id. */
export type HomeTileItem = {
  id: string;
  label: string;
  /** The app's icon; decorative. */
  icon: ReactNode;
  /** What waits in the app; given only for Phone, Messages and Inbox, and never while Home is being edited. */
  badge?: string;
  inert?: boolean;
};

/** A tile moved to just before, or with `behind` just after, the tile `onto`. */
export type HomeTileMove = { id: string; onto: string; behind: boolean };

export type HomeTileGridProps = Omit<ComponentProps<"nav">, "children"> & {
  /** The tiles shown, in Home's order. */
  tiles: readonly HomeTileItem[];
  /** Home is being edited: tiles are removed and moved, not opened. */
  editing?: boolean;
  /** Opens a tile's app; left out where nothing may be opened. */
  onOpen?: (id: string) => void;
  /** Opens the phone's installed Apps drawer after the saved icons. */
  onOpenDrawer?: () => void;
  drawerInert?: boolean;
  /** Starts editing, from a long press or the context menu key on a tile; left out where editing may not start. */
  onBeginEditing?: () => void;
  /** Schedules and cancels a stationary press on a tile. */
  hold?: LauncherHold;
  /** Replaces each app tile's gesture surface when its owning frame or route changes without unmounting the Apps opener. */
  tileGestureScope?: string;
  /** While editing, takes a tile off Home, by its control or Delete; left out while a change is being saved. */
  onRemove?: (id: string) => void;
  /** While editing, moves a tile, by dragging it onto another or with the arrow keys; left out while a change is being saved. */
  onMove?: (move: HomeTileMove) => void;
};

/** App grids keep four columns while the measured text fits, then give each label more room. */
export const tileColumns = "grid grid-cols-[repeat(auto-fill,minmax(min(100%,max(calc(25%_-_.5px),calc(62px_*_var(--alpha-text-scale,1)))),1fr))] gap-y-[calc(var(--alpha-home-spacing,var(--spacing))*6)]";

const steps: Partial<Record<string, -1 | 1>> = { ArrowLeft: -1, ArrowUp: -1, ArrowRight: 1, ArrowDown: 1 };

type Drag = {
  readonly id: string;
  readonly pointer: number;
  readonly cell: HTMLElement;
  grid?: HTMLElement;
  readonly x: number;
  readonly y: number;
  readonly scale: number;
  moved: boolean;
};

/**
 * Home's tiles. While editing, a tile is dragged onto another, moved with the arrow keys and
 * removed with Delete; keyboard focus stays on the tile it moved.
 * @model spec/app/home/tiles.md
 */
export function HomeTileGrid({ tiles, editing = false, onOpen, onOpenDrawer, drawerInert, onBeginEditing, hold, tileGestureScope, onRemove, onMove, className, ...props }: HomeTileGridProps) {
  const draggingRef = useRef<Drag | undefined>(undefined);
  const movedRef = useRef<{ id: string; from: number } | null>(null);

  const keys = (event: KeyboardEvent, index: number, id: string) => {
    const step = steps[event.key];
    const onto = step === undefined ? undefined : tiles[index + step];
    if (onto && onMove) {
      event.preventDefault();
      movedRef.current = { id, from: index };
      onMove({ id, onto: onto.id, behind: step === 1 });
    } else if ((event.key === "Delete" || event.key === "Backspace") && onRemove) {
      event.preventDefault();
      onRemove(id);
    }
  };

  const clearDrag = () => {
    const drag = draggingRef.current;
    if (!drag) return;
    draggingRef.current = undefined;
    try {
      if (drag.grid?.hasPointerCapture?.(drag.pointer)) drag.grid.releasePointerCapture(drag.pointer);
    } catch {
      drag.grid = undefined;
    }
    drag.cell.style.removeProperty("transform");
    drag.cell.removeAttribute("data-home-dragging");
  };
  const startDrag = (event: PointerEvent<HTMLButtonElement>, id: string) => {
    if (!event.isPrimary || event.button !== 0) return;
    clearDrag();
    const cell = event.currentTarget.closest<HTMLElement>("[data-home-cell]");
    if (!cell) return;
    const width = cell.getBoundingClientRect().width;
    draggingRef.current = { id, pointer: event.pointerId, cell, x: event.clientX, y: event.clientY, scale: width > 0 ? cell.offsetWidth / width : 1, moved: false };
  };
  const moveDrag = (event: PointerEvent<HTMLElement>) => {
    const drag = draggingRef.current;
    if (!drag || drag.pointer !== event.pointerId) return;
    if (!editing || !onMove || drag.cell.closest("[inert]")) { clearDrag(); return; }
    const dx = (event.clientX - drag.x) * drag.scale;
    const dy = (event.clientY - drag.y) * drag.scale;
    if (!drag.moved) {
      if (Math.hypot(dx, dy) <= launcherPressSlop) return;
      if (event.nativeEvent.isTrusted) {
        try {
          event.currentTarget.setPointerCapture(event.pointerId);
          drag.grid = event.currentTarget;
        } catch {
          drag.grid = undefined;
        }
      }
      drag.moved = true;
      drag.cell.setAttribute("data-home-dragging", "");
    }
    drag.cell.style.transform = `translate3d(${dx}px, ${dy}px, 0)`;
  };
  const endDrag = (event: PointerEvent<HTMLElement>) => {
    const drag = draggingRef.current;
    if (!drag || drag.pointer !== event.pointerId) return;
    clearDrag();
    if (!drag.moved || !editing || !onMove || drag.cell.closest("[inert]")) return;
    event.preventDefault();
    event.stopPropagation();
    const grid = event.currentTarget;
    const target = grid.ownerDocument.elementsFromPoint(event.clientX, event.clientY)
      .map((node) => node.closest<HTMLElement>("[data-home-cell]"))
      .find((cell) => cell && cell !== drag.cell && grid.contains(cell));
    const onto = target?.querySelector<HTMLElement>("[data-home-tile]")?.dataset.homeTile;
    const fromIndex = tiles.findIndex((tile) => tile.id === drag.id);
    const toIndex = tiles.findIndex((tile) => tile.id === onto);
    if (onto && fromIndex >= 0 && toIndex >= 0) onMove({ id: drag.id, onto, behind: toIndex > fromIndex });
  };
  const cancelDrag = (event: PointerEvent<HTMLElement>) => {
    if (draggingRef.current?.pointer === event.pointerId) clearDrag();
  };

  return (
    <nav
      aria-label="Apps on Home"
      data-story='spec/app/home/index.md, "Story: Open an app"' data-quint="tilesShown"
      className={cn(tileColumns, "px-[calc(var(--alpha-home-spacing,var(--spacing))*4)]", className)}
      onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget)) movedRef.current = null;
      }}
      onPointerMove={moveDrag}
      onPointerUp={endDrag}
      onPointerCancel={cancelDrag}
      onPointerLeave={(event) => { if (!draggingRef.current?.moved) cancelDrag(event); }}
      onLostPointerCapture={(event) => { if (event.target === event.currentTarget) cancelDrag(event); }}
      {...props}
    >
      {tiles.map((tile, index) => (
        <HomeTile
          key={tile.id}
          gestureScope={tileGestureScope}
          data-home-tile={tile.id}
          label={tile.label}
          icon={tile.icon}
          badge={tile.badge}
          inert={tile.inert || undefined}
          editing={editing}
          aria-keyshortcuts={editing ? "ArrowLeft ArrowRight ArrowUp ArrowDown Delete" : undefined}
          ref={(button: HTMLButtonElement | null) => {
            if (!editing) { movedRef.current = null; return; }
            const moved = movedRef.current;
            if (button && moved?.id === tile.id && index !== moved.from) {
              movedRef.current = null;
              if (document.activeElement !== button) button.focus();
            }
          }}
          {...(editing
            ? {
                onRemove: onRemove && (() => onRemove(tile.id)),
                onKeyDown: (event) => keys(event, index, tile.id),
                onPointerDown: onMove && ((event) => startDrag(event, tile.id)),
                "data-alpha-own-gesture": "",
              }
            : {
                disabled: !onOpen,
                onClick: onOpen && (() => onOpen(tile.id)),
                hold,
                onHold: onBeginEditing,
              })}
        />
      ))}
      {onOpenDrawer && !editing && (
        <HomeTile label="Apps" icon={<LayoutGrid className="size-7.5" />}
          inert={drawerInert || undefined} data-screen-shown={drawerInert ? "" : undefined} aria-haspopup="dialog" data-focus-key="home-apps" onClick={onOpenDrawer} />
      )}
    </nav>
  );
}
