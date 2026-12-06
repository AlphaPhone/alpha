// spec/app/calendar/sharing.md, "Story: Choose the calendars and see the answer before it is shared"; spec/app/calendar/sharing.md, "Nothing is ticked at first, and Check is offered for one to sixteen ticked calendars"; spec/app/calendar/sharing.md, "The sheet offers the phone's calendars with none ticked, reads only the ticked ones, and shares only a free or busy answer it showed"
import { Button, Checkbox, Sheet, SheetContent, StatusDot } from "@repo/ui";
import { Effect, type Layer, type ManagedRuntime } from "effect";
import { Calendar } from "lucide-react";
import type { Machine } from "../../gen/app__calendar__sharing.effect.vibe";
import { maxChosen } from "../../gen/app__calendar__sharing.ts";
import { useMachine } from "../../gen/app__calendar__sharing.react.ts";
import type { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { area, type Resident, type Shown } from "../runtime/ui.tsx";
import { CheckedCalendars, checkTime, checking, type Offered } from "./availability.vibe";

export interface AvailabilityReviewProps {
  /** Provides the availability sheet's machine, Shell for Ask Alpha placement, and what it shows. */
  runtime: ManagedRuntime.ManagedRuntime<Machine | ShellMachine | CheckedCalendars, unknown>;
  /** Renders inline inside Ask Alpha when Ask Alpha is open; falls back to a bottom sheet overlay otherwise. */
  placement?: "inline" | "overlay";
  /** True when Ask Alpha has mounted the inline availability slot so the overlay yields while Ask Alpha is open. */
  inlineAvailable?: boolean;
}

function formatRange(start: string, end: string, timeZone: string): string {
  const from = new Date(start);
  const to = new Date(end);
  const dayKey = new Intl.DateTimeFormat("en-CA", { timeZone, year: "numeric", month: "2-digit", day: "2-digit" });
  if (dayKey.format(from) === dayKey.format(to)) {
    const date = new Intl.DateTimeFormat("en-US", { timeZone, month: "short", day: "numeric", year: "numeric" }).format(from);
    const startTime = new Intl.DateTimeFormat("en-US", { timeZone, hour: "numeric", minute: "2-digit" }).format(from);
    const endTime = new Intl.DateTimeFormat("en-US", { timeZone, hour: "numeric", minute: "2-digit", timeZoneName: "short" }).format(to);
    return `${date} · ${startTime} to ${endTime}`;
  }
  return `${checkTime(start, timeZone)} to ${checkTime(end, timeZone)}`;
}
const named = (one: Offered) => `${one.name} · ${one.account}`;
const compactSource = (one: Offered) => (one.account === "On this phone" ? one.name : `${one.name} (${one.account})`);

/**
 * The phone's own review of an availability check: inline inside Ask Alpha when Ask Alpha is open,
 * or as a bottom sheet fallback when Ask Alpha is closed. Closing it at any step shares nothing.
 * @model spec/app/calendar/sharing.md
 */
export function AvailabilityReview({ runtime, placement = "overlay", inlineAvailable = false }: AvailabilityReviewProps) {
  const { state, can, send } = useMachine(runtime);
  const assistant = useShell(runtime).state?.assistant;
  const openInChat = assistant === "Sheet" || assistant === "Full";
  const hiddenByPlacement = placement === "inline" ? !openInChat : inlineAvailable && openInChat;
  if (hiddenByPlacement || !state || (state.checking !== "Choosing" && state.checking !== "Answered")) return null;
  const shown = runtime.runSync(Effect.flatMap(CheckedCalendars, (checked) => checked.get()));
  const { operation, result } = shown;
  if (operation === undefined || (state.checking === "Answered" && result === undefined)) return null;
  const close = { type: "close" } as const;
  const dismiss = (open: boolean) => { if (!open && can(close)) void send(close); };
  const btnSize = placement === "inline" ? "sm" : undefined;
  const actions = (label: string, event: { readonly type: "check" | "share" }, ariaLabel?: string) => (
    <>
      <Button
        variant="secondary"
        size={btnSize}
        className={placement === "inline" ? "bg-accent hover:bg-accent/80" : undefined}
        onClick={() => void send(close)}
      >
        Cancel
      </Button>
      <Button size={btnSize} aria-label={ariaLabel} disabled={!can(event)} onClick={() => void send(event)}>{label}</Button>
    </>
  );
  if (state.checking === "Choosing") {
    const count = state.ticked.length;
    const range = formatRange(operation.start, operation.end, operation.timeZone);
    const pickerBody = (
      <div className="flex flex-col gap-2">
        <fieldset
          aria-label="On phone"
          className={placement === "inline" ? "flex flex-col gap-0.5 rounded-sm bg-background px-3 py-1.5 ring-1 ring-border ring-inset" : "flex flex-col gap-1"}
        >
          <legend className={placement === "inline" ? "sr-only" : "mb-1 text-sm font-semibold"}>On phone</legend>
          {shown.offered.map((one) => {
            const tick = { type: "tick", calendar: one.id } as const;
            return (
              <label key={one.id} className="flex min-h-10 items-center gap-3 rounded-action px-1">
                <Checkbox aria-label={named(one)} checked={state.ticked.includes(one.id)} disabled={!can(tick)} onCheckedChange={() => void send(tick)} />
                <span className="min-w-0 text-sm wrap-anywhere">{named(one)}</span>
              </label>
            );
          })}
        </fieldset>
        <p role="status" className="m-0 text-xs text-muted-foreground">
          {count > maxChosen ? `Max ${maxChosen}` : count === 0 ? "Pick a calendar" : `${count} chosen`}
        </p>
      </div>
    );
    if (placement === "inline") {
      return (
        <section
          role="region"
          aria-label="Calendars"
          data-screen-withheld=""
          data-alpha-availability-review="choosing"
          className="overflow-hidden rounded-tile bg-secondary text-foreground"
        >
          <div className="px-4 pt-3.5 pb-3 text-left">
            <div className="flex items-center gap-2">
              <Calendar aria-hidden className="size-4 shrink-0 text-alpha" />
              <div className="text-sm font-semibold">Check availability</div>
            </div>
            <small className="mt-1 block text-meta text-muted-foreground tabular-nums">{range}</small>
            <div className="mt-2">{pickerBody}</div>
          </div>
          <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
            {actions("Check", { type: "check" })}
          </div>
        </section>
      );
    }
    return (
      <Sheet open onOpenChange={dismiss}>
        <SheetContent
          title="Check availability"
          description={<span className="tabular-nums">{range}</span>}
          actions={actions("Check", { type: "check" })}
          aria-label="Calendars"
          data-screen-withheld=""
        >
          <div className="flex flex-col gap-2.5">
            <p className="text-sm text-muted-foreground">Only ticked calendars are read</p>
            {pickerBody}
          </div>
        </SheetContent>
      </Sheet>
    );
  }
  if (result === undefined) return null;
  const free = result.status === "free";
  const sameAsWindow = result.busy.length === 1
    && result.busy[0]?.start === result.window.start
    && result.busy[0]?.end === result.window.end
    && !result.busy[0]?.allDay
    && !result.busy[0]?.tentative;
  const sources = shown.chosen.map(compactSource).join(", ");
  const windowLabel = formatRange(result.window.start, result.window.end, result.window.timeZone);
  const summaryDetails = (
    <div className="flex flex-col gap-2">
      {result.busy.length > 0 && !sameAsWindow && (
        <ul className="m-0 flex list-none flex-col gap-1 p-0 text-sm tabular-nums">
          {result.busy.map((slot) => (
            <li key={`${slot.start} ${slot.end}`}>{formatRange(slot.start, slot.end, result.window.timeZone)}{slot.allDay ? " · all day" : ""}{slot.tentative ? " · tentative" : ""}</li>
          ))}
        </ul>
      )}
      <p className="m-0 text-xs text-muted-foreground wrap-anywhere">{sources ? `${sources} · ` : ""}Shares times only</p>
    </div>
  );
  if (placement === "inline") {
    return (
      <section
        role="region"
        aria-label="Share availability"
        data-screen-withheld=""
        data-alpha-availability-review="answered"
        className="overflow-hidden rounded-tile bg-secondary text-foreground"
      >
        <div className="px-4 pt-3.5 pb-3 text-left">
          <div className="flex items-center gap-2">
            <Calendar aria-hidden className="size-4 shrink-0 text-alpha" />
            <StatusDot status={free ? "ok" : "error"} label={free ? "Free" : "Busy"} />
            <div className="text-sm font-semibold">{free ? "Free" : "Busy"}</div>
          </div>
          <div className="mt-2 flex flex-col gap-1.5 rounded-sm bg-background px-3 py-2.5 ring-1 ring-border ring-inset">
            <div className="text-sm font-medium text-foreground tabular-nums">{windowLabel}</div>
            {summaryDetails}
          </div>
        </div>
        <div className="flex items-center justify-end gap-2 border-t border-border/60 px-4 py-2.5">
          {actions("Share", { type: "share" }, "Share with agent")}
        </div>
      </section>
    );
  }
  return (
    <Sheet open onOpenChange={dismiss}>
      <SheetContent
        title={free ? "Free" : "Busy"}
        description={
          <span className="inline-flex items-center gap-2 tabular-nums">
            <StatusDot status={free ? "ok" : "error"} label={free ? "Free" : "Busy"} />
            {windowLabel}
          </span>
        }
        actions={actions("Share", { type: "share" }, "Share with agent")}
        aria-label="Share availability"
        data-screen-withheld=""
      >
        {summaryDetails}
      </SheetContent>
    </Sheet>
  );
}

function AvailabilityOverlay({ runtime, alpha }: Shown<Layer.Success<typeof checking> | Resident>) {
  return <AvailabilityReview runtime={runtime} placement="overlay" inlineAvailable={alpha.slot("assistant/availability") !== undefined} />;
}

/** The availability sheet over every view (areas.ts), on a runtime of its own: its machine and what it shows, and none of Calendar's, which a check from Home never starts. */
export default area(checking, AvailabilityOverlay);
