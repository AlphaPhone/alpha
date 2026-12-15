// spec/app/workflows/sheet.md, "Story: See a workflow's history"; spec/app/workflows/sheet.md, "Story: Read a run's sheet"
import type { RemoteWorkflow, WorkflowRun } from "@elizaos/plugin-workflow-client";
import { Effect, Exit } from "effect";
import { type ReactNode, type RefCallback, use, useCallback, useMemo, useRef, useSyncExternalStore } from "react";
import { Alert, Button, Spinner, cn, focusRing } from "@repo/ui";
import { Check, ChevronRight, CircleAlert, Clock, Minus, Play, Sparkles, Square, Volume2, VolumeX, X } from "lucide-react";
import { type Event, type Sheet, canRefreshRun, maxPage, newerVersion, openRun, readMore, refreshRun } from "../../gen/app__workflows__sheet.ts";
import { useMachine } from "../../gen/app__workflows__sheet.react.ts";
import { Machine } from "../../gen/app__workflows__sheet.effect.vibe";
import { Machine as WorkflowMachine } from "../../gen/app__workflows.effect.vibe";
import { useMachine as useWorkflow } from "../../gen/app__workflows.react.ts";
import { Machine as RunsMachine } from "../../gen/app__workflows__runs.effect.vibe";
import { useMachine as useRuns } from "../../gen/app__workflows__runs.react.ts";
import { Machine as ApprovalsMachine } from "../../gen/app__workflows__approvals.effect.vibe";
import { useMachine as useApprovals } from "../../gen/app__workflows__approvals.react.ts";
import type { ApprovalWords } from "./approvals.vibe";
import { changeable } from "../../gen/app__workflows.ts";
import { type Status, unfinished as runPending } from "../../gen/app__workflows__runs.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { bindScreenControlVisit, claimScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenDestination, thinScreenRowAt } from "../assistant/thin-web-screen.ts";
import { HistoryWordsPort, canSpeak, finishedRunLoaded, statusOf } from "./history.vibe";
import type { WorkflowRow } from "./list.vibe";
import type { DefinitionWords } from "./lifecycle.vibe";
import { Lifecycle, LifecyclePower, LifecycleReview } from "./Lifecycle.tsx";
import { RunButton, RunControls } from "./RunControls.tsx";
import { Approval, WorkflowDeviceApproval } from "./Approval.tsx";

const labels = { NoRun: "", Running: "Running", Done: "Finished", Failed: "Failed", Stopped: "Stopped", Missed: "Missed", Skipped: "Skipped", Interrupted: "Outcome unknown" } satisfies Record<Status, string>;
const waiting = "Waiting for approval";
const statusTone: Record<Status, string> = {
  NoRun: "text-muted-foreground",
  Running: "text-primary",
  Done: "text-ok",
  Failed: "text-destructive",
  Stopped: "text-muted-foreground",
  Missed: "text-warn",
  Skipped: "text-muted-foreground",
  Interrupted: "text-warn",
};
/** A run's status glyph in its small round badge. */
function StatusBadge({ status, waits, className }: { readonly status: Status; readonly waits: boolean; readonly className: string }) {
  const Icon = waits ? Clock : icons[status];
  return <span aria-hidden className={cn("grid shrink-0 place-items-center rounded-full bg-secondary", waits ? "text-warn" : statusTone[status], className)}><Icon /></span>;
}
const icons = { NoRun: Minus, Running: Play, Done: Check, Failed: X, Stopped: Square, Missed: Clock, Skipped: Minus, Interrupted: CircleAlert };
const dates = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
const shownDate = (value: number) => Number.isFinite(value) ? dates.format(value) : "";

const eventLabels = new Map([
  ["RunStarted", "Run started"],
  ["RunFinished", "Run finished"],
  ["RunFailed", "Run failed"],
  ["RunCancelled", "Run cancelled"],
  ["RunContinuedAsNew", "Continued as a new run"],
  ["NodeStarted", "Step started"],
  ["NodeFinished", "Step finished"],
  ["NodeFailed", "Step failed"],
  ["NodeSkipped", "Step skipped"],
  ["NodeRetrying", "Step retried"],
  ["ApprovalRequested", "Approval requested"],
  ["ApprovalGranted", "Approved"],
  ["ApprovalDenied", "Denied"],
  ["TimerCreated", "Timer set"],
  ["TimerFired", "Timer went off"],
  ["TimerCancelled", "Timer cancelled"],
  ["progress", "Progress"],
]);

const reconciliationText = {
  "worker-running": "Checking run status",
  "outcome-unknown": "Outcome unknown",
} satisfies Record<NonNullable<WorkflowRun["reconciliation"]>["state"], string>;

function errorText(run: WorkflowRun): string {
  if (run.reconciliation !== undefined) return reconciliationText[run.reconciliation.state];
  return run.status === "cancelled" ? "Run cancelled" : "Run failed";
}

function RunTime({ at }: { readonly at: string }) {
  const formatted = shownDate(Date.parse(at));
  return formatted ? <time dateTime={at}>{formatted}</time> : null;
}

function RunActivity({ run, status }: { readonly run: WorkflowRun; readonly status: string }) {
  const items = [
    { key: "execution", label: "Execution", value: run.id },
    { key: "version", label: "Version", value: run.versionId },
    { key: "status", label: "Status", value: status },
    ...(run.reconciliation ? [{ key: "reconciliation", label: "Reconciliation", value: reconciliationText[run.reconciliation.state] }] : []),
    ...(run.stoppedAt ? [{ key: "stopped", label: "Stopped", value: <RunTime at={run.stoppedAt} /> }] : []),
    ...run.events.map(({ type, at, node }, index) => ({
      key: `event/${index}/${type}/${at}`,
      label: eventLabels.get(type) ?? "Step update",
      value: <><RunTime at={at} />{node && <span>{node}</span>}</>,
    })),
  ];
  return (
    <details aria-label="Workflow execution details" data-screen-withheld="" className="my-6 text-sm leading-chat wrap-anywhere">
      <summary className={cn(focusRing, "min-h-11 cursor-pointer py-3 font-semibold")}>Details</summary>
      <dl className="mt-2">
        {items.map(({ key, label, value }) => (
          <div key={key} className="border-t border-border py-2.5">
            <dt className="text-caption leading-chat text-muted-foreground">{label}</dt>
            <dd className="mt-1 flex min-w-0 flex-wrap gap-x-2 whitespace-pre-wrap select-text">{value}</dd>
          </div>
        ))}
      </dl>
    </details>
  );
}

interface HistoryProps extends Pick<Shown<Resident | HistoryWordsPort | Machine | WorkflowMachine | DefinitionWords | RunsMachine | ApprovalsMachine | ApprovalWords>, "runtime"> {
  readonly row: WorkflowRow;
  readonly owner: number;
  readonly editing?: boolean;
  readonly detailRef?: RefCallback<HTMLElement>;
  readonly runRef?: (mounted: RunPane | null) => void;
  readonly editSteps?: (version: number, ready: boolean) => ReactNode;
}

type OpenRun = Extract<Event, { type: "openRun" }>;
export type RunPane = Pick<RunOpenSource, "history" | "state"> & { readonly pane: HTMLElement };

function finishedRunDrawn(pane: Element, revision: string, selected: WorkflowRun, received: WorkflowRun): boolean {
  return received.id === selected.id && received.workflowId === selected.workflowId && received.versionId === selected.versionId
    && statusOf(received) === "Done" && received.status !== "waiting-approval" && received.reconciliation === undefined
    && pane.getAttribute("data-alpha-draft-revision") === revision
    && pane.querySelector("[data-alpha-workflows-run-result]")?.getAttribute("data-alpha-workflows-run-result") === revision;
}

function useHistorySnapshot(runtime: HistoryProps["runtime"], owner: number, row: number) {
  const wordsPort = runtime.runSync(HistoryWordsPort);
  const snapshot = useSyncExternalStore(wordsPort.subscribe, wordsPort.snapshot, wordsPort.snapshot);
  return snapshot.owner === owner && snapshot.row === row ? snapshot : { owner: 0, row: 0, all: [] };
}

type RunOpenSource = Pick<HistoryProps, "runtime"> & {
  readonly history: ReturnType<typeof useHistorySnapshot>;
  readonly state: Sheet;
  readonly sameWorkflow: () => boolean;
  readonly reviewsRun: (id: number) => boolean;
};

function captureRunOpen(source: RunOpenSource, button: HTMLButtonElement, open: OpenRun, raw: WorkflowRun, position: number) {
  const { runtime, history, state, sameWorkflow, reviewsRun } = source;
  const pane = button.closest("[data-alpha-workflows-run-pane]");
  const list = button.closest("ul");
  const drawnRow = button.closest("[data-alpha-thin-row]");
  if (!pane || !list || !drawnRow || !pane.contains(list)) return undefined;
  const words = runtime.runSync(HistoryWordsPort);
  const read = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const sameHistory = (live: Sheet, current: typeof history) => live.owner === state.owner && live.history.status === "Loaded"
    && live.history.ticket === state.history.ticket && live.shown === state.shown && live.speech.outcome !== "Sent"
    && current.owner === history.owner && current.row === history.row && current.all === history.all
    && sameWorkflow() && !reviewsRun(open.runId);
  const guard = (live: Sheet) => live.runId === 0 && live.output.ticket === state.output.ticket
    && sameHistory(live, words.snapshot()) && history.all[position]?.raw === raw && pane.contains(list)
    && drawnRow.contains(button) && thinScreenRowAt(list, drawnRow, position);
  const before = read();
  if (!guard(before)) return undefined;
  const ticket = openRun(before, open.runId, open.status, open.version, open.newest).state.output.ticket;
  return { pane, guard, ticket, confirmed: (arrived: Element) => {
    const live = read();
    const current = words.snapshot();
    const loaded = current.opened;
    return arrived === pane && !list.isConnected && sameHistory(live, current)
      && live.runId === open.runId && live.version === open.version && live.newest === open.newest
      && live.output.status === "Loaded" && live.output.ticket === ticket && loaded?.number === open.runId
      && !loaded.approvals.some((approval) => approval.status === "pending")
      && finishedRunDrawn(arrived, `${open.runId}/${ticket}`, raw, loaded.raw);
  } };
}

function RunHistoryWords({ run, detail, canOpen }: {
  readonly run: ReturnType<typeof useHistorySnapshot>["all"][number];
  readonly detail: string;
  readonly canOpen: boolean;
}) {
  const scheduledAt = run.raw?.occurrence?.scheduledAt;
  const title = scheduledAt ? `Scheduled ${shownDate(Date.parse(scheduledAt))}` : shownDate(run.startedAt) || "Run";
  return <>
    <StatusBadge status={run.status} waits={run.raw?.status === "waiting-approval"} className="size-7 [&_svg]:size-3.75" />
    <span className="min-w-0 grow">
      <span data-screen-withheld="" className="block text-base">{title}</span>
      <span className="mt-0.5 block truncate text-caption text-muted-foreground">{detail}</span>
    </span>
    {canOpen && <ChevronRight aria-hidden className="size-4.5 shrink-0 text-muted-foreground" />}
  </>;
}

/** The header switch of the workflow shown, reviewed against the runs the agent last listed. */
export function WorkflowPower({ runtime, row, owner }: HistoryProps) {
  const sheet = useMachine(runtime);
  const history = useHistorySnapshot(runtime, owner, row.number);
  const state = sheet.state;
  if (state === undefined || state.owner !== owner || state.runId > 0) return null;
  return <LifecyclePower runtime={runtime} row={row.number} owner={owner} title={row.title}
    unfinished={state.history.status !== "Loaded" || history.all.some((run) => run.status === "Running")}
    interrupted={history.all[0]?.status === "Interrupted"} />;
}

function WorkflowSteps({ items }: { readonly items: RemoteWorkflow["steps"] }) {
  if (items.length === 0) return null;
  const occurrences = new Map<string, number>();
  const steps = items.map((step) => {
    const key = JSON.stringify([step.label, step.description]);
    const occurrence = (occurrences.get(key) ?? 0) + 1;
    occurrences.set(key, occurrence);
    return { ...step, key: `${key}/${String(occurrence)}` };
  });
  return (
    <ol aria-label="Steps" className="mt-6.5 flex flex-col">
      {steps.map((step, index) => <li key={step.key} className="flex gap-3.5">
        <span className="flex w-8 shrink-0 flex-col items-center">
          <span role="img" aria-label={step.label} className="mt-2.75 grid size-8 shrink-0 place-items-center rounded-full bg-secondary"><Check aria-hidden className="size-4" /></span>
          <span aria-hidden className={cn("w-0.5 grow", index < steps.length - 1 && "bg-border")} />
        </span>
        <span className="mb-2.5 min-w-0 grow rounded-action bg-secondary p-4 text-prose leading-normal wrap-anywhere">
          <span>{step.label}</span>
          {step.description && <span className="block text-sm text-muted-foreground">{step.description}</span>}
        </span>
      </li>)}
    </ol>
  );
}

/** The run history and the sheet of an exact run, as the agent last read them. */
export function History({ runtime, row, owner, editing, detailRef, runRef, editSteps }: HistoryProps) {
  const sheet = useMachine(runtime);
  const history = useHistorySnapshot(runtime, owner, row.number);
  const standalone = use(StandaloneView) === "Workflows";
  const definition = useWorkflow(runtime).state;
  const runs = useRuns(runtime).state;
  const approvals = useApprovals(runtime).state;
  const retryGuardRef = useRef<((latest: Sheet) => boolean) | undefined>(undefined);
  const openGuardsRef = useRef(new WeakMap<HTMLButtonElement, (latest: Sheet) => boolean>());
  const state = sheet.state;
  const mountedRun = useCallback((pane: HTMLElement | null) => {
    runRef?.(pane && state ? { pane, state, history } : null);
  }, [runRef, state, history]);
  const openVisit = useMemo(() => ({ owner, row: row.number, all: history.all, runId: state?.runId, shown: state?.shown,
    historyTicket: state?.history.ticket, outputTicket: state?.output.ticket }),
  [owner, row.number, history.all, state?.runId, state?.shown, state?.history.ticket, state?.output.ticket]);
  if (state === undefined || state.owner !== owner) return <Spinner aria-label="Reading runs" />;
  const opened = history.opened?.number === state.runId ? history.opened : undefined;
  const send = (event: Event) => { if (sheet.can(event)) void sheet.send(event); };
  const sameWorkflow = (selected: typeof definition, active: typeof runs) =>
    selected?.owner === owner && selected.target === row.number && selected.renaming === 0 && !selected.review.showing
    && active?.owner === owner && active.workflow === row.number && !active.review.showing;
  const loadedRoutine = row.kind === "Routine" && owner > 0 && history.owner === owner
    && state.history.status === "Loaded" && sameWorkflow(definition, runs);
  const unfinished = state.history.status !== "Loaded" || history.all.some((run) => run.status === "Running");
  const ordinaryHistory = loadedRoutine && state.shown > 0 && !unfinished;
  const reviewsRun = (review: typeof approvals, runId: number) => review?.owner === owner && (
    (review.runId === runId && ["Waiting", "Deciding", "Unsettled"].includes(review.approval))
    || (review.device.runNumber === runId && !["DeviceIdle", "DeviceAnswered"].includes(review.device.phase))
  );
  const sameWorkflowNow = () => sameWorkflow(runtime.runSync(Effect.flatMap(WorkflowMachine, (machine) => machine.get())),
    runtime.runSync(Effect.flatMap(RunsMachine, (machine) => machine.get())));
  const reviewsRunNow = (runId: number) => reviewsRun(runtime.runSync(Effect.flatMap(ApprovalsMachine, (machine) => machine.get())), runId);
  const readSheet = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const reviewInRun = reviewsRun(approvals, state.runId);
  const offersDone = ordinaryHistory && state.runId > 0 && state.output.status === "Loaded"
    && state.speech.outcome !== "Sent" && opened !== undefined && !reviewInRun && opened.raw.status !== "waiting-approval"
    && statusOf(opened.raw) === state.status
    && (state.status === "Interrupted" || (opened.raw.finished && (state.status === "Done" || state.status === "Failed" || state.status === "Stopped")))
    && !opened.approvals.some((approval) => approval.status === "pending");
  const listedRun = state.runId > 0 ? history.all.find((run) => run.number === state.runId && run.status === "Done")?.raw : undefined;
  const retry = { type: "refreshRun" } as const;
  const offersRetry = standalone && ordinaryHistory && state.status === "Done" && state.output.status === "Failed" && state.text === "NoOutput"
    && !opened && listedRun?.finished === true && state.speech.outcome !== "Sent" && !reviewInRun && sheet.can(retry);
  const runRevision = offersDone || offersRetry ? `${state.runId}/${state.output.ticket}` : undefined;
  const finishedResult = offersDone && state.status === "Done" ? runRevision : undefined;
  const pressRetry = () => {
    const current = retryGuardRef.current;
    retryGuardRef.current = undefined;
    if (sheet.can(retry)) void runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(retry, current)));
  };
  const bindRetry = (button: HTMLButtonElement | null) => {
    if (!button || !offersRetry || listedRun === undefined || runRevision === undefined) return undefined;
    return thinScreenDestination(button, () => {
      const pane = button.closest("[data-alpha-thin-layer='workflows-run-details']");
      const failure = button.closest("[role='status']");
      if (!pane || !failure || pane.getAttribute("data-alpha-draft-revision") !== runRevision) return undefined;
      const words = runtime.runSync(HistoryWordsPort);
      const sameRun = (latest: Sheet, current: typeof history) =>
        latest.owner === owner && latest.history.status === "Loaded" && latest.history.ticket === state.history.ticket
        && latest.shown === state.shown && latest.runId === state.runId && latest.status === "Done"
        && latest.version === state.version && latest.newest === state.newest && latest.speech.outcome !== "Sent"
        && current.owner === owner && current.row === row.number && current.all === history.all
        && sameWorkflowNow() && !reviewsRunNow(latest.runId);
      const current = (latest: Sheet) => {
        const shown = words.snapshot();
        return latest.output.status === "Failed" && latest.output.ticket === state.output.ticket && latest.text === "NoOutput"
          && shown.opened?.number !== latest.runId && pane.contains(button) && sameRun(latest, shown);
      };
      const before = readSheet();
      if (!current(before) || !canRefreshRun(before)) return undefined;
      const next = refreshRun(before).state.output.ticket;
      const expected = `${before.runId}/${next}`;
      retryGuardRef.current = current;
      return (arrived) => {
        const after = readSheet();
        const shown = words.snapshot();
        const loaded = shown.opened;
        return arrived === pane && !failure.isConnected && after.output.status === "Loaded" && after.output.ticket === next
          && loaded?.number === before.runId && loaded.raw.finished
          && loaded.raw.id === listedRun.id && loaded.raw.workflowId === listedRun.workflowId && loaded.raw.versionId === listedRun.versionId
          && sameRun(after, shown) && arrived.getAttribute("data-alpha-draft-revision") === expected
          && arrived.querySelector("[data-alpha-workflows-run-result]")?.getAttribute("data-alpha-workflows-run-result") === expected;
      };
    }, `${state.history.ticket}/${runRevision}`, "read");
  };
  const describesHistory = ordinaryHistory && state.runId === 0;
  const detail = loadedRoutine && state.runId === 0 && definition !== undefined;
  const sameDetail = detail && definition.removed === row.removed
    && history.workflow?.id === row.id && history.workflow.versionId === row.record.versionId
    && history.workflow.removed === row.removed
    && !history.all.some((run) => reviewsRun(approvals, run.number));
  const describesDetail = sameDetail && !row.removed && changeable(definition);
  const removedDetail = standalone && sameDetail && row.removed && state.shown === 0 && history.all.length === 0;
  const canOpenSteps = detail && !unfinished && changeable(definition)
    && runs?.reading.status === "Loaded" && !runPending(runs);
  const visibleRuns = history.all.slice(0, state.shown);
  const historyMark = (ticket: number, count: number) => JSON.stringify([owner, row.number, ticket, count]);
  const visit = standalone && (offersDone || offersRetry || describesHistory || describesDetail)
    ? historyMark(state.history.ticket, visibleRuns.length) : undefined;
  const openSource = { runtime, history, state, sameWorkflow: sameWorkflowNow, reviewsRun: reviewsRunNow };
  const bindOpen = (button: HTMLButtonElement, open: OpenRun, raw: WorkflowRun, position: number) => {
    if (!standalone) return bindScreenControlVisit(button, openVisit);
    return thinScreenDestination(button, () => {
      const captured = captureRunOpen(openSource, button, open, raw, position);
      if (captured === undefined) return undefined;
      openGuardsRef.current.set(button, captured.guard);
      return captured.confirmed;
    }, openVisit, "read");
  };
  const pressOpen = (button: HTMLButtonElement, open: OpenRun, raw: WorkflowRun | undefined, position: number) => {
    const guard = openGuardsRef.current.get(button);
    openGuardsRef.current.delete(button);
    const dispatch = (current: (live: Sheet) => boolean) => runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(open, current)));
    if (guard) { void dispatch(guard); return; }
    if (!standalone && raw && claimScreenPress(button, async () => {
      const front = seeScreen(button.ownerDocument)?.root;
      const captured = captureRunOpen(openSource, button, open, raw, position);
      if (front === undefined || captured === undefined || !front.contains(captured.pane)) return false;
      const moved = await dispatch(captured.guard);
      if (Exit.isFailure(moved)) return false;
      const request = moved.value.out.find((fx) => fx.tag === "ReadOutput");
      const loaded = request !== undefined && request.runId === open.runId && request.ticket === captured.ticket
        && await runtime.runPromise(finishedRunLoaded(request, owner));
      return () => loaded && seeScreen(button.ownerDocument)?.root === front && front.contains(captured.pane)
        && captured.confirmed(captured.pane);
    })) return;
    send(open);
  };
  const more = { type: "readMore" } as const;
  const nextShown = Math.min(history.all.length, state.shown + maxPage);
  const moreReady = describesHistory && nextShown > visibleRuns.length && sheet.can(more)
    ? historyMark(readMore(state).state.history.ticket, nextShown) : undefined;
  const thin = {
    ref: runRef && !editing && state.speech.outcome !== "Sent" && (offersDone || (describesHistory && sameDetail)) ? mountedRun : undefined,
    "data-screen-withheld-view": standalone && (definition?.review.showing || runs?.review.showing) ? "" : undefined,
    "data-alpha-thin-layer": visit === undefined ? undefined : state.runId > 0 ? "workflows-run-details"
      : describesHistory ? "workflows-run-history" : "workflows-detail",
    "data-alpha-thin-ready": visit,
    "data-alpha-thin-describe": visit === undefined ? undefined : "",
    "data-alpha-draft-revision": runRevision,
    "data-alpha-workflows-run-pane": "",
  };
  if (state.runId > 0) {
    const waits = opened?.raw.status === "waiting-approval";
    const status = waits ? waiting : labels[state.status];
    return (
      <section {...thin} aria-label="Run details" className="-mx-4 px-6">
        <h2 className="font-display text-headline font-light wrap-anywhere">{row.title}</h2>
        <div className="mt-3 flex flex-wrap items-center gap-2.5 text-base">
          <StatusBadge status={state.status} waits={waits} className="size-6 [&_svg]:size-3.25" />
          <strong className="font-semibold">{status}</strong>
          {opened && <span data-screen-withheld="" className="text-muted-foreground">
            {opened.raw.occurrence && "Scheduled "}
            <RunTime at={opened.raw.occurrence?.scheduledAt ?? opened.raw.startedAt} />
          </span>}
        </div>
        {newerVersion(state) && <p className="mt-4 flex items-center gap-1.5 text-sm leading-chat text-muted-foreground"><Clock aria-hidden className="size-3.5" />Workflow updated since run</p>}
        {state.output.status === "Loading" && !opened && <Spinner aria-label="Reading the run" />}
        {state.output.status === "Failed" && <Alert variant="warn" role="status" className="mt-4">
          {opened ? "Couldn’t refresh run" : "Couldn’t load run"}
          {sheet.can(retry) && <Button variant="secondary" ref={offersRetry ? bindRetry : undefined}
            data-alpha-thin-control={offersRetry ? "workflows-run-details" : undefined} onClick={pressRetry}>Retry</Button>}
        </Alert>}
        {opened?.raw.reconciliation?.state === "outcome-unknown"
          ? <p role="status" className="mt-4 text-sm leading-chat">Outcome unknown</p>
          : opened?.raw.error && <p role="status" className="mt-4 text-sm leading-chat">{errorText(opened.raw)}</p>}
        <Approval runtime={runtime} run={state.runId} owner={owner} {...(opened ? { approvals: opened.approvals } : {})} />
        <WorkflowDeviceApproval runtime={runtime} run={state.runId} owner={owner} />
        {state.text === "Empty" && <p data-alpha-workflows-run-result={finishedResult} className="mt-4 text-sm text-muted-foreground">No output</p>}
        {opened?.raw.output && (state.text === "Text" || state.text === "Truncated") &&
          <div data-alpha-workflows-run-result={finishedResult} data-screen-withheld=""
            className="mt-5.5 rounded-panel bg-secondary px-5 py-4.5 font-display text-xl leading-detail font-light whitespace-pre-wrap break-words">{opened.raw.output}</div>}
        {state.text === "Truncated" && <p className="mt-4 text-sm text-muted-foreground">Output truncated</p>}
        {opened && <RunActivity key={opened.raw.id} run={opened.raw} status={status} />}
        <div className="mt-1 flex flex-wrap items-center gap-2">
          {opened && sheet.can({ type: "askAbout" }) && <button type="button" onClick={() => send({ type: "askAbout" })}
            className={cn(focusRing, "flex min-h-12 items-center gap-2 rounded-chip bg-secondary pr-4.5 pl-3.5 text-sm font-semibold")}><Sparkles aria-hidden className="size-4.5" />Ask Alpha</button>}
          {canSpeak() && sheet.can({ type: "readAloud" }) && <button type="button" onClick={() => send({ type: "readAloud" })}
            className={cn(focusRing, "flex min-h-12 items-center gap-2 rounded-chip bg-secondary pr-4.5 pl-3.5 text-sm font-semibold")}><Volume2 aria-hidden className="size-4.5" />Read aloud</button>}
          {sheet.can({ type: "stopSpeech" }) && <button type="button" onClick={() => send({ type: "stopSpeech" })}
            className={cn(focusRing, "flex min-h-12 items-center gap-2 rounded-chip bg-secondary pr-4.5 pl-3.5 text-sm font-semibold")}><VolumeX aria-hidden className="size-4.5" />Stop reading</button>}
          <span className="grow" />
          {sheet.can({ type: "closeRun" }) && <button type="button" onClick={() => send({ type: "closeRun" })}
            data-alpha-thin-control={offersDone ? "workflows-run-history" : undefined} data-alpha-thin-ready={offersDone ? visit : undefined}
            className={cn(focusRing, "flex min-h-11 items-center gap-2 rounded-full bg-primary px-4.5 text-sm font-semibold text-primary-foreground")}>Done</button>}
        </div>
      </section>
    );
  }
  const interrupted = history.all[0]?.status === "Interrupted";
  const routine = row.kind === "Routine";
  const status = row.removed ? "Removed" : row.on ? "On" : "Paused";
  const runList = (state.history.status === "Loading" || state.history.status === "Failed" || state.shown > 0) && <section aria-label="Run history" className={cn("flex flex-col", routine && "mt-6.5 border-t border-border pt-2")}>
    {state.history.status === "Loading" && <Spinner aria-label="Reading runs" />}
    {state.history.status === "Failed" && <div className="flex flex-wrap items-center gap-2">
      <Alert variant="warn" role="status">History unavailable</Alert>
      {sheet.can({ type: "readHistory", removed: row.removed }) && <Button variant="secondary" onClick={() => send({ type: "readHistory", removed: row.removed })}>Retry</Button>}
    </div>}
    <ul>
      {visibleRuns.map((run, position) => {
        const version = run.raw?.versionId === history.workflow?.versionId ? 1 : 2;
        const open: OpenRun = {
          type: "openRun", runId: run.number, status: run.status, version: 1, newest: version,
        };
        const details = run.raw !== undefined && sheet.can(open);
        const waits = run.raw?.status === "waiting-approval";
        const finished = ordinaryHistory && details && run.status === "Done" && run.raw?.finished === true && !waits
          && run.raw.reconciliation === undefined && state.speech.outcome !== "Sent" && !reviewsRun(approvals, run.number) && position < 999_999_999
          ? run.raw : undefined;
        const detail = waits ? waiting : run.raw ? labels[run.status] : run.error ?? labels[run.status];
        const content = <RunHistoryWords run={run} detail={detail} canOpen={details} />;
        return <li key={run.number} data-alpha-thin-row="">
          {details
            ? <button type="button" aria-label={`${detail} execution`}
              data-screen-label={finished ? `Open finished run in position ${position + 1}` : undefined}
              data-screen-fully-visible={finished ? "" : undefined} data-screen-observe-only={!standalone && !finished ? "" : undefined}
              data-screen-press-receipt={!standalone && finished ? "" : undefined}
              data-alpha-thin-control={standalone && finished ? "workflows-run-details" : undefined} data-alpha-thin-ready={finished ? visit : undefined}
              ref={(button) => finished && button ? bindOpen(button, open, finished, position) : undefined}
              onClick={({ currentTarget }) => pressOpen(currentTarget, open, finished, position)}
              className={cn(focusRing, "flex min-h-15 w-full items-center gap-3.5 text-left")}>{content}</button>
            : <div className="flex min-h-15 items-center gap-3.5">{content}</div>}
        </li>;
      })}
    </ul>
    {sheet.can(more) && (
      <Button variant="ghost" data-alpha-thin-control={moreReady === undefined ? undefined : "workflows-run-history"}
        data-alpha-thin-ready={moreReady} onClick={() => send(more)}>More history</Button>
    )}
  </section>;
  if (!routine) return runList || null;
  const description = history.workflow?.description ?? row.summary;
  // spec/app/workflows/builder.md, "A new workflow is opened with an empty slot or the owner's kept draft, and a saved one only while no run of it is unfinished"
  const editor = editSteps?.(definition?.version ?? 0, canOpenSteps);
  if (editing) return (
    <section className="flex flex-col gap-4">
      <h2 className="font-display text-headline font-light wrap-anywhere">Edit steps for {row.title}</h2>
      {editor}
    </section>
  );
  const idleDetail = standalone && describesDetail && !describesHistory && canOpenSteps;
  return (
    <section {...((idleDetail || removedDetail) && detailRef ? { ref: detailRef } : thin)} className="-mx-4 px-6">
      <h2 className="font-display text-display font-light wrap-anywhere">{row.title}</h2>
      {description !== "" && <p className="mt-3.5 text-lg leading-message text-pretty whitespace-pre-wrap break-words">{description}</p>}
      <LifecycleReview runtime={runtime} row={row.number} owner={owner} unfinished={unfinished} />
      <WorkflowSteps items={history.workflow?.steps ?? row.record.steps} />
      <Lifecycle runtime={runtime} row={row.number} owner={owner} title={row.title} unfinished={unfinished} interrupted={interrupted}
        renameTarget={idleDetail ? history.workflow : undefined}
        status={status} editSteps={editor} run={!row.removed && <RunButton runtime={runtime} row={row.number} owner={owner} />} />
      <RunControls runtime={runtime} row={row.number} owner={owner} title={row.title} />
      {runList}
    </section>
  );
}
