// spec/app/clock/index.md, "Story: Move between Clock tabs and sheets"
import { Alert, AppHeader, Button, Menu, MenuContent, MenuItem, MenuTrigger, Tabs, TabsContent, TabsList, TabsTrigger, cn, dockClearance } from "@repo/ui";
import { Effect, Exit, type ManagedRuntime, Option, Schema } from "effect";
import { AlarmClock, Ellipsis, Gauge, Globe, ListChecks, Plus, Timer, Trash2, type LucideIcon } from "lucide-react";
import { use, useMemo, useRef, useState } from "react";
import { initial, type ClockView } from "../../gen/app__clock.ts";
import { Machine as ClockViewMachine, type Tab, Schemas } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import { useMachine as useAlarms } from "../../gen/app__clock__alarms.react.ts";
import type { Machine as StopwatchMachine } from "../../gen/app__clock__stopwatch.effect.vibe";
import { useMachine as useTimers } from "../../gen/app__clock__timers.react.ts";
import { Machine as WorldMachine } from "../../gen/app__clock__world.effect.vibe";
import { useMachine as useWorld } from "../../gen/app__clock__world.react.ts";
import type { Machine as ToastsMachine } from "../../gen/app__notices__toasts.effect.vibe";
import { screenFullyVisible } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, suiteScreenMenu } from "../assistant/suite-web-screen.ts";
import { StandaloneView } from "../surface.ts";
import type { Said } from "../notices/index.vibe";
import type { Alpha } from "../runtime/ui.tsx";
import { AppBack, launcherFirstHeader, launcherInnerHeader, launcherTop } from "../shell/ui.tsx";
import { AlarmEditorSheet, type AlarmEditorOpening } from "./AlarmEditorSheet.tsx";
import { AlarmsTab } from "./AlarmsTab.tsx";
import { deleteAlarmWithUndo } from "./alarms.vibe";
import { StopwatchTab } from "./StopwatchTab.tsx";
import type { ClockResident } from "./sync.vibe";
import { TimersTab } from "./TimersTab.tsx";
import { removeTimer } from "./timers.vibe";
import { configureClockDelivery } from "./device.vibe";
import { NewTimerPage } from "./NewTimerPage.tsx";
import { useClockDelivery } from "./useClockStore.ts";
import { type CityPickerOpening, WorldClockTab, useAddCityTrigger } from "./WorldClockTab.tsx";

export interface ClockProps {
  /** Provides Clock's resident machines, stopwatch machine, and toast service. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine | StopwatchMachine | ToastsMachine | Said, unknown>;
  /** Alpha shell handle, when mounted inside the app shell. */
  alpha?: Alpha;
}

const decodeTab = Schema.decodeUnknownOption(Schemas.Tab);

const pane = { "data-screen-scrollport": "", className: cn("min-h-0 touch-pan-y overflow-y-auto", dockClearance) };

const TABS: ReadonlyArray<{ readonly value: Tab; readonly label: string; readonly icon: LucideIcon }> = [
  { value: "World", label: "World", icon: Globe },
  { value: "Alarms", label: "Alarms", icon: AlarmClock },
  { value: "Timers", label: "Timers", icon: Timer },
  { value: "Stopwatch", label: "Stopwatch", icon: Gauge },
];

const selectionTitles: Readonly<Record<Tab, string>> = {
  World: "Select cities",
  Alarms: "Select alarms",
  Timers: "Select timers",
  Stopwatch: "Select",
};

type Selection = { readonly tab: Tab; readonly ids: ReadonlyArray<number> };

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function useClockOptions(runtime: ClockProps["runtime"], clock: ClockView | undefined, ids: readonly number[], selection: Selection | undefined, deleting: boolean) {
  const standalone = use(StandaloneView) === "Clock";
  const tabsRef = useRef<HTMLDivElement>(null);
  const order = ids.join(",");
  const visit = useMemo(() => standalone && clock?.sheet.tag === "NoSheet" && !clock.ringingAlarm && !clock.ringingTimer && order && !deleting
    ? { clock, order } : undefined, [standalone, clock, order, deleting]);
  const mountedRef = useRef(visit);
  const bindTabs = (root: HTMLDivElement | null) => {
    tabsRef.current = root;
    mountedRef.current = root ? visit : undefined;
  };
  const tabLayer = clock && `clock-${clock.tab.toLowerCase()}`;
  const current = (root: HTMLDivElement) => visit !== undefined && mountedRef.current === visit && tabsRef.current === root
    && runtime.runSync(Effect.flatMap(ClockViewMachine, (machine) => machine.get())) === visit.clock;
  const options = visit && !selection ? suiteScreenMenu({
    layer: "clock-options", source: visit,
    current: (trigger) => {
      const root = tabsRef.current;
      return !!root && root.contains(trigger) && current(root);
    },
  }) : undefined;
  const select = (item: HTMLDivElement | null) => {
    if (!item || !options) return;
    return suiteScreenDestination(item, () => {
      const root = tabsRef.current;
      const menu = item.closest("[data-alpha-suite-layer='clock-options']");
      const opener = root?.querySelector("button[data-alpha-suite-control='clock-options'][aria-expanded='true']");
      if (!root || !current(root) || !menu?.id || opener?.getAttribute("aria-controls") !== menu.id || !screenFullyVisible(item)) return undefined;
      return (header) => current(root) && !item.isConnected && root.contains(header)
        && !!header.querySelector("button[data-alpha-suite-control]:enabled");
    }, visit);
  };
  const empty = useMemo(() => visit && selection?.ids.length === 0 ? { visit, selection } : undefined, [visit, selection]);
  const done = (button: HTMLButtonElement | null) => {
    if (!button || !empty) return;
    return suiteScreenDestination(button, () => {
      const root = tabsRef.current;
      if (!root || !current(root) || !root.contains(button) || !screenFullyVisible(button)) return undefined;
      return (anchor) => anchor === root && current(root) && !button.isConnected
        && !!root.querySelector("button[data-alpha-suite-control='clock-options'][aria-expanded='false']:enabled");
    }, empty);
  };
  return {
    tabsRef, bindTabs, layer: standalone && selection ? undefined : tabLayer, options,
    select: options && { ref: select, "data-alpha-suite-control": "clock-selection-empty" },
    header: standalone ? { "data-alpha-suite-layer": empty ? "clock-selection-empty" : "clock-selection", "data-alpha-suite-describe": "" } : undefined,
    done: empty ? { ref: done, "data-alpha-suite-control": tabLayer } : undefined,
  };
}

/**
 * Alpha's Clock screen: World Clock, Alarms, Timers, and Stopwatch tabs, alarm and city sheets over them, and the
 * New timer page in their place.
 * @model spec/app/clock/index.md
 */
export function Clock({ runtime, alpha }: ClockProps) {
  const view = useClockView(runtime);
  const world = useWorld(runtime);
  const alarms = useAlarms(runtime);
  const timers = useTimers(runtime);
  const state = view.state;
  const delivery = useClockDelivery(runtime);
  const worldRef = useRef<HTMLElement>(null);
  const cityOpeningRef = useRef<CityPickerOpening | undefined>(undefined);
  const alarmOpeningRef = useRef<AlarmEditorOpening | undefined>(undefined);
  const addCity = useAddCityTrigger(runtime, worldRef, cityOpeningRef);
  const [selection, setSelection] = useState<Selection>();
  const [deleting, setDeleting] = useState(false);

  const activeTab = state?.tab ?? initial.tab;
  const liveIds = useMemo<ReadonlyArray<number>>(() => {
    switch (activeTab) {
      case "World":
        return world.state?.cities ?? [];
      case "Alarms":
        return (alarms.state?.items ?? []).map((item) => item.id);
      case "Timers":
        return (timers.state?.items ?? []).map((item) => item.id);
      case "Stopwatch":
        return [];
    }
  }, [activeTab, world.state?.cities, alarms.state?.items, timers.state?.items]);

  const liveIdSet = useMemo(() => new Set(liveIds), [liveIds]);
  const activeSelection = selection !== undefined && selection.tab === activeTab && liveIds.length > 0 && state?.sheet.tag === "NoSheet"
    ? selection
    : undefined;
  const selectedIds = useMemo(
    () => new Set((activeSelection?.ids ?? []).filter((id) => liveIdSet.has(id))),
    [activeSelection, liveIdSet],
  );
  const selecting = activeSelection !== undefined;
  const selectedCount = selectedIds.size;
  const controls = useClockOptions(runtime, state, liveIds, activeSelection, deleting);

  if (!state) {
    return (
      <div aria-busy className={cn("flex min-h-0 flex-1 flex-col overflow-hidden", launcherTop)}>
        <AppHeader title="Clock" className={launcherFirstHeader} leading={alpha ? <AppBack alpha={alpha} firstPage /> : null} />
        <div className={cn("flex min-h-0 flex-1 touch-pan-y flex-col gap-4 overflow-x-hidden overflow-y-auto px-4 pt-2", dockClearance)}>
          <Tabs value={initial.tab}><ClockTabs activeTab={initial.tab} /></Tabs>
        </div>
      </div>
    );
  }

  const closeSheet = async (current?: (state: ClockView) => boolean) => {
    const closing = { type: "closeSheet" } as const;
    if (!view.can(closing)) return false;
    const opening = alarmOpeningRef.current;
    const result = await runtime.runPromiseExit(Effect.flatMap(ClockViewMachine, (machine) => machine.send(closing, current)));
    if (Exit.isFailure(result) || result.value.sheet.tag !== "NoSheet") return false;
    if (alarmOpeningRef.current === opening) alarmOpeningRef.current = undefined;
    return true;
  };

  if (state.sheet.tag === "NewTimer") return <NewTimerPage runtime={runtime} />;

  const canOpenNewAlarm = view.can({ type: "openSheet", sheet: { tag: "NewAlarm" } });
  const canOpenNewTimer = view.can({ type: "openSheet", sheet: { tag: "NewTimer" } });
  const openNewAlarm = () => {
    if (canOpenNewAlarm) void view.send({ type: "openSheet", sheet: { tag: "NewAlarm" } });
  };
  const openNewTimer = () => {
    if (canOpenNewTimer) void view.send({ type: "openSheet", sheet: { tag: "NewTimer" } });
  };
  const hasSelectableItems = state.tab !== "Stopwatch" && liveIds.length > 0;

  const enterSelection = () => {
    if (!hasSelectableItems) return;
    setSelection({ tab: state.tab, ids: [] });
  };
  const exitSelection = () => {
    setSelection(undefined);
  };
  const toggleSelect = (id: number) => {
    setSelection((current) => {
      if (current === undefined || current.tab !== state.tab) return current;
      const next = current.ids.includes(id)
        ? current.ids.filter((item) => item !== id)
        : [...current.ids, id];
      return { tab: current.tab, ids: next };
    });
  };
  const deleteSelected = async () => {
    if (deleting || selectedIds.size === 0) return;
    const ids = [...selectedIds];
    const tab = state.tab;
    setDeleting(true);
    try {
      for (const id of ids) {
        if (tab === "World") {
          await runtime.runPromiseExit(Effect.flatMap(WorldMachine, (machine) => machine.send({ type: "removeCity", cityId: id })));
        } else if (tab === "Alarms") {
          await runtime.runPromiseExit(deleteAlarmWithUndo(id));
        } else if (tab === "Timers") {
          await runtime.runPromiseExit(removeTimer(id));
        }
      }
    } finally {
      setDeleting(false);
      setSelection(undefined);
    }
  };

  return (
    <div
      ref={controls.bindTabs}
      data-alpha-suite-layer={controls.layer}
      className={cn("flex min-h-0 flex-1 flex-col overflow-hidden", launcherTop)}
    >
      {selecting ? (
        <AppHeader key="selection" {...controls.header} detail className={launcherInnerHeader}
          title={selectedCount === 0 ? selectionTitles[state.tab] : `${selectedCount} selected`}>
          <Button
            size="icon"
            variant="ghost"
            aria-label="Delete selected"
            disabled={selectedCount === 0 || deleting}
            onClick={() => { void deleteSelected(); }}
          >
            <Trash2 aria-hidden />
          </Button>
          <Button
            variant="ghost"
            className="h-11 px-3 font-semibold"
            disabled={deleting}
            {...controls.done}
            onClick={exitSelection}
          >
            Done
          </Button>
        </AppHeader>
      ) : (
        <AppHeader title="Clock" className={launcherFirstHeader} leading={alpha ? <AppBack alpha={alpha} firstPage /> : null}>
          {state.tab === "World" && (
            <Button
              ref={addCity.bind}
              size="icon"
              variant="primary"
              aria-label="Add city"
              data-alpha-suite-control="clock-add-city"
              disabled={!addCity.canOpen}
              onClick={addCity.open}
            >
              <Plus aria-hidden className="size-5" />
            </Button>
          )}
          {state.tab === "Alarms" && (
            <Button
              size="icon"
              variant="primary"
              aria-label="Add alarm"
              data-alpha-suite-control="clock-alarm-draft"
              disabled={!canOpenNewAlarm}
              onClick={openNewAlarm}
            >
              <Plus aria-hidden className="size-5" />
            </Button>
          )}
          {state.tab === "Timers" && (
            <Button
              size="icon"
              variant="primary"
              aria-label="New timer"
              data-alpha-suite-control="clock-timer-draft"
              disabled={!canOpenNewTimer}
              onClick={openNewTimer}
            >
              <Plus aria-hidden className="size-5" />
            </Button>
          )}
          {hasSelectableItems && (
            <Menu>
              <MenuTrigger asChild>
                <Button {...controls.options?.trigger} size="icon" variant="ghost" aria-label="Clock options">
                  <Ellipsis aria-hidden />
                </Button>
              </MenuTrigger>
              <MenuContent {...controls.options?.menu} align="end" sideOffset={4} alignOffset={2} className="min-w-44">
                <MenuItem {...controls.select} onSelect={enterSelection}>
                  <ListChecks aria-hidden className="size-4.5" />
                  Select
                </MenuItem>
              </MenuContent>
            </Menu>
          )}
        </AppHeader>
      )}

      <div className="flex min-h-0 flex-1 flex-col gap-4 overflow-hidden px-4 pt-2">
        {delivery ? (
          <Alert variant="warn" className="flex shrink-0 items-center justify-between gap-2">
            <span>{delivery === "exact" ? "Exact alarms off" : "Background alerts unavailable"}</span>
            {delivery === "exact" ? (
              <Button variant="ghost" size="sm" onClick={() => { void runtime.runPromise(configureClockDelivery(delivery)); }}>
                Open alarm settings
              </Button>
            ) : null}
          </Alert>
        ) : null}
        <Tabs
          className="min-h-0 flex-1"
          value={state.tab}
          onValueChange={(next) => {
            const decoded = decodeTab(next);
            if (Option.isNone(decoded)) return;
            const tab = decoded.value;
            setSelection(undefined);
            if (view.can({ type: "selectTab", tab })) void view.send({ type: "selectTab", tab });
          }}
        >
          <ClockTabs activeTab={state.tab} isDisabled={(tab) => tab !== state.tab && !view.can({ type: "selectTab", tab })} />

          <TabsContent value="World" {...pane}>
            <WorldClockTab
              runtime={runtime}
              worldRef={worldRef}
              openingRef={cityOpeningRef}
              selecting={selecting && state.tab === "World"}
              selectedIds={selectedIds}
              onToggleSelect={toggleSelect}
            />
          </TabsContent>
          <TabsContent value="Alarms" {...pane}>
            <AlarmsTab
              runtime={runtime}
              opening={alarmOpeningRef}
              selecting={selecting && state.tab === "Alarms"}
              selectedIds={selectedIds}
              onToggleSelect={toggleSelect}
            />
          </TabsContent>
          <TabsContent value="Timers" {...pane}>
            <TimersTab
              runtime={runtime}
              selecting={selecting && state.tab === "Timers"}
              selectedIds={selectedIds}
              onToggleSelect={toggleSelect}
            />
          </TabsContent>
          <TabsContent value="Stopwatch" {...pane}>
            <StopwatchTab runtime={runtime} />
          </TabsContent>
        </Tabs>

        {state.sheet.tag === "NewAlarm" && (
          <AlarmEditorSheet key="new" runtime={runtime} onClose={closeSheet} />
        )}
        {state.sheet.tag === "EditAlarm" && (
          <AlarmEditorSheet key={`edit-${state.sheet.alarmId}`} runtime={runtime} alarmId={state.sheet.alarmId}
            onClose={closeSheet} returnTabs={controls.tabsRef} opening={alarmOpeningRef} />
        )}
      </div>
    </div>
  );
}

function scrollClockTabIntoView(node: HTMLElement | null) {
  node?.scrollIntoView?.({ block: "nearest", inline: "nearest", container: "nearest" } as ScrollIntoViewOptions);
}

/** The row of Clock's tabs, drawn from the first frame so Clock opens with its frame in place. */
function ClockTabs({ activeTab, isDisabled }: { activeTab: Tab; isDisabled?: (tab: Tab) => boolean }) {
  return (
    <TabsList aria-label="Clock sections" className="w-full shrink-0 flex-nowrap touch-pan-x overflow-x-auto [scrollbar-width:none]">
      {TABS.map((item) => {
        const Icon = item.icon;
        return (
          <TabsTrigger
            key={item.value}
            value={item.value}
            ref={item.value === activeTab ? scrollClockTabIntoView : undefined}
            disabled={isDisabled?.(item.value)}
            data-alpha-suite-control={item.value === activeTab ? "" : `clock-${item.value.toLowerCase()}`}
            className="inline-flex flex-auto shrink-0 items-center justify-center gap-0.5 px-1.5 text-xs whitespace-nowrap sm:gap-1.5 sm:px-3 sm:text-sm"
          >
            <Icon aria-hidden className="size-3 shrink-0 sm:size-3.5" />
            {item.label}
          </TabsTrigger>
        );
      })}
    </TabsList>
  );
}
