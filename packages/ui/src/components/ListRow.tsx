import type { ComponentProps, MouseEvent, ReactNode } from "react";
import { Slot, Slottable } from "@radix-ui/react-slot";
import { cn, focusRing } from "../lib/cn.ts";

export type ListRowProps = Omit<ComponentProps<"button">, "title"> & {
  /** What the row is, in a few words; it wraps to a second line rather than being cut. */
  title: ReactNode;
  /** A second line that says more, in quieter type. */
  detail?: ReactNode;
  /** An icon or an `Avatar` before the title; decorative, so hidden from assistive technology. */
  leading?: ReactNode;
  /** A value, a `StatusDot` or a control at the end; a row that is a button or a link takes nothing pressable here. */
  trailing?: ReactNode;
  /** Marks the row whose detail is showing beside the list. */
  selected?: boolean;
  /**
   * Renders the single child element as the row, for a row that is a link, or a `<label htmlFor>` whose whole
   * surface operates the `Switch` in `trailing`.
   */
  asChild?: boolean;
  /** With `asChild`, the element the row becomes. */
  children?: ReactNode;
};

const rowBase = "flex min-h-14.5 w-full items-center gap-3.5 py-2 pr-4 pl-4.5 text-left text-foreground";
const pressableRow = [focusRing, "transition-colors duration-fast ease-standard motion-reduce:transition-none hover:bg-accent/60 focus-visible:-outline-offset-focus active:bg-accent disabled:pointer-events-none disabled:opacity-50 aria-disabled:pointer-events-none aria-disabled:opacity-50"];
const rows = {
  still: cn(rowBase), pressable: cn(rowBase, pressableRow),
  stillSelected: cn(rowBase, "bg-accent"), pressableSelected: cn(rowBase, pressableRow, "bg-accent"),
};

const refuse = (event: MouseEvent) => {
  event.preventDefault();
  event.stopPropagation();
};

/**
 * One thing in a list: what it is, what is known about it, and one press to open it when it has an action. Given a
 * press handler, its own or a Radix trigger's through `asChild` on the trigger, the row is a button; with `asChild`
 * it is the element it is given.
 */
export function ListRow({ title, detail, leading, trailing, selected = false, asChild = false, disabled = false, className, children, ...props }: ListRowProps) {
  const pressable = asChild || disabled || Boolean(props.onClick ?? props.onPointerDown ?? props.onKeyDown);
  const look = rows[`${pressable ? "pressable" : "still"}${selected ? "Selected" : ""}` as const];
  const row = className ? cn(look, className) : look;
  const content = (
    <>
      {leading ? <span aria-hidden className="flex shrink-0 items-center [&_svg:not([class*='size-'])]:size-5.5">{leading}</span> : null}
      <span className="flex min-w-0 flex-1 flex-col">
        <span className="line-clamp-2 text-md break-words">{title}</span>
        {detail ? <span className="mt-0.5 truncate text-caption text-muted-foreground">{detail}</span> : null}
      </span>
      {trailing ? <span className="flex shrink-0 items-center gap-2 text-sm text-muted-foreground [&_svg:not([class*='size-'])]:size-4">{trailing}</span> : null}
    </>
  );
  if (asChild) {
    const refused = disabled ? { "aria-disabled": true, tabIndex: -1, onClickCapture: refuse } : {};
    return (
      <Slot aria-current={selected || undefined} className={row} {...props} {...refused}>
        <Slottable>{children}</Slottable>
        {content}
      </Slot>
    );
  }
  if (!pressable) return <div aria-current={selected || undefined} className={row} {...(props as ComponentProps<"div">)}>{content}</div>;
  return (
    <button type="button" aria-current={selected || undefined} disabled={disabled} className={row} {...props}>
      {content}
    </button>
  );
}
