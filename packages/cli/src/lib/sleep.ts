import { Effect } from "effect";

/** Wait for `ms` milliseconds, cancelling early if `options.signal` aborts. */
export function sleepMs(ms: number, options?: { readonly signal?: AbortSignal }): Promise<void> {
  return Effect.runPromise(Effect.sleep(ms), options);
}
