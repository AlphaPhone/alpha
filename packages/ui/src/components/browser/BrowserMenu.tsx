import { type ReactNode, type Ref, type RefCallback, useCallback } from "react";
import { cn, focusRing } from "../../lib/cn.ts";
import { useLayerRef } from "../../lib/layers.tsx";

type BrowserMenuRow = {
  /** What the row does, as it reads. */
  label: string;
  /** Its accessible name where it says more than the label. */
  name?: string;
  /** The row's icon, before its words; decorative. */
  icon: ReactNode;
};

export type BrowserMenuItem = BrowserMenuRow & (
  | { onSelect: () => void; disabled?: boolean; reason?: never; thin?: { readonly layer: "browser-library" | "browser-find" | "browser-address"; readonly ref: Ref<HTMLButtonElement> } }
  | { reason: string; onSelect?: never; disabled?: never; thin?: never }
);

export type BrowserMenuProps = {
  /** The rows the Browser offers now, in order. */
  items: BrowserMenuItem[];
  /** Closes the menu: a press beside it. */
  onClose: () => void;
  /** Binds dismissal to the tab beneath the menu. */
  thinClose?: { readonly returnTo: "browser-blank" | "browser-page"; readonly ref: RefCallback<HTMLButtonElement> };
};

/**
 * The Browser's menu, dropped below its bar at the right: what can be done with the tab and its page.
 * 98px down on the launcher (2px into the bottom of its 44px status room and 56px bar) and 50px down off the launcher
 * (where the bar is 52px at the top); 10px from the right, 236px wide, as tall as its rows up to the view less 120px
 * (and never under Ask Alpha), 24px corners, 6px padding, 50px rows with 20px icons 14px apart.
 */
export function BrowserMenu({ items, onClose, thinClose }: BrowserMenuProps) {
  const layerRef = useLayerRef("MenuLayer");
  const panelRef = useCallback((node: HTMLDivElement | null) => {
    const cleanup = layerRef(node);
    if (node && !node.contains(node.ownerDocument.activeElement)) {
      node.querySelector<HTMLButtonElement>("button:not(:disabled)")?.focus();
    }
    return cleanup;
  }, [layerRef]);
  return (
    <div className="pointer-events-none absolute inset-0" data-screen-backdrop=""
      data-alpha-suite-layer={thinClose !== undefined || items.some(({ thin }) => thin !== undefined) ? "browser-menu" : undefined}>
      <button ref={thinClose?.ref} type="button" tabIndex={-1} aria-label="Close menu" onClick={onClose}
        data-alpha-suite-control={thinClose?.returnTo}
        className="pointer-events-auto absolute inset-x-0 top-0 bottom-[max(--spacing(27),calc(var(--alpha-dock-clearance,--spacing(25.5))+--spacing(1.5)))] z-dialog bg-transparent" />
      <div
        ref={panelRef}
        role="dialog"
        data-screen-scrollport=""
        data-state="open"
        aria-label="Browser menu"
        onKeyDown={(event) => {
          if (event.key !== "Escape" || event.defaultPrevented) return;
          event.preventDefault();
          event.stopPropagation();
          onClose();
        }}
        className="pointer-events-auto absolute top-12.5 right-2.5 z-dialog flex max-h-[min(calc(100%-7.5rem),calc(100%-3.125rem-max(--spacing(27),calc(var(--alpha-dock-clearance,--spacing(25.5))+--spacing(1.5)))))] w-59 max-w-[calc(100%-1.25rem)] flex-col overflow-y-auto rounded-panel border border-border/60 bg-popover p-1.5 text-popover-foreground shadow-panel motion-safe:animate-drop in-data-[alpha-launcher]:top-24.5 in-data-[alpha-launcher]:max-h-[min(calc(100%-7.5rem),calc(100%-6.125rem-max(--spacing(27),calc(var(--alpha-dock-clearance,--spacing(25.5))+--spacing(1.5)))))] dark:border-border dark:shadow-panel-dark"
      >
        {items.map((item) => item.reason !== undefined ? (
          <p key={item.name ?? item.label} role="note" aria-label={item.name ?? item.label} className="m-0 flex shrink-0 items-center gap-3.5 px-3.5 pt-1.5 pb-3 text-caption leading-normal text-muted-foreground">
            <span aria-hidden className="relative flex shrink-0 [&_svg]:size-5">
              {item.icon}<span className="absolute -top-0.5 left-1/2 h-6 w-0.5 -translate-x-1/2 -rotate-45 rounded-full bg-current" />
            </span>
            <span className="sr-only">{item.reason}</span>
            <span aria-hidden className="line-through">{item.label}</span>
          </p>
        ) : (
          <button key={item.name ?? item.label} ref={item.thin?.ref} type="button" aria-label={item.name ?? item.label} disabled={item.disabled} onClick={item.onSelect}
            data-screen-fully-visible=""
            data-alpha-suite-control={item.thin?.layer}
            className={cn(focusRing, "flex min-h-12.5 shrink-0 items-center gap-3.5 rounded-action px-3.5 text-left text-base transition-colors duration-fast ease-standard motion-reduce:transition-none active:bg-accent disabled:opacity-45 [&_svg:not([class*='size-'])]:size-5 [&_svg]:shrink-0")}>
            <span aria-hidden className="flex shrink-0">{item.icon}</span>{item.label}
          </button>
        ))}
      </div>
    </div>
  );
}
