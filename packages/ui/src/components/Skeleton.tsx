import { type ComponentProps, createElement } from "react";
import { cn } from "../lib/cn.ts";

export type SkeletonProps =
  | (Omit<ComponentProps<"div">, "children"> & { as?: "div" })
  | (Omit<ComponentProps<"span">, "children"> & { as: "span" });

/** Its light band is a layer four widths wide, repeating every two, moved by a transform so the compositor draws it. */
const skeleton = cn("relative h-4 w-full overflow-hidden rounded-md bg-muted after:absolute after:inset-y-0 after:left-0 after:w-[400%] after:bg-linear-to-r after:from-muted after:via-accent after:to-muted after:bg-size-[50%_100%] motion-safe:after:animate-sweep");

/** A placeholder in the shape of content still loading; size it with `className`. */
export function Skeleton({ as = "div", className, ...props }: SkeletonProps) {
  return createElement(as, {
    "aria-hidden": true,
    className: cn(skeleton, className),
    ...props,
  });
}
