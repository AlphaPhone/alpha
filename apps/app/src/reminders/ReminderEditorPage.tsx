// spec/app/reminders/editor.md, "Story: Create and edit a reminder safely"; spec/app/reminders/editor.md, "Each choice opens from the form as a page of its own, Back returns to the form, and the repeat and alert pages need a date"; spec/app/reminders/index.md, "A dated reminder with no time comes due at nine in the morning of its date"
import type { ReminderPriority } from "@repo/launcher-records";
import { Alert, Button, Chip, Input, ListGroup, ListRow, Screen, Switch, Textarea } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import type * as KeyValueStore from "effect/persistence/KeyValueStore";
import { Check, ChevronLeft, ChevronRight, Trash2 } from "lucide-react";
import { type ChangeEvent, type MouseEvent, type ReactNode, type RefCallback, useMemo, useSyncExternalStore } from "react";
import { Machine as Desk } from "../../gen/app__reminders.effect.vibe";
import { hasList, morningMinute, type Reminders } from "../../gen/app__reminders.ts";
import * as Editor from "../../gen/app__reminders__editor.effect.vibe";
import { useMachine as useEditorMachine } from "../../gen/app__reminders__editor.react.ts";
import type { EditorPage } from "../../gen/app__reminders__editor.ts";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, isScreenTargetProtected, screenControlVisit } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import { backFromReminderEditor, keepMineReminderDraft, prepareEditorEdit, selectReminderDraftList, takeSavedReminderDraft, updateEditorDraft } from "./editor.vibe";
import { formatMinuteOfDay, inputTimeToMinute, minuteToInputTime, parseCivilDate, quickDatePresets, reminderRecurrences } from "./recurrence.ts";
import { EditorDraftShelf, type ReminderEditorFields, RemindersNowShelf, RemindersShelf } from "./shelf.vibe";
import { DEFAULT_LIST_ID, type RemindersStoreView } from "./store.ts";
import { REPEAT_LABELS } from "./visuals.tsx";

type Choice = { readonly value: string; readonly label: string };
type ChoicePage = Exclude<EditorPage, "FormPage">;
type PublicChoices = Readonly<Record<Exclude<ChoicePage, "ListPage">, string>>;

const ALERT_CHOICES: readonly Choice[] = [
  { value: "none", label: "No alert" },
  { value: "0", label: "At due time" },
  { value: "5", label: "5 minutes before" },
  { value: "15", label: "15 minutes before" },
  { value: "30", label: "30 minutes before" },
  { value: "60", label: "1 hour before" },
];

const PRIORITY_CHOICES: readonly { readonly value: ReminderPriority; readonly label: string }[] = [
  { value: "none", label: "None" },
  { value: "low", label: "Low" },
  { value: "medium", label: "Medium" },
  { value: "high", label: "High" },
];

const REPEAT_CHOICES: readonly Choice[] = reminderRecurrences.map((value) => ({ value, label: REPEAT_LABELS[value] }));

const TIME_PRESETS = [
  { label: "Morning (9 AM)", minute: 9 * 60 },
  { label: "Afternoon (1 PM)", minute: 13 * 60 },
  { label: "Evening (6 PM)", minute: 18 * 60 },
] as const;

const PAGE_TITLES: Readonly<Record<ChoicePage, string>> = {
  RepeatPage: "Repeat",
  AlertPage: "Alert",
  ListPage: "List",
  PriorityPage: "Priority",
};

export const reminderDraftLayer = "reminders-task-draft";

export function savedReminderEditorMark(itemId: string, revision: number): string {
  return JSON.stringify([itemId, revision]);
}

const EDITOR_LAYERS: Readonly<Record<EditorPage, string>> = {
  FormPage: reminderDraftLayer,
  RepeatPage: "reminders-task-repeat",
  AlertPage: "reminders-task-alert",
  ListPage: "reminders-task-list",
  PriorityPage: "reminders-task-priority",
};

const alertValue = (fields: ReminderEditorFields) => (fields.alertMinutes === null ? "none" : String(fields.alertMinutes));
const labelOf = (choices: readonly Choice[], value: string) => choices.find((choice) => choice.value === value)?.label ?? "";
const choiceWitness = (choices: PublicChoices) => JSON.stringify(choices);

const backButton = "rounded-tile in-data-[alpha-launcher]:size-11! in-data-[alpha-launcher]:min-w-11! in-data-[alpha-launcher]:rounded-full";
const innerPage = "in-data-[alpha-launcher]:pt-[max(--spacing(11),var(--alpha-safe-top))] in-data-[alpha-launcher]:[&>header]:min-h-14 in-data-[alpha-launcher]:[&>header]:gap-1 in-data-[alpha-launcher]:[&>header]:pr-4";

function ChoiceList({ choices, value, disabled, onChoose, expected }: {
  readonly choices: readonly Choice[];
  readonly value: string;
  readonly disabled: boolean;
  readonly onChoose: (value: string) => void;
  readonly expected: (value: string) => string;
}) {
  return (
    <ListGroup>
      {choices.map((choice) => (
        <ListRow
          key={choice.value}
          title={choice.label}
          aria-pressed={choice.value === value}
          data-alpha-suite-control={EDITOR_LAYERS.FormPage}
          data-alpha-suite-ready={expected(choice.value)}
          disabled={disabled}
          trailing={choice.value === value ? <Check aria-hidden className="text-primary" /> : undefined}
          onClick={() => onChoose(choice.value)}
        />
      ))}
    </ListGroup>
  );
}

function SwitchRow({ id, title, detail, checked, disabled, onCheckedChange }: {
  readonly id: string;
  readonly title: string;
  readonly detail?: string;
  readonly checked: boolean;
  readonly disabled: boolean;
  readonly onCheckedChange: (checked: boolean) => void;
}) {
  return (
    <ListRow asChild title={title} detail={detail} disabled={disabled}
      trailing={<Switch id={id} aria-label={title} aria-description={detail} data-alpha-suite-control="" checked={checked} disabled={disabled} onCheckedChange={onCheckedChange} />}>
      <label htmlFor={id} />
    </ListRow>
  );
}

type EditorSource = {
  readonly runtime: ManagedRuntime.ManagedRuntime<Editor.Machine | Desk | EditorDraftShelf | RemindersNowShelf | RemindersShelf | KeyValueStore.KeyValueStore, unknown>;
  readonly desk: Reminders;
  readonly storeView: RemindersStoreView;
  readonly standalone: boolean;
};

function ListChoices({ runtime, desk, storeView, standalone, state, fields }: EditorSource & {
  readonly state: Editor.Editor;
  readonly fields: ReminderEditorFields;
}) {
  const { lists } = storeView.snapshot;
  const canEdit = Editor.canEditTitle(state);
  const draftShelf = runtime.runSync(Effect.map(EditorDraftShelf, (service) => service.shelf));
  const picker = useMemo(() => ({ state, fields, desk, storeView }), [state, fields, desk, storeView]);
  const store = runtime.runSync(Effect.map(RemindersShelf, (service) => service.store));
  const readEditor = () => runtime.runSync(Effect.flatMap(Editor.Machine, (machine) => machine.get()));
  const sameLists = () => store.snapshot() === storeView && runtime.runSync(Effect.flatMap(Desk, (machine) => machine.get())) === desk;
  const ready = desk.front && desk.owner > 0 && desk.sync.status === "Loaded" && desk.write.outcome !== "Sent" && storeView.syncError === null
    && state.draft.sync !== "Saving" && state.draft.sync !== "Conflicted" && state.draft.base === (fields.draftBase ?? fields.revision)
    && storeView.listSpecIds.get(fields.listId) === state.listId
    && (fields.itemId === null ? state.itemId === 0 && fields.revision === 0
      : (state.itemId === 0 ? fields.creationId === fields.itemId && storeView.itemSpecIds.has(fields.itemId) : storeView.itemSpecIds.get(fields.itemId) === state.itemId)
      && !storeView.hiddenIds.has(fields.itemId) && store.findItem(fields.itemId)?.revision === fields.revision);
  return (
    <ListGroup>
      {lists.map((list, index) => {
        const listId = storeView.listSpecIds.get(list.id);
        const offered = ready && index < 32 && listId !== undefined && hasList(desk.lists, listId);
        const selected = list.id === fields.listId;
        const capture = (button: HTMLButtonElement) => {
          const panel = button.closest(`[data-alpha-suite-layer='${EDITOR_LAYERS.ListPage}']`);
          const app = panel?.closest("[data-alpha-view='Reminders']");
          if (!offered || !panel || !app) return undefined;
          const current = () => sameLists() && draftShelf.snapshot() === fields && readEditor() === state
            && !button.disabled && !isScreenTargetProtected(button) && suiteScreenRowAt(panel, button, index);
          if (!current()) return undefined;
          let returned: Editor.Editor | undefined;
          return {
            select: async () => {
              returned = await runtime.runPromise(selectReminderDraftList(list.id, current));
              return returned !== undefined;
            },
            arrived(form = app.querySelector(`[data-alpha-suite-layer='${reminderDraftLayer}']`)) {
              const value = form?.querySelector(`[data-alpha-suite-control='${EDITOR_LAYERS.ListPage}'] [data-screen-value]`);
              return returned !== undefined && readEditor() === returned && returned.page === "FormPage" && returned.listId === listId
                && sameLists() && draftShelf.snapshot().listId === list.id && !button.isConnected && form !== null && app.contains(form)
                && value?.textContent === list.name;
            },
          };
        };
        let runReviewed: (() => Promise<boolean>) | undefined;
        const bind: RefCallback<HTMLButtonElement> = (button) => {
          if (!button || !offered) return;
          if (!standalone) return bindScreenControlVisit(button, picker);
          return suiteScreenDestination(button, () => {
            const held = capture(button);
            if (!held) return undefined;
            runReviewed = held.select;
            return (form) => held.arrived(form);
          }, picker, "local-draft");
        };
        return (
          <ListRow key={list.id} title={<span data-screen-withheld="">{list.name}</span>} selected={selected} disabled={!canEdit}
            trailing={selected ? <Check aria-hidden className="text-primary" /> : undefined}
            ref={bind} data-alpha-suite-row="" data-screen-fully-visible="" data-screen-value-withheld=""
            data-screen-withheld={offered ? undefined : ""} data-consequence="destructive"
            data-screen-label={offered ? `Select list in position ${index + 1}` : undefined}
            data-screen-press-receipt={offered ? "" : undefined}
            data-alpha-suite-control={offered ? reminderDraftLayer : undefined}
            onClick={({ currentTarget: button }) => {
              if (runReviewed) {
                const perform = runReviewed;
                runReviewed = undefined;
                void perform();
                return;
              }
              if (claimScreenPress(button, async () => {
                const held = capture(button);
                if (!held || !await held.select()) return false;
                return { destination: "same-view", confirmed: () => held.arrived() };
              })) return;
              void runtime.runPromise(selectReminderDraftList(list.id));
            }} />
        );
      })}
    </ListGroup>
  );
}

function timingControls({ runtime, standalone, state, presetVisit, snapshot, now, canEdit, patch }: Pick<EditorSource, "runtime" | "standalone"> & {
  readonly state: Editor.Editor;
  readonly presetVisit: { readonly fields: ReminderEditorFields; readonly today: string };
  readonly snapshot: () => ReminderEditorFields;
  readonly now: () => number;
  readonly canEdit: boolean;
  readonly patch: (change: Parameters<typeof updateEditorDraft>[0]) => void;
}) {
  const { fields, today } = presetVisit;
  const editable = { disabled: !canEdit, "data-screen-value-withheld": fields.itemId === null ? undefined : "" };
  const timingChange = (input: HTMLInputElement, value: string) => {
    if (input.type === "date") return parseCivilDate(value) ? { dueDate: value } : undefined;
    const minute = inputTimeToMinute(value);
    return minute === null ? undefined : { dueMinute: minute };
  };
  const bindSavedTiming: RefCallback<HTMLInputElement> = (input) => {
    if (!input || fields.itemId === null) return;
    const unbind = bindScreenControlVisit(input, fields);
    const current = (draft: ReminderEditorFields) => snapshot() === draft && screenControlVisit(input) === draft
      && !input.disabled && !isScreenTargetProtected(input);
    const unfill = bindScreenFill(input, (value) => {
      const change = timingChange(input, value);
      if (!change || !canEdit || !current(fields)) return undefined;
      const edit = prepareEditorEdit(fields, change, today);
      return {
        nextVisit: edit.next,
        apply: () => {
          input.focus({ preventScroll: true });
          if (current(fields)) void runtime.runPromise(edit.apply);
        },
        confirmed: () => current(edit.next) && input.value === value,
        waitForReadback: true,
      };
    });
    return () => { unfill(); unbind(); };
  };
  const timing = {
    ...editable,
    ref: bindSavedTiming,
    "data-alpha-suite-control": "",
    onChange: ({ currentTarget }: ChangeEvent<HTMLInputElement>) => {
      const change = timingChange(currentTarget, currentTarget.value);
      if (change) patch(change);
    },
  };
  const presetControl = (change: { readonly dueDate: string; readonly alertMinutes: number } | { readonly dueMinute: number }) => {
    const capture = (button: HTMLButtonElement) => {
      const form = button.closest(`[data-alpha-suite-layer='${reminderDraftLayer}']`);
      const live = runtime.runSync(Effect.flatMap(Desk, (machine) => machine.get()));
      if (!form || !canEdit || button.disabled || !button.isConnected || !live.front || live.owner <= 0 || fields.screenOwner !== live.owner
        || snapshot() !== fields || quickDatePresets(now()).today !== today
        || runtime.runSync(Effect.flatMap(Editor.Machine, (machine) => machine.get())) !== state) return undefined;
      const edit = prepareEditorEdit(fields, change, today);
      const arrived = (anchor = form) => {
        const time = anchor.querySelector<HTMLInputElement>("input[type='time']");
        return anchor === form && button.isConnected && anchor.contains(button) && snapshot() === edit.next
          && button.getAttribute("aria-pressed") === "true"
          && anchor.querySelector<HTMLInputElement>("input[type='date']")?.value === edit.next.dueDate
          && (edit.next.dueMinute === null ? time === null : time?.value === minuteToInputTime(edit.next.dueMinute));
      };
      return { apply: () => runtime.runPromise(edit.apply), arrived };
    };
    let prepared: (() => Promise<void>) | undefined;
    const bind: RefCallback<HTMLButtonElement> = (button) => {
      if (!button) return;
      if (!standalone) return bindScreenControlVisit(button, presetVisit);
      return suiteScreenDestination(button, () => {
        const held = capture(button);
        prepared = held?.apply;
        return held?.arrived;
      }, presetVisit, "local-draft");
    };
    return {
      ...editable,
      ref: bind,
      "data-alpha-suite-control": standalone ? reminderDraftLayer : undefined,
      "data-screen-press-receipt": standalone ? undefined : "",
      onClick: ({ currentTarget: button }: MouseEvent<HTMLButtonElement>) => {
        if (claimScreenPress(button, async () => {
          const held = capture(button);
          if (!held || isScreenTargetProtected(button)) return false;
          await held.apply();
          return { destination: "same-view", confirmed: held.arrived };
        })) return;
        if (!prepared) return patch(change);
        const apply = prepared;
        prepared = undefined;
        void apply();
      },
    };
  };
  return { timing, presetControl };
}

/** The whole-screen page that creates or edits a reminder, backed by the persisted Editor draft machine; each choice is a page of its own with Back. */
export function ReminderEditorPage({
  runtime,
  desk,
  storeView,
  standalone,
  returnLayer,
  returnMark,
  returnDrawn,
  canDelete,
  onSave,
  onDelete,
}: EditorSource & {
  readonly returnLayer: "reminders-lists" | "reminders-items" | "reminders-search";
  readonly returnMark?: string;
  readonly returnDrawn?: (root: Element) => boolean;
  readonly canDelete: boolean;
  readonly onSave: () => void;
  readonly onDelete: (itemId: string) => Promise<void> | void;
}) {
  const { state, can, send } = useEditorMachine(runtime);
  const draftShelf = runtime.runSync(Effect.map(EditorDraftShelf, (service) => service.shelf));
  const nowShelf = runtime.runSync(Effect.map(RemindersNowShelf, (service) => service.shelf));
  const fields = useSyncExternalStore(draftShelf.subscribe, draftShelf.snapshot);
  const nowMs = useSyncExternalStore(nowShelf.subscribe, nowShelf.snapshot);
  const datePresets = quickDatePresets(nowMs);
  const today = datePresets.today;
  const presetVisit = useMemo(() => ({ fields, today }), [fields, today]);
  if (!state?.open) return null;
  const { page } = state;
  const canEdit = can({ type: "editTitle", ok: true });
  const canBack = can({ type: "closePage" }) || can({ type: "close" });
  const canSaveDraft = can({ type: "save" }) && fields.title.trim() !== "";
  const conflicted = can({ type: "keepMine" }) || can({ type: "takeSaved" });
  const savedMark = fields.itemId === null || state.draft.base !== fields.revision || state.draft.edits !== 0
    ? undefined : savedReminderEditorMark(fields.itemId, fields.revision);
  const exactBack = page === "FormPage" && savedMark !== undefined && returnMark !== undefined;
  const { lists } = storeView.snapshot;
  const publicChoices: PublicChoices = { RepeatPage: fields.recurrence, AlertPage: alertValue(fields), PriorityPage: fields.priority };

  const patch = (next: Parameters<typeof updateEditorDraft>[0]) => {
    if (canEdit) void runtime.runPromise(updateEditorDraft(next));
  };
  const back = () => runtime.runPromise(backFromReminderEditor());
  const captureBack = (button: HTMLButtonElement) => {
    if (!exactBack || button.disabled || isScreenTargetProtected(button)) return undefined;
    const editor = button.closest("[data-alpha-saved-reminder]");
    const app = editor?.closest("[data-alpha-view='Reminders']");
    const selector = `[data-alpha-suite-layer='${returnLayer}']`;
    if (!editor || !app || editor.getAttribute("data-alpha-saved-reminder") !== savedMark) return undefined;
    return (list = app.querySelector(selector)) => !editor.isConnected && list?.matches(selector) === true && app.contains(list)
      && list.getAttribute("data-alpha-suite-ready") === returnMark && (returnDrawn?.(list) ?? true);
  };
  const bindBack: RefCallback<HTMLButtonElement> = (button) => button === null
    ? undefined : suiteScreenDestination(button, () => captureBack(button), JSON.stringify([savedMark, returnLayer, returnMark]), "local-draft");
  const open = (to: EditorPage) => {
    if (can({ type: "openPage", page: to })) void send({ type: "openPage", page: to });
  };
  const chosen = (next: Parameters<typeof updateEditorDraft>[0]) => {
    patch(next);
    void back();
  };
  const remove = async () => {
    const target = fields.itemId;
    if (target !== null && canDelete && (await back())) await onDelete(target);
  };
  const header = (title: string, actions?: ReactNode) => ({
    title,
    detail: true,
    className: innerPage,
    "data-alpha-suite-layer": EDITOR_LAYERS[page],
    "data-screen-withheld-view": fields.screenOwner === desk.owner ? undefined : "",
    "data-alpha-suite-ready": page === "FormPage" ? choiceWitness(publicChoices) : undefined,
    actions,
    leading: <Button variant="ghost" size="icon" aria-label="Back" data-alpha-suite-control={page === "FormPage" ? returnLayer : EDITOR_LAYERS.FormPage}
      data-screen-press-receipt={exactBack ? "" : undefined}
      ref={exactBack ? bindBack : undefined}
      className={backButton} disabled={!canBack} onClick={({ currentTarget: button }) => {
        if (exactBack && claimScreenPress(button, async () => {
          const arrived = captureBack(button);
          if (!arrived || !await back()) return false;
          return () => arrived();
        })) return;
        void back();
      }}><ChevronLeft aria-hidden /></Button>,
  });

  if (page === "ListPage") {
    return (
      <Screen {...header(PAGE_TITLES[page])} screenScrollport>
        <ListChoices runtime={runtime} desk={desk} storeView={storeView} standalone={standalone} state={state} fields={fields} />
      </Screen>
    );
  }

  if (page !== "FormPage") {
    const choices = page === "RepeatPage" ? REPEAT_CHOICES : page === "AlertPage" ? ALERT_CHOICES : PRIORITY_CHOICES;
    const value = publicChoices[page];
    const choose = (picked: string) => {
      switch (page) {
        case "RepeatPage": {
          const recurrence = reminderRecurrences.find((one) => one === picked);
          if (recurrence !== undefined) chosen({ recurrence });
          return;
        }
        case "AlertPage":
          chosen({ alertMinutes: picked === "none" ? null : Number(picked) });
          return;
        case "PriorityPage": {
          const priority = PRIORITY_CHOICES.find((one) => one.value === picked)?.value;
          if (priority !== undefined) chosen({ priority });
          return;
        }
      }
    };
    return (
      <Screen {...header(PAGE_TITLES[page])}>
        <ChoiceList choices={choices} value={value} disabled={!canEdit} onChoose={choose}
          expected={(picked) => choiceWitness({ ...publicChoices, [page]: picked })} />
      </Screen>
    );
  }

  const dateChoices = [
    { label: "Today", value: datePresets.today },
    { label: "Tomorrow", value: datePresets.tomorrow },
    { label: "Next week", value: datePresets.nextWeek },
  ] as const;
  const dated = fields.dueDate !== null;
  const timed = fields.dueMinute !== null;
  const title = fields.itemId === null ? "New reminder" : "Edit reminder";
  const savedValueWithheld = fields.itemId === null ? undefined : "";
  const { timing, presetControl } = timingControls({
    runtime, standalone, state, presetVisit, snapshot: draftShelf.snapshot, now: nowShelf.snapshot, canEdit, patch,
  });
  const draftRevision = `${state.itemId}:${state.draft.base}:${state.draft.edits}`;
  const setting = (to: ChoicePage, value: string) => (
    <ListRow title={PAGE_TITLES[to]} data-screen-label={PAGE_TITLES[to]} data-alpha-suite-control={EDITOR_LAYERS[to]}
      data-screen-value-withheld={to === "ListPage" && (standalone || fields.itemId !== null || fields.listId !== DEFAULT_LIST_ID || value !== "Reminders") ? "" : undefined}
      disabled={!can({ type: "openPage", page: to })} trailing={<><span data-screen-value="">{value}</span><ChevronRight aria-hidden /></>} onClick={() => open(to)} />
  );
  return (
    <Screen role="group" aria-label={title} data-alpha-saved-reminder={savedMark} {...header(title, <Button key={draftRevision} size="sm"
      data-alpha-suite-control="" data-consequence="outward" disabled={!canSaveDraft} onClick={onSave}>Save</Button>)}>
      {conflicted ? (
        <Alert variant="warn" role="status">
          <div className="flex flex-col gap-2">
            <p>Updated elsewhere</p>
            <div className="flex flex-wrap gap-2">
              {can({ type: "keepMine" }) ? (
                <Button type="button" size="sm" className="min-h-11 rounded-full px-4" onClick={() => void runtime.runPromise(keepMineReminderDraft())}>Keep mine</Button>
              ) : null}
              {can({ type: "takeSaved" }) ? (
                <Button type="button" variant="secondary" size="sm" className="min-h-11 rounded-full px-4" onClick={() => void runtime.runPromise(takeSavedReminderDraft())}>Use saved</Button>
              ) : null}
            </div>
          </div>
        </Alert>
      ) : null}

      <div className="flex flex-col gap-2.5 rounded-tile bg-card p-3">
        <Input aria-label="Title" data-alpha-suite-control="" data-screen-value-withheld={savedValueWithheld}
          disabled={!canEdit} value={fields.title} placeholder="Title" onChange={(event) => patch({ title: event.target.value })} />
        <Textarea aria-label="Notes" data-alpha-suite-control="" data-screen-value-withheld={savedValueWithheld}
          rows={2} disabled={!canEdit} value={fields.notes} placeholder="Notes" onChange={(event) => patch({ notes: event.target.value })} />
      </div>

      <ListGroup>
        <SwitchRow
          id="reminder-date"
          title="Date"
          checked={dated}
          disabled={!canEdit}
          onCheckedChange={(on) => patch(on
            ? { dueDate: today, alertMinutes: fields.alertMinutes ?? 0 }
            : { dueDate: null, dueMinute: null, recurrence: "none", alertMinutes: null })}
        />
        <div role="group" aria-label="Quick date presets" className="flex flex-wrap gap-2 px-4 pb-3">
          {dateChoices.map((preset) => (
            <Chip
              key={preset.label}
              {...presetControl({ dueDate: preset.value, alertMinutes: fields.alertMinutes ?? 0 })}
              pressed={fields.dueDate === preset.value}
            >
              {preset.label}
            </Chip>
          ))}
        </div>
        {dated ? (
          <div className="px-4 pb-3">
            <Input {...timing} type="date" aria-label="Due date" value={fields.dueDate ?? today} />
          </div>
        ) : null}
        <SwitchRow
          id="reminder-time"
          title="Time"
          detail={dated && !timed ? formatMinuteOfDay(morningMinute) : undefined}
          checked={timed}
          disabled={!canEdit}
          onCheckedChange={(on) => patch({ dueMinute: on ? morningMinute : null })}
        />
        <div role="group" aria-label="Quick time presets" className="flex flex-wrap gap-2 px-4 pb-3">
          {TIME_PRESETS.map((preset) => (
            <Chip
              key={preset.label}
              {...presetControl({ dueMinute: preset.minute })}
              pressed={fields.dueMinute === preset.minute}
            >
              {preset.label}
            </Chip>
          ))}
        </div>
        {timed ? (
          <div className="px-4 pb-3">
            <Input {...timing} type="time" aria-label="Due time" value={minuteToInputTime(fields.dueMinute)} />
          </div>
        ) : null}
        {dated ? (
          <>
            {setting("RepeatPage", REPEAT_LABELS[fields.recurrence])}
            {setting("AlertPage", labelOf(ALERT_CHOICES, alertValue(fields)))}
          </>
        ) : null}
      </ListGroup>

      <ListGroup>
        {setting("ListPage", lists.find((list) => list.id === fields.listId)?.name ?? "")}
        {setting("PriorityPage", labelOf(PRIORITY_CHOICES, fields.priority))}
      </ListGroup>

      {fields.itemId !== null ? (
        <Button type="button" variant="destructive" className="self-start" disabled={!canBack || !canDelete} onClick={() => void remove()}>
          <Trash2 aria-hidden className="size-4.5" />
          Delete
        </Button>
      ) : null}
    </Screen>
  );
}
