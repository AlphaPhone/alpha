import { describe, expect, it } from "vitest";
import * as Notes from "../gen/app__notes.ts";
import * as NoteEditor from "../gen/app__notes__editor.ts";
import * as LinkNote from "../gen/app__notes__linkNote.ts";
import * as Microphone from "../gen/app__notes__microphone.ts";
import * as NoteModel from "../gen/app__notes__note.ts";
import * as PreviousNotes from "../gen/app__notes__previous.ts";
import * as Recording from "../gen/app__notes__recording.ts";
import * as Transfer from "../gen/app__notes__transfer.ts";
import * as NotesTrash from "../gen/app__notes__trash.ts";
import * as VoiceNote from "../gen/app__notes__voice.ts";
import * as VoiceDeletion from "../gen/app__notes__voiceDeletion.ts";

const PAGE_SOURCE: NoteModel.Source = { tie: "PageLink", id: 9, mark: 3 };
const CLEAR_ROOM: Recording.Admission = { allowed: true, free: true, front: true, silent: true };

function listedNotesForOwner(folderName: string) {
  const owned = Notes.ownerChanged(Notes.initial, 1, "Phone");
  const loading = Notes.refresh(owned).state;
  const listed = Notes.listed(
    loading,
    loading.read.ticket,
    true,
    1,
    [Notes.goodRow],
    [{ id: 1, name: folderName }],
    0,
    "Phone",
  ).state;
  return { loading, listed };
}

function openListedTrash(entryId: number) {
  const entry: NotesTrash.Entry = { id: entryId, at: 1_000, revision: 1, recording: 0 };
  const owned = NotesTrash.ownerChanged(NotesTrash.initial, 1, "Phone");
  const shown = NotesTrash.show(owned, false, "Owner").state;
  return NotesTrash.listed(shown, shown.read.ticket, true, [entry], "Phone");
}

describe("Notes story specifications", () => {
  it('keeps edited drafts across restart and protects unreadable drafts until rescued or confirmed dropped (spec/app/notes/editor.md, "Story: Keep my draft through a restart")', () => {
    const owned = NoteEditor.ownerChanged(NoteEditor.initial, 1, "Phone");
    const created = NoteEditor.newNote(owned, "Text", true, 0, false, "Owner");
    const edited = NoteEditor.edit(created, 1_000, "Owner");
    const saving = NoteEditor.save(edited, "Owner").state;

    const keptRestart = NoteEditor.restart(saving, true, "Phone");
    expect(keptRestart.showing).toBe(false);
    expect(NoteEditor.waiting(keptRestart)).toBe(true);
    expect(keptRestart.unreadable).toBe(false);
    expect(NoteEditor.inv(keptRestart)).toBe(true);

    const unreadableRestart = NoteEditor.restart(saving, false, "Phone");
    expect(unreadableRestart.unreadable).toBe(true);
    expect(NoteEditor.canDropDraft(unreadableRestart, "Owner")).toBe(false);

    const askedDrop = NoteEditor.askDrop(unreadableRestart, "Owner");
    expect(NoteEditor.canDropDraft(askedDrop, "Owner")).toBe(true);
    const cancelled = NoteEditor.cancelDrop(askedDrop);
    expect(cancelled.dropping).toBe(false);

    const rescued = NoteEditor.draftSavedOut(unreadableRestart, "Phone");
    expect(NoteEditor.canDropDraft(rescued, "Owner")).toBe(true);
    const dropped = NoteEditor.dropDraft(rescued, "Owner");
    expect(dropped.unreadable).toBe(false);
    expect(NoteEditor.inv(dropped)).toBe(true);
  });

  it('isolates unsaved note drafts by owner and restores a returning owner draft (spec/app/notes/editor.md, "Story: Another owner never sees my draft")', () => {
    const ownerOne = NoteEditor.ownerChanged(NoteEditor.initial, 1, "Phone");
    const opened = NoteEditor.newNote(ownerOne, "Checklist", true, 0, false, "Owner");
    const edited = NoteEditor.edit(opened, 2_000, "Owner");

    const ownerTwo = NoteEditor.ownerChanged(edited, 2, "Phone");
    expect(ownerTwo.owner).toBe(2);
    expect(NoteEditor.held(ownerTwo)).toBe(false);
    expect(ownerTwo.showing).toBe(false);

    expect(NoteEditor.canDraftFound(ownerTwo, 4, 0, "Text", 1, 2, 0, NoteModel.unlinked, true, "Phone")).toBe(true);
    const restored = NoteEditor.draftFound(ownerTwo, 4, 0, "Text", 1, 2, 0, NoteModel.unlinked, true, "Phone");
    expect(NoteEditor.waiting(restored)).toBe(true);
    expect(restored.owner).toBe(2);
    expect(NoteEditor.inv(restored)).toBe(true);
  });

  it('closes the note editor on Back and leaving while keeping typed edits (spec/app/notes/editor.md, "Story: Leave the editor")', () => {
    const owned = NoteEditor.ownerChanged(NoteEditor.initial, 1, "Phone");
    const created = NoteEditor.newNote(owned, "Text", true, 0, false, "Owner");
    const edited = NoteEditor.edit(created, 3_000, "Owner");
    expect(NoteEditor.canBack(edited)).toBe(true);

    const backed = NoteEditor.back(edited);
    expect(backed.showing).toBe(false);
    expect(NoteEditor.waiting(backed)).toBe(true);

    const reopened = NoteEditor.reopenDraft(backed, false, "Owner");
    const leftState = NoteEditor.left(reopened);
    expect(leftState.showing).toBe(false);
    expect(NoteEditor.waiting(leftState)).toBe(true);
    expect(NoteEditor.inv(leftState)).toBe(true);
  });

  it('dismisses an open proposal review on Back and leaving without discarding the pending proposal (spec/app/notes/index.md, "Story: Leave Notes and come back")', () => {
    const { listed } = listedNotesForOwner("General");
    const proposed = Notes.propose(listed, { ...Notes.nothing, op: "Pin", note: 1, base: 1 }, "Agent");
    const shownProposal = Notes.showProposal(proposed, false, "Owner");
    expect(Notes.canBack(shownProposal)).toBe(true);

    const backed = Notes.back(shownProposal);
    expect(backed.review.showing).toBe(false);
    expect(backed.proposed).toBe(true);

    const leftNotes = Notes.left(shownProposal);
    expect(leftNotes.review.showing).toBe(false);
    expect(leftNotes.proposed).toBe(true);
    expect(Notes.inv(leftNotes)).toBe(true);
  });

  it('clears listed notes, folders, and pending reads when another owner signs in (spec/app/notes/index.md, "Story: Another owner never sees my notes")', () => {
    const { loading, listed } = listedNotesForOwner("Work");
    expect(listed.rows).toHaveLength(1);

    const ownerTwo = Notes.ownerChanged(listed, 2, "Phone");
    expect(ownerTwo.owner).toBe(2);
    expect(ownerTwo.rows).toEqual([]);
    expect(ownerTwo.folders).toEqual([]);
    expect(Notes.canListed(ownerTwo, loading.read.ticket, "Phone")).toBe(false);
    expect(Notes.inv(ownerTwo)).toBe(true);
  });

  it('cuts off in-flight writes and reads on Notes restart so late answers are rejected (spec/app/notes/index.md, "Story: Come back after a restart")', () => {
    const { listed } = listedNotesForOwner("Work");
    const writing = Notes.change(listed, { ...Notes.nothing, op: "Pin", note: 1, base: 1 }, false, "Owner").state;
    const ticket = writing.writing.id;
    expect(Notes.canChangeWritten(writing, ticket, "Phone")).toBe(true);

    const restarted = Notes.restart(writing, "Phone");
    expect(Notes.canChangeWritten(restarted, ticket, "Phone")).toBe(false);
    expect(restarted.writing.outcome).toBe("Unknown");
    expect(Notes.inv(restarted)).toBe(true);
  });

  it('opens a link note to visit or remove its source while blocking actions if the note changed (spec/app/notes/linkNote.md, "Story: Open a link note")', () => {
    const owned = LinkNote.ownerChanged(LinkNote.initial, 1, "Phone");
    expect(LinkNote.canOpenLink(owned, 1, 1, "Link", "FromPage", PAGE_SOURCE, false, "Owner")).toBe(true);
    const opened = LinkNote.openLink(owned, 1, 1, "Link", "FromPage", PAGE_SOURCE, false, "Owner");

    expect(LinkNote.canVisit(opened, 3, "Owner")).toBe(true);
    expect(LinkNote.canVisit(opened, 99, "Owner")).toBe(false);
    const visited = LinkNote.visit(opened, 3, "Owner");
    expect(visited.state.showing).toBe(false);
    expect(visited.out).toEqual([{ tag: "Visits", page: 9 }]);

    const asked = LinkNote.askRemove(opened, "Owner");
    expect(LinkNote.canConfirmRemove(asked, "Owner")).toBe(true);
    const changed = LinkNote.noteRead(asked, 1, 2, "Phone");
    expect(changed.changed).toBe(true);
    expect(LinkNote.canConfirmRemove(changed, "Owner")).toBe(false);

    const confirmed = LinkNote.confirmRemove(asked, "Owner").state;
    const done = LinkNote.removed(confirmed, confirmed.removal.id, true, true, "Phone");
    expect(done.removal.outcome).toBe("Confirmed");
    expect(LinkNote.inv(done)).toBe(true);
  });

  it('unwinds link note review before dialog on Back and clears state on restart or owner change (spec/app/notes/linkNote.md, "Story: Leave a link note")', () => {
    const owned = LinkNote.ownerChanged(LinkNote.initial, 1, "Phone");
    const opened = LinkNote.openLink(owned, 1, 1, "Link", "FromPage", PAGE_SOURCE, false, "Owner");
    const asked = LinkNote.askRemove(opened, "Owner");

    const firstBack = LinkNote.back(asked);
    expect(firstBack.showing).toBe(true);
    expect(firstBack.review.showing).toBe(false);
    const secondBack = LinkNote.back(firstBack);
    expect(secondBack.showing).toBe(false);

    const restarted = LinkNote.restart(asked, "Phone");
    expect(restarted.showing).toBe(false);

    const switched = LinkNote.ownerChanged(asked, 2, "Phone");
    expect(switched.owner).toBe(2);
    expect(switched.showing).toBe(false);
    expect(LinkNote.inv(switched)).toBe(true);
  });

  it('requests microphone access before recording and offers Settings once denied (spec/app/notes/microphone.md, "Story: Allow the microphone for a voice note")', () => {
    const owned = Microphone.ownerChanged(Microphone.initial, 1, "Phone");
    expect(Microphone.canAsk(owned, true, 1, false, false, "Owner")).toBe(true);

    const asking = Microphone.ask(owned, true, 1, false, false, "Owner");
    expect(asking.state.asking).toBe(true);
    expect(asking.state.queued).toBe(true);

    const granted = Microphone.answered(asking.state, "Granted", true, false, "Phone").state;
    expect(granted.started).toBe(true);

    const denied = Microphone.answered(asking.state, "Denied", true, false, "Phone").state;
    expect(Microphone.canOpenSettings(denied, "Owner")).toBe(true);
    const settingsOut = Microphone.openSettings(denied, "Owner");
    expect(settingsOut.out).toEqual([{ tag: "OpensSettings" }]);
    expect(Microphone.inv(denied)).toBe(true);
  });

  it('drops a queued voice recording if the owner leaves Notes while Android asks for the microphone (spec/app/notes/microphone.md, "Story: Leave Notes while Android asks")', () => {
    const owned = Microphone.ownerChanged(Microphone.initial, 1, "Phone");
    const asking = Microphone.ask(owned, true, 1, false, false, "Owner").state;
    const leftWhileAsking = Microphone.left(asking);
    expect(leftWhileAsking.asking).toBe(true);
    expect(leftWhileAsking.queued).toBe(false);

    const answeredLate = Microphone.answered(leftWhileAsking, "Granted", true, false, "Phone").state;
    expect(answeredLate.started).toBe(false);

    const restarted = Microphone.restart(asking, "Phone");
    expect(restarted.asking).toBe(false);
    expect(restarted.queued).toBe(false);
    expect(Microphone.inv(restarted)).toBe(true);
  });

  it('validates note kinds, derived sources, source change marks, and calendar link helpers (spec/app/notes/note.md, "Story: Say what a note is")', () => {
    expect(NoteModel.derived("Written")).toBe(false);
    expect(NoteModel.derived("Recorded")).toBe(true);
    expect(NoteModel.sound(NoteModel.unlinked)).toBe(true);
    expect(NoteModel.sound(PAGE_SOURCE)).toBe(true);
    expect(NoteModel.fits("FromPage", "Link", PAGE_SOURCE)).toBe(true);
    expect(NoteModel.fits("Recorded", "Voice", NoteModel.unlinked)).toBe(false);
    expect(NoteModel.lawADerivedNoteCarriesItsSource("Recorded", "Voice", PAGE_SOURCE)).toBe(true);
    expect(NoteModel.unchanged(PAGE_SOURCE, 3)).toBe(true);
    expect(NoteModel.unchanged(PAGE_SOURCE, 4)).toBe(false);
    expect(NoteModel.lawAChangedSourceIsNeverTrusted(PAGE_SOURCE, 4)).toBe(true);
    expect(NoteModel.isOwner(1)).toBe(true);
    expect(NoteModel.isOwner(0)).toBe(false);
    expect(NoteModel.lawNothingOpensOverAnother("Owner", NoteModel.noRequest)).toBe(true);
  });

  it('lists read-only legacy notes and deleted entries and opens listed items safely (spec/app/notes/previous.md, "Story: Look at the notes from before")', () => {
    const owned = PreviousNotes.ownerChanged(PreviousNotes.initial, 1, "Phone");
    const found = PreviousNotes.previousFound(owned, true, "Phone");
    expect(PreviousNotes.canShow(found, false, "Owner")).toBe(true);

    const showing = PreviousNotes.show(found, false, "Owner").state;
    const listed = PreviousNotes.listed(
      showing,
      showing.read.ticket,
      true,
      [{ id: 5, kind: "Text" }],
      [{ id: 6, kind: "Checklist" }],
      "Phone",
    );
    expect(PreviousNotes.canOpenOld(listed, 6)).toBe(true);
    expect(PreviousNotes.canOpenOld(listed, 99)).toBe(false);
    const openedOld = PreviousNotes.openOld(listed, 6);
    expect(openedOld.old).toBe(6);

    const closedOld = PreviousNotes.closeOld(openedOld);
    expect(closedOld.old).toBe(0);
    expect(PreviousNotes.inv(closedOld)).toBe(true);
  });

  it('closes an old note before leaving previous notes and clears legacy state on owner change or restart (spec/app/notes/previous.md, "Story: Leave the notes from before")', () => {
    const owned = PreviousNotes.ownerChanged(PreviousNotes.initial, 1, "Phone");
    const found = PreviousNotes.previousFound(owned, true, "Phone");
    const showing = PreviousNotes.show(found, false, "Owner").state;
    const listed = PreviousNotes.listed(showing, showing.read.ticket, true, [{ id: 5, kind: "Text" }], [], "Phone");
    const opened = PreviousNotes.openOld(listed, 5);

    const backOnce = PreviousNotes.back(opened);
    expect(backOnce.old).toBe(0);
    expect(backOnce.showing).toBe(true);

    const backTwice = PreviousNotes.back(backOnce);
    expect(backTwice.showing).toBe(false);

    const switched = PreviousNotes.ownerChanged(opened, 2, "Phone");
    expect(switched.owner).toBe(2);
    expect(switched.earlier).toBe(false);
    expect(switched.olds).toEqual([]);

    const restarted = PreviousNotes.restart(opened, "Phone");
    expect(restarted.showing).toBe(false);
    expect(PreviousNotes.inv(restarted)).toBe(true);
  });

  it('keeps an active voice recording alive across leaving Notes and dismisses only the discard prompt on Back (spec/app/notes/recording.md, "Story: Leave Notes while recording")', () => {
    const owned = Recording.ownerChanged(Recording.initial, 1, "Phone").state;
    const started = Recording.start(owned, CLEAR_ROOM, true, 0, false, "Owner").state;
    const askedDiscard = Recording.askDiscard(started, started.take, true, "Owner");
    expect(Recording.canBack(askedDiscard)).toBe(true);

    const backed = Recording.back(askedDiscard);
    expect(backed.ask).toBe("NoAsk");
    expect(backed.phase).toBe("Recording");

    const leftRecording = Recording.left(askedDiscard);
    expect(leftRecording.ask).toBe("NoAsk");
    expect(leftRecording.phase).toBe("Recording");
    expect(Recording.inv(leftRecording)).toBe(true);
  });

  it('isolates active recordings per owner and restores a returning owner unfinished take (spec/app/notes/recording.md, "Story: Another owner never hears my recording")', () => {
    const ownerOne = Recording.ownerChanged(Recording.initial, 1, "Phone").state;
    const started = Recording.start(ownerOne, CLEAR_ROOM, true, 0, false, "Owner").state;
    expect(started.phase).toBe("Recording");

    const ownerTwo = Recording.ownerChanged(started, 2, "Phone").state;
    expect(ownerTwo.owner).toBe(2);
    expect(ownerTwo.phase).toBe("Idle");
    expect(Recording.unfinished(ownerTwo)).toBe(false);

    expect(Recording.canTakeFound(ownerTwo, 4, 2, true, false, "Phone")).toBe(true);
    const recovered = Recording.takeFound(ownerTwo, 4, 2, true, false, "Phone");
    expect(recovered.recovered).toBe(true);
    expect(recovered.owner).toBe(2);
    expect(recovered.kept).toBe(2);
    expect(Recording.inv(recovered)).toBe(true);
  });

  it('imports text, exports notes, rescues unreadable drafts, and reports clear transfer notices (spec/app/notes/transfer.md, "Story: Import and export a text file")', () => {
    const owned = Transfer.ownerChanged(Transfer.initial, 1, "Phone");
    expect(Transfer.canImportText(owned, true, "Owner")).toBe(true);

    const importing = Transfer.importText(owned, true, "Owner").state;
    const picked = Transfer.picked(importing, importing.pick.ticket, "Picked", "Phone").state;
    const done = Transfer.written(picked, picked.writing.id, true, true, "Phone").state;
    expect(done.notice).toBe("Done");
    expect(done.last).toBe("Importing");

    const dismissed = Transfer.dismiss(done, "Owner");
    expect(dismissed.notice).toBe("Quiet");

    const exporting = Transfer.exportNote(dismissed, 1, 2, "Owner").state;
    const refused = Transfer.picked(exporting, exporting.pick.ticket, "Refused", "Phone").state;
    expect(refused.notice).toBe("NoAccess");

    const rescuing = Transfer.rescueDraft(Transfer.dismiss(refused, "Owner"), 1, true, "Owner").state;
    const pickedRescue = Transfer.picked(rescuing, rescuing.pick.ticket, "Picked", "Phone").state;
    const rescueDone = Transfer.written(pickedRescue, pickedRescue.writing.id, true, true, "Phone").state;
    expect(rescueDone.notice).toBe("Done");
    expect(rescueDone.last).toBe("Rescuing");
    expect(Transfer.inv(rescueDone)).toBe(true);
  });

  it('drops stale picker answers after leaving Notes, restart, or owner change (spec/app/notes/transfer.md, "Story: Leave Notes while the picker is open")', () => {
    const owned = Transfer.ownerChanged(Transfer.initial, 1, "Phone");
    const importing = Transfer.importText(owned, true, "Owner").state;
    const pickTicket = importing.pick.ticket;

    const leftPicker = Transfer.left(importing);
    expect(Transfer.canPicked(leftPicker, pickTicket, "Phone")).toBe(false);

    const restarted = Transfer.restart(importing, "Phone");
    expect(Transfer.canPicked(restarted, pickTicket, "Phone")).toBe(false);

    const switched = Transfer.ownerChanged(importing, 2, "Phone");
    expect(switched.owner).toBe(2);
    expect(Transfer.canPicked(switched, pickTicket, "Phone")).toBe(false);
    expect(Transfer.inv(switched)).toBe(true);
  });

  it('requires owner confirmation before erasing or emptying notes and sweeps expired entries (spec/app/notes/trash.md, "Story: Erase for good")', () => {
    const listed = openListedTrash(1);

    expect(NotesTrash.canAskErase(listed, 1, "Agent")).toBe(false);
    expect(NotesTrash.canAskErase(listed, 1, "Owner")).toBe(true);
    const asked = NotesTrash.askErase(listed, 1, "Owner");
    expect(NotesTrash.canConfirm(asked, false, "Owner")).toBe(false);
    expect(NotesTrash.canConfirm(asked, true, "Owner")).toBe(true);

    const confirmed = NotesTrash.confirm(asked, 2_000, true, "Owner").state;
    const kept = NotesTrash.kept(confirmed, confirmed.attempt.id, true, "Phone").state;
    const finished = NotesTrash.finished(kept, kept.attempt.id, "Done", 1, "Phone").state;
    expect(finished.attempt.outcome).toBe("Confirmed");
    expect(NotesTrash.inv(finished)).toBe(true);
  });

  it('remembers interrupted trash actions as unknown on restart without repeating them (spec/app/notes/trash.md, "Story: Stay honest when an action is cut off")', () => {
    const listed = openListedTrash(2);
    const asked = NotesTrash.askErase(listed, 2, "Owner");
    const confirmed = NotesTrash.confirm(asked, 2_000, true, "Owner").state;
    const sent = NotesTrash.kept(confirmed, confirmed.attempt.id, true, "Phone").state;

    const restarted = NotesTrash.restart(sent, "Phone");
    expect(restarted.unsure).toBe(true);
    expect(restarted.attempt.outcome).toBe("Unknown");
    expect(NotesTrash.canFinished(restarted, sent.attempt.id, "Done", 1, "Phone")).toBe(false);
    expect(NotesTrash.inv(restarted)).toBe(true);
  });

  it('closes Recently deleted layers one by one on Back and all at once when leaving Notes (spec/app/notes/trash.md, "Story: Leave Recently deleted")', () => {
    const listed = openListedTrash(3);
    const opened = NotesTrash.openEntry(listed, 3);
    const asked = NotesTrash.askErase(opened, 3, "Owner");
    expect(NotesTrash.layers(asked)).toBe(3);

    const stepOne = NotesTrash.back(asked);
    expect(NotesTrash.layers(stepOne)).toBe(2);
    const stepTwo = NotesTrash.back(stepOne);
    expect(NotesTrash.layers(stepTwo)).toBe(1);
    const stepThree = NotesTrash.back(stepTwo);
    expect(NotesTrash.layers(stepThree)).toBe(0);

    const leftAll = NotesTrash.left(asked);
    expect(NotesTrash.layers(leftAll)).toBe(0);
    expect(NotesTrash.inv(leftAll)).toBe(true);
  });

  it('wipes Recently deleted entries, prompts, and views when another owner signs in (spec/app/notes/trash.md, "Story: Another owner never sees my deleted notes")', () => {
    const listed = openListedTrash(4);

    const ownerTwo = NotesTrash.ownerChanged(listed, 2, "Phone");
    expect(ownerTwo.owner).toBe(2);
    expect(ownerTwo.showing).toBe(false);
    expect(ownerTwo.entries).toEqual([]);
    expect(NotesTrash.inv(ownerTwo)).toBe(true);
  });

  it('plays a voice note within its written segments, stops playback, and reports play or stop trouble (spec/app/notes/voice.md, "Story: Listen to a voice note")', () => {
    const owned = VoiceNote.ownerChanged(VoiceNote.initial, 1, "Phone").state;
    const opened = VoiceNote.openVoice(owned, 1, 1, 3, 2, 0, false, NoteModel.noRequest, "Owner");
    expect(VoiceNote.canPlay(opened, 0, "Owner")).toBe(true);
    expect(VoiceNote.canPlay(opened, 2, "Owner")).toBe(true);
    expect(VoiceNote.canPlay(opened, 3, "Owner")).toBe(false);

    const playing = VoiceNote.play(opened, 1, "Owner").state;
    expect(playing.play.status).toBe("Loading");
    expect(VoiceNote.canStopPlaying(playing, "Owner")).toBe(true);

    const stopping = VoiceNote.stopPlaying(playing, "Owner").state;
    const unconfirmedStop = VoiceNote.halted(stopping, stopping.play.ticket, false, "Phone");
    expect(unconfirmedStop.unconfirmed).toBe(true);

    const failedPlay = VoiceNote.played(playing, playing.play.ticket, false, "Phone");
    expect(failedPlay.play.status).toBe("Failed");
    expect(VoiceNote.inv(failedPlay)).toBe(true);
  });

  it('clears an open voice note and halts playback when another owner signs in (spec/app/notes/voice.md, "Story: Another owner never hears my voice notes")', () => {
    const ownerOne = VoiceNote.ownerChanged(VoiceNote.initial, 1, "Phone").state;
    const opened = VoiceNote.openVoice(ownerOne, 2, 1, 2, 2, 0, false, NoteModel.noRequest, "Owner");
    const playing = VoiceNote.play(opened, 0, "Owner").state;

    const ownerTwo = VoiceNote.ownerChanged(playing, 2, "Phone");
    expect(ownerTwo.state.owner).toBe(2);
    expect(ownerTwo.state.note).toBe(0);
    expect(ownerTwo.state.showing).toBe(false);
    expect(ownerTwo.state.halting).toBe(true);
    expect(ownerTwo.out.length).toBeGreaterThan(0);

    const stopped = VoiceNote.halted(ownerTwo.state, playing.play.ticket, true, "Phone");
    expect(VoiceNote.silent(stopped)).toBe(true);
    expect(VoiceNote.inv(stopped)).toBe(true);
  });

  it('marks an in-flight voice note write cut off on restart so late answers are rejected (spec/app/notes/voice.md, "Story: Come back to a voice note after a restart")', () => {
    const owned = VoiceNote.ownerChanged(VoiceNote.initial, 1, "Phone").state;
    const opened = VoiceNote.openVoice(owned, 2, 1, 2, 2, 0, false, NoteModel.noRequest, "Owner");
    const pinning = VoiceNote.setPinned(opened, true, "Owner").state;
    const writeId = pinning.writing.id;
    expect(VoiceNote.canWritten(pinning, writeId, true, 2, "Phone")).toBe(true);

    const restarted = VoiceNote.restart(pinning, "Phone");
    expect(restarted.showing).toBe(false);
    expect(restarted.writing.outcome).toBe("Unknown");
    expect(VoiceNote.canWritten(restarted, writeId, true, 2, "Phone")).toBe(false);
    expect(VoiceNote.inv(restarted)).toBe(true);
  });

  it('erases a voice recording only with its gone, unshared note and asks the owner when ambiguous (spec/app/notes/voiceDeletion.md, "Story: Finish deleting a voice note for good")', () => {
    expect(VoiceDeletion.lawARecordingIsErasedOnlyWithItsNote("Gone", true, true, false, "Removed", false, true)).toBe(true);
    expect(VoiceDeletion.lawAChangedNoteIsReviewed(true, true, false, "NoReceipt", false, true)).toBe(true);
    expect(VoiceDeletion.lawANoteIsDeletedOnlyAsTheOwnerConfirmed("Standing", true, true, false, "NoReceipt", false, false)).toBe(true);
    expect(VoiceDeletion.safeToErase({ fate: "Gone", known: true, owned: true, shared: false })).toBe(true);
    expect(VoiceDeletion.safeToErase({ fate: "Gone", known: true, owned: true, shared: true })).toBe(false);

    const owned = VoiceDeletion.ownerChanged(VoiceDeletion.initial, 1, "Phone");
    const afterRestart = VoiceDeletion.restart(owned, "Phone");
    const found = VoiceDeletion.found(afterRestart, 1, 7, 1, true, false, "Phone");
    const claimed = VoiceDeletion.claim(found, true, "Phone").state;
    const inspected = VoiceDeletion.inspected(
      claimed,
      claimed.look.ticket,
      true,
      "Gone",
      true,
      true,
      true,
      "Removed",
      false,
      "Phone",
    ).state;
    expect(inspected.stage).toBe("Acting");
    expect(inspected.plan).toBe("EraseRecording");

    const finished = VoiceDeletion.planDone(inspected, inspected.attempt.id, true, true, "Phone").state;
    expect(finished.stage).toBe("Free");
    expect(VoiceDeletion.inv(finished)).toBe(true);

    const ambiguous = VoiceDeletion.inspected(
      claimed,
      claimed.look.ticket,
      true,
      "Gone",
      true,
      true,
      false,
      "Removed",
      false,
      "Phone",
    ).state;
    expect(ambiguous.stage).toBe("Asking");
    expect(VoiceDeletion.inv(ambiguous)).toBe(true);
  });

  it('increments recovery process on restart and clears pending recovery rows for another owner (spec/app/notes/voiceDeletion.md, "Story: Restart, and another owner")', () => {
    const owned = VoiceDeletion.ownerChanged(VoiceDeletion.initial, 1, "Phone");
    const runTwo = VoiceDeletion.restart(owned, "Phone");
    expect(runTwo.process).toBe(owned.process + 1);

    const found = VoiceDeletion.found(runTwo, 1, 7, owned.process, true, false, "Phone");
    const claimed = VoiceDeletion.claim(found, true, "Phone").state;
    const lookTicket = claimed.look.ticket;

    const runThree = VoiceDeletion.restart(claimed, "Phone");
    expect(runThree.process).toBe(runTwo.process + 1);
    expect(VoiceDeletion.canInspected(runThree, lookTicket, "Phone")).toBe(false);

    const switched = VoiceDeletion.ownerChanged(claimed, 2, "Phone");
    expect(switched.owner).toBe(2);
    expect(switched.stage).toBe("Free");
    expect(VoiceDeletion.inv(switched)).toBe(true);
  });
});
