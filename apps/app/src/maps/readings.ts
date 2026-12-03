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
      if (signal.aborted) return Promise.reject(new DOMException("The map tile is no longer needed.", "AbortError"));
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
        let waits = true;
        const done = () => {
          signal.removeEventListener("abort", leave);
          stop.signal.removeEventListener("abort", leave);
          if (waits) reading.waiting -= 1;
          waits = false;
        };
        function leave() {
          done();
          if (tileReadStops(reading.waiting)) {
            if (readings.get(key) === reading) readings.delete(key);
            reading.stop.abort();
          }
          reject(new DOMException("The map tile is no longer needed.", "AbortError"));
        }
        signal.addEventListener("abort", leave, { once: true });
        stop.signal.addEventListener("abort", leave, { once: true });
        reading.answer.then(
          (answer) => { if (waits) { done(); resolve(answer); } },
          (failure: Error) => { if (waits) { done(); reject(failure); } },
        );
      });
    },
    /** The answer for `key`, asked ahead by a drawing that never stops waiting, so the read runs until Cloud answers. @throws {never} */
    ahead(key: string, read: (signal: AbortSignal) => Promise<A>): Promise<A> {
      return this.join(key, new AbortController().signal, read);
    },
    /** Stops every read under way when its account is retired or the runtime closes. @throws {never} */
    clear(): void {
      for (const reading of readings.values()) reading.stop.abort();
      readings.clear();
    },
  };
}
