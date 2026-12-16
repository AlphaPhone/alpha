import type { ReactNode } from "react";
import { cn, focusRing } from "../../lib/cn.ts";

/** One thing to do with what is chosen; left without `onPress` while it cannot be done. */
export interface FilesSelectionAction {
  label: string;
  icon: ReactNode;
  onPress?: (() => void) | undefined;
  thinLayer?: string;
}

export type FilesSelectionBarProps = {
  /** What can be done with the chosen items, in order. */
  actions: readonly FilesSelectionAction[];
  className?: string;
};

/** The bar that floats over the foot of a folder while items are chosen: Share, Move, Copy, Rename, Delete. */
export function FilesSelectionBar({ actions, className }: FilesSelectionBarProps) {
  return (
    <div role="toolbar" aria-label="Selection actions" className={cn("absolute inset-x-3 bottom-[calc(--spacing(24)+var(--alpha-safe-bottom))] z-20 flex justify-around rounded-group bg-popover p-1.5 text-popover-foreground shadow-dock-compact ring-1 ring-border dark:shadow-dock-compact-dark", className)}>
      {actions.map(({ label, icon, onPress, thinLayer }) => (
        <button key={label} type="button" disabled={!onPress} onClick={onPress} data-alpha-suite-control={thinLayer}
          className={cn(focusRing, "flex min-h-13 min-w-15 flex-col items-center justify-center gap-0.5 text-xs active:bg-accent disabled:opacity-40 [&_svg]:size-5")}>
          <span aria-hidden className="flex">{icon}</span>{label}
        </button>
      ))}
    </div>
  );
}
