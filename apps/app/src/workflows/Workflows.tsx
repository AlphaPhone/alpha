// spec/app/workflows/list.md, "Story: Find a workflow"; spec/app/workflows/index.md, "Story: Open a workflow"; spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it"
import { Button, EmptyState, Input, ListRow, Screen, Spinner, StatusDot, Switch, WorkflowChoice, WorkflowRow as WorkflowRowView, cn, focusRing } from "@repo/ui";
import { Effect, Exit } from "effect";
import { AlertCircle, Bell, Calendar, ChevronDown, ChevronRight, Clock as ClockIcon, Info, Phone, Plus, Repeat, Search, Sparkles, Sun, Workflow, X } from "lucide-react";
import { type ComponentProps, type MouseEvent, type RefCallback, type RefObject, memo, use, useCallback, useMemo, useRef, useState } from "react";
import { Machine } from "../../gen/app__workflows__list.effect.vibe";
import { useMachine } from "../../gen/app__workflows__list.react.ts";
import { type Event, type Listing, badge, canDismissFilters, canOpenRow, canReadList, closePlace, dismissFilters, passes } from "../../gen/app__workflows__list.ts";
import { canFile } from "../../gen/app__workflows__request.ts";
import type { Workflows as WorkflowState } from "../../gen/app__workflows.ts";
import { type Automations, free } from "../../gen/app__workflows__automations.ts";
import type { Builder } from "../../gen/app__workflows__builder.ts";
import type { Approvals } from "../../gen/app__workflows__approvals.ts";
import { Machine as RunSheet } from "../../gen/app__workflows__sheet.effect.vibe";
import { useMachineSelector as useSheet } from "../../gen/app__workflows__sheet.react.ts";
import type { Machine as WorkflowMachine } from "../../gen/app__workflows.effect.vibe";
import { useMachine as useWorkflow } from "../../gen/app__workflows.react.ts";
import type { Machine as RunsMachine } from "../../gen/app__workflows__runs.effect.vibe";
import type { Machine as ApprovalsMachine } from "../../gen/app__workflows__approvals.effect.vibe";
import { useMachine as useApprovals } from "../../gen/app__workflows__approvals.react.ts";
import { Machine as BuilderMachine } from "../../gen/app__workflows__builder.effect.vibe";
import type { Machine as GenerateMachine } from "../../gen/app__workflows__generate.effect.vibe";
import { Authoring } from "./Authoring.tsx";
import { type DraftWords, savedDraftOnly } from "./authoring.vibe";
import { Machine as AutomationsMachine } from "../../gen/app__workflows__automations.effect.vibe";
import { useMachine as useAutomations } from "../../gen/app__workflows__automations.react.ts";
import { Automation, AutomationPower, automationSource } from "./Automation.tsx";
import { RecapMessages } from "./Recap.tsx";
import type { AutomationWords } from "./automations.vibe";
import { Machine as ClockMachine } from "../../gen/app__workflows__clock.effect.vibe";
import { busy as clockBusy } from "../../gen/app__workflows__clock.ts";
import { Machine as RecapMachine } from "../../gen/app__workflows__recap.effect.vibe";
import { useMachineSelector as useRecap } from "../../gen/app__workflows__recap.react.ts";
import { inFlight } from "../../gen/app__workflows__recap.ts";
import { useMachine as useClock } from "../../gen/app__workflows__clock.react.ts";
import { useMachine as useBuilder } from "../../gen/app__workflows__builder.react.ts";
import { AlarmLabel, clockAvailable } from "./clock.vibe";
import { screenControlVisit, seeScreen, workflowsClockLayer } from "../assistant/screen-dom.ts";
import { ClockPage } from "./Clock.tsx";
import { newPhoneReminder } from "./handoffs.vibe";
import { Machine as DigestMachine } from "../../gen/app__digests__schedules.effect.vibe";
import { useMachine as useDigestSchedules } from "../../gen/app__digests__schedules.react.ts";
import { Digests, digestDraftLayer, digestListLayer, readyDigest } from "./Digests.tsx";
import type { DigestWords } from "./digests.vibe";
import { ApprovalWords } from "./approvals.vibe";
import { suiteListSearch, suiteScreenDestination, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import { type Resident, type Shown, shallow, useStore } from "../runtime/ui.tsx";
import { AppBack } from "../shell/ui.tsx";
import { StandaloneView } from "../surface.ts";
import { Filters, kinds, statuses } from "./Filters.tsx";
import { History, WorkflowPower } from "./History.tsx";
import { HistoryWordsPort } from "./history.vibe";
import { type DefinitionSnapshot, DefinitionWords, toggleListRow } from "./lifecycle.vibe";
import { Rows, type RefreshSource, type Snapshot, type WorkflowRow, listReadVisit, refresh, shownUnder } from "./list.vibe";

const remoteConnection = "Agent disconnected";
const signedOutChoices = [
  { name: "Automation", Icon: Repeat },
  { name: "Reminder", Icon: Bell },
];
const addRow = "min-h-16 rounded-segment bg-secondary px-3 disabled:opacity-100 aria-disabled:opacity-100 [&>span>span:first-child]:font-semibold [&>span>span:nth-child(2)]:text-sm";

const labels = { On: "Active", Off: "Paused", WaitingForYou: "Waiting for you", HistoryKept: "Removed" };
const icons = { Reminder: Bell, Prompt: Sparkles, Routine: Workflow, Schedule: Calendar };
const taskWords: Readonly<Record<string, string>> = {
  scheduled: "Scheduled", fired: "Sent", acknowledged: "Acknowledged", skipped: "Skipped", expired: "Expired",
  failed: "Failed", dismissed: "Dismissed", completed: "Completed",
};
const ended = ["completed", "dismissed", "skipped", "expired", "failed"];
const problemWords = {
  Workflows: "Workflows", "Removed workflows": "Removed workflows", Prompts: "Automations", "Scheduled tasks": "Scheduled items",
} as const;
/**
 * The header on the phone's launcher: 44px down and 56px tall, with the list's title row 20px in alongside its 44px
 * New button, a page inside Workflows 12px in with a 44px Back and AppHeader's serif detail display title, and a
 * routine's page 8px in with no title in its header.
 */
const launcherFrame = "in-data-[alpha-launcher]:pt-[max(--spacing(11),var(--alpha-native-inset-top,0px),env(safe-area-inset-top))] in-data-[alpha-launcher]:[&>header]:min-h-14";
const launcherBack = "in-data-[alpha-launcher]:[&>header>button[aria-label=Back]]:size-11 in-data-[alpha-launcher]:[&>header>button[aria-label=Back]]:min-w-11 in-data-[alpha-launcher]:[&>header>button[aria-label=Back]]:rounded-full";
const launcherHeader = {
  list: cn(launcherFrame, "in-data-[alpha-launcher]:[&>header]:pl-5"),
  page: cn(launcherFrame, launcherBack, "in-data-[alpha-launcher]:[&>header]:gap-1 in-data-[alpha-launcher]:[&>header]:px-3"),
  routine: cn(launcherFrame, launcherBack),
};
/** The body of a page inside Workflows, with 24px horizontal padding. */
const inset = "-mx-4 -mt-1 flex flex-col px-6 pt-2";
const fullDate = new Intl.DateTimeFormat(undefined, { dateStyle: "full", timeStyle: "short" });

function listLabel(kind: keyof typeof kinds, status: keyof typeof statuses) {
  const type = kind === "AllKinds" ? "All workflows" : kinds[kind];
  return status === "AnyStatus" ? type : `${type} · ${statuses[status]}`;
}

function statusWord(row: WorkflowRow, waiting = false): string {
  if (row.kind === "Reminder" || row.kind === "Schedule") {
    const status = row.record.state.status;
    return row.record.trigger.kind === "manual" && !ended.includes(status) ? "Paused" : taskWords[status] ?? "Unknown";
  }
  return labels[badge(row.on, row.removed, waiting)];
}

/** When a detail page says it runs: a reminder's whole due date, otherwise the row's own line. */
function detailWhen(row: WorkflowRow): string {
  if (row.kind !== "Reminder" || row.record.trigger.kind !== "once") return row.line;
  const due = Date.parse(row.record.trigger.atIso ?? "");
  return Number.isFinite(due) ? fullDate.format(due) : row.line;
}

type WorkflowsProps = Shown<Resident | Rows | Machine | RunSheet | HistoryWordsPort | WorkflowMachine | DefinitionWords | RunsMachine | ApprovalsMachine | ApprovalWords | BuilderMachine | GenerateMachine | DraftWords | AutomationsMachine | AutomationWords | RecapMachine | ClockMachine | AlarmLabel | DigestMachine | DigestWords>;

interface PendingListRead {
  readonly source: RefreshSource;
  ticket?: number;
}

/** A selected automation stays private throughout a review or unresolved change. */
const selectAutomations = (a: Automations | undefined) => a === undefined ? undefined : {
  editing: a.editing, reviewing: a.review.showing, files: canFile(a.change),
  detail: a.row > 0 && !a.review.showing && canFile(a.change) ? a : undefined,
};
/** Whether a routine's switch may file a change. */
const selectWorkflowFiles = (w: WorkflowState | undefined) => w !== undefined && canFile(w.change);
/** Whether the builder is open. */
const selectBuilding = (b: Builder | undefined) => b?.open === true;
/** What the list reads of the approvals: which digest of whose run waits for an answer. */
const selectApproval = (a: Approvals | undefined) => (a === undefined ? undefined : { approval: a.approval, owner: a.owner, digest: a.digest });

type RoutineList = { readonly stamp: string; readonly source: Snapshot; readonly rows: readonly WorkflowRow[] };

/** A position belongs to the filtered reading that put this routine under the owner's finger. */
const WorkflowListRow = memo(function WorkflowListRow({ runtime, owner, row, waiting, canToggle, dispatch, visit, position }: {
  runtime: WorkflowsProps["runtime"];
  owner: number;
  row: WorkflowRow;
  waiting: boolean;
  canToggle: boolean;
  dispatch: (event: Event) => void;
  visit: RoutineList | undefined;
  position: number;
}) {
  const preparedRef = useRef<(() => void) | undefined>(undefined);
  const target = { type: "openRow", row: row.number } as const;
  const open = () => {
    const perform = preparedRef.current;
    preparedRef.current = undefined;
    if (perform) perform();
    else dispatch(target);
  };
  const listed = visit !== undefined && row.kind === "Routine" && !row.removed && !waiting;
  const bind = (button: HTMLButtonElement | null) => {
    if (!button || !listed) return;
    const release = suiteScreenDestination(button, () => {
      const list = button.closest("ul");
      const frame = list?.closest("[data-alpha-workflows-read]");
      if (!frame || !list) return undefined;
      const read = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
      const before = read();
      const same = (live: Listing) => live.owner === owner && live.kind === before.kind && live.status === before.status
        && live.list.status === "Loaded" && live.list.ticket === before.list.ticket && !live.sheet
        && runtime.runSync(Rows).snapshot() === visit.source && !runtime.runSync(DefinitionWords).snapshot().toggling.has(row.number);
      const current = (live: Listing) => same(live) && canOpenRow(live, row.number) && listReadVisit(live) === visit.stamp
        && frame.getAttribute("data-alpha-workflows-read") === visit.stamp && visit.rows[position] === row
        && frame.contains(list) && suiteScreenRowAt(list, button, position);
      if (!current(before)) return undefined;
      let accepted = false;
      preparedRef.current = () => {
        void runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send(target, current)))
          .then((result) => { accepted = Exit.isSuccess(result); });
      };
      return (arrived) => {
        if (!accepted || list.isConnected || !frame.contains(arrived) || !arrived.hasAttribute("data-alpha-workflows-run-pane")) return false;
        const live = read();
        const history = runtime.runSync(HistoryWordsPort).snapshot();
        const sheet = runtime.runSync(Effect.flatMap(RunSheet, (machine) => machine.get()));
        const seen = runtime.runSync(DefinitionWords).snapshot().seen;
        return same(live) && live.place.tag === "ListingDetail" && live.place.row === row.number
          && sheet.owner === owner && sheet.runId === 0 && sheet.history.status === "Loaded"
          && history.owner === owner && history.row === row.number && history.workflow?.id === row.id
          && history.workflow.versionId === row.record.versionId && seen?.row === row.number
          && seen.workflow.id === row.id && seen.workflow.versionId === row.record.versionId;
      };
    }, visit, "read", "workflows-detail");
    return () => { preparedRef.current = undefined; release(); };
  };
  const onToggle = () => void runtime.runPromiseExit(toggleListRow(owner, row));
  const Icon = icons[row.kind];
  const canManage = !row.removed && (row.kind === "Routine" || row.kind === "Prompt");
  const failed = (row.kind === "Reminder" || row.kind === "Schedule") && row.record.state.status === "failed";
  return (
    <WorkflowRowView
      ref={listed ? bind : undefined}
      data-alpha-suite-row={visit ? "" : undefined}
      data-alpha-suite-control={listed ? "workflows-run-history" : undefined}
      data-screen-fully-visible={listed ? "" : undefined}
      data-screen-label={listed ? `Open routine in position ${position + 1}` : undefined}
      title={row.title}
      summary={row.line}
      failed={failed}
      status={statusWord(row, waiting)}
      icon={<Icon />}
      onClick={open}
      trailing={canManage ? (
        <Switch
          aria-label={`Turn ${row.title} ${row.on ? "off" : "on"}`}
          data-consequence="outward"
          checked={row.on}
          disabled={!canToggle}
          onClick={(event) => event.stopPropagation()}
          onCheckedChange={onToggle}
        />
      ) : undefined}
    />
  );
});

function bindWorkflowsListRead({ button, source, readVisit, readListing, screenRef, proposedReadRef }: {
  readonly button: HTMLButtonElement | null;
  readonly source: RefreshSource;
  readonly readVisit: string | undefined;
  readonly readListing: () => NonNullable<ReturnType<typeof useMachine>["state"]>;
  readonly screenRef: RefObject<HTMLDivElement | null>;
  readonly proposedReadRef: RefObject<PendingListRead | undefined>;
}) {
  if (!button || readVisit === undefined) return;
  return suiteScreenDestination(button, () => {
    const before = readListing();
    const frame = screenRef.current;
    const origin = source === "Filters"
      ? button.closest("[role='dialog'][data-alpha-suite-layer='workflows-filters'][data-state='open']")
      : button.closest("[data-alpha-workflows-read-failed]");
    if (!frame || !origin || before.place.tag !== "ListingRows" || listReadVisit(before) !== readVisit
      || (source === "Filters" ? !before.sheet : before.sheet || before.list.status !== "Failed" || !frame.contains(origin))) return undefined;
    const proposed: PendingListRead = { source };
    proposedReadRef.current = proposed;
    return (anchor) => {
      const after = readListing();
      return anchor === frame && screenRef.current === frame && !origin.isConnected
        && proposed.ticket !== undefined && after.list.ticket === proposed.ticket && after.list.status === "Loaded"
        && after.place.tag === "ListingRows" && !after.sheet && after.owner === before.owner
        && after.kind === before.kind && after.status === before.status
        && frame.dataset.alphaWorkflowsRead === listReadVisit(after);
    };
  }, readVisit, "read");
}

function SignedOutAddOptions({ addRef, hasClock, bindClockOpen, showClock, onPhoneReminder }: {
  readonly addRef: RefObject<HTMLDivElement | null>;
  readonly hasClock: boolean;
  readonly bindClockOpen: RefCallback<HTMLButtonElement> | undefined;
  readonly showClock: (event: MouseEvent<HTMLButtonElement>) => void;
  readonly onPhoneReminder: () => void;
}) {
  return (
    <div ref={addRef} className="mx-2 flex flex-col gap-1.5 pt-1">
      <StatusDot status="off" label={remoteConnection} showLabel className="px-1 pb-1" />
      {signedOutChoices.map(({ name, Icon }) => <ListRow key={name} className={addRow + " min-h-16.25"} title={name} leading={<Icon />} trailing={<ChevronRight aria-hidden className="size-4" />} asChild disabled><button type="button" disabled /></ListRow>)}
      <ListRow className={addRow} title="Scheduled digest" leading={<Sun />} trailing={<ChevronRight aria-hidden className="size-4" />} asChild disabled><button type="button" disabled /></ListRow>
      <ListRow className={addRow} title="Alarm" aria-label="Clock alarms" leading={<ClockIcon />} trailing={<ChevronRight aria-hidden className="size-4" />}
        disabled={!hasClock} aria-haspopup="dialog" onClick={showClock} ref={bindClockOpen} data-alpha-suite-control={bindClockOpen ? workflowsClockLayer : undefined} />
      <details className="group rounded-lg">
        <summary data-alpha-suite-control="" className="flex min-h-11 cursor-pointer list-none items-center text-sm text-muted-foreground">
          <span className="group-open:hidden">More options</span>
          <span className="hidden group-open:inline">Fewer options</span>
        </summary>
        <ListRow className={addRow} title="Steps" leading={<Workflow />} asChild disabled><button type="button" disabled /></ListRow>
        <ListRow className={addRow} title="Phone reminder" leading={<Bell />} trailing={<ChevronRight aria-hidden />} onClick={onPhoneReminder} />
      </details>
    </div>
  );
}

function bindWorkflowFilterClose(
  button: HTMLButtonElement | null,
  filterVisit: string | undefined,
  readListing: () => NonNullable<ReturnType<typeof useMachine>["state"]>,
  screenRef: RefObject<HTMLDivElement | null>,
  filterOpenerRef: RefObject<HTMLButtonElement | null>,
) {
  if (!button || filterVisit === undefined) return undefined;
  return suiteScreenDestination(button, () => {
    const frame = screenRef.current;
    const opener = filterOpenerRef.current;
    const panel = button.closest("[role='dialog'][data-alpha-suite-layer='workflows-filters'][data-state='open']");
    const before = readListing();
    if (!frame || !opener || !frame.contains(opener) || !panel?.isConnected || listReadVisit(before) !== filterVisit) return undefined;
    const expected = dismissFilters(before);
    return (anchor) => {
      const after = readListing();
      return anchor === frame && screenRef.current === frame && filterOpenerRef.current === opener && frame.contains(opener)
        && !panel.isConnected && after.place.tag === "ListingRows" && !after.sheet
        && after.owner === expected.owner && after.list.ticket === expected.list.ticket
        && after.kind === expected.kind && after.status === expected.status
        && after.pickedKind === expected.pickedKind && after.pickedStatus === expected.pickedStatus;
    };
  }, filterVisit);
}

interface WorkflowClockBinding {
  readonly button: HTMLButtonElement | null;
  readonly owner: number | undefined;
  readonly listTicket: number | undefined;
  readonly addLayer: string;
  readonly clockState: ReturnType<typeof useClock>["state"];
  readonly readClock: () => NonNullable<ReturnType<typeof useClock>["state"]>;
  readonly readListing: () => NonNullable<ReturnType<typeof useMachine>["state"]>;
  readonly screenRef: RefObject<HTMLDivElement | null>;
  readonly addRef: RefObject<HTMLDivElement | null>;
  readonly clockOpenerRef: RefObject<HTMLButtonElement | null>;
}

function bindWorkflowClockOpen(input: WorkflowClockBinding & {
  readonly mayOpenClock: boolean;
  readonly clockPanelRef: RefObject<HTMLDivElement | null>;
}) {
  const { button, mayOpenClock, owner, listTicket, addLayer, clockState, readClock, readListing, screenRef, addRef, clockPanelRef, clockOpenerRef } = input;
  if (!button || !mayOpenClock || clockState === undefined) return undefined;
  return suiteScreenDestination(button, () => {
    const frame = screenRef.current;
    const add = addRef.current;
    const before = readClock();
    const source = readListing();
    if (!frame || !add || !frame.contains(add) || !add.contains(button) || clockPanelRef.current !== null
      || source.owner !== owner || source.place.tag !== "ListingAdd" || source.list.ticket !== listTicket
      || frame.getAttribute("data-alpha-suite-layer") !== addLayer || before.open
      || before.history.ticket !== clockState.history.ticket || clockBusy(before) || !clockAvailable()) return undefined;
    return (anchor) => {
      const after = readClock();
      const current = readListing();
      return anchor === clockPanelRef.current && screenRef.current === frame && addRef.current === add
        && frame.contains(add) && add.contains(button) && clockOpenerRef.current === button
        && current.owner === source.owner && current.place.tag === "ListingAdd" && current.list.ticket === source.list.ticket
        && after.open && after.clock && after.history.status === "Loaded" && after.history.ticket === before.history.ticket + 1
        && !after.review.showing && after.handoff.id === before.handoff.id && after.handoff.outcome === before.handoff.outcome;
    };
  }, `${owner}/${listTicket}/${addLayer}/${clockState.history.ticket}`, "read");
}

function bindWorkflowClockClose(input: WorkflowClockBinding & {
  readonly mayCloseClock: boolean;
  readonly runtime: WorkflowsProps["runtime"];
}) {
  const { button, mayCloseClock, runtime, owner, listTicket, addLayer, clockState, readClock, readListing, screenRef, addRef, clockOpenerRef } = input;
  if (!button || !mayCloseClock) return undefined;
  return suiteScreenDestination(button, () => {
    const frame = screenRef.current;
    const add = addRef.current;
    const opener = clockOpenerRef.current;
    const panel = button.closest(`[data-alpha-suite-layer='${workflowsClockLayer}'][data-state='open']`);
    const listing = readListing();
    const before = readClock();
    if (!frame || !add || !opener || !panel || !frame.contains(add) || !add.contains(opener) || listing.owner !== owner
      || listing.place.tag !== "ListingAdd" || listing.list.ticket !== listTicket || before !== clockState) return undefined;
    const label = runtime.runSync(AlarmLabel);
    const draftLabel = label.snapshot();
    return (shown) => {
      const after = readClock();
      const current = readListing();
      return shown === frame && screenRef.current === frame && addRef.current === add && clockOpenerRef.current === opener
        && frame.contains(add) && add.contains(opener) && !panel.isConnected && current.owner === listing.owner
        && current.place.tag === "ListingAdd" && current.list.ticket === listing.list.ticket && !after.open && !after.review.showing
        && after.history.ticket === before.history.ticket && after.kind === before.kind && after.hour === before.hour
        && after.minute === before.minute && after.snooze === before.snooze && after.label === before.label
        && after.days.length === before.days.length && after.days.every((day, index) => day === before.days[index])
        && after.handoff.id === before.handoff.id && after.handoff.outcome === before.handoff.outcome && label.snapshot() === draftLabel;
    };
  }, JSON.stringify([owner, listTicket, addLayer, clockState]));
}

function useDigestNavigation({ runtime, state, readListing, screenRef, addRef }: {
  readonly runtime: WorkflowsProps["runtime"];
  readonly state: Listing | undefined;
  readonly readListing: () => Listing;
  readonly screenRef: RefObject<HTMLDivElement | null>;
  readonly addRef: RefObject<HTMLDivElement | null>;
}) {
  const digestRef = useRef<HTMLElement>(null);
  const digest = useDigestSchedules(runtime).state;
  const owner = state?.owner;
  const place = state?.place;
  const digestReady = place?.tag === "ListingDigests" && place.adding && place.result === 0 && digest !== undefined
    && digest.owner === owner && readyDigest(digest);
  const digestLayer = digestReady ? digest.editing ? digestDraftLayer : digestListLayer : undefined;
  const mayOpenDigest = place?.tag === "ListingAdd" && owner !== undefined && owner > 0 && digest?.owner === owner && !digest.open;
  const readDigest = () => runtime.runSync(Effect.flatMap(DigestMachine, (machine) => machine.get()));
  const bindDigestOpen = (button: HTMLButtonElement | null) => {
    if (!button || !mayOpenDigest) return;
    return suiteScreenDestination(button, () => {
      const source = readListing();
      const before = readDigest();
      const frame = screenRef.current;
      if (!frame?.contains(button) || source.place.tag !== "ListingAdd" || source.owner !== owner
        || before.owner !== owner || before.open || before.schedules.ticket !== digest.schedules.ticket) return undefined;
      return (anchor) => {
        const current = readListing();
        const after = readDigest();
        const panel = digestRef.current;
        return anchor === frame && screenRef.current === frame && panel !== null && frame.contains(panel)
          && current.owner === owner && current.place.tag === "ListingDigests" && current.place.adding && current.place.result === 0
          && after.owner === owner && after.schedules.ticket === before.schedules.ticket + 1 && readyDigest(after) && !after.editing;
      };
    }, `${owner}/${digest.schedules.ticket}`);
  };
  const bindDigestBack = (button: HTMLButtonElement | null) => {
    if (!button || !digest || digestLayer !== digestListLayer) return;
    return suiteScreenDestination(button, () => {
      const source = readListing();
      const before = readDigest();
      const frame = screenRef.current;
      const panel = digestRef.current;
      if (!frame?.contains(button) || !panel || !frame.contains(panel) || source.owner !== owner
        || source.place.tag !== "ListingDigests" || !source.place.adding || source.place.result !== 0
        || before.owner !== owner || before.schedules.ticket !== digest.schedules.ticket || !readyDigest(before) || before.editing) return undefined;
      return (anchor) => {
        const current = readListing();
        const addBody = addRef.current;
        return anchor === frame && screenRef.current === frame && !panel.isConnected && addBody !== null && frame.contains(addBody)
          && current.owner === owner && current.place.tag === "ListingAdd";
      };
    }, `${owner}/${digest.schedules.ticket}`);
  };
  return {
    panelRef: digestRef,
    backVisit: digestLayer === digestListLayer ? digest : undefined,
    backCurrent: () => digestLayer === digestListLayer && readDigest() === digest,
    layer: digestLayer,
    ticket: digestReady && !digest.editing ? String(digest.schedules.ticket) : undefined,
    backRef: digestLayer === digestListLayer ? bindDigestBack : undefined,
    open: mayOpenDigest ? { ref: bindDigestOpen, ticket: String(digest.schedules.ticket + 1) } : undefined,
  };
}

// spec/app/workflows/list.md, "From the list the owner can open a row, Add to Workflows, or the digests; Back returns to the same filters"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function useWorkflowBack({
  runtime, state, source, standalone, screenRef, addRef, digest, readListing, rowsSnapshot, definitionSnapshot, automationDetail,
}: {
  readonly runtime: WorkflowsProps["runtime"];
  readonly state: Listing | undefined;
  readonly source: HTMLElement | string | ReturnType<typeof useDigestNavigation>["backVisit"] | null;
  readonly standalone: boolean;
  readonly screenRef: RefObject<HTMLDivElement | null>;
  readonly addRef: RefObject<HTMLDivElement | null>;
  readonly digest: ReturnType<typeof useDigestNavigation>;
  readonly readListing: () => Listing;
  readonly rowsSnapshot: Snapshot;
  readonly definitionSnapshot: DefinitionSnapshot;
  readonly automationDetail: Automations | undefined;
}) {
  const openAddRef = useRef<HTMLButtonElement>(null);
  const backVisit = useMemo(() => source && state ? { state, source, rowsSnapshot, definitionSnapshot, automationDetail } : undefined,
    [source, state, rowsSnapshot, definitionSnapshot, automationDetail]);
  const captureBack = (button: HTMLButtonElement) => {
    const frame = screenRef.current;
    if (!backVisit || !frame) return undefined;
    const { state, source } = backVisit;
    const digests = state.place.tag === "ListingDigests";
    const pane = source instanceof HTMLElement ? source : digests ? digest.panelRef.current : addRef.current;
    if (!pane) return undefined;
    const current = (live: Listing) => live === state && screenRef.current === frame && frame.contains(button)
      && frame.contains(pane) && !pane.querySelector("form") && (standalone || screenControlVisit(button) === backVisit)
      && runtime.runSync(Rows).snapshot() === rowsSnapshot && runtime.runSync(DefinitionWords).snapshot() === definitionSnapshot
      && (!digests || digest.backCurrent())
      && runtime.runSync(Effect.gen(function* () {
        const automation = yield* (yield* AutomationsMachine).get();
        if (automationDetail && (automation !== automationDetail || inFlight(yield* (yield* RecapMachine).get()))) return false;
        return !automation.editing && !automation.review.showing && !(yield* (yield* BuilderMachine).get()).open
          && !(yield* (yield* ClockMachine).get()).open && (yield* (yield* RunSheet).get()).runId === 0;
      }));
    if (!current(readListing())) return undefined;
    const expected = listReadVisit(closePlace(state));
    const arrived = (anchor: Element) => anchor === frame && screenRef.current === frame && !pane.isConnected
      && listReadVisit(readListing()) === expected && runtime.runSync(Rows).snapshot() === rowsSnapshot
      && (digests ? frame.contains(addRef.current) : frame.contains(openAddRef.current)
        && (state.owner === 0 || frame.dataset.alphaWorkflowsRead === expected));
    return { frame, current, arrived };
  };
  const bindDetailBack = (button: HTMLButtonElement | null) =>
    button ? suiteScreenDestination(button, () => captureBack(button)?.arrived, automationDetail ? backVisit : definitionSnapshot.seen) : undefined;
  const screenBack: ComponentProps<typeof AppBack>["screenBack"] = !backVisit ? false : {
    visit: backVisit,
    press: async (button) => {
      const front = seeScreen(button.ownerDocument)?.root;
      const captured = captureBack(button);
      if (!front || !captured || !front.contains(captured.frame)) return false;
      const moved = await runtime.runPromiseExit(Effect.flatMap(Machine, (machine) => machine.send({ type: "closePlace" }, captured.current)));
      if (Exit.isFailure(moved)) return false;
      return { destination: "same-view", confirmed: () => seeScreen(button.ownerDocument)?.root === front
        && front.contains(captured.frame) && captured.arrived(captured.frame) };
    },
  };
  return { openAddRef, bindDetailBack, screenBack };
}

function WorkflowsApprovalsBanner({ count, onReview }: { readonly count: number; readonly onReview?: () => void }) {
  return (
    <div
      role="status"
      data-alpha-workflows-approvals-banner=""
      className="mx-2 mb-2 flex items-center gap-2.5 rounded-tile border border-warn/35 bg-warn/12 px-3.5 py-2.5 text-sm font-medium text-foreground"
    >
      <AlertCircle className="size-4.5 shrink-0 text-warn" aria-hidden />
      <span className="min-w-0 flex-1">{count === 1 ? "1 approval waiting" : `${count} approvals waiting`}</span>
      {onReview !== undefined && (
        <Button variant="secondary" size="sm" className="h-8 shrink-0 rounded-full px-3 text-xs font-semibold" onClick={onReview}>Review</Button>
      )}
    </div>
  );
}

function visibleWorkflowRows(rows: readonly WorkflowRow[], kind: Listing["kind"], status: Listing["status"], query: string) {
  return rows.filter((row) => passes(row.kind, row.on, row.removed, kind, status) && (query === ""
    || row.title.toLocaleLowerCase().includes(query)
    || row.line.toLocaleLowerCase().includes(query)
    || row.summary.toLocaleLowerCase().includes(query)))
    .toSorted((one, other) => Number(other.on) - Number(one.on) || one.title.localeCompare(other.title));
}

function WorkflowsSearchBar({ value, onChange, search }: {
  readonly value: string;
  readonly onChange: (next: string) => void;
  readonly search: ReturnType<typeof suiteListSearch> | undefined;
}) {
  return (
    <div className="relative mx-2 mb-1 flex items-center">
      <Search aria-hidden className="pointer-events-none absolute left-3 size-4 text-muted-foreground" />
      <Input
        type="search"
        {...search?.field}
        aria-label="Search workflows"
        placeholder="Search workflows"
        value={value}
        onChange={(event) => onChange(event.currentTarget.value)}
        className="h-10 rounded-tile bg-secondary pr-9 pl-9 text-sm"
      />
      {value !== "" && (
        <Button
          type="button"
          variant="ghost"
          size="icon"
          {...search?.clear}
          aria-label="Clear search"
          className="absolute right-1 size-8 rounded-full text-muted-foreground hover:text-foreground"
          onClick={() => onChange("")}
        >
          <X className="size-4" aria-hidden />
        </Button>
      )}
    </div>
  );
}

// spec/app/workflows/automations.md, "Story: See my automations"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function useAutomationReading(runtime: WorkflowsProps["runtime"], row: WorkflowRow | undefined, owner: number | undefined, reading: Automations | undefined) {
  const runClosed = useSheet(runtime, (sheet) => sheet?.runId === 0);
  const recapIdle = useRecap(runtime, (recap) => recap !== undefined && !inFlight(recap));
  return runClosed && recapIdle && row && row.kind !== "Routine" && !row.removed && reading && reading.owner === owner && reading.row === row.number
    ? reading : undefined;
}

function AutomationDetail({ runtime, row, owner, waiting, detailRef, reading }: {
  readonly detailRef?: RefCallback<HTMLElement>;
  readonly reading: Automations | undefined;
  readonly runtime: WorkflowsProps["runtime"];
  readonly row: WorkflowRow;
  readonly owner: number;
  readonly waiting: boolean;
}) {
  const sourceOnly = row.kind === "Prompt" && reading?.list.status === "Failed" && !reading.editing;
  return (
    <div ref={detailRef} className="-mx-4 -mt-1 px-6 pt-2">
      <p data-alpha-suite-layer={sourceOnly ? "workflows-automation-detail" : undefined} data-alpha-suite-describe={sourceOnly ? "notice" : undefined}
        className="px-1 text-sm leading-chat text-muted-foreground">{automationSource(row)} · {statusWord(row, waiting)}</p>
      {row.line !== "" && <p className="my-3.75 leading-chat">{detailWhen(row)}</p>}
      {row.summary !== "" && <p className="my-3.75 leading-chat whitespace-pre-wrap break-words">{row.summary}</p>}
      <Automation runtime={runtime} row={row} owner={owner} reading={reading} />
      {row.kind === "Prompt" && <RecapMessages runtime={runtime} row={row} owner={owner} />}
      {row.kind === "Prompt" && <History runtime={runtime} row={row} owner={owner} />}
    </div>
  );
}

/** The owner's workflows, prompts, reminders and schedules, with the last filter choices kept while looking at a row. */
export function Workflows({ runtime, alpha }: WorkflowsProps) {
  const standalone = use(StandaloneView) === "Workflows";
  const { state, can, send } = useMachine(runtime);
  const rowsSnapshot = useStore(runtime.runSync(Rows));
  const pendingApproval = useStore(runtime.runSync(ApprovalWords));
  const definitionSnapshot = useStore(runtime.runSync(DefinitionWords));
  const seen = definitionSnapshot.seen;
  const clockOpenerRef = useRef<HTMLButtonElement>(null);
  const clockPanelRef = useRef<HTMLDivElement>(null);
  const filterOpenerRef = useRef<HTMLButtonElement>(null);
  const screenRef = useRef<HTMLDivElement>(null);
  const [detailPane, setDetailPane] = useState<HTMLElement | null>(null);
  const addRef = useRef<HTMLDivElement>(null);
  const proposedReadRef = useRef<PendingListRead | undefined>(undefined);
  const automations = useAutomations(runtime, selectAutomations, shallow).state;
  const workflowFiles = useWorkflow(runtime, selectWorkflowFiles).state;
  const approval = useApprovals(runtime, selectApproval, shallow).state;
  const editingAutomation = automations?.editing;
  const editingWorkflow = useBuilder(runtime, selectBuilding).state;
  const clock = useClock(runtime);
  const hasClock = clockAvailable();
  const openClock = { type: "openClock", available: hasClock } as const;
  const showClock = (event: MouseEvent<HTMLButtonElement>) => {
    if (!clock.can(openClock)) return;
    clockOpenerRef.current = event.currentTarget;
    void clock.send(openClock);
  };
  const [more, setMore] = useState(false);
  const [searchQuery, setSearchQuery] = useState("");
  const owner = state?.owner;
  const kind = state?.kind;
  const status = state?.status;
  const snapshot = useMemo(
    () => owner !== undefined && status !== undefined && rowsSnapshot.owner === owner
      ? shownUnder(rowsSnapshot, status)
      : undefined,
    [rowsSnapshot, owner, status],
  );
  const trimmedSearch = searchQuery.trim().toLocaleLowerCase();
  const rows = useMemo(
    () => kind !== undefined && status !== undefined && snapshot !== undefined
      ? visibleWorkflowRows(snapshot.rows, kind, status, trimmedSearch)
      : [],
    [snapshot, kind, status, trimmedSearch],
  );
  const isWaiting = useCallback((row: WorkflowRow) => state !== undefined && approval?.approval === "Waiting" && approval.owner === state.owner
    && pendingApproval?.owner === state.owner && pendingApproval.number === approval.digest && pendingApproval.run.workflowId === row.id, [state, approval, pendingApproval]);
  const waitingRows = useMemo(() => (snapshot?.rows ?? []).filter((row) => isWaiting(row)), [snapshot, isWaiting]);
  const waitingCount = waitingRows.length > 0 ? waitingRows.length
    : state !== undefined && approval?.approval === "Waiting" && approval.owner === state.owner ? 1 : 0;
  const canToggleRow = (row: WorkflowRow) => state !== undefined && state.list.status === "Loaded" && !row.removed
    && !definitionSnapshot.toggling.has(row.number) && (row.kind === "Routine" ? workflowFiles : row.kind === "Prompt" ? automations?.files === true : false);
  const dispatch = useCallback((event: Event) => { if (can(event)) void send(event); }, [can, send]);
  const place = state?.place;
  const selected = place?.tag === "ListingDetail" ? snapshot?.rows.find((row) => row.number === place.row) : undefined;
  const title = selected?.title ?? (place?.tag === "ListingAdd" ? "Add to Workflows" : place?.tag === "ListingDigests"
    ? place.result === 0 ? "Scheduled digests" : "Digest" : "Workflows");
  const openDigests: Event = { type: "openDigests" };
  const filter = { type: "openFilters" } as const;
  const add = { type: "openAdd" } as const;
  const listing = place?.tag === "ListingRows" || place === undefined;
  const addLayer = more ? "workflows-add-more" : "workflows-add";
  const readListing = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const digest = useDigestNavigation({ runtime, state, readListing, screenRef, addRef });
  const readVisit = standalone && state && listing && canReadList(state) ? listReadVisit(state) : undefined;
  const filterVisit = standalone && state?.place.tag === "ListingRows" && canDismissFilters(state) ? listReadVisit(state) : undefined;
  const bindFilterClose = (button: HTMLButtonElement | null) =>
    bindWorkflowFilterClose(button, filterVisit, readListing, screenRef, filterOpenerRef);
  const listPainted = state && listing && !state.sheet && state.list.status === "Loaded"
    && snapshot?.rows.length === state.count ? listReadVisit(state) : undefined;
  const rowVisit = useMemo(() => !standalone || listPainted === undefined ? undefined : { stamp: listPainted, source: rowsSnapshot, rows, searchQuery },
    [standalone, listPainted, rowsSnapshot, rows, searchQuery]);
  const search = rowVisit && suiteListSearch({
    layer: "workflows-list", visit: rowVisit, query: searchQuery, change: setSearchQuery,
    current: () => readListing() === state && runtime.runSync(Rows).snapshot() === rowsSnapshot,
  });
  const read = (source: RefreshSource) => {
    const proposed = proposedReadRef.current?.source === source ? proposedReadRef.current : undefined;
    proposedReadRef.current = undefined;
    void runtime.runPromiseExit(refresh({ source, visit: proposed ? readVisit : undefined })).then((result) => {
      if (proposed && Exit.isSuccess(result)) proposed.ticket = result.value;
    });
  };
  const bindListRead = (button: HTMLButtonElement | null, source: RefreshSource) =>
    bindWorkflowsListRead({ button, source, readVisit, readListing, screenRef, proposedReadRef });
  const readClock = () => runtime.runSync(Effect.flatMap(ClockMachine, (machine) => machine.get()));
  const clockState = clock.state;
  const mayOpenClock = standalone && place?.tag === "ListingAdd" && !editingAutomation && !editingWorkflow
    && hasClock && clockState !== undefined && !clockState.open && clock.can(openClock);
  const bindClockOpen = (button: HTMLButtonElement | null) => bindWorkflowClockOpen({
    button, mayOpenClock, owner, listTicket: state?.list.ticket, addLayer, clockState, readClock, readListing,
    screenRef, addRef, clockPanelRef, clockOpenerRef,
  });
  const mayCloseClock = standalone && place?.tag === "ListingAdd" && !editingAutomation && !editingWorkflow
    && clockState?.open === true && clockState.clock && clockState.history.status === "Loaded"
    && !clockState.review.showing && !clockBusy(clockState);
  const clockAddCurrent = () => {
    const frame = screenRef.current;
    const add = addRef.current;
    const opener = clockOpenerRef.current;
    const listing = readListing();
    return frame !== null && add !== null && opener !== null && frame.isConnected && frame.contains(add) && add.contains(opener)
      && listing.owner === owner && listing.place.tag === "ListingAdd" && listing.list.ticket === state?.list.ticket;
  };
  const bindClockClose = (button: HTMLButtonElement | null) => bindWorkflowClockClose({
    button, mayCloseClock, runtime, owner, listTicket: state?.list.ticket, addLayer, clockState, readClock, readListing,
    screenRef, addRef, clockOpenerRef,
  });
  // spec/app/workflows/list.md, "From the list the owner can open a row, Add to Workflows, or the digests; Back returns to the same filters"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  const unobstructed = state !== undefined && !state.sheet && !editingWorkflow && !automations?.reviewing && !clockState?.open;
  const idle = unobstructed && !editingAutomation;
  const detailRow = unobstructed && selected !== undefined && state.list.status === "Loaded" && !isWaiting(selected) && !definitionSnapshot.toggling.has(selected.number);
  const reading = useAutomationReading(runtime, standalone && detailRow ? selected : undefined, owner, automations?.detail);
  const automationDetail = reading?.present && free(reading) ? reading : undefined;
  const detailRef = idle && detailRow
    && (selected.kind === "Routine"
      ? seen?.row === selected.number && seen.workflow.id === selected.id && seen.workflow.versionId === selected.record.versionId
      : !standalone || automationDetail !== undefined) ? setDetailPane : undefined;
  const source = place?.tag === "ListingDetail" ? detailRef && detailPane
    : place?.tag === "ListingDigests" ? digest.backVisit
    : place?.tag === "ListingAdd" && (state?.list.status === "Loaded" || owner === 0) ? addLayer : undefined;
  const detail = standalone && detailRef !== undefined && detailPane !== null;
  const { openAddRef, bindDetailBack, screenBack } = useWorkflowBack({
    runtime, state, source: idle ? source : undefined, standalone, screenRef, addRef, digest, readListing, rowsSnapshot, definitionSnapshot, automationDetail,
  });
  const layer = listing ? "workflows-list" : detail ? "workflows-detail" : place?.tag === "ListingAdd" && !editingAutomation
    ? editingWorkflow ? "workflows-step-draft" : addLayer : digest.layer;
  const backLayer = layer === "workflows-step-draft" || layer === digestListLayer ? addLayer : layer === addLayer || detail ? "workflows-list" : undefined;
  const screen = (
    <Screen ref={screenRef} title={title} detail={!listing} inert={clock.state?.open === true} data-alpha-suite-layer={layer}
      screenScrollport={selected?.kind === "Routine"}
      data-alpha-workflows-read={listPainted}
      data-alpha-workflows-run-pane={detail && selected?.kind === "Routine" ? "" : undefined}
      data-alpha-suite-ready={digest.ticket}
      data-alpha-suite-describe={digest.layer !== undefined || detail ? "" : undefined}
      leading={<AppBack alpha={alpha} firstPage={listing} label={detail ? "Back to workflows" : undefined} thinDestination={backLayer}
        screenBack={listing ? undefined : screenBack} ref={detail ? bindDetailBack : digest.backRef} />}
      className={listing ? launcherHeader.list : selected?.kind === "Routine" ? launcherHeader.routine : launcherHeader.page}
      actions={<>
      {place?.tag === "ListingRows" && <Button ref={openAddRef} variant="ghost" size="icon" aria-label="Add to Workflows" data-alpha-suite-control={addLayer} disabled={!can(add)} className="in-data-[alpha-launcher]:size-11! in-data-[alpha-launcher]:min-w-11!" onClick={() => dispatch(add)}><Plus aria-hidden /></Button>}
      {selected?.kind === "Prompt" && state && <AutomationPower runtime={runtime} row={selected} owner={state.owner} />}
      {selected?.kind === "Routine" && state && !editingWorkflow && <WorkflowPower runtime={runtime} row={selected} owner={state.owner} />}
    </>} {...(selected?.kind === "Routine" ? { titleControl: <span className="grow" /> } : {})}>
      {state === undefined && <Spinner aria-label="Refreshing workflows" />}
      {state !== undefined && place?.tag === "ListingRows" && <>
        {waitingCount > 0 && (
          <WorkflowsApprovalsBanner
            count={waitingCount}
            onReview={waitingRows[0] !== undefined && can({ type: "openRow", row: waitingRows[0].number })
              ? () => dispatch({ type: "openRow", row: waitingRows[0].number }) : undefined}
          />
        )}
        {state.owner > 0 && <WorkflowsSearchBar search={search} value={searchQuery} onChange={setSearchQuery} />}
        <div className="mx-2 flex min-h-12 items-center justify-between gap-3">
          <Button ref={filterOpenerRef} variant="ghost" className="h-12 min-w-0 gap-1.5 rounded-lg px-0 text-sm font-normal" aria-label="Filter workflows"
            aria-haspopup="dialog" data-alpha-suite-control="workflows-filters" disabled={!can(filter)} onClick={() => dispatch(filter)}>
            {listLabel(state.kind, state.status)}<ChevronDown aria-hidden className="size-4" />
          </Button>
          {(state.list.status === "Loaded" || state.owner === 0) && <span aria-label={`${rows.length} ${rows.length === 1 ? "item" : "items"}`} className="shrink-0 text-label text-muted-foreground tabular-nums">{rows.length}</span>}
        </div>
        {(state.list.status === "Loading" || (state.owner > 0 && state.list.status === "Idle")) && (
          <div role="status" className="mx-2 flex items-center gap-2 px-1 text-sm text-muted-foreground">
            <Spinner size="sm" aria-hidden /><span className="sr-only">Refreshing workflows…</span>
          </div>
        )}
        {state.owner === 0 && <EmptyState icon={<Workflow />} title={remoteConnection} />}
        {state.list.status === "Failed" && state.owner > 0 && (
          <div className="mx-2 flex items-center gap-2 px-1 text-sm text-muted-foreground" role="status" data-alpha-workflows-read-failed="">
            <Info aria-hidden className="size-4" /><span>Couldn’t load</span>
            <Button variant="ghost" size="icon" aria-label="Retry workflows" data-alpha-suite-control={readVisit ? "workflows-list" : undefined}
              ref={readVisit ? (button) => bindListRead(button, "Retry") : undefined} onClick={() => read("Retry")}><Repeat aria-hidden /></Button>
          </div>
        )}
        {snapshot?.problems.map((source) => <p key={source} role="alert" className="mx-2 px-1 text-sm leading-chat">
          {problemWords[source]} unavailable
        </p>)}
        {state.list.status === "Loaded" && rows.length === 0 && (
          <EmptyState
            icon={<Workflow />}
            title={!state.complete ? "Couldn’t load" : trimmedSearch !== "" ? "No matches" : state.status === "Removed" ? "No removed workflows" : state.kind === "AllKinds" && state.status === "AnyStatus" ? "No workflows" : "No matches"}
          >
            {trimmedSearch !== "" ? <Button {...search?.clear} variant="secondary" size="sm" onClick={() => setSearchQuery("")}>Clear search</Button>
              : state.complete && state.kind === "AllKinds" && state.status === "AnyStatus" && can(add)
                ? <Button size="sm" onClick={() => dispatch(add)}>Create workflow</Button> : null}
          </EmptyState>
        )}
        {rows.length > 0 && <ul aria-label="Workflows" className="mx-2">
          {rows.map((row, position) => <WorkflowListRow
            key={row.number}
            visit={rowVisit}
            position={position}
            runtime={runtime}
            owner={state.owner}
            row={row}
            waiting={isWaiting(row)}
            canToggle={canToggleRow(row)}
            dispatch={dispatch}
          />)}
        </ul>}
        <Filters listing={state} can={can} send={dispatch} refresh={() => read("Filters")}
          refreshRef={readVisit && state.sheet ? (button) => bindListRead(button, "Filters") : undefined}
          closeRef={filterVisit === undefined ? undefined : bindFilterClose}
          restoreFocus={() => filterOpenerRef.current?.focus()} />
      </>}
      {state?.owner === 0 && place?.tag === "ListingAdd" && (
        <SignedOutAddOptions addRef={addRef} hasClock={hasClock} bindClockOpen={mayOpenClock ? bindClockOpen : undefined}
          showClock={showClock} onPhoneReminder={() => void runtime.runPromiseExit(newPhoneReminder())} />
      )}
      {state !== undefined && state.owner > 0 && place?.tag === "ListingAdd" && <div ref={addRef} className={cn(inset, "gap-0.5")}>
        {!editingWorkflow && <Automation runtime={runtime} owner={state.owner} addLayer={standalone ? addLayer : undefined} />}
        {!editingAutomation && !editingWorkflow && <>
          {can(openDigests) && <WorkflowChoice label="Scheduled digest" icon={<Sun />} ref={digest.open?.ref}
            data-alpha-suite-control={digest.open ? digestListLayer : undefined}
            data-alpha-suite-ready={digest.open?.ticket} onClick={() => dispatch(openDigests)} />}
          {hasClock && <WorkflowChoice label="Alarm" icon={<ClockIcon />} aria-label="Clock alarms" aria-haspopup="dialog" onClick={showClock}
            ref={mayOpenClock ? bindClockOpen : undefined} data-alpha-suite-control={mayOpenClock ? workflowsClockLayer : undefined} />}
          <button type="button" aria-expanded={more} data-alpha-suite-control={more ? "workflows-add" : "workflows-add-more"} onClick={() => setMore(!more)}
            className={cn(focusRing, "min-h-11 py-2.5 text-left text-lg text-muted-foreground")}>{more ? "Fewer options" : "More options"}</button>
        </>}
        {!editingAutomation && <Authoring runtime={runtime} owner={state.owner} offered={more} standalone={standalone} />}
        {!editingAutomation && !editingWorkflow && more && (
          <WorkflowChoice label="Phone reminder" icon={<Phone />} onClick={() => void runtime.runPromiseExit(newPhoneReminder())} />
        )}
      </div>}
      {state && place?.tag === "ListingDigests" && <Digests runtime={runtime} owner={state.owner} result={place.result} panelRef={digest.panelRef} thin={digest.layer !== undefined}
        notice={place.notice.runId === "" ? undefined : place.notice}
        onResult={(result) => dispatch({ type: "openDigestResult", result })} />}
      {place?.tag === "ListingDetail" && (selected === undefined || state === undefined
        ? <EmptyState icon={<Workflow />} title="Not found" />
        : selected.kind === "Routine"
          ? <History runtime={runtime} row={selected} owner={state.owner} editing={editingWorkflow === true} detailRef={detailRef}
              editSteps={(version, ready) => <Authoring runtime={runtime} owner={state.owner} standalone={standalone}
                edit={{ row: selected.number, version, workflowId: selected.id, versionId: seen?.workflow.versionId,
                  readOnly: savedDraftOnly(selected.removed, seen?.workflow) }}
                offered={ready && state.list.status === "Loaded" && !definitionSnapshot.toggling.has(selected.number)
                  && seen?.row === selected.number && seen.version === version && seen.workflow.id === selected.id
                  && !seen.workflow.hostedDigest} />} />
          : <AutomationDetail detailRef={detailRef} runtime={runtime} row={selected} owner={state.owner} waiting={isWaiting(selected)} reading={reading} />)}
    </Screen>
  );
  return (
    <div className="relative flex min-h-0 flex-1 flex-col">
      {screen}
      {clock.state?.open && <ClockPage runtime={runtime} panelRef={clockPanelRef} restoreFocus={() => clockOpenerRef.current?.focus()}
        thinClose={mayCloseClock ? { destination: addLayer, bind: bindClockClose, current: clockAddCurrent } : undefined} />}
    </div>
  );
}
