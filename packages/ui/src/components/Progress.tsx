import { type ComponentProps, type ReactNode } from "react";
import * as ProgressPrimitive from "@radix-ui/react-progress";
import { cn } from "../lib/cn.ts";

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
};

const bar = "h-1.5 w-full overflow-hidden rounded-full bg-accent";
const unknown = "h-full w-[400%] bg-linear-to-r from-accent via-alpha to-accent bg-size-[50%_100%] motion-safe:animate-sweep";
const known = "size-full origin-left rounded-full bg-alpha transition-transform duration-base ease-standard motion-reduce:transition-none";
const ring = "relative flex size-9 items-center justify-center rounded-full";

/**
 * A bar for work whose length is known, and a shimmer while it is not known; or
 * a ring that fills around what it holds. It must be named, with `aria-label` or `aria-labelledby`.
 */
export function Progress({ value, max = 100, shape = "bar", className, children, ...props }: ProgressProps) {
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
        : <ProgressPrimitive.Indicator className={known} style={{ transform: `scaleX(${done / limit})` }} />}
    </ProgressPrimitive.Root>
  );
}
