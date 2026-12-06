import { expect, it, onTestFinished } from "vitest";
import { page, userEvent } from "vitest/browser";
import { closeAll, later, only, openOver } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import { fakeWorld } from "./fakes/world.vibe";
import type { ThinWebScreenBridge } from "../src/assistant/thin-web-screen.ts";
import "../src/main.css";

it('Works the visible Notes folder draft (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const { close } = await openOver(fakeWorld(world), only("view:Notes", "notice"), { world, surface: { mode: "app", view: "Notes" } });
  const host: Window & { alphaThinScreen?: ThinWebScreenBridge } = window;
  const read = () => host.alphaThinScreen?.read();
  const press = async (label: string) => {
    const control = read()?.offer?.controls.find((entry) => entry.role === "button" && entry.label === label);
    expect(control?.id).toBeDefined();
    const id = control?.id ?? "";
    const outcome = host.alphaThinScreen?.perform(id);
    await expect.poll(() => outcome === "pending" ? host.alphaThinScreen?.status(id) : outcome).toBe("applied");
  };
  const options = page.getByRole("button", { name: "Notes options", exact: true });
  await expect.element(options).toBeVisible();
  await expect.poll(() => read()?.labels).toEqual(expect.arrayContaining(["Notes", "Notes options"]) as unknown);
  const previous = read()?.offer?.controls[0]?.id ?? "";
  const folder = page.getByRole("menuitem", { name: "New folder", exact: true });
  await options.click();
  await expect.element(folder).toBeVisible();
  await userEvent.keyboard("{Escape}");
  await expect.element(folder).not.toBeInTheDocument();
  expect(host.alphaThinScreen?.perform(previous)).toBe("refused");
  await press("Notes options");
  await expect.element(folder).toBeVisible();
  expect(read()).toEqual({ offer: expect.objectContaining({ layer: "notes-options", controls: [
    { id: expect.any(String) as unknown, role: "button", label: "New folder" },
  ] }) as unknown });
  await press("New folder");
  const field = page.getByRole("textbox", { name: "Folder name", exact: true });
  await expect.element(field).toBeVisible();
  const draft = read();
  expect(draft).toEqual({ offer: expect.objectContaining({ layer: "notes-folder-draft", controls: [
    { id: expect.any(String) as unknown, role: "field", label: "Folder name" },
    { id: expect.any(String) as unknown, role: "button", label: "Cancel" },
  ] }) as unknown });
  const fieldId = draft?.offer?.controls.find((control) => control.role === "field")?.id ?? "";
  expect(host.alphaThinScreen?.perform(fieldId, "Private folder draft")).toBe("applied");
  await expect.element(field).toHaveValue("Private folder draft");
  expect(host.alphaThinScreen?.perform(fieldId, "Replay")).toBe("refused");
  expect(JSON.stringify(read())).not.toContain("Private folder draft");
  await press("Cancel");
  await expect.element(field).not.toBeInTheDocument();
  await expect.poll(() => read()?.labels).toEqual(expect.arrayContaining(["Notes", "Notes options"]) as unknown);
  await expect.element(page.getByRole("button", { name: "Private folder draft" })).not.toBeInTheDocument();
  await close();
  expect(host.alphaThinScreen).toBeUndefined();
});

it('Works the Notes editor (spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const originalCount = world.notes.notes.length;
  const { alpha, close } = await openOver(fakeWorld(world), only("view:Notes", "notice"), { world, surface: { mode: "app", view: "Notes" } });
  const host: Window & { alphaThinScreen?: ThinWebScreenBridge } = window;
  const read = () => host.alphaThinScreen?.read();
  const offered = (label: string) => read()?.offer?.controls.find((one) => one.label === label);
  const press = async (id: string, reviewed?: true) => {
    const outcome = host.alphaThinScreen?.perform(id, undefined, reviewed);
    await expect.poll(() => outcome === "pending" ? host.alphaThinScreen?.status(id) : outcome).toBe("applied");
  };
  await expect.element(page.getByRole("button", { name: "New note", exact: true })).toBeVisible();
  const create = offered("New note");
  expect(create).toMatchObject({ role: "button", id: expect.any(String) as unknown });
  await press(create?.id ?? "");
  const title = page.getByRole("textbox", { name: "Title", exact: true });
  const note = page.getByRole("textbox", { name: "Note", exact: true });
  await expect.element(title).toBeVisible();
  await expect.element(note).toBeVisible();
  expect(read()?.offer).toMatchObject({ layer: "notes-editor", controls: [
    { role: "button", label: "Back to notes", consequence: "destructive", id: expect.any(String) as unknown },
    { role: "field", label: "Title", consequence: "outward", id: expect.any(String) as unknown },
    { role: "field", label: "Note", consequence: "outward", id: expect.any(String) as unknown },
  ] });
  for (const character of ["\n", "\t"]) {
    const target = offered("Title")?.id ?? "";
    expect(host.alphaThinScreen?.perform(target, `First${character}second`, true)).toBe("refused");
  }
  const titleId = offered("Title")?.id ?? "";
  expect(host.alphaThinScreen?.perform(titleId, "Unapproved name")).toBe("refused");
  await expect.element(title).toHaveValue("");
  expect(world.notes.notes).toHaveLength(originalCount);
  expect(host.alphaThinScreen?.perform(titleId, "Screen draft title", true)).toBe("applied");
  await expect.element(title).toHaveValue("Screen draft title");
  expect(host.alphaThinScreen?.perform(titleId, "Replay", true)).toBe("refused");
  const bodyId = offered("Note")?.id ?? "";
  const body = "Private draft words\n\tKept through the existing Notes autosave";
  expect(host.alphaThinScreen?.perform(bodyId, body)).toBe("refused");
  expect(host.alphaThinScreen?.perform(bodyId, body, true)).toBe("applied");
  await expect.element(note).toHaveValue(body);
  expect(JSON.stringify(read())).not.toMatch(/Screen draft title|Private draft words|Enclave launch/u);
  await later(alpha, 1_000);
  await expect.poll(() => world.notes.notes.filter((row) => row.title === "Screen draft title").map(({ body }) => body)).toEqual([`\n${body}`]);
  const returnId = offered("Back to notes")?.id ?? "";
  expect(host.alphaThinScreen?.perform(returnId)).toBe("refused");
  await expect.element(note).toBeVisible();
  await press(returnId, true);
  await expect.element(note).not.toBeInTheDocument();
  expect(read()?.offer?.layer).toBe("notes-list");
  expect(host.alphaThinScreen?.perform(returnId, undefined, true)).toBe("refused");
  expect(world.notes.notes).toHaveLength(originalCount + 1);
  await page.getByRole("button", { name: "Open Screen draft title", exact: true }).click();
  await expect.element(note).toHaveValue(body);
  expect(JSON.stringify(read())).not.toMatch(/Screen draft title|Private draft words/u);
  await close();
});
