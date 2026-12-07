// spec/app/notes/recording.md, "Story: Record a voice note"; spec/app/notes/recording.md, "Story: Discard a recording"; spec/app/notes/microphone.md, "The owner's screen reader hears Mic unavailable after asking to record while the browser denies the microphone"
import { Button, cn } from "@repo/ui";
import { Effect, Exit } from "effect";
import { Check, Mic, Pause, Square } from "lucide-react";
import { type MouseEvent, type ReactNode, type Ref, useCallback, useRef, useSyncExternalStore } from "react";
import { useMachine as useMic } from "../../gen/app__notes__microphone.react.ts";
import { useMachine } from "../../gen/app__notes__recording.react.ts";
import { Machine } from "../../gen/app__notes__recording.effect.vibe";
import type { Event } from "../../gen/app__notes__recording.ts";
import { useMachine as useVoice } from "../../gen/app__notes__voice.react.ts";
import { NoteDevice } from "../platform/index.vibe";
import type { Alpha } from "../runtime/ui.tsx";
import { reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import { RecordingDisplay, control, levelCount, sameTake, type RecorderVisit } from "./recording.vibe";
import { From } from "../runtime/index.vibe";

function elapsed(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds <= 0) return "0:00";
  const whole = Math.floor(seconds);
  const hours = Math.floor(whole / 3600);
  const minutes = Math.floor(whole / 60) % 60;
  const remainder = String(whole % 60).padStart(2, "0");
  return hours ? `${hours}:${String(minutes).padStart(2, "0")}:${remainder}` : `${minutes}:${remainder}`;
}

const actionClass = "h-auto min-h-14 min-w-0 flex-1 whitespace-normal rounded-lg px-4 py-3 text-md in-data-[alpha-title-row]:flex-none";
const motionLayer = "notes-recording-active";
const discardReviewLayer = "notes-recording-discard-review";
type Motion = "pause" | "resume";

function readRecorder(runtime: Alpha["runtime"]) {
  return runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
}

function captureKeep(runtime: Alpha["runtime"], button: HTMLButtonElement) {
  const warning = button.closest("[data-alpha-recorder-discard]");
  const pane = warning?.closest(`[data-alpha-thin-layer="${discardReviewLayer}"]`);
  const before = readRecorder(runtime);
  if (!warning || !pane || before.ask !== "AskDiscard" || before.owner <= 0 || before.take <= 0 || before.capture <= 0
    || before.calling || before.recovered || (before.phase !== "Recording" && before.phase !== "Paused")) return undefined;
  return (anchor: Element) => {
    const after = readRecorder(runtime);
    return anchor === pane && pane.isConnected && !warning.isConnected && sameTake(after, before) && after.ask === "NoAsk"
      && after.phase === before.phase && after.erasing === before.erasing && !after.calling;
  };
}

const silence: readonly number[] = [];

const piece = "absolute inset-x-0 bg-alpha motion-safe:transition-transform motion-safe:duration-fast";

/**
 * The microphone's levels, newest on the right. Each bar is drawn at full height and scaled, its rounded ends caps
 * that move with it, so a new sample moves the bars on the compositor and never lays the row out again.
 */
function Levels({ levels, measuring }: { readonly levels: readonly number[]; readonly measuring: boolean }) {
  return (
    <div role="img" aria-label="Microphone levels" className="mt-6.5 flex h-24 shrink-0 items-center gap-0.75 [contain:layout_paint]">
      {Array.from({ length: levelCount }, (_, index) => {
        const raw = levels[levels.length - levelCount + index] ?? 0;
        const peak = Number.isFinite(raw) ? Math.max(0, Math.min(1, raw)) : 0;
        const reach = (Math.max(4, Math.round(Math.sqrt(peak) * 92)) - 4) / 2;
        return <span key={index} aria-hidden className="relative h-23 flex-1" style={{ opacity: measuring ? 1 : 0.35 }}>
          <span className={cn(piece, "inset-y-px")} style={{ scale: `1 ${(reach + 1) / 45}` }} />
          <span className={cn(piece, "top-11 h-0.5 rounded-t-clip")} style={{ translate: `0 ${-reach}px` }} />
          <span className={cn(piece, "top-11.5 h-0.5 rounded-b-clip")} style={{ translate: `0 ${reach}px` }} />
        </span>;
      })}
    </div>
  );
}

/** The levels of the take under way: the only part of the recorder drawn on every sample. */
function TakeLevels({ runtime, owner, take, measuring }: { readonly runtime: Alpha["runtime"]; readonly owner: number; readonly take: number; readonly measuring: boolean }) {
  const display = runtime.runSync(RecordingDisplay);
  const levelsNow = () => {
    const meter = display.snapshot();
    return meter.owner === owner && meter.take === take ? meter.levels : silence;
  };
  return <Levels levels={useSyncExternalStore(display.subscribe, levelsNow, levelsNow)} measuring={measuring} />;
}

type RecorderFrameProps = {
  readonly seconds: number;
  readonly levels: ReactNode;
  /** The status word drawn under the levels: only the words the v119 demo build showed. */
  readonly status: string;
  /** What a screen reader hears for the status, where it says more than the drawn word. */
  readonly spoken?: string | undefined;
  readonly onDiscard?: (() => void) | undefined;
  readonly discardRef?: Ref<HTMLButtonElement>;
  readonly details?: ReactNode;
  readonly review?: ReactNode;
  readonly actions: ReactNode;
  readonly screenLayer?: typeof motionLayer | typeof discardReviewLayer;
};

function RecorderFrame({ seconds, levels, status, spoken = status, onDiscard, discardRef, details, review, actions, screenLayer }: RecorderFrameProps) {
  const withheld = screenLayer === discardReviewLayer ? "" : undefined;
  return (
    <section aria-label="Voice recording" className="@container flex min-h-0 flex-1 flex-col px-6" data-alpha-subview="notes-recording"
      data-alpha-thin-layer={screenLayer} data-alpha-thin-describe={screenLayer ? "" : undefined}>
      <header className="flex min-h-14 shrink-0 items-center gap-4" data-screen-withheld={withheld}>
        <h2 className="flex-1 font-display text-title leading-serif font-light">Voice note</h2>
        <Button ref={discardRef} variant="ghost" className="min-w-0 px-1 font-normal text-muted-foreground" aria-label="Discard recording"
          disabled={onDiscard === undefined} onClick={onDiscard}>Discard</Button>
      </header>
      <div className="flex min-h-0 flex-1 flex-col justify-center overflow-y-auto py-6" data-screen-withheld={withheld}>
        <span role="timer" className="whitespace-nowrap font-display text-recorder-timer font-light tabular-nums" aria-label="Recording duration" style={{ fontSize: "min(var(--text-recorder-timer), 20cqw)" }}>{elapsed(seconds)}</span>
        {levels}
        <p role="status" className="mt-3 min-h-5.5 text-sm text-muted-foreground">
          {spoken === status ? status : <><span aria-hidden>{status}</span><span className="sr-only">{spoken}</span></>}
        </p>
        {details}
      </div>
      {review}
      <div className="flex shrink-0 items-center gap-3 pt-5 pb-[calc(max(6.75rem,var(--alpha-dock-overlap,0px),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px)))+--spacing(4))] in-data-[alpha-title-row]:flex-col in-data-[alpha-title-row]:items-stretch"
        data-screen-withheld={withheld}>
        {actions}
      </div>
    </section>
  );
}

export function MicrophoneUnavailable({ onRecord, onDiscard }: { readonly onRecord: () => void; readonly onDiscard: () => void }) {
  return <RecorderFrame seconds={0} levels={<Levels levels={silence} measuring={false} />} status="" onDiscard={onDiscard}
    details={<p role="alert" className="sr-only">Mic unavailable</p>} actions={<>
    <Button variant="secondary" className={actionClass} onClick={onRecord}><Mic className="size-5" /> Record</Button>
    <Button className={actionClass} disabled><Square className="size-5" /> Stop recording</Button>
  </>} />;
}

export function Recording({ runtime }: { readonly runtime: Alpha["runtime"] }) {
  const recording = useMachine(runtime);
  const mic = useMic(runtime);
  const voice = useVoice(runtime);
  const device = runtime.runSync(NoteDevice);
  const display = runtime.runSync(RecordingDisplay);
  const state = recording.state;
  const matchingNow = () => {
    const meter = display.snapshot();
    return state !== undefined && meter.owner === state.owner && meter.take === state.take;
  };
  const matchingTake = useSyncExternalStore(display.subscribe, matchingNow, matchingNow);
  const secondsNow = () => (matchingNow() ? display.snapshot().seconds : 0);
  const seconds = useSyncExternalStore(display.subscribe, secondsNow, secondsNow);
  const confirming = state?.ask === "AskDiscard";
  const restoreDiscardRef = useRef(false);
  const proposedMotionRef = useRef<{ attempt: { applied: boolean }; confirmed: (anchor: Element) => boolean } | undefined>(undefined);
  const keepRef = useCallback((button: HTMLButtonElement | null) => {
    if (button === null) return;
    button.focus({ preventScroll: true });
    const warning = button.closest("[data-alpha-recorder-discard]") ?? undefined;
    const retire = thinScreenDestination(button, () => captureKeep(runtime, button), warning);
    return () => {
      retire();
      restoreDiscardRef.current = true;
    };
  }, [runtime]);
  const discardRef = (button: HTMLButtonElement | null) => {
    if (button === null || button.disabled || !restoreDiscardRef.current) return;
    restoreDiscardRef.current = false;
    if (button.ownerDocument.activeElement === button.ownerDocument.body) button.focus({ preventScroll: true });
  };
  if (state === undefined) return null;
  const send = (event: Event) => void recording.send(event, From.owner);
  const can = (event: Event) => recording.can(event, "Owner");
  const room = {
    allowed: mic.state?.mic.grant === "Granted",
    free: device.available,
    front: true,
    silent: voice.state?.play.status !== "Loading",
  } as const;
  const resume = { type: "resume", take: state.take, room } as const;
  const active = state.phase === "Recording";
  const paused = state.phase === "Paused";
  const turning = state.phase === "Stopping" || (state.phase === "Keeping" && state.keeping.outcome !== "Unknown");
  const measuring = active && matchingTake;
  const canStop = can({ type: "stop", take: state.take });
  const canSave = can({ type: "keepPartial" });
  const askDiscard = { type: "askDiscard", take: state.take, captureReady: measuring } as const;
  const cancelDiscard = { type: "cancelDiscard", take: state.take } as const;
  const confirmDiscard = { type: "confirmDiscard", take: state.take } as const;
  const canCancel = can(cancelDiscard);
  const status = active ? (measuring ? "Recording" : "Starting…") : paused ? "Paused" : turning ? "Saving…" : "";
  const activeVisit = (active || paused) && matchingTake && state.owner > 0 && state.take > 0 && state.capture > 0
    && !state.recovered && !state.calling;
  const motionScope = activeVisit && !confirming;
  const keepScope = activeVisit && confirming && canCancel;
  const pause = { type: "pause", take: state.take } as const;
  const offersMotion = motionScope && (active ? can(pause) : can(resume));
  const visit: RecorderVisit = { owner: state.owner, take: state.take, capture: state.capture };
  const read = () => readRecorder(runtime);
  const phaseFor = (kind: Motion) => kind === "pause" ? "Paused" : "Recording";
  const sameVisit = (current: ReturnType<typeof read>) => sameTake(current, visit) && current.ask === "NoAsk" && !current.calling;
  const captureMotion = (button: HTMLButtonElement, kind: Motion) => {
    const pane = button.closest(`[data-alpha-thin-layer="${motionLayer}"]`);
    const current = read();
    if (!offersMotion || !pane || !sameVisit(current) || current.phase !== (kind === "pause" ? "Recording" : "Paused")) return undefined;
    const attempt = { applied: false };
    return { attempt, confirmed: (anchor: Element) => {
      const after = read();
      return attempt.applied && anchor === pane && pane.isConnected && sameVisit(after) && after.phase === phaseFor(kind)
        && pane.querySelector('[role="status"]')?.textContent?.trim() === phaseFor(kind);
    } };
  };
  const bindMotion = (button: HTMLButtonElement | null, kind: Motion) => {
    if (!button) return;
    return thinScreenDestination(button, () => {
      proposedMotionRef.current = captureMotion(button, kind);
      return proposedMotionRef.current?.confirmed;
    }, `${visit.owner}/${visit.take}/${visit.capture}/${kind}`, "read");
  };
  const bindPause = (button: HTMLButtonElement | null) => bindMotion(button, "pause");
  const bindResume = (button: HTMLButtonElement | null) => bindMotion(button, "resume");
  const onMotion = (event: MouseEvent<HTMLButtonElement>, kind: Motion) => {
    const button = event.currentTarget;
    const captured = proposedMotionRef.current ?? captureMotion(button, kind);
    proposedMotionRef.current = undefined;
    const moved = runtime.runPromise(control(kind, state.take, motionScope && !event.isTrusted ? visit : undefined));
    reportScreenPress(button, moved.then((result) => {
      if (result === false) return false;
      if (captured) captured.attempt.applied = result === true;
      return () => {
        const root = seeScreen(button.ownerDocument)?.root;
        const selector = `[data-alpha-thin-layer="${motionLayer}"]`;
        const pane = root?.matches(selector) ? root : root?.querySelector(selector);
        return pane != null && pane.getClientRects().length > 0 && captured?.confirmed(pane) === true;
      };
    }));
  };
  const motionAttrs = {
    "data-alpha-thin-control": offersMotion ? motionLayer : undefined,
    "data-screen-press-receipt": offersMotion ? "" : undefined,
    "data-screen-observe-only": offersMotion ? undefined : "",
  };
  const keepRecording = (button: HTMLButtonElement) => {
    const returned = captureKeep(runtime, button);
    const cancelled = recording.send(cancelDiscard, From.owner);
    reportScreenPress(button, cancelled.then((result) => Exit.isSuccess(result) ? () => {
      const root = seeScreen(button.ownerDocument)?.root;
      const selector = `[data-alpha-thin-layer="${motionLayer}"]`;
      const pane = root?.matches(selector) ? root : root?.querySelector(selector);
      return pane != null && pane.getClientRects().length > 0 && returned?.(pane) === true;
    } : false));
  };

  return <RecorderFrame seconds={seconds} levels={<TakeLevels runtime={runtime} owner={state.owner} take={state.take} measuring={measuring} />} status={status}
    spoken={paused && state.recovered ? "Recovered recording" : status}
    screenLayer={keepScope ? discardReviewLayer : motionScope ? motionLayer : undefined}
    onDiscard={can(askDiscard) ? () => send(askDiscard) : undefined}
    discardRef={discardRef}
    details={state.phase === "Failed" && <p role="alert" className="sr-only">
      {state.damaged ? "Only part of this recording could be recovered" : "Recording stopped. The saved audio is still here."}
    </p>}
    review={confirming && <div role="group" aria-label="Discard this recording?" data-alpha-recorder-discard="" className="my-3 flex shrink-0 flex-wrap items-center gap-3"
      onKeyDown={(event) => {
        if (event.key !== "Escape" || !canCancel) return;
        event.preventDefault();
        event.stopPropagation();
        send(cancelDiscard);
      }}>
      <span className="flex-1">Discard?</span>
      {canCancel && <Button ref={keepRef} variant="secondary" className="rounded-dictation-type px-4"
        data-alpha-thin-control={keepScope ? motionLayer : undefined} data-screen-press-receipt={keepScope ? "" : undefined}
        data-screen-observe-only={keepScope ? undefined : ""} onClick={(event) => keepRecording(event.currentTarget)}>Keep</Button>}
      {can(confirmDiscard) && <Button className="rounded-dictation-type bg-foreground px-4 text-background hover:bg-foreground/90"
        data-screen-withheld={keepScope ? "" : undefined} onClick={() => send(confirmDiscard)}>Discard</Button>}
      </div>}
    actions={<>
      {(active || paused || turning) && (
        active
          ? <Button ref={offersMotion ? bindPause : undefined} variant="secondary" className={actionClass} disabled={!can(pause)} {...motionAttrs} onClick={(event) => onMotion(event, "pause")}><Pause className="size-5" /> Pause</Button>
          : <Button ref={offersMotion ? bindResume : undefined} variant="secondary" className={actionClass} disabled={!can(resume)} {...motionAttrs} onClick={(event) => onMotion(event, "resume")}><Mic className="size-5" /> Resume</Button>
      )}
      {can({ type: "lookUp" }) && <Button variant="secondary" className={actionClass} onClick={() => send({ type: "lookUp" })}>Check again</Button>}
      {canSave
        ? <Button className={actionClass} onClick={() => send({ type: "keepPartial" })}><Check className="size-5" /> Save recording</Button>
        : <Button className={actionClass} disabled={!canStop} onClick={() => void runtime.runPromise(control("stop", state.take))}><Square className="size-5" /> {turning ? "Saving…" : "Stop recording"}</Button>}
    </>}
  />;
}
