import "../src/main.css";
import { NOT_DISPATCHED } from "@elizaos/agent";
import { expect, it, onTestFinished } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Reminders } from "../gen/app__reminders.effect.vibe";
import { Machine as Editor } from "../gen/app__reminders__editor.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { seeScreen } from "../src/assistant/screen-dom.ts";
import type { SuiteWebScreenBridge } from "../src/assistant/suite-web-screen.ts";
import reminders from "../src/reminders/index.tsx";
import { saveReminderDraft, syncRemindersNow, toggleReminderFlag } from "../src/reminders/reminders.vibe";
import { bindDirect, deviceReceipts, directProposal, proposeDirect, reviewProposal, setAskFirst } from "./review-support.tsx";
import { fakeWorld } from "./fakes/world.vibe";
import { textReview } from "./fakes/text-review.ts";
import { holdHomeRole, scene, services } from "./fakes/scene.ts";
import { closeAll, coverLifted, later, only, open, openOver, until } from "./alpha.tsx";

async function openRemindersOnHome(
  world: ReturnType<typeof scene>,
  mode: "watch-launcher" | "watch-app",
  held?: { readonly path: string; readonly release: Promise<void> },
) {
  const writes: string[] = [];
  const { agent } = services(world);
  const watchAgent = async (request: Request) => {
    const pathname = new URL(request.url).pathname;
    if (pathname.startsWith("/api/alpha/reminders/") && request.method !== "GET") {
      writes.push(`${request.method} ${pathname}`);
      if (held?.path === pathname) await held.release;
    }
    return agent(request);
  };
  const opened = mode === "watch-app"
    ? await openOver(fakeWorld(world, { agent: watchAgent }), only("view:Reminders", "notice"), { world, surface: { mode: "app", view: "Reminders" } })
    : await openOver(fakeWorld(world, { agent: watchAgent }), only("home", "assistant", "notice", "view:Reminders"), { world });
  const { alpha } = opened;
  const asking = mode === "watch-app" ? undefined : assistant.runtime(alpha);
  if (asking !== undefined) {
    await coverLifted(alpha);
    await setAskFirst(alpha, false);
    await page.getByRole("navigation", { name: "Apps on Home" }).getByRole("button", { name: "Reminders", exact: true }).click();
    await until(alpha, asking, Conversation, (state) => state.ready && state.context.showing.tag === "App" && state.context.showing.view === "Reminders");
  }
  return { alpha, asking, writes, close: opened.close };
}

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"; spec/app/shell/layers.md, "Story: Keep a sheet or a dialog above the phone"
it('Ask while making a Reminders list (spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, image: true, now: new Date(2026, 11, 8, 23, 59).getTime() };
  world.settings.roles = world.settings.roles.map((role) => role.role === "home" ? { ...role, held: true, holders: ["ai.alphacompute.alphaphone"] } : role);
  world.reminders.lists.push({ id: "archived", name: "Archived errands", color: "accent", icon: "list", isDefault: false, order: 1, createdAtMs: world.now, updatedAtMs: world.now });
  const original = world.reminders.lists.map(({ name }) => name);
  const review = textReview(world.notes.owner, "fill-list-name", { type: "screen_fill", label: "Name", value: "Weekend errands" });
  world.telephony.textReview = review;
  const { alpha } = await open(world, only("home", "assistant", "notice", "view:Reminders"));
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Reminders" })));

  await expect.poll(() => seeScreen(document)?.controls
    .filter(({ control }) => control.role === "button" && original.includes(control.label))
    .map(({ control }) => [control.label, control.value])).toEqual(original.map((label) => [label, "0"]));
  await page.getByRole("button", { name: "New list", exact: true }).click();
  const editor = page.getByRole("dialog", { name: "New list", exact: true });
  const name = editor.getByRole("textbox", { name: "Name", exact: true });
  const dock = editor.getByRole("region", { name: "Ask Alpha", exact: true });
  const composer = dock.getByRole("textbox", { name: "Message Alpha" });
  const send = dock.getByRole("button", { name: "Send", exact: true });
  const opener = dock.getByRole("button", { name: "Open conversation" });
  const reachable = (target: Element) => {
    const box = target.getBoundingClientRect();
    return target.contains(document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2));
  };
  await name.click();
  await page.viewport(390, 550);
  window.dispatchEvent(new CustomEvent("alpha-insets", { detail: { keyboard: true } }));
  await expect.poll(() => reachable(name.element()) && reachable(opener.element())).toBe(true);
  await opener.click();
  await composer.click();
  await userEvent.keyboard("Fill Name with Weekend errands");
  await expect.element(name).toHaveValue("");
  await expect.poll(() => reachable(name.element()) && reachable(send.element())).toBe(true);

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
  const createList = editor.getByRole("button", { name: "Create list", exact: true });
  await page.viewport(390, 320);
  name.element().scrollIntoView({ block: "center" });
  await expect.poll(() => reachable(name.element())).toBe(true);
  createList.element().scrollIntoView({ block: "center" });
  await expect.poll(() => reachable(createList.element())).toBe(true);
  composer.element().scrollIntoView({ block: "nearest" });
  await expect.poll(() => reachable(composer.element())).toBe(true);
  await page.viewport(390, 550);
  createList.element().scrollIntoView({ block: "nearest" });
  await expect.poll(() => reachable(createList.element()) && reachable(composer.element())).toBe(true);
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
  window.dispatchEvent(new CustomEvent("alpha-insets", { detail: { keyboard: false } }));
  await page.viewport(390, 844);
  await expect.element(name).toHaveValue("Weekend errands");
  const visit = () => screenVisit(screenShown("reminders", 1, false, true, false), "Press Cancel");
  const before = visit();
  await name.fill("Different list");
  await name.fill("Weekend errands");
  const restored = visit();
  for (const label of ["Cancel", "Close list editor", "Create list"]) {
    const action = { type: "screen_press", label } as const;
    expect(screenRunNow(action, true, before)).toBe("ControlNotRun");
    expect(screenRunNow(action, false, restored)).toBe(label === "Create list" ? "ControlNeedsReview" : "ControlRunsNow");
  }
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
  const date = { type: "screen_press", label: "Tomorrow" } as const;
  const beforeMidnight = screenVisit(screenShown("reminders", 1, false, true, false), "Press Tomorrow");
  expect(screenRunNow(date, false, beforeMidnight)).toBe("ControlRunsNow");
  await later(alpha, 120_000);
  expect(screenRunNow(date, false, beforeMidnight)).toBe("ControlNotRun");
  expect(screenRunNow(date, false, screenVisit(screenShown("reminders", 1, false, true, false), "Press Tomorrow"))).toBe("ControlRunsNow");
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
  const view = () => document.querySelector('[data-alpha-suite-layer="reminders-lists"]');
  const lists = page.getByRole("region", { name: "Reminders", exact: true });
  const openList = lists.getByRole("button", { name: "New list", exact: true });
  const editor = page.getByRole("dialog", { name: "New list", exact: true });
  const name = editor.getByRole("textbox", { name: "Name", exact: true });
  const close = editor.getByRole("button", { name: "Close list editor", exact: true });
  const host: Window & { alphaSuiteScreen?: SuiteWebScreenBridge } = window;
  const bridge = () => host.alphaSuiteScreen;
  const closeId = (target = "Close list editor") => bridge()?.read()?.offer?.controls.find(({ label }) => label === target)?.id;
  await expect.element(openList).toBeEnabled();
  const originalView = view();
  await openList.click();
  await expect.element(close).toBeEnabled();
  await name.fill("An unsaved old list");
  await expect.poll(() => closeId(), { timeout: 3_000 }).toBeDefined();
  const stale = closeId() ?? "";
  await close.click();
  await expect.element(editor).not.toBeInTheDocument();
  await openList.click();
  await expect.element(name).toHaveValue("");
  await name.fill("An unsaved current list");
  await expect.poll(() => closeId()).toBeDefined();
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
  const itemsView = document.querySelector('[data-alpha-suite-layer="reminders-items"]');
  const renameFromList = async () => {
    await lists.getByRole("button", { name: "List options", exact: true }).click();
    await page.getByRole("menuitem", { name: "Rename list", exact: true }).click();
    await expect.element(editName).toHaveValue("Weekend errands");
  };
  await renameFromList();
  await editName.fill("Discard this name");
  await expect.poll(() => closeId("Cancel")).toBeDefined();
  for (const [control, value] of [["Cancel", undefined], ["Name", "Obsolete"]] as const) {
    const staleEdit = closeId(control) ?? "";
    expect(staleEdit).not.toBe("");
    await editName.fill("Keep this draft");
    await editName.fill("Discard this name");
    expect(bridge()?.perform(staleEdit, value)).toBe("refused");
    await expect.element(editName).toHaveValue("Discard this name");
  }
  const cancel = closeId("Cancel") ?? "";
  const cancelled = bridge()?.perform(cancel);
  await expect.poll(() => cancelled === "pending" ? bridge()?.status(cancel) : cancelled).toBe("applied");
  await expect.element(listEdit).not.toBeInTheDocument();
  expect(document.querySelector('[data-alpha-suite-layer="reminders-items"]')).toBe(itemsView);
  expect(world.reminders.lists).toMatchObject([kept[0], { id: "archived", name: "Weekend errands" }]);
  await renameFromList();
  await editName.fill("Trip errands");
  const insideList = await prepareSave("Weekend errands", "Trip errands");
  expect(insideList.currentBridge.commit(insideList.nonce)).toBe("pending");
  await expect.poll(() => insideList.currentBridge.status(insideList.nonce)).toBe("applied");
  await expect.element(lists.getByRole("heading", { name: "Trip errands", exact: true })).toBeVisible();
  expect(document.querySelector('[data-alpha-suite-layer="reminders-items"]')).toBe(itemsView);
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
  const world = { ...scene(), phone: true, image: true, now: new Date(2026, 11, 8, 23, 59).getTime() };
  holdHomeRole(world);
  const title = "Pack passport";
  world.reminders.mirrorDatedItems = true;
  const list = { id: "private-travel", name: "Confidential travel", color: "accent", icon: "list", isDefault: false, order: 1, createdAtMs: world.now, updatedAtMs: world.now } as const;
  world.reminders.lists.push(list);
  const schedules = [...world.reminders.scheduled];
  const review = textReview(world.notes.owner, "fill-reminder-title", { type: "screen_fill", label: "Title", value: title });
  world.telephony.textReview = review;
  world.ask.metadata = [];
  const creating = Promise.withResolvers<void>();
  onTestFinished(() => creating.resolve());
  const path = "/api/alpha/reminders/items";
  const held = { path, release: creating.promise };
  const { alpha, asking, writes } = await openRemindersOnHome(world, "watch-launcher", held);
  if (!asking) throw new Error("Expected launcher assistant runtime");
  await page.getByRole("button", { name: "New reminder", exact: true }).click();
  const form = page.getByRole("main", { name: "New reminder", exact: true });
  const repeat = page.getByRole("main", { name: "Repeat", exact: true });
  const name = form.getByRole("textbox", { name: "Title", exact: true });
  await expect.element(name).toBeEnabled();
  const tomorrow = { type: "screen_press", label: "Tomorrow" } as const;
  const visit = () => screenVisit(screenShown("reminders", 1, false, true, false), "Press Tomorrow");
  const beforeEdit = visit();
  expect(screenRunNow(tomorrow, false, beforeEdit)).toBe("ControlRunsNow");
  await name.fill("Owner edit");
  expect(screenRunNow(tomorrow, false, beforeEdit)).toBe("ControlNotRun");
  const beforeMidnight = visit();
  expect(screenRunNow(tomorrow, false, beforeMidnight)).toBe("ControlRunsNow");
  await later(alpha, 120_000);
  expect(screenRunNow(tomorrow, false, beforeMidnight)).toBe("ControlNotRun");
  expect(screenRunNow(tomorrow, false, visit())).toBe("ControlRunsNow");
  await name.fill("");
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

  const dateField = form.getByLabelText("Due date", { exact: true });
  const tomorrowChip = form.getByRole("button", { name: "Tomorrow", exact: true });
  tomorrowChip.element().addEventListener("click", (event) => event.stopPropagation(), { once: true });
  await send("Press Tomorrow", propose("interrupted-tomorrow", tomorrow));
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({
    operationId: "interrupted-tomorrow", outcome: "failed", code: NOT_DISPATCHED,
  }) as unknown]) as unknown);
  await expect.element(dateField).toHaveValue("2026-12-09");
  await send("Press Tomorrow", propose("choose-tomorrow", tomorrow));
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({ operationId: "choose-tomorrow", outcome: "applied" }) as unknown]) as unknown);
  await expect.element(dateField).toHaveValue("2026-12-10");
  await send("Press Today", propose("restore-today", { type: "screen_press", label: "Today" }));
  await expect.element(dateField).toHaveValue("2026-12-09");

  await send("Press Time", propose("open-reminder-time", { type: "screen_press", label: "Time" }));
  expect(world.ask.metadata.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
    expect.objectContaining({ label: "Time", role: "toggle", value: "off" }) as unknown,
  ]) as unknown);
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({ operationId: "open-reminder-time", outcome: "applied" }) as unknown]) as unknown);
  const dueTime = form.getByLabelText("Due time", { exact: true });
  await expect.element(dueTime).toHaveValue("09:00");
  await send("Press Afternoon (1 PM)", propose("choose-afternoon", { type: "screen_press", label: "Afternoon (1 PM)" }));
  await deviceReceipts(alpha, review).toEqual(expect.arrayContaining([expect.objectContaining({ operationId: "choose-afternoon", outcome: "applied" }) as unknown]) as unknown);
  await expect.element(dueTime).toHaveValue("13:00");
  await expect.element(dateField).toHaveValue("2026-12-09");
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

  await send("Press List", propose("open-reminder-list", { type: "screen_press", label: "List" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "open-reminder-list", outcome: "applied" }));
  const picker = page.getByRole("main", { name: "List", exact: true });
  const choice = picker.getByRole("button", { name: list.name, exact: true });
  await expect.element(choice).toBeVisible();
  const label = "Select list in position 2";
  await send(`Press ${label}`, propose("choose-reminder-list", { type: "screen_press", label }));
  const approve = dock.getByRole("button", { name: "Approve", exact: true });
  await expect.element(approve).toBeVisible();
  await expect.element(choice).toBeVisible();
  const offered = world.ask.metadata.at(-1);
  expect(offered).toHaveProperty("screen.controls", expect.arrayContaining([1, 2].map((position) => ({
    role: "button", label: `Select list in position ${position}`, consequence: "destructive",
  }))) as unknown);
  expect(JSON.stringify(offered)).not.toMatch(/private-travel|Confidential travel/u);
  await approve.click();
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "choose-reminder-list", outcome: "applied" }));
  await expect.element(form.getByText(list.name, { exact: true })).toBeVisible();
  await expect.element(name).toHaveValue(title);
  await expect.element(dueTime).toHaveValue("14:30");
  expect([world.reminders.items, [...world.reminders.scheduled]]).toEqual([[], schedules]);

  await send("Press Save", propose("stale-reminder-save", { type: "screen_press", label: "Save" }));
  expect(JSON.stringify(world.ask.metadata.at(-1))).not.toMatch(/private-travel|Confidential travel/u);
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

  const runtime = reminders.runtime(alpha);
  const saving = runtime.runPromise(saveReminderDraft());
  await expect.poll(() => writes).toEqual([`POST ${path}`]);
  await send("Fill Due time with 16:15", propose("edit-during-create", { type: "screen_fill", label: "Due time", value: "16:15" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "edit-during-create", outcome: "applied" }));
  creating.resolve();
  await saving;
  expect(world.reminders.items).toMatchObject([{ title: updated, revision: 2, dueMinute: 870, listId: list.id }]);
  const id = world.reminders.items[0].id;
  await send("Press List", propose("open-list-after-create", { type: "screen_press", label: "List" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "open-list-after-create", outcome: "applied" }));
  const first = "Select list in position 1";
  await send(`Press ${first}`, propose("move-after-create", { type: "screen_press", label: first }));
  await approve.click();
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "move-after-create", outcome: "applied" }));
  const updating = Promise.withResolvers<void>();
  onTestFinished(() => updating.resolve());
  held.path = `${path}/${id}`;
  held.release = updating.promise;
  const moving = runtime.runPromise(saveReminderDraft());
  await expect.poll(() => writes).toEqual([`POST ${path}`, `PATCH ${held.path}`]);
  await send("Fill Due time with 17:15", propose("edit-during-move", { type: "screen_fill", label: "Due time", value: "17:15" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "edit-during-move", outcome: "applied" }));
  updating.resolve();
  await moving;
  expect(world.reminders.items).toMatchObject([{ id, title: updated, revision: 3, agentTaskId: `task-${id}`, dueMinute: 975, listId: world.reminders.lists[0].id }]);
  const otherTitle = "New packing list";
  world.reminders.items[0] = { ...world.reminders.items[0], title: otherTitle, revision: 4 };
  world.reminders.version += 1;
  await runtime.runPromise(syncRemindersNow());
  await until(alpha, runtime, Reminders, (state) => state.sync.status === "Loaded" && !state.again);
  await runtime.runPromise(saveReminderDraft());
  await dock.getByRole("button", { name: "Minimize chat", exact: true }).click();
  await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  await page.getByRole("button", { name: "Use saved", exact: true }).click();
  await expect.element(page.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(otherTitle);
  await send("Press List", propose("open-list-after-conflict", { type: "screen_press", label: "List" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "open-list-after-conflict", outcome: "applied" }));
  await send(`Press ${label}`, propose("select-after-conflict", { type: "screen_press", label }));
  await expect.element(approve).toBeVisible();
  await dock.getByRole("button", { name: "Decline", exact: true }).click();
  expect(writes).toEqual([`POST ${path}`, `PATCH ${path}/${id}`]);
}, 45_000);

it('Opens saved reminders by their visible position from Launcher (spec/app/reminders/editor.md, "Story: Create and edit a reminder safely")', async () => {
  onTestFinished(closeAll);
  await page.viewport(412, 915);
  const world = { ...scene(), phone: true, image: true, now: new Date(2026, 11, 19, 10, 0).getTime() };
  holdHomeRole(world);
  const list = { id: "lab-errands", name: "Synthetic errands", color: "accent", icon: "list", isDefault: false, order: 1, createdAtMs: world.now, updatedAtMs: world.now } as const;
  const first = {
    id: "saved-fixture-first", listId: list.id, title: "Private first errand", notes: "Private first notes", dueDate: "2026-12-19",
    dueMinute: null, alertMinutes: null, recurrence: "none", priority: "none", flagged: false, subtasks: [],
    completed: false, completedAtMs: null, snoozedUntilMs: null, notifiedAtMs: null, agentTaskId: null,
    revision: 1, createdAtMs: world.now, updatedAtMs: world.now,
  } as const;
  const second = { ...first, id: "saved-fixture-second", title: "Private second errand", notes: "Private second notes", dueDate: "2026-12-20", dueMinute: 540 } as const;
  const defaultItem = { ...first, id: "saved-fixture-default", listId: "default", title: "Private default task", notes: "Private default notes", dueDate: "2026-12-21" } as const;
  world.reminders.lists.push(list);
  world.reminders.items.push(second, defaultItem, first);
  const opening = { type: "screen_press", label: "Open reminder in position 2" } as const;
  const review = textReview(world.notes.owner, "open-second-reminder", opening);
  world.telephony.textReview = review;
  world.ask.metadata = [];
  const prior = Promise.withResolvers<void>();
  onTestFinished(() => prior.resolve());
  const path = `/api/alpha/reminders/items/${first.id}`;
  const { alpha, asking, writes } = await openRemindersOnHome(world, "watch-launcher", { path, release: prior.promise });
  if (!asking) throw new Error("Expected launcher assistant runtime");
  await page.getByRole("button", { name: `${list.name} 2`, exact: true }).click();
  const heading = page.getByRole("heading", { name: list.name, exact: true });
  const resultsArea = page.getByRole("region", { name: "Reminders", exact: true });
  const savedRows = resultsArea.filter({ has: heading });
  await expect.element(heading).toBeVisible();
  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const openConversation = dock.getByRole("button", { name: "Open conversation", exact: true });
  const minimize = dock.getByRole("button", { name: "Minimize chat", exact: true });
  const smartLists = resultsArea.getByRole("region", { name: "Smart lists", exact: true });
  await openConversation.click();
  const send = async (prompt: string, next: () => readonly unknown[]) => {
    Object.assign(world.ask, { nextReplyChunks: ["Working on the visible reminder."], nextActions: next });
    await dock.getByRole("textbox", { name: "Message Alpha" }).fill(prompt);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await until(alpha, asking, Conversation, ({ turn }) => turn.reply === "Complete");
  };

  await send(`Press ${opening.label}`, () => bindDirect(world, review));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "open-second-reminder", outcome: "applied" }));
  expect(JSON.stringify(world.ask.metadata.at(-1))).toMatch(/Open reminder in position 1.*Open reminder in position 2/u);
  const editor = page.getByRole("group", { name: "Edit reminder", exact: true });
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(second.title);
  await expect.element(editor.getByRole("textbox", { name: "Notes", exact: true })).toHaveValue(second.notes);
  await send("Press Back", proposeDirect(world, review, "back-to-saved-reminders", { type: "screen_press", label: "Back" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "back-to-saved-reminders", outcome: "applied" }));
  await expect.element(heading).toBeVisible();
  await expect.element(savedRows.getByText(first.title, { exact: true })).toBeVisible();
  await expect.element(savedRows.getByText(second.title, { exact: true })).toBeVisible();
  expect(JSON.stringify(world.ask.metadata)).not.toMatch(/Private first errand|Private first notes|Private second errand|Private second notes/u);

  await minimize.click();
  await savedRows.getByRole("button", { name: "Back", exact: true }).click();
  await expect.element(smartLists).toBeVisible();
  const overviewFirst = { type: "screen_press", label: "Open reminder in position 1" } as const;
  await openConversation.click();
  await send(`Press ${overviewFirst.label}`, proposeDirect(world, review, "open-overview-reminder", overviewFirst));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "open-overview-reminder", outcome: "applied" }));
  const overviewTurn = JSON.stringify(world.ask.metadata.at(-1));
  expect(overviewTurn).toContain(overviewFirst.label);
  for (const item of [first, second, defaultItem]) {
    for (const value of [item.id, item.title, item.notes, item.dueDate]) expect(overviewTurn).not.toContain(value);
  }
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(first.title);
  await expect.element(editor.getByRole("textbox", { name: "Notes", exact: true })).toHaveValue(first.notes);
  await send("Press Back", proposeDirect(world, review, "back-to-overview", { type: "screen_press", label: "Back" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "back-to-overview", outcome: "applied" }));
  await expect.element(smartLists).toBeVisible();
  const beforeQuick = screenVisit(screenShown("reminders", 1, false, true, false), `Press ${overviewFirst.label}`);
  expect(screenRunNow(overviewFirst, false, beforeQuick)).toBe("ControlRunsNow");
  // spec/app/reminders/index.md, "Creating, updating and moving a reminder validates its list, due time and recurrence and sends one write at a time"
  const quick = resultsArea.getByRole("textbox", { name: "Quick add reminder", exact: true });
  const quickTitle = "Pack the spare key";
  await send(`Fill Quick add reminder with ${quickTitle}`, proposeDirect(world, review, "draft-quick", {
    type: "screen_fill", label: "Quick add reminder", value: quickTitle,
  }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "draft-quick", outcome: "applied" }));
  await expect.element(quick).toHaveValue(quickTitle);
  await send("Press Quick add today", proposeDirect(world, review, "date-quick", { type: "screen_press", label: "Quick add today" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "date-quick", outcome: "applied" }));
  expect(JSON.stringify(world.ask.metadata.at(-1))).not.toContain(quickTitle);
  await minimize.click();
  await expect.element(resultsArea.getByRole("button", { name: "Today", exact: true })).toHaveAttribute("aria-pressed", "true");
  await expect.element(quick).toHaveValue(quickTitle);
  const add = screenVisit(screenShown("reminders", 1, false, true, false), "Press Add");
  expect(screenRunNow({ type: "screen_press", label: "Add" }, true, add)).toBe("ControlNotRun");
  expect(writes).toEqual([]);
  await quick.fill("");
  expect(screenRunNow(overviewFirst, false, beforeQuick)).toBe("ControlNotRun");
  await resultsArea.getByRole("button", { name: "Today", exact: true }).click();
  expect(screenRunNow(overviewFirst, false, beforeQuick)).toBe("ControlNotRun");
  await smartLists.getByRole("button", { name: /^All \d+$/u }).click();
  const allHeading = resultsArea.getByRole("heading", { name: "All", exact: true });
  await expect.element(allHeading).toBeVisible();
  await expect.element(heading).toBeVisible();
  await expect.element(savedRows.getByText(defaultItem.title, { exact: true })).toBeVisible();
  const groupedTurns = world.ask.metadata.length;
  await openConversation.click();
  await send(`Press ${opening.label}`, proposeDirect(world, review, "open-first-in-second-group", opening));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "open-first-in-second-group", outcome: "applied" }));
  const groupedScreen = JSON.stringify(world.ask.metadata.at(-1));
  expect(groupedScreen).toMatch(/Open reminder in position 1.*Open reminder in position 2/u);
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(first.title);
  await expect.element(editor.getByRole("textbox", { name: "Notes", exact: true })).toHaveValue(first.notes);
  await send("Press Back", proposeDirect(world, review, "back-to-smart-all", { type: "screen_press", label: "Back" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "back-to-smart-all", outcome: "applied" }));
  await expect.element(allHeading).toBeVisible();
  await expect.element(heading).toBeVisible();
  const shared = JSON.stringify(world.ask.metadata.slice(groupedTurns));
  for (const privateValue of [list.name, first.title, first.notes, first.dueDate, second.title, second.notes, defaultItem.title]) {
    expect(shared).not.toContain(privateValue);
  }
  await minimize.click();
  await resultsArea.getByRole("button", { name: "Back", exact: true }).click();
  await expect.element(smartLists).toBeVisible();
  const search = resultsArea.getByRole("searchbox", { name: "Search reminders", exact: true });
  const query = "second notes";
  await search.fill(query);
  await expect.element(resultsArea.getByText(second.title, { exact: true })).toBeVisible();
  const searchTurns = world.ask.metadata.length;
  const openingSearchResult = { type: "screen_press", label: "Open reminder in position 1" } as const;
  await openConversation.click();
  await send(`Press ${openingSearchResult.label}`, proposeDirect(world, review, "open-first-search-reminder", openingSearchResult));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "open-first-search-reminder", outcome: "applied" }));
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(second.title);
  await expect.element(editor.getByRole("textbox", { name: "Notes", exact: true })).toHaveValue(second.notes);
  await send("Press Back", proposeDirect(world, review, "back-to-exact-reminder-search", { type: "screen_press", label: "Back" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "back-to-exact-reminder-search", outcome: "applied" }));
  await expect.element(search).toHaveValue(query);
  await expect.element(resultsArea.getByText(second.title, { exact: true })).toBeVisible();
  const searchScreen = JSON.stringify(world.ask.metadata.slice(searchTurns));
  expect(searchScreen).toContain(openingSearchResult.label);
  for (const privateValue of [query, list.name, second.title, second.notes, second.dueDate]) expect(searchScreen).not.toContain(privateValue);
  const schedules = [...world.reminders.scheduled];
  await send(`Press ${openingSearchResult.label}`, proposeDirect(world, review, "reopen-for-timing", openingSearchResult));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "reopen-for-timing", outcome: "applied" }));
  const date = editor.getByLabelText("Due date", { exact: true });
  const time = editor.getByLabelText("Due time", { exact: true });
  await expect.element(date).toHaveValue(second.dueDate);
  await expect.element(time).toHaveValue("09:00");
  for (const [operationId, label, value] of [["edit-saved-date", "Due date", "2026-12-23"], ["edit-saved-time", "Due time", "14:30"]] as const) {
    await send(`Fill ${label} with ${value}`, proposeDirect(world, review, operationId, { type: "screen_fill", label, value }));
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId, outcome: "applied" }));
    const turn = world.ask.metadata.at(-1);
    expect(turn).toHaveProperty("screen.controls", expect.arrayContaining([{ role: "field", label }]) as unknown);
    expect(turn).toHaveProperty("screen.controls", expect.arrayContaining([
      { role: "toggle", label: "Tomorrow" }, { role: "toggle", label: "Morning (9 AM)" },
    ]) as unknown);
    expect(JSON.stringify(turn)).not.toMatch(/Private second|2026-12-2[03]|09:00|12:00|14:30/u);
  }
  await expect.element(date).toHaveValue("2026-12-23");
  await expect.element(time).toHaveValue("14:30");
  expect([...world.reminders.scheduled]).toEqual(schedules);
  expect([writes, world.reminders.items]).toEqual([[], [second, defaultItem, first]]);

  const runtime = reminders.runtime(alpha);
  await runtime.runPromise(toggleReminderFlag(first.id));
  await expect.poll(() => writes).toEqual([`PATCH ${path}`]);
  const saving = runtime.runPromise(saveReminderDraft());
  await until(alpha, runtime, Editor, (state) => state.draft.sync === "Saving");
  await send("Fill Due time with 16:45", proposeDirect(world, review, "edit-during-save", { type: "screen_fill", label: "Due time", value: "16:45" }));
  await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ operationId: "edit-during-save", outcome: "applied" }));
  prior.resolve();
  await saving;
  const saved = () => world.reminders.items.find((item) => item.id === second.id);
  await expect.poll(saved).toMatchObject({ revision: 2, dueMinute: 870 });
  await expect.element(time).toHaveValue("16:45");
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(second.title);
  await minimize.click();
  await editor.getByRole("button", { name: "Save", exact: true }).click();
  await expect.poll(saved).toMatchObject({ revision: 3, dueMinute: 1005 });
  await expect.element(editor).not.toBeInTheDocument();
}, 45_000);

it('Opens grouped and completed reminders (spec/app/reminders/editor.md, "Story: Create and edit a reminder safely")', async () => {
  onTestFinished(closeAll);
  await page.viewport(412, 1000);
  const world = { ...scene(), phone: true, image: true, now: new Date(2026, 11, 8, 11, 59, 0).getTime() };
  const list = { id: "grouped-schedule", name: "Private schedule group", color: "accent", icon: "list", isDefault: false,
    order: 1, createdAtMs: world.now, updatedAtMs: world.now } as const;
  const first = { id: "grouped-schedule-noon", listId: list.id, title: "Private noon errand", notes: "Private noon note",
    dueDate: "2026-12-08", dueMinute: 720, alertMinutes: null, recurrence: "none", priority: "none", flagged: false, subtasks: [],
    completed: false, completedAtMs: null, snoozedUntilMs: null, notifiedAtMs: null, agentTaskId: null,
    revision: 1, createdAtMs: world.now, updatedAtMs: world.now } as const;
  const future = { ...first, id: "grouped-schedule-future", title: "Private future errand", notes: "Private future note", dueDate: "2026-12-09" } as const;
  const completed = { ...first, id: "grouped-schedule-completed", title: "Private completed errand", notes: "Private completion note",
    dueDate: null, dueMinute: null, completed: true, completedAtMs: world.now } as const;
  world.reminders.lists.push(list);
  world.reminders.items.push(future, completed, first);
  const { alpha, writes } = await openRemindersOnHome(world, "watch-app");
  const host: Window & { alphaSuiteScreen?: SuiteWebScreenBridge } = window;
  const bridge = () => host.alphaSuiteScreen;
  const offer = () => bridge()?.read()?.offer;
  const id = (label: string) => offer()?.controls.find((control) => control.label === label)?.id;
  const applyHandle = async (handle: string, value?: string) => {
    const outcome = bridge()?.perform(handle, value);
    await expect.poll(() => outcome === "pending" ? bridge()?.status(handle) : outcome, { timeout: 4_000 }).toBe("applied");
  };
  const overviewRuntime = reminders.runtime(alpha);
  const refresh = async () => {
    await overviewRuntime.runPromise(syncRemindersNow());
    await until(alpha, overviewRuntime, Reminders, (state) => state.sync.status === "Loaded" && !state.again);
  };
  const press = async (label: string, value?: string) => {
    await expect.poll(() => id(label)).toBeDefined();
    await applyHandle(id(label) ?? "", value);
  };
  const firstPosition = "Open reminder in position 1";
  const secondPosition = "Open reminder in position 2";
  await expect.poll(() => offer()?.controls.find((control) => control.label === "Scheduled")).toBeDefined();
  const smartOffer = seeScreen(document)?.controls
    .filter(({ control }) => ["Today", "Scheduled", "All", "Completed"].includes(control.label))
    .map(({ control }) => [control.label, control.value]);
  expect(smartOffer).toEqual([["Today", undefined], ["Scheduled", undefined], ["All", undefined], ["Completed", undefined]]);
  const editor = page.getByRole("group", { name: "Edit reminder", exact: true });
  const overview = offer();
  expect(overview?.controls.filter(({ label }) => label.startsWith("Open reminder in position ")).map(({ label }) => label))
    .toEqual([firstPosition, secondPosition]);
  expect(JSON.stringify(overview)).not.toMatch(/Private|grouped-schedule|2026-12-0/u);
  const toHide = id(secondPosition);
  if (!toHide) throw new Error("Expected the second active reminder");
  await page.viewport(412, 340);
  expect(bridge()?.perform(toHide)).toBe("refused");
  expect(id(secondPosition)).toBeUndefined();
  await page.viewport(412, 1000);
  await press(secondPosition);
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(future.title);
  await expect.element(editor.getByRole("textbox", { name: "Notes", exact: true })).toHaveValue(future.notes);
  await press("Back");
  await expect.element(page.getByRole("region", { name: "Smart lists", exact: true })).toBeVisible();
  await expect.poll(() => id(firstPosition)).toBeDefined();
  const beforeSearch = id(firstPosition);
  if (!beforeSearch) throw new Error("Expected the first active reminder");
  const search = page.getByRole("searchbox", { name: "Search reminders", exact: true });
  await search.fill("Private noon");
  await expect.element(page.getByText(future.title, { exact: true })).not.toBeInTheDocument();
  await search.fill("");
  await expect.element(page.getByText(future.title, { exact: true })).toBeVisible();
  expect(bridge()?.perform(beforeSearch)).toBe("refused");
  expect([writes, world.reminders.items]).toEqual([[], [future, completed, first]]);
  // spec/app/reminders/index.md, "Creating, updating and moving a reminder validates its list, due time and recurrence and sends one write at a time"
  const quick = page.getByRole("textbox", { name: "Quick add reminder", exact: true });
  const dateChoice = (name: "Today" | "Tomorrow") => page.getByRole("button", { name, exact: true });
  const originalQuick = id("Quick add reminder");
  if (!originalQuick) throw new Error("Expected the overview quick entry");
  await quick.fill("Owner edit");
  await quick.fill("");
  expect(bridge()?.perform(originalQuick, "Stale title")).toBe("refused");
  await expect.element(quick).toHaveValue("");
  await press("Quick add reminder", "Bring spare keys");
  expect(id(firstPosition)).toBeUndefined();
  await press("Quick add today");
  await expect.element(dateChoice("Today")).toHaveAttribute("aria-pressed", "true");
  await press("Tomorrow");
  await expect.element(dateChoice("Today")).toHaveAttribute("aria-pressed", "false");
  await expect.element(dateChoice("Tomorrow")).toHaveAttribute("aria-pressed", "true");
  await expect.element(quick).toHaveValue("Bring spare keys");
  expect(JSON.stringify(bridge()?.read())).not.toContain("Bring spare keys");
  await expect.element(page.getByRole("button", { name: "Add", exact: true })).toBeEnabled();
  expect(id("Add")).toBeUndefined();
  expect(writes).toEqual([]);
  await press("Tomorrow");
  await quick.fill("");
  await press("Today");
  await expect.element(page.getByRole("heading", { name: "Today", exact: true })).toBeVisible();
  await press("Back");
  await press("Scheduled");
  const today = page.getByRole("region", { name: "Today", exact: true });
  const tomorrow = page.getByRole("region", { name: "Tomorrow", exact: true });
  await expect.element(today.getByText(first.title, { exact: true })).toBeVisible();
  await expect.element(tomorrow.getByText(future.title, { exact: true })).toBeVisible();
  await expect.poll(() => id(firstPosition)).toBeDefined();
  await expect.poll(() => id(secondPosition)).toBeDefined();
  const privateValues = [list.name, first.title, first.notes, first.dueDate, future.title, future.notes, future.dueDate, completed.title, completed.notes];
  const privateDescription = () => JSON.stringify([offer(), seeScreen(document)?.text, seeScreen(document)?.controls.map(({ control }) => control)]);
  for (const value of privateValues) expect(privateDescription()).not.toContain(value);

  await press("Tomorrow");
  expect(id(firstPosition)).toBeUndefined();
  expect(id(secondPosition)).toBeUndefined();
  for (const value of privateValues) expect(privateDescription()).not.toContain(value);
  await press("Tomorrow");
  await expect.poll(() => id(firstPosition)).toBeDefined();
  const beforeDue = id(firstPosition) ?? "";
  await later(alpha, 120_000);
  const overdue = page.getByRole("region", { name: "Overdue", exact: true });
  await expect.element(overdue.getByText(first.title, { exact: true })).toBeVisible();
  expect(bridge()?.perform(beforeDue)).toBe("refused");
  await press(secondPosition);
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(future.title);
  await expect.element(editor.getByRole("textbox", { name: "Notes", exact: true })).toHaveValue(future.notes);
  for (const value of privateValues) expect(privateDescription()).not.toContain(value);
  await press("Back");
  await expect.element(tomorrow.getByText(future.title, { exact: true })).toBeVisible();
  await press("Back");
  await press("Completed");
  await expect.element(page.getByRole("textbox", { name: "Quick add reminder", exact: true })).not.toBeInTheDocument();
  await press(firstPosition);
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(completed.title);
  await press("Back");
  await expect.element(page.getByText(completed.title, { exact: true })).toBeVisible();
  await press("Back");
  await press("All");
  await expect.poll(() => id(firstPosition)).toBeDefined();
  const dueOrderHandle = id(firstPosition) ?? "";
  await press("Sort and filter");
  await press("Sort by Title");
  expect(bridge()?.perform(dueOrderHandle)).toBe("refused");
  await press(firstPosition);
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(future.title);
  await press("Back");
  await expect.element(page.getByRole("heading", { name: "All", exact: true })).toBeVisible();
  await press("Back");
  const searchHandle = id("Search reminders");
  if (!searchHandle) throw new Error("Expected the overview search field");
  await refresh();
  await applyHandle(searchHandle, "Private future");
  await expect.element(search).toHaveValue("Private future");
  await expect.element(page.getByText(future.title, { exact: true })).toBeVisible();
  expect(offer()?.layer).toBe("reminders-search");
  const previousInputHandle = id(firstPosition) ?? "";
  expect(previousInputHandle).not.toBe("");
  const retainedQuery = "future errand";
  await search.fill(retainedQuery);
  await expect.element(page.getByText(future.title, { exact: true })).toBeVisible();
  expect(bridge()?.perform(previousInputHandle)).toBe("refused");
  for (const value of [...privateValues, retainedQuery]) expect(privateDescription()).not.toContain(value);
  await press(firstPosition);
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(future.title);
  await press("Back");
  await expect.element(search).toHaveValue(retainedQuery);
  await expect.element(page.getByText(future.title, { exact: true })).toBeVisible();
  expect(offer()?.layer).toBe("reminders-search");
  // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  const staleClear = id("Clear");
  if (!staleClear) throw new Error("Expected Clear beside the reminder query");
  await search.fill("No matching reminder");
  await expect.element(page.getByText("No matches", { exact: true })).toBeVisible();
  await search.fill(retainedQuery);
  await expect.element(page.getByText(future.title, { exact: true })).toBeVisible();
  expect(bridge()?.perform(staleClear)).toBe("refused");
  const clear = id("Clear");
  if (!clear) throw new Error("Expected Clear after restoring the reminder query");
  await refresh();
  await applyHandle(clear);
  await expect.element(search).toHaveValue("");
  expect(offer()?.layer).toBe("reminders-lists");
  await search.fill(" ");
  await press("Clear");
  await expect.element(search).toHaveValue("");
  expect(offer()?.layer).toBe("reminders-lists");
  const openList = id("Open list in position 1");
  if (!openList) throw new Error("Expected the first visible reminder list");
  await refresh();
  await applyHandle(openList);
  await expect.element(page.getByRole("button", { name: "Sort and filter", exact: true })).toBeVisible();
  await press("Back");
  expect([writes, world.reminders.items]).toEqual([[], [future, completed, first]]);

  // spec/app/reminders/index.md, "Switching smart views, custom lists, sort, filter, search and item selection keeps every reference valid"
  await closeAll();
  const full = { ...scene(), phone: true, image: true, now: world.now };
  full.reminders.lists.push(list);
  full.reminders.items.push(future, ...Array.from({ length: 199 }, (_, index) => ({
    ...first, id: `other-${index}`, title: `Other ${index}`, dueDate: null, dueMinute: null,
  })));
  const atCapacity = await openRemindersOnHome(full, "watch-app");
  const runtime = reminders.runtime(atCapacity.alpha);
  await until(atCapacity.alpha, runtime, Reminders, (state) => state.front);
  await runtime.runPromise(syncRemindersNow());
  await until(atCapacity.alpha, runtime, Reminders,
    (state) => state.sync.status === "Loaded" && !state.again && state.items.length === full.reminders.items.length);
  await press("Search reminders", "Private future");
  await expect.element(page.getByRole("button", { name: "New reminder", exact: true })).toBeDisabled();
  await expect.poll(() => offer()?.controls.map(({ label, id }) => [label, Boolean(id)]))
    .toEqual([["Search reminders", true], ["Clear", true], [firstPosition, true]]);
  await press(firstPosition);
  await expect.element(editor.getByRole("textbox", { name: "Title", exact: true })).toHaveValue(future.title);
  await press("Back");
  await press("Clear");
  await expect.element(search).toHaveValue("");
  expect(atCapacity.writes).toEqual([]);
}, 30_000);

it('Opens a custom list from standalone Ask Alpha when there are no reminders yet (spec/app/reminders/index.md, "Story: Organize reminders across smart views and custom lists")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, image: true };
  world.reminders.lists.push({
    id: "empty-errands",
    name: "Private errands",
    color: "accent",
    icon: "list",
    isDefault: false,
    order: 1,
    createdAtMs: world.now,
    updatedAtMs: world.now,
  });
  const initial = await openRemindersOnHome(world, "watch-app");
  const host: Window & { alphaSuiteScreen?: SuiteWebScreenBridge } = window;
  const bridge = () => host.alphaSuiteScreen;
  const openSecond = () => bridge()?.read()?.offer?.controls.find((control) => control.label === "Open list in position 2")?.id;
  await expect.poll(openSecond, { timeout: 4_000 }).toBeDefined();
  expect(document.querySelector('input[type="search"]')).toBeNull();
  const handle = openSecond() ?? "";
  const outcome = bridge()?.perform(handle);
  await expect.poll(() => outcome === "pending" ? bridge()?.status(handle) : outcome, { timeout: 4_000 }).toBe("applied");
  await expect.element(page.getByRole("heading", { name: "Private errands", exact: true })).toBeVisible();

  // spec/app/reminders/index.md, "Story: Sync with the resident agent and recover across restarts"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
  const back = page.getByRole("button", { name: "Back", exact: true });
  const cached = page.getByRole("button", { name: "Private errands 0", exact: true });
  await back.click();
  await expect.element(cached).toBeVisible();
  await initial.close();
  world.reminders.failStatus = 503;
  const restored = await openRemindersOnHome(world, "watch-app");
  await expect.element(page.getByText("Offline", { exact: true })).toBeVisible();
  await expect.element(cached).toBeVisible();
  const privateScreen = () => {
    expect(bridge()?.read()).toBeNull();
    expect(screenShown("reminders", 2, false, true, false)).toBeUndefined();
  };
  privateScreen();
  expect(bridge()?.perform(handle)).toBe("refused");
  await cached.click();
  await expect.element(page.getByRole("heading", { name: "Private errands", exact: true })).toBeVisible();
  privateScreen();
  await back.click();
  await page.getByRole("button", { name: "Manage Private errands", exact: true }).click();
  await page.getByRole("menuitem", { name: "Rename list", exact: true }).click();
  const rename = page.getByRole("dialog", { name: "Edit list", exact: true });
  await expect.element(rename).toBeVisible();
  world.reminders.lists.splice(1);
  world.reminders.failStatus = undefined;
  const runtime = reminders.runtime(restored.alpha);
  await runtime.runPromise(syncRemindersNow());
  await until(restored.alpha, runtime, Reminders, (state) => state.sync.status === "Loaded" && !state.again);
  await expect.element(rename.getByRole("textbox", { name: "Name", exact: true })).toHaveValue("Private errands");
  privateScreen();
  await rename.getByRole("button", { name: "Cancel", exact: true }).click();
  await expect.element(cached).not.toBeInTheDocument();
  const quick = () => bridge()?.read()?.offer?.controls.find(({ label }) => label === "Quick add reminder")?.id;
  await expect.poll(quick).toBeDefined();

  // spec/app/reminders/editor.md, "Closing discards the open editor from any of its pages, and reopening after a restart keeps an open unsaved draft editable"
  await page.getByRole("button", { name: "New reminder", exact: true }).click();
  const title = page.getByRole("textbox", { name: "Title", exact: true });
  await title.fill("Private unsaved errand");
  await until(restored.alpha, runtime, Editor, (state) => state.open && state.draft.edits > 0);
  await restored.close();
  const reopened = await openRemindersOnHome(world, "watch-app");
  await until(reopened.alpha, reminders.runtime(reopened.alpha), Reminders, (state) => state.sync.status === "Loaded" && !state.again);
  await expect.element(title).toHaveValue("Private unsaved errand");
  privateScreen();
  await title.fill("Still editable");
  await expect.element(title).toHaveValue("Still editable");
  privateScreen();
  await back.click();
  await expect.poll(quick).toBeDefined();
  expect([initial.writes, restored.writes, reopened.writes]).toEqual([[], [], []]);
}, 20_000);
