// spec/app/notes/previous.md, "Story: Look at the notes from before"
import { Alert, AppHeader, Button, cn, dockClearance, EmptyState, NoteRow, Spinner } from "@repo/ui";
import { Effect, Exit } from "effect";
import { ChevronLeft, Folder } from "lucide-react";
import { useRef, useSyncExternalStore } from "react";
import { Machine } from "../../gen/app__notes__previous.effect.vibe";
import type { Event, Previous as PreviousState } from "../../gen/app__notes__previous.ts";
import { useMachine } from "../../gen/app__notes__previous.react.ts";
import { reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import type { Alpha } from "../runtime/ui.tsx";
import { EarlierNotes } from "./previous.vibe";
import { From } from "../runtime/index.vibe";

const previousListLayer = "notes-previous-list";
const previousNoteLayer = "notes-previous-note";

export function Previous({ runtime, captureNotesReturn }: {
  readonly runtime: Alpha["runtime"];
  readonly captureNotesReturn: (owner: number) => ((anchor: Element) => boolean) | undefined;
}) {
  const machine = useMachine(runtime);
  const notes = runtime.runSync(EarlierNotes);
  const byNumber = useSyncExternalStore(notes.subscribe, notes.snapshot, notes.snapshot);
  const panelRef = useRef<HTMLElement>(null);
  const oldRef = useRef<HTMLElement>(null);
  const state = machine.state;
  if (!state?.showing) return null;
  const send = (event: Event) => void machine.send(event, From.owner);
  const can = (event: Event) => machine.can(event, "Owner");
  const opened = state.old > 0 ? byNumber.get(state.old) : undefined;
  const back = opened === undefined ? { type: "backToNotes" } as const : { type: "closeOld" } as const;
  const observed = state.read.status === "Loaded" && state.owner === state.asked && state.owner > 0 && (state.old === 0 || opened !== undefined);
  const nextLayer = opened === undefined ? "notes-list" : previousListLayer;
  const sameReading = (current: PreviousState) => current.owner === state.owner && current.read.ticket === state.read.ticket;
  const readPrevious = () => runtime.runSync(Effect.flatMap(Machine, (current) => current.get()));
  const captureBack = (button: HTMLButtonElement) => {
    if (!observed) return undefined;
    const before = readPrevious();
    const panel = panelRef.current;
    const old = oldRef.current;
    if (!panel?.contains(button) || !sameReading(before) || !before.showing || before.read.status !== "Loaded"
      || before.old !== state.old || (opened === undefined ? old !== null : !old?.isConnected)) return undefined;
    if (old) {
      return (anchor: Element) => {
        const after = readPrevious();
        return anchor === panel && panelRef.current === panel && !old.isConnected && sameReading(after)
          && after.showing && after.read.status === "Loaded" && after.old === 0;
      };
    }
    const returned = captureNotesReturn(before.owner);
    if (!returned) return undefined;
    return (anchor: Element) => {
      const after = readPrevious();
      return !panel.isConnected && sameReading(after) && !after.showing && returned(anchor);
    };
  };
  const bindBack = (button: HTMLButtonElement | null) => {
    if (!button || !observed) return;
    return thinScreenDestination(button, () => captureBack(button), `${state.owner}/${state.read.ticket}/${state.old}`);
  };
  const leave = (button: HTMLButtonElement) => {
    const returned = captureBack(button);
    const moved = machine.send(back, From.owner);
    reportScreenPress(button, moved.then((result) => Exit.isSuccess(result) ? () => {
      if (!returned) return false;
      const root = seeScreen(button.ownerDocument)?.root;
      const selector = `[data-alpha-thin-layer="${nextLayer}"]`;
      const anchor = root?.matches(selector) ? root : root?.querySelector(selector);
      return anchor != null && anchor.getClientRects().length > 0 && returned(anchor);
    } : false));
  };
  const rows = (values: typeof state.olds) => values.map(({ id, kind }) => {
    const note = byNumber.get(id);
    if (note === undefined) return null;
    const open = { type: "openOld", id } as const;
    return <NoteRow key={id} data-consequence="none" title={note.title || "Untitled"} date="" preview={note.body || note.details.join("\n")} voice={kind === "Voice"}
      onClick={can(open) ? () => send(open) : undefined} />;
  });
  return (
    <section ref={panelRef} aria-label="Previous notes" data-alpha-thin-layer={observed ? opened === undefined ? previousListLayer : previousNoteLayer : undefined}
      data-alpha-thin-describe={observed ? "" : undefined} className="flex min-h-0 flex-1 flex-col">
      <AppHeader title={opened === undefined ? "Previous notes" : opened.title || "Untitled"} withholdTitle={opened !== undefined} detail={opened !== undefined} leading={can(back) && <Button size="icon" variant="ghost"
        data-alpha-thin-control={observed ? nextLayer : undefined} ref={observed ? bindBack : undefined}
        data-screen-press-receipt={observed ? "" : undefined}
        aria-label={opened === undefined ? "Return to Notes" : "Back to previous notes"} onClick={(event) => leave(event.currentTarget)}><ChevronLeft /></Button>} />
      <div data-screen-withheld="" className={cn("flex min-h-0 flex-1 touch-pan-y flex-col gap-3 overflow-y-auto px-4", dockClearance)}>
        {state.read.status === "Loading" && <Spinner className="self-center" label="Reading previous notes" />}
        {state.read.status === "Failed" && <Alert variant="warn">Couldn't load notes
          {can({ type: "retry" }) && <Button className="ml-2" size="sm" onClick={() => send({ type: "retry" })}>Try again</Button>}
        </Alert>}
        {opened ? <article ref={oldRef} className="mx-auto w-full max-w-3xl whitespace-pre-wrap px-2 py-4">
          <p>{opened.body}</p>
          {opened.details.length > 0 && <p>{opened.details.join("\n\n")}</p>}
        </article> : <>
          {state.read.status === "Loaded" && state.olds.length === 0 && state.binned.length === 0 && <EmptyState icon={<Folder className="size-10" />} title="No previous notes" />}
          {rows(state.olds)}
          {state.binned.length > 0 && <h2 className="px-2 pt-3 text-sm font-semibold text-muted-foreground">Recently deleted</h2>}
          {rows(state.binned)}
        </>}
      </div>
    </section>
  );
}
