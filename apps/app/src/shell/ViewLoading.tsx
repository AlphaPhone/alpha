// spec/app/shell/index.md, "Story: Move between Home and the apps"
import { AppHeader, Skeleton } from "@repo/ui";
import type { View } from "../../gen/app__shell.ts";
import type { Alpha } from "../runtime/ui.tsx";
import { AppBack } from "./AppBack.tsx";
import { viewHasHeader, views } from "./views.tsx";

/** What a view shows while its screen loads: its header, when it draws one, over a few skeleton rows. */
export function ViewLoading({ alpha, place }: { alpha: Alpha; place: `view:${View}` }) {
  const view = place.slice("view:".length) as View;
  const label = views[view]?.label ?? view;
  return (
    <div role="status" aria-label={`Loading ${label}`} className="flex min-h-0 flex-1 flex-col bg-background pt-[var(--alpha-safe-top)] text-foreground">
      {viewHasHeader(view) && <AppHeader title={label} leading={<AppBack alpha={alpha} standaloneHide />} className="shrink-0" />}
      <div className="mx-auto flex w-full max-w-(--breakpoint-md) flex-col gap-3 px-4 py-4">
        <Skeleton className="h-12 w-full rounded-xl" />
        <Skeleton className="h-12 w-4/5 rounded-xl" />
        <Skeleton className="h-12 w-3/5 rounded-xl" />
      </div>
    </div>
  );
}
