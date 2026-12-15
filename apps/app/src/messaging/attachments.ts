// spec/app/slack/index.md, "Story: See what changed in Slack while it is open"; spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import { useCallback, useRef } from "react";

/** Only the current choice in a mounted picker can populate or close it. */
export function useAttachmentTask() {
  const active = useRef<AbortController | undefined>(undefined);
  const cancel = useCallback(() => {
    active.current?.abort();
    active.current = undefined;
  }, []);
  const ref = useCallback((body: HTMLDivElement | null) => body ? cancel : undefined, [cancel]);
  const begin = () => {
    cancel();
    const controller = new AbortController();
    active.current = controller;
    return controller.signal;
  };
  return { begin, cancel, ref };
}
