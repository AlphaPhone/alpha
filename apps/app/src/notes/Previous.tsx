// spec/app/notes/previous.md, "Story: Look at the notes from before"
import { Alert, AppHeader, Button, cn, dockClearance, EmptyState, NoteRow, Spinner } from "@repo/ui";
import { ChevronLeft, Folder } from "lucide-react";
import { useSyncExternalStore } from "react";
import type { Event } from "../../gen/app__notes__previous.ts";
import { useMachine } from "../../gen/app__notes__previous.react.ts";
import type { Alpha } from "../runtime/ui.tsx";
import { EarlierNotes } from "./previous.vibe";
import { From } from "../runtime/index.vibe";

export function Previous({ runtime }: { readonly runtime: Alpha["runtime"] }) {
  const machine = useMachine(runtime);
  const notes = runtime.runSync(EarlierNotes);
  const byNumber = useSyncExternalStore(notes.subscribe, notes.snapshot, notes.snapshot);
  const state = machine.state;
  if (!state?.showing) return null;
  const send = (event: Event) => void machine.send(event, From.owner);
  const can = (event: Event) => machine.can(event, "Owner");
  const opened = state.old > 0 ? byNumber.get(state.old) : undefined;
  const back = opened === undefined ? { type: "backToNotes" } as const : { type: "closeOld" } as const;
  const rows = (values: typeof state.olds) => values.map(({ id, kind }) => {
    const note = byNumber.get(id);
    if (note === undefined) return null;
    const open = { type: "openOld", id } as const;
    return <NoteRow key={id} data-consequence="none" title={note.title || "Untitled"} date="" preview={note.body || note.details.join("\n")} voice={kind === "Voice"}
      onClick={can(open) ? () => send(open) : undefined} />;
  });
  return (
    <section aria-label="Previous notes" className="flex min-h-0 flex-1 flex-col">
      <AppHeader title={opened === undefined ? "Previous notes" : opened.title || "Untitled"} detail={opened !== undefined} leading={can(back) && <Button size="icon" variant="ghost"
        aria-label={opened === undefined ? "Return to Notes" : "Back to previous notes"} onClick={() => send(back)}><ChevronLeft /></Button>} />
      <div className={cn("flex min-h-0 flex-1 touch-pan-y flex-col gap-3 overflow-y-auto px-4", dockClearance)}>
        {state.read.status === "Loading" && <Spinner className="self-center" label="Reading previous notes" />}
        {state.read.status === "Failed" && <Alert variant="warn">Couldn't load notes
          {can({ type: "retry" }) && <Button className="ml-2" size="sm" onClick={() => send({ type: "retry" })}>Try again</Button>}
        </Alert>}
        {opened ? <article className="mx-auto w-full max-w-3xl whitespace-pre-wrap px-2 py-4">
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
