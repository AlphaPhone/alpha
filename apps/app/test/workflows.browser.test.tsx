import { NOT_DISPATCHED } from "@elizaos/agent";
import { Effect } from "effect";
import { expect, it, onTestFinished } from "vitest";
import { page, userEvent } from "vitest/browser";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Clock } from "../gen/app__workflows__clock.effect.vibe";
import assistant from "../src/assistant/index.tsx";
import { screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { fillElement, seeScreen } from "../src/assistant/screen-dom.ts";
import type { SuiteWebScreenBridge } from "../src/assistant/suite-web-screen.ts";
import workflows from "../src/workflows/index.tsx";
import { closeAll, coverLifted, later, only, open, openOver, until } from "./alpha.tsx";
import { readJsonBody } from "./fakes/routes.ts";
import { holdHomeRole, scene, services } from "./fakes/scene.ts";
import { textReview } from "./fakes/text-review.ts";
import { editableStatement } from "./fakes/workflows.ts";
import { fakeWorld } from "./fakes/world.vibe";
import { bindDirect, deviceReceipts, proposeDirect, setAskFirst } from "./review-support.tsx";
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
it('Ask to go Back from a saved routine to the filtered Launcher list (spec/app/workflows/list.md, "Story: Find a workflow")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const operation = { type: "screen_press", label: "Back" } as const;
  const operationId = "launcher-workflow-back";
  const { alpha, world, review } = await openWorkflowControl(operationId, operation);
  await setAskFirst(alpha, false);
  const rows = page.getByRole("list", { name: "Workflows", exact: true });
  const routine = rows.getByText("Monthly statement", { exact: true });
  const search = page.getByRole("searchbox", { name: "Search workflows", exact: true });
  await expect.element(routine).toBeVisible();
  await search.fill("Monthly");
  const visit = () => screenVisit(screenShown("workflows", 1, false, true, false), "Press Back");
  const openRoutine = async () => {
    await routine.click();
    await expect.poll(() => screenRunNow(operation, false, visit())).toBe("ControlRunsNow");
  };
  await openRoutine();
  const previous = visit();
  await page.getByRole("button", { name: "Back", exact: true }).click();
  await openRoutine();
  expect(screenRunNow(operation, false, previous)).toBe("ControlNotRun");

  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const askBack = async (id: string) => {
    await expect.poll(() => screenRunNow(operation, false, visit())).toBe("ControlRunsNow");
    await dock.getByRole("button", { name: "Open conversation", exact: true }).click();
    await dock.getByRole("textbox", { name: "Message Alpha", exact: true }).fill("Press Back");
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Going back."];
    world.ask.nextActions = id === operationId ? () => bindDirect(world, review) : proposeDirect(world, review, id, operation);
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    await deviceReceipts(alpha, review).toContainEqual(expect.objectContaining({ outcome: "applied", operationId: id }) as unknown);
    expect(world.ask.metadata.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
      expect.objectContaining({ label: "Back", role: "button" }) as unknown,
    ]) as unknown);
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Sheet");
    await dock.getByRole("button", { name: "Minimize chat", exact: true }).click();
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  };
  await askBack(operationId);
  await expect.element(search).toHaveValue("Monthly");
  await expect.element(routine).toBeVisible();
  const prompt = rows.getByText("Desk check", { exact: true });
  await expect.element(prompt).not.toBeInTheDocument();
  await search.fill("");
  await prompt.click();
  await askBack("prompt-back");
  await expect.element(prompt).toBeVisible();
  await page.getByRole("button", { name: "Add to Workflows", exact: true }).click();
  const digests = page.getByRole("button", { name: "Scheduled digest", exact: true });
  await digests.click();
  await expect.element(page.getByRole("heading", { name: "Scheduled digests", exact: true })).toBeVisible();
  await askBack("digest-back");
  await expect.element(digests).toBeVisible();
  await askBack("add-back");
  await expect.element(prompt).toBeVisible();
  expect(world.workflows.changes).toEqual([]);
}, 30_000);

// spec/app/workflows/builder.md, "A step is removed from the end, so no step loses what it reads"
it.each([
  { source: "Step 2", prefixAfter: "", suffixAfter: "" },
  { source: "Step 1", prefixAfter: "Before", suffixAfter: "After" },
])('Remove the last step while composing from $source (spec/app/workflows/builder.md, "Story: Write a workflow step by step")', async ({ source, prefixAfter, suffixAfter }) => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  await openOver(fakeWorld(world), only("notice", "view:Workflows"), { world, surface: { mode: "app", view: "Workflows" } });
  await expect.element(page.getByRole("list", { name: "Workflows", exact: true })).toBeVisible();
  for (const name of ["Add to Workflows", "More options", "Steps"]) {
    await page.getByRole("button", { name, exact: true }).click();
  }
  const text = page.getByRole("textbox", { name: "Text", exact: true });
  for (const value of ["First input", "Second input"]) {
    await text.fill(value);
    await page.getByRole("button", { name: "Add step", exact: true }).click();
    await expect.element(text).toHaveValue("");
  }
  await page.getByRole("combobox", { name: "Step", exact: true }).click();
  await page.getByRole("option", { name: "Compose text", exact: true }).click();
  const input = page.getByRole("combobox", { name: "Input from", exact: true });
  await expect.element(input).toHaveTextContent("Step 2");
  if (source === "Step 1") {
    await input.click();
    await page.getByRole("option", { name: source, exact: true }).click();
    await expect.element(input).toHaveTextContent(source);
  }
  const prefix = page.getByRole("textbox", { name: "Prefix", exact: true });
  const suffix = page.getByRole("textbox", { name: "Suffix", exact: true });
  await prefix.fill("Before");
  await suffix.fill("After");
  await page.getByRole("button", { name: "Remove last step", exact: true }).click();
  const steps = page.getByRole("list", { name: "Workflow steps", exact: true }).getByRole("listitem");
  await expect.poll(() => steps.elements().length).toBe(1);
  await expect.element(input).toHaveTextContent("Step 1");
  await expect.element(prefix).toHaveValue(prefixAfter);
  await expect.element(suffix).toHaveValue(suffixAfter);
}, 30_000);

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Choose the date range in a launcher Calendar step (spec/app/workflows/builder.md, "Story: Write a workflow step by step")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, image: true };
  holdHomeRole(world);
  world.calendar.granted = true;
  const label = "Date range";
  const value = "From the run day";
  const review = textReview(world.notes.owner, "fill-workflow-step", { type: "screen_fill", label: "Step", value: "Calendar" });
  review.acceptsWorkflowRegistration = true;
  world.ask.metadata = [];
  world.telephony.textReview = review;
  const { alpha } = await open(world, only("home", "assistant", "notice", "view:Workflows"));
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await alpha.runtime.runPromise(Shell.use((shell) => shell.send({ type: "openView", view: "Workflows" })));
  await page.getByRole("button", { name: "Add to Workflows", exact: true }).click();
  await page.getByRole("button", { name: "More options", exact: true }).click();
  await page.getByRole("button", { name: "Steps", exact: true }).click();
  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const askChoice = async (field: string, id: string, choice?: string, outcome: "applied" | "failed" | "unavailable" = "applied", option?: string) => {
    const count = review.receipts.length;
    const entry = field === "From" || field === "Until" || field === "Days";
    const trigger = entry ? page.getByLabelText(field, { exact: true }) : page.getByRole("combobox", { name: field, exact: true });
    trigger.element().scrollIntoView({ block: "center" });
    await dock.getByRole("button", { name: "Open conversation", exact: true }).click();
    const message = dock.getByRole("textbox", { name: "Message Alpha" });
    await message.fill(choice === undefined ? `Press ${field}` : choice === "" ? `Clear ${field}` : `Fill ${field} with ${choice}`);
    const composer = message.element();
    world.ask.nextReplyChunks = [choice === undefined ? `Opening ${field}.` : `Choosing ${choice}.`];
    world.ask.nextActions = id === review.proposal.id ? () => bindDirect(world, review)
      : proposeDirect(world, review, id, choice === undefined ? { type: "screen_press", label: field }
        : { type: "screen_fill", label: field, value: choice });
    await dock.getByRole("button", { name: "Send", exact: true }).click();
    if (outcome === "unavailable") {
      await until(alpha, assistant.runtime(alpha), Conversation, (state) => state.turn.reply === "Complete");
      expect(world.ask.metadata?.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
        { role: "field", label: field, value: "Supplied text" },
      ]) as unknown);
      expect(review.claims).not.toContain(id);
      expect(review.receipts).toHaveLength(count);
      await expect.element(page.getByRole("listbox", { name: field, exact: true })).not.toBeInTheDocument();
    } else {
      await deviceReceipts(alpha, review).toHaveLength(count + 1);
      expect(review.receipts.at(-1)).toMatchObject({ outcome, operationId: id, ...(outcome === "failed" ? { code: NOT_DISPATCHED } : {}) });
    }
    if (outcome === "applied" && choice === undefined) {
      const picker = page.getByRole("dialog", { name: field, exact: true });
      await expect.element(picker).toBeVisible();
      if (option !== undefined) {
        const nested = picker.getByRole("region", { name: "Ask Alpha", exact: true });
        const prompt = nested.getByRole("textbox", { name: "Message Alpha" });
        const list = picker.getByRole("listbox", { name: field, exact: true });
        await expect.element(list).toBeVisible();
        await expect.element(prompt).toBeVisible();
        expect(prompt.element()).toBe(composer);
        const operationId = `${id}-option`;
        await prompt.fill(`Press ${option}`);
        if (option === "Calendar") {
          const port = list.element();
          if (!(port instanceof HTMLElement)) throw new Error("Step options need a scrollable list");
          port.style.maxHeight = "65.75px";
          const visible = () => seeScreen(document)?.controls.filter(({ control }) => control.role === "option").map(({ control }) => control.label);
          expect(visible()).not.toContain(option);
          list.getByRole("option", { name: option, exact: true }).element().scrollIntoView({ block: "nearest" });
          await expect.poll(visible).toEqual([option]);
        }
        world.ask.nextReplyChunks = [`Choosing ${option}.`];
        world.ask.nextActions = proposeDirect(world, review, operationId, { type: "screen_press", label: option });
        await nested.getByRole("button", { name: "Send", exact: true }).click();
        await deviceReceipts(alpha, review).toHaveLength(count + 2);
        expect(review.receipts.at(-1)).toMatchObject({ outcome: "applied", operationId });
        expect(world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "workflows", layer: field, controls: expect.arrayContaining([
          expect.objectContaining({ role: "option", label: option }) as unknown,
        ]) as unknown } });
        await expect.element(picker).not.toBeInTheDocument();
        await expect.element(trigger).toHaveTextContent(option);
        expect(message.element()).toBe(composer);
      }
    }
    if (outcome === "applied" && choice !== undefined) {
      if (entry) await expect.element(trigger).toHaveValue(field === "Days" ? Number(choice) : choice);
      else await expect.element(trigger).toHaveTextContent(choice);
    }
    if ((await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.get()))).assistant !== "Bar") await alpha.back();
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
  };
  const requests = world.calendar.asked;
  await askChoice("Step", review.proposal.id, "Calendar");
  await askChoice("Step", "open-workflow-step", undefined, "applied", "Supplied text");
  await askChoice("Step", "restore-calendar-step", "Calendar");
  await askChoice("Step", "reset-step", "Supplied text");
  await askChoice("Step", "open-compact-step", undefined, "applied", "Calendar");
  const step = page.getByRole("combobox", { name: "Step", exact: true });
  await expect.element(step).toHaveTextContent("Calendar");
  expect([world.calendar.asked, world.calendar.eventReads]).toEqual([requests, []]);
  const range = page.getByRole("combobox", { name: label, exact: true });
  await page.getByRole("button", { name: "Allow calendar access", exact: true }).click();
  await expect.element(range).not.toBeInTheDocument();
  await page.getByRole("button", { name: "Show calendars", exact: true }).click();
  await expect.element(range).toHaveTextContent("Fixed dates");
  const trigger = range.element();
  trigger.scrollIntoView({ block: "center" });
  const fillRange = { type: "screen_fill", label, value } as const;
  const rangeVisit = () => screenVisit(screenShown("workflows", 1, false, true, false), `Fill ${label} with ${value}`);
  const oldRange = rangeVisit();
  expect(screenRunNow(fillRange, false, oldRange)).toBe("ControlRunsNow");
  await askChoice(label, "fill-workflow-date-range", value);
  await expect.element(page.getByRole("spinbutton", { name: "Days", exact: true })).toHaveValue(1);
  await askChoice(label, "open-workflow-date-range");
  await page.getByRole("option", { name: "Fixed dates", exact: true }).click();
  await expect.element(page.getByLabelText("From", { exact: true })).toHaveValue("");
  await expect.element(page.getByLabelText("Until", { exact: true })).toHaveValue("");
  expect(range.element()).toBe(trigger);
  expect(screenRunNow(fillRange, false, oldRange)).toBe("ControlNotRun");
  expect(screenRunNow(fillRange, false, rangeVisit())).toBe("ControlRunsNow");
  await askChoice("Until", "end-of-week", "2027-03-17");
  await askChoice("From", "range-too-wide", "2027-03-09", "failed");
  await expect.element(page.getByLabelText("From", { exact: true })).toHaveValue("");
  await askChoice("From", "start-of-week", "2027-03-10");
  expect(world.ask.metadata?.at(-1)).toHaveProperty("screen.controls", expect.arrayContaining([
    { role: "field", label: "From" }, { role: "field", label: "Until" },
  ]) as unknown);
  expect(JSON.stringify(world.ask.metadata?.at(-1))).not.toContain("2027-03-17");
  await askChoice("Until", "clear-end-of-week", "");
  await askChoice("From", "next-month", "2027-04-01");
  await askChoice("Until", "new-end", "2027-04-07");
  await range.click();
  await page.getByRole("option", { name: value, exact: true }).click();
  const days = page.getByRole("spinbutton", { name: "Days", exact: true });
  await askChoice("Days", "too-many-days", "8", "failed");
  await expect.element(days).toHaveValue(1);
  await askChoice("Days", "four-days", "4");
  await step.click();
  await page.getByRole("option", { name: "Supplied text", exact: true }).click();
  await page.getByRole("textbox", { name: "Text", exact: true }).fill("First step");
  await page.getByRole("button", { name: "Add step", exact: true }).click();
  const prior = page.getByRole("list", { name: "Workflow steps", exact: true }).getByRole("listitem");
  await expect.element(prior).toHaveTextContent("Supplied text");
  await askChoice("Step", "retained-calendar", "Calendar", "failed");
  await askChoice("Step", "retained-step-trigger", undefined, "unavailable");
  await expect.element(step).toHaveTextContent("Supplied text");
  await step.click();
  await page.getByRole("option", { name: "Calendar", exact: true }).click();
  await expect.element(days).toHaveValue(4);
  await expect.element(prior).toHaveTextContent("Supplied text");
  await days.fill("1");
  await range.click();
  await page.getByRole("option", { name: "Fixed dates", exact: true }).click();
  await step.click();
  await page.getByRole("option", { name: "Supplied text", exact: true }).click();
  await page.getByRole("textbox", { name: "Text", exact: true }).fill("Second step");
  await page.getByRole("button", { name: "Add step", exact: true }).click();
  await expect.poll(() => prior.elements().length).toBe(2);
  await askChoice("Step", "compose-workflow-step", "Compose text");
  const input = page.getByRole("combobox", { name: "Input from", exact: true });
  await expect.element(input).toHaveTextContent("Step 2");
  const fillPrefix = { type: "screen_fill", label: "Prefix", value: "Today" } as const;
  const prefixVisit = () => {
    page.getByRole("textbox", { name: "Prefix", exact: true }).element().scrollIntoView({ block: "center" });
    return screenVisit(screenShown("workflows", 1, false, true, false), "Fill Prefix with Today");
  };
  const oldPrefix = prefixVisit();
  expect(screenRunNow(fillPrefix, false, oldPrefix)).toBe("ControlRunsNow");
  await askChoice("Input from", "open-workflow-input", undefined, "applied", "Step 1");
  await askChoice("Input from", "restore-workflow-input", "Step 2");
  expect(screenRunNow(fillPrefix, false, oldPrefix)).toBe("ControlNotRun");
  expect(screenRunNow(fillPrefix, false, prefixVisit())).toBe("ControlRunsNow");
  await expect.element(input).toHaveTextContent("Step 2");
  await askChoice("Input from", "fill-workflow-input", "Step 1");
  expect(prior.elements()).toHaveLength(2);
  expect([world.workflows.created, world.workflows.changes, world.workflows.run, world.calendar.eventReads]).toEqual([[], [], false, []]);
}, 30_000);

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Cancels and discards in the Launcher prompt (spec/app/workflows/generate.md, "Story: Have the agent draft a workflow")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, image: true };
  holdHomeRole(world);
  world.workflows.catalogGeneration = 1;
  const reviews = {
    Cancel: textReview(world.notes.owner, "launcher-workflow-cancel", { type: "screen_press", label: "Cancel" }),
    Discard: textReview(world.notes.owner, "launcher-workflow-discard", { type: "screen_press", label: "Discard" }),
  };
  world.telephony.textReview = reviews.Cancel;
  world.workflows.generatedDraft = {
    version: 1, name: "Private generated name", description: "Private generated description", trigger: { kind: "manual" },
    steps: [{ id: "private-step", kind: "Read", operation: "supplied_text", text: "Private generated words" }],
  };
  const requested = Promise.withResolvers<void>();
  const release = Promise.withResolvers<void>();
  const replied = Promise.withResolvers<void>();
  let generationCount = 0;
  const { agent } = services(world);
  const { alpha } = await openOver(fakeWorld(world, { agent: async (request) => {
    if (new URL(request.url).pathname === "/api/workflow/phone/generate" && ++generationCount === 1) {
      const response = await agent(request);
      requested.resolve();
      await release.promise;
      replied.resolve();
      return response;
    }
    return agent(request);
  } }), only("home", "assistant", "notice", "view:Workflows"), world);
  await coverLifted(alpha);
  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Workflows" })));
  await page.getByRole("button", { name: "Add to Workflows", exact: true }).click();
  await page.getByRole("button", { name: "More options", exact: true }).click();
  await page.getByRole("button", { name: "Steps", exact: true }).click();
  const name = page.getByRole("textbox", { name: "Name", exact: true });
  await name.fill("Retained Launcher draft");
  await page.getByRole("textbox", { name: "Text", exact: true }).fill("Retained supplied text");
  await page.getByRole("button", { name: "Add step", exact: true }).click();
  const originalName = name.element();
  const draftStep = page.getByRole("list", { name: "Workflow steps", exact: true }).getByRole("listitem");
  await expect.element(draftStep).toHaveTextContent("Supplied text");
  const originalStep = draftStep.element();
  const openPrompt = page.getByRole("button", { name: "Describe to Alpha", exact: true });
  const sheet = page.getByRole("dialog", { name: "Describe a workflow", exact: true });
  const prompt = sheet.getByRole("textbox", { name: "What should it do?", exact: true });
  const generate = sheet.getByRole("button", { name: "Draft workflow", exact: true });
  const askToPress = async (label: "Cancel" | "Discard") => {
    const review = reviews[label];
    world.telephony.textReview = review;
    const conversation = sheet.getByRole("button", { name: "Open conversation" });
    expect(conversation.elements()).toHaveLength(1);
    await conversation.click();
    await sheet.getByRole("textbox", { name: "Message Alpha" }).fill(`Press ${label}`);
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Working on the current prompt."];
    world.ask.nextActions = () => bindDirect(world, review);
    await sheet.getByRole("button", { name: "Send", exact: true }).click();
    await expect.poll(() => world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "workflows", layer: "Describe a workflow",
      controls: [{ role: "button", label }] } });
    expect(JSON.stringify(world.ask.metadata.at(-1))).not.toMatch(/Private|Supplied text|Use draft|What should it do/u);
    await deviceReceipts(alpha, review).toEqual([expect.objectContaining({ outcome: "applied", operationId: review.proposal.id })]);
  };
  await openPrompt.click();
  await prompt.fill("Private prompt retained after cancel");
  try {
    await generate.click();
    await requested.promise;
    await expect.element(generate).toBeDisabled();
    await askToPress("Cancel");
    await expect.element(sheet).not.toBeInTheDocument();
    expect(name.element()).toBe(originalName);
    if ((await alpha.runtime.runPromise(Shell.use((shell) => shell.get()))).assistant !== "Bar") await alpha.back();
    await until(alpha, alpha.runtime, Shell, (state) => state.assistant === "Bar");
    await openPrompt.click();
    await expect.element(prompt).toHaveValue("Private prompt retained after cancel");
  } finally {
    release.resolve();
  }
  await replied.promise;
  await expect.element(generate).toBeEnabled();
  await generate.click();
  const useDraft = sheet.getByRole("button", { name: "Use draft", exact: true });
  await expect.element(useDraft).toBeEnabled();
  const retainedPrompt = prompt.element();
  const retainedSheet = sheet.element();
  await askToPress("Discard");
  await expect.element(useDraft).not.toBeInTheDocument();
  expect(sheet.element()).toBe(retainedSheet);
  expect(prompt.element()).toBe(retainedPrompt);
  await expect.element(prompt).toHaveValue("Private prompt retained after cancel");
  await sheet.getByRole("button", { name: "Cancel", exact: true }).click();
  await expect.element(sheet).not.toBeInTheDocument();
  expect(draftStep.element()).toBe(originalStep);
  expect([generationCount, world.workflows.created, world.workflows.changes, world.workflows.run]).toEqual([2, [], [], false]);
}, 30_000);

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Ask to rename a workflow (spec/app/workflows/index.md, "Story: Change a workflow")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const { alpha, world } = await openWorkflowControl("press-workflow-change", { type: "screen_press", label: "Change" });

  const workflow = page.getByRole("list", { name: "Workflows", exact: true }).getByText("Monthly statement", { exact: true });
  await workflow.click();
  await page.getByRole("button", { name: "Workflow actions", exact: true }).click();
  const menu = page.getByRole("menu", { name: "Workflow actions", exact: true });
  expect(menu.element().querySelector("[data-alpha-menu-dock], [data-alpha-assistant-in-layer]")).toBeNull();
  const menuScreen = seeScreen(document);
  expect(menuScreen).toMatchObject({ layer: "Workflow actions" });
  expect(menuScreen?.controls.map(({ control }) => control)).toEqual(expect.arrayContaining([
    expect.objectContaining({ label: "Change", role: "button" }) as unknown,
    expect.objectContaining({ label: "Remove workflow", consequence: "destructive" }) as unknown,
  ]));
  await menu.getByRole("menuitem", { name: "Change", exact: true }).click();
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
it('Ask to open a finished run from Launcher history (spec/app/workflows/sheet.md, "Story: Read a run\'s sheet")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, image: true };
  holdHomeRole(world);
  world.workflows.run = true;
  const label = "Open finished run in position 1";
  const operationId = "launcher-open-first-finished-run";
  const runId = "monthly-statement-r1";
  const runPath = `/api/workflow/executions/${runId}`;
  const output = "Your statement is ready.";
  const review = textReview(world.notes.owner, operationId, { type: "screen_press", label });
  world.telephony.textReview = review;
  const release = Promise.withResolvers<void>();
  const runReads: string[] = [];
  const workflowWrites: string[] = [];
  const outputAtReceipt: boolean[] = [];
  const details = page.getByRole("region", { name: "Run details", exact: true });
  const result = details.getByText(output, { exact: true });
  const { agent } = services(world);
  const { alpha } = await openOver(fakeWorld(world, { agent: async (request) => {
    const path = new URL(request.url).pathname;
    if (/^\/api\/workflow\/executions\/[^/]+$/u.test(path) && request.method === "GET") {
      runReads.push(path);
      if (path === runPath) await release.promise;
    }
    if (path.startsWith("/api/workflow/") && request.method !== "GET") workflowWrites.push(path);
    if (path.endsWith(`/proposals/${operationId}/receipt`) && request.method === "POST") outputAtReceipt.push(result.query() !== null);
    return agent(request);
  } }), only("home", "assistant", "notice", "view:Workflows"), world);
  await coverLifted(alpha);
  await setAskFirst(alpha, false);
  await alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Workflows" })));
  await page.getByRole("list", { name: "Workflows", exact: true }).getByText("Monthly statement", { exact: true }).click();
  const history = page.getByRole("region", { name: "Run history", exact: true });
  const execution = history.getByRole("button", { name: "Finished execution", exact: true });
  await expect.element(execution).toBeEnabled();
  const date = execution.element().textContent?.replace(/Finished$/u, "").trim();
  if (!date) throw new Error("The owner’s run row did not show its date");
  expect(runReads).toEqual([]);

  const dock = page.getByRole("region", { name: "Ask Alpha", exact: true });
  const openConversation = dock.getByRole("button", { name: "Open conversation", exact: true });
  const message = dock.getByRole("textbox", { name: "Message Alpha", exact: true });
  const send = dock.getByRole("button", { name: "Send", exact: true });
  const privateValues = [date, "2026-11-24", runId, output];
  const expectPrivateValuesWithheld = (metadata: unknown) => {
    for (const value of privateValues) expect(JSON.stringify(metadata)).not.toContain(value);
  };
  let loadingPane: Element;
  try {
    await openConversation.click();
    await message.fill(`Press ${label}`);
    execution.element().scrollIntoView({ block: "center" });
    world.ask.metadata = [];
    world.ask.nextReplyChunks = ["Opening the first finished run."];
    world.ask.nextActions = () => bindDirect(world, review);
    await send.click();
    const control: unknown = expect.objectContaining({ label, role: "button" });
    const controls: unknown = expect.arrayContaining([control]);
    await expect.poll(() => world.ask.metadata?.at(-1)).toMatchObject({ screen: { view: "workflows", controls } });
    expectPrivateValuesWithheld(world.ask.metadata.at(-1));
    await expect.poll(async () => {
      await later(alpha, 150);
      return runReads;
    }).toEqual([runPath]);
    await expect.element(details).toBeVisible();
    loadingPane = details.element();
    await later(alpha, 300);
    await expect.element(result).not.toBeInTheDocument();
    expect(review.receipts).toEqual([]);
  } finally {
    release.resolve();
  }
  const receipt: unknown = expect.objectContaining({ outcome: "applied", operationId });
  await deviceReceipts(alpha, review).toEqual([receipt]);
  await expect.element(result).toBeVisible();
  expect(details.element()).toBe(loadingPane);
  expect(outputAtReceipt).toEqual([true]);
  expect(runReads).toEqual([runPath]);

  if (openConversation.query() !== null) await openConversation.click();
  await message.fill("Tell me how to navigate Workflows from here.");
  world.ask.nextReplyChunks = ["Here are the available controls."];
  world.ask.nextActions = () => [];
  await send.click();
  await expect.poll(() => world.ask.metadata?.length).toBe(2);
  const opened = world.ask.metadata.at(-1);
  expect(opened).toMatchObject({ screen: { view: "workflows" } });
  expectPrivateValuesWithheld(opened);
  expect(workflowWrites).toEqual([]);
}, 30_000);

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
  const propose = (id: string, name: string) => proposeDirect(world, review, id, { type: "screen_press", label: name });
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

function workflowScreen() {
  const bridge = (window as Window & { alphaSuiteScreen?: SuiteWebScreenBridge }).alphaSuiteScreen;
  const fields = () => bridge?.read()?.offer;
  const handle = (name: string) => {
    const id = fields()?.controls.find(({ label }) => label === name)?.id;
    if (id === undefined) throw new Error(`No offered ${name} control`);
    return id;
  };
  const perform = async (name: string, value?: string, reviewed?: true) => {
    const id = handle(name);
    const result = bridge?.perform(id, value, reviewed);
    await expect.poll(() => result === "pending" ? bridge?.status(id) : result).toBe("applied");
  };
  return { bridge, fields, handle, perform };
}

it.each([{ account: "signed in", signedIn: true }, { account: "signed out", signedIn: false }])(
  'Edit the current standalone Clock alarm draft while $account (spec/app/workflows/clock.md, "Story: Describe an alarm for Clock")', async ({ signedIn }) => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true, signedIn, residentAvailable: signedIn };
  const { alpha } = await openOver(fakeWorld(world), only("notice", "view:Workflows"), { world, surface: { mode: "app", view: "Workflows" } });
  const workflow = workflows.runtime(alpha);
  const { bridge, fields, handle, perform } = workflowScreen();
  await page.getByRole("button", { name: "Add to Workflows", exact: true }).click();
  const openClock = page.getByRole("button", { name: "Clock alarms", exact: true });
  const clock = page.getByRole("dialog", { name: "Clock alarms", exact: true });
  const label = clock.getByRole("textbox", { name: "Alarm label", exact: true });
  const time = clock.getByLabelText("Alarm time", { exact: true });
  await expect.element(openClock).toBeVisible();
  await expect.poll(() => fields()?.controls.some(({ label }) => label === "Clock alarms")).toBe(true);
  if (!signedIn) {
    const reminder = page.getByText("Phone reminder", { exact: true });
    await perform("More options");
    await expect.element(reminder).toBeVisible();
    await perform("Fewer options");
    await expect.element(reminder).not.toBeVisible();
  }
  const retiredOpener = handle("Clock alarms");
  await perform("Clock alarms");
  await until(alpha, workflow, Clock, (state) => state.history.status === "Loaded");
  await expect.element(label).toBeVisible();
  const initialDraft = fields();
  expect(initialDraft?.layer).toBe("workflows-clock-alarms");
  expect(initialDraft?.controls.filter(({ role }) => role !== "toggle").map(({ role, label }) => ({ role, label }))).toEqual([
    { role: "button", label: "Close Clock" },
    { role: "field", label: "Alarm time" },
    { role: "field", label: "Alarm label" },
  ]);
  expect(bridge?.perform(handle("Alarm time"), "24:00")).toBe("refused");
  const oldLabel = handle("Alarm label");
  await label.fill("Private owner words");
  await expect.element(label).toHaveValue("Private owner words");
  expect(bridge?.perform(oldLabel, "Stale words")).toBe("refused");

  await perform("Alarm time", "06:35");
  await perform("Alarm label", "Private new words");
  await expect.element(time).toHaveValue("06:35");
  await expect.element(label).toHaveValue("Private new words");
  expect(JSON.stringify(fields())).not.toMatch(/06:35|Private|Review|Confirm/u);
  const draft = clock.element();
  const repeat = (day: string) => clock.getByRole("button", { name: `Repeat on ${day}`, exact: true });
  repeat("Mon").element().scrollIntoView({ block: "center" });
  await expect.element(repeat("Mon")).toBeVisible();
  const choices = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
  const drawnDays = () => fields()?.controls.filter(({ role, label }) => role === "toggle" && label.startsWith("Repeat on "))
    .map(({ label, value }) => ({ label, value }));
  expect(drawnDays()).toEqual(choices.map((day) => ({ label: `Repeat on ${day}`, value: "off" })));
  const selectedDays = () => choices.filter((day) => repeat(day).element().getAttribute("aria-pressed") === "true");
  expect(selectedDays()).toEqual([]);
  const staleMonday = handle("Repeat on Mon");
  await repeat("Tue").click();
  await expect.element(repeat("Tue")).toHaveAttribute("aria-pressed", "true");
  expect(bridge?.perform(staleMonday)).toBe("refused");
  await perform("Repeat on Mon");
  expect(selectedDays()).toEqual(["Mon", "Tue"]);
  await perform("Repeat on Tue");
  expect(selectedDays()).toEqual(["Mon"]);
  expect(drawnDays()).toEqual(choices.map((day) => ({ label: `Repeat on ${day}`, value: day === "Mon" ? "on" : "off" })));
  expect(clock.element()).toBe(draft);
  await expect.element(time).toHaveValue("06:35");
  await expect.element(label).toHaveValue("Private new words");
  expect(world.clock.alarms).toEqual([]);
  const staleReview = handle("Repeat on Mon");
  await clock.getByRole("button", { name: "Review Clock request", exact: true }).click();
  await expect.element(clock.getByRole("button", { name: "Confirm Clock request", exact: true })).toBeVisible();
  expect(fields()?.layer).not.toBe("workflows-clock-alarms");
  expect(bridge?.perform(staleReview)).toBe("refused");
  await clock.getByRole("button", { name: "Cancel Clock review", exact: true }).click();
  const staleVisit = handle("Repeat on Mon");
  clock.getByRole("button", { name: "Close Clock", exact: true }).element().scrollIntoView({ block: "center" });
  await perform("Close Clock");
  await expect.element(openClock).toBeVisible();
  expect(bridge?.perform(retiredOpener)).toBe("refused");
  await perform("Clock alarms");
  await until(alpha, workflow, Clock, (state) => state.history.status === "Loaded");
  await expect.element(time).toHaveValue("06:35");
  await expect.element(label).toHaveValue("Private new words");
  expect(bridge?.perform(staleVisit)).toBe("refused");
  expect(selectedDays()).toEqual(["Mon"]);
  expect(drawnDays()).toEqual(choices.map((day) => ({ label: `Repeat on ${day}`, value: day === "Mon" ? "on" : "off" })));
  const snooze = clock.getByRole("button", { name: "Snooze", exact: true });
  const setAlarm = clock.getByRole("button", { name: "Set alarm", exact: true });
  const showAlarms = clock.getByRole("button", { name: "Show alarms", exact: true });
  const dismiss = clock.getByRole("button", { name: "Dismiss", exact: true });
  const minutes = clock.getByRole("spinbutton", { name: "Snooze minutes", exact: true });
  const sameClock = clock.element();
  snooze.element().scrollIntoView({ block: "center" });
  const alarmField = handle("Alarm time");
  await perform("Snooze");
  await expect.element(snooze).toHaveAttribute("aria-pressed", "true");
  await expect.element(minutes).toBeVisible();
  expect(bridge?.perform(alarmField, "09:00")).toBe("refused");
  expect(fields()?.controls.map(({ label }) => label)).toEqual(["Close Clock", "Set alarm", "Show alarms", "Dismiss", "Snooze minutes"]);
  const priorMinutes = handle("Snooze minutes");
  await setAlarm.click();
  await snooze.click();
  await expect.element(minutes).toBeVisible();
  expect(bridge?.perform(priorMinutes, "44")).toBe("refused");
  for (const invalid of ["0", "61", "2.5", "5e1"]) {
    expect(bridge?.perform(handle("Snooze minutes"), invalid)).toBe("refused");
  }
  await perform("Snooze minutes", "17");
  await expect.element(minutes).toHaveValue(17);
  expect(fields()?.controls.find(({ label }) => label === "Snooze minutes")).not.toHaveProperty("value");
  const staleSnooze = handle("Snooze minutes");
  await clock.getByRole("button", { name: "Review Clock request", exact: true }).click();
  await expect.element(clock.getByRole("button", { name: "Confirm Clock request", exact: true })).toBeVisible();
  expect(fields()?.layer).not.toBe("workflows-clock-alarms");
  expect(bridge?.perform(staleSnooze, "25")).toBe("refused");
  await clock.getByRole("button", { name: "Cancel Clock review", exact: true }).click();
  showAlarms.element().scrollIntoView({ block: "center" });
  const priorDismiss = handle("Dismiss");
  await showAlarms.click();
  await expect.element(showAlarms).toHaveAttribute("aria-pressed", "true");
  await snooze.click();
  await expect.element(minutes).toHaveValue(17);
  expect(bridge?.perform(priorDismiss)).toBe("refused");
  await perform("Show alarms");
  await expect.element(showAlarms).toHaveAttribute("aria-pressed", "true");
  await expect.element(minutes).not.toBeInTheDocument();
  expect(fields()?.controls.map(({ label }) => label)).toEqual(["Close Clock", "Set alarm", "Snooze", "Dismiss"]);
  await perform("Dismiss");
  await expect.element(dismiss).toHaveAttribute("aria-pressed", "true");
  await expect.element(showAlarms).toHaveAttribute("aria-pressed", "false");
  await expect.element(label).not.toBeInTheDocument();
  expect(fields()?.controls.map(({ label }) => label)).toEqual(["Close Clock", "Set alarm", "Show alarms", "Snooze"]);
  await perform("Snooze");
  await expect.element(minutes).toHaveValue(17);
  setAlarm.element().scrollIntoView({ block: "center" });
  await perform("Set alarm");
  expect(clock.element()).toBe(sameClock);
  await expect.element(time).toHaveValue("06:35");
  await expect.element(label).toHaveValue("Private new words");
  expect(selectedDays()).toEqual(["Mon"]);
  expect(world.clock.alarms).toEqual([]);
  expect(world.settings.opened.filter((opened) => opened.startsWith("clock "))).toEqual([]);
  expect((await workflow.runPromise(Clock.use((machine) => machine.get()))).handoff.id).toBe(0);
});

it('Blocks a reviewed removal while Run now awaits an answer (spec/app/workflows/index.md, "Story: Change a workflow"; spec/app/workflows/runs.md, "Story: Run a workflow now")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  world.workflows.refuseRun = true;
  const { id, name, versionId } = world.workflows.statement;
  const { agent } = services(world);
  const requested = Promise.withResolvers<void>();
  const release = Promise.withResolvers<void>();
  await openOver(fakeWorld(world, { agent: async (request) => {
    if (request.method === "POST" && new URL(request.url).pathname === `/api/workflow/workflows/${id}/run`) {
      requested.resolve();
      await release.promise;
    }
    return agent(request);
  } }), only("notice", "view:Workflows"), { world, surface: { mode: "app", view: "Workflows" } });
  const action = (name: string) => page.getByRole("button", { name, exact: true });
  await page.getByRole("list", { name: "Workflows", exact: true }).getByText(name, { exact: true }).click();
  await expect.element(action("Run now")).toBeVisible();
  await action("Workflow actions").click();
  await page.getByRole("menuitem", { name: "Remove workflow", exact: true }).click();
  const remove = page.getByRole("group", { name: "Review workflow change" }).getByRole("button", { name: "Remove", exact: true });
  await expect.element(remove).toBeEnabled();
  try {
    await action("Run now").click();
    await action("Confirm run").click();
    await requested.promise;
    await expect.element(remove).toBeDisabled();
    expect(world.workflows.changes).toEqual([]);
  } finally {
    release.resolve();
  }
  await expect.element(remove).toBeEnabled();
  await remove.click();
  await expect.poll(() => world.workflows.changes).toEqual([{ operation: "remove", version: versionId }]);
});

function renameControls() {
  const action = (name: string) => page.getByRole("button", { name, exact: true });
  const review = page.getByRole("group", { name: "Review workflow change", exact: true });
  const openName = async () => {
    await action("Workflow actions").click();
    await page.getByRole("menuitem", { name: "Change", exact: true }).click();
    return page.getByRole("textbox", { name: "Workflow name" });
  };
  return { action, review, openName };
}

// spec/app/workflows/index.md, "Story: Change a workflow"
it.each(["same version", "newer version", "offline release", "verification retry"])(
  'Reopens a pending rename (%s) (spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart")', async (scenario) => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  world.workflows.statement.description = "Household archive";
  const original = world.workflows.statement;
  const proposal = "April statement";
  const path = `/api/workflow/workflows/${original.id}/metadata`;
  const { agent } = services(world);
  const writes: Record<string, unknown>[] = [];
  const checks: string[] = [];
  let receipt: Record<string, unknown> | null = null;
  let capabilitiesAvailable = true;
  const launch = async (failDetail = false) => {
    const { close } = await openOver(fakeWorld(world, { agent: async (request) => {
      const url = new URL(request.url);
      if (!capabilitiesAvailable && url.pathname === "/api/client-devices/capabilities") return Response.json({}, { status: 503 });
      if (request.method === "GET" && url.pathname.startsWith(`${path}-mutations/`)) {
        checks.push(url.pathname);
        return Response.json({ mutationId: writes[0]?.mutationId, receipt });
      }
      if (request.method !== "POST" || url.pathname !== path) return agent(request);
      const body = await readJsonBody(request);
      writes.push(body);
      if (writes.length === 1) return Response.json({}, { status: 503 });
      const { mutationId, expectedVersionId, name, description } = body;
      if (typeof name !== "string" || expectedVersionId !== world.workflows.statement.versionId) return new Response(null, { status: 409 });
      const versionId = `${original.id}-v4`;
      world.workflows.statement = { ...original, name, versionId };
      receipt = { mutationId, workflowId: original.id, previousVersionId: expectedVersionId, versionId,
        name, description, active: original.active, appliedAt: "2026-11-24T08:00:00.000Z" };
      return Response.json({ receipt });
    } }), only("notice", "view:Workflows"), { world, surface: { mode: "app", view: "Workflows" } });
    const row = page.getByRole("list", { name: "Workflows", exact: true }).getByText(original.name, { exact: true });
    await expect.element(row).toBeVisible();
    if (failDetail) capabilitiesAvailable = false;
    await row.click();
    return close;
  };
  const { action, review, openName } = renameControls();
  const close = await launch();
  const field = await openName();
  await field.fill(proposal);
  await action("Review").click();
  await expect.element(review.getByText(proposal, { exact: false })).toBeVisible();
  await action("Rename").click();
  await expect.element(action("Check change")).toBeVisible();
  const mutationId = writes[0]?.mutationId;
  if (typeof mutationId !== "string") throw new Error("The rename did not reach the workflow");
  const pending = { mutationId, expectedVersionId: original.versionId, name: proposal, description: original.description };
  expect(writes).toEqual([pending]);
  await close();

  const noResend = async () => {
    await expect.element(action("Review the same change")).not.toBeInTheDocument();
    await expect.element(action("Send again")).not.toBeInTheDocument();
    await expect.element(page.getByText(proposal, { exact: false })).not.toBeInTheDocument();
    expect(writes).toEqual([pending]);
  };
  if (scenario === "same version") {
    const owner = world.notes.ownerIdentity;
    world.notes.ownerIdentity = "second-account";
    const closeOther = await launch();
    await expect.element(action("Run now")).toBeVisible();
    await expect.element(action("Check change")).not.toBeInTheDocument();
    await noResend();
    expect(checks).toEqual([]);
    await closeOther();
    world.notes.ownerIdentity = owner;
  } else if (scenario === "newer version") {
    world.workflows.statement = { ...original, versionId: `${original.id}-v5` };
  }
  const closeReopened = await launch(scenario === "verification retry");
  if (scenario === "verification retry") {
    await expect.element(action("Retry")).toBeVisible();
    await expect.element(action("Workflow actions")).not.toBeInTheDocument();
    await expect.element(page.getByRole("switch", { name: `Turn ${original.name} on or off` })).not.toBeInTheDocument();
    await noResend();
    capabilitiesAvailable = true;
    await action("Retry").click();
  }
  await action("Check change").click();
  if (scenario === "offline release") {
    const release = action("Allow a different change");
    await expect.element(action("Review the same change")).toBeVisible();
    await expect.element(release).toBeVisible();
    capabilitiesAvailable = false;
    await release.click();
    await expect.element(release).not.toBeInTheDocument();
    await closeReopened();
    capabilitiesAvailable = true;
    await launch();
    await expect.element(action("Workflow actions")).toBeVisible();
    await expect.element(action("Check change")).not.toBeInTheDocument();
    await expect.element(release).not.toBeInTheDocument();
    await noResend();
    expect(checks).toEqual([`${path}-mutations/${mutationId}`]);
    return;
  }
  if (scenario === "newer version") {
    await expect.element(page.getByText("Not applied", { exact: true })).toBeVisible();
    await noResend();
    expect(checks).toEqual([`${path}-mutations/${mutationId}`]);
    return;
  }
  await action("Review the same change").click();
  await expect.element(review.getByText(proposal, { exact: false })).toBeVisible();
  expect(checks).toEqual([`${path}-mutations/${mutationId}`]);
  expect(writes).toEqual([pending]);
  await action("Send again").click();
  await expect.element(page.getByRole("heading", { name: proposal, exact: true }).first()).toBeVisible();
  expect(writes).toEqual([pending, pending]);
});

// spec/app/workflows/index.md, "Story: Change a workflow"
it.each(["pending", "applied", "newer"])(
  'Checks an older rename (%s) (spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart")', async (scenario) => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const original = world.workflows.statement;
  const mutation = "9e0058bc-a9b7-4281-abd4-6c94c69dc767";
  const key = `alpha/workflows/change/${encodeURIComponent(world.notes.owner)}/${encodeURIComponent(original.id)}`;
  localStorage.setItem(key, JSON.stringify({ id: 7, mutation, workflowId: original.id, version: original.versionId, change: "Rename" }));
  const current = scenario === "pending" ? original : { ...original, versionId: `${original.id}-v4`, name: "Updated statement" };
  world.workflows.statement = current;
  const receipt = (mutationId: string, previousVersionId: string) => {
    const { versionId, name, description, active } = world.workflows.statement;
    return { mutationId, workflowId: original.id, previousVersionId, versionId, name, description, active, appliedAt: "2026-11-24T08:00:00.000Z" };
  };
  const { agent } = services(world);
  const path = `/api/workflow/workflows/${original.id}/metadata`;
  const writes: Record<string, unknown>[] = [];
  let checks = 0;
  const launch = async () => {
    const { close } = await openOver(fakeWorld(world, { agent: async (request) => {
      const url = new URL(request.url);
      if (request.method === "GET" && url.pathname === `${path}-mutations/${mutation}`) {
        checks += 1;
        return Response.json({ mutationId: mutation, receipt: scenario === "applied" ? receipt(mutation, original.versionId) : null });
      }
      if (request.method !== "POST" || url.pathname !== path) return agent(request);
      const body = await readJsonBody(request);
      writes.push(body);
      const { mutationId, expectedVersionId, name } = body;
      if (typeof mutationId !== "string" || mutationId === mutation || expectedVersionId !== current.versionId || typeof name !== "string") {
        return new Response(null, { status: 409 });
      }
      world.workflows.statement = { ...current, name, versionId: `${original.id}-v5` };
      return Response.json({ receipt: receipt(mutationId, current.versionId) });
    } }), only("notice", "view:Workflows"), { world, surface: { mode: "app", view: "Workflows" } });
    await page.getByRole("list", { name: "Workflows", exact: true }).getByText(current.name, { exact: true }).click();
    return close;
  };
  const { action, review, openName } = renameControls();
  const close = await launch();
  await action("Check change").click();
  const release = action("Allow a different change");
  await expect.element(scenario === "pending" ? release : action("Workflow actions")).toBeVisible();
  await expect.element(action("Review the same change")).not.toBeInTheDocument();
  await expect.element(action("Send again")).not.toBeInTheDocument();
  await expect.element(review).not.toBeInTheDocument();
  if (scenario === "applied") await expect.element(page.getByText("Not applied", { exact: true })).not.toBeInTheDocument();
  if (scenario === "pending") await release.click();
  await expect.element(action("Workflow actions")).toBeVisible();
  expect(checks).toBe(1);
  expect(writes).toEqual([]);
  await close();

  await launch();
  const field = await openName();
  await expect.element(field).toHaveValue(current.name);
  const proposal = "Fresh statement";
  await field.fill(proposal);
  await action("Review").click();
  await expect.element(review.getByText(proposal, { exact: false })).toBeVisible();
  expect(writes).toEqual([]);
  await action("Rename").click();
  await expect.element(page.getByRole("heading", { name: proposal, exact: true }).first()).toBeVisible();
  expect(writes).toEqual([{
    mutationId: expect.any(String) as unknown, expectedVersionId: current.versionId, name: proposal, description: current.description,
  }]);
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it('Open routine after cancelling and confirming a rename (spec/app/workflows/index.md, "Story: Change a workflow")', async () => {
  onTestFinished(closeAll);
  await page.viewport(390, 844);
  const world = { ...scene(), phone: true };
  const original = world.workflows.statement;
  const { agent } = services(world);
  const names: string[] = [];
  const proposal = "Household statement";
  const surface = { mode: "app", view: "Workflows" } as const;
  await openOver(fakeWorld(world, { agent: async (request) => {
    if (request.method !== "POST" || new URL(request.url).pathname !== `/api/workflow/workflows/${original.id}/metadata`) return agent(request);
    const { mutationId, expectedVersionId, name, description } = await readJsonBody(request);
    if (typeof name !== "string" || expectedVersionId !== world.workflows.statement.versionId) return new Response(null, { status: 409 });
    names.push(name);
    const versionId = `${original.id}-v9`;
    world.workflows.statement = { ...original, name, versionId };
    return Response.json({ receipt: { mutationId, workflowId: original.id, previousVersionId: expectedVersionId, versionId,
      name, description, active: original.active, appliedAt: "2026-11-24T08:00:00.000Z" } });
  } }), only("notice", "view:Workflows"), { world, surface });
  const { bridge, fields, handle, perform } = workflowScreen();
  const workflowName = page.getByRole("textbox", { name: "Workflow name", exact: true });
  const review = page.getByRole("group", { name: "Review workflow change", exact: true });
  const openName = async (expected: string) => {
    await expect.poll(() => fields()?.controls.find(({ label }) => label === "Workflow actions")?.id).toBeDefined();
    await perform("Workflow actions");
    await expect.poll(() => fields()?.controls.find(({ label }) => label === "Change")?.id).toBeDefined();
    await perform("Change");
    await expect.element(workflowName).toHaveValue(expected);
  };
  await page.getByRole("list", { name: "Workflows", exact: true }).getByText(original.name, { exact: true }).click();
  for (const decision of ["Cancel", "Rename"]) {
    await openName(original.name);
    await perform("Workflow name", proposal);
    const retired = handle("Workflow name");
    await page.getByRole("button", { name: "Review", exact: true }).click();
    await expect.element(review).toBeVisible();
    await expect.element(page.getByRole("button", { name: "Workflow actions", exact: true })).not.toBeInTheDocument();
    await expect.element(workflowName).not.toBeInTheDocument();
    expect(bridge?.perform(retired, "Retired name")).toBe("refused");
    expect(fields()).toBeUndefined();
    expect(names).toEqual([]);
    await review.getByRole("button", { name: decision, exact: true }).click();
    await expect.element(review).not.toBeInTheDocument();
  }
  await expect.element(page.getByRole("heading", { name: proposal, exact: true }).first()).toBeVisible();
  await openName(proposal);
  await perform("Cancel");
  expect(fields()?.layer).toBe("workflows-detail");
  await perform("Back to workflows");
  await expect.element(page.getByRole("list", { name: "Workflows", exact: true }).getByText(proposal, { exact: true })).toBeVisible();
  expect(fields()?.layer).toBe("workflows-list");
  expect(names).toEqual([proposal]);
});

// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
it.each([
  { olderExecutions: 0, layer: "workflows-detail", running: false },
  { olderExecutions: 1, layer: "workflows-run-history", running: false },
  { olderExecutions: 1, layer: "workflows-detail", running: true },
])(
  'Open routine $layer running=$running (spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"; spec/app/workflows/list.md, "Story: Find a workflow")', async ({ olderExecutions, layer, running }) => {
  onTestFinished(closeAll);
  const world = { ...scene(), phone: true };
  world.workflows.statement.active = true;
  world.workflows.olderExecutions = olderExecutions;
  if (running) {
    world.workflows.run = true;
    world.workflows.stage = "Running";
  }
  const original = editableStatement(world.workflows);
  const { id, versionId } = world.workflows.statement;
  await page.viewport(390, 844);
  const surface = { mode: "app", view: "Workflows" } as const;
  const { alpha } = await openOver(fakeWorld(world), only("notice", "view:Workflows"), { world, surface });
  const action = (name: string) => page.getByRole("button", { name, exact: true });
  const list = page.getByRole("list", { name: "Workflows", exact: true });
  const { bridge, fields, handle, perform } = workflowScreen();
  const routine = list.getByText(original.name, { exact: true });
  await expect.element(routine).toBeVisible();
  if (olderExecutions === 0) {
    const label = "Search workflows";
    const search = page.getByRole("searchbox", { name: label, exact: true });
    const query = "Monthly";
    await perform(label, query);
    await expect.element(search).toHaveValue(query);
    await expect.element(routine).toBeVisible();
    await expect.element(list.getByText("Desk check", { exact: true })).not.toBeInTheDocument();
    const filtered = fields();
    expect(filtered?.layer).toBe("workflows-list");
    expect(filtered?.controls.find((control) => control.label === label)).toEqual({ label, role: "field", id: expect.any(String) as unknown });
    for (const secret of [query, original.name, id, versionId]) expect(JSON.stringify(filtered)).not.toContain(secret);
    for (const target of [label, "Clear search", "Open routine in position 1"]) {
      const stale = handle(target);
      await search.fill(`${query} `);
      await expect.element(search).toHaveValue(`${query} `);
      await search.fill(query);
      expect(bridge?.perform(stale, target === label ? "Retired search" : undefined)).toBe("refused");
      await expect.element(search).toHaveValue(query);
      await expect.element(routine).toBeVisible();
    }
    const missing = "Private unmatched workflow";
    for (const clear of ["Clear search", "Clear search (2)"]) {
      await perform(label, missing);
      await expect.element(search).toHaveValue(missing);
      await expect.element(list).not.toBeInTheDocument();
      expect(seeScreen(document)?.controls.find(({ control }) => control.label === label)?.control).not.toHaveProperty("value");
      const empty = fields();
      expect(JSON.stringify(empty)).not.toContain(missing);
      expect(empty?.controls.some((control) => control.label.startsWith("Open routine"))).toBe(false);
      await perform(clear);
      await expect.element(search).toHaveValue("");
      await expect.element(routine).toBeVisible();
      await expect.element(list.getByText("Desk check", { exact: true })).toBeVisible();
    }
  }
  routine.element().scrollIntoView({ block: "center" });
  const position = list.getByRole("listitem").elements().findIndex((item) => item.contains(routine.element())) + 1;
  const open = `Open routine in position ${position}`;
  const previousRow = handle(open);
  for (const secret of [original.name, id, versionId]) expect(JSON.stringify(fields())).not.toContain(secret);
  const edit = action("Edit steps");
  if (running) {
    await perform(open);
    const history = page.getByRole("region", { name: "Run history", exact: true });
    await expect.element(history.getByText("Running", { exact: true })).toBeVisible();
    await expect.element(edit).not.toBeInTheDocument();
    const detail = fields();
    expect(detail).toMatchObject({ layer, controls: [] });
    for (const secret of [original.name, id, versionId, "monthly-statement-r1"]) expect(JSON.stringify(detail)).not.toContain(secret);
    await alpha.back();
    await expect.element(routine).toBeVisible();
    expect(bridge?.perform(previousRow)).toBe("refused");
    expect(world.workflows.phoneWrites).toHaveLength(0);
    return;
  }
  await routine.click();
  await expect.element(edit).toBeEnabled();
  await alpha.back();
  await expect.element(routine).toBeVisible();
  routine.element().scrollIntoView({ block: "center" });
  expect(bridge?.perform(previousRow)).toBe("refused");
  await perform(open);
  expect(fields()?.layer).toBe(layer);
  // spec/app/workflows/index.md, "Story: Change a workflow"
  if (olderExecutions === 0) {
    const workflowName = page.getByRole("textbox", { name: "Workflow name", exact: true });
    const priorBack = handle("Back to workflows");
    await action("Workflow actions").click();
    await page.getByRole("menuitem", { name: "Change", exact: true }).click();
    await workflowName.fill("A private rename");
    expect(bridge?.perform(priorBack)).toBe("refused");
    await expect.element(workflowName).toHaveValue("A private rename");
    expect(fields()?.controls.some(({ label }) => label === "Back to workflows")).toBe(false);
    await action("Cancel").click();
    await perform("Back to workflows");
    await expect.element(routine).toBeVisible();
    routine.element().scrollIntoView({ block: "center" });
    await perform(open);
    const rename = async () => {
      await perform("Workflow actions");
      await expect.poll(() => fields()?.controls.find(({ label }) => label === "Change")?.id).toBeDefined();
      const menu = fields();
      expect(menu?.layer).toBe("workflows-actions");
      const remove = menu?.controls.find(({ label }) => label === "Remove workflow");
      expect(remove?.consequence).toBe("destructive");
      expect(remove?.id).toBeUndefined();
      await perform("Change");
      await expect.element(workflowName).toHaveValue(original.name);
      expect(fields()?.layer).toBe("workflows-rename-draft");
    };
    await rename();
    const invalid = handle("Workflow name");
    expect(bridge?.perform(invalid, "a".repeat(81))).toBe("refused");
    await expect.element(workflowName).toHaveValue(original.name);
    const proposal = "Household statement";
    await perform("Workflow name", proposal);
    await expect.element(workflowName).toHaveValue(proposal);
    const offered = fields();
    expect(offered?.controls.map(({ label }) => label)).toEqual(["Workflow name", "Cancel"]);
    for (const secret of [proposal, original.name, id, versionId]) expect(JSON.stringify(offered)).not.toContain(secret);
    await perform("Cancel");
    await expect.element(workflowName).not.toBeInTheDocument();
    await rename();
    const stale = fields();
    await workflowName.fill("Keep my edit");
    for (const control of stale?.controls ?? []) {
      expect(bridge?.perform(control.id ?? "", control.role === "field" ? proposal : undefined)).toBe("refused");
    }
    await expect.element(workflowName).toHaveValue("Keep my edit");
    const edited = fields();
    expect(edited?.layer).toBe("workflows-rename-edited");
    expect(edited?.controls).toEqual([
      { role: "field", label: "Workflow name", consequence: "destructive", id: expect.any(String) as unknown },
      { role: "button", label: "Cancel", consequence: "destructive", id: expect.any(String) as unknown },
    ]);
    for (const secret of ["Keep my edit", original.name, id, versionId]) expect(JSON.stringify(edited)).not.toContain(secret);
    for (const control of edited?.controls ?? []) {
      expect(bridge?.perform(control.id ?? "", control.role === "field" ? proposal : undefined)).toBe("refused");
    }
    await expect.element(workflowName).toHaveValue("Keep my edit");
    for (const name of ["Workflow name", "Cancel"]) {
      const beforeOwnerEdit = handle(name);
      await workflowName.fill("Different name");
      await workflowName.fill("Keep my edit");
      expect(bridge?.perform(beforeOwnerEdit, name === "Workflow name" ? proposal : undefined, true)).toBe("refused");
      await expect.element(workflowName).toHaveValue("Keep my edit");
    }
    const retiredCancel = handle("Cancel");
    await action("Cancel").click();
    await rename();
    await workflowName.fill("Keep my edit");
    expect(bridge?.perform(retiredCancel, undefined, true)).toBe("refused");
    await perform("Workflow name", proposal, true);
    await expect.element(workflowName).toHaveValue(proposal);
    expect(bridge?.perform(handle("Workflow name"), "Unreviewed edit")).toBe("refused");
    expect(bridge?.perform(handle("Cancel"))).toBe("refused");
    await expect.element(workflowName).toHaveValue(proposal);
    await perform("Cancel", undefined, true);
    await expect.element(workflowName).not.toBeInTheDocument();
    expect(world.workflows.statement).toMatchObject({ id, versionId, name: original.name, active: true });
    expect(world.workflows.changes).toHaveLength(0);
    expect(world.workflows.phoneWrites).toHaveLength(0);
    expect(world.workflows.run).toBe(false);
  } else {
    await expect.element(action("Workflow actions")).toBeEnabled();
    expect(fields()?.controls.some(({ label }) => label === "Workflow actions")).toBe(false);
  }
  await edit.click();
  const input = page.getByRole("textbox", { name: "Name", exact: true });
  await expect.element(input).toHaveValue(original.name);
  input.element().scrollIntoView({ block: "center" });
  const retired = handle("Name");
  await alpha.back();
  await expect.element(edit).toBeEnabled();
  edit.element().scrollIntoView({ block: "center" });
  const detail = fields();
  expect(detail?.layer).toBe(layer);
  for (const secret of [original.name, id, versionId]) expect(JSON.stringify(detail)).not.toContain(secret);
  await perform("Edit steps");
  await expect.element(input).toHaveValue(original.name);
  input.element().scrollIntoView({ block: "center" });
  expect(bridge?.perform(retired, "Retired name")).toBe("refused");
  const draftName = "Private draft";
  await perform("Name", draftName);
  await expect.element(input).toHaveValue(draftName);
  const draft = fields();
  expect(draft?.layer).toBe("workflows-step-draft");
  for (const secret of [draftName, original.name, id, versionId, "Reviewed statement text"]) expect(JSON.stringify(draft)).not.toContain(secret);
  const reviewWorkflow = action("Review workflow");
  await expect.element(reviewWorkflow).toBeEnabled();
  reviewWorkflow.element().scrollIntoView({ block: "center" });
  await perform("Review workflow");
  const review = page.getByRole("alertdialog");
  await expect.element(review).toBeVisible();
  expect(bridge?.read()?.reviewOffer).toBeUndefined();
  await perform("Cancel");
  await expect.element(review).not.toBeInTheDocument();
  await expect.element(input).toHaveValue(draftName);
  expect(world.workflows.statement).toMatchObject({ id, name: original.name, versionId, active: true });
  expect(world.workflows.phoneWrites).toHaveLength(0);
  input.element().scrollIntoView({ block: "center" });
  const staleName = handle("Name");
  const name = "Standalone statement";
  await input.fill(name);
  await expect.element(input).toHaveValue(name);
  expect(bridge?.perform(staleName, "Overwrite owner edit")).toBe("refused");
  await reviewWorkflow.click();
  await expect.element(review).toBeVisible();
  expect(review.element().textContent).toContain("This updates the existing workflow. It will be off after saving.");
  expect(world.workflows.statement.active).toBe(true);
  const observed = seeScreen(document);
  expect(observed?.layer).toBe("Review workflow");
  expect(observed?.text).not.toContain(name);
  expect(observed?.text).not.toContain("Runs only");
  expect(observed?.controls.map(({ control }) => control.label)).toEqual(["Cancel"]);
  expect(world.workflows.phoneWrites).toHaveLength(0);
  await review.getByRole("button", { name: "Save workflow", exact: true }).click();
  await expect.element(edit).toBeEnabled();
  expect(world.workflows.statement).toMatchObject({ id, name, active: false, removed: false });
  expect(world.workflows.phoneWrites).toMatchObject([{ target: id, body: { expectedVersionId: versionId, spec: { name } } }]);
  await alpha.back();
  await expect.element(list.getByText(name, { exact: true })).toBeVisible();
  await expect.element(list.getByText(original.name, { exact: true })).not.toBeInTheDocument();
}, 30_000);
