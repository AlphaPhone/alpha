import { type ComponentProps, type RefCallback, useRef } from "react";
import { cn, focusRing } from "../../lib/cn.ts";

/** One day of the week strip. */
export interface CalendarStripDay {
  /** A stable key: the day's number of days since 1970. */
  key: number;
  /** The weekday's initial, over the date. */
  letter: string;
  /** The date of the month. */
  date: number;
  /** Read aloud for the day, such as "Tuesday, November 24". */
  label: string;
  /** The day is today: a crisp primary ring when another day is selected. */
  today?: boolean;
  /** The day is the one shown: a solid primary fill. */
  selected?: boolean;
  /** Something is on the day: a dot under the date. */
  busy?: boolean;
  /** Shows the day; left out, the day cannot be chosen now. */
  onPick?: () => void;
  /** The full date for Ask Alpha and its press when choosing this day is available. */
  thin?: { readonly label: string; readonly press?: { readonly layer: string; readonly ref: RefCallback<HTMLButtonElement> } };
}

export type CalendarWeekStripProps = Omit<ComponentProps<"nav">, "children"> & {
  /** The seven days, Monday first. */
  days: ReadonlyArray<CalendarStripDay>;
  /** Jumps to the previous week on horizontal swipe right. */
  onPreviousWeek?: () => void;
  /** Jumps to the next week on horizontal swipe left. */
  onNextWeek?: () => void;
};

const swipeThresholdPx = 48;

/** Calendar's week strip: a weekday initial, the date in a circle, and a dot where something is on. */
export function CalendarWeekStrip({
  days, onPreviousWeek, onNextWeek, className, onPointerDown, onPointerUp, onPointerCancel, onClickCapture, ...props
}: CalendarWeekStripProps) {
  const dragRef = useRef<{ x: number; y: number; id: number } | null>(null);
  const swipedRef = useRef(false);
  return (
    <nav aria-label="Week" data-alpha-calendar-week=""
      className={cn("grid shrink-0 touch-pan-y grid-cols-7 px-3 pt-1 pb-2", className)}
      onPointerDown={(event) => {
        onPointerDown?.(event);
        swipedRef.current = false;
        if (!onPreviousWeek && !onNextWeek) return;
        if (event.pointerType === "mouse" && event.button !== 0) return;
        dragRef.current = { x: event.clientX, y: event.clientY, id: event.pointerId };
      }}
      onPointerUp={(event) => {
        onPointerUp?.(event);
        const start = dragRef.current;
        if (!start || start.id !== event.pointerId) return;
        dragRef.current = null;
        const dx = event.clientX - start.x;
        const dy = event.clientY - start.y;
        if (Math.abs(dx) >= swipeThresholdPx && Math.abs(dx) > Math.abs(dy) * 1.5) {
          swipedRef.current = true;
          if (dx < 0) onNextWeek?.();
          else onPreviousWeek?.();
        }
      }}
      onPointerCancel={(event) => {
        onPointerCancel?.(event);
        dragRef.current = null;
      }}
      onClickCapture={(event) => {
        onClickCapture?.(event);
        if (swipedRef.current) {
          swipedRef.current = false;
          event.preventDefault();
          event.stopPropagation();
        }
      }}
      {...props}>
      {days.map((day) => (
        <button key={day.key} type="button" aria-label={`${day.letter} ${day.date}`} aria-description={day.label} aria-current={day.selected ? "date" : undefined} disabled={!day.onPick} onClick={day.onPick}
          ref={day.thin?.press?.ref} data-screen-label={day.thin?.label} data-alpha-suite-control={day.thin?.press?.layer}
          className={cn(focusRing, "flex min-w-0 flex-col items-center gap-1.25 rounded-lg py-1 disabled:cursor-default")}>
          <span className="text-2xs leading-tight font-medium text-muted-foreground">{day.letter}</span>{" "}
          <span className={cn("flex size-10 items-center justify-center rounded-full text-base leading-plain font-semibold",
            day.selected ? "bg-primary text-primary-foreground" : day.today && "ring-2 ring-primary ring-inset text-primary")}>{day.date}</span>
          <span aria-hidden className={cn("size-1 rounded-full", day.busy ? (day.selected || day.today ? "bg-primary" : "bg-muted-foreground") : "bg-transparent")} />
        </button>
      ))}
    </nav>
  );
}
