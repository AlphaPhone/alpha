// spec/app/workflows/index.md, "Story: Change a workflow"
import type { RemoteWorkflow } from "@elizaos/plugin-workflow-client";
import { Alert, Button, Input, Spinner, Switch, WorkflowAction, WorkflowActions, cn, focusRing } from "@repo/ui";
import { Effect, Exit } from "effect";
import { Pencil, Trash2 } from "lucide-react";
import { type ReactNode, useState, useSyncExternalStore } from "react";
import { useMachine } from "../../gen/app__workflows.react.ts";
import { type Change, type Event, changeable, maxName } from "../../gen/app__workflows.ts";
import { Machine } from "../../gen/app__workflows.effect.vibe";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { bindScreenControlVisit, bindScreenFill, screenFullyVisible } from "../assistant/screen-dom.ts";
import { suiteScreenDestination, workflowRenameEditedLayer } from "../assistant/suite-web-screen.ts";
import { DefinitionWords, reviewName } from "./lifecycle.vibe";

interface LifecycleProps extends Pick<Shown<Resident | Machine | DefinitionWords>, "runtime"> {
  readonly row: number;
  readonly owner: number;
  readonly title: string;
  readonly unfinished: boolean;
  readonly interrupted: boolean;
}

const labels = { TurnOn: "Turn on", TurnOff: "Turn off", Rename: "Rename", Remove: "Remove", Restore: "Confirm restore" } satisfies Record<Change, string>;

function reviewCopy(change: Change, outcomeUnknown: boolean, name: string) {
  switch (change) {
    case "TurnOn": return "Keep this phone on. Android may delay scheduled runs.";
    case "Rename": return `Rename to “${name}”`;
    case "Remove": return outcomeUnknown
      ? "Last run outcome unknown. Keeps history."
      : "Keeps history; stops future runs.";
    case "Restore": return "Restore paused; review before enabling.";
    case "TurnOff": return "Stops schedule.";
  }
}

function useLifecycle({ runtime, row, owner }: Pick<LifecycleProps, "runtime" | "row" | "owner">) {
  const model = useMachine(runtime);
  const definition = runtime.runSync(DefinitionWords);
  const snapshot = useSyncExternalStore(definition.subscribe, definition.snapshot, definition.snapshot);
  const state = model.state;
  const shown = state !== undefined && state.owner === owner && state.target === row && state.open ? state : undefined;
  const send = (event: Event) => { if (model.can(event)) void model.send(event); };
  return { model, state: shown, send, snapshot };
}

/** The header switch that turns the workflow on or off; turning a schedule on is reviewed first. */
export function LifecyclePower({ runtime, row, owner, title, unfinished, interrupted }: LifecycleProps) {
  const { model, state, send } = useLifecycle({ runtime, row, owner });
  if (state === undefined || state.detail.status !== "Loaded") return null;
  const flip: Event = { type: "flip", wanted: state.active ? "TurnOff" : "TurnOn" };
  const power: Event = state.scheduled && !state.active ? { type: "reviewChange", wanted: "TurnOn", unfinished, interrupted } : flip;
  return <Switch aria-label={`Turn ${title} on or off`} checked={state.active} disabled={state.removed || !model.can(power)}
    className={cn("mr-3 ml-1.5", state.removed && "disabled:opacity-45")} onCheckedChange={() => send(power)} />;
}

/** The review of a change under the workflow's title: what it does, then confirm or cancel. */
export function LifecycleReview({ runtime, row, owner, unfinished }: Pick<LifecycleProps, "runtime" | "row" | "owner" | "unfinished">) {
  const { model, state, send, snapshot } = useLifecycle({ runtime, row, owner });
  if (state === undefined || !state.review.showing) return null;
  const reviewNameText = state.proposed === "Rename" && snapshot.edit?.row === row ? snapshot.edit.name : "";
  const confirmation: Event = state.change.offered ? { type: "confirmResend" } : { type: "confirmChange", unfinished };
  return (
    <div role="group" aria-label="Review workflow change" data-screen-withheld="" className="mt-4.5 rounded-action bg-secondary p-4">
      <p className="text-base leading-chat">
        {state.change.offered
          ? `Resend: ${reviewCopy(state.proposed, state.unknownShown, reviewNameText)}`
          : reviewCopy(state.proposed, state.unknownShown, reviewNameText)}
      </p>
      <div className="mt-3.5 flex flex-wrap gap-2">
        <button type="button" disabled={!model.can(confirmation)} onClick={() => send(confirmation)}
          className={cn(focusRing, "min-h-11 rounded-full bg-primary px-4 py-2.5 font-semibold text-primary-foreground disabled:opacity-50")}>
          {state.change.offered ? "Send again" : labels[state.proposed]}
        </button>
        <button type="button" onClick={() => send({ type: "cancelReview" })}
          className={cn(focusRing, "min-h-11 rounded-full bg-background px-4 py-2.5 font-semibold")}>Cancel</button>
      </div>
    </div>
  );
}

interface LifecycleRowProps extends LifecycleProps {
  /** The standing shown at the start of the row. */
  readonly status: string;
  /** The round run button, beside the actions. */
  readonly run?: ReactNode;
  readonly editSteps?: ReactNode;
  readonly renameTarget?: RemoteWorkflow;
}

const nameLayer = "workflows-rename-draft";

/** The workflow's standing, its run button and its further actions, with the change's progress under them. */
export function Lifecycle({ runtime, row, owner, title, unfinished, interrupted, status, run, editSteps, renameTarget }: LifecycleRowProps) {
  const { model, state, send, snapshot } = useLifecycle({ runtime, row, owner });
  const [draft, setDraft] = useState<{
    readonly name: string;
    readonly visit: typeof snapshot.seen;
    readonly layer: typeof nameLayer | typeof workflowRenameEditedLayer;
  }>();
  if (state === undefined) return null;
  const request = (wanted: Change): Event => ({ type: "reviewChange", wanted, unfinished, interrupted });
  const editable = changeable(state) && !state.removed;
  const rename = editable && draft === undefined;
  const visit = renameTarget && snapshot.seen?.row === row && snapshot.seen.version === state.version
    && snapshot.seen.workflow.id === renameTarget.id && snapshot.seen.workflow.versionId === renameTarget.versionId
    && snapshot.seen.workflow.name === title ? snapshot.seen : undefined;
  const current = () => visit !== undefined && runtime.runSync(DefinitionWords).snapshot().seen === visit
    && runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get())) === state;
  const opensName = visit !== undefined && rename;
  const editsName = visit !== undefined && draft?.visit === visit;
  const bindActions = (button: HTMLButtonElement | null) => {
    if (button) return suiteScreenDestination(button, () => current() ? (menu) => {
      const item = menu.querySelector(`[data-alpha-suite-control="${nameLayer}"]`);
      return current() && button.isConnected && button.getAttribute("aria-controls") === menu.id
        && item !== null && screenFullyVisible(item);
    } : undefined, state);
  };
  const bindChange = (item: HTMLDivElement | null) => {
    if (item) return suiteScreenDestination(item, () => current()
      ? (form) => current() && !item.isConnected && form.querySelector("input")?.value === title
      : undefined, state);
  };
  const bindName = (input: HTMLInputElement | null) => {
    if (!input || !draft) return;
    const release = bindScreenControlVisit(input, draft);
    const clear = bindScreenFill(input, (value) => {
      if (!current() || input.value !== draft.name || !value.trim() || value.length > maxName
        || !value.isWellFormed() || /[\p{Cc}\u2028\u2029]/u.test(value)) return undefined;
      return { apply: () => setDraft({ ...draft, name: value }), confirmed: () => current() && input.value === value };
    });
    return () => { clear(); release(); };
  };
  const bindCancel = (button: HTMLButtonElement | null) => {
    if (!button || !draft) return;
    return suiteScreenDestination(button, () => {
      const pane = button.closest("[data-alpha-workflows-run-pane]");
      if (!current() || !pane || button.form?.querySelector("input")?.value !== draft.name) return undefined;
      return (arrived) => current() && arrived === pane && !button.isConnected;
    }, draft);
  };
  const remove = request("Remove");
  const restore = request("Restore");
  const mayResend = model.can({ type: "reviewResend" }) && (state.changing !== "Rename"
    || (snapshot.edit?.row === row && snapshot.edit.name !== "" && snapshot.edit.record?.unscoped === false));
  return (
    <section aria-label="Workflow controls">
      {state.detail.status === "Failed" && (
        <Alert role="status" variant="warn" className="mt-3.5">Couldn’t load workflow
          {model.can({ type: "readWorkflow" }) && <Button variant="secondary" size="sm" onClick={() => send({ type: "readWorkflow" })}>Retry</Button>}
        </Alert>
      )}
      <div className="mt-3.5 flex items-center gap-2">
        <span role="status" aria-label="Workflow run status" className="min-w-0 flex-1 text-caption leading-chat text-muted-foreground">{status}</span>
        {run}
        {(rename || model.can(remove) || model.can(restore)) && <WorkflowActions label="Workflow actions" align="end" thinLayer="workflows-actions"
          thinTrigger={opensName ? bindActions : undefined}>
          {rename && <WorkflowAction icon={<Pencil aria-hidden />} ref={opensName ? bindChange : undefined}
            data-alpha-suite-control={opensName ? nameLayer : undefined} onSelect={() => setDraft({ name: title, visit, layer: nameLayer })}>Change</WorkflowAction>}
          {model.can(remove) && <WorkflowAction icon={<Trash2 aria-hidden />} data-alpha-suite-control="" onSelect={() => send(remove)}>Remove workflow</WorkflowAction>}
          {model.can(restore) && <WorkflowAction icon={<Trash2 aria-hidden />} onSelect={() => send(restore)}>Restore workflow</WorkflowAction>}
        </WorkflowActions>}
      </div>
      {draft === undefined && editSteps}
      {draft !== undefined && (
        <form className="mt-5 flex flex-col gap-3" data-alpha-suite-layer={editsName ? draft.layer : undefined} onSubmit={(event) => {
          event.preventDefault();
          void runtime.runPromiseExit(reviewName(row, draft.name, unfinished, interrupted)).then((result) => {
            if (Exit.isSuccess(result) && result.value) setDraft((held) => held === draft ? undefined : held);
          });
        }}>
          <Input aria-label="Workflow name" value={draft.name} required maxLength={maxName} placeholder="Workflow name"
            ref={editsName ? bindName : undefined} data-alpha-suite-control={editsName ? "" : undefined}
            data-screen-value-withheld={draft.visit ? "" : undefined}
            onChange={(event) => setDraft({ ...draft, name: event.currentTarget.value, layer: workflowRenameEditedLayer })}
            className="h-auto min-h-12 rounded-none border-0 border-b border-border bg-transparent px-0 py-1.5 text-2xl leading-row font-semibold" />
          <div className="flex gap-2">
            <button type="submit" disabled={!editable || draft.name.trim() === ""}
              className={cn(focusRing, "min-h-11 rounded-full bg-primary px-4.5 font-semibold text-primary-foreground disabled:opacity-50")}>Review</button>
            <button type="button" onClick={() => setDraft(undefined)} ref={editsName ? bindCancel : undefined}
              data-alpha-suite-control={editsName ? "workflows-detail" : undefined}
              className={cn(focusRing, "min-h-11 rounded-full bg-secondary px-4.5 font-semibold")}>Cancel</button>
          </div>
        </form>
      )}
      {state.change.live && <Spinner size="sm" label="Updating workflow" className="mt-3" />}
      {model.can({ type: "checkChange" }) && (
        <Alert role="status" variant="warn" className="mt-3">Change unconfirmed
          <Button variant="secondary" size="sm" onClick={() => send({ type: "checkChange" })}>Check change</Button>
        </Alert>
      )}
      {(mayResend || model.can({ type: "letGo" })) && (
        <div className="mt-3 flex flex-wrap gap-2">
          {mayResend && (
            <Button variant="secondary" onClick={() => send({ type: "reviewResend" })}>Review the same change</Button>
          )}
          {model.can({ type: "letGo" }) && (
            <Button variant="secondary" onClick={() => send({ type: "letGo" })}>Allow a different change</Button>
          )}
        </div>
      )}
      {state.change.attempt.outcome === "Refused" && !state.change.offered && (
        <p role="status" className="mt-3 text-sm text-muted-foreground">Not applied</p>
      )}
    </section>
  );
}
