# Drive viewer and Workspace editors

Full-screen viewers and structured editors opened from [Drive](./index.md):
Google Docs, Google Sheets and Google Slides editors alongside native viewers
for PDF, video, audio, images, plain text/code and sandboxed HTML (plus
read-only/export-only display for unconverted Office files, Google Drawings
and generic binaries). Each open binds to a connected Google account, marks
the screen private (`secret: true` so Ask Alpha screen context never scrapes
open documents without approval), takes a fresh viewer number and closes
exactly once. Late reads, PDF page renders or slide thumbnails are refused via
[Read](../../kit/read.md); dirty edits and revision conflicts use
[Draft](../../kit/draft.md); and saves run at most once through
[Attempt](../../kit/attempt.md).

Security and API boundaries enforced by this spec and its shell:
- Optimistic concurrency (`writeControl.requiredRevisionId`) applies strictly
  to Docs and Slides `batchUpdate`. Drive v3 has no `If-Match` or ETag header,
  so PlainText conflict detection is best-effort via `headRevisionId` right
  before `PATCH /upload`. Sheets API v4 has no `writeControl.requiredRevisionId`
  and uses bounded range updates with exponential HTTP 429 backoff.
- Unsupported public API operations are intentionally omitted: Docs has no
  `HorizontalRule` insert request, and Slides has no deck `ChangeTheme` or
  per-slide `ChangeLayout` mutation (`SlideProperties.layoutObjectId` is
  read-only; only `createSlide` accepts a layout from the deck's layouts, and
  per-slide background color uses `updatePageProperties.pageBackgroundFill`).
- `StreamingProxy` for media over 25 MiB uses authenticated HTTP `Range`
  requests. The shell assembles bounded bytes for playback and never embeds
  OAuth Bearer tokens in URLs.
- `ImageFile` enforces the 20 MiB WebView decode cap and renders via
  `<img src="blob:...">` (`blobSafe`), never mounting untrusted SVG inline.
- `HtmlFile` enforces the 512 KiB cap and renders inside DOMPurify +
  `<iframe sandbox>` (`sandboxed`), never entering edit mode.
- Slides thumbnail `contentUrl` works without a Bearer header as the original
  requester; never log `contentUrl` or pass it to the agent — cache raw image
  bytes only.
- Docs `insertInlineImage` and Slides `createImage` require verified public
  HTTPS URLs (rejecting RFC1918/loopback/link-local SSRF targets, <=2000
  chars, <=50 MB / 25 MP); because Google stores the inserted URI in the file
  (`content_uri` / `source_url`), any signed URL must name one object, expire
  quickly, and carry no reusable credential.
- Drive `revisions.list` covers both binary files and Workspace Docs, Sheets
  and Slides (via `exportLinks`, and `files.download?revisionId=` works for
  blobs, Docs and Sheets); only `keepForever` and `alt=media` are binary-only.
- Anchored comments and replies are supported across Docs, Sheets and Slides
  via `batchUpdate` (`insertComment` / `addCommentReply`), alongside Drive v3
  `comments.create` / `replies.create`.

## Story: Open, view and edit Drive files safely

> As the owner, I want every Drive file to open bound to my active Google
> account within safe memory bounds, close immediately on sign-out, account
> switch or revoked read access, preserve my edits across save failures or
> revision conflicts, and close cleanly without leaking resources.
> In the launcher, when I am offline, a pinned Workspace file opens
> as a read-only PDF. I can page through the saved copy without a network
> request or an editable document.

### The viewer holds account binding, privacy state, read/draft/save state, Workspace editor state and native viewer controls

```quint
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import draft as D from "../../kit/draft"
import actor.* from "../../kit/actor"
import access.* from "./access"

type ViewModeState = Viewing | Editing | ConflictRefresh
type ViewerError = ViewerOk | ViewerTooLarge | ViewerUnsupported | ViewerRateLimited | ViewerOffline | ViewerFailed
type MediaTransport = NoMedia | BlobMedia | StreamingProxy
type DocAction = DocEditText | DocFormat | DocInsert | DocComment
type SheetMutation = SheetAddTab | SheetDuplicateTab | SheetRenameTab | SheetDeleteTab | SheetFreezeToggle | SheetSortFilter | SheetFormatCell
type SlideMutation = SlideAdd | SlideDuplicate | SlideDelete | SlideReorder | SlideChangeBackground

type Viewer = {
  viewerId: int,
  viewers: int,
  account: int,
  itemId: int,
  kind: FileKind,
  writable: bool,
  offlineAvailable: bool,
  secret: bool,
  sizeBytes: int,
  content: R::Read,
  draft: D::Draft,
  saveAttempt: A::Attempt,
  mode: ViewModeState,
  loadError: ViewerError,
  requiredRevisionId: int,
  docTabCount: int,
  activeDocTab: int,
  commentsOpen: bool,
  undoDepth: int,
  redoDepth: int,
  sheetCount: int,
  activeSheet: int,
  activeRow: int,
  activeCol: int,
  windowEndRow: int,
  rateLimitBackoffMs: int,
  previousBackoffMs: int,
  slideCount: int,
  activeSlide: int,
  notesOpen: bool,
  presenting: bool,
  thumbRead: R::Read,
  pdfPage: int,
  pdfPages: int,
  pdfDraw: R::Read,
  pdfZoomPct: int,
  pdfSearching: bool,
  mediaTransport: MediaTransport,
  playing: bool,
  positionSec: int,
  durationSec: int,
  speedTenths: int,
  imageZoomPct: int,
  blobSafe: bool,
  sandboxed: bool,
}

type Effect =
  | CloseViewer({ viewerId: int, account: int, itemId: int })
  | LoadContent({ ticket: int, viewerId: int, account: int, itemId: int, kind: FileKind, windowEndRow: int, transport: MediaTransport })
  | SaveContent({ attempt: int, viewerId: int, account: int, itemId: int, kind: FileKind, requiredRevisionId: int })
  | DrawPdfPage({ ticket: int, viewerId: int, account: int, itemId: int, page: int })
  | FetchSlideThumb({ ticket: int, viewerId: int, account: int, itemId: int, slide: int })

type Moved = { state: Viewer, out: List[Effect] }

pure val initialSheetWindowRows = 200
pure val maxSheetWindowRows = 2000
pure val maxBackoffMs = 32000

pure val initial: Viewer = {
  viewerId: 0,
  viewers: 0,
  account: 0,
  itemId: 0,
  kind: BinaryFile,
  writable: false,
  offlineAvailable: false,
  secret: false,
  sizeBytes: 0,
  content: R::unread,
  draft: D::blank,
  saveAttempt: A::plan(0),
  mode: Viewing,
  loadError: ViewerOk,
  requiredRevisionId: 0,
  docTabCount: 0,
  activeDocTab: 0,
  commentsOpen: false,
  undoDepth: 0,
  redoDepth: 0,
  sheetCount: 0,
  activeSheet: 0,
  activeRow: 1,
  activeCol: 1,
  windowEndRow: initialSheetWindowRows,
  rateLimitBackoffMs: 0,
  previousBackoffMs: 0,
  slideCount: 0,
  activeSlide: 0,
  notesOpen: false,
  presenting: false,
  thumbRead: R::unread,
  pdfPage: 0,
  pdfPages: 0,
  pdfDraw: R::unread,
  pdfZoomPct: 100,
  pdfSearching: false,
  mediaTransport: NoMedia,
  playing: false,
  positionSec: 0,
  durationSec: 0,
  speedTenths: 10,
  imageZoomPct: 100,
  blobSafe: false,
  sandboxed: false,
}

pure def isOpen(v: Viewer): bool = v.viewerId != 0
pure def isLoaded(v: Viewer): bool = isOpen(v) and v.content.status == R::Loaded

pure def supportsRevisionConflict(k: FileKind): bool =
  k == GoogleDoc or k == GoogleSlide or k == PlainTextFile

pure def viewerKindFor(kind: FileKind, online: bool, offlineAvailable: bool): FileKind =
  if (not(online) and offlineAvailable and isWorkspaceKind(kind)) PdfFile else kind

pure def lawPinnedWorkspaceOpensAsPdf(kind: FileKind): bool =
  isWorkspaceKind(kind) implies
    (viewerKindFor(kind, false, true) == PdfFile and not(isEditableKind(viewerKindFor(kind, false, true))))

pure def exceedsNativeCap(kind: FileKind, sizeBytes: int): bool =
  (kind == PdfFile and sizeBytes > pdfLimitBytes)
    or (kind == ImageFile and sizeBytes > imageLimitBytes)
    or (kind == PlainTextFile and sizeBytes > plainTextLimitBytes)
    or (kind == HtmlFile and sizeBytes > htmlLimitBytes)

pure def transportFor(kind: FileKind, sizeBytes: int): MediaTransport =
  if (not(isMediaKind(kind))) NoMedia
  else if (sizeBytes > mediaBlobLimitBytes) StreamingProxy
  else BlobMedia

pure def closingOut(v: Viewer): List[Effect] =
  if (isOpen(v)) List(CloseViewer({ viewerId: v.viewerId, account: v.account, itemId: v.itemId })) else List()

pure def closedStateFor(keepViewers: int, v: Viewer): Viewer =
  {
    ...initial,
    viewers: keepViewers,
    content: R::drop(v.content),
    saveAttempt: A::cutOff(v.saveAttempt),
    thumbRead: R::drop(v.thumbRead),
    pdfDraw: R::drop(v.pdfDraw),
  }
```

### What the simulator tries

```quint
pure val accountValues = Set(0, 1, 2)
pure val itemIdValues = Set(1)
pure val ticketValues = Set(1, 2, 3)
pure val attemptIdValues = Set(1, 2)
pure val revisionValues = Set(1, 2)
pure val sizeBytesValues = Set(1024, 22000000, 30000000)
pure val kindValues = Set(GoogleDoc, GoogleSheet, GoogleSlide, PdfFile, VideoFile, ImageFile, PlainTextFile, HtmlFile, OfficeFile)
pure val errValues = Set(ViewerOk, ViewerFailed)
pure val pageValues = Set(1, 2)
pure val pagesValues = Set(3)
pure val tabCountValues = Set(2)
pure val tabIdxValues = Set(1, 2)
pure val sheetCountValues = Set(2)
pure val sheetIdxValues = Set(1, 2)
pure val rowValues = Set(1, 2)
pure val colValues = Set(1, 2)
pure val slideCountValues = Set(2)
pure val slideIdxValues = Set(1, 2)
pure val zoomValues = Set(100, 200)
pure val secValues = Set(0, 15)
pure val durationValues = Set(60)
pure val speedValues = Set(10, 15)
```

### Opening a file binds it to the active account, checks native caps (including 20 MiB Image cap), assigns a fresh viewer number and closes any prior viewer once

```quint
pure def canOpenViewer(v: Viewer, account: int, itemId: int, kind: FileKind, writable: bool, offlineAvailable: bool, sizeBytes: int, revision: int, by: Actor): bool =
  by == Owner and account > 0 and itemId > 0 and kind != DriveFolder and sizeBytes >= 0 and revision > 0

pure def openViewer(v: Viewer, account: int, itemId: int, kind: FileKind, writable: bool, offlineAvailable: bool, sizeBytes: int, revision: int, by: Actor): Moved =
  val nextId = v.viewers + 1
  val transport = transportFor(kind, sizeBytes)
  val tooLarge = exceedsNativeCap(kind, sizeBytes)
  val nextContent = if (tooLarge) R::drop(v.content) else R::ask(v.content)
  val nextDraft: D::Draft = { sync: D::Kept, edits: 0, carried: 0, base: revision }
  val nextState: Viewer = {
    ...initial,
    viewerId: nextId,
    viewers: nextId,
    account: account,
    itemId: itemId,
    kind: kind,
    writable: writable and isEditableKind(kind),
    offlineAvailable: offlineAvailable,
    secret: true,
    sizeBytes: sizeBytes,
    content: nextContent,
    draft: nextDraft,
    saveAttempt: A::cutOff(v.saveAttempt),
    mode: Viewing,
    loadError: if (tooLarge) ViewerTooLarge else ViewerOk,
    requiredRevisionId: revision,
    docTabCount: if (kind == GoogleDoc) 1 else 0,
    activeDocTab: if (kind == GoogleDoc) 1 else 0,
    sheetCount: if (kind == GoogleSheet) 1 else 0,
    activeSheet: if (kind == GoogleSheet) 1 else 0,
    slideCount: if (kind == GoogleSlide) 1 else 0,
    activeSlide: if (kind == GoogleSlide) 1 else 0,
    thumbRead: R::drop(v.thumbRead),
    pdfDraw: R::drop(v.pdfDraw),
    mediaTransport: transport,
    blobSafe: kind == ImageFile,
    sandboxed: kind == HtmlFile,
  }
  val loadOut =
    if (tooLarge) List()
    else List(LoadContent({
      ticket: nextContent.ticket,
      viewerId: nextId,
      account: account,
      itemId: itemId,
      kind: kind,
      windowEndRow: initialSheetWindowRows,
      transport: transport,
    }))
  { state: nextState, out: closingOut(v).concat(loadOut) }

pure def canCloseViewer(v: Viewer, by: Actor): bool =
  by == Owner and isOpen(v)

pure def closeViewer(v: Viewer, by: Actor): Moved =
  { state: closedStateFor(v.viewers, v), out: closingOut(v) }
```

### Account sign-out, account switch, revoked read access, offline loss (for non-offline files) and restart close the viewer and cut off in-flight saves; revoked write access drops Editing cleanly

```quint
pure def canSyncAccess(v: Viewer, signedIn: bool, account: int, grant: DriveGrant, online: bool): bool =
  account >= 0 and (signedIn implies account > 0) and (not(signedIn) implies account == 0)

pure def syncAccess(v: Viewer, signedIn: bool, account: int, grant: DriveGrant, online: bool): Moved =
  val keepOpen = isOpen(v) and signedIn and account == v.account and allowsDrive(grant, DriveRead) and (online or v.offlineAvailable)
  val keepWrite = online and allowsDrive(grant, DriveWrite)
  if (not(isOpen(v)))
    { state: v, out: List() }
  else if (not(keepOpen))
    { state: closedStateFor(v.viewers, v), out: closingOut(v) }
  else if (not(keepWrite))
    {
      state: {
        ...v,
        writable: false,
        mode: if (v.draft.sync == D::Conflicted) ConflictRefresh else Viewing,
        draft: D::interrupt(v.draft),
        saveAttempt: A::cutOff(v.saveAttempt),
        loadError: if (not(online)) ViewerOffline else v.loadError,
      },
      out: List(),
    }
  else
    { state: v, out: List() }

pure def restart(v: Viewer): Moved =
  { state: closedStateFor(v.viewers, v), out: closingOut(v) }
```

### Content answers only the newest ticket and initializes format-specific viewer bounds

Reading a file again, as loading more rows of a Sheet does, stays on the Docs or
Sheets tab that is open. When more rows cannot be loaded, the Sheet stays loaded
with the rows it had, and more may be asked for again.

```quint
pure def canContentLoaded(v: Viewer, ticket: int, ok: bool, err: ViewerError, pages: int, duration: int, tabCount: int, sheetCount: int, slideCount: int): bool =
  isOpen(v) and R::canAnswer(v.content, ticket)
    and (ok implies (
      (v.kind == PdfFile implies pages >= 1)
        and (isMediaKind(v.kind) implies duration >= 0)
        and (v.kind == GoogleDoc implies tabCount >= 1)
        and (v.kind == GoogleSheet implies sheetCount >= 1)
        and (v.kind == GoogleSlide implies slideCount >= 1)
    ))

pure def contentLoaded(v: Viewer, ticket: int, ok: bool, err: ViewerError, pages: int, duration: int, tabCount: int, sheetCount: int, slideCount: int): Moved =
  val keptRows = not(ok) and v.kind == GoogleSheet and v.windowEndRow >= 2 * initialSheetWindowRows
  val nextContent = R::answer(v.content, ok or keptRows)
  val draw = R::ask(v.pdfDraw)
  val thumb = R::ask(v.thumbRead)
  val nextState: Viewer = {
    ...v,
    content: nextContent,
    loadError: if (ok) ViewerOk else if (keptRows) v.loadError else if (err == ViewerOk) ViewerFailed else err,
    windowEndRow: if (keptRows) v.windowEndRow - initialSheetWindowRows else v.windowEndRow,
    pdfPages: if (ok and v.kind == PdfFile) pages else v.pdfPages,
    pdfPage: if (ok and v.kind == PdfFile) 1 else v.pdfPage,
    pdfDraw: if (ok and v.kind == PdfFile) draw else v.pdfDraw,
    docTabCount: if (ok and v.kind == GoogleDoc) tabCount else v.docTabCount,
    activeDocTab: if (ok and v.kind == GoogleDoc) (if (v.activeDocTab >= 1 and v.activeDocTab <= tabCount) v.activeDocTab else 1) else v.activeDocTab,
    slideCount: if (ok and v.kind == GoogleSlide) slideCount else v.slideCount,
    activeSlide: if (ok and v.kind == GoogleSlide) 1 else v.activeSlide,
    thumbRead: if (ok and v.kind == GoogleSlide) thumb else v.thumbRead,
    sheetCount: if (ok and v.kind == GoogleSheet) sheetCount else v.sheetCount,
    activeSheet: if (ok and v.kind == GoogleSheet) (if (v.activeSheet >= 1 and v.activeSheet <= sheetCount) v.activeSheet else 1) else v.activeSheet,
    durationSec: if (ok and isMediaKind(v.kind)) duration else v.durationSec,
    positionSec: if (ok and isMediaKind(v.kind)) 0 else v.positionSec,
  }
  val nextOut =
    if (ok and v.kind == PdfFile) List(DrawPdfPage({ ticket: draw.ticket, viewerId: v.viewerId, account: v.account, itemId: v.itemId, page: 1 }))
    else if (ok and v.kind == GoogleSlide) List(FetchSlideThumb({ ticket: thumb.ticket, viewerId: v.viewerId, account: v.account, itemId: v.itemId, slide: 1 }))
    else List()
  { state: nextState, out: nextOut }
```

## Story: Edit Docs, Sheets, Slides and Plain Text with conflict safety

> As the owner, I want to enter and exit Edit mode (or discard unsaved
> drafts), switch Docs tabs, undo and redo edits, save with Docs/Slides
> optimistic concurrency (`requiredRevisionId`), re-fetch server content upon
> conflict resolution so UTF-16 indices never desync, and recover cleanly from
> save failures or Workspace HTTP 429 rate-limit backoff.
> Every viewer and editor (including Google Sheets) keeps a clear Back (`<`)
> button in the top-left of its header rather than replacing it with a
> checkmark, placing any save or synced indicator separately. In Google Docs,
> the lower-right Edit button enters and focuses Edit mode when writable (and
> offers to grant Drive write access when the account is read-only instead of
> failing silently), and Done editing saves unsaved changes and returns to
> reading mode.

### Entering edit mode requires a loaded writable editable file; edits and discarding keep Draft and undo/redo in sync

```quint
pure def canEnterEdit(v: Viewer, by: Actor): bool =
  by == Owner and isLoaded(v) and v.writable and isEditableKind(v.kind) and v.mode == Viewing and not(v.presenting)

pure def enterEdit(v: Viewer, by: Actor): Viewer =
  { ...v, mode: Editing }

pure def canExitEdit(v: Viewer, by: Actor): bool =
  by == Owner and v.mode == Editing and not(D::unsaved(v.draft))

pure def exitEdit(v: Viewer, by: Actor): Viewer =
  { ...v, mode: Viewing, commentsOpen: false }

pure def canDiscardDraft(v: Viewer, by: Actor): bool =
  by == Owner and v.mode == Editing and not(A::inFlight(v.saveAttempt))

pure def discardDraft(v: Viewer, by: Actor): Viewer =
  {
    ...v,
    draft: { sync: D::Kept, edits: 0, carried: 0, base: v.requiredRevisionId },
    mode: Viewing,
    undoDepth: 0,
    redoDepth: 0,
    commentsOpen: false,
  }

pure def canSelectDocTab(v: Viewer, tabIdx: int, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == GoogleDoc and tabIdx >= 1 and tabIdx <= v.docTabCount and tabIdx != v.activeDocTab

pure def selectDocTab(v: Viewer, tabIdx: int, by: Actor): Viewer =
  { ...v, activeDocTab: tabIdx }

pure def canApplyDocEdit(v: Viewer, docAct: DocAction, by: Actor): bool =
  by == Owner and v.mode == Editing and isLoaded(v) and v.writable and v.kind == GoogleDoc

pure def applyDocEdit(v: Viewer, docAct: DocAction, by: Actor): Viewer =
  {
    ...v,
    draft: D::edit(v.draft),
    undoDepth: v.undoDepth + 1,
    redoDepth: 0,
    commentsOpen: if (docAct == DocComment) true else v.commentsOpen,
  }

pure def canApplyGridOrTextEdit(v: Viewer, by: Actor): bool =
  by == Owner and v.mode == Editing and isLoaded(v) and v.writable
    and (v.kind == GoogleSheet or v.kind == GoogleSlide or v.kind == PlainTextFile)

pure def applyGridOrTextEdit(v: Viewer, by: Actor): Viewer =
  { ...v, draft: D::edit(v.draft), undoDepth: v.undoDepth + 1, redoDepth: 0 }

pure def canUndoEdit(v: Viewer, by: Actor): bool =
  by == Owner and v.mode == Editing and isLoaded(v) and v.undoDepth > 0

pure def undoEdit(v: Viewer, by: Actor): Viewer =
  { ...v, draft: D::edit(v.draft), undoDepth: v.undoDepth - 1, redoDepth: v.redoDepth + 1 }

pure def canRedoEdit(v: Viewer, by: Actor): bool =
  by == Owner and v.mode == Editing and isLoaded(v) and v.redoDepth > 0

pure def redoEdit(v: Viewer, by: Actor): Viewer =
  { ...v, draft: D::edit(v.draft), undoDepth: v.undoDepth + 1, redoDepth: v.redoDepth - 1 }

pure def canToggleComments(v: Viewer, by: Actor): bool =
  by == Owner and isLoaded(v) and isEditableWorkspaceKind(v.kind) and not(v.presenting)

pure def toggleComments(v: Viewer, by: Actor): Viewer =
  { ...v, commentsOpen: not(v.commentsOpen) }
```

### Saving carries requiredRevisionId, handles landing, generic failure without wedging, Docs/Slides/Text conflict with content reload, and Workspace 429 backoff

Discovered by simulation: if a save conflict arrives while Slides is in
Present mode, exiting Present mode immediately ensures conflict resolution
never returns to Editing while still presenting. Resolving a conflict emits
`LoadContent` so the latest server revision and Docs UTF-16 indices are
fetched before further edits. Losing write access preserves a conflict. The
owner can still reload, but keeping local edits requires write access.
Consecutive throttles double the delay from one second up to 32 seconds.
A landed save resets that history.

```quint
pure def canSaveDraft(v: Viewer, by: Actor): bool =
  by == Owner and v.mode == Editing and isLoaded(v) and v.writable and D::canSave(v.draft)
    and not(A::inFlight(v.saveAttempt)) and v.rateLimitBackoffMs == 0

pure def saveDraft(v: Viewer, by: Actor): Moved =
  val nextDraft = D::save(v.draft)
  val att = A::dispatch(A::record(A::plan(v.saveAttempt.id + 1)))
  {
    state: { ...v, draft: nextDraft, saveAttempt: att },
    out: List(SaveContent({
      attempt: att.id,
      viewerId: v.viewerId,
      account: v.account,
      itemId: v.itemId,
      kind: v.kind,
      requiredRevisionId: v.requiredRevisionId,
    })),
  }

pure def canSaveLanded(v: Viewer, attemptId: int): bool =
  isOpen(v) and D::canLand(v.draft) and A::canConclude(v.saveAttempt, attemptId)

pure def saveLanded(v: Viewer, attemptId: int): Viewer =
  val nextDraft = D::land(v.draft)
  {
    ...v,
    draft: nextDraft,
    saveAttempt: A::conclude(v.saveAttempt, true, true),
    requiredRevisionId: nextDraft.base,
    rateLimitBackoffMs: 0,
    previousBackoffMs: 0,
    loadError: ViewerOk,
  }

pure def canSaveFailed(v: Viewer, attemptId: int): bool =
  isOpen(v) and D::canLand(v.draft) and A::canConclude(v.saveAttempt, attemptId)

pure def saveFailed(v: Viewer, attemptId: int, err: ViewerError, known: bool): Viewer =
  {
    ...v,
    draft: D::interrupt(v.draft),
    saveAttempt: A::conclude(v.saveAttempt, false, known),
    loadError: if (err == ViewerOk) ViewerFailed else err,
  }

pure def canSaveConflicted(v: Viewer, attemptId: int, serverRevision: int): bool =
  isOpen(v) and supportsRevisionConflict(v.kind) and D::canLand(v.draft)
    and A::canConclude(v.saveAttempt, attemptId) and serverRevision > v.requiredRevisionId

pure def saveConflicted(v: Viewer, attemptId: int, serverRevision: int): Viewer =
  val nextDraft = D::collide(v.draft, serverRevision)
  {
    ...v,
    draft: nextDraft,
    saveAttempt: A::conclude(v.saveAttempt, false, true),
    requiredRevisionId: serverRevision,
    mode: ConflictRefresh,
    presenting: false,
  }

pure def canResolveConflict(v: Viewer, keepMine: bool, by: Actor): bool =
  by == Owner and v.mode == ConflictRefresh and D::canChoose(v.draft) and isOpen(v) and (v.writable or not(keepMine))

pure def resolveConflict(v: Viewer, keepMine: bool, by: Actor): Moved =
  val nextDraft = if (keepMine) D::keepMine(v.draft) else D::takeSaved(v.draft)
  val asked = R::ask(v.content)
  {
    state: { ...v, draft: nextDraft, mode: Viewing, presenting: false, content: asked },
    out: List(LoadContent({
      ticket: asked.ticket,
      viewerId: v.viewerId,
      account: v.account,
      itemId: v.itemId,
      kind: v.kind,
      windowEndRow: v.windowEndRow,
      transport: v.mediaTransport,
    })),
  }

pure def canSaveRateLimited(v: Viewer, attemptId: int): bool =
  isOpen(v) and isEditableWorkspaceKind(v.kind) and D::canLand(v.draft) and A::canConclude(v.saveAttempt, attemptId)

pure def saveRateLimited(v: Viewer, attemptId: int): Viewer =
  val nextBackoff =
    if (v.previousBackoffMs == 0) 1000
    else if (v.previousBackoffMs * 2 > maxBackoffMs) maxBackoffMs
    else v.previousBackoffMs * 2
  {
    ...v,
    draft: D::interrupt(v.draft),
    saveAttempt: A::conclude(v.saveAttempt, false, true),
    rateLimitBackoffMs: nextBackoff,
    previousBackoffMs: nextBackoff,
    loadError: ViewerRateLimited,
  }

pure def canBackoffElapsed(v: Viewer): bool =
  isOpen(v) and isEditableWorkspaceKind(v.kind) and v.rateLimitBackoffMs > 0

pure def backoffElapsed(v: Viewer): Viewer =
  { ...v, rateLimitBackoffMs: 0, loadError: ViewerOk }
```

### Sheets manages tabs, cell selection, duplicate/freeze/sort/filter/format mutations and bounded range windowing without clobbering unsaved edits

```quint
pure def canSelectSheetCell(v: Viewer, sheetIdx: int, row: int, col: int, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == GoogleSheet
    and sheetIdx >= 1 and sheetIdx <= v.sheetCount
    and row >= 1 and row <= v.windowEndRow and col >= 1 and col <= 50

pure def selectSheetCell(v: Viewer, sheetIdx: int, row: int, col: int, by: Actor): Viewer =
  { ...v, activeSheet: sheetIdx, activeRow: row, activeCol: col }

pure def canMutateSheetTabs(v: Viewer, mut: SheetMutation, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == GoogleSheet and v.mode == Editing and v.writable
    and (mut != SheetDeleteTab or v.sheetCount > 1)

pure def mutateSheetTabs(v: Viewer, mut: SheetMutation, by: Actor): Viewer =
  val nextCount =
    if (mut == SheetAddTab or mut == SheetDuplicateTab) v.sheetCount + 1
    else if (mut == SheetDeleteTab) v.sheetCount - 1
    else v.sheetCount
  val nextActive =
    if (mut == SheetAddTab or mut == SheetDuplicateTab) nextCount
    else if (v.activeSheet > nextCount) nextCount
    else v.activeSheet
  { ...v, sheetCount: nextCount, activeSheet: nextActive, draft: D::edit(v.draft), undoDepth: v.undoDepth + 1, redoDepth: 0 }

pure def canExpandSheetWindow(v: Viewer, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == GoogleSheet and v.windowEndRow < maxSheetWindowRows
    and not(D::unsaved(v.draft)) and not(A::inFlight(v.saveAttempt))

pure def expandSheetWindow(v: Viewer, by: Actor): Moved =
  val nextEnd = if (v.windowEndRow + initialSheetWindowRows > maxSheetWindowRows) maxSheetWindowRows else v.windowEndRow + initialSheetWindowRows
  val asked = R::ask(v.content)
  {
    state: { ...v, windowEndRow: nextEnd, content: asked },
    out: List(LoadContent({
      ticket: asked.ticket,
      viewerId: v.viewerId,
      account: v.account,
      itemId: v.itemId,
      kind: GoogleSheet,
      windowEndRow: nextEnd,
      transport: NoMedia,
    })),
  }
```

### Slides navigates and mutates the filmstrip, fetches and refreshes expiring thumbnails via Read, toggles speaker notes and enters Present mode

```quint
pure def canSelectSlide(v: Viewer, slideIdx: int, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == GoogleSlide and slideIdx >= 1 and slideIdx <= v.slideCount and slideIdx != v.activeSlide

pure def selectSlide(v: Viewer, slideIdx: int, by: Actor): Moved =
  val thumb = R::ask(v.thumbRead)
  {
    state: { ...v, activeSlide: slideIdx, thumbRead: thumb },
    out: List(FetchSlideThumb({ ticket: thumb.ticket, viewerId: v.viewerId, account: v.account, itemId: v.itemId, slide: slideIdx })),
  }

pure def canRefreshSlideThumb(v: Viewer, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == GoogleSlide and v.thumbRead.status != R::Loading

pure def refreshSlideThumb(v: Viewer, by: Actor): Moved =
  val thumb = R::ask(v.thumbRead)
  {
    state: { ...v, thumbRead: thumb },
    out: List(FetchSlideThumb({ ticket: thumb.ticket, viewerId: v.viewerId, account: v.account, itemId: v.itemId, slide: v.activeSlide })),
  }

pure def canSlideThumbLoaded(v: Viewer, ticket: int): bool =
  isOpen(v) and v.kind == GoogleSlide and R::canAnswer(v.thumbRead, ticket)

pure def slideThumbLoaded(v: Viewer, ticket: int, ok: bool): Viewer =
  { ...v, thumbRead: R::answer(v.thumbRead, ok) }

pure def canMutateSlideFilmstrip(v: Viewer, mut: SlideMutation, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == GoogleSlide and v.mode == Editing and v.writable and not(v.presenting)
    and (mut != SlideDelete or v.slideCount > 1)
    and (mut != SlideReorder or v.slideCount > 1)

pure def mutateSlideFilmstrip(v: Viewer, mut: SlideMutation, by: Actor): Viewer =
  val nextCount =
    if (mut == SlideAdd or mut == SlideDuplicate) v.slideCount + 1
    else if (mut == SlideDelete) v.slideCount - 1
    else v.slideCount
  val nextActive =
    if (mut == SlideAdd or mut == SlideDuplicate) nextCount
    else if (v.activeSlide > nextCount) nextCount
    else v.activeSlide
  { ...v, slideCount: nextCount, activeSlide: nextActive, thumbRead: R::drop(v.thumbRead), draft: D::edit(v.draft), undoDepth: v.undoDepth + 1, redoDepth: 0 }

pure def canToggleSpeakerNotes(v: Viewer, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == GoogleSlide

pure def toggleSpeakerNotes(v: Viewer, by: Actor): Viewer =
  { ...v, notesOpen: not(v.notesOpen) }

pure def canTogglePresent(v: Viewer, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == GoogleSlide and v.mode != ConflictRefresh

pure def togglePresent(v: Viewer, by: Actor): Viewer =
  { ...v, presenting: not(v.presenting), mode: Viewing, commentsOpen: false }
```

## Story: View PDF, media, images, text and sandboxed HTML safely

> As the owner, I want PDF pages drawn through the isolated worker, video and
> audio playback controls with streaming proxy above 25 MiB, safe image zoom
> within 20 MiB, and sandboxed HTML preview that can never enter edit mode.

### PDF pages render through Read tickets within the page count, with zoom and in-document search

```quint
pure def canGoPdfPage(v: Viewer, page: int, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == PdfFile and page >= 1 and page <= v.pdfPages and page != v.pdfPage

pure def goPdfPage(v: Viewer, page: int, by: Actor): Moved =
  val draw = R::ask(v.pdfDraw)
  {
    state: { ...v, pdfPage: page, pdfDraw: draw },
    out: List(DrawPdfPage({ ticket: draw.ticket, viewerId: v.viewerId, account: v.account, itemId: v.itemId, page: page })),
  }

pure def canPdfPageDrawn(v: Viewer, ticket: int): bool =
  isOpen(v) and v.kind == PdfFile and R::canAnswer(v.pdfDraw, ticket)

pure def pdfPageDrawn(v: Viewer, ticket: int, ok: bool): Viewer =
  { ...v, pdfDraw: R::answer(v.pdfDraw, ok) }

pure def canSetPdfZoom(v: Viewer, zoom: int, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == PdfFile and zoom >= 50 and zoom <= 300

pure def setPdfZoom(v: Viewer, zoom: int, by: Actor): Viewer =
  { ...v, pdfZoomPct: zoom }

pure def canTogglePdfSearch(v: Viewer, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == PdfFile

pure def togglePdfSearch(v: Viewer, by: Actor): Viewer =
  { ...v, pdfSearching: not(v.pdfSearching) }
```

### Video and audio control play, seek and speed; images zoom safely as blobs

```quint
pure def canControlMedia(v: Viewer, playing: bool, sec: int, speed: int, by: Actor): bool =
  by == Owner and isLoaded(v) and isMediaKind(v.kind)
    and sec >= 0 and sec <= v.durationSec
    and (speed == 5 or speed == 10 or speed == 15 or speed == 20)

pure def controlMedia(v: Viewer, playing: bool, sec: int, speed: int, by: Actor): Viewer =
  { ...v, playing: playing, positionSec: sec, speedTenths: speed }

pure def canSetImageZoom(v: Viewer, zoom: int, by: Actor): bool =
  by == Owner and isLoaded(v) and v.kind == ImageFile and zoom >= 100 and zoom <= 400

pure def setImageZoom(v: Viewer, zoom: int, by: Actor): Viewer =
  { ...v, imageZoomPct: zoom }
```

### Viewer invariants enforce account binding, privacy, size caps, safe rendering, Docs revision concurrency, single close and owner-only edits

Discovered by the proof: `writable` is true only for editable kinds in every
reachable state, and safe rendering flags (`sandboxed`, `blobSafe`,
`mediaTransport`) and native size caps hold as soon as a viewer opens or
loads, not only after loading completes.

```quint
pure def alwaysViewerNumberedAndPrivate(v: Viewer): bool =
  v.viewerId >= 0 and v.viewerId <= v.viewers
    and (isOpen(v) implies (v.account > 0 and v.secret))
    and (not(isOpen(v)) implies (v.account == 0 and not(v.secret)))

pure def alwaysEditingRequiresWritableEditableFile(v: Viewer): bool =
  (v.writable implies isEditableKind(v.kind))
    and (v.mode == Editing implies (isOpen(v) and v.writable and isEditableKind(v.kind) and not(v.presenting)))
    and ((v.mode == ConflictRefresh) iff (v.draft.sync == D::Conflicted))
    and (v.draft.sync == D::Saving iff A::inFlight(v.saveAttempt))

pure def alwaysDocsRevisionMatchesDraftBase(v: Viewer): bool =
  isOpen(v) implies v.requiredRevisionId == v.draft.base

pure def alwaysWorkspaceAndPdfBoundsHold(v: Viewer): bool =
  ((isOpen(v) and v.kind == GoogleDoc) implies (v.docTabCount >= 1 and v.activeDocTab >= 1 and v.activeDocTab <= v.docTabCount))
    and ((isOpen(v) and v.kind == GoogleSheet) implies (
      v.sheetCount >= 1 and v.activeSheet >= 1 and v.activeSheet <= v.sheetCount
        and v.windowEndRow >= initialSheetWindowRows and v.windowEndRow <= maxSheetWindowRows
    ))
    and ((isOpen(v) and isEditableWorkspaceKind(v.kind)) implies (v.rateLimitBackoffMs >= 0 and v.rateLimitBackoffMs <= maxBackoffMs and v.previousBackoffMs >= 0 and v.previousBackoffMs <= maxBackoffMs))
    and ((isOpen(v) and v.kind == GoogleSlide) implies (
      v.slideCount >= 1 and v.activeSlide >= 1 and v.activeSlide <= v.slideCount
    ))
    and ((isLoaded(v) and v.kind == PdfFile) implies (v.pdfPages >= 1 and v.pdfPage >= 1 and v.pdfPage <= v.pdfPages))

pure def alwaysNativeCapsAndSandboxingHold(v: Viewer): bool =
  isOpen(v) implies (
    ((v.content.status == R::Loading or v.content.status == R::Loaded or v.mode == Editing or v.mode == ConflictRefresh or v.draft.sync == D::Saving) implies not(exceedsNativeCap(v.kind, v.sizeBytes)))
      and (v.kind == HtmlFile implies (v.sandboxed and not(v.writable)))
      and (v.kind == ImageFile implies v.blobSafe)
      and (isMediaKind(v.kind) implies (v.mediaTransport == transportFor(v.kind, v.sizeBytes)))
  )

pure def stepViewerClosesOnceAndSavesSafely(before: Viewer, via: str, after: Viewer, out: List[Effect]): bool =
  ((before.viewerId != 0 and after.viewerId != before.viewerId) == out.some(e => match e { | CloseViewer(c) => c.viewerId == before.viewerId and c.account == before.account | _ => false }))
    and out.select(e => match e { | CloseViewer(c) => true | _ => false }).length() <= 1
    and (via == "restart" implies (not(isOpen(after)) and not(A::inFlight(after.saveAttempt))))
    and out.every(e => match e {
      | SaveContent(s) => via == "saveDraft" and before.draft.sync == D::Edited and s.requiredRevisionId == before.requiredRevisionId and s.account == before.account
      | LoadContent(l) => not(exceedsNativeCap(l.kind, after.sizeBytes)) and l.account == after.account
      | _ => true
    })

pure def lawAgentCannotEditSaveOrOverwriteConflict(v: Viewer, docAct: DocAction, keepMine: bool): bool =
  not(canEnterEdit(v, Agent))
    and not(canApplyDocEdit(v, docAct, Agent))
    and not(canApplyGridOrTextEdit(v, Agent))
    and not(canSaveDraft(v, Agent))
    and not(canResolveConflict(v, keepMine, Agent))
    and not(canDiscardDraft(v, Agent))

pure val eval_refuse_canEnterEdit = { by: Agent }
pure val eval_refuse_canSaveDraft = { by: Agent }
pure val eval_refuse_canResolveConflict = { keepMine: true, by: Agent }
```

### Editors, conflict reload, save failure recovery, Workspace 429 backoff, Image cap, Present mode and streaming proxy are reachable

```quint
pure def sometimesDocConflictReloaded(v: Viewer): bool = v.kind == GoogleDoc and v.mode == Viewing and v.content.status == R::Loading and v.saveAttempt.outcome == A::Refused
pure def sometimesSaveFailedWithoutWedging(v: Viewer): bool = v.draft.sync == D::Edited and not(A::inFlight(v.saveAttempt)) and v.loadError == ViewerFailed
pure def sometimesWorkspaceRateLimited(v: Viewer): bool = isEditableWorkspaceKind(v.kind) and v.rateLimitBackoffMs > 0
pure def sometimesRepeatedRateLimit(v: Viewer): bool = isEditableWorkspaceKind(v.kind) and v.rateLimitBackoffMs == 2000
pure def sometimesSlidesPresenting(v: Viewer): bool = v.kind == GoogleSlide and v.presenting
pure def sometimesImageTooLargeBlocked(v: Viewer): bool = v.kind == ImageFile and v.loadError == ViewerTooLarge
pure def sometimesLargeVideoStreamsViaProxy(v: Viewer): bool = v.kind == VideoFile and isLoaded(v) and v.mediaTransport == StreamingProxy
pure def sometimesHtmlLoadedSandboxed(v: Viewer): bool = v.kind == HtmlFile and isLoaded(v) and v.sandboxed
pure def sometimesPlainTextSaved(v: Viewer): bool = v.kind == PlainTextFile and v.saveAttempt.outcome == A::Confirmed

pure val eval_witness_sometimesDocConflictReloaded = (
  ("openViewer", 1, 1, GoogleDoc, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 2, 1, 1, Owner),
  ("enterEdit", Owner),
  ("applyDocEdit", DocEditText, Owner),
  ("saveDraft", Owner),
  ("saveConflicted", 1, 2, Owner),
  ("resolveConflict", false, Owner),
)

pure val eval_witness_canResolveConflict = (
  ("openViewer", 1, 1, GoogleDoc, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 2, 1, 1, Owner),
  ("enterEdit", Owner),
  ("applyDocEdit", DocEditText, Owner),
  ("saveDraft", Owner),
  ("saveConflicted", 1, 2, Owner),
  ("resolveConflict", true, Owner),
)

pure val eval_witness_sometimesSaveFailedWithoutWedging = (
  ("openViewer", 1, 1, GoogleDoc, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 1, Owner),
  ("enterEdit", Owner),
  ("applyDocEdit", DocEditText, Owner),
  ("saveDraft", Owner),
  ("saveFailed", 1, ViewerFailed, true, Owner),
)

pure val eval_witness_sometimesWorkspaceRateLimited = (
  ("openViewer", 1, 1, GoogleSheet, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 2, 1, Owner),
  ("enterEdit", Owner),
  ("applyGridOrTextEdit", Owner),
  ("saveDraft", Owner),
  ("saveRateLimited", 1, Owner),
)

pure val eval_witness_sometimesRepeatedRateLimit = (
  ("openViewer", 1, 1, GoogleSheet, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 2, 1, Owner),
  ("enterEdit", Owner),
  ("applyGridOrTextEdit", Owner),
  ("saveDraft", Owner),
  ("saveRateLimited", 1, Owner),
  ("backoffElapsed", Owner),
  ("saveDraft", Owner),
  ("saveRateLimited", 2, Owner),
)

pure val eval_witness_canBackoffElapsed = (
  ("openViewer", 1, 1, GoogleSheet, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 2, 1, Owner),
  ("enterEdit", Owner),
  ("applyGridOrTextEdit", Owner),
  ("saveDraft", Owner),
  ("saveRateLimited", 1, Owner),
  ("backoffElapsed", Owner),
)

pure val eval_witness_sometimesPlainTextSaved = (
  ("openViewer", 1, 1, PlainTextFile, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 1, Owner),
  ("enterEdit", Owner),
  ("applyGridOrTextEdit", Owner),
  ("saveDraft", Owner),
  ("saveLanded", 1, Owner),
)

pure val eval_witness_canDiscardDraft = (
  ("openViewer", 1, 1, GoogleDoc, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 1, Owner),
  ("enterEdit", Owner),
  ("applyDocEdit", DocEditText, Owner),
  ("discardDraft", Owner),
)

pure val eval_witness_canSelectDocTab = (
  ("openViewer", 1, 1, GoogleDoc, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 2, 1, 1, Owner),
  ("selectDocTab", 2, Owner),
)

pure val eval_witness_canRedoEdit = (
  ("openViewer", 1, 1, GoogleDoc, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 1, Owner),
  ("enterEdit", Owner),
  ("applyDocEdit", DocEditText, Owner),
  ("undoEdit", Owner),
  ("redoEdit", Owner),
)

pure val eval_witness_canMutateSheetTabs = (
  ("openViewer", 1, 1, GoogleSheet, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 2, 1, Owner),
  ("enterEdit", Owner),
  ("mutateSheetTabs", SheetDuplicateTab, Owner),
)

pure val eval_witness_canExpandSheetWindow = (
  ("openViewer", 1, 1, GoogleSheet, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 1, Owner),
  ("expandSheetWindow", Owner),
)

pure val eval_witness_canRefreshSlideThumb = (
  ("openViewer", 1, 1, GoogleSlide, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 2, Owner),
  ("slideThumbLoaded", 1, true, Owner),
  ("refreshSlideThumb", Owner),
)

pure val eval_witness_canMutateSlideFilmstrip = (
  ("openViewer", 1, 1, GoogleSlide, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 2, Owner),
  ("enterEdit", Owner),
  ("mutateSlideFilmstrip", SlideAdd, Owner),
)

pure val eval_witness_canGoPdfPage = (
  ("openViewer", 1, 1, PdfFile, false, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 3, 0, 1, 1, 1, Owner),
  ("goPdfPage", 2, Owner),
)

pure val eval_witness_canControlMedia = (
  ("openViewer", 1, 1, VideoFile, false, false, 30000000, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 60, 1, 1, 1, Owner),
  ("controlMedia", true, 15, 15, Owner),
)

pure val eval_witness_canSetImageZoom = (
  ("openViewer", 1, 1, ImageFile, false, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 1, Owner),
  ("setImageZoom", 200, Owner),
)

pure val eval_witness_canExitEdit = (
  ("openViewer", 1, 1, GoogleDoc, true, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 1, Owner),
  ("enterEdit", Owner),
  ("exitEdit", Owner),
)

pure val eval_witness_sometimesSlidesPresenting = (
  ("openViewer", 1, 1, GoogleSlide, false, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 2, Owner),
  ("togglePresent", Owner),
)

pure val eval_witness_sometimesImageTooLargeBlocked = (
  ("openViewer", 1, 1, ImageFile, false, false, 22000000, 1, Owner)
)

pure val eval_witness_sometimesLargeVideoStreamsViaProxy = (
  ("openViewer", 1, 1, VideoFile, false, false, 30000000, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 60, 1, 1, 1, Owner),
)

pure val eval_witness_sometimesHtmlLoadedSandboxed = (
  ("openViewer", 1, 1, HtmlFile, false, false, 1024, 1, Owner),
  ("contentLoaded", 1, true, ViewerOk, 1, 0, 1, 1, 1, Owner),
)
```
