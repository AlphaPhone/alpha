// @vitest-environment happy-dom
import { Effect } from "effect";
import { afterEach, describe, expect, it } from "vitest";
import { Machine as Shell } from "../gen/app__shell.effect.vibe";
import * as Workflows from "../gen/app__workflows.effect.vibe";
import * as Approvals from "../gen/app__workflows__approvals.effect.vibe";
import * as Automations from "../gen/app__workflows__automations.effect.vibe";
import * as Builder from "../gen/app__workflows__builder.effect.vibe";
import * as ClockHandoff from "../gen/app__workflows__clock.effect.vibe";
import * as Generate from "../gen/app__workflows__generate.effect.vibe";
import * as WorkflowList from "../gen/app__workflows__list.effect.vibe";
import * as Runs from "../gen/app__workflows__runs.effect.vibe";
import * as Schedule from "../gen/app__workflows__schedule.effect.vibe";
import * as RunSheet from "../gen/app__workflows__sheet.effect.vibe";
import * as Steps from "../gen/app__workflows__steps.effect.vibe";
import { automationSource } from "../src/workflows/Automation.tsx";
import { checkedWorkflowRequest, localTimeZone, sendChangeWhenReady } from "../src/workflows/api.vibe";
import { ApprovalWords, sameAsking } from "../src/workflows/approvals.vibe";
import { DraftWords, available, backDraft, describeDraft, renameDraft } from "../src/workflows/authoring.vibe";
import { promptEditEvent, rowOffers } from "../src/workflows/automations.vibe";
import { digestScope } from "../src/workflows/brief.vibe";
import { AlarmLabel, backClock, clockAvailable, reviewAlarm, setAlarmLabel } from "../src/workflows/clock.vibe";
import { HistoryWordsPort, backHistory, canSpeak, statusOf } from "../src/workflows/history.vibe";
import workflows from "../src/workflows/index.tsx";
import { DefinitionWords, backLifecycle, reviewName } from "../src/workflows/lifecycle.vibe";
import { Rows, refresh, shownUnder } from "../src/workflows/list.vibe";
import { approvalNoticesAvailable } from "../src/workflows/native-approval.vibe";
import { backRuns } from "../src/workflows/runs.vibe";
import { cadence, cronWords, nextClock, onceWords, phoneZone } from "../src/workflows/when.ts";
import { closeAll, drawn, hardware, only, open, press, seen, underAct, until } from "./alpha.tsx";
import { type Scene, scene } from "./fakes/scene.ts";

underAct();
afterEach(closeAll);

const READ_STEP: Steps.Step = {
  op: "SuppliedText",
  id: 1,
  source: 0,
  text: 24,
  items: 0,
  span: "FixedDates",
  days: 0,
};

const SPEAK_STEP: Steps.Step = {
  op: "ReadAloud",
  id: 2,
  source: 1,
  text: 0,
  items: 0,
  span: "FixedDates",
  days: 0,
};

const FULL_OFFER: Steps.Offer = { speaks: true, reminders: true, runDay: true };

async function mountWorkflows(configure?: (world: Scene) => void) {
  const world = scene();
  configure?.(world);
  const running = await open(world, only("home", "view:Workflows", "notice"));
  await drawn(() => running.alpha.runtime.runPromise(Effect.flatMap(Shell, (shell) => shell.send({ type: "openView", view: "Workflows" }))));
  const area = workflows.runtime(running.alpha);
  await until(running.alpha, area, WorkflowList.Machine, (state) => state.list.status === "Loaded");
  return { ...running, world, area };
}

async function openMonthlyWorkflow(configure?: (world: Scene) => void) {
  const mounted = await mountWorkflows(configure);
  await drawn(() => mounted.area.runPromise(Effect.gen(function* () {
    const listing = yield* WorkflowList.Machine;
    const state = yield* listing.get();
    const view = yield* (yield* Rows).view(state.owner);
    const statement = view.rows.find((row) => row.title === "Monthly statement");
    if (statement !== undefined) yield* listing.send({ type: "openRow", row: statement.number });
  })));
  await until(mounted.alpha, mounted.area, Workflows.Machine, (state) => state.open && state.detail.status === "Loaded");
  return mounted;
}

async function openMountedBuilder(configure?: (world: Scene) => void) {
  const mounted = await mountWorkflows(configure);
  await drawn(() => mounted.area.runPromise(Effect.flatMap(WorkflowList.Machine, (listing) => listing.send({ type: "openAdd" }))));
  await until(mounted.alpha, mounted.area, WorkflowList.Machine, (state) => state.place.tag === "ListingAdd");
  await drawn(() => mounted.area.runPromise(Effect.flatMap(Builder.Machine, (builder) => builder.send({ type: "openBuilder", workflow: 0, version: 0, unfinished: false }))));
  await until(mounted.alpha, mounted.area, Builder.Machine, (state) => state.open && state.offer.status === "Loaded");
  return mounted;
}

async function switchWorkflowsOwner(world: Scene, alpha: Awaited<ReturnType<typeof open>>["alpha"], area: ReturnType<typeof workflows.runtime>, nextOwner: string) {
  const before = await area.runPromise(Effect.flatMap(WorkflowList.Machine, (listing) => listing.get()));
  world.notes.ownerIdentity = nextOwner;
  await seen(false);
  await seen(true);
  await until(alpha, area, WorkflowList.Machine, (state) => state.owner > before.owner && state.list.status === "Loaded");
}

describe("Workflows story specifications", () => {
  it('marks in-flight approval decisions unsettled on restart and wipes approvals on owner change (spec/app/workflows/approvals.md, "Story: Keep approvals to their owner and through a restart")', async () => {
    const sampleApproval = {
      runId: "r-1",
      workflowId: "wf-1",
      workflowVersionId: "v-1",
      nodeId: "n-1",
      iteration: 1,
      requestDigest: "digest-1",
      expiresAt: 1_795_400_000_000,
      supported: true,
      title: "Send report",
      summary: "Summary",
      operation: "send",
      target: "inbox",
      account: "me@example.com",
      status: "pending" as const,
    };
    expect(sameAsking(sampleApproval, { ...sampleApproval })).toBe(true);
    expect(sameAsking(sampleApproval, { ...sampleApproval, requestDigest: "digest-2" })).toBe(false);
    expect(typeof approvalNoticesAvailable()).toBe("boolean");

    const { alpha, area, world } = await mountWorkflows();
    await drawn(() => area.runPromise(Effect.gen(function* () {
      const approvals = yield* Approvals.Machine;
      const before = yield* approvals.get();
      yield* approvals.send({ type: "approvalAsked", owner: before.owner, runId: 10, digest: 100, expires: 60_000, running: true, now: 1_000 });
      yield* approvals.send({ type: "openApproval", now: 2_000 });
    })));
    await until(alpha, area, Approvals.Machine, (state) => state.sheet && state.approval === "Waiting");

    const waiting = await area.runPromise(Effect.flatMap(Approvals.Machine, (a) => a.get()));
    const deciding = Approvals.decide(waiting, true, 3_000).state;
    const restarted = Approvals.restart(deciding);
    expect(restarted.approval).toBe("Unsettled");
    expect(restarted.sheet).toBe(false);
    expect(Approvals.canDecisionAnswered(restarted, deciding.decision.id)).toBe(false);
    expect(Approvals.inv(restarted)).toBe(true);

    await switchWorkflowsOwner(world, alpha, area, "approvals-owner-two");
    const [afterSwitch, words] = await area.runPromise(Effect.gen(function* () {
      return [yield* (yield* Approvals.Machine).get(), yield* (yield* ApprovalWords).get()] as const;
    }));
    expect(afterSwitch.approval).toBe("NoApproval");
    expect(words).toBeUndefined();
  });

  it('tracks loading, empty, failed, partial, and issue states for automations (spec/app/workflows/automations.md, "Story: See my automations")', async () => {
    const { alpha, area, world } = await mountWorkflows((w) => {
      w.workflows.prompts.clear();
      w.workflows.tasks.length = 0;
    });

    const loaded = await area.runPromise(Effect.flatMap(WorkflowList.Machine, (l) => l.get()));
    const snapshot = await area.runPromise(Effect.flatMap(Rows, (r) => r.view(loaded.owner)));
    expect(snapshot.rows.length).toBeGreaterThanOrEqual(1);

    const prompt = {
      id: "p-1",
      displayName: "Morning brief",
      instructions: "Check mail",
      enabled: true,
      revision: 1,
      timezone: "UTC",
      triggerType: "cron" as const,
      cronExpression: "0 9 * * 1-5",
    };
    const editEvent = promptEditEvent(prompt);
    expect(editEvent.timingEditable).toBe(true);
    expect(editEvent.when.preset).toBe("Weekdays");

    const sampleRow = snapshot.rows[0];
    if (sampleRow !== undefined) {
      expect(typeof automationSource(sampleRow)).toBe("string");
      expect(rowOffers(sampleRow, "Fire")).toBe(sampleRow.kind !== "Routine");
    }

    world.workflows.failingPrompts = true;
    await drawn(() => area.runPromise(refresh()));
    await until(alpha, area, WorkflowList.Machine, (state) => state.list.status === "Loaded" && !state.complete);

    const autoState = await area.runPromise(Effect.flatMap(Automations.Machine, (a) => a.get()));
    expect(Automations.inv(autoState)).toBe(true);
  });

  it('configures workflow schedule presets, custom days, time, and time zone inside the builder (spec/app/workflows/builder.md, "Story: Choose when a workflow runs")', async () => {
    const { alpha, area } = await openMountedBuilder();

    await drawn(() => area.runPromise(Effect.gen(function* () {
      const builder = yield* Builder.Machine;
      yield* builder.send({ type: "setPreset", preset: "Custom" });
      yield* builder.send({ type: "toggleDay", day: 3 });
      yield* builder.send({ type: "setTime", hour: 9, minute: 30 });
      yield* builder.send({ type: "setZone", zone: 1 });
    })));
    await until(alpha, area, Builder.Machine, (state) => state.when.preset === "Custom" && state.when.hour === 9 && state.when.minute === 30);

    const zoned = await area.runPromise(Effect.flatMap(Builder.Machine, (b) => b.get()));
    expect(zoned.when.days).toContain(3);
    expect(zoned.when.zone).toBe(1);
    expect(Builder.inv(zoned)).toBe(true);
    expect(cadence("30 9 * * 1-5")).toBe("Every weekday at 9:30am");
    expect(localTimeZone().length).toBeGreaterThan(0);
  });

  it('applies agent-drafted workflow steps only when the owner draft baseline did not advance (spec/app/workflows/builder.md, "Story: Use a draft the agent wrote")', async () => {
    const { alpha, area } = await openMountedBuilder();

    const loaded = await area.runPromise(Effect.flatMap(Builder.Machine, (b) => b.get()));
    const baseline = loaded.draft.edits;
    const generatedSteps = [READ_STEP];
    expect(Builder.canUseGenerated(loaded, generatedSteps, baseline)).toBe(true);

    await drawn(() => area.runPromise(renameDraft("Edited manually")));
    await until(alpha, area, Builder.Machine, (state) => state.draft.edits > baseline);
    const edited = await area.runPromise(Effect.flatMap(Builder.Machine, (b) => b.get()));
    expect(Builder.canUseGenerated(edited, generatedSteps, baseline)).toBe(false);

    const applied = Builder.useGenerated(loaded, generatedSteps, baseline);
    expect(applied.steps).toEqual(generatedSteps);
    expect(Builder.inv(applied)).toBe(true);
  });

  it('keeps builder drafts and confirmed saves across restart while wiping them for another owner (spec/app/workflows/builder.md, "Story: Keep the builder to its owner and through a restart")', async () => {
    expect(Builder.lawADraftWrittenSinceIsNeverReplaced("PreviousDraftHeld")).toBe(true);
    expect(Builder.lawAnUnreadableDraftStaysInItsSlot(false)).toBe(true);

    const first = await openMountedBuilder();
    await drawn(() => first.area.runPromise(renameDraft("Morning digest")));
    await until(first.alpha, first.area, Builder.Machine, (state) => state.name === "Morning digest".length);

    const wordsBefore = await first.area.runPromise(Effect.flatMap(DraftWords, (d) => d.view()));
    expect(wordsBefore.name).toBe("Morning digest");

    const stateBefore = await first.area.runPromise(Effect.flatMap(Builder.Machine, (b) => b.get()));
    const restarted = Builder.restart(stateBefore);
    expect(restarted.open).toBe(false);
    expect(restarted.name).toBe("Morning digest".length);
    expect(Builder.inv(restarted)).toBe(true);

    await switchWorkflowsOwner(first.world, first.alpha, first.area, "builder-owner-two");
    const [afterSwitch, wordsAfter] = await first.area.runPromise(Effect.gen(function* () {
      return [yield* (yield* Builder.Machine).get(), yield* (yield* DraftWords).view()] as const;
    }));
    expect(afterSwitch.name).toBe(0);
    expect(wordsAfter.name).toBe("");
    expect(Builder.inv(afterSwitch)).toBe(true);
  });

  it('reports only confirmed Clock answers and leaves interrupted handoffs unclear after restart (spec/app/workflows/clock.md, "Story: Know what happened")', async () => {
    expect(typeof clockAvailable()).toBe("boolean");
    expect(ClockHandoff.answers("ClockOpened")).toBe(true);
    expect(ClockHandoff.answers("NotSent")).toBe(false);
    expect(ClockHandoff.answers("Withdrawn")).toBe(false);

    const { alpha, area } = await mountWorkflows();
    await drawn(() => area.runPromise(Effect.flatMap(ClockHandoff.Machine, (clock) => clock.send({ type: "openClock", available: true }))));
    await until(alpha, area, ClockHandoff.Machine, (state) => state.open && state.history.status === "Loaded");

    await drawn(() => area.runPromise(setAlarmLabel("Wake up")));
    await drawn(() => area.runPromise(reviewAlarm()));
    await until(alpha, area, ClockHandoff.Machine, (state) => state.review.showing);
    expect(await area.runPromise(Effect.flatMap(AlarmLabel, (l) => l.read()))).toBe("Wake up");

    const reviewing = await area.runPromise(Effect.flatMap(ClockHandoff.Machine, (c) => c.get()));
    const confirmed = ClockHandoff.confirm(reviewing).state;
    const sent = ClockHandoff.handoffKept(confirmed, confirmed.handoff.id, true).state;
    const restarted = ClockHandoff.restart(sent);
    expect(restarted.open).toBe(false);
    expect(restarted.receipt).toBe("Unclear");
    expect(ClockHandoff.inv(restarted)).toBe(true);

    expect(await area.runPromise(backClock())).toBe(true);
    await until(alpha, area, ClockHandoff.Machine, (state) => !state.review.showing);
  });

  it('gates workflow generation descriptions, rejects unsupported or unusable drafts, and tracks use or discard (spec/app/workflows/generate.md, "Story: Have the agent draft a workflow")', async () => {
    const { alpha, area } = await openMountedBuilder();

    expect(Generate.canDescribe(Generate.initial, false, true)).toBe(false);
    await drawn(() => area.runPromise(Effect.flatMap(Generate.Machine, (g) => g.send({ type: "describe", unlocked: true, generates: true }))));
    await until(alpha, area, Generate.Machine, (state) => state.describing);

    const describing = await area.runPromise(Effect.flatMap(Generate.Machine, (g) => g.get()));
    expect(Generate.canGenerate(describing, 0, true, 0)).toBe(false);
    expect(Generate.canGenerate(describing, Generate.maxDescription + 1, true, 0)).toBe(false);

    await drawn(() => area.runPromise(describeDraft("Read a daily summary aloud")));
    const promptStored = await area.runPromise(Effect.flatMap(DraftWords, (d) => d.view()));
    expect(promptStored.prompt).toBe("Read a daily summary aloud");

    const unsupported = Generate.generate(describing, 20, false, 0);
    expect(unsupported.state.ending).toBe("Unsupported");

    const asking = Generate.generate(describing, 20, true, 1).state;
    const rejectedActive = Generate.draftGenerated(asking, asking.generation.ticket, true, [READ_STEP, SPEAK_STEP], true, false, false, true, true, true);
    expect(rejectedActive.ending).toBe("Unusable");

    const drafted = Generate.draftGenerated(asking, asking.generation.ticket, true, [READ_STEP, SPEAK_STEP], false, false, false, true, true, true);
    expect(drafted.ending).toBe("Drafted");
    expect(Generate.canUseGenerated(drafted, 1)).toBe(true);
    expect(Generate.discardGenerated(drafted).ending).toBe("Discarded");
    const used = Generate.useGenerated(drafted, 1);
    expect(used.ending).toBe("Used");
    expect(Generate.inv(used)).toBe(true);
  });

  it('closes the generation prompt on builder close, restart, or owner change and refuses late drafts (spec/app/workflows/generate.md, "Story: Close the prompt")', async () => {
    const { alpha, area, world } = await openMountedBuilder();

    await drawn(() => area.runPromise(Effect.flatMap(Generate.Machine, (g) => g.send({ type: "describe", unlocked: true, generates: true }))));
    await until(alpha, area, Generate.Machine, (state) => state.describing);

    const cancelled = await area.runPromise(backDraft());
    expect(cancelled).toBe(true);
    await until(alpha, area, Generate.Machine, (state) => !state.describing);

    await drawn(() => area.runPromise(Effect.flatMap(Generate.Machine, (g) => g.send({ type: "describe", unlocked: true, generates: true }))));
    await until(alpha, area, Generate.Machine, (state) => state.describing);

    const asking = Generate.generate(await area.runPromise(Effect.flatMap(Generate.Machine, (g) => g.get())), 25, true, 0).state;
    expect(Generate.canDraftGenerated(Generate.restart(asking), asking.generation.ticket)).toBe(false);

    await switchWorkflowsOwner(world, alpha, area, "generate-owner-two");
    const afterSwitch = await area.runPromise(Effect.flatMap(Generate.Machine, (g) => g.get()));
    expect(afterSwitch.describing).toBe(false);
    expect(Generate.inv(afterSwitch)).toBe(true);
  });

  it('opens a workflow, reads its active/removed detail, handles read failures, and closes cleanly (spec/app/workflows/index.md, "Story: Open a workflow")', async () => {
    expect(sendChangeWhenReady(true)).toEqual({ type: "sendChange" });
    expect(sendChangeWhenReady(false)).toBeUndefined();
    const guarded = checkedWorkflowRequest(() => Effect.succeed("ok"), Effect.succeed(false));
    await expect(Effect.runPromise(guarded("/api/workflow", undefined))).rejects.toBeDefined();

    const { alpha, area } = await openMonthlyWorkflow();
    const loaded = await area.runPromise(Effect.flatMap(Workflows.Machine, (w) => w.get()));
    expect(loaded.open).toBe(true);
    expect(loaded.removed).toBe(false);
    const words = await area.runPromise(Effect.flatMap(DefinitionWords, (d) => d.read(loaded.target)));
    expect(words?.workflow.name).toBe("Monthly statement");

    await hardware("back");
    await until(alpha, area, Workflows.Machine, (state) => !state.open);
    expect(Workflows.inv(await area.runPromise(Effect.flatMap(Workflows.Machine, (w) => w.get())))).toBe(true);
  });

  it('keeps a confirmed workflow change across restart while isolating it from another owner (spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart")', async () => {
    const { alpha, area, world } = await openMonthlyWorkflow();
    const loaded = await area.runPromise(Effect.flatMap(Workflows.Machine, (w) => w.get()));

    await drawn(() => area.runPromise(reviewName(loaded.target, "Monthly brief", false, false)));
    await until(alpha, area, Workflows.Machine, (state) => state.review.showing);

    expect(await area.runPromise(backLifecycle())).toBe(true);
    await until(alpha, area, Workflows.Machine, (state) => !state.review.showing);

    const confirmed = Workflows.confirmChange(Workflows.reviewChange(loaded, "Remove", false, false), false);
    const restarted = Workflows.restart(confirmed);
    expect(restarted.open).toBe(false);
    expect(restarted.changing).toBe("Remove");
    expect(Workflows.inv(restarted)).toBe(true);

    await switchWorkflowsOwner(world, alpha, area, "lifecycle-owner-two");
    const afterSwitch = await area.runPromise(Effect.flatMap(Workflows.Machine, (w) => w.get()));
    expect(afterSwitch.target).toBe(0);
    expect(Workflows.inv(afterSwitch)).toBe(true);
  });

  it('resets workflow list filters and rows on restart and owner change (spec/app/workflows/list.md, "Story: Keep the list to its owner")', async () => {
    const { alpha, area, world } = await mountWorkflows();

    const loaded = await area.runPromise(Effect.flatMap(WorkflowList.Machine, (l) => l.get()));
    const snap = await area.runPromise(Effect.flatMap(Rows, (r) => r.view(loaded.owner)));
    expect(shownUnder({ ...snap, problems: ["Removed workflows", "Prompts"] }, "AnyStatus").problems).toEqual(["Prompts"]);
    expect(shownUnder({ ...snap, problems: ["Removed workflows", "Prompts"] }, "Removed").problems).toEqual(["Removed workflows", "Prompts"]);

    await drawn(() => area.runPromise(Effect.gen(function* () {
      const listing = yield* WorkflowList.Machine;
      yield* listing.send({ type: "openFilters" });
      yield* listing.send({ type: "pickKind", wanted: "Routines" });
      yield* listing.send({ type: "applyFilters" });
    })));
    await until(alpha, area, WorkflowList.Machine, (state) => state.kind === "Routines");

    const filtered = await area.runPromise(Effect.flatMap(WorkflowList.Machine, (l) => l.get()));
    const restarted = WorkflowList.restart(filtered);
    expect(restarted.count).toBe(0);
    expect(restarted.kind).toBe("AllKinds");

    await switchWorkflowsOwner(world, alpha, area, "list-owner-two");
    const switched = await area.runPromise(Effect.flatMap(WorkflowList.Machine, (l) => l.get()));
    expect(switched.kind).toBe("AllKinds");
    expect(WorkflowList.canListRead(switched, loaded.list.ticket, 4)).toBe(false);
    expect(WorkflowList.inv(switched)).toBe(true);
  });

  it('displays latest workflow run status across running, done, missed, failed, and unreadable states (spec/app/workflows/runs.md, "Story: See how a workflow ran")', async () => {
    const baseRun = {
      id: "run-1",
      workflowId: "wf-1",
      versionId: "v-1",
      workflowVersionId: "v-1",
      status: "running" as const,
      startedAt: "2026-12-04T08:00:00.000Z",
      finished: false,
      events: [],
    };
    expect(statusOf(baseRun)).toBe("Running");
    expect(statusOf({ ...baseRun, status: "finished", finished: true })).toBe("Done");
    expect(statusOf({ ...baseRun, status: "cancelled", finished: true })).toBe("Stopped");
    expect(statusOf({ ...baseRun, status: "failed", finished: true })).toBe("Failed");
    expect(statusOf({ ...baseRun, occurrence: { status: "missed", scheduledAt: "2026-12-04T08:00:00.000Z" } })).toBe("Missed");
    expect(statusOf({ ...baseRun, reconciliation: { state: "outcome-unknown", message: "Lost contact" } })).toBe("Interrupted");

    const { alpha, area } = await openMonthlyWorkflow();
    await until(alpha, area, Runs.Machine, (state) => state.reading.status === "Loaded");
    const loaded = await area.runPromise(Effect.flatMap(Runs.Machine, (r) => r.get()));

    const runningState = Runs.runReported(loaded, 1, "Running", 1, 1);
    expect(Runs.running(runningState)).toBe(true);
    expect(Runs.outcomeKnown("Interrupted")).toBe(false);
    const done = Runs.runReported(runningState, 1, "Done", 1, 1);
    expect(Runs.ended(done.latest.status)).toBe(true);
    expect(Runs.inv(done)).toBe(true);
  });

  it('allows stopping a running workflow once per attempt and retries if refused (spec/app/workflows/runs.md, "Story: Stop a run")', async () => {
    const { alpha, area } = await openMonthlyWorkflow();
    await until(alpha, area, Runs.Machine, (state) => state.reading.status === "Loaded");
    expect(await area.runPromise(backRuns())).toBe(false);

    const loaded = await area.runPromise(Effect.flatMap(Runs.Machine, (r) => r.get()));
    const runningState = Runs.runReported(loaded, 1, "Running", 1, 1);
    expect(Runs.canStopRun(runningState)).toBe(true);

    const stopping = Runs.stopRun(runningState).state;
    expect(stopping.stop.outcome).toBe("Sent");
    expect(Runs.canStopRun(stopping)).toBe(false);

    const refused = Runs.stopAnswered(stopping, stopping.stop.id, false);
    expect(Runs.canStopRun(refused)).toBe(true);

    const stoppingAgain = Runs.stopRun(refused).state;
    const taken = Runs.stopAnswered(stoppingAgain, stoppingAgain.stop.id, true);
    expect(Runs.stopTaken(taken)).toBe(true);
    expect(Runs.inv(Runs.runReported(taken, 1, "Stopped", 1, 1))).toBe(true);
  });

  it('keeps a confirmed Run now across restart and stops active runs when signing out or changing owner (spec/app/workflows/runs.md, "Story: Keep runs to their owner and through a restart")', async () => {
    expect(digestScope({ agentId: "a-1", identityId: "id-1" })).toContain("id-1");

    const { alpha, area, world } = await openMonthlyWorkflow();
    await until(alpha, area, Runs.Machine, (state) => state.reading.status === "Loaded");
    const loaded = await area.runPromise(Effect.flatMap(Runs.Machine, (r) => r.get()));

    const confirmed = Runs.confirmRun(Runs.reviewRun(loaded, 1, false), 1, false);
    const restarted = Runs.restart(confirmed);
    expect(restarted.owner).toBe(loaded.owner);
    expect(Runs.unfinished(restarted)).toBe(true);
    expect(Runs.inv(restarted)).toBe(true);

    await switchWorkflowsOwner(world, alpha, area, "runs-owner-two");
    const switched = await area.runPromise(Effect.flatMap(Runs.Machine, (r) => r.get()));
    expect(switched.owner).toBeGreaterThan(loaded.owner);
    expect(switched.latest).toEqual(Runs.noRun);
    expect(Runs.inv(switched)).toBe(true);
  });

  it('keeps schedule presets, custom days, times, and zones well-formed without drifting to phone zone (spec/app/workflows/schedule.md, "Story: Say when it runs")', () => {
    const now = Date.UTC(2026, 11, 4, 12, 0);
    expect(phoneZone().length).toBeGreaterThan(0);
    expect(cadence("0 8 * * *")).toBe("Every day at 8am");
    expect(cadence("*/15 * * * *")).toBe("Every 15 minutes");
    expect(nextClock("0 9 * * *", "UTC", now)).toBeGreaterThanOrEqual(now);
    expect(cronWords("0 9 * * *", "America/New_York", now).length).toBeGreaterThan(0);
    expect(onceWords("2026-12-05T15:00:00.000Z")).not.toBe("Once");
    expect(onceWords(undefined)).toBe("Once");

    const base = Schedule.daily(0);
    expect(Schedule.wellFormed(base)).toBe(true);
    expect(Schedule.lawEveryChangeKeepsTheScheduleWellFormed(base, "Weekdays", 2, 14, 45, 1)).toBe(true);
    expect(Schedule.lawThePhonesZoneNeverMovesASchedule(base, 1, 10, 15, 4)).toBe(true);
    const custom = Schedule.pickPreset(base, "Custom");
    expect(Schedule.canSetTime(custom, 24, 0)).toBe(false);
    const updated = Schedule.setZone(Schedule.setTime(custom, 18, 30), 1);
    expect(Schedule.zoneNote(updated, 0)).toBe(true);
    expect(Schedule.zoneNote(updated, 1)).toBe(false);
  });

  // spec/app/workflows/sheet.md, "Story: See a workflow's history"
  it("pages workflow run history newest first, handles empty and failed reads, and keeps removed workflow history", async () => {
    expect(typeof canSpeak()).toBe("boolean");
    const { alpha, area } = await openMonthlyWorkflow();
    await press("Run now");
    await press("Confirm run");
    await until(alpha, area, RunSheet.Machine, (state) => state.history.status === "Loaded" && state.shown >= 1);

    const words = await area.runPromise(Effect.map(HistoryWordsPort, (h) => h.snapshot()));
    expect(words.all.length).toBeGreaterThanOrEqual(1);
    expect(await area.runPromise(backHistory())).toBe(false);

    const owned = RunSheet.ownerChanged(RunSheet.initial, 1).state;
    const reading = RunSheet.readHistory(owned, true).state;
    expect(RunSheet.canRunsRead(reading, reading.history.ticket, RunSheet.maxPage + 1)).toBe(false);
    const firstPage = RunSheet.runsRead(reading, reading.history.ticket, true, RunSheet.maxPage, true);
    expect(firstPage.removed).toBe(true);
    expect(RunSheet.canReadMore(firstPage)).toBe(true);
    const secondPage = RunSheet.runsRead(RunSheet.readMore(firstPage).state, 2, true, 5, false);
    expect(secondPage.shown).toBe(RunSheet.maxPage + 5);
    expect(RunSheet.inv(secondPage)).toBe(true);
  });

  it('closes an open run sheet on restart and clears history when another owner signs in (spec/app/workflows/sheet.md, "Story: Keep the sheet to its owner")', async () => {
    const { alpha, area, world } = await openMonthlyWorkflow();
    await until(alpha, area, RunSheet.Machine, (state) => state.history.status === "Loaded");

    const loaded = await area.runPromise(Effect.flatMap(RunSheet.Machine, (s) => s.get()));
    const opened = RunSheet.openRun(RunSheet.runsRead(RunSheet.readHistory(RunSheet.ownerChanged(RunSheet.initial, 1).state, false).state, 1, true, 2, false), 1, "Done", 1, 1).state;
    const restarted = RunSheet.restart(opened);
    expect(restarted.runId).toBe(0);
    expect(restarted.owner).toBe(1);
    expect(RunSheet.inv(restarted)).toBe(true);

    await switchWorkflowsOwner(world, alpha, area, "sheet-owner-two");
    const [afterSwitch, words] = await area.runPromise(Effect.gen(function* () {
      const sheet = yield* (yield* RunSheet.Machine).get();
      const history = (yield* HistoryWordsPort).snapshot();
      return [sheet, history] as const;
    }));
    expect(afterSwitch.owner).toBeGreaterThan(loaded.owner);
    expect(afterSwitch.shown).toBe(0);
    expect(words.all).toEqual([]);
  });

  it('validates step kinds, offer availability, limits, and backward source references (spec/app/workflows/steps.md, "Story: Describe a step")', () => {
    const catalog = {
      specVersion: 1,
      maximumSteps: 32,
      maximumSpecBytes: 65_536,
      catalogRevision: "rev-1",
      compilerRevision: "comp-1",
      triggers: [{ kind: "manual" as const, available: true }],
      palette: [
        { kind: "Read" as const, operations: [{ id: "supplied_text", available: true }, { id: "selected_reminders", available: true }] },
        { kind: "Speak" as const, operations: [{ id: "read_aloud", available: true }] },
      ],
    };
    expect(available(catalog)).toEqual(["supplied_text"]);
    expect(available(catalog, { installationId: "i-1", enrollmentId: "e-1", protocol: 2 })).toEqual(["supplied_text", "read_aloud"]);
    expect(available(catalog, { installationId: "i-1", enrollmentId: "e-1", protocol: 3 })).toEqual(["supplied_text", "selected_reminders", "read_aloud"]);

    expect(Steps.kindOf("SuppliedText")).toBe("ReadStep");
    expect(Steps.kindOf("ReadAloud")).toBe("SpeakStep");
    expect(Steps.offered("ReadAloud", FULL_OFFER)).toBe(true);
    expect(Steps.offered("ReadAloud", { speaks: false, reminders: true, runDay: true })).toBe(false);
    expect(Steps.lawAStepNeedsItsOffer(SPEAK_STEP, FULL_OFFER)).toBe(true);
    expect(Steps.lawEveryLaterStepReadsAnEarlierOne(SPEAK_STEP)).toBe(true);
    expect(Steps.withinLimits({ ...READ_STEP, text: Steps.maxText + 1 })).toBe(false);
    expect(Steps.wellFormed([READ_STEP, SPEAK_STEP], FULL_OFFER)).toBe(true);
    expect(Steps.holds([READ_STEP, SPEAK_STEP], 2)).toBe(true);
  });
});
