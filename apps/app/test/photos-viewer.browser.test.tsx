import { NOT_DISPATCHED } from "@elizaos/agent";
import { Effect } from "effect";
import { afterEach, expect, it, onTestFinished, vi } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Library } from "../gen/app__photos.effect.vibe";
import { Machine as Viewer, parseState as parseViewerState } from "../gen/app__photos__viewer.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { photoAction as agentAsks } from "../src/photos/agent.vibe";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import { screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import type { SuiteWebScreenBridge } from "../src/assistant/suite-web-screen.ts";
import { Catalog } from "../src/photos/catalog.vibe";
import photosArea from "../src/photos/index.tsx";
import { renderBrowserPhoto } from "../src/platform/index.vibe";
import { button, closeAll, coverLifted, later, only, open, openOver, press, seen, until } from "./alpha.tsx";
import { type Faked, plugIn } from "./fakes/phone.ts";
import { alphaPhotos } from "./fakes/photos.ts";
import { scene } from "./fakes/scene.ts";
import { textReview } from "./fakes/text-review.ts";
import { fakeWorld } from "./fakes/world.vibe";
import { bindDirect, deviceReceipts, proposeDirect, setAskFirst } from "./review-support.tsx";
import "../src/main.css";

afterEach(closeAll);

/** Where `element` is drawn, to the pixel. */
const box = (element: Element | null | undefined) => {
  const { top, left, width, height } = element?.getBoundingClientRect() ?? new DOMRect();
  return { top: Math.round(top), left: Math.round(left), width: Math.round(width), height: Math.round(height) };
};

/** What of `element` can be seen: its box cut to each ancestor that clips what overflows it. */
function seenOf(element: Element | null | undefined) {
  let { top, left, right, bottom } = element?.getBoundingClientRect() ?? new DOMRect();
  for (let node = element?.parentElement; node; node = node.parentElement) {
    const style = getComputedStyle(node);
    if (style.overflowX === "visible" && style.overflowY === "visible") continue;
    const clip = node.getBoundingClientRect();
    [top, left, right, bottom] = [Math.max(top, clip.top), Math.max(left, clip.left), Math.min(right, clip.right), Math.min(bottom, clip.bottom)];
  }
  return { top: Math.round(top), left: Math.round(left), width: Math.round(right - left), height: Math.round(bottom - top) };
}

const viewer = () => document.querySelector("[data-alpha-subview=photos-viewer]");

function clipIn(world: ReturnType<typeof scene>, clip: string) {
  const poster = world.photos.rows[0]?.image ?? "";
  world.photos.rows[0] = {
    id: "m:external_primary:v:9",
    name: "Clip.mp4",
    kind: "video",
    owned: true,
    path: clip,
    image: poster,
    width: 1280,
    height: 720,
    size: 10_000,
    duration: 5,
    date: 1795400500000,
    revision: "rev-video-9",
  };
}

/** Alpha at 412 by 915 with Photos open on `name`, from the launcher or as an app of its own, with a video in the place of the first photo. */
async function viewing(name: string, launcher: boolean, world = { ...scene(), phone: true }, clip = "https://localhost/_alpha_video_/clip.mp4") {
  await page.viewport(412, 915);
  if (launcher) world.settings.roles = world.settings.roles.map((r) => ({ ...r, held: r.role === "home" ? true : r.held }));
  clipIn(world, clip);
  const { alpha } = launcher
    ? await open(world, world.image ? only("home", "view:Photos", "notice", "assistant") : only("home", "view:Photos", "notice"))
    : await openOver(fakeWorld(world), only("view:Photos", "notice"), { world, surface: { mode: "app", view: "Photos" } });
  const runtime = photosArea.runtime(alpha);
  if (launcher) {
    await coverLifted(alpha);
    await expect.poll(() => button("Photos")).toBeDefined();
    await press("Photos");
  }
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded");
  await expect.poll(() => button("Allow access")).toBeDefined();
  await press("Allow access");
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.access.grant === "Granted");
  await expect.poll(() => button(name)).toBeDefined();
  await press(name);
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded");
  await expect.poll(() => box(viewer()?.querySelector("img[alt], video")).width).toBe(412);
  await Promise.all(document.getAnimations().map((animation) => animation.finished));
  return { alpha, runtime };
}

const backAndTitle = () => [box(button("Back from photo")), box(viewer()?.querySelector("header h1")).left];

// spec/app/camera/index.md, "The last capture opens in Photos"
it.each(["photo", "video"] as const)('Displays a borrowed Camera %s without library access (spec/app/photos/viewer.md, "Back from a Camera capture returns to Camera")', async (kind) => {
  await page.viewport(412, 915);
  const world = { ...scene(), phone: true };
  const initialRows = structuredClone(world.photos.rows);
  if (kind === "photo") {
    const fractionalViewport = document.createElement("style");
    fractionalViewport.textContent = "[data-alpha-photo-frame] img { width: calc(100vw + 0.25px) !important; max-width: none; }";
    document.head.append(fractionalViewport);
    onTestFinished(() => fractionalViewport.remove());
  }
  const still = document.createElement("canvas");
  still.width = 96;
  still.height = 48;
  const paint = still.getContext("2d");
  if (!paint) throw new Error("The Camera fixture has no drawing context");
  paint.fillRect(0, 0, 48, 48);
  const source = kind === "photo" ? still.toDataURL("image/jpeg") : new URL("./fakes/img/clip.webm", import.meta.url).href;
  const drawnSource = () => {
    const media = viewer()?.querySelector(kind === "photo" ? "[data-alpha-photo-frame] img" : "video");
    if (kind === "photo" && media instanceof HTMLImageElement && media.naturalWidth > 0) return media.currentSrc;
    if (kind === "video" && media instanceof HTMLVideoElement && media.readyState >= media.HAVE_CURRENT_DATA && media.videoWidth > 0) {
      return media.currentSrc;
    }
    return undefined;
  };
  const claim = crypto.randomUUID();
  const wrong = crypto.randomUUID();
  const held = Promise.withResolvers<void>();
  const returning = Promise.withResolvers<void>();
  let released = false;
  let sourceAtReceipt: string | undefined;
  const read = vi.fn(async ({ claimId }: { readonly claimId: string }) => {
    if (claimId !== claim || released) throw new Error("Capture unavailable");
    await held.promise;
    return { kind, source, width: 96, height: 48, duration: kind === "photo" ? 0 : 5 };
  });
  const release = vi.fn(async ({ claimId, returnNonce }: { readonly claimId: string; readonly returnNonce?: string }) => {
    if (claimId !== claim || released) return { released: false };
    if (returnNonce !== undefined) await returning.promise;
    released = true;
    return { released: true };
  });
  const reply = vi.fn((receipt: { readonly switched: boolean }) => {
    if (receipt.switched) sourceAtReceipt = drawnSource();
    return { delivered: true };
  });
  const uri = "alpha://photos/camera-capture";
  const intent = (claimId: string, nonce = claimId) => ({
    action: "ai.alphacompute.action.AGENT_OPEN", appId: "photos", view: "Photos", uri, claimId, nonce, ticket: 0, payload: null,
  });
  const host: Window & { __alphaPendingAppIntent?: unknown; alphaSuiteScreen?: SuiteWebScreenBridge } = window;
  host.__alphaPendingAppIntent = intent(wrong, claim);
  onTestFinished(() => { delete host.__alphaPendingAppIntent; });
  const handoff = (claimId: string) => window.dispatchEvent(new CustomEvent("alpha-intent", { detail: intent(claimId) }));
  const refused = (claimId: string) => ({
    claimId, switched: false, errorCode: "CameraCaptureUnavailable", result: JSON.stringify({ view: "Photos", uri }),
  });
  const photos = alphaPhotos(world.photos);
  const nativePlugins = {
    AlphaPhotos: (emit, unplug) => ({ ...photos(emit, unplug), readCameraCapture: read, releaseCameraCapture: release }),
    AlphaContext: () => ({ publish: () => ({ published: true }), clear: () => ({ cleared: true }), replyAction: reply }),
  } satisfies Readonly<Record<string, Faked>>;
  onTestFinished(plugIn(nativePlugins));
  const { alpha } = await openOver(fakeWorld(world, { nativePlugins }), only("view:Photos", "notice"), { world, surface: { mode: "app", view: "Photos" } });
  const access = page.getByRole("button", { name: "Allow access", exact: true });
  await expect.element(access).toBeVisible();
  await expect.poll(() => reply.mock.calls.flat()).toEqual([refused(wrong)]);
  expect(read).not.toHaveBeenCalled();
  expect(host.__alphaPendingAppIntent).toBeUndefined();
  handoff(wrong);
  await expect.poll(() => reply.mock.calls.flat()).toEqual([refused(wrong), refused(wrong)]);
  expect(read.mock.calls.flat()).toEqual([{ claimId: wrong }]);
  expect(viewer()).toBeNull();

  try {
    handoff(claim);
    await expect.poll(() => read.mock.calls.flat()).toEqual([{ claimId: wrong }, { claimId: claim }]);
    expect(reply).toHaveBeenCalledTimes(2);
    expect(viewer()).toBeNull();
  } finally {
    held.resolve();
  }
  await expect.poll(drawnSource).toBe(source);
  if (kind === "photo") {
    expect(viewer()?.querySelector("[data-alpha-photo-frame] img")?.getBoundingClientRect().right).toBeGreaterThan(innerWidth);
  }
  await Promise.all(document.getAnimations().map((animation) => animation.finished));
  await later(alpha, 1_000);
  await expect.poll(() => reply.mock.calls.at(-1)?.[0]).toEqual({
    claimId: claim, switched: true, errorCode: "", result: '{"cameraCapture":"drawn"}',
  });
  expect(sourceAtReceipt).toBe(source);
  const heldViewer = localStorage.getItem("alpha/app/photos/viewer@1");
  expect(parseViewerState(JSON.parse(heldViewer ?? "null"))).toMatchObject({
    origin: "BorrowedCameraCapture", read: { status: "Loaded" },
  });
  expect(heldViewer).not.toContain(claim);
  expect(heldViewer).not.toContain(source);
  await expect.element(access).not.toBeInTheDocument();
  await expect.element(page.getByRole("button", { name: /^(Edit (photo|video)|Share|Photo actions|Video info|Photo info)$/u })).not.toBeInTheDocument();
  const bridge = host.alphaSuiteScreen;
  if (!bridge) throw new Error("The borrowed Photos screen bridge did not mount");
  const offer = () => bridge.read()?.offer;
  const drawnOffer = offer();
  const layer = kind === "photo" ? "photos-camera-photo" : "photos-camera-video";
  expect(drawnOffer).toMatchObject({ view: "photos", layer });
  expect(JSON.stringify(drawnOffer)).not.toMatch(/camera-capture|data:image|clip\.webm|Edit|Share/u);
  const offeredBack = { role: "button", label: "Back to Camera", id: expect.any(String) as unknown };
  if (kind === "photo") {
    expect(drawnOffer?.controls).toEqual([offeredBack]);
  } else {
    const player = viewer()?.querySelector("video");
    if (!(player instanceof HTMLVideoElement)) throw new Error("The borrowed Camera video did not draw");
    expect(drawnOffer?.controls).toHaveLength(3);
    expect(drawnOffer?.controls).toEqual(expect.arrayContaining([
      offeredBack,
      { role: "button", label: "Play video", id: expect.any(String) as unknown },
      { role: "toggle", label: "Mute video", id: expect.any(String) as unknown },
    ]));
    const pressOffered = async (label: string) => {
      const id = offer()?.controls.find((control) => control.label === label)?.id;
      if (!id) throw new Error(`No borrowed video action for ${label}`);
      expect(bridge.perform(id)).toBe("pending");
      await expect.poll(() => bridge.status(id)).toBe("applied");
      expect(viewer()?.querySelector("video")).toBe(player);
      expect(player.currentSrc).toBe(source);
      return id;
    };
    const staleMute = drawnOffer?.controls.find((control) => control.label === "Mute video")?.id;
    if (!staleMute) throw new Error("No borrowed video Mute handle");
    await page.getByRole("button", { name: "Mute video", exact: true }).click();
    await expect.poll(() => player.muted).toBe(true);
    expect(bridge.perform(staleMute)).toBe("refused");
    await pressOffered("Unmute video");
    expect(player.muted).toBe(false);
    await pressOffered("Mute video");
    expect(player.muted).toBe(true);
    const played = await pressOffered("Play video");
    expect(player.paused).toBe(false);
    await expect.poll(() => player.currentTime).toBeGreaterThan(0);
    await pressOffered("Pause video");
    expect(player.paused).toBe(true);
    expect(bridge.perform(played)).toBe("refused");
  }
  const back = page.getByRole("button", { name: "Back to Camera", exact: true });
  await expect.element(back).toBeVisible();
  const backId = () => {
    const id = offer()?.controls.find((control) => control.label === "Back to Camera")?.id;
    if (!id) throw new Error("No borrowed Camera return handle");
    return id;
  };
  const nonce = crypto.randomUUID();
  if (kind === "photo") {
    const stale = backId();
    await back.click();
    await expect.poll(viewer).toBeNull();
    expect(bridge.performCameraReturn(stale, nonce)).toBe("refused");
    expect(release.mock.calls.flat()).toEqual([{ claimId: claim }]);
  } else {
    expect(bridge.perform(backId())).toBe("refused");
    expect(release).not.toHaveBeenCalled();
    const id = backId();
    try {
      expect(bridge.performCameraReturn(id, nonce)).toBe("pending");
      await expect.poll(() => release.mock.calls.flat()).toEqual([{ claimId: claim, returnNonce: nonce }]);
      expect(viewer()).not.toBeNull();
      expect(bridge.performCameraReturn(id, nonce)).toBe("refused");
    } finally {
      returning.resolve();
    }
  }
  await expect.poll(viewer).toBeNull();
  expect(release).toHaveBeenCalledTimes(1);
  handoff(claim);
  await expect.poll(() => reply.mock.calls.at(-1)?.[0]).toEqual(refused(claim));
  expect(reply).toHaveBeenCalledTimes(4);
  expect(viewer()).toBeNull();
  expect({ access: world.photos.access.scope, prompts: world.photos.promptCount, galleryReads: world.photos.readCount,
    rows: world.photos.rows, saves: world.photos.saves }).toEqual({ access: "denied", prompts: 0, galleryReads: 0, rows: initialRows, saves: [] });
}, 20_000);

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/files/scan.md, "Story: Make the PDF, and keep the photo"
it.each(["empty library", "no gallery access"] as const)('Cancel a selected image scan with %s (spec/app/photos/index.md, "Story: Scan text from a selected image")', async (source) => {
  await page.viewport(412, 915);
  const world = { ...scene(), phone: true };
  world.photos.rows.splice(0);
  let scopeReads = 0;
  world.photos.onLibraryScope = () => { scopeReads += 1; };
  const granted = source === "empty library";
  if (granted) world.photos.access = { scope: "full", images: "full", videos: "full" };
  const { alpha } = await openOver(fakeWorld(world), only("view:Photos", "notice"), { world, surface: { mode: "app", view: "Photos" } });
  const runtime = photosArea.runtime(alpha);
  if (granted) await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.tab === "Library");
  const shelf = granted ? page.getByText("No photos", { exact: true }) : page.getByRole("button", { name: "Allow access", exact: true });
  await expect.element(shelf).toBeVisible();
  const library = document.querySelector('[data-alpha-subview="photos-list"]');
  const bridge = (window as Window & { alphaSuiteScreen?: SuiteWebScreenBridge }).alphaSuiteScreen;
  const drawnImage = (width: number, height: number) => {
    const canvas = new OffscreenCanvas(width, height);
    const paint = canvas.getContext("2d");
    if (!paint) throw new Error("No canvas for the selected image");
    paint.fillRect(0, 0, width, height);
    return canvas;
  };
  const canvas = drawnImage(96, 48);
  const second = await drawnImage(48, 96).convertToBlob({ type: "image/png" });
  const imageName = "Private selected source.png";
  const scan = page.getByRole("dialog", { name: "Scan text", exact: true });
  const openChooser = async () => {
    await page.getByRole("button", { name: "Photos tools", exact: true }).click();
    const openPicker = page.getByRole("menuitem", { name: "Scan image text", exact: true });
    await expect.element(openPicker).toBeVisible();
    expect(JSON.stringify(bridge?.read()?.offer ?? null)).not.toContain("Scan image text");
    const input = document.querySelector<HTMLInputElement>('section[aria-label="Photos"] input[type="file"]');
    if (!input) throw new Error("The owner picker did not mount");
    const picker = vi.spyOn(input, "click").mockImplementation(() => {});
    try { await openPicker.click(); } finally { picker.mockRestore(); }
    return input;
  };
  const deliver = (input: HTMLInputElement, image: Blob) => {
    const picked = new DataTransfer();
    picked.items.add(new File([image], imageName, { type: "image/png" }));
    input.files = picked.files;
    input.dispatchEvent(new Event("change", { bubbles: true }));
  };
  const choose = async (beforeForeground = false, imageCanvas = canvas) => {
    const photo = await imageCanvas.convertToBlob({ type: "image/png" });
    const input = await openChooser();
    if (!granted) {
      const before = scopeReads;
      const read = runtime.runSync(Effect.flatMap(Library, (machine) => machine.get())).library.ticket;
      await seen(false);
      await expect.poll(() => scopeReads).toBeGreaterThan(before);
      if (beforeForeground) {
        deliver(input, photo);
        deliver(input, second);
        await expect.element(scan).not.toBeInTheDocument();
      }
      await seen(true);
      await until(alpha, runtime, Library, (state) => state.library.ticket > read);
    }
    if (!beforeForeground) deliver(input, photo);
    const preview = scan.getByRole("img", { name: "Selected image", exact: true });
    await expect.element(preview, { timeout: 8_000 }).toBeVisible();
    const image = preview.element();
    if (!(image instanceof HTMLImageElement)) throw new Error("The selected image preview has no image element");
    await expect.poll(() => [image.naturalWidth, image.naturalHeight]).toEqual([imageCanvas.width, imageCanvas.height]);
  };
  const offered = () => bridge?.read()?.offer;
  const perform = async (label: string, value?: string) => {
    const id = offered()?.controls.find((control) => control.label === label)?.id ?? "";
    expect(id).not.toBe("");
    const result = bridge?.perform(id, value);
    await expect.poll(() => result === "pending" ? bridge?.status(id) : result).toBe("applied");
    return id;
  };
  const cancel = async () => {
    const offer = offered();
    expect(offer).toMatchObject({ layer: "photos-scan-text", controls: expect.arrayContaining([
      { role: "button", label: "Cancel scan", id: expect.any(String) as unknown },
    ]) as unknown });
    expect(JSON.stringify(offer)).not.toMatch(/Private selected source|Selected image|blob:|Save/u);
    const id = await perform("Cancel scan");
    await expect.element(scan).not.toBeInTheDocument();
    await expect.element(shelf).toBeVisible();
    expect(document.querySelector('[data-alpha-subview="photos-list"]')).toBe(library);
    if (!granted) expect(offered()).toMatchObject({ layer: "photos-scan-return", controls: [] });
    return id;
  };
  await choose();
  const previous = await cancel();
  if (!granted) {
    const abandoned = await openChooser();
    abandoned.dispatchEvent(new Event("cancel"));
    deliver(abandoned, second);
    await expect.element(scan).not.toBeInTheDocument();
  }
  const letters = new OffscreenCanvas(1_000, 300);
  const sheet = letters.getContext("2d");
  if (!sheet) throw new Error("No canvas for the text on the selected image");
  sheet.fillStyle = "white";
  sheet.fillRect(0, 0, 1000, 300);
  sheet.fillStyle = "black";
  sheet.font = "bold 90px sans-serif";
  sheet.fillText("ALPHA SAMPLE", 60, 180);
  await choose(!granted, letters);
  expect(bridge?.perform(previous)).toBe("refused");
  const selected = scan.getByRole("img", { name: "Selected image", exact: true }).element();
  if (granted) {
    const line = scan.getByRole("textbox", { name: "Line 1", exact: true });
    await expect.element(line, { timeout: 15_000 }).toBeVisible();
    const recognized = line.element();
    if (!(recognized instanceof HTMLInputElement)) throw new Error("Scan text did not render a text line");
    expect(recognized.value).toMatch(/ALPHA|SAMPLE/u);
    const offer = offered();
    expect(offer).toMatchObject({
      layer: "photos-scan-text",
      controls: expect.not.arrayContaining([expect.objectContaining({ label: "Read text" })]) as unknown,
    });
    expect(JSON.stringify(offer)).not.toMatch(/ALPHA|SAMPLE|Line 1/u);
  }
  await expect.element(scan.getByRole("button", { name: "Searchable PDF", exact: true })).toBeEnabled();
  await perform("Searchable PDF");
  const review = page.getByRole("dialog", { name: "Review text", exact: true });
  const label = "Page 1 line 1";
  const text = review.getByRole("textbox", { name: label, exact: true });
  await expect.element(text).toBeVisible();
  const field = text.element();
  if (!(field instanceof HTMLTextAreaElement)) throw new Error("Searchable PDF did not render a text line");
  await expect.poll(() => field.value).toMatch(/ALPHA|SAMPLE/u);
  const original = field.value;
  field.scrollIntoView({ block: "nearest" });
  expect(offered()).toMatchObject({ layer: "photos-scan-searchable-review", controls: [
    { role: "button", label: "Cancel searchable PDF", id: expect.any(String) as unknown },
    { role: "field", label, id: expect.any(String) as unknown },
  ] });
  expect(JSON.stringify(offered())).not.toMatch(/ALPHA|SAMPLE|Private|blob:|Save|Keep reviewed/u);
  const value = "A private\tcorrected line";
  const filled = await perform(label, value);
  await expect.element(text).toHaveValue(value);
  expect(JSON.stringify(offered())).not.toContain("corrected line");
  await perform("Cancel searchable PDF");
  await expect.element(review).not.toBeInTheDocument();
  expect(scan.getByRole("img", { name: "Selected image", exact: true }).element()).toBe(selected);
  await perform("Searchable PDF");
  await expect.element(text).toHaveValue(original);
  expect(bridge?.perform(filled, "Old visit")).toBe("refused");
  await perform("Cancel searchable PDF");
  await cancel();
  if (granted) {
    const returnedFile = await canvas.convertToBlob({ type: "image/png" });
    const chooser = await openChooser();
    const before = scopeReads;
    await seen(false);
    await expect.poll(() => scopeReads).toBeGreaterThan(before);
    const permission = Promise.withResolvers<void>();
    world.photos.beforeLibraryAccess = () => permission.promise;
    world.photos.access = { scope: "denied", images: "denied", videos: "denied" };
    try {
      deliver(chooser, returnedFile);
      await seen(true);
      await page.getByRole("button", { name: "Photos tools", exact: true }).click();
      await expect.element(page.getByRole("menuitem", { name: "Scan image text", exact: true })).toBeVisible();
      await userEvent.keyboard("{Escape}");
    } finally {
      delete world.photos.beforeLibraryAccess;
      permission.resolve();
    }
    await until(alpha, runtime, Library, (state) => state.access.grant === "Denied" && state.library.status === "Loaded");
    await expect.element(scan).not.toBeInTheDocument();
    await expect.element(page.getByRole("button", { name: "Allow access", exact: true })).toBeVisible();
  }
  expect([world.photos.rows, world.photos.saves, world.photos.promptCount]).toEqual([[], [], 0]);
});

// spec/app/photos/index.md, "Story: Browse the library"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Clear a filter from the current Photos Library (spec/app/photos/index.md, "Story: Browse the library")', async () => {
  await page.viewport(412, 915);
  const world = { ...scene(), phone: true };
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  const { alpha } = await openOver(fakeWorld(world), only("view:Photos", "notice"), { world, surface: { mode: "app", view: "Photos" } });
  const runtime = photosArea.runtime(alpha);
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.tab === "Library");
  const filter = (text: string) => runtime.runPromise(agentAsks({ type: "photos_filter", text }));
  const bridge = (window as Window & { alphaSuiteScreen?: SuiteWebScreenBridge }).alphaSuiteScreen;
  const clear = page.getByRole("button", { name: "Clear filter", exact: true });
  const offer = () => bridge?.read()?.offer;
  const offeredClear = (screen: ReturnType<typeof offer>) => screen?.controls.find(({ label }) => label === "Clear filter");
  const grid = () => document.querySelector("[data-alpha-subview=photos-list]");
  const originalGrid = grid();
  const originalRows = structuredClone(world.photos.rows);

  const firstItem = () => offer()?.controls.find(({ label }) => label === "Open media in position 1")?.id ?? "";
  await expect.element(page.getByRole("button", { name: "Park.jpg", exact: true })).toBeVisible();
  const firstPark = firstItem();
  expect(firstPark).not.toBe("");
  expect(await filter("Camera.jpg")).toMatchObject({ shown: 1 });
  await expect.element(page.getByRole("button", { name: "Camera.jpg", exact: true })).toBeVisible();
  await expect.element(page.getByRole("button", { name: "Park.jpg", exact: true })).not.toBeInTheDocument();
  expect(bridge?.perform(firstPark)).toBe("refused");
  const firstCamera = firstItem();
  expect(firstCamera).not.toBe("");
  expect(await filter("Private empty term one")).toMatchObject({ shown: 0 });
  await expect.element(clear).toBeEnabled();
  await expect.element(page.getByRole("button", { name: "Camera.jpg", exact: true })).not.toBeInTheDocument();
  expect(bridge?.perform(firstCamera)).toBe("refused");
  expect(viewer()).toBeNull();
  const observed = offer();
  const old = offeredClear(observed);
  expect(old).toEqual({ label: "Clear filter", role: "button", id: expect.any(String) as unknown });
  expect(JSON.stringify(observed)).not.toMatch(/Private empty term|Park\.jpg|Camera\.jpg/u);
  expect(await filter("Private empty term two")).toMatchObject({ shown: 0 });
  await expect.element(page.getByText("Private empty term two 0")).toBeVisible();
  expect(bridge?.perform(old?.id ?? "")).toBe("refused");
  await expect.element(clear).toBeEnabled();

  const next = offeredClear(offer())?.id ?? "";
  const held = Promise.withResolvers<void>();
  world.photos.listPermittedGate = (query) => query === undefined ? held.promise : undefined;
  try {
    expect(bridge?.perform(next)).toBe("pending");
    await until(alpha, runtime, Library, (state) => state.filter === "Everything" && state.library.status === "Loading");
    await expect.element(clear).not.toBeInTheDocument();
    expect(bridge?.status(next)).toBe("pending");
  } finally {
    delete world.photos.listPermittedGate;
    held.resolve();
  }
  await expect.poll(() => bridge?.status(next)).toBe("applied");
  await expect.element(page.getByRole("button", { name: "Park.jpg", exact: true })).toBeVisible();
  expect([grid(), world.photos.rows, world.photos.saves]).toEqual([originalGrid, originalRows, []]);

  world.photos.rows.splice(0);
  expect(await filter("No listed photos")).toMatchObject({ shown: 0 });
  await expect.element(clear).toBeEnabled();
  const empty = offeredClear(offer())?.id ?? "";
  const clearing = bridge?.perform(empty);
  await expect.poll(() => clearing === "pending" ? bridge?.status(empty) : clearing).toBe("applied");
  await expect.element(page.getByText("No photos", { exact: true })).toBeVisible();
  expect([grid(), world.photos.rows, world.photos.saves]).toEqual([originalGrid, [], []]);
});

// spec/app/photos/viewer.md, "Story: Look at a photo or video"; spec/app/photos/viewer.md, "The owner pans a zoomed photo within its frame and shows or hides the controls from the media surface"
it("Zoom and pan a photo in its frame (spec/app/photos/viewer.md, \"Story: Look at a photo or video\")", async () => {
  const { alpha, runtime } = await viewing("Camera.jpg", true);
  const photo = () => viewer()?.querySelector("img[alt]");
  expect(backAndTitle()).toEqual([{ top: 50, left: 8, width: 44, height: 44 }, 58]);
  const frame = { top: 129, left: 0, width: 412, height: 549 };
  const surface = page.getByRole("group", { name: /^Photo\. Zoom/u });
  viewer()?.querySelector<HTMLElement>("[role=group][tabindex='0']")?.focus();
  await userEvent.keyboard("+");
  await until(alpha, runtime, Viewer, (state) => state.zoom === 2);
  await expect.poll(() => box(photo()).width).toBe(824);
  expect(seenOf(photo())).toEqual(frame);

  await userEvent.keyboard("{ArrowUp>8/}");
  await until(alpha, runtime, Viewer, (state) => state.pan.y === 1000);
  await expect.poll(() => box(photo()).top).toBe(frame.top);
  await userEvent.dragAndDrop(surface, surface, { sourcePosition: { x: 206, y: 400 }, targetPosition: { x: 206, y: 360 } });
  await until(alpha, runtime, Viewer, (state) => state.pan.y < 1000);
  await expect.poll(() => box(photo()).top).toBe(frame.top - 40);
  expect(seenOf(photo())).toEqual(frame);

  const letterboxed = { top: 0, left: Math.round((915 - 228) / 2), width: 228, height: 304 };
  await page.viewport(915, 412);
  await expect.poll(() => seenOf(photo()).height).toBe(412 - 108);
  expect(seenOf(photo())).toEqual(letterboxed);
  await press("Back from photo");
  await until(alpha, runtime, Viewer, (state) => state.open === 0);
  await expect.poll(() => button("Clip.mp4")).toBeDefined();
  await press("Clip.mp4");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded" && state.kind === "Clip");
  await expect.poll(() => seenOf(viewer()?.querySelector("video"))).toEqual(letterboxed);
});

// spec/app/photos/viewer.md, "Story: Look at a photo or video"
// spec/app/photos/index.md, "An album opens from the albums listed, and closes back to them"; spec/app/photos/index.md, "Story: Select photos"; spec/app/photos/index.md, "Story: Change albums from what I am looking at"
// spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it("Look at a photo in Photos as an app of its own (spec/app/photos/viewer.md, \"Story: Look at a photo or video\")", async () => {
  const world = { ...scene(), phone: true, now: Date.UTC(2026, 10, 25) };
  const albumId = "album-outdoors";
  const clipId = "m:external_primary:v:9";
  const sameNameAlbumId = "private-album-also-called-favorites";
  world.photos.albums.push(
    { id: albumId, name: "Outdoor walks", revision: "1", count: 1, memberIds: [clipId] },
    { id: "album-empty", name: "Private empty album", revision: "1", count: 0, memberIds: [] },
    { id: sameNameAlbumId, name: "Favorites", revision: "1", count: 1, memberIds: [clipId] },
  );
  world.photos.albumMembers = (id) => id === albumId || id === sameNameAlbumId ? [clipId] : [];
  const originalCanvas = Object.assign(document.createElement("canvas"), { width: 16, height: 10 });
  const originalPixels = originalCanvas.getContext("2d");
  if (!originalPixels) throw new Error("The test photo needs a canvas");
  // eslint-disable-next-line design-system/no-literal-colors -- canvas pixel color for image edit test fixture
  originalPixels.fillStyle = "#3682bf";
  originalPixels.fillRect(0, 0, originalCanvas.width, originalCanvas.height);
  // eslint-disable-next-line design-system/no-literal-colors -- canvas pixel color for image edit test fixture
  originalPixels.fillStyle = "#e93b26";
  originalPixels.fillRect(0, 0, 4, 4);
  const original = originalCanvas.toDataURL("image/png");
  world.photos.catalogPages = true;
  for (const [day, row] of world.photos.rows.entries()) {
    row.date -= day * 86_400_000;
    if (row.name === "Camera.jpg") Object.assign(row, { image: original, width: originalCanvas.width, height: originalCanvas.height, favorite: true });
  }
  const opening = Promise.withResolvers<void>();
  const filtering = Promise.withResolvers<void>();
  let waiting = opening.promise;
  const previews = { mono: "", warm: "" };
  world.photos.editPreview = { image: original, width: originalCanvas.width, height: originalCanvas.height };
  world.photos.previewGate = () => waiting;
  world.photos.drawsEdit = async (picture, { filter, rotation }) => {
    const turns = (rotation ?? 0) / 90;
    const look = filter === "mono" || filter === "warm" ? filter : "none";
    if (turns === 0 && look === "none") return picture;
    const frame = await renderBrowserPhoto(await (await fetch(picture.image)).blob(), { turns, look });
    const bytes = Array.from(new Uint8Array(await frame.file.arrayBuffer()), (byte) => String.fromCharCode(byte)).join("");
    const image = `data:${frame.file.type};base64,${btoa(bytes)}`;
    if (turns === 0 && look !== "none") previews[look] = image;
    return { image, width: frame.width, height: frame.height };
  };
  const clip = new URL("./fakes/img/clip.webm", import.meta.url).href;
  const { alpha, runtime } = await viewing("Camera.jpg", false, world, clip);
  const before = await runtime.runPromise(Viewer.use((machine) => machine.get()));
  const originals = [...world.photos.rows];
  expect([document.querySelector("main")?.hasAttribute("data-alpha-launcher"), ...backAndTitle()]).toEqual([false, { top: 0, left: 8, width: 52, height: 52 }, 62]);
  await page.viewport(560, 915);
  await expect.element(page.getByRole("button", { name: "Edit photo", exact: true })).toBeEnabled();
  const host: Window & { alphaSuiteScreen?: SuiteWebScreenBridge } = window;
  const bridge = host.alphaSuiteScreen;
  const offer = () => bridge?.read()?.offer;
  const id = (label: string) => offer()?.controls.find((control) => control.label === label)?.id ?? "";
  const pressOffered = async (label: string) => {
    const handle = id(label);
    expect(handle, label).not.toBe("");
    const outcome = bridge?.perform(handle);
    await expect.poll(() => outcome === "pending" ? bridge?.status(handle) : outcome).toBe("applied");
  };
  const mono = page.getByRole("button", { name: "Mono", exact: true });
  const previewLoaded = () => viewer()?.querySelector<HTMLImageElement>("img[alt='Camera.jpg']")?.naturalWidth ?? 0;
  await expect.poll(() => previewLoaded()).toBeGreaterThan(0);
  expect(offer()).toMatchObject({ view: "photos", layer: "photos-still-viewer", controls: [
    expect.objectContaining({ label: "Back from photo", role: "button", id: expect.any(String) as unknown }) as unknown,
    expect.objectContaining({ label: "Photo actions", role: "button", id: expect.any(String) as unknown }) as unknown,
    expect.objectContaining({ label: "Edit photo", role: "button", id: expect.any(String) as unknown }) as unknown,
    expect.objectContaining({ label: "Photo info", role: "button", id: expect.any(String) as unknown }) as unknown,
  ] });
  const edit = id("Edit photo");
  try {
    expect(bridge?.perform(edit)).toBe("pending");
    await expect.element(mono).toBeVisible();
    expect(bridge?.status(edit)).toBe("pending");
  } finally {
    opening.resolve();
  }
  await expect.poll(() => bridge?.status(edit)).toBe("applied");
  await expect.element(page.getByRole("button", { name: "Rotate", exact: true })).toBeEnabled();
  expect(offer()).toMatchObject({ view: "photos", layer: "photos-still-editor", controls: [
    expect.objectContaining({ label: "Cancel edit", role: "button", id: expect.any(String) as unknown }) as unknown,
    expect.objectContaining({ label: "Rotate", role: "button", id: expect.any(String) as unknown }) as unknown,
    expect.objectContaining({ label: "Crop", role: "toggle" }) as unknown,
    ...["Vivid", "Warm", "Cool", "Mono", "Fade", "Noir"].map((label) =>
      expect.objectContaining({ label, role: "toggle", id: expect.any(String) as unknown }) as unknown),
  ] });
  await expect.element(page.getByRole("button", { name: "Original", exact: true })).toHaveAttribute("aria-pressed", "true");
  expect(bridge?.read()?.reviewOffer).toBeUndefined();

  waiting = filtering.promise;
  let decoded: HTMLImageElement | undefined;
  const holdLoad = (event: Event) => {
    const image = event.target;
    if (!(image instanceof HTMLImageElement) || image.currentSrc !== previews.mono || image.alt !== "Camera.jpg") return;
    event.stopPropagation();
    decoded = image;
  };
  document.addEventListener("load", holdLoad, true);
  const filter = id("Mono");
  try {
    expect(bridge?.perform(filter)).toBe("pending");
    await expect.element(mono).toHaveAttribute("aria-pressed", "true");
    expect(bridge?.status(filter)).toBe("pending");
    filtering.resolve();
    await expect.poll(() => decoded?.naturalWidth).toBeGreaterThan(0);
    expect(bridge?.status(filter)).toBe("pending");
  } finally {
    filtering.resolve();
    document.removeEventListener("load", holdLoad, true);
    decoded?.dispatchEvent(new Event("load"));
  }
  await expect.poll(() => bridge?.status(filter)).toBe("applied");
  const mainImage = document.querySelector<HTMLImageElement>("[data-alpha-subview=photos-editor] img[alt='Camera.jpg']");
  const sample = document.createElement("canvas").getContext("2d");
  expect(mainImage?.currentSrc).toBe(previews.mono);
  if (sample && mainImage) sample.drawImage(mainImage, 0, 0, 1, 1);
  const pixel = sample?.getImageData(0, 0, 1, 1).data;
  expect(pixel && [pixel[1], pixel[2], pixel[3]]).toEqual([pixel?.[0], pixel?.[0], 255]);
  expect([id("Mono"), id("Original")]).toEqual(["", expect.any(String) as unknown]);

  const warm = id("Warm");
  expect(bridge?.perform(warm)).toBe("pending");
  await expect.poll(() => bridge?.status(warm)).toBe("applied");
  expect(mainImage?.currentSrc).toBe(previews.warm);
  if (sample && mainImage) sample.drawImage(mainImage, 0, 0, 1, 1);
  const warmPixel = sample?.getImageData(0, 0, 1, 1).data;
  expect(warmPixel?.[3]).toBe(255);
  expect(warmPixel?.[0]).not.toBe(warmPixel?.[2]);
  expect(id("Warm")).toBe("");

  expect(id("Save copy")).toBe("");
  const staleRotation = id("Rotate");
  expect(staleRotation).not.toBe("");
  await page.getByRole("button", { name: "Original", exact: true }).click();
  await expect.poll(() => mainImage?.complete && mainImage.currentSrc === original).toBe(true);
  expect(bridge?.perform(staleRotation)).toBe("refused");
  await expect.poll(() => id("Rotate")).not.toBe("");
  const rotating = Promise.withResolvers<void>();
  waiting = rotating.promise;
  const rotate = id("Rotate");
  try {
    expect(bridge?.perform(rotate)).toBe("pending");
    expect(bridge?.status(rotate)).toBe("pending");
  } finally {
    rotating.resolve();
  }
  await expect.poll(() => bridge?.status(rotate)).toBe("applied");
  expect([mainImage?.naturalWidth, mainImage?.naturalHeight]).toEqual([originalCanvas.height, originalCanvas.width]);
  const turned = Object.assign(document.createElement("canvas"), { width: originalCanvas.height, height: originalCanvas.width }).getContext("2d");
  if (!turned || !mainImage) throw new Error("The rotated preview did not draw");
  turned.drawImage(mainImage, 0, 0);
  const clockwise = turned.getImageData(8, 1, 1, 1).data;
  const untouched = turned.getImageData(1, 1, 1, 1).data;
  expect([clockwise[0] > clockwise[2], untouched[0] < untouched[2]]).toEqual([true, true]);

  const cropButton = page.getByRole("button", { name: "Crop", exact: true });
  await expect.element(cropButton).toBeEnabled();
  const cropRead = Promise.withResolvers<void>();
  const previousEditImage = mainImage.currentSrc;
  const cropFrame = () => document.querySelector<HTMLElement>("[data-alpha-subview='photos-crop']");
  const cropImage = () => cropFrame()?.querySelector<HTMLImageElement>("img");
  const holdCropImage = (event: Event) => {
    if (event.target === cropImage()) event.stopPropagation();
  };
  waiting = cropRead.promise;
  document.addEventListener("load", holdCropImage, true);
  const crop = id("Crop");
  try {
    expect(bridge?.perform(crop)).toBe("pending");
    await expect.element(page.getByLabelText("Preparing photo", { exact: true })).toBeVisible();
    expect(bridge?.status(crop)).toBe("pending");
    cropRead.resolve();
    await expect.poll(() => cropImage()?.naturalWidth).toBe(originalCanvas.height);
    expect(bridge?.status(crop)).toBe("pending");
  } finally {
    cropRead.resolve();
    document.removeEventListener("load", holdCropImage, true);
    cropImage()?.dispatchEvent(new Event("load"));
  }
  await expect.poll(() => bridge?.status(crop)).toBe("applied");
  expect([cropImage()?.currentSrc, cropImage()?.naturalWidth, cropImage()?.naturalHeight])
    .toEqual([previousEditImage, originalCanvas.height, originalCanvas.width]);
  const cropArea = page.getByRole("group", { name: "Crop area", exact: true });
  const square = page.getByRole("button", { name: "Square crop", exact: true });
  const cropRect = () => cropFrame()?.querySelector<HTMLElement>("[aria-label='Crop area']");
  const drawnBounds = () => {
    const style = cropRect()?.style;
    return [style?.left, style?.top, style?.width, style?.height];
  };
  await expect.element(square).toBeEnabled();
  expect(offer()).toMatchObject({ view: "photos", layer: "photos-crop" });
  expect(JSON.stringify(offer())).not.toContain("Camera.jpg");
  expect([id("Apply crop"), id("Reset crop"), id("Free crop")]).toEqual(["", "", ""]);
  await pressOffered("Square crop");
  expect(drawnBounds()).toEqual(["0%", "18.75%", "100%", "62.5%"]);
  await expect.element(square).toHaveAttribute("aria-pressed", "true");
  expect(id("Square crop")).toBe("");

  const resetBeforeDrag = id("Reset crop");
  let duringPointer: ReturnType<SuiteWebScreenBridge["perform"]> | undefined;
  let activeCropControls: string[] | undefined;
  const tryResetDuringDrag = (event: PointerEvent) => {
    if (event.target === cropRect() && event.isTrusted) duringPointer = bridge?.perform(resetBeforeDrag);
  };
  const seeDuringDrag = (event: PointerEvent) => {
    if (event.target === cropRect() && event.isTrusted && event.buttons === 1) activeCropControls = offer()?.controls.map(({ label }) => label);
  };
  document.addEventListener("gotpointercapture", tryResetDuringDrag);
  document.addEventListener("pointermove", seeDuringDrag);
  try {
    await userEvent.dragAndDrop(cropArea, cropArea, { sourcePosition: { x: 45, y: 40 }, targetPosition: { x: 45, y: 68 } });
  } finally {
    document.removeEventListener("gotpointercapture", tryResetDuringDrag);
    document.removeEventListener("pointermove", seeDuringDrag);
  }
  expect(duringPointer).toBe("refused");
  expect(activeCropControls).toBeDefined();
  expect(activeCropControls).not.toContain("Reset crop");
  expect(drawnBounds()[1]).not.toBe("18.75%");
  expect(bridge?.perform(resetBeforeDrag)).toBe("refused");
  await pressOffered("Square crop");
  expect(drawnBounds()).toEqual(["0%", "18.75%", "100%", "62.5%"]);

  await pressOffered("4:3 crop");
  expect(drawnBounds()).toEqual(["0%", "8.33%", "100%", "83.33%"]);
  await pressOffered("16:9 crop");
  expect(drawnBounds()).toEqual(["5%", "0%", "90%", "100%"]);
  await pressOffered("Free crop");
  expect(drawnBounds()).toEqual(["5%", "0%", "90%", "100%"]);
  await pressOffered("Reset crop");
  expect(drawnBounds()).toEqual(["0%", "0%", "100%", "100%"]);
  await expect.element(page.getByRole("button", { name: "Free crop", exact: true })).toHaveAttribute("aria-pressed", "true");

  const oldCancelCrop = id("Cancel crop");
  const cancelCropRead = Promise.withResolvers<void>();
  waiting = cancelCropRead.promise;
  try {
    expect(bridge?.perform(oldCancelCrop)).toBe("pending");
    expect(bridge?.status(oldCancelCrop)).toBe("pending");
  } finally {
    cancelCropRead.resolve();
  }
  await expect.poll(() => bridge?.status(oldCancelCrop)).toBe("applied");
  expect(cropFrame()).toBeNull();
  expect(document.querySelector<HTMLImageElement>("[data-alpha-subview=photos-editor] img[alt='Camera.jpg']")?.currentSrc).toBe(previousEditImage);

  await cropButton.click();
  await expect.poll(() => cropImage()?.naturalWidth).toBeGreaterThan(0);
  expect(bridge?.perform(oldCancelCrop)).toBe("refused");
  await expect.poll(() => id("Cancel crop")).not.toBe("");
  await pressOffered("Cancel crop");
  expect(cropFrame()).toBeNull();

  const cancel = id("Cancel edit");
  const closed = bridge?.perform(cancel);
  await expect.poll(() => closed === "pending" ? bridge?.status(cancel) : closed).toBe("applied");
  await expect.poll(() => {
    const restored = viewer()?.querySelector<HTMLImageElement>("img[alt='Camera.jpg']");
    return [restored?.currentSrc, restored?.naturalWidth, restored?.naturalHeight];
  }).toEqual([original, originalCanvas.width, originalCanvas.height]);
  const after = await runtime.runPromise(Viewer.use((machine) => machine.get()));
  expect([after.open, after.read.ticket, world.photos.saves, world.photos.rows]).toEqual([before.open, before.read.ticket, [], originals]);

  const readInfo = async (label: "Photo info" | "Video info", filename: string, layer: string) => {
    const showing = viewer();
    const item = await runtime.runPromise(Effect.flatMap(Viewer, (machine) => machine.get()));
    const providerReads = world.photos.readCount;
    await expect.element(page.getByRole("button", { name: label, exact: true })).toBeEnabled();
    await pressOffered(label);
    const dialog = page.getByRole("dialog", { name: label, exact: true });
    await expect.element(dialog.getByText(filename, { exact: true })).toBeVisible();
    const close = `Close ${label.toLowerCase()}`;
    expect(offer()).toMatchObject({ view: "photos", layer, controls: [{ label: close, role: "button", id: expect.any(String) as unknown }] });
    expect(seeScreen(document)).toMatchObject({ layer: label, text: "", controls: [expect.objectContaining({ control: { role: "button", label: close } }) as unknown] });
    await pressOffered(close);
    await expect.element(page.getByRole("button", { name: label, exact: true })).toBeVisible();
    const restored = await runtime.runPromise(Effect.flatMap(Viewer, (machine) => machine.get()));
    expect([viewer(), restored.open, restored.read.ticket, world.photos.readCount]).toEqual([showing, item.open, item.read.ticket, providerReads]);
  };
  await readInfo("Photo info", "Camera.jpg", "photos-photo-info");

  const actions = page.getByRole("button", { name: "Photo actions", exact: true });
  const share = page.getByRole("menuitem", { name: "Share", exact: true });
  const visitActions = async () => {
    const item = await runtime.runPromise(Effect.flatMap(Viewer, (machine) => machine.get()));
    const reads = world.photos.readCount;
    await expect.element(actions).toBeVisible();
    await pressOffered("Photo actions");
    await expect.element(share).toBeVisible();
    const menu = bridge?.read();
    expect(menu).toEqual({ offer: expect.objectContaining({ view: "photos", layer: "photos-viewer-actions", controls: [] }) as unknown });
    expect(JSON.stringify(menu)).not.toMatch(/Camera\.jpg|Clip\.mp4|Original\.jpg|Share|Add to album|Ask Alpha|Email|Messages|Delete|blob:|external_primary/u);
    await userEvent.keyboard("{Escape}");
    await expect.element(share).not.toBeInTheDocument();
    await expect.element(actions).toBeVisible();
    const restored = await runtime.runPromise(Effect.flatMap(Viewer, (machine) => machine.get()));
    expect([restored.open, restored.read.ticket, restored.revision, world.photos.readCount, world.photos.saves, world.photos.rows])
      .toEqual([item.open, item.read.ticket, item.revision, reads, [], originals]);
  };
  await visitActions();
  const dismissed = id("Photo actions");
  expect(dismissed).not.toBe("");
  await actions.click();
  await expect.element(share).toBeVisible();
  await userEvent.keyboard("{Escape}");
  await expect.element(share).not.toBeInTheDocument();
  expect(bridge?.perform(dismissed)).toBe("refused");
  const surface = page.getByRole("group", { name: /^Photo\. Zoom/u });
  const hiddenActions = id("Photo actions");
  expect(hiddenActions).not.toBe("");
  surface.element().focus();
  await userEvent.keyboard("{Enter}");
  await until(alpha, runtime, Viewer, (state) => !state.chrome);
  expect(bridge?.perform(hiddenActions)).toBe("refused");
  await expect.poll(offer).toMatchObject({ layer: "photos-viewer-hidden", controls: [] });
  await userEvent.keyboard("{Enter}");
  await until(alpha, runtime, Viewer, (state) => state.chrome);
  const beforeSwipe = id("Photo actions");
  expect(beforeSwipe).not.toBe("");
  const previous = page.getByRole("button", { name: "Previous photo", exact: true });
  const nextPhoto = page.getByRole("button", { name: "Next photo", exact: true });
  const backwards = previous.elements().length === 1;
  await expect.element(backwards ? previous : nextPhoto).toBeEnabled();
  surface.element().focus();
  await userEvent.keyboard(backwards ? "{ArrowLeft}" : "{ArrowRight}");
  await expect.poll(async () => {
    const moved = await runtime.runPromise(Effect.flatMap(Viewer, (machine) => machine.get()));
    return moved.open !== after.open && moved.read.status === "Loaded" && id("Photo actions") !== "";
  }).toBe(true);
  expect(bridge?.perform(beforeSwipe)).toBe("refused");
  await expect.element(share).not.toBeInTheDocument();
  await visitActions();

  const grid = () => document.querySelector("[data-alpha-subview=photos-list]");
  const goBack = async () => {
    const parent = grid();
    await expect.element(page.getByRole("button", { name: "Back from photo", exact: true })).toBeEnabled();
    await pressOffered("Back from photo");
    expect(grid()).toBe(parent);
    expect(grid()?.hasAttribute("inert")).toBe(false);
    expect(viewer()).toBeNull();
  };
  await goBack();
  await expect.element(page.getByRole("tab", { name: "Library", exact: true })).toHaveAttribute("aria-selected", "true");
  const selectionRoundTrip = async (item: string, ownedAlbum = false) => {
    const parent = grid();
    const current = await runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get()));
    const reads = world.photos.readCount;
    const albums = structuredClone(world.photos.albums);
    const privateAlbum = async () => {
      const content = await runtime.runPromise(Effect.flatMap(Catalog, (catalog) => catalog.displayed()));
      return [...content.albums.values()].find(({ owned }) => owned?.id === "album-empty");
    };
    const itemButton = page.getByRole("button", { name: item, exact: true });
    const select = page.getByRole("menuitem", { name: "Select", exact: true });
    const cancel = page.getByRole("button", { name: "Cancel selection", exact: true });
    const emptySelection = page.getByRole("heading", { name: "Select items", exact: true });

    await expect.element(itemButton).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Photos tools", exact: true })).toBeEnabled();
    await pressOffered("Photos tools");
    await expect.element(select).toBeEnabled();
    expect(offer()).toMatchObject({ view: "photos", layer: ownedAlbum ? "photos-album-tools" : "photos-selection-tools",
      controls: [{ role: "button", label: "Select", id: expect.any(String) as unknown },
        ...(ownedAlbum ? [{ role: "button", label: "Rename album", id: expect.any(String) as unknown }] : [])] });
    await pressOffered("Select");
    await expect.element(emptySelection).toBeVisible();
    const expectPrivateSelection = () => {
      const seen = seeScreen(document);
      expect(seen?.controls.some(({ control }) => control.label === "Cancel selection")).toBe(true);
      expect(JSON.stringify([seen?.text, seen?.controls.map(({ control }) => control)]))
        .not.toMatch(/Camera\.jpg|Clip\.mp4|Original\.jpg|data:image|external_primary|blob:/u);
    };
    expectPrivateSelection();
    const selecting = bridge?.read();
    expect(selecting?.offer).toMatchObject({ view: "photos", layer: "photos-selection",
      controls: [{ role: "button", label: "Cancel selection", id: expect.any(String) as unknown }] });
    expect(JSON.stringify(selecting)).not.toMatch(/Camera\.jpg|Clip\.mp4|Outdoor walks|Select all|Delete|Share/u);

    const retiredCancel = id("Cancel selection");
    await itemButton.click();
    await expect.element(page.getByRole("heading", { name: "1 selected", exact: true })).toBeVisible();
    expect(bridge?.perform(retiredCancel)).toBe("refused");
    await expect.element(cancel).toBeEnabled();
    expectPrivateSelection();
    const picked = offer();
    expect(picked).toMatchObject({ view: "photos", layer: "photos-selected-items", controls: [
      { role: "button", label: "Cancel selection", id: expect.any(String) as unknown },
      { role: "button", label: "Add to album", id: expect.any(String) as unknown },
    ] });
    if (!ownedAlbum) {
      const other = page.getByRole("button", { name: "Clip.mp4", exact: true });
      await expect.element(other).toBeVisible();
      await other.click();
      await itemButton.click();
      await expect.element(other).toHaveAttribute("aria-pressed", "true");
      await expect.element(itemButton).toHaveAttribute("aria-pressed", "false");
      expect(bridge?.perform(picked?.controls[0]?.id ?? "")).toBe("refused");
    }
    await pressOffered("Cancel selection");
    await expect.element(cancel).not.toBeInTheDocument();
    await expect.element(itemButton).not.toHaveAttribute("aria-pressed");
    expect(grid()).toBe(parent);
    const afterPick = await runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get()));
    expect([afterPick.tab, afterPick.album, afterPick.library.ticket, afterPick.rows, afterPick.selected, afterPick.selecting, world.photos.readCount])
      .toEqual([current.tab, current.album, current.library.ticket, current.rows, [], false, reads]);

    await pressOffered("Photos tools");
    await pressOffered("Select");
    await expect.element(emptySelection).toBeVisible();
    await itemButton.click();
    await expect.element(itemButton).toHaveAttribute("aria-pressed", "true");
    const selectedGrid = await runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get()));
    const choice = page.getByRole("button", { name: "Add to album", exact: true });
    const chooser = page.getByRole("dialog", { name: "Add to album", exact: true });
    await expect.element(choice).toBeEnabled();
    const retiredChoice = id("Add to album");
    await itemButton.click();
    await expect.element(emptySelection).toBeVisible();
    await itemButton.click();
    await expect.element(itemButton).toHaveAttribute("aria-pressed", "true");
    expect(bridge?.perform(retiredChoice)).toBe("refused");

    const pendingAlbums = Promise.withResolvers<void>();
    const originalAlbums = world.photos.albumList;
    const originalChange = world.photos.changeAlbum;
    let beforeLateRead: Awaited<ReturnType<typeof privateAlbum>>;
    let delivered = false;
    let albumWrites = 0;
    let albumReads = 0;
    world.photos.changeAlbum = () => { albumWrites += 1; return Promise.reject(new Error("The chooser never changes an album")); };
    try {
      await pressOffered("Add to album");
      await expect.element(chooser.getByRole("button", { name: "Private empty album", exact: true })).toBeVisible();
      const chooserOffer = offer();
      expect(chooserOffer).toMatchObject({ view: "photos", layer: "photos-add-to-album", controls: [
        { role: "button", label: "Cancel", id: expect.any(String) as unknown },
      ] });
      expect(JSON.stringify(chooserOffer)).not.toMatch(/Private empty album|Outdoor walks|New album|Camera\.jpg|Clip\.mp4/u);
      const oldCancel = chooserOffer?.controls[0]?.id ?? "";
      await chooser.getByRole("button", { name: "Cancel", exact: true }).click();
      await expect.element(chooser).not.toBeInTheDocument();
      beforeLateRead = await privateAlbum();
      world.photos.albumList = async () => {
        albumReads += 1;
        await pendingAlbums.promise;
        return { get items() {
          delivered = true;
          return world.photos.albums.map((album) => album.id === "album-empty" ? { ...album, name: "Retired album result" } : album);
        } };
      };
      await pressOffered("Add to album");
      await expect.element(chooser).toBeVisible();
      await expect.poll(() => albumReads).toBe(1);
      await expect.element(chooser.getByText("Loading albums…", { exact: true })).toBeVisible();
      await expect.element(chooser.getByRole("button", { name: "Private empty album", exact: true })).not.toBeInTheDocument();
      expect(bridge?.perform(oldCancel)).toBe("refused");
      await pressOffered("Cancel");
      await expect.element(chooser).not.toBeInTheDocument();
      await expect.element(choice).toBeEnabled();
      await expect.element(itemButton).toHaveAttribute("aria-pressed", "true");
      expect(grid()).toBe(parent);
      const afterChoice = await runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get()));
      expect([afterChoice.tab, afterChoice.album, afterChoice.library.ticket, afterChoice.rows, afterChoice.selected, afterChoice.shelf.dialog])
        .toEqual([selectedGrid.tab, selectedGrid.album, selectedGrid.library.ticket, selectedGrid.rows, selectedGrid.selected, "NoDialog"]);
      await pressOffered("Cancel selection");
      await expect.element(cancel).not.toBeInTheDocument();
      await expect.element(itemButton).not.toHaveAttribute("aria-pressed");
    } finally {
      pendingAlbums.resolve();
      if (originalAlbums === undefined) delete world.photos.albumList;
      else world.photos.albumList = originalAlbums;
      if (originalChange === undefined) delete world.photos.changeAlbum;
      else world.photos.changeAlbum = originalChange;
    }
    await expect.poll(() => delivered).toBe(true);
    expect(beforeLateRead?.title).toBe("Private empty album");
    expect(await privateAlbum()).toBe(beforeLateRead);
    const afterLeave = await runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get()));
    expect([afterLeave.tab, afterLeave.album, afterLeave.library.ticket, afterLeave.rows, afterLeave.selected, afterLeave.selecting, albumWrites, world.photos.albums])
      .toEqual([current.tab, current.album, current.library.ticket, current.rows, [], false, 0, albums]);

    await pressOffered("Photos tools");
    await pressOffered("Select");
    await expect.element(emptySelection).toBeVisible();
    expect(bridge?.perform(retiredCancel)).toBe("refused");
    expect(await privateAlbum()).toBe(beforeLateRead);
    const emptyCancel = id("Cancel selection");
    await itemButton.click();
    await expect.element(page.getByRole("heading", { name: "1 selected", exact: true })).toBeVisible();
    await itemButton.click();
    await expect.element(emptySelection).toBeVisible();
    expect(bridge?.perform(emptyCancel)).toBe("refused");
    await pressOffered("Cancel selection");
    await expect.element(emptySelection).not.toBeInTheDocument();
    await expect.element(itemButton).toBeVisible();
    const restored = await runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get()));
    expect(grid()).toBe(parent);
    expect([restored.tab, restored.album, restored.library.ticket, restored.rows, world.photos.readCount, world.photos.saves, world.photos.rows])
      .toEqual([current.tab, current.album, current.library.ticket, current.rows, reads, [], originals]);
  };
  await selectionRoundTrip("Camera.jpg");
  const openFirstMedia = "Open media in position 1";
  const openSecondMedia = "Open media in position 2";
  const libraryControls = () => offer()?.controls.map(({ label, role, id: handle }) => [label, role, handle !== undefined]);
  await expect.poll(libraryControls).toEqual([
    ["Photos tools", "button", true], ["Library", "tab", false], ["Albums", "tab", true],
    [openFirstMedia, "button", true], [openSecondMedia, "button", true], ["Open media in position 3", "button", true],
  ]);
  const library = seeScreen(document);
  const libraryRead = bridge?.read();
  expect(libraryRead?.offer?.controls.filter(({ role, value }) => role === "tab" && value !== undefined))
    .toEqual([{ role: "tab", label: "Library", value: "selected" }]);
  expect(JSON.stringify([libraryRead, library?.text, library?.controls.map(({ control }) => control)]))
    .not.toMatch(/Camera\.jpg|Clip\.mp4|Original\.jpg|data:image|external_primary|blob:/u);
  const libraryGrid = grid();
  const clipTile = page.getByRole("button", { name: "Clip.mp4", exact: true });
  const scrollport = clipTile.element().closest("[data-alpha-app-scroll='photos']");
  if (!scrollport) throw new Error("The Library needs its scrolling grid");
  try {
    const lastTile = page.getByRole("button", { name: "Original.jpg", exact: true }).element();
    const { top, height } = lastTile.getBoundingClientRect();
    await page.viewport(560, Math.ceil(top + height / 2));
    scrollport.scrollTop = 0;
    await expect.poll(() => seenOf(clipTile.element())).toEqual(box(clipTile.element()));
    await expect.poll(() => id(openFirstMedia)).not.toBe("");
    const beforeScroll = id(openFirstMedia);
    scrollport.scrollTop = 12;
    await expect.poll(() => {
      const tile = clipTile.element();
      const { left, top, width } = tile.getBoundingClientRect();
      return seenOf(tile).height === box(tile).height && Boolean(document.elementFromPoint(left + width / 2, top + 2)?.closest("header"));
    }).toBe(true);
    expect(bridge?.perform(beforeScroll)).toBe("refused");
    expect(id(openFirstMedia)).toBe("");
    expect(viewer()).toBeNull();
  } finally {
    scrollport.scrollTop = 0;
    await page.viewport(560, 915);
  }
  const openCameraPhoto = async (position: string, source: ReturnType<typeof grid>) => {
    await expect.poll(() => id(position)).not.toBe("");
    const photoRead = Promise.withResolvers<void>();
    world.photos.readGate = photoRead.promise;
    const photoHandle = id(position);
    try {
      expect(bridge?.perform(photoHandle)).toBe("pending");
      await until(alpha, runtime, Viewer, (state) => state.read.status === "Loading" && state.kind === "Still");
      expect(bridge?.status(photoHandle)).toBe("pending");
    } finally {
      delete world.photos.readGate;
      photoRead.resolve();
    }
    await expect.poll(() => bridge?.status(photoHandle)).toBe("applied");
    const mountedPhoto = viewer()?.querySelector<HTMLImageElement>("img[alt='Camera.jpg']");
    expect([mountedPhoto?.currentSrc, mountedPhoto?.naturalWidth, mountedPhoto?.naturalHeight])
      .toEqual([original, originalCanvas.width, originalCanvas.height]);
    expect(offer()).toMatchObject({ view: "photos", layer: "photos-still-viewer" });
    expect(JSON.stringify(bridge?.read())).not.toMatch(/Camera\.jpg|Clip\.mp4|data:image/u);
    await goBack();
    await expect.element(page.getByRole("button", { name: "Camera.jpg", exact: true })).toBeVisible();
    expect(grid()).toBe(source);
    expect(bridge?.perform(photoHandle)).toBe("refused");
  };
  await openCameraPhoto(openSecondMedia, libraryGrid);
  await expect.element(page.getByRole("tab", { name: "Library", exact: true })).toHaveAttribute("aria-selected", "true");
  await pressOffered("Albums");
  const album = page.getByRole("button", { name: "Outdoor walks", exact: true });
  await expect.element(album).toBeVisible();
  const favoritesCards = page.getByRole("button", { name: "Favorites", exact: true });
  await expect.poll(() => favoritesCards.elements().length).toBe(2);
  const standardAlbums = bridge?.read();
  expect(standardAlbums?.offer).toMatchObject({ view: "photos", layer: "photos-sections" });
  expect(standardAlbums?.offer?.controls.filter(({ role, value }) => role === "tab" && value !== undefined))
    .toEqual([{ role: "tab", label: "Albums", value: "selected" }]);
  expect(standardAlbums?.offer?.controls.filter(({ label }) => label.startsWith("Open "))
    .map(({ label, role, id: handle, ...metadata }) => [label, role, typeof handle, metadata]).toSorted()).toEqual([
    ["Open Camera album", "button", "string", {}],
    ["Open Favorites album", "button", "string", {}],
    ["Open Videos album", "button", "string", {}],
  ]);
  expect(standardAlbums?.reviewOffer).toBeUndefined();
  expect(JSON.stringify(standardAlbums)).not.toMatch(/Outdoor walks|Private empty album|private-album-also-called-favorites|Camera\.jpg|Clip\.mp4|data:image|memberIds/u);

  const videoAlbum = page.getByRole("button", { name: "Videos", exact: true });
  const wholeVideoAlbum = id("Open Videos album");
  expect(wholeVideoAlbum).not.toBe("");
  const clippedHeight = Math.round(videoAlbum.element().getBoundingClientRect().bottom) - 10;
  await page.viewport(560, clippedHeight);
  try {
    await expect.poll(() => {
      const { top, bottom } = videoAlbum.element().getBoundingClientRect();
      return top < window.innerHeight && bottom > window.innerHeight;
    }).toBe(true);
    expect(bridge?.perform(wholeVideoAlbum)).toBe("refused");
    expect(id("Open Videos album")).toBe("");
  } finally {
    await page.viewport(560, 915);
  }

  await expect.poll(() => id("Open Favorites album")).not.toBe("");
  const openFavorites = id("Open Favorites album");
  const favoriteRead = Promise.withResolvers<void>();
  const albumRecords = structuredClone(world.photos.albums);
  const photoRecords = structuredClone(world.photos.rows);
  const priorSaves = structuredClone(world.photos.saves);
  const favoritePhoto = page.getByRole("button", { name: "Camera.jpg", exact: true });
  const customAlbumPhoto = page.getByRole("button", { name: "Clip.mp4", exact: true });
  world.photos.listGate = () => favoriteRead.promise;
  try {
    expect(bridge?.perform(openFavorites)).toBe("pending");
    await expect.element(page.getByRole("status", { name: "Loading photos", exact: true })).toBeVisible();
    await expect.element(favoritePhoto).not.toBeInTheDocument();
    expect(bridge?.status(openFavorites)).toBe("pending");
  } finally {
    favoriteRead.resolve();
    delete world.photos.listGate;
  }
  await expect.poll(() => bridge?.status(openFavorites)).toBe("applied");
  await expect.element(page.getByRole("heading", { name: "Favorites", exact: true })).toBeVisible();
  await expect.element(favoritePhoto).toBeVisible();
  await expect.element(customAlbumPhoto).not.toBeInTheDocument();
  expect(offer()).toMatchObject({ view: "photos", layer: "photos-album-grid" });
  await expect.poll(() => id(openFirstMedia)).not.toBe("");
  const favoritesGrid = grid();
  const favoriteMedia = id(openFirstMedia);
  const drawn = seeScreen(document);
  expect(drawn?.controls.some(({ control }) => control.label === openFirstMedia)).toBe(true);
  expect(JSON.stringify([bridge?.read(), drawn?.text, drawn?.controls.map(({ control }) => control)]))
    .not.toMatch(/Camera\.jpg|Clip\.mp4|data:image/u);

  const favoriteTileBottom = favoritePhoto.element().getBoundingClientRect().bottom;
  try {
    await page.viewport(560, Math.round(favoriteTileBottom) - 12);
    await expect.poll(() => id(openFirstMedia)).toBe("");
    expect(bridge?.perform(favoriteMedia)).toBe("refused");
  } finally {
    await page.viewport(560, 915);
  }

  await openCameraPhoto(openFirstMedia, favoritesGrid);
  await pressOffered("Back to albums");
  await expect.element(page.getByRole("tab", { name: "Albums", exact: true })).toHaveAttribute("aria-selected", "true");
  await expect.poll(() => favoritesCards.elements().length).toBe(2);
  expect([world.photos.albums, world.photos.saves, world.photos.rows]).toEqual([albumRecords, priorSaves, photoRecords]);

  const onlyFavorite = world.photos.rows.find(({ name, favorite }) => name === "Camera.jpg" && favorite === true);
  if (!onlyFavorite) throw new Error("The synthetic library needs its favorite photo");
  const changeFixtureFavorite = async (favorite: boolean) => {
    const before = await runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get()));
    onlyFavorite.favorite = favorite;
    world.photos.changed();
    await until(alpha, runtime, Library, (state) => state.library.ticket > before.library.ticket && state.library.status === "Loaded");
  };
  try {
    await changeFixtureFavorite(false);
    await expect.poll(() => favoritesCards.elements().length).toBe(2);
    const openEmptyFavorites = id("Open Favorites album");
    expect(openEmptyFavorites).not.toBe("");
    const emptyRead = Promise.withResolvers<void>();
    world.photos.listGate = () => emptyRead.promise;
    try {
      expect(bridge?.perform(openEmptyFavorites)).toBe("pending");
      await expect.element(page.getByRole("status", { name: "Loading photos", exact: true })).toBeVisible();
      expect(bridge?.status(openEmptyFavorites)).toBe("pending");
    } finally {
      emptyRead.resolve();
      delete world.photos.listGate;
    }

    const noPhotos = page.getByText("No photos", { exact: true });
    await expect.element(noPhotos).toBeVisible();
    await Promise.all(grid()?.getAnimations().map((animation) => animation.finished) ?? []);
    const emptyPanel = noPhotos.element().closest("[data-alpha-photos-empty]");
    if (!emptyPanel) throw new Error("The empty result must be drawn in the album");
    const messageBottom = noPhotos.element().getBoundingClientRect().bottom;
    const panelBottom = emptyPanel.getBoundingClientRect().bottom;
    await page.viewport(560, Math.floor((messageBottom + panelBottom) / 2));
    await expect.poll(() => {
      const message = noPhotos.element();
      const viewportBottom = window.innerHeight;
      const { top, bottom } = message.getBoundingClientRect();
      return top >= 0 && bottom <= viewportBottom && seenOf(message).height === box(message).height
        && emptyPanel.getBoundingClientRect().bottom > viewportBottom;
    }).toBe(true);
    await expect.poll(() => bridge?.status(openEmptyFavorites)).toBe("applied");
    await expect.element(page.getByRole("heading", { name: "Favorites", exact: true })).toBeVisible();
    await expect.element(favoritePhoto).not.toBeInTheDocument();
    await pressOffered("Back to albums");
    await expect.element(page.getByRole("tab", { name: "Albums", exact: true })).toHaveAttribute("aria-selected", "true");
  } finally {
    await page.viewport(560, 915);
    await changeFixtureFavorite(true);
  }
  expect([world.photos.albums, world.photos.saves, world.photos.rows]).toEqual([albumRecords, priorSaves, photoRecords]);

  const staleFavorite = id("Open Favorites album");
  expect(staleFavorite).not.toBe("");
  await album.click();
  await until(alpha, runtime, Library, (state) => state.album !== 0 && state.library.status === "Loaded");
  expect(bridge?.perform(staleFavorite)).toBe("refused");
  await expect.element(customAlbumPhoto).toBeVisible();
  const origin = await runtime.runPromise(Library.use((machine) => machine.get()));
  await expect.poll(() => id(openFirstMedia)).not.toBe("");
  await pressOffered(openFirstMedia);
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded" && state.kind === "Clip");
  const mountedClip = viewer()?.querySelector("video");
  expect(mountedClip?.currentSrc).toBe(clip);
  expect(mountedClip?.videoWidth).toBeGreaterThan(0);
  expect([mountedClip?.paused, mountedClip?.currentTime]).toEqual([true, 0]);
  await readInfo("Video info", "Clip.mp4", "photos-video-info");
  await visitActions();
  await goBack();
  const returned = await runtime.runPromise(Library.use((machine) => machine.get()));
  expect([returned.tab, returned.album, world.photos.saves, world.photos.rows]).toEqual(["Albums", origin.album, [], originals]);
  await expect.element(page.getByRole("button", { name: "Clip.mp4", exact: true })).toBeVisible();
  const albumRead = bridge?.read();
  const albumBack = { label: "Back to albums", role: "button", id: expect.any(String) as unknown };
  await expect.element(page.getByRole("button", { name: albumBack.label, exact: true })).toBeEnabled();
  expect(albumRead?.offer).toMatchObject({ view: "photos", layer: "photos-album-grid", controls: [
    albumBack, { label: "Photos tools", role: "button", id: expect.any(String) as unknown },
    { label: openFirstMedia, role: "button", id: expect.any(String) as unknown },
  ] });
  expect(JSON.stringify(albumRead)).not.toMatch(/Outdoor walks|Clip\.mp4|Camera\.jpg/u);
  expect(albumRead?.reviewOffer).toBeUndefined();
  await selectionRoundTrip("Clip.mp4", true);
  const retired = id(albumBack.label);
  const loadingAlbums = Promise.withResolvers<void>();
  const newAlbumTitle = "Fresh private album";
  const newAlbumCard = page.getByRole("button", { name: newAlbumTitle, exact: true });
  const oldGrid = grid();
  world.photos.albumList = async () => {
    await loadingAlbums.promise;
    return { items: [{ id: "fresh-private-album", name: newAlbumTitle, revision: "1", count: 0, memberIds: [] }, ...world.photos.albums] };
  };
  try {
    expect(bridge?.perform(retired)).toBe("pending");
    const pressed = performance.now();
    await until(alpha, runtime, Library, (state) => state.album === 0 && state.library.status === "Loading");
    await expect.element(newAlbumCard).not.toBeInTheDocument();
    await expect.poll(() => performance.now() - pressed, { timeout: 2_500 }).toBeGreaterThan(1_250);
    expect(bridge?.status(retired)).toBe("pending");
  } finally {
    loadingAlbums.resolve();
    world.photos.albumList = undefined;
  }
  await expect.poll(() => bridge?.status(retired)).toBe("applied");
  await expect.element(newAlbumCard).toBeVisible();
  expect(oldGrid?.isConnected).toBe(false);
  expect(JSON.stringify(bridge?.read())).not.toMatch(/Fresh private album|fresh-private-album/u);
  await expect.element(album).toBeVisible();
  await expect.element(page.getByRole("tab", { name: "Albums", exact: true })).toHaveAttribute("aria-selected", "true");
  await press("Private empty album");
  await expect.element(page.getByText("No photos", { exact: true })).toBeVisible();
  expect(offer()).toMatchObject({ view: "photos", layer: "photos-album-grid", controls: [
    albumBack, { label: "Photos tools", role: "button", id: expect.any(String) as unknown },
  ] });
  expect(JSON.stringify(offer())).not.toContain("Private empty album");
  expect(bridge?.perform(retired)).toBe("refused");
  const emptyGrid = grid();
  await pressOffered("Photos tools");
  expect(offer()).toMatchObject({ view: "photos", layer: "photos-album-tools",
    controls: [{ label: "Rename album", role: "button", id: expect.any(String) as unknown }] });
  await pressOffered("Rename album");
  await expect.element(page.getByRole("textbox", { name: "Album name", exact: true })).toHaveValue("Private empty album");
  await pressOffered("Cancel");
  await expect.element(page.getByText("No photos", { exact: true })).toBeVisible();
  expect(grid()).toBe(emptyGrid);
  await pressOffered(albumBack.label);
  await expect.element(album).toBeVisible();
  const albums = await runtime.runPromise(Library.use((machine) => machine.get()));
  expect([albums.tab, albums.album, albums.library.status, world.photos.saves, world.photos.rows]).toEqual(["Albums", 0, "Loaded", [], originals]);

  const albumList = grid();
  const tools = page.getByRole("button", { name: "Photos tools", exact: true });
  const newAlbum = page.getByRole("menuitem", { name: "New album", exact: true });
  const albumDraft = page.getByRole("dialog", { name: "New album", exact: true });
  const albumName = albumDraft.getByRole("textbox", { name: "Album name", exact: true });
  const providerBefore = structuredClone(world.photos.albums);
  await expect.element(tools).toBeEnabled();
  await pressOffered("Photos tools");
  await expect.element(newAlbum).toBeVisible();
  expect(offer()).toMatchObject({ view: "photos", layer: "photos-albums-tools", controls: [{ label: "New album", role: "button" }] });
  await pressOffered("New album");
  await expect.element(albumName).toBeVisible();
  const now = performance.now.bind(performance);
  let elapsed = 0;
  const clock = vi.spyOn(performance, "now").mockImplementation(() => now() + elapsed);
  try {
    const expired = id("Album name");
    elapsed = 180_000;
    expect(bridge?.perform(expired, "Expired collection")).toBe("refused");
    expect(albumName.element()).toHaveProperty("value", "");
    const original = id("Album name");
    elapsed += 127_600;
    expect(bridge?.perform(original, "Weekend walks & tea")).toBe("applied");
    expect(bridge?.perform(original, "Replay name")).toBe("refused");
  } finally {
    clock.mockRestore();
  }
  await expect.element(albumName).toHaveValue("Weekend walks & tea");
  const filled = offer();
  expect(filled).toMatchObject({ view: "photos", layer: "photos-new-album" });
  expect(filled?.controls.map(({ label, role }) => [label, role]).toSorted()).toEqual([["Album name", "field"], ["Cancel", "button"]]);
  expect(JSON.stringify(filled)).not.toMatch(/Weekend walks|Outdoor walks|Private empty album/u);
  const editedName = id("Album name");
  await albumName.fill("Owner collection");
  expect(bridge?.perform(editedName, "Superseded name")).toBe("refused");
  expect(bridge?.perform(id("Album name"), "A".repeat(81))).toBe("refused");
  expect(bridge?.perform(id("Album name"), "Line one\nLine two")).toBe("refused");
  await expect.element(albumName).toHaveValue("Owner collection");
  const staleName = id("Album name");
  await pressOffered("Cancel");
  await expect.element(albumDraft).not.toBeInTheDocument();
  await expect.element(album).toBeVisible();
  expect(grid()).toBe(albumList);

  await tools.click();
  await newAlbum.click();
  await expect.element(albumName).toHaveValue("");
  expect(bridge?.perform(staleName, "Old draft")).toBe("refused");
  await pressOffered("Cancel");
  const afterDraft = await runtime.runPromise(Library.use((machine) => machine.get()));
  expect([grid(), afterDraft.tab, afterDraft.album, afterDraft.library.ticket, world.photos.albums, world.photos.saves])
    .toEqual([albumList, "Albums", 0, albums.library.ticket, providerBefore, []]);
  await album.click();
  await until(alpha, runtime, Library, (state) => state.album !== 0 && state.library.status === "Loaded");
  const renameOrigin = grid();
  const beforeRename = await runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get()));
  const renameReads = world.photos.readCount;
  let albumWrites = 0;
  world.photos.changeAlbum = () => {
    albumWrites += 1;
    return Promise.reject(new Error("An album draft cannot write to the provider"));
  };
  const rename = page.getByRole("menuitem", { name: "Rename album", exact: true });
  const renameDraft = page.getByRole("dialog", { name: "Rename album", exact: true });
  const renameName = renameDraft.getByRole("textbox", { name: "Album name", exact: true });
  await pressOffered("Photos tools");
  await expect.element(rename).toBeEnabled();
  const renameMenu = offer();
  await pressOffered("Rename album");
  expect(renameMenu).toMatchObject({ view: "photos", layer: "photos-album-tools",
    controls: [{ label: "Select", role: "button", id: expect.any(String) as unknown }, { label: "Rename album", role: "button", id: expect.any(String) as unknown }] });
  await expect.element(renameName).toHaveValue("Outdoor walks");
  const renamed = offer();
  expect(renamed).toMatchObject({ view: "photos", layer: "photos-rename-album" });
  expect(renamed?.controls.map(({ label, role }) => [label, role]).toSorted()).toEqual([["Album name", "field"], ["Cancel", "button"]]);
  expect(JSON.stringify([renameMenu, renamed])).not.toMatch(/Outdoor walks|album-outdoors|Clip\.mp4|Delete album|Save/u);
  expect(bridge?.perform(id("Album name"), "Sunday walks")).toBe("applied");
  await expect.element(renameName).toHaveValue("Sunday walks");
  expect(JSON.stringify(bridge?.read())).not.toContain("Sunday walks");
  const retiredRename = id("Album name");
  await renameName.fill("Owner draft");
  expect(bridge?.perform(retiredRename, "Earlier draft")).toBe("refused");
  expect(bridge?.perform(id("Album name"), "A".repeat(81))).toBe("refused");
  expect(bridge?.perform(id("Album name"), "One\nTwo")).toBe("refused");
  const staleRename = id("Album name");
  await pressOffered("Cancel");
  await expect.element(renameDraft).not.toBeInTheDocument();
  await expect.element(page.getByRole("heading", { name: "Outdoor walks", exact: true })).toBeVisible();
  expect(grid()).toBe(renameOrigin);

  await pressOffered("Photos tools");
  await pressOffered("Rename album");
  await expect.element(renameName).toHaveValue("Outdoor walks");
  expect(bridge?.perform(staleRename, "Retired name")).toBe("refused");
  await pressOffered("Cancel");
  await expect.element(renameDraft).not.toBeInTheDocument();
  expect(grid()).toBe(renameOrigin);
  const afterRename = await runtime.runPromise(Effect.flatMap(Library, (machine) => machine.get()));
  expect([afterRename.album, afterRename.library.ticket, afterRename.revision, afterRename.rows, world.photos.readCount, albumWrites, world.photos.albums, world.photos.saves])
    .toEqual([beforeRename.album, beforeRename.library.ticket, beforeRename.revision, beforeRename.rows, renameReads, 0, providerBefore, []]);
});

async function openPhotoAssistant(
  world: ReturnType<typeof scene>,
  id: string,
  operation: Parameters<typeof textReview>[2],
  item = "Camera.jpg",
  clip?: string,
) {
  const review = textReview(world.notes.owner, id, operation);
  world.telephony.textReview = review;
  world.ask.metadata = [];
  const { alpha, runtime } = await viewing(item, true, world, clip);
  const asking = assistant.runtime(alpha);
  await setAskFirst(alpha, false);
  await until(alpha, asking, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Photos");
  return { alpha, runtime, asking, review };
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask Alpha inside Photo info (spec/app/photos/viewer.md, "The info sheet opens over the item showing")', async () => {
  const world = { ...scene(), phone: true, image: true };
  const { alpha, review } = await openPhotoAssistant(world, "close-photo-info", { type: "screen_press", label: "Close photo info" });

  const info = page.getByRole("button", { name: "Photo info", exact: true });
  await info.click();
  const sheet = page.getByRole("dialog", { name: "Photo info", exact: true });
  await expect.element(sheet.getByText("Camera.jpg", { exact: true })).toBeVisible();
  const openConversation = sheet.getByRole("button", { name: "Open conversation", exact: true });
  await expect.element(openConversation, { timeout: 3_000 }).toBeVisible();
  await openConversation.click();
  await sheet.getByRole("textbox", { name: "Message Alpha" }).fill("Press Close photo info");
  world.ask.nextReplyChunks = ["Closing the photo details."];
  world.ask.nextActions = () => bindDirect(world, review);
  await sheet.getByRole("button", { name: "Send", exact: true }).click();

  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ operationId: "close-photo-info", outcome: "applied" }) as unknown]);
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "photos", layer: "Photo info", text: expect.stringContaining("Camera.jpg") as unknown, controls: [
    expect.objectContaining({ label: "Close photo info", role: "button" }) as unknown,
  ] } });
  await expect.element(sheet).not.toBeInTheDocument();
  await expect.element(info).toHaveFocus();
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask Alpha to name an album from the viewer (spec/app/photos/index.md, "Story: Change albums from what I am looking at")', async () => {
  const world = { ...scene(), phone: true, image: true };
  world.photos.albums.push({ id: "album-outdoors", name: "Outdoor walks", revision: "1", count: 0, memberIds: [] });
  const albumName = "Weekend photos";
  const { alpha, asking, review } = await openPhotoAssistant(world, "open-album-name", { type: "screen_press", label: "New album" });

  await page.getByRole("button", { name: "Photo actions", exact: true }).click();
  await page.getByRole("menuitem", { name: "Add to album", exact: true }).click();
  const chooser = page.getByRole("dialog", { name: "Add to album", exact: true });
  const draft = page.getByRole("dialog", { name: "New album", exact: true });
  const name = draft.getByRole("textbox", { name: "Album name", exact: true });
  const send = async (label: "Add to album" | "New album", prompt: string, action: () => readonly unknown[]) => {
    const layer = page.getByRole("dialog", { name: label, exact: true });
    const openConversation = layer.getByRole("button", { name: "Open conversation", exact: true });
    if (openConversation.query() !== null) await openConversation.click();
    await layer.getByRole("textbox", { name: "Message Alpha" }).fill(prompt);
    world.ask.nextReplyChunks = ["I can help with this album."];
    world.ask.nextActions = action;
    await layer.getByRole("button", { name: "Send", exact: true }).click();
  };
  const propose = (id: string, operation: Parameters<typeof proposeDirect>[3]) => proposeDirect(world, review, id, operation);
  await expect.element(chooser.getByRole("button", { name: "Outdoor walks", exact: true })).toBeVisible();
  await send("Add to album", "Press New album", () => bindDirect(world, review));
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "open-album-name" }) as unknown]);
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "photos", layer: "Add to album", controls: expect.arrayContaining([
    expect.objectContaining({ label: "Outdoor walks", role: "button", consequence: "outward" }) as unknown,
    expect.objectContaining({ label: "New album", role: "button" }) as unknown,
  ]) as unknown } });

  await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  await expect.element(name).toHaveValue("");
  await send("New album", `Fill Album name with ${albumName}`, propose("fill-album-name", { type: "screen_fill", label: "Album name", value: albumName }));
  await deviceReceipts(alpha, review).toEqual([
    expect.objectContaining({ outcome: "applied", operationId: "open-album-name" }) as unknown,
    expect.objectContaining({ outcome: "applied", operationId: "fill-album-name" }) as unknown,
  ]);
  await expect.element(name).toHaveValue(albumName);
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "photos", layer: "New album", controls: expect.arrayContaining([
    expect.objectContaining({ label: "Album name", role: "field" }) as unknown,
    expect.objectContaining({ label: "Save", role: "button", consequence: "outward" }) as unknown,
  ]) as unknown } });
  expect(world.ask.metadata?.at(-1)).not.toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Outdoor walks" }) as unknown]) as unknown);

  await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  await send("New album", "Press Save", propose("review-new-album", { type: "screen_press", label: "Save" }));
  const approve = draft.getByRole("button", { name: "Approve", exact: true });
  await expect.element(approve).toBeVisible();
  await expect.element(draft.getByText(`Album name: ${albumName}`, { exact: false })).toBeVisible();
  await draft.getByRole("button", { name: "Decline", exact: true }).click();
  await expect.element(approve).not.toBeInTheDocument();
  await expect.element(name).toHaveValue(albumName);
  expect(world.photos.albums.map(({ name, count }) => [name, count])).toEqual([["Outdoor walks", 0]]);
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask Alpha to seek a paused video with its controls showing (spec/app/photos/viewer.md, "A video plays and pauses, and its position stays within it, or within the part kept while it is trimmed")', async () => {
  const world = { ...scene(), phone: true, image: true };
  const clip = new URL("./fakes/img/clip.webm", import.meta.url).href;
  const fill = { type: "screen_fill", label: "Video position", value: "1.2" } as const;
  const { alpha, runtime, asking, review } = await openPhotoAssistant(world, "seek-video", fill, "Clip.mp4", clip);
  const player = document.querySelector("video");
  if (!player) throw new Error("The video needs its mounted player");
  const screen = () => screenShown("photos", 1, false, true, false);
  const prompt = "Fill Video position with 1.2";
  const visit = () => screenVisit(screen(), prompt);
  await expect.poll(() => screenRunNow(fill, false, visit())).toBe("ControlRunsNow");
  const first = visit();
  page.getByRole("group", { name: /^Video\. Tap/u }).element().focus();
  await userEvent.keyboard("{Enter}");
  await until(alpha, runtime, Viewer, (state) => !state.chrome);
  await expect.poll(() => screenRunNow(fill, false, first)).toBe("ControlNotRun");
  const visible = screen()?.description.controls.map(({ label }) => label);
  expect(visible).toContain("Play video");
  expect(visible?.filter((label) => ["Video position", "Edit video", "Mute video", "Back from photo"].includes(label))).toEqual([]);
  await userEvent.keyboard("{Enter}");
  await until(alpha, runtime, Viewer, (state) => state.chrome);
  await expect.poll(() => screenRunNow(fill, false, visit())).toBe("ControlRunsNow");
  expect(screenRunNow(fill, false, first)).toBe("ControlNotRun");

  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  await dock.getByRole("button", { name: "Open conversation", exact: true }).click();
  const seek = async (words: string, actions: () => readonly unknown[]) => {
    world.ask.nextReplyChunks = ["Checking the video position."];
    world.ask.nextActions = actions;
    await dock.getByRole("textbox", { name: "Message Alpha" }).fill(words);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  };
  await seek(prompt, () => bindDirect(world, review));
  const applied = expect.objectContaining({ operationId: "seek-video", outcome: "applied" }) as unknown;
  await deviceReceipts(alpha, review).toEqual([applied]);
  await until(alpha, runtime, Viewer, (state) => state.position === 12 && !state.playing);
  expect([document.querySelector("video"), player.paused, player.seeking]).toEqual([player, true, false]);
  expect(player.currentTime).toBeCloseTo(1.2, 2);
  await seek("Fill Video position with 8", proposeDirect(world, review, "past-end", { ...fill, value: "8" }));
  await deviceReceipts(alpha, review).toEqual([applied, expect.objectContaining({ operationId: "past-end", outcome: "failed", code: NOT_DISPATCHED }) as unknown]);
  expect(player.currentTime).toBeCloseTo(1.2, 2);
});

function holdRotation(original: HTMLVideoElement) {
  const originalStyle = original.style;
  let heldTransform: string | undefined;
  const delayedStyle = vi.spyOn(original, "style", "get").mockReturnValue(new Proxy(originalStyle, {
    get(style, name): unknown {
      const property: unknown = Reflect.get(style, name);
      return typeof property === "function" ? property.bind(style) : property;
    },
    set(style, name, value: unknown) {
      if (name === "transform" && typeof value === "string") {
        heldTransform = value;
        return true;
      }
      return Reflect.set(style, name, value);
    },
  }));
  onTestFinished(() => delayedStyle.mockRestore());
  return {
    async pending() {
      await expect.poll(() => heldTransform).toContain("rotate(90deg)");
      expect(originalStyle.transform).toContain("rotate(0deg)");
    },
    publish() {
      delayedStyle.mockRestore();
      if (heldTransform === undefined) throw new Error("The rotation preview never reached the player");
      originalStyle.transform = heldTransform;
    },
  };
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask Alpha to trim the open video (spec/app/photos/viewer.md, "Story: Edit a photo or trim a video")', async () => {
  const world = { ...scene(), phone: true, image: true };
  world.photos.beginVideoEdit = () => Promise.resolve({ sessionId: "clip-editor", operationId: "clip-editor", duration: 5, width: 480, height: 320 });
  let saved = 0;
  world.photos.saveVideoEdit = () => { saved += 1; return Promise.reject(new Error("The clip should wait for approval")); };
  const clip = new URL("./fakes/img/clip.webm", import.meta.url).href;
  const { alpha, runtime, asking, review } = await openPhotoAssistant(world, "rotate-visible-clip", { type: "screen_press", label: "Rotate video" }, "Clip.mp4", clip);
  await page.getByRole("button", { name: "Edit video", exact: true }).click();
  await expect.element(page.getByRole("button", { name: "Rotate video", exact: true })).toBeEnabled();
  const start = page.getByRole("slider", { name: "Start seconds", exact: true });
  const end = page.getByRole("slider", { name: "End seconds", exact: true });
  start.element().focus();
  await userEvent.keyboard("{ArrowRight}");
  await expect.element(start).toHaveAttribute("aria-valuenow", "0.1");

  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  await dock.getByRole("button", { name: "Open conversation", exact: true }).click();
  const send = async (prompt: string, action: () => readonly unknown[], afterSend?: () => Promise<void>) => {
    world.ask.nextReplyChunks = ["I can work on the open clip."];
    world.ask.nextActions = action;
    await dock.getByRole("textbox", { name: "Message Alpha" }).fill(prompt);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await afterSend?.();
    await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  };
  const propose = (id: string, operation: Parameters<typeof proposeDirect>[3]) => proposeDirect(world, review, id, operation);
  const fills = async (label: string, value: string, id: string, applied: boolean, afterSend?: () => Promise<void>) => {
    await send(`Fill ${label} with ${value}`, propose(id, { type: "screen_fill", label, value }), afterSend);
    await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({
      operationId: id, ...(applied ? { outcome: "applied" } : { outcome: "failed", code: NOT_DISPATCHED }),
    }) as unknown]) as unknown);
  };

  const player = document.querySelector("video");
  if (!player) throw new Error("The launcher trim needs its mounted player");
  const rotation = holdRotation(player);
  await send("Press Rotate video", () => bindDirect(world, review), async () => {
    await rotation.pending();
    await later(alpha, 300);
    expect(review.receipts).toEqual([]);
    rotation.publish();
  });
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ operationId: "rotate-visible-clip", outcome: "applied" }) as unknown]);
  await until(alpha, runtime, Viewer, (state) => state.edit.turns === 1);
  expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "photos", text: expect.stringContaining("Edit video") as unknown, controls: expect.arrayContaining([
    expect.objectContaining({ label: "Start seconds", role: "field" }) as unknown,
    expect.objectContaining({ label: "End seconds", role: "field" }) as unknown,
    expect.objectContaining({ label: "Rotate video", role: "button" }) as unknown,
  ]) as unknown } });
  expect(world.ask.metadata?.at(-1)).not.toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Photo actions" }) as unknown]) as unknown);

  expect(document.querySelector("video")).toBe(player);
  expect(player.style.transform).toContain("rotate(90deg)");
  await expect.poll(() => player.seeking).toBe(false);
  const heldSeeks: number[] = [];
  const writeTime = vi.spyOn(player, "currentTime", "set").mockImplementation((seconds) => { heldSeeks.push(seconds); });
  const seeking = vi.spyOn(player, "seeking", "get").mockImplementation(() => heldSeeks.length > 0);
  try {
    await fills("Start seconds", "1.2", "trim-clip-start", true, async () => {
      await expect.element(start).toHaveAttribute("aria-valuenow", "1.2");
      await expect.poll(() => heldSeeks).toEqual([1.2]);
      await later(alpha, 300);
      expect(review.receipts).not.toEqual(expect.arrayContaining([
        expect.objectContaining({ operationId: "trim-clip-start" }) as unknown,
      ]));
      seeking.mockRestore();
      writeTime.mockRestore();
      player.currentTime = 1.2;
      await expect.poll(() => player.seeking).toBe(false);
    });
  } finally {
    seeking.mockRestore();
    writeTime.mockRestore();
  }
  await expect.element(start).toHaveAttribute("aria-valuenow", "1.2");
  expect([document.querySelector("video"), player.paused]).toEqual([player, true]);
  expect(player.currentTime).toBeCloseTo(1.2, 2);
  await fills("End seconds", "0.5", "refuse-crossed-trim", false);
  await expect.element(end).toHaveAttribute("aria-valuenow", "5");
  await fills("End seconds", "3.7", "trim-clip-end", true);
  await expect.element(end).toHaveAttribute("aria-valuenow", "3.7");

  await send("Press Save video copy", propose("review-save-clip", { type: "screen_press", label: "Save video copy" }));
  const approve = dock.getByRole("button", { name: "Approve", exact: true });
  await expect.element(approve).toBeVisible();
  await expect.element(dock.getByText("Start seconds: 1.2 seconds", { exact: false })).toBeVisible();
  await dock.getByRole("button", { name: "Decline", exact: true }).click();
  await expect.element(approve).not.toBeInTheDocument();
  expect(saved).toBe(0);
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Open, rotate and trim a clip in standalone Photos (spec/app/photos/viewer.md, "Story: Look at a photo or video"; spec/app/photos/viewer.md, "Story: Edit a photo or trim a video")', async () => {
  await page.viewport(412, 915);
  const world = { ...scene(), phone: true };
  clipIn(world, new URL("./fakes/img/clip.webm", import.meta.url).href);
  const editing = Promise.withResolvers<void>();
  const late = Promise.withResolvers<void>();
  const requested = Promise.withResolvers<void>();
  let opening = late.promise;
  world.photos.beginVideoEdit = async () => {
    requested.resolve();
    await opening;
    return { sessionId: "suite-clip", operationId: "suite-clip", duration: 5, width: 480, height: 320 };
  };
  const released: Array<string | undefined> = [];
  world.photos.cancelVideoEdit = (session) => { released.push(session?.sessionId); return Promise.resolve(); };
  let saved = 0;
  world.photos.saveVideoEdit = () => { saved += 1; return Promise.reject(new Error("The editor has no Ask Alpha save route")); };
  const { alpha } = await openOver(fakeWorld(world), only("view:Photos", "notice"), { world, surface: { mode: "app", view: "Photos" } });
  const runtime = photosArea.runtime(alpha);
  await page.getByRole("button", { name: "Allow access", exact: true }).click();
  await page.getByRole("button", { name: "Clip.mp4", exact: true }).click();
  const edit = page.getByRole("button", { name: "Edit video", exact: true });
  await expect.element(edit).toBeEnabled();

  const host: Window & { alphaSuiteScreen?: SuiteWebScreenBridge } = window;
  const bridge = host.alphaSuiteScreen;
  const offer = () => bridge?.read()?.offer;
  const offeredId = (label: string) => offer()?.controls.find((control) => control.label === label)?.id;
  const apply = async (label: string, value?: string) => {
    await expect.poll(() => offeredId(label), { message: label }).toBeDefined();
    const id = offeredId(label) ?? "";
    const outcome = bridge?.perform(id, value);
    await expect.poll(() => outcome === "pending" ? bridge?.status(id) : outcome).toBe("applied");
    return id;
  };
  await expect.poll(() => offeredId("Play video")).toBeTypeOf("string");
  expect(offer()).toMatchObject({ view: "photos", layer: "photos-clip-viewer", controls: [
    { label: "Back from photo", role: "button", id: expect.any(String) as unknown },
    { label: "Photo actions", role: "button", id: expect.any(String) as unknown },
    { label: "Play video", role: "button", id: expect.any(String) as unknown },
    { label: "Video position", role: "field", id: expect.any(String) as unknown },
    { label: "Mute video", role: "toggle", id: expect.any(String) as unknown },
    { label: "Edit video", role: "button", id: expect.any(String) as unknown },
    { label: "Video info", role: "button", id: expect.any(String) as unknown },
  ] });
  expect(offer()?.controls.find(({ label }) => label === "Mute video")).toEqual({
    label: "Mute video", role: "toggle", id: expect.any(String) as unknown,
  });
  expect(offer()?.controls.find(({ label }) => label === "Video position")).toEqual({
    label: "Video position", role: "field", id: expect.any(String) as unknown,
  });
  expect(JSON.stringify(offer())).not.toMatch(/Clip\.mp4|clip\.webm|Replay video|Unmute video|seconds/u);
  const original = document.querySelector("video");
  if (!original) throw new Error("The original Photos player did not mount");
  const before = await runtime.runPromise(Viewer.use((machine) => machine.get()));
  const playedOriginal = offeredId("Play video") ?? "";
  expect([original.currentTime, original.seeking]).toEqual([0, false]);
  let playbackSeeks = 0;
  const recordSeek = () => { playbackSeeks += 1; };
  original.addEventListener("seeking", recordSeek);
  const play = page.getByRole("button", { name: "Play video", exact: true }).element();
  const getAttribute = play.getAttribute.bind(play);
  const lateLabel = vi.spyOn(play, "getAttribute").mockImplementation((name) => name === "aria-label" ? "Play video" : getAttribute(name));
  try {
    expect(bridge?.perform(playedOriginal)).toBe("pending");
    await expect.poll(() => original.currentTime, { timeout: 3_500 }).toBeGreaterThan(0.15);
    expect(original.paused).toBe(false);
    expect(bridge?.status(playedOriginal)).toBe("pending");
  } finally {
    lateLabel.mockRestore();
    original.removeEventListener("seeking", recordSeek);
  }
  await expect.poll(() => bridge?.status(playedOriginal)).toBe("applied");
  expect(playbackSeeks).toBe(0);
  const pause = page.getByRole("button", { name: "Pause video", exact: true });
  await expect.element(pause).toBeEnabled();
  expect(offer()?.controls.some(({ label }) => label === "Video position")).toBe(false);
  const pauseOriginal = offeredId("Pause video") ?? "";
  const playingFrom = original.currentTime;
  expect(original.paused).toBe(false);
  await expect.poll(() => original.currentTime, { timeout: 3_500 }).toBeGreaterThan(playingFrom + 0.15);
  expect(bridge?.perform(pauseOriginal)).toBe("pending");
  await expect.poll(() => bridge?.status(pauseOriginal)).toBe("applied");
  await expect.element(page.getByRole("button", { name: "Play video", exact: true })).toBeEnabled();
  const pausedOriginal = await runtime.runPromise(Viewer.use((machine) => machine.get()));
  expect([document.querySelector("video") === original, original.paused, pausedOriginal.open, pausedOriginal.read.ticket,
    pausedOriginal.revision, pausedOriginal.playing, pausedOriginal.editing, saved])
    .toEqual([true, true, before.open, before.read.ticket, before.revision, false, false, 0]);
  expect(original.currentTime).toBeGreaterThan(playingFrom);
  expect(bridge?.perform(playedOriginal)).toBe("refused");
  expect(bridge?.perform(pauseOriginal)).toBe("refused");

  const positionControl = page.getByRole("slider", { name: "Video position", exact: true });
  const retiredSeek = offeredId("Video position") ?? "";
  expect(retiredSeek).not.toBe("");
  page.getByRole("group", { name: /^Video\. Tap/u }).element().focus();
  await userEvent.keyboard("{Enter}");
  await until(alpha, runtime, Viewer, (state) => !state.chrome);
  await userEvent.keyboard("{Enter}");
  await until(alpha, runtime, Viewer, (state) => state.chrome);
  expect(bridge?.perform(retiredSeek, "1.2")).toBe("refused");
  const stillAt = original.currentTime;
  for (const value of ["1.25", "8"]) {
    expect(bridge?.perform(offeredId("Video position") ?? "", value)).toBe("refused");
    expect(original.currentTime).toBe(stillAt);
  }
  const fillWithDelayedSeek = async (label: "Video position" | "Start seconds" | "End seconds", value: number, slider: typeof positionControl) => {
    await expect.poll(() => original.seeking).toBe(false);
    await expect.poll(() => offeredId(label)).toBeDefined();
    const id = offeredId(label) ?? "";
    const previousTime = original.currentTime;
    const started = performance.now();
    const readbackLimit = 1_200;
    const at = (elapsed: number, read = () => bridge?.status(id)) => {
      const clock = vi.spyOn(performance, "now").mockReturnValue(started + elapsed);
      try {
        return read();
      } finally {
        clock.mockRestore();
      }
    };
    const requestedSeeks: number[] = [];
    const writeTime = vi.spyOn(original, "currentTime", "set").mockImplementation((seconds) => {
      requestedSeeks.push(seconds);
    });
    const seeking = vi.spyOn(original, "seeking", "get").mockImplementation(() => requestedSeeks.length > 0);
    try {
      expect(at(0, () => bridge?.perform(id, String(value))), label).toBe("pending");
      const tenths = Math.round(value * 10);
      await expect.element(slider).toHaveAttribute("aria-valuenow", String(label === "Video position" ? tenths : value));
      await until(alpha, runtime, Viewer, (state) => label === "Video position"
        ? !state.editing && !state.playing && state.position === tenths
        : state.preview.showing && state.preview.shown === state.preview.revision
          && state.edit[label === "Start seconds" ? "start" : "end"] === tenths);
      await expect.poll(() => requestedSeeks).toEqual([value]);
      expect([original.currentTime, original.seeking, original.paused]).toEqual([previousTime, true, true]);
      expect(at(readbackLimit - 2), label).toBe("pending");
    } finally {
      seeking.mockRestore();
      writeTime.mockRestore();
    }
    original.currentTime = value;
    await expect.poll(() => at(readbackLimit - 1), { message: label }).toBe("applied");
    expect(at(readbackLimit), label).toBe("uncertain");
    expect(document.querySelector("video")).toBe(original);
    expect(original.seeking).toBe(false);
    expect(original.currentTime).toBeCloseTo(value, 2);
  };
  await fillWithDelayedSeek("Video position", 1.2, positionControl);
  expect([original.paused, saved]).toEqual([true, 0]);

  const mute = page.getByRole("button", { name: "Mute video", exact: true });
  const unmute = page.getByRole("button", { name: "Unmute video", exact: true });
  const muteAt = original.currentTime;
  const originalSource = original.getAttribute("src");
  const muteSeek = vi.spyOn(original, "currentTime", "set");
  try {
    expect(original.muted).toBe(false);
    const muteId = offeredId("Mute video") ?? "";
    let heldMute: boolean | undefined;
    const muteWrite = vi.spyOn(original, "muted", "set").mockImplementation((muted) => { heldMute = muted; });
    try {
      expect(bridge?.perform(muteId)).toBe("pending");
      await expect.poll(() => heldMute).toBe(true);
      await expect.element(unmute).toHaveAttribute("aria-pressed", "true");
      expect(original.muted).toBe(false);
      expect(bridge?.status(muteId)).toBe("pending");
    } finally {
      muteWrite.mockRestore();
    }
    original.muted = true;
    await expect.poll(() => bridge?.status(muteId)).toBe("applied");
    expect(original.muted).toBe(true);
    const muted = offer();
    expect(muted?.controls.find(({ label }) => label === "Unmute video")).toEqual({
      label: "Unmute video", role: "toggle", id: expect.any(String) as unknown,
    });
    expect(muted?.controls.some(({ label }) => label === "Mute video")).toBe(false);
    await apply("Unmute video");
    await expect.element(mute).toHaveAttribute("aria-pressed", "false");
    expect(original.muted).toBe(false);

    const staleMute = offeredId("Mute video") ?? "";
    expect(staleMute).not.toBe("");
    await mute.click();
    await expect.element(unmute).toHaveAttribute("aria-pressed", "true");
    await expect.poll(() => original.muted).toBe(true);
    expect(bridge?.perform(staleMute)).toBe("refused");
    expect(original.muted).toBe(true);
    await unmute.click();
    await expect.poll(() => original.muted).toBe(false);
    expect(muteSeek).not.toHaveBeenCalled();
    const afterMute = await runtime.runPromise(Viewer.use((machine) => machine.get()));
    expect([document.querySelector("video") === original, original.getAttribute("src"), original.paused, original.currentTime, original.seeking,
      afterMute.open, afterMute.read.ticket, afterMute.revision, afterMute.muted, afterMute.playing, saved])
      .toEqual([true, originalSource, true, muteAt, false, before.open, before.read.ticket, before.revision, false, false, 0]);
  } finally {
    muteSeek.mockRestore();
  }

  const retiredPlay = offeredId("Play video") ?? "";
  const close = page.getByRole("button", { name: "Close video editor", exact: true });
  let retiredClose: string;
  try {
    await edit.click();
    await requested.promise;
    await expect.element(close).toBeEnabled();
    expect(bridge?.perform(retiredPlay)).toBe("refused");
    const pending = bridge?.read();
    expect(pending?.offer).toMatchObject({ view: "photos", layer: "photos-clip-editor",
      controls: [{ label: "Close video editor", role: "button", id: expect.any(String) as unknown }] });
    expect(JSON.stringify(pending)).not.toMatch(/Clip\.mp4|suite-clip|Save video copy/u);
    retiredClose = await apply("Close video editor");
    await expect.element(edit).toBeEnabled();
    const closed = await runtime.runPromise(Viewer.use((machine) => machine.get()));
    expect([document.querySelector("video") === original, original?.paused, closed.open, closed.read.ticket, closed.revision, closed.editing, closed.playing, saved])
      .toEqual([true, true, before.open, before.read.ticket, before.revision, false, false, 0]);
  } finally {
    late.resolve();
  }
  await expect.poll(() => released).toEqual(["suite-clip"]);
  await expect.element(close).not.toBeInTheDocument();
  expect(offer()?.layer).toBe("photos-clip-viewer");
  opening = editing.promise;
  const openEditor = offeredId("Edit video") ?? "";
  expect(bridge?.perform(openEditor)).toBe("pending");
  expect(bridge?.perform(retiredClose)).toBe("refused");
  expect(bridge?.perform(openEditor)).toBe("refused");
  const start = page.getByRole("slider", { name: "Start seconds", exact: true });
  const end = page.getByRole("slider", { name: "End seconds", exact: true });
  const rotate = page.getByRole("button", { name: "Rotate video", exact: true });
  await expect.element(rotate).toBeVisible();
  expect(bridge?.status(openEditor)).toBe("pending");
  editing.resolve();
  await expect.element(rotate).toBeEnabled();
  await expect.poll(() => bridge?.status(openEditor)).toBe("applied");
  await expect.poll(() => offer()).toMatchObject({ view: "photos", layer: "photos-clip-editor", controls: expect.arrayContaining([
    expect.objectContaining({ label: "Rotate video", role: "button", id: expect.any(String) as unknown }) as unknown,
    { label: "Crop video", role: "toggle", id: expect.any(String) as unknown },
    expect.objectContaining({ label: "Start seconds", role: "field", id: expect.any(String) as unknown }) as unknown,
    expect.objectContaining({ label: "End seconds", role: "field", id: expect.any(String) as unknown }) as unknown,
    expect.objectContaining({ label: "Save video copy", role: "button", consequence: "outward" }) as unknown,
  ]) as unknown });
  const observed = offer();
  expect(observed?.controls.some(({ label }) => label === "Edit video" || label === "Library" || label === "Video position")).toBe(false);
  expect(Object.keys(observed?.controls.find(({ label }) => label === "Crop video") ?? {}).sort()).toEqual(["id", "label", "role"]);
  expect(observed?.controls.find(({ label }) => label === "Save video copy")?.id).toBeUndefined();
  expect(bridge?.read()?.reviewOffer).toBeUndefined();

  const crop = page.getByRole("button", { name: "Crop video", exact: true });
  await expect.element(crop).toHaveAttribute("aria-pressed", "false");
  const cropButton = crop.element();
  const uncroppedWidth = original.getBoundingClientRect().width;
  expect(uncroppedWidth).toBeGreaterThan(0);
  const cropped = await apply("Crop video");
  await expect.element(crop).toHaveAttribute("aria-pressed", "true");
  expect([crop.element() === cropButton, document.querySelector("video") === original, saved]).toEqual([true, true, 0]);
  expect(original.getBoundingClientRect().width / uncroppedWidth).toBeCloseTo(1.3, 2);
  expect(bridge?.perform(cropped)).toBe("refused");
  await apply("Crop video");
  await expect.element(crop).toHaveAttribute("aria-pressed", "false");
  expect(original.getBoundingClientRect().width / uncroppedWidth).toBeCloseTo(1, 2);

  await expect.poll(() => offeredId("Rotate video")).toBeDefined();
  const rotateId = offeredId("Rotate video") ?? "";
  const rotation = holdRotation(original);
  expect(bridge?.perform(rotateId)).toBe("pending");
  await until(alpha, runtime, Viewer, (state) => state.edit.turns === 1 && state.preview.showing && state.preview.shown === state.preview.revision);
  await rotation.pending();
  expect(bridge?.status(rotateId)).toBe("pending");
  rotation.publish();
  await expect.poll(() => bridge?.status(rotateId)).toBe("applied");
  expect(document.querySelector("video")).toBe(original);
  expect(original.style.transform).toContain("rotate(90deg)");

  await fillWithDelayedSeek("Start seconds", 1.2, start);
  await expect.element(start).toHaveAttribute("aria-valuenow", "1.2");
  expect(bridge?.perform(offeredId("End seconds") ?? "", "0.5")).toBe("refused");
  await expect.element(end).toHaveAttribute("aria-valuenow", "5");
  await fillWithDelayedSeek("End seconds", 3.7, end);
  await expect.element(end).toHaveAttribute("aria-valuenow", "3.7");
  const exactTrim = await runtime.runPromise(Viewer.use((machine) => machine.get()));
  expect([exactTrim.edit.start, exactTrim.edit.end, exactTrim.position]).toEqual([12, 37, 12]);
  const unchangedSeek = vi.spyOn(original, "currentTime", "set");
  try {
    await apply("End seconds", "3.7");
    const unchanged = await runtime.runPromise(Viewer.use((machine) => machine.get()));
    expect([unchanged.preview.revision, unchanged.edit, unchanged.position]).toEqual([exactTrim.preview.revision, exactTrim.edit, 12]);
    expect(unchangedSeek).not.toHaveBeenCalled();
    expect(original.currentTime).toBeCloseTo(3.7, 2);
  } finally {
    unchangedSeek.mockRestore();
  }

  const playPreview = page.getByRole("button", { name: "Preview trim", exact: true });
  const pausePreview = page.getByRole("button", { name: "Pause preview", exact: true });
  await expect.element(playPreview).toBeEnabled();
  await expect.poll(() => offeredId("Preview trim"), { message: "Preview trim" }).toBeDefined();
  const olderPreview = offeredId("Preview trim") ?? "";
  const endControl = end.element();
  if (!(endControl instanceof HTMLElement)) throw new Error("The trim preview needs its mounted End seconds slider");
  endControl.focus();
  await userEvent.keyboard("{ArrowLeft}");
  await expect.element(end).toHaveAttribute("aria-valuenow", "3.6");
  expect(bridge?.perform(olderPreview)).toBe("refused");
  await expect.poll(() => original.currentTime).toBeCloseTo(3.6, 2);
  await expect.poll(() => original.seeking).toBe(false);
  await expect.poll(() => offeredId("Start seconds")).toBeDefined();
  const oldTrim = offeredId("Start seconds") ?? "";
  await userEvent.keyboard("{ArrowLeft}");
  await expect.element(end).toHaveAttribute("aria-valuenow", "3.5");
  await expect.poll(() => original.currentTime).toBeCloseTo(3.5, 2);
  await expect.poll(() => original.seeking).toBe(false);
  const staleSeek = vi.spyOn(original, "currentTime", "set");
  try {
    expect(bridge?.perform(oldTrim, "1.8")).toBe("refused");
    expect(staleSeek).not.toHaveBeenCalled();
    expect(original.currentTime).toBeCloseTo(3.5, 2);
    await expect.element(start).toHaveAttribute("aria-valuenow", "1.2");
  } finally {
    staleSeek.mockRestore();
  }
  const player = document.querySelector("video");
  if (!player) throw new Error("The trim preview needs a mounted player");
  expect(player.paused).toBe(true);
  const trimmed = await runtime.runPromise(Viewer.use((machine) => machine.get()));
  const playback = Promise.withResolvers<void>();
  const nativePlay = Object.getOwnPropertyDescriptor(player, "play");
  await expect.poll(() => offeredId("Preview trim"), { message: "Preview trim" }).toBeDefined();
  player.play = () => playback.promise;
  try {
    const rejectedPreview = offeredId("Preview trim") ?? "";
    expect(bridge?.perform(rejectedPreview)).toBe("pending");
    expect(player.paused).toBe(true);
    expect(bridge?.status(rejectedPreview)).toBe("pending");
    playback.reject(new DOMException("The player refused to start", "NotAllowedError"));
    await expect.poll(() => bridge?.status(rejectedPreview)).toBe("uncertain");
    await expect.element(playPreview).toBeEnabled();
  } finally {
    if (nativePlay) Object.defineProperty(player, "play", nativePlay);
    else delete (player as Partial<HTMLVideoElement>).play;
    playback.resolve();
  }
  await apply("Preview trim");
  await expect.element(pausePreview).toBeEnabled();
  expect([document.querySelector("video") === player, player.paused]).toEqual([true, false]);
  expect(player.currentTime).toBeGreaterThanOrEqual(trimmed.edit.start / 10);
  expect(player.currentTime).toBeLessThan(trimmed.edit.end / 10);
  await apply("Pause preview");
  await expect.element(playPreview).toBeEnabled();
  const paused = await runtime.runPromise(Viewer.use((machine) => machine.get()));
  expect([document.querySelector("video") === player, player.paused, paused.playing, paused.open, paused.read.ticket, paused.preview.revision, paused.edit, saved])
    .toEqual([true, true, false, trimmed.open, trimmed.read.ticket, trimmed.preview.revision, trimmed.edit, 0]);

  const obsolete = offer()?.controls;
  const obsoleteRotate = obsolete?.find(({ label }) => label === "Rotate video")?.id ?? "";
  const obsoleteCrop = obsolete?.find(({ label }) => label === "Crop video")?.id ?? "";
  expect([obsoleteRotate === "", obsoleteCrop === ""]).toEqual([false, false]);
  await page.getByRole("button", { name: "Close video editor", exact: true }).click();
  await edit.click();
  await expect.element(rotate).toBeEnabled();
  expect(bridge?.perform(obsoleteRotate)).toBe("refused");
  expect(bridge?.perform(obsoleteCrop)).toBe("refused");
  await expect.element(crop).toHaveAttribute("aria-pressed", "false");
  await until(alpha, runtime, Viewer, (state) => state.edit.turns === 0 && state.edit.start === 0 && state.edit.end === 50);
  await apply("Close video editor");
  await expect.element(edit).toBeVisible();

  const refused = Promise.withResolvers<void>();
  opening = refused.promise;
  const refusedEditor = offeredId("Edit video") ?? "";
  expect(bridge?.perform(refusedEditor)).toBe("pending");
  await expect.element(rotate).toBeVisible();
  refused.reject(new Error("The clip changed"));
  await expect.element(edit).toBeEnabled();
  opening = Promise.resolve();
  await edit.click();
  await expect.element(rotate).toBeEnabled();
  expect(bridge?.status(refusedEditor)).not.toBe("applied");
  expect(saved).toBe(0);
});
