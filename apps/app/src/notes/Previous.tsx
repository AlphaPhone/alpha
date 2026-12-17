// spec/app/notes/savedImport.md, "Story: Look at saved imported notes"
import { Alert, AppHeader, Button, cn, dockClearance, EmptyState, NoteRow, Spinner } from "@repo/ui";
import { Effect, Exit } from "effect";
import { ChevronLeft, Folder } from "lucide-react";
import { useRef, useSyncExternalStore } from "react";
import { Machine } from "../../gen/app__notes__savedImport.effect.vibe";
import type { Event, SavedNotes } from "../../gen/app__notes__savedImport.ts";
import { useMachine } from "../../gen/app__notes__savedImport.react.ts";
import { reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { suiteScreenDestination } from "../assistant/suite-web-screen.ts";
import type { Alpha } from "../runtime/ui.tsx";
import { SavedImportNotes, savedImportReadLoaded } from "./previous.vibe";
import { bindNotesDestination, showsNotesLayer } from "./present.ts";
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
  const notes = runtime.runSync(SavedImportNotes);
  const byNumber = useSyncExternalStore(notes.subscribe, notes.snapshot, notes.snapshot);
  const panelRef = useRef<HTMLElement>(null);
  const selectedRef = useRef<HTMLElement>(null);
  const proposedRetryRef = useRef<{ attempt: { request?: Parameters<typeof savedImportReadLoaded>[0] }; owner: number; source: number; confirmed: (anchor: Element) => boolean } | undefined>(undefined);
  const state = machine.state;
  if (!state?.showing) return null;
  const send = (event: Event) => void machine.send(event, From.owner);
  const can = (event: Event) => machine.can(event, "Owner");
  const opened = state.selected > 0 ? byNumber.get(state.selected) : undefined;
  const back = opened === undefined ? { type: "backToNotes" } as const : { type: "closeSavedImport" } as const;
  const failed = state.read.status === "Failed";
  const observed = (state.read.status === "Loaded" || failed) && state.owner === state.asked && state.owner > 0
    && (state.selected === 0 || opened !== undefined);
  const layer = observed ? failed ? previousFailedLayer : opened === undefined ? previousListLayer : previousNoteLayer : undefined;
  const offersRetry = layer === previousFailedLayer && can(retry);
  const nextLayer = opened === undefined ? "notes-list" : previousListLayer;
  const sameReading = (current: SavedNotes) => current.owner === state.owner && current.read.ticket === state.read.ticket;
  const readSavedImport = () => runtime.runSync(Effect.flatMap(Machine, (current) => current.get()));
  const captureBack = (button: HTMLButtonElement) => {
    if (!observed) return undefined;
    const before = readSavedImport();
    const panel = panelRef.current;
    const selected = selectedRef.current;
    if (!panel?.contains(button) || !sameReading(before) || !before.showing || before.read.status !== state.read.status
      || before.selected !== state.selected || (opened === undefined ? selected !== null : !selected?.isConnected)) return undefined;
    if (selected) {
      return (anchor: Element) => {
        const after = readSavedImport();
        return anchor === panel && panelRef.current === panel && !selected.isConnected && sameReading(after)
          && after.showing && after.read.status === "Loaded" && after.selected === 0;
      };
    }
    const returned = captureNotesReturn(before.owner);
    if (!returned) return undefined;
    return (anchor: Element) => {
      const after = readSavedImport();
      return !panel.isConnected && sameReading(after) && !after.showing && returned(anchor);
    };
  };
  const bindBack = (button: HTMLButtonElement | null) =>
    bindNotesDestination(button, observed, captureBack, `${state.owner}/${state.read.ticket}/${state.selected}`);
  const leave = (button: HTMLButtonElement) => {
    const returned = captureBack(button);
    const moved = machine.send(back, From.owner);
    reportScreenPress(button, moved.then((result) => Exit.isSuccess(result) ? () => showsNotesLayer(button, nextLayer, returned) : false));
  };
  const captureRetry = (button: HTMLButtonElement) => {
    const before = readSavedImport();
    const panel = panelRef.current;
    if (!offersRetry || !panel?.contains(button) || !sameReading(before) || !before.showing || before.selected !== 0
      || before.read.status !== "Failed" || before.asked !== before.owner) return undefined;
    const attempt: { request?: Parameters<typeof savedImportReadLoaded>[0] } = {};
    return { attempt, source: before.read.ticket, owner: before.owner, confirmed: (anchor: Element) => {
      const request = attempt.request;
      const after = readSavedImport();
      return request !== undefined && anchor === panel && panelRef.current === panel && panel.isConnected
        && !button.isConnected && after.showing && after.selected === 0 && after.owner === before.owner
        && after.asked === before.owner && after.read.status === "Loaded" && after.read.ticket === request.ticket
        && panel.dataset.alphaPreviousRead === String(request.ticket);
    } };
  };
  const bindRetry = (button: HTMLButtonElement | null) => {
    if (!button || !offersRetry) return;
    return suiteScreenDestination(button, () => {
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
      const loaded = await runtime.runPromise(savedImportReadLoaded(request));
      return () => {
        const panel = panelRef.current;
        return loaded && panel !== null && seeScreen(button.ownerDocument)?.root?.contains(panel) === true
          && panel.getClientRects().length > 0 && captured.confirmed(panel);
      };
    }));
  };
  const rows = (values: typeof state.notes) => values.map(({ id, kind }) => {
    const note = byNumber.get(id);
    if (note === undefined) return null;
    const open = { type: "openSavedImport", id } as const;
    return <NoteRow key={id} data-consequence="none" title={note.title || "Untitled"} date="" preview={note.body || note.details.join("\n")} voice={kind === "Voice"}
      onClick={can(open) ? () => send(open) : undefined} />;
  });
  return (
    <section ref={panelRef} aria-label="Previous notes" data-alpha-suite-layer={layer}
      data-alpha-previous-read={layer === previousListLayer ? state.read.ticket : undefined}
      data-alpha-suite-describe={observed ? "" : undefined} className="flex min-h-0 flex-1 flex-col">
      <AppHeader title={opened === undefined ? "Previous notes" : opened.title || "Untitled"} withholdTitle={opened !== undefined} detail={opened !== undefined} leading={can(back) && <Button size="icon" variant="ghost"
        data-alpha-suite-control={observed ? nextLayer : undefined} ref={observed ? bindBack : undefined}
        data-screen-press-receipt={observed ? "" : undefined}
        aria-label={opened === undefined ? "Return to Notes" : "Back to previous notes"} onClick={(event) => leave(event.currentTarget)}><ChevronLeft /></Button>} />
      <div className={cn("flex min-h-0 flex-1 touch-pan-y flex-col gap-3 overflow-y-auto px-4", dockClearance)}>
        {state.read.status === "Loading" && <Spinner className="self-center" label="Reading previous notes" />}
        {failed && <Alert variant="warn">Couldn't load previous notes
          {can(retry) && <Button className="ml-2" size="sm" ref={offersRetry ? bindRetry : undefined}
            data-alpha-suite-control={offersRetry ? previousListLayer : undefined} data-screen-press-receipt={offersRetry ? "" : undefined}
            onClick={(event) => tryAgain(event.currentTarget)}>Try again</Button>}
        </Alert>}
        {opened ? <article data-screen-withheld="" ref={selectedRef} className="mx-auto w-full max-w-3xl whitespace-pre-wrap px-2 py-4">
          <p>{opened.body}</p>
          {opened.details.length > 0 && <p>{opened.details.join("\n\n")}</p>}
        </article> : <div data-screen-withheld="" className="contents">
          {state.read.status === "Loaded" && state.notes.length === 0 && state.binned.length === 0 && <EmptyState icon={<Folder className="size-10" />} title="No previous notes" />}
          {rows(state.notes)}
          {state.binned.length > 0 && <h2 className="px-2 pt-3 text-sm font-semibold text-muted-foreground">Recently deleted</h2>}
          {rows(state.binned)}
        </div>}
      </div>
    </section>
  );
}
