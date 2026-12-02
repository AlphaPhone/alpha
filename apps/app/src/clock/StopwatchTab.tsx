// spec/app/clock/stopwatch.md, "Story: Time laps with the stopwatch"
import { Button, Card } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { Pause, Play, Undo2 } from "lucide-react";
import { memo } from "react";
import type { Machine as StopwatchMachine } from "../../gen/app__clock__stopwatch.effect.vibe";
import { useMachine as useStopwatch } from "../../gen/app__clock__stopwatch.react.ts";
import { type Stopwatch, bestLapIndex, elapsedAt, lastLapTotal, worstLapIndex } from "../../gen/app__clock__stopwatch.ts";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import type { Time } from "../runtime/index.vibe";
import { formatStopwatch } from "./time.ts";
import { useStopwatchNow } from "./useClockStore.ts";

export interface StopwatchTabProps {
  /** Stopwatch machine and Alpha Time service. */
  runtime: ManagedRuntime.ManagedRuntime<StopwatchMachine | Time, unknown>;
}

/** Precision stopwatch with centisecond display, lap splits, and fastest/slowest highlights. */
export function StopwatchTab({ runtime }: StopwatchTabProps) {
  const sw = useTimed(runtime, useStopwatch);
  const state = sw.state;
  if (!state) return null;

  const startEvent = { type: "start", now: untimed } as const;
  const pauseEvent = { type: "pause", now: untimed } as const;
  const resumeEvent = { type: "resume", now: untimed } as const;
  const lapEvent = { type: "lap", now: untimed } as const;
  const resetEvent = { type: "reset" } as const;

  return (
    <section aria-label="Stopwatch" className="flex flex-col gap-4">
      <StopwatchReadout runtime={runtime} />

      <div className="grid grid-cols-2 gap-3">
        {state.status === "Paused" ? (
          <Button variant="secondary" className="min-h-12 rounded-full" disabled={!sw.can(resetEvent)} onClick={() => void sw.send(resetEvent)}>
            <Undo2 aria-hidden className="size-4.5" />
            Reset
          </Button>
        ) : (
          <Button variant="secondary" className="min-h-12 rounded-full" disabled={!sw.can(lapEvent)} onClick={() => void sw.send(lapEvent)}>
            Lap
          </Button>
        )}

        {state.status === "Reset" && (
          <Button className="min-h-12 rounded-full" disabled={!sw.can(startEvent)} onClick={() => void sw.send(startEvent)}>
            <Play aria-hidden className="size-4.5" />
            Start
          </Button>
        )}
        {state.status === "Running" && (
          <Button variant="destructive" className="min-h-12 rounded-full" disabled={!sw.can(pauseEvent)} onClick={() => void sw.send(pauseEvent)}>
            <Pause aria-hidden className="size-4.5" />
            Pause
          </Button>
        )}
        {state.status === "Paused" && (
          <Button className="min-h-12 rounded-full" disabled={!sw.can(resumeEvent)} onClick={() => void sw.send(resumeEvent)}>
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
            <li key={entry.number} className="grid grid-cols-3 items-center px-4 py-2.5 text-sm">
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
