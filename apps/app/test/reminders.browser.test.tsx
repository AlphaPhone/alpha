import { NOT_DISPATCHED } from "@elizaos/agent";
import { expect, it, onTestFinished } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import type { ThinWebScreenBridge } from "../src/assistant/thin-web-screen.ts";
import { closeAll, coverLifted, later, only, open, openOver, until } from "./alpha.tsx";
import { holdHomeRole, scene, services } from "./fakes/scene.ts";
import { textReview } from "./fakes/text-review.ts";
import { fakeWorld } from "./fakes/world.vibe";
import { bindDirect, deviceReceipts, directProposal, proposeDirect, reviewProposal, setAskFirst } from "./review-support.tsx";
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
  }, { timeout: 10_000 }).toEqual([expect.objectContaining({ outcome: "applied", operationId: "fill-list-name" }) as unknown]);
  const draft = world.ask.metadata.at(-1);
  expect(draft).toMatchObject({ screen: { view: "reminders", layer: "New list" } });
  expect(draft).toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Name", role: "field" }) as unknown]) as unknown);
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
  expect(create).toHaveProperty("screen.controls", expect.arrayContaining([expect.objectContaining({ label: "Create list", consequence: "outward" }) as unknown]) as unknown);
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

it('Works a packaged Reminders list draft (spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, image: true };
  world.reminders.lists.push({ id: "archived", name: "Archived errands", color: "accent", icon: "list", isDefault: false, order: 1, createdAtMs: world.now, updatedAtMs: world.now });
  const kept = structuredClone(world.reminders.lists);
  const releaseSave = Promise.withResolvers<void>();
  onTestFinished(() => releaseSave.resolve());
  const { agent } = services(world);
  let acceptingSave = false;
  let reads = 0;
  const { alpha } = await openOver(fakeWorld(world, { agent: async (request) => {
    const path = new URL(request.url).pathname;
    if (request.method === "GET" && path === "/api/alpha/reminders") reads += 1;
    if (request.method === "PATCH" && path === "/api/alpha/reminders/lists/archived") {
      acceptingSave = true;
      await releaseSave.promise;
    }
    return agent(request);
  } }), only("view:Reminders", "notice"), { world, surface: { mode: "app", view: "Reminders" } });
  const view = () => document.querySelector('[data-alpha-thin-layer="reminders-lists"]');
  const lists = page.getByRole("region", { name: "Reminders", exact: true });
  const openList = lists.getByRole("button", { name: "New list", exact: true });
  const editor = page.getByRole("dialog", { name: "New list", exact: true });
  const name = editor.getByRole("textbox", { name: "Name", exact: true });
  const close = editor.getByRole("button", { name: "Close list editor", exact: true });
  const host: Window & { alphaThinScreen?: ThinWebScreenBridge } = window;
  const bridge = () => host.alphaThinScreen;
  const closeId = () => bridge()?.read()?.offer?.controls.find(({ label }) => label === "Close list editor")?.id;
  await expect.element(openList).toBeEnabled();
  const originalView = view();
  await openList.click();
  await expect.element(close).toBeEnabled();
  await name.fill("An unsaved old list");
  await expect.poll(closeId, { timeout: 3_000 }).toBeDefined();
  const stale = closeId() ?? "";
  await close.click();
  await expect.element(editor).not.toBeInTheDocument();
  await openList.click();
  await expect.element(name).toHaveValue("");
  await name.fill("An unsaved current list");
  await expect.poll(closeId).toBeDefined();
  const current = closeId() ?? "";
  expect(current).not.toBe(stale);
  expect(bridge()?.perform(stale)).toBe("refused");
  await expect.element(name).toHaveValue("An unsaved current list");
  const outcome = bridge()?.perform(current);
  await expect.poll(() => outcome === "pending" ? bridge()?.status(current) : outcome).toBe("applied");
  await expect.element(editor).not.toBeInTheDocument();
  expect(view()).toBe(originalView);
  expect(world.reminders.lists).toEqual(kept);

  await lists.getByRole("button", { name: "Manage Archived errands", exact: true }).click();
  await page.getByRole("menuitem", { name: "Rename list", exact: true }).click();
  const listEdit = page.getByRole("dialog", { name: "Edit list", exact: true });
  const editName = listEdit.getByRole("textbox", { name: "Name", exact: true });
  const save = listEdit.getByRole("button", { name: "Save list", exact: true });
  await editName.fill("Weekend errands");
  await expect.element(save).toBeEnabled();
  const prepareSave = async (previousName: string, nextName: string) => {
    const currentBridge = bridge();
    const captured = currentBridge?.read();
    const id = captured?.reviewOffer?.controls.find(({ label }) => label === "Save list")?.id;
    if (!currentBridge || !id) throw new Error("The visible Save list has no review handle");
    expect(JSON.stringify(captured)).not.toContain(previousName);
    expect(JSON.stringify(captured)).not.toContain(nextName);
    expect(currentBridge.perform(id)).toBe("refused");
    expect(currentBridge.prepare(id)).toBe("pending");
    await expect.poll(() => currentBridge.reviewStatus(id)).toMatchObject({ status: "prepared", reviewTitle: "Save list",
      reviewDetail: expect.stringContaining(`Save “${previousName}” as “${nextName}”.`) as unknown });
    const review = currentBridge.reviewStatus(id);
    if (typeof review === "string") throw new Error("The exact list review was not prepared");
    return { currentBridge, nonce: review.reviewNonce };
  };
  const staleSave = await prepareSave("Archived errands", "Weekend errands");
  await editName.fill("A different list name");
  await editName.fill("Weekend errands");
  expect(staleSave.currentBridge.commit(staleSave.nonce)).toBe("refused");
  expect(world.reminders.lists).toEqual(kept);
  const beforeRefresh = reads;
  await later(alpha, 30_100);
  await expect.poll(() => reads).toBeGreaterThan(beforeRefresh);
  await expect.element(save).toBeEnabled();
  const approvedSave = await prepareSave("Archived errands", "Weekend errands");
  const beforeApprovalRefresh = reads;
  await later(alpha, 30_100);
  await expect.poll(() => reads).toBeGreaterThan(beforeApprovalRefresh);
  await expect.element(save).toBeEnabled();
  expect(approvedSave.currentBridge.commit(approvedSave.nonce)).toBe("pending");
  await expect.poll(() => acceptingSave).toBe(true);
  expect(approvedSave.currentBridge.status(approvedSave.nonce)).toBe("pending");
  expect(world.reminders.lists).toEqual(kept);
  await expect.element(listEdit).toBeVisible();
  releaseSave.resolve();
  await expect.poll(() => approvedSave.currentBridge.status(approvedSave.nonce)).toBe("applied");
  await expect.element(listEdit).not.toBeInTheDocument();
  await expect.element(lists.getByRole("button", { name: "Manage Weekend errands", exact: true })).toBeVisible();
  expect(view()).toBe(originalView);
  expect(world.reminders.lists).toMatchObject([kept[0], { id: "archived", name: "Weekend errands" }]);
  expect(approvedSave.currentBridge.commit(approvedSave.nonce)).toBe("refused");

  await lists.getByRole("button", { name: /^Weekend errands/u }).click();
  await expect.element(lists.getByRole("heading", { name: "Weekend errands", exact: true })).toBeVisible();
  const itemsView = document.querySelector('[data-alpha-thin-layer="reminders-items"]');
  await lists.getByRole("button", { name: "List options", exact: true }).click();
  await page.getByRole("menuitem", { name: "Rename list", exact: true }).click();
  await editName.fill("Trip errands");
  const insideList = await prepareSave("Weekend errands", "Trip errands");
  expect(insideList.currentBridge.commit(insideList.nonce)).toBe("pending");
  await expect.poll(() => insideList.currentBridge.status(insideList.nonce)).toBe("applied");
  await expect.element(lists.getByRole("heading", { name: "Trip errands", exact: true })).toBeVisible();
  expect(document.querySelector('[data-alpha-thin-layer="reminders-items"]')).toBe(itemsView);
  expect(world.reminders.lists).toMatchObject([kept[0], { id: "archived", name: "Trip errands" }]);

  await lists.getByRole("button", { name: "Back", exact: true }).click();
  await openList.click();
  const create = editor.getByRole("button", { name: "Create list", exact: true });
  await name.fill("Review fixture errands");
  await expect.element(create).toBeEnabled();
  const createBridge = bridge();
  const offerToCreate = createBridge?.read();
  const createId = offerToCreate?.reviewOffer?.controls.find(({ label }) => label === "Create list")?.id;
  if (!createBridge || !createId) throw new Error("The visible Create list has no review handle");
  expect(JSON.stringify(offerToCreate)).not.toContain("Review fixture errands");
  expect(createBridge.perform(createId)).toBe("refused");
  expect(createBridge.prepare(createId)).toBe("pending");
  await expect.poll(() => createBridge.reviewStatus(createId)).toMatchObject({ status: "prepared", reviewTitle: "Create list",
    reviewDetail: expect.stringContaining('Create “Review fixture errands”.') as unknown });
  const createReview = createBridge.reviewStatus(createId);
  if (typeof createReview === "string") throw new Error("The exact new list review was not prepared");
  expect(world.reminders.lists).toHaveLength(2);
  expect(createBridge.commit(createReview.reviewNonce)).toBe("pending");
  await expect.poll(() => createBridge.status(createReview.reviewNonce)).toBe("applied");
  await expect.element(editor).not.toBeInTheDocument();
  await expect.element(lists.getByRole("button", { name: "Manage Review fixture errands", exact: true })).toBeVisible();
  expect(world.reminders.lists).toMatchObject([kept[0], { id: "archived", name: "Trip errands" }, { name: "Review fixture errands" }]);
  expect(createBridge.commit(createReview.reviewNonce)).toBe("refused");
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask Alpha from a reminder and its repeat page (spec/app/reminders/editor.md, "Story: Create and edit a reminder safely")', async () => {
  onTestFinished(closeAll);
  await page.viewport(412, 915);
  const world = { ...scene(), phone: true, image: true };
  holdHomeRole(world);
  const title = "Pack passport";
  const review = textReview(world.notes.owner, "fill-reminder-title", { type: "screen_fill", label: "Title", value: title });
  world.telephony.textReview = review;
  world.ask.metadata = [];
  const { alpha } = await open(world, only("home", "assistant", "notice", "view:Reminders"));
  const asking = assistant.runtime(alpha);
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await page.getByRole("navigation", { name: "Apps on Home" }).getByRole("button", { name: "Reminders", exact: true }).click();
  await until(alpha, asking, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Reminders");
  await page.getByRole("button", { name: "New reminder", exact: true }).click();
  const form = page.getByRole("main", { name: "New reminder", exact: true });
  const repeat = page.getByRole("main", { name: "Repeat", exact: true });
  const name = form.getByRole("textbox", { name: "Title", exact: true });
  await form.getByRole("switch", { name: "Date", exact: true }).click();
  await expect.element(form.getByRole("button", { name: /^Repeat/ })).toBeVisible();

  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const composer = dock.getByRole("textbox", { name: "Message Alpha" });
  const send = async (prompt: string, next: () => readonly unknown[]) => {
    const openConversation = dock.getByRole("button", { name: "Open conversation", exact: true });
    if (openConversation.query() !== null) await openConversation.click();
    Object.assign(world.ask, { nextReplyChunks: ["Working on the open reminder."], nextActions: next });
    await composer.fill(prompt);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await until(alpha, asking, Conversation, ({ turn }) => turn.reply === "Complete");
  };
  const propose = (id: string, operation: Parameters<typeof proposeDirect>[3]) => proposeDirect(world, review, id, operation);

  await send(`Fill Title with ${title}`, () => bindDirect(world, review));
  await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ operationId: "fill-reminder-title", outcome: "applied" }) as unknown]);
  await expect.element(name).toHaveValue(title);

  await send("Press Time", propose("open-reminder-time", { type: "screen_press", label: "Time" }));
  expect(world.ask.metadata.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Time", role: "toggle", value: "off" }) as unknown,
  ]) as unknown);
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({ operationId: "open-reminder-time", outcome: "applied" }) as unknown]) as unknown);
  const dueTime = form.getByLabelText("Due time", { exact: true });
  await expect.element(dueTime).toHaveValue("09:00");
  await send("Fill Due time with 14:30", propose("fill-reminder-time", { type: "screen_fill", label: "Due time", value: "14:30" }));
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({ operationId: "fill-reminder-time", outcome: "applied" }) as unknown]) as unknown);
  await expect.element(dueTime).toHaveValue("14:30");

  await send("Press Repeat", propose("open-reminder-repeat", { type: "screen_press", label: "Repeat" }));
  expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { view: "reminders", text: expect.stringContaining("New reminder") as unknown, controls: expect.arrayContaining([
    expect.objectContaining({ label: "Repeat", role: "button", value: "Never" }) as unknown,
    expect.objectContaining({ label: "Alert", role: "button", value: "At due time" }) as unknown,
    expect.objectContaining({ label: "List", role: "button", value: "Reminders" }) as unknown,
    expect.objectContaining({ label: "Priority", role: "button", value: "None" }) as unknown,
    expect.objectContaining({ label: "Save", role: "button", consequence: "outward" }) as unknown,
  ]) as unknown } });
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({ operationId: "open-reminder-repeat", outcome: "applied" }) as unknown]) as unknown);
  await expect.element(repeat.getByRole("button", { name: "Weekends", exact: true })).toBeVisible();

  await send("Press Weekends", propose("choose-reminder-weekends", { type: "screen_press", label: "Weekends" }));
  expect(world.ask.metadata.at(-1)).toMatchObject({ screen: { view: "reminders", text: expect.stringContaining("Repeat") as unknown, controls: expect.arrayContaining([
    expect.objectContaining({ label: "Weekends", role: "toggle" }) as unknown,
  ]) as unknown } });
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({ operationId: "choose-reminder-weekends", outcome: "applied" }) as unknown]) as unknown);
  await expect.element(form.getByRole("button", { name: /^Repeat.*Weekends/ })).toBeVisible();
  expect(world.reminders.items).toEqual([]);

  await send("Press Save", propose("stale-reminder-save", { type: "screen_press", label: "Save" }));
  const approve = dock.getByRole("button", { name: "Approve", exact: true });
  await expect.element(approve).toBeVisible();
  await expect.element(dock.getByText(`Title: ${title}`, { exact: false })).toBeVisible();
  const updated = "Pack passport and tickets";
  await name.fill(updated);
  await approve.click();
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({
    operationId: "stale-reminder-save", outcome: "failed", code: NOT_DISPATCHED,
  }) as unknown]) as unknown);
  expect(world.reminders.items).toEqual([]);

  await send("Press Save", propose("review-reminder-save", { type: "screen_press", label: "Save" }));
  await expect.element(approve).toBeVisible();
  await expect.element(dock.getByText(`Title: ${updated}`, { exact: false })).toBeVisible();
  await dock.getByRole("button", { name: "Decline", exact: true }).click();
  await expect.element(approve).not.toBeInTheDocument();
  await expect.element(name).toHaveValue(updated);
  expect(world.reminders.items).toEqual([]);
});

it('Opens the second saved reminder from Launcher (spec/app/reminders/editor.md, "Story: Create and edit a reminder safely")', async () => {
  onTestFinished(closeAll);
  await page.viewport(412, 915);
  const world = { ...scene(), phone: true, image: true };
  holdHomeRole(world);
  const list = { id: "lab-errands", name: "Synthetic errands", color: "accent", icon: "list", isDefault: false, order: 1, createdAtMs: world.now, updatedAtMs: world.now } as const;
  const first = {
    id: "saved-fixture-first", listId: list.id, title: "Private first errand", notes: "Private first notes", dueDate: "2026-12-19",
    dueMinute: null, alertMinutes: null, recurrence: "none", priority: "none", flagged: false, subtasks: [],
    completed: false, completedAtMs: null, snoozedUntilMs: null, notifiedAtMs: null, agentTaskId: null,
    revision: 1, createdAtMs: world.now, updatedAtMs: world.now,
  } as const;
  const second = { ...first, id: "saved-fixture-second", title: "Private second errand", notes: "Private second notes", dueDate: "2026-12-20" } as const;
  world.reminders.lists.push(list);
  world.reminders.items.push(second, first);
  const opening = { type: "screen_press", label: "Open reminder in position 2" } as const;
  const review = textReview(world.notes.owner, "open-second-reminder", opening);
  world.telephony.textReview = review;
  world.ask.metadata = [];
  const writes: string[] = [];
  const { agent } = services(world);
  const { alpha } = await openOver(fakeWorld(world, { agent: (request) => {
    const path = new URL(request.url).pathname;
    if (path.startsWith("/api/alpha/reminders/") && request.method !== "GET") writes.push(`${request.method} ${path}`);
    return agent(request);
  } }), only("home", "assistant", "notice", "view:Reminders"), { world });
  const asking = assistant.runtime(alpha);
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await page.getByRole("navigation", { name: "Apps on Home" }).getByRole("button", { name: "Reminders", exact: true }).click();
  await until(alpha, asking, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Reminders");
  await page.getByRole("button", { name: `${list.name} 2`, exact: true }).click();
  const heading = page.getByRole("heading", { name: list.name, exact: true });
  await expect.element(heading).toBeVisible();
  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  await dock.getByRole("button", { name: "Open conversation", exact: true }).click();
  const send = async (label: string, next: () => readonly unknown[]) => {
    Object.assign(world.ask, { nextReplyChunks: ["Working on the visible reminder."], nextActions: next });
    await dock.getByRole("textbox", { name: "Message Alpha" }).fill(`Press ${label}`);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await until(alpha, asking, Conversation, ({ turn }) => turn.reply === "Complete");
  };

  await send(opening.label, () => bindDirect(world, review));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "open-second-reminder", outcome: "applied" }));
  expect(JSON.stringify(world.ask.metadata.at(-1))).toMatch(/Open reminder in position 1.*Open reminder in position 2/u);
  const editor = page.getByRole("group", { name: "Edit reminder", exact: true });
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(second.title);
  await expect.element(editor.getByRole("textbox", { name: "Notes", exact: true })).toHaveValue(second.notes);
  await send("Back", proposeDirect(world, review, "back-to-saved-reminders", { type: "screen_press", label: "Back" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "back-to-saved-reminders", outcome: "applied" }));
  await expect.element(heading).toBeVisible();
  await expect.element(page.getByText(first.title, { exact: true })).toBeVisible();
  await expect.element(page.getByText(second.title, { exact: true })).toBeVisible();
  expect(JSON.stringify(world.ask.metadata)).not.toMatch(/Private first errand|Private first notes|Private second errand|Private second notes/u);
  expect([writes, world.reminders.items]).toEqual([[], [second, first]]);
}, 30_000);
