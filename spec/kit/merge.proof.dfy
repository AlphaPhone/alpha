lemma {:induction false} CountedKeepsSuffix(xs: seq<string>, drop: int)
  ensures Std.Collections.Seq.FoldLeft((acc: Counted, id: string) => Counted((acc.at + 1), (if (acc.at >= drop) then (acc.ids + [id]) else acc.ids)), Counted(0, []), xs)
    == Counted(|xs|, if drop <= 0 then xs else if drop >= |xs| then [] else xs[drop..])
  decreases |xs|
{
  hide *;
  reveal Std.Collections.Seq.FoldLeft;
  var step := (acc: Counted, id: string) => Counted((acc.at + 1), (if (acc.at >= drop) then (acc.ids + [id]) else acc.ids));
  if |xs| > 0 {
    var prefix := xs[..|xs| - 1];
    var last := xs[|xs| - 1];
    assert prefix + [last] == xs;
    CountedKeepsSuffix(prefix, drop);
    ProofLib.FoldLeftAppend(step, Counted(0, []), prefix, last);
    if 0 < drop < |xs| {
      assert xs[drop..] == prefix[drop..] + [last];
    }
  }
}

lemma RememberedFilter(mine: seq<string>, theirs: seq<string>)
  ensures lawRememberedIsBoundedAndUnique(mine, theirs) ==
    (|remembered(mine, theirs)| <= maxTombstones &&
      (forall id :: id in remembered(mine, theirs) ==> |ProofLib.Filter((other: string) => (other == id), remembered(mine, theirs))| == 1))
{
}

lemma lawRememberedIsBoundedAndUnique_ensures(mine: seq<string>, theirs: seq<string>)
  ensures (lawRememberedIsBoundedAndUnique(mine, theirs) == true)
{
  var step := (acc: seq<string>, id: string) => (if (id in acc) then acc else (acc + [id]));
  var empty: seq<string> := [];
  var once := Std.Collections.Seq.FoldLeft(step, empty, mine + theirs);
  ProofLib.FoldLeftDedupDistinct(step, empty, mine + theirs);
  var drop := |once| - maxTombstones;
  CountedKeepsSuffix(once, drop);
  var ids := remembered(mine, theirs);
  var start := if drop < 0 then 0 else drop;
  assert ids == once[start..];
  forall i, j | 0 <= i < j < |ids| ensures ids[i] != ids[j] {
    assert ids[i] == once[start + i] && ids[j] == once[start + j];
  }
  forall id | id in ids ensures |ProofLib.Filter((other: string) => (other == id), ids)| == 1 {
    ProofLib.FilterDistinctCountOne((other: string) => (other == id), ids, id);
  }
  RememberedFilter(mine, theirs);
}
