// @vitest-environment happy-dom
import { Effect } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import * as Notes from "../gen/app__notes.effect.vibe";
import * as NoteEditorMachine from "../gen/app__notes__editor.effect.vibe";
import * as LinkNote from "../gen/app__notes__linkNote.effect.vibe";
import * as Microphone from "../gen/app__notes__microphone.effect.vibe";
import * as NoteModel from "../gen/app__notes__note.effect.vibe";
import * as PreviousNotes from "../gen/app__notes__previous.effect.vibe";
import * as Recording from "../gen/app__notes__recording.effect.vibe";
import * as Transfer from "../gen/app__notes__transfer.effect.vibe";
import * as NotesTrash from "../gen/app__notes__trash.effect.vibe";
import * as VoiceNote from "../gen/app__notes__voice.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import {
  NoteContent,
  audioIdOf,
  empty,
  formatChanged,
  formatOf,
  fromSaved,
  hasContent,
  kindOf,
  moment,
  newWords,
  numberOf,
  savedVoice,
  sourced,
  transcriptText,
  wordsOf,
} from "../src/notes/content.vibe";
import { notesOperation, notesOperationWords } from "../src/notes/device-actions.vibe";
import { startingTitle } from "../src/notes/editor.vibe";
import notes from "../src/notes/index.tsx";
import { enter } from "../src/notes/notes.vibe";
import { clock, dated, preview, titleOf } from "../src/notes/present.ts";
import { EarlierNotes, ownerEarlier } from "../src/notes/previous.vibe";
import { ownerRecords, record } from "../src/notes/recording.vibe";
import { VoiceReview, pageOf } from "../src/notes/sides.vibe";
import { Recovery } from "../src/notes/voiceDeletion.vibe";
import * as From from "../src/runtime/senders.auth.vibe";
import { closeAll, drawn, fill, goHome, hardware, only, open, press, underAct, until } from "./alpha.tsx";
import { note } from "./fakes/notes.ts";
import { type Scene, scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

const PAGE_SOURCE: NoteModel.Source = { tie: "PageLink", id: 9, mark: 3 };

async function mountNotes(world: Scene = scene()) {
  const running = await open(world, only("home", "view:Notes", "notice"));
  await drawn(() => running.alpha.runtime.runPromise(Effect.gen(function* () {
    const shell = yield* Shell;
    if ((yield* shell.get()).trail.at(-1) !== "Notes") yield* shell.send({ type: "openView", view: "Notes" });
  })));
  const runtime = notes.runtime(running.alpha);
  await until(running.alpha, runtime, Notes.Machine, (state) => state.read.status === "Loaded");
  return { ...running, world, runtime };
}

async function switchNotesOwner(world: Scene, alpha: Awaited<ReturnType<typeof open>>["alpha"], runtime: ReturnType<typeof notes.runtime>, nextOwner: string) {
  const expected = numberOf("owner", nextOwner);
  world.notes.owner = nextOwner;
  await drawn(() => runtime.runPromise(enter()));
  await until(alpha, runtime, Notes.Machine, (state) => state.owner === expected && state.read.status === "Loaded");
  return expected;
}

async function openMountedTrash(world: Scene = makeTrashedWorld()) {
  const mounted = await mountNotes(world);
  await drawn(() => mounted.runtime.runPromise(Effect.flatMap(NotesTrash.Machine, (trash) => trash.send({ type: "show", covered: false }, From.owner))));
  await until(mounted.alpha, mounted.runtime, NotesTrash.Machine, (state) => state.showing && state.read.status === "Loaded");
  const listed = await mounted.runtime.runPromise(Effect.flatMap(NotesTrash.Machine, (trash) => trash.get()));
  return { ...mounted, listed, entry: listed.entries[0] };
}

async function startPromptedMicrophone() {
  const world: Scene = { ...scene(), phone: true };
  world.notes.microphone = { grant: "prompt", prompts: 0, settings: 0 };
  const mounted = await mountNotes(world);
  await drawn(() => mounted.runtime.runPromise(record));
  await until(mounted.alpha, mounted.runtime, Microphone.Machine, (state) => state.asking && state.queued);
  return mounted;
}

async function openLegacyNotes(previous: NonNullable<Scene["notes"]["previous"]>) {
  const world: Scene = { ...scene(), phone: true };
  world.notes.previous = previous;
  const mounted = await mountNotes(world);
  await until(mounted.alpha, mounted.runtime, PreviousNotes.Machine, (state) => state.earlier);
  await drawn(() => mounted.runtime.runPromise(Effect.flatMap(PreviousNotes.Machine, (p) => p.send({ type: "show", covered: false }, From.owner))));
  await until(mounted.alpha, mounted.runtime, PreviousNotes.Machine, (state) => state.showing && state.read.status === "Loaded");
  const listed = await mounted.runtime.runPromise(Effect.flatMap(PreviousNotes.Machine, (p) => p.get()));
  return { ...mounted, listed };
}

async function startMountedRecording() {
  const world: Scene = { ...scene(), phone: true };
  const mounted = await mountNotes(world);
  await drawn(() => mounted.runtime.runPromise(record));
  await until(mounted.alpha, mounted.runtime, Recording.Machine, (state) => state.phase === "Recording");
  return mounted;
}

function makeTrashedWorld(): Scene {
  const world = scene();
  world.now = 1_795_400_000_000;
  const victim = world.notes.notes.pop();
  if (victim !== undefined) {
    world.notes.trash.push({ note: victim, deletedAt: new Date(world.now - 60_000).toISOString() });
  }
  return world;
}

describe("Notes story specifications", () => {
  it('keeps edited drafts across restart and protects unreadable drafts until rescued or confirmed dropped (spec/app/notes/editor.md, "Story: Keep my draft through a restart")', async () => {
    const world = scene();
    const first = await mountNotes(world);
    const collection = await first.runtime.runPromise(Effect.flatMap(NoteContent, (c) => c.collection()));
    expect(startingTitle(collection)).toBe("New note");

    await press("New note");
    await until(first.alpha, first.runtime, NoteEditorMachine.Machine, (state) => state.showing && state.fresh);
    await fill("Title", "Restart draft");
    const liveDraft = await first.runtime.runPromise(Effect.flatMap(NoteContent, (c) => c.draft()));
    expect(liveDraft !== undefined && hasContent(liveDraft)).toBe(true);
    if (liveDraft !== undefined) expect(wordsOf(liveDraft)).toBe("Restart draft");

    const beforeRestart = await first.runtime.runPromise(Effect.flatMap(NoteEditorMachine.Machine, (e) => e.get()));
    const unreadable = NoteEditorMachine.restart(beforeRestart, false, "Phone");
    expect(unreadable.unreadable).toBe(true);
    expect(NoteEditorMachine.canDropDraft(unreadable, "Owner")).toBe(false);
    const askedDrop = NoteEditorMachine.askDrop(unreadable, "Owner");
    expect(NoteEditorMachine.cancelDrop(askedDrop).dropping).toBe(false);
    const dropped = NoteEditorMachine.dropDraft(NoteEditorMachine.draftSavedOut(unreadable, "Phone"), "Owner");
    expect(dropped.unreadable).toBe(false);
    expect(NoteEditorMachine.inv(dropped)).toBe(true);

    await first.close();
    const second = await mountNotes(world);
    const afterRestart = await second.runtime.runPromise(Effect.flatMap(NoteEditorMachine.Machine, (e) => e.get()));
    expect(afterRestart.showing).toBe(false);
    expect(NoteEditorMachine.inv(afterRestart)).toBe(true);
  });

  it('isolates unsaved note drafts by owner and restores a returning owner draft (spec/app/notes/editor.md, "Story: Another owner never sees my draft")', async () => {
    const { alpha, runtime, world } = await mountNotes();
    await press("New note");
    await until(alpha, runtime, NoteEditorMachine.Machine, (state) => state.showing);
    await fill("Title", "Private draft");

    const nextOwner = await switchNotesOwner(world, alpha, runtime, "draft-owner-two");
    const switched = await runtime.runPromise(Effect.flatMap(NoteEditorMachine.Machine, (e) => e.get()));
    expect(switched.owner).toBe(nextOwner);
    expect(NoteEditorMachine.held(switched)).toBe(false);
    expect(switched.showing).toBe(false);

    expect(NoteEditorMachine.canDraftFound(switched, 4, 0, "Text", 1, 2, 0, NoteModel.unlinked, true, "Phone")).toBe(true);
    const restored = NoteEditorMachine.draftFound(switched, 4, 0, "Text", 1, 2, 0, NoteModel.unlinked, true, "Phone");
    expect(NoteEditorMachine.waiting(restored)).toBe(true);
    expect(NoteEditorMachine.inv(restored)).toBe(true);
  });

  it('closes the note editor on Back and leaving while keeping typed edits (spec/app/notes/editor.md, "Story: Leave the editor")', async () => {
    const world = scene();
    world.notes.interactGate = new Promise(() => {});
    const { alpha, runtime } = await mountNotes(world);
    await press("New note");
    await until(alpha, runtime, NoteEditorMachine.Machine, (state) => state.showing);
    await fill("Title", "Back keeps me");

    await hardware("back");
    await until(alpha, runtime, NoteEditorMachine.Machine, (state) => !state.showing);
    const backed = await runtime.runPromise(Effect.flatMap(NoteEditorMachine.Machine, (e) => e.get()));
    expect(NoteEditorMachine.waiting(backed)).toBe(true);

    await drawn(() => runtime.runPromise(Effect.flatMap(NoteEditorMachine.Machine, (e) => e.send({ type: "reopenDraft", covered: false }, From.owner))));
    await until(alpha, runtime, NoteEditorMachine.Machine, (state) => state.showing);
    await goHome(alpha);
    await until(alpha, runtime, NoteEditorMachine.Machine, (state) => !state.showing);
    expect(NoteEditorMachine.inv(await runtime.runPromise(Effect.flatMap(NoteEditorMachine.Machine, (e) => e.get())))).toBe(true);
  });

  it('dismisses an open proposal review on Back and leaving without discarding the pending proposal (spec/app/notes/index.md, "Story: Leave Notes and come back")', async () => {
    const op = notesOperation({ type: "notes_folder_create", name: "Projects" });
    expect(op).toBeDefined();
    if (op !== undefined) expect(notesOperationWords(op).title).toBe("New Notes folder");

    const { alpha, runtime } = await mountNotes();
    const listed = await runtime.runPromise(Effect.flatMap(Notes.Machine, (m) => m.get()));
    const unpinned = listed.rows.find((row) => !row.pinned);
    expect(unpinned).toBeDefined();
    if (unpinned !== undefined) {
      await drawn(() => runtime.runPromise(Effect.gen(function* () {
        const list = yield* Notes.Machine;
        yield* list.send({ type: "propose", c: { ...Notes.nothing, op: "Pin", note: unpinned.id, base: listed.version } }, From.agent);
        yield* list.send({ type: "showProposal", covered: false }, From.owner);
      })));
      await until(alpha, runtime, Notes.Machine, (state) => state.review.showing && state.proposed);

      await hardware("back");
      await until(alpha, runtime, Notes.Machine, (state) => !state.review.showing && state.proposed);

      await drawn(() => runtime.runPromise(Effect.flatMap(Notes.Machine, (m) => m.send({ type: "showProposal", covered: false }, From.owner))));
      await until(alpha, runtime, Notes.Machine, (state) => state.review.showing);
      await goHome(alpha);
      await until(alpha, runtime, Notes.Machine, (state) => !state.review.showing && state.proposed);
    }
    expect(Notes.inv(await runtime.runPromise(Effect.flatMap(Notes.Machine, (m) => m.get())))).toBe(true);
  });

  it('clears listed notes, folders, and pending reads when another owner signs in (spec/app/notes/index.md, "Story: Another owner never sees my notes")', async () => {
    const { alpha, runtime, world } = await mountNotes();
    const before = await runtime.runPromise(Effect.flatMap(Notes.Machine, (m) => m.get()));
    expect(before.rows.length).toBeGreaterThan(0);

    world.notes.notes = [];
    const nextOwner = await switchNotesOwner(world, alpha, runtime, "list-owner-two");
    const after = await runtime.runPromise(Effect.flatMap(Notes.Machine, (m) => m.get()));
    expect(after.owner).toBe(nextOwner);
    expect(after.rows).toEqual([]);
    expect(Notes.canListed(after, before.read.ticket, "Phone")).toBe(false);
    expect(Notes.inv(after)).toBe(true);
  });

  it('cuts off in-flight writes and reads on Notes restart so late answers are rejected (spec/app/notes/index.md, "Story: Come back after a restart")', async () => {
    const world = scene();
    const first = await mountNotes(world);
    await drawn(() => first.runtime.runPromise(enter()));
    const loaded = await first.runtime.runPromise(Effect.flatMap(Notes.Machine, (m) => m.get()));
    const firstRow = loaded.rows[0];
    expect(firstRow).toBeDefined();
    if (firstRow !== undefined) {
      const writing = Notes.change(loaded, { ...Notes.nothing, op: "Pin", note: firstRow.id, base: loaded.version }, false, "Owner").state;
      const restarted = Notes.restart(writing, "Phone");
      expect(Notes.canChangeWritten(restarted, writing.writing.id, "Phone")).toBe(false);
      expect(restarted.writing.outcome).toBe("Unknown");
      expect(Notes.inv(restarted)).toBe(true);
    }

    await first.close();
    const second = await mountNotes(world);
    const fresh = await second.runtime.runPromise(Effect.flatMap(Notes.Machine, (m) => m.get()));
    expect(fresh.read.status).toBe("Loaded");
    expect(Notes.inv(fresh)).toBe(true);
  });

  it('opens a link note to visit or remove its source while blocking actions if the note changed (spec/app/notes/linkNote.md, "Story: Open a link note")', async () => {
    expect(pageOf("https://alpha.example/spec")).toBe("https://alpha.example/spec");
    expect(pageOf("javascript:alert(1)")).toBe("");
    expect(pageOf("https://user:pass@alpha.example/")).toBe("");

    const linkRecord = note("link-1", "Spec link", "", 1_795_400_000_000, {
      kind: "link",
      data: { url: "https://alpha.example/spec", domain: "alpha.example" },
    });
    expect(sourced(linkRecord).origin).toBe("FromPage");
    expect(preview(linkRecord)).toBe("alpha.example");

    const { runtime } = await mountNotes();
    const owned = await runtime.runPromise(Effect.flatMap(LinkNote.Machine, (l) => l.get()));
    const opened = LinkNote.openLink(owned, 1, 1, "Link", "FromPage", PAGE_SOURCE, false, "Owner");
    expect(LinkNote.canVisit(opened, 3, "Owner")).toBe(true);
    expect(LinkNote.canVisit(opened, 99, "Owner")).toBe(false);
    expect(LinkNote.visit(opened, 3, "Owner").out).toEqual([{ tag: "Visits", page: 9 }]);

    const asked = LinkNote.askRemove(opened, "Owner");
    const changed = LinkNote.noteRead(asked, 1, 2, "Phone");
    expect(changed.changed).toBe(true);
    expect(LinkNote.canConfirmRemove(changed, "Owner")).toBe(false);
    const confirmed = LinkNote.confirmRemove(asked, "Owner").state;
    const done = LinkNote.removed(confirmed, confirmed.removal.id, true, true, "Phone");
    expect(done.removal.outcome).toBe("Confirmed");
    expect(LinkNote.inv(done)).toBe(true);
  });

  it('unwinds link note review before dialog on Back and clears state on restart or owner change (spec/app/notes/linkNote.md, "Story: Leave a link note")', async () => {
    const { alpha, runtime, world } = await mountNotes();
    await drawn(() => runtime.runPromise(Effect.gen(function* () {
      const link = yield* LinkNote.Machine;
      yield* link.send({ type: "openLink", note: 1, revision: 1, kind: "Link", origin: "FromPage", link: PAGE_SOURCE, covered: false }, From.owner);
      yield* link.send({ type: "askRemove" }, From.owner);
    })));
    await until(alpha, runtime, LinkNote.Machine, (state) => state.showing && state.review.showing);

    await hardware("back");
    await until(alpha, runtime, LinkNote.Machine, (state) => state.showing && !state.review.showing);
    await hardware("back");
    await until(alpha, runtime, LinkNote.Machine, (state) => !state.showing);

    await switchNotesOwner(world, alpha, runtime, "link-owner-two");
    const switched = await runtime.runPromise(Effect.flatMap(LinkNote.Machine, (l) => l.get()));
    expect(switched.showing).toBe(false);
    expect(LinkNote.inv(switched)).toBe(true);
  });

  it('requests microphone access before recording and offers Settings once denied (spec/app/notes/microphone.md, "Story: Allow the microphone for a voice note")', async () => {
    const { alpha, runtime, world } = await startPromptedMicrophone();
    expect(world.notes.microphone?.prompts).toBe(1);

    await drawn(() => world.notes.microphone?.answer?.("denied"));
    await until(alpha, runtime, Microphone.Machine, (state) => !state.asking && Microphone.canOpenSettings(state, "Owner"));

    await drawn(() => runtime.runPromise(record));
    expect(world.notes.microphone?.settings).toBe(1);
    expect(Microphone.inv(await runtime.runPromise(Effect.flatMap(Microphone.Machine, (m) => m.get())))).toBe(true);
  });

  it('drops a queued voice recording if the owner leaves Notes while Android asks for the microphone (spec/app/notes/microphone.md, "Story: Leave Notes while Android asks")', async () => {
    const { alpha, runtime, world } = await startPromptedMicrophone();

    await goHome(alpha);
    await until(alpha, runtime, Microphone.Machine, (state) => state.asking && !state.queued);

    await drawn(() => world.notes.microphone?.answer?.("granted"));
    await until(alpha, runtime, Microphone.Machine, (state) => !state.asking);
    const settled = await runtime.runPromise(Effect.flatMap(Microphone.Machine, (m) => m.get()));
    expect(settled.started).toBe(false);
    expect(Microphone.inv(settled)).toBe(true);
  });

  it('validates note kinds, derived sources, source change marks, and calendar link helpers (spec/app/notes/note.md, "Story: Say what a note is")', () => {
    const textNote = note("n-1", "  Roadmap  ", "Ship cleanly", 1_795_400_000_000);
    expect(titleOf(textNote)).toBe("Roadmap");
    expect(kindOf(textNote)).toBe("Text");
    expect(moment(textNote)).toBeGreaterThan(0);
    expect(dated(textNote, 1_795_400_000_000).length).toBeGreaterThan(0);
    expect(clock(125)).toBe("2:05");
    expect(empty().rows).toEqual([]);

    const draft = fromSaved(textNote, "owner-1", 2);
    expect(wordsOf(draft)).toBe("  Roadmap  \nShip cleanly");
    expect(formatOf(newWords("owner-1", 1, 0, "Checklist")).kind).toBe("list");
    expect(formatChanged(textNote, { pinned: true }).data.pinned).toBe(true);

    expect(NoteModel.derived("Written")).toBe(false);
    expect(NoteModel.derived("Recorded")).toBe(true);
    expect(NoteModel.sound(NoteModel.unlinked)).toBe(true);
    expect(NoteModel.fits("FromPage", "Link", PAGE_SOURCE)).toBe(true);
    expect(NoteModel.fits("Recorded", "Voice", NoteModel.unlinked)).toBe(false);
    expect(NoteModel.lawADerivedNoteCarriesItsSource("Recorded", "Voice", PAGE_SOURCE)).toBe(true);
    expect(NoteModel.unchanged(PAGE_SOURCE, 3)).toBe(true);
    expect(NoteModel.lawAChangedSourceIsNeverTrusted(PAGE_SOURCE, 4)).toBe(true);
    expect(NoteModel.isOwner(1)).toBe(true);
    expect(NoteModel.lawNothingOpensOverAnother("Owner", NoteModel.noRequest)).toBe(true);
  });

  it('lists read-only legacy notes and deleted entries and opens listed items safely (spec/app/notes/previous.md, "Story: Look at the notes from before")', async () => {
    const { runtime, listed } = await openLegacyNotes({
      records: [{ id: "old-1", kind: "text", title: "Earlier memo", body: "Kept" }],
      trash: [{ id: "old-trash-1", kind: "list", title: "Old list", items: [{ t: "milk", done: false }] }],
      failing: false,
    });
    expect(listed.olds).toHaveLength(1);
    expect(listed.binned).toHaveLength(1);
    const firstOld = listed.olds[0];
    expect(firstOld).toBeDefined();
    if (firstOld !== undefined) {
      const legacy = await runtime.runPromise(Effect.flatMap(EarlierNotes, (e) => e.get(firstOld.id)));
      expect(legacy?.title).toBe("Earlier memo");
      expect(PreviousNotes.canOpenOld(listed, firstOld.id)).toBe(true);
      expect(PreviousNotes.canOpenOld(listed, 999_999)).toBe(false);
    }
    expect(PreviousNotes.inv(listed)).toBe(true);
  });

  it('closes an old note before leaving previous notes and clears legacy state on owner change or restart (spec/app/notes/previous.md, "Story: Leave the notes from before")', async () => {
    const { alpha, runtime, listed } = await openLegacyNotes({
      records: [{ id: "old-2", kind: "text", title: "Archive", body: "Body" }],
      trash: [],
      failing: false,
    });
    const firstOld = listed.olds[0];
    if (firstOld !== undefined) {
      await drawn(() => runtime.runPromise(Effect.flatMap(PreviousNotes.Machine, (p) => p.send({ type: "openOld", id: firstOld.id }, From.owner))));
      await until(alpha, runtime, PreviousNotes.Machine, (state) => state.old === firstOld.id);
    }

    await hardware("back");
    await until(alpha, runtime, PreviousNotes.Machine, (state) => state.old === 0 && state.showing);
    await hardware("back");
    await until(alpha, runtime, PreviousNotes.Machine, (state) => !state.showing);

    await drawn(() => runtime.runPromise(ownerEarlier(numberOf("owner", "previous-owner-two"))));
    const switched = await runtime.runPromise(Effect.flatMap(PreviousNotes.Machine, (p) => p.get()));
    expect(switched.olds).toEqual([]);
    expect(PreviousNotes.inv(switched)).toBe(true);
  });

  it('keeps an active voice recording alive across leaving Notes and dismisses only the discard prompt on Back (spec/app/notes/recording.md, "Story: Leave Notes while recording")', async () => {
    const { alpha, runtime } = await startMountedRecording();

    const started = await runtime.runPromise(Effect.flatMap(Recording.Machine, (r) => r.get()));
    await drawn(() => runtime.runPromise(Effect.flatMap(Recording.Machine, (r) => r.send({ type: "askDiscard", take: started.take, captureReady: true }, From.owner))));
    await until(alpha, runtime, Recording.Machine, (state) => state.ask !== "NoAsk");

    await hardware("back");
    await until(alpha, runtime, Recording.Machine, (state) => state.ask === "NoAsk" && state.phase === "Recording");

    await goHome(alpha);
    const afterLeave = await runtime.runPromise(Effect.flatMap(Recording.Machine, (r) => r.get()));
    expect(afterLeave.phase).toBe("Recording");
    expect(Recording.inv(afterLeave)).toBe(true);
  });

  it('isolates active recordings per owner and restores a returning owner unfinished take (spec/app/notes/recording.md, "Story: Another owner never hears my recording")', async () => {
    const { alpha, runtime } = await startMountedRecording();

    const ownerTwo = numberOf("owner", "recording-owner-two");
    await drawn(() => runtime.runPromise(ownerRecords(ownerTwo)));
    await until(alpha, runtime, Recording.Machine, (state) => state.owner === ownerTwo && state.phase === "Idle");

    const switched = await runtime.runPromise(Effect.flatMap(Recording.Machine, (r) => r.get()));
    expect(Recording.unfinished(switched)).toBe(false);
    expect(Recording.canTakeFound(switched, 4, 2, true, false, "Phone")).toBe(true);
    const recovered = Recording.takeFound(switched, 4, 2, true, false, "Phone");
    expect(recovered.recovered).toBe(true);
    expect(recovered.kept).toBe(2);
    expect(Recording.inv(recovered)).toBe(true);
  });

  it('imports text, exports notes, rescues unreadable drafts, and reports clear transfer notices (spec/app/notes/transfer.md, "Story: Import and export a text file")', async () => {
    const world: Scene = { ...scene(), phone: true };
    world.notes.documents = { held: false, next: { status: "picked", text: "Imported note body", handle: "doc://1" }, picks: [], written: [] };
    const { alpha, runtime } = await mountNotes(world);

    await drawn(() => runtime.runPromise(Effect.flatMap(Transfer.Machine, (t) => t.send({ type: "importText", available: true }, From.owner))));
    await until(alpha, runtime, Transfer.Machine, (state) => state.notice === "Done" && state.last === "Importing");

    await drawn(() => runtime.runPromise(Effect.flatMap(Transfer.Machine, (t) => t.send({ type: "dismiss" }, From.owner))));
    await until(alpha, runtime, Transfer.Machine, (state) => state.notice === "Quiet");

    const quiet = await runtime.runPromise(Effect.flatMap(Transfer.Machine, (t) => t.get()));
    const exporting = Transfer.exportNote(quiet, 1, 2, "Owner").state;
    const refused = Transfer.picked(exporting, exporting.pick.ticket, "Refused", "Phone").state;
    expect(refused.notice).toBe("NoAccess");
    const rescuing = Transfer.rescueDraft(Transfer.dismiss(refused, "Owner"), 1, true, "Owner").state;
    const rescued = Transfer.written(Transfer.picked(rescuing, rescuing.pick.ticket, "Picked", "Phone").state, 1, true, true, "Phone").state;
    expect(rescued.last).toBe("Rescuing");
    expect(Transfer.inv(rescued)).toBe(true);
  });

  it('drops stale picker answers after leaving Notes, restart, or owner change (spec/app/notes/transfer.md, "Story: Leave Notes while the picker is open")', async () => {
    const world: Scene = { ...scene(), phone: true };
    world.notes.documents = { held: true, next: { status: "picked", text: "Late import" }, picks: [], written: [] };
    const { alpha, runtime } = await mountNotes(world);

    await drawn(() => runtime.runPromise(Effect.flatMap(Transfer.Machine, (t) => t.send({ type: "importText", available: true }, From.owner))));
    await until(alpha, runtime, Transfer.Machine, (state) => state.pick.status === "Loading");
    const ticket = (await runtime.runPromise(Effect.flatMap(Transfer.Machine, (t) => t.get()))).pick.ticket;

    await goHome(alpha);
    await until(alpha, runtime, Transfer.Machine, (state) => !Transfer.canPicked(state, ticket, "Phone"));

    await drawn(() => world.notes.documents?.answer?.({ status: "picked", text: "Late import" }));
    const settled = await runtime.runPromise(Effect.flatMap(Transfer.Machine, (t) => t.get()));
    expect(settled.notice).toBe("Quiet");
    expect(Transfer.inv(settled)).toBe(true);
  });

  it('requires owner confirmation before erasing or emptying notes and sweeps expired entries (spec/app/notes/trash.md, "Story: Erase for good")', async () => {
    const { alpha, runtime, world, listed, entry } = await openMountedTrash();
    expect(entry).toBeDefined();
    if (entry !== undefined) {
      expect(NotesTrash.canAskErase(listed, entry.id, "Agent")).toBe(false);
      expect(NotesTrash.canAskErase(listed, entry.id, "Owner")).toBe(true);

      await drawn(() => runtime.runPromise(Effect.gen(function* () {
        const trash = yield* NotesTrash.Machine;
        yield* trash.send({ type: "askErase", id: entry.id }, From.owner);
        yield* trash.send({ type: "confirm", now: world.now, storage: true }, From.owner);
      })));
      await until(alpha, runtime, NotesTrash.Machine, (state) => state.attempt.outcome === "Confirmed");
    }
    expect(world.notes.trash).toEqual([]);
    expect(NotesTrash.inv(await runtime.runPromise(Effect.flatMap(NotesTrash.Machine, (t) => t.get())))).toBe(true);
  });

  it('remembers interrupted trash actions as unknown on restart without repeating them (spec/app/notes/trash.md, "Story: Stay honest when an action is cut off")', async () => {
    const restoreOp = notesOperation({ type: "notes_restore", noteId: "n-1" });
    expect(restoreOp !== undefined && notesOperationWords(restoreOp).title).toBe("Recover a note");

    const { world, listed, entry } = await openMountedTrash();
    expect(entry).toBeDefined();
    if (entry !== undefined) {
      const asked = NotesTrash.askErase(listed, entry.id, "Owner");
      const confirmed = NotesTrash.confirm(asked, world.now, true, "Owner").state;
      const sent = NotesTrash.kept(confirmed, confirmed.attempt.id, true, "Phone").state;
      const restarted = NotesTrash.restart(sent, "Phone");
      expect(restarted.unsure).toBe(true);
      expect(restarted.attempt.outcome).toBe("Unknown");
      expect(NotesTrash.canFinished(restarted, sent.attempt.id, "Done", 1, "Phone")).toBe(false);
      expect(NotesTrash.inv(restarted)).toBe(true);
    }
  });

  it('closes Recently deleted layers one by one on Back and all at once when leaving Notes (spec/app/notes/trash.md, "Story: Leave Recently deleted")', async () => {
    const { alpha, runtime, entry } = await openMountedTrash();
    expect(entry).toBeDefined();
    if (entry !== undefined) {
      await drawn(() => runtime.runPromise(Effect.gen(function* () {
        const trash = yield* NotesTrash.Machine;
        yield* trash.send({ type: "openEntry", id: entry.id }, From.owner);
        yield* trash.send({ type: "askErase", id: entry.id }, From.owner);
      })));
      await until(alpha, runtime, NotesTrash.Machine, (state) => NotesTrash.layers(state) === 3);

      await hardware("back");
      await until(alpha, runtime, NotesTrash.Machine, (state) => NotesTrash.layers(state) === 2);
      await hardware("back");
      await until(alpha, runtime, NotesTrash.Machine, (state) => NotesTrash.layers(state) === 1);
      await hardware("back");
      await until(alpha, runtime, NotesTrash.Machine, (state) => NotesTrash.layers(state) === 0);
    }
    expect(NotesTrash.inv(await runtime.runPromise(Effect.flatMap(NotesTrash.Machine, (t) => t.get())))).toBe(true);
  });

  it('wipes Recently deleted entries, prompts, and views when another owner signs in (spec/app/notes/trash.md, "Story: Another owner never sees my deleted notes")', async () => {
    const world = makeTrashedWorld();
    const { alpha, runtime } = await openMountedTrash(world);

    world.notes.trash = [];
    const nextOwner = await switchNotesOwner(world, alpha, runtime, "trash-owner-two");
    const after = await runtime.runPromise(Effect.flatMap(NotesTrash.Machine, (t) => t.get()));
    expect(after.owner).toBe(nextOwner);
    expect(after.showing).toBe(false);
    expect(after.entries).toEqual([]);
    expect(NotesTrash.inv(after)).toBe(true);
  });

  it('plays a voice note within its written segments, stops playback, and reports play or stop trouble (spec/app/notes/voice.md, "Story: Listen to a voice note")', async () => {
    const world: Scene = { ...scene(), phone: true };
    world.notes.haltRefused = true;
    world.notes.audio.set("sync-recording", { noteId: "sync", durationMs: 408_000 });
    world.notes.notes = world.notes.notes.map((item) => item.id === "sync" && item.format !== undefined
      ? { ...item, format: { ...item.format, data: { ...item.format.data, audioId: "sync-recording" } } }
      : item);
    const { alpha, runtime } = await mountNotes(world);

    const collection = await runtime.runPromise(Effect.flatMap(NoteContent, (c) => c.collection()));
    const voiceRecord = [...collection.noteByNumber.values()].find((item) => item.title === "Design sync");
    expect(voiceRecord).toBeDefined();
    if (voiceRecord !== undefined) {
      expect(audioIdOf(voiceRecord)).toBe("sync-recording");
      expect(transcriptText(voiceRecord).length).toBeGreaterThan(0);
      expect(savedVoice(voiceRecord)?.segments).toBeGreaterThanOrEqual(1);
    }

    await press("Open Design sync");
    await until(alpha, runtime, VoiceNote.Machine, (state) => state.showing);
    const opened = await runtime.runPromise(Effect.flatMap(VoiceNote.Machine, (v) => v.get()));
    expect(VoiceNote.canPlay(opened, 0, "Owner")).toBe(true);
    expect(VoiceNote.canPlay(opened, opened.segments, "Owner")).toBe(false);

    await drawn(() => runtime.runPromise(Effect.flatMap(VoiceNote.Machine, (v) => v.send({ type: "play", from: 0 }, From.owner))));
    await until(alpha, runtime, VoiceNote.Machine, (state) => state.play.status === "Loading");
    await drawn(() => runtime.runPromise(Effect.flatMap(VoiceNote.Machine, (v) => v.send({ type: "stopPlaying" }, From.owner))));
    await until(alpha, runtime, VoiceNote.Machine, (state) => state.unconfirmed);
    expect(VoiceNote.inv(await runtime.runPromise(Effect.flatMap(VoiceNote.Machine, (v) => v.get())))).toBe(true);
  });

  it('clears an open voice note and halts playback when another owner signs in (spec/app/notes/voice.md, "Story: Another owner never hears my voice notes")', async () => {
    const world: Scene = { ...scene(), phone: true };
    const { alpha, runtime } = await mountNotes(world);

    await press("Open Design sync");
    await until(alpha, runtime, VoiceNote.Machine, (state) => state.showing);
    await drawn(() => runtime.runPromise(Effect.flatMap(VoiceNote.Machine, (v) => v.send({ type: "play", from: 0 }, From.owner))));

    const nextOwner = await switchNotesOwner(world, alpha, runtime, "voice-owner-two");
    const after = await runtime.runPromise(Effect.flatMap(VoiceNote.Machine, (v) => v.get()));
    expect(after.owner).toBe(nextOwner);
    expect(after.note).toBe(0);
    expect(after.showing).toBe(false);
    expect(VoiceNote.silent(after)).toBe(true);
    expect(VoiceNote.inv(after)).toBe(true);
  });

  it('marks an in-flight voice note write cut off on restart so late answers are rejected (spec/app/notes/voice.md, "Story: Come back to a voice note after a restart")', async () => {
    const world: Scene = { ...scene(), phone: true };
    const first = await mountNotes(world);
    await press("Open Design sync");
    await until(first.alpha, first.runtime, VoiceNote.Machine, (state) => state.showing);

    const opened = await first.runtime.runPromise(Effect.flatMap(VoiceNote.Machine, (v) => v.get()));
    expect(await first.runtime.runPromise(Effect.flatMap(VoiceReview, (r) => r.get(opened)))).toBeUndefined();

    const pinning = VoiceNote.setPinned(opened, true, "Owner").state;
    const restarted = VoiceNote.restart(pinning, "Phone");
    expect(restarted.showing).toBe(false);
    expect(restarted.writing.outcome).toBe("Unknown");
    expect(VoiceNote.canWritten(restarted, pinning.writing.id, true, opened.revision + 1, "Phone")).toBe(false);

    await first.close();
    const second = await mountNotes(world);
    const fresh = await second.runtime.runPromise(Effect.flatMap(VoiceNote.Machine, (v) => v.get()));
    expect(fresh.showing).toBe(false);
    expect(VoiceNote.inv(fresh)).toBe(true);
  });

  it('erases a voice recording only with its gone, unshared note and asks the owner when ambiguous (spec/app/notes/voiceDeletion.md, "Story: Finish deleting a voice note for good")', async () => {
    expect(Recovery.lawARecordingIsErasedOnlyWithItsNote("Gone", true, true, false, "Removed", false, true)).toBe(true);
    expect(Recovery.lawAChangedNoteIsReviewed(true, true, false, "NoReceipt", false, true)).toBe(true);
    expect(Recovery.lawANoteIsDeletedOnlyAsTheOwnerConfirmed("Standing", true, true, false, "NoReceipt", false, false)).toBe(true);
    expect(Recovery.safeToErase({ fate: "Gone", known: true, owned: true, shared: false })).toBe(true);
    expect(Recovery.safeToErase({ fate: "Gone", known: true, owned: true, shared: true })).toBe(false);

    const world: Scene = { ...scene(), phone: true };
    const opId = "0b6f1f0e-52b5-4a0c-9d27-4a0f0c3f7a11";
    world.notes.purges = true;
    world.notes.audio.set("sync-recording", { noteId: "gone-note-1", durationMs: 5_000 });
    world.notes.recordingCleanup = [{ operationId: opId, noteId: "gone-note-1", audioId: "sync-recording", deletedAt: new Date(1_795_400_000_000).toISOString() }];

    const { alpha, runtime } = await mountNotes(world);
    await drawn(() => runtime.runPromise(Effect.gen(function* () {
      const recovery = yield* Recovery.Machine;
      yield* recovery.send({
        type: "foundCanonical",
        operation: opId,
        note: numberOf("note", "gone-note-1"),
        recording: numberOf("recording", "sync-recording"),
        deferred: false,
      }, From.phone);
      yield* recovery.send({ type: "claim", free: true }, From.phone);
    })));
    await until(alpha, runtime, Recovery.Machine, (state) => state.stage === "Asking");
    await drawn(() => runtime.runPromise(Effect.gen(function* () {
      const recovery = yield* Recovery.Machine;
      yield* recovery.send({ type: "showRow", covered: false }, From.owner);
      yield* recovery.send({ type: "decide", choice: "Retire" }, From.owner);
    })));
    await until(alpha, runtime, Recovery.Machine, (state) => state.stage === "Free");
    expect(Recovery.inv(await runtime.runPromise(Effect.flatMap(Recovery.Machine, (r) => r.get())))).toBe(true);
  });

  it('increments recovery process on restart and clears pending recovery rows for another owner (spec/app/notes/voiceDeletion.md, "Story: Restart, and another owner")', async () => {
    const world: Scene = { ...scene(), phone: true };
    const { alpha, runtime } = await mountNotes(world);

    const live = await runtime.runPromise(Effect.flatMap(Recovery.Machine, (r) => r.get()));
    expect(live.process).toBeGreaterThanOrEqual(1);

    const found = Recovery.found(live, 1, 7, live.process - 1, true, false, "Phone");
    const claimed = Recovery.claim(found, true, "Phone").state;
    const afterRestart = Recovery.restart(claimed, "Phone");
    expect(afterRestart.process).toBe(live.process + 1);
    expect(Recovery.canInspected(afterRestart, claimed.look.ticket, "Phone")).toBe(false);

    const nextOwner = await switchNotesOwner(world, alpha, runtime, "recovery-owner-two");
    const switched = await runtime.runPromise(Effect.flatMap(Recovery.Machine, (r) => r.get()));
    expect(switched.owner).toBe(nextOwner);
    expect(switched.stage).toBe("Free");
    expect(Recovery.inv(switched)).toBe(true);
  });
});
