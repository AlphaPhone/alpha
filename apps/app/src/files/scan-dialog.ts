// spec/app/files/scan.md, "Story: Arrange the pages"; spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"
import { cn } from "@repo/ui";
import { Exit } from "effect";
import type { Scan } from "../../gen/app__files__scan.ts";
import { bindScreenControlVisit, reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";

export const scanDocumentLayer = "files-scan-document";
export const scanCorrectionLayer = "files-scan-correction";

export type ScanLibraryReturn = {
  readonly ticket: number;
  readonly library: HTMLElement;
  readonly current: () => boolean;
  readonly arrived: (anchor: Element) => boolean;
};

export type ScanCorrectionOrigin = {
  readonly scanner: HTMLElement;
  readonly image: number;
  readonly revision: number;
  readonly current: () => boolean;
};

export const photoScanTextLayer = "photos-scan-text";
export const photoScanReturnLayer = "photos-scan-return";
export const searchableReviewLayer = "files-scan-searchable-review";
export const photosSearchableReviewLayer = "photos-scan-searchable-review";

export type ScanPhotosReturn = {
  readonly grid: HTMLDivElement;
  readonly layer: string;
  readonly current: () => boolean;
};

/** The captured scanner pages, independent of generated snapshot object identity. */
export function scanPageVersions(pages: Scan["pages"]): string {
  return pages.map(({ image, camera, text, blank, edits, links }) => [image, camera, text, blank, edits, links].join(":")).join("/");
}

/** The scanner's dialogs: a card centred on the screen, 20px in, its parts 16px apart. */
export const scanPanel = cn("top-1/2 bottom-auto max-h-[calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_24px)] -translate-y-1/2 gap-4 rounded-panel p-5 text-md leading-details");

/** A scanner dialog's heading. */
export const scanTitle = cn("font-display text-review-title font-light");

/** A scanner dialog's text button: half a row wide, until its label needs more. */
export const scanButton = cn("h-auto min-h-11 min-w-0 flex-1 basis-36 rounded-panel bg-secondary px-4 py-3 text-md leading-row font-medium whitespace-normal text-secondary-foreground hover:bg-accent");

/** The dialog's main action in its foot. */
export const scanPrimary = cn(scanButton, "bg-alpha text-alpha-foreground hover:bg-alpha/90");

/** A further action beside it in the foot, with no fill. */
export const scanQuiet = cn(scanButton, "bg-transparent text-foreground");

/** The foot of a scanner dialog: its actions under a rule. */
export const scanActions = cn("flex shrink-0 flex-wrap gap-2 border-t border-border pt-3");

/** A line of text read from a page, to correct. */
export const scanText = cn("block min-h-11 w-full rounded-sm border border-border bg-card p-2 text-md leading-details");

export function bindScanControl(
  button: HTMLButtonElement | null,
  visit: object,
  arrived: (button: HTMLButtonElement) => ((anchor: Element) => boolean) | undefined,
): (() => void) | undefined {
  if (button === null) return undefined;
  const disposeVisit = bindScreenControlVisit(button, visit);
  const disposeDestination = suiteScreenDestination(button, () => arrived(button), visit, "read");
  return () => { disposeVisit(); disposeDestination(); };
}

export function reportScanPress(
  button: HTMLButtonElement,
  result: Promise<Exit.Exit<unknown, unknown>>,
  arrived: (anchor: Element) => boolean,
): void {
  reportScreenPress(button, result.then((exit) => Exit.isSuccess(exit) ? () => {
    const shown = seeScreen(button.ownerDocument);
    return shown?.root !== undefined && arrived(shown.root);
  } : false));
}
