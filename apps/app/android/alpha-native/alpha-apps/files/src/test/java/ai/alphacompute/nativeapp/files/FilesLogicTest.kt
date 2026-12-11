package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesLogicTest {
    @Test
    fun selectedMediaIsScopedAndReplacingTheSelectionRetiresOldContent() = runTest {
        var cleared = false
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true)) { cleared = true }
        store.replaceEntries(sampleEntries)
        store.openInfo(sampleEntries.first())
        val media = setOf(FilesSection.IMAGES, FilesSection.VIDEOS)
        assertTrue(store.setPermissions(false, media, reselected = true))
        val gate = store.uiState.value
        assertTrue(gate.needsPermissionGate)
        assertNull(gate.selectedInfoEntry)
        assertTrue(gate.entries.isEmpty())
        assertTrue(cleared)
        assertTrue(FilesContextBuilder.fromState(gate).sensitive)
        val actions = ScreenActions<String, FilesUiState> { state ->
            store.filesScreenSurface(
                state = state, onOpenSafPicker = { true }, onOpenExternal = { true },
                onShare = { true }, onPreview = { true }, onPdfPageStep = { true },
                onSelectSection = { store.selectSection(it); true }, onNavigateUp = { false },
            )
        }
        val offer = requireNotNull(actions.offer("caller", gate))
        assertEquals(listOf("Images", "Videos", FILES_OPEN_SAF_LABEL), offer.targets.map { it.label })
        assertEquals(true, actions.perform("caller", gate, offer.targets.first().id, ScreenInput.Press))
        assertFalse(store.uiState.value.needsPermissionGate)
        store.replaceEntries(sampleEntries)
        assertTrue(store.setPermissions(false, media, reselected = true))
        assertTrue(store.uiState.value.entries.isEmpty())
        store.selectSection(FilesSection.AUDIO)
        assertTrue(store.uiState.value.needsPermissionGate)
        store.selectSection(FilesSection.IMAGES)
        assertTrue(store.setPermissions(false, emptySet(), reselected = false))
        assertTrue(store.uiState.value.needsPermissionGate)
    }

    @Test
    fun dismissReplaceAndDeleteRetireDelayedPreviewResults() = runTest {
        val store = FilesStore()
        val file = sampleEntries[1]
        val page = QuickPreviewState.Pdf(file, 1, 3)
        suspend fun slowly(): QuickPreviewState = withContext(NonCancellable) {
            delay(10)
            page
        }
        store.loadPreview(this, file) { slowly() }
        yield()
        store.closePreview()
        delay(20)
        assertNull(store.uiState.value.previewState)
        store.loadPreview(this, file) { slowly() }
        yield()
        store.loadPreview(this, file) { page.copy(pageIndex = 2) }
        delay(20)
        assertEquals(page.copy(pageIndex = 2), store.uiState.value.previewState)
        store.loadPreview(this, file) { slowly() }
        yield()
        store.removeEntry(file.id)
        delay(20)
        assertNull(store.uiState.value.previewState)
    }

    @Test
    fun pdfPreviewBoundsBothEdgesEvenForExtremeAspectRatios() {
        assertEquals(1440 to 720, pdfPreviewSize(10000, 5000, 1440))
        assertEquals(1 to 2880, pdfPreviewSize(1, Int.MAX_VALUE, 1440))
        assertEquals(900 to 1200, pdfPreviewSize(300, 400, 1440))
    }

    private val sampleEntries = listOf(
        FileEntry(
            id = "dir:docs",
            name = "Projects",
            path = "/storage/emulated/0/Documents/Projects",
            uriString = null,
            isDirectory = true,
            sizeBytes = 0L,
            lastModifiedMs = 1_796_600_000_000L,
            mimeType = "inode/directory",
            childCount = 4,
        ),
        FileEntry(
            id = "file:spec",
            name = "architecture.pdf",
            path = "/storage/emulated/0/Documents/architecture.pdf",
            uriString = null,
            isDirectory = false,
            sizeBytes = 1_500_000L,
            lastModifiedMs = 1_796_640_000_000L,
            mimeType = "application/pdf",
        ),
        FileEntry(
            id = "file:notes",
            name = "readme.md",
            path = "/storage/emulated/0/Documents/readme.md",
            uriString = null,
            isDirectory = false,
            sizeBytes = 4_200L,
            lastModifiedMs = 1_796_620_000_000L,
            mimeType = "text/plain",
        ),
        FileEntry(
            id = "file:photo",
            name = "diagram.png",
            path = "/storage/emulated/0/Documents/diagram.png",
            uriString = null,
            isDirectory = false,
            sizeBytes = 640_000L,
            lastModifiedMs = 1_796_630_000_000L,
            mimeType = "image/png",
        ),
    )

    @Test
    fun sortKeepsDirectoriesFirstAndReversesOnRepeatSelection() {
        val store = FilesStore()
        store.replaceEntries(sampleEntries)

        assertEquals("Projects", store.uiState.value.visibleEntries.first().name)
        assertEquals("architecture.pdf", store.uiState.value.visibleEntries[1].name)

        store.selectSort(FileSortField.NAME)
        assertEquals(SortDirection.ASC, store.uiState.value.sortDirection)
        assertEquals("Projects", store.uiState.value.visibleEntries.first().name)
        assertEquals("architecture.pdf", store.uiState.value.visibleEntries[1].name)
        assertEquals("diagram.png", store.uiState.value.visibleEntries[2].name)
        assertEquals("readme.md", store.uiState.value.visibleEntries[3].name)

        store.selectSort(FileSortField.NAME)
        assertEquals(SortDirection.DESC, store.uiState.value.sortDirection)
        assertEquals("Projects", store.uiState.value.visibleEntries.first().name)
        assertEquals("readme.md", store.uiState.value.visibleEntries[1].name)

        store.selectSort(FileSortField.SIZE)
        assertEquals("architecture.pdf", store.uiState.value.visibleEntries[1].name)
    }

    @Test
    fun breadcrumbsAndParentNavigationHandleNestedDirectories() {
        val store = FilesStore()
        store.setRootPath("/storage/emulated/0")
        store.navigateToDirectory("/storage/emulated/0/Documents/Alpha/Specs")

        assertTrue(store.uiState.value.canNavigateUp)
        val crumbs = store.uiState.value.breadcrumbs
        assertEquals(4, crumbs.size)
        assertEquals("Internal storage", crumbs[0].label)
        assertEquals("Documents", crumbs[1].label)
        assertEquals("Alpha", crumbs[2].label)
        assertEquals("Specs", crumbs[3].label)

        assertTrue(store.navigateUp())
        assertEquals("/storage/emulated/0/Documents/Alpha", store.uiState.value.currentDirectoryPath)
        assertTrue(store.navigateUp())
        assertEquals("/storage/emulated/0/Documents", store.uiState.value.currentDirectoryPath)
        assertTrue(store.navigateUp())
        assertEquals("/storage/emulated/0", store.uiState.value.currentDirectoryPath)
        assertFalse(store.uiState.value.canNavigateUp)
        assertFalse(store.navigateUp())
    }

    @Test
    fun fileClassificationMimeInferenceAndValidationAreStrict() {
        assertEquals(FileKind.PDF, FilesOrganizer.classifyKind("report.PDF", "application/octet-stream", false))
        assertEquals(FileKind.TEXT, FilesOrganizer.classifyKind("App.kt", "application/octet-stream", false))
        assertEquals(FileKind.IMAGE, FilesOrganizer.classifyKind("shot.webp", "application/octet-stream", false))
        assertEquals(FileKind.ARCHIVE, FilesOrganizer.classifyKind("backup.tar.gz", "application/octet-stream", false))
        assertEquals("application/pdf", FilesOrganizer.inferMimeType("contract.pdf"))
        assertEquals("text/plain", FilesOrganizer.inferMimeType("notes.md"))

        assertTrue(FilesOrganizer.supportsBuiltInPreview(sampleEntries[1]))
        assertTrue(FilesOrganizer.supportsBuiltInPreview(sampleEntries[2]))
        assertTrue(FilesOrganizer.supportsBuiltInPreview(sampleEntries[3]))
        assertFalse(FilesOrganizer.supportsBuiltInPreview(sampleEntries[0]))

        assertNull(FilesOrganizer.validateFileName("Q4_Budget_2026.pdf"))
        assertNotNull(FilesOrganizer.validateFileName(""))
        assertNotNull(FilesOrganizer.validateFileName(".."))
        assertNotNull(FilesOrganizer.validateFileName("foo/bar.txt"))
        assertNotNull(FilesOrganizer.validateFileName("bad\u0000name.txt"))
    }

    @Test
    fun intentParserAndRenameDeleteStateTransitionsWork() {
        val pdfView = FilesIntentParser.parse(
            FilesIntentParser.ACTION_VIEW,
            "content://provider/doc/9",
            "application/pdf",
        ) as? ParsedFilesIntent.ViewDocument
        assertNotNull(pdfView)
        assertEquals("application/pdf", pdfView!!.mimeType)

        val openDoc = FilesIntentParser.parse(FilesIntentParser.ACTION_OPEN_DOCUMENT, null, "*/*")
        assertTrue(openDoc is ParsedFilesIntent.OpenDocumentPicker)

        val store = FilesStore()
        store.replaceEntries(sampleEntries)
        val renamed = sampleEntries[2].copy(id = "file:guide", name = "guide.md")
        store.applyRenamedEntry("file:notes", renamed)
        assertTrue(store.uiState.value.entries.any { it.name == "guide.md" })
        assertFalse(store.uiState.value.entries.any { it.name == "readme.md" })
        assertNull(store.uiState.value.statusMessage)

        store.removeEntry("file:guide")
        assertFalse(store.uiState.value.entries.any { it.id == "file:guide" })
        assertNull(store.uiState.value.statusMessage)
    }

    @Test
    fun agentOpenAndContextSnapshotReflectActiveFilesState() {
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
        store.replaceEntries(sampleEntries)

        var switchedResult = false
        val verified = VerifiedAgentOpen(
            uri = "alpha://files/documents?search=pdf&sort=size",
            claimId = "f1",
            ticket = 1,
            nonce = "n1",
            payload = null,
            replySink = { _, switched, _, _ -> switchedResult = switched },
        )
        assertTrue(FilesAgentOpenHandler.apply(store, verified))
        assertTrue(switchedResult)
        assertEquals(FilesSection.DOCUMENTS, store.uiState.value.section)
        assertEquals("pdf", store.uiState.value.searchQuery)
        assertEquals(FileSortField.SIZE, store.uiState.value.sortField)

        val ctx = FilesContextBuilder.fromState(store.uiState.value)
        assertEquals("files", ctx.view)
        assertEquals("documents", ctx.screen)
        assertEquals("1", ctx.metadata["itemCount"])

        var refusedErr: String? = null
        val rejected = VerifiedAgentOpen(
            uri = "alpha://camera/photo",
            claimId = "f2",
            ticket = 2,
            nonce = "n2",
            payload = null,
            replySink = { _, _, _, err -> refusedErr = err },
        )
        assertFalse(FilesAgentOpenHandler.apply(store, rejected))
        assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, refusedErr)
    }

    @Test
    fun screenActionsControlSearchSectionsPreviewAndPdfPaging() = runTest {
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
        store.replaceEntries(sampleEntries)
        var pagedDelta = 0

        val actions = ScreenActions<String, FilesUiState> { state ->
            store.filesScreenSurface(
                state = state,
                onOpenSafPicker = { true },
                onOpenExternal = { true },
                onShare = { true },
                onPreview = { true },
                onPdfPageStep = { delta ->
                    pagedDelta = delta
                    true
                },
                onSelectSection = { section ->
                    store.selectSection(section)
                    true
                },
                onNavigateUp = { store.navigateUp() },
            )
        }

        val listOffer = actions.offer("caller", store.uiState.value)!!
        val searchField = listOffer.targets.first { it.label == FILES_SEARCH_LABEL }
        assertEquals(
            true,
            actions.perform("caller", store.uiState.value, searchField.id, ScreenInput.Fill("readme")),
        )
        assertEquals("readme", store.uiState.value.searchQuery)
        assertEquals(1, store.uiState.value.visibleEntries.size)

        store.setPreviewState(
            QuickPreviewState.Pdf(
                entry = sampleEntries[1],
                pageIndex = 0,
                pageCount = 5,
            ),
        )
        val previewOffer = actions.offer("caller", store.uiState.value)!!
        val nextBtn = previewOffer.targets.first { it.label == FILES_NEXT_PAGE_LABEL }
        assertEquals(true, actions.perform("caller", store.uiState.value, nextBtn.id, ScreenInput.Press))
        assertEquals(1, pagedDelta)

        val closeOffer = actions.offer("caller", store.uiState.value)!!
        val closeBtn = closeOffer.targets.first { it.label == FILES_CLOSE_PREVIEW_LABEL }
        assertEquals(true, actions.perform("caller", store.uiState.value, closeBtn.id, ScreenInput.Press))
        assertNull(store.uiState.value.previewState)
    }

    @Test
    fun storageSummaryAndSizeFormattingComputeAccurately() {
        val summary = StorageSummary(totalBytes = 100_000_000_000L, availableBytes = 25_000_000_000L)
        assertEquals(75_000_000_000L, summary.usedBytes)
        assertEquals(0.75f, summary.usedFraction, 0.001f)
        assertEquals("512 B", FilesOrganizer.formatSize(512L))
        assertEquals("2.0 KB", FilesOrganizer.formatSize(2_048L))
        assertEquals("1.5 MB", FilesOrganizer.formatSize(1_572_864L))
    }

    @Test
    fun scanDocumentActionAndAgentOpenRouteInvokeScanner() = runTest {
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
        var scanLaunchedCount = 0

        val verified = VerifiedAgentOpen(
            uri = "alpha://files/scan",
            claimId = "scan-doc",
            ticket = 1,
            nonce = "n1",
            payload = null,
        )
        assertTrue(
            FilesAgentOpenHandler.apply(
                store = store,
                verified = verified,
                onLaunchDocumentScan = {
                    scanLaunchedCount++
                    true
                },
            ),
        )
        assertEquals(1, scanLaunchedCount)
        assertEquals("ai.alphacompute.action.SCAN_DOCUMENT", FilesScanContract.ACTION_SCAN_DOCUMENT)
        assertEquals("ai.alphacompute.native.camera", FilesScanContract.NATIVE_CAMERA_PACKAGE)

        val actions = ScreenActions<String, FilesUiState> { state ->
            store.filesScreenSurface(
                state = state,
                onScanDocument = {
                    scanLaunchedCount++
                    true
                },
                onOpenSafPicker = { true },
                onOpenExternal = { true },
                onShare = { true },
                onPreview = { true },
                onPdfPageStep = { true },
                onSelectSection = { true },
                onNavigateUp = { false },
            )
        }
        val offer = actions.offer("caller", store.uiState.value)!!
        val scanBtn = offer.targets.first { it.label == FILES_SCAN_DOCUMENT_LABEL }
        assertEquals(true, actions.perform("caller", store.uiState.value, scanBtn.id, ScreenInput.Press))
        assertEquals(2, scanLaunchedCount)
    }

    @Test
    fun trashSectionWireAliasesAndAgentOpenRoutePublishTrashContext() {
        assertEquals(FilesSection.TRASH, FilesSection.fromWire("trash"))
        assertEquals(FilesSection.TRASH, FilesSection.fromWire("files-trash"))
        assertEquals(FilesSection.TRASH, FilesSection.fromWire("FILES_TRASH"))

        val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
        var replyResult: String? = null
        val trashOpen = VerifiedAgentOpen(
            uri = "alpha://files/trash",
            claimId = "trash-1",
            ticket = 1,
            nonce = "n-trash-1",
            payload = null,
            replySink = { _, _, result, _ -> replyResult = result },
        )
        assertTrue(FilesAgentOpenHandler.apply(store, trashOpen))
        assertEquals(FilesSection.TRASH, store.uiState.value.section)
        assertTrue(replyResult.orEmpty().contains(""""section":"trash""""))

        val ctx = FilesContextBuilder.fromState(store.uiState.value)
        assertEquals("files", ctx.view)
        assertEquals("/files/trash", ctx.route)
        assertEquals("trash", ctx.screen)

        store.selectSection(FilesSection.DOWNLOADS)
        val aliasOpen = VerifiedAgentOpen(
            uri = "alpha://files/files-trash",
            claimId = "trash-2",
            ticket = 2,
            nonce = "n-trash-2",
            payload = null,
        )
        assertTrue(FilesAgentOpenHandler.apply(store, aliasOpen))
        assertEquals(FilesSection.TRASH, store.uiState.value.section)
    }

    @Test
    fun homeNavigationLayoutSortExplicitAndFreeSpaceFormattingWork() {
        val store = FilesStore()
        assertTrue(store.uiState.value.isHomeScreen)
        assertEquals(FilesLayoutMode.LIST, store.uiState.value.layoutMode)

        store.applyHomeOverview(
            FilesHomeOverview(
                categoryCounts = mapOf(FilesSection.DOCUMENTS to 3, FilesSection.DOWNLOADS to 2),
                trashCount = 1,
                recentFiles = sampleEntries.drop(1),
            ),
        )
        assertEquals(3, store.uiState.value.categoryCounts[FilesSection.DOCUMENTS])
        assertEquals(1, store.uiState.value.trashCount)
        assertEquals(3, store.uiState.value.recentFiles.size)

        store.selectSection(FilesSection.DOCUMENTS)
        assertFalse(store.uiState.value.isHomeScreen)

        store.toggleLayoutMode()
        assertEquals(FilesLayoutMode.GRID, store.uiState.value.layoutMode)
        store.toggleLayoutMode()
        assertEquals(FilesLayoutMode.LIST, store.uiState.value.layoutMode)

        store.setSort(FileSortField.SIZE, SortDirection.ASC)
        assertEquals(FileSortField.SIZE, store.uiState.value.sortField)
        assertEquals(SortDirection.ASC, store.uiState.value.sortDirection)

        store.returnToHome()
        assertTrue(store.uiState.value.isHomeScreen)

        store.openNewFolderFromHome()
        assertFalse(store.uiState.value.isHomeScreen)
        assertEquals(FilesSection.BROWSE, store.uiState.value.section)
        assertTrue(store.uiState.value.isNewFolderDialogOpen)

        val summary = StorageSummary(totalBytes = 64_000_000_000L, availableBytes = 48_000_000_000L)
        assertTrue(FilesOrganizer.formatFreeSpace(summary).contains("free of"))
    }

    @Test
    fun filesContextPublishesVisibleItemNamesAndAgentRoutesSupportOpenAndMkdir() {
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
        store.setRootPath("/storage/emulated/0")
        store.selectSection(FilesSection.DOCUMENTS)
        store.replaceEntries(sampleEntries)

        val ctx = FilesContextBuilder.fromState(store.uiState.value)
        assertTrue(ctx.summary.contains("readme.md"))
        assertTrue(ctx.metadata["visibleItems"].orEmpty().contains("readme.md"))

        var openedEntry: FileEntry? = null
        val openVerified = VerifiedAgentOpen(
            uri = "alpha://files/open?path=readme.md",
            claimId = "f-open-1",
            ticket = 1,
            nonce = "n-f-open-1",
            payload = null,
        )
        assertTrue(
            FilesAgentOpenHandler.apply(
                store = store,
                verified = openVerified,
                onOpenEntry = {
                    openedEntry = it
                    true
                },
            ),
        )
        assertEquals("readme.md", openedEntry?.name)

        var createdFolder: String? = null
        val mkdirVerified = VerifiedAgentOpen(
            uri = "alpha://files/mkdir?name=Receipts&parent=Documents",
            claimId = "f-mkdir-1",
            ticket = 2,
            nonce = "n-f-mkdir-1",
            payload = null,
        )
        assertTrue(
            FilesAgentOpenHandler.apply(
                store = store,
                verified = mkdirVerified,
                onCreateFolder = {
                    createdFolder = it
                    true
                },
            ),
        )
        assertEquals("Receipts", createdFolder)
        assertEquals("/storage/emulated/0/Documents", store.uiState.value.currentDirectoryPath)

        var refusedErr: String? = null
        val badMkdir = VerifiedAgentOpen(
            uri = "alpha://files/mkdir?name=../escape",
            claimId = "f-mkdir-bad",
            ticket = 3,
            nonce = "n-f-mkdir-bad",
            payload = null,
            replySink = { _, _, _, err -> refusedErr = err },
        )
        assertFalse(FilesAgentOpenHandler.apply(store, badMkdir))
        assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, refusedErr)
    }

    @Test
    fun filesSectionAliasesAndApplyMkdirReportRealFailuresCleanly() = runTest {
        assertEquals(FilesSection.RECENTS, FilesSection.fromWire("recent"))
        assertEquals(FilesSection.DOWNLOADS, FilesSection.fromWire("download"))
        assertEquals(FilesSection.DOCUMENTS, FilesSection.fromWire("document"))
        assertEquals(FilesSection.DOCUMENTS, FilesSection.fromWire("pdf"))
        assertEquals(FilesSection.IMAGES, FilesSection.fromWire("image"))
        assertEquals(FilesSection.VIDEOS, FilesSection.fromWire("video"))
        assertEquals(FilesSection.BROWSE, FilesSection.fromWire("all-files"))

        val store = FilesStore()
        store.setRootPath("/storage/emulated/0")
        store.replaceEntries(sampleEntries)
        assertTrue(store.uiState.value.isHomeScreen)

        val recentFilter = VerifiedAgentOpen(
            uri = "alpha://files/recent?q=readme",
            claimId = "f-recent-1",
            ticket = 1,
            nonce = "n-recent-1",
            payload = null,
        )
        assertTrue(FilesAgentOpenHandler.apply(store, recentFilter))
        assertFalse(store.uiState.value.isHomeScreen)
        assertEquals(FilesSection.RECENTS, store.uiState.value.section)
        assertEquals("readme", store.uiState.value.searchQuery)
        assertEquals(1, store.uiState.value.visibleEntries.size)

        val kindFilter = VerifiedAgentOpen(
            uri = "alpha://files/?kind=pdf",
            claimId = "f-kind-1",
            ticket = 2,
            nonce = "n-kind-1",
            payload = null,
        )
        assertTrue(FilesAgentOpenHandler.apply(store, kindFilter))
        assertEquals(FilesSection.DOCUMENTS, store.uiState.value.section)

        var mkdirErr: String? = null
        val failingMkdir = VerifiedAgentOpen(
            uri = "alpha://files/mkdir?name=Reports&parent=Documents",
            claimId = "f-mkdir-fail",
            ticket = 3,
            nonce = "n-mkdir-fail",
            payload = null,
            replySink = { _, _, _, err -> mkdirErr = err },
        )
        assertFalse(
            FilesAgentOpenHandler.applyMkdir(store, failingMkdir) { _, _ -> false },
        )
        assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, mkdirErr)

        var okParent: String? = null
        var okName: String? = null
        val succeedingMkdir = VerifiedAgentOpen(
            uri = "alpha://files/mkdir?name=Reports&parent=Documents",
            claimId = "f-mkdir-ok",
            ticket = 4,
            nonce = "n-mkdir-ok",
            payload = null,
        )
        assertTrue(
            FilesAgentOpenHandler.applyMkdir(store, succeedingMkdir) { parent, name ->
                okParent = parent
                okName = name
                true
            },
        )
        assertEquals("/storage/emulated/0/Documents", okParent)
        assertEquals("Reports", okName)

        var escapeErr: String? = null
        val escapedParentMkdir = VerifiedAgentOpen(
            uri = "alpha://files/mkdir?name=Reports&parent=/etc",
            claimId = "f-mkdir-escape",
            ticket = 5,
            nonce = "n-mkdir-escape",
            payload = null,
            replySink = { _, _, _, err -> escapeErr = err },
        )
        assertFalse(FilesAgentOpenHandler.applyMkdir(store, escapedParentMkdir) { _, _ -> true })
        assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, escapeErr)
    }
}
