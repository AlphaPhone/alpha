import { Button } from "@repo/ui";
import { Effect } from "effect";
import { ChevronLeft } from "lucide-react";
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
export function backButton(onBack: (() => void) | undefined, label = "Back") {
  return onBack ? <Button variant="ghost" size="icon" aria-label={label} onClick={onBack}><ChevronLeft aria-hidden /></Button> : undefined;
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
