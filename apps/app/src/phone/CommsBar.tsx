// spec/app/phone/comms.md, "Story: Address the person or Alpha from one bar"; spec/app/phone/comms.md, "Story: Never lose End"
import { Button, Input, Mark, cn, useAssistantBarDrag } from "@repo/ui";
import { Effect, Exit, type ManagedRuntime } from "effect";
import { ArrowUp, Mic } from "lucide-react";
import { type ReactNode, use, useCallback, useMemo, useRef, useState } from "react";
import { Machine as ShellMachine, canGoBack } from "../../gen/app__shell.effect.vibe";
import type { Shell } from "../../gen/app__shell.ts";
import { useMachine as useShell } from "../../gen/app__shell.react.ts";
import { Machine as PhoneMachine, canSearch as canSearchPhone } from "../../gen/app__phone.effect.vibe";
import { useMachine as usePhone } from "../../gen/app__phone.react.ts";
import type { Machine as CommsMachine } from "../../gen/app__phone__comms.effect.vibe";
import { useMachine as useComms } from "../../gen/app__phone__comms.react.ts";
import { openAlphaOverlay } from "../platform/index.vibe";
import { LayerAssistantTarget } from "../shell/ui.tsx";
import { StandaloneView, currentSurface } from "../surface.ts";
import { Dialer, type Dialing } from "./phone.vibe";
import { CommsPrompts, commsHeld } from "./comms.vibe";
import { shallow, useStore, useTyped } from "../runtime/ui.tsx";
import { From } from "../runtime/index.vibe";

/** The services for the targets in the communications dock. */
export type CommsServices = CommsMachine | ShellMachine | PhoneMachine | Dialer | CommsPrompts;
type DockRuntime = ManagedRuntime.ManagedRuntime<CommsServices, unknown>;
const holdMovement = 10;
const dockOpenOf = (shell: Shell | undefined) => shell?.assistant === "Sheet" || shell?.assistant === "Full";
const barOf = (shell: Shell | undefined) => shell && { assistant: shell.assistant, view: shell.trail.at(-1) };
const soughtOf = (dialing: Dialing) => dialing.sought;

interface QueryFilter {
  value: string;
  /** Takes what was typed; the field shows it until what this returns has settled, and never where it returns nothing. */
  onChange: (query: string) => Promise<unknown> | undefined;
  maxLength?: number;
}

export interface CommsBarProps {
  runtime: DockRuntime;
  /** What the owner can write or do while the sheet is closed. */
  closed?: ReactNode | ((ask: (query: string) => void, talk: (() => void) | undefined) => ReactNode);
  messageDraft?: boolean;
  /** An app's actions beside the closed Ask Alpha field. */
  actions?: ReactNode;
  /** The person this view is about. */
  person?: { label: string; initials: string };
  /** Runs just before the bar raises Ask Alpha or starts Talk, e.g. to drop a typed list filter. */
  onBeforeOpen?: () => void;
}

/** The sheet's detent is owned by the shell, and also controls which composer can take focus. */
export function useCommsDock(runtime: ManagedRuntime.ManagedRuntime<ShellMachine, unknown>) {
  const { state: open } = useShell(runtime, dockOpenOf);
  return {
    open,
    close: () => {
      void runtime.runPromiseExit(Effect.gen(function* () {
        const shell = yield* ShellMachine;
        for (let step = 0; step < 2; step += 1) {
          const current = yield* shell.get();
          if (current.assistant === "Bar" || !canGoBack(current)) break;
          yield* Effect.exit(shell.send({ type: "goBack" }));
        }
      }));
    },
  };
}

const phoneFilters = new WeakMap<object, { pending: Promise<unknown>; gen: number }>();

function phoneFilterState(runtime: object) {
  let held = phoneFilters.get(runtime);
  if (held === undefined) {
    held = { pending: Promise.resolve(), gen: 0 };
    phoneFilters.set(runtime, held);
  }
  return held;
}

function clearPhoneFilter(runtime: DockRuntime) {
  const held = phoneFilterState(runtime);
  const token = ++held.gen;
  const wait = held.pending;
  runtime.runSync(Effect.flatMap(Dialer, (dialer) => dialer.set({ sought: "", filterLabel: "" })));
  return runtime.runPromiseExit(Effect.gen(function* () {
    yield* Effect.promise(() => wait);
    if (held.gen !== token) return;
    const handset = yield* PhoneMachine;
    if (!canSearchPhone(yield* handset.get(), false)) return;
    yield* (yield* Dialer).set({ sought: "", filterLabel: "" });
    yield* Effect.exit(handset.send({ type: "search", typed: false }));
  }));
}

/**
 * The owner side of the dock. While the sheet is open, Ask Alpha supplies the only composer.
 * @model spec/app/phone/comms.md
 */
export function CommsBar({ runtime, closed, person, actions, onBeforeOpen, messageDraft = false }: CommsBarProps) {
  const standaloneView = use(StandaloneView);
  const draftOnly = standaloneView === "Messages" && messageDraft;
  const comms = useComms(runtime);
  const shell = useShell(runtime, barOf, shallow);
  const holdRef = useRef<{ id: number; x: number; y: number; cancel: () => void }>(undefined);
  const skipTapRef = useRef(false);
  const release = useCallback(() => {
    holdRef.current?.cancel();
    holdRef.current = undefined;
  }, []);
  const holdButton = useCallback((node: HTMLButtonElement | null) => {
    if (node) return release;
  }, [release]);
  const standaloneApp = currentSurface().mode === "app";
  const raise = { type: "raise", detent: "Sheet" } as const;
  const opening = standaloneApp || shell.can(raise);
  const open = async (query = "") => {
    if (!opening) return;
    onBeforeOpen?.();
    if (shell.state?.view === "Phone") void clearPhoneFilter(runtime);
    const text = query.trim();
    if (standaloneApp) {
      await runtime.runPromise(openAlphaOverlay("comms-bar", text || undefined, false));
      return;
    }
    const about = comms.state?.key;
    const request = about !== undefined ? ({ type: "requestTyped", about, request: text } as const) : undefined;
    if (text !== "" && request !== undefined && comms.can(request, "Owner")) await comms.send(request, From.owner);
    const raised = await shell.send(raise);
    if (Exit.isSuccess(raised) && text !== "" && about !== undefined) {
      await runtime.runPromise(Effect.flatMap(CommsPrompts, (prompts) => prompts.submit({ about, text })));
    }
  };
  const pull = useAssistantBarDrag({ onRelease: ({ direction }) => { if (direction === "up") void open(); } });
  const layer = use(LayerAssistantTarget);
  const raised = shell.state?.assistant === "Sheet" || shell.state?.assistant === "Full";
  const ownsMenu = messageDraft && layer?.closest('[data-alpha-menu-dialog="messages"]');
  if (!shell.state || (raised && !ownsMenu)) return null;
  const { view } = shell.state;
  const talk = () => {
    if (standaloneApp) {
      onBeforeOpen?.();
      if (view === "Phone") void clearPhoneFilter(runtime);
      void runtime.runPromise(openAlphaOverlay("comms-bar", undefined, true));
      return;
    }
    const about = comms.state?.key;
    if (!opening || !about || (view !== "Phone" && view !== "Messages" && view !== "Contacts")) return;
    onBeforeOpen?.();
    if (view === "Phone") void clearPhoneFilter(runtime);
    void runtime.runPromise(Effect.flatMap(CommsPrompts, (prompts) => prompts.talk({ about, view })));
  };
  const phone = view === "Phone";
  const placeholder = phone ? "Call or ask" : person ? `Ask about ${person.label.split(" ")[0]}` : "Ask Alpha";
  return (
    <div data-alpha-comms-dock="" data-alpha-standalone-draft={draftOnly ? "" : undefined} data-host-chrome="" hidden={raised} inert={raised}
      className={cn("sticky bottom-0 z-dock mx-[3.9%] mt-auto mb-[max(clamp(1.5rem,6.8vw,1.75rem),calc(var(--alpha-safe-bottom,env(safe-area-inset-bottom))_+_0.75rem))] flex min-h-[clamp(4rem,18vw,4.625rem)] shrink-0 items-center gap-1 rounded-dock bg-secondary py-1.5 pr-2 pl-2.25 shadow-dock dark:shadow-dock-dark",
        person && !closed && "shadow-none ring-[1.5px] ring-primary ring-inset dark:shadow-none", raised && "hidden")} {...(opening && !ownsMenu ? pull : {})}>
      {!draftOnly && <Button ref={holdButton} size="icon" aria-label="Open Alpha" className="size-11 shrink-0 touch-none overflow-hidden bg-alpha text-alpha-foreground hover:bg-alpha/90" disabled={!opening}
        onPointerDown={(event) => {
          if (!event.isPrimary || event.button !== 0) return;
          release();
          skipTapRef.current = false;
          const id = event.pointerId;
          event.currentTarget.setPointerCapture?.(id);
          const fiber = runtime.runFork(commsHeld(() => {
            if (holdRef.current?.id !== id) return;
            skipTapRef.current = true;
            talk();
          }));
          holdRef.current = { id, x: event.clientX, y: event.clientY, cancel: () => fiber.interruptUnsafe() };
        }}
        onPointerMove={(event) => {
          const from = holdRef.current;
          if (!from || from.id !== event.pointerId || Math.hypot(event.clientX - from.x, event.clientY - from.y) <= holdMovement) return;
          skipTapRef.current = true;
          release();
        }}
        onPointerUp={release} onPointerCancel={release} onLostPointerCapture={release}
        onContextMenu={(event) => event.preventDefault()}
        onClick={(event) => {
          if (event.detail === 0 || !skipTapRef.current) void open();
          skipTapRef.current = false;
        }}><Mark className="size-[118%]" aria-hidden /></Button>}
      {opening && actions}
      {typeof closed === "function" ? closed((query) => void open(query), talk) : closed ?? <CommsQuery runtime={runtime} phone={phone} placeholder={placeholder} onAsk={(query) => void open(query)} onTalk={talk} />}
    </div>
  );
}

function CommsQuery({ runtime, phone, placeholder, onAsk, onTalk }: { runtime: DockRuntime; phone: boolean; placeholder: string; onAsk: (query: string) => void; onTalk: (() => void) | undefined }) {
  const machine = usePhone(runtime);
  const [draft, setDraft] = useState("");
  const sought = useStore(useMemo(() => runtime.runSync(Effect.map(Dialer, (dialer) => dialer.dialing)), [runtime]), soughtOf);
  const filterable = phone && machine.can({ type: "search", typed: true });
  const owned: QueryFilter | undefined = filterable ? {
    value: machine.state?.sought ? sought : "",
    onChange: (typed) => {
      const nonEmpty = typed.trim() !== "";
      const search = { type: "search", typed: nonEmpty } as const;
      const held = phoneFilterState(runtime);
      const sent = machine.can(search) ? (() => {
        held.gen += 1;
        runtime.runSync(Effect.flatMap(Dialer, (dialer) => dialer.set({ sought: typed, filterLabel: "" })));
        return machine.send(search);
      })() : !nonEmpty ? clearPhoneFilter(runtime) : undefined;
      if (sent === undefined) return;
      const prev = held.pending;
      held.pending = Promise.all([prev, sent.catch(() => undefined)]).then(() => undefined);
      return sent;
    },
  } : undefined;
  const [query, type, clearQuery] = useTyped(owned?.value ?? draft, owned?.onChange ?? ((text) => { setDraft(text); return undefined; }));
  return (
    <form data-screen-withheld={owned === undefined ? "" : undefined} className="flex min-w-0 flex-1 items-center gap-1" onSubmit={(event) => {
      event.preventDefault();
      const value = new FormData(event.currentTarget).get("query");
      if (typeof value !== "string") return;
      clearQuery();
      setDraft("");
      if (filterable) void clearPhoneFilter(runtime);
      onAsk(value.trim());
    }}>
      <Input key={owned ? "search" : "ask"} name="query" data-alpha-composer="" aria-label={placeholder} placeholder={placeholder}
        value={query} maxLength={owned?.maxLength} onChange={(event) => type(event.currentTarget.value)}
        className="h-11 min-w-0 flex-1 rounded-full border-0 bg-transparent py-2.75 pr-0.5 pl-2 shadow-none focus-visible:outline-none" />
      {query.trim() === "" && onTalk
        ? <Button size="icon" variant="ghost" type="button" data-screen-withheld="" aria-label="Talk" onClick={onTalk}><Mic /></Button>
        : <Button size="icon" variant="ghost" type="submit" data-screen-withheld="" aria-label="Ask Alpha"><ArrowUp /></Button>}
    </form>
  );
}
