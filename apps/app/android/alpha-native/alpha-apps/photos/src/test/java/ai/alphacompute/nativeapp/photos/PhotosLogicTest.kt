package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.CLEAR_SEARCH_LABEL
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotosLogicTest {
    @Test
    fun rotatingTheViewerWaitsForTheMatchingRevisionWithoutKeepingTheListing() {
        val item = sampleItems.first()
        val old = PhotosStore()
        old.setPermissionState(PhotosPermissionState.FULL)
        old.replaceItems(sampleItems)
        old.updateSearch("Orchid")
        old.openViewer(item.uriString)
        old.setInfoSheetOpen(true)
        val place = requireNotNull(old.place())
        fun resumed() = PhotosStore().apply {
            setPermissionState(PhotosPermissionState.FULL)
            returnTo(place)
            assertTrue(uiState.value.items.isEmpty())
            assertNull(uiState.value.activeViewerItem)
            assertEquals("Orchid", uiState.value.searchQuery)
            assertFalse(uiState.value.isInfoSheetOpen)
        }
        val copy = item.copy()
        val same = resumed()
        same.replaceItems(listOf(copy))
        assertSame(copy, same.uiState.value.activeViewerItem)
        val changed = resumed()
        changed.replaceItems(listOf(item.copy(modifiedVersion = item.modifiedVersion + 1)))
        assertNull(changed.uiState.value.activeViewerUri)
        val moved = resumed()
        moved.selectTab(PhotosTab.ALBUMS)
        moved.replaceItems(sampleItems)
        assertNull(moved.uiState.value.activeViewerUri)
        val limited = resumed()
        limited.setPermissionState(PhotosPermissionState.PARTIAL)
        limited.replaceItems(sampleItems)
        assertEquals("", limited.uiState.value.searchQuery)
        assertNull(limited.uiState.value.activeViewerUri)
        assertNull(limited.place())
        old.closeViewer()
        assertNull(old.place()?.viewer)
    }

    @Test
    fun anOpenWaitsForTheViewerAndDoesNotReportAFileCount() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        store.selectTab(PhotosTab.ALBUMS)
        store.updateSearch("Hidden")
        val replies = mutableListOf<String?>()
        fun route(path: String) = VerifiedAgentOpen("alpha://photos/$path", "p", 1, "nonce", null) { _, _, json, _ ->
            replies += json
        }
        val newest = route("newest")
        var result: String? = null
        assertTrue(PhotosAgentOpenHandler.apply(store, newest) { item, json ->
            assertSame(store.uiState.value.items.first(), item)
            result = json
        })
        assertEquals(PhotosTab.ALL, store.uiState.value.selectedTab)
        assertEquals("", store.uiState.value.searchQuery)
        assertTrue(replies.isEmpty())
        newest.reply(true, result, null)
        assertEquals(listOf("""{"view":"photos","tab":"all"}"""), replies)
        for (bad in listOf("newest?kind=unknown", "newest?q=other")) {
            assertFalse(PhotosAgentOpenHandler.apply(store, route(bad)))
        }
        val original = sampleItems.first()
        store.replaceItems(listOf(original, original.copy(uriString = "content://other/item")))
        assertFalse(PhotosAgentOpenHandler.apply(store, route("item/" + original.id)))
    }

    @Test
    fun reusedUriCannotKeepThePreviousImageOrExifVisible() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        val original = sampleItems.first().copy(modifiedVersion = 7)
        val changed = original.copy(modifiedVersion = 8)
        assertFalse(original.bitmapKey(360) == changed.bitmapKey(360))
        store.replaceItems(listOf(original))
        store.openViewer(original.uriString)
        store.setInfoSheetOpen(true)
        val request = store.uiState.value.infoRequest
        store.beginLibraryRead()
        store.replaceItems(listOf(original.copy()))
        assertEquals(original, store.uiState.value.activeViewerItem)
        assertSame(original, store.uiState.value.items.single())
        store.beginLibraryRead()
        store.replaceItems(listOf(original.copy(), sampleItems.last()))
        assertSame(original, store.uiState.value.activeViewerItem)
        store.replaceItems(listOf(changed))
        store.setLoadedExif(request, original.uriString, PhotoExifMetadata(cameraMake = "old"))
        assertNull(store.uiState.value.activeViewerItem)
        assertFalse(store.uiState.value.isInfoSheetOpen)
        assertNull(store.uiState.value.activeExif)
    }

    // spec/app/photos/index.md, "Story: Give Photos access"
    @Test
    fun denialSurvivesResumeAndLimitedAccessOffersOnlySupportedReselection() {
        val store = PhotosStore()
        assertEquals(PhotosAccess.ASK, store.uiState.value.access)
        repeat(2) {
            store.setPermissionState(PhotosPermissionState.DENIED, askedLibrary = true)
            assertEquals(PhotosAccess.SETTINGS, store.uiState.value.access)
        }
        store.setPermissionState(PhotosPermissionState.PARTIAL, askedLibrary = true)
        assertEquals(PhotosAccess.SETTINGS, store.uiState.value.access)
        store.setPermissionState(PhotosPermissionState.PARTIAL, askedLibrary = true, supportsReselection = true)
        assertEquals(PhotosAccess.RESELECT, store.uiState.value.access)
        store.setPermissionState(PhotosPermissionState.FULL, askedLibrary = true, supportsReselection = true)
        assertNull(store.uiState.value.access)
    }

    // spec/app/photos/index.md, "Story: Browse the library"
    @Test
    fun onlyCompletedReadsCanReportAnEmptyLibraryAndFailuresClearPrivateMedia() {
        val store = PhotosStore()
        assertNull(store.uiState.value.emptyReason)
        for (grant in listOf(PhotosScope(true, false), PhotosScope(false, true), PhotosScope(false, false, true))) {
            store.setPermissionState(grant.permission)
            assertNull(store.uiState.value.emptyReason)
            store.replaceItems(emptyList())
            for (tab in PhotosTab.entries) {
                store.selectTab(tab)
                assertEquals(PhotosEmptyReason.LIMITED, store.uiState.value.emptyReason)
            }
        }
        store.selectTab(PhotosTab.ALL)
        store.updateSearch("missing")
        assertEquals(PhotosEmptyReason.SEARCH, store.uiState.value.emptyReason)
        store.updateSearch("")
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        store.openViewer(sampleItems.first().uriString)
        store.setInfoSheetOpen(true)
        store.setPermissionState(PhotosPermissionState.FULL, readFailed = true)
        store.replaceItems(sampleItems)
        assertTrue(store.uiState.value.items.isEmpty())
        assertNull(store.uiState.value.activeViewerItem)
        assertFalse(store.uiState.value.isLoadingExif)
        assertNull(store.uiState.value.emptyReason)
        assertNull(PhotosScreenFrames().capture(store.uiState.value, emptyMap()))
        store.beginLibraryRead()
        assertNull(store.uiState.value.emptyReason)
        store.replaceItems(emptyList())
        assertEquals(PhotosEmptyReason.LIBRARY, store.uiState.value.emptyReason)
        store.openExternalViewItem(sampleItems.first())
        store.setPermissionState(PhotosPermissionState.LOCKED, externalReadGranted = true)
        store.openExternalViewItem(sampleItems.first())
        store.replaceItems(sampleItems)
        assertNull(store.uiState.value.activeViewerItem)
        assertTrue(store.uiState.value.items.isEmpty())
        assertNull(store.uiState.value.access)
        assertNull(store.uiState.value.emptyReason)
        assertTrue(PhotosContextBuilder.fromState(store.uiState.value).sensitive)
    }

    @Test
    fun narrowingLibraryAccessDropsPrivateViewsAndPreservesSeparateOpenItem() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        store.openAlbum("camera")
        store.openViewer(sampleItems.first().uriString)
        store.setInfoSheetOpen(true)
        store.setPermissionState(PhotosPermissionState.PARTIAL)
        assertTrue(store.uiState.value.items.isEmpty())
        assertNull(store.uiState.value.selectedAlbumId)
        assertNull(store.uiState.value.activeViewerItem)
        assertFalse(store.uiState.value.isLoadingExif)
        store.replaceItems(sampleItems.take(1))
        store.setPermissionState(PhotosPermissionState.PARTIAL)
        assertTrue(store.uiState.value.items.isEmpty())
        val explicit = sampleItems.first().copy(uriString = "content://sender/one")
        store.openExternalViewItem(explicit)
        store.setPermissionState(PhotosPermissionState.DENIED, externalReadGranted = true)
        store.replaceItems(sampleItems)
        assertTrue(store.uiState.value.items.isEmpty())
        assertEquals(explicit, store.uiState.value.activeViewerItem)
        store.setInfoSheetOpen(true)
        store.setPermissionState(PhotosPermissionState.DENIED, externalReadGranted = false)
        assertNull(store.uiState.value.externalViewItem)
        assertNull(store.uiState.value.activeViewerUri)
        assertNull(store.uiState.value.activeExif)
        assertFalse(store.uiState.value.isInfoSheetOpen)
    }

    // spec/app/photos/viewer.md, "Back from a Camera capture returns to Camera"
    @Test
    fun externalPreviewNeverInheritsLibraryActionsEvenForAnIdenticalUri() {
        val store = PhotosStore()
        val first = sampleItems.first()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        store.openExternalViewItem(first)
        assertSame(first, store.uiState.value.activeViewerItem)
        assertNull(store.uiState.value.libraryViewerItem)
        assertNull(store.stepViewer(1))
        store.setInfoSheetOpen(true)
        assertFalse(store.uiState.value.isInfoSheetOpen)
        assertFalse(store.uiState.value.isLoadingExif)
        assertSame(first, store.uiState.value.externalViewItem)
        store.closeViewer()
        store.openViewer(first.uriString)
        assertSame(first, store.uiState.value.libraryViewerItem)
        store.setInfoSheetOpen(true)
        assertTrue(store.uiState.value.isInfoSheetOpen)
    }

    // spec/app/photos/viewer.md, "Story: Share what I am looking at"
    @Test
    fun refreshSuspendsLibraryActionsUntilTheSameRevisionReturns() {
        val store = PhotosStore()
        val first = sampleItems.first()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        store.openViewer(first.uriString)
        store.beginLibraryRead()
        assertNull(store.uiState.value.libraryViewerItem)
        assertNull(store.stepViewer(1))
        store.setInfoSheetOpen(true)
        assertFalse(store.uiState.value.isInfoSheetOpen)
        store.replaceItems(sampleItems)
        assertSame(first, store.uiState.value.libraryViewerItem)
        store.beginLibraryRead()
        store.replaceItems(listOf(first.copy(modifiedVersion = first.modifiedVersion + 1)))
        assertNull(store.uiState.value.activeViewerItem)
    }

    @Test
    fun pendingAgentHandoffCannotOverrideLaterNavigationEvenAfterReturningToLibrary() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        val revision = store.navigationRevision
        store.selectTab(PhotosTab.VIDEOS)
        store.selectTab(PhotosTab.ALL)
        store.replaceItems(sampleItems)
        var rejected: String? = null
        val target = VerifiedAgentOpen("alpha://photos/newest", "claim", 1, "nonce", null) { _, _, _, error -> rejected = error }
        assertFalse(PhotosAgentOpenHandler.apply(store, target, revision))
        assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, rejected)
        assertNull(store.uiState.value.activeViewerItem)
        assertFalse(PhotosAgentOpenHandler.apply(store, VerifiedAgentOpen("alpha://photos/invalid", "claim", 2, "n", null)))
        val beforeTools = store.navigationRevision
        store.setToolsOpen(true)
        store.setSearchExpanded(true)
        val previous = VerifiedAgentOpen("alpha://photos/newest", "claim", 3, "n", null)
        assertFalse(PhotosAgentOpenHandler.apply(store, previous, beforeTools))
        assertNull(store.uiState.value.activeViewerItem)
    }

    @Test
    fun metadataCanFinishOnlyTheOpenInfoSheet() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        val uri = sampleItems.first().uriString
        store.openViewer(uri)
        store.setInfoSheetOpen(true)
        val old = store.uiState.value.infoRequest
        store.stepViewer(1)
        store.setInfoSheetOpen(true)
        val metadata = PhotoExifMetadata(cameraMake = "test")
        store.setLoadedExif(old, uri, metadata)
        assertNull(store.uiState.value.activeExif)
        store.openViewer(uri)
        store.setInfoSheetOpen(true)
        store.setLoadedExif(old, uri, metadata)
        assertNull(store.uiState.value.activeExif)
        store.setLoadedExif(store.uiState.value.infoRequest, uri, metadata)
        assertEquals(metadata, store.uiState.value.activeExif)
        store.replaceItems(emptyList())
        assertFalse(store.uiState.value.isInfoSheetOpen)
        assertNull(store.uiState.value.activeExif)
    }

    private val sampleItems = listOf(
        PhotoItem(
            id = 1L,
            uriString = "content://media/external/images/media/1",
            displayName = "IMG_20261207_100000.jpg",
            mimeType = "image/jpeg",
            kind = MediaKind.IMAGE,
            dateTakenMs = 1_796_640_000_000L,
            sizeBytes = 2_400_000L,
            width = 4032,
            height = 3024,
            bucketId = "camera",
            bucketName = "Camera",
            relativePath = "DCIM/Camera/",
        ),
        PhotoItem(
            id = 2L,
            uriString = "content://media/external/video/media/2",
            displayName = "VID_20261207_090000.mp4",
            mimeType = "video/mp4",
            kind = MediaKind.VIDEO,
            dateTakenMs = 1_796_636_400_000L,
            sizeBytes = 18_500_000L,
            width = 1920,
            height = 1080,
            durationMs = 74_000L,
            bucketId = "camera",
            bucketName = "Camera",
            relativePath = "Movies/Camera/",
        ),
        PhotoItem(
            id = 3L,
            uriString = "content://media/external/images/media/3",
            displayName = "Screenshot_Alpha.png",
            mimeType = "image/png",
            kind = MediaKind.IMAGE,
            dateTakenMs = 1_796_550_000_000L,
            sizeBytes = 512_000L,
            width = 1080,
            height = 2400,
            bucketId = "screenshots",
            bucketName = "Screenshots",
            relativePath = "Pictures/Screenshots/",
        ),
    )

    @Test
    fun tabsAlbumsAndSearchFilterCorrectly() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)

        assertEquals(3, store.uiState.value.visibleItems.size)
        assertEquals(2, store.uiState.value.albums.size)
        assertEquals("Camera", store.uiState.value.albums.first().name)
        assertEquals(2, store.uiState.value.albums.first().itemCount)

        store.selectTab(PhotosTab.VIDEOS)
        assertEquals(1, store.uiState.value.visibleItems.size)
        assertEquals(MediaKind.VIDEO, store.uiState.value.visibleItems.first().kind)

        store.openAlbum("screenshots")
        assertEquals(1, store.uiState.value.visibleItems.size)
        assertEquals("Screenshot_Alpha.png", store.uiState.value.visibleItems.first().displayName)

        store.selectTab(PhotosTab.ALL)
        store.updateSearch("alpha")
        assertEquals(1, store.uiState.value.visibleItems.size)
    }

    @Test
    fun pickModeFiltersOutVideosAndViewerStepsAndDeletesCleanly() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        store.setPickMode(true)

        assertEquals(2, store.uiState.value.visibleItems.size)
        assertTrue(store.uiState.value.visibleItems.all { it.kind == MediaKind.IMAGE })

        store.setPickMode(false)
        store.openViewer(sampleItems[0].uriString)
        assertEquals(1L, store.uiState.value.activeViewerItem?.id)

        val next = store.stepViewer(1)
        assertEquals(2L, next?.id)
        assertEquals(2L, store.uiState.value.activeViewerItem?.id)

        store.removeDeletedItem(sampleItems[1].uriString)
        assertEquals(2, store.uiState.value.items.size)
        assertEquals(3L, store.uiState.value.activeViewerItem?.id)
    }

    @Test
    fun formattersProduceCleanReadableMetadata() {
        assertEquals("1:14", PhotosOrganizer.formatDuration(74_000L))
        assertEquals("1:01:05", PhotosOrganizer.formatDuration(3_665_000L))
        assertEquals("500.0 KB", PhotosOrganizer.formatFileSize(512_000L))
        assertEquals("12.2 MP", PhotosOrganizer.formatMegapixels(4032, 3024))
        assertEquals("1/125 s", PhotosOrganizer.formatShutterSpeed("0.008"))
        assertEquals("2.0 s", PhotosOrganizer.formatShutterSpeed("2.0"))
        assertEquals(
            listOf("1/4 s", "0.3 s", "1/3 s", "0.4 s", "1/2 s", "0.6 s", "0.8 s", "1.0 s"),
            listOf("0.25", "0.3", "0.3333", "0.4", "0.5", "0.6", "0.8", "1").map(PhotosOrganizer::formatShutterSpeed),
        )

        val exif = PhotoExifMetadata(cameraMake = "Alpha", cameraModel = "Alpha Phone 1")
        assertEquals("Alpha Phone 1", exif.cameraSummary)
    }

    // spec/app/photos/viewer.md, "Story: Share what I am looking at"
    @Test
    fun attachingRequiresTheSameOrdinaryStillAndTheSameOpening() {
        val store = PhotosStore()
        val still = sampleItems.first()
        val video = sampleItems.first { it.kind == MediaKind.VIDEO }
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        store.openViewer(still.uriString)
        val revision = store.navigationRevision
        assertTrue(store.canAsk(still, revision))
        assertFalse(store.canAsk(still.copy(), revision))
        store.beginLibraryRead()
        assertFalse(store.canAsk(still, revision))
        store.replaceItems(sampleItems)
        assertTrue(store.canAsk(still, revision))
        store.closeViewer()
        store.openViewer(still.uriString)
        assertFalse(store.canAsk(still, revision))
        store.setInfoSheetOpen(true)
        assertFalse(store.canAsk(still, store.navigationRevision))
        store.openViewer(video.uriString)
        assertFalse(store.canAsk(video, store.navigationRevision))
        store.openExternalViewItem(still)
        assertFalse(store.canAsk(still, store.navigationRevision))
        store.setPermissionState(PhotosPermissionState.LOCKED)
        assertFalse(store.canAsk(still, store.navigationRevision))
    }

    @Test
    fun intentParserAndDateGroupingWorkAccurately() {
        val pick = PhotosIntentParser.parse(PhotosIntentParser.ACTION_PICK, null, "image/*")
        assertTrue(pick is ParsedPhotosIntent.PickImage)

        val view = PhotosIntentParser.parse(
            PhotosIntentParser.ACTION_VIEW,
            "content://media/external/images/media/1",
            "image/jpeg",
        ) as? ParsedPhotosIntent.ViewMedia
        assertNotNull(view)
        assertEquals("content://media/external/images/media/1", view!!.uriString)

        val groups = PhotosOrganizer.groupByDate(sampleItems, nowMs = 1_796_640_100_000L)
        assertTrue(groups.isNotEmpty())
        assertEquals("Today", groups.first().label)
    }

    @Test
    fun agentOpenAndContextPublishReflectActiveScreen() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)

        var switchedResult = false
        val openAlbum = VerifiedAgentOpen(
            uri = "alpha://photos/album/Camera",
            claimId = "c1",
            ticket = 1,
            nonce = "n1",
            payload = null,
            replySink = { _, switched, _, _ -> switchedResult = switched },
        )
        assertTrue(PhotosAgentOpenHandler.apply(store, openAlbum))
        assertTrue(switchedResult)
        assertEquals("camera", store.uiState.value.selectedAlbumId)

        val openItem = VerifiedAgentOpen(
            uri = "alpha://photos/item/1",
            claimId = "c2",
            ticket = 2,
            nonce = "n2",
            payload = null,
        )
        assertTrue(PhotosAgentOpenHandler.apply(store, openItem))
        assertEquals(1L, store.uiState.value.activeViewerItem?.id)

        val ctx = PhotosContextBuilder.fromState(store.uiState.value)
        assertEquals("photos", ctx.view)
        assertEquals("viewer", ctx.screen)
        assertNull(ctx.focusedEntityId)
        assertFalse(ctx.toString().contains(sampleItems.first().displayName))
        assertFalse(ctx.toString().contains(sampleItems.first().uriString))

        var refusedErr: String? = null
        val badHost = VerifiedAgentOpen(
            uri = "alpha://files/downloads",
            claimId = "c3",
            ticket = 3,
            nonce = "n3",
            payload = null,
            replySink = { _, _, _, err -> refusedErr = err },
        )
        assertFalse(PhotosAgentOpenHandler.apply(store, badHost))
        assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, refusedErr)
    }

    // spec/app/photos/viewer.md, "Story: Look at a photo or video"
    @Test
    fun openingRequiresTheOriginalRevisionOrTheSameDecodedPausedPlayer() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        val image = sampleItems.first()
        val clip = sampleItems.single { it.kind == MediaKind.VIDEO }
        val imageClose = PhotoTarget.Button(PHOTOS_CLOSE_VIEWER_LABEL)
        fun frame(vararg targets: PhotoTarget) = PhotosScreenFrame(
            store.uiState.value, targets.associateWith { PhotoMount() },
        )
        store.openViewer(image.uriString)
        assertFalse(frame(imageClose).opened(image))
        assertFalse(frame(imageClose, PhotoTarget.Item(1, image.uriString)).opened(image))
        assertFalse(frame(imageClose, PhotoTarget.Decoded(image.copy(modifiedVersion = 9))).opened(image))
        assertTrue(frame(imageClose, PhotoTarget.Decoded(image)).opened(image))
        store.openViewer(clip.uriString)
        val close = PhotoTarget.Button("Close video")
        var playing = false
        fun player() = VideoSeeks(clip.uriString, 4_000, { if (playing) null else 0 }, {}, {})
        val ready = player()
        val decoded = PhotoTarget.Decoded(clip, ready)
        val play = PhotoTarget.Playback(ready, "Play")
        assertFalse(frame(close, play).opened(clip))
        assertFalse(frame(close, PhotoTarget.Decoded(clip), play).opened(clip))
        assertFalse(frame(close, decoded, PhotoTarget.Playback(player(), "Play")).opened(clip))
        assertFalse(frame(imageClose, decoded, play).opened(clip))
        val paused = frame(close, decoded, play)
        assertTrue(paused.opened(clip))
        playing = true
        assertFalse(paused.opened(clip))
        playing = false
        ready.seek(0)
        assertFalse(paused.opened(clip))
        ready.completed()
        assertTrue(paused.opened(clip))
    }

    // spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
    @Test
    fun screenActionsSupportGallerySearchTabsAndAskAlphaInViewer() = runTest {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        val frames = PhotosScreenFrames()
        val caller = Any()
        val mounts = mutableMapOf<PhotoTarget, PhotoMount>()
        var drawField = true
        var position = 1
        var drawViewer = true
        var drawDecoded = true
        var drawPosition = true
        var playing = false
        var muted = false
        var completed = false
        val video = sampleItems.single { it.kind == MediaKind.VIDEO }
        var measuredMs = 300
        var shownMs = measuredMs
        val seeks = mutableListOf<Int>()
        val player = VideoSeeks(
            uri = video.uriString,
            durationMs = video.durationMs.toInt(),
            pausedPosition = { measuredMs.takeUnless { playing } },
            write = { seeks.add(it) },
            show = { shownMs = it },
        )
        var onReadback: () -> Unit = {}
        fun draw(): PhotosScreenFrame? {
            val state = store.uiState.value
            val targets = mutableListOf<PhotoTarget>()
            fun button(label: String) { targets.add(PhotoTarget.Button(label)) }
            when {
                state.isInfoSheetOpen -> button(requireNotNull(state.activeViewerItem).closeInfoLabel)
                state.activeViewerUri != null -> if (drawViewer) {
                    val item = requireNotNull(state.activeViewerItem)
                    button(item.closeLabel)
                    button(item.infoLabel)
                    button(PHOTOS_NEXT_LABEL)
                    button(PHOTOS_PREVIOUS_LABEL)
                    button(PHOTOS_SHARE_LABEL)
                    button(PHOTOS_DELETE_LABEL)
                    if (drawDecoded && item.kind == MediaKind.VIDEO) {
                        targets.add(PhotoTarget.Decoded(item, player))
                        if (!playing && drawPosition) player.target(shownMs)?.let { targets.add(it) }
                        val toggle = PhotoTarget.Playback(player, if (playing) "Pause" else "Play")
                        val sound = PhotoTarget.Playback(player, if (muted) "Unmute" else "Mute")
                        targets.add(toggle)
                        targets.add(sound)
                        mounts.getOrPut(toggle) {
                            PhotoMount {
                                playing = !playing
                                !completed
                            }
                        }
                        mounts.getOrPut(sound) {
                            PhotoMount {
                                muted = !muted
                                true
                            }
                        }
                    } else if (drawDecoded) {
                        targets.add(PhotoTarget.Decoded(item))
                    }
                }
                state.toolsOpen -> button(if (state.showSearchField) "Hide search" else "Search")
                else -> {
                    button(PHOTOS_TOOLS_LABEL)
                    if (state.selectedAlbumId != null) button(PHOTOS_BACK_ALBUM_LABEL)
                    else PhotosTab.entries.forEach { button(it.label) }
                    if (state.showSearchField && (drawField || state.searchQuery.isEmpty())) {
                        targets.add(PhotoTarget.Field(state.searchQuery))
                        button(CLEAR_SEARCH_LABEL)
                    }
                    if (state.selectedTab == PhotosTab.ALBUMS && state.selectedAlbumId == null) {
                        state.albums.getOrNull(position - 1)?.let { targets.add(PhotoTarget.Album(position, it.bucketId)) }
                    } else {
                        state.visibleItems.getOrNull(position - 1)?.let { targets.add(PhotoTarget.Item(position, it.uriString)) }
                    }
                }
            }
            return frames.capture(state, targets.associateWith { mounts.getOrPut(it) { PhotoMount() } })
        }
        val actions = ScreenActions<Any, PhotosScreenFrame> { frame ->
            store.photosScreenSurface(frame, { store.setInfoSheetOpen(true) }) { expected, shown ->
                onReadback()
                val after = draw()
                true.takeIf { after != null && after.state === expected && shown(after) }
            }
        }
        fun offer() = requireNotNull(actions.offer(caller, draw()))
        fun target(label: String) = offer().targets.single { it.label == label }.id
        suspend fun press(label: String) = actions.perform(caller, draw(), target(label), ScreenInput.Press)

        assertFalse(offer().targets.any { it.role == "field" })
        val stale = target("Open item in position 1")
        mounts.clear()
        assertEquals(false, actions.perform(caller, draw(), stale, ScreenInput.Press))
        assertNull(store.uiState.value.activeViewerUri)
        assertEquals(true, press(PHOTOS_TOOLS_LABEL))
        assertEquals("photos-tools", offer().layer)
        assertEquals(true, press("Search"))
        val search = target(PHOTOS_SEARCH_LABEL)
        drawField = false
        assertNull(actions.perform(caller, draw(), search, ScreenInput.Fill("Screenshot")))
        assertEquals("Screenshot", store.uiState.value.searchQuery)
        drawField = true
        assertEquals(true, actions.perform(caller, draw(), target(PHOTOS_SEARCH_LABEL), ScreenInput.Fill("IMG")))
        assertEquals(1L, store.uiState.value.visibleItems.single().id)
        assertEquals(true, press(CLEAR_SEARCH_LABEL))
        assertFalse(store.uiState.value.showSearchField)
        assertEquals(true, press("Videos"))
        assertEquals(PhotosTab.VIDEOS, store.uiState.value.selectedTab)
        assertEquals(true, press("Albums"))
        assertEquals(true, press("Open album in position 1"))
        assertEquals("camera", store.uiState.value.selectedAlbumId)
        assertEquals(true, press(PHOTOS_BACK_ALBUM_LABEL))
        assertEquals(true, press("Library"))
        drawDecoded = false
        assertNull(press("Open item in position 1"))
        assertFalse(offer().targets.any { it.label == PHOTOS_INFO_LABEL })
        assertEquals(true, press(PHOTOS_CLOSE_VIEWER_LABEL))
        drawDecoded = true
        assertEquals(true, press("Open item in position 1"))
        assertEquals(1L, store.uiState.value.activeViewerItem?.id)
        assertFalse(offer().targets.any {
            it.label in setOf("Ask Alpha about photo", PHOTOS_SHARE_LABEL, PHOTOS_DELETE_LABEL) ||
                it.label.contains("IMG") || it.label.contains("content://")
        })
        assertEquals(true, press(PHOTOS_INFO_LABEL))
        assertEquals("photos-info", offer().layer)
        assertEquals(true, press(PHOTOS_CLOSE_INFO_LABEL))
        assertEquals(true, press(PHOTOS_NEXT_LABEL))
        assertEquals(2L, store.uiState.value.activeViewerItem?.id)
        assertEquals("photos-video-viewer", offer().layer)
        assertTrue(offer().targets.any { it.label == "Close video" })
        assertFalse(offer().targets.any { it.label == "Close photo" || it.label == "Photo info" })
        assertEquals(true, press("Video info"))
        assertEquals("photos-video-info", offer().layer)
        assertEquals("Close video info", offer().targets.single().label)
        assertEquals(true, press("Close video info"))
        assertEquals(2L, store.uiState.value.activeViewerItem?.id)
        assertFalse(playing)
        assertEquals(true, press("Mute"))
        assertFalse(playing)
        assertTrue(muted)
        assertEquals(true, press("Play"))
        assertTrue(muted)
        completed = true
        assertEquals(false, press("Pause"))
        completed = false
        assertEquals(true, press("Play"))
        assertFalse(offer().targets.any { it.label == PHOTOS_POSITION_LABEL })
        assertEquals(true, press("Pause"))
        val slider = offer().targets.single { it.role == "field" }
        assertEquals(PHOTOS_POSITION_LABEL, slider.label)
        suspend fun seek(value: String) = actions.perform(caller, draw(), target(PHOTOS_POSITION_LABEL), ScreenInput.Fill(value))
        for (invalid in listOf("-1", "0.01", "1e2", "2s", "74.1", "99999999999")) {
            assertEquals(false, seek(invalid))
        }
        assertTrue(seeks.isEmpty())
        val stalePosition = target(PHOTOS_POSITION_LABEL)
        player.seek(800)
        assertEquals(false, actions.perform(caller, draw(), stalePosition, ScreenInput.Fill("2")))
        assertFalse(offer().targets.any { it.label == PHOTOS_POSITION_LABEL })
        measuredMs = 800
        player.completed()
        assertNull(seek("1.2"))
        assertEquals(1200, shownMs)
        assertEquals(800, measuredMs)
        measuredMs = 1200
        player.completed()
        onReadback = {
            measuredMs = 2100
            player.completed()
        }
        assertNull(seek("2"))
        assertEquals(2100, shownMs)
        onReadback = {
            measuredMs = 3020
            player.completed()
        }
        assertEquals(true, seek("3"))
        assertEquals(3020, shownMs)
        onReadback = {
            player.seek(4500)
            player.seek(4000)
            assertEquals(listOf(800, 1200, 2000, 3000, 4000), seeks)
            measuredMs = 4000
            player.completed()
            player.completed()
        }
        assertNull(seek("4"))
        assertEquals(listOf(800, 1200, 2000, 3000, 4000, 4000), seeks)
        onReadback = {
            measuredMs = 5000
            player.completed()
            drawPosition = false
        }
        assertNull(seek("5"))
        assertFalse(offer().targets.any { it.label == PHOTOS_POSITION_LABEL })
        drawPosition = true
        onReadback = {}
        val priorClip = target(PHOTOS_POSITION_LABEL)
        assertEquals(true, press(PHOTOS_PREVIOUS_LABEL))
        assertEquals(false, actions.perform(caller, draw(), priorClip, ScreenInput.Fill("0")))
        assertFalse(offer().targets.any { it.label == PHOTOS_POSITION_LABEL })
        assertEquals(1L, store.uiState.value.activeViewerItem?.id)
        val close = target(PHOTOS_CLOSE_VIEWER_LABEL)
        drawViewer = false
        assertEquals(false, actions.perform(caller, draw(), close, ScreenInput.Press))
        assertNull(actions.offer(caller, draw()))
        drawViewer = true
        assertEquals(true, press(PHOTOS_CLOSE_VIEWER_LABEL))
        assertNull(store.uiState.value.activeViewerUri)
        store.replaceItems((1L..61L).map { id ->
            sampleItems.first().copy(id = id, uriString = "content://media/external/images/media/$id", bucketId = "day-$id", dateTakenMs = 100L - id)
        })
        position = 61
        assertEquals(true, press("Open item in position 61"))
        assertEquals(61L, store.uiState.value.activeViewerItem?.id)
        assertEquals(true, press(PHOTOS_CLOSE_VIEWER_LABEL))
        assertEquals(true, press("Albums"))
        assertEquals(true, press("Open album in position 61"))
        assertEquals("day-61", store.uiState.value.selectedAlbumId)
        assertEquals(true, press(PHOTOS_BACK_ALBUM_LABEL))
        assertEquals(true, press("Library"))
        store.setPickMode(true)
        assertNull(actions.offer(caller, draw()))
        store.setPickMode(false)
        store.setPermissionState(PhotosPermissionState.DENIED)
        assertNull(actions.offer(caller, draw()))
    }

    // spec/app/photos/index.md, "Story: Browse the library"; spec/app/photos/index.md, "Story: Give Photos access"
    @Test
    fun agentNavigationNeverClaimsAnUnverifiedLibraryCountOrSearchResult() {
        val store = PhotosStore()
        fun open(path: String, result: String? = null) {
            var replied = false
            var response: String? = null
            var error: String? = null
            val target = VerifiedAgentOpen("alpha://photos/$path", "claim", 1, "nonce", null) { _, _, json, failure ->
                replied = true
                response = json
                error = failure
            }
            assertEquals(result != null, PhotosAgentOpenHandler.apply(store, target))
            assertTrue(replied)
            assertEquals(result, response)
            assertEquals(if (result == null) AlphaAgentOpenContract.FAIL_NOT_READY else null, error)
        }

        val library = """{"view":"photos","tab":"all"}"""
        open("library", library)
        open("newest")
        store.setPermissionState(PhotosPermissionState.PARTIAL)
        store.replaceItems(sampleItems)
        open("all", library)
        open("item/1", library)
        assertEquals(1L, store.uiState.value.activeViewerItem?.id)
        store.beginLibraryRead()
        open("album/Camera")
        open("library", library)
        store.setPermissionState(PhotosPermissionState.FULL, readFailed = true)
        open("videos?q=trip")
        assertEquals(PhotosTab.ALL, store.uiState.value.selectedTab)
        assertEquals("", store.uiState.value.searchQuery)
        open("all", library)
        store.beginLibraryRead()
        store.replaceItems(emptyList())
        open("library", library)
        store.setPermissionState(PhotosPermissionState.LOCKED)
        open("videos")
        assertEquals(PhotosTab.ALL, store.uiState.value.selectedTab)
    }

    // spec/app/photos/index.md, "Story: Browse the library"
    @Test
    fun agentOpenNewestOpensLatestMatchingMediaKind() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)

        val newestVideo = VerifiedAgentOpen(
            uri = "alpha://photos/newest?kind=video",
            claimId = "p-new-vid",
            ticket = 1,
            nonce = "n-p-vid",
            payload = null,
        )
        assertTrue(PhotosAgentOpenHandler.apply(store, newestVideo))
        assertEquals(MediaKind.VIDEO, store.uiState.value.activeViewerItem?.kind)

        val newestImage = VerifiedAgentOpen(
            uri = "alpha://photos/newest?kind=image",
            claimId = "p-new-img",
            ticket = 2,
            nonce = "n-p-img",
            payload = null,
        )
        assertTrue(PhotosAgentOpenHandler.apply(store, newestImage))
        assertEquals(MediaKind.IMAGE, store.uiState.value.activeViewerItem?.kind)

        val emptyStore = PhotosStore()
        emptyStore.setPermissionState(PhotosPermissionState.FULL)
        emptyStore.replaceItems(emptyList())
        var notFoundErr: String? = null
        val missingNewest = VerifiedAgentOpen(
            uri = "alpha://photos/newest",
            claimId = "p-new-empty",
            ticket = 3,
            nonce = "n-p-empty",
            payload = null,
            replySink = { _, _, _, err -> notFoundErr = err },
        )
        assertFalse(PhotosAgentOpenHandler.apply(emptyStore, missingNewest))
        assertEquals("NotFound", notFoundErr)
    }

    // spec/app/photos/index.md, "Story: Browse the library"
    @Test
    fun agentFilterClearsStaleSearchAndNeverReturnsCountInReceipt() {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)

        var response: String? = null
        val filterQuery = VerifiedAgentOpen(
            uri = "alpha://photos/all?q=Screenshot",
            claimId = "p-filter-q",
            ticket = 1,
            nonce = "n-fq",
            payload = null,
            replySink = { _, _, json, _ -> response = json },
        )
        assertTrue(PhotosAgentOpenHandler.apply(store, filterQuery))
        assertEquals("""{"view":"photos","tab":"all","count":1}""", response)
        assertTrue(store.uiState.value.searchExpanded)
        assertEquals("Screenshot", store.uiState.value.searchQuery)
        assertEquals(listOf(3L), store.uiState.value.visibleItems.map { it.id })

        store.setToolsOpen(true)
        val filterVideos = VerifiedAgentOpen(
            uri = "alpha://photos/videos",
            claimId = "p-filter-vid",
            ticket = 2,
            nonce = "n-fv",
            payload = null,
            replySink = { _, _, json, _ -> response = json },
        )
        assertTrue(PhotosAgentOpenHandler.apply(store, filterVideos))
        assertEquals("""{"view":"photos","tab":"videos","count":1}""", response)
        assertEquals(PhotosTab.VIDEOS, store.uiState.value.selectedTab)
        assertEquals("", store.uiState.value.searchQuery)
        assertFalse(store.uiState.value.searchExpanded)
        assertFalse(store.uiState.value.toolsOpen)
        assertEquals(listOf(2L), store.uiState.value.visibleItems.map { it.id })

        val clearAll = VerifiedAgentOpen(
            uri = "alpha://photos/all",
            claimId = "p-filter-all",
            ticket = 3,
            nonce = "n-fa",
            payload = null,
            replySink = { _, _, json, _ -> response = json },
        )
        assertTrue(PhotosAgentOpenHandler.apply(store, clearAll))
        assertEquals("""{"view":"photos","tab":"all","count":3}""", response)
        assertEquals(PhotosTab.ALL, store.uiState.value.selectedTab)
        assertEquals(3, store.uiState.value.visibleItems.size)

        for ((route, album) in listOf("albums" to null, "album/Camera" to "camera")) {
            store.setSearchExpanded(true)
            store.updateSearch("Screenshot")
            val open = VerifiedAgentOpen(
                uri = "alpha://photos/$route",
                claimId = "p-$route",
                ticket = 4,
                nonce = "n-$route",
                payload = null,
                replySink = { _, _, json, _ -> response = json },
            )
            assertTrue(PhotosAgentOpenHandler.apply(store, open))
            assertEquals("""{"view":"photos","tab":"albums","count":${store.uiState.value.visibleItems.size}}""", response)
            assertEquals(album, store.uiState.value.selectedAlbumId)
            assertEquals("", store.uiState.value.searchQuery)
            assertEquals(2, store.uiState.value.albums.size)
        }
    }
}
