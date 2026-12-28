import { createContext, type ReactNode, type Ref, use, useCallback, useId, useRef, useSyncExternalStore } from "react";

/** The kind of floating layer registered with the host shell. */
export type LayerKind = "SheetLayer" | "DialogLayer" | "MenuLayer";

/** An open or closing floating layer reported to `LayerObserverProvider`. */
export interface LayerEntry {
  id: string;
  kind: LayerKind;
  open: boolean;
  dismiss: () => void;
  active?: () => boolean;
  /** The shell page behind this menu must not be focusable through the assistant's shared focus scope. */
  shieldsPage?: boolean;
  /** Grip-bearing panel, so its host can route a drag through this same layer's dismissal. */
  sheet?: HTMLElement;
}

/** Receives open and close notifications for floating layers. */
export type LayerObserver = (entry: LayerEntry) => void;

export interface PortalContainerProviderProps {
  /** DOM element portals mount into instead of `document.body`. */
  container?: HTMLElement | null;
  children: ReactNode;
}

export interface LayerObserverProviderProps {
  /** Called whenever a Dialog, Sheet, Menu, Select, or drawer mounts or unmounts. */
  onLayerChange?: LayerObserver;
  children: ReactNode;
}

const PortalContainerContext = createContext<HTMLElement | undefined>(undefined);
const LayerObserverContext = createContext<LayerObserver | undefined>(undefined);

/** An optional dock that the product can place inside a layer's focus scope. */
export const LayerCompanionContext = createContext<{
  readonly attach: (node: HTMLDivElement | null) => (() => void) | undefined;
  readonly escape: (event: KeyboardEvent) => void;
  readonly menuDock?: () => HTMLElement | null;
} | undefined>(undefined);

/** A dialog or sheet hosts its own assistant. Its menus keep focus inside the layer. */
export function LayerContents({ children }: { children: ReactNode }) {
  const companion = use(LayerCompanionContext);
  const nested = companion?.menuDock ? { attach: companion.attach, escape: companion.escape } : companion;
  return <LayerCompanionContext value={nested}>{children}</LayerCompanionContext>;
}

/** Provides the portal mount target for floating `@repo/ui` surfaces. */
export function PortalContainerProvider({ container, children }: PortalContainerProviderProps) {
  return <PortalContainerContext value={container ?? undefined}>{children}</PortalContainerContext>;
}

/** Returns the portal mount target supplied by `PortalContainerProvider`, if any. */
export function usePortalContainer(): HTMLElement | undefined {
  return use(PortalContainerContext);
}

/** Observes open and close transitions of floating `@repo/ui` layers. */
export function LayerObserverProvider({ onLayerChange, children }: LayerObserverProviderProps) {
  return <LayerObserverContext value={onLayerChange}>{children}</LayerObserverContext>;
}

const dialogs: HTMLElement[] = [];
const dialogWatchers = new Set<() => void>();

/** Adds or removes the element of an open dialog layer, in the order the dialogs opened, and tells whoever watches. */
function drawDialog(node: HTMLElement, open: boolean) {
  const at = dialogs.indexOf(node);
  if (open && at < 0) dialogs.push(node);
  else if (!open && at >= 0) dialogs.splice(at, 1);
  else return;
  for (const watcher of dialogWatchers) watcher();
}

function watchDialogs(watcher: () => void) {
  dialogWatchers.add(watcher);
  return () => { dialogWatchers.delete(watcher); };
}

const dialogOnTop = () => dialogs.at(-1);
const noDialog = () => undefined;

/** The element of the dialog layer drawn last of those still open, which a toast shown over a dialog is drawn into. */
export function useDialogOnTop(): HTMLElement | undefined {
  return useSyncExternalStore(watchDialogs, dialogOnTop, noDialog);
}

/** Returns true when an event target lies inside a `ToastRegion`. */
function isInToastRegion(target: EventTarget | null): boolean {
  return target instanceof Element && target.closest("[data-alpha-toast-region]") !== null;
}

/** Assigns a DOM node to a forwarded React ref and returns any cleanup callback. */
function assignRef<T>(ref: Ref<T> | undefined, node: T | null): (() => void) | undefined {
  if (!ref) return undefined;
  if (typeof ref === "function") {
    const cleanup = ref(node);
    return typeof cleanup === "function" ? cleanup : undefined;
  }
  ref.current = node;
  return () => { ref.current = null; };
}

/** Registers a mounted layer element with `LayerObserverProvider` and merges an optional forwarded ref. */
export function useLayerRef<T extends HTMLElement>(kind: LayerKind, forwarded?: Ref<T>): (node: T | null) => void {
  const id = useId();
  const onLayerChange = use(LayerObserverContext);
  const activeRef = useRef<{ node: T; dismiss: () => void; cleanup?: () => void } | null>(null);
  return useCallback((node: T | null) => {
    const current = activeRef.current;
    if (node === current?.node) return;
    if (current) {
      activeRef.current = null;
      if (kind === "DialogLayer") drawDialog(current.node, false);
      onLayerChange?.({ id, kind, open: false, dismiss: current.dismiss });
      current.cleanup?.();
    }
    if (!node) {
      assignRef(forwarded, null);
      return;
    }
    const cleanup = assignRef(forwarded, node);
    const dismiss = () => {
      const event = new KeyboardEvent("keydown", { key: "Escape", bubbles: true, cancelable: true });
      node.dispatchEvent(event);
    };
    activeRef.current = { node, dismiss, cleanup };
    if (kind === "DialogLayer") drawDialog(node, true);
    const sheet = node.hasAttribute("data-alpha-sheet") ? node : undefined;
    const shieldsPage = kind === "MenuLayer" && node.hasAttribute("data-alpha-menu-modal");
    onLayerChange?.({ id, kind, open: true, dismiss, active: () => node.isConnected, sheet, shieldsPage });
  }, [id, kind, onLayerChange, forwarded]);
}

type OutsideEvent = { target: EventTarget | null; detail?: { originalEvent: Event }; preventDefault: () => void };

/** Returns portal container, layer-observer ref, and toast-safe outside-interaction handlers for a Radix floating surface. */
export function useLayerSurface<T extends HTMLElement, P extends OutsideEvent = OutsideEvent, I extends OutsideEvent = OutsideEvent>(
  kind: LayerKind,
  options: {
    container?: HTMLElement;
    ref?: Ref<T>;
    companion?: () => HTMLElement | null;
    onPointerDownOutside?: (event: P) => void;
    onInteractOutside?: (event: I) => void;
  },
) {
  const defaultContainer = usePortalContainer();
  const contentRef = useRef<T | null>(null);
  const insideEventsRef = useRef(new WeakSet<Event>());
  const rememberPointer = useCallback((event: PointerEvent) => { insideEventsRef.current.add(event); }, []);
  const register = useLayerRef(kind, options.ref);
  const ref = useCallback((node: T | null) => {
    contentRef.current?.removeEventListener("pointerdown", rememberPointer, true);
    contentRef.current = node;
    node?.addEventListener("pointerdown", rememberPointer, true);
    register(node);
  }, [register, rememberPointer]);
  const isInside = ({ target, detail }: OutsideEvent) => (target instanceof Node && (contentRef.current?.contains(target) || options.companion?.()?.contains(target)))
    || (detail !== undefined && insideEventsRef.current.has(detail.originalEvent));
  return {
    container: options.container ?? defaultContainer,
    contentProps: {
      ref,
      onPointerDownOutside: (event: P) => {
        if (isInside(event) || isInToastRegion(event.target)) event.preventDefault();
        options.onPointerDownOutside?.(event);
      },
      onInteractOutside: (event: I) => {
        if (isInside(event) || isInToastRegion(event.target)) event.preventDefault();
        options.onInteractOutside?.(event);
      },
    },
  };
}
