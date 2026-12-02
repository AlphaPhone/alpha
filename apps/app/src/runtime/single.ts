import { type AlphaSurface, currentSurface, lockNameFor } from "../surface.ts";

/**
 * Whether this page is the one page over this origin's store for its surface, from now until it closes. Two pages over
 * one store would each take up the other's attempts as its own and write over the other's kept states, so the second
 * is told no, and builds no machine. When `waitMs > 0` (such as a native Android relaunch racing a destroyed WebView's
 * asynchronous renderer teardown), wait briefly for the outgoing page's lock to clear before giving up.
 */
export function single(surface: AlphaSurface = currentSurface(), waitMs = 0): Promise<boolean> {
  if (!("locks" in navigator)) return Promise.resolve(true);
  const name = lockNameFor(surface);
  if (waitMs <= 0 || typeof AbortSignal !== "function" || typeof AbortSignal.timeout !== "function") {
    return new Promise((told) => {
      navigator.locks.request(name, { ifAvailable: true }, (lock) => {
        told(lock !== null);
        return lock === null ? undefined : new Promise<never>(() => {});
      }).catch(() => {
        told(true);
      });
    });
  }
  return new Promise((told) => {
    const signal = AbortSignal.timeout(waitMs);
    navigator.locks.request(name, { signal }, (lock) => {
      if (signal.aborted || lock === null) {
        told(false);
        return undefined;
      }
      told(true);
      return new Promise<never>(() => {});
    }).catch((error: unknown) => {
      const nameOfError = typeof error === "object" && error !== null && "name" in error ? (error as { name?: unknown }).name : undefined;
      told(!(signal.aborted || nameOfError === "AbortError" || nameOfError === "TimeoutError"));
    });
  });
}
