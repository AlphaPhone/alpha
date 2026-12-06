// spec/app/notes/trash.md, "Story: Delete a note and get it back"; spec/app/notes/trash.md, "Story: Erase for good"; spec/app/notes/trash.md, "Story: Leave Recently deleted"
import { Alert, AppHeader, Button, cn, dockClearance, EmptyState, NoteRow, pageMark, Sheet, SheetContent, Spinner } from "@repo/ui";
import { Effect, Exit } from "effect";
import { ChevronLeft, Trash2 } from "lucide-react";
import { useRef } from "react";
import { Machine as TrashMachine } from "../../gen/app__notes__trash.effect.vibe";
import * as Trash from "../../gen/app__notes__trash.ts";
import { useMachine as useTrash } from "../../gen/app__notes__trash.react.ts";
import { Machine as RecoveryMachine } from "../../gen/app__notes__voiceDeletion.effect.vibe";
import { useMachine as useRecovery } from "../../gen/app__notes__voiceDeletion.react.ts";
import { layerVisit, reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";
import type { Alpha } from "../runtime/ui.tsx";
import { useTimed } from "../runtime/ui.tsx";
import { untimed } from "../runtime/index.vibe";
import { type Collection, numberOf } from "./content.vibe";
import { titleOf } from "./present.ts";
import { From } from "../runtime/index.vibe";

let cachedZone = "";
let cachedDateTime: Intl.DateTimeFormat | undefined;

function deletionDate(at: number): string {
  if (!Number.isFinite(at) || at <= 0) return "Deleted";
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  if (cachedDateTime === undefined || cachedZone !== zone) {
    cachedZone = zone;
    cachedDateTime = new Intl.DateTimeFormat(undefined, { year: "numeric", month: "short", day: "numeric", hour: "numeric", minute: "2-digit" });
  }
  return `Deleted ${cachedDateTime.format(at).replace(/[\u00a0\u202f]/g, " ")}`;
}

const contrast = "bg-foreground text-background hover:bg-foreground/90 active:bg-foreground/80";
const back = { type: "back" } as const;
const askEmpty = { type: "askEmpty" } as const;
const cancel = { type: "cancel" } as const;
const confirm = { type: "confirm", storage: true, now: untimed } as const;
const emptyReviewLayer = "notes-trash-empty-review";

function ordinaryTrash(state: Trash.Trash): boolean {
  return state.showing && (state.read.status === "Loaded" || state.read.status === "Failed") && state.opened === 0 && Trash.ready(state);
}

/** Deleted notes keep their own list and are reviewed in a sheet before any change. */
export function RecentlyDeleted({ runtime, collection, captureNotesReturn }: {
  readonly runtime: Alpha["runtime"];
  readonly collection: Collection;
  readonly captureNotesReturn?: (owner: number) => ((anchor: Element) => boolean) | undefined;
}) {
  const model = useTimed(runtime, useTrash);
  const recovery = useRecovery(runtime);
  const panelRef = useRef<HTMLElement>(null);
  const state = model.state;
  if (!state || (!state.showing && state.question !== "AskFull")) return null;
  const can = (event: Trash.Event) => model.can(event, "Owner");
  const send = (event: Trash.Event) => void model.send(event, From.owner);
  const noteAt = (id: number) => collection.trash.find(({ note }) => numberOf("note", note.id) === id)?.note;
  const selected = state.entries.find(({ id }) => id === state.opened);
  const full = state.question === "AskFull";
  const emptying = state.question === "AskEmpty";
  const reviewing = state.question !== "NoQuestion";
  const named = noteAt(state.question === "AskErase" ? state.target : state.opened);
  const title = named === undefined ? "Untitled" : titleOf(named);
  const heading = full ? "Full" : emptying ? "Delete all?" : reviewing ? `Delete “${title}”?` : title;
  const details = full ? "Trash full. Delete now?" : reviewing ? "Permanent." : selected && deletionDate(selected.at);
  const recover = { type: "recover", id: state.opened, now: untimed, storage: true } as const;
  const askErase = { type: "askErase", id: state.opened } as const;
  const showRecording = { type: "showRow", covered: reviewing || selected !== undefined } as const;
  const dismissRecording = { type: "putAside" } as const;
  const keepRecording = { type: "decide", choice: "Retire" } as const;
  const eraseRecording = { type: "decide", choice: "FinishCanonical" } as const;
  const reviewingRecording = state.showing && !showRecording.covered && recovery.state?.review.showing === true;
  const recordingNeedsReview = recovery.can(showRecording, "Owner");
  const observed = captureNotesReturn !== undefined && ordinaryTrash(state) && !reviewingRecording && can(back);
  const offersEmptyCancel = captureNotesReturn !== undefined && state.showing && emptying && state.owner > 0 && state.opened === 0
    && state.read.status === "Loaded" && state.entries.length > 0 && state.review.showing
    && state.review.revision === state.review.shown && can(cancel);
  const read = () => runtime.runSync(Effect.flatMap(TrashMachine, (machine) => machine.get()));
  const captureBack = (button: HTMLButtonElement) => {
    if (!observed) return undefined;
    const before = read();
    const panel = panelRef.current;
    const recording = runtime.runSync(Effect.flatMap(RecoveryMachine, (machine) => machine.get()));
    if (!panel?.contains(button) || !ordinaryTrash(before) || before.owner !== state.owner || before.read.ticket !== state.read.ticket
      || before.read.status !== state.read.status || recording.review.showing) return undefined;
    const returned = captureNotesReturn(before.owner);
    if (!returned) return undefined;
    return (anchor: Element) => {
      const after = read();
      return !panel.isConnected && !after.showing && after.opened === 0 && after.question === "NoQuestion"
        && after.owner === before.owner && after.read.ticket === before.read.ticket && returned(anchor);
    };
  };
  const bindBack = (button: HTMLButtonElement | null) => {
    if (!button || !observed) return;
    return thinScreenDestination(button, () => captureBack(button), `${state.owner}/${state.read.ticket}/${state.read.status}`);
  };
  const leave = (button: HTMLButtonElement) => {
    const returned = captureBack(button);
    const moved = model.send(back, From.owner);
    reportScreenPress(button, moved.then((result) => Exit.isSuccess(result) ? () => {
      const root = seeScreen(button.ownerDocument)?.root;
      const selector = '[data-alpha-thin-layer="notes-list"]';
      const anchor = root?.matches(selector) ? root : root?.querySelector(selector);
      return returned !== undefined && anchor != null && anchor.getClientRects().length > 0 && returned(anchor);
    } : false));
  };
  const captureEmptyCancel = (button: HTMLButtonElement) => {
    const before = read();
    const panel = panelRef.current;
    const dialog = button.closest(`[role="dialog"][data-alpha-thin-layer="${emptyReviewLayer}"][data-state="open"]`);
    if (!offersEmptyCancel || !panel?.isConnected || !dialog || layerVisit(dialog) === undefined || !before.showing || before.opened !== 0
      || before.question !== "AskEmpty" || before.owner !== state.owner || before.read.status !== "Loaded"
      || before.read.ticket !== state.read.ticket || before.entries !== state.entries || before.review !== state.review) return undefined;
    return (anchor: Element) => {
      const after = read();
      return anchor === panel && panelRef.current === panel && !dialog.isConnected && ordinaryTrash(after) && after.read.status === "Loaded"
        && after.owner === before.owner && after.read.ticket === before.read.ticket && after.entries === before.entries
        && after.attempt === before.attempt && !after.review.showing && after.review.revision === before.review.revision;
    };
  };
  const bindCancel = (button: HTMLButtonElement | null) => {
    if (!button || !offersEmptyCancel) return;
    return thinScreenDestination(button, () => captureEmptyCancel(button), `${state.owner}/${state.read.ticket}/${state.review.shown}`);
  };
  const cancelQuestion = (button: HTMLButtonElement) => {
    const returned = captureEmptyCancel(button);
    const moved = model.send(cancel, From.owner);
    reportScreenPress(button, moved.then((result) => Exit.isSuccess(result) ? () => {
      const panel = panelRef.current;
      return panel !== null && seeScreen(button.ownerDocument)?.root?.contains(panel) === true
        && panel.getClientRects().length > 0 && returned?.(panel) === true;
    } : false));
  };

  return <>
    {state.showing && <section ref={panelRef} aria-label="Recently deleted" data-alpha-subview="notes-trash"
      data-alpha-trash-read={state.read.status === "Loaded" ? state.read.ticket : undefined}
      data-alpha-thin-layer={observed ? "notes-trash" : undefined} data-alpha-thin-describe={observed ? "" : undefined} className="flex min-h-0 flex-1 flex-col">
      <AppHeader title="Recently deleted" detail
        className="shrink-0 [&>h1]:ml-1 [&>h1]:font-display [&>h1]:text-title [&>h1]:leading-serif [&>h1]:font-light [&>button[data-notes-empty][aria-label]]:h-12 [&>button[data-notes-empty][aria-label]]:w-auto"
        leading={<Button size="icon" variant="ghost" aria-label="Back to notes" disabled={!can(back)}
          data-alpha-thin-control={observed ? "notes-list" : undefined} ref={observed ? bindBack : undefined}
          data-screen-press-receipt={observed ? "" : undefined} onClick={(event) => leave(event.currentTarget)}><ChevronLeft /></Button>}>
        {state.entries.length > 0 && <Button data-notes-empty="" data-screen-withheld="" aria-label="Empty Recently deleted" className="px-3.5 text-base"
          variant="ghost" disabled={!can(askEmpty)} onClick={() => send(askEmpty)}>Empty</Button>}
      </AppHeader>
      <div className={cn("min-h-0 flex-1 touch-pan-y overflow-y-auto px-4", dockClearance)}>
        {state.read.status === "Loading" && <Spinner label="Reading deleted notes" />}
        {state.read.status === "Failed" && <Alert variant="warn">Trash unavailable</Alert>}
        {state.failed && <Alert variant="warn">Update failed</Alert>}
        {state.unsure && <Alert variant="warn">Change unconfirmed</Alert>}
        {recordingNeedsReview && <Alert variant="warn" data-screen-withheld="">
          <span>Recording deletion needs review</span>
          <Button variant="ghost" size="sm" onClick={() => void recovery.send(showRecording, From.owner)}>Review</Button>
        </Alert>}
        {state.read.status === "Loaded" && state.entries.length === 0 && !recordingNeedsReview ? (
          <EmptyState icon={<Trash2 />} title="No recently deleted notes" />
        ) : (
          <ul aria-label="Recently deleted notes" data-screen-withheld="">
            {state.entries.map((entry) => {
              const note = noteAt(entry.id);
              if (note === undefined) return null;
              const view = { type: "openEntry", id: entry.id } as const;
              const description = deletionDate(entry.at);
              return <li key={entry.id}>
                <NoteRow data-consequence="none" title={titleOf(note)} date="" preview={description} aside="" aria-label={titleOf(note)} aria-description={description}
                  disabled={!can(view)} onClick={() => send(view)} />
              </li>;
            })}
          </ul>
        )}
      </div>
    </section>}
    <Sheet open={reviewing || selected !== undefined} onOpenChange={(open) => { if (!open && can(back)) send(back); }}>
      <SheetContent title={heading} description={details} data-alpha-notes-trash-sheet="" ref={pageMark("alpha-notes-trash-sheet")}
        withAskAlpha={offersEmptyCancel} data-screen-withheld={offersEmptyCancel ? undefined : ""}
        data-alpha-thin-layer={offersEmptyCancel ? emptyReviewLayer : undefined} data-alpha-thin-describe={offersEmptyCancel ? "" : undefined}
        {...(!reviewing && { "data-alpha-notes-recovery": "", "aria-labelledby": undefined, "aria-label": `Recover “${title}”?` })}
        className="bottom-27 max-h-[calc(var(--alpha-viewport-height,100dvh)_-_var(--alpha-safe-top,0px)_-_8.75rem)] gap-2 bg-card px-6 pt-7.5 shadow-none pb-[calc(0.75rem+max(1.75rem,calc(max(var(--alpha-native-inset-bottom,0px),env(safe-area-inset-bottom))+0.75rem)))] before:absolute before:top-3 before:left-1/2 before:h-1 before:w-10 before:-translate-x-1/2 before:rounded-full before:bg-muted-foreground/45 [&>div:first-child]:gap-2 [&>div:last-child]:mt-4 [&>div:last-child]:gap-2.5 [&>div:last-child>*]:h-13 [&>div:last-child>*]:text-base [&>p]:leading-plain [&>div:first-child>h2]:pt-0"
        actions={reviewing ? <>
          <Button variant="secondary" size="lg" className="text-base" disabled={!can(cancel)} ref={offersEmptyCancel ? bindCancel : undefined}
            data-alpha-thin-control={offersEmptyCancel ? "notes-trash" : undefined} data-screen-press-receipt={offersEmptyCancel ? "" : undefined}
            onClick={(event) => cancelQuestion(event.currentTarget)}>Cancel</Button>
          <Button size="lg" className={cn("text-base", contrast)} data-screen-withheld="" disabled={!can(confirm)} onClick={() => send(confirm)}>
            <Trash2 className="size-4.5" /> {full ? "Delete now" : emptying ? "Delete all" : "Delete"}
          </Button>
        </> : <>
          <Button variant="secondary" size="lg" className="text-base" disabled={!can(askErase)} onClick={() => send(askErase)}>Delete now</Button>
          <Button size="lg" className={cn("text-base", contrast)} disabled={!can(recover)} onClick={() => send(recover)}>Recover</Button>
        </>}>
        {(state.failed || state.unsure) && <Alert variant="warn">
          {state.unsure ? "Change unconfirmed" : "Update failed"}
        </Alert>}
      </SheetContent>
    </Sheet>
    <Sheet open={reviewingRecording} onOpenChange={(open) => {
      if (!open && recovery.can(dismissRecording, "Owner")) void recovery.send(dismissRecording, From.owner);
    }}>
      <SheetContent title="Delete the recording?" description="Recording deletion unconfirmed" data-screen-withheld=""
        actions={<>
          <Button variant="secondary" size="lg" disabled={!recovery.can(keepRecording, "Owner")}
            onClick={() => void recovery.send(keepRecording, From.owner)}>Keep recording</Button>
          <Button size="lg" className={contrast} disabled={!recovery.can(eraseRecording, "Owner")}
            onClick={() => void recovery.send(eraseRecording, From.owner)}><Trash2 className="size-4.5" /> Delete recording</Button>
        </>} />
    </Sheet>
  </>;
}
