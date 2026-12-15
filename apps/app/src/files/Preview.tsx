// spec/app/files/preview.md, "Story: Look at a file"; spec/app/files/preview.md, "Story: Act on the file I am looking at"; spec/app/files/preview.md, "Story: Get a file back when access was lost"; spec/app/files/recent.md, "Story: Find what I opened lately"; spec/app/files/preview.md, "The caption and Details show facts for the exact document held"; spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
import { Alert, Button, cn, dockClearance, FilesCard, filesCardCancel, FilesRow, Input, LogoMark, Menu, MenuContent, MenuItem, MenuTrigger, Spinner } from "@repo/ui";
import { Effect, Option, type ManagedRuntime } from "effect";
import { memo, type RefObject, type SyntheticEvent, useCallback, useMemo, useRef, useState } from "react";
import { ChevronLeft, ChevronRight, Ellipsis, ExternalLink, FileText, FolderInput, Info, Mail, MessageCircle, Pause, Pencil, Play, Share2, Trash2, Volume2, VolumeX, X } from "lucide-react";
import { Machine as Browser } from "../../gen/app__files.effect.vibe";
import { previewActionReady, type Files } from "../../gen/app__files.ts";
import { useMachine as useFiles } from "../../gen/app__files.react.ts";
import { Machine } from "../../gen/app__files__preview.effect.vibe";
import { loaded, showing, showsFileFacts, turnTo, usable, type Preview as PreviewState } from "../../gen/app__files__preview.ts";
import { useMachine } from "../../gen/app__files__preview.react.ts";
import { Machine as RecentMachine } from "../../gen/app__files__recent.effect.vibe";
import { useMachine as useRecent } from "../../gen/app__files__recent.react.ts";
import type { Machine as Inbox } from "../../gen/app__inbox.effect.vibe";
import { useMachine as useInbox } from "../../gen/app__inbox.react.ts";
import type { Machine as Drafts } from "../../gen/app__inbox__drafts.effect.vibe";
import { useMachine as useDrafts } from "../../gen/app__inbox__drafts.react.ts";
import { changedOn, folderLocation, parentPath, sized, validFileName } from "./entries.vibe";
import { Handles } from "./handles.vibe";
import { type Content, type Grant, type ListedPreviewKind, Opened, emailAccount, pictureFits } from "./preview.vibe";
import { bindScreenControlVisit, claimScreenPress, reportScreenPress, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenConfirmation, thinScreenDestination } from "../assistant/thin-web-screen.ts";
import { isAndroidNative } from "../platform/index.vibe";
import { launcherInnerHeader, launcherTop } from "../shell/ui.tsx";
import { shallow, useStore } from "../runtime/ui.tsx";
import { From, type Shelf } from "../runtime/index.vibe";

/** Develop's File actions: a 220px panel under the header, ringed, with 44px rows and 20px icons. */
const actionsPanel = "w-55 min-w-0 rounded-tile p-1.5 ring-1 ring-border shadow-popup dark:shadow-popup-dark";
const actionRow = "min-h-11 rounded-lg px-3.5 py-2 [&_svg]:size-5";
const fully = new Intl.DateTimeFormat(undefined, { year: "numeric", month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
const linesPerCard = 8;
const play = { type: "play" } as const;

type DetailsVisit = Pick<PreviewState, "viewer" | "item" | "revision"> & { readonly grant: number };
type LoadedMedia = { readonly player: HTMLMediaElement; readonly source: string; readonly muted: boolean };

export interface PreviewProps {
  /** Provides the preview and Recent machines, and what the viewer read, of preview.vibe. */
  runtime: ManagedRuntime.ManagedRuntime<Machine | Browser | RecentMachine | Opened | Handles | Inbox | Drafts, unknown>;
  /** The start of Files' today, used to show the same short date as its list. */
  day: number;
}

/** What the viewer reads of Files: whether a Files sheet or dialog covers it, and whether Files can act on the file now. */
function filesOver(files: Files | undefined) {
  return files === undefined ? undefined : { covered: files.sheet.open || files.deleting.showing || files.change.clash.showing, ready: previewActionReady(files) };
}

/** What the owner calls the document a grant names. */
function nameOf(runtime: PreviewProps["runtime"], grant: number): string | undefined {
  return Option.getOrUndefined(Option.map(runtime.runSync(Effect.flatMap(Opened, (opened) => opened.grant(grant))), (given) => given.name));
}

function pdfPageMark({ page, drawing }: Pick<PreviewState, "page" | "drawing">): string {
  return JSON.stringify([page, drawing.ticket]);
}

function pdfPageDrawn(preview: Element, mark: string): boolean {
  const image = preview.querySelector<HTMLImageElement>("img[data-alpha-files-pdf-page]");
  return image?.dataset.alphaFilesPdfPage === mark && image.complete && image.naturalWidth > 0 && image.getClientRects().length > 0;
}

/** Whether this preview has drawn the requested viewer's first PDF page. @throws {never} */
function firstPdfPageDrawn(preview: Element, state: PreviewState): boolean {
  return state.kind === "Pdf" && !state.secret && state.page === 1 && loaded(state) && state.drawing.status === "Loaded"
    && preview.getAttribute("data-alpha-thin-layer") === "files-preview"
    && preview.getAttribute("data-alpha-thin-ready") === JSON.stringify([state.viewer, state.revision])
    && pdfPageDrawn(preview, pdfPageMark(state));
}

/** Whether the exact opened file has appeared in its local preview. @throws {never} */
export function listedPreviewDrawn(preview: Element, state: PreviewState, kind: ListedPreviewKind, content: Content): boolean {
  if (kind === "Pdf") return firstPdfPageDrawn(preview, state);
  if (state.secret || !loaded(state) || content.viewer !== state.viewer
    || preview.getAttribute("data-alpha-thin-ready") !== JSON.stringify([state.viewer, state.revision])) return false;
  if (kind === "Text") {
    const first = preview.querySelector("[data-alpha-files-text-card]");
    return state.kind === "Text" && content.listedText !== undefined && content.text !== undefined
      && preview.getAttribute("data-alpha-thin-layer") === "files-preview" && first !== null && screenFullyVisible(first);
  }
  if (content.uri === undefined) return false;
  if (kind === "Image") {
    const image = preview.querySelector<HTMLImageElement>("img[data-alpha-files-preview-image]");
    return state.kind === "Photo" && preview.getAttribute("data-alpha-thin-layer") === "files-preview"
      && image !== null && image.getAttribute("src") === content.uri && image.currentSrc === image.src && image.complete
      && image.naturalWidth > 0 && image.naturalHeight > 0 && screenFullyVisible(image);
  }
  const media = kind === "Audio" ? "audio" : "video";
  if (state.kind !== "Media" || state.playing || preview.getAttribute("data-alpha-thin-layer") !== `files-preview-${media}`) return false;
  const player = preview.querySelector<HTMLMediaElement>(media);
  return player !== null && player.getAttribute("src") === content.uri && player.currentSrc === player.src && player.paused
    && player.currentTime === 0 && !player.error && player.readyState >= HTMLMediaElement.HAVE_METADATA && screenFullyVisible(player)
    && (!(player instanceof HTMLVideoElement) || (player.videoWidth > 0 && player.videoHeight > 0));
}

function createTextCloseBinding(input: {
  readonly runtime: PreviewProps["runtime"];
  readonly previewRef: RefObject<HTMLElement | null>;
  readonly content: Content;
  readonly state: PreviewState;
  readonly grant: number;
  readonly file: Grant | undefined;
}) {
  const { runtime, previewRef, content, state, grant, file } = input;
  const { listedText } = content;
  const captureTextClose = (button: HTMLButtonElement) => {
    const preview = previewRef.current;
    const library = preview?.parentElement?.querySelector<HTMLElement>("[data-alpha-thin-layer='files-library']");
    const visit = library?.dataset.alphaThinReady;
    if (!listedText || !preview?.contains(button) || !library?.inert || visit === undefined
      || listedText.grant !== grant || !file || seeScreen(button.ownerDocument)?.root !== preview) return undefined;
    const current = runtime.runSync(Effect.gen(function* () {
      const shown = yield* Effect.flatMap(Machine, (machine) => machine.get());
      const folder = yield* Effect.flatMap(Browser, (machine) => machine.get());
      const opened = yield* Opened;
      return shown.viewer === state.viewer && shown.item === state.item && shown.revision === state.revision
        && !shown.secret && loaded(shown) && folder.listing.ticket === listedText.ticket
        && (yield* opened.content()) === content && Option.getOrUndefined(yield* opened.grant(grant)) === file;
    }));
    if (!current) return undefined;
    return (anchor: Element) => !preview.isConnected && anchor.contains(library) && !library.inert
      && library.dataset.alphaFilesNavigation === visit && library.dataset.alphaThinReady === visit;
  };
  const bindTextClose = (button: HTMLButtonElement | null) => {
    if (!button || !listedText) return;
    const release = bindScreenControlVisit(button, listedText);
    const unbind = thinScreenDestination(button, () => captureTextClose(button), listedText);
    return () => { release(); unbind(); };
  };
  return { captureTextClose, bindTextClose };
}

function createDetailsCloseBinding(input: {
  readonly runtime: PreviewProps["runtime"];
  readonly contentShelf: { get(): { readonly uri?: string | undefined; readonly viewer: number } };
  readonly detailsRef: RefObject<HTMLDivElement | null>;
  readonly previewRef: RefObject<HTMLElement | null>;
  readonly detailsOpen: boolean;
  readonly thinDetails: string | undefined;
  readonly details: DetailsVisit | undefined;
  readonly facts: { readonly key: number; readonly revision: number } | undefined;
}) {
  const { runtime, contentShelf, detailsRef, previewRef, detailsOpen, thinDetails, details, facts } = input;
  const readDetailsClose = (button: HTMLButtonElement) => {
    const portal = detailsRef.current;
    const preview = previewRef.current;
    if (!detailsOpen || thinDetails === undefined || details === undefined || facts === undefined || !portal?.contains(button)
      || !preview?.isConnected || seeScreen(button.ownerDocument)?.root !== portal) return undefined;
    const sameFile = () => runtime.runSync(Effect.gen(function* () {
      const current = yield* Effect.flatMap(Machine, (machine) => machine.get());
      const recent = yield* Effect.flatMap(RecentMachine, (machine) => machine.get());
      const granted = yield* Effect.flatMap(Opened, (opened) => opened.grant(details.grant));
      return current.viewer === details.viewer && current.item === details.item && current.revision === details.revision
        && !current.secret && (current.kind !== "Text" || (loaded(current) && contentShelf.get().viewer === current.viewer))
        && recent.shown.key === details.item && recent.shown.grant === details.grant
        && Option.getOrUndefined(granted) === facts && showsFileFacts(current, facts.key, facts.revision);
    }));
    if (!sameFile()) return undefined;
    return () => !portal.isConnected && previewRef.current === preview && preview.isConnected
      && seeScreen(button.ownerDocument)?.root?.contains(preview) === true && sameFile();
  };
  const bindDetailsClose = (button: HTMLButtonElement | null) => {
    if (!button || !detailsOpen || thinDetails === undefined) return;
    return thinScreenDestination(button, () => {
      const confirmed = readDetailsClose(button);
      return confirmed === undefined ? undefined : (anchor) => anchor === previewRef.current && confirmed();
    }, details, "local-draft");
  };
  return { readDetailsClose, bindDetailsClose };
}

/**
 * The viewer: one file full screen, its text, picture, recording or PDF page, while it loads or why it cannot be
 * shown, and what the owner can do with it, each offered exactly when the rules take it.
 * @model spec/app/files/preview.md
 */
export const Preview = memo(function Preview({ runtime, day }: PreviewProps) {
  const { state, can, send } = useMachine(runtime);
  const recent = useRecent(runtime);
  const inbox = useInbox(runtime);
  const drafts = useDrafts(runtime);
  const files = useFiles(runtime, filesOver, shallow).state;
  const contentShelf = useMemo(() => runtime.runSync(Effect.flatMap(Opened, (opened) => opened.contentShelf())), [runtime]);
  const content = useStore(contentShelf);
  const renameInputRef = useRef<HTMLInputElement>(null);
  const nameButtonRef = useRef<HTMLButtonElement>(null);
  const previewRef = useRef<HTMLElement>(null);
  const detailsRef = useRef<HTMLDivElement>(null);
  const [details, setDetails] = useState<DetailsVisit>();
  const [rename, setRename] = useState<{ readonly viewer: number; readonly revision: number; readonly name: string }>();
  const focusOnOpen = useCallback((node: HTMLElement | null) => {
    previewRef.current = node;
    node?.focus({ preventScroll: true });
  }, []);
  if (!state || !recent.state || !showing(state) || files?.covered) return null;
  const owner = <E extends Parameters<typeof can>[0]>(event: E) => can(event, "Owner");
  const tell = <E extends Parameters<typeof send>[0]>(event: E) => void send(event, From.owner);
  const mine = content.viewer === state.viewer && loaded(state);
  const pdf = state.kind === "Pdf";
  const photo = state.kind === "Photo";
  const listedText = mine && state.kind === "Text" ? content.listedText : undefined;
  const ownerHandoff = listedText ? "" : undefined;
  const privateTitle = pdf || photo || listedText !== undefined;
  const privateFile = state.secret || (state.kind === "Text" && !mine);
  const grant = recent.state.shown.key === state.item ? recent.state.shown.grant : 0;
  const file = Option.getOrUndefined(runtime.runSync(Effect.flatMap(Opened, (opened) => opened.grant(grant))));
  const lapsedName = !usable(state) ? runtime.runSync(Effect.flatMap(Opened, (opened) => opened.nameAt(state.item))) : undefined;
  const name = file?.name ?? lapsedName ?? Option.getOrUndefined(runtime.runSync(Effect.flatMap(Handles, (handles) => handles.label(state.item)))) ?? "File";
  const media = state.kind !== "Media" || file === undefined ? undefined
    : file.mimeType.startsWith("audio/") ? "audio" : file.mimeType.startsWith("video/") ? "video" : undefined;
  const mediaSource = mine && media !== undefined ? content.uri : undefined;
  const mediaLayer = media === undefined || privateFile ? undefined : `files-preview-${media}`;
  const previewLayer = privateFile ? undefined : mediaLayer ?? "files-preview";
  const askAlpha = owner({ type: "askAlpha" });
  const openElsewhere = owner({ type: "openElsewhere" });
  const forget = owner({ type: "forget" });
  const share = file !== undefined && owner({ type: "shareFile" });
  const picture = { type: "useInMessages", fitsPicture: pictureFits(file) } as const;
  const facts = file !== undefined && showsFileFacts(state, file.key, file.revision) ? file : undefined;
  const showDetails = facts !== undefined;
  const detailsOpen = showDetails && details?.viewer === state.viewer && details.item === state.item
    && details.revision === state.revision && details.grant === grant;
  const thinDetails = !privateFile && showDetails ? "files-preview-details" : undefined;
  const previewVisit = !privateFile && (showDetails || state.kind === "Pdf") ? JSON.stringify([state.viewer, state.revision]) : undefined;
  const { captureTextClose, bindTextClose } = createTextCloseBinding({ runtime, previewRef, content, state, grant, file });
  const closeDetails = () => setDetails((visit) => visit === details ? undefined : visit);
  const { readDetailsClose, bindDetailsClose } = createDetailsCloseBinding({
    runtime, contentShelf, detailsRef, previewRef, detailsOpen, thinDetails, details, facts,
  });
  const pdfDrawing = mine && pdf && state.drawing.status === "Loaded" && content.page !== undefined
    ? { image: content.page, mark: pdfPageMark(state) } : undefined;
  const offeredPdf = privateFile ? undefined : pdfDrawing;
  const pageButton = (direction: "Previous" | "Next") => {
    const previous = direction === "Previous";
    const event = { type: "turnTo", page: state.page + (previous ? -1 : 1) } as const;
    if (!owner(event)) return null;
    const bind = (element: HTMLButtonElement | null) => {
      if (!element || !offeredPdf) return undefined;
      return thinScreenDestination(element, () => {
        const preview = element.closest("[data-alpha-thin-layer='files-preview']");
        if (!preview || preview.getAttribute("data-alpha-thin-ready") !== previewVisit || !pdfPageDrawn(preview, offeredPdf.mark)) return undefined;
        const target = pdfPageMark(turnTo(state, event.page, "Owner").state);
        return (anchor) => anchor === preview && pdfPageDrawn(anchor, target);
      });
    };
    const Icon = previous ? ChevronLeft : ChevronRight;
    return <Button ref={bind} variant="ghost" size="icon" aria-label={`${direction} page`}
      data-alpha-thin-control={offeredPdf ? "files-preview" : undefined} data-alpha-thin-ready={offeredPdf ? previewVisit : undefined}
      onClick={() => tell(event)}><Icon /></Button>;
  };
  const ownFile = file !== undefined && recent.state.shown.origin === "InFolder" && files?.ready === true;
  const move = { type: "actOnStoredFile", operation: "MoveFile", name: "", stored: ownFile } as const;
  const trash = { type: "actOnStoredFile", operation: "TrashFile", name: "", stored: ownFile } as const;
  const pickedRename = !ownFile && recent.state.shown.origin === "Picked" && file?.canRename === true;
  const nextName = rename?.name.trim() ?? "";
  const editName = pickedRename
    ? { type: "renamePicked", name: nextName, renameable: true } as const
    : { type: "actOnStoredFile", operation: "RenameFile", name: nextName, stored: ownFile } as const;
  const renaming = (ownFile || pickedRename) && rename?.viewer === state.viewer && rename.revision === state.revision;
  const showRename = owner({ ...editName, name: "/" });
  const renameTitle = ownFile && showRename;
  const startRename = () => setRename({ viewer: state.viewer, revision: state.revision, name });
  const place = facts?.storage;
  const location = place === undefined ? undefined : folderLocation(place.label, parentPath(place.path));
  const revision = facts?.revision ?? 0;
  const changed = changedOn(revision, new Date(day));
  const modified = changed === "" ? undefined : new Date(revision);
  const bytes = facts?.bytes;
  const kind = { Media: "Media", Photo: "Image", Text: "Text", Archive: "Archive", Pdf: "PDF", Receipt: "Receipt" }[state.kind];
  const caption = [facts?.mimeType, location].filter(Boolean).join(" · ");
  const destination = inbox.state && drafts.state ? emailAccount(inbox.state, drafts.state) : undefined;
  const offer = { type: "useInEmail", account: destination?.account ?? 0 } as const;
  const email = file !== undefined && destination !== undefined && owner(offer);
  const submitRename = () => {
    if (!(owner(editName) && validFileName(editName.name) !== undefined && editName.name !== name)) return;
    tell(editName);
    setRename(undefined);
  };
  return (
    <section ref={focusOnOpen} role="dialog" aria-label={photo && !privateFile ? "Image preview" : mediaLayer === undefined ? "Preview" : media === "audio" ? "Audio preview" : "Video preview"} tabIndex={-1} data-alpha-subview="files-preview"
      data-alpha-thin-layer={previewLayer} data-alpha-thin-describe={mediaLayer === undefined ? undefined : ""}
      data-alpha-files-local-preview={(photo || listedText !== undefined) && !privateFile ? "" : undefined}
      data-alpha-thin-ready={previewVisit}
      onKeyDown={(event) => {
        if (event.key !== "Escape" || !event.currentTarget.contains(event.target as Node) || !owner({ type: "close" })) return;
        event.stopPropagation();
        tell({ type: "close" });
      }}
      className={cn("absolute inset-0 z-20 flex flex-col overflow-hidden bg-background text-foreground focus-visible:outline-none motion-safe:animate-rise", launcherTop)}>
        <div className={cn("flex min-h-13 shrink-0 items-center gap-0.5 px-2 [&_button]:size-13", launcherInnerHeader)}>
          {owner({ type: "close" }) && <Button variant="ghost" size="icon" aria-label="Close" data-alpha-thin-control="files-library"
            ref={listedText ? bindTextClose : undefined} data-screen-press-receipt={listedText ? "" : undefined}
            onClick={(event) => {
              const button = event.currentTarget;
              if (listedText && claimScreenPress(button, async () => {
                const arrived = captureTextClose(button);
                if (!arrived) return false;
                await send({ type: "close" }, From.owner);
                return { destination: "same-view", confirmed: () => {
                  const root = seeScreen(button.ownerDocument)?.root;
                  return root !== undefined && arrived(root);
                } };
              })) return;
              tell({ type: "close" });
            }}><ChevronLeft /></Button>}
          <div className="flex-1" />
          {(askAlpha || openElsewhere || forget || email || owner(picture) || share || showDetails || (showRename && !renameTitle) || owner(move) || owner(trash)) && (
            <Menu withheld={privateFile}>
              <MenuTrigger asChild><Button variant="ghost" size="icon" aria-label="File actions" data-alpha-thin-control="files-preview-options"><Ellipsis /></Button></MenuTrigger>
              <MenuContent sideOffset={44} alignOffset={4} className={actionsPanel} data-alpha-thin-layer="files-preview-options" data-alpha-thin-describe="">
                {share && <MenuItem className={actionRow} data-screen-withheld={ownerHandoff} onSelect={() => tell({ type: "shareFile" })}><Share2 />Share</MenuItem>}
                {owner(move) && <MenuItem className={actionRow} onSelect={() => tell(move)}><FolderInput />Add to folder</MenuItem>}
                {email && <MenuItem aria-label="Use in email" className={actionRow} data-screen-withheld={ownerHandoff} onSelect={() => tell(offer)}><Mail />Email</MenuItem>}
                {askAlpha && <MenuItem className={actionRow} data-screen-withheld={ownerHandoff} onSelect={() => tell({ type: "askAlpha" })}><LogoMark className="size-5" />Ask Alpha</MenuItem>}
                {owner(picture) && <MenuItem className={actionRow} onSelect={() => tell(picture)}><MessageCircle />Use in Messages</MenuItem>}
                {openElsewhere && <MenuItem className={actionRow} data-screen-withheld={ownerHandoff} onSelect={() => tell({ type: "openElsewhere" })}><ExternalLink />{isAndroidNative() ? "Open in Android" : "Open elsewhere"}</MenuItem>}
                {showRename && !renameTitle && <MenuItem className={actionRow} data-alpha-thin-control="files-rename" onSelect={startRename}><Pencil />Rename</MenuItem>}
                {forget && <MenuItem className={actionRow} onSelect={() => tell({ type: "forget" })}><X />Forget</MenuItem>}
                {showDetails && <MenuItem className={actionRow} data-alpha-thin-control={thinDetails}
                  onSelect={() => setDetails({ viewer: state.viewer, item: state.item, revision: state.revision, grant })}><Info />Details</MenuItem>}
                {owner(trash) && <MenuItem className={actionRow} onSelect={() => tell(trash)}><Trash2 />Delete</MenuItem>}
              </MenuContent>
            </Menu>
          )}
        </div>
        <div data-screen-withheld={privateFile ? "" : undefined} className={cn("min-h-0 flex-1 touch-pan-y overflow-y-auto px-6 pt-1", dockClearance)}>
          <h2 aria-label={renameTitle && !photo && !listedText ? name : undefined} data-screen-withheld={media !== undefined || (privateTitle && !renameTitle) ? "" : undefined} className="font-display text-title font-light break-words">
            {renameTitle ? <button ref={nameButtonRef} type="button" aria-label={`Rename ${name}`} data-screen-label={privateTitle ? "Rename" : undefined}
              data-alpha-thin-control="files-rename" className="block w-full text-left" onClick={startRename}>
              {privateTitle ? <span data-screen-withheld="">{name}</span> : name}
            </button> : name}
          </h2>
          {facts !== undefined && <p data-screen-withheld={privateTitle || media !== undefined ? "" : undefined} className="mt-2.5 mb-5 flex items-start gap-2.5 text-sm wrap-anywhere text-muted-foreground"><span aria-hidden data-facts-slot className="size-4.5 shrink-0" />{caption}</p>}
          {state.attempt.outcome === "Unknown" && state.offered.item === state.item && state.offered.revision === state.revision && <Alert variant="warn">Offer unconfirmed</Alert>}
          {!usable(state) && <Alert variant="warn">File unavailable</Alert>}
          {state.content.status === "Loading" && <Spinner label="Opening the file" />}
          {state.content.status === "Failed" && <Alert variant="warn">{state.why === "Locked" ? "Locked PDF" : state.why === "TooLarge" ? "File too large" : state.why === "TooSlow" ? "PDF timed out" : state.why === "Unsealed" ? "PDF blocked" : "Can't preview file"}</Alert>}
          {state.drawing.status === "Failed" && <Alert variant="warn">{state.why === "Unsealed" ? "Page blocked" : "Can't preview page"}</Alert>}
          {mine && content.text !== undefined && <TextCards name={name} text={content.text} />}
          {mine && photo && content.uri !== undefined && <img alt={name} src={content.uri} data-alpha-files-preview-image="" data-screen-withheld=""
            decoding="async" className="mx-auto w-full max-h-[55dvh] object-contain" />}
          {media !== undefined && mediaSource !== undefined && file !== undefined && <MediaPreview
            runtime={runtime} state={state} media={media} mediaSource={mediaSource} name={name} file={file} grant={grant}
            previewRef={previewRef} contentShelf={contentShelf} screenAllowed={mediaLayer !== undefined} canPlay={owner(play)} />}
          {pdfDrawing && <div className="overflow-hidden rounded-lg bg-alpha-foreground shadow-md ring-1 ring-border"><img alt={`Page ${state.page} of ${state.pages}`} src={pdfDrawing.image} decoding="async" data-alpha-files-pdf-page={offeredPdf?.mark} className="block h-auto w-full" /></div>}
          {state.kind === "Pdf" && state.pages > 1 && (
            <div className="mt-3 flex items-center justify-between gap-2 text-muted-foreground">
              {pageButton("Previous")}
              <span className="text-base">{`Page ${state.page} of ${state.pages}`}</span>
              {pageButton("Next")}
            </div>
          )}
          {owner({ type: "selectAgain" }) && <Button size="sm" className="mt-3" onClick={() => tell({ type: "selectAgain" })}>Select again</Button>}
        </div>
        <FilesCard
          screen={privateFile ? "withheld" : "draft"}
          thinDraft={{ layer: "files-rename", back: previewLayer ?? "files-preview" }}
          open={renaming}
          onOpenChange={(open) => { if (!open) setRename(undefined); }}
          title="Rename"
          cancelLabel="Cancel"
          confirmLabel="Rename"
          confirmDisabled={!(owner(editName) && validFileName(editName.name) !== undefined && editName.name !== name)}
          onConfirm={submitRename}
          onOpenAutoFocus={(event) => {
            const input = renameInputRef.current;
            if (input === null) return;
            event.preventDefault();
            input.focus({ preventScroll: true });
            const dot = input.value.lastIndexOf(".");
            input.setSelectionRange(0, dot > 0 ? dot : input.value.length);
          }}
          onCloseAutoFocus={(event) => {
            const trigger = nameButtonRef.current;
            if (trigger === null || trigger.ownerDocument.activeElement !== trigger.ownerDocument.body) return;
            event.preventDefault();
            trigger.focus({ preventScroll: true });
          }}
        >
          <form onSubmit={(event) => { event.preventDefault(); submitRename(); }}>
            <Input
              ref={renameInputRef}
              aria-label="Name"
              data-alpha-thin-control=""
              data-screen-value-withheld={listedText ? "" : undefined}
              value={rename?.name ?? ""}
              onChange={(event) => setRename(rename && { ...rename, name: event.target.value })}
              className="rounded-md"
            />
          </form>
        </FilesCard>
        <FilesCard screen={privateFile ? "withheld" : "reviewed"} open={detailsOpen} thinReadOnlyLayer={thinDetails}
          readOnlyScreen={thinDetails === undefined ? undefined : { label: "File details", ref: detailsRef }}
          onOpenChange={(open) => { if (!open) closeDetails(); }} title={name}>
          <dl aria-label="File details" data-screen-withheld="" className="mt-2 grid grid-cols-[auto_minmax(0,1fr)] gap-x-4 gap-y-2.5 text-base">
            <dt className="text-muted-foreground">Type</dt><dd className="wrap-anywhere">{kind}</dd>
            {bytes !== undefined && <><dt className="text-muted-foreground">Size</dt><dd className="wrap-anywhere">{bytes >= 1024 ? `${sized(bytes)} (${bytes.toLocaleString()} bytes)` : sized(bytes)}</dd></>}
            {modified !== undefined && <><dt className="text-muted-foreground">Modified</dt><dd className="wrap-anywhere"><time dateTime={modified.toISOString()}>{fully.format(modified)}</time></dd></>}
            {location !== undefined && <><dt className="text-muted-foreground">Location</dt><dd className="wrap-anywhere">{location}</dd></>}
          </dl>
          <div className="mt-4.5 flex justify-end"><button ref={bindDetailsClose} type="button" aria-label="Close details"
            data-alpha-thin-control={thinDetails === undefined ? undefined : previewLayer} data-screen-press-receipt={thinDetails === undefined ? undefined : ""}
            className={filesCardCancel} onClick={(event) => {
              const button = event.currentTarget;
              reportScreenPress(button, Promise.resolve(readDetailsClose(button) ?? false));
              closeDetails();
            }}>Close</button></div>
        </FilesCard>
    </section>
  );
});

type MediaPreviewProps = Pick<PreviewProps, "runtime"> & {
  readonly state: PreviewState;
  readonly media: "audio" | "video";
  readonly mediaSource: string;
  readonly name: string;
  readonly file: Grant;
  readonly grant: number;
  readonly previewRef: RefObject<HTMLElement | null>;
  readonly contentShelf: Shelf<Content>;
  readonly screenAllowed: boolean;
  readonly canPlay: boolean;
};

function MediaPreview({ runtime, state, media, mediaSource, name, file, grant, previewRef, contentShelf, screenAllowed, canPlay }: MediaPreviewProps) {
  const mediaRef = useRef<HTMLMediaElement | null>(null);
  const attachMedia = useCallback((player: HTMLMediaElement | null) => { mediaRef.current = player; }, []);
  const [loadedMedia, setLoadedMedia] = useState<LoadedMedia>();
  const player = loadedMedia?.player;
  const source = loadedMedia?.source;
  const muted = loadedMedia?.muted;
  const fileVisit = useMemo(() => ({ viewer: state.viewer, item: state.item, revision: state.revision, ticket: state.content.ticket,
    grant, player, source }),
  [state.viewer, state.item, state.revision, state.content.ticket, grant, player, source]);
  const mediaVisit = useMemo(() => ({ fileVisit, playing: state.playing }), [fileVisit, state.playing]);
  const soundVisit = useMemo(() => ({ fileVisit, muted }), [fileVisit, muted]);
  const playbackLabel = (playing: boolean) => `${playing ? "Pause" : "Play"} ${media}`;
  const soundLabel = (muted: boolean) => `${muted ? "Unmute" : "Mute"} ${media}`;
  const sameMedia = (player: HTMLMediaElement, current: PreviewState) => player === mediaRef.current && player.isConnected
    && player.getAttribute("src") === mediaSource && player.currentSrc === player.src
    && current.viewer === state.viewer && current.item === state.item && current.revision === state.revision
    && current.content.ticket === state.content.ticket && current.kind === "Media" && loaded(current)
    && contentShelf.get().uri === mediaSource && contentShelf.get().viewer === state.viewer;
  const readPreview = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const observeMedia = (player: HTMLMediaElement) => {
    if (!sameMedia(player, readPreview())
      || player.error || player.readyState < HTMLMediaElement.HAVE_METADATA) return;
    const muted = player.muted;
    setLoadedMedia((loaded) => loaded?.player === player && loaded.source === mediaSource && loaded.muted === muted
      ? loaded : { player, source: mediaSource, muted });
  };
  const setMediaMuted = (player: HTMLMediaElement, muted: boolean) => {
    if (!sameMedia(player, readPreview())) return false;
    player.muted = muted;
    observeMedia(player);
    return player.muted === muted;
  };
  const recordPlayback = async (player: HTMLMediaElement, playing: boolean) => {
    const agrees = (latest: PreviewState) => sameMedia(player, latest)
      && (playing ? !player.paused && !player.ended && !player.error : player.paused || player.ended || player.error !== null);
    const current = readPreview();
    if (!agrees(current)) return false;
    if (current.playing !== playing) await runtime.runPromiseExit(Effect.flatMap(Machine, (machine) =>
      machine.send(play, From.owner, (latest) => agrees(latest) && latest.playing !== playing)));
    const settled = readPreview();
    return agrees(settled) && settled.playing === playing;
  };
  const startPlayback = async (player: HTMLMediaElement, playing: boolean) => {
    if (!sameMedia(player, readPreview())) return false;
    if (playing) {
      if (!await player.play().then(() => true, () => false)) return false;
    } else player.pause();
    return recordPlayback(player, playing);
  };
  const offeredMedia = screenAllowed && loadedMedia !== undefined && source === mediaSource && grant > 0 && canPlay;
  const captureMedia = (button: HTMLButtonElement) => {
    const parent = previewRef.current;
    if (!offeredMedia || parent === null || player === undefined) return undefined;
    const read = () => {
      const { current, shown, held } = runtime.runSync(Effect.gen(function* () {
        const current = yield* Effect.flatMap(Machine, (machine) => machine.get());
        const { shown } = yield* Effect.flatMap(RecentMachine, (machine) => machine.get());
        const held = yield* Effect.flatMap(Opened, (opened) => opened.grant(grant));
        return { current, shown, held: Option.getOrUndefined(held) };
      }));
      return sameMedia(player, current) && !current.secret && shown.key === current.item && shown.grant === grant
        && held === file && !player.error && player.readyState >= HTMLMediaElement.HAVE_METADATA
        && previewRef.current === parent && parent.contains(player) && parent.contains(button) && screenFullyVisible(button)
        && seeScreen(button.ownerDocument)?.root === parent ? current : undefined;
    };
    return { player, read };
  };
  const capturePlayback = (button: HTMLButtonElement) => {
    const mounted = captureMedia(button);
    if (mounted === undefined) return undefined;
    const { player, read } = mounted;
    const exact = (playing: boolean) => read()?.playing === playing && player.paused !== playing
      && (!playing || !player.ended && player.readyState >= HTMLMediaElement.HAVE_CURRENT_DATA)
      && button.getAttribute("aria-label") === playbackLabel(playing);
    if (!exact(state.playing)) return undefined;
    return { run: () => startPlayback(player, !state.playing), confirmed: () => exact(!state.playing) };
  };
  const captureSound = (button: HTMLButtonElement) => {
    const mounted = captureMedia(button);
    if (mounted === undefined || muted === undefined) return undefined;
    const { player, read } = mounted;
    const exact = (value: boolean) => read() !== undefined && player.muted === value
      && button.getAttribute("aria-pressed") === String(value) && button.getAttribute("aria-label") === soundLabel(value);
    if (!exact(muted)) return undefined;
    return { run: () => setMediaMuted(player, !muted), confirmed: () => exact(!muted) };
  };
  const bindPlayback = (button: HTMLButtonElement | null) => {
    if (!button) return;
    const disposeVisit = bindScreenControlVisit(button, offeredMedia ? mediaVisit : false);
    if (!offeredMedia) return disposeVisit;
    const witness = JSON.stringify([state.viewer, state.item, state.revision, state.content.ticket, grant, state.playing]);
    const disposeConfirmation = thinScreenConfirmation(button, witness, async (press) => {
      const mounted = capturePlayback(button);
      if (mounted === undefined) return false;
      let result: Promise<boolean> | undefined;
      if (!press(() => { result = mounted.run(); })) return false;
      return await result === true ? mounted.confirmed : false;
    });
    return () => { disposeVisit(); disposeConfirmation(); };
  };
  const bindSound = (button: HTMLButtonElement | null) => {
    if (!button || !offeredMedia || muted === undefined) return;
    const disposeVisit = bindScreenControlVisit(button, soundVisit);
    const witness = JSON.stringify([state.viewer, state.item, state.revision, state.content.ticket, grant, muted]);
    const disposeConfirmation = thinScreenConfirmation(button, witness, (press) => new Promise((resolve) => {
      const mounted = captureSound(button);
      let applied = false;
      resolve(mounted !== undefined && press(() => { applied = mounted.run(); }) && applied ? mounted.confirmed : false);
    }));
    return () => { disposeVisit(); disposeConfirmation(); };
  };
  const mediaProps = {
    "aria-label": name,
    "data-screen-withheld": "",
    controls: true,
    preload: "metadata",
    onLoadedMetadata: (event: SyntheticEvent<HTMLMediaElement>) => observeMedia(event.currentTarget),
    onVolumeChange: (event: SyntheticEvent<HTMLMediaElement>) => observeMedia(event.currentTarget),
    onPlaying: (event: SyntheticEvent<HTMLMediaElement>) => { void recordPlayback(event.currentTarget, true); },
    onPause: (event: SyntheticEvent<HTMLMediaElement>) => { void recordPlayback(event.currentTarget, false); },
    onEnded: (event: SyntheticEvent<HTMLMediaElement>) => { void recordPlayback(event.currentTarget, false); },
    onError: (event: SyntheticEvent<HTMLMediaElement>) => {
      if (sameMedia(event.currentTarget, readPreview())) setLoadedMedia(undefined);
      void recordPlayback(event.currentTarget, false);
    },
    ref: attachMedia,
  } as const;
  return (<>
    {media === "audio" ? <audio {...mediaProps} src={mediaSource} className="w-full" /> : <video {...mediaProps} playsInline src={mediaSource} className="mx-auto w-full max-h-[55dvh]" />}
    {canPlay && <div className="mt-2 flex items-center justify-center gap-2">
      <Button ref={bindPlayback} variant="ghost" size="icon" aria-label={playbackLabel(state.playing)}
        data-screen-viewport-only="" data-alpha-thin-row="" data-alpha-thin-control={offeredMedia ? "" : undefined} data-screen-press-receipt=""
        onClick={(event) => {
          const button = event.currentTarget;
          if (claimScreenPress(button, async () => {
            const mounted = capturePlayback(button);
            return mounted !== undefined && await mounted.run() ? mounted.confirmed : false;
          })) return;
          if (mediaRef.current !== null) void startPlayback(mediaRef.current, !state.playing);
        }}>{state.playing ? <Pause /> : <Play />}</Button>
      {offeredMedia && muted !== undefined && <Button ref={bindSound} variant="ghost" aria-label={soundLabel(muted)} aria-pressed={muted}
        data-screen-viewport-only="" data-alpha-thin-row="" data-alpha-thin-control="" data-alpha-thin-ready={String(muted)}
        data-screen-press-receipt="" className="min-h-11" onClick={(event) => {
          const button = event.currentTarget;
          if (claimScreenPress(button, () => new Promise((resolve) => {
            const mounted = captureSound(button);
            resolve(mounted !== undefined && mounted.run() ? mounted.confirmed : false);
          }))) return;
          if (player !== undefined) setMediaMuted(player, !player.muted);
        }}>{muted ? <VolumeX /> : <Volume2 />}{soundLabel(muted)}</Button>}
    </div>}
  </>);
}

/**
 * A text file as v119's live preview drew it (selection-adapter.ts:272-283, template.html:3259-3270 at 45f6bed30): white
 * paper cards of eight numbered lines, each headed with the file's name and, after the first, "(continued)".
 */
const TextCards = memo(function TextCards({ name, text }: { readonly name: string; readonly text: string }) {
  const lines = text.split("\n").map((words, index) => ({ number: index + 1, words }));
  const cards = Array.from({ length: Math.ceil(lines.length / linesPerCard) }, (_, card) => lines.slice(card * linesPerCard, (card + 1) * linesPerCard));
  return cards.map((rows) => (
    <div key={rows[0]?.number} data-screen-withheld=""
      // eslint-disable-next-line better-tailwindcss/no-unknown-classes -- design.md, "Dark": v119's paper stays white with dark text in either app theme
      className="light mt-5 aspect-[0.77] rounded-frame bg-background px-6.5 py-7.5 text-foreground shadow-md ring-1 ring-border [contain-intrinsic-size:auto_32rem] [content-visibility:auto]">
      <p data-alpha-files-text-card={rows[0]?.number === 1 ? "" : undefined} className="mb-4.5 font-display text-quote font-normal">{rows[0]?.number === 1 ? name : `${name} (continued)`}</p>
      <ol className="mb-4">
        {rows.map(({ number, words }) => (
          <li key={number} className="flex gap-2.5 border-b py-1.5 text-badge">
            <span className="w-21 shrink-0 text-muted-foreground">{number}</span>
            <span className="min-w-0 font-medium wrap-anywhere">{words}</span>
          </li>
        ))}
      </ol>
    </div>
  ));
});

/**
 * Recent: the files opened lately, newest first, each opened again when the phone still lets Alpha read it, and
 * otherwise named as one to select again.
 * @model spec/app/files/recent.md
 */
export function RecentFiles({ runtime }: Pick<PreviewProps, "runtime">) {
  const { state, can, send } = useRecent(runtime);
  if (!state || state.rows.length === 0) return null;
  return (
    <div role="group" aria-labelledby="files-recent">
      <h2 id="files-recent" className="mx-2 mt-3.5 mb-1 text-meta font-semibold text-muted-foreground">Recent</h2>
      {state.rows.map((row) => {
        const reopen = { type: "reopen", row } as const;
        const remembered = row.origin === "Picked" ? runtime.runSync(Effect.flatMap(Opened, (opened) => opened.nameAt(row.key))) : undefined;
        const name = nameOf(runtime, row.grant) ?? remembered ?? Option.getOrElse(runtime.runSync(Effect.flatMap(Handles, (handles) => handles.label(row.key))), () => "A file to select again");
        const reselect = { type: "openPicker", replacing: row.key } as const;
        const action = row.grant === 0 ? reselect : reopen;
        return <FilesRow key={`${row.origin} ${row.key}`} size="place" name={name} aria-label={row.grant === 0 ? `Select again: ${name}` : name} icon={<FileText />} detail={row.grant === 0 ? "Select again" : undefined} disabled={!can(action, "Owner")} onClick={() => void send(action, From.owner)} />;
      })}
    </div>
  );
}
