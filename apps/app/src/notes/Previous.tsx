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
import { EarlierNotes, earlierReadLoaded } from "./previous.vibe";
import { From } from "../runtime/index.vibe";

const previousListLayer = "notes-previous-list";
const previousNoteLayer = "notes-previous-note";
const previousFailedLayer = "notes-previous-failed";
const retry = { type: "retry" } as const;

export function Previous({ runtime, captureNotesReturn }: {
  readonly runtime: Alpha["runtime"];
  readonly captureNotesReturn: (owner: number) => ((anchor: Element) => boolean) | undefined;
}) {
  const machine = useMachine(runtime);
  const notes = runtime.runSync(EarlierNotes);
  const byNumber = useSyncExternalStore(notes.subscribe, notes.snapshot, notes.snapshot);
  const panelRef = useRef<HTMLElement>(null);
  const oldRef = useRef<HTMLElement>(null);
  const proposedRetryRef = useRef<{ attempt: { request?: Parameters<typeof earlierReadLoaded>[0] }; owner: number; source: number; confirmed: (anchor: Element) => boolean } | undefined>(undefined);
  const state = machine.state;
  if (!state?.showing) return null;
  const send = (event: Event) => void machine.send(event, From.owner);
  const can = (event: Event) => machine.can(event, "Owner");
  const opened = state.old > 0 ? byNumber.get(state.old) : undefined;
  const back = opened === undefined ? { type: "backToNotes" } as const : { type: "closeOld" } as const;
  const failed = state.read.status === "Failed";
  const observed = (state.read.status === "Loaded" || failed) && state.owner === state.asked && state.owner > 0
    && (state.old === 0 || opened !== undefined);
  const layer = observed ? failed ? previousFailedLayer : opened === undefined ? previousListLayer : previousNoteLayer : undefined;
  const offersRetry = layer === previousFailedLayer && can(retry);
  const nextLayer = opened === undefined ? "notes-list" : previousListLayer;
  const sameReading = (current: PreviousState) => current.owner === state.owner && current.read.ticket === state.read.ticket;
  const readPrevious = () => runtime.runSync(Effect.flatMap(Machine, (current) => current.get()));
  const captureBack = (button: HTMLButtonElement) => {
    if (!observed) return undefined;
    const before = readPrevious();
    const panel = panelRef.current;
    const old = oldRef.current;
    if (!panel?.contains(button) || !sameReading(before) || !before.showing || before.read.status !== state.read.status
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
  const captureRetry = (button: HTMLButtonElement) => {
    const before = readPrevious();
    const panel = panelRef.current;
    if (!offersRetry || !panel?.contains(button) || !sameReading(before) || !before.showing || before.old !== 0
      || before.read.status !== "Failed" || before.asked !== before.owner) return undefined;
    const attempt: { request?: Parameters<typeof earlierReadLoaded>[0] } = {};
    return { attempt, source: before.read.ticket, owner: before.owner, confirmed: (anchor: Element) => {
      const request = attempt.request;
      const after = readPrevious();
      return request !== undefined && anchor === panel && panelRef.current === panel && panel.isConnected
        && !button.isConnected && after.showing && after.old === 0 && after.owner === before.owner
        && after.asked === before.owner && after.read.status === "Loaded" && after.read.ticket === request.ticket
        && panel.dataset.alphaPreviousRead === String(request.ticket);
    } };
  };
  const bindRetry = (button: HTMLButtonElement | null) => {
    if (!button || !offersRetry) return;
    return thinScreenDestination(button, () => {
      proposedRetryRef.current = captureRetry(button);
      return proposedRetryRef.current?.confirmed;
    }, `${state.owner}/${state.read.ticket}`, "read");
  };
  const tryAgain = (button: HTMLButtonElement) => {
    const captured = proposedRetryRef.current ?? captureRetry(button);
    proposedRetryRef.current = undefined;
    const moved = machine.send(retry, From.owner);
    reportScreenPress(button, moved.then(async (result) => {
      if (!Exit.isSuccess(result)) return false;
      const request = result.value.out[0];
      if (!captured || !request || request.owner !== captured.owner || request.ticket !== captured.source + 1) return () => false;
      captured.attempt.request = request;
      const loaded = await runtime.runPromise(earlierReadLoaded(request));
      return () => {
        const panel = panelRef.current;
        return loaded && panel !== null && seeScreen(button.ownerDocument)?.root?.contains(panel) === true
          && panel.getClientRects().length > 0 && captured.confirmed(panel);
      };
    }));
  };
  const rows = (values: typeof state.olds) => values.map(({ id, kind }) => {
    const note = byNumber.get(id);
    if (note === undefined) return null;
    const open = { type: "openOld", id } as const;
    return <NoteRow key={id} data-consequence="none" title={note.title || "Untitled"} date="" preview={note.body || note.details.join("\n")} voice={kind === "Voice"}
      onClick={can(open) ? () => send(open) : undefined} />;
  });
  return (
    <section ref={panelRef} aria-label="Previous notes" data-alpha-thin-layer={layer}
      data-alpha-previous-read={layer === previousListLayer ? state.read.ticket : undefined}
      data-alpha-thin-describe={observed ? "" : undefined} className="flex min-h-0 flex-1 flex-col">
      <AppHeader title={opened === undefined ? "Previous notes" : opened.title || "Untitled"} withholdTitle={opened !== undefined} detail={opened !== undefined} leading={can(back) && <Button size="icon" variant="ghost"
        data-alpha-thin-control={observed ? nextLayer : undefined} ref={observed ? bindBack : undefined}
        data-screen-press-receipt={observed ? "" : undefined}
        aria-label={opened === undefined ? "Return to Notes" : "Back to previous notes"} onClick={(event) => leave(event.currentTarget)}><ChevronLeft /></Button>} />
      <div className={cn("flex min-h-0 flex-1 touch-pan-y flex-col gap-3 overflow-y-auto px-4", dockClearance)}>
        {state.read.status === "Loading" && <Spinner className="self-center" label="Reading previous notes" />}
        {failed && <Alert variant="warn">Couldn't load previous notes
          {can(retry) && <Button className="ml-2" size="sm" ref={offersRetry ? bindRetry : undefined}
            data-alpha-thin-control={offersRetry ? previousListLayer : undefined} data-screen-press-receipt={offersRetry ? "" : undefined}
            onClick={(event) => tryAgain(event.currentTarget)}>Try again</Button>}
        </Alert>}
        {opened ? <article data-screen-withheld="" ref={oldRef} className="mx-auto w-full max-w-3xl whitespace-pre-wrap px-2 py-4">
          <p>{opened.body}</p>
          {opened.details.length > 0 && <p>{opened.details.join("\n\n")}</p>}
        </article> : <div data-screen-withheld="" className="contents">
          {state.read.status === "Loaded" && state.olds.length === 0 && state.binned.length === 0 && <EmptyState icon={<Folder className="size-10" />} title="No previous notes" />}
          {rows(state.olds)}
          {state.binned.length > 0 && <h2 className="px-2 pt-3 text-sm font-semibold text-muted-foreground">Recently deleted</h2>}
          {rows(state.binned)}
        </div>}
      </div>
    </section>
  );
}
