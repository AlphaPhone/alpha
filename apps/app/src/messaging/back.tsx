import { Button, EmptyState, Toast, ToastRegion } from "@repo/ui";
import { Effect } from "effect";
import { ChevronLeft, Hash, MessageSquare } from "lucide-react";
import { type RefCallback, use, useCallback, useRef, useState } from "react";
import { Machine as ShellMachine, canRaise } from "../../gen/app__shell.effect.vibe";
import { bindScreenControlVisit, claimScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import { openAlphaOverlay } from "../platform/index.vibe";
import { Time } from "../runtime/index.vibe";
import { StandaloneView, currentSurface } from "../surface.ts";
import type { MessagingRetry } from "./bridge.vibe";

/** Runtime subset needed to raise Ask Alpha or read the app clock from a messaging screen. */
export interface MessagingAlphaRuntime {
  readonly runSync: <A, E>(effect: Effect.Effect<A, E, never>) => A;
  readonly runPromise: <A, E>(effect: Effect.Effect<A, E, never>) => Promise<A>;
  readonly runPromiseExit: <A, E>(effect: Effect.Effect<A, E, never>) => Promise<unknown>;
}

/** The header's way back in Telegram and Slack, named `label`, drawn only while there is somewhere to go back to. */
export function BackButton({ onBack, label = "Back", thin }: {
  readonly onBack: (() => void) | undefined;
  readonly label?: string;
  readonly thin?: { readonly layer: string; readonly bind: RefCallback<HTMLButtonElement> };
}) {
  return onBack ? <Button ref={thin?.bind} variant="ghost" size="icon" aria-label={label}
    data-alpha-suite-control={thin?.layer} onClick={onBack}><ChevronLeft aria-hidden /></Button> : null;
}

/** The header's way back in Telegram and Slack, named `label`, drawn only while there is somewhere to go back to. */
export function backButton(onBack: (() => void) | undefined, label = "Back", thin?: { readonly layer: string; readonly bind: RefCallback<HTMLButtonElement> }) {
  return onBack ? <Button ref={thin?.bind} variant="ghost" size="icon" aria-label={label}
    data-alpha-suite-control={thin?.layer} onClick={onBack}><ChevronLeft aria-hidden /></Button> : undefined;
}

const listVisits = new WeakMap<Element, string>();

/** Records the current list visit on its mounted element without putting identity into markup. */
export function useMessagingListVisit(visit: string | undefined): RefCallback<HTMLDivElement> {
  return useCallback((element: HTMLDivElement | null) => {
    if (element === null || visit === undefined) return;
    listVisits.set(element, visit);
    return () => { if (listVisits.get(element) === visit) listVisits.delete(element); };
  }, [visit]);
}

/** The visible list belongs to the expected owner and route of the conversation just closed. */
export function hasMessagingListVisit(element: Element | null, visit: string): boolean {
  return element !== null && listVisits.get(element) === visit;
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
export function MessagingUnreachable<Shown extends object>({ app, failed, eligible, current, retry, result }: {
  app: "Slack" | "Telegram";
  failed: Shown;
  eligible: boolean;
  current: () => Shown;
  retry: (read: MessagingRetry<Shown>) => void;
  result: (anchor: Element, shown: Shown) => string | undefined;
}) {
  const standalone = use(StandaloneView) === app;
  const preparedRef = useRef<MessagingRetry<Shown> | undefined>(undefined);
  const view = app.toLowerCase();
  const capture = (button: HTMLButtonElement) => {
    if (!eligible || !button.isConnected || current() !== failed) return undefined;
    let loaded: (() => boolean) | undefined;
    const read: MessagingRetry<Shown> = { failed, started: (check) => { loaded = check; } };
    const arrived = (anchor: Element) => {
      if (button.isConnected || !loaded?.()) return false;
      const visit = result(anchor, current());
      return visit !== undefined && hasMessagingListVisit(anchor, visit);
    };
    return { read, arrived };
  };
  const bind: RefCallback<HTMLButtonElement> = (button) => {
    if (!button) return;
    if (!standalone) return bindScreenControlVisit(button, eligible ? failed : false);
    if (!eligible) return;
    return suiteScreenDestination(button, () => {
      const attempt = capture(button);
      preparedRef.current = attempt?.read;
      return attempt?.arrived;
    }, failed, "read");
  };
  const press = (button: HTMLButtonElement) => {
    if (claimScreenPress(button, () => {
      const page = button.closest("[data-alpha-shell-page]");
      const attempt = capture(button);
      if (!attempt || !page) return Promise.resolve(false as const);
      retry(attempt.read);
      return Promise.resolve({ destination: "same-view" as const, confirmed: () => {
        if (seeScreen(button.ownerDocument)?.root !== page) return false;
        const list = page.querySelector(`[data-alpha-${view}-list]`);
        return list !== null && attempt.arrived(list);
      } });
    })) return;
    const read = preparedRef.current ?? { failed };
    preparedRef.current = undefined;
    retry(read);
  };
  return (
    <EmptyState title={`${app} unreachable`} icon={app === "Slack" ? <Hash /> : <MessageSquare />}
      data-alpha-suite-layer={standalone && eligible ? `${view}-list-unreachable` : undefined} data-alpha-suite-describe="notice">
      <p className="text-sm text-muted-foreground">Could not reach the Alpha agent. Start Alpha or try again.</p>
      <Button variant="secondary" onClick={(event) => press(event.currentTarget)} ref={bind} data-consequence="none"
        data-screen-press-receipt={standalone ? undefined : ""}
        data-alpha-suite-control={standalone && eligible ? app === "Slack" ? "slack-sections" : "telegram-chat-filters" : undefined}>Try again</Button>
    </EmptyState>
  );
}

/** Reads the app's Time service when mounted, falling back to `fallbackMs` in isolated runtimes without a clock. */
export function messagingClockNow(runtime: Pick<MessagingAlphaRuntime, "runSync">, fallbackMs = 0): number {
  const fromClock = runtime.runSync(
    Effect.flatMap(Effect.serviceOption(Time), (time) => (time._tag === "Some" ? time.value.latest() : Effect.succeed(0))),
  );
  return fromClock > 0 ? fromClock : fallbackMs;
}

/** Opens Ask Alpha from the messaging bottom bar on both the integrated launcher and standalone suite-app surfaces. */
export function openMessagingAlpha(runtime: MessagingAlphaRuntime): void {
  if (currentSurface().mode === "app") {
    void runtime.runPromise(openAlphaOverlay("messaging-bar", undefined, false));
    return;
  }
  void runtime.runPromiseExit(Effect.gen(function* () {
    const shell = yield* Effect.serviceOption(ShellMachine);
    if (shell._tag !== "Some") return;
    const state = yield* shell.value.get();
    if (canRaise(state, "Sheet")) yield* shell.value.send({ type: "raise", detent: "Sheet" });
  }));
}

/** Copies text to the system clipboard when available, returning whether the write succeeded. */
export async function copyMessagingText(text: string): Promise<boolean> {
  try {
    const clipboard = globalThis.navigator?.clipboard;
    if (clipboard === undefined || typeof clipboard.writeText !== "function") return false;
    await clipboard.writeText(text);
    return true;
  } catch {
    return false;
  }
}

/** Manages ephemeral confirmation toasts for Telegram and Slack messaging actions. */
export function useCopyToast(runtime: Pick<MessagingAlphaRuntime, "runPromiseExit">): {
  readonly toast: string | undefined;
  readonly notify: (label: string) => void;
  readonly copy: (text: string, label?: string) => void;
} {
  const [notice, setNotice] = useState<{ readonly id: number; readonly text: string } | undefined>(undefined);
  const nextIdRef = useRef(0);
  const notify = useCallback((label: string) => {
    if (label === "") return;
    const id = ++nextIdRef.current;
    setNotice({ id, text: label });
    void runtime.runPromiseExit(Effect.sleep("2.2 seconds")).then(() => {
      setNotice((current) => (current?.id === id ? undefined : current));
    });
  }, [runtime]);
  const copy = useCallback((text: string, label = "Copied") => {
    if (text === "") return;
    void copyMessagingText(text).then((ok) => {
      notify(ok ? label : "Could not copy");
    });
  }, [notify]);
  return { toast: notice?.text, notify, copy };
}

/** Floating confirmation toast for copy actions in Telegram and Slack screens. */
export function CopyToast({ message }: { message: string | undefined }) {
  if (message === undefined) return null;
  return <ToastRegion><Toast>{message}</Toast></ToastRegion>;
}
