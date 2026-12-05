import type { ReactNode } from "react";
import * as DialogPrimitive from "@radix-ui/react-dialog";
import { useLayerSurface } from "../../lib/layers.tsx";
import { SettingsPage } from "./SettingsPage.tsx";

export type SettingsLayerPageProps = {
  /** Whether the page shows; it closes while another layer is opened over it. */
  open: boolean;
  /** The page's one title. */
  title: string;
  /** Closes the page, back to the Settings page it was opened from. */
  onBack: () => void;
  /** The page Back returns to. */
  backLabel?: string;
  /** Selects the row that opens the page, which takes focus again when the page closes. */
  opener: string;
  /** What the area that owns the page draws on it. */
  children?: ReactNode;
};

/**
 * A page another area opens over Settings as a layer: the whole screen, with Back in its header as every Settings page
 * has, and nothing to drag. Focus starts on Back and returns to the row that opened it. Like any page it is no modal:
 * what lies outside it, Ask Alpha above all, stays in reach, and touching it never closes the page.
 * @model spec/app/settings/index.md
 */
export function SettingsLayerPage({ open, title, onBack, backLabel = "Back to Settings", opener, children }: SettingsLayerPageProps) {
  const surface = useLayerSurface<HTMLDivElement>("SheetLayer", { onInteractOutside: (event) => event.preventDefault() });
  return (
    <DialogPrimitive.Root modal={false} open={open} onOpenChange={(next) => { if (!next) onBack(); }}>
      <DialogPrimitive.Portal container={surface.container}>
        <DialogPrimitive.Content
          aria-describedby={undefined}
          onCloseAutoFocus={(event) => {
            event.preventDefault();
            const row = document.querySelector<HTMLElement>(opener);
            if (row && document.activeElement === document.body && !row.closest("[inert], [hidden]")) row.focus({ preventScroll: true });
          }}
          className="fixed inset-0 z-50 flex flex-col overflow-hidden overscroll-contain bg-background text-foreground outline-none motion-safe:animate-rise"
          {...surface.contentProps}
        >
          <DialogPrimitive.Title className="sr-only">{title}</DialogPrimitive.Title>
          <SettingsPage title={title} onBack={onBack} backLabel={backLabel}>{children}</SettingsPage>
        </DialogPrimitive.Content>
      </DialogPrimitive.Portal>
    </DialogPrimitive.Root>
  );
}
