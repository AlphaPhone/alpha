// spec/app/drive/viewer.md, "Opening a file binds it to the active account, checks native caps (including 20 MiB Image cap), assigns a fresh viewer number and closes any prior viewer once"
lemma openViewer_ensures(v: Viewer, account: int, itemId: int, kind: app__drive__access_FileKind, writable: bool, offlineAvailable: bool, sizeBytes: int, revision: int, by_: kit__actor_Actor)
  ensures (inv(v) ==> canOpenViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_) ==> alwaysViewerNumberedAndPrivate(openViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_).state))
  ensures (inv(v) ==> canOpenViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_) ==> alwaysEditingRequiresWritableEditableFile(openViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_).state))
  ensures (inv(v) ==> canOpenViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_) ==> alwaysDocsRevisionMatchesDraftBase(openViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_).state))
  ensures (inv(v) ==> canOpenViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_) ==> alwaysWorkspaceAndPdfBoundsHold(openViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_).state))
  ensures (inv(v) ==> canOpenViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_) ==> alwaysNativeCapsAndSandboxingHold(openViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_).state))
  ensures (inv(v) ==> canOpenViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_) ==> stepViewerClosesOnceAndSavesSafely(v, "openViewer", openViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_).state, openViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_).out))
{
  if inv(v) && canOpenViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_) {
    var after := openViewer(v, account, itemId, kind, writable, offlineAvailable, sizeBytes, revision, by_);
    reveal Std.Collections.Seq.Filter();
    if |after.out| > 1 {
      assert isOpen(v) && !exceedsNativeCap(kind, sizeBytes);
      assert |after.out| == 2 && after.out[0].CloseViewer? && after.out[1].LoadContent?;
      var p := (e: Effect) => (if e.CloseViewer? then true else false);
      assert after.out[1..] == [after.out[1]];
      assert Std.Collections.Seq.Filter(p, after.out[1..]) == [];
      assert Std.Collections.Seq.Filter(p, after.out) == [after.out[0]];
    }
  }
}
