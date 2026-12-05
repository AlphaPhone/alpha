// spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
import { LayerCompanion, type LayerEntry, LayerObserverProvider, PortalContainerProvider } from "@repo/ui";
import { Effect } from "effect";
import { type ComponentProps, type ReactNode, use, useCallback, useMemo, useRef, useState } from "react";
import { createPortal } from "react-dom";
import { Machine as Shell, canGoBack } from "../../gen/app__shell.effect.vibe";
import type { Alpha } from "../runtime/ui.tsx";
import { AssistantPlacement, MenuAssistantTarget } from "./menu-assistant.ts";
import { Backs } from "./shell.vibe";

export interface ShellLayerHostProps {
  /** The running shell instance receiving layer registrations and Back handoffs. */
  alpha: Alpha;
  /** The DOM element hosting portals inside the shell frame. */
  portalContainer: HTMLElement | null;
  /** Whether this renderer can offer its Ask Alpha dock inside an ordinary action menu. */
  offersMenuAssistant?: boolean;
  children: ReactNode;
}

/**
 * Contract C2 bridge: connects `@repo/ui`'s `PortalContainerProvider` and `LayerObserverProvider`
 * to shell Back routing (`ui-layer`) without duplicating explicit `Layers.Machine` registrations.
 */
export function ShellLayerHost({ alpha, portalContainer, offersMenuAssistant = false, children }: ShellLayerHostProps) {
  const stackRef = useRef<Array<{ readonly id: string; readonly dismiss: () => void; readonly active?: () => boolean }>>([]);
  const [assistantOutlets, setAssistantOutlets] = useState<readonly HTMLDivElement[]>([]);
  const onLayerChange = useCallback((entry: LayerEntry) => {
    stackRef.current = stackRef.current.filter((item) => item.id !== entry.id);
    if (entry.open) {
      stackRef.current.push({ id: entry.id, dismiss: entry.dismiss, active: entry.active });
    }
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
  }, [alpha]);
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

  return (
    <PortalContainerProvider container={portalContainer}>
      <LayerObserverProvider onLayerChange={onLayerChange}>
        <LayerCompanion value={offersMenuAssistant ? assistantOutlet : undefined}>
          <MenuAssistantTarget value={offersMenuAssistant ? assistantOutlets.at(-1) : undefined}>{children}</MenuAssistantTarget>
        </LayerCompanion>
      </LayerObserverProvider>
    </PortalContainerProvider>
  );
}

/** Keeps one mounted composer while its portal container moves within the foreground renderer. */
export function AssistantHost({ children, className, ...rest }: ComponentProps<"div">) {
  const menu = use(MenuAssistantTarget);
  const [host] = useState(() => {
    const node = document.createElement("div");
    node.style.display = "contents";
    return node;
  });
  const attach = useCallback((dock: HTMLDivElement | null) => {
    if (dock) (menu?.isConnected ? menu : dock).append(host);
  }, [host, menu]);
  return <>
    <div ref={attach} className="contents" />
    {createPortal(<AssistantPlacement value={menu === undefined ? "dock" : "menu"}>
      <div {...rest} className={menu === undefined ? className : "min-w-0"} data-alpha-assistant-in-menu={menu === undefined ? undefined : ""}>
        <LayerCompanion value={undefined}>{children}</LayerCompanion>
      </div>
    </AssistantPlacement>, host)}
  </>;
}
