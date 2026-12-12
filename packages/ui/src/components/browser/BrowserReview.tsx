import type { ReactNode } from "react";
import * as AlertDialogPrimitive from "@radix-ui/react-alert-dialog";
import { cn } from "../../lib/cn.ts";
import { useLayerRef, usePortalContainer } from "../../lib/layers.tsx";
import { type ScreenShown, screenMark } from "../../lib/screen.ts";
import { aboveDock, aboveDockFootPadding, overlay, sheetHandle, sheetKeyboard, sheetPanel, surfaceTitle } from "../../lib/styles.ts";
import { Button } from "../Button.tsx";

export type BrowserReviewProps = {
  /** Whether the review is open; the parent keeps it. */
  open: boolean;
  /** What is being reviewed, as its heading. */
  title: string;
  /** What going ahead does. */
  children?: ReactNode;
  /** The words on the button that goes ahead. */
  confirmLabel: string;
  /** The words on the button that backs out. */
  cancelLabel?: string;
  /** Sets going ahead apart from backing out, for something that removes or replaces what is kept. */
  destructive?: boolean;
  /** Called by the button that goes ahead. */
  onConfirm: () => void;
  /** Called by the cancel button and Escape. */
  onCancel: () => void;
  /** How the agent's screen description takes the review: `asks` for a question about the owner's own browsing data, `withheld` for the owner's review of what the agent proposed, and `reviewed`, the default, for one whose going ahead waits on a review card. */
  screen?: ScreenShown;
};

const reviewOverlay = cn(overlay, "z-alert", aboveDock);
const reviewPanel = cn(
  sheetPanel,
  sheetKeyboard,
  aboveDock,
  sheetHandle,
  aboveDockFootPadding,
  "z-alert border-t border-border/60 bg-popover px-6 pt-7.5 pb-[max(--spacing(11),var(--alpha-safe-bottom))] text-popover-foreground shadow-lift before:bg-muted-foreground/45 in-data-[alpha-covered]:pt-6 in-data-[alpha-covered]:pb-5 in-data-[alpha-native-keyboard=true]:pt-6 in-data-[alpha-native-keyboard=true]:pb-5 dark:border-border dark:shadow-lift-dark",
);

/** The Browser's bottom-sheet review before an operation on the phone's browsing data: its details, then Cancel, focused first, and the operation. */
export function BrowserReview({ open, title, children, confirmLabel, cancelLabel = "Cancel", destructive = false, onConfirm, onCancel, screen = "reviewed" }: BrowserReviewProps) {
  const container = usePortalContainer();
  const layerRef = useLayerRef("DialogLayer");
  return (
    <AlertDialogPrimitive.Root open={open} onOpenChange={(next) => { if (!next) onCancel(); }}>
      <AlertDialogPrimitive.Portal container={container}>
        <AlertDialogPrimitive.Overlay className={reviewOverlay} />
        <AlertDialogPrimitive.Content ref={layerRef} data-alpha-sheet="" data-story='spec/app/shell/gestures.md, "Story: Put a sheet away with a finger"' data-quint="sheetRelease" {...screenMark(screen)} {...(children ? {} : { "aria-describedby": undefined })} className={reviewPanel}>
          <section aria-label="Operation details" className="min-h-0 flex-1 overflow-y-auto overscroll-contain wrap-anywhere">
            <AlertDialogPrimitive.Title className={surfaceTitle}>{title}</AlertDialogPrimitive.Title>
            {children ? (
              <AlertDialogPrimitive.Description asChild>
                <div className="mt-2 text-base leading-normal whitespace-pre-wrap text-muted-foreground">{children}</div>
              </AlertDialogPrimitive.Description>
            ) : null}
          </section>
          <footer className="mt-6 flex shrink-0 gap-2.5 *:h-13 *:flex-1">
            <AlertDialogPrimitive.Cancel asChild>
              <Button variant="secondary" data-consequence="none">{cancelLabel}</Button>
            </AlertDialogPrimitive.Cancel>
            <Button
              className={destructive ? "bg-foreground text-background hover:bg-foreground/90 active:bg-foreground/80" : undefined}
              consequence={destructive ? "destructive" : "outward"}
              onClick={onConfirm}
            >
              {confirmLabel}
            </Button>
          </footer>
        </AlertDialogPrimitive.Content>
      </AlertDialogPrimitive.Portal>
    </AlertDialogPrimitive.Root>
  );
}
