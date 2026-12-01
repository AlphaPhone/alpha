// spec/app/slack/index.md, "Story: Connect a Slack workspace from my phone"; spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
import { Button } from "@repo/ui";
import type { Context, Effect, ManagedRuntime } from "effect";
import { ArrowLeft } from "lucide-react";
import { useMemo, useSyncExternalStore } from "react";
import type { Shelf } from "../runtime/store.ts";

/** Read a resident messaging desk service and subscribe to its shown shelf. */
export function useMessagingDesk<I, S, V>(
  runtime: ManagedRuntime.ManagedRuntime<I, unknown>,
  tag: Context.Key<I, S & { readonly shown: Shelf<V> }>,
): { readonly desk: S & { readonly shown: Shelf<V> }; readonly shown: V } {
  const desk = useMemo(() => runtime.runSync(tag), [runtime, tag]);
  const shown = useSyncExternalStore(desk.shown.subscribe, desk.shown.snapshot, desk.shown.snapshot);
  return { desk, shown };
}

/** Run an effectful messaging desk action on its managed runtime. */
export function runMessagingDesk<I, S>(
  runtime: ManagedRuntime.ManagedRuntime<I, unknown>,
  tag: Context.Key<I, S>,
  work: (desk: S) => Effect.Effect<void>,
): void {
  void runtime.runPromise(work(runtime.runSync(tag)));
}

/** Leading back button for messaging screens when a back handler is provided. */
export function messagingBackButton(onBack: (() => void) | undefined, label = "Back") {
  return onBack ? <Button variant="ghost" size="icon" aria-label={label} onClick={onBack}><ArrowLeft /></Button> : undefined;
}
