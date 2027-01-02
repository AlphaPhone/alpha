import type { ReactElement, ReactNode, Ref } from "react";
import * as AlertDialogPrimitive from "@radix-ui/react-alert-dialog";
import { cn } from "../lib/cn.ts";
import { useLayerRef, usePortalContainer } from "../lib/layers.tsx";
import { type ScreenShown, screenMark } from "../lib/screen.ts";
import { aboveDock, overlay, sheetHandle, sheetKeyboard, sheetPanel, surfaceTitle } from "../lib/styles.ts";
import { Button } from "./Button.tsx";

type ScreenReview = {
  readonly layer: string;
  readonly title: string;
} & ({
  readonly ref: Ref<HTMLDivElement>;
  readonly cancel: { readonly layer: string; readonly ref: Ref<HTMLButtonElement> };
  readonly confirm?: Ref<HTMLButtonElement>;
} | { readonly ref?: never; readonly cancel?: never; readonly confirm?: never });

type NoConfirmLink = { readonly "data-story"?: never; readonly "data-quint"?: never };

type GoingAhead =
  | ({
    /** The words on the button that goes ahead. */
    confirmLabel: string | ReactElement;
    /** Called by the button that goes ahead; the parent then closes the dialog, at once or when the work is done. */
    onConfirm: () => void;
  } & (NoConfirmLink | { readonly "data-story": string; readonly "data-quint": string }))
  | (NoConfirmLink & {
    /** Left out where nothing can be gone ahead with, as when what was asked about changed: only the button that backs out shows. */
    confirmLabel?: undefined;
    onConfirm?: undefined;
  });

export type ConfirmDialogProps = GoingAhead & {
  /** Whether the question is being asked; the parent keeps it. */
  open: boolean;
  /** The question, as the dialog's heading. */
  title: string;
  /** What going ahead does, where the title leaves it open. */
  children?: ReactNode;
  /** The words on the button that backs out. */
  cancelLabel?: string | ReactElement;
  /** Marks going ahead as something that cannot be taken back. */
  destructive?: boolean;
  /** While the work `onConfirm` started is in flight: the confirm button spins, and nothing backs out or presses it again. */
  loading?: boolean;
  /** Called by the cancel button and Escape; a press outside does not back out. */
  onCancel: () => void;
  /** An enclosing container for the dialog's portal. */
  container?: HTMLElement;
} & ({
  /** Marks the dialog as the owner's review of what the agent proposed, which the agent is never shown and never presses. */
  withheld?: boolean;
  /** How the agent's screen description takes the dialog: `asks` for a question about something of the owner's, `withheld` for the owner's review of what the agent proposed or may read, and `reviewed`, the default, for one whose going ahead waits on a review card. */
  screen?: ScreenShown;
  screenReview?: never;
} | {
  withheld?: never;
  screen?: never;
  /** Offers a fixed public title and only the controls bound to this review. */
  screenReview: ScreenReview;
});

const confirmOverlay = cn(overlay, "z-alert", aboveDock);
const confirmPanel = cn(sheetPanel, sheetKeyboard, aboveDock, sheetHandle, "z-alert overflow-y-auto border-t border-border/60 bg-popover px-6 pt-7.5 pb-[max(--spacing(11),var(--alpha-safe-bottom))] text-popover-foreground before:bg-muted-foreground/45 in-data-[alpha-covered]:pt-6 in-data-[alpha-covered]:pb-5 in-data-[alpha-native-keyboard=true]:pt-6 in-data-[alpha-native-keyboard=true]:pb-5 dark:border-border");

/** A question asked before something that matters is done, as an alert dialog in a bottom sheet: one button goes ahead, the other, focused first, backs out. */
export function ConfirmDialog({
  open, title, children, confirmLabel, cancelLabel = "Cancel", destructive = false, loading = false,
  onConfirm, onCancel, container, withheld, screen = "reviewed", screenReview, "data-story": story, "data-quint": action,
}: ConfirmDialogProps) {
  const defaultContainer = usePortalContainer();
  const layerRef = useLayerRef("DialogLayer", screenReview?.ref);
  const privateReview = screenReview ? "" : undefined;
  const titleOnly = screenReview?.cancel ? undefined : privateReview;
  const reviewedConfirm = screenReview?.confirm;
  const confirmLink = { "data-story": story, "data-quint": action };
  return (
    <AlertDialogPrimitive.Root open={open} onOpenChange={(next) => { if (!next && !loading) onCancel(); }}>
      <AlertDialogPrimitive.Portal container={container ?? defaultContainer}>
        <AlertDialogPrimitive.Overlay className={confirmOverlay} />
        <AlertDialogPrimitive.Content ref={layerRef} data-alpha-sheet="" data-story='spec/app/shell/gestures.md, "Story: Put a sheet away with a finger"' data-quint="sheetRelease" data-alpha-sheet-busy={loading || undefined} className={confirmPanel} {...(screenReview ? {} : screenMark(withheld ? "withheld" : screen))}
          aria-label={screenReview?.title} data-alpha-suite-layer={screenReview?.layer} data-alpha-suite-describe={titleOnly}
          {...(children ? {} : { "aria-describedby": undefined })}>
          <AlertDialogPrimitive.Title className={surfaceTitle} data-screen-withheld={privateReview}>{title}</AlertDialogPrimitive.Title>
          {children ? <AlertDialogPrimitive.Description asChild><div data-screen-withheld={privateReview} className="mt-1.5 text-sm text-muted-foreground wrap-anywhere">{children}</div></AlertDialogPrimitive.Description> : null}
          <div className="mt-6 flex gap-2.5 *:h-13 *:flex-1">
            <AlertDialogPrimitive.Cancel asChild>
              <Button variant="secondary" data-consequence="none" disabled={loading} data-screen-withheld={titleOnly}
                data-alpha-suite-control={screenReview?.cancel?.layer} ref={screenReview?.cancel?.ref}>{cancelLabel}</Button>
            </AlertDialogPrimitive.Cancel>
            {confirmLabel === undefined ? null : (
              <Button {...confirmLink} data-screen-withheld={reviewedConfirm ? undefined : privateReview} data-screen-observe-only={reviewedConfirm ? "" : undefined}
                data-alpha-suite-control={reviewedConfirm ? "" : undefined} ref={reviewedConfirm}
                className={destructive ? "bg-foreground text-background hover:bg-foreground/90 active:bg-foreground/80" : undefined}
                consequence={destructive ? "destructive" : "outward"} loading={loading} onClick={onConfirm}>{confirmLabel}</Button>
            )}
          </div>
        </AlertDialogPrimitive.Content>
      </AlertDialogPrimitive.Portal>
    </AlertDialogPrimitive.Root>
  );
}
