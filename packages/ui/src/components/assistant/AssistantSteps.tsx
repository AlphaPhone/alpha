import type { ComponentProps } from "react";
import { cn } from "../../lib/cn.ts";
import { StatusDot, type StatusDotProps } from "../StatusDot.tsx";

/** How a step stands: running, done, waiting for the owner's approval, or not done. */
export type AssistantStepStatus = "running" | "done" | "proposed" | "not_done";

export type AssistantStepsProps = Omit<ComponentProps<"ol">, "children"> & {
  /** The turn's steps in the order they started: the app each one uses and how it stands. */
  steps: readonly { readonly label: string; readonly status: AssistantStepStatus }[];
};

const dots: Record<AssistantStepStatus, { status: StatusDotProps["status"]; label: string }> = {
  running: { status: "busy", label: "Running" },
  done: { status: "ok", label: "Done" },
  proposed: { status: "warn", label: "Waiting for you" },
  not_done: { status: "error", label: "Not done" },
};

/**
 * The steps of a turn that takes several, in the order they started, each with a shape for how it stands; its
 * accessible name says how many have finished, a step waiting for the owner not among them, and a screen reader
 * hears each change.
 * @model spec/app/assistant/reply.md
 */
export function AssistantSteps({ steps, className, ...props }: AssistantStepsProps) {
  const finished = steps.filter(({ status }) => status === "done" || status === "not_done").length;
  return (
    <ol aria-live="polite" aria-label={`${finished} of ${steps.length} steps finished`} className={cn("grid gap-1 py-1", className)} {...props}>
      {steps.map(({ label, status }, at) => (
        // eslint-disable-next-line @eslint-react/no-array-index-key -- A step holds no state of its own, so a list that changes length redraws only its text.
        <li key={at} className="flex items-center gap-2 text-sm text-muted-foreground">
          <StatusDot status={dots[status].status} label={dots[status].label} />
          {label}
        </li>
      ))}
    </ol>
  );
}
