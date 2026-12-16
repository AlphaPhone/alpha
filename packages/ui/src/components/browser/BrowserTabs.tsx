import type { MouseEventHandler, ReactNode, RefCallback } from "react";
import { Plus, X } from "lucide-react";
import { cn, focusRing } from "../../lib/cn.ts";
import { dockClearance } from "../../lib/styles.ts";
import { Button } from "../Button.tsx";

export type BrowserTabCard = {
  /** The tab's number, which keys it. */
  id: number;
  /** The page's title, or what the tab is where it has none. */
  title: string;
  /** Where the page is, under its title. */
  where: string;
  /** Whether it is the tab shown. */
  current?: boolean;
  /** Whether the tab is private, which darkens its preview. */
  private?: boolean;
  /** An eligible retained tab's own screen action. */
  screen?: {
    readonly label: string;
    readonly destination: "browser-page" | "browser-blank";
    readonly bind: RefCallback<HTMLButtonElement>;
    readonly press: MouseEventHandler<HTMLButtonElement>;
  };
};

export type BrowserTabsProps = {
  /** The control that goes back to the page, shown first. */
  leading?: ReactNode;
  /** The open tabs, in the order they were opened. */
  tabs: BrowserTabCard[];
  /** Shows a tab; absent while tabs cannot be picked. */
  onPick?: (id: number) => void;
  /** Closes a tab; absent while tabs cannot be closed. */
  onClose?: (id: number) => void;
  /** Opens a new tab; absent while no more can open. */
  onNew?: () => void;
  /** Opens a new private tab; absent while no more can open. */
  onNewPrivate?: () => void;
  thinTabs?: boolean;
  /** Binds New tab to the loaded standalone visit in the switcher. */
  thinNew?: RefCallback<HTMLButtonElement>;
};

/** Every open tab as a card, the one shown outlined, with a new tab and a new private tab. */
export function BrowserTabs({ leading, tabs, onPick, onClose, onNew, onNewPrivate, thinTabs, thinNew }: BrowserTabsProps) {
  return (
    <div className="absolute inset-0 z-50 flex flex-col bg-background motion-safe:animate-rise">
      <header data-host-chrome="" data-alpha-suite-layer={thinTabs ? "browser-switcher" : undefined} className="flex h-13 shrink-0 items-center gap-0.5 px-2 in-data-[alpha-launcher]:mt-11 in-data-[alpha-launcher]:h-14 [&>div:first-child>button]:size-13 [&>div:first-child>button]:rounded-lg">
        <div className="flex shrink-0">{leading}</div>
        <h1 className="min-w-0 flex-1 truncate text-xl font-semibold in-data-[alpha-launcher]:font-display in-data-[alpha-launcher]:text-home-display in-data-[alpha-launcher]:font-light">{tabs.length === 1 ? "1 tab" : `${tabs.length} tabs`}</h1>
        {onNewPrivate && <button type="button" aria-label="New private tab" onClick={onNewPrivate} className={cn(focusRing, "min-h-11 rounded-full bg-secondary px-3 py-1 text-snippet font-semibold")}>Private</button>}
        <Button ref={thinNew} variant="ghost" size="icon" aria-label="New tab" data-alpha-suite-control={thinTabs || thinNew !== undefined ? "browser-address" : undefined} className="size-13 rounded-lg" onClick={onNew} disabled={onNew === undefined}><Plus aria-hidden /></Button>
      </header>
      <div data-alpha-browser-tab-cards="" data-screen-scrollport="" className={cn(dockClearance, "min-h-0 flex-1 overflow-y-auto px-4 pt-1.5")}>
        <div className="grid grid-cols-2 gap-3">
          {tabs.map((tab, position) => (
            <div key={tab.id} data-screen-withheld={tab.private ? "" : undefined} className={cn("relative overflow-hidden rounded-tile bg-secondary p-1.5", tab.current && "ring-2 ring-primary ring-inset")}>
              <button type="button" aria-current={tab.current || undefined} ref={tab.screen?.bind}
                onClick={tab.screen?.press ?? (() => onPick?.(tab.id))} disabled={onPick === undefined}
                data-alpha-suite-row="" data-alpha-suite-control={tab.screen?.destination}
                data-screen-label={tab.screen?.label} data-screen-fully-visible={tab.screen ? "" : undefined}
                data-screen-press-receipt={tab.screen ? "" : undefined} data-screen-withheld={tab.screen ? undefined : ""}
                className={cn(focusRing, "block w-full rounded-lg text-left focus-visible:-outline-offset-focus")}>
                <div className={cn("h-37.5 rounded-lg border border-border", tab.private ? "bg-foreground opacity-85" : "bg-secondary")} />
                <div data-screen-withheld="" className="p-2">
                  <div className="truncate text-snippet font-semibold">{tab.title}</div>
                  <div className="mt-0.5 text-xs break-all text-muted-foreground">{tab.where}</div>
                </div>
              </button>
              {onClose && (
                <button type="button" aria-label={tab.current ? "Close current tab" : `Close tab ${position + 1}, ${tab.title}`}
                  data-screen-withheld={tab.current ? undefined : ""} onClick={() => onClose(tab.id)}
                  className={cn(focusRing, "absolute top-2 right-2 flex size-11 items-center justify-center rounded-full bg-secondary text-foreground focus-visible:-outline-offset-focus")}><X aria-hidden className="size-4" /></button>
              )}
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}
