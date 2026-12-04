import { describe, expect, it } from "vitest";
import * as Workflows from "../gen/app__workflows.ts";
import * as Approvals from "../gen/app__workflows__approvals.ts";
import * as Automations from "../gen/app__workflows__automations.ts";
import * as Builder from "../gen/app__workflows__builder.ts";
import * as ClockHandoff from "../gen/app__workflows__clock.ts";
import * as Generate from "../gen/app__workflows__generate.ts";
import * as WorkflowList from "../gen/app__workflows__list.ts";
import * as Runs from "../gen/app__workflows__runs.ts";
import * as Schedule from "../gen/app__workflows__schedule.ts";
import * as RunSheet from "../gen/app__workflows__sheet.ts";
import * as Steps from "../gen/app__workflows__steps.ts";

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

function openLoadedBuilder() {
  const owned = Builder.ownerChanged(Builder.initial, 1);
  const opened = Builder.openBuilder(owned, 0, 0, false).state;
  return Builder.offerRead(
    opened,
    opened.offer.ticket,
    true,
    true,
    true,
    true,
    true,
    true,
    [READ_STEP],
    5,
    Schedule.daily(0),
  );
}

function openLoadedWorkflow(version: number, name: number, active: boolean, scheduled: boolean) {
  const owned = Workflows.ownerChanged(Workflows.initial, 1);
  const selected = Workflows.selectWorkflow(owned, 1);
  const reading = Workflows.readWorkflow(selected).state;
  return Workflows.workflowRead(reading, reading.detail.ticket, true, version, name, active, false, scheduled);
}

describe("Workflows story specifications", () => {
  it('marks in-flight approval decisions unsettled on restart and wipes approvals on owner change (spec/app/workflows/approvals.md, "Story: Keep approvals to their owner and through a restart")', () => {
    const owned = Approvals.ownerChanged(Approvals.initial, 1).state;
    const asked = Approvals.approvalAsked(owned, 10, 100, 60_000, 1, 1_000, true).state;
    const opened = Approvals.openApproval(asked, 2_000);
    const deciding = Approvals.decide(opened, true, 3_000).state;
    expect(deciding.approval).toBe("Deciding");

    const restarted = Approvals.restart(deciding);
    expect(restarted.approval).toBe("Unsettled");
    expect(restarted.sheet).toBe(false);
    expect(Approvals.canDecisionAnswered(restarted, deciding.decision.id)).toBe(false);
    expect(Approvals.inv(restarted)).toBe(true);

    const switched = Approvals.ownerChanged(deciding, 2);
    expect(switched.state.owner).toBe(2);
    expect(switched.state.approval).toBe("NoApproval");
    expect(Approvals.inv(switched.state)).toBe(true);
  });

  it('tracks loading, empty, failed, partial, and issue states for automations (spec/app/workflows/automations.md, "Story: See my automations")', () => {
    const owned = Automations.ownerChanged(Automations.initial, 1);
    expect(Automations.canReadAutomations(owned)).toBe(true);

    const loading = Automations.readAutomations(owned).state;
    expect(loading.list.status).toBe("Loading");

    const empty = Automations.automationsRead(
      loading,
      loading.list.ticket,
      true,
      true,
      0,
      0,
      false,
      false,
      "Scheduled",
      false,
      "PromptTask",
    ).state;
    expect(empty.count).toBe(0);
    expect(empty.complete).toBe(true);

    const reloading = Automations.readAutomations(empty).state;
    const failed = Automations.automationsRead(
      reloading,
      reloading.list.ticket,
      false,
      false,
      0,
      0,
      false,
      false,
      "Scheduled",
      false,
      "PromptTask",
    ).state;
    expect(failed.list.status).toBe("Failed");

    const retrying = Automations.readAutomations(failed).state;
    const withIssue = Automations.automationsRead(
      retrying,
      retrying.list.ticket,
      true,
      true,
      2,
      1,
      true,
      true,
      "Failed",
      true,
      "WorkflowTask",
    ).state;
    expect(withIssue.issues).toBe(1);
    expect(withIssue.issue).toBe(true);
    expect(Automations.inv(withIssue)).toBe(true);
  });

  it('configures workflow schedule presets, custom days, time, and time zone inside the builder (spec/app/workflows/builder.md, "Story: Choose when a workflow runs")', () => {
    const builder = openLoadedBuilder();
    expect(Builder.canSetPreset(builder, "Custom")).toBe(true);

    const custom = Builder.setPreset(builder, "Custom");
    const withWed = Builder.toggleDay(custom, 3);
    const timed = Builder.setTime(withWed, 9, 30);
    const zoned = Builder.setZone(timed, 1);

    expect(zoned.when.preset).toBe("Custom");
    expect(zoned.when.days).toContain(1);
    expect(zoned.when.days).toContain(3);
    expect(zoned.when.hour).toBe(9);
    expect(zoned.when.minute).toBe(30);
    expect(zoned.when.zone).toBe(1);
    expect(Builder.inv(zoned)).toBe(true);
  });

  it('applies agent-drafted workflow steps only when the owner draft baseline did not advance (spec/app/workflows/builder.md, "Story: Use a draft the agent wrote")', () => {
    const builder = openLoadedBuilder();
    const baseline = builder.draft.edits;
    const generatedSteps = [READ_STEP, SPEAK_STEP];

    expect(Builder.canUseGenerated(builder, generatedSteps, baseline)).toBe(true);
    const renamed = Builder.rename(builder, 12);
    expect(Builder.canUseGenerated(renamed, generatedSteps, baseline)).toBe(false);

    const applied = Builder.useGenerated(builder, generatedSteps, baseline);
    expect(applied.steps).toEqual(generatedSteps);
    expect(Builder.inv(applied)).toBe(true);
  });

  it('keeps builder drafts and confirmed saves across restart while wiping them for another owner (spec/app/workflows/builder.md, "Story: Keep the builder to its owner and through a restart")', () => {
    expect(Builder.lawADraftWrittenSinceIsNeverReplaced("PreviousDraftHeld")).toBe(true);
    expect(Builder.lawAnUnreadableDraftStaysInItsSlot(false)).toBe(true);

    const builder = openLoadedBuilder();
    const edited = Builder.rename(builder, 15);
    const reviewed = Builder.reviewSave(edited, false);
    const saving = Builder.confirmSave(reviewed, false).state;

    const restarted = Builder.restart(saving);
    expect(restarted.open).toBe(false);
    expect(restarted.owner).toBe(1);
    expect(restarted.name).toBe(15);
    expect(Builder.inv(restarted)).toBe(true);

    const switched = Builder.ownerChanged(restarted, 2);
    expect(switched.owner).toBe(2);
    expect(switched.steps).toEqual([]);
    expect(switched.name).toBe(0);
    expect(Builder.inv(switched)).toBe(true);
  });

  it('reports only confirmed Clock answers and leaves interrupted handoffs unclear after restart (spec/app/workflows/clock.md, "Story: Know what happened")', () => {
    expect(ClockHandoff.answers("ClockOpened")).toBe(true);
    expect(ClockHandoff.answers("NotSent")).toBe(false);
    expect(ClockHandoff.answers("Withdrawn")).toBe(false);

    const opened = ClockHandoff.openClock(ClockHandoff.initial, true).state;
    const historyReady = ClockHandoff.historyRead(opened, opened.history.ticket, true, true, "SetAlarm", "NoReceipt");
    const timed = ClockHandoff.setTime(historyReady, 7, 15);
    const prepared = ClockHandoff.prepare(timed);
    const confirmed = ClockHandoff.confirm(prepared).state;
    const sent = ClockHandoff.handoffKept(confirmed, confirmed.handoff.id, true).state;

    const answered = ClockHandoff.clockAnswered(sent, sent.handoff.id, "ClockOpened");
    expect(answered.receipt).toBe("ClockOpened");
    expect(ClockHandoff.inv(answered)).toBe(true);

    const restarted = ClockHandoff.restart(sent);
    expect(restarted.open).toBe(false);
    expect(restarted.receipt).toBe("Unclear");
    expect(ClockHandoff.inv(restarted)).toBe(true);
  });

  it('gates workflow generation descriptions, rejects unsupported or unusable drafts, and tracks use or discard (spec/app/workflows/generate.md, "Story: Have the agent draft a workflow")', () => {
    expect(Generate.canDescribe(Generate.initial, false, true)).toBe(false);
    const describing = Generate.describe(Generate.initial, true, true);
    expect(Generate.canGenerate(describing, 0, true, 0)).toBe(false);
    expect(Generate.canGenerate(describing, Generate.maxDescription + 1, true, 0)).toBe(false);

    const unsupported = Generate.generate(describing, 20, false, 0);
    expect(unsupported.out).toEqual([]);
    expect(unsupported.state.ending).toBe("Unsupported");

    const asking = Generate.generate(describing, 20, true, 1);
    expect(asking.out).toEqual([{ tag: "AskForDraft", ticket: asking.state.generation.ticket, chars: 20 }]);

    const rejectedActive = Generate.draftGenerated(
      asking.state,
      asking.state.generation.ticket,
      true,
      [READ_STEP, SPEAK_STEP],
      true,
      false,
      false,
      true,
      true,
      true,
    );
    expect(rejectedActive.ending).toBe("Unusable");

    const drafted = Generate.draftGenerated(
      asking.state,
      asking.state.generation.ticket,
      true,
      [READ_STEP, SPEAK_STEP],
      false,
      false,
      false,
      true,
      true,
      true,
    );
    expect(drafted.ending).toBe("Drafted");
    expect(Generate.canUseGenerated(drafted, 2)).toBe(false);
    expect(Generate.canUseGenerated(drafted, 1)).toBe(true);

    const discarded = Generate.discardGenerated(drafted);
    expect(discarded.ending).toBe("Discarded");

    const used = Generate.useGenerated(drafted, 1);
    expect(used.ending).toBe("Used");
    expect(used.describing).toBe(false);
    expect(Generate.inv(used)).toBe(true);
  });

  it('closes the generation prompt on builder close, restart, or owner change and refuses late drafts (spec/app/workflows/generate.md, "Story: Close the prompt")', () => {
    const describing = Generate.describe(Generate.initial, true, true);
    const asking = Generate.generate(describing, 25, true, 0).state;
    const ticket = asking.generation.ticket;

    const closed = Generate.closeBuilder(asking);
    expect(closed.describing).toBe(false);
    expect(Generate.canDraftGenerated(closed, ticket)).toBe(false);

    const restarted = Generate.restart(asking);
    expect(restarted.describing).toBe(false);
    expect(Generate.canDraftGenerated(restarted, ticket)).toBe(false);

    const switched = Generate.ownerChanged(asking, 2);
    expect(switched.describing).toBe(false);
    expect(Generate.canDraftGenerated(switched, ticket)).toBe(false);
    expect(Generate.inv(switched)).toBe(true);
  });

  it('opens a workflow, reads its active/removed detail, handles read failures, and closes cleanly (spec/app/workflows/index.md, "Story: Open a workflow")', () => {
    const loaded = openLoadedWorkflow(2, 10, true, true);
    expect(loaded.open).toBe(true);
    expect(loaded.version).toBe(2);
    expect(loaded.active).toBe(true);
    expect(loaded.removed).toBe(false);

    const closed = Workflows.closeWorkflow(loaded);
    expect(closed.open).toBe(false);

    const readingAgain = Workflows.readWorkflow(closed).state;
    const failed = Workflows.workflowRead(readingAgain, readingAgain.detail.ticket, false, 0, 0, false, false, false);
    expect(failed.detail.status).toBe("Failed");
    expect(Workflows.inv(failed)).toBe(true);
  });

  it('keeps a confirmed workflow change across restart while isolating it from another owner (spec/app/workflows/index.md, "Story: Keep a workflow to its owner and through a restart")', () => {
    const loaded = openLoadedWorkflow(1, 8, false, false);
    const reviewed = Workflows.reviewChange(loaded, "Remove", false, false);
    const confirmed = Workflows.confirmChange(reviewed, false);

    const restarted = Workflows.restart(confirmed);
    expect(restarted.open).toBe(false);
    expect(restarted.owner).toBe(1);
    expect(restarted.changing).toBe("Remove");
    expect(Workflows.inv(restarted)).toBe(true);

    const switched = Workflows.ownerChanged(restarted, 2);
    expect(switched.owner).toBe(2);
    expect(switched.target).toBe(0);
    expect(Workflows.inv(switched)).toBe(true);
  });

  it('resets workflow list filters and rows on restart and owner change (spec/app/workflows/list.md, "Story: Keep the list to its owner")', () => {
    const owned = WorkflowList.ownerChanged(WorkflowList.initial, 1);
    const reading = WorkflowList.readList(owned).state;
    const listed = WorkflowList.listRead(reading, reading.list.ticket, true, 4, true);
    const openedFilters = WorkflowList.openFilters(listed);
    const picked = WorkflowList.pickKind(openedFilters, "Routines");
    const applied = WorkflowList.applyFilters(picked);
    expect(applied.count).toBe(4);
    expect(applied.kind).toBe("Routines");

    const restarted = WorkflowList.restart(applied);
    expect(restarted.owner).toBe(1);
    expect(restarted.count).toBe(0);
    expect(restarted.kind).toBe("AllKinds");

    const switched = WorkflowList.ownerChanged(applied, 2);
    expect(switched.owner).toBe(2);
    expect(switched.count).toBe(0);
    expect(WorkflowList.canListRead(switched, reading.list.ticket, 4)).toBe(false);
    expect(WorkflowList.inv(switched)).toBe(true);
  });

  it('displays latest workflow run status across running, done, missed, failed, and unreadable states (spec/app/workflows/runs.md, "Story: See how a workflow ran")', () => {
    const owned = Runs.ownerChanged(Runs.initial, 1).state;
    const selected = Runs.selectRuns(owned, 1);
    const reading = Runs.readLatest(selected).state;

    const failedRead = Runs.latestRead(reading, reading.reading.ticket, false, 0, "NoRun", 0);
    expect(failedRead.reading.status).toBe("Failed");

    const runningState = Runs.runReported(failedRead, 1, "Running", 1, 1);
    expect(Runs.running(runningState)).toBe(true);
    expect(Runs.ended("Running")).toBe(false);
    expect(Runs.outcomeKnown("Interrupted")).toBe(false);

    const completed = Runs.runReported(runningState, 1, "Done", 1, 1);
    expect(completed.latest.status).toBe("Done");
    expect(Runs.ended(completed.latest.status)).toBe(true);

    const missed = Runs.runReported(completed, 2, "Missed", 1, 1);
    expect(missed.latest.status).toBe("Missed");
    expect(Runs.inv(missed)).toBe(true);
  });

  it('allows stopping a running workflow once per attempt and retries if refused (spec/app/workflows/runs.md, "Story: Stop a run")', () => {
    const owned = Runs.ownerChanged(Runs.initial, 1).state;
    const selected = Runs.selectRuns(owned, 1);
    const runningState = Runs.runReported(selected, 1, "Running", 1, 1);
    expect(Runs.canStopRun(runningState)).toBe(true);

    const stopping = Runs.stopRun(runningState);
    expect(stopping.state.stop.outcome).toBe("Sent");
    expect(Runs.canStopRun(stopping.state)).toBe(false);

    const refused = Runs.stopAnswered(stopping.state, stopping.state.stop.id, false);
    expect(refused.stop.outcome).toBe("Refused");
    expect(Runs.canStopRun(refused)).toBe(true);

    const stoppingAgain = Runs.stopRun(refused).state;
    const taken = Runs.stopAnswered(stoppingAgain, stoppingAgain.stop.id, true);
    expect(Runs.stopTaken(taken)).toBe(true);
    expect(Runs.canStopRun(taken)).toBe(false);

    const stopped = Runs.runReported(taken, 1, "Stopped", 1, 1);
    expect(stopped.latest.status).toBe("Stopped");
    expect(Runs.inv(stopped)).toBe(true);
  });

  it('keeps a confirmed Run now across restart and stops active runs when signing out or changing owner (spec/app/workflows/runs.md, "Story: Keep runs to their owner and through a restart")', () => {
    const owned = Runs.ownerChanged(Runs.initial, 1).state;
    const selected = Runs.selectRuns(owned, 1);
    const reviewed = Runs.reviewRun(selected, 1, false);
    const confirmed = Runs.confirmRun(reviewed, 1, false);

    const restarted = Runs.restart(confirmed);
    expect(restarted.owner).toBe(1);
    expect(Runs.unfinished(restarted)).toBe(true);
    expect(Runs.inv(restarted)).toBe(true);

    const runningState = Runs.runReported(selected, 3, "Running", 1, 1);
    const signedOut = Runs.ownerChanged(runningState, 0);
    expect(signedOut.state.owner).toBe(0);
    expect(signedOut.state.latest).toEqual(Runs.noRun);
    expect(signedOut.state.stop.outcome).toBe("Sent");
    expect(signedOut.out.length).toBeGreaterThan(0);
    expect(Runs.inv(signedOut.state)).toBe(true);
  });

  it('keeps schedule presets, custom days, times, and zones well-formed without drifting to phone zone (spec/app/workflows/schedule.md, "Story: Say when it runs")', () => {
    const base = Schedule.daily(0);
    expect(Schedule.wellFormed(base)).toBe(true);
    expect(Schedule.lawEveryChangeKeepsTheScheduleWellFormed(base, "Weekdays", 2, 14, 45, 1)).toBe(true);
    expect(Schedule.lawThePhonesZoneNeverMovesASchedule(base, 1, 10, 15, 4)).toBe(true);

    const custom = Schedule.pickPreset(base, "Custom");
    expect(Schedule.canSetTime(custom, 24, 0)).toBe(false);
    expect(Schedule.canSetTime(custom, 18, 30)).toBe(true);
    const updated = Schedule.setZone(Schedule.setTime(custom, 18, 30), 1);
    expect(Schedule.zoneNote(updated, 0)).toBe(true);
    expect(Schedule.zoneNote(updated, 1)).toBe(false);
    expect(Schedule.same(updated, updated)).toBe(true);
  });

  // spec/app/workflows/sheet.md, "Story: See a workflow's history"
  it("pages workflow run history newest first, handles empty and failed reads, and keeps removed workflow history", () => {
    const owned = RunSheet.ownerChanged(RunSheet.initial, 1).state;
    const reading = RunSheet.readHistory(owned, true).state;
    expect(RunSheet.canRunsRead(reading, reading.history.ticket, RunSheet.maxPage + 1)).toBe(false);

    const firstPage = RunSheet.runsRead(reading, reading.history.ticket, true, RunSheet.maxPage, true);
    expect(firstPage.removed).toBe(true);
    expect(firstPage.shown).toBe(RunSheet.maxPage);
    expect(RunSheet.canReadMore(firstPage)).toBe(true);

    const readingMore = RunSheet.readMore(firstPage).state;
    const secondPage = RunSheet.runsRead(readingMore, readingMore.history.ticket, true, 5, false);
    expect(secondPage.shown).toBe(RunSheet.maxPage + 5);
    expect(RunSheet.canReadMore(secondPage)).toBe(false);

    const readingEmpty = RunSheet.readHistory(owned, false).state;
    const empty = RunSheet.runsRead(readingEmpty, readingEmpty.history.ticket, true, 0, false);
    expect(empty.shown).toBe(0);
    expect(RunSheet.inv(secondPage)).toBe(true);
  });

  it('closes an open run sheet on restart and clears history when another owner signs in (spec/app/workflows/sheet.md, "Story: Keep the sheet to its owner")', () => {
    const owned = RunSheet.ownerChanged(RunSheet.initial, 1).state;
    const reading = RunSheet.readHistory(owned, false).state;
    const loaded = RunSheet.runsRead(reading, reading.history.ticket, true, 3, false);
    const opened = RunSheet.openRun(loaded, 1, "Done", 1, 1).state;
    expect(opened.runId).toBe(1);

    const restarted = RunSheet.restart(opened);
    expect(restarted.runId).toBe(0);
    expect(restarted.owner).toBe(1);
    expect(RunSheet.inv(restarted)).toBe(true);

    const switched = RunSheet.ownerChanged(opened, 2);
    expect(switched.state.owner).toBe(2);
    expect(switched.state.shown).toBe(0);
    expect(switched.state.runId).toBe(0);
    expect(RunSheet.inv(switched.state)).toBe(true);
  });

  it('validates step kinds, offer availability, limits, and backward source references (spec/app/workflows/steps.md, "Story: Describe a step")', () => {
    expect(Steps.kindOf("SuppliedText")).toBe("ReadStep");
    expect(Steps.kindOf("ReadAloud")).toBe("SpeakStep");
    expect(Steps.offered("ReadAloud", FULL_OFFER)).toBe(true);
    expect(Steps.offered("ReadAloud", { speaks: false, reminders: true, runDay: true })).toBe(false);

    expect(Steps.lawAStepNeedsItsOffer(SPEAK_STEP, FULL_OFFER)).toBe(true);
    expect(Steps.lawAStepNeedsItsOffer(SPEAK_STEP, { speaks: false, reminders: false, runDay: false })).toBe(true);
    expect(Steps.lawEveryLaterStepReadsAnEarlierOne(SPEAK_STEP)).toBe(true);
    expect(Steps.withinLimits(READ_STEP)).toBe(true);
    expect(Steps.withinLimits({ ...READ_STEP, text: Steps.maxText + 1 })).toBe(false);
    expect(Steps.wellFormed([READ_STEP, SPEAK_STEP], FULL_OFFER)).toBe(true);
    expect(Steps.holds([READ_STEP, SPEAK_STEP], 2)).toBe(true);
  });
});
