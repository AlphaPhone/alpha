// spec/app/workflows/approvals.md, "Story: Answer a run's approval on the phone"
import type { WorkflowApproval } from "@elizaos/plugin-workflow-client";
import { Effect } from "effect";
import { useState, useSyncExternalStore } from "react";
import { Alert, Spinner, StatusDot, cn, focusRing } from "@repo/ui";
import { useMachine } from "../../gen/app__workflows__approvals.react.ts";
import type { Machine } from "../../gen/app__workflows__approvals.effect.vibe";
import { type Resident, type Shown } from "../runtime/ui.tsx";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { ApprovalWords, sameAsking, stopReviewedWorkflowSpeech } from "./approvals.vibe";

interface ApprovalProps extends Pick<Shown<Resident | Machine | ApprovalWords>, "runtime"> {
  readonly run: number;
  readonly owner: number;
  readonly approvals?: readonly WorkflowApproval[];
}

const noticeMessages = {
  Gone: "Approval closed",
  OtherAgent: "Different agent",
  Lapsed: "Approval expired",
  Unreadable: "Couldn’t check approval",
} as const;

/** An exact, versioned approval the agent says is still waiting on this run. */
export function Approval({ runtime, run, owner, approvals }: ApprovalProps) {
  const machine = useTimed(runtime, useMachine);
  const words = runtime.runSync(ApprovalWords);
  const pending = useSyncExternalStore(words.subscribe, words.snapshot, words.snapshot);
  const state = machine.state;
  if (!state || state.owner !== owner) return null;
  if (state.tapRun === run && (state.opened === "Gone" || state.opened === "OtherAgent" || state.opened === "Lapsed" || state.opened === "Unreadable") && state.approval === "NoApproval") {
    return <Alert variant="warn" role="status">{noticeMessages[state.opened]}</Alert>;
  }
  if (state.runId !== run || state.approval === "NoApproval") return null;
  if (!pending || pending.number !== state.digest || pending.owner !== owner || pending.runId !== run) return null;
  const { approval } = pending;
  if (state.approval === "Waiting" && !approvals?.some((current) => current.status === "pending" && sameAsking(approval, current))) return null;
  const yes = { type: "decide", approve: true, now: untimed } as const;
  const no = { type: "decide", approve: false, now: untimed } as const;
  const chip = state.approval === "Waiting" ? { status: "warn" as const, label: "Waiting" }
    : state.approval === "Deciding" ? { status: "busy" as const, label: "Sending…" }
    : state.approval === "Approved" ? { status: "ok" as const, label: "Approved" }
    : state.approval === "Denied" ? { status: "error" as const, label: "Denied" }
    : undefined;
  const pill = cn(focusRing, "min-h-11 rounded-full px-4.5");
  return (
    <section aria-label="Workflow approval" data-screen-withheld="" className="mt-5.5 flex flex-col gap-3 rounded-panel bg-secondary px-5 py-4.5 text-base leading-transcript">
      <strong className="font-semibold">{approval.title}</strong>
      <p className="truncate">{approval.summary}</p>
      <p className="text-caption leading-transcript break-words text-muted-foreground">{[approval.operation, approval.target, approval.account].filter(Boolean).join(" · ")}</p>
      <details className="text-sm leading-chat wrap-anywhere">
        <summary className={cn(focusRing, "min-h-11 cursor-pointer py-3 font-semibold")}>Details</summary>
        <p className="whitespace-pre-wrap">{approval.summary}</p>
      </details>
      {chip !== undefined && <StatusDot role="status" status={chip.status} label={chip.label} showLabel className="self-start rounded-sm bg-background px-2.5 py-0.5 text-caption font-semibold" />}
      {(machine.can(no) || (approval.supported && machine.can(yes)) || machine.can({ type: "checkDecision" })) && <div className="flex flex-wrap gap-3">
        {machine.can(no) && <button type="button" className={cn(pill, "bg-background")} onClick={() => void machine.send(no)}>Deny</button>}
        {approval.supported && machine.can(yes) && <button type="button" className={cn(pill, "bg-primary text-primary-foreground")} onClick={() => void machine.send(yes)}>Approve</button>}
        {machine.can({ type: "checkDecision" }) && <button type="button" className={cn(pill, "bg-background")} onClick={() => void machine.send({ type: "checkDecision" })}>Check decision</button>}
      </div>}
      {state.approval === "Expired" && <Alert variant="warn" role="status">Expired</Alert>}
      {state.approval === "NotApplied" && <Alert variant="warn" role="status">Not applied</Alert>}
      {state.approval === "Unsettled" && <Alert variant="warn" role="status">Unconfirmed</Alert>}
    </section>
  );
}


const operations = {
  read_selected_notes: "Read selected notes",
  read_calendar_range: "Read calendar range",
  read_selected_reminders: "Read reminders for the reviewed day",
  create_note: "Save in Notes",
  post_notification: "Post an Alpha notification",
  speak_text: "Read text aloud",
} as const;

/** The phone's own proposal, after the agent has recorded its workflow approval. */
export function WorkflowDeviceApproval({ runtime, run, owner }: ApprovalProps) {
  const machine = useTimed(runtime, useMachine);
  const [approvedSpeech, setApprovedSpeech] = useState<number>();
  const state = machine.state?.device;
  if (!state || state.runNumber !== run || state.phase === "DeviceIdle") return null;
  const shown = runtime.runSync(Effect.flatMap(ApprovalWords, (words) => words.device()));
  if (!shown || shown.owner !== owner || shown.number !== state.number) return null;
  const allow = { type: "decideDevice", number: shown.number, runNumber: run, approved: true, now: untimed } as const;
  const deny = { ...allow, approved: false };
  const pill = cn(focusRing, "min-h-11 rounded-full px-4.5");
  const seen = new Map<string, number>();
  const detailLines = shown.detail.map((line) => {
    const count = (seen.get(line) ?? 0) + 1;
    seen.set(line, count);
    return { key: `${shown.number}:${line}:${count}`, line };
  });
  return (
    <section aria-label="Review device action" data-screen-withheld="" className="mt-5.5 flex flex-col gap-3 rounded-panel bg-secondary px-5 py-4.5 text-base leading-transcript">
      <strong className="font-semibold">{operations[shown.offer.operation.type]}</strong>
      <details className="text-sm leading-chat wrap-anywhere">
        <summary className={cn(focusRing, "min-h-11 cursor-pointer py-3 font-semibold")}>Details</summary>
        {detailLines.map(({ key, line }) => (
          <p key={key} className="whitespace-pre-wrap">{line}</p>
        ))}
      </details>
      {(machine.can(allow) || machine.can(deny)) && (
        <div className="flex flex-wrap gap-3">
          {machine.can(deny) && <button type="button" className={cn(pill, "bg-background")} onClick={() => void machine.send(deny)}>Deny</button>}
          {machine.can(allow) && <button type="button" className={cn(pill, "bg-primary text-primary-foreground")} onClick={() => {
            if (shown.offer.operation.type === "speak_text") setApprovedSpeech(shown.number);
            void machine.send(allow);
          }}>Approve device action</button>}
        </div>
      )}
      {state.phase === "DeviceSending" && <Spinner size="sm" label="Running on phone" />}
      {state.phase === "DeviceSending" && approvedSpeech === shown.number && (
        <button type="button" className={cn(pill, "self-start bg-background")} onClick={() => {
          setApprovedSpeech(undefined);
          runtime.runFork(stopReviewedWorkflowSpeech(shown.number, owner, run));
        }}>Stop reading</button>
      )}
      {state.phase === "DeviceUnconfirmed" && <Alert variant="warn" role="status">Outcome unconfirmed</Alert>}
    </section>
  );
}
