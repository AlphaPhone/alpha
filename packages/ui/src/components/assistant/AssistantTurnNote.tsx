import type { ComponentProps } from "react";
import { cn } from "../../lib/cn.ts";
import { Button } from "../Button.tsx";
import { StatusDot, type StatusDotProps } from "../StatusDot.tsx";

/**
 * Where the last turn stands when it is not a plain reply: being sent, replying, stopping, checked after a stop,
 * stopped, finished anyway, not received, cut off, or not known to have arrived.
 */
export type AssistantTurnStatus =
  | "sending" | "replying" | "stopping" | "checking"
  | "stopped" | "finished" | "neverArrived" | "cutOff" | "unknown" | "lookLater";

export type AssistantTurnNoteProps = Omit<ComponentProps<"div">, "children"> & {
  /** Where the turn stands. */
  status: AssistantTurnStatus;
  /** What the agent says it is doing while the turn is in flight: its brief acknowledgment, or the app its tool uses. */
  label?: string;
  /** Reads the conversation once for a reply to the last message; offered when no turn is in flight. */
  onCheck?: () => void;
};

const notes: Record<AssistantTurnStatus, { status: StatusDotProps["status"]; label: string }> = {
  sending: { status: "busy", label: "Sending" },
  replying: { status: "busy", label: "Replying" },
  stopping: { status: "busy", label: "Stopping" },
  checking: { status: "busy", label: "Checking" },
  stopped: { status: "off", label: "Stopped" },
  finished: { status: "ok", label: "Finished anyway" },
  neverArrived: { status: "error", label: "Not sent" },
  cutOff: { status: "warn", label: "Reply cut off" },
  unknown: { status: "warn", label: "May not have arrived" },
  lookLater: { status: "warn", label: "Cannot tell yet" },
};

const busy: Partial<Record<AssistantTurnStatus, string>> = { sending: "Sending", replying: "Replying", stopping: "Stopping", checking: "Checking" };
const dotDelays = ["0ms", "200ms", "400ms"] as const;
/**
 * The agent's label, dimmed to the muted color by the sheet's own color laid over it, with a bright band crossing it as the
 * veil moves: a transform on the compositor, so the label is never painted again while Alpha works.
 */
const sweepingLabel = cn(
  "relative self-start overflow-hidden py-1.5 text-base text-foreground motion-reduce:text-muted-foreground",
  "before:absolute before:inset-y-0 before:left-0 before:w-[800%] before:bg-size-[50%_100%] before:bg-linear-to-r",
  "before:from-popover/40 before:from-30% before:via-transparent before:via-[37.5%] before:to-popover/40 before:to-45%",
  "dark:before:from-popover/46 dark:before:to-popover/46 motion-safe:before:animate-sweep motion-reduce:before:hidden",
);

/**
 * The state of the turn at the foot of the conversation: three pulsing dots while Alpha is at work, then a shape
 * whose status is its accessible name. The agent's own label stays visible, as does Check for reply when offered.
 * @model spec/app/assistant/index.md
 */
export function AssistantTurnNote({ status, label, onCheck, className, ...props }: AssistantTurnNoteProps) {
  const working = busy[status];
  if (working !== undefined) {
    return label === undefined ? (
      <div role="status" aria-label={working} className={cn("flex gap-1.25 py-1.5", className)} {...props}>
        {dotDelays.map((delay) => <span key={delay} aria-hidden className="size-1.75 rounded-full bg-primary motion-safe:animate-blink" style={{ animationDelay: delay }} />)}
      </div>
    ) : (
      <div role="status" className={cn(sweepingLabel, className)} {...props}>{label}</div>
    );
  }
  const note = notes[status];
  return (
    <div role="status" className={cn("flex min-h-11 items-center gap-3", className)} {...props}>
      <StatusDot status={note.status} label={label ?? note.label} showLabel={label !== undefined} />
      {onCheck ? <Button variant="secondary" size="sm" onClick={onCheck}>Check for reply</Button> : null}
    </div>
  );
}
