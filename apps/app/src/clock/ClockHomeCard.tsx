// spec/app/clock/alarms.md, "Story: Manage my alarms"; spec/app/clock/timers.md, "Story: Run multiple countdown timers"
import { Card, CardTitle, cn, focusRing } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import type { Machine as ClockViewMachine, Tab } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import { useMachine as useAlarms } from "../../gen/app__clock__alarms.react.ts";
import { useMachine as useTimers } from "../../gen/app__clock__timers.react.ts";
import type { Timer } from "../../gen/app__clock__timers.ts";
import { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import { nextUpcomingAlarm } from "./alarms.vibe";
import { alarmMetaOf, timerMetaOf } from "./records.ts";
import type { ClockResident } from "./sync.vibe";
import { formatAlarmCountdown, formatAlarmTime, formatTimerDuration } from "./time.ts";
import { liveRemainingMs } from "./timers.vibe";
import { useClockMeta, useClockReading } from "./useClockStore.ts";

export interface ClockHomeCardProps {
  /** Provides Clock's resident machines and the shell machine. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine | ShellMachine, unknown>;
}

/** The card's face: its title and a line of detail, on a button that opens Clock. */
function CardButton({ label, title, detail, detailClass, onOpen }: { label: string; title: string; detail: string; detailClass: string; onOpen: () => void }) {
  return (
    <Card asChild className="min-w-64 snap-start">
      <button type="button" className={cn(focusRing, "text-left")} aria-label={label} onClick={onOpen}>
        <CardTitle>{title}</CardTitle>
        <span className={detailClass}>{detail}</span>
      </button>
    </Card>
  );
}

/** A running or ringing timer, drawn again only as the seconds it shows change. */
function TimerCard({ runtime, timer, title, onOpen }: ClockHomeCardProps & { timer: Timer; title: string; onOpen: () => void }) {
  const summary = useClockReading(runtime, (now) => timer.status === "Ringing" ? "Time's up" : formatTimerDuration(liveRemainingMs(timer, now > 0 ? now : timer.startedAt)));
  return <CardButton label={`Clock timer: ${title} ${summary}`} title={title} detail={summary} detailClass="font-mono text-sm tabular-nums text-muted-foreground" onOpen={onOpen} />;
}

/** The next alarm, drawn again only as the minutes until it change. */
function AlarmCard({ runtime, at, timeText, title, onOpen }: ClockHomeCardProps & { at: number; timeText: string; title: string; onOpen: () => void }) {
  const detail = useClockReading(runtime, (now) => (now > 0 ? `${timeText} · ${formatAlarmCountdown(at, now)}` : timeText));
  return <CardButton label={`Clock alarm: ${timeText}`} title={title} detail={detail} detailClass="text-sm tabular-nums text-muted-foreground" onOpen={onOpen} />;
}

/** Compact Home card surfacing a live running/ringing timer or the next upcoming alarm. */
export function ClockHomeCard({ runtime }: ClockHomeCardProps) {
  const alarmsState = useAlarms(runtime).state;
  const timersState = useTimers(runtime).state;
  const view = useClockView(runtime);
  const meta = useClockMeta(runtime);

  const openClockTab = (tab: Tab) => {
    void runtime.runPromise(
      Effect.gen(function* () {
        if (view.can({ type: "selectTab", tab })) yield* Effect.ignore(Effect.promise(() => view.send({ type: "selectTab", tab })));
        const shell = yield* ShellMachine;
        yield* Effect.ignore(shell.receive({ type: "openView", view: "Clock" }));
      }),
    );
  };

  const activeTimer = timersState?.items.find((item) => item.status === "Ringing" || item.status === "Running");
  if (activeTimer) {
    return <TimerCard runtime={runtime} timer={activeTimer} title={timerMetaOf(meta, activeTimer.id).label || "Timer"} onOpen={() => openClockTab("Timers")} />;
  }

  const upcoming = alarmsState ? nextUpcomingAlarm(alarmsState.items) : undefined;
  if (!upcoming) return null;

  const display = formatAlarmTime(upcoming.alarm.hour, upcoming.alarm.minute, meta.hour24);
  const timeText = `${display.time}${display.period ? ` ${display.period}` : ""}`;
  return <AlarmCard runtime={runtime} at={upcoming.at} timeText={timeText} title={alarmMetaOf(meta, upcoming.alarm.id).label || "Next alarm"} onOpen={() => openClockTab("Alarms")} />;
}
