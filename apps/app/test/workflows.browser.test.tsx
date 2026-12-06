import { Effect } from "effect";
import { expect, it, onTestFinished } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Clock } from "../gen/app__workflows__clock.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { fillElement, seeScreen } from "../src/assistant/screen-dom.ts";
import workflows from "../src/workflows/index.tsx";
import { closeAll, coverLifted, only, open, until } from "./alpha.tsx";
import { holdHomeRole, scene } from "./fakes/scene.ts";
import { bindDirect, deviceReceipts, directProposal, lastOwnerTurn, setAskFirst } from "./review-support.tsx";
import { alsoPending, textReview } from "./fakes/text-review.ts";
import "../src/main.css";

async function openWorkflowControl(id: string, operation: Parameters<typeof textReview>[2]) {
  const world = { ...scene(), phone: true, image: true };
  holdHomeRole(world);
  const review = textReview(world.notes.owner, id, operation);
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
  const { alpha, world, review } = await openWorkflowControl("press-refresh-workflows", { type: "screen_press", label: "Refresh list" });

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
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-refresh-workflows" }) as unknown]);
  const metadata = world.ask.metadata.at(-1);
  expect(metadata).toMatchObject({ screen: { view: "workflows", layer: "Filter workflows" } });
  expect(metadata).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Refresh list", role: "button" }) as unknown,
  ]) as unknown);
  expect(metadata).not.toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Send" }) as unknown,
  ]) as unknown);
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
  const { alpha, world, review } = await openWorkflowControl("press-workflow-change", { type: "screen_press", label: "Change" });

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
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "press-workflow-change" }) as unknown]);
  const metadata = world.ask.metadata.at(-1);
  expect(metadata).toMatchObject({ screen: { view: "workflows", layer: "Workflow actions" } });
  expect(metadata).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Change", role: "button" }) as unknown,
    expect.objectContaining({ label: "Remove workflow", consequence: "destructive" }) as unknown,
  ]) as unknown);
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

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask Alpha drafts a Workflows Clock alarm (spec/app/workflows/clock.md, "Story: Describe an alarm for Clock")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const label = "Morning focus";
  const { alpha, world, review } = await openWorkflowControl("fill-clock-handoff-label", { type: "screen_fill", label: "Alarm label", value: label });
  const asking = assistant.runtime(alpha);
  const workflow = workflows.runtime(alpha);
  world.ask.metadata = [];
  world.settings.clockAnswer = "opened";
  await setAskFirst(alpha, false);
  await until(alpha, asking, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Workflows");

  await page.getByRole("button", { name: "Add to Workflows", exact: true }).click();
  const opener = page.getByRole("button", { name: "Clock alarms", exact: true });
  await opener.click();
  const clock = page.getByRole("dialog", { name: "Clock alarms", exact: true });
  const field = clock.getByRole("textbox", { name: "Alarm label", exact: true });
  const dock = clock.getByRole("region", { name: "Ask Alpha", exact: true });
  await expect.element(field).toHaveValue("");
  await dock.getByRole("button", { name: "Open conversation", exact: true }).click();
  const ask = async (prompt: string, action: () => readonly unknown[]) => {
    await dock.getByRole("textbox", { name: "Message Alpha" }).fill(prompt);
    world.ask.nextReplyChunks = ["I can work with this Clock draft."];
    world.ask.nextActions = action;
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await until(alpha, asking, Conversation, (state) => state.turn.reply === "Complete");
  };
  const propose = (id: string, name: string) => () => {
    alsoPending(review, id, { type: "screen_press", label: name }, lastOwnerTurn(world).messageId);
    return [directProposal(id)];
  };
  await ask(`Fill Alarm label with ${label}`, () => bindDirect(world, review));
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-clock-handoff-label" }) as unknown]);
  await expect.element(field).toHaveValue(label);
  expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { view: "workflows", layer: "Clock alarms", controls: expect.arrayContaining([
    expect.objectContaining({ label: "Alarm label", role: "field" }) as unknown,
    expect.objectContaining({ label: "Review Clock request", role: "button" }) as unknown,
  ]) as unknown } });
  expect(world.ask.metadata.at(-1)).not.toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Add to Workflows" }) as unknown]) as unknown);

  await ask("Press Review Clock request", propose("review-clock-handoff", "Review Clock request"));
  await deviceReceipts(alpha, review).toEqual([
    expect.objectContaining({ outcome: "applied", operationId: "fill-clock-handoff-label" }) as unknown,
    expect.objectContaining({ outcome: "applied", operationId: "review-clock-handoff" }) as unknown,
  ]);
  const confirmation = clock.getByRole("button", { name: "Confirm Clock request", exact: true });
  await expect.element(confirmation).toBeVisible();
  await ask("Press Confirm Clock request", propose("refuse-clock-handoff", "Confirm Clock request"));
  expect(world.ask.metadata.at(-1)).not.toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Confirm Clock request" }) as unknown]) as unknown);
  expect(review.claims).not.toContain("refuse-clock-handoff");
  expect((await workflow.runPromise(Clock.use((machine) => machine.get()))).handoff.id).toBe(0);
  await clock.getByRole("button", { name: "Cancel Clock review", exact: true }).click();

  await dock.getByRole("textbox", { name: "Message Alpha" }).click();
  await userEvent.keyboard("{Escape}");
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await expect.element(clock).toBeVisible();
  await alpha.back();
  await expect.element(clock).not.toBeInTheDocument();
  await expect.element(opener).toHaveFocus();
});
