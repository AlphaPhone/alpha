// spec/app/clock/stopwatch.md, "Story: Time laps with the stopwatch"
import { Button, Card } from "@repo/ui";
import { Effect, Exit, type ManagedRuntime } from "effect";
import { Pause, Play, Undo2 } from "lucide-react";
import { memo, use } from "react";
import { Machine as StopwatchMachine } from "../../gen/app__clock__stopwatch.effect.vibe";
import { useMachine as useStopwatch } from "../../gen/app__clock__stopwatch.react.ts";
import { type Event, type Stopwatch, bestLapIndex, elapsedAt, lastLapTotal, worstLapIndex } from "../../gen/app__clock__stopwatch.ts";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import type { Time } from "../runtime/index.vibe";
import { StandaloneView } from "../surface.ts";
import { shownOf } from "./shown.ts";
import { formatStopwatch } from "./time.ts";
import { useStopwatchNow } from "./useClockStore.ts";

export interface StopwatchTabProps {
  /** Stopwatch machine and Alpha Time service. */
  runtime: ManagedRuntime.ManagedRuntime<StopwatchMachine | Time, unknown>;
}

type StopwatchPress = Extract<Event, { readonly type: "start" | "lap" | "pause" | "resume" }>;
type StopwatchReceipt = { readonly before: string; after?: string };
const stopwatchDraws = new WeakMap<HTMLElement, string>();

/** Precision stopwatch with centisecond display, lap splits, and fastest/slowest highlights. */
export function StopwatchTab({ runtime }: StopwatchTabProps) {
  const sw = useTimed(runtime, useStopwatch);
  const standalone = use(StandaloneView) === "Clock";
  const state = sw.state;
  if (!state) return null;

  const startEvent = { type: "start", now: untimed } as const;
  const pauseEvent = { type: "pause", now: untimed } as const;
  const resumeEvent = { type: "resume", now: untimed } as const;
  const lapEvent = { type: "lap", now: untimed } as const;
  const resetEvent = { type: "reset" } as const;
  const witness = standalone ? shownOf(state) : undefined;
  const bindSection = (element: HTMLElement | null) => {
    if (!element || witness === undefined) return undefined;
    stopwatchDraws.set(element, witness);
    return () => { if (stopwatchDraws.get(element) === witness) stopwatchDraws.delete(element); };
  };
  const press = (event: StopwatchPress) => {
    const disabled = !sw.can(event);
    let receipt: StopwatchReceipt | undefined;
    return {
      disabled,
      "data-alpha-suite-control": witness !== undefined && !disabled ? "clock-stopwatch" : undefined,
      ref: (element: HTMLButtonElement | null) => {
        if (!element || witness === undefined || disabled) return undefined;
        return suiteScreenDestination(element, () => {
          const mounted = element.closest<HTMLElement>("[data-alpha-stopwatch]");
          const anchor = element.closest("[data-alpha-suite-layer='clock-stopwatch']");
          if (!mounted || !anchor || !anchor.contains(mounted) || stopwatchDraws.get(mounted) !== witness) return undefined;
          const pending: StopwatchReceipt = { before: witness };
          const lap = event.type === "lap" ? state.laps.length + 1 : undefined;
          receipt = pending;
          return (arrived) => {
            if (arrived !== anchor || pending.after === undefined || stopwatchDraws.get(mounted) !== pending.after) return false;
            return lap === undefined || (mounted.querySelector(`[data-alpha-stopwatch-lap="${lap}"]`)?.getClientRects().length ?? 0) > 0;
          };
        }, JSON.stringify([event.type, witness]));
      },
      onClick: () => {
        const claimed = receipt;
        receipt = undefined;
        const source = claimed === undefined ? undefined : (current: Stopwatch) => shownOf(current) === claimed.before;
        void runtime.runPromiseExit(Effect.flatMap(StopwatchMachine, (machine) => machine.send(event, source))).then((exit) => {
          if (claimed !== undefined && Exit.isSuccess(exit)) claimed.after = shownOf(exit.value);
        });
      },
    };
  };

  return (
    <section ref={bindSection} aria-label="Stopwatch" data-alpha-stopwatch={standalone ? "" : undefined} className="flex flex-col gap-4">
      <StopwatchReadout runtime={runtime} />

      <div className="grid grid-cols-2 gap-3">
        {state.status === "Paused" ? (
          <Button variant="secondary" className="min-h-12 rounded-full" disabled={!sw.can(resetEvent)} onClick={() => void sw.send(resetEvent)}>
            <Undo2 aria-hidden className="size-4.5" />
            Reset
          </Button>
        ) : (
          <Button variant="secondary" className="min-h-12 rounded-full" {...press(lapEvent)}>
            Lap
          </Button>
        )}

        {state.status === "Reset" && (
          <Button className="min-h-12 rounded-full" {...press(startEvent)}>
            <Play aria-hidden className="size-4.5" />
            Start
          </Button>
        )}
        {state.status === "Running" && (
          <Button variant="destructive" data-consequence="none" className="min-h-12 rounded-full" {...press(pauseEvent)}>
            <Pause aria-hidden className="size-4.5" />
            Pause
          </Button>
        )}
        {state.status === "Paused" && (
          <Button className="min-h-12 rounded-full" {...press(resumeEvent)}>
            <Play aria-hidden className="size-4.5" />
            Resume
          </Button>
        )}
      </div>

      <Laps laps={state.laps} />
    </section>
  );
}

/** The elapsed time and the lap under way: the only part of the stopwatch drawn on every tick. */
function StopwatchReadout({ runtime }: StopwatchTabProps) {
  const state = useStopwatch(runtime).state;
  const tickNow = useStopwatchNow(runtime);
  if (!state) return null;
  const totalElapsed = elapsedAt(state, tickNow > 0 ? tickNow : state.startedAt);
  const currentSplit = Math.max(0, totalElapsed - lastLapTotal(state.laps));
  return (
    <Card className="items-center gap-2 rounded-home-card border-0 bg-secondary py-10">
      <span aria-label="Stopwatch elapsed time" className="font-mono text-recorder-clock font-light tracking-tight tabular-nums text-foreground">
        {formatStopwatch(totalElapsed)}
      </span>
      {state.laps.length > 0 && (
        <span className="font-mono text-sm tabular-nums text-muted-foreground">
          {`Lap ${state.laps.length + 1} · ${formatStopwatch(currentSplit)}`}
        </span>
      )}
    </Card>
  );
}

/** The laps recorded, newest first, with the fastest and slowest marked: drawn again only when a lap is added or the laps are reset. */
const Laps = memo(function Laps({ laps }: { laps: Stopwatch["laps"] }) {
  if (laps.length === 0) return null;
  const bestIdx = bestLapIndex(laps);
  const worstIdx = worstLapIndex(laps);
  return (
    <Card className="gap-0 overflow-hidden rounded-tile border-0 bg-secondary p-0">
      <div className="grid grid-cols-3 border-b border-border/60 px-4 py-2 text-xs font-medium text-muted-foreground">
        <span>Lap</span>
        <span className="text-right">Split</span>
        <span className="text-right">Total</span>
      </div>
      <ul className="divide-y divide-border/60" aria-label="Recorded laps">
        {[...laps].reverse().map((entry) => {
          const idx = entry.number - 1;
          const isBest = idx === bestIdx;
          const isWorst = idx === worstIdx;
          const toneClass = isBest ? "text-ok font-semibold" : isWorst ? "text-destructive font-semibold" : "text-foreground";
          return (
            <li key={entry.number} data-alpha-stopwatch-lap={entry.number} className="grid grid-cols-3 items-center px-4 py-2.5 text-sm">
              <span className={toneClass}>
                {`Lap ${entry.number}${isBest ? " · Fastest" : isWorst ? " · Slowest" : ""}`}
              </span>
              <span className={`text-right font-mono tabular-nums ${toneClass}`}>{formatStopwatch(entry.splitMs)}</span>
              <span className="text-right font-mono tabular-nums text-muted-foreground">{formatStopwatch(entry.totalMs)}</span>
            </li>
          );
        })}
      </ul>
    </Card>
  );
});
