// spec/app/workflows/builder.md, "Story: Write a workflow step by step"; spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"; spec/app/workflows/generate.md, "Story: Have the agent draft a workflow"
import { Alert, Button, Checkbox, ChoiceSelect, ConfirmDialog, Input, Sheet, SheetContent, Spinner, Textarea, WorkflowChoice } from "@repo/ui";
import { Effect, Exit } from "effect";
import { ListChecks, Plus, Sparkles } from "lucide-react";
import { type MouseEvent, type RefObject, useMemo, useRef, useState, useSyncExternalStore } from "react";
import type { Machine as WorkflowMachine } from "../../gen/app__workflows.effect.vibe";
import { Machine as BuilderMachine } from "../../gen/app__workflows__builder.effect.vibe";
import { useMachine as useBuilder } from "../../gen/app__workflows__builder.react.ts";
import { type Builder, type Event, canRename, canReviewSave, canSetPreset, canSetTime, maxName, openBuilder, slotFree, unlocked } from "../../gen/app__workflows__builder.ts";
import { Machine as GenerateMachine } from "../../gen/app__workflows__generate.effect.vibe";
import { useMachine as useGenerate } from "../../gen/app__workflows__generate.react.ts";
import { type Event as GenerateEvent, type Generate, maxDescription } from "../../gen/app__workflows__generate.ts";
import type { Machine as ListMachine } from "../../gen/app__workflows__list.effect.vibe";
import { Machine as RunsMachine } from "../../gen/app__workflows__runs.effect.vibe";
import { useMachine as useRuns } from "../../gen/app__workflows__runs.react.ts";
import { running as isRunActive } from "../../gen/app__workflows__runs.ts";
import type { Preset } from "../../gen/app__workflows__schedule.ts";
import { maxText, textLimit } from "../../gen/app__workflows__steps.ts";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, prepareHtmlScreenFill, reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { suiteScreenConfirmation, suiteScreenDestination, suiteScreenReview } from "../assistant/suite-web-screen.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { type DraftOperation, DraftWords, acceptsWorkflowDates, adoptGeneratedDraft, adoptReviewedDraft, appendDraft, available, describeDraft, discardDraft, editable, generatedDraftReview, operations, removeDraftStep, renameDraft, resolveDraft, reviewedSchedule, saveReviewedWorkflow, textWorkflowSaveReview } from "./authoring.vibe";
import type { DefinitionWords } from "./lifecycle.vibe";
import { weekdayNames, workflowTimeEdit } from "./when.ts";

interface AuthoringProps extends Pick<Shown<Resident | BuilderMachine | GenerateMachine | RunsMachine | DraftWords | WorkflowMachine | ListMachine | DefinitionWords>, "runtime"> {
  readonly owner: number;
  /** Add shows the Steps choice, or this exact saved workflow is ready to open. */
  readonly offered?: boolean;
  readonly edit?: { readonly row: number; readonly version: number; readonly workflowId: string; readonly versionId: string | undefined; readonly readOnly: boolean };
  readonly standalone: boolean;
}

const titles: Readonly<Record<DraftOperation, string>> = {
  supplied_text: "Supplied text", selected_notes: "Selected notes", selected_reminders: "Reminders", calendar_range: "Calendar",
  contains: "Check for text", compose_draft: "Compose text", model_draft: "Draft with Alpha", save_note: "Save a note",
  app_notification: "Notify me", read_aloud: "Read aloud",
};
const presets: readonly { key: Preset; label: string }[] = [
  { key: "Manual", label: "Manual" }, { key: "Daily", label: "Every day" }, { key: "Weekdays", label: "Weekdays" },
  { key: "Weekends", label: "Weekends" }, { key: "Custom", label: "Custom" },
];
const dateRanges = [{ value: "fixed", label: "Fixed dates" }, { value: "relative", label: "From the run day" }] as const;
const builderLayer = "workflows-step-draft";
const inputChoicesLayer = "workflows-step-input-options";
const operationChoicesLayer = "workflows-step-operation-options";
const saveReviewLayer = "workflows-save-review";
const defaultOperations = new Set<DraftOperation>(["supplied_text", "compose_draft"]);
const calendarOperations = new Set<DraftOperation>([...defaultOperations, "calendar_range"]);
const stepFields: Partial<Record<DraftOperation, string>> = {
  contains: "Text",
  model_draft: "Instructions",
  save_note: "Note title",
  app_notification: "Notification title",
};
const calendarDays = /^[1-7]$/u;

const draftScope = (state: Builder) => [state.owner, state.workflow, state.version, state.offer.ticket].join("/");
const draftStamp = (state: Builder) => `${draftScope(state)}/${state.draft.base}/${state.draft.edits}`;
const confirmsDraftEdit = (before: Builder, after: Builder) => after.open && !after.review.showing
  && draftScope(after) === draftScope(before) && after.draft.edits === before.draft.edits + 1;

interface ComposeStepDraft {
  readonly source: number;
  readonly prefix: string;
  readonly suffix: string;
  readonly revision: number;
}

type PromptAction = Extract<GenerateEvent, { readonly type: "cancelGeneration" | "discardGenerated" }>;

interface PromptPress {
  readonly button: HTMLButtonElement;
  readonly action: PromptAction;
  readonly editor: HTMLElement;
  readonly sheet: HTMLDivElement;
  readonly current: (state: Generate) => boolean;
  readonly confirmed: () => boolean;
}

interface StepScreen {
  readonly draft: string;
  readonly current: () => boolean;
  readonly bindCompose: (button: HTMLButtonElement, draft: ComposeStepDraft) => () => void;
}

interface PickerChoice {
  readonly value: string;
  readonly label: string;
}

interface StepPicker {
  readonly layer: string;
  readonly trigger: RefObject<HTMLButtonElement | null>;
  readonly choices: readonly PickerChoice[];
  readonly held: PickerChoice | undefined;
}

interface StepVisit {
  readonly draft: string | undefined;
  readonly revision: number;
}

function usePickerReadback(screen: StepScreen | undefined, visit: StepVisit, { nextVisit, permitsPicker, standalone }: {
  nextVisit: StepVisit; permitsPicker: boolean; standalone: boolean;
}) {
  const { revision } = visit;
  const pickerVisit = screen ? visit : undefined;
  const stepFormRef = useRef<HTMLFormElement>(null);
  const choiceShown = (picker: StepPicker, form: HTMLFormElement, button: HTMLButtonElement, label: string, edit: number, open: boolean) =>
    stepFormRef.current === form && picker.trigger.current === button && form.contains(button)
    && form.dataset.alphaDraftRevision === String(edit) && screen?.current() === true
    && button.getAttribute("aria-expanded") === String(open) && button.textContent?.trim() === label;
  const pickerOpener = (picker: StepPicker, button: HTMLButtonElement) => {
    const { held } = picker;
    if (!pickerVisit || !held || (picker.layer === operationChoicesLayer && !permitsPicker)) return undefined;
    return () => {
      const form = stepFormRef.current;
      if (!form || !choiceShown(picker, form, button, held.label, revision, false)) return undefined;
      return {
        owner: pickerVisit,
        opened: (front: Element | undefined) => front !== undefined && front.id !== "" && front.isConnected
          && front.matches('[data-alpha-choice-dialog][data-state="open"]') && front.getAttribute("data-alpha-suite-layer") === picker.layer
          && button.getAttribute("aria-controls") === front.id && button.ownerDocument.getElementById(front.id) === front
          && choiceShown(picker, form, button, held.label, revision, true),
      };
    };
  };
  const pickerOption = (picker: StepPicker, choice: PickerChoice, offered: boolean) => {
    const { held } = picker;
    if (!offered || !pickerVisit || !held) return {
      "data-alpha-suite-control": screen && picker.layer === operationChoicesLayer ? "" : undefined,
      "data-screen-observe-only": "",
    };
    const keeping = choice === held;
    const capture = (element: HTMLButtonElement) => {
      const form = stepFormRef.current;
      const trigger = picker.trigger.current;
      const dialog = element.closest(`[data-alpha-choice-dialog][data-alpha-suite-layer='${picker.layer}'][data-state='open']`);
      if (!form || !trigger || !dialog?.id || trigger.getAttribute("aria-controls") !== dialog.id
        || element.getAttribute("aria-selected") !== String(keeping)
        || !choiceShown(picker, form, trigger, held.label, revision, true)) return undefined;
      return (anchor: Element | undefined) => !dialog.isConnected && anchor?.contains(form) === true
        && choiceShown(picker, form, trigger, choice.label, revision + (keeping ? 0 : 1), false);
    };
    return {
      "data-alpha-suite-control": builderLayer,
      "data-screen-press-receipt": standalone ? undefined : "",
      ref: (element: HTMLButtonElement | null) => {
        if (!element) return;
        if (!standalone) return bindScreenControlVisit(element, pickerVisit);
        const identity = JSON.stringify([pickerVisit.draft, revision, held.value, choice.value, ...picker.choices.map(({ value }) => value)]);
        return suiteScreenDestination(element, () => capture(element), identity, "local-draft");
      },
      onClick: (event: MouseEvent<HTMLButtonElement>) => {
        const option = event.currentTarget;
        claimScreenPress(option, () => {
          const arrived = capture(option);
          if (!arrived) {
            event.preventDefault();
            return Promise.resolve(false);
          }
          return Promise.resolve({ destination: "same-view", confirmed: () => arrived(seeScreen(option.ownerDocument)?.root) });
        });
      },
    };
  };
  const ownedPicker = (picker: StepPicker, change: (value: string) => void, {
    active, offered, allowed,
  }: { active: boolean; offered: boolean; allowed: (choice: PickerChoice) => boolean }) => {
    const { trigger, held, layer } = picker;
    const ref = (button: HTMLButtonElement | null) => {
      if (!button || !active || !held || !pickerVisit) return;
      trigger.current = button;
      const unbind = bindScreenControlVisit(button, pickerVisit);
      const release = offered ? bindScreenFill(button, (value) => {
        const form = stepFormRef.current;
        const choice = picker.choices.find((item) => item.label === value);
        if (!form || !choice || !allowed(choice) || (layer === inputChoicesLayer && choice === held)
          || !choiceShown(picker, form, button, held.label, revision, false)) return undefined;
        const changed = choice !== held;
        return {
          nextVisit: changed ? nextVisit : pickerVisit,
          apply: () => { if (changed) change(choice.value); },
          waitForReadback: true,
          confirmed: () => choiceShown(picker, form, button, choice.label, changed ? nextVisit.revision : revision, false),
        };
      }, pickerOpener(picker, button)) : undefined;
      return () => {
        release?.();
        unbind();
        if (trigger.current === button) trigger.current = null;
      };
    };
    return {
      trigger: { ref, "data-alpha-suite-control": offered ? "" : undefined, "data-screen-observe-only": offered ? undefined : "" },
      layer: active ? layer : undefined,
      option: (choice: PickerChoice) => pickerOption(picker, choice, active && allowed(choice)),
    };
  };
  return { stepFormRef, ownedPicker };
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function StepInput({ standalone, options, prior, notes, calendars, list, calendarAccess, openSettings, loading, failed, zone, runDay, onAdd, screen }: {
  standalone: boolean;
  options: readonly DraftOperation[];
  prior: readonly { id: number }[];
  notes: readonly { id: string; title: string }[] | undefined;
  calendars: readonly { id: string; title: string }[] | undefined;
  list: (operation: "SelectedNotes" | "CalendarRange") => void;
  calendarAccess: boolean;
  openSettings: (() => void) | undefined;
  loading: boolean;
  failed: boolean;
  zone: string;
  runDay: boolean;
  onAdd: (operation: DraftOperation, source: number, text: string, suffix: string, selected: readonly string[], runDays?: number) => Promise<boolean>;
  screen?: StepScreen;
}) {
  const [operation, setOperation] = useState<DraftOperation>("supplied_text");
  const [source, setSource] = useState(0);
  const [lastInput, setLastInput] = useState(0);
  const [text, setText] = useState("");
  const [suffix, setSuffix] = useState("");
  const [choices, setChoices] = useState<readonly string[]>([]);
  const [rejected, setRejected] = useState(false);
  const [relative, setRelative] = useState(false);
  const [days, setDays] = useState("1");
  const [visit, setVisit] = useState<StepVisit>({ draft: screen?.draft, revision: 0 });
  const { revision } = visit;
  const nextVisit = { draft: screen?.draft, revision: revision + 1 };
  const revised = () => setVisit((current) => current === visit ? nextVisit : { draft: current.draft, revision: current.revision + 1 });
  if (visit.draft !== screen?.draft) revised();
  const permitsPicker = !loading && !relative && days === "1";
  const { stepFormRef, ownedPicker } = usePickerReadback(screen, visit, { nextVisit, permitsPicker, standalone });
  const sourceTriggerRef = useRef<HTMLButtonElement>(null);
  const operationTriggerRef = useRef<HTMLButtonElement>(null);
  const dateTriggerRef = useRef<HTMLButtonElement>(null);
  const selected = options.find((item) => item === operation) ?? options[0];
  if (selected === undefined) return null;
  const from = prior.find((step) => step.id === source) ?? prior.at(-1);
  const first = selected === "supplied_text" || selected === "selected_notes" || selected === "selected_reminders" || selected === "calendar_range";
  const inputId = first ? 0 : from?.id ?? 0;
  const asksForNoText = selected === "selected_reminders" || selected === "read_aloud";
  const resources = selected === "selected_notes" || selected === "calendar_range";
  const calendar = selected === "calendar_range";
  const rows = calendar ? calendars : notes;
  const useRunDay = calendar && runDay && relative;
  const dayCount = calendarDays.test(days) ? Number(days) : undefined;
  const missing = resources ? choices.length === 0 || (calendar && (useRunDay ? dayCount === undefined : !text || !suffix || suffix <= text))
    : !asksForNoText && text.trim() === "" && selected !== "compose_draft";
  const submit = async () => {
    const added = await onAdd(selected, inputId, text, suffix, choices, useRunDay ? dayCount : undefined);
    setRejected(!added);
    if (added) {
      setText("");
      setSuffix("");
      setChoices([]);
      revised();
    }
    return added;
  };
  const suppliedText = selected === "supplied_text";
  const stepField = stepFields[selected];
  const dateReady = calendarAccess && calendars !== undefined && !loading && !failed;
  const draftField = (ready: boolean, change: (value: string) => void, accepts?: (value: string) => boolean) => ({
    "data-story": 'spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"',
    "data-quint": "screenStepAllowed",
    "data-alpha-suite-control": screen && ready ? "" : undefined,
    "data-screen-value-withheld": "",
    "data-screen-fully-visible": "",
    ref: (field: HTMLInputElement | HTMLTextAreaElement | null) => {
      if (!field) return;
      if (!screen || !ready) return bindScreenControlVisit(field, false);
      const release = bindScreenControlVisit(field, visit);
      if (standalone && field instanceof HTMLTextAreaElement) return release;
      const unbind = bindScreenFill(field, (value) => {
        const form = stepFormRef.current;
        const current = (edit: number) => form !== null && form === stepFormRef.current && form.contains(field)
          && form.dataset.alphaDraftRevision === String(edit) && screen.current();
        if (!current(revision) || !prepareHtmlScreenFill(field, value) || (accepts && !accepts(value))) return undefined;
        return {
          nextVisit,
          apply: () => { change(value); revised(); },
          waitForReadback: true,
          confirmed: () => current(nextVisit.revision) && field.value === value,
        };
      });
      return () => { unbind(); release(); };
    },
  });
  const compose = screen && selected === "compose_draft" && from ? { source: from.id, prefix: text, suffix, revision } : undefined;
  const sourceChoices = first ? [] : prior.map(({ id }, index) => ({ value: String(id), label: `Step ${index + 1}` }));
  const sourceValue = String(from?.id ?? "");
  const offersInput = screen !== undefined && !first && from !== undefined;
  const offersSource = offersInput && sourceChoices.length > 1;
  const heldSource = sourceChoices.find(({ value }) => value === sourceValue);
  const operationChoices = options.map((value) => ({ value, label: titles[value] }));
  const sourcePicker = { layer: inputChoicesLayer, trigger: sourceTriggerRef, choices: sourceChoices, held: heldSource };
  const operationPicker = { layer: operationChoicesLayer, trigger: operationTriggerRef, choices: operationChoices,
    held: operationChoices.find(({ value }) => value === selected) };
  const datePicker = { layer: "workflows-step-date-options", trigger: dateTriggerRef, choices: dateRanges, held: dateRanges[useRunDay ? 1 : 0] };
  const offersDate = screen !== undefined && calendar && runDay && dateReady;
  const chooseRange = (value: string) => { setRelative(value === "relative"); revised(); };
  const chooseSource = (value: string) => { setSource(Number(value)); revised(); };
  const stepOperations = permitsPicker ? calendarOperations : defaultOperations;
  const offersStep = screen !== undefined && stepOperations.has(selected)
    && options.some((item) => item !== selected && stepOperations.has(item))
    && text === "" && suffix === "" && choices.length === 0;
  const resetStep = (chosen: DraftOperation) => {
    setOperation(chosen);
    setSource(0);
    setRejected(false);
    setText("");
    setSuffix("");
    setChoices([]);
    revised();
  };
  // spec/app/workflows/builder.md, "A step is removed from the end, so no step loses what it reads"
  if (lastInput !== inputId) setLastInput(inputId);
  if (selected !== operation || (lastInput !== 0 && !prior.some((step) => step.id === lastInput))) {
    resetStep(selected);
    setRelative(false);
    setDays("1");
  }
  const chooseStep = (value: string) => {
    const chosen = options.find((item) => item === value);
    if (chosen !== undefined && chosen !== selected) resetStep(chosen);
  };
  return (
    <form ref={stepFormRef} data-alpha-draft-revision={screen ? revision : undefined} className="flex flex-col gap-3" onSubmit={(event) => {
      event.preventDefault();
      void submit();
    }}>
      <label className="grid gap-1 text-sm">Step
        <ChoiceSelect label="Step" value={selected} choices={operationChoices} onValueChange={chooseStep}
          data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed"
          owned={ownedPicker(operationPicker, chooseStep, {
            active: screen !== undefined, offered: offersStep,
            allowed: (choice) => offersStep && options.some((op) => op === choice.value && stepOperations.has(op)),
          })} />
      </label>
      {!first && <label className="grid gap-1 text-sm">Input from
        <ChoiceSelect label="Input from" value={sourceValue} choices={sourceChoices} onValueChange={chooseSource}
          data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed"
          owned={ownedPicker(sourcePicker, chooseSource, { active: offersInput, offered: offersSource, allowed: () => true })} />
      </label>}
      {resources ? (
        <fieldset className="flex flex-col gap-2">
          <legend className="text-sm font-semibold">{calendar ? "Calendars" : "Notes"}</legend>
          {calendar && openSettings ? <Button type="button" variant="secondary" onClick={openSettings}>Open Android permissions</Button> : (
            <Button type="button" variant="secondary" disabled={loading} onClick={() => list(calendar ? "CalendarRange" : "SelectedNotes")}>
              {calendar ? (calendarAccess ? "Show calendars" : "Allow calendar access") : "Show notes"}
            </Button>
          )}
          {loading && <Spinner aria-label="Reading sources" />}
          {failed && <Alert variant="warn" role="status">Couldn’t load sources</Alert>}
          {rows?.length === 0 && <p className="text-sm text-muted-foreground">{calendar ? "No calendars" : "No notes"}</p>}
          {rows && <div className="max-h-48 overflow-auto">
            {rows.map(({ id, title }) => {
              const labelText = title || (calendar ? "Unnamed calendar" : "Untitled note");
              return (
                <label key={id} className="flex min-h-11 items-center gap-3 text-sm">
                  <Checkbox
                    aria-label={labelText}
                    checked={choices.includes(id)}
                    disabled={choices.length >= 16 && !choices.includes(id)}
                    onCheckedChange={(checked) => { setChoices(checked === true ? [...choices, id] : choices.filter((one) => one !== id)); revised(); }}
                  />
                  {labelText}
                </label>
              );
            })}
          </div>}
          {calendar && rows && (
            <div className="grid grid-cols-2 gap-2">
              {runDay && <label className="col-span-2 grid gap-1 text-sm">Date range
                <ChoiceSelect label="Date range" choices={dateRanges} value={datePicker.held.value} onValueChange={chooseRange}
                  data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed"
                  owned={ownedPicker(datePicker, chooseRange, { active: offersDate, offered: offersDate, allowed: () => true })} />
              </label>}
              {useRunDay ? <label className="col-span-2 grid gap-1 text-sm">Days
                <Input type="number" min={1} max={7} step={1} value={days} {...draftField(dateReady, setDays, (value) => calendarDays.test(value))}
                  onChange={(event) => { setDays(event.currentTarget.value); revised(); }} />
              </label> : <>
                <label className="grid gap-1 text-sm">From<Input type="date" value={text}
                  {...draftField(dateReady, setText, (value) => value === "" || acceptsWorkflowDates(value, suffix, zone))}
                  onChange={(event) => { setText(event.currentTarget.value); revised(); }} /></label>
                <label className="grid gap-1 text-sm">Until<Input type="date" value={suffix}
                  {...draftField(dateReady, setSuffix, (value) => value === "" || acceptsWorkflowDates(text, value, zone))}
                  onChange={(event) => { setSuffix(event.currentTarget.value); revised(); }} /></label>
              </>}
              <p className="col-span-2 text-caption text-muted-foreground">Max 7 days · {zone}</p>
            </div>
          )}
        </fieldset>
      ) : asksForNoText ? (selected === "selected_reminders" && <p className="text-caption text-muted-foreground">Due &amp; completed today · up to 50</p>)
        : <label className="grid gap-1 text-sm">{stepField ?? (suppliedText ? "Text" : "Prefix")}
          <Textarea {...draftField(suppliedText || from !== undefined, setText)}
            value={text} maxLength={textLimit(operations[selected])}
            onChange={(event) => { setText(event.currentTarget.value); revised(); }} />
        </label>}
      {selected === "compose_draft" && <label className="grid gap-1 text-sm">Suffix
        <Input {...draftField(compose !== undefined, setSuffix)}
          value={suffix} maxLength={Math.max(0, maxText - text.length)} onChange={(event) => { setSuffix(event.currentTarget.value); revised(); }} />
      </label>}
      {rejected && <Alert variant="warn" role="status">{calendar
        ? "Pick calendars · max 7 days"
        : "Invalid step inputs"}</Alert>}
      <Button type="submit" variant="secondary" disabled={missing || (!first && from === undefined)}
        data-alpha-suite-control={suppliedText ? "" : compose ? "workflows-step-draft" : undefined}
        ref={suppliedText ? (element) => element ? suiteScreenConfirmation(element, JSON.stringify([prior.length, text]), async (press) => {
          let added: Promise<boolean> | undefined;
          return press(() => { added = submit(); }) && (await added) === true;
        }) : undefined : screen && compose ? (element) => element ? screen.bindCompose(element, compose) : undefined : undefined}>
        <Plus aria-hidden />Add step
      </Button>
    </form>
  );
}

type DraftWordsService = typeof DraftWords extends { readonly Service: infer S } ? S : never;
type DraftSnapshot = ReturnType<DraftWordsService["snapshot"]>;

/** Create a typed workflow, set when it runs, and review exactly what the agent will save. */
function useAuthoringScreenBindings({
  runtime, state, draft, draftWords, draftRevision, mayOfferPrompt, thinSchedule,
  reviewedSuggestion, readBuilder, readGeneration, tell,
}: {
  readonly runtime: AuthoringProps["runtime"];
  readonly state: Builder;
  readonly draft: DraftSnapshot;
  readonly draftWords: DraftWordsService;
  readonly draftRevision: string;
  readonly mayOfferPrompt: boolean;
  readonly thinSchedule: boolean;
  readonly reviewedSuggestion: ReturnType<typeof generatedDraftReview>;
  readonly readBuilder: () => Builder;
  readonly readGeneration: () => ReturnType<typeof useGenerate>["state"] & object;
  readonly tell: (event: Event) => void;
}) {
  const builderRef = useRef<HTMLElement>(null);
  const nameVisitRef = useRef({});
  const stepsRef = useRef<HTMLOListElement>(null);
  const promptRef = useRef<HTMLDivElement>(null);
  const promptInputRef = useRef<HTMLTextAreaElement>(null);
  const reviewRef = useRef<HTMLDivElement>(null);
  const bindUseDraft = (button: HTMLButtonElement | null) => {
    if (!button || !reviewedSuggestion) return;
    const held = reviewedSuggestion;
    return suiteScreenReview(button, held.draft, () => {
      const editor = builderRef.current;
      const sheet = promptRef.current;
      const input = promptInputRef.current;
      const list = stepsRef.current;
      if (!editor || !sheet?.contains(button) || !input || !sheet.contains(input) || !list) return Promise.resolve(undefined);
      const promptValue = input.value;
      const mounted = () => builderRef.current === editor && promptRef.current === sheet && sheet.isConnected && sheet.contains(button)
        && promptInputRef.current === input && sheet.contains(input) && input.value === promptValue && stepsRef.current === list
        && button.ownerDocument.visibilityState === "visible" && seeScreen(button.ownerDocument)?.root === sheet
        && draftWords.snapshot() === held.draft && generatedDraftReview(readBuilder(), readGeneration(), held.draft)?.detail === held.detail;
      if (!mounted()) return Promise.resolve(undefined);
      const confirmed = (anchor: Element) => {
        const after = readBuilder();
        const generated = readGeneration();
        const words = draftWords.snapshot();
        const replaced = held.generated.spec;
        return anchor.contains(editor) && builderRef.current === editor && stepsRef.current === list && editor.contains(list)
          && !sheet.isConnected && generated.ending === "Used" && !generated.describing && generated.generation.ticket === held.generated.ticket
          && confirmsDraftEdit(state, after) && after.when.preset === "Manual" && after.saved === held.saved
          && words.name === held.draft.name && words.description === replaced.description && words.steps === replaced.steps
          && words.generated === undefined && Array.from(list.children, (step) => step.textContent).join("\n")
            === replaced.steps.map((step) => titles[step.operation]).join("\n");
      };
      return Promise.resolve({ title: "Use generated draft", detail: held.detail, perform: async (approved) => {
        const result = await runtime.runPromise(adoptReviewedDraft(held, mounted, approved));
        return result === "applied" ? confirmed : result;
      } });
    });
  };
  const keptForReview = (current: Builder) => current.open && draftStamp(current) === draftRevision
    && current.draft.sync === "Kept" && !current.save.offered && !current.save.live;
  const showingReview = (current: Builder) => keptForReview(current) && current.review.showing
    && current.shown === current.draft.edits && current.review.shown === current.review.revision;
  const pendingReview = showingReview(state);
  const mayPrepareSave = pendingReview && textWorkflowSaveReview(state, draft) !== undefined;
  const bindReview = (button: HTMLButtonElement | null) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const editor = builderRef.current;
      const before = readBuilder();
      const run = runtime.runSync(Effect.flatMap(RunsMachine, (machine) => machine.get()));
      const busy = before.workflow > 0 && run.workflow === before.workflow && isRunActive(run);
      if (!editor?.contains(button) || reviewRef.current || !keptForReview(before) || !canReviewSave(before, busy)) return undefined;
      return (anchor) => builderRef.current === editor && reviewRef.current === anchor && showingReview(readBuilder());
    }, draftRevision);
  };
  const bindCancelReview = (button: HTMLButtonElement | null) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const editor = builderRef.current;
      const dialog = reviewRef.current;
      if (!editor || !dialog?.contains(button) || !showingReview(readBuilder())) return undefined;
      return (anchor) => {
        const after = readBuilder();
        return !dialog.isConnected && anchor.contains(editor) && builderRef.current === editor
          && keptForReview(after) && !after.review.showing;
      };
    }, draftRevision);
  };
  const bindSaveReview = (button: HTMLButtonElement | null) => {
    if (!button) return;
    return suiteScreenReview(button, draft, () => {
      const editor = builderRef.current;
      const dialog = reviewRef.current;
      const mounted = () => editor !== null && builderRef.current === editor && dialog !== null
        && reviewRef.current === dialog && dialog.isConnected && dialog.contains(button);
      if (!mounted() || draftWords.snapshot() !== draft) return Promise.resolve(undefined);
      const held = textWorkflowSaveReview(readBuilder(), draft);
      if (!held) return Promise.resolve(undefined);
      return Promise.resolve({
        title: "Save workflow",
        detail: held.detail,
        perform: (approved) => runtime.runPromise(saveReviewedWorkflow(held, mounted, approved)),
      });
    });
  };
  const stepScreen: StepScreen | undefined = mayOfferPrompt ? {
    draft: draftRevision,
    current: () => {
      const current = readBuilder();
      return draftStamp(current) === draftRevision && unlocked(current) && !current.review.showing;
    },
    bindCompose: (button, contents) => suiteScreenDestination(button, () => {
      const before = readBuilder();
      const builderElement = builderRef.current;
      const list = stepsRef.current;
      const form = button.form;
      if (!builderElement || !form || !builderElement.contains(form) || !list || list.children.length !== before.steps.length
        || form.dataset.alphaDraftRevision !== String(contents.revision) || draftStamp(before) !== draftRevision
        || !unlocked(before) || before.review.showing) return undefined;
      const source = runtime.runSync(draftWords.view()).steps[before.steps.findIndex(({ id }) => id === contents.source)]?.id;
      if (source === undefined) return undefined;
      return (anchor) => {
        const after = readBuilder();
        const added = after.steps.at(-1);
        const appended = runtime.runSync(draftWords.view()).steps.at(-1);
        return anchor.contains(builderElement) && builderRef.current === builderElement && stepsRef.current === list
          && confirmsDraftEdit(before, after) && after.steps.length === before.steps.length + 1
          && added?.op === "ComposeDraft" && added.id === before.next && added.source === contents.source
          && appended?.operation === "compose_draft" && appended.source === source
          && appended.prefix === contents.prefix && appended.suffix === contents.suffix
          && list.children.length === after.steps.length && list.lastElementChild?.textContent === titles.compose_draft;
      };
    }, `${draftRevision}/${contents.source}/${contents.revision}`),
  } : undefined;
  const bindPreset = (button: HTMLButtonElement | null, preset: Preset) => {
    if (button === null) return;
    return suiteScreenDestination(button, () => {
      const before = readBuilder();
      const form = builderRef.current;
      if (!form?.contains(button) || draftStamp(before) !== draftRevision || before.review.showing || !canSetPreset(before, preset)) return undefined;
      return (anchor) => {
        const after = readBuilder();
        return anchor.contains(form) && builderRef.current === form && form.contains(button)
          && button.getAttribute("aria-pressed") === "true" && confirmsDraftEdit(before, after) && after.when.preset === preset;
      };
    }, `${draftRevision}:${preset}`);
  };
  const typeName = (name: string) => {
    nameVisitRef.current = {};
    void runtime.runPromiseExit(renameDraft(name));
  };
  const bindName = (input: HTMLInputElement | null) => {
    if (!input || !draft.target) return;
    if (!mayOfferPrompt) return bindScreenControlVisit(input, false);
    const target = draft.target;
    const visit = nameVisitRef.current;
    const release = bindScreenControlVisit(input, visit);
    const unbind = bindScreenFill(input, (value) => {
      const form = builderRef.current;
      const mounted = () => nameVisitRef.current === visit && form !== null && form.isConnected
        && form.contains(input) && builderRef.current === form && !input.disabled;
      const current = (live: Builder, words: DraftSnapshot) => mounted() && input.value === draft.name
        && words === draft && draftStamp(live) === draftRevision && !live.review.showing
        && canRename(live, value.length) && runtime.runSync(editable(live, target));
      const before = readBuilder();
      if (!value.isWellFormed() || /[\p{Cc}\u2028\u2029]/u.test(value) || !current(before, draftWords.snapshot())) return;
      return {
        apply: () => { void runtime.runPromiseExit(renameDraft(value, current)); },
        waitForReadback: true,
        confirmed: () => {
          const after = readBuilder();
          const words = draftWords.snapshot();
          return mounted() && input.value === value
            && words.name === value && words.target === target && words.editor === draft.editor
            && runtime.runSync(editable(after, target))
            && (value === draft.name ? current(after, words) : confirmsDraftEdit(before, after));
        },
      };
    });
    return () => { unbind(); release(); };
  };
  const bindTime = (input: HTMLInputElement | null) => {
    if (input === null || !thinSchedule) return;
    return bindScreenFill(input, (value) => {
      const edit = workflowTimeEdit(value);
      const before = readBuilder();
      const form = builderRef.current;
      if (!edit || !form?.contains(input) || draftStamp(before) !== draftRevision
        || before.review.showing || !canSetTime(before, edit.hour, edit.minute)) return undefined;
      return {
        apply: () => tell(edit),
        waitForReadback: true,
        confirmed: () => {
          const after = readBuilder();
          return builderRef.current === form && form.contains(input) && input.value === value && confirmsDraftEdit(before, after)
            && after.when.preset === before.when.preset
            && after.when.hour === edit.hour && after.when.minute === edit.minute;
        },
      };
    });
  };
  return { builderRef, stepsRef, promptRef, promptInputRef, reviewRef, bindUseDraft, pendingReview, mayPrepareSave, bindReview, bindCancelReview, bindSaveReview, stepScreen, bindPreset, bindName, typeName, bindTime };
}

export function Authoring({ runtime, owner, offered = true, standalone, edit }: AuthoringProps) {
  const builder = useBuilder(runtime);
  const generate = useGenerate(runtime);
  const runs = useRuns(runtime);
  const draftWords = runtime.runSync(DraftWords);
  const draft = useSyncExternalStore(draftWords.subscribe, draftWords.snapshot, draftWords.snapshot);
  const state = builder.state;
  const target = useMemo(() => edit?.versionId
    ? { owner, row: edit.row, version: edit.version, workflowId: edit.workflowId, versionId: edit.versionId } : undefined,
  [owner, edit?.row, edit?.version, edit?.workflowId, edit?.versionId]);
  const model = generate.state;
  if (!state || state.owner !== owner) return <Spinner aria-label="Opening Workflows" />;
  const workflow = edit?.row ?? 0;
  const activeRun = runs.state !== undefined && workflow > 0 && runs.state.workflow === workflow && isRunActive(runs.state);
  const tell = (event: Event) => { if (builder.can(event)) void builder.send(event); };
  if (!state.open) {
    if (state.save.live && workflow === state.workflow) return <Spinner aria-label="Saving workflow" />;
    if (!offered) return null;
    if (edit?.readOnly && (draft.owner !== owner || (draft.target?.workflowId ?? draft.storedWorkflowId) !== edit.workflowId)) return null;
    if (!slotFree(state, workflow)) return <Alert role="status">Save or discard your other draft first.</Alert>;
    const open = { type: "openBuilder", workflow, version: edit?.version ?? 0, unfinished: activeRun } as const;
    if (!builder.can(open)) return null;
    if (!edit) return <WorkflowChoice label="Steps" data-alpha-suite-control={builderLayer} icon={<ListChecks />} onClick={() => tell(open)} />;
    const expected = openBuilder(state, workflow, edit.version, activeRun).state;
    const eligible = !edit.readOnly && target !== undefined && expected.version === edit.version && !state.save.offered
      && (!draft.target || draft.target.workflowId === target.workflowId && draft.target.versionId === target.versionId);
    const current = (live: Builder) => eligible && !live.open && draftStamp(live) === draftStamp(state)
      && draftWords.snapshot() === draft && runtime.runSync(editable(expected, target));
    const arrived = (anchor: Element) => {
      const live = runtime.runSync(Effect.flatMap(BuilderMachine, (machine) => machine.get()));
      const words = draftWords.snapshot();
      return target !== undefined && draftScope(live) === draftScope(expected) && unlocked(live)
        && words.owner === owner && words.target?.workflowId === target.workflowId && words.target.versionId === target.versionId
        && runtime.runSync(editable(live, target)) && anchor.getAttribute("data-alpha-draft-revision") === draftStamp(live)
        && anchor.querySelector<HTMLInputElement>("input[data-alpha-workflow-name]")?.value === words.name;
    };
    const bind = (button: HTMLButtonElement | null) => {
      if (!button || !eligible) return;
      if (!standalone) return bindScreenControlVisit(button, target);
      return suiteScreenDestination(button, () => current(runtime.runSync(Effect.flatMap(BuilderMachine, (machine) => machine.get())))
        ? arrived : undefined, target, "read");
    };
    return <Button variant="secondary" className="mt-3" ref={bind} data-screen-observe-only={!eligible ? "" : undefined}
      data-alpha-suite-control={standalone && eligible ? builderLayer : undefined} data-screen-press-receipt={!standalone && eligible ? "" : undefined}
      data-story='spec/app/workflows/builder.md, "Story: Write a workflow step by step"' data-quint="openBuilder"
      onClick={({ currentTarget: button }) => {
        const dispatch = () => runtime.runPromiseExit(Effect.flatMap(BuilderMachine, (machine) =>
          machine.send(open, (live) => button.isConnected && current(live))));
        if (claimScreenPress(button, async () => {
          const front = seeScreen(button.ownerDocument)?.root;
          if (!front?.contains(button) || Exit.isFailure(await dispatch())) return false;
          return { destination: "same-view", confirmed: () => {
            const editor = front.querySelector('[data-alpha-suite-layer="workflows-step-draft"]');
            return editor !== null && seeScreen(button.ownerDocument)?.root === front && arrived(editor);
          } };
        })) return;
        if (eligible) void dispatch();
        else tell(open);
      }}>{edit.readOnly ? "Review saved draft" : "Edit steps"}</Button>;
  }
  if (state.workflow !== workflow || state.offer.status === "Loading") return <Spinner aria-label="Reading available steps" />;
  if (draft.editProblem === "otherDraft") return <Alert role="status">Save or discard your other draft first.</Alert>;
  const current = !edit || (offered && !edit.readOnly && state.version === edit.version && draft.target?.workflowId === edit.workflowId
    && draft.target.versionId === edit.versionId && state.offer.status === "Loaded");
  const draftIncomplete = draft.name.trim() === "" || draft.steps.length === 0 || state.draft.sync !== "Kept";
  const unfinished = !current || activeRun || draftIncomplete;
  return <AuthoringOpen key={`${draft.owner}/${draft.editor}`} runtime={runtime} standalone={standalone} builder={builder} generate={generate} state={state} model={model}
    draftWords={draftWords} draft={draft} blocked={activeRun || !current} unfinished={unfinished} tell={tell} />;
}

function SaveStatus({ state, draft, builder, tell, unfinished, bindings }: {
  readonly state: Builder;
  readonly draft: DraftSnapshot;
  readonly builder: ReturnType<typeof useBuilder>;
  readonly tell: (event: Event) => void;
  readonly unfinished: boolean;
  readonly bindings: ReturnType<typeof useAuthoringScreenBindings>;
}) {
  const { pendingReview, reviewRef, bindCancelReview, mayPrepareSave, bindSaveReview } = bindings;
  const mayResend = !unfinished && builder.can({ type: "reviewResend" });
  const confirm: Event = state.save.offered ? { type: "confirmResend" } : { type: "confirmSave", unfinished };
  const mayConfirm = !unfinished && builder.can(confirm);
  const dialog = {
    open: state.review.showing,
    title: `Save “${draft.name.trim()}”?`,
    onCancel: () => tell({ type: "cancelSave" }),
    ...(pendingReview ? {
      screenReview: { layer: saveReviewLayer, title: "Review workflow", ref: reviewRef,
        cancel: { layer: builderLayer, ref: bindCancelReview }, confirm: mayConfirm && mayPrepareSave ? bindSaveReview : undefined },
    } : { screen: "withheld" as const }),
  };
  const description = <>
    {state.when.preset === "Manual" ? "Runs only when you start it." : `${reviewedSchedule(state, draft)}.`}{" "}
    {!mayConfirm ? "This workflow can’t be saved right now." : state.workflow > 0 ? "This updates the existing workflow. It will be off after saving." : "It starts turned off."}
  </>;
  return (
    <>
      {state.save.live && <Spinner aria-label="Saving workflow" />}
      {builder.can({ type: "checkSave" }) && <Alert variant="warn" role="status">
        Save unconfirmed
        <Button variant="secondary" onClick={() => tell({ type: "checkSave" })}>Check save</Button>
      </Alert>}
      {(mayResend || builder.can({ type: "letGo" })) && (
        <div className="flex flex-wrap gap-2">
          {mayResend && <Button variant="secondary" onClick={() => tell({ type: "reviewResend" })}>Review the same save</Button>}
          {builder.can({ type: "letGo" }) && <Button variant="secondary" onClick={() => tell({ type: "letGo" })}>Allow a different save</Button>}
        </div>
      )}
      {state.save.attempt.outcome === "Refused" && !state.save.offered && <Alert variant="warn" role="status">Not saved</Alert>}
      {mayConfirm
        ? <ConfirmDialog {...dialog} onConfirm={() => tell(confirm)}
            confirmLabel={state.save.offered ? "Send again" :
              <span data-story='spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"' data-quint="confirmSave">Save workflow</span>}>
            {description}
          </ConfirmDialog>
        : <ConfirmDialog {...dialog}>{description}</ConfirmDialog>}
    </>
  );
}

function AuthoringOpen({ runtime, standalone, builder, generate, state, model, draftWords, draft, blocked, unfinished, tell }: {
  readonly runtime: AuthoringProps["runtime"];
  readonly standalone: boolean;
  readonly builder: ReturnType<typeof useBuilder>;
  readonly generate: ReturnType<typeof useGenerate>;
  readonly state: Builder;
  readonly model: ReturnType<typeof useGenerate>["state"];
  readonly draftWords: DraftWordsService;
  readonly draft: DraftSnapshot;
  readonly blocked: boolean;
  readonly unfinished: boolean;
  readonly tell: (event: Event) => void;
}) {
  const [prompt, setPrompt] = useState("");
  const pendingPromptPressRef = useRef<PromptPress | null>(null);
  const editable = unlocked(state);
  const describe = { type: "describe", unlocked: editable, generates: state.generates } as const;
  const closePrompt = { type: "cancelGeneration" } as const;
  const discardSuggestion = { type: "discardGenerated" } as const;
  const describeLayer = "workflows-describe-draft";
  const generatedLayer = "workflows-generated-draft";
  const draftingLayer = "workflows-drafting";
  const mayOfferPrompt = editable && !blocked && !state.review.showing;
  const thinPrompt = mayOfferPrompt && model?.describing && model.generation.status !== "Loading" && model.drafted.length === 0;
  const drafting = model?.describing && model.generation.status === "Loading";
  const thinDrafting = mayOfferPrompt && drafting;
  const suggestion = model !== undefined && model.drafted.length > 0;
  const thinGenerated = mayOfferPrompt && suggestion && model.describing && model.generation.status === "Loaded"
    && draft.generated?.ticket === model.generation.ticket && draft.owner === state.owner;
  const offersDiscard = thinGenerated && model.baseline === state.draft.edits && generate.can(discardSuggestion);
  const reviewedSuggestion = standalone && thinGenerated ? generatedDraftReview(state, model, draft) : undefined;
  const draftRevision = draftStamp(state);
  const thinSchedule = mayOfferPrompt && state.schedules;
  const readBuilder = () => runtime.runSync(Effect.flatMap(BuilderMachine, (machine) => machine.get()));
  const readGeneration = () => runtime.runSync(Effect.flatMap(GenerateMachine, (machine) => machine.get()));
  const bindings = useAuthoringScreenBindings({
    runtime, state, draft, draftWords, draftRevision, mayOfferPrompt, thinSchedule,
    reviewedSuggestion, readBuilder, readGeneration, tell,
  });
  const { builderRef, stepsRef, promptRef, promptInputRef, bindUseDraft, bindReview, stepScreen, bindPreset, bindName, bindTime } = bindings;
  const bindDestination = (element: HTMLButtonElement | null, layer: typeof describeLayer | typeof builderLayer) => element === null ? undefined
    : suiteScreenDestination(element, () => {
      const currentBuilder = builderRef.current;
      if (!currentBuilder || currentBuilder.getAttribute("data-alpha-draft-revision") !== draftRevision) return undefined;
      return (anchor) => builderRef.current === currentBuilder && currentBuilder.getAttribute("data-alpha-draft-revision") === draftRevision
        && (layer === describeLayer ? anchor === promptRef.current : anchor.contains(currentBuilder));
    });
  // spec/app/workflows/builder.md, "A timed draft needs a current offer or an explicit switch to Manual before a new save"
  const manualFallback = { type: "setPreset", preset: "Manual" } as const;
  const review = { type: "reviewSave", unfinished } as const;
  const clock = `${String(state.when.hour).padStart(2, "0")}:${String(state.when.minute).padStart(2, "0")}`;
  const options = draft.catalog ? available(draft.catalog, draft.device)
    .filter((one) => state.steps.length > 0 || one === "supplied_text" || one === "selected_notes" || one === "selected_reminders" || one === "calendar_range") : [];
  const choices = state.choices.status === "Loaded" ? draft.choices : undefined;
  const listSources = (op: "SelectedNotes" | "CalendarRange") => {
    const ask = { type: "askCalendarAccess" } as const;
    if (op === "CalendarRange" && builder.can(ask)) tell(ask);
    else tell({ type: "listChoices", op });
  };
  const canRename = builder.can({ type: "rename", chars: draft.name.length });
  // spec/app/workflows/schedule.md, "Story: Say when it runs"
  const canEditTime = builder.can({ type: "setTime", hour: state.when.hour, minute: state.when.minute });
  const capturePromptPress = (button: HTMLButtonElement, action: PromptAction): PromptPress | undefined => {
    const discarding = action.type === "discardGenerated";
    if (model === undefined || !(discarding ? offersDiscard : thinDrafting)) return undefined;
    const editor = builderRef.current;
    const sheet = promptRef.current;
    const input = promptInputRef.current;
    const steps = sheet?.querySelector("[data-alpha-generated-steps]");
    if (!editor || !sheet?.contains(button) || !input || !sheet.contains(input) || (discarding && !steps)) return undefined;
    const supplied = input.value;
    const sameDraft = () => {
      const current = readBuilder();
      return editor.isConnected && builderRef.current === editor && draftWords.snapshot() === draft
        && draftStamp(current) === draftRevision && unlocked(current) && !current.review.showing;
    };
    const samePrompt = () => promptRef.current === sheet && promptInputRef.current === input && sheet.contains(input) && input.value === supplied;
    const sameRequest = (current: Generate) => current.generation.ticket === model.generation.ticket && current.baseline === model.baseline;
    const current = (source: Generate) => source.describing && sameRequest(source) && sameDraft() && samePrompt() && sheet.contains(button)
      && (discarding ? source.generation.status === "Loaded" && source.ending === "Drafted" && source.drafted.length === model.drafted.length
        && steps?.isConnected === true : source.generation.status === "Loading");
    if (!current(readGeneration())) return undefined;
    const confirmed = () => {
      const after = readGeneration();
      return sameDraft() && sameRequest(after) && after.drafted.length === 0 && (discarding
        ? after.describing && after.ending === "Discarded" && after.generation.status === "Loaded" && samePrompt() && steps?.isConnected === false
        : !after.describing && after.ending === "Cancelled" && after.generation.status === "Failed" && !sheet.isConnected);
    };
    return { button, action, editor, sheet, current, confirmed };
  };
  const pressPrompt = (action: PromptAction, button?: HTMLButtonElement) => {
    const offered = pendingPromptPressRef.current;
    pendingPromptPressRef.current = null;
    const requiresReceipt = button?.hasAttribute("data-screen-press-receipt") === true;
    const press = offered?.button === button && offered?.action.type === action.type ? offered
      : button && requiresReceipt ? capturePromptPress(button, action) : undefined;
    if ((requiresReceipt && !press) || !generate.can(action)) return;
    const answer = runtime.runPromiseExit(Effect.flatMap(GenerateMachine, (machine) => machine.send(action, press?.current)));
    if (button && press) reportScreenPress(button, answer.then((exit) => Exit.isSuccess(exit) ? press.confirmed : false));
  };
  const bindPromptPress = (button: HTMLButtonElement | null, action: PromptAction) => {
    if (!button || model === undefined) return;
    return suiteScreenDestination(button, () => {
      const press = capturePromptPress(button, action);
      if (!press) return undefined;
      pendingPromptPressRef.current = press;
      return (anchor) => press.confirmed() && (action.type === "discardGenerated" ? anchor === press.sheet : anchor.contains(press.editor));
    }, `${draftRevision}/${model.generation.ticket}/${model.baseline}`, "local-draft");
  };
  const mayReview = mayOfferPrompt && !state.save.offered && builder.can(review);
  const canGenerateNow = !blocked && generate.can({ type: "generate", chars: prompt.trim().length, supported: true, edits: state.draft.edits });
  const canUseGenerated = !blocked && model !== undefined && generate.can({ type: "useGenerated", edits: state.draft.edits })
    && builder.can({ type: "useGenerated", steps: model.drafted, baseline: model.baseline });
  return (
    <section ref={builderRef} data-alpha-draft-revision={mayOfferPrompt ? draftRevision : undefined}
      data-alpha-suite-layer={state.workflow > 0 && mayOfferPrompt ? builderLayer : undefined} className="flex flex-col gap-4">
      {draft.editProblem === "changed" ? <Alert variant="warn" role="status">This workflow changed. Your draft is still on this phone.</Alert>
        : state.offer.status === "Failed" ? <Alert variant="warn" role="status">Options unavailable</Alert>
          : state.workflow > 0 && blocked && <Alert role="status">This workflow can’t be saved right now.</Alert>}
      {state.save.attempt.outcome === "Confirmed" && state.steps.length === 0 && state.name === 0 && <Alert role="status">Saved</Alert>}
      {state.draft.sync === "Conflicted" && (
        <Alert variant="warn" role="status">
          Draft changed elsewhere
          <div className="mt-2 flex flex-wrap gap-2">
            {builder.can({ type: "keepMine" }) && <Button size="sm" variant="secondary" onClick={() => void runtime.runPromiseExit(resolveDraft("keepMine"))}>Keep mine</Button>}
            {builder.can({ type: "takeSaved", steps: [], name: state.name, when: state.when }) && <Button size="sm" variant="secondary" onClick={() => void runtime.runPromiseExit(resolveDraft("takeSaved"))}>Take saved</Button>}
          </div>
        </Alert>
      )}
      <fieldset disabled={blocked} className="flex min-w-0 flex-col gap-4">
        <label className="grid gap-1 text-sm">Name
          <Input ref={bindName} data-alpha-workflow-name="" data-alpha-suite-control="" data-screen-value-withheld={draft.target ? "" : undefined}
            disabled={!canRename} value={draft.name} maxLength={maxName} onChange={(event) => bindings.typeName(event.currentTarget.value)} />
        </label>
        <ol ref={stepsRef} aria-label="Workflow steps" className="divide-y divide-border">
          {draft.steps.map((step) => <li key={step.id} className="py-2">{titles[step.operation]}</li>)}
        </ol>
        {editable && <StepInput key={draft.stepEditor} standalone={standalone} options={options} prior={state.steps} zone={draft.zone} runDay={state.catalog.runDay} list={listSources} screen={stepScreen}
          notes={choices?.tag === "SelectedNotes" ? choices.rows : undefined}
          calendars={choices?.tag === "CalendarRange" ? choices.rows : undefined}
          calendarAccess={state.access.grant === "Granted" || state.access.grant === "Limited"}
          openSettings={builder.can({ type: "openSettings" }) ? () => tell({ type: "openSettings" }) : undefined}
          loading={state.choices.status === "Loading"} failed={state.choices.status === "Failed"}
          onAdd={(operation, source, text, suffix, selected, days) => runtime.runPromise(appendDraft(operation, source, text, suffix, selected, days)).catch(() => false)} />}
        <div className="flex flex-wrap gap-2">
          {builder.can({ type: "removeStep" }) && <Button variant="ghost" onClick={() => void runtime.runPromiseExit(removeDraftStep())}>Remove last step</Button>}
          {generate.can(describe) && <Button variant="secondary" data-alpha-suite-control={mayOfferPrompt ? describeLayer : undefined}
            ref={mayOfferPrompt ? (element) => bindDestination(element, describeLayer) : undefined}
            onClick={() => void generate.send(describe)}><Sparkles aria-hidden />Describe to Alpha</Button>}
        </div>
        {!state.schedules && builder.can(manualFallback) && (
          <Alert variant="warn" role="status">
            Scheduling is unavailable. Switch to Manual to save this draft.
            <Button size="sm" variant="secondary" data-screen-observe-only="" onClick={() => tell(manualFallback)}>Manual</Button>
          </Alert>
        )}
        {state.schedules && <fieldset className="flex flex-col gap-2">
          <legend className="mb-2 text-sm text-muted-foreground">When</legend>
          <div className="flex flex-wrap gap-2">
            {presets.map(({ key, label }) => {
              // spec/app/workflows/builder.md, "Story: Choose when a workflow runs"
              const event = { type: "setPreset", preset: key } as const;
              const offersPreset = thinSchedule && builder.can(event);
              return <Button key={key} size="sm" variant={state.when.preset === key ? "primary" : "secondary"} aria-pressed={state.when.preset === key}
                data-alpha-suite-control={offersPreset ? builderLayer : undefined} ref={offersPreset ? (button) => bindPreset(button, key) : undefined}
                disabled={state.when.preset !== key && !builder.can(event)} onClick={() => tell(event)}>{label}</Button>;
            })}
          </div>
          {state.when.preset === "Custom" && <div className="flex flex-wrap gap-1">
            {weekdayNames.map((day, index) => {
              const toggleDay = { type: "toggleDay", day: index } as const;
              return <Button key={day} size="sm" variant={state.when.days.includes(index) ? "primary" : "secondary"}
                aria-label={day} aria-pressed={state.when.days.includes(index)} disabled={!builder.can(toggleDay)}
                data-alpha-suite-control={thinSchedule ? "" : undefined}
                onClick={() => tell(toggleDay)}>{day.slice(0, 3)}</Button>;
            })}
          </div>}
          {state.when.preset !== "Manual" && <label className="grid gap-1 text-sm">
            <span data-screen-withheld={thinSchedule ? "" : undefined}>Time in {draft.zone}</span>
            <Input ref={thinSchedule ? bindTime : undefined} type="time" value={clock} disabled={!canEditTime}
              aria-label={thinSchedule ? "Time" : undefined} data-alpha-suite-control={thinSchedule ? "" : undefined}
              data-screen-value-withheld={thinSchedule ? "" : undefined} onChange={(event) => {
              const edit = workflowTimeEdit(event.currentTarget.value);
              if (edit) tell(edit);
            }} />
          </label>}
        </fieldset>}
      </fieldset>
      <div className="flex flex-wrap gap-2">
        {builder.can(review) && <Button data-alpha-suite-control={mayReview ? saveReviewLayer : undefined}
          data-story='spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"' data-quint="reviewSave"
          ref={mayReview ? bindReview : undefined} onClick={() => tell(review)}>Review workflow</Button>}
        {(state.workflow === 0 || draft.target) && builder.can({ type: "discard" }) && <Button variant="ghost"
          data-screen-observe-only={state.discarding ? "" : undefined} onClick={() => void runtime.runPromiseExit(discardDraft())}>
          {state.discarding ? "Confirm discard" : "Discard draft"}
        </Button>}
        {state.unwritable && builder.can({ type: "keepDraft" }) && (draft.unreadable === undefined
          ? <Button variant="secondary" onClick={() => tell({ type: "keepDraft" })}>Retry keeping draft</Button>
          : <Alert variant="warn" role="status" data-screen-withheld="">
              The stored draft is unreadable. Your edits are only in memory. Back up the original on this phone before keeping them.
              <Button variant="secondary" data-screen-observe-only="" onClick={() => tell({ type: "keepDraft" })}>Back up and keep draft</Button>
            </Alert>)}
      </div>
      <SaveStatus state={state} draft={draft} builder={builder} tell={tell} unfinished={unfinished} bindings={bindings} />
      <Sheet open={model?.describing ?? false} onOpenChange={(open) => { if (!open) pressPrompt(closePrompt); }}>
        <SheetContent ref={promptRef} title="Describe a workflow" withAskAlpha={mayOfferPrompt}
          data-alpha-suite-layer={thinGenerated ? generatedLayer : thinDrafting ? draftingLayer : thinPrompt ? describeLayer : undefined}
          data-alpha-suite-describe={thinGenerated || thinDrafting ? "" : undefined}
          data-screen-withheld={(suggestion && !thinGenerated) || (drafting && !thinDrafting) ? "" : undefined} actions={suggestion ? (
          <>
            <Button variant="secondary" disabled={!generate.can(discardSuggestion)}
              data-alpha-suite-control={thinGenerated ? offersDiscard ? describeLayer : "" : undefined}
              data-consequence={offersDiscard ? "none" : undefined}
              data-screen-observe-only={offersDiscard ? undefined : ""} data-screen-press-receipt={offersDiscard ? "" : undefined}
              ref={offersDiscard ? (button) => bindPromptPress(button, discardSuggestion) : undefined}
              onClick={(event) => pressPrompt(discardSuggestion, event.currentTarget)}>Discard</Button>
            <Button data-screen-withheld={reviewedSuggestion === undefined ? "" : undefined} data-screen-observe-only=""
              data-consequence={reviewedSuggestion === undefined ? undefined : "destructive"}
              data-alpha-suite-control={reviewedSuggestion === undefined ? undefined : ""} ref={bindUseDraft}
              disabled={!canUseGenerated} onClick={() => void runtime.runPromiseExit(adoptGeneratedDraft())}>Use draft</Button>
          </>
        ) : (
          <>
            {(thinPrompt || drafting || blocked) && (
              <Button variant="secondary" data-alpha-suite-control={thinPrompt || thinDrafting ? builderLayer : undefined}
                data-screen-press-receipt={thinDrafting ? "" : undefined}
                ref={(button) => drafting ? bindPromptPress(button, closePrompt) : bindDestination(button, builderLayer)}
                onClick={(event) => pressPrompt(closePrompt, event.currentTarget)}>Cancel</Button>
            )}
            <Button data-screen-withheld={drafting ? "" : undefined} disabled={!canGenerateNow || prompt.trim() === "" || drafting}
              onClick={() => void runtime.runPromiseExit(describeDraft(prompt))}>Draft workflow</Button>
          </>
        )}>
          <div className="flex flex-col gap-3 py-2" data-screen-withheld={suggestion || drafting ? "" : undefined}>
            <label className="grid gap-1 text-sm">What should it do?
              <Textarea disabled={blocked} ref={promptInputRef} data-alpha-suite-control={thinPrompt ? "" : undefined} data-screen-value-withheld=""
                value={prompt} maxLength={maxDescription} onChange={(event) => setPrompt(event.currentTarget.value)} />
            </label>
            {drafting && <Spinner aria-label="Drafting workflow" />}
            {model?.generation.status === "Failed" && model.ending !== "Cancelled" && <Alert variant="warn" role="status">Couldn’t draft</Alert>}
            {suggestion ? <ol className="list-inside list-decimal" data-alpha-generated-steps="">
              {draft.generated?.spec.steps.map((step) => <li key={step.id}>{titles[step.operation]}</li>)}
            </ol> : null}
          </div>
        </SheetContent>
      </Sheet>
    </section>
  );
}
