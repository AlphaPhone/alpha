import { createScanPdf } from "@elizaos/plugin-files-client";
import { Effect, ManagedRuntime, Option } from "effect";
import { expect, it } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Scan } from "../gen/app__files__scan.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import type { ThinWebScreenBridge } from "../src/assistant/thin-web-screen.ts";
import filesArea from "../src/files/index.tsx";
import { changeDraft, readDraft, type StoredPage } from "../src/files/scanStore.vibe";
import { Documents } from "../src/platform/documents.vibe";
import { Files } from "../src/platform/files.vibe";
import { browserLibrary } from "../src/platform/library.vibe";
import { closeAll, coverLifted, later, only, open, openOver, until } from "./alpha.tsx";
import { chooseFile, pickBrowserFile, reviewedDownload, withBrowserDownload } from "./browser-download.ts";
import { holdHomeRole, scene } from "./fakes/scene.ts";
import { alsoPending, textReview } from "./fakes/text-review.ts";
import { fakeWorld } from "./fakes/world.vibe";
import { bindDirect, deviceReceipts, directProposal, lastOwnerTurn, setAskFirst } from "./review-support.tsx";
import "../src/main.css";

async function scannedPage(width: number): Promise<Blob> {
  const canvas = new OffscreenCanvas(width, 50);
  const paint = canvas.getContext("2d");
  if (!paint) throw new Error("The scan fixture has no canvas context");
  paint.fillRect(0, 0, width, 50);
  return canvas.convertToBlob({ type: "image/png" });
}

function silentRecording() {
  const count = 96_000;
  const bytes = new Uint8Array(44 + count).fill(128, 44);
  const head = new DataView(bytes.buffer);
  bytes.set(new TextEncoder().encode("RIFF"), 0);
  bytes.set(new TextEncoder().encode("WAVEfmt "), 8);
  bytes.set(new TextEncoder().encode("data"), 36);
  head.setUint32(4, 36 + count, true);
  head.setUint32(16, 16, true);
  head.setUint16(20, 1, true);
  head.setUint16(22, 1, true);
  head.setUint32(24, 8_000, true);
  head.setUint32(28, 8_000, true);
  head.setUint16(32, 1, true);
  head.setUint16(34, 8, true);
  head.setUint32(40, count, true);
  return String.fromCharCode(...bytes.slice(0, 48_000)) + String.fromCharCode(...bytes.slice(48_000));
}

async function videoRecording() {
  const response = await fetch(new URL("./fakes/img/clip-minute.webm", import.meta.url));
  if (!response.ok) throw new Error("The video fixture could not be read");
  return Array.from(new Uint8Array(await response.arrayBuffer()), (byte) => String.fromCharCode(byte)).join("");
}

type FilesScene = ReturnType<typeof scene> & { phone: true; image: true };

async function openFilesDocuments(
  launcher: Awaited<ReturnType<typeof openLauncherFiles>> | undefined,
  world: FilesScene,
  seed: (world: FilesScene) => void,
  category?: "Images" | "Videos",
) {
  const listing = page.getByRole("group", { name: "Listed", exact: true });
  if (launcher === undefined) {
    seed(world);
    await page.viewport(390, 844);
    await openOver(fakeWorld(world), only("view:Files", "notice"), { world, surface: { mode: "app", view: "Files" } });
  } else if (category) {
    await page.getByRole("button", { name: category, exact: true }).click();
    const groups = page.getByRole("group", { name: "Folders", exact: true });
    const folder = groups.getByRole("button", { name: "Open Documents", exact: true });
    await expect.element(folder).toBeEnabled();
    const position = Array.from(groups.element().children).indexOf(folder.element()) + 1;
    expect(position).toBeGreaterThan(0);
    const label = `Open folder in position ${position}`;
    const metadata = await launcher.press(label, `open-${category}-folder`);
    const controls: unknown = expect.arrayContaining([{ role: "button", label }]);
    expect(metadata).toMatchObject({ screen: { view: "files", controls } });
    expect(JSON.stringify(metadata)).not.toMatch(/Documents|Download|Private (preview|unreadable|playback) fixture|Internal storage/u);
    await expect.poll(() => world.files.watching).toBe("primary:Documents");
    await expect.element(listing.getByRole("button", { name: "notes.txt", exact: true })).toBeVisible();
    await minimizeFilesChat(launcher.dock);
    return listing;
  }
  await page.getByRole("button", { name: "Internal storage", exact: true }).click();
  await listing.getByRole("button", { name: "Documents", exact: true }).click();
  return listing;
}

async function openLauncherFiles(
  operationId: string,
  action: Parameters<typeof textReview>[2],
  prepare?: (world: FilesScene) => void,
) {
  await page.viewport(390, 844);
  const world: FilesScene = { ...scene(), phone: true, image: true };
  holdHomeRole(world);
  prepare?.(world);
  const review = textReview(world.notes.owner, operationId, action);
  world.telephony.textReview = review;
  const { alpha } = await open(world, only("home", "assistant", "notice", "view:Files"));
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Files" })));
  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const press = async (label: string, operation: string) => {
    const request = await prepareFilesPress(dock, world, operation, label);
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Ready."];
    world.ask.nextActions = () => bindDirect(world, request);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await deviceReceipts(alpha, request).toEqual([expect.objectContaining({ outcome: "applied", operationId: operation })]);
    return world.ask.metadata?.at(-1);
  };
  return { world, review, alpha, dock, press };
}

async function openDocumentsNotes(select: boolean) {
  await page.getByRole("button", { name: "Internal storage", exact: true }).click();
  const listed = page.getByRole("group", { name: "Listed", exact: true });
  await listed.getByRole("button", { name: "Documents", exact: true }).click();
  const notes = listed.getByRole("button", { name: "notes.txt", exact: true });
  if (!select) {
    await notes.click();
    return { listed, notes };
  }
  await expect.element(notes).toBeVisible();
  await page.getByRole("button", { name: "Files options", exact: true }).click();
  await page.getByRole("menuitem", { name: "Select", exact: true }).click();
  await notes.click();
  await expect.element(notes).toHaveAttribute("aria-pressed", "true");
  return { listed, notes };
}

async function openLauncherTrashFixture(operation: string, id: string, name: string) {
  let item: FilesScene["files"]["trash"][number] | undefined;
  const session = await openLauncherFiles(
    operation,
    { type: "screen_press", label: "Cancel" },
    (prepared) => {
      item = { id, was: { volume: "primary", path: `Documents/${name}`, directory: false, mimeType: "text/plain", size: 720, modified: 4 }, deletedAt: prepared.now };
      prepared.files.trash.push(item);
    },
  );
  await page.getByRole("button", { name: "Trash", exact: true }).click();
  const trash = page.getByRole("group", { name: "In the Trash", exact: true });
  const row = trash.getByRole("button", { name, exact: true });
  await expect.element(row).toBeVisible();
  return { ...session, item, trash, row };
}

async function closeNotesDetailsFromDock(
  world: FilesScene,
  review: ReturnType<typeof textReview>,
  replyText: string,
) {
  const details = page.getByRole("dialog", { name: "notes.txt", exact: true });
  await expect.element(details.getByText("Internal storage › Documents", { exact: true })).toBeVisible();
  const portal = details.element();
  await askInFilesDock(details, world, review, "Press Close details", replyText);
  return { details, portal };
}

async function askInFilesDock(
  scope: ReturnType<typeof page.getByRole>,
  world: FilesScene,
  review: ReturnType<typeof textReview>,
  prompt: string,
  replyText: string,
) {
  const dock = scope.getByRole("region", { name: "Ask Alpha", exact: true });
  await expect.element(dock).toBeVisible();
  await dock.getByRole("button", { name: "Open conversation" }).click();
  await dock.getByRole("textbox", { name: "Message Alpha", exact: true }).fill(prompt);
  world.ask.metadata = [];
  world.ask.nextReplyChunks = [replyText];
  world.ask.nextActions = () => bindDirect(world, review);
  await dock.getByRole("button", { name: "Send", exact: true }).click();
  return dock;
}

async function prepareFilesPress(
  dock: ReturnType<typeof page.getByRole>,
  world: ReturnType<typeof scene>,
  operation: string,
  label: string,
) {
  const review = textReview(world.notes.owner, operation, { type: "screen_press", label });
  world.telephony.textReview = review;
  const open = dock.getByRole("button", { name: "Open conversation", exact: true });
  if (open.query() !== null) await open.click();
  await dock.getByRole("textbox", { name: "Message Alpha", exact: true }).fill(`Press ${label}`);
  return review;
}

async function minimizeFilesChat(dock: ReturnType<typeof page.getByRole>) {
  const minimize = dock.getByRole("button", { name: "Minimize chat", exact: true });
  await minimize.click({ timeout: 4_000 });
  await expect.element(minimize).not.toBeInTheDocument();
}

function expectFilesButtonLayer(world: FilesScene, layer: string, ...labels: readonly string[]) {
  const metadata = world.ask.metadata?.at(-1);
  expect(metadata).toMatchObject({ screen: { view: "files", layer, controls: labels.map((label): unknown =>
    expect.objectContaining({ label, role: "button" })) } });
  return metadata;
}

async function openFilesSurface(world: ReturnType<typeof scene>, standalone: boolean) {
  const { alpha } = standalone
    ? await openOver(fakeWorld(world), only("view:Files", "notice"), { world, surface: { mode: "app", view: "Files" } })
    : await open(world, only("home", "assistant", "notice", "view:Files"));
  if (!standalone) {
    await coverLifted(alpha);
    await setAskFirst(alpha, false);
    await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Files" })));
  }
  return alpha;
}

function folderDraftHandles(draft: ReturnType<typeof page.getByRole>) {
  const name = draft.getByRole("textbox", { name: "Name", exact: true });
  const dock = draft.getByRole("region", { name: "Ask Alpha", exact: true });
  const composer = dock.getByRole("textbox", { name: "Message Alpha", exact: true });
  const send = dock.getByRole("button", { name: "Send", exact: true });
  return { name, dock, composer, send };
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it.each([
  { surface: "Launcher", kind: "audio" }, { surface: "standalone Files", kind: "audio" },
  { surface: "Launcher", kind: "video" }, { surface: "standalone Files", kind: "video" },
] as const)('Plays, pauses and mutes local $kind in $surface (spec/app/files/preview.md, "Story: Look at a file")', async ({ surface, kind }) => {
  const audio = kind === "audio";
  const name = audio ? "Private playback fixture.wav" : "Private playback fixture.webm";
  const path = `Documents/${name}`;
  const title = audio ? "Audio preview" : "Video preview";
  const layer = `files-preview-${kind}`;
  const bytes = audio ? silentRecording() : await videoRecording();
  const seed = (world: FilesScene) => {
    world.files.drawsPages = true;
    world.files.texts[path] = bytes;
    world.files.stored.push({ volume: "primary", path, directory: false, mimeType: audio ? "audio/wav" : "video/webm", size: bytes.length, modified: 6 });
  };
  try {
    const start = { type: "screen_press", label: `Play ${kind}` } as const;
    const launcher = surface === "Launcher" ? await openLauncherFiles(`start-files-${kind}`, start, seed) : undefined;
    const world: FilesScene = launcher?.world ?? { ...scene(), phone: true, image: true };
    const listing = await openFilesDocuments(launcher, world, seed, audio ? undefined : "Videos");
    const row = listing.getByRole("button", { name, exact: true });
    await expect.element(row).toBeVisible();
    const rows = listing.element();
    const button = row.element();
    const position = Array.from(rows.children).findIndex((entry) => entry.contains(button)) + 1;
    expect(position).toBeGreaterThan(0);
    const openLabel = `Open ${kind} in position ${position}`;
    const bridge = (window as Window & { alphaThinScreen?: ThinWebScreenBridge }).alphaThinScreen;
    const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
    let openId: string | undefined;
    if (launcher !== undefined) {
      const metadata = await launcher.press(openLabel, `open-files-${kind}`);
      const expectedOpenControls: unknown = expect.arrayContaining([{ role: "button", label: openLabel }]);
      expect(metadata).toMatchObject({ screen: { view: "files", controls: expectedOpenControls } });
      expect(JSON.stringify(metadata)).not.toMatch(/Private playback fixture|data:(?:audio|video)/u);
    } else {
      await expect.poll(() => bridge?.read()?.offer?.controls.find(({ label }) => label === openLabel)?.id).toBeDefined();
      const offer = bridge?.read()?.offer;
      openId = offer?.controls.find(({ label }) => label === openLabel)?.id;
      if (bridge === undefined || openId === undefined) throw new Error("Files did not offer the visible recording");
      expect(JSON.stringify(offer)).not.toMatch(/Private playback fixture|data:(?:audio|video)/u);
      const initial = bridge.perform(openId);
      await expect.poll(() => initial === "pending" ? bridge.status(openId ?? "") : initial).toBe("applied");
      expect(bridge.perform(openId)).toBe("refused");
    }
    const preview = page.getByRole("dialog", { name: title, exact: true });
    await expect.element(preview.getByRole("button", { name: start.label, exact: true })).toBeVisible();
    const player = preview.element().querySelector(kind);
    if (player === null) throw new Error("Files did not mount the recording");
    await expect.poll(() => player.readyState).toBeGreaterThanOrEqual(HTMLMediaElement.HAVE_METADATA);
    expect({ paused: player.paused, position: player.currentTime, autoplay: player.autoplay, bytes: world.files.texts[path] })
      .toEqual({ paused: true, position: 0, autoplay: false, bytes });
    const press = async (label: `${"Play" | "Pause" | "Mute" | "Unmute"} ${typeof kind}`, operation: string) => {
      const role = label.startsWith("Play") || label.startsWith("Pause") ? "button" : "toggle";
      if (launcher !== undefined) {
        expect(dock.element().closest("[data-alpha-assistant-host]")?.closest("main")).toBe(player.closest("[data-alpha-view='Files']")?.closest("main"));
        const metadata = await launcher.press(label, operation);
        const control: unknown = expect.objectContaining({ role, label });
        const controls: unknown = expect.arrayContaining([control]);
        expect(metadata).toMatchObject({ screen: { view: "files", layer: title, controls } });
        expect(JSON.stringify(metadata)).not.toMatch(/Private playback fixture|Internal storage|Documents|data:(?:audio|video)/u);
        return undefined;
      }
      const offer = () => bridge?.read()?.offer;
      const idShape: unknown = expect.any(String);
      const control: unknown = expect.objectContaining({ role, label, id: idShape });
      const controls: unknown = expect.arrayContaining([control]);
      await expect.poll(offer).toMatchObject({ layer, controls });
      const observed = offer();
      expect(JSON.stringify(observed)).not.toMatch(/Private playback fixture|Internal storage|Documents|data:(?:audio|video)/u);
      const id = observed?.controls.find((control) => control.label === label)?.id;
      if (id === undefined || bridge === undefined) throw new Error("Files did not offer the mounted media control");
      const result = bridge.perform(id);
      await expect.poll(() => result === "pending" ? bridge.status(id) : result).toBe("applied");
      return id;
    };
    const playId = await press(start.label, `start-files-${kind}`);
    await expect.poll(() => player.currentTime).toBeGreaterThan(0);
    if (player instanceof HTMLVideoElement) expect(player.videoWidth).toBeGreaterThan(0);
    await expect.element(preview.getByRole("button", { name: `Mute ${kind}`, exact: true })).toBeVisible();
    expect({ muted: player.muted, paused: player.paused, nativeControls: player.controls })
      .toEqual({ muted: false, paused: false, nativeControls: true });
    await press(`Mute ${kind}`, `mute-files-${kind}`);
    expect({ muted: player.muted, paused: player.paused }).toEqual({ muted: true, paused: false });
    const pauseId = await press(`Pause ${kind}`, `pause-files-${kind}`);
    expect({ muted: player.muted, paused: player.paused }).toEqual({ muted: true, paused: true });
    await press(`Unmute ${kind}`, `unmute-files-${kind}`);
    expect({ muted: player.muted, paused: player.paused }).toEqual({ muted: false, paused: true });
    expect(preview.element().querySelector(kind)).toBe(player);
    await expect.element(preview.getByRole("button", { name: start.label, exact: true })).toBeVisible();
    if (launcher !== undefined) {
      await minimizeFilesChat(dock);
      expect(preview.element().querySelector(kind)).toBe(player);
    }
    const staleMute = bridge?.read()?.offer?.controls.find((control) => control.label === `Mute ${kind}`)?.id;
    await preview.getByRole("button", { name: "Close", exact: true }).click();
    await expect.element(preview).not.toBeInTheDocument();
    expect(player.isConnected).toBe(false);
    expect(listing.element()).toBe(rows);
    await row.click();
    await expect.element(preview.getByRole("button", { name: start.label, exact: true })).toBeVisible();
    if (bridge !== undefined && playId !== undefined && pauseId !== undefined) {
      if (staleMute === undefined) throw new Error("Files did not offer mute before leaving the preview");
      expect([bridge.perform(playId), bridge.perform(pauseId), bridge.perform(staleMute)]).toEqual(["refused", "refused", "refused"]);
    }
    expect(world.files.texts[path]).toBe(bytes);
  } finally {
    await closeAll();
  }
}, 30_000);

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/assistant/context.md, "A turn asked while Files shows a readable document attaches it for that turn"
it.each(["Launcher", "standalone Files"] as const)('Opens and closes a local plain text preview in %s (spec/app/files/preview.md, "Story: Look at a file")', async (surface) => {
  const path = "Documents/notes.txt";
  const words = "local text";
  const privateDetails = /notes\.txt|local text|Documents\/|text\/plain/u;
  const seed = (world: FilesScene) => {
    world.ask.spokenFiles = [];
    world.files.texts[path] = words;
    world.files.stored.push({ volume: "primary", path: "Documents/word.txt", directory: false, mimeType: "application/msword", size: 23, modified: 1 });
  };
  try {
    const launcher = surface === "Launcher" ? await openLauncherFiles("open-listed-text", { type: "screen_press", label: "Open text in position 2" }, seed) : undefined;
    const world: FilesScene = launcher?.world ?? { ...scene(), phone: true, image: true };
    const listing = await openFilesDocuments(launcher, world, seed);
    const row = listing.getByRole("button", { name: "notes.txt", exact: true });
    await expect.element(row).toBeVisible();
    const retained = listing.element();
    const position = Array.from(retained.children).findIndex((entry) => entry.contains(row.element())) + 1;
    const open = `Open text in position ${position}`;
    const bridge = (window as Window & { alphaThinScreen?: ThinWebScreenBridge }).alphaThinScreen;
    const preview = page.getByRole("dialog", { name: "Preview", exact: true });
    const offered = (label: string) => bridge?.read()?.offer?.controls.find((control) => control.label === label)?.id;
    const press = async (label: string, operation: string) => {
      if (launcher) {
        const metadata = await launcher.press(label, operation);
        const controls: unknown = expect.arrayContaining([{ role: "button", label }]);
        expect(metadata).toMatchObject({ screen: { view: "files", controls } });
        expect(JSON.stringify(metadata)).not.toMatch(privateDetails);
        return;
      }
      await expect.poll(() => offered(label)).toBeDefined();
      const offer = bridge?.read()?.offer;
      const id = offer?.controls.find((control) => control.label === label)?.id;
      if (!bridge || !id) throw new Error("Missing Files action");
      expect(JSON.stringify(offer)).not.toMatch(privateDetails);
      const result = bridge.perform(id);
      await expect.poll(() => result === "pending" ? bridge.status(id) : result).toBe("applied");
      expect(bridge.perform(id)).toBe("refused");
    };
    if (bridge) {
      await expect.poll(() => bridge.read()?.offer?.controls.filter(({ label }) => label.startsWith("Open text in position ")).map(({ label }) => label)).toEqual([open]);
    }
    await press(open, "open-listed-text");
    await expect.element(preview.getByText(words, { exact: true })).toBeVisible();
    const seen = seeScreen(document);
    expect(seen?.root).toBe(preview.element());
    expect(JSON.stringify([seen?.heading, seen?.text, seen?.controls.map(({ control }) => control)])).not.toMatch(privateDetails);
    await press("Close", "close-listed-text");
    await expect.element(preview).not.toBeInTheDocument();
    await expect.element(row).toBeVisible();
    expect(listing.element()).toBe(retained);
    if (launcher) expect(world.ask.spokenFiles?.map(({ images }) => images)).toEqual([undefined, undefined]);
    if (bridge) {
      const item = world.files.stored.find((file) => file.path === path);
      if (!item) throw new Error("Missing plain text fixture");
      for (const changed of ["revision", "secret"]) {
        const id = offered(open);
        if (!id) throw new Error("Missing visible text row");
        if (changed === "revision") item.modified += 1;
        else { item.modified -= 1; world.files.texts[path] = "Your verification code is 482913"; }
        const forgotten = world.files.forgotten.length;
        expect(bridge.perform(id)).toBe("pending");
        await expect.poll(() => world.files.forgotten.length).toBe(forgotten + 1);
        await expect.element(preview).not.toBeInTheDocument();
        expect(listing.element()).toBe(retained);
      }
      world.files.texts[path] = words;
      await press(open, "reopen-listed-text");
      await expect.element(preview.getByText(words, { exact: true })).toBeVisible();
      const staleClose = offered("Close");
      if (!staleClose) throw new Error("Missing text preview close");
      item.modified += 1;
      world.files.texts[path] = "New draft.";
      world.files.changed();
      await expect.element(preview).not.toBeInTheDocument();
      await expect.element(row).toBeVisible();
      expect(bridge.perform(staleClose)).toBe("refused");
      const after = seeScreen(document);
      expect(JSON.stringify([after?.text, after?.controls.map(({ control }) => control)])).not.toMatch(/notes\.txt|New draft\./u);
    }
    expect([world.files.opened, world.files.shared]).toEqual([[], []]);
  } finally {
    await closeAll();
  }
}, 30_000);

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it.each(["Launcher", "standalone Files"] as const)('Opens a visible stored image in %s (spec/app/files/preview.md, "Story: Look at a file")', async (surface) => {
  const name = "Private preview fixture.png";
  const brokenName = "Private unreadable fixture.png";
  const bytes = String.fromCharCode(...new Uint8Array(await (await scannedPage(23)).arrayBuffer()));
  const seed = (world: FilesScene) => {
    world.files.drawsPages = true;
    for (const [file, data] of [[name, bytes], [brokenName, "Invalid local PNG"]] as const) {
      const path = `Documents/${file}`;
      world.files.texts[path] = data;
      world.files.stored.push({ volume: "primary", path, directory: false, mimeType: "image/png", size: data.length, modified: 8 });
    }
  };
  try {
    const opening = "open-listed-image";
    const launcher = surface === "Launcher" ? await openLauncherFiles(opening, { type: "screen_press", label: "Open image in position 1" }, seed) : undefined;
    const world: FilesScene = launcher?.world ?? { ...scene(), phone: true, image: true };
    const listing = await openFilesDocuments(launcher, world, seed, "Images");
    const labelFor = async (file: string) => {
      const row = listing.getByRole("button", { name: file, exact: true });
      await expect.element(row).toBeVisible();
      return `Open image in position ${Array.from(listing.element().children).findIndex((entry) => entry.contains(row.element())) + 1}`;
    };
    const label = await labelFor(name);
    const retained = listing.element();
    const stored = structuredClone(world.files.stored);
    const bridge = (window as Window & { alphaThinScreen?: ThinWebScreenBridge }).alphaThinScreen;
    const offered = (label: string) => bridge?.read()?.offer?.controls.find((control) => control.label === label)?.id;
    const closedExternal = [...world.files.opened];
    const privateDetails = /Private (preview|unreadable) fixture|Documents\/|data:image/u;
    const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
    let handle: string | undefined;
    if (launcher !== undefined) {
      const metadata = await launcher.press(label, opening);
      const expectedControls: unknown = expect.arrayContaining([{ role: "button", label }]);
      expect(metadata).toMatchObject({ screen: { view: "files", controls: expectedControls } });
      expect(JSON.stringify(metadata)).not.toMatch(privateDetails);
    } else {
      await expect.poll(() => offered(label)).toBeDefined();
      const offer = bridge?.read()?.offer;
      handle = offer?.controls.find((control) => control.label === label)?.id;
      if (bridge === undefined || handle === undefined) throw new Error("Files did not offer the visible stored image");
      expect(JSON.stringify(offer)).not.toMatch(privateDetails);
      const result = bridge.perform(handle);
      await expect.poll(() => result === "pending" ? bridge.status(handle ?? "") : result).toBe("applied");
    }
    const preview = page.getByRole("dialog", { name: "Image preview", exact: true });
    const picture = preview.getByRole("img", { name, exact: true });
    await expect.element(picture).toBeVisible();
    const img = picture.element();
    if (!(img instanceof HTMLImageElement)) throw new Error("Files did not mount an image");
    expect([img.complete, img.naturalWidth, img.naturalHeight, img.currentSrc]).toEqual([true, 23, 50, `data:image/png;base64,${btoa(bytes)}`]);
    const screen = seeScreen(document);
    expect(screen?.root).toBe(preview.element());
    expect(screen?.layer).toBe("Image preview");
    await expect.element(preview.getByRole("button", { name: `Rename ${name}`, exact: true })).toBeEnabled();
    expect(screen?.controls.some(({ control }) => control.role === "button" && control.label === "Rename")).toBe(true);
    expect(JSON.stringify([screen?.text, screen?.controls.map(({ control }) => control)])).not.toMatch(/Private (preview|unreadable) fixture|Internal storage|Documents|data:image/u);
    if (launcher !== undefined) await minimizeFilesChat(dock);
    await preview.getByRole("button", { name: "Close", exact: true }).click();
    await expect.element(preview).not.toBeInTheDocument();
    expect([img.isConnected, listing.element()]).toEqual([false, retained]);
    if (bridge !== undefined && handle !== undefined) {
      expect(bridge.perform(handle)).toBe("refused");
      const broken = await labelFor(brokenName);
      await expect.poll(() => offered(broken)).toBeDefined();
      const brokenHandle = offered(broken);
      if (brokenHandle === undefined) throw new Error("Files did not offer the visible image before reading it");
      expect(bridge.perform(brokenHandle)).toBe("pending");
      const brokenPicture = preview.getByRole("img", { name: brokenName, exact: true });
      await expect.element(brokenPicture).toBeVisible();
      await expect.poll(() => {
        const img = brokenPicture.element();
        return img instanceof HTMLImageElement && img.complete && img.naturalWidth === 0;
      }).toBe(true);
      await expect.poll(() => bridge.status(brokenHandle), { timeout: 6_000 }).toBe("uncertain");
      await preview.getByRole("button", { name: "Close", exact: true }).click();
      await expect.element(preview).not.toBeInTheDocument();
      expect(listing.element()).toBe(retained);
    }
    expect([world.files.opened, world.files.stored, world.files.texts[`Documents/${name}`]]).toEqual([closedExternal, stored, bytes]);
  } finally {
    await closeAll();
  }
}, 30_000);

// spec/app/files/recent.md, "Story: Pick a file with the system picker"; spec/app/files/preview.md, "Story: Look at a file"
it("imports a chosen file, opens its text, and finds it again in a new browser library runtime", async () => {
  const name = `alpha-library-${crypto.randomUUID()}.txt`;
  const path = `Download/${name}`;
  const words = "A local Files fixture.";
  const first = ManagedRuntime.make(browserLibrary);
  const reopened = ManagedRuntime.make(browserLibrary);
  try {
    const chosen = await pickBrowserFile(new File([words], name, { type: "text/plain" }), first);
    const original = Option.getOrThrow(first.runSync(Effect.map(Documents, (documents) => documents.client)));
    expect(await original.read(chosen)).toMatchObject({ status: "read", text: words });
    await first.dispose();

    const storage = Option.getOrThrow(reopened.runSync(Effect.map(Files, (files) => files.plugin)));
    const listed = await storage.storageList({ path: "Download" });
    expect(listed.status).toBe("ready");
    expect(listed.entries?.map((entry) => entry.name)).toContain(name);
    const selection = await storage.storageSelect({ path });
    if (selection.status !== "selected" || !("selectionId" in selection)) throw new Error("the imported file could not be selected");
    const documents = Option.getOrThrow(reopened.runSync(Effect.map(Documents, (port) => port.client)));
    const id = selection.selectionId as typeof chosen;
    expect(await documents.read(id)).toMatchObject({ status: "read", text: words });

    const remove = await reviewedDownload(storage, name);
    await remove();
    expect(await documents.read(id)).toMatchObject({ status: "unavailable" });
  } finally {
    await first.dispose();
    await reopened.dispose();
  }
});

// spec/app/files/preview.md, "A page is shown only when the worker drew it in isolation and handed it over unwritable"
it("draws the selected PDF one page at a time", async () => {
  const images = await Promise.all([scannedPage(40), scannedPage(60)]);
  const bytes = await Effect.runPromise(createScanPdf({ title: "Files preview", creator: "Alpha" }, images));
  const file = new File([bytes], `alpha-pdf-${crypto.randomUUID()}.pdf`, { type: "application/pdf" });
  await withBrowserDownload(file, async ({ runtime, id }) => {
    const documents = Option.getOrThrow(runtime.runSync(Effect.map(Documents, (port) => port.client)));
    const first = await documents.pdf(id, 1);
    const second = await documents.pdf(id, 2);
    expect(first).toMatchObject({ status: "rendered", page: 1, pageCount: 2 });
    expect(second).toMatchObject({ status: "rendered", page: 2, pageCount: 2 });
    if (!first.imageUri || !second.imageUri) throw new Error("PDF pages did not produce browser images");
    expect(first.imageUri).not.toBe(second.imageUri);
    expect((await (await fetch(second.imageUri)).blob()).type).toBe("image/png");
    expect(await documents.pdf(id, 3)).toMatchObject({ status: "failed" });
    await documents.forget(id);
    await expect(fetch(second.imageUri)).rejects.toThrow();
  });
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Closes the exact file details from its Ask Alpha dock (spec/app/files/preview.md, "Story: Look at a file")', async () => {
  const content = "Words in the owner's opened document";
  try {
    const { world, review, alpha } = await openLauncherFiles(
      "close-file-details",
      { type: "screen_press", label: "Close details" },
      (prepared) => { prepared.files.texts["Documents/notes.txt"] = content; },
    );
    await openDocumentsNotes(false);
    const preview = page.getByRole("dialog", { name: "Preview", exact: true });
    await expect.element(preview.getByText(content, { exact: true })).toBeVisible();
    const opened = preview.element();
    const providerCalls = world.files.calls.length;
    await preview.getByRole("button", { name: "File actions", exact: true }).click();
    await page.getByRole("menuitem", { name: "Details", exact: true }).click();

    const { details, portal } = await closeNotesDetailsFromDock(world, review, "Closing the file details.");

    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "close-file-details" })]);
    await expect.element(details).not.toBeInTheDocument();
    await expect.element(preview.getByText(content, { exact: true })).toBeVisible();
    expect([portal.isConnected, preview.element() === opened, world.files.calls.slice(providerCalls)]).toEqual([false, true, []]);
    const metadata = expectFilesButtonLayer(world, "File details", "Close details");
    for (const privateValue of ["notes.txt", content, "Internal storage", "Documents", "Message Alpha"]) expect(JSON.stringify(metadata)).not.toContain(privateValue);
  } finally {
    await closeAll();
  }
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it.each(["Copy", "Move"] as const)('Navigates and cancels the %s destination (spec/app/files/destination.md, "Story: Choose a destination")', async (action) => {
  const parent = `parent-${action.toLowerCase()}-destination`;
  const operation = `cancel-${action.toLowerCase()}-destination`;
  try {
    const { world, review, alpha } = await openLauncherFiles(parent, { type: "screen_press", label: "Parent folder" });
    const { listed, notes } = await openDocumentsNotes(true);
    const listing = listed.element();
    const selected = notes.element();
    await page.getByRole("toolbar", { name: "Selection actions", exact: true }).getByRole("button", { name: action, exact: true }).click();

    const destination = page.getByRole("dialog", { name: `${action} to`, exact: true });
    await destination.getByRole("button", { name: "Open Old", exact: true }).click();
    await expect.element(destination.getByText(/Documents › Old$/u)).toBeVisible();
    await expect.element(destination.getByRole("button", { name: `${action} here`, exact: true })).toBeEnabled();
    const providerCalls = world.files.calls.length;
    const paths = world.files.stored.map(({ path }) => path);
    const portal = destination.element();
    const dock = await askInFilesDock(destination, world, review, "Press Parent folder", "Opening the parent folder.");
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: parent })]);
    await expect.element(destination.getByRole("button", { name: "Open Old", exact: true })).toBeVisible();
    expect(destination.element()).toBe(portal);
    const metadata = expectFilesButtonLayer(world, `${action} to`, "Parent folder", "Cancel");
    expect(JSON.stringify(metadata)).not.toMatch(/notes\.txt|Internal storage|Documents|Open Old|New folder|Copy here|Move here|Message Alpha/u);

    await until(alpha, assistant.runtime(alpha), Conversation, (state) => state.turn.reply === "Complete");
    world.ask.nextReplyChunks = ["Closing the destination picker."];
    world.ask.nextActions = () => {
      alsoPending(review, operation, { type: "screen_press", label: "Cancel" }, lastOwnerTurn(world).messageId);
      return [directProposal(operation)];
    };
    await dock.getByRole("textbox", { name: "Message Alpha", exact: true }).fill("Press Cancel");
    await dock.getByRole("button", { name: "Send", exact: true }).click();

    await deviceReceipts(alpha, review).toEqual([
      expect.objectContaining({ outcome: "applied", operationId: parent }),
      expect.objectContaining({ outcome: "applied", operationId: operation }),
    ]);
    await expect.element(destination).not.toBeInTheDocument();
    await expect.element(notes).toHaveAttribute("aria-pressed", "true");
    expect([portal.isConnected, listed.element() === listing, notes.element() === selected, world.files.calls.slice(providerCalls), world.files.stored.map(({ path }) => path)])
      .toEqual([false, true, true, ["storageList"], paths]);
  } finally {
    await closeAll();
  }
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Fills and cancels the New folder draft in a destination (spec/app/files/destination.md, "Story: Choose a destination")', async () => {
  const name = "Weekend plans";
  try {
    const { world, review, alpha } = await openLauncherFiles("fill-destination-folder", { type: "screen_fill", label: "Name", value: name });
    await openDocumentsNotes(true);
    await page.getByRole("toolbar", { name: "Selection actions", exact: true }).getByRole("button", { name: "Copy", exact: true }).click();
    const picker = page.getByRole("dialog", { name: "Copy to", exact: true });
    await picker.getByRole("button", { name: "Open Old", exact: true }).click();
    await expect.element(picker.getByRole("button", { name: "Copy here", exact: true })).toBeEnabled();
    const retainedPicker = picker.element();
    const providerCalls = world.files.calls.length;
    const paths = world.files.stored.map(({ path }) => path);
    await picker.getByRole("button", { name: "New folder", exact: true }).click();

    const draft = page.getByRole("dialog", { name: "New folder", exact: true });
    const { name: field, dock, composer, send } = folderDraftHandles(draft);
    await dock.getByRole("button", { name: "Open conversation" }).click();
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Filling the folder draft."];
    world.ask.nextActions = () => bindDirect(world, review);
    await composer.fill(`Fill Name with ${name}`);
    await send.click();
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-destination-folder" })]);
    await expect.element(field).toHaveValue(name);
    await expect.element(draft.getByRole("button", { name: "Create", exact: true })).toBeEnabled();

    await until(alpha, assistant.runtime(alpha), Conversation, (state) => state.turn.reply === "Complete");
    world.ask.nextReplyChunks = ["Closing the folder draft."];
    world.ask.nextActions = () => {
      alsoPending(review, "cancel-destination-folder", { type: "screen_press", label: "Cancel" }, lastOwnerTurn(world).messageId);
      return [directProposal("cancel-destination-folder")];
    };
    await composer.fill("Press Cancel");
    await send.click();
    await deviceReceipts(alpha, review).toEqual([
      expect.objectContaining({ outcome: "applied", operationId: "fill-destination-folder" }),
      expect.objectContaining({ outcome: "applied", operationId: "cancel-destination-folder" }),
    ]);
    await expect.element(draft).not.toBeInTheDocument();
    await expect.element(picker.getByText(/Documents › Old$/u)).toBeVisible();
    expect([picker.element() === retainedPicker, world.files.calls.slice(providerCalls), world.files.stored.map(({ path }) => path)]).toEqual([true, [], paths]);
    const metadata = world.ask.metadata.at(-1);
    expect(metadata).toMatchObject({ screen: { view: "files", layer: "New folder", controls: [
      expect.objectContaining({ label: "Name", role: "field" }), expect.objectContaining({ label: "Cancel", role: "button" }),
    ] } });
    expect(JSON.stringify(metadata)).not.toMatch(/Weekend plans|notes\.txt|Internal storage|Documents|Create|Message Alpha/u);
  } finally {
    await closeAll();
  }
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Closes Details and keeps the selected file (spec/app/files/index.md, "Story: Arrange and filter what I see")', async () => {
  try {
    const { world, review, alpha } = await openLauncherFiles("close-selected-file-details", { type: "screen_press", label: "Close details" });
    const { listed, notes } = await openDocumentsNotes(true);
    const initialCalls = world.files.calls.length;
    const listing = listed.element();
    const selected = notes.element();
    await page.getByRole("button", { name: "Details", exact: true }).click();

    const { details, portal } = await closeNotesDetailsFromDock(world, review, "Closing the selected file details.");

    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "close-selected-file-details" })]);
    await expect.element(details).not.toBeInTheDocument();
    await expect.element(notes).toHaveAttribute("aria-pressed", "true");
    expect([portal.isConnected, listed.element() === listing, notes.element() === selected, world.files.calls.slice(initialCalls)]).toEqual([false, true, true, []]);
    const metadata = expectFilesButtonLayer(world, "File details", "Close details");
    expect(JSON.stringify(metadata)).not.toMatch(/notes\.txt|Internal storage|Documents|Location|Message Alpha/u);
  } finally {
    await closeAll();
  }
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
// spec/app/files/index.md, "The owner opens the share sheet for a selection of one to a hundred files and no folder while none is open, shares from it, and Android says whether it could open it"
it.each(["Launcher", "standalone Files"] as const)('Closes Share and keeps the selected file in %s (spec/app/files/index.md, "Story: Change my files")', async (surface) => {
  const operationId = "close-files-share";
  const close = { type: "screen_press", label: "Close share" } as const;
  try {
    const launcher = surface === "Launcher" ? await openLauncherFiles(operationId, close) : undefined;
    const world: FilesScene = launcher?.world ?? { ...scene(), phone: true, image: true };
    if (!launcher) {
      await page.viewport(390, 844);
      await openOver(fakeWorld(world), only("view:Files", "notice"), { world, surface: { mode: "app", view: "Files" } });
    }
    const { listed, notes } = await openDocumentsNotes(true);
    const listing = listed.element();
    const selected = notes.element();
    const providerCalls = world.files.calls.length;
    const shareButton = page.getByRole("toolbar", { name: "Selection actions", exact: true }).getByRole("button", { name: "Share", exact: true });
    await shareButton.click();
    const sheet = page.getByRole("dialog", { name: "Share", exact: true });
    await expect.element(sheet.getByRole("button", { name: "Share to an app", exact: true })).toBeEnabled();
    const portal = sheet.element();
    const bridge = (window as Window & { alphaThinScreen?: ThinWebScreenBridge }).alphaThinScreen;
    let oldId: string | undefined;
    const privateDetails = /notes\.txt|Internal storage|Documents|Share to an app|Email|Copy|Message Alpha/u;
    if (launcher) {
      const { alpha, review } = launcher;
      await askInFilesDock(sheet, world, review, "Press Close share", "Returning to your selection.");
      await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId })]);
      expect(JSON.stringify(expectFilesButtonLayer(world, "Share", "Close share"))).not.toMatch(privateDetails);
    } else {
      const offer = bridge?.read()?.offer;
      expect(offer).toMatchObject({ layer: "files-share", controls: [
        { role: "button", label: "Close share", id: expect.any(String) as unknown },
      ] });
      expect(JSON.stringify(offer)).not.toMatch(privateDetails);
      oldId = offer?.controls[0]?.id;
      const result = bridge?.perform(oldId ?? "");
      await expect.poll(() => result === "pending" ? bridge?.status(oldId ?? "") : result).toBe("applied");
    }
    await expect.element(sheet).not.toBeInTheDocument();
    await expect.element(notes).toHaveAttribute("aria-pressed", "true");
    expect([portal.isConnected, listed.element() === listing, notes.element() === selected, world.files.calls.slice(providerCalls)])
      .toEqual([false, true, true, []]);
    if (oldId !== undefined) {
      await shareButton.click();
      await expect.element(sheet).toBeVisible();
      expect(bridge?.perform(oldId)).toBe("refused");
      await sheet.getByRole("button", { name: "Close share", exact: true }).click();
      await expect.element(sheet).not.toBeInTheDocument();
    }
  } finally {
    await closeAll();
  }
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Cancels a Trash item card from its Ask Alpha dock (spec/app/files/trash.md, "Story: See what is in the Trash")', async () => {
  const name = "Old budget.txt";
  try {
    const { world, review, alpha, item, trash, row } = await openLauncherTrashFixture("cancel-trash-item", "92", name);
    const listing = trash.element();
    const originalRow = row.element();
    const providerCalls = world.files.calls.length;
    await row.click();

    const details = page.getByRole("dialog", { name, exact: true });
    await expect.element(details.getByRole("button", { name: "Restore", exact: true })).toBeEnabled();
    await expect.element(details.getByRole("button", { name: "Delete now", exact: true })).toBeEnabled();
    const portal = details.element();
    await askInFilesDock(details, world, review, "Press Cancel", "Returning to Trash.");

    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "cancel-trash-item" })]);
    await expect.element(details).not.toBeInTheDocument();
    await expect.element(row).toBeVisible();
    expect([portal.isConnected, trash.element() === listing, row.element() === originalRow, world.files.trash, world.files.calls.slice(providerCalls)])
      .toEqual([false, true, true, [item], []]);
    const metadata = expectFilesButtonLayer(world, "Trash item", "Cancel");
    expect(JSON.stringify(metadata)).not.toMatch(/Old budget|Documents|Restore|Delete now|Message Alpha/u);
  } finally {
    await closeAll();
  }
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it.each(["Empty", "Delete"] as const)('Cancels the %s Trash confirmation in Launcher (spec/app/files/trash.md, "Story: Erase for good")', async (mode) => {
  const name = "Old disposal.txt";
  const operation = `cancel-trash-review-${mode.toLowerCase()}`;
  try {
    const { world, review, alpha, item, trash, row } = await openLauncherTrashFixture(operation, "93", name);
    const list = trash.element();
    const kept = row.element();
    const providerCalls = world.files.calls.length;
    if (mode === "Empty") await page.getByRole("button", { name: "Empty", exact: true }).click();
    else {
      await row.click();
      await page.getByRole("dialog", { name, exact: true }).getByRole("button", { name: "Delete now", exact: true }).click();
    }

    const title = mode === "Empty" ? "Empty Trash" : "Delete permanently";
    const confirmation = page.getByRole("dialog", { name: `${title}?`, exact: true });
    await expect.element(confirmation.getByRole("button", { name: mode, exact: true })).toBeEnabled();
    const portal = confirmation.element();
    await askInFilesDock(confirmation, world, review, "Press Cancel", "Closing the confirmation.");

    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: operation })]);
    await expect.element(confirmation).not.toBeInTheDocument();
    await expect.element(row).toBeVisible();
    expect([portal.isConnected, trash.element() === list, row.element() === kept, world.files.trash, world.files.calls.slice(providerCalls)])
      .toEqual([false, true, true, [item], []]);
    const metadata = expectFilesButtonLayer(world, title, "Cancel");
    expect(JSON.stringify(metadata)).not.toMatch(/Old disposal|Documents|1 item|"label":"(?:Empty|Delete)"|Message Alpha/u);
  } finally {
    await closeAll();
  }
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Fill a folder draft and review Create from its dialog (spec/app/files/index.md, "Story: Change my files")', async () => {
  try {
    const { world, review, alpha } = await openLauncherFiles("fill-folder-draft", { type: "screen_fill", label: "Name", value: "Weekend plans" });
    const stored = () => world.files.stored.map(({ volume, path }) => ({ volume, path }));
    const original = stored();
    await page.getByRole("button", { name: "Files tools", exact: true }).click();
    await page.getByRole("menuitem", { name: "New folder", exact: true }).click();
    const draft = page.getByRole("dialog", { name: "New folder", exact: true });
    const { name, dock, composer, send } = folderDraftHandles(draft);
    await dock.getByRole("button", { name: "Open conversation" }).click();
    await composer.fill("Fill Name with Weekend plans");
    await expect.element(name).toHaveValue("");

    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Filling the folder name."];
    world.ask.nextActions = () => bindDirect(world, review);
    await send.click();
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-folder-draft" }) as unknown]);
    await expect.element(name).toHaveValue("Weekend plans");
    expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { view: "files", layer: "New folder", controls: expect.arrayContaining([
      expect.objectContaining({ label: "Name", role: "field" }) as unknown,
    ]) as unknown } });
    expect(stored()).toEqual(original);

    await until(alpha, assistant.runtime(alpha), Conversation, (state) => state.turn.reply === "Complete");
    world.ask.nextReplyChunks = ["Review creating the folder on your phone."];
    world.ask.nextActions = () => {
      alsoPending(review, "review-create-folder", { type: "screen_press", label: "Create" }, lastOwnerTurn(world).messageId);
      return [directProposal("review-create-folder")];
    };
    await composer.fill("Press Create");
    await send.click();
    const approve = dock.getByRole("button", { name: "Approve", exact: true });
    await expect.element(approve).toBeVisible();
    expect(world.ask.metadata.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
      expect.objectContaining({ label: "Create", role: "button", consequence: "outward" }) as unknown,
    ]) as unknown);
    await dock.getByRole("button", { name: "Decline", exact: true }).click();
    await expect.element(approve).not.toBeInTheDocument();
    await expect.element(name).toHaveValue("Weekend plans");
    await draft.getByRole("button", { name: "Cancel", exact: true }).click();
    await expect.element(draft).not.toBeInTheDocument();
    expect(stored()).toEqual(original);
  } finally {
    await closeAll();
  }
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it.each(["Launcher", "standalone Files"] as const)('Reviews scan order in %s (spec/app/files/scan.md, "Story: Arrange the pages")', async (surface) => {
  await page.viewport(412, 915);
  const forward = "Move page 1 later";
  const reverse = "Move page 2 earlier";
  const launcher = surface === "Launcher" ? await openLauncherFiles("decline-moving-scan-page", { type: "screen_press", label: forward }) : undefined;
  const world = launcher?.world ?? { ...scene(), phone: true, image: true };
  const alpha = launcher?.alpha ?? (await openOver(fakeWorld(world), only("view:Files", "notice"), { world, surface: { mode: "app", view: "Files" } })).alpha;
  await page.viewport(412, 915);
  try {
    const tools = page.getByRole("button", { name: "Files tools", exact: true });
    await expect.element(tools).toBeVisible();
    if (launcher) {
      document.documentElement.style.setProperty("--alpha-native-inset-top", "58px");
      const main = document.querySelector("main");
      const header = document.querySelector("section[aria-label=Files] header");
      if (!main || !header) throw new Error("Files header did not mount");
      await expect.poll(() => Math.round(header.getBoundingClientRect().top - main.getBoundingClientRect().top)).toBe(58);
      const asLauncher = main.hasAttribute("data-alpha-launcher");
      main.toggleAttribute("data-alpha-launcher", !asLauncher);
      try {
        expect(Math.round(header.getBoundingClientRect().top - main.getBoundingClientRect().top)).toBe(58);
      } finally {
        main.toggleAttribute("data-alpha-launcher", asLauncher);
      }
      document.documentElement.style.removeProperty("--alpha-native-inset-top");
    }
    const openScanner = async () => {
      if (!launcher) {
        await tools.click({ timeout: 4_000 });
        await page.getByRole("menuitem", { name: "Scan document", exact: true }).click({ timeout: 4_000 });
        return;
      }
      const button = tools.element();
      if (!(button instanceof HTMLButtonElement)) throw new Error("Files tools is not a button");
      button.focus();
      await userEvent.keyboard("{ArrowDown}");
      const menu = page.getByRole("dialog", { name: "Files tools", exact: true });
      await menu.getByRole("menuitem", { name: "Scan document", exact: true }).click({ timeout: 4_000 });
    };
    await openScanner();
    const scanner = page.getByRole("dialog", { name: "Scan document", exact: true });
    await expect.element(scanner).toBeVisible();
    const mounted = scanner.element();
    const image = (number: number) => scanner.getByRole("img", { name: `Document page ${number}`, exact: true });
    const input = document.querySelector<HTMLInputElement>('input[aria-label="Add page"]');
    if (!input) throw new Error("The scanner has no image picker");
    for (const width of [40, 60]) {
      const blob = await scannedPage(width);
      chooseFile(input, new File([blob], `scan-${width}.png`, { type: blob.type }));
      await expect.element(image(width === 40 ? 1 : 2)).toBeVisible();
    }
    const first = image(1).element().getAttribute("src");
    const second = image(2).element().getAttribute("src");
    if (!first || !second || first === second) throw new Error("The scanner did not open two distinct pages");
    await later(alpha, 10_000);
    const stored = async () => {
      const draft = await Effect.runPromise(readDraft());
      return draft === undefined || draft === "damaged" ? undefined : { order: draft.pages.map(({ width }) => width), revision: draft.revision };
    };
    await expect.poll(stored).toMatchObject({ order: [40, 60] });
    const before = await stored();
    if (!before) throw new Error("The original order was not stored");
    const bridge = (window as Window & { alphaThinScreen?: ThinWebScreenBridge }).alphaThinScreen;
    const moveOffer = (label: string) => bridge?.read()?.offer?.controls.find((control) => control.label === label);
    const dock = scanner.getByRole("region", { name: "Ask Alpha", exact: true });
    const approve = dock.getByRole("button", { name: "Approve", exact: true });
    const reveal = async (label: string) => {
      const button = scanner.getByRole("button", { name: label, exact: true });
      button.element().scrollIntoView({ block: "center", behavior: "instant" });
      await expect.poll(() => seeScreen(document)?.controls.find(({ element }) => element === button.query())?.control)
        .toMatchObject({ label, role: "button", consequence: "destructive" });
    };
    const ask = async (label: string, operation: string) => {
      const review = await prepareFilesPress(dock, world, operation, label);
      await reveal(label);
      world.ask.metadata = [];
      world.ask.nextReplyChunks = ["Review this move."];
      world.ask.nextActions = () => bindDirect(world, review);
      await dock.getByRole("button", { name: "Send", exact: true }).click();
      await expect.poll(() => world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "files", layer: "Scan document", controls: expect.arrayContaining([
        expect.objectContaining({ label, consequence: "destructive" }),
      ]) as unknown } });
      expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/scan-(40|60)|blob:|Document page|Message Alpha/u);
      await expect.element(approve).toBeVisible();
      return review;
    };
    let stale: string | undefined;
    if (launcher) {
      const declined = await ask(forward, "decline-moving-scan-page");
      await dock.getByRole("button", { name: "Decline", exact: true }).click();
      await expect.poll(() => declined.proposal.state).toBe("rejected");
      await expect.element(approve).not.toBeInTheDocument();
      await until(alpha, assistant.runtime(alpha), Conversation, (state) => state.turn.reply === "Complete");
      await minimizeFilesChat(dock);
    } else {
      await reveal(forward);
      await expect.poll(() => moveOffer(forward)).toMatchObject({ id: expect.any(String) as unknown, consequence: "destructive" });
      const unreviewed = moveOffer(forward)?.id;
      if (unreviewed === undefined || bridge === undefined) throw new Error("Files did not offer the reviewed move");
      expect(bridge.perform(unreviewed)).toBe("refused");
      stale = moveOffer(forward)?.id;
      if (stale === undefined) throw new Error("Files did not keep the offered move");
    }
    expect(await stored()).toEqual(before);
    await scanner.getByRole("button", { name: forward, exact: true }).click();
    await expect.element(image(1)).toHaveAttribute("src", second);
    await expect.element(image(2)).toHaveAttribute("src", first);
    await expect.poll(stored).toEqual({ order: [60, 40], revision: before.revision + 1 });
    const operation = "restore-scan-page-order";
    if (launcher) {
      const review = await ask(reverse, operation);
      await approve.click();
      await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: operation })]);
      await minimizeFilesChat(dock);
    } else if (bridge && stale !== undefined) {
      expect(bridge.perform(stale, undefined, true)).toBe("refused");
      await reveal(reverse);
      await expect.poll(() => moveOffer(reverse)).toMatchObject({ id: expect.any(String) as unknown, consequence: "destructive" });
      const reviewed = moveOffer(reverse)?.id;
      if (reviewed === undefined) throw new Error("Files did not offer the inverse move");
      const result = bridge.perform(reviewed, undefined, true);
      await expect.poll(() => result === "pending" ? bridge.status(reviewed) : result).toBe("applied");
      expect(bridge.perform(reviewed, undefined, true)).toBe("refused");
    }
    await expect.element(image(1)).toHaveAttribute("src", first);
    await expect.element(image(2)).toHaveAttribute("src", second);
    expect(scanner.element()).toBe(mounted);
    await expect.poll(stored).toEqual({ order: [40, 60], revision: before.revision + 2 });
    const previousVisit = moveOffer(forward)?.id;
    await scanner.getByRole("button", { name: "Close document", exact: true }).click();
    await expect.element(scanner).not.toBeInTheDocument();
    await openScanner();
    await scanner.getByRole("button", { name: "Resume draft", exact: true }).click();
    const imageWidths = () => [1, 2].map((at) => {
      const page = image(at).query();
      return page instanceof HTMLImageElement ? page.naturalWidth : 0;
    });
    await expect.poll(imageWidths).toEqual([40, 60]);
    if (bridge && previousVisit !== undefined) expect(bridge.perform(previousVisit, undefined, true)).toBe("refused");
  } finally {
    document.documentElement.style.removeProperty("--alpha-native-inset-top");
    await closeAll();
    await new Promise<void>((resolve, reject) => {
      const removed = indexedDB.deleteDatabase("alpha-scan-pages");
      removed.onsuccess = () => resolve();
      removed.onerror = () => reject(new Error("Could not remove the test scan draft", { cause: removed.error }));
    });
  }
}, 45_000);

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/files/scan.md, "Story: Leave the scan and come back"; spec/app/files/scan.md, "Story: Keep the scan as I work"
it.each(["Launcher", "standalone Files", "standalone Files with a saved draft"] as const)('Scan and close from Files tools in %s (spec/app/files/scan.md, "Story: Leave the scan and come back")', async (surface) => {
  await page.viewport(390, 844);
  const standalone = surface !== "Launcher";
  const withSavedDraft = surface === "standalone Files with a saved draft";
  const prior = await Effect.runPromise(readDraft());
  if (prior === "damaged") throw new Error("The scanner fixture cannot read its initial draft");
  if (prior?.pages.length) expect((await changeDraft(prior.revision, undefined)).landed).toBe(true);
  const empty = await Effect.runPromise(readDraft());
  if (empty === "damaged") throw new Error("The scanner fixture cannot start empty");
  if (withSavedDraft) {
    const save = await changeDraft(empty?.revision ?? 0, [{ blob: await scannedPage(60), width: 60, height: 50,
      page: { image: 1, camera: false, text: 0, blank: false, edits: 0, links: 0 } }]);
    expect(save.landed).toBe(true);
  }
  const draftBefore = await Effect.runPromise(readDraft());
  const world = { ...scene(), phone: true, image: true };
  if (!standalone) holdHomeRole(world);
  world.camera.permission = "denied";
  const start = textReview(world.notes.owner, "open-files-scanner", { type: "screen_press", label: "Scan document" });
  world.telephony.textReview = start;
  const alpha = await openFilesSurface(world, standalone);
  try {
    const tools = page.getByRole("button", { name: "Files tools", exact: true });
    await expect.element(tools).toBeVisible();
    const originalTools = tools.element();
    const storage = [...world.files.stored];
    const since = world.files.calls.length;
    const bridge = (window as Window & { alphaThinScreen?: ThinWebScreenBridge }).alphaThinScreen;
    const offer = () => bridge?.read()?.offer;
    const press = async (label: string) => {
      const id = offer()?.controls.find((control) => control.label === label)?.id ?? "";
      expect(id).not.toBe("");
      const result = bridge?.perform(id);
      await expect.poll(() => result === "pending" ? bridge?.status(id) : result).toBe("applied");
      return id;
    };
    const metadata: unknown[] = [];
    const ask = async (scope: ReturnType<typeof page.getByRole>, proposal: typeof start, label: string) => {
      world.telephony.textReview = proposal;
      const dock = scope.getByRole("region", { name: "Ask Alpha", exact: true });
      await expect.element(dock).toBeVisible();
      const open = dock.getByRole("button", { name: "Open conversation", exact: true });
      if (open.query() !== null) await open.click();
      await dock.getByRole("textbox", { name: "Message Alpha", exact: true }).fill(`Press ${label}`);
      metadata.length = 0;
      world.ask.metadata = metadata;
      world.ask.nextReplyChunks = ["Ready."];
      world.ask.nextActions = () => bindDirect(world, proposal);
      await dock.getByRole("button", { name: "Send", exact: true }).click();
    };
    const openScanner = async () => {
      await press("Files tools");
      await expect.element(page.getByRole("menuitem", { name: "Scan document", exact: true })).toBeVisible();
      await expect.poll(offer).toMatchObject({ layer: "files-options", controls: expect.arrayContaining([
        expect.objectContaining({ label: "Scan document", role: "button" }),
      ]) as unknown });
      await press("Scan document");
    };
    if (standalone) {
      await openScanner();
    } else {
      await tools.click();
      await ask(page.getByRole("dialog", { name: "Files tools", exact: true }), start, "Scan document");
      await deviceReceipts(alpha, start).toEqual([expect.objectContaining({ outcome: "applied", operationId: "open-files-scanner" })]);
      expect(metadata.at(-1)).toMatchObject({ screen: { view: "files", layer: "Files tools", controls: expect.arrayContaining([
        expect.objectContaining({ label: "Scan document", role: "button" }),
      ]) as unknown } });
    }
    const scanner = page.getByRole("dialog", { name: "Scan document", exact: true });
    await expect.element(scanner).toBeVisible();
    await expect.element(scanner.getByText("No pages", { exact: true })).toBeVisible();
    await until(alpha, filesArea.runtime(alpha), Scan, (state) => state.keeping.loading.status === "Loaded");
    const resume = scanner.getByRole("button", { name: "Resume draft", exact: true });
    const cancelDiscard = async (expected: typeof draftBefore) => {
      const originalScanner = scanner.element();
      await scanner.getByText("Draft options", { exact: true }).click();
      const discard = scanner.getByRole("button", { name: "Delete draft", exact: true });
      const review = page.getByRole("dialog", { name: "Delete this draft?", exact: true });
      await discard.click();
      await expect.element(review).toBeVisible();
      const read = bridge?.read();
      expect(read?.offer?.layer).toBe("files-scan-discard-review");
      expect(read?.offer?.controls).toEqual([{ role: "button", label: "Cancel", id: expect.any(String) as unknown }]);
      expect(read?.reviewOffer).toBeUndefined();
      expect(JSON.stringify(read)).not.toMatch(/Delete draft|Resume draft|blob:|Document page/u);
      await review.getByRole("button", { name: "Cancel", exact: true }).click();
      await expect.element(review).not.toBeInTheDocument();
      await discard.click();
      await expect.element(review).toBeVisible();
      expect(bridge?.perform(read?.offer?.controls[0]?.id ?? "")).toBe("refused");
      await press("Cancel");
      await expect.element(review).not.toBeInTheDocument();
      expect(scanner.element()).toBe(originalScanner);
      expect(await Effect.runPromise(readDraft())).toEqual(expected);
    };
    if (withSavedDraft) {
      await expect.element(resume).toBeVisible();
      await cancelDiscard(draftBefore);
      await expect.element(resume).toBeVisible();
    }
    let pastClose: string | undefined;
    if (standalone) {
      expect(offer()).toMatchObject({ layer: "files-scan-document", controls: [
        { label: "Close document", role: "button", id: expect.any(String) as unknown },
      ] });
      pastClose = await press("Close document");
    } else {
      const close = textReview(world.notes.owner, "close-files-scanner", { type: "screen_press", label: "Close document" });
      await ask(scanner, close, "Close document");
      await deviceReceipts(alpha, close).toEqual([expect.objectContaining({ outcome: "applied", operationId: "close-files-scanner" })]);
      expect(metadata.at(-1)).toMatchObject({ screen: { view: "files", layer: "Scan document", controls: [
        expect.objectContaining({ label: "Close document", role: "button" }),
      ] } });
      expect(JSON.stringify(metadata.at(-1))).not.toMatch(/No pages|Capture page|Add image|Save PDF|Message Alpha/u);
    }
    await expect.element(scanner).not.toBeInTheDocument();
    await expect.element(tools).toBeVisible();
    expect(tools.element()).toBe(originalTools);
    if (pastClose !== undefined) {
      await tools.click();
      await page.getByRole("menuitem", { name: "Scan document", exact: true }).click();
      await expect.element(scanner).toBeVisible();
      expect(bridge?.perform(pastClose)).toBe("refused");
      await scanner.getByRole("button", { name: "Close document", exact: true }).click();
    }
    expect(await Effect.runPromise(readDraft())).toEqual(draftBefore);
    if (withSavedDraft) {
      if (!draftBefore || draftBefore === "damaged") throw new Error("Expected the saved page");
      await expect.element(scanner).not.toBeInTheDocument();
      await openScanner();
      await resume.click();
      await until(alpha, filesArea.runtime(alpha), Scan, (current) => current.pages.length === 1 && current.keeping.draft.sync === "Kept");
      const resumed = { ...draftBefore, revision: draftBefore.revision + 1 };
      expect(await Effect.runPromise(readDraft())).toEqual(resumed);
      const image = scanner.getByRole("img", { name: "Document page 1", exact: true });
      await expect.element(image).toBeVisible();
      const source = image.element().getAttribute("src");
      if (!source) throw new Error("The saved page did not load");
      await cancelDiscard(resumed);
      await expect.element(image).toHaveAttribute("src", source);
      await scanner.getByRole("button", { name: "Close document", exact: true }).click();
      expect(await Effect.runPromise(readDraft())).toEqual(resumed);
    }
    expect([world.files.stored, world.camera.photos, world.camera.preview]).toEqual([storage, [], undefined]);
    expect(world.files.calls.slice(since)).not.toEqual(expect.arrayContaining([expect.stringMatching(/picker|write|capture|openExternal/i)]));
  } finally {
    await closeAll();
    const held = await Effect.runPromise(readDraft());
    if (held !== "damaged" && (withSavedDraft || prior?.pages.length)) {
      await changeDraft(held?.revision ?? 0, prior?.pages.length ? prior.pages : undefined);
    }
  }
}, 75_000);

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/files/correction.md, "Story: Correct a page's edges"; spec/app/files/scanText.md, "Story: Use the text on my pages"; spec/app/files/scan.md, "Story: Read and correct the text on a page"
it.each(["Launcher", "standalone Files"] as const)('Review a searchable PDF in %s (spec/app/files/scan.md, "Story: Make the PDF, and keep the photo")', async (surface) => {
  await page.viewport(390, 844);
  const standalone = surface === "standalone Files";
  const privateLink = "https://scan-review.invalid/private-doc";
  const retained = `Private recognized scan text ${privateLink}`;
  const changed = "Private pending scan line";
  const correction = standalone ? "Updated\tline" : "Updated line";
  const prior = await Effect.runPromise(readDraft());
  if (prior === "damaged") throw new Error("The scanner fixture cannot read its initial draft");
  const saved = await changeDraft(prior?.revision ?? 0, [{ blob: await scannedPage(60), width: 60, height: 50,
    page: { image: 1, camera: false, text: 1, blank: false, edits: 0, links: 1 },
    words: { text: retained, links: [privateLink], lines: [{ text: retained, x: 0.1, y: 0.1, width: 0.8, height: 0.15 }] },
  }]);
  expect(saved.landed).toBe(true);
  const world = { ...scene(), phone: true, image: true };
  if (!standalone) holdHomeRole(world);
  world.files.scanSaves = "confirmed";
  const openEdges = textReview(world.notes.owner, "correct-scanned-page", { type: "screen_press", label: "Correct page 1" });
  world.telephony.textReview = openEdges;
  const alpha = await openFilesSurface(world, standalone);
  try {
    const files = page.getByRole("button", { name: "Files tools", exact: true });
    await files.click();
    await page.getByRole("menuitem", { name: "Scan document", exact: true }).click();
    const scanner = page.getByRole("dialog", { name: "Scan document", exact: true });
    await expect.element(scanner).toBeVisible();
    const keptScanner = scanner.element();
    await scanner.getByRole("button", { name: "Resume draft", exact: true }).click();
    await expect.element(scanner.getByRole("img", { name: "Document page 1", exact: true })).toBeVisible();
    await until(alpha, filesArea.runtime(alpha), Scan, (current) => current.pages.length === 1 && current.keeping.draft.sync === "Kept");
    const draftBefore = await Effect.runPromise(readDraft());
    if (!draftBefore || draftBefore === "damaged") throw new Error("Resume did not keep the scan draft");
    const keptPage = scanner.getByRole("img", { name: "Document page 1", exact: true }).element();
    const imageSource = keptPage.getAttribute("src");
    if (imageSource === null) throw new Error("The retained document page has no image source");
    const storageBefore = [...world.files.stored];
    const openReview = () => scanner.getByRole("button", { name: "Searchable PDF", exact: true }).click();
    await expect.element(scanner.getByRole("button", { name: "Searchable PDF", exact: true })).toBeEnabled();
    const bridge = (window as Window & { alphaThinScreen?: ThinWebScreenBridge }).alphaThinScreen;
    const ask = async (scope: typeof scanner, words: string, proposed: typeof openEdges, reveal?: () => void) => {
      world.telephony.textReview = proposed;
      const dock = scope.getByRole("region", { name: "Ask Alpha", exact: true });
      await expect.element(dock).toBeVisible();
      const open = dock.getByRole("button", { name: "Open conversation" });
      if (open.query() !== null) await open.click();
      reveal?.();
      await dock.getByRole("textbox", { name: "Message Alpha", exact: true }).fill(words);
      world.ask.metadata = [];
      world.ask.nextReplyChunks = ["Working on the scan."];
      world.ask.nextActions = () => bindDirect(world, proposed);
      await dock.getByRole("button", { name: "Send", exact: true }).click();
    };
    const crop = scanner.getByRole("button", { name: "Correct page 1", exact: true });
    const edges = page.getByRole("dialog", { name: "Correct page edges", exact: true });
    const showCrop = () => crop.element().scrollIntoView({ block: "nearest" });
    const nativeOffer = () => bridge?.read()?.offer;
    const nativePress = async (label: string) => {
      const id = nativeOffer()?.controls.find((control) => control.label === label)?.id ?? "";
      expect(id).not.toBe("");
      const result = bridge?.perform(id);
      await expect.poll(() => result === "pending" ? bridge?.status(id) : result).toBe("applied");
    };
    await expect.element(crop).toBeVisible();
    if (standalone) {
      showCrop();
      await nativePress("Correct page 1");
    } else {
      await ask(scanner, "Press Correct page 1", openEdges, showCrop);
      await deviceReceipts(alpha, openEdges).toEqual([expect.objectContaining({ outcome: "applied", operationId: "correct-scanned-page" })]);
      expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "files", layer: "Scan document", controls: expect.arrayContaining([
        expect.objectContaining({ label: "Correct page 1", role: "button" }),
      ]) as unknown } });
      expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/Document page|Private|Retake|Replace|Remove page/u);
    }
    await expect.element(edges).toBeVisible();
    const cropPreview = edges.getByRole("img", { name: "Page to correct", exact: true });
    await expect.element(cropPreview).toHaveAttribute("src", imageSource);
    if (standalone) {
      const initial = nativeOffer();
      expect(initial).toMatchObject({ layer: "files-scan-correction", controls: [
        { role: "button", label: "Rotate 0°", id: expect.any(String) as unknown },
        { role: "button", label: "Cancel correction", id: expect.any(String) as unknown },
      ] });
      await edges.getByRole("button", { name: "Rotate 0°", exact: true }).click();
      await expect.element(edges.getByRole("button", { name: "Rotate 90°", exact: true })).toBeVisible();
      expect(bridge?.perform(initial?.controls[1]?.id ?? "")).toBe("refused");
      await nativePress("Rotate 90°");
      await expect.poll(() => cropPreview.element().parentElement?.style.transform).toBe("rotate(180deg)");
    } else {
      const rotateEdge = textReview(world.notes.owner, "rotate-scanned-page", { type: "screen_press", label: "Rotate 0°" });
      await ask(edges, "Press Rotate 0°", rotateEdge);
      await deviceReceipts(alpha, rotateEdge).toEqual([expect.objectContaining({ outcome: "applied", operationId: "rotate-scanned-page" })]);
      await expect.poll(() => cropPreview.element().parentElement?.style.transform).toBe("rotate(90deg)");
    }
    const adjust = edges.getByRole("button", { name: "Apply", exact: true });
    await expect.element(adjust).toBeEnabled();
    const corner = edges.getByRole("button", { name: "Top left corner", exact: true }).element();
    const opposite = edges.getByRole("button", { name: "Bottom right corner", exact: true }).element().getBoundingClientRect();
    const at = { bubbles: true, pointerId: 9, clientX: opposite.left + opposite.width / 2, clientY: opposite.top + opposite.height / 2 };
    corner.dispatchEvent(new PointerEvent("pointerdown", at));
    await expect.element(adjust).toBeDisabled();
    corner.dispatchEvent(new PointerEvent("pointerup", at));
    const invalid = edges.getByText("Invalid crop area", { exact: true });
    await expect.element(invalid).toBeVisible();
    const keptEdges = edges.element();
    const next = Number(keptEdges.getAttribute("data-alpha-scan-outline")) + 1;
    if (standalone) {
      const previous = nativeOffer()?.controls.find(({ label }) => label === "Try again")?.id;
      await nativePress("Try again");
      expect(bridge?.perform(previous ?? "")).toBe("refused");
    } else {
      const retryEdges = textReview(world.notes.owner, "retry-page-correction", { type: "screen_press", label: "Try again" });
      await ask(edges, "Press Try again", retryEdges);
      await deviceReceipts(alpha, retryEdges).toEqual([expect.objectContaining({ outcome: "applied", operationId: "retry-page-correction" })]);
    }
    expect(edges.element()).toBe(keptEdges);
    await expect.element(edges).toHaveAttribute("data-alpha-scan-outline", String(next));
    await expect.element(invalid).toBeVisible();
    if (standalone) {
      await nativePress("Cancel correction");
    } else {
      const cancelEdges = textReview(world.notes.owner, "cancel-page-correction", { type: "screen_press", label: "Cancel correction" });
      await ask(edges, "Press Cancel correction", cancelEdges);
      await deviceReceipts(alpha, cancelEdges).toEqual([expect.objectContaining({ outcome: "applied", operationId: "cancel-page-correction" })]);
      expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "files", layer: "Correct page edges", controls: [
        expect.objectContaining({ label: "Rotate 90°", role: "button" }),
        expect.objectContaining({ label: "Try again", role: "button" }),
        expect.objectContaining({ label: "Cancel correction", role: "button" }),
      ] } });
      expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/Page to correct|corner|Apply|blob:|Invalid crop area/u);
    }
    await expect.element(edges).not.toBeInTheDocument();
    expect(scanner.element()).toBe(keptScanner);
    expect(scanner.getByRole("img", { name: "Document page 1", exact: true }).element()).toBe(keptPage);
    expect(await Effect.runPromise(readDraft())).toEqual(draftBefore);
    const links = page.getByRole("dialog", { name: "Scanned links", exact: true });
    const reviewLinks = scanner.getByRole("button", { name: "Review links on page 1", exact: true });
    const showLinks = () => reviewLinks.element().scrollIntoView({ block: "nearest" });
    if (standalone) {
      showLinks();
      await nativePress("Review links on page 1");
    } else {
      const openLinks = textReview(world.notes.owner, "open-scanned-links", { type: "screen_press", label: "Review links on page 1" });
      await ask(scanner, "Press Review links on page 1", openLinks, showLinks);
      await deviceReceipts(alpha, openLinks).toEqual([expect.objectContaining({ outcome: "applied", operationId: "open-scanned-links" })]);
    }
    await expect.element(links.getByRole("button", { name: privateLink, exact: true })).toBeVisible();
    if (standalone) {
      const observed = nativeOffer();
      expect(observed).toMatchObject({ layer: "files-scan-links", controls: [{ role: "button", label: "Close links", id: expect.any(String) as unknown }] });
      expect(JSON.stringify(observed)).not.toContain(privateLink);
      const previous = observed?.controls[0]?.id;
      await nativePress("Close links");
      await reviewLinks.click();
      await expect.element(links).toBeVisible();
      expect(bridge?.perform(previous ?? "")).toBe("refused");
      await nativePress("Close links");
    } else {
      const closeLinks = textReview(world.notes.owner, "close-scanned-links", { type: "screen_press", label: "Close links" });
      await ask(links, "Press Close links", closeLinks);
      await deviceReceipts(alpha, closeLinks).toEqual([expect.objectContaining({ outcome: "applied", operationId: "close-scanned-links" })]);
      const metadata = world.ask.metadata?.at(-1);
      expect(metadata).toMatchObject({ screen: { view: "files", layer: "Scanned links", controls: [
        expect.objectContaining({ role: "button", label: "Close links" }),
      ] } });
      expect(JSON.stringify(metadata)).not.toContain(privateLink);
    }
    await expect.element(links).not.toBeInTheDocument();
    expect(scanner.element()).toBe(keptScanner);
    expect(scanner.getByRole("img", { name: "Document page 1", exact: true }).element()).toBe(keptPage);
    if (standalone) {
      showCrop();
      expect(nativeOffer()?.controls.map(({ label }) => label).filter((label) => label !== "Review links on page 1")).toEqual(["Correct page 1", "Searchable PDF"]);
      await nativePress("Searchable PDF");
    } else {
      const start = textReview(world.notes.owner, "open-searchable-pdf", { type: "screen_press", label: "Searchable PDF" });
      await ask(scanner, "Press Searchable PDF", start);
      await deviceReceipts(alpha, start).toEqual([expect.objectContaining({ outcome: "applied", operationId: "open-searchable-pdf" })]);
      expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "files", layer: "Scan document", controls: expect.arrayContaining([
        expect.objectContaining({ label: "Searchable PDF", role: "button" }),
      ]) as unknown } });
      expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/Private|Save PDF|Resume draft|Document page/u);
    }
    const dialog = page.getByRole("dialog", { name: "Review text", exact: true });
    const text = dialog.getByRole("textbox", { name: "Page 1 line 1", exact: true });
    await expect.element(text).toHaveValue(retained);
    await expect.element(dialog.getByRole("button", { name: /reviewed searchable PDF/u })).toBeEnabled();
    text.element().scrollIntoView({ block: "nearest" });
    const shown = dialog.element();
    if (standalone) {
      const offer = () => bridge?.read()?.offer;
      const initial = offer();
      expect(initial).toMatchObject({ layer: "files-scan-searchable-review", controls: [
        { role: "button", label: "Cancel searchable PDF", id: expect.any(String) as unknown },
        { role: "field", label: "Page 1 line 1", id: expect.any(String) as unknown },
      ] });
      await text.fill(changed);
      expect(bridge?.perform(initial?.controls[1]?.id ?? "", correction)).toBe("refused");
      await expect.element(text).toHaveValue(changed);
      const lineId = () => offer()?.controls.find(({ label }) => label === "Page 1 line 1")?.id ?? "";
      expect(bridge?.perform(lineId(), "paragraph\nnot one line")).toBe("refused");
      const fillId = lineId();
      expect(fillId).not.toBe("");
      const filled = bridge?.perform(fillId, correction);
      await expect.poll(() => filled === "pending" ? bridge?.status(fillId) : filled).toBe("applied");
      await expect.element(text).toHaveValue(correction);
      const live = offer();
      expect(JSON.stringify(live)).not.toMatch(/Private|Updated|Keep reviewed text|Save reviewed/u);
      const id = live?.controls[0]?.id ?? "";
      expect(id).not.toBe("");
      const started = bridge?.perform(id);
      await expect.poll(() => started === "pending" ? bridge?.status(id) : started).toBe("applied");
      showCrop();
      expect(offer()?.controls.map(({ label }) => label).filter((label) => label !== "Review links on page 1")).toEqual(["Correct page 1", "Searchable PDF"]);
    } else {
      const edit = textReview(world.notes.owner, "fill-searchable-pdf-line", { type: "screen_fill", label: "Page 1 line 1", value: correction });
      await ask(dialog, "Fill Page 1 line 1 with Updated line", edit);
      await deviceReceipts(alpha, edit).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-searchable-pdf-line" })]);
      await expect.element(text).toHaveValue(correction);
      expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "files", layer: "Review text", controls: [
        expect.objectContaining({ label: "Cancel searchable PDF", role: "button" }),
        expect.objectContaining({ label: "Page 1 line 1", role: "field" }),
      ] } });
      expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toMatch(/Private|Keep reviewed text|Save reviewed/u);
      const review = textReview(world.notes.owner, "cancel-searchable-pdf", { type: "screen_press", label: "Cancel searchable PDF" });
      await ask(dialog, "Press Cancel searchable PDF", review);
      await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "cancel-searchable-pdf" })]);
      const metadata = world.ask.metadata?.at(-1);
      expect(metadata).toMatchObject({ screen: { view: "files", layer: "Review text", controls: [
        expect.objectContaining({ label: "Cancel searchable PDF", role: "button" }),
        expect.objectContaining({ label: "Page 1 line 1", role: "field" }),
      ] } });
      expect(JSON.stringify(metadata)).not.toMatch(/Private|Updated|Keep reviewed text|Save reviewed|Message Alpha/u);
    }
    await expect.element(dialog).not.toBeInTheDocument();
    await expect.element(scanner).toBeVisible();
    expect([shown.isConnected, scanner.element() === keptScanner,
      scanner.getByRole("img", { name: "Document page 1", exact: true }).element() === keptPage, world.files.stored])
      .toEqual([false, true, true, storageBefore]);
    await openReview();
    await expect.element(text).toHaveValue(retained);
    await dialog.getByRole("button", { name: "Cancel searchable PDF", exact: true }).click();
    await expect.element(dialog).not.toBeInTheDocument();
    expect(await Effect.runPromise(readDraft())).toMatchObject({ revision: draftBefore.revision, pages: [{ words: { text: retained } }] });
    const input = scanner.getByLabelText("Add page", { exact: true }).element();
    if (!(input instanceof HTMLInputElement)) throw new Error("The scanner has no page picker input");
    chooseFile(input, new File([await scannedPage(75)], "additional-scan.png", { type: "image/png" }));
    const otherPage = scanner.getByRole("img", { name: "Document page 2", exact: true });
    await expect.element(otherPage).toBeVisible();
    const otherRow = otherPage.element().closest("li");
    expect(otherRow?.getAttribute("data-alpha-scan-reading")).toBeNull();
    const read = "Read text on page 2";
    const readButton = scanner.getByRole("button", { name: read, exact: true });
    const showRead = () => readButton.element().scrollIntoView({ block: "nearest" });
    if (standalone) {
      showRead();
      const previous = nativeOffer()?.controls.find(({ label }) => label === read)?.id;
      await nativePress(read);
      expect(bridge?.perform(previous ?? "")).toBe("refused");
    } else {
      const recognizePage = textReview(world.notes.owner, "read-exact-scan-page", { type: "screen_press", label: "Read text on page 2" });
      await ask(scanner, `Press ${read}`, recognizePage, showRead);
      await deviceReceipts(alpha, recognizePage).toEqual([expect.objectContaining({ outcome: "applied", operationId: "read-exact-scan-page" })]);
      const metadata = world.ask.metadata?.at(-1);
      expect(metadata).toMatchObject({ screen: { view: "files", layer: "Scan document", controls: expect.arrayContaining([
        expect.objectContaining({ role: "button", label: read }),
      ]) as unknown } });
      expect(JSON.stringify(metadata)).not.toMatch(/Document page|Private|blob:/u);
    }
    expect(otherPage.element().closest("li")).toBe(otherRow);
    expect(otherRow?.getAttribute("data-alpha-scan-reading")).toMatch(/^[1-9][0-9]*$/u);
    expect(keptPage.closest("li")?.hasAttribute("data-alpha-scan-reading")).toBe(false);
  } finally {
    await closeAll();
    const held = await Effect.runPromise(readDraft());
    if (held !== "damaged") await changeDraft(held?.revision ?? 0, prior?.pages);
  }
}, 75_000);

// spec/app/files/scanDraft.md, "Story: Keep the scan as I work"
it("deletes scan drafts without conflicting on the next edit and clears damaged drafts", async () => {
  const pixel = new Uint8Array([
    137, 80, 78, 71, 13, 10, 26, 10, 0, 0, 0, 13, 73, 72, 68, 82, 0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 31, 21, 196,
    137, 0, 0, 0, 13, 73, 68, 65, 84, 120, 156, 99, 248, 255, 255, 63, 0, 5, 254, 2, 254, 167, 53, 129, 132, 0, 0, 0,
    0, 73, 69, 78, 68, 174, 66, 96, 130,
  ]);
  const samplePage: StoredPage = {
    blob: new Blob([pixel], { type: "image/png" }),
    width: 1,
    height: 1,
    page: { image: 1, camera: false, text: 0, blank: false, edits: 0, links: 0 },
  };
  await new Promise<void>((resolve, reject) => {
    const req = indexedDB.deleteDatabase("alpha-scan-pages");
    req.onsuccess = () => resolve();
    req.onerror = () => reject(new Error(String(req.error ?? "deleteDatabase failed")));
  });

  const saved = await changeDraft(0, [samplePage]);
  expect(saved).toEqual({ landed: true, revision: 1 });

  const cleared = await changeDraft(1, undefined);
  expect(cleared).toEqual({ landed: true, revision: 1 });

  const nextSave = await changeDraft(1, [samplePage]);
  expect(nextSave).toEqual({ landed: true, revision: 2 });

  const db = await new Promise<IDBDatabase>((resolve, reject) => {
    const opened = indexedDB.open("alpha-scan-pages", 1);
    opened.onsuccess = () => resolve(opened.result);
    opened.onerror = () => reject(new Error(String(opened.error ?? "open failed")));
  });
  await new Promise<void>((resolve, reject) => {
    const tx = db.transaction("scan", "readwrite");
    tx.objectStore("scan").put({ revision: "corrupt", pages: "bad" }, "current");
    tx.oncomplete = () => resolve();
    tx.onabort = () => reject(new Error(String(tx.error ?? "put aborted")));
  });
  db.close();

  expect(await Effect.runPromise(readDraft())).toBe("damaged");
  await expect(changeDraft(0, undefined)).resolves.toEqual({ landed: true, revision: 0 });
  const afterDiscard = await Effect.runPromise(readDraft());
  expect(afterDiscard).not.toBe("damaged");
});
