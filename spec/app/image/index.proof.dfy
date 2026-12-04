lemma lawAnAdmittedProductionStageWasReviewed_ensures(s: Stage)
  ensures (lawAnAdmittedProductionStageWasReviewed(s) == true)
{
  if stageAdmitted(s) && s.mode.Production? {
    StageProblemsEmpty(s);
    ReviewProblemsEmpty(s);
  }
}

lemma lawAnAdmittedListenerImageIsAQualifiedPixel_ensures(s: Stage)
  ensures (lawAnAdmittedListenerImageIsAQualifiedPixel(s) == true)
{
  if stageAdmitted(s) && listenerImage(s) {
    StageProblemsEmpty(s);
    ListenerProblemsEmpty(s);
  }
}

lemma FilterAllEmpty(p: StageProblem -> bool, xs: seq<StageProblem>)
  requires |ProofLib.Filter(p, xs)| == 0
  requires forall x :: x in xs ==> p(x)
  ensures xs == []
{
  if |xs| > 0 {
    ProofLib.FilterMember(p, xs, xs[0]);
  }
}

lemma StageProblemsParts(s: Stage)
  requires stageAdmitted(s)
  ensures reviewProblems(s) == []
  ensures ProofLib.Filter((set_x: StageProblem) => !((set_x in reviewProblems(s))), listenerProblems(s)) == []
{
}

lemma StageProblemsEmpty(s: Stage)
  requires stageAdmitted(s)
  ensures reviewProblems(s) == []
  ensures listenerProblems(s) == []
{
  StageProblemsParts(s);
  reveal Std.Collections.Seq.Filter();
  FilterAllEmpty((set_x: StageProblem) => !((set_x in reviewProblems(s))), listenerProblems(s));
}

lemma ReviewProblemsParts(s: Stage)
  requires reviewProblems(s) == []
  ensures problemIf((reviewedStage(s) && !(s.descriptorReviewed)), StageProblem.NoReviewedDescriptor) == []
  ensures ProofLib.Filter((set_x: StageProblem) => !((set_x in problemIf((reviewedStage(s) && !(s.descriptorReviewed)), StageProblem.NoReviewedDescriptor))), problemIf((reviewedStage(s) && !(s.productComplete)), StageProblem.ProductIncomplete)) == []
{
}

lemma ReviewProblemsEmpty(s: Stage)
  requires reviewProblems(s) == []
  requires reviewedStage(s)
  ensures s.descriptorReviewed && s.productComplete
{
  ReviewProblemsParts(s);
  FilterAllEmpty((set_x: StageProblem) => !((set_x in problemIf((reviewedStage(s) && !(s.descriptorReviewed)), StageProblem.NoReviewedDescriptor))), problemIf((reviewedStage(s) && !(s.productComplete)), StageProblem.ProductIncomplete));
}

lemma ListenerProblemsParts(s: Stage)
  requires listenerProblems(s) == []
  ensures problemIf((listenerImage(s) && (!s.target.Pixel10a?)), StageProblem.ListenerImageOffThePixel) == []
  ensures ProofLib.Filter((set_x: StageProblem) => !((set_x in problemIf((listenerImage(s) && (!s.target.Pixel10a?)), StageProblem.ListenerImageOffThePixel))), problemIf((listenerImage(s) && !((((s.listener && s.qualified) && s.speechPinned) && carriesListenerPatches(s)))), StageProblem.ListenerImageIncomplete)) == []
{
}

lemma ListenerProblemsEmpty(s: Stage)
  requires listenerProblems(s) == []
  requires listenerImage(s)
  ensures s.target.Pixel10a? && s.qualified && s.speechPinned && carriesListenerPatches(s)
{
  ListenerProblemsParts(s);
  FilterAllEmpty((set_x: StageProblem) => !((set_x in problemIf((listenerImage(s) && (!s.target.Pixel10a?)), StageProblem.ListenerImageOffThePixel))), problemIf((listenerImage(s) && !((((s.listener && s.qualified) && s.speechPinned) && carriesListenerPatches(s)))), StageProblem.ListenerImageIncomplete));
}

lemma RequestedOfHolds(l: StagedLauncher, protection: Protection, r: Requested)
  requires r in l.requested && r.protection == protection
  ensures r.name in requestedOf(l, protection)
  decreases |l.requested|
{
  reveal Std.Collections.Seq.Filter();
  var rest := l.(requested := l.requested[1..]);
  assert l.requested == [l.requested[0]] + rest.requested;
  if l.requested[0] == r {
    assert requestedOf(l, protection)[0] == r.name;
  } else {
    assert r in rest.requested;
    RequestedOfHolds(rest, protection, r);
    var j :| 0 <= j < |requestedOf(rest, protection)| && requestedOf(rest, protection)[j] == r.name;
    if l.requested[0].protection == protection {
      assert requestedOf(l, protection)[j + 1] == r.name;
    } else {
      assert requestedOf(l, protection)[j] == r.name;
    }
  }
}

lemma lawAnAdmittedLauncherHoldsEverythingItAsksFor_ensures(l: StagedLauncher)
  ensures (lawAnAdmittedLauncherHoldsEverythingItAsksFor(l) == true)
{
  if launcherAdmitted(l) {
    forall r | r in l.requested
      ensures (!(r.protection.PrivilegedPermission?) || (r.name in l.allowList))
      ensures (!(r.protection.DangerousPermission?) || (r.name in l.grants))
      ensures (!(r.protection.AppOpPermission?) || (!appOpWay(r.name).NoWay?))
    {
      RequestedOfHolds(l, r.protection, r);
    }
  }
}
