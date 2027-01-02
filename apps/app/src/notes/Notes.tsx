// spec/app/notes/index.md, "Story: See my notes"; spec/app/notes/index.md, "Story: Organise my notes"; spec/app/notes/index.md, "Story: Select and delete notes"; spec/app/notes/editor.md, "Story: Write a note"; spec/app/notes/trash.md, "Story: Delete a note and get it back"
import { Alert, AppHeader, Button, Chip, ConfirmDialog, Input, LinkNoteView, Menu, MenuContent, MenuItem, MenuTrigger, NoteBody, NoteChecklist, NoteEditor as NoteForm, type NoteEditorItem, NoteMenu, NoteRow, NoteTitle, SearchField, Sheet, SheetContent, cn, focusRing, noteMenuItem, noteMenuPanel, NotesList as NoteRows, Spinner, VoiceNoteView } from "@repo/ui";
import { Effect, Exit } from "effect";
import { Copy, Download, Ellipsis, FileDown, FileUp, Folder, FolderInput, LayoutGrid, List, ListChecks, Mail, Mic, Pin, Plus, Share2, Trash2 } from "lucide-react";
import { memo, use, useCallback, useMemo, useRef, useState, useSyncExternalStore, type ComponentProps, type FormEvent, type ReactNode, type RefObject } from "react";
import { flushSync } from "react-dom";
import * as Notes from "../../gen/app__notes.ts";
import { Machine as NotesMachine } from "../../gen/app__notes.effect.vibe";
import * as Editor from "../../gen/app__notes__editor.ts";
import { Machine as EditorMachine } from "../../gen/app__notes__editor.effect.vibe";
import { Machine as ActionsMachine, canOpenMenu, canReviewShare } from "../../gen/app__notes__actions.effect.vibe";
import * as Trash from "../../gen/app__notes__trash.ts";
import { Machine as TrashMachine } from "../../gen/app__notes__trash.effect.vibe";
import { Machine as PreviousMachine, canShow as canReadPrevious } from "../../gen/app__notes__savedImport.effect.vibe";
import { Machine as LinkMachine } from "../../gen/app__notes__linkNote.effect.vibe";
import { Machine as VoiceMachine } from "../../gen/app__notes__voice.effect.vibe";
import type { Destination, VoiceNote as VoiceNoteState } from "../../gen/app__notes__voice.ts";
import { useMachine as useActions } from "../../gen/app__notes__actions.react.ts";
import { useMachine as useNotes } from "../../gen/app__notes.react.ts";
import { useMachine as useEditor } from "../../gen/app__notes__editor.react.ts";
import { useMachine as useTrash } from "../../gen/app__notes__trash.react.ts";
import { useMachine as useLink } from "../../gen/app__notes__linkNote.react.ts";
import { useMachine as useMic } from "../../gen/app__notes__microphone.react.ts";
import { useMachine as useRecorder } from "../../gen/app__notes__recording.react.ts";
import { useMachine as usePrevious } from "../../gen/app__notes__savedImport.react.ts";
import { useMachine as useTransfer } from "../../gen/app__notes__transfer.react.ts";
import { useMachine as useVoice } from "../../gen/app__notes__voice.react.ts";
import { NoteDocuments } from "../platform/index.vibe";
import { native } from "../platform/index.vibe";
import { NoteDevice } from "../platform/index.vibe";
import { unfinished } from "../../gen/app__notes__recording.ts";
import { type Alpha, type Readable, shallow, useStore } from "../runtime/ui.tsx";
import { bindScreenControlVisit, bindScreenFill, claimScreenPress, isScreenTargetProtected, pressElement, reportScreenPress, screenControlVisit, seeScreen } from "../assistant/screen-dom.ts";
import { bindNoteDiscard } from "../assistant/screen-control.vibe";
import { suiteListSearch, suiteScreenDestination, suiteScreenReview, suiteScreenRowAt } from "../assistant/suite-web-screen.ts";
import { StandaloneView } from "../surface.ts";
import { externalStore, fresh } from "../runtime/index.vibe";
import { untimed } from "../runtime/index.vibe";
import { AppBack } from "../shell/ui.tsx";
import { Layers, Over, SharePanel, Under } from "../shell/ui.tsx";
import { launcherFirstHeader, launcherInnerHeader, launcherTop } from "../shell/ui.tsx";
import { type Collection, type DraftWords, NoteContent, audioIdOf, fromSaved, hasContent, numberOf, savedVoice, sourced } from "./content.vibe";
import { reviewSaved } from "./actions.vibe";
import { NoteEditor } from "./editor.vibe";
import { deleteSelection, discardNote, enter, retryList } from "./notes.vibe";
import { record } from "./recording.vibe";
import { Previous } from "./Previous.tsx";
import { savedImportReadLoaded } from "./previous.vibe";
import { clock, dated, matchesNoteQuery, preview, showsNotesLayer, titleOf } from "./present.ts";
import { MicrophoneUnavailable, Recording } from "./Recording.tsx";
import { RecentlyDeleted } from "./RecentlyDeleted.tsx";
import { trashReadLoaded } from "./trash.vibe";
import { VoiceReview, confirmedVoicePlayback, copyTranscript, generateTranscript, pageOf, voicePlaybackRequest, type TranscriptionRequest } from "./sides.vibe";
import { From } from "../runtime/index.vibe";

type Runtime = Alpha["runtime"];
/** A row of the Notes options menu, whose icons are 22px. */
const notesOption = cn(noteMenuItem, "[&_svg:not([class*='size-'])]:size-5.5");

type RenameFolder = { readonly op: "RenameFolder"; readonly folder: Notes.Folder; readonly owner: number; readonly shelf: number; readonly ticket: number };
type Form = { readonly op: "AddFolder"; readonly owner: number } | RenameFolder;
const renameFolderLayer = "notes-folder-rename";
const emptySelectionLayer = "notes-selection-empty";
const unavailableLayer = "notes-list-unavailable";
const editorActionsLayer = "notes-editor-actions";
const detailActionsLayer = "notes-detail-actions";
const linkRemoveReviewLayer = "notes-link-remove-review";
const checklistDraftLayer = "notes-checklist-draft";
const shareLayer = "notes-share";
const voicePlaybackLayer = "notes-voice-playback";
const voiceNoteLayer = "notes-voice-note";
const voiceTranscribingLayer = "notes-voice-transcribing";
const voiceTranscriptLayer = "notes-voice-transcript-review";
const noteActionsTitle = "Note actions";
const noteRowNumbers = new WeakMap<HTMLButtonElement, number>();

// spec/app/notes/index.md, "Story: Open a note"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function savedNoteDestination(entry: Notes.Row, collection: Collection) {
  const note = collection.noteByNumber.get(entry.id);
  if (!note || entry.revision !== collection.version || entry.kind === "Link") return undefined;
  if (entry.kind === "Voice") return savedVoice(note) ? voiceNoteLayer : undefined;
  if (entry.source.tie !== "NoLink" || !hasContent(fromSaved(note, collection.owner, entry.revision))) return undefined;
  return entry.kind === "Text" ? "notes-editor" : checklistDraftLayer;
}

type NoteListFilter = { readonly collection: Collection; readonly searchQuery: string; readonly waitingDraft: Editor.Editor | undefined };
type NoteListVisit = NoteListFilter & { readonly layout: "list" | "grid"; readonly rows: readonly Notes.Row[] };

function visibleNoteRows(state: Notes.Notes, { collection, searchQuery, waitingDraft }: NoteListFilter) {
  const searching = searchQuery.trim() !== "";
  return Notes.shown(state).filter((item) => {
    if (item.id === waitingDraft?.note) return false;
    const note = collection.noteByNumber.get(item.id);
    return note !== undefined && (!searching || matchesNoteQuery(note, searchQuery));
  });
}

function bindSavedNoteRow({ runtime, state, entry, index, button, visit, prepare }: {
  readonly runtime: Runtime;
  readonly visit: NoteListVisit;
  readonly state: Notes.Notes;
  readonly entry: Notes.Row;
  readonly index: number;
  readonly button: HTMLButtonElement;
  readonly prepare: (open: () => void) => void;
}) {
  return suiteScreenDestination(button, () => {
    const shelf = button.closest('[data-alpha-subview="notes-list"][data-alpha-suite-layer="notes-list"]');
    const shell = shelf?.closest("main");
    const input = shelf?.querySelector<HTMLInputElement>('input[type="search"][data-alpha-suite-control]');
    if (!shelf || !shell || !input) return undefined;
    const { collection, searchQuery } = visit;
    const content = runtime.runSync(NoteContent);
    const read = () => runtime.runSync(Effect.flatMap(NotesMachine, (machine) => machine.get()));
    const same = (current: Notes.Notes) => current.owner === state.owner && current.filter === state.filter
      && current.shelf === state.shelf && current.read.ticket === state.read.ticket && current.version === entry.revision
      && Notes.readyForNew(current) && !Notes.writing(current) && !current.review.showing
      && content.boundTo(state.owner) && content.snapshot().collection === collection && visibleNoteRows(current, visit)[index]?.id === entry.id;
    const current = (live: Notes.Notes) => same(live) && !button.closest("[inert],[aria-hidden=true]")
      && shelf.matches('[data-alpha-suite-layer="notes-list"]') && noteRowNumbers.get(button) === entry.id
      && shelf.contains(input) && input.value === searchQuery && screenControlVisit(input) === visit
      && suiteScreenRowAt(shelf, button, index);
    if (!current(read())) return undefined;
    let accepted = false;
    prepare(() => {
      const event = { type: "openRow", id: entry.id, covered: false } as const;
      void runtime.runPromiseExit(Effect.flatMap(NotesMachine, (machine) => machine.send(event, From.owner, current)))
        .then((result) => { accepted = Exit.isSuccess(result); });
    });
    return (anchor) => {
      if (!accepted || !same(read()) || !shell.contains(anchor) || !shell.contains(shelf)
        || !anchor.querySelector('button[data-alpha-suite-control="notes-list"]')) return false;
      if (entry.kind === "Voice") {
        const voice = runtime.runSync(Effect.flatMap(VoiceMachine, (machine) => machine.get()));
        return voice.showing && voice.owner === state.owner && voice.note === entry.id && voice.revision === entry.revision
          && voice.play.status === "Idle" && !voice.review.showing && !voice.sharing;
      }
      const editor = runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get()));
      const draft = content.snapshot().draft;
      return ordinarySavedNote(editor) && editor.owner === state.owner && editor.note === entry.id && editor.kind === entry.kind
        && editor.draft.base === entry.revision && draft?.owner === collection.owner && draft.base === entry.revision
        && draft.kind === entry.kind && draft.id === collection.noteByNumber.get(entry.id)?.id;
    };
  }, visit, "read");
}

function showsNoteActions(trigger: HTMLButtonElement, menu: Element): boolean {
  const companionMenu = menu.matches('[role="dialog"][data-alpha-menu-dialog]')
    && menu.querySelector('[role="menu"][data-alpha-menu-actions]')?.getAttribute("aria-label") === noteActionsTitle;
  return menu.id !== "" && (menu.getAttribute("role") === "menu" || companionMenu) && menu.getAttribute("data-state") === "open"
    && menu.getAttribute("aria-label") === noteActionsTitle
    && trigger.getAttribute("aria-controls") === menu.id && trigger.getAttribute("aria-expanded") === "true";
}

function sameRenameTarget(current: Notes.Notes, draft: RenameFolder): boolean {
  return current.owner === draft.owner && current.shelf === draft.shelf && current.filter === draft.folder.id
    && current.folders.some((folder) => folder.id === draft.folder.id && folder.name === draft.folder.name);
}

function sameRenameFolder(current: Notes.Notes, draft: RenameFolder): boolean {
  return Notes.readyForNew(current) && !Notes.writing(current) && current.read.ticket === draft.ticket && sameRenameTarget(current, draft);
}

const transferNotices = {
  Done: "Saved",
  NotDone: "Couldn't save",
  Unsure: "Save unconfirmed",
  NoAccess: "File inaccessible",
  Unread: "Unreadable text",
} as const;

function segmentIndexFor(segments: ReadonlyArray<unknown>, offsetMs: number, count: number, maxAllowed: number): number {
  const cap = Math.max(0, Math.min(count - 1, maxAllowed));
  let elapsed = 0;
  for (let index = 0; index < segments.length && index <= cap; index++) {
    const row = segments[index];
    const duration = typeof row === "object" && row !== null && "durationMs" in row && typeof row.durationMs === "number" ? row.durationMs : 30_000;
    if (offsetMs < elapsed + duration) return index;
    elapsed += duration;
  }
  return cap;
}

function TransferNotice({ runtime }: { readonly runtime: Runtime }) {
  const transfer = useTransfer(runtime);
  const notice = transfer.state?.notice;
  if (notice === undefined || notice === "Quiet") return null;
  const dismiss = { type: "dismiss" } as const;
  return <Alert variant={notice === "Done" ? "info" : "warn"} className="mb-2">
    {transferNotices[notice]}
    {transfer.can(dismiss, "Owner") && <Button size="sm" variant="ghost" onClick={() => void transfer.send(dismiss, From.owner)}>Dismiss</Button>}
  </Alert>;
}

type Drafts = Readable<{ readonly draft: DraftWords | undefined }>;
type Edit = (mutate: (draft: DraftWords) => DraftWords) => void;
/** The item typed into a checklist's Add item and not added yet: kept beside the draft, so a key typed in it draws only the field. */
type PendingValue = { readonly text: string; readonly revision: number };
type Pending = Readable<PendingValue> & { readonly set: (text: string) => void };
type FieldProps = { readonly drafts: Drafts; readonly edit: Edit; readonly locked: boolean };

function newPendingItem(): Pending {
  const store = externalStore<PendingValue>({ text: "", revision: 0 });
  return { ...store, set: (text) => store.set({ text, revision: store.snapshot().revision + 1 }) };
}

const pendingItemText = ({ text }: PendingValue) => text.trim().slice(0, 500);

function checklistAsText(items: DraftWords["items"], trailing: string): string {
  return [...items.map(({ t }) => t), ...(trailing === "" ? [] : [trailing])].join("\n");
}

function checklistLines(body: string): string[] {
  return body.split("\n").filter((line) => line.trim() !== "").map((line) => line.slice(0, 500));
}

function reviewChecklistFormat(body: string) {
  if (body.length > 4_200 || /[^\P{Cc}\n]|[\u2028\u2029]|\p{Bidi_Control}/u.test(body)) return undefined;
  const rows = checklistLines(body);
  const summary = "Each nonblank line becomes an unchecked item. Lines over 500 characters are shortened. This can save the note automatically.";
  const detail = [summary, ...(rows.length === 0 ? ["There are no checklist items."] : rows.map((row, index) => `${index + 1}. ${row}`))].join("\n");
  return detail.length <= 4_200 && !/\p{Cs}/u.test(detail) ? { rows, detail } : undefined;
}

function pendingItemAt(editor: Element, pending: PendingValue): HTMLInputElement | null {
  const field = editor.querySelector<HTMLInputElement>('input[aria-label="New item"]');
  return field && field.value === pending.text && field.dataset.alphaDraftRevision === String(pending.revision) ? field : null;
}

/** What `read` makes of the draft in the editor, drawn again only when that changes. */
function useDraft<T>(drafts: Drafts, read: (draft: DraftWords | undefined) => T): T {
  const now = () => read(drafts.snapshot().draft);
  return useSyncExternalStore(drafts.subscribe, now, now);
}

const kindOfDraft = (draft: DraftWords | undefined) => draft?.kind;
const pinnedOfDraft = (draft: DraftWords | undefined) => draft?.pinned === true;
const hasDraftContent = (draft: DraftWords | undefined) => draft !== undefined && hasContent(draft);
const unasked = () => false;
const noItems: DraftWords["items"] = [];
const titleOfDraft = (draft: DraftWords | undefined) => draft?.title ?? "";
const bodyOfDraft = (draft: DraftWords | undefined) => draft?.body ?? "";
const itemsOfDraft = (draft: DraftWords | undefined) => draft?.items ?? noItems;

const editorState = (state: Editor.Editor | undefined) => state;
const waitingOf = (state: Editor.Editor | undefined) => state !== undefined && Editor.waiting(state);

const savingCurrentChecklist = (state: Editor.Editor) => state.kind === "Checklist"
  && state.draft.sync === "Saving" && state.draft.edits === state.draft.carried;

/** Redraw on the first edit outside a checklist's in-flight save, then let the fields draw later edits. */
function sameButCount(before: Editor.Editor | undefined, after: Editor.Editor | undefined): boolean {
  if (before === undefined || after === undefined || (!before.showing && Editor.waiting(before))) return before === after;
  const { draft: was, ...rest } = before;
  const { draft: now, ...next } = after;
  return was.sync === now.sync && was.base === now.base && savingCurrentChecklist(before) === savingCurrentChecklist(after) && shallow(rest, next);
}

/** The title as it is typed: what a key typed in it draws again. */
const TitleField = memo(function TitleField({ drafts, edit, locked, offered, checklist }: FieldProps & {
  readonly offered: boolean;
  readonly checklist?: { readonly bind?: typeof bindScreenFill; readonly revision: string };
}) {
  const changeTitle = (value: string) => edit((draft) => ({ ...draft, title: value.slice(0, 240) }));
  const bindTitle = (field: HTMLInputElement | null) => {
    if (!field || !checklist?.bind) return;
    return checklist.bind(field, (value) => {
      const editor = field.closest(`[data-alpha-suite-layer="${checklistDraftLayer}"]`);
      const before = drafts.snapshot().draft;
      if (!editor || before?.kind !== "Checklist" || field.readOnly
        || field.dataset.alphaDraftRevision !== checklist.revision || field.value !== before.title || value.length > field.maxLength) return undefined;
      return {
        retainedField: true,
        apply: () => changeTitle(value),
        confirmed: () => {
          const after = drafts.snapshot().draft;
          return editor.isConnected && editor.contains(field) && field.value === value && after?.title === value
            && after.kind === "Checklist" && after.owner === before.owner && after.id === before.id
            && after.creation === before.creation && after.items === before.items;
        },
      };
    });
  };
  return <NoteTitle ref={checklist?.bind ? bindTitle : undefined} data-alpha-suite-control={offered || checklist?.bind ? "" : undefined}
    data-alpha-draft-revision={checklist?.revision} data-screen-value-withheld="" maxLength={240}
    value={useDraft(drafts, titleOfDraft)} readOnly={locked} onChange={(event) => changeTitle(event.currentTarget.value)} />;
});

/** A text note's words as they are typed: what a key typed in them draws again. */
const BodyField = memo(function BodyField({ drafts, edit, locked }: FieldProps) {
  return <NoteBody data-alpha-suite-control="" data-screen-value-withheld="" maxLength={20_000} value={useDraft(drafts, bodyOfDraft)} readOnly={locked} onChange={(event) => {
    const body = event.currentTarget.value.slice(0, 20_000);
    edit((draft) => ({ ...draft, body }));
  }} />;
});

/** A checklist's items and the next one being typed: a key typed in an item draws that item again. */
const ChecklistField = memo(function ChecklistField({ drafts, edit, locked, creation, pending, bindField, currentEditor, onAddItem }: FieldProps & {
  readonly creation: string;
  readonly pending: Pending;
  readonly bindField?: typeof bindScreenFill;
  readonly currentEditor?: () => boolean;
  readonly onAddItem: () => void;
}) {
  const next = useStore(pending);
  const items = useDraft(drafts, itemsOfDraft);
  const shown = useMemo(() => items.map((item, index): NoteEditorItem => ({ key: item.id ?? `${creation}:${index}`, text: item.t, done: item.done })), [items, creation]);
  const onItem = useCallback((index: number, item: NoteEditorItem) => {
    const t = item.text.slice(0, 500);
    edit((draft) => ({ ...draft, items: draft.items.map((old, at) => at === index ? { ...old, t, done: item.done } : old) }));
  }, [edit]);
  const onRemoveItem = useCallback((index: number) => edit((draft) => ({ ...draft, items: draft.items.filter((_, at) => at !== index) })), [edit]);
  const onClearCompleted = useCallback(() => edit((draft) => ({ ...draft, items: draft.items.filter((item) => !item.done) })), [edit]);
  const bindItem = useCallback((field: HTMLInputElement | null, index: number, item: NoteEditorItem) => {
    if (!field || !bindField) return;
    return bindField(field, (value) => {
      const editor = field.closest(`[data-alpha-suite-layer="${checklistDraftLayer}"]`);
      const before = drafts.snapshot().draft;
      const row = before?.items[index];
      const pendingBefore = pending.snapshot();
      if (!editor || before?.kind !== "Checklist" || !row || field.readOnly
        || editor.querySelectorAll('input[aria-label="Item"]').item(index) !== field
        || item.key !== (row.id ?? `${creation}:${index}`) || row.t !== item.text || row.done !== item.done
        || field.value !== row.t || value.length > 500) return undefined;
      return {
        retainedField: true,
        apply: () => onItem(index, { ...item, text: value }),
        confirmed: () => {
          const after = drafts.snapshot().draft;
          const changed = after?.items[index];
          return editor.isConnected && editor.querySelectorAll('input[aria-label="Item"]').item(index) === field && field.value === value
            && after?.kind === "Checklist" && after.owner === before.owner && after.id === before.id
            && after.creation === before.creation && after.title === before.title && after.items.length === before.items.length
            && changed !== undefined && changed.id === row.id && changed.t === value && changed.done === row.done
            && before.items.every((other, at) => at === index || after.items[at] === other)
            && pending.snapshot() === pendingBefore;
        },
      };
    });
  }, [bindField, creation, drafts, onItem, pending]);
  const bindTick = useCallback((button: HTMLButtonElement | null, index: number, item: NoteEditorItem) => {
    if (!button || !currentEditor) return;
    return suiteScreenDestination(button, () => {
      const editor = button.closest(`[data-alpha-suite-layer="${checklistDraftLayer}"]`);
      const before = drafts.snapshot().draft;
      const row = before?.items[index];
      const pendingBefore = pending.snapshot();
      if (!editor || before?.kind !== "Checklist" || !row || !currentEditor() || button.disabled
        || editor.querySelectorAll('button[role="checkbox"]').item(index) !== button
        || item.key !== (row.id ?? `${creation}:${index}`) || row.t !== item.text || row.done !== item.done
        || button.getAttribute("aria-checked") !== String(row.done)) return undefined;
      return (anchor) => {
        const after = drafts.snapshot().draft;
        const changed = after?.items[index];
        return anchor === editor && editor.querySelectorAll('button[role="checkbox"]').item(index) === button
          && button.getAttribute("aria-checked") === String(!row.done)
          && after?.kind === "Checklist" && after.owner === before.owner && after.id === before.id
          && after.creation === before.creation && after.title === before.title && after.items.length === before.items.length
          && changed !== undefined && changed.id === row.id && changed.t === row.t && changed.done === !row.done
          && before.items.every((other, at) => at === index || after.items[at] === other) && pending.snapshot() === pendingBefore;
      };
    }, items, "local-draft");
  }, [creation, currentEditor, drafts, items, pending]);
  const itemToggle = useMemo(() => currentEditor ? { layer: checklistDraftLayer, ref: bindTick } : undefined, [bindTick, currentEditor]);
  const bindPending = currentEditor || next.text === "" ? bindField : undefined;
  const bindNext = (field: HTMLInputElement | null) => {
    if (!field || !bindPending) return;
    return bindPending(field, (value) => {
      const editor = field.closest('[data-alpha-suite-layer="notes-checklist-draft"]');
      const here = () => editor?.isConnected && editor.contains(field) && !field.readOnly && (!currentEditor || currentEditor());
      if (!here() || value.length > 500 || pending.snapshot() !== next || field.value !== next.text) return undefined;
      return {
        apply: () => pending.set(value),
        confirmed: () => here() === true && pending.snapshot().revision === next.revision + 1
          && pending.snapshot().text === value && field.value === value,
      };
    });
  };
  const text = pendingItemText(next);
  const offerAdd = currentEditor !== undefined && text !== "";
  const bindAdd = (button: HTMLButtonElement | null) => {
    if (!button || !currentEditor || !offerAdd) return;
    return suiteScreenReview(button, next, () => {
      const editor = button.closest(`[data-alpha-suite-layer="${checklistDraftLayer}"]`);
      const before = drafts.snapshot().draft;
      if (!editor || before?.kind !== "Checklist") return Promise.resolve(undefined);
      const field = pendingItemAt(editor, next);
      const title = editor.querySelector<HTMLInputElement>('input[aria-label="Title"]');
      const priorRows = Array.from(editor.querySelectorAll<HTMLInputElement>('input[aria-label="Item"]'));
      if (!field || !title || priorRows.length !== before.items.length) return Promise.resolve(undefined);
      const ready = () => editor.isConnected && editor.contains(button) && editor.contains(title) && title.value === before.title
        && drafts.snapshot().draft === before && pending.snapshot() === next && pendingItemAt(editor, next) === field && currentEditor();
      if (!ready()) return Promise.resolve(undefined);
      const appended = (anchor: Element) => {
        const after = drafts.snapshot().draft;
        const cleared = pending.snapshot();
        const rows = editor.querySelectorAll<HTMLInputElement>('input[aria-label="Item"]');
        const row = rows.item(priorRows.length);
        const item = after?.items.at(-1);
        return anchor === editor && editor.contains(button) && after?.kind === "Checklist" && after.owner === before.owner
          && after.id === before.id && after.creation === before.creation && after.title === before.title
          && after.items.length === before.items.length + 1
          && before.items.every(({ id, t, done }, index) => {
            const prior = after.items[index];
            return prior?.id === id && prior?.t === t && prior?.done === done;
          }) && item?.id !== undefined && item.t === text && !item.done
          && rows.length === priorRows.length + 1 && priorRows.every((prior, index) => rows.item(index) === prior)
          && row?.value === text && row.parentElement?.querySelector('[role="checkbox"]')?.getAttribute("aria-checked") === "false"
          && cleared.text === "" && cleared.revision === next.revision + 1 && pendingItemAt(editor, cleared) === field;
      };
      return Promise.resolve({
        title: "Add checklist item",
        detail: `Checklist “${before.title}”. Item “${text}”.`,
        perform: async (approved) => {
          if (!await approved() || !ready()) return "refused";
          // eslint-disable-next-line @eslint-react/dom-no-flush-sync -- synchronous DOM commit required before verifying screen receipt
          flushSync(() => pressElement(button));
          return appended;
        },
      });
    });
  };
  return <NoteChecklist items={shown} next={next.text} locked={locked} onItem={onItem} onRemoveItem={onRemoveItem}
    onClearCompleted={onClearCompleted}
    itemFieldRef={bindField ? bindItem : undefined} itemToggle={itemToggle} onNext={pending.set}
    nextInputProps={{ ref: bindPending ? bindNext : undefined, "data-alpha-suite-control": bindPending ? "" : undefined,
      "data-screen-value-withheld": "", "data-alpha-draft-revision": next.revision,
    }} onAddItem={onAddItem} addButtonProps={{ ref: offerAdd ? bindAdd : undefined, "data-alpha-suite-control": offerAdd ? "" : undefined,
      "data-screen-observe-only": "", "data-consequence": "outward",
    }} />;
});

/**
 * Pin or Unpin for the open note, and Move to each other folder.
 * Each is sent covered while the editor still holds an unsaved draft, so the list refuses it as it refuses opening a row then.
 */
function useOrganise(runtime: Runtime, note: number) {
  const list = useNotes(runtime);
  const covered = useEditor(runtime, waitingOf).state;
  const listed = list.state;
  const entry = useMemo(() => (listed === undefined ? undefined : Notes.shown(listed).find((row) => row.id === note)), [listed, note]);
  const organise = (event: Notes.Event) => list.can(event, "Owner") ? () => void list.send(event, From.owner) : undefined;
  const pin = entry && organise({ type: "change", c: { ...Notes.nothing, note: entry.id, base: entry.revision, op: entry.pinned ? "Unpin" : "Pin" }, covered });
  const moves = entry === undefined || list.state === undefined ? [] : [{ id: 0, name: "No folder" }, ...list.state.folders].flatMap((folder) => {
    const move = folder.id === entry.folder ? undefined : organise({ type: "change", c: { ...Notes.nothing, op: "Move", note: entry.id, base: entry.revision, folder: folder.id }, covered });
    return move ? [{ folder, move }] : [];
  });
  return { pinned: entry?.pinned === true, pin, moves };
}

/** The open note's editor: drawn again as its own draft and editor change, never because the list behind it did, and never for a key typed in it. */
function createEditorScreenBindings({
  checklist, canChecklist, currentChecklist, heldDraft, thinDraft, editable, reviewed, menuBound, actionsState, current,
  content, pending, actions, readActions, readEditor, exactEditor, noMenu, sharing, reviewShare,
  moreRef, actionsRef, shareRef, shareCloseRef,
}: {
  readonly checklist: boolean;
  readonly canChecklist: boolean;
  readonly currentChecklist: (() => boolean) | undefined;
  readonly heldDraft: DraftWords | undefined;
  readonly thinDraft: boolean;
  readonly editable: boolean;
  readonly reviewed: boolean;
  readonly menuBound: boolean;
  readonly actionsState: ReturnType<typeof useActions>["state"];
  readonly current: Editor.Editor;
  readonly content: Drafts;
  readonly pending: Pending;
  readonly actions: ReturnType<typeof useActions>;
  readonly readActions: () => NonNullable<ReturnType<typeof useActions>["state"]>;
  readonly readEditor: () => Editor.Editor;
  readonly exactEditor: () => boolean;
  readonly noMenu: () => boolean;
  readonly sharing: { readonly type: "openMenu"; readonly note: number; readonly revision: number; readonly link: Editor.Editor["link"]; readonly saved: boolean };
  readonly reviewShare: { readonly type: "reviewShare" };
  readonly moreRef: RefObject<HTMLButtonElement | null>;
  readonly actionsRef: RefObject<HTMLDivElement | null>;
  readonly shareRef: RefObject<HTMLDivElement | null>;
  readonly shareCloseRef: RefObject<HTMLButtonElement | null>;
}) {
  const bindFormat = (button: HTMLButtonElement | null) => {
    if (!button || !currentChecklist || heldDraft?.kind !== "Checklist") return;
    return suiteScreenDestination(button, () => {
      const editor = button.closest(`[data-alpha-suite-layer="${checklistDraftLayer}"]`);
      const next = pending.snapshot();
      if (!editor || !pendingItemAt(editor, next) || !currentChecklist()) return undefined;
      const trailing = pendingItemText(next);
      const expected = checklistAsText(heldDraft.items, trailing);
      return (anchor) => {
        const latest = readEditor();
        const after = content.snapshot().draft;
        const item = pending.snapshot();
        return anchor === editor && editor.contains(button) && button.getAttribute("aria-label") === "Turn into checklist"
          && editor.querySelector<HTMLTextAreaElement>('textarea[aria-label="Note"]')?.value === expected
          && latest.showing && latest.owner === current.owner && latest.note === current.note && latest.kind === "Text"
          && latest.draft.edits === current.draft.edits + 1
          && after?.kind === "Text" && after.owner === heldDraft.owner && after.id === heldDraft.id
          && after.creation === heldDraft.creation && after.title === heldDraft.title && after.body === expected && after.items.length === 0
          && (trailing === "" ? item === next : item.text === "" && item.revision === next.revision + 1);
      };
    }, heldDraft, "local-draft");
  };
  const formatChecklist = thinDraft && editable && heldDraft?.kind === "Text" ? reviewChecklistFormat(heldDraft.body) : undefined;
  const bindChecklistFormat = (button: HTMLButtonElement | null) => {
    if (!button || heldDraft?.kind !== "Text" || !formatChecklist) return;
    return suiteScreenReview(button, heldDraft, () => {
      const editor = button.closest('[data-alpha-suite-layer="notes-editor"]');
      const body = editor?.querySelector<HTMLTextAreaElement>('textarea[aria-label="Note"]');
      const next = pending.snapshot();
      if (!editor || !body) return Promise.resolve(undefined);
      const ready = () => editor.isConnected && editor.contains(button) && editor.contains(body) && body.value === heldDraft.body
        && pending.snapshot() === next && exactEditor() && noMenu();
      if (!ready()) return Promise.resolve(undefined);
      const converted = (anchor: Element) => {
        const latest = readEditor();
        const after = content.snapshot().draft;
        const fields = editor.querySelectorAll<HTMLInputElement>('input[aria-label="Item"]');
        const edits = current.draft.edits + 1;
        const sameFormat = latest.ticket === current.ticket || (latest.ticket === current.ticket + 1 && latest.draft.carried === edits);
        return anchor === editor && editor.contains(button) && button.getAttribute("aria-label") === "Turn into text" && !body.isConnected
          && latest.showing && latest.owner === current.owner && latest.note === current.note && sameFormat
          && latest.kind === "Checklist" && latest.draft.edits === edits
          && after?.kind === "Checklist" && after.owner === heldDraft.owner && after.id === heldDraft.id
          && after.creation === heldDraft.creation && after.title === heldDraft.title && after.pinned === heldDraft.pinned && after.body === ""
          && after.items.length === formatChecklist.rows.length && fields.length === formatChecklist.rows.length
          && formatChecklist.rows.every((text, index) => {
            const field = fields.item(index);
            const item = after.items[index];
            return item?.id !== undefined && item.t === text && !item.done && field?.value === text
              && field.parentElement?.querySelector('button[role="checkbox"]')?.getAttribute("aria-checked") === "false";
          }) && pending.snapshot() === next && pendingItemAt(editor, next) !== null;
      };
      return Promise.resolve({
        title: "Turn note into checklist",
        detail: formatChecklist.detail,
        perform: async (approved) => {
          if (!await approved() || !ready()) return "refused";
          // eslint-disable-next-line @eslint-react/dom-no-flush-sync -- synchronous DOM commit required before verifying screen receipt
          flushSync(() => pressElement(button));
          return converted;
        },
      });
    });
  };
  const offerMore = heldDraft !== undefined && (thinDraft || canChecklist) && actions.can(sharing, "Owner");
  const describeActions = heldDraft !== undefined && (current.kind === "Text" || checklist) && menuBound && actionsState?.open === true && !reviewed;
  const captureMore = (trigger: HTMLButtonElement) => {
    if (!offerMore) return undefined;
    const editor = trigger.closest('[data-alpha-subview="notes-editor"]');
    if (!editor || !exactEditor() || trigger.getAttribute("aria-expanded") !== "false" || actionsRef.current !== null
      || !canOpenMenu(readActions(), sharing.note, sharing.revision, sharing.link, sharing.saved, "Owner")) return undefined;
    const next = pending.snapshot();
    const field = checklist ? pendingItemAt(editor, next) : null;
    if (checklist && !field) return undefined;
    return () => {
      const opened = readActions();
      const menu = actionsRef.current;
      return menu && exactEditor() && editor.contains(trigger) && showsNoteActions(trigger, menu)
        && (!field || (editor.contains(field) && pending.snapshot() === next && field.value === next.text))
        && opened.open && !opened.sharing
        && opened.owner === current.owner && opened.note === current.note && opened.revision === current.draft.base ? menu : undefined;
    };
  };
  const bindMore = (trigger: HTMLButtonElement | null) => {
    moreRef.current = trigger;
    if (!trigger || !offerMore || !heldDraft) return;
    const cleanup = suiteScreenDestination(trigger, () => {
      const shown = captureMore(trigger);
      return shown && ((anchor) => anchor === shown());
    }, heldDraft);
    return () => {
      cleanup();
      if (moreRef.current === trigger) moreRef.current = null;
    };
  };
  const previewOffer = describeActions && actions.can(reviewShare, "Owner");
  const shareOpen = heldDraft !== undefined && (current.kind === "Text" || checklist) && reviewed && actionsState?.open === true && !actionsState.awaiting;
  const captureShareMenu = (shown: boolean) => {
    const menu = actionsRef.current;
    const trigger = moreRef.current;
    const editor = trigger?.closest('[data-alpha-subview="notes-editor"]');
    const next = pending.snapshot();
    const ticket = actionsState?.ticket;
    if (!menu || !trigger || !editor || ticket === undefined) return undefined;
    const retained = (isSharing: boolean) => {
      const live = readActions();
      return actionsRef.current === menu && moreRef.current === trigger && editor.contains(trigger) && showsNoteActions(trigger, menu)
        && exactEditor() && pending.snapshot() === next && live.open && !live.awaiting && live.sharing === isSharing
        && live.owner === current.owner && live.note === current.note && live.revision === current.draft.base && live.ticket === ticket;
    };
    return retained(shown) ? { menu, retained } : undefined;
  };
  const captureOpenShare = (item: HTMLDivElement) => {
    const source = captureShareMenu(false);
    if (!source?.menu.contains(item) || shareCloseRef.current !== null || !canReviewShare(readActions(), "Owner")) return undefined;
    return () => {
      const dialog = shareCloseRef.current?.closest(`[role="dialog"][data-alpha-suite-layer="${shareLayer}"]`);
      return dialog?.getAttribute("data-state") === "open" && source.retained(true)
        && shareRef.current === item && source.menu.contains(item) ? dialog : undefined;
    };
  };
  const bindOpenShare = (item: HTMLDivElement | null) => {
    shareRef.current = item;
    if (!item || !previewOffer || !heldDraft) return;
    const retire = suiteScreenDestination(item, () => {
      const shown = captureOpenShare(item);
      return shown && ((anchor) => anchor === shown());
    }, heldDraft);
    return () => {
      retire();
      if (shareRef.current === item) shareRef.current = null;
    };
  };
  const captureCloseShare = (button: HTMLButtonElement) => {
    const dialog = button.closest(`[role="dialog"][data-alpha-suite-layer="${shareLayer}"]`);
    const source = captureShareMenu(true);
    if (!dialog || dialog.getAttribute("data-state") !== "open" || !source || shareCloseRef.current !== button) return undefined;
    return () => !dialog.isConnected && source.retained(false) ? source.menu : undefined;
  };
  const bindCloseShare = (button: HTMLButtonElement | null) => {
    shareCloseRef.current = button;
    if (!button || !shareOpen || !heldDraft) return;
    const retire = suiteScreenDestination(button, () => {
      const restored = captureCloseShare(button);
      return restored && ((anchor) => anchor === restored());
    }, heldDraft);
    return () => {
      retire();
      if (shareCloseRef.current === button) shareCloseRef.current = null;
    };
  };
  return { bindFormat, formatChecklist, bindChecklistFormat, offerMore, describeActions, captureMore, bindMore, previewOffer, shareOpen, captureOpenShare, bindOpenShare, captureCloseShare, bindCloseShare };
}

// spec/app/notes/editor.md, "Only the owner discards an unsaved draft, or a new note open in the editor, and never one being saved"
/** Autosave clears fresh. A restored draft already has edits when its editor mounts. */
function useNewDraftOrigin(opened: Editor.Editor, creation: string, content: Drafts) {
  const [startedHere] = useState(() => {
    const draft = content.snapshot().draft;
    return opened.fresh && opened.made > 0 && opened.draft.edits === 0 && opened.kind === "Text"
      && draft?.id === "" && draft.made === opened.made && draft.creation === creation
      ? { owner: opened.owner, identity: draft.owner, creation } : undefined;
  });
  return startedHere;
}

const openSavedNote = (state: Editor.Editor) => state.showing && state.owner > 0 && state.note > 0 && !state.fresh
  && state.link.tie === "NoLink" && !state.gone && !state.deleting;
const ordinarySavedNote = (state: Editor.Editor) => openSavedNote(state) && !state.failed && state.draft.sync === "Kept";

// spec/app/notes/editor.md, "Story: Write a note"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
function checklistFields({ current, creation, content, pending, readEditor, noMenu, saved, standalone }: {
  readonly current: Editor.Editor;
  readonly creation: string;
  readonly content: Readable<{ readonly draft: DraftWords | undefined; readonly collection: Collection }>;
  readonly pending: Pending;
  readonly readEditor: () => Editor.Editor;
  readonly noMenu: () => boolean;
  readonly saved?: () => boolean;
  readonly standalone: boolean;
}): typeof bindScreenFill | undefined {
  if (saved) return (field, prepare) => bindScreenFill(field, (value) => saved() ? prepare(value) : undefined);
  if (!standalone || !savingCurrentChecklist(current)) return undefined;
  const { draft, collection } = content.snapshot();
  const note = collection.noteByNumber.get(current.note);
  if (!note || note.format?.kind !== "list" || sourced(note).source.tie !== "NoLink" || !draft || draft.kind !== "Checklist"
    || draft.id !== note.id || draft.creation !== creation || draft.owner !== collection.owner || numberOf("owner", draft.owner) !== current.owner
    || draft.base !== collection.version || draft.base !== current.draft.base) return undefined;
  const available = (live: Editor.Editor) => openSavedNote(live) && !live.full && !live.unreadable && !live.dropping
    && !live.asked && !live.binning && live.pinning === "Unasked";
  if (!available(current)) return undefined;
  const sameSave = (words: DraftWords) => {
    const live = readEditor();
    const snapshot = content.snapshot();
    return available(live) && noMenu() && snapshot.collection === collection && snapshot.draft === words
      && live.owner === current.owner && live.note === current.note && live.kind === "Checklist" && live.ticket === current.ticket
      && live.draft.sync === "Saving" && live.draft.base === draft.base && live.draft.carried === current.draft.carried
      && live.draft.edits === current.draft.carried + (words === draft ? 0 : 1);
  };
  return (field, prepare) => {
    const releaseVisit = bindScreenControlVisit(field, draft);
    const releaseFill = bindScreenFill(field, (value) => {
      if (!sameSave(draft)) return undefined;
      const before = pending.snapshot();
      const fill = prepare(value);
      if (!fill) return undefined;
      let applied: DraftWords | undefined;
      return {
        retainedField: true,
        apply: () => {
          fill.apply();
          applied = content.snapshot().draft;
        },
        confirmed: () => applied !== undefined && sameSave(applied) && (applied === draft || pending.snapshot() === before) && fill.confirmed(),
      };
    });
    return () => { releaseFill(); releaseVisit(); };
  };
}

function bindNewNoteMenu(
  trigger: HTMLButtonElement, origin: NonNullable<ReturnType<typeof useNewDraftOrigin>>,
  current: Editor.Editor, readEditor: () => Editor.Editor,
  content: Readable<{ readonly draft: DraftWords | undefined; readonly collection: Collection }>,
  pristine: DraftWords | undefined,
) {
  const read = (latest = readEditor()) => {
    const { draft, collection } = content.snapshot();
    if (draft?.owner !== origin.identity || collection.owner !== draft.owner || draft.creation !== origin.creation
      || draft.kind !== "Text" || !latest.showing || latest.owner !== current.owner || latest.note !== current.note
      || latest.ticket !== current.ticket || latest.draft.base !== current.draft.base || latest.link.tie !== "NoLink"
      || !(current.fresh ? latest.fresh && Editor.canDiscardDraft(latest, "Owner") : ordinarySavedNote(latest))) return undefined;
    return draft;
  };
  const unbind = bindNoteDiscard(trigger, read);
  if (!pristine) return unbind;
  const sameDraft = () => {
    const latest = readEditor();
    return !latest.failed && latest.kind === "Text" && latest.made === pristine.made && latest.draft.edits === 0
      && pristine.id === "" && read(latest) === pristine;
  };
  const release = suiteScreenDestination(trigger, () => {
    const editor = trigger.closest('[data-alpha-subview="notes-editor"]');
    if (!editor || !sameDraft() || trigger.getAttribute("aria-expanded") !== "false") return undefined;
    return (menu) => editor.contains(trigger) && showsNoteActions(trigger, menu) && sameDraft();
  }, pristine);
  return () => { release(); unbind(); };
}

function DraftWarning({ current, showSaveNotice, owner, action }: {
  readonly current: Editor.Editor;
  readonly showSaveNotice: boolean;
  readonly owner: (event: Editor.Event) => boolean;
  readonly action: (choice: "keepMine" | "takeSaved" | "keepAsNew") => void;
}) {
  return <>
    {current.draft.sync === "Conflicted" && <Alert variant="warn" className="mb-2" data-alpha-notes-recovery={current.gone ? undefined : ""}
      data-alpha-suite-layer={showSaveNotice && !current.gone ? "notes-draft-conflict" : undefined} data-alpha-suite-describe="notice">Note changed
      <div className="mt-2 flex flex-wrap gap-2" data-screen-withheld="">
        {owner({ type: "keepMine" }) && <Button size="sm" onClick={() => action("keepMine")}>Keep mine</Button>}
        {owner({ type: "takeSaved" }) && <Button size="sm" variant="secondary" onClick={() => action("takeSaved")}>Use saved note</Button>}
      </div>
    </Alert>}
    {current.gone && <Alert variant="warn" className="mb-2" data-alpha-notes-recovery=""
      data-alpha-suite-layer={showSaveNotice ? "notes-draft-deleted" : undefined} data-alpha-suite-describe="notice">Note deleted
      <div className="mt-2 flex flex-wrap gap-2" data-screen-withheld="">
        {owner({ type: "keepAsNew" }) && <Button size="sm" onClick={() => action("keepAsNew")}>Keep as a new note</Button>}
      </div>
    </Alert>}
  </>;
}

const EditorScreen = memo(function EditorScreen({ runtime, creation, opened, captureNotesReturn }: {
  readonly runtime: Runtime;
  readonly creation: string;
  readonly opened: Editor.Editor;
  readonly captureNotesReturn: CaptureNotesReturn;
}) {
  const content = useMemo(() => runtime.runSync(NoteContent), [runtime]);
  const writer = useMemo(() => runtime.runSync(NoteEditor), [runtime]);
  const standalone = use(StandaloneView) === "Notes";
  const startedHere = useNewDraftOrigin(opened, creation, content);
  const kind = useDraft(content, kindOfDraft);
  const pinnedNew = useDraft(content, pinnedOfDraft);
  const writing = useEditor(runtime, editorState, sameButCount);
  const actions = useActions(runtime);
  const organised = useOrganise(runtime, writing.state?.note ?? 0);
  const bin = useTrash(runtime).state;
  const transfer = useTransfer(runtime);
  const hasDocuments = runtime.runSync(NoteDocuments).available;
  const filled = useDraft(content, writing.state?.failed === true ? hasDraftContent : unasked);
  const [pending] = useState(newPendingItem);
  const [unboundMenu, setUnboundMenu] = useState(false);
  const moreRef = useRef<HTMLButtonElement>(null);
  const actionsRef = useRef<HTMLDivElement>(null);
  const shareRef = useRef<HTMLDivElement>(null);
  const shareCloseRef = useRef<HTMLButtonElement>(null);
  const edit = useCallback((mutate: (draft: DraftWords) => DraftWords) => {
    const updated = content.updateDraft(mutate);
    if (updated !== undefined) void runtime.runPromise(writer.syncEdit(updated));
  }, [content, runtime, writer]);
  const allows = writing.can;
  const flushPendingNext = useCallback(() => {
    const typed = pendingItemText(pending.snapshot());
    if (typed === "" || content.snapshot().draft?.kind !== "Checklist" || !allows({ type: "edit", now: untimed }, "Owner")) return;
    edit((draft) => ({ ...draft, items: [...draft.items, { id: fresh(), t: typed, done: false }] }));
    pending.set("");
  }, [pending, content, allows, edit]);
  const current = writing.state;
  if (!current?.showing || kind === undefined) return null;
  const owner = (event: Editor.Event) => writing.can(event, "Owner");
  const send = (event: Editor.Event) => void writing.send(event, From.owner);
  const action = (which: "close" | "save" | "takeSaved" | "keepMine" | "keepAsNew") => void runtime.runPromise(writer[which]());
  const checklist = kind === "Checklist";
  const editable = owner({ type: "edit", now: untimed });
  const close = owner({ type: "close" }) ? () => { flushPendingNext(); action("close"); } : undefined;
  const ready = bin !== undefined && Trash.ready(bin);
  const deletion: Editor.Event = { type: "deleteNote", ready };
  const deletable = owner(deletion);
  // spec/app/notes/editor.md, "More over a saved note stays offered while an edit waits to be saved or a save is on its way, and its Share and Delete wait for the save to land"
  const deleteWhenSaved = !deletable && owner({ type: "deleteWhenSaved", ready });
  const shareWhenSaved = owner({ type: "shareWhenSaved" });
  const exporting = { type: "exportNote", note: current.note, revision: current.draft.base } as const;
  const linkedExport = current.link.tie !== "NoLink" && hasDocuments && current.draft.sync === "Kept" && transfer.can(exporting, "Owner");
  const sharing = { type: "openMenu", note: current.note, revision: current.draft.base, link: current.link, saved: current.draft.sync === "Kept" && !current.deleting } as const;
  const actionsState = actions.state;
  const isFresh = current.fresh;
  const menuBound = !isFresh && sharing.saved && actionsState?.owner === current.owner && actionsState.note === current.note && actionsState.revision === current.draft.base;
  const reviewed = menuBound && actionsState.sharing;
  const menuOpen = menuBound ? actionsState.open : unboundMenu;
  const canDescribeDraft = !reviewed && !current.deleting && current.link.tie === "NoLink"
    && current.owner > 0 && content.boundTo(current.owner);
  const showSaveNotice = canDescribeDraft && !menuOpen;
  const thinDraft = kind === "Text" && current.link.tie === "NoLink" && !current.gone && !current.deleting
    && current.draft.sync !== "Conflicted" && !reviewed && !menuOpen;
  const savedDraft = ordinarySavedNote(current) ? content.snapshot().draft : undefined;
  const heldDraft = savedDraft?.creation === creation && savedDraft.kind === kind && savedDraft.id !== "" ? savedDraft : undefined;
  const readEditor = () => runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get()));
  const exactEditor = () => {
    const latest = readEditor();
    return heldDraft !== undefined && ordinarySavedNote(latest) && latest.owner === current.owner && latest.note === current.note && latest.kind === kind
      && latest.ticket === current.ticket && latest.draft.base === current.draft.base && latest.draft.edits === current.draft.edits
      && content.snapshot().draft === heldDraft;
  };
  const readActions = () => runtime.runSync(Effect.flatMap(ActionsMachine, (machine) => machine.get()));
  const noMenu = () => {
    const menuState = readActions();
    return moreRef.current?.getAttribute("aria-expanded") !== "true"
      && (menuState.owner !== current.owner || menuState.note !== current.note || (!menuState.open && !menuState.sharing));
  };
  const canChecklist = checklist && heldDraft !== undefined && editable && !reviewed && !menuOpen;
  const currentChecklist = canChecklist ? () => exactEditor() && noMenu() : undefined;
  const visibleChecklist = checklist && openSavedNote(current) && current.draft.sync !== "Conflicted" && !reviewed && !menuOpen;
  const bindField = visibleChecklist && editable ? checklistFields({
    current, creation, content, pending, readEditor, noMenu, saved: currentChecklist, standalone,
  }) : undefined;
  const offerExit = close !== undefined && heldDraft !== undefined && (thinDraft || canChecklist);
  const offerChecklistBack = offerExit && canChecklist;
  const bindEditorExit = (button: HTMLButtonElement | null) => {
    if (!button || !offerExit || !heldDraft) return;
    return suiteScreenDestination(button, () => {
      const editor = button.closest('[data-alpha-subview="notes-editor"]');
      if (!editor || !exactEditor() || !noMenu() || !Editor.canClose(readEditor())) return undefined;
      const next = pending.snapshot();
      if (checklist && !pendingItemAt(editor, next)) return undefined;
      const appending = checklist && next.text.trim() !== "";
      const returned = captureNotesReturn(current.owner, "Loaded", appending);
      if (!returned) return undefined;
      return (anchor) => {
        const latest = readEditor();
        const item = pending.snapshot();
        return !editor.isConnected && !latest.showing && latest.owner === current.owner && returned(anchor)
          && (appending ? item.text === "" && item.revision === next.revision + 1 : item === next);
      };
    }, heldDraft, "local-draft");
  };
  const changeFormat = () => {
    const trailing = pendingItemText(pending.snapshot());
    if (checklist && trailing !== "") pending.set("");
    edit((draft) => draft.kind === "Checklist"
      ? { ...draft, kind: "Text", body: checklistAsText(draft.items, trailing), items: [] }
      : { ...draft, kind: "Checklist", items: checklistLines(draft.body).map((t) => ({ id: fresh(), t, done: false })), body: "" });
  };
  const reviewShare = { type: "reviewShare" } as const;
  const closeShare = { type: "closeShare" } as const;
  const formatChecklist = thinDraft && editable && heldDraft?.kind === "Text" ? reviewChecklistFormat(heldDraft.body) : undefined;
  const offerMore = heldDraft !== undefined && (thinDraft || canChecklist) && actions.can(sharing, "Owner");
  const describeActions = heldDraft !== undefined && (current.kind === "Text" || checklist) && menuBound && actionsState?.open === true && !reviewed;
  const actionsLayer = describeActions || (menuOpen && canDescribeDraft) ? editorActionsLayer : undefined;
  const previewOffer = describeActions && actions.can(reviewShare, "Owner");
  const shareOpen = heldDraft !== undefined && (current.kind === "Text" || checklist) && reviewed && actionsState?.open === true && !actionsState.awaiting;
  const editorScreen = () => createEditorScreenBindings({
    checklist, canChecklist, currentChecklist, heldDraft, thinDraft, editable, reviewed, menuBound, actionsState, current,
    content, pending, actions, readActions, readEditor, exactEditor, noMenu, sharing, reviewShare,
    moreRef, actionsRef, shareRef, shareCloseRef,
  });
  const chooseDestination = (destination: Destination) => {
    const event = { type: "shareText", destination } as const;
    if (reviewed && actions.can(event, "Owner")) void actions.send(event, From.owner);
  };
  const status = current.draft.sync === "Saving" ? "Saving…" : current.failed ? "Couldn't save"
    : current.full ? "Storage full" : current.told === "WasUnknown" ? "Delete unconfirmed"
      : current.told === "WasRefused" ? "Couldn't delete" : current.told === "WasFull" ? "Recently deleted is full" : undefined;
  const discarding = owner({ type: "discardDraft" });
  const pinningNew = owner({ type: "pinNew", now: untimed });
  const sharingNew = owner({ type: "shareNew", now: untimed });
  const staying = (act: () => void) => (event: Event) => { event.preventDefault(); act(); };
  const run = (act: Parameters<Runtime["runPromise"]>[0]) => () => void runtime.runPromise(act);
  // spec/app/notes/editor.md, "Pin over a saved note stays offered while an edit waits to be saved or a save is on its way, and waits for the save to land"
  const pinAsked = current.pinning !== "Unasked";
  const pinned = isFresh ? pinnedNew : pinAsked ? current.pinning === "ToPin" : organised.pinned;
  const pinWhenSaved = !isFresh && owner({ type: "pinWhenSaved", pinned: !organised.pinned });
  const presentShare = (event: Event) => {
    event.preventDefault();
    const item = shareRef.current;
    const shown = item && event.target === item ? editorScreen().captureOpenShare(item) : undefined;
    const opened = actions.send(reviewShare, From.owner);
    if (item) reportScreenPress(item, opened.then((result) => Exit.isSuccess(result) && shown
      ? () => shown()?.querySelector("[data-alpha-assistant-in-layer]") != null : false));
  };
  const canShare = isFresh ? sharingNew : menuBound ? actions.can(reviewShare, "Owner") : shareWhenSaved || actions.can(sharing, "Owner");
  const shareChoice = isFresh ? sharingNew ? run(writer.shareNew()) : undefined
    : menuBound ? actions.can(reviewShare, "Owner") ? presentShare : undefined
      : shareWhenSaved ? run(writer.shareWhenSaved())
        : actions.can(sharing, "Owner") ? staying(() => { setUnboundMenu(false); void runtime.runPromise(reviewSaved(sharing)); }) : undefined;
  const pinChoice = isFresh ? pinningNew ? run(writer.pinNew(!pinnedNew)) : undefined
    : pinAsked ? undefined : organised.pin ?? (pinWhenSaved ? run(writer.pinWhenSaved(!organised.pinned)) : undefined);
  const deleteChoice = isFresh ? discarding ? run(writer.discard()) : undefined
    : deletable ? () => send(deletion) : deleteWhenSaved ? run(writer.deleteWhenSaved(ready)) : undefined;
  const deleteRevision = startedHere && startedHere.owner === current.owner && startedHere.creation === creation
    && kind === "Text" && current.link.tie === "NoLink" && (isFresh ? discarding : deletable && ordinarySavedNote(current))
    ? JSON.stringify([current.owner, creation, current.note, current.ticket, current.draft.base, current.draft.edits]) : undefined;
  const pristine = standalone && isFresh && thinDraft && deleteRevision && !current.failed && current.draft.edits === 0
    ? content.snapshot().draft : undefined;
  const bindMore = (trigger: HTMLButtonElement | null) => {
    const release = editorScreen().bindMore(trigger);
    if (!trigger || !startedHere || !deleteRevision) return release;
    const unbind = bindNewNoteMenu(trigger, startedHere, current, readEditor, content, pristine);
    return () => { unbind(); release?.(); };
  };
  const menu = (isFresh || current.note > 0) &&
    <Menu open={(menuBound && actionsState.open) || (!menuBound && unboundMenu)} onOpenChange={(open) => {
      if (open && actions.can(sharing, "Owner")) {
        setUnboundMenu(false);
        void actions.send(sharing, From.owner);
      } else setUnboundMenu(open);
      if (!open && actions.can({ type: "closeMenu" }, "Owner")) void actions.send({ type: "closeMenu" }, From.owner);
    }}>
      <MenuTrigger ref={bindMore} aria-label="More" data-alpha-suite-control={offerMore || pristine ? editorActionsLayer : undefined}
        data-screen-press-receipt={offerMore ? "" : undefined}
        onPointerDown={(event) => {
          if (event.button !== 0 || event.ctrlKey) return;
          const trigger = event.currentTarget;
          const shown = editorScreen().captureMore(trigger);
          reportScreenPress(trigger, Promise.resolve(shown ? () => shown() !== undefined : false));
        }}
        className={cn(focusRing, "flex h-13 w-11 shrink-0 items-center justify-center rounded-full active:bg-accent")}><Ellipsis aria-hidden className="size-5.5" /></MenuTrigger>
      <MenuContent ref={actionsRef} data-alpha-suite-layer={actionsLayer}
        data-alpha-suite-describe={actionsLayer ? "" : undefined} aria-label={noteActionsTitle} aria-labelledby={undefined}
        align="end" alignOffset={-61} sideOffset={4} className={noteMenuPanel}>
        {current.link.tie === "NoLink" && <MenuItem ref={(item) => editorScreen().bindOpenShare(item)} aria-label="Share note"
          data-alpha-suite-control={previewOffer ? shareLayer : undefined} data-screen-press-receipt={previewOffer ? "" : undefined}
          data-consequence={previewOffer ? "none" : undefined}
          className={noteMenuItem} disabled={!canShare} onSelect={shareChoice}><Share2 /> Share</MenuItem>}
        <MenuItem className={noteMenuItem} disabled={pinChoice === undefined} onSelect={pinChoice}><Pin /> {pinned ? "Unpin" : "Pin"}</MenuItem>
        <div role="separator" className="my-1 border-t border-border" />
        <MenuItem className={noteMenuItem} data-note-delete={deleteRevision} disabled={deleteChoice === undefined} onSelect={deleteChoice}><Trash2 /> Delete</MenuItem>
        {(organised.moves.length > 0 || linkedExport) && <div role="separator" className="my-1 border-t border-border" />}
        {organised.moves.map(({ folder, move }) => <MenuItem className={noteMenuItem} key={folder.id} onSelect={move}><FolderInput /> {folder.id === 0 ? "Move out of folder" : `Move to ${folder.name}`}</MenuItem>)}
        {linkedExport && <MenuItem className={noteMenuItem} onSelect={() => void transfer.send(exporting, From.owner)}><FileDown /> Save as text</MenuItem>}
      </MenuContent>
    </Menu>;
  return (
    <NoteForm
      className="relative inset-auto min-h-0 flex-1"
      data-alpha-subview="notes-editor"
      data-note-revision={deleteRevision}
      data-alpha-suite-layer={thinDraft ? "notes-editor" : visibleChecklist ? checklistDraftLayer : undefined}
      data-alpha-suite-describe={visibleChecklist ? "" : undefined}
      backLayer={(thinDraft && close) || offerChecklistBack ? "notes-list" : undefined}
      backRef={offerChecklistBack ? bindEditorExit : undefined}
      title={<TitleField drafts={content} edit={edit} locked={!editable} offered={thinDraft} checklist={checklist ? {
        bind: bindField, revision: JSON.stringify([current.ticket, current.draft.base, current.draft.edits]),
      } : undefined} />}
      body={checklist ? <ChecklistField drafts={content} edit={edit} locked={!editable} creation={creation}
        pending={pending} bindField={bindField} currentEditor={currentChecklist} onAddItem={flushPendingNext} /> : <BodyField drafts={content} edit={edit} locked={!editable} />}
      kind={checklist ? "list" : "text"}
      status={status}
      menu={menu}
      onFormat={editable ? changeFormat : undefined}
      formatButtonProps={canChecklist ? { ref: (button) => editorScreen().bindFormat(button), "data-alpha-suite-control": "notes-editor" } : !checklist ? {
        ref: formatChecklist ? (button) => editorScreen().bindChecklistFormat(button) : undefined, "data-alpha-suite-control": formatChecklist ? "" : undefined,
        "data-consequence": "outward", "data-screen-observe-only": "",
      } : undefined}
      onBack={close}
      onDone={close}
      doneButtonProps={offerExit ? { ref: bindEditorExit, "data-alpha-suite-control": "notes-list" } : undefined}
      feedback={<>
        <TransferNotice runtime={runtime} />
        <NoteSharePanel open={reviewed}
          close={() => { if (actions.can(closeShare, "Owner")) void actions.send(closeShare, From.owner); }}
          choose={chooseDestination} canSave={!native() || hasDocuments}
          screenClose={shareOpen ? {
            layer: shareLayer, returnLayer: editorActionsLayer, bind: (button) => editorScreen().bindCloseShare(button),
            press: (button) => {
              const restored = editorScreen().captureCloseShare(button);
              reportScreenPress(button, Promise.resolve(restored ? () => restored() !== undefined : false));
            },
          } : undefined}
          restore={() => (shareRef.current ?? moreRef.current)?.focus({ preventScroll: true })} />
        <DraftWarning current={current} showSaveNotice={showSaveNotice} owner={owner} action={action} />
        {current.failed && owner({ type: "save" }) && filled && <Button className="self-start" size="sm" onClick={() => action("save")}>Try again</Button>}
      </>}
    />
  );
});

type CaptureNotesReturn = (owner: number, requiredRead?: Notes.Notes["read"]["status"], expectRefresh?: boolean) => ((anchor: Element) => boolean) | undefined;
type NoteDetailProps = {
  readonly runtime: Runtime;
  readonly collection: Collection;
  readonly captureNotesReturn: CaptureNotesReturn | undefined;
};
type NoteDetail = { readonly owner: number; readonly note: number; readonly revision: number; readonly showing: boolean };

function noteDetailScreen({ props, layer, state, read, close }: {
  readonly props: NoteDetailProps;
  readonly layer: "notes-linked-note" | "notes-voice-note";
  readonly state: NoteDetail;
  readonly read: () => NoteDetail;
  readonly close: () => Promise<boolean>;
}) {
  const { runtime, collection, captureNotesReturn } = props;
  if (captureNotesReturn === undefined) return undefined;
  const sameCollection = () => runtime.runSync(NoteContent).snapshot().collection === collection;
  const paneOf = (button: HTMLButtonElement) => button.closest(`[data-alpha-suite-layer="${layer}"]`);
  const current = () => sameCollection() && read() === state;
  const captureBack = (button: HTMLButtonElement) => {
    const detail = paneOf(button);
    const returned = captureNotesReturn(state.owner, "Loaded");
    if (!detail || !returned || !current()) return undefined;
    return (anchor: Element) => {
      const after = read();
      return !detail.isConnected && !after.showing && after.owner === state.owner && after.note === state.note
        && after.revision === state.revision && sameCollection() && returned(anchor);
    };
  };
  const captureMore = (trigger: HTMLButtonElement) => {
    const detail = paneOf(trigger);
    const shell = detail?.closest("main");
    const shelf = shell?.querySelector('[data-alpha-subview="notes-list"]');
    const retained = captureNotesReturn(state.owner, "Loaded");
    if (!detail || !shell || !shelf || !retained?.(shelf) || !current() || trigger.getAttribute("aria-expanded") !== "false") return undefined;
    return () => {
      const id = trigger.getAttribute("aria-controls");
      const menu = id ? trigger.ownerDocument.getElementById(id) : null;
      return menu && current() && retained(shelf) && detail.contains(trigger) && shell.contains(menu)
        && showsNoteActions(trigger, menu) ? menu : undefined;
    };
  };
  return {
    frame: {
      "data-alpha-suite-layer": layer,
      backButtonProps: {
        "data-alpha-suite-control": "notes-list",
        "data-screen-press-receipt": "",
        ref: (button: HTMLButtonElement | null) => {
          if (!button) return;
          return suiteScreenDestination(button, () => captureBack(button), state);
        },
      },
    },
    onBack: (button: HTMLButtonElement) => {
      const returned = captureBack(button);
      reportScreenPress(button, close().then((accepted) => accepted ? () => {
        const root = seeScreen(button.ownerDocument)?.root;
        const shelf = '[data-alpha-subview="notes-list"]';
        const list = root?.matches(shelf) ? root : root?.querySelector(shelf);
        return list != null && returned?.(list) === true;
      } : false));
    },
    pressMore: (trigger: HTMLButtonElement) => {
      const shown = captureMore(trigger);
      reportScreenPress(trigger, Promise.resolve(() => shown?.() !== undefined));
    },
    bindMore: (trigger: HTMLButtonElement | null, focus?: { current: HTMLButtonElement | null }) => {
      if (focus) focus.current = trigger;
      if (!trigger) return;
      const cleanup = suiteScreenDestination(trigger, () => {
        const shown = captureMore(trigger);
        return shown && ((anchor) => anchor === shown());
      }, state);
      return () => {
        cleanup();
        if (focus?.current === trigger) focus.current = null;
      };
    },
  };
}

function LinkedNote(props: NoteDetailProps) {
  const { runtime, collection } = props;
  const link = useLink(runtime);
  const bin = useTrash(runtime);
  const state = link.state;
  const organised = useOrganise(runtime, state?.note ?? 0);
  if (!state?.showing) return null;
  const note = collection.noteByNumber.get(state.note);
  const data = note?.format?.data;
  const page = pageOf(data?.url);
  const liveMark = note === undefined ? state.link.mark : sourced(note).source.mark;
  const visitEvent = { type: "visit", mark: liveMark } as const;
  const backEvent = { type: "back" } as const;
  const close = link.can(backEvent, "Owner") ? () => link.send(backEvent, From.owner).then(Exit.isSuccess) : undefined;
  const readLink = () => runtime.runSync(Effect.flatMap(LinkMachine, (current) => current.get()));
  const thin = close && state.owner > 0 && note !== undefined && state.revision === collection.version
    && !state.changed && !state.review.showing && state.removal.outcome !== "Sent"
    ? noteDetailScreen({ props, layer: "notes-linked-note", state, close, read: readLink })
    : undefined;
  const offersCancel = props.captureNotesReturn !== undefined && close !== undefined && state.owner > 0 && note !== undefined
    && state.revision === collection.version && !state.changed && state.review.showing && state.review.revision === state.review.shown
    && state.removal.outcome !== "Sent" && state.link.mark === liveMark;
  const captureCancel = (button: HTMLButtonElement) => {
    const heldCollection = () => runtime.runSync(NoteContent).snapshot().collection === collection;
    const warning = button.closest("[data-alpha-link-remove-warning]");
    const pane = warning?.closest(`[data-alpha-suite-layer="${linkRemoveReviewLayer}"]`);
    const before = readLink();
    if (!offersCancel || !warning || !pane || before !== state || !heldCollection()) return undefined;
    return (anchor: Element) => {
      const after = readLink();
      return anchor === pane && pane.isConnected && !warning.isConnected && after.showing && !after.review.showing && !after.changed
        && after.owner === before.owner && after.note === before.note && after.revision === before.revision && after.link === before.link
        && after.removal === before.removal && heldCollection();
    };
  };
  const bindCancel = (button: HTMLButtonElement | null) => {
    if (!button || !offersCancel) return;
    return suiteScreenDestination(button, () => captureCancel(button), state);
  };
  const cancelRemoval = (button: HTMLButtonElement) => {
    const returned = captureCancel(button);
    if (!close) return;
    reportScreenPress(button, close().then((accepted) => accepted ? () => showsNotesLayer(button, "notes-linked-note", returned) : false));
  };
  const askRemove = { type: "askRemove" } as const;
  const confirmRemove = { type: "confirmRemove" } as const;
  const discardEvent: Trash.Event = { type: "discard", id: state.note, revision: state.revision, recording: 0, asked: 1, now: untimed, storage: true };
  const canAskRemove = link.can(askRemove, "Owner");
  const canDelete = note !== undefined && state.revision === collection.version && bin.can(discardEvent, "Owner");
  const clips = Array.isArray(data?.clips) ? data.clips.filter((part): part is string => typeof part === "string") : [];
  if (clips.length === 0 && note?.body.trim()) clips.push(note.body);
  return <LinkNoteView
    className="relative inset-auto min-h-0 flex-1"
    title={note === undefined ? "Link note" : titleOf(note)}
    domain={typeof data?.domain === "string" ? data.domain : URL.parse(page)?.hostname ?? ""}
    clips={clips}
    withholdSource={state.review.showing}
    backButtonProps={state.review.showing ? { "data-screen-withheld": "" } : thin?.frame.backButtonProps}
    data-alpha-suite-layer={offersCancel ? linkRemoveReviewLayer : thin?.frame["data-alpha-suite-layer"]}
    data-alpha-suite-describe={offersCancel ? "" : undefined}
    onBack={thin?.onBack ?? close}
    onVisit={page !== "" && link.can(visitEvent, "Owner") ? () => void link.send(visitEvent, From.owner) : undefined}
    menu={(canAskRemove || canDelete || organised.pin !== undefined) && <Menu>
      <MenuTrigger ref={thin?.bindMore} aria-label="More" data-alpha-suite-control={thin ? detailActionsLayer : undefined}
        data-screen-press-receipt={thin ? "" : undefined}
        data-screen-withheld={state.review.showing ? "" : undefined}
        onPointerDown={(event) => { if (event.button === 0 && !event.ctrlKey) thin?.pressMore(event.currentTarget); }}
        className={cn(focusRing, "flex size-13 shrink-0 items-center justify-center rounded-full active:bg-accent")}><Ellipsis aria-hidden className="size-5.5" /></MenuTrigger>
      <MenuContent aria-label={noteActionsTitle} aria-labelledby={undefined} sideOffset={4} alignOffset={2} className={noteMenuPanel}
        data-alpha-suite-layer={thin ? detailActionsLayer : undefined} data-alpha-suite-describe={thin ? "" : undefined}
        data-screen-withheld={state.review.showing ? "" : undefined}>
        {organised.pin && <MenuItem className={noteMenuItem} data-screen-withheld={thin ? "" : undefined} onSelect={organised.pin}><Pin /> {organised.pinned ? "Unpin" : "Pin"}</MenuItem>}
        {organised.pin && (canAskRemove || canDelete) && <div role="separator" className="my-1 border-t border-border" />}
        {canAskRemove && <MenuItem className={noteMenuItem} data-screen-withheld={thin ? "" : undefined}
          destructive onSelect={() => void link.send(askRemove, From.owner)}>Remove source</MenuItem>}
        {canDelete && <MenuItem className={noteMenuItem} data-screen-withheld={thin ? "" : undefined}
          destructive onSelect={() => void runtime.runPromise(discardNote(state.note, state.revision, 0))}><Trash2 /> Delete</MenuItem>}
      </MenuContent>
    </Menu>}
    feedback={<>
      {state.changed && <Alert variant="warn" className="mt-4">Note changed</Alert>}
      {state.removal.outcome === "Refused" && <Alert variant="warn" className="mt-4">Couldn't remove source</Alert>}
      {state.removal.outcome === "Unknown" && <Alert variant="warn" className="mt-4">Removal unconfirmed</Alert>}
      {state.review.showing && <Alert variant="warn" className="mt-4" data-alpha-link-remove-warning=""><h2>Remove web source?</h2>
        <div className="mt-2 flex gap-2">
          {close && <Button variant="secondary" ref={offersCancel ? bindCancel : undefined}
            data-alpha-suite-control={offersCancel ? "notes-linked-note" : undefined} data-screen-press-receipt={offersCancel ? "" : undefined}
            data-screen-observe-only={offersCancel ? undefined : ""} onClick={(event) => cancelRemoval(event.currentTarget)}>Cancel</Button>}
          {link.can(confirmRemove, "Owner") && <Button variant="destructive" data-screen-withheld="" onClick={() => void link.send(confirmRemove, From.owner)}>Remove</Button>}
        </div>
      </Alert>}
    </>}
  />;
}

function speaker(value: unknown) {
  const words = typeof value === "string" ? value.trim().split(/\s+/).filter(Boolean) : [];
  if (words.length === 0 || value === "me") return { initials: "You", who: "You", own: true };
  return { initials: words.map((word) => word[0]).join("").slice(0, 2).toUpperCase(), who: words[0] ?? "", own: false };
}

const destinations = [
  { destination: "EmailText", label: "Email", Icon: Mail },
  { destination: "SystemShare", label: "Share", Icon: Share2 },
  { destination: "CopyText", label: "Copy text", Icon: Copy },
  { destination: "SaveText", label: "Save file", Icon: Download },
] as const;

function NoteSharePanel({ open, close, choose, canSave, restore, screenClose }: {
  readonly open: boolean;
  readonly close: () => void;
  readonly choose: (destination: Destination) => void;
  readonly canSave: boolean;
  readonly restore: () => void;
  readonly screenClose?: ComponentProps<typeof SharePanel>["screenClose"];
}) {
  return <SharePanel open={open} close={close} restore={restore} screenClose={screenClose}
    destinations={destinations.filter(({ destination }) => destination !== "SaveText" || canSave).map(({ destination, label, Icon }) => ({ label, Icon, choose: () => choose(destination) }))} />;
}

function useTranscriptionReady(
  runtime: Runtime,
  active: boolean,
  audioId: string,
  noteId: string | undefined,
): boolean {
  const device = runtime.runSync(NoteDevice);
  const stateRef = useRef<{ key: string; ready: boolean }>({ key: "", ready: false });
  const key = active && audioId !== "" && noteId !== undefined ? `${audioId}\0${noteId}` : "";
  const subscribe = useCallback((notify: () => void) => {
    if (key === "" || noteId === undefined) return () => {};
    const controller = new AbortController();
    void runtime.runPromise(device.transcriptionReady(audioId, noteId), { signal: controller.signal }).then((ready) => {
      if (controller.signal.aborted) return;
      stateRef.current = { key, ready };
      notify();
    }).catch(() => {});
    return () => controller.abort();
  }, [audioId, device, key, noteId, runtime]);
  return useSyncExternalStore(
    subscribe,
    () => stateRef.current.key === key && stateRef.current.ready,
    () => false,
  );
}

function createVoiceNoteBindings(args: {
  readonly runtime: Runtime;
  readonly state: VoiceNoteState;
  readonly voice: ReturnType<typeof useVoice>;
  readonly device: ReturnType<Runtime["runSync"]> extends never ? never : typeof NoteDevice extends { readonly Service: infer S } ? S : never;
  readonly review: ReturnType<Runtime["runSync"]> extends never ? never : typeof VoiceReview extends { readonly Service: infer S } ? S : never;
  readonly staged: ReturnType<typeof VoiceReview extends { readonly Service: infer S } ? S extends { snapshot: () => infer R } ? () => R : never : never>;
  readonly pending: ReturnType<typeof VoiceReview extends { readonly Service: infer S } ? S extends { match: (s: VoiceNoteState) => infer R } ? () => R : never : never>;
  readonly offersTranscription: boolean;
  readonly transcribing: boolean;
  readonly transcriptReturnLayer: string | undefined;
  readonly transcriptPlaying: boolean;
  readonly openReview: boolean;
  readonly shownReview: boolean;
  readonly shareReturnLayer: string | undefined;
  readonly starting: boolean;
  readonly stopping: boolean;
  readonly readVoice: () => VoiceNoteState;
  readonly sameClip: (live: VoiceNoteState) => boolean;
  readonly naturallyFinished: (live: VoiceNoteState) => boolean;
  readonly quietVoice: (live: VoiceNoteState) => boolean;
  readonly cancel: { readonly type: "cancelTranscription" };
  readonly showTranscript: { readonly type: "showTranscript" };
  readonly back: { readonly type: "back" };
  readonly moreRef: RefObject<HTMLButtonElement | null>;
  readonly retryRef: RefObject<HTMLButtonElement | null>;
  readonly transcriptionPressRef: RefObject<{ button: HTMLButtonElement; before: VoiceNoteState; issued?: TranscriptionRequest } | undefined>;
  readonly transcriptRef: RefObject<HTMLDivElement | null>;
  readonly reviewButtonRef: RefObject<HTMLButtonElement | null>;
}) {
  const { runtime, state, voice, device, review, staged, pending } = args;
  const { offersTranscription, transcribing, transcriptReturnLayer, transcriptPlaying, openReview, shownReview, shareReturnLayer, starting, stopping } = args;
  const { readVoice, sameClip, naturallyFinished, quietVoice, cancel, showTranscript, back } = args;
  const { moreRef, retryRef, transcriptionPressRef, transcriptRef, reviewButtonRef } = args;
  const retainRecognitionPane = (button: HTMLButtonElement, layer: string) => {
    const pane = button.closest(`[data-alpha-suite-layer="${layer}"]`);
    const before = readVoice();
    return pane && before === state && sameClip(before) && review.snapshot() === staged ? pane : undefined;
  };
  const showsTranscription = (pane: Element, issued: TranscriptionRequest) => {
    const after = readVoice();
    if (!pane.isConnected || issued.owner !== state.owner || issued.note !== state.note || !sameClip(after)
      || after.listen.ticket !== issued.ticket || after.asked !== issued.upTo || after.play !== state.play
      || after.added !== state.added || after.sharing || after.review.showing) return false;
    if (after.listen.status === "Loading") {
      return pane.querySelector('button[aria-label="Cancel transcription"]:not([disabled])') !== null;
    }
    const preview = review.match(after);
    const reviewButton = reviewButtonRef.current;
    return after.listen.status === "Loaded" && after.heard === issued.upTo && preview !== undefined && preview !== staged
      && reviewButton !== null && pane.contains(reviewButton) && !reviewButton.disabled;
  };
  const generate = (button: HTMLButtonElement, again: boolean) => {
    const pane = offersTranscription ? retainRecognitionPane(button, voiceNoteLayer) : undefined;
    const press: NonNullable<typeof transcriptionPressRef.current> = { button, before: state };
    transcriptionPressRef.current = press;
    const started = runtime.runPromise(generateTranscript(state, again));
    reportScreenPress(button, started.then((issued) => {
      if (issued !== undefined) press.issued = issued;
      return pane && issued ? () => showsTranscription(pane, issued) : false;
    }));
  };
  const bindStartTranscription = (button: HTMLButtonElement | null) => {
    if (!button || !offersTranscription) return;
    return suiteScreenDestination(button, () => {
      const pane = retainRecognitionPane(button, voiceNoteLayer);
      const previous = transcriptionPressRef.current;
      if (!pane) return undefined;
      return (anchor) => {
        const press = transcriptionPressRef.current;
        const issued = press?.issued;
        return anchor === pane && press !== previous && press?.before === state && press.button === button
          && issued !== undefined && showsTranscription(pane, issued);
      };
    }, state, "read", voiceNoteLayer);
  };
  const showsCancelled = (pane: Element, button: HTMLButtonElement) => {
    const after = readVoice();
    const retryButton = retryRef.current;
    const finished = naturallyFinished(after);
    return pane.isConnected && !button.isConnected && retryButton !== null && pane.contains(retryButton) && !retryButton.disabled
      && pane.getAttribute("data-alpha-suite-layer") === (finished ? voiceNoteLayer : transcriptReturnLayer)
      && sameClip(after) && after.listen.ticket === state.listen.ticket && after.listen.status === "Idle" && after.quiet
      && after.asked === state.asked && after.heard === state.heard && after.added === state.added
      && (after.play === state.play || finished) && after.review === state.review && review.snapshot() === staged
      && after.writing === state.writing && after.handoff === state.handoff && !after.sharing && !after.halting && !after.unconfirmed;
  };
  const cancelTranscription = (button: HTMLButtonElement) => {
    const pane = transcribing ? retainRecognitionPane(button, voiceTranscribingLayer) : undefined;
    const cancelled = voice.send(cancel, From.owner);
    reportScreenPress(button, cancelled.then((result) => pane && Exit.isSuccess(result) ? () => showsCancelled(pane, button) : false));
  };
  const bindCancelTranscription = (button: HTMLButtonElement | null) => {
    if (!button || !transcribing) return;
    return suiteScreenDestination(button, () => {
      const pane = retainRecognitionPane(button, voiceTranscribingLayer);
      return pane && ((anchor) => anchor === pane && showsCancelled(pane, button));
    }, state, undefined, transcriptPlaying ? voiceNoteLayer : undefined);
  };
  const transcriptPlaybackReady = () => !transcriptPlaying || runtime.runSync(device.playbackStarted(voicePlaybackRequest(state, state.play.ticket)));
  const samePending = (live: VoiceNoteState) => sameClip(live) && pending !== undefined && review.match(live) === pending
    && live.heard === state.heard && live.added === state.added && live.listen === state.listen && live.writing === state.writing
    && live.handoff === state.handoff && (live.play === state.play || naturallyFinished(live))
    && !live.sharing && !live.halting && !live.unconfirmed;
  const captureOpenTranscript = (button: HTMLButtonElement) => {
    if (!openReview || !transcriptReturnLayer) return undefined;
    const pane = button.closest(`[data-alpha-suite-layer="${transcriptReturnLayer}"]`);
    const before = readVoice();
    if (!pane || transcriptRef.current !== null || before !== state || !samePending(before)
      || before.review.showing || !transcriptPlaybackReady()) return undefined;
    return () => {
      const dialog = transcriptRef.current;
      const after = readVoice();
      const returnLayer = naturallyFinished(after) ? voiceNoteLayer : transcriptReturnLayer;
      return pane.isConnected && dialog?.getAttribute("data-state") === "open"
        && dialog.querySelector(`button[data-alpha-suite-control="${returnLayer}"]`) !== null
        && after.review.showing && after.review.revision === before.review.revision
        && after.review.shown === before.review.revision && samePending(after) ? dialog : undefined;
    };
  };
  const showTranscriptReview = (button: HTMLButtonElement) => {
    const shown = captureOpenTranscript(button);
    const opened = voice.send(showTranscript, From.owner);
    reportScreenPress(button, opened.then((result) => Exit.isSuccess(result) && shown
      ? () => shown()?.querySelector("[data-alpha-assistant-in-layer]") != null : false));
  };
  const bindTranscriptReview = (button: HTMLButtonElement | null) => {
    reviewButtonRef.current = button;
    if (!button || !openReview) return;
    const cleanup = suiteScreenDestination(button, () => {
      const shown = captureOpenTranscript(button);
      return shown && ((anchor) => anchor === shown());
    }, state);
    return () => {
      cleanup();
      if (reviewButtonRef.current === button) reviewButtonRef.current = null;
    };
  };
  const captureDismissTranscript = (button: HTMLButtonElement) => {
    if (!shownReview) return undefined;
    const dialog = transcriptRef.current;
    const trigger = moreRef.current;
    const pane = trigger?.closest("section");
    const before = readVoice();
    if (!dialog?.contains(button) || dialog.getAttribute("data-state") !== "open" || !pane || !trigger || before !== state
      || !before.review.showing || before.review.shown !== before.review.revision || !samePending(before) || !transcriptPlaybackReady()) return undefined;
    return () => {
      const after = readVoice();
      const opener = reviewButtonRef.current;
      return !dialog.isConnected && transcriptRef.current === null && pane.isConnected && moreRef.current === trigger && pane.contains(trigger)
        && opener !== null && pane.contains(opener) && !opener.disabled && samePending(after)
        && !after.review.showing && after.review.revision === before.review.revision ? pane : undefined;
    };
  };
  const dismissTranscriptReview = (button: HTMLButtonElement) => {
    const restored = captureDismissTranscript(button);
    const closed = voice.send(back, From.owner);
    reportScreenPress(button, closed.then((result) => Exit.isSuccess(result) && restored ? () => restored() !== undefined : false));
  };
  const bindDismissTranscript = (button: HTMLButtonElement | null) => {
    if (!button || !shownReview) return;
    return suiteScreenDestination(button, () => {
      const restored = captureDismissTranscript(button);
      return restored && ((anchor) => anchor === restored());
    }, state, undefined, transcriptPlaying ? voiceNoteLayer : undefined);
  };
  const captureCloseVoiceShare = (button: HTMLButtonElement) => {
    if (!shareReturnLayer) return undefined;
    const playing = shareReturnLayer === voicePlaybackLayer;
    const dialog = button.closest(`[role="dialog"][data-alpha-suite-layer="${shareLayer}"]`);
    const trigger = moreRef.current;
    const pane = trigger?.closest("section");
    const before = readVoice();
    if (!dialog || dialog.getAttribute("data-state") !== "open" || !pane || !trigger
      || trigger.getAttribute("aria-expanded") !== "false" || before !== state || !sameClip(before)) return undefined;
    return () => {
      const after = readVoice();
      const finished = playing && after.play.ticket === before.play.ticket && after.play.status === "Loaded";
      return !dialog.isConnected && pane.isConnected && moreRef.current === trigger && pane.contains(trigger)
        && pane.getAttribute("data-alpha-suite-layer") === (finished ? voiceNoteLayer : shareReturnLayer)
        && !trigger.disabled && trigger.getAttribute("aria-expanded") === "false"
        && sameClip(after) && !after.sharing && !after.halting && !after.unconfirmed && quietVoice(after)
        && (after.play === before.play || finished) ? pane : undefined;
    };
  };
  const bindCloseVoiceShare = (button: HTMLButtonElement | null) => {
    if (!button || !shareReturnLayer) return;
    return suiteScreenDestination(button, () => {
      const restored = captureCloseVoiceShare(button);
      return restored && ((anchor) => anchor === restored());
    }, state, undefined, shareReturnLayer === voicePlaybackLayer ? voiceNoteLayer : undefined);
  };
  const capturePlay = (button: HTMLButtonElement) => {
    if (!starting) return undefined;
    const pane = button.closest(`[data-alpha-suite-layer="${voiceNoteLayer}"]`);
    const before = readVoice();
    if (!pane || before !== state || !sameClip(before)) return undefined;
    const ticket = before.play.ticket + 1;
    const request = voicePlaybackRequest(before, ticket);
    return () => {
      const after = readVoice();
      return pane.isConnected && pane.getAttribute("data-alpha-suite-layer") === voicePlaybackLayer && pane.contains(button)
        && button.getAttribute("aria-label") === "Stop recording playback" && !button.disabled
        && sameClip(after) && after.play.ticket === ticket && after.play.status === "Loading" && after.from === 0
        && !after.halting && !after.unconfirmed && runtime.runSync(device.playbackStarted(request)) ? pane : undefined;
    };
  };
  const bindPlay = (button: HTMLButtonElement | null) => {
    if (!button || !starting) return;
    return suiteScreenDestination(button, () => {
      const shown = capturePlay(button);
      return shown && ((anchor) => anchor === shown());
    }, state, "read");
  };
  const captureStop = (button: HTMLButtonElement) => {
    if (!stopping) return undefined;
    const pane = button.closest(`[data-alpha-suite-layer="${voicePlaybackLayer}"]`);
    const before = readVoice();
    if (!pane || !sameClip(before) || before.play.ticket !== state.play.ticket || before.play.status !== "Loading" || before.halting
      || before.listen.status === "Loading" || before.writing.outcome === "Sent" || before.handoff.status === "Loading"
      || before.review.showing || before.sharing) return undefined;
    return () => {
      const after = readVoice();
      return pane.isConnected && pane.contains(button) && button.getAttribute("aria-label") === "Play recording" && !button.disabled
        && sameClip(after) && after.play.ticket === state.play.ticket && after.play.status === "Idle" && !after.halting && !after.unconfirmed
        ? pane : undefined;
    };
  };
  const bindStop = (button: HTMLButtonElement | null) => {
    if (!button || !stopping) return;
    return suiteScreenDestination(button, () => {
      const shown = captureStop(button);
      return shown && ((anchor) => anchor === shown());
    }, JSON.stringify([state.owner, state.note, state.opened, state.revision, state.play.ticket]), "read");
  };
  return { generate, bindStartTranscription, cancelTranscription, bindCancelTranscription, showTranscriptReview, bindTranscriptReview, dismissTranscriptReview, bindDismissTranscript, captureCloseVoiceShare, bindCloseVoiceShare, capturePlay, bindPlay, captureStop, bindStop };
}

function VoiceNote(props: NoteDetailProps) {
  const { runtime, collection } = props;
  const voice = useVoice(runtime);
  const bin = useTrash(runtime);
  const device = runtime.runSync(NoteDevice);
  const review = runtime.runSync(VoiceReview);
  const staged = useSyncExternalStore(review.subscribe, review.snapshot, review.snapshot);
  const moreRef = useRef<HTMLButtonElement>(null);
  const retryRef = useRef<HTMLButtonElement>(null);
  const transcriptionPressRef = useRef<{ button: HTMLButtonElement; before: VoiceNoteState; issued?: TranscriptionRequest }>(undefined);
  const transcriptRef = useRef<HTMLDivElement>(null);
  const reviewButtonRef = useRef<HTMLButtonElement>(null);
  const state = voice.state;
  const note = state?.showing ? collection.noteByNumber.get(state.note) : undefined;
  const audioId = note === undefined ? "" : audioIdOf(note);
  const noteId = note?.id;
  const localProbe = !native() && device.canTranscribe && state?.added === 0 && state.revision === collection.version;
  const browserReady = useTranscriptionReady(runtime, localProbe, audioId, noteId);
  if (!state?.showing) return null;
  const data = note?.format?.data;
  const saved = note === undefined ? undefined : savedVoice(note);
  const lines = saved?.lines.map((line) => ({ ...speaker(line.who), at: clock(line.at), text: line.text })) ?? [];
  const ms = saved?.durationMs;
  const length = ms === undefined ? "" : clock(ms / 1000);
  const play = { type: "play", from: 0 } as const;
  const stop = { type: "stopPlaying" } as const;
  const ask = { type: "askAlpha" } as const;
  const transcribe = { type: "transcribe" } as const;
  const retry = { type: "retryTranscription" } as const;
  const cancel = { type: "cancelTranscription" } as const;
  const showTranscript = { type: "showTranscript" } as const;
  const addTranscript = { type: "addTranscript" } as const;
  const back = { type: "back" } as const;
  const audio = audioId !== "";
  const recordingNumber = audio ? numberOf("recording", audioId) : 0;
  const current = state.revision === collection.version;
  const close = voice.can(back, "Owner") ? () => voice.send(back, From.owner).then(Exit.isSuccess) : undefined;
  const readVoice = () => runtime.runSync(Effect.flatMap(VoiceMachine, (current) => current.get()));
  const settledVoice = (live: VoiceNoteState) => live.listen.status !== "Loading" && live.writing.outcome !== "Sent"
    && live.handoff.status !== "Loading";
  const quietVoice = (live: VoiceNoteState) => settledVoice(live) && !live.review.showing;
  const ordinary = state.owner > 0 && note !== undefined && current && quietVoice(state);
  const quiet = ordinary && !state.sharing;
  const thin = close && quiet && state.play.status === "Idle"
    ? noteDetailScreen({ props, layer: voiceNoteLayer, state, close, read: readVoice })
    : undefined;
  const pending = current && state.heard > state.added && staged !== undefined
    && staged.owner === state.owner && staged.note === state.note && staged.revision === state.revision && staged.upTo === state.heard
    ? staged : undefined;
  const pinned = note?.format?.data.pinned === true;
  const pin = { type: "setPinned", pinned: !pinned } as const;
  const share = { type: "openShare" } as const;
  const closeShare = { type: "closeShare" } as const;
  const discardVoice: Trash.Event = { type: "discard", id: state.note, revision: state.revision, recording: recordingNumber, asked: 1, now: untimed, storage: true };
  const canDelete = current && note !== undefined && bin.can(discardVoice, "Owner");
  const chooseDestination = (destination: Destination) => {
    const event = { type: "shareText", destination } as const;
    if (current && voice.can(event, "Owner")) void voice.send(event, From.owner);
  };
  const canPin = current && note !== undefined && voice.can(pin, "Owner");
  const pinWrite = state.part === "Pin" || state.part === "Unpin";
  const applies = state.writtenNote === state.note && collection.owner !== "" && numberOf("owner", collection.owner) === state.owner;
  const canRecognize = device.canTranscribe && (native() || browserReady);
  const canTranscribe = canRecognize && audio && current && state.added === 0 && voice.can(transcribe, "Phone");
  const canRetry = canRecognize && audio && current && voice.can(retry, "Owner");
  const canUseTranscript = current && note !== undefined && lines.length > 0 && voice.can(ask, "Owner");
  const copy = canUseTranscript ? () => void runtime.runPromise(copyTranscript({
    owner: state.owner, number: state.note, opened: state.opened,
    record: { kind: "saved-note", id: note.id, revision: String(state.revision - 1) },
  })) : undefined;
  const player = device.canPlay && audio;
  const canPlay = player && current && voice.can(play, "Owner");
  const canStop = player && voice.can(stop, "Owner");
  const starting = props.captureNotesReturn !== undefined && quiet && canPlay;
  const stopping = props.captureNotesReturn !== undefined && quiet && canStop;
  const sameClip = (live: VoiceNoteState) => live.showing && live.owner === state.owner && live.note === state.note
    && live.opened === state.opened && live.revision === state.revision
    && runtime.runSync(NoteContent).snapshot().collection === collection;
  const transcriptReturnLayer = canStop ? voicePlaybackLayer
    : state.play.status === "Idle" || (state.play.status === "Loaded" && canPlay) ? voiceNoteLayer : undefined;
  const transcriptPlaying = transcriptReturnLayer === voicePlaybackLayer;
  const naturallyFinished = (live: VoiceNoteState) => transcriptPlaying && live.play.ticket === state.play.ticket && live.play.status === "Loaded";
  const canCancelTranscription = voice.can(cancel, "Owner");
  const transcribing = props.captureNotesReturn !== undefined && state.owner > 0 && note !== undefined && current
    && audio && canRecognize && canCancelTranscription && transcriptReturnLayer !== undefined && !state.review.showing
    && !state.sharing && !state.halting && !state.unconfirmed
    && state.writing.outcome !== "Sent" && state.handoff.status !== "Loading";
  const offersTranscription = props.captureNotesReturn !== undefined && quiet && audio && !state.halting && !state.unconfirmed
    && state.play.status === "Idle" && state.added === 0;
  const transcriptVisit = props.captureNotesReturn !== undefined && pending !== undefined && current && note !== undefined
    && state.owner > 0 && transcriptReturnLayer !== undefined && settledVoice(state) && !state.sharing && !state.halting && !state.unconfirmed;
  const canShowReview = pending !== undefined && voice.can(showTranscript, "Owner");
  const openReview = transcriptVisit && canShowReview;
  const shownReview = transcriptVisit && state.review.showing && state.review.shown === state.review.revision && voice.can(back, "Owner");
  const restingLayer = canPlay || (close && state.play.status === "Idle") ? voiceNoteLayer : undefined;
  const shareReturnLayer = props.captureNotesReturn !== undefined && ordinary && !state.unconfirmed && voice.can(closeShare, "Owner")
    ? (canStop ? voicePlaybackLayer : restingLayer) : undefined;
  const voiceScreen = () => createVoiceNoteBindings({
    runtime, state, voice, device, review, staged, pending,
    offersTranscription, transcribing, transcriptReturnLayer, transcriptPlaying, openReview, shownReview, shareReturnLayer, starting, stopping,
    readVoice, sameClip, naturallyFinished, quietVoice, cancel, showTranscript, back,
    moreRef, retryRef, transcriptionPressRef, transcriptRef, reviewButtonRef,
  });
  const toggle = voice.can(stop, "Owner") || canPlay ? (button: HTMLButtonElement) => {
    const stopNow = voice.can(stop, "Owner");
    const bindings = voiceScreen();
    const shown = stopNow ? bindings.captureStop(button) : bindings.capturePlay(button);
    if (!stopNow) review.seekTo(undefined);
    const accepted = voice.send(stopNow ? stop : play, From.owner);
    reportScreenPress(button, accepted.then(async (result) => {
      if (!Exit.isSuccess(result)) return false;
      if (!shown) return () => false;
      const confirmed = await runtime.runPromise(confirmedVoicePlayback(state, result.value.state.play.ticket, stopNow ? "Stop" : "Play"));
      return () => confirmed && shown() !== undefined;
    }));
  } : undefined;
  const segments = Array.isArray(data?.segments) ? data.segments : undefined;
  const seek = canPlay && segments !== undefined && segments.length > 0 && saved !== undefined ? (lineIndex: number) => {
    const line = saved.lines[lineIndex];
    const offsetMs = line === undefined ? 0 : Math.max(0, Math.round(line.at * 1000));
    const from = segmentIndexFor(segments, offsetMs, state.segments, state.heard);
    const event = { type: "play", from } as const;
    if (voice.can(event, "Owner")) {
      review.seekTo(offsetMs);
      void voice.send(event, From.owner);
    }
  } : undefined;
  return <VoiceNoteView
    className="relative inset-auto min-h-0 flex-1"
    title={note === undefined ? "Voice note" : titleOf(note)}
    meta={note === undefined ? "" : [dated(note, collection.readAt), length].filter(Boolean).join(" · ")}
    playback={player ? { time: length, playing: state.play.status === "Loading", toggle, seek,
      toggleProps: stopping || starting ? {
        ref: stopping ? (button) => voiceScreen().bindStop(button) : (button) => voiceScreen().bindPlay(button),
        "data-alpha-suite-control": stopping ? voiceNoteLayer : voicePlaybackLayer,
        "data-screen-press-receipt": "",
      } : undefined,
    } : undefined}
    summary={saved?.summary}
    actions={saved?.actions}
    lines={lines}
    menu={note !== undefined && <NoteMenu pinned={pinned} thinLayer={thin ? detailActionsLayer : undefined}
      triggerRef={thin ? (trigger) => thin.bindMore(trigger, moreRef) : moreRef}
      onTriggerPress={thin?.pressMore}
      onPin={canPin ? () => void voice.send(pin, From.owner) : undefined}
      onShare={current && voice.can(share, "Owner") ? () => void voice.send(share, From.owner) : undefined}
      onDelete={canDelete ? () => void runtime.runPromise(discardNote(state.note, state.revision, recordingNumber)) : undefined} />}
    onAskTranscript={canUseTranscript ? () => void voice.send(ask, From.owner) : undefined}
    onCopyTranscript={copy}
    {...thin?.frame}
    data-alpha-suite-layer={transcribing ? voiceTranscribingLayer : stopping ? voicePlaybackLayer : starting ? voiceNoteLayer : thin?.frame["data-alpha-suite-layer"]}
    onBack={thin?.onBack ?? close}
    feedback={<>
      <TransferNotice runtime={runtime} />
      {state.shareNotice === "Copied" && <Alert variant="info" className="mt-4">Copied</Alert>}
      {state.shareNotice === "ShareUnavailable" && <Alert variant="warn" className="mt-4">Sharing unavailable</Alert>}
      <NoteSharePanel open={state.sharing && current}
        close={() => { if (voice.can(closeShare, "Owner")) void voice.send(closeShare, From.owner); }}
        choose={chooseDestination} canSave={!native() || runtime.runSync(NoteDocuments).available}
        screenClose={shareReturnLayer ? {
          layer: shareLayer, returnLayer: shareReturnLayer, bind: (button) => voiceScreen().bindCloseVoiceShare(button),
          press: (button) => {
            const restored = voiceScreen().captureCloseVoiceShare(button);
            reportScreenPress(button, Promise.resolve(restored ? () => {
              const pane = restored();
              return pane !== undefined && seeScreen(button.ownerDocument)?.root?.contains(pane) === true;
            } : false));
          },
        } : undefined}
        restore={() => moreRef.current?.focus({ preventScroll: true })} />
      {canTranscribe && <Button ref={offersTranscription ? (button) => voiceScreen().bindStartTranscription(button) : undefined}
        data-alpha-suite-control={offersTranscription ? voiceTranscribingLayer : undefined}
        data-screen-press-receipt={offersTranscription ? "" : undefined} data-screen-observe-only={offersTranscription ? undefined : ""}
        className="mt-4" variant="secondary" onClick={(event) => voiceScreen().generate(event.currentTarget, false)}>Generate transcript</Button>}
      {state.listen.status === "Loading" && <div className="mt-4 flex items-center gap-2">
        <Spinner label={native() ? "Transcribing on this phone" : "Transcribing on this computer"} />
        <span className="text-sm text-muted-foreground">Transcribing…</span>
        {canCancelTranscription && <Button ref={transcribing ? (button) => voiceScreen().bindCancelTranscription(button) : undefined}
          data-alpha-suite-control={transcribing ? transcriptReturnLayer : undefined}
          data-screen-press-receipt={transcribing ? "" : undefined} data-screen-observe-only={transcribing ? undefined : ""}
          variant="ghost" size="sm" aria-label="Cancel transcription" onClick={(event) => voiceScreen().cancelTranscription(event.currentTarget)}>Cancel</Button>}
      </div>}
      {state.deaf && <Alert variant="warn" className="mt-4">Transcription failed</Alert>}
      {canRetry && <Button ref={(button) => {
        retryRef.current = button;
        const cleanup = offersTranscription ? voiceScreen().bindStartTranscription(button) : undefined;
        return () => {
          cleanup?.();
          if (retryRef.current === button) retryRef.current = null;
        };
      }} data-alpha-suite-control={offersTranscription ? voiceTranscribingLayer : undefined}
        data-screen-press-receipt={offersTranscription ? "" : undefined} data-screen-observe-only={offersTranscription ? undefined : ""}
        className="mt-4" variant="secondary" onClick={(event) => voiceScreen().generate(event.currentTarget, true)}>Try again</Button>}
      {canShowReview && <Button ref={(button) => voiceScreen().bindTranscriptReview(button)} data-alpha-suite-control={openReview ? voiceTranscriptLayer : undefined}
        data-screen-press-receipt={openReview ? "" : undefined} data-screen-observe-only={openReview ? undefined : ""}
        className="mt-4" variant="secondary" onClick={(event) => voiceScreen().showTranscriptReview(event.currentTarget)}>Review transcript</Button>}
      {applies && state.writing.outcome === "Refused" && <Alert variant="warn" className="mt-4">{pinWrite ? "Couldn't update pin" : "Couldn't add transcript"}</Alert>}
      {applies && state.writing.outcome === "Unknown" && <Alert variant="warn" className="mt-4">{pinWrite ? "Pin unconfirmed" : "Transcript unconfirmed"}</Alert>}
      {state.play.status === "Failed" && <Alert variant="warn" className="mt-4">Playback failed</Alert>}
      {state.unconfirmed && <Alert variant="warn" className="mt-4">Couldn't stop playback</Alert>}
      <Sheet open={pending !== undefined && state.review.showing} onOpenChange={(open) => { if (!open && state.review.showing && voice.can(back, "Owner")) void voice.send(back, From.owner); }}>
        <SheetContent
          ref={transcriptRef}
          withAskAlpha={shownReview}
          data-screen-withheld={shownReview ? undefined : ""}
          data-alpha-suite-layer={shownReview ? voiceTranscriptLayer : undefined}
          data-alpha-suite-describe={shownReview ? "" : undefined}
          title="Review transcript"
          description={<span data-screen-withheld="">Check the generated transcript before adding it to this note.</span>}
          actions={<>
            {voice.can(back, "Owner") && <Button ref={shownReview ? (button) => voiceScreen().bindDismissTranscript(button) : undefined}
              data-alpha-suite-control={shownReview ? transcriptReturnLayer : undefined} variant="secondary" size="lg"
              data-screen-press-receipt={shownReview ? "" : undefined}
              onClick={(event) => voiceScreen().dismissTranscriptReview(event.currentTarget)}>Cancel</Button>}
            {voice.can(addTranscript, "Owner") && <Button data-screen-withheld="" size="lg" onClick={() => void voice.send(addTranscript, From.owner)}>Add to note</Button>}
          </>}
        >
          <div data-screen-withheld="" className="space-y-2 text-base leading-relaxed whitespace-pre-wrap text-foreground">
            {pending?.lines.map((line) => <p key={`${line.at}:${line.t}`}>{line.t}</p>)}
          </div>
        </SheetContent>
      </Sheet>
    </>}
  />;
}

// spec/app/notes/editor.md, "Story: Write a note"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
const newTextNote = (state: Notes.Notes, covered: boolean) =>
  ({ type: "newNote", kind: "Text", available: Notes.readyForNew(state), covered, folder: state.filter } as const);

function openNewNote(button: HTMLButtonElement, { runtime, state, owner, covered }: {
  readonly runtime: Runtime;
  readonly state: Notes.Notes;
  readonly owner: string;
  readonly covered: boolean;
}) {
  const content = runtime.runSync(NoteContent);
  const opened = runtime.runPromise(runtime.runSync(NoteEditor).newNote(newTextNote(state, covered), owner));
  reportScreenPress(button, opened.then((creation) => {
    if (creation === undefined) return false;
    return { destination: "same-view" as const, confirmed: () => {
      const latest = content.snapshot();
      return latest.collection.owner === owner && latest.draft?.creation === creation
        && seeScreen(button.ownerDocument)?.controls.some(({ control, element, near }) => near && control.role === "field"
          && control.label === "Title" && !control.disabled && element instanceof HTMLInputElement
          && element.value === "" && element.closest('[data-alpha-subview="notes-editor"]') !== null) === true;
    } };
  }));
}

/**
 * The rows of the list, drawn again only when the list, the notes or the waiting draft change, never as the open
 * note is typed. A draft waiting above the list binds the search to that editor visit and keeps its note out of the rows.
 */
const ListedNotes = memo(function ListedNotes({ runtime, visit, covered, available, canNewNote, canStartRecord, refreshingEmpty, selecting, exposeClear, onQueryChange, onToggleLayout }: {
  readonly runtime: Runtime;
  readonly visit: NoteListVisit;
  readonly covered: boolean;
  readonly available: boolean;
  readonly canNewNote: boolean;
  readonly canStartRecord: boolean;
  readonly refreshingEmpty: boolean;
  readonly selecting: boolean;
  readonly exposeClear: boolean;
  readonly onQueryChange: (value: string) => void;
  readonly onToggleLayout: () => void;
}) {
  const standalone = use(StandaloneView) === "Notes";
  const preparedRef = useRef(new WeakMap<HTMLButtonElement, () => void>());
  const list = useNotes(runtime);
  const state = list.state;
  const { collection, searchQuery, layout, rows: visible, waitingDraft } = visit;
  if (state === undefined) return null;
  const listEvent = (event: Notes.Event) => void list.send(event, From.owner);
  const can = (event: Notes.Event) => list.can(event, "Owner");
  const searching = searchQuery.trim() !== "";
  const clear = { type: "clearFilter" } as const;
  const canClear = can(clear);
  const searchableList = exposeClear && !selecting && !Notes.writing(state) && !state.review.showing;
  const ordinaryList = searchableList && !covered;
  const offersClear = ordinaryList && available && canClear;
  const bindClear = (button: HTMLButtonElement | null) => {
    if (!button) return;
    return suiteScreenDestination(button, () => {
      const shelf = button.closest('[data-alpha-subview="notes-list"][data-alpha-suite-layer="notes-list"]');
      if (!shelf) return undefined;
      const read = () => runtime.runSync(Effect.flatMap(NotesMachine, (machine) => machine.get()));
      const ready = (current: Notes.Notes) => Notes.readyForNew(current) && current.owner === state.owner && current.shelf === state.shelf
        && current.read.ticket === state.read.ticket && !Notes.writing(current) && !current.review.showing;
      const draws = (current: Notes.Notes) => {
        const ordered = visibleNoteRows(current, visit);
        const nodes = shelf.querySelectorAll<HTMLButtonElement>("button[data-alpha-notes-row]");
        return shelf.getAttribute("data-alpha-suite-ready") === `${current.owner}:${current.filter}:${current.shelf}`
          && nodes.length === ordered.length && Array.from(nodes).every((row, index) => noteRowNumbers.get(row) === ordered[index]?.id);
      };
      const before = read();
      if (!ready(before) || before.filter !== state.filter || !Notes.canClearFilter(before) || !draws(before)) return undefined;
      const expected = Notes.clearFilter(before);
      return (anchor) => {
        const after = read();
        return anchor === shelf && !button.isConnected && ready(after) && after.filter === expected.filter
          && after.rows === before.rows && draws(after);
      };
    }, visit);
  };
  const first = visible[0];
  const canOpen = first !== undefined && can({ type: "openRow", id: first.id, covered });
  const sameOwner = collection.owner !== "" && numberOf("owner", collection.owner) === state.owner;
  const unavailable = state.read.status === "Failed" || collection.ownerUnavailable;
  const offersRetry = ordinaryList && state.read.status === "Failed" && !collection.ownerUnavailable
    && can({ type: "refresh" }) && runtime.runSync(NoteContent).boundTo(state.owner);
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  const captureRetry = (button: HTMLButtonElement) => {
    const pane = button.closest('[data-alpha-subview="notes-list"]');
    const rows = button.closest(`[data-alpha-suite-layer="${unavailableLayer}"]`);
    if (!offersRetry || !pane || !rows) return undefined;
    const content = runtime.runSync(NoteContent);
    const machine = runtime.runSync(NotesMachine);
    const current = (now: Notes.Notes) => now.owner === state.owner && now.read.status === "Failed"
      && now.read.ticket === state.read.ticket && now.version === state.version && now.shelf === state.shelf
      && now.selection === "NoSelection" && !Notes.writing(now) && !now.review.showing
      && content.snapshot().collection === collection && content.boundTo(now.owner) && rows.contains(button) && pane.contains(rows)
      && rows.getAttribute("data-alpha-suite-layer") === unavailableLayer && button.isConnected && !isScreenTargetProtected(button);
    if (!current(runtime.runSync(machine.get()))) return undefined;
    let ticket: number | undefined;
    const send = async () => {
      const read = await runtime.runPromise(retryList(current));
      if (!read || read.owner !== state.owner || read.ticket !== state.read.ticket + 1) return false;
      ticket = read.ticket;
      return true;
    };
    const arrived = (anchor: Element) => {
      if (ticket === undefined || pane !== anchor || !pane.contains(rows) || button.isConnected || !rows.checkVisibility()
        || rows.getAttribute("data-alpha-notes-read") !== String(ticket)) return false;
      const now = runtime.runSync(machine.get());
      const loaded = content.snapshot().collection;
      return now.owner === state.owner && now.read.ticket === ticket && now.read.status === "Loaded"
        && loaded.owner !== "" && numberOf("owner", loaded.owner) === now.owner
        && loaded.version === now.version && loaded.shelf === now.shelf;
    };
    return { send, arrived };
  };
  const bindRetry = (button: HTMLButtonElement | null) => {
    if (!button) return;
    if (!standalone) return bindScreenControlVisit(button, state);
    const prepared = preparedRef.current;
    const release = suiteScreenDestination(button, () => {
      const attempt = captureRetry(button);
      if (!attempt) return undefined;
      prepared.set(button, () => void attempt.send());
      return attempt.arrived;
    }, state, "read");
    return () => { prepared.delete(button); release(); };
  };
  const reconnect: NonNullable<ComponentProps<typeof NoteRows>["onRetry"]> = ({ currentTarget: button, isTrusted }) => {
    const prepared = preparedRef.current.get(button);
    preparedRef.current.delete(button);
    if (prepared && !isTrusted) return prepared();
    if (claimScreenPress(button, async () => {
      const attempt = captureRetry(button);
      return !!attempt && await attempt.send() && {
        destination: "same-view" as const,
        confirmed: () => showsNotesLayer(button, "notes-list", attempt.arrived),
      };
    })) return;
    void runtime.runPromise(enter());
  };
  const settled = standalone && searchableList && available
    && (!covered || (waitingDraft?.owner === state.owner && !waitingDraft.dropping && waitingDraft.draft.sync !== "Saving"))
    && state.version === collection.version && state.shelf === collection.shelf && sameOwner && !unavailable && state.read.status === "Loaded";
  const content = runtime.runSync(NoteContent);
  const search = settled && content.boundTo(state.owner) ? suiteListSearch({
    layer: "notes-list", visit, query: searchQuery, change: onQueryChange,
    current: () => runtime.runSync(Effect.flatMap(NotesMachine, (machine) => machine.get())) === state
      && (!waitingDraft || runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get())) === waitingDraft)
      && content.boundTo(state.owner) && content.snapshot().collection === collection,
  }) : undefined;
  const offerListActions = ordinaryList && search !== undefined;
  const offerRows = offerListActions && canOpen;
  const row = (entry: Notes.Row, index: number) => {
    const note = collection.noteByNumber.get(entry.id);
    if (note === undefined) return null;
    const open = { type: "openRow", id: entry.id, covered } as const;
    const toggle = { type: "toggleSelection", id: entry.id } as const;
    const layer = offerRows ? savedNoteDestination(entry, collection) : undefined;
    const bind = (button: HTMLButtonElement | null) => {
      if (!button) return;
      noteRowNumbers.set(button, entry.id);
      if (layer === undefined) return;
      const pending = preparedRef.current;
      const release = bindSavedNoteRow({ runtime, state, entry, index, button, visit, prepare: (send) => pending.set(button, send) });
      return () => { pending.delete(button); release(); };
    };
    const openNote = (button: HTMLButtonElement) => {
      const send = preparedRef.current.get(button);
      preparedRef.current.delete(button);
      if (send) send();
      else listEvent(open);
    };
    return <NoteRow key={entry.id} data-alpha-notes-row="" data-consequence="none" ref={bind}
      data-alpha-suite-row={offerRows ? "" : undefined} data-alpha-suite-control={layer}
      data-screen-label={layer ? `Open note in position ${index + 1}` : undefined}
      data-screen-fully-visible={layer ? "" : undefined}
      variant={layout === "grid" ? "card" : "row"}
      className={layout === "grid" ? undefined : "[contain-intrinsic-size:auto_4rem] [content-visibility:auto]"} title={titleOf(note)}
      aria-label={`${selecting ? "Select" : "Open"} ${titleOf(note)}`}
      aria-pressed={selecting ? state.selected.includes(entry.id) : undefined}
      date={dated(note, collection.readAt)} preview={preview(note)} voice={entry.kind === "Voice"}
      disabled={selecting && !can(toggle)}
      onClick={selecting ? () => listEvent(toggle) : canOpen ? (event) => openNote(event.currentTarget) : undefined} />;
  };
  const pinned = visible.filter((item) => item.pinned);
  const others = visible.filter((item) => !item.pinned);
  const emptyActions = searching ? (
    <Button data-alpha-notes-search="" {...search?.clear} variant="secondary" onClick={() => onQueryChange("")}>Clear search</Button>
  ) : !selecting && state.filter === 0 && (canNewNote || canStartRecord || refreshingEmpty) ? (
    <div key={`${state.owner}/${state.version}/${state.shelf}`} data-alpha-notes-empty-actions="" className="flex flex-wrap items-center justify-center gap-2.5">
      {(canNewNote || refreshingEmpty) && (
        <Button disabled={!canNewNote} data-alpha-suite-control={canNewNote ? "notes-editor" : undefined}
          data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed"
          data-screen-press-receipt="" onClick={canNewNote ? (event) => openNewNote(event.currentTarget, { runtime, state, owner: collection.owner, covered }) : undefined}>
          <Plus aria-hidden className="size-5" />New note
        </Button>
      )}
      {(canStartRecord || (refreshingEmpty && runtime.runSync(NoteDevice).available)) && (
        <Button variant="secondary" disabled={refreshingEmpty} onClick={refreshingEmpty ? undefined : () => void runtime.runPromise(record)}>
          <Mic aria-hidden className="size-5" />Record voice
        </Button>
      )}
    </div>
  ) : undefined;
  return <NoteRows data-screen-withheld={selecting ? "" : undefined} screenScrollport={standalone}
    data-alpha-suite-layer={unavailable && exposeClear && !selecting ? unavailableLayer : undefined}
    data-alpha-suite-describe={unavailable ? "notice" : undefined}
    data-alpha-notes-read={ordinaryList && sameOwner && !unavailable && state.read.status === "Loaded" ? state.read.ticket : undefined}
    state={unavailable ? "unavailable"
      : sameOwner && (state.read.status === "Loaded" || state.rows.length > 0 || refreshingEmpty) ? "listed" : "loading"}
    message="Notes unavailable"
    layout={layout}
    emptyTitle={searching ? "No matching notes" : undefined}
    toolbar={!selecting && !unavailable && (state.rows.length > 0 || searchQuery !== "")
      ? <NotesSearchToolbar query={searchQuery} onQueryChange={onQueryChange} layout={layout} onToggleLayout={onToggleLayout}
          search={search} offerLayout={offerListActions} />
      : undefined}
    pinned={pinned.map(row)}
    others={others.map((item, index) => row(item, pinned.length + index))}
    filter={sameOwner ? state.folders.find((item) => item.id === state.filter)?.name : undefined}
    onClearFilter={canClear ? () => listEvent(clear) : undefined}
    clearFilterButtonProps={offersClear ? { ref: bindClear, "data-alpha-suite-control": "notes-list", "data-consequence": "none" } : undefined}
    retryButtonProps={offersRetry ? { ref: bindRetry, "data-alpha-suite-control": "notes-list", "data-screen-press-receipt": "", "data-consequence": "none" } : undefined}
    onRetry={reconnect}
    emptyActions={emptyActions}
  />;
});

function renameSourceOf(draft: RenameFolder) {
  return `${draft.owner}/${draft.shelf}/${draft.ticket}/${draft.folder.id}`;
}

function bindNotesRename({ item, listRef, optionsRef, formRef, read, rename }: {
  readonly item: HTMLDivElement | null;
  readonly listRef: RefObject<HTMLElement | null>;
  readonly optionsRef: RefObject<HTMLButtonElement | null>;
  readonly formRef: RefObject<HTMLFormElement | null>;
  readonly read: () => Notes.Notes;
  readonly rename: RenameFolder | undefined;
}) {
  if (!item || !rename) return;
  return suiteScreenDestination(item, () => {
    const listElement = listRef.current;
    const menu = item.closest('[role="menu"]');
    const options = optionsRef.current;
    if (!listElement || !menu?.isConnected || !options || !listElement.contains(options)
      || options.getAttribute("aria-expanded") !== "true" || formRef.current !== null || !sameRenameFolder(read(), rename)) return undefined;
    return (anchor) => listRef.current === listElement && listElement.contains(anchor) && anchor === formRef.current
      && !menu.isConnected && optionsRef.current === options && sameRenameFolder(read(), rename)
      && anchor.querySelector("input")?.value === rename.folder.name;
  }, renameSourceOf(rename));
}

function bindNotesRenameName({ input, formRef, read, renameDraft, editFolderName }: {
  readonly input: HTMLInputElement | null;
  readonly formRef: RefObject<HTMLFormElement | null>;
  readonly read: () => Notes.Notes;
  readonly renameDraft: RenameFolder | undefined;
  readonly editFolderName: (value: string) => void;
}) {
  if (!input || !renameDraft) return;
  return bindScreenFill(input, (value) => {
    const mounted = formRef.current;
    if (!mounted?.contains(input) || value.length > input.maxLength || !sameRenameFolder(read(), renameDraft)) return undefined;
    return {
      apply: () => editFolderName(value),
      confirmed: () => formRef.current === mounted && mounted.contains(input) && input.value === value && sameRenameFolder(read(), renameDraft),
    };
  });
}

function bindNotesRenameCancel({ button, listRef, optionsRef, formRef, read, renameDraft, renameRevision }: {
  readonly button: HTMLButtonElement | null;
  readonly listRef: RefObject<HTMLElement | null>;
  readonly optionsRef: RefObject<HTMLButtonElement | null>;
  readonly formRef: RefObject<HTMLFormElement | null>;
  readonly read: () => Notes.Notes;
  readonly renameDraft: RenameFolder | undefined;
  readonly renameRevision: number;
}) {
  if (!button || !renameDraft) return;
  return suiteScreenDestination(button, () => {
    const listElement = listRef.current;
    const mounted = formRef.current;
    const options = optionsRef.current;
    if (!listElement || !mounted?.contains(button) || !listElement.contains(mounted) || !options
      || !sameRenameFolder(read(), renameDraft)) return undefined;
    return (anchor) => anchor === listElement && listRef.current === listElement && !mounted.isConnected
      && optionsRef.current === options && listElement.contains(options) && sameRenameFolder(read(), renameDraft);
  }, `${renameSourceOf(renameDraft)}/${renameRevision}`);
}

type PendingTrashCapture = {
  readonly attempt: { request?: Parameters<typeof trashReadLoaded>[0] };
  readonly owner: number;
  readonly source: number;
  readonly confirmed: (anchor: Element) => boolean;
};

type PendingPreviousCapture = {
  readonly attempt: { request?: Parameters<typeof savedImportReadLoaded>[0] };
  readonly owner: number;
  readonly source: number;
  readonly confirmed: (anchor: Element) => boolean;
};

function createNotesListScreenBindings({
  runtime, state, list, bin, previous, read, captureNotesReturn, selectionVisit, selectionLayer, closeSelection,
  startSelection, openTrash, showPrevious,
  listRef, optionsRef, formRef, proposedTrashRef, proposedPreviousRef,
}: {
  readonly runtime: Runtime;
  readonly state: Notes.Notes;
  readonly list: ReturnType<typeof useNotes>;
  readonly bin: ReturnType<typeof useTrash>;
  readonly previous: ReturnType<typeof usePrevious>;
  readonly read: () => Notes.Notes;
  readonly captureNotesReturn: CaptureNotesReturn;
  readonly selectionVisit: NoteListVisit | undefined;
  readonly selectionLayer: string | undefined;
  readonly closeSelection: () => Promise<Exit.Exit<unknown, unknown>>;
  readonly startSelection: { readonly type: "beginSelection"; readonly covered: boolean };
  readonly openTrash: { readonly type: "show"; readonly covered: boolean };
  readonly showPrevious: { readonly type: "show"; readonly covered: boolean };
  readonly listRef: RefObject<HTMLElement | null>;
  readonly optionsRef: RefObject<HTMLButtonElement | null>;
  readonly formRef: RefObject<HTMLFormElement | null>;
  readonly proposedTrashRef: RefObject<PendingTrashCapture | undefined>;
  readonly proposedPreviousRef: RefObject<PendingPreviousCapture | undefined>;
}) {
  const captureNotesMenuRead = (item: HTMLDivElement) => {
    const shelf = listRef.current;
    const trigger = optionsRef.current;
    const menu = item.closest('[data-alpha-suite-layer="notes-options"]:is([role="menu"],[data-alpha-menu-dialog])');
    const current = read();
    const { owner } = current;
    const held = captureNotesReturn(owner);
    const draft = runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get()));
    if (!shelf?.isConnected || !trigger || !shelf.contains(trigger) || !menu?.isConnected || !menu.id
      || trigger.getAttribute("aria-controls") !== menu.id || trigger.getAttribute("aria-expanded") !== "true"
      || owner !== state.owner || current.shelf !== state.shelf || current.filter !== state.filter
      || current.read.ticket !== state.read.ticket || current.read.status !== state.read.status
      || !held || Editor.waiting(draft)) return undefined;
    return { owner, returned: () => !menu.isConnected && held(shelf) };
  };
  const openReadSource = `${state.owner}/${state.shelf}/${state.filter}/${state.read.ticket}`;
  const openMenuRead = <Request extends { readonly owner: number; readonly ticket: number }, Out>(
    event: Event,
    proposed: RefObject<{ attempt: { request?: Request }; owner: number; source: number; confirmed: (anchor: Element) => boolean } | undefined>,
    capture: (item: HTMLDivElement) => { attempt: { request?: Request }; owner: number; source: number; confirmed: (anchor: Element) => boolean } | undefined,
    send: () => Promise<Exit.Exit<{ readonly out: readonly Out[] }, unknown>>,
    matchRequest: (out: Out | undefined) => Request | undefined,
    waitLoaded: (request: Request) => Promise<boolean>,
    layer: "notes-trash" | "notes-previous-list",
  ) => {
    const item = event.target;
    const captured = proposed.current ?? (item instanceof HTMLDivElement ? capture(item) : undefined);
    proposed.current = undefined;
    const opened = send();
    if (!(item instanceof HTMLDivElement)) return;
    reportScreenPress(item, opened.then(async (result) => {
      if (!Exit.isSuccess(result)) return false;
      const request = matchRequest(result.value.out[0]);
      if (!captured || !request || request.owner !== captured.owner || request.ticket !== captured.source + 1) return () => false;
      captured.attempt.request = request;
      const loaded = await waitLoaded(request);
      return () => loaded && showsNotesLayer(item, layer, captured.confirmed);
    }));
  };
  const captureSelection = (element: HTMLElement, move: "select" | "done") => {
    if (selectionVisit === undefined) return undefined;
    const opens = move === "select";
    const shelf = listRef.current;
    const origin = opens && element instanceof HTMLDivElement ? captureNotesMenuRead(element) : undefined;
    const sameShelf = captureNotesReturn(state.owner);
    const before = read();
    if (!shelf || !sameShelf || before.shelf !== state.shelf || before.filter !== state.filter || before.read.ticket !== state.read.ticket
      || before.read.status !== "Loaded" || !before.storage || before.review.showing || Notes.writing(before)
      || formRef.current !== null || shelf.getAttribute("data-alpha-suite-layer") !== (opens ? "notes-list" : selectionLayer)) return undefined;
    if (opens ? !origin || !Notes.canBeginSelection(before, false, "Owner")
      : !shelf.contains(element) || before.selection !== "Picking" || !Notes.canBack(before)
        || before.selected.length !== state.selected.length || before.selected.some((id, index) => id !== state.selected[index])) return undefined;
    const visibleRows = () => Array.from(shelf.querySelectorAll<HTMLButtonElement>("button[data-alpha-notes-row]"));
    const rows = visibleRows();
    const content = runtime.runSync(NoteContent);
    if (content.snapshot().collection !== selectionVisit.collection || !content.boundTo(before.owner)) return undefined;
    const ordered = visibleNoteRows(before, selectionVisit);
    const sameRows = (picked?: ReadonlySet<number>) => {
      const current = visibleRows();
      return current.length === rows.length && rows.every((row, index) => {
        const number = ordered[index]?.id;
        return number !== undefined && row === current[index]
          && row.getAttribute("aria-pressed") === (picked ? String(picked.has(number)) : null);
      });
    };
    if ((opens && rows.length === 0) || rows.length !== ordered.length || !rows.every((row, index) => noteRowNumbers.get(row) === ordered[index]?.id)
      || !sameRows(opens ? undefined : new Set(before.selected))) return undefined;
    return (anchor: Element) => {
      const after = read();
      return sameShelf(anchor) && content.snapshot().collection === selectionVisit.collection && content.boundTo(after.owner)
        && !element.isConnected && after.selected.length === 0
        && after.selection === (opens ? "Picking" : "NoSelection") && sameRows(opens ? new Set(after.selected) : undefined)
        && (opens ? origin?.returned() === true && shelf.querySelector('button[data-alpha-suite-control="notes-list"]') !== null
          : optionsRef.current !== null && shelf.contains(optionsRef.current));
    };
  };
  const bindSelection = (element: HTMLElement | null, move: "select" | "done") => {
    if (!element) return;
    const releaseVisit = move === "done" && element instanceof HTMLButtonElement
      ? bindScreenControlVisit(element, selectionLayer === undefined ? false : state) : undefined;
    const releaseThin = selectionVisit === undefined ? undefined
      : suiteScreenDestination(element, () => captureSelection(element, move), selectionVisit);
    return () => { releaseVisit?.(); releaseThin?.(); };
  };
  const beginSelection = (event: Event) => {
    const item = event.target;
    const shown = item instanceof HTMLDivElement ? captureSelection(item, "select") : undefined;
    const sent = list.send(startSelection, From.owner);
    if (!(item instanceof HTMLDivElement)) return;
    reportScreenPress(item, sent.then((result) => Exit.isSuccess(result)
      ? () => shown !== undefined && showsNotesLayer(item, emptySelectionLayer, shown) : false));
  };
  const finishSelection = (button: HTMLButtonElement) => {
    const shown = captureSelection(button, "done");
    reportScreenPress(button, closeSelection().then((result) => Exit.isSuccess(result)
      ? () => shown !== undefined && showsNotesLayer(button, "notes-list", shown) : false));
  };
  const captureTrash = (item: HTMLDivElement): PendingTrashCapture | undefined => {
    const origin = captureNotesMenuRead(item);
    const trashNow = () => runtime.runSync(Effect.flatMap(TrashMachine, (machine) => machine.get()));
    const before = trashNow();
    if (!origin || before.owner !== origin.owner || !Trash.canShow(before, false, "Owner")) return undefined;
    const attempt: { request?: Parameters<typeof trashReadLoaded>[0] } = {};
    return { attempt, owner: origin.owner, source: before.read.ticket, confirmed: (anchor: Element) => {
      const request = attempt.request;
      const after = trashNow();
      return request !== undefined && origin.returned() && anchor.matches('[data-alpha-suite-layer="notes-trash"]')
        && anchor.getAttribute("data-alpha-trash-read") === String(request.ticket)
        && after.owner === origin.owner && after.showing && after.read.ticket === request.ticket
        && after.read.status === "Loaded" && after.opened === 0 && Trash.ready(after);
    } };
  };
  const bindTrash = (item: HTMLDivElement | null) => {
    if (item === null) return;
    return suiteScreenDestination(item, () => {
      proposedTrashRef.current = captureTrash(item);
      return proposedTrashRef.current?.confirmed;
    }, openReadSource, "read");
  };
  const showTrash = (event: Event) => openMenuRead(
    event,
    proposedTrashRef,
    captureTrash,
    () => bin.send(openTrash, From.owner),
    (out) => (out?.tag === "Lists" ? out : undefined),
    (request) => runtime.runPromise(trashReadLoaded(request)),
    "notes-trash",
  );
  const capturePrevious = (item: HTMLDivElement): PendingPreviousCapture | undefined => {
    const origin = captureNotesMenuRead(item);
    const previousNow = () => runtime.runSync(Effect.flatMap(PreviousMachine, (machine) => machine.get()));
    const before = previousNow();
    if (!origin || before.owner !== origin.owner || !canReadPrevious(before, false, "Owner")) return undefined;
    const attempt: { request?: Parameters<typeof savedImportReadLoaded>[0] } = {};
    return { attempt, owner: origin.owner, source: before.read.ticket, confirmed: (anchor: Element) => {
      const request = attempt.request;
      const after = previousNow();
      return request !== undefined && origin.returned() && anchor.matches('[data-alpha-suite-layer="notes-previous-list"]')
        && anchor.getAttribute("data-alpha-previous-read") === String(request.ticket)
        && after.owner === origin.owner && after.asked === origin.owner && after.showing && after.selected === 0
        && after.read.ticket === request.ticket && after.read.status === "Loaded";
    } };
  };
  const bindPrevious = (item: HTMLDivElement | null) => {
    if (item === null) return;
    return suiteScreenDestination(item, () => {
      proposedPreviousRef.current = capturePrevious(item);
      return proposedPreviousRef.current?.confirmed;
    }, openReadSource, "read");
  };
  const openPrevious = (event: Event) => openMenuRead(
    event,
    proposedPreviousRef,
    capturePrevious,
    () => previous.send(showPrevious, From.owner),
    (out) => (out?.tag === "ListsSavedNotes" ? out : undefined),
    (request) => runtime.runPromise(savedImportReadLoaded(request)),
    "notes-previous-list",
  );
  return { bindSelection, beginSelection, finishSelection, bindTrash, showTrash, bindPrevious, openPrevious };
}

const NOTES_LAYOUT_KEY = "alpha.notes.layout";

function readNotesLayout(): "list" | "grid" {
  try {
    return typeof localStorage !== "undefined" && localStorage.getItem(NOTES_LAYOUT_KEY) === "grid" ? "grid" : "list";
  } catch {
    return "list";
  }
}

function writeNotesLayout(next: "list" | "grid"): void {
  try {
    if (typeof localStorage !== "undefined") localStorage.setItem(NOTES_LAYOUT_KEY, next);
  } catch {
    return;
  }
}

function NotesSearchToolbar({ query, onQueryChange, layout, onToggleLayout, search, offerLayout }: {
  readonly search: ReturnType<typeof suiteListSearch> | undefined;
  readonly offerLayout: boolean;
  readonly query: string;
  readonly onQueryChange: (value: string) => void;
  readonly layout: "list" | "grid";
  readonly onToggleLayout: () => void;
}) {
  return (
    <div data-alpha-notes-search="" className="mb-2 flex items-center gap-2">
      <SearchField
        {...search?.field}
        clearButtonProps={search?.clear}
        aria-label="Search notes"
        placeholder="Search notes..."
        clearLabel="Clear search"
        value={query}
        onValueChange={onQueryChange}
        className="min-w-0 flex-1"
      />
      <Button
        type="button"
        size="icon"
        variant="secondary"
        aria-label={layout === "grid" ? "Switch to list view" : "Switch to grid view"}
        aria-pressed={layout === "grid"}
        data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed"
        data-alpha-suite-control={offerLayout ? "" : undefined}
        data-screen-fully-visible={offerLayout ? "" : undefined}
        onClick={onToggleLayout}
      >
        {layout === "grid" ? <List aria-hidden className="size-5" /> : <LayoutGrid aria-hidden className="size-5" />}
      </Button>
    </div>
  );
}

function WaitingNote({ runtime, editor, writing, transfer, listReady, captureNotesReturn }: {
  readonly runtime: Runtime;
  readonly editor: ReturnType<typeof useEditor>;
  readonly writing: Editor.Editor;
  readonly transfer: ReturnType<typeof useTransfer>;
  readonly listReady: boolean;
  readonly captureNotesReturn: CaptureNotesReturn;
}) {
  const content = runtime.runSync(NoteContent);
  const waitingTitle = useDraft(content, titleOfDraft);
  const hasDocuments = runtime.runSync(NoteDocuments).available;
  const writer = runtime.runSync(NoteEditor);
  const rescueDraft = { type: "rescueDraft", note: writing.note, unreadable: writing.unreadable } as const;
  const reopen = { type: "reopenDraft", covered: false } as const;
  // spec/app/notes/editor.md, "A draft that could not be read back is saved out as a file through import and export, and dropped only after that or when the owner confirms losing it"
  const cancelDrop = { type: "cancelDrop" } as const;
  const canKeep = writing.dropping && editor.can(cancelDrop, "Owner");
  const offerKeep = canKeep && listReady && content.boundTo(writing.owner);
  const captureKeep = (button: HTMLButtonElement) => {
    if (!offerKeep || !button.isConnected) return undefined;
    const readDraft = () => runtime.runSync(Effect.flatMap(EditorMachine, (machine) => machine.get()));
    const returned = captureNotesReturn(writing.owner, "Loaded");
    if (!returned || readDraft() !== writing || !content.boundTo(writing.owner)) return undefined;
    return (anchor: Element) => {
      const after = readDraft();
      return returned(anchor) && !button.isConnected && after.unreadable && !after.dropping && after.owner === writing.owner
        && after.note === writing.note && after.ticket === writing.ticket && after.draft === writing.draft && content.boundTo(after.owner);
    };
  };
  const keepDraft = (button: HTMLButtonElement) => {
    const returned = captureKeep(button);
    const kept = runtime.runPromiseExit(writer.cancelDrop(writing));
    reportScreenPress(button, kept.then((result) => Exit.isSuccess(result) && result.value && returned ? () => showsNotesLayer(button, "notes-list", returned) : false));
  };
  return <div className="mb-2 flex flex-wrap items-center gap-2 rounded-md bg-muted p-2"
    data-alpha-notes-recovery={writing.dropping ? "" : undefined}
    data-alpha-suite-layer={offerKeep ? "notes-draft-discard-review" : undefined} data-alpha-suite-describe={offerKeep ? "notice" : undefined}>
    <span className="mr-auto text-sm">{writing.unreadable ? "Draft unreadable" : `Unsaved ${waitingTitle?.trim() || "note"}`}</span>
    {writing.unreadable && hasDocuments && transfer.can(rescueDraft, "Owner") && <Button size="sm" data-screen-withheld="" onClick={() => void transfer.send(rescueDraft, From.owner)}>Save out draft</Button>}
    {editor.can({ type: "askDrop" }, "Owner") && <Button size="sm" variant="secondary" onClick={() => void editor.send({ type: "askDrop" }, From.owner)}>Discard draft</Button>}
    {canKeep && <Button size="sm" variant="secondary" onClick={(event) => keepDraft(event.currentTarget)}
      data-alpha-suite-control={offerKeep ? "notes-list" : undefined} data-screen-press-receipt={offerKeep ? "" : undefined}
      ref={(button) => {
        if (!button) return;
        const release = bindScreenControlVisit(button, offerKeep ? writing : false);
        const retire = offerKeep ? suiteScreenDestination(button, () => captureKeep(button), writing) : undefined;
        return () => { retire?.(); release(); };
      }}>Keep draft</Button>}
    {editor.can({ type: "dropDraft" }, "Owner") && <Button size="sm" variant="destructive" data-screen-withheld="" onClick={() => void runtime.runPromise(writer.discard(writing))}>Discard permanently</Button>}
    {editor.can(reopen, "Owner") && <Button size="sm" onClick={() => void editor.send(reopen, From.owner)}>Reopen</Button>}
    {editor.can({ type: "discardDraft" }, "Owner") && <Button size="sm" variant="secondary" onClick={() => void runtime.runPromise(writer.discard())}>Discard</Button>}
  </div>;
}

function NotesList({ alpha, runtime }: { readonly alpha: Alpha; readonly runtime: Runtime }) {
  const [searchQuery, setSearchQuery] = useState("");
  const [layout, setLayout] = useState<"list" | "grid">(readNotesLayout);
  const toggleLayout = useCallback(() => setLayout((prev) => { const next = prev === "grid" ? "list" : "grid"; writeNotesLayout(next); return next; }), []);
  const list = useNotes(runtime);
  const editor = useEditor(runtime, editorState, sameButCount);
  const links = useLink(runtime);
  const voice = useVoice(runtime);
  const bin = useTrash(runtime);
  const mic = useMic(runtime);
  const recorder = useRecorder(runtime);
  const previous = usePrevious(runtime);
  const transfer = useTransfer(runtime);
  const hasDocuments = runtime.runSync(NoteDocuments).available;
  const noteDevice = runtime.runSync(NoteDevice);
  const content = runtime.runSync(NoteContent);
  const collectionNow = () => content.snapshot().collection;
  const creationNow = () => content.snapshot().draft?.creation;
  const collection = useSyncExternalStore(content.subscribe, collectionNow, collectionNow);
  const creation = useSyncExternalStore(content.subscribe, creationNow, creationNow);
  const [edit, setEdit] = useState<{ readonly target: Form; readonly name: string; readonly revision: number }>();
  const current = edit?.target.owner === list.state?.owner ? edit : undefined;
  if (edit && !current) setEdit(undefined);
  const form = current?.target;
  const folderName = current?.name ?? "";
  const renameRevision = current?.revision ?? 0;
  const optionsRef = useRef<HTMLButtonElement>(null);
  const listRef = useRef<HTMLElement>(null);
  const formRef = useRef<HTMLFormElement>(null);
  const proposedTrashRef = useRef<PendingTrashCapture | undefined>(undefined);
  const proposedPreviousRef = useRef<PendingPreviousCapture | undefined>(undefined);
  const read = useCallback(() => runtime.runSync(Effect.flatMap(NotesMachine, (machine) => machine.get())), [runtime]);
  const captureNotesReturn = useCallback<CaptureNotesReturn>((owner, requiredRead, expectRefresh = false) => {
    const shelf = listRef.current;
    const before = read();
    if (!shelf?.isConnected || before.owner !== owner || (requiredRead !== undefined && before.read.status !== requiredRead)) return undefined;
    return (anchor: Element) => {
      const after = read();
      return anchor === shelf && listRef.current === shelf && after.owner === owner && after.shelf === before.shelf && after.filter === before.filter
        && (after.read.ticket === before.read.ticket || (expectRefresh && after.read.ticket === before.read.ticket + 1))
        && after.read.status === before.read.status;
    };
  }, [read]);
  const state = list.state;
  const writing = editor.state;
  const draftWaiting = writing !== undefined && Editor.waiting(writing);
  const waitingDraft = draftWaiting && !writing.showing ? writing : undefined;
  const visit = useMemo(() => {
    const filter = { collection, searchQuery, waitingDraft };
    return { ...filter, layout, rows: state ? visibleNoteRows(state, filter) : [] };
  }, [state, collection, searchQuery, waitingDraft, layout]);
  if (state === undefined || writing === undefined) return <NotesOpening alpha={alpha} />;
  const listEvent = (event: Notes.Event) => void list.send(event, From.owner);
  const can = (event: Notes.Event) => list.can(event, "Owner");
  const captureDetailReturn = state.read.status === "Loaded" ? captureNotesReturn : undefined;
  const over: { readonly key: string; readonly page: ReactNode } | undefined = previous.state?.showing ? { key: "previous", page: <Previous runtime={runtime} captureNotesReturn={captureNotesReturn} /> }
    : bin.state?.showing ? { key: "trash", page: <RecentlyDeleted runtime={runtime} collection={collection} captureNotesReturn={captureNotesReturn} /> }
    : links.state?.showing ? { key: "link", page: <LinkedNote runtime={runtime} collection={collection} captureNotesReturn={captureDetailReturn} /> }
    : voice.state?.showing ? { key: "voice", page: <VoiceNote runtime={runtime} collection={collection} captureNotesReturn={captureDetailReturn} /> }
    : writing.showing && creation !== undefined ? { key: `note-${creation}`, page: <>
      <EditorScreen key={creation} runtime={runtime} creation={creation} opened={writing} captureNotesReturn={captureNotesReturn} />
      {bin.state?.question === "AskFull" && <RecentlyDeleted runtime={runtime} collection={collection} />}
    </> } : undefined;
  if (over === undefined && recorder.state !== undefined && unfinished(recorder.state)) return <Recording runtime={runtime} />;
  if (over === undefined && mic.state?.browserDenied && mic.state.owner === state.owner) {
    return <MicrophoneUnavailable onRecord={() => void runtime.runPromise(record)}
      onDiscard={() => void mic.send({ type: "closeBrowserDenial" }, From.owner)} />;
  }
  const available = Notes.readyForNew(state);
  const canNewNote = editor.can(newTextNote(state, draftWaiting), "Owner");
  const openTrash = { type: "show", covered: draftWaiting } as const;
  const showPrevious = { type: "show", covered: draftWaiting } as const;
  const room = { allowed: mic.state?.mic.grant === "Granted", free: noteDevice.available, front: true, silent: voice.state?.play.status !== "Loading" } as const;
  const canStartRecord = noteDevice.available && (
    recorder.can({ type: "start", room, available, folder: state.filter, covered: draftWaiting }, "Owner")
    || mic.can({ type: "ask", available, folder: state.filter, covered: draftWaiting, browser: noteDevice.onWeb }, "Owner")
    || mic.can({ type: "showBrowserDenial", available, covered: draftWaiting }, "Owner")
    || mic.can({ type: "openSettings" }, "Owner")
  );
  const selecting = state.selection !== "NoSelection";
  const busy = state.selection === "Deleting";
  const selected = state.selected.length;
  const startSelection = { type: "beginSelection", covered: draftWaiting } as const;
  const reviewSelection = { type: "reviewSelection", available: bin.state !== undefined && Trash.ready(bin.state) } as const;
  const closeSelection = () => list.send({ type: "back" }, From.owner);
  const knownOwner = collection.owner !== "" && numberOf("owner", collection.owner) === state.owner;
  const ownChange = knownOwner && state.wrote === state.owner;
  const unknownVoice = knownOwner && voice.state?.owner === state.owner && !voice.state.showing
    && voice.state.writtenNote > 0 && voice.state.writing.outcome === "Unknown";
  const selectionNotice = state.selectionResult === "UnknownSelection" ? "Deletion unconfirmed"
    : state.selectionResult === "RefusedSelection" ? "Some notes not deleted" : undefined;
  const folder = state.folders.find((item) => item.id === state.filter);
  const folderChange = (op: "AddFolder" | "RenameFolder" | "RemoveFolder", key: number, name: string): Notes.Event =>
    ({ type: "change", c: { ...Notes.nothing, op, folder: key, name, base: state.shelf }, covered: draftWaiting });
  const trimmedFolder = folderName.trim();
  const normalizedTarget = trimmedFolder.normalize("NFKC").toLowerCase();
  const duplicateFolder = form !== undefined && state.folders.some((item) =>
    (form.op !== "RenameFolder" || item.id !== form.folder.id) && item.name.normalize("NFKC").toLowerCase() === normalizedTarget);
  const pendingFolderEvent = form === undefined ? undefined : folderChange(form.op, form.op === "RenameFolder" ? form.folder.id : 0, trimmedFolder);
  const currentFolder = (live: Notes.Notes) => live.owner === state.owner && (form?.op !== "RenameFolder" || sameRenameTarget(live, form));
  const canSubmitFolder = pendingFolderEvent !== undefined && currentFolder(state) && !duplicateFolder && can(pendingFolderEvent);
  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (pendingFolderEvent === undefined || !canSubmitFolder) return;
    void runtime.runPromiseExit(Effect.flatMap(NotesMachine, (machine) => machine.send(pendingFolderEvent, From.owner, currentFolder)));
    setEdit(undefined);
    optionsRef.current?.focus({ preventScroll: true });
  };
  const canSelect = can(startSelection);
  const selectionVisit = !over && !form && !draftWaiting && state.read.status === "Loaded" && state.storage && state.owner > 0
    && !state.review.showing && !Notes.writing(state) && knownOwner && state.version === collection.version
    && state.shelf === collection.shelf ? visit : undefined;
  const offerSelect = canSelect && selectionVisit !== undefined && selectionVisit.rows.length > 0;
  const selectionLayer = state.selection === "Picking" && selectionVisit !== undefined
    ? selected === 0 ? emptySelectionLayer : "notes-selection"
    : undefined;
  const importing = { type: "importText", available } as const;
  const canImport = hasDocuments && knownOwner && transfer.state?.owner === state.owner && !draftWaiting && !form && !over
    && transfer.can(importing, "Owner");
  const canOpenTrash = bin.can(openTrash, "Owner");
  const canShowPrevious = previous.can(showPrevious, "Owner");
  const listScreen = () => createNotesListScreenBindings({
    runtime, state, list, bin, previous, read, captureNotesReturn, selectionVisit, selectionLayer, closeSelection,
    startSelection, openTrash, showPrevious,
    listRef, optionsRef, formRef, proposedTrashRef, proposedPreviousRef,
  });
  const canAddFolder = available && can(folderChange("AddFolder", 0, "New"));
  const rename = folder !== undefined && available ? { op: "RenameFolder", folder, owner: state.owner, shelf: state.shelf, ticket: state.read.ticket } as const : undefined;
  const canOfferRename = over === undefined && !draftWaiting && form === undefined && rename !== undefined && sameRenameFolder(state, rename);
  const renameDraft = over === undefined && !draftWaiting && form?.op === "RenameFolder" && sameRenameFolder(state, form) ? form : undefined;
  const editFolderName = (value: string) => {
    setEdit((draft) => draft && draft.target === form ? { ...draft, name: value, revision: draft.revision + 1 } : draft);
  };
  const cancelFolder = () => {
    setEdit(undefined);
    optionsRef.current?.focus({ preventScroll: true });
  };
  const bindRename = (item: HTMLDivElement | null) => bindNotesRename({ item, listRef, optionsRef, formRef, read, rename: canOfferRename ? rename : undefined });
  const bindRenameName = (input: HTMLInputElement | null) => bindNotesRenameName({ input, formRef, read, renameDraft, editFolderName });
  const bindRenameCancel = (button: HTMLButtonElement | null) => bindNotesRenameCancel({ button, listRef, optionsRef, formRef, read, renameDraft, renameRevision });
  const canRemoveFolder = folder !== undefined && can(folderChange("RemoveFolder", folder.id, ""));
  const refreshingEmpty = state.read.status === "Loading" && state.storage && !draftWaiting && !writing.showing
    && state.version > 0 && state.version === collection.version && state.shelf === collection.shelf
    && collection.rows.length === 0 && state.rows.length === 0 && collection.owner !== "" && state.owner === numberOf("owner", collection.owner);
  const shownEmptyActions = !selecting && state.filter === 0
    && (state.read.status === "Loaded" || refreshingEmpty) && state.owner !== 0
    && Notes.shown(state).every((item) => item.id === waitingDraft?.note)
    && (canNewNote || canStartRecord);
  const hasOptionsMenu = canImport || canSelect || canOpenTrash || canShowPrevious || canAddFolder || rename !== undefined || canRemoveFolder;
  const unavailable = state.read.status === "Failed" || collection.ownerUnavailable;
  return <Layers>
    <Under covered={over !== undefined}>
    <section ref={listRef} aria-label="Notes" data-alpha-subview="notes-list" data-alpha-suite-layer={selectionLayer ?? (!selecting && !form && !unavailable ? "notes-list" : undefined)}
      data-alpha-suite-ready={`${state.owner}:${state.filter}:${state.shelf}`} className="flex min-h-0 flex-1 flex-col">
      {selecting ? <AppHeader detail className={launcherInnerHeader} title={selected === 0 ? "Select notes" : `${selected} selected`}>
        <Button size="icon" variant="ghost" aria-label="Delete selected notes" data-screen-withheld=""
          disabled={!can(reviewSelection)} onClick={() => listEvent(reviewSelection)}><Trash2 /></Button>
        <Button variant="ghost" className="h-11 px-3 font-semibold" disabled={busy} onClick={(event) => listScreen().finishSelection(event.currentTarget)}
          data-alpha-suite-control={selectionLayer ? "notes-list" : undefined} data-screen-press-receipt={selectionLayer ? "" : undefined}
          ref={(button) => listScreen().bindSelection(button, "done")}>Done</Button>
      </AppHeader> : <AppHeader title="Notes" className={launcherFirstHeader} leading={<AppBack alpha={alpha} firstPage />}>
        {!shownEmptyActions && (canStartRecord || canNewNote) && (
          <div className="flex shrink-0 items-center gap-2">
            {canStartRecord && <Button size="icon" variant="secondary" aria-label="Record voice note" onClick={() => void runtime.runPromise(record)}><Mic aria-hidden className="size-5" /></Button>}
            {canNewNote && <Button size="icon" variant="primary" aria-label="New note" data-alpha-suite-control="notes-editor"
              data-story='spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"' data-quint="screenStepAllowed"
              data-screen-press-receipt="" onClick={(event) => openNewNote(event.currentTarget, { runtime, state, owner: collection.owner, covered: draftWaiting })}><Plus aria-hidden className="size-5" /></Button>}
          </div>
        )}
        {hasOptionsMenu && <Menu>
          <MenuTrigger asChild><Button ref={optionsRef} size="icon" variant="ghost" aria-label="Notes options" data-alpha-suite-control="notes-options"><Ellipsis /></Button></MenuTrigger>
          <MenuContent align="end" sideOffset={4} alignOffset={2} className={noteMenuPanel} data-alpha-suite-layer="notes-options">
            {canSelect && <MenuItem className={notesOption} onSelect={(event) => listScreen().beginSelection(event)}
              data-alpha-suite-control={offerSelect ? emptySelectionLayer : undefined} data-screen-press-receipt={offerSelect ? "" : undefined}
              ref={offerSelect ? (item) => listScreen().bindSelection(item, "select") : undefined}><ListChecks /> Select</MenuItem>}
            {canOpenTrash && <MenuItem className={notesOption} data-alpha-suite-control="notes-trash" data-screen-press-receipt=""
              ref={(item) => listScreen().bindTrash(item)} onSelect={(event) => listScreen().showTrash(event)}><Trash2 /> Recently deleted</MenuItem>}
            {canShowPrevious && <MenuItem className={notesOption} data-alpha-suite-control="notes-previous-list" data-screen-press-receipt=""
              ref={(item) => listScreen().bindPrevious(item)} onSelect={(event) => listScreen().openPrevious(event)}><Folder /> Previous notes</MenuItem>}
            {canImport && <MenuItem className={notesOption} data-screen-observe-only=""
              data-story='spec/app/notes/transfer.md, "Story: Import and export a text file"' data-quint="importText"
              onSelect={() => void transfer.send(importing, From.owner)}><FileUp /> Import text note</MenuItem>}
            {canAddFolder && <MenuItem className={notesOption} data-alpha-suite-control="notes-folder-draft" onSelect={() => { setEdit({ target: { op: "AddFolder", owner: state.owner }, name: "", revision: 0 }); }}><Folder /> New folder</MenuItem>}
            {rename && <MenuItem className={notesOption} data-alpha-suite-control={canOfferRename ? renameFolderLayer : undefined}
              ref={canOfferRename ? bindRename : undefined} onSelect={() => { setEdit({ target: rename, name: rename.folder.name, revision: 0 }); }}>Rename folder</MenuItem>}
            {canRemoveFolder && folder && <MenuItem className={notesOption} onSelect={() => listEvent(folderChange("RemoveFolder", folder.id, ""))}>Delete folder</MenuItem>}
          </MenuContent>
        </Menu>}
      </AppHeader>}
      <div className="flex min-h-0 flex-col px-4">
        <TransferNotice runtime={runtime} />
        {selectionNotice && <Alert variant="warn">
          {state.removed > 0 ? `Moved ${state.removed} of the selected notes. ` : ""}{selectionNotice}
        </Alert>}
        {!selecting && state.folders.length > 0 && <nav aria-label="Note folders" className="mb-1 flex flex-wrap gap-2 pb-2">
          {state.folders.filter((item) => item.id !== state.filter).map((item) => {
            const filterEvent = { type: "filterBy", folder: item.id } as const;
            return <Chip key={item.id} disabled={!can(filterEvent)} onClick={() => listEvent(filterEvent)}>{item.name}</Chip>;
          })}
        </nav>}
        {!selecting && form && <form ref={formRef} key={form.op === "RenameFolder" ? form.folder.id : 0}
          data-alpha-suite-layer={form.op === "AddFolder" ? "notes-folder-draft" : renameDraft ? renameFolderLayer : undefined}
          data-alpha-suite-describe={renameDraft ? "" : undefined} data-alpha-draft-revision={renameDraft ? renameRevision : undefined}
          onSubmit={submit} className="flex flex-wrap items-center gap-2 pb-2">
          <Input aria-label="Folder name" placeholder="Folder name" data-alpha-suite-control={form.op === "AddFolder" || renameDraft ? "" : undefined}
            data-screen-value-withheld={form.op === "RenameFolder" ? "" : undefined} ref={renameDraft ? bindRenameName : undefined}
            className="min-w-32 flex-1" value={folderName} maxLength={40} onChange={(event) => editFolderName(event.currentTarget.value)} autoFocus />
          <Button type="submit" disabled={!canSubmitFolder}>Save</Button>
          <Button type="button" variant="ghost" data-alpha-suite-control={form.op === "AddFolder" || renameDraft ? "notes-list" : undefined}
            ref={renameDraft ? bindRenameCancel : undefined} onClick={cancelFolder}>Cancel</Button>
        </form>}
        {waitingDraft && <WaitingNote runtime={runtime} editor={editor} writing={waitingDraft} transfer={transfer}
          listReady={waitingDraft.owner === state.owner && knownOwner && !over && !selecting && !form && !unavailable && state.read.status === "Loaded"}
          captureNotesReturn={captureNotesReturn} />}
        {unknownVoice && <Alert variant="warn" className="mb-2">Voice note change unconfirmed</Alert>}
        {ownChange && state.writing.outcome === "Unknown" && <Alert variant="warn" className="mb-2">Change unconfirmed</Alert>}
        {ownChange && state.writing.outcome === "Refused" && <Alert variant="warn" className="mb-2">Couldn't update</Alert>}
      </div>
      <ListedNotes
        runtime={runtime}
        visit={visit}
        covered={draftWaiting}
        available={available}
        canNewNote={canNewNote}
        canStartRecord={canStartRecord}
        refreshingEmpty={refreshingEmpty}
        selecting={selecting}
        exposeClear={over === undefined && form === undefined}
        onQueryChange={setSearchQuery}
        onToggleLayout={toggleLayout}
      />
      <ConfirmDialog screen="asks" open={over === undefined && state.selection === "Reviewing"} title={selected === 1 ? "Delete this note?" : `Delete ${selected} notes?`}
        destructive confirmLabel="Delete" onCancel={() => void closeSelection()} onConfirm={() => void runtime.runPromise(deleteSelection())} />
    </section>
    </Under>
    {over !== undefined && <Over key={over.key}>{over.page}</Over>}
  </Layers>;
}

/** Notes before its machines first answer: its header over an empty list, so the app rises with its frame drawn. */
function NotesOpening({ alpha }: { readonly alpha: Alpha }) {
  return <section aria-label="Notes" data-alpha-subview="notes-list" aria-busy className="flex min-h-0 flex-1 flex-col">
    <AppHeader title="Notes" className={launcherFirstHeader} leading={<AppBack alpha={alpha} firstPage />} />
  </section>;
}

/** @model spec/app/notes/index.md */
export function NotesScreen({ alpha, runtime }: { readonly alpha: Alpha; readonly runtime: Runtime }) {
  const notes = useNotes(runtime);
  return <div className={cn("flex min-h-0 flex-1 flex-col", launcherTop)}>
    {notes.cause
      ? <Alert variant="destructive" className="m-4">Alpha couldn't open Notes</Alert>
      : notes.state === undefined ? <NotesOpening alpha={alpha} /> : <NotesList alpha={alpha} runtime={runtime} />}
  </div>;
}
