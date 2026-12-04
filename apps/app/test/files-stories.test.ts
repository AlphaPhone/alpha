import { describe, expect, it } from "vitest";
import * as Correction from "../gen/app__files__correction.ts";
import * as Destination from "../gen/app__files__destination.ts";
import * as Preview from "../gen/app__files__preview.ts";
import * as Scan from "../gen/app__files__scan.ts";
import * as ScanDraft from "../gen/app__files__scanDraft.ts";
import * as ScanText from "../gen/app__files__scanText.ts";
import * as FileSearch from "../gen/app__files__search.ts";
import type * as Shared from "../gen/app__files__shared.ts";
import * as FileTrash from "../gen/app__files__trash.ts";

const SAMPLE_FOLDER_ITEM: Shared.Item = {
  id: 4,
  name: "Receipts",
  revision: 100,
  kind: "Folder",
  volume: 1,
  bytes: 0,
  children: 2,
};

const SAMPLE_IMAGE_ITEM: Shared.Item = {
  id: 9,
  name: "board.png",
  revision: 250,
  kind: "Image",
  volume: 1,
  bytes: 8192,
  children: 0,
};

function openFreshDocumentScan() {
  const started = Scan.start(Scan.initial, "Owner").state;
  const loaded = Scan.loaded(started, started.keeping.loading.ticket, true, true, 0, [], "Phone");
  return Scan.add(loaded, 1, 0, true, "Phone");
}

describe("Files story specifications", () => {
  // spec/app/files/correction.md, "Story: Correct a page's edges"
  it("detects page edges on open, requires an updated outline after corner drag, and reports draw failure", () => {
    expect(Correction.canBegin(Correction.initial, 1, "Phone")).toBe(false);
    const begun = Correction.begin(Correction.initial, 1, "Owner");
    expect(begun.out).toEqual([{ tag: "Outline", image: 1, revision: 1, detect: true }]);
    expect(Correction.canUseCorrection(begun.state, "Owner")).toBe(false);

    const failed = Correction.outlined(begun.state, 1, false, "Phone");
    expect(failed.failed).toBe(true);
    expect(Correction.canTryAgain(failed, "Owner")).toBe(true);
    const retried = Correction.tryAgain(failed, "Owner");
    expect(retried.out).toEqual([{ tag: "Outline", image: 1, revision: 2, detect: false }]);

    const drawn = Correction.outlined(retried.state, 2, true, "Phone");
    expect(Correction.canUseCorrection(drawn, "Owner")).toBe(true);

    const moved = Correction.moveCorner(drawn, "Owner");
    expect(Correction.canUseCorrection(moved.state, "Owner")).toBe(false);
    const redrawn = Correction.outlined(moved.state, moved.state.edges.revision, true, "Phone");
    const applied = Correction.useCorrection(redrawn, "Owner");
    expect(applied.out).toEqual([{ tag: "Corrected", image: 1 }]);
    expect(applied.state.image).toBe(0);
    expect(Correction.inv(applied.state)).toBe(true);

    const restarted = Correction.restart(drawn, "Phone");
    expect(restarted.image).toBe(0);
    expect(Correction.inv(restarted)).toBe(true);
  });

  it('tracks destination folder trail, loading/failure/empty states, and reviewed target place (spec/app/files/destination.md, "Story: Choose a destination")', () => {
    expect(Destination.canGo(Destination.initial, [0])).toBe(false);
    expect(Destination.canGo(Destination.initial, [1, 4])).toBe(true);

    const loading = Destination.go(Destination.initial, [1, 4]);
    expect(loading.open).toBe(true);
    expect(loading.reading.status).toBe("Loading");
    expect(Destination.ready(loading)).toBe(false);

    const failed = Destination.read(loading, loading.reading.ticket, false, []);
    expect(failed.reading.status).toBe("Failed");
    expect(Destination.ready(failed)).toBe(false);

    const retry = Destination.go(failed, [1, 4]);
    const loaded = Destination.read(retry, retry.reading.ticket, true, [SAMPLE_FOLDER_ITEM, SAMPLE_IMAGE_ITEM]);
    expect(Destination.ready(loaded)).toBe(true);
    expect(Destination.here(loaded)).toBe(4);
    expect(Destination.above(loaded)).toEqual([1]);
    expect(Destination.place(loaded)).toEqual({
      folder: 4,
      path: [1],
      names: ["Receipts", "board.png"],
    });

    const closed = Destination.close(loaded);
    expect(closed.open).toBe(false);
    expect(Destination.inv(closed)).toBe(true);
  });

  it('reports lost file access, clears stale preview content, and offers re-selection to the owner (spec/app/files/preview.md, "Story: Get a file back when access was lost")', () => {
    const shown = Preview.show(Preview.initial, 5, "Photo", 2, [], "Owner").state;
    const loaded = Preview.contentRead(shown, shown.content.ticket, true, 1, "Fine", false, "Phone").state;
    expect(Preview.usable(loaded)).toBe(true);
    expect(Preview.canLost(loaded, "Owner")).toBe(false);
    expect(Preview.canLost(loaded, "Phone")).toBe(true);

    const lost = Preview.lost(loaded, "Phone");
    expect(lost.state.reachable).toBe(false);
    expect(Preview.tells(lost.out, 5)).toBe(true);
    expect(Preview.canSelectAgain(lost.state, "Owner")).toBe(true);

    const reselect = Preview.selectAgain(lost.state, "Owner");
    expect(reselect.out).toEqual([{ tag: "SelectAgain", item: 5 }]);
    expect(Preview.inv(reselect.state)).toBe(true);
  });

  it('closes an open preview cleanly on restart and blocks late email handoff answers (spec/app/files/preview.md, "Story: Come back to a preview after a restart")', () => {
    const shown = Preview.show(Preview.initial, 8, "Pdf", 3, [], "Owner").state;
    const loaded = Preview.contentRead(shown, shown.content.ticket, true, 4, "Fine", false, "Phone").state;
    const handingOff = Preview.useInEmail(loaded, 1, "Owner").state;
    const attemptId = handingOff.attempt.id;
    expect(Preview.canAnswered(handingOff, attemptId, "Phone")).toBe(true);

    const restarted = Preview.restart(handingOff, "Phone");
    expect(Preview.showing(restarted.state)).toBe(false);
    expect(Preview.canAnswered(restarted.state, attemptId, "Phone")).toBe(false);
    expect(Preview.inv(restarted.state)).toBe(true);
  });

  it('recognizes page text on device, supports text edits, copy, link review, and event suggestion (spec/app/files/scan.md, "Story: Read and correct the text on a page")', () => {
    const scan = openFreshDocumentScan();
    expect(Scan.canRecognize(scan, 1, "Phone")).toBe(false);
    expect(Scan.canRecognize(scan, 1, "Owner")).toBe(true);

    const reading = Scan.recognize(scan, 1, "Owner");
    const recognized = Scan.recognized(reading.state, reading.state.text.reading.ticket, true, false, 2, "Phone");
    expect(Scan.canCopyText(recognized, 1, "Owner")).toBe(true);
    const copied = Scan.copyText(recognized, 1, "Owner");
    expect(copied.out).toHaveLength(1);

    const edited = Scan.editText(recognized, 1, 1, "Owner");
    expect(Scan.pageOf(edited, 1).edits).toBe(1);
    expect(Scan.canReviewLinks(edited, 1, "Owner")).toBe(true);

    const reviewingLinks = Scan.reviewLinks(edited, 1, "Owner");
    expect(Scan.canOpenLink(reviewingLinks, 1, "Owner")).toBe(true);
    const opening = Scan.openLink(reviewingLinks, 1, "Owner").state;
    const opened = Scan.linkOpened(opening, opening.text.opening.id, true, "Phone");
    expect(opened.text.opening.outcome).toBe("Confirmed");

    const closedLinks = Scan.closeLinks(opened, "Owner");
    const suggesting = Scan.suggestEvent(closedLinks, 1, "Owner").state;
    const suggested = Scan.eventSuggested(suggesting, suggesting.text.event.ticket, true, true, "Phone");
    expect(suggested.text.found).toBe(true);
    expect(Scan.inv(suggested)).toBe(true);
  });

  it('saves scan drafts continuously and deletes them only when explicitly discarded by the owner (spec/app/files/scan.md, "Story: Keep the scan as I work")', () => {
    const scan = openFreshDocumentScan();
    expect(Scan.canSaveDraft(scan, "Owner")).toBe(true);
    const saving = Scan.saveDraft(scan, "Owner");
    const saved = Scan.draftSaved(saving.state, saving.state.keeping.saves, true, true, 1, "Phone");
    expect(saved.keeping.stored).toBe(true);
    expect(Scan.inv(saved)).toBe(true);

    expect(Scan.canDiscardDraft(saved, "Phone")).toBe(false);
    expect(Scan.canDiscardDraft(saved, "Owner")).toBe(true);
    const discarding = Scan.discardDraft(saved, "Owner");
    expect(discarding.state.pages).toEqual([]);
    const discarded = Scan.discarded(discarding.state, discarding.state.keeping.discard.id, true, true, "Phone");
    expect(discarded.keeping.discard.outcome).toBe("Confirmed");
    expect(Scan.inv(discarded)).toBe(true);
  });

  it('exports a scan PDF once, surfaces size errors, and saves camera photos to Photos once (spec/app/files/scan.md, "Story: Make the PDF, and keep the photo")', () => {
    const scan = openFreshDocumentScan();
    expect(Scan.canKeepPhoto(scan, 1, "Owner")).toBe(true);
    const keepingPhoto = Scan.keepPhoto(scan, 1, "Owner").state;
    const keptPhoto = Scan.kept(keepingPhoto, keepingPhoto.keep.id, true, true, "Phone");
    expect(keptPhoto.kept).toEqual([1]);
    expect(Scan.canKeepPhoto(keptPhoto, 1, "Owner")).toBe(false);

    expect(Scan.canExportPdf(keptPhoto, "Owner")).toBe(true);
    const exporting = Scan.exportPdf(keptPhoto, "Owner").state;
    expect(Scan.exporting(exporting)).toBe(true);

    const tooLarge = Scan.prepared(exporting, exporting.pdf.id, false, "TooLarge", "Phone").state;
    expect(tooLarge.problem).toBe("TooLarge");
    expect(Scan.canExportPdf(tooLarge, "Owner")).toBe(true);

    const exportingAgain = Scan.exportPdf(tooLarge, "Owner").state;
    const prepared = Scan.prepared(exportingAgain, exportingAgain.pdf.id, true, "NoProblem", "Phone").state;
    const exported = Scan.exported(prepared, prepared.pdf.id, true, true, "Phone").state;
    expect(exported.pdf.outcome).toBe("Confirmed");
    expect(exported.written).toEqual([[1]]);
    expect(Scan.inv(exported)).toBe(true);
  });

  it('stays open behind its own picker, closes when hidden otherwise, and clears in-flight work on restart (spec/app/files/scan.md, "Story: Leave the scan and come back")', () => {
    expect(Scan.lawTheScanStaysOpenOnlyBehindItsOwnPicker(true, false)).toBe(true);
    expect(Scan.lawTheScanStaysOpenOnlyBehindItsOwnPicker(false, false)).toBe(true);
    expect(Scan.lawAPagePickedBehindItsPickerIsAdded(2, true)).toBe(true);

    const scan = openFreshDocumentScan();
    const behindPicker = Scan.hidden(scan, true, "Phone");
    expect(behindPicker.open).toBe(true);

    const hiddenAway = Scan.hidden(scan, false, "Phone");
    expect(hiddenAway.open).toBe(false);

    const closed = Scan.close(scan, "Owner");
    expect(closed.open).toBe(false);

    const exporting = Scan.exportPdf(scan, "Owner").state;
    const restarted = Scan.restart(exporting, "Phone");
    expect(restarted.open).toBe(false);
    expect(Scan.canPrepared(restarted, exporting.pdf.id, "Phone")).toBe(false);
    expect(Scan.inv(restarted)).toBe(true);
  });

  it('tracks scan text reading, link review, calendar suggestion, and one-time note creation (spec/app/files/scanText.md, "Story: Use the text on my pages")', () => {
    const wordedPage: ScanDraft.Page = { image: 1, camera: true, text: 1, blank: false, edits: 0, links: 1 };
    expect(ScanText.worded(ScanDraft.noPage)).toBe(false);
    expect(ScanText.worded(wordedPage)).toBe(true);

    const asked = ScanText.recognize(ScanText.initial, 1);
    const failed = ScanText.recognized(asked, asked.reading.ticket, false);
    expect(failed.reading.status).toBe("Failed");

    const reviewed = ScanText.reviewLinks(failed, wordedPage);
    expect(ScanText.canOpenLink(reviewed, 1)).toBe(true);
    const opening = ScanText.openLink(reviewed, 1);
    const linkDone = ScanText.linkOpened(opening, opening.opening.id, true);
    expect(linkDone.opening.outcome).toBe("Confirmed");

    const suggesting = ScanText.suggest(linkDone, wordedPage);
    const suggested = ScanText.suggested(suggesting, suggesting.event.ticket, true, true);
    expect(suggested.found).toBe(true);

    expect(ScanText.canMakeNote(suggested, [wordedPage])).toBe(true);
    const makingNote = ScanText.makeNote(suggested, [wordedPage]);
    const noted = ScanText.noted(makingNote, makingNote.note.id, true, true);
    expect(noted.note.outcome).toBe("Confirmed");
    expect(ScanText.canMakeNote(noted, [wordedPage])).toBe(false);
    expect(ScanText.inv(noted)).toBe(true);
  });

  it('reports looking, found, empty, unfinished, and trouble filter states while following folder navigation (spec/app/files/search.md, "Story: Filter what I see")', () => {
    expect(FileSearch.finding(FileSearch.initial)).toBe("NoFilter");

    const imageFilter: FileSearch.Filter = { ...FileSearch.everything, kind: "Image", anyKind: false };
    const folderOne: FileSearch.Where = { trail: [1], inCategory: false, category: "Other" };
    const looking = FileSearch.searchFor(FileSearch.initial, imageFilter, folderOne, 0);
    expect(FileSearch.finding(looking)).toBe("Looking");

    const found = FileSearch.searched(looking, looking.query.ticket, true, true, [SAMPLE_IMAGE_ITEM]);
    expect(FileSearch.finding(found)).toBe("Found");
    expect(FileSearch.ofKind(imageFilter, SAMPLE_IMAGE_ITEM)).toBe(true);
    expect(FileSearch.inDates(imageFilter, SAMPLE_IMAGE_ITEM.revision)).toBe(true);

    const moved = FileSearch.follow(found, { trail: [1, 4], inCategory: false, category: "Other" });
    expect(FileSearch.finding(moved)).toBe("Looking");
    const unfinished = FileSearch.searched(moved, moved.query.ticket, true, false, []);
    expect(FileSearch.finding(unfinished)).toBe("Unfinished");

    const emptyRetry = FileSearch.follow(unfinished, folderOne);
    const empty = FileSearch.searched(emptyRetry, emptyRetry.query.ticket, true, true, []);
    expect(FileSearch.finding(empty)).toBe("Nothing");

    const failingRetry = FileSearch.follow(empty, { trail: [2], inCategory: false, category: "Other" });
    const trouble = FileSearch.searched(failingRetry, failingRetry.query.ticket, false, false, []);
    expect(FileSearch.finding(trouble)).toBe("Trouble");

    const cleared = FileSearch.clearFilter(trouble);
    expect(FileSearch.finding(cleared)).toBe("NoFilter");
    expect(FileSearch.inv(cleared)).toBe(true);
  });

  it('clears Trash dialogs and in-flight jobs on restart so nothing repeats or accepts stale answers (spec/app/files/trash.md, "Story: Come back to the Trash after a restart")', () => {
    const entry: FileTrash.Entry = { mark: 1, item: 9, name: "board.png", volume: 1, until: FileTrash.keptUntil(1_000) };
    expect(FileTrash.lawDaysLeftCountDownFromThirty(1_000, 1_000)).toBe(true);

    const entered = FileTrash.enter(FileTrash.initial, true, "Owner").state;
    const listed = FileTrash.listed(entered, entered.listing.ticket, true, [entry], 2_000, "Phone");
    const asked = FileTrash.askToErase(listed, entry, "Owner");
    const erasing = FileTrash.erase(asked, "Owner").state;
    const jobId = erasing.attempt.id;
    expect(FileTrash.canFinished(erasing, jobId, 5_000, "Phone")).toBe(true);

    const restarted = FileTrash.restart(erasing, "Phone");
    expect(restarted.open).toBe(false);
    expect(restarted.erasing.showing).toBe(false);
    expect(FileTrash.canFinished(restarted, jobId, 5_000, "Phone")).toBe(false);
    expect(FileTrash.inv(restarted)).toBe(true);
  });
});
