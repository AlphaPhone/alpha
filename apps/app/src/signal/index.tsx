// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"; spec/app/signal/index.md, "The chats show only while the agent says the account is linked, and linking shows otherwise"; spec/app/signal/index.md, "Signal says it is not on the phone while the agent answers that it has no Signal, instead of waiting for a link"
import { EmptyState, Screen, Spinner } from "@repo/ui";
import { MessageCircle } from "lucide-react";
import { area, type Resident, type Shown, useStore } from "../runtime/ui.tsx";
import { AppBack, useStandaloneAppSurface } from "../shell/ui.tsx";
import { SignalProbe, signalProbeLayer } from "./desk.vibe";

function SignalView({ runtime, alpha }: Shown<Resident | SignalProbe>) {
  const standalone = useStandaloneAppSurface();
  const state = useStore(runtime.runSync(SignalProbe).shown);
  const leading = standalone ? undefined : <AppBack alpha={alpha} />;
  const sensitive = state.kind !== "linked";

  return (
    <Screen as="div" title="Signal" leading={leading} data-alpha-sensitive={sensitive ? "true" : undefined}>
      {state.kind === "loading" ? (
        <div className="flex justify-center py-8"><Spinner label="Loading Signal" /></div>
      ) : state.kind === "absent" ? (
        <EmptyState title="Signal is not on this phone yet" icon={<MessageCircle />} />
      ) : state.kind === "unreachable" ? (
        <EmptyState title="Signal unreachable" icon={<MessageCircle />}>
          <p className="text-sm text-muted-foreground">Could not reach the Alpha agent.</p>
        </EmptyState>
      ) : state.kind === "linking" ? (
        <EmptyState title="Link Signal" icon={<MessageCircle />}>
          <p className="text-sm text-muted-foreground">Open Signal on your primary phone to link this device.</p>
        </EmptyState>
      ) : (
        <EmptyState title="Signal linked" icon={<MessageCircle />} />
      )}
    </Screen>
  );
}

/** Signal at `view:Signal`: the owner's Signal account as the resident agent holds it. */
export default area(signalProbeLayer, SignalView);
