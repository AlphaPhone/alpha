// spec/app/clock/index.md, "Back closes an open sheet before leaving Clock"; spec/app/clock/timers.md, "Story: Run multiple countdown timers"
// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
import { Button, Input, Label, Screen } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { ChevronLeft, Minus, Plus } from "lucide-react";
import { type MouseEvent, use, useRef, useState } from "react";
import type { Machine as ClockViewMachine } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import { useMachine as useTimers } from "../../gen/app__clock__timers.react.ts";
import { bindScreenControlVisit, recordScreenFieldEdit } from "../assistant/screen-dom.ts";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import { untimed } from "../runtime/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import { StandaloneView } from "../surface.ts";
import type { ClockResident } from "./sync.vibe";
import { createTimer } from "./timers.vibe";

export interface NewTimerPageProps {
  /** Clock resident machines. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine, unknown>;
}

const timerLayer = "clock-timer-draft";
const fields = [
  { key: "hours", label: "Hours", max: 23 },
  { key: "minutes", label: "Minutes", max: 59 },
  { key: "seconds", label: "Seconds", max: 59 },
] as const;

function clampField(raw: string, max: number): number {
  const num = Number.parseInt(raw, 10);
  if (!Number.isFinite(num) || num < 0) return 0;
  return Math.min(max, num);
}

/** The whole-screen page that sets a custom timer's hours, minutes, seconds and label, with Back in its header. */
export function NewTimerPage({ runtime }: NewTimerPageProps) {
  const view = useClockView(runtime);
  const timers = useTimed(runtime, useTimers);
  const standalone = use(StandaloneView) === "Clock";
  const [draft, setDraft] = useState({ hours: "0", minutes: "5", seconds: "0", label: "" });
  const [saving, setSaving] = useState(false);
  const savingRef = useRef(false);
  const { hours, minutes, seconds, label } = draft;
  const edit = (key: keyof typeof draft, value: string) => setDraft((before) => ({ ...before, [key]: value }));
  const bindDraft = (element: HTMLElement | null) => {
    if (element) return bindScreenControlVisit(element, saving ? false : draft);
  };
  const bindField = standalone || saving ? bindDraft : undefined;
  const bindBack = (button: HTMLButtonElement | null) => {
    if (!standalone) return bindDraft(button);
    if (!button || saving) return;
    return suiteScreenDestination(button, () => {
      const pane = button.closest(`[data-alpha-suite-layer="${timerLayer}"]`);
      if (!pane || savingRef.current) return;
      return () => !pane.isConnected;
    }, draft);
  };
  const bindStep = (id: string, value: string, next: string) => (button: HTMLButtonElement | null) => {
    if (!standalone) return bindDraft(button);
    if (!button || button.disabled) return;
    return suiteScreenDestination(button, () => {
      const pane = button.closest(`[data-alpha-suite-layer="${timerLayer}"]`);
      const input = pane?.querySelector<HTMLInputElement>(`#${id}`);
      if (!pane || !input || button.disabled || savingRef.current || input.value !== value) return;
      return (anchor) => anchor === pane && pane.contains(button) && pane.contains(input) && input.value === next;
    }, draft);
  };

  const durationMs = (clampField(hours, 23) * 3600 + clampField(minutes, 59) * 60 + clampField(seconds, 59)) * 1000;
  const canCreate = durationMs > 0 && timers.can({ type: "create", durationMs, autoStart: true, at: untimed });
  const canClose = view.can({ type: "closeSheet" });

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
      data-alpha-suite-layer={saving ? undefined : timerLayer}
      className="in-data-[alpha-launcher]:pt-[max(--spacing(11),var(--alpha-safe-top))] in-data-[alpha-launcher]:[&>header]:min-h-14 in-data-[alpha-launcher]:[&>header]:gap-1 in-data-[alpha-launcher]:[&>header]:pr-4"
      leading={<Button ref={bindBack} variant="ghost" size="icon" aria-label="Back to timers" data-alpha-suite-control="clock-timers" className="rounded-tile in-data-[alpha-launcher]:size-11! in-data-[alpha-launcher]:min-w-11! in-data-[alpha-launcher]:rounded-full" disabled={!canClose} onClick={close}><ChevronLeft aria-hidden /></Button>}
      actions={<Button ref={bindDraft} size="sm" data-consequence="outward" data-alpha-suite-control="" disabled={!canCreate || saving} onClick={start}>Start</Button>}
    >
      <div className="grid grid-cols-3 gap-3 pt-2">
        {fields.map((field) => {
          const id = `timer-${field.key}`;
          const value = draft[field.key];
          const current = clampField(value, field.max);
          const step = (delta: -1 | 1) => {
            const next = current + delta;
            return {
              "aria-label": `${delta > 0 ? "Increase" : "Decrease"} ${field.key}`,
              "data-alpha-suite-control": timerLayer,
              disabled: saving || next < 0 || next > field.max,
              onClick: ({ currentTarget }: MouseEvent<HTMLButtonElement>) => {
                const input = currentTarget.parentElement?.querySelector<HTMLInputElement>(`#${id}`);
                if (!standalone && input) recordScreenFieldEdit(input);
                edit(field.key, String(next));
              },
              ref: bindStep(id, value, String(next)),
            };
          };
          return (
            <div key={id} className="flex flex-col items-stretch gap-1.5">
              <Label htmlFor={id} className="text-center">{field.label}</Label>
              <Button type="button" variant="secondary" size="icon" className="h-10 w-full rounded-tile" {...step(1)}>
                <Plus className="size-4" aria-hidden />
              </Button>
              <Input
                id={id}
                ref={bindField}
                aria-label={field.label}
                data-alpha-suite-control=""
                inputMode="numeric"
                className="text-center text-lg font-semibold tabular-nums"
                value={value}
                onChange={(e) => edit(field.key, e.target.value)}
              />
              <Button type="button" variant="secondary" size="icon" className="h-10 w-full rounded-tile" {...step(-1)}>
                <Minus className="size-4" aria-hidden />
              </Button>
            </div>
          );
        })}
      </div>
      <Input id="timer-label" ref={bindField} aria-label="Timer label" data-alpha-suite-control="" placeholder="Label" maxLength={120} value={label} onChange={(e) => edit("label", e.target.value)} />
    </Screen>
  );
}
