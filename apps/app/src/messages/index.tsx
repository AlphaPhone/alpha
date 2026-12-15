import { Effect, type Layer } from "effect";
import { use, useCallback } from "react";
import { StandaloneView } from "../surface.ts";
import { say } from "../notices/index.vibe";
import { registered, launchSiblingApp } from "../platform/index.vibe";
import { messagesBack } from "../comms/index.vibe";
import { area, type Resident, type Shown } from "../runtime/ui.tsx";
import { together } from "../runtime/index.vibe";
import { useFirstPageBack } from "../shell/ui.tsx";
import { voiceReported } from "../update/activity.vibe";
import { voiceArea } from "./dictation.vibe";
import { Messages } from "./Messages.tsx";

function MessagesView({ runtime, alpha }: Shown<Resident | Layer.Success<typeof voiceArea>>) {
  const standalone = use(StandaloneView) === "Messages";
  const firstPageBack = useFirstPageBack(alpha);
  const back = useCallback(() => void alpha.back(), [alpha]);
  // spec/app/messages/index.md, "A tap toggles message actions and a stationary hold opens them"
  const openLink = useCallback((href: string) => {
    void runtime.runPromiseExit(Effect.gen(function* () {
      if (standalone) {
        const payload = JSON.stringify({ view: "Browser", action: "open_link", url: href, from: "Messages" });
        if (!(yield* launchSiblingApp("Browser", "alpha://browser/open", payload))) yield* say("Browser could not open that link", true);
        return;
      }
      const opened = yield* Effect.tryPromise(async (signal) => {
        const [{ default: browser }, { openMessageLink }] = await Promise.all([import("../browser/index.tsx"), import("../browser/browser.vibe")]);
        if (signal.aborted) return false;
        return browser.runtime(alpha).runPromise(openMessageLink(href), { signal });
      }).pipe(Effect.orElseSucceed(() => false));
      if (!opened) yield* say("Browser could not open that link", true);
    }));
  }, [runtime, alpha, standalone]);
  return <Messages runtime={runtime} onBack={firstPageBack ? back : undefined} onOpenLink={standalone || registered("AlphaBrowser") ? openLink : undefined} />;
}

/** Messages, at its view: its machine and the composer's are resident. */
export default area(together(voiceArea, voiceReported("messages")), MessagesView, { back: messagesBack });
