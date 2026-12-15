import { type ComponentProps, type ReactNode, type Ref, useId } from "react";
import { ChevronLeft, Clock, Minus, Plus, Search, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { aboveDockFootPadding, dockReserve } from "../../lib/styles.ts";
import { CalendarHeaderAction } from "./CalendarHeader.tsx";

type InputProps = Omit<ComponentProps<"input">, "children" | "dangerouslySetInnerHTML">;

export type CalendarFormPageProps = ComponentProps<"div"> & {
  /** Leaves the form: Back. */
  onBack: () => void;
  /** The standalone view reached by Back. */
  backLayer?: string;
  /** The page Back returns to. */
  backLabel?: string;
  /** Whether to describe Save as consequential in an app-owned screen offer. */
  thinSave?: boolean;
  /** Saves; left out while Save is off, which the button then says. */
  onSave?: () => void;
  /** The form's other actions in the header, such as Finish in Android Calendar in place of Save. */
  actions?: ReactNode;
  /** Shows Save as working. */
  saving?: boolean;
};

/** A new or changed event, rising over the days as Alpha's earlier build drew it (v119 45f6bed30 template.html:1362 `class="enter"`): Back and Save, then its fields. */
export function CalendarFormPage({ onBack, backLayer, backLabel = "Back to calendar", thinSave = false, onSave, actions, saving = false, className, children, ...props }: CalendarFormPageProps) {
  return (
    <div role="group" aria-label="Calendar draft" data-alpha-subview="calendar-form" className={cn("absolute inset-0 z-50 flex flex-col bg-background motion-safe:animate-rise", className)} {...props}>
      <div data-host-chrome="" className="flex h-13 shrink-0 items-center gap-0.5 pr-4 pl-2">
        <CalendarHeaderAction aria-label={backLabel} data-alpha-thin-control={backLayer} onClick={onBack}><ChevronLeft aria-hidden /></CalendarHeaderAction>
        <span className="grow" />
        {actions ?? (
          <button type="button" aria-label="Save event" aria-disabled={!onSave || saving} aria-busy={saving || undefined} data-consequence="outward" data-alpha-thin-control={thinSave ? "" : undefined} onClick={saving ? undefined : onSave}
            className={cn(focusRing, "h-13 min-w-13 rounded-action px-4.5 text-base leading-plain font-semibold transition-colors duration-base motion-reduce:transition-none",
              onSave ? "bg-alpha text-alpha-foreground" : "bg-secondary text-muted-foreground")}>Save</button>
        )}
      </div>
      <div className={cn("relative flex min-h-0 grow flex-col", dockReserve)}>
        <div role="region" aria-label="Event details" tabIndex={0} className={cn(focusRing, "min-h-0 grow touch-pan-y overflow-x-hidden overflow-y-auto overscroll-contain pt-1 pb-[max(--spacing(4),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px)))] scroll-pb-[max(--spacing(4),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px)))] [scrollbar-width:none] [&::-webkit-scrollbar]:hidden", aboveDockFootPadding)}>
          {children}
        </div>
        <div aria-hidden className="pointer-events-none absolute inset-x-0 bottom-0 h-3 bg-linear-to-t from-background to-transparent" />
      </div>
    </div>
  );
}

/** The form's title, in the display face. */
export function CalendarFormTitle({ id, className, ...props }: InputProps) {
  const generatedId = useId();
  const inputId = id ?? generatedId;
  return (
    <div className="px-4">
      <label htmlFor={inputId} className="sr-only">Title</label>
      <input id={inputId} aria-label="Title" placeholder="Title" className={cn(focusRing, "w-full rounded-sm border-0 bg-transparent px-2 py-1.5 font-display text-display-sm font-light text-foreground placeholder:text-muted-foreground", className)} {...props} />
    </div>
  );
}

export type CalendarFormDateProps = Omit<InputProps, "type"> & {
  /** The words before the field, such as "Date" or "Ends on". */
  label: string;
  /** Inside a group of fields: smaller words, and the field on the page's own color. */
  inset?: boolean;
};

/** A date field with its words before it. */
export function CalendarFormDate({ label, inset = false, id, className, ...props }: CalendarFormDateProps) {
  const generatedId = useId();
  const inputId = id ?? generatedId;
  if (inset) {
    return (
      <label htmlFor={inputId} className={cn("flex flex-wrap items-center gap-2 py-2 pr-2 text-sm leading-plain", className)}>
        {label}
        <input id={inputId} type="date" className={cn(focusRing, "h-15 min-w-0 flex-1 rounded-option border-0 bg-background p-2 text-foreground scheme-normal")} {...props} />
      </label>
    );
  }
  return (
    <label htmlFor={inputId} className={cn("mx-6 my-2 flex flex-wrap items-center gap-3 text-base leading-plain", className)}>
      {label}
      <input id={inputId} type="date" className={cn(focusRing, "h-15 min-w-0 flex-1 rounded-sm border-0 bg-secondary p-2 text-foreground scheme-normal")} {...props} />
    </label>
  );
}

/** One day a new event can be on. */
export interface CalendarFormDay {
  key: number;
  /** "Today", or the weekday. */
  top: string;
  date: number;
  label: string;
  chosen: boolean;
  onPick?: () => void;
  thin?: CalendarTimeStep;
}

/** The days to choose from, in a row that scrolls sideways. */
export function CalendarDayChips({ days, className, ...props }: Omit<ComponentProps<"div">, "children"> & { days: ReadonlyArray<CalendarFormDay> }) {
  return (
    <div data-screen-scrollport="" className={cn("flex touch-pan-x scroll-px-5 gap-2 overflow-x-auto px-5 pt-2.5 pb-1 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden", className)} {...props}>
      {days.map((day) => (
        <button key={day.key} ref={day.thin?.ref} type="button" aria-label={`${day.top} ${day.date}`} aria-description={day.label} aria-pressed={day.chosen}
          data-alpha-thin-control={day.thin?.layer} data-screen-fully-visible={day.thin ? "" : undefined} disabled={!day.onPick} onClick={day.onPick}
          className={cn(focusRing, "box-border flex min-h-13 min-w-14 shrink-0 flex-col items-center justify-center gap-0.5 rounded-xl px-1.5",
            day.chosen ? "bg-alpha text-alpha-foreground" : "bg-secondary")}>
          <span className="text-2xs leading-plain font-medium opacity-75">{day.top}</span>{" "}
          <span className="text-date font-semibold">{day.date}</span>
        </button>
      ))}
    </div>
  );
}

/** A group of the form's fields on the quiet fill. */
export function CalendarFormCard({ className, ...props }: ComponentProps<"div">) {
  return <div className={cn("flex flex-col rounded-lg bg-secondary", className)} {...props} />;
}

type CalendarTimeStep = { readonly layer: string; readonly ref: Ref<HTMLButtonElement> };

export type CalendarTimeRowProps = {
  /** The row's icon, or nothing to keep its place. */
  icon?: ReactNode;
  /** Over the field, such as "Start" or "End · 1 h". */
  caption: string;
  /** The field's name, read aloud. */
  label: string;
  value: string;
  /** The editor holds all time changes until the current save or conflict ends. */
  disabled?: boolean;
  /** Whether the mounted field is offered in standalone Calendar. */
  thinField?: boolean;
  onChange: (value: string) => void;
  earlierLabel: string;
  laterLabel: string;
  onEarlier?: () => void;
  onLater?: () => void;
  thinEarlier?: CalendarTimeStep;
  thinLater?: CalendarTimeStep;
};

/** A start or end time: its time field, and buttons a quarter of an hour earlier or later. */
export function CalendarTimeRow({ icon, caption, label, value, disabled = false, thinField = false, onChange, earlierLabel, laterLabel, onEarlier, onLater, thinEarlier, thinLater }: CalendarTimeRowProps) {
  const inputId = useId();
  const step = cn(focusRing, "inline-flex size-13 shrink-0 items-center justify-center rounded-tile bg-background disabled:opacity-50");
  return (
    <div className="box-border flex min-h-14 items-center gap-3.5 py-1">
      <span aria-hidden className={cn("flex shrink-0 text-muted-foreground [&_svg]:size-5.5", icon === null && "w-6")}>{icon === undefined ? <Clock /> : icon}</span>
      <label htmlFor={inputId} className="min-w-0 flex-[1_1_0] text-sm leading-plain">{caption}
        <input id={inputId} aria-label={label} type="time" step={60} value={value} disabled={disabled} data-alpha-thin-control={thinField && !disabled ? "" : undefined} onChange={(event) => onChange(event.target.value)}
          className={cn(focusRing, "block min-h-11 w-full min-w-0 rounded-sm border-0 bg-transparent pl-px text-date text-foreground scheme-normal")} />
      </label>
      <button ref={thinEarlier?.ref} type="button" aria-label={earlierLabel} data-alpha-thin-control={thinEarlier?.layer} disabled={disabled || !onEarlier} onClick={onEarlier} className={step}><Minus aria-hidden className="size-4.5" /></button>
      <button ref={thinLater?.ref} type="button" aria-label={laterLabel} data-alpha-thin-control={thinLater?.layer} disabled={disabled || !onLater} onClick={onLater} className={step}><Plus aria-hidden className="size-4.5" /></button>
    </div>
  );
}

export type CalendarFormRowProps = ComponentProps<"div"> & {
  /** The row's icon, muted. */
  icon: ReactNode;
};

/** A row of the form: its icon, then its field or choices. */
export function CalendarFormRow({ icon, className, children, ...props }: CalendarFormRowProps) {
  return (
    <div className={cn("flex min-h-12 items-center gap-3.5", className)} {...props}>
      <span aria-hidden className="flex shrink-0 text-muted-foreground [&_svg]:size-5.5">{icon}</span>
      {children}
    </div>
  );
}

export type CalendarChipProps = Omit<ComponentProps<"button">, "children"> & {
  label: string;
  chosen?: boolean;
  /** A calendar's dot before the words. */
  dot?: "primary" | "foreground";
};

/** One choice of the form, such as a calendar or how often it repeats: filled with the text color once chosen. */
export function CalendarChip({ label, chosen = false, dot, className, ...props }: CalendarChipProps) {
  return (
    <button type="button" aria-pressed={chosen}
      className={cn(focusRing, "box-border flex min-h-13 max-w-full items-center gap-2 rounded-chip px-3 py-1.5 text-left text-snippet leading-plain font-semibold wrap-anywhere disabled:opacity-50",
        dot && "px-3.5", chosen ? "bg-foreground text-background" : "bg-background", className)} {...props}>
      {dot ? <span aria-hidden className={cn("size-2 shrink-0 rounded-full", dot === "primary" ? "bg-primary" : chosen ? "bg-background" : "bg-foreground")} /> : null}
      <span className="min-w-0">{label}</span>
    </button>
  );
}

export type CalendarSwitchProps = Omit<ComponentProps<"button">, "role" | "onChange"> & {
  checked: boolean;
  onCheckedChange: (checked: boolean) => void;
  /** What the switch turns on, read aloud. */
  "aria-label": string;
};

/** A switch of the form, such as All day: a 52px track that fills with Alpha blue when on, under a white thumb. */
export function CalendarSwitch({ checked, onCheckedChange, className, ...props }: CalendarSwitchProps) {
  return (
    <button type="button" role="switch" aria-checked={checked} onClick={() => onCheckedChange(!checked)}
      className={cn(focusRing, "flex size-13 shrink-0 items-center justify-center rounded-lg disabled:opacity-50", className)} {...props}>
      <span aria-hidden className={cn("relative block h-8 w-13 rounded-lg transition-colors duration-base motion-reduce:transition-none", checked ? "bg-alpha" : "bg-accent")}>
        <span className={cn("absolute top-0.75 left-0.75 size-6.5 rounded-full bg-alpha-foreground shadow-sm transition-transform duration-base ease-standard motion-reduce:transition-none", checked && "translate-x-5")} />
      </span>
    </button>
  );
}

const bare = "min-w-0 grow border-0 bg-transparent px-0.5 py-px text-body text-foreground outline-0 placeholder:text-muted-foreground disabled:opacity-50";
const fieldFocus = "has-[>:focus-visible]:outline-solid has-[>:focus-visible]:outline-focus has-[>:focus-visible]:outline-offset-focus has-[>:focus-visible]:outline-ring";

export type CalendarFieldRowProps = InputProps & {
  "aria-label": string;
  /** The field's icon, muted, before it. */
  icon: ReactNode;
};

/** A one-line field of the form on the quiet fill, such as Location: its icon, then the field. */
export function CalendarFieldRow({ icon, id, "aria-label": ariaLabel, className, ...props }: CalendarFieldRowProps) {
  const generatedId = useId();
  const inputId = id ?? generatedId;
  return (
    <label htmlFor={inputId} className={cn(fieldFocus, "flex h-14 items-center gap-3.5 rounded-lg bg-secondary px-4", className)}>
      <span aria-hidden className="flex shrink-0 text-muted-foreground [&_svg]:size-5.5">{icon}</span>
      <span className="sr-only">{ariaLabel}</span>
      <input id={inputId} aria-label={ariaLabel} className={cn(bare, "h-11.5")} {...props} />
    </label>
  );
}

export type CalendarNotesFieldProps = Omit<ComponentProps<"textarea">, "children" | "dangerouslySetInnerHTML"> & {
  "aria-label": string;
  icon: ReactNode;
};

/** The event's notes: its icon, then a field of three lines that grows. */
export function CalendarNotesField({ icon, id, "aria-label": ariaLabel, className, ...props }: CalendarNotesFieldProps) {
  const generatedId = useId();
  const textareaId = id ?? generatedId;
  return (
    <label htmlFor={textareaId} className={cn(fieldFocus, "flex min-h-14 items-start gap-3.5 rounded-lg bg-secondary px-4 py-3", className)}>
      <span aria-hidden className="flex shrink-0 text-muted-foreground [&_svg]:size-5.5">{icon}</span>
      <span className="sr-only">{ariaLabel}</span>
      <textarea id={textareaId} aria-label={ariaLabel} rows={3} className={cn(bare, "resize-y py-0.5 leading-plain")} {...props} />
    </label>
  );
}

export type CalendarPickerFieldProps = InputProps & {
  "aria-label": string;
  /** Closes the field. */
  onDone: () => void;
  /** Read aloud for the close button. */
  doneLabel: string;
  /** The mounted form the close action returns to. */
  thinDone?: { readonly layer: string; readonly ready: string };
};

/** A field to find someone or something by name, with a button that closes it: on the page's own color, inside a group. */
export function CalendarPickerField({ onDone, doneLabel, thinDone, id, "aria-label": ariaLabel, className, ...props }: CalendarPickerFieldProps) {
  const generatedId = useId();
  const inputId = id ?? generatedId;
  return (
    <div className={cn(fieldFocus, "mt-1.5 flex h-12 items-center gap-2 rounded-lg bg-background pr-1 pl-3.5", className)}>
      <Search aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
      <label htmlFor={inputId} className="sr-only">{ariaLabel}</label>
      <input id={inputId} aria-label={ariaLabel} className={cn(bare, "h-11.5")} {...props} />
      <button type="button" aria-label={doneLabel} data-alpha-thin-control={thinDone?.layer} data-alpha-thin-ready={thinDone?.ready}
        onClick={onDone} className={cn(focusRing, "inline-flex size-13 shrink-0 items-center justify-center rounded-tile active:bg-accent")}><X aria-hidden className="size-4.5" /></button>
    </div>
  );
}

export type CalendarSearchBarProps = InputProps & {
  /** Closes search. */
  onClose: () => void;
  /** Standalone view scope after closing search. */
  closeLayer?: string;
};

/** Search over the days, under the header: a quiet pill with its field and Close. */
export function CalendarSearchBar({ onClose, closeLayer, className, ...props }: CalendarSearchBarProps) {
  return (
    <div role="search" className={cn(fieldFocus, "mx-4 mb-2 flex shrink-0 items-center gap-1 rounded-tile bg-secondary pr-1 pl-3.5", className)}>
      <Search aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />
      <input type="search" aria-label="Search events" enterKeyHint="search" autoComplete="off" className={cn(bare, "h-11 p-0 [&::-webkit-search-cancel-button]:appearance-none")} {...props} />
      <button type="button" aria-label="Close search" data-alpha-thin-control={closeLayer} onClick={onClose} className={cn(focusRing, "inline-flex size-11 shrink-0 items-center justify-center rounded-tile active:bg-accent [&_svg]:size-5.5")}><X aria-hidden /></button>
    </div>
  );
}
