import { createContext, type ComponentProps, use, useCallback, useRef, useState } from "react";
import * as MenuPrimitive from "@radix-ui/react-dropdown-menu";
import { cn } from "../lib/cn.ts";
import { LayerCompanionContext, useLayerSurface } from "../lib/layers.tsx";
import { pageMark } from "../lib/pageMark.ts";
import { floatingPanel, floatingRow } from "../lib/styles.ts";

export type MenuProps = ComponentProps<typeof MenuPrimitive.Root> & {
  /** Keeps the actions out of the screen description. */
  withheld?: boolean;
};
export type MenuTriggerProps = ComponentProps<typeof MenuPrimitive.Trigger>;
export type MenuContentProps = ComponentProps<typeof MenuPrimitive.Content> & {
  /** An enclosing container for the menu's portal. */
  container?: HTMLElement;
  /** The conversation's own footer gives way to its Ask Alpha target while this menu is open. */
  overChat?: boolean;
};
export type MenuItemProps = ComponentProps<typeof MenuPrimitive.Item> & {
  /** Marks an action that cannot be taken back, such as Delete. */
  destructive?: boolean;
};

const MenuScopeContext = createContext<"withheld" | "modal" | "nonmodal" | undefined>(undefined);

/** The actions of one thing, opened from a button: holds a `MenuTrigger` and a `MenuContent`. */
export function Menu({ modal = true, withheld = false, ...props }: MenuProps) {
  const companion = use(LayerCompanionContext);
  const beside = !withheld && companion?.menuDock !== undefined;
  const scope = withheld ? "withheld" : beside ? (modal ? "modal" : "nonmodal") : undefined;
  return <MenuScopeContext value={scope}><MenuPrimitive.Root modal={modal && !beside} {...props} /></MenuScopeContext>;
}

/** Opens the menu; pass `asChild` to use a `Button`. */
export function MenuTrigger(props: MenuTriggerProps) {
  return <MenuPrimitive.Trigger {...props} />;
}

const shield = pageMark("alpha-menu-shield");
const replacesChat = pageMark("alpha-menu-over-chat");

function shareFocus(node: HTMLElement, dock: () => HTMLElement | null) {
  const tab = (event: KeyboardEvent) => {
    if (event.defaultPrevented || event.key !== "Tab" || event.altKey || event.ctrlKey || event.metaKey) return;
    const panel = node.querySelector<HTMLElement>("[role=menu][data-state=open]");
    const bar = dock();
    if (!bar || !panel || !(event.target instanceof Element)) return;
    const inMenu = panel.contains(event.target);
    if (!inMenu && !bar.contains(event.target)) return;
    const controls = Array.from(bar.querySelectorAll<HTMLElement>(":is(button,textarea,input,a[href],[tabindex]):not(:disabled,[tabindex='-1'])"))
      .filter((item) => !item.closest("[inert]") && item.getClientRects().length && getComputedStyle(item).visibility === "visible");
    const next = inMenu ? controls.at(event.shiftKey ? -1 : 0)
      : event.target === controls.at(event.shiftKey ? 0 : -1) ? panel : undefined;
    if (!next) return;
    event.preventDefault();
    next.focus();
  };
  node.ownerDocument.addEventListener("keydown", tab, true);
  return () => node.ownerDocument.removeEventListener("keydown", tab, true);
}

/** The floating list of `MenuItem`s. Escape, a press outside and choosing an item close it. */
export function MenuContent({ align = "end", sideOffset = 0, collisionPadding = 8, container, overChat, className, ref, onPointerDownOutside, onInteractOutside, onFocusOutside, onEscapeKeyDown, children, ...props }: MenuContentProps) {
  const scope = use(MenuScopeContext);
  const companion = use(LayerCompanionContext);
  const dock = scope === "modal" || scope === "nonmodal" ? companion?.menuDock : undefined;
  const surface = useLayerSurface("MenuLayer", { container, ref, onPointerDownOutside, onInteractOutside, companion: dock });
  const [bounds, setBounds] = useState<HTMLDivElement | null>(null);
  const attach = useCallback((node: HTMLDivElement | null) => {
    if (!node || !dock || scope !== "modal") return undefined;
    const release = shield(node);
    const restore = overChat ? replacesChat(node) : undefined;
    const stop = shareFocus(node, dock);
    return () => { stop(); restore?.(); release?.(); };
  }, [dock, scope, overChat]);
  const content = (
      <MenuPrimitive.Content
        align={align}
        sideOffset={sideOffset}
        collisionPadding={collisionPadding}
        collisionBoundary={bounds ?? undefined}
        sticky={dock ? "always" : undefined}
        className={cn(floatingPanel, "flex min-w-54 flex-col", className, dock && "pointer-events-auto max-h-(--radix-dropdown-menu-content-available-height) overflow-y-auto overscroll-contain in-data-[alpha-menu-beside-sheet]:max-h-full in-data-[alpha-menu-beside-sheet]:max-w-full")}
        data-screen-scrollport={dock ? "" : undefined}
        data-alpha-menu-modal={scope === "modal" ? "" : undefined}
        {...surface.contentProps}
        {...props}
        {...(scope === "withheld" ? { "data-screen-withheld": "" } : {})}
        onFocusOutside={(event) => {
          onFocusOutside?.(event);
          if (scope === "modal") event.preventDefault();
        }}
        onEscapeKeyDown={(event) => {
          onEscapeKeyDown?.(event);
          if (dock && !event.defaultPrevented) companion?.escape(event);
        }}
      >
        {children}
      </MenuPrimitive.Content>
  );
  return (
    <MenuPrimitive.Portal container={surface.container}>
      {dock ? <div ref={attach} className="contents">
        {scope === "modal" && <div aria-hidden className="absolute inset-0 z-50 touch-none" />}
        <div ref={setBounds} className="pointer-events-none absolute top-[var(--alpha-safe-top,0px)] right-[var(--alpha-side-dock-width,0px)] bottom-[var(--alpha-menu-bottom,var(--alpha-dock-clearance,0px))] left-0 z-dialog in-data-[alpha-menu-beside-sheet]:flex in-data-[alpha-menu-beside-sheet]:items-start in-data-[alpha-menu-beside-sheet]:justify-end in-data-[alpha-menu-beside-sheet]:p-2 in-data-[alpha-menu-beside-sheet]:[&>div]:contents">
          {content}
        </div>
      </div> : content}
    </MenuPrimitive.Portal>
  );
}

/**
 * One action of a menu; an icon before its words is decorative. A pointer release can choose the action only if
 * the press began on that item. The menu may open before the pointer that pressed its trigger is released.
 */
export function MenuItem({ destructive = false, className, onPointerDown, onPointerUp, onPointerCancel, onPointerMove, onPointerLeave, onClick, ...props }: MenuItemProps) {
  const pressedRef = useRef(false);
  const scope = use(MenuScopeContext);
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
      onPointerMove={(event) => {
        onPointerMove?.(event);
        if (!event.buttons && event.pointerType === "mouse" && (scope === "modal" || scope === "nonmodal") && companion?.menuDock?.()?.matches(":focus-within")) event.preventDefault();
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
