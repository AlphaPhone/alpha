// spec/app/files/trash.md, "Story: See what is in the Trash"; spec/app/files/trash.md, "Story: Bring something back"; spec/app/files/trash.md, "Story: Erase for good"; spec/app/files/trash.md, "The owner restores everything listed that is still kept, together, from a list read since the last job"; spec/app/files/trash.md, "The owner marks listed entries, one by one or every one, and a mark lasts while its entry is listed and no job has started"; spec/app/files/trash.md, "The phone keeps an item thirty days from when it went in; its days left count down from thirty and never go below zero"
import { Alert, AppHeader, Button, cn, dockClearance, EmptyState, FilesCard, filesCardCancel, filesCardConfirm, FilesRow, FilesSelectionBar, Spinner, Toast } from "@repo/ui";
import { useRef, useState, useSyncExternalStore, type MouseEvent, type RefCallback } from "react";
import { Effect, Exit, type ManagedRuntime } from "effect";
import { AudioLines, Check, ChevronLeft, FileText, Folder, Image, RefreshCw, Trash2, Undo2, Video, X } from "lucide-react";
import { Machine } from "../../gen/app__files__trash.effect.vibe";
import { closeItemDetails, daysLeft, ordinaryList, view, type Trash as TrashState } from "../../gen/app__files__trash.ts";
import { useMachine } from "../../gen/app__files__trash.react.ts";
import { useTimed } from "../runtime/ui.tsx";
import { untimed, Time } from "../runtime/index.vibe";
import { TrashFacts } from "./trashFacts.vibe";
import { sized } from "./entries.vibe";
import { launcherTop } from "../shell/ui.tsx";
import { From } from "../runtime/index.vibe";
import { reportScreenPress, seeScreen } from "../assistant/screen-dom.ts";
import { thinScreenDestination } from "../assistant/thin-web-screen.ts";

const closeDetailsEvent = { type: "closeItemDetails" } as const;
const itemLayer = "files-trash-item";

export interface TrashProps {
  /** Provides the Trash machine, of files.vibe, and Alpha's time, at which `can` is asked. */
  runtime: ManagedRuntime.ManagedRuntime<Machine | Time | TrashFacts, unknown>;
  /** Back to the top of Files, where the rules allow it. */
  onBack?: (() => void) | undefined;
  bindBack?: (ticket: number) => RefCallback<HTMLButtonElement>;
}

/**
 * The Trash: what it lists, each item brought back or erased, and everything erased at once, always after the owner
 * saw what goes; how a job ended.
 * @model spec/app/files/trash.md
 */
export function Trash({ runtime, onBack, bindBack }: TrashProps) {
  const { state, can, send } = useTimed(runtime, useMachine);
  const factsShelf = runtime.runSync(Effect.flatMap(TrashFacts, (trash) => trash.view()));
  const facts = useSyncExternalStore(factsShelf.subscribe, factsShelf.snapshot, factsShelf.snapshot);
  const [choosing, setChoosing] = useState(false);
  const [asked, setAsked] = useState<"empty" | "chosen">("chosen");
  const trashRef = useRef<HTMLElement>(null);
  const listRef = useRef<HTMLDivElement>(null);
  const detailsRef = useRef<HTMLDivElement>(null);
  if (!state) return null;
  const owner = <E extends Parameters<typeof can>[0]>(event: E) => can(event, "Owner");
  const tell = <E extends Parameters<typeof send>[0]>(event: E) => void send(event, From.owner);
  const shown = view(state);
  const ended = state.attempt.outcome;
  const now = runtime.runSync(Effect.flatMap(Time, (time) => time.latest()));
  const detail = state.entries.find((entry) => entry.mark === state.details);
  const details = detail === undefined ? undefined : facts.get(detail.mark);
  const restore = detail === undefined ? undefined : { type: "restore", entry: detail, now: untimed } as const;
  const erase = detail === undefined ? undefined : { type: "askToErase", entry: detail } as const;
  const selecting = choosing || state.marked.length > 0;
  const offersBack = !selecting && onBack !== undefined && bindBack !== undefined && ordinaryList(state);
  const offersCancel = detail !== undefined && !selecting && onBack !== undefined && bindBack !== undefined
    && !state.erasing.showing && ordinaryList(closeItemDetails(state, "Owner"));
  const allMarked = state.entries.length > 0 && state.marked.length === state.entries.length;
  const captureCancel = (button: HTMLButtonElement) => {
    const dialog = detailsRef.current;
    const trash = trashRef.current;
    const list = listRef.current;
    if (!offersCancel || !dialog?.contains(button) || !trash || !list || !trash.contains(list)) return undefined;
    const rows = Array.from(list.children);
    const read = () => runtime.runSync(Machine.use((machine) => machine.get()));
    const sameListing = (current: TrashState) => trashRef.current === trash && listRef.current === list && trash.contains(list)
      && list.children.length === rows.length && rows.every((row, index) => list.children[index] === row)
      && current.listing === state.listing && current.entries === state.entries && factsShelf.get() === facts;
    const current = (before: TrashState) => detailsRef.current === dialog && dialog.contains(button) && before.details === state.details
      && seeScreen(button.ownerDocument)?.root === dialog && ordinaryList(closeItemDetails(before, "Owner")) && sameListing(before);
    if (!current(read())) return undefined;
    const arrived = (anchor: Element) => {
      const after = read();
      return anchor === trash && !dialog.isConnected && ordinaryList(after) && sameListing(after);
    };
    return { trash, current, arrived };
  };
  const bindCancel = (button: HTMLButtonElement | null) => {
    if (!button || !detail || !offersCancel) return;
    return thinScreenDestination(button, () => captureCancel(button)?.arrived, detail);
  };
  const closeDetails = (button?: HTMLButtonElement) => {
    if (!owner(closeDetailsEvent)) return;
    const press = button && offersCancel ? captureCancel(button) : undefined;
    if (button && offersCancel && press === undefined) {
      reportScreenPress(button, Promise.resolve(false));
      return;
    }
    const answer = runtime.runPromiseExit(Machine.use((machine) => machine.send(closeDetailsEvent, From.owner, press?.current)));
    if (button && press) reportScreenPress(button, answer.then((exit) => Exit.isSuccess(exit)
      ? () => seeScreen(button.ownerDocument)?.root?.contains(press.trash) === true && press.arrived(press.trash)
      : false));
  };
  const stopChoosing = () => {
    setChoosing(false);
    if (owner({ type: "unmark" })) tell({ type: "unmark" });
  };
  const restoreMarked = { type: "restoreMarked", now: untimed } as const;
  return (
    <section ref={trashRef} aria-label="Trash" data-alpha-thin-layer={offersBack ? "files-trash" : undefined}
      data-alpha-files-trash-read={offersBack ? state.listing.ticket : undefined} className={cn("relative flex min-h-0 flex-1 flex-col", launcherTop)}>
      {selecting ? (
        <AppHeader title={`${state.marked.length} selected`} detail className="in-data-[alpha-launcher]:min-h-14 [&>h1]:ms-1.5 [&>h1]:font-display [&>h1]:text-2xl [&>h1]:font-light in-data-[alpha-title-row]:[&>h1]:ms-0" leading={<Button variant="ghost" size="icon" aria-label="Cancel selection" onClick={stopChoosing}><X /></Button>}>
          {(allMarked ? owner({ type: "unmark" }) : owner({ type: "markAll" })) && <Button variant="ghost" className="h-11 px-3" onClick={() => tell(allMarked ? { type: "unmark" } : { type: "markAll" })}>{allMarked ? "Deselect all" : "Select all"}</Button>}
        </AppHeader>
      ) : (
        <AppHeader title="Trash" detail className="in-data-[alpha-launcher]:min-h-14 [&>h1]:ms-1.5 in-data-[alpha-title-row]:[&>h1]:ms-0" leading={onBack && <Button variant="ghost" size="icon" aria-label="Files" onClick={onBack}
          data-alpha-thin-control={offersBack ? "files-library" : undefined} ref={offersBack ? bindBack(state.listing.ticket) : undefined}><ChevronLeft /></Button>}>
          {owner({ type: "refresh" }) && <Button variant="ghost" size="icon" aria-label="Refresh" onClick={() => tell({ type: "refresh" })}><RefreshCw /></Button>}
          {owner({ type: "restoreAll", now: untimed }) && <Button variant="ghost" className="h-11 px-3.5" onClick={() => tell({ type: "restoreAll", now: untimed })}>Restore all</Button>}
          {owner({ type: "askToEmpty" }) && <Button variant="ghost" className="h-11 px-3.5" onClick={() => { setAsked("empty"); tell({ type: "askToEmpty" }); }}>Empty</Button>}
          {owner({ type: "markAll" }) && <Button variant="ghost" size="icon" aria-label="Select items" onClick={() => setChoosing(true)}><Check /></Button>}
        </AppHeader>
      )}
      <div className={cn("min-h-0 flex-1 touch-pan-y space-y-3 overflow-y-auto px-2", selecting ? "pb-[calc(--spacing(24)+max(var(--alpha-dock-overlap,5.75rem),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))))] scroll-pb-[calc(--spacing(24)+max(var(--alpha-dock-overlap,5.75rem),var(--alpha-safe-bottom,env(safe-area-inset-bottom,0px))))]" : dockClearance)}>
      {(ended === "Refused" || ended === "Unknown") && <Alert variant="warn">{ended === "Unknown" ? "Action unconfirmed" : "Some items failed"}</Alert>}
      {shown === "NoAccess" && <Alert variant="warn">Files access needed</Alert>}
      {shown === "Reading" && <div className="mx-2 my-2"><Spinner label="Loading" /></div>}
      {shown === "Unreadable" && <Alert variant="destructive">Couldn't load Trash</Alert>}
      {shown === "Empty" && <EmptyState icon={<Trash2 className="size-11" />} title="Trash is empty" className="gap-3 px-4 pt-24 pb-4" />}
      {state.entries.length > 0 && (
        <div ref={listRef} role="group" aria-label="In the Trash">
          {state.entries.map((entry) => {
            const open = { type: "openItemDetails", entry } as const;
            const mark = { type: "mark", entry } as const;
            const listed = facts.get(entry.mark);
            const mime = listed?.mimeType ?? "";
            const Icon = listed?.directory ? Folder : mime.startsWith("image/") ? Image : mime.startsWith("video/") ? Video : mime.startsWith("audio/") ? AudioLines : FileText;
            const marked = state.marked.includes(entry.mark);
            const action = selecting ? mark : open;
            return (
              <FilesRow
                key={entry.mark}
                name={entry.name}
                aria-label={selecting ? `${marked ? "Deselect" : "Select"} ${entry.name}` : entry.name}
                icon={<Icon />}
                detail={listed === undefined ? undefined : listed.directory ? listed.location : `${sized(listed.bytes)} · ${listed.location}`}
                count={`${daysLeft(entry, now)}d`}
                chosen={selecting ? marked : undefined}
                disabled={!owner(action)}
                onClick={() => tell(action)}
                onContextMenu={owner(mark) ? (event: MouseEvent) => { event.preventDefault(); if (!marked) tell(mark); } : undefined}
              />
            );
          })}
        </div>
      )}
      </div>
      {selecting && (
        <FilesSelectionBar actions={[
          { label: "Restore", icon: <Undo2 />, onPress: owner(restoreMarked) ? () => { setChoosing(false); tell(restoreMarked); } : undefined },
          { label: "Delete forever", icon: <Trash2 />, onPress: owner({ type: "askToEraseMarked" }) ? () => { setAsked("chosen"); tell({ type: "askToEraseMarked" }); } : undefined },
        ]} />
      )}
      <FilesCard open={detail !== undefined && !state.erasing.showing} onOpenChange={(open) => { if (!open) closeDetails(); }}
        screen={offersCancel ? undefined : "withheld"} thinReadOnlyLayer={offersCancel ? itemLayer : undefined}
        readOnlyScreen={offersCancel ? { label: "Trash item", ref: detailsRef } : undefined} title={detail?.name ?? ""} message={details?.location}>
        <div className="mt-2 flex flex-wrap gap-2.5">
          {restore !== undefined && owner(restore) && <button type="button" data-screen-withheld="" className={filesCardConfirm} onClick={() => tell(restore)}>Restore</button>}
          {erase !== undefined && owner(erase) && <button type="button" data-screen-withheld="" className={cn(filesCardConfirm, "bg-secondary text-foreground")}
            onClick={() => { setAsked("chosen"); tell(erase); }}>Delete now</button>}
          <button ref={bindCancel} type="button" className={filesCardCancel} data-alpha-thin-control={offersCancel ? "files-trash" : undefined}
            data-screen-press-receipt={offersCancel ? "" : undefined} onClick={(event) => closeDetails(event.currentTarget)}>Cancel</button>
        </div>
      </FilesCard>
      <FilesCard
        open={state.erasing.showing}
        onOpenChange={(open) => { if (!open && owner({ type: "keepThem" })) tell({ type: "keepThem" }); }}
        title={asked === "empty" ? "Empty Trash?" : "Delete permanently?"}
        message={owner({ type: "erase" }) ? `${state.doomed.length} ${state.doomed.length === 1 ? "item" : "items"}` : "Trash changed"}
        cancelLabel={owner({ type: "keepThem" }) ? "Cancel" : undefined}
        confirmLabel={owner({ type: "erase" }) ? (asked === "empty" ? "Empty" : "Delete") : undefined}
        onConfirm={() => { setChoosing(false); tell({ type: "erase" }); }}
      />
    </section>
  );
}

/** Undo of what was just deleted into the Trash, offered for its moment as develop's notice over the top of Files. */
export function Undo({ runtime }: Pick<TrashProps, "runtime">) {
  const { state, can, send } = useTimed(runtime, useMachine);
  const undo = { type: "undoDelete", now: untimed } as const;
  if (!state || !can(undo, "Owner")) return null;
  return (
    <div role="status" aria-live="polite" className="pointer-events-none absolute inset-x-4 top-[calc(var(--alpha-safe-top)+--spacing(15))] z-toast flex flex-col items-center in-data-[alpha-launcher]:top-[calc(max(--spacing(11),var(--alpha-safe-top))+--spacing(15))]">
      <Toast key={state.undo.until} onUndo={() => void send(undo, From.owner)}>{`${state.binned.length === 1 ? "1 item" : `${state.binned.length} items`} moved to Trash`}</Toast>
    </div>
  );
}
