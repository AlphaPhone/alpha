// spec/app/digests/index.md, "Story: See my digests"; spec/app/digests/schedules.md, "Story: Keep my digest schedules"
import { Effect, Exit } from "effect";
import { type RefObject, useRef, useState, useSyncExternalStore } from "react";
import { digestSourceState, digestStatusLabel, digestSummaryText, digestTemplateName, missedRunNowOffers } from "@elizaos/plugin-workflow-client";
import { Alert, Button, ConfirmDialog, EmptyState, Input, ListRow, Spinner, StatusDot, Switch } from "@repo/ui";
import { CalendarDays, ChevronRight, Plus, Sparkles, Sun } from "lucide-react";
import { useMachine as useDigestDelivery } from "../../gen/app__digests.react.ts";
import { useMachine } from "../../gen/app__digests__schedules.react.ts";
import { Machine } from "../../gen/app__digests__schedules.effect.vibe";
import { type Change, type Event, type Schedules, type Template, canPickTemplate, canSetTime as canSetDigestTime, free } from "../../gen/app__digests__schedules.ts";
import { canFile } from "../../gen/app__workflows__request.ts";
import { bindScreenFill } from "../assistant/screen-dom.ts";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { type DigestNoticeIdentity, sameDigestNoticeResult } from "../platform/index.vibe";
import { setBrowserDigestChecks } from "./browser-digests.vibe";
import { askAboutNativeDigest, digestQuestionExcerpt, enableDigestNotifications, NativeDigestPanel, setNativeDigestChecks } from "./native-digests.vibe";
import { DigestWords, newDigest, pickDigestSource } from "./digests.vibe";
import { workflowTimeEdit } from "./when.ts";

interface DigestsProps extends Pick<Shown<Resident | Machine | DigestWords>, "runtime"> {
  readonly owner: number;
  readonly result: number;
  readonly panelRef: RefObject<HTMLElement | null>;
  readonly thin: boolean;
  readonly notice: DigestNoticeIdentity | undefined;
  readonly onResult: (number: number) => void;
}

interface NotificationRequest {
  readonly owner: number;
  readonly lease: string;
  readonly status: "requesting" | "refused";
}

export const digestListLayer = "workflows-digests";
export const digestDraftLayer = "workflows-digest-draft";

export function readyDigest(state: Schedules): boolean {
  return free(state) && state.row === 0 && canFile(state.runNow);
}

const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
const shortDate = new Intl.DateTimeFormat(undefined, { dateStyle: "medium" });
const formatAt = (value: string | number) => {
  const ms = typeof value === "number" ? value : Date.parse(value);
  return Number.isFinite(ms) ? dateTime.format(ms) : "";
};
const formatDay = (value: string | number) => {
  const ms = typeof value === "number" ? value : Date.parse(value);
  return Number.isFinite(ms) ? shortDate.format(ms) : "";
};

function DigestResultView({ runtime, owner, result, notice, results, lease, canAskAbout }: {
  readonly runtime: DigestsProps["runtime"];
  readonly owner: number;
  readonly result: number;
  readonly notice: DigestNoticeIdentity | undefined;
  readonly results: ReadonlyArray<Parameters<typeof sameDigestNoticeResult>[0] & Parameters<typeof digestQuestionExcerpt>[0] & Parameters<typeof digestSummaryText>[0] & { readonly cursor: number; readonly status: Parameters<typeof digestStatusLabel>[0]; readonly scheduledAt: string }>;
  readonly lease: string | undefined;
  readonly canAskAbout: boolean;
}) {
  const selected = results.find((entry) => entry.cursor === result && (notice === undefined || sameDigestNoticeResult(entry, notice)));
  if (selected === undefined) return <EmptyState icon={<Sun />} title="Unavailable" />;
  const canAsk = lease !== undefined && digestQuestionExcerpt(selected) !== undefined && canAskAbout;
  return <section aria-label="Digest result" className="flex flex-col gap-4">
    <p className="text-sm text-muted-foreground tabular-nums">{digestStatusLabel(selected.status)} · {formatAt(selected.scheduledAt)}</p>
    <div className="rounded-tile bg-secondary p-4 whitespace-pre-wrap break-words">{digestSummaryText(selected)}</div>
    {canAsk && <Button variant="secondary" className="self-start" onClick={() => void runtime.runPromiseExit(askAboutNativeDigest(owner, lease, selected))}>
      <Sparkles aria-hidden />Ask Alpha
    </Button>}
  </section>;
}

function useDigestNotifications(runtime: DigestsProps["runtime"], owner: number, lease: string | undefined) {
  const [notificationRequest, setNotificationRequest] = useState<NotificationRequest>();
  const request = notificationRequest?.owner === owner && notificationRequest.lease === lease ? notificationRequest : undefined;
  const enableNotifications = () => {
    if (lease === undefined) return;
    const attempt: NotificationRequest = { owner, lease, status: "requesting" };
    setNotificationRequest(attempt);
    void runtime.runPromiseExit(enableDigestNotifications(owner, lease)).then((answer) => {
      const requested = Exit.isSuccess(answer) && answer.value;
      setNotificationRequest((current) => current !== attempt ? current : requested ? undefined : { ...attempt, status: "refused" });
    });
  };
  return { request, enableNotifications };
}

/** Scheduled digests and the exact results already kept from the owner's agent. */
export function Digests({ runtime, owner, result, panelRef, thin, notice, onResult }: DigestsProps) {
  const model = useMachine(runtime);
  const delivery = useDigestDelivery(runtime);
  const native = runtime.runSync(NativeDigestPanel);
  const panel = useSyncExternalStore(native.subscribe, native.snapshot, native.snapshot);
  const digestWords = runtime.runSync(DigestWords);
  const digestSnapshot = useSyncExternalStore(digestWords.subscribe, digestWords.snapshot, digestWords.snapshot);
  const [revision, setRevision] = useState(0);
  const editorRef = useRef<HTMLDivElement>(null);
  const nativeState = panel.owner === owner ? panel.delivery : undefined;
  const { request, enableNotifications } = useDigestNotifications(runtime, owner, nativeState?.lease);
  const state = model.state;
  if (!state || state.owner !== owner) return <Spinner aria-label="Reading scheduled digests" />;
  const home = digestSnapshot.view.owner === owner ? digestSnapshot.view : { owner: 0, loops: [], sources: [], results: [], partial: false, capable: false };
  const results = native.available ? nativeState?.rows ?? [] : home.results;
  if (result > 0) {
    return <DigestResultView runtime={runtime} owner={owner} result={result} notice={notice} results={results}
      lease={nativeState?.lease} canAskAbout={delivery.can({ type: "askAbout", owner, result, retained: true })} />;
  }
  const unavailable = state.schedules.status === "Failed";
  const mode = delivery.state?.owner === owner &&
    (delivery.state.checks === "ResultChecks" ||
      (delivery.state.checks === "BackgroundChecks" && nativeState?.support === "nativeScheduled")) ? delivery.state : undefined;
  const background = mode ? { type: "setBackground", on: !mode.background.on } as const : undefined;
  const android = mode?.checks === "BackgroundChecks";
  const backgroundLabel = android ? "Background checks" : "Live checks";
  const changeBackground = (on: boolean) => {
    if (android && nativeState !== undefined) void runtime.runPromiseExit(setNativeDigestChecks(owner, on, nativeState.lease));
    else if (!android) void runtime.runPromiseExit(setBrowserDigestChecks(owner, on));
  };
  const zone = digestSnapshot.zoneOwner === owner ? digestSnapshot.zone : "";
  const now = digestSnapshot.observedAt;
  const sources = home.sources.filter(({ record }) => digestSourceState(record, now) === "current");
  const selection = home.loops.find((item) => item.number === state.row)?.record;
  const chosen = home.sources.find((item) => item.number === state.draft.source)?.record;
  const selectedSource = selection === undefined ? undefined : home.sources.find((item) => item.record.id === selection.spec.sourceId)?.record;
  const selectedSourceFresh = selectedSource !== undefined && digestSourceState(selectedSource, now) === "current";
  const missedOffers = missedRunNowOffers(results, home.loops.map((item) => item.record), home.sources.map((item) => item.record), now);
  const hasMissedOffer = selection !== undefined && !home.partial && results.some((entry) =>
    entry.workflowId === selection.id && entry.cursor === state.missed && missedOffers.has(entry.runId));
  const newerThanMissed = !hasMissedOffer;
  const time = `${String(state.draft.when.hour).padStart(2, "0")}:${String(state.draft.when.minute).padStart(2, "0")}`;
  const tell = (event: Event) => { if (model.can(event)) void model.send(event); };
  const revise = () => setRevision((current) => current + 1);
  const editDraft = (event: Extract<Event, { type: "pickTemplate" | "setTime" }>) => {
    if (!model.can(event)) return;
    revise();
    void model.send(event);
  };
  const review = (wanted: Change): Event => ({ type: "reviewChange", wanted });
  const timeEnabled = model.can({ type: "setTime", hour: state.draft.when.hour, minute: state.draft.when.minute });
  const thinEditor = thin && state.editing;
  const read = () => runtime.runSync(Effect.flatMap(Machine, (machine) => machine.get()));
  const samePanel = (current: Schedules) => current.owner === owner && current.schedules.ticket === state.schedules.ticket && readyDigest(current);
  const source = `${owner}/${state.schedules.ticket}/${revision}`;
  const bindEditor = (button: HTMLButtonElement | null, open: boolean) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const before = read();
      const panel = panelRef.current;
      const editor = editorRef.current;
      if (!panel?.contains(button) || !samePanel(before) || before.editing === open
        || (open ? editor !== null : !editor?.contains(button))) return undefined;
      return (anchor) => {
        const after = read();
        const currentEditor = editorRef.current;
        return panelRef.current === panel && anchor.contains(panel) && samePanel(after) && after.editing === open
          && (open ? currentEditor !== null && panel.contains(currentEditor) : currentEditor === null && editor?.isConnected === false);
      };
    }, source);
  };
  const bindTemplate = (button: HTMLButtonElement | null, template: Template) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const before = read();
      const editor = editorRef.current;
      if (!editor?.contains(button) || !samePanel(before) || !canPickTemplate(before, template)) return undefined;
      return (anchor) => {
        const after = read();
        return editorRef.current === editor && anchor.contains(editor) && editor.contains(button) && samePanel(after)
          && after.editing && after.draft.template === template && button.getAttribute("aria-pressed") === "true";
      };
    }, `${source}/${template}`);
  };
  const bindTime = (input: HTMLInputElement | null) => {
    if (!input) return;
    return bindScreenFill(input, (value) => {
      const event = workflowTimeEdit(value);
      const before = read();
      const editor = editorRef.current;
      if (!event || !editor?.contains(input) || !samePanel(before) || !canSetDigestTime(before, event.hour, event.minute)) return undefined;
      return {
        apply: () => editDraft(event),
        confirmed: () => {
          const after = read();
          return editorRef.current === editor && editor.contains(input) && input.value === value && samePanel(after) && after.editing
            && after.draft.template === before.draft.template && after.draft.source === before.draft.source && after.draft.when.zone === before.draft.when.zone
            && after.draft.when.hour === event.hour && after.draft.when.minute === event.minute;
        },
      };
    });
  };
  const titles: Record<Change, string> = { Create: "Schedule digest", Pause: "Pause", Resume: "Resume", Remove: "Remove" };
  return <section ref={panelRef} className="flex flex-col gap-4">
    {state.schedules.status === "Loading" && <Spinner aria-label="Reading scheduled digests" className="self-center" />}
    {unavailable && <Alert variant="warn" role="status">Couldn’t load digests</Alert>}
    {home.partial && <Alert variant="warn" role="status">Partially loaded</Alert>}
    {home.capable && mode && background && (
      <>
        <label className="flex items-center justify-between gap-3">
          {backgroundLabel}
          <Switch aria-label={backgroundLabel} checked={mode.background.on} disabled={!delivery.can(background)}
            onCheckedChange={changeBackground} />
        </label>
        {mode.background.attempt.outcome === "Refused" && <Alert role="status" variant="warn">Couldn’t save</Alert>}
      </>
    )}
    {nativeState !== undefined && !nativeState.noticesAllowed && <>
      <Button variant="secondary" className="self-start" disabled={request?.status === "requesting"}
        onClick={enableNotifications}>Enable digest notifications</Button>
      {request?.status === "refused" && <Alert role="status" variant="warn">Notifications denied</Alert>}
    </>}
    {state.schedules.status === "Loaded" && !home.capable && <EmptyState title="Digests unavailable" icon={<Sun />} />}
    {home.loops.length > 0 && <ul aria-label="Digest schedules" className="divide-y divide-border">
      {home.loops.map(({ number, record: loop }) => {
        const status = loop.sourceState === "expired" ? { dot: "warn" as const, label: "Expired" }
          : loop.sourceState === "revoked" ? { dot: "warn" as const, label: "Revoked" }
          : loop.active ? { dot: "ok" as const, label: "Active" }
          : { dot: "off" as const, label: "Paused" };
        return <li key={loop.id}>
          <ListRow leading={<CalendarDays />} title={loop.name || digestTemplateName(loop.spec.template)}
            detail={`${loop.spec.localTime} · ${loop.spec.timeZone}`}
            selected={state.row === number}
            {...(model.can({ type: "focusSchedule", row: number }) ? { onClick: () => tell({ type: "focusSchedule", row: number }) } : {})}
            trailing={<StatusDot status={status.dot} label={status.label} showLabel />} />
        </li>;
      })}
    </ul>}
    {home.sources.length > 0 && <ul aria-label="Digest sources" className="divide-y divide-border">
      {home.sources.map(({ record: source }) => <li key={source.id}>
        <ListRow leading={<CalendarDays />} title={source.label} detail={source.kind}
          trailing={source.revoked ? <StatusDot status="warn" label="Revoked" showLabel /> : <span className="text-caption text-muted-foreground tabular-nums">{formatDay(source.expiresAt)}</span>} />
      </li>)}
    </ul>}
    {selection && !home.partial && <div className="flex flex-wrap gap-2">
      {(["Pause", "Resume", "Remove"] as const).map((action) => model.can(review(action))
        ? <Button key={action} variant="secondary" onClick={() => tell(review(action))}>{titles[action]}</Button>
        : null)}
      {model.can({ type: "reviewRunNow", fresh: selectedSourceFresh, newer: newerThanMissed }) && (
        <Button data-story='spec/app/digests/schedules.md, "Story: Run a missed digest"' data-quint="reviewRunNow"
          onClick={() => tell({ type: "reviewRunNow", fresh: selectedSourceFresh, newer: newerThanMissed })}>Run missed digest</Button>
      )}
    </div>}
    {!home.partial && sources.length > 0 && model.can({ type: "openEditor", zone: 0 }) && (
      <Button data-alpha-suite-control={thin ? digestDraftLayer : undefined} ref={thin ? (button) => bindEditor(button, true) : undefined}
        onClick={() => void runtime.runPromiseExit(newDigest())}><Plus aria-hidden />Schedule digest</Button>
    )}
    {state.editing && <div ref={editorRef} data-alpha-draft-revision={thinEditor ? revision : undefined} className="flex flex-col gap-3 rounded-tile bg-secondary p-4">
      <div className="flex flex-wrap gap-2">
        {(["Morning", "Evening"] as const).filter((one) => one === "Morning" || state.evening).map((template) => {
          const pick = { type: "pickTemplate", template } as const;
          const offersTemplate = thinEditor && model.can(pick);
          return (
            <Button key={template} variant={state.draft.template === template ? "primary" : "outline"} aria-pressed={state.draft.template === template}
              data-alpha-suite-control={offersTemplate ? digestDraftLayer : undefined} ref={offersTemplate ? (button) => bindTemplate(button, template) : undefined}
              disabled={state.draft.template !== template && !model.can(pick)} onClick={() => editDraft(pick)}>{template}</Button>
          );
        })}
      </div>
      <label className="grid gap-1 text-sm">Time in {zone}
        <Input type="time" value={time} disabled={!timeEnabled} aria-label={thinEditor ? "Time" : undefined}
          data-alpha-suite-control={thinEditor ? "" : undefined} data-screen-value-withheld={thinEditor ? "" : undefined} ref={thinEditor ? bindTime : undefined}
          onChange={(event) => {
            const edit = workflowTimeEdit(event.currentTarget.value);
            if (edit) editDraft(edit);
        }} />
      </label>
      <fieldset className="divide-y divide-border">
        <legend className="text-sm">Source</legend>
        {sources.map(({ number, record }) => {
          const pick = { type: "pickSource", source: number, fresh: true } as const;
          return (
            <ListRow key={number} title={record.label} selected={number === state.draft.source}
              {...(model.can(pick) ? { onClick: () => { revise(); void runtime.runPromiseExit(pickDigestSource(number)); } } : {})} />
          );
        })}
      </fieldset>
      <div className="flex gap-2">
        {model.can(review("Create")) && <Button onClick={() => tell(review("Create"))}>Review</Button>}
        <Button variant="outline" disabled={!model.can({ type: "closeEditor" })}
          data-alpha-suite-control={thinEditor ? digestListLayer : undefined} ref={thinEditor ? (button) => bindEditor(button, false) : undefined}
          onClick={() => tell({ type: "closeEditor" })}>Cancel</Button>
      </div>
    </div>}
    {state.change.live && <Spinner aria-label="Saving the schedule" />}
    {state.change.attempt.outcome === "Refused" && !state.change.offered && <Alert role="status" variant="warn">Not saved</Alert>}
    {model.can({ type: "checkChange" }) && <Alert role="status" variant="warn">
      Change unconfirmed
      <Button size="sm" variant="secondary" onClick={() => tell({ type: "checkChange" })}>Check change</Button>
    </Alert>}
    {(model.can({ type: "retry" }) || model.can({ type: "discard" }) || model.can({ type: "letGo" })) && (
      <div className="flex flex-wrap gap-2">
        {model.can({ type: "retry" }) && <Button variant="secondary" onClick={() => tell({ type: "retry" })}>Try again</Button>}
        {model.can({ type: "discard" }) && <Button variant="ghost" onClick={() => tell({ type: "discard" })}>Discard</Button>}
        {model.can({ type: "letGo" }) && <Button variant="secondary" onClick={() => tell({ type: "letGo" })}>Allow a different change</Button>}
      </div>
    )}
    {state.runNow.attempt.outcome === "Refused" && selection && state.missed === state.occurrence && (
      <Alert role="status" variant="warn">The missed digest could not run. Check the schedule and source.</Alert>
    )}
    {state.runNow.live && <Spinner aria-label="Running missed digest" />}
    {model.can({ type: "checkRunNow" }) && <Alert role="status" variant="warn">
      Run unconfirmed
      <Button size="sm" variant="secondary" onClick={() => tell({ type: "checkRunNow" })}>Check run</Button>
    </Alert>}
    {(model.can({ type: "resendRunNow" }) || model.can({ type: "letGoRunNow" })) && (
      <div className="flex flex-wrap gap-2">
        {model.can({ type: "resendRunNow" }) && <Button variant="secondary" onClick={() => tell({ type: "resendRunNow" })}>Send again</Button>}
        {model.can({ type: "letGoRunNow" }) && <Button variant="secondary" onClick={() => tell({ type: "letGoRunNow" })}>Allow another run</Button>}
      </div>
    )}
    <ConfirmDialog screen={state.proposed === "Remove" || state.proposed === "Pause" ? "asks" : "reviewed"} open={state.review.showing}
      title={state.proposed === "Create" ? "Schedule a digest?" : `${titles[state.proposed]} “${selection?.name ?? "Digest"}”?`}
      confirmLabel={titles[state.proposed]} destructive={state.proposed === "Remove"}
      onConfirm={() => tell({ type: "confirmChange" })} onCancel={() => tell({ type: "cancelReview" })}>
      {state.proposed === "Create"
        ? [state.draft.template, `${time} ${zone}`.trim(), chosen?.label].filter(Boolean).join(" · ")
        : undefined}
    </ConfirmDialog>
    <ConfirmDialog open={state.runReview.showing}
      title={`Run missed “${selection?.name ?? "Digest"}” now?`}
      cancelLabel={<span data-story='spec/app/digests/schedules.md, "Story: Run a missed digest"' data-quint="cancelRunNow">Cancel</span>}
      confirmLabel={<span data-story='spec/app/digests/schedules.md, "Story: Run a missed digest"' data-quint="confirmRunNow">Run now</span>}
      onConfirm={() => tell({ type: "confirmRunNow", fresh: selectedSourceFresh, newer: newerThanMissed })}
      onCancel={() => tell({ type: "cancelRunNow" })}>
      Runs missed digest once.
    </ConfirmDialog>
    {results.length > 0 && <ul aria-label="Digest results" className="divide-y divide-border">
      {results.map((entry) => <li key={entry.runId}>
        <ListRow leading={<Sun />} title={formatAt(entry.scheduledAt)} detail={digestStatusLabel(entry.status)}
          trailing={<ChevronRight aria-hidden />} onClick={() => onResult(entry.cursor)} />
      </li>)}
    </ul>}
    {home.capable && !home.partial && results.length === 0 && <EmptyState title="No digests yet" icon={<Sun />} />}
  </section>;
}
