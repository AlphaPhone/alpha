// spec/app/clock/alarms.md, "Story: Manage my alarms"; spec/app/clock/timers.md, "Story: Run multiple countdown timers"
import { Card, Progress, cn, focusRing } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { AlarmClock, Timer } from "lucide-react";
import type { Machine as ClockViewMachine, Tab } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import { useMachine as useAlarms } from "../../gen/app__clock__alarms.react.ts";
import { useMachine as useTimers } from "../../gen/app__clock__timers.react.ts";
import { Machine as ShellMachine } from "../../gen/app__shell.effect.vibe";
import { nextUpcomingAlarm } from "./alarms.vibe";
import { alarmMetaOf, timerMetaOf } from "./records.ts";
import type { ClockResident } from "./sync.vibe";
import { formatAlarmCountdown, formatAlarmTime, formatTimerDuration } from "./time.ts";
import { liveRemainingMs } from "./timers.vibe";
import { useClockMeta, useClockNow } from "./useClockStore.ts";

export interface ClockHomeCardProps {
  /** Provides Clock's resident machines and the shell machine. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine | ShellMachine, unknown>;
}

/** Home's one-line Clock card: a running or ringing timer with its progress as a ring, or else the next alarm. */
export function ClockHomeCard({ runtime }: ClockHomeCardProps) {
  const alarmsState = useAlarms(runtime).state;
  const timersState = useTimers(runtime).state;
  const view = useClockView(runtime);
  const meta = useClockMeta(runtime);
  const now = useClockNow(runtime);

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
    const title = timerMetaOf(meta, activeTimer.id).label || "Timer";
    const ringing = activeTimer.status === "Ringing";
    const remaining = liveRemainingMs(activeTimer, now > 0 ? now : activeTimer.startedAt);
    const effectiveMax = Math.max(activeTimer.durationMs, remaining);
    const elapsed = Math.max(0, effectiveMax - remaining);
    const summary = ringing ? "Time's up" : formatTimerDuration(remaining);
    return (
      <Card
        asChild
        className={cn(
          "max-w-80 min-w-50 shrink-0 snap-start flex-row items-center gap-2.5 rounded-home-card border-0 py-2 pr-4.5 pl-2 transition-colors duration-fast ease-standard",
          ringing ? "bg-destructive text-destructive-foreground active:bg-destructive/90" : "bg-secondary text-foreground active:bg-accent",
        )}
      >
        <button
          type="button"
          className={cn(focusRing, "text-left")}
          aria-label={`Clock timer: ${title} ${summary}`}
          onClick={() => openClockTab("Timers")}
        >
          {ringing ? (
            <span aria-hidden className="flex size-9 shrink-0 items-center justify-center rounded-full bg-destructive-foreground/20">
              <Timer className="size-4" />
            </span>
          ) : (
            <Progress shape="ring" value={elapsed} max={effectiveMax} aria-label={`${title} progress`} className="shrink-0 text-primary">
              <Timer aria-hidden className="size-4" />
            </Progress>
          )}
          <span className="min-w-0 flex-1 truncate text-base font-semibold">{title}</span>
          <span className="font-mono text-lg font-semibold tracking-tight tabular-nums">{summary}</span>
        </button>
      </Card>
    );
  }

  const upcoming = alarmsState ? nextUpcomingAlarm(alarmsState.items) : undefined;
  if (!upcoming) return null;

  const display = formatAlarmTime(upcoming.alarm.hour, upcoming.alarm.minute, meta.hour24);
  const timeText = `${display.time}${display.period ? ` ${display.period}` : ""}`;
  const label = alarmMetaOf(meta, upcoming.alarm.id).label;
  const countdown = now > 0 ? formatAlarmCountdown(upcoming.at, now) : "";

  return (
    <Card asChild className="max-w-80 min-w-50 shrink-0 snap-start flex-row items-center gap-2.5 rounded-home-card border-0 bg-secondary py-2 pr-4.5 pl-2 text-foreground transition-colors duration-fast ease-standard active:bg-accent">
      <button
        type="button"
        className={cn(focusRing, "text-left")}
        aria-label={`Clock alarm: ${timeText}`}
        onClick={() => openClockTab("Alarms")}
      >
        <span aria-hidden className="flex size-9 shrink-0 items-center justify-center rounded-full bg-primary/12 text-primary">
          <AlarmClock className="size-4" />
        </span>
        <span className="flex shrink-0 items-baseline gap-1">
          <span className="text-lg font-semibold tracking-tight tabular-nums">{display.time}</span>
          {display.period ? <span className="text-xs font-medium text-muted-foreground">{display.period}</span> : null}
        </span>
        <span className="min-w-0 flex-1 truncate text-right text-xs text-muted-foreground">
          {[label, countdown].filter(Boolean).join(" · ") || "Alarm"}
        </span>
      </button>
    </Card>
  );
}
