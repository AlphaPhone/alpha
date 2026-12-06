// spec/app/browser/reading.md, "Story: Review an excerpt to ask about"; spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
import { Button, cn } from "@repo/ui";
import { Volume2 } from "lucide-react";
import { useId, useSyncExternalStore } from "react";
import type { ManagedRuntime } from "effect";
import { type NativeReadingOverlay, PageReading } from "./reading.vibe";

export interface BrowserReadingOverlayViewProps {
  readonly overlay: NativeReadingOverlay | undefined;
  readonly onApprove: () => void;
  readonly onCancel: () => void;
}

/**
 * Alpha bottom sheet for native Browser page-reading reviews and active speech controls.
 * Marked with `data-host-chrome` so `TabInputRouter` routes touches cleanly to Alpha while
 * keeping the underlying tab presented and bound to `AlphaReviewedReading`'s foreground checks.
 */
export function BrowserReadingOverlayView({ overlay, onApprove, onCancel }: BrowserReadingOverlayViewProps) {
  const titleId = useId();
  const descriptionId = useId();

  if (overlay === undefined) return null;

  if (overlay.kind === "speaking") {
    return (
      <div
        role="status"
        aria-live="polite"
        data-host-chrome=""
        data-alpha-browser-reading-sheet="speaking"
        className="fixed inset-x-4 bottom-[max(1rem,var(--alpha-safe-bottom))] z-dialog flex items-center justify-between gap-3 rounded-sheet border border-border/70 bg-popover px-4 py-3 text-popover-foreground shadow-lift dark:border-border dark:shadow-lift-dark"
      >
        <div className="flex min-w-0 items-center gap-2.5">
          <Volume2 aria-hidden className="size-5 shrink-0 text-primary" />
          <span className="truncate text-sm font-medium">
            {overlay.onDevice ? "Reading aloud on this phone" : "Reading aloud with your voice service"}
          </span>
        </div>
        <Button variant="secondary" size="sm" onClick={onCancel}>Stop reading</Button>
      </div>
    );
  }

  const title = overlay.question ? "Ask about this page?" : "Read this page aloud?";
  const confirmLabel = overlay.question ? "Review question" : "Read aloud";
  const detail = overlay.question
    ? `From ${overlay.source}. Review question puts this excerpt in your question. Nothing is sent until you tap Send.`
    : `From ${overlay.source}${overlay.voiceOrigin ? ` via ${overlay.voiceOrigin}` : ""}. Read aloud sends exactly the text below (${overlay.text.length} characters${overlay.truncated ? ", shortened" : ""}).`;

  return (
    <div
      data-host-chrome=""
      data-screen-withheld-view=""
      className="fixed inset-0 z-dialog"
      onKeyDown={(event) => {
        if (event.key === "Escape") {
          event.preventDefault();
          onCancel();
        }
      }}
    >
      <div
        aria-hidden
        data-host-chrome=""
        onClick={onCancel}
        className="fixed inset-0 bg-foreground/45 dark:bg-background/60"
      />
      <div
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        aria-describedby={descriptionId}
        tabIndex={-1}
        data-host-chrome=""
        data-alpha-browser-reading-sheet="review"
        className={cn(
          "fixed inset-x-0 bottom-0 z-dialog flex max-h-[82dvh] flex-col gap-3 rounded-t-sheet border-t border-border/60 bg-popover px-5 pt-7 pb-[max(--spacing(7),var(--alpha-safe-bottom))] text-popover-foreground shadow-lift outline-none",
          "before:absolute before:top-2.5 before:left-1/2 before:h-1 before:w-10 before:-translate-x-1/2 before:rounded-full before:bg-muted-foreground/45",
          "dark:border-border dark:shadow-lift-dark",
        )}
      >
        <div className="flex shrink-0 flex-col gap-1.5">
          <h2 id={titleId} className="text-lg leading-snug font-semibold text-foreground">{title}</h2>
          <p id={descriptionId} className="text-sm leading-relaxed text-muted-foreground">{detail}</p>
        </div>
        <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain rounded-tile border border-border/60 bg-secondary/50 px-3.5 py-3 text-sm leading-relaxed whitespace-pre-wrap select-text text-foreground">
          {overlay.text}
        </div>
        <div className="flex shrink-0 gap-2.5 pt-1 *:h-13 *:flex-1 *:text-md">
          <Button variant="secondary" size="lg" onClick={onCancel}>Cancel</Button>
          <Button size="lg" onClick={onApprove}>{confirmLabel}</Button>
        </div>
      </div>
    </div>
  );
}

/** Bridges native `AlphaBrowser` `readingOverlay` events into Alpha's bottom sheet. */
export function BrowserReadingSheet({ runtime }: { readonly runtime: ManagedRuntime.ManagedRuntime<PageReading, unknown> }) {
  const { overlay: store } = runtime.runSync(PageReading);
  const overlay = useSyncExternalStore(store.subscribe, store.snapshot, store.snapshot);

  return (
    <BrowserReadingOverlayView
      overlay={overlay}
      onApprove={() => store.respond(true)}
      onCancel={() => store.respond(false)}
    />
  );
}
