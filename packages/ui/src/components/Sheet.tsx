import { type ComponentProps, type ReactNode, use } from "react";
import * as DialogPrimitive from "@radix-ui/react-dialog";
import { X } from "lucide-react";
import { cn } from "../lib/cn.ts";
import { LayerCompanionContext, LayerContents, useLayerSurface } from "../lib/layers.tsx";
import { aboveDock, aboveDockFootPadding, sheetHandle, sheetKeyboard, sheetPanel, surfaceDescription, surfaceTitle } from "../lib/styles.ts";
import { Button } from "./Button.tsx";
import { DialogOverlay } from "./Dialog.tsx";

export type SheetProps = ComponentProps<typeof DialogPrimitive.Root>;
export type SheetTriggerProps = ComponentProps<typeof DialogPrimitive.Trigger>;
export type SheetCloseProps = ComponentProps<typeof DialogPrimitive.Close>;
export type SheetContentProps = Omit<ComponentProps<typeof DialogPrimitive.Content>, "title"> & {
  /** The sheet's heading and accessible name. */
  title: ReactNode;
  /** What the sheet is about, under its title. */
  description?: ReactNode;
  /** The sheet's buttons, in a row at its foot, each as wide as the others. */
  actions?: ReactNode;
  /** An enclosing container for the sheet's portal. */
  container?: HTMLElement;
  /** Offers Ask Alpha inside this ordinary sheet when the shell makes it available. */
  withAskAlpha?: boolean;
  /** A local sheet's mounted frame and backdrop. */
  frame?: { readonly container: HTMLElement; readonly backdrop: ReactNode };
  /** The dimmed backdrop where the sheet has its own surface treatment. */
  overlayClassName?: string;
  /** Names a close button beside the title; leave out where the sheet's own actions close it. */
  closeLabel?: string;
  /** Attaches a reference or a screen-action marker to the close button beside the title. */
  closeButtonProps?: Pick<ComponentProps<typeof Button>, "ref" | "onClick"> & {
    "data-alpha-suite-control"?: string;
    "data-screen-press-receipt"?: string;
    "data-consequence"?: "none";
  };
};

const panelLook = "gap-3 border-t border-border/60 bg-popover px-5 pt-7 pb-[max(--spacing(9.5),var(--alpha-safe-bottom))] text-popover-foreground shadow-lift in-data-[alpha-covered]:pt-6 in-data-[alpha-covered]:pb-4 in-data-[alpha-native-keyboard=true]:pt-6 in-data-[alpha-native-keyboard=true]:pb-4 dark:border-border dark:shadow-lift-dark";
const sheetContent = cn(sheetPanel, sheetHandle, panelLook);
const companionHeight = "max-h-[calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_--spacing(8))]";
const sheetTitle = cn(surfaceTitle, "min-w-0 flex-1 pt-1.5");

/** A task that rises from the foot of the screen: holds a `SheetTrigger` and a `SheetContent`. */
export function Sheet(props: SheetProps) {
  return <DialogPrimitive.Root {...props} />;
}

/** Opens the sheet; pass `asChild` to use a `Button`. */
export const SheetTrigger = DialogPrimitive.Trigger;

/** Closes the sheet; pass `asChild` to use a `Button`. */
export const SheetClose = DialogPrimitive.Close;

/** The panel at the foot of a dimmed page, under a grab handle: its title, a body that scrolls, and its actions. Escape and a press outside dismiss it. */
export function SheetContent({ title, description, actions, container, overlayClassName, closeLabel, closeButtonProps, frame, className, children, ref, onPointerDownOutside, onInteractOutside, onEscapeKeyDown, withAskAlpha = false, ...props }: SheetContentProps) {
  const placed = /(?:^|\s)(?:inset-0|inset-y-|bottom-)/.test(className ?? "");
  const surface = useLayerSurface("SheetLayer", { container: frame?.container ?? container, ref, onPointerDownOutside, onInteractOutside });
  const availableCompanion = use(LayerCompanionContext);
  const companion = withAskAlpha ? availableCompanion : undefined;
  const attach = companion?.attach;
  const overDock = !placed && companion === undefined;
  return (
    <DialogPrimitive.Portal container={surface.container}>
      {frame ? frame.backdrop : <DialogOverlay className={cn("z-sheet", overDock && aboveDock, overlayClassName)} />}
      <DialogPrimitive.Content
        data-alpha-sheet="" data-story='spec/app/shell/gestures.md, "Story: Put a sheet away with a finger"' data-quint="sheetRelease"
        {...(description ? {} : { "aria-describedby": undefined })}
        className={cn(sheetContent, !placed && sheetKeyboard, overDock && [aboveDock, aboveDockFootPadding],
          !placed && companion && companionHeight, className)}
        {...surface.contentProps}
        {...props}
        onEscapeKeyDown={(event) => {
          onEscapeKeyDown?.(event);
          if (!event.defaultPrevented) companion?.escape(event);
        }}
      >
        <div className="flex shrink-0 items-start gap-2">
          <DialogPrimitive.Title className={sheetTitle}>{title}</DialogPrimitive.Title>
          {closeLabel ? (
            <DialogPrimitive.Close asChild>
              <Button variant="ghost" size="icon" aria-label={closeLabel} data-consequence="none" className="-mt-0.5 -mr-2 rounded-tile [&_svg:not([class*='size-'])]:size-5" {...closeButtonProps}>
                <X aria-hidden />
              </Button>
            </DialogPrimitive.Close>
          ) : null}
        </div>
        {description ? <DialogPrimitive.Description className={cn(surfaceDescription, "shrink-0")}>{description}</DialogPrimitive.Description> : null}
        {children ? <div data-screen-scrollport="" className="-mx-5 -my-1 min-h-0 flex-1 overflow-y-auto overscroll-contain scroll-pb-4 px-5 pt-1 pb-2"><LayerContents>{children}</LayerContents></div> : null}
        {actions ? <div className={cn("flex shrink-0 gap-2.5 *:h-13.5 *:flex-1 *:text-md", children ? "border-t border-border/50 pt-3" : "mt-2")}><LayerContents>{actions}</LayerContents></div> : null}
        {companion ? <div ref={attach} className="min-w-0 shrink-0" /> : null}
      </DialogPrimitive.Content>
    </DialogPrimitive.Portal>
  );
}
