import type { ReactNode } from "react";
import * as AlertDialogPrimitive from "@radix-ui/react-alert-dialog";
import { cn, focusRing } from "../../lib/cn.ts";
import { useLayerRef, usePortalContainer } from "../../lib/layers.tsx";
import { pageMark } from "../../lib/pageMark.ts";
import { Spinner } from "../Spinner.tsx";

export type InboxReviewDialogProps = {
  /** Whether the question is being asked; the parent keeps it. */
  open: boolean;
  /** The question, as the dialog's heading and name. */
  title: string;
  /** What the owner is told under the question. */
  children?: ReactNode;
  /** The words on the button that backs out. */
  noLabel?: string;
  /** The words on the button that goes ahead. */
  yesLabel?: string;
  /** Going ahead deletes, discards or moves to Trash rather than changing what is kept. */
  destructive?: boolean;
  /** Goes ahead; left out, only backing out is offered. */
  onYes?: () => void;
  /** The work `onYes` started is in flight: nothing presses until it ends. */
  busy?: boolean;
  /** Backs out: the No button and Escape. */
  onNo: () => void;
};

const choice = cn(focusRing, "min-h-11 rounded-lg px-4 py-2.5 disabled:opacity-50");
/** Marks the page while the question is asked, so the resting Ask Alpha dock hides under it (`in-data-[alpha-covers-dock]`). */
const coversDock = pageMark("alpha-covers-dock");

/**
 * A question Inbox asks before it changes mail: a card low on the dimmed page with No and Yes; the resting Ask Alpha
 * dock is hidden while it is asked.
 *
 * @model spec/app/inbox/sending.md
 */
export function InboxReviewDialog({ open, title, children, noLabel = "No", yesLabel = "Yes", destructive = false, onYes, busy = false, onNo }: InboxReviewDialogProps) {
  const defaultContainer = usePortalContainer();
  const layerRef = useLayerRef("DialogLayer");
  return (
    <AlertDialogPrimitive.Root open={open} onOpenChange={(next) => { if (!next && !busy) onNo(); }}>
      <AlertDialogPrimitive.Portal container={defaultContainer}>
        <AlertDialogPrimitive.Overlay ref={coversDock} className="fixed inset-0 z-alert overflow-hidden overscroll-contain bg-foreground/45 in-data-[alpha-portal-root]:absolute dark:bg-background/70" />
        <AlertDialogPrimitive.Content
          ref={layerRef}
          data-screen-asks=""
          {...(children ? {} : { "aria-describedby": undefined })}
          className="fixed inset-x-4 bottom-[max(--spacing(18),calc(var(--alpha-safe-bottom)+--spacing(4)))] z-alert mx-auto max-h-[calc(var(--alpha-viewport-height,100dvh)-5.5rem)] max-w-md overflow-auto overscroll-contain rounded-tile border border-border/60 bg-popover p-5 text-popover-foreground shadow-md outline-none in-data-[alpha-portal-root]:absolute in-data-[alpha-covered]:bottom-4 in-data-[alpha-native-keyboard=true]:bottom-4 dark:border-border"
        >
          <AlertDialogPrimitive.Title className="text-xl leading-tight font-bold">{title}</AlertDialogPrimitive.Title>
          {children ? <AlertDialogPrimitive.Description asChild><div className="mt-3 text-base">{children}</div></AlertDialogPrimitive.Description> : null}
          <div className="mt-4 flex gap-2">
            <AlertDialogPrimitive.Cancel data-consequence="none" disabled={busy} className={cn(choice, "bg-secondary text-secondary-foreground")}>{noLabel}</AlertDialogPrimitive.Cancel>
            {onYes ? <button type="button" data-consequence={destructive ? "destructive" : "outward"} disabled={busy} aria-busy={busy || undefined} onClick={onYes} className={cn(choice, "inline-flex items-center justify-center gap-2 bg-foreground text-background")}>{busy ? <Spinner size="sm" aria-hidden /> : null}{yesLabel}</button> : null}
          </div>
        </AlertDialogPrimitive.Content>
      </AlertDialogPrimitive.Portal>
    </AlertDialogPrimitive.Root>
  );
}
