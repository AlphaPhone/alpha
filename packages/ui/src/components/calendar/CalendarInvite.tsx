import type { ComponentProps } from "react";
import { Check, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import type { CalendarBlock } from "./CalendarTimeline.tsx";

export type CalendarInviteProps = Omit<ComponentProps<"div">, "title"> & {
  /** Who invited the owner, as initials. */
  initials: string;
  /** What the event is. */
  title: string;
  /** When it is, such as "Fri, Nov 27 · 7:00 PM". */
  when: string;
  /** Opens the event. */
  onOpen?: () => void;
  /** Opens the same title by position without sharing the invitation. */
  screen?: CalendarBlock["screen"];
  /** Declines; left out where the invitation cannot be declined now. */
  onDecline?: () => void;
  /** Answers Going; left out where the invitation cannot be answered now. */
  onAccept?: () => void;
};

/** An invitation waiting for the owner's answer, over the day: who sent it, the event, and decline or accept. */
export function CalendarInvite({ initials, title, when, onOpen, screen, onDecline, onAccept, className, ...props }: CalendarInviteProps) {
  return (
    <div data-alpha-suite-row="" data-screen-fully-visible={screen ? "" : undefined}
      className={cn("flex items-center gap-1 rounded-chip border border-dashed border-border py-1.5 pr-1.5 pl-2", className)} {...props}>
      <button type="button" aria-label={`Invite: ${initials}, ${title}, ${when}`} disabled={!onOpen}
        data-story='spec/app/calendar/index.md, "Story: Look at an event"' data-quint="openInvitation"
        ref={screen?.bind} onClick={screen?.press ?? onOpen} data-screen-label={screen?.label} data-alpha-suite-control={screen?.destination}
        data-screen-press-receipt={screen ? "" : undefined} data-screen-fully-visible={screen ? "" : undefined}
        data-screen-withheld={screen ? undefined : ""} className={cn(focusRing, "flex min-h-11 min-w-0 grow items-center gap-3 rounded-lg text-left")}>
        <span data-screen-withheld="" className="flex size-9 shrink-0 items-center justify-center rounded-full bg-secondary text-xs leading-plain font-bold whitespace-nowrap">{initials}</span>{" "}
        <span data-screen-withheld="" className="min-w-0">
          <span className="block truncate text-subject leading-plain font-semibold">{title}</span>{" "}
          <span className="mt-px block text-fine leading-plain text-muted-foreground">{when}</span>
        </span>
      </button>
      {onDecline ? (
        <button type="button" aria-label="Decline invite" data-screen-withheld="" onClick={onDecline} className={cn(focusRing, "inline-flex size-11 shrink-0 items-center justify-center rounded-full bg-secondary active:bg-accent")}>
          <X aria-hidden className="size-4.5" />
        </button>
      ) : null}
      {onAccept ? (
        <button type="button" aria-label="Accept invite" data-screen-withheld="" onClick={onAccept} className={cn(focusRing, "inline-flex size-11 shrink-0 items-center justify-center rounded-full bg-alpha text-alpha-foreground")}>
          <Check aria-hidden className="size-4.5" />
        </button>
      ) : null}
    </div>
  );
}
