// spec/app/reminders/editor.md, "Story: Create and edit a reminder safely"; spec/app/reminders/editor.md, "Each choice opens from the form as a page of its own, Back returns to the form, and the repeat and alert pages need a date"; spec/app/reminders/index.md, "A dated reminder with no time comes due at nine in the morning of its date"
import type { ReminderListRecord, ReminderPriority } from "@repo/launcher-records";
import { Alert, Button, Input, ListGroup, ListRow, Screen, Switch, Textarea } from "@repo/ui";
import { Effect, type ManagedRuntime } from "effect";
import type * as KeyValueStore from "effect/persistence/KeyValueStore";
import { Check, ChevronLeft, ChevronRight, Trash2 } from "lucide-react";
import { type ReactNode, type RefCallback, useSyncExternalStore } from "react";
import type { Machine as Desk } from "../../gen/app__reminders.effect.vibe";
import { morningMinute } from "../../gen/app__reminders.ts";
import type * as Editor from "../../gen/app__reminders__editor.effect.vibe";
import { useMachine as useEditorMachine } from "../../gen/app__reminders__editor.react.ts";
import type { EditorPage } from "../../gen/app__reminders__editor.ts";
import { bindScreenControlVisit, claimScreenPress, isScreenTargetProtected } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import { backFromReminderEditor, keepMineReminderDraft, takeSavedReminderDraft, updateEditorDraft } from "./editor.vibe";
import { formatMinuteOfDay, inputTimeToMinute, minuteToInputTime, quickDatePresets, reminderRecurrences } from "./recurrence.ts";
import { EditorDraftShelf, type ReminderEditorFields, RemindersNowShelf, type RemindersShelf } from "./shelf.vibe";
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
  readonly expected?: (value: string) => string;
}) {
  return (
    <ListGroup>
      {choices.map((choice) => (
        <ListRow
          key={choice.value}
          title={choice.label}
          aria-pressed={choice.value === value}
          data-alpha-thin-control={expected === undefined ? undefined : EDITOR_LAYERS.FormPage}
          data-alpha-thin-ready={expected?.(choice.value)}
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
      trailing={<Switch id={id} aria-label={title} aria-description={detail} data-alpha-thin-control="" checked={checked} disabled={disabled} onCheckedChange={onCheckedChange} />}>
      <label htmlFor={id} />
    </ListRow>
  );
}

/** The whole-screen page that creates or edits a reminder, backed by the persisted Editor draft machine; each choice is a page of its own with Back. */
export function ReminderEditorPage({
  runtime,
  lists,
  returnLayer,
  returnMark,
  returnDrawn,
  canDelete,
  onSave,
  onDelete,
}: {
  readonly runtime: ManagedRuntime.ManagedRuntime<Editor.Machine | Desk | EditorDraftShelf | RemindersNowShelf | RemindersShelf | KeyValueStore.KeyValueStore, unknown>;
  readonly lists: readonly ReminderListRecord[];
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
  if (!state?.open) return null;
  const { page } = state;
  const canEdit = can({ type: "editTitle", ok: true });
  const canBack = can({ type: "closePage" }) || can({ type: "close" });
  const canSaveDraft = can({ type: "save" }) && fields.title.trim() !== "";
  const conflicted = can({ type: "keepMine" }) || can({ type: "takeSaved" });
  const savedMark = fields.itemId === null || state.draft.base !== fields.revision || state.draft.edits !== 0
    ? undefined : savedReminderEditorMark(fields.itemId, fields.revision);
  const exactBack = page === "FormPage" && savedMark !== undefined && returnMark !== undefined;
  const listChoices: readonly Choice[] = lists.map((list) => ({ value: list.id, label: list.name }));
  const publicChoices: PublicChoices = { RepeatPage: fields.recurrence, AlertPage: alertValue(fields), PriorityPage: fields.priority };

  const patch = (next: Partial<ReminderEditorFields>) => {
    if (canEdit) void runtime.runPromise(updateEditorDraft(next));
  };
  const back = () => runtime.runPromise(backFromReminderEditor());
  const captureBack = (button: HTMLButtonElement) => {
    if (!exactBack || button.disabled || isScreenTargetProtected(button)) return undefined;
    const editor = button.closest("[data-alpha-saved-reminder]");
    const app = editor?.closest("[data-alpha-view='Reminders']");
    const selector = `[data-alpha-thin-layer='${returnLayer}']`;
    if (!editor || !app || editor.getAttribute("data-alpha-saved-reminder") !== savedMark) return undefined;
    return (list = app.querySelector(selector)) => !editor.isConnected && list?.matches(selector) === true && app.contains(list)
      && list.getAttribute("data-alpha-thin-ready") === returnMark && (returnDrawn?.(list) ?? true);
  };
  const bindBack: RefCallback<HTMLButtonElement> = (button) => button === null
    ? undefined : thinScreenDestination(button, () => captureBack(button), JSON.stringify([savedMark, returnLayer, returnMark]), "local-draft");
  const open = (to: EditorPage) => {
    if (can({ type: "openPage", page: to })) void send({ type: "openPage", page: to });
  };
  const chosen = (next: Partial<ReminderEditorFields>) => {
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
    "data-alpha-thin-layer": EDITOR_LAYERS[page],
    "data-alpha-thin-ready": page === "FormPage" ? choiceWitness(publicChoices) : undefined,
    actions,
    leading: <Button variant="ghost" size="icon" aria-label="Back" data-alpha-thin-control={page === "FormPage" ? returnLayer : EDITOR_LAYERS.FormPage}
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

  if (page !== "FormPage") {
    const choices = page === "RepeatPage" ? REPEAT_CHOICES : page === "AlertPage" ? ALERT_CHOICES : page === "ListPage" ? listChoices : PRIORITY_CHOICES;
    const value = page === "ListPage" ? fields.listId : publicChoices[page];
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
        case "ListPage":
          chosen({ listId: picked });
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
          expected={page === "ListPage" ? undefined : (picked) => choiceWitness({ ...publicChoices, [page]: picked })} />
      </Screen>
    );
  }

  const today = quickDatePresets(nowMs).today;
  const dated = fields.dueDate !== null;
  const timed = fields.dueMinute !== null;
  const title = fields.itemId === null ? "New reminder" : "Edit reminder";
  const savedValueWithheld = fields.itemId === null ? undefined : "";
  const bindSavedTiming: RefCallback<HTMLInputElement> = (input) => input && savedValueWithheld !== undefined
    ? bindScreenControlVisit(input, fields) : undefined;
  const draftRevision = `${state.itemId}:${state.draft.base}:${state.draft.edits}`;
  const setting = (to: ChoicePage, value: string) => (
    <ListRow title={PAGE_TITLES[to]} data-screen-label={PAGE_TITLES[to]} data-alpha-thin-control={EDITOR_LAYERS[to]}
      data-screen-value-withheld={to === "ListPage" ? savedValueWithheld : undefined}
      disabled={!can({ type: "openPage", page: to })} trailing={<><span data-screen-value="">{value}</span><ChevronRight aria-hidden /></>} onClick={() => open(to)} />
  );
  return (
    <Screen role="group" aria-label={title} data-alpha-saved-reminder={savedMark} {...header(title, <Button key={draftRevision} size="sm"
      data-alpha-thin-control="" data-consequence="outward" disabled={!canSaveDraft} onClick={onSave}>Save</Button>)}>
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
        <Input aria-label="Title" data-alpha-thin-control="" data-screen-value-withheld={savedValueWithheld}
          disabled={!canEdit} value={fields.title} placeholder="Title" onChange={(event) => patch({ title: event.target.value })} />
        <Textarea aria-label="Notes" data-alpha-thin-control="" data-screen-value-withheld={savedValueWithheld}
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
        {dated ? (
          <div className="px-4 pb-3">
            <Input ref={bindSavedTiming} type="date" aria-label="Due date" data-alpha-thin-control="" data-screen-value-withheld={savedValueWithheld}
              disabled={!canEdit} value={fields.dueDate ?? today} onChange={(event) => { if (event.target.value) patch({ dueDate: event.target.value }); }} />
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
        {timed ? (
          <div className="px-4 pb-3">
            <Input ref={bindSavedTiming} type="time" aria-label="Due time" data-alpha-thin-control="" data-screen-value-withheld={savedValueWithheld}
              disabled={!canEdit} value={minuteToInputTime(fields.dueMinute)} onChange={(event) => { const minute = inputTimeToMinute(event.target.value); if (minute !== null) patch({ dueMinute: minute }); }} />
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
        {setting("ListPage", labelOf(listChoices, fields.listId))}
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
