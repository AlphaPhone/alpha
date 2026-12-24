// @vitest-environment happy-dom
import { Effect } from "effect";
import { afterEach, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Library } from "../gen/app__photos.effect.vibe";
import { initial as initialViewer, Machine as Viewer } from "../gen/app__photos__viewer.effect.vibe";
import { Machine as Trash } from "../gen/app__photos__trash.effect.vibe";
import { Machine as Messages } from "../gen/app__messages.effect.vibe";
import { Machine as Adding } from "../gen/app__inbox__adding.effect.vibe";
import inbox from "../src/inbox/index.tsx";
import { Incoming } from "../src/inbox/adding.vibe";
import { Machine as MessageComposer } from "../gen/app__messages__composer.effect.vibe";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { Drafts as MessageDrafts } from "../src/messages/composer.vibe";
import { PhotosPort } from "../src/platform/index.vibe";
import { Catalog } from "../src/photos/catalog.vibe";
import photosArea from "../src/photos/index.tsx";
import { photoAction as agentAsks } from "../src/photos/agent.vibe";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import { headingOf } from "../src/runtime/dateHeading.ts";
import * as From from "../src/runtime/senders.auth.vibe";
import { button, closeAll, drawn, fill, hardware, later, only, open, openOver, press, readInboxFirst, underAct, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import { alsoPending, textReview } from "./fakes/text-review.ts";
import type { FixturePicture, PhotosScene } from "./fakes/photos.ts";
import { fakeWorld } from "./fakes/world.vibe";

underAct();
afterEach(closeAll);

const openPhotoMenu = (menuLabel = "Photo actions") => drawn(() => {
  const menu = button(menuLabel);
  if (!menu) throw new Error(`No ${menuLabel} menu`);
  menu.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowDown", bubbles: true }));
});

const photoAction = async (label: string, menuLabel = "Photo actions") => {
  await openPhotoMenu(menuLabel);
  await drawn(() => {
    const item = [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((option) => option.textContent === label);
    if (!item) throw new Error(`No ${label} photo action`);
    item.click();
  });
};

type Phone = ReturnType<typeof scene>;

async function mountPhotos(world: Phone) {
  const { alpha } = await open(world, only("home", "view:Photos", "notice"));
  await press("Photos");
  return { alpha, runtime: photosArea.runtime(alpha) };
}

/** Alpha on a phone that allows Photos every image, with `ready` done to its world first, and Photos open on the library: all three of its items listed when `whole`. */
async function photosOpen(ready: (world: Phone) => void, whole = false) {
  const world = { ...scene(), phone: true };
  world.photos.access = { scope: "full", images: "full", videos: "denied" };
  ready(world);
  const { alpha, runtime } = await mountPhotos(world);
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded");
  if (whole) {
    await press("Show more");
    await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.rows.length === 3);
  }
  return { world, alpha, runtime };
}

/** The phone carrying out `operation` on each item still at the revision asked and `changes` takes, as `status`, and answering any other as stale. */
function answering(world: Phone, operation: string, status: "favorited" | "restored", changes: (item: PhotosScene["rows"][number]) => boolean) {
  world.photos.changeMany = ({ operation: asked, items }) => {
    const outcomes = items.map(({ id, revision }) => {
      const item = world.photos.rows.find((row) => row.id === id && (row.mutationRevision ?? row.revision) === revision);
      if (item === undefined || asked !== operation || !changes(item)) return { id, status: "stale" as const };
      item.mutationRevision = `${operation}-${id}`;
      return { id, status, item };
    });
    return Promise.resolve({ status: outcomes.every((outcome) => outcome.status === status) ? "complete" : "partial", outcomes });
  };
}

it.each(["denied", "full"] as const)('Reject duplicate media identities with %s access and retry a corrected page (spec/app/photos/index.md, "Story: Browse the library")', async (scope) => {
  const world = { ...scene(), phone: true };
  world.photos.access = { scope, images: scope, videos: "denied" };
  const camera = world.photos.rows.find((item) => item.owned);
  if (!camera) throw new Error("The Camera album has no capture");
  const conflict = { ...camera, name: "Conflicting row.jpg", revision: "different-revision" };
  world.photos.rows.splice(0, world.photos.rows.length, camera, conflict);
  const { alpha, runtime } = await mountPhotos(world);
  await until(alpha, runtime, Library, (state) => state.library.status === "Failed");
  const catalog = await runtime.runPromise(Effect.flatMap(Catalog, (cache) => cache.displayed()));
  expect(catalog.rows.size).toBe(0);
  expect(button("Conflicting row.jpg")).toBeUndefined();

  conflict.id = scope === "full" ? "m:a0b1-c2d3:i:2" : "m:external_primary:i:4";
  conflict.name = "Another photo.jpg";
  expect(button("Try again")?.dataset.story).toBe('spec/app/photos/index.md, "Story: Browse the library"');
  await press("Try again", "retry");
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.rows.length === 2);
  expect(Boolean(button("Camera.jpg")) && Boolean(button("Another photo.jpg"))).toBe(true);
});

it('Discard a failed album refresh and retry the same album (spec/app/photos/index.md, "Story: Browse the library"; spec/app/photos/index.md, "Story: Select photos")', async () => {
  const { world, alpha, runtime } = await photosOpen(() => {});
  await press("Albums");
  await until(alpha, runtime, Library, (state) => state.tab === "Albums" && state.library.status === "Loaded");
  await press("Camera");
  await until(alpha, runtime, Library, (state) => state.album !== 0 && state.library.status === "Loaded");
  const album = runtime.runSync(Library.use((library) => library.get())).album;
  expect(button("Camera.jpg")).toBeDefined();
  await photoAction("Select", "Photos tools");
  await press("Select all");
  await until(alpha, runtime, Library, (state) => state.selected.length > 0);
  world.photos.listGate = () => Promise.reject(new Error("Album unavailable"));
  await drawn(() => world.photos.changed());
  await until(alpha, runtime, Library, (state) => state.library.status === "Failed");
  expect(runtime.runSync(Library.use((library) => library.get()))).toMatchObject({ album, rows: [], selecting: false, selected: [] });
  expect(button("Camera.jpg")).toBeUndefined();
  delete world.photos.listGate;
  await press("Try again");
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.album === album);
  expect(button("Camera.jpg")).toBeDefined();

  // spec/app/photos/index.md, "The phone can say its library is locked until the phone is unlocked"
  world.photos.albumList = () => Promise.reject(new Error("Album list unavailable"));
  await hardware("back");
  await until(alpha, runtime, Library, (state) => state.album === 0 && state.library.status === "Failed");
  world.photos.locked = true;
  await press("Try again");
  await until(alpha, runtime, Library, (state) => state.locked);
  expect(button("Try again")).toBeUndefined();
  const cleared = await runtime.runPromise(Effect.flatMap(Catalog, (cache) => cache.displayed()));
  expect([cleared.rows.size, cleared.albums.size]).toEqual([0, 0]);
});

it('Reject duplicate trashed identities before offering recovery (spec/app/photos/trash.md, "Story: See what I deleted")', async () => {
  const { world, alpha, runtime } = await photosOpen((phone) => {
    const camera = phone.photos.rows.find((item) => item.owned);
    if (!camera) throw new Error("The Camera album has no capture");
    camera.trashed = true;
    phone.photos.rows.push({ ...camera, name: "Conflicting row.jpg", revision: "different-revision" });
  });
  await press("Albums");
  await press("Recently deleted");
  await until(alpha, runtime, Trash, (bin) => bin.open && bin.read.status === "Failed" && bin.rows.length === 0);
  expect(world.photos.trashDeletions).toEqual([]);
  const catalog = await runtime.runPromise(Effect.flatMap(Catalog, (cache) => cache.displayed()));
  expect([...catalog.rows.values()].some(({ item }) => item.id === "m:external_primary:i:2")).toBe(false);

  world.photos.rows.pop();
  expect(button("Try again")?.dataset.story).toBe('spec/app/photos/trash.md, "Story: See what I deleted"');
  await press("Try again", "retry");
  await until(alpha, runtime, Trash, (bin) => bin.read.status === "Loaded" && bin.rows.length === 1);
  expect(button("Camera.jpg")).toBeDefined();
});

it("Allow Photos and browse the library (spec/app/photos/index.md, \"Story: Give Photos access\"; spec/app/photos/index.md, \"Story: Browse the library\"; spec/app/photos/index.md, \"Story: Select photos\"; spec/app/photos/viewer.md, \"Story: Look at a photo or video\"; spec/app/photos/viewer.md, \"Story: Edit a photo or trim a video\")", async () => {
  const world = { ...scene(), phone: true, now: 1795400000000 + 86_400_000 + 240_000 };
  const { alpha, runtime } = await mountPhotos(world);
  // spec/app/photos/index.md, "Story: See what Alpha took without library access"
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.rows.length === 1);
  expect([Boolean(button("Camera.jpg")), Boolean(button("Park.jpg"))]).toEqual([true, false]);

  expect(button("Allow access")?.dataset.story).toBe('spec/app/photos/index.md, "Story: Give Photos access"');
  await press("Allow access", "askAccess");
  // spec/kit/permission.md, "Story: Ask for access"
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.access.grant === "Granted");
  await press("Show more");
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.rows.length === 3);
  // spec/app/photos/index.md, "The owner, or the agent, narrows the Library to favourites, videos, or a search, without changing it": Android shows the Library when its host has no Photo Graph.
  // spec/app/photos/actor.md, "Story: Know who did what"
  expect(await runtime.runPromise(agentAsks({ type: "photos_filter" }))).toEqual({ kind: "photos_filter", shown: 3, more: false });
  // spec/app/photos/index.md, "Story: Browse the library"
  expect([...document.querySelectorAll("[data-alpha-app-scroll=photos] section h2")].map((heading) => heading.textContent)).toEqual(["Yesterday"]);
  expect([...document.querySelectorAll("[data-alpha-app-scroll=photos] section header")].map((header) => [header.querySelector("h2")?.textContent, header.querySelector("span")?.textContent]))
    .toEqual([["Yesterday", "3"]]);
  expect([...document.querySelectorAll('[aria-label="Photos sections"] button')].map((tab) => [tab.textContent, tab.querySelector("svg")?.classList.contains("lucide-images"), tab.querySelector("svg")?.classList.contains("lucide-folder")]))
    .toEqual([["Library", true, false], ["Albums", false, true]]);
  const localNoon = new Date(2026, 10, 24, 12).getTime();
  const captureDaysBack = (days: number) => new Date(2026, 10, 24 - days, 9).getTime();
  expect([0, 1, 3, 29, 30].map((days) => headingOf(captureDaysBack(days), localNoon))).toEqual(["Today", "Yesterday", "Sat, Nov 21", "Mon, Oct 26", "October 2026"]);
  expect(headingOf(new Date(2026, 11, 28, 9).getTime(), new Date(2027, 0, 10, 12).getTime())).toBe("Mon, Dec 28, 2026");
  expect(headingOf(new Date(2025, 9, 20, 9).getTime(), localNoon)).toBe("October 2025");
  expect(headingOf(new Date(2026, 9, 15, 9).getTime(), localNoon, true)).toBe("Thu, Oct 15, 2026");

  await photoAction("Select", "Photos tools");
  await press("Select all");
  await until(alpha, runtime, Library, (state) => state.selecting && state.selected.length === 3);
  await press("Deselect all");
  await until(alpha, runtime, Library, (state) => state.selecting && state.selected.length === 0);
  await drawn(() => expect(button("Delete")?.disabled).toBe(true));
  await press("Cancel selection");

  await press("Park.jpg");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded");
  await press("Next photo");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded" && state.read.ticket === 2);
  expect(world.photos.readCount).toBe(2);

  await press("Edit photo");
  await until(alpha, runtime, Viewer, (state) => state.editing && state.preview.showing);
  await press("Noir");
  await until(alpha, runtime, Viewer, (state) => state.edit.look === "Noir" && state.preview.showing);
  await press("Save copy");
  await until(alpha, runtime, Viewer, (state) => state.save.outcome === "Confirmed");
  expect([world.photos.saves, world.photos.rows.some((item) => item.name === "Camera.jpg")]).toEqual([["noir"], true]);

  // spec/app/photos/viewer.md, "The owner chooses to save a copy or, for a photo, to replace the original": the phone says a photo can be replaced as its editor opens, and not with a preview
  await until(alpha, runtime, Viewer, (state) => !state.editing && state.read.status === "Loaded");
  await press("Edit photo");
  await until(alpha, runtime, Viewer, (state) => state.editing && state.preview.showing);
  await press("Mono");
  await until(alpha, runtime, Viewer, (state) => state.edit.look === "Mono" && state.preview.showing);
  await press("Replace");
  await until(alpha, runtime, Viewer, (state) => state.replace);
  await drawn(() => { [...document.querySelectorAll<HTMLButtonElement>("button")].findLast((one) => one.textContent === "Replace")?.click(); });
  await until(alpha, runtime, Viewer, (state) => state.save.outcome === "Confirmed" && !state.editing && state.read.status === "Loaded");
  expect([world.photos.saves, world.photos.rows.filter((item) => item.revision.endsWith("-replaced")).length, world.photos.rows.length]).toEqual([["noir", "mono"], 1, 4]);

  // spec/app/photos/viewer.md, "The phone can refuse to edit the item, which closes the editor and says why"
  world.photos.beginEdit = () => Promise.reject(new Error("Animated images cannot be edited here"));
  await press("Edit photo");
  await until(alpha, runtime, Viewer, (state) => !state.editing && state.refusal === "Animated");

  await drawn(() => {
    world.photos.access = { scope: "denied", images: "denied", videos: "denied" };
    world.photos.changed();
  });
  await until(alpha, runtime, Library, (state) => state.access.grant === "Denied" && state.library.status === "Loaded" && state.rows.length === 2);
  await until(alpha, runtime, Viewer, (state) => state.open === 0);
  expect([Boolean(button("Camera.jpg")), Boolean(button("Park.jpg")), world.photos.promptCount]).toEqual([true, false, 1]);
  await hardware("back");
  await until(alpha, runtime, Library, (state) => !state.visible);
  // spec/app/photos/index.md, "The owner, or the agent, narrows the Library to favourites, videos, or a search, without changing it": with access granted again and asked from Home for the newest photo, Photos comes in front on its Library and opens the first item its grid lists
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  expect(await runtime.runPromise(agentAsks({ type: "photos_open", newest: true, kind: "image" }))).toEqual({ kind: "photos_open", opened: true });
  const [library, viewer] = await Promise.all([runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get())), runtime.runPromise(Effect.flatMap(Viewer, (machine) => machine.get()))]);
  expect([library.visible, library.tab, viewer.open === library.rows[0], viewer.read.status]).toEqual([true, "Library", true, "Loaded"]);
});

it('Make an album beside the phone\'s own albums (spec/app/photos/albums.md, "Story: Keep albums")', async () => {
  const { world, alpha, runtime } = await photosOpen((world) => {
    const [park] = world.photos.rows;
    if (park === undefined) throw new Error("The scene has no photo");
    const roll = Array.from({ length: 30 }, (_, at) => ({ ...park, id: `m:external_primary:i:${100 + at}`, name: `Roll ${at}.jpg`, date: park.date + at * 60_000 }));
    world.photos.rows.push(...roll);
    world.photos.albums.push({ id: "album-0", name: "Roll", revision: "1", count: 30, memberIds: roll.map(({ id }) => id) });
    world.photos.albums.push(...Array.from({ length: 22 }, (_, at) => ({ id: `album-${at + 1}`, name: `Trip ${at + 1}`, revision: "1", count: 0, memberIds: [] })));
  });
  await press("Albums");
  // spec/app/photos/index.md, "The albums the owner made are among the albums listed"
  await until(alpha, runtime, Library, (state) => state.tab === "Albums" && state.library.status === "Loaded" && state.made.length === 23 && state.albums.length > 23);
  // spec/app/photos/albums.md, "Each change comes from its own dialog, or from the agent's album the owner confirmed: a new album or a new name has 1 to 80 characters, a new album is made only while fewer than 24 are kept, Delete and Rename change the album named, and Add and Remove carry photos"
  await photoAction("New album", "Photos tools");
  await fill("Album name", "Trip 1");
  await press("Save");
  // spec/app/photos/albums.md, "An album change ends as the phone answers it; a refused one leaves its dialog open as it was, and any other closes it": the phone refuses a name it has, and the dialog says nothing changed
  await until(alpha, runtime, Library, (state) => state.shelf.write.outcome === "Refused" && state.shelf.dialog === "NewAlbum");
  await drawn(() => expect(document.body.textContent).toContain("Couldn’t change the album. Nothing was changed."));
  await fill("Album name", "Summer");
  await press("Save");
  await until(alpha, runtime, Library, (state) => state.shelf.write.outcome === "Confirmed" && state.shelf.dialog === "NoDialog" && state.library.status === "Loaded" && state.made.length === 24);
  expect(document.body.textContent).not.toContain("Couldn’t change the album");
  expect(world.photos.albums.at(-1)).toMatchObject({ name: "Summer", count: 0, memberIds: [] });
  await photoAction("New album", "Photos tools");
  await fill("Album name", "Autumn");
  await drawn(() => expect(button("Save")?.disabled).toBe(true));
  await hardware("back");
  await until(alpha, runtime, Library, (state) => state.shelf.dialog === "NoDialog");

  // spec/app/photos/index.md, "Story: Browse the library": an album of more items than the phone's page of 24 lists them all
  await press("Roll");
  await until(alpha, runtime, Library, (state) => state.album !== 0 && state.library.status === "Loaded" && state.rows.length === 30);
});

it('Favourite photos at once and hear of the one that changed since (spec/app/photos/changes.md, "Story: Change many photos at once")', async () => {
  const { world, alpha, runtime } = await photosOpen((world) => {
    const [changedSince] = world.photos.rows;
    answering(world, "favorite", "favorited", (item) => {
      if (item === changedSince) return false;
      item.favorite = true;
      return true;
    });
  }, true);
  await photoAction("Select", "Photos tools");
  await press("Select all");
  await press("Favorite");
  // spec/app/photos/changes.md, "A request ends as the phone answers it, item by item": the owner is told of the item left as it was
  await until(alpha, runtime, Library, (state) => !state.selecting && state.job.done.length === 2 && state.job.stale.length === 1);
  await drawn(() => expect(document.body.textContent).toContain("1 not changed: it changed since you chose it."));

  // spec/app/photos/changes.md, "Story: Change many photos at once": while a change runs, the open photo offers none that Photos would refuse
  const answer = world.photos.changeMany;
  const held = Promise.withResolvers<void>();
  world.photos.changeMany = async (input) => { await held.promise; return answer?.(input); };
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded");
  await press("Camera.jpg");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded");
  const offered = async () => {
    await openPhotoMenu();
    const labels = [...document.querySelectorAll("[role=menuitem]")].map((option) => option.textContent);
    await hardware("back");
    return [button("Favorite")?.disabled ?? button("Remove from favorites")?.disabled, labels.includes("Share"), labels.includes("Delete")];
  };
  expect(await offered()).toEqual([false, true, true]);
  await drawn(() => (button("Favorite") ?? button("Remove from favorites"))?.click());
  await until(alpha, runtime, Library, (state) => state.job.request.outcome === "Sent");
  expect(await offered()).toEqual([true, false, false]);
  held.resolve();
  await until(alpha, runtime, Library, (state) => state.job.request.outcome !== "Sent" && state.library.status === "Loaded");
  await drawn(() => vi.waitFor(() => expect((button("Favorite") ?? button("Remove from favorites"))?.disabled).toBe(false)));
});

it('Recover a photo, let a deletion expire, then delete forever (spec/app/photos/trash.md, "Story: See what I deleted"; spec/app/photos/trash.md, "Story: Recover photos"; spec/app/photos/trash.md, "Story: Delete photos forever")', async () => {
  const { world, alpha, runtime } = await photosOpen((world) => {
    for (const item of world.photos.rows) item.trashed = item.name !== "Camera.jpg";
    answering(world, "restore", "restored", (item) => {
      item.trashed = false;
      return true;
    });
  });
  await press("Albums");
  // spec/app/photos/trash.md, "Opening Recently deleted reads it, only while Photos has access and never from the lock screen; closing it keeps nothing on screen"
  await press("Recently deleted");
  await until(alpha, runtime, Trash, (bin) => bin.open && bin.read.status === "Loaded" && bin.rows.length === 2);

  // spec/app/photos/trash.md, "Recovering starts a run of exactly the selection, at the revision listed, while nothing else is changing and the list is the phone's last answer"
  await photoAction("Select", "Photos tools");
  await press("Park.jpg");
  await press("Recover");
  // spec/app/photos/trash.md, "The phone sends the recovery's requests one at a time; when the run is over Recently deleted is read again"
  await until(alpha, runtime, Trash, (bin) => bin.job.done.length === 1 && bin.read.status === "Loaded" && bin.rows.length === 1);
  expect(world.photos.rows.filter((item) => item.trashed === true).map((item) => item.name)).toEqual(["Original.jpg"]);

  const deletingAll = async (count = 1) => {
    await photoAction("Select", "Photos tools");
    await press("Select all");
    await press("Delete");
    await until(alpha, runtime, Trash, (bin) => bin.confirm.showing && bin.prepared.length === count);
  };
  // spec/app/photos/trash.md, "Once prepared, "Delete photos forever" shows the owner what will go"
  await deletingAll();
  await drawn(() => expect(document.body.textContent).toContain("1 item"));
  // spec/app/photos/trash.md, "A confirmation not given in time expires, and says to review the trash again": nothing is deleted with it
  await later(alpha, 5 * 60_000 + 1);
  await until(alpha, runtime, Trash, (bin) => bin.expired && bin.prepared.length === 0 && !bin.confirm.showing);
  await drawn(() => expect([document.body.textContent?.includes("Confirmation expired"), world.photos.trashDeletions]).toEqual([true, []]));

  // spec/app/photos/trash.md, "The deletion is carried out once, only when the owner confirms it while nothing changed since it was shown"
  await deletingAll();
  await press("Delete forever");
  await until(alpha, runtime, Trash, (bin) => bin.forever.outcome === "Confirmed" && bin.read.status === "Loaded" && bin.rows.length === 0);
  expect([world.photos.rows.map((item) => item.name), world.photos.trashDeletions]).toEqual([["Park.jpg", "Camera.jpg"], [["m:external_primary:i:1"]]]);
  await drawn(() => expect(document.body.textContent).toContain("Trash empty"));

  // spec/app/photos/trash.md, "Story: Delete photos forever": the phone deletes at most twenty items a request
  const [park] = world.photos.rows;
  if (park === undefined) throw new Error("Park.jpg is gone");
  world.photos.rows.push(...Array.from({ length: 21 }, (_, at) => ({ ...park, id: `m:external_primary:i:${100 + at}`, name: `Old ${at}.jpg`, trashed: true })));
  await drawn(() => world.photos.changed());
  await until(alpha, runtime, Trash, (bin) => bin.read.status === "Loaded" && bin.rows.length === 21);
  await deletingAll(21);
  await press("Delete forever");
  await until(alpha, runtime, Trash, (bin) => bin.forever.outcome === "Confirmed" && bin.read.status === "Loaded" && bin.rows.length === 0);
  expect([world.photos.rows.map((item) => item.name), world.photos.trashDeletions.map((ids) => ids.length)]).toEqual([["Park.jpg", "Camera.jpg"], [1, 20, 1]]);
});

it('Let Alpha read my favourites, then favourite the photo it proposed once I confirm (spec/app/photos/agent.md, "Story: Let Alpha read my library"; spec/app/photos/agent.md, "Story: Let Alpha change my photos")', async () => {
  const { world, alpha, runtime } = await photosOpen((world) => {
    const [park] = world.photos.rows;
    if (park !== undefined) park.favorite = true;
    answering(world, "favorite", "favorited", (item) => {
      item.favorite = true;
      return true;
    });
  }, true);
  const [park, , original] = world.photos.rows;
  if (park === undefined || original === undefined) throw new Error("The scene has no Park.jpg or Original.jpg");

  // spec/app/photos/agent.md, "The agent asks for a search by kind, favourites, dates or the Camera and Screenshots albums, or for one item, reading only identities, revisions, kinds, dates and sizes in pixels, never from the lock screen or without access": the favourite is read without its favourite flag
  const found = await runtime.runPromise(agentAsks({ type: "photo_library_search", favorites: true, limit: 5 }));
  expect(found).toEqual({ kind: "photo_library_search", scope: "full", items: [{ id: park.id, revision: park.revision, kind: "image", takenAt: park.date, width: 1, height: 1 }], more: false });

  // spec/app/photos/agent.md, "The agent proposes a favourite, an unfavourite, a move to Recently deleted, a share of at most a hundred, or a new album, of items the owner is looking at, while no change runs; a proposal from an older read opens no review"
  const proposed = await runtime.runPromise(agentAsks({ type: "photo_library_review", action: "favorite", items: [{ id: original.id, revision: original.revision }] }));
  expect(proposed).toEqual({ kind: "photo_library_review", status: "review_opened", action: "favorite", count: 1 });
  await drawn(() => expect(document.body.textContent).toContain("Favorite photos?"));
  expect(original.favorite).toBeUndefined();
  // spec/app/photos/agent.md, "The owner confirms the request shown, once; a change goes to Photos only while the library is at the revision proposed, and otherwise is stale"
  await press("Confirm");
  await until(alpha, runtime, Library, (state) => state.job.done.length === 1 && state.job.request.outcome === "Confirmed");
  expect(original.favorite).toBe(true);
});

it('Use a photo in Messages from its still-open viewer (spec/app/photos/viewer.md, "Use in Messages offers the exact readable original of a permitted photo"; spec/app/messages/index.md, "A picture from Files is offered in a new recipient picker and can join only its chosen empty draft")', async () => {
  const world = { ...scene(), phone: true, image: true };
  world.photos.access = { scope: "full", images: "full", videos: "denied" };
  const source = world.photos.rows[0];
  if (!source) throw new Error("No fixture picture");
  const dataBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jP1sAAAAASUVORK5CYII=";
  const binary = atob(dataBase64);
  source.name = "Original fixture.png";
  source.size = binary.length;
  source.mutationRevision = source.revision;
  const received: FixturePicture = { name: source.name, mimeType: "image/png", size: binary.length, dataBase64 };
  const started = Promise.withResolvers<void>();
  const late = Promise.withResolvers<FixturePicture>();
  world.photos.selectedPicture = () => { started.resolve(); return late.promise; };
  const { alpha } = await open(world, only("home", "view:Photos", "view:Messages", "notice"));
  const runtime = photosArea.runtime(alpha);
  await press("Photos");
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded");
  const openPicture = async () => {
    await press(source.name);
    await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded");
  };
  const setProvisioned = async (admitted: boolean) => {
    world.image = admitted;
    await drawn(() => window.dispatchEvent(new Event("alpha-image-provisioning")));
    await until(alpha, alpha.runtime, Shell, (shell) => shell.image === admitted);
  };
  await openPicture();
  await setProvisioned(false);
  await openPhotoMenu();
  const menu = document.querySelector<HTMLElement>("[role=menu]");
  if (!menu) throw new Error("The viewer action menu did not open");
  expect(menu.textContent).toContain("Email");
  expect(menu.textContent).not.toContain("Use in Messages");
  await drawn(() => menu.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape", bubbles: true })));
  await setProvisioned(true);
  await photoAction("Use in Messages");
  await started.promise;
  await press("Back from photo");
  await until(alpha, runtime, Viewer, (state) => state.open === 0);
  await openPicture();
  await drawn(async () => { late.resolve(received); await late.promise; });
  expect(alpha.runtime.runSync(Messages.use((messages) => messages.get())).offeredPicture).toBe(0);

  world.photos.selectedPicture = () => Promise.resolve(received);
  await photoAction("Use in Messages");
  await until(alpha, alpha.runtime, Messages, (state) => state.pane === "Picker" && state.offeredPicture > 0);
  expect(document.querySelector("[aria-label='Picture for this message']")?.textContent).toContain(source.name);
  await fill("To", "+15550123456");
  await press("Text +15550123456");
  await until(alpha, alpha.runtime, MessageComposer, (state) => state.pictures === 1);
  const { thread } = alpha.runtime.runSync(MessageComposer.use((composer) => composer.get()));
  expect(alpha.runtime.runSync(MessageDrafts.use((drafts) => drafts.pictures(thread)))).toEqual([
    { name: source.name, wireName: "picture-1.png", contentType: "image/png", bytes: Uint8Array.from(binary, (byte) => byte.charCodeAt(0)) },
  ]);
  expect(world.telephony.sent).toEqual([]);
});

it('Offer the original photo for Inbox to review (spec/app/photos/viewer.md, "Story: Share what I am looking at"; spec/app/inbox/adding.md, "A file handed over from Files or Photos is shown to the owner before it joins the draft open, or starts a new message from the account given, and only where it fits")', async () => {
  const world = { ...scene(), phone: true };
  world.photos.access = { scope: "full", images: "full", videos: "denied" };
  const source = world.photos.rows[0];
  if (!source) throw new Error("No fixture photo");
  const dataBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jP1sAAAAASUVORK5CYII=";
  source.name = "Owner original.png";
  source.size = atob(dataBase64).length;
  source.mutationRevision = source.revision;
  world.photos.selectedPicture = () => Promise.resolve({ name: source.name, mimeType: "image/png", size: source.size, dataBase64 });
  const { alpha } = await open(world, only("home", "view:Photos", "view:Inbox", "notice"));
  const letters = inbox.runtime(alpha);
  await readInboxFirst(alpha, letters);
  await press("Photos");
  const runtime = photosArea.runtime(alpha);
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded");
  await press(source.name);
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded");
  await photoAction("Email");
  await until(alpha, letters, Adding, (state) => state.thing !== 0);
  expect(letters.runSync(Incoming.use((incoming) => Effect.sync(() => incoming.file())))).toEqual({
    source: "Photos", attached: { name: source.name, mimeType: "image/png", size: source.size, data: dataBase64 },
  });
  expect([world.inbox.changes, world.inbox.attached, world.inbox.drafts.size]).toEqual([[], [], 0]);
});

it.each(["unoriginated", "CameraCapture", "clip end", "trim end"] as const)('Resume an already-sent photo edit from the %s viewer record (spec/app/photos/viewer.md, "A restart forgets the viewer but keeps the save; a save still on its way is no longer trusted, and is looked up")', async (shape) => {
  const kept = "alpha/app/photos/viewer@1";
  const operationId = "alpha-test-photo-edit";
  const baseRecord = {
    visible: true, secure: false, scope: [], open: 1, openedBy: "Owner", listed: true,
    read: { status: "Loaded", ticket: 1 }, kind: "Still", duration: 0, revision: 1, favourite: false, gone: false,
    zoom: 1, playing: false, position: 0, info: false, editing: true,
    edit: { turns: 1, cropped: false, look: "Original", start: 0, end: 0 },
    preview: { showing: false, revision: 2, shown: 2 }, unavailable: false, refusal: "NoRefusal", replace: false,
    save: { id: 4, outcome: "Sent" }, attempts: 4, lookup: { status: "Idle", ticket: 0 }, found: false, restored: false,
  };
  const current = { ...initialViewer, ...baseRecord, origin: "CameraCapture", edit: { ...initialViewer.edit, ...baseRecord.edit } };
  const state = shape === "unoriginated" ? baseRecord : shape === "CameraCapture" ? current : {
    ...current, kind: "Clip", playing: true, duration: 12000, position: shape === "trim end" ? 9000 : 12000,
    edit: { ...current.edit, turns: 0, start: 1000, end: shape === "trim end" ? 9000 : 12000 },
  };
  localStorage.setItem(kept, JSON.stringify(state));
  localStorage.setItem(kept + ".epoch", "saved-viewer");
  localStorage.setItem("alpha/photos/edit/4", operationId);

  const world = { ...scene(), phone: true };
  const { alpha } = await open(world, only("home", "view:Photos", "notice"));
  await press("Photos");
  await until(alpha, photosArea.runtime(alpha), Viewer, (state) => state.lookup.status === "Loaded" && state.found &&
    state.attempts === 4 && state.open === 0 && state.origin === "LibraryItem");
  expect(world.photos.editLookups).toEqual([operationId]);
  expect(world.photos.saves).toEqual([]);
  expect(localStorage.getItem(kept + ".epoch")).toBe("saved-viewer");
  expect(localStorage.getItem("alpha/photos/edit/4")).toBe(operationId);
  expect(localStorage.getItem(kept + ".unreadable")).toBeNull();
});

it.each([
  ["denied", "Denied", "Photos access needed"],
  ["selected", "Limited", "Only selected items are visible"],
  ["full", "Granted", "No photos"],
] as const)('Show the scope of an empty Photos shelf with %s access (spec/app/photos/index.md, "Story: Give Photos access")', async (scope, grant, message) => {
  const world = { ...scene(), phone: true };
  world.photos.rows.splice(0);
  world.photos.access = { scope, images: scope, videos: scope };
  const { alpha, runtime } = await mountPhotos(world);
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.access.grant === grant);
  await drawn(() => expect(document.body.textContent).toContain(message));
  if (scope !== "full") expect(document.body.textContent).not.toContain("No photos");
});

it('Keep Viewer open on Limited-to-Limited library updates and offer both Limited permission actions (spec/app/photos/index.md, "Story: Give Photos access"; spec/app/photos/viewer.md, "Story: Look at a photo or video")', async () => {
  const world = { ...scene(), phone: true };
  const { alpha, runtime } = await mountPhotos(world);
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.access.grant === "Denied");
  await press("Allow access");
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.access.asked);
  world.photos.access = { scope: "selected", images: "selected", videos: "denied" };
  await drawn(() => {
    world.photos.changed();
  });
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.access.grant === "Limited");
  expect([Boolean(button("Choose items or allow all")), Boolean(button("Allow all photos"))]).toEqual([true, true]);
  const story = 'spec/app/photos/index.md, "Story: Give Photos access"';
  expect(button("Choose items or allow all")?.dataset).toMatchObject({ story, quint: "pickItems" });
  expect(button("Allow all photos")?.dataset).toMatchObject({ story, quint: "openSettings" });

  // spec/app/photos/index.md, "Selection starts over a grid of items, toggles only items it lists, and has no limit"
  await photoAction("Select", "Photos tools");
  await press("Select all");
  await until(alpha, runtime, Library, (state) => state.selected.length === 2);
  const revoked = world.photos.rows.findIndex((item) => item.name === "Camera.jpg");
  if (revoked < 0) throw new Error("Missing the selected Camera photo");
  world.photos.rows.splice(revoked, 1);
  const read = Promise.withResolvers<void>();
  world.photos.listPermittedGate = () => read.promise;
  try {
    await drawn(() => world.photos.changed());
    await until(alpha, runtime, Library, (state) => state.library.status === "Loading" && !state.paging);
    expect(["Park.jpg", "Share", "Favorite", "Delete", "Add to album", "Select all"].filter((label) => button(label))).toEqual([]);
    expect(document.querySelector("button[data-alpha-media-key][aria-pressed=true]")).toBeNull();
  } finally {
    delete world.photos.listPermittedGate;
    read.resolve();
  }
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.selected.length === 1);
  expect(button("Camera.jpg")).toBeUndefined();
  expect(button("Park.jpg")?.getAttribute("aria-pressed")).toBe("true");
  expect(button("Share")?.disabled).toBe(false);
  await press("Cancel selection");

  await press("Park.jpg");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded" && state.open > 0);
  const opened = runtime.runSync(Viewer.use((viewer) => viewer.get())).open;
  await drawn(() => {
    world.photos.changed();
  });
  await until(alpha, runtime, Library, (state) => state.access.grant === "Limited" && state.library.status === "Loaded");
  expect(runtime.runSync(Viewer.use((viewer) => viewer.get())).open).toBe(opened);

  const viewport = document.querySelector<HTMLElement>("[role=group][tabindex='0']");
  expect(viewport).not.toBeNull();
  if (viewport) {
    viewport.setPointerCapture = () => { throw new DOMException("Not active", "InvalidStateError"); };
    await drawn(() => {
      viewport.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true, pointerId: 1, pointerType: "touch", clientX: 50, clientY: 50 }));
      viewport.dispatchEvent(new PointerEvent("pointerup", { bubbles: true, pointerId: 1, pointerType: "touch", clientX: 50, clientY: 50 }));
    });
  }
  expect(runtime.runSync(Viewer.use((viewer) => viewer.get())).open).toBe(opened);

  // spec/app/photos/index.md, "The phone can say its library is locked until the phone is unlocked"
  world.photos.locked = true;
  world.photos.listPermittedGate = () => Promise.reject(new Error("Library locked"));
  await drawn(() => world.photos.changed());
  await until(alpha, runtime, Library, (state) => state.locked);
  await until(alpha, runtime, Viewer, (state) => state.open === 0);
  expect(["Choose items or allow all", "Allow all photos", "Photos tools", "Try again", "Park.jpg"].filter((label) => button(label))).toEqual([]);
  expect((await runtime.runPromise(Effect.flatMap(Catalog, (cache) => cache.displayed()))).rows.size).toBe(0);
  delete world.photos.listPermittedGate;
  world.photos.locked = false;
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  await drawn(() => world.photos.changed());
  await until(alpha, runtime, Library, (state) => state.access.grant === "Granted");
  expect(runtime.runSync(Library.use((library) => library.get()))).toMatchObject({ locked: true, rows: [], library: { status: "Failed" } });
  await hardware("back");
  await until(alpha, runtime, Library, (state) => !state.visible);
  await press("Photos");
  await until(alpha, runtime, Library, (state) => state.visible && !state.locked && state.library.status === "Loaded");
  expect(button("Park.jpg")).toBeDefined();

  world.photos.listGate = () => {
    world.photos.locked = true;
    return Promise.reject(new Error("Cover unavailable"));
  };
  await press("Albums");
  await until(alpha, runtime, Library, (state) => state.locked);
  expect([button("Camera"), button("Try again")]).toEqual([undefined, undefined]);
});

it('Stops playing when a video ends even if currentTime rounds slightly short of duration (spec/app/photos/viewer.md, "Story: Look at a photo or video")', async () => {
  const world = { ...scene(), phone: true };
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  world.photos.rows.unshift({
    id: "m:external_primary:v:9", name: "Clip.mp4", owned: true, kind: "video",
    image: "", width: 1280, height: 720, size: 10_000,
    date: 1795400500000, revision: "rev-video-9", duration: 5, path: "https://localhost/_alpha_video_/clip.mp4",
  });
  const { alpha, runtime } = await mountPhotos(world);
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded");
  await press("Clip.mp4");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded" && state.kind === "Clip" && state.duration === 50);
  const clip = document.querySelector("video");
  if (!clip) throw new Error("No video element");
  expect(clip.getAttribute("poster")?.startsWith("data:image/png;base64,")).toBe(true);
  clip.play = () => Promise.resolve();
  clip.pause = () => {};
  await press("Play video");
  await until(alpha, runtime, Viewer, (state) => state.playing);
  await drawn(() => {
    clip.currentTime = 4.92;
    clip.dispatchEvent(new Event("ended"));
  });
  await until(alpha, runtime, Viewer, (state) => !state.playing && state.position === 50);
  await press("Replay video");
  await until(alpha, runtime, Viewer, (state) => state.playing && state.position === 0);
  await drawn(() => runtime.runPromise(Viewer.use((viewer) => viewer.send({ type: "seek", position: 50 }, From.owner))));
  await until(alpha, runtime, Viewer, (state) => !state.playing && state.position === 50);
});

it('Check a pending saved copy once instead of forgetting it (spec/app/photos/index.md, "A pending saved copy is checked once instead of forgotten")', async () => {
  const previous = "alpha.photos.pending-copy.v1";
  localStorage.setItem(previous, "not an operation id!");
  const invalidWorld = { ...scene(), phone: true };
  const invalid = await open(invalidWorld, only("home", "view:Photos", "notice"));
  await press("Photos");
  await until(invalid.alpha, photosArea.runtime(invalid.alpha), Library, (state) => state.library.status === "Loaded");
  expect([invalidWorld.photos.editLookups, invalidWorld.photos.saves, localStorage.getItem(previous)]).toEqual([[], [], "not an operation id!"]);
  await invalid.close();

  localStorage.clear();
  localStorage.setItem(previous, "alpha-test-photo-edit");
  const world = { ...scene(), phone: true };
  const first = await open(world, only("home", "view:Photos", "notice"));
  await press("Photos");
  await until(first.alpha, photosArea.runtime(first.alpha), Library, (state) => state.library.status === "Loaded");
  await vi.waitFor(() => expect([world.photos.editLookups, world.photos.saves, localStorage.getItem(previous)]).toEqual([["alpha-test-photo-edit"], [], null]));
});

it('Shows and executes Ask Alpha review cards for selected-photo share and album creation, while the viewer\'s own Cancel edit closes its editor under Ask Alpha\'s sheet (spec/app/photos/agent.md, "Story: Let Alpha read my library"; spec/app/photos/viewer.md, "Story: Edit a photo or trim a video")', async () => {
  const world = { ...scene(), phone: true, image: true };
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  const review = textReview(world.notes.owner, "photos-share-selected", { type: "photos_share", selected: true });
  alsoPending(review, "photos-album-selected", { type: "photos_album_create", name: "Weekend", selected: true });
  world.telephony.textReview = review;
  const { alpha } = await open(world, only("home", "assistant", "view:Photos", "notice"));
  await press("Photos");
  const runtime = photosArea.runtime(alpha);
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded");
  await press("Park.jpg");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded" && state.open > 0);

  const askRuntime = assistant.runtime(alpha);
  await until(alpha, askRuntime, Conversation, (c) => c.ready);
  await press("Open conversation");
  await until(alpha, alpha.runtime, Shell, (s) => s.assistant === "Sheet");
  await press("Edit photo");
  await until(alpha, runtime, Viewer, (state) => state.editing);
  await press("Cancel edit");
  await until(alpha, runtime, Viewer, (state) => !state.editing && state.open > 0);
  expect((await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.get()))).assistant).toBe("Sheet");
  world.ask.nextReplyChunks = ["Ready to share this photo."];
  world.ask.nextActions = () => [
    { action: "PROPOSE_DEVICE_ACTION", data: { proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } },
    { action: "PROPOSE_DEVICE_ACTION", data: { proposalId: "photos-album-selected", state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } },
  ];
  await fill("Message Alpha", "Share this photo");
  await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
  await press("Send");
  await until(alpha, askRuntime, Conversation, (c) => c.turn.reply === "Complete");
  await drawn(() => vi.waitFor(() => {
    expect(document.body.textContent).toContain("Review photos to share");
    expect(document.body.textContent).toContain("Review a new album");
    expect(document.body.textContent).toContain("Weekend");
  }));
  await press("Approve");
  await vi.waitFor(() => expect(review.receipts.length).toBe(1));
  expect(review.receipts[0]).toMatchObject({
    outcome: "applied",
    operationId: "photos-share-selected",
    result: { kind: "photos_share", status: "review_opened", count: 1, missing: 0 },
  });
});

it('Show the Photos section requested from the Android assistant (spec/app/photos/index.md, "Switching between Library and Albums lists the new tab afresh and ends the selection")', async () => {
  const world = { ...scene(), phone: true };
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  world.photos.albums.push({ id: "family", name: "Family", revision: "1", count: 0, memberIds: [] });
  const handoff = (photoTab: string, claimId: string, view = "Photos") =>
    ({ uri: "alpha://photos/", claimId, payload: JSON.stringify({ view, photoTab }) });
  const phone = window as Window & { __alphaPendingAppIntent?: ReturnType<typeof handoff> };
  phone.__alphaPendingAppIntent = handoff("albums", "first-albums");
  onTestFinished(() => { delete phone.__alphaPendingAppIntent; });

  const { alpha } = await openOver(fakeWorld(world), only("view:Photos", "notice"), { world, surface: { mode: "app", view: "Photos" } });
  const runtime = photosArea.runtime(alpha);
  const show = (photoTab: string, claimId: string, view = "Photos") => drawn(() => {
    const detail = handoff(photoTab, claimId, view);
    phone.__alphaPendingAppIntent = detail;
    window.dispatchEvent(new CustomEvent("alpha-intent", { detail }));
  });
  await until(alpha, runtime, Library, (state) => state.tab === "Albums" && state.library.status === "Loaded");
  expect(phone.__alphaPendingAppIntent).toBeUndefined();
  await show("photo-library", "");
  await show("photo-library", "wrong-app", "Settings");
  expect(runtime.runSync(Library.use((library) => library.get())).tab).toBe("Albums");
  await press("Family");
  await until(alpha, runtime, Library, (state) => state.album !== 0 && state.library.status === "Loaded");
  await show("albums", "return-to-albums");
  await until(alpha, runtime, Library, (state) => state.tab === "Albums" && state.album === 0 && state.library.status === "Loaded");
  await show("photo-library", "return-to-library");
  await until(alpha, runtime, Library, (state) => state.tab === "Library" && state.library.status === "Loaded");
  await drawn(() => expect(button("Park.jpg")).toBeDefined());
  expect(phone.__alphaPendingAppIntent).toBeUndefined();
  expect(world.photos.promptCount).toBe(0);
});

it('Only reports an agent filter or selection for the foreground Photos grid (spec/app/photos/index.md, "The owner, or the agent, narrows the Library to favourites, videos, or a search, without changing it"; spec/app/photos/index.md, "The agent can select items the owner is looking at, while no change runs"; spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner\'s own tap and typing reach, and a consequential one only after its review or as the answer the owner\'s words chose to the question in front")', async () => {
  const host = globalThis as { Capacitor?: { __alphaIOS?: boolean } };
  const capacitor = host.Capacitor ??= {};
  const previous = capacitor.__alphaIOS;
  capacitor.__alphaIOS = true;
  onTestFinished(() => {
    if (previous === undefined) delete capacitor.__alphaIOS;
    else capacitor.__alphaIOS = previous;
  });
  const world = { ...scene(), phone: true };
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  const park = world.photos.rows.find(({ name }) => name === "Park.jpg");
  if (park === undefined) throw new Error("The scene has no Park.jpg");
  const { alpha } = await openOver(fakeWorld(world, {
    nativePlugins: {
      ElizaPhotoGraph: () => ({
        getStatus: () => ({ totalCount: 0, screenshotCount: 0, safariCount: 0, totalInLibrary: 0, remainingUnindexed: 0, isScanning: false, engine: "Fixture" }),
        searchMemory: () => ({ records: [] }),
        getSavedPlaces: () => ({ places: [] }),
        getUpcomingDeadlines: () => ({ deadlines: [] }),
      }),
    },
  }), only("home", "view:Photos", "notice"), world);
  await press("Photos");
  const runtime = photosArea.runtime(alpha);
  const loaded = () => until(alpha, runtime, Library, (state) => state.visible && state.library.status === "Loaded");
  const memory = () => document.querySelector('[aria-label="Search Photo Graph memories"]');
  const filter = () => runtime.runPromise(agentAsks({ type: "photos_filter", text: "Park" }));
  const select = () => runtime.runPromise(agentAsks({ type: "photo_library_select", ids: [park.id] }));
  await loaded();
  await drawn(() => vi.waitFor(() => expect(memory()).not.toBeNull()));
  expect([await filter(), await select(), button("Park.jpg")]).toEqual([undefined, undefined, undefined]);

  await press("Library");
  await loaded();
  const held = Promise.withResolvers<void>();
  world.photos.listPermittedGate = (query) => query === "Park" ? held.promise : undefined;
  const pending = filter();
  try {
    await until(alpha, runtime, Library, (state) => state.filter === "Matching" && state.library.status === "Loading");
    await press("Memory");
    await drawn(() => vi.waitFor(() => expect(memory()).not.toBeNull()));
  } finally {
    delete world.photos.listPermittedGate;
    held.resolve();
  }
  expect(await pending).toBeUndefined();

  await press("Library");
  await loaded();
  expect(await filter()).toEqual({ kind: "photos_filter", shown: 1, more: false });
  await drawn(() => vi.waitFor(() => expect(Boolean(button("Park.jpg"))).toBe(true)));
  const clear = seeScreen(document)?.controls.find(({ control }) => control.label === "Clear filter")?.control;
  expect([clear?.role, clear?.consequence]).toEqual(["button", undefined]);
  expect(await select()).toEqual({ kind: "photo_library_select", selected: 1, missing: 0 });
  await drawn(() => vi.waitFor(() => expect(document.body.textContent).toContain("1 selected")));
});

it('Rejects unsupported browser image types and closes the browser chooser on Back (spec/app/photos/index.md, "Story: Choose an image in the browser")', async () => {
  const browserWorld = { ...scene(), phone: false };
  const browser = await open(browserWorld, only("home", "view:Photos", "notice"));
  await press("Photos");
  const browserRuntime = photosArea.runtime(browser.alpha);
  await until(browser.alpha, browserRuntime, Library, (state) => state.visible && state.library.status !== "Loading");

  await photoAction("Choose image", "Photos tools");
  await until(browser.alpha, browserRuntime, Library, (state) => state.choosingImage);
  expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Choose image");
  expect([button("Save to Photos")?.disabled, button("Scan text")?.disabled]).toEqual([true, true]);

  const input = document.querySelector<HTMLInputElement>('input[aria-label="Image file"]');
  if (input === null) throw new Error("Browser image input missing");
  const gif = new File([new Uint8Array([71, 73, 70])], "anim.gif", { type: "image/gif" });
  Object.defineProperty(input, "files", { configurable: true, value: [gif] });
  await drawn(() => { input.dispatchEvent(new Event("change", { bubbles: true })); });
  await vi.waitFor(() => expect(document.querySelector('[aria-label="Image import status"]')?.textContent).toContain("JPEG, PNG, or WebP"));
  expect(browserWorld.photos.saves).toEqual([]);

  await hardware("back");
  await until(browser.alpha, browserRuntime, Library, (state) => !state.choosingImage);
  expect(document.querySelector('[role="dialog"]')).toBeNull();
});

it('Cancels a new album dialog on Back and adds a selected photo to an existing album (spec/app/photos/index.md, "Story: Change albums from what I am looking at")', async () => {
  const { alpha, runtime, world } = await photosOpen((w) => {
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

  await press("Albums");
  await until(alpha, runtime, Library, (state) => state.tab === "Albums" && state.library.status === "Loaded" && state.albums.length > 0);
  await photoAction("New album", "Photos tools");
  await until(alpha, runtime, Library, (state) => state.shelf.dialog === "NewAlbum");
  await hardware("back");
  await until(alpha, runtime, Library, (state) => state.shelf.dialog === "NoDialog");
  expect(world.photos.albums).toHaveLength(1);

  await press("Library");
  await until(alpha, runtime, Library, (state) => state.tab === "Library" && state.library.status === "Loaded" && state.rows.length > 0);
  await photoAction("Select", "Photos tools");
  await press("Park.jpg");
  world.photos.albumList = () => Promise.reject(new Error("Album list unavailable"));
  await press("Add to album");
  await until(alpha, runtime, Library, (state) => state.shelf.dialog === "ChooseAlbum" && state.cameraAlbumStatus === "Failed");
  expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Couldn’t load albums");
  expect(button("Trips")).toBeUndefined();
  expect(button("New album")).toBeUndefined();
  await hardware("back");
  await until(alpha, runtime, Library, (state) => state.shelf.dialog === "NoDialog" && state.selected.length === 1);
  const pending = Promise.withResolvers<never>();
  const checked = Promise.withResolvers<void>();
  world.photos.albumList = () => pending.promise;
  await press("Add to album");
  await until(alpha, runtime, Library, (state) => state.shelf.dialog === "ChooseAlbum" && state.cameraAlbumStatus === "Loading");
  await hardware("back");
  await until(alpha, runtime, Library, (state) => state.shelf.dialog === "NoDialog");
  world.photos.onLibraryScope = () => checked.resolve();
  world.photos.locked = true;
  await drawn(async () => {
    pending.reject(new Error("Retired chooser"));
    await checked.promise;
  });
  expect(runtime.runSync(Library.use((library) => library.get()))).toMatchObject({ locked: false, selecting: true });
  world.photos.locked = false;
  delete world.photos.onLibraryScope;
  delete world.photos.albumList;
  await press("Add to album");
  await until(alpha, runtime, Library, (state) => state.shelf.dialog === "ChooseAlbum" && state.cameraAlbumStatus === "Loaded");
  expect(document.querySelector('[role="dialog"]')?.textContent).toContain("Trips");

  await press("Trips");
  await until(alpha, runtime, Library, (state) => state.shelf.dialog === "NoDialog" && state.shelf.write.outcome === "Confirmed");
  expect(world.photos.albums[0]?.memberIds).toHaveLength(1);

  // spec/app/photos/index.md, "The owner can add the Camera capture in the Viewer to an album"
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && !state.selecting);
  const capture = world.photos.rows.at(-1);
  if (!capture) throw new Error("No capture beyond the first page");
  await runtime.runPromise(Effect.flatMap(PhotosPort, (port) => port.handoff({ libraryId: capture.id, ownedId: undefined })));
  await drawn(() => world.photos.changed());
  await until(alpha, runtime, Viewer, (state) => state.origin === "CameraCapture" && state.read.status === "Loaded");
  world.photos.locked = true;
  world.photos.albumList = () => Promise.reject(new Error("Library locked"));
  await photoAction("Add to album");
  await until(alpha, runtime, Library, (state) => state.locked && state.shelf.dialog === "NoDialog");
  await until(alpha, runtime, Viewer, (state) => state.open === 0);
  expect(runtime.runSync(Library.use((library) => library.get()))).toMatchObject({ rows: [], albums: [], selected: [], cameraItem: 0 });
  expect([button("New album"), button("Try again")]).toEqual([undefined, undefined]);
});

it('Restricts lock-screen secure viewing strictly to photos captured in that session (spec/app/photos/index.md, "Story: Look at what I just took on the lock screen"; spec/app/photos/index.md, "Story: See what Alpha took without library access")', async () => {
  const { alpha, runtime } = await photosOpen(() => {});
  await drawn(() => runtime.runPromise(Effect.gen(function* () {
    const cache = yield* Catalog;
    const [cameraRow] = yield* cache.lookup(["m:external_primary:i:2"]);
    if (cameraRow === undefined) throw new Error("Camera.jpg missing from catalog");
    const library = yield* Library;
    yield* library.send({ type: "hideView" }, From.phone);
    yield* library.send({ type: "showView", secure: true, only: [cameraRow] }, From.phone);
  })));
  await until(alpha, runtime, Library, (state) => state.secure && state.library.status === "Loaded");
  await drawn(() => {
    expect(document.body.textContent).toContain("Unlock to continue");
    expect([Boolean(button("Camera.jpg")), Boolean(button("Park.jpg"))]).toEqual([true, false]);
  });
});

it('Uses pure-black background in fullscreen Viewer and provides Videos filter toggle in Library (spec/app/photos/viewer.md, "Story: Look at a photo or video"; spec/app/photos/index.md, "Story: Browse the library")', async () => {
  const { alpha, runtime } = await photosOpen((world) => {
    world.photos.access = { scope: "full", images: "full", videos: "full" };
  });
  expect(document.querySelector('[data-alpha-photos-media-filter]')).not.toBeNull();
  await press("Videos");
  await until(alpha, runtime, Library, (state) => state.filter === "Videos" && state.library.status === "Loaded");
  await press("All");
  await until(alpha, runtime, Library, (state) => state.filter === "Everything" && state.library.status === "Loaded");

  await press("Park.jpg");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded");
  const viewer = document.querySelector<HTMLElement>('[data-alpha-subview="photos-viewer"]');
  expect(viewer?.className).toContain("bg-black");
  expect(viewer?.className).toContain("text-white");
});
