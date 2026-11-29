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

/** Compact Home card surfacing a live running/ringing timer or the next upcoming alarm. */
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
          "min-w-60 max-w-80 shrink-0 snap-start gap-2.5 rounded-home-card border-0 px-4 py-3.5 transition-colors duration-fast ease-standard",
          ringing ? "bg-destructive text-destructive-foreground active:bg-destructive/90" : "bg-secondary text-foreground active:bg-accent",
        )}
      >
        <button
          type="button"
          className={cn(focusRing, "text-left")}
          aria-label={`Clock timer: ${title} ${summary}`}
          onClick={() => openClockTab("Timers")}
        >
          <span className="flex w-full items-center gap-3">
            <span
              aria-hidden
              className={cn(
                "flex size-9 shrink-0 items-center justify-center rounded-full",
                ringing ? "bg-destructive-foreground/20 text-destructive-foreground" : "bg-primary/12 text-primary",
              )}
            >
              <Timer className="size-4.5" />
            </span>
            <span className="flex min-w-0 flex-1 flex-col">
              <span className={cn("truncate text-xs font-medium", ringing ? "text-destructive-foreground/85" : "text-muted-foreground")}>{title}</span>
              <span className="font-mono text-xl font-semibold tracking-tight tabular-nums">{summary}</span>
            </span>
          </span>
          {!ringing ? <Progress value={elapsed} max={effectiveMax} className="h-1" aria-label={`${title} progress`} /> : null}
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
    <Card asChild className="min-w-56 max-w-80 shrink-0 snap-start gap-0 rounded-home-card border-0 bg-secondary px-4 py-3.5 text-foreground transition-colors duration-fast ease-standard active:bg-accent">
      <button
        type="button"
        className={cn(focusRing, "text-left")}
        aria-label={`Clock alarm: ${timeText}`}
        onClick={() => openClockTab("Alarms")}
      >
        <span className="flex w-full items-center gap-3">
          <span aria-hidden className="flex size-9 shrink-0 items-center justify-center rounded-full bg-primary/12 text-primary">
            <AlarmClock className="size-4.5" />
          </span>
          <span className="flex min-w-0 flex-1 flex-col">
            <span className="flex items-baseline gap-1.5">
              <span className="text-xl font-semibold tracking-tight tabular-nums">{display.time}</span>
              {display.period ? <span className="text-xs font-medium text-muted-foreground">{display.period}</span> : null}
            </span>
            <span className="truncate text-xs text-muted-foreground">
              {[label, countdown].filter(Boolean).join(" · ") || "Alarm"}
            </span>
          </span>
        </span>
      </button>
    </Card>
  );
}
