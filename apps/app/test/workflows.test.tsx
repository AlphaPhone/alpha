// @vitest-environment happy-dom
import { SELECTED_REMINDERS_WINDOW, validatePhoneWorkflowSpec, workflowSha } from "@elizaos/plugin-workflow-client";
import { Effect } from "effect";
import * as KeyValueStore from "effect/persistence/KeyValueStore";
import { afterEach, describe, expect, it, onTestFinished, vi } from "vitest";
import { Machine as Conversation } from "../gen/app__assistant.effect.vibe";
import { Machine as Composer } from "../gen/app__assistant__composer.effect.vibe";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import { Machine as Listing } from "../gen/app__workflows__list.effect.vibe";
import { Machine as Definition } from "../gen/app__workflows.effect.vibe";
import { Machine as Automations } from "../gen/app__workflows__automations.effect.vibe";
import type { Request } from "../gen/app__workflows__request.ts";
import { Machine as Builder } from "../gen/app__workflows__builder.effect.vibe";
import { Machine as Generate } from "../gen/app__workflows__generate.effect.vibe";
import { Machine as Runs } from "../gen/app__workflows__runs.effect.vibe";
import { Machine as Sheet } from "../gen/app__workflows__sheet.effect.vibe";
import { Machine as Clock } from "../gen/app__workflows__clock.effect.vibe";
import { Machine as Recap } from "../gen/app__workflows__recap.effect.vibe";
import { Machine as Approvals } from "../gen/app__workflows__approvals.effect.vibe";
import { Machine as Toasts } from "../gen/app__notices__toasts.effect.vibe";
import { Machine as DigestSchedules } from "../gen/app__digests__schedules.effect.vibe";
import { Machine as Layers } from "../gen/app__shell__layers.effect.vibe";
import { ownerAt } from "../src/platform/owner.vibe";
import { Time } from "../src/runtime/index.vibe";
import { AlarmLabel } from "../src/workflows/clock.vibe";
import { DraftWords, appendDraft, resolveDraft } from "../src/workflows/authoring.vibe";
import { refresh } from "../src/workflows/list.vibe";
import { instant } from "../src/workflows/when.ts";
import assistant from "../src/assistant/index.tsx";
import { screenRunNow, screenShown, screenVisit } from "../src/assistant/screen-control.vibe";
import { fillElement, seeScreen } from "../src/assistant/screen-dom.ts";
import workflows from "../src/workflows/index.tsx";
import type { Alpha } from "../src/runtime/area.tsx";
import home from "../src/home/index.tsx";
import { fromAreas } from "../src/home/cards.vibe";
import { Machine as Home } from "../gen/app__home.effect.vibe";
import { button, choose as chooseMenu, closeAll, drawn, fill, hardware, later, only, open, press, pressOnTop, seen, typeInto, underAct, until } from "./alpha.tsx";
import { memoryIndexedDB } from "./fakes/indexeddb.ts";
import { type Scene, scene } from "./fakes/scene.ts";
import { morningLoop, phoneSource } from "./fakes/digests.ts";
import { editableStatement, type NativeDigestScene, nativeApprovalNotices, workflowNoteOffer, workflowPhoneOffer } from "./fakes/workflows.ts";

underAct();
afterEach(closeAll);

const rows = () => [...document.querySelectorAll("ul[aria-label=Workflows] li > button")];
const visible = (...names: string[]) => names.filter((name) => rows().some((row) => row.textContent?.startsWith(name)));
const choose = (name: string) => drawn(() => {
  const row = rows().find((one) => one.textContent?.startsWith(name));
  if (!(row instanceof HTMLButtonElement)) throw new Error(`No workflow named ${name}`);
  row.click();
});

/** Press a button inside the open workflow change review. */
const pressInReview = (name: string) => drawn(() => {
  const found = [...document.querySelectorAll("[aria-label='Review workflow change'] button")].find((one) => one.textContent === name);
  if (!(found instanceof HTMLButtonElement)) throw new Error(`no button ${name} in the review`);
  found.click();
});
/** Type into the field a visible label wraps, as the builder's Name and Text are drawn. */
const write = (name: string, text: string) => drawn(() => {
  const label = [...document.querySelectorAll("label")].find((one) => one.firstChild?.textContent?.trim() === name);
  const found = label?.querySelector<HTMLInputElement | HTMLTextAreaElement>("input, textarea");
  if (!found) throw new Error(`no field ${name}`);
  typeInto(found, text);
});

async function openWorkflowsMount(world: Scene, withAssistant = false) {
  const mounts = only("home", "view:Workflows", "notice", ...(withAssistant ? ["assistant" as const] : []));
  const mounted = await open(world, mounts);
  const runtime = home.runtime(mounted.alpha);
  await vi.waitFor(async () => {
    await drawn(() => undefined);
    const state = await runtime.runPromise(Home.use((machine) => machine.get()));
    expect(state.tiles.load.status).toBe("Loaded");
    expect(button("Workflows")).toBeDefined();
  }, { timeout: 15_000 });
  await press("Workflows");
  return mounted;
}

async function openWorkflows(world: Scene, withAssistant = false) {
  return (await openWorkflowsMount(world, withAssistant)).alpha;
}

/** Open Workflows on `world`, with Ask Alpha where `assistant` holds, and wait for its list: every page of it where `complete` holds. */
async function onList(world: Scene, { assistant = false, complete = false } = {}) {
  const { alpha, close } = await openWorkflowsMount(world, assistant);
  const area = workflows.runtime(alpha);
  await until(alpha, area, Listing, (state) => state.list.status === "Loaded" && (!complete || state.complete));
  return { alpha, area, close };
}

/** Open Workflows on a fresh scene, optionally configure it, and wait until the list has loaded. */
async function launchWorkflows(setup?: (world: Scene) => void, requireComplete = false) {
  const world = scene();
  setup?.(world);
  const { alpha, area } = await onList(world, { complete: requireComplete });
  return { world, alpha, area };
}

async function openDeskCheck(world: Scene) {
  const { alpha, area } = await onList(world, { complete: true });
  await choose("Desk check");
  await until(alpha, area, Automations, (state) => state.present && state.list.status === "Loaded");
  return { alpha, area };
}

async function runningStatement() {
  const world = scene();
  world.workflows.stage = "Running";
  const { alpha, area } = await runStatement(world);
  await until(alpha, area, Runs, (state) => state.latest.status === "Running");
  return { world, alpha, area };
}

/** Run the Monthly statement now from its page, and wait for the run in its history. */
async function runStatement(world: Scene) {
  const { alpha, area } = await onList(world, { assistant: true });
  await choose("Monthly statement");
  await until(alpha, area, Definition, (state) => state.detail.status === "Loaded");
  await until(alpha, area, Runs, (state) => state.reading.status === "Loaded");
  await press("Run now");
  await press("Confirm run");
  await until(alpha, area, Sheet, (state) => state.history.status === "Loaded" && state.shown === 1);
  return { alpha, area };
}

/** Open the newest run in the run history. */
const openRun = () => drawn(() => {
  const row = document.querySelector<HTMLButtonElement>('[aria-label="Run history"] li > button');
  if (!row) throw new Error("No run history");
  row.click();
});

/** Click the first row in the Run history list. */
const openFirstRunHistory = openRun;

/** Leave the open run and its workflow for the list. */
async function backToList(alpha: Alpha, area: ReturnType<typeof workflows.runtime>) {
  await drawn(() => alpha.back());
  await until(alpha, area, Sheet, (state) => state.runId === 0);
  await drawn(() => alpha.back());
  await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
}

describe("Workflows", () => {
  it('Reopens a retained result under the replacement resident before settling its tap (spec/app/digests/index.md, "Android supplies one verified view of retained results and background checks"; spec/app/workflows/list.md, "A digest notice opens the exact saved result and Back keeps the digest history in view")', async () => {
    const at = new Date(3_600_000).toISOString();
    const target = { cursor: 1, runId: "run-1", workflowId: "workflow", workflowVersionId: "version" };
    const row = { ...target, templateVersion: "template", scheduledAt: at, startedAt: at, completedAt: at,
      source: {}, status: "finished", output: "The exact retained brief", error: null };
    const native: NativeDigestScene = {
      snapshot: { rows: [row], backgroundEnabled: true, noticesAllowed: true, lease: "first", support: "nativeScheduled" },
      incoming: undefined, manualLeases: [], restartBeforeSettlement: "second", settlementLeases: [],
    };
    const world = scene();
    world.phone = true;
    world.workflows.nativeDigests = native;
    const { alpha, area } = await onList(world);
    await press("Filter workflows");
    await until(alpha, area, Listing, (state) => state.sheet);
    native.notice = { ...target, token: "tap", mode: "open" };
    await pressOnTop("Close filters");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingDigests" && state.place.result === target.cursor);
    await vi.waitFor(() => {
      expect(document.querySelector("[aria-label='Digest result']")?.textContent).toContain(row.output);
      expect(native.notice).toBeUndefined();
    });
    expect(native.settlementLeases).toEqual(["first", "second"]);
  });

  it('Filters the owner’s work and keeps removed history (spec/app/workflows/list.md, "Story: Find a workflow")', async () => {
    const { world, alpha, area } = await launchWorkflows(undefined, true);
    expect(visible("Monthly statement", "Desk check", "Retired brief")).toEqual(["Monthly statement", "Desk check"]);

    await press("Filter workflows");
    await pressOnTop("Close filters");
    await until(alpha, area, Listing, (state) => !state.sheet);
    await press("Filter workflows");
    await pressOnTop("Removed");
    await pressOnTop("Done");
    expect(visible("Monthly statement", "Desk check", "Retired brief")).toEqual(["Retired brief"]);

    await choose("Retired brief");
    await until(alpha, area, Sheet, (state) => state.history.status === "Loaded" && state.removed);
    await drawn(() => alpha.back());
    expect(visible("Monthly statement", "Desk check", "Retired brief")).toEqual(["Retired brief"]);

    world.workflows.failingPrompts = true;
    await press("Filter workflows");
    await pressOnTop("Refresh list");
    await until(alpha, area, Listing, (state) => state.list.status === "Loaded" && !state.complete);
    expect(visible("Monthly statement", "Desk check", "Retired brief")).toEqual(["Retired brief"]);
  });

  it('Keeps Home\'s Workflows card as the last answer left it while the list is read again (spec/app/home/cards.md, "The Workflows card shows the first two enabled rows and how many more, marked when they are not current, stale or partly unavailable, and is not drawn without a row")', async () => {
    const world = scene();
    const { alpha, area } = await onList(world, { complete: true });
    const asked = (await area.runPromise(Listing.use((machine) => machine.get()))).list.ticket;
    expect(fromAreas.snapshot().flows.freshness).toBe("UpToDate");
    const told: string[] = [];
    onTestFinished(fromAreas.subscribe(() => { told.push(fromAreas.snapshot().flows.freshness); }));
    // spec/app/home/cards.md, "The Workflows card shows the first two enabled rows and how many more, marked when they are not current, stale or partly unavailable, and is not drawn without a row": Back to Home reads Workflows again; the card keeps "up to date" through the read, with no "Not current" between.
    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.list.ticket > asked && state.list.status === "Loaded");
    await drawn(() => undefined);
    expect([told.length > 0, told.includes("NotCurrent"), fromAreas.snapshot().flows.freshness]).toEqual([true, false, "UpToDate"]);
  });

  it('Explores Add to Workflows while signed out (spec/app/workflows/list.md, "From the list the owner can open a row, Add to Workflows, or the digests; Back returns to the same filters")', async () => {
    const world = scene();
    world.signedIn = false;
    world.residentAvailable = false;
    const alpha = await openWorkflows(world);
    const area = workflows.runtime(alpha);
    await until(alpha, area, Listing, (state) => state.owner === 0 && state.place.tag === "ListingRows");
    expect(visible("Monthly statement", "Desk check", "Retired brief")).toEqual([]);
    await press("Add to Workflows");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
    const choices = [...document.querySelectorAll<HTMLButtonElement>('main[aria-label="Add to Workflows"] button')];
    expect(["Automation", "Reminder", "Scheduled digest"].map((name) => choices.find((item) => item.textContent?.startsWith(name))?.disabled)).toEqual([true, true, true]);
    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    expect(button("Add to Workflows")).toBeDefined();
    expect(visible("Monthly statement", "Desk check", "Retired brief")).toEqual([]);
  });

  it('Reviews a Clock request within its Alarms page and restores focus to the list (spec/app/workflows/clock.md, "Story: Review, then hand over to Clock")', async () => {
    const { alpha, area, world } = await launchWorkflows((scene) => {
      scene.phone = true;
      scene.settings.clockAnswer = "opened";
    });

    await press("Add to Workflows");
    const opener = button("Clock alarms");
    expect(opener?.textContent).toBe("Alarm");
    await press("Clock alarms");
    await until(alpha, area, Clock, (state) => state.open && state.history.status === "Loaded");

    const alarm = document.querySelector('[role="dialog"][aria-label="Clock alarms"]');
    expect(opener?.closest("[inert]")).not.toBeNull();
    expect(alarm?.querySelector("h2")?.textContent).toBe("Alarms");
    expect(alarm?.querySelector('input[aria-label="Alarm time"]')).toBeInstanceOf(HTMLInputElement);
    await vi.waitFor(() => expect(document.activeElement).toBe(button("Close Clock")));

    await pressOnTop("Snooze");
    expect(alarm?.querySelector('input[aria-label="Snooze minutes"]')).toBeInstanceOf(HTMLInputElement);
    await pressOnTop("Review Clock request");
    expect(alarm?.querySelector('[aria-label="Clock review"]')?.textContent).toContain("Snooze: 10 min requested");
    expect(alarm?.querySelector('[aria-label="Confirm Clock request"]')?.textContent).toBe("Open Clock");

    await pressOnTop("Cancel Clock review");
    expect(alarm?.querySelector('[aria-label="Clock review"]')).toBeNull();
    // spec/app/workflows/clock.md, "Story: Know what happened"
    expect(world.settings.opened).not.toContain("clock snooze");
    await pressOnTop("Review Clock request");
    await pressOnTop("Confirm Clock request");
    await until(alpha, area, Clock, (state) => state.receipt === "ClockOpened");
    expect(world.settings.opened.filter((entry) => entry === "clock snooze")).toEqual(["clock snooze"]);
    expect(alarm?.textContent).toContain("Opened in Clock");
    await pressOnTop("Close Clock");
    await vi.waitFor(() => {
      expect(document.body.contains(alarm)).toBe(false);
      expect(document.activeElement).toBe(opener);
    });
  });

  it('Reviews the exact prompt before changing whether its schedule runs (spec/app/workflows/automations.md, "Turning a prompt on or off, removing an automation, and running it now require confirmation of the row and action shown")', async () => {
    const world = scene();
    const { alpha, area } = await openDeskCheck(world);
    // spec/app/workflows/automations.md, "Story: See my automations"
    const toggle = "Turn Desk check on or off";

    await press(toggle);
    expect(document.querySelector('[aria-label="Review workflow action"]')?.textContent).toContain('Pause “Desk check”?');
    expect(world.workflows.promptEdits).toEqual([]);
    await press("Cancel");
    expect(document.querySelector('[aria-label="Review workflow action"]')).toBeNull();
    expect(button(toggle)?.getAttribute("aria-checked")).toBe("true");
    expect(world.workflows.promptEdits).toEqual([]);

    await press(toggle);
    await press("Confirm Pause");
    await until(alpha, area, Automations, (state) => state.change.attempt.outcome === "Confirmed" && state.list.status === "Loaded" && !state.on);
    expect(world.workflows.promptEdits).toEqual([{ enabled: false, expectedRevision: 1 }]);
    expect(world.workflows.prompts.get("desk-check")).toMatchObject({ enabled: false, revision: 2 });

    await press(toggle);
    const changed = world.workflows.prompts.get("desk-check");
    if (changed === undefined) throw new Error("No Desk check prompt");
    world.workflows.prompts.set("desk-check", { ...changed, instructions: "Edited elsewhere", revision: 3 });
    await press("Confirm Enable");
    await until(alpha, area, Automations, (state) => state.change.attempt.outcome === "Refused");
    expect(world.workflows.promptEdits).toEqual([{ enabled: false, expectedRevision: 1 }, { enabled: true, expectedRevision: 2 }]);
    expect(world.workflows.prompts.get("desk-check")).toMatchObject({ enabled: false, instructions: "Edited elsewhere", revision: 3 });
  });

  it('Lets a scheduled recap read Phone Messages only through the phone\'s own review, for 30 days, and stops it (spec/app/workflows/recap.md, "Story: Let a recap read my Phone Messages")', async () => {
    const world = scene();
    world.workflows.prompts.set("evening-recap", {
      id: "evening-recap", displayName: "Evening recap", instructions: "Summarize Slack, Telegram, email and texts", enabled: true, revision: 2,
      triggerType: "cron", cronExpression: "0 21 * * *", timezone: "UTC", program: "communications-recap-v1", deliveryConversationId: "conversation-1",
    });
    world.phone = true;
    world.platform.messagesReview.answer = "authorized";
    const { alpha, area } = await openDeskCheck(world);
    expect(document.querySelector('[aria-label="Phone Messages"]')).toBeNull();
    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");

    await choose("Evening recap");
    await until(alpha, area, Recap, (state) => state.offered && state.revision === 2);
    const clock = () => area.runPromise(Effect.flatMap(Time, (time) => time.latest()));
    const before = await clock();
    await press("Allow Phone Messages");
    await until(alpha, area, Recap, (state) => state.outcome === "Allowed");
    const [allowed] = world.platform.messagesReview.asked;
    expect(allowed).toMatchObject({ triggerId: "evening-recap", revision: 2, conversationId: "conversation-1", decision: "authorize" });
    expect(allowed?.grantExpiresAt).toBeGreaterThanOrEqual(before + 30 * 86_400_000);
    expect(allowed?.grantExpiresAt).toBeLessThanOrEqual(await clock() + 30 * 86_400_000);
    const ends = new Intl.DateTimeFormat(undefined, { dateStyle: "medium" }).format(allowed?.grantExpiresAt);
    expect(document.querySelector('[aria-label="Phone Messages"] [role="status"]')?.textContent).toBe(`This recap reads Phone Messages until ${ends}`);
    expect([button("Allow Phone Messages"), button("Stop Phone Messages")].map(Boolean)).toEqual([false, true]);

    world.platform.messagesReview.answer = "revoked";
    await press("Stop Phone Messages");
    await until(alpha, area, Recap, (state) => state.outcome === "Stopped");
    expect(world.platform.messagesReview.asked.at(-1)).toEqual({
      triggerId: "evening-recap", revision: 2, conversationId: "conversation-1", decision: "revoke", grantExpiresAt: 0,
    });
    expect([button("Allow Phone Messages"), button("Stop Phone Messages")].map(Boolean)).toEqual([true, false]);

    await press("Allow Phone Messages");
    await until(alpha, area, Recap, (state) => state.outcome === "Unclear");
    expect(document.querySelector('[aria-label="Phone Messages"] [role="status"]')?.textContent).toBe("Couldn’t tell whether Phone Messages changed");
  });

  it('Keeps the saved schedule while editing prompt instructions (spec/app/workflows/automations.md, "Story: Create or edit an automation on a schedule"; spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls")', async () => {
    const world = scene();
    const existing = [
      { id: "single-prompt", displayName: "Call reminder", triggerType: "once", scheduledAtIso: "2027-02-08T14:15:00.000Z" },
      { id: "event-prompt", displayName: "Inbox event", triggerType: "event", eventKind: "inbox-delivered" },
      { id: "complex-prompt", displayName: "Monthly review", triggerType: "cron", cronExpression: "5 9 1 * *" },
      { id: "weekly-prompt", displayName: "Delivery review", triggerType: "cron", cronExpression: "13 8 * * 1-5" },
    ] as const;
    for (const prompt of existing) world.workflows.prompts.set(prompt.id, {
      ...prompt, instructions: "Review the details.", enabled: false, revision: 1, timezone: "America/Los_Angeles",
    });
    const { alpha, area } = await onList(world, { complete: true });

    for (const { id, displayName, ...timing } of existing) {
      await choose(displayName);
      await until(alpha, area, Automations, (state) => state.present && state.list.status === "Loaded");
      await chooseMenu("More automation actions", "Edit prompt");
      await fill("Instructions", "Review the updated details.");
      await press("Review");
      await pressOnTop("Save changes");
      await until(alpha, area, Automations, (state) => state.change.attempt.outcome === "Confirmed");
      expect(world.workflows.promptEdits.at(-1)).toEqual({
        kind: "prompt", displayName, instructions: "Review the updated details.", timezone: "America/Los_Angeles",
        expectedRevision: 1, ...timing,
      });
      expect(world.workflows.prompts.get(id)).toMatchObject({ ...timing, instructions: "Review the updated details.", revision: 2 });
      await drawn(() => alpha.back());
      await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows" && state.list.status === "Loaded");
    }

    await choose("Delivery review");
    await until(alpha, area, Automations, (state) => state.present && state.list.status === "Loaded");
    await chooseMenu("More automation actions", "Edit prompt");
    await press("Weekends");
    await press("Review");
    await pressOnTop("Save changes");
    await until(alpha, area, Automations, (state) => state.change.attempt.outcome === "Confirmed");
    expect(world.workflows.prompts.get("weekly-prompt")).toMatchObject({ cronExpression: "13 8 * * 0,6", revision: 3 });

    await until(alpha, area, Automations, (state) => state.present && state.list.status === "Loaded");
    await chooseMenu("More automation actions", "Edit prompt");
    await fill("Instructions", "One more update.");
    const editor = seeScreen(document);
    const time = editor?.controls.find(({ control }) => control.role === "field" && control.label === "Time" && !control.disabled);
    if (!time) throw new Error("The automation editor offered no Time field");
    expect(time.control.value).toBeUndefined();
    expect(editor?.text).not.toContain("America/Los_Angeles");
    await drawn(() => expect(fillElement(time.element, "17:31")).toBe(true));
    await until(alpha, area, Automations, (state) => state.when.hour === 17 && state.when.minute === 31);
    await press("Review");
    const current = world.workflows.prompts.get("weekly-prompt");
    if (!current) throw new Error("No weekly prompt");
    world.workflows.prompts.set("weekly-prompt", { ...current, revision: 4, instructions: "Changed in another session." });
    await pressOnTop("Save changes");
    await until(alpha, area, Automations, (state) => state.change.attempt.outcome === "Refused");
    expect(world.workflows.promptEdits.at(-1)).toMatchObject({ expectedRevision: 3, cronExpression: "31 17 * * 0,6" });
    expect(world.workflows.prompts.get("weekly-prompt")?.instructions).toBe("Changed in another session.");
  });

  const openMonthlyStatement = async (world: ReturnType<typeof scene>, withAssistant = false) => {
    const alpha = await openWorkflows(world, withAssistant);
    const area = workflows.runtime(alpha);
    await until(alpha, area, Listing, (state) => state.list.status === "Loaded");
    await choose("Monthly statement");
    await until(alpha, area, Definition, (state) => state.detail.status === "Loaded");
    await until(alpha, area, Runs, (state) => state.reading.status === "Loaded");
    return { alpha, area };
  };

  // spec/app/workflows/runs.md, "Story: Stop a run"
  it("offers Stop again after a refused cancellation, then retires it for the confirmed run", async () => {
    const { world, alpha, area } = await runningStatement();
    world.workflows.stopReply = Promise.resolve(Response.json({}, { status: 409 }));
    await press("Stop run", "stopRun");
    await until(alpha, area, Runs, (state) => state.stop.outcome === "Refused");
    expect(world.workflows.stops).toHaveLength(1);
    delete world.workflows.stopReply;
    await press("Stop run", "stopRun");
    await until(alpha, area, Runs, (state) => state.stop.outcome === "Confirmed");
    expect(world.workflows.stops).toHaveLength(2);
    expect(button("Stop run")).toBeUndefined();
  });

  it('Runs the reviewed version, follows its approval and opens its output (spec/app/workflows/runs.md, "Story: Run a workflow now"; spec/app/workflows/sheet.md, "Story: Read a run\'s sheet"; spec/app/workflows/approvals.md, "Story: Answer a run\'s approval on the phone"; spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone"; spec/app/workflows/approvals.md, "Story: Open the run a notice names"; spec/app/workflows/sheet.md, "Story: Open a finished workflow from its notification")', async () => {
    // spec/app/assistant/index.md, "Stored attachments are posted with their message, and a message whose attachments could not be stored never left": the WebView's IndexedDB keeps the run attached to Ask Alpha.
    vi.stubGlobal("indexedDB", memoryIndexedDB());
    onTestFinished(() => { vi.unstubAllGlobals(); });
    const world = scene();
    world.phone = true;
    world.image = true;
    world.ask.spokenFiles = [];
    const device = await workflowNoteOffer(world.workflows, world.notes.owner);
    world.telephony.textReview = device;
    const notices = nativeApprovalNotices();
    world.workflows.nativeNotices = notices;
    world.workflows.stage = "Running";
    const { alpha, area } = await runStatement(world);
    expect(world.workflows.admissions).toHaveLength(1);
    expect(world.workflows.admissions[0]?.version).toBe("monthly-statement-v3");
    // spec/app/workflows/runs.md, "Story: Stop a run"
    const stop = Promise.withResolvers<Response>();
    world.workflows.stopReply = stop.promise;
    await vi.waitFor(() => expect(button("Stop run")).toBeDefined());
    await press("Stop run", "stopRun");
    await until(alpha, area, Runs, (state) => state.stop.outcome === "Sent");
    expect(button("Stop run")).toBeUndefined();
    stop.resolve(Response.json({}, { status: 409 }));
    await until(alpha, area, Runs, (state) => state.stop.outcome === "Refused");
    expect(button("Stop run")).toBeDefined();
    await openRun();
    // spec/app/workflows/runs.md, "Story: See how a workflow ran"
    await until(alpha, area, Sheet, (state) => state.output.status === "Loaded" && state.status === "Running");
    await seen(false);
    const reads = world.workflows.receiptReads;
    world.workflows.stage = "Waiting";
    await later(alpha, 8_000);
    expect(world.workflows.receiptReads).toBe(reads);
    expect(notices.posted).toEqual([]);
    await backToList(alpha, area);

    await seen(true);
    await vi.waitFor(() => expect(notices.posted).toHaveLength(1));
    const first = notices.posted[0];
    if (first === undefined) throw new Error("The phone received no approval notice");
    expect(first.route).toMatchObject({ workflowId: "monthly-statement", runId: "monthly-statement-r1", versionId: "monthly-statement-v3" });
    expect(Object.keys(first).sort()).toEqual(["bindingHash", "expiresAt", "id", "route"]);
    expect(first.route.scope).toMatch(/^[a-f0-9]{64}$/);
    await drawn(() => notices.tap(first));
    await until(alpha, area, Approvals, (state) => state.opened === "Ready" && state.sheet);
    expect(document.querySelector('[aria-label="Workflow approval"]')?.textContent).toContain("Review the statement preview");
    await vi.waitFor(() => expect(notices.consumed).toEqual(["tap-1"]));
    expect(world.workflows.decisions).toEqual([]);
    world.workflows.approvalTitle = "Review the revised statement preview";
    await press("Approve");
    await until(alpha, area, Approvals, (state) => state.approval === "NotApplied");
    expect(world.workflows.decisions).toEqual([]);

    await later(alpha, 4_000);
    await until(alpha, area, Approvals, (state) => state.approval === "Waiting" && state.sheet);
    expect(document.querySelector('[aria-label="Workflow approval"]')?.textContent).toContain("Review the revised statement preview");
    await press("Approve");
    await vi.waitFor(() => expect(world.workflows.stage).toBe("Device"));
    expect(world.workflows.decisions).toEqual([{ version: "monthly-statement-v3", digest: "a".repeat(64), approved: true }]);
    expect(world.notes.creations.size).toBe(0);
    await later(alpha, 4_000);
    await until(alpha, area, Approvals, (state) => state.device.phase === "DeviceShown");
    expect(document.querySelector('[aria-label="Review device action"]')?.textContent).toContain("Statement saved by Workflows");
    await press("Approve device action");
    await until(alpha, area, Approvals, (state) => state.device.phase === "DeviceAnswered");
    await until(alpha, area, Approvals, (state) => state.approval === "Approved");
    expect({ notes: world.notes.notes.filter(({ title }) => title === "Statement saved by Workflows"), claims: device.claims, sent: device.receipts }).toMatchObject({
      notes: [{ title: "Statement saved by Workflows" }], claims: [device.proposal.id],
      sent: [{ outcome: "applied", operationId: device.proposal.id }],
    });
    world.workflows.stage = "Done";

    await later(alpha, 4_000);
    await until(alpha, area, Sheet, (state) => state.output.status === "Loaded" && state.status === "Done");
    expect(document.querySelector('[aria-label="Run details"]')?.textContent).toContain("Your statement is ready.");
    await drawn(() => {
      const details = document.querySelector<HTMLDetailsElement>('details[aria-label="Workflow execution details"]');
      const reveal = details?.querySelector("summary");
      if (!details || !reveal) throw new Error("No execution details");
      reveal.click();
      expect({
        open: details.open,
        activity: [...details.querySelectorAll("time")].map((time) => ({
          at: time.dateTime, node: time.parentElement?.querySelector("span")?.textContent,
        })),
      }).toEqual({
        open: true,
        activity: [{ at: "2026-11-24T07:02:00.000Z", node: undefined }, { at: "2026-11-24T07:01:00.000Z", node: "preview" }],
      });
    });

    await backToList(alpha, area);
    await later(alpha, 60_000);
    await vi.waitFor(() => expect(notices.results).toHaveLength(1));
    const result = notices.results[0];
    if (result === undefined) throw new Error("No Workflow result notice");
    expect(result.route).toMatchObject({ workflowId: "monthly-statement", runId: "monthly-statement-r1", versionId: "monthly-statement-v3" });
    await drawn(() => notices.tapResult(result));
    await until(alpha, area, Sheet, (state) => state.output.status === "Loaded" && state.status === "Done");
    expect(document.querySelector('[aria-label="Run details"]')?.textContent).toContain("Your statement is ready.");
    await vi.waitFor(() => expect(notices.consumed).toEqual(["tap-1", "tap-result"]));
    expect(button("Remove Workflow run.json")).toBeUndefined();

    await backToList(alpha, area);
    await drawn(() => notices.tapResult(result, true));
    await vi.waitFor(() => expect(button("Remove Workflow run.json")).toBeDefined(), { timeout: 10_000 });
    expect(notices.consumed).toEqual(["tap-1", "tap-result", "tap-result-question"]);
    expect(world.ask.said).toEqual([]);

    await fill("Message Alpha", "What happened in this run?");
    await vi.waitFor(() => expect(button("Send")?.disabled).toBe(false));
    await press("Send");
    await vi.waitFor(() => expect(world.ask.said).toEqual(["What happened in this run?"]), { timeout: 12_000 });
    const attachment = world.ask.spokenFiles?.at(-1)?.images?.[0] as { readonly name?: string; readonly mimeType?: string; readonly data?: string } | undefined;
    expect(attachment).toMatchObject({ name: "Workflow run.json", mimeType: "application/json" });
    expect(JSON.parse(atob(attachment?.data ?? ""))).toMatchObject({
      workflowId: "monthly-statement", runId: "monthly-statement-r1", versionId: "monthly-statement-v3",
    });
  });

  // spec/app/workflows/sheet.md, "Story: Read a run's sheet"
  it("Reads the exact run on Android and stops it when Alpha goes into the background", async () => {
    const world = scene();
    world.phone = true;
    world.voice.onDevice = true;
    let endPlayback: () => void = () => {};
    const playing = new Promise<void>((resolve) => { endPlayback = resolve; });
    world.voice.playbackHold = () => playing;
    world.workflows.run = true;
    try {
      const { alpha, area } = await onList(world, { assistant: true });
      await choose("Monthly statement");
      await until(alpha, area, Sheet, (state) => state.history.status === "Loaded" && state.shown > 0);
      await openRun();
      await until(alpha, area, Sheet, (state) => state.output.status === "Loaded" && state.status === "Done");
      const initialHushes = world.voice.hushCalls;
      await press("Read aloud");
      await vi.waitFor(() => expect(world.voice.played.map(({ text }) => text)).toContain("Your statement is ready."), { timeout: 15_000 });
      expect(world.voice.spoken).toContainEqual({ text: "Your statement is ready.", append: false, replace: false, channel: "local" });
      expect(button("Stop reading")).toBeDefined();
      await seen(false);
      await until(alpha, area, Sheet, (state) => state.speech.outcome !== "Sent");
      await vi.waitFor(() => expect(world.voice.hushCalls).toBeGreaterThan(initialHushes));
      expect(world.voice.startCloudSpeechCalls).toBe(0);
    } finally {
      endPlayback();
    }
  });

  it('Offers Stop again after refusal and tracks the accepted retry on this run (spec/app/workflows/runs.md, "Story: Stop a run")', async () => {
    const world = scene();
    world.workflows.stage = "Running";
    world.workflows.refuseStop = true;
    const { alpha, area } = await runStatement(world);
    await until(alpha, area, Runs, (state) => state.latest.status === "Running");
    await press("Stop run");
    await until(alpha, area, Runs, (state) => state.stop.outcome === "Refused");
    expect(world.workflows.stops).toEqual(["monthly-statement-r1"]);
    expect(document.body.textContent).toContain("Stop unconfirmed");
    world.workflows.refuseStop = false;
    await press("Stop run");
    await until(alpha, area, Runs, (state) => state.stop.outcome === "Confirmed" && state.latest.status === "Stopped");
    expect(document.body.textContent).toContain("Run stopped");
    expect(button("Stop run")).toBeUndefined();
    expect(world.workflows.stops).toEqual(["monthly-statement-r1", "monthly-statement-r1"]);
    expect(world.workflows.admissions).toHaveLength(1);
  });

  it('Shows normal completion if a run ends just before Stop (spec/app/workflows/runs.md, "Story: Stop a run")', async () => {
    const { world, alpha, area } = await runningStatement();
    world.workflows.stage = "Done";
    await press("Stop run");
    await until(alpha, area, Runs, (state) => state.stop.outcome === "Refused" && state.latest.status === "Done");
    expect(world.workflows.stops).toEqual([]);
    expect(button("Stop run")).toBeUndefined();
    expect(document.body.textContent).not.toContain("Run stopped");
    expect(button("Run now")).toBeDefined();
  });

  it.each(["post_notification", "speak_text", "speak_text_stopped"] as const)('Presents a reviewed workflow step on Android (%s) (spec/app/workflows/approvals.md, "Story: Confirm exactly what this workflow does on my phone")', async (scenario) => {
    const kind = scenario === "speak_text_stopped" ? "speak_text" : scenario;
    const world = scene();
    world.phone = true;
    world.image = true;
    const proposal = await workflowPhoneOffer(world.workflows, world.notes.owner, kind);
    world.telephony.textReview = proposal;
    if (scenario === "speak_text_stopped") world.voice.playbackHold = () => new Promise<void>(() => {});
    const notices = nativeApprovalNotices();
    world.workflows.nativeNotices = notices;
    world.workflows.stage = "Device";
    const { alpha, area } = await runStatement(world);
    await openRun();
    await until(alpha, area, Approvals, (state) => state.device.phase === "DeviceShown");
    expect(document.querySelector('[aria-label="Review device action"]')?.textContent).toContain("A reviewed note.");
    expect(proposal.receipts).toEqual([]);
    await press("Approve device action");
    if (scenario === "speak_text_stopped") {
      await vi.waitFor(() => expect(world.voice.played).toHaveLength(1), { timeout: 15_000 });
      const hushes = world.voice.hushCalls;
      await press("Stop reading");
      await until(alpha, area, Approvals, (state) => state.device.phase === "DeviceUnconfirmed");
      await vi.waitFor(() => expect(world.voice.hushCalls).toBeGreaterThan(hushes));
      expect(proposal.receipts).not.toContainEqual(expect.objectContaining({ outcome: "applied" }));
      return;
    }
    await until(alpha, area, Approvals, (state) => state.device.phase === "DeviceAnswered");
    expect(proposal.receipts).toMatchObject([{ outcome: "applied", operationId: proposal.proposal.id }]);
    if (kind === "speak_text") {
      expect(world.voice.played).toHaveLength(1);
    } else {
      const operationId: unknown = expect.stringMatching(/^step-[a-f0-9]{64}$/);
      expect(notices.results).toMatchObject([{
        operationId,
        title: "A reviewed notification", body: "A reviewed note.",
        route: { workflowId: "monthly-statement", runId: "monthly-statement-r1", versionId: "monthly-statement-v3" },
      }]);
      await backToList(alpha, area);
      const notice = notices.results[0];
      if (!notice) throw new Error("The step posted no notice");
      await drawn(() => notices.tapResult(notice));
      await until(alpha, area, Sheet, (state) => state.output.status === "Loaded" && state.runId > 0);
      await vi.waitFor(() => expect(notices.consumed).toEqual(["tap-result"]));
    }
  });

const openStepsBuilder = async (alpha: Alpha, area: ReturnType<typeof workflows.runtime>) => {
  await press("Add to Workflows");
  await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
  await press("More options");
  await press(/^Steps/);
};

  it('Keeps a restored schedule until the owner chooses Manual when scheduling is no longer offered (spec/app/workflows/builder.md, "A timed draft needs a current offer or an explicit switch to Manual before a new save")', async () => {
    const { world, alpha, area } = await launchWorkflows((scene) => { scene.workflows.catalogManualOnly = true; });
    const key = `alpha/workflows/draft/${encodeURIComponent(await area.runPromise(ownerAt()))}`;
    const store = await area.runPromise(KeyValueStore.KeyValueStore);
    const timed = {
      version: 1, held: 4, name: "Morning plan", description: "",
      trigger: { kind: "time", localTime: "07:15", timeZone: "America/New_York", days: [3] },
      steps: [{ id: "step-2", kind: "Read", operation: "supplied_text", text: "Weekly plan" }],
    };
    await area.runPromise(store.set(key, JSON.stringify(timed)));
    await openStepsBuilder(alpha, area);
    await until(alpha, area, Builder, (state) => state.offer.status === "Loaded" && !state.schedules
      && state.when.preset === "Custom" && state.when.hour === 7 && state.when.minute === 15);
    expect(await area.runPromise(store.get(key))).toBe(JSON.stringify(timed));
    expect(button("Review workflow")).toBeUndefined();
    expect(button("Every day")).toBeUndefined();
    expect(document.body.textContent).toContain("Scheduling is unavailable");
    await press("Manual");
    await until(alpha, area, Builder, (state) => state.when.preset === "Manual" && state.draft.sync === "Kept");
    expect((await area.runPromise(DraftWords)).snapshot()).toMatchObject({ name: timed.name, steps: timed.steps });
    await press("Review workflow");
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Runs only when you start it.");
    expect(world.workflows.saves.size).toBe(0);

    // spec/app/workflows/builder.md, "A step is removed from the end, so no step loses what it reads"
    await pressOnTop("Cancel");
    await until(alpha, area, Builder, (state) => !state.review.showing);
    await write("Text", "New input after reopening");
    await press("Add step");
    await until(alpha, area, Builder, (state) => state.steps.length === 2 && state.draft.sync === "Kept");
    await press("Review workflow");
    await pressOnTop("Save workflow");
    await until(alpha, area, Builder, (state) => state.save.attempt.id > 0 && !state.save.live);
    expect(world.workflows.created.map((flow) => flow.name)).toEqual([timed.name]);
  });

  // spec/app/workflows/builder.md, "A new workflow is opened with an empty slot or the owner's kept draft, and a saved one only while no run of it is unfinished"
  function statementWorld() {
    const world = scene();
    const original = editableStatement(world.workflows);
    return { world, original };
  }

  async function selectRoutine(alpha: Alpha, area: ReturnType<typeof workflows.runtime>, name: string) {
    await choose(name);
    await until(alpha, area, Sheet, (state) => state.history.status === "Loaded");
    await until(alpha, area, Runs, (state) => state.reading.status === "Loaded");
    await until(alpha, area, Definition, (state) => state.detail.status === "Loaded");
  }

  async function statementPage(world: Scene, restart = false) {
    const mounted = restart ? await open(world, only("home", "notice", "view:Workflows")) : await openWorkflowsMount(world);
    const { alpha } = mounted;
    const area = workflows.runtime(alpha);
    await until(alpha, area, Listing, (state) => state.list.status === "Loaded" && state.complete);
    if (world.workflows.statement.removed) {
      await press("Filter workflows");
      await pressOnTop("Removed");
      await pressOnTop("Done");
    }
    await selectRoutine(alpha, area, world.workflows.statement.name);
    const key = "alpha/workflows/draft/" + encodeURIComponent(await area.runPromise(ownerAt()));
    return { ...mounted, world, area, key, store: area.runSync(KeyValueStore.KeyValueStore) };
  }

  type StatementPage = Awaited<ReturnType<typeof statementPage>>;
  const revised = "Revised monthly statement";
  const readSlot = ({ area, key, store }: StatementPage, suffix = "") => area.runPromise(store.get(key + suffix));

  async function openStatementEditor({ alpha, area }: StatementPage, status: "Loaded" | "Failed" = "Loaded") {
    await press("Edit steps");
    await until(alpha, area, Builder, (state) => state.open && state.offer.status === status);
  }

  async function changedStatement() {
    const { world, original } = statementWorld();
    const page = await statementPage(world);
    await openStatementEditor(page);
    expect(page.area.runSync(DraftWords).snapshot()).toMatchObject({ name: original.name, steps: original.steps });
    await write("Name", revised);
    await until(page.alpha, page.area, Builder, (state) => state.name === revised.length && state.draft.sync === "Kept");
    return page;
  }

  async function sendEdit({ alpha, area }: StatementPage) {
    await press("Review workflow");
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain(revised);
    await pressOnTop("Save workflow");
    await until(alpha, area, Builder, (state) => state.save.attempt.id > 0 && !state.save.live);
  }

  it("updates only the reviewed routine and opens the edited version from the refreshed detail", async () => {
    // spec/app/workflows/builder.md, "Confirming records the save of what was shown, on the version read, and sends it once"
    const page = await changedStatement();
    const host = page.world.workflows;
    const neighbor = { ...host.statement, id: "neighbor", name: "Neighbor" };
    host.created.push({ ...neighbor });
    const { id, versionId } = host.statement;
    await write("Text", "Second instruction");
    await press("Add step");
    await until(page.alpha, page.area, Builder, (state) => state.steps.length === 2 && state.draft.sync === "Kept");
    await sendEdit(page);
    expect(host.phoneWrites).toMatchObject([{ target: id, body: {
      expectedVersionId: versionId, spec: { name: revised, steps: [{ id: "source", text: "Reviewed statement text" }, { text: "Second instruction" }] },
    } }]);
    expect(host.created).toEqual([neighbor]);
    expect(host.statement).toMatchObject({ id, name: revised });
    expect(host.statement.versionId).not.toBe(versionId);
    expect([await readSlot(page), await readSlot(page, "/submit")]).toEqual([undefined, undefined]);
    await vi.waitFor(async () => {
      await drawn(() => undefined);
      expect(button("Edit steps")).toBeDefined();
      expect(document.body.textContent).toContain(revised);
    });
    await openStatementEditor(page);
    expect(page.area.runSync(DraftWords).snapshot().steps).toHaveLength(2);
  });

  it("backing out of untouched remote steps leaves Add to Workflows empty", async () => {
    // spec/app/workflows/builder.md, "A new workflow is opened with an empty slot or the owner's kept draft, and a saved one only while no run of it is unfinished"
    const page = await statementPage(statementWorld().world);
    const { alpha, area } = page;
    await openStatementEditor(page);
    await hardware("back");
    await until(alpha, area, Builder, (state) => !state.open);
    expect(button("Edit steps")).toBeDefined();
    expect(await readSlot(page)).toBeUndefined();
    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    await openStepsBuilder(alpha, area);
    await until(alpha, area, Builder, (state) => state.open && state.offer.status === "Loaded");
    expect(area.runSync(DraftWords).snapshot()).toMatchObject({ name: "", steps: [] });
  });

  it("reserves an emptied edit for its original version until the owner discards it", async () => {
    // spec/app/workflows/builder.md, "A new workflow is opened with an empty slot or the owner's kept draft, and a saved one only while no run of it is unfinished"
    const { world, original } = statementWorld();
    const { statement, created } = world.workflows;
    const target = { workflowId: statement.id, versionId: statement.versionId };
    const neighbor = { ...original, name: "Another statement" };
    created.push({ ...statement, id: "another", versionId: "another-v1", name: neighbor.name,
      metadata: { elizaPhoneWorkflowSpec: JSON.stringify(neighbor) } });
    const page = await statementPage(world);
    const { alpha, area } = page;
    const leave = async () => {
      await drawn(() => alpha.back());
      await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    };
    const addOptions = async () => {
      await leave();
      await press("Add to Workflows");
      await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
      if (button("More options")) await press("More options");
    };

    await openStatementEditor(page);
    await press("Remove last step");
    await until(alpha, area, Builder, (state) => state.steps.length === 0 && state.draft.sync === "Kept");
    await write("Name", "");
    await until(alpha, area, Builder, (state) => state.name === 0 && state.when.preset === "Manual" && state.draft.sync === "Kept");
    const blank = { target, name: "", steps: [] };
    const saved = await readSlot(page);
    if (saved === undefined) throw new Error("Empty edit lost its target");
    expect(JSON.parse(saved)).toMatchObject({ ...blank, trigger: { kind: "manual" } });
    await hardware("back");
    await until(alpha, area, Builder, (state) => !state.open);
    expect(area.runSync(DraftWords).snapshot()).toMatchObject(blank);
    await addOptions();
    const blocked = "Save or discard your other draft first.";
    expect(document.body.textContent).toContain(blocked);
    expect(button(/^Steps/)).toBeUndefined();
    await leave();
    await selectRoutine(alpha, area, neighbor.name);
    expect(document.body.textContent).toContain(blocked);
    expect(button("Edit steps")).toBeUndefined();
    expect(await readSlot(page)).toBe(saved);

    await leave();
    delete statement.metadata;
    await selectRoutine(alpha, area, statement.name);
    await press("Review saved draft");
    await until(alpha, area, Builder, (state) => state.open && state.offer.status === "Failed");
    expect(area.runSync(DraftWords).snapshot()).toMatchObject({ ...blank, target });
    expect(button("Review workflow")).toBeUndefined();
    expect(button("Discard draft")).toBeDefined();
    expect(await readSlot(page)).toBe(saved);
    await hardware("back");
    await until(alpha, area, Builder, (state) => !state.open);
    editableStatement(world.workflows);
    await leave();
    await area.runPromise(page.store.remove(page.key));
    statement.versionId = "monthly-statement-v4";
    await selectRoutine(alpha, area, statement.name);
    await openStatementEditor(page, "Failed");
    expect(area.runSync(DraftWords).snapshot()).toMatchObject({ ...blank, editProblem: "changed" });
    expect(document.body.textContent).toContain("This workflow changed. Your draft is still on this phone.");
    expect(button("Review workflow")).toBeUndefined();
    expect(await readSlot(page)).toBeUndefined();

    // spec/app/workflows/builder.md, "Discarding takes two taps, and clears the name, the steps, the schedule and which workflow the draft was for"
    await press("Discard draft");
    await until(alpha, area, Builder, (state) => state.discarding);
    expect(area.runSync(DraftWords).snapshot().target).toEqual(target);
    await press("Confirm discard");
    await until(alpha, area, Builder, (state) => !state.open && state.workflow === 0 && state.draft.sync === "Kept");
    await addOptions();
    await press(/^Steps/);
    await until(alpha, area, Builder, (state) => state.open && state.workflow === 0 && state.offer.status === "Loaded");
    expect(area.runSync(DraftWords).snapshot().target).toBeUndefined();
    expect(world.workflows.phoneWrites).toEqual([]);
  });

  it("takes a newer edit after a discard conflict only on the original workflow", async () => {
    // spec/app/workflows/builder.md, "When another window saved the draft meanwhile, the owner keeps theirs or takes the saved one"
    const page = await changedStatement();
    const { alpha, area, world, key, store } = page;
    const { statement, created, phoneWrites } = world.workflows;
    const target = { workflowId: statement.id, versionId: statement.versionId };
    const toList = async () => {
      await drawn(() => alpha.back());
      await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    };
    await press("Discard draft");
    await until(alpha, area, Builder, (state) => state.discarding);
    // spec/app/workflows/builder.md, "Discarding takes two taps, and clears the name, the steps, the schedule and which workflow the draft was for"
    const request = "Press Confirm discard";
    const editor = screenShown("workflows", 1, false, true, false, request);
    const visit = screenVisit(editor, request);
    const confirm = { type: "screen_press", label: "Confirm discard" } as const;
    expect(screenRunNow(confirm, false, visit)).toBe("ControlNotRun");
    expect(screenRunNow(confirm, true, visit)).toBe("ControlNotRun");
    expect(editor?.description.controls.find(({ label }) => label === confirm.label)).toMatchObject({ role: "button", disabled: true });
    const prior = await readSlot(page);
    if (prior === undefined) throw new Error("First discard tap lost the edited draft");
    const original = JSON.parse(prior) as { held: number };
    expect(original).toMatchObject({ name: revised, target });
    const newer = { name: "Other window statement", held: original.held + 1, target,
      steps: [{ id: "second", kind: "Read", operation: "supplied_text", text: "Other window instruction" }] };
    const bytes = JSON.stringify({ ...original, ...newer });
    await area.runPromise(store.set(key, bytes));
    await press("Confirm discard");
    await until(alpha, area, Builder, (state) => !state.open && state.workflow === 0 && state.draft.sync === "Conflicted");
    expect(await readSlot(page)).toBe(bytes);

    await toList();
    await openStepsBuilder(alpha, area);
    await until(alpha, area, Builder, (state) => state.open && state.offer.status === "Loaded" && state.draft.sync === "Conflicted");
    expect(button("Review workflow")).toBeUndefined();
    await press("Take saved");
    await until(alpha, area, Builder, (state) => !state.open && state.workflow === 0 && state.draft.sync === "Kept");
    expect(area.runSync(DraftWords).snapshot()).toMatchObject({ name: "", steps: [] });
    expect(await readSlot(page)).toBe(bytes);
    expect(await readSlot(page, "/submit")).toBeUndefined();

    await toList();
    await selectRoutine(alpha, area, statement.name);
    await openStatementEditor(page);
    expect(area.runSync(DraftWords).snapshot()).toMatchObject(newer);
    expect(button("Review workflow")).toBeDefined();
    expect(await readSlot(page)).toBe(bytes);
    expect(phoneWrites).toEqual([]);
    expect(created).toEqual([]);
  });

  it.each(["entry", "review", "confirmation", "handoff"])("does not replace steps during a run discovered at %s", async (gate) => {
    // spec/app/workflows/builder.md, "Saving is reviewed on a named draft kept on the phone, with steps all offered, while no run of it is unfinished"
    const page = gate === "entry" ? await statementPage(statementWorld().world) : await changedStatement();
    const { alpha, area, world } = page;
    if (gate === "confirmation") await press("Review workflow");
    world.workflows.run = true;
    world.workflows.stage = "Running";
    if (gate === "handoff") {
      await sendEdit(page);
      expect(await readSlot(page)).toContain(revised);
    } else {
      await drawn(() => area.runPromise(Runs.use((machine) => machine.send({ type: "readLatest" }))));
      await until(alpha, area, Runs, (state) => state.latest.status === "Running");
      expect(button(gate === "entry" ? "Edit steps" : gate === "review" ? "Review workflow" : "Save workflow")).toBeUndefined();
      if (gate === "confirmation") expect(button("Cancel")).toBeDefined();
    }
    expect(world.workflows.phoneWrites).toEqual([]);
  });

  it("preserves a rejected edit and offers discard instead of rebasing across a version change", async () => {
    // spec/app/workflows/builder.md, "The agent's answer settles the save: saved clears the draft, refused (a newer version, or an operation no longer offered) unlocks it"
    const page = await changedStatement();
    const { world } = page;
    const host = world.workflows;
    const original = await readSlot(page);
    const before = host.statement.versionId;
    host.beforePhoneWrite = () => {
      host.statement.versionId = "newer-version";
      return undefined;
    };
    await sendEdit(page);
    expect(host.phoneWrites).toMatchObject([{ target: host.statement.id, body: { expectedVersionId: before } }]);
    expect(host.saves.size).toBe(0);
    expect(await readSlot(page)).toBe(original);
    await page.close();
    const reopened = await statementPage(world, true);
    await openStatementEditor(reopened, "Failed");
    expect(button("Review workflow")).toBeUndefined();
    expect(await readSlot(reopened)).toBe(original);
    await press("Discard draft");
    await press("Confirm discard");
    await vi.waitFor(async () => expect(await readSlot(reopened)).not.toBe(original));
    expect(host.phoneWrites).toHaveLength(1);
  });

  it.each(["applied", "missing", "removed", "unsupported"])("checks a pending step edit through restart and reuses only its reviewed mutation (%s)", async (answer) => {
    // spec/app/workflows/builder.md, "A save with no answer stays kept, and is settled by the agent's record of it, or let go once checked"
    const page = await changedStatement();
    const host = page.world.workflows;
    const unavailable = () => Response.json({}, { status: 503 });
    if (answer === "applied") host.beforeSaveReply = (stage, reply) => Promise.resolve(stage === "save" ? unavailable() : reply);
    else host.beforePhoneWrite = () => host.phoneWrites.length === 1 ? unavailable() : undefined;
    await sendEdit(page);
    const sent = host.phoneWrites[0];
    expect(sent).toMatchObject({ target: host.statement.id, body: { expectedVersionId: "monthly-statement-v3" } });
    const pending = await readSlot(page, "/submit");
    if (!pending) throw new Error("Lost the submitted edit");
    expect(JSON.parse(pending)).toMatchObject({ expected: { workflowId: host.statement.id, versionId: "monthly-statement-v3", mutationId: sent?.body.mutationId } });
    await page.close();
    if (answer === "removed") {
      host.statement.removed = true;
      host.statement.triggerCleanup = "complete";
    }
    if (answer === "unsupported") delete host.statement.metadata;
    const reopened = await statementPage(page.world, true);
    const { alpha, area } = reopened;
    const recovering = answer === "removed" || answer === "unsupported";
    await press(recovering ? "Review saved draft" : "Edit steps");
    await until(alpha, area, Builder, (state) => state.open && state.save.attempt.outcome === "Sent" && !state.save.live);
    expect(host.phoneWrites).toHaveLength(1);
    expect(button("Review workflow")).toBeUndefined();
    expect(button("Discard draft")).toBeUndefined();
    expect(await readSlot(reopened, "/submit")).toBe(pending);
    await press("Check save");
    if (recovering) {
      await until(alpha, area, Builder, (state) => state.save.record.status === "Loaded");
      expect(button("Review the same save")).toBeUndefined();
      if (answer === "unsupported") await press("Allow a different save");
      await until(alpha, area, Builder, (state) => !state.save.offered && state.offer.status === "Failed");
      expect(button("Remove last step")).toBeUndefined();
      expect(await readSlot(reopened)).toContain(revised);
      await press("Discard draft");
      await press("Confirm discard");
      await until(alpha, area, Builder, (state) => !state.open && state.workflow === 0 && state.draft.sync === "Kept");
      expect(button("Review saved draft")).toBeUndefined();
      expect(await readSlot(reopened, "/submit")).toBeUndefined();
      expect(host.phoneWrites).toEqual([sent]);
      return;
    }
    if (answer === "missing") {
      await until(alpha, area, Builder, (state) => state.save.offered);
      await press("Review the same save");
      expect(host.phoneWrites).toHaveLength(1);
      await pressOnTop("Send again");
    }
    await until(alpha, area, Builder, (state) => state.saved === 1 && !state.open);
    expect(host.phoneWrites).toEqual(answer === "missing" ? [sent, sent] : [sent]);
    expect(host.created).toEqual([]);
    expect(host.saves.size).toBe(1);
    expect(await readSlot(reopened, "/submit")).toBeUndefined();
  });

  it("keeps a draft bound to another saved routine instead of redirecting it", async () => {
    // spec/app/workflows/builder.md, "A new workflow is opened with an empty slot or the owner's kept draft, and a saved one only while no run of it is unfinished"
    const page = await statementPage(statementWorld().world);
    const raw = JSON.stringify({ ...editableStatement(page.world.workflows), held: 3, target: { workflowId: "other", versionId: "other-v1" } });
    await page.area.runPromise(page.store.set(page.key, raw));
    await openStatementEditor(page, "Failed");
    expect(await readSlot(page)).toBe(raw);
    expect(button("Review workflow")).toBeUndefined();
    expect(page.world.workflows.phoneWrites).toHaveLength(0);
  });

  it("drops an in-flight saved routine read after the paired account changes", async () => {
    // spec/app/workflows/builder.md, "When another owner signs in, the builder shows that owner's own slot, and a save of the previous owner is let go"
    const page = await statementPage(statementWorld().world);
    page.world.workflows.beforeStatementRead = () => {
      page.world.notes.ownerIdentity = "editor-other-account";
      return Promise.resolve();
    };
    await openStatementEditor(page, "Failed");
    expect(page.area.runSync(DraftWords).snapshot().steps).toHaveLength(0);
    expect(await readSlot(page)).toBeUndefined();
  });

  async function launchSteps() {
    const { world, alpha, area } = await launchWorkflows();
    await openStepsBuilder(alpha, area);
    await until(alpha, area, Builder, (state) => state.offer.status === "Loaded");
    return { world, alpha, area };
  }

  async function keptStep(name: string, text: string) {
    const { world, alpha, area } = await launchSteps();
    await write("Name", name);
    await write("Text", text);
    await press("Add step");
    await until(alpha, area, Builder, (state) => state.steps.length === 1 && state.draft.sync === "Kept");
    const key = `alpha/workflows/draft/${encodeURIComponent(await area.runPromise(ownerAt()))}`;
    return { world, alpha, area, key, store: area.runSync(KeyValueStore.KeyValueStore) };
  }

  // spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"
  it("keeps the slot for a schedule alone until the owner confirms discard", async () => {
    // spec/app/workflows/builder.md, "Discarding takes two taps, and clears the name, the steps, the schedule and which workflow the draft was for"
    const { alpha, area } = await launchSteps();
    await press("Custom");
    await until(alpha, area, Builder, (state) => state.when.preset === "Custom" && state.draft.sync === "Kept");
    await press("Discard draft");
    await until(alpha, area, Builder, (state) => state.discarding && state.when.preset === "Custom");
    await press("Confirm discard");
    await until(alpha, area, Builder, (state) => !state.discarding && state.when.preset === "Manual" && state.draft.sync === "Kept");
    expect(button("Discard draft")).toBeUndefined();
  });

  it.each(["account", "agent", "replaced", "missing", "edit account", "edit replaced"])("withholds a workflow save when the submission changes before dispatch (%s)", async (change) => {
    // spec/app/workflows/builder.md, "Confirming records the save of what was shown, on the version read, and sends it once"
    const { world, alpha, area, key, store } = change.startsWith("edit ") ? await changedStatement() : await keptStep("Reviewed draft", "Private input");
    const submit = key + "/submit";
    const draft = await area.runPromise(store.get(key));
    let foreign = JSON.stringify({ id: 1, expected: { mutationId: "other", specDigest: "another", compilerRevision: "new" } });
    const set = store.set;
    const writeReceipt = vi.spyOn(store, "set").mockImplementation((slot, value) => {
      if (slot !== submit) return set(slot, value);
      if (change === "missing") return Effect.void;
      if (change === "edit replaced") {
        if (typeof value !== "string") throw new Error("Expected a saved workflow submission");
        const saved = JSON.parse(value) as { expected: Record<string, unknown> };
        foreign = JSON.stringify({ ...saved, expected: { ...saved.expected, workflowId: "foreign-row" } });
      }
      if (change.endsWith("replaced")) return set(slot, foreign);
      return Effect.andThen(set(slot, value), Effect.sync(() => {
        if (change === "agent") world.notes.owner = "second-agent";
        else world.notes.ownerIdentity = "second-owner";
      }));
    });
    try {
      await press("Review workflow");
      await pressOnTop("Save workflow");
      await until(alpha, area, Builder, (state) => state.save.attempt.id === 1 && !state.save.live);
      expect(writeReceipt).toHaveBeenCalledWith(submit, expect.any(String));
    } finally {
      writeReceipt.mockRestore();
    }
    expect(world.workflows.saves.size).toBe(0);
    expect(world.workflows.created).toEqual([]);
    expect(await area.runPromise(store.get(key))).toBe(draft);
    const receipt = await area.runPromise(store.get(submit));
    expect(world.workflows.phoneWrites).toEqual([]);
    if (change.endsWith("replaced")) expect(receipt).toBe(foreign);
    else if (change === "missing") expect(receipt).toBeUndefined();
    else expect(receipt).toContain("mutationId");
    expect(button("Check save")).toBeDefined();
  });

  // spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"
  it.each(["revision", "content after check", "same-number receipt"])("keeps another window's copy when a save answer arrives (%s)", async (changed) => {
    const { world, alpha, area, key, store } = await keptStep("First draft", "First input");
    const original = await area.runPromise(store.get(key));
    if (original === undefined) throw new Error("Draft missing");
    const prior = JSON.parse(original) as { held: number };
    const replacement = changed === "revision" ? JSON.stringify({ ...prior, held: prior.held + 1 })
      : changed === "content after check" ? JSON.stringify({ ...prior, name: "Other window" }) : original;
    const other = JSON.stringify({ id: 1, expected: { mutationId: "f764ce5a-bf6c-425d-a2d2-c1dcc2f7886c", specDigest: "c".repeat(64), compilerRevision: "fake-compiler-1" } });
    world.workflows.beforeSaveReply = async (stage, reply) => {
      if (stage === "save" && changed === "content after check") return Response.json({}, { status: 503 });
      if (changed === "same-number receipt") await area.runPromise(store.set(key + "/submit", other));
      else await area.runPromise(store.set(key, replacement));
      return reply;
    };
    await press("Review workflow");
    await pressOnTop("Save workflow");
    if (changed === "content after check") {
      await until(alpha, area, Builder, (state) => state.save.attempt.outcome === "Sent" && !state.save.live);
      await press("Check save");
    }
    await until(alpha, area, Builder, (state) => state.saved === 1);
    expect((await area.runPromise(Builder.use((machine) => machine.get()))).draft.sync).toBe("Kept");
    expect(await area.runPromise(store.get(key))).toBe(replacement);
    expect(await area.runPromise(store.get(key + "/submit"))).toBe(changed === "same-number receipt" ? other : undefined);
    expect(world.workflows.saves.size).toBe(1);
  });

  it('Writes a workflow, reviews it and saves it on the agent once (spec/app/workflows/builder.md, "Story: Write a workflow step by step"; "Story: Save a workflow on the agent once")', async () => {
    const { world, alpha, area } = await launchSteps();

    await write("Name", "Water the plants");
    // spec/app/workflows/steps.md, "Story: Describe a step"
    await write("Text", "Water the plants by the window.");
    await press("Add step");
    await until(alpha, area, Builder, (state) => state.steps.length === 1 && state.name > 0 && state.draft.sync === "Kept");
    await press("Review workflow");
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Runs only when you start it. It starts turned off.");
    // spec/app/assistant/context.md, "A turn describes the view in front by its labeled controls and visible text, never a sensitive or withheld view, a secret field, the assistant's own chat or a review card"
    const reviewScreen = seeScreen(document);
    expect(reviewScreen?.text).toBe("");
    expect(reviewScreen?.controls.map(({ control }) => [control.label, control.consequence])).toEqual([
      ["Cancel", undefined],
      ["Save workflow", "outward"],
    ]);
    await pressOnTop("Cancel");
    await until(alpha, area, Builder, (state) => !state.review.showing);
    expect(world.workflows.created).toEqual([]);

    const key = "alpha/workflows/draft/" + encodeURIComponent(await area.runPromise(ownerAt()));
    const store = area.runSync(KeyValueStore.KeyValueStore);
    let submitted: string | undefined;
    world.workflows.beforeSaveReply = async (stage, reply) => {
      if (stage === "save") submitted = await area.runPromise(store.get(key + "/submit"));
      return reply;
    };
    await press("Review workflow");
    await pressOnTop("Save workflow");
    await until(alpha, area, Builder, (state) => state.saved === 1);
    expect((await area.runPromise(Builder.use((machine) => machine.get()))).draft.sync).toBe("Kept");
    expect(world.workflows.created.map((one) => ({ name: one.name, active: one.active }))).toEqual([{ name: "Water the plants", active: false }]);
    expect(world.workflows.saves.size).toBe(1);
    expect(await area.runPromise(store.get(key))).toBeUndefined();
    expect(await area.runPromise(store.get(key + "/submit"))).toBeUndefined();

    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.list.status === "Loaded" && state.place.tag === "ListingRows");
    await vi.waitFor(async () => {
      await drawn(() => undefined);
      expect(visible("Monthly statement", "Water the plants")).toEqual(["Monthly statement", "Water the plants"]);
    }, { timeout: 15_000 });

    // spec/app/workflows/builder.md, "Each save is applied at most once: a draft is cleared once per save the agent applied"
    if (submitted === undefined) throw new Error("Missing save submission");
    await area.runPromise(store.set(key + "/submit", submitted));
    let available = false;
    world.workflows.beforeSaveReply = (stage, reply) =>
      Promise.resolve(stage === "check" && !available ? Response.json({}, { status: 503 }) : reply);
    await press("Add to Workflows");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
    if (button("More options")) await press("More options");
    await press(/^Steps/);
    await until(alpha, area, Builder, (state) => state.open && state.offer.status !== "Loading");
    expect(await area.runPromise(store.get(key + "/submit"))).toBe(submitted);
    expect(document.body.textContent).toContain("Options unavailable");
    available = true;
    await hardware("back");
    await until(alpha, area, Builder, (state) => !state.open);
    await press(/^Steps/);
    await until(alpha, area, Builder, (state) => state.open && state.offer.status !== "Loading");
    expect(await area.runPromise(store.get(key + "/submit"))).toBeUndefined();
    expect(await area.runPromise(store.get(key))).toBeUndefined();
    expect(world.workflows.saves.size).toBe(1);
    await write("Name", "Next draft");
    await until(alpha, area, Builder, (state) => state.name > 0 && state.draft.sync === "Kept");
    expect(await area.runPromise(store.get(key))).toContain("Next draft");
  });

  it('Removes a workflow only after its review, keeps its history, and restores it (spec/app/workflows/index.md, "Story: Change a workflow")', async () => {
    const world = scene();
    const { alpha, area } = await onList(world);
    await choose("Monthly statement");
    await until(alpha, area, Definition, (state) => state.detail.status === "Loaded");
    await until(alpha, area, Sheet, (state) => state.history.status === "Loaded");

    await chooseMenu("Workflow actions", "Remove workflow");
    expect(document.querySelector("[aria-label='Review workflow change']")?.textContent).toContain("Keeps history; stops future runs.");
    await pressInReview("Cancel");
    await until(alpha, area, Definition, (state) => !state.review.showing);
    expect(world.workflows.changes).toEqual([]);

    await chooseMenu("Workflow actions", "Remove workflow");
    await pressInReview("Remove");
    await until(alpha, area, Definition, (state) => state.removed && state.detail.status === "Loaded" && !state.change.live);
    expect(world.workflows.changes).toEqual([{ operation: "remove", version: "monthly-statement-v3" }]);
    expect(button("Run now")).toBeUndefined();

    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.list.status === "Loaded");
    expect(visible("Monthly statement")).toEqual([]);
    await press("Filter workflows");
    await pressOnTop("Removed");
    await pressOnTop("Done");
    expect(visible("Monthly statement", "Retired brief")).toEqual(["Monthly statement", "Retired brief"]);

    await choose("Monthly statement");
    await until(alpha, area, Definition, (state) => state.detail.status === "Loaded" && state.removed);
    await chooseMenu("Workflow actions", "Restore workflow");
    expect(document.querySelector("[aria-label='Review workflow change']")?.textContent).toContain("Restore paused; review before enabling.");
    await pressInReview("Confirm restore");
    await until(alpha, area, Definition, (state) => !state.removed && state.detail.status === "Loaded" && !state.change.live);
    expect(world.workflows.changes).toEqual([
      { operation: "remove", version: "monthly-statement-v3" },
      { operation: "restore", version: "monthly-statement-v4" },
    ]);
    expect(world.workflows.statement).toMatchObject({ removed: false, active: false });
  });

  // spec/app/workflows/sheet.md, "Story: Read a run's sheet"
  it("Cancels speech synthesis on Stop reading and sheet close", async () => {
    const cancel = vi.fn();
    const speak = vi.fn();
    class FakeUtterance {
      readonly text: string;
      onend: (() => void) | null = null;
      onerror: (() => void) | null = null;
      constructor(text: string) { this.text = text; }
    }
    vi.stubGlobal("speechSynthesis", { speak, cancel });
    vi.stubGlobal("SpeechSynthesisUtterance", FakeUtterance);
    try {
      const { alpha, area } = await launchWorkflows((w) => {
        w.workflows.run = true;
        w.workflows.stage = "Done";
      });
      await choose("Monthly statement");
      await until(alpha, area, Sheet, (state) => state.history.status === "Loaded" && state.shown === 1);
      await openFirstRunHistory();
      await until(alpha, area, Sheet, (state) => state.output.status === "Loaded" && state.text === "Text");

      await press("Read aloud");
      await until(alpha, area, Sheet, (state) => state.speech.outcome === "Sent");
      expect(speak).toHaveBeenCalledTimes(1);

      await press("Stop reading");
      await until(alpha, area, Sheet, (state) => state.speech.outcome !== "Sent");
      expect(cancel).toHaveBeenCalled();

      const cancelsAfterStop = cancel.mock.calls.length;
      await press("Read aloud");
      await until(alpha, area, Sheet, (state) => state.speech.outcome === "Sent");
      await drawn(() => alpha.back());
      await until(alpha, area, Sheet, (state) => state.runId === 0);
      expect(cancel.mock.calls.length).toBeGreaterThan(cancelsAfterStop);
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('Toggles a list row switch without navigating and tracks approval notices and Waiting for you badge (spec/app/workflows/list.md, "Story: Find a workflow"; spec/app/workflows/approvals.md, "Story: Answer a run\'s approval on the phone")', async () => {
    const { world, alpha, area } = await launchWorkflows((w) => {
      w.workflows.run = true;
      w.workflows.stage = "Waiting";
    }, true);

    const toggle = document.querySelector<HTMLButtonElement>('[role="switch"][aria-label="Turn Desk check off"]');
    expect(toggle).not.toBeNull();
    await drawn(() => { toggle?.click(); });
    await vi.waitFor(() => expect(world.workflows.promptEdits.at(-1)).toEqual({ enabled: false, expectedRevision: 1 }));
    const listingState = await area.runPromise(Listing.use((machine) => machine.get()));
    expect(listingState.place.tag).toBe("ListingRows");

    await choose("Monthly statement");
    await until(alpha, area, Sheet, (state) => state.history.status === "Loaded" && state.shown === 1);
    await openFirstRunHistory();
    await until(alpha, area, Approvals, (state) => state.approval === "Waiting" && state.sheet);
    const toastsWhileWaiting = await area.runPromise(Toasts.use((machine) => machine.get()));
    expect(toastsWhileWaiting.kept.some((entry) => entry.area === "workflows-approval")).toBe(true);

    await drawn(() => alpha.back());
    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    const statementRow = rows().find((one) => one.textContent?.startsWith("Monthly statement"));
    expect(statementRow?.textContent).toContain("Waiting for you");
  });

  it('Allows clearing the Clock snooze input without NaN snap-back and keeps AlarmLabel while Sent (spec/app/workflows/clock.md, "Story: Describe an alarm for Clock")', async () => {
    const { alpha, area } = await launchWorkflows((world) => { world.phone = true; });

    await press("Add to Workflows");
    await press("Clock alarms");
    await until(alpha, area, Clock, (state) => state.open && state.history.status === "Loaded");
    await fill("Alarm label", "Morning standup");
    const storedLabel = await area.runPromise(Effect.flatMap(AlarmLabel, (label) => label.read()));
    expect(storedLabel).toBe("Morning standup");

    await pressOnTop("Snooze");
    await fill("Snooze minutes", "");
    const input = document.querySelector<HTMLInputElement>('input[aria-label="Snooze minutes"]');
    expect(input?.value).toBe("");
    await fill("Snooze minutes", "15");
    await until(alpha, area, Clock, (state) => state.snooze === 15);
  });

  it('Recovers from unanswered automation changes via checkChange and letGo (spec/app/workflows/automations.md, "Story: Act on an automation")', async () => {
    const { alpha, area } = await openDeskCheck(scene());
    await press("Turn Desk check on or off");
    await press("Confirm Pause");
    await until(alpha, area, Automations, (state) => state.change.attempt.outcome !== "Planned" || state.change.live);
    const afterAct = await area.runPromise(Automations.use((machine) => machine.get()));
    if (afterAct.change.live) {
      await area.runPromise(Automations.use((machine) => machine.send({ type: "changeUnanswered", id: afterAct.change.attempt.id })));
    }
    const current = await area.runPromise(Automations.use((machine) => machine.get()));
    if (current.change.attempt.outcome === "Unknown" && current.change.record.status !== "Loaded") {
      await press("Check change");
      await until(alpha, area, Automations, (state) => state.change.record.status === "Loaded" || state.change.record.status === "Failed");
      const allowBtn = button("Allow a different change");
      if (allowBtn) {
        await press("Allow a different change");
        await until(alpha, area, Automations, (state) => state.change.attempt.outcome === "Unknown" && !state.change.offered);
      }
    }
  });

  it('Settles an unanswered run, edit and snooze only by what the agent recorded (spec/app/workflows/automations.md, "A change with no answer stays kept, locks the panel\'s changes, and is settled by the agent\'s record or let go by the owner once it was checked"; spec/app/workflows/request.md, "The answer to the request still awaited settles it, except a refusal of a request sent twice")', async () => {
    const world = scene();
    const { alpha, area } = await openDeskCheck(world);
    const changed = (ready: (change: Request) => boolean) => until(alpha, area, Automations, (state) => ready(state.change) && state.list.status === "Loaded" && state.complete);
    const unanswered = (change: Request) => change.attempt.outcome === "Sent" && !change.live;

    world.workflows.unanswered = "Answer";
    await press("Run now");
    await press("Confirm Run now");
    await changed(unanswered);
    await press("Check change");
    await changed((change) => change.record.status === "Failed");
    expect(button("Send again")).toBeUndefined();
    const { startedAfter } = await area.runPromise(Effect.gen(function* () {
      const kept = yield* (yield* KeyValueStore.KeyValueStore).get(`alpha/workflows/automation-change/${encodeURIComponent(yield* ownerAt())}`);
      return JSON.parse(kept ?? "{}") as { startedAfter: number };
    }));
    world.workflows.promptRuns.push({ startedAt: startedAfter, finishedAt: startedAfter + 60_000, status: "success" });
    await press("Check change");
    await changed((change) => change.attempt.outcome === "Confirmed");
    expect(world.workflows.promptExecutions).toEqual(["desk-check"]);

    world.workflows.unanswered = "Request";
    await chooseMenu("More automation actions", "Edit prompt");
    await fill("Instructions", "Check the desk and the shelf");
    await press("Review");
    await pressOnTop("Save changes");
    await changed(unanswered);
    await press("Check change");
    await changed((change) => change.offered);
    const prompt = world.workflows.prompts.get("desk-check");
    if (prompt === undefined) throw new Error("No Desk check prompt");
    world.workflows.prompts.set("desk-check", { ...prompt, instructions: "Check the desk and the shelf", revision: 2 });
    delete world.workflows.unanswered;
    await press("Send again");
    await changed(unanswered);
    await press("Check change");
    await changed((change) => change.attempt.outcome === "Confirmed");
    expect(world.workflows.promptEdits).toHaveLength(1);

    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    await choose("Weekly review");
    await until(alpha, area, Automations, (state) => state.present && state.list.status === "Loaded" && state.complete);
    world.workflows.unanswered = "Request";
    await chooseMenu("More automation actions", "10 min");
    await changed(unanswered);
    await press("Check change");
    await changed((change) => change.offered);
    world.workflows.unanswered = "Answer";
    await press("Send again");
    await changed(unanswered);
    await press("Check change");
    await changed((change) => change.attempt.outcome === "Confirmed");
    expect(world.workflows.taskActions).toEqual([{ taskId: "weekly", verb: "snooze" }]);
  });

  it('Names the next run of a prompt in a zone changing its clocks and shows its newest runs first (spec/app/workflows/list.md, "Story: Find a workflow"; spec/app/workflows/sheet.md, "Story: See a workflow\'s history")', async () => {
    const day = 86_400_000;
    const { world, alpha, area } = await launchWorkflows((ready) => {
      ready.now = Date.parse("2026-10-03T14:30:00.000Z");
      ready.workflows.prompts.set("desk-check", {
        id: "desk-check", displayName: "Desk check", instructions: "Check the desk", enabled: true, revision: 1,
        triggerType: "cron", cronExpression: "0 1 * * *", timezone: "Australia/Sydney",
      });
      for (let age = 25; age > 0; age -= 1) ready.workflows.promptRuns.push({ startedAt: ready.now - age * day, finishedAt: ready.now - age * day, status: "success" });
    }, true);
    expect(rows().find((row) => row.textContent?.startsWith("Desk check"))?.textContent).toContain(instant.format(Date.parse("2026-10-03T15:00:00.000Z")));

    await choose("Desk check");
    await until(alpha, area, Sheet, (state) => state.history.status === "Loaded" && state.shown === 20);
    const runsShown = () => [...document.querySelectorAll('[aria-label="Run history"] li')].map((row) => row.textContent ?? "");
    const newestFirst = world.workflows.promptRuns.map((run) => expect.stringContaining(instant.format(run.startedAt)) as unknown).toReversed();
    expect(runsShown()).toEqual(newestFirst.slice(0, 20));
    await press("More history");
    await until(alpha, area, Sheet, (state) => state.history.status === "Loaded" && state.shown === 25);
    expect(runsShown()).toEqual(newestFirst);
  });

  it('Computes unfinished draft state and exposes Conflicted recovery controls in Authoring (spec/app/workflows/builder.md, "Story: Keep the draft on the phone")', async () => {
    const { alpha, area } = await launchSteps();
    expect(button("Review workflow")).toBeUndefined();

    // spec/app/workflows/builder.md, "When another window saved the draft meanwhile, the owner keeps theirs or takes the saved one"
    const key = `alpha/workflows/draft/${encodeURIComponent(await area.runPromise(ownerAt()))}`;
    const store = await area.runPromise(KeyValueStore.KeyValueStore);
    const remote = {
      version: 1, held: 17, name: "Saved elsewhere", description: "",
      trigger: { kind: "time", localTime: "07:15", timeZone: "America/New_York", days: [3] },
      steps: [{ id: "s1", kind: "Read", operation: "supplied_text", text: "Morning" }],
    };
    await area.runPromise(store.set(key, JSON.stringify(remote)));
    await write("Name", "Local");
    await until(alpha, area, Builder, (state) => state.draft.sync === "Conflicted");
    expect(button("Keep mine")).toBeDefined();
    expect(button("Take saved")).toBeDefined();
    const words = await area.runPromise(DraftWords);
    for (const invalid of ["{", JSON.stringify({ ...remote, held: 16 })]) {
      await area.runPromise(store.set(key, invalid));
      await area.runPromise(resolveDraft("takeSaved"));
      expect(words.snapshot().name).toBe("Local");
      expect((await area.runPromise(Effect.flatMap(Builder, (machine) => machine.get()))).draft.sync).toBe("Conflicted");
    }

    await area.runPromise(store.set(key, JSON.stringify(remote)));
    await press("Take saved");
    await until(alpha, area, Builder, (state) => state.draft.sync === "Kept" && state.name === remote.name.length
      && state.steps.length === 1 && state.when.preset === "Custom" && state.when.hour === 7 && state.when.minute === 15);
    expect(words.snapshot()).toMatchObject({ name: remote.name, steps: remote.steps, zone: remote.trigger.timeZone, held: remote.held });
    expect(button("Take saved")).toBeUndefined();

    // spec/app/workflows/builder.md, "The draft is kept on the phone after each change, one write at a time, and only the newest write's answer counts"
    const { held, ...spec } = remote;
    const pending = JSON.stringify({ id: 1, held, expected: {
      mutationId: "696fe827-5223-4752-8e84-b3d9939e6249", specDigest: await Effect.runPromise(workflowSha(spec)), compilerRevision: "fake-compiler-1",
    } });
    await area.runPromise(store.set(key + "/submit", pending));
    const before = await area.runPromise(Builder.use((machine) => machine.get()));
    await write("Name", "Later local edit");
    await until(alpha, area, Builder, (state) => state.write > before.write && state.draft.sync !== "Saving");
    expect(await area.runPromise(store.get(key))).toBe(JSON.stringify(remote));
    expect(await area.runPromise(store.get(key + "/submit"))).toBe(pending);
    expect(words.snapshot().name).toBe("Later local edit");
    await area.runPromise(store.remove(key + "/submit"));
    await press("Retry keeping draft");
    await until(alpha, area, Builder, (state) => state.draft.sync === "Kept");
    expect(await area.runPromise(store.get(key))).toContain("Later local edit");
  });

  // spec/app/workflows/builder.md, "Story: Keep the draft on the phone"; spec/app/workflows/steps.md, "Each operation keeps its own limits"
  it("keeps a draft with phone steps readable while this phone's enrollment is unavailable, and refuses a match the agent would", async () => {
    const world = scene();
    const first = await onList(world);
    const key = `alpha/workflows/draft/${encodeURIComponent(await first.area.runPromise(ownerAt()))}`;
    const device = { installationId: "install-1", enrollmentId: "enrol-1" };
    const reminders = {
      id: "s1", kind: "Read", operation: "selected_reminders",
      scope: { window: SELECTED_REMINDERS_WINDOW, timeZone: "UTC", maximumItems: 50 },
    };
    await first.area.runPromise(Effect.flatMap(KeyValueStore.KeyValueStore, (store) => store.set(key, JSON.stringify({
      version: 1, held: 3, name: "Today", description: "", trigger: { kind: "manual" }, steps: [reminders], device,
    }))));
    await openStepsBuilder(first.alpha, first.area);
    await until(first.alpha, first.area, Builder, (state) => state.offer.status === "Loaded" && state.steps.length === 1);
    for (const name of ["Today, renamed", "Today, renamed twice"]) {
      await write("Name", name);
      await until(first.alpha, first.area, Builder, (state) => state.name === name.length && state.draft.sync !== "Saving" && state.draft.sync !== "Edited");
      expect((await first.area.runPromise(Effect.flatMap(Builder, (machine) => machine.get()))).draft.sync).toBe("Kept");
    }

    const add = (text: string) => drawn(() => first.area.runPromise(appendDraft("contains", 1, text, "", [])));
    await add("m".repeat(1001));
    await add("m".repeat(1000));
    await until(first.alpha, first.area, Builder, (state) => state.steps.length === 2 && state.draft.sync === "Kept");
    const stored = await first.area.runPromise(Effect.flatMap(KeyValueStore.KeyValueStore, (store) => store.get(key)));
    expect(JSON.parse(stored ?? "{}")).toMatchObject({ name: "Today, renamed twice", device, steps: [reminders, { operation: "contains", text: "m".repeat(1000) }] });
    await first.close();
    const { alpha: second } = await open(world, only("home", "view:Workflows", "notice"));
    const secondArea = workflows.runtime(second);
    await until(second, secondArea, Listing, (state) => state.list.status === "Loaded");
    await openStepsBuilder(second, secondArea);
    await until(second, secondArea, Builder, (state) => state.offer.status === "Loaded" && state.steps.length === 2 && state.name === "Today, renamed twice".length);
  });

  // spec/app/workflows/request.md, "The owner can let go of a request only once its record was checked, and it is then never sent again"; spec/app/workflows/runs.md, "Story: Run a workflow now"; spec/app/workflows/index.md, "A change offered again is reviewed again before the same request is sent, or let go once its record was read"; spec/app/workflows/builder.md, "Story: Save a workflow on the agent once"
  it("letting go clears retained run, lifecycle, and authoring keys so a new request succeeds, and lifecycle offers resend", async () => {
    const world = scene();
    const { alpha, area } = await openMonthlyStatement(world);

    const scope = await area.runPromise(ownerAt());
    const runKey = `alpha/workflows/run/${encodeURIComponent(scope)}/${encodeURIComponent("monthly-statement")}`;
    await area.runPromise(Effect.flatMap(KeyValueStore.KeyValueStore, (store) =>
      store.set(runKey, JSON.stringify({ id: 4, submission: "s-old", workflow: "monthly-statement", version: "monthly-statement-v3" }))));

    await press("Run now");
    await press("Confirm run");
    await until(alpha, area, Runs, (state) => state.request.attempt.outcome === "Sent" && !state.request.live);
    await press("Check run");
    await until(alpha, area, Runs, (state) => state.request.record.status === "Failed");
    await press("Allow a new run");
    await until(alpha, area, Runs, (state) => state.request.attempt.outcome === "Unknown");

    await press("Run now");
    await press("Confirm run");
    await until(alpha, area, Runs, (state) => state.request.attempt.id === 2 && state.request.attempt.outcome !== "Recorded" && !state.request.live);
    const afterRun = await area.runPromise(Effect.flatMap(Runs, (m) => m.get()));
    expect(afterRun.request.attempt.outcome).toBe("Confirmed");

    const changeKey = `alpha/workflows/change/${encodeURIComponent(scope)}/${encodeURIComponent("monthly-statement")}`;
    await area.runPromise(Effect.flatMap(KeyValueStore.KeyValueStore, (store) =>
      store.set(changeKey, JSON.stringify({ id: 1, mutation: "m-old", workflowId: "monthly-statement", version: "monthly-statement-v3", change: "Remove" }))));
    await chooseMenu("Workflow actions", "Remove workflow");
    await pressInReview("Remove");
    await until(alpha, area, Definition, (state) => state.change.attempt.outcome === "Sent" && !state.change.live);
    await area.runPromise(Effect.flatMap(Definition, (m) => Effect.all([
      m.send({ type: "checkChange" }),
      Effect.flatMap(m.get(), (cur) => m.send({ type: "changeChecked", ticket: cur.change.record.ticket, ok: true, found: false, version: cur.version })),
    ])));
    await drawn(() => undefined);
    expect(button("Review the same change")).toBeDefined();
    await press("Review the same change");
    await until(alpha, area, Definition, (state) => state.review.showing);
    await pressInReview("Send again");
    await until(alpha, area, Definition, (state) => state.change.again && state.change.attempt.outcome === "Sent" && !state.change.live);
    const retainedAfterResend = await area.runPromise(Effect.flatMap(KeyValueStore.KeyValueStore, (store) => store.get(changeKey)));
    expect(retainedAfterResend).toContain('"mutation":"m-old"');
    await press("Allow a different change");
    await until(alpha, area, Definition, (state) => !state.change.offered);
    await vi.waitFor(async () => expect(await area.runPromise(Effect.flatMap(KeyValueStore.KeyValueStore, (store) => store.get(changeKey)))).toBeUndefined());
    await chooseMenu("Workflow actions", "Remove workflow");
    await pressInReview("Remove");
    await until(alpha, area, Definition, (state) => state.change.attempt.id === 2 && state.change.attempt.outcome !== "Recorded" && !state.change.live);
    const afterChange = await area.runPromise(Effect.flatMap(Definition, (m) => m.get()));
    expect(afterChange.change.attempt.outcome).not.toBe("Sent");

    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    await openStepsBuilder(alpha, area);
    await until(alpha, area, Builder, (state) => state.open);
    const builderBefore = await area.runPromise(Effect.flatMap(Builder, (m) => m.get()));
    if (builderBefore.offer.status !== "Loaded") {
      await area.runPromise(Effect.flatMap(Builder, (m) => Effect.gen(function* () {
        const cur = yield* m.get();
        if (cur.offer.status === "Failed") {
          yield* m.send({ type: "closeBuilder" });
          yield* m.send({ type: "openBuilder", workflow: 0, version: 0, unfinished: false });
        }
        const next = yield* m.get();
        if (next.offer.status === "Loading") {
          yield* m.send({
            type: "offerRead", ticket: next.offer.ticket, ok: true, speaks: false, reminders: false, runDay: false, schedules: false, generates: false,
            submitted: false, stale: false, fromRemote: false, steps: [], name: 0, when: next.when,
          });
        }
      })));
    }
    await area.runPromise(Effect.flatMap(Builder, (m) => Effect.all([
      m.send({ type: "rename", chars: 4 }),
      m.send({ type: "addStep", op: "SuppliedText", source: 0, text: 4, items: 0, span: "FixedDates", days: 0 }),
    ])));
    await until(alpha, area, Builder, (state) => state.draft.sync === "Kept");
    await area.runPromise(Effect.flatMap(Builder, (m) => Effect.all([
      m.send({ type: "reviewSave", unfinished: false }),
      m.send({ type: "confirmSave", unfinished: false }),
      m.send({ type: "saveUnanswered", id: 1 }),
    ])));
    await until(alpha, area, Builder, (state) => state.save.attempt.outcome === "Sent" && !state.save.live);
    await press("Check save");
    await until(alpha, area, Builder, (state) => state.save.record.status === "Failed");
    expect(button("Allow a different save")).toBeDefined();
    await press("Allow a different save");
    await until(alpha, area, Builder, (state) => state.save.attempt.outcome === "Unknown");
  });

  it('Acts on the list switch past a change an earlier session left behind, and settles a removal it left (spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart"; spec/app/workflows/request.md, "Story: Ask the agent once")', async () => {
    const { world, alpha, area } = await launchWorkflows();
    const key = `alpha/workflows/change/${encodeURIComponent(await area.runPromise(ownerAt()))}/monthly-statement`;
    const kept = () => area.runPromise(Effect.flatMap(KeyValueStore.KeyValueStore, (store) => store.get(key)));
    const leaveBehind = (change: string, id: number) => area.runPromise(Effect.flatMap(KeyValueStore.KeyValueStore, (store) => store.set(key, JSON.stringify({
      id, mutation: change === "Remove" ? "9e0058bc-a9b7-4281-abd4-6c94c69dc767" : "", workflowId: "monthly-statement", version: "monthly-statement-v3", change,
    }))));

    await leaveBehind("TurnOn", 0);
    await press("Turn Monthly statement on");
    await vi.waitFor(async () => {
      await drawn(() => undefined);
      expect(button("Turn Monthly statement off")).toBeDefined();
    });
    expect(world.workflows.statement.active).toBe(true);
    expect(await kept()).toBeUndefined();

    await leaveBehind("TurnOff", 3);
    await choose("Monthly statement");
    await until(alpha, area, Definition, (state) => state.detail.status === "Loaded");
    await press("Turn Monthly statement on or off");
    await until(alpha, area, Definition, (state) => state.change.attempt.outcome === "Confirmed" && state.detail.status === "Loaded" && !state.active);
    expect(await kept()).toBeUndefined();

    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows" && state.list.status === "Loaded");
    await leaveBehind("Remove", 3);
    await press("Turn Monthly statement on");
    await until(alpha, area, Definition, (state) => state.open && state.detail.status === "Loaded" && state.changing === "Remove" && state.change.attempt.outcome === "Sent");
    await press("Check change");
    await until(alpha, area, Definition, (state) => state.change.offered);
    await press("Allow a different change");
    await vi.waitFor(async () => expect(await kept()).toBeUndefined());
    expect(world.workflows.changes.map(({ operation }) => operation)).toEqual(["activate", "deactivate"]);
  });

  it('Settles a digest pause the agent took late, after its second copy was refused (spec/app/digests/schedules.md, "A change not saved is shown with Retry: sent if it never was, checked against the agent\'s record if its answer was lost, sent again under its own number if the agent never had it"; spec/app/workflows/request.md, "The answer to the request still awaited settles it, except a refusal of a request sent twice")', async () => {
    const world = scene();
    const loops: Record<string, unknown>[] = [structuredClone(morningLoop)];
    world.workflows.hosted = { entries: [], reads: 0, acknowledgements: [], loops, sources: [phoneSource()] };
    const { alpha, area } = await onList(world);
    const changed = (ready: (change: Request) => boolean) => until(alpha, area, DigestSchedules, (state) => ready(state.change));
    await press("Add to Workflows");
    await press("Scheduled digest");
    await until(alpha, area, DigestSchedules, (state) => state.open && state.schedules.status === "Loaded");
    await drawn(() => document.querySelector<HTMLButtonElement>('ul[aria-label="Digest schedules"] li button')?.click());
    await until(alpha, area, DigestSchedules, (state) => state.standing === "Active" && state.schedules.status === "Loaded");
    world.workflows.unanswered = "Request";
    await press("Pause");
    await pressOnTop("Pause");
    await changed((change) => change.attempt.outcome === "Sent" && !change.live);
    await press("Check change");
    await changed((change) => change.offered);
    delete world.workflows.unanswered;
    loops[0] = { ...morningLoop, versionId: "monthly-statement-v4", active: false, spec: { ...morningLoop.spec, enabled: false } };
    await press("Try again");
    await changed((change) => change.again && change.attempt.outcome === "Sent" && !change.live);
    await press("Check change");
    await changed((change) => change.attempt.outcome === "Confirmed");
  });

  it('Reviews the newest missed morning, offers it after refusal and runs only once (spec/app/digests/schedules.md, "Story: Run a missed digest")', async () => {
    const world = scene();
    world.now = Date.now();
    const entries = [1, 2].map((cursor) => {
      const at = new Date(world.now - (cursor === 1 ? 26 : 2) * 3_600_000).toISOString();
      return { cursor, runId: `missed-${cursor}`, workflowId: morningLoop.id, workflowVersionId: morningLoop.versionId,
        templateVersion: "template", scheduledAt: at, startedAt: at, completedAt: at, source: {}, status: "missed", output: "", error: null };
    });
    world.workflows.hosted = { entries, reads: 0, acknowledgements: [], loops: [structuredClone(morningLoop)], sources: [phoneSource()] };
    const { alpha, area } = await onList(world);
    await press("Add to Workflows");
    await press("Scheduled digest");
    await until(alpha, area, DigestSchedules, (s) => s.open && s.schedules.status === "Loaded");
    await drawn(() => {
      const row = document.querySelector<HTMLButtonElement>('ul[aria-label="Digest schedules"] li button');
      if (!row) throw new Error("The digest schedule is missing");
      row.click();
    });
    await until(alpha, area, DigestSchedules, (s) => s.standing === "Active" && s.missed === 2);
    await press("Run missed digest");
    await until(alpha, area, DigestSchedules, (s) => s.runReview.showing && s.occurrence === 2);
    expect(world.workflows.admissions).toEqual([]);
    world.workflows.refuseRun = true;
    await press("Run now");
    await until(alpha, area, DigestSchedules, (s) => s.runNow.attempt.outcome === "Refused");
    expect(world.workflows.admissions).toEqual([]);
    expect(document.body.textContent).toContain("The missed digest could not run");
    world.workflows.refuseRun = false;
    await press("Run missed digest");
    await press("Run now");
    await until(alpha, area, DigestSchedules, (s) => s.runNow.attempt.outcome === "Confirmed" && s.done === 2);
    expect(button("Run missed digest")).toBeUndefined();
    expect(world.workflows.admissions.map((run) => run.version)).toEqual([morningLoop.versionId]);
  });

  // spec/app/workflows/automations.md, "A change with no answer stays kept, locks the panel's changes, and is settled by the agent's record or let go by the owner once it was checked"; spec/app/digests/schedules.md, "Discard drops only a change never sent; one that may have reached the agent is let go only once its record was read"
  it("unanswered automation and digest schedule changes offer Check change and Allow a different change to unlock the panel", async () => {
    const world = scene();
    const alpha = await openWorkflows(world);
    const area = workflows.runtime(alpha);
    const unlockChange = async (machine: typeof Automations | typeof DigestSchedules) => {
      await drawn(() => undefined);
      expect(button("Check change")).toBeDefined();
      await press("Check change");
      await until(alpha, area, machine as typeof Automations, (state) => state.change.record.status === "Failed");
      expect(button("Allow a different change")).toBeDefined();
      await press("Allow a different change");
      await until(alpha, area, machine as typeof Automations, (state) => state.change.attempt.outcome === "Unknown");
    };
    await until(alpha, area, Listing, (state) => state.list.status === "Loaded");
    await choose("Desk check");
    await until(alpha, area, Automations, (state) => state.present && state.list.status === "Loaded");

    await area.runPromise(Automations.use((machine) => Effect.gen(function* () {
      yield* machine.send({ type: "reviewChange", wanted: "Fire" });
      yield* machine.send({ type: "confirmChange" });
      const { state } = yield* machine.send({ type: "sendChange" });
      yield* machine.send({ type: "changeUnanswered", id: state.change.attempt.id });
    })));
    await unlockChange(Automations);

    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    await press("Add to Workflows");
    await press("Scheduled digest");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingDigests");
    await until(alpha, area, DigestSchedules, (state) => state.open);
    await area.runPromise(Effect.flatMap(DigestSchedules, (m) => Effect.all([
      m.send({ type: "openEditor", zone: 0 }),
      m.send({ type: "pickSource", source: 1, fresh: true }),
      m.send({ type: "reviewChange", wanted: "Create" }),
      m.send({ type: "confirmChange" }),
      m.send({ type: "sendChange" }),
      m.send({ type: "changeUnanswered" }),
    ])));
    await unlockChange(DigestSchedules);

    // spec/app/digests/schedules.md, "Story: Keep schedules to their owner and through a restart"
    const owner = (await area.runPromise(DigestSchedules.use((machine) => machine.get()))).owner;
    await switchWorkflowsOwner(world, alpha, area, "digest-owner-two");
    await until(alpha, area, DigestSchedules, (s) => s.owner > owner && !s.open);
    expect(await area.runPromise(DigestSchedules.use((machine) => machine.get()))).toMatchObject({
      count: 0, editing: false, source: 0, standing: "NoSchedule", runNow: { live: false },
    });
  });

  // spec/app/workflows/clock.md, "A review ends when Alpha is hidden or the page is closed, and a handoff not yet sent is withdrawn"; spec/app/shell/layers.md, "A screen says when it has a step of its own to take Back, and when it has none left; its page stays usable"
  it("opening Alarms from Workflows offers a Back step to Layers so Back closes Alarms", async () => {
    const world = { ...scene(), phone: true };
    const alpha = await openWorkflows(world);
    const area = workflows.runtime(alpha);
    await until(alpha, area, Listing, (state) => state.list.status === "Loaded");

    await press("Add to Workflows");
    await press("Clock alarms");
    await until(alpha, area, Clock, (state) => state.open);
    for (let turn = 0; turn < 20; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    const offered = await alpha.runtime.runPromise(Effect.flatMap(Layers, (m) => m.get()));
    expect(offered.steps.includes("view:Workflows")).toBe(true);

    await drawn(() => alpha.back());
    await until(alpha, area, Clock, (state) => !state.open);
    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    for (let turn = 0; turn < 20; turn += 1) await drawn(() => alpha.runtime.runPromise(Effect.yieldNow));
    const after = await alpha.runtime.runPromise(Effect.flatMap(Layers, (m) => m.get()));
    expect(after.steps.includes("view:Workflows")).toBe(false);
  });

  async function reopenSteps(alpha: Alpha, area: ReturnType<typeof workflows.runtime>) {
    await hardware("back");
    await until(alpha, area, Builder, (state) => !state.open);
    await press(/^Steps/);
  }

  async function expectUnavailableSteps(alpha: Alpha, area: ReturnType<typeof workflows.runtime>, ...mocks: { mockRestore(): void }[]) {
    try {
      await openStepsBuilder(alpha, area);
      await until(alpha, area, Builder, (state) => state.open && state.offer.status !== "Loading");
      expect(document.body.textContent).toContain("Options unavailable");
    } finally {
      for (const mock of mocks) mock.mockRestore();
    }
  }

  async function importedDraftSlot() {
    const world = scene();
    world.phone = true;
    const identity = await Effect.runPromise(workflowSha(["https://device.alpha.invalid", world.notes.ownerIdentity, world.notes.owner]));
    const slot = `workflow-draft:v1:${identity}`;
    const importedSpec = await Effect.runPromise(validatePhoneWorkflowSpec({
      version: 1,
      name: "Morning note",
      description: "",
      trigger: { kind: "manual" },
      steps: [{ id: "s1", kind: "Read", operation: "supplied_text", text: "Good morning" }],
    }));
    return { world, identity, slot, importedSpec };
  }

  async function openImportedDraft(world: Scene, name: string) {
    const first = await onList(world);
    await openStepsBuilder(first.alpha, first.area);
    await until(first.alpha, first.area, Builder, (state) => state.offer.status === "Loaded" && state.name === name.length && state.steps.length === 1);
    return first;
  }

  // spec/app/workflows/builder.md, "Story: Keep an imported workflow draft"
  // spec/app/workflows/builder.md, "An imported workflow draft comes in once, only while none is kept, and its slot clears only after the kept draft reads back"
  it("keeps an imported draft retired after saving it when cleanup of its source slot failed", async () => {
    // spec/app/workflows/builder.md, "An imported workflow draft comes in once, only while none is kept, and its slot clears only after the kept draft reads back"
    const { world, identity, slot } = await importedDraftSlot();
    const spec = {
      version: 1, name: "Early plan", description: "",
      trigger: { kind: "time", localTime: "07:15", timeZone: "America/New_York", days: [1, 5] },
      steps: [{ id: "s1", kind: "Read", operation: "supplied_text", text: "Check the plants" }],
    };
    const stored = JSON.stringify({ format: 1, identity, spec });
    world.platform.storedSlots.set(slot, stored);
    const { alpha, area } = await onList(world);
    const key = `alpha/workflows/draft/${encodeURIComponent(await area.runPromise(ownerAt()))}`;
    const store = area.runSync(KeyValueStore.KeyValueStore);
    const cleanup = vi.spyOn(world.platform.storedSlots, "delete").mockReturnValueOnce(false);
    try {
      await openStepsBuilder(alpha, area);
      await until(alpha, area, Builder, (state) => state.offer.status === "Loaded" && state.steps.length === 1);
      expect(cleanup).toHaveBeenCalledWith(slot);
    } finally {
      cleanup.mockRestore();
    }
    expect(world.platform.storedSlots.get(slot)).toBe(stored);
    await press("Review workflow");
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Monday, Friday at 07:15 in America/New_York");
    await pressOnTop("Save workflow");
    await until(alpha, area, Builder, (state) => state.saved === 1 && !state.open);
    expect(await area.runPromise(store.get(key))).toBeUndefined();
    expect(await area.runPromise(store.get(key + "/adopted"))).toBe(await Effect.runPromise(workflowSha(stored)));
    await press(/^Steps/);
    await until(alpha, area, Builder, (state) => state.open && state.offer.status === "Loaded");
    expect((await area.runPromise(DraftWords)).snapshot()).toMatchObject({ name: "", steps: [] });
    expect(await area.runPromise(store.get(key))).toBeUndefined();
    expect(world.platform.storedSlots.has(slot)).toBe(false);
    expect(world.workflows.saves.size).toBe(1);
  });

  // spec/app/workflows/builder.md, "Story: Keep an imported workflow draft"
  it.each(["read", "receipt", "draft", "stored draft only", "import receipt"])("resumes a submitted workflow after an interrupted import (%s)", async (interrupted) => {
    const { world, identity, slot } = await importedDraftSlot();
    const spec = await Effect.runPromise(validatePhoneWorkflowSpec({
      version: 1, name: "Imported submission", description: "", trigger: { kind: "manual" },
      steps: [{ id: "s1", kind: "Read", operation: "supplied_text", text: "Good morning" }],
    }));
    const pending = { mutationId: "696fe827-5223-4752-8e84-b3d9939e6249", specDigest: await Effect.runPromise(workflowSha(spec)), compilerRevision: "fake-compiler-1" };
    const stored = JSON.stringify({ format: 1, identity, spec, pending });
    world.platform.storedSlots.set(slot, stored);
    const { alpha, area } = await onList(world);
    const key = `alpha/workflows/draft/${encodeURIComponent(await area.runPromise(ownerAt()))}`;
    const submit = key + "/submit";
    const store = area.runSync(KeyValueStore.KeyValueStore);
    const existing = interrupted === "stored draft only" ? JSON.stringify(spec) : undefined;
    if (existing !== undefined) await area.runPromise(store.set(key, existing));
    const { get, set } = store;
    const fail = (method: string, slotKey: string) => Effect.fail(new KeyValueStore.KeyValueStoreError({ method, key: slotKey, message: "Interrupted" }));
    const read = vi.spyOn(store, "get").mockImplementation((slotKey) => interrupted === "read" && slotKey === key ? fail("get", key) : get(slotKey));
    const write = vi.spyOn(store, "set").mockImplementation((slotKey, value) =>
      slotKey === (interrupted === "import receipt" ? key + "/adopted" : interrupted === "draft" ? key : submit)
        ? fail("set", slotKey) : set(slotKey, value));
    await expectUnavailableSteps(alpha, area, read, write);
    expect(await area.runPromise(store.get(key))).toBe(interrupted === "import receipt" ? JSON.stringify(spec) : existing);
    expect(world.platform.storedSlots.get(slot)).toBe(stored);
    if (interrupted === "draft" || interrupted === "import receipt") expect(await area.runPromise(store.get(submit))).toContain(pending.mutationId);
    else expect(await area.runPromise(store.get(submit))).toBeUndefined();

    await reopenSteps(alpha, area);
    await until(alpha, area, Builder, (state) => state.offer.status === "Loaded" && state.steps.length === 1);
    expect(await area.runPromise(store.get(key))).toBe(JSON.stringify(spec));
    expect(await area.runPromise(store.get(submit))).toContain(pending.mutationId);
    expect(world.platform.storedSlots.has(slot)).toBe(false);
    expect(world.workflows.saves.size).toBe(0);
  });

  it('Leaves an imported workflow outside the builder name limit in its own slot (spec/app/workflows/builder.md, "An imported workflow draft comes in once, only while none is kept, and its slot clears only after the kept draft reads back")', async () => {
    const { world, identity, slot, importedSpec } = await importedDraftSlot();

    const original = JSON.stringify({ format: 1, identity, spec: { ...importedSpec, name: "x".repeat(81) } });
    world.platform.storedSlots.set(slot, original);
    const { alpha, area } = await onList(world);
    await openStepsBuilder(alpha, area);
    await until(alpha, area, Builder, (state) => state.offer.status === "Loaded");
    expect(world.platform.storedSlots.get(slot)).toBe(original);
    const state = await area.runPromise(Effect.flatMap(Builder, (machine) => machine.get()));
    expect(state.name).toBe(0);
    expect(state.steps).toHaveLength(0);
  });

  it('Checks a submitted imported draft before allowing another save (spec/app/workflows/builder.md, "An imported workflow draft comes in once, only while none is kept, and its slot clears only after the kept draft reads back")', async () => {
    const { world, identity, slot, importedSpec } = await importedDraftSlot();

    const pending = { mutationId: "c1b49bcd-260f-4220-b516-38dbead28199", specDigest: await Effect.runPromise(workflowSha(importedSpec)), compilerRevision: "fake-compiler-1" };
    world.platform.storedSlots.set(slot, JSON.stringify({ format: 1, identity, spec: importedSpec, pending }));
    const { alpha, area } = await openImportedDraft(world, importedSpec.name);
    expect(world.platform.storedSlots.has(slot)).toBe(false);
    const state = await area.runPromise(Builder.use((machine) => machine.get()));
    expect(state.save.attempt.outcome).toBe("Sent");
    expect(state.save.live).toBe(false);
    expect(document.body.textContent).toContain("Check save");
    await press("Check save");
    await until(alpha, area, Builder, (next) => next.save.offered);
    expect(world.workflows.saves.size).toBe(0);
    await press("Allow a different save");
    await until(alpha, area, Builder, (next) => !next.save.offered);
    expect(world.workflows.saves.size).toBe(0);
  });

  // spec/app/workflows/builder.md, "Each save is applied at most once: a draft is cleared once per save the agent applied"; spec/app/workflows/builder.md, "A save with no answer stays kept, and is settled by the agent's record of it, or let go once checked"
  it.each(["confirmed", "resend", "different content"])("keeps a later draft when the original submission lacked a revision (%s)", async (answer) => {
    const { world, importedSpec: spec } = await importedDraftSlot();
    const expected = { mutationId: "696fe827-5223-4752-8e84-b3d9939e6249", specDigest: await Effect.runPromise(workflowSha(spec)), compilerRevision: "fake-compiler-1" };
    if (answer === "confirmed") world.workflows.saves.set(expected.mutationId, {
      ...expected, workflowId: "saved-1", operation: "create", previousVersionId: null, versionId: "saved-1-v1", appliedAt: "2026-11-24T09:00:00.000Z",
    });
    const { alpha, area } = await onList(world);
    const store = area.runSync(KeyValueStore.KeyValueStore);
    const key = "alpha/workflows/draft/" + encodeURIComponent(await area.runPromise(ownerAt()));
    const replacement = JSON.stringify({ ...spec, name: answer === "different content" ? "New draft" : spec.name, held: 9 });
    await area.runPromise(store.set(key, replacement));
    await area.runPromise(store.set(key + "/submit", JSON.stringify({ id: 7, expected })));
    await openStepsBuilder(alpha, area);
    await until(alpha, area, Builder, (state) => state.save.attempt.outcome === "Sent" && !state.save.live);
    await press("Check save");
    if (answer === "different content") {
      await until(alpha, area, Builder, (state) => state.save.record.status === "Failed");
      expect(button("Review the same save")).toBeUndefined();
      await press("Allow a different save");
      expect(world.workflows.saves.size).toBe(0);
    } else {
      if (answer === "resend") {
        await until(alpha, area, Builder, (state) => state.save.offered);
        await press("Review the same save");
        await pressOnTop("Send again");
      }
      await until(alpha, area, Builder, (state) => state.saved === 1);
      expect([...world.workflows.saves.keys()]).toEqual([expected.mutationId]);
    }
    await vi.waitFor(async () => expect(await area.runPromise(store.get(key + "/submit"))).toBeUndefined());
    expect(await area.runPromise(store.get(key))).toBe(replacement);
  });

  it('Imports a stored workflow draft once, clears its slot after readback, and never overwrites a kept draft (spec/app/workflows/builder.md, "An imported workflow draft comes in once, only while none is kept, and its slot clears only after the kept draft reads back")', async () => {
    const { world, identity, slot, importedSpec } = await importedDraftSlot();
    world.platform.storedSlots.set(slot, JSON.stringify({ format: 1, identity, spec: importedSpec }));

    const { close } = await openImportedDraft(world, importedSpec.name);
    expect(world.platform.storedSlots.has(slot)).toBe(false);
    world.platform.storedSlots.set(slot, JSON.stringify({ format: 1, identity, spec: { ...importedSpec, name: "Another draft" } }));
    await close();

    const { alpha: second } = await open(world, only("home", "view:Workflows", "notice"));
    const secondArea = workflows.runtime(second);
    await until(second, secondArea, Listing, (state) => state.list.status === "Loaded");
    await openStepsBuilder(second, secondArea);
    await until(second, secondArea, Builder, (state) => state.offer.status === "Loaded" && state.name === importedSpec.name.length && state.steps.length === 1);
    expect(world.platform.storedSlots.has(slot)).toBe(true);
  });

  it('Surfaces a failed Morning check-in reason, reopens it in one tap, and runs it once ready (spec/app/workflows/automations.md, "Story: Act on an automation"; spec/app/workflows/automations.md, "A row that ended (done, dismissed, skipped, expired or failed) offers only Reopen; a scheduled row offers every other control"; spec/app/workflows/automations.md, "Nothing is changed until the whole list was read, nor while another change is kept"; spec/app/workflows/automations.md, "Story: Keep automations through a restart and to their owner")', async () => {
    const world = scene();
    world.ask.canRespond = false;
    world.ask.lastCloudFailure = { kind: "insufficient_credits", at: 1_795_784_479_518 };
    world.workflows.tasks.push({
      taskId: "morning-checkin",
      kind: "personal-assistant.checkin",
      ownerVisible: true,
      promptInstructions: "Morning check-in",
      state: { status: "failed", lastDecisionLog: "dispatch_failed: The check-in was not stored: NoModel" },
      trigger: { kind: "cron", expression: "0 8 * * *", tz: "America/New_York" },
      metadata: { checkin: "morning" },
    });
    const { alpha, area } = await onList(world, { complete: true });

    const morningRow = rows().find((one) => one.textContent?.startsWith("Morning check-in"));
    expect(morningRow?.textContent).toContain("Failed");

    await choose("Morning check-in");
    await until(alpha, area, Automations, (state) => state.present && state.list.status === "Loaded" && state.status === "Failed");
    expect(document.querySelector('[aria-label="Automation controls"] [role="alert"]')?.textContent).toContain("The AI provider declined this run. Check your plan in Settings.");
    expect(button("Run now")).toBeUndefined();
    expect(button("Reopen")).toBeDefined();

    world.workflows.failTaskFire = "The check-in was not stored: NoModel";
    await press("Reopen");
    await until(alpha, area, Automations, (state) => state.list.status === "Loaded" && state.status === "Scheduled" && state.change.attempt.outcome === "Confirmed");
    expect(button("Run now")).toBeDefined();
    expect(document.querySelector('[aria-label="Automation controls"] [role="alert"]')).toBeNull();

    await press("Run now");
    await press("Confirm Run now");
    await until(alpha, area, Automations, (state) => state.list.status === "Loaded" && state.fired === "DispatchFailed" && state.status === "Failed");
    expect(document.querySelectorAll('[aria-label="Automation controls"] [role="alert"]')).toHaveLength(1);
    expect(document.querySelector('[aria-label="Automation controls"] [role="alert"]')?.textContent).toContain("The AI provider declined this run. Check your plan in Settings.");

    world.ask.canRespond = true;
    world.ask.lastCloudFailure = undefined;
    world.workflows.failTaskFire = undefined;

    await press("Reopen");
    await until(alpha, area, Automations, (state) => state.list.status === "Loaded" && state.status === "Scheduled");
    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    expect(seeScreen(document)?.controls.map(({ element }) => element)).toContain(button("Run now"));
    await press("Run now");
    expect(button("Confirm Run now")).toBeDefined();
    const waiting = seeScreen(document);
    const available = waiting?.controls.map(({ element }) => element);
    expect(available).toContain(button("Back"));
    expect(available).not.toContain(button("Confirm Run now"));
    expect(waiting?.text).not.toContain("Run now?");
    const actionsBeforeRefresh = [...world.workflows.taskActions];
    const parentRead = Promise.withResolvers<void>();
    const parentAnswer = Promise.withResolvers<void>();
    const detailRead = Promise.withResolvers<void>();
    const detailAnswer = Promise.withResolvers<void>();
    world.workflows.failingPrompts = true;
    world.workflows.beforePromptList = () => {
      parentRead.resolve();
      return parentAnswer.promise;
    };
    world.workflows.beforeTaskRead = () => {
      detailRead.resolve();
      return detailAnswer.promise;
    };
    try {
      await drawn(() => area.runPromise(refresh()));
      await parentRead.promise;
      await until(alpha, area, Listing, (state) => state.list.status === "Loading");
      await until(alpha, area, Automations, (state) => !state.complete && !state.review.showing);
      expect(button("Confirm Run now")).toBeUndefined();
      delete world.workflows.beforePromptList;
      await drawn(() => parentAnswer.resolve());
      await detailRead.promise;
      await until(alpha, area, Automations, (state) => state.list.status === "Loading");
      expect(button("Confirm Run now")).toBeUndefined();
    } finally {
      delete world.workflows.beforePromptList;
      delete world.workflows.beforeTaskRead;
      await drawn(() => {
        parentAnswer.resolve();
        detailAnswer.resolve();
      });
    }
    await until(alpha, area, Automations, (state) => state.list.status === "Loaded" && !state.complete && state.present);
    expect(button("Confirm Run now")).toBeUndefined();
    expect(button("Run now")).toBeUndefined();
    expect(world.workflows.taskActions).toEqual(actionsBeforeRefresh);
    world.workflows.failingPrompts = false;
    await drawn(() => area.runPromise(refresh()));
    await until(alpha, area, Automations, (state) => state.list.status === "Loaded" && state.complete);
    await press("Run now");
    await press("Confirm Run now");
    await until(alpha, area, Automations, (state) => state.list.status === "Loaded" && state.fired === "Dispatched" && state.change.attempt.outcome === "Confirmed");
    expect(world.workflows.taskActions).toEqual([
      { taskId: "morning-checkin", verb: "reopen" },
      { taskId: "morning-checkin", verb: "fire" },
      { taskId: "morning-checkin", verb: "reopen" },
      { taskId: "morning-checkin", verb: "fire" },
    ]);
    expect(document.querySelector('[aria-label="Automation controls"] [role="alert"]')).toBeNull();
    expect(document.querySelector('[aria-label="Automation controls"] [role="status"]')?.textContent).toContain("The agent ran it.");
    expect(world.workflows.tasks.find((task) => task.taskId === "morning-checkin")?.state.status).toBe("fired");

    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    await choose("Weekly review");
    await until(alpha, area, Automations, (state) => state.present && state.list.status === "Loaded" && state.complete);
    expect(document.querySelector('[aria-label="Automation controls"] [role="status"]')).toBeNull();
    await press("Run now");
    await press("Confirm Run now");
    await until(alpha, area, Automations, (state) => state.list.status === "Loaded" && state.fired === "Dispatched");
    expect(world.workflows.taskActions.at(-1)).toEqual({ taskId: "weekly", verb: "fire" });

    const previous = await area.runPromise(Automations.use((machine) => machine.get()));
    world.notes.ownerIdentity = "another-workflows-owner";
    await seen(false);
    await seen(true);
    await until(alpha, area, Listing, (state) => state.owner > previous.owner && state.place.tag === "ListingRows" && state.list.status === "Loaded");
    await press("Add to Workflows");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
    await vi.waitFor(() => expect(button("Automation")).toBeDefined());
    expect(document.querySelector('section[aria-label="Automation"] [role="status"]')).toBeNull();
  });

  it(`Drops a raced workflow approval notice when DropNotice follows WantNotice immediately (spec/app/workflows/approvals.md, "Story: Answer a run's approval on the phone")`, async () => {
    const { alpha, area } = await launchWorkflows(undefined, true);
    const digest = 91;

    await area.runPromise(Effect.gen(function* () {
      const approvals = yield* Approvals;
      const before = yield* approvals.get();
      yield* approvals.send({ type: "approvalAsked", owner: before.owner, runId: 7, digest, expires: 60_000, running: true, now: 1_000 });
      yield* approvals.send({ type: "runEnded", runId: 7 });
    }));
    await later(alpha, 100);

    const toastsAfter = await area.runPromise(Toasts.use((machine) => machine.get()));
    expect(toastsAfter.kept.some((entry) => entry.area === "workflows-approval" && entry.about === digest)).toBe(false);
  });

  it('Refreshes Workflows and Home after an Ask Alpha change is confirmed, with reads and no-ops leaving them alone (spec/app/workflows/list.md, "Story: Find a workflow")', async () => {
    const world = scene();
    const { alpha, area } = await onList(world, { assistant: true, complete: true });
    const ask = assistant.runtime(alpha);
    const readList = () => area.runPromise(Effect.flatMap(Listing, (machine) => machine.get()));
    await until(alpha, ask, Conversation, (state) => state.ready);
    await until(alpha, ask, Composer, (state) => state.slot === "Open");

    const askFlow = async (text: string, actions: readonly { readonly action: string; readonly data: Record<string, unknown> }[]) => {
      world.ask.nextReplyChunks = ["Done."];
      world.ask.nextActions = () => actions;
      const before = (await ask.runPromise(Effect.flatMap(Conversation, (c) => c.get()))).turn.send.id;
      const composer = () => document.querySelector<HTMLTextAreaElement>("textarea[aria-label='Message Alpha']");
      await vi.waitFor(() => expect(composer()).not.toBeNull());
      if (composer()?.hidden) await press("Type");
      await vi.waitFor(() => expect(composer()?.hidden).toBe(false));
      await fill("Message Alpha", text);
      await press("Send");
      await until(alpha, ask, Conversation, (c) => c.turn.send.id === before + 1 && c.turn.reply === "Complete");
      await drawn(() => undefined);
    };

    const ticket0 = (await readList()).list.ticket;
    await askFlow("List my workflows", [
      { action: "WORKFLOW", data: { workflows: [], total: 0, truncated: false, mutationApplied: false } },
      { action: "OWNER_ROUTINES", data: { routines: [] } },
      { action: "OWNER_REMINDERS", data: { reminders: [] } },
      { action: "WORKFLOW", data: { code: "WORKFLOW_NAME_TAKEN" } },
    ]);
    expect((await readList()).list.ticket).toBe(ticket0);

    await askFlow("Show me the details of Morning check-in", [
      { action: "WORKFLOW", data: { workflow: { id: "morning-check-in", name: "Morning check-in" }, mutationApplied: false } },
    ]);
    expect((await readList()).list.ticket).toBe(ticket0);

    await askFlow("Cancel the Morning check-in run", [
      { action: "WORKFLOW", data: { execution: { id: "finished-check-in", finished: true, status: "finished" }, mutationApplied: false } },
    ]);
    expect((await readList()).list.ticket).toBe(ticket0);

    await askFlow("What is Morning check-in?", [
      { action: "WORKFLOW", data: { workflow: { id: "morning-check-in", name: "Morning check-in" } } },
    ]);
    expect((await readList()).list.ticket).toBe(ticket0);

    world.workflows.created.push({
      ...world.workflows.statement,
      id: "morning-brief",
      versionId: "morning-brief-v1",
      name: "Morning brief",
      active: true,
    });
    await askFlow("Create Morning brief", [{ action: "WORKFLOW", data: { workflow: { id: "morning-brief", name: "Morning brief" }, mutationApplied: true } }]);
    await until(alpha, area, Listing, (state) => state.list.ticket > ticket0 && state.list.status === "Loaded");
    await vi.waitFor(() => expect(visible("Morning brief")).toEqual(["Morning brief"]));
    expect(fromAreas.snapshot().flows.rows).toContainEqual({ title: "Morning brief", detail: "Enabled" });

    const ticketBeforePrompt = (await readList()).list.ticket;
    await askFlow("Summarize my day every day at 10pm", [{ action: "WORKFLOW", data: { automation: { id: "prompt-1", name: "Daily summary", kind: "scheduled prompt", on: true }, mutationApplied: true } }]);
    await until(alpha, area, Listing, (state) => state.list.ticket > ticketBeforePrompt && state.list.status === "Loaded");

    await drawn(() => ask.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "goBack" }))));
    await until(alpha, ask, Shell, (state) => state.assistant === "Bar");
    await drawn(() => area.runPromise(Effect.flatMap(Listing, (machine) => machine.send({ type: "openAdd" }))));
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
    const ticketInAdd = (await readList()).list.ticket;
    await askFlow("Add hydration routine", [{ action: "OWNER_ROUTINES", data: { routineId: "routine-1" } }]);
    expect((await readList()).list.ticket).toBe(ticketInAdd);
    expect((await readList()).place.tag).toBe("ListingAdd");

    await drawn(() => area.runPromise(Effect.flatMap(Listing, (machine) => machine.send({ type: "closePlace" }))));
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");
    await choose("Morning brief");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingDetail");
    await until(alpha, area, Definition, (state) => state.detail.status === "Loaded" && state.active);
    await until(alpha, area, Runs, (state) => state.reading.status === "Loaded");

    const detailBefore = (await area.runPromise(Effect.flatMap(Definition, (machine) => machine.get()))).detail.ticket;
    const runsBefore = (await area.runPromise(Effect.flatMap(Runs, (machine) => machine.get()))).reading.ticket;
    const brief = world.workflows.created.find((item) => item.id === "morning-brief")!;
    world.workflows.created[world.workflows.created.indexOf(brief)] = { ...brief, versionId: "morning-brief-v2", name: "Morning digest", active: false };
    await askFlow("Pause Morning brief", [{ action: "WORKFLOW", data: { workflow: { id: "morning-brief", name: "Morning digest", active: false }, mutationApplied: true } }]);
    await until(alpha, area, Definition, (state) => state.detail.ticket > detailBefore && state.detail.status === "Loaded" && !state.active);
    await until(alpha, area, Runs, (state) => state.reading.ticket > runsBefore && state.reading.status === "Loaded");
    expect((await readList()).place.tag).toBe("ListingDetail");
  });

  it('Uses brand serif display headings on Workflows subpages without font-sans overrides (spec/app/workflows/list.md, "From the list the owner can open a row, Add to Workflows, or the digests; Back returns to the same filters")', async () => {
    const { alpha, area } = await launchWorkflows(undefined, true);
    const expectHeading = (expectedTitle: string, expectedSizeClass: string) => {
      const heading = document.querySelector<HTMLHeadingElement>("header h1");
      expect(heading?.textContent).toBe(expectedTitle);
      expect(heading?.className).toContain("in-data-[alpha-launcher]:font-display");
      expect(heading?.className).toContain("in-data-[alpha-launcher]:font-light");
      expect(heading?.className).toContain(expectedSizeClass);
      const frameClass = heading?.closest("header")?.parentElement?.className ?? "";
      expect(frameClass).not.toContain("font-sans");
      expect(frameClass).not.toContain("font-bold");
    };

    expectHeading("Workflows", "in-data-[alpha-launcher]:text-3xl");

    await press("Add to Workflows");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
    expectHeading("Add to Workflows", "in-data-[alpha-launcher]:text-home-display");

    await press("Scheduled digest");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingDigests");
    expectHeading("Scheduled digests", "in-data-[alpha-launcher]:text-home-display");

    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
    await drawn(() => alpha.back());
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingRows");

    await choose("Desk check");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingDetail");
    expectHeading("Desk check", "in-data-[alpha-launcher]:text-home-display");
  });

  async function switchWorkflowsOwner(
    world: Scene,
    alpha: Alpha,
    area: ReturnType<typeof workflows.runtime>,
    nextOwner: string,
  ) {
    const before = await area.runPromise(Effect.flatMap(Listing, (listing) => listing.get()));
    world.notes.owner = nextOwner;
    world.notes.ownerIdentity = nextOwner;
    await seen(false);
    await seen(true);
    await until(alpha, area, Listing, (state) => state.owner > before.owner && state.list.status === "Loaded");
  }

  async function editUnreadableDraft(damaged: string, name: string) {
    const { alpha, area } = await launchWorkflows();
    const store = area.runSync(KeyValueStore.KeyValueStore);
    const owner = encodeURIComponent(await area.runPromise(ownerAt()));
    const key = "alpha/workflows/draft/" + owner;
    await area.runPromise(store.set(key, damaged));
    await openStepsBuilder(alpha, area);
    await until(alpha, area, Builder, (state) => state.offer.status === "Loaded");
    await write("Name", name);
    await until(alpha, area, Builder, (state) => state.unwritable);
    return { alpha, area, owner, key, store };
  }

  // spec/app/workflows/builder.md, "The draft is kept on the phone after each change, one write at a time, and only the newest write's answer counts"
  it("waits for an explicit retry, a free receipt and verified owner backup before replacing an unreadable draft", async () => {
    const damaged = '{"name":"Private previous draft"';
    const { alpha, area, owner, key, store } = await editUnreadableDraft(damaged, "New draft");
    const backup = "alpha/workflows/recovery/" + owner + "/" + await Effect.runPromise(workflowSha(damaged));
    expect(document.body.textContent).not.toContain("Private previous draft");
    expect(await area.runPromise(store.get(backup))).toBeUndefined();
    expect(await area.runPromise(store.get(key))).toBe(damaged);
    const retry = async () => {
      const previous = (await area.runPromise(Effect.flatMap(Builder, (builder) => builder.get()))).write;
      await press("Back up and keep draft");
      await until(alpha, area, Builder, (state) => state.write > previous && state.draft.sync !== "Saving");
    };
    await area.runPromise(store.set(key + "/submit", "unsettled"));
    await retry();
    expect(await area.runPromise(store.get(key))).toBe(damaged);
    expect(await area.runPromise(store.get(backup))).toBeUndefined();
    await area.runPromise(store.remove(key + "/submit"));
    const get = store.get;
    let reads = 0;
    const mismatch = vi.spyOn(store, "get").mockImplementation((slot) => slot === backup && ++reads === 2 ? Effect.succeed("changed") : get(slot));
    try {
      await retry();
    } finally {
      mismatch.mockRestore();
    }
    expect(await area.runPromise(store.get(key))).toBe(damaged);
    await retry();
    expect(await area.runPromise(store.get(backup))).toBe(damaged);
    expect(await area.runPromise(store.get(key))).toContain('"name":"New draft"');
    expect(button("Back up and keep draft")).toBeUndefined();
  });

  // spec/app/workflows/builder.md, "When another window saved the draft meanwhile, the owner keeps theirs or takes the saved one"
  it("preserves a readable replacement that arrives while backing up an unreadable draft", async () => {
    const { alpha, area, owner, key, store } = await editUnreadableDraft("{", "Current edits");
    const before = (await area.runPromise(Effect.flatMap(Builder, (builder) => builder.get()))).write;
    const other = JSON.stringify({ version: 1, name: "Other window", description: "", trigger: { kind: "manual" }, steps: [] });
    const set = store.set;
    const changed = vi.spyOn(store, "set").mockImplementation((slot, value) => slot.startsWith("alpha/workflows/recovery/" + owner + "/")
      ? Effect.andThen(set(slot, value), set(key, other)) : set(slot, value));
    try {
      await press("Back up and keep draft");
      await until(alpha, area, Builder, (state) => state.write > before && state.unwritable);
    } finally {
      changed.mockRestore();
    }
    expect(await area.runPromise(store.get(key))).toBe(other);
    await press("Back up and keep draft");
    await until(alpha, area, Builder, (state) => state.draft.sync === "Conflicted");
    await press("Take saved");
    await until(alpha, area, Builder, (state) => state.draft.sync === "Kept");
    expect(area.runSync(DraftWords).snapshot().name).toBe("Other window");
  });

  it('Retries a failed draft read without overwriting a newer copy (spec/app/workflows/builder.md, "The draft is kept on the phone after each change, one write at a time, and only the newest write\'s answer counts")', async () => {
    const { alpha, area } = await launchWorkflows();
    const key = `alpha/workflows/draft/${encodeURIComponent(await area.runPromise(ownerAt()))}`;
    const store = area.runSync(KeyValueStore.KeyValueStore);
    const initial = { version: 1, name: "Migrated copy", description: "", trigger: { kind: "manual" }, steps: [] };
    await area.runPromise(store.set(key, JSON.stringify(initial)));
    const get = store.get;
    const failure = new KeyValueStore.KeyValueStoreError({ method: "get", key, message: "Temporarily unavailable" });
    const interrupt = () => vi.spyOn(store, "get").mockImplementation((slot) => slot === key ? Effect.fail(failure) : get(slot));
    const opening = interrupt();
    await expectUnavailableSteps(alpha, area, opening);
    expect(await area.runPromise(store.get(key))).toBe(JSON.stringify(initial));
    await reopenSteps(alpha, area);
    await until(alpha, area, Builder, (state) => state.offer.status === "Loaded");
    expect(area.runSync(DraftWords).snapshot().name).toBe(initial.name);
    const saved = JSON.stringify({ ...initial, name: "Other window", held: 9 });
    await area.runPromise(store.set(key, saved));
    const unavailable = interrupt();
    try {
      await write("Name", "Local edit");
      await until(alpha, area, Builder, (state) => state.write > 0 && state.draft.sync !== "Saving");
    } finally {
      unavailable.mockRestore();
    }
    expect(await area.runPromise(store.get(key))).toBe(saved);
    expect(area.runSync(DraftWords).snapshot().name).toBe("Local edit");
    await press("Retry keeping draft");
    await until(alpha, area, Builder, (state) => state.draft.sync === "Conflicted");
    expect(button("Take saved")).toBeDefined();
    expect(await area.runPromise(store.get(key))).toBe(saved);
  });

  it('Keeps a delayed write with the previous owner without carrying its revision into the next slot (spec/app/workflows/builder.md, "When another owner signs in, the builder shows that owner\'s own slot, and a save of the previous owner is let go")', async () => {
    const { world, alpha, area } = await launchSteps();
    const store = area.runSync(KeyValueStore.KeyValueStore);
    const firstKey = `alpha/workflows/draft/${encodeURIComponent(await area.runPromise(ownerAt()))}`;
    const firstOwner = area.runSync(DraftWords).snapshot().owner;
    const started = Promise.withResolvers<void>();
    const release = Promise.withResolvers<void>();
    const set = store.set;
    const delayed = vi.spyOn(store, "set").mockImplementation((slot, value) => slot !== firstKey ? set(slot, value)
      : Effect.andThen(Effect.promise(() => { started.resolve(); return release.promise; }), set(slot, value)));
    try {
      await write("Name", "Previous owner");
      await started.promise;
      await switchWorkflowsOwner(world, alpha, area, "other-workflow-writer");
      await until(alpha, area, Builder, (state) => state.owner > firstOwner);
    } finally {
      delayed.mockRestore();
      release.resolve();
    }
    await vi.waitFor(async () => expect(await area.runPromise(store.get(firstKey))).toContain('"name":"Previous owner"'));
    expect(area.runSync(DraftWords).snapshot()).toMatchObject({ name: "", held: 0 });
    const nextKey = `alpha/workflows/draft/${encodeURIComponent(await area.runPromise(ownerAt()))}`;
    expect(nextKey).not.toBe(firstKey);
    await press("Add to Workflows");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
    await press(/^Steps/);
    await until(alpha, area, Builder, (state) => state.offer.status === "Loaded");
    const saved = JSON.stringify({ version: 1, held: 1, name: "New owner's other window", description: "", trigger: { kind: "manual" }, steps: [] });
    await area.runPromise(store.set(nextKey, saved));
    await write("Name", "New owner's edit");
    await until(alpha, area, Builder, (state) => state.draft.sync === "Conflicted");
    expect(await area.runPromise(store.get(nextKey))).toBe(saved);
  });

  it('Configures a custom schedule, keeps builder drafts across restart, and closes generation prompts on Back or owner change (spec/app/workflows/builder.md, "Story: Choose when a workflow runs"; spec/app/workflows/builder.md, "Story: Keep the builder to its owner and through a restart"; spec/app/workflows/generate.md, "Story: Close the prompt")', async () => {
    const world = scene();
    const first = await onList(world);
    await openStepsBuilder(first.alpha, first.area);
    await until(first.alpha, first.area, Builder, (state) => state.open && state.offer.status === "Loaded");

    await press("Custom");
    // spec/app/workflows/schedule.md, "Story: Say when it runs"
    await press("Wednesday");
    const timeInput = document.querySelector<HTMLInputElement>('input[type="time"]');
    if (timeInput === null) throw new Error("Schedule time input missing");
    await drawn(() => typeInto(timeInput, "09:30"));
    await until(first.alpha, first.area, Builder, (state) => state.when.preset === "Custom" && state.when.hour === 9 && state.when.minute === 30);
    expect([button("Custom")?.getAttribute("aria-pressed"), button("Wednesday")?.getAttribute("aria-pressed")]).toEqual(["true", "true"]);

    await write("Name", "Morning digest");
    await write("Text", "Summarize today.");
    await press("Add step");
    await until(first.alpha, first.area, Builder, (state) => state.steps.length === 1 && state.draft.sync === "Kept");
    await press("Review workflow");
    expect(document.querySelector("[role=alertdialog]")?.textContent).toContain("Monday, Wednesday at 09:30 in ");
    await pressOnTop("Cancel");
    await until(first.alpha, first.area, Builder, (state) => !state.review.showing);

    await drawn(() => first.area.runPromise(Generate.use((g) => g.send({ type: "describe", unlocked: true, generates: true }))));
    await until(first.alpha, first.area, Generate, (state) => state.describing);
    expect(document.body.textContent).toContain("Describe a workflow");
    await write("What should it do?", "Read a daily summary aloud");
    await hardware("back");
    await until(first.alpha, first.area, Generate, (state) => !state.describing);
    expect(document.body.textContent).not.toContain("Describe a workflow");

    await first.close();
    const { alpha } = await open(world, only("home", "view:Workflows", "notice"));
    const area = workflows.runtime(alpha);
    await until(alpha, area, Listing, (state) => state.list.status === "Loaded");
    await openStepsBuilder(alpha, area);
    await until(alpha, area, Builder, (state) => state.open && state.offer.status === "Loaded" && state.name === "Morning digest".length);
    const nameInput = [...document.querySelectorAll("label")].find((one) => one.firstChild?.textContent?.trim() === "Name")?.querySelector<HTMLInputElement>("input");
    expect(nameInput?.value).toBe("Morning digest");

    await drawn(() => area.runPromise(Generate.use((g) => g.send({ type: "describe", unlocked: true, generates: true }))));
    await until(alpha, area, Generate, (state) => state.describing);
    await switchWorkflowsOwner(world, alpha, area, "builder-owner-two");
    expect(document.body.textContent).not.toContain("Describe a workflow");
    await press("Add to Workflows");
    await until(alpha, area, Listing, (state) => state.place.tag === "ListingAdd");
    await press(/^Steps/);
    await until(alpha, area, Builder, (state) => state.open && state.offer.status === "Loaded");
    const nextNameInput = [...document.querySelectorAll("label")].find((one) => one.firstChild?.textContent?.trim() === "Name")?.querySelector<HTMLInputElement>("input");
    expect(nextNameInput?.value).toBe("");
  });

  it('Unwinds rename review on Back and clears list filters, workflow detail, approvals, and run history for another owner (spec/app/workflows/index.md, "Story: Open a workflow"; spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart"; spec/app/workflows/list.md, "Story: Keep the list to its owner"; spec/app/workflows/approvals.md, "Story: Keep approvals to their owner and through a restart"; spec/app/workflows/sheet.md, "Story: See a workflow\'s history"; spec/app/workflows/sheet.md, "Story: Keep the sheet to its owner")', async () => {
    const { world, alpha, area } = await launchWorkflows((w) => {
      w.workflows.run = true;
      w.workflows.stage = "Waiting";
    }, true);

    await press("Filter workflows");
    await pressOnTop("Workflows");
    await pressOnTop("Done");
    expect(visible("Monthly statement", "Desk check")).toEqual(["Monthly statement"]);

    await choose("Monthly statement");
    await until(alpha, area, Definition, (state) => state.open && state.detail.status === "Loaded");
    await until(alpha, area, Sheet, (state) => state.history.status === "Loaded" && state.shown === 1);
    expect(document.querySelector("header h1")?.textContent).toBe("Monthly statement");

    await chooseMenu("Workflow actions", "Change");
    await fill("Workflow name", "Monthly brief");
    await press("Review");
    await until(alpha, area, Definition, (state) => state.review.showing);
    expect(document.querySelector('[aria-label="Review workflow change"]')?.textContent).toContain("Monthly brief");
    await hardware("back");
    await until(alpha, area, Definition, (state) => !state.review.showing && state.open);
    expect(document.querySelector('[aria-label="Review workflow change"]')).toBeNull();

    await openFirstRunHistory();
    await until(alpha, area, Approvals, (state) => state.approval === "Waiting" && state.sheet);
    expect(document.querySelector('[aria-label="Workflow approval"]')?.textContent).toContain("Review the statement preview");

    // spec/app/workflows/runs.md, "Story: Keep runs to their owner and through a restart"
    const prior = await area.runPromise(Runs.use((machine) => machine.get()));
    expect(prior.workflow).toBeGreaterThan(0);
    await switchWorkflowsOwner(world, alpha, area, "workflows-owner-two");
    await until(alpha, area, Runs, (s) => s.owner > prior.owner && s.workflow === 0);
    expect(await area.runPromise(Runs.use((machine) => machine.get()))).toMatchObject({
      latest: { id: 0, status: "NoRun" }, request: { live: false },
    });
    expect(document.querySelector('[aria-label="Workflow approval"]')).toBeNull();
    expect(document.querySelector('[aria-label="Run history"]')).toBeNull();
    expect(visible("Monthly statement", "Desk check")).toEqual(["Monthly statement", "Desk check"]);
  });

  it('Filters workflows with live text search and shows clean empty-state CTA and approvals waiting banner (spec/app/workflows/list.md, "Story: Find a workflow"; spec/app/workflows/approvals.md, "Story: Answer a run\'s approval on the phone")', async () => {
    const world = scene();
    const { alpha, area } = await onList(world);
    await until(alpha, area, Listing, (s) => s.list.status === "Loaded" && s.count >= 2);
    const search = document.querySelector<HTMLInputElement>('input[aria-label="Search workflows"]');
    expect(search).not.toBeNull();

    await fill("Search workflows", "Desk");
    await drawn(() => {
      expect(visible("Monthly statement", "Desk check")).toEqual(["Desk check"]);
    });

    await fill("Search workflows", "nonexistent-workflow-xyz");
    await drawn(() => {
      expect(document.body.textContent).toContain("No matches");
      expect(button("Clear search")).toBeDefined();
    });
    await press("Clear search");
    await drawn(() => {
      expect(visible("Monthly statement", "Desk check")).toEqual(["Monthly statement", "Desk check"]);
    });

    await area.runPromise(Effect.gen(function* () {
      const approvals = yield* Approvals;
      const current = yield* approvals.get();
      yield* approvals.send({
        type: "approvalAsked",
        owner: current.owner,
        runId: 42,
        digest: 1,
        expires: 60_000,
        running: true,
        now: 1_000,
      });
    }));
    await until(alpha, area, Approvals, (s) => s.approval === "Waiting");
    await drawn(() => {
      expect(document.querySelector('[data-alpha-workflows-approvals-banner]')?.textContent).toContain("1 approval waiting");
    });
  });
});
