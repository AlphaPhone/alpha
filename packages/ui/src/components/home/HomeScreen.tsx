import { isValidElement, memo, type ReactNode, type Ref, useCallback } from "react";
import { cn } from "../../lib/cn.ts";
import { dockClearance } from "../../lib/styles.ts";
import { Alert } from "../Alert.tsx";
import { Button } from "../Button.tsx";
import { AddToHomeSheet } from "./AddToHomeSheet.tsx";
import { HomeCardRow } from "./HomeCardRow.tsx";
import { HomeEditBar } from "./HomeEditBar.tsx";
import type { HomeNoticeMessage } from "./HomeNotice.tsx";
import { HomeTileGrid, type HomeTileItem, type HomeTileMove } from "./HomeTileGrid.tsx";
import { type LauncherHold, useLauncherPress } from "./launcherPress.ts";

/** The row and the grid draw again only when what they are given changes, not each time Home does while an app is over it. */
const CardRow = memo(HomeCardRow);
const TileGrid = memo(HomeTileGrid);

export type HomeScreenProps = {
  /** The cards drawn above the tiles, in order, each with its key; the row is not drawn without one, keeps its place while cards come and go, and starts again at its first card when that card changes. */
  cards?: readonly ReactNode[];
  /** Opens Android's confirmation for the qualified system updater. */
  onEnableSystemUpdates?: () => void;
  /** The account's current limitation while Home is uncovered. */
  planNotice?: { readonly kind: "NeedsPlan" | "KeptOffline"; readonly onDismiss: () => void };
  /** The tiles shown, in Home's order; left out until what was saved has been read. */
  tiles?: readonly HomeTileItem[];
  /** Home is being edited. */
  editing?: boolean;
  /** Only the edit bar takes input while Ask Alpha is raised on portrait Home. */
  portraitEditBar?: boolean;
  /** Another launcher surface is over Home. */
  covered?: boolean;
  /** Home is kept under an app that covers it, laid out for the way back: it names no page, so the app's own title is the page's only heading. */
  held?: boolean;
  /** The card rows remain visible while their controls cannot take input. */
  cardsInert?: boolean;
  /** The Apps tile remains visible while it cannot take input. */
  drawerInert?: boolean;
  /** The launcher reserves the status bar above the Home cards. */
  launcher?: boolean;
  /** Opens a tile's app; left out where nothing may be opened. */
  onOpenTile?: (id: string) => void;
  /** A press has begun on a tile, before it opens or holds: time to fetch what opening it needs. */
  onPressTile?: (id: string) => void;
  /** Opens the phone's installed Apps drawer. */
  onOpenDrawer?: () => void;
  /** Starts editing from a long press on a tile; left out off the phone, before the tiles are read and under a layer. */
  onBeginEditing?: (control?: HTMLButtonElement) => void;
  /** Schedules and cancels a stationary press on a tile. */
  hold?: LauncherHold;
  /** Replaces the tiles' gesture surface when its owning frame or route changes. */
  tileGestureScope?: string;
  /** While editing, takes a tile off Home; left out while a change is being saved. */
  onRemoveTile?: (id: string) => void;
  /** While editing, moves a tile beside another; left out while a change is being saved. */
  onMoveTile?: (move: HomeTileMove) => void;
  /** The Home scroller where the launcher can listen for a pull when Android is free. */
  scrollRef?: Ref<HTMLDivElement>;
  /** Opens Add to Home; left out when it is open or nothing is left to add. */
  onShowHidden?: (button: HTMLButtonElement) => void;
  /** Ends editing. */
  onDone?: (button: HTMLButtonElement) => void;
  /** A failure told while Home is being edited, shown in the edit bar. */
  notice?: HomeNoticeMessage;
  /** Add to Home is open. */
  adding?: boolean;
  /** Identifies the mounted Add to Home visit. */
  addVisit?: string;
  /** The frame of a Home sheet that leaves the neighboring Ask pane available. */
  addInFrame?: HTMLElement;
  /** What Add to Home lists: Alpha's own apps this phone admits that Home does not hold. */
  hidden?: readonly Omit<HomeTileItem, "badge">[];
  /** Puts an app back on Home from Add to Home; left out while a change is being saved. */
  onAddToHome?: (id: string, control: HTMLButtonElement) => void;
  /** Closes Add to Home. */
  onCloseAdding?: (control?: HTMLButtonElement) => boolean | void;
  className?: string;
};

function EditEmptyHome({ start, hold, scope }: { start: (control?: HTMLButtonElement) => void; hold?: LauncherHold; scope?: string }) {
  const activation = useLauncherPress(hold, start, (event) => start(event.currentTarget), scope);
  return (
    <Button variant="secondary" className="self-center" {...activation} data-screen-press-receipt=""
      data-story='spec/app/home/index.md, "Story: Edit Home"' data-quint="beginEditing">Edit Home</Button>
  );
}

/** Fit the 412-point Home proportions on narrow phones, keeping app faces at least 48px. */
const homeSpacing = "[--alpha-home-spacing:clamp(3px,calc(100cqi/103),var(--spacing))]";
const noop = () => undefined;

/**
 * Home: the day's cards and the owner's tiles; while editing, the edit bar and Add to Home. A pull down on its
 * empty space asks Android for its notifications.
 * @model spec/app/home/index.md
 */
export function HomeScreen({
  cards = [], onEnableSystemUpdates, planNotice, tiles, editing = false, portraitEditBar = false, covered = false, held = false, cardsInert = false, drawerInert = false, launcher = false, onOpenTile, onPressTile, onOpenDrawer, onBeginEditing, hold, tileGestureScope, onRemoveTile, onMoveTile, scrollRef,
  onShowHidden, onDone, notice, adding = false, addVisit, addInFrame, hidden = [], onAddToHome, onCloseAdding = noop, className,
}: HomeScreenProps) {
  const first = String(cards.find(isValidElement)?.key ?? "");
  const startAtFirstCard = useCallback((row: HTMLElement | null) => {
    if (!row || row.dataset.homeFirstCard === first) return;
    row.dataset.homeFirstCard = first;
    row.scrollTo({ left: 0 });
  }, [first]);
  const paused = covered && !portraitEditBar;
  return (
    <div data-alpha-launcher-home={launcher ? "" : undefined} inert={paused || undefined} data-screen-shown={paused && cardsInert && !adding && !held ? "" : undefined} className={cn("@container flex h-full min-h-0 flex-1 flex-col bg-background text-base text-foreground", className)}>
      <div ref={scrollRef} className={cn(dockClearance, homeSpacing, "flex min-h-0 flex-1 flex-col overflow-x-hidden overflow-y-auto overscroll-y-contain")}>
        <div className={cn("shrink-0", launcher ? "min-h-[max(calc(var(--alpha-home-spacing)*16),calc(var(--alpha-safe-top)+--spacing(3)))]" : "min-h-[calc(var(--alpha-safe-top)+var(--alpha-home-spacing)*3)]")}>
          {held ? null : <h1 className="sr-only">Home</h1>}
        </div>
        {editing || portraitEditBar ? <HomeEditBar key={portraitEditBar ? "portrait" : `${tileGestureScope}:${addVisit ?? ""}`} onShowHidden={onShowHidden} onDone={onDone} notice={notice} className={cn("pb-3", portraitEditBar && "relative z-assistant-sheet")} /> : null}
        <div className="contents" inert={portraitEditBar || undefined} data-screen-shown={portraitEditBar ? "" : undefined}>
          {planNotice ? (
            <Alert className="mx-4 mb-3 items-center">
              <span className="flex-1">{planNotice.kind === "NeedsPlan"
                ? "Cloud AI is off. Choose a plan in Account."
                : "You’re offline. Alpha is using your last verified plan."}</span>
              <Button variant="ghost" className="min-h-11" aria-label="Dismiss plan notice"
                data-story='spec/app/account/plan.md, "Story: Be told on Home when AI is off"' data-quint="dismissHomeNotice"
                onClick={planNotice.onDismiss}>Dismiss</Button>
            </Alert>
          ) : null}
          {onEnableSystemUpdates ? <Button variant="secondary" className="mx-4 mb-3 min-h-11 self-start" onClick={onEnableSystemUpdates}>Enable system updates</Button> : null}
          {cards.length > 0 ? <CardRow ref={startAtFirstCard} inert={cardsInert || undefined} data-screen-shown={cardsInert ? "" : undefined}>{cards}</CardRow> : null}
          <div aria-hidden className="h-[calc(var(--alpha-home-spacing)*6)] shrink-0" />
          {tiles ? (
            <div className="contents" onPointerDownCapture={onPressTile ? (event) => {
              const id = event.target instanceof Element ? event.target.closest<HTMLElement>("[data-home-tile]")?.dataset.homeTile : undefined;
              if (id) onPressTile(id);
            } : undefined}>
            <TileGrid
              tileGestureScope={tileGestureScope}
              tiles={tiles}
              editing={editing}
              onOpen={onOpenTile}
              onOpenDrawer={onOpenDrawer}
              drawerInert={drawerInert}
              onBeginEditing={onBeginEditing}
              hold={hold}
              onRemove={onRemoveTile}
              onMove={onMoveTile}
            />
            </div>
          ) : (
            <div role="status" aria-label="Loading apps" aria-busy className="min-h-24" />
          )}
        </div>
        {tiles?.length === 0 && onBeginEditing && !editing && !held && !covered ? (
          <EditEmptyHome start={onBeginEditing} hold={hold} scope={tileGestureScope} />
        ) : null}
        <div aria-hidden className="min-h-4 flex-1" />
      </div>
      <AddToHomeSheet open={adding} visit={addVisit} inFrame={addInFrame} apps={hidden} onAdd={onAddToHome} onClose={onCloseAdding} />
    </div>
  );
}
