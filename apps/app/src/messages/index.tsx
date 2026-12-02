import { Effect, type Layer } from "effect";
import { useCallback } from "react";
import { say } from "../notices/index.vibe";
import { registered } from "../platform/index.vibe";
import { messagesBack } from "../comms/index.vibe";
import { area, type Resident, type Shown } from "../runtime/ui.tsx";
import { together } from "../runtime/index.vibe";
import { useFirstPageBack } from "../shell/ui.tsx";
import { voiceReported } from "../update/activity.vibe";
import { voiceArea } from "./dictation.vibe";
import { Messages } from "./Messages.tsx";

function MessagesView({ runtime, alpha }: Shown<Resident | Layer.Success<typeof voiceArea>>) {
  const firstPageBack = useFirstPageBack(alpha);
  const back = useCallback(() => void alpha.back(), [alpha]);
  const openLink = useCallback((href: string) => {
    void runtime.runPromiseExit(Effect.gen(function* () {
      const opened = yield* Effect.tryPromise(async (signal) => {
        const [{ default: browser }, { openMessageLink }] = await Promise.all([import("../browser/index.tsx"), import("../browser/browser.vibe")]);
        if (signal.aborted) return false;
        return browser.runtime(alpha).runPromise(openMessageLink(href), { signal });
      }).pipe(Effect.orElseSucceed(() => false));
      if (!opened) yield* say("Browser could not open that link", true);
    }));
  }, [runtime, alpha]);
  return <Messages runtime={runtime} onBack={firstPageBack ? back : undefined} onOpenLink={registered("AlphaBrowser") ? openLink : undefined} />;
}

/** Messages, at its view: its machine and the composer's are resident. */
export default area(together(voiceArea, voiceReported("messages")), MessagesView, { back: messagesBack });
