// spec/app/assistant/context.md, "Story: Know when my words leave the phone"
import type { ManagedRuntime } from "effect";
import { lazy, Suspense } from "react";
import { useMachineSelector as useResident } from "../../gen/app__account.react.ts";
import { useMachineSelector as useBinding } from "../../gen/app__account__binding.react.ts";
import { useMachineSelector as usePlan } from "../../gen/app__account__plan.react.ts";
import { aiOn } from "../../gen/app__account__plan.ts";
import { useMachineSelector as useProvider } from "../../gen/app__account__provider.react.ts";
import { answersWith } from "../../gen/app__account__provider.ts";
import { useMachineSelector as useSession } from "../../gen/app__account__session.react.ts";
import { currentSignIn } from "../../gen/app__account__session.ts";
import { disclosed } from "../../gen/app__assistant__context.ts";
import { isIOS } from "../platform/index.vibe";
import { authorityOf } from "../account/bridge.vibe";
import { useAccountShelf, useAccountTime } from "../account/useAccount.ts";
import type { Resident } from "../runtime/ui.tsx";

type Runtime = ManagedRuntime.ManagedRuntime<Resident, unknown>;

const IosRecipient = lazy(() => import("../account/ProviderView.tsx").then(({ IosPromptRecipient }) => ({ default: IosPromptRecipient })));

/** No model, credentials or endpoint strings belong in the composer. */
function describe(recipient: string) {
  return <span data-alpha-inference=""
    data-story='spec/app/assistant/context.md, "Story: Know when my words leave the phone"' data-quint="disclosed"
    className="block rounded-panel bg-background px-2 py-0.5 text-center text-caption text-muted-foreground">
    Prompts and the context you share go to {recipient}.
  </span>;
}

/** Name only the destination verified for this resident and the current sign-in. */
export function InferenceNotice({ runtime }: { runtime: Runtime }) {
  const up = useResident(runtime, (state) => state?.phase === "Up");
  const bound = useBinding(runtime, (state) => state?.status === "Bound" ? state : undefined);
  const allowed = usePlan(runtime, (state) => state !== undefined && aiOn(state));
  const session = useSession(runtime, (state) => state);
  const provider = useProvider(runtime, (state) => state?.report.status === "Loaded" ? state : undefined);
  const shelf = useAccountShelf(runtime);
  const identity = shelf.identity;
  const expired = useAccountTime(runtime, (now) => identity !== undefined && identity.endsAt > 0 && identity.endsAt <= now);
  if (!up || !session?.known || session.store.status !== "Loaded" || session.work !== "Resting") return null;
  const signIn = currentSignIn(session);
  const verified = signIn === 0 ? identity === undefined
    : identity !== undefined && !expired && identity.id === session.account && authorityOf(identity) === session.authority;
  if (!verified) return null;
  if (isIOS()) return <Suspense fallback={null}><IosRecipient key={signIn} describe={describe} /></Suspense>;
  if (shelf.aiMode === "own-key") {
    const saved = provider?.text && answersWith(false, provider) === "Cerebras" && shelf.hasTextKey
      && shelf.providerMode === "OwnKey" && shelf.providerRevision === provider.revision;
    const current = signIn === 0 || (bound?.signIn === signIn && !bound.cloud);
    return saved && current && disclosed("OwnKey") ? describe("Cerebras using your key") : null;
  }
  const inference = shelf.aiMode === "cloud" && bound?.cloud && allowed && signIn > 0 && bound.signIn === signIn ? "Cloud" : "OnDevice";
  return disclosed(inference) ? describe("Alpha Cloud") : null;
}
