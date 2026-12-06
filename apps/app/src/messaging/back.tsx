import { Button, Toast, ToastRegion } from "@repo/ui";
import { Effect } from "effect";
import { ChevronLeft } from "lucide-react";
import { type RefCallback, useCallback, useRef, useState } from "react";
import { Machine as ShellMachine, canRaise } from "../../gen/app__shell.effect.vibe";
import { openAlphaOverlay } from "../platform/index.vibe";
import { Time } from "../runtime/index.vibe";
import { currentSurface } from "../surface.ts";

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
    data-alpha-thin-control={thin?.layer} onClick={onBack}><ChevronLeft aria-hidden /></Button> : null;
}

/** The header's way back in Telegram and Slack, named `label`, drawn only while there is somewhere to go back to. */
export function backButton(onBack: (() => void) | undefined, label = "Back", thin?: { readonly layer: string; readonly bind: RefCallback<HTMLButtonElement> }) {
  return onBack ? <Button ref={thin?.bind} variant="ghost" size="icon" aria-label={label}
    data-alpha-thin-control={thin?.layer} onClick={onBack}><ChevronLeft aria-hidden /></Button> : undefined;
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

/** Reads the app's Time service when mounted, falling back to `fallbackMs` in isolated runtimes without a clock. */
export function messagingClockNow(runtime: Pick<MessagingAlphaRuntime, "runSync">, fallbackMs = 0): number {
  const fromClock = runtime.runSync(
    Effect.flatMap(Effect.serviceOption(Time), (time) => (time._tag === "Some" ? time.value.latest() : Effect.succeed(0))),
  );
  return fromClock > 0 ? fromClock : fallbackMs;
}

/** Opens Ask Alpha from the unified messaging bottom bar on both the monolith launcher and standalone thin-app surfaces. */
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
