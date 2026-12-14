lemma offerRead_ensures(b: Builder, ticket: int, ok: bool, speaks: bool, reminders: bool, runDay: bool, schedules: bool, generates: bool, submitted: bool, stale: bool, fromRemote: bool, steps: seq<app__workflows__steps_Step>, name: int, when: app__workflows__schedule_When)
  ensures (inv(b) ==> canOfferRead(b, ticket, steps) ==> alwaysTheDraftIsShaped(offerRead(b, ticket, ok, speaks, reminders, runDay, schedules, generates, submitted, stale, fromRemote, steps, name, when)))
  ensures (inv(b) ==> canOfferRead(b, ticket, steps) ==> alwaysAWriteIsNamed(offerRead(b, ticket, ok, speaks, reminders, runDay, schedules, generates, submitted, stale, fromRemote, steps, name, when)))
  ensures (inv(b) ==> canOfferRead(b, ticket, steps) ==> alwaysAKeptSaveLocksTheDraft(offerRead(b, ticket, ok, speaks, reminders, runDay, schedules, generates, submitted, stale, fromRemote, steps, name, when)))
  ensures (inv(b) ==> canOfferRead(b, ticket, steps) ==> stepAGeneratedDraftIsUsedOnItsBaseline(b, "offerRead", offerRead(b, ticket, ok, speaks, reminders, runDay, schedules, generates, submitted, stale, fromRemote, steps, name, when)))
  ensures (inv(b) ==> canOfferRead(b, ticket, steps) ==> stepAKeptSaveFreezesTheDraft(b, "offerRead", offerRead(b, ticket, ok, speaks, reminders, runDay, schedules, generates, submitted, stale, fromRemote, steps, name, when)))
  ensures (inv(b) ==> canOfferRead(b, ticket, steps) ==> stepASaveIsAppliedOnce(b, "offerRead", offerRead(b, ticket, ok, speaks, reminders, runDay, schedules, generates, submitted, stale, fromRemote, steps, name, when)))
  ensures (inv(b) ==> canOfferRead(b, ticket, steps) ==> stepASaveIsSentOnlyWhenConfirmed(b, "offerRead", offerRead(b, ticket, ok, speaks, reminders, runDay, schedules, generates, submitted, stale, fromRemote, steps, name, when), []))
  ensures (inv(b) ==> canOfferRead(b, ticket, steps) ==> stepAKeptSaveIsLetGoOnlyWhenSettled(b, "offerRead", offerRead(b, ticket, ok, speaks, reminders, runDay, schedules, generates, submitted, stale, fromRemote, steps, name, when)))
  ensures (inv(b) ==> canOfferRead(b, ticket, steps) ==> stepStepsChangeOnlyByTheOwner(b, "offerRead", offerRead(b, ticket, ok, speaks, reminders, runDay, schedules, generates, submitted, stale, fromRemote, steps, name, when)))
{
  if inv(b) && canOfferRead(b, ticket, steps) {
    ProofLib.FoldLeftInflationary((n: int, s: app__workflows__steps_Step) => (if (s.id >= n) then (s.id + 1) else n), 1, steps);
    ProofLib.FoldLeftAboveEach((n: int, s: app__workflows__steps_Step) => (if (s.id >= n) then (s.id + 1) else n), (s: app__workflows__steps_Step) => s.id + 1, 1, steps);
  }
}

lemma toggleDay_ensures(b: Builder, day: int)
  ensures (inv(b) ==> canToggleDay(b, day) ==> alwaysTheDraftIsShaped(toggleDay(b, day)))
  ensures (inv(b) ==> canToggleDay(b, day) ==> alwaysAWriteIsNamed(toggleDay(b, day)))
  ensures (inv(b) ==> canToggleDay(b, day) ==> alwaysAKeptSaveLocksTheDraft(toggleDay(b, day)))
  ensures (inv(b) ==> canToggleDay(b, day) ==> stepAGeneratedDraftIsUsedOnItsBaseline(b, "toggleDay", toggleDay(b, day)))
  ensures (inv(b) ==> canToggleDay(b, day) ==> stepAKeptSaveFreezesTheDraft(b, "toggleDay", toggleDay(b, day)))
  ensures (inv(b) ==> canToggleDay(b, day) ==> stepASaveIsAppliedOnce(b, "toggleDay", toggleDay(b, day)))
  ensures (inv(b) ==> canToggleDay(b, day) ==> stepASaveIsSentOnlyWhenConfirmed(b, "toggleDay", toggleDay(b, day), []))
  ensures (inv(b) ==> canToggleDay(b, day) ==> stepAKeptSaveIsLetGoOnlyWhenSettled(b, "toggleDay", toggleDay(b, day)))
  ensures (inv(b) ==> canToggleDay(b, day) ==> stepStepsChangeOnlyByTheOwner(b, "toggleDay", toggleDay(b, day)))
{
  if inv(b) && canToggleDay(b, day) {
    app__workflows__schedule_lawEveryChangeKeepsTheScheduleWellFormed_ensures(b.when, b.when.preset, day, b.when.hour, b.when.minute, b.when.zone);
  }
}

lemma useGenerated_ensures(b: Builder, steps: seq<app__workflows__steps_Step>, baseline: int)
  ensures (inv(b) ==> canUseGenerated(b, steps, baseline) ==> alwaysTheDraftIsShaped(useGenerated(b, steps, baseline)))
  ensures (inv(b) ==> canUseGenerated(b, steps, baseline) ==> alwaysAWriteIsNamed(useGenerated(b, steps, baseline)))
  ensures (inv(b) ==> canUseGenerated(b, steps, baseline) ==> alwaysAKeptSaveLocksTheDraft(useGenerated(b, steps, baseline)))
  ensures (inv(b) ==> canUseGenerated(b, steps, baseline) ==> stepAGeneratedDraftIsUsedOnItsBaseline(b, "useGenerated", useGenerated(b, steps, baseline)))
  ensures (inv(b) ==> canUseGenerated(b, steps, baseline) ==> stepAKeptSaveFreezesTheDraft(b, "useGenerated", useGenerated(b, steps, baseline)))
  ensures (inv(b) ==> canUseGenerated(b, steps, baseline) ==> stepASaveIsAppliedOnce(b, "useGenerated", useGenerated(b, steps, baseline)))
  ensures (inv(b) ==> canUseGenerated(b, steps, baseline) ==> stepASaveIsSentOnlyWhenConfirmed(b, "useGenerated", useGenerated(b, steps, baseline), []))
  ensures (inv(b) ==> canUseGenerated(b, steps, baseline) ==> stepAKeptSaveIsLetGoOnlyWhenSettled(b, "useGenerated", useGenerated(b, steps, baseline)))
  ensures (inv(b) ==> canUseGenerated(b, steps, baseline) ==> stepStepsChangeOnlyByTheOwner(b, "useGenerated", useGenerated(b, steps, baseline)))
{
  if inv(b) && canUseGenerated(b, steps, baseline) {
    ProofLib.FoldLeftInflationary((n: int, s: app__workflows__steps_Step) => (if (s.id >= n) then (s.id + 1) else n), b.next, steps);
    ProofLib.FoldLeftAboveEach((n: int, s: app__workflows__steps_Step) => (if (s.id >= n) then (s.id + 1) else n), (s: app__workflows__steps_Step) => s.id + 1, b.next, steps);
  }
}

lemma takeSaved_ensures(b: Builder, steps: seq<app__workflows__steps_Step>, name: int, when: app__workflows__schedule_When)
  ensures (inv(b) ==> canTakeSaved(b, steps, name, when) ==> alwaysTheDraftIsShaped(takeSaved(b, steps, name, when)))
  ensures (inv(b) ==> canTakeSaved(b, steps, name, when) ==> alwaysAWriteIsNamed(takeSaved(b, steps, name, when)))
  ensures (inv(b) ==> canTakeSaved(b, steps, name, when) ==> alwaysAKeptSaveLocksTheDraft(takeSaved(b, steps, name, when)))
  ensures (inv(b) ==> canTakeSaved(b, steps, name, when) ==> stepAGeneratedDraftIsUsedOnItsBaseline(b, "takeSaved", takeSaved(b, steps, name, when)))
  ensures (inv(b) ==> canTakeSaved(b, steps, name, when) ==> stepAKeptSaveFreezesTheDraft(b, "takeSaved", takeSaved(b, steps, name, when)))
  ensures (inv(b) ==> canTakeSaved(b, steps, name, when) ==> stepASaveIsAppliedOnce(b, "takeSaved", takeSaved(b, steps, name, when)))
  ensures (inv(b) ==> canTakeSaved(b, steps, name, when) ==> stepASaveIsSentOnlyWhenConfirmed(b, "takeSaved", takeSaved(b, steps, name, when), []))
  ensures (inv(b) ==> canTakeSaved(b, steps, name, when) ==> stepAKeptSaveIsLetGoOnlyWhenSettled(b, "takeSaved", takeSaved(b, steps, name, when)))
  ensures (inv(b) ==> canTakeSaved(b, steps, name, when) ==> stepStepsChangeOnlyByTheOwner(b, "takeSaved", takeSaved(b, steps, name, when)))
{
  if inv(b) && canTakeSaved(b, steps, name, when) {
    ProofLib.FoldLeftInflationary((n: int, s: app__workflows__steps_Step) => (if (s.id >= n) then (s.id + 1) else n), b.next, steps);
    ProofLib.FoldLeftAboveEach((n: int, s: app__workflows__steps_Step) => (if (s.id >= n) then (s.id + 1) else n), (s: app__workflows__steps_Step) => s.id + 1, b.next, steps);
  }
}

lemma lawAnUnavailableScheduleHasAManualFallback_ensures(b: Builder, unfinished: bool)
  ensures (lawAnUnavailableScheduleHasAManualFallback(b, unfinished) == true)
{
  if !b.schedules && !b.when.preset.Manual? {
    assert !canReviewSave(b, unfinished);
    assert !canConfirmSave(b, unfinished);
    if unlocked(b) {
      assert canSetPreset(b, Manual);
      var manual := setPreset(b, Manual);
      assert manual.when.preset.Manual?;
      assert manual.name == b.name && manual.steps == b.steps;
    }
  }
}
