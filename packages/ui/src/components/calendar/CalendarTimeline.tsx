import { type ComponentProps, memo, type MouseEventHandler, type ReactNode, type RefCallback, useCallback, useState } from "react";
import { cn, focusRing } from "../../lib/cn.ts";
import { dockClearance } from "../../lib/styles.ts";

/** The height of one hour of the timeline, in pixels. */
export const calendarHourHeight = 56;

/** One event drawn on the timeline. */
export interface CalendarBlock {
  key: string | number;
  title: string;
  /** Under the title on a block an hour or longer: where it is, or that it is a video call. */
  sub?: string;
  /** The start, such as "9:30", shown at the end where the block is wide enough. */
  time: string;
  /** Read aloud for the block, such as "Standup, 9:30". */
  label: string;
  /** Start and length in hours from the day's midnight. */
  start: number;
  length: number;
  /** Which of `lanes` side-by-side lanes the block is in, where events overlap. */
  lane: number;
  lanes: number;
  /** `plain` on the quiet fill with its calendar's stripe; `invite` dashed, waiting for an answer. */
  tone?: "plain" | "invite";
  /** The stripe of the block's calendar. */
  stripe?: "primary" | "foreground";
  /** Opens the event; left out where it cannot be opened now. */
  onOpen?: () => void;
  /** Binds the event's own button to the screen action it offers. */
  screen?: {
    label: string;
    destination: string;
    bind: RefCallback<HTMLButtonElement>;
    press: MouseEventHandler<HTMLButtonElement>;
  };
}

/** A block's place and size in a day `first` hour on, as inline geometry. */
function placed(block: CalendarBlock, first: number) {
  const height = Math.max(24, block.length * calendarHourHeight - 4);
  return { top: (block.start - first) * calendarHourHeight + 8, height, short: height < 40 };
}

export type CalendarEventBlockProps = Omit<ComponentProps<"button">, "children"> & {
  block: CalendarBlock;
  /** The first hour of the day the block is drawn in. */
  first: number;
  /** Whether the start time fits at the block's end. */
  showTime?: boolean;
};

/** One event on the timeline: its calendar's stripe, title, place, and start time. */
export function CalendarEventBlock({ block, first, showTime = true, className, style, ...props }: CalendarEventBlockProps) {
  const { top, height, short } = placed(block, first);
  const invite = block.tone === "invite";
  const detail = !short && block.length >= 1 ? block.sub : undefined;
  const label = [block.title, detail, showTime ? block.time : undefined].filter(Boolean).join(", ");
  const description = !showTime || block.label !== `${block.title}, ${block.time}` ? block.label : undefined;
  return (
    <button type="button" aria-label={label} aria-description={description} disabled={!block.onOpen}
      ref={block.screen?.bind} onClick={block.screen?.press ?? block.onOpen} style={{ top, height, ...style }}
      data-screen-label={block.screen?.label} data-alpha-suite-control={block.screen?.destination}
      data-screen-press-receipt={block.screen ? "" : undefined} data-screen-fully-visible={block.screen ? "" : undefined}
      data-screen-withheld={block.screen ? undefined : ""}
      className={cn(focusRing, "absolute box-border flex items-center gap-2 rounded-md pr-3 pl-4 text-left focus-visible:-outline-offset-focus disabled:cursor-default",
        short ? "py-0 before:absolute before:inset-x-0 before:top-1/2 before:min-h-11 before:-translate-y-1/2" : "py-2", invite ? "border-[1.5px] border-dashed border-muted-foreground bg-background" : "bg-secondary", className)} {...props}>
      <span aria-hidden className={cn("absolute top-1.5 bottom-1.5 left-1.5 w-0.75 rounded-full", invite || !block.stripe ? "bg-transparent" : block.stripe === "primary" ? "bg-primary" : "bg-foreground")} />
      <span data-screen-withheld="" className="flex min-h-0 min-w-0 grow flex-col flex-wrap justify-center self-stretch overflow-hidden">
        <span className="w-full shrink-0 truncate text-sm leading-plain font-semibold">{block.title}</span>
        {detail ? <>{" "}<span className="mt-0.75 w-full shrink-0 truncate text-xs leading-plain opacity-85">{detail}</span></> : null}
      </span>{" "}
      {showTime ? <span data-screen-withheld="" className="text-xs leading-plain whitespace-nowrap opacity-75">{block.time}</span> : null}
    </button>
  );
}

export type CalendarTimelineProps = Omit<ComponentProps<"div">, "children"> & {
  /** The first and last hour drawn, each with its label, such as "7 AM". */
  hours: ReadonlyArray<{ hour: number; label: string; screen?: Pick<NonNullable<CalendarBlock["screen"]>, "bind" | "press"> }>;
  /** The day's timed events, each in its lane. */
  blocks?: ReadonlyArray<CalendarBlock>;
  /** The time now in hours from midnight, drawn as a line where the day shown is today. */
  now?: number;
  /** What the day shows where nothing is on it. */
  empty?: ReactNode;
  /** Several days side by side instead of `blocks`. */
  columns?: ReactNode;
  /** Called when an empty hour slot is tapped, e.g. to open New Event pre-filled at that hour. */
  onSlotSelect?: (hour: number) => void;
};

/** The timeline's edge fade: 12px at the top over its first 24px of scroll, and 12px at the bottom until its last 24px, eased in and out. */
function fadeOf(el: HTMLElement): { top: number; bottom: number } {
  const room = el.scrollHeight - el.clientHeight;
  if (room <= 0) return { top: 0, bottom: 0 };
  const run = Math.min(24, room);
  const eased = (x: number) => { const t = Math.min(1, Math.max(0, x)); return t * t * (3 - 2 * t); };
  return { top: 12 * eased(el.scrollTop / run), bottom: 12 * (1 - eased((el.scrollTop - room + run) / run)) };
}

const noBlocks: ReadonlyArray<CalendarBlock> = [];

/** The hours, the empty note, the blocks, the columns and the line at the time now: drawn again only when one of them changes, never for the edge fade. */
function TimelineDay({ hours, blocks, now, empty, columns, onSlotSelect }: Pick<CalendarTimelineProps, "hours" | "now" | "empty" | "columns" | "onSlotSelect"> & { readonly blocks: ReadonlyArray<CalendarBlock> }) {
  const first = hours[0]?.hour ?? 7;
  const last = hours.at(-1)?.hour ?? 23;
  const height = (last - first) * calendarHourHeight + 16;
  return (
    <div className="relative" style={{ height }}>
      {hours.map(({ hour, label, screen }) => (
        <div key={hour}>
          <div aria-hidden className="absolute right-4 left-15 h-px bg-border opacity-70" style={{ top: (hour - first) * calendarHourHeight + 8 }} />
          <div className="absolute left-0 w-12.5 text-right text-2xs leading-plain text-muted-foreground" style={{ top: (hour - first) * calendarHourHeight }}>{label}</div>
          {onSlotSelect && !columns ? (
            <button type="button" aria-label={`New event at ${label}`} data-screen-withheld={screen ? undefined : ""}
              data-story='spec/app/calendar/editor.md, "Story: Write an event"' data-quint="newEvent"
              data-screen-press-receipt={screen ? "" : undefined} data-screen-fully-visible={screen ? "" : undefined}
              ref={screen?.bind} onClick={screen?.press ?? (() => onSlotSelect(hour))}
              style={{ top: (hour - first) * calendarHourHeight + 8, height: calendarHourHeight }}
              className={cn(focusRing, "absolute right-4 left-15 rounded-sm bg-transparent active:bg-accent/40 focus-visible:-outline-offset-focus")} />
          ) : null}
        </div>
      ))}
      {empty ? (
        <div className="pointer-events-none absolute top-30 right-4 left-15 flex flex-col items-center gap-1.5 text-center text-sm leading-plain text-muted-foreground *:pointer-events-auto">{empty}</div>
      ) : null}
      {blocks.map((block) => {
        const lanes = Math.max(1, block.lanes);
        return (
          <CalendarEventBlock key={block.key} block={block} first={first} showTime={lanes <= 2} data-alpha-suite-row=""
            style={{ left: `calc(60px + ${block.lane} * (100% - 76px) / ${lanes})`, width: `calc((100% - 76px) / ${lanes} - 4px)` }} />
        );
      })}
      {columns}
      {now === undefined || now < first || now > last ? null : (
        <div aria-hidden className="pointer-events-none absolute right-4 left-13.5 h-0.5 bg-primary" style={{ top: (now - first) * calendarHourHeight + 8 }}>
          <span className="absolute -top-1 -left-1 size-2.5 rounded-full bg-primary" />
        </div>
      )}
    </div>
  );
}

const Day = memo(TimelineDay);

/** A day's hours, from the first to the last, with each timed event in its place and the time now. */
export function CalendarTimeline({ hours, blocks = noBlocks, now, empty, columns, onSlotSelect, className, style, onScroll, ...props }: CalendarTimelineProps) {
  const [fade, setFade] = useState({ top: 0, bottom: 0 });
  const refade = useCallback((el: HTMLElement) => {
    const next = fadeOf(el);
    setFade((was) => (was.top === next.top && was.bottom === next.bottom ? was : next));
  }, []);
  const scroller = useCallback((el: HTMLElement | null) => {
    if (!el) return;
    refade(el);
    if (typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(() => refade(el));
    observer.observe(el);
    if (el.firstElementChild) observer.observe(el.firstElementChild);
    return () => observer.disconnect();
  }, [refade]);
  const mask = `linear-gradient(to bottom, transparent 0, black ${fade.top}px, black calc(100% - ${fade.bottom}px), transparent 100%)`;
  return (
    <div ref={scroller} role="region" aria-label="Calendar timeline" tabIndex={0} onScroll={(event) => { refade(event.currentTarget); onScroll?.(event); }}
      style={{ maskImage: mask, WebkitMaskImage: mask, maskRepeat: "no-repeat", WebkitMaskRepeat: "no-repeat", ...style }}
      className={cn(focusRing, dockClearance, "grow touch-pan-y overflow-y-auto border-t border-border pt-2 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden", className)} {...props}>
      <Day hours={hours} blocks={blocks} now={now} empty={empty} columns={columns} onSlotSelect={onSlotSelect} />
    </div>
  );
}
