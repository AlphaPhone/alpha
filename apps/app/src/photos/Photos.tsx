// spec/app/photos/index.md, "Story: Browse the library"; spec/app/photos/index.md, "Story: Select photos"; spec/app/photos/index.md, "Story: Change albums from what I am looking at"; spec/app/photos/albums.md, "Story: Keep albums"; spec/app/photos/changes.md, "Story: Change many photos at once"; spec/app/photos/index.md, "The chooser takes only a JPEG, PNG or WebP of at most 16 MB"
import { Effect } from "effect";
import { Camera, ChevronLeft, ChevronRight, Ellipsis, Folder, Heart, Image, Images, ListChecks, Pencil, Plus, Search, Share2, Sparkles, Trash2, Video, X } from "lucide-react";
import { use, useCallback, useMemo, useRef, useState, type ReactNode, type RefCallback, type RefObject } from "react";
import { Alert, AppHeader, Button, Chip, ConfirmDialog, Dialog, DialogContent, DialogTitle, EmptyState, Input, ListRow, Menu, MenuContent, MenuItem, MenuTrigger, Sheet, SheetContent, Spinner, cn, dockClearance } from "@repo/ui";
import { Machine as PhotosMachine } from "../../gen/app__photos.effect.vibe";
import { Machine as PhotoTrashMachine } from "../../gen/app__photos__trash.effect.vibe";
import { Machine as PhotoAgentMachine } from "../../gen/app__photos__agent.effect.vibe";
import { Machine as PhotoViewerMachine } from "../../gen/app__photos__viewer.effect.vibe";
import { Machine as PhotoScanMachine } from "../../gen/app__files__scan.effect.vibe";
import { useMachine as useLibrary } from "../../gen/app__photos.react.ts";
import { useMachine as useTrash } from "../../gen/app__photos__trash.react.ts";
import { useMachine as useAgent } from "../../gen/app__photos__agent.react.ts";
import { useMachine as useViewer } from "../../gen/app__photos__viewer.react.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { canChooseAlbum, canCloseAlbum, canCloseDialog, canEndSelect, canNarrow, canNewAlbum, canOpenAlbum, canRenameAlbum, canStartSelect, checkingLimitedAccess, chooseAlbum, chooserTakes, chooserTypes, closeAlbum, memoryShown, narrow, openAlbum, sameImageScanRoute, still, unlocked, type Density, type Event, type Photos as PhotosState, type Tab } from "../../gen/app__photos.ts";
import type { Shelf } from "../../gen/app__photos__albums.ts";
import type { Event as TrashEvent } from "../../gen/app__photos__trash.ts";
import { cameraBack, type Viewer as ViewerState } from "../../gen/app__photos__viewer.ts";
import type { Shell } from "../../gen/app__shell.ts";
import { shallow, useStore, type Shown, type Resident } from "../runtime/ui.tsx";
import { Time } from "../runtime/index.vibe";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, isScreenTargetProtected, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { Catalog, type CatalogView, type ListedAlbum } from "./catalog.vibe";
import { cameraBehind, closeBorrowedCameraCapture } from "./area.vibe";
import { MediaGrid, type MediaGridScreen, startOfDay } from "./Grid.tsx";
import { MediaViewer } from "./Viewer.tsx";
import type { agentPhotos } from "./agent.vibe";
import { consumeImageChoice, importImageChoice, openCameraAlbum, PhotoChooser, type library } from "./photos.vibe";
import { isIOS, native, renderBrowserPhoto, type BrowserEditFrame } from "../platform/index.vibe";
import type { trash } from "./trash.vibe";
import { OpenedPhoto, waitForGridItemDrawn, type viewer } from "./viewer.vibe";
import type { Layer } from "effect";
import { Scan } from "../files/Scan.tsx";
import { photoScanReturnLayer, type ScanPhotosReturn } from "../files/scan-dialog.ts";
import { scanSelectedImage, type imageScan } from "../files/scan.vibe";
import { useMachine as useScan } from "../../gen/app__files__scan.react.ts";
import { AppBack } from "../shell/ui.tsx";
import { launcherFirstHeader, launcherInnerHeader, launcherTop } from "../shell/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { useMachine as useMemoryGraph } from "../../gen/app__photos__memoryGraph.react.ts";
import type { memoryGraph } from "./memoryGraph.vibe";
import { PhotoGraphPanel } from "./PhotoGraphPanel.tsx";
import { From } from "../runtime/index.vibe";

type PhotosRuntime = Layer.Success<typeof agentPhotos> | Layer.Success<typeof library> | Layer.Success<typeof viewer> | Layer.Success<typeof trash> | Layer.Success<typeof imageScan> | Layer.Success<typeof memoryGraph> | Resident;
type PickedFrom = ScanPhotosReturn & { readonly before: PhotosState };
type GridOpenGuard = (live: ViewerState) => boolean;
type OpenFromGrid = (photo: number, guard?: GridOpenGuard) => Promise<number | undefined> | undefined;
type GridOrigin = { readonly grid: HTMLDivElement; readonly tab: Tab; readonly album: number; readonly privateDetails: boolean };

interface Tool {
  readonly icon: ReactNode;
  readonly label: string;
  readonly run: () => void;
  readonly disabled?: boolean;
  readonly ariaLabel?: string;
}

/** Selection bar: a line on top, each action an icon over its name, 24px above the Ask Alpha dock clearance. */
function ToolBar({ tools, albumChoice }: { tools: readonly Tool[]; albumChoice?: RefCallback<HTMLButtonElement> }) {
  return (
    <div role="toolbar" aria-label="Selection actions" className={cn("mb-6 flex shrink-0 flex-wrap items-start justify-around gap-x-1 gap-y-2 border-t border-border bg-background px-2 pt-2.5", dockClearance)}>
      {tools.map(({ icon, label, run, disabled }) => {
        const opensAlbum = albumChoice !== undefined && label === "Add to album";
        return <button key={label} type="button" disabled={disabled} ref={opensAlbum ? albumChoice : undefined}
          data-alpha-suite-control={opensAlbum ? "photos-add-to-album" : undefined}
          className="flex min-h-12 min-w-0 flex-1 basis-16 flex-col items-center gap-0.75 text-center text-xs leading-tight text-foreground focus-visible:outline-focus focus-visible:outline-offset-focus disabled:opacity-35 [&_svg]:size-5.5" onClick={run}>{icon}{label}</button>;
      })}
    </div>
  );
}

type PhotosProps = Shown<PhotosRuntime>;

const noPhotos: readonly number[] = [];

/** What the library reads of the viewer over it, so a playing video, a pinch or a pan in the viewer leaves the library still. */
function viewerOver(view: ViewerState | undefined) {
  return view === undefined ? undefined : {
    open: view.open, status: view.read.status, ticket: view.read.ticket, gone: view.gone, editing: view.editing, revision: view.revision, cameraBack: cameraBack(view),
    borrowed: view.origin === "BorrowedCameraCapture",
  };
}

function cameraBehindPhotos(shell: Shell | undefined): boolean {
  return shell !== undefined && cameraBehind(shell);
}

const imageTypes = chooserTypes.join(",");
const clearFilter = { type: "narrow", narrowing: "Everything", query: "" } satisfies Event;

const dialogChange = { NoDialog: "Remove", NewAlbum: "Create", RenameAlbum: "Rename", DeleteAlbum: "Delete", ChooseAlbum: "Add" } as const;

/** What the owner is told of the last album change: a refusal beside the dialog it left open, or an outcome not known once its dialog closed. */
function albumOutcomeOf(shelf: Shelf): string | undefined {
  if (shelf.write.outcome === "Refused" && shelf.change === dialogChange[shelf.dialog]) return "Couldn’t change the album. Nothing was changed.";
  return shelf.write.outcome === "Unknown" && shelf.dialog === "NoDialog" ? "Couldn’t confirm the album change." : undefined;
}

type ImagePreview = { readonly source: File; readonly frame: BrowserEditFrame; readonly reading: AbortSignal };

interface ImageChoiceProps {
  readonly runtime: PhotosProps["runtime"];
  readonly choice: number;
  readonly canScan: boolean;
  readonly close: () => void;
  readonly focusTools: () => void;
}

/** Choose one source, then use either its prepared copy or the original in scan review. */
function ImageChoice({ runtime, choice, canScan, close, focusTools }: ImageChoiceProps) {
  const readingRef = useRef<AbortController | undefined>(undefined);
  const ownsPickerRef = useRef(false);
  const scanningRef = useRef(false);
  const [picture, setPicture] = useState<ImagePreview>();
  const [checking, setChecking] = useState(false);
  const [status, setStatus] = useState("");
  const finishPick = useCallback(() => {
    if (!ownsPickerRef.current) return false;
    ownsPickerRef.current = false;
    return runtime.runSync(Effect.flatMap(PhotoChooser, (picker) => picker.finish()));
  }, [runtime]);
  const connect = useCallback((node: HTMLDivElement | null) => {
    if (!node) return;
    return () => { readingRef.current?.abort(); finishPick(); };
  }, [finishPick]);
  const pickerInput = useCallback((node: HTMLInputElement | null) => {
    if (!node) return;
    const cancel = () => { finishPick(); };
    node.addEventListener("cancel", cancel);
    return () => node.removeEventListener("cancel", cancel);
  }, [finishPick]);
  function beginPick(event: React.MouseEvent<HTMLInputElement>) {
    if (ownsPickerRef.current) return;
    if (runtime.runSync(Effect.flatMap(PhotoChooser, (picker) => picker.begin()))) ownsPickerRef.current = true;
    else event.preventDefault();
  }
  async function prepare(source: File | undefined) {
    finishPick();
    if (source === undefined) return;
    readingRef.current?.abort();
    const reading = new AbortController();
    readingRef.current = reading;
    setPicture(undefined);
    if (!chooserTakes(source.type, source.size)) {
      setChecking(false);
      setStatus("JPEG, PNG, or WebP · 16 MB max");
      return;
    }
    setChecking(true);
    setStatus("");
    const prepared = await runtime.runPromiseExit(Effect.tryPromise(() => renderBrowserPhoto(source, { turns: 0, look: "none", whiteBackground: true })), { signal: reading.signal });
    if (reading.signal.aborted) return;
    setChecking(false);
    if (prepared._tag !== "Success") { setStatus("Unsupported image"); return; }
    setPicture({ source, frame: prepared.value, reading: reading.signal });
    setStatus(`${source.name} · ${prepared.value.width} × ${prepared.value.height}`);
  }
  async function scan() {
    if (!picture || picture.reading.aborted) return;
    finishPick();
    scanningRef.current = true;
    const chosen = await runtime.runPromiseExit(consumeImageChoice(choice));
    if (chosen._tag !== "Success" || !chosen.value) { scanningRef.current = false; return; }
    await runtime.runPromiseExit(Effect.flatMap(PhotoChooser, (picker) => picker.begin()).pipe(Effect.flatMap((began) =>
      began ? scanSelectedImage(picture.source) : Effect.void)));
  }
  function save() {
    if (!picture || picture.reading.aborted) return;
    finishPick();
    void runtime.runPromiseExit(importImageChoice(choice, picture.frame, `${picture.source.name.replace(/\.[^.]+$/, "") || "Photo"}.jpg`));
  }
  return <Dialog open onOpenChange={(open) => { if (!open) close(); }}>
    <DialogContent ref={connect} aria-describedby={undefined} onCloseAutoFocus={(event) => {
      event.preventDefault();
      if (!scanningRef.current) focusTools();
    }}>
      <DialogTitle>Choose image</DialogTitle>
      <Input ref={pickerInput} type="file" aria-label="Image file" accept={imageTypes} onClick={beginPick} onChange={(event) => {
        const selected = event.currentTarget.files?.[0];
        event.currentTarget.value = "";
        void prepare(selected);
      }} />
      {picture && <img src={picture.frame.thumbnail} alt="Selected image preview" className="max-h-56 w-full object-contain" />}
      {checking && <Spinner size="sm" label="Checking image" className="self-center" />}
      {status && <p role="status" aria-label="Image import status" className="text-sm text-muted-foreground tabular-nums">{status}</p>}
      <div className="flex flex-wrap justify-end gap-2">
        <Button disabled={!picture} onClick={save}>Save to Photos</Button>
        <Button variant="secondary" disabled={!picture || !canScan} onClick={() => { void scan(); }}>Scan text</Button>
        <Button variant="ghost" onClick={close}>Cancel</Button>
      </div>
    </DialogContent>
  </Dialog>;
}

function PhotosAccessButton({ label, talk, ...link }: {
  readonly label: string;
  readonly talk: (event: Event) => void;
  readonly "data-story": string;
  readonly "data-quint": "askAccess" | "pickItems" | "openSettings";
}) {
  return <Button variant="secondary" aria-label={label} className="mx-4 mb-2 justify-start rounded-xl px-4"
    {...link} onClick={() => talk({ type: link["data-quint"] })}>
    <Image className="shrink-0 text-alpha" />{label}<ChevronRight className="ms-auto size-4.5 shrink-0 text-muted-foreground" />
  </Button>;
}

function PhotosMediaFilter({ filter, owner, talk }: {
  readonly filter: PhotosState["filter"];
  readonly owner: (event: Event) => boolean;
  readonly talk: (event: Event) => void;
}) {
  return (
    <div role="group" aria-label="Media filter" data-alpha-photos-media-filter="" className="mx-4 mb-2 flex shrink-0 items-center gap-1.5">
      {([{ id: "Everything", label: "All" }, { id: "Videos", label: "Videos" }] as const).map(({ id, label }) => {
        const active = filter === id;
        const event = { type: "narrow", narrowing: id, query: "" } satisfies Event;
        return (
          <button
            key={id}
            type="button"
            aria-pressed={active}
            disabled={!active && !owner(event)}
            onClick={() => { if (!active) talk(event); }}
            className={cn(
              "inline-flex min-h-8 items-center gap-1.5 rounded-full px-3 text-xs font-semibold transition-colors duration-base disabled:opacity-50",
              active ? "bg-foreground text-background" : "bg-secondary text-foreground hover:bg-secondary/80",
            )}
          >
            {id === "Videos" && <Video className="size-3.5" aria-hidden />}
            <span>{label}</span>
          </button>
        );
      })}
    </div>
  );
}

function PhotosSectionTabs({
  activeTab,
  memoryOpen,
  memoryAvailable,
  hasPrompts,
  onSelectTab,
  onOpenMemory,
}: {
  readonly activeTab: Tab;
  readonly memoryOpen: boolean;
  readonly memoryAvailable: boolean;
  readonly hasPrompts: boolean;
  readonly onSelectTab: (tab: Tab) => void;
  readonly onOpenMemory: () => void;
}) {
  return (
    <div role="tablist" aria-label="Photos sections" className={cn("mx-4 flex shrink-0 gap-0.75 rounded-segment bg-secondary p-1", activeTab === "Library" && !memoryOpen && !hasPrompts ? "mb-6" : "mb-3")}>
      {([{ tab: "Library", icon: <Images /> }, { tab: "Albums", icon: <Folder /> }] as const).map(({ tab, icon }) => (
        <button
          key={tab}
          type="button"
          className={cn("flex min-h-11 min-w-0 flex-1 items-center justify-center gap-2 rounded-segment-option px-3 py-2 text-sm leading-tight font-semibold transition-colors duration-base focus-visible:outline-focus focus-visible:outline-offset-focus [&_svg]:size-4.5",
            !memoryOpen && activeTab === tab ? "bg-foreground text-background" : "text-foreground")}
          role="tab"
          aria-selected={!memoryOpen && activeTab === tab}
          data-alpha-suite-control=""
          onClick={() => onSelectTab(tab)}
        >
          {icon}<span>{tab}</span>
        </button>
      ))}
      {memoryAvailable && (
        <button
          key="Memory"
          type="button"
          className={cn("flex min-h-11 min-w-0 flex-1 items-center justify-center gap-2 rounded-segment-option px-3 py-2 text-sm leading-tight font-semibold transition-colors duration-base focus-visible:outline-focus focus-visible:outline-offset-focus [&_svg]:size-4.5",
            memoryOpen ? "bg-foreground text-background" : "text-foreground")}
          role="tab"
          aria-selected={memoryOpen}
          onClick={onOpenMemory}
        >
          <Sparkles /><span>Memory</span>
        </button>
      )}
    </div>
  );
}

type Library = ReturnType<typeof useLibrary>;
type Bin = ReturnType<typeof useTrash>;
type Opener = Pick<ReturnType<typeof useViewer>, "can" | "send">;

/** The sheet that names a new album or renames one: typing re-renders only this sheet, never Photos under it. */
function AlbumNameSheet({ title, start, outcome, can, save, cancel, thin: proposedThin }: {
  readonly title: string;
  readonly start: string;
  readonly outcome: string | undefined;
  readonly can: (event: Event) => boolean;
  readonly save: (event: Event) => void;
  readonly cancel: () => void;
  readonly thin?: ThinAlbumName;
}) {
  const [draft, setDraft] = useState({ name: start, revision: 0, visit: proposedThin?.visit });
  const thin = draft.visit === proposedThin?.visit ? proposedThin : undefined;
  const { name, revision } = draft;
  const changeName = useCallback((next: string) => setDraft((prior) => prior.name === next ? prior : { ...prior, name: next, revision: prior.revision + 1 }), []);
  const bindName = (input: HTMLInputElement | null) => input && thin ? bindScreenFill(input, (next) => {
    if (!thin.current() || input.value !== name || next.length > input.maxLength) return undefined;
    return { apply: () => changeName(next), confirmed: () => thin.current() && input.value === next };
  }) : undefined;
  const albumName = { type: "saveAlbum", name: name.trim(), letters: Array.from(name.trim()).length } satisfies Event;
  return (
    <SheetContent withAskAlpha title={title} ref={thin?.sheet} data-alpha-suite-layer={thin?.layers.draft}
      actions={<><Button variant="secondary" ref={thin?.cancel} data-alpha-suite-control={thin?.layers.grid} onClick={cancel}>Cancel</Button>
        <Button data-consequence="outward" disabled={!can(albumName)} onClick={() => save(albumName)}>Save</Button></>}>
      {outcome && <Alert className="mb-3">{outcome}</Alert>}
      <form noValidate onSubmit={(event) => { event.preventDefault(); if (can(albumName)) save(albumName); }}>
        <Input aria-label="Album name" maxLength={80} ref={thin ? bindName : undefined} data-alpha-suite-control={thin ? "" : undefined}
          data-screen-value-withheld={thin ? "" : undefined} data-alpha-draft-revision={thin ? revision : undefined}
          value={name} onChange={(event) => changeName(event.currentTarget.value)} />
      </form>
    </SheetContent>
  );
}

const newAlbumEvent = { type: "newAlbum" } as const;
const renameAlbumEvent = { type: "renameAlbum" } as const;
const albumNameRoutes = {
  new: { grid: "photos-sections", tools: "photos-albums-tools", draft: "photos-new-album", dialog: "NewAlbum", event: newAlbumEvent, label: "New album" },
  rename: { grid: "photos-album-grid", tools: "photos-album-tools", draft: "photos-rename-album", dialog: "RenameAlbum", event: renameAlbumEvent, label: "Rename album" },
} as const;
const albumGridLayer = albumNameRoutes.rename.grid;
const builtInAlbumCards = new Map<ListedAlbum["target"], { readonly icon: typeof Folder; readonly label: string }>([
  ["favorites", { icon: Heart, label: "Open Favorites album" }],
  ["videos", { icon: Video, label: "Open Videos album" }],
  ["camera", { icon: Camera, label: "Open Camera album" }],
  ["screenshots", { icon: Images, label: "Open Screenshots album" }],
]);
type OpenListedAlbum = Extract<Event, { readonly type: "openAlbum" }>;
type AlbumDraftOrigin = { readonly kind: "new"; readonly number: 0 }
  | { readonly kind: "rename"; readonly number: number; readonly owned: NonNullable<ListedAlbum["owned"]> };
type AlbumStage = "grid" | "tools" | "draft";
const selectionLayers = { tools: "photos-selection-tools", selection: "photos-selection", selected: "photos-selected-items" } as const;
type SelectionStage = "grid" | keyof typeof selectionLayers;
type ThinAlbumName = {
  readonly visit: string;
  readonly layers: Pick<(typeof albumNameRoutes)[AlbumDraftOrigin["kind"]], "grid" | "draft">;
  readonly current: () => boolean;
  readonly sheet: RefCallback<HTMLDivElement>;
  readonly cancel: RefCallback<HTMLButtonElement>;
};
const albumDraftOrigins = new WeakMap<HTMLDivElement, {
  readonly visit: string;
  readonly grid: HTMLDivElement;
  readonly sameRows: (() => boolean) | undefined;
}>();

function sameAlbumNameVisit(prior: PhotosState, current: PhotosState, origin: AlbumDraftOrigin, stage: AlbumStage): boolean {
  if (!unlocked(current) || current.locked || current.tab !== "Albums" || current.album !== origin.number
    || current.selecting || current.choosingImage || current.memory || current.cameraAlbum !== 0
    || current.library.status !== "Loaded" || current.library.ticket !== prior.library.ticket || current.shelf.write !== prior.shelf.write) return false;
  if (origin.kind === "new" ? current.albums !== prior.albums
    : current.rows !== prior.rows || current.revision !== prior.revision || current.density !== prior.density || current.job !== prior.job) return false;
  if (stage === "draft") return current.shelf.dialog === albumNameRoutes[origin.kind].dialog
    && current.shelf.target === origin.number && canCloseDialog(current, "Owner");
  return current.shelf.dialog === "NoDialog" && (stage === "grid"
    || (origin.kind === "new" ? canNewAlbum(current, "Owner") : canRenameAlbum(current, "Owner")));
}

function captureGridRows(grid: HTMLElement) {
  const lines = Array.from(grid.querySelectorAll("[data-alpha-grid-line]"), (line) => ({ line, keys: line.getAttribute("data-alpha-grid-line") }));
  return {
    hasRows: lines.length > 0,
    unchanged: () => {
      const mounted = grid.querySelectorAll("[data-alpha-grid-line]");
      return mounted.length === lines.length
        && lines.every(({ line, keys }, index) => mounted[index] === line && line.getAttribute("data-alpha-grid-line") === keys);
    },
  };
}

function sameSelectionGrid(prior: PhotosState, current: PhotosState): boolean {
  return unlocked(current) && !current.locked && current.library.status === "Loaded"
    && current.library.ticket === prior.library.ticket && current.revision === prior.revision
    && current.tab === prior.tab && current.album === prior.album && current.filter === prior.filter && current.query === prior.query
    && current.rows === prior.rows && current.density === prior.density && current.memory === prior.memory
    && !current.choosingImage && current.cameraAlbum === 0 && current.job === prior.job
    && current.shelf.write === prior.shelf.write && current.shelf.write.outcome !== "Sent";
}

function sameSelectionStage(prior: PhotosState, current: PhotosState, stage: SelectionStage): boolean {
  if (!sameSelectionGrid(prior, current) || !still(current)) return false;
  if (stage === "selected") {
    return current.selected.length > 0 && current.selected === prior.selected && current.cameraAlbumTicket === prior.cameraAlbumTicket
      && canEndSelect(current, "Owner");
  }
  return current.selected.length === 0 && (stage === "selection" ? canEndSelect(current, "Owner") : canStartSelect(current, "Owner"));
}

/** What the grid asks of the library, kept the same between renders so the grid redraws only when what it shows changes. */
function useGridActions({ runtime, library, trash, viewer, inTrash, selection, ids, secure, secureItems }: {
  readonly runtime: PhotosProps["runtime"];
  readonly library: Library;
  readonly trash: Bin;
  readonly viewer: Opener;
  readonly inTrash: boolean;
  readonly selection: boolean;
  readonly ids: readonly number[];
  readonly secure: boolean;
  readonly secureItems: readonly number[];
}) {
  const { can: libraryCan, send: librarySend } = library;
  const { can: trashCan, send: trashSend } = trash;
  const { can: viewerCan, send: viewerSend } = viewer;
  const talk = useCallback((event: Event) => { if (libraryCan(event, "Owner")) void librarySend(event, From.owner); }, [libraryCan, librarySend]);
  const binTalk = useCallback((event: TrashEvent) => { if (trashCan(event, "Owner")) void trashSend(event, From.owner); }, [trashCan, trashSend]);
  const open = useCallback<OpenFromGrid>((number, guard) => {
    if (selection) {
      if (inTrash) binTalk({ type: "toggle", photo: number }); else talk({ type: "toggle", photo: number });
      return;
    }
    const event = { type: "openItem" as const, photo: number, listed: ids.includes(number), secure, only: [...secureItems], reviewing: false, origin: "LibraryItem" as const };
    if (!viewerCan(event, "Owner")) return undefined;
    if (guard === undefined) { void viewerSend(event, From.owner); return undefined; }
    return runtime.runPromiseExit(Effect.flatMap(PhotoViewerMachine, (machine) => machine.send(event, From.owner, guard)))
      .then((accepted) => accepted._tag === "Success" ? accepted.value.state.read.ticket : undefined);
  }, [runtime, selection, inTrash, ids, secure, secureItems, talk, binTalk, viewerCan, viewerSend]);
  const startSelect = useCallback(async (photo: number): Promise<boolean> => {
    if (inTrash) {
      const sent = await trashSend({ type: "startSelect" }, From.owner);
      return sent._tag === "Success" && (await trashSend({ type: "toggle", photo }, From.owner))._tag === "Success";
    }
    const sent = await librarySend({ type: "startSelect" }, From.owner);
    return sent._tag === "Success" && (await librarySend({ type: "toggle", photo }, From.owner))._tag === "Success";
  }, [inTrash, trashSend, librarySend]);
  const startWith = useCallback((photo: number) => { void startSelect(photo); }, [startSelect]);
  const more = useCallback(() => inTrash ? binTalk({ type: "loadMore" }) : talk({ type: "loadMore" }), [inTrash, talk, binTalk]);
  const resize = useCallback((density: Density) => talk({ type: "setDensity", density }), [talk]);
  return { talk, binTalk, open, startSelect, startWith, more, resize };
}

function PhotosAlbumsList({ state, content, owner, binOwner, openBin, talk, binTalk, albumOpen }: {
  readonly state: NonNullable<ReturnType<typeof useLibrary>["state"]>;
  readonly content: CatalogView;
  readonly owner: (event: Event) => boolean;
  readonly binOwner: (event: TrashEvent) => boolean;
  readonly openBin: TrashEvent;
  readonly talk: (event: Event) => void;
  readonly binTalk: (event: TrashEvent) => void;
  readonly albumOpen: ReturnType<typeof useBuiltInAlbumOpen> | undefined;
}) {
  return (
    <div className={cn("min-h-0 flex-1 touch-pan-y overflow-y-auto px-4", dockClearance)} data-alpha-app-scroll="photos"
      data-alpha-photos-albums-list={state.library.status === "Loaded" ? state.library.ticket : undefined}
      data-screen-scrollport={albumOpen === undefined ? undefined : ""}>
      <div className="grid grid-cols-2 gap-x-3 gap-y-4 pt-2">
        {state.albums.map((number) => {
          const card = content.albums.get(number);
          const event = { type: "openAlbum", album: number } satisfies OpenListedAlbum;
          if (!card || !owner(event)) return null;
          const builtIn = builtInAlbumCards.get(card.target);
          const label = card.owned === undefined ? builtIn?.label : undefined;
          const offered = albumOpen !== undefined && label !== undefined;
          const Symbol = builtIn?.icon ?? Folder;
          return <button key={number} type="button" aria-label={card.title}
            ref={offered ? (button) => albumOpen.bind(button, event, card) : undefined}
            data-screen-label={offered ? label : undefined} data-alpha-suite-control={offered ? albumGridLayer : undefined}
            data-alpha-suite-row={offered ? "" : undefined}
            className="flex min-w-0 flex-col gap-0.75 text-left focus-visible:outline-focus focus-visible:outline-offset-focus"
            onClick={(click) => { if (!albumOpen?.press(click.currentTarget, click.isTrusted)) talk(event); }}>
            <span className="relative mb-1.75 block aspect-square w-full overflow-hidden rounded-md bg-secondary">
              {card.cover && <img src={card.cover} alt="" loading="lazy" decoding="async" className="absolute inset-0 size-full object-cover" />}
            </span>
            <span className="flex max-w-full min-w-0 items-center gap-1.75 text-tile-name font-semibold"><Symbol aria-hidden className="size-4 shrink-0" /><span className="truncate">{card.title}</span></span>
            <span className="text-meta text-muted-foreground tabular-nums">{card.count}</span>
          </button>;
        })}
      </div>
      {binOwner(openBin) && <button type="button" aria-label="Recently deleted" className="mt-6 flex h-14 w-full items-center gap-3.5 rounded-drawer-icon px-3 text-left active:bg-accent focus-visible:outline-focus focus-visible:outline-offset-focus" onClick={() => binTalk(openBin)}>
        <Trash2 aria-hidden className="size-5.5 text-muted-foreground" />
        <span className="flex-1 text-base">Recently deleted</span>
        <span className="text-meta text-muted-foreground tabular-nums">{content.trashCount}</span>
        <ChevronRight aria-hidden className="size-4.5 text-muted-foreground" />
      </button>}
    </div>
  );
}

function albumResultDrawn(grid: Element, hasRows: boolean): boolean {
  if (!hasRows) {
    const empty = grid.querySelector("[data-alpha-photos-empty] > p");
    return empty !== null && screenFullyVisible(empty);
  }
  return Array.from(grid.querySelectorAll("[data-alpha-grid-line]")).some((row) => {
    const scrollport = row.closest('[data-alpha-app-scroll="photos"]');
    if (scrollport === null || !screenFullyVisible(row)) return false;
    const visible = scrollport.getBoundingClientRect();
    const bounds = row.getBoundingClientRect();
    return bounds.top >= visible.top && bounds.bottom <= visible.bottom;
  });
}

function photoGridUnobstructed(runtime: PhotosProps["runtime"]): boolean {
  return runtime.runSync(Effect.gen(function* () {
    const trash = yield* Effect.flatMap(PhotoTrashMachine, (machine) => machine.get());
    const scan = yield* Effect.flatMap(PhotoScanMachine, (machine) => machine.get());
    const agent = yield* Effect.flatMap(PhotoAgentMachine, (machine) => machine.get());
    return !trash.open && !scan.open && agent.stage !== "Shown";
  }));
}

function captureAlbumGridHost(button: HTMLButtonElement, gridRef: RefObject<HTMLDivElement | null>, runtime: PhotosProps["runtime"], requiredLayer?: string) {
  const source = gridRef.current;
  const parent = source?.parentElement;
  const doc = button.ownerDocument;
  const root = seeScreen(doc)?.root;
  if (!source || !parent || !root?.contains(source)) return undefined;
  if (requiredLayer !== undefined && source.dataset.alphaSuiteLayer !== requiredLayer) return undefined;
  const front = () => doc.visibilityState === "visible" && seeScreen(doc)?.root === root && photoGridUnobstructed(runtime)
    && runtime.runSync(Effect.flatMap(PhotoViewerMachine, (machine) => machine.get())).open === 0;
  return { source, parent, root, front };
}

function useBuiltInAlbumOpen({ runtime, state, gridRef, catalogShelf }: {
  readonly runtime: PhotosProps["runtime"];
  readonly state: PhotosState;
  readonly gridRef: RefObject<HTMLDivElement | null>;
  readonly catalogShelf: { snapshot(): CatalogView };
}) {
  const preparedRef = useRef(new WeakMap<HTMLButtonElement, () => void>());
  const read = () => runtime.runSync(Effect.flatMap(PhotosMachine, (machine) => machine.get()));
  const bind = (button: HTMLButtonElement | null, event: OpenListedAlbum, card: ListedAlbum) => {
    if (!button) return undefined;
    return suiteScreenDestination(button, () => {
      const host = captureAlbumGridHost(button, gridRef, runtime, albumNameRoutes.new.grid);
      if (host === undefined) return undefined;
      const { source, parent, root, front } = host;
      const sameAlbum = () => {
        const current = catalogShelf.snapshot().albums.get(event.album);
        return current?.target === card.target && current.owned === undefined;
      };
      const sameLibrary = (live: PhotosState) => unlocked(live) && !live.locked && live.tab === "Albums" && !live.memory
        && !live.selecting && !live.choosingImage && live.cameraAlbum === 0 && still(live)
        && live.access.grant === state.access.grant && live.access.asked === state.access.asked && live.videos === state.videos
        && live.shelf.write === state.shelf.write && live.shelf.write.outcome !== "Sent"
        && sameAlbum();
      const current = (live: PhotosState) => gridRef.current === source && source.parentElement === parent && source.contains(button)
        && !button.disabled && screenFullyVisible(button) && front() && sameLibrary(live)
        && live.library.status === "Loaded" && live.library.ticket === state.library.ticket && live.revision === state.revision
        && live.albums === state.albums && canOpenAlbum(live, event.album, "Owner");
      const before = read();
      if (!current(before)) return undefined;
      const ticket = openAlbum(before, event.album, "Owner").state.library.ticket;
      let accepted = false;
      preparedRef.current.set(button, () => {
        void runtime.runPromiseExit(Effect.flatMap(PhotosMachine, (machine) => machine.send(event, From.owner, current)))
          .then((result) => { accepted = result._tag === "Success"; });
      });
      return (shown) => {
        if (!accepted || shown !== gridRef.current || source.isConnected || shown.parentElement !== parent
          || !root.contains(shown) || shown.getAttribute("data-alpha-photo-album") !== `${event.album}/${ticket}` || !front()) return false;
        const after = read();
        return sameLibrary(after) && after.album === event.album && after.library.ticket === ticket
          && after.library.status === "Loaded" && albumResultDrawn(shown, after.rows.length > 0);
      };
    }, JSON.stringify([state.library.ticket, state.revision, event.album, card.target]), "read");
  };
  const press = (button: HTMLButtonElement, trusted: boolean) => {
    const open = preparedRef.current.get(button);
    preparedRef.current.delete(button);
    if (trusted || !open) return false;
    open();
    return true;
  };
  return { bind, press };
}

// spec/app/photos/viewer.md, "Story: Look at a photo or video"
function usePhotoGridOpen({ runtime, state, gridRef, gridLayer, catalogShelf, openFromGrid }: {
  readonly gridLayer: string;
  readonly runtime: PhotosProps["runtime"];
  readonly state: PhotosState;
  readonly gridRef: RefObject<HTMLDivElement | null>;
  readonly catalogShelf: { snapshot(): CatalogView };
  readonly openFromGrid: OpenFromGrid;
}) {
  const preparedRef = useRef(new WeakMap<HTMLButtonElement, () => void>());
  const launcherRef = useRef(new WeakMap<HTMLButtonElement, () => Promise<false | (() => boolean)>>());
  const visitsRef = useRef(new WeakMap<object, { readonly state: PhotosState; readonly index: number }>());
  const read = () => runtime.runSync(Effect.flatMap(PhotosMachine, (machine) => machine.get()));
  const readViewer = () => runtime.runSync(Effect.flatMap(PhotoViewerMachine, (machine) => machine.get()));
  const capture = (button: HTMLButtonElement, tile: Parameters<MediaGridScreen>[0], index: number, destination: string) => {
    const { number, row } = tile;
    const grid = gridRef.current;
    const parent = grid?.parentElement;
    const line = button.parentElement;
    const start = Number(line?.dataset.alphaGridStart);
    const doc = button.ownerDocument;
    const root = seeScreen(doc)?.root;
    if (row.kind !== "phone" || !grid || !parent || !line || !root?.contains(grid) || !Number.isSafeInteger(start)) return undefined;
    const before = readViewer();
    const sameGrid = () => {
      const live = read();
      return gridRef.current === grid && grid.parentElement === parent && doc.visibilityState === "visible"
        && seeScreen(doc)?.root === root && photoGridUnobstructed(runtime) && sameSelectionGrid(state, live)
        && live.visible && still(live) && !live.selecting && live.selected.length === 0 && live.shelf.dialog === "NoDialog"
        && live.access === state.access && live.videos === state.videos && catalogShelf.snapshot().rows.get(number) === row;
    };
    const guard = (live: ViewerState) => live.visible && live.open === 0 && live.read.ticket === before.read.ticket && sameGrid()
      && grid.dataset.alphaSuiteLayer === gridLayer && grid.contains(line) && line.children.item(index - start) === button
      && button.dataset.alphaMediaKey === String(number) && button.dataset.alphaMediaPosition === String(index + 1)
      && !button.disabled && !isScreenTargetProtected(button) && screenFullyVisible(button);
    if (!guard(before)) return undefined;
    let ticket: number | undefined;
    const open = async () => {
      ticket = await openFromGrid(number, guard);
      return ticket !== undefined;
    };
    const current = (live: ViewerState) => live.visible && live.open === number && ticket !== undefined && live.read.ticket === ticket
      && live.openedBy === "Owner" && live.origin === "LibraryItem" && !live.secure && !live.gone && !live.editing && !live.info && !live.cropping && sameGrid();
    const drawn = (anchor: Element) => {
      const live = readViewer();
      if (!current(live) || live.read.status !== "Loaded" || !grid.inert || !parent.contains(anchor)
        || anchor.getAttribute("data-alpha-suite-layer") !== destination
        || anchor.getAttribute("data-alpha-photo-grid-decoded") !== `${number}:${ticket}:${live.revision}`) return false;
      const media = runtime.runSync(Effect.flatMap(OpenedPhoto, (shelf) => shelf.current()));
      if (media.photo !== number || media.item?.id !== row.item.id || media.item.kind !== row.item.kind
        || media.item.revision !== row.item.revision || media.item.mutationRevision !== row.item.mutationRevision) return false;
      const node = anchor.querySelector(live.kind === "Clip" ? "video" : "[data-alpha-photo-frame] img");
      if (!(node instanceof HTMLVideoElement || node instanceof HTMLImageElement) || node.getAttribute("src") !== media.uri
        || node.currentSrc !== node.src || !screenFullyVisible(node)) return false;
      return node instanceof HTMLVideoElement ? node.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA
        && node.videoWidth > 0 && node.videoHeight > 0 && node.paused && !node.seeking : node.complete && node.naturalWidth > 0;
    };
    const visible = () => {
      const viewer = parent.querySelector('[data-alpha-subview="photos-viewer"]');
      return viewer !== null && drawn(viewer);
    };
    return { current, drawn, open, visible };
  };
  const screen: MediaGridScreen = (tile, index) => {
    if (tile.row.kind !== "phone" || index >= 999_999_999) return undefined;
    const destination = tile.row.item.kind === "video" ? "photos-clip-viewer" : "photos-still-viewer";
    return { label: `Open media in position ${index + 1}`, destination, bind: (button) => {
      if (!button) return undefined;
      const previous = visitsRef.current.get(tile.row);
      const source = previous?.state === state && previous.index === index ? previous : { state, index };
      visitsRef.current.set(tile.row, source);
      const visit = bindScreenControlVisit(button, source);
      const unbind = suiteScreenDestination(button, () => {
        const action = capture(button, tile, index, destination);
        if (action === undefined) return undefined;
        preparedRef.current.set(button, () => { void action.open(); });
        return action.drawn;
      }, source, "read");
      launcherRef.current.set(button, async () => {
        const action = capture(button, tile, index, destination);
        return action !== undefined && await action.open() && await runtime.runPromise(waitForGridItemDrawn(action.current, action.visible))
          ? action.visible : false;
      });
      return () => { visit(); unbind(); preparedRef.current.delete(button); launcherRef.current.delete(button); };
    } };
  };
  const press: NonNullable<Parameters<typeof MediaGrid>[0]["open"]> = (number, button, trusted) => {
    const open = button === undefined ? undefined : preparedRef.current.get(button);
    if (button !== undefined) preparedRef.current.delete(button);
    if (!trusted && open !== undefined) open();
    else if (!button || !claimScreenPress(button, launcherRef.current.get(button) ?? (() => Promise.resolve(false)))) void openFromGrid(number);
  };
  return { screen, press };
}

function PhotosDialogs({ state, bin, agent, content, album, dialog, albumOutcome, customAlbumRows, thinAlbumName, standalone, offersChooserCancel, albumChooserRef, bindAlbumChooser, owner, talk, binTalk, canConfirmForever }: {
  readonly state: NonNullable<ReturnType<typeof useLibrary>["state"]>;
  readonly bin: NonNullable<ReturnType<typeof useTrash>["state"]>;
  readonly agent: ReturnType<typeof useAgent>;
  readonly content: CatalogView;
  readonly album: ListedAlbum | undefined;
  readonly dialog: NonNullable<ReturnType<typeof useLibrary>["state"]>["shelf"]["dialog"];
  readonly albumOutcome: string | undefined;
  readonly customAlbumRows: readonly ReactNode[];
  readonly thinAlbumName: ThinAlbumName | undefined;
  readonly standalone: boolean;
  readonly offersChooserCancel: boolean;
  readonly albumChooserRef: RefObject<HTMLDivElement | null>;
  readonly bindAlbumChooser: (button: HTMLButtonElement | null, cancel: boolean) => (() => void) | undefined;
  readonly owner: (event: Event) => boolean;
  readonly talk: (event: Event) => void;
  readonly binTalk: (event: TrashEvent) => void;
  readonly canConfirmForever: boolean;
}) {
  const request = agent.state?.stage === "Shown" && !checkingLimitedAccess(state) ? agent.state.request : undefined;
  const reviewTitle = request?.ask === "Collect" ? `Create album ${request.name}?`
    : request?.change === "Trash" ? "Move photos to Recently deleted?"
    : request?.change === "Share" ? "Share photos?"
    : request?.change === "Unfavorite" ? "Remove from Favorites?" : "Favorite photos?";
  return (
    <>
      <ConfirmDialog open={request !== undefined} title={reviewTitle} screen="withheld"
        confirmLabel={request?.change === "Share" ? "Share" : "Confirm"} destructive={request?.change === "Trash"}
        onConfirm={() => { const event = { type: "confirm", revision: state.revision } as const; if (agent.can(event, "Owner")) void agent.send(event, From.owner); }}
        onCancel={() => { if (agent.can({ type: "decline" }, "Owner")) void agent.send({ type: "decline" }, From.owner); }}>
        {request !== undefined && <span className="flex flex-col gap-1">
          <span>{request.items.length} {request.items.length === 1 ? "item" : "items"}</span>
          <span className="max-h-28 overflow-y-auto">{request.items.map((number) => (state.access.grant !== "Limited" || state.rows.includes(number)) ? content.rows.get(number)?.item.name ?? "Photo" : "Photo").join(" · ")}</span>
        </span>}
      </ConfirmDialog>
      <Sheet open={dialog === "NewAlbum" || dialog === "RenameAlbum" || dialog === "ChooseAlbum"} onOpenChange={(open) => { if (!open) talk({ type: "closeDialog" }); }}>
        {dialog === "NewAlbum" || dialog === "RenameAlbum"
          ? <AlbumNameSheet key={dialog === "RenameAlbum" ? `rename-${state.album}` : "new"} title={dialog === "NewAlbum" ? "New album" : "Rename album"}
              start={dialog === "RenameAlbum" ? album?.title ?? "" : ""} outcome={albumOutcome} can={owner} save={talk}
              cancel={() => talk({ type: "closeDialog" })} thin={thinAlbumName} />
          : <SheetContent withAskAlpha title="Add to album" ref={offersChooserCancel ? albumChooserRef : undefined}
              data-alpha-suite-layer={offersChooserCancel ? "photos-add-to-album" : undefined}
              actions={<><Button variant="secondary" ref={offersChooserCancel ? (button) => bindAlbumChooser(button, true) : undefined}
                data-alpha-suite-control={offersChooserCancel ? selectionLayers.selected : undefined}
                disabled={!owner({ type: "closeDialog" })} onClick={() => talk({ type: "closeDialog" })}>Cancel</Button>
                {owner({ type: "newAlbum" }) && <Button variant="secondary" data-screen-withheld={standalone ? "" : undefined}
                  onClick={() => talk({ type: "newAlbum" })}><Plus />New album</Button>}</>}>
              {albumOutcome && <Alert className="mb-3">{albumOutcome}</Alert>}
              {state.cameraAlbumStatus === "Loading" ? <p role="status">Loading albums…</p>
                : state.cameraAlbumStatus === "Failed" ? <Alert variant="destructive">Couldn’t load albums. Close and try again.</Alert>
                : customAlbumRows.length > 0 ? customAlbumRows : <EmptyState icon={<Folder />} title="No albums" />}
            </SheetContent>}
      </Sheet>
      <ConfirmDialog screen="asks" open={dialog === "DeleteAlbum"} title={`Delete ${album?.title ?? "album"}?`} destructive confirmLabel="Delete"
        loading={state.shelf.write.outcome === "Sent"} onConfirm={() => talk({ type: "confirmDelete" })} onCancel={() => talk({ type: "closeDialog" })}>{albumOutcome}</ConfirmDialog>
      <ConfirmDialog screen="asks" open={bin.confirm.showing} title="Delete photos forever" destructive
        {...(canConfirmForever ? { confirmLabel: "Delete forever", onConfirm: () => binTalk({ type: "confirmForever" }) } : { cancelLabel: "OK" })} onCancel={() => binTalk({ type: "cancelForever" })}>
        {canConfirmForever ? `${bin.prepared.length} ${bin.prepared.length === 1 ? "item" : "items"}` : "Selection changed"}
      </ConfirmDialog>
    </>
  );
}

function buildPhotosTools({ selection, inTrash, favourites, album, albumList, browser, canStart, emptyBin, owner, binOwner, talk, binTalk, start }: {
  readonly selection: boolean;
  readonly inTrash: boolean;
  readonly favourites: boolean;
  readonly album: { readonly owned?: unknown } | undefined;
  readonly albumList: boolean;
  readonly browser: boolean;
  readonly canStart: boolean;
  readonly emptyBin: TrashEvent;
  readonly owner: (event: Event) => boolean;
  readonly binOwner: (event: TrashEvent) => boolean;
  readonly talk: (event: Event) => void;
  readonly binTalk: (event: TrashEvent) => void;
  readonly start: () => void;
}) {
  const actions: Tool[] = [];
  const menu: Tool[] = [];
  function add(label: string, event: Event, icon: ReactNode, group = actions) {
    const allowed = owner(event);
    if (allowed || group === actions && selection) group.push({ icon, label, run: () => talk(event), disabled: !allowed });
  }
  function binAdd(label: string, event: TrashEvent, icon: ReactNode) {
    actions.push({ icon, label, run: () => binTalk(event), disabled: !binOwner(event) });
  }
  if (selection && inTrash) {
    binAdd("Recover", { type: "recoverSelected" }, <ChevronLeft />);
    binAdd("Delete", { type: "deleteForever" }, <Trash2 />);
  } else if (selection) {
    add("Share", { type: "shareSelected" }, <Share2 />);
    add(favourites ? "Unfavorite" : "Favorite", { type: "favouriteSelected" }, <Heart />);
    add("Add to album", { type: "chooseAlbum" }, <Images />);
    if (album?.owned) add("Remove from album", { type: "removeSelected" }, <X />);
    add("Delete", { type: "trashSelected" }, <Trash2 />);
  } else {
    if (canStart) menu.push({ label: "Select", icon: <ListChecks />, run: start });
    if (inTrash && binOwner(emptyBin)) menu.push({ label: "Empty", ariaLabel: "Delete all forever", icon: <Trash2 />, run: () => binTalk(emptyBin) });
    if (albumList && owner(newAlbumEvent)) menu.push({ label: albumNameRoutes.new.label, icon: <Plus />, run: () => talk(newAlbumEvent) });
    if (album?.owned && owner(renameAlbumEvent)) menu.push({ label: albumNameRoutes.rename.label, icon: <Pencil />, run: () => talk(renameAlbumEvent) });
    if (album?.owned) add("Delete album", { type: "deleteAlbum" }, <Trash2 />, menu);
  }
  const chooseImage = { type: "openImageChoice", browser } satisfies Event;
  return { actions, menu, chooseImage };
}

function usePhotosThinBindings({
  runtime, state, album, albumList, rows, selection, selected, selectedVisit, standalone,
  plainLibrary, ordinaryLibrarySurface, ordinaryLibrary, opened, albumOutcome, dialog,
  hasSections, canStart, owner, catalogShelf, gridRef, toolsRef,
}: {
  readonly runtime: PhotosProps["runtime"];
  readonly state: PhotosState;
  readonly album: ListedAlbum | undefined;
  readonly albumList: boolean;
  readonly rows: ReadonlyArray<{ readonly number: number }>;
  readonly selection: boolean;
  readonly selected: ReadonlyArray<number>;
  readonly selectedVisit: object;
  readonly standalone: boolean;
  readonly plainLibrary: boolean;
  readonly ordinaryLibrarySurface: boolean;
  readonly ordinaryLibrary: boolean;
  readonly opened: number;
  readonly albumOutcome: string | undefined;
  readonly dialog: Shelf["dialog"];
  readonly hasSections: boolean;
  readonly canStart: boolean;
  readonly owner: (event: Event) => boolean;
  readonly catalogShelf: { snapshot(): CatalogView };
  readonly gridRef: RefObject<HTMLDivElement | null>;
  readonly toolsRef: RefObject<HTMLButtonElement | null>;
}) {
  const toolsMenuRef = useRef<HTMLDivElement>(null);
  const albumDraftRef = useRef<HTMLDivElement>(null);
  const albumChooserRef = useRef<HTMLDivElement>(null);
  const albumBacksRef = useRef(new WeakMap<HTMLButtonElement, () => void>());
  const albumNameSurface = standalone && ordinaryLibrarySurface && state.tab === "Albums" && opened === 0 && albumOutcome === undefined;
  const albumNameOrigin: AlbumDraftOrigin | undefined = !albumNameSurface ? undefined
    : albumList ? { kind: "new", number: 0 }
      : album?.owned === undefined ? undefined : { kind: "rename", number: state.album, owned: album.owned };
  const albumNameRoute = albumNameOrigin === undefined ? undefined : albumNameRoutes[albumNameOrigin.kind];
  const nameVisit = albumNameOrigin === undefined ? undefined : JSON.stringify([
    albumNameOrigin.kind, state.album, state.library.ticket, state.revision, state.density,
    albumNameOrigin.kind === "rename" ? albumNameOrigin.owned.revision : undefined,
  ]);
  const albumTools = albumNameRoute !== undefined && dialog === "NoDialog" && owner(albumNameRoute.event) ? albumNameRoute : undefined;
  const currentPhotoState = () => runtime.runSync(Effect.flatMap(PhotosMachine, (machine) => machine.get()));
  const currentAlbumStage = (stage: AlbumStage) => {
    if (!albumNameOrigin || !sameAlbumNameVisit(state, currentPhotoState(), albumNameOrigin, stage)
      || (albumNameOrigin.kind === "rename" && catalogShelf.snapshot().albums.get(albumNameOrigin.number)?.owned !== albumNameOrigin.owned)) return false;
    if (stage !== "draft") return true;
    const sheet = albumDraftRef.current;
    const origin = sheet ? albumDraftOrigins.get(sheet) : undefined;
    return origin !== undefined && origin.visit === nameVisit && origin.grid === gridRef.current && origin.sameRows?.() !== false;
  };
  const albumStageRoot = (stage: AlbumStage) =>
    stage === "grid" ? gridRef.current : stage === "tools" ? toolsMenuRef.current : albumDraftRef.current;
  const bindAlbumStage = (button: HTMLElement | null, from: AlbumStage, to: AlbumStage) => {
    if (!button || !albumNameRoute || !nameVisit) return undefined;
    return suiteScreenDestination(button, () => {
      const grid = gridRef.current;
      const source = albumStageRoot(from);
      if (!grid || !source?.contains(button) || source.dataset.alphaSuiteLayer !== albumNameRoute[from] || !currentAlbumStage(from)) return undefined;
      const rowsBefore = albumNameOrigin?.kind === "rename" ? captureGridRows(grid) : undefined;
      return (shown) => {
        if (gridRef.current !== grid || shown !== albumStageRoot(to) || !currentAlbumStage(to) || rowsBefore?.unchanged() === false
          || (from !== "grid" && source.isConnected && source.dataset.state !== "closed")) return false;
        if (to === "grid") return true;
        const destinationLabel = to === "tools" ? albumNameRoute.label : "Album name";
        return seeScreen(shown.ownerDocument)?.controls.some(({ element, near, control }) =>
          near && shown.contains(element) && element.hasAttribute("data-alpha-suite-control") && control.label === destinationLabel) === true;
      };
    }, JSON.stringify([nameVisit, from]));
  };
  const thinAlbumName: ThinAlbumName | undefined =
    albumNameRoute !== undefined && nameVisit !== undefined && dialog === albumNameRoute.dialog && owner({ type: "closeDialog" }) ? {
      visit: nameVisit,
      layers: albumNameRoute,
      current: () => albumDraftRef.current?.dataset.alphaSuiteLayer === albumNameRoute.draft && currentAlbumStage("draft"),
      sheet: (sheet) => {
        if (!sheet) return undefined;
        albumDraftRef.current = sheet;
        const grid = gridRef.current;
        if (grid && !albumDraftOrigins.has(sheet)) {
          const sameRows = albumNameOrigin?.kind === "rename" ? captureGridRows(grid).unchanged : undefined;
          albumDraftOrigins.set(sheet, { visit: nameVisit, grid, sameRows });
        }
        return () => { if (albumDraftRef.current === sheet) albumDraftRef.current = null; };
      },
      cancel: (button) => bindAlbumStage(button, "draft", "grid"),
    } : undefined;
  const gridShowing = ordinaryLibrary && (state.tab === "Library" ? state.album === 0 : album !== undefined);
  const photosGridLayer = album !== undefined ? albumGridLayer : hasSections ? "photos-sections" : "photos-library-grid";
  const clearFilterSurface = standalone && ordinaryLibrary && opened === 0 && state.tab === "Library"
    && state.album === 0 && unlocked(state) && still(state);
  const offersClearFilter = clearFilterSurface && state.filter !== "Everything" && owner(clearFilter);
  const bindClearFilter = (button: HTMLButtonElement | null) => {
    if (button === null) return undefined;
    return suiteScreenDestination(button, () => {
      const grid = gridRef.current;
      const before = currentPhotoState();
      if (!grid?.contains(button) || !sameSelectionGrid(state, before) || before.selecting
        || !still(before) || !canNarrow(before, clearFilter.narrowing, clearFilter.query, "Owner")) return undefined;
      const ticket = narrow(before, clearFilter.narrowing, clearFilter.query, "Owner").state.library.ticket;
      return (shown) => {
        const after = currentPhotoState();
        return shown === grid && gridRef.current === grid && !button.isConnected && unlocked(after) && !after.locked
          && after.tab === "Library" && after.album === 0 && !after.selecting && after.memory === before.memory
          && after.filter === "Everything" && after.query === "" && after.shelf.dialog === "NoDialog"
          && after.library.status === "Loaded" && after.library.ticket === ticket
          && shown.getAttribute("data-alpha-photos-unfiltered-read") === String(ticket)
          && shown.querySelector("[data-alpha-grid-line],[data-alpha-photos-empty]")?.checkVisibility() === true;
      };
    }, JSON.stringify([state.library.ticket, state.revision, state.density]), "read");
  };
  const albumLayer = gridShowing && album !== undefined ? photosGridLayer : undefined;
  const closeAlbumEvent = { type: "closeAlbum" } satisfies Event;
  const bindAlbumBack = (button: HTMLButtonElement | null, albumVisit: string | undefined) => {
    if (button === null || albumVisit === undefined || album === undefined) return undefined;
    return suiteScreenDestination(button, () => {
      const host = captureAlbumGridHost(button, gridRef, runtime);
      if (host === undefined) return undefined;
      const { source, parent, root, front } = host;
      const current = (live: PhotosState) => gridRef.current === source && source.parentElement === parent && source.contains(button)
        && source.dataset.alphaSuiteLayer === albumGridLayer && source.dataset.alphaPhotoAlbum === albumVisit
        && !button.disabled && screenFullyVisible(button) && front() && sameSelectionGrid(state, live) && !live.selecting
        && still(live) && canCloseAlbum(live, "Owner") && catalogShelf.snapshot().albums.get(live.album)?.target === album.target;
      const before = currentPhotoState();
      if (!current(before)) return undefined;
      const ticket = closeAlbum(before, "Owner").state.library.ticket;
      let accepted = false;
      albumBacksRef.current.set(button, () => {
        void runtime.runPromiseExit(Effect.flatMap(PhotosMachine, (machine) => machine.send(closeAlbumEvent, From.owner, current)))
          .then((result) => { accepted = result._tag === "Success"; });
      });
      return (anchor) => {
        if (!accepted || anchor !== gridRef.current || source.isConnected || anchor.parentElement !== parent || !root.contains(anchor)
          || anchor.getAttribute("data-alpha-photo-album") !== `0/${ticket}` || !front()) return false;
        const after = currentPhotoState();
        return unlocked(after) && !after.locked && after.tab === "Albums" && after.album === 0 && !after.memory && !after.selecting
          && after.library.status === "Loaded" && after.library.ticket === ticket && after.shelf.dialog === "NoDialog"
          && anchor.querySelector(`[data-alpha-photos-albums-list="${ticket}"]`)?.checkVisibility() === true;
      };
    }, JSON.stringify([albumVisit, state.revision, state.density, album.target]), "read");
  };
  const pressAlbumBack = (button: HTMLButtonElement, trusted: boolean) => {
    const close = albumBacksRef.current.get(button);
    albumBacksRef.current.delete(button);
    if (trusted || !close) return false;
    close();
    return true;
  };
  const selectionGridSurface = standalone && plainLibrary && opened === 0 && rows.length > 0
    && (state.tab === "Library" ? state.album === 0 : album !== undefined) && state.shelf.write.outcome !== "Sent";
  const selectionSurface = selectionGridSurface && still(state);
  const chooserSurface = selectionGridSurface && selection && selected.length > 0;
  const offersAlbumChoice = chooserSurface && still(state) && owner({ type: "chooseAlbum" });
  const offersChooserCancel = chooserSurface && dialog === "ChooseAlbum" && owner({ type: "closeDialog" });
  const bindAlbumChooser = (button: HTMLButtonElement | null, close: boolean) => {
    if (button === null) return undefined;
    return suiteScreenDestination(button, () => {
      const grid = gridRef.current;
      const source = close ? albumChooserRef.current : grid;
      const before = currentPhotoState();
      if (!grid || !source?.contains(button) || !sameSelectionGrid(state, before) || !before.selecting
        || before.selected !== state.selected || before.cameraAlbumTicket !== state.cameraAlbumTicket) return undefined;
      if (close ? before.shelf.dialog !== "ChooseAlbum" || !canCloseDialog(before, "Owner")
        : !still(before) || !canChooseAlbum(before, "Owner")) return undefined;
      const retained = captureGridRows(grid);
      if (!retained.hasRows) return undefined;
      const ticket = close ? before.cameraAlbumTicket : chooseAlbum(before, "Owner").state.cameraAlbumTicket;
      const destination = close ? "Add to album" : "Cancel";
      return (anchor) => {
        const after = currentPhotoState();
        if (gridRef.current !== grid || !retained.unchanged() || !sameSelectionGrid(before, after) || !after.selecting
          || after.selected !== before.selected || after.cameraAlbumTicket !== ticket) return false;
        if (close ? anchor !== grid || (source.isConnected && source.dataset.state !== "closed") || after.shelf.dialog !== "NoDialog"
          : anchor !== albumChooserRef.current || after.shelf.dialog !== "ChooseAlbum") return false;
        return seeScreen(anchor.ownerDocument)?.controls.some(({ element, near, control }) =>
          near && anchor.contains(element) && control.label === destination && element.hasAttribute("data-alpha-suite-control")) === true;
      };
    }, selectedVisit);
  };
  const offerSelect = selectionSurface && canStart;
  const cancelStage = selectionSurface && owner({ type: "endSelect" }) ? (selected.length === 0 ? "selection" as const : "selected" as const) : undefined;
  const selectionStageLayer = (stage: SelectionStage) =>
    stage === "grid" ? photosGridLayer : stage === "tools" && albumTools !== undefined ? albumTools.tools : selectionLayers[stage];
  const selectionStageRoot = (stage: SelectionStage) => stage === "tools" ? toolsMenuRef.current : gridRef.current;
  const bindSelectionStage = (button: HTMLElement | null, from: SelectionStage, to: SelectionStage) => {
    if (!button) return undefined;
    return suiteScreenDestination(button, () => {
      const grid = gridRef.current;
      const source = selectionStageRoot(from);
      if (!grid || !source?.contains(button) || source.dataset.alphaSuiteLayer !== selectionStageLayer(from)
        || !sameSelectionStage(state, currentPhotoState(), from)) return undefined;
      const rowsBefore = captureGridRows(grid);
      if (!rowsBefore.hasRows) return undefined;
      return (shown) => {
        if (gridRef.current !== grid || shown !== selectionStageRoot(to) || !sameSelectionStage(state, currentPhotoState(), to)
          || (from === "tools" && source.isConnected && source.dataset.state !== "closed")) return false;
        const expectedControlLayer = to === "tools" ? selectionLayers.selection : to === "selection" ? photosGridLayer : undefined;
        if (expectedControlLayer !== undefined && !seeScreen(shown.ownerDocument)?.controls.some(({ element, near }) =>
          near && shown.contains(element) && element.getAttribute("data-alpha-suite-control") === expectedControlLayer)) return false;
        return rowsBefore.unchanged();
      };
    }, from === "selected" ? selectedVisit : JSON.stringify([state.tab, state.album, state.library.ticket, state.revision, state.density, from]));
  };
  const attachTools = (button: HTMLButtonElement | null) => {
    toolsRef.current = button;
    if (albumTools) return bindAlbumStage(button, "grid", "tools");
    return offerSelect ? bindSelectionStage(button, "grid", "tools") : undefined;
  };
  const toolsLayer = albumTools?.tools ?? (offerSelect ? selectionLayers.tools : undefined);
  return {
    toolsMenuRef, albumChooserRef,
    albumTools, thinAlbumName, gridShowing, photosGridLayer, clearFilterSurface, offersClearFilter, bindClearFilter,
    albumLayer, closeAlbumEvent, bindAlbumBack, pressAlbumBack, offersAlbumChoice, offersChooserCancel, bindAlbumChooser,
    offerSelect, cancelStage, bindAlbumStage, bindSelectionStage, attachTools, toolsLayer,
  };
}

/** The Library, Albums and Recently deleted, with the viewer and edit surfaces over the grid. */
export function Photos({ runtime, alpha }: PhotosProps) {
  const standalone = use(StandaloneView) === "Photos";
  const library = useLibrary(runtime);
  const trash = useTrash(runtime);
  const viewer = useViewer(runtime, viewerOver, shallow);
  const fromCamera = useShell(alpha.runtime, cameraBehindPhotos).state;
  const agent = useAgent(runtime);
  const scan = useScan(runtime);
  const photoGraph = useMemoryGraph(runtime);
  const gridRef = useRef<HTMLDivElement>(null);
  const [origin, setOrigin] = useState<GridOrigin>();
  const [scanReturn, setScanReturn] = useState<PickedFrom>();
  const scanInputRef = useRef<HTMLInputElement>(null);
  const rememberScanReturn = useCallback((before: PhotosState) => {
    const grid = gridRef.current;
    setScanReturn(grid === null ? undefined : {
      before, grid, layer: grid.dataset.alphaSuiteLayer ?? photoScanReturnLayer,
      current: () => gridRef.current === grid && grid.isConnected && !grid.inert
        && sameImageScanRoute(before, runtime.runSync(Effect.flatMap(PhotosMachine, (machine) => machine.get()))),
    });
  }, [runtime]);
  const abandonScanPicker = useCallback(() => {
    setScanReturn(undefined);
    runtime.runSync(Effect.flatMap(PhotoChooser, (picker) => picker.finish()));
  }, [runtime]);
  const scanPicker = useCallback((node: HTMLInputElement | null) => {
    scanInputRef.current = node;
    if (!node) return;
    node.addEventListener("cancel", abandonScanPicker);
    return () => node.removeEventListener("cancel", abandonScanPicker);
  }, [abandonScanPicker]);
  const openScanPicker = useCallback(() => {
    const input = scanInputRef.current;
    const before = runtime.runSync(Effect.flatMap(PhotosMachine, (machine) => machine.get()));
    if (!input || !runtime.runSync(Effect.flatMap(PhotoChooser, (picker) => picker.begin(before)))) return;
    rememberScanReturn(before);
    input.click();
  }, [rememberScanReturn, runtime]);
  const toolsRef = useRef<HTMLButtonElement>(null);
  const catalogShelf = useMemo(() => runtime.runSync(Effect.flatMap(Catalog, (catalog) => catalog.view())), [runtime]);
  const content = useStore(catalogShelf);
  const state = library.state;
  const bin = trash.state;
  const inTrash = bin?.open === true;
  const checkingAccess = state !== undefined && checkingLimitedAccess(state);
  const listed = inTrash ? bin.rows : checkingAccess ? noPhotos : state?.rows;
  const ids = useMemo(() => [...(listed ?? noPhotos)].sort((a, b) => b - a), [listed]);
  const rows = useMemo(() => ids.flatMap((number) => {
    const row = content.rows.get(number);
    return row === undefined ? [] : [{ number, row }];
  }), [ids, content.rows]);
  const selection = inTrash ? bin.selecting : !checkingAccess && state?.selecting === true;
  const selected = (inTrash ? bin.selected : checkingAccess ? noPhotos : state?.selected) ?? noPhotos;
  const selectedSet = useMemo(() => new Set(selected), [selected]);
  const selectedVisit = useMemo(() => ({ selected, listed, read: state?.library.ticket, ticket: state?.cameraAlbumTicket,
    revision: state?.revision, density: state?.density }), [selected, listed, state?.library.ticket, state?.cameraAlbumTicket, state?.revision, state?.density]);
  const secure = state?.secure === true;
  const { talk, binTalk, open, startSelect, startWith, more, resize } = useGridActions({ runtime, library, trash, viewer, inTrash, selection, ids, secure, secureItems: state?.only ?? noPhotos });
  const tab = state?.tab;
  const albumNumber = state?.album;
  const openFromGrid = useCallback<OpenFromGrid>((photo, guard) => {
    const grid = gridRef.current;
    setOrigin(tab !== undefined && albumNumber !== undefined && grid?.hasAttribute("data-alpha-photos-return")
      ? { grid, tab, album: albumNumber, privateDetails: guard !== undefined } : undefined);
    return open(photo, guard);
  }, [albumNumber, open, tab]);
  if (library.cause || viewer.cause || trash.cause) return <Alert variant="destructive" className="m-4">Photos unavailable</Alert>;
  if (!state || !bin || state.locked) return <section aria-label="Photos" aria-busy={!state || !bin} className={cn("relative flex min-h-0 flex-1 flex-col bg-background", launcherTop)}>
    <AppHeader title="Photos" className={cn("shrink-0", launcherFirstHeader)} leading={<AppBack alpha={alpha} firstPage label="Back to apps" />} />
    {state?.locked && <EmptyState className="m-4" icon={<Image className="size-7" />} title="Unlock the phone, then reopen Photos" />}
  </section>;
  return <PhotosReady runtime={runtime} alpha={alpha} standalone={standalone} library={library} trash={trash} viewer={viewer}
    fromCamera={fromCamera} agent={agent} scan={scan} photoGraph={photoGraph} gridRef={gridRef} origin={origin}
    scanPicker={scanPicker} openScanPicker={openScanPicker} abandonScanPicker={abandonScanPicker}
    scanReturn={scanReturn} rememberScanReturn={rememberScanReturn} toolsRef={toolsRef} catalogShelf={catalogShelf} content={content}
    state={state} bin={bin} inTrash={inTrash} ids={ids} rows={rows} selection={selection} selected={selected}
    selectedSet={selectedSet} selectedVisit={selectedVisit} secure={secure} talk={talk} binTalk={binTalk}
    startSelect={startSelect} startWith={startWith} more={more} resize={resize} openFromGrid={openFromGrid} />;
}

function PhotosReady({
  runtime, alpha, standalone, library, trash, viewer, fromCamera, agent, scan, photoGraph, gridRef, origin,
  scanPicker, openScanPicker, abandonScanPicker, scanReturn, rememberScanReturn, toolsRef, catalogShelf, content,
  state, bin, inTrash, ids, rows, selection, selected, selectedSet, selectedVisit, secure, talk, binTalk,
  startSelect, startWith, more, resize, openFromGrid,
}: PhotosProps & {
  readonly standalone: boolean;
  readonly library: ReturnType<typeof useLibrary>;
  readonly trash: ReturnType<typeof useTrash>;
  readonly viewer: ReturnType<typeof useViewer<unknown, ReturnType<typeof viewerOver>>>;
  readonly fromCamera: boolean | undefined;
  readonly agent: ReturnType<typeof useAgent>;
  readonly scan: ReturnType<typeof useScan>;
  readonly photoGraph: ReturnType<typeof useMemoryGraph>;
  readonly gridRef: RefObject<HTMLDivElement | null>;
  readonly origin: GridOrigin | undefined;
  readonly scanPicker: RefCallback<HTMLInputElement>;
  readonly openScanPicker: () => void;
  readonly abandonScanPicker: () => void;
  readonly scanReturn: PickedFrom | undefined;
  readonly rememberScanReturn: (state: PhotosState) => void;
  readonly toolsRef: RefObject<HTMLButtonElement | null>;
  readonly catalogShelf: { snapshot(): CatalogView };
  readonly content: CatalogView;
  readonly state: PhotosState;
  readonly bin: NonNullable<ReturnType<typeof useTrash>["state"]>;
  readonly inTrash: boolean;
  readonly ids: ReadonlyArray<number>;
  readonly rows: ReadonlyArray<{ readonly number: number; readonly row: NonNullable<ReturnType<CatalogView["rows"]["get"]>> }>;
  readonly selection: boolean;
  readonly selected: ReadonlyArray<number>;
  readonly selectedSet: ReadonlySet<number>;
  readonly selectedVisit: object;
  readonly secure: boolean;
  readonly talk: ReturnType<typeof useGridActions>["talk"];
  readonly binTalk: ReturnType<typeof useGridActions>["binTalk"];
  readonly startSelect: ReturnType<typeof useGridActions>["startSelect"];
  readonly startWith: ReturnType<typeof useGridActions>["startWith"];
  readonly more: ReturnType<typeof useGridActions>["more"];
  readonly resize: ReturnType<typeof useGridActions>["resize"];
  readonly openFromGrid: OpenFromGrid;
}) {
  const opened = viewer.state?.open ?? 0;
  const graphAvailable = isIOS() && photoGraph.state?.available === true;
  const memoryAvailable = graphAvailable && !state.secure && !state.locked;
  const memoryOpen = memoryShown(state, graphAvailable);
  const album = content.albums.get(state.album);
  const albumList = state.tab === "Albums" && state.album === 0 && !inTrash;
  const index = ids.indexOf(opened);
  const offPageCamera = opened > 0 && opened === state.cameraItem && !ids.includes(opened);
  const canAddCamera = offPageCamera && viewer.state?.status === "Loaded" && !viewer.state.gone && !viewer.state.editing;
  const cameraAlbum = { type: "chooseCameraAlbum", photo: opened, revision: viewer.state?.revision ?? 0 } as const;
  const backToCamera = viewer.state?.cameraBack === true && (fromCamera === true || viewer.state.borrowed);
  const starred = new Set(state.starred);
  const favourites = selected.length > 0 && selected.every((number) => starred.has(number));
  const allSelected = ids.length > 0 && selected.length === ids.length;
  const title = selection ? selected.length === 0 ? "Select items" : `${selected.length} selected` : inTrash ? "Recently deleted" : album?.title ?? (albumList ? "Albums" : "Photos");
  const owner = (event: Event) => library.can(event, "Owner");
  const hasSections = owner({ type: "showTab", tab: "Albums" })
    || (state.tab === "Albums" && owner({ type: "showTab", tab: "Library" })) || memoryAvailable;
  const binOwner = (event: TrashEvent) => trash.can(event, "Owner");
  const openBin = { type: "enter", allowed: state.access.grant === "Granted" || state.access.grant === "Limited", secure: state.secure } satisfies TrashEvent;
  const canStart = inTrash ? binOwner({ type: "startSelect" }) : owner({ type: "startSelect" });
  const canMore = inTrash ? binOwner({ type: "loadMore" }) : owner({ type: "loadMore" });
  const start = () => inTrash ? binTalk({ type: "startSelect" }) : talk({ type: "startSelect" });
  const select = (photo: number): Promise<boolean> => canStart ? startSelect(photo) : Promise.resolve(false);
  const viewerSelection = async (kind: "add" | "recover" | "delete") => {
    if (!ids.includes(opened) || !viewer.can({ type: "close" }, "Owner")) return;
    const closed = await viewer.send({ type: "close" }, From.owner);
    if (closed._tag !== "Success" || !await select(opened)) return;
    if (kind === "add") void library.send({ type: "chooseAlbum" }, From.owner);
    else void trash.send({ type: kind === "recover" ? "recoverSelected" : "deleteForever" }, From.owner);
  };
  const browser = !native();
  const emptyBin = { type: "prepareEmpty", browserBin: browser } as const;
  const { actions, menu, chooseImage } = buildPhotosTools({
    selection, inTrash, favourites, album, albumList, browser, canStart, emptyBin, owner, binOwner, talk, binTalk, start,
  });
  // spec/app/photos/index.md, "Story: Scan text from a selected image"
  const canScan = scan.state !== undefined && scan.can({ type: "startImage", frame: scan.state.images + 1 }, "Phone");
  if (!inTrash && opened === 0 && browser && owner(chooseImage)) {
    menu.push({ label: "Choose image", icon: <Image />, run: () => { rememberScanReturn(state); talk(chooseImage); } });
  }
  const scanFromMenu = !browser && !selection && !inTrash && opened === 0 && state.visible && !secure && canScan;
  const status = inTrash ? bin.read.status : state.library.status;
  const emptyTitle = inTrash ? "Trash empty"
    : state.filter !== "Everything" ? "No matches"
    : state.access.grant === "Limited" ? "Only selected items are visible"
    : state.access.grant === "Granted" ? "No photos" : "Photos access needed";
  const dialog = state.shelf.dialog;
  const albumOutcome = albumOutcomeOf(state.shelf);
  const accessPrompts: ReactNode[] = [];
  if (!isIOS()) {
    if (owner({ type: "askAccess" })) accessPrompts.push(<PhotosAccessButton key="ask" label="Allow access" talk={talk}
      data-story='spec/app/photos/index.md, "Story: Give Photos access"' data-quint="askAccess" />);
    if (owner({ type: "pickItems" })) accessPrompts.push(<PhotosAccessButton key="pick" label="Choose items or allow all" talk={talk}
      data-story='spec/app/photos/index.md, "Story: Give Photos access"' data-quint="pickItems" />);
    if (owner({ type: "openSettings" })) accessPrompts.push(<PhotosAccessButton key="settings" talk={talk}
      label={state.access.grant === "Limited" ? "Allow all photos" : "Open settings"}
      data-story='spec/app/photos/index.md, "Story: Give Photos access"' data-quint="openSettings" />);
  }
  const customAlbumRows = [...content.albums].flatMap(([number, card]) => card.owned && owner({ type: "addTo", album: number })
    ? [<ListRow key={number} title={card.title} leading={<Folder />} data-consequence="outward" data-screen-withheld={standalone ? "" : undefined}
        onClick={() => talk({ type: "addTo", album: number })} />] : []);
  const sections = !selection && !inTrash && !album && hasSections;
  const sectionsLayer = sections && !memoryOpen ? "photos-sections" : undefined;
  const plainLibrary = state.visible && state.library.status === "Loaded"
    && !secure && !state.locked && !inTrash && !memoryOpen && !state.choosingImage
    && !scan.state?.open && agent.state?.stage !== "Shown" && state.cameraAlbum === 0;
  const ordinaryLibrarySurface = plainLibrary && !selection;
  const ordinaryLibrary = ordinaryLibrarySurface && dialog === "NoDialog";
  const {
    toolsMenuRef, albumChooserRef,
    albumTools, thinAlbumName, gridShowing, photosGridLayer, clearFilterSurface, offersClearFilter, bindClearFilter,
    albumLayer, closeAlbumEvent, bindAlbumBack, pressAlbumBack, offersAlbumChoice, offersChooserCancel, bindAlbumChooser,
    offerSelect, cancelStage, bindAlbumStage, bindSelectionStage, attachTools, toolsLayer,
  } = usePhotosThinBindings({
    runtime, state, album, albumList, rows, selection, selected, selectedVisit, standalone,
    plainLibrary, ordinaryLibrarySurface, ordinaryLibrary, opened, albumOutcome, dialog,
    hasSections, canStart, owner, catalogShelf, gridRef, toolsRef,
  });
  const albumVisit = standalone && ordinaryLibrary && (albumLayer !== undefined || (albumList && sectionsLayer !== undefined))
    ? [state.album, state.library.ticket].join("/") : undefined;
  const offersAlbumBack = albumVisit !== undefined && albumLayer !== undefined && opened === 0 && owner(closeAlbumEvent);
  const openBuiltInAlbum = useBuiltInAlbumOpen({ runtime, state, gridRef, catalogShelf });
  const openGrid = usePhotoGridOpen({ runtime, state, gridRef, gridLayer: photosGridLayer, catalogShelf, openFromGrid });
  const offersMedia = gridShowing && opened === 0 && !browser && !state.memory && unlocked(state) && still(state)
    && state.selected.length === 0 && state.shelf.write.outcome !== "Sent";
  const offersBuiltInAlbum = albumList && albumVisit !== undefined && opened === 0 && unlocked(state) && !state.memory
    && state.library.status === "Loaded" && still(state) && state.shelf.write.outcome !== "Sent";
  const cancelSelection = () => inTrash ? binTalk({ type: "endSelect" }) : talk({ type: "endSelect" });
  const inner = Boolean(selection) || inTrash || album !== undefined;
  const header = <AppHeader title={title} withholdTitle={offersMedia && album !== undefined} detail={inner} className={cn("shrink-0", inner ? launcherInnerHeader : launcherFirstHeader)}
    leading={inner ? <Button variant="ghost" size="icon" aria-label={selection ? "Cancel selection" : "Back to albums"}
      key={cancelStage ?? "photos-back"}
      ref={cancelStage === undefined ? offersAlbumBack ? (button) => bindAlbumBack(button, albumVisit) : undefined : (button) => bindSelectionStage(button, cancelStage, "grid")}
      data-alpha-suite-control={cancelStage === undefined ? offersAlbumBack ? "photos-sections" : undefined : photosGridLayer}
      onClick={(event) => {
        if (selection) cancelSelection();
        else if (inTrash) binTalk({ type: "leave" });
        else if (!pressAlbumBack(event.currentTarget, event.isTrusted)) talk(closeAlbumEvent);
      }}>{selection ? <X /> : <ChevronLeft />}</Button>
      : <AppBack alpha={alpha} firstPage label="Back to apps" />}>
    {selection && (inTrash ? binOwner({ type: "selectAll" }) : owner({ type: "selectAll" })) && <Button variant="ghost" className="h-11 px-3 text-body font-semibold whitespace-nowrap text-primary hover:text-primary" onClick={() => inTrash ? binTalk({ type: "selectAll" }) : talk({ type: "selectAll" })}>{allSelected ? "Deselect all" : "Select all"}</Button>}
    {!selection && (menu.length > 0 || scanFromMenu) && <Menu><MenuTrigger asChild><Button variant="ghost" size="icon" ref={attachTools}
      aria-label="Photos tools" data-alpha-suite-control={toolsLayer}><Ellipsis /></Button></MenuTrigger>
      <MenuContent ref={toolsLayer === undefined ? undefined : toolsMenuRef} data-alpha-suite-layer={toolsLayer}>
        {menu.map(({ icon, label, run, ariaLabel }) => {
          const nameAlbum = label === albumTools?.label;
          const selectItems = offerSelect && label === "Select";
          return <MenuItem key={label} ref={nameAlbum ? (item) => bindAlbumStage(item, "tools", "draft")
            : selectItems ? (item) => bindSelectionStage(item, "tools", "selection") : undefined}
            data-alpha-suite-control={nameAlbum ? albumTools?.draft : selectItems ? selectionLayers.selection : undefined}
            aria-label={ariaLabel} onSelect={run}>{icon}{label}</MenuItem>;
        })}
        {scanFromMenu && <MenuItem data-screen-withheld="" onSelect={openScanPicker}><Image />Scan image text</MenuItem>}
      </MenuContent></Menu>}
  </AppHeader>;
  const canConfirmForever = binOwner({ type: "confirmForever" });
  const latest = runtime.runSync(Effect.flatMap(Time, (time) => time.latest()));
  const gridLayer = gridShowing && rows.length > 0 ? photosGridLayer : undefined;
  const retainedScan = opened === 0 && !inTrash && scanReturn !== undefined && sameImageScanRoute(scanReturn.before, state)
    ? scanReturn : null;
  const photosLayer = cancelStage === undefined ? albumLayer ?? gridLayer ?? sectionsLayer
    ?? (clearFilterSurface ? photosGridLayer : scan.state?.open ? undefined : retainedScan?.layer) : selectionLayers[cancelStage];
  const needsAccess = standalone && ordinaryLibrary && opened === 0 && photosLayer === undefined
    && state.tab === "Library" && state.album === 0 && state.filter === "Everything" && !unlocked(state);
  const gridBack = gridLayer && origin && index >= 0 && origin.tab === state.tab && origin.album === state.album
    ? {
      layer: gridLayer,
      bind: (button: HTMLButtonElement | null) => button === null ? undefined : suiteScreenDestination(button, () => {
        if (gridRef.current !== origin.grid) return undefined;
        return (anchor) => anchor === origin.grid && gridRef.current === origin.grid
          && anchor.getAttribute("data-alpha-photos-return") === gridLayer;
      }),
    } : undefined;
  return (
    <section aria-label="Photos" className="relative flex min-h-0 flex-1 flex-col bg-background">
      {!browser && <Input ref={scanPicker} data-screen-withheld="" type="file" accept={imageTypes} className="hidden" onChange={(event) => {
        const source = event.currentTarget.files?.[0];
        event.currentTarget.value = "";
        if (source) void runtime.runPromiseExit(scanSelectedImage(source));
        else abandonScanPicker();
      }} />}
      {browser && state.choosingImage && <ImageChoice key={state.imageChoice} runtime={runtime} choice={state.imageChoice} canScan={canScan}
        close={() => talk({ type: "closeImageChoice", choice: state.imageChoice })} focusTools={() => toolsRef.current?.focus({ preventScroll: true })} />}
      <Scan runtime={runtime} alpha={alpha} returnToPhotos={retainedScan} />
      <div key={album ? `album-${state.album}` : "photos"} ref={gridRef} inert={opened !== 0} aria-hidden={opened !== 0 || undefined}
        className={cn("flex min-h-0 flex-1 flex-col", launcherTop, album && "motion-safe:animate-rise")} data-alpha-subview="photos-list"
        data-alpha-suite-layer={photosLayer}
        data-alpha-suite-describe={albumLayer || photosLayer === photoScanReturnLayer || photosLayer === "photos-library-grid" ? "" : undefined}
        data-alpha-photos-unfiltered-read={clearFilterSurface && state.filter === "Everything" ? state.library.ticket : undefined}
        data-alpha-photos-return={gridLayer} data-alpha-photo-album={albumVisit}>
        {header}
        {sections && <PhotosSectionTabs activeTab={state.tab} memoryOpen={memoryOpen} memoryAvailable={memoryAvailable} hasPrompts={accessPrompts.length > 0} onSelectTab={(tab) => talk({ type: "showTab", tab })} onOpenMemory={() => talk({ type: "showMemory" })} />}
        {memoryOpen ? <PhotoGraphPanel runtime={runtime} /> : <>
        {!inTrash && !selection && !album && !browser && state.tab === "Library" && accessPrompts}
        {!inTrash && !selection && !album && state.tab === "Library" && unlocked(state) && (owner({ type: "narrow", narrowing: "Videos", query: "" }) || state.filter === "Videos") && (
          <PhotosMediaFilter filter={state.filter} owner={owner} talk={talk} />
        )}
        {!inTrash && state.filter !== "Everything" && owner(clearFilter) &&
          <div className="mx-4 mb-2 self-start"><Chip clearLabel="Clear filter" clearConsequence="none" onClear={() => talk(clearFilter)}
            clearButtonProps={offersClearFilter ? { ref: bindClearFilter, "data-alpha-suite-control": photosGridLayer, "data-consequence": "none" } : undefined}>{state.query || state.filter} {rows.length}{state.more && "+"}</Chip></div>}
        {inTrash && bin.expired && <Alert className="mx-4 mb-2">Confirmation expired</Alert>}
        {!inTrash && dialog === "NoDialog" && albumOutcome && <Alert className="mx-4 mb-2">{albumOutcome}</Alert>}
        {albumList && status === "Loaded" && <PhotosAlbumsList state={state} content={content} owner={owner} binOwner={binOwner} openBin={openBin} talk={talk} binTalk={binTalk}
          albumOpen={offersBuiltInAlbum ? openBuiltInAlbum : undefined} />}
        {!albumList && (rows.length > 0 || canMore) &&
          <MediaGrid rows={rows} runtime={runtime} revision={inTrash ? bin.revision : state.revision} trash={inTrash} density={state.density} resize={resize} selection={selection ? selectedSet : undefined} grouped={!album && !inTrash}
            day={startOfDay(latest)} now={inTrash ? latest : undefined} open={openGrid.press} screen={offersMedia ? openGrid.screen : undefined}
            start={!selection && canStart ? startWith : undefined} more={canMore ? more : undefined} />}
        {status === "Loading" && <div role="status" aria-label="Loading photos" className="grid place-items-center p-5"><Spinner /></div>}
        {status === "Loaded" && !secure && !albumList && rows.length === 0 && <EmptyState className="gap-2.5 px-6 pt-35"
          data-alpha-suite-layer={needsAccess ? "photos-access" : undefined} data-alpha-suite-describe="notice"
          data-alpha-photos-empty={(clearFilterSurface && state.filter === "Everything") || (albumVisit !== undefined && albumLayer !== undefined) ? "" : undefined}
          icon={state.filter !== "Everything" && !inTrash ? <Search className="size-7" /> : <Image className="size-7" />} title={emptyTitle} />}
        {status === "Failed" && <EmptyState className="m-4" icon={<Image className="size-7" />} title="Couldn’t load">
          {inTrash ? binOwner({ type: "retry" }) && <Button variant="secondary"
            data-story='spec/app/photos/trash.md, "Story: See what I deleted"' data-quint="retry"
            onClick={() => binTalk({ type: "retry" })}>Try again</Button>
            : owner({ type: "retry" }) && <Button variant="secondary"
              data-story='spec/app/photos/index.md, "Story: Browse the library"' data-quint="retry"
              onClick={() => talk({ type: "retry" })}>Try again</Button>}
        </EmptyState>}
        {secure && status === "Loaded" && <p className={cn("shrink-0 px-4 pt-2 text-center text-meta text-muted-foreground", dockClearance)}>Unlock to continue</p>}
        {actions.length > 0 && <ToolBar tools={actions} albumChoice={offersAlbumChoice ? (button) => bindAlbumChooser(button, false) : undefined} />}
        {!inTrash && owner({ type: "cancelRun" }) && <div className={cn("flex shrink-0 justify-center pt-2", dockClearance)}><Button variant="secondary" onClick={() => talk({ type: "cancelRun" })}>Stop</Button></div>}
        {inTrash && binOwner({ type: "cancelRecovery" }) && <div className={cn("flex shrink-0 justify-center pt-2", dockClearance)}><Button variant="secondary" onClick={() => binTalk({ type: "cancelRecovery" })}>Stop recovery</Button></div>}
        </>}
      </div>
      <MediaViewer runtime={runtime} onBack={() => { void alpha.back(); }}
        onBorrowedBack={(photo, ticket, nonce) => runtime.runPromise(closeBorrowedCameraCapture(photo, ticket, nonce))}
        backToCamera={backToCamera} gridBack={gridBack} stillScreenAllowed={!state.secure && !state.locked} privateScreenDetails={origin?.privateDetails}
        albumNamesFor={(id) => [...content.albums.values()].filter((entry) => entry.owned?.memberIds.some((member) => member === id) === true).map((entry) => entry.title)}
        row={content.rows.get(opened)} before={index > 0 ? ids[index - 1] : undefined} after={index >= 0 ? ids[index + 1] : undefined} inTrash={inTrash}
        onAddToAlbum={!inTrash && state.shelf.write.outcome !== "Sent" && (offPageCamera ? canAddCamera && owner(cameraAlbum) : canStart && ids.includes(opened))
          ? () => {
            if (offPageCamera && viewer.state !== undefined) void runtime.runPromiseExit(openCameraAlbum(opened, cameraAlbum.revision, viewer.state.ticket));
            else void viewerSelection("add");
          } : undefined}
        onRecover={inTrash && bin.read.status === "Loaded" && canStart ? () => { void viewerSelection("recover"); } : undefined}
        onDelete={inTrash && bin.read.status === "Loaded" && canStart ? () => { void viewerSelection("delete"); } : undefined} />
      <PhotosDialogs state={state} bin={bin} agent={agent} content={content} album={album} dialog={dialog} albumOutcome={albumOutcome}
        customAlbumRows={customAlbumRows} thinAlbumName={thinAlbumName} standalone={standalone}
        offersChooserCancel={offersChooserCancel} albumChooserRef={albumChooserRef} bindAlbumChooser={bindAlbumChooser}
        owner={owner} talk={talk} binTalk={binTalk} canConfirmForever={canConfirmForever} />
    </section>
  );
}
