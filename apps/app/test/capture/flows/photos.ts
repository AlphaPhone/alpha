import fs from "node:fs";
import path from "node:path";
import type { Page } from "playwright";
import type { Scene } from "../../fakes/scene.ts";
import { textReview } from "../../fakes/text-review.ts";
import type { AreaFlows, Capture, Json, PhoneWorld } from "../flow.ts";

const picture = (name: string) => path.resolve(import.meta.dirname, "../../fakes/img", name);
const webp = (name: string) => `data:image/webp;base64,${fs.readFileSync(picture(name)).toString("base64")}`;
const pictures = [webp("news.webp"), webp("enclave.webp"), webp("nopa.webp")];

const button = (page: Page, name: string | RegExp) => page.getByRole("button", { name, exact: typeof name === "string" }).first();
const tap = (page: Page, name: string | RegExp) => button(page, name).click();
const onTop = (page: Page, name: string) => page.getByRole("dialog").or(page.getByRole("alertdialog")).last().getByRole("button", { name, exact: true }).first().click();

async function menu(page: Page, trigger: string, item: string) {
  await tap(page, trigger);
  await page.getByRole("menuitem", { name: item, exact: true }).first().click();
}

/** The phone's library given real pictures, a video and more days, as `argument` carries the pictures. */
function stocked(world: PhoneWorld, argument: Json) {
  const [news, enclave, nopa] = argument as [string, string, string];
  const day = 86_400_000;
  const now = Date.now();
  const row = (id: number, name: string, image: string, back: number, extra: Record<string, unknown> = {}) => ({
    id: `m:external_primary:i:${String(id)}`, name, owned: false, kind: "image", image, date: now - back, width: 1200, height: 800, size: 240_000, revision: `rev-image-${String(id)}`, mutationRevision: `rev-image-${String(id)}`, ...extra,
  });
  world.photos.rows.splice(0, world.photos.rows.length,
    row(9, "Harbour at dusk.webp", news, 60_000),
    row(8, "Keys.webp", enclave, 120_000, { owned: true }),
    { ...row(7, "Dinner clip.mp4", nopa, 3_600_000), id: "m:external_primary:v:7", kind: "video", duration: 5, path: `${location.origin}/_alpha_video_/clip.mp4` },
    row(6, "Nopa.webp", nopa, day + 3_600_000),
    row(5, "A photo with a very long name that will not fit on one line of the info sheet.webp", news, day + 7_200_000),
    row(4, "Archive.webp", enclave, 9 * day),
    row(3, "Last month.webp", nopa, 40 * day),
  );
  world.photos.changed();
}

async function openPhotos({ page, open, onPhone }: Capture) {
  await onPhone(stocked, pictures);
  await open("Photos");
  await page.getByRole("region", { name: "Photos" }).or(page.locator("section[aria-label=Photos]")).first().waitFor();
  await page.waitForTimeout(1200);
  await everything(page);
}

/** The library's later pages listed too: a change reloads it to its first page, and Alpha can name only what is listed. */
async function everything(page: Page) {
  if (await button(page, "Show more").isVisible()) await tap(page, "Show more");
  await page.waitForTimeout(600);
}

/** The tile named `name` opened, the library's later pages listed first where it is not yet on the screen. */
async function openTile(page: Page, name: string) {
  for (let step = 0; step < 8 && !(await button(page, name).isVisible()); step += 1) {
    if (await button(page, "Show more").isVisible()) await tap(page, "Show more");
    await page.waitForTimeout(1500);
  }
  await tap(page, name);
}

/** A finger's swipe across the viewer, to the next item. */
async function swipe(page: Page) {
  await page.mouse.move(320, 420);
  await page.mouse.down();
  await page.mouse.move(60, 420, { steps: 8 });
  await page.mouse.up();
  await page.waitForTimeout(800);
}


/** Two fingers on the screen around (`x`, `y`), moved from `from` to `to` apart, as the touchscreen sends them. */
async function pinch(page: Page, [x, y]: readonly [number, number], from: number, to: number) {
  const session = await page.context().newCDPSession(page);
  const fingers = (gap: number) => [{ x: x - gap / 2, y, id: 1 }, { x: x + gap / 2, y, id: 2 }];
  await session.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: fingers(from) });
  for (let step = 1; step <= 8; step += 1) await session.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: fingers(from + ((to - from) * step) / 8) });
  await session.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await session.detach();
  await page.waitForTimeout(700);
}

/** A finger's drag across the open photo, from (`x`, `y`) by (`dx`, `dy`). */
async function drag(page: Page, [x, y]: readonly [number, number], [dx, dy]: readonly [number, number]) {
  await page.mouse.move(x, y);
  await page.mouse.down();
  await page.mouse.move(x + dx, y + dy, { steps: 10 });
  await page.mouse.up();
  await page.waitForTimeout(600);
}

/** The phone's video file, a short clip, served where the phone's media server keeps it. */
async function servedClip(page: Page) {
  const clip = fs.readFileSync(picture("clip.webm"));
  await page.route(/_alpha_video_\/clip\.mp4/, (route) => route.fulfill({ status: 200, contentType: "video/webm", body: clip }));
}

/** The answer each next phone change gets, which `answering` reads in the page: carried out, refused for a change, declined or unknown. */
type Answer = "carried" | "partly" | "declined" | "unknown";

/** An album as the phone keeps it. */
interface Kept { readonly id: string; name: string; revision: string; memberIds: string[] }

/**
 * The phone's library answers each change Photos sends as the page's `photosAnswer` says, at a new revision; it runs in the page. Its albums answer as
 * eliza's `OwnedAlbums.change` through `AlphaPhotosPlugin.changeAlbum`: a new one without a photo is refused, which is all Alpha sends
 * (`photos.vibe`, `albumWritten`), and no refusal has a code.
 */
function answering(world: PhoneWorld) {
  const page = globalThis as unknown as { photosAnswer?: Answer; photosGate?: Promise<void>; photosAlbums?: Kept[] };
  const gate = () => page.photosGate ?? Promise.resolve();
  const opened = <Receipt>(receipt: Receipt) => page.photosAnswer === "unknown" ? Promise.reject(new Error("Android sharing could not open")) : Promise.resolve(receipt);
  const done = { favorite: "favorited", unfavorite: "unfavorited", trash: "trashed", restore: "restored" } as const;
  world.photos.changeMany = ({ operation, items }) => {
    const answer = page.photosAnswer ?? "carried";
    if (answer === "declined") return Promise.reject(Object.assign(new Error("The owner declined Android's confirmation"), { code: "LIBRARY_DECLINED" }));
    const outcomes = items.map(({ id }, index) => {
      const row = world.photos.rows.find((one) => one.id === id);
      if (row === undefined || (answer === "partly" && index === 0)) return { id, status: "stale" };
      if (answer === "unknown") return { id, status: "unverified" };
      if (operation === "favorite" || operation === "unfavorite") row.favorite = operation === "favorite";
      else Object.assign(row, { trashed: operation === "trash", expiresAt: Date.now() + 29 * 86_400_000 });
      row.mutationRevision = `rev-${operation}-${String((Date.now() % 1_000_000_000) + index + 1)}`;
      return { id, status: done[operation], item: row };
    });
    world.photos.changed();
    return Promise.resolve({ status: answer === "partly" ? "partial" : "complete", outcomes });
  };
  world.photos.share = () => gate().then(() => opened({ status: "opened" }));
  world.photos.shareMany = ({ items }) => gate().then(() => opened({ status: "opened", count: items.length }));
  const changeMany = world.photos.changeMany;
  world.photos.changeMany = (input) => gate().then(() => changeMany(input));
  const kept = (): Kept[] => (page.photosAlbums ??= []);
  const refused = (why: string) => Promise.reject(new Error(why));
  world.photos.albumMembers = (id) => kept().find((one) => one.id === id)?.memberIds ?? [];
  world.photos.albumList = () => Promise.resolve({ items: kept().map((album) => {
    const listed = album.memberIds.filter((id) => world.photos.rows.some((row) => row.id === id && row.trashed !== true));
    return { ...album, memberIds: listed, count: listed.length };
  }) });
  const changeAlbum: NonNullable<typeof world.photos.changeAlbum> = (change) => {
    if (change.operation === "create") return refused(kept().length >= 24 ? "At most 24 custom albums are supported" : "Select owned media first");
    const album = kept().find((one) => one.id === change.id);
    if (album === undefined) return refused("Album is no longer available");
    if (album.revision !== change.revision) return refused("Album changed. Reopen it before trying again");
    if (change.operation === "add" && !world.photos.rows.some((row) => row.id === change.mediaId && (row.mutationRevision ?? row.revision) === change.mediaRevision)) return refused("Album could not be saved. Reload albums before trying again");
    if (change.operation === "remove" && !album.memberIds.includes(change.mediaId)) return refused("Media is no longer in this album");
    album.revision = `album-rev-${String(Number(album.revision.split("-").at(-1)) + 1)}`;
    if (change.operation === "delete") kept().splice(kept().indexOf(album), 1);
    if (change.operation === "rename") album.name = change.name;
    if (change.operation === "add") album.memberIds = [...album.memberIds.filter((id) => id !== change.mediaId), change.mediaId];
    if (change.operation === "remove") album.memberIds = album.memberIds.filter((id) => id !== change.mediaId);
    world.photos.changed();
    return Promise.resolve({ status: change.operation === "delete" ? "deleted" : "saved", id: album.id, revision: album.revision });
  };
  world.photos.changeAlbum = (change) => gate().then(() => page.photosAnswer === "unknown"
    ? refused("Album could not be saved. Reload albums before trying again") : changeAlbum(change));
}

/**
 * Albums the earlier Alpha made on this phone, `argument` their names each with its photos' ids. It made an album with a photo in it
 * (`camera-adapter.ts` at `origin/develop-old`), and the phone keeps its albums in the file this Alpha reads (eliza's `OwnedAlbums`), so they are still here.
 */
function earlierAlbums(_world: PhoneWorld, argument: Json) {
  (globalThis as unknown as { photosAlbums?: Kept[] }).photosAlbums = (argument as [string, string[]][]).map(([name, memberIds], at) => ({ id: `album-${String(at + 1)}`, name, revision: "album-rev-1", memberIds: [...memberIds] }));
}

/** The phone's answers to the changes sent from now on held back until `letGo`. */
async function hold(capture: Capture) {
  await capture.onPhone(() => {
    const page = globalThis as unknown as { photosGate?: Promise<void>; photosLet?: () => void };
    page.photosGate = new Promise((resolve) => { page.photosLet = resolve; });
  });
}

/** What `hold` held back answered, and what came of it given time to show. */
async function letGo(capture: Capture) {
  await capture.onPhone(() => {
    const page = globalThis as unknown as { photosGate?: Promise<void>; photosLet?: () => void };
    page.photosGate = undefined;
    page.photosLet?.();
  });
  await capture.page.waitForTimeout(2500);
}

/** Android's answer to what Alpha may see, as the owner changed it in Settings. */
async function allowed(capture: Capture, access: "full" | "no-videos" | "selected" | "denied") {
  await capture.onPhone((world, argument) => {
    world.photos.access = argument === "full" ? { scope: "full", images: "full", videos: "full" }
      : argument === "no-videos" ? { scope: "partial", images: "full", videos: "denied" }
        : argument === "selected" ? { scope: "selected", images: "selected", videos: "selected" }
          : { scope: "denied", images: "denied", videos: "denied" };
    world.photos.changed();
  }, access);
  await capture.page.waitForTimeout(2500);
}

/** The phone's item of `argument` moved into Android's trash by another app; it runs in the page. */
function binned(world: PhoneWorld, argument: Json) {
  for (const row of world.photos.rows) if (Array.isArray(argument) && argument.includes(row.id)) Object.assign(row, { trashed: true, expiresAt: Date.now() + 29 * 86_400_000 });
  world.photos.changed();
}

/** Every later page of the list showing listed too. */
async function allListed(page: Page) {
  for (let pages = 0; pages < 60; pages += 1) {
    await page.waitForTimeout(700);
    const more = button(page, "Show more");
    if (await more.isVisible()) await more.click({ timeout: 10_000 }).catch(() => undefined);
    else if (pages > 0 && (await page.getByRole("status", { name: "Loading photos" }).count()) === 0) return;
  }
}

/** The library listed in full again, after a change reads its first page again. */
const relist = async (page: Page) => {
  await page.waitForTimeout(800);
  await allListed(page);
};

/** The grid's selection begun, and `names` chosen in it. */
async function picked(page: Page, ...names: string[]) {
  await menu(page, "Photos tools", "Select");
  for (const name of names) await tap(page, name);
  await page.waitForTimeout(400);
}

/** The page's photo library seeded with `count` copies of a small picture as this browser keeps them, in Recently deleted or not. */
async function seeded(page: Page, count: number, trashed: boolean) {
  await page.evaluate(async ({ image, count: rows, trashed: gone }) => {
    const file = await (await fetch(image)).blob();
    const database = await new Promise<IDBDatabase>((resolve, reject) => {
      const open = indexedDB.open("alpha-photo-library");
      open.onsuccess = () => resolve(open.result);
      open.onerror = () => reject(new Error("The browser keeps no photo library"));
    });
    const tx = database.transaction(["captures", "originals"], "readwrite");
    for (let row = 1; row <= rows; row += 1) {
      const created = Date.now() - row * 60_000;
      const id = `browser:${String(created)}:${crypto.randomUUID()}`;
      tx.objectStore("captures").put({ id, mimeType: file.type, size: file.size, name: `Roll ${String(row).padStart(3, "0")}.webp`, width: 1200, height: 800, created, thumbnail: image, revision: `roll-${String(row)}`, ...(gone ? { trashedAt: Date.now() } : {}) });
      tx.objectStore("originals").put(file, id);
    }
    await new Promise<void>((resolve) => { tx.oncomplete = () => resolve(); });
    database.close();
  }, { image: pictures[0] ?? "", count, trashed });
}

/** The capture `name` put back in the library by another tab, at a new revision this tab has not read. */
async function recoveredElsewhere(page: Page, name: string) {
  await page.evaluate(async (called) => {
    const open = indexedDB.open("alpha-photo-library");
    const database = await new Promise<IDBDatabase>((resolve) => { open.onsuccess = () => resolve(open.result); });
    const tx = database.transaction("captures", "readwrite");
    const rows = tx.objectStore("captures");
    const all = rows.getAll();
    all.onsuccess = () => {
      for (const one of all.result as { name?: string; trashedAt?: number }[]) {
        const { trashedAt: _gone, ...kept } = one;
        if (one.name === called) rows.put({ ...kept, revision: "changed-in-another-tab" });
      }
    };
    await new Promise<void>((resolve) => { tx.oncomplete = () => resolve(); });
    database.close();
  }, name);
}

/** Every album of this browser changed by another tab, at a new revision this tab has not read. */
async function albumsRevised(page: Page) {
  await page.evaluate(async () => {
    const open = indexedDB.open("alpha-photo-library");
    const database = await new Promise<IDBDatabase>((resolve) => { open.onsuccess = () => resolve(open.result); });
    const tx = database.transaction("albums", "readwrite");
    const all = tx.objectStore("albums").getAll();
    all.onsuccess = () => {
      for (const one of all.result as { kind?: string }[]) if (one.kind === "browser") tx.objectStore("albums").put({ ...one, revision: crypto.randomUUID() });
    };
    await new Promise<void>((resolve) => { tx.oncomplete = () => resolve(); });
    database.close();
  });
}

/** `count` albums made by another tab of this browser. */
async function albumsElsewhere(page: Page, count: number) {
  await page.evaluate(async (made) => {
    const open = indexedDB.open("alpha-photo-library");
    const database = await new Promise<IDBDatabase>((resolve) => { open.onsuccess = () => resolve(open.result); });
    const tx = database.transaction("albums", "readwrite");
    for (let at = 1; at <= made; at += 1) tx.objectStore("albums").add({ kind: "browser", id: crypto.randomUUID(), revision: crypto.randomUUID(), name: `Album ${String(at)}`, memberIds: [] });
    await new Promise<void>((resolve) => { tx.oncomplete = () => resolve(); });
    database.close();
  }, count);
}

/** The browser's storage refusing every write until `storageBack`, as a full disk does. */
async function storageFull(page: Page) {
  await page.evaluate(() => {
    const kept = IDBDatabase.prototype as { transaction: (this: IDBDatabase, ...asked: Parameters<IDBDatabase["transaction"]>) => IDBTransaction };
    const { transaction } = kept;
    kept.transaction = function refused(...asked) {
      if (asked[1] === "readwrite") throw new DOMException("The disk is full", "QuotaExceededError");
      return transaction.apply(this, asked);
    };
    Object.assign(globalThis, { storageBack: () => { kept.transaction = transaction; } });
  });
}

/** The browser's storage taking writes again. */
async function storageBack(page: Page) {
  await page.evaluate(() => { (globalThis as unknown as { storageBack: () => void }).storageBack(); });
}

/** A video of `seconds`, or an image of none, kept as this browser keeps its captures. */
async function filmed(page: Page, name: string, film: string, type: string, seconds?: number) {
  const poster = pictures[2] ?? "";
  await page.evaluate(async ({ film: bytes, poster: thumbnail, name: called, seconds: duration, type: kind }) => {
    const blob = new Blob([Uint8Array.from(atob(bytes), (one) => one.charCodeAt(0))], { type: kind });
    const open = indexedDB.open("alpha-photo-library");
    const database = await new Promise<IDBDatabase>((resolve) => { open.onsuccess = () => resolve(open.result); });
    const created = Date.now() - 30_000;
    const id = `browser:${String(created)}:${crypto.randomUUID()}`;
    const tx = database.transaction(["captures", "originals"], "readwrite");
    tx.objectStore("captures").put({ id, mimeType: blob.type, size: blob.size, name: called, width: 480, height: 320, created, duration, thumbnail });
    tx.objectStore("originals").put(blob, id);
    await new Promise<void>((resolve) => { tx.oncomplete = () => resolve(); });
    database.close();
  }, { film, poster, name, type, seconds });
}

/** Photos left for Home, swiping at the height `y`, and opened again, so that it reads the library afresh. */
async function reopened(capture: Capture, y = 420) {
  const front = capture.page.locator("[data-alpha-home-layer]:not([inert])");
  for (let step = 0; step < 6 && (await front.count()) === 0; step += 1) await leave(capture.page, y);
  await capture.open("Photos");
  await capture.page.waitForTimeout(1500);
}

/** Back in a browser: a finger's swipe in from the left edge. */
async function leave(page: Page, y: number) {
  const session = await page.context().newCDPSession(page);
  await session.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [{ x: 4, y }] });
  for (const x of [30, 70, 120, 160]) await session.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [{ x, y }] });
  await session.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
  await session.detach();
  await page.waitForTimeout(1000);
}

/** The answer the phone's next changes get. */
async function answers(capture: Capture, answer: Answer) {
  await capture.onPhone((_world, next) => { (globalThis as unknown as { photosAnswer?: Json }).photosAnswer = next; }, answer);
}

/** Photos in a browser, holding `names` chosen one by one from the image chooser and saved. */
async function chosen(capture: Capture, ...names: string[]) {
  const { page } = capture;
  await capture.open("Photos");
  await button(page, "Photos tools").waitFor();
  for (const name of names) {
    await menu(page, "Photos tools", "Choose image");
    await page.getByLabel("Image file").setInputFiles(picture(name));
    await page.getByRole("img", { name: "Selected image preview" }).waitFor();
    await tap(page, "Save to Photos");
    await page.getByRole("dialog", { name: "Choose an image" }).waitFor({ state: "hidden" });
  }
  await page.waitForTimeout(800);
}

/** The tiles of the grid, in order. */
const tiles = (page: Page) => page.locator("[data-alpha-media-key]");

/** What the resident's reply says of a Photos request it left for review: eliza's `agent-host/src/device-actions/proposal/action.vibe`, `reviewText`. */
const reviewWords = "Review this request on your phone before it can run.";

/**
 * The agent's next turn: the Photos request `operation` proposed as `id`. It carries no message, since Alpha's turns ask no direct request of every
 * family (`apps/app/src/assistant/views.vibe`; eliza's `agent-host/src/device-actions/proposal/family.vibe`, `directRequests`, and its
 * `device-surfaces.test.vibe`, where every Photos proposal is `bound: false`).
 */
function proposes(world: Scene, id: string, operation: Parameters<typeof textReview>[2]) {
  const review = world.telephony.textReview ?? textReview(world.notes.owner, id, operation);
  world.telephony.textReview = review;
  Object.assign(review.proposal, { id, state: "pending", expiresAt: new Date(Date.now() + 10 * 60_000).toISOString() });
  review.proposal.payload.operation = operation;
  world.ask.nextReplyChunks = [reviewWords];
  world.ask.nextActions = () => [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: id, state: "pending", executed: false, approvalRequired: true, awaitingUserInput: true } }];
}

/** The conversation opened over Photos from its dock. */
async function converse(page: Page) {
  await tap(page, "Open conversation");
  await page.getByLabel("Message Alpha").waitFor();
  await page.waitForTimeout(800);
}

/** `words` said to the open conversation, its reply waited for, and the card it never draws given time to show. */
async function said(page: Page, words: string, reply = reviewWords) {
  const replies = page.getByText(reply);
  const before = await replies.count();
  await page.getByLabel("Message Alpha").fill(words);
  await tap(page, "Send");
  await replies.nth(before).waitFor({ timeout: 30_000 });
  await page.waitForTimeout(5000);
  if (await button(page, "Approve").isVisible()) throw new Error("a card was drawn");
}

/** A photo opened in Photos, and the agent asked to share it: proposed for review, with no card to approve it. */
async function shareProposed(capture: Capture, id: string) {
  const { page, world } = capture;
  await answered(capture);
  await tap(page, "Harbour at dusk.webp");
  await button(page, "Back from photo").waitFor();
  await page.waitForTimeout(800);
  await converse(page);
  proposes(world, id, { type: "photos_share", ids: [item(9)] });
  await said(page, "share this photo");
}

/** Settings opened from Home at About, Agent activity, where the phone's actions are listed. */
async function agentActivity({ page, press, open }: Capture) {
  await press("home");
  await page.waitForTimeout(1500);
  await open("Settings");
  for (const title of ["About", "Agent activity"]) {
    const row = page.getByRole("button", { name: title }).last();
    await row.scrollIntoViewIfNeeded();
    await row.click();
    await page.waitForTimeout(1500);
  }
}

const item = (n: number) => `m:external_primary:i:${String(n)}`;

/** Photos opened over the phone's library as `stocked` and `answering` leave it. */
async function answered(capture: Capture) {
  await capture.onPhone(answering);
  await openPhotos(capture);
}

/** `argument`: `[picture, count, trashed]`, so many photos of a burst taken before the rest, in Recently deleted or not; it runs in the page. */
function burst(world: PhoneWorld, argument: Json) {
  const [image, count, trashed] = argument as [string, number, boolean];
  for (let shown = 1; shown <= count; shown += 1) {
    const id = 1000 - shown;
    world.photos.rows.push({
      id: `m:external_primary:i:${String(id)}`, name: `Burst ${String(shown).padStart(3, "0")}.webp`, owned: false, kind: "image", image, date: Date.now() - 41 * 86_400_000 - shown * 60_000,
      width: 1200, height: 800, size: 240_000, revision: `rev-image-${String(id)}`, mutationRevision: `rev-image-${String(id)}`,
      ...(trashed ? { trashed, expiresAt: Date.now() + 29 * 86_400_000 } : {}),
    });
  }
  world.photos.rows.sort((one, other) => other.date - one.date);
  world.photos.changed();
}

/** The list showing scrolled to its end, or back to its start. */
async function scrolled(page: Page, end: boolean) {
  await page.mouse.move(195, 500);
  for (let step = 0; step < 14; step += 1) await page.mouse.wheel(0, end ? 4000 : -4000);
  await page.waitForTimeout(1500);
}

/** The phone's library, and its journal of edits by operation, kept for the page's next load, which `phoneKept` reads, as a phone keeps its own through Alpha's restart. */
async function phoneKeeps(capture: Capture, journal: Json, lookup: "answers" | "fails" = "answers") {
  await capture.onPhone((world, argument) => {
    localStorage.setItem("capture-rows", JSON.stringify(world.photos.rows));
    localStorage.setItem("capture-journal", JSON.stringify(argument));
  }, [journal, lookup]);
}

/** Alpha opening over the library and journal `phoneKeeps` kept; it runs in the page. */
function phoneKept(world: PhoneWorld) {
  const rows = localStorage.getItem("capture-rows");
  if (rows === null) return;
  const [journal, lookup] = JSON.parse(localStorage.getItem("capture-journal") ?? "[{}]") as [Record<string, string | null>, string];
  world.photos.rows.splice(0, world.photos.rows.length, ...(JSON.parse(rows) as typeof world.photos.rows));
  world.photos.editJournal = journal;
  if (lookup === "fails") world.photos.lookupGate = () => Promise.reject(new Error("Saved-copy outcome could not be confirmed"));
}

/** Each copy a save adds to the phone's library dated when it was saved, as MediaStore dates what Alpha inserts; it runs in the page. */
function datedNow(world: PhoneWorld) {
  const { rows } = world.photos;
  const add = rows.unshift.bind(rows);
  rows.unshift = (...copies) => add(...copies.map((copy) => ({ ...copy, date: Date.now() })));
}

/**
 * The copy a save made on the phone, `argument` its number, the picture it was made of and the look it took, as `OwnedPhotoEdits.save` publishes it:
 * a photo of Alpha's own named for its edit, which the journal answers for; it runs in the page.
 */
async function savedCopy(world: PhoneWorld, argument: Json) {
  const [id, image, look] = argument as [number, string, string];
  const picture = new Image();
  picture.src = image;
  await picture.decode();
  const canvas = Object.assign(document.createElement("canvas"), { width: picture.naturalWidth, height: picture.naturalHeight });
  const paint = canvas.getContext("2d");
  if (paint === null) throw new Error("The page draws no picture");
  paint.filter = look;
  paint.drawImage(picture, 0, 0);
  world.photos.rows.unshift({
    id: `m:external_primary:i:${String(id)}`, name: `Alpha-edit-${String(id)}.png`, owned: true, kind: "image", image: canvas.toDataURL("image/jpeg", 0.9), date: Date.now(),
    width: canvas.width, height: canvas.height, size: 240_000, revision: `rev-image-${String(id)}`, mutationRevision: `rev-image-${String(id)}`,
  });
  world.photos.changed();
}

/** Each preview of an edit, and each crop frame, held back until `previewed` answers it. */
async function previewsHeld(capture: Capture) {
  await capture.onPhone((world) => {
    const library = globalThis as unknown as { previewed?: (ok: boolean) => void };
    world.photos.previewGate = () => new Promise<void>((resolve, reject) => { library.previewed = (ok) => { if (ok) resolve(); else reject(new Error("Preview unavailable")); }; });
  });
}

/** The preview held answered, and the ones after it answered at once. */
async function previewed(capture: Capture, ok: boolean) {
  await capture.onPhone((world, answer) => {
    world.photos.previewGate = undefined;
    (globalThis as unknown as { previewed?: (ok: Json) => void }).previewed?.(answer);
  }, ok);
}

/**
 * Delete pressed on what is chosen in Recently deleted, as the phone answers it. While Photos has access, `AlphaPhotosPlugin.list` names every item,
 * one Alpha saved too, by its library key (eliza's `PermittedMediaCatalog.metadata`), and `AlphaPhotosPlugin.prepareDeleteTrash` takes only the keys of
 * `OwnedMediaLibrary` (eliza's `TrashDeleteRequest.named`), so it refuses what Photos names. `left` items are still in the trash.
 */
async function foreverRefused({ page }: Capture, left: number) {
  await tap(page, "Delete");
  await page.waitForTimeout(4000);
  if ((await tiles(page).count()) !== left) throw new Error("the phone deleted what it refuses");
}

/** The open item's Photo actions menu, and `name` chosen from it. */
async function action(page: Page, name: string) {
  await menu(page, "Photo actions", name);
  await page.waitForTimeout(1200);
}

/** Whatever dialog is on top. */
const topmost = (page: Page) => page.getByRole("alertdialog").or(page.getByRole("dialog")).last();

export const photos: AreaFlows = {
  area: "photos",
  flows: [
    {
      id: "library",
      title: "Browse the library: pages, columns and albums",
      stories: ['spec/app/photos/index.md, "Story: Browse the library"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await onPhone(stocked, pictures);
        await onPhone(burst, [pictures[0] ?? "", 30, false]);
        await capture.open("Photos");
        await button(page, "Show more").waitFor();
        await page.waitForTimeout(800);
        await shot("the first page: 24 of 37 photos, by day");
        await pinch(page, [195, 420], 260, 80);
        await shot("pinched in: five columns, Show more offered at the end of the page");
        await tap(page, "Show more");
        await button(page, "Show more").waitFor({ state: "hidden" });
        await page.waitForTimeout(1200);
        await shot("the next page listed too, nothing more to show");
        await pinch(page, [195, 420], 80, 160);
        await pinch(page, [195, 420], 120, 260);
        await shot("pinched out: three columns");
        await page.mouse.move(195, 500);
        await page.mouse.wheel(0, 800);
        await shot("scrolled to older days");
        await tap(page, "Albums");
        await page.waitForTimeout(800);
        await shot("the Albums tab");
        await tap(page, "Favorites");
        await page.waitForTimeout(1000);
        await shot("the Favorites album, empty");
        await tap(page, "Back to albums");
        await tap(page, "Videos");
        await page.waitForTimeout(1000);
        await shot("the Videos album");
        await tap(page, "Back to albums");
        await tap(page, "Library");
        await tap(page, "Photos tools");
        await shot("the Photos tools menu");
        await page.keyboard.press("Escape");
      },
    },
    {
      id: "library-states",
      title: "The library loading, failing and locked",
      stories: ['spec/app/photos/index.md, "Story: Browse the library"'],
      phone: (world) => {
        const page = globalThis as unknown as { photosListed?: (ok: boolean) => void };
        world.photos.listPermittedGate = () => new Promise<void>((resolve, reject) => {
          page.photosListed = (ok) => { if (ok) resolve(); else reject(new Error("The library is busy")); };
        });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await capture.open("Photos");
        await page.waitForTimeout(1500);
        await shot("loading: the header alone");
        await onPhone(() => { (globalThis as unknown as { photosListed?: (ok: boolean) => void }).photosListed?.(false); });
        await button(page, "Try again").waitFor();
        await shot("couldn't load photos: Try again");
        await onPhone((world) => { world.photos.listPermittedGate = undefined; });
        await tap(page, "Try again");
        await page.waitForTimeout(1500);
        await shot("loaded after trying again");
        await onPhone((world) => {
          world.photos.locked = true;
          world.photos.listPermittedGate = () => Promise.reject(new Error("The phone is locked"));
          world.photos.changed();
        });
        await page.waitForTimeout(2000);
        await shot("the phone locked: unlock, then reopen Photos");
      },
    },
    {
      id: "access",
      title: "Give Photos access, and what shows without it",
      stories: [
        'spec/app/photos/index.md, "Story: Give Photos access"',
        'spec/app/photos/index.md, "Story: See what Alpha took without library access"',
      ],
      phone: (world) => {
        world.photos.access = { scope: "denied", images: "denied", videos: "denied" };
        world.photos.promptAnswer = { scope: "partial", images: "full", videos: "denied" };
      },
      async run(capture) {
        const { page, shot } = capture;
        await openPhotos(capture);
        await shot("without access: only what Alpha took, Allow offered");
        await tap(page, "Allow access");
        await button(page, "Choose items or allow all").waitFor();
        await page.waitForTimeout(1200);
        await everything(page);
        await shot("photos allowed, videos not: the photos, with Choose items or allow all over them");
        await tap(page, "Albums");
        await page.waitForTimeout(1000);
        await shot("photos without videos: the albums");
        await tap(page, "Library");
        await allowed(capture, "selected");
        await button(page, "Dinner clip.mp4").waitFor();
        await shot("limited access: choose more or allow all, the chosen video listed");
        await tap(page, "Harbour at dusk.webp");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(800);
        await shot("a photo open in the viewer, access still limited");
        await allowed(capture, "denied");
        await button(page, "Back from photo").waitFor({ state: "hidden" });
        await shot("access taken away with a photo open: the viewer closed, Open settings");
      },
    },
    {
      id: "access-lost",
      title: "Access refused, widened and taken away, whatever Photos was showing",
      stories: ['spec/app/photos/index.md, "Story: Give Photos access"'],
      phone: (world) => {
        world.photos.access = { scope: "denied", images: "denied", videos: "denied" };
        world.photos.promptAnswer = { scope: "denied", images: "denied", videos: "denied" };
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        const settings = button(page, "Open settings");
        await answered(capture);
        await button(page, "Allow access").waitFor();
        await shot("not asked yet: Allow access");
        await tap(page, "Allow access");
        await settings.waitFor();
        await shot("refused at Android's prompt: Open settings, and no second prompt");
        await settings.click();
        await allowed(capture, "full");
        await relist(page);
        await shot("allowed in Android's Settings: the whole library, videos too");
        await tap(page, "Albums");
        await button(page, "Videos").waitFor();
        await page.waitForTimeout(1000);
        await shot("the albums while videos are allowed: Videos among them");
        await tap(page, "Library");
        await allowed(capture, "no-videos");
        await button(page, "Choose items or allow all").waitFor();
        await relist(page);
        await shot("videos no longer allowed: the photos only, with Choose items or allow all");
        await openTile(page, "Harbour at dusk.webp");
        await button(page, "Back from photo").waitFor();
        await shot("a photo open in the viewer");
        await allowed(capture, "denied");
        await button(page, "Back from photo").waitFor({ state: "hidden" });
        await shot("access lost: the viewer closed, Alpha's own captures only");
        await allowed(capture, "full");
        await relist(page);
        await picked(page, "Harbour at dusk.webp", "Nopa.webp");
        await shot("two photos selected");
        await allowed(capture, "denied");
        await settings.waitFor();
        await shot("access lost: the selection ended");
        await allowed(capture, "full");
        await relist(page);
        await tap(page, "Albums");
        await menu(page, "Photos tools", "New album");
        await page.getByLabel("Album name").fill("Harbour walks");
        await shot("naming a new album");
        await allowed(capture, "denied");
        await settings.waitFor();
        await page.getByLabel("Album name").waitFor({ state: "hidden" });
        await shot("access lost: the dialog closed, back on Library");
        await allowed(capture, "full");
        await tap(page, "Albums");
        await tap(page, "Camera");
        await button(page, "Back to albums").waitFor();
        await page.waitForTimeout(1000);
        await shot("an album open");
        await allowed(capture, "denied");
        await settings.waitFor();
        await shot("access lost: the albums emptied, back on Library");
        await allowed(capture, "full");
        await onPhone(binned, [item(4), item(3)]);
        await relist(page);
        await tap(page, "Albums");
        await tap(page, "Recently deleted");
        await tiles(page).nth(1).waitFor();
        await shot("Recently deleted open");
        await allowed(capture, "denied");
        await settings.waitFor();
        await shot("access lost: Recently deleted closed");
        await onPhone((phone) => { phone.photos.promptAnswer = { scope: "full", images: "full", videos: "full" }; });
        await allowed(capture, "selected");
        await button(page, "Choose items or allow all").waitFor();
        await relist(page);
        await shot("limited to some photos: choose more, or allow all");
        await tap(page, "Choose items or allow all");
        await button(page, "Choose items or allow all").waitFor({ state: "hidden" });
        await relist(page);
        await shot("all allowed in Android's picker: nothing left to ask");
      },
    },
    {
      id: "select",
      title: "Select photos and act on them",
      stories: [
        'spec/app/photos/index.md, "Story: Select photos"',
        'spec/app/photos/changes.md, "Story: Change many photos at once"',
        'spec/app/photos/trash.md, "Story: See what I deleted"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await answered(capture);
        await menu(page, "Photos tools", "Select");
        await shot("selecting: nothing chosen yet");
        await tap(page, "Harbour at dusk.webp");
        await tap(page, "Nopa.webp");
        await shot("two photos selected, the actions below");
        await tap(page, "Nopa.webp");
        await shot("one of them tapped again: no longer selected");
        await tap(page, "Nopa.webp");
        await tap(page, "Share");
        await page.waitForTimeout(1200);
        await shot("two photos handed to Android's share sheet, the selection ended");
        await relist(page);
        await answers(capture, "unknown");
        await picked(page, "Harbour at dusk.webp", "Nopa.webp");
        await tap(page, "Share");
        await page.getByText("Some photo changes could not be confirmed.").waitFor();
        await shot("Android's share sheet could not open: could not be confirmed");
        await answers(capture, "carried");
        await relist(page);
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await shot("everything selected");
        await tap(page, "Deselect all");
        await page.waitForTimeout(600);
        await shot("Deselect all: nothing chosen, still selecting");
        await tap(page, "Cancel selection");
        await page.waitForTimeout(600);
        await shot("the selection cancelled");
        await button(page, "Harbour at dusk.webp").click({ button: "right" });
        await page.getByRole("heading", { name: "1 selected" }).waitFor();
        await shot("a photo pressed and held: selecting, with it chosen");
        await tap(page, "Keys.webp");
        await page.waitForTimeout(400);
        await shot("two selected, before one of them goes");
        await capture.onPhone(binned, [item(8)]);
        await page.waitForTimeout(2500);
        await allListed(page);
        await shot("one of them deleted elsewhere: only the one still listed stays selected");
        await tap(page, "Cancel selection");
        await capture.onPhone((world) => {
          for (const row of world.photos.rows) row.trashed = false;
          world.photos.changed();
        });
        await page.waitForTimeout(2000);
        await relist(page);
        await picked(page, "Keys.webp");
        await hold(capture);
        await tap(page, "Favorite");
        await page.waitForTimeout(1200);
        await shot("a favourite on its way to the phone");
        await letGo(capture);
        await relist(page);
        await shot("favourited");
        await everything(page);
        await menu(page, "Photos tools", "Select");
        await tap(page, "Keys.webp");
        await shot("only favourites selected: Unfavorite offered");
        await tap(page, "Unfavorite");
        await page.waitForTimeout(1200);
        await everything(page);
        await answers(capture, "partly");
        await menu(page, "Photos tools", "Select");
        await tap(page, "Harbour at dusk.webp");
        await tap(page, "Nopa.webp");
        await shot("two chosen, one of which another app has since changed");
        await tap(page, "Favorite");
        await page.waitForTimeout(1500);
        await relist(page);
        await shot("one of two favourited, the other had changed: only the heart tells");
        await answers(capture, "declined");
        await picked(page, "Keys.webp");
        await hold(capture);
        await tap(page, "Delete");
        await page.waitForTimeout(1200);
        await shot("a deletion waiting on Android's own confirmation");
        await letGo(capture);
        await relist(page);
        await shot("Android's confirmation declined: nothing moved, nothing said");
        await answers(capture, "unknown");
        await picked(page, "Keys.webp");
        await tap(page, "Favorite");
        await page.getByText("Some photo changes could not be confirmed.").waitFor();
        await shot("the outcome unknown: could not be confirmed");
        await relist(page);
        await capture.onPhone((world) => {
          const library = globalThis as unknown as { photosListed?: () => void };
          world.photos.listPermittedGate = () => new Promise<void>((resolve) => { library.photosListed = resolve; });
        });
        await picked(page, "Harbour at dusk.webp");
        await tap(page, "Favorite");
        await page.waitForTimeout(2500);
        if (await button(page, "Photos tools").isVisible()) await picked(page, "Nopa.webp");
        await shot("after an unknown outcome, the library still being read again: no change is offered");
        if (await button(page, "Cancel selection").isVisible()) await tap(page, "Cancel selection");
        await capture.onPhone((world) => {
          world.photos.listPermittedGate = undefined;
          (globalThis as unknown as { photosListed?: () => void }).photosListed?.();
        });
        await page.waitForTimeout(2000);
        await relist(page);
        await answers(capture, "carried");
        await menu(page, "Photos tools", "Select");
        await tap(page, "Archive.webp");
        await tap(page, "Last month.webp");
        await tap(page, "Delete");
        await button(page, "Undo").waitFor();
        await shot("two moved to Recently deleted, Undo offered");
        await tap(page, "Undo");
        await page.waitForTimeout(1500);
        await everything(page);
        await shot("Undo: both put back");
        await picked(page, "Archive.webp");
        await tap(page, "Delete");
        await button(page, "Undo").waitFor();
        await shot("one moved to Recently deleted, Undo offered again");
        await relist(page);
        await picked(page, "Keys.webp");
        await tap(page, "Favorite");
        await button(page, "Undo").waitFor({ state: "hidden" });
        await relist(page);
        await shot("another change begun: the Undo of the one before is gone");
        await picked(page, "Last month.webp");
        await tap(page, "Delete");
        await button(page, "Undo").waitFor();
        await button(page, "Undo").waitFor({ state: "hidden", timeout: 60_000 });
        await relist(page);
        await shot("Undo not taken in time: the photo stays deleted");
        await tap(page, "Albums");
        await button(page, "Recently deleted").getByText("2", { exact: true }).waitFor();
        await shot("Albums with Recently deleted counted");
        await tap(page, "Recently deleted");
        await tiles(page).nth(1).waitFor();
        await page.waitForTimeout(1500);
        await shot("Recently deleted on the phone, days left on each");
        await tiles(page).first().click();
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(1500);
        await shot("a deleted photo open: its days left");
      },
    },
    {
      id: "many",
      title: "Change more photos than one request holds, stop the rest, and recover them",
      stories: [
        'spec/app/photos/changes.md, "Story: Change many photos at once"',
        'spec/app/photos/index.md, "Story: Select photos"',
        'spec/app/photos/trash.md, "Story: Recover photos"',
        'spec/app/photos/trash.md, "Story: See what I deleted"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(120_000);
        await onPhone(answering);
        await onPhone(stocked, pictures);
        await onPhone((world) => { world.photos.trashPage = 24; });
        await onPhone(burst, [pictures[0] ?? "", 530, false]);
        await capture.open("Photos");
        await button(page, "Show more").waitFor();
        for (let pages = 0; pages < 5; pages += 1) {
          await button(page, "Show more").click({ timeout: 10_000 }).catch(() => undefined);
          await page.waitForTimeout(1500);
        }
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await page.waitForTimeout(800);
        await shot("more than a hundred selected: Share is not offered");
        await tap(page, "Cancel selection");
        await allListed(page);
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await page.waitForTimeout(800);
        await shot("every photo selected: more than one request holds");
        await hold(capture);
        await tap(page, "Favorite");
        await button(page, "Stop remaining changes").waitFor();
        await shot("the first 500 on their way: Stop remaining changes");
        await tap(page, "Stop remaining changes");
        await button(page, "Stop remaining changes").waitFor({ state: "hidden" });
        await shot("stopped: nothing further will be sent");
        await letGo(capture);
        await page.waitForTimeout(1500);
        await shot("the 500 already sent favourited");
        await allListed(page);
        await page.waitForTimeout(1000);
        await shot("the ones never sent unchanged");
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await hold(capture);
        await tap(page, "Delete");
        await button(page, "Stop remaining changes").waitFor();
        await shot("deleting them all: the first request of two");
        await letGo(capture);
        await button(page, "Undo").waitFor();
        await shot("both requests done: all of them moved, Undo offered");
        await tap(page, "Albums");
        await page.waitForTimeout(1500);
        await shot("Recently deleted counts every one");
        await tap(page, "Recently deleted");
        await button(page, "Show more").waitFor();
        await page.waitForTimeout(1500);
        await shot("Recently deleted, its first page: Show more");
        await tap(page, "Show more");
        await page.waitForTimeout(2000);
        await shot("Recently deleted, its second page joined");
        await allListed(page);
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await page.waitForTimeout(800);
        await hold(capture);
        await tap(page, "Recover");
        await button(page, "Stop recovery").waitFor();
        await shot("recovering them all: Stop recovery");
        await tap(page, "Stop recovery");
        await button(page, "Stop recovery").waitFor({ state: "hidden" });
        await shot("the recovery stopped: the request already sent still ends");
        await letGo(capture);
        await allListed(page);
        await page.waitForTimeout(1500);
        await shot("the ones never sent are still in Recently deleted");
      },
    },
    {
      id: "deleted-phone",
      title: "Recently deleted on the phone: reading it, recovering, and deleting forever",
      stories: [
        'spec/app/photos/trash.md, "Story: See what I deleted"',
        'spec/app/photos/trash.md, "Story: Recover photos"',
        'spec/app/photos/trash.md, "Story: Delete photos forever"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await answered(capture);
        await onPhone(binned, [item(3), item(4), item(5), item(6)]);
        await page.waitForTimeout(2000);
        await onPhone((world) => {
          const library = globalThis as unknown as { trashRead?: (ok: boolean) => void };
          world.photos.trashGate = () => new Promise<void>((resolve, reject) => { library.trashRead = (ok) => { if (ok) resolve(); else reject(new Error("Saved media could not be loaded")); }; });
        });
        await tap(page, "Albums");
        await tap(page, "Recently deleted");
        await page.getByRole("status", { name: "Loading photos" }).waitFor();
        await shot("Recently deleted loading");
        await onPhone(() => { (globalThis as unknown as { trashRead?: (ok: boolean) => void }).trashRead?.(false); });
        await button(page, "Try again").waitFor();
        await shot("Recently deleted could not be read: Try again");
        await onPhone((world) => { world.photos.trashGate = undefined; });
        await tap(page, "Try again");
        await tiles(page).nth(3).waitFor();
        await page.waitForTimeout(1200);
        await shot("read after trying again: four photos, days left on each");
        await answers(capture, "partly");
        await picked(page, "Last month.webp", "Archive.webp");
        await shot("two chosen to recover, one of which has since changed");
        await hold(capture);
        await tap(page, "Recover");
        await page.waitForTimeout(1200);
        await shot("the recovery on its way to the phone");
        await letGo(capture);
        await shot("one recovered, the other refused and still here");
        await answers(capture, "unknown");
        const left = tiles(page);
        await menu(page, "Photos tools", "Select");
        await left.nth(0).click();
        await shot("one more chosen to recover");
        await tap(page, "Recover");
        await page.waitForTimeout(3000);
        await shot("a recovery the phone could not confirm: the list read again, nothing said");
        await answers(capture, "declined");
        await menu(page, "Photos tools", "Select");
        await left.nth(0).click();
        await tap(page, "Recover");
        await page.waitForTimeout(3000);
        await shot("Android's confirmation of a recovery declined: still here, nothing said");
        await answers(capture, "carried");
        await menu(page, "Photos tools", "Select");
        await left.nth(0).click();
        await shot("one chosen to delete forever on the phone");
        await tap(page, "Delete");
        await page.waitForTimeout(4000);
        await shot("Delete pressed on the phone: no review opens and nothing is said");
        await left.nth(0).click();
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(1200);
        await action(page, "Recover");
        await page.waitForTimeout(2500);
        await shot("recovered from its own menu");
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await tap(page, "Recover");
        await page.getByText("Recently deleted is empty").waitFor();
        await shot("everything recovered: Recently deleted is empty");
      },
    },
    {
      id: "forever-phone",
      title: "Delete forever on the phone: a photo Alpha saved, one it did not, and from its own menu",
      stories: ['spec/app/photos/trash.md, "Story: Delete photos forever"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await answered(capture);
        await onPhone(binned, [item(8), item(4)]);
        await page.waitForTimeout(2000);
        await tap(page, "Albums");
        await tap(page, "Recently deleted");
        await tiles(page).nth(1).waitFor();
        await page.waitForTimeout(1200);
        await shot("Recently deleted on the phone: Keys, which Alpha saved, and Archive, which it did not");
        await picked(page, "Keys.webp");
        await shot("the photo Alpha saved chosen");
        await foreverRefused(capture, 2);
        await shot("Delete pressed on the photo Alpha saved: refused, no review, nothing said");
        if (await button(page, "Cancel selection").isVisible()) await tap(page, "Cancel selection");
        await picked(page, "Archive.webp");
        await shot("the photo Alpha did not save chosen");
        await foreverRefused(capture, 2);
        await shot("Delete pressed on the photo Alpha did not save: refused, no review, nothing said");
        if (await button(page, "Cancel selection").isVisible()) await tap(page, "Cancel selection");
        await tap(page, "Keys.webp");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(1200);
        await action(page, "Delete this item forever");
        await page.waitForTimeout(3000);
        await shot("Delete forever from the menu of the photo Alpha saved");
      },
    },
    {
      id: "deleted-forever",
      title: "Delete forever in a browser: confirmed, voided, expired and unknown",
      device: "browser",
      stories: [
        'spec/app/photos/trash.md, "Story: Delete photos forever"',
        'spec/app/photos/trash.md, "Story: See what I deleted"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(60_000);
        const emptying = async () => {
          await menu(page, "Photos tools", "Delete all forever");
          await page.getByRole("alertdialog").or(page.getByRole("dialog")).last().waitFor();
          await page.waitForTimeout(800);
        };
        const bin = async () => {
          await tap(page, "Albums");
          await tap(page, "Recently deleted");
          await tiles(page).first().waitFor();
          await page.waitForTimeout(1200);
        };
        await chosen(capture, "news.webp");
        await seeded(page, 130, true);
        await reopened(capture);
        await bin();
        await shot("Recently deleted in a browser, 130 photos, the first page of them");
        await emptying();
        await shot("emptying: the items on later pages are counted too, none of them named");
        await onTop(page, "Cancel");
        await page.waitForTimeout(800);
        await shot("cancelled: everything still here");
        await page.locator('[data-alpha-app-scroll="photos"]').evaluate((pane) => { pane.scrollTop = 0; });
        await picked(page, "Roll 001.webp", "Roll 002.webp");
        await tap(page, "Delete");
        await topmost(page).waitFor();
        await page.waitForTimeout(800);
        await shot("two chosen: the review before they go forever");
        await page.clock.install();
        await onTop(page, "Cancel");
        await page.clock.runFor(1500);
        await picked(page, "Roll 001.webp", "Roll 002.webp");
        await tap(page, "Delete");
        await topmost(page).waitFor();
        await page.clock.runFor(1000);
        await page.clock.fastForward(5 * 60_000 + 2_000);
        await page.getByText(/confirmation expired/).waitFor();
        await page.clock.runFor(1000);
        await shot("left for five minutes: the confirmation expired, review it again");
        await picked(page, "Roll 001.webp", "Roll 002.webp");
        await tap(page, "Delete");
        await topmost(page).waitFor();
        await page.clock.runFor(1000);
        await shot("reviewed again");
        await recoveredElsewhere(page, "Roll 001.webp");
        await onTop(page, "Delete forever");
        await page.clock.runFor(3000);
        await page.waitForTimeout(2000);
        await shot("one recovered in another tab meanwhile: the other deleted, nothing said of the first");
        await picked(page, "Roll 004.webp");
        await tap(page, "Delete");
        await topmost(page).waitFor();
        await page.clock.runFor(1000);
        await storageFull(page);
        await onTop(page, "Delete forever");
        await page.clock.runFor(3000);
        await page.waitForTimeout(2000);
        await shot("the browser's storage failed on one chosen: still here, nothing says it could not be confirmed");
        await storageBack(page);
        await emptying();
        await shot("emptying the rest of the bin");
        await recoveredElsewhere(page, "Roll 003.webp");
        await onTop(page, "Delete forever");
        await page.getByText("Recently deleted changed. Review it again.").waitFor();
        await shot("the bin changed in another tab: nothing deleted, review it again");
        await page.clock.runFor(8000);
        await emptying();
        await storageFull(page);
        await onTop(page, "Delete forever");
        await page.getByText("Couldn’t confirm that Recently deleted was emptied.").waitFor();
        await shot("the browser's storage failed: the outcome could not be confirmed");
        await storageBack(page);
        await page.clock.runFor(8000);
        await page.waitForTimeout(1500);
        await emptying();
        await onTop(page, "Delete forever");
        await page.getByText("Recently deleted is empty").waitFor();
        await shot("confirmed: emptied, the later pages too");
      },
    },
    {
      id: "deleted-voided",
      title: "A change lands while Delete forever is being reviewed",
      device: "browser",
      stories: ['spec/app/photos/trash.md, "Story: Delete photos forever"'],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(60_000);
        await chosen(capture, "news.webp");
        await seeded(page, 2, true);
        await filmed(page, "Long walk.webm", fs.readFileSync(picture("clip-minute.webm")).toString("base64"), "video/webm", 60);
        await reopened(capture);
        await openTile(page, "Long walk.webm");
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(2500);
        await tap(page, "Edit video");
        await button(page, "Rotate video").and(page.locator(":enabled")).waitFor();
        await tap(page, "Rotate video");
        await button(page, "Save video copy").and(page.locator(":enabled")).waitFor();
        await tap(page, "Save video copy");
        await page.getByText("Saving video copy…").waitFor();
        await shot("a long video's copy being saved");
        await reopened(capture, 700);
        if (await button(page, "Back from photo").isVisible()) await tap(page, "Back from photo");
        await tap(page, "Albums");
        await tap(page, "Recently deleted");
        await tiles(page).first().waitFor();
        await picked(page, "Roll 001.webp");
        await tap(page, "Delete");
        await topmost(page).waitFor();
        await page.waitForTimeout(800);
        await shot("Delete forever under review while that copy is still being saved");
        await page.getByText("The selection changed. Review Recently deleted again.").waitFor({ timeout: 150_000 });
        await page.waitForTimeout(600);
        await shot("the copy landed: the review is void, review Recently deleted again");
        await onTop(page, "OK");
        await page.waitForTimeout(1000);
        await shot("dismissed: nothing deleted");
      },
    },
    {
      id: "viewer",
      title: "Look at a photo or a video",
      stories: ['spec/app/photos/viewer.md, "Story: Look at a photo or video"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await servedClip(page);
        await openPhotos(capture);
        await onPhone((world) => { world.photos.readGate = new Promise<void>(() => undefined); });
        await tap(page, "Harbour at dusk.webp");
        await page.waitForTimeout(1200);
        await shot("opening a photo: loading");
        await tap(page, "Back from photo");
        await onPhone((world) => {
          const failed = Promise.reject(new Error("The phone could not read it"));
          failed.catch(() => undefined);
          world.photos.readGate = failed;
        });
        await tap(page, "Nopa.webp");
        await page.waitForTimeout(1500);
        await shot("the photo could not be read: Try again");
        await onPhone((world) => { world.photos.readGate = undefined; });
        if (await button(page, "Try again").isVisible()) await tap(page, "Try again");
        await page.waitForTimeout(1200);
        await shot("read after trying again");
        await tap(page, "Back from photo");
        await tap(page, "Harbour at dusk.webp");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(800);
        await shot("a photo in the viewer");
        await page.mouse.dblclick(195, 420);
        await page.waitForTimeout(800);
        await shot("zoomed in twice");
        await drag(page, [195, 420], [-120, -60]);
        await shot("zoomed and panned");
        await page.mouse.dblclick(195, 420);
        await page.waitForTimeout(800);
        await page.mouse.click(195, 420);
        await page.waitForTimeout(1000);
        await shot("controls hidden");
        await page.mouse.click(195, 420);
        await page.waitForTimeout(1000);
        await tap(page, "Photo info");
        await shot("the photo's info");
        await capture.press("back");
        await swipe(page);
        await shot("swiped to the next photo");
        await swipe(page);
        await shot("a video in the viewer");
        await tap(page, "Play video");
        await page.waitForTimeout(1800);
        await shot("the video playing");
        if (await button(page, "Mute video").isVisible()) await tap(page, "Mute video");
        await page.waitForTimeout(500);
        await shot("the video muted");
        await tap(page, "Back from photo");
        await tap(page, "A photo with a very long name that will not fit on one line of the info sheet.webp");
        await tap(page, "Photo info");
        await shot("info for a long name");
      },
    },
    {
      id: "share",
      title: "Share, use and delete what I am looking at",
      stories: ['spec/app/photos/viewer.md, "Story: Share what I am looking at"'],
      phone: (world) => {
        world.photos.selectedPicture = (picture) => {
          const found = world.photos.rows.find((one) => one.id === picture.id);
          return Promise.resolve({ name: found?.name ?? "Photo.png", mimeType: "image/png", size: 68, dataBase64: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jP1sAAAAASUVORK5CYII=" });
        };
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await answered(capture);
        await openTile(page, "Harbour at dusk.webp");
        await button(page, "Back from photo").waitFor();
        await tap(page, "Photo actions");
        await shot("the photo's actions");
        await page.keyboard.press("Escape");
        await hold(capture);
        await action(page, "Share");
        await shot("the photo on its way to Android's share sheet");
        await letGo(capture);
        await shot("Android's share sheet opened: the viewer as it was");
        await answers(capture, "unknown");
        await action(page, "Share");
        await page.getByText("Some photo changes could not be confirmed.").waitFor();
        await shot("Android's share sheet could not open: could not be confirmed");
        await answers(capture, "carried");
        await page.waitForTimeout(6000);
        await tap(page, "Favorite");
        await button(page, "Remove from favorites").waitFor();
        await shot("favourited from the viewer");
        await tap(page, "Remove from favorites");
        await button(page, "Favorite").waitFor();
        await shot("no longer a favourite");
        await answers(capture, "partly");
        await tap(page, "Favorite");
        await page.waitForTimeout(3000);
        await shot("it had changed since: no heart, nothing said");
        await answers(capture, "declined");
        await action(page, "Delete");
        await page.waitForTimeout(2500);
        await shot("Android's confirmation of the delete declined: the viewer had already moved on");
        await tap(page, "Back from photo");
        await relist(page);
        await shot("the photo whose delete was declined still in the library");
        await answers(capture, "carried");
        await openTile(page, "Harbour at dusk.webp");
        await button(page, "Back from photo").waitFor();
        await action(page, "Delete");
        await page.waitForTimeout(800);
        await shot("deleted: the viewer moved on to the next");
        await onPhone((world) => {
          for (const row of world.photos.rows) if (row.id === "m:external_primary:i:8") row.trashed = true;
          world.photos.changed();
        });
        await page.waitForTimeout(1500);
        await shot("deleted elsewhere while open");
        if (await button(page, "Back from photo").isVisible()) await tap(page, "Back from photo");
        await onPhone((world) => {
          const row = world.photos.rows.find((one) => one.id === "m:external_primary:i:3");
          if (row !== undefined) row.name = "Last month.png";
          world.photos.changed();
        });
        await page.waitForTimeout(1000);
        await openTile(page, "Last month.png");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(800);
        await tap(page, "Photo actions");
        await shot("Last month.png's actions: a PNG can be used in Messages");
        await page.keyboard.press("Escape");
        await action(page, "Use in Messages");
        await shot("Last month.png offered for a new message");
        await capture.press("back");
        await capture.press("home");
        await capture.open("Photos");
        await openTile(page, "Nopa.webp");
        await action(page, "Ask Alpha");
        await shot("the photo handed to Ask Alpha");
        await capture.press("back");
        await capture.press("home");
        await capture.open("Photos");
        await openTile(page, "Nopa.webp");
        await action(page, "Email");
        await shot("the photo offered to Inbox");
      },
    },
    {
      id: "share-refused",
      title: "A photo that could not be attached, and the last one deleted",
      stories: ['spec/app/photos/viewer.md, "Story: Share what I am looking at"'],
      phone: (world) => {
        world.photos.selectedPicture = () => Promise.reject(new Error("This picture changed"));
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await answered(capture);
        await onPhone((world) => {
          for (const row of world.photos.rows) if (row.id === "m:external_primary:i:9") row.name = "Harbour.png";
          world.photos.changed();
        });
        await page.waitForTimeout(1500);
        await openTile(page, "Harbour.png");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(1000);
        await action(page, "Use in Messages");
        await page.getByText("Messages could not open this picture").waitFor();
        await shot("Messages could not open this picture");
        await page.waitForTimeout(6000);
        await action(page, "Email");
        await page.getByText("This photo could not be attached.").waitFor();
        await shot("the email's attachment refused: could not be attached");
        await page.waitForTimeout(6000);
        await onPhone((world) => {
          for (const row of world.photos.rows) if (row.id === "m:external_primary:i:9") { row.revision = "rev-moved"; row.mutationRevision = "rev-moved"; }
        });
        await action(page, "Ask Alpha");
        await page.getByText("This photo could not be attached.").waitFor();
        await shot("changed since it was read: Ask Alpha could not attach it");
        await page.waitForTimeout(6000);
        await tap(page, "Back from photo");
        await onPhone((world) => {
          world.photos.rows.splice(0, world.photos.rows.length, ...world.photos.rows.filter((row) => row.id === "m:external_primary:i:8"));
          world.photos.changed();
        });
        await page.waitForTimeout(2500);
        await tap(page, "Keys.webp");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(1000);
        await shot("the only photo in the library");
        await action(page, "Delete");
        await button(page, "Back from photo").waitFor({ state: "hidden" });
        await page.waitForTimeout(800);
        await shot("deleted with no next one: the viewer closed, Undo offered");
      },
    },
    {
      id: "edit-browser",
      title: "Edit a photo and see the result: look, turn, crop, copy and replace",
      device: "browser",
      stories: ['spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"'],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(60_000);
        const ready = () => page.getByRole("button", { name: "Save copy", exact: true }).and(page.locator(":enabled")).waitFor();
        const editing = async () => {
          await tap(page, "Edit photo");
          await page.getByRole("button", { name: "Rotate", exact: true }).waitFor();
          await page.waitForTimeout(1500);
        };
        await chosen(capture, "nopa.webp", "news.webp");
        await tiles(page).first().click();
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(1000);
        await editing();
        await shot("the editor, untouched: nothing to save");
        await tap(page, "Noir");
        await ready();
        await page.waitForTimeout(800);
        await shot("Noir: the photo shown as it will be saved");
        await tap(page, "Rotate");
        await ready();
        await page.waitForTimeout(800);
        await shot("turned a quarter: the result shown");
        await tap(page, "Crop");
        await button(page, "Apply crop").and(page.locator(":enabled")).waitFor();
        await page.waitForTimeout(800);
        await shot("the crop frame over the whole turned photo");
        await tap(page, "Square crop");
        await page.waitForTimeout(600);
        await shot("a square crop chosen");
        await tap(page, "Apply crop");
        await ready();
        await page.waitForTimeout(800);
        await shot("cropped: the result shown, Crop marked");
        await tap(page, "Save copy");
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(1500);
        await shot("saved: the editor closed on the original");
        await tap(page, "Back from photo");
        await page.waitForTimeout(1500);
        await shot("the copy beside the original in the library");
        await tiles(page).first().click();
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(1200);
        await shot("the copy opened: as it was previewed");
        await editing();
        await tap(page, "Vivid");
        await ready();
        await tap(page, "Replace");
        await page.getByRole("button", { name: "Replace", exact: true }).last().and(page.locator(":enabled")).waitFor();
        await page.waitForTimeout(600);
        await shot("Replace chosen: the photo itself will be replaced");
        await page.getByRole("button", { name: "Replace", exact: true }).last().click();
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(1500);
        await shot("replaced: the photo as it was previewed, in place of the original");
        await tap(page, "Back from photo");
        await page.waitForTimeout(1200);
        await shot("no further copy in the library");
        await tiles(page).nth(1).click();
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(800);
        await editing();
        await tap(page, "Cool");
        await ready();
        await page.waitForTimeout(600);
        await shot("another edit ready to save");
        const opened = await page.locator('[data-alpha-subview="photos-editor"] img').first().getAttribute("alt");
        await recoveredElsewhere(page, opened ?? "");
        await tap(page, "Save copy");
        await page.waitForTimeout(3000);
        await shot("changed in another tab since: the save refused, the editor still open");
        if (await button(page, "Cancel edit").isVisible()) await tap(page, "Cancel edit");
        await page.waitForTimeout(800);
        if (await button(page, "Back from photo").isVisible()) await tap(page, "Back from photo");
        await reopened(capture);
        if (await button(page, "Back from photo").isVisible()) await tap(page, "Back from photo");
        await tiles(page).first().click();
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(800);
        await editing();
        await tap(page, "Fade");
        await ready();
        await storageFull(page);
        await tap(page, "Save copy");
        await page.getByText("Save unconfirmed").waitFor();
        await storageBack(page);
        await shot("the browser's storage failed: Save unconfirmed, the editor closed");
        await tap(page, "Check saved copy");
        await page.getByText("No saved copy found").waitFor();
        await shot("checked: No saved copy found, editing offered again");
        await tap(page, "Back from photo");
        await filmed(page, "Loop.gif", "R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7", "image/gif");
        await reopened(capture);
        await openTile(page, "Loop.gif");
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(1000);
        await tap(page, "Edit photo");
        await page.getByText("This photo is animated.").waitFor();
        await shot("an animated image: why it cannot be edited");
      },
    },
    {
      id: "edit-video",
      title: "Trim, turn and play a video, and save it as a copy",
      stories: ['spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"'],
      phone: (world) => {
        const library = globalThis as unknown as { videoSaved?: (status: string) => void };
        world.photos.beginVideoEdit = () => Promise.resolve({ sessionId: "alpha-test-video-edit", operationId: "alpha-test-video-edit", duration: 5, width: 480, height: 320 });
        world.photos.saveVideoEdit = ({ start, end }) => new Promise((resolve) => {
          library.videoSaved = (status) => {
            const source = world.photos.rows.find((row) => row.kind === "video");
            if (status === "saved" && source !== undefined) world.photos.rows.unshift({ ...source, id: "m:external_primary:v:77", name: "Dinner clip copy.mp4", duration: end - start, date: Date.now(), owned: true, revision: "rev-video-77", mutationRevision: "rev-video-77" });
            resolve({ status, operationId: "alpha-test-video-edit" });
          };
        });
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await servedClip(page);
        const save = button(page, "Save video copy");
        const answersSave = (status: string) => onPhone((_world, said) => { (globalThis as unknown as { videoSaved?: (one: Json) => void }).videoSaved?.(said); }, status);
        await onPhone((world) => { world.photos.access = { scope: "full", images: "full", videos: "full" }; });
        await answered(capture);
        await openTile(page, "Dinner clip.mp4");
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(2000);
        await tap(page, "Edit video");
        await button(page, "Rotate video").and(page.locator(":enabled")).waitFor();
        await page.waitForTimeout(1000);
        await shot("the video editor, untouched: nothing to save");
        const start = page.getByRole("slider", { name: "Start seconds" });
        await start.focus();
        for (let step = 0; step < 15; step += 1) await page.keyboard.press("ArrowRight");
        await page.getByRole("slider", { name: "End seconds" }).focus();
        for (let step = 0; step < 10; step += 1) await page.keyboard.press("ArrowLeft");
        await page.waitForTimeout(1200);
        await shot("trimmed at both ends: the part kept");
        const handle = await start.boundingBox();
        if (handle !== null) await drag(page, [handle.x + handle.width / 2, handle.y + handle.height / 2], [30, 0]);
        await shot("the start dragged further in");
        await tap(page, "Preview trim");
        await button(page, "Pause preview").waitFor();
        await shot("the part kept playing");
        await button(page, "Preview trim").waitFor();
        await shot("played to the end kept");
        await tap(page, "Rotate video");
        await page.waitForTimeout(1200);
        await shot("turned a quarter");
        await tap(page, "Crop video");
        await page.waitForTimeout(1200);
        await shot("cropped to its middle");
        await save.click();
        await page.getByText("Saving video copy…").waitFor();
        await shot("saving the copy: the tools wait");
        await answersSave("failed");
        await page.getByText("Not saved").waitFor();
        await page.waitForTimeout(800);
        await shot("the phone refused it: Not saved, the editor still open");
        await save.and(page.locator(":enabled")).waitFor();
        await save.click();
        await page.getByText("Saving video copy…").waitFor();
        await page.waitForTimeout(3000);
        await answersSave("saved");
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(1500);
        await shot("saved: the editor closed on the original");
        await tap(page, "Back from photo");
        await relist(page);
        await shot("the copy in the library, its own length");
        await onPhone((world) => {
          for (const row of world.photos.rows) if (row.id === "m:external_primary:v:7") row.duration = 420;
          world.photos.changed();
        });
        await page.waitForTimeout(1500);
        await relist(page);
        await openTile(page, "Dinner clip.mp4");
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(1500);
        await tap(page, "Edit video");
        await page.getByText("This video is too long to edit.").waitFor();
        await shot("over five minutes: too long to edit");
        await tap(page, "Back from photo");
        await onPhone((world) => {
          for (const row of world.photos.rows) if (row.id === "m:external_primary:v:7") Object.assign(row, { duration: 5, size: 120 * 1024 * 1024 });
          world.photos.changed();
        });
        await page.waitForTimeout(1500);
        await relist(page);
        await openTile(page, "Dinner clip.mp4");
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(1500);
        await tap(page, "Edit video");
        await page.getByText("This item is too large to edit.").waitFor();
        await shot("over 100 MB: too large to edit");
        await tap(page, "Back from photo");
        await onPhone((world) => {
          world.photos.beginVideoEdit = () => Promise.reject(new Error("Free at least 400 MB to edit a video"));
          for (const row of world.photos.rows) if (row.id === "m:external_primary:v:7") Object.assign(row, { size: 240_000 });
          world.photos.changed();
        });
        await page.waitForTimeout(1500);
        await relist(page);
        await openTile(page, "Dinner clip.mp4");
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(1500);
        await tap(page, "Edit video");
        await page.getByText("This item cannot be edited here.").waitFor();
        await shot("the phone has too little room, and says so: the app says it cannot be edited here");
      },
    },
    {
      id: "edit-refused",
      title: "A preview that failed, a save refused, and a photo the phone will not edit",
      stories: ['spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await onPhone((world, image) => { world.photos.editPreview = { image: image as string, width: 1200, height: 800 }; }, pictures[1] ?? "");
        await answered(capture);
        await openTile(page, "Keys.webp");
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(1000);
        await onPhone((world) => { world.photos.previewGate = () => Promise.reject(new Error("Preview unavailable")); });
        await tap(page, "Edit photo");
        await button(page, "Retry preview").waitFor();
        await page.waitForTimeout(600);
        await shot("the preview could not be made: Retry preview");
        await onPhone((world) => { world.photos.previewGate = undefined; });
        await tap(page, "Retry preview");
        await button(page, "Retry preview").waitFor({ state: "hidden" });
        await page.waitForTimeout(800);
        await shot("the preview made again on request");
        await tap(page, "Warm");
        await page.getByRole("button", { name: "Save copy", exact: true }).and(page.locator(":enabled")).waitFor();
        await tap(page, "Replace");
        await onPhone((world) => {
          const library = globalThis as unknown as { editSaved?: (answer: unknown) => void };
          world.photos.saveGate = () => new Promise((resolve) => { library.editSaved = resolve; });
        });
        await page.waitForTimeout(600);
        await shot("Replace chosen, ready to save");
        await page.getByRole("button", { name: "Replace", exact: true }).last().click();
        await page.waitForTimeout(1500);
        await shot("replacing: every tool waits on the phone");
        await onPhone(() => { (globalThis as unknown as { editSaved?: (answer: unknown) => void }).editSaved?.({ status: "stale", operationId: "alpha-test-photo-edit" }); });
        await page.getByRole("button", { name: "Replace", exact: true }).last().and(page.locator(":enabled")).waitFor();
        await page.waitForTimeout(1500);
        await shot("the phone refused it as stale: the tools are back, nothing says Not saved");
        await tap(page, "Cancel edit");
        await page.waitForTimeout(800);
        await tap(page, "Back from photo");
        await onPhone((world) => {
          for (const row of world.photos.rows) if (row.id === "m:external_primary:i:9") row.size = 40 * 1024 * 1024;
          world.photos.changed();
        });
        await page.waitForTimeout(1500);
        await relist(page);
        await openTile(page, "Harbour at dusk.webp");
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(800);
        await tap(page, "Edit photo");
        await page.getByText("This item is too large to edit.").waitFor();
        await shot("over 32 MB: too large to edit");
        const dismiss = await button(page, "Dismiss").boundingBox();
        if (dismiss === null) throw new Error("no Dismiss to tap");
        await page.mouse.click(dismiss.x + dismiss.width / 2, dismiss.y + dismiss.height / 2);
        await page.waitForTimeout(1200);
        await shot((await page.getByText("This item is too large to edit.").isVisible()) ? "Dismiss tapped: the reason stays, the tap fell through to the photo and hid the controls" : "the reason dismissed");
      },
    },
    {
      id: "edit",
      title: "Edit a photo and trim a video",
      stories: ['spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await servedClip(page);
        await onPhone((world, image) => { world.photos.editPreview = { image: image as string, width: 1200, height: 800 }; }, pictures[0] ?? "");
        await onPhone(datedNow);
        await openPhotos(capture);
        await tap(page, "Dinner clip.mp4");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(1500);
        await tap(page, "Edit video");
        await page.waitForTimeout(2000);
        await shot("trimming refused: the phone cannot edit this video");
        await tap(page, /^(Close video editor|Back from photo)$/);
        await page.waitForTimeout(800);
        if (await button(page, "Back from photo").isVisible()) await tap(page, "Back from photo");
        await onPhone((world) => { world.photos.saveGate = () => Promise.resolve({ status: "failed", operationId: "alpha-test-photo-edit", message: "Storage is full" }); });
        await openTile(page, "Keys.webp");
        await tap(page, "Edit photo");
        await page.waitForTimeout(1000);
        await tap(page, "Warm");
        await tap(page, "Replace");
        await shot("replacing the original");
        await page.getByRole("button", { name: "Replace", exact: true }).last().click();
        await page.waitForTimeout(1500);
        await shot("the phone refused the save");
        await tap(page, /^(Cancel edit|Back from photo)$/);
        await page.waitForTimeout(800);
        if (await button(page, "Back from photo").isVisible()) await tap(page, "Back from photo");
        await onPhone((world) => { world.photos.saveGate = undefined; });
        await openTile(page, "Harbour at dusk.webp");
        await tap(page, "Edit photo");
        await page.waitForTimeout(1200);
        await shot("the photo editor, nothing changed yet");
        await tap(page, "Noir");
        await page.waitForTimeout(800);
        await shot("a look chosen");
        await tap(page, "Rotate");
        await page.waitForTimeout(600);
        await shot("rotated");
        await tap(page, "Crop");
        await page.waitForTimeout(600);
        await shot("cropping");
        await tap(page, "Apply crop");
        await tap(page, "Save copy");
        await page.waitForTimeout(1500);
        await shot("saved as a copy");
      },
    },
    {
      id: "restart",
      title: "A save Alpha could not confirm, looked up",
      stories: ['spec/app/photos/viewer.md, "Story: Keep a copy through a restart"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await onPhone((world, image) => {
          world.photos.saveLost = true;
          world.photos.editPreview = { image: image as string, width: 1200, height: 800 };
          const library = globalThis as unknown as { lookedUp?: (ok: boolean) => void };
          world.photos.lookupGate = () => new Promise<void>((resolve, reject) => { library.lookedUp = (ok) => { if (ok) resolve(); else reject(new Error("Saved-copy outcome could not be confirmed")); }; });
        }, pictures[0] ?? "");
        await onPhone(datedNow);
        await openPhotos(capture);
        await openTile(page, "Harbour at dusk.webp");
        await tap(page, "Edit photo");
        await page.waitForTimeout(1000);
        await tap(page, "Noir");
        await page.getByRole("button", { name: "Save copy", exact: true }).and(page.locator(":enabled")).click();
        await page.getByText("Save unconfirmed").waitFor();
        await page.waitForTimeout(600);
        await shot("save unconfirmed: Check saved copy in the header, no editing");
        await tap(page, "Check saved copy");
        await button(page, "Check saved copy").waitFor({ state: "hidden" });
        await shot("the copy being looked up");
        await onPhone(() => { (globalThis as unknown as { lookedUp?: (ok: boolean) => void }).lookedUp?.(false); });
        await button(page, "Check saved copy").waitFor();
        await shot("the lookup failed: Check saved copy offered again");
        await tap(page, "Back from photo");
        await openTile(page, "Keys.webp");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(800);
        await shot("another photo: no editing while that save is unresolved");
        await onPhone((world) => { world.photos.lookupGate = undefined; });
        await tap(page, "Check saved copy");
        await page.getByText("Saved copy found", { exact: true }).waitFor();
        await page.waitForTimeout(600);
        await shot("checked: Saved copy found, editing offered again");
        await tap(page, "Back from photo");
        await page.waitForTimeout(1200);
        await shot("back in the library: the copy found is not listed until the library is read again");
        await onPhone((world) => { world.photos.changed(); });
        await page.waitForTimeout(2000);
        await relist(page);
        await shot("read again: the copy in the library, once");
      },
    },
    {
      id: "restart-missing",
      title: "A save that never reached the phone, looked up and not found",
      stories: ['spec/app/photos/viewer.md, "Story: Keep a copy through a restart"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await onPhone((world, image) => {
          world.photos.editPreview = { image: image as string, width: 1200, height: 800 };
          world.photos.saveGate = () => Promise.reject(new Error("Save outcome unknown; inspect Photos before retrying"));
        }, pictures[0] ?? "");
        await onPhone(datedNow);
        await openPhotos(capture);
        await openTile(page, "Harbour at dusk.webp");
        await tap(page, "Edit photo");
        await page.waitForTimeout(1000);
        await tap(page, "Cool");
        await page.getByRole("button", { name: "Save copy", exact: true }).and(page.locator(":enabled")).click();
        await page.getByText("Save unconfirmed").waitFor();
        await shot("save unconfirmed");
        await tap(page, "Check saved copy");
        await page.getByText("No saved copy found").waitFor();
        await page.waitForTimeout(600);
        await shot("checked: No saved copy found, editing offered again");
        await onPhone((world) => { world.photos.saveGate = undefined; });
        await tap(page, "Edit photo");
        await page.waitForTimeout(1000);
        await tap(page, "Cool");
        await page.getByRole("button", { name: "Save copy", exact: true }).and(page.locator(":enabled")).click();
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(1200);
        await tap(page, "Back from photo");
        await page.waitForTimeout(1500);
        await shot("saved the second time: one copy in the library");
      },
    },
    {
      id: "previous-copy",
      title: "The saved copy the earlier Alpha left pending, found in the phone's journal",
      stories: ['spec/app/photos/index.md, "Story: Carry out what I confirmed for Alpha"', 'spec/app/platform/adoption.md, "Story: Keep what the earlier Alpha kept"'],
      phone: (world) => {
        const rows = localStorage.getItem("capture-rows");
        world.settings.timeoutScalePercent = 500;
        world.photos.editJournal = { "alpha-test-photo-edit": "29" };
        if (rows === null) localStorage.setItem("alpha.photos.pending-copy.v1", "alpha-test-photo-edit");
        else world.photos.rows.splice(0, world.photos.rows.length, ...(JSON.parse(rows) as typeof world.photos.rows));
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        await onPhone(stocked, pictures);
        await onPhone(savedCopy, [29, pictures[0] ?? "", "sepia(0.35) saturate(1.3)"]);
        await capture.open("Photos");
        await page.getByText("Saved copy found.").waitFor({ timeout: 60_000 });
        await page.waitForTimeout(800);
        await shot("Photos opened: the earlier Alpha's copy looked up and found");
        await onPhone((world) => { localStorage.setItem("capture-rows", JSON.stringify(world.photos.rows)); });
        await page.waitForTimeout(12_000);
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.waitForTimeout(4000);
        if (await page.locator("[data-alpha-home-layer]:not([inert])").count() > 0) await capture.open("Photos");
        await button(page, "Alpha-edit-29.png").waitFor();
        await page.waitForTimeout(6000);
        await shot("after a restart: checked once, nothing said again");
      },
    },
    {
      id: "restart-saving",
      title: "Alpha restarts while a copy is being saved, and the phone's journal is asked",
      stories: ['spec/app/photos/viewer.md, "Story: Keep a copy through a restart"'],
      phone: phoneKept,
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        const saving = async (tile: string) => {
          await onPhone((world, image) => {
            world.photos.saveGate = () => new Promise<never>(() => undefined);
            world.photos.editPreview = { image: image as string, width: 1200, height: 800 };
          }, pictures[0] ?? "");
          await openTile(page, tile);
          await button(page, "Edit photo").waitFor();
          await page.waitForTimeout(800);
          await tap(page, "Edit photo");
          await page.waitForTimeout(1000);
          await tap(page, "Mono");
          await page.getByRole("button", { name: "Save copy", exact: true }).and(page.locator(":enabled")).click();
          await page.waitForTimeout(1200);
        };
        const restarted = async () => {
          await page.reload({ waitUntil: "domcontentloaded" });
          await page.waitForTimeout(4000);
          if (await page.locator("[data-alpha-home-layer]:not([inert])").count() > 0) await capture.open("Photos");
          await button(page, "Harbour at dusk.webp").waitFor();
          await page.waitForTimeout(1500);
        };
        await openPhotos(capture);
        await saving("Harbour at dusk.webp");
        await shot("saving a copy, not yet answered");
        await onPhone(savedCopy, [29, pictures[0] ?? "", "grayscale(1)"]);
        await phoneKeeps(capture, { "alpha-test-photo-edit": "29" });
        await restarted();
        await shot("after the restart: the viewer is closed, the library in front");
        await tap(page, "Harbour at dusk.webp");
        await page.getByText("Saved copy found", { exact: true }).waitFor();
        await page.waitForTimeout(600);
        await shot("after the restart: the cut-off save was looked up at once and found");
        await tap(page, "Back from photo");
        await saving("Harbour at dusk.webp");
        await shot("a second copy being saved");
        await phoneKeeps(capture, { "alpha-test-photo-edit": null });
        await restarted();
        await tap(page, "Harbour at dusk.webp");
        await page.getByText("No saved copy found").waitFor();
        await page.waitForTimeout(600);
        await shot("after another restart: looked up at once, no copy found");
        await tap(page, "Back from photo");
        await saving("Harbour at dusk.webp");
        await phoneKeeps(capture, { "alpha-test-photo-edit": null }, "fails");
        await restarted();
        await tap(page, "Harbour at dusk.webp");
        await button(page, "Check saved copy").waitFor();
        await page.waitForTimeout(600);
        await shot("after a restart whose lookup failed: Save unconfirmed, Check saved copy");
      },
    },
    {
      id: "browser-choose",
      title: "Choose an image in a browser",
      device: "browser",
      stories: ['spec/app/photos/index.md, "Story: Choose an image in the browser"'],
      async run(capture) {
        const { page, shot } = capture;
        const chooser = () => menu(page, "Photos tools", "Choose image");
        const file = page.getByLabel("Image file");
        await capture.open("Photos");
        await page.waitForTimeout(1500);
        await shot("Photos in a browser, empty");
        await chooser();
        await shot("the image chooser");
        await file.setInputFiles({ name: "Scan.png", mimeType: "image/png", buffer: Buffer.alloc(17 * 1024 * 1024) });
        await page.waitForTimeout(800);
        await shot("a 17 MB image refused");
        await file.setInputFiles({ name: "Party.gif", mimeType: "image/gif", buffer: Buffer.from("GIF89a") });
        await page.waitForTimeout(800);
        await shot("a GIF refused");
        await file.setInputFiles(picture("news.webp"));
        await page.waitForTimeout(1200);
        await shot("the chosen image previewed");
        await tap(page, "Cancel");
        await page.waitForTimeout(800);
        await shot("cancelled: nothing kept");
        await chooser();
        await file.setInputFiles(picture("enclave.webp"));
        await page.getByRole("img", { name: "Selected image preview" }).waitFor();
        await tap(page, "Scan text");
        await page.waitForTimeout(2500);
        await shot("scanning the chosen image's text");
        if (await button(page, "Cancel scan").isVisible()) await tap(page, "Cancel scan");
        await page.waitForTimeout(1000);
        await shot("back from the scan: the same library");
        await chooser();
        await file.setInputFiles(picture("news.webp"));
        await page.getByRole("img", { name: "Selected image preview" }).waitFor();
        await tap(page, "Save to Photos");
        await page.waitForTimeout(1500);
        await shot("saved: the library holds it");
      },
    },
    {
      id: "albums",
      title: "Keep albums, and change them from what I am looking at",
      device: "browser",
      stories: [
        'spec/app/photos/albums.md, "Story: Keep albums"',
        'spec/app/photos/index.md, "Story: Change albums from what I am looking at"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        const named = async (name: string) => {
          await page.getByLabel("Album name").fill(name);
          await onTop(page, "Save");
          await page.waitForTimeout(1000);
        };
        await chosen(capture, "news.webp", "enclave.webp", "nopa.webp");
        await shot("three photos saved in this browser");
        await tap(page, "Albums");
        await shot("the Albums tab");
        await menu(page, "Photos tools", "New album");
        await page.getByLabel("Album name").fill("Weekend in the city");
        await shot("naming a new album");
        await onTop(page, "Save");
        await page.waitForTimeout(800);
        await shot("the new album listed");
        await tap(page, "Library");
        await menu(page, "Photos tools", "Select");
        await tiles(page).nth(0).click();
        await tiles(page).nth(1).click();
        await tap(page, "Add to album");
        await shot("Add to album: choose one");
        await topmost(page).getByRole("button", { name: "Weekend in the city" }).click();
        await page.waitForTimeout(800);
        await tap(page, "Albums");
        await tap(page, "Weekend in the city");
        await page.waitForTimeout(800);
        await shot("the album holds two photos");
        await menu(page, "Photos tools", "Select");
        await tiles(page).nth(0).click();
        await shot("one of them chosen: Remove from album offered");
        await tap(page, "Remove from album");
        await page.waitForTimeout(4000);
        await shot((await tiles(page).count()) > 1 ? "one taken out of the album, yet the album still shows both" : "one photo taken out of the album");
        if (await button(page, "Cancel selection").isVisible()) await tap(page, "Cancel selection");
        await tap(page, "Back to albums");
        await tap(page, "Library");
        await tiles(page).nth(2).click();
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(800);
        await action(page, "Add to album");
        await shot("Add to album from the photo I am looking at");
        await topmost(page).getByRole("button", { name: "New album" }).click();
        await page.waitForTimeout(600);
        await shot("a new album, from Add to album");
        await named("From the viewer");
        await shot("the album made with the photo I was looking at");
        await tap(page, "Albums");
        await page.waitForTimeout(800);
        await shot("both albums listed");
        await tap(page, "Weekend in the city");
        await page.waitForTimeout(800);
        await menu(page, "Photos tools", "Rename album");
        await page.getByLabel("Album name").fill("A weekend in the city by the water with friends and far too many photos to sort out");
        await shot("a long name stops at 80 characters");
        await onTop(page, "Save");
        await page.waitForTimeout(1000);
        await shot("the album renamed");
        await menu(page, "Photos tools", "Delete album");
        await shot("deleting the album asks first");
        await onTop(page, "Delete");
        await page.waitForTimeout(1500);
        const refused = await page.getByRole("alertdialog").or(page.getByRole("dialog")).count() > 0;
        await shot(refused ? "the delete refused: its dialog stays open" : "the album deleted");
        if (refused) {
          await onTop(page, "Cancel");
          await page.waitForTimeout(800);
          await shot("cancelled: the album just renamed cannot be deleted");
        }
        if (await button(page, "Back to albums").isVisible()) await tap(page, "Back to albums");
        await tap(page, "From the viewer");
        await page.waitForTimeout(800);
        await shot("an album open, about to be deleted");
        await menu(page, "Photos tools", "Delete album");
        await shot("its own name in the question");
        await onTop(page, "Delete");
        await button(page, "Back to albums").waitFor({ state: "hidden" });
        await page.waitForTimeout(1000);
        await shot("the album showing deleted: it closed, back on the albums");
      },
    },
    {
      id: "albums-refused",
      title: "Album changes another tab made impossible, and a name of 80 characters",
      device: "browser",
      stories: [
        'spec/app/photos/albums.md, "Story: Keep albums"',
        'spec/app/photos/index.md, "Story: Change albums from what I am looking at"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(60_000);
        await chosen(capture, "news.webp", "enclave.webp");
        await tap(page, "Albums");
        await menu(page, "Photos tools", "New album");
        await page.getByLabel("Album name").waitFor();
        await page.waitForTimeout(600);
        await shot("no name yet: Save stays off");
        await page.getByLabel("Album name").pressSequentially(`${"1234567890".repeat(8)}XYZ`);
        await page.waitForTimeout(600);
        await shot("XYZ typed after 80 characters: the name ends at the 80th");
        await page.getByLabel("Album name").fill("Trip");
        await onTop(page, "Save");
        await button(page, "Trip").waitFor();
        await page.waitForTimeout(800);
        await tap(page, "Library");
        await menu(page, "Photos tools", "Select");
        await tiles(page).nth(0).click();
        await tap(page, "Add to album");
        await topmost(page).getByRole("button", { name: "Trip" }).waitFor();
        await page.waitForTimeout(800);
        await albumsRevised(page);
        await topmost(page).getByRole("button", { name: "Trip" }).click();
        await page.waitForTimeout(3000);
        await shot("the album changed in another tab: the add refused, Add to album stays open");
        await page.keyboard.press("Escape");
        await page.waitForTimeout(800);
        await shot("closed: the photo is still selected");
        await tap(page, "Add to album");
        await page.waitForTimeout(1500);
        await topmost(page).getByRole("button", { name: "Trip" }).click();
        await page.waitForTimeout(2500);
        await tap(page, "Albums");
        await tap(page, "Trip");
        await tiles(page).first().waitFor();
        await page.waitForTimeout(800);
        await shot("added once the albums were read again");
        await menu(page, "Photos tools", "Select");
        await tiles(page).nth(0).click();
        await albumsRevised(page);
        await tap(page, "Remove from album");
        await page.waitForTimeout(3000);
        await shot("the album changed in another tab: the removal refused, the photo still chosen");
        if (await button(page, "Cancel selection").isVisible()) await tap(page, "Cancel selection");
        await albumsRevised(page);
        await menu(page, "Photos tools", "Rename album");
        await page.getByLabel("Album name").fill("A trip to the coast");
        await onTop(page, "Save");
        await page.waitForTimeout(3000);
        await shot("the rename refused: its dialog stays open with the name typed");
        await onTop(page, "Cancel");
        await page.waitForTimeout(800);
        await shot("cancelled: the album keeps its name");
      },
    },
    {
      id: "albums-phone",
      title: "Albums on the phone: a new one the phone refuses, and an album the earlier Alpha made, changed and deleted",
      stories: [
        'spec/app/photos/albums.md, "Story: Keep albums"',
        'spec/app/photos/index.md, "Story: Change albums from what I am looking at"',
        'spec/app/photos/index.md, "Story: Select photos"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await onPhone(earlierAlbums, [["Harbour walks", []]]);
        await answered(capture);
        await tap(page, "Albums");
        await menu(page, "Photos tools", "New album");
        await page.getByLabel("Album name").fill("Dinners");
        await page.waitForTimeout(600);
        await shot("a new album named, not yet saved");
        await hold(capture);
        await onTop(page, "Save");
        await page.waitForTimeout(1000);
        await shot("the new album on its way: Save and Cancel wait");
        await letGo(capture);
        await page.getByLabel("Album name").waitFor({ state: "hidden" });
        await page.waitForTimeout(1500);
        await shot("the phone refused it, an album needs a photo: the dialog closed, no album made, nothing said");
        await tap(page, "Library");
        await relist(page);
        await picked(page, "Harbour at dusk.webp", "Nopa.webp");
        await tap(page, "Add to album");
        await topmost(page).getByRole("button", { name: "Harbour walks" }).waitFor();
        await page.waitForTimeout(800);
        await shot("Add to album over two selected photos");
        await hold(capture);
        await topmost(page).getByRole("button", { name: "Harbour walks" }).click();
        await page.waitForTimeout(1000);
        await shot("the add on its way");
        await letGo(capture);
        await shot("added: the dialog closed and the selection ended");
        await tap(page, "Albums");
        await page.waitForTimeout(1500);
        await shot("the album counts two");
        await tap(page, "Harbour walks");
        await tiles(page).nth(1).waitFor();
        await page.waitForTimeout(800);
        await shot("the album holds the two that were selected");
        await picked(page, "Nopa.webp");
        await shot("one chosen: Remove from album offered");
        await tap(page, "Remove from album");
        await tiles(page).nth(1).waitFor({ state: "detached" });
        await page.waitForTimeout(1000);
        await shot("taken out: the album holds the other one");
        await menu(page, "Photos tools", "Rename album");
        await page.getByLabel("Album name").fill("Harbour at night");
        await answers(capture, "unknown");
        await onTop(page, "Save");
        await page.getByLabel("Album name").waitFor({ state: "hidden" });
        await page.waitForTimeout(2500);
        await shot("a rename the phone could not confirm: the dialog closed, nothing said, the old name");
        await answers(capture, "carried");
        await menu(page, "Photos tools", "Rename album");
        await page.getByLabel("Album name").fill("Harbour at night");
        await onTop(page, "Save");
        await page.getByRole("heading", { name: "Harbour at night" }).waitFor();
        await page.waitForTimeout(800);
        await shot("renamed");
        await menu(page, "Photos tools", "Delete album");
        await topmost(page).waitFor();
        await page.waitForTimeout(600);
        await shot("deleting the album asks first");
        await hold(capture);
        await onTop(page, "Delete");
        await page.waitForTimeout(1000);
        await shot("the delete on its way: its button waits");
        await letGo(capture);
        await button(page, "Back to albums").waitFor({ state: "hidden" });
        await page.waitForTimeout(800);
        await shot("the album showing deleted: it closed, back on the albums without it");
        await tap(page, "Library");
        await relist(page);
        await picked(page, "Keys.webp");
        await tap(page, "Add to album");
        await topmost(page).getByRole("button", { name: "New album" }).waitFor();
        await page.waitForTimeout(800);
        await shot("Add to album with no album of my own yet");
        await topmost(page).getByRole("button", { name: "New album" }).click();
        await page.getByLabel("Album name").fill("From a selection");
        await onTop(page, "Save");
        await page.getByLabel("Album name").waitFor({ state: "hidden" });
        await page.waitForTimeout(2000);
        await shot("a new album for the selection refused: the dialog closed and the selection ended, nothing said");
        await tap(page, "Albums");
        await page.waitForTimeout(1500);
        await shot("no album made from the selection");
      },
    },
    ...([
      [21, "21 albums the earlier Alpha made, beside the three standard ones", "a 22nd album: Save stays off, the standard albums counted against the 24"],
      [24, "24 albums of my own kept, as the earlier Alpha made them", "24 albums of my own kept: a 25th cannot be saved"],
    ] as const).map(([count, listed, label]) => ({
      id: `albums-${String(count)}`,
      title: `${String(count)} albums kept from the earlier Alpha, and one more`,
      stories: ['spec/app/photos/albums.md, "Story: Keep albums"'] as const,
      async run(capture: Capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await onPhone(earlierAlbums, Array.from({ length: count }, (_, at) => [`Album ${String(at + 1)}`, [item([9, 8, 6][at % 3] ?? 9)]]));
        await answered(capture);
        await tap(page, "Albums");
        await button(page, `Album ${String(count)}`).scrollIntoViewIfNeeded();
        await page.waitForTimeout(1500);
        await shot(listed);
        await menu(page, "Photos tools", "New album");
        await page.getByLabel("Album name").fill("One more");
        await page.waitForTimeout(800);
        if (!(await topmost(page).getByRole("button", { name: "Save", exact: true }).isDisabled())) throw new Error("one more album can be saved");
        await shot(label);
      },
    })),
    {
      id: "albums-unknown",
      title: "Album changes the phone could not confirm, and a selection deleted elsewhere under Add to album",
      stories: [
        'spec/app/photos/index.md, "Story: Change albums from what I am looking at"',
        'spec/app/photos/albums.md, "Story: Keep albums"',
      ],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await onPhone(earlierAlbums, [["Harbour walks", [item(6), item(4)]]]);
        await answered(capture);
        await picked(page, "Harbour at dusk.webp", "Keys.webp");
        await tap(page, "Add to album");
        await topmost(page).getByRole("button", { name: "Harbour walks" }).waitFor();
        await page.waitForTimeout(800);
        await shot("Add to album open over two selected photos");
        await onPhone(binned, [item(9), item(8)]);
        await topmost(page).getByRole("button", { name: "Harbour walks" }).waitFor({ state: "hidden" });
        await page.waitForTimeout(2000);
        await shot("both deleted by another app: Add to album closed");
        if (await button(page, "Cancel selection").isVisible()) await tap(page, "Cancel selection");
        await onPhone((world) => {
          for (const row of world.photos.rows) row.trashed = false;
          world.photos.changed();
        });
        await page.waitForTimeout(2000);
        await relist(page);
        await answers(capture, "unknown");
        await picked(page, "Harbour at dusk.webp", "Keys.webp");
        await tap(page, "Add to album");
        await topmost(page).getByRole("button", { name: "Harbour walks" }).waitFor();
        await page.waitForTimeout(800);
        await topmost(page).getByRole("button", { name: "Harbour walks" }).click();
        await topmost(page).getByRole("button", { name: "Harbour walks" }).waitFor({ state: "hidden" });
        await page.waitForTimeout(2000);
        await shot("an add the phone could not confirm: the dialog closed, the selection ended, nothing said");
        await tap(page, "Albums");
        await tap(page, "Harbour walks");
        await tiles(page).nth(1).waitFor();
        await page.waitForTimeout(1000);
        await shot("the album holds only the two it held before");
        await picked(page, "Nopa.webp");
        await shot("one chosen in the album");
        await tap(page, "Remove from album");
        await page.waitForTimeout(3500);
        await shot("a removal the phone could not confirm: the selection ended, still in the album, nothing said");
        await menu(page, "Photos tools", "Delete album");
        await topmost(page).waitFor();
        await page.waitForTimeout(800);
        await shot("deleting the album asks first");
        await onTop(page, "Delete");
        await topmost(page).waitFor({ state: "hidden" });
        await page.waitForTimeout(2500);
        await shot("a delete the phone could not confirm: the question closed, the album still showing, nothing said");
      },
    },
    {
      id: "albums-new",
      title: "A new album another tab left no room for, and one the browser's storage could not confirm",
      device: "browser",
      stories: ['spec/app/photos/albums.md, "Story: Keep albums"'],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(60_000);
        await chosen(capture, "news.webp");
        await tap(page, "Albums");
        await menu(page, "Photos tools", "New album");
        await page.getByLabel("Album name").fill("Trip");
        await page.waitForTimeout(600);
        await shot("a new album named");
        await storageFull(page);
        await onTop(page, "Save");
        await page.getByLabel("Album name").waitFor({ state: "hidden" });
        await page.waitForTimeout(2000);
        await storageBack(page);
        await shot("the browser's storage failed: the dialog closed, no album listed, nothing said");
        await menu(page, "Photos tools", "New album");
        await page.getByLabel("Album name").fill("Trip");
        await page.waitForTimeout(600);
        await albumsElsewhere(page, 24);
        await onTop(page, "Save");
        await page.waitForTimeout(3000);
        await shot("another tab made 24 albums meanwhile: refused, New album stays open with the name typed, nothing said");
      },
    },
    {
      id: "camera-album",
      title: "The last photo of the Camera, older than the first page of the library, added to an album from the viewer",
      stories: ['spec/app/photos/index.md, "Story: Change albums from what I am looking at"'],
      phone: (world) => {
        world.photos.access = { scope: "full", images: "full", videos: "full" };
        world.camera.galleryVolume = "external_primary";
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await onPhone(stocked, pictures);
        await onPhone(burst, [pictures[0] ?? "", 30, false]);
        await onPhone((world, image) => {
          for (const row of world.photos.rows) row.owned = false;
          world.photos.rows.push({ id: "m:external_primary:i:1", name: "Camera 1.jpg", owned: true, kind: "image", image: image as string, date: Date.now() - 50 * 86_400_000, width: 1200, height: 800, size: 240_000, revision: "rev-image-1", mutationRevision: "rev-image-1" });
        }, pictures[2] ?? "");
        await onPhone(earlierAlbums, [["Harbour walks", []]]);
        await onPhone(answering);
        await capture.open("Camera");
        await page.getByRole("region", { name: "Camera" }).waitFor();
        await page.waitForTimeout(2000);
        await tap(page, "Open last photo");
        await button(page, "Photo actions").waitFor();
        await page.waitForTimeout(2500);
        await shot("the last capture open in Photos over the Camera");
        await tap(page, "Photo actions");
        await page.waitForTimeout(600);
        await shot("its actions: Add to album");
        await page.keyboard.press("Escape");
        await action(page, "Add to album");
        await topmost(page).getByRole("button", { name: "Harbour walks" }).waitFor();
        await shot("Add to album over the capture in the viewer");
        await hold(capture);
        await topmost(page).getByRole("button", { name: "Harbour walks" }).click();
        await page.waitForTimeout(1200);
        await shot("the capture on its way into the album");
        await letGo(capture);
        await shot("added: the dialog closed, the capture still open");
        await tap(page, "Photo info");
        await page.waitForTimeout(1200);
        await shot("its info names the album");
        await capture.press("back");
        await page.waitForTimeout(800);
        await action(page, "Add to album");
        await topmost(page).getByRole("button", { name: "New album" }).click();
        await page.getByLabel("Album name").fill("From the Camera");
        await page.waitForTimeout(600);
        await shot("a new album for the capture");
        await onTop(page, "Save");
        await page.getByLabel("Album name").waitFor({ state: "hidden" });
        await page.waitForTimeout(2500);
        await tap(page, "Photo info");
        await page.waitForTimeout(1200);
        if (await page.getByText(/From the Camera/).isVisible()) throw new Error("the phone made an album without a photo");
        await shot("the phone refused it: the dialog closed, its info names only Harbour walks, nothing said");
        await capture.press("back");
        await page.waitForTimeout(800);
        await action(page, "Add to album");
        await topmost(page).getByRole("button", { name: "Harbour walks" }).waitFor();
        await page.waitForTimeout(800);
        await shot("Add to album over the capture again");
        await onPhone((world) => { world.photos.changed(); });
        await page.waitForTimeout(3000);
        await shot((await topmost(page).getByRole("button", { name: "Harbour walks" }).isVisible()) ? "the library refreshed: the chooser is still open" : "the library refreshed: the chooser closed, the capture still open");
      },
    },
    {
      id: "deleted",
      title: "Recently deleted: see, recover, delete forever",
      device: "browser",
      stories: [
        'spec/app/photos/trash.md, "Story: See what I deleted"',
        'spec/app/photos/trash.md, "Story: Recover photos"',
        'spec/app/photos/trash.md, "Story: Delete photos forever"',
        'spec/app/photos/changes.md, "Story: Change many photos at once"',
      ],
      async run(capture) {
        const { page, shot } = capture;
        await chosen(capture, "news.webp", "enclave.webp", "nopa.webp");
        await menu(page, "Photos tools", "Select");
        await tiles(page).nth(0).click();
        await tap(page, "Favorite");
        await page.waitForTimeout(800);
        await shot("a favourite marked in the grid");
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await tap(page, "Share");
        await page.waitForTimeout(1200);
        await shot("sharing three: unavailable in this browser");
        if (!(await button(page, "Select all").isVisible())) {
          await menu(page, "Photos tools", "Select");
          await tap(page, "Select all");
        }
        await tap(page, "Delete");
        await page.waitForTimeout(1200);
        await shot("everything moved to Recently deleted");
        await tap(page, "Albums");
        await tap(page, "Recently deleted");
        await page.waitForTimeout(800);
        await shot("Recently deleted");
        await tiles(page).nth(0).click();
        await page.waitForTimeout(800);
        await shot("a deleted photo in the viewer");
        await tap(page, "Photo actions");
        await shot("a deleted photo's actions");
        await page.keyboard.press("Escape");
        await tap(page, "Back from photo");
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await shot("all of Recently deleted selected");
        await tap(page, "Deselect all");
        await tiles(page).nth(0).click();
        await tiles(page).nth(1).click();
        await shot("two chosen to recover");
        await tap(page, "Recover");
        await page.waitForTimeout(1200);
        await shot("two recovered");
        await menu(page, "Photos tools", "Select");
        await tiles(page).nth(0).click();
        await tap(page, "Delete");
        await shot("delete forever asks first");
        await onTop(page, "Delete forever");
        await page.waitForTimeout(1200);
        await shot("deleted forever: Recently deleted is empty");
        await tap(page, "Back to albums");
        await tap(page, "Library");
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await tap(page, "Delete");
        await page.waitForTimeout(1200);
        await tap(page, "Albums");
        await tap(page, "Recently deleted");
        await page.waitForTimeout(800);
        await menu(page, "Photos tools", "Delete all forever");
        await shot("emptying Recently deleted: both items counted, neither named");
        await onTop(page, "Delete forever");
        await page.waitForTimeout(1200);
        await shot("Recently deleted emptied");
      },
    },
    {
      id: "agent-reads",
      title: "Alpha asks to read my library, and no card is drawn to approve",
      stories: ['spec/app/photos/agent.md, "Story: Let Alpha read my library"'],
      async run(capture) {
        const { page, shot, world } = capture;
        await openPhotos(capture);
        await converse(page);
        proposes(world, "photos-search", { type: "photo_library_search", kind: "image", limit: 5 });
        await said(page, "what photos did I take lately?");
        await shot("a search of my library proposed: review it on your phone, and no card");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(600);
        await tap(page, "Harbour at dusk.webp");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(800);
        await converse(page);
        proposes(world, "photos-inspect", { type: "photo_library_inspect", id: item(9) });
        await said(page, "how big is this photo?");
        await shot("the open photo's details proposed: review it on your phone, and no card");
      },
    },
    {
      id: "agent-narrows",
      title: "Alpha asks to narrow the library and to select, and no card is drawn to approve",
      stories: [
        'spec/app/photos/index.md, "Story: Browse the library"',
        'spec/app/photos/index.md, "Story: Select photos"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await answered(capture);
        await converse(page);
        proposes(world, "photos-filter", { type: "photos_filter", kind: "video" });
        await said(page, "show me just my videos");
        await shot("the videos alone proposed: review it on your phone, and no card");
        await tap(page, "Minimize chat");
        await page.waitForTimeout(1200);
        await shot("the library, not narrowed");
        await tap(page, "Harbour at dusk.webp");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(800);
        await converse(page);
        proposes(world, "photos-select", { type: "photo_library_select", ids: [item(9)] });
        await said(page, "select this one in Photos");
        await shot("the open photo's selection proposed: review it on your phone, and no card");
      },
    },
    {
      id: "agent-favourites",
      title: "A favourite asked for: the resident refuses photos the phone never returned, and the search that would return them draws no card",
      stories: ['spec/app/photos/agent.md, "Story: Let Alpha change my photos"'],
      async run(capture) {
        const { page, shot, world } = capture;
        const refused = "I couldn't tell which photos you meant. Open them in Photos or ask me to find them first.";
        await answered(capture);
        await converse(page);
        world.ask.nextReplyChunks = [refused];
        await said(page, "favourite the harbour and the nopa pictures", refused);
        await shot("a favourite of two photos by name: the resident does not know which, and proposes nothing");
        proposes(world, "photos-find", { type: "photo_library_search", kind: "image" });
        await said(page, "find them first");
        await shot("the search it asked for, proposed: review it on your phone, and no card");
      },
    },
    {
      id: "agent-changes",
      title: "Alpha proposes a share and an album of the photo open, and no card is drawn to approve",
      stories: [
        'spec/app/photos/agent.md, "Story: Let Alpha change my photos"',
        'spec/app/photos/index.md, "Story: Carry out what I confirmed for Alpha"',
      ],
      async run(capture) {
        const { page, shot, world } = capture;
        await answered(capture);
        await tap(page, "Harbour at dusk.webp");
        await button(page, "Back from photo").waitFor();
        await page.waitForTimeout(800);
        await converse(page);
        proposes(world, "photos-share", { type: "photos_share", ids: [item(9)] });
        await said(page, "share this photo");
        await shot("a share of the open photo proposed: review it on your phone, and no card");
        proposes(world, "photos-album", { type: "photos_album_create", name: "Dinner", ids: [item(9)] });
        await said(page, "make an album called dinner with it");
        await shot("an album of the open photo proposed: review it on your phone, and no card");
      },
    },
    {
      id: "agent-refused",
      title: "A Photos request left for review: found only in Settings, and declined there",
      stories: ['spec/app/photos/agent.md, "Story: Let Alpha change my photos"'],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(60_000);
        await shareProposed(capture, "photos-declined");
        await agentActivity(capture);
        await page.getByRole("button", { name: "Decline" }).first().waitFor();
        await page.waitForTimeout(1000);
        await shot("the share waiting in Agent activity, Decline offered, nothing to approve it");
        await page.getByRole("button", { name: "Decline" }).first().click();
        await page.getByRole("button", { name: "Decline" }).first().waitFor({ state: "hidden" });
        await page.waitForTimeout(1200);
        await shot("declined in Agent activity");
      },
    },
    {
      id: "agent-expired",
      title: "A Photos request left for review until its time ran out",
      stories: ['spec/app/photos/agent.md, "Story: Let Alpha change my photos"'],
      async run(capture) {
        const { page, shot, world } = capture;
        page.setDefaultTimeout(60_000);
        await shareProposed(capture, "photos-expiring");
        const proposal = world.telephony.textReview?.proposal;
        if (proposal === undefined) throw new Error("no proposal");
        proposal.expiresAt = new Date(Date.now() + 30_000).toISOString();
        await shot("a share proposed, its time not yet run out: no card");
        await page.waitForTimeout(32_000);
        proposal.state = "expired";
        await shot("its time ran out: the conversation still says to review it, and no card");
        await agentActivity(capture);
        await page.getByRole("button", { name: "Refresh phone actions" }).waitFor();
        await page.waitForTimeout(2500);
        await shot("expired in Agent activity");
      },
    },
    {
      id: "undo-refused",
      title: "An Undo the phone declined, refused or could not confirm",
      stories: ['spec/app/photos/index.md, "Story: Select photos"', 'spec/app/photos/changes.md, "Story: Change many photos at once"'],
      async run(capture) {
        const { page, shot } = capture;
        page.setDefaultTimeout(60_000);
        const trashed = async (name: string) => {
          await answers(capture, "carried");
          await relist(page);
          await picked(page, name);
          await tap(page, "Delete");
          await button(page, "Undo").waitFor();
        };
        await answered(capture);
        await trashed("Archive.webp");
        await shot("a photo deleted: Undo offered");
        await answers(capture, "declined");
        await tap(page, "Undo");
        await page.waitForTimeout(2500);
        await shot("Undo pressed, Android's confirmation declined: the photo stays deleted, nothing said");
        await trashed("Nopa.webp");
        await answers(capture, "partly");
        await tap(page, "Undo");
        await page.waitForTimeout(2500);
        await shot("Undo of another refused, the photo had changed since: it stays deleted, nothing said");
        await trashed("Keys.webp");
        await answers(capture, "unknown");
        await tap(page, "Undo");
        await page.getByText("Some photo changes could not be confirmed.").waitFor();
        await page.waitForTimeout(800);
        await shot("an Undo the phone could not confirm: could not be confirmed");
        await answers(capture, "carried");
        await tap(page, "Albums");
        await page.waitForTimeout(2000);
        await shot("Recently deleted counts all three");
      },
    },
    {
      id: "unfavourited",
      title: "A selection of favourites unfavourited",
      stories: ['spec/app/photos/changes.md, "Story: Change many photos at once"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await answered(capture);
        await onPhone((world, ids) => {
          for (const row of world.photos.rows) row.favorite = (ids as string[]).includes(row.id);
          world.photos.changed();
        }, [item(9), item(6)]);
        await page.waitForTimeout(2000);
        await relist(page);
        await shot("two favourites, a heart on each");
        await picked(page, "Harbour at dusk.webp", "Nopa.webp");
        await shot("both chosen: Unfavorite offered");
        await tap(page, "Unfavorite");
        await page.waitForTimeout(2500);
        await relist(page);
        await shot("unfavourited: the hearts gone");
      },
    },
    {
      id: "left",
      title: "Photos left with photos selected, and while a run over 500 is being sent",
      stories: [
        'spec/app/photos/index.md, "Story: Select photos"',
        'spec/app/photos/changes.md, "Story: Change many photos at once"',
      ],
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        page.setDefaultTimeout(120_000);
        await answered(capture);
        await onPhone(burst, [pictures[0] ?? "", 530, false]);
        await relist(page);
        await scrolled(page, false);
        await picked(page, "Harbour at dusk.webp", "Nopa.webp");
        await shot("two photos selected");
        await press("home");
        await page.waitForTimeout(1500);
        await capture.open("Photos");
        await page.waitForTimeout(2500);
        await shot("back in Photos: nothing selected");
        await allListed(page);
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await page.waitForTimeout(800);
        await hold(capture);
        await tap(page, "Favorite");
        await button(page, "Stop remaining changes").waitFor();
        await shot("537 being favourited, the first 500 on their way");
        await press("home");
        await page.waitForTimeout(1500);
        await letGo(capture);
        await capture.open("Photos");
        await page.waitForTimeout(3000);
        await shot("Photos left meanwhile: the 500 sent are favourited, nothing said");
        await allListed(page);
        await scrolled(page, true);
        await shot("the 37 not yet sent are unchanged");
      },
    },
    {
      id: "deleted-changed",
      title: "Recently deleted changed by another app while it is open",
      stories: ['spec/app/photos/trash.md, "Story: See what I deleted"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await answered(capture);
        await onPhone(binned, [item(3), item(4), item(5)]);
        await page.waitForTimeout(2000);
        await tap(page, "Albums");
        await tap(page, "Recently deleted");
        await tiles(page).nth(2).waitFor();
        await page.waitForTimeout(1000);
        await picked(page, "Archive.webp", "Last month.webp");
        await shot("two of three chosen in Recently deleted");
        await onPhone((world, id) => {
          for (const row of world.photos.rows) if (row.id === id) row.trashed = false;
          world.photos.changed();
        }, item(4));
        await tiles(page).nth(2).waitFor({ state: "detached" });
        await page.waitForTimeout(1500);
        await shot("one recovered by another app: the list read again without it, only the other still chosen");
      },
    },
    {
      id: "recover-left",
      title: "Recently deleted closed while a recovery over 500 is being sent",
      stories: ['spec/app/photos/trash.md, "Story: Recover photos"'],
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        page.setDefaultTimeout(120_000);
        await onPhone((world) => { world.photos.trashPage = 24; });
        await answered(capture);
        await onPhone(burst, [pictures[0] ?? "", 530, true]);
        await page.waitForTimeout(2000);
        await tap(page, "Albums");
        await page.waitForTimeout(1500);
        await shot("530 in Recently deleted");
        await tap(page, "Recently deleted");
        await button(page, "Show more").waitFor();
        await allListed(page);
        await menu(page, "Photos tools", "Select");
        await tap(page, "Select all");
        await page.waitForTimeout(800);
        await hold(capture);
        await tap(page, "Recover");
        await button(page, "Stop recovery").waitFor();
        await shot("recovering all 530, the first 500 on their way");
        await press("back");
        await page.waitForTimeout(1500);
        if (await button(page, "Back to albums").isVisible()) await press("back");
        await button(page, "New album").or(button(page, "Photos tools")).waitFor();
        await page.waitForTimeout(1200);
        await shot("Back: Recently deleted closed while they are on their way");
        await letGo(capture);
        await page.waitForTimeout(2500);
        await shot("the 500 sent recovered, the 30 never sent still counted, nothing said");
        await tap(page, "Recently deleted");
        await tiles(page).first().waitFor();
        await page.waitForTimeout(1500);
        await shot("the ones never sent still in Recently deleted");
      },
    },
    {
      id: "share-other",
      title: "What a video, a large picture and a HEIC picture offer, and a delete the phone could not confirm",
      stories: ['spec/app/photos/viewer.md, "Story: Share what I am looking at"'],
      phone: (world) => {
        world.photos.selectedPicture = () => Promise.reject(new Error("This saved media is no longer available"));
      },
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        await servedClip(page);
        await answered(capture);
        await onPhone((world) => {
          for (const row of world.photos.rows) {
            if (row.id.endsWith(":9")) Object.assign(row, { name: "Harbour at dusk.jpg", size: 6 * 1024 * 1024 });
            if (row.id.endsWith(":8")) Object.assign(row, { name: "Keys.heic", size: 2 * 1024 * 1024 });
          }
          world.photos.changed();
        });
        await page.waitForTimeout(2000);
        await relist(page);
        const actions = async (name: string, label: string) => {
          await openTile(page, name);
          await button(page, "Back from photo").waitFor();
          await page.waitForTimeout(1000);
          await tap(page, "Photo actions");
          await page.waitForTimeout(600);
          await shot(label);
          await page.keyboard.press("Escape");
          await page.waitForTimeout(400);
        };
        await actions("Dinner clip.mp4", "a video's actions: Add to album, Share and Delete");
        await tap(page, "Back from photo");
        await actions("Harbour at dusk.jpg", "a JPEG of 6 MB: no Email and no Use in Messages");
        await tap(page, "Back from photo");
        await actions("Keys.heic", "a HEIC picture of 2 MB: Email is offered, Use in Messages is not");
        await action(page, "Email");
        await page.getByText("This photo could not be attached.").waitFor();
        await page.waitForTimeout(600);
        await shot("the HEIC picture's Email pressed: could not be attached");
        await page.waitForTimeout(7000);
        await answers(capture, "unknown");
        await onPhone((world) => {
          const refused = Promise.reject(new Error("Selected media is no longer deleted"));
          refused.catch(() => undefined);
          world.photos.readGate = refused;
        });
        await action(page, "Delete");
        await page.getByText("Some photo changes could not be confirmed.").waitFor();
        await page.waitForTimeout(2500);
        await shot("a delete the phone could not confirm, whose next item the phone will not read as deleted");
      },
    },
    {
      id: "edit-crop",
      title: "The crop frame prepared, refused and cancelled, and an edit left unsaved",
      stories: ['spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"'],
      async run(capture) {
        const { page, shot, onPhone, press } = capture;
        page.setDefaultTimeout(60_000);
        const ready = () => page.getByRole("button", { name: "Save copy", exact: true }).and(page.locator(":enabled")).waitFor();
        const editing = async () => {
          await tap(page, "Edit photo");
          await button(page, "Rotate").and(page.locator(":enabled")).waitFor();
          await page.waitForTimeout(1200);
        };
        await onPhone((world, image) => { world.photos.editPreview = { image: image as string, width: 1200, height: 800 }; }, pictures[1] ?? "");
        await answered(capture);
        await openTile(page, "Keys.webp");
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(1000);
        await editing();
        await previewsHeld(capture);
        await tap(page, "Crop");
        await page.getByText("Preparing photo…").waitFor();
        await page.waitForTimeout(600);
        await shot("the crop frame being prepared");
        await previewed(capture, false);
        await button(page, "Try again").waitFor();
        await shot("the crop frame could not be prepared: Try again");
        await tap(page, "Try again");
        await button(page, "Apply crop").and(page.locator(":enabled")).waitFor();
        await page.waitForTimeout(800);
        await shot("the crop frame after trying again");
        await tap(page, "Square crop");
        await tap(page, "Apply crop");
        await ready();
        await page.waitForTimeout(1200);
        await shot("cropped to a square");
        await tap(page, "Crop");
        await button(page, "Apply crop").and(page.locator(":enabled")).waitFor();
        await tap(page, "16:9 crop");
        await page.waitForTimeout(600);
        await shot("another crop chosen, not applied");
        await tap(page, "Cancel crop");
        await ready();
        await page.waitForTimeout(1200);
        await shot("cancelled: the square crop kept");
        await tap(page, "Noir");
        await ready();
        await page.waitForTimeout(800);
        await shot("Noir over the square, not saved");
        await tap(page, "Cancel edit");
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(800);
        await shot("Cancel edit: the edit dropped, the photo as it was, nothing asked");
        await editing();
        await tap(page, "Rotate");
        await ready();
        await page.waitForTimeout(800);
        await shot("turned, not saved");
        await press("home");
        await page.waitForTimeout(1500);
        await capture.open("Photos");
        await page.waitForTimeout(3000);
        await shot("Home pressed over it, then Photos again: the edit dropped, nothing asked");
        await openTile(page, "Keys.webp");
        await button(page, "Edit photo").waitFor();
        await page.waitForTimeout(1000);
        await editing();
        await shot("editing it again: untouched");
      },
    },
    {
      id: "edit-gone",
      title: "The photo being edited, or cropped, deleted by another app",
      stories: ['spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"'],
      async run(capture) {
        const { page, shot, onPhone } = capture;
        page.setDefaultTimeout(60_000);
        const editing = async (name: string) => {
          await openTile(page, name);
          await button(page, "Edit photo").waitFor();
          await page.waitForTimeout(1000);
          await tap(page, "Edit photo");
          await button(page, "Rotate").and(page.locator(":enabled")).waitFor();
          await tap(page, "Warm");
          await page.getByRole("button", { name: "Save copy", exact: true }).and(page.locator(":enabled")).waitFor();
          await page.waitForTimeout(800);
        };
        await onPhone((world, image) => { world.photos.editPreview = { image: image as string, width: 1200, height: 800 }; }, pictures[1] ?? "");
        await answered(capture);
        await editing("Keys.webp");
        await shot("a photo being edited");
        await onPhone(binned, [item(8)]);
        await page.getByText("This item is no longer available.").waitFor();
        await page.waitForTimeout(800);
        await shot("deleted by another app: the editor closed, this item is no longer available");
        await tap(page, "Back from photo");
        await relist(page);
        await editing("Archive.webp");
        await tap(page, "Crop");
        await button(page, "Apply crop").and(page.locator(":enabled")).waitFor();
        await page.waitForTimeout(800);
        await shot("a photo being cropped");
        await onPhone(binned, [item(4)]);
        await page.getByText("This item is no longer available.").waitFor();
        await page.waitForTimeout(800);
        await shot("deleted by another app: the crop closed, this item is no longer available");
      },
    },
    {
      id: "edit-video-loading",
      title: "The video editor loading, unable to load, and left with changes",
      stories: ['spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"'],
      phone: (world) => {
        world.photos.beginVideoEdit = () => Promise.resolve({ sessionId: "alpha-test-video-edit", operationId: "alpha-test-video-edit", duration: 5, width: 480, height: 320 });
      },
      async run(capture) {
        const { page, shot, press } = capture;
        page.setDefaultTimeout(60_000);
        const clip = fs.readFileSync(picture("clip.webm"));
        let serving: "held" | "failing" | "served" = "held";
        const waiting: (() => void)[] = [];
        await page.route(/_alpha_video_\/clip\.mp4/, async (route) => {
          if (serving === "held") await new Promise<void>((resolve) => { waiting.push(resolve); });
          await (serving === "served" ? route.fulfill({ status: 200, contentType: "video/webm", body: clip }) : route.abort());
        });
        await answered(capture);
        await openTile(page, "Dinner clip.mp4");
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(1500);
        await tap(page, "Edit video");
        await page.getByText("Loading video…").waitFor();
        await page.waitForTimeout(800);
        await shot("the video editor loading: its tools off");
        serving = "failing";
        for (const go of waiting.splice(0)) go();
        await page.getByText("Couldn’t load").waitFor();
        await page.waitForTimeout(800);
        await shot("the video editor could not load the video");
        await tap(page, "Close video editor");
        await tap(page, "Back from photo");
        serving = "served";
        await openTile(page, "Dinner clip.mp4");
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(2000);
        await tap(page, "Edit video");
        await button(page, "Rotate video").and(page.locator(":enabled")).waitFor();
        await tap(page, "Rotate video");
        await button(page, "Save video copy").and(page.locator(":enabled")).waitFor();
        await page.waitForTimeout(1000);
        await shot("a video turned, not saved");
        await tap(page, "Close video editor");
        await button(page, "Edit video").waitFor();
        await page.waitForTimeout(1200);
        await shot("Close video editor: the edit dropped, the video as it was, nothing asked");
        await tap(page, "Edit video");
        await button(page, "Rotate video").and(page.locator(":enabled")).waitFor();
        await tap(page, "Crop video");
        await page.waitForTimeout(1000);
        await shot("a video cropped, not saved");
        await press("home");
        await page.waitForTimeout(1500);
        await capture.open("Photos");
        await page.waitForTimeout(3000);
        await shot("Home pressed over it, then Photos again: the edit dropped, nothing asked");
      },
    },
  ],
  unshown: [
    {
      story: 'spec/app/photos/actor.md, "Story: Know who did what"',
      why: "Provenance, not a screen: every event the Photos machines take names its sender (Owner, Agent or Phone), and no screen shows it by design; Photos.tsx and Viewer.tsx render no attribution of a change.",
    },
  ],
  unreachable: [
    {
      story: 'spec/app/photos/index.md, "Story: Look at what I just took on the lock screen"',
      why: "Camera hands Photos only { libraryId, ownedId } (apps/app/src/platform/photos.vibe:834-837, apps/app/src/camera/camera.vibe:413), while handoffScope reads a `secure` field no handoff carries (apps/app/src/photos/photos.vibe:204-209), so showView (photos.vibe:655) always sends secure: false and the lock-screen view of the session's captures never opens.",
    },
  ],
};
