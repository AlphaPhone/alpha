// spec/app/startup/access.md, "Story: Look at access again"
import { StartupAccessPanel, StartupAllSet, type StartupAccessRowState } from "@repo/ui";
import type { ManagedRuntime } from "effect";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { useMachine } from "../../gen/app__startup__access.react.ts";
import { busy, count, flow, grantOf, nextKey, offered, panel, passed, place, shownKey } from "../../gen/app__startup__access.ts";
import { word, type Key } from "../../gen/app__startup__steps.ts";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import type { Time } from "../runtime/index.vibe";
import { type AccessSurface, actOnAccess } from "./settingsAccess.vibe";

const ordered: readonly Key[] = ["Notifications", "Microphone", "Camera", "Location", "Calendar", "Photos", "Files"];
type AccessRuntime = ManagedRuntime.ManagedRuntime<AccessSurface | Time, unknown>;

function AccessView({ runtime, review }: { runtime: AccessRuntime; review: boolean }) {
  const { state, can } = useTimed(runtime, useMachine);
  const shell = useShell(runtime).state;
  if (!state || !shell) return null;
  const showing = panel(state);
  if (showing === "Hidden") return null;
  const visit = { route: shell.route, panel: showing, look: state.look, key: shownKey(state), since: state.since };
  const send = (event: Parameters<typeof actOnAccess>[0]) => runtime.runFork(actOnAccess(event, visit));
  // spec/app/startup/finish.md, "Story: Hear that all is set"
  if (!review && showing === "AllSet") {
    const done = { type: "done" } as const;
    return <StartupAllSet
      trouble={state.finish.trouble === "NoTrouble" ? undefined : state.finish.trouble}
      notSaved={state.notice === "NotSaved"}
      onDone={can(done, "Owner") ? () => void send(done) : undefined}
    />;
  }
  if (review && showing !== "Review") return null;
  if (!review && showing !== "Walkthrough" && showing !== "Review") return null;
  const reviewing = review || showing === "Review";
  const current = reviewing ? state.look === "AtOne" ? state.target : undefined : nextKey(state);
  const act = { type: "act", now: untimed } as const;
  const proceed = { type: "proceed", now: untimed } as const;
  const skip = { type: "skip", now: untimed } as const;
  const mayAct = can(act, "Owner");
  const stalledOrBusy = busy(state);
  const offeredKeys = ordered.filter((key) => offered(state, key));
  const continueReady = current !== undefined && flow(state, current) === "Ready";
  const currentIndex = current === undefined ? -1 : offeredKeys.indexOf(current);
  const allReady = !reviewing && continueReady && currentIndex >= 0 && offeredKeys.slice(currentIndex).every((key) => flow(state, key) === "Ready");
  const rows: StartupAccessRowState[] = offeredKeys.map((key) => {
    const step = flow(state, key);
    return {
      access: key,
      word: word(key, step, grantOf(state, key)),
      busy: current === key && stalledOrBusy,
      reviewable: !reviewing && passed(state, key) && !stalledOrBusy && can({ type: "review", key, now: untimed }, "Owner"),
      action: current === undefined
        ? (step === "Checking" ? undefined : "Settings")
        : current === key && mayAct && (reviewing || step !== "Ready")
          ? state.stalled ? "Check" : step === "Unavailable" ? "Try again" : step === "CanRequest" ? "Allow" : "Settings"
          : undefined,
    };
  });
  return (
    <StartupAccessPanel
      review={reviewing}
      native={offered(state, "Files")}
      current={current}
      rows={rows}
      place={reviewing ? undefined : { step: place(state), count: count(state) }}
      continueReady={continueReady}
      allReady={allReady}
      notice={state.notice === "Quiet" ? undefined : state.notice}
      onAct={(key) => {
        const event = current === undefined ? { type: "review", key, now: untimed } as const : act;
        if (can(event, "Owner")) void send(event);
      }}
      onReview={!reviewing ? (key) => {
        const event = { type: "review", key, now: untimed } as const;
        if (can(event, "Owner")) void send(event);
      } : undefined}
      onContinue={!reviewing && can(proceed, "Owner") ? () => void send(proceed) : undefined}
      onSkip={!reviewing && !continueReady && can(skip, "Owner") ? () => void send(skip) : undefined}
      onDone={reviewing ? () => void send({ type: "leave", now: untimed }) : undefined}
    />
  );
}

/** The Startup access panel opened by Settings. */
export function AccessReview({ runtime }: { runtime: AccessRuntime }) {
  return <AccessView runtime={runtime} review />;
}

/** The permission walkthrough after a confirmed startup account. */
export function AccessWalkthrough({ runtime }: { runtime: AccessRuntime }) {
  return <AccessView runtime={runtime} review={false} />;
}
