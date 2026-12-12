import { createContext, type ComponentProps, type ContextType, use, useRef } from "react";
import * as MenuPrimitive from "@radix-ui/react-dropdown-menu";
import { cn } from "../lib/cn.ts";
import { LayerCompanionContext, useLayerSurface } from "../lib/layers.tsx";
import { floatingPanel, floatingRow } from "../lib/styles.ts";

export type MenuProps = ComponentProps<typeof MenuPrimitive.Root> & {
  /** Keeps the actions and the companion out of the screen description. */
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

type MenuPresentation = { readonly kind: "withheld" }
  | { readonly kind: "companion"; readonly modal: boolean; readonly dock: NonNullable<ContextType<typeof LayerCompanionContext>> };

const MenuPresentationContext = createContext<MenuPresentation | undefined>(undefined);

/** The actions of one thing, opened from a button: holds a `MenuTrigger` and a `MenuContent`. */
export function Menu({ modal = true, withheld = false, ...props }: MenuProps) {
  const dock = use(LayerCompanionContext);
  const presentation = withheld ? { kind: "withheld" as const }
    : dock === undefined ? undefined : { kind: "companion" as const, modal, dock };
  return <MenuPresentationContext value={presentation}><MenuPrimitive.Root modal={modal} {...props} /></MenuPresentationContext>;
}

/** Opens the menu; pass `asChild` to use a `Button`. */
export function MenuTrigger(props: MenuTriggerProps) {
  const presentation = use(MenuPresentationContext);
  return <MenuPrimitive.Trigger {...(presentation?.kind === "companion" ? { "aria-haspopup": "dialog" as const } : {})} {...props} />;
}

/** The floating list of `MenuItem`s. Escape, a press outside and choosing an item close it. */
export function MenuContent({ align = "end", sideOffset = 0, collisionPadding = 8, container, className, ref, onPointerDownOutside, onInteractOutside, onEscapeKeyDown, onKeyDownCapture, children, ...props }: MenuContentProps) {
  const surface = useLayerSurface("MenuLayer", { container, ref, onPointerDownOutside, onInteractOutside });
  const presentation = use(MenuPresentationContext);
  const companion = presentation?.kind === "companion" ? presentation : undefined;
  const attach = companion?.dock.attach;
  return (
    <MenuPrimitive.Portal container={surface.container}>
      <MenuPrimitive.Content
        align={align}
        sideOffset={sideOffset}
        collisionPadding={collisionPadding}
        className={cn(floatingPanel, "flex min-w-54 flex-col", className, companion && "max-h-(--radix-dropdown-menu-content-available-height) w-80 min-w-0 max-w-(--radix-dropdown-menu-content-available-width) overflow-y-auto")}
        {...surface.contentProps}
        {...props}
        {...(companion === undefined ? {} : { role: "dialog", "aria-modal": companion.modal, "aria-orientation": undefined, "data-alpha-menu-dialog": "" })}
        {...(presentation?.kind === "withheld" ? { "data-screen-withheld": "" } : {})}
        onEscapeKeyDown={(event) => {
          onEscapeKeyDown?.(event);
          if (!event.defaultPrevented) companion?.dock.escape(event);
        }}
        onKeyDownCapture={(event) => {
          onKeyDownCapture?.(event);
          if (!companion || event.defaultPrevented || event.key !== "Tab" || event.shiftKey || event.altKey || event.ctrlKey || event.metaKey) return;
          const { target, currentTarget } = event;
          if (target !== currentTarget && !(target instanceof Element && target.closest('[role="menu"]')?.parentElement === currentTarget)) return;
          const controls = currentTarget.querySelectorAll<HTMLElement>(":scope > [data-alpha-menu-dock] :is(button,textarea,input,a):not(:disabled):not([tabindex='-1'])");
          const first = Array.from(controls).find((control) => control.getClientRects().length > 0 && getComputedStyle(control).visibility === "visible");
          if (first === undefined) return;
          event.preventDefault();
          first.focus();
        }}
      >
        {companion === undefined ? children : <>
          <div role="menu" aria-label={props["aria-label"] ?? "Actions"} data-alpha-menu-actions="" className="flex min-h-11 flex-col overflow-y-auto overscroll-contain"
            onKeyDown={(event) => { if (event.key === "Tab") event.stopPropagation(); }}>{children}</div>
          <div ref={attach} data-alpha-menu-dock="" className="shrink-0" onKeyDown={(event) => event.stopPropagation()} />
        </>}
      </MenuPrimitive.Content>
    </MenuPrimitive.Portal>
  );
}

/**
 * One action of a menu; an icon before its words is decorative. A pointer release can choose the action only if
 * the press began on that item. The menu may open before the pointer that pressed its trigger is released.
 */
export function MenuItem({ destructive = false, className, onPointerDown, onPointerUp, onPointerCancel, onPointerLeave, onClick, ...props }: MenuItemProps) {
  const pressedRef = useRef(false);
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
        const dialog = event.currentTarget.closest("[data-alpha-menu-dialog]");
        if (dialog?.querySelector(":scope > [data-alpha-menu-dock]:focus-within")) event.preventDefault();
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
