// spec/app/photos/index.md, "Story: Browse the library"; spec/app/photos/viewer.md, "Story: Look at a photo or video"
import type { DeviceLibraryPlugin, LibraryAccess, PermittedPhotosPlugin, PhotosPlugin, Reviewed } from "@elizaos/os-bridges";
import { boardingPass } from "./img/boarding-pass.ts";
import { plugin, rejection, type Faked } from "./phone.ts";

const photo = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+T5XQAAAAASUVORK5CYII=";

function row(id: number, name: string, owned: boolean, image = photo) {
  return { id: `m:external_primary:i:${id}`, name, owned, kind: "image", image, date: 1795400000000 + id * 60_000, width: 1, height: 1, size: 68, revision: `rev-image-${id}` };
}

type FixtureRow = ReturnType<typeof row> & { duration?: number; path?: string; mutationRevision?: string; favorite?: boolean; trashed?: boolean };
type ListedRow = Omit<FixtureRow, "owned"> & { owned?: boolean };

function ownedKey(row: Pick<FixtureRow, "id" | "kind">): string {
  const id = row.id.slice(row.id.lastIndexOf(":") + 1);
  return row.kind === "video" ? "v:" + id : id;
}

export interface FixturePicture {
  readonly name: string;
  readonly mimeType: "image/png" | "image/jpeg" | "image/webp";
  readonly size: number;
  readonly dataBase64: string;
}

export interface PhotosScene {
  access: LibraryAccess;
  onLibraryScope?: () => void;
  beforeLibraryAccess?: () => Promise<void>;
  readonly rows: FixtureRow[];
  watching: boolean;
  changed(): void;
  promptCount: number;
  settingsOpens: number;
  readCount: number;
  readGate?: Promise<void>;
  listPermittedGate?: (query: string | undefined) => Promise<void> | undefined;
  readonly saves: string[];
  readonly editLookups: string[];
  selectedPicture?: (picture: Reviewed) => Promise<FixturePicture>;
  changeMany?: PhotosPlugin["changeMany"];
  /** The albums the owner made on this phone. */
  readonly albums: { id: string; name: string; revision: string; count: number; memberIds: string[] }[];
  /** The ids of each request to delete from the trash forever that the phone carried out. */
  readonly trashDeletions: string[][];
  /** Whether the phone is locked, as the reviewed library's scope tells it. */
  locked?: boolean;
  /** The picture an edit previews, in place of a single pixel: turned, cropped and coloured as asked where the page can draw, as `OwnedPhotoEdits.java` does. */
  editPreview?: { readonly image: string; readonly width: number; readonly height: number };
  /** Draws an edit of `editPreview` as the phone's editor does; the picture stays as it is while unset. */
  drawsEdit?: (picture: EditPicture, edit: PhotoEdit) => Promise<EditPicture>;
  /** Awaited before a save of an edit is made: held, it stays saving; an answer it gives is the save's answer instead. */
  saveGate?: () => Promise<unknown> | undefined;
  /** Whether a save's answer is lost after its copy is made, as when the phone drops the call. */
  saveLost?: boolean;
  /** Android's share sheet, for one item and for several; unimplemented while unset. */
  share?: PhotosPlugin["share"];
  shareMany?: PhotosPlugin["shareMany"];
  /** The phone keeping a capture as a photo; unimplemented while unset. */
  keepCapture?: PhotosPlugin["keepCapture"];
  /** The phone's own albums and their changes, in place of `albums`; while unset, `albums` is listed and a new album is made in it. */
  albumList?: PhotosPlugin["albums"];
  changeAlbum?: PhotosPlugin["changeAlbum"];
  /** The items of one of the phone's own albums, by the album's id; as `albums` keeps them while unset. */
  albumMembers?: (id: string) => readonly string[];
  /** The library comes 24 rows a page, the first included, as `PermittedMediaCatalog.java` (`PAGE_SIZE`) lists it; unset, two rows and then every other. */
  catalogPages?: boolean;
  /**
   * The phone's journal of the edits saved before this page, by operation: the copy's id, or null where none was published. While set it alone answers
   * for them, as `OwnedPhotoEdits.result` does: saved, failed, or not started where it has no entry.
   */
  editJournal?: Readonly<Record<string, string | null>>;
  /** How many rows a page of Android's trash holds; every one while unset. */
  trashPage?: number;
  /** Awaited before a page of Android's trash is answered. */
  trashGate?: () => Promise<void> | undefined;
  /** Awaited before a page of the library, as it stood when asked for, is answered. */
  listGate?: () => Promise<void> | undefined;
  /** What the owner allows at Android's prompt, in place of every photo and video. */
  promptAnswer?: LibraryAccess;
  /** Awaited before an edit's preview is answered. */
  previewGate?: () => Promise<void> | undefined;
  /** Awaited before a save's outcome is looked up. */
  lookupGate?: () => Promise<void> | undefined;
  /** The phone opening its photo editor, in place of any listed photo. */
  beginEdit?: PhotosPlugin["beginEdit"];
  /** The phone's video editor; unimplemented while unset. */
  beginVideoEdit?: PhotosPlugin["beginVideoEdit"];
  saveVideoEdit?: PhotosPlugin["saveVideoEdit"];
  cancelVideoEdit?: PhotosPlugin["cancelVideoEdit"];
}

export function photosScene(): PhotosScene {
  return {
    access: { scope: "denied", images: "denied", videos: "denied" },
    rows: [row(3, "Park.jpg", false), row(2, "Camera.jpg", true, `data:image/jpeg;base64,${boardingPass}`), row(1, "Original.jpg", false)],
    watching: false, changed: () => {}, promptCount: 0, settingsOpens: 0, readCount: 0, saves: [], editLookups: [], albums: [], trashDeletions: [],
  };
}

/** Camera's recording number `number` as MediaStore lists it once saved: the owner's newest item, a video of `size` bytes. */
export function savedVideo(scene: PhotosScene, number: number, size: number) {
  const newest = Math.max(0, ...scene.rows.map(({ date }) => date)) + 60_000;
  scene.rows.unshift({ ...row(number, `Video ${number}.mp4`, true), id: `m:external_primary:v:${number}`, kind: "video", date: newest, size, duration: 1, path: `https://localhost/_alpha_video_/video-${number}.mp4`, revision: `rev-video-${number}` });
  scene.changed();
}

type PhotoPermissions = Pick<PermittedPhotosPlugin, "libraryAccess" | "requestLibraryAccess" | "openLibrarySettings">;

export type EditPicture = NonNullable<PhotosScene["editPreview"]>;
export type PhotoEdit = Pick<Parameters<PhotosPlugin["previewEdit"]>[0], "rotation" | "filter" | "cropRect">;

function photoPermissions(scene: PhotosScene): PhotoPermissions {
  return {
    async libraryAccess() {
      await scene.beforeLibraryAccess?.();
      return scene.access;
    },
    requestLibraryAccess() {
      scene.promptCount++;
      scene.access = scene.promptAnswer ?? { scope: "full", images: "full", videos: "full" };
      return Promise.resolve(scene.access);
    },
    openLibrarySettings: () => {
      scene.settingsOpens += 1;
      return Promise.resolve();
    },
  };
}

/** The ElizaPhotos bridge registered for the Settings and startup permission flows. */
export function elizaPhotosPermissions(scene: PhotosScene): Faked {
  return plugin<PhotoPermissions>(() => photoPermissions(scene));
}

/** The native Photos plugin fixture talks to the real Eliza media bridge. */
export function alphaPhotos(scene: PhotosScene): Faked {
  type Used = "libraryAccess" | "requestLibraryAccess" | "watchLibrary" | "list" | "listPermitted" | "read" | "readPermitted"
    | "thumbnails" | "beginEdit" | "previewEdit" | "saveEdit" | "editResult" | "cancelEdit" | "albums" | "openLibrarySettings" | "changeMany"
    | "share" | "shareMany" | "changeAlbum" | "keepCapture" | "summary" | "beginVideoEdit" | "saveVideoEdit" | "cancelVideoEdit"
    | "deletePermittedTrash";
  const unimplemented = (method: string) => Promise.reject(rejection(`AlphaPhotos.${method} is not implemented`, "UNIMPLEMENTED"));
  type Originals = { readMessagePicture(input: Reviewed): Promise<FixturePicture>; readEmailPicture(input: Reviewed): Promise<FixturePicture> };
  return plugin<Pick<PhotosPlugin, Used> & Originals, { libraryChanged: undefined }>((emit) => {
    scene.changed = () => { if (scene.watching) emit("libraryChanged", undefined); };
    const listed = (rows: readonly ListedRow[], thumbnails?: boolean) => rows.map(({ image, ...row }) => thumbnails ? { ...row, image } : row);
    const owned = () => scene.rows.filter((item) => item.owned).map(({ owned: _owned, ...item }) => ({
      ...item,
      id: ownedKey(item),
    }));
    const permitted = () => scene.rows.filter((item) => item.kind !== "video" || item.owned || scene.access.videos !== "denied");
    const available = () => scene.access.scope === "denied" ? owned() : permitted();
    const page = <Row>(rows: readonly Row[], before: string | undefined, first: number, size: number) => {
      const start = before === undefined || before === "" ? 0 : Number(before);
      const end = start + (start === 0 ? first : size);
      return { rows: rows.slice(start, end), next: end < rows.length ? String(end) : "" };
    };
    const selectedPicture = (input: Reviewed) => {
      const item = scene.access.scope === "denied" ? undefined : scene.rows.find((row) => row.id === input.id && row.mutationRevision === input.revision);
      return item && scene.selectedPicture ? scene.selectedPicture(input) : Promise.reject(new Error("This picture is unavailable"));
    };
    const session = "alpha-test-photo-edit";
    const preview = { sessionId: session, operationId: session, image: photo, width: 1, height: 1, reduced: false, maxEdge: 1024, filter: "none" };
    let nextRowId = Math.max(0, ...scene.rows.map((item) => Number(ownedKey(item).replace(/^v:/, "")) || 0));
    let changes = 0;
    const statuses = { favorite: "favorited", unfavorite: "unfavorited", trash: "trashed", restore: "restored" } as const;
    const flagged = ({ operation, items }: Parameters<PhotosPlugin["changeMany"]>[0]) => {
      const outcomes = items.map(({ id, revision }) => {
        const found = scene.rows.find((item) => item.id === id && (item.mutationRevision ?? item.revision) === revision);
        if (found === undefined) return { id, status: "stale" as const };
        Object.assign(found, operation === "favorite" || operation === "unfavorite" ? { favorite: operation === "favorite" } : { trashed: operation === "trash" });
        found.mutationRevision = `rev-${operation}-${++changes}`;
        const { owned: _owned, ...item } = found;
        return { id, status: statuses[operation], item };
      });
      scene.changed();
      return { status: outcomes.every(({ status }) => status !== "stale") ? "complete" : "partial", outcomes };
    };
    let activeSession: string | undefined;
    let editing: FixtureRow | undefined;
    let beganEdit = false;
    const savedEdits = new Map<string, { id: string; revision: string; replaced: boolean }>();
    return {
      ...photoPermissions(scene),
      watchLibrary({ active }) {
        scene.watching = active;
        return Promise.resolve({ active });
      },
      async list({ album, before, limit, thumbnails, trashed = false }) {
        const binned = (item: { trashed?: boolean }) => (item.trashed === true) === trashed;
        const custom = album?.startsWith("custom:") ? album.slice("custom:".length) : undefined;
        const members = custom === undefined ? undefined : scene.albumMembers?.(custom) ?? scene.albums.find(({ id }) => id === custom)?.memberIds;
        const inAlbum = (item: FixtureRow) => album === "camera" ? item.owned : album === "favorites" ? item.favorite === true : album === "videos" ? item.kind === "video" : members === undefined || members.includes(item.id);
        if (trashed) await scene.trashGate?.();
        const permittable = permitted().filter(inAlbum).filter(binned);
        const availableOwned = album === "camera" ? owned().filter(binned).slice(0, limit) : owned().filter(binned);
        if (scene.listGate !== undefined) await scene.listGate();
        if (scene.access.scope === "denied") return { items: listed(availableOwned, thumbnails), next: "" };
        if (custom !== undefined) {
          const part = page(permittable.sort((a, b) => a.id < b.id ? -1 : 1), before, 24, 24);
          return { items: listed(part.rows, thumbnails), next: part.next, access: scene.access };
        }
        const size = (trashed ? scene.trashPage : undefined) ?? Number.POSITIVE_INFINITY;
        const part = page(permittable.slice(0, trashed ? undefined : limit), before, size, size);
        return { items: listed(part.rows, thumbnails), next: part.next, access: scene.access };
      },
      summary: () => {
        const live = (scene.access.scope === "denied" ? scene.rows.filter((item) => item.owned) : permitted()).filter((item) => item.trashed !== true);
        const kept = (scene.access.scope === "denied" ? scene.rows.filter((item) => item.owned) : permitted()).filter((item) => item.trashed === true);
        return Promise.resolve({ favorites: live.filter((item) => item.favorite === true).length, videos: live.filter((item) => item.kind === "video").length,
          camera: live.filter((item) => item.owned).length, screenshots: 0, trash: kept.length, canFavorite: true });
      },
      async listPermitted({ before, query, thumbnails, kind }: Parameters<PhotosPlugin["listPermitted"]>[0] = {}) {
        const rows = permitted().filter((item) => item.trashed !== true && (kind === undefined || kind === "all" || item.kind === kind)
          && (query === undefined || item.name.toLowerCase().includes(query.toLowerCase())));
        const part = scene.catalogPages === true ? page(rows, before, 24, 24) : page(rows, before, 2, Number.POSITIVE_INFINITY);
        const answer = { items: listed(part.rows, thumbnails), next: part.next, access: scene.access };
        await scene.listPermittedGate?.(query);
        return answer;
      },
      thumbnails: ({ ids }) => Promise.resolve({ items: ids.flatMap((id) => available().filter((row) => row.id === id).map((row) => ({ id, image: row.image }))) }),
      readPermitted({ id, revision, pixels }) {
        const item = scene.access.scope === "denied" ? undefined : scene.rows.find((row) =>
          row.id === id && (revision === undefined || row.revision === revision));
        if (item === undefined) return Promise.reject(new Error("This item is unavailable"));
        return Promise.resolve(listed([item], pixels)[0]);
      },
      readMessagePicture: selectedPicture,
      readEmailPicture: selectedPicture,
      read({ id }) {
        scene.readCount++;
        return Promise.resolve(scene.readGate).then(() => {
          const candidates = /^(?:v:)?[1-9][0-9]*$/.test(id) ? owned() : scene.access.scope === "denied" ? [] : scene.rows;
          return candidates.find((item) => item.id === id);
        });
      },
      beginEdit: ({ id, revision }) => {
        if (scene.beginEdit !== undefined) return scene.beginEdit({ id, revision });
        editing = scene.rows.find((item) => item.id === id && item.revision === revision);
        if (editing === undefined) return Promise.reject(new Error("This item changed"));
        activeSession = session;
        beganEdit = true;
        savedEdits.delete(session);
        return Promise.resolve({ ...preview, ...scene.editPreview, canReplace: true });
      },
      async previewEdit({ sessionId, ...edit }) {
        await scene.previewGate?.();
        if (activeSession !== session || sessionId !== session) throw new Error("The session closed");
        return { ...preview, ...(scene.editPreview && (await scene.drawsEdit?.(scene.editPreview, edit) ?? scene.editPreview)), filter: edit.filter ?? "none" };
      },
      async saveEdit({ sessionId, filter, rotation, cropRect, replace }) {
        if (activeSession !== session || sessionId !== session) throw new Error("The session closed");
        const instead = await scene.saveGate?.();
        if (instead !== undefined) return instead;
        nextRowId = Math.max(nextRowId, ...scene.rows.map((item) => Number(ownedKey(item).replace(/^v:/, "")) || 0)) + 1;
        const picture = scene.editPreview && (await scene.drawsEdit?.(scene.editPreview, { rotation, filter, cropRect }) ?? scene.editPreview);
        if (replace === true && editing !== undefined) {
          Object.assign(editing, picture, { revision: `${editing.revision}-replaced` });
          const replaced = { id: editing.id, revision: editing.revision, replaced: true };
          scene.saves.push(filter);
          savedEdits.set(session, replaced);
          return { status: "saved", operationId: session, ...replaced };
        }
        const copy = { ...row(nextRowId, `Alpha-edit-${crypto.randomUUID()}.png`, true), ...picture };
        scene.rows.unshift(copy);
        scene.saves.push(filter);
        savedEdits.set(session, { id: copy.id, revision: copy.revision, replaced: false });
        if (scene.saveLost === true) throw new Error("The phone dropped the call");
        return { status: "saved", operationId: session, id: copy.id, revision: copy.revision, replaced: false };
      },
      async editResult({ operationId }) {
        scene.editLookups.push(operationId);
        await scene.lookupGate?.();
        const saved = savedEdits.get(operationId);
        if (saved !== undefined) return Promise.resolve({ status: "saved", operationId, id: saved.id, revision: saved.revision, replaced: saved.replaced });
        if (scene.editJournal !== undefined) {
          const id = scene.editJournal[operationId];
          return id === undefined ? { status: "not-started", operationId } : id === null ? { status: "failed", operationId } : { status: "saved", operationId, id };
        }
        if (!beganEdit && operationId === session) {
          const persisted = owned()[0];
          if (persisted !== undefined) return Promise.resolve({ status: "saved", operationId, id: persisted.id, revision: persisted.revision, replaced: false });
        }
        return Promise.resolve({ status: "not-started", operationId });
      },
      changeMany: (input) => scene.changeMany?.(input) ?? Promise.resolve(flagged(input)),
      /** Kept apart from the editor as the phone's receipts are: what was saved is still found once the editor has closed. */
      cancelEdit: () => {
        activeSession = undefined;
        beganEdit = true;
        return Promise.resolve();
      },
      beginVideoEdit: (item) => scene.beginVideoEdit?.(item) ?? unimplemented("beginVideoEdit"),
      saveVideoEdit: (edit) => scene.saveVideoEdit?.(edit) ?? unimplemented("saveVideoEdit"),
      cancelVideoEdit: (session) => scene.cancelVideoEdit?.(session) ?? Promise.resolve(),
      deletePermittedTrash: ({ items }) => {
        if (items.length < 1 || items.length > 20) return Promise.reject(rejection("Choose up to 20 items", "INVALID_ARGUMENT"));
        const ids = items.map(({ id }) => String(id));
        const binned = scene.rows.filter((item) => item.trashed === true);
        if (items.some(({ id, revision }) => !binned.some((item) => item.id === id && (item.mutationRevision ?? item.revision) === revision))) return Promise.reject(rejection("The trash changed", "LIBRARY_STALE"));
        scene.trashDeletions.push(ids);
        scene.rows.splice(0, scene.rows.length, ...scene.rows.filter((item) => !ids.includes(item.id)));
        return Promise.resolve({ status: "complete", outcomes: ids.map((id) => ({ id, status: "deleted" })) });
      },
      albums: () => scene.albumList?.() ?? Promise.resolve({ items: scene.albums }),
      changeAlbum: (change) => {
        if (scene.changeAlbum !== undefined) return scene.changeAlbum(change);
        const refused = (why: string) => Promise.reject(rejection(why, "INVALID_ARGUMENT"));
        const held = "mediaId" in change && scene.rows.some((item) => item.id === change.mediaId) ? [String(change.mediaId)] : [];
        if (change.operation === "create") {
          if (scene.albums.some((album) => album.name === change.name)) return refused("An album has this name");
          if (held.length === 0) return refused("Select owned media first");
          const made = { id: `album-${scene.albums.length + 1}`, name: change.name, revision: "1", count: 1, memberIds: held };
          scene.albums.push(made);
          return Promise.resolve({ status: "saved", id: made.id, revision: made.revision });
        }
        const album = scene.albums.find((one) => one.id === change.id && one.revision === change.revision);
        if (album === undefined || held.length === 0) return refused("Album changed. Reopen it before trying again");
        const others = album.memberIds.filter((id) => !held.includes(id));
        album.memberIds = change.operation === "add" ? [...others, ...held] : others;
        album.count = album.memberIds.length;
        album.revision = String(Number(album.revision) + 1);
        return Promise.resolve({ status: "saved", id: album.id, revision: album.revision });
      },
      share: (item) => scene.share?.(item) ?? unimplemented("share"),
      shareMany: (input) => scene.shareMany?.(input) ?? unimplemented("shareMany"),
      keepCapture: (input) => scene.keepCapture?.(input) ?? unimplemented("keepCapture"),
    };
  });
}

/**
 * `AlphaPhotoLibrary`, Android's reviewed photo library, which Alpha's agent reads and changes through: the permitted items outside the trash, newest
 * first, narrowed by kind, favourite and date as asked, one item by id, and changed only through the scene's `changeMany`.
 */
export function alphaPhotoLibrary(scene: PhotosScene): Faked {
  type Used = Exclude<keyof DeviceLibraryPlugin, "addListener">;
  const scope = () => {
    scene.onLibraryScope?.();
    const { scope: kind, images, videos } = scene.access;
    return { scope: kind, imageAccess: images, videoAccess: videos, images: images !== "denied", videos: videos !== "denied",
      canSelectMore: kind !== "full", canEditOthers: kind === "full", locked: scene.locked === true, version: "1" };
  };
  const permitted = () => scene.access.scope === "denied" ? [] : scene.rows.filter((item) => item.trashed !== true);
  const shown = ({ owned: _owned, image: _image, ...item }: FixtureRow) => item;
  return plugin<Pick<DeviceLibraryPlugin, Used>, { libraryChanged: undefined; scopeChanged: unknown }>(() => ({
    scope: () => Promise.resolve(scope()),
    requestAccess: () => Promise.resolve(scope()),
    requestPermissions: () => Promise.resolve(scope()),
    watch: ({ active }) => Promise.resolve({ active }),
    page: ({ kind, favorites, from, to, limit = 20 }) => {
      const items = permitted().filter((item) => (kind === undefined || kind === "all" || item.kind === kind)
        && (favorites === undefined || (item.favorite === true) === favorites) && (from === undefined || item.date >= from) && (to === undefined || item.date <= to))
        .sort((a, b) => b.date - a.date);
      return Promise.resolve({ ...scope(), items: items.slice(0, limit).map(shown), next: items.length > limit ? "older" : "" });
    },
    inspect: ({ id }) => {
      const item = permitted().find((row) => row.id === id);
      return item === undefined ? Promise.reject(rejection("This item is unavailable", "NOT_FOUND")) : Promise.resolve(shown(item));
    },
    validate: ({ items }) => Promise.resolve({ items: items.map(({ id, revision }) => {
      const item = permitted().find((row) => row.id === id);
      return item === undefined ? { id, status: "missing" } : (item.mutationRevision ?? item.revision) === revision ? { id, status: "current" } : { id, status: "changed", item: shown(item) };
    }) }),
    changes: () => Promise.resolve({ reset: true }),
    requestChange: ({ operation, items }) => scene.changeMany?.({ operation, items }) ?? Promise.reject(new Error("No matching photo change")),
    share: ({ items }) => Promise.resolve({ status: "opened", count: items.length }),
  }));
}
