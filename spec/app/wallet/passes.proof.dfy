// spec/app/wallet/passes.md, "Valid passes with unique IDs and no raw payment card data are added and persisted; raw PAN entries are rejected without changing stored passes"
// spec/app/wallet/passes.md, "Pinning applies to active passes; archiving unpins the pass; deleting cleans up selection, brightness, and NFC"

lemma UniqueIdsFilter(items: seq<PassSummary>)
  ensures allUniqueIds(items) == !(exists p :: p in items && !(|ProofLib.Filter((q: PassSummary) => (q.id == p.id), items)| == 1))
{
}

lemma UniqueIdsDistinct(items: seq<PassSummary>)
  ensures allUniqueIds(items) <==> ProofLib.DistinctBy(items, (x: PassSummary) => x.id)
{
  UniqueIdsFilter(items);
  if allUniqueIds(items) {
    forall i, j | 0 <= i < |items| && 0 <= j < |items| && i != j
      ensures items[i].id != items[j].id
    {
      var p := items[i];
      assert p in items;
      ProofLib.FilterCountOneIffUnique((q: PassSummary) => (q.id == p.id), items, (x: PassSummary) => x.id, i);
    }
  }
  if ProofLib.DistinctBy(items, (x: PassSummary) => x.id) {
    forall p | p in items
      ensures |ProofLib.Filter((q: PassSummary) => (q.id == p.id), items)| == 1
    {
      var i :| 0 <= i < |items| && items[i] == p;
      ProofLib.FilterCountOneIffUnique((q: PassSummary) => (q.id == p.id), items, (x: PassSummary) => x.id, i);
    }
  }
}

lemma ReplaceShape(items: seq<PassSummary>, id: string, pinned: bool, archived: bool)
  ensures |replacePass(items, id, pinned, archived)| == |items|
  ensures forall j :: 0 <= j < |items| ==> replacePass(items, id, pinned, archived)[j] == (if (items[j].id == id) then items[j].(pinned := pinned, archived := archived) else items[j])
  decreases |items|
{
  if |items| > 0 {
    var front := items[..|items| - 1];
    var last := items[|items| - 1];
    assert items == front + [last];
    ProofLib.FoldLeftAppend((acc: seq<PassSummary>, p: PassSummary) => (acc + [(if (p.id == id) then p.(pinned := pinned, archived := archived) else p)]), [], front, last);
    ReplaceShape(front, id, pinned, archived);
  }
}

lemma ReplaceKeepsValid(s: Passes, id: string, pinned: bool, archived: bool)
  requires inv(s) && !(pinned && archived)
  ensures alwaysNoRawPanStored(s.(items := replacePass(s.items, id, pinned, archived)))
  ensures alwaysValidPassesOnly(s.(items := replacePass(s.items, id, pinned, archived)))
  ensures alwaysArchivedNeverPinned(s.(items := replacePass(s.items, id, pinned, archived)))
{
  var r := replacePass(s.items, id, pinned, archived);
  ReplaceShape(s.items, id, pinned, archived);
  forall p | p in r
    ensures validPass(p)
  {
    var j :| 0 <= j < |r| && r[j] == p;
    assert s.items[j] in s.items;
  }
}

lemma ReplaceKeepsSelected(s: Passes, id: string, pinned: bool, archived: bool)
  requires inv(s)
  ensures alwaysSelectedExists(s.(items := replacePass(s.items, id, pinned, archived)))
  ensures alwaysNfcOnlyForSelectedNfcPass(s.(items := replacePass(s.items, id, pinned, archived)))
{
  var r := replacePass(s.items, id, pinned, archived);
  ReplaceShape(s.items, id, pinned, archived);
  if s.selected != "" {
    var q :| q in s.items && q.id == s.selected && (!s.nfc.NfcIdle? ==> q.hasNfc);
    var j :| 0 <= j < |s.items| && s.items[j] == q;
    assert r[j] in r;
  }
}

lemma ReplaceKeepsUnique(s: Passes, id: string, pinned: bool, archived: bool)
  requires inv(s)
  ensures alwaysUniquePassIds(s.(items := replacePass(s.items, id, pinned, archived)))
{
  var r := replacePass(s.items, id, pinned, archived);
  ReplaceShape(s.items, id, pinned, archived);
  UniqueIdsDistinct(s.items);
  UniqueIdsDistinct(r);
}

lemma AddKeepsUnique(items: seq<PassSummary>, pass: PassSummary)
  requires allUniqueIds(items) && !hasId(items, pass.id)
  ensures allUniqueIds(items + [pass])
{
  UniqueIdsDistinct(items);
  UniqueIdsDistinct(items + [pass]);
  ProofLib.DistinctByConcat(items, [pass], (x: PassSummary) => x.id);
}

lemma DeleteFilter(s: Passes, id: string)
  ensures deletePass(s, id).state.items == ProofLib.Filter((p: PassSummary) => (p.id != id), s.items)
{
}

lemma addPass_ensures(s: Passes, pass: PassSummary, fromImport: bool)
  ensures (inv(s) ==> canAddPass(s, pass, fromImport) ==> alwaysNoRawPanStored(addPass(s, pass, fromImport).state))
  ensures (inv(s) ==> canAddPass(s, pass, fromImport) ==> alwaysValidPassesOnly(addPass(s, pass, fromImport).state))
  ensures (inv(s) ==> canAddPass(s, pass, fromImport) ==> alwaysUniquePassIds(addPass(s, pass, fromImport).state))
  ensures (inv(s) ==> canAddPass(s, pass, fromImport) ==> alwaysSelectedExists(addPass(s, pass, fromImport).state))
  ensures (inv(s) ==> canAddPass(s, pass, fromImport) ==> alwaysBrightnessOnlyWhenSelected(addPass(s, pass, fromImport).state))
  ensures (inv(s) ==> canAddPass(s, pass, fromImport) ==> alwaysNfcOnlyForSelectedNfcPass(addPass(s, pass, fromImport).state))
  ensures (inv(s) ==> canAddPass(s, pass, fromImport) ==> alwaysArchivedNeverPinned(addPass(s, pass, fromImport).state))
  ensures (inv(s) ==> canAddPass(s, pass, fromImport) ==> stepOnlyAKeptChangeIsTold(s, "addPass", addPass(s, pass, fromImport).state))
  ensures (inv(s) ==> canAddPass(s, pass, fromImport) ==> stepBankLinkOpensOnlyBankLinks(s, "addPass", addPass(s, pass, fromImport).state, addPass(s, pass, fromImport).out))
{
  if inv(s) && canAddPass(s, pass, fromImport) {
    AddKeepsUnique(s.items, pass);
  }
}

lemma pinPass_ensures(s: Passes, id: string, pinned: bool)
  ensures (inv(s) ==> canPinPass(s, id, pinned) ==> alwaysNoRawPanStored(pinPass(s, id, pinned).state))
  ensures (inv(s) ==> canPinPass(s, id, pinned) ==> alwaysValidPassesOnly(pinPass(s, id, pinned).state))
  ensures (inv(s) ==> canPinPass(s, id, pinned) ==> alwaysUniquePassIds(pinPass(s, id, pinned).state))
  ensures (inv(s) ==> canPinPass(s, id, pinned) ==> alwaysSelectedExists(pinPass(s, id, pinned).state))
  ensures (inv(s) ==> canPinPass(s, id, pinned) ==> alwaysBrightnessOnlyWhenSelected(pinPass(s, id, pinned).state))
  ensures (inv(s) ==> canPinPass(s, id, pinned) ==> alwaysNfcOnlyForSelectedNfcPass(pinPass(s, id, pinned).state))
  ensures (inv(s) ==> canPinPass(s, id, pinned) ==> alwaysArchivedNeverPinned(pinPass(s, id, pinned).state))
  ensures (inv(s) ==> canPinPass(s, id, pinned) ==> stepOnlyAKeptChangeIsTold(s, "pinPass", pinPass(s, id, pinned).state))
  ensures (inv(s) ==> canPinPass(s, id, pinned) ==> stepBankLinkOpensOnlyBankLinks(s, "pinPass", pinPass(s, id, pinned).state, pinPass(s, id, pinned).out))
{
  if inv(s) && canPinPass(s, id, pinned) {
    ReplaceKeepsValid(s, id, pinned, false);
    ReplaceKeepsSelected(s, id, pinned, false);
    ReplaceKeepsUnique(s, id, pinned, false);
  }
}

lemma archivePass_ensures(s: Passes, id: string, archived: bool)
  ensures (inv(s) ==> canArchivePass(s, id, archived) ==> alwaysNoRawPanStored(archivePass(s, id, archived).state))
  ensures (inv(s) ==> canArchivePass(s, id, archived) ==> alwaysValidPassesOnly(archivePass(s, id, archived).state))
  ensures (inv(s) ==> canArchivePass(s, id, archived) ==> alwaysUniquePassIds(archivePass(s, id, archived).state))
  ensures (inv(s) ==> canArchivePass(s, id, archived) ==> alwaysSelectedExists(archivePass(s, id, archived).state))
  ensures (inv(s) ==> canArchivePass(s, id, archived) ==> alwaysBrightnessOnlyWhenSelected(archivePass(s, id, archived).state))
  ensures (inv(s) ==> canArchivePass(s, id, archived) ==> alwaysNfcOnlyForSelectedNfcPass(archivePass(s, id, archived).state))
  ensures (inv(s) ==> canArchivePass(s, id, archived) ==> alwaysArchivedNeverPinned(archivePass(s, id, archived).state))
  ensures (inv(s) ==> canArchivePass(s, id, archived) ==> stepOnlyAKeptChangeIsTold(s, "archivePass", archivePass(s, id, archived).state))
  ensures (inv(s) ==> canArchivePass(s, id, archived) ==> stepBankLinkOpensOnlyBankLinks(s, "archivePass", archivePass(s, id, archived).state, archivePass(s, id, archived).out))
{
  if inv(s) && canArchivePass(s, id, archived) {
    ReplaceKeepsValid(s, id, false, archived);
    ReplaceKeepsSelected(s, id, false, archived);
    ReplaceKeepsUnique(s, id, false, archived);
  }
}

lemma deletePass_ensures(s: Passes, id: string)
  ensures (inv(s) ==> canDeletePass(s, id) ==> alwaysNoRawPanStored(deletePass(s, id).state))
  ensures (inv(s) ==> canDeletePass(s, id) ==> alwaysValidPassesOnly(deletePass(s, id).state))
  ensures (inv(s) ==> canDeletePass(s, id) ==> alwaysUniquePassIds(deletePass(s, id).state))
  ensures (inv(s) ==> canDeletePass(s, id) ==> alwaysSelectedExists(deletePass(s, id).state))
  ensures (inv(s) ==> canDeletePass(s, id) ==> alwaysBrightnessOnlyWhenSelected(deletePass(s, id).state))
  ensures (inv(s) ==> canDeletePass(s, id) ==> alwaysNfcOnlyForSelectedNfcPass(deletePass(s, id).state))
  ensures (inv(s) ==> canDeletePass(s, id) ==> alwaysArchivedNeverPinned(deletePass(s, id).state))
  ensures (inv(s) ==> canDeletePass(s, id) ==> stepOnlyAKeptChangeIsTold(s, "deletePass", deletePass(s, id).state))
  ensures (inv(s) ==> canDeletePass(s, id) ==> stepBankLinkOpensOnlyBankLinks(s, "deletePass", deletePass(s, id).state, deletePass(s, id).out))
{
  if inv(s) && canDeletePass(s, id) {
    var after := deletePass(s, id).state;
    DeleteFilter(s, id);
    forall p | p in after.items
      ensures p in s.items && p.id != id
    {
      ProofLib.FilterMember((p: PassSummary) => (p.id != id), s.items, p);
    }
    if s.selected != id && s.selected != "" {
      var q :| q in s.items && q.id == s.selected && (!s.nfc.NfcIdle? ==> q.hasNfc);
      ProofLib.FilterMember((p: PassSummary) => (p.id != id), s.items, q);
    }
    UniqueIdsDistinct(s.items);
    ProofLib.FilterKeepsDistinctBy((p: PassSummary) => (p.id != id), s.items, (x: PassSummary) => x.id);
    UniqueIdsDistinct(after.items);
  }
}
