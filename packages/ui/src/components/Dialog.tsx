import { type ComponentProps, use } from "react";
import * as DialogPrimitive from "@radix-ui/react-dialog";
import { X } from "lucide-react";
import { cn } from "../lib/cn.ts";
import { LayerCompanionContext, LayerContents, useLayerSurface } from "../lib/layers.tsx";
import { dialogKeyboard, dialogPanel, overlay, surfaceDescription, surfaceTitle } from "../lib/styles.ts";
import { Button } from "./Button.tsx";

export type DialogProps = ComponentProps<typeof DialogPrimitive.Root>;
export type DialogTriggerProps = ComponentProps<typeof DialogPrimitive.Trigger>;
export type DialogCloseProps = ComponentProps<typeof DialogPrimitive.Close>;
export type DialogOverlayProps = ComponentProps<typeof DialogPrimitive.Overlay>;
export type DialogContentProps = ComponentProps<typeof DialogPrimitive.Content> & {
  /** Names a close button in the corner; leave out where the dialog's own actions close it. */
  closeLabel?: string;
  /** Attaches a reference or an action marker to the existing close button. */
  closeButtonProps?: Pick<ComponentProps<typeof Button>, "ref" | "onClick"> & {
    "data-alpha-suite-control"?: string; "data-screen-press-receipt"?: string; "data-screen-withheld"?: string;
  };
  /** An enclosing screen when the dialog covers that screen instead of the viewport. */
  container?: HTMLElement;
  /** Offers Ask Alpha inside this ordinary dialog when the shell makes it available. */
  withAskAlpha?: boolean;
  /** Places the overlay inside the same screen when the dialog is local. */
  overlayClassName?: string;
};
export type DialogTitleProps = ComponentProps<typeof DialogPrimitive.Title>;
export type DialogDescriptionProps = ComponentProps<typeof DialogPrimitive.Description>;

/** A modal task: holds a `DialogTrigger` and a `DialogContent`. */
export function Dialog(props: DialogProps) {
  return <DialogPrimitive.Root {...props} />;
}

/** Opens the dialog; pass `asChild` to use a `Button`. */
export const DialogTrigger = DialogPrimitive.Trigger;

/** Closes the dialog; pass `asChild` to use a `Button`. */
export const DialogClose = DialogPrimitive.Close;

/** The dimmed page behind a dialog or a sheet; a press on it dismisses. */
export function DialogOverlay({ className, ...props }: DialogOverlayProps) {
  return <DialogPrimitive.Overlay className={cn(overlay, "z-dialog", className)} {...props} />;
}

/** The panel in the middle of a dimmed page. Needs a `DialogTitle`; without a `DialogDescription`, pass `aria-describedby={undefined}`. Escape and a press outside dismiss it. */
export function DialogContent({ closeLabel, closeButtonProps, container, overlayClassName, className, children, ref, onPointerDownOutside, onInteractOutside, onEscapeKeyDown, withAskAlpha = false, ...props }: DialogContentProps) {
  const placed = /(?:^|\s)(?:inset-0|inset-y-|bottom-|top-)/.test(className ?? "");
  const surface = useLayerSurface("DialogLayer", { container, ref, onPointerDownOutside, onInteractOutside });
  const availableCompanion = use(LayerCompanionContext);
  const companion = withAskAlpha ? availableCompanion : undefined;
  const attach = companion?.attach;
  return (
    <DialogPrimitive.Portal container={surface.container}>
      <DialogOverlay className={overlayClassName} />
      <DialogPrimitive.Content
        className={cn(dialogPanel, !placed && (companion
          ? "bottom-4 max-h-[calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_--spacing(8))]"
          : dialogKeyboard), closeLabel && "[&>h2]:pr-11", className)}
        {...surface.contentProps}
        {...props}
        onEscapeKeyDown={(event) => {
          onEscapeKeyDown?.(event);
          if (!event.defaultPrevented) companion?.escape(event);
        }}
      >
        <LayerContents>{children}</LayerContents>
        {closeLabel ? (
          <DialogPrimitive.Close asChild>
            <Button variant="ghost" size="icon" aria-label={closeLabel} data-consequence="none" className="absolute top-1.5 right-1.5 text-muted-foreground" {...closeButtonProps}>
              <X aria-hidden />
            </Button>
          </DialogPrimitive.Close>
        ) : null}
        {companion ? <div ref={attach} className="min-w-0 shrink-0" /> : null}
      </DialogPrimitive.Content>
    </DialogPrimitive.Portal>
  );
}

/** The dialog's heading and accessible name. */
export function DialogTitle({ className, ...props }: DialogTitleProps) {
  return <DialogPrimitive.Title className={cn(surfaceTitle, className)} {...props} />;
}

/** What the dialog asks or says, under its title, and its accessible description. */
export function DialogDescription({ className, ...props }: DialogDescriptionProps) {
  return <DialogPrimitive.Description className={cn(surfaceDescription, "-mt-1.5", className)} {...props} />;
}
