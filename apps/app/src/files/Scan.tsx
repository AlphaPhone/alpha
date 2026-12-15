// spec/app/files/scan.md, "Story: Arrange the pages"; spec/app/files/scan.md, "Story: Keep the scan as I work"; spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"; spec/app/files/scan.md, "The owner removes a page or moves it one place earlier or later"
import { Alert, Button, Input, Dialog, DialogContent, DialogTitle, DialogTrigger, DialogClose, cn, focusRing } from "@repo/ui";
import { Effect, Exit, type Layer } from "effect";
import { ArrowDown, ArrowUp, Camera, Crop, ImagePlus, Trash2 } from "lucide-react";
import { useMemo, useRef, useState, useSyncExternalStore, type ReactNode, type RefObject } from "react";
import { Machine as CorrectionMachine, type Correction } from "../../gen/app__files__correction.effect.vibe";
import { useMachine as useCorrection } from "../../gen/app__files__correction.react.ts";
import { useMachine } from "../../gen/app__files__scan.react.ts";
import { pageLimit } from "../../gen/app__files__scanDraft.ts";
import type { Page } from "../../gen/app__files__scanDraft.ts";
import { canAdd, canClose, canRecognize, canReviewLinks, canStartSearch, canSwapPages, currentSearch, swappedPages, type Event, type Scan as Scanner } from "../../gen/app__files__scan.ts";
import { Machine } from "../../gen/app__files__scan.effect.vibe";
import { bindScreenControlVisit, claimScreenPress, reportScreenPress, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { useStandaloneAppSurface } from "../shell/ui.tsx";
import { scanNoteLimit } from "./entries.vibe";
import { ScanCorrection } from "./ScanCorrection.tsx";
import { ScanSearchable } from "./ScanSearchable.tsx";
import { ScanAssets, addScanImage, editScanLine, moveScreenScanPage, noteContent, reviewCalendarEvent, type scan } from "./scan.vibe";
import { bindScanControl, photoScanTextLayer, photosSearchableReviewLayer, reportScanPress, searchableReviewLayer, type ScanPhotosReturn, scanActions, scanButton, scanCorrectionLayer, scanDocumentLayer, scanPageVersions, scanPanel, scanPrimary, scanQuiet, scanText, scanTitle, type ScanCorrectionOrigin, type ScanLibraryReturn } from "./scan-dialog.ts";
import { From } from "../runtime/index.vibe";

type Runtime = Layer.Success<typeof scan> | Resident;
type ScanPageMove = Extract<Event, { readonly type: "swapPages" }>;
const pageAction = "rounded-sm [&_svg]:size-5";
const closeScanner = { type: "close" } as const;
const closeLinks = { type: "closeLinks" } as const;
const scanLinksLayer = "files-scan-links";
const discardLayer = "files-scan-discard-review";

type ScanLinksOrigin = {
  readonly scanner: HTMLDivElement;
  readonly button: HTMLButtonElement;
  readonly visit: object;
  readonly sameScan: (latest: Scanner) => boolean;
  readonly showsReview: (latest: Scanner) => boolean;
};

function showsEmptyDocument(state: Scanner): boolean {
  return state.open && state.origin === "Document" && state.pages.length === 0
    && state.keeping.loading.status === "Loaded" && !state.keeping.broken
    && state.keeping.draft.sync === "Kept" && !state.keeping.overwrite.showing && state.keeping.discard.outcome !== "Sent"
    && state.pdf.outcome !== "Recorded" && state.pdf.outcome !== "Sent" && state.search.stage === "SearchClosed";
}

function keptDocument(state: Scanner): boolean {
  const { keeping, pdf, search } = state;
  return state.open && state.origin === "Document" && keeping.loading.status === "Loaded"
    && keeping.current && keeping.stored && !keeping.broken && keeping.draft.sync === "Kept"
    && !keeping.overwrite.showing && keeping.discard.outcome !== "Sent"
    && pdf.outcome !== "Recorded" && pdf.outcome !== "Sent" && search.stage === "SearchClosed";
}

function PickPage({ capture, children, replacing, selected, label, iconOnly = false }: {
  capture: boolean;
  children: ReactNode;
  replacing: number;
  selected: (file: File, replacing: number, camera: boolean) => void;
  label: string;
  iconOnly?: boolean;
}) {
  return (
    <label title={iconOnly ? label : undefined} className={cn(
      "relative inline-flex min-h-11 cursor-pointer items-center justify-center gap-2 bg-secondary hover:bg-accent text-secondary-foreground has-[:focus-visible]:outline-solid has-[:focus-visible]:outline-focus has-[:focus-visible]:outline-ring has-[:focus-visible]:outline-offset-focus",
      iconOnly ? cn("size-11", pageAction) : "min-w-0 flex-1 basis-36 rounded-panel px-4 py-3 text-md leading-row font-medium",
      focusRing,
    )}>
      {children}
      <Input
        type="file"
        accept="image/jpeg,image/png,image/webp"
        capture={capture ? "environment" : undefined}
        aria-label={label}
        className="absolute inset-0 m-0 size-full cursor-pointer opacity-0"
        onChange={(event) => {
          const file = event.currentTarget.files?.[0];
          event.currentTarget.value = "";
          if (file) selected(file, replacing, capture);
        }}
      />
    </label>
  );
}

function ScanLineInput({ index, text, disabled, onCommit }: {
  index: number;
  text: string;
  disabled: boolean;
  onCommit: (value: string) => Promise<unknown>;
}) {
  const [draft, setDraft] = useState<{ readonly base: string; readonly value: string }>({ base: text, value: text });
  const shown = draft.base === text ? draft.value : text;
  return (
    <label className="mb-1 block">
      <span className="sr-only">Line {index + 1}</span>
      <Input
        value={shown}
        disabled={disabled}
        className={scanText}
        maxLength={2_000}
        onChange={(event) => setDraft({ base: text, value: event.currentTarget.value })}
        onBlur={(event) => {
          const value = event.currentTarget.value;
          void onCommit(value).finally(() => setDraft({ base: text, value: text }));
        }}
      />
    </label>
  );
}

function NoteReview({ runtime, pages, save }: { runtime: Shown<Runtime>["runtime"]; pages: ReadonlyArray<Page>; save: () => void }) {
  const content = runtime.runSync(noteContent(pages));
  const allowed = content !== undefined && content.trim() !== "" && content.length <= scanNoteLimit;
  return (
    <DialogContent data-screen-withheld="" aria-describedby={undefined} closeLabel="Close note review" className="max-h-[min(86dvh,calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_2rem))] overflow-y-auto">
      <DialogTitle>Make note from scanned text</DialogTitle>
      {content !== undefined && content !== "" && <pre className="max-h-[55dvh] overflow-y-auto whitespace-pre-wrap break-words font-sans">{content}</pre>}
      {!allowed && <Alert variant="destructive">Text too long</Alert>}
      <DialogClose asChild><Button disabled={!allowed} onClick={save}>Save note</Button></DialogClose>
    </DialogContent>
  );
}

type ScanWitness = { current: (latest: Scanner) => boolean; arrived: (anchor: Element) => boolean };

function createScanMoveAction(input: {
  readonly runtime: Shown<Runtime>["runtime"];
  readonly state: Scanner;
  readonly scannerRef: RefObject<HTMLDivElement | null>;
  readonly pendingMoveRef: RefObject<{ readonly button: HTMLButtonElement; readonly run: () => void } | undefined>;
  readonly offersMoves: boolean;
  readonly pageVersions: string;
  readonly moveVisit: { readonly pageVersions: string; readonly ticket: number | undefined; readonly base: number | undefined; readonly edits: number | undefined };
  readonly allowed: (event: Event) => boolean;
  readonly fire: (event: Event) => void;
}) {
  const { runtime, state, scannerRef, pendingMoveRef, offersMoves, pageVersions, moveVisit, allowed, fire } = input;
  const readScan = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const captureMove = (button: HTMLButtonElement, event: ScanPageMove) => {
    const scanner = scannerRef.current;
    const pages = scanner?.querySelector("[data-alpha-scan-pages]");
    if (!offersMoves || !scanner || !pages) return undefined;
    const rows = Array.from(pages.children);
    const first = rows[event.slot];
    const second = rows[event.slot + 1];
    if (!first || !second || (!first.contains(button) && !second.contains(button))) return undefined;
    const front = () => scannerRef.current === scanner && scanner.contains(pages) && seeScreen(scanner.ownerDocument)?.root === scanner;
    const sameScan = (latest: Scanner) => latest.open && latest.origin === "Document" && latest.keeping.loading.ticket === moveVisit.ticket;
    const base = state.keeping.draft.base;
    const edits = state.keeping.draft.edits;
    const saves = state.keeping.saves;
    const current = (latest: Scanner) => front() && sameScan(latest) && keptDocument(latest)
      && latest.keeping.draft.base === base && latest.keeping.draft.edits === edits && latest.keeping.saves === saves
      && scanPageVersions(latest.pages) === pageVersions && scanPageVersions(latest.keeping.saved) === pageVersions
      && pages.children[event.slot] === first && pages.children[event.slot + 1] === second
      && !button.disabled && screenFullyVisible(button) && canSwapPages(latest, event.slot, event.earlier, event.later, "Owner");
    if (!current(readScan())) return undefined;
    const expected = scanPageVersions(swappedPages(state.pages, event.slot));
    const kept = (latest: Scanner) => {
      const { keeping } = latest;
      if (!sameScan(latest) || keeping.draft.edits !== edits + 1 || scanPageVersions(latest.pages) !== expected
        || keeping.draft.sync === "Conflicted" || keeping.saves > saves + 1) return false;
      if (keeping.draft.sync !== "Kept") return undefined;
      return keptDocument(latest) && keeping.saves === saves + 1 && keeping.draft.base === base + 1
        && keeping.draft.carried === edits + 1 && scanPageVersions(keeping.saved) === expected;
    };
    const arrived = () => front() && kept(readScan()) === true && pages.children.length === rows.length
      && rows.every((row, at) => pages.children[at] === (at === event.slot ? second : at === event.slot + 1 ? first : row));
    return { current, kept, arrived };
  };
  const movePage = (event: ScanPageMove, receipt: ReturnType<typeof captureMove>): Promise<false | (() => boolean)> =>
    receipt === undefined ? Promise.resolve(false) : runtime.runPromiseExit(moveScreenScanPage(event, receipt.current, receipt.kept)).then((exit) => {
      if (Exit.isFailure(exit)) return () => false;
      if (exit.value === "refused") return false;
      return exit.value === "applied" ? receipt.arrived : () => false;
    });
  return (event: ScanPageMove, number: number, direction: "earlier" | "later") => {
    const enabled = allowed(event);
    const offered = enabled && offersMoves;
    const bind = (button: HTMLButtonElement | null) => {
      if (!button || !offered) return;
      const release = bindScreenControlVisit(button, moveVisit);
      const settlement = thinScreenDestination(button, () => {
        const receipt = captureMove(button, event);
        if (!receipt) return undefined;
        let confirmed: false | (() => boolean) = false;
        pendingMoveRef.current = { button, run: () => { void movePage(event, receipt).then((outcome) => { confirmed = outcome; }); } };
        return (anchor) => anchor === scannerRef.current && confirmed !== false && confirmed();
      }, moveVisit, "local-draft");
      return () => { release(); settlement(); };
    };
    return <Button ref={bind} variant="secondary" size="icon" className={pageAction} aria-label={`Move page ${number} ${direction}`}
      disabled={!enabled} data-screen-withheld={offered ? undefined : ""} data-alpha-thin-control={offered ? scanDocumentLayer : undefined}
      data-alpha-thin-row="" data-screen-fully-visible="" data-consequence={offered ? "destructive" : undefined}
      data-screen-press-receipt={offered ? "" : undefined}
      onClick={(press) => {
        const button = press.currentTarget;
        if (claimScreenPress(button, () => movePage(event, captureMove(button, event)))) return;
        const pending = pendingMoveRef.current;
        pendingMoveRef.current = undefined;
        if (pending === undefined) fire(event);
        else if (pending.button === button) pending.run();
      }}>{direction === "earlier" ? <ArrowUp /> : <ArrowDown />}</Button>;
  };
}

function createScanOverlayActions(input: {
  readonly runtime: Shown<Runtime>["runtime"];
  readonly state: Scanner;
  readonly correction: ReturnType<typeof useCorrection>;
  readonly scannerRef: RefObject<HTMLDivElement | null>;
  readonly correctionOriginRef: RefObject<ScanCorrectionOrigin | undefined>;
  readonly linksDialogRef: RefObject<HTMLDivElement | null>;
  readonly linksOriginRef: RefObject<ScanLinksOrigin | undefined>;
  readonly returnToFiles: RefObject<ScanLibraryReturn | undefined> | undefined;
  readonly returnToPhotos: ScanPhotosReturn | null | undefined;
  readonly documentScan: boolean;
  readonly photoScan: boolean;
  readonly offersPhotoClose: boolean;
  readonly offersCorrection: boolean;
  readonly libraryReturn: ScanLibraryReturn | undefined;
  readonly reviewLayer: string;
  readonly scopeCurrent: (() => boolean) | undefined;
  readonly pageVersions: string;
  readonly searchVisit: { readonly pageVersions: string; readonly ticket: number | undefined; readonly origin: Scanner["origin"] | undefined; readonly images: number | undefined; readonly attempt: number | undefined; readonly outcome: Scanner["pdf"]["outcome"] | undefined; readonly returnToPhotos: ScanPhotosReturn | null | undefined };
  readonly photoVisit: { readonly source: ScanPhotosReturn | null | undefined; readonly image: number | undefined; readonly read: number | undefined; readonly pageVersions: string };
  readonly closeVisit: object;
  readonly correctionVisit: { readonly pageVersions: string; readonly ticket: number | undefined; readonly revision: number | undefined };
  readonly linksVisit: { readonly pageVersions: string; readonly ticket: number | undefined; readonly revision: number | undefined; readonly showing: boolean | undefined };
  readonly readingVisit: { readonly ticket: number | undefined; readonly reading: number | undefined; readonly pageVersions: string; readonly returnToPhotos: ScanPhotosReturn | null | undefined };
  readonly allowed: (event: Event) => boolean;
  readonly fire: (event: Event) => void;
}) {
  const {
    runtime, state, correction, scannerRef, correctionOriginRef, linksDialogRef, linksOriginRef, returnToFiles, returnToPhotos,
    documentScan, photoScan, offersPhotoClose, offersCorrection, libraryReturn, reviewLayer, scopeCurrent, pageVersions,
    searchVisit, photoVisit, closeVisit, correctionVisit, linksVisit, readingVisit, allowed, fire,
  } = input;
  const readScan = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const bindPress = (button: HTMLButtonElement | null, visit: object, capture: (button: HTMLButtonElement) => ScanWitness | undefined) =>
    bindScanControl(button, visit, (target) => capture(target)?.arrived);
  const press = (button: HTMLButtonElement, event: Event, witness: ScanWitness | undefined, trusted: boolean, returned?: Element) => {
    if (witness === undefined) {
      if (trusted) fire(event);
      else reportScreenPress(button, Promise.resolve(false));
      return;
    }
    const result = runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(event, From.owner, witness.current)));
    reportScreenPress(button, result.then((exit) => Exit.isSuccess(exit) ? () => {
      const view = seeScreen(button.ownerDocument);
      const root = returned !== undefined && view?.root?.contains(returned) === true ? returned : view?.root;
      return root !== undefined && witness.arrived(root);
    } : false));
  };
  const captureClose = (button: HTMLButtonElement) => {
    const parent = scannerRef.current;
    if (!parent || !libraryReturn) return undefined;
    const current = (latest: Scanner) => scannerRef.current === parent && returnToFiles?.current === libraryReturn
      && libraryReturn.current() && parent.contains(button) && seeScreen(button.ownerDocument)?.root === parent
      && showsEmptyDocument(latest) && latest.keeping.loading.ticket === libraryReturn.ticket
      && latest.images === state.images && latest.keeping.draft.edits === state.keeping.draft.edits;
    if (!current(readScan())) return undefined;
    const arrived = (anchor: Element) => {
      const latest = readScan();
      return !parent.isConnected && !latest.open && latest.keeping.loading.ticket === libraryReturn.ticket && libraryReturn.arrived(anchor);
    };
    return { current, arrived, library: libraryReturn.library };
  };
  const bindClose = (button: HTMLButtonElement | null) =>
    libraryReturn === undefined ? undefined : bindScanControl(button, closeVisit, (target) => captureClose(target)?.arrived);
  const closeDocument = (button: HTMLButtonElement, trusted: boolean) => {
    const source = captureClose(button);
    if (!source) {
      if (trusted) fire(closeScanner);
      else reportScreenPress(button, Promise.resolve(false));
      return;
    }
    const result = runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(closeScanner, From.owner, source.current)));
    reportScreenPress(button, result.then((exit) => Exit.isSuccess(exit) ? () => {
      const shown = seeScreen(button.ownerDocument);
      return shown?.layer === undefined && shown?.root?.contains(source.library) === true && source.arrived(source.library);
    } : false));
  };
  const captureSearch = (button: HTMLButtonElement) => {
    const parent = scannerRef.current;
    if (parent === null) return undefined;
    const ticket = state.search.ticket + 1;
    const sameScan = (latest: Scanner) => scannerRef.current === parent && parent.isConnected && latest.open
      && latest.origin === searchVisit.origin && latest.images === searchVisit.images && scanPageVersions(latest.pages) === pageVersions
      && latest.pdf.id === searchVisit.attempt && latest.pdf.outcome === searchVisit.outcome && scopeCurrent?.() !== false;
    const current = (latest: Scanner) => sameScan(latest) && latest.search.ticket === state.search.ticket
      && canStartSearch(latest, "Owner") && button.isConnected && !button.disabled && parent.contains(button)
      && seeScreen(button.ownerDocument)?.root === parent;
    if (!current(readScan())) return undefined;
    const arrived = (anchor: Element) => {
      const latest = readScan();
      return sameScan(latest) && currentSearch(latest, ticket) && latest.search.stage !== "SearchClosed"
        && anchor.getAttribute("data-alpha-thin-layer") === reviewLayer
        && anchor.getAttribute("data-alpha-search-ticket") === String(ticket);
    };
    return { current, arrived };
  };
  const captureCorrection = (button: HTMLButtonElement, image: number) => {
    const parent = scannerRef.current;
    const revision = correctionVisit.revision;
    if (!offersCorrection || parent === null || revision === undefined) return undefined;
    const readCorrection = () => runtime.runSync(Effect.flatMap(CorrectionMachine, (machine) => machine.get()));
    const currentScan = () => {
      const latest = runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
      return scannerRef.current === parent && parent.isConnected && latest.open && latest.origin === "Document"
        && latest.keeping.loading.ticket === correctionVisit.ticket && scanPageVersions(latest.pages) === pageVersions
        && canAdd(latest, latest.images + 1, image, true, "Phone");
    };
    const current = (latest: Correction) => currentScan() && latest.image === 0 && latest.edges.revision === revision
      && parent.contains(button) && seeScreen(button.ownerDocument)?.root === parent;
    if (!current(readCorrection())) return undefined;
    const origin: ScanCorrectionOrigin = { scanner: parent, image, revision: revision + 1, current: currentScan };
    const arrived = (anchor: Element) => {
      const latest = readCorrection();
      return currentScan() && latest.image === image && latest.edges.revision === origin.revision
        && anchor.matches(`[role="dialog"][data-alpha-thin-layer="${scanCorrectionLayer}"][data-alpha-scan-outline="${origin.revision}"]`);
    };
    return { current, arrived, origin };
  };
  const bindCorrection = (button: HTMLButtonElement | null, image: number) =>
    !offersCorrection ? undefined : bindScanControl(button, correctionVisit, (target) => captureCorrection(target, image)?.arrived);
  const openCorrection = (button: HTMLButtonElement, image: number, trusted: boolean) => {
    const source = captureCorrection(button, image);
    const event = { type: "begin", image } as const;
    if (source === undefined) {
      if (trusted || !offersCorrection) void correction.send(event, From.owner);
      else reportScreenPress(button, Promise.resolve(false));
      return;
    }
    correctionOriginRef.current = source.origin;
    const result = runtime.runPromiseExit(Effect.flatMap(CorrectionMachine, (machine) => machine.send(event, From.owner, source.current)));
    reportScanPress(button, result, source.arrived);
  };
  const mountedLinks = linksOriginRef.current;
  const offerCloseLinks = allowed(closeLinks) && mountedLinks?.showsReview(state) === true;
  const captureOpenLinks = (button: HTMLButtonElement, image: number) => {
    const parent = scannerRef.current;
    const page = state.pages.find((candidate) => candidate.image === image);
    if (!documentScan || parent === null || page === undefined) return undefined;
    const sameScan = (latest: Scanner) => scannerRef.current === parent && parent.isConnected && latest.open && latest.origin === "Document"
      && latest.keeping.loading.ticket === linksVisit.ticket && scanPageVersions(latest.pages) === pageVersions
      && latest.text.links.revision === linksVisit.revision && latest.text.opening.id === state.text.opening.id;
    const origin: ScanLinksOrigin = { scanner: parent, button, visit: linksVisit, sameScan, showsReview: (latest) => sameScan(latest)
      && latest.text.links.showing && latest.text.links.shown === linksVisit.revision
      && latest.text.linksOf.image === page.image && latest.text.linksOf.edits === page.edits };
    const current = (latest: Scanner) => sameScan(latest) && canReviewLinks(latest, image, "Owner")
      && parent.contains(button) && seeScreen(button.ownerDocument)?.root === parent;
    if (!current(readScan())) return undefined;
    const arrived = (anchor: Element) => linksOriginRef.current?.button === button && linksOriginRef.current.visit === linksVisit
      && origin.showsReview(readScan()) && anchor === linksDialogRef.current;
    return { current, arrived, origin };
  };
  const captureCloseLinks = (button: HTMLButtonElement) => {
    const layer = linksDialogRef.current;
    if (!offerCloseLinks || mountedLinks === undefined || layer === null) return undefined;
    const current = (latest: Scanner) => linksOriginRef.current === mountedLinks && mountedLinks.showsReview(latest)
      && linksDialogRef.current === layer && layer.contains(button) && seeScreen(button.ownerDocument)?.root === layer;
    if (!current(readScan())) return undefined;
    const arrived = (anchor: Element) => {
      const latest = readScan();
      return linksOriginRef.current === mountedLinks && anchor === mountedLinks.scanner && !layer.isConnected
        && mountedLinks.sameScan(latest) && !latest.text.links.showing;
    };
    return { current, arrived, origin: mountedLinks };
  };
  const pressLinks = (button: HTMLButtonElement, trusted: boolean, event: Extract<Event, { type: "reviewLinks" | "closeLinks" }>) => {
    const source = event.type === "reviewLinks" ? captureOpenLinks(button, event.image) : captureCloseLinks(button);
    if (source === undefined) {
      if (trusted) fire(event);
      else reportScreenPress(button, Promise.resolve(false));
      return;
    }
    if (event.type === "reviewLinks") linksOriginRef.current = source.origin;
    const current = (latest: Scanner) => linksOriginRef.current === source.origin && source.current(latest);
    const result = runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(event, From.owner, current)));
    reportScanPress(button, result, source.arrived);
  };
  const captureReading = (button: HTMLButtonElement, image: number) => {
    const parent = scannerRef.current;
    const row = button.closest("li");
    if ((!documentScan && !photoScan) || parent === null || row === null) return undefined;
    const pageOrder = state.pages.map((page) => page.image).join(":");
    const next = state.text.reading.ticket + 1;
    const sameScan = (latest: Scanner) => scannerRef.current === parent && parent.contains(row) && latest.open && latest.origin === state.origin
      && scopeCurrent?.() !== false && latest.keeping.loading.ticket === readingVisit.ticket && latest.pages.map((page) => page.image).join(":") === pageOrder;
    const current = (latest: Scanner) => sameScan(latest) && latest.text.reading.ticket === readingVisit.reading
      && scanPageVersions(latest.pages) === pageVersions && canRecognize(latest, image, "Owner")
      && row.contains(button) && !button.disabled && seeScreen(button.ownerDocument)?.root === parent;
    if (!current(readScan())) return undefined;
    const arrived = (anchor: Element) => {
      const latest = readScan();
      return anchor === parent && sameScan(latest) && latest.text.read === image && latest.text.reading.ticket === next
        && row.getAttribute("data-alpha-scan-reading") === String(next);
    };
    return { current, arrived };
  };
  const capturePhotoClose = (button: HTMLButtonElement): ScanWitness | undefined => {
    const parent = scannerRef.current;
    if (!offersPhotoClose || returnToPhotos == null || parent === null) return undefined;
    const samePhoto = (latest: Scanner) => returnToPhotos.current() && latest.images === photoVisit.image;
    const current = (latest: Scanner) => samePhoto(latest) && latest.origin === "SelectedImage" && canClose(latest, "Owner")
      && latest.pdf.outcome !== "Recorded" && latest.pdf.outcome !== "Sent"
      && latest.search.stage === "SearchClosed" && parent.contains(button) && seeScreen(button.ownerDocument)?.root === parent;
    if (!current(readScan())) return undefined;
    return { current, arrived: (anchor) => {
      const latest = readScan();
      return !parent.isConnected && !latest.open && latest.pages.length === 0 && samePhoto(latest)
        && anchor === returnToPhotos.grid && anchor.getAttribute("data-alpha-thin-layer") === returnToPhotos.layer;
    } };
  };
  const readPage = (button: HTMLButtonElement, image: number, trusted: boolean) => {
    press(button, { type: "recognize", image }, captureReading(button, image), trusted);
  };
  return {
    bindPress, press, bindClose, closeDocument, captureSearch, bindCorrection, openCorrection,
    offerCloseLinks, captureOpenLinks, captureCloseLinks, pressLinks, captureReading, capturePhotoClose, readPage,
  };
}

/** Arrange the images of a scanned document before saving the draft, the PDF or a photo. @model spec/app/files/scan.md */
export function Scan({ runtime, returnToFiles, returnToPhotos }: Shown<Runtime> & { readonly returnToPhotos?: ScanPhotosReturn | null; readonly returnToFiles?: RefObject<ScanLibraryReturn | undefined> }) {
  const standalone = useStandaloneAppSurface();
  const { state, can, send } = useMachine(runtime);
  const correction = useCorrection(runtime);
  const assetsShelf = runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.version()));
  useSyncExternalStore(assetsShelf.subscribe, assetsShelf.snapshot, assetsShelf.snapshot);
  const scannerRef = useRef<HTMLDivElement>(null);
  const correctionOriginRef = useRef<ScanCorrectionOrigin | undefined>(undefined);
  const linksDialogRef = useRef<HTMLDivElement>(null);
  const linksOriginRef = useRef<ScanLinksOrigin | undefined>(undefined);
  const pageVersions = state === undefined ? "" : scanPageVersions(state.pages);
  const pendingMoveRef = useRef<{ readonly button: HTMLButtonElement; readonly run: () => void } | undefined>(undefined);
  const moveVisit = useMemo(() => ({ pageVersions, ticket: state?.keeping.loading.ticket,
    base: state?.keeping.draft.base, edits: state?.keeping.draft.edits }),
  [pageVersions, state?.keeping.loading.ticket, state?.keeping.draft.base, state?.keeping.draft.edits]);
  const searchVisit = useMemo(() => ({ pageVersions, ticket: state?.search.ticket, origin: state?.origin, images: state?.images,
    attempt: state?.pdf.id, outcome: state?.pdf.outcome, returnToPhotos }),
  [pageVersions, state?.search.ticket, state?.origin, state?.images, state?.pdf.id, state?.pdf.outcome, returnToPhotos]);
  const photoVisit = useMemo(() => ({ source: returnToPhotos, image: state?.images, read: state?.text.reading.ticket, pageVersions }),
    [returnToPhotos, state?.images, state?.text.reading.ticket, pageVersions]);
  const closeVisit = useMemo(() => ({ ticket: state?.keeping.loading.ticket, images: state?.images, edits: state?.keeping.draft.edits }),
    [state?.keeping.loading.ticket, state?.images, state?.keeping.draft.edits]);
  const correctionVisit = useMemo(() => ({ pageVersions, ticket: state?.keeping.loading.ticket, revision: correction.state?.edges.revision }),
    [pageVersions, state?.keeping.loading.ticket, correction.state?.edges.revision]);
  const linksVisit = useMemo(() => ({ pageVersions, ticket: state?.keeping.loading.ticket, revision: state?.text.links.revision,
    showing: state?.text.links.showing }), [pageVersions, state?.keeping.loading.ticket, state?.text.links.revision, state?.text.links.showing]);
  const readingVisit = useMemo(() => ({ ticket: state?.keeping.loading.ticket, reading: state?.text.reading.ticket, pageVersions, returnToPhotos }),
    [state?.keeping.loading.ticket, state?.text.reading.ticket, pageVersions, returnToPhotos]);
  if (!state?.open) return null;
  const allowed = (event: Event) => can(event, "Owner");
  const fire = (event: Event) => { if (allowed(event)) void send(event, From.owner); };
  const selected = (image: File, replacing: number, camera: boolean) => { void runtime.runPromiseExit(addScanImage(image, replacing, camera)); };
  const selectedImage = state.origin === "SelectedImage";
  const documentScan = state.origin === "Document";
  const photoScan = selectedImage && returnToPhotos != null;
  const scannerLayer = selectedImage ? returnToPhotos === undefined ? "files-scan-text" : photoScanTextLayer : scanDocumentLayer;
  const reviewLayer = returnToPhotos === undefined ? searchableReviewLayer : photosSearchableReviewLayer;
  const scopeCurrent = returnToPhotos === undefined ? undefined : () => photoScan && returnToPhotos.current();
  const visibleToAgent = returnToPhotos === undefined || photoScan;
  const busy = state.pdf.outcome === "Recorded" || state.pdf.outcome === "Sent";
  const offersPhotoClose = photoScan && !busy && state.search.stage === "SearchClosed" && allowed(closeScanner);
  const review = state.keeping.overwrite.showing;
  const ready = can({ type: "add", frame: state.images + 1, replacing: 0, camera: false }, "Phone");
  const [canExport, canSaveDraft, canLoadDraft, canDeleteDraft, searchable] = [
    allowed({ type: "exportPdf" }), allowed({ type: "saveDraft" }), allowed({ type: "askToResume" }),
    allowed({ type: "discardDraft" }), allowed({ type: "startSearch" }),
  ];
  const offersSearch = visibleToAgent && searchable;
  const offersKeep = standalone && visibleToAgent && documentScan && canDeleteDraft;
  const bindKeep = (button: HTMLButtonElement | null) => {
    if (!offersKeep) return;
    return bindScanControl(button, moveVisit, (target) => {
      const question = target.closest(`[role="dialog"][data-alpha-thin-layer="${discardLayer}"]`);
      const scanner = scannerRef.current;
      const saved = scanPageVersions(state.keeping.saved);
      const unchanged = () => {
        const latest = runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
        return scannerRef.current === scanner && latest.open && latest.origin === "Document"
          && latest.keeping.loading.ticket === moveVisit.ticket && latest.keeping.draft.base === moveVisit.base
          && latest.keeping.draft.edits === moveVisit.edits && latest.keeping.discard.id === state.keeping.discard.id
          && latest.keeping.discard.outcome === state.keeping.discard.outcome && latest.keeping.stored === state.keeping.stored
          && scanPageVersions(latest.keeping.saved) === saved && scanPageVersions(latest.pages) === moveVisit.pageVersions;
      };
      if (!question || !scanner || !unchanged() || seeScreen(target.ownerDocument)?.root !== question) return undefined;
      return (anchor) => !question.isConnected && anchor === scanner && unchanged();
    });
  };
  const offersMoves = documentScan && state.pages.length > 1 && keptDocument(state) && scanPageVersions(state.keeping.saved) === pageVersions;
  const moveButton = createScanMoveAction({ runtime, state, scannerRef, pendingMoveRef, offersMoves, pageVersions, moveVisit, allowed, fire });
  const offersCorrection = documentScan && correction.state?.image === 0;
  const libraryReturn = showsEmptyDocument(state) && allowed(closeScanner) && returnToFiles?.current?.ticket === state.keeping.loading.ticket
    ? returnToFiles.current : undefined;
  const { bindPress, press, bindClose, closeDocument, captureSearch, bindCorrection, openCorrection, offerCloseLinks, captureOpenLinks, captureCloseLinks, pressLinks, captureReading, capturePhotoClose, readPage } = createScanOverlayActions({
    runtime, state, correction, scannerRef, correctionOriginRef, linksDialogRef, linksOriginRef, returnToFiles, returnToPhotos,
    documentScan, photoScan, offersPhotoClose, offersCorrection, libraryReturn, reviewLayer, scopeCurrent, pageVersions,
    searchVisit, photoVisit, closeVisit, correctionVisit, linksVisit, readingVisit, allowed, fire,
  });
  const links = state.text.links.showing ? runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.words(state.text.linksOf.image, state.text.linksOf.edits)))?.links ?? [] : [];
  const unconfirmed = state.pdf.outcome === "Unknown" || (state.pdf.outcome === "Sent" && state.search.stage === "SearchClosed" && state.search.tried);
  return (
    <>
    <Dialog open onOpenChange={(open) => { if (!open) fire(closeScanner); }}>
      <DialogContent ref={scannerRef} data-alpha-thin-layer={visibleToAgent ? scannerLayer : undefined} data-alpha-scan-ticket={state.keeping.loading.ticket}
        data-alpha-thin-describe="" data-screen-withheld={visibleToAgent ? undefined : ""} aria-describedby={undefined}
        withAskAlpha={photoScan || offersSearch || libraryReturn !== undefined || offersMoves || (offersCorrection && state.pages.length > 0)
          || (documentScan && state.pages.some(({ image }) => allowed({ type: "reviewLinks", image }) || allowed({ type: "recognize", image })))}
        closeLabel={selectedImage ? "Cancel scan" : "Close document"} closeButtonProps={offersPhotoClose ? {
          ref: (button) => bindPress(button, photoVisit, capturePhotoClose), "data-alpha-thin-control": returnToPhotos.layer, "data-screen-press-receipt": "",
          onClick: (event) => { event.preventDefault(); press(event.currentTarget, closeScanner, capturePhotoClose(event.currentTarget), event.isTrusted, returnToPhotos.grid); },
        } : libraryReturn === undefined ? { "data-screen-withheld": "" } : {
          ref: bindClose, "data-alpha-thin-control": "files-library", "data-screen-press-receipt": "",
          onClick: (event) => { event.preventDefault(); closeDocument(event.currentTarget, event.isTrusted); },
        }}
        className={cn(scanPanel, "shrink-0 overflow-hidden bg-background text-foreground")}>
        <DialogTitle className={cn("shrink-0", scanTitle)}>{selectedImage ? "Scan text" : "Scan document"}</DialogTitle>
        <div role="region" aria-label="Review details" data-screen-scrollport="" className="min-h-0 space-y-4 overflow-y-auto overscroll-contain">
          <p data-screen-withheld="" className="text-sm leading-details text-muted-foreground">
            {selectedImage
              ? <span className="rounded-full bg-secondary px-2.5 py-0.5 text-meta font-semibold">On device</span>
              : state.pages.length === 0 ? "No pages" : `${state.pages.length}/${pageLimit} pages`}
          </p>
          {state.keeping.broken && <Alert data-screen-withheld="" variant="destructive">Saved draft unreadable</Alert>}
          {allowed({ type: "resume" }) && (
            <div data-screen-withheld="" className="flex items-center justify-between rounded-tile bg-secondary p-3">
              <span>{review ? "Replace these pages with the saved draft?" : "Saved draft"}</span>
              <Button size="sm" onClick={() => fire({ type: "resume" })}>Resume draft</Button>
            </div>
          )}
          {allowed({ type: "takeTheirs" }) && <Button data-screen-withheld="" variant="secondary" size="sm" onClick={() => fire({ type: "takeTheirs" })}>Read saved draft</Button>}
          {allowed({ type: "keepMine" }) && <Button data-screen-withheld="" variant="secondary" size="sm" onClick={() => fire({ type: "keepMine" })}>Keep my pages</Button>}
          {ready && (
            <div data-screen-withheld="" className="flex flex-wrap gap-2">
              <PickPage capture replacing={0} selected={selected} label="Capture new page">Capture page</PickPage>
              <PickPage capture={false} replacing={0} selected={selected} label="Add page">Add image</PickPage>
            </div>
          )}
          {state.pages.length > 0 && (
            <ol className="space-y-2" data-alpha-scan-pages="" aria-label={`${state.pages.length} of ${pageLimit} scanned pages`}>
              {state.pages.map(({ image, text, blank, edits }, at) => {
                const page = runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.read(image)));
                const words = text === 0 ? undefined : runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.words(image, edits)));
                const begin = { type: "begin", image } as const;
                const read = { type: "recognize", image } as const;
                const reading = state.text.reading.status === "Loading" && state.text.read === image;
                const offerReading = (documentScan || photoScan) && !reading;
                const event = state.text.eventOf.image === image && state.text.eventOf.edits === edits ? state.text.event : undefined;
                const suggestion = event !== undefined && state.text.found ? runtime.runSync(Effect.flatMap(ScanAssets, (assets) => assets.event(event.ticket))) : undefined;
                const replace = can({ type: "add", frame: state.images + 1, replacing: image, camera: true }, "Phone");
                const canEdit = allowed({ type: "editText", image, links: 0 }) && !busy;
                const number = at + 1;
                const reviewLinks = { type: "reviewLinks", image } as const;
                const earlier = { type: "swapPages", slot: at - 1, earlier: state.pages[at - 1]?.image ?? 0, later: image } as const;
                const later = { type: "swapPages", slot: at, earlier: image, later: state.pages[at + 1]?.image ?? 0 } as const;
                const reviewed = !blank && words !== undefined && (
                  <details data-screen-withheld="" open={selectedImage || undefined}>
                    <summary className={cn("cursor-pointer rounded-sm font-semibold", focusRing)}>{selectedImage ? "Scanned text" : "Review page text"}</summary>
                    {words.lines.length === 0 ? <p className="whitespace-pre-wrap">{words.text}</p> : words.lines.map((line, index) => (
                      <ScanLineInput
                        key={`${image}:${line.x}:${line.y}:${line.width}:${line.height}:${line.text.slice(0, 16)}`}
                        index={index}
                        text={line.text}
                        disabled={!canEdit}
                        onCommit={(value) => runtime.runPromiseExit(editScanLine(image, index, value))}
                      />
                    ))}
                  </details>
                );
                return (
                  <li key={image} data-alpha-scan-reading={state.text.read === image ? state.text.reading.ticket : undefined}
                    className={selectedImage ? "grid gap-4" : "grid gap-3 rounded-lg border border-border p-3"}>
                    {!selectedImage && <h3 data-screen-withheld="" className="font-bold">Page {number}</h3>}
                    {page !== undefined && <img data-screen-withheld="" src={page.uri} alt={selectedImage ? "Selected image" : `Document page ${number}`} className={selectedImage ? "h-40 w-full rounded-frame bg-secondary object-contain" : "h-32.5 w-full object-contain"} loading="lazy" />}
                    <div className="flex flex-wrap gap-1 empty:hidden">
                      {!selectedImage && <>
                        {moveButton(earlier, number, "earlier")}
                        {moveButton(later, number, "later")}
                      </>}
                      {!busy && replace && correction.can(begin, "Owner") && <Button variant="secondary" size="icon" className={pageAction}
                        aria-label={`Correct page ${number}`} data-alpha-thin-control={offersCorrection ? scanCorrectionLayer : undefined}
                        data-screen-viewport-only="" data-screen-withheld={offersCorrection ? undefined : ""} data-screen-press-receipt={offersCorrection ? "" : undefined}
                        ref={(button) => bindCorrection(button, image)} onClick={(event) => openCorrection(event.currentTarget, image, event.isTrusted)}><Crop /></Button>}
                      {replace && <div data-screen-withheld="" className="contents">
                        <PickPage iconOnly capture={false} replacing={image} selected={selected} label={`Replace page ${number}`}><ImagePlus aria-hidden /></PickPage>
                        <PickPage iconOnly capture replacing={image} selected={selected} label={`Retake page ${number}`}><Camera aria-hidden /></PickPage>
                      </div>}
                      {!selectedImage && allowed({ type: "remove", image }) && <Button data-screen-withheld="" variant="secondary" size="icon" className={pageAction} aria-label={`Remove page ${number}`} onClick={() => fire({ type: "remove", image })}><Trash2 /></Button>}
                    </div>
                    {selectedImage && reviewed}
                    <div className="flex flex-wrap items-center gap-2 empty:hidden">
                      {allowed({ type: "showPages" }) && <Button data-screen-withheld="" variant="secondary" className={scanButton} onClick={() => fire({ type: "showPages" })}>Multi-page</Button>}
                      {allowed({ type: "keepPhoto", image }) && <Button data-screen-withheld="" variant="secondary" className={scanButton} onClick={() => fire({ type: "keepPhoto", image })}>Keep photo</Button>}
                      {reading && selectedImage ? <p data-screen-withheld="" role="status" className="text-sm text-muted-foreground">Reading text…</p> : allowed(read) && <Button
                        ref={offerReading ? (button) => bindPress(button, readingVisit, (target) => captureReading(target, image)) : undefined}
                        aria-label={documentScan ? `Read text on page ${number}` : undefined} data-screen-viewport-only=""
                        data-alpha-thin-control={offerReading ? (photoScan ? "" : scanDocumentLayer) : undefined} data-screen-press-receipt={offerReading ? "" : undefined}
                        data-screen-withheld={offerReading ? undefined : ""} variant="secondary" className={scanButton} loading={reading}
                        onClick={(event) => (documentScan || photoScan) ? readPage(event.currentTarget, image, event.isTrusted) : fire(read)}>Read text</Button>}
                      {allowed({ type: "copyText", image }) && <Button data-screen-withheld="" variant="secondary" className={scanButton} onClick={() => fire({ type: "copyText", image })}>Copy text</Button>}
                      {allowed(reviewLinks) && <Button aria-label={documentScan ? `Review links on page ${number}` : undefined}
                        data-alpha-thin-control={documentScan ? scanLinksLayer : undefined}
                        data-screen-withheld={documentScan ? undefined : ""} data-screen-viewport-only=""
                        data-screen-press-receipt={documentScan ? "" : undefined}
                        ref={documentScan ? (button) => bindPress(button, linksVisit, (target) => captureOpenLinks(target, image)) : undefined}
                        variant="secondary" className={scanButton}
                        onClick={(event) => documentScan ? pressLinks(event.currentTarget, event.isTrusted, reviewLinks) : fire(reviewLinks)}>Review links</Button>}
                      {allowed({ type: "suggestEvent", image }) && <Button data-screen-withheld="" variant="secondary" className={scanButton} loading={event?.status === "Loading"} onClick={() => fire({ type: "suggestEvent", image })}>Suggest event</Button>}
                    </div>
                    {suggestion !== undefined && event !== undefined && (
                      <div data-screen-withheld="" className="grid gap-2 rounded-tile bg-secondary p-3">
                        <strong>{suggestion.fields.title}</strong>
                        {suggestion.disclosures.map((detail) => <p key={detail} className="text-sm">{detail}</p>)}
                        <Button size="sm" onClick={() => void runtime.runPromiseExit(reviewCalendarEvent(event.ticket))}>Review in Calendar</Button>
                      </div>
                    )}
                    {event?.status === "Loaded" && !suggestion && <p data-screen-withheld="" className="text-sm text-muted-foreground">No date found</p>}
                    {blank && <p data-screen-withheld="" className="text-sm text-muted-foreground">No text found</p>}
                    {!selectedImage && reviewed}
                    {state.text.reading.status === "Failed" && state.text.read === image && <Alert data-screen-withheld="" variant="destructive">Couldn't read text</Alert>}
                  </li>
                );
              })}
            </ol>
          )}
          {state.problem !== "NoProblem" && <Alert data-screen-withheld="" variant="destructive">{state.problem === "TooLarge" ? "Document too large" : state.problem === "TooMuchText" ? "Too much text for PDF" : "Couldn't create PDF"}</Alert>}
          {state.pdf.outcome === "Refused" && <Alert data-screen-withheld="" variant="destructive">PDF not saved</Alert>}
          {unconfirmed && <Alert data-screen-withheld="" variant="destructive">PDF save unconfirmed</Alert>}
          {state.text.note.outcome === "Unknown" && <Alert data-screen-withheld="" variant="destructive">Note save unconfirmed</Alert>}
          {allowed({ type: "makeNote" }) && (
            <Dialog>
              <DialogTrigger asChild><Button data-screen-withheld="" variant="secondary" className={cn(scanButton, "w-full")}>Make note</Button></DialogTrigger>
              <NoteReview runtime={runtime} pages={state.pages} save={() => fire({ type: "makeNote" })} />
            </Dialog>
          )}
          {(canSaveDraft || canLoadDraft || canDeleteDraft) && (
            <details data-screen-withheld="">
              <summary className={cn("min-h-11 cursor-pointer content-center text-sm text-muted-foreground", focusRing)}>Draft options</summary>
              <div className="flex flex-wrap gap-2">
                {canSaveDraft && <Button variant="secondary" size="sm" aria-label="Save document draft" onClick={() => fire({ type: "saveDraft" })}>Save draft</Button>}
                {canLoadDraft && <Button variant="secondary" size="sm" aria-label="Load saved draft" onClick={() => fire({ type: "askToResume" })}>Resume draft</Button>}
                {canDeleteDraft && (
                  <Dialog>
                    <DialogTrigger asChild><Button variant="ghost" size="sm"><Trash2 />Delete draft</Button></DialogTrigger>
                    <DialogContent aria-describedby={undefined} withAskAlpha={offersKeep}
                      data-alpha-thin-layer={offersKeep ? discardLayer : undefined}
                      aria-label={offersKeep ? "Delete scan draft" : undefined}>
                      <DialogTitle>Delete this draft?</DialogTitle>
                      <div className="flex justify-end gap-2">
                        <DialogClose asChild><Button variant="secondary" size="sm" ref={bindKeep} data-consequence="none"
                          data-alpha-thin-control={offersKeep ? scanDocumentLayer : undefined}>Cancel</Button></DialogClose>
                        <DialogClose asChild><Button variant="destructive" size="sm" data-screen-withheld={offersKeep ? "" : undefined}
                          onClick={() => fire({ type: "discardDraft" })}>Delete draft</Button></DialogClose>
                      </div>
                    </DialogContent>
                  </Dialog>
                )}
              </div>
            </details>
          )}
        </div>
        {(canExport || busy) && (
          <div className={scanActions}>
            <Button data-screen-withheld="" className={scanPrimary} loading={busy} onClick={() => fire({ type: "exportPdf" })}>{selectedImage ? "Save photo PDF" : "Save PDF"}</Button>
            {searchable && <Button ref={offersSearch ? (button) => bindPress(button, searchVisit, captureSearch) : undefined}
              data-alpha-thin-control={offersSearch ? reviewLayer : undefined} data-screen-withheld={offersSearch ? undefined : ""}
              data-screen-press-receipt={offersSearch ? "" : undefined} variant="ghost" className={scanQuiet}
              onClick={(event) => press(event.currentTarget, { type: "startSearch" }, offersSearch ? captureSearch(event.currentTarget) : undefined, event.isTrusted)}>Searchable PDF</Button>}
          </div>
        )}
      </DialogContent>
    </Dialog>
    <ScanCorrection runtime={runtime} origin={correctionOriginRef} />
    {state.search.stage !== "SearchClosed" && <ScanSearchable key={state.search.ticket} runtime={runtime} state={state} scanner={scannerRef}
      layer={scannerLayer} reviewLayer={reviewLayer} ownerCurrent={scopeCurrent} />}
    <Dialog open={state.text.links.showing} onOpenChange={(open) => { if (!open) fire(closeLinks); }}>
      <DialogContent ref={linksDialogRef} aria-describedby={undefined} closeLabel="Close links" withAskAlpha={offerCloseLinks}
        data-alpha-thin-layer={offerCloseLinks ? scanLinksLayer : undefined} data-screen-withheld={offerCloseLinks ? undefined : ""}
        closeButtonProps={offerCloseLinks ? {
          ref: (button) => bindPress(button, linksVisit, captureCloseLinks), "data-alpha-thin-control": scannerLayer, "data-screen-press-receipt": "",
          onClick: (event) => { event.preventDefault(); pressLinks(event.currentTarget, event.isTrusted, closeLinks); },
        } : undefined}>
        <DialogTitle>Scanned links</DialogTitle>
        {links.length === 0 && <p data-screen-withheld="">No links found</p>}
        {links.map((url, index) => (
          <Button key={url} data-screen-withheld="" variant="ghost" className="max-w-full justify-start whitespace-normal break-all" disabled={!allowed({ type: "openLink", link: index + 1 })} onClick={() => fire({ type: "openLink", link: index + 1 })}>{url}</Button>
        ))}
      </DialogContent>
    </Dialog>
    </>
  );
}
