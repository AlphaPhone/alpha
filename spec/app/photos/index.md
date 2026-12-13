# Photos

The phone's whole permitted photo library: the Library grid and the Albums
tab, search and filters, selection, and the changes the owner makes. Full
access is a permission on the phone, never an upload; without it Photos
still lists what Alpha's own camera took, and opened from the lock screen it
lists only what the camera took there. A change to many photos is a
[run of requests](./changes.md); the owner's albums are
[Albums](./albums.md); what Alpha's agent may read and propose is
[Photos for Alpha](./agent.md), and what the owner confirms there is carried
out here; a photo opened full screen, its editing and its video trim are the
[Viewer](./viewer.md); deleted items wait in [Recently deleted](./trash.md);
on-device Vision OCR indexing of screenshots, saved places and return deadlines
is [Photo Graph](./memoryGraph.md);
the senders are [Who acts on photos](./actor.md). Photos are taken in the
[Camera](../camera/). The shell decides when Photos is showing and from
where; Notices shows Undo and says when it is gone.

A photo opened full screen fades in over the grid and an album rises over the
albums, as Alpha's earlier build drew them; Back takes them away at once.
Before Photos has its first answer, it shows its header, never a blank
screen or a spinner.

## Story: Scan text from a selected image

> As the owner, I want to read text from one image I choose, with on-device
> recognition and a review over Photos. Dismissing the review returns to the
> same library. The image is only used in the [scan review](../files/scan.md)
> unless I explicitly save something from it.

### Scanning a selected image runs on-device review over Photos without saving until the owner chooses

Dismissing the review returns to the same library. The image is only used in the [scan review](../files/scan.md) unless the owner explicitly saves something from it.

Once the owner has picked an image, Ask Alpha sees the Scan text review.
It can use its visible Read text or Cancel scan controls. Cancelling
returns to the same Photos library or album, including an empty library.
The chooser, filename, image and recognized words stay with the owner.
Returning to Photos and delivering the chosen file can happen in either
order. Photos reads the selected file once when the same view is in front.
A routine refresh keeps that visit. Leaving Photos, locking the phone,
or changing to another view or permission scope retires it.
The Photos app carries the offline OCR worker and model. Ask Alpha can
open Searchable PDF, fill its labeled text lines and cancel the review
back to the same selected image. Filled values stay in the review until
the owner keeps the text or saves a PDF.

```quint
pure def photoImageScanAdmitted(ownerSelected: bool, onDevice: bool, explicitSave: bool): bool =
  ownerSelected and onDevice and not(explicitSave)

pure def photoScanSavesAnything(explicitSave: bool): bool = explicitSave

pure def lawPhotoScanWritesNothingWithoutExplicitSave(ownerSelected: bool, onDevice: bool): bool =
  not(photoScanSavesAnything(false))
    and (photoImageScanAdmitted(ownerSelected, onDevice, false) iff (ownerSelected and onDevice))
```

## Domain

### What Photos shows

The Library tab lists photos and videos, narrowed to favourites, videos, or a
search; the Albums tab lists albums, and an album opened from it
lists its items. Either list is read a page at a time from the phone's
library, at a revision the phone numbers: each change to the library has a
higher one. A browser's library consists of captures and images saved in
that browser and needs no phone permission. It has the same Favorites,
custom albums, selection and Recently deleted controls.

As in the existing app, the Library is headed by the day each item was
taken, counted back from Alpha's time in the owner's zone: "Today",
"Yesterday", then the short weekday and date ("Sat, Oct 31", with the year
when it is not this year) for the rest of the last 30 days, and the month
and year ("October 2026") before that, each heading with the number of items
under it beside it. An album and Recently deleted are not headed.

```quint
import permission as P from "../../kit/permission"
import read as R from "../../kit/read"
import attempt as A from "../../kit/attempt"
import actor.* from "./actor"
import changes as C from "./changes"
import albums as AL from "./albums"

type Tab = Library | Albums
type Filter = Everything | Favorites | Videos | Matching
type Density = Spacious | Regular | Compact
```

### What Photos asks of the phone

Android's access prompt, its picker of the items allowed, and its Settings;
a page of the rows for what is showing, of the whole library or only of
Alpha's own captures; an album change; a request of a run of changes; and,
when access to the library is lost, closing the [Viewer](./viewer.md) and
[Recently deleted](./trash.md), which the shell carries to them.

```quint
type Effect =
  | AskAccess
  | Revoke
  | PickItems
  | OpenSettings
  | ReadCameraAlbums({ photo: int, ticket: int })
  | DropCamera({ photo: int })
  | Fetch({ ticket: int, tab: Tab, filter: Filter, query: str, album: int, page: bool, own: bool, only: Set[int] })
  | WriteAlbum({ attempt: int, change: AL::AlbumChange, album: int, name: str, items: Set[int], basis: int, by: Actor })
  | ChangeItems({ attempt: int, change: C::Change, items: Set[int], basis: int, by: Actor })
```

### The library

The access Android granted, and whether it covers videos; whether Photos is
showing, from the lock screen with the captures it may show; the read of
what it shows, whether the phone said its library is locked, whether a
further page was asked for and whether there is one, and the revision
answered; the tab, whether Memory is selected, the filter, search and album, and
the grid's size; the items listed, those of them Alpha's camera took, those
that are favourites, the albums listed and those of them the owner made, and
the Camera capture admitted for the Viewer; the selection; the capture or
selection whose album choices are being read, with that read's ticket and status;
whether the image chooser is open, with its ticket; the albums' dialog and
change; and the run of changes. None of it is kept through a restart:
the phone holds the library.

```quint
type Photos = {
  access: P::Permission, videos: bool, visible: bool, secure: bool, only: Set[int],
  library: R::Read, locked: bool, paging: bool, more: bool, revision: int,
  tab: Tab, memory: bool, filter: Filter, query: str, album: int, density: Density,
  rows: Set[int], mine: Set[int], starred: Set[int], albums: Set[int], made: Set[int], cameraItem: int,
  selecting: bool, selected: Set[int], cameraAlbum: int, cameraAlbumTicket: int, cameraAlbumStatus: R::Status,
  choosingImage: bool, imageChoice: int,
  shelf: AL::Shelf, job: C::Run,
}

type Done = { state: Photos, out: List[Effect] }

pure def sameImageScanRoute(before: Photos, after: Photos): bool =
  after.visible and not(after.secure) and not(after.locked)
    and sameImageScanScope(before, after.access.grant, after.videos)
    and after.tab == before.tab and after.album == before.album
    and after.filter == before.filter and after.query == before.query and after.memory == before.memory
    and not(after.selecting) and not(after.choosingImage) and after.shelf.dialog == AL::NoDialog and after.cameraAlbum == 0

pure def sameImageScanScope(before: Photos, grant: P::Grant, videos: bool): bool =
  (grant == before.access.grant or (before.access.grant == P::Unasked and grant == P::Denied))
    and before.videos == (videos and P::allows({ ...before.access, grant: grant }))

pure val initial: Photos = {
  access: P::unasked, videos: false, visible: true, secure: false, only: Set(),
  library: R::unread, locked: false, paging: false, more: false, revision: 0,
  tab: Library, memory: true, filter: Everything, query: "", album: 0, density: Regular,
  rows: Set(), mine: Set(), starred: Set(), albums: Set(), made: Set(), cameraItem: 0,
  selecting: false, selected: Set(), cameraAlbum: 0, cameraAlbumTicket: 0, cameraAlbumStatus: R::Idle,
  choosingImage: false, imageChoice: 0,
  shelf: AL::initial, job: C::initial,
}

pure def emit(out: List[Effect], s: Photos): Done = { state: s, out: out }

pure def showsItems(s: Photos): bool = s.tab == Library or s.album != 0

pure def unlocked(s: Photos): bool = P::allows(s.access) and s.visible and not(s.secure) and not(s.locked)

pure def checkingLimitedAccess(s: Photos): bool =
  s.access.grant == P::Limited and not(s.paging) and s.library.status == R::Loading

pure def fresh(s: Photos): bool =
  s.library.status == R::Loaded or (s.job.request.outcome != A::Unknown and s.shelf.write.outcome != A::Unknown)

pure def still(s: Photos): bool = s.shelf.dialog == AL::NoDialog and not(C::running(s.job)) and fresh(s) and not(checkingLimitedAccess(s))

pure def cameraVisit(s: Photos): bool =
  s.visible and not(s.secure) and s.tab == Library and s.filter == Everything and s.album == 0

pure def cameraAction(s: Photos, photo: int, revision: int): bool =
  cameraVisit(s) and photo > 0 and photo == s.cameraItem and s.library.status == R::Loaded and revision == s.revision

pure def clearCameraAlbum(s: Photos): Photos =
  if (s.cameraAlbum == 0) s else { ...s, cameraAlbum: 0, shelf: AL::closeDialog(s.shelf) }

pure def clearCameraVisit(s: Photos): Photos = clearCameraAlbum({ ...s, cameraItem: 0 })

pure def dropCamera(s: Photos): List[Effect] =
  if (s.cameraItem > 0) List(DropCamera({ photo: s.cameraItem })) else List()

pure def albumItems(s: Photos): Set[int] = if (s.cameraAlbum == 0) s.selected else Set(s.cameraAlbum)
```

### What the simulator tries

```quint
pure val photoValues = Set(0, 1, 2, 3)
pure val cameraItemValues = Set(0, 1, 2, 3)
pure val albumValues = Set(1, 2)
pure val choicesValues = Set(Set(), Set(1), Set(1, 2))
pure val choiceValues = Set(0, 1, 2, 3)
pure val rowsValues = Set(Set(), Set(1), Set(1, 2), Set(2, 3))
pure val ownedValues = Set(Set(), Set(1), Set(3))
pure val madeValues = Set(Set(), Set(1), Set(2))
pure val starredValues = Set(Set(), Set(1), Set(1, 2))
pure val itemsValues = Set(Set(1), Set(1, 2), Set(3))
pure val doneValues = Set(Set(), Set(1))
pure val staleValues = Set(Set(), Set(2))
pure val onlyValues = Set(Set(1), Set(2, 3))
pure val ticketValues = Set(1, 2, 3, 4, 5, 6, 7, 8)
pure val attemptValues = Set(1, 2, 3)
pure val revisionValues = Set(1, 2)
pure val basisValues = Set(1, 2)
pure val queryValues = Set("", "beach")
pure val densityValues = Set(Spacious, Regular, Compact)
pure val nameValues = Set("", "Trip")
pure val lettersValues = Set(0, 4, 81)
pure val weight_listed = 4
pure val weight_showTab = 3
pure val weight_startSelect = 2
pure val weight_toggle = 2
pure val weight_chooseAlbum = 4
pure val weight_addTo = 4
pure val weight_trashSelected = 3
pure val weight_sendNext = 3
pure val weight_changed = 3
```

## Story: Choose an image in the browser

> As the owner, I want to choose and preview one JPEG, PNG or WebP up to
> 16 MB, then save a photo copy or scan the original for text. Leaving or
> dismissing the chooser drops the selection.

### Only the owner can open the browser chooser and act on its current image

It opens only in the browser, while the owner is looking at the Library tab
on an unlocked device with no selection, no dialog and no other chooser
open. Each opening takes a new ticket, and only the owner closes the
chooser, with the current ticket, so an earlier chooser's answer is refused.
Leaving the Library for Albums or Memory dismisses it.
Saving prepares a JPEG copy up to
2048 pixels on its longest side. Scanning hands the original to the scan
review and saves no photo. Neither changes anything until an owner chooses.

```quint
pure def canOpenImageChoice(s: Photos, browser: bool, by: Actor): bool =
  by == Owner and browser and s.visible and not(s.secure) and not(s.locked) and s.tab == Library
    and not(s.selecting) and not(s.choosingImage) and s.shelf.dialog == AL::NoDialog

pure def openImageChoice(s: Photos, browser: bool, by: Actor): Photos =
  { ...s, choosingImage: true, imageChoice: s.imageChoice + 1 }

pure def canCloseImageChoice(s: Photos, choice: int, by: Actor): bool =
  by == Owner and s.visible and not(s.secure) and not(s.locked) and s.tab == Library and s.choosingImage and choice == s.imageChoice

pure def closeImageChoice(s: Photos, choice: int, by: Actor): Photos = { ...s, choosingImage: false }
```

### The chooser takes only a JPEG, PNG or WebP of at most 16 MB

A file of another type, an empty one or a larger one is refused with what
the chooser takes, and nothing of it is prepared.

```quint
pure val chooserTypes: Set[str] = Set("image/jpeg", "image/png", "image/webp")

pure val chooserMaxBytes = 16777216

pure def chooserTakes(mime: str, bytes: int): bool =
  chooserTypes.contains(mime) and bytes > 0 and bytes <= chooserMaxBytes
```

## Story: Give Photos access

> As the owner, I want Photos to ask for access to my photos once, let me
> choose more photos or allow all when I allowed only some, and show nothing
> of the library while it is not allowed.

### Photos asks Android for access only while it lacks it and has not asked before, and never from the lock screen

```quint
pure def canAskAccess(s: Photos, by: Actor): bool = by == Owner and s.visible and not(s.secure) and not(s.locked) and P::canAsk(s.access)

pure def askAccess(s: Photos, by: Actor): Done = emit(List(AskAccess), { ...s, access: P::ask(s.access) })
```

### With access to some photos only, the owner chooses more of them in Android's picker

"Choose items or allow all" opens Android's own picker again.

```quint
pure def canPickItems(s: Photos, by: Actor): bool =
  by == Owner and s.visible and not(s.secure) and not(s.locked) and s.access.grant == P::Limited

pure def pickItems(s: Photos, by: Actor): Done = emit(List(PickItems), s)
```

### Once asked, access still lacking or limited to some photos is changed in Android's Settings

"Allow all photos" over partial access and "Open settings" over no access
both open the page of Android's Settings for Alpha's photo access.

```quint
pure def canOpenSettings(s: Photos, by: Actor): bool =
  by == Owner and s.visible and not(s.secure) and not(s.locked) and P::needsSettings(s.access)

pure def openSettings(s: Photos, by: Actor): Done = emit(List(OpenSettings), s)
```

### What the phone reports about access replaces what Photos believed, and the library is read again

Access to photos may come without access to videos, and the Videos filter
is then let go. Losing access to the library empties the albums, returns to
the Library tab, ends the selection, closes any dialog and stops the
requests not yet sent. The grid is read again for Alpha's own captures.
When the phone narrows access, the old grid and selection disappear before
the next read. Android can change which items are permitted while access
remains limited. During the first-page read, Photos withholds the grid,
selection and actions on those items. It restores only selected items
that the phone still lists. A locked library waits for the owner to reopen
Photos.

```quint
pure def fetching(page: bool, out: List[Effect], s: Photos): Done =
  val asked = R::ask(s.library)
  val permittedView = if (cameraVisit(s)) clearCameraAlbum(s) else clearCameraVisit(s)
  if (s.visible and not(s.locked))
    emit((if (cameraVisit(s)) out else out.concat(dropCamera(s))).append(Fetch({
      ticket: asked.ticket, tab: s.tab, filter: s.filter, query: s.query, album: s.album,
      page: page, own: not(P::allows(s.access)), only: s.only,
    })), { ...permittedView, library: asked, paging: page })
  else emit(out, s)

pure def listing(out: List[Effect], s: Photos): Done = fetching(false, out, s)

pure def forgetting(albums: bool, s: Photos): Photos =
  {
    ...s, rows: Set(), mine: Set(), starred: Set(), more: false, cameraItem: 0, cameraAlbum: 0, selecting: false, selected: Set(), choosingImage: false,
    shelf: AL::closeDialog(s.shelf), job: C::cancel(s.job),
    albums: if (albums) Set() else s.albums, made: if (albums) Set() else s.made,
    album: if (albums) 0 else s.album, tab: if (albums) Library else s.tab,
  }

pure def canAccessIs(s: Photos, by: Actor): bool = by == Phone

pure def accessIs(s: Photos, grant: P::Grant, videos: bool, by: Actor): Done =
  val access = P::observe(s.access, grant)
  val kinds = videos and P::allows(access)
  val told = { ...s, access: access, videos: kinds, filter: if (s.filter == Videos and not(kinds)) Everything else s.filter }
  val sameScope = access.grant == s.access.grant and kinds == s.videos
  val narrower = (s.access.grant == P::Granted and grant == P::Limited) or (s.videos and not(kinds))
  val permittedView = if (sameScope) told else if (narrower) forgetting(false, told) else clearCameraVisit(told)
  if (P::allows(access)) listing(if (sameScope) List() else dropCamera(s), permittedView)
  else listing(List(Revoke), forgetting(true, permittedView))
```

### Losing access to the library closes the Viewer and Recently deleted

Access is held here alone; the Viewer and Recently deleted take what Photos
lists and whether it has access as they open. A locked library closes
both and discards the cached library just as revoking access does.

```quint
pure def lockReported(via: str): bool = via == "lockedOut" or via == "cameraAlbumsLocked"

pure def stepLosingAccessClosesWhatShowsTheLibrary(before: Photos, via: str, after: Photos, out: List[Effect]): bool =
  ((via == "accessIs" and not(P::allows(after.access))) or lockReported(via))
    iff out.some(e => match e { | Revoke => true | _ => false })
```

### Videos are filtered only with access to them

```quint
pure def alwaysVideosNeedTheirAccess(s: Photos): bool =
  (s.filter == Videos implies s.videos) and (s.videos implies P::allows(s.access))
```

### Nothing in the library changes, and nothing is asked of Android, without access, while hidden or from the lock screen

Albums are written and items changed only with access, while Photos shows
on an unlocked phone. Android's access prompt, picker and Settings open
only while Photos shows on an unlocked phone, whatever the access.
Reading the library, such as Alpha's own captures, is not limited here.

```quint
pure def stepNothingChangesWithoutAccess(before: Photos, after: Photos, out: List[Effect]): bool =
  out.every(e => match e {
    | WriteAlbum(w) => unlocked(before)
    | ChangeItems(c) => unlocked(before)
    | AskAccess => before.visible and not(before.secure) and not(before.locked)
    | PickItems => before.visible and not(before.secure) and not(before.locked)
    | OpenSettings => before.visible and not(before.secure) and not(before.locked)
    | _ => true
  })
```

### Access can be limited to some photos while they are listed, or cover photos and not videos

```quint
pure def sometimesPartialAccess(s: Photos): bool = s.access.grant == P::Limited and s.rows.size() > 0

pure def sometimesNoVideos(s: Photos): bool = s.visible and s.access.grant == P::Granted and not(s.videos) and s.library.status == R::Loaded
```

### The owner can be sent to Settings

```quint
pure def sometimesSettingsNeeded(s: Photos): bool = canOpenSettings(s, Owner) and s.access.grant == P::Denied
```

## Story: See what Alpha took without library access

> As the owner, I want the photos I took in Alpha's camera in Photos even
> when I have not allowed Alpha my whole library.

### Without access to the library, Photos lists only Alpha's own captures, and opens no album, selection, dialog or change

```quint
pure def alwaysOnlyOwnWithoutAccess(s: Photos): bool =
  s.mine.subseteq(s.rows)
    and (not(P::allows(s.access)) implies (s.rows.subseteq(s.mine) and s.albums.size() == 0 and s.album == 0
      and s.tab == Library and not(s.selecting) and s.shelf.dialog == AL::NoDialog and s.job.left.size() == 0))
```

### Alpha's own captures can be listed before access was ever asked for

```quint
pure def sometimesOwnBeforeAsking(s: Photos): bool =
  s.visible and not(s.secure) and s.access.grant == P::Unasked and s.rows.size() > 0
```

## Story: Browse the library

> As the owner, I want to see my photos and albums, find my favourites and
> videos in their albums, see the Library as Alpha narrowed it and clear that,
> scroll on through them, change the thumbnail size, and be
> told when they are loading, empty, locked, or could not be read, with a
> way to try again.

Photos says the library is empty only after a successful read with full
access. With limited access and no visible items, Photos explains what
it can show and offers to change the selection. A search without results
says **No matches**. If access expires or a read fails, Photos clears the
old thumbnails and shows the access or retry action. A locked phone shows
only the prompt to unlock and reopen Photos.

After rotation the same unlocked task can resume its Library tab,
album, filter and viewer under full access. The new screen reads the
library again before showing a matching item revision. Changing access
or navigating away during the read cancels the return. An external
viewer the owner closed stays closed. Video playback waits for Play.

In standalone Photos, Ask Alpha can press **Clear filter** on the current
unlocked Library, including an empty filtered result. Photos confirms it
when the next unfiltered read appears in the same Library. Changing the
filter or leaving the Library retires the action. The offer carries the
control label without the search words, photos or filenames.

### Only the newest read's answer is shown, only while Photos is showing, and a further page only adds older items

An answer to an older read is refused. An album list answers the Albums
tab; any other answer is the items of the grid, of which the phone says
which Alpha's camera took. Items are numbered in the order they were taken,
the newest highest, and the grid opens on the newest. A further page joins
the rows already listed by identity, so nothing listed is dropped, and adds
only items older than those listed; a page at a revision other than the
first's, or one holding anything not older, means the library moved, and
the first page is read again. A selection keeps only the items still
listed, and "Add to album" closes when none of its selection is left.
A failed read clears the grid, its selection and its dialogs, and stops
unsent changes. If the Albums list fails, its old cards are cleared too.
Retry starts from the first page of the same tab, album
and filter.

When Camera opens its last capture, Photos can admit that exact phone item
on the first unfiltered Library read if it is independently readable. This
item can open in the Viewer, but stays outside the grid and its pagination.
Without library access it must be Alpha’s own capture. This open never adds
to the lock-screen session.

```quint
pure def cameraScope(s: Photos): bool = cameraVisit(s) and not(s.paging)

pure def admittedCameraItem(s: Photos, cameraItem: int, owned: Set[int]): int =
  if (cameraVisit(s) and (not(s.paging) or cameraItem == s.cameraItem) and cameraItem > 0
    and (P::allows(s.access) or owned.contains(cameraItem))) cameraItem else 0

pure def lawCameraItemRequiresItsCurrentScope(s: Photos, cameraItem: int, owned: Set[int]): bool =
  admittedCameraItem(s, cameraItem, owned) > 0 implies
    (cameraVisit(s) and (not(s.paging) or cameraItem == s.cameraItem) and (P::allows(s.access) or owned.contains(cameraItem)))

pure def canListed(s: Photos, ticket: int, by: Actor): bool = by == Phone and s.visible and R::canAnswer(s.library, ticket)

pure def allOlder(rows: Set[int], than: Set[int]): bool = rows.forall(r => than.forall(o => r < o))

pure def listed(s: Photos, ticket: int, ok: bool, rows: Set[int], owned: Set[int], starred: Set[int], cameraItem: int, revision: int, more: bool, made: Set[int], by: Actor): Done =
  val answered = { ...s, library: R::answer(s.library, ok), locked: false }
  val session = if (s.secure) rows.intersect(s.only) else rows
  val shown = if (P::allows(s.access)) session else session.intersect(owned)
  val items = showsItems(s)
  val whole = if (not(items)) Set() else if (s.paging) s.rows.union(shown) else shown
  val own = (if (s.paging) s.mine.union(owned) else owned).intersect(whole)
  val stars = (if (s.paging) s.starred.union(starred) else starred).intersect(whole)
  val kept = s.selected.intersect(whole)
  val capture = admittedCameraItem(s, cameraItem, owned)
  val expired = if (s.cameraItem == capture) List() else dropCamera(s)
  val failed = forgetting(false, answered)
  if (not(ok)) emit(dropCamera(s), if (items) failed else { ...failed, albums: Set(), made: Set() })
  else if (s.paging and (revision != s.revision or not(allOlder(rows, s.rows)))) listing(List(), answered)
  else emit(expired, {
    ...answered, rows: whole, mine: own, starred: stars, cameraItem: capture, albums: if (items) s.albums else shown,
    made: if (items) s.made else made.intersect(shown),
    more: more and items, revision: revision, selected: kept, selecting: s.selecting and items,
    shelf: if (s.shelf.dialog == AL::ChooseAlbum and kept.size() == 0 and s.cameraAlbum == 0) AL::closeDialog(s.shelf) else s.shelf,
  })

pure def stepAPageKeepsWhatWasListed(before: Photos, via: str, after: Photos): bool =
  (via == "listed" and before.paging and after.library.status == R::Loaded)
    implies (before.rows.subseteq(after.rows) and allOlder(after.rows.exclude(before.rows), before.rows))

pure def stepFailedReadClearsTheGrid(before: Photos, via: str, after: Photos): bool =
  ((via == "listed" or lockReported(via)) and after.library.status == R::Failed)
    implies (after.rows.size() == 0 and not(after.selecting) and not(after.more) and after.shelf.dialog == AL::NoDialog
      and (not(showsItems(after)) implies (after.albums.size() == 0 and after.made.size() == 0)))
```

The grid reads small previews separately for the rows near the viewport.
Moving or resizing the viewport does not change which rows are listed,
selected or focusable. A new library revision or a closed grid makes any
outstanding preview answer obsolete.

### The phone can say its library is locked until the phone is unlocked

The phone can report a lock while reading the grid, albums or the current
album chooser, even if it returned some album details. Photos then
forgets the grid, albums, search and selection and says
"Unlock the phone, then reopen Photos". A library change cannot reopen it.

```quint
pure def canLockedOut(s: Photos, ticket: int, by: Actor): bool = canListed(s, ticket, by)

pure def lockedOut(s: Photos, ticket: int, by: Actor): Done =
  emit(List(Revoke), { ...forgetting(true, s), library: R::answer(s.library, false), locked: true, filter: Everything, query: "" })

pure def sometimesLocked(s: Photos): bool = s.locked and s.visible
```

### The owner scrolls on to the next page while there is one, and tries a failed read again

A library the phone said is locked is not tried again: the owner reopens
Photos once the phone is unlocked.

```quint
pure def canLoadMore(s: Photos, by: Actor): bool =
  by == Owner and s.visible and showsItems(s) and s.more and s.library.status == R::Loaded

pure def loadMore(s: Photos, by: Actor): Done = fetching(true, List(), s)

pure def canRetry(s: Photos, by: Actor): bool = by == Owner and s.visible and s.library.status == R::Failed and not(s.locked)

pure def retry(s: Photos, by: Actor): Done = listing(List(), s)
```

### While Photos is open, the owner can pinch the grid between three, four and five columns

Four columns is the starting size. While no album dialog is open, the owner
can change to either other size. The screen asks for one step from the size
at the start of the gesture: larger when two fingers spread, smaller when
they come together; the rule itself does not limit how far one change moves.
The Library, album and
Recently deleted grids use the same size throughout the session. Pinching
changes the layout without rereading the rows or changing the selection.

```quint
pure def canSetDensity(s: Photos, density: Density, by: Actor): bool =
  by == Owner and s.visible and s.shelf.dialog == AL::NoDialog and s.density != density

pure def setDensity(s: Photos, density: Density, by: Actor): Photos = { ...s, density: density }
```

### Switching between Library and Albums lists the new tab afresh and ends the selection

The two are drawn as tabs named Library and Albums, the chosen one marked
selected, so a screen reader, and Alpha pressing one for the owner, is told
which tab shows and presses the other by its name. When Alpha opens Photos
on one of its tabs, from wherever the owner asked, the phone shows that tab
as the owner's press would, once the library shows unlocked. An open album
or active filter gives way to the requested section. With a viewer, trash,
dialog or review open it changes nothing. The agent only gets whether the
requested section finished loading.

Each visit outside the lock screen starts on Memory, whatever the phone
has; from the lock screen it starts on Library. Selecting Library or Albums
leaves Memory, and a tab counts as shown only once Memory is left. Only the
owner can return to Memory from the tab controls. While Memory shows, the
owner, but not the agent, may choose Library without library access.
Memory shows while Photos is visible, the phone and library are unlocked,
and the host offers Photo Graph.

```quint
pure def memoryShown(s: Photos, available: bool): bool =
  available and s.memory and s.visible and not(s.secure) and not(s.locked)

pure def tabIsShown(s: Photos, tab: Tab): bool =
  s.tab == tab and not(s.memory) and s.album == 0 and s.filter == Everything and not(s.selecting)

pure def canShowTab(s: Photos, tab: Tab, by: Actor): bool =
  (by == Owner or by == Agent) and s.visible and not(s.secure) and not(s.locked)
    and (unlocked(s) or (by == Owner and s.memory and tab == Library))
    and not(tabIsShown(s, tab)) and s.shelf.dialog == AL::NoDialog

pure def showTab(s: Photos, tab: Tab, by: Actor): Done =
  listing(List(), {
    ...s, tab: tab, memory: false, choosingImage: false, album: 0, filter: Everything, query: "",
    rows: Set(), mine: Set(), starred: Set(), selecting: false, selected: Set(),
  })

pure def canShowMemory(s: Photos, by: Actor): bool =
  by == Owner and s.visible and not(s.secure) and not(s.locked) and not(s.memory) and s.shelf.dialog == AL::NoDialog

pure def showMemory(s: Photos, by: Actor): Photos = { ...s, memory: true, choosingImage: false }
```

### The owner, or the agent, narrows the Library to favourites, videos, or a search, without changing it

A filter or a search only reads. A search has its words. The owner or the
agent may narrow the Library tab's grid while it shows unlocked and no
albums dialog is open, also while Memory covers it, and Memory stays as it
is. The agent gets nothing of what it lists.
The phone's shell also refuses the agent while Memory shows, so it never
narrows a Library the owner cannot see; the model does not check that.
The agent's narrowing, a filter that names nothing showing everything
again, and its opening of one item in the viewer run at once, with no card
to approve in Ask Alpha, once the reply that offered them is complete and
only while that request is still the one in front; while the owner has Ask
before Alpha acts on, each waits on its card. Asked for the newest item,
the newest photo or the newest video, from any screen, the phone brings
Photos in front on its Library tab and opens the first such item its grid
lists, newest first, so the agent reads nothing of the library to open it;
the agent learns only that it opened. Standalone Photos checks the
original resident session when the library arrives and when the viewer
is ready. It confirms the exact original image or a prepared, paused
video. A thumbnail, an error or the Close button alone cannot confirm an
open. Unknown media kinds and ambiguous item identifiers are refused.
No library size or matching count goes back with a receipt.

```quint
pure def canNarrow(s: Photos, narrowing: Filter, query: str, by: Actor): bool =
  (by == Owner or by == Agent) and unlocked(s) and s.tab == Library and s.shelf.dialog == AL::NoDialog
    and ((narrowing == Matching) iff query != "")
    and (narrowing == Videos implies s.videos)
    and (narrowing != s.filter or query != s.query)

pure def narrow(s: Photos, narrowing: Filter, query: str, by: Actor): Done =
  listing(List(), { ...s, filter: narrowing, query: query })
```

### An album opens from the albums listed, and closes back to them

In standalone Photos, Ask Alpha can open a fully visible built-in
Favorites, Videos, Camera or Screenshots album. Photos checks the still
mounted card and its built-in identity, then confirms when that album's
grid or empty result appears. The offer carries only the fixed control
name and leaves library contents on the phone.
Back to albums leaves the exact album showing and reads the Albums list
again. Ask Alpha waits for that read's list to appear before confirming
the return.

```quint
pure def canOpenAlbum(s: Photos, album: int, by: Actor): bool =
  by == Owner and unlocked(s) and s.library.status == R::Loaded and s.tab == Albums and s.album == 0 and s.albums.contains(album) and s.shelf.dialog == AL::NoDialog

pure def openAlbum(s: Photos, album: int, by: Actor): Done =
  listing(List(), { ...s, album: album, rows: Set(), mine: Set(), starred: Set(), selecting: false, selected: Set() })

pure def canCloseAlbum(s: Photos, by: Actor): bool = by == Owner and unlocked(s) and s.album != 0 and s.shelf.dialog == AL::NoDialog

pure def closeAlbum(s: Photos, by: Actor): Done =
  listing(List(), { ...s, album: 0, rows: Set(), mine: Set(), starred: Set(), selecting: false, selected: Set() })
```

### The album showing is one of the albums listed, and the Albums tab lists no items

```quint
pure def alwaysTheAlbumShowingIsListed(s: Photos): bool =
  (s.album != 0 implies (s.albums.contains(s.album) and s.tab == Albums)) and (not(showsItems(s)) implies s.rows.size() == 0)
```

### The albums the owner made are among the albums listed

Favorites, Videos, Camera and Screenshots are the phone's own albums: they
are listed beside the owner's and never count toward the albums the owner
keeps.

```quint
pure def alwaysTheOwnersAlbumsAreListed(s: Photos): bool = s.made.subseteq(s.albums)
```

### Hiding Photos keeps nothing of the library on screen, and showing it reads again

Leaving Photos, the phone locking or Alpha going to the background hide it;
the requests of a run not yet sent are stopped, and a read on its way is
answered too late to be shown. The shell shows Photos from the lock screen
only with the captures the camera took there. The secure visit clears any
previous album list.

```quint
pure def canHideView(s: Photos, by: Actor): bool = by == Phone and s.visible

pure def hideView(s: Photos, by: Actor): Photos = { ...forgetting(false, s), visible: false }

pure def canShowView(s: Photos, secure: bool, only: Set[int], by: Actor): bool = by == Phone and not(s.visible)

pure def showView(s: Photos, secure: bool, only: Set[int], by: Actor): Done =
  if (secure)
    listing(List(), { ...s, visible: true, locked: false, secure: true, only: only, tab: Library, memory: false,
      album: 0, albums: Set(), made: Set(), filter: Everything, query: "" })
  else listing(List(), { ...s, visible: true, locked: false, secure: false, only: Set(), memory: true })

pure def alwaysNothingShownWhileHidden(s: Photos): bool =
  not(s.visible) implies (s.rows.size() == 0 and not(s.selecting) and s.shelf.dialog == AL::NoDialog and s.job.left.size() == 0)
```

### A change made outside Photos lists the library again

Another app, Android's own Photos, or a change Photos asked for that has
landed.

```quint
pure def canLibraryChanged(s: Photos, by: Actor): bool = by == Phone

pure def libraryChanged(s: Photos, by: Actor): Done = listing(List(), s)
```

### The library can be empty, a search find nothing, and a read be loading or fail

```quint
pure def emptyLibraryGrid(s: Photos): bool =
  unlocked(s) and not(s.memory) and s.tab == Library and s.library.status == R::Loaded and s.rows.size() == 0

pure def sometimesEmpty(s: Photos): bool =
  emptyLibraryGrid(s) and s.access.grant == P::Granted and s.filter == Everything

pure def sometimesLimitedEmpty(s: Photos): bool =
  emptyLibraryGrid(s) and s.access.grant == P::Limited and s.filter == Everything

pure def sometimesNothingFound(s: Photos): bool = emptyLibraryGrid(s) and s.filter == Matching

pure val eval_witness_sometimesEmpty = (
  ("accessIs", P::Granted, true, Phone), ("showTab", Library, Owner),
  ("listed", 2, true, Set(), Set(), Set(), 0, 1, false, Set(), Phone))

pure val eval_witness_sometimesLimitedEmpty = (
  ("accessIs", P::Limited, true, Phone), ("showTab", Library, Owner),
  ("listed", 2, true, Set(), Set(), Set(), 0, 1, false, Set(), Phone))

pure val eval_witness_sometimesNothingFound = (
  ("accessIs", P::Granted, true, Phone), ("showTab", Library, Owner),
  ("narrow", Matching, "beach", Owner),
  ("listed", 3, true, Set(), Set(), Set(), 0, 1, false, Set(), Phone))

pure def sometimesLoading(s: Photos): bool = s.visible and s.library.status == R::Loading and s.filter == Favorites

pure def sometimesFailed(s: Photos): bool = s.visible and s.library.status == R::Failed and not(s.locked)
```

### The grid can hold more than one page

```quint
pure def sometimesPaged(s: Photos): bool = s.paging and s.library.status == R::Loaded and s.rows.size() >= 2

pure val eval_witness_sometimesPaged = (
  ("accessIs", P::Granted, false, Phone),
  ("listed", 1, true, Set(2, 3), Set(3), Set(), 0, 1, true, Set(), Phone),
  ("loadMore", Owner),
  ("listed", 2, true, Set(1), Set(1), Set(), 0, 1, false, Set(), Phone),
)
```

## Story: Look at what I just took on the lock screen

> As the owner of an Alpha image, I want to look at the photos I just took
> from the lock screen, and nobody holding my locked phone to see or change
> anything else in my library.

### From the lock screen, Photos lists only the camera's captures of that session, whatever access it has, and offers no tab, album, search, selection or change

Anything else needs the phone unlocked, which the shell asks for with
"Unlock to continue".

```quint
pure def alwaysTheLockScreenListsOnlyItsSession(s: Photos): bool =
  s.secure implies (s.rows.subseteq(s.only) and s.tab == Library and s.album == 0 and s.albums.size() == 0 and s.filter == Everything
    and not(s.selecting) and s.shelf.dialog == AL::NoDialog and s.job.left.size() == 0)
```

### The lock screen can show what was taken there, with or without access to the library

```quint
pure def sometimesSecureListed(s: Photos): bool = s.secure and s.visible and s.rows.size() > 0 and not(P::allows(s.access))

pure def sometimesSecureWithAccess(s: Photos): bool = s.secure and s.visible and s.rows.size() > 0 and P::allows(s.access)

pure val eval_witness_sometimesSecureWithAccess = (
  ("accessIs", P::Granted, true, Phone), ("hideView", Phone), ("showView", true, Set(1), Phone),
  ("listed", 2, true, Set(1, 2), Set(1), Set(), 0, 1, false, Set(), Phone))
```

## Story: Select photos

> As the owner, I want to select as many photos as I like and favourite,
> share, delete or add them to an album in one step.

### A selection holds only items listed in the grid showing, and is empty outside selection mode

```quint
pure def alwaysSelectionIsListed(s: Photos): bool =
  s.selected.subseteq(s.rows) and (s.selecting implies showsItems(s)) and (not(s.selecting) implies s.selected.size() == 0)
    and s.starred.subseteq(s.rows)
```

### Selection starts over a grid of items, toggles only items it lists, and has no limit

Select all takes every item listed in that grid. When all are already
selected, Deselect all clears the selection and keeps selection mode open.

In standalone Photos, Ask Alpha can press Photos tools and Select in
the loaded, unlocked Library or an open album. It confirms the empty
Select items view when the same grid and rows are showing. It can press
Cancel selection with an empty selection or with items selected,
including after returning from Add to album. It confirms the same grid
with selection mode off and no items selected. Changing the displayed
read, changing the selected items or opening the chooser retires the
earlier offer. Only the fixed controls and title leave these views
through the screen interface. These presses do not change any photo.

```quint
pure def canStartSelect(s: Photos, by: Actor): bool =
  by == Owner and unlocked(s) and not(checkingLimitedAccess(s)) and showsItems(s) and s.rows.size() > 0 and not(s.selecting) and s.shelf.dialog == AL::NoDialog

pure def startSelect(s: Photos, by: Actor): Photos = { ...s, selecting: true, selected: Set() }

pure def canToggle(s: Photos, photo: int, by: Actor): bool =
  by == Owner and not(checkingLimitedAccess(s)) and s.selecting and s.rows.contains(photo) and s.shelf.dialog == AL::NoDialog

pure def toggle(s: Photos, photo: int, by: Actor): Photos =
  { ...s, selected: if (s.selected.contains(photo)) s.selected.exclude(Set(photo)) else s.selected.union(Set(photo)) }

pure def canSelectAll(s: Photos, by: Actor): bool = by == Owner and not(checkingLimitedAccess(s)) and s.selecting and s.shelf.dialog == AL::NoDialog

pure def selectAll(s: Photos, by: Actor): Photos =
  { ...s, selected: if (s.rows.subseteq(s.selected)) Set() else s.rows }

pure def canEndSelect(s: Photos, by: Actor): bool = by == Owner and s.selecting and s.shelf.dialog == AL::NoDialog

pure def endSelect(s: Photos, by: Actor): Photos = { ...s, selecting: false, selected: Set() }
```

### The agent can select items the owner is looking at, while no change runs

The items are listed in the Library or in an open album, also while Memory
covers them.
The phone's shell refuses the agent while Memory shows, so it never
selects in a Library the owner cannot see; the model does not check that.

```quint
pure def canAgentSelect(s: Photos, items: Set[int], by: Actor): bool =
  by == Agent and unlocked(s) and not(checkingLimitedAccess(s)) and showsItems(s) and items.size() > 0 and items.subseteq(s.rows)
    and s.shelf.dialog == AL::NoDialog and not(C::running(s.job))

pure def agentSelect(s: Photos, items: Set[int], by: Actor): Photos = { ...s, selecting: true, selected: items }
```

### Favouriting, sharing or deleting the selection starts one run of changes of exactly the selection, and ends the selection

A favourite of a selection that is all favourites already unfavourites it.
A share covers at most a hundred items. Nothing is tried again while a
change whose outcome is not known waits for the library to be read again.

```quint
pure def starting(change: C::Change, items: Set[int], basis: int, by: Actor, s: Photos): Photos =
  { ...s, job: C::start(s.job, change, items, basis, by), selecting: false, selected: Set() }

pure def canTrashSelected(s: Photos, by: Actor): bool =
  C::canStart(s.job, C::Trash, s.selected, s.revision, by) and unlocked(s) and s.selecting and still(s)

pure def trashSelected(s: Photos, by: Actor): Photos = starting(C::Trash, s.selected, s.revision, by, s)

pure def canFavouriteSelected(s: Photos, by: Actor): bool = canTrashSelected(s, by)

pure def favouriteSelected(s: Photos, by: Actor): Photos =
  starting(C::favouring(s.selected, s.starred), s.selected, s.revision, by, s)

pure def canShareSelected(s: Photos, by: Actor): bool = canTrashSelected(s, by) and s.selected.size() <= C::maxShare

pure def shareSelected(s: Photos, by: Actor): Photos = starting(C::Share, s.selected, s.revision, by, s)
```

### The Viewer's favourite, share or delete of the item open is a change of that one item, at the revision it showed

The exact capture admitted from Camera can receive the Viewer's owner
actions during that visit. It remains separate from the items the grid or
the agent can select. Each library read reconfirms the capture’s current
scope and unchanged content before another action. An unavailable or
changed capture closes its Viewer.

```quint
pure def canRequested(s: Photos, change: C::Change, photo: int, revision: int, by: Actor): bool =
  unlocked(s) and still(s) and (s.rows.contains(photo) or cameraAction(s, photo, revision)) and change != C::Restore
    and C::canStart(s.job, change, Set(photo), revision, by)

pure def requested(s: Photos, change: C::Change, photo: int, revision: int, by: Actor): Photos =
  starting(change, Set(photo), revision, by, s)
```

### The phone sends the run's requests one at a time, each naming the change, its items, the revision decided on and who decided it

```quint
pure def canSendNext(s: Photos, items: Set[int], by: Actor): bool =
  by == Phone and unlocked(s) and fresh(s) and C::canSend(s.job, items)

pure def sendNext(s: Photos, items: Set[int], by: Actor): Done =
  val r = C::send(s.job, items)
  emit(List(ChangeItems({ attempt: r.request.id, change: r.change, items: items, basis: r.basis, by: r.by })), { ...s, job: r })
```

### A request ends as the phone answers it, item by item; when the run is over the grid is read again

Only a confirmed move to Recently deleted retires a Camera capture.
A declined Android confirmation leaves the capture in place even if the
reply also names the item.

```quint
pure def canChanged(s: Photos, attempt: int, done: Set[int], stale: Set[int], by: Actor): bool =
  by == Phone and C::canAnswered(s.job, attempt, done, stale)

pure def changed(s: Photos, attempt: int, done: Set[int], stale: Set[int], declined: bool, known: bool, by: Actor): Done =
  val r = C::answered(s.job, attempt, done, stale, declined, known)
  val result = if (known and not(declined) and s.job.change == C::Trash and done.contains(s.cameraItem)) clearCameraVisit(s) else s
  if (C::running(r)) emit(List(), { ...result, job: r }) else listing(List(), { ...result, job: r })
```

### The owner stops the requests of a run not yet sent

```quint
pure def canCancelRun(s: Photos, by: Actor): bool = by == Owner and C::canCancel(s.job)

pure def cancelRun(s: Photos, by: Actor): Photos = { ...s, job: C::cancel(s.job) }
```

### Undo puts back what the deletion moved, at the revision now listed, until Notices says it is gone

```quint
pure def canUndoTrash(s: Photos, by: Actor): bool =
  C::canUndoTrash(s.job, s.revision, by) and unlocked(s) and s.shelf.dialog == AL::NoDialog and fresh(s)

pure def undoTrash(s: Photos, by: Actor): Photos = { ...s, job: C::undoTrash(s.job, s.revision, by) }

pure val eval_witness_canUndoTrash = (
  ("accessIs", P::Granted, true, Phone),
  ("listed", 1, true, Set(1), Set(1), Set(), 0, 1, false, Set(), Phone),
  ("requested", C::Trash, 1, 1, Owner), ("sendNext", Set(1), Phone),
  ("changed", 1, Set(1), Set(), false, true, Phone), ("undoTrash", Owner))

pure def canUndoLapsed(s: Photos, by: Actor): bool = C::canLapse(s.job, by)

pure def undoLapsed(s: Photos, by: Actor): Photos = { ...s, job: C::lapse(s.job, by) }

pure val eval_witness_canUndoLapsed = (
  ("accessIs", P::Granted, true, Phone),
  ("listed", 1, true, Set(1), Set(1), Set(), 0, 1, false, Set(), Phone),
  ("requested", C::Trash, 1, 1, Owner), ("sendNext", Set(1), Phone),
  ("changed", 1, Set(1), Set(), false, true, Phone), ("undoLapsed", Phone))
```

### Every change is the owner's, of exactly what they chose or confirmed, at the revision they were shown, and nothing is tried again before an unknown outcome is read back

A run starts from the owner's selection, the item open in the Viewer, an
Undo, or a change of the agent's the owner confirmed.

```quint
pure def stepChangesAreTheOwners(before: Photos, via: str, after: Photos, out: List[Effect]): bool =
  out.every(e => match e {
    | ChangeItems(c) =>
        via == "sendNext" and c.by == Owner and fresh(before) and c.items.subseteq(before.job.left)
          and c.change == before.job.change and c.basis == before.job.basis
    | _ => true
  })
    and ((not(C::running(before.job)) and C::running(after.job)) implies (after.job.by == Owner and (
      (Set("trashSelected", "favouriteSelected", "shareSelected").contains(via)
        and after.job.left.subseteq(before.selected) and before.selected.subseteq(after.job.left) and after.job.basis == before.revision)
      or (via == "confirmProposal" and after.job.left.subseteq(before.rows) and after.job.basis == before.revision)
      or (via == "requested" and after.job.left.size() == 1
        and (after.job.left.subseteq(before.rows)
          or (after.job.left.contains(before.cameraItem) and cameraAction(before, before.cameraItem, after.job.basis))))
      or (via == "undoTrash" and after.job.change == C::Restore))))

pure def alwaysRunsAreTheOwners(s: Photos): bool =
  C::alwaysDecidedByTheOwner(s.job) and C::alwaysOneRequestAtATime(s.job) and C::alwaysUndoFollowsADeletion(s.job)
```

### A favourite of the selection unfavourites it exactly when every item selected is a favourite

```quint
pure def stepAFavouriteToggles(before: Photos, via: str, after: Photos): bool =
  via == "favouriteSelected"
    implies (after.job.change == (if (before.selected.subseteq(before.starred)) C::Unfavorite else C::Favorite))
```

### Several items can be selected, a favourite can unfavourite them, and a change's outcome can wait to be read back

```quint
pure def sometimesSeveralSelected(s: Photos): bool = s.selected.size() >= 2

pure def sometimesUnfavouriting(s: Photos): bool = s.job.change == C::Unfavorite and C::running(s.job)

pure def sometimesWaitingForReadBack(s: Photos): bool = s.job.request.outcome == A::Unknown and not(fresh(s)) and s.visible
```

## Story: Change albums from what I am looking at

> As the owner, I want the album dialogs of [Albums](./albums.md) to open
> over the album I am looking at or the photos I selected, and to change
> exactly those.

Ask Alpha is available in the album chooser and the name sheet. It can
open New album and fill Album name. Saving that name or choosing an
existing album to add photos to requires the owner's review.
In standalone Photos, Ask Alpha can press Photos tools, open New album
from the current Albums list or Rename album over the owned album showing,
fill the local Album name and Cancel back to the same list or album.
Renaming uses the displayed owned album and its current read. The offer
uses fixed labels and keeps the existing and draft names private. Save
remains an owner action.

### A new album opens over the Albums tab or from "Add to album"; Rename and Delete open over the album showing; "Add to album" opens over a selection

In standalone Photos, Ask Alpha can press Add to album over the owner's
nonempty grid selection, then press the chooser's Cancel to return to that
same grid and selection. Opening only reads the available albums. Until
that read succeeds, Photos offers neither a cached album nor New album.
If the phone reports a lock, Photos closes the chooser and clears the
library. For other failures the owner can close the chooser and try again. The
screen offer gives the fixed action labels and keeps the photos, album
names and album choices with the owner.

```quint
pure def canNewAlbum(s: Photos, by: Actor): bool =
  by == Owner and unlocked(s) and s.library.status == R::Loaded and AL::canOpenDialog(s.shelf, AL::NewAlbum, 0)
    and ((s.shelf.dialog == AL::NoDialog and s.tab == Albums and s.album == 0) or (s.shelf.dialog == AL::ChooseAlbum and s.cameraAlbumStatus == R::Loaded))

pure def newAlbum(s: Photos, by: Actor): Photos = { ...s, shelf: AL::openDialog(s.shelf, AL::NewAlbum, 0) }

pure def canRenameAlbum(s: Photos, by: Actor): bool =
  by == Owner and unlocked(s) and s.library.status == R::Loaded and s.album != 0 and s.made.contains(s.album)
    and not(s.selecting) and AL::canOpenDialog(s.shelf, AL::RenameAlbum, s.album)
    and s.shelf.dialog == AL::NoDialog

pure def renameAlbum(s: Photos, by: Actor): Photos = { ...s, shelf: AL::openDialog(s.shelf, AL::RenameAlbum, s.album) }

pure def canDeleteAlbum(s: Photos, by: Actor): bool = canRenameAlbum(s, by)

pure def deleteAlbum(s: Photos, by: Actor): Photos = { ...s, shelf: AL::openDialog(s.shelf, AL::DeleteAlbum, s.album) }

pure def canChooseAlbum(s: Photos, by: Actor): bool =
  by == Owner and unlocked(s) and s.library.status == R::Loaded and s.selecting and s.selected.size() > 0 and AL::canOpenDialog(s.shelf, AL::ChooseAlbum, 0)
    and s.shelf.dialog == AL::NoDialog

pure def chooseAlbum(s: Photos, by: Actor): Done =
  val ticket = s.cameraAlbumTicket + 1
  emit(List(ReadCameraAlbums({ photo: 0, ticket: ticket })),
    { ...s, cameraAlbumTicket: ticket, cameraAlbumStatus: R::Loading, shelf: AL::openDialog(s.shelf, AL::ChooseAlbum, 0) })

pure def canCloseDialog(s: Photos, by: Actor): bool = by == Owner and AL::canCloseDialog(s.shelf)

pure def closeDialog(s: Photos, by: Actor): Photos = { ...s, cameraAlbum: 0, shelf: AL::closeDialog(s.shelf) }
```

### The owner can add the Camera capture in the Viewer to an album

The owner opens the album chooser for the exact Camera capture in the
Viewer. Photos closes Info first and reads its current album choices for
that chooser's ticket. Only the first answer for the current chooser counts.
If that answer reports a lock, Photos closes the Viewer and clears the library.
Closing the chooser or refreshing the library clears its capture subject.

```quint
pure def canChooseCameraAlbum(s: Photos, photo: int, revision: int, by: Actor): bool =
  by == Owner and unlocked(s) and still(s) and not(s.selecting) and cameraAction(s, photo, revision)
    and AL::canOpenDialog(s.shelf, AL::ChooseAlbum, 0)

pure def chooseCameraAlbum(s: Photos, photo: int, revision: int, by: Actor): Done =
  val ticket = s.cameraAlbumTicket + 1
  emit(List(ReadCameraAlbums({ photo: photo, ticket: ticket })),
    { ...s, cameraAlbum: photo, cameraAlbumTicket: ticket, cameraAlbumStatus: R::Loading, shelf: AL::openDialog(s.shelf, AL::ChooseAlbum, 0) })

pure def canCameraAlbumsLoaded(s: Photos, photo: int, ticket: int, by: Actor): bool =
  by == Phone and unlocked(s) and s.cameraAlbum == photo and s.cameraAlbumTicket == ticket
    and (photo > 0 or s.selecting)
    and s.shelf.dialog == AL::ChooseAlbum and s.cameraAlbumStatus == R::Loading

pure def cameraAlbumsLoaded(s: Photos, photo: int, ticket: int, choices: Set[int], made: Set[int], by: Actor): Photos =
  { ...s, cameraAlbumStatus: R::Loaded,
    albums: if (s.album == 0) choices else choices.union(Set(s.album)), made: made.intersect(choices) }

pure def canCameraAlbumsFailed(s: Photos, photo: int, ticket: int, by: Actor): bool =
  canCameraAlbumsLoaded(s, photo, ticket, by)

pure def cameraAlbumsFailed(s: Photos, photo: int, ticket: int, by: Actor): Photos =
  { ...s, cameraAlbumStatus: R::Failed }

pure def canCameraAlbumsLocked(s: Photos, photo: int, ticket: int, by: Actor): bool =
  canCameraAlbumsLoaded(s, photo, ticket, by)

pure def cameraAlbumsLocked(s: Photos, photo: int, ticket: int, by: Actor): Done =
  lockedOut(cameraAlbumsFailed(s, photo, ticket, by), s.library.ticket, by)

pure val eval_witness_canCameraAlbumsLocked = (
  ("accessIs", P::Granted, true, Phone),
  ("listed", 1, true, Set(1), Set(1), Set(), 2, 1, false, Set(), Phone),
  ("chooseCameraAlbum", 2, 1, Owner), ("cameraAlbumsLocked", 2, 1, Phone))

pure val eval_witness_canCameraAlbumsFailed = (
  ("accessIs", P::Granted, true, Phone),
  ("listed", 1, true, Set(1), Set(1), Set(), 0, 1, false, Set(), Phone),
  ("startSelect", Owner), ("toggle", 1, Owner), ("chooseAlbum", Owner),
  ("cameraAlbumsFailed", 0, 1, Phone))

pure def sometimesCameraAlbum(s: Photos): bool = s.cameraAlbum > 0 and s.shelf.dialog == AL::ChooseAlbum
```

### A dialog about an album is about the album showing, and "Add to album" has a subject

A Camera capture's album chooser stays on the unfiltered Library.

```quint
pure def alwaysDialogNamesItsSubject(s: Photos): bool =
  ((s.shelf.dialog == AL::RenameAlbum or s.shelf.dialog == AL::DeleteAlbum) implies (s.shelf.target == s.album and s.album != 0))
    and (s.shelf.dialog == AL::ChooseAlbum implies ((s.selecting and s.selected.size() > 0) or s.cameraAlbum != 0))
    and (s.cameraAlbum != 0 implies (s.cameraAlbum == s.cameraItem and not(s.selecting) and unlocked(s)
      and cameraVisit(s) and s.library.status == R::Loaded
      and (s.shelf.dialog == AL::ChooseAlbum or s.shelf.dialog == AL::NewAlbum)))
    and AL::alwaysDialogNamesItsSubject(s.shelf)
```

### Saving a new or renamed album, deleting one once confirmed, adding the selection to one, or taking it out of the album showing sends one album change

Each names its album, the revision of the albums listed and who decided it;
the phone refuses it if the album changed since. A new album made from "Add
to album" takes that dialog's subject with it: the selection, or the Camera
capture the chooser was opened over. Only an album the owner made can be renamed, deleted, added to
or removed from. Built-in albums never count against the limit on new ones.
A change waits for the current listing to load.

```quint
pure def writing(change: AL::AlbumChange, album: int, name: str, letters: int, items: Set[int], proposed: bool, by: Actor, s: Photos): Done =
  val w = AL::write(s.shelf, change, album, name, letters, items.size() > 0, proposed, s.made.size())
  emit(List(WriteAlbum({ attempt: w.write.id, change: change, album: album, name: name, items: items, basis: s.revision, by: by })),
    { ...s, shelf: w })

pure def canSaveAlbum(s: Photos, name: str, letters: int, by: Actor): bool =
  by == Owner and unlocked(s) and s.library.status == R::Loaded
    and ((s.shelf.dialog == AL::NewAlbum and AL::canWrite(s.shelf, AL::Create, 0, name, letters, albumItems(s).size() > 0, false, s.made.size()))
      or (s.shelf.dialog == AL::RenameAlbum and s.made.contains(s.shelf.target) and AL::canWrite(s.shelf, AL::Rename, s.shelf.target, name, letters, false, false, s.made.size())))

pure def saveAlbum(s: Photos, name: str, letters: int, by: Actor): Done =
  if (s.shelf.dialog == AL::NewAlbum) writing(AL::Create, 0, name, letters, albumItems(s), false, by, s)
  else writing(AL::Rename, s.shelf.target, name, letters, Set(), false, by, s)

pure def canAddTo(s: Photos, album: int, by: Actor): bool =
  by == Owner and unlocked(s) and s.library.status == R::Loaded and s.cameraAlbumStatus == R::Loaded
    and (s.selecting or s.cameraAlbum != 0) and s.albums.contains(album) and s.made.contains(album)
    and AL::canWrite(s.shelf, AL::Add, album, "", 0, albumItems(s).size() > 0, false, s.made.size())

pure def addTo(s: Photos, album: int, by: Actor): Done = writing(AL::Add, album, "", 0, albumItems(s), false, by, s)

pure def canConfirmDelete(s: Photos, by: Actor): bool =
  by == Owner and unlocked(s) and s.library.status == R::Loaded and s.made.contains(s.shelf.target)
    and AL::canWrite(s.shelf, AL::Delete, s.shelf.target, "", 0, false, false, s.made.size())

pure def confirmDelete(s: Photos, by: Actor): Done = writing(AL::Delete, s.shelf.target, "", 0, Set(), false, by, s)

pure def canRemoveSelected(s: Photos, by: Actor): bool =
  by == Owner and unlocked(s) and s.library.status == R::Loaded and s.album != 0 and s.made.contains(s.album) and s.selecting
    and AL::canWrite(s.shelf, AL::Remove, s.album, "", 0, s.selected.size() > 0, false, s.made.size())

pure def removeSelected(s: Photos, by: Actor): Done = writing(AL::Remove, s.album, "", 0, s.selected, false, by, s)

pure val eval_witness_canRemoveSelected = (
  ("accessIs", P::Granted, true, Phone), ("showTab", Albums, Owner),
  ("listed", 2, true, Set(1), Set(), Set(), 0, 1, false, Set(1), Phone),
  ("openAlbum", 1, Owner), ("listed", 3, true, Set(1), Set(1), Set(), 0, 1, false, Set(), Phone),
  ("startSelect", Owner), ("toggle", 1, Owner), ("removeSelected", Owner))
```

### An album change is the owner's, carries exactly the selection or the items confirmed, to an album listed or the album showing

It is sent while Photos is unlocked and its listing loaded, at the revision
listed. An add, a removal or a new album from a dialog carries exactly the
dialog's subject: the selection, or the one Camera capture when the chooser
was opened over it in the Viewer, and then an add needs no selection. A new
album the owner confirms for the agent carries the items confirmed, at least
one and all listed. An add goes to an album listed, a removal comes from
the album showing, and a deletion is of the album showing once its Delete
dialog is open.

```quint
pure def stepAlbumChangesCarryTheSelection(before: Photos, via: str, after: Photos, out: List[Effect]): bool =
  out.every(e => match e {
    | WriteAlbum(w) =>
        w.by == Owner and w.basis == before.revision and before.library.status == R::Loaded and unlocked(before)
          and (w.change != AL::Create implies before.made.contains(w.album))
          and (w.change == AL::Add implies before.cameraAlbumStatus == R::Loaded)
          and ((w.change == AL::Add or w.change == AL::Remove or (w.change == AL::Create and via != "confirmAlbum"))
            implies (w.items.subseteq(albumItems(before)) and albumItems(before).subseteq(w.items)))
          and (via == "confirmAlbum" implies (w.change == AL::Create and w.items.size() > 0 and w.items.subseteq(before.rows)))
          and (w.change == AL::Add implies (before.albums.contains(w.album) and (before.selecting or before.cameraAlbum != 0) and w.items.size() > 0))
          and (w.change == AL::Remove implies (w.album == before.album and before.selecting and w.items.size() > 0))
          and (w.change == AL::Delete implies (before.shelf.dialog == AL::DeleteAlbum and w.album == before.album))
    | _ => true
  })
```

### An album change ends as the phone answers it; the albums are read again, a change that carried the selection ends it, and a deleted album showing closes

Photos then reads again what it shows, if it is showing: the album list on
the Albums tab with no album open, or else the grid, keeping the album list
as it was. A change that carried the selection ends it unless the phone
refused it. A confirmed deletion of the album open closes it and ends any
selection.

```quint
pure def canAlbumWritten(s: Photos, attempt: int, by: Actor): bool = by == Phone and AL::canWritten(s.shelf, attempt)

pure def albumWritten(s: Photos, attempt: int, confirmed: bool, known: bool, by: Actor): Done =
  val w = AL::written(s.shelf, attempt, confirmed, known)
  val gone = w.write.outcome == A::Confirmed and s.shelf.change == AL::Delete and s.shelf.album == s.album and s.album != 0
  val ends = (s.shelf.carried and w.write.outcome != A::Refused) or gone
  listing(List(), {
    ...s, shelf: w, album: if (gone) 0 else s.album,
    rows: if (gone) Set() else s.rows, mine: if (gone) Set() else s.mine, starred: if (gone) Set() else s.starred,
    selecting: s.selecting and not(ends), selected: if (ends) Set() else s.selected,
  })
```

### Items can be added to an album, and a deleted album showing closes

```quint
pure def sometimesAddingToAlbum(s: Photos): bool = s.shelf.write.outcome == A::Sent and s.shelf.change == AL::Add and s.tab == Library

pure val eval_witness_sometimesAddingToAlbum = (
  ("accessIs", P::Granted, true, Phone), ("showTab", Albums, Owner),
  ("listed", 2, true, Set(1), Set(), Set(), 0, 1, false, Set(1), Phone),
  ("showTab", Library, Owner), ("listed", 3, true, Set(1), Set(1), Set(), 0, 1, false, Set(), Phone),
  ("startSelect", Owner), ("toggle", 1, Owner), ("chooseAlbum", Owner),
  ("cameraAlbumsLoaded", 0, 1, Set(1), Set(1), Phone), ("addTo", 1, Owner))

pure def sometimesAlbumDeleted(s: Photos): bool =
  s.shelf.change == AL::Delete and s.shelf.write.outcome == A::Confirmed and s.tab == Albums and s.album == 0

pure val eval_witness_sometimesAlbumDeleted = (
  ("accessIs", P::Granted, true, Phone), ("showTab", Albums, Owner),
  ("listed", 2, true, Set(1), Set(), Set(), 0, 1, false, Set(1), Phone),
  ("openAlbum", 1, Owner), ("listed", 3, true, Set(), Set(), Set(), 0, 1, false, Set(), Phone),
  ("deleteAlbum", Owner), ("confirmDelete", Owner),
  ("albumWritten", 1, true, true, Phone))
```

## Story: Carry out what I confirmed for Alpha

> As the owner, I want a change or an album Alpha's agent proposed, and I
> confirmed, carried out exactly, and only on the library I was shown.

### The owner's confirmation of the agent's change starts a run of exactly those items, while they are still listed at the revision proposed

[Photos for Alpha](./agent.md) shows the proposal and hands over only what
the owner confirmed; it never recovers anything.

```quint
pure def canConfirmProposal(s: Photos, change: C::Change, items: Set[int], basis: int, by: Actor): bool =
  unlocked(s) and still(s) and showsItems(s) and items.subseteq(s.rows) and basis == s.revision
    and change != C::Restore and C::canStart(s.job, change, items, basis, by)

pure def confirmProposal(s: Photos, change: C::Change, items: Set[int], basis: int, by: Actor): Photos =
  starting(change, items, basis, by, s)
```

### The owner's confirmation of the agent's album makes it with exactly those items, while they are still listed at the revision proposed

```quint
pure def canConfirmAlbum(s: Photos, name: str, letters: int, items: Set[int], basis: int, by: Actor): bool =
  by == Owner and unlocked(s) and still(s) and s.library.status == R::Loaded and items.size() > 0 and items.subseteq(s.rows) and basis == s.revision
    and AL::canWrite(s.shelf, AL::Create, 0, name, letters, true, true, s.made.size())

pure def confirmAlbum(s: Photos, name: str, letters: int, items: Set[int], basis: int, by: Actor): Done =
  writing(AL::Create, 0, name, letters, items, true, by, s)
```

### The agent's change can be under way, and its album made

```quint
pure def sometimesProposalRunning(s: Photos): bool = C::running(s.job) and s.job.change == C::Share and s.job.requests >= 1

pure val eval_witness_sometimesProposalRunning = (
  ("accessIs", P::Granted, true, Phone),
  ("listed", 1, true, Set(1), Set(1), Set(), 0, 1, false, Set(), Phone),
  ("confirmProposal", C::Share, Set(1), 1, Owner), ("sendNext", Set(1), Phone))

pure def sometimesProposedAlbum(s: Photos): bool = s.shelf.proposed and s.shelf.write.outcome == A::Confirmed
```

### A saved copy the earlier Alpha left pending is checked once instead of forgotten

On the phone the earlier Alpha kept the one pending saved-copy operation
id under `alpha.photos.pending-copy.v1`. When Camera or Photos starts on
the phone and that record holds an operation id, its outcome is checked
once through the phone's edit receipt, never saved again, and the record
is removed only once the phone settles it (saved or no longer pending). A
record that is not an operation id, or one whose receipt is still unknown
or unreachable, stays where it is. The browser build kept its own
receipts in its library, so it leaves the phone record alone.

```quint
type PendingOutcome = PendingUnknown | PendingSaved | PendingGone

pure def previousCopyCleared(hasRecord: bool, receipt: PendingOutcome): bool =
  hasRecord and receipt != PendingUnknown

pure def lawAnUnsettledPreviousCopyIsNeverForgotten(hasRecord: bool, receipt: PendingOutcome): bool =
  (hasRecord and receipt == PendingUnknown) implies not(previousCopyCleared(hasRecord, receipt))
```
