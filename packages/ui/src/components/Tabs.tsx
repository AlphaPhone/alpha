import type { ComponentProps } from "react";
import * as TabsPrimitive from "@radix-ui/react-tabs";
import { cn, focusRing } from "../lib/cn.ts";

export type TabsProps = ComponentProps<typeof TabsPrimitive.Root>;
export type TabsListProps = ComponentProps<typeof TabsPrimitive.List>;
export type TabsTriggerProps = ComponentProps<typeof TabsPrimitive.Trigger>;
export type TabsContentProps = ComponentProps<typeof TabsPrimitive.Content>;

const trigger = cn(focusRing, "min-h-11 min-w-11 flex-1 rounded-full px-4 text-sm font-semibold text-muted-foreground transition-colors duration-fast ease-standard motion-reduce:transition-none disabled:pointer-events-none disabled:opacity-50 data-[state=active]:bg-foreground data-[state=active]:text-background");
const content = cn(focusRing, "rounded-lg");

/** Views of one thing, one shown at a time: holds a `TabsList` and a `TabsContent` for each value. */
export function Tabs({ className, ...props }: TabsProps) {
  return <TabsPrimitive.Root className={cn("flex flex-col gap-4", className)} {...props} />;
}

/** The segmented control that switches the view, 48px tall like a field: a `TabsTrigger` for each. Name it with `aria-label`. */
export function TabsList({ className, ...props }: TabsListProps) {
  return <TabsPrimitive.List className={cn("flex rounded-full bg-secondary p-0.5", className)} {...props} />;
}

/**
 * One segment: pressing it shows the `TabsContent` of the same value; the chosen one is filled, as an on `Chip` is.
 * A pointer press focuses it without the keyboard ring, before Radix focuses it from script.
 */
export function TabsTrigger({ className, onPointerDown, ...props }: TabsTriggerProps) {
  return (
    <TabsPrimitive.Trigger
      onPointerDown={(event) => {
        onPointerDown?.(event);
        if (!event.defaultPrevented && event.button === 0 && !event.currentTarget.disabled) event.currentTarget.focus({ focusVisible: false });
      }}
      className={cn(trigger, className)}
      {...props}
    />
  );
}

/** What one segment shows. */
export function TabsContent({ className, ...props }: TabsContentProps) {
  return <TabsPrimitive.Content className={cn(content, className)} {...props} />;
}
