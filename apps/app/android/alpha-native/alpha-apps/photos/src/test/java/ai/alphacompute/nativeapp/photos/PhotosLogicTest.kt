package ai.alphacompute.nativeapp.photos

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotosLogicTest {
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
        store.replaceItems(listOf(original.copy()))
        assertEquals(original, store.uiState.value.activeViewerItem)
        store.replaceItems(listOf(changed))
        store.setLoadedExif(request, original.uriString, PhotoExifMetadata(cameraMake = "old"))
        assertNull(store.uiState.value.activeViewerItem)
        assertFalse(store.uiState.value.isInfoSheetOpen)
        assertNull(store.uiState.value.activeExif)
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

        val exif = PhotoExifMetadata(cameraMake = "Alpha", cameraModel = "Alpha Phone 1")
        assertEquals("Alpha Phone 1", exif.cameraSummary)

        val prompt = PhotosOrganizer.buildAskAlphaPrompt(sampleItems[0])
        assertTrue(prompt.contains("IMG_20261207_100000.jpg"))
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
        assertEquals("content://media/external/images/media/1", ctx.focusedEntityId)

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

    @Test
    fun screenActionsSupportGallerySearchTabsAndAskAlphaInViewer() = runTest {
        val store = PhotosStore()
        store.setPermissionState(PhotosPermissionState.FULL)
        store.replaceItems(sampleItems)
        var askedAlphaItem: PhotoItem? = null

        val actions = ScreenActions<String, PhotosUiState> { state ->
            store.photosScreenSurface(
                state = state,
                onShare = { true },
                onAskAlpha = { item ->
                    askedAlphaItem = item
                    true
                },
                onRequestDelete = { true },
                onOpenCamera = { true },
                onRequestPermission = { true },
            )
        }

        val galleryOffer = actions.offer("caller", store.uiState.value)!!
        val searchField = galleryOffer.targets.first { it.label == PHOTOS_SEARCH_LABEL }
        assertEquals(
            true,
            actions.perform("caller", store.uiState.value, searchField.id, ScreenInput.Fill("Screenshot")),
        )
        assertEquals("Screenshot", store.uiState.value.searchQuery)

        store.updateSearch("")
        store.openViewer(sampleItems[0].uriString)
        val viewerOffer = actions.offer("caller", store.uiState.value)!!
        val askAlphaBtn = viewerOffer.targets.first { it.label == PHOTOS_ASK_ALPHA_LABEL }
        assertEquals(true, actions.perform("caller", store.uiState.value, askAlphaBtn.id, ScreenInput.Press))
        assertEquals(1L, askedAlphaItem?.id)

        val closeOffer = actions.offer("caller", store.uiState.value)!!
        val closeBtn = closeOffer.targets.first { it.label == PHOTOS_CLOSE_VIEWER_LABEL }
        assertEquals(true, actions.perform("caller", store.uiState.value, closeBtn.id, ScreenInput.Press))
        assertNull(store.uiState.value.activeViewerUri)
    }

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
}
