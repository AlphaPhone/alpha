import { expect, it, onTestFinished } from "vitest";
import { page } from "vitest/browser";
import { closeAll, only, openOver } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";
import "../src/main.css";

it('Describes only public labels in the packaged Notes list (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const { close } = await openOver(fakeWorld(world), only("view:Notes", "notice"), { world, surface: { mode: "app", view: "Notes" } });
  const host: Window & { alphaReadThinNotesList?: () => readonly string[] | null } = window;
  const read = () => host.alphaReadThinNotesList?.();
  const options = page.getByRole("button", { name: "Notes options", exact: true });
  await expect.element(options).toBeVisible();
  await expect.poll(read).toEqual(expect.arrayContaining(["Notes", "Notes options"]));
  await options.click();
  const folder = page.getByRole("menuitem", { name: "New folder", exact: true });
  await expect.element(folder).toBeVisible();
  expect(read()).toBeNull();
  await folder.click();
  await page.getByRole("textbox", { name: "Folder name", exact: true }).fill("Private folder draft");
  expect(read()).toBeNull();
  await page.getByRole("button", { name: "Cancel", exact: true }).click();
  await expect.poll(read).toEqual(expect.arrayContaining(["Notes", "Notes options"]));
  await close();
  expect(read()).toBeUndefined();
});
