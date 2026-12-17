import { Effect } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import { page } from "vitest/browser";
import { Machine as Camera } from "../gen/app__camera.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import camera from "../src/camera/index.tsx";
import { closeAll, coverLifted, only, open, until } from "./alpha.tsx";
import { holdHomeRole, scene } from "./fakes/scene.ts";
import "../src/main.css";

afterEach(() => {
  document.documentElement.style.removeProperty("--alpha-native-inset-top");
  return closeAll();
});

async function openCameraInPortrait(launcher = false) {
  await page.viewport(412, 915);
  const world = { ...scene(), phone: true };
  if (launcher) holdHomeRole(world);
  const { alpha } = await open(world, only("home", "view:Camera", "notice"));
  const runtime = camera.runtime(alpha);
  await coverLifted(alpha);
  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Camera" })));
  await until(alpha, runtime, Camera, (state) => state.phase === "Ready");
  return { alpha, runtime };
}

describe('Camera portrait header layout (spec/app/camera/index.md, "Story: Frame the shot")', () => {
  it("Centers flash controls strictly above the viewfinder without overlap", async () => {
    await openCameraInPortrait(false);
    const root = document.querySelector<HTMLElement>("[data-alpha-camera-root]");
    const header = document.querySelector<HTMLElement>('[data-alpha-app-header="main"]');
    const lights = document.querySelector<HTMLElement>('[data-alpha-camera="light"]');
    const viewfinder = document.querySelector<HTMLElement>('[data-alpha-camera="viewfinder"]');
    if (!root || !header || !lights || !viewfinder) throw new Error("Expected camera root, header, lights and viewfinder");

    for (const inset of ["0px", "24px", "52px", "64px"]) {
      document.documentElement.style.setProperty("--alpha-native-inset-top", inset);
      const headerBox = header.getBoundingClientRect();
      const lightsBox = lights.getBoundingClientRect();
      const finderBox = viewfinder.getBoundingClientRect();
      const rootBox = root.getBoundingClientRect();

      expect(headerBox.bottom, `header must stay above viewfinder at inset ${inset}`).toBeLessThan(finderBox.top);
      expect(lightsBox.bottom, `flash buttons must stay above viewfinder at inset ${inset}`).toBeLessThan(finderBox.top);
      const lightsCenter = lightsBox.left + lightsBox.width / 2;
      const rootCenter = rootBox.left + rootBox.width / 2;
      expect(Math.abs(lightsCenter - rootCenter), `flash buttons must be centered at inset ${inset}`).toBeLessThanOrEqual(1);
    }
  });

  it("Keeps flash controls centered on the launcher when Back is hidden", async () => {
    document.documentElement.style.setProperty("--alpha-native-inset-top", "52px");
    await openCameraInPortrait(true);
    const root = document.querySelector<HTMLElement>("[data-alpha-camera-root]");
    const lights = document.querySelector<HTMLElement>('[data-alpha-camera="light"]');
    const viewfinder = document.querySelector<HTMLElement>('[data-alpha-camera="viewfinder"]');
    if (!root || !lights || !viewfinder) throw new Error("Expected camera root, lights and viewfinder");

    const lightsBox = lights.getBoundingClientRect();
    const finderBox = viewfinder.getBoundingClientRect();
    const rootBox = root.getBoundingClientRect();

    expect(lightsBox.bottom).toBeLessThan(finderBox.top);
    const lightsCenter = lightsBox.left + lightsBox.width / 2;
    const rootCenter = rootBox.left + rootBox.width / 2;
    expect(Math.abs(lightsCenter - rootCenter)).toBeLessThanOrEqual(1);
  });
});
