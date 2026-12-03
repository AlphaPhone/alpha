// spec/app/workflows/recap.md, "Story: Let a recap read my Phone Messages"
import { Effect } from "effect";
import { Alert, Button, Spinner } from "@repo/ui";
import { MessageSquareText } from "lucide-react";
import { useMachine } from "../../gen/app__workflows__recap.react.ts";
import { type Decision, type Outcome, grantDays, inFlight } from "../../gen/app__workflows__recap.ts";
import type { Machine } from "../../gen/app__workflows__recap.effect.vibe";
import { Time } from "../runtime/index.vibe";
import type { Resident, Shown } from "../runtime/ui.tsx";
import { reviewRecap } from "./recap.vibe";
import type { WorkflowRow } from "./list.vibe";

interface RecapProps extends Pick<Shown<Resident | Machine>, "runtime"> {
  readonly row: WorkflowRow;
  readonly owner: number;
}

const told: Readonly<Record<Exclude<Outcome, "NoOutcome">, { readonly text: string; readonly warn: boolean }>> = {
  Allowed: { text: `This recap reads Phone Messages for ${grantDays} days`, warn: false },
  Stopped: { text: "This recap no longer reads Phone Messages", warn: false },
  Changed: { text: "This recap changed since it was shown. Nothing was changed", warn: true },
  Unavailable: { text: "Phone Messages can’t be reviewed on this phone right now", warn: true },
  Dismissed: { text: "Nothing was changed", warn: false },
  Unclear: { text: "Couldn’t tell whether Phone Messages changed", warn: true },
};

const choices = [["Allow", "Allow Phone Messages"], ["Stop", "Stop Phone Messages"]] as const satisfies readonly (readonly [Decision, string])[];

/** On a communications recap, opens the phone's own review of reading that day's Phone Messages, and says what it answered. */
export function RecapMessages({ runtime, row, owner }: RecapProps) {
  const model = useMachine(runtime);
  const state = model.state;
  if (!state || state.owner !== owner || state.row !== row.number || !state.offered) return null;
  const now = runtime.runSync(Effect.flatMap(Time, (time) => time.latest()));
  const shown = state.outcome !== "NoOutcome" && state.asked.row === state.row && state.asked.revision === state.revision
    ? told[state.outcome] : undefined;
  return (
    <section aria-label="Phone Messages" className="mt-6 flex flex-col gap-3 border-t border-border pt-4">
      <p className="flex items-center gap-2 leading-chat font-semibold"><MessageSquareText aria-hidden className="size-5" />Phone Messages</p>
      <p className="text-sm leading-chat text-muted-foreground">
        The recap can read the texts sent and received on this phone that day. You approve it on the phone, for {grantDays} days.
      </p>
      <div className="flex flex-wrap gap-2">
        {choices.map(([decision, label]) => (
          <Button key={decision} variant={decision === "Allow" ? "primary" : "secondary"}
            disabled={!model.can({ type: "ask", decision, now })}
            onClick={() => void runtime.runPromiseExit(reviewRecap(decision))}>{label}</Button>
        ))}
      </div>
      {inFlight(state) && <Spinner size="sm" label="Waiting for the phone’s review" />}
      {shown !== undefined && (shown.warn
        ? <Alert variant="warn" role="status">{shown.text}</Alert>
        : <p role="status" className="text-sm leading-chat">{shown.text}</p>)}
    </section>
  );
}
