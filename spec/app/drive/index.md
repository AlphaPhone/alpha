# Google Drive

The owner's Google Drive on Alpha, sharing the connected Google account and
incremental OAuth grants managed by [Account](../account/google.md)
(`drive.readonly` for reads including thumbnails and `accessproposals.list`;
`drive` for writes, Docs/Sheets/Slides and `accessproposals.resolve`, with
zero extra Activity or People scopes). This spec owns Drive browsing,
navigation, pagination, search, multi-select, remote file mutations,
device-local offline pinning and link copying, resumable uploads, downloads
and exports (with `files.download` long-running fallback above the 10 MiB
`files.export` cap), and soft deletion with undo. Drive `revisions.list`
covers both binary files and Workspace Docs/Sheets/Slides (via `exportLinks`;
only `keepForever` and `alt=media` are binary-only), and anchored comments
are supported across Docs/Sheets/Slides via `insertComment` /
`addCommentReply`. Because Google rejects `orderBy` alongside `fullText`,
Sort is hidden while a full-text search query is active. What opens full
screen from a file or governs sharing and agent automation lives in its child
specs:

- [Drive access and file kinds](./access.md): Drive read/write grants, file kinds, export formats and boundary caps
- [Viewer and editors](./viewer.md): Docs, Sheets and Slides editors and native PDF, media, image, text and HTML viewers
- [Sharing and destructive actions](./sharing.md): collaborator roles, access proposals, General access and two-step confirmations
- [Agent actions](./agent.md): agentic assistant action catalog, approval policy, untrusted-data framing and extraction bounds

## Story: Browse my Google Drive

> As the owner, I want the four official Drive tabs, navigation drawer,
> offline cache, pagination, folder breadcrumbs, sort options and list or grid
> view to always reflect my active Google account and grant, never silently
> losing write consent or showing stale results from an earlier request.
> In the launcher I can keep a file offline, remove it after a restart
> and clear my Google connection’s cache. I want a failed change to be visible,
> with a way to retry it.

### Drive holds account readiness, navigation, pagination, sort, view mode, search, multi-select, offline pins, reads, mutations, resumable uploads, transfers and trash undo

Readiness follows the connected Google account and connectivity: signed out
when no account or Drive read grant is active (offering a direct Allow Drive
access action when a Google account is already linked without Drive read
consent, plus a Check accounts refresh control alongside Open Settings so the
owner is never stranded on stale account state), offline when disconnected
(where the Offline drawer view remains readable from local cache), read-only
without write consent (with an explicit incremental consent upgrade trigger,
and device-local offline pinning / link copying still usable), and full access
when both read and write grants are active. Reads reuse
[Read](../../kit/read.md), mutations and transfers reuse
[Attempt](../../kit/attempt.md), soft-delete undo reuses
[Undo](../../kit/undo.md), and owner-only checks reuse
[Actor](../../kit/actor.md).

In the separate Android app, switching accounts hides the old rows and
keeps the new account unavailable until its connection is verified.
If Alpha takes too long to start, Drive offers Account settings and a
refresh control. Opening Settings never starts Google consent by itself.
A verified Google link without Drive read access offers Allow Drive access,
even when the link has no email to display. If multiple links are present,
the owner chooses in Settings. Matching email labels do not combine links.
A link without a verified email cannot be used to open files.
A failed Drive service request on a connected phone offers a retry.
When Google supplies a link time, a different link time retires the
previous connection even if its address and grant ID are unchanged.
An unverified connection cannot keep a pending change on screen.
A fresh list owns its actions even when every displayed row is unchanged.

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import undo as U from "../../kit/undo"
import actor.* from "../../kit/actor"
import access.* from "./access"

type RootTab = HomeTab | StarredTab | SharedTab | FilesTab
type HomeSection = SuggestedSection | ActivitySection
type FilesRoot = MyDriveRoot | SharedDrivesRoot
type DrawerView = NoDrawerView | RecentView | OfflineView | TrashView | SettingsView | StorageView
type SortKey = SortName | SortModified | SortModifiedByMe | SortOpenedByMe | SortStorageUsed
type SortDir = Asc | Desc
type ViewMode = ListView | GridView
type TypeFilter = AnyType | FilterFolders | FilterDocs | FilterSheets | FilterSlides | FilterPdfs | FilterImages | FilterVideos | FilterAudio
type ModifiedFilter = AnyTime | Today | Last7Days | Last30Days | ThisYear | LastYear
type SearchFilters = { typeFilter: TypeFilter, person: int, modified: ModifiedFilter }
type Readiness = SignedOut | ReadOnly | FullAccess | OfflineMode
type DriveFailure = NoFailure | NetworkOffline | GrantRevoked | GrantNarrowed | ExportTooLarge | AbuseWarning | RateLimited | ServerError
type MutationKind =
  | CreateFolder
  | CreateDoc
  | CreateSheet
  | CreateSlide
  | AddShortcut
  | RenameItem
  | MoveItem
  | CopyItem
  | ConvertToWorkspace
  | ToggleStar
  | RestoreItem
type UploadSource = UploadLocalFile | ScanToPdf
type UploadStatus = NoUpload | Uploading | UploadPaused | UploadDone | UploadCancelled | UploadFailed
type TransferStatus = NoTransfer | Downloading | ExportLimitHit | AbusePrompt | TransferDone | TransferFailed

type Drive = {
  signedIn: bool,
  online: bool,
  account: int,
  grant: DriveGrant,
  tab: RootTab,
  homeSection: HomeSection,
  filesRoot: FilesRoot,
  drawerOpen: bool,
  drawerView: DrawerView,
  folderStack: List[int],
  sortKey: SortKey,
  sortDir: SortDir,
  viewMode: ViewMode,
  searching: bool,
  query: str,
  filters: SearchFilters,
  searchPause: R::TypingPause,
  selectedIds: Set[int],
  offlinePinned: Set[int],
  pinVisit: int,
  listing: R::Read,
  pageSize: int,
  pageCursor: int,
  hasMore: bool,
  failure: DriveFailure,
  mutation: A::Attempt,
  mutationKind: MutationKind,
  mutationTargets: Set[int],
  mutationDest: int,
  upload: A::Attempt,
  uploadFolder: int,
  uploadSource: UploadSource,
  uploadSizeBytes: int,
  uploadResumable: bool,
  uploadStatus: UploadStatus,
  uploadProgress: int,
  transfer: A::Attempt,
  transferStatus: TransferStatus,
  transferItem: int,
  transferKind: FileKind,
  transferFormat: ExportFormat,
  transferBytes: int,
  transferViaDownloadOp: bool,
  abuseAcknowledged: bool,
  trashUndo: U::Undo,
  trashTargets: Set[int],
  trashAttempt: A::Attempt,
}

type Effect =
  | FetchListing({
      ticket: int,
      account: int,
      tab: RootTab,
      homeSection: HomeSection,
      filesRoot: FilesRoot,
      drawerView: DrawerView,
      folder: int,
      sortKey: SortKey,
      sortDir: SortDir,
      pageSize: int,
      cursor: int,
      query: str,
      filters: SearchFilters,
      offlineCache: bool,
    })
  | RequestWriteConsent({ account: int })
  | CacheOfflineItem({ account: int, item: int, visit: int })
  | RemoveOfflineItem({ account: int, item: int, visit: int })
  | CopyWebViewLink({ account: int, item: int })
  | HandOffItem({ account: int, item: int, printMode: bool })
  | RunMutation({ attempt: int, account: int, kind: MutationKind, targets: Set[int], dest: int })
  | RunUpload({ attempt: int, account: int, folder: int, source: UploadSource, sizeBytes: int, resumable: bool, chunkQuantum: int })
  | RunDownload({ attempt: int, account: int, item: int, kind: FileKind, format: ExportFormat, acknowledgeAbuse: bool })
  | RunLongDownload({ attempt: int, account: int, item: int, kind: FileKind, format: ExportFormat })
  | CommitTrash({ attempt: int, account: int, targets: Set[int] })

type Moved = { state: Drive, out: List[Effect] }

pure val defaultFilters: SearchFilters = { typeFilter: AnyType, person: 0, modified: AnyTime }
pure val trashWindowMs = 5000

pure val initial: Drive = {
  signedIn: false,
  online: true,
  account: 0,
  grant: noDriveAccess,
  tab: HomeTab,
  homeSection: SuggestedSection,
  filesRoot: MyDriveRoot,
  drawerOpen: false,
  drawerView: NoDrawerView,
  folderStack: List(),
  sortKey: SortName,
  sortDir: Asc,
  viewMode: ListView,
  searching: false,
  query: "",
  filters: defaultFilters,
  searchPause: R::noTypingPause,
  selectedIds: Set(),
  offlinePinned: Set(),
  pinVisit: 0,
  listing: R::unread,
  pageSize: maxListPageSize,
  pageCursor: 0,
  hasMore: false,
  failure: NoFailure,
  mutation: A::plan(0),
  mutationKind: CreateFolder,
  mutationTargets: Set(),
  mutationDest: 0,
  upload: A::plan(0),
  uploadFolder: 0,
  uploadSource: UploadLocalFile,
  uploadSizeBytes: 0,
  uploadResumable: false,
  uploadStatus: NoUpload,
  uploadProgress: 0,
  transfer: A::plan(0),
  transferStatus: NoTransfer,
  transferItem: 0,
  transferKind: BinaryFile,
  transferFormat: ExportNative,
  transferBytes: 0,
  transferViaDownloadOp: false,
  abuseAcknowledged: false,
  trashUndo: U::free,
  trashTargets: Set(),
  trashAttempt: A::plan(0),
}

pure def readiness(d: Drive): Readiness =
  if (not(d.signedIn) or d.account <= 0 or not(allowsDrive(d.grant, DriveRead))) SignedOut
  else if (not(d.online)) OfflineMode
  else if (allowsDrive(d.grant, DriveWrite)) FullAccess
  else ReadOnly

pure def readableOnline(d: Drive): bool =
  d.signedIn and d.online and d.account > 0 and allowsDrive(d.grant, DriveRead)

pure def readableHere(d: Drive): bool =
  d.signedIn and d.account > 0 and allowsDrive(d.grant, DriveRead)
    and (d.online or (d.drawerView == OfflineView and not(d.searching)))

pure def writableOnline(d: Drive): bool =
  d.signedIn and d.online and d.account > 0 and allowsDrive(d.grant, DriveWrite)

pure def currentFolderId(d: Drive): int =
  if (d.folderStack.length() == 0) 0 else d.folderStack.nthOr(d.folderStack.length() - 1, 0)

pure def createTargetFolder(d: Drive): int =
  if (d.tab == FilesTab and d.drawerView == NoDrawerView) currentFolderId(d) else 0

pure def createAllowedHere(d: Drive): bool =
  not(d.searching)
    and d.drawerView == NoDrawerView
    and not(d.tab == FilesTab and d.filesRoot == SharedDrivesRoot and d.folderStack.length() == 0)

pure def inWritableList(d: Drive): bool =
  not(d.searching)
    and d.drawerView != TrashView
    and d.drawerView != SettingsView
    and d.drawerView != StorageView
    and not(d.tab == FilesTab and d.drawerView == NoDrawerView and d.filesRoot == SharedDrivesRoot and d.folderStack.length() == 0)
```

### What the simulator tries

```quint
pure val accountValues = Set(0, 1, 2)
pure val ticketValues = Set(1, 2, 3, 4)
pure val attemptIdValues = Set(1, 2, 3)
pure val folderIdValues = Set(1, 2)
pure val itemIdValues = Set(1, 2)
pure val visitValues = Set(0, 1, 2)
pure val pinsValues = Set(Set(), Set(1), Set(1, 2))
pure val targetValues = Set(0, 1, 2)
pure val destValues = Set(0, 1, 2)
pure val queryValues = Set("", "budget")
pure val nowValues = Set(1000, 1400, 7000)
pure val progressValues = Set(50, 100)
pure val sizeBytesValues = Set(0, 1024, 5242880, 5242881, 6291456, 15728640, 536870912, 536870913)
pure val filtersValues = Set(
  { typeFilter: AnyType, person: 0, modified: AnyTime },
  { typeFilter: FilterDocs, person: 1, modified: Last7Days },
)
```

### A listing fetch takes a fresh read ticket, honors offline cache for OfflineView, and never exceeds 50 items per page

```quint
pure def fetchCurrent(withQuery: bool, cursor: int, d: Drive): Moved =
  val asked = R::ask(d.listing)
  if (readableHere(d) and d.drawerView != SettingsView)
    {
      state: { ...d, listing: asked, pageCursor: cursor, searchPause: R::noTypingPause, failure: if (d.online) NoFailure else NetworkOffline },
      out: List(FetchListing({
        ticket: asked.ticket,
        account: d.account,
        tab: d.tab,
        homeSection: d.homeSection,
        filesRoot: d.filesRoot,
        drawerView: d.drawerView,
        folder: currentFolderId(d),
        sortKey: d.sortKey,
        sortDir: d.sortDir,
        pageSize: d.pageSize,
        cursor: cursor,
        query: if (withQuery and d.searching) d.query else "",
        filters: if (withQuery and d.searching) d.filters else defaultFilters,
        offlineCache: d.drawerView == OfflineView and not(d.searching),
      })),
    }
  else { state: { ...d, listing: R::drop(d.listing), pageCursor: 0, hasMore: false, searchPause: R::noTypingPause }, out: List() }

pure def alwaysPageSizeIsBounded(d: Drive): bool =
  d.pageSize > 0 and d.pageSize <= maxListPageSize and d.pageCursor >= 0
```

### Shared Google account or connectivity changes update readiness, flag narrowed write consent, refresh on recovery, and cut off disallowed work

```quint
pure def canAccountUpdated(d: Drive, signedIn: bool, account: int, grant: DriveGrant, online: bool): bool =
  account >= 0 and (signedIn implies account > 0) and (not(signedIn) implies account == 0)

pure def accountUpdated(d: Drive, signedIn: bool, account: int, grant: DriveGrant, online: bool): Moved =
  val switched = account != d.account or not(signedIn)
  val wasReadableHere = readableHere(d)
  val canReadOnlineNow = signedIn and online and account > 0 and allowsDrive(grant, DriveRead)
  val canReadHereNow = signedIn and account > 0 and allowsDrive(grant, DriveRead) and (online or (d.drawerView == OfflineView and not(d.searching)))
  val forget = switched or not(allowsDrive(grant, DriveRead))
  val canWriteNow = signedIn and online and account > 0 and allowsDrive(grant, DriveWrite)
  val narrowed = not(switched) and allowsDrive(d.grant, DriveWrite) and not(allowsDrive(grant, DriveWrite))
  val nextMutation =
    if (canWriteNow and not(switched)) d.mutation
    else if (A::inFlight(d.mutation) or (not(switched) and allowsDrive(grant, DriveWrite))) A::cutOff(d.mutation)
    else A::plan(d.mutation.id)
  val nextUpload = if (canWriteNow and not(switched)) d.upload else A::cutOff(d.upload)
  val nextUploadStatus =
    if (A::inFlight(d.upload) and not(A::inFlight(nextUpload)))
      (if (d.uploadResumable and not(switched) and not(online) and allowsDrive(grant, DriveWrite)) UploadPaused else UploadFailed)
    else if (d.uploadStatus == UploadPaused and (switched or not(allowsDrive(grant, DriveWrite)))) UploadFailed
    else d.uploadStatus
  val nextTransfer = if (canReadOnlineNow and not(switched)) d.transfer else A::cutOff(d.transfer)
  val nextTransferStatus =
    if (A::inFlight(d.transfer) and not(A::inFlight(nextTransfer))) TransferFailed
    else if (switched or not(canReadOnlineNow)) NoTransfer
    else d.transferStatus
  val nextTrashAttempt = if (canWriteNow and not(switched)) d.trashAttempt else A::cutOff(d.trashAttempt)
  val nextFailure =
    if (signedIn and not(allowsDrive(grant, DriveRead))) GrantRevoked
    else if (narrowed) GrantNarrowed
    else if (not(online)) NetworkOffline
    else NoFailure
  val base = {
    ...d,
    signedIn: signedIn,
    online: online,
    account: account,
    grant: grant,
    folderStack: if (forget) List() else d.folderStack,
    selectedIds: if (forget) Set() else d.selectedIds,
    offlinePinned: if (forget) Set() else d.offlinePinned,
    pinVisit: if (forget) d.pinVisit + 1 else d.pinVisit,
    searching: if (forget) false else d.searching,
    query: if (forget) "" else d.query,
    filters: if (forget) defaultFilters else d.filters,
    searchPause: if (switched or not(canReadOnlineNow)) R::noTypingPause else d.searchPause,
    listing: if (switched or not(canReadHereNow)) R::drop(d.listing) else d.listing,
    pageCursor: if (switched or not(canReadHereNow)) 0 else d.pageCursor,
    hasMore: if (switched or not(canReadHereNow)) false else d.hasMore,
    failure: nextFailure,
    mutation: nextMutation,
    upload: nextUpload,
    uploadStatus: nextUploadStatus,
    transfer: nextTransfer,
    transferStatus: nextTransferStatus,
    transferViaDownloadOp: if (switched or not(canReadOnlineNow)) false else d.transferViaDownloadOp,
    abuseAcknowledged: if (switched or not(canReadOnlineNow)) false else d.abuseAcknowledged,
    trashUndo: if (canWriteNow and not(switched)) d.trashUndo else U::free,
    trashTargets: if (canWriteNow and not(switched)) d.trashTargets else Set(),
    trashAttempt: nextTrashAttempt,
  }
  val refreshed = fetchCurrent(base.searching, 0, base)
  if (canReadHereNow and (switched or not(wasReadableHere)))
    { state: { ...refreshed.state, failure: nextFailure }, out: refreshed.out }
  else { state: base, out: List() }

pure def canRequestWriteUpgrade(d: Drive, by: Actor): bool =
  by == Owner and readiness(d) == ReadOnly

pure def requestWriteUpgrade(d: Drive, by: Actor): Moved =
  { state: d, out: List(RequestWriteConsent({ account: d.account })) }
```

### The owner navigates between the four root tabs, Home sub-tabs, My Drive / Shared drives, drawer views and pagination

```quint
pure def canSelectTab(d: Drive, tab: RootTab, by: Actor): bool =
  by == Owner and (tab != d.tab or d.drawerView != NoDrawerView or d.searching or d.drawerOpen)

pure def selectTab(d: Drive, tab: RootTab, by: Actor): Moved =
  val nextStack = if (tab == FilesTab and d.tab == FilesTab and d.drawerView == NoDrawerView) d.folderStack else List()
  fetchCurrent(false, 0, {
    ...d,
    tab: tab,
    drawerOpen: false,
    drawerView: NoDrawerView,
    folderStack: nextStack,
    searching: false,
    query: "",
    filters: defaultFilters,
    selectedIds: Set(),
  })

pure def canSelectHomeSection(d: Drive, section: HomeSection, by: Actor): bool =
  by == Owner and d.tab == HomeTab and d.drawerView == NoDrawerView and not(d.searching) and section != d.homeSection

pure def selectHomeSection(d: Drive, section: HomeSection, by: Actor): Moved =
  fetchCurrent(false, 0, { ...d, homeSection: section, selectedIds: Set() })

pure def canSelectFilesRoot(d: Drive, root: FilesRoot, by: Actor): bool =
  by == Owner and d.tab == FilesTab and d.drawerView == NoDrawerView and not(d.searching) and root != d.filesRoot

pure def selectFilesRoot(d: Drive, root: FilesRoot, by: Actor): Moved =
  fetchCurrent(false, 0, { ...d, filesRoot: root, folderStack: List(), selectedIds: Set() })

pure def canOpenDrawer(d: Drive, by: Actor): bool =
  by == Owner and not(d.drawerOpen) and not(d.searching)

pure def openDrawer(d: Drive, by: Actor): Drive = { ...d, drawerOpen: true }

pure def canCloseDrawer(d: Drive, by: Actor): bool =
  by == Owner and d.drawerOpen

pure def closeDrawer(d: Drive, by: Actor): Drive = { ...d, drawerOpen: false }

pure def canSelectDrawerView(d: Drive, view: DrawerView, by: Actor): bool =
  by == Owner and view != NoDrawerView and (d.drawerOpen or d.drawerView != view)

pure def selectDrawerView(d: Drive, view: DrawerView, by: Actor): Moved =
  fetchCurrent(false, 0, {
    ...d,
    drawerOpen: false,
    drawerView: view,
    folderStack: List(),
    searching: false,
    query: "",
    filters: defaultFilters,
    selectedIds: Set(),
  })

pure def canLoadMore(d: Drive, by: Actor): bool =
  by == Owner and readableOnline(d) and d.hasMore and d.listing.status == R::Loaded and d.drawerView != SettingsView and d.drawerView != OfflineView

pure def loadMore(d: Drive, by: Actor): Moved =
  fetchCurrent(d.searching, d.pageCursor + 1, d)
```

### Inside Files, folder navigation maintains a cycle-free breadcrumb stack

```quint
pure def canEnterFolder(d: Drive, folderId: int, by: Actor): bool =
  by == Owner and d.tab == FilesTab and d.drawerView == NoDrawerView and not(d.searching)
    and folderId > 0 and not(d.folderStack.includes(folderId))

pure def enterFolder(d: Drive, folderId: int, by: Actor): Moved =
  fetchCurrent(false, 0, { ...d, folderStack: d.folderStack.append(folderId), selectedIds: Set() })

pure def canNavigateUp(d: Drive, by: Actor): bool =
  by == Owner and d.tab == FilesTab and d.drawerView == NoDrawerView and not(d.searching) and d.folderStack.length() > 0

pure def navigateUp(d: Drive, by: Actor): Moved =
  fetchCurrent(false, 0, { ...d, folderStack: d.folderStack.removeAt(d.folderStack.length() - 1), selectedIds: Set() })

pure def canNavigateBreadcrumbRoot(d: Drive, by: Actor): bool =
  by == Owner and d.tab == FilesTab and d.drawerView == NoDrawerView and not(d.searching) and d.folderStack.length() > 0

pure def navigateBreadcrumbRoot(d: Drive, by: Actor): Moved =
  fetchCurrent(false, 0, { ...d, folderStack: List(), selectedIds: Set() })

pure def alwaysFolderStackOnlyInFiles(d: Drive): bool =
  d.folderStack.every(f => f > 0)
    and (d.folderStack.length() > 0 implies (d.tab == FilesTab and d.drawerView == NoDrawerView))

pure def stepNoDuplicateFolderPushed(before: Drive, via: str, after: Drive): bool =
  via == "enterFolder" implies (after.folderStack.length() == before.folderStack.length() + 1 and not(before.folderStack.includes(currentFolderId(after))))
```

### The owner sorts by any of the five official Drive sort keys, toggles direction and switches between list and grid views

```quint
pure def defaultSortDir(key: SortKey): SortDir =
  if (key == SortName) Asc else Desc

pure def flipSortDir(dir: SortDir): SortDir =
  if (dir == Asc) Desc else Asc

pure def canSetSort(d: Drive, key: SortKey, by: Actor): bool =
  by == Owner and d.drawerView != SettingsView and not(d.searching and d.query != "")

pure def setSort(d: Drive, key: SortKey, by: Actor): Moved =
  val nextDir = if (key == d.sortKey) flipSortDir(d.sortDir) else defaultSortDir(key)
  fetchCurrent(true, 0, { ...d, sortKey: key, sortDir: nextDir })

pure def canToggleViewMode(d: Drive, by: Actor): bool =
  by == Owner and d.drawerView != SettingsView

pure def toggleViewMode(d: Drive, by: Actor): Drive =
  { ...d, viewMode: if (d.viewMode == ListView) GridView else ListView }
```

### Search supports a query plus the three official filters (Type, People, Modified) and debounces reads through a typing pause

```quint
pure def canOpenSearch(d: Drive, by: Actor): bool =
  by == Owner and not(d.searching) and readableOnline(d) and d.drawerView != SettingsView

pure def openSearch(d: Drive, by: Actor): Drive =
  { ...d, searching: true, drawerOpen: false, selectedIds: Set() }

pure def canCloseSearch(d: Drive, by: Actor): bool =
  by == Owner and d.searching

pure def closeSearch(d: Drive, by: Actor): Moved =
  fetchCurrent(false, 0, { ...d, searching: false, query: "", filters: defaultFilters, searchPause: R::noTypingPause })

pure def canUpdateSearch(d: Drive, query: str, filters: SearchFilters, now: int, by: Actor): bool =
  by == Owner and d.searching and readableOnline(d) and filters.person >= 0 and now >= 0

pure def updateSearch(d: Drive, query: str, filters: SearchFilters, now: int, by: Actor): Drive =
  val asked = R::ask(d.listing)
  { ...d, query: query, filters: filters, listing: asked, pageCursor: 0, hasMore: false, searchPause: R::pauseTyping(asked, now) }

pure def canFlushSearch(d: Drive, now: int): bool =
  d.searching and readableOnline(d) and R::typingPaused(d.searchPause, d.listing, now)

pure def flushSearch(d: Drive, now: int): Moved =
  {
    state: { ...d, searchPause: R::noTypingPause, failure: NoFailure },
    out: List(FetchListing({
      ticket: d.listing.ticket,
      account: d.account,
      tab: d.tab,
      homeSection: d.homeSection,
      filesRoot: d.filesRoot,
      drawerView: d.drawerView,
      folder: currentFolderId(d),
      sortKey: d.sortKey,
      sortDir: d.sortDir,
      pageSize: d.pageSize,
      cursor: 0,
      query: d.query,
      filters: d.filters,
      offlineCache: false,
    })),
  }
```

### Only the newest listing ticket's answer updates the view

```quint
pure def canListingAnswered(d: Drive, ticket: int): bool =
  R::canAnswer(d.listing, ticket)

pure def listingAnswered(d: Drive, ticket: int, ok: bool, hasMore: bool, failure: DriveFailure): Drive =
  {
    ...d,
    listing: R::answer(d.listing, ok),
    hasMore: if (ok and d.online) hasMore else false,
    failure: if (ok) (if (d.online) NoFailure else NetworkOffline) else failure,
  }
```

### A listing that failed says so and can be asked for again as it was

A failed listing never leaves an earlier folder's, tab's or search's files
under the new heading, nor looks like an empty one. Trying again asks for the
same view, search and page.

```quint
pure def canRetryListing(d: Drive, by: Actor): bool =
  by == Owner and readableHere(d) and d.listing.status == R::Failed and d.drawerView != SettingsView

pure def retryListing(d: Drive, by: Actor): Moved =
  fetchCurrent(d.searching, d.pageCursor, d)
```

### Long-pressing enters multi-select mode, and device-local offline pinning, Copy link, Send a copy and Print work without write consent

```quint
pure def canToggleSelect(d: Drive, itemId: int, by: Actor): bool =
  by == Owner and itemId > 0 and not(d.searching) and not(d.drawerOpen)
    and d.drawerView != SettingsView and d.drawerView != StorageView

pure def toggleSelect(d: Drive, itemId: int, by: Actor): Drive =
  val nextSelected =
    if (d.selectedIds.contains(itemId)) d.selectedIds.exclude(Set(itemId))
    else d.selectedIds.union(Set(itemId))
  { ...d, selectedIds: nextSelected }

pure def canClearSelection(d: Drive, by: Actor): bool =
  by == Owner and d.selectedIds.size() > 0

pure def clearSelection(d: Drive, by: Actor): Drive =
  { ...d, selectedIds: Set() }
```

### Only a verified read of the current connection’s offline files changes its pin indicators

The launcher verifies the Alpha organization, user, credential and
sign-in before using a Google connection. A confirmed read grant permits
access to pins stored under the organization, user and Google connection.
Renewal can restore the same owner's pins once access is verified again.
A short account number alone cannot identify a cache. An unavailable lookup
hides unverified results without deleting those files. Explicit revocation
removes the affected connection's cache. The split Files APK keeps no offline
Drive cache.

Requesting a pin or removal leaves the last verified set in place until a
storage read confirms the result. A failed operation reports the error.
A successful clear requires all indexed files and the index itself to be
absent. It retires outstanding requests, as do a change of connection,
lost read access or restart. Reopening a connection reads its own pins again.

```quint
pure def canToggleOfflinePin(d: Drive, itemId: int, targetKind: FileKind, by: Actor): bool =
  by == Owner and d.signedIn and d.account > 0 and allowsDrive(d.grant, DriveRead)
    and itemId > 0 and canOfflineKind(targetKind) and d.drawerView != TrashView and d.drawerView != SettingsView
    and (not(d.offlinePinned.contains(itemId)) implies d.online)

pure def toggleOfflinePin(d: Drive, itemId: int, targetKind: FileKind, by: Actor): Moved =
  val change = if (d.offlinePinned.contains(itemId))
    RemoveOfflineItem({ account: d.account, item: itemId, visit: d.pinVisit })
  else CacheOfflineItem({ account: d.account, item: itemId, visit: d.pinVisit })
  { state: d, out: List(change) }

pure def canOfflinePinsRead(d: Drive, account: int, visit: int, pins: Set[int], cleared: bool, by: Actor): bool =
  by == Owner and d.signedIn and account > 0 and d.account == account and allowsDrive(d.grant, DriveRead)
    and visit == d.pinVisit and pins.forall(id => id > 0) and (cleared implies pins.size() == 0)

pure def offlinePinsRead(d: Drive, account: int, visit: int, pins: Set[int], cleared: bool, by: Actor): Drive =
  { ...d, offlinePinned: pins, pinVisit: if (cleared) d.pinVisit + 1 else d.pinVisit }

pure def lawOfflineRequestLeavesConfirmedPins(d: Drive, itemId: int, targetKind: FileKind, by: Actor): bool =
  val after = toggleOfflinePin(d, itemId, targetKind, by).state.offlinePinned
  after.subseteq(d.offlinePinned) and d.offlinePinned.subseteq(after)

pure def lawClearingRetiresEarlierPins(d: Drive, account: int, visit: int, pins: Set[int], by: Actor): bool =
  canOfflinePinsRead(d, account, visit, Set(), true, by) implies
    not(canOfflinePinsRead(offlinePinsRead(d, account, visit, Set(), true, by), account, visit, pins, false, by))

pure def canCopyItemLink(d: Drive, itemId: int, by: Actor): bool =
  by == Owner and d.signedIn and d.account > 0 and allowsDrive(d.grant, DriveRead)
    and itemId > 0 and d.drawerView != SettingsView

pure def copyItemLink(d: Drive, itemId: int, by: Actor): Moved =
  { state: d, out: List(CopyWebViewLink({ account: d.account, item: itemId })) }

pure def canSendCopyOrPrint(d: Drive, itemId: int, targetKind: FileKind, printMode: bool, by: Actor): bool =
  by == Owner and readableOnline(d) and itemId > 0 and canDownloadKind(targetKind) and d.drawerView != SettingsView

pure def sendCopyOrPrint(d: Drive, itemId: int, targetKind: FileKind, printMode: bool, by: Actor): Moved =
  { state: d, out: List(HandOffItem({ account: d.account, item: itemId, printMode: printMode })) }
```

## Story: Create, organize, upload, download and trash files safely

> As the owner, I want remote file mutations, shortcuts, multi-select batch
> operations, resumable uploads, downloads/exports (with `files.download`
> fallback above 10 MiB) and soft deletions to enforce file-kind rules, valid
> write roots, explicit malware opt-in and the 5-second trash undo window.

### Remote file mutations require write consent, enforce file-kind rules and valid write roots, and include shortcuts

Creating a folder, Doc, Sheet or Slide is forbidden at the Shared Drives list
root and targets My Drive root (folder 0) when invoked from Home, Starred or
Shared. Copying requires a non-folder item; converting to Workspace requires
an unconverted `OfficeFile`; `AddShortcut` creates a Drive shortcut
(`application/vnd.google-apps.shortcut`) pointing to `target` in `dest`;
Trash restore applies only in Trash; multi-select batch actions act on
`selectedIds`. The owner may retry a change Drive refused, as it was asked for
and under its own number, until the account changes, the write grant goes or
the app restarts; one that may have happened is never retried. When the service
fails rather than refuses, the change may have happened.

```quint
pure def isCreateMutation(kind: MutationKind): bool =
  kind == CreateFolder or kind == CreateDoc or kind == CreateSheet or kind == CreateSlide

pure def validMutationArgs(d: Drive, kind: MutationKind, target: int, targetKind: FileKind, dest: int): bool =
  if (isCreateMutation(kind))
    createAllowedHere(d) and target == 0 and dest == 0
  else if (kind == AddShortcut)
    inWritableList(d) and target > 0 and dest >= 0
  else if (kind == RestoreItem)
    d.drawerView == TrashView and target > 0 and dest == 0
  else if (kind == MoveItem)
    inWritableList(d) and target > 0 and dest >= 0 and target != dest and not(d.folderStack.includes(target))
  else if (kind == CopyItem)
    inWritableList(d) and target > 0 and dest == 0 and canCopyKind(targetKind)
  else if (kind == ConvertToWorkspace)
    inWritableList(d) and target > 0 and dest == 0 and targetKind == OfficeFile
  else
    inWritableList(d) and target > 0 and dest == 0

pure def canBeginMutation(d: Drive, kind: MutationKind, target: int, targetKind: FileKind, dest: int, by: Actor): bool =
  by == Owner and writableOnline(d) and not(A::inFlight(d.mutation)) and validMutationArgs(d, kind, target, targetKind, dest)

pure def beginMutation(d: Drive, kind: MutationKind, target: int, targetKind: FileKind, dest: int, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(d.mutation.id + 1)))
  val targets = if (target > 0) Set(target) else Set()
  val resolvedDest = if (isCreateMutation(kind)) createTargetFolder(d) else dest
  {
    state: { ...d, mutation: att, mutationKind: kind, mutationTargets: targets, mutationDest: resolvedDest },
    out: List(RunMutation({ attempt: att.id, account: d.account, kind: kind, targets: targets, dest: resolvedDest })),
  }

pure def canBatchMutation(d: Drive, kind: MutationKind, dest: int, by: Actor): bool =
  by == Owner and writableOnline(d) and not(A::inFlight(d.mutation)) and d.selectedIds.size() > 0
    and (
      (d.drawerView == TrashView and kind == RestoreItem and dest == 0)
        or (inWritableList(d) and kind == ToggleStar and dest == 0)
        or (inWritableList(d) and kind == MoveItem and dest >= 0 and not(d.selectedIds.contains(dest)))
    )

pure def batchMutation(d: Drive, kind: MutationKind, dest: int, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(d.mutation.id + 1)))
  {
    state: { ...d, mutation: att, mutationKind: kind, mutationTargets: d.selectedIds, mutationDest: dest, selectedIds: Set() },
    out: List(RunMutation({ attempt: att.id, account: d.account, kind: kind, targets: d.selectedIds, dest: dest })),
  }

pure def canMutationEnded(d: Drive, attemptId: int): bool =
  A::canConclude(d.mutation, attemptId)

pure def mutationEnded(d: Drive, attemptId: int, confirmed: bool, known: bool): Drive =
  { ...d, mutation: A::conclude(d.mutation, confirmed, known) }

pure def canRetryMutation(d: Drive, by: Actor): bool =
  by == Owner and writableOnline(d) and d.mutation.outcome == A::Refused

pure def retryMutation(d: Drive, by: Actor): Moved =
  val att = A::dispatch(A::record(d.mutation))
  {
    state: { ...d, mutation: att },
    out: List(RunMutation({ attempt: att.id, account: d.account, kind: d.mutationKind, targets: d.mutationTargets, dest: d.mutationDest })),
  }
```

### Uploads enforce the 512 MiB cap, use resumable 256 KiB sessions above 5 MiB bound to their original folder, support Scan-to-PDF, and pause or resume cleanly

The effect carries the 256 KiB quantum to the adapter. The managed client
checks each non-final chunk against it. Progress may advance only to the
offset acknowledged by the same upload session. A resumable upload that loses
its connection pauses. A paused upload stays on screen with Resume and Cancel.
While the owner keeps transfers to Wi-Fi and the phone is on another network,
a resumable upload pauses, and a smaller upload, a download or an offline copy
is refused with the reason; the choice is kept across restarts.

```quint
pure def canStartUpload(d: Drive, source: UploadSource, sizeBytes: int, by: Actor): bool =
  by == Owner and writableOnline(d) and createAllowedHere(d)
    and sizeBytes > 0 and sizeBytes <= maxUploadBytes
    and not(A::inFlight(d.upload)) and d.uploadStatus != UploadPaused

pure def startUpload(d: Drive, source: UploadSource, sizeBytes: int, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(d.upload.id + 1)))
  val resumable = sizeBytes > resumableThresholdBytes
  val folder = createTargetFolder(d)
  {
    state: {
      ...d,
      upload: att,
      uploadFolder: folder,
      uploadSource: source,
      uploadSizeBytes: sizeBytes,
      uploadResumable: resumable,
      uploadStatus: Uploading,
      uploadProgress: 0,
    },
    out: List(RunUpload({ attempt: att.id, account: d.account, folder: folder, source: source, sizeBytes: sizeBytes, resumable: resumable, chunkQuantum: uploadChunkBytes })),
  }

pure def canUploadProgressed(d: Drive, attemptId: int, progress: int): bool =
  A::canConclude(d.upload, attemptId) and progress > d.uploadProgress and progress <= 100

pure def uploadProgressed(d: Drive, attemptId: int, progress: int): Drive =
  { ...d, uploadProgress: progress }

pure def canPauseUpload(d: Drive, by: Actor): bool =
  by == Owner and A::inFlight(d.upload) and d.uploadResumable

pure def pauseUpload(d: Drive, by: Actor): Drive =
  { ...d, upload: A::cutOff(d.upload), uploadStatus: UploadPaused }

pure def canResumeUpload(d: Drive, by: Actor): bool =
  by == Owner and writableOnline(d) and d.uploadStatus == UploadPaused and d.uploadResumable
    and d.uploadSizeBytes > resumableThresholdBytes and d.uploadSizeBytes <= maxUploadBytes
    and not(A::inFlight(d.upload))

pure def resumeUpload(d: Drive, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(d.upload.id + 1)))
  {
    state: { ...d, upload: att, uploadStatus: Uploading },
    out: List(RunUpload({
      attempt: att.id,
      account: d.account,
      folder: d.uploadFolder,
      source: d.uploadSource,
      sizeBytes: d.uploadSizeBytes,
      resumable: true,
      chunkQuantum: uploadChunkBytes,
    })),
  }

pure def canCancelUpload(d: Drive, by: Actor): bool =
  by == Owner and (A::inFlight(d.upload) or d.uploadStatus == UploadPaused)

pure def cancelUpload(d: Drive, by: Actor): Drive =
  { ...d, upload: A::cutOff(d.upload), uploadStatus: UploadCancelled }

pure def canUploadEnded(d: Drive, attemptId: int): bool =
  A::canConclude(d.upload, attemptId)

pure def uploadEnded(d: Drive, attemptId: int, confirmed: bool, known: bool): Drive =
  {
    ...d,
    upload: A::conclude(d.upload, confirmed, known),
    uploadStatus: if (confirmed and known) UploadDone else UploadFailed,
    uploadProgress: if (confirmed and known) 100 else d.uploadProgress,
  }

pure def alwaysUploadProgressInRange(d: Drive): bool =
  d.uploadProgress >= 0 and d.uploadProgress <= 100
    and d.uploadFolder >= 0
    and d.uploadSizeBytes >= 0 and d.uploadSizeBytes <= maxUploadBytes
    and (A::inFlight(d.upload) iff d.uploadStatus == Uploading)
    and (d.uploadStatus == UploadPaused implies d.uploadResumable)
```

### Downloads enforce valid export formats, the 10 MiB files.export cap with files.download fallback, and explicit owner opt-in for acknowledgeAbuse

When a Workspace export exceeds the 10 MiB `files.export` limit (detected
pre-flight or via async HTTP 403 `exportSizeLimitExceeded`), Drive enters
`ExportLimitHit` and lets the owner fall back to Google Drive's long-running
`files.download` operation (`startExportFallback` -> `RunLongDownload`,
returning verified bytes through the managed client) or choose a smaller format.
Cancelling at the limit downloads nothing. Initial binary
downloads always pass `acknowledgeAbuse: false`; only an explicit owner
confirmation after Google's malware warning may retry with
`acknowledgeAbuse: true`.

```quint
pure def canStartDownload(d: Drive, itemId: int, kind: FileKind, format: ExportFormat, sizeBytes: int, by: Actor): bool =
  by == Owner and readableOnline(d) and canDownloadKind(kind) and validExportFormat(kind, format)
    and itemId > 0 and sizeBytes >= 0 and not(A::inFlight(d.transfer))

pure def startDownload(d: Drive, itemId: int, kind: FileKind, format: ExportFormat, sizeBytes: int, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(d.transfer.id + 1)))
  if (isWorkspaceKind(kind) and sizeBytes > exportLimitBytes)
    {
      state: {
        ...d,
        transferStatus: ExportLimitHit,
        transferItem: itemId,
        transferKind: kind,
        transferFormat: format,
        transferBytes: sizeBytes,
        transferViaDownloadOp: false,
        abuseAcknowledged: false,
        failure: ExportTooLarge,
      },
      out: List(),
    }
  else
    {
      state: {
        ...d,
        transfer: att,
        transferStatus: Downloading,
        transferItem: itemId,
        transferKind: kind,
        transferFormat: format,
        transferBytes: sizeBytes,
        transferViaDownloadOp: false,
        abuseAcknowledged: false,
        failure: NoFailure,
      },
      out: List(RunDownload({ attempt: att.id, account: d.account, item: itemId, kind: kind, format: format, acknowledgeAbuse: false })),
    }

pure def canStartExportFallback(d: Drive, by: Actor): bool =
  by == Owner and d.transferStatus == ExportLimitHit and readableOnline(d)
    and d.transferItem > 0 and isWorkspaceKind(d.transferKind) and validExportFormat(d.transferKind, d.transferFormat)
    and not(A::inFlight(d.transfer))

pure def startExportFallback(d: Drive, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(d.transfer.id + 1)))
  {
    state: {
      ...d,
      transfer: att,
      transferStatus: Downloading,
      transferViaDownloadOp: true,
      abuseAcknowledged: false,
      failure: NoFailure,
    },
    out: List(RunLongDownload({
      attempt: att.id,
      account: d.account,
      item: d.transferItem,
      kind: d.transferKind,
      format: d.transferFormat,
    })),
  }

pure def canDismissExportLimit(d: Drive, by: Actor): bool =
  by == Owner and d.transferStatus == ExportLimitHit

pure def dismissExportLimit(d: Drive, by: Actor): Drive =
  { ...d, transferStatus: NoTransfer, failure: NoFailure }

pure def canDownloadAbuseFlagged(d: Drive, attemptId: int): bool =
  A::canConclude(d.transfer, attemptId) and not(d.abuseAcknowledged) and not(d.transferViaDownloadOp) and not(isWorkspaceKind(d.transferKind))

pure def downloadAbuseFlagged(d: Drive, attemptId: int): Drive =
  {
    ...d,
    transfer: A::conclude(d.transfer, false, true),
    transferStatus: AbusePrompt,
    failure: AbuseWarning,
  }

pure def canConfirmAbuseDownload(d: Drive, by: Actor): bool =
  by == Owner and d.transferStatus == AbusePrompt and readableOnline(d)
    and d.transferItem > 0 and canDownloadKind(d.transferKind) and validExportFormat(d.transferKind, d.transferFormat)
    and not(isWorkspaceKind(d.transferKind))
    and not(A::inFlight(d.transfer))

pure def confirmAbuseDownload(d: Drive, by: Actor): Moved =
  val att = A::dispatch(A::record(A::plan(d.transfer.id + 1)))
  {
    state: { ...d, transfer: att, transferStatus: Downloading, transferViaDownloadOp: false, abuseAcknowledged: true, failure: NoFailure },
    out: List(RunDownload({
      attempt: att.id,
      account: d.account,
      item: d.transferItem,
      kind: d.transferKind,
      format: d.transferFormat,
      acknowledgeAbuse: true,
    })),
  }

pure def canDismissAbuseDownload(d: Drive, by: Actor): bool =
  by == Owner and d.transferStatus == AbusePrompt

pure def dismissAbuseDownload(d: Drive, by: Actor): Drive =
  { ...d, transferStatus: NoTransfer, abuseAcknowledged: false, failure: NoFailure }

pure def canDownloadEnded(d: Drive, attemptId: int): bool =
  A::canConclude(d.transfer, attemptId)

pure def downloadEnded(d: Drive, attemptId: int, confirmed: bool, known: bool, err: DriveFailure): Drive =
  val exportExceeded = not(confirmed) and known and not(d.transferViaDownloadOp) and isWorkspaceKind(d.transferKind) and err == ExportTooLarge
  {
    ...d,
    transfer: A::conclude(d.transfer, confirmed, known),
    transferStatus: if (confirmed and known) TransferDone else if (exportExceeded) ExportLimitHit else TransferFailed,
    failure: if (confirmed and known) NoFailure else if (exportExceeded) ExportTooLarge else err,
    transferViaDownloadOp: false,
    abuseAcknowledged: false,
  }

pure def alwaysTransferStatusMatchesFlight(d: Drive): bool =
  (A::inFlight(d.transfer) iff d.transferStatus == Downloading)
    and (d.abuseAcknowledged implies d.transferStatus == Downloading)
    and (d.transferViaDownloadOp implies d.transferStatus == Downloading)

pure def stepDownloadRespectsExportCapAndAbuseOptIn(before: Drive, via: str, after: Drive, out: List[Effect]): bool =
  out.every(e => match e {
    | RunDownload(r) =>
        canDownloadKind(r.kind)
          and validExportFormat(r.kind, r.format)
          and (isWorkspaceKind(r.kind) implies after.transferBytes <= exportLimitBytes)
          and (r.acknowledgeAbuse implies (via == "confirmAbuseDownload" and before.transferStatus == AbusePrompt))
    | RunLongDownload(r) =>
        via == "startExportFallback" and before.transferStatus == ExportLimitHit and isWorkspaceKind(r.kind) and validExportFormat(r.kind, r.format)
    | _ => true
  })
```

### Removing one or more selected items stages them in the same 5-second Undo window before committing to Trash

Items Drive refused to trash are kept, and retrying them opens the Undo window
again.

```quint
pure def canStageTrash(d: Drive, itemId: int, now: int, by: Actor): bool =
  by == Owner and writableOnline(d) and inWritableList(d) and itemId > 0 and now >= 0
    and d.trashUndo.holding != U::Held and not(A::inFlight(d.trashAttempt))

pure def stageTrash(d: Drive, itemId: int, now: int, by: Actor): Drive =
  { ...d, trashUndo: U::hold(now, trashWindowMs), trashTargets: Set(itemId) }

pure def canStageBatchTrash(d: Drive, now: int, by: Actor): bool =
  by == Owner and writableOnline(d) and inWritableList(d) and d.selectedIds.size() > 0 and now >= 0
    and d.trashUndo.holding != U::Held and not(A::inFlight(d.trashAttempt))

pure def stageBatchTrash(d: Drive, now: int, by: Actor): Drive =
  { ...d, trashUndo: U::hold(now, trashWindowMs), trashTargets: d.selectedIds, selectedIds: Set() }

pure def canUndoTrash(d: Drive, now: int, by: Actor): bool =
  by == Owner and U::canUndo(d.trashUndo, now)

pure def undoTrash(d: Drive, now: int, by: Actor): Drive =
  { ...d, trashUndo: U::undo(d.trashUndo), trashTargets: Set() }

pure def canReleaseTrash(d: Drive, now: int): bool =
  writableOnline(d) and U::canRelease(d.trashUndo, now) and d.trashTargets.size() > 0 and not(A::inFlight(d.trashAttempt))

pure def releaseTrash(d: Drive, now: int): Moved =
  val att = A::dispatch(A::record(A::plan(d.trashAttempt.id + 1)))
  {
    state: { ...d, trashUndo: U::release(d.trashUndo), trashAttempt: att },
    out: List(CommitTrash({ attempt: att.id, account: d.account, targets: d.trashTargets })),
  }

pure def canTrashEnded(d: Drive, attemptId: int): bool =
  A::canConclude(d.trashAttempt, attemptId)

pure def trashEnded(d: Drive, attemptId: int, confirmed: bool, known: bool): Drive =
  { ...d, trashAttempt: A::conclude(d.trashAttempt, confirmed, known), trashTargets: if (known and not(confirmed)) d.trashTargets else Set() }

pure def canRetryTrash(d: Drive, now: int, by: Actor): bool =
  by == Owner and writableOnline(d) and now >= 0 and d.trashAttempt.outcome == A::Refused
    and d.trashTargets.size() > 0 and d.trashUndo.holding != U::Held

pure def retryTrash(d: Drive, now: int, by: Actor): Drive =
  { ...d, trashUndo: U::hold(now, trashWindowMs) }

pure def stepTrashCommitsOnlyAfterUndoWindow(before: Drive, via: str, after: Drive, out: List[Effect]): bool =
  out.every(e => match e {
    | CommitTrash(c) => via == "releaseTrash" and before.trashUndo.holding == U::Held and after.trashUndo.holding == U::Released
    | _ => true
  })
```

### Remote write attempts require write access, and restart cuts off all in-flight work honestly

```quint
pure def restart(d: Drive): Drive =
  {
    ...d,
    drawerOpen: false,
    selectedIds: Set(),
    offlinePinned: Set(),
    pinVisit: d.pinVisit + 1,
    searchPause: R::noTypingPause,
    listing: R::retire(d.listing),
    mutation: if (A::inFlight(d.mutation)) A::cutOff(d.mutation) else A::plan(d.mutation.id),
    upload: A::cutOff(d.upload),
    uploadStatus: if (A::inFlight(d.upload) or d.uploadStatus == UploadPaused) UploadFailed else d.uploadStatus,
    transfer: A::cutOff(d.transfer),
    transferStatus: if (A::inFlight(d.transfer)) TransferFailed else d.transferStatus,
    transferViaDownloadOp: false,
    abuseAcknowledged: false,
    trashUndo: U::free,
    trashTargets: Set(),
    trashAttempt: A::cutOff(d.trashAttempt),
  }

pure def alwaysWriteFlightRequiresWriteAccess(d: Drive): bool =
  ((A::inFlight(d.mutation) or A::inFlight(d.upload) or A::inFlight(d.trashAttempt)) implies writableOnline(d))
    and (A::inFlight(d.transfer) implies readableOnline(d))

pure def stepRestartLeavesNothingInFlight(before: Drive, via: str, after: Drive): bool =
  via == "restart" implies (
    not(A::inFlight(after.mutation))
      and not(A::inFlight(after.upload))
      and after.uploadStatus != UploadPaused
      and not(A::inFlight(after.transfer))
      and not(A::inFlight(after.trashAttempt))
      and after.trashUndo.holding != U::Held
      and not(after.abuseAcknowledged)
      and not(after.transferViaDownloadOp)
  )
```

### An unapproved agent cannot mutate Drive, stage trash, pin offline, or confirm an abuse-flagged download

```quint
pure def lawAgentCannotMutateTrashOrAckAbuse(d: Drive, kind: MutationKind, target: int, targetKind: FileKind, dest: int, itemId: int, now: int): bool =
  not(canBeginMutation(d, kind, target, targetKind, dest, Agent))
    and not(canBatchMutation(d, kind, dest, Agent))
    and not(canStartUpload(d, UploadLocalFile, 1024, Agent))
    and not(canStageTrash(d, itemId, now, Agent))
    and not(canStageBatchTrash(d, now, Agent))
    and not(canRetryMutation(d, Agent))
    and not(canRetryTrash(d, now, Agent))
    and not(canConfirmAbuseDownload(d, Agent))
    and not(canStartExportFallback(d, Agent))
    and not(canToggleOfflinePin(d, itemId, targetKind, Agent))
    and not(canOfflinePinsRead(d, d.account, d.pinVisit, Set(), true, Agent))
    and not(canCopyItemLink(d, itemId, Agent))
    and not(canSendCopyOrPrint(d, itemId, targetKind, true, Agent))
    and not(canSendCopyOrPrint(d, itemId, targetKind, false, Agent))
    and not(canRequestWriteUpgrade(d, Agent))

pure val eval_refuse_canConfirmAbuseDownload = { by: Agent }
pure val eval_refuse_canStageTrash = { itemId: 1, now: 1000, by: Agent }
pure val eval_refuse_canStageBatchTrash = { now: 1000, by: Agent }
pure val eval_refuse_canRetryMutation = { by: Agent }
pure val eval_refuse_canRetryTrash = { now: 1000, by: Agent }
pure val eval_refuse_canBeginMutation = { kind: CreateFolder, target: 0, targetKind: DriveFolder, dest: 0, by: Agent }
pure val eval_refuse_canStartExportFallback = { by: Agent }
```

### Key Drive browsing, offline cache, read-only offline pin, pagination, export fallback, abuse opt-in, resumable upload and batch undo states are reachable

```quint
pure def sometimesOfflineCacheLoaded(d: Drive): bool = readiness(d) == OfflineMode and d.drawerView == OfflineView and d.listing.status == R::Loaded
pure def sometimesReadOnlyPinnedOffline(d: Drive): bool = readiness(d) == ReadOnly and d.offlinePinned.contains(1)
pure def sometimesPaginatedLoadMore(d: Drive): bool = d.pageCursor > 0 and d.listing.status == R::Loaded
pure def sometimesGrantNarrowedFlagged(d: Drive): bool = readiness(d) == ReadOnly and d.failure == GrantNarrowed
pure def sometimesExportFallbackConfirmed(d: Drive): bool = d.transferStatus == TransferDone and d.transferBytes > exportLimitBytes
pure def sometimesAbuseDownloadConfirmed(d: Drive): bool = d.transferStatus == Downloading and d.abuseAcknowledged
pure def sometimesResumableUploadResumed(d: Drive): bool = d.uploadResumable and d.uploadStatus == UploadDone
pure def sometimesBatchTrashCommitted(d: Drive): bool = d.trashAttempt.outcome == A::Confirmed
pure def sometimesTrashUndone(d: Drive): bool = d.trashUndo.holding == U::Undone

pure val eval_witness_sometimesOfflineCacheLoaded = (
  ("accountUpdated", true, 1, { read: true, write: false }, false, Owner),
  ("selectDrawerView", OfflineView, Owner),
  ("listingAnswered", 1, true, false, NoFailure, Owner),
)

pure val eval_witness_sometimesReadOnlyPinnedOffline = (
  ("accountUpdated", true, 1, { read: true, write: false }, true, Owner),
  ("toggleOfflinePin", 1, PdfFile, Owner),
  ("offlinePinsRead", 1, 1, Set(1), false, Owner),
)

pure val eval_witness_sometimesPaginatedLoadMore = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("listingAnswered", 1, true, true, NoFailure, Owner),
  ("loadMore", Owner),
  ("listingAnswered", 2, true, false, NoFailure, Owner),
)

pure val eval_witness_sometimesGrantNarrowedFlagged = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("accountUpdated", true, 1, { read: true, write: false }, true, Owner),
)

pure val eval_witness_sometimesExportFallbackConfirmed = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("startDownload", 1, GoogleDoc, ExportPdf, 15728640, Owner),
  ("startExportFallback", Owner),
  ("downloadEnded", 1, true, true, NoFailure, Owner),
)

pure val eval_witness_sometimesAbuseDownloadConfirmed = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("startDownload", 1, BinaryFile, ExportNative, 1024, Owner),
  ("downloadAbuseFlagged", 1, Owner),
  ("confirmAbuseDownload", Owner),
)

pure val eval_witness_sometimesResumableUploadResumed = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("startUpload", UploadLocalFile, 6291456, Owner),
  ("pauseUpload", Owner),
  ("resumeUpload", Owner),
  ("uploadEnded", 2, true, true, Owner),
)

pure val eval_witness_sometimesBatchTrashCommitted = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("toggleSelect", 1, Owner),
  ("stageBatchTrash", 1000, Owner),
  ("releaseTrash", 7000, Owner),
  ("trashEnded", 1, true, true, Owner),
)

pure val eval_witness_sometimesTrashUndone = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("stageTrash", 1, 1000, Owner),
  ("undoTrash", 1400, Owner),
)

pure val eval_witness_canRequestWriteUpgrade = (
  ("accountUpdated", true, 1, { read: true, write: false }, true, Owner),
  ("requestWriteUpgrade", Owner),
)

pure val eval_witness_canBatchMutation = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("toggleSelect", 1, Owner),
  ("batchMutation", ToggleStar, 0, Owner),
)

pure val eval_witness_canRetryMutation = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("beginMutation", RenameItem, 1, PdfFile, 0, Owner),
  ("mutationEnded", 1, false, true, Owner),
  ("retryMutation", Owner),
)

pure val eval_witness_canRetryTrash = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("stageTrash", 1, 1000, Owner),
  ("releaseTrash", 7000, Owner),
  ("trashEnded", 1, false, true, Owner),
  ("retryTrash", 8000, Owner),
)

pure val eval_witness_canStageBatchTrash = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("toggleSelect", 1, Owner),
  ("stageBatchTrash", 1000, Owner),
)

pure val eval_witness_canFlushSearch = (
  ("accountUpdated", true, 1, { read: true, write: true }, true, Owner),
  ("openSearch", Owner),
  ("updateSearch", "budget", { typeFilter: FilterDocs, person: 1, modified: Last7Days }, 1000, Owner),
  ("flushSearch", 1400, Owner),
)

pure val eval_witness_canCopyItemLink = (
  ("accountUpdated", true, 1, { read: true, write: false }, true, Owner),
  ("copyItemLink", 1, Owner),
)

pure val eval_witness_canSendCopyOrPrint = (
  ("accountUpdated", true, 1, { read: true, write: false }, true, Owner),
  ("sendCopyOrPrint", 1, PdfFile, true, Owner),
)
```
