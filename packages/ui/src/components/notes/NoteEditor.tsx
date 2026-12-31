import { type ComponentProps, memo, type ReactNode, useId } from "react";
import { Check, ChevronLeft, Ellipsis, ListChecks, Plus, X } from "lucide-react";
import { cn, focusRing, launcherRing } from "../../lib/cn.ts";
import { dockClearance } from "../../lib/styles.ts";

/** One item of a checklist as the editor shows it. */
export interface NoteEditorItem {
  /** Names the item while its words change. */
  key: string;
  /** What the item says. */
  text: string;
  /** Whether it is ticked. */
  done: boolean;
}

export type NoteEditorProps = Omit<ComponentProps<"section">, "title"> & {
  /** The note's title: a `NoteTitle`. What it says names the note; a new note's starts blank under the placeholder Title. */
  title: ReactNode;
  /** A text note's words, or a checklist's items. */
  kind: "text" | "list";
  /** A text note's words, a `NoteBody`, or a checklist's items, a `NoteChecklist`. */
  body: ReactNode;
  /** Says what became of the last save, when the owner should know. */
  status?: string;
  /** Receipts and choices for a draft that is waiting on the owner. */
  feedback?: ReactNode;
  /** The note's actions: a `NoteMenu`. Without one, More is drawn disabled in its place, so the header does not shift when actions arrive. */
  menu?: ReactNode;
  /** Turns a text note into a checklist, or back. */
  onFormat?: () => void;
  formatButtonProps?: Pick<ComponentProps<"button">, "ref"> & {
    "data-alpha-suite-control"?: string;
    "data-screen-observe-only"?: string;
    "data-consequence"?: "outward";
  };
  /** Leaves the note for the list. */
  onBack?: () => void;
  /** The destination of the mounted Back button when offered to the phone assistant. */
  backLayer?: string;
  backRef?: ComponentProps<"button">["ref"];
  /** Ends writing and leaves the note for the list. */
  onDone?: () => void;
  doneButtonProps?: Pick<ComponentProps<"button">, "ref"> & { "data-alpha-suite-control"?: string };
};

export type NoteChecklistProps = {
  /** The checklist's items. */
  items: NoteEditorItem[];
  /** What is being typed as the next item. */
  next: string;
  /** Takes nothing typed while the note is on its way to Recently deleted. */
  locked?: boolean;
  onItem?: (index: number, item: NoteEditorItem) => void;
  onRemoveItem?: (index: number) => void;
  itemFieldRef?: (field: HTMLInputElement | null, index: number, item: NoteEditorItem) => void | (() => void);
  itemToggle?: {
    readonly layer: string;
    readonly ref: (button: HTMLButtonElement | null, index: number, item: NoteEditorItem) => void | (() => void);
  };
  onNext?: (text: string) => void;
  nextInputProps?: ComponentProps<"input"> & { readonly [name: `data-${string}`]: string | number | undefined };
  /** Adds what is typed as the next item. */
  onAddItem?: () => void;
  /** Removes every completed item from the checklist. */
  onClearCompleted?: () => void;
  addButtonProps?: Pick<ComponentProps<"button">, "ref"> & {
    "data-alpha-suite-control"?: string;
    "data-screen-observe-only"?: string;
    "data-consequence"?: "outward";
  };
};

const iconButton = cn(focusRing, "flex h-13 w-11 shrink-0 items-center justify-center rounded-full active:bg-accent disabled:opacity-40");
const box = (done: boolean) => cn("flex size-5.5 items-center justify-center rounded-check", done ? "bg-foreground text-background" : "text-transparent inset-ring-[1.5px] inset-ring-muted-foreground");

/** The title field of a `NoteEditor`. */
export function NoteTitle({ className, ...props }: ComponentProps<"input">) {
  return <input aria-label="Title" placeholder="Title" className={cn(launcherRing, "w-full rounded-sm border-0 bg-transparent px-2 py-1.5 font-display text-3xl leading-serif font-light text-foreground", className)} {...props} />;
}

/** The words of a text note in a `NoteEditor`. */
export function NoteBody({ className, ...props }: ComponentProps<"textarea">) {
  return <textarea aria-label="Note" placeholder="Note" className={cn(launcherRing, dockClearance, "mx-auto min-h-0 w-full max-w-3xl grow touch-pan-y resize-none rounded-sm border-0 bg-transparent px-6 pt-2.5 text-lg leading-message text-foreground", className)} {...props} />;
}

type ChecklistRowProps = Pick<NoteChecklistProps, "onItem" | "onRemoveItem" | "itemFieldRef" | "itemToggle"> & {
  readonly id: string;
  readonly index: number;
  readonly text: string;
  readonly done: boolean;
  readonly locked: boolean;
};

/** One item of a checklist, drawn again only when what it says or holds changes. */
const ChecklistRow = memo(function ChecklistRow({ id, index, text, done, locked, onItem, onRemoveItem, itemFieldRef, itemToggle }: ChecklistRowProps) {
  const at = { key: id, text, done };
  const action = done ? "Uncheck" : "Check";
  return (
    <div className="flex min-h-12 items-center gap-0.5">
      <button ref={itemToggle ? (button) => itemToggle.ref(button, index, at) : undefined} type="button"
        role="checkbox" aria-checked={done} aria-label={`${action} ${text}`} data-screen-withheld={itemToggle ? undefined : ""}
        data-screen-label={itemToggle ? `${action} item ${index + 1}` : undefined}
        data-alpha-suite-control={itemToggle?.layer} data-consequence={itemToggle ? "destructive" : undefined}
        disabled={locked} onClick={() => onItem?.(index, { ...at, done: !done })} className={cn(focusRing, "flex size-12 shrink-0 items-center justify-center rounded-full")}>
        <span className={box(done)}><Check aria-hidden className="size-3.75" /></span>
      </button>
      <input ref={itemFieldRef ? (field) => itemFieldRef(field, index, at) : undefined} aria-label="Item"
        data-alpha-suite-control={itemFieldRef ? "" : undefined} data-screen-value-withheld="" data-screen-label={index === 0 ? "Item" : `Item (${index + 1})`}
        value={text} readOnly={locked} onChange={(event) => onItem?.(index, { ...at, text: event.currentTarget.value })} className={cn(launcherRing, "h-11.5 min-w-0 grow rounded-sm border-0 bg-transparent px-0.5 text-lg text-foreground", done && "text-muted-foreground line-through")} />
      <button type="button" aria-label={`Remove ${text}`} data-screen-withheld="" disabled={locked} onClick={() => onRemoveItem?.(index)} className={cn(focusRing, "flex size-12 shrink-0 items-center justify-center rounded-full text-muted-foreground")}>
        <X aria-hidden className="size-4.5" />
      </button>
    </div>
  );
});

/** A checklist's items in a `NoteEditor`, and the field for the next one. */
export function NoteChecklist({ items, next, locked = false, onItem, onRemoveItem, itemFieldRef, itemToggle, onNext, nextInputProps, onAddItem, onClearCompleted, addButtonProps }: NoteChecklistProps) {
  const hasCompleted = items.some((item) => item.done);
  return (
    <div data-screen-scrollport="rows" className={cn(dockClearance, "mx-auto min-h-0 w-full max-w-3xl grow touch-pan-y overflow-y-auto px-3 pt-2")}>
      {items.map((item, index) => (
        <ChecklistRow key={item.key} id={item.key} index={index} text={item.text} done={item.done} locked={locked} onItem={onItem}
          onRemoveItem={onRemoveItem} itemFieldRef={itemFieldRef} itemToggle={itemToggle} />
      ))}
      <div className="flex min-h-12 items-center gap-0.5">
        <button {...addButtonProps} type="button" aria-label="Add item" disabled={locked} onClick={onAddItem} className={cn(focusRing, "flex size-12 shrink-0 items-center justify-center rounded-full text-muted-foreground")}>
          <Plus aria-hidden className="size-5" />
        </button>
        <input
          {...nextInputProps}
          aria-label="New item"
          placeholder="Add item"
          value={next}
          readOnly={locked}
          onChange={(event) => onNext?.(event.currentTarget.value)}
          onKeyDown={(event) => {
            if (event.key === "Enter") {
              event.preventDefault();
              onAddItem?.();
            }
          }}
          className={cn(launcherRing, "h-11.5 min-w-0 grow rounded-sm border-0 bg-transparent px-0.5 text-lg text-foreground")}
        />
      </div>
      {onClearCompleted && hasCompleted && (
        <div className="flex justify-end px-2 pt-2">
          <button
            type="button"
            disabled={locked}
            data-screen-withheld=""
            onClick={onClearCompleted}
            className={cn(focusRing, "inline-flex min-h-10 items-center rounded-full bg-secondary px-3.5 text-sm font-medium text-secondary-foreground active:bg-accent disabled:opacity-40")}
          >
            Clear completed
          </button>
        </div>
      )}
    </div>
  );
}

/** Writing a text note or a checklist: its title, then its words or its items, under Back, the format, its actions and Done. */
export function NoteEditor({ title, kind, body, status, feedback, menu, onFormat, formatButtonProps, onBack, onDone, doneButtonProps, backLayer, backRef, className, ...props }: NoteEditorProps) {
  const titleId = useId();
  return (
    <section aria-labelledby={titleId} aria-label="New note" className={cn("absolute inset-0 z-10 flex flex-col bg-background", className)} {...props}>
      <div className="flex h-13 shrink-0 items-center gap-0.5 px-2">
        <button ref={backRef} type="button" aria-label="Back to notes" data-alpha-suite-control={backLayer} disabled={onBack === undefined} onClick={onBack} className={iconButton}><ChevronLeft aria-hidden className="size-5.5" /></button>
        <div className="grow" />
        {onFormat && (
          <button {...formatButtonProps} type="button" aria-label={kind === "list" ? "Turn into text" : "Turn into checklist"} onClick={onFormat} className={cn(iconButton, kind === "list" && "text-primary")}>
            <ListChecks aria-hidden className="size-5.5" />
          </button>
        )}
        {menu || <button type="button" aria-label="More" disabled className={iconButton}><Ellipsis aria-hidden className="size-5.5" /></button>}
        <button type="button" disabled={onDone === undefined} onClick={onDone} {...doneButtonProps} className={cn(focusRing, "min-h-11 rounded-full px-3 font-semibold text-foreground active:bg-accent disabled:opacity-40")}>Done</button>
      </div>
      {status && <div role="status" aria-live="polite" className="px-6 pb-1 text-xs text-muted-foreground">{status}</div>}
      {feedback == null ? null : <div className="mx-auto w-full max-w-3xl shrink-0 px-6">{feedback}</div>}
      <div id={titleId} className="mx-auto w-full max-w-3xl shrink-0 px-4 pt-1">{title}</div>
      {body}
    </section>
  );
}
