// spec/app/playStore/index.md, "Story: Install Sandboxed Google Play in strict verified order"; spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically"
import { ListGroup, SettingsNavRow } from "@repo/ui";
import { Layer } from "effect";
import { Package, Palette } from "lucide-react";
import { useCallback } from "react";
import { useMachineSelector } from "../../gen/app__shell__layers.react.ts";
import { type Layers as LayersState, listed } from "../../gen/app__shell__layers.ts";
import { PlayStorePage, livePlayStoreBridge, playStore } from "../play-store/index.tsx";
import { together } from "../runtime/index.vibe";
import { area, type Resident, type Shown } from "../runtime/ui.tsx";
import { closeLayer, openLayer } from "../shell/index.vibe";
import { AppearancePage, liveThemeBridge, themes } from "../themes/index.tsx";

const APPEARANCE_LAYER = "settings-appearance";
const PLAY_STORE_LAYER = "settings-play-store";

const playStoreMachine = Layer.provideMerge(playStore, livePlayStoreBridge);
const themesMachine = Layer.provideMerge(themes, liveThemeBridge);
const osExtensionsMachines = together(playStoreMachine, themesMachine);

type OsExtensionsProps = Shown<Layer.Success<typeof osExtensionsMachines> | Resident>;

/**
 * Settings top-page rows and full-screen sub-layers wiring Alpha OS Theme Packs / Navigation
 * Policy and 1-tap Sandboxed Google Play into Settings.
 */
function OsExtensionsSlot({ runtime, alpha }: OsExtensionsProps) {
  const appearanceOpen = useMachineSelector(
    alpha.runtime,
    useCallback((layers: LayersState | undefined) => layers !== undefined && listed(layers, APPEARANCE_LAYER), []),
  );
  const playStoreOpen = useMachineSelector(
    alpha.runtime,
    useCallback((layers: LayersState | undefined) => layers !== undefined && listed(layers, PLAY_STORE_LAYER), []),
  );

  const closePanel = useCallback((layerId: string) => {
    alpha.taking(`layer:${layerId}`, () => Promise.resolve(false));
    void alpha.runtime.runPromiseExit(closeLayer(layerId));
  }, [alpha]);

  const openPanel = useCallback((layerId: string) => {
    alpha.taking(`layer:${layerId}`, () => {
      closePanel(layerId);
      return Promise.resolve(true);
    });
    void alpha.runtime.runPromiseExit(openLayer(layerId, "SheetLayer", true));
  }, [alpha, closePanel]);

  return (
    <>
      <ListGroup heading="Alpha OS">
        <SettingsNavRow
          title="Appearance"
          detail="Theme packs and navigation"
          icon={<Palette />}
          data-settings-row="appearance"
          onOpen={() => openPanel(APPEARANCE_LAYER)}
        />
        <SettingsNavRow
          title="Google Play"
          detail="Sandboxed apps via GmsCompat"
          icon={<Package />}
          data-settings-row="play-store"
          onOpen={() => openPanel(PLAY_STORE_LAYER)}
        />
      </ListGroup>
      {appearanceOpen ? (
        <div
          data-settings-extension="appearance"
          className="fixed inset-0 z-50 flex flex-col overflow-y-auto overscroll-contain bg-background text-foreground motion-safe:animate-rise"
        >
          <AppearancePage runtime={runtime} onBack={() => closePanel(APPEARANCE_LAYER)} />
        </div>
      ) : null}
      {playStoreOpen ? (
        <div
          data-settings-extension="play-store"
          className="fixed inset-0 z-50 flex flex-col overflow-y-auto overscroll-contain bg-background text-foreground motion-safe:animate-rise"
        >
          <PlayStorePage runtime={runtime} onBack={() => closePanel(PLAY_STORE_LAYER)} />
        </div>
      ) : null}
    </>
  );
}

/** Lazily mounted Settings slot providing Appearance (Theme Packs + Nav Mode) and Sandboxed Google Play. */
export default area(osExtensionsMachines, OsExtensionsSlot);
