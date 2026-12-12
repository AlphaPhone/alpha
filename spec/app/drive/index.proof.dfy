// spec/app/drive/index.md, "Inside Files, folder navigation maintains a cycle-free breadcrumb stack"
lemma navigateUp_ensures(d: Drive, by_: kit__actor_Actor)
  ensures (inv(d) ==> canNavigateUp(d, by_) ==> alwaysPageSizeIsBounded(navigateUp(d, by_).state))
  ensures (inv(d) ==> canNavigateUp(d, by_) ==> alwaysFolderStackOnlyInFiles(navigateUp(d, by_).state))
  ensures (inv(d) ==> canNavigateUp(d, by_) ==> alwaysUploadProgressInRange(navigateUp(d, by_).state))
  ensures (inv(d) ==> canNavigateUp(d, by_) ==> alwaysTransferStatusMatchesFlight(navigateUp(d, by_).state))
  ensures (inv(d) ==> canNavigateUp(d, by_) ==> alwaysWriteFlightRequiresWriteAccess(navigateUp(d, by_).state))
  ensures (inv(d) ==> canNavigateUp(d, by_) ==> stepNoDuplicateFolderPushed(d, "navigateUp", navigateUp(d, by_).state))
  ensures (inv(d) ==> canNavigateUp(d, by_) ==> stepDownloadRespectsExportCapAndAbuseOptIn(d, "navigateUp", navigateUp(d, by_).state, navigateUp(d, by_).out))
  ensures (inv(d) ==> canNavigateUp(d, by_) ==> stepTrashCommitsOnlyAfterUndoWindow(d, "navigateUp", navigateUp(d, by_).state, navigateUp(d, by_).out))
  ensures (inv(d) ==> canNavigateUp(d, by_) ==> stepRestartLeavesNothingInFlight(d, "navigateUp", navigateUp(d, by_).state))
{
  if inv(d) && canNavigateUp(d, by_) {
    var after := navigateUp(d, by_);
    forall f | f in after.state.folderStack
      ensures f > 0
    {
      assert f in d.folderStack;
    }
  }
}

// spec/app/drive/index.md, "Uploads enforce the 512 MiB cap, use resumable 256 KiB sessions above 5 MiB bound to their original folder, support Scan-to-PDF, and pause or resume cleanly"
lemma startUpload_ensures(d: Drive, source: UploadSource, sizeBytes: int, by_: kit__actor_Actor)
  ensures (inv(d) ==> canStartUpload(d, source, sizeBytes, by_) ==> alwaysPageSizeIsBounded(startUpload(d, source, sizeBytes, by_).state))
  ensures (inv(d) ==> canStartUpload(d, source, sizeBytes, by_) ==> alwaysFolderStackOnlyInFiles(startUpload(d, source, sizeBytes, by_).state))
  ensures (inv(d) ==> canStartUpload(d, source, sizeBytes, by_) ==> alwaysUploadProgressInRange(startUpload(d, source, sizeBytes, by_).state))
  ensures (inv(d) ==> canStartUpload(d, source, sizeBytes, by_) ==> alwaysTransferStatusMatchesFlight(startUpload(d, source, sizeBytes, by_).state))
  ensures (inv(d) ==> canStartUpload(d, source, sizeBytes, by_) ==> alwaysWriteFlightRequiresWriteAccess(startUpload(d, source, sizeBytes, by_).state))
  ensures (inv(d) ==> canStartUpload(d, source, sizeBytes, by_) ==> stepNoDuplicateFolderPushed(d, "startUpload", startUpload(d, source, sizeBytes, by_).state))
  ensures (inv(d) ==> canStartUpload(d, source, sizeBytes, by_) ==> stepDownloadRespectsExportCapAndAbuseOptIn(d, "startUpload", startUpload(d, source, sizeBytes, by_).state, startUpload(d, source, sizeBytes, by_).out))
  ensures (inv(d) ==> canStartUpload(d, source, sizeBytes, by_) ==> stepTrashCommitsOnlyAfterUndoWindow(d, "startUpload", startUpload(d, source, sizeBytes, by_).state, startUpload(d, source, sizeBytes, by_).out))
  ensures (inv(d) ==> canStartUpload(d, source, sizeBytes, by_) ==> stepRestartLeavesNothingInFlight(d, "startUpload", startUpload(d, source, sizeBytes, by_).state))
{
  if inv(d) && canStartUpload(d, source, sizeBytes, by_) {
    var after := startUpload(d, source, sizeBytes, by_);
    if |d.folderStack| > 0 {
      assert d.folderStack[|d.folderStack| - 1] in d.folderStack;
    }
  }
}
