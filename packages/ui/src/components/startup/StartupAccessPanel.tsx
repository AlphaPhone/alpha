import { type ComponentProps, useRef } from "react";
import { Button } from "../Button.tsx";
import { Dialog, DialogContent, DialogTitle } from "../Dialog.tsx";
import { StartupAccessRow, type StartupAccessRowProps } from "./StartupAccessRow.tsx";
import type { StartupAccess, StartupAccessNotice } from "./vocabulary.ts";

export type StartupAccessRowState = Pick<StartupAccessRowProps, "access" | "word" | "action" | "busy"> & {
  /** Whether an earlier row can be tapped to reopen it for review during the walkthrough. */
  reviewable?: boolean;
};

export type StartupAccessPanelProps = {
  /** Every access this walkthrough offers, in order. */
  rows: StartupAccessRowState[];
  /** The step being asked, or the one access under review; a review of all has none. */
  current?: StartupAccess;
  /** A review from Settings: its rows are looked at, not walked, and it ends with Done. */
  review?: boolean;
  /** How far the walkthrough is: the step being asked, of how many. Left out in a review. */
  place?: { step: number; count: number };
  /** Whether the current permission is confirmed ready. */
  continueReady?: boolean;
  /** Whether the current permission and every remaining step are already satisfied. */
  allReady?: boolean;
  /** Android's Location rationale includes Alpha chat. */
  native?: boolean;
  /** What the last press or answer said. */
  notice?: StartupAccessNotice;
  /** Presses the action of a row; given exactly when the machine allows it. */
  onAct?: (access: StartupAccess) => void;
  /** Reopens an earlier passed row during the walkthrough so the owner can review or change it. */
  onReview?: (access: StartupAccess) => void;
  /** Passes a step that is ready, or says to allow it first; refused while Android is answering. */
  onContinue?: () => void;
  /** Passes a step without allowing it; offered once its state is known or it has stalled. */
  onSkip?: () => void;
  /** Leaves a review. */
  onDone?: () => void;
};

const notices: Record<StartupAccessNotice, string> = {
  AllowFirst: "Allow first",
  StillOff: "Still off",
  NotConfirmed: "Couldn’t confirm",
  NotSaved: "Not saved",
};

const startupPanel = "inset-0 grid max-h-none max-w-none translate-y-0 overflow-y-auto overscroll-contain rounded-none border-0 bg-background pr-[max(--spacing(6),env(safe-area-inset-right))] pl-[max(--spacing(6),env(safe-area-inset-left))] pt-[max(--spacing(8),var(--alpha-safe-top))] pb-[max(--spacing(8),var(--alpha-safe-bottom))] text-foreground shadow-none motion-safe:animate-none [@media(max-height:500px)]:p-5";
export const startupHeading = "mb-5 text-center font-display text-[clamp(40px,7vw,56px)] leading-[1.05] font-light tracking-[-.025em] text-balance outline-none [@media(max-height:500px)]:mb-3 [@media(max-height:500px)]:text-[36px]";
export const startupMainAction = "h-13 w-full rounded-md bg-primary text-base leading-tight font-medium text-primary-foreground hover:bg-primary hover:brightness-[.94] active:bg-primary disabled:opacity-45";

/**
 * What a startup panel gives its dialog: the panel's place on screen, its heading taking focus as it opens, a press
 * outside it ignored, and Escape doing `onEscape`.
 */
export function useStartupPanel(onEscape: () => void) {
  const headingRef = useRef<HTMLHeadingElement>(null);
  const content: ComponentProps<typeof DialogContent> = {
    className: startupPanel,
    "aria-describedby": undefined,
    onOpenAutoFocus: (event) => {
      event.preventDefault();
      headingRef.current?.focus({ preventScroll: true });
    },
    onInteractOutside: (event) => event.preventDefault(),
    onEscapeKeyDown: (event) => {
      event.preventDefault();
      onEscape();
    },
  };
  return { headingRef, content };
}

/**
 * The walkthrough that asks for each access in order, or a review of them from Settings: one list, the step being
 * asked carrying its action, Continue and Skip, or Done. It stands over Home, which is held still beneath it.
 * @model spec/app/startup/access.md
 */
export function StartupAccessPanel({ rows, current, review = false, place, continueReady = true, allReady = false, native, notice, onAct, onReview, onContinue, onSkip, onDone }: StartupAccessPanelProps) {
  const said = notice ? notices[notice] : undefined;
  const activeIndex = !review && current ? rows.findIndex((row) => row.access === current) : -1;
  const { headingRef, content } = useStartupPanel(() => {
    if (review) onDone?.();
  });
  return (
    <Dialog open>
      <DialogContent {...content} data-screen-observe-only="">
        <div className="m-auto flex w-full max-w-90 flex-col">
          <DialogTitle ref={headingRef} tabIndex={-1} className={startupHeading}>Access</DialogTitle>
          {place ? (
            <div className="mb-4 flex flex-col items-center gap-2.5">
              <p role="status" className="text-center text-sm leading-chat font-medium text-muted-foreground tabular-nums">
                {allReady ? "Ready to continue" : `Step ${place.step} of ${place.count}`}
              </p>
              <div aria-hidden data-alpha-access-progress="" className="flex w-full max-w-44 items-center gap-1.5">
                {Array.from({ length: place.count }, (_, index) => {
                  const stepNumber = index + 1;
                  const active = !allReady && stepNumber === place.step;
                  const completed = allReady || stepNumber < place.step;
                  return (
                    <span
                      key={stepNumber}
                      className={
                        active
                          ? "h-1.5 flex-[1.6] rounded-full bg-alpha transition-all"
                          : completed
                            ? allReady ? "h-1.5 flex-1 rounded-full bg-alpha transition-all" : "h-1.5 flex-1 rounded-full bg-alpha/35 transition-all"
                            : "h-1.5 flex-1 rounded-full bg-border transition-all"
                      }
                    />
                  );
                })}
              </div>
            </div>
          ) : null}
          <ol className="flex flex-col">
            {rows.map(({ reviewable, ...row }, index) => (
              <StartupAccessRow
                key={row.access}
                {...row}
                native={native}
                current={row.access === current}
                upcoming={activeIndex >= 0 && index > activeIndex}
                divider={index !== activeIndex - 1 && index < rows.length - 1}
                onAct={onAct && row.action ? () => onAct(row.access) : undefined}
                onReview={onReview && reviewable ? () => onReview(row.access) : undefined}
              />
            ))}
          </ol>
          {said ? <p role={notice === "NotSaved" ? "alert" : "status"} className="mt-5 text-center text-sm">{said}</p> : null}
          <div className="mt-9 flex min-h-27 flex-col items-center gap-2 [@media(max-height:500px)]:mt-5">
            {review ? (
              <Button className={startupMainAction} disabled={!onDone} onClick={onDone}>Done</Button>
            ) : (
              <>
                <Button className={`${startupMainAction} aria-disabled:pointer-events-auto aria-disabled:opacity-45`}
                  aria-disabled={!continueReady || undefined} disabled={!onContinue} onClick={onContinue}>Continue</Button>
                {onSkip && !allReady ? <Button variant="ghost" size="icon" className="w-auto px-4 text-sm font-normal text-muted-foreground" onClick={onSkip}>Skip</Button> : null}
              </>
            )}
          </div>
        </div>
      </DialogContent>
    </Dialog>
  );
}
