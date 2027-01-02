// spec/app/workflows/automations.md, "Story: Act on an automation"; spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"
import { Alert, Button, ConfirmDialog, Input, Spinner, Switch, Textarea, WorkflowAction, WorkflowActions, WorkflowChoice, cn, focusRing } from "@repo/ui";
import { Effect } from "effect";
import { Play, Repeat } from "lucide-react";
import { use, useRef, useState, useSyncExternalStore } from "react";
import { type Automations, type Event, type Change, canOpenEditor, canSetTime, maxText, reviewPreparationReady } from "../../gen/app__workflows__automations.ts";
import { useMachine } from "../../gen/app__workflows__automations.react.ts";
import { Machine } from "../../gen/app__workflows__automations.effect.vibe";
import type { Preset, When } from "../../gen/app__workflows__schedule.ts";
import { bindScreenFill } from "../assistant/screen-dom.ts";
import { automationDraftLayer, suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { AutomationWords, type TaskFailureReason, editAutomation, promptEditEvent, reviewAutomation, reviewPromptPower, rowOffers } from "./automations.vibe";
import type { Prompt } from "./api.vibe";
import type { WorkflowRow } from "./list.vibe";
import { workflowTimeEdit } from "./when.ts";

interface AutomationProps extends Pick<Shown<Resident | Machine | AutomationWords>, "runtime"> {
  readonly row?: WorkflowRow;
  readonly reading?: Automations | undefined;
  readonly owner: number;
  readonly addLayer?: "workflows-add" | "workflows-add-more";
}

const actions = [
  ["Fire", "Run now"], ["Snooze", "Snooze 10 minutes"], ["Complete", "Mark done"], ["Dismiss", "Dismiss"],
  ["Skip", "Skip"], ["Reopen", "Reopen"], ["Remove", "Remove"],
] as const satisfies readonly (readonly [Change, string])[];
/** What a row's menu calls each action for each workflow kind. */
function menuLabel(row: WorkflowRow, wanted: Change): string {
  switch (wanted) {
    case "Snooze": return "10 min";
    case "Complete": return "Complete";
    case "Remove": return row.kind === "Prompt" ? "Delete prompt" : row.kind === "Reminder" ? "Cancel reminder" : "Remove";
    case "Create":
    case "Disable":
    case "Dismiss":
    case "Edit":
    case "Enable":
    case "Fire":
    case "Reopen":
    case "Skip":
      return actions.find(([kind]) => kind === wanted)?.[1] ?? wanted;
  }
}
const editLabels = { Prompt: "Edit prompt", Reminder: "Edit reminder", Schedule: "Edit schedule", Routine: "Edit" } as const;
const sources = { Prompt: "Agent automation", Reminder: "Agent reminder", Schedule: "Agent schedule", Routine: "Workflow" } as const;
const schedules = [["Daily", "Every day"], ["Weekdays", "Weekdays"], ["Weekends", "Weekends"], ["Custom", "Custom"]] as const satisfies readonly (readonly [Preset, string])[];
const weekdays = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];
const failureText: Readonly<Record<TaskFailureReason, string>> = {
  InsufficientCredits: "The AI provider declined this run. Check your plan in Settings.",
  CredentialInvalid: "Sign in required",
  LimitReached: "Limit reached",
  ModelUnavailable: "Model unavailable",
  InvalidSummary: "Invalid summary",
  DispatchFailed: "Run failed",
};

function EditFields({ initial, thin, canReview, onReview }: {
  initial: { title: string; text: string };
  thin: boolean;
  canReview: boolean;
  onReview: (title: string, instructions: string) => void;
}) {
  const [title, setTitle] = useState(initial.title);
  const [instructions, setInstructions] = useState(initial.text);
  const marker = thin ? "" : undefined;
  return <form className="flex flex-col gap-3" onSubmit={(event) => {
    event.preventDefault();
    if (canReview) onReview(title, instructions);
  }}>
    <label className="grid gap-1 text-sm">Name
      <Input aria-label="Name" data-alpha-suite-control={marker} data-screen-value-withheld={marker}
        value={title} maxLength={80} required onChange={(event) => setTitle(event.currentTarget.value)} />
    </label>
    <label className="grid gap-1 text-sm">Instructions
      <Textarea aria-label="Instructions" data-alpha-suite-control={marker} data-screen-value-withheld={marker}
        value={instructions} maxLength={maxText} required onChange={(event) => setInstructions(event.currentTarget.value)} />
    </label>
    <Button type="submit" disabled={!canReview || title.trim() === "" || instructions.trim() === ""}>Review</Button>
  </form>;
}

function savedSchedule(prompt: Prompt): string {
  switch (prompt.triggerType) {
    case "once": return `Once at ${prompt.scheduledAtIso} · ${prompt.timezone}`;
    case "event": return `On ${prompt.eventKind} · ${prompt.timezone}`;
    case "cron": return `Cron ${prompt.cronExpression} · ${prompt.timezone}`;
  }
}

function editedSchedule(when: When, time: string, zone: string): string {
  const days = when.preset === "Custom"
    ? weekdays.filter((_, index) => when.days.includes(index)).join(", ")
    : schedules.find(([preset]) => preset === when.preset)?.[1];
  return [days, `${time} in ${zone}`].filter(Boolean).join(" · ");
}

function eventFor(wanted: Change): Event {
  return wanted === "Fire" || wanted === "Remove"
    ? { type: "reviewChange", wanted }
    : { type: "act", wanted, minutes: wanted === "Snooze" ? 10 : 0 };
}

function reviewLabel(action: Change): string {
  if (action === "Enable") return "Enable";
  if (action === "Disable") return "Pause";
  return actions.find(([kind]) => kind === action)?.[1] ?? (action === "Edit" ? "Save changes" : "Save automation");
}

/** Where a row comes from and its standing, as the detail's first line says it. */
export function automationSource(row: WorkflowRow): string {
  return sources[row.kind];
}

/** The header switch opens a review for the current prompt and schedule. */
export function AutomationPower({ runtime, row, owner }: AutomationProps & { readonly row: WorkflowRow }) {
  const model = useMachine(runtime);
  const wordsService = runtime.runSync(AutomationWords);
  const snapshot = useSyncExternalStore(wordsService.subscribe, wordsService.snapshot, wordsService.snapshot);
  const state = model.state;
  if (!state || state.owner !== owner || state.row !== row.number || row.kind !== "Prompt" || !state.present) return null;
  const toggle = { type: "reviewChange", wanted: state.on ? "Disable" : "Enable" } as const;
  const current = snapshot.observed?.owner === owner && snapshot.observed.row === row.number && snapshot.observed.ticket === state.list.ticket
    ? snapshot.observed.prompt
    : undefined;
  return <Switch checked={state.on} aria-label={`Turn ${row.title} on or off`} data-consequence="outward" disabled={current === undefined || !model.can(toggle)}
    className="ml-3" onCheckedChange={() => void runtime.runPromiseExit(reviewPromptPower(owner, row.number))} />;
}

/** Prompt and scheduled-task controls over the current owner and row. */
export function Automation({ runtime, row, owner, addLayer, reading }: AutomationProps) {
  const model = useMachine(runtime);
  const standalone = use(StandaloneView) === "Workflows";
  const panelRef = useRef<HTMLElement>(null);
  const [inputRevision, setInputRevision] = useState(0);
  const wordsService = runtime.runSync(AutomationWords);
  const snapshot = useSyncExternalStore(wordsService.subscribe, wordsService.snapshot, wordsService.snapshot);
  const state = model.state;
  const number = row?.number ?? 0;
  if (!state || state.owner !== owner || state.row !== number) return null;
  const editor = () => void runtime.runPromiseExit(editAutomation(owner, number));
  const send = (event: Event) => { if (model.can(event)) void model.send(event); };
  const draft = snapshot.editor;
  const editing = state.editing && draft.owner === owner && draft.row === number;
  const observed = row?.kind === "Prompt" && snapshot.observed?.owner === owner && snapshot.observed.row === number && snapshot.observed.ticket === state.list.ticket
    ? snapshot.observed.prompt
    : undefined;
  const canEdit = observed !== undefined && model.can(promptEditEvent(observed));
  const time = `${String(state.when.hour).padStart(2, "0")}:${String(state.when.minute).padStart(2, "0")}`;
  const schedule = draft.source.kind === "Existing" && !state.timingEditable
    ? savedSchedule(draft.source.prompt) : editedSchedule(state.when, time, draft.zone);
  const reviewEdit = state.proposed === "Edit" || state.proposed === "Create";
  const reviewedTitle = reviewEdit ? draft.title : row?.title ?? draft.title;
  const canConfirm = model.can({ type: "confirmChange" });
  const canSetCurrentTime = model.can({ type: "setTime", hour: state.when.hour, minute: state.when.minute });
  const standaloneAdd = standalone && addLayer !== undefined && owner > 0 && row === undefined;
  const read = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const samePanel = (current: Automations) => current.owner === owner && current.row === 0 && current.list.ticket === state.list.ticket;
  const newDraft = (current: Automations, words: typeof draft) => samePanel(current) && current.proposed === "Create"
    && current.kind === "PromptTask" && reviewPreparationReady(current) && words.source.kind === "New" && words.owner === owner && words.row === 0;
  const thinEditor = standaloneAdd && newDraft(state, draft);
  const savedEditor = reading === state && editing && row?.kind === "Prompt" && state.proposed === "Edit" && reviewPreparationReady(state)
    && draft.source.kind === "Existing" && draft.source.prompt === observed && observed.id === row.id;
  const reviewScreen = standalone && owner > 0 && editing && reviewEdit && canConfirm
    ? { screenReview: { layer: "workflows-automation-review", title: "Review automation" } }
    : { screen: state.proposed === "Remove" || state.proposed === "Disable" ? "asks" as const : "reviewed" as const };
  const bindEditor = (button: HTMLButtonElement | null) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const panel = panelRef.current;
      if (!panel?.contains(button) || read() !== state || wordsService.snapshot().editor !== draft) return undefined;
      return (anchor) => {
        const after = read();
        const words = wordsService.snapshot().editor;
        if (panelRef.current !== panel || !anchor.contains(panel) || button.isConnected) return false;
        return editing
          ? samePanel(after) && canOpenEditor(after, "PromptTask", 0) && words === draft && after.review.revision === state.review.revision
          : anchor === panel && newDraft(after, words) && words !== draft && after.review.revision === state.review.revision + 1;
      };
    }, state, "local-draft");
  };
  const bindTime = (input: HTMLInputElement | null) => {
    if (!input) return;
    return bindScreenFill(input, (value) => {
      const edit = workflowTimeEdit(value);
      const panel = panelRef.current;
      if (!edit || !panel?.contains(input) || read() !== state || wordsService.snapshot().editor !== draft
        || !canSetTime(state, edit.hour, edit.minute)) return undefined;
      return {
        apply: () => send(edit),
        confirmed: () => {
          const after = read();
          return panelRef.current === panel && panel.contains(input) && input.value === value && wordsService.snapshot().editor === draft
            && newDraft(after, draft) && after.review.revision === state.review.revision + 1
            && after.when.hour === edit.hour && after.when.minute === edit.minute;
        },
      };
    });
  };
  const reviewedPower = state.review.showing && (state.proposed === "Enable" || state.proposed === "Disable")
    ? snapshot.power : undefined;
  const taskFailure = snapshot.taskFailure?.owner === owner && snapshot.taskFailure.row === number && snapshot.taskFailure.ticket === state.list.ticket
    ? snapshot.taskFailure.reason
    : undefined;
  const failureMessage = state.fired === "DispatchFailed" || (row !== undefined && state.present && state.list.status === "Loaded" && state.status === "Failed")
    ? failureText[taskFailure ?? "DispatchFailed"]
    : undefined;
  return (
    <section ref={panelRef} aria-label={row === undefined ? "Automation" : "Automation controls"} className="flex flex-col gap-3"
      data-alpha-suite-layer={thinEditor ? automationDraftLayer : savedEditor ? "workflows-automation-edit" : undefined}
      data-alpha-suite-describe={savedEditor ? "" : undefined}
      data-alpha-draft-revision={thinEditor ? `${owner}/${state.list.ticket}/${state.review.revision}/${inputRevision}` : undefined}
      onInput={thinEditor ? () => setInputRevision((previous) => previous + 1) : undefined}>
      {row === undefined && !editing && model.can({ type: "openEditor", kind: "PromptTask", zone: 0 }) && (
        <WorkflowChoice label="Automation" icon={<Repeat />} onClick={editor}
          data-alpha-suite-control={standaloneAdd ? automationDraftLayer : undefined} ref={standaloneAdd ? bindEditor : undefined} />
      )}
      {row !== undefined && !editing && !state.review.showing && (() => {
        const reopen = eventFor("Reopen");
        const canReopen = rowOffers(row, "Reopen") && model.can(reopen);
        const offered = actions.filter(([wanted]) => wanted !== "Fire" && wanted !== "Reopen" && rowOffers(row, wanted) && model.can(eventFor(wanted)));
        const fire = eventFor("Fire");
        return (
          <div className="flex items-center gap-2">
            {row.kind !== "Reminder" && rowOffers(row, "Fire") && model.can(fire) && (
              <button type="button" aria-label="Run now" title="Run now" onClick={() => send(fire)}
                className={cn(focusRing, "grid size-11 shrink-0 place-items-center rounded-full bg-foreground text-background")}><Play aria-hidden className="size-5.5" /></button>
            )}
            {canReopen && (
              <Button variant="secondary" onClick={() => send(reopen)}>Reopen</Button>
            )}
            {(offered.length > 0 || canEdit) && <WorkflowActions label="More automation actions"
              descriptionLayer={reading === state && state.present && state.list.status === "Loaded" && state.complete ? "workflows-automation-actions" : undefined}>
              {canEdit && <WorkflowAction onSelect={editor}>{editLabels[row.kind]}</WorkflowAction>}
              {offered.map(([wanted]) => <WorkflowAction key={wanted} aria-label={wanted === "Snooze" ? "Snooze 10 minutes" : undefined}
                data-consequence={wanted === "Remove" ? "destructive" : "outward"}
                onSelect={() => send(eventFor(wanted))}>{menuLabel(row, wanted)}</WorkflowAction>)}
            </WorkflowActions>}
          </div>
        );
      })()}
      {editing && <>
        {state.timingEditable ? <fieldset className="flex flex-col gap-2">
          <legend className="mb-2 text-sm">When</legend>
          <div className="flex flex-wrap gap-1">
            {schedules.map(([preset, label]) => {
              const pick = { type: "pickPreset", preset } as const;
              return <Button key={preset} size="sm" aria-pressed={state.when.preset === preset}
                disabled={state.when.preset !== preset && !model.can(pick)}
                variant={state.when.preset === preset ? "primary" : "secondary"} onClick={() => send(pick)}>{label}</Button>;
            })}
          </div>
          {state.when.preset === "Custom" && <div className="flex flex-wrap gap-1">
            {weekdays.map((day, index) => {
              const toggleDay = { type: "toggleDay", day: index } as const;
              return <Button key={day} size="sm" aria-label={day} aria-pressed={state.when.days.includes(index)}
                disabled={!model.can(toggleDay)}
                variant={state.when.days.includes(index) ? "primary" : "secondary"} onClick={() => send(toggleDay)}>{day.slice(0, 3)}</Button>;
            })}
          </div>}
          <label className="grid gap-1 text-sm">
            <span data-screen-withheld="">Time in {draft.zone}</span>
            <Input type="time" aria-label="Time" aria-description={draft.zone} data-screen-value-withheld=""
              data-alpha-suite-control={thinEditor && canSetCurrentTime ? "" : undefined} ref={thinEditor && canSetCurrentTime ? bindTime : undefined}
              value={time} disabled={!canSetCurrentTime} onChange={(event) => {
              const edit = workflowTimeEdit(event.currentTarget.value);
              if (edit) send(edit);
            }} />
          </label>
        </fieldset> : <p className="text-sm text-muted-foreground">{schedule}</p>}
        <EditFields key={number} initial={draft} thin={thinEditor} canReview={reviewPreparationReady(state) && model.can({ type: "setText", chars: 1 })}
          onReview={(title, instructions) => void runtime.runPromiseExit(reviewAutomation(title, instructions))} />
        <Button variant="ghost" disabled={!model.can({ type: "closeEditor" })} onClick={() => send({ type: "closeEditor" })}
          data-alpha-suite-control={thinEditor ? addLayer : undefined} ref={thinEditor ? bindEditor : undefined}>Cancel</Button>
      </>}
      {state.fired === "Dispatched" && <p role="status">The agent ran it.</p>}
      {state.fired === "Deferred" && <p role="status">Retry scheduled</p>}
      {state.fired === "Raced" && <p role="status">Already running</p>}
      {state.fired === "SkippedRun" && <p role="status">Run skipped</p>}
      {failureMessage !== undefined && <Alert variant="warn">{failureMessage}</Alert>}
      {state.change.live && <Spinner size="sm" label="Updating" />}
      {model.can({ type: "checkChange" }) && <Alert variant="warn" role="status">Change unconfirmed
        <Button size="sm" variant="secondary" onClick={() => send({ type: "checkChange" })}>Check change</Button>
      </Alert>}
      {model.can({ type: "resendChange" }) && (
        <Button variant="secondary" onClick={() => send({ type: "resendChange" })}>Send again</Button>
      )}
      {model.can({ type: "letGo" }) && (
        <Button variant="secondary" onClick={() => send({ type: "letGo" })}>Allow a different change</Button>
      )}
      {model.can({ type: "dismissRecovery" }) && (
        <Button variant="ghost" onClick={() => send({ type: "dismissRecovery" })}>Dismiss notice</Button>
      )}
      {state.change.attempt.outcome === "Refused" && state.fired === "NotFired" && <Alert variant="warn">Not applied</Alert>}
      {row !== undefined && !reviewEdit && state.review.showing && (
        <div role="group" aria-label="Review workflow action" data-screen-withheld="" className="mt-6 border-t border-border pt-4">
          <p className="leading-chat font-semibold">{reviewedPower ? `${reviewLabel(state.proposed)} “${reviewedPower.name}”?`
            : state.proposed === "Remove" ? `${menuLabel(row, "Remove")}?` : `${reviewLabel(state.proposed)}?`}</p>
          <div className="mt-6 flex flex-wrap gap-2.5">
            {canConfirm && <button type="button" onClick={() => send({ type: "confirmChange" })}
              className={cn(focusRing, "min-h-11 rounded-full bg-primary px-4.5 py-2.5 text-base text-primary-foreground")}>Confirm {state.proposed === "Remove" ? menuLabel(row, "Remove") : reviewLabel(state.proposed)}</button>}
            <button type="button" onClick={() => send({ type: "cancelReview" })}
              className={cn(focusRing, "min-h-11 rounded-full bg-secondary px-4.5 py-2.5 text-base")}>Cancel</button>
          </div>
        </div>
      )}
      <ConfirmDialog {...reviewScreen} open={canConfirm && (row === undefined || reviewEdit)} title={`${reviewLabel(state.proposed)} “${reviewedTitle}”?`}
        confirmLabel={reviewLabel(state.proposed)} destructive={state.proposed === "Remove"}
        onConfirm={() => send({ type: "confirmChange" })} onCancel={() => send({ type: "cancelReview" })}>
        {reviewEdit ? `${draft.text} · ${schedule}` : undefined}
      </ConfirmDialog>
    </section>
  );
}
