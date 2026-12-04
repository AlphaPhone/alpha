import { describe, expect, it } from "vitest";
import * as Mailbox from "../gen/app__inbox.ts";
import * as Access from "../gen/app__inbox__access.ts";
import * as Drafts from "../gen/app__inbox__drafts.ts";
import * as Letter from "../gen/app__inbox__letter.ts";
import * as Sending from "../gen/app__inbox__sending.ts";
import * as Shelf from "../gen/app__inbox__shelf.ts";

const FULL_GRANT: Access.Grant = { read: true, send: true, modify: true };
const READ_ONLY_GRANT: Access.Grant = { read: true, send: false, modify: false };
const ACCOUNT_ONE: Access.Access = { account: 1, grant: FULL_GRANT };
const DEFAULT_POLICY: Letter.Policy = { files: 5, mib: 25 };

describe("Inbox story specifications", () => {
  it('enforces read prerequisite, separate send and change consents, and account scoping (spec/app/inbox/access.md, "Story: Do only what the grant allows")', () => {
    const deeds: readonly Access.Deed[] = ["Reading", "Sending", "Changing"];
    const grants: readonly Access.Grant[] = [
      Access.noAccess,
      READ_ONLY_GRANT,
      { read: false, send: true, modify: true },
      { read: true, send: true, modify: false },
      { read: true, send: false, modify: true },
      FULL_GRANT,
    ];
    for (const deed of deeds) {
      expect(Access.lawNoAccessAllowsNothing(deed)).toBe(true);
      for (const grant of grants) {
        expect(Access.lawEveryDeedNeedsReading(grant, deed)).toBe(true);
        expect(Access.lawSendingAndChangingAreSeparate(grant)).toBe(true);
        expect(Access.lawAGrantIsNotLentToAnotherAccount({ account: 1, grant }, 2, deed)).toBe(true);
      }
    }
    expect(Access.allows({ read: false, send: true, modify: true }, "Sending")).toBe(false);
    expect(Access.allowsFor({ account: 1, grant: READ_ONLY_GRANT }, 1, "Reading")).toBe(true);
    expect(Access.allowsFor({ account: 1, grant: READ_ONLY_GRANT }, 1, "Sending")).toBe(false);
    expect(Access.allowsFor(ACCOUNT_ONE, 2, "Reading")).toBe(false);
  });

  it('distinguishes Owner, Agent, and World actors on inbox operation guards (spec/app/inbox/access.md, "Story: Tell who acts")', () => {
    const readyLetter: Letter.Letter = {
      ...Letter.blank,
      id: 1,
      account: 1,
      recipients: 1,
      revision: 1,
    };
    const proposed = Sending.prepare(Sending.initial, "Send", ACCOUNT_ONE, readyLetter, true, false, "Agent");
    expect(Sending.canConfirm(proposed, 1, ACCOUNT_ONE, 1_000, "Agent")).toBe(false);
    expect(Sending.canConfirm(proposed, 1, ACCOUNT_ONE, 1_000, "World")).toBe(false);
    expect(Sending.canConfirm(proposed, 1, ACCOUNT_ONE, 1_000, "Owner")).toBe(true);

    const recorded = Sending.confirm(proposed, 1, ACCOUNT_ONE, 1_000, "Owner").state;
    const dispatched = Sending.dispatchNow(recorded, ACCOUNT_ONE, 1, true, 1_500).state;
    const unknownOutcome = Sending.replyLost(dispatched, dispatched.attempt.id).state;
    expect(Sending.canReconciledDraft(unknownOutcome, "Send", 1, unknownOutcome.attempt.id, "Owner")).toBe(false);
    expect(Sending.canReconciledDraft(unknownOutcome, "Send", 1, unknownOutcome.attempt.id, "Agent")).toBe(false);
    expect(Sending.canReconciledDraft(unknownOutcome, "Send", 1, unknownOutcome.attempt.id, "World")).toBe(true);
  });

  it('checks an unknown send receipt once and updates or clears the draft based on receipt outcome (spec/app/inbox/drafts.md, "Story: Find out whether a send went")', () => {
    const composed = Drafts.compose(Drafts.initial, "Fresh", 1, 0, false, true, 0, 0, true, DEFAULT_POLICY);
    const withRecipient = Drafts.addRecipient(composed, 1_000, composed.letter.id, true);
    const handed = Drafts.handedOver(withRecipient, withRecipient.letter.id, 1, "ToSend").state;
    const flushedHand = Drafts.written(handed, handed.write.ticket, true, false).state;
    const doubted = Drafts.ended(flushedHand, flushedHand.letter.id, 1, "Unknown", flushedHand.letter.revision, 0).state;
    const settledDoubt = Drafts.written(doubted, doubted.write.ticket, true, false).state;
    expect(settledDoubt.letter.doubt).toEqual({ attempt: 1, revision: flushedHand.letter.revision });

    expect(Drafts.canCheckSent(settledDoubt, settledDoubt.letter.id, { account: 2, grant: FULL_GRANT })).toBe(false);
    expect(Drafts.canCheckSent(settledDoubt, settledDoubt.letter.id, { account: 1, grant: READ_ONLY_GRANT })).toBe(true);

    const checking = Drafts.checkSent(settledDoubt, settledDoubt.letter.id, { account: 1, grant: READ_ONLY_GRANT });
    expect(checking.out).toEqual([{
      tag: "ReadSent",
      ticket: checking.state.check.ticket,
      draft: settledDoubt.letter.id,
      account: 1,
      attempt: 1,
    }]);
    expect(Drafts.canCheckSent(checking.state, settledDoubt.letter.id, ACCOUNT_ONE)).toBe(false);

    const rejected = Drafts.checkedSent(checking.state, checking.state.check.ticket, true, false).state;
    expect(rejected.letter.doubt).toEqual(Letter.noDoubt);
    expect(Drafts.canCheckSent(rejected, settledDoubt.letter.id, ACCOUNT_ONE)).toBe(false);

    const confirmed = Drafts.checkedSent(checking.state, checking.state.check.ticket, true, true).state;
    expect(confirmed.open).toBe(false);
    expect(Drafts.inv(confirmed)).toBe(true);
  });

  it('adopts earlier Alpha drafts onto the shelf and preserves send-status safety for unsettled records (spec/app/inbox/drafts.md, "Story: Keep the drafts the earlier Alpha kept")', () => {
    expect(Drafts.lawWhatMayHaveLeftIsNeverCalledUnsent("Dispatching", "OutcomeUnknown", true)).toBe(true);
    expect(Drafts.lawAnUnsettledRecordStaysUntilItsDraftCarriesIt("Dispatching", "OutcomeUnknown", true)).toBe(true);
    expect(Drafts.beforeOf("Reviewing", "Prepared", false)).toBe("NotSent");
    expect(Drafts.beforeOf("Observed", "Succeeded", true)).toBe("SentAsIs");
    expect(Drafts.beforeOf("Observed", "Succeeded", false)).toBe("SentEarlier");
    expect(Drafts.beforeOf("Dispatching", "OutcomeUnknown", true)).toBe("MaybeSent");
    expect(Drafts.recordCleared("Dispatching", "OutcomeUnknown", true, false)).toBe(false);
    expect(Drafts.recordCleared("Dispatching", "OutcomeUnknown", true, true)).toBe(true);

    expect(Drafts.canAdopt(Drafts.initial, 1, "Fresh", 1, 0, 0, 0, false, 7, "MaybeSent")).toBe(true);
    const adopted = Drafts.adopt(Drafts.initial, 1, "Fresh", 1, 0, 0, 0, false, 7, "MaybeSent");
    expect(adopted.state.shelf.shelved).toHaveLength(1);
    const draftId = adopted.state.shelf.shelved[0];
    const keptLetter = Shelf.held(adopted.state.shelf, draftId);
    expect(Letter.mayHaveGone(keptLetter)).toBe(true);
    expect(Drafts.inv(adopted.state)).toBe(true);
  });

  it('advances selection revisions on choose, unchoose, and select-all only against a fresh list (spec/app/inbox/index.md, "Story: Choose messages")', () => {
    const signedIn = Mailbox.sessionChanged(Mailbox.initial, true).state;
    const connected = Mailbox.accountsAnswered(signedIn, signedIn.accounts.ticket, true, [
      { account: 1, credential: 10, grant: FULL_GRANT },
    ]).state;
    const listed = Mailbox.listed(connected, connected.list.ticket, true, "Fine", 2, 0, false, false, 2, 5_000).state;

    expect(Mailbox.canChoose(listed, 101)).toBe(true);
    const oneChosen = Mailbox.choose(listed, 101);
    expect(oneChosen.chosen).toContain(101);
    expect(oneChosen.revision).toBe(listed.revision + 1);

    expect(Mailbox.canChooseAll(oneChosen, [101])).toBe(false);
    expect(Mailbox.canChooseAll(oneChosen, [101, 102])).toBe(true);
    const allChosen = Mailbox.chooseAll(oneChosen, [101, 102]);
    expect(allChosen.chosen).toEqual([101, 102]);
    expect(allChosen.revision).toBe(oneChosen.revision + 1);

    const unchecked = Mailbox.unchoose(allChosen, 101);
    expect(unchecked.chosen).toEqual([102]);
    expect(unchecked.revision).toBe(allChosen.revision + 1);
    expect(Mailbox.inv(unchecked)).toBe(true);
  });

  it('reports accurate Home attention across signed-out, unconnected, fresh, stale, and unavailable states (spec/app/inbox/index.md, "Story: Tell Home what needs attention")', () => {
    expect(Mailbox.attention(Mailbox.initial)).toEqual({ standing: "SignedOut", unread: 0, more: false, at: 0 });

    const signedIn = Mailbox.sessionChanged(Mailbox.initial, true).state;
    expect(Mailbox.attention(signedIn).standing).toBe("Checking");

    const noAccounts = Mailbox.accountsAnswered(signedIn, signedIn.accounts.ticket, true, []).state;
    expect(Mailbox.attention(noAccounts).standing).toBe("NotConnected");

    const withAccount = Mailbox.accountsAnswered(signedIn, signedIn.accounts.ticket, true, [
      { account: 1, credential: 1, grant: FULL_GRANT },
    ]).state;
    const freshList = Mailbox.listed(withAccount, withAccount.list.ticket, true, "Fine", 5, 1, false, false, 3, 9_000).state;
    expect(Mailbox.attention(freshList)).toEqual({ standing: "Ready", unread: 3, more: true, at: 9_000 });

    const failedRefresh = Mailbox.listed(
      Mailbox.refresh(freshList).state,
      freshList.list.ticket + 1,
      false,
      "Offline",
      0,
      0,
      false,
      false,
      0,
      10_000,
    ).state;
    expect(Mailbox.attention(failedRefresh)).toEqual({ standing: "Stale", unread: 3, more: true, at: 9_000 });

    const firstFailed = Mailbox.listed(withAccount, withAccount.list.ticket, false, "Unreachable", 0, 0, false, false, 0, 9_000).state;
    expect(Mailbox.attention(firstFailed).standing).toBe("Unavailable");
    expect(Mailbox.inv(failedRefresh)).toBe(true);
  });

  it('increments revision on every draft edit without altering attachments and restricts From-account moves to fresh unsynced drafts (spec/app/inbox/letter.md, "Story: Change a draft")', () => {
    expect(Letter.lawEveryEditIsANewRevision(1, 0)).toBe(true);
    expect(Letter.lawTextAddsNoAttachment(2, 4)).toBe(true);
    expect(Letter.lawRepliesForwardsAndGmailDraftsKeepTheirAccount("Reply", 0)).toBe(true);
    expect(Letter.lawRepliesForwardsAndGmailDraftsKeepTheirAccount("Forward", 0)).toBe(true);
    expect(Letter.lawRepliesForwardsAndGmailDraftsKeepTheirAccount("Fresh", 9)).toBe(true);

    const fresh = Letter.begin(1, 1, "Fresh", 1, 0, false, 0, 0, true, DEFAULT_POLICY);
    expect(Letter.canMove(fresh)).toBe(true);
    const moved = Letter.movedTo(fresh, 2);
    expect(moved.account).toBe(2);
    expect(moved.revision).toBe(fresh.revision + 1);

    const edited = Letter.edited(moved);
    expect(edited.revision).toBe(moved.revision + 1);
    expect(edited.attachments).toBe(moved.attachments);
  });

  it('keeps edited sent drafts marked rather than forgetting them and resolves send doubts cleanly (spec/app/inbox/letter.md, "Story: Know what was sent")', () => {
    expect(Letter.lawAnEditedDraftIsNotForgotten(2)).toBe(true);
    expect(Letter.lawAFoundSendChangesTheDraft(3, 1)).toBe(true);
    expect(Letter.lawOnlyAnEarlierDraftKnownUnsentIsFreeToSend("Fresh", 0, "NotSent")).toBe(true);
    expect(Letter.lawOnlyAnEarlierDraftKnownUnsentIsFreeToSend("Fresh", 0, "MaybeSent")).toBe(true);

    const draft: Letter.Letter = { ...Letter.blank, id: 1, account: 1, revision: 2 };
    expect(Letter.forgettable(draft, 2)).toBe(true);
    const editedAfterSend = Letter.edited(draft);
    expect(Letter.forgettable(editedAfterSend, 2)).toBe(false);

    const sent = Letter.markedSent(editedAfterSend, 2);
    expect(sent.sent).toBe(2);
    expect(Letter.mayHaveGone(sent)).toBe(true);

    const inDoubt = Letter.doubted(draft, 5, 2);
    expect(Letter.mayHaveGone(inDoubt)).toBe(true);
    const clearedUnsent = Letter.notSent(inDoubt);
    expect(Letter.mayHaveGone(clearedUnsent)).toBe(false);
    const confirmedFound = Letter.foundSent(inDoubt);
    expect(confirmedFound.sent).toBe(2);
    expect(confirmedFound.revision).toBe(3);
  });

  it('forgets reviews and marks in-flight sends unknown on restart while withdrawing recorded sends on session change (spec/app/inbox/sending.md, "Story: Start over")', () => {
    const letter: Letter.Letter = { ...Letter.blank, id: 1, account: 1, recipients: 1, revision: 1 };
    const prepared = Sending.prepare(Sending.initial, "Send", ACCOUNT_ONE, letter, true, false, "Owner");
    const confirmed = Sending.confirm(prepared, 1, ACCOUNT_ONE, 1_000, "Owner").state;
    expect(confirmed.attempt.outcome).toBe("Recorded");

    const switchedWhileRecorded = Sending.sessionChanged(confirmed);
    expect(switchedWhileRecorded.session).toBe(confirmed.session + 1);
    expect(switchedWhileRecorded.withdrawn).toBe(true);
    expect(switchedWhileRecorded.review.showing).toBe(false);
    expect(Sending.inv(switchedWhileRecorded)).toBe(true);

    const dispatched = Sending.dispatchNow(confirmed, ACCOUNT_ONE, 1, true, 1_500).state;
    expect(dispatched.attempt.outcome).toBe("Sent");
    const restarted = Sending.restart(dispatched);
    expect(restarted.state.review.showing).toBe(false);
    expect(restarted.state.attempt.outcome).toBe("Unknown");
    expect(Sending.inv(restarted.state)).toBe(true);
  });

  it('preserves whole shelved drafts by id up to the shelf capacity and clears them on session change (spec/app/inbox/shelf.md, "Story: Keep drafts set aside")', () => {
    expect(Shelf.lawADraftComesBackAsSetAside(2)).toBe(true);

    const first: Letter.Letter = { ...Letter.blank, id: 1, account: 1, recipients: 1, revision: 2 };
    const second: Letter.Letter = { ...Letter.blank, id: 2, account: 2, recipients: 2, invalid: 1, revision: 1 };
    expect(Shelf.whole(first)).toBe(true);
    expect(Shelf.whole({ ...first, id: 0 })).toBe(false);
    expect(Shelf.whole({ ...first, invalid: 2 })).toBe(false);

    const placedOne = Shelf.place(Shelf.initial, first);
    const placedTwo = Shelf.place(placedOne, second);
    expect(placedTwo.shelved).toEqual([1, 2]);
    expect(Shelf.held(placedTwo, 1)).toEqual(first);

    const amended = Shelf.amend(placedTwo, { ...first, sent: 2 });
    expect(Shelf.held(amended, 1).sent).toBe(2);

    const taken = Shelf.take(amended, 1);
    expect(taken.shelved).toEqual([2]);

    const nextSession = Shelf.sessionChanged(taken);
    expect(nextSession.shelved).toEqual([]);
    expect(nextSession.letters).toEqual({});
    expect(Shelf.room).toBe(50);
    expect(Shelf.inv(nextSession)).toBe(true);
  });
});
