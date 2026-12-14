lemma lawConfirmedUnreadSurvivesReopening_ensures(s: Marking, access: app__inbox__access_Access)
  ensures (lawConfirmedUnreadSurvivesReopening(s, access) == true)
{
  if s.unread && inFlight(s) {
    var done := kit__attempt_conclude(s.attempt, true, true);
    var after := concluding(done, s);
    assert done.outcome.Confirmed?;
    assert after.opened_ == s.opened_ + ProofLib.Filter((set_x: int) => !(set_x in s.opened_), [s.message]);
    ProofLib.FilterMember((set_x: int) => !(set_x in s.opened_), [s.message], s.message);
    assert s.message in after.opened_;
    assert !canOpenedUnread(after, access, s.account, s.message);
  }
}

lemma lawRefreshLeavesOtherMarksAlone_ensures(s: Marking, messages: seq<int>, message: int)
  ensures (lawRefreshLeavesOtherMarksAlone(s, messages, message) == true)
{
  assert refreshed(s, messages, World).doubtful == ProofLib.Filter((set_x: int) => !(set_x in messages), s.doubtful);
  ProofLib.FilterMember((set_x: int) => !(set_x in messages), s.doubtful, message);
}
