// @vitest-environment happy-dom
import { Effect } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import { Machine as Scan } from "../gen/app__files__scan.effect.vibe";
import {
  Machine as Library,
  alwaysOnlyOwnWithoutAccess,
  alwaysTheLockScreenListsOnlyItsSession,
  canChooseAlbum,
  canNewAlbum,
  canOpenImageChoice,
  chooserMaxBytes,
  chooserTakes,
  inv,
  lawPhotoScanWritesNothingWithoutExplicitSave,
  photoImageScanAdmitted,
  photoScanSavesAnything,
} from "../gen/app__photos.effect.vibe";
import * as PhotoActor from "../gen/app__photos__actor.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { photoAction as agentAsks } from "../src/photos/agent.vibe";
import { cameraBehind } from "../src/photos/area.vibe";
import { Catalog, reviewed, taken } from "../src/photos/catalog.vibe";
import photosArea from "../src/photos/index.tsx";
import { PhotoChooser, consumeImageChoice } from "../src/photos/photos.vibe";
import { photosTabs } from "../src/photos/places.vibe";
import { photoEmailAllowed, photoLook, photoMessageType } from "../src/photos/viewer.vibe";
import * as From from "../src/runtime/senders.auth.vibe";
import { button, closeAll, drawn, hardware, only, open, underAct, until } from "./alpha.tsx";
import { type Scene, scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

async function mountPhotos(configure?: (world: Scene) => void) {
  const world: Scene = { ...scene(), phone: true };
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  configure?.(world);
  const running = await open(world, only("home", "view:Photos", "notice"));
  await drawn(() => running.alpha.runtime.runPromise(Effect.gen(function* () {
    const shell = yield* Shell;
    if ((yield* shell.get()).trail.at(-1) !== "Photos") yield* shell.send({ type: "openView", view: "Photos" });
  })));
  const runtime = photosArea.runtime(running.alpha);
  await until(running.alpha, runtime, Library, (state) => state.library.status === "Loaded");
  return { ...running, world, runtime };
}

async function selectFirstPhoto(runtime: ReturnType<typeof photosArea.runtime>, openChooser = false) {
  await drawn(() => runtime.runPromise(Effect.gen(function* () {
    const library = yield* Library;
    const loaded = yield* library.get();
    yield* library.send({ type: "startSelect" }, From.owner);
    const firstRow = loaded.rows[0];
    if (firstRow !== undefined) yield* library.send({ type: "toggle", photo: firstRow }, From.owner);
    if (openChooser) yield* library.send({ type: "chooseAlbum" }, From.owner);
  })));
}

describe("Photos story specifications", () => {
  it('traces photo operations by actor and flags recorded or sent attempts as busy (spec/app/photos/actor.md, "Story: Know who did what")', async () => {
    const { alpha, runtime } = await mountPhotos();

    const agentReply = await runtime.runPromise(agentAsks({ type: "photos_filter" }));
    expect(agentReply).toEqual({ kind: "photos_filter", shown: 2, more: true });

    await selectFirstPhoto(runtime);
    await until(alpha, runtime, Library, (state) => state.selecting && state.selected.length === 1);

    const selected = await runtime.runPromise(Effect.flatMap(Library, (library) => library.get()));
    expect(canChooseAlbum(selected, "Agent")).toBe(false);
    expect(canChooseAlbum(selected, "Owner")).toBe(true);
    expect(PhotoActor.busy({ id: 1, outcome: "Planned" })).toBe(false);
    expect(PhotoActor.busy({ id: 1, outcome: "Recorded" })).toBe(true);
    expect(PhotoActor.busy({ id: 1, outcome: "Sent" })).toBe(true);
    expect(PhotoActor.busy({ id: 1, outcome: "Confirmed" })).toBe(false);
    expect(PhotoActor.busy({ id: 1, outcome: "Refused" })).toBe(false);
    expect(PhotoActor.busy({ id: 1, outcome: "Unknown" })).toBe(false);
  });

  it('admits on-device text scanning of an owner-selected photo without saving unless explicitly requested (spec/app/photos/index.md, "Story: Scan text from a selected image")', async () => {
    const { runtime, world } = await mountPhotos();

    const [scanState, begun, pendingBefore, finished, pendingAfter] = await runtime.runPromise(Effect.gen(function* () {
      const scan = yield* (yield* Scan).get();
      const chooser = yield* PhotoChooser;
      const started = yield* chooser.begin();
      const waiting = yield* chooser.pending();
      const ended = yield* chooser.finish();
      const settled = yield* chooser.pending();
      return [scan, started, waiting, ended, settled] as const;
    }));

    expect(scanState.open).toBe(false);
    expect(scanState.pages).toEqual([]);
    expect([begun, pendingBefore, finished, pendingAfter]).toEqual([true, true, true, false]);
    expect(world.photos.saves).toEqual([]);
    expect(world.files.calls.filter((call) => call !== "storageState")).toEqual([]);
    expect(lawPhotoScanWritesNothingWithoutExplicitSave(true, true)).toBe(true);
    expect(photoImageScanAdmitted(true, true, false)).toBe(true);
    expect(photoImageScanAdmitted(false, true, false)).toBe(false);
    expect(photoScanSavesAnything(false)).toBe(false);
    expect(photoScanSavesAnything(true)).toBe(true);
  });

  it('gates browser image selection by owner, allowed MIME types, and 16 MiB size cap (spec/app/photos/index.md, "Story: Choose an image in the browser")', async () => {
    const world: Scene = { ...scene(), phone: false };
    const { alpha } = await open(world, only("home", "view:Photos", "notice"));
    await drawn(() => alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Photos" }))));
    const runtime = photosArea.runtime(alpha);
    await until(alpha, runtime, Library, (state) => state.visible && state.library.status !== "Loading");

    const initial = await runtime.runPromise(Effect.flatMap(Library, (library) => library.get()));
    expect(canOpenImageChoice(initial, false, "Owner")).toBe(false);
    expect(canOpenImageChoice(initial, true, "Agent")).toBe(false);
    expect(canOpenImageChoice(initial, true, "Owner")).toBe(true);

    await drawn(() => runtime.runPromise(Effect.flatMap(Library, (library) => library.send({ type: "openImageChoice", browser: true }, From.owner))));
    await until(alpha, runtime, Library, (state) => state.choosingImage);
    const opened = await runtime.runPromise(Effect.flatMap(Library, (library) => library.get()));
    expect(inv(opened)).toBe(true);

    const firstConsume = await runtime.runPromise(consumeImageChoice(opened.imageChoice));
    expect(firstConsume).toBe(true);
    const secondConsume = await runtime.runPromise(consumeImageChoice(opened.imageChoice));
    expect(secondConsume).toBe(false);
    await until(alpha, runtime, Library, (state) => !state.choosingImage);

    await drawn(() => runtime.runPromise(Effect.flatMap(Library, (library) => library.send({ type: "openImageChoice", browser: true }, From.owner))));
    await until(alpha, runtime, Library, (state) => state.choosingImage);
    await hardware("back");
    await until(alpha, runtime, Library, (state) => !state.choosingImage);

    expect(chooserMaxBytes).toBe(16_777_216);
    expect(chooserTakes("image/jpeg", 1024)).toBe(true);
    expect(chooserTakes("image/png", chooserMaxBytes)).toBe(true);
    expect(chooserTakes("image/webp", 4096)).toBe(true);
    expect(chooserTakes("image/gif", 1024)).toBe(false);
    expect(chooserTakes("image/jpeg", 0)).toBe(false);
    expect(chooserTakes("image/jpeg", chooserMaxBytes + 1)).toBe(false);
    expect(photoLook("Noir")).toBe("noir");
    expect(photoEmailAllowed(undefined)).toBe(false);
    expect(photoMessageType(undefined)).toBeUndefined();
  });

  it('lists Alpha-captured photos even before library access is granted while excluding foreign rows (spec/app/photos/index.md, "Story: See what Alpha took without library access")', async () => {
    const { runtime } = await mountPhotos((world) => {
      world.photos.access = { scope: "denied", images: "denied", videos: "denied" };
    });

    const [state, view] = await runtime.runPromise(Effect.gen(function* () {
      const library = yield* (yield* Library).get();
      const catalog = yield* (yield* Catalog).displayed();
      return [library, catalog] as const;
    }));

    expect(state.rows).toHaveLength(1);
    expect(state.mine).toEqual(state.rows);
    expect(alwaysOnlyOwnWithoutAccess(state)).toBe(true);
    expect(inv(state)).toBe(true);
    expect([Boolean(button("Camera.jpg")), Boolean(button("Park.jpg"))]).toEqual([true, false]);

    const firstId = state.rows[0];
    const row = firstId === undefined ? undefined : view.rows.get(firstId);
    expect(row).toBeDefined();
    if (row !== undefined) {
      expect(taken(row)).toBeGreaterThan(0);
      expect(reviewed(row)?.id).toBe("2");
    }
  });

  it('restricts lock-screen secure viewing strictly to photos captured in that session (spec/app/photos/index.md, "Story: Look at what I just took on the lock screen")', async () => {
    const { alpha, runtime } = await mountPhotos();

    const shellState = await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.get()));
    expect(cameraBehind(shellState)).toBe(false);
    expect(cameraBehind({ ...shellState, trail: ["Camera", "Photos"] })).toBe(true);

    await drawn(() => runtime.runPromise(Effect.gen(function* () {
      const cache = yield* Catalog;
      const [cameraRow] = yield* cache.lookup(["m:external_primary:i:2"]);
      const library = yield* Library;
      yield* library.send({ type: "hideView" }, From.phone);
      yield* library.send({ type: "showView", secure: true, only: cameraRow === undefined ? [] : [cameraRow] }, From.phone);
    })));
    await until(alpha, runtime, Library, (state) => state.secure && state.library.status === "Loaded");

    const secure = await runtime.runPromise(Effect.flatMap(Library, (library) => library.get()));
    expect(secure.secure).toBe(true);
    expect(secure.only).toHaveLength(1);
    expect(canOpenImageChoice(secure, true, "Owner")).toBe(false);
    expect(alwaysTheLockScreenListsOnlyItsSession(secure)).toBe(true);
    expect(inv(secure)).toBe(true);
    expect(document.body.textContent).toContain("Unlock to continue");
  });

  it('scopes album dialogs and writes to the viewed album or selected photos and handles write completion (spec/app/photos/index.md, "Story: Change albums from what I am looking at")', async () => {
    expect(photosTabs.get("photo-library")).toBe("Library");
    expect(photosTabs.get("albums")).toBe("Albums");

    const { alpha, runtime, world } = await mountPhotos((w) => {
      w.photos.albums.push({ id: "album-1", name: "Trips", revision: "1", count: 0, memberIds: [] });
      w.photos.changeAlbum = (change) => {
        if (change.operation !== "add") return Promise.reject(new Error("Unsupported album operation"));
        const album = w.photos.albums.find((entry) => entry.id === change.id);
        if (album === undefined) return Promise.reject(new Error("Album not found"));
        album.memberIds.push(change.mediaId);
        album.count = album.memberIds.length;
        album.revision = String(Number(album.revision) + 1);
        return Promise.resolve({ status: "saved", id: album.id, revision: album.revision });
      };
    });

    await drawn(() => runtime.runPromise(Effect.flatMap(Library, (library) => library.send({ type: "showTab", tab: "Albums" }, From.owner))));
    await until(alpha, runtime, Library, (state) => state.tab === "Albums" && state.library.status === "Loaded" && state.albums.length > 0);
    const onAlbums = await runtime.runPromise(Effect.flatMap(Library, (library) => library.get()));
    expect(canNewAlbum(onAlbums, "Owner")).toBe(true);

    await drawn(() => runtime.runPromise(Effect.flatMap(Library, (library) => library.send({ type: "newAlbum" }, From.owner))));
    await until(alpha, runtime, Library, (state) => state.shelf.dialog === "NewAlbum");
    await hardware("back");
    await until(alpha, runtime, Library, (state) => state.shelf.dialog === "NoDialog");

    const albumNumber = await runtime.runPromise(Effect.gen(function* () {
      const view = yield* (yield* Catalog).displayed();
      for (const [id, entry] of view.albums.entries()) {
        if (entry.title === "Trips") return id;
      }
      return undefined;
    }));
    expect(albumNumber).toBeDefined();

    await drawn(() => runtime.runPromise(Effect.flatMap(Library, (library) => library.send({ type: "showTab", tab: "Library" }, From.owner))));
    await until(alpha, runtime, Library, (state) => state.tab === "Library" && state.library.status === "Loaded" && state.rows.length > 0);

    await selectFirstPhoto(runtime, true);
    await until(alpha, runtime, Library, (state) => state.shelf.dialog === "ChooseAlbum" && state.library.status === "Loaded");

    if (albumNumber !== undefined) {
      await drawn(() => runtime.runPromise(Effect.flatMap(Library, (library) => library.send({ type: "addTo", album: albumNumber }, From.owner))));
      await until(alpha, runtime, Library, (state) => state.shelf.dialog === "NoDialog" && state.shelf.write.outcome === "Confirmed");
    }
    expect(world.photos.albums[0]?.memberIds.length).toBe(1);
    const settled = await runtime.runPromise(Effect.flatMap(Library, (library) => library.get()));
    expect(inv(settled)).toBe(true);
  });
});
