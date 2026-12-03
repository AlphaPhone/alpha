// spec/app/themes/index.md, "Story: Switch curated full-OS theme packs and navigation mode atomically"
import { NAV_MODES, getThemePack } from "@repo/design-system";
import { Banner, Button, ListGroup, ListRow, SettingsPage, Spinner, StatusDot } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { Check, Layers, Navigation, RotateCcw } from "lucide-react";
import type { Machine } from "../../gen/app__themes.effect.vibe";
import { useMachine } from "../../gen/app__themes.react.ts";
import { From } from "../runtime/index.vibe";
import { ID_TO_SPEC_NAV, SPEC_PACK_TO_ID } from "./bridge.ts";
import { ThemePackPicker } from "./ThemePackPicker.tsx";

interface AppearancePageProps {
  /** Runtime providing the `app__themes` state machine. */
  readonly runtime: ManagedRuntime.ManagedRuntime<Machine, unknown>;
  /** Navigates back to the parent Settings page when mounted inside Settings. */
  readonly onBack?: () => void;
  /** Accessible back label matching Settings conventions. */
  readonly backLabel?: string;
}

/**
 * Stock-feeling Android 17 Settings screen for 1-tap full-OS OKLCH theme packs and
 * toggleable gesture navigation policy (Stock Recents vs Focused Home + Back).
 * @model spec/app/themes/index.md
 */
export function AppearancePage({ runtime, onBack, backLabel = "Back to Settings" }: AppearancePageProps) {
  const { state, can, send } = useMachine(runtime);

  if (state === undefined) {
    return (
      <SettingsPage title="Appearance" onBack={onBack} backLabel={backLabel}>
        <div className="flex items-center justify-center py-12">
          <Spinner label="Loading appearance" />
        </div>
      </SettingsPage>
    );
  }

  const activePackMeta = getThemePack(SPEC_PACK_TO_ID[state.activePack]);
  const canResetTheme = can({ type: "chooseTheme", pack: "InkDark" }, From.owner);
  const canResetNav = can({ type: "chooseNavMode", mode: "StockRecents" }, From.owner);
  const showReset = canResetTheme || canResetNav;

  const handleReset = () => {
    if (canResetTheme) void send({ type: "chooseTheme", pack: "InkDark" }, From.owner);
    if (canResetNav) void send({ type: "chooseNavMode", mode: "StockRecents" }, From.owner);
  };

  return (
    <SettingsPage
      title="Appearance"
      onBack={onBack}
      backLabel={backLabel}
      actions={showReset ? (
        <Button
          data-theme-reset=""
          variant="ghost"
          size="sm"
          onClick={handleReset}
        >
          <RotateCcw aria-hidden className="size-4" />
          Reset
        </Button>
      ) : undefined}
    >
      <div className="flex flex-col gap-5">
        {state.themeStatus === "ApplyFailed" ? (
          <Banner data-theme-error="" variant="warn">
            <p className="text-sm leading-normal text-foreground">
              Could not switch system overlays. Kept {activePackMeta.name}.
            </p>
          </Banner>
        ) : null}

        {state.navStatus === "ApplyFailed" ? (
          <Banner data-nav-error="" variant="warn">
            <p className="text-sm leading-normal text-foreground">
              Could not update navigation overlay. Kept current navigation mode.
            </p>
          </Banner>
        ) : null}

        <section aria-label="Theme packs" className="flex flex-col gap-2.5">
          <div className="flex items-center justify-between px-1">
            <h2 className="text-caption font-medium text-muted-foreground">Theme packs</h2>
            <span className="text-xs text-muted-foreground">{activePackMeta.name}</span>
          </div>
          <ThemePackPicker
            activePack={state.activePack}
            pendingPack={state.pendingPack}
            applying={state.applyingTheme}
            onSelect={(pack) => {
              if (can({ type: "chooseTheme", pack }, From.owner)) {
                void send({ type: "chooseTheme", pack }, From.owner);
              }
            }}
          />
        </section>

        <ListGroup heading="Overlay scope">
          <ListRow
            title="System RRO overlays"
            detail={state.osOverlaysAvailable
              ? "SystemUI, Launcher3, Settings, and framework-res"
              : "Alpha app tokens active (OS overlays unavailable on this host)"}
            leading={<Layers />}
            trailing={
              <StatusDot
                status={state.osOverlaysAvailable ? "ok" : "off"}
                label={state.osOverlaysAvailable ? "Full OS" : "App only"}
              />
            }
          />
        </ListGroup>

        <ListGroup heading="Navigation">
          {NAV_MODES.map((mode) => {
            const specMode = ID_TO_SPEC_NAV[mode.id];
            const selected = specMode === state.activeNav;
            const pending = state.applyingNav && specMode === state.pendingNav;
            const maySelect = can({ type: "chooseNavMode", mode: specMode }, From.owner);
            return (
              <ListRow
                key={mode.id}
                data-nav-mode-option={mode.id}
                title={mode.name}
                detail={mode.summary}
                leading={<Navigation />}
                selected={selected}
                disabled={!maySelect && !selected}
                onClick={maySelect ? () => void send({ type: "chooseNavMode", mode: specMode }, From.owner) : undefined}
                trailing={
                  pending ? (
                    <Spinner size="sm" label="Updating navigation" />
                  ) : selected ? (
                    <Check aria-hidden className="size-4 text-primary" />
                  ) : undefined
                }
              />
            );
          })}
        </ListGroup>
      </div>
    </SettingsPage>
  );
}
