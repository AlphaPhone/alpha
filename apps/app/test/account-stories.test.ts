import { describe, expect, it } from "vitest";
import * as Resident from "../gen/app__account.ts";
import * as PlanChange from "../gen/app__account__change.ts";
import * as GoogleLinks from "../gen/app__account__google.ts";
import * as Outside from "../gen/app__account__outside.ts";
import * as Plan from "../gen/app__account__plan.ts";
import * as Provider from "../gen/app__account__provider.ts";
import * as Records from "../gen/app__account__records.ts";
import * as Session from "../gen/app__account__session.ts";
import * as SignIn from "../gen/app__account__signIn.ts";

describe("Account story specifications", () => {
  it('isolates plan changes per sign-in, marks interrupted attempts unknown on restart, and wipes on erase (spec/app/account/change.md, "Story: Keep plan changes to their sign-in")', () => {
    const quotedReq = PlanChange.reviewChange(PlanChange.initial, "Pro", true, "Plus", 1, true, false);
    const quoted = PlanChange.quoted(quotedReq.state, quotedReq.state.ticket, true, 2000, 50_000);
    const settling = PlanChange.confirmChange(quoted.state, 10_000, true);
    expect(settling.state.step).toBe("Settling");
    expect(settling.state.attempt.outcome).toBe("Sent");
    expect(PlanChange.inv(settling.state)).toBe(true);

    const restarted = PlanChange.restart(settling.state);
    expect(restarted.state.step).toBe("Idle");
    expect(restarted.state.unsettled).toBe(true);
    expect(restarted.state.notice).toBe("OutcomeUnknown");
    expect(restarted.out).toEqual([{ tag: "CheckPlan" }]);
    expect(PlanChange.canReviewChange(restarted.state, "Pro", true, "Plus", 2, true, false)).toBe(false);

    const switched = PlanChange.reset(settling.state, 2);
    expect(switched.step).toBe("Idle");
    expect(switched.unsettled).toBe(false);
    expect(switched.notice).toBe("Quiet");
    expect(switched.attempt.outcome).not.toBe("Sent");
    expect(PlanChange.canConcluded(switched, settling.state.attempt.id)).toBe(false);
    expect(PlanChange.inv(switched)).toBe(true);

    const erased = PlanChange.erase(settling.state);
    expect(erased.step).toBe("Idle");
    expect(erased.unsettled).toBe(false);
    expect(erased.notice).toBe("Quiet");
    expect(erased.attempt.id).toBe(settling.state.attempt.id + 1);
    expect(PlanChange.canConcluded(erased, settling.state.attempt.id)).toBe(false);
    expect(PlanChange.inv(erased)).toBe(true);
  });

  it('scopes Google links to the active sign-in, preserves links across restart, and forgets all on sign-out or erase (spec/app/account/google.md, "Story: Keep Google to its sign-in")', () => {
    expect(GoogleLinks.lawSigningOutLeavesNoGoogle(true, true)).toBe(true);
    expect(GoogleLinks.lawSigningOutLeavesNoGoogle(true, false)).toBe(true);

    const listed = GoogleLinks.listed(
      GoogleLinks.refresh(GoogleLinks.initial, 1).state,
      1,
      true,
      [{ id: 1, read: true, modify: true, send: true }],
    );
    expect(listed.state.links).toHaveLength(1);
    expect(GoogleLinks.mayRead(listed.state, 1)).toBe(true);

    const visiting = GoogleLinks.connect(listed.state, true, true, true, 1, "ByOwner", 5_000);
    expect(visiting.state.tab.open).toBe(true);
    const oldTab = visiting.state.tab.number;

    const restartedSignedIn = GoogleLinks.restart(visiting.state, 1);
    expect(restartedSignedIn.state.links).toHaveLength(1);
    expect(restartedSignedIn.state.tab.open).toBe(false);
    expect(restartedSignedIn.state.tab.orphan).toBe(true);
    expect(restartedSignedIn.state.list.status).toBe("Loading");

    const signedOut = GoogleLinks.reset(visiting.state, 0);
    expect(signedOut.state.links).toEqual([]);
    expect(signedOut.state.tab.open).toBe(false);
    expect(signedOut.state.tab.number).toBe(oldTab);
    expect(GoogleLinks.canReturned(signedOut.state, oldTab)).toBe(false);
    expect(GoogleLinks.forgets(signedOut.out, 1)).toBe(true);

    const switchedSignIn = GoogleLinks.reset(listed.state, 2);
    expect(switchedSignIn.state.links).toEqual([]);
    expect(switchedSignIn.state.list.status).toBe("Loading");
    expect(GoogleLinks.forgets(switchedSignIn.out, 1)).toBe(true);

    const erased = GoogleLinks.erase(listed.state);
    expect(erased.state.links).toEqual([]);
    expect(GoogleLinks.forgets(erased.out, 1)).toBe(true);
    expect(GoogleLinks.inv(erased.state)).toBe(true);
  });

  it('keeps the resident agent in review until kept records are archived or Alpha is erased (spec/app/account/index.md, "Story: Restart after a failure that kept records")', () => {
    const booted = Resident.boot(Resident.initial, false);
    const inReview = Resident.started(booted.state, booted.state.launch, "KeptRecords", 1_000);
    expect(inReview.state.phase).toBe("Review");
    expect(inReview.out).toContainEqual({ tag: "Kept" });
    expect(Resident.seen(true, inReview.state)).toBe("SeenRecovering");
    expect(Resident.canStart(inReview.state, "ByOwner")).toBe(false);
    expect(Resident.canCleared(inReview.state)).toBe(true);

    const archived = Resident.cleared(inReview.state);
    expect(archived.state.phase).toBe("Starting");
    expect(archived.state.tries).toBe(0);
    expect(Resident.launches(archived.out)).toBe(true);
    expect(Resident.inv(archived.state)).toBe(true);

    const heldInReview = Resident.hold(inReview.state, "UpdatePause");
    expect(heldInReview.state.phase).toBe("Review");
    const archivedWhileHeld = Resident.cleared(heldInReview.state);
    expect(archivedWhileHeld.state.phase).toBe("Down");
    expect(archivedWhileHeld.state.why).toBe("ForChange");
    expect(archivedWhileHeld.out).toEqual([]);
  });

  it('preserves review, update holds, and unconfirmed stops across reopen, clearing unconfirmed stops on reboot (spec/app/account/index.md, "Story: Reopen Alpha")', () => {
    const booted = Resident.boot(Resident.initial, false);
    const up = Resident.started(booted.state, booted.state.launch, "Came", 1_000);
    const pausing = Resident.hold(up.state, "UpdatePause");
    expect(pausing.state.phase).toBe("Stopping");

    const reopenedNoReboot = Resident.reopened(pausing.state, false);
    expect(reopenedNoReboot.state.phase).toBe("Unstopped");
    expect(reopenedNoReboot.state.forUpdate).toBe(true);
    expect(Resident.unbinds(reopenedNoReboot.out)).toBe(true);

    const reopenedAfterReboot = Resident.reopened(pausing.state, true);
    expect(reopenedAfterReboot.state.phase).toBe("Down");
    expect(reopenedAfterReboot.state.forUpdate).toBe(true);
    expect(Resident.unbinds(reopenedAfterReboot.out)).toBe(true);

    const inReview = Resident.started(booted.state, booted.state.launch, "KeptRecords", 2_000);
    const reviewReopened = Resident.reopened(inReview.state, true);
    expect(reviewReopened.state.phase).toBe("Review");
    expect(Resident.inv(reviewReopened.state)).toBe(true);
  });

  it('tracks browser visit numbers, single returns, timeouts, clock rollback, and orphaned restarts (spec/app/account/outside.md, "Story: Visit the browser and come back")', () => {
    const first = Outside.go(Outside.novisit, 10_000);
    expect(Outside.valid(first)).toBe(true);
    expect(first).toEqual({ open: true, number: 1, orphan: false, at: 10_000 });
    expect(Outside.canReturn(first, 1)).toBe(true);
    expect(Outside.canReturn(first, 2)).toBe(false);

    const returned = Outside.back(first);
    expect(returned.open).toBe(false);
    expect(Outside.canReturn(returned, 1)).toBe(false);

    const second = Outside.go(returned, 20_000);
    expect(second.number).toBe(2);
    expect(Outside.canReturn(second, 1)).toBe(false);
    expect(Outside.overdue(second, 20_000 + 60_000, 60_000)).toBe(true);
    expect(Outside.overdue(second, 19_999, 60_000)).toBe(true);
    expect(Outside.overdue(second, 25_000, 60_000)).toBe(false);

    const orphan = Outside.orphaned(second);
    expect(orphan.open).toBe(false);
    expect(orphan.orphan).toBe(true);
    expect(Outside.canReturnCold(orphan, 2)).toBe(true);
    expect(Outside.canReturnCold(Outside.coldBack(orphan), 2)).toBe(false);

    expect(Outside.lawAVisitIsGivenUpInTime(1, 10_000, 60_000)).toBe(true);
    expect(Outside.lawAReturnIsTakenOnce(1, 10_000)).toBe(true);
    expect(Outside.lawAnOlderVisitIsNeverReturned(2, 1, 15_000)).toBe(true);
    expect(Outside.lawVisitsStayWellFormed(true, 1, false, 10_000)).toBe(true);
  });

  it('retires in-flight reads so stale answers cannot alter state afterward (spec/app/account/outside.md, "Story: Stop waiting for an answer")', () => {
    const retired = Outside.retire({ status: "Loading", ticket: 4 });
    expect(retired).toEqual({ status: "Failed", ticket: 4 });
    expect(Outside.retire({ status: "Loaded", ticket: 4 })).toEqual({ status: "Loaded", ticket: 4 });
    expect(Outside.lawARetiredReadTakesNoAnswer(0)).toBe(true);
    expect(Outside.lawARetiredReadTakesNoAnswer(7)).toBe(true);
    expect(Outside.lawTheAgentStartsNothingAndACardOnlyOpens("ByOwner")).toBe(true);
    expect(Outside.lawTheAgentStartsNothingAndACardOnlyOpens("ByCard")).toBe(true);
    expect(Outside.lawTheAgentStartsNothingAndACardOnlyOpens("ByAgent")).toBe(true);
  });

  it('turns Cloud AI off on a current sign-in billing refusal and gates the funding sheet accordingly (spec/app/account/plan.md, "Story: Add funds when Cloud refuses for billing")', () => {
    expect(Plan.lawARefusalUnderAnEarlierSignInIsRefused("PaymentDeclined", 2)).toBe(true);

    const checking = Plan.reset(Plan.initial, 1, 1_000).state;
    const member = Plan.checked(checking, checking.check.ticket, {
      kind: "Signed",
      tier: "Plus",
      until: 500_000,
      paidTo: 500_000,
      ending: false,
      revision: 1,
      usage: 10,
    }, 1, 2_000).state;
    expect(Plan.aiOn(member)).toBe(true);
    expect(Plan.canOpenFunding(member, 1, "ByOwner")).toBe(false);

    const refused = Plan.billingRefused(member, "AllowanceUsed", 1, 1);
    expect(refused.state.standing).toBe("Declined");
    expect(refused.state.refusal).toBe("AllowanceUsed");
    expect(Plan.aiOn(refused.state)).toBe(false);
    expect(Plan.canOpenFunding(refused.state, 1, "ByAgent")).toBe(false);
    expect(Plan.canOpenFunding(refused.state, 1, "ByCard")).toBe(true);

    const fundingOpen = Plan.openFunding(refused.state, 1, "ByCard");
    expect(fundingOpen.funding).toBe(true);
    expect(Plan.inv(fundingOpen)).toBe(true);

    const closed = Plan.closeFunding(fundingOpen);
    expect(closed.funding).toBe(false);

    const admittedAgain = Plan.checked(fundingOpen, fundingOpen.check.ticket, {
      kind: "Credits",
      tier: "Plus",
      until: 600_000,
      paidTo: 0,
      ending: false,
      revision: 2,
      usage: 10,
    }, 1, 5_000).state;
    expect(Plan.aiOn(admittedAgain)).toBe(true);
    expect(admittedAgain.funding).toBe(false);
    expect(Plan.inv(admittedAgain)).toBe(true);
  });

  it('shows Home AI-off notices once while uncovered and clears dismissal when notice meaning changes (spec/app/account/plan.md, "Story: Be told on Home when AI is off")', () => {
    expect(Plan.lawACoveredHomeShowsNoNotice("Unfunded")).toBe(true);
    expect(Plan.lawACoveredHomeShowsNoNotice("Grace")).toBe(true);

    const checking = Plan.reset(Plan.initial, 1, 1_000).state;
    const unfunded = Plan.checked(checking, checking.check.ticket, {
      kind: "NoPlan",
      tier: "Plus",
      until: 0,
      paidTo: 0,
      ending: false,
      revision: 1,
      usage: 0,
    }, 1, 2_000).state;

    expect(Plan.homeNotice(unfunded)).toBe("NeedsPlan");
    expect(Plan.onHome(unfunded, false)).toBe(true);
    expect(Plan.onHome(unfunded, true)).toBe(false);
    expect(Plan.canDismissHomeNotice(unfunded)).toBe(true);

    const dismissed = Plan.dismissHomeNotice(unfunded);
    expect(Plan.onHome(dismissed, false)).toBe(false);
    expect(Plan.canDismissHomeNotice(dismissed)).toBe(false);
    expect(Plan.inv(dismissed)).toBe(true);

    const grace = Plan.noted("Grace", dismissed);
    expect(Plan.homeNotice(grace)).toBe("KeptOffline");
    expect(grace.dismissed).toBe("NoNotice");
    expect(Plan.onHome(grace, false)).toBe(true);
  });

  it('throttles visible rechecks to one minute while renewing expiring plans in the background (spec/app/account/plan.md, "Story: Keep my plan up to date")', () => {
    expect(Plan.lawAHiddenAlphaIsNotRechecked(100_000, true)).toBe(true);
    expect(Plan.lawAnAnswerRunningOutIsRenewedWhileHidden(100_000)).toBe(true);

    const checking = Plan.reset(Plan.initial, 1, 10_000).state;
    const funded = Plan.checked(checking, checking.check.ticket, {
      kind: "Signed",
      tier: "Pro",
      until: 200_000,
      paidTo: 200_000,
      ending: false,
      revision: 1,
      usage: 0,
    }, 1, 10_000).state;

    expect(Plan.canRecheck(funded, 40_000, 1, true, true)).toBe(false);
    expect(Plan.canRecheck(funded, 10_000 + Plan.recheckGap, 1, true, true)).toBe(true);
    expect(Plan.canRecheck(funded, 10_000 + Plan.recheckGap, 1, false, true)).toBe(false);

    const rechecked = Plan.recheck(funded, 10_000 + Plan.recheckGap, 1, true, true);
    expect(rechecked.state.check.status).toBe("Loading");
    expect(Plan.inv(rechecked.state)).toBe(true);

    expect(Plan.canRenew(funded, 200_000 - Plan.renewMargin - 1, 1)).toBe(false);
    expect(Plan.canRenew(funded, 200_000 - Plan.renewMargin, 1)).toBe(true);
    const renewed = Plan.renew(funded, 200_000 - Plan.renewMargin, 1);
    expect(renewed.state.check.status).toBe("Loading");
    expect(Plan.inv(renewed.state)).toBe(true);
  });

  it('retains offline plan records across same-account restarts and wipes all state on erase (spec/app/account/plan.md, "Story: Keep my plan across a restart and an erase")', () => {
    const checking = Plan.reset(Plan.initial, 1, 10_000).state;
    const member = Plan.checked(checking, checking.check.ticket, {
      kind: "Signed",
      tier: "Plus",
      until: 500_000,
      paidTo: 500_000,
      ending: false,
      revision: 3,
      usage: 42,
    }, 1, 12_000).state;
    expect(member.kept.signIn).toBe(1);

    const sameAccountRestart = Plan.restart(member, 1, 20_000);
    expect(sameAccountRestart.state.standing).toBe("Checking");
    expect(sameAccountRestart.state.kept).toEqual(member.kept);
    expect(sameAccountRestart.state.check.status).toBe("Loading");
    expect(Plan.inv(sameAccountRestart.state)).toBe(true);

    const otherAccountRestart = Plan.restart(member, 2, 20_000);
    expect(otherAccountRestart.state.kept).toEqual(Plan.nobody);

    const erased = Plan.erase(member);
    expect(erased.kept).toEqual(Plan.nobody);
    expect(erased.dismissed).toBe("NoNotice");
    expect(Plan.canChecked(erased, sameAccountRestart.state.check.ticket, 1)).toBe(false);
    expect(Plan.inv(erased)).toBe(true);
  });

  it('requires confirmation before switching between Cloud and own key and waits for active replies (spec/app/account/provider.md, "Story: Choose Cloud or my key")', () => {
    expect(Provider.lawAChangeWaitsForAReplyInFlight("UseText")).toBe(true);
    expect(Provider.lawAChangeWaitsForAReplyInFlight("UseCloud")).toBe(true);

    const asked = Provider.askReport(Provider.initial).state;
    const reported = Provider.reported(asked, asked.report.ticket, true, "CloudAi", true, false, 1);
    expect(Provider.canOffer(reported, "UseText", "ByAgent")).toBe(false);
    expect(Provider.canOffer(reported, "UseText", "ByCard")).toBe(true);

    const offered = Provider.offer(reported, "UseText", "ByCard");
    expect(offered.choice.showing).toBe(true);
    expect(Provider.canChoose(offered, true, "ByOwner", 5_000)).toBe(false);
    expect(Provider.canChoose(offered, false, "ByCard", 5_000)).toBe(false);
    expect(Provider.canChoose(offered, false, "ByOwner", 5_000)).toBe(true);

    const waiting = Provider.choose(offered, false, "ByOwner", 5_000);
    expect(waiting.state.work).toBe("Waiting");
    expect(waiting.out).toEqual([{ tag: "HoldAgent" }]);

    const held = Provider.agentHeld(waiting.state, 6_000);
    expect(held.state.work).toBe("Selecting");
    const selected = Provider.selected(held.state, held.state.ticket, true, 2);
    expect(selected.state.mode).toBe("OwnKey");
    expect(Provider.ownKeyInUse(selected.state)).toBe(true);
    expect(Provider.inv(selected.state)).toBe(true);

    const offeredCloud = Provider.offer(selected.state, "UseCloud", "ByOwner");
    const declined = Provider.decline(offeredCloud);
    expect(declined.choice.showing).toBe(false);
    expect(declined.mode).toBe("OwnKey");
  });

  it('resets provider to undecided and flags interrupted changes on restart, clearing keys on erase (spec/app/account/provider.md, "Story: Restart or erase")', () => {
    const asked = Provider.askReport(Provider.initial).state;
    const reported = Provider.reported(asked, asked.report.ticket, true, "CloudAi", true, true, 1);
    const offered = Provider.offer(reported, "UseText", "ByOwner");
    const waiting = Provider.choose(offered, false, "ByOwner", 3_000).state;

    const restarted = Provider.restart(waiting);
    expect(restarted.state.mode).toBe("Undecided");
    expect(restarted.state.text).toBe(false);
    expect(restarted.state.voice).toBe(false);
    expect(restarted.state.trouble).toBe("Interrupted");
    expect(restarted.state.report.status).toBe("Loading");
    expect(Provider.inv(restarted.state)).toBe(true);

    const erased = Provider.erase(reported);
    expect(erased.mode).toBe("Undecided");
    expect(erased.text).toBe(false);
    expect(erased.voice).toBe(false);
    expect(erased.work).toBe("Resting");
    expect(Provider.inv(erased)).toBe(true);
  });

  it('preserves unknown archive outcomes across app reopen and clears them only on a device reboot (spec/app/account/records.md, "Story: Reopen Alpha during a review")', () => {
    expect(Records.lawAPhoneRestartEndsAnUnknownArchive(1, 2)).toBe(true);

    const opened = Records.opened(Records.initial).state;
    const read = Records.recordsRead(opened, opened.review.ticket, true, 3);
    const archiving = Records.archive(read, read.review.ticket, true, false).state;

    const sameBootReopen = Records.reopened(archiving, false, true);
    expect(sameBootReopen.state.attempt.outcome).toBe("Unknown");
    expect(Records.phoneMustRestart(sameBootReopen.state)).toBe(true);
    expect(sameBootReopen.state.review.status).toBe("Loading");
    const readSameBoot = Records.recordsRead(sameBootReopen.state, sameBootReopen.state.review.ticket, true, 3);
    expect(Records.canArchive(readSameBoot, readSameBoot.review.ticket, true, false)).toBe(false);

    const withBoot = { ...readSameBoot, boot: 10 };
    const sameBootLaunch = Records.launched(withBoot, 10);
    expect(sameBootLaunch.attempt.outcome).toBe("Unknown");

    const rebootedLaunch = Records.launched(withBoot, 11);
    expect(rebootedLaunch.boot).toBe(11);
    expect(rebootedLaunch.attempt.outcome).toBe("Planned");
    expect(Records.inv(rebootedLaunch)).toBe(true);
  });

  it('clears the active sign-in, authority, notices, and in-flight work when Alpha is erased (spec/app/account/session.md, "Story: Erase Alpha")', () => {
    const admitted = Session.admit(Session.initial, 7, "Email", true, false, 1_000).state;
    const held = Session.agentHeld(admitted, 1_500).state;
    const stored = Session.signInStored(held, held.ticket, true, false, 900_000, "https://cloud.example").state;
    expect(stored.account).toBe(7);
    expect(stored.created).toBe(true);

    const erased = Session.erase(stored);
    expect(erased.account).toBe(0);
    expect(erased.authority).toBe("");
    expect(erased.created).toBe(false);
    expect(erased.known).toBe(true);
    expect(erased.work).toBe("Resting");
    expect(Session.onHome(erased)).toBe(false);
    expect(Session.inv(erased)).toBe(true);
  });

  it('offers email before method discovery finishes, blocks agent-initiated opens, and honors offline guards (spec/app/account/signIn.md, "Story: Choose how to sign in")', () => {
    expect(SignIn.lawTheAgentOpensNoSignIn("ByAgent")).toBe(true);
    expect(SignIn.lawEmailIsOfferedBeforeThePhoneAnswers(1)).toBe(true);
    expect(SignIn.lawOfflineOffersNothingThatNeedsCloud("Email", "owner@example.test", 1_000)).toBe(true);

    expect(SignIn.canBegin(SignIn.initial, "ByAgent")).toBe(false);
    const opened = SignIn.begin(SignIn.initial, "ByOwner");
    expect(opened.state.step).toBe("Choose");
    expect(SignIn.offered(opened.state, "Email")).toBe(true);
    expect(SignIn.offered(opened.state, "Google")).toBe(false);
    expect(SignIn.offered(opened.state, "Phone")).toBe(false);

    const ready = SignIn.methods(opened.state, opened.state.readiness.ticket, true, true, true);
    expect(SignIn.offered(ready, "Google")).toBe(true);
    expect(SignIn.offered(ready, "Phone")).toBe(true);
    expect(SignIn.canSendCode(ready, "Email", "owner@example.test", 5_000, false)).toBe(false);
    expect(SignIn.canSendCode(ready, "Email", "owner@example.test", 5_000, true)).toBe(true);

    const sending = SignIn.sendCode(ready, "Email", "owner@example.test", 5_000, true).state;
    const atCode = SignIn.sent(sending, sending.ticket, true, 5_500);
    expect(atCode.step).toBe("Code");
    expect(SignIn.inv(atCode)).toBe(true);
  });

  it('grants a fresh ten-minute window for TOTP or SMS second checks and returns to Choose on expiry (spec/app/account/signIn.md, "Story: Pass a second check")', () => {
    expect(SignIn.lawASecondCheckHasItsOwnTenMinutes(10_000)).toBe(true);

    const verifying = {
      ...SignIn.initial,
      step: "Code" as const,
      work: "Verifying" as const,
      ticket: 3,
      attempt: 1,
      address: "owner@example.test",
      expiresAt: 10_005,
    };

    const totpStep = SignIn.verified(verifying, 3, "NeedsSecond", 0, "Totp", true, 10_000).state;
    expect(totpStep.step).toBe("Second");
    expect(totpStep.factor).toBe("Totp");
    expect(totpStep.expiresAt).toBe(10_000 + SignIn.secondLife);
    expect(SignIn.inv(totpStep)).toBe(true);

    const smsStep = SignIn.verified(verifying, 3, "NeedsSecond", 0, "Sms", true, 10_000).state;
    expect(smsStep.step).toBe("Second");
    expect(smsStep.factor).toBe("Sms");
    expect(SignIn.canCancel(smsStep)).toBe(true);

    expect(SignIn.canExpire(totpStep, totpStep.expiresAt - 1)).toBe(false);
    expect(SignIn.canExpire(totpStep, totpStep.expiresAt)).toBe(true);
    const expired = SignIn.expire(totpStep, totpStep.expiresAt);
    expect(expired.step).toBe("Choose");
    expect(expired.trouble).toBe("TooLate");
    expect(SignIn.inv(expired)).toBe(true);
  });
});
