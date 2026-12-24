// spec/app/clock/index.md, "Back closes an open sheet before leaving Clock"; spec/app/clock/timers.md, "Story: Run multiple countdown timers"
import { Button, Input, Label, Screen } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { ChevronLeft, Minus, Plus } from "lucide-react";
import { useRef, useState } from "react";
import type { Machine as ClockViewMachine } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import { useMachine as useTimers } from "../../gen/app__clock__timers.react.ts";
import { untimed } from "../runtime/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import type { ClockResident } from "./sync.vibe";
import { createTimer } from "./timers.vibe";

export interface NewTimerPageProps {
  /** Clock resident machines. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine, unknown>;
}

function clampField(raw: string, max: number): number {
  const num = Number.parseInt(raw, 10);
  if (!Number.isFinite(num) || num < 0) return 0;
  return Math.min(max, num);
}

/** The whole-screen page that sets a custom timer's hours, minutes, seconds and label, with Back in its header. */
export function NewTimerPage({ runtime }: NewTimerPageProps) {
  const view = useClockView(runtime);
  const timers = useTimed(runtime, useTimers);
  const [hours, setHours] = useState("0");
  const [minutes, setMinutes] = useState("5");
  const [seconds, setSeconds] = useState("0");
  const [label, setLabel] = useState("");
  const [saving, setSaving] = useState(false);
  const savingRef = useRef(false);
  const fields = [
    { id: "timer-hours", label: "Hours", value: hours, set: setHours, max: 23 },
    { id: "timer-minutes", label: "Minutes", value: minutes, set: setMinutes, max: 59 },
    { id: "timer-seconds", label: "Seconds", value: seconds, set: setSeconds, max: 59 },
  ];

  const durationMs = (clampField(hours, 23) * 3600 + clampField(minutes, 59) * 60 + clampField(seconds, 59)) * 1000;
  const canClose = view.can({ type: "closeSheet" });
  const canCreate = canClose && durationMs > 0 && timers.can({ type: "create", durationMs, autoStart: true, at: untimed });

  const close = () => {
    if (canClose) void view.send({ type: "closeSheet" });
  };
  const start = () => {
    if (savingRef.current || !canCreate) return;
    savingRef.current = true;
    setSaving(true);
    void runtime.runPromise(createTimer(durationMs, label, true)).then(
      (createdId) => {
        savingRef.current = false;
        setSaving(false);
        if (createdId > 0 && view.can({ type: "closeSheet" })) void view.send({ type: "closeSheet" });
      },
      () => {
        savingRef.current = false;
        setSaving(false);
      },
    );
  };

  return (
    <Screen
      data-alpha-clock-sheet=""
      title="New timer"
      detail
      data-alpha-suite-layer={saving ? undefined : "clock-timer-draft"}
      className="in-data-[alpha-launcher]:pt-[max(--spacing(11),var(--alpha-safe-top))] in-data-[alpha-launcher]:[&>header]:min-h-14 in-data-[alpha-launcher]:[&>header]:gap-1 in-data-[alpha-launcher]:[&>header]:pr-4"
      leading={<Button variant="ghost" size="icon" aria-label="Back to timers" data-alpha-suite-control="clock-timers" className="rounded-tile in-data-[alpha-launcher]:size-11! in-data-[alpha-launcher]:min-w-11! in-data-[alpha-launcher]:rounded-full" disabled={!canClose} onClick={close}><ChevronLeft aria-hidden /></Button>}
      actions={<Button size="sm" data-consequence="outward" data-alpha-suite-control="" disabled={!canCreate || saving} onClick={start}>Start</Button>}
    >
      <div className="grid grid-cols-3 gap-3 pt-2">
        {fields.map((field) => {
          const current = clampField(field.value, field.max);
          const step = (delta: number) => {
            const next = Math.max(0, Math.min(field.max, current + delta));
            field.set(String(next));
          };
          return (
            <div key={field.id} className="flex flex-col items-stretch gap-1.5">
              <Label htmlFor={field.id} className="text-center">{field.label}</Label>
              <Button
                type="button"
                variant="secondary"
                size="icon"
                aria-label={`Increase ${field.label.toLowerCase()}`}
                disabled={current >= field.max || saving}
                className="h-10 w-full rounded-tile"
                onClick={() => step(1)}
              >
                <Plus className="size-4" aria-hidden />
              </Button>
              <Input
                id={field.id}
                aria-label={field.label}
                data-alpha-suite-control=""
                inputMode="numeric"
                className="text-center text-lg font-semibold tabular-nums"
                value={field.value}
                onChange={(e) => field.set(e.target.value)}
              />
              <Button
                type="button"
                variant="secondary"
                size="icon"
                aria-label={`Decrease ${field.label.toLowerCase()}`}
                disabled={current <= 0 || saving}
                className="h-10 w-full rounded-tile"
                onClick={() => step(-1)}
              >
                <Minus className="size-4" aria-hidden />
              </Button>
            </div>
          );
        })}
      </div>
      <Input id="timer-label" aria-label="Timer label" data-alpha-suite-control="" placeholder="Label" maxLength={120} value={label} onChange={(e) => setLabel(e.target.value)} />
    </Screen>
  );
}
