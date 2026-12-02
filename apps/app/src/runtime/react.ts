import type { ManagedRuntime } from "effect";
import { useCallback, useState, useSyncExternalStore } from "react";
import { stamped } from "./reactor.vibe";
import { Time } from "./time.vibe";

type Can = (event: never, ...by: never[]) => boolean;

const timedCans = new WeakMap<object, WeakMap<Can, Can>>();

/** `can` asked at Alpha's latest time when it is called: one function per runtime and machine, so a memoized child that takes it re-renders only when what it shows changes. @throws {never} */
function timedCan<R>(runtime: ManagedRuntime.ManagedRuntime<R | Time, unknown>, can: Can): Can {
  const byCan = timedCans.get(runtime) ?? new WeakMap<Can, Can>();
  timedCans.set(runtime, byCan);
  const known = byCan.get(can);
  if (known) return known;
  const untimed = can as (event: unknown, ...by: unknown[]) => boolean;
  const timed = ((event: unknown, ...by: unknown[]) => untimed(stamped(event, runtime.runSync(Time.use((time) => time.latest()))), ...by)) as Can;
  byCan.set(can, timed);
  return timed;
}

/**
 * `use(runtime)`, the generated `useMachine`, with `can` asked at Alpha's latest time: a guard that reads an event's
 * `now` or an `untimed` `at` says in a screen what it will say when the event is sent. A screen writes `untimed` for
 * reactor-injected timestamps and reads no clock; any time-gated control that depends on a deadline passing must also
 * have a matching `timers` `Due` deadline in its shell so the state transitions when time arrives. `can` is the same
 * function on every render.
 */
export function useTimed<R, M extends { readonly state: unknown; readonly can: Can }>(runtime: ManagedRuntime.ManagedRuntime<R | Time, unknown>, use: (runtime: ManagedRuntime.ManagedRuntime<R | Time, unknown>) => M): M {
  const machine = use(runtime);
  if (machine.state === undefined) return machine;
  return { ...machine, can: timedCan(runtime, machine.can) };
}

/** Whether two values are equal at their first level: the same entries of an array, or the same fields of a record. A selector that builds a slice passes it as `equals`. @throws {never} */
export function shallow<T>(previous: T, next: T): boolean {
  if (Object.is(previous, next)) return true;
  if (typeof previous !== "object" || typeof next !== "object" || previous === null || next === null) return false;
  if (Array.isArray(previous) !== Array.isArray(next)) return false;
  const before = previous as Record<string, unknown>;
  const after = next as Record<string, unknown>;
  const keys = Object.keys(before);
  if (keys.length !== Object.keys(after).length) return false;
  return keys.every((key) => Object.hasOwn(after, key) && Object.is(before[key], after[key]));
}

/** What a screen reads from a store outside the machines: `snapshot` and `subscribe`, as `externalStore` and a shelf give them. */
export interface Readable<T> {
  readonly snapshot: () => T;
  readonly subscribe: (listener: () => void) => () => void;
}

/**
 * The store's value now, or the part `select` takes of it, re-rendering when that changes. `select` takes a part the
 * store keeps, such as one field, never a value it builds afresh. @throws {never}
 */
export function useStore<T>(store: Readable<T>): T;
export function useStore<T, S>(store: Readable<T>, select: (value: T) => S): S;
export function useStore<T, S>(store: Readable<T>, select?: (value: T) => S): T | S {
  const read: () => T | S = select === undefined ? store.snapshot : () => select(store.snapshot());
  return useSyncExternalStore(store.subscribe, read, read);
}

type TypedStore = {
  pending: number;
  typed: string;
  readonly subscribe: (listener: () => void) => () => void;
  readonly notify: () => void;
};

/**
 * A text field over machine state: what was typed shows at once, and the machine's own text shows again once every
 * edit sent from here has been answered. A machine answers after the change event that sent it, so a field that
 * showed only the machine's text would put back the text it had before each keystroke, moving the caret and losing
 * fast keys. `send` returns nothing for an edit it does not send, such as one the rules refuse: that text never shows.
 * A keystroke draws the field once for what was typed and once for the machine's change; an answer draws it again only
 * when the machine's text is not what the field already shows, as when the rules normalize or refuse it.
 */
export function useTyped(value: string, send: (text: string) => Promise<unknown> | undefined): readonly [string, (text: string) => void, () => void] {
  const [store] = useState<TypedStore>(() => {
    const listeners = new Set<() => void>();
    return {
      pending: 0,
      typed: value,
      subscribe: (listener) => {
        listeners.add(listener);
        return () => { listeners.delete(listener); };
      },
      notify: () => {
        for (const listener of listeners) listener();
      },
    };
  });
  const read = () => (store.pending > 0 ? store.typed : value);
  const shown = useSyncExternalStore(store.subscribe, read, read);
  const settle = () => {
    store.pending = Math.max(0, store.pending - 1);
    if (store.pending === 0) store.notify();
  };
  const type = (text: string) => {
    const sent = send(text);
    if (sent === undefined) return;
    store.pending += 1;
    store.typed = text;
    store.notify();
    void sent.then(settle, settle);
  };
  const clear = useCallback(() => {
    store.typed = "";
    store.notify();
  }, [store]);
  return [shown, type, clear] as const;
}
