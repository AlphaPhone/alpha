// The resident agent's proof: Dafny is shown which effect each transition returns.

lemma started_ensures(s: Resident, ticket: int, result: Outcome, now: int)
  ensures (inv(s) ==> canStarted(s, ticket) ==> alwaysADownAgentWaitsForSomething(started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> alwaysALaunchIsOwnedOnlyWhileStarting(started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> alwaysAutomaticStartsAreBounded(started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> alwaysTheAgentIsCheckedOnlyWhileUp(started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> alwaysNothingRunsWhileHeld(started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> alwaysErasingStopsTheAgent(started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> alwaysEachPhaseHasItsReason(started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "started", started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepARefusedStartAsksTheOwner(s, "started", started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "started", started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepOnlyAConfirmedStopEndsStopping(s, "started", started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepEveryStartTakesTheNextNumber(s, started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepAStopNamesItsStart(s, started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepOnlyAnAutomaticStartIsCounted(s, "started", started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepLivenessChecksAreTenSecondsApart(s, "started", started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepAnAgentThatLeavesUpIsUnbound(s, started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepJoiningARunningAgentStartsNothing(s, "started", started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "started", started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepEveryReviewIsOpened(s, started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepAChangeEndsWithTheAgentStarted(s, "started", started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepNothingStartsAfterErasing(s, started(s, ticket, result, now).state, started(s, ticket, result, now).out))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "started", started(s, ticket, result, now).state))
  ensures (inv(s) ==> canStarted(s, ticket) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "started", started(s, ticket, result, now).state, started(s, ticket, result, now).out))
{
  if inv(s) && canStarted(s, ticket) {
    var after := started(s, ticket, result, now);
    assert !held(s);
    if result.KeptRecords? {
      assert after.out[0] == Effect.Kept;
      assert Effect.Kept in after.out;
    }
  }
}

lemma retry_ensures(s: Resident, now: int)
  ensures (inv(s) ==> canRetry(s, now) ==> alwaysADownAgentWaitsForSomething(retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> alwaysALaunchIsOwnedOnlyWhileStarting(retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> alwaysAutomaticStartsAreBounded(retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> alwaysTheAgentIsCheckedOnlyWhileUp(retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> alwaysNothingRunsWhileHeld(retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> alwaysErasingStopsTheAgent(retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> alwaysEachPhaseHasItsReason(retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "retry", retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepARefusedStartAsksTheOwner(s, "retry", retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "retry", retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepOnlyAConfirmedStopEndsStopping(s, "retry", retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> stepEveryStartTakesTheNextNumber(s, retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepAStopNamesItsStart(s, retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepOnlyAnAutomaticStartIsCounted(s, "retry", retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> stepLivenessChecksAreTenSecondsApart(s, "retry", retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> stepAnAgentThatLeavesUpIsUnbound(s, retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepJoiningARunningAgentStartsNothing(s, "retry", retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "retry", retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> stepEveryReviewIsOpened(s, retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepAChangeEndsWithTheAgentStarted(s, "retry", retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepNothingStartsAfterErasing(s, retry(s, now).state, retry(s, now).out))
  ensures (inv(s) ==> canRetry(s, now) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "retry", retry(s, now).state))
  ensures (inv(s) ==> canRetry(s, now) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "retry", retry(s, now).state, retry(s, now).out))
{
  if inv(s) && canRetry(s, now) {
    var after := retry(s, now);
    assert after.out == [Launch(s.launch + 1, false, false)];
    LaunchTakesTheNextNumber(s, after.state, after.out);
  }
}

lemma cleared_ensures(s: Resident)
  ensures (inv(s) ==> canCleared(s) ==> alwaysADownAgentWaitsForSomething(cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> alwaysALaunchIsOwnedOnlyWhileStarting(cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> alwaysAutomaticStartsAreBounded(cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> alwaysTheAgentIsCheckedOnlyWhileUp(cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> alwaysNothingRunsWhileHeld(cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> alwaysErasingStopsTheAgent(cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> alwaysEachPhaseHasItsReason(cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "cleared", cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepARefusedStartAsksTheOwner(s, "cleared", cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "cleared", cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepOnlyAConfirmedStopEndsStopping(s, "cleared", cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> stepEveryStartTakesTheNextNumber(s, cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepAStopNamesItsStart(s, cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepOnlyAnAutomaticStartIsCounted(s, "cleared", cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> stepLivenessChecksAreTenSecondsApart(s, "cleared", cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> stepAnAgentThatLeavesUpIsUnbound(s, cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepJoiningARunningAgentStartsNothing(s, "cleared", cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "cleared", cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> stepEveryReviewIsOpened(s, cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepAChangeEndsWithTheAgentStarted(s, "cleared", cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepNothingStartsAfterErasing(s, cleared(s).state, cleared(s).out))
  ensures (inv(s) ==> canCleared(s) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "cleared", cleared(s).state))
  ensures (inv(s) ==> canCleared(s) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "cleared", cleared(s).state, cleared(s).out))
{
  if inv(s) && canCleared(s) {
    var after := cleared(s);
    if !held(s) {
      assert after.out == [Launch(s.launch + 1, false, false)];
      LaunchTakesTheNextNumber(s, after.state, after.out);
    }
  }
}

lemma probed_ensures(s: Resident, ticket: int, alive: bool, kept: bool, now: int)
  ensures (inv(s) ==> canProbed(s, ticket) ==> alwaysADownAgentWaitsForSomething(probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> alwaysALaunchIsOwnedOnlyWhileStarting(probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> alwaysAutomaticStartsAreBounded(probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> alwaysTheAgentIsCheckedOnlyWhileUp(probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> alwaysNothingRunsWhileHeld(probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> alwaysErasingStopsTheAgent(probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> alwaysEachPhaseHasItsReason(probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "probed", probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepARefusedStartAsksTheOwner(s, "probed", probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "probed", probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepOnlyAConfirmedStopEndsStopping(s, "probed", probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepEveryStartTakesTheNextNumber(s, probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepAStopNamesItsStart(s, probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepOnlyAnAutomaticStartIsCounted(s, "probed", probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepLivenessChecksAreTenSecondsApart(s, "probed", probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepAnAgentThatLeavesUpIsUnbound(s, probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepJoiningARunningAgentStartsNothing(s, "probed", probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "probed", probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepEveryReviewIsOpened(s, probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepAChangeEndsWithTheAgentStarted(s, "probed", probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepNothingStartsAfterErasing(s, probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "probed", probed(s, ticket, alive, kept, now).state))
  ensures (inv(s) ==> canProbed(s, ticket) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "probed", probed(s, ticket, alive, kept, now).state, probed(s, ticket, alive, kept, now).out))
{
  if inv(s) && canProbed(s, ticket) {
    var after := probed(s, ticket, alive, kept, now);
    if !alive {
      assert Effect.Unbind in after.out;
      if kept { assert Effect.Kept in after.out; }
    }
  }
}

lemma hold_ensures(s: Resident, by_: Changer)
  ensures (inv(s) ==> canHold(s, by_) ==> alwaysADownAgentWaitsForSomething(hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> alwaysALaunchIsOwnedOnlyWhileStarting(hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> alwaysAutomaticStartsAreBounded(hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> alwaysTheAgentIsCheckedOnlyWhileUp(hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> alwaysNothingRunsWhileHeld(hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> alwaysErasingStopsTheAgent(hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> alwaysEachPhaseHasItsReason(hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "hold", hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepARefusedStartAsksTheOwner(s, "hold", hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "hold", hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepOnlyAConfirmedStopEndsStopping(s, "hold", hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> stepEveryStartTakesTheNextNumber(s, hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepAStopNamesItsStart(s, hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepOnlyAnAutomaticStartIsCounted(s, "hold", hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> stepLivenessChecksAreTenSecondsApart(s, "hold", hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> stepAnAgentThatLeavesUpIsUnbound(s, hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepJoiningARunningAgentStartsNothing(s, "hold", hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "hold", hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> stepEveryReviewIsOpened(s, hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepAChangeEndsWithTheAgentStarted(s, "hold", hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepNothingStartsAfterErasing(s, hold(s, by_).state, hold(s, by_).out))
  ensures (inv(s) ==> canHold(s, by_) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "hold", hold(s, by_).state))
  ensures (inv(s) ==> canHold(s, by_) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "hold", hold(s, by_).state, hold(s, by_).out))
{
  if inv(s) && canHold(s, by_) {
    var after := hold(s, by_);
    if needsHalt(s) {
      assert after.out[1] == Effect.Unbind;
      assert Effect.Unbind in after.out;
      assert after.out[0].Halt? && after.out[0] in after.out;
      assert after.out[0].temporary == !after.state.erasing;
    }
  }
}

lemma erase_ensures(s: Resident)
  ensures (inv(s) ==> canErase(s) ==> alwaysADownAgentWaitsForSomething(erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> alwaysALaunchIsOwnedOnlyWhileStarting(erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> alwaysAutomaticStartsAreBounded(erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> alwaysTheAgentIsCheckedOnlyWhileUp(erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> alwaysNothingRunsWhileHeld(erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> alwaysErasingStopsTheAgent(erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> alwaysEachPhaseHasItsReason(erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "erase", erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepARefusedStartAsksTheOwner(s, "erase", erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "erase", erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepOnlyAConfirmedStopEndsStopping(s, "erase", erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> stepEveryStartTakesTheNextNumber(s, erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepAStopNamesItsStart(s, erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepOnlyAnAutomaticStartIsCounted(s, "erase", erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> stepLivenessChecksAreTenSecondsApart(s, "erase", erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> stepAnAgentThatLeavesUpIsUnbound(s, erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepJoiningARunningAgentStartsNothing(s, "erase", erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "erase", erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> stepEveryReviewIsOpened(s, erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepAChangeEndsWithTheAgentStarted(s, "erase", erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepNothingStartsAfterErasing(s, erase(s).state, erase(s).out))
  ensures (inv(s) ==> canErase(s) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "erase", erase(s).state))
  ensures (inv(s) ==> canErase(s) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "erase", erase(s).state, erase(s).out))
{
  if inv(s) && canErase(s) {
    var after := erase(s);
    if needsHalt(s) {
      assert after.out[1] == Effect.Unbind;
      assert Effect.Unbind in after.out;
      assert after.out[0].Halt? && after.out[0] in after.out;
      assert after.out[0].temporary == !after.state.erasing;
    }
  }
}

lemma reopened_ensures(s: Resident, rebooted: bool)
  ensures (inv(s) ==> alwaysADownAgentWaitsForSomething(reopened(s, rebooted).state))
  ensures (inv(s) ==> alwaysALaunchIsOwnedOnlyWhileStarting(reopened(s, rebooted).state))
  ensures (inv(s) ==> alwaysAutomaticStartsAreBounded(reopened(s, rebooted).state))
  ensures (inv(s) ==> alwaysTheAgentIsCheckedOnlyWhileUp(reopened(s, rebooted).state))
  ensures (inv(s) ==> alwaysNothingRunsWhileHeld(reopened(s, rebooted).state))
  ensures (inv(s) ==> alwaysErasingStopsTheAgent(reopened(s, rebooted).state))
  ensures (inv(s) ==> alwaysEachPhaseHasItsReason(reopened(s, rebooted).state))
  ensures (inv(s) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "reopened", reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepARefusedStartAsksTheOwner(s, "reopened", reopened(s, rebooted).state))
  ensures (inv(s) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "reopened", reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepOnlyAConfirmedStopEndsStopping(s, "reopened", reopened(s, rebooted).state))
  ensures (inv(s) ==> stepEveryStartTakesTheNextNumber(s, reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepAStopNamesItsStart(s, reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepOnlyAnAutomaticStartIsCounted(s, "reopened", reopened(s, rebooted).state))
  ensures (inv(s) ==> stepLivenessChecksAreTenSecondsApart(s, "reopened", reopened(s, rebooted).state))
  ensures (inv(s) ==> stepAnAgentThatLeavesUpIsUnbound(s, reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepJoiningARunningAgentStartsNothing(s, "reopened", reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "reopened", reopened(s, rebooted).state))
  ensures (inv(s) ==> stepEveryReviewIsOpened(s, reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepAChangeEndsWithTheAgentStarted(s, "reopened", reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepNothingStartsAfterErasing(s, reopened(s, rebooted).state, reopened(s, rebooted).out))
  ensures (inv(s) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "reopened", reopened(s, rebooted).state))
  ensures (inv(s) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "reopened", reopened(s, rebooted).state, reopened(s, rebooted).out))
{
  var after := reopened(s, rebooted);
  assert after.out[|after.out| - 1] == Effect.Unbind;
  assert Effect.Unbind in after.out;
}

lemma boot_ensures(s: Resident, found: bool)
  ensures (inv(s) ==> canBoot(s) ==> alwaysADownAgentWaitsForSomething(boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> alwaysALaunchIsOwnedOnlyWhileStarting(boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> alwaysAutomaticStartsAreBounded(boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> alwaysTheAgentIsCheckedOnlyWhileUp(boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> alwaysNothingRunsWhileHeld(boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> alwaysErasingStopsTheAgent(boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> alwaysEachPhaseHasItsReason(boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "boot", boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepARefusedStartAsksTheOwner(s, "boot", boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "boot", boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepOnlyAConfirmedStopEndsStopping(s, "boot", boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> stepEveryStartTakesTheNextNumber(s, boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepAStopNamesItsStart(s, boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepOnlyAnAutomaticStartIsCounted(s, "boot", boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> stepLivenessChecksAreTenSecondsApart(s, "boot", boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> stepAnAgentThatLeavesUpIsUnbound(s, boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepJoiningARunningAgentStartsNothing(s, "boot", boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "boot", boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> stepEveryReviewIsOpened(s, boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepAChangeEndsWithTheAgentStarted(s, "boot", boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepNothingStartsAfterErasing(s, boot(s, found).state, boot(s, found).out))
  ensures (inv(s) ==> canBoot(s) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "boot", boot(s, found).state))
  ensures (inv(s) ==> canBoot(s) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "boot", boot(s, found).state, boot(s, found).out))
{
  if inv(s) && canBoot(s) {
    var after := boot(s, found);
    var e := after.out[0];
    assert after.out == [e] && e in after.out && e.Launch?;
    assert e.explicit == false;
  }
}

lemma start_ensures(s: Resident, found: bool, origin: app__account__outside_Origin)
  ensures (inv(s) ==> canStart(s, origin) ==> alwaysADownAgentWaitsForSomething(start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> alwaysALaunchIsOwnedOnlyWhileStarting(start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> alwaysAutomaticStartsAreBounded(start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> alwaysTheAgentIsCheckedOnlyWhileUp(start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> alwaysNothingRunsWhileHeld(start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> alwaysErasingStopsTheAgent(start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> alwaysEachPhaseHasItsReason(start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "start", start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepARefusedStartAsksTheOwner(s, "start", start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "start", start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepOnlyAConfirmedStopEndsStopping(s, "start", start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> stepEveryStartTakesTheNextNumber(s, start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepAStopNamesItsStart(s, start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepOnlyAnAutomaticStartIsCounted(s, "start", start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> stepLivenessChecksAreTenSecondsApart(s, "start", start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> stepAnAgentThatLeavesUpIsUnbound(s, start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepJoiningARunningAgentStartsNothing(s, "start", start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "start", start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> stepEveryReviewIsOpened(s, start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepAChangeEndsWithTheAgentStarted(s, "start", start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepNothingStartsAfterErasing(s, start(s, found, origin).state, start(s, found, origin).out))
  ensures (inv(s) ==> canStart(s, origin) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "start", start(s, found, origin).state))
  ensures (inv(s) ==> canStart(s, origin) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "start", start(s, found, origin).state, start(s, found, origin).out))
{
  if inv(s) && canStart(s, origin) {
    var after := start(s, found, origin);
    var e := after.out[0];
    assert after.out == [e] && e in after.out && e.Launch?;
    assert e.explicit == true;
  }
}

lemma halted_ensures(s: Resident, ticket: int, confirmed: bool, now: int)
  ensures (inv(s) ==> canHalted(s, ticket) ==> alwaysADownAgentWaitsForSomething(halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> alwaysALaunchIsOwnedOnlyWhileStarting(halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> alwaysAutomaticStartsAreBounded(halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> alwaysTheAgentIsCheckedOnlyWhileUp(halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> alwaysNothingRunsWhileHeld(halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> alwaysErasingStopsTheAgent(halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> alwaysEachPhaseHasItsReason(halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "halted", halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepARefusedStartAsksTheOwner(s, "halted", halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "halted", halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepOnlyAConfirmedStopEndsStopping(s, "halted", halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepEveryStartTakesTheNextNumber(s, halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepAStopNamesItsStart(s, halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepOnlyAnAutomaticStartIsCounted(s, "halted", halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepLivenessChecksAreTenSecondsApart(s, "halted", halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepAnAgentThatLeavesUpIsUnbound(s, halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepJoiningARunningAgentStartsNothing(s, "halted", halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "halted", halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepEveryReviewIsOpened(s, halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepAChangeEndsWithTheAgentStarted(s, "halted", halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepNothingStartsAfterErasing(s, halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "halted", halted(s, ticket, confirmed, now).state))
  ensures (inv(s) ==> canHalted(s, ticket) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "halted", halted(s, ticket, confirmed, now).state, halted(s, ticket, confirmed, now).out))
{
  if inv(s) && canHalted(s, ticket) && confirmed {
    var after := halted(s, ticket, confirmed, now);
    if s.cancelledJoin {
      assert after.state.phase.Down? && after.state.why.Cancelled?;
      assert after.out == heldFor(s);
      assert !launches(after.out);
    } else if s.why.ForChange? && !held(s) {
      var e := after.out[0];
      assert after.out == [e] && e in after.out && e.Launch?;
      assert e.explicit == false;
    }
  }
}

lemma release_ensures(s: Resident, by_: Changer)
  ensures (inv(s) ==> canRelease(s, by_) ==> alwaysADownAgentWaitsForSomething(release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> alwaysALaunchIsOwnedOnlyWhileStarting(release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> alwaysAutomaticStartsAreBounded(release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> alwaysTheAgentIsCheckedOnlyWhileUp(release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> alwaysNothingRunsWhileHeld(release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> alwaysErasingStopsTheAgent(release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> alwaysEachPhaseHasItsReason(release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "release", release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepARefusedStartAsksTheOwner(s, "release", release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "release", release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepOnlyAConfirmedStopEndsStopping(s, "release", release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepEveryStartTakesTheNextNumber(s, release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepAStopNamesItsStart(s, release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepOnlyAnAutomaticStartIsCounted(s, "release", release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepLivenessChecksAreTenSecondsApart(s, "release", release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepAnAgentThatLeavesUpIsUnbound(s, release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepJoiningARunningAgentStartsNothing(s, "release", release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "release", release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepEveryReviewIsOpened(s, release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepAChangeEndsWithTheAgentStarted(s, "release", release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepNothingStartsAfterErasing(s, release(s, by_).state, release(s, by_).out))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "release", release(s, by_).state))
  ensures (inv(s) ==> canRelease(s, by_) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "release", release(s, by_).state, release(s, by_).out))
{
  var m := marked(false, by_, s);
  if inv(s) && canRelease(s, by_) && !held(m) && m.phase.Down? && m.why.ForChange? {
    var after := release(s, by_);
    var e := after.out[0];
    assert after.out == [e] && e in after.out && e.Launch?;
    assert e.explicit == false;
  }
}

lemma LaunchTakesTheNextNumber(s: Resident, after: Resident, out: seq<Effect>)
  requires out == [Launch(s.launch + 1, false, false)] && after.launch == s.launch + 1 && after.phase.Starting? && !held(after)
  ensures stepEveryStartTakesTheNextNumber(s, after, out)
{
  assert out[0] in out;
}

lemma cancelStart_ensures(s: Resident, ticket: int)
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> alwaysADownAgentWaitsForSomething(cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> alwaysALaunchIsOwnedOnlyWhileStarting(cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> alwaysAutomaticStartsAreBounded(cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> alwaysTheAgentIsCheckedOnlyWhileUp(cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> alwaysNothingRunsWhileHeld(cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> alwaysErasingStopsTheAgent(cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> alwaysEachPhaseHasItsReason(cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "cancelStart", cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepARefusedStartAsksTheOwner(s, "cancelStart", cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "cancelStart", cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepOnlyAConfirmedStopEndsStopping(s, "cancelStart", cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepEveryStartTakesTheNextNumber(s, cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepAStopNamesItsStart(s, cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepOnlyAnAutomaticStartIsCounted(s, "cancelStart", cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepLivenessChecksAreTenSecondsApart(s, "cancelStart", cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepAnAgentThatLeavesUpIsUnbound(s, cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepJoiningARunningAgentStartsNothing(s, "cancelStart", cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "cancelStart", cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepEveryReviewIsOpened(s, cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepAChangeEndsWithTheAgentStarted(s, "cancelStart", cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepNothingStartsAfterErasing(s, cancelStart(s, ticket).state, cancelStart(s, ticket).out))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "cancelStart", cancelStart(s, ticket).state))
  ensures (inv(s) ==> canCancelStart(s, ticket) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "cancelStart", cancelStart(s, ticket).state, cancelStart(s, ticket).out))
{
  if inv(s) && canCancelStart(s, ticket) && s.owned {
    var after := cancelStart(s, ticket);
    var e := after.out[0];
    assert e in after.out && e.Halt?;
  }
}

lemma retryStop_ensures(s: Resident)
  ensures (inv(s) ==> canRetryStop(s) ==> alwaysADownAgentWaitsForSomething(retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> alwaysALaunchIsOwnedOnlyWhileStarting(retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> alwaysAutomaticStartsAreBounded(retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> alwaysTheAgentIsCheckedOnlyWhileUp(retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> alwaysNothingRunsWhileHeld(retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> alwaysErasingStopsTheAgent(retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> alwaysEachPhaseHasItsReason(retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> stepAnAgentWaitingForTheOwnerIsStartedOnlyByThem(s, "retryStop", retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepARefusedStartAsksTheOwner(s, "retryStop", retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> stepACancelledStartStopsOnlyItsOwnLaunch(s, "retryStop", retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepOnlyAConfirmedStopEndsStopping(s, "retryStop", retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> stepEveryStartTakesTheNextNumber(s, retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepAStopNamesItsStart(s, retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepOnlyAnAutomaticStartIsCounted(s, "retryStop", retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> stepLivenessChecksAreTenSecondsApart(s, "retryStop", retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> stepAnAgentThatLeavesUpIsUnbound(s, retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepJoiningARunningAgentStartsNothing(s, "retryStop", retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepReviewEndsOnlyWhenTheRecordsAreArchivedOrErased(s, "retryStop", retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> stepEveryReviewIsOpened(s, retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepAHolderIsToldOnlyOnceTheAgentIsDown(s, retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepAChangeEndsWithTheAgentStarted(s, "retryStop", retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepNothingStartsAfterErasing(s, retryStop(s).state, retryStop(s).out))
  ensures (inv(s) ==> canRetryStop(s) ==> stepAnAgentWaitingForReviewStillWaitsAfterReopening(s, "retryStop", retryStop(s).state))
  ensures (inv(s) ==> canRetryStop(s) ==> stepRecheckingNeverConfirmsAStopOrLaunches(s, "retryStop", retryStop(s).state, retryStop(s).out))
{
  if inv(s) && canRetryStop(s) {
    var after := retryStop(s);
    var e := after.out[0];
    assert e in after.out && e.Halt?;
    assert e.start == s.launch && e.ticket == s.halt + 1;
    assert e.temporary == (after.state.why.ForChange? && !after.state.erasing);
  }
}
