// spec/app/control/overlay.md, "Story: Approve and stop Alpha in another app"
import { Banner, Button, StatusDot } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { useId } from "react";
import type { Machine } from "../../gen/app__control__overlay.effect.vibe";
import { useMachine } from "../../gen/app__control__overlay.react.ts";
import { approvedMs, approvedOps, asking, told } from "../../gen/app__control__overlay.ts";
import type { Alpha } from "../runtime/ui.tsx";
import { externalControl } from "./control.vibe";

export interface ControlBannerProps {
  /** Provides the overlay's machine, `externalControl` of control.vibe, over the resident agent. */
  readonly runtime: ManagedRuntime.ManagedRuntime<Machine, unknown>;
}

const unsure = new Set(["Refused", "Unknown"]);

/**
 * Compact system-overlay banner: the agent's asking to work in an app, with Approve and Dismiss, and while it holds a
 * lease, what it is doing there with Stop, each offered exactly when the rules allow it.
 * @model spec/app/control/overlay.md
 */
export function ControlBanner({ runtime }: ControlBannerProps) {
  const detailsId = useId();
  const { state, can, send } = useMachine(runtime);
  if (state === undefined) return null;
  const { shown } = state;
  const stopping = state.stopping.outcome === "Recorded" || state.stopping.outcome === "Sent";
  const active = shown.leased || shown.acting ? (
    <Banner
      data-alpha-control-banner=""
      data-screen-withheld=""
      variant={unsure.has(state.stopping.outcome) ? "warn" : "info"}
      aria-label="External app control"
      action={can({ type: "halt" }) ? <Button data-screen-withheld="" variant="destructive" size="sm" onClick={() => void send({ type: "halt" })}>Stop</Button> : null}
    >
      <div className="flex items-center gap-2">
        <StatusDot status={shown.acting || stopping ? "busy" : "ok"} label={stopping ? "Stopping" : shown.acting ? "Acting" : "Active"} />
        <span className="min-w-0 flex-1 break-all text-sm font-medium text-foreground">
          {unsure.has(state.stopping.outcome)
            ? "Alpha could not confirm it stopped"
            : shown.acting ? `Alpha acting in ${shown.app}` : `Alpha control active in ${shown.app}`}
        </span>
        <span className="text-xs text-muted-foreground tabular-nums">{`${shown.usedOps}/${shown.maxOps}`}</span>
      </div>
    </Banner>
  ) : null;
  const requested = asking(state);
  const refused = told(state);
  if (!requested && !refused) return active;
  const approve = { type: "approve", app: shown.asked, askedAt: shown.askedAt } as const;
  const request = (
    <Banner
      data-alpha-control-lease-request=""
      data-screen-withheld=""
      variant={refused ? "warn" : "info"}
      aria-label="Approve external app control"
      action={
        <div className="flex items-center gap-1.5">
          {can({ type: "dismiss" }) && <Button variant="ghost" size="sm" onClick={() => void send({ type: "dismiss" })}>Dismiss</Button>}
          {can(approve) && <Button variant="primary" size="sm" aria-describedby={detailsId} onClick={() => void send(approve)}>Approve</Button>}
        </div>
      }
    >
      <div className="flex items-center gap-2">
        <StatusDot status="busy" label="Approval requested" />
        <div className="min-w-0 text-sm text-foreground">
          {requested && (
            <div id={detailsId}>
              <p className="break-all font-medium">Allow Alpha in {shown.asked}</p>
              <p>Up to {approvedOps} steps for {approvedMs / 60_000} minutes</p>
            </div>
          )}
          {refused && <p className="break-all">Alpha could not start in {state.granting}</p>}
        </div>
      </div>
    </Banner>
  );
  return <>{active}{request}</>;
}

const controlRuntimes = new WeakMap<Alpha, ManagedRuntime.ManagedRuntime<Machine, unknown>>();

function controlRuntimeFor(alpha: Alpha) {
  const existing = controlRuntimes.get(alpha);
  if (existing !== undefined) return existing;
  const created = alpha.over(externalControl);
  controlRuntimes.set(alpha, created);
  return created;
}

/** Overlay-scoped host that lazily binds the external-app control runtime over `alpha` and mounts `ControlBanner`. */
export function OverlayControlBanner({ alpha }: { readonly alpha: Alpha }) {
  return <ControlBanner runtime={controlRuntimeFor(alpha)} />;
}
