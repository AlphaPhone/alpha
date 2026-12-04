import { describe, expect, it } from "vitest";
import * as Photos from "../gen/app__photos.ts";
import * as PhotoActor from "../gen/app__photos__actor.ts";

describe("Photos story specifications", () => {
  it('traces photo operations by actor and flags recorded or sent attempts as busy (spec/app/photos/actor.md, "Story: Know who did what")', () => {
    const actors: readonly PhotoActor.Actor[] = ["Owner", "Agent", "Phone"];
    expect(actors).toHaveLength(3);
    expect(PhotoActor.busy({ id: 1, outcome: "Planned" })).toBe(false);
    expect(PhotoActor.busy({ id: 1, outcome: "Recorded" })).toBe(true);
    expect(PhotoActor.busy({ id: 1, outcome: "Sent" })).toBe(true);
    expect(PhotoActor.busy({ id: 1, outcome: "Confirmed" })).toBe(false);
    expect(PhotoActor.busy({ id: 1, outcome: "Refused" })).toBe(false);
    expect(PhotoActor.busy({ id: 1, outcome: "Unknown" })).toBe(false);
  });

  it('admits on-device text scanning of an owner-selected photo without saving unless explicitly requested (spec/app/photos/index.md, "Story: Scan text from a selected image")', () => {
    expect(Photos.lawPhotoScanWritesNothingWithoutExplicitSave(true, true)).toBe(true);
    expect(Photos.lawPhotoScanWritesNothingWithoutExplicitSave(false, true)).toBe(true);
    expect(Photos.photoImageScanAdmitted(true, true, false)).toBe(true);
    expect(Photos.photoImageScanAdmitted(false, true, false)).toBe(false);
    expect(Photos.photoImageScanAdmitted(true, false, false)).toBe(false);
    expect(Photos.photoScanSavesAnything(false)).toBe(false);
    expect(Photos.photoScanSavesAnything(true)).toBe(true);
  });

  it('gates browser image selection by owner, allowed MIME types, and 16 MiB size cap (spec/app/photos/index.md, "Story: Choose an image in the browser")', () => {
    expect(Photos.chooserMaxBytes).toBe(16_777_216);
    expect(Photos.chooserTakes("image/jpeg", 1024)).toBe(true);
    expect(Photos.chooserTakes("image/png", Photos.chooserMaxBytes)).toBe(true);
    expect(Photos.chooserTakes("image/webp", 4096)).toBe(true);
    expect(Photos.chooserTakes("image/gif", 1024)).toBe(false);
    expect(Photos.chooserTakes("image/jpeg", 0)).toBe(false);
    expect(Photos.chooserTakes("image/jpeg", Photos.chooserMaxBytes + 1)).toBe(false);

    expect(Photos.canOpenImageChoice(Photos.initial, false, "Owner")).toBe(false);
    expect(Photos.canOpenImageChoice(Photos.initial, true, "Agent")).toBe(false);
    expect(Photos.canOpenImageChoice(Photos.initial, true, "Owner")).toBe(true);

    const opened = Photos.openImageChoice(Photos.initial, true, "Owner");
    expect(opened.choosingImage).toBe(true);
    expect(Photos.inv(opened)).toBe(true);

    expect(Photos.canCloseImageChoice(opened, opened.imageChoice, "Owner")).toBe(true);
    const closed = Photos.closeImageChoice(opened, opened.imageChoice, "Owner");
    expect(closed.choosingImage).toBe(false);
    expect(Photos.inv(closed)).toBe(true);
  });

  it('lists Alpha-captured photos even before library access is granted while excluding foreign rows (spec/app/photos/index.md, "Story: See what Alpha took without library access")', () => {
    const reported = Photos.accessIs(Photos.initial, "Unasked", false, "Phone").state;
    expect(reported.library.status).toBe("Loading");

    const listedOwn = Photos.listed(
      reported,
      reported.library.ticket,
      true,
      [1, 2],
      [1, 2],
      [],
      0,
      1,
      false,
      [],
      "Phone",
    ).state;
    expect(listedOwn.rows).toEqual([1, 2]);
    expect(listedOwn.mine).toEqual([1, 2]);
    expect(Photos.alwaysOnlyOwnWithoutAccess(listedOwn)).toBe(true);
    expect(Photos.inv(listedOwn)).toBe(true);
  });

  it('restricts lock-screen secure viewing strictly to photos captured in that session (spec/app/photos/index.md, "Story: Look at what I just took on the lock screen")', () => {
    const hidden = Photos.hideView(Photos.initial, "Phone");
    expect(Photos.canShowView(hidden, true, [11, 12], "Phone")).toBe(true);
    const secureView = Photos.showView(hidden, true, [11, 12], "Phone").state;
    expect(secureView.secure).toBe(true);
    expect(secureView.only).toEqual([11, 12]);
    expect(Photos.canOpenImageChoice(secureView, true, "Owner")).toBe(false);

    const listedSession = Photos.listed(
      secureView,
      secureView.library.ticket,
      true,
      [11],
      [11],
      [],
      0,
      1,
      false,
      [],
      "Phone",
    ).state;
    expect(listedSession.rows).toEqual([11]);
    expect(Photos.alwaysTheLockScreenListsOnlyItsSession(listedSession)).toBe(true);
    expect(Photos.inv(listedSession)).toBe(true);
  });

  it('scopes album dialogs and writes to the viewed album or selected photos and handles write completion (spec/app/photos/index.md, "Story: Change albums from what I am looking at")', () => {
    const granted = Photos.accessIs(Photos.initial, "Granted", true, "Phone").state;
    const loadedLibrary = Photos.listed(
      granted,
      granted.library.ticket,
      true,
      [1, 2],
      [1],
      [],
      0,
      1,
      false,
      [10],
      "Phone",
    ).state;

    const selecting = Photos.startSelect(loadedLibrary, "Owner");
    const picked = Photos.toggle(selecting, 1, "Owner");
    expect(Photos.canChooseAlbum(picked, "Agent")).toBe(false);
    expect(Photos.canChooseAlbum(picked, "Owner")).toBe(true);

    const choosing = Photos.chooseAlbum(picked, "Owner").state;
    expect(choosing.shelf.dialog).toBe("ChooseAlbum");

    const adding = Photos.addTo(choosing, 10, "Owner");
    expect(adding.state.shelf.change).toBe("Add");
    expect(adding.state.shelf.write.outcome).toBe("Sent");

    const finishedAdd = Photos.albumWritten(adding.state, adding.state.shelf.write.id, true, true, "Phone").state;
    expect(finishedAdd.shelf.write.outcome).toBe("Confirmed");
    expect(Photos.inv(finishedAdd)).toBe(true);

    const onAlbums = Photos.showTab(loadedLibrary, "Albums", "Owner").state;
    const albumsLoaded = Photos.listed(
      onAlbums,
      onAlbums.library.ticket,
      true,
      [10],
      [],
      [],
      0,
      2,
      false,
      [10],
      "Phone",
    ).state;
    expect(Photos.canNewAlbum(albumsLoaded, "Owner")).toBe(true);
    const newDialog = Photos.newAlbum(albumsLoaded, "Owner");
    expect(newDialog.shelf.dialog).toBe("NewAlbum");
    expect(Photos.canCloseDialog(newDialog, "Owner")).toBe(true);
    const dismissed = Photos.closeDialog(newDialog, "Owner");
    expect(dismissed.shelf.dialog).toBe("NoDialog");
    expect(Photos.inv(dismissed)).toBe(true);
  });
});
