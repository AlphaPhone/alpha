// spec/app/files/index.md, "Story: Browse my storage"; spec/app/files/index.md, "Story: Arrange and filter what I see"; spec/app/files/index.md, "Story: Change my files"; spec/app/files/index.md, "Folders come before files in every sort: by name in the phone's order of names, by date the newest first, by size the largest first; choosing the sort again turns the order within the folders and within the files"; spec/app/files/index.md, "The owner sees a listed item's details: what it is, how big it is, when it last changed and where it is; they close when the owner closes them or moves, or when the item is no longer listed"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
import { Alert, AppHeader, Button, Checkbox, Chip, cn, Dialog, DialogContent, DialogTitle, dockClearance, EmptyState, FilesCard, filesCardCancel, FilesRow, FilesSelectionBar, focusRing, Input, ListGroup, ListRow, Menu, MenuContent, MenuItem, MenuTrigger, Progress, SearchField, Sheet, SheetContent, Spinner } from "@repo/ui";
import { Effect, Exit, Option, type Layer, type ManagedRuntime } from "effect";
import { ArrowDown, ArrowUp, AudioLines, Calendar, Check, ChevronLeft, Copy, Download, Ellipsis, File, FileArchive, FileText, Folder, FolderInput, FolderLock, HardDrive, Image, Info, LayoutGrid, Menu as Rows, Pencil, Plus, RefreshCw, Search, Share2, Trash2, Type, Video, X, type LucideIcon } from "lucide-react";
import { createElement, Fragment, memo, useCallback, useMemo, useRef, useState, type ComponentProps, type Dispatch, type ReactNode, type RefCallback, type RefObject, type SetStateAction } from "react";
import { type Event as FilesEvent, type Files as FilesState, Machine, type Order } from "../../gen/app__files.effect.vibe";
import { ahead, backLayer, browse, canOpenTrash, chosen, closeTrash, detailed, enabled, grouped, empty, filled, freeForDirectRead, step, trashShows } from "../../gen/app__files.ts";
import { useMachine } from "../../gen/app__files.react.ts";
import type { Dest, Work } from "../../gen/app__files__change.ts";
import { finding } from "../../gen/app__files__search.ts";
import { type Filter, everything } from "../../gen/app__files__search.ts";
import type { Item, Kind } from "../../gen/app__files__shared.ts";
import { Machine as TrashMachine } from "../../gen/app__files__trash.effect.vibe";
import { busy as trashBusy, canEnter as canEnterTrash, enter as enterTrash, ordinaryList as ordinaryTrash } from "../../gen/app__files__trash.ts";
import type { Alpha, Resident } from "../runtime/ui.tsx";
import { AppBack, useStandaloneAppSurface } from "../shell/ui.tsx";
import { launcherFirstHeader, launcherInnerHeader, launcherTop } from "../shell/ui.tsx";
import { Time } from "../runtime/index.vibe";
import { Handles } from "./handles.vibe";
import { changedOn, folderLocation, itemCount, parentPath, sized, validFileName } from "./entries.vibe";
import { type CategoryGroup, CategoryGroups } from "./category.vibe";
import { Machine as PreviewMachine } from "../../gen/app__files__preview.effect.vibe";
import { Machine as RecentMachine } from "../../gen/app__files__recent.effect.vibe";
import { Machine as Shell, showing } from "../../gen/app__shell.effect.vibe";
import { useMachine as useRecent } from "../../gen/app__files__recent.react.ts";
import { Machine as ScannerMachine } from "../../gen/app__files__scan.effect.vibe";
import { useMachine as useScan } from "../../gen/app__files__scan.react.ts";
import { canStart as canStartScanner, type Scan as Scanner } from "../../gen/app__files__scan.ts";
import { useMachine as usePreview } from "../../gen/app__files__preview.react.ts";
import { loaded, showing as showingPreview, type Preview as PreviewState } from "../../gen/app__files__preview.ts";
import { listedPreviewKind, Opened, viewListedPreview, type ListedPreviewKind } from "./preview.vibe";
import { listedPreviewDrawn, Preview, RecentFiles } from "./Preview.tsx";
import { Trash, Undo } from "./Trash.tsx";
import type { TrashFacts } from "./trashFacts.vibe";
import { Scan } from "./Scan.tsx";
import { fileRowHeld, moveDestinationParent, selectListedFile } from "./files.vibe";
import { type scan, startScan } from "./scan.vibe";
import { scanDocumentLayer, type ScanLibraryReturn } from "./scan-dialog.ts";
import { From } from "../runtime/index.vibe";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, fillElement, isScreenTargetProtected, reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenDestination, thinScreenReview, thinScreenRowAt } from "../assistant/thin-web-screen.ts";
import { type Answers, commitScreenFolder, prepareScreenFolder } from "./agent.vibe";

export interface FilesProps {
  /** Provides Files and its Trash, `files` of files.vibe, the numbers of the phone's storage and Alpha's time. */
  alpha: Alpha;
  runtime: ManagedRuntime.ManagedRuntime<Machine | TrashMachine | TrashFacts | PreviewMachine | RecentMachine | Opened | Handles | CategoryGroups | Time | Shell | Answers | Layer.Success<typeof scan> | Resident, unknown>;
}

const categories: readonly [Kind, string][] = [["Download", "Downloads"], ["Image", "Images"], ["Video", "Videos"], ["Audio", "Audio"], ["Document", "Documents"]];
const icons: Record<Kind, LucideIcon> = { Folder, Download, Image, Video, Audio: AudioLines, Document: FileText, Pdf: FileText, Other: File };
/** Develop's sort rows: each order both ways, named by what comes first. */
const sorts: readonly [Order, boolean, string, LucideIcon][] = [
  ["ByName", false, "Name A–Z", Type], ["ByName", true, "Name Z–A", Type], ["ByDate", false, "Newest first", Calendar],
  ["ByDate", true, "Oldest first", Calendar], ["BySize", false, "Largest first", HardDrive], ["BySize", true, "Smallest first", HardDrive],
];
/** Develop's Files options: a 220px panel under the header, ringed, with 44px action rows and 48px sort rows. */
const optionsPanel = "w-55 min-w-0 rounded-tile p-1.5 ring-1 ring-border shadow-popup dark:shadow-popup-dark";
const optionRow = "rounded-none px-3.5 py-2";
const sortRow = "min-h-12 rounded-lg px-3 [&_svg]:shrink-0";
/** Develop's browse tools: a text-only dropdown as wide as its words. */
const topRow = "rounded-none";
const shares: readonly [Dest, string][] = [["Chooser", "Share to an app"], ["Email", "Email"], ["Copy", "Copy"]];
const kinds: readonly [Kind | undefined, string][] = [[undefined, "Any kind"], ["Image", "Images"], ["Video", "Videos"], ["Audio", "Audio"], ["Document", "Documents"], ["Pdf", "PDFs"]];
const kindNames: Record<Kind, string> = { Folder: "Folder", Image: "Image", Video: "Video", Audio: "Audio", Document: "Document", Pdf: "PDF", Download: "Download", Other: "File" };
/** A name no folder holds, since it is a path's separator: what asks whether a new name would be taken at all. */
const unnamed = "/";
/** The kind a downloaded or unknown file shows by its name's extension, as develop names and draws it. */
const byExtension: readonly [RegExp, string, LucideIcon][] = [
  [/\.pdf$/i, "PDF", FileText], [/\.(jpe?g|png|gif|webp|heic)$/i, "Image", Image], [/\.(mp4|mov|webm|mkv)$/i, "Video", Video],
  [/\.(mp3|m4a|wav|ogg|aac)$/i, "Audio", AudioLines], [/\.(zip|rar|7z|tar|gz)$/i, "Archive", FileArchive], [/\.(txt|md|docx?|rtf|odt)$/i, "Document", FileText],
];
/** What a listed file is and the icon it shows: "PDF" for a PDF, else its kind. */
function kindOf(item: Item): { name: string; icon: LucideIcon } {
  const found = byExtension.find(([pattern]) => pattern.test(item.name));
  if (found && (item.kind === "Download" || item.kind === "Other" || found[1] === "PDF")) return { name: found[1], icon: found[2] };
  return { name: kindNames[item.kind], icon: icons[item.kind] };
}
/** Develop's empty folder: a large muted icon over one line, well below the header. */
const filesEmpty = "gap-3 px-4 pt-24 pb-4 [&_svg]:size-11";
const changedFully = new Intl.DateTimeFormat(undefined, { year: "numeric", month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
/** What develop's details call an item's type: by its extension where one names it, else by its kind. */
const types: readonly [RegExp, string][] = [
  [/\.pdf$/i, "PDF"], [/\.(jpe?g|png|gif|webp|heic)$/i, "Image"], [/\.(mp4|mov|webm|mkv)$/i, "Video"], [/\.(mp3|m4a|wav|ogg|aac)$/i, "Audio"], [/\.(txt|md|csv|log)$/i, "Text"],
];
function typeOf(item: Item): string {
  if (item.kind === "Folder") return "Folder";
  return types.find(([pattern]) => pattern.test(item.name))?.[1] ?? (item.kind === "Download" ? "File" : kindNames[item.kind]);
}
function dateRange(filter: Filter): string {
  const date = (value: number) => new Date(value).toLocaleDateString();
  if (filter.from === everything.from) return filter.to === everything.to ? "" : `Through ${date(filter.to)}`;
  return filter.to === everything.to ? `Since ${date(filter.from)}` : `${date(filter.from)} – ${date(filter.to)}`;
}
type FolderDraftParent = Pick<FilesState, "sheet" | "picked" | "items"> & { readonly picker: Element; readonly mode: "copy" | "move" };
type Naming =
  | { readonly work: Work; readonly name: string; readonly place: string; readonly destination?: never }
  | { readonly work: "NewFolder"; readonly name: string; readonly place?: never; readonly destination: FolderDraftParent; readonly edits: number };
const changeWords: Record<Work, string> = { NewFolder: "make the folder", Rename: "rename it", MoveTo: "move them", CopyTo: "copy them" };

/** The name the phone's storage gives a number: its volume's name at a volume's root, else the last step of its path. */
function labelOf(runtime: FilesProps["runtime"], handle: number): string {
  return Option.getOrElse(runtime.runSync(Effect.flatMap(Handles, (handles) => handles.label(handle))), () => "…");
}

function parentOf(runtime: FilesProps["runtime"], item: Item) {
  const spot = runtime.runSync(Effect.flatMap(Handles, (handles) => handles.spot(item.id)));
  return Option.map(spot, ({ path }) => parentPath(path));
}

/** A listed item's line under its name: a folder's count, or a file's size, when it changed and, where asked, its folder. */
function summaryOf(runtime: FilesProps["runtime"], item: Item, showFolder: boolean, today: Date): string {
  if (item.kind === "Folder") return itemCount(item.children);
  const folder = showFolder ? Option.map(parentOf(runtime, item), (path) => path || labelOf(runtime, item.volume)) : Option.none();
  return [sized(item.bytes), changedOn(item.revision, today), Option.getOrUndefined(folder)].filter(Boolean).join(" · ");
}

const previewItem = (preview: PreviewState | undefined) => preview !== undefined && showingPreview(preview) ? preview.item : 0;

/** The start of the day `at` falls on: what the list's dates count from, which moves once a day. */
const startOfDay = (at: number) => new Date(at).setHours(0, 0, 0, 0);

/** What the filter form opens with: the filter in force, or nothing once cleared; `from` counts each opening. */
interface FilterDraft {
  readonly text: string;
  readonly kind: Kind | undefined;
  readonly from: number;
  readonly visit: string;
}

/** The filter's text and kind while the owner sets them: typing re-renders only this form, never the listing under it. */
function FilterForm({ draft, read, search, close, bindClose }: {
  readonly draft: FilterDraft;
  readonly read: FilesState["search"];
  readonly search: (wanted: Filter) => void;
  readonly close: () => void;
  readonly bindClose: RefCallback<HTMLButtonElement> | undefined;
}) {
  const [query, setQuery] = useState({ text: draft.text, kind: draft.kind, revision: 0 });
  const offered = bindClose !== undefined;
  // spec/app/files/search.md, "Story: Filter what I see"
  const wanted = { ...everything, text: query.text.trim(), kind: query.kind ?? "Other", anyKind: query.kind === undefined } satisfies Filter;
  const filter = read.filter;
  const settled = offered && read.searching && read.query.status === "Loaded" && read.complete
    && filter.text === wanted.text && filter.kind === wanted.kind && filter.anyKind === wanted.anyKind
    && filter.from === wanted.from && filter.to === wanted.to;
  return (
    <form data-alpha-thin-layer={offered ? "files-filter" : undefined} data-alpha-files-filter-draft={offered ? String(draft.from) : undefined}
      data-alpha-thin-ready={settled ? String(read.query.ticket) : undefined}
      data-alpha-draft-revision={offered ? query.revision : undefined} className="flex shrink-0 flex-col gap-2 px-4 pb-2"
      onSubmit={(event) => { event.preventDefault(); search(wanted); }}>
      <div className="flex gap-2">
        <SearchField aria-label="Filter" data-alpha-thin-control={offered ? "" : undefined} data-screen-value-withheld=""
          value={query.text} onValueChange={(text) => setQuery((was) => ({ ...was, text, revision: was.revision + 1 }))} className="flex-1" />
        <Button type="submit" variant="outline" data-alpha-thin-control={offered ? "files-filter" : undefined}
          data-alpha-thin-ready={offered ? String(read.query.ticket + 1) : undefined}>Apply filter</Button>
        <Button ref={bindClose} type="button" variant="ghost" size="icon" aria-label="Close filter controls"
          data-alpha-thin-control={offered ? "files-library" : undefined} onClick={close}><X /></Button>
      </div>
      <div role="group" aria-label="Kind" className="flex flex-wrap gap-1">
        {kinds.map(([one, name]) => <Chip key={name} pressed={query.kind === one}
          onPressedChange={() => setQuery((was) => ({ ...was, kind: one, revision: was.revision + 1 }))}>{name}</Chip>)}
      </div>
    </form>
  );
}

type FilesMachine = ReturnType<typeof useMachine>;
type LibraryMove = Extract<FilesEvent, { type: "openCategory" | "openVolume" | "openTop" | "openCrumb" }>;
type StorageRow = { readonly kind: "volume"; readonly move: Extract<LibraryMove, { type: "openVolume" }>; readonly index: number; readonly ticket: number };
type BindLibraryMove = (move: LibraryMove | StorageRow) => RefCallback<HTMLButtonElement>;
type LibraryMoveSource = { readonly kind: "library"; readonly move: LibraryMove }
  | StorageRow
  | { readonly kind: "folderPath"; readonly move: Extract<LibraryMove, { type: "openCrumb" }>; readonly path: HTMLElement; readonly handle: number }
  | { readonly kind: "storageMenu"; readonly move: Extract<LibraryMove, { type: "openTop" }>; readonly trigger: () => HTMLButtonElement | null; readonly ticket: number };
type TrashNavigation = { readonly kind: "open" } | { readonly kind: "return"; readonly ticket: number };
const closeTrashEvent = { type: "closeTrash" } as const;
const cancelSelectionEvent = { type: "cancelSelection" } as const;
const selectAllEvent = { type: "selectAll" } as const;
const closeDestinationEvent = { type: "closeMoveTo" } as const;
const closeDetailsEvent = { type: "closeDetails" } as const;
const closeShareEvent = { type: "closeShare" } as const;
const refreshEvent = { type: "refresh" } as const;
const openTopEvent = { type: "openTop" } as const;
const emptySelectionLayer = "files-selection-empty";
const singleSelectionLayer = "files-selection-single";
const selectedDetailsLayer = "files-selection-details";
const trashMoveLayer = "files-trash-move-review";
const selectedDetailsDialog = `[role='dialog'][data-alpha-thin-layer='${selectedDetailsLayer}']`;
const destinationLayers = { copy: "files-copy-to", move: "files-move-to" } as const;
const shareLayer = "files-share";
const shareDialog = `[role='dialog'][data-alpha-thin-layer='${shareLayer}']`;
const destinationFolderDraftLayer = "files-destination-folder-draft";
type ListingDisplay = Pick<FilesState, "layout" | "order" | "reversed">;
type Sort = Pick<ListingDisplay, "order" | "reversed">;
type ListingChange = { readonly kind: "layout"; readonly layout: ListingDisplay["layout"]; readonly rows: number }
  | { readonly kind: "sort"; readonly sort: Sort; readonly rows: readonly Item[] };

function libraryPlaceKey(state: FilesState): string {
  return state.inCategory ? `cat:${state.category}` : state.trail.join(",");
}

function libraryVisit(state: FilesState): string {
  const place = libraryPlaceKey(state);
  return JSON.stringify([place, state.listing.ticket, place === "" ? state.storage.ticket : undefined]);
}

function refreshReadVisit(state: FilesState): string {
  return JSON.stringify([libraryPlaceKey(state), state.trail.length === 0 ? state.storage.ticket : state.listing.ticket]);
}

function libraryReadAllowed(state: FilesState): boolean {
  return freeForDirectRead(state) && finding(state.search) === "NoFilter";
}

function settledLibrary(state: FilesState): boolean {
  const shown = browse(state);
  return libraryReadAllowed(state) && (shown === "Showing" || (shown === "AtTop" && state.storage.status === "Loaded"));
}

function failedFilesHome(state: FilesState): boolean {
  return browse(state) === "AtTop" && state.storage.status === "Failed" && libraryReadAllowed(state);
}

function failedFolderListing(state: FilesState): boolean {
  return !state.inCategory && !state.handed && state.trail.length > 1 && browse(state) === "Unreachable" && libraryReadAllowed(state);
}

function backThroughLibrary(state: FilesState): LibraryMove | undefined {
  const layer = backLayer(state);
  if (layer === "TopLayer") return openTopEvent;
  if (layer === "UpLayer") return { type: "openCrumb", depth: state.trail.length - 1 };
  return undefined;
}

function takesLibraryMove(state: FilesState, move: LibraryMove): boolean {
  if (!settledLibrary(state) || !enabled(state, move, "Owner")) return false;
  if (move.type === "openVolume") return state.volumes[0]?.id === move.target;
  if (move.type === "openCategory") return true;
  const back = backThroughLibrary(state);
  return move.type === "openTop" ? back?.type === "openTop" : back?.type === "openCrumb" && back.depth === move.depth;
}

function canBrowseStorage(state: FilesState): boolean {
  return !state.inCategory && !state.handed && backLayer(state) === "UpLayer" && state.storage.status === "Loaded"
    && settledLibrary(state) && enabled(state, openTopEvent, "Owner");
}

function filesOptionsMenu(item: HTMLElement, library: HTMLElement, trigger: HTMLButtonElement | null): Element | undefined {
  const menu = item.closest(":is([role='menu'],[role='dialog'][data-alpha-menu-dialog])[data-alpha-thin-layer='files-options']");
  return menu?.id && trigger && library.contains(trigger) && trigger.getAttribute("aria-expanded") === "true"
    && trigger.getAttribute("aria-controls") === menu.id ? menu : undefined;
}

const libraryRowPresses = new WeakMap<HTMLButtonElement, () => void>();

function libraryRowClick(move: LibraryMove, tell: FileLayersProps["tell"]): ComponentProps<"button">["onClick"] {
  return (event) => {
    const button = event.currentTarget;
    const prepared = event.isTrusted ? undefined : libraryRowPresses.get(button);
    libraryRowPresses.delete(button);
    if (prepared === undefined) tell(move);
    else prepared();
  };
}

function bindLibraryMove({ element, from, runtime, currentLibrary, sourceVisit }: {
  element: HTMLElement;
  from: LibraryMoveSource;
  runtime: FilesProps["runtime"];
  currentLibrary: () => HTMLDivElement | null;
  sourceVisit: string;
}) {
  const { move } = from;
  return thinScreenDestination(element, () => {
    const source = currentLibrary();
    const before = runtime.runSync(Effect.flatMap(Machine, (files) => files.get()));
    if (source === null) return undefined;
    const keepsSource = (live: FilesState) => currentLibrary() === source
      && source.dataset.alphaFilesNavigation === sourceVisit && libraryVisit(live) === sourceVisit;
    if (!keepsSource(before)) return undefined;
    const frame = source.parentElement;
    const menu = from.kind === "storageMenu" ? filesOptionsMenu(element, source, from.trigger()) : undefined;
    let accepted = false;
    if (from.kind === "library") {
      if (!source.contains(element) || !takesLibraryMove(before, move)) return undefined;
    } else if (from.kind === "folderPath" || from.kind === "volume") {
      const group = element.parentElement;
      if (!(element instanceof HTMLButtonElement) || !group) return undefined;
      const current = (live: FilesState) => {
        if (!keepsSource(live) || element.parentElement !== group || element.disabled
          || !settledLibrary(live) || !enabled(live, move, "Owner")) return false;
        if (from.kind === "volume") return source.contains(group) && group.matches('[role="group"][aria-label="Storage"]')
          && !isScreenTargetProtected(element) && browse(live) === "AtTop" && live.storage.ticket === from.ticket
          && live.volumes[from.index]?.id === from.move.target && thinScreenRowAt(group, element, from.index);
        const { depth } = from.move;
        return group === from.path && group.parentElement === source && !live.inCategory && !live.handed
          && live.trail[depth - 1] === from.handle && thinScreenRowAt(group, element, depth - 1);
      };
      if (!current(before)) return undefined;
      libraryRowPresses.set(element, () => {
        void runtime.runPromiseExit(Effect.flatMap(Machine, (files) => files.send(move, From.owner, current)))
          .then((result) => { accepted = Exit.isSuccess(result); });
      });
    } else if (!frame || !menu || !canBrowseStorage(before) || before.storage.ticket !== from.ticket) {
      return undefined;
    }
    const destination = libraryVisit(step(before, move, "Owner").state);
    return (anchor) => {
      if (anchor !== currentLibrary() || anchor.getAttribute("data-alpha-files-navigation") !== destination) return false;
      const after = runtime.runSync(Effect.flatMap(Machine, (files) => files.get()));
      if (!settledLibrary(after) || libraryVisit(after) !== destination) return false;
      if (from.kind === "folderPath") return accepted && anchor === source && from.path.parentElement === anchor
        && from.path.querySelector(":scope > [aria-current='location']") !== null;
      if (from.kind === "volume") return accepted && anchor.parentElement === frame && !source.isConnected
        && after.storage.ticket === from.ticket && after.volumes[from.index]?.id === from.move.target
        && !after.inCategory && after.trail.length === 1 && after.trail[0] === from.move.target
        && anchor.querySelector('nav[aria-label="Folder path"] > [aria-current="location"]') !== null;
      return from.kind === "library" || (anchor.parentElement === frame && !source.isConnected && !menu?.isConnected
        && after.storage.ticket === from.ticket && anchor.querySelector('[role="group"][aria-label="Categories"]') !== null);
    };
  }, JSON.stringify([sourceVisit, from.kind, move, "ticket" in from ? from.ticket : undefined, from.kind === "volume" ? from.index : undefined]),
  from.kind === "folderPath" || from.kind === "volume" ? "read" : undefined);
}

function bindTrashNavigation({ element, move, runtime, homeVisit }: {
  element: HTMLButtonElement;
  move: TrashNavigation;
  runtime: FilesProps["runtime"];
  homeVisit: string;
}) {
  const current = () => runtime.runSync(Effect.all({
    files: Effect.flatMap(Machine, (files) => files.get()),
    trash: Effect.flatMap(TrashMachine, (trash) => trash.get()),
  }));
  return thinScreenDestination(element, () => {
    const page = element.closest("[data-alpha-shell-page]");
    const before = current();
    const home = before.files.trash ? closeTrash(before.files, "Owner") : before.files;
    if (page === null || !settledLibrary(home) || libraryVisit(home) !== homeVisit) return undefined;
    if (move.kind === "open") {
      const source = element.closest("[data-alpha-files-navigation]");
      if (source?.getAttribute("data-alpha-files-navigation") !== homeVisit
        || !canOpenTrash(before.files, "Owner") || trashBusy(before.trash) || !canEnterTrash(before.trash, true, "Phone")) return undefined;
      const ticket = enterTrash(before.trash, true, "Phone").state.listing.ticket;
      return (anchor) => {
        if (anchor.closest("[data-alpha-shell-page]") !== page || anchor.getAttribute("data-alpha-files-trash-read") !== String(ticket)) return false;
        const after = current();
        return trashShows(after.files) && libraryVisit(after.files) === homeVisit
          && ordinaryTrash(after.trash) && after.trash.listing.ticket === ticket;
      };
    }
    const source = element.closest("[data-alpha-files-trash-read]");
    if (source?.getAttribute("data-alpha-files-trash-read") !== String(move.ticket)
      || !trashShows(before.files) || !ordinaryTrash(before.trash) || before.trash.listing.ticket !== move.ticket) return undefined;
    return (anchor) => {
      if (anchor.closest("[data-alpha-shell-page]") !== page || anchor.getAttribute("data-alpha-files-navigation") !== homeVisit) return false;
      const after = current();
      return !after.files.trash && settledLibrary(after.files) && libraryVisit(after.files) === homeVisit
        && !after.trash.open && after.trash.listing.ticket === move.ticket;
    };
  }, JSON.stringify([homeVisit, move]));
}

function orderItems(items: readonly Item[], { order, reversed }: Sort): Item[] {
  return items.toSorted((a, b) => (ahead(order, reversed, a, b) ? -1 : ahead(order, reversed, b, a) ? 1 : 0));
}

function sortSetting({ order, reversed }: Sort): string {
  return `${order}:${reversed}`;
}

function displaysListing(listing: Element, display: ListingDisplay): boolean {
  return listing.getAttribute("data-alpha-files-layout") === display.layout
    && listing.getAttribute("data-alpha-files-sort") === sortSetting(display)
    && listing.ownerDocument.defaultView?.getComputedStyle(listing).display === (display.layout === "Grid" ? "grid" : "block");
}

function listingDisplayVisit(state: FilesState): string | undefined {
  return !state.trash && browse(state) === "Showing" && !state.sheet.open && state.picked.length === 0
    ? JSON.stringify([libraryVisit(state), state.layout, state.order, state.reversed]) : undefined;
}

function selectedFolderVisit(state: FilesState): string | undefined {
  if (state.inCategory || backLayer(state) !== "SelectionLayer" || browse(state) !== "Showing") return undefined;
  const returned = step(state, cancelSelectionEvent, "Owner").state;
  return settledLibrary(returned) ? listingDisplayVisit(returned) : undefined;
}

function destinationReturnVisit(state: FilesState): string | undefined {
  if (!state.sheet.open) return undefined;
  return selectedFolderVisit(step(state, closeDestinationEvent, "Owner").state);
}

function destinationRead(sheet: FilesState["sheet"]): string | undefined {
  const settled = sheet.trail.length === 0 ? "Idle" : "Loaded";
  return sheet.reading.status === settled ? `${settled}:${sheet.reading.ticket}` : undefined;
}

function shareReturn(state: FilesState): FilesState | undefined {
  if (backLayer(state) !== "ShareLayer" || state.change.asker !== 0 || state.change.clash.showing) return undefined;
  const returned = step(state, closeShareEvent, "Owner").state;
  return backLayer(returned) === "SelectionLayer" && browse(returned) === "Showing" ? returned : undefined;
}

function selectedDetailsVisit(state: FilesState): string | undefined {
  return state.details !== 0 && state.picked.length === 1 && state.picked[0] === state.details
    ? selectedFolderVisit(step(state, closeDetailsEvent, "Owner").state) : undefined;
}

function heldSelectionRows(library: HTMLElement, before: FilesState) {
  const listing = library.querySelector('[aria-label="Listed"][data-alpha-files-layout]');
  if (!listing || !displaysListing(listing, before)) return undefined;
  const rows = Array.from(listing.children);
  const marked = Array.from(listing.querySelectorAll('button[aria-pressed="true"]'));
  if (marked.length !== before.picked.length) return undefined;
  return (after: FilesState, selection: "clear" | "empty" | "keep" | "all") => {
    if (!library.contains(listing) || after.items !== before.items || !displaysListing(listing, after)
      || listing.children.length !== rows.length || !rows.every((row, index) => listing.children[index] === row)) return false;
    if (selection === "clear") return listing.querySelector("button[aria-pressed]") === null;
    const retained = listing.querySelectorAll('button[aria-pressed="true"]');
    if (selection === "empty") return retained.length === 0 && rows.every((row) => row.querySelector('button[aria-pressed="false"]') !== null);
    if (selection === "all") return retained.length === after.items.length && rows.length === retained.length
      && rows.every((row) => row.querySelector('button[aria-pressed="true"]') !== null);
    return retained.length === marked.length && marked.every((row, index) => retained[index] === row);
  };
}

function folderListingVisit(state: FilesState): string | undefined {
  return !state.inCategory && state.items.length > 0 ? listingDisplayVisit(state) : undefined;
}

function emptySelectionFolderVisit(state: FilesState): string | undefined {
  const layer = backLayer(state);
  const volume = layer === "TopLayer" && state.trail.length === 1 && !state.partial;
  return !state.handed && (layer === "UpLayer" || volume) && settledLibrary(state) ? folderListingVisit(state) : undefined;
}

function bindListingDisplay({ element, runtime, currentLibrary, source, change }: {
  element: HTMLDivElement;
  runtime: FilesProps["runtime"];
  currentLibrary: () => HTMLDivElement | null;
  source: { state: FilesState; visit: string; filterVisit: string };
  change: ListingChange;
}) {
  const visitFor = change.kind === "layout" ? listingDisplayVisit : folderListingVisit;
  const target = { ...source.state, ...(change.kind === "layout" ? { layout: change.layout } : change.sort) };
  const rowCount = change.kind === "layout" ? change.rows : change.rows.length;
  const expectedVisit = visitFor(target);
  if (expectedVisit === undefined) return undefined;
  return thinScreenDestination(element, () => {
    const library = currentLibrary();
    const listing = library?.querySelector(grouped(source.state)
      ? '[aria-label="Folders"][data-alpha-files-layout]' : '[aria-label="Listed"][data-alpha-files-layout]');
    const before = runtime.runSync(Effect.flatMap(Machine, (files) => files.get()));
    if (!library || !listing || library.dataset.alphaThinReady !== source.filterVisit || visitFor(before) !== source.visit
      || finding(before.search) !== "NoFilter" || before.items !== source.state.items || !displaysListing(listing, before)
      || listing.children.length !== rowCount) return undefined;
    const beforeRows = Array.from(listing.children);
    let expected: readonly (Element | undefined)[] = beforeRows;
    if (change.kind === "sort") {
      const rows = new Map(change.rows.map(({ id }, index) => [id, beforeRows[index]]));
      expected = orderItems(before.items, target).map(({ id }) => rows.get(id));
    }
    return (anchor) => {
      if (anchor !== library || currentLibrary() !== library || library.dataset.alphaThinReady !== source.filterVisit || !library.contains(listing)) return false;
      const after = runtime.runSync(Effect.flatMap(Machine, (files) => files.get()));
      return after.items === before.items && visitFor(after) === expectedVisit && finding(after.search) === "NoFilter"
        && displaysListing(listing, target) && listing.children.length === expected.length
        && expected.every((row, index) => row === listing.children[index]);
    };
  }, JSON.stringify([source.visit, expectedVisit]));
}

function appliedFilterTicket({ search }: FilesState): number | undefined {
  return search.searching && search.query.status === "Loaded" && search.asker === 0 ? search.query.ticket : undefined;
}

function bindFilterDestination({ element, libraryRef, filterVisit, target, nextDraft }: {
  element: HTMLElement;
  libraryRef: RefObject<HTMLDivElement | null>;
  filterVisit: string;
  target: "form" | "library";
  nextDraft: number;
}) {
  return thinScreenDestination(element, () => {
    const library = libraryRef.current;
    if (library?.dataset.alphaThinReady !== filterVisit) return undefined;
    return (anchor) => libraryRef.current === library && library.dataset.alphaThinReady === filterVisit
      && (target === "library" ? anchor === library : library.contains(anchor) && anchor.getAttribute("data-alpha-files-filter-draft") === String(nextDraft));
  });
}

function bindClearFilter({ element, runtime, currentLibrary, listingVisit, filterVisit, filterTicket }: {
  element: HTMLButtonElement;
  runtime: FilesProps["runtime"];
  currentLibrary: () => HTMLDivElement | null;
  listingVisit: string;
  filterVisit: string;
  filterTicket: number;
}) {
  return thinScreenDestination(element, () => {
    const library = currentLibrary();
    const before = runtime.runSync(Effect.flatMap(Machine, (files) => files.get()));
    if (!library?.contains(element) || library.dataset.alphaThinReady !== filterVisit
      || folderListingVisit(before) !== listingVisit || appliedFilterTicket(before) !== filterTicket) return undefined;
    return (anchor) => {
      if (anchor !== library || currentLibrary() !== library || library.dataset.alphaThinReady !== filterVisit || element.isConnected) return false;
      const after = runtime.runSync(Effect.flatMap(Machine, (files) => files.get()));
      const listing = library.querySelector("[data-alpha-files-layout]");
      return finding(after.search) === "NoFilter" && after.search.query.ticket === filterTicket && after.items === before.items
        && folderListingVisit(after) === listingVisit && listing?.children.length === before.items.length
        && listing.getAttribute("data-alpha-files-layout") === before.layout;
    };
  }, JSON.stringify([listingVisit, filterTicket]));
}

interface ListingProps {
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly sorted: readonly Item[];
  readonly marks: ReadonlySet<Item["id"]>;
  readonly selecting: boolean;
  /** The start of Alpha's today, which each file's date is written against. */
  readonly day: number;
  readonly can: FilesMachine["can"];
  readonly send: FilesMachine["send"];
  readonly hold: (held: () => void) => () => void;
  readonly folderNavigation?: { readonly library: RefObject<HTMLDivElement | null>; readonly visit: string; readonly standalone: boolean };
}

type ListedSource = Pick<ListingProps, "runtime" | "state" | "folderNavigation">;
type ListedOpen =
  | { readonly item: Item; readonly action: Extract<FilesEvent, { type: "openFolder" | "view" }> }
  | { readonly group: CategoryGroup; readonly action: Extract<FilesEvent, { type: "openCategoryGroup" }> };
const maxListedPosition = 999_999_999;
const listedPreviewNames = {
  Pdf: { name: "PDF", layer: "files-preview" },
  Image: { name: "image", layer: "files-preview" },
  Text: { name: "text", layer: "files-preview" },
  Audio: { name: "audio", layer: "files-preview-audio" },
  Video: { name: "video", layer: "files-preview-video" },
} satisfies Record<ListedPreviewKind, { readonly name: string; readonly layer: string }>;

const listedPresses = new WeakMap<HTMLButtonElement, () => Promise<void>>();
const noGroups: readonly CategoryGroup[] = [];

function readGroups(runtime: FilesProps["runtime"], ticket: number) {
  return runtime.runSync(Effect.flatMap(CategoryGroups, (groups) => groups.read(ticket)));
}

function listedTextFiles(runtime: FilesProps["runtime"], ticket: number) {
  return runtime.runSync(Effect.flatMap(Handles, (handles) => handles.plainText(ticket)));
}

function captureListedOpen(button: HTMLButtonElement, { runtime, state, folderNavigation }: ListedSource, position: number, target: ListedOpen) {
  if (folderNavigation === undefined) return undefined;
  const { library, visit, standalone } = folderNavigation;
  const open = target.action;
  const source = library.current;
  const listing = button.closest("[data-alpha-files-layout]");
  const row = button.closest("[data-alpha-thin-row]");
  if (source === null || listing === null || row === null) return undefined;
  const current = (live: FilesState) => library.current === source && source.contains(listing)
    && listing.contains(button) && row.contains(button) && !button.disabled && !isScreenTargetProtected(button)
    && source.dataset.alphaFilesNavigation === visit && libraryVisit(live) === visit
    && !live.handed && !live.partial && settledLibrary(live)
    && live.items === state.items && live.layout === state.layout && sortSetting(live) === sortSetting(state)
    && ("group" in target
      ? grouped(live) && displaysListing(listing, live) && readGroups(runtime, live.listing.ticket)[position] === target.group
      : !live.inCategory && orderItems(live.items, live)[position] === target.item)
    && thinScreenRowAt(listing, row, position)
    && enabled(live, open, "Owner");
  const before = readFilesState(runtime);
  if (!current(before)) return undefined;
  if (open.type === "view") {
    const item = open.file;
    const kind = listedPreviewKind(item, listedTextFiles(runtime, before.listing.ticket));
    if (kind === undefined) return undefined;
    let viewer: number | undefined;
    return {
      async open() {
        viewer = await runtime.runPromise(viewListedPreview(open.file, Effect.sync(() => current(readFilesState(runtime)))));
      },
      arrived(anchor: Element) {
        if (viewer === undefined) return false;
        const { shown, content } = runtime.runSync(Effect.gen(function* () {
          const shown = yield* Effect.flatMap(PreviewMachine, (preview) => preview.get());
          const content = yield* Effect.flatMap(Opened, (opened) => opened.content());
          return { shown, content };
        }));
        return shown.viewer === viewer && shown.item === item.id && shown.revision === item.revision
          && (kind !== "Text" || (content.listedText?.ticket === before.listing.ticket && source.isConnected
            && source.dataset.alphaThinReady === visit && library.current === source && source.contains(row)))
          && listedPreviewDrawn(anchor, shown, kind, content);
      },
    };
  }
  const destination = libraryVisit(step(before, open, "Owner").state);
  let accepted = false;
  return {
    async open() {
      const result = await runtime.runPromiseExit(Effect.flatMap(Machine, (files) => files.send(open, From.owner, current)));
      accepted = Exit.isSuccess(result);
    },
    arrived(anchor: Element) {
      if (!accepted || source !== library.current || (standalone ? anchor !== source : !anchor.contains(source))
        || source.dataset.alphaFilesNavigation !== destination) return false;
      const after = readFilesState(runtime);
      return settledLibrary(after) && libraryVisit(after) === destination
        && (open.type !== "openCategoryGroup" || (!after.partial
          && source.querySelector('nav[aria-label="Folder path"] > [aria-current="location"]') !== null));
    },
  };
}

function bindListedOpen(button: HTMLButtonElement, props: ListedSource, position: number, target: ListedOpen) {
  if (!props.folderNavigation) return undefined;
  if (!props.folderNavigation.standalone) return bindScreenControlVisit(button, props.folderNavigation);
  const source = "group" in target ? props.folderNavigation
    : JSON.stringify([props.folderNavigation.visit, props.state.layout, sortSetting(props.state), position, target.item.id, target.item.revision]);
  return thinScreenDestination(button, () => {
    const pending = captureListedOpen(button, props, position, target);
    if (pending === undefined) return undefined;
    listedPresses.set(button, () => pending.open());
    return (anchor) => pending.arrived(anchor);
  }, source, "read");
}

function listedClick(props: ListedSource, position: number, target: ListedOpen | undefined, owner: () => void): ComponentProps<typeof FilesRow>["onClick"] {
  return (event) => {
    const button = event.currentTarget;
    const prepared = event.isTrusted ? undefined : listedPresses.get(button);
    listedPresses.delete(button);
    if (prepared !== undefined) { void prepared(); return; }
    if (target !== undefined && claimScreenPress(button, async () => {
      const pending = captureListedOpen(button, props, position, target);
      if (pending === undefined) return false;
      await pending.open();
      return { destination: "same-view", confirmed: () => {
        const shown = seeScreen(button.ownerDocument)?.root;
        return shown !== undefined && pending.arrived(shown);
      } };
    })) return;
    owner();
  };
}

/** What a folder or category lists, re-rendered only when the listing, the marks or the machine change, never for a draft or a dialog of Files. */
const Listing = memo(function Listing(props: ListingProps) {
  const { runtime, state, sorted, marks, selecting, day, can, send, hold, folderNavigation } = props;
  const owner = <E extends Parameters<typeof can>[0]>(event: E) => can(event, "Owner");
  const tell = <E extends Parameters<typeof send>[0]>(event: E) => void send(event, From.owner);
  const grid = state.layout === "Grid";
  const today = new Date(day);
  const showFolder = state.inCategory && state.category !== "Download";
  const plainText = listedTextFiles(runtime, state.listing.ticket);
  return (
    <div role="group" aria-label="Listed" data-alpha-files-layout={state.layout} data-alpha-files-sort={sortSetting(state)} className={grid ? "grid grid-cols-3 gap-2" : undefined}>
      {sorted.map((item, position) => {
        const toggle = { type: "toggle", target: item.id } as const;
        const open = item.kind === "Folder" ? ({ type: "openFolder", target: item.id } as const) : ({ type: "view", file: item } as const);
        const selectable = owner(toggle);
        const selected = marks.has(item.id);
        const { icon, name: kind } = kindOf(item);
        const detail = summaryOf(runtime, item, showFolder, today);
        const action = selecting ? toggle : open;
        const canClick = owner(action);
        const preview = listedPreviewKind(item, plainText);
        const privateMedia = preview !== undefined && preview !== "Pdf";
        const listedTarget = action.type === "openFolder" ? { name: "folder", layer: "files-library" }
          : action.type === "view" && preview !== undefined ? listedPreviewNames[preview] : undefined;
        const offered = folderNavigation !== undefined && position < maxListedPosition && canClick
          && (folderNavigation.standalone || privateMedia) && listedTarget !== undefined && action.type !== "toggle"
          ? { item, action, target: listedTarget } : undefined;
        const label = offered === undefined ? undefined : `Open ${offered.target.name} in position ${position + 1}`;
        const onClick = canClick ? listedClick(props, position, offered, () => tell(action)) : undefined;
        return (
          <div key={item.id} data-alpha-thin-row={folderNavigation === undefined ? undefined : ""} className={cn("group relative min-w-0", !grid && "[contain-intrinsic-size:auto_4rem] [content-visibility:auto] focus-within:[content-visibility:visible]")}>
            <FilesRow
              layout={grid ? "tile" : "row"}
              aria-label={item.name}
              aria-description={[kind, detail].filter(Boolean).join(" · ")}
              data-screen-label={label}
              data-screen-withheld={privateMedia && offered === undefined ? "" : undefined}
              data-screen-fully-visible={offered === undefined ? undefined : ""}
              data-screen-press-receipt={offered !== undefined && !folderNavigation?.standalone ? "" : undefined}
              data-alpha-thin-control={offered?.target.layer}
              ref={offered === undefined ? undefined : (button) => button === null ? undefined : bindListedOpen(button, props, position, offered)}
              withholdDetails={privateMedia}
              name={item.name}
              detail={detail}
              icon={createElement(icon)}
              chosen={selecting ? selected : undefined}
              disabled={!onClick}
              onClick={onClick}
              hold={hold}
              onHold={selectable ? () => void runtime.runPromise(selectListedFile(item.id)) : undefined}
            />
            {selectable && !selecting && <Checkbox aria-label={`Select ${item.name}`} data-screen-withheld={privateMedia ? "" : undefined} checked={false} className={`pointer-events-none absolute right-3 min-h-6 min-w-6 rounded-full opacity-0 group-hover:pointer-events-auto group-hover:opacity-100 focus-visible:pointer-events-auto focus-visible:opacity-100 ${grid ? "top-3" : "top-1/2 -translate-y-1/2"}`} onCheckedChange={() => tell(toggle)} />}
          </div>
        );
      })}
    </div>
  );
});

function readFilesState(runtime: FilesProps["runtime"]) {
  return runtime.runSync(Effect.flatMap(Machine, (files) => files.get()));
}

function bindFilesStartSelection({ item, libraryRef, toolsRef, runtime, state, navigationVisit, chooseVisit, firstListed }: {
  readonly item: HTMLDivElement | null;
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly toolsRef: RefObject<HTMLButtonElement | null>;
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly navigationVisit: string | undefined;
  readonly chooseVisit: string | undefined;
  readonly firstListed: Item | undefined;
}) {
  if (!item || chooseVisit === undefined || firstListed === undefined) return;
  return thinScreenDestination(item, () => {
    const library = libraryRef.current;
    const before = readFilesState(runtime);
    if (!library || library.dataset.alphaFilesNavigation !== navigationVisit || emptySelectionFolderVisit(before) !== chooseVisit
      || before.items !== state.items || !enabled(before, { type: "toggle", target: firstListed.id }, "Owner")) return undefined;
    const menu = filesOptionsMenu(item, library, toolsRef.current);
    const rows = heldSelectionRows(library, before);
    if (!menu || !rows?.(before, "clear")) return undefined;
    return (anchor) => {
      const after = readFilesState(runtime);
      return anchor === library && libraryRef.current === library && !menu.isConnected
        && library.querySelector('button[data-screen-label="Cancel selection"]') !== null
        && emptySelectionFolderVisit(after) === chooseVisit && rows(after, "empty");
    };
  }, chooseVisit);
}

function bindFilesRefresh({ element, kind, visit, libraryRef, toolsRef, runtime }: {
  readonly element: HTMLElement | null;
  readonly kind: "menu" | "retry";
  readonly visit: string;
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly toolsRef: RefObject<HTMLButtonElement | null>;
  readonly runtime: FilesProps["runtime"];
}) {
  if (!element) return;
  return thinScreenDestination(element, () => {
    const source = element.closest(kind === "retry" ? "[data-alpha-files-storage-retry]" : "[role='menu'][data-alpha-thin-layer='files-options']");
    const library = libraryRef.current;
    const viewport = library?.querySelector("[data-alpha-files-refresh-read]");
    const before = readFilesState(runtime);
    if (!source || !library || viewport?.getAttribute("data-alpha-files-refresh-read") !== visit || before.inCategory
      || !enabled(before, refreshEvent, "Owner") || refreshReadVisit(before) !== visit) return undefined;
    const folderFailure = failedFolderListing(before) ? viewport.querySelector("[data-alpha-files-folder-failure]") : null;
    if (kind === "retry" ? !viewport.contains(source) || !failedFilesHome(before) : !settledLibrary(before) && folderFailure === null) return undefined;
    if (folderFailure !== null && filesOptionsMenu(element, library, toolsRef.current) !== source) return undefined;
    const next = refreshReadVisit(step(before, refreshEvent, "Owner").state);
    if (next === visit) return undefined;
    return (anchor) => {
      const after = readFilesState(runtime);
      return anchor === library && libraryRef.current === library && !source.isConnected && library.contains(viewport)
        && (folderFailure === null || !folderFailure.isConnected)
        && viewport.getAttribute("data-alpha-files-refresh-read") === next && !after.inCategory
        && settledLibrary(after) && refreshReadVisit(after) === next;
    };
  }, visit, "read");
}

function bindFilesCancelSelection({ element, libraryRef, runtime, state, cancelSelectionVisit, emptySelectionVisit, selectionLayer, filterVisit }: {
  readonly element: HTMLButtonElement | null;
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly cancelSelectionVisit: string | undefined;
  readonly emptySelectionVisit: string | undefined;
  readonly selectionLayer: string;
  readonly filterVisit: string;
}) {
  if (!element || cancelSelectionVisit === undefined) return;
  const empty = emptySelectionVisit !== undefined;
  return thinScreenDestination(element, () => {
    const library = libraryRef.current;
    const before = readFilesState(runtime);
    const liveVisit = empty ? emptySelectionFolderVisit(before) : selectedFolderVisit(before);
    if (!library?.contains(element) || library.dataset.alphaThinLayer !== selectionLayer || liveVisit !== cancelSelectionVisit
      || before.items !== state.items || before.picked !== state.picked) return undefined;
    const rows = heldSelectionRows(library, before);
    if (!rows || (empty && !rows(before, "empty"))) return undefined;
    return (anchor) => {
      const after = readFilesState(runtime);
      return anchor === library && libraryRef.current === library && !element.isConnected
        && library.dataset.alphaFilesNavigation === filterVisit && settledLibrary(after) && listingDisplayVisit(after) === cancelSelectionVisit
        && rows(after, "clear");
    };
  }, state.picked);
}

function bindFilesSelectAll({ button, libraryRef, runtime, state, selectAllVisit, emptySelectionVisit, selectionLayer }: {
  readonly button: HTMLButtonElement | null;
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly selectAllVisit: string | undefined;
  readonly emptySelectionVisit: string | undefined;
  readonly selectionLayer: string;
}) {
  if (!button || selectAllVisit === undefined) return;
  return thinScreenDestination(button, () => {
    const library = libraryRef.current;
    const before = readFilesState(runtime);
    const liveVisit = emptySelectionVisit === undefined ? selectedFolderVisit(before) : emptySelectionFolderVisit(before);
    if (!library?.contains(button) || library.dataset.alphaThinLayer !== selectionLayer || liveVisit !== selectAllVisit
      || before.partial || before.handed || before.items !== state.items || before.picked !== state.picked
      || !enabled(before, selectAllEvent, "Owner")) return undefined;
    const expected = step(before, selectAllEvent, "Owner").state.picked;
    const rows = heldSelectionRows(library, before);
    if (!rows || expected.length <= before.picked.length || expected.length !== before.items.length) return undefined;
    return (anchor) => {
      const after = readFilesState(runtime);
      return anchor === library && libraryRef.current === library && library.contains(button)
        && !button.hasAttribute("data-alpha-thin-control") && !after.partial && selectedFolderVisit(after) === selectAllVisit
        && after.picked.length === expected.length && after.picked.every((id, index) => id === expected[index]) && rows(after, "all");
    };
  }, state.picked);
}

function captureFilesDestination({ button, libraryRef, runtime, state, destinationLayer, returnVisit }: {
  readonly button: HTMLButtonElement;
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly destinationLayer: "files-copy-to" | "files-move-to";
  readonly returnVisit: string | undefined;
}) {
  const selector = `[role='dialog'][data-alpha-thin-layer='${destinationLayer}']`;
  const dialog = button.closest(selector);
  const library = libraryRef.current;
  if (returnVisit === undefined || !dialog?.contains(button) || !library || !dialog.querySelector('[role="group"][aria-label="Folders"]')) return undefined;
  const rows = heldSelectionRows(library, state);
  if (!rows) return undefined;
  const keepsSelection = (current: FilesState) => libraryRef.current === library && current.picked === state.picked && rows(current, "keep");
  const current = (before: FilesState) => button.closest(selector) === dialog
    && seeScreen(button.ownerDocument)?.root === dialog && before.sheet === state.sheet && destinationReturnVisit(before) === returnVisit && keepsSelection(before);
  if (!current(readFilesState(runtime))) return undefined;
  return { dialog, library, current, keepsSelection };
}

function captureFilesCloseShare({ button, libraryRef, runtime, state, filterVisit }: {
  readonly button: HTMLButtonElement;
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly filterVisit: string;
}) {
  const dialog = button.closest(shareDialog);
  const library = libraryRef.current;
  if (!dialog || !library) return undefined;
  const rows = heldSelectionRows(library, state);
  if (!rows) return undefined;
  const keepsSelection = (current: FilesState) => libraryRef.current === library
    && current.items === state.items && current.picked === state.picked && rows(current, "keep")
    && library.dataset.alphaThinReady === filterVisit && libraryVisit(current) === filterVisit;
  const current = (before: FilesState) => button.closest(shareDialog) === dialog && seeScreen(button.ownerDocument)?.root === dialog
    && before.change.panel === state.change.panel && before.change.sharing === state.change.sharing
    && shareReturn(before) !== undefined && keepsSelection(before);
  if (!current(readFilesState(runtime))) return undefined;
  const arrived = (anchor: Element) => {
    const after = readFilesState(runtime);
    return anchor === library && !dialog.isConnected && after.change.panel === 0
      && after.change.sending === state.change.sending && keepsSelection(after) && backLayer(after) === "SelectionLayer";
  };
  return { library, current, arrived };
}

function captureFilesSelectedDetails({ button, operation, visit, libraryRef, selectedDetailsRef, runtime, state, filterVisit, detailsEvent }: {
  readonly button: HTMLButtonElement;
  readonly operation: "open" | "close";
  readonly visit: string;
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly selectedDetailsRef: RefObject<HTMLDivElement | null>;
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly filterVisit: string;
  readonly detailsEvent: { readonly type: "showDetails"; readonly target: number } | undefined;
}) {
  const library = libraryRef.current;
  const before = readFilesState(runtime);
  if (!detailsEvent || !library || library.dataset.alphaThinReady !== filterVisit || before.items !== state.items
    || before.picked !== state.picked || before.picked[0] !== detailsEvent.target) return undefined;
  const dialog = selectedDetailsRef.current;
  const rows = heldSelectionRows(library, before);
  if (!rows) return undefined;
  const keepsSelection = (current: FilesState) => libraryRef.current === library && current.picked === before.picked && rows(current, "keep");
  const current = (source: FilesState) => dialog !== null && selectedDetailsRef.current === dialog && dialog.contains(button)
    && dialog.matches(selectedDetailsDialog) && seesDetails(dialog) && seeScreen(button.ownerDocument)?.root === dialog
    && keepsSelection(source) && selectedDetailsVisit(source) === visit;
  if (operation === "open" ? !library.contains(button) || selectedFolderVisit(before) !== visit || !enabled(before, detailsEvent, "Owner")
    : !current(before)) return undefined;
  const arrived = (anchor: Element) => {
    const after = readFilesState(runtime);
    if (!keepsSelection(after)) return false;
    return operation === "open"
      ? anchor === selectedDetailsRef.current && seesDetails(anchor) && selectedDetailsVisit(after) === visit
      : anchor === library && !dialog?.isConnected && selectedFolderVisit(after) === visit;
  };
  return { library, current, arrived };
}

function FilesSearchResults({ runtime, state, looked, day, clearFilter, clearButton, owner, tell, onClearDraft }: {
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly looked: ReturnType<typeof finding>;
  readonly day: number;
  readonly clearFilter: { readonly type: "clearFilter" };
  readonly clearButton: ComponentProps<typeof Chip>["clearButtonProps"];
  readonly owner: (event: FilesEvent) => boolean;
  readonly tell: (event: FilesEvent) => void;
  readonly onClearDraft: () => void;
}) {
  return (
    <div className="flex flex-col gap-2">
      <div className="px-2"><Chip onClear={owner(clearFilter) ? () => { tell(clearFilter); onClearDraft(); } : undefined}
        clearLabel="Clear the filter" clearConsequence="none" clearButtonProps={clearButton} className="h-9 max-w-full gap-1.5 pr-1 pl-3.5 text-sm font-semibold">
        {[state.search.filter.text === "" ? "" : `“${state.search.filter.text}”`, state.search.filter.anyKind ? "" : kinds.find(([one]) => one === state.search.filter.kind)?.[1] ?? "", dateRange(state.search.filter), looked === "Found" ? `${state.search.hits.length}${state.search.complete ? "" : "+"}` : ""].filter(Boolean).join(" · ") || "Everything"}
      </Chip></div>
      {looked === "Looking" && <div className="px-6 py-2"><Spinner label="Searching" /></div>}
      {looked === "Nothing" && <EmptyState icon={<Search className="size-10" />} title="No matches" className={filesEmpty} />}
      {looked === "Trouble" && <Alert variant="warn">Search failed</Alert>}
      {looked === "Unfinished" && <Alert variant="info">No matches (partial)</Alert>}
      {looked === "Found" && !state.search.complete && <Alert variant="info">Partial results</Alert>}
      {looked === "Found" && (
        <div role="group" aria-label="Found">
          {state.search.hits.map((hit) => {
            const { icon, name: kind } = kindOf(hit);
            const detail = summaryOf(runtime, hit, true, new Date(day));
            return <FilesRow key={hit.id} aria-label={hit.name} aria-description={[kind, detail].filter(Boolean).join(" · ")} name={hit.name} icon={createElement(icon)} detail={detail} disabled={!owner({ type: "view", file: hit })} onClick={() => tell({ type: "view", file: hit })} />;
          })}
        </div>
      )}
    </div>
  );
}

function FilesToolsMenu({
  atTop, toolsRef, state, grid, sorted, listingRows, canScan, canPick, makeFolder, canChoose, showFilter, refresh, showStorage,
  changeLayout, layoutVisit, sortVisit, chooseVisit, refreshVisit, browseStorageVisit, scanOffered, bindScanEntry,
  owner, tell, sortTo, onScan, onPickFile, onNewFolder, onStartChoosing, onOpenFilter,
  bindDisplayDestination, bindStartSelection, filterDestination, bindRefreshMenu, browseStorageRef,
}: {
  readonly atTop: boolean;
  readonly toolsRef: RefObject<HTMLButtonElement | null>;
  readonly state: FilesState;
  readonly grid: boolean;
  readonly sorted: ReadonlyArray<Item>;
  readonly listingRows: number;
  readonly canScan: boolean;
  readonly scanOffered: boolean;
  readonly bindScanEntry: RefCallback<HTMLDivElement>;
  readonly canPick: boolean;
  readonly makeFolder: boolean;
  readonly canChoose: boolean;
  readonly showFilter: boolean;
  readonly refresh: boolean;
  readonly showStorage: boolean;
  readonly changeLayout: { readonly type: "showAs"; readonly layout: "Rows" | "Grid" };
  readonly layoutVisit: string | undefined;
  readonly sortVisit: string | undefined;
  readonly chooseVisit: string | undefined;
  readonly refreshVisit: string | undefined;
  readonly browseStorageVisit: string | undefined;
  readonly owner: (event: FilesEvent) => boolean;
  readonly tell: (event: FilesEvent) => void;
  readonly sortTo: (order: Order, reversed: boolean) => void;
  readonly onScan: (target: EventTarget | null) => void;
  readonly onPickFile: () => void;
  readonly onNewFolder: () => void;
  readonly onStartChoosing: () => void;
  readonly onOpenFilter: () => void;
  readonly bindDisplayDestination: (element: HTMLDivElement | null, visit: string | undefined, change: ListingChange) => (() => void) | undefined;
  readonly bindStartSelection: RefCallback<HTMLDivElement>;
  readonly filterDestination: (element: HTMLElement | null, target: "form" | "library") => (() => void) | undefined;
  readonly bindRefreshMenu: RefCallback<HTMLDivElement>;
  readonly browseStorageRef: RefCallback<HTMLDivElement>;
}) {
  return (
    <Menu>
      <MenuTrigger asChild><Button ref={toolsRef} variant="ghost" size="icon" aria-label={atTop ? "Files tools" : "Files options"} data-alpha-thin-control="files-options" className={atTop ? "size-11! min-w-11!" : undefined}><Ellipsis /></Button></MenuTrigger>
      <MenuContent data-alpha-thin-layer="files-options" {...(atTop ? { className: "w-max min-w-0" } : { sideOffset: 44, alignOffset: 4, className: optionsPanel })}>
        {canScan && <MenuItem className={topRow} ref={scanOffered ? bindScanEntry : undefined}
          data-alpha-thin-control={scanOffered ? scanDocumentLayer : undefined}
          data-screen-press-receipt={scanOffered ? "" : undefined}
          onSelect={(event) => onScan(event.currentTarget)}>Scan document</MenuItem>}
        {canPick && <MenuItem className={topRow} onSelect={onPickFile}>Open and remember a file</MenuItem>}
        {makeFolder && <MenuItem className={atTop ? topRow : optionRow} data-alpha-thin-control="files-new-folder" onSelect={onNewFolder}>{!atTop && <Plus />}New folder</MenuItem>}
        {!atTop && owner(changeLayout) && (
          <MenuItem className={optionRow} onSelect={() => tell(changeLayout)}
            ref={layoutVisit === undefined ? undefined : (element) => bindDisplayDestination(element, layoutVisit, { kind: "layout", layout: changeLayout.layout, rows: listingRows })}
            data-alpha-thin-control={layoutVisit === undefined ? undefined : "files-library"}>
            {grid ? <Rows /> : <LayoutGrid />}{grid ? "List view" : "Grid view"}
          </MenuItem>
        )}
        {!atTop && sorts.map(([order, reversed, name, Icon]) => {
          if (!owner({ type: "sortBy", order })) return null;
          const selected = state.order === order && state.reversed === reversed;
          const canOffer = sortVisit !== undefined && !selected;
          return (
            <MenuItem key={name} aria-checked={selected} className={sortRow} onSelect={() => sortTo(order, reversed)}
              ref={canOffer ? (element) => bindDisplayDestination(element, sortVisit, { kind: "sort", sort: { order, reversed }, rows: sorted }) : undefined}
              data-alpha-thin-control={canOffer ? "files-library" : undefined}>
              <Icon className="size-5" />{reversed ? <ArrowUp className="-ml-2.25 size-3" /> : <ArrowDown className="-ml-2.25 size-3" />}
              <span className="min-w-0 flex-1">{name}</span>
              {selected && <Check className="size-4.5 text-alpha" />}
            </MenuItem>
          );
        })}
        {!atTop && canChoose && <MenuItem className={sortRow} onSelect={onStartChoosing}
          ref={chooseVisit === undefined ? undefined : bindStartSelection} data-alpha-thin-control={chooseVisit === undefined ? undefined : emptySelectionLayer}>
          <Check className="size-5" /><span className="min-w-0 flex-1">Select</span></MenuItem>}
        {showFilter && <MenuItem ref={(element) => filterDestination(element, "form")} className={atTop ? topRow : optionRow} data-alpha-thin-control="files-filter"
          onSelect={onOpenFilter}>{!atTop && <Search />}Filter files</MenuItem>}
        {refresh && <MenuItem className={atTop ? topRow : optionRow} onSelect={() => tell(refreshEvent)}
          ref={refreshVisit === undefined ? undefined : bindRefreshMenu}
          data-alpha-thin-control={refreshVisit === undefined ? undefined : "files-library"}>{!atTop && <RefreshCw />}Refresh</MenuItem>}
        {showStorage && <MenuItem className={optionRow} onSelect={() => tell(openTopEvent)}
          ref={browseStorageVisit === undefined ? undefined : browseStorageRef}
          data-alpha-thin-control={browseStorageVisit === undefined ? undefined : "files-library"}><HardDrive />Browse storage</MenuItem>}
      </MenuContent>
    </Menu>
  );
}

/**
 * Files: the top with its volumes and categories, a folder with its path, what it lists and the filter, a selection
 * and one change, each control offered exactly when the rules take it from the owner.
 * @model spec/app/files/index.md
 */
export function Files({ runtime, alpha }: FilesProps) {
  const standalone = useStandaloneAppSurface();
  const { state, cause, can, send } = useMachine(runtime);
  const scan = useScan(runtime);
  const preview = usePreview(runtime, previewItem).state ?? 0;
  const previewing = preview > 0;
  const [filtering, setFiltering] = useState(false);
  const scanReturnRef = useRef<ScanLibraryReturn | undefined>(undefined);
  const firstBack = <AppBack alpha={alpha} firstPage />;
  const scanner = <Scan runtime={runtime} alpha={alpha} returnToFiles={scanReturnRef} />;
  const frame = cn("relative flex min-h-0 flex-1 flex-col", launcherTop);
  const header = (title: string) => <AppHeader title={title} className={launcherFirstHeader} leading={firstBack} />;
  if (cause) return <div className={frame}>{header("Files")}<Alert variant="destructive" className="m-4">Couldn't open Files</Alert></div>;
  if (!state) return <section aria-label="Files" aria-busy className={frame}>{header("Files")}</section>;
  const owner = <E extends Parameters<typeof can>[0]>(event: E) => can(event, "Owner");
  const tell = <E extends Parameters<typeof send>[0]>(event: E) => void send(event, From.owner);
  const shown = browse(state);
  if (shown === "Closed") return <section aria-label="Files" className={frame}>{header("Files")}</section>;
  if (shown === "Unsupported") return <div className={frame}>{header("Files")}<EmptyState icon={<HardDrive className="size-11" />} title="Storage unavailable" role="alert" className={filesEmpty} />{scanner}</div>;
  if (shown === "NotAsked" || shown === "NoAccess") {
    const allow = owner({ type: "allow" }) ? () => tell({ type: "allow" }) : undefined;
    return <div className={frame}>{header("Files")}
      <EmptyState icon={<FolderLock className="size-11" />} title="Allow all files access" className={filesEmpty}
        data-alpha-thin-layer={standalone ? "files-access" : undefined} data-alpha-thin-describe="notice">
        {allow && <Button onClick={allow}>{shown === "NotAsked" ? "Allow" : "Open Settings"}</Button>}
      </EmptyState>{scanner}</div>;
  }
  const bindTrash = (homeVisit: string, move: TrashNavigation): RefCallback<HTMLButtonElement> => (element) => element === null ? undefined
    : bindTrashNavigation({ element, move, runtime, homeVisit });
  if (state.trash) {
    const home = closeTrash(state, "Owner");
    const backVisit = !previewing && !scan.state?.open && !filtering && settledLibrary(home) ? libraryVisit(home) : undefined;
    return <><Trash runtime={runtime} onBack={owner(closeTrashEvent) ? () => tell(closeTrashEvent) : undefined}
      bindBack={backVisit === undefined ? undefined : (ticket) => bindTrash(backVisit, { kind: "return", ticket })} />{scanner}</>;
  }
  return <FilesBrowser runtime={runtime} alpha={alpha} state={state} shown={shown} scan={scan} preview={preview}
    filtering={filtering} setFiltering={setFiltering} firstBack={firstBack} scanner={scanner} scanReturn={scanReturnRef} frame={frame}
    can={can} send={send} owner={owner} tell={tell} bindTrash={bindTrash} />;
}

function FilesFolderContent({ runtime, state, shown, groupedCategory, folderGroups, CategoryIcon, category, grid, sorted, marks, selecting, day, can, send, hold, owner, tell, folderNavigation }: {
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly shown: ReturnType<typeof browse>;
  readonly groupedCategory: boolean;
  readonly folderGroups: readonly CategoryGroup[];
  readonly CategoryIcon: LucideIcon;
  readonly category: string | undefined;
  readonly grid: boolean;
  readonly sorted: readonly Item[];
  readonly marks: ReadonlySet<number>;
  readonly selecting: boolean;
  readonly day: number;
  readonly can: ReturnType<typeof useMachine>["can"];
  readonly send: ReturnType<typeof useMachine>["send"];
  readonly hold: (held: () => void) => () => void;
  readonly owner: (event: FilesEvent) => boolean;
  readonly tell: (event: FilesEvent) => void;
  readonly folderNavigation?: ListingProps["folderNavigation"];
}) {
  const source = { runtime, state, folderNavigation };
  return (
    <>
      {shown === "Reading" && (state.items.length === 0 || groupedCategory) && <div className="mx-2 my-2"><Spinner label="Loading" /></div>}
      {shown === "Unreachable" && <Alert variant="destructive" data-alpha-files-folder-failure="">Couldn't load folder</Alert>}
      {empty(state) && folderGroups.length === 0 && <EmptyState icon={state.inCategory ? <CategoryIcon className="size-11" /> : <Folder className="size-11" />} title={state.inCategory ? `No ${category?.toLowerCase() ?? "files"}` : "Empty folder"} className={filesEmpty} />}
      {shown === "Showing" && state.partial && <Alert variant="info">Partial listing</Alert>}
      {groupedCategory && folderGroups.length > 0 && (
        <div role="group" aria-label="Folders" data-alpha-files-layout={state.layout} data-alpha-files-sort={sortSetting(state)} className={grid ? "grid grid-cols-3 gap-2" : undefined}>
          {folderGroups.map((group, position) => {
            const open = { type: "openCategoryGroup", groupTrail: [...group.trail], ticket: state.listing.ticket } satisfies FilesEvent;
            const canOpen = owner(open);
            const offered = folderNavigation && canOpen && position < maxListedPosition ? { group, action: open } : undefined;
            return <FilesRow key={group.folder} layout={grid ? "tile" : "row"} name={group.name} detail={group.folder || "Internal storage"}
              count={String(group.count)} icon={<CategoryIcon />} aria-label={`Open ${group.name}`} withholdDetails
              data-alpha-thin-row="" data-alpha-thin-control={offered && "files-library"}
              data-screen-withheld={offered ? undefined : ""} data-screen-fully-visible=""
              data-screen-label={offered && `Open folder in position ${position + 1}`}
              data-screen-press-receipt={offered && !folderNavigation?.standalone ? "" : undefined}
              ref={offered === undefined ? undefined : (button) => button === null ? undefined : bindListedOpen(button, source, position, offered)}
              disabled={!canOpen} onClick={listedClick(source, position, offered, () => tell(open))} />;
          })}
        </div>
      )}
      {!groupedCategory && sorted.length > 0 && <Listing runtime={runtime} state={state} sorted={sorted} marks={marks} selecting={selecting} day={day} can={can} send={send} hold={hold} folderNavigation={folderNavigation} />}
    </>
  );
}

type FilesBrowserProps = {
  readonly runtime: FilesProps["runtime"];
  readonly alpha: FilesProps["alpha"];
  readonly state: FilesState;
  readonly shown: ReturnType<typeof browse>;
  readonly scan: ReturnType<typeof useScan>;
  readonly preview: number;
  readonly filtering: boolean;
  readonly setFiltering: (value: boolean) => void;
  readonly firstBack: ReactNode;
  readonly scanner: ReactNode;
  readonly scanReturn: RefObject<ScanLibraryReturn | undefined>;
  readonly frame: string;
  readonly can: ReturnType<typeof useMachine>["can"];
  readonly send: ReturnType<typeof useMachine>["send"];
  readonly owner: <E extends Parameters<ReturnType<typeof useMachine>["can"]>[0]>(event: E) => boolean;
  readonly tell: <E extends Parameters<ReturnType<typeof useMachine>["send"]>[0]>(event: E) => void;
  readonly bindTrash: (homeVisit: string, move: TrashNavigation) => RefCallback<HTMLButtonElement>;
};

function createFilesScanEntry(input: {
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly toolsRef: RefObject<HTMLButtonElement | null>;
  readonly scanReturn: RefObject<ScanLibraryReturn | undefined>;
  readonly scanSourceVisit: string | undefined;
  readonly scanReadTicket: number | undefined;
}) {
  const { runtime, state, libraryRef, toolsRef, scanReturn, scanSourceVisit, scanReadTicket } = input;
  const readScanner = () => runtime.runSync(Effect.flatMap(ScannerMachine, (model) => model.get()));
  const atFilesTop = (latest: FilesState) => browse(latest) === "AtTop"
    && showing(runtime.runSync(Effect.flatMap(Shell, (shell) => shell.get())), "Files");
  const captureScanEntry = (item: HTMLElement) => {
    const library = libraryRef.current;
    if (!library || scanSourceVisit === undefined || scanReadTicket === undefined) return undefined;
    const menu = filesOptionsMenu(item, library, toolsRef.current);
    if (!menu || library.dataset.alphaFilesNavigation !== scanSourceVisit) return undefined;
    const storageTicket = state.storage.ticket;
    const current = () => {
      const latest = readFilesState(runtime);
      return libraryRef.current === library && library.isConnected && atFilesTop(latest)
        && settledLibrary(latest) && libraryVisit(latest) === scanSourceVisit && latest.storage.ticket === storageTicket;
    };
    const accepts = (latest: Scanner) => current() && canStartScanner(latest, "Owner") && latest.keeping.loading.ticket === scanReadTicket;
    if (!accepts(readScanner())) return undefined;
    const ticket = scanReadTicket + 1;
    const back: ScanLibraryReturn = {
      ticket, library, current,
      arrived: (anchor) => anchor === library && current() && library.dataset.alphaFilesNavigation === scanSourceVisit,
    };
    const arrived = (anchor: Element) => {
      const latest = readScanner();
      return current() && !menu.isConnected && latest.open && latest.origin === "Document" && latest.keeping.loading.ticket === ticket
        && anchor.matches(`[role="dialog"][data-alpha-thin-layer="${scanDocumentLayer}"][data-alpha-scan-ticket="${ticket}"]`);
    };
    return { accepts, arrived, back };
  };
  const bindScanEntry: RefCallback<HTMLDivElement> = (element) => element === null ? undefined
    : thinScreenDestination(element, () => captureScanEntry(element)?.arrived, `${scanSourceVisit}:${scanReadTicket}`, "read");
  const openScanner = (target: EventTarget | null) => {
    const item = target instanceof HTMLElement ? target : undefined;
    const source = item === undefined ? undefined : captureScanEntry(item);
    if (scanSourceVisit !== undefined && source === undefined) {
      if (item !== undefined) reportScreenPress(item, Promise.resolve(false));
      return;
    }
    scanReturn.current = source?.back;
    const answer = runtime.runPromise(startScan(source?.accepts ?? (() => atFilesTop(readFilesState(runtime)))));
    if (item !== undefined && source !== undefined) reportScreenPress(item, answer.then((accepted) => accepted ? () => {
      const shown = seeScreen(item.ownerDocument);
      return shown?.root !== undefined && source.arrived(shown.root);
    } : false));
  };
  return { bindScanEntry, openScanner };
}

function createFilesDestinationControls(input: {
  readonly runtime: FilesProps["runtime"];
  readonly state: FilesState;
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly thinParentPressRef: RefObject<{ readonly button: HTMLButtonElement; readonly accepted: () => void } | undefined>;
  readonly owner: FilesBrowserProps["owner"];
  readonly tell: FilesBrowserProps["tell"];
  readonly destination: "move" | "copy";
  readonly setDestination: (updater: (mode: "move" | "copy") => "move" | "copy") => void;
  readonly destinationLayer: "files-copy-to" | "files-move-to";
  readonly markedLayer: string;
  readonly filterVisit: string;
  readonly chooserVisit: string | undefined;
  readonly returnVisit: string | undefined;
  readonly afterShare: FilesState | undefined;
}) {
  const { runtime, state, libraryRef, thinParentPressRef, owner, tell, destination, setDestination, destinationLayer, markedLayer, filterVisit, chooserVisit, returnVisit, afterShare } = input;
  const captureDestination = (button: HTMLButtonElement) => captureFilesDestination({ button, libraryRef, runtime, state, destinationLayer, returnVisit });
  const captureCloseDestination = (button: HTMLButtonElement) => {
    const source = captureDestination(button);
    if (!source) return undefined;
    const { dialog, library, keepsSelection } = source;
    const arrived = (anchor: Element) => {
      const after = readFilesState(runtime);
      return anchor === library && !dialog.isConnected && library.dataset.alphaThinReady === filterVisit
        && selectedFolderVisit(after) === returnVisit && keepsSelection(after);
    };
    return { ...source, arrived };
  };
  const closeDestination = (button?: HTMLButtonElement) => {
    if (!owner(closeDestinationEvent)) return;
    const press = button && returnVisit !== undefined ? captureCloseDestination(button) : undefined;
    if (button && returnVisit !== undefined && press === undefined) { reportScreenPress(button, Promise.resolve(false)); return; }
    const answer = runtime.runPromiseExit(Effect.flatMap(Machine, (files) => files.send(closeDestinationEvent, From.owner, press?.current)));
    const confirmed = answer.then<false | (() => boolean)>((exit) => {
      if (!Exit.isSuccess(exit)) return false;
      setDestination((mode) => mode === destination && !readFilesState(runtime).sheet.open ? "move" : mode);
      return press === undefined || button === undefined ? false
        : () => seeScreen(button.ownerDocument)?.root?.contains(press.library) === true && press.arrived(press.library);
    });
    if (button && press) reportScreenPress(button, confirmed);
  };
  const bindCancelDestination: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || returnVisit === undefined) return;
    return thinScreenDestination(button, () => captureCloseDestination(button)?.arrived, state.sheet);
  };
  const parentEvent = { type: "moveUp", depth: state.sheet.trail.length - 1 } as const;
  const captureParentDestination = (button: HTMLButtonElement) => {
    const source = captureDestination(button);
    if (!source || !owner(parentEvent)) return undefined;
    const expected = step(state, parentEvent, "Owner").state.sheet;
    const current = (before: FilesState) => source.current(before) && enabled(before, parentEvent, "Owner");
    const arrived = (anchor: Element) => {
      const after = readFilesState(runtime);
      const ready = destinationRead(after.sheet);
      return anchor === source.dialog && anchor.getAttribute("data-alpha-thin-layer") === destinationLayer
        && destinationReturnVisit(after) === returnVisit && source.keepsSelection(after)
        && after.sheet.reading.ticket === expected.reading.ticket
        && after.sheet.trail.length === expected.trail.length && after.sheet.trail.every((folder, index) => folder === expected.trail[index])
        && ready !== undefined && anchor.querySelector("[data-alpha-files-destination-read]")?.getAttribute("data-alpha-files-destination-read") === ready;
    };
    return { current, arrived };
  };
  const parentDestination = returnVisit === undefined || !owner(parentEvent) ? undefined : {
    ref: (button: HTMLButtonElement | null) => button === null ? undefined
      : thinScreenDestination(button, () => {
        const captured = captureParentDestination(button);
        if (!captured) return undefined;
        let accepted = false;
        thinParentPressRef.current = { button, accepted: () => { accepted = true; } };
        return (anchor) => accepted && captured.arrived(anchor);
      }, state.sheet, "read"),
    press: (button: HTMLButtonElement, trusted: boolean) => {
      const native = !trusted && thinParentPressRef.current?.button === button ? thinParentPressRef.current : undefined;
      thinParentPressRef.current = undefined;
      const press = captureParentDestination(button);
      if (!press) {
        if (trusted) tell(parentEvent);
        else reportScreenPress(button, Promise.resolve(false));
        return;
      }
      const moved = runtime.runPromise(moveDestinationParent(parentEvent, press.current));
      reportScreenPress(button, moved.then((accepted) => {
        if (!accepted) return false;
        native?.accepted();
        return () => {
          const anchor = seeScreen(button.ownerDocument)?.root;
          return anchor !== undefined && press.arrived(anchor);
        };
      }));
    },
  };
  const destinationChooser = chooserVisit === undefined ? undefined : {
    layer: destinationLayer, parent: parentDestination,
    cancel: returnVisit === undefined ? undefined : { destination: markedLayer, ref: bindCancelDestination, press: closeDestination },
  };
  const captureShareClose = (button: HTMLButtonElement) => captureFilesCloseShare({ button, libraryRef, runtime, state, filterVisit });
  const shareClose: ComponentProps<typeof SheetContent>["closeButtonProps"] = afterShare === undefined ? undefined : {
    ref: (button) => button === null ? undefined
      : thinScreenDestination(button, () => captureShareClose(button)?.arrived, state.change.sharing),
    "data-alpha-thin-control": selectedFolderVisit(afterShare) === undefined ? "files-library" : markedLayer,
    "data-screen-press-receipt": "",
    onClick: (event) => {
      const button = event.currentTarget;
      const press = captureShareClose(button);
      if (!press && event.isTrusted) return;
      event.preventDefault();
      if (!press) { reportScreenPress(button, Promise.resolve(false)); return; }
      const closed = runtime.runPromiseExit(Effect.flatMap(Machine, (files) => files.send(closeShareEvent, From.owner, press.current)));
      reportScreenPress(button, closed.then((exit) => Exit.isSuccess(exit)
        ? () => seeScreen(button.ownerDocument)?.root?.contains(press.library) === true && press.arrived(press.library)
        : false));
    },
  };
  return { closeDestination, destinationChooser, shareClose };
}

function FilesBrowser({ runtime, alpha, state, shown, scan, preview, filtering, setFiltering, firstBack, scanner, scanReturn, frame, can, send, owner, tell, bindTrash }: FilesBrowserProps) {
  const previewing = preview > 0;
  const keep = { type: "keepFiles", preview } as const;
  const standalone = useStandaloneAppSurface();
  const recent = useRecent(runtime);
  const [naming, setNaming] = useState<Naming | undefined>(undefined);
  const [draft, setDraft] = useState<FilterDraft>({ text: "", kind: undefined, from: 0, visit: "" });
  const libraryRef = useRef<HTMLDivElement>(null);
  const thinParentPressRef = useRef<{ readonly button: HTMLButtonElement; readonly accepted: () => void }>(undefined);
  const selectedDetailsRef = useRef<HTMLDivElement>(null);
  const toolsRef = useRef<HTMLButtonElement>(null);
  const hold = useCallback((held: () => void) => {
    const fiber = runtime.runFork(fileRowHeld(held));
    return () => fiber.interruptUnsafe();
  }, [runtime]);
  const [choosingAt, setChoosingAt] = useState<string | undefined>(undefined);
  const [destination, setDestination] = useState<"move" | "copy">("move");
  const { items, order, reversed, picked: marked } = state;
  const sorted = useMemo(() => orderItems(items, { order, reversed }), [items, order, reversed]);
  const marks = useMemo(() => new Set(marked), [marked]);
  const label = (handle: number) => labelOf(runtime, handle);
  const atTop = shown === "AtTop";
  const looked = finding(state.search);
  const picked = chosen(state);
  const [firstPicked] = picked;
  const here = `${state.inCategory ? state.category : ""}/${state.trail.join("/")}`;
  const choosing = choosingAt === here;
  const selecting = marks.size > 0 || choosing;
  const grid = state.layout === "Grid";
  const category = categories.find(([kind]) => kind === state.category)?.[1];
  const groupedCategory = grouped(state);
  const folderGroups = groupedCategory ? readGroups(runtime, state.listing.ticket) : noGroups;
  const CategoryIcon = icons[state.category];
  const primary = state.volumes[0];
  const place = state.inCategory ? category : state.trail.length === 1 && state.trail[0] === primary?.id ? "All files" : label(state.trail.at(-1) ?? 0);
  const title = selecting ? `${marks.size} selected` : atTop ? "Files" : (place ?? "Files");
  const day = startOfDay(runtime.runSync(Effect.flatMap(Time, (time) => time.latest())));
  const location = (item: Item) => {
    const folder = Option.getOrElse(parentOf(runtime, item), () => "");
    return folderLocation(label(item.volume), folder);
  };
  const { change } = state;
  const ended = change.attempt.outcome;
  const currentPlace = libraryPlaceKey(state);
  const activeNaming = naming === undefined ? undefined
    : naming.destination !== undefined ? (state.sheet.open ? naming : undefined)
    : naming.place === currentPlace || (atTop && primary !== undefined && naming.place === String(primary.id)) ? naming
    : undefined;
  const changeLayout = { type: "showAs", layout: grid ? "Rows" : "Grid" } as const;
  const showFilter = owner({ type: "searchFor", wanted: everything });
  const filterVisit = libraryVisit(state);
  const unblockedLibrary = !previewing && !scan.state?.open && !selecting && !filtering && activeNaming === undefined;
  const navigationVisit = unblockedLibrary && settledLibrary(state) ? filterVisit : undefined;
  const listPositionVisit = !atTop && (!state.inCategory || groupedCategory) && !state.handed && !state.partial ? navigationVisit : undefined;
  const folderVisit = standalone && !atTop && !state.inCategory && !state.handed ? navigationVisit : undefined;
  const display = listingDisplayVisit(state);
  const folderNavigation = useMemo(() => listPositionVisit === undefined ? undefined
    : { library: libraryRef, visit: listPositionVisit, standalone, display, folderGroups }, [listPositionVisit, standalone, display, folderGroups]);
  const navigationRef: BindLibraryMove | undefined = navigationVisit === undefined ? undefined : (move) => (element) => element === null ? undefined
    : bindLibraryMove({ element, from: "move" in move ? move : { kind: "library", move }, runtime, currentLibrary: () => libraryRef.current, sourceVisit: navigationVisit });
  const parent = backThroughLibrary(state);
  const back = <AppBack alpha={alpha} thinDestination={parent !== undefined && navigationVisit !== undefined ? "files-library" : undefined}
    ref={parent === undefined ? undefined : navigationRef?.(parent)} />;
  const listingCovered = previewing || selecting || filtering || activeNaming !== undefined;
  const listingVisit = listingCovered ? undefined : folderListingVisit(state);
  const listingRows = groupedCategory ? folderGroups.length : sorted.length;
  const layoutVisit = !listingCovered && looked === "NoFilter" && listingRows > 0 ? display : undefined;
  const sortVisit = looked === "NoFilter" ? listingVisit : undefined;
  const clearFilter = { type: "clearFilter" } as const;
  const filterTicket = appliedFilterTicket(state);
  const clearButton: ComponentProps<typeof Chip>["clearButtonProps"] = listingVisit !== undefined && filterTicket !== undefined && owner(clearFilter)
    ? {
      "data-alpha-thin-control": "files-library",
      "data-consequence": "none",
      ref: (element) => element === null ? undefined : bindClearFilter({ element, runtime, currentLibrary: () => libraryRef.current, listingVisit, filterVisit, filterTicket }),
    } : undefined;
  const bindDisplayDestination = (element: HTMLDivElement | null, visit: string | undefined, change: ListingChange) => !element || visit === undefined ? undefined
    : bindListingDisplay({ element, runtime, currentLibrary: () => libraryRef.current, source: { state, visit, filterVisit }, change });
  const filterDestination = (element: HTMLElement | null, target: "form" | "library") => element === null ? undefined
    : bindFilterDestination({ element, libraryRef, filterVisit, target, nextDraft: draft.from + 1 });
  const refresh = owner(refreshEvent);
  const refreshVisit = refresh && !state.inCategory && (navigationVisit !== undefined || (unblockedLibrary && failedFolderListing(state)))
    ? refreshReadVisit(state) : undefined;
  const retryVisit = refresh && unblockedLibrary && failedFilesHome(state) ? refreshReadVisit(state) : undefined;
  const rootFolder = atTop && primary ? { type: "openVolume", target: primary.id } as const : undefined;
  const makeFolder = rootFolder ? owner(rootFolder) : owner({ type: "begin", work: "NewFolder", name: unnamed });
  const newFolder = () => {
    if (rootFolder) tell(rootFolder);
    setNaming({ work: "NewFolder", name: "", place: rootFolder ? String(primary.id) : currentPlace });
  };
  const pickFile = { type: "openPicker", replacing: 0 } as const;
  const canPick = atTop && recent.can(pickFile, "Owner");
  const canScan = atTop && scan.can({ type: "start" }, "Owner");
  const scanSourceVisit = canScan ? navigationVisit : undefined;
  const scanReadTicket = scan.state?.keeping.loading.ticket;
  const showStorage = backLayer(state) !== "TopLayer" && owner(openTopEvent);
  const browseStorageVisit = showStorage && canBrowseStorage(state) ? navigationVisit : undefined;
  const browseStorageRef: RefCallback<HTMLDivElement> = (element) => element === null || browseStorageVisit === undefined ? undefined
    : bindLibraryMove({ element, from: { kind: "storageMenu", move: openTopEvent, trigger: () => toolsRef.current, ticket: state.storage.ticket },
      runtime, currentLibrary: () => libraryRef.current, sourceVisit: browseStorageVisit });
  const showTools = showFilter || refresh || makeFolder || owner(changeLayout) || canPick || canScan || showStorage;
  const [firstListed] = sorted;
  const canChoose = !groupedCategory && firstListed !== undefined && owner({ type: "toggle", target: firstListed.id });
  const sortTo = (order: Order, reversed: boolean) => {
    if (state.order === order && state.reversed === reversed) return;
    tell({ type: "sortBy", order });
    if (state.order !== order && reversed) tell({ type: "sortBy", order });
  };
  const endChoosing = () => {
    setChoosingAt(undefined);
    if (marks.size > 0 && owner(cancelSelectionEvent)) tell(cancelSelectionEvent);
  };
  const folderVisible = !previewing && !scan.state?.open && !filtering;
  const ordinaryFolder = folderVisible && activeNaming === undefined;
  const markedVisit = folderVisible ? selectedFolderVisit(state) : undefined;
  const selectionVisit = ordinaryFolder ? markedVisit : undefined;
  const emptyFolderVisit = ordinaryFolder ? emptySelectionFolderVisit(state) : undefined;
  const chooseVisit = canChoose && navigationVisit !== undefined ? emptyFolderVisit : undefined;
  const emptySelectionVisit = choosing ? emptyFolderVisit : undefined;
  const cancelSelectionVisit = selectionVisit ?? emptySelectionVisit;
  const markedLayer = state.picked.length === 1 ? singleSelectionLayer : "files-selection";
  const keepSelection = standalone && state.deleting.showing && owner({ type: "confirmDelete" }) && !filtering && !activeNaming
    ? trashCancellation({ runtime, state, libraryRef, markedLayer, picked, keep }) : undefined;
  const selectionLayer = emptySelectionVisit !== undefined ? emptySelectionLayer : selectionVisit !== undefined ? markedLayer : "files-library";
  const selectAllVisit = !state.partial && !state.handed && state.trail.length > 1 && state.items.length > state.picked.length
    ? cancelSelectionVisit : undefined;
  const allSelectedLayer = state.items.length === 1 ? singleSelectionLayer : "files-selection";
  const destinationLayer = destinationLayers[destination];
  const chooserVisit = ordinaryFolder ? destinationReturnVisit(state) : undefined;
  const returnVisit = destinationRead(state.sheet) === undefined ? undefined : chooserVisit;
  const { bindScanEntry, openScanner } = createFilesScanEntry({ runtime, state, libraryRef, toolsRef, scanReturn, scanSourceVisit, scanReadTicket });
  const bindStartSelection: RefCallback<HTMLDivElement> = (item) => bindFilesStartSelection({ item, libraryRef, toolsRef, runtime, state, navigationVisit, chooseVisit, firstListed });
  const bindCancelSelection: RefCallback<HTMLButtonElement> = (element) => bindFilesCancelSelection({ element, libraryRef, runtime, state, cancelSelectionVisit, emptySelectionVisit, selectionLayer, filterVisit });
  const bindSelectAll: RefCallback<HTMLButtonElement> = (button) => bindFilesSelectAll({ button, libraryRef, runtime, state, selectAllVisit, emptySelectionVisit, selectionLayer });
  const afterShare = ordinaryFolder ? shareReturn(state) : undefined;
  const { closeDestination, destinationChooser, shareClose } = createFilesDestinationControls({
    runtime, state, libraryRef, thinParentPressRef, owner, tell, destination, setDestination, destinationLayer, markedLayer, filterVisit, chooserVisit, returnVisit, afterShare,
  });
  const selectionCancel = <Button variant="ghost" size="icon" aria-label="Cancel" onClick={endChoosing}
    ref={cancelSelectionVisit === undefined ? undefined : bindCancelSelection}
    data-screen-label={cancelSelectionVisit === undefined ? undefined : "Cancel selection"}
    data-alpha-thin-control={cancelSelectionVisit === undefined ? undefined : "files-library"}><X /></Button>;
  const selectionActions = actionsOf({ owner, tell, chosenCount: marks.size, setDestination, rename: () => setNaming({ work: "Rename", name: firstPicked?.name ?? "", place: currentPlace }) });
  const detailsEvent = firstPicked !== undefined && picked.length === 1 ? { type: "showDetails", target: firstPicked.id } as const : undefined;
  const canDetails = detailsEvent !== undefined && owner(detailsEvent);
  const openDetailsVisit = canDetails ? selectionVisit : undefined;
  const closeDetailsVisit = ordinaryFolder ? selectedDetailsVisit(state) : undefined;
  const bindOpenDetails: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || openDetailsVisit === undefined) return;
    return thinScreenDestination(button, () => captureFilesSelectedDetails({ button, operation: "open", visit: openDetailsVisit, libraryRef, selectedDetailsRef, runtime, state, filterVisit, detailsEvent })?.arrived, state.picked);
  };
  const bindCloseDetails: RefCallback<HTMLButtonElement> = (button) => {
    if (!button || closeDetailsVisit === undefined) return;
    return thinScreenDestination(button, () => captureFilesSelectedDetails({ button, operation: "close", visit: closeDetailsVisit, libraryRef, selectedDetailsRef, runtime, state, filterVisit, detailsEvent })?.arrived, state.picked);
  };
  const closeDetails = (button?: HTMLButtonElement) => {
    if (!owner(closeDetailsEvent)) return;
    const press = button && closeDetailsVisit !== undefined
      ? captureFilesSelectedDetails({ button, operation: "close", visit: closeDetailsVisit, libraryRef, selectedDetailsRef, runtime, state, filterVisit, detailsEvent }) : undefined;
    if (button && closeDetailsVisit !== undefined && press === undefined) { reportScreenPress(button, Promise.resolve(false)); return; }
    const answer = runtime.runPromiseExit(Effect.flatMap(Machine, (files) => files.send(closeDetailsEvent, From.owner, press?.current)));
    if (button && press) reportScreenPress(button, answer.then((exit) => Exit.isSuccess(exit)
      ? () => seeScreen(button.ownerDocument)?.root?.contains(press.library) === true && press.arrived(press.library)
      : false));
  };
  return (
    <section aria-label="Files" className={frame}>
      <div key={atTop ? "top" : "folder"} ref={libraryRef} inert={previewing} data-alpha-thin-layer={selectionLayer} data-alpha-thin-ready={filterVisit}
        data-alpha-files-navigation={navigationVisit}
        className={cn("flex min-h-0 flex-1 flex-col", !atTop && "motion-safe:animate-rise")}>
        <AppHeader title={title} detail={selecting || !atTop} className={cn(selecting || !atTop ? cn("[&>h1]:ms-1.5 in-data-[alpha-title-row]:[&>h1]:ms-0", launcherInnerHeader) : launcherFirstHeader, selecting && "[&>h1]:font-display [&>h1]:text-2xl [&>h1]:font-light")} leading={selecting && (choosing || owner(cancelSelectionEvent)) ? selectionCancel : atTop ? firstBack : back}>
          {selecting && canDetails && <Button variant="ghost" size="icon" aria-label="Details" onClick={() => tell(detailsEvent)}
            ref={openDetailsVisit === undefined ? undefined : bindOpenDetails}
            data-alpha-thin-control={openDetailsVisit === undefined ? undefined : selectedDetailsLayer}><Info /></Button>}
          {selecting && owner(selectAllEvent) && <Button variant="ghost" className="h-11 px-3" onClick={() => tell(selectAllEvent)}
            ref={selectAllVisit === undefined ? undefined : bindSelectAll}
            data-alpha-thin-control={selectAllVisit === undefined ? undefined : allSelectedLayer}>Select all</Button>}
          {!selecting && showTools && <FilesToolsMenu atTop={atTop} toolsRef={toolsRef} state={state} grid={grid} sorted={sorted} listingRows={listingRows} canScan={canScan} canPick={canPick} makeFolder={makeFolder} canChoose={canChoose} showFilter={showFilter} refresh={refresh} showStorage={showStorage} changeLayout={changeLayout} layoutVisit={layoutVisit} sortVisit={sortVisit} chooseVisit={chooseVisit} refreshVisit={refreshVisit} browseStorageVisit={browseStorageVisit} owner={owner} tell={tell} sortTo={sortTo} scanOffered={scanSourceVisit !== undefined} bindScanEntry={bindScanEntry} onScan={openScanner} onPickFile={() => void recent.send(pickFile, From.owner)} onNewFolder={newFolder} onStartChoosing={() => setChoosingAt(here)} onOpenFilter={() => { setDraft((was) => ({ text: state.search.filter.text, kind: state.search.filter.anyKind ? undefined : state.search.filter.kind, from: was.from + 1, visit: filterVisit })); setFiltering(true); }} bindDisplayDestination={bindDisplayDestination} bindStartSelection={bindStartSelection} filterDestination={filterDestination} bindRefreshMenu={(element) => refreshVisit === undefined ? undefined : bindFilesRefresh({ element, kind: "menu", visit: refreshVisit, libraryRef, toolsRef, runtime })} browseStorageRef={browseStorageRef} />}
        </AppHeader>
        {!atTop && !state.inCategory && (
          <nav aria-label="Folder path" data-screen-scrollport={folderVisit === undefined ? undefined : ""}
            className="flex shrink-0 items-center gap-0.5 overflow-x-auto px-4.5 pb-1.5 text-meta whitespace-nowrap text-muted-foreground">
            {state.trail.map((handle, at) => {
              const crumb = { type: "openCrumb", depth: at + 1 } as const;
              const canReturn = owner(crumb);
              const crumbVisit = canReturn && crumb.depth <= maxListedPosition ? folderVisit : undefined;
              return at < state.trail.length - 1
                ? <Fragment key={handle}><button type="button" className={cn("min-h-11 rounded-sm px-1", focusRing)} disabled={!canReturn} onClick={libraryRowClick(crumb, tell)}
                    data-alpha-thin-row={folderVisit === undefined ? undefined : ""}
                    data-alpha-thin-control={crumbVisit === undefined ? undefined : "files-library"}
                    data-screen-label={crumbVisit === undefined ? undefined : `Go to folder in path position ${crumb.depth}`}
                    ref={crumbVisit === undefined ? undefined : (element) => {
                      const path = element?.parentElement;
                      if (!element || !path) return undefined;
                      return bindLibraryMove({ element, from: { kind: "folderPath", move: crumb, path, handle },
                        runtime, currentLibrary: () => libraryRef.current, sourceVisit: crumbVisit });
                    }}>{label(handle)}</button><span aria-hidden className="px-0.5">›</span></Fragment>
                : <span key={handle} aria-current="location" className="text-foreground">{label(handle)}</span>;
            })}
          </nav>
        )}
        {filtering && showFilter && <FilterForm key={draft.from} draft={draft} read={state.search} search={(wanted) => tell({ type: "searchFor", wanted })}
          close={() => setFiltering(false)} bindClose={draft.visit === filterVisit && !selecting ? (element) => filterDestination(element, "library") : undefined} />}
        <div data-screen-scrollport={standalone || listPositionVisit !== undefined ? "" : undefined} data-alpha-files-refresh-read={refreshVisit ?? retryVisit} className={cn("min-h-0 flex-1 touch-pan-y overflow-y-auto px-2", selecting ? "pb-[calc(--spacing(24)+max(var(--alpha-dock-overlap,5.75rem),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))))] scroll-pb-[calc(--spacing(24)+max(var(--alpha-dock-overlap,5.75rem),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))))]" : dockClearance)}>
          <div className="mb-2 flex flex-col gap-2 empty:hidden">
            {state.missing && <Alert variant="warn">Folder removed</Alert>}
            {(ended === "Refused" || ended === "Unknown") && <Alert variant="warn">{ended === "Unknown" ? `Couldn't confirm ${changeWords[change.work]}` : `Couldn't ${changeWords[change.work]}`}</Alert>}
            {change.sending.outcome === "Refused" && <Alert variant="warn">Couldn't open share</Alert>}
            {change.stale && <Alert variant="info">Selection changed</Alert>}
          </div>
          {looked !== "NoFilter" && <FilesSearchResults runtime={runtime} state={state} looked={looked} day={day} clearFilter={clearFilter} clearButton={clearButton}
            owner={owner} tell={tell} onClearDraft={() => setDraft((was) => ({ ...was, text: "", kind: undefined, from: was.from + 1 }))} />}
          {looked === "NoFilter" && (atTop ? (
            <>
              <FilesHome state={state} label={label} owner={owner} tell={tell} refresh={refresh} navigationRef={navigationRef}
                retryRef={retryVisit === undefined ? undefined : (element) => bindFilesRefresh({ element, kind: "retry", visit: retryVisit, libraryRef, toolsRef, runtime })}
                openTrashRef={navigationVisit === undefined ? undefined : bindTrash(navigationVisit, { kind: "open" })} />
              <RecentFiles runtime={runtime} />
            </>
          ) : (
            <FilesFolderContent runtime={runtime} state={state} shown={shown} groupedCategory={groupedCategory} folderGroups={folderGroups}
              CategoryIcon={CategoryIcon} category={category} grid={grid} sorted={sorted} marks={marks} selecting={selecting} day={day}
              can={can} send={send} hold={hold} owner={owner} tell={tell} folderNavigation={folderNavigation} />
          ))}
        </div>
        <Undo runtime={runtime} />
        {selecting && (
          <FilesSelectionBar actions={selectionActions} />
        )}
      </div>
      <FileLayers runtime={runtime} state={state} destination={destination} destinationChooser={destinationChooser} closeDestination={closeDestination}
        keepSelection={keepSelection} keep={keep}
        onMoved={() => setDestination("move")} picked={picked} naming={activeNaming}
        namingBack={activeNaming?.work === "Rename" && markedVisit !== undefined ? markedLayer : "files-library"}
        selectedDetailsClose={closeDetailsVisit === undefined ? undefined : { dialog: selectedDetailsRef, button: bindCloseDetails }}
        closeDetails={closeDetails} shareClose={shareClose}
        setNaming={setNaming} owner={owner} tell={tell} label={label} location={location} />
      <Preview runtime={runtime} day={day} />
      {scanner}
    </section>
  );
}


/** Develop's selection bar: Share, Move, Copy, Rename for one item, Delete; each shown while the rules take it, and dimmed while nothing is chosen. */
function actionsOf({ owner, tell, chosenCount, setDestination, rename }: {
  readonly owner: (event: FilesEvent) => boolean;
  readonly tell: (event: FilesEvent) => void;
  readonly chosenCount: number;
  readonly setDestination: (op: "move" | "copy") => void;
  readonly rename: () => void;
}) {
  const moveOrCopy = (op: "move" | "copy") => owner({ type: "openMoveTo" }) ? () => { setDestination(op); tell({ type: "openMoveTo" }); } : undefined;
  return [
    { label: "Share", icon: <Share2 />, onPress: owner({ type: "openShare", mail: false }) ? () => tell({ type: "openShare", mail: false }) : undefined },
    { label: "Move", icon: <FolderInput />, onPress: moveOrCopy("move") },
    { label: "Copy", icon: <Copy />, onPress: moveOrCopy("copy") },
    { label: "Rename", icon: <Pencil />, thinLayer: "files-rename", onPress: owner({ type: "begin", work: "Rename", name: unnamed }) ? rename : undefined },
    { label: "Delete", icon: <Trash2 />, onPress: owner({ type: "askToDelete" }) ? () => tell({ type: "askToDelete" }) : undefined },
  ].filter((action) => action.onPress !== undefined || (chosenCount === 0 && action.label !== "Rename"));
}

function FilesHome({ state, label, owner, tell, refresh, navigationRef, openTrashRef, retryRef }: Pick<FileLayersProps, "state" | "label" | "owner" | "tell"> & {
  readonly refresh: boolean;
  readonly navigationRef?: BindLibraryMove;
  readonly openTrashRef?: RefCallback<HTMLButtonElement>;
  readonly retryRef?: RefCallback<HTMLButtonElement>;
}) {
  const standalone = useStandaloneAppSurface();
  const primary = state.volumes[0];
  const allFiles = primary && { type: "openVolume", target: primary.id } satisfies LibraryMove;
  const destination = navigationRef === undefined ? undefined : "files-library";
  return <>
    {state.storage.status === "Loading" && <div className="mx-4 my-2"><Spinner label="Loading" /></div>}
    {state.storage.status === "Failed" && <Alert variant="destructive" data-alpha-files-storage-retry={retryRef === undefined ? undefined : ""}>
      <span>Storage unreadable</span>{refresh && <Button variant="ghost" size="sm" onClick={() => tell(refreshEvent)} ref={retryRef}
        data-alpha-thin-control={retryRef === undefined ? undefined : "files-library"}>Retry</Button>}</Alert>}
    {(state.storage.status === "Loaded" || state.volumes.length > 0) && (
      <>
        <div role="group" aria-label="Categories">
          {allFiles && owner(allFiles) && <FilesRow size="place" aria-label="All files" name="All files" icon={<Folder />}
            data-alpha-thin-control={destination} ref={navigationRef?.(allFiles)} onClick={() => tell(allFiles)} />}
          {categories.map(([kind, name]) => {
            const counted = state.tally.counts.find((count) => count.kind === kind);
            const Icon = icons[kind];
            const open = { type: "openCategory", kind } satisfies LibraryMove;
            const canOpen = owner(open);
            return <FilesRow key={kind} size="place" aria-label={name} aria-description={counted && `${counted.items} · ${sized(counted.bytes)}`} name={name} icon={<Icon />} count={counted === undefined ? undefined : String(counted.items)}
              data-alpha-thin-control={canOpen ? destination : undefined} ref={canOpen ? navigationRef?.(open) : undefined} disabled={!canOpen} onClick={() => tell(open)} />;
          })}
        </div>
        <h2 className="mx-2 mt-3.5 mb-1 text-caption font-semibold text-muted-foreground">Storage</h2>
        <div role="group" aria-label="Storage">
          {state.volumes.map((volume, index) => {
            const name = label(volume.id);
            const open = { type: "openVolume", target: volume.id } satisfies LibraryMove;
            const canOpen = owner(open);
            const row = standalone && canOpen && index < maxListedPosition
              ? navigationRef?.({ kind: "volume", move: open, index, ticket: state.storage.ticket }) : undefined;
            return (
              <FilesRow
                key={volume.id}
                size="place"
                aria-label={name}
                name={name}
                icon={<HardDrive />}
                detail={volume.total > 0 && <><span className="block">{`${sized(Math.max(0, volume.total - volume.used))} free of ${sized(volume.total)}`}</span><Progress className="mt-2 h-1.5" aria-label={`${name} used`} value={filled(volume.used, volume.total)} /></>}
                withholdDetails={standalone}
                data-alpha-thin-row={standalone ? "" : undefined}
                data-alpha-thin-control={row === undefined ? undefined : destination}
                data-screen-label={row === undefined ? undefined : `Open volume in position ${index + 1}`}
                data-screen-fully-visible={row === undefined ? undefined : ""}
                ref={row}
                disabled={!canOpen}
                onClick={libraryRowClick(open, tell)}
              />
            );
          })}
        </div>
        {owner({ type: "openTrash" }) && <FilesRow size="place" aria-label="Trash" name="Trash" icon={<Trash2 />} count={state.tally.trashed || undefined}
          data-consequence="none" data-alpha-thin-control={destination === undefined ? undefined : "files-trash"} ref={openTrashRef} onClick={() => tell({ type: "openTrash" })} />}
      </>
    )}
  </>;
}

function trashCancellation({ runtime, state, libraryRef, markedLayer, picked, keep }: Pick<FilesBrowserProps, "runtime" | "state"> & Pick<FileLayersProps, "keep"> & {
  readonly libraryRef: RefObject<HTMLDivElement | null>;
  readonly markedLayer: string;
  readonly picked: readonly Item[];
}): ComponentProps<typeof FilesCard>["thinReadOnlyCancel"] {
  const library = libraryRef.current;
  const readViewer = () => runtime.runSync(Effect.flatMap(PreviewMachine, (machine) => machine.get()));
  const viewer = readViewer();
  const preview = showingPreview(viewer);
  if (!library || previewItem(viewer) !== keep.preview || !preview && selectedFolderVisit(step(state, keep, "Owner").state) === undefined) return undefined;
  const readShown = () => runtime.runSync(Effect.flatMap(RecentMachine, (machine) => machine.get())).shown;
  const shown = readShown();
  const readGrant = () => Option.getOrUndefined(runtime.runSync(Effect.flatMap(Opened, (opened) => opened.grant(shown.grant))));
  const file = preview ? readGrant() : undefined;
  if (preview && (!loaded(viewer) || viewer.secret || picked.length !== 1 || picked[0]?.id !== viewer.item
    || picked[0].revision !== viewer.revision || shown.origin !== "InFolder" || shown.key !== viewer.item
    || file?.key !== viewer.item || file.revision !== viewer.revision)) return undefined;
  const destination = !preview ? markedLayer : viewer.kind !== "Media" ? "files-preview"
    : file?.mimeType.startsWith("audio/") ? "files-preview-audio" : "files-preview-video";
  const unchanged = (latest: FilesState) => libraryRef.current === library && library.isConnected
    && latest.listing === state.listing && latest.items === state.items
    && readViewer() === viewer && (!preview || readShown() === shown && readGrant() === file);
  const capture = (button: HTMLButtonElement) => {
    const question = button.closest(`[role="dialog"][data-alpha-thin-layer="${trashMoveLayer}"]`);
    const current = (latest: FilesState) => latest.deleting === state.deleting && latest.picked === state.picked && unchanged(latest)
      && seeScreen(button.ownerDocument)?.root === question;
    if (!question || !current(readFilesState(runtime))) return undefined;
    const arrived = (anchor: Element) => {
      const after = readFilesState(runtime);
      return !question.isConnected && !after.deleting.showing && unchanged(after)
        && (preview ? after.picked.length === 0 && anchor.matches('[data-alpha-subview="files-preview"]') && library.parentElement?.contains(anchor) === true
          : after.picked === state.picked && anchor === library);
    };
    return { current, arrived };
  };
  return {
    destination,
    ref: (button) => button ? thinScreenDestination(button, () => capture(button)?.arrived, state.deleting, "local-draft") : undefined,
    press: (button) => {
      const press = capture(button);
      if (!press) {
        reportScreenPress(button, Promise.resolve(false));
        return;
      }
      const answer = runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(keep, From.owner, press.current)));
      reportScreenPress(button, answer.then((exit) => Exit.isSuccess(exit) ? () => {
        const root = seeScreen(button.ownerDocument)?.root;
        return root !== undefined && press.arrived(root);
      } : false));
    },
  };
}

type FileLayersProps = {
  readonly keep: Extract<FilesEvent, { type: "keepFiles" }>;
  readonly keepSelection: ComponentProps<typeof FilesCard>["thinReadOnlyCancel"];
  readonly state: FilesState;
  /** Whether the destination sheet moves or copies, as the selection bar's Move or Copy opened it. */
  readonly destination: "move" | "copy";
  readonly destinationChooser?: {
    readonly layer: typeof destinationLayers[keyof typeof destinationLayers];
    readonly cancel?: ComponentProps<typeof FilesCard>["thinReadOnlyCancel"];
    readonly parent?: {
      readonly ref: RefCallback<HTMLButtonElement>;
      readonly press: (button: HTMLButtonElement, trusted: boolean) => void;
    };
  };
  readonly closeDestination: () => void;
  /** Called when the destination card closes, so the next one moves unless Copy opens it. */
  readonly onMoved: () => void;
  readonly picked: readonly Item[];
  readonly naming: Naming | undefined;
  readonly namingBack: "files-library" | "files-selection" | typeof singleSelectionLayer;
  readonly selectedDetailsClose: { readonly dialog: RefObject<HTMLDivElement | null>; readonly button: RefCallback<HTMLButtonElement> } | undefined;
  readonly closeDetails: (button?: HTMLButtonElement) => void;
  readonly shareClose: ComponentProps<typeof SheetContent>["closeButtonProps"];
  readonly setNaming: Dispatch<SetStateAction<Naming | undefined>>;
  readonly owner: (event: FilesEvent) => boolean;
  readonly tell: (event: FilesEvent) => void;
  readonly label: (handle: number) => string;
  readonly location: (item: Item) => string;
};

function seesDetails(dialog: Element): boolean {
  return dialog.querySelector('dl[aria-label="Details"]') !== null;
}

function FileLayers({ runtime, state, destination, destinationChooser, closeDestination, onMoved, picked, naming, namingBack, selectedDetailsClose, closeDetails, shareClose, setNaming, owner, tell, label, location, keepSelection, keep }: FileLayersProps & Pick<FilesProps, "runtime">) {
  const standalone = useStandaloneAppSurface();
  const [details] = detailed(state);
  const { change } = state;
  const parent = naming?.destination;
  const namingEvent = naming === undefined ? undefined : parent === undefined
    ? { type: "begin", work: naming.work, name: naming.name.trim() } as const
    : { type: "beginDestinationFolder", destinationTicket: parent.sheet.reading.ticket, name: naming.name.trim() } as const;
  const newDestination = { type: "beginDestinationFolder", destinationTicket: state.sheet.reading.ticket, name: unnamed } as const;
  const destinationFolderFailed = change.work === "NewFolder" && change.folder === state.sheet.trail.at(-1)
    && (change.attempt.outcome === "Refused" || change.attempt.outcome === "Unknown");
  const renamedFrom = naming?.work === "Rename" ? picked[0]?.name : undefined;
  const validDraft = namingEvent !== undefined && validFileName(namingEvent.name) !== undefined && owner(namingEvent);
  const destinationTitle = destination === "copy" ? "Copy to" : "Move to";
  const moveUp = { type: "moveUp", depth: state.sheet.trail.length - 1 } as const;
  const up = destinationChooser?.parent;
  const sameDestination = (current: FilesState) => parent !== undefined && parent.mode === destination && parent.picker.isConnected
    && current.sheet === parent.sheet && current.picked === parent.picked && current.items === parent.items && destinationReturnVisit(current) !== undefined;
  const nestedDraft = naming?.destination !== undefined && sameDestination(state) ? naming : undefined;
  const draftInFront = (control: HTMLElement) => {
    const dialog = control.closest(`[role='dialog'][data-alpha-thin-layer='${destinationFolderDraftLayer}']`);
    return dialog !== null && seeScreen(control.ownerDocument)?.root === dialog
      && sameDestination(readFilesState(runtime)) ? dialog : undefined;
  };
  const bindDestinationName = (input: HTMLInputElement | null) => {
    if (!input || !nestedDraft) return;
    return bindScreenFill(input, (value) => {
      const dialog = draftInFront(input);
      if (!dialog || value.length > input.maxLength || /[\r\n\t]/u.test(value)) return undefined;
      let entered = false;
      return { apply: () => { entered = fillElement(input, value); }, retainedField: true,
        confirmed: () => entered && draftInFront(input) === dialog && input.value === value };
    });
  };
  const cancelDestinationDraft = (button: HTMLButtonElement) => {
    const dialog = draftInFront(button);
    if (!nestedDraft || !dialog) return undefined;
    const { picker, mode } = nestedDraft.destination;
    return (anchor: Element) => anchor === picker && !dialog.isConnected && picker.getAttribute("data-alpha-thin-layer") === destinationLayers[mode]
      && sameDestination(readFilesState(runtime));
  };
  const closeNaming = (button?: HTMLButtonElement) => {
    const arrived = button && nestedDraft ? cancelDestinationDraft(button) : undefined;
    if (button && nestedDraft && arrived === undefined) {
      reportScreenPress(button, Promise.resolve(false));
      return;
    }
    setNaming((draft) => draft === naming ? undefined : draft);
    if (button && arrived) reportScreenPress(button, Promise.resolve(() => {
      const root = seeScreen(button.ownerDocument)?.root;
      return root !== undefined && arrived(root);
    }));
  };
  const bindDestinationDraftCancel = (button: HTMLButtonElement | null) => {
    if (!button || !nestedDraft) return;
    return thinScreenDestination(button, () => cancelDestinationDraft(button), nestedDraft, "local-draft");
  };
  const submitName = () => {
    if (validDraft) { tell(namingEvent); closeNaming(); }
  };
  const offerCreate = (element: HTMLButtonElement | null) => {
    if (!element || namingEvent?.type !== "begin" || naming?.work !== "NewFolder") return;
    return thinScreenReview(element, naming, async () => {
      const draft = await runtime.runPromise(prepareScreenFolder(namingEvent.name));
      if (draft === undefined) return undefined;
      const destination = folderLocation(label(state.trail[0] ?? 0), draft.operation.parent);
      return {
        title: "Create folder",
        detail: `Create “${draft.operation.name}” in ${destination}.`,
        perform: async (current) => {
          const outcome = await runtime.runPromise(commitScreenFolder(draft, current));
          if (outcome === "applied") closeNaming();
          return outcome;
        },
      };
    });
  };
  return (
    <>
      <FilesCard
        open={state.deleting.showing}
        screen={keepSelection ? "reviewed" : standalone ? "withheld" : "asks"}
        readOnlyScreen={keepSelection ? { label: "Move to Trash" } : undefined}
        thinReadOnlyLayer={keepSelection ? trashMoveLayer : undefined}
        thinReadOnlyCancel={keepSelection}
        consequence="destructive"
        onOpenChange={(open) => { if (!open && owner(keep)) tell(keep); }}
        title={`Move ${picked.length === 1 ? `“${picked[0]?.name}”` : `${picked.length} items`} to the Trash?`}
        message={owner({ type: "confirmDelete" }) ? undefined : "What is selected changed"}
        cancelLabel={owner(keep) ? "Cancel" : undefined}
        confirmLabel={owner({ type: "confirmDelete" }) ? "Delete" : undefined}
        onConfirm={() => tell({ type: "confirmDelete" })}
      />
      <FilesCard open={details !== undefined} onOpenChange={(open) => { if (!open) closeDetails(); }} title={details?.name ?? ""}
        thinReadOnlyLayer={selectedDetailsClose === undefined ? undefined : selectedDetailsLayer}
        readOnlyScreen={selectedDetailsClose === undefined ? undefined : { label: "File details", ref: selectedDetailsClose.dialog }}>
        {details !== undefined && (
          <dl aria-label="Details" data-screen-withheld={selectedDetailsClose === undefined ? undefined : ""}
            className="mt-2 grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-2.5 text-base">
            <dt className="text-muted-foreground">Type</dt><dd className="wrap-anywhere">{typeOf(details)}</dd>
            {details.kind !== "Folder" && <><dt className="text-muted-foreground">Size</dt><dd className="wrap-anywhere">{details.bytes >= 1024 ? `${sized(details.bytes)} (${details.bytes.toLocaleString()} bytes)` : sized(details.bytes)}</dd></>}
            {details.revision > 0 && Number.isFinite(details.revision) && <><dt className="text-muted-foreground">Modified</dt><dd className="wrap-anywhere"><time dateTime={new Date(details.revision).toISOString()}>{changedFully.format(new Date(details.revision))}</time></dd></>}
            <dt className="text-muted-foreground">Location</dt><dd className="wrap-anywhere">{location(details)}</dd>
          </dl>
        )}
        <div className="mt-4.5 flex justify-end"><button type="button" className={filesCardCancel}
          onClick={(event) => closeDetails(event.currentTarget)} ref={selectedDetailsClose?.button}
          data-screen-press-receipt={selectedDetailsClose === undefined ? undefined : ""}
          data-screen-label={selectedDetailsClose === undefined ? undefined : "Close details"}
          data-alpha-thin-control={selectedDetailsClose === undefined ? undefined : singleSelectionLayer}>Close</button></div>
      </FilesCard>
      <FilesCard
        screen={parent !== undefined && nestedDraft === undefined ? "withheld" : "draft"}
        thinDraft={parent === undefined ? { layer: naming?.work === "Rename" ? "files-rename" : "files-new-folder", back: namingBack, confirmRef: offerCreate }
          : nestedDraft === undefined ? undefined : { layer: destinationFolderDraftLayer, back: destinationLayers[parent.mode],
            cancel: { ref: bindDestinationDraftCancel, press: closeNaming }, withholdConfirm: true, revision: nestedDraft.edits }}
        open={naming !== undefined}
        onOpenChange={(open) => { if (!open) closeNaming(); }}
        title={naming?.work === "Rename" ? "Rename" : "New folder"}
        cancelLabel="Cancel"
        confirmLabel={naming?.work === "Rename" ? "Rename" : "Create"}
        confirmDisabled={!validDraft}
        onConfirm={submitName}
      >
        <form onSubmit={(event) => { event.preventDefault(); submitName(); }}>
          <Input
            ref={bindDestinationName}
            aria-label="Name"
            data-alpha-thin-control=""
            data-screen-value-withheld={parent === undefined ? undefined : ""}
            maxLength={255}
            value={naming?.name ?? ""}
            invalid={namingEvent !== undefined && namingEvent.name !== "" && namingEvent.name !== renamedFrom && (validFileName(namingEvent.name) === undefined || !owner(namingEvent))}
            onFocus={(event) => {
              const dot = naming?.work === "Rename" && picked[0]?.kind !== "Folder" ? event.target.value.lastIndexOf(".") : -1;
              event.target.setSelectionRange(0, dot > 0 ? dot : event.target.value.length);
            }}
            onChange={(event) => {
              const name = event.target.value;
              setNaming(naming && (naming.destination === undefined ? { ...naming, name } : { ...naming, name, edits: naming.edits + 1 }));
            }}
            className="rounded-md"
          />
        </form>
      </FilesCard>
      <Dialog open={change.clash.showing} onOpenChange={(open) => { if (!open && owner({ type: "goBack" })) tell({ type: "goBack" }); }}>
        <DialogContent data-screen-asks="">
          <DialogTitle>Name conflict</DialogTitle>
          <div className="flex flex-col gap-2">
            {owner({ type: "keepBoth" }) && <Button consequence="outward" onClick={() => tell({ type: "keepBoth" })}>Keep both</Button>}
            {owner({ type: "replaceThem" }) && <Button variant="destructive" onClick={() => tell({ type: "replaceThem" })}>Replace</Button>}
            {owner({ type: "goBack" }) && <Button variant="secondary" onClick={() => tell({ type: "goBack" })}>Back</Button>}
          </div>
        </DialogContent>
      </Dialog>
      <FilesCard
        open={state.sheet.open}
        onOpenChange={(open) => { if (!open) closeDestination(); }}
        title={destinationTitle}
        screen={destinationChooser === undefined ? "withheld" : undefined}
        readOnlyScreen={destinationChooser === undefined ? undefined : { label: destinationTitle }}
        thinReadOnlyLayer={destinationChooser?.layer}
        thinReadOnlyCancel={destinationChooser?.cancel}
        cancelLabel="Cancel"
        confirmLabel={destination === "copy" ? "Copy here" : "Move here"}
        confirmDisabled={!owner({ type: "begin", work: destination === "copy" ? "CopyTo" : "MoveTo", name: "" })}
        onConfirm={() => { onMoved(); tell({ type: "begin", work: destination === "copy" ? "CopyTo" : "MoveTo", name: "" }); }}
      >
        <nav aria-label="Destination path" className="flex min-h-10 items-center gap-1 text-meta text-muted-foreground">
          {owner(moveUp) && <Button variant="ghost" size="icon" aria-label="Parent folder" ref={up?.ref}
            data-screen-withheld={up === undefined ? "" : undefined} data-screen-press-receipt={up === undefined ? undefined : ""}
            data-alpha-thin-control={up === undefined ? undefined : destinationChooser?.layer}
            onClick={(event) => { if (up) up.press(event.currentTarget, event.isTrusted); else tell(moveUp); }}><ChevronLeft /></Button>}
          <span aria-current="location" data-screen-withheld="" className="min-w-0 flex-1 wrap-anywhere">{state.sheet.trail.length === 0 ? "Storage" : state.sheet.trail.map(label).join(" › ")}</span>
          {owner(newDestination) && <button type="button" data-screen-withheld="" className={cn(filesCardCancel, "shrink-0 px-3 text-sm font-semibold text-foreground")} onClick={(event) => {
            const picker = event.currentTarget.closest("[role='dialog']");
            if (picker) setNaming({ work: "NewFolder", name: "", edits: 0, destination: { picker, sheet: state.sheet, picked: state.picked, items: state.items, mode: destination } });
          }}>New folder</button>}
        </nav>
        <div data-screen-withheld="" className="contents">
          {destinationFolderFailed && <Alert variant="warn">{change.attempt.outcome === "Unknown" ? "Couldn't confirm folder" : "Couldn't create folder"}</Alert>}
          {state.sheet.reading.status === "Loading" && <Spinner label="Reading the folder" />}
          {state.sheet.reading.status === "Failed" && <Alert variant="warn">Couldn't read folder</Alert>}
          <div role="group" aria-label="Folders" data-alpha-files-destination-read={destinationRead(state.sheet)}>
            {(state.sheet.trail.length === 0 ? state.volumes.map((volume) => volume.id) : state.sheet.folders).map((target) => (
              <button key={target} type="button" aria-label={`Open ${label(target)}`} disabled={!owner({ type: "moveInto", target })} onClick={() => tell({ type: "moveInto", target })} className={cn(focusRing, "flex min-h-12 w-full items-center gap-3 rounded-md px-2 text-left active:bg-accent disabled:opacity-40")}>
                <Folder className="size-5 shrink-0" /><span className="wrap-anywhere">{label(target)}</span>
              </button>
            ))}
          </div>
        </div>
      </FilesCard>
      <Sheet open={change.panel !== 0} onOpenChange={(open) => { if (!open && owner(closeShareEvent)) tell(closeShareEvent); }}>
        <SheetContent key={change.panel} title="Share" closeLabel={owner(closeShareEvent) ? "Close share" : undefined}
          withAskAlpha={shareClose !== undefined} closeButtonProps={shareClose}
          data-alpha-thin-layer={shareClose === undefined ? undefined : shareLayer}
          data-screen-withheld={shareClose === undefined ? "" : undefined}>
          <ListGroup surface="plain" data-screen-withheld="">
            {shares.map(([channel, name]) => owner({ type: "shareTo", channel }) && <ListRow key={channel} title={name} onClick={() => tell({ type: "shareTo", channel })} />)}
          </ListGroup>
        </SheetContent>
      </Sheet>
    </>
  );
}
