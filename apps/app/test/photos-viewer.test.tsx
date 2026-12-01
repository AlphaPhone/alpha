// @vitest-environment happy-dom
import { afterEach, expect, it } from "vitest";
import { dockClearance } from "@repo/ui";
import { Machine as Library } from "../gen/app__photos.effect.vibe";
import { Machine as Viewer } from "../gen/app__photos__viewer.effect.vibe";
import photosArea from "../src/photos/index.tsx";
import { launcherInnerHeader, launcherTop } from "../src/shell/launcherFrame.ts";
import { closeAll, drawn, only, open, press, underAct, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

const classes = (element: Element | null | undefined) => new Set(element?.className.split(/\s+/));
const has = (element: Element | null | undefined, list: string) => list.split(" ").every((name) => classes(element).has(name));

// spec/app/photos/viewer.md, "Story: Look at a photo or video"; spec/app/shell/index.md, "On the launcher the first page of Settings and of Workflows draws no Back, and Android's Back still leaves it"
it("On the launcher the photo viewer's header floats below the status bar and the photo fills v119's 3:4 frame, while the editor keeps its own column, with v119's names for its controls", async () => {
  const world = { ...scene(), phone: true };
  world.settings.roles = world.settings.roles.map((r) => ({ ...r, held: r.role === "home" ? true : r.held }));
  const { alpha } = await open(world, only("home", "view:Photos", "notice"));
  const runtime = photosArea.runtime(alpha);
  await press("Photos");
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded");
  await drawn(() => expect(document.querySelector("main")?.hasAttribute("data-alpha-launcher")).toBe(true));
  await press("Allow access");
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.access.grant === "Granted");
  await press("Camera.jpg");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded");

  const viewer = () => document.querySelector("[data-alpha-subview=photos-viewer]");
  const viewport = () => viewer()?.querySelector<HTMLElement>("[role=group][tabindex='0']");
  const header = () => document.querySelector("[data-alpha-subview^=photos-viewer] header, [data-alpha-subview=photos-editor] header");
  await drawn(() => expect(viewer()).not.toBeNull());
  const names = (selector: string) => [...viewer()?.querySelectorAll(selector) ?? []].map((element) => element.getAttribute("aria-label"));
  expect([names("header button").slice(0, 1), names("[role=toolbar] button"), viewport()?.getAttribute("aria-label")]).toEqual([
    ["Back from photo"], ["Previous photo", "Favorite", "Edit photo", "Photo info"],
    "Photo. Zoom 100 percent. Pinch or double tap to zoom; drag to pan. Use plus, minus, 0 and arrow keys.",
  ]);
  expect([has(header()?.parentElement, "absolute top-0 inset-x-0 pointer-events-none"), has(header()?.parentElement, launcherTop), has(header(), launcherInnerHeader)]).toEqual([true, true, true]);
  expect([has(viewer(), "pb-(--alpha-viewer-reserve)"), has(viewer(), dockClearance)]).toEqual([true, false]);
  const photo = viewer()?.querySelector<HTMLImageElement>("img[alt]");
  expect([photo?.parentElement?.hasAttribute("data-alpha-photo-frame"), photo?.style.getPropertyValue("--alpha-photo-ratio")]).toEqual([true, "1"]);
  const controls = document.querySelector("[role=toolbar][aria-label='Photo controls']");
  expect([has(controls?.parentElement, "absolute bottom-(--alpha-viewer-reserve)"), has(controls, "pointer-events-auto pb-3")]).toEqual([true, true]);
  await drawn(() => viewport()?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true })));
  await until(alpha, runtime, Viewer, (state) => !state.chrome);
  await drawn(() => expect([has(header()?.parentElement, "opacity-0"), has(controls, "opacity-0")]).toEqual([true, true]));
  await drawn(() => viewport()?.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true })));
  await until(alpha, runtime, Viewer, (state) => state.chrome);

  await press("Edit photo");
  await until(alpha, runtime, Viewer, (state) => state.editing);
  const editor = () => document.querySelector("[data-alpha-subview=photos-editor]");
  await drawn(() => expect(editor()).not.toBeNull());
  expect([has(header()?.parentElement, "contents"), has(header()?.parentElement, launcherTop), has(editor(), dockClearance), has(editor(), launcherTop)]).toEqual([true, false, true, true]);
  await press("Cancel edit");
  await until(alpha, runtime, Viewer, (state) => !state.editing);
});

// spec/app/photos/viewer.md, "Story: Edit a photo or trim a video"
// spec/app/photos/index.md, "Story: Select photos"
it("Keeps safe top padding on the video clip editor and responsive wrapping on the selection toolbar", async () => {
  const world = { ...scene(), phone: true };
  world.photos.access = { scope: "full", images: "full", videos: "full" };
  world.photos.rows.unshift({
    id: "m:external_primary:v:11",
    name: "Clip.mp4",
    owned: true,
    kind: "video",
    image: world.photos.rows[0]?.image ?? "",
    width: 1280,
    height: 720,
    size: 10_000,
    duration: 5,
    date: 1795400500000,
    revision: "rev-video-11",
    path: "https://localhost/_alpha_video_/clip.mp4",
  });
  const { alpha } = await open(world, only("home", "view:Photos", "notice"));
  const runtime = photosArea.runtime(alpha);
  await press("Photos");
  await until(alpha, runtime, Library, (state) => state.library.status === "Loaded" && state.access.grant === "Granted");

  await drawn(() => {
    const tools = document.querySelector<HTMLButtonElement>('button[aria-label="Photos tools"]');
    tools?.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowDown", bubbles: true }));
  });
  await drawn(() => {
    const selectItem = [...document.querySelectorAll<HTMLElement>("[role=menuitem]")].find((option) => option.textContent === "Select");
    selectItem?.click();
  });
  await until(alpha, runtime, Library, (state) => state.selecting);
  const toolbar = document.querySelector('[role="toolbar"][aria-label="Selection actions"]');
  expect(has(toolbar, "flex-wrap")).toBe(true);
  const toolButtons = [...(toolbar?.querySelectorAll("button") ?? [])];
  expect(toolButtons.length).toBeGreaterThanOrEqual(4);
  expect(toolButtons.every((item) => has(item, "min-w-0 flex-1 basis-16 text-center leading-tight"))).toBe(true);
  await press("Cancel selection");
  await until(alpha, runtime, Library, (state) => !state.selecting);

  await press("Clip.mp4");
  await until(alpha, runtime, Viewer, (state) => state.read.status === "Loaded" && state.kind === "Clip");
  await press("Edit video");
  await until(alpha, runtime, Viewer, (state) => state.editing);
  const clipEditor = document.querySelector("[data-alpha-subview=photos-clip-editor]");
  expect(clipEditor).not.toBeNull();
  expect(has(clipEditor, launcherTop)).toBe(true);
  await press("Close video editor");
  await until(alpha, runtime, Viewer, (state) => !state.editing);
});
