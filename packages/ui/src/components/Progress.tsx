import { type ComponentProps, type CSSProperties, type ReactNode, useState } from "react";
import * as ProgressPrimitive from "@radix-ui/react-progress";
import { cn } from "../lib/cn.ts";

/** A run of work that moves on by itself: how long it has left, and what names this run of it. */
export interface ProgressRun {
  /** How long the work has left when the bar is first drawn for this run. */
  readonly remainingMs: number;
  /** Names this run: a new name, such as after a pause or a change of length, starts the bar again from `value`. */
  readonly run: string;
}

export type ProgressProps = Omit<ComponentProps<typeof ProgressPrimitive.Root>, "children" | "aria-label" | "aria-labelledby"> & {
  /** A bar across its width, or a ring around what it holds. */
  shape?: "bar" | "ring";
  /** What a ring surrounds, such as the icon of the work. */
  children?: ReactNode;
  /** What is being done, such as "Upload"; give this or `aria-labelledby`. */
  "aria-label"?: string;
  /** The id of what names the work, where it is in view. */
  "aria-labelledby"?: string;
} & ({ "aria-label": string } | { "aria-labelledby": string }) & {
  /** How much is done, from 0 to `max`; leave out while the amount is unknown. */
  value?: number | null;
  /** The value that means done. */
  max?: number;
  /** While the work moves on by itself: a bar fills from `value` to `max` over the time left on the compositor, without being drawn again. Leave out while it stands still. */
  running?: ProgressRun;
};

const bar = "h-1.5 w-full overflow-hidden rounded-full bg-accent";
const unknown = "h-full w-[400%] bg-linear-to-r from-accent via-alpha to-accent bg-size-[50%_100%] motion-safe:animate-sweep";
const known = "size-full origin-left rounded-full bg-alpha transition-transform duration-base ease-standard motion-reduce:transition-none";
const ring = "relative flex size-9 items-center justify-center rounded-full";

/** The part of the bar that is done; while it runs, it fills from where this run began, as the run was when first drawn. */
function Done({ fraction, remainingMs }: { readonly fraction: number; readonly remainingMs: number | undefined }) {
  const [start] = useState(() => (remainingMs === undefined ? undefined : { from: fraction, ms: Math.max(0, remainingMs) }));
  const transform = `scaleX(${fraction})`;
  return start === undefined
    ? <ProgressPrimitive.Indicator className={known} style={{ transform }} />
    : <ProgressPrimitive.Indicator className={cn(known, "motion-safe:animate-progress")}
      style={{ transform, animationDuration: `${start.ms}ms`, "--progress-from": start.from } as CSSProperties} />;
}

/**
 * A bar for work whose length is known, filling by itself while the work runs, and a shimmer while it is not known; or
 * a ring that fills around what it holds. It must be named, with `aria-label` or `aria-labelledby`.
 */
export function Progress({ value, max = 100, shape = "bar", running, className, children, ...props }: ProgressProps) {
  const limit = Number.isFinite(max) && max > 0 ? max : 100;
  const done = value == null ? null : Math.min(Math.max(value, 0), limit);
  if (shape === "ring") {
    return (
      <ProgressPrimitive.Root value={done} max={limit} className={cn(ring, className)} {...props}>
        <svg aria-hidden viewBox="0 0 36 36" className="absolute inset-0 size-full -rotate-90">
          <circle cx="18" cy="18" r="16.5" strokeWidth="3" className="fill-none stroke-accent" />
          {done === null ? null : <circle cx="18" cy="18" r="16.5" strokeWidth="3" pathLength={limit} strokeDasharray={`${done} ${limit}`} strokeLinecap="round" className="fill-none stroke-alpha" />}
        </svg>
        {children}
      </ProgressPrimitive.Root>
    );
  }
  return (
    <ProgressPrimitive.Root value={done} max={limit} className={cn(bar, className)} {...props}>
      {done === null
        ? <ProgressPrimitive.Indicator className={unknown} />
        : <Done key={running?.run ?? ""} fraction={done / limit} remainingMs={running?.remainingMs} />}
    </ProgressPrimitive.Root>
  );
}
