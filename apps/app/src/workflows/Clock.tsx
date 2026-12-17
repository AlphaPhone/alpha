// spec/app/workflows/clock.md, "Story: Describe an alarm for Clock"; spec/app/workflows/clock.md, "Story: Review, then hand over to Clock"; spec/app/workflows/clock.md, "Story: Know what happened"
import { Effect, Exit } from "effect";
import { Button, Dialog, DialogContent, DialogTitle, EmptyState, Input, Spinner, cn } from "@repo/ui";
import { ChevronLeft, Clock as ClockIcon, Share2 } from "lucide-react";
import { type Dispatch, type RefCallback, type RefObject, type SetStateAction, use, useMemo, useState, useSyncExternalStore } from "react";
import { Machine as Shell } from "../../gen/app__shell.effect.vibe";
import { useMachine } from "../../gen/app__workflows__clock.react.ts";
import { type Clock, type Event, type Handoff, type Receipt, busy, canPick, canSetLabel, canSetSnooze, canSetTime, canToggleDay, maxLabel, maxSnooze, toggleDay } from "../../gen/app__workflows__clock.ts";
import { Machine } from "../../gen/app__workflows__clock.effect.vibe";
import { bindScreenControlVisit, bindScreenFill, seeScreen, workflowsClockLayer } from "../assistant/screen-dom.ts";
import { suiteScreenConfirmation, suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { AlarmLabel, reviewAlarm, setAlarmLabel } from "./clock.vibe";
import { workflowTimeEdit } from "./when.ts";

type ClockProps = Pick<Shown<Resident | Machine | AlarmLabel>, "runtime"> & {
  panelRef: RefObject<HTMLDivElement | null>;
  restoreFocus: () => void;
  thinClose?: { readonly destination: string; readonly bind: RefCallback<HTMLButtonElement>; readonly current: () => boolean } | undefined;
};

type DraftField = "Alarm label" | "Alarm time" | "Snooze minutes";

function snoozeEdit(raw: string) {
  const minutes = Number(raw);
  return Number.isInteger(minutes) && minutes >= 1 && minutes <= maxSnooze ? { type: "setSnooze", minutes } as const : undefined;
}

const actions = [
  ["SetAlarm", "Set alarm"], ["ShowAlarms", "Show alarms"], ["Snooze", "Snooze"], ["Dismiss", "Dismiss"],
] as const satisfies readonly (readonly [Handoff, string])[];
const draftFieldSelector = 'input[aria-label="Alarm time"], input[aria-label="Alarm label"], input[aria-label="Snooze minutes"]';
const week = [[2, "Mon"], [3, "Tue"], [4, "Wed"], [5, "Thu"], [6, "Fri"], [7, "Sat"], [1, "Sun"]] as const;
type RepeatDay = typeof week[number][0];
const picked = "aria-pressed:bg-foreground aria-pressed:text-background";
const field = "h-auto rounded-lg border-0 p-3.5 text-sm leading-normal";
const focus = (button: HTMLButtonElement | null) => { button?.focus(); };

function repeatDays(days: readonly number[]) {
  if (days.length === 7) return "every day";
  if (days.length === 5 && !days.includes(1) && !days.includes(7)) return "weekdays";
  if (days.length === 2 && days.includes(1) && days.includes(7)) return "weekends";
  return week.filter(([day]) => days.includes(day)).map(([, label]) => label).join(", ");
}

const receipts: Record<Receipt, string> = {
  NoReceipt: "",
  NotSent: "Not sent",
  Withdrawn: "Review cancelled",
  ClockOpened: "Opened in Clock",
  ClockUnavailable: "No Clock app",
  ClockDenied: "Permission denied",
  ClockFailed: "Couldn’t open Clock",
  Unclear: "Couldn’t confirm",
};

function reviewText(kind: Handoff, time: string, label: string, snooze: number, repeat: string) {
  if (kind === "SetAlarm") return [time, repeat, label].filter(Boolean).join(" · ");
  if (kind === "Snooze") return `Snooze: ${snooze} min requested`;
  if (kind === "Dismiss") return "Dismiss alarm";
  return "";
}

function useClockDraft({ runtime, thinClose }: Pick<ClockProps, "runtime" | "thinClose">, state: Clock | undefined, label: string,
  snoozeInput: string | null, setSnoozeInput: Dispatch<SetStateAction<string | null>>) {
  const ticket = state?.history.ticket;
  const handoff = state?.handoff.id;
  const outcome = state?.handoff.outcome;
  const revision = state?.review.revision;
  const hour = state?.hour;
  const minute = state?.minute;
  const kind = state?.kind;
  const canDraft = thinClose !== undefined && kind !== undefined;
  const canFill = canDraft && kind === "SetAlarm";
  const canSnooze = canDraft && kind === "Snooze";
  const canRepeat = canFill && state?.repeats === true;
  const visit = useMemo(() => ({ ticket, handoff, outcome, revision, hour, minute, label, kind, snoozeInput }),
    [ticket, handoff, outcome, revision, hour, minute, label, kind, snoozeInput]);
  const read = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const send = (event: Event, current?: (state: Clock) => boolean) =>
    runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(event, current)));
  const currentPanel = (control: HTMLElement) => {
    const panel = control.closest(`[data-alpha-suite-layer='${workflowsClockLayer}'][data-state='open']`);
    return panel && seeScreen(control.ownerDocument)?.root === panel
      && control.ownerDocument.visibilityState === "visible" ? panel : undefined;
  };
  const sameDraft = (latest: Clock, expectedKind = kind) => thinClose?.current() === true
    && latest.open && latest.clock && latest.kind === expectedKind && !latest.review.showing && !busy(latest)
    && latest.history.status === "Loaded" && latest.history.ticket === ticket
    && latest.handoff.id === handoff && latest.handoff.outcome === outcome;
  const pressRepeat = (day: RepeatDay, current?: (latest: Clock) => boolean) =>
    send({ type: "toggleDay", day }, current);
  const offersKind = (wanted: Handoff) => canDraft && kind !== wanted;
  const captureKind = (button: HTMLButtonElement, wanted: Handoff) => {
    const panel = currentPanel(button);
    const before = read();
    const localLabel = runtime.runSync(AlarmLabel);
    const current = (latest: Clock) => panel !== undefined && currentPanel(button) === panel && latest === before
      && sameDraft(latest) && canPick(latest, wanted) && button.getAttribute("aria-pressed") === "false"
      && !button.disabled && latest.review.revision === revision && localLabel.snapshot() === label;
    if (!current(before)) return undefined;
    const field = wanted === "Snooze" ? "Snooze minutes" : wanted === "SetAlarm" ? "Alarm time" : undefined;
    return { current, arrived: (anchor: Element) => {
      const after = read();
      const input = field === undefined ? null : anchor.querySelector(`input[aria-label="${field}"]:enabled`);
      const formMatches = field === undefined
        ? anchor.querySelector(`${draftFieldSelector}, [data-alpha-clock-repeat]`) === null
        : input instanceof HTMLInputElement && input.getClientRects().length > 0
          && (wanted !== "Snooze" || input.value === String(before.snooze));
      return anchor === panel && currentPanel(button) === panel && button.getAttribute("aria-pressed") === "true"
        && button.getClientRects().length > 0 && formMatches && sameDraft(after, wanted)
        && after.review.revision === before.review.revision + 1 && after.hour === before.hour && after.minute === before.minute
        && after.days === before.days && after.label === before.label && after.snooze === before.snooze && localLabel.snapshot() === label;
    } };
  };
  const bindKind = (button: HTMLButtonElement | null, wanted: Handoff) => button === null ? undefined
    : suiteScreenDestination(button, () => captureKind(button, wanted)?.arrived, visit, "local-draft");
  const pressKind = (button: HTMLButtonElement, wanted: Handoff, trusted: boolean) => {
    const offered = offersKind(wanted);
    const capture = offered ? captureKind(button, wanted) : undefined;
    if (offered && !capture && !trusted) return;
    void send({ type: "pick", wanted }, capture?.current).then((result) => {
      if (Exit.isSuccess(result)) setSnoozeInput((raw) => raw === snoozeInput ? null : raw);
    });
  };
  const bindRepeat = (button: HTMLButtonElement | null, day: RepeatDay) => {
    if (button === null || !canRepeat || revision === undefined) return;
    return suiteScreenConfirmation(button, `${ticket}/${revision}/${day}`, async (press, live) => {
      const panel = currentPanel(button);
      const group = button.closest("[data-alpha-clock-repeat]");
      const localLabel = runtime.runSync(AlarmLabel);
      const before = read();
      const renders = (days: readonly number[]) => week.every(([number]) =>
        group?.querySelector(`[data-alpha-repeat-day="${number}"]`)?.getAttribute("aria-pressed") === String(days.includes(number)));
      const current = (latest: Clock) => live() && panel !== undefined && currentPanel(button) === panel
        && group?.contains(button) === true && !button.disabled && sameDraft(latest) && canToggleDay(latest, day)
        && latest.review.revision === revision && latest.hour === hour && latest.minute === minute
        && localLabel.snapshot() === label && renders(latest.days);
      if (!current(before)) return false;
      const expected = toggleDay(before, day);
      let dispatched: ReturnType<typeof pressRepeat> | undefined;
      if (!press(() => { dispatched = pressRepeat(day, current); })
        || dispatched === undefined || !Exit.isSuccess(await dispatched)) return false;
      return () => {
        const after = read();
        return currentPanel(button) === panel && group?.contains(button) === true && sameDraft(after)
          && after.review.revision === expected.review.revision && after.hour === before.hour && after.minute === before.minute
          && after.label === before.label && localLabel.snapshot() === label && after.snooze === before.snooze
          && after.days.length === expected.days.length && expected.days.every((entry) => after.days.includes(entry))
          && renders(expected.days);
      };
    });
  };
  const bind = (input: HTMLInputElement | null, field: DraftField) => {
    if (input === null || !(field === "Snooze minutes" ? canSnooze : canFill) || revision === undefined) return;
    const localLabel = runtime.runSync(AlarmLabel);
    const releaseVisit = bindScreenControlVisit(input, visit);
    const releaseFill = bindScreenFill(input, (value) => {
      const edit = field === "Alarm time" ? workflowTimeEdit(value) : field === "Snooze minutes" && /^(?:[1-9]|[1-5][0-9]|60)$/u.test(value)
        ? snoozeEdit(value) : undefined;
      const rendered = input.value;
      const panel = currentPanel(input);
      const sameVisit = (latest: Clock) => panel !== undefined && currentPanel(input) === panel && sameDraft(latest);
      const current = (latest: Clock) => sameVisit(latest) && latest.review.revision === revision
        && !input.disabled && input.value === rendered && localLabel.snapshot() === label && (
          edit?.type === "setTime" ? canSetTime(latest, edit.hour, edit.minute)
            : edit?.type === "setSnooze" ? canSetSnooze(latest, edit.minutes)
              : field === "Alarm label" && value.isWellFormed() && !/[\p{Cc}\u2028\u2029]/u.test(value) && canSetLabel(latest, value.length));
      if (!current(read())) return undefined;
      return {
        apply: () => {
          if (!edit) { void runtime.runPromiseExit(setAlarmLabel(value, current)); return; }
          void send(edit, current).then((result) => {
            if (edit.type === "setSnooze" && Exit.isSuccess(result)) setSnoozeInput((raw) => raw === snoozeInput ? null : raw);
          });
        },
        confirmed: () => {
          const after = read();
          return sameVisit(after) && after.review.revision === revision + 1 && input.value === value
            && (edit?.type === "setTime" ? after.hour === edit.hour && after.minute === edit.minute && localLabel.snapshot() === label
              : edit?.type === "setSnooze" ? after.snooze === edit.minutes && after.hour === hour && after.minute === minute && localLabel.snapshot() === label
                : after.hour === hour && after.minute === minute && after.label === value.length && localLabel.snapshot() === value);
        },
      };
    });
    return () => { releaseVisit(); releaseFill(); };
  };
  return { canDraft, canFill, canSnooze, bind, canRepeat, bindRepeat, pressRepeat, offersKind, bindKind, pressKind };
}

/** Review a Clock handoff inside Workflows. Clock reports only whether it opened. */
export function ClockPage({ runtime, panelRef, restoreFocus, thinClose }: ClockProps) {
  const machine = useMachine(runtime);
  const standalone = use(StandaloneView) === "Workflows";
  const labelService = runtime.runSync(AlarmLabel);
  const label = useSyncExternalStore(labelService.subscribe, labelService.snapshot, labelService.snapshot);
  const [snoozeInput, setSnoozeInput] = useState<string | null>(null);
  const state = machine.state;
  const { canDraft, canFill, canSnooze, bind, canRepeat, bindRepeat, pressRepeat, offersKind, bindKind, pressKind } =
    useClockDraft({ runtime, thinClose }, state, label, snoozeInput, setSnoozeInput);
  if (!state?.open) return null;
  const tell = (event: Event) => { if (machine.can(event)) void machine.send(event); };
  const time = `${String(state.hour).padStart(2, "0")}:${String(state.minute).padStart(2, "0")}`;
  const repeating = repeatDays(state.days);
  const receipt = state.receipt === "NoReceipt" ? state.lastReceipt : state.receipt;
  const disabled = busy(state);
  const close = { type: "closeClock" } as const;
  const canSetTime = machine.can({ type: "setTime", hour: state.hour, minute: state.minute });
  const canSetLabel = machine.can({ type: "setLabel", chars: label.length });
  const canSetSnooze = machine.can({ type: "setSnooze", minutes: state.snooze });
  const ownerOnly = standalone ? "" : undefined;
  return <Dialog open modal={false} onOpenChange={(open) => { if (!open) tell(close); }}>
    <DialogContent withAskAlpha ref={panelRef}
      aria-label="Clock alarms" aria-labelledby={undefined} aria-describedby={undefined}
      data-alpha-suite-layer={thinClose === undefined ? undefined : workflowsClockLayer}
      className="absolute inset-0 mx-0 max-h-none max-w-none translate-y-0 gap-0 overflow-hidden rounded-none bg-background px-6 pt-[max(var(--alpha-native-inset-top,0px),env(safe-area-inset-top))] pb-[max(--spacing(4),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px)))] text-foreground shadow-none"
      onInteractOutside={(event) => event.preventDefault()}
      onCloseAutoFocus={(event) => {
        event.preventDefault();
        void runtime.runPromiseExit(Effect.flatMap(Shell, (shell) => shell.get())).then((exit) => {
          if (Exit.isSuccess(exit) && exit.value.assistant === "Bar") restoreFocus();
        });
      }}>
      <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain">
        <header className="mb-6 flex items-center gap-3">
          <Button variant="ghost" size="icon" aria-label="Close Clock" disabled={!machine.can(close)} onClick={() => tell(close)}
            ref={thinClose?.bind} data-alpha-suite-control={thinClose?.destination}>
            <ChevronLeft />
          </Button>
          <DialogTitle className="font-display text-home-display leading-normal font-light">Alarms</DialogTitle>
        </header>
        <div className="contents" data-screen-withheld={canDraft ? undefined : ownerOnly}>{!state.clock ? <EmptyState icon={<ClockIcon />} title="Clock unavailable" /> : <>
          <div className="mb-6 grid grid-cols-2 gap-2">
            {actions.map(([kind, title]) => {
              const pick = { type: "pick", wanted: kind } as const;
              const offered = offersKind(kind) && machine.can(pick);
              return <Button key={kind} variant="secondary" aria-pressed={kind === state.kind}
                ref={offered ? (button) => bindKind(button, kind) : undefined}
                data-alpha-suite-control={offered ? workflowsClockLayer : undefined}
                data-screen-withheld={offered ? undefined : ownerOnly}
                className={cn("h-auto justify-start rounded-action p-3.5 leading-normal", picked)}
                disabled={kind !== state.kind && !machine.can(pick)} onClick={(event) => {
                  if (machine.can(pick)) pressKind(event.currentTarget, kind, event.isTrusted);
                }}>{title}</Button>;
            })}
          </div>
          {state.kind === "SetAlarm" && <>
            <label className="mb-4.5 grid gap-2 text-sm leading-normal">Alarm time
              <Input type="time" aria-label="Alarm time" value={time} className={cn(field, "text-title")} disabled={!canSetTime}
                data-alpha-suite-control={canFill ? "" : undefined} data-screen-value-withheld={ownerOnly}
                ref={canFill ? (input) => bind(input, "Alarm time") : undefined} onChange={(event) => {
                  const edit = workflowTimeEdit(event.currentTarget.value);
                  if (edit) tell(edit);
              }} />
            </label>
            <label className="mb-3.5 grid gap-2 text-sm leading-normal">Label
              <Input aria-label="Alarm label" value={label} className={field} maxLength={maxLabel} disabled={!canSetLabel}
                data-alpha-suite-control={canFill ? "" : undefined} data-screen-value-withheld={ownerOnly}
                ref={canFill ? (input) => bind(input, "Alarm label") : undefined}
                onChange={(event) => void runtime.runPromiseExit(setAlarmLabel(event.currentTarget.value))} />
            </label>
            {state.repeats && <fieldset className="mb-4.5" data-alpha-clock-repeat=""
              data-alpha-draft-revision={canRepeat ? state.review.revision : undefined}
              data-screen-withheld={canRepeat ? undefined : ownerOnly}>
              <legend className="mb-2 px-0.5 text-sm leading-normal">Repeat</legend>
              <div className="flex flex-wrap gap-1.5">
                {week.map(([day, name]) => {
                  const toggleDay = { type: "toggleDay", day } as const;
                  return <Button key={day} variant="secondary" aria-label={`Repeat on ${name}`}
                    ref={canRepeat ? (button) => bindRepeat(button, day) : undefined} data-alpha-repeat-day={day}
                    data-alpha-suite-control={canRepeat && machine.can(toggleDay) ? "" : undefined}
                    className={cn("h-11 min-w-11 px-2.5 leading-normal font-normal", picked)}
                    aria-pressed={state.days.includes(day)} disabled={!machine.can(toggleDay)}
                    onClick={() => { if (machine.can(toggleDay)) void pressRepeat(day); }}>{name}</Button>;
                })}
              </div>
              <p className="mt-2 text-sm leading-normal text-muted-foreground">{repeating ? `Repeats ${repeating}` : "One time"}</p>
            </fieldset>}
          </>}
          {state.kind === "Snooze" && <label className="mb-4.5 grid gap-2 text-sm leading-normal" data-screen-withheld={canSnooze ? undefined : ownerOnly}>Snooze
            <Input aria-label="Snooze minutes" type="number" className={field} min={1} max={maxSnooze}
              value={snoozeInput ?? String(state.snooze)} disabled={!canSetSnooze}
              ref={canSnooze ? (input) => bind(input, "Snooze minutes") : undefined}
              data-alpha-suite-control={canSnooze ? "" : undefined} data-screen-value-withheld={ownerOnly}
              onChange={(event) => {
                const raw = event.currentTarget.value;
                setSnoozeInput(raw);
                const edit = snoozeEdit(raw);
                if (edit) tell(edit);
              }}
              onBlur={() => setSnoozeInput(null)} />
          </label>}
          <div className="contents" data-screen-withheld={ownerOnly}>
          {state.history.status === "Loading" && <Spinner aria-label="Reading the last Clock request" />}
          {state.history.status === "Failed" && machine.can({ type: "retryHistory" }) && (
            <Button variant="secondary" onClick={() => tell({ type: "retryHistory" })}>Retry Clock history</Button>
          )}
          <Button className={cn("mt-3 h-auto gap-1.5 rounded-panel p-4", state.review.showing && "disabled:opacity-100")} aria-label="Review Clock request"
            disabled={!machine.can({ type: "prepare" })}
            onClick={() => void runtime.runPromiseExit(reviewAlarm())}>Review<Share2 aria-hidden className="size-4.5" /></Button>
          {state.review.showing && <section data-alpha-review="" aria-label="Clock review" className="mt-4.5 rounded-xl bg-secondary p-4.5">
            <p className="mb-4 inline-block rounded-md bg-accent px-3 py-1.5 text-sm leading-snug font-semibold">{reviewText(state.kind, time, label, state.snooze, repeating)}</p>
            <Button ref={focus} variant="secondary" className="inline-block h-auto rounded-xl bg-foreground px-4.5 py-3.5 leading-normal text-background hover:bg-foreground/90" aria-label="Confirm Clock request"
              disabled={!machine.can({ type: "confirm" })}
              onClick={() => tell({ type: "confirm" })}>Open Clock</Button>
            <Button variant="ghost" className="inline-block h-auto p-3.5 leading-normal font-normal text-muted-foreground" aria-label="Cancel Clock review"
              disabled={!machine.can({ type: "cancelReview" })}
              onClick={() => tell({ type: "cancelReview" })}>Cancel</Button>
          </section>}
          {disabled && <Spinner aria-label="Opening Clock" />}
          {receipt !== "NoReceipt" && <p role="status" className="mt-4.5 text-sm leading-relaxed">{receipts[receipt]}</p>}
          </div>
        </>}</div>
      </div>
    </DialogContent>
  </Dialog>;
}
