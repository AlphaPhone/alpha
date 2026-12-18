import type { ReactNode, Ref } from "react";
import { ChevronLeft, ChevronRight, Ellipsis, Lock, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { Button } from "../Button.tsx";
import { PrivateMark } from "./PrivateMark.tsx";

export type BrowserBarProps = {
  /** The control that leaves the Browser, shown first. */
  leading?: ReactNode;
  /** The page's host; empty for a tab with no page, which shows the address bar's hint instead. */
  host: string;
  /** What the bar says while there is no host: "Search or address" by default. */
  hint?: string;
  /** The rest of the page's address after its host. */
  path?: string;
  /** Whether the page came over a secure connection. */
  secure?: boolean;
  /** Whether the tab is private. */
  private?: boolean;
  /** How many tabs are open. */
  tabs: number;
  /** Opens the address for editing; absent while it cannot be edited. */
  onEdit?: () => void;
  /** Gives screen descriptions the address control's fixed name. */
  privateScreenAddress?: boolean;
  /** Binds the address button to the current standalone Browser visit. */
  thinEdit?: { readonly ref: Ref<HTMLButtonElement> } & (
    | { readonly layer: "browser-address"; readonly visit?: never }
    | { readonly layer: "browser-loaded-address"; readonly visit: string }
  );
  /** Stops the page loading; shown only while it loads. */
  onStop?: () => void;
  /** The tab's page before; dimmed and refused while there is none. */
  onBack?: () => void;
  /** The tab's page after; dimmed and refused while there is none. */
  onForward?: () => void;
  /** Opens the tab switcher. */
  onTabs?: () => void;
  thinTabs?: boolean;
  /** The loaded page visit whose Tabs button Ask Alpha may press. */
  thinTabsVisit?: string;
  /** Opens the Browser's menu. */
  onMenu?: () => void;
  /** Binds the Menu button to the currently loaded standalone Browser visit. */
  thinMenu?: Ref<HTMLButtonElement>;
};

const pageControl = "h-13 w-11 rounded-full disabled:opacity-30";

/**
 * The Browser's bar: the way out, the page's address, its back and forward, the open tabs and the menu.
 * A 44px address pill that says "Search or address" in the muted color while there is no page, back and forward
 * chevrons 40px wide at 0.3 opacity while there is no page that way, a 21px tab count and the menu.
 */
export function BrowserBar({ leading, host, hint, path = "", secure = false, private: privateTab = false, tabs, onEdit, privateScreenAddress, thinEdit, onStop, onBack, onForward, onTabs, thinTabs, thinTabsVisit, onMenu, thinMenu }: BrowserBarProps) {
  return (
    <header data-host-chrome="" className="relative z-10 flex h-13 shrink-0 items-center bg-background pr-2 in-data-[alpha-launcher]:mt-11 in-data-[alpha-launcher]:h-14 in-data-[alpha-launcher]:gap-0.5 in-data-[alpha-launcher]:pr-1.5 in-data-[alpha-launcher]:pl-1.5">
      <div className="flex shrink-0 in-data-[alpha-launcher]:hidden [&>button]:size-13 [&>button]:rounded-lg">{leading}</div>
      <button ref={thinEdit?.ref} type="button" onClick={onEdit} disabled={onEdit === undefined}
        data-alpha-suite-control={thinEdit?.layer}
        data-screen-label={thinEdit !== undefined || privateScreenAddress ? "Edit address" : undefined} data-alpha-suite-ready={thinEdit?.visit}
        className={cn(focusRing, "mx-0.5 flex h-11 min-w-0 flex-1 items-center rounded-full bg-secondary px-3.5 text-sm")}>
        <span className="sr-only">Edit address</span>
        {privateTab && <PrivateMark className="mr-2 size-4.5 shrink-0" />}
        {secure && <Lock role="img" aria-label="Secure connection" className="mr-1.5 size-3.25 shrink-0 text-muted-foreground" />}
        <span className={cn("min-w-0 truncate", host === "" && "text-muted-foreground")}>{host || hint || "Search or address"}</span>
        <span className="truncate text-muted-foreground">{path}</span>
      </button>
      <div role="group" aria-label="Page navigation" className="flex shrink-0">
        {onStop && <Button variant="ghost" size="icon" aria-label="Stop loading" className="h-13 w-11" onClick={onStop}><X aria-hidden /></Button>}
        <Button variant="ghost" size="icon" aria-label="Previous page" className={pageControl} disabled={onBack === undefined} onClick={onBack}><ChevronLeft aria-hidden className="size-5" /></Button>
        <Button variant="ghost" size="icon" aria-label="Next page" className={pageControl} disabled={onForward === undefined} onClick={onForward}><ChevronRight aria-hidden className="size-5" /></Button>
      </div>
      <Button variant="ghost" size="icon" aria-label={`Tabs, ${tabs} open`} data-alpha-suite-control={thinTabs || thinTabsVisit !== undefined ? "browser-switcher" : undefined}
        data-screen-label={thinTabsVisit === undefined ? undefined : "Tabs"} data-alpha-suite-ready={thinTabsVisit}
        className="h-13 w-11" onClick={onTabs} disabled={onTabs === undefined}>
        <span className="flex size-5.25 items-center justify-center rounded-tab-count border-[1.6px] border-current px-0.75 text-tab-count font-bold">{tabs}</span>
      </Button>
      <Button ref={thinMenu} variant="ghost" size="icon" aria-label="Menu" data-alpha-suite-control={thinMenu === undefined ? undefined : "browser-menu"}
        className="h-13 w-11" onClick={onMenu} disabled={onMenu === undefined}><Ellipsis aria-hidden /></Button>
    </header>
  );
}

export type BrowserProgressBarProps = {
  /** Page load progress from 0 to 100 when known; omitted or 0 falls back to an indeterminate pulse. */
  progress?: number;
};

/**
 * Slim page-load progress bar along the address bar edge. Renders a smooth determinate bar when progress (1..100)
 * is available, falling back gracefully to an indeterminate pulse while progress is unknown.
 */
export function BrowserProgressBar({ progress }: BrowserProgressBarProps) {
  const determinate = typeof progress === "number" && Number.isFinite(progress) && progress > 0 && progress <= 100;
  const value = determinate ? Math.round(progress) : undefined;
  return (
    <div
      role="progressbar"
      aria-label="Loading website"
      aria-valuemin={determinate ? 0 : undefined}
      aria-valuemax={determinate ? 100 : undefined}
      aria-valuenow={value}
      className="h-0.75 shrink-0 overflow-hidden bg-secondary"
    >
      {determinate ? (
        <div
          className="h-full bg-alpha transition-[width] duration-150 ease-out motion-reduce:transition-none"
          style={{ width: `${value}%` }}
        />
      ) : (
        <div className="h-full w-[35%] bg-alpha motion-safe:animate-page-loading motion-reduce:w-full" />
      )}
    </div>
  );
}
