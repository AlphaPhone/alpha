// spec/app/workflows/builder.md, "Story: Write a workflow step by step"; spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"; spec/app/workflows/generate.md, "Story: Have the agent draft a workflow"
import { Alert, Button, Checkbox, ConfirmDialog, Input, Select, SelectContent, SelectItem, SelectTrigger, Sheet, SheetClose, SheetContent, Spinner, Textarea, WorkflowChoice } from "@repo/ui";
import { ListChecks, Plus, Sparkles } from "lucide-react";
import { useRef, useState, useSyncExternalStore } from "react";
import type { Machine as BuilderMachine } from "../../gen/app__workflows__builder.effect.vibe";
import { useMachine as useBuilder } from "../../gen/app__workflows__builder.react.ts";
import { type Event, maxName, unlocked } from "../../gen/app__workflows__builder.ts";
import type { Machine as GenerateMachine } from "../../gen/app__workflows__generate.effect.vibe";
import { useMachine as useGenerate } from "../../gen/app__workflows__generate.react.ts";
import { maxDescription } from "../../gen/app__workflows__generate.ts";
import type { Machine as RunsMachine } from "../../gen/app__workflows__runs.effect.vibe";
import { useMachine as useRuns } from "../../gen/app__workflows__runs.react.ts";
import { running as isRunActive } from "../../gen/app__workflows__runs.ts";
import type { Preset } from "../../gen/app__workflows__schedule.ts";
import { thinScreenConfirmation, thinScreenDestination } from "../assistant/thin-web-screen.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { type DraftOperation, DraftWords, appendDraft, available, describeDraft, discardDraft, keepMyDraft, removeDraftStep, renameDraft, takeSavedDraft, adoptGeneratedDraft } from "./authoring.vibe";

interface AuthoringProps extends Pick<Shown<Resident | BuilderMachine | GenerateMachine | RunsMachine | DraftWords>, "runtime"> {
  readonly owner: number;
  /** Whether Add to Workflows shows its further choices, where a workflow of steps is one. */
  readonly offered?: boolean;
}

const titles: Readonly<Record<string, string>> = {
  supplied_text: "Supplied text", selected_notes: "Selected notes", selected_reminders: "Reminders", calendar_range: "Calendar",
  contains: "Check for text", compose_draft: "Compose text", model_draft: "Draft with Alpha", save_note: "Save a note",
  app_notification: "Notify me", read_aloud: "Read aloud",
};
const presets: readonly { key: Preset; label: string }[] = [
  { key: "Manual", label: "Manual" }, { key: "Daily", label: "Every day" }, { key: "Weekdays", label: "Weekdays" },
  { key: "Weekends", label: "Weekends" }, { key: "Custom", label: "Custom" },
];
const weekdays = ["Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday"];

function StepInput({ options, prior, notes, calendars, list, calendarAccess, openSettings, loading, failed, zone, runDay, onAdd }: {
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
}) {
  const [operation, setOperation] = useState<DraftOperation>("supplied_text");
  const [source, setSource] = useState(0);
  const [text, setText] = useState("");
  const [suffix, setSuffix] = useState("");
  const [choices, setChoices] = useState<readonly string[]>([]);
  const [rejected, setRejected] = useState(false);
  const [relative, setRelative] = useState(false);
  const [days, setDays] = useState("1");
  const selected = options.find((item) => item === operation) ?? options[0];
  if (selected === undefined) return null;
  const from = prior.find((step) => step.id === source) ?? prior.at(-1);
  const first = selected === "supplied_text" || selected === "selected_notes" || selected === "selected_reminders" || selected === "calendar_range";
  const asksForNoText = selected === "selected_reminders" || selected === "read_aloud";
  const resources = selected === "selected_notes" || selected === "calendar_range";
  const calendar = selected === "calendar_range";
  const rows = calendar ? calendars : notes;
  const useRunDay = calendar && runDay && relative;
  const dayCount = /^[1-7]$/.test(days) ? Number(days) : undefined;
  const missing = resources ? choices.length === 0 || (calendar && (useRunDay ? dayCount === undefined : !text || !suffix || suffix <= text))
    : !asksForNoText && text.trim() === "" && selected !== "compose_draft";
  const submit = async () => {
    const added = await onAdd(selected, first ? 0 : from?.id ?? 0, text, suffix, choices, useRunDay ? dayCount : undefined);
    setRejected(!added);
    if (added) {
      setText("");
      setSuffix("");
      setChoices([]);
    }
    return added;
  };
  const suppliedText = selected === "supplied_text";
  return (
    <form className="flex flex-col gap-3" onSubmit={(event) => {
      event.preventDefault();
      void submit();
    }}>
      <label className="grid gap-1 text-sm">Step
        <Select value={selected} onValueChange={(value) => {
          const chosen = options.find((item) => item === value);
          if (chosen === undefined || chosen === selected) return;
          setOperation(chosen);
          setRejected(false);
          setText("");
          setSuffix("");
          setChoices([]);
        }}>
          <SelectTrigger aria-label="Step" />
          <SelectContent>{options.map((item) => <SelectItem key={item} value={item}>{titles[item]}</SelectItem>)}</SelectContent>
        </Select>
      </label>
      {!first && <label className="grid gap-1 text-sm">Input from
        <Select value={String(from?.id ?? "")} onValueChange={(id) => setSource(Number(id))}>
          <SelectTrigger aria-label="Input from" />
          <SelectContent>{prior.map((step, index) => <SelectItem key={step.id} value={String(step.id)}>Step {index + 1}</SelectItem>)}</SelectContent>
        </Select>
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
                    onCheckedChange={(checked) => setChoices(checked === true ? [...choices, id] : choices.filter((one) => one !== id))}
                  />
                  {labelText}
                </label>
              );
            })}
          </div>}
          {calendar && rows && (
            <div className="grid grid-cols-2 gap-2">
              {runDay && <label className="col-span-2 grid gap-1 text-sm">Date range
                <Select value={useRunDay ? "relative" : "fixed"} onValueChange={(value) => setRelative(value === "relative")}>
                  <SelectTrigger aria-label="Date range" />
                  <SelectContent><SelectItem value="fixed">Fixed dates</SelectItem><SelectItem value="relative">From the run day</SelectItem></SelectContent>
                </Select>
              </label>}
              {useRunDay ? <label className="col-span-2 grid gap-1 text-sm">Days
                <Input type="number" min={1} max={7} step={1} value={days} onChange={(event) => setDays(event.currentTarget.value)} />
              </label> : <>
                <label className="grid gap-1 text-sm">From<Input type="date" value={text} onChange={(event) => setText(event.currentTarget.value)} /></label>
                <label className="grid gap-1 text-sm">Until<Input type="date" value={suffix} onChange={(event) => setSuffix(event.currentTarget.value)} /></label>
              </>}
              <p className="col-span-2 text-caption text-muted-foreground">Max 7 days · {zone}</p>
            </div>
          )}
        </fieldset>
      ) : asksForNoText ? (selected === "selected_reminders" && <p className="text-caption text-muted-foreground">Due &amp; completed today · up to 50</p>)
        : <label className="grid gap-1 text-sm">{selected === "compose_draft" ? "Prefix" : selected === "model_draft" ? "Instructions" : selected === "save_note" ? "Note title" : selected === "app_notification" ? "Notification title" : "Text"}
          <Textarea data-alpha-thin-control={suppliedText ? "" : undefined} value={text} maxLength={selected === "save_note" ? 256 : selected === "app_notification" ? 120 : 4000} onChange={(event) => setText(event.currentTarget.value)} />
        </label>}
      {selected === "compose_draft" && <label className="grid gap-1 text-sm">Suffix
        <Input value={suffix} maxLength={Math.max(0, 4000 - text.length)} onChange={(event) => setSuffix(event.currentTarget.value)} />
      </label>}
      {rejected && <Alert variant="warn" role="status">{calendar
        ? "Pick calendars · max 7 days"
        : "Invalid step inputs"}</Alert>}
      <Button type="submit" variant="secondary" disabled={missing || (!first && from === undefined)}
        data-alpha-thin-control={suppliedText ? "" : undefined}
        ref={suppliedText ? (element) => element ? thinScreenConfirmation(element, JSON.stringify([prior.length, text]), async (press) => {
          let added: Promise<boolean> | undefined;
          return press(() => { added = submit(); }) && (await added) === true;
        }) : undefined : undefined}>
        <Plus aria-hidden />Add step
      </Button>
    </form>
  );
}

/** Create a typed workflow, set when it runs, and review exactly what the agent will save. */
export function Authoring({ runtime, owner, offered = true }: AuthoringProps) {
  const builder = useBuilder(runtime);
  const generate = useGenerate(runtime);
  const runs = useRuns(runtime);
  const draftWords = runtime.runSync(DraftWords);
  const draft = useSyncExternalStore(draftWords.subscribe, draftWords.snapshot, draftWords.snapshot);
  const [prompt, setPrompt] = useState("");
  const builderRef = useRef<HTMLElement>(null);
  const promptRef = useRef<HTMLDivElement>(null);
  const state = builder.state;
  const model = generate.state;
  if (!state || state.owner !== owner) return <Spinner aria-label="Opening Workflows" />;
  const activeRun = runs.state !== undefined && state.workflow > 0 && runs.state.workflow === state.workflow && isRunActive(runs.state);
  const draftIncomplete = draft.name.trim() === "" || draft.steps.length === 0 || state.draft.sync !== "Kept";
  const unfinished = activeRun || draftIncomplete;
  const open = { type: "openBuilder", workflow: 0, version: 0, unfinished: activeRun } as const;
  const tell = (event: Event) => { if (builder.can(event)) void builder.send(event); };
  if (!state.open) return offered && builder.can(open) ? <WorkflowChoice label="Steps" data-alpha-thin-control="workflows-step-draft" icon={<ListChecks />} onClick={() => tell(open)} /> : null;
  const editable = unlocked(state);
  const describe = { type: "describe", unlocked: editable, generates: state.generates } as const;
  const closePrompt = { type: "cancelGeneration" } as const;
  const describeLayer = "workflows-describe-draft";
  const builderLayer = "workflows-step-draft";
  const mayOfferPrompt = editable && !activeRun && !state.review.showing;
  const thinPrompt = mayOfferPrompt && model?.describing && model.generation.status !== "Loading" && model.drafted.length === 0;
  const draftRevision = JSON.stringify([state.owner, state.workflow, state.version, state.offer.ticket, state.draft.base, state.draft.edits]);
  const bindDestination = (element: HTMLButtonElement | null, layer: typeof describeLayer | typeof builderLayer) => element === null ? undefined
    : thinScreenDestination(element, () => {
      const currentBuilder = builderRef.current;
      if (!currentBuilder || currentBuilder.getAttribute("data-alpha-draft-revision") !== draftRevision) return undefined;
      return (anchor) => builderRef.current === currentBuilder && currentBuilder.getAttribute("data-alpha-draft-revision") === draftRevision
        && (layer === describeLayer ? anchor === promptRef.current : anchor.contains(currentBuilder));
    });
  const review = { type: "reviewSave", unfinished } as const;
  const confirm: Event = state.save.offered ? { type: "confirmResend" } : { type: "confirmSave", unfinished };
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
  const canSetTime = builder.can({ type: "setTime", hour: state.when.hour, minute: state.when.minute });
  const canGenerateNow = generate.can({ type: "generate", chars: prompt.trim().length, supported: true, edits: state.draft.edits });
  const canUseGenerated = model !== undefined && generate.can({ type: "useGenerated", edits: state.draft.edits })
    && builder.can({ type: "useGenerated", steps: model.drafted, baseline: model.baseline });
  return (
    <section ref={builderRef} data-alpha-draft-revision={mayOfferPrompt ? draftRevision : undefined} className="flex flex-col gap-4">
      {state.offer.status === "Loading" && <Spinner aria-label="Reading available steps" />}
      {state.offer.status === "Failed" && <Alert variant="warn" role="status">Options unavailable</Alert>}
      {state.save.attempt.outcome === "Confirmed" && state.steps.length === 0 && state.name === 0 && <Alert role="status">Saved</Alert>}
      {state.draft.sync === "Conflicted" && (
        <Alert variant="warn" role="status">
          Draft changed elsewhere
          <div className="mt-2 flex flex-wrap gap-2">
            {builder.can({ type: "keepMine" }) && <Button size="sm" variant="secondary" onClick={() => void runtime.runPromiseExit(keepMyDraft())}>Keep mine</Button>}
            {builder.can({ type: "takeSaved", steps: [] }) && <Button size="sm" variant="secondary" onClick={() => void runtime.runPromiseExit(takeSavedDraft())}>Take saved</Button>}
          </div>
        </Alert>
      )}
      <label className="grid gap-1 text-sm">Name
        <Input data-alpha-thin-control="" disabled={!canRename} value={draft.name} maxLength={maxName} onChange={(event) => void runtime.runPromiseExit(renameDraft(event.currentTarget.value))} />
      </label>
      <ol aria-label="Workflow steps" className="divide-y divide-border">
        {draft.steps.map((step) => <li key={step.id} className="py-2">{titles[step.operation]}</li>)}
      </ol>
      {editable && <StepInput options={options} prior={state.steps} zone={draft.zone} runDay={state.catalog.runDay} list={listSources}
        notes={choices?.tag === "SelectedNotes" ? choices.rows : undefined}
        calendars={choices?.tag === "CalendarRange" ? choices.rows : undefined}
        calendarAccess={state.access.grant === "Granted" || state.access.grant === "Limited"}
        openSettings={builder.can({ type: "openSettings" }) ? () => tell({ type: "openSettings" }) : undefined}
        loading={state.choices.status === "Loading"} failed={state.choices.status === "Failed"}
        onAdd={(operation, source, text, suffix, selected, days) => runtime.runPromise(appendDraft(operation, source, text, suffix, selected, days)).catch(() => false)} />}
      <div className="flex flex-wrap gap-2">
        {builder.can({ type: "removeStep" }) && <Button variant="ghost" onClick={() => void runtime.runPromiseExit(removeDraftStep())}>Remove last step</Button>}
        {generate.can(describe) && <Button variant="secondary" data-alpha-thin-control={mayOfferPrompt ? describeLayer : undefined}
          ref={mayOfferPrompt ? (element) => bindDestination(element, describeLayer) : undefined}
          onClick={() => void generate.send(describe)}><Sparkles aria-hidden />Describe to Alpha</Button>}
      </div>
      {state.schedules && <fieldset className="flex flex-col gap-2">
        <legend className="mb-2 text-sm text-muted-foreground">When</legend>
        <div className="flex flex-wrap gap-2">
          {presets.map(({ key, label }) => {
            const event = { type: "setPreset", preset: key } as const;
            return <Button key={key} size="sm" variant={state.when.preset === key ? "primary" : "secondary"} aria-pressed={state.when.preset === key}
              disabled={state.when.preset !== key && !builder.can(event)} onClick={() => tell(event)}>{label}</Button>;
          })}
        </div>
        {state.when.preset === "Custom" && <div className="flex flex-wrap gap-1">
          {weekdays.map((day, index) => {
            const toggleDay = { type: "toggleDay", day: index } as const;
            return <Button key={day} size="sm" variant={state.when.days.includes(index) ? "primary" : "secondary"}
              aria-label={day} aria-pressed={state.when.days.includes(index)} disabled={!builder.can(toggleDay)}
              onClick={() => tell(toggleDay)}>{day.slice(0, 3)}</Button>;
          })}
        </div>}
        {state.when.preset !== "Manual" && <label className="grid gap-1 text-sm">Time in {draft.zone}
          <Input type="time" value={clock} disabled={!canSetTime} onChange={(event) => {
            const [hour, minute] = event.currentTarget.value.split(":").map(Number);
            if (hour !== undefined && minute !== undefined) tell({ type: "setTime", hour, minute });
          }} />
        </label>}
      </fieldset>}
      <div className="flex flex-wrap gap-2">
        {builder.can(review) && <Button onClick={() => tell(review)}>Review workflow</Button>}
        {builder.can({ type: "discard" }) && <Button variant="ghost" onClick={() => void runtime.runPromiseExit(discardDraft())}>
          {state.discarding ? "Confirm discard" : "Discard draft"}
        </Button>}
        {state.unwritable && builder.can({ type: "keepDraft" }) && <Button variant="secondary" onClick={() => tell({ type: "keepDraft" })}>Retry keeping draft</Button>}
      </div>
      {state.save.live && <Spinner aria-label="Saving workflow" />}
      {builder.can({ type: "checkSave" }) && <Alert variant="warn" role="status">
        Save unconfirmed
        <Button variant="secondary" onClick={() => tell({ type: "checkSave" })}>Check save</Button>
      </Alert>}
      {(builder.can({ type: "reviewResend" }) || builder.can({ type: "letGo" })) && (
        <div className="flex flex-wrap gap-2">
          {builder.can({ type: "reviewResend" }) && <Button variant="secondary" onClick={() => tell({ type: "reviewResend" })}>Review the same save</Button>}
          {builder.can({ type: "letGo" }) && <Button variant="secondary" onClick={() => tell({ type: "letGo" })}>Allow a different save</Button>}
        </div>
      )}
      {state.save.attempt.outcome === "Refused" && !state.save.offered && <Alert variant="warn" role="status">Not saved</Alert>}
      <ConfirmDialog screen="withheld" open={state.review.showing} title={`Save “${draft.name.trim()}”?`}
        confirmLabel={state.save.offered ? "Send again" : "Save workflow"} onConfirm={() => tell(confirm)} onCancel={() => tell({ type: "cancelSave" })}>
        {state.when.preset === "Manual" ? "Runs only when you start it." : `${clock} · ${draft.zone}.`} It starts turned off.
      </ConfirmDialog>
      <Sheet open={model?.describing ?? false} onOpenChange={(open) => { if (!open && generate.can(closePrompt)) void generate.send(closePrompt); }}>
        <SheetContent ref={promptRef} title="Describe a workflow" data-alpha-thin-layer={thinPrompt ? describeLayer : undefined}
          data-screen-withheld={model?.drafted.length ? "" : undefined} actions={model?.drafted.length ? (
          <>
            <Button variant="secondary" disabled={!generate.can({ type: "discardGenerated" })}
              onClick={() => { if (generate.can({ type: "discardGenerated" })) void generate.send({ type: "discardGenerated" }); }}>Discard</Button>
            <Button disabled={!canUseGenerated} onClick={() => void runtime.runPromiseExit(adoptGeneratedDraft())}>Use draft</Button>
          </>
        ) : (
          <>
            {thinPrompt && <SheetClose asChild>
              <Button variant="secondary" data-alpha-thin-control={builderLayer}
                ref={(element) => bindDestination(element, builderLayer)}>Cancel</Button>
            </SheetClose>}
            <Button disabled={!canGenerateNow || prompt.trim() === "" || model?.generation.status === "Loading"} onClick={() => void runtime.runPromiseExit(describeDraft(prompt))}>Draft workflow</Button>
          </>
        )}>
          <div className="flex flex-col gap-3 py-2">
            <label className="grid gap-1 text-sm">What should it do?
              <Textarea data-alpha-thin-control={thinPrompt ? "" : undefined} data-screen-value-withheld=""
                value={prompt} maxLength={maxDescription} onChange={(event) => setPrompt(event.currentTarget.value)} />
            </label>
            {model?.generation.status === "Loading" && <Spinner aria-label="Drafting workflow" />}
            {model?.generation.status === "Failed" && <Alert variant="warn" role="status">Couldn’t draft</Alert>}
            {model?.drafted.length ? <ol className="list-inside list-decimal">
              {draft.generated?.steps.map((step) => <li key={step.id}>{titles[step.operation]}</li>)}
            </ol> : null}
          </div>
        </SheetContent>
      </Sheet>
    </section>
  );
}
