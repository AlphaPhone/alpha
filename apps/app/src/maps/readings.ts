// spec/app/maps/connection.md, "A tile is asked of Cloud once at a time: another drawing of it waits on the same answer, and the read stops only when nothing waits on it"
import { tileReadStops } from "../../gen/app__maps__connection.ts";

/** A read Cloud is answering: its answer, how to stop it, and how many drawings wait on it. */
interface Reading<A> {
  readonly answer: Promise<A>;
  readonly stop: AbortController;
  waiting: number;
}

/** The reads under way, by key: one per key, shared by every drawing that waits on it. */
export function sharedReads<A>() {
  const readings = new Map<string, Reading<A>>();
  return {
    /** The answer for `key`, from the read under way or from `read`, which stops once no drawing waits on it; this drawing stops waiting when `signal` aborts. @throws {never} */
    join(key: string, signal: AbortSignal, read: (signal: AbortSignal) => Promise<A>): Promise<A> {
      const known = readings.get(key);
      const stop = known?.stop ?? new AbortController();
      const reading: Reading<A> = known ?? { answer: read(stop.signal), stop, waiting: 0 };
      if (known === undefined) {
        readings.set(key, reading);
        const settled = () => { if (readings.get(key) === reading) readings.delete(key); };
        reading.answer.then(settled, settled);
      }
      reading.waiting += 1;
      return new Promise<A>((resolve, reject) => {
        const leave = () => {
          reading.waiting -= 1;
          if (tileReadStops(reading.waiting)) {
            if (readings.get(key) === reading) readings.delete(key);
            reading.stop.abort();
          }
          reject(new DOMException("The map tile is no longer needed.", "AbortError"));
        };
        if (signal.aborted) return leave();
        signal.addEventListener("abort", leave, { once: true });
        reading.answer.then(
          (answer) => { signal.removeEventListener("abort", leave); reading.waiting -= 1; resolve(answer); },
          (failure: Error) => { signal.removeEventListener("abort", leave); reading.waiting -= 1; reject(failure); },
        );
      });
    },
    /** Forgets every read under way, for a runtime that is closing. @throws {never} */
    clear(): void {
      readings.clear();
    },
  };
}
