// spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
import { LayerCompanionContext, type LayerEntry, LayerObserverProvider, PortalContainerProvider } from "@repo/ui";
import { Effect } from "effect";
import { type ComponentProps, type ReactNode, use, useCallback, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { Machine as Shell, canGoBack } from "../../gen/app__shell.effect.vibe";
import type { Alpha } from "../runtime/ui.tsx";
import { LayerAssistantTarget } from "./layer-assistant.ts";
import { Backs } from "./shell.vibe";
import { watchSheetDrag } from "./sheet-drag.vibe";

export interface ShellLayerHostProps {
  /** The running shell instance receiving layer registrations and Back handoffs. */
  alpha: Alpha;
  /** The DOM element hosting portals inside the shell frame. */
  portalContainer: HTMLElement | null;
  /** Whether this renderer can offer its Ask Alpha dock inside an ordinary layer. */
  offersLayerAssistant?: boolean;
  onMenuShieldChange?: (covered: boolean) => void;
  children: ReactNode;
}

/**
 * Contract C2 bridge: connects `@repo/ui`'s `PortalContainerProvider` and `LayerObserverProvider`
 * to shell Back routing (`ui-layer`) without duplicating explicit `Layers.Machine` registrations.
 */
export function ShellLayerHost({ alpha, portalContainer, offersLayerAssistant = false, onMenuShieldChange, children }: ShellLayerHostProps) {
  const stackRef = useRef<LayerEntry[]>([]);
  const stopDragRef = useRef<(() => void) | undefined>(undefined);
  const [assistantOutlets, setAssistantOutlets] = useState<readonly HTMLDivElement[]>([]);
  const onLayerChange = useCallback((entry: LayerEntry) => {
    stackRef.current = stackRef.current.filter((item) => item.id !== entry.id);
    if (entry.open) stackRef.current.push(entry);
    onMenuShieldChange?.(stackRef.current.some((layer) => layer.shieldsPage));
    stopDragRef.current?.();
    const front = stackRef.current.at(-1);
    stopDragRef.current = front?.sheet
      ? watchSheetDrag(front.sheet, () => stackRef.current.at(-1) === front, front.dismiss)
      : undefined;
    alpha.taking("ui-layer", () => {
      while (stackRef.current.length > 0) {
        const top = stackRef.current.at(-1);
        if (!top) break;
        if (top.active && !top.active()) {
          stackRef.current.pop();
          continue;
        }
        top.dismiss();
        return Promise.resolve(true);
      }
      return Promise.resolve(false);
    });
  }, [alpha, onMenuShieldChange]);
  const assistantOutlet = useMemo(() => ({
    attach: (node: HTMLDivElement | null) => {
      if (!node) return undefined;
      setAssistantOutlets((outlets) => [...outlets.filter((outlet) => outlet !== node), node]);
      return () => { setAssistantOutlets((outlets) => outlets.filter((outlet) => outlet !== node)); };
    },
    escape: (event: KeyboardEvent) => {
      const state = alpha.runtime.runSyncExit(Effect.flatMap(Shell, (shell) => shell.get()));
      if (state._tag === "Failure" || state.value.assistant === "Bar" || !canGoBack(state.value)) return;
      event.preventDefault();
      const route = state.value.route;
      const lower = Effect.flatMap(Shell, (shell) => Effect.asVoid(shell.send({ type: "goBack" }, (now) => now.route === route)));
      void alpha.runtime.runPromiseExit(Effect.flatMap(Backs, (backs) => Effect.flatMap(backs.take("assistant"), (taken) => taken ? Effect.void : lower)));
    },
  }), [alpha]);
  const companion = useMemo(() => {
    if (!offersLayerAssistant) return undefined;
    if (!portalContainer || !alpha.slot("assistant")) return assistantOutlet;
    return {
      ...assistantOutlet,
      menuDock: () => portalContainer.parentElement?.querySelector<HTMLElement>(
        "[data-alpha-assistant-host]:not([hidden],[inert],[data-alpha-assistant-in-layer]) [data-alpha-detent]:not([inert])",
      ) ?? null,
    };
  }, [alpha, assistantOutlet, offersLayerAssistant, portalContainer]);

  return (
    <PortalContainerProvider container={portalContainer}>
      <LayerObserverProvider onLayerChange={onLayerChange}>
        <LayerCompanionContext value={companion}>
          <LayerAssistantTarget value={offersLayerAssistant ? assistantOutlets.at(-1) : undefined}>{children}</LayerAssistantTarget>
        </LayerCompanionContext>
      </LayerObserverProvider>
    </PortalContainerProvider>
  );
}

/** Keeps one mounted composer while its portal container moves within the foreground renderer. */
export function AssistantHost({ children, className, ...rest }: ComponentProps<"div">) {
  const layer = use(LayerAssistantTarget);
  const [host] = useState(() => {
    const node = document.createElement("div");
    node.style.display = "contents";
    return node;
  });
  const attach = useCallback((dock: HTMLDivElement | null) => {
    if (dock) (layer?.isConnected ? layer : dock).append(host);
  }, [host, layer]);
  return <>
    <div ref={attach} className="contents" />
    {createPortal(<div {...rest} className={layer === undefined ? className : "min-w-0"} data-alpha-assistant-in-layer={layer === undefined ? undefined : ""}>
      <LayerCompanionContext value={undefined}>{children}</LayerCompanionContext>
    </div>, host)}
  </>;
}
