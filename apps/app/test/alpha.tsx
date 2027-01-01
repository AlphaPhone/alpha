import { Cause, type Context, Effect, Exit, type Layer, type ManagedRuntime, Stream } from "effect";
import { TestClock } from "effect/testing";
import { act } from "react";
import { createRoot } from "react-dom/client";
import { expect, onTestFinished, vi } from "vitest";
import { Machine as Inbox } from "../gen/app__inbox.effect.vibe";
import { Machine as Phone } from "../gen/app__phone.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { App } from "../src/App.tsx";
import { type Mount, type Place, mounts as every } from "../src/areas.ts";
import { boot } from "../src/boot.tsx";
import type { AlphaSurface } from "../src/surface.ts";
import type { Platform } from "../src/platform/platform.vibe";
import type inbox from "../src/inbox/index.tsx";
import type { Alpha } from "../src/runtime/area.tsx";
import { pressButton } from "./fakes/phone.ts";
import type { Scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";

const environment = globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean };

/** `work` under React's act in Node, where happy-dom draws only what act flushes; as it is in a browser, which draws by itself. */
export async function drawn(work: () => unknown) {
  if (environment.IS_REACT_ACT_ENVIRONMENT) await act(async () => { await work(); });
  else await work();
}

/** Run React under act: for a journey in Node, before `open`. */
export function underAct() {
  environment.IS_REACT_ACT_ENVIRONMENT = true;
}

/** Give the native Browser fake the page bounds a device would supply. */
export function layOutNativePage(rectangle: DOMRect | ((node: HTMLElement) => DOMRect | undefined)): void {
  const measure: unknown = Reflect.get(HTMLElement.prototype, "getBoundingClientRect");
  if (typeof measure !== "function") throw new Error("The DOM fixture cannot measure elements");
  const laidOut = vi.spyOn(HTMLElement.prototype, "getBoundingClientRect").mockImplementation(function (this: HTMLElement) {
    const custom = typeof rectangle === "function" ? rectangle(this) : this.hasAttribute("data-alpha-browser-page") ? rectangle : undefined;
    if (custom !== undefined) return custom;
    const measured: unknown = Reflect.apply(measure, this, []);
    if (!(measured instanceof DOMRect)) throw new Error("The DOM fixture measured an invalid rectangle");
    return measured;
  });
  onTestFinished(() => laidOut.mockRestore());
}

/** Alpha's screens at `places` alone: what a journey passes `open`, so that it loads only what it draws. */
export const only = (...places: Place[]) => every.filter((mount) => places.includes(mount.at));

/** Mount the worked example in place of the launcher's full assistant. */
export const askExample: readonly Mount[] = [{ at: "assistant", load: () => import("../src/ask/index.tsx") }];

/** The lines the worked example displays to the owner. */
export const askExampleLines = () => [...document.querySelectorAll("section[aria-label='Ask Alpha'] ol li")].map((line) => line.textContent);

/** Wait for the reviewed number to appear in the open Phone keypad. */
export const filledPhoneKeypad = (alpha: Alpha, digits: number) =>
  until(alpha, alpha.runtime, Phone, (state) => state.front && state.tab === "Keypad" && state.digits === digits);

const closing: (() => Promise<void>)[] = [];
/** What each open Alpha was opened with: the world a journey moves, and the screens its `until` loads. */
const opened = new WeakMap<Alpha, {
  readonly world?: Scene;
  readonly mounts: readonly Mount[];
  readonly stopping: AbortController;
  readonly waiting: Set<Promise<void>>;
}>();

/** Reset document-level styles, alpha data attributes, fake browser overlays, and visibility state between tests. */
export function resetDocument() {
  if (typeof document === "undefined") return;
  document.documentElement.style.fontSize = "";
  document.documentElement.style.removeProperty("--alpha-own-text-scale");
  document.documentElement.style.removeProperty("--alpha-native-inset-top");
  document.documentElement.style.removeProperty("--alpha-native-inset-bottom");
  document.documentElement.style.removeProperty("--alpha-viewport-height");
  for (const attr of [...document.documentElement.attributes]) {
    if (attr.name.startsWith("data-alpha-")) document.documentElement.removeAttribute(attr.name);
  }
  for (const surface of [...document.querySelectorAll("[data-fake-browser-page]")]) surface.remove();
  Object.defineProperty(document, "visibilityState", { configurable: true, get: () => "visible" });
}

/** Close every Alpha the test opened, and forget what it stored: for `afterEach`. */
export async function closeAll() {
  for (const close of closing.splice(0)) await close();
  localStorage.clear();
  resetDocument();
}

/**
 * Alpha as main.tsx opens it, over this page's localStorage, the fake world and a clock at the world's time, which
 * the test moves. `mounts` are the screens it draws: every screen of Alpha, or the journey's own. `close` is the
 * process dying.
 */
export async function open(world: Scene, mounts: readonly Mount[] = every) {
  return openOver(fakeWorld(world), mounts, world);
}

/** Alpha over `platform`, which a journey with real services builds itself (test/eliza/world.vibe). */
export async function openOver(
  platform: Layer.Layer<Platform>,
  mounts: readonly Mount[] = every,
  options?: Scene | boolean | { readonly world?: Scene; readonly requireNativeSignIn?: boolean; readonly surface?: AlphaSurface },
) {
  const world: Scene | undefined = typeof options === "object" && options !== null
    ? ("world" in options || "requireNativeSignIn" in options || "surface" in options ? options.world : options as Scene)
    : undefined;
  const surface = typeof options === "object" && options !== null && "surface" in options ? options.surface : undefined;
  const requireNativeSignIn = typeof options === "boolean"
    ? options
    : typeof options === "object" && options !== null && "requireNativeSignIn" in options
      ? options.requireNativeSignIn === true
      : false;
  const alpha = boot(platform, mounts, { requireNativeSignIn, surface });
  const fixture = { world, mounts, stopping: new AbortController(), waiting: new Set<Promise<void>>() };
  opened.set(alpha, fixture);
  const host = document.body.appendChild(document.createElement("div"));
  const root = createRoot(host);
  await drawn(async () => {
    root.render(<App alpha={alpha} />);
    await alpha.runtime.runPromise(Effect.void);
  });
  let open = true;
  const close = async () => {
    if (!open) return;
    open = false;
    fixture.stopping.abort();
    await Promise.allSettled(fixture.waiting);
    try {
      await drawn(() => root.unmount());
    } finally {
      host.remove();
      await alpha.dispose();
    }
  };
  closing.push(close);
  return { alpha, close };
}

/** Wait, with every screen of `alpha` loaded, until the machine `key` names in `runtime` reaches a state `ok` accepts, and React has drawn it. */
export async function until<I, S>(alpha: Alpha, runtime: ManagedRuntime.ManagedRuntime<I, unknown>, key: Context.Key<I, { readonly changes: Stream.Stream<S> }>, ok: (state: S) => boolean) {
  const fixture = opened.get(alpha);
  let failure: Cause.Cause<unknown> | undefined;
  const waiting = drawn(async () => {
    await Promise.allSettled((fixture?.mounts ?? []).map((mount) => mount.load()));
    const outcome = await runtime.runPromiseExit(Effect.flatMap(key, (machine) => Stream.runHead(Stream.filter(machine.changes, ok))), { signal: fixture?.stopping.signal });
    if (Exit.isFailure(outcome)) failure = outcome.cause;
  });
  fixture?.waiting.add(waiting);
  try {
    await waiting;
    if (failure !== undefined) throw Cause.squash(failure);
  } finally {
    fixture?.waiting.delete(waiting);
  }
}

/** Send `alpha` to Home and wait until its trail is empty. */
export async function goHome(alpha: Alpha) {
  await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goHome" }))));
  await until(alpha, alpha.runtime, Shell, (state) => state.trail.length === 0);
}

/** Let `ms` pass, in the world and on the clock of `alpha`. */
export const later = (alpha: Alpha, ms: number) => drawn(() => {
  const world = opened.get(alpha)?.world;
  if (world) world.now += ms;
  return alpha.runtime.runPromise(TestClock.adjust(ms));
});

/** Flush the screen action before advancing the test clock through its 150 ms settling period. */
export async function screenReceipt<T>(alpha: Alpha, start: () => Promise<T>): Promise<T> {
  const { promise, resolve } = Promise.withResolvers<T>();
  await drawn(() => resolve(start()));
  await later(alpha, 150);
  return promise;
}

/** Wait for the shell to mount Home, advance its startup clock and wait for React to remove the cover. */
export async function coverLifted(alpha: Alpha) {
  const cover = () => document.querySelector('[role="status"][aria-label="Loading Alpha"]');
  await expect.poll(() => document.querySelector("[data-alpha-home-layer]")).not.toBeNull();
  for (let waited = 0; waited < 2500 && cover(); waited += 500) await later(alpha, 500);
  await expect.poll(cover).toBeNull();
}

/** Let `ms` pass in the world while no Alpha is open: the next one opens that much later. */
export function asleep(world: Scene, ms: number) {
  world.now += ms;
}

/** What a screen reader names `node`: its aria-label, else its words, each labelled image read as its label and what is hidden left out. */
export const heard = (node: Node): string => {
  if (!(node instanceof Element)) return node.textContent ?? "";
  if (node.getAttribute("aria-hidden") === "true") return "";
  return node.getAttribute("aria-label") ?? [...node.childNodes].map(heard).join("");
};

/** The button whose accessible name is `name`, if one is shown: Home held under an app shows none. */
export const button = (name: string | RegExp) => [...document.querySelectorAll("button")].filter((found) => !found.closest("[data-alpha-home-layer][inert]")).find((found) => {
  const label = heard(found);
  return typeof name === "string" ? label === name : label.trim().search(name) !== -1;
});

function activate(found: HTMLButtonElement | undefined, name: string | RegExp, quint?: string) {
  if (!found) throw new Error(`no button ${name}`);
  if (quint && found.closest<HTMLElement>("[data-story][data-quint]")?.dataset.quint !== quint) {
    throw new Error(`button ${name} must exercise ${quint} on its linked story`);
  }
  found.click();
}

export const press = (name: string | RegExp, quint?: string) => drawn(() => activate(button(name), name, quint));

/** Choose an item from Chat actions as a keyboard user does. */
export function chatAction(item: string) {
  act(() => {
    const trigger = button("Chat actions");
    if (!trigger) throw new Error("no chat actions");
    trigger.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
  });
  act(() => {
    const chosen = [...document.querySelectorAll("[role=menuitem]")].find((one) => one.textContent === item);
    if (!(chosen instanceof HTMLElement)) throw new Error(`no chat action ${item}`);
    chosen.click();
  });
}

/** Choose `item` from the menu `trigger` opens, as a keyboard user does. */
export const choose = async (trigger: string, item: string) => {
  await drawn(() => button(trigger)?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true })));
  await drawn(() => [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((one) => one.textContent === item)?.click());
};

/** Pick the option `label` names from the Select `trigger` opens, by the keyboard, as a person can. */
export async function pick(trigger: HTMLElement | null, label: string | RegExp) {
  if (!trigger) throw new Error(`no select for ${String(label)}`);
  await drawn(() => {
    trigger.focus();
    trigger.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
  });
  await vi.waitFor(() => expect(document.querySelector("[role=listbox]")).not.toBeNull());
  const option = [...document.querySelectorAll<HTMLElement>("[role=option]")].find((one) => typeof label === "string" ? one.textContent === label : label.test(one.textContent ?? ""));
  if (!option) throw new Error(`no option ${String(label)}`);
  await drawn(() => {
    option.focus();
    option.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true, cancelable: true }));
  });
  await vi.waitFor(() => expect(document.querySelector("[role=listbox]")).toBeNull());
}

/** Press the button named `name` on the sheet or dialog on top, where the page behind it may hold one of the same name. */
export const pressOnTop = (name: string, quint?: string) => drawn(() => {
  const top = [...document.querySelectorAll("[role=dialog], [role=alertdialog]")].at(-1);
  const found = top && [...top.querySelectorAll("button")].find((one) => (one.getAttribute("aria-label") ?? one.textContent) === name);
  activate(found, `${name} on top`, quint);
});

/** Set `field` to `text` as typing does, so React hears the input event. */
export function typeInto(field: HTMLInputElement | HTMLTextAreaElement, text: string) {
  Object.getOwnPropertyDescriptor(Object.getPrototypeOf(field) as object, "value")?.set?.call(field, text);
  field.dispatchEvent(new Event("input", { bubbles: true }));
}

/** Press the Home tile that opens `view`. */
const pressTile = (view: string) => drawn(() => {
  const tile = document.querySelector<HTMLButtonElement>(`[data-home-tile='view:${view}']`);
  if (!tile) throw new Error(`No ${view} home tile`);
  tile.click();
});

/** Open Inbox from Home, wait until `letters`, its runtime, has read the owner's mail, and go back Home. */
export async function readInboxFirst(alpha: Alpha, letters: ReturnType<typeof inbox.runtime>) {
  await pressTile("Inbox");
  await until(alpha, letters, Inbox, (state) => state.list.status === "Loaded" && state.selected.account !== 0);
  await hardware("back");
}

/** The words `element` shows on screen, leaving out what only a screen reader hears. */
export function shownWords(element: Element | null | undefined) {
  const copy = element?.cloneNode(true);
  if (!(copy instanceof Element)) return undefined;
  for (const hidden of copy.querySelectorAll(".sr-only")) hidden.remove();
  return copy.textContent?.trim();
}

/** All the text the page holds, as a journey reads it to see what is shown. */
export const shownText = () => document.body.textContent ?? "";

/** The input whose accessible name is `name`, or null while none is drawn. */
export const input = (name: string) => document.querySelector<HTMLInputElement>(`input[aria-label="${name}"]`);

/** Type `text` into the field whose accessible name is `name`, as a person does: React hears the input event. */
export const fill = (name: string, text: string) => drawn(() => {
  const found = [...document.querySelectorAll<HTMLInputElement | HTMLTextAreaElement>("input, textarea")].find((field) => field.getAttribute("aria-label") === name);
  if (!found) throw new Error(`no field ${name}`);
  typeInto(found, text);
});

/** The visibility events Android delivers before Alpha next draws. */
export const seen = (visible: boolean, ...following: boolean[]) => drawn(() => {
  for (const shown of [visible, ...following]) {
    Object.defineProperty(document, "visibilityState", { configurable: true, get: () => (shown ? "visible" : "hidden") });
    document.dispatchEvent(new Event("visibilitychange"));
  }
});

/** Hand Alpha a hardware button, as the phone does. */
export const hardware = (pressed: "back" | "home") => drawn(() => pressButton(pressed));
