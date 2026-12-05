import { expect, it, onTestFinished } from "vitest";
import { page } from "vitest/browser";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { fillElement, seeScreen } from "../src/assistant/screen-dom.ts";
import { closeAll, coverLifted, later, only, open, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import { textReview } from "./fakes/text-review.ts";
import "../src/main.css";

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask to rename a workflow (spec/app/workflows/index.md, "Story: Change a workflow")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, image: true };
  world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role);
  const review = textReview(world.notes.owner, "press-workflow-change", { type: "screen_press", label: "Change" });
  world.telephony.textReview = review;
  const { alpha } = await open(world, only("home", "assistant", "notice", "view:Workflows"));
  await coverLifted(alpha);
  await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Workflows" })));

  const workflow = page.getByRole("list", { name: "Workflows", exact: true }).getByText("Monthly statement", { exact: true });
  await workflow.click();
  await page.getByRole("button", { name: "Workflow actions", exact: true }).click();
  const menu = page.getByRole("dialog", { name: "Workflow actions", exact: true });
  await menu.getByRole("button", { name: "Open conversation" }).click();
  await menu.getByRole("textbox", { name: "Message Alpha" }).fill("Press Change");

  world.ask.metadata = [];
  world.ask.nextReplyChunks = ["Opening the workflow name."];
  world.ask.nextActions = () => {
    review.proposal.payload.requestMessageId = `m${world.ask.said.length}u`;
    return [{ action: "PROPOSE_DEVICE_ACTION", data: { proposalId: review.proposal.id, state: "pending", executed: false, approvalRequired: false, awaitingDeviceExecution: true, directRequest: true } }];
  };
  await menu.getByRole("button", { name: "Send", exact: true }).click();
  await expect.poll(async () => {
    await later(alpha, 150);
    return review.receipts;
  }, { timeout: 10_000 }).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-workflow-change" })]);
  expect(world.ask.metadata.at(-1)).toMatchObject({ screen: {
    view: "workflows", layer: "Workflow actions",
    controls: expect.arrayContaining([
      expect.objectContaining({ label: "Change", role: "button" }),
      expect.objectContaining({ label: "Remove workflow", consequence: "destructive" }),
    ]),
  } });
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
