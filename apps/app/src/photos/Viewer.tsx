import { ChevronLeft, ChevronRight, Crop, Ellipsis, FolderInput, Heart, Info, Mail, MessageCircle, Pause, Pencil, Play, RotateCw, Share2, Trash2, Undo2, X } from "lucide-react";
import { Effect, Exit, type ManagedRuntime } from "effect";
import { Fragment, useCallback, useId, useMemo, useRef, useState, type CSSProperties, type PointerEvent, type ReactNode, type RefCallback, type RefObject } from "react";
import { Button, Mark, Menu, MenuContent, MenuItem, MenuTrigger, Sheet, SheetContent, Slider, Spinner, cn, dateFormat, dockClearance, focusRing, usePortalContainer, type SliderProps } from "@repo/ui";
import { useMachine } from "../../gen/app__photos__viewer.react.ts";
import { canBeginCrop, canCancelCrop, canCancelEdit, canPlay, canTrim, cancelEdit, cropUnits, maxZoom, panUnits, type Event, type Look, type Pan, type Viewer as ViewerState } from "../../gen/app__photos__viewer.ts";
import { Machine } from "../../gen/app__photos__viewer.effect.vibe";
import { taken, type Row } from "./catalog.vibe";
import { OpenedPhoto, photoEmailAllowed, photoLook, photoMessageType, type EditView, type MediaView } from "./viewer.vibe";
import { photoLooks } from "../platform/index.vibe";
import { ClipEditor, clipTenths, type ClipTrimRequest } from "./ClipEditor.tsx";
import { CropFrame, CropHeader, editFrame, editHeader, editTool } from "./CropFrame.tsx";
import { trashDaysLabel, trashDaysLeft } from "./Grid.tsx";
import { headingOf, shallow, useStore } from "../runtime/ui.tsx";
import { Time } from "../runtime/index.vibe";
import type { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { available, type Shell } from "../../gen/app__shell.ts";
import { fadeIn } from "../shell/ui.tsx";
import { launcherInnerHeader, launcherTop } from "../shell/ui.tsx";
import { From } from "../runtime/index.vibe";
import { bindScreenControlVisit, bindScreenFill, cameraCaptureDrawn, claimScreenPress, screenControlVisit, screenFullyVisible, screenMediaVisible, type OwnedScreenFill } from "../assistant/screen-dom.ts";
import { suiteCameraReturn, suiteScreenConfirmation, suiteScreenDestination, suiteScreenMenu } from "../assistant/suite-web-screen.ts";

const filters: readonly Look[] = ["Original", "Vivid", "Warm", "Cool", "Mono", "Fade", "Noir"];
type ClipEditEvent = Extract<Event, { type: "crop" | "rotate" | "trim" }>;
type ClipPress = Extract<ClipEditEvent, { type: "crop" | "rotate" }>;
type ClipEdit = ViewerState["edit"];
type ClipEditSource = {
  readonly player: HTMLVideoElement;
  readonly viewer: HTMLElement;
  readonly currentClip: (live: ViewerState) => boolean;
  readonly read: () => ViewerState | undefined;
};
type ClipEditReceipt = { readonly run: () => Promise<boolean>; readonly confirmed: () => boolean };
type VideoSoundControl = {
  readonly ready: boolean;
  readonly thin: boolean;
  readonly bind: RefCallback<HTMLButtonElement>;
  readonly press: (button: HTMLButtonElement) => void;
};
const toggleMute = { type: "toggleMute" } as const;
const muteLabel = (muted: boolean) => muted ? "Unmute video" : "Mute video";
const messages = {
  NoRefusal: "", Animated: "Animated photo", TooLarge: "Too large to edit", TooLong: "Too long to edit",
  NoRoom: "Not enough storage", NoEditor: "Can’t edit here",
};
const formatDate = dateFormat({ weekday: "short", month: "short", day: "numeric", year: "numeric" });
const formatTime = dateFormat({ timeStyle: "short" });
const hiddenChrome = "pointer-events-none opacity-0 focus-within:pointer-events-auto focus-within:opacity-100";
/**
 * While an item is looked at, its header and controls float over the media: the header under the launcher's status bar
 * on a fade 150px deep, and the controls on a fade just above Ask Alpha, so the media fills the screen above Ask Alpha.
 * The editor keeps them in its column.
 */
const viewerTop = "pointer-events-none absolute inset-x-0 top-0 z-10 bg-linear-to-b from-background/80 from-67% to-transparent pb-12.5";
/** The foot of the media and of its controls: 108px reserve above Ask Alpha, or 6px over the dock. */
const viewerReserve = "[--alpha-viewer-reserve:max(108px,calc(var(--alpha-dock-clearance,102px)+6px))] pb-(--alpha-viewer-reserve)";
const viewerFoot = "pointer-events-none absolute inset-x-0 bottom-(--alpha-viewer-reserve) z-10 flex flex-col";
const dragX = "--alpha-photo-drag-x";
const dragY = "--alpha-photo-drag-y";
const panStep = panUnits / 8;
const swipeBack = "data-[swipe=back]:transition-[translate] data-[swipe=back]:duration-fast";
/** Solid-black 1x1 PNG data URI preventing WebView's default play-icon video poster when a clip has no thumbnail. */
const blackVideoPoster = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";

interface PanGesture {
  readonly image: HTMLImageElement;
  readonly photo: number;
  readonly room: Pan;
  readonly from: Pan;
  pending: Pan;
}

function boundedPan(value: number): number {
  return Math.min(panUnits, Math.max(-panUnits, Math.round(value)));
}

function clipTime(tenths: number): string {
  const seconds = Math.floor(tenths / 10);
  return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}`;
}

function clipScale(cropped: boolean): number {
  return cropped ? 130 : 100;
}

function infoSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return "";
  const units = ["B", "KB", "MB", "GB"];
  let unit = 0;
  let value = bytes;
  while (value >= 1000 && unit < units.length - 1) {
    value /= 1000;
    unit += 1;
  }
  return `${unit === 0 || value >= 10 ? Math.round(value) : value.toFixed(1)} ${units[unit]}`;
}

/**
 * Media frame (`data-alpha-photo-frame`): the largest 3:4 frame the media area holds, centred,
 * 412 by 549px on a 412px screen and letterboxed in landscape.
 */
const mediaFrame = "h-[min(133.333cqw,100cqh)] w-[min(100cqw,75cqh)]";
/** A photo whole inside that frame, which clips it when zoomed and is what it pans within. */
const stillFrame = "pointer-events-none absolute top-1/2 left-1/2 w-[min(100cqw,calc(100cqh*var(--alpha-photo-ratio)))] max-w-none object-contain";

function stillStyle(ratio: number, zoom: number, pan: Pan): CSSProperties & Record<"--alpha-photo-ratio", number> {
  return { "--alpha-photo-ratio": ratio, aspectRatio: ratio, transform: imageTransform(zoom, pan) };
}

/** Whether a clip has played to where it stops: its end, or the end of its trim in the editor. */
function atEnd(view: ViewerState): boolean {
  return view.position >= (view.editing ? view.edit.end : view.duration);
}

const wholeView = (view: ViewerState | undefined) => view;
const messagesAvailable = (shell: Shell | undefined) => shell !== undefined && available(shell, "Messages");
const positionOf = (view: ViewerState | undefined) => view?.position ?? 0;

/** A playing clip moves its position several times a second, which only its bar, its time and the trim playhead show: the rest of the viewer stays still until anything else changes. */
function samePlaying(previous: ViewerState | undefined, next: ViewerState | undefined): boolean {
  if (previous === next) return true;
  if (previous === undefined || next === undefined || !previous.playing || !next.playing || atEnd(previous) !== atEnd(next)) return false;
  return shallow({ ...previous, position: 0 }, { ...next, position: 0 });
}

/** What shows the playing position, re-rendered on each step of it without the viewer around it. */
function AtPosition({ runtime, children }: { readonly runtime: Props["runtime"]; readonly children: (position: number) => ReactNode }) {
  return children(useMachine(runtime, positionOf).state);
}

/** Seeks a clip to where a trim handle is dragged once its earlier seek has landed, so seeks never queue up behind the finger. */
function useScrub(videoRef: RefObject<HTMLVideoElement | null>) {
  const wantedRef = useRef<{ readonly clip: HTMLVideoElement; readonly tenths: number; readonly current?: () => boolean } | undefined>(undefined);
  const to = (clip: HTMLVideoElement, tenths: number, current?: () => boolean) => {
    if (current?.() === false) return;
    wantedRef.current = clip.seeking ? { clip, tenths, current } : undefined;
    if (!clip.seeking) clip.currentTime = tenths / 10;
  };
  const landed = () => {
    const wanted = wantedRef.current;
    wantedRef.current = undefined;
    if (wanted !== undefined && videoRef.current === wanted.clip) to(wanted.clip, wanted.tenths, wanted.current);
  };
  return { to, landed, drop: () => { wantedRef.current = undefined; } };
}

function imageTransform(zoom: number, pan: Pan): string {
  const axis = (name: string, offset: number, container: string) =>
    `calc(-50% + max(0px, (${zoom * 100}% - ${container}) / 2) * var(${name}, ${offset / panUnits}))`;
  return `translate(${axis(dragX, pan.x, "100cqw")}, ${axis(dragY, pan.y, "100cqh")}) scale(${zoom})`;
}

interface Props {
  readonly runtime: ManagedRuntime.ManagedRuntime<Machine | OpenedPhoto | Time | ShellMachine, unknown>;
  readonly before?: number;
  readonly after?: number;
  readonly row?: Row;
  readonly inTrash: boolean;
  readonly stillScreenAllowed: boolean;
  readonly privateScreenDetails?: boolean;
  readonly albumNamesFor: (itemId: string) => readonly string[];
  readonly onBack: () => void;
  readonly onBorrowedBack: (photo: number, ticket: number, returnNonce: string) => Promise<boolean>;
  readonly backToCamera: boolean;
  /** Whether Photos would take a favorite, a share or a deletion of the open item now. */
  readonly canRequest: boolean;
  readonly gridBack?: { readonly layer: string; readonly bind: RefCallback<HTMLButtonElement> };
  readonly onAddToAlbum?: () => void;
  readonly onRecover?: () => void;
  readonly onDelete?: () => void;
}

function buildMediaFacts(
  state: ViewerState,
  loadedRow: Row | undefined,
  current: MediaView,
  date: Date | undefined,
  albumNamesFor: (id: string) => readonly string[],
) {
  const info = state.info ? loadedRow?.item : undefined;
  const duration = info?.duration;
  return info === undefined ? [] : [
    { label: "Date", value: date === undefined ? "" : `${formatDate.format(date)} ${formatTime.format(date)}` },
    { label: "File", value: info.name ?? "" },
    { label: "Size", value: infoSize(info.size || current.browser?.file.size || 0) },
    { label: "Dimensions", value: info.width > 0 && info.height > 0 ? `${info.width} × ${info.height}` : "" },
    { label: "Length", value: state.kind === "Clip" && duration !== undefined && duration > 0 && Number.isFinite(duration) ? clipTime(duration * 10) : "" },
    { label: "Folder", value: loadedRow?.kind === "phone" ? loadedRow.item.folder?.replace(/\/+$/u, "") ?? "" : "" },
    { label: "Albums", value: albumNamesFor(info.id).join(", ") },
  ].filter(({ value }) => value !== "");
}

function bindViewerCrop(
  runtime: Props["runtime"],
  state: ViewerState,
  button: HTMLButtonElement | null,
  target: string | undefined,
  cancel: boolean,
) {
  if (!button || target === undefined) return undefined;
  const current = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const visit = (view: ViewerState) => JSON.stringify([view.open, view.read.ticket, view.revision, view.edit]);
  const source = visit(state);
  const revision = state.preview.revision;
  return suiteScreenDestination(button, () => {
    const shown = button.closest("[data-alpha-subview]");
    const before = current();
    if (!shown || visit(before) !== source || before.preview.revision !== revision || before.cropping !== cancel
      || !(cancel ? canCancelCrop(before, "Owner") : canBeginCrop(before, "Owner"))
      || shown.getAttribute(cancel ? "data-alpha-suite-ready" : "data-alpha-photo-editor-decoded") !== String(revision)) return undefined;
    return (drawn) => {
      const after = current();
      return visit(after) === source && after.preview.revision === revision + 1 && after.cropping !== cancel
        && (!cancel || drawn.getAttribute("data-alpha-photo-editor-decoded") === String(revision + 1));
    };
  }, JSON.stringify([source, revision, cancel]));
}

function StillEditTools({ state, allows, rotate, crop, cropActive, offersStillRotate, stillEditReady, stillPreview, attachCrop, cropTarget, openCrop, swatchSource, action }: {
  readonly state: ViewerState;
  readonly allows: (event: Event) => boolean;
  readonly rotate: Event;
  readonly crop: Event;
  readonly cropActive: boolean;
  readonly offersStillRotate: boolean;
  readonly stillEditReady: boolean;
  readonly stillPreview: (revision: number, look: Look, turns: number) => string;
  readonly attachCrop: RefCallback<HTMLButtonElement>;
  readonly cropTarget: string | undefined;
  readonly openCrop: () => void;
  readonly swatchSource: string | undefined;
  readonly action: (event: Event) => void;
}) {
  return (
    <div aria-label="Photo edit tools" className="mt-6.5 flex shrink-0 flex-col gap-5 px-4 pb-4 landscape:mt-2 landscape:gap-2">
      <div className="flex items-center justify-center gap-4">
        <Button variant="secondary" size="icon" className={editTool} aria-label="Rotate" disabled={!allows(rotate)}
          data-alpha-suite-control={offersStillRotate ? "photos-still-editor" : undefined}
          data-alpha-suite-ready={offersStillRotate ? stillPreview(state.preview.revision + 1, state.edit.look, (state.edit.turns + 1) % 4) : undefined}
          onClick={() => action(rotate)}><RotateCw /></Button>
        <Button ref={state.kind === "Still" ? attachCrop : undefined} variant="secondary" size="icon" aria-label="Crop"
          data-alpha-suite-control={cropTarget === undefined ? undefined : "photos-crop"} data-alpha-suite-ready={cropTarget}
          aria-pressed={cropActive} disabled={!allows(crop)} onClick={openCrop}
          className={cropActive ? "bg-foreground text-background hover:bg-foreground/90 active:bg-foreground/80" : editTool}><Crop /></Button>
        {allows({ type: "retryPreview" }) && <Button variant="secondary" onClick={() => action({ type: "retryPreview" })}>Retry preview</Button>}
      </div>
      <div role="group" aria-label="Photo filters" className="flex gap-3 overflow-x-auto p-1">
        {filters.map((look) => {
          const change = { type: "restyle", look } satisfies Event;
          const offersFilter = stillEditReady && allows(change);
          return <Button key={look} variant="ghost" aria-label={look} aria-pressed={state.edit.look === look}
            data-alpha-suite-control={offersFilter ? "photos-still-editor" : undefined}
            data-alpha-suite-ready={offersFilter ? stillPreview(state.preview.revision + 1, look, state.edit.turns) : undefined}
            className="group h-auto min-w-14.5 flex-col gap-2 rounded-xl p-0 text-caption hover:bg-transparent" disabled={state.edit.look !== look && !allows(change)} onClick={() => action(change)}>
            <span className="relative size-14.5 overflow-hidden rounded-xl bg-secondary group-aria-pressed:outline-solid group-aria-pressed:outline-focus group-aria-pressed:outline-foreground">
              {swatchSource && <img src={swatchSource} alt="" className="absolute inset-0 size-full object-cover" style={{ filter: photoLooks[photoLook(look)], transform: `rotate(${state.edit.turns * 90}deg)` }} />}
            </span>
            <span className={state.edit.look === look ? "text-foreground" : "text-muted-foreground"}>{look}</span>
          </Button>;
        })}
      </div>
    </div>
  );
}

type ViewerControlHandlers = {
  readonly allows: (event: Event) => boolean;
  readonly action: (event: Event) => void;
  readonly editAction: (event: Event) => void;
  readonly control: (label: string, event: Event, icon: React.ReactNode, consequence?: "none", disabled?: boolean) => React.ReactNode;
};

function ViewerActionBars({ runtime, state, canRequest, showing, chrome, positionId, canSeekClip, seek, positionThumb, before, after, inTrash, allows, action, editAction, control, offersClipOpening, offersStillOpening, thinClip, clipOpening, stillPreview, keepInfoButton, infoLabel, openInfoLayer, videoSound }: ViewerControlHandlers & {
  readonly runtime: Props["runtime"];
  readonly state: ViewerState;
  readonly canRequest: boolean;
  readonly showing: boolean;
  readonly chrome: boolean;
  readonly positionId: string;
  readonly canSeekClip: boolean;
  readonly seek: (position: number) => void;
  readonly positionThumb: NonNullable<SliderProps["thumbProps"]>;
  readonly before: number | undefined;
  readonly after: number | undefined;
  readonly inTrash: boolean;
  readonly offersClipOpening: boolean;
  readonly offersStillOpening: boolean;
  readonly thinClip: string | undefined;
  readonly clipOpening: string;
  readonly stillPreview: (revision: number, look: Look, turns: number) => string;
  readonly keepInfoButton: RefCallback<HTMLButtonElement>;
  readonly infoLabel: string;
  readonly openInfoLayer: string | undefined;
  readonly videoSound: VideoSoundControl;
}) {
  return (
    <>
      {!state.editing && showing && state.kind === "Clip" && <div data-screen-withheld={chrome ? undefined : ""}
        className={cn("pointer-events-auto mx-4 mb-2 shrink-0 rounded-xl bg-background/80 p-3 text-sm motion-safe:transition-opacity", !chrome && hiddenChrome)}>
        <label htmlFor={positionId} className="sr-only">Video position</label>
        <AtPosition runtime={runtime}>{(position) => <>
          <Slider id={positionId} thumbProps={positionThumb} aria-label="Video position" min={0} max={Math.max(1, state.duration)} step={1} value={position}
            aria-valuetext={`${(position / 10).toFixed(1)} of ${(state.duration / 10).toFixed(1)} seconds`} disabled={!canSeekClip}
            onValueChange={seek} />
          <div className="flex items-center gap-3">
            <span aria-live="off" className="flex-1 tabular-nums">{clipTime(position)} / {clipTime(state.duration)}</span>
            {allows(toggleMute) && <Button ref={videoSound.bind} variant="ghost" className="h-11 rounded-full bg-foreground/15 px-4 font-normal"
              aria-label={muteLabel(state.muted)} aria-pressed={state.muted}
              data-alpha-suite-control={videoSound.thin ? "" : undefined}
              data-alpha-suite-ready={videoSound.thin ? String(state.muted) : undefined}
              data-screen-press-receipt={videoSound.ready && !videoSound.thin ? "" : undefined}
              data-screen-observe-only={videoSound.ready ? undefined : ""}
              onClick={(event) => videoSound.press(event.currentTarget)}>{muteLabel(state.muted)}</Button>}
          </div>
        </>}</AtPosition>
      </div>}
      {!state.editing && showing && <div role="toolbar" aria-label="Photo controls" data-screen-withheld={chrome ? undefined : ""}
        className={cn("pointer-events-auto relative flex shrink-0 justify-around gap-0.5 px-4 pt-2 pb-3 motion-safe:transition-opacity before:pointer-events-none before:absolute before:inset-x-0 before:-top-7 before:bottom-0 before:-z-10 before:bg-linear-to-t before:from-background/80 before:from-70% before:to-transparent", !chrome && hiddenChrome)}>
        {before !== undefined && allows({ type: "swipe", neighbour: before }) && <Button className="sr-only focus:not-sr-only" variant="ghost" size="icon" aria-label="Previous photo" onClick={() => action({ type: "swipe", neighbour: before })}><ChevronLeft /></Button>}
        {!inTrash && control(state.favourite ? "Remove from favorites" : "Favorite", { type: "toggleFavourite" }, <Heart className={state.favourite ? "fill-current" : undefined} />, "none", !canRequest)}
        {!inTrash && allows({ type: "startEdit" }) && <Button variant="ghost" size="icon" aria-label={state.kind === "Clip" ? "Edit video" : "Edit photo"}
          data-alpha-suite-control={offersClipOpening ? "photos-clip-editor" : offersStillOpening ? "photos-still-editor" : thinClip === "photos-clip-viewer" && chrome ? "" : undefined}
          data-alpha-suite-ready={offersClipOpening ? clipOpening : offersStillOpening ? stillPreview(state.preview.revision + 1, "Original", 0) : undefined}
          onClick={() => editAction({ type: "startEdit" })}><Pencil /></Button>}
        {!inTrash && allows({ type: "toggleInfo" }) && <Button ref={keepInfoButton} variant="ghost" size="icon" aria-label={infoLabel} data-alpha-suite-control={openInfoLayer}
          onClick={() => action({ type: "toggleInfo" })}><Info /></Button>}
        {after !== undefined && allows({ type: "swipe", neighbour: after }) && <Button className="sr-only focus:not-sr-only" variant="ghost" size="icon" aria-label="Next photo" onClick={() => action({ type: "swipe", neighbour: after })}><ChevronRight /></Button>}
      </div>}
    </>
  );
}

function ViewerHeader({ state, clipEditor, showing, chrome, returnGrid, bindBorrowedBack, backLabel, thinEditReady, clipCancel, bindClipCancel, stillCancel, stillOriginal, close, day, expiry, date, privateScreenDetails, photosMenu, actions, preview, canEditClip, allows, action, editAction, control }: ViewerControlHandlers & {
  readonly state: ViewerState;
  readonly clipEditor: boolean;
  readonly showing: boolean;
  readonly chrome: boolean;
  readonly returnGrid: Props["gridBack"];
  readonly bindBorrowedBack: RefCallback<HTMLButtonElement> | undefined;
  readonly backLabel: string;
  readonly thinEditReady: boolean;
  readonly clipCancel: boolean;
  readonly bindClipCancel: RefCallback<HTMLButtonElement>;
  readonly stillCancel: boolean;
  readonly stillOriginal: string;
  readonly close: () => void;
  readonly day: string;
  readonly expiry: number | undefined;
  readonly date: Date | undefined;
  readonly privateScreenDetails?: boolean;
  readonly photosMenu: readonly { readonly label: string; readonly icon: React.ReactNode; readonly select: () => void }[];
  readonly actions: ReturnType<typeof suiteScreenMenu> | undefined;
  readonly preview: EditView | undefined;
  readonly canEditClip: boolean;
}) {
  return (
    <div data-screen-withheld={chrome ? undefined : ""} className={state.editing ? "contents" : cn(viewerTop, launcherTop, !chrome && "opacity-0 focus-within:opacity-100")}>
      <header data-host-chrome="" className={cn("motion-safe:transition-opacity", clipEditor ? "flex shrink-0 items-center gap-2 bg-foreground/[0.066667] px-3 pt-3 pb-2" : state.editing ? editHeader : cn("pointer-events-auto flex min-h-13 shrink-0 items-center gap-0.5 px-2 in-data-[alpha-launcher]:gap-1.5", launcherInnerHeader), !chrome && hiddenChrome)}>
        <Button ref={clipCancel ? bindClipCancel : bindBorrowedBack ?? returnGrid?.bind} variant="ghost" size="icon" className={clipEditor ? "size-11" : state.editing ? undefined : "size-13 rounded-tile in-data-[alpha-launcher]:size-11"} aria-label={backLabel}
          data-alpha-suite-control={clipCancel ? "photos-clip-viewer" : stillCancel ? "photos-still-viewer" : bindBorrowedBack ? "" : returnGrid?.layer}
          data-alpha-suite-ready={stillCancel ? stillOriginal : undefined}
          onClick={close}>{state.editing && !clipEditor ? <X /> : <ChevronLeft />}</Button>
        {clipEditor ? <h1 className="flex-1 text-base font-normal">Edit video</h1> : state.editing ? <div className="flex-1"><h1 className="sr-only">Edit photo</h1></div> : <div className="min-w-0 flex-1" data-screen-withheld={privateScreenDetails ? "" : undefined}>
          <h1 className="truncate text-base font-semibold">{day}</h1>
          {expiry !== undefined ? <span className="block truncate text-caption text-muted-foreground">{trashDaysLabel(expiry)}</span>
            : date && <time className="block truncate text-caption text-muted-foreground" dateTime={date.toISOString()}>{formatTime.format(date)}</time>}
        </div>}
        {!state.editing && showing && photosMenu.length > 0 && <Menu>
          <MenuTrigger asChild><Button {...actions?.trigger} variant="ghost" size="icon" aria-label="Photo actions"><Ellipsis /></Button></MenuTrigger>
          <MenuContent {...actions?.menu}>{photosMenu.map(({ label, icon, select }) => <MenuItem key={label} onSelect={select}>{icon}{label}</MenuItem>)}</MenuContent>
        </Menu>}
        {state.editing && preview?.canReplace && <Button variant="secondary" size="sm" className={editTool} aria-pressed={state.replace} disabled={!allows({ type: "chooseReplace", replace: !state.replace })} onClick={() => action({ type: "chooseReplace", replace: !state.replace })}>Replace</Button>}
        {state.editing && <Button key={clipEditor ? state.preview.revision : undefined} data-consequence="outward"
          className={clipEditor ? "h-11 px-4 text-base font-normal disabled:opacity-100" : "px-4.5"} size="sm"
          data-alpha-suite-control={thinEditReady ? "" : undefined}
          aria-label={clipEditor ? "Save video copy" : undefined} disabled={(!canEditClip && clipEditor) || !allows({ type: "save" })}
          onClick={() => editAction({ type: "save" })}>{state.replace ? "Replace" : "Save copy"}</Button>}
        {control("Check saved copy", { type: "checkCopy" }, <Info />)}
      </header>
    </div>
  );
}

function buildViewerMenu({ inTrash, canRequest, state, current, allows, action, useInMessages, before, after, onAddToAlbum, onRecover, onDelete }: {
  readonly inTrash: boolean;
  readonly canRequest: boolean;
  readonly state: ViewerState;
  readonly current: MediaView;
  readonly allows: (event: Event) => boolean;
  readonly action: (event: Event) => void;
  readonly useInMessages: boolean;
  readonly before: number | undefined;
  readonly after: number | undefined;
  readonly onAddToAlbum?: () => void;
  readonly onRecover?: () => void;
  readonly onDelete?: () => void;
}) {
  return [
    !inTrash && state.kind === "Still" && allows({ type: "askAlpha" }) && { label: "Ask Alpha", icon: <Mark aria-hidden className="size-5" />, select: () => action({ type: "askAlpha" }) },
    onAddToAlbum && { label: "Add to album", icon: <FolderInput />, select: onAddToAlbum },
    !inTrash && photoEmailAllowed(current.item) && allows({ type: "email" }) && { label: "Email", icon: <Mail />, select: () => action({ type: "email" }) },
    useInMessages && { label: "Use in Messages", icon: <MessageCircle />, select: () => action({ type: "useInMessages" }) },
    !inTrash && canRequest && allows({ type: "share" }) && { label: "Share", icon: <Share2 />, select: () => action({ type: "share" }) },
    !inTrash && canRequest && allows({ type: "trashOpen", neighbour: after ?? before ?? 0 }) && { label: "Delete", icon: <Trash2 />, select: () => action({ type: "trashOpen", neighbour: after ?? before ?? 0 }) },
    onRecover && { label: "Recover", icon: <Undo2 />, select: onRecover },
    onDelete && { label: "Delete this item forever", icon: <Trash2 />, select: onDelete },
  ].filter((item) => item !== undefined && item !== false);
}

function ViewerCropBody({ state, edited, cropReady, cancelCropTarget, onDecode, bindCrop, close, action }: {
  readonly state: ViewerState;
  readonly edited: EditView | undefined;
  readonly cropReady: string | undefined;
  readonly cancelCropTarget: string | undefined;
  readonly onDecode: (view: EditView) => void;
  readonly bindCrop: (button: HTMLButtonElement | null, target: string | undefined, cancel: boolean) => (() => void) | undefined;
  readonly close: () => void;
  readonly action: (event: Event) => void;
}) {
  return edited && edited.width > 0 && edited.height > 0 ? <CropFrame key={state.revision} source={edited} bounds={state.edit.bounds}
    onDecode={() => onDecode(edited)} thinReady={cropReady}
    thinCancel={cancelCropTarget === undefined ? undefined : { ref: (button) => bindCrop(button, cancelCropTarget, true), ready: cancelCropTarget }}
    onCancel={close} onApply={(bounds) => action({ type: "applyCrop", bounds })} /> : <>
    <CropHeader onCancel={close} />
    <div className="m-auto flex flex-col items-center gap-3 text-center" role="status">
      {state.unavailable ? <><p>Preview failed</p><Button variant="secondary" onClick={() => action({ type: "retryPreview" })}>Try again</Button></> : <Spinner label="Preparing photo" />}
    </div>
  </>;
}

function ViewerStatusBanners({ state, showRefusal, onDismissRefusal }: {
  readonly state: ViewerState;
  readonly showRefusal: boolean;
  readonly onDismissRefusal: () => void;
}) {
  return (
    <>
      {showRefusal && <div role="status" className="flex shrink-0 items-center justify-center gap-2 bg-background/80 px-4 py-2 text-center text-sm">
        <span>{messages[state.refusal]}</span>
        <Button variant="ghost" size="sm" onClick={onDismissRefusal}>Dismiss</Button>
      </div>}
      {state.save.outcome === "Unknown" && <p role="status" className="bg-background/80 px-4 py-2 text-center text-sm">{state.lookup.status === "Loaded" ? state.found ? "Saved copy found" : "No saved copy found" : "Save unconfirmed"}</p>}
    </>
  );
}

function PlayClipButton({ state, chrome, replay, canPlayOrPause, originalPlaybackRef, ownerPlayback }: {
  readonly state: ViewerState;
  readonly chrome: boolean;
  readonly replay: boolean;
  readonly canPlayOrPause: boolean;
  readonly originalPlaybackRef: RefCallback<HTMLButtonElement> | undefined;
  readonly ownerPlayback: () => void;
}) {
  return (
    <Button ref={originalPlaybackRef} data-alpha-suite-control={originalPlaybackRef === undefined ? undefined : ""}
      data-screen-withheld={state.playing && !chrome ? "" : undefined}
      variant="ghost" size="icon" className={cn("absolute top-1/2 left-1/2 z-20 size-18 -translate-1/2 rounded-full bg-background/70 font-normal text-foreground hover:bg-background/80 motion-safe:transition-opacity", state.playing && !chrome && hiddenChrome)}
      disabled={!canPlayOrPause && !replay} aria-label={state.playing ? "Pause video" : replay ? "Replay video" : "Play video"} onClick={ownerPlayback}>
      {state.playing ? <Pause className="size-7" /> : <Play className="size-7 fill-current" />}
    </Button>
  );
}

const photoVisit = (state: ViewerState) => `${state.open}:${state.read.ticket}:${state.revision}`;

// spec/app/photos/viewer.md, "Story: Look at a photo or video"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function viewerActions(runtime: Props["runtime"], viewerRef: RefObject<HTMLDivElement | null>, item: string) {
  return suiteScreenMenu({
    layer: "photos-viewer-actions",
    source: item,
    current: (trigger) => {
      const viewer = viewerRef.current;
      if (!viewer?.contains(trigger) || viewer.dataset.alphaPhotoItem !== item) return false;
      const live = runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
      return live.visible && live.chrome && !live.gone && !live.secure && !live.info && !live.editing && !live.cropping
        && live.openedBy === "Owner" && live.origin === "LibraryItem" && live.read.status === "Loaded" && photoVisit(live) === item;
    },
  });
}

function bindViewerInfo(
  button: HTMLButtonElement | null,
  infoScope: { readonly item: string } | undefined,
  viewerRef: RefObject<HTMLDivElement | null>,
  infoRef: RefObject<HTMLDivElement | null>,
  destination: "sheet" | "viewer",
) {
  return button === null || infoScope === undefined ? undefined : suiteScreenDestination(button, () => {
    const viewed = viewerRef.current;
    if (viewed === null || viewed.dataset.alphaPhotoItem !== infoScope.item) return undefined;
    return (anchor) => viewerRef.current === viewed && viewed.dataset.alphaPhotoItem === infoScope.item
      && (destination === "viewer" ? anchor === viewed
        : anchor === infoRef.current && anchor.getAttribute("data-state") === "open" && anchor.getAttribute("data-alpha-photo-item") === infoScope.item);
  });
}

function clipSoundControl({ runtime, standalone, soundReady, soundVisit, mountedClip }: {
  readonly runtime: Props["runtime"];
  readonly standalone: boolean;
  readonly soundReady: boolean;
  readonly soundVisit: { readonly clipEditVisit: string; readonly muted: boolean };
  readonly mountedClip: (control: HTMLElement) => ClipEditSource | undefined;
}): VideoSoundControl {
  const sendMute = (current?: (live: ViewerState) => boolean) =>
    runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(toggleMute, From.owner, current)));
  const prepareSound = (button: HTMLButtonElement) => {
    const source = soundReady ? mountedClip(button) : undefined;
    if (!source) return undefined;
    const drawn = (live: ViewerState, muted: boolean) => source.currentClip(live) && live.openedBy === "Owner"
      && !live.editing && !live.info && live.chrome && !live.unavailable && live.muted === muted && source.viewer.contains(button)
      && screenFullyVisible(button) && source.player.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA && source.player.muted === muted
      && button.getAttribute("aria-pressed") === String(muted) && button.getAttribute("aria-label") === muteLabel(muted);
    const current = (live: ViewerState) => drawn(live, soundVisit.muted);
    const before = source.read();
    if (!before || !current(before)) return undefined;
    return {
      run: async () => Exit.isSuccess(await sendMute(current)),
      confirmed: () => {
        const live = source.read();
        return live !== undefined && drawn(live, !soundVisit.muted);
      },
    };
  };
  return {
    ready: soundReady,
    thin: standalone && soundReady,
    bind: (button) => {
      if (!button || !soundReady) return undefined;
      if (!standalone) return bindScreenControlVisit(button, soundVisit);
      return suiteScreenConfirmation(button, JSON.stringify(soundVisit), async (press) => {
        const plan = prepareSound(button);
        const attempt: { done?: Promise<boolean> } = {};
        if (!plan || !press(() => { attempt.done = plan.run(); })) return false;
        return await attempt.done === true ? plan.confirmed : false;
      });
    },
    press: (button) => {
      if (!claimScreenPress(button, async () => {
        const plan = prepareSound(button);
        return plan !== undefined && await plan.run() ? plan.confirmed : false;
      })) void sendMute();
    },
  };
}

function useClipThinBindings({
  runtime, state, current, mediaShelf, videoRef, viewerRef, showing, clipEditor, inTrash, backToCamera, borrowed,
  canEditClip, preview, edited, standalone, stillScreenAllowed, chrome, decodingLoaded, allows, replay, toggle, scrub, seek,
}: {
  readonly runtime: Props["runtime"];
  readonly state: ViewerState;
  readonly current: MediaView;
  readonly mediaShelf: { snapshot(): MediaView };
  readonly videoRef: RefObject<HTMLVideoElement | null>;
  readonly viewerRef: RefObject<HTMLDivElement | null>;
  readonly showing: boolean;
  readonly clipEditor: boolean;
  readonly inTrash: boolean;
  readonly backToCamera: boolean;
  readonly borrowed: boolean;
  readonly canEditClip: boolean;
  readonly preview: EditView | undefined;
  readonly edited: EditView | undefined;
  readonly standalone: boolean;
  readonly stillScreenAllowed: boolean;
  readonly chrome: boolean;
  readonly decodingLoaded: boolean;
  readonly allows: (event: Event) => boolean;
  readonly replay: boolean;
  readonly toggle: () => Promise<boolean> | undefined;
  readonly scrub: ReturnType<typeof useScrub>;
  readonly seek: (position: number) => void;
}) {
  const showingClip = showing && state.kind === "Clip" && !inTrash;
  const borrowedClip = showingClip && borrowed && decodingLoaded;
  const libraryClipLayer = showingClip && !backToCamera && state.origin !== "BorrowedCameraCapture"
    ? (clipEditor ? "photos-clip-editor" : "photos-clip-viewer") : undefined;
  const thinClip = borrowedClip ? "photos-camera-video" : libraryClipLayer;
  const currentEditPreview = clipEditor && showing && canEditClip && preview?.image === current.uri;
  const publishedEditPreview = currentEditPreview && edited?.image === current.uri
    && state.preview.showing && state.preview.shown === state.preview.revision;
  const thinEditReady = thinClip === "photos-clip-editor" && currentEditPreview;
  const thinOpeningReady = thinEditReady && publishedEditPreview;
  const ownerLibraryClip = stillScreenAllowed && !state.secure && current.uri !== ""
    && state.openedBy === "Owner" && state.origin === "LibraryItem";
  const ordinaryOwnerClip = standalone && ownerLibraryClip;
  const clipEditVisit = useMemo(
    () => JSON.stringify([state.open, state.read.ticket, state.revision, state.preview.revision, current.uri]),
    [state.open, state.read.ticket, state.revision, state.preview.revision, current.uri],
  );
  const mountedClip = (control: HTMLElement): ClipEditSource | undefined => {
    const player = videoRef.current;
    const viewer = viewerRef.current;
    if (!player || !viewer?.contains(player) || !viewer.contains(control)) return undefined;
    const currentClip = (live: ViewerState) => {
      const media = mediaShelf.snapshot();
      return videoRef.current === player && viewerRef.current === viewer && player.isConnected && player.getAttribute("src") === current.uri
        && media.photo === state.open && media.uri === current.uri && live.visible && !live.gone && !live.secure
        && live.origin === state.origin && live.openedBy === state.openedBy
        && live.kind === "Clip" && live.open === state.open && live.read.status === "Loaded" && live.read.ticket === state.read.ticket
        && live.revision === state.revision
        && (!borrowedClip || (screenFullyVisible(control) && screenMediaVisible(player)
          && player.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA && player.currentSrc === player.src));
    };
    const read = () => {
      const live = runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
      return currentClip(live) ? live : undefined;
    };
    return { player, viewer, currentClip, read };
  };
  const canPlayOrPause = allows({ type: "play" }) || allows({ type: "pause" });
  const canPreview = canEditClip && (canPlayOrPause || replay);
  const originalClip = libraryClipLayer === "photos-clip-viewer" || borrowedClip;
  const originalPlayback = originalClip && chrome && !state.info && decodingLoaded && canPlayOrPause;
  const playbackRange = originalPlayback ? { start: 0, end: state.duration } : thinOpeningReady && canPreview ? state.edit : undefined;
  const playbackWitness = (ordinaryOwnerClip || borrowedClip) && playbackRange !== undefined ? JSON.stringify([
    clipEditVisit, state.editing, playbackRange.start, playbackRange.end, state.playing, state.playing ? null : state.position,
  ]) : undefined;
  const bindPlayback = (button: HTMLButtonElement | null) => {
    if (!button || playbackWitness === undefined || playbackRange === undefined) return undefined;
    return suiteScreenConfirmation(button, playbackWitness, async (press) => {
      const mounted = mountedClip(button);
      if (!mounted) return false;
      const exact = (playing: boolean) => {
        const live = mounted.read();
        const player = mounted.player;
        if (live === undefined || live.editing !== state.editing || live.preview.revision !== state.preview.revision
          || live.playing !== playing || player.paused === playing) return false;
        if (originalPlayback) {
          if (!live.chrome || live.info || live.duration !== playbackRange.end
            || button.getAttribute("aria-label") !== (playing ? "Pause video" : "Play video")) return false;
        } else if (!live.preview.showing || live.preview.shown !== state.preview.shown
          || live.edit.start !== playbackRange.start || live.edit.end !== playbackRange.end) return false;
        return !playing || (player.currentTime >= playbackRange.start / 10 && player.currentTime < playbackRange.end / 10);
      };
      if (!exact(state.playing)) return false;
      let finished: Promise<boolean> | undefined;
      if (!press(() => { finished = toggle(); })) return false;
      return (await finished) === true ? () => exact(!state.playing) : false;
    });
  };
  const canSeekClip = state.duration > 0 && allows({ type: "seek", position: 0 });
  const positionReady = canSeekClip && ownerLibraryClip && libraryClipLayer === "photos-clip-viewer"
    && chrome && !state.info && decodingLoaded && !state.playing && !state.unavailable;
  const positionVisit = useMemo(() => positionReady ? { clipEditVisit, duration: state.duration } : false,
    [positionReady, clipEditVisit, state.duration]);
  const bindPosition: RefCallback<HTMLSpanElement> = (thumb) => {
    if (!thumb) return undefined;
    const release = bindScreenControlVisit(thumb, positionVisit);
    if (!positionVisit) return release;
    const unbind = bindScreenFill(thumb, (text) => {
      const position = clipTenths(text);
      const source = mountedClip(thumb);
      if (!source || position === undefined || !allows({ type: "seek", position })) return undefined;
      const { player, viewer, read } = source;
      const drawn = (expected: number) => {
        const live = read();
        return live !== undefined && live.chrome && !live.info && !live.editing && !live.unavailable && !live.playing
          && live.duration === positionVisit.duration && live.position === expected && screenControlVisit(thumb) === positionVisit
          && viewer.contains(thumb) && screenFullyVisible(thumb)
          && thumb.getAttribute("aria-valuenow") === String(expected) && player.paused && !player.seeking
          && player.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA && player.currentSrc === player.src;
      };
      if (!drawn(state.position) || !Number.isFinite(player.duration) || position / 10 > player.duration) return undefined;
      return {
        apply: () => seek(position),
        confirmed: () => drawn(position) && Math.abs(player.currentTime - position / 10) < 0.05,
        waitForReadback: true,
      };
    });
    return () => { unbind(); release(); };
  };
  const positionThumb = {
    ref: bindPosition, "data-screen-fully-visible": "", "data-alpha-suite-control": standalone && positionReady ? "" : undefined,
  } satisfies SliderProps["thumbProps"];
  const soundReady = (ownerLibraryClip || borrowedClip) && originalClip && chrome && !state.info && decodingLoaded && allows(toggleMute);
  const soundVisit = useMemo(() => ({ clipEditVisit, muted: state.muted }), [clipEditVisit, state.muted]);
  const videoSound = clipSoundControl({ runtime, standalone, soundReady, soundVisit, mountedClip });
  const runEdit = (event: ClipEditEvent, currentDraft?: (live: ViewerState) => boolean) =>
    runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(event, From.owner, currentDraft)));
  const screenEdits = stillScreenAllowed && !state.secure && (!standalone || ordinaryOwnerClip && thinEditReady);
  const prepareEdit = (
    control: HTMLElement, source: ClipEditSource, event: ClipEditEvent, drawn: (edit: ClipEdit) => boolean, seek?: number,
  ): ClipEditReceipt | undefined => {
    if (!screenEdits || !publishedEditPreview || !allows(event)) return undefined;
    const previous = state.edit;
    const revision = state.preview.revision;
    const sameValue = event.type === "trim" && event.start === previous.start && event.end === previous.end;
    const exact = (live: ViewerState, edit: ClipEdit, expectedRevision: number) => source.currentClip(live)
      && live.openedBy === state.openedBy && live.origin === state.origin && live.editing && !live.unavailable
      && live.preview.revision === expectedRevision && source.viewer.contains(control)
      && shallow(live.edit.bounds, edit.bounds) && shallow(live.edit, { ...edit, bounds: live.edit.bounds });
    const published = (live: ViewerState) => live.preview.showing && live.preview.shown === live.preview.revision;
    const currentDraft = (live: ViewerState) => exact(live, previous, revision) && published(live) && drawn(previous);
    const before = source.read();
    if (before === undefined || !currentDraft(before)) return undefined;
    let accepted: ViewerState | undefined;
    return {
      async run() {
        const live = source.read();
        if (live === undefined || !currentDraft(live)) return false;
        if (sameValue) { accepted = live; return true; }
        const sent = await runEdit(event, currentDraft);
        if (Exit.isFailure(sent) || sent.value.state.preview.revision !== revision + 1) return false;
        const result = sent.value.state;
        const stillEdited = () => {
          const shown = source.read();
          return shown !== undefined && exact(shown, result.edit, result.preview.revision);
        };
        if (!stillEdited()) return false;
        if (seek !== undefined) {
          source.player.pause();
          scrub.to(source.player, seek, stillEdited);
        }
        accepted = result;
        return true;
      },
      confirmed() {
        const live = source.read();
        return accepted !== undefined && live !== undefined && exact(live, accepted.edit, accepted.preview.revision)
          && published(live) && source.player.getClientRects().length > 0 && drawn(accepted.edit)
          && (sameValue || seek === undefined || (source.player.paused && !source.player.seeking
            && Math.abs(source.player.currentTime - seek / 10) < 0.05));
      },
    };
  };
  const preparePress = (button: HTMLButtonElement, event: ClipPress) => {
    const source = mountedClip(button);
    if (source === undefined) return undefined;
    if (event.type === "rotate") return prepareEdit(button, source, event, (edit) =>
      source.player.style.transform.endsWith(`rotate(${edit.turns * 90}deg)`));
    const width = Number.parseFloat(source.player.style.width);
    if (!(width > 0)) return undefined;
    return prepareEdit(button, source, event, (edit) => button.getAttribute("aria-pressed") === String(edit.cropped)
      && Math.abs(Number.parseFloat(source.player.style.width) - width * clipScale(edit.cropped) / clipScale(state.edit.cropped)) < 0.01);
  };
  const pressReceipt = async (button: HTMLButtonElement, event: ClipPress): Promise<false | (() => boolean)> => {
    const plan = preparePress(button, event);
    return plan !== undefined && await plan.run() ? plan.confirmed : false;
  };
  const bindEdit = (event: ClipPress): RefCallback<HTMLButtonElement> | undefined => ordinaryOwnerClip && thinEditReady && allows(event)
    ? (button) => button === null ? undefined : suiteScreenConfirmation(button, clipEditVisit, async (press) => {
      const plan = preparePress(button, event);
      const attempt: { sent?: Promise<boolean> } = {};
      if (plan === undefined || !press(() => { attempt.sent = plan.run(); })) return false;
      return await attempt.sent === true ? plan.confirmed : false;
    }) : undefined;
  const ownerPress = (event: ClipPress) => canEditClip && allows(event) ? (button: HTMLButtonElement) => {
    if (!claimScreenPress(button, () => pressReceipt(button, event))) void runEdit(event);
  } : undefined;
  const prepareTrim = (control: HTMLElement, trim: ClipTrimRequest): OwnedScreenFill | undefined => {
    const source = mountedClip(control);
    if (source === undefined || !canTrim(state, trim.start, trim.end, "Owner")) return undefined;
    const plan = prepareEdit(control, source, { type: "trim", start: trim.start, end: trim.end }, trim.drawn, trim.seek);
    return plan === undefined ? undefined : {
      apply: () => { void plan.run().catch(() => undefined); },
      confirmed: plan.confirmed,
      waitForReadback: true,
    };
  };
  const ownerTrim = canEditClip ? (start: number, end: number) => {
    const player = videoRef.current;
    const event = { type: "trim", start, end } satisfies ClipEditEvent;
    if (player === null || !allows(event)) return;
    player.pause();
    scrub.to(player, start !== state.edit.start ? start : end);
    void runEdit(event);
  } : undefined;
  const clipCancel = thinClip === "photos-clip-editor" && (thinEditReady || ordinaryOwnerClip) && allows({ type: "cancelEdit" });
  const bindClipCancel = (button: HTMLButtonElement | null) => {
    if (!button || !clipCancel) return undefined;
    return suiteScreenDestination(button, () => {
      const mounted = mountedClip(button);
      const before = mounted?.read();
      if (!mounted || !before || before.preview.revision !== state.preview.revision || !canCancelEdit(before, "Owner")) return undefined;
      const closed = cancelEdit(before, "Owner");
      return (shown) => {
        const after = mounted.read();
        return shown === mounted.viewer && after !== undefined && !after.editing && !after.playing && mounted.player.paused
          && shallow(after.preview, closed.preview);
      };
    }, clipEditVisit);
  };
  return {
    thinClip, thinEditReady, thinOpeningReady, canPlayOrPause, canPreview, canSeekClip,
    originalPlayback, playbackWitness, bindPlayback, clipCancel, bindClipCancel, videoSound, positionThumb,
    ownerCrop: ownerPress({ type: "crop" }), cropControl: bindEdit({ type: "crop" }),
    ownerRotate: ownerPress({ type: "rotate" }), rotateControl: bindEdit({ type: "rotate" }),
    ownerTrim, prepareTrim, pressReceipt: screenEdits,
  };
}

/** The photo or video shown at full size, with its metadata, owner actions and preview. */
export function MediaViewer({ runtime, before, after, row, inTrash, stillScreenAllowed, privateScreenDetails, albumNamesFor, onBack, onBorrowedBack, backToCamera, canRequest, gridBack, onAddToAlbum, onRecover, onDelete }: Props) {
  const { state, can, send } = useMachine(runtime, wholeView, samePlaying);
  const positionId = useId();
  const [decodedClip, setDecodedClip] = useState<{ readonly readTicket: number; readonly uri: string; readonly loaded: boolean }>();
  const [decodedStill, setDecodedStill] = useState<{ readonly readTicket: number; readonly uri: string; readonly loaded: boolean; readonly revision: number }>();
  const [decodedCrop, setDecodedCrop] = useState<EditView>();
  const [dismissedRefusal, setDismissedRefusal] = useState<string>();
  const videoRef = useRef<HTMLVideoElement>(null);
  const viewerRef = useRef<HTMLDivElement>(null);
  const infoRef = useRef<HTMLDivElement>(null);
  const standalone = Boolean(usePortalContainer()?.closest('main[data-alpha-surface="app"]'));
  const scrub = useScrub(videoRef);
  const attachVideo = useCallback((element: HTMLVideoElement | null) => {
    if (element === null) return;
    videoRef.current = element;
    return () => { element.pause(); videoRef.current = null; };
  }, []);
  const isPlaying = state?.playing === true;
  const syncVideoPlaying = useCallback((node: HTMLDivElement | null) => {
    viewerRef.current = node;
    if (node && !isPlaying && videoRef.current && !videoRef.current.paused) videoRef.current.pause();
  }, [isPlaying]);
  const returnCropFocusRef = useRef(0);
  const infoButtonRef = useRef<HTMLButtonElement>(null);
  const openPhoto = state?.open;
  const previewShowing = Boolean(state?.editing && !state.unavailable && state.preview.showing);
  const cropButton = useCallback((button: HTMLButtonElement | null) => {
    if (button && previewShowing && returnCropFocusRef.current === openPhoto) {
      returnCropFocusRef.current = 0;
      button.focus({ preventScroll: true });
    } else if (!previewShowing && returnCropFocusRef.current !== 0) {
      returnCropFocusRef.current = 0;
    }
  }, [openPhoto, previewShowing]);
  const shelves = useMemo(() => runtime.runSync(Effect.flatMap(OpenedPhoto, (opened) => Effect.all({ media: opened.mediaShelf(), preview: opened.previewShelf() }))), [runtime]);
  const current = useStore(shelves.media);
  const preview = useStore(shelves.preview);
  if (!state || state.open === 0) return null;
  return <MediaViewerOpen runtime={runtime} before={before} after={after} row={row} inTrash={inTrash}
    stillScreenAllowed={stillScreenAllowed} privateScreenDetails={privateScreenDetails} albumNamesFor={albumNamesFor} onBack={onBack} onBorrowedBack={onBorrowedBack} backToCamera={backToCamera} canRequest={canRequest}
    gridBack={gridBack} onAddToAlbum={onAddToAlbum} onRecover={onRecover} onDelete={onDelete}
    state={state} can={can} send={send} positionId={positionId} decodedClip={decodedClip} setDecodedClip={setDecodedClip}
    decodedStill={decodedStill} setDecodedStill={setDecodedStill} decodedCrop={decodedCrop} setDecodedCrop={setDecodedCrop}
    dismissedRefusal={dismissedRefusal} setDismissedRefusal={setDismissedRefusal} videoRef={videoRef} viewerRef={viewerRef}
    infoRef={infoRef} standalone={standalone} scrub={scrub} attachVideo={attachVideo} syncVideoPlaying={syncVideoPlaying}
    returnCropFocusRef={returnCropFocusRef} infoButtonRef={infoButtonRef} cropButton={cropButton}
    mediaShelf={shelves.media} current={current} preview={preview} />;
}

type MediaViewerOpenProps = Props & {
  readonly state: ViewerState;
  readonly can: ReturnType<typeof useMachine>["can"];
  readonly send: ReturnType<typeof useMachine>["send"];
  readonly positionId: string;
  readonly decodedClip: { readonly readTicket: number; readonly uri: string; readonly loaded: boolean } | undefined;
  readonly setDecodedClip: (value: { readonly readTicket: number; readonly uri: string; readonly loaded: boolean }) => void;
  readonly decodedStill: { readonly readTicket: number; readonly uri: string; readonly loaded: boolean; readonly revision: number } | undefined;
  readonly setDecodedStill: (value: { readonly readTicket: number; readonly uri: string; readonly loaded: boolean; readonly revision: number }) => void;
  readonly decodedCrop: EditView | undefined;
  readonly setDecodedCrop: (value: EditView | undefined) => void;
  readonly dismissedRefusal: string | undefined;
  readonly setDismissedRefusal: (value: string | undefined) => void;
  readonly videoRef: RefObject<HTMLVideoElement | null>;
  readonly viewerRef: RefObject<HTMLDivElement | null>;
  readonly infoRef: RefObject<HTMLDivElement | null>;
  readonly standalone: boolean;
  readonly scrub: ReturnType<typeof useScrub>;
  readonly attachVideo: RefCallback<HTMLVideoElement>;
  readonly syncVideoPlaying: RefCallback<HTMLDivElement>;
  readonly returnCropFocusRef: RefObject<number>;
  readonly infoButtonRef: RefObject<HTMLButtonElement | null>;
  readonly cropButton: RefCallback<HTMLButtonElement>;
  readonly mediaShelf: { snapshot(): MediaView };
  readonly current: MediaView;
  readonly preview: EditView | undefined;
};

function MediaViewerOpen({
  runtime, before, after, row, inTrash, stillScreenAllowed, privateScreenDetails, albumNamesFor, onBack, onBorrowedBack, backToCamera, canRequest, gridBack, onAddToAlbum, onRecover, onDelete,
  state, can, send, positionId, decodedClip, setDecodedClip, decodedStill, setDecodedStill, decodedCrop, setDecodedCrop,
  dismissedRefusal, setDismissedRefusal, videoRef, viewerRef, infoRef, standalone, scrub, attachVideo, syncVideoPlaying,
  returnCropFocusRef, infoButtonRef, cropButton, mediaShelf, current, preview,
}: MediaViewerOpenProps) {
  const messages = useShell(runtime, messagesAvailable).state;
  const decoding = decodedClip?.readTicket === state.read.ticket && decodedClip.uri === current.uri ? decodedClip : undefined;
  const clipEditor = state.kind === "Clip" && state.editing;
  const showing = state.visible && state.read.status === "Loaded" && current.photo === state.open && !state.gone;
  const borrowed = standalone && showing && stillScreenAllowed && current.uri !== "" && state.origin === "BorrowedCameraCapture"
    && state.openedBy === "Owner" && !state.secure && !inTrash && !state.info && !state.editing && !state.cropping;
  const loadedRow: Row | undefined = showing && current.item !== undefined ? { kind: "phone", item: current.item }
    : showing && current.browser !== undefined ? { kind: "browser", item: current.browser.item } : undefined;
  const showingRow = loadedRow ?? row;
  const item = showingRow?.item;
  const name = item?.name ?? (state.kind === "Clip" ? "Video" : "Photo");
  const timestamp = showingRow === undefined ? 0 : taken(showingRow);
  const now = runtime.runSync(Effect.flatMap(Time, (time) => time.latest()));
  const capturedAt = timestamp > 0 ? new Date(timestamp) : undefined;
  const date = capturedAt !== undefined && Number.isFinite(capturedAt.getTime()) ? capturedAt : undefined;
  const expiry = inTrash && showingRow?.kind === "phone" ? trashDaysLeft(showingRow.item.expiresAt, now) : undefined;
  const day = date === undefined ? name : headingOf(timestamp, now, true);
  const infoLabel = state.kind === "Clip" ? "Video info" : "Photo info";
  const facts = buildMediaFacts(state, loadedRow, current, date, albumNamesFor);
  function action(event: Event) {
    if (can(event, "Owner")) void send(event, From.owner);
  }
  function editAction(event: Event) {
    videoRef.current?.pause();
    action(event);
  }
  const allows = (event: Event) => can(event, "Owner");
  function seek(position: number) {
    const event = { type: "seek", position } satisfies Event;
    if (!allows(event)) return;
    scrub.drop();
    if (videoRef.current) videoRef.current.currentTime = position / 10;
    action(event);
  }
  const rewind = { type: "seek", position: clipEditor ? state.edit.start : 0 } satisfies Event;
  const replay = state.kind === "Clip" && atEnd(state) && (!clipEditor || decoding?.loaded === true) && allows(rewind);
  function playClip(clip: HTMLVideoElement, position: number): Promise<boolean> {
    scrub.drop();
    const seconds = position / 10;
    if (clip.currentTime !== seconds) clip.currentTime = seconds;
    const playing = clip.play();
    const sent = send({ type: "play" }, From.owner);
    return playing.then(async () => Exit.isSuccess(await sent), () => {
      if (videoRef.current === clip && clip.getAttribute("src") === current.uri) void send({ type: "pause" }, From.owner);
      return false;
    });
  }
  function toggle(): Promise<boolean> | undefined {
    const clip = videoRef.current;
    if (!clip || !state) return undefined;
    if (allows({ type: "pause" })) {
      clip.pause();
      return send({ type: "pause" }, From.owner).then(Exit.isSuccess);
    }
    if (allows({ type: "play" })) return playClip(clip, state.position);
    if (!replay) return undefined;
    return send(rewind, From.owner).then((rewound) =>
      Exit.isSuccess(rewound) && videoRef.current === clip && clip.getAttribute("src") === current.uri && canPlay(rewound.value.state, "Owner")
        ? playClip(clip, rewind.position) : false);
  }
  const ownerPlayback = () => { void toggle(); };
  function played(ended = false) {
    const clip = videoRef.current;
    if (clip === null || !state?.playing) return;
    const end = state.editing ? state.edit.end : state.duration;
    const position = ended ? end : Math.min(end, Math.max(0, Math.round(clip.currentTime * 10)));
    if (position >= end) clip.pause();
    if ((position !== state.position || ended) && can({ type: "played", position }, "Phone")) void send({ type: "played", position }, From.phone);
    else if (ended && can({ type: "pause" }, "Owner")) void send({ type: "pause" }, From.owner);
  }
  const close = (returnNonce?: string) => {
    if (returnNonce !== undefined) {
      return borrowed && backToCamera ? onBorrowedBack(state.open, state.read.ticket, returnNonce) : Promise.resolve(false);
    }
    videoRef.current?.pause();
    if (backToCamera && !state.cropping && !state.editing) onBack();
    else action(state.cropping ? { type: "cancelCrop" } : state.editing ? { type: "cancelEdit" } : { type: "close" });
  };
  const closeOwner = () => { void close(); };
  const backLabel = clipEditor ? "Close video editor" : state.editing ? "Cancel edit" : backToCamera ? "Back to Camera" : "Back from photo";
  const crop = { type: state.kind === "Still" ? "beginCrop" : "crop" } satisfies Event;
  const rotate = { type: "rotate" } satisfies Event;
  const stillCropped = state.kind === "Still" && (state.edit.bounds.width < cropUnits || state.edit.bounds.height < cropUnits);
  const cropActive = state.kind === "Still" ? stillCropped : state.edit.cropped;
  function openCrop() {
    if (state?.kind === "Still") returnCropFocusRef.current = state.open;
    action(crop);
  }
  const useInMessages = messages && !inTrash && showing && allows({ type: "useInMessages" }) && photoMessageType(current.item) !== undefined;
  const photosMenu = buildViewerMenu({ inTrash, canRequest, state, current, allows, action, useInMessages, before, after, onAddToAlbum, onRecover, onDelete });
  const control = (label: string, event: Event, icon: React.ReactNode, consequence?: "none", disabled?: boolean) => allows(event) && (
    <Button variant="ghost" size="icon" aria-label={label} data-consequence={consequence} disabled={disabled} onClick={() => action(event)}>{icon}</Button>
  );
  const swatchSource = current.browser?.item.thumbnail || current.swatch;
  const chrome = state.chrome || state.editing || !showing;
  const canEditClip = decoding?.loaded === true && state.save.outcome !== "Sent";
  const editStatus = state.save.outcome === "Sent" ? "Saving…" : decoding?.loaded === false ? "Couldn’t load"
    : decoding === undefined ? "Loading…" : state.unavailable ? "Preview failed" : state.save.outcome === "Refused" ? "Not saved" : undefined;
  const edited = preview !== undefined && preview.revision === state.preview.revision && state.editing && !state.unavailable ? preview : undefined;
  const {
    thinClip, thinEditReady, thinOpeningReady, canPlayOrPause, canPreview, canSeekClip,
    originalPlayback, playbackWitness, bindPlayback, clipCancel, bindClipCancel, videoSound, positionThumb,
    ownerCrop, cropControl, ownerRotate, rotateControl, ownerTrim, prepareTrim, pressReceipt,
  } = useClipThinBindings({
    runtime, state, current, mediaShelf, videoRef, viewerRef, showing, clipEditor, inTrash, backToCamera, borrowed,
    canEditClip, preview, edited, standalone, stillScreenAllowed, chrome, decodingLoaded: decoding?.loaded === true, allows, replay, toggle, scrub, seek,
  });
  const clipOpening = `${state.open}:${state.read.ticket}:${state.preview.revision + (clipEditor ? 0 : 1)}`;
  const offersClipOpening = thinClip === "photos-clip-viewer" && chrome && current.item?.kind === "video";
  const libraryViewer = stillScreenAllowed && !state.secure && !inTrash && !backToCamera
    && state.openedBy === "Owner" && state.origin === "LibraryItem" && !state.info;
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/photos/viewer.md, "Story: Look at a photo or video"
  const viewerStatus = standalone && gridBack !== undefined && libraryViewer && state.visible && !state.gone && !state.editing && !state.cropping
    ? state.read.status === "Loading" ? "photos-viewer-loading" : state.read.status === "Failed" ? "photos-viewer-failed"
      : !chrome ? "photos-viewer-hidden" : undefined
    : undefined;
  const thinStillAllowed = showing && state.kind === "Still" && libraryViewer;
  const thinStill = thinStillAllowed && !state.cropping ? state.editing ? "photos-still-editor" : "photos-still-viewer" : undefined;
  const itemVisit = photoVisit(state);
  const stillOriginal = `${itemVisit}:viewer`;
  const stillPreview = (revision: number, look: Look, turns: number) => `${itemVisit}:${revision}:${look}:${turns}`;
  const stillSource = state.editing ? edited?.image : current.uri;
  const decodedSource = decodedStill?.readTicket === state.read.ticket && decodedStill.uri === stillSource && decodedStill.loaded;
  const gridItem = privateScreenDetails && showing && libraryViewer && current.item !== undefined && !state.editing && !state.cropping
    && (thinClip === "photos-clip-viewer" || thinStill === "photos-still-viewer");
  const gridDecoded = gridItem && (state.kind === "Clip" ? decoding?.loaded : decodedSource) ? itemVisit : undefined;
  const borrowedStill = borrowed && state.kind === "Still" && decodedSource ? "photos-camera-photo" : undefined;
  const bindBorrowedBack: RefCallback<HTMLButtonElement> | undefined =
    backToCamera && chrome && (borrowedStill !== undefined || thinClip === "photos-camera-video") ? (button) => {
      if (button === null) return undefined;
      return suiteCameraReturn(button, itemVisit, (nonce) => {
        const pane = viewerRef.current;
        const live = runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
        const media = mediaShelf.snapshot();
        if (pane === null || !pane.contains(button) || !screenFullyVisible(button)
          || !live.visible || !live.chrome || live.gone || live.secure || live.info || live.editing || live.cropping
          || live.origin !== "BorrowedCameraCapture" || live.openedBy !== "Owner" || live.kind !== state.kind
          || live.open !== state.open || live.read.status !== "Loaded" || live.read.ticket !== state.read.ticket
          || live.revision !== state.revision || media.photo !== state.open || media.uri !== current.uri
          || !cameraCaptureDrawn(pane, state.kind, current.uri)) return Promise.resolve(false);
        return close(nonce) ?? Promise.resolve(false);
      });
    } : undefined;
  const stillEditReady = thinStill === "photos-still-editor" && decodedSource && edited !== undefined && edited.width > 0 && edited.height > 0
    && state.preview.showing && state.preview.shown === state.preview.revision;
  const offersStillRotate = stillEditReady && allows(rotate);
  const offersStillOpening = thinStill === "photos-still-viewer" && chrome && decodedSource;
  const stillReady = stillEditReady ? stillPreview(state.preview.revision, state.edit.look, state.edit.turns) : offersStillOpening ? stillOriginal : undefined;
  const cropReady = thinStillAllowed && state.cropping && edited !== undefined && decodedCrop === edited
    && state.preview.showing && state.preview.shown === state.preview.revision ? String(state.preview.revision) : undefined;
  const editorDecoded = stillEditReady && decodedStill?.revision === state.preview.revision ? String(state.preview.revision) : undefined;
  const cropTarget = editorDecoded !== undefined && allows(crop) ? String(state.preview.revision + 1) : undefined;
  const cancelCropTarget = cropReady !== undefined && allows({ type: "cancelCrop" })
    ? stillPreview(state.preview.revision + 1, state.edit.look, state.edit.turns) : undefined;
  const bindCrop = (button: HTMLButtonElement | null, target: string | undefined, cancel: boolean) =>
    bindViewerCrop(runtime, state, button, target, cancel);
  const attachCrop = (button: HTMLButtonElement | null) => {
    cropButton(button);
    return bindCrop(button, cropTarget, false);
  };
  const stillCancel = thinStill === "photos-still-editor" && allows({ type: "cancelEdit" });
  const returnGrid = (thinStill === "photos-still-viewer" || thinClip === "photos-clip-viewer") && chrome && !state.info
    && !state.secure && state.openedBy === "Owner" && state.origin === "LibraryItem" && allows({ type: "close" }) ? gridBack : undefined;
  const infoScope = standalone && gridBack !== undefined && loadedRow !== undefined && !inTrash && !backToCamera
    && state.openedBy === "Owner" && state.origin === "LibraryItem" && allows({ type: "toggleInfo" })
    ? {
      item: itemVisit,
      layer: state.kind === "Clip" ? "photos-video-info" : "photos-photo-info",
      closeLayer: state.kind === "Clip" ? "photos-clip-viewer" : "photos-still-viewer",
    } : undefined;
  const bindInfo = (button: HTMLButtonElement | null, destination: "sheet" | "viewer") =>
    bindViewerInfo(button, infoScope, viewerRef, infoRef, destination);
  const openInfoLayer = chrome && !state.info ? infoScope?.layer : undefined;
  const actions = libraryViewer && returnGrid && infoScope ? viewerActions(runtime, viewerRef, infoScope.item) : undefined;
  const keepInfoButton = (button: HTMLButtonElement | null) => {
    infoButtonRef.current = button;
    if (button === null) return;
    const unbind = openInfoLayer === undefined ? undefined : bindInfo(button, "sheet");
    return () => {
      unbind?.();
      if (infoButtonRef.current === button) infoButtonRef.current = null;
    };
  };
  const refusalKey = `${state.open}:${state.preview.revision}:${state.refusal}`;
  const showRefusal = state.refusal !== "NoRefusal" && dismissedRefusal !== refusalKey;
  if (state.cropping) return (
    <div aria-label="Crop photo" data-alpha-subview="photos-crop" data-alpha-suite-layer={cropReady ? "photos-crop" : undefined} data-alpha-suite-ready={cropReady}
      // eslint-disable-next-line better-tailwindcss/no-unknown-classes, better-tailwindcss/no-restricted-classes -- Fullscreen crop editor renders on a pure-black canvas with white chrome even in Light theme
      className={cn("dark absolute inset-0 z-50 flex min-h-0 flex-col bg-black text-white", launcherTop, dockClearance)}>
      <ViewerCropBody state={state} edited={edited} cropReady={cropReady} cancelCropTarget={cancelCropTarget}
        onDecode={setDecodedCrop} bindCrop={bindCrop} close={closeOwner} action={action} />
    </div>
  );
  const originalPlaybackRef = originalPlayback && playbackWitness !== undefined ? bindPlayback : undefined;
  const playOverlay = showing && state.kind === "Clip" && !state.editing
    ? <PlayClipButton state={state} chrome={chrome} replay={replay} canPlayOrPause={canPlayOrPause} originalPlaybackRef={originalPlaybackRef} ownerPlayback={ownerPlayback} /> : undefined;
  return (
    <div ref={syncVideoPlaying} role={clipEditor ? "group" : undefined} aria-label={clipEditor ? "Edit video" : name} data-alpha-subview={clipEditor ? "photos-clip-editor" : state.editing ? "photos-editor" : "photos-viewer"}
      data-alpha-suite-layer={viewerStatus ?? thinClip ?? thinStill ?? borrowedStill} data-alpha-suite-ready={thinOpeningReady ? clipOpening : stillReady}
      data-screen-withheld={viewerStatus === undefined ? undefined : ""}
      data-alpha-photo-grid-decoded={gridDecoded}
      data-alpha-suite-describe={viewerStatus !== undefined || borrowedStill !== undefined || thinClip === "photos-camera-video" ? "" : undefined}
      data-alpha-photo-editor-decoded={editorDecoded} data-alpha-photo-item={infoScope?.item}
      // eslint-disable-next-line better-tailwindcss/no-unknown-classes, better-tailwindcss/no-restricted-classes -- Fullscreen photo viewer renders on a pure-black canvas with white chrome even in Light theme
      className={cn("dark absolute inset-0 z-50 flex min-h-0 flex-col bg-black text-white", fadeIn, state.editing && launcherTop, state.editing ? dockClearance : viewerReserve)}>
      <ViewerHeader state={state} clipEditor={clipEditor} showing={showing} chrome={chrome} returnGrid={returnGrid} bindBorrowedBack={bindBorrowedBack} backLabel={backLabel}
        thinEditReady={thinEditReady} clipCancel={clipCancel} bindClipCancel={bindClipCancel} stillCancel={stillCancel} stillOriginal={stillOriginal} close={closeOwner} day={day} expiry={expiry} date={date} privateScreenDetails={privateScreenDetails}
        photosMenu={photosMenu} actions={actions} preview={preview} canEditClip={canEditClip} allows={allows} action={action} editAction={editAction} control={control} />
      <MediaViewport state={state} current={current} name={name} showing={showing} editedImage={edited?.image}
        before={before} after={after} action={action} allows={allows} attachVideo={attachVideo} played={played} scrubbed={scrub.landed}
        playOverlay={playOverlay} runtime={runtime} privateScreenDetails={privateScreenDetails}
        onDecode={(loaded, uri = current.uri) => {
          const decoded = { readTicket: state.read.ticket, uri, loaded };
          if (state.kind === "Still") setDecodedStill({ ...decoded, revision: state.preview.revision });
          else setDecodedClip(decoded);
        }} />
      {clipEditor && <AtPosition runtime={runtime}>{(position) => <ClipEditor key={state.read.ticket} duration={state.duration} edit={state.edit} position={position} playing={state.playing} status={editStatus}
        thinEditReady={thinEditReady} pressReceipt={pressReceipt}
        onPreview={canPreview ? ownerPlayback : undefined} previewControl={playbackWitness === undefined ? undefined : bindPlayback}
        onTrim={ownerTrim} prepareTrim={prepareTrim} onRotate={ownerRotate} rotateControl={rotateControl} onCrop={ownerCrop} cropControl={cropControl}
        onRetry={allows({ type: "retryPreview" }) ? () => action({ type: "retryPreview" }) : undefined} />}</AtPosition>}
      <div className={state.editing ? "contents" : viewerFoot}>
      <ViewerStatusBanners state={state} showRefusal={showRefusal} onDismissRefusal={() => setDismissedRefusal(refusalKey)} />
      {state.editing && state.kind === "Still" && <StillEditTools state={state} allows={allows} rotate={rotate} crop={crop} cropActive={cropActive}
        offersStillRotate={offersStillRotate} stillEditReady={stillEditReady} stillPreview={stillPreview} attachCrop={attachCrop}
        cropTarget={cropTarget} openCrop={openCrop} swatchSource={swatchSource} action={action} />}
      <ViewerActionBars runtime={runtime} state={state} canRequest={canRequest} showing={showing} chrome={chrome} positionId={positionId} canSeekClip={canSeekClip}
        seek={seek} positionThumb={positionThumb} before={before} after={after} inTrash={inTrash} allows={allows} action={action} editAction={editAction} control={control}
        offersClipOpening={offersClipOpening} offersStillOpening={offersStillOpening} thinClip={thinClip} clipOpening={clipOpening}
        stillPreview={stillPreview} keepInfoButton={keepInfoButton} infoLabel={infoLabel} openInfoLayer={openInfoLayer} videoSound={videoSound} />
      </div>
      <InfoSheet open={state.info && loadedRow !== undefined} infoLabel={infoLabel} day={day} time={date && formatTime.format(date)}
        facts={facts} privateDetails={standalone || privateScreenDetails === true} infoRef={infoRef}
        scope={infoScope === undefined ? undefined : { ...infoScope, bindClose: (button) => bindInfo(button, "viewer") }}
        onClose={() => action({ type: "toggleInfo" })} returnFocus={() => infoButtonRef.current} />
    </div>
  );
}

/** The photo or video metadata sheet shown above the viewer. */
function InfoSheet({ open, infoLabel, day, time, facts, privateDetails, infoRef, scope, onClose, returnFocus }: {
  readonly open: boolean;
  readonly infoLabel: string;
  readonly day: string;
  readonly time?: string;
  readonly facts: readonly { readonly label: string; readonly value: string }[];
  readonly privateDetails: boolean;
  readonly infoRef: RefObject<HTMLDivElement | null>;
  readonly scope?: { readonly layer: string; readonly closeLayer: string; readonly item: string; readonly bindClose: RefCallback<HTMLButtonElement> };
  readonly onClose: () => void;
  readonly returnFocus: () => HTMLButtonElement | null;
}) {
  return (
    <Sheet open={open} onOpenChange={(next) => { if (!next) onClose(); }}>
      <SheetContent withAskAlpha ref={infoRef} closeLabel={`Close ${infoLabel.toLowerCase()}`} aria-label={infoLabel} aria-labelledby={undefined}
        title={privateDetails ? <span data-screen-withheld="">{day}</span> : day}
        description={privateDetails && time !== undefined ? <span data-screen-withheld="">{time}</span> : time}
        data-alpha-suite-layer={scope?.layer} data-alpha-photo-item={scope?.item}
        closeButtonProps={scope === undefined ? undefined : { ref: scope.bindClose, "data-alpha-suite-control": scope.closeLayer }}
        className="inset-x-2 -translate-y-2 gap-1 rounded-sheet px-6 pt-6 pb-[max(--spacing(8),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px)))]"
        overlayClassName="bg-black/35 dark:bg-black/35"
        onCloseAutoFocus={(event) => {
          const trigger = returnFocus();
          if (trigger === null) return;
          event.preventDefault();
          trigger.focus({ preventScroll: true });
        }}>
        <dl data-screen-withheld={privateDetails ? "" : undefined} className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-2 text-sm">
          {facts.map(({ label, value }) => <Fragment key={label}>
            <dt className="text-muted-foreground">{label}</dt><dd className="wrap-anywhere">{value}</dd>
          </Fragment>)}
        </dl>
      </SheetContent>
    </Sheet>
  );
}

interface ViewportProps {
  readonly state: ViewerState;
  readonly current: MediaView;
  readonly name: string;
  readonly privateScreenDetails?: boolean;
  readonly showing: boolean;
  readonly editedImage?: string;
  readonly before?: number;
  readonly after?: number;
  readonly action: (event: Event) => void;
  readonly allows: (event: Event) => boolean;
  readonly attachVideo: RefCallback<HTMLVideoElement>;
  readonly played: (ended?: boolean) => void;
  readonly scrubbed: () => void;
  readonly playOverlay?: ReactNode;
  readonly runtime: Props["runtime"];
  readonly onDecode: (loaded: boolean, uri?: string) => void;
}

interface PinchGesture {
  readonly level: number;
  readonly distance: number;
  readonly image: HTMLImageElement | null;
  next: number;
}

/** The media area that turns pointer and keyboard input into viewer events. */
function MediaViewport({ state, current, name, showing, editedImage, before, after, action, allows, attachVideo, played, scrubbed, playOverlay, runtime, onDecode, privateScreenDetails }: ViewportProps) {
  const imageRef = useRef<HTMLImageElement>(null);
  const frameRef = useRef<HTMLDivElement>(null);
  const dragRef = useRef<PanGesture | undefined>(undefined);
  const pointRef = useRef<{ readonly x: number; readonly y: number } | undefined>(undefined);
  const pointersRef = useRef(new Map<number, { readonly x: number; readonly y: number }>());
  const pinchRef = useRef<PinchGesture | undefined>(undefined);
  const lastTapRef = useRef<{ readonly time: number; readonly x: number; readonly y: number } | undefined>(undefined);

  const source = current.item ?? current.browser?.item;
  const decodedImage = (image: HTMLImageElement, loaded: boolean) => {
    const uri = image.getAttribute("src");
    if (uri !== null) onDecode(loaded && image.currentSrc === image.src && image.naturalWidth > 0, uri);
  };
  const photoRatio = source && source.width > 0 && source.height > 0 ? source.width / source.height : undefined;
  const sideways = state.edit.turns % 2 !== 0;
  const videoRatio = state.editing && state.kind === "Clip" && source && source.width > 0 && source.height > 0
    ? (sideways ? source.height / source.width : source.width / source.height) : undefined;
  const videoScale = clipScale(state.edit.cropped);
  const shownAt = (zoom: number) => state.editing ? `scale(${zoom})` : imageTransform(zoom, state.pan);

  function finishPan(commit: boolean) {
    const drag = dragRef.current;
    if (drag === undefined) return;
    dragRef.current = undefined;
    drag.image.style.removeProperty(dragX);
    drag.image.style.removeProperty(dragY);
    if (commit && state.open === drag.photo && (drag.pending.x !== drag.from.x || drag.pending.y !== drag.from.y)) action({ type: "panTo", pan: drag.pending });
  }
  function finishPinch() {
    const pinch = pinchRef.current;
    if (pinch === undefined) return;
    pinchRef.current = undefined;
    const event = { type: "zoomTo", level: pinch.next } satisfies Event;
    const settled = pinch.next !== state.zoom && allows(event);
    if (pinch.image !== null) {
      pinch.image.style.transform = shownAt(settled ? pinch.next : state.zoom);
      pinch.image.style.removeProperty("will-change");
    }
    if (settled) action(event);
  }
  function swipeTarget(dx: number) {
    return dx < 0 ? after : before;
  }
  function finishSwipe(committed: boolean) {
    const frame = frameRef.current;
    if (frame === null || committed || frame.style.translate === "") return;
    frame.dataset.swipe = "back";
    frame.style.removeProperty("translate");
  }
  function pointerDown(event: PointerEvent<HTMLElement>) {
    if (event.button !== 0) return;
    if (event.target instanceof Element && event.target.closest("button, a, input, [role='button'], [role='slider']")) return;
    try {
      event.currentTarget.setPointerCapture?.(event.pointerId);
    } catch {
      return;
    }
    const point = { x: event.clientX, y: event.clientY };
    pointersRef.current.set(event.pointerId, point);
    if (pointersRef.current.size === 1) {
      finishPan(false);
      pointRef.current = point;
      if (frameRef.current !== null) delete frameRef.current.dataset.swipe;
      const image = imageRef.current;
      const frame = frameRef.current;
      if (state.zoom > 1 && image !== null && frame !== null) {
        const width = Math.max(0, (image.clientWidth * state.zoom - frame.clientWidth) / 2);
        const height = Math.max(0, (image.clientHeight * state.zoom - frame.clientHeight) / 2);
        dragRef.current = { image, photo: state.open, room: { x: width, y: height }, from: state.pan, pending: state.pan };
      }
    }
    if (pointersRef.current.size === 2) {
      finishPan(true);
      finishSwipe(false);
      const [a, b] = [...pointersRef.current.values()];
      const image = imageRef.current;
      image?.style.setProperty("will-change", "transform");
      if (a && b) pinchRef.current = { level: state.zoom, distance: Math.hypot(a.x - b.x, a.y - b.y), image, next: state.zoom };
      pointRef.current = undefined;
    }
  }
  function pointerMove(event: PointerEvent<HTMLElement>) {
    if (!pointersRef.current.has(event.pointerId)) return;
    pointersRef.current.set(event.pointerId, { x: event.clientX, y: event.clientY });
    const drag = dragRef.current;
    const from = pointRef.current;
    if (drag && from) {
      const dx = event.clientX - from.x, dy = event.clientY - from.y;
      const x = drag.room.x > 0 ? boundedPan(drag.from.x + dx / drag.room.x * panUnits) : 0;
      const y = drag.room.y > 0 ? boundedPan(drag.from.y + dy / drag.room.y * panUnits) : 0;
      drag.pending = { x, y };
      drag.image.style.setProperty(dragX, String(x / panUnits));
      drag.image.style.setProperty(dragY, String(y / panUnits));
      return;
    }
    const frame = frameRef.current;
    if (from && frame !== null && state.zoom === 1 && pointersRef.current.size === 1) {
      const dx = event.clientX - from.x;
      if (Math.abs(dx) > Math.abs(event.clientY - from.y) && swipeTarget(dx) !== undefined) frame.style.translate = `${dx}px 0`;
      else frame.style.removeProperty("translate");
      return;
    }
    const [a, b] = [...pointersRef.current.values()];
    const pinch = pinchRef.current;
    if (!a || !b || !pinch || pinch.distance <= 0) return;
    const zoom = Math.max(1, Math.min(maxZoom, pinch.level * Math.hypot(a.x - b.x, a.y - b.y) / pinch.distance));
    pinch.next = Math.round(zoom);
    if (pinch.image !== null) pinch.image.style.transform = shownAt(zoom);
  }
  function pointerEnd(event: PointerEvent<HTMLElement>) {
    if (!pointersRef.current.has(event.pointerId)) return;
    pointersRef.current.delete(event.pointerId);
    if (pointersRef.current.size < 2) finishPinch();
    const from = pointRef.current;
    pointRef.current = undefined;
    const cancelled = event.type !== "pointerup";
    const x = from ? event.clientX - from.x : 0, y = from ? event.clientY - from.y : 0;
    const tap = from !== undefined && Math.hypot(x, y) <= 8;
    finishPan(!cancelled && !tap);
    if (!from || cancelled) {
      finishSwipe(false);
      return;
    }
    if (tap) {
      if (event.pointerType === "touch") {
        const previous = lastTapRef.current;
        if (previous !== undefined && event.timeStamp - previous.time <= 320 && Math.hypot(event.clientX - previous.x, event.clientY - previous.y) <= 32) {
          lastTapRef.current = undefined;
          action({ type: "zoomTo", level: state.zoom > 1 ? 1 : 2 });
          return;
        }
        lastTapRef.current = { time: event.timeStamp, x: event.clientX, y: event.clientY };
      }
      finishSwipe(false);
      action({ type: "toggleChrome" });
      return;
    }
    lastTapRef.current = undefined;
    const neighbour = state.zoom !== 1 || Math.abs(x) <= Math.abs(y) || Math.abs(x) < 48 ? undefined : swipeTarget(x);
    const swipe = neighbour === undefined ? undefined : { type: "swipe", neighbour } satisfies Event;
    const swiped = swipe !== undefined && allows(swipe);
    finishSwipe(swiped);
    if (swiped) action(swipe);
  }
  return (
    <>
      <div className={cn(focusRing, "relative flex min-h-0 touch-none items-center justify-center overflow-hidden [container-type:size] focus-visible:-outline-offset-2", state.editing && state.kind === "Still" ? editFrame : "flex-1", state.editing && state.kind === "Clip" && "min-h-25 bg-background")}
        onPointerDown={pointerDown} onPointerMove={pointerMove} onPointerUp={pointerEnd} onPointerCancel={pointerEnd} onLostPointerCapture={pointerEnd}
        role="group" aria-label={state.kind === "Clip" ? "Video. Tap to show or hide controls, swipe to browse"
          : `Photo. Zoom ${state.zoom * 100} percent. Pinch or double tap to zoom; drag to pan. Use plus, minus, 0 and arrow keys.`} tabIndex={0}
        onKeyDown={(event) => {
          if (event.target !== event.currentTarget) return;
          const key = event.key;
          if (key === "Enter" || key === " ") { event.preventDefault(); action({ type: "toggleChrome" }); return; }
          if (key === "+" || key === "=" || key === "-" || key === "0") {
            event.preventDefault();
            action({ type: "zoomTo", level: key === "0" ? 1 : Math.min(maxZoom, Math.max(1, state.zoom + (key === "-" ? -1 : 1))) });
            return;
          }
          if (state.zoom > 1 && ["ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"].includes(key)) {
            event.preventDefault();
            action({ type: "panTo", pan: {
              x: boundedPan(state.pan.x + (key === "ArrowLeft" ? panStep : key === "ArrowRight" ? -panStep : 0)),
              y: boundedPan(state.pan.y + (key === "ArrowUp" ? panStep : key === "ArrowDown" ? -panStep : 0)),
            } });
            return;
          }
          const neighbour = key === "ArrowLeft" ? before : key === "ArrowRight" ? after : undefined;
          if (neighbour !== undefined) { event.preventDefault(); action({ type: "swipe", neighbour }); }
        }}
        onDoubleClick={() => action({ type: "zoomTo", level: state.zoom > 1 ? 1 : 2 })}>
        {showing && (state.kind === "Clip"
          ? <div className="grid size-full place-items-center [container-type:size]">
              <div className={cn("relative overflow-hidden", !state.editing && mediaFrame,
                state.editing && videoRatio === undefined && "size-full")}
                style={videoRatio === undefined ? undefined : { width: `min(100cqw, calc(100cqh * ${videoRatio}))`, aspectRatio: videoRatio }}>
                <video ref={attachVideo} key={state.open} src={current.uri} poster={current.item?.image || current.browser?.item.thumbnail || blackVideoPoster}
                  muted={state.muted} playsInline preload="metadata" onLoadedData={() => onDecode(true)} onError={() => onDecode(false)} onTimeUpdate={() => played(false)} onEnded={() => played(true)} onSeeked={scrubbed}
                  className={videoRatio === undefined ? "size-full object-contain" : "absolute top-1/2 left-1/2 max-w-none object-fill"}
                  style={videoRatio === undefined ? undefined : { width: `${sideways ? videoScale / videoRatio : videoScale}%`, height: `${sideways ? videoScale * videoRatio : videoScale}%`, transform: `translate(-50%, -50%) rotate(${state.edit.turns * 90}deg)` }} />
                {!state.editing && state.playing && state.duration > 0 && <span aria-hidden className="pointer-events-none absolute inset-x-0 bottom-0 h-0.75 bg-foreground/25">
                  <AtPosition runtime={runtime}>{(position) => <span className="block h-full bg-foreground" style={{ width: `${position / state.duration * 100}%` }} />}</AtPosition>
                </span>}
              </div>
            </div>
          : !state.editing
            ? <div key={state.open} ref={frameRef} data-alpha-photo-frame="" className={cn("absolute inset-0 m-auto overflow-hidden [container-type:size]", swipeBack, mediaFrame)}>
                <img ref={imageRef} src={current.uri} alt={name} draggable={false} decoding="async" data-screen-withheld={privateScreenDetails ? "" : undefined}
                  onLoad={(event) => decodedImage(event.currentTarget, true)} onError={(event) => decodedImage(event.currentTarget, false)}
                  className={cn(stillFrame, state.zoom > 1 && "will-change-transform")} style={stillStyle(photoRatio ?? 1, state.zoom, state.pan)} />
              </div>
            : <img key={state.open} ref={imageRef} src={editedImage ?? current.uri} alt={name} draggable={false} decoding="async" data-screen-withheld={privateScreenDetails ? "" : undefined}
                onLoad={(event) => decodedImage(event.currentTarget, true)} onError={(event) => decodedImage(event.currentTarget, false)}
                className="size-full object-contain" style={{ transform: shownAt(state.zoom) }} />)}
        {playOverlay}
        {state.gone && <p role="status">Unavailable</p>}
        {state.read.status === "Loading" && <Spinner label="Loading photo" />}
        {allows({ type: "reload" }) && <Button variant="secondary" onClick={() => action({ type: "reload" })}>Try again</Button>}
      </div>
    </>
  );
}
