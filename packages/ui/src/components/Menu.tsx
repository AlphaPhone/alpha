import { createContext, type ComponentProps, use, useRef, useState } from "react";
import * as MenuPrimitive from "@radix-ui/react-dropdown-menu";
import { cn } from "../lib/cn.ts";
import { LayerCompanionContext, useLayerSurface } from "../lib/layers.tsx";
import { floatingPanel, floatingRow } from "../lib/styles.ts";

export type MenuProps = ComponentProps<typeof MenuPrimitive.Root> & {
  /** Keeps the actions out of the screen description. */
  withheld?: boolean;
};
export type MenuTriggerProps = ComponentProps<typeof MenuPrimitive.Trigger>;
export type MenuContentProps = ComponentProps<typeof MenuPrimitive.Content> & {
  /** An enclosing container for the menu's portal. */
  container?: HTMLElement;
};
export type MenuItemProps = ComponentProps<typeof MenuPrimitive.Item> & {
  /** Marks an action that cannot be taken back, such as Delete. */
  destructive?: boolean;
};

const MenuScope = createContext<"withheld" | "modal" | "nonmodal" | undefined>(undefined);

/** The actions of one thing, opened from a button: holds a `MenuTrigger` and a `MenuContent`. */
export function Menu({ modal = true, withheld = false, ...props }: MenuProps) {
  const companion = use(LayerCompanionContext);
  const beside = !withheld && companion?.menuDock !== undefined;
  const scope = withheld ? "withheld" : beside ? (modal ? "modal" : "nonmodal") : undefined;
  return <MenuScope value={scope}><MenuPrimitive.Root modal={modal && !beside} {...props} /></MenuScope>;
}

/** Opens the menu; pass `asChild` to use a `Button`. */
export function MenuTrigger(props: MenuTriggerProps) {
  return <MenuPrimitive.Trigger {...props} />;
}

/** The floating list of `MenuItem`s. Escape, a press outside and choosing an item close it. */
export function MenuContent({ align = "end", sideOffset = 0, collisionPadding = 8, container, className, ref, onPointerDownOutside, onInteractOutside, onEscapeKeyDown, onKeyDownCapture, children, ...props }: MenuContentProps) {
  const scope = use(MenuScope);
  const companion = use(LayerCompanionContext);
  const dock = scope === "modal" || scope === "nonmodal" ? companion?.menuDock : undefined;
  const surface = useLayerSurface("MenuLayer", { container, ref, onPointerDownOutside, onInteractOutside, companion: dock });
  const [bounds, setBounds] = useState<HTMLDivElement | null>(null);
  const content = (
      <MenuPrimitive.Content
        align={align}
        sideOffset={sideOffset}
        collisionPadding={collisionPadding}
        collisionBoundary={bounds ?? undefined}
        className={cn(floatingPanel, "flex min-w-54 flex-col", className, dock && "max-h-(--radix-dropdown-menu-content-available-height) overflow-y-auto overscroll-contain")}
        data-screen-scrollport={dock ? "" : undefined}
        {...surface.contentProps}
        {...props}
        {...(scope === "withheld" ? { "data-screen-withheld": "" } : {})}
        onEscapeKeyDown={(event) => {
          onEscapeKeyDown?.(event);
          if (dock && !event.defaultPrevented) companion?.escape(event);
        }}
        onKeyDownCapture={(event) => {
          onKeyDownCapture?.(event);
          if (!dock || event.defaultPrevented || event.key !== "Tab" || event.shiftKey || event.altKey || event.ctrlKey || event.metaKey) return;
          const controls = dock()?.querySelectorAll<HTMLElement>(":is(button,textarea,input,a):not(:disabled,[tabindex='-1'])");
          const first = Array.from(controls ?? []).find((node) => node.getClientRects().length && getComputedStyle(node).visibility === "visible");
          if (!first) return;
          event.preventDefault();
          first.focus();
        }}
      >
        {children}
      </MenuPrimitive.Content>
  );
  return (
    <MenuPrimitive.Portal container={surface.container}>
      {dock ? <div className="contents">
        <div ref={setBounds} aria-hidden className={cn("absolute inset-x-0 top-0 bottom-[var(--alpha-dock-clearance,0px)] z-50",
          scope === "modal" ? "touch-none" : "pointer-events-none")} />
        {content}
      </div> : content}
    </MenuPrimitive.Portal>
  );
}

/**
 * One action of a menu; an icon before its words is decorative. A pointer release can choose the action only if
 * the press began on that item. The menu may open before the pointer that pressed its trigger is released.
 */
export function MenuItem({ destructive = false, className, onPointerDown, onPointerUp, onPointerCancel, onPointerLeave, onClick, ...props }: MenuItemProps) {
  const pressedRef = useRef(false);
  const scope = use(MenuScope);
  const companion = use(LayerCompanionContext);
  return (
    <MenuPrimitive.Item
      className={cn(floatingRow, "rounded-none [&_svg]:shrink-0 [&_svg:not([class*='size-'])]:size-5", destructive && "text-destructive", className)}
      onPointerDown={(event) => {
        pressedRef.current = true;
        onPointerDown?.(event);
      }}
      onPointerUp={(event) => {
        if (!pressedRef.current) event.preventDefault();
        onPointerUp?.(event);
      }}
      onPointerCancel={(event) => {
        pressedRef.current = false;
        onPointerCancel?.(event);
      }}
      onPointerLeave={(event) => {
        onPointerLeave?.(event);
        if ((scope === "modal" || scope === "nonmodal") && companion?.menuDock?.()?.matches(":focus-within")) event.preventDefault();
      }}
      onClick={(event) => {
        const touched = "pointerType" in event.nativeEvent && (event.nativeEvent.pointerType === "touch" || event.nativeEvent.pointerType === "pen");
        const began = pressedRef.current;
        pressedRef.current = false;
        if (touched && !began) event.preventDefault();
        else onClick?.(event);
      }}
      {...props}
    />
  );
}
