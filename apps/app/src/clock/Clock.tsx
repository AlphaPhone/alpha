// spec/app/clock/index.md, "Story: Move between Clock tabs and sheets"
import { Alert, Button, Tabs, TabsContent, TabsList, TabsTrigger, cn, dockClearance } from "@repo/ui";
import { Effect, Exit, type ManagedRuntime, Option, Schema } from "effect";
import { AlarmClock, Gauge, Globe, Timer, type LucideIcon } from "lucide-react";
import { useRef } from "react";
import { initial, type ClockView } from "../../gen/app__clock.ts";
import { Machine as ClockViewMachine, type Tab, Schemas } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import type { Machine as StopwatchMachine } from "../../gen/app__clock__stopwatch.effect.vibe";
import type { Machine as ToastsMachine } from "../../gen/app__notices__toasts.effect.vibe";
import type { Said } from "../notices/index.vibe";
import { AlarmEditorSheet, type AlarmEditorOpening } from "./AlarmEditorSheet.tsx";
import { AlarmsTab } from "./AlarmsTab.tsx";
import { StopwatchTab } from "./StopwatchTab.tsx";
import type { ClockResident } from "./sync.vibe";
import { TimersTab } from "./TimersTab.tsx";
import { configureClockDelivery } from "./device.vibe";
import { NewTimerPage } from "./NewTimerPage.tsx";
import { useClockDelivery } from "./useClockStore.ts";
import { WorldClockTab } from "./WorldClockTab.tsx";

export interface ClockProps {
  /** Provides Clock's resident machines, stopwatch machine, and toast service. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine | StopwatchMachine | ToastsMachine | Said, unknown>;
}

const decodeTab = Schema.decodeUnknownOption(Schemas.Tab);

const pane = { "data-screen-scrollport": "", className: cn("min-h-0 touch-pan-y overflow-y-auto", dockClearance) };

const TABS: ReadonlyArray<{ readonly value: Tab; readonly label: string; readonly icon: LucideIcon }> = [
  { value: "World", label: "World", icon: Globe },
  { value: "Alarms", label: "Alarms", icon: AlarmClock },
  { value: "Timers", label: "Timers", icon: Timer },
  { value: "Stopwatch", label: "Stopwatch", icon: Gauge },
];

/**
 * Alpha's Clock screen: World Clock, Alarms, Timers, and Stopwatch tabs, alarm and city sheets over them, and the
 * New timer page in their place.
 * @model spec/app/clock/index.md
 */
export function Clock({ runtime }: ClockProps) {
  const view = useClockView(runtime);
  const state = view.state;
  const delivery = useClockDelivery(runtime);
  const tabsRef = useRef<HTMLDivElement>(null);
  const alarmOpeningRef = useRef<AlarmEditorOpening | undefined>(undefined);
  if (!state) return <div aria-busy className={cn("flex min-h-0 flex-1 touch-pan-y flex-col gap-4 overflow-x-hidden overflow-y-auto px-4 pt-2", dockClearance)}><Tabs value={initial.tab}><ClockTabs activeTab={initial.tab} /></Tabs></div>;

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

  return (
    <div className="flex min-h-0 flex-1 flex-col gap-4 overflow-x-hidden overflow-y-auto px-4 pt-2">
      {delivery ? (
        <Alert variant="warn" className="flex items-center justify-between gap-2">
          <span>{delivery === "notifications" ? "Notifications off" : delivery === "exact" ? "Exact alarms off" : "Background alerts unavailable"}</span>
          {delivery === "notifications" || delivery === "exact" ? (
            <Button variant="ghost" size="sm" onClick={() => { void runtime.runPromise(configureClockDelivery(delivery)); }}>
              {delivery === "notifications" ? "Allow notifications" : "Open alarm settings"}
            </Button>
          ) : null}
        </Alert>
      ) : null}
      <Tabs
        ref={tabsRef}
        className="min-h-0 flex-1"
        value={state.tab}
        data-alpha-suite-layer={`clock-${state.tab.toLowerCase()}`}
        onValueChange={(next) => {
          const decoded = decodeTab(next);
          if (Option.isNone(decoded)) return;
          const tab = decoded.value;
          if (view.can({ type: "selectTab", tab })) void view.send({ type: "selectTab", tab });
        }}
      >
        <ClockTabs activeTab={state.tab} isDisabled={(tab) => tab !== state.tab && !view.can({ type: "selectTab", tab })} />

        <TabsContent value="World" {...pane}>
          <WorldClockTab runtime={runtime} />
        </TabsContent>
        <TabsContent value="Alarms" {...pane}>
          <AlarmsTab runtime={runtime} opening={alarmOpeningRef} />
        </TabsContent>
        <TabsContent value="Timers" {...pane}>
          <TimersTab runtime={runtime} />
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
          onClose={closeSheet} returnTabs={tabsRef} opening={alarmOpeningRef} />
      )}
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
