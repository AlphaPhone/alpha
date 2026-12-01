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
  /** The deletions from the trash the phone prepared and has not yet carried out or cancelled, by confirmation. */
  readonly preparedTrash: Map<string, string[]>;
}

export function photosScene(): PhotosScene {
  return {
    access: { scope: "denied", images: "denied", videos: "denied" },
    rows: [row(3, "Park.jpg", false), row(2, "Camera.jpg", true, `data:image/jpeg;base64,${boardingPass}`), row(1, "Original.jpg", false)],
    watching: false, changed: () => {}, promptCount: 0, settingsOpens: 0, readCount: 0, saves: [], editLookups: [], albums: [], preparedTrash: new Map(),
  };
}

type PhotoPermissions = Pick<PermittedPhotosPlugin, "libraryAccess" | "requestLibraryAccess" | "openLibrarySettings">;

function photoPermissions(scene: PhotosScene): PhotoPermissions {
  return {
    libraryAccess: () => Promise.resolve(scene.access),
    requestLibraryAccess() {
      scene.promptCount++;
      scene.access = { scope: "full", images: "full", videos: "denied" };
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
    | "thumbnails" | "beginEdit" | "previewEdit" | "saveEdit" | "editResult" | "cancelEdit" | "albums" | "openLibrarySettings" | "changeMany" | "changeAlbum"
    | "prepareDeleteTrash" | "cancelDeleteTrash" | "deletePreparedTrash";
  type Originals = { readMessagePicture(input: Reviewed): Promise<FixturePicture>; readEmailPicture(input: Reviewed): Promise<FixturePicture> };
  return plugin<Pick<PhotosPlugin, Used> & Originals, { libraryChanged: undefined }>((emit) => {
    scene.changed = () => { if (scene.watching) emit("libraryChanged", undefined); };
    const listed = (rows: readonly ListedRow[], thumbnails?: boolean) => rows.map(({ image, ...row }) => thumbnails ? { ...row, image } : row);
    const owned = () => scene.rows.filter((item) => item.owned).map(({ owned: _owned, ...item }) => ({
      ...item,
      id: ownedKey(item),
    }));
    const available = () => scene.access.scope === "denied" ? owned() : scene.rows;
    const selectedPicture = (input: Reviewed) => {
      const item = scene.access.scope === "denied" ? undefined : scene.rows.find((row) => row.id === input.id && row.mutationRevision === input.revision);
      return item && scene.selectedPicture ? scene.selectedPicture(input) : Promise.reject(new Error("This picture is unavailable"));
    };
    const session = "alpha-test-photo-edit";
    const preview = { sessionId: session, operationId: session, image: photo, width: 1, height: 1, reduced: false, maxEdge: 1024, filter: "none", canReplace: true };
    let nextRowId = Math.max(0, ...scene.rows.map((item) => Number(ownedKey(item).replace(/^v:/, "")) || 0));
    let activeSession: string | undefined;
    let confirmations = 0;
    let beganEdit = false;
    const savedEdits = new Map<string, { id: string; revision: string; replaced: boolean }>();
    return {
      ...photoPermissions(scene),
      watchLibrary({ active }) {
        scene.watching = active;
        return Promise.resolve({ active });
      },
      list: ({ album, limit, thumbnails, trashed = false }) => {
        const binned = (item: { trashed?: boolean }) => (item.trashed === true) === trashed;
        const permittable = (album === "camera" ? scene.rows.filter((item) => item.owned) : scene.rows).filter(binned);
        const availableOwned = album === "camera" ? owned().filter(binned).slice(0, limit) : owned().filter(binned);
        return Promise.resolve(scene.access.scope === "denied"
          ? { items: listed(availableOwned, thumbnails), next: "" }
          : { items: listed(permittable.slice(0, limit), thumbnails), next: "", access: scene.access });
      },
      async listPermitted({ before, query, thumbnails }: Parameters<PhotosPlugin["listPermitted"]>[0] = {}) {
        const rows = scene.rows.filter((item) => query === undefined || item.name.toLowerCase().includes(query.toLowerCase()));
        const page = { items: listed(before === undefined ? rows.slice(0, 2) : rows.slice(2), thumbnails), next: before === undefined && rows.length > 2 ? "next" : "", access: scene.access };
        await scene.listPermittedGate?.(query);
        return page;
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
        if (!scene.rows.some((item) => item.id === id && item.revision === revision)) return Promise.reject(new Error("This item changed"));
        activeSession = session;
        beganEdit = true;
        savedEdits.delete(session);
        return Promise.resolve(preview);
      },
      previewEdit: ({ sessionId, filter }) => activeSession === session && sessionId === session
        ? Promise.resolve({ ...preview, filter }) : Promise.reject(new Error("The session closed")),
      saveEdit({ sessionId, filter }) {
        if (activeSession !== session || sessionId !== session) return Promise.reject(new Error("The session closed"));
        nextRowId = Math.max(nextRowId, ...scene.rows.map((item) => Number(ownedKey(item).replace(/^v:/, "")) || 0)) + 1;
        const copy = row(nextRowId, "Edited copy.jpg", true);
        scene.rows.unshift(copy);
        scene.saves.push(filter);
        savedEdits.set(session, { id: copy.id, revision: copy.revision, replaced: false });
        return Promise.resolve({ status: "saved", operationId: session, id: copy.id, revision: copy.revision, replaced: false });
      },
      editResult({ operationId }) {
        scene.editLookups.push(operationId);
        const saved = savedEdits.get(operationId);
        if (saved !== undefined) return Promise.resolve({ status: "saved", operationId, id: saved.id, revision: saved.revision, replaced: saved.replaced });
        if (!beganEdit && operationId === session) {
          const persisted = owned()[0];
          if (persisted !== undefined) return Promise.resolve({ status: "saved", operationId, id: persisted.id, revision: persisted.revision, replaced: false });
        }
        return Promise.resolve({ status: "not-started" });
      },
      changeMany: (input) => scene.changeMany?.(input) ?? Promise.reject(new Error("No matching photo change")),
      cancelEdit: () => {
        activeSession = undefined;
        beganEdit = true;
        savedEdits.delete(session);
        return Promise.resolve();
      },
      prepareDeleteTrash: (selection) => {
        const binned = scene.rows.filter((item) => item.trashed === true);
        const asked = "items" in selection ? selection.items : binned.map((item) => ({ id: item.id, revision: item.mutationRevision ?? item.revision }));
        const found = asked.flatMap(({ id, revision }) => binned.filter((item) => item.id === id && (item.mutationRevision ?? item.revision) === revision));
        if (found.length !== asked.length) return Promise.reject(rejection("The trash changed", "LIBRARY_STALE"));
        const confirmation = `trash-${++confirmations}`;
        scene.preparedTrash.set(confirmation, found.map((item) => item.id));
        return Promise.resolve({ confirmation, count: found.length });
      },
      cancelDeleteTrash: ({ confirmation }) => {
        scene.preparedTrash.delete(confirmation);
        return Promise.resolve();
      },
      deletePreparedTrash: ({ confirmation }) => {
        const ids = scene.preparedTrash.get(confirmation);
        if (ids === undefined) return Promise.reject(rejection("No deletion is prepared", "INVALID_ARGUMENT"));
        scene.preparedTrash.delete(confirmation);
        scene.rows.splice(0, scene.rows.length, ...scene.rows.filter((item) => !ids.includes(item.id)));
        return Promise.resolve({ status: "deleted", deletedIds: ids, skippedIds: [], failedIds: [] });
      },
      albums: () => Promise.resolve({ items: scene.albums }),
      changeAlbum: (change) => {
        if (change.operation !== "create") return Promise.reject(rejection("No matching album change", "INVALID_ARGUMENT"));
        if (scene.albums.some((album) => album.name === change.name)) return Promise.reject(rejection("An album has this name", "ALBUM_EXISTS"));
        const made = { id: `album-${scene.albums.length + 1}`, name: change.name, revision: "1", count: 0, memberIds: [] };
        scene.albums.push(made);
        return Promise.resolve({ status: "saved", id: made.id, revision: made.revision });
      },
    };
  });
}

/** Android's reviewed photo library, which Alpha's agent reads: the permitted items outside the trash, newest first, narrowed by kind, favourite and date as asked, and one item by id. */
export function alphaPhotoLibrary(scene: PhotosScene): Faked {
  return plugin<Pick<DeviceLibraryPlugin, "page" | "inspect">>(() => {
    const permitted = () => scene.access.scope === "denied" ? [] : scene.rows.filter((item) => item.trashed !== true);
    const shown = ({ owned: _owned, image: _image, ...item }: FixtureRow) => item;
    return {
      page: ({ kind, favorites, from, to, limit = 20 }) => {
        const items = permitted().filter((item) => (kind === undefined || kind === "all" || item.kind === kind)
          && (favorites === undefined || (item.favorite === true) === favorites) && (from === undefined || item.date >= from) && (to === undefined || item.date <= to))
          .sort((a, b) => b.date - a.date);
        const { scope, images, videos } = scene.access;
        return Promise.resolve({
          scope, imageAccess: images, videoAccess: videos, images: images !== "denied", videos: videos !== "denied",
          canSelectMore: scope !== "full", canEditOthers: scope === "full", locked: false, version: "1",
          items: items.slice(0, limit).map(shown), next: items.length > limit ? "older" : "",
        });
      },
      inspect: ({ id }) => {
        const item = permitted().find((row) => row.id === id);
        return item === undefined ? Promise.reject(rejection("This item is unavailable", "NOT_FOUND")) : Promise.resolve(shown(item));
      },
    };
  });
}
