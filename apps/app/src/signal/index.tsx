// spec/app/signal/index.md, "Story: Link and use my Signal account on my phone"
import { Layer } from "effect";
import { area, type Resident, type Shown } from "../runtime/ui.tsx";
import { useStandaloneAppSurface } from "../shell/ui.tsx";
import { signalBack } from "./desk.vibe";
import { SignalScreen } from "./Signal.tsx";

function SignalView({ runtime, alpha }: Shown<Resident>) {
  const standalone = useStandaloneAppSurface();
  return <SignalScreen runtime={runtime} onBack={standalone ? undefined : () => { void alpha.back(); }} />;
}

/** Signal at `view:Signal`: the owner's Signal account over the resident Signal desk Alpha keeps from launch. */
export default area(Layer.empty, SignalView, { back: signalBack });
