import { Effect } from "effect";
import { expect, it, onTestFinished } from "vitest";
import { page } from "vitest/browser";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { fillElement, seeScreen } from "../src/assistant/screen-dom.ts";
import { closeAll, coverLifted, only, open, until } from "./alpha.tsx";
import { holdHomeRole, scene } from "./fakes/scene.ts";
import { bindDirect, deviceReceipts } from "./review-support.tsx";
import { textReview } from "./fakes/text-review.ts";
import "../src/main.css";

async function openWorkflowControl(id: string, label: string) {
  const world = { ...scene(), phone: true, image: true };
  holdHomeRole(world);
  const review = textReview(world.notes.owner, id, { type: "screen_press", label });
  world.telephony.textReview = review;
  const { alpha } = await open(world, only("home", "assistant", "notice", "view:Workflows"));
  await coverLifted(alpha);
  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Workflows" })));
  return { alpha, world, review };
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask to refresh Workflows from the filter sheet (spec/app/workflows/list.md, "Story: Find a workflow")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const { alpha, world, review } = await openWorkflowControl("press-refresh-workflows", "Refresh list");

  const rows = page.getByRole("list", { name: "Workflows", exact: true });
  await expect.element(rows.getByText("Desk check", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "Filter workflows", exact: true }).click();
  const filters = page.getByRole("dialog", { name: "Filter workflows", exact: true });
  await expect.element(filters.getByRole("button", { name: "Refresh list", exact: true })).toBeEnabled();
  await filters.getByRole("button", { name: "Open conversation" }).click();
  await filters.getByRole("textbox", { name: "Message Alpha" }).fill("Press Refresh list");

  const prompt = world.workflows.prompts.get("desk-check");
  if (prompt === undefined) throw new Error("The resident fixture has no desk check");
  world.workflows.prompts.set(prompt.id, { ...prompt, displayName: "Refreshed desk check" });
  world.ask.metadata = [];
  world.ask.nextReplyChunks = ["Refreshing your workflows."];
  world.ask.nextActions = () => bindDirect(world, review);
  await filters.getByRole("button", { name: "Send", exact: true }).click();
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-refresh-workflows" })]);
  const metadata = world.ask.metadata.at(-1);
  expect(metadata).toMatchObject({ screen: { view: "workflows", layer: "Filter workflows" } });
  expect(metadata).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Refresh list", role: "button" }),
  ]));
  expect(metadata).not.toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Send" }),
  ]));
  await expect.element(filters).not.toBeInTheDocument();
  await expect.element(rows.getByText("Refreshed desk check", { exact: true })).toBeVisible();
  expect({ changes: world.workflows.changes, created: world.workflows.created, run: world.workflows.run }).toEqual({
    changes: [], created: [], run: false,
  });
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask to rename a workflow (spec/app/workflows/index.md, "Story: Change a workflow")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const { alpha, world, review } = await openWorkflowControl("press-workflow-change", "Change");

  const workflow = page.getByRole("list", { name: "Workflows", exact: true }).getByText("Monthly statement", { exact: true });
  await workflow.click();
  await page.getByRole("button", { name: "Workflow actions", exact: true }).click();
  const menu = page.getByRole("dialog", { name: "Workflow actions", exact: true });
  await menu.getByRole("button", { name: "Open conversation" }).click();
  await menu.getByRole("textbox", { name: "Message Alpha" }).fill("Press Change");

  world.ask.metadata = [];
  world.ask.nextReplyChunks = ["Opening the workflow name."];
  world.ask.nextActions = () => bindDirect(world, review);
  await menu.getByRole("button", { name: "Send", exact: true }).click();
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-workflow-change" })]);
  const metadata = world.ask.metadata.at(-1);
  expect(metadata).toMatchObject({ screen: { view: "workflows", layer: "Workflow actions" } });
  expect(metadata).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Change", role: "button" }),
    expect.objectContaining({ label: "Remove workflow", consequence: "destructive" }),
  ]));
  await expect.element(menu).not.toBeInTheDocument();
  const field = page.getByRole("textbox", { name: "Workflow name" });
  await expect.element(field).toHaveValue("Monthly statement");
  if ((await alpha.runtime.runPromise(Shell.use((shell) => shell.get()))).assistant !== "Bar") await alpha.back();
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await field.click();
  const target = seeScreen(document)?.controls.find(({ control, near }) => near && control.label === "Workflow name");
  if (target === undefined) throw new Error("The foreground editor did not expose its name");
  expect(fillElement(target.element, "April statement")).toBe(true);
  await expect.element(field).toHaveValue("April statement");
  await page.getByRole("button", { name: "Cancel", exact: true }).click();
  await expect.element(field).not.toBeInTheDocument();
  expect(world.workflows.changes).toEqual([]);
});
