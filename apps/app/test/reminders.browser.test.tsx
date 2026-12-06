import { expect, it, onTestFinished } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import { closeAll, coverLifted, later, only, open, until } from "./alpha.tsx";
import { scene } from "./fakes/scene.ts";
import { textReview } from "./fakes/text-review.ts";
import { directProposal, reviewProposal, setAskFirst } from "./review-support.tsx";
import "../src/main.css";

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
it('Ask while making a Reminders list (spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, image: true };
  world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role);
  world.reminders.lists.push({ id: "archived", name: "Archived errands", color: "accent", icon: "list", isDefault: false, order: 1, createdAtMs: world.now, updatedAtMs: world.now });
  const original = world.reminders.lists.map(({ name }) => name);
  const review = textReview(world.notes.owner, "fill-list-name", { type: "screen_fill", label: "Name", value: "Weekend errands" });
  world.telephony.textReview = review;
  const { alpha } = await open(world, only("home", "assistant", "notice", "view:Reminders"));
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Reminders" })));

  await page.getByRole("button", { name: "New list", exact: true }).click();
  const editor = page.getByRole("dialog", { name: "New list", exact: true });
  const name = editor.getByRole("textbox", { name: "Name", exact: true });
  const dock = editor.getByRole("region", { name: "Ask Alpha", exact: true });
  const composer = dock.getByRole("textbox", { name: "Message Alpha" });
  const send = dock.getByRole("button", { name: "Send", exact: true });
  await dock.getByRole("button", { name: "Open conversation" }).click();
  await composer.click();
  await userEvent.keyboard("Fill Name with Weekend errands");
  await expect.element(name).toHaveValue("");

  world.ask.metadata = [];
  world.ask.nextReplyChunks = ["Filling the list name."];
  world.ask.nextActions = () => {
    review.proposal.payload.requestMessageId = `m${world.ask.said.length}u`;
    return [directProposal(review.proposal.id)];
  };
  await send.click();
  await expect.poll(async () => {
    await later(alpha, 150);
    return review.receipts;
  }, { timeout: 10_000 }).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-list-name" })]);
  const draft = world.ask.metadata.at(-1);
  expect(draft).toMatchObject({ screen: { view: "reminders", layer: "New list" } });
  expect(draft).toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Name", role: "field" })]));
  await expect.element(name).toHaveValue("Weekend errands");
  expect(world.reminders.lists.map(({ name }) => name)).toEqual(original);

  await until(alpha, assistant.runtime(alpha), Conversation, (state) => state.turn.reply === "Complete");
  Object.assign(review.proposal, { id: "review-create-list", state: "pending" });
  review.proposal.payload.operation = { type: "screen_press", label: "Create list" };
  review.proposal.payload.requestMessageId = undefined;
  world.ask.nextReplyChunks = ["Review creating the list on your phone."];
  world.ask.nextActions = () => [reviewProposal(review.proposal.id)];
  await composer.fill("Press Create list");
  await send.click();
  await expect.element(dock.getByRole("button", { name: "Approve", exact: true })).toBeVisible();
  const create = world.ask.metadata.at(-1);
  expect(create).toHaveProperty("screen.layer", "New list");
  expect(create).toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Create list", consequence: "outward" })]));
  expect(review.receipts).toHaveLength(1);
  expect(world.reminders.lists.map(({ name }) => name)).toEqual(original);
  await dock.getByRole("button", { name: "Decline", exact: true }).click();
  await expect.element(dock.getByRole("button", { name: "Approve", exact: true })).not.toBeInTheDocument();

  await userEvent.keyboard("{Escape}");
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await expect.element(name).toHaveValue("Weekend errands");
  await userEvent.keyboard("{Escape}");
  await expect.element(editor).not.toBeInTheDocument();

  await page.getByRole("button", { name: "Manage Archived errands", exact: true }).click();
  await page.getByRole("menuitem", { name: "Delete list", exact: true }).click();
  const confirmation = page.getByRole("dialog", { name: /^Delete .*Archived errands/ });
  await expect.element(confirmation.getByRole("button", { name: "Delete list", exact: true })).toBeVisible();
  await expect.element(confirmation.getByRole("region", { name: "Ask Alpha", exact: true })).not.toBeInTheDocument();
  const described = seeScreen(document);
  expect(described?.layer).toBe("Delete “Archived errands”?");
  expect(described?.controls.map(({ control }) => control)).toEqual([
    { role: "button", label: "Delete list", consequence: "destructive", answers: true },
    { role: "button", label: "Cancel" },
    { role: "button", label: "Cancel delete list" },
  ]);
  await confirmation.getByRole("button", { name: "Cancel", exact: true }).click();
  await expect.element(confirmation).not.toBeInTheDocument();
  expect(world.reminders.lists.map(({ name }) => name)).toEqual(original);
});
