import { expect, it, onTestFinished } from "vitest";
import { page, userEvent } from "vitest/browser";
import { closeAll, only, openOver } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";
import type { ThinWebScreenBridge } from "../src/assistant/thin-web-screen.ts";
import "../src/main.css";

it('Works only the visible Notes folder draft without sharing its contents (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const { close } = await openOver(fakeWorld(world), only("view:Notes", "notice"), { world, surface: { mode: "app", view: "Notes" } });
  const host: Window & { alphaThinScreen?: ThinWebScreenBridge } = window;
  const read = () => host.alphaThinScreen?.read();
  const press = (label: string) => {
    const control = read()?.offer?.controls.find((entry) => entry.role === "button" && entry.label === label);
    expect(control?.id).toBeDefined();
    return host.alphaThinScreen?.perform(control?.id ?? "");
  };
  const options = page.getByRole("button", { name: "Notes options", exact: true });
  await expect.element(options).toBeVisible();
  await expect.poll(() => read()?.labels).toEqual(expect.arrayContaining(["Notes", "Notes options"]));
  const previous = read()?.offer?.controls[0]?.id ?? "";
  const folder = page.getByRole("menuitem", { name: "New folder", exact: true });
  await options.click();
  await expect.element(folder).toBeVisible();
  await userEvent.keyboard("{Escape}");
  await expect.element(folder).not.toBeInTheDocument();
  expect(host.alphaThinScreen?.perform(previous)).toBe("refused");
  expect(press("Notes options")).toBe("applied");
  await expect.element(folder).toBeVisible();
  expect(read()).toEqual({ offer: expect.objectContaining({ layer: "notes-options", controls: [
    { id: expect.any(String), role: "button", label: "New folder" },
  ] }) });
  expect(press("New folder")).toBe("applied");
  const field = page.getByRole("textbox", { name: "Folder name", exact: true });
  await expect.element(field).toBeVisible();
  const draft = read();
  expect(draft).toEqual({ offer: expect.objectContaining({ layer: "notes-folder-draft", controls: [
    { id: expect.any(String), role: "field", label: "Folder name" },
    { id: expect.any(String), role: "button", label: "Cancel" },
  ] }) });
  const fieldId = draft?.offer?.controls.find((control) => control.role === "field")?.id ?? "";
  expect(host.alphaThinScreen?.perform(fieldId, "Private folder draft")).toBe("applied");
  await expect.element(field).toHaveValue("Private folder draft");
  expect(host.alphaThinScreen?.perform(fieldId, "Replay")).toBe("refused");
  expect(JSON.stringify(read())).not.toContain("Private folder draft");
  expect(press("Cancel")).toBe("applied");
  await expect.element(field).not.toBeInTheDocument();
  await expect.poll(() => read()?.labels).toEqual(expect.arrayContaining(["Notes", "Notes options"]));
  await expect.element(page.getByRole("button", { name: "Private folder draft" })).not.toBeInTheDocument();
  await close();
  expect(host.alphaThinScreen).toBeUndefined();
});
