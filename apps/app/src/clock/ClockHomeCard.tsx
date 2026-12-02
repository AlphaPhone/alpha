// spec/app/clock/alarms.md, "Story: Manage my alarms"; spec/app/clock/timers.md, "Story: Run multiple countdown timers"
import { Card, Progress, cn, focusRing } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { AlarmClock, Timer as TimerIcon } from "lucide-react";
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

const card = "max-w-80 min-w-50 shrink-0 snap-start flex-row items-center gap-2.5 rounded-home-card border-0 py-2 pr-4.5 pl-2 transition-colors duration-fast ease-standard";
const timerTone = {
  ringing: "bg-destructive text-destructive-foreground active:bg-destructive/90",
  running: "bg-secondary text-foreground active:bg-accent",
} as const;
const alarmCard = cn(card, "bg-secondary text-foreground active:bg-accent");

/** A running or ringing timer with its progress as a ring, drawn again only as the seconds it shows change. */
function TimerCard({ runtime, timer, title, onOpen }: ClockHomeCardProps & { timer: Timer; title: string; onOpen: () => void }) {
  const remainingSeconds = useClockReading(runtime, (now) => Math.ceil(liveRemainingMs(timer, now > 0 ? now : timer.startedAt) / 1000));
  const ringing = timer.status === "Ringing";
  const remaining = remainingSeconds * 1000;
  const effectiveMax = Math.max(timer.durationMs, remaining);
  const elapsed = Math.max(0, effectiveMax - remaining);
  const summary = ringing ? "Time's up" : formatTimerDuration(remaining);
  const tone = ringing ? "ringing" : "running";
  return (
    <Card asChild className={cn(card, timerTone[tone])}>
      <button
        type="button"
        className={cn(focusRing, "text-left")}
        aria-label={`Clock timer: ${title} ${summary}`}
        onClick={onOpen}
      >
        {ringing ? (
          <span aria-hidden className="flex size-9 shrink-0 items-center justify-center rounded-full bg-destructive-foreground/20">
            <TimerIcon className="size-4" />
          </span>
        ) : (
          <Progress shape="ring" value={elapsed} max={effectiveMax} aria-label={`${title} progress`} className="shrink-0 text-primary">
            <TimerIcon aria-hidden className="size-4" />
          </Progress>
        )}
        <span className="min-w-0 flex-1 truncate text-base font-semibold">{title}</span>
        <span className="font-mono text-lg font-semibold tracking-tight tabular-nums">{summary}</span>
      </button>
    </Card>
  );
}

/** The next alarm, drawn again only as the minutes until it change. */
function AlarmCard({ runtime, at, time, period, label, onOpen }: ClockHomeCardProps & { at: number; time: string; period: string; label: string; onOpen: () => void }) {
  const countdown = useClockReading(runtime, (now) => (now > 0 ? formatAlarmCountdown(at, now) : ""));
  const timeText = `${time}${period ? ` ${period}` : ""}`;
  return (
    <Card asChild className={alarmCard}>
      <button
        type="button"
        className={cn(focusRing, "text-left")}
        aria-label={`Clock alarm: ${timeText}`}
        onClick={onOpen}
      >
        <span aria-hidden className="flex size-9 shrink-0 items-center justify-center rounded-full bg-primary/12 text-primary">
          <AlarmClock className="size-4" />
        </span>
        <span className="flex shrink-0 items-baseline gap-1">
          <span className="text-lg font-semibold tracking-tight tabular-nums">{time}</span>
          {period ? <span className="text-xs font-medium text-muted-foreground">{period}</span> : null}
        </span>
        <span className="min-w-0 flex-1 truncate text-right text-xs text-muted-foreground">
          {[label, countdown].filter(Boolean).join(" · ") || "Alarm"}
        </span>
      </button>
    </Card>
  );
}

/** Home's one-line Clock card: a running or ringing timer with its progress as a ring, or else the next alarm. */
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
  return <AlarmCard runtime={runtime} at={upcoming.at} time={display.time} period={display.period} label={alarmMetaOf(meta, upcoming.alarm.id).label} onOpen={() => openClockTab("Alarms")} />;
}
