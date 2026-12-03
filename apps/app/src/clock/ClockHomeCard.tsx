// spec/app/home/cards.md, "Clock tells Home whether a timer is running or ringing, or else whether an alarm is set ahead; a timer that runs or rings is shown as the timer card, otherwise the next alarm as the alarm card, and neither is drawn when Clock has neither"; spec/app/clock/alarms.md, "Story: Manage my alarms"; spec/app/clock/timers.md, "Story: Run multiple countdown timers"
import { HomeClockCard } from "@repo/ui";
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
import { activeTimer, liveRemainingMs } from "./timers.vibe";
import { useClockMeta, useClockReading } from "./useClockStore.ts";

export interface ClockHomeCardProps {
  /** Provides Clock's resident machines and the shell machine. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine | ShellMachine, unknown>;
}

/** A running or ringing timer with its progress as a ring, drawn again only as the seconds it shows change. */
function TimerCard({ runtime, timer, title, onOpen }: ClockHomeCardProps & { timer: Timer; title: string; onOpen: () => void }) {
  const remainingSeconds = useClockReading(runtime, (now) => Math.ceil(liveRemainingMs(timer, now > 0 ? now : timer.startedAt) / 1000));
  const ringing = timer.status === "Ringing";
  const remaining = remainingSeconds * 1000;
  const whole = Math.max(timer.durationMs, remaining);
  const time = ringing ? "Time's up" : formatTimerDuration(remaining);
  return (
    <HomeClockCard kind="timer" time={time} detail={title} ringing={ringing}
      progress={ringing || whole <= 0 ? undefined : (whole - remaining) / whole}
      aria-label={`Clock timer: ${title} ${time}`} onClick={onOpen} />
  );
}

/** The next alarm, drawn again only as the minutes until it change. */
function AlarmCard({ runtime, at, time, label, onOpen }: ClockHomeCardProps & { at: number; time: string; label: string; onOpen: () => void }) {
  const countdown = useClockReading(runtime, (now) => (now > 0 ? formatAlarmCountdown(at, now) : ""));
  return (
    <HomeClockCard kind="alarm" time={time} detail={[label, countdown].filter(Boolean).join(" · ") || "Alarm"}
      aria-label={`Clock alarm: ${time}`} onClick={onOpen} />
  );
}

/** Clock's card in Home's row: a running or ringing timer with its progress as a ring, or else the next alarm. */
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

  const timer = timersState && activeTimer(timersState.items);
  if (timer) {
    return <TimerCard runtime={runtime} timer={timer} title={timerMetaOf(meta, timer.id).label || "Timer"} onOpen={() => openClockTab("Timers")} />;
  }

  const upcoming = alarmsState ? nextUpcomingAlarm(alarmsState.items) : undefined;
  if (!upcoming) return null;

  const display = formatAlarmTime(upcoming.alarm.hour, upcoming.alarm.minute, meta.hour24);
  const time = `${display.time}${display.period ? ` ${display.period}` : ""}`;
  return <AlarmCard runtime={runtime} at={upcoming.at} time={time} label={alarmMetaOf(meta, upcoming.alarm.id).label} onOpen={() => openClockTab("Alarms")} />;
}
