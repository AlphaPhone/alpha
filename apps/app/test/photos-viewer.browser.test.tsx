import { afterEach, expect, it } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Library } from "../gen/app__photos.effect.vibe";
import { Machine as Viewer } from "../gen/app__photos__viewer.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import photosArea from "../src/photos/index.tsx";
import { button, closeAll, coverLifted, only, open, press, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import { alsoPending, textReview } from "./fakes/text-review.ts";
import { bindDirect, deviceReceipts, directProposal, lastOwnerTurn, setAskFirst } from "./review-support.tsx";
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

/** Alpha at 412 by 915 with Photos open on `name`, from the launcher or as an app of its own, with a video in the place of the first photo. */
async function viewing(name: string, launcher: boolean, world = { ...scene(), phone: true }) {
  await page.viewport(412, 915);
  if (launcher) world.settings.roles = world.settings.roles.map((r) => ({ ...r, held: r.role === "home" ? true : r.held }));
  const poster = world.photos.rows[0]?.image ?? "";
  world.photos.rows[0] = {
    id: "m:external_primary:v:9",
    name: "Clip.mp4",
    kind: "video",
    owned: true,
    path: "https://localhost/_alpha_video_/clip.mp4",
    image: poster,
    width: 1280,
    height: 720,
    size: 10_000,
    duration: 5,
    date: 1795400500000,
    revision: "rev-video-9",
  };
  const { alpha } = await open(world, world.image ? only("home", "view:Photos", "notice", "assistant") : only("home", "view:Photos", "notice"));
  const runtime = photosArea.runtime(alpha);
  await coverLifted(alpha);
  await expect.poll(() => button("Photos")).toBeDefined();
  await press("Photos");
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
it("Look at a photo in Photos as an app of its own (spec/app/photos/viewer.md, \"Story: Look at a photo or video\")", async () => {
  await viewing("Camera.jpg", false);
  expect([document.querySelector("main")?.hasAttribute("data-alpha-launcher"), ...backAndTitle()]).toEqual([false, { top: 0, left: 8, width: 52, height: 52 }, 62]);
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask Alpha to name an album from the viewer (spec/app/photos/index.md, "Story: Change albums from what I am looking at")', async () => {
  const world = { ...scene(), phone: true, image: true };
  world.photos.albums.push({ id: "album-outdoors", name: "Outdoor walks", revision: "1", count: 0, memberIds: [] });
  const albumName = "Weekend photos";
  const review = textReview(world.notes.owner, "open-album-name", { type: "screen_press", label: "New album" });
  world.telephony.textReview = review;
  world.ask.metadata = [];
  const { alpha } = await viewing("Camera.jpg", true, world);
  const asking = assistant.runtime(alpha);
  await setAskFirst(alpha, false);
  await until(alpha, asking, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Photos");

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
  const propose = (id: string, operation: Parameters<typeof alsoPending>[2]) => () => {
    alsoPending(review, id, operation, lastOwnerTurn(world).messageId);
    return [directProposal(id)];
  };
  await expect.element(chooser.getByRole("button", { name: "Outdoor walks", exact: true })).toBeVisible();
  await send("Add to album", "Press New album", () => bindDirect(world, review));
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "open-album-name" })]);
  expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { view: "photos", layer: "Add to album", controls: expect.arrayContaining([
    expect.objectContaining({ label: "Outdoor walks", role: "button", consequence: "outward" }),
    expect.objectContaining({ label: "New album", role: "button" }),
  ]) } });

  await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  await expect.element(name).toHaveValue("");
  await send("New album", `Fill Album name with ${albumName}`, propose("fill-album-name", { type: "screen_fill", label: "Album name", value: albumName }));
  await deviceReceipts(alpha, review).toEqual([
    expect.objectContaining({ outcome: "applied", operationId: "open-album-name" }),
    expect.objectContaining({ outcome: "applied", operationId: "fill-album-name" }),
  ]);
  await expect.element(name).toHaveValue(albumName);
  expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { view: "photos", layer: "New album", controls: expect.arrayContaining([
    expect.objectContaining({ label: "Album name", role: "field" }),
    expect.objectContaining({ label: "Save", role: "button", consequence: "outward" }),
  ]) } });
  expect(world.ask.metadata.at(-1)).not.toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Outdoor walks" })]));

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
