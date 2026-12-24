// spec/app/clock/alarms.md, "Story: Manage my alarms"; spec/app/clock/alarms.md, "Ask Alpha can review a saved alarm only while it is idle and its settings are loaded"; spec/app/clock/index.md, "One sheet opens at a time, and editing an alarm requires a positive alarm id"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
import type { ClockSound } from "@repo/launcher-records";
import { Button, Chip, ChoiceSelect, Input, Label, Sheet, SheetContent, Switch } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import { Minus, Plus, Trash2, Volume2 } from "lucide-react";
import { type RefObject, use, useMemo, useRef, useState } from "react";
import type { ClockView } from "../../gen/app__clock.ts";
import { Machine as ClockViewMachine } from "../../gen/app__clock.effect.vibe";
import { useMachine as useClockView } from "../../gen/app__clock.react.ts";
import { type Alarm, Machine as AlarmsMachine } from "../../gen/app__clock__alarms.effect.vibe";
import { useMachine as useAlarms } from "../../gen/app__clock__alarms.react.ts";
import { alarmLabelUnits, defaultSnooze, savedAlarmReady } from "../../gen/app__clock__alarms.ts";
import type { Machine as ToastsMachine } from "../../gen/app__notices__toasts.effect.vibe";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, layerVisit, screenControlVisit, screenFullyVisible, seeScreen } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, suiteScreenReview } from "../assistant/suite-web-screen.ts";
import type { Said } from "../notices/index.vibe";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { StandaloneView } from "../surface.ts";
import { type AlarmDraft, createAlarm, deleteAlarmWithUndo, reviewsAlarmTime, sameSavedAlarm, sameSavedAlarmMeta, shownSavedAlarm, updateAlarm } from "./alarms.vibe";
import { playChimePulse } from "./chime.ts";
import { ALARM_SOUNDS, type AlarmMeta, SNOOZE_OPTIONS, isAlarmSound } from "./records.ts";
import { activeClockRecords } from "./shelf.vibe";
import type { ClockResident } from "./sync.vibe";
import {
  DAYS_MASK_EVERY_DAY,
  DAYS_MASK_WEEKDAYS,
  DAYS_MASK_WEEKENDS,
  DAY_FULL_NAMES,
  DAY_INITIALS,
  formatAlarmCountdown,
  formatAlarmTime,
  hasDayBit,
  nextAlarmFireAt,
  toggleDayBit,
} from "./time.ts";
import { useClockMeta, useClockReading } from "./useClockStore.ts";

const soundChoices = ALARM_SOUNDS.map(({ id, label }) => ({ value: id, label }));
const snoozeChoices = SNOOZE_OPTIONS.map((minutes) => ({ value: String(minutes), label: `${minutes}m` }));

export interface AlarmEditorOpening {
  readonly alarm: Pick<Alarm, "id" | "revision">;
  readonly remoteId: string;
  accepted?: true;
  mounted?: { readonly root: HTMLElement; readonly visit: number };
}

export interface AlarmEditorSheetProps {
  /** Resident Clock runtime plus Toasts for undoable delete. */
  runtime: ManagedRuntime.ManagedRuntime<ClockResident | ClockViewMachine | ToastsMachine | Said, unknown>;
  /** Alarm id being edited, or undefined when creating a new alarm. */
  alarmId?: number;
  /** Called when the sheet closes or finishes saving/deleting. */
  onClose: (current?: (state: ClockView) => boolean) => Promise<boolean>;
  /** The retained Clock tabs beneath an existing alarm editor. */
  returnTabs?: RefObject<HTMLDivElement | null>;
  /** The current Ask Alpha opening, if the owner named a saved alarm row. */
  opening?: RefObject<AlarmEditorOpening | undefined>;
}

interface AlarmEditorFormProps {
  readonly runtime: AlarmEditorSheetProps["runtime"];
  readonly existing?: Alarm;
  readonly existingMeta?: AlarmMeta;
  readonly hour24: boolean;
  readonly onClose: AlarmEditorSheetProps["onClose"];
  readonly returnTabs?: AlarmEditorSheetProps["returnTabs"];
  readonly opening?: AlarmEditorSheetProps["opening"];
  readonly mountedForm: RefObject<MountedAlarmForm | null>;
  readonly savingAlarm: RefObject<boolean>;
}

type MountedAlarmForm = { readonly root: HTMLElement; readonly draft: AlarmDraft; readonly revision: string | undefined; readonly pristine: boolean };

const repeatPresets = [
  { label: "Weekdays", mask: DAYS_MASK_WEEKDAYS },
  { label: "Weekends", mask: DAYS_MASK_WEEKENDS },
  { label: "Every day", mask: DAYS_MASK_EVERY_DAY },
  { label: "One-time", mask: 0 },
] as const;

const presetChip = "text-xs [&_button]:px-2.5";

type DraftTime = Pick<AlarmDraft, "hour" | "minute">;
type TimeStep = { readonly part: "hour"; readonly offset: -1 | 1 | 12 } | { readonly part: "minute"; readonly offset: -1 | 1 };

function steppedTime(time: DraftTime, { part, offset }: TimeStep): DraftTime {
  return part === "hour" ? { ...time, hour: (time.hour + offset + 24) % 24 }
    : { ...time, minute: (time.minute + offset + 60) % 60 };
}

function matchesSavedAlarm(runtime: AlarmEditorFormProps["runtime"], alarm: Alarm, meta: AlarmMeta) {
  const live = runtime.runSync(Effect.flatMap(AlarmsMachine, (machine) => machine.get())).items.find(({ id }) => id === alarm.id);
  const stored = runtime.runSync(activeClockRecords()).snapshot().alarms.get(alarm.id);
  return stored !== undefined && sameSavedAlarm(live, alarm) && sameSavedAlarmMeta(stored, meta);
}

function captureSavedAlarmDiscard(
  runtime: AlarmEditorFormProps["runtime"],
  mountedForm: RefObject<MountedAlarmForm | null>,
  returnTabs: RefObject<HTMLDivElement | null> | undefined,
  existing: Alarm | undefined,
  existingMeta: AlarmMeta | undefined,
  savedEditor: string | undefined,
  draft: AlarmDraft,
  onClose: AlarmEditorFormProps["onClose"],
  button: HTMLButtonElement,
) {
  const editor = mountedForm.current?.root;
  const tabs = returnTabs?.current;
  if (savedEditor === undefined || existing === undefined || existingMeta === undefined || !editor || !tabs) return undefined;
  const visit = layerVisit(editor);
  if (visit === undefined) return undefined;
  const saved = () => matchesSavedAlarm(runtime, existing, existingMeta);
  const current = (latest: ClockView) => mountedForm.current?.root === editor && layerVisit(editor) === visit && returnTabs?.current === tabs
    && latest.tab === "Alarms" && latest.sheet.tag === "EditAlarm" && latest.sheet.alarmId === existing.id && saved()
    && editor.contains(button) && !button.disabled && screenFullyVisible(button) && screenControlVisit(button) === draft
    && seeScreen(editor.ownerDocument)?.root === editor;
  const read = () => runtime.runSync(Effect.flatMap(ClockViewMachine, (machine) => machine.get()));
  if (!current(read())) return undefined;
  return { close: () => onClose(current), arrived: (anchor: Element) => {
    const latest = read();
    return anchor === tabs && returnTabs?.current === tabs && !editor.isConnected && latest.tab === "Alarms"
      && latest.sheet.tag === "NoSheet" && saved()
      && tabs.querySelector("[role='tabpanel'][data-state='active'] [aria-label='Alarms']") !== null;
  } };
}

function captureSavedAlarmSave(
  runtime: AlarmEditorFormProps["runtime"],
  mountedForm: RefObject<MountedAlarmForm | null>,
  savingAlarm: RefObject<boolean>,
  returnTabs: RefObject<HTMLDivElement | null> | undefined,
  existing: Alarm | undefined,
  existingMeta: AlarmMeta | undefined,
  draft: AlarmDraft,
  onClose: AlarmEditorFormProps["onClose"],
  button: HTMLButtonElement,
) {
  const editor = mountedForm.current?.root;
  const tabs = returnTabs?.current;
  if (existing === undefined || existingMeta === undefined || !editor || !tabs) return undefined;
  const visit = layerVisit(editor);
  if (visit === undefined) return undefined;
  const sameEditor = (where: ClockView) => where.tab === "Alarms" && where.sheet.tag === "EditAlarm"
    && where.sheet.alarmId === existing.id && returnTabs?.current === tabs;
  const readClock = () => runtime.runSync(Effect.flatMap(ClockViewMachine, (machine) => machine.get()));
  const current = () => sameEditor(readClock()) && mountedForm.current?.root === editor
    && layerVisit(editor) === visit && editor.contains(button) && !button.disabled && screenFullyVisible(button)
    && screenControlVisit(button) === draft && seeScreen(button.ownerDocument)?.root === editor;
  if (!current()) return undefined;
  return async (approved: () => Promise<boolean>) => {
    if (!await approved() || savingAlarm.current || !current()) return "refused" as const;
    savingAlarm.current = true;
    try {
      const saved = await runtime.runPromise(updateAlarm(existing.id, draft, { original: existing, meta: existingMeta, current }));
      if (typeof saved === "string") return saved;
      const revision = shownSavedAlarm(saved.alarm);
      const savedNow = () => matchesSavedAlarm(runtime, saved.alarm, saved.meta);
      const closeSaved = (where: ClockView) => {
        const mounted = mountedForm.current;
        return sameEditor(where) && mounted !== null && savedNow() && seeScreen(button.ownerDocument)?.root === mounted.root
          && (mounted.root === editor && layerVisit(editor) === visit && mounted.draft === draft
            || mounted.revision === revision && mounted.pristine);
      };
      if (!await onClose(closeSaved)) return "uncertain" as const;
      return (anchor: Element) => {
        const latest = readClock();
        return anchor === tabs && returnTabs?.current === tabs && mountedForm.current === null
          && latest.tab === "Alarms" && latest.sheet.tag === "NoSheet" && savedNow()
          && Array.from(tabs.querySelectorAll("[data-alpha-alarm-revision]"))
            .some((row) => row.getAttribute("data-alpha-alarm-revision") === revision);
      };
    } finally {
      savingAlarm.current = false;
    }
  };
}

function bindAlarmTimeStep(
  button: HTMLButtonElement | null,
  timeLayer: string | undefined,
  timeVisit: string | undefined,
  time: DraftTime,
  hour24: boolean,
  step: TimeStep,
  liveSheet: (button: HTMLButtonElement) => Element | null | undefined,
  requireVisible: boolean,
) {
  if (button === null || timeVisit === undefined || timeLayer === undefined) return undefined;
  return suiteScreenDestination(button, () => {
    const sheet = liveSheet(button);
    const clock = button.closest("[data-alpha-clock-draft-time]");
    if (!sheet || !clock || (requireVisible && !screenFullyVisible(button)) || clock.getAttribute("data-alpha-draft-revision") !== timeVisit) return undefined;
    const next = steppedTime(time, step);
    const nextDisplay = formatAlarmTime(next.hour, next.minute, hour24);
    const [shownHour, shownMinute] = nextDisplay.time.split(":");
    const nextVisit = JSON.stringify([next.hour, next.minute, hour24]);
    const selected = (label: string) => clock.querySelector(`[aria-label="${label}"]`)?.textContent;
    return (anchor) => anchor === sheet && clock === button.closest("[data-alpha-clock-draft-time]")
      && (!requireVisible || liveSheet(button) === sheet)
      && clock.getAttribute("data-alpha-draft-revision") === nextVisit
      && selected("Selected hour") === shownHour && selected("Selected minute") === shownMinute
      && selected("Toggle AM or PM") === (hour24 ? undefined : nextDisplay.period);
  }, timeVisit);
}

function createSavedAlarmBindings(input: {
  readonly runtime: AlarmEditorFormProps["runtime"];
  readonly mountedForm: RefObject<MountedAlarmForm | null>;
  readonly savingAlarm: RefObject<boolean>;
  readonly returnTabs: RefObject<HTMLDivElement | null> | undefined;
  readonly existing: Alarm | undefined;
  readonly existingMeta: AlarmMeta | undefined;
  readonly savedEditor: string | undefined;
  readonly savedVisit: string | undefined;
  readonly standalone: boolean;
  readonly offersDiscard: boolean;
  readonly offersSave: boolean;
  readonly offerSavedCancel: boolean;
  readonly offerSavedVibrate: boolean;
  readonly vibrate: boolean;
  readonly draft: AlarmDraft;
  readonly onClose: AlarmEditorFormProps["onClose"];
}) {
  const { runtime, mountedForm, savingAlarm, returnTabs, existing, existingMeta, savedEditor, savedVisit, standalone, offersDiscard, offersSave, offerSavedCancel, offerSavedVibrate, vibrate, draft, onClose } = input;
  const liveSavedSheet = (element: HTMLButtonElement) => {
    if (existing === undefined || savedVisit === undefined) return undefined;
    const sheet = element.closest("[data-alpha-suite-layer='clock-alarm-edit']");
    if (!sheet?.isConnected || sheet.getAttribute("data-alpha-suite-ready") !== savedVisit) return undefined;
    const [clock, stored] = runtime.runSync(Effect.all([
      Effect.flatMap(ClockViewMachine, (machine) => machine.get()), Effect.flatMap(AlarmsMachine, (machine) => machine.get()),
    ]));
    return clock.tab === "Alarms" && clock.sheet.tag === "EditAlarm" && clock.sheet.alarmId === existing.id
      && stored.items.some(({ id, phase, revision }) => id === existing.id && phase === "Idle" && revision === existing.revision)
      ? sheet : undefined;
  };
  const bindSavedCancel = (element: HTMLButtonElement | null) => {
    if (!element || !returnTabs || !offerSavedCancel) return undefined;
    return suiteScreenDestination(element, () => {
      const sheet = liveSavedSheet(element);
      const tabs = returnTabs.current;
      if (!sheet || !tabs) return undefined;
      return (anchor) => {
        const returned = runtime.runSync(Effect.flatMap(ClockViewMachine, (machine) => machine.get()));
        return anchor === tabs && returnTabs.current === tabs && !sheet.isConnected && returned.tab === "Alarms" && returned.sheet.tag === "NoSheet"
          && tabs.querySelector("[role='tabpanel'][data-state='active'] [aria-label='Alarms']") !== null;
      };
    }, savedVisit);
  };
  const captureDiscard = (button: HTMLButtonElement) =>
    offersDiscard ? captureSavedAlarmDiscard(runtime, mountedForm, returnTabs, existing, existingMeta, savedEditor, draft, onClose, button) : undefined;
  const bindDiscard = (button: HTMLButtonElement | null) => {
    if (!button || !offersDiscard) return;
    const release = bindScreenControlVisit(button, draft);
    if (!standalone) return release;
    const cancelReview = suiteScreenReview(button, draft, () => {
      const mounted = captureDiscard(button);
      return Promise.resolve(mounted === undefined ? undefined : {
        title: "Discard alarm changes?", detail: "Close this editor and discard its unsaved changes. The saved alarm stays unchanged.",
        perform: async (approved) => await approved() && await mounted.close() ? mounted.arrived : "refused",
      });
    });
    return () => { release(); cancelReview(); };
  };
  const captureSave = (button: HTMLButtonElement) =>
    offersSave ? captureSavedAlarmSave(runtime, mountedForm, savingAlarm, returnTabs, existing, existingMeta, draft, onClose, button) : undefined;
  const bindSave = (button: HTMLButtonElement | null) => {
    if (!button || !offersSave) return;
    const release = bindScreenControlVisit(button, draft);
    if (!standalone) return release;
    const saveReview = suiteScreenReview(button, draft, () => {
      const perform = captureSave(button);
      return Promise.resolve(perform === undefined ? undefined
        : { title: "Save alarm changes?", detail: "Save this alarm's edited time. It will stay off.", perform });
    });
    return () => { release(); saveReview(); };
  };
  const bindSavedVibrate = (element: HTMLButtonElement | null) => {
    if (!element || !offerSavedVibrate) return undefined;
    return suiteScreenDestination(element, () => {
      const sheet = liveSavedSheet(element);
      if (!sheet || element.getAttribute("aria-checked") !== String(vibrate)) return undefined;
      return (anchor) => anchor === sheet && liveSavedSheet(element) === sheet
        && element.getAttribute("aria-checked") === String(!vibrate);
    }, JSON.stringify([savedVisit, vibrate]));
  };
  return { liveSavedSheet, bindSavedCancel, captureDiscard, bindDiscard, captureSave, bindSave, bindSavedVibrate };
}

function AlarmTimePicker({ time, hour24, timeLayer, liveSavedSheet, onStep }: {
  readonly time: DraftTime;
  readonly hour24: boolean;
  readonly timeLayer: "clock-alarm-edit" | "clock-alarm-draft" | undefined;
  readonly liveSavedSheet: ReturnType<typeof createSavedAlarmBindings>["liveSavedSheet"];
  readonly onStep: (step: TimeStep) => void;
}) {
  const { hour, minute } = time;
  const display = formatAlarmTime(hour, minute, hour24);
  const offerSavedTime = timeLayer === "clock-alarm-edit";
  const timeVisit = timeLayer === undefined ? undefined : JSON.stringify([hour, minute, hour24]);
  const timeButton = (step: TimeStep) => ({
    "data-alpha-suite-control": timeLayer,
    "data-alpha-suite-row": offerSavedTime ? "" : undefined,
    onClick: () => onStep(step),
    ref: (button: HTMLButtonElement | null) => bindAlarmTimeStep(
      button, timeLayer, timeVisit, time, hour24, step,
      (el) => offerSavedTime ? liveSavedSheet(el) : el.closest(`[data-alpha-suite-layer='${timeLayer}']`),
      offerSavedTime,
    ),
  });
  return (
    <div className="flex items-center justify-center gap-4 rounded-tile bg-secondary px-4 py-2.5"
      data-alpha-clock-draft-time={timeVisit === undefined ? undefined : ""} data-alpha-draft-revision={timeVisit}>
      <div className="flex flex-col items-center gap-0.5">
        <Button variant="ghost" size="icon" aria-label="Increase hour" {...timeButton({ part: "hour", offset: 1 })}>
          <Plus aria-hidden className="size-4.5" />
        </Button>
        <span className="text-4xl font-light tracking-tight tabular-nums" aria-label="Selected hour">
          {display.time.split(":")[0]}
        </span>
        <Button variant="ghost" size="icon" aria-label="Decrease hour" {...timeButton({ part: "hour", offset: -1 })}>
          <Minus aria-hidden className="size-4.5" />
        </Button>
      </div>
      <span className="text-3xl font-light text-muted-foreground">:</span>
      <div className="flex flex-col items-center gap-0.5">
        <Button variant="ghost" size="icon" aria-label="Increase minute" {...timeButton({ part: "minute", offset: 1 })}>
          <Plus aria-hidden className="size-4.5" />
        </Button>
        <span className="text-4xl font-light tracking-tight tabular-nums" aria-label="Selected minute">
          {display.time.split(":")[1]}
        </span>
        <Button variant="ghost" size="icon" aria-label="Decrease minute" {...timeButton({ part: "minute", offset: -1 })}>
          <Minus aria-hidden className="size-4.5" />
        </Button>
      </div>
      {!hour24 && (
        <Button variant="outline" aria-label="Toggle AM or PM" {...timeButton({ part: "hour", offset: 12 })} className="ml-2 rounded-full">
          {display.period}
        </Button>
      )}
    </div>
  );
}

function AlarmEditorForm({ runtime, existing, existingMeta, hour24, onClose, returnTabs, opening, mountedForm, savingAlarm }: AlarmEditorFormProps) {
  const alarms = useTimed(runtime, useAlarms);
  const view = useClockView(runtime);
  const standalone = use(StandaloneView) === "Clock";

  const [time, setTime] = useState<DraftTime>(() => ({ hour: existing?.hour ?? 7, minute: existing?.minute ?? 0 }));
  const { hour, minute } = time;
  const [daysMask, setDaysMask] = useState<number>(() => existing?.daysMask ?? 0);
  const [labelEdit, setLabelEdit] = useState(() => ({ label: existingMeta?.label ?? "", typing: {} }));
  const { label, typing } = labelEdit;
  const [sound, setSound] = useState<ClockSound>(() => existingMeta?.sound ?? "radar");
  const [snoozeMinutes, setSnoozeMinutes] = useState<number>(() => existing?.snoozeMinutes ?? defaultSnooze);
  const [vibrate, setVibrate] = useState<boolean>(() => existing?.vibrate ?? true);
  const [saving, setSaving] = useState(false);
  const settings = useMemo(() => ({ hour, minute, daysMask, sound, snoozeMinutes, vibrate }),
    [hour, minute, daysMask, sound, snoozeMinutes, vibrate]);
  const draft = useMemo<AlarmDraft>(() => ({ ...settings, label }), [settings, label]);
  const labelVisit = useMemo(() => ({ existing, existingMeta, settings, typing }), [existing, existingMeta, settings, typing]);

  const countdownText = useClockReading(runtime, (now) => {
    const previewFire = now > 0 ? nextAlarmFireAt(hour, minute, daysMask, now) : 0;
    return previewFire > 0 ? formatAlarmCountdown(previewFire, now) : undefined;
  });

  const canClose = view.can({ type: "closeSheet" });
  const alarmSpec = { hour, minute, daysMask, snoozeMinutes, vibrate, fireAt: 1 } as const;
  const canSave = existing !== undefined ? alarms.can({ type: "update", id: existing.id, ...alarmSpec }) : canClose && alarms.can({ type: "create", ...alarmSpec });
  const canDelete = existing !== undefined && alarms.can({ type: "requestDelete", id: existing.id, now: untimed });
  const thinDraft = existing === undefined && !saving ? "clock-alarm-draft" : undefined;
  const repeatControl = standalone && thinDraft !== undefined ? "" : undefined;
  const timeUnchanged = existing !== undefined && hour === existing.hour && minute === existing.minute;
  const fieldsUnchanged = existing !== undefined && daysMask === existing.daysMask
    && label === (existingMeta?.label ?? "") && sound === (existingMeta?.sound ?? "radar") && snoozeMinutes === existing.snoozeMinutes;
  const settingsLoaded = existingMeta !== undefined && !existingMeta.incomplete;
  const savedEditor = existing !== undefined && savedAlarmReady(existing.phase, settingsLoaded)
    && !saving && canClose && view.state?.tab === "Alarms"
    && view.state.sheet.tag === "EditAlarm" && view.state.sheet.alarmId === existing.id
    ? shownSavedAlarm(existing) : undefined;
  const savedVisit = standalone ? savedEditor : undefined;
  const bindSavedLabel = (input: HTMLInputElement | null) => {
    if (!input || !existing) return;
    if (!existingMeta || !savedEditor) return bindScreenControlVisit(input, false);
    const release = bindScreenControlVisit(input, labelVisit);
    const unbind = bindScreenFill(input, (value) => {
      if (value.length > input.maxLength || !value.isWellFormed() || /[\p{Cc}\u2028\u2029]/u.test(value)) return;
      const editor = mountedForm.current?.root;
      if (!editor || mountedForm.current?.draft !== draft) return;
      const visit = layerVisit(editor);
      const current = (text: string) => {
        const mounted = mountedForm.current;
        const live = runtime.runSync(Effect.flatMap(ClockViewMachine, (machine) => machine.get()));
        return mounted?.root === editor && visit !== undefined && layerVisit(editor) === visit && mounted.revision === savedEditor
          && live.tab === "Alarms" && live.sheet.tag === "EditAlarm" && live.sheet.alarmId === existing.id
          && !savingAlarm.current && matchesSavedAlarm(runtime, existing, existingMeta)
          && editor.contains(input) && !input.disabled && !input.readOnly && screenControlVisit(input) === labelVisit
          && input.value === text && mounted.draft.label === text && seeScreen(input.ownerDocument)?.root === editor
          && screenFullyVisible(input);
      };
      if (!current(label)) return;
      return { apply: () => setLabelEdit({ label: value, typing }), waitForReadback: true, confirmed: () => current(value) };
    });
    return () => { unbind(); release(); };
  };
  const vibrateUnchanged = vibrate === existing?.vibrate;
  const pristine = fieldsUnchanged && timeUnchanged && vibrateUnchanged;
  const offersDiscard = savedEditor !== undefined && !pristine;
  const offersSave = savedEditor !== undefined && canSave && existing !== undefined && existingMeta !== undefined
    && reviewsAlarmTime(existing, existingMeta, draft);
  const bindForm = (body: HTMLDivElement | null) => {
    const root = body?.closest<HTMLElement>("[data-alpha-clock-sheet]") ?? null;
    mountedForm.current = root === null ? null : { root, draft, revision: savedEditor, pristine };
    const receipt = opening?.current;
    if (root === null || receipt === undefined || receipt.mounted !== undefined || savedVisit === undefined
      || savedVisit !== shownSavedAlarm(receipt.alarm) || existingMeta?.remoteId !== receipt.remoteId) return;
    const visit = layerVisit(root);
    if (visit !== undefined) receipt.mounted = { root, visit };
  };
  const offerSavedVibrate = savedVisit !== undefined && fieldsUnchanged && timeUnchanged;
  const offerSavedTime = savedVisit !== undefined && fieldsUnchanged && vibrateUnchanged;
  const offerSavedCancel = savedVisit !== undefined && pristine;
  const { liveSavedSheet, bindSavedCancel, captureDiscard, bindDiscard, captureSave, bindSave, bindSavedVibrate } = createSavedAlarmBindings({
    runtime, mountedForm, savingAlarm, returnTabs, existing, existingMeta, savedEditor, savedVisit, standalone, offersDiscard, offersSave, offerSavedCancel, offerSavedVibrate, vibrate, draft, onClose,
  });

  const inNewAlarm = standalone && thinDraft !== undefined && view.state?.sheet.tag === "NewAlarm";
  const timeLayer = offerSavedTime ? "clock-alarm-edit" : inNewAlarm ? thinDraft : undefined;

  const handleClose = () => {
    if (canClose) void onClose();
  };

  const handleSave = () => {
    if (!canSave || saving || savingAlarm.current) return;
    setSaving(true);
    if (existing !== undefined) {
      void runtime.runPromise(updateAlarm(existing.id, draft)).then(
        (saved) => {
          setSaving(false);
          if (typeof saved !== "string") void onClose();
        },
        () => setSaving(false),
      );
      return;
    }
    void runtime.runPromise(createAlarm(draft)).then(
      (createdId) => {
        setSaving(false);
        if (createdId > 0) void onClose();
      },
      () => setSaving(false),
    );
  };

  const handleDelete = () => {
    if (existing === undefined || !canDelete || saving) return;
    setSaving(true);
    void runtime.runPromise(deleteAlarmWithUndo(existing.id)).then(
      (ok) => {
        setSaving(false);
        if (ok) void onClose();
      },
      () => setSaving(false),
    );
  };

  return (
    <Sheet open onOpenChange={(opened) => (opened ? undefined : handleClose())}>
      <SheetContent
        data-alpha-clock-sheet=""
        data-screen-observe-only={existing !== undefined && !settingsLoaded ? "" : undefined}
        title={existing !== undefined ? "Edit alarm" : "New alarm"}
        description={existing?.enabled === false ? "This alarm will stay off." : countdownText}
        data-alpha-suite-layer={savedVisit === undefined ? thinDraft : "clock-alarm-edit"}
        data-alpha-suite-ready={savedVisit}
        withAskAlpha
        actions={
          <>
            <Button variant="ghost" ref={offersDiscard ? bindDiscard : offerSavedCancel ? bindSavedCancel : undefined}
              data-alpha-suite-control={thinDraft !== undefined || offerSavedCancel ? "clock-alarms" : offersDiscard && standalone ? "" : undefined}
              data-alpha-suite-row={offersDiscard && standalone ? "" : undefined}
              data-alpha-alarm-discard={offersDiscard ? "" : undefined} data-consequence={offersDiscard ? "destructive" : undefined}
              data-screen-press-receipt={offersDiscard ? "" : undefined} disabled={!canClose || saving} onClick={(event) => {
                const button = event.currentTarget;
                if (claimScreenPress(button, async () => {
                  const mounted = captureDiscard(button);
                  if (mounted === undefined || !await mounted.close()) return false;
                  return () => {
                    const front = seeScreen(button.ownerDocument)?.root;
                    const tabs = returnTabs?.current;
                    return tabs != null && front?.contains(tabs) === true && mounted.arrived(tabs);
                  };
                })) return;
                handleClose();
              }}>Cancel</Button>
            {existing !== undefined && (
              <Button variant="destructive" aria-label="Delete alarm" disabled={!canDelete || saving} onClick={handleDelete}>
                <Trash2 aria-hidden className="size-4.5" />
                Delete
              </Button>
            )}
            <Button ref={offersSave ? bindSave : undefined} data-consequence="outward"
              data-alpha-alarm-save={offersSave ? "" : undefined} data-screen-press-receipt={offersSave ? "" : undefined}
              data-screen-observe-only={existing !== undefined && !offersSave ? "" : undefined}
              data-alpha-suite-control={thinDraft !== undefined || (offersSave && standalone) ? "" : undefined}
              data-alpha-suite-row={offersSave && standalone ? "" : undefined} disabled={!canSave || saving} onClick={(event) => {
                const button = event.currentTarget;
                if (claimScreenPress(button, async () => {
                  const perform = captureSave(button);
                  const result = perform === undefined ? "refused" : await perform(() => Promise.resolve(true));
                  return result === "refused" ? false : () => {
                    const tabs = returnTabs?.current;
                    return typeof result === "function" && tabs != null && seeScreen(button.ownerDocument)?.root?.contains(tabs) === true && result(tabs);
                  };
                })) return;
                handleSave();
              }}>Save</Button>
          </>
        }
      >
        <div ref={bindForm} className="flex flex-col gap-3 py-1">
          <AlarmTimePicker time={time} hour24={hour24} timeLayer={timeLayer} liveSavedSheet={liveSavedSheet}
            onStep={(step) => setTime((previous) => steppedTime(previous, step))} />

          <div className="flex flex-col gap-2" data-alpha-draft-revision={repeatControl === undefined ? undefined : daysMask}>
            <div className="flex justify-between gap-1" role="group" aria-label="Repeat days">
              {DAY_INITIALS.map((initial, idx) => (
                <Chip
                  key={DAY_FULL_NAMES[idx]}
                  pressed={hasDayBit(daysMask, idx)}
                  aria-label={DAY_FULL_NAMES[idx]}
                  data-alpha-suite-control={repeatControl}
                  onPressedChange={() => setDaysMask((prev) => toggleDayBit(prev, idx))}
                >
                  {initial}
                </Chip>
              ))}
            </div>
            <div className="flex flex-wrap gap-1.5">
              {repeatPresets.map(({ label, mask }) => <Chip key={mask} className={presetChip} pressed={daysMask === mask}
                aria-disabled={daysMask === mask} data-alpha-suite-control={repeatControl}
                onPressedChange={() => setDaysMask(mask)}>{label}</Chip>)}
            </div>
          </div>

          <Input
            id="alarm-label-input"
            aria-label="Alarm label"
            ref={bindSavedLabel}
            data-alpha-suite-control={thinDraft !== undefined || savedVisit !== undefined ? "" : undefined}
            data-alpha-suite-row={savedVisit === undefined ? undefined : ""}
            data-screen-value-withheld={existing === undefined ? undefined : ""}
            data-consequence={existing === undefined ? undefined : "destructive"}
            placeholder="Label"
            maxLength={alarmLabelUnits}
            value={label}
            className="scroll-mb-24"
            onFocus={(event) => { event.currentTarget.scrollIntoView?.({ block: "center" }); }}
            onChange={(event) => setLabelEdit({ label: event.currentTarget.value, typing: {} })}
          />

          <div className="flex flex-col gap-2.5 rounded-tile bg-secondary p-3">
            <div className="flex items-center gap-2">
              <Label htmlFor="alarm-sound-select" className="w-18 shrink-0">Sound</Label>
              <ChoiceSelect id="alarm-sound-select" label="Alarm sound" value={sound}
                choices={soundChoices} className="flex-1 bg-background"
                thin={thinDraft === undefined ? undefined : { layer: "clock-alarm-sound", returnLayer: thinDraft }}
                onValueChange={(next) => { if (isAlarmSound(next)) setSound(next); }} />
              <Button variant="ghost" size="icon" aria-label="Preview sound" onClick={() => playChimePulse(sound, false)}>
                <Volume2 aria-hidden className="size-4.5" />
              </Button>
            </div>

            <div className="flex items-center gap-2">
              <Label htmlFor="alarm-snooze-select" className="w-18 shrink-0">Snooze</Label>
              <ChoiceSelect id="alarm-snooze-select" label="Snooze duration" value={String(snoozeMinutes)}
                choices={snoozeChoices} className="flex-1 bg-background"
                thin={thinDraft === undefined ? undefined : { layer: "clock-alarm-snooze", returnLayer: thinDraft }}
                onValueChange={(next) => {
                  const parsed = Number(next);
                  if (Number.isInteger(parsed) && SNOOZE_OPTIONS.includes(parsed)) setSnoozeMinutes(parsed);
                }} />
            </div>

            <div className="flex items-center justify-between pt-0.5">
              <Label htmlFor="alarm-vibrate-switch">Vibrate</Label>
              <Switch id="alarm-vibrate-switch" aria-label="Vibrate" ref={offerSavedVibrate ? bindSavedVibrate : undefined}
                data-alpha-suite-control={offerSavedVibrate ? "clock-alarm-edit" : inNewAlarm ? "" : undefined}
                checked={vibrate} onCheckedChange={setVibrate} />
            </div>
          </div>
        </div>
      </SheetContent>
    </Sheet>
  );
}

/** Bottom sheet for creating or editing an alarm. */
export function AlarmEditorSheet({ runtime, alarmId, onClose, returnTabs, opening }: AlarmEditorSheetProps) {
  const alarmsState = useAlarms(runtime).state;
  const meta = useClockMeta(runtime);
  const mountedFormRef = useRef<MountedAlarmForm>(null);
  const savingAlarmRef = useRef(false);

  if (alarmId !== undefined && alarmsState === undefined) {
    return (
      <Sheet open onOpenChange={(opened) => { if (!opened) void onClose(); }}>
        <SheetContent data-alpha-clock-sheet="" title="Edit alarm">
          <div aria-busy className="py-6 text-center text-sm text-muted-foreground">Loading</div>
        </SheetContent>
      </Sheet>
    );
  }

  const existing = alarmId !== undefined ? alarmsState?.items.find((item) => item.id === alarmId) : undefined;
  if (alarmId !== undefined && existing === undefined) {
    return (
      <Sheet open onOpenChange={(opened) => { if (!opened) void onClose(); }}>
        <SheetContent
          data-alpha-clock-sheet=""
          title="Alarm unavailable"
          actions={<Button variant="ghost" onClick={() => { void onClose(); }}>Close</Button>}
        >
          <div className="py-2" />
        </SheetContent>
      </Sheet>
    );
  }

  const existingMeta = existing !== undefined ? meta.alarms.get(existing.id) : undefined;
  const formKey = existing !== undefined ? `edit-${existing.id}-${existing.revision}` : "new";

  return (
    <AlarmEditorForm
      key={formKey}
      runtime={runtime}
      existing={existing}
      existingMeta={existingMeta}
      hour24={meta.hour24}
      onClose={onClose}
      returnTabs={returnTabs}
      opening={opening}
      mountedForm={mountedFormRef}
      savingAlarm={savingAlarmRef}
    />
  );
}
