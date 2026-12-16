// spec/app/clock/timers.md, "Story: Run multiple countdown timers"
import { Button, Card, EmptyState, StatusDot, cn } from "@repo/ui";
import { Exit, type ManagedRuntime } from "effect";
import { Pause, Play, Plus, Timer as TimerIcon, Trash2, Undo2 } from "lucide-react";
import { use } from "react";
import type { Machine as ClockViewMachine } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import { useMachine as useTimers } from "../../gen/app__clock__timers.react.ts";
import type { Timer } from "../../gen/app__clock__timers.ts";
import { suiteScreenDestination, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { StandaloneView } from "../surface.ts";
import { TIMER_PRESETS, timerMetaOf } from "./records.ts";
import type { ClockResident } from "./sync.vibe";
import { formatTimerDuration } from "./time.ts";
import {
  addTimerMinute,
  createTimer,
  dismissTimer,
  liveRemainingMs,
  pauseTimer,
  removeTimer,
  resetTimer,
  resumeTimer,
  shownTimer,
  soleTimerIn,
  startTimer,
  type TimerMotion,
  type TimerTransitionSource,
} from "./timers.vibe";
import { useClockMeta, useClockReading } from "./useClockStore.ts";

export interface TimersTabProps {
  /** Clock resident machines. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine, unknown>;
}

const RING_RADIUS = 24;
const RING_CIRCUMFERENCE = 2 * Math.PI * RING_RADIUS;

const ringStroke: Record<Timer["status"], string> = {
  Ringing: "stroke-destructive",
  Running: "stroke-primary",
  Paused: "stroke-warn",
  Ready: "stroke-muted-foreground",
};
const ringIcon: Record<Timer["status"], string> = {
  Ringing: "text-destructive",
  Running: "text-primary",
  Paused: "text-muted-foreground",
  Ready: "text-muted-foreground",
};
const statusDot = { Ringing: "error", Running: "ok", Paused: "warn", Ready: "off" } as const satisfies Record<Timer["status"], string>;
const timeTone = { ringing: "text-destructive", other: "text-foreground" } as const;
const timerDraws = new WeakMap<HTMLElement, string>();
const transitionByStatus = {
  Running: { label: "Pause", result: "Paused", run: pauseTimer },
  Paused: { label: "Resume", result: "Running", run: resumeTimer },
} as const;

function timerWitness(remoteId: string, timer: string): string {
  return JSON.stringify([remoteId, timer]);
}

function timerTransitionControl(runtime: TimersTabProps["runtime"], item: Timer, remoteId: string, status: TimerMotion, row: number, singleton: boolean, offered: boolean) {
  const transition = transitionByStatus[status];
  const timer = shownTimer(item);
  const before = timerWitness(remoteId, timer);
  let receipt: { source: TimerTransitionSource; after?: string } | undefined;
  return {
    "data-alpha-suite-control": offered ? "clock-timers" : undefined,
    "data-screen-label": offered ? singleton ? transition.label : `${transition.label} timer in row ${row + 1}` : undefined,
    ref: (element: HTMLButtonElement | null) => {
      if (element === null || !offered) return undefined;
      return suiteScreenDestination(element, () => {
        const card = element.closest<HTMLElement>("[data-alpha-suite-row]");
        const anchor = element.closest("[data-alpha-suite-layer='clock-timers']");
        if (card === null || anchor === null) return undefined;
        const current = () => !element.disabled && card.contains(element) && suiteScreenRowAt(anchor, card, row) && timerDraws.get(card) === before;
        if (!current()) return undefined;
        const pending: NonNullable<typeof receipt> = { source: { timer, remoteId, row, singleton, current } };
        receipt = pending;
        return (arrived) => arrived === anchor && suiteScreenRowAt(anchor, card, row)
          && pending.after !== undefined && timerDraws.get(card) === pending.after
          && (card.querySelector(`[aria-label="${transition.result}"]`)?.getClientRects().length ?? 0) > 0;
      }, JSON.stringify([before, row, singleton]));
    },
    onClick: () => {
      const pending = receipt;
      receipt = undefined;
      void runtime.runPromiseExit(transition.run(item.id, pending?.source)).then((result) => {
        if (pending !== undefined && Exit.isSuccess(result) && result.value?.status === transition.result) {
          pending.after = timerWitness(remoteId, shownTimer(result.value));
        }
      });
    },
  };
}

function TimerRing({
  remaining,
  total,
  status,
  label,
}: {
  readonly remaining: number;
  readonly total: number;
  readonly status: Timer["status"];
  readonly label: string;
}) {
  const ratio = total > 0 ? Math.max(0, Math.min(1, remaining / total)) : 0;
  const offset = RING_CIRCUMFERENCE * (1 - ratio);
  const strokeClass = ringStroke[status];
  const iconClass = ringIcon[status];
  return (
    <div
      role="progressbar"
      aria-label={`${label} progress`}
      aria-valuemin={0}
      aria-valuemax={total}
      aria-valuenow={Math.max(0, total - remaining)}
      className="relative flex size-14 shrink-0 items-center justify-center"
    >
      <svg viewBox="0 0 56 56" className="size-14 -rotate-90" aria-hidden>
        <circle cx="28" cy="28" r={RING_RADIUS} fill="none" strokeWidth="4" className="stroke-border" />
        <circle
          cx="28"
          cy="28"
          r={RING_RADIUS}
          fill="none"
          strokeWidth="4"
          strokeLinecap="round"
          strokeDasharray={RING_CIRCUMFERENCE}
          strokeDashoffset={offset}
          className={cn("transition-[stroke-dashoffset] duration-fast ease-standard motion-reduce:transition-none", strokeClass)}
        />
      </svg>
      <TimerIcon aria-hidden className={cn("absolute size-4.5", iconClass)} />
    </div>
  );
}

/** A timer's ring and time left, the only part of a card drawn on each tick, and only while the seconds it shows change. */
function TimerReadout({ runtime, item, title }: TimersTabProps & { item: Timer; title: string }) {
  const remainingSeconds = useClockReading(runtime, (now) => Math.ceil(liveRemainingMs(item, now > 0 ? now : item.startedAt) / 1000));
  const remaining = remainingSeconds * 1000;
  const effectiveMax = Math.max(item.durationMs, remaining);
  const tone = item.status === "Ringing" ? "ringing" : "other";
  return (
    <>
      <TimerRing remaining={remaining} total={effectiveMax} status={item.status} label={title} />
      <div className="flex min-w-0 flex-1 flex-col">
        <div className="flex items-center gap-1.5">
          <StatusDot status={statusDot[item.status]} label={item.status} />
          <span className="truncate text-xs font-medium text-muted-foreground">{title}</span>
        </div>
        <div className="flex items-baseline gap-2">
          <span className={cn("font-mono text-4xl font-light tracking-tight tabular-nums", timeTone[tone])}>
            {formatTimerDuration(remaining)}
          </span>
          {item.status === "Ringing" ? (
            <span className="text-xs font-semibold text-destructive">Time&apos;s up</span>
          ) : null}
        </div>
      </div>
    </>
  );
}

/** Multi-timer tab with one row of quick presets, the way to the New timer page, progress rings, and +1:00 extensions. */
export function TimersTab({ runtime }: TimersTabProps) {
  const standalone = use(StandaloneView) === "Clock";
  const timers = useTimed(runtime, useTimers);
  const timersState = timers.state;
  const view = useClockView(runtime);
  const meta = useClockMeta(runtime);

  const items = timersState?.items ?? [];
  const soleRunning = standalone ? soleTimerIn(items, "Running") : undefined;
  const solePaused = standalone ? soleTimerIn(items, "Paused") : undefined;
  const canOpenCustom = view.can({ type: "openSheet", sheet: { tag: "NewTimer" } });

  const openCustomPage = () => {
    if (canOpenCustom) void view.send({ type: "openSheet", sheet: { tag: "NewTimer" } });
  };

  const startPreset = (durationMs: number, presetLabel: string) => {
    if (!timers.can({ type: "create", durationMs, autoStart: true, at: untimed })) return;
    void runtime.runPromise(createTimer(durationMs, presetLabel, true));
  };

  return (
    <section aria-label="Timers" className="flex flex-col gap-3.5">
      <div className={items.length > 0 ? "grid grid-cols-7 gap-2" : "grid grid-cols-6 gap-2"}>
        {TIMER_PRESETS.map((preset) => {
          const canCreatePreset = timers.can({ type: "create", durationMs: preset.durationMs, autoStart: true, at: untimed });
          return (
            <Button
              key={preset.label}
              variant="secondary"
              size="sm"
              className="min-h-11 min-w-0 rounded-full px-0 tabular-nums"
              aria-label={`Start ${preset.label} timer`}
              disabled={!canCreatePreset}
              onClick={() => startPreset(preset.durationMs, `${preset.label} timer`)}
            >
              {preset.label}
            </Button>
          );
        })}
        {items.length > 0 && (
          <Button
            size="sm"
            className="min-h-11 min-w-0 rounded-full px-0"
            aria-label="New timer"
            data-alpha-suite-control="clock-timer-draft"
            disabled={!canOpenCustom}
            onClick={openCustomPage}
          >
            <Plus aria-hidden className="size-4.5" />
          </Button>
        )}
      </div>

      {items.length === 0 ? (
        <EmptyState icon={<TimerIcon aria-hidden />} title="No timers">
          <Button className="rounded-full px-5" data-alpha-suite-control="clock-timer-draft" disabled={!canOpenCustom} onClick={openCustomPage}>
            <Plus aria-hidden className="size-4.5" />
            New timer
          </Button>
        </EmptyState>
      ) : (
        <div className="flex flex-col gap-2.5">
          {items.map((item, row) => {
            const record = timerMetaOf(meta, item.id);
            const title = record.label || `Timer ${item.id}`;
            const canRemove = timers.can({ type: "remove", id: item.id });
            const canStart = timers.can({ type: "start", id: item.id, at: untimed });
            const canPause = timers.can({ type: "pause", id: item.id, now: untimed });
            const canResume = timers.can({ type: "resume", id: item.id, at: untimed });
            const canDismiss = timers.can({ type: "dismiss", id: item.id });
            const canAdd = timers.can({ type: "addTime", id: item.id, deltaMs: 60_000, at: untimed });
            const canReset = timers.can({ type: "reset", id: item.id });
            const drawn = standalone ? timerWitness(record.remoteId, shownTimer(item)) : undefined;
            const bindCard = (card: HTMLDivElement | null) => {
              if (card === null || drawn === undefined) return undefined;
              timerDraws.set(card, drawn);
              return () => { if (timerDraws.get(card) === drawn) timerDraws.delete(card); };
            };
            return (
              <Card key={item.id} ref={bindCard} data-alpha-suite-row={standalone ? "" : undefined} className="gap-3 rounded-tile border-0 bg-secondary px-4 py-3.5">
                <div className="flex items-center gap-3.5">
                  <TimerReadout runtime={runtime} item={item} title={title} />
                  <Button
                    variant="ghost"
                    size="icon"
                    aria-label={`Delete ${title}`}
                    disabled={!canRemove}
                    onClick={() => void runtime.runPromise(removeTimer(item.id))}
                  >
                    <Trash2 aria-hidden className="size-4.5 text-muted-foreground" />
                  </Button>
                </div>

                <div className="flex flex-wrap items-center gap-2">
                  {item.status === "Ready" && (
                    <Button size="sm" className="min-h-11 rounded-full px-4" aria-label={`Start ${title}`} disabled={!canStart} onClick={() => void runtime.runPromise(startTimer(item.id))}>
                      <Play aria-hidden className="size-4.5" />
                      Start
                    </Button>
                  )}
                  {item.status === "Running" && (
                    <Button size="sm" variant="secondary" className="min-h-11 rounded-full bg-background px-4" aria-label={`Pause ${title}`} disabled={!canPause}
                      {...timerTransitionControl(runtime, item, record.remoteId, item.status, row, soleRunning === item, standalone && canPause && meta.timers.has(item.id))}>
                      <Pause aria-hidden className="size-4.5" />
                      Pause
                    </Button>
                  )}
                  {item.status === "Paused" && (
                    <Button size="sm" className="min-h-11 rounded-full px-4" aria-label={`Resume ${title}`} disabled={!canResume}
                      {...timerTransitionControl(runtime, item, record.remoteId, item.status, row, solePaused === item, standalone && canResume && meta.timers.has(item.id))}>
                      <Play aria-hidden className="size-4.5" />
                      Resume
                    </Button>
                  )}
                  {item.status === "Ringing" && (
                    <Button size="sm" variant="destructive" className="min-h-11 rounded-full px-4" aria-label={`Stop ${title}`} disabled={!canDismiss} onClick={() => void runtime.runPromise(dismissTimer(item.id))}>
                      Stop
                    </Button>
                  )}
                  {item.status !== "Ready" && (
                    <Button size="sm" variant="outline" className="min-h-11 rounded-full px-3.5 tabular-nums" aria-label={`Add 1 minute to ${title}`} disabled={!canAdd} onClick={() => void runtime.runPromise(addTimerMinute(item.id, 60_000))}>
                      +1:00
                    </Button>
                  )}
                  {item.status !== "Ready" && item.status !== "Ringing" && (
                    <Button size="sm" variant="ghost" className="min-h-11 rounded-full px-3.5" aria-label={`Reset ${title}`} disabled={!canReset} onClick={() => void runtime.runPromise(resetTimer(item.id))}>
                      <Undo2 aria-hidden className="size-4.5" />
                      Reset
                    </Button>
                  )}
                </div>
              </Card>
            );
          })}
        </div>
      )}
    </section>
  );
}
