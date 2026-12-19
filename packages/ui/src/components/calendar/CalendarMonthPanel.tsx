import type { ComponentProps, ReactNode } from "react";
import { ChevronLeft, ChevronRight, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Dialog, DialogClose, DialogContent, DialogTitle } from "../Dialog.tsx";

/** One day of the month grid. */
export interface CalendarMonthDay {
  key: number;
  date: number;
  /** Read aloud, such as "Tuesday November 24". */
  label: string;
  /** Outside the month shown: muted, unless it is today. */
  outside?: boolean;
  today?: boolean;
  selected?: boolean;
  /** Something is on the day. */
  busy?: boolean;
  /** Shows the day; left out where it cannot be chosen now. */
  onPick?: () => void;
}

/** One choice of a select of the panel. */
export interface CalendarMonthChoice { value: number; label: string }

export type CalendarMonthPanelProps = Omit<ComponentProps<"div">, "children"> & {
  /** The month and year shown, and every month and year that can be chosen. */
  month: number;
  year: number;
  months: ReadonlyArray<CalendarMonthChoice>;
  years: ReadonlyArray<CalendarMonthChoice>;
  onMonth: (month: number) => void;
  onYear: (year: number) => void;
  onPrevious: () => void;
  onNext: () => void;
  /** Closes the panel, as a press on the dimmed page behind it does. */
  onClose: () => void;
  /** Returns keyboard focus to the opener once the panel closes. */
  onRestoreFocus?: () => void;
  /** Standalone screen scope after picking a day or closing the chooser. */
  closeLayer?: string;
  /** Standalone screen scope and rendered month expected after each available month step. */
  thinMonthStep?: { readonly layer: string; readonly current: string; readonly previous: string | undefined; readonly next: string | undefined };
  /** The weeks of the month shown, Monday first. */
  days: ReadonlyArray<CalendarMonthDay>;
  /** Compact utility strip above the month grid, such as phone view switcher and quick actions. */
  toolbar?: ReactNode;
  /** Under the grid: the layouts and what else the calendar offers. */
  children?: ReactNode;
  /** Caps the dialog at 560px, centred, on a wide surface. */
  wide?: boolean;
};

/** The month dialog under Calendar's title: choose a month and a year, step through months, and pick a day. */
export function CalendarMonthPanel({ month, year, months, years, onMonth, onYear, onPrevious, onNext, onClose, onRestoreFocus, closeLayer, thinMonthStep, days, toolbar, wide, className, children, ...props }: CalendarMonthPanelProps) {
  const select = cn(focusRing, "min-h-11 min-w-0 rounded-sm border-0 bg-transparent text-lead leading-plain text-foreground");
  const icon = cn(focusRing, "inline-flex size-11 shrink-0 items-center justify-center rounded-full active:bg-accent [&_svg]:size-5.5");
  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogContent withAskAlpha aria-modal="true" aria-describedby={undefined} data-alpha-calendar-month=""
        data-alpha-suite-layer={thinMonthStep?.layer} data-alpha-suite-ready={thinMonthStep?.current}
        onCloseAutoFocus={(event) => {
          event.preventDefault();
          const owner = event.currentTarget instanceof HTMLElement ? event.currentTarget.ownerDocument : document;
          if (owner.activeElement === owner.body) onRestoreFocus?.();
        }}
        className={cn("inset-x-0 top-[calc(var(--alpha-safe-top)+--spacing(11))] bottom-auto max-h-[calc(100%_-_var(--alpha-safe-top)_-_4rem)] gap-0 overflow-hidden px-4 pt-3 pb-5 in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(11))] in-data-[alpha-launcher]:max-h-[calc(100%_-_max(--spacing(11),var(--alpha-safe-top))_-_4rem)]", wide ? "max-w-140" : "max-w-none", className)} {...props}>
        <DialogTitle className="sr-only">Choose calendar date</DialogTitle>
        <div className="min-h-0 overflow-auto overscroll-contain">
          <div className="mb-3 flex items-center gap-1">
            <select aria-label="Calendar month" data-alpha-suite-control={closeLayer === undefined ? undefined : ""} value={month} onChange={(event) => onMonth(Number(event.target.value))} className={cn(select, "flex-1")}>
              {months.map((choice) => <option key={choice.value} value={choice.value}>{choice.label}</option>)}
            </select>
            <select aria-label="Calendar year" data-alpha-suite-control={closeLayer === undefined ? undefined : ""} value={year} onChange={(event) => onYear(Number(event.target.value))} className={cn(select, "w-auto min-w-18.5")}>
              {years.map((choice) => <option key={choice.value} value={choice.value}>{choice.label}</option>)}
            </select>
            <button type="button" aria-label="Previous month" onClick={onPrevious} className={icon}
              data-alpha-suite-control={thinMonthStep?.previous === undefined ? undefined : thinMonthStep.layer} data-alpha-suite-ready={thinMonthStep?.previous}><ChevronLeft aria-hidden /></button>
            <button type="button" aria-label="Next month" onClick={onNext} className={icon}
              data-alpha-suite-control={thinMonthStep?.next === undefined ? undefined : thinMonthStep.layer} data-alpha-suite-ready={thinMonthStep?.next}><ChevronRight aria-hidden /></button>
            <DialogClose className={icon} aria-label="Close month" data-alpha-suite-control={closeLayer}><X aria-hidden /></DialogClose>
          </div>
          {toolbar}
          <div className="grid grid-cols-7 gap-y-0.5">
            {days.map((day) => (
              <button key={day.key} type="button" aria-label={day.label} aria-current={day.selected ? "date" : undefined} disabled={!day.onPick} onClick={day.onPick} data-alpha-suite-control={closeLayer}
                className={cn(focusRing, "flex flex-col items-center gap-0.5 rounded-lg py-0.5 disabled:cursor-default")}>
                <span className={cn("flex size-9.5 items-center justify-center rounded-full text-sm leading-plain font-semibold",
                  day.selected ? "bg-primary text-primary-foreground" : day.today && "ring-2 ring-primary ring-inset text-primary", day.outside && !day.selected && !day.today && "text-muted-foreground")}>{day.date}</span>
                <span aria-hidden className={cn("size-1 rounded-full", day.busy ? (day.selected || day.today ? "bg-primary" : "bg-foreground") : "bg-transparent")} />
              </button>
            ))}
          </div>
          {children}
        </div>
      </DialogContent>
    </Dialog>
  );
}

export type CalendarPillProps = ComponentProps<"button"> & {
  /** Chosen: the pill is filled with the text color. */
  pressed?: boolean;
};

/** A choice of the month dialog, such as a layout: a quiet pill, filled once chosen. */
export function CalendarPill({ pressed, className, ...props }: CalendarPillProps) {
  return (
    <button type="button" aria-pressed={pressed} className={cn(focusRing, "min-h-11 rounded-full px-4 text-sm leading-plain font-semibold disabled:opacity-50",
      pressed ? "bg-foreground text-background" : "bg-secondary text-foreground", className)} {...props} />
  );
}
