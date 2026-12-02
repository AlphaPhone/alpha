// spec/app/account/index.md, "Story: Have the agent running"; spec/app/account/session.md, "Story: Hold the account signed in"
import { Effect, type Layer, type ManagedRuntime } from "effect";
import { useMemo, useSyncExternalStore } from "react";
import { type Resident, useStore } from "../runtime/ui.tsx";
import type { accountMachines } from "./account.vibe";
import { type AccountDetailsSnapshot, AccountShelf } from "./bridge.vibe";
import { AccountClock } from "./clock.vibe";

/** Runtime type available to every Account UI component. */
export type AccountRuntime = ManagedRuntime.ManagedRuntime<Layer.Success<typeof accountMachines> | Resident, unknown>;

/** What `read` makes of Alpha's time as Account last told its screens, drawn again only when that changes. */
export function useAccountTime<T>(runtime: AccountRuntime, read: (now: number) => T): T {
  const clock = useMemo(() => runtime.runSync(AccountClock), [runtime]);
  const reading = () => read(clock.snapshot());
  return useSyncExternalStore(clock.subscribe, reading, reading);
}

/** Subscribes to non-machine display metadata held in AccountShelf. */
export function useAccountShelf(runtime: AccountRuntime): AccountDetailsSnapshot {
  return useStore(useMemo(() => runtime.runSync(AccountShelf.use((service) => Effect.succeed(service))), [runtime]));
}
