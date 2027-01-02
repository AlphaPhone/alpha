package ai.alphacompute.nativeapp.files

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenRouter
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilesLogicTest {
    @Test
    fun recreationCarriesThePlaceAndFilterButRereadsRowsAndRetiresOldControls() {
        val old = FilesUiState(
            hasAllFilesAccess = true, section = FilesSection.BROWSE, isHomeScreen = false,
            currentDirectoryPath = "/storage/emulated/0/Projects", entries = sampleEntries,
            searchQuery = "Orchid", filterOpen = true, recentFiles = sampleEntries,
            selectedInfoEntry = sampleEntries.first(), deleteTarget = sampleEntries.first(),
            menu = FilesMenu.LIBRARY, statusMessage = "Private",
        )
        val place = requireNotNull(old.browsingPlace())
        assertEquals(old.currentDirectoryPath, place.currentDirectoryPath)
        assertEquals(old.section, place.section)
        assertEquals("Orchid", place.searchQuery)
        assertTrue(place.showsFilter && place.isLoading)
        assertTrue(place.entries.isEmpty() && place.recentFiles.isEmpty())
        assertNull(place.selectedInfoEntry)
        assertNull(place.deleteTarget)
        assertNull(place.statusMessage)
        assertNull(place.menu)
        val store = FilesStore(place)
        assertFalse(store.setPermissions(true, emptySet(), reselected = false))
        assertEquals("Orchid", store.uiState.value.searchQuery)
        assertTrue(store.setPermissions(false, emptySet(), reselected = false))
        assertNull(store.uiState.value.browsingPlace())
        assertEquals("", store.uiState.value.searchQuery)
        assertNull(store.finishListing(place, Result.success(sampleEntries)))
        assertTrue(store.uiState.value.entries.isEmpty())
        assertNull(old.copy(isOpenDocumentMode = true).browsingPlace())
    }

    @Test
    fun recreationGivesTheFolderNameAFreshVisitAndDropsItIfAccessChanges() {
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
        store.openNewFolderFromHome()
        store.updateDraftName("Orchid")
        val old = store.uiState.value
        val place = requireNotNull(old.browsingPlace())
        assertEquals("Orchid", place.newFolderDraft?.name)
        assertTrue(place.newFolderDraft?.group !== old.newFolderDraft?.group)
        val next = FilesStore(place)
        assertTrue(next.setPermissions(false, setOf(FilesSection.IMAGES), reselected = true))
        assertNull(next.uiState.value.newFolderDraft)
    }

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
        val actions = ScreenActions<Any, FilesScreenFrame> { frame ->
            store.filesScreenSurface(frame, store.screenHandlers()) { null }
        }
        val visible = setOf("Images", "Videos", FILES_OPEN_SAF_LABEL)
        assertNull(actions.offer(Any(), FilesScreenFrame(gate, visible)))
        store.selectSection(FilesSection.IMAGES)
        val selected = store.uiState.value
        assertTrue(FilesContextBuilder.fromState(selected).sensitive)
        assertNull(actions.offer(Any(), FilesScreenFrame(selected, visible)))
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

    // spec/app/files/preview.md, "Story: Look at a file"
    @Test
    fun incomingDocumentRetiresThePickerEvenWhenCancelledOrOpenedAsInformation() = runTest {
        val source = sampleEntries[1].copy(canWrite = true)
        val doc = source.copy(id = "external", name = "document.bin", path = null, mimeType = "application/octet-stream")
        for (cancel in listOf(true, false)) {
            val visible = FilesUiState(
                section = FilesSection.BROWSE, currentDirectoryPath = "/storage/emulated/0/Documents",
                isHomeScreen = false, hasAllFilesAccess = true, entries = listOf(source), selection = setOf(source),
            )
            val store = FilesStore(visible)
            assertTrue(store.startSelectionOperation(store.uiState.value, FilesSelectionOperation.MOVE))
            val picker = store.uiState.value
            assertTrue(picker.retainSelectionOnResume)
            store.resolveDocument(this, resolve = { delay(10); doc }, show = store::openInfo)
            assertTrue(store.uiState.value.resolvingDocument)
            assertNull(store.uiState.value.selection)
            assertNull(store.uiState.value.selectionOperation)
            assertFalse(store.toggleSelection(source))
            if (cancel) store.closePreview()
            delay(20)
            assertFalse(store.uiState.value.resolvingDocument)
            assertFalse(store.uiState.value.retainSelectionOnResume)
            assertEquals(if (cancel) null else doc, store.uiState.value.selectedInfoEntry)
            assertFalse(store.startSelectionOperation(picker, FilesSelectionOperation.MOVE))

            store.closeInfo()
            store.openInfo(source)
            store.openRenameDialog(source)
            store.updateDraftName("Private change")
            val draft = requireNotNull(store.uiState.value.nameDraft)
            store.resolveDocument(this, resolve = { delay(10); doc }, show = store::openInfo)
            if (cancel) store.closePreview()
            delay(20)
            assertNull(store.uiState.value.nameDraft)
            assertFalse(store.dismissNameDraft(draft))
            assertEquals(if (cancel) null else doc, store.uiState.value.selectedInfoEntry)
        }
    }

    // spec/app/files/preview.md, "Story: Look at a file"
    @Test
    fun delayedDocumentMetadataCannotReplaceAnotherViewerOrReopenAfterBack() = runTest {
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
        fun providerEntry(id: Int): FileEntry {
            val uri = "content://provider/document/$id"
            return sampleEntries[1].copy(
                id = "uri:$uri", name = "$id.pdf", uriString = uri, path = null, canWrite = false,
            )
        }
        val old = providerEntry(1)
        val next = providerEntry(2)
        val shown = mutableListOf<FileEntry>()
        fun display(entry: FileEntry) {
            shown += entry
            store.loadPreview(this, entry) { QuickPreviewState.Pdf(entry, 0, 1) }
        }
        fun slow() = store.resolveDocument(this, resolve = {
            withContext(NonCancellable) {
                delay(10)
                old
            }
        }, show = ::display)
        store.setPreviewState(QuickPreviewState.Pdf(old, 0, 3))
        store.openInfo(old)
        slow()
        yield()
        val loading = store.uiState.value
        assertTrue(loading.resolvingDocument)
        assertTrue(FilesContextBuilder.fromState(loading).sensitive)
        assertNull(loading.previewState)
        assertNull(loading.selectedInfoEntry)
        store.resolveDocument(this, resolve = { next }, show = ::display)
        delay(20)
        assertEquals(listOf(next), shown)
        assertTrue(store.uiState.value.previewState?.entry === next)
        assertFalse(store.uiState.value.resolvingDocument)
        slow()
        yield()
        store.closePreview()
        delay(20)
        assertEquals(listOf(next), shown)
        assertFalse(store.uiState.value.resolvingDocument)
        assertNull(store.uiState.value.previewState)
        slow()
        yield()
        store.setPermissions(false, emptySet(), reselected = false)
        delay(20)
        assertEquals(listOf(next), shown)
        assertFalse(store.uiState.value.resolvingDocument)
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
    fun intentParserAndRenameDeleteStateTransitionsWork() = runTest {
        val pdfView = FilesIntentParser.parse(
            FilesIntentParser.ACTION_VIEW,
            "content://provider/doc/9",
            "application/pdf",
        ) as? ParsedFilesIntent.ViewDocument
        assertNotNull(pdfView)
        assertEquals("application/pdf", pdfView!!.mimeType)

        val openDoc = FilesIntentParser.parse(FilesIntentParser.ACTION_OPEN_DOCUMENT, null, "*/*")
        assertTrue(openDoc is ParsedFilesIntent.OpenDocumentPicker)

        val viewDownloads = FilesIntentParser.parse(FilesIntentParser.ACTION_VIEW_DOWNLOADS, null, null)
        assertTrue(viewDownloads is ParsedFilesIntent.ViewDownloads)

        val store = FilesStore()
        store.replaceEntries(sampleEntries)
        val renamed = sampleEntries[2].copy(id = "file:guide", name = "guide.md")
        val draft = RenameDraft(sampleEntries[2], null, renamed.name)
        assertTrue(store.applyRenamedEntry(store.uiState.value, draft, renamed, { true }) { error("No preview") })
        assertTrue(store.uiState.value.entries.any { it.name == "guide.md" })
        assertFalse(store.uiState.value.entries.any { it.name == "readme.md" })
        assertNull(store.uiState.value.statusMessage)

        store.removeEntry("file:guide")
        assertFalse(store.uiState.value.entries.any { it.id == "file:guide" })
        assertNull(store.uiState.value.statusMessage)
    }

    // spec/app/files/preview.md, "Rename, Move to and Move to Trash act on the storage-backed preview still showing"
    @Test
    fun ownerRenameKeepsOnlyTheSameVerifiedLocalPageAndRevision() = runTest {
        val folder = "/storage/emulated/0/Projects"
        val identity = FilesEntryIdentity(1, 2, 800, 3, 4, 5, 6)
        val pdf = FileEntry("file:$folder/old.pdf", "old.pdf", "$folder/old.pdf", null, false, 800, 3000,
            "application/pdf", previewIdentity = identity)
        val updated = pdf.copy(id = "file:$folder/new.pdf", name = "new.pdf", path = "$folder/new.pdf",
            previewIdentity = identity.copy(changedNs = 7))
        val page = QuickPreviewState.Pdf(pdf, 2, 4)
        val shown = FilesUiState(section = FilesSection.BROWSE, currentDirectoryPath = folder, isHomeScreen = false,
            hasAllFilesAccess = true, entries = listOf(pdf), previewState = page)
        val draft = RenameDraft(pdf, requireNotNull(RenameListing.capture(shown, pdf)), updated.name)
        var cleared = false
        val store = FilesStore(shown) { cleared = true }
        assertTrue(store.applyRenamedEntry(shown, draft, updated, { true }) { assertEquals(updated.path, it); updated })
        val renamed = store.uiState.value
        assertEquals(page.copy(entry = updated), renamed.previewState)
        assertFalse(cleared)
        assertTrue(renamed.entries.single() === renamed.previewState?.entry)
        assertNotNull(RenameListing.capture(renamed, updated))
        assertTrue(FilesContextBuilder.fromState(renamed).metadata.isEmpty())
        assertFalse(requireNotNull(draft.listing).matches(renamed))

        val image = pdf.copy(kind = FileKind.IMAGE, mimeType = "image/png", name = "old.png",
            path = "$folder/old.png", id = "file:$folder/old.png")
        val photo = QuickPreviewState.Image(image, 400, 300)
        val imageShown = shown.copy(entries = listOf(image), previewState = photo)
        val imageDraft = RenameDraft(image, RenameListing.capture(imageShown, image), "new.png")
        val named = image.copy(id = "file:$folder/new.png", name = "new.png", path = "$folder/new.png")
        assertEquals(photo.copy(entry = named), imageDraft.renamedPreview(imageShown, named))

        for (other in listOf(
            updated.copy(previewIdentity = identity.copy(inode = 9)),
            updated.copy(previewIdentity = identity.copy(modifiedNs = 9)),
            updated.copy(previewIdentity = null), updated.copy(path = "/storage/emulated/0/new.pdf"),
            updated.copy(uriString = "content://provider/doc/9"), updated.copy(isMediaStore = true),
            updated.copy(kind = FileKind.IMAGE),
        )) assertNull(draft.renamedPreview(shown, other))
        assertNull(RenameDraft(pdf, null, updated.name).renamedPreview(shown, updated))
        assertNull(draft.renamedPreview(shown.copy(isOpenDocumentMode = true), updated))
        val changed = FilesStore(shown) { cleared = true }
        assertTrue(changed.applyRenamedEntry(shown, draft, updated, { true }) { updated.copy(previewIdentity = identity) })
        assertTrue(cleared)
        assertNull(changed.uiState.value.previewState)

        val uri = pdf.copy(uriString = "content://provider/doc/9")
        val picked = shown.copy(previewState = page.copy(entry = uri), entries = emptyList())
        val provider = FilesStore(picked)
        val providerDraft = RenameDraft(uri, RenameListing.capture(picked, uri), updated.name)
        assertNull(providerDraft.listing)
        assertTrue(provider.applyRenamedEntry(picked, providerDraft, uri.copy(name = updated.name), { true }) {
            error("A content URI must never be reread as a local path")
        })
        assertNull(provider.uiState.value.previewState)
        assertTrue(provider.uiState.value.entries.isEmpty())

        val later = FilesStore(shown)
        var current = true
        assertFalse(later.applyRenamedEntry(shown, draft, updated, { current }) { current = false; updated })
        assertTrue(later.uiState.value === shown)
        val next = page.copy(pageIndex = 3)
        assertFalse(later.applyRenamedEntry(shown, draft, updated, { true }) { later.setPreviewState(next); updated })
        assertTrue(later.uiState.value.previewState === next)
        assertTrue(later.uiState.value.entries.single() === pdf)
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

    // spec/app/files/index.md, "The place showing is read again when asked, and only its newest answer is taken; a folder that no longer exists brings the owner back to the top and says so, never that the storage is unavailable"
    @Test
    fun aMissingFolderNeverConfirmsAsAnEmptyOneWhenEnteringOrRefreshing() {
        val root = Files.createTempDirectory("files-listing").toFile()
        try {
            val child = File(root, "folder")
            val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
            store.setRootPath(root.path)
            fun read(): FilesUiState? {
                store.setLoading(true)
                return store.finishListing(store.uiState.value, runCatching { AndroidFilesRepository.listDirectory(child) })
            }
            store.navigateToDirectory(child.path)
            assertNull(read())
            assertTrue(store.uiState.value.atHome)
            assertEquals("Folder no longer exists", store.uiState.value.statusMessage)
            assertTrue(child.mkdir())
            store.navigateToDirectory(child.path)
            val empty = requireNotNull(read())
            assertTrue(empty.entries.isEmpty())
            assertEquals(FilesListing.READY, empty.listing)
            assertNull(empty.statusMessage)
            store.openNewFolderDialog()
            assertTrue(child.delete())
            assertNull(read())
            assertNull(store.uiState.value.newFolderDraft)
            assertEquals(root.path, store.uiState.value.currentDirectoryPath)
            assertTrue(store.uiState.value.atHome)
            assertEquals("Folder no longer exists", store.uiState.value.statusMessage)
        } finally {
            root.deleteRecursively()
        }
    }

    // spec/app/files/index.md, "A place is called empty only after the phone read all of it; a reading cut short keeps what it read"
    @Test
    fun unavailableReadsClearStaleRowsButPreserveTheFolderAndItsRefreshAction() = runTest {
        val root = Files.createTempDirectory("files-retry").toFile()
        try {
            val child = File(root, "private")
            assertTrue(child.mkdir())
            val unavailable = object : File(child.path) {
                override fun listFiles(): Array<File>? = null
            }
            val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
            store.setRootPath(root.path)
            store.navigateToDirectory(child.path)
            store.updateSearch("notes")
            store.replaceEntries(sampleEntries)
            repeat(2) {
                store.setLoading(true)
                val result = runCatching { AndroidFilesRepository.listDirectory(unavailable) }
                assertNull(store.finishListing(store.uiState.value, result))
                val failed = store.uiState.value
                assertEquals(FilesListing.UNAVAILABLE, failed.listing)
                assertEquals(child.path, failed.currentDirectoryPath)
                assertEquals("notes", failed.searchQuery)
                assertTrue(failed.entries.isEmpty())
                assertFalse(FilesContextBuilder.fromState(failed).metadata.containsKey("itemCount"))
            }
            val visible = setOf(FILES_REFRESH_LABEL)
            fun frame() = FilesScreenFrame(store.uiState.value, visible)
            val actions = ScreenActions<Any, FilesScreenFrame> { before ->
                store.filesScreenSurface(before, store.screenHandlers()) { matches -> matches(frame()) }
            }
            val caller = Any()
            val offered = frame()
            val refresh = requireNotNull(actions.offer(caller, offered)).targets.single()
            assertEquals(FILES_REFRESH_LABEL, refresh.label)
            assertEquals(true, actions.perform(caller, offered, refresh.id, ScreenInput.Press))
            assertEquals(FilesListing.READY, store.uiState.value.listing)
            assertEquals(sampleEntries, store.uiState.value.entries)
            store.setLoading(true)
            val old = store.uiState.value
            store.returnToHome()
            assertNull(store.finishListing(old, Result.failure(NoSuchFileException(child))))
            assertNull(store.uiState.value.statusMessage)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun dayFolders(parent: String) = (1..80).map { n ->
        sampleEntries.first().copy(id = "dir:$n", name = "Day $n", path = "$parent/Day $n", lastModifiedMs = 100L - n)
    }

    private fun FilesStore.screenHandlers(
        read: (FileEntry) -> FileEntry? = { it },
        readText: (FileEntry) -> TextPreviewLoaded? = { null },
        render: (FileEntry) -> QuickPreviewState = { QuickPreviewState.Pdf(it, pageIndex = 0, pageCount = 5) },
        openDocument: () -> Boolean = { false },
        scan: () -> Boolean = { false },
    ) = FilesScreenHandlers(
        selectSection = ::selectSection,
        openDirectory = ::navigateToDirectory,
        openFolder = { navigateToDirectory(requireNotNull(it.path)) },
        browseStorage = ::browseStorage,
        navigateBack = { if (!navigateUp()) returnToHome() },
        refresh = { replaceEntries(sampleEntries) },
        readPreviewSource = { frame, path ->
            if (uiState.value !== frame.state) null else frame.state.entries.singleOrNull { it.path == path }?.let(read)
        },
        readListedText = { frame, entry -> readText(entry)?.takeIf { uiState.value === frame.state } },
        openPreview = { setPreviewState(render(it)) },
        closePreview = ::closePreview,
        stepPage = { delta ->
            val current = uiState.value.previewState as QuickPreviewState.Pdf
            setPreviewState(current.copy(pageIndex = current.pageIndex + delta))
            true
        },
        scanDocument = scan,
        openDocument = openDocument,
        reviewDelete = { openDeleteDialog(it) },
        newFolder = { if (uiState.value.atHome) openNewFolderFromHome() else openNewFolderDialog() },
    )

    // spec/app/files/index.md, "Story: Change my files"
    // spec/app/files/index.md, "The owner sees a listed item's details: what it is, how big it is, when it last changed and where it is; they close when the owner closes them or moves, or when the item is no longer listed"
    @Test
    fun selectAllAndCancelStayOnTheOriginalMountedFolderWithoutOfferingItsNamesOrActions() = runTest {
        val folder = FilesUiState(
            section = FilesSection.BROWSE, currentDirectoryPath = "/storage/emulated/0/Documents",
            isHomeScreen = false, hasAllFilesAccess = true, entries = sampleEntries, menu = FilesMenu.LIBRARY,
        )
        val caller = Any()
        val toolbar = setOf(FILES_CANCEL_SELECTION_LABEL, FILES_SELECT_ALL_LABEL)
        for (layout in FilesLayoutMode.entries) {
            val store = FilesStore(folder.copy(layoutMode = layout))
            val visit = MutableStateFlow<FilesVisit?>(FilesVisit())
            val first = "Toggle item in position 1"
            val third = "Toggle item in position 3"
            var visibleRows = emptySet<String>()
            fun frame(state: FilesUiState = store.uiState.value): FilesScreenFrame {
                val shown = when {
                    state.nameDraft != null -> setOf(FILES_RENAME_LABEL, FILES_NAME_LABEL, FILES_CANCEL_LABEL)
                    state.selectedInfoEntry != null -> setOf(FILES_CLOSE_INFO_LABEL, FILES_PREVIEW_LABEL, FILES_RENAME_LABEL, FILES_DELETE_LABEL)
                    state.menu == FilesMenu.LIBRARY -> setOf(FILES_SELECT_LABEL)
                    state.selection == null -> setOf(FILES_OPTIONS_LABEL)
                    else -> toolbar + visibleRows + setOf(
                        FILES_DETAILS_LABEL, FILES_DELETE_LABEL, FILES_SHARE_LABEL, FILES_RENAME_LABEL, "Open folder in position 1",
                    )
                }
                return FilesScreenFrame(state, shown, visit = requireNotNull(visit.value))
            }
            var replaceBeforeDraw = false
            val actions = ScreenActions<Any, FilesScreenFrame> { from ->
                store.filesScreenSurface(from, store.screenHandlers()) { confirm ->
                    val expected = store.uiState.value
                    val shown = frame()
                    assertTrue(confirm(shown))
                    assertFalse(confirm(FilesScreenFrame(expected, shown.visible, visit = FilesVisit())))
                    assertFalse(confirm(FilesScreenFrame(expected, emptySet(), visit = from.visit)))
                    if (from.state.selection?.isEmpty() == true && expected.selection?.size == 1) {
                        assertFalse(confirm(FilesScreenFrame(expected, shown.visible - third, visit = from.visit)))
                    }
                    if (expected.selectedInfoEntry != null) {
                        assertTrue(confirm(FilesScreenFrame(expected, setOf(FILES_RENAME_LABEL), visit = from.visit)))
                    }
                    assertFalse(confirm(frame(expected.copy(entries = sampleEntries.reversed()))))
                    assertFalse(confirm(frame(expected.copy(currentDirectoryPath = folder.rootPath))))
                    if (replaceBeforeDraw) store.replaceEntries(sampleEntries.reversed())
                    store.confirmFilesFrame(from.visit, visit, expected, MutableStateFlow(shown), { shown }, confirm)
                }
            }
            suspend fun act(label: String, from: FilesScreenFrame = frame(), input: ScreenInput = ScreenInput.Press): Boolean? {
                val offer = requireNotNull(actions.offer(caller, from))
                val target = offer.targets.single { it.label == label }
                return actions.perform(caller, from, target.id, input)
            }
            assertEquals(true, act(FILES_SELECT_LABEL))
            val choosing = frame()
            assertTrue(choosing.state.controlGroup === FilesControlGroup.SELECTION)
            assertEquals(emptySet<FileEntry>(), choosing.state.selection)
            val offer = requireNotNull(actions.offer(caller, choosing))
            assertEquals("files-selection", offer.layer)
            assertEquals(toolbar, offer.targets.map { it.label }.toSet())
            assertNull(FilesTurnFrame.bind("ticket", owner(), choosing, 100))
            assertNull(FilesActionReview.prepare("ticket", owner(), choosing, null, null, 1, 100))
            assertEquals(true, act(FILES_CANCEL_SELECTION_LABEL, choosing))
            assertNull(store.uiState.value.selection)
            assertTrue(store.toggleSelection(sampleEntries.first()))
            assertEquals(setOf(sampleEntries.first()), store.uiState.value.selection)
            assertFalse(store.toggleSelection(sampleEntries.first().copy()))
            val single = frame()
            val entry = sampleEntries.first()
            fun labels(from: FilesScreenFrame = frame()): Set<String> {
                val offered = requireNotNull(actions.offer(caller, from))
                assertTrue(FilesContextBuilder.fromState(from.state).metadata.isEmpty())
                assertFalse(offered.toString().contains(entry.name))
                return offered.targets.map { it.label }.toSet()
            }
            assertEquals(toolbar + FILES_DETAILS_LABEL, labels(single))
            assertEquals(toolbar, labels(FilesScreenFrame(single.state, toolbar, visit = single.visit)))
            assertEquals(toolbar, labels(frame(single.state.copy(selection = setOf(entry.copy())))))
            assertNull(actions.offer(caller, frame(single.state.copy(selectedInfoEntry = sampleEntries[1]))))
            assertEquals(true, act(FILES_DETAILS_LABEL))
            assertTrue(store.uiState.value.selectedInfoEntry === entry)
            assertEquals(setOf(FILES_CLOSE_INFO_LABEL, FILES_RENAME_LABEL), labels())
            assertEquals(true, act(FILES_CLOSE_INFO_LABEL))
            assertEquals(single.state, store.uiState.value)
            for (direct in listOf(false, true)) {
                if (direct) store.openRenameDialog(entry) else {
                    assertEquals(true, act(FILES_DETAILS_LABEL))
                    assertEquals(true, act(FILES_RENAME_LABEL))
                }
                assertEquals(setOf(FILES_NAME_LABEL, FILES_CANCEL_LABEL), labels())
                val draft = frame()
                assertNull(actions.offer(caller, frame(draft.state.copy(selection = setOf(entry)))))
                assertNull(actions.offer(caller, frame(draft.state.copy(entries = sampleEntries.toList()))))
                assertNull(actions.offer(caller, frame(draft.state.copy(sortField = FileSortField.NAME))))
                assertEquals(true, act(FILES_NAME_LABEL, input = ScreenInput.Fill("Private draft")))
                assertEquals("Private draft", store.uiState.value.nameDraft?.name)
                assertEquals(false, act(FILES_CANCEL_LABEL, draft))
                assertEquals(true, act(FILES_CANCEL_LABEL))
                assertTrue(store.uiState.value.selection === single.state.selection)
                assertTrue(store.uiState.value.entries === single.state.entries)
                assertEquals(single.state, store.uiState.value)
            }
            assertTrue(store.toggleSelection(sampleEntries[1]))
            assertEquals(false, act(FILES_DETAILS_LABEL, single))
            assertEquals(false, act(FILES_SELECT_ALL_LABEL, single))
            assertEquals(toolbar, labels())
            assertEquals(true, act(FILES_SELECT_ALL_LABEL))
            val all = frame()
            assertEquals(sampleEntries.toSet(), all.state.selection)
            assertEquals(FilesContextBuilder.fromState(choosing.state), FilesContextBuilder.fromState(all.state))
            assertEquals(listOf(FILES_CANCEL_SELECTION_LABEL), requireNotNull(actions.offer(caller, all)).targets.map { it.label })
            assertFalse(store.selectAll())
            assertEquals(true, act(FILES_CANCEL_SELECTION_LABEL, all))
            assertEquals(folder.copy(menu = null, layoutMode = layout), store.uiState.value)
            assertTrue(store.uiState.value.entries === sampleEntries)
            store.setMenu(FilesMenu.LIBRARY)
            visibleRows = setOf(third, first, "Toggle item in position 01", "Toggle item in position 5")
            assertEquals(true, act(FILES_SELECT_LABEL))
            val empty = frame()
            val rows = requireNotNull(actions.offer(caller, empty))
            assertEquals(
                listOf(FILES_CANCEL_SELECTION_LABEL, FILES_SELECT_ALL_LABEL, first, third).map { "button" to it },
                rows.targets.map { it.role to it.label },
            )
            for (row in sampleEntries) assertFalse(rows.toString().contains(row.name))
            val toggle = rows.targets.single { it.label == third }
            assertEquals(false, actions.perform(caller, empty, toggle.id, ScreenInput.Fill("hidden")))
            assertEquals(true, actions.perform(caller, empty, toggle.id, ScreenInput.Press))
            assertEquals(false, actions.perform(caller, empty, toggle.id, ScreenInput.Press))
            assertEquals(false, act(first, empty))
            assertTrue(store.uiState.value.selection?.single() === sampleEntries.last())
            assertEquals(true, act(FILES_DETAILS_LABEL))
            assertTrue(store.uiState.value.selectedInfoEntry === sampleEntries.last())
            assertEquals(true, act(FILES_CLOSE_INFO_LABEL))
            val picked = store.uiState.value
            for (foreign in listOf(entry.copy(path = "/elsewhere/Projects"), entry.copy(uriString = "content://other"))) {
                assertEquals(toolbar, labels(frame(picked.copy(entries = listOf(foreign), selection = emptySet()))))
            }
            assertEquals(true, act(first))
            assertEquals(setOf(entry, sampleEntries.last()), store.uiState.value.selection)
            assertEquals(true, act(third))
            assertEquals(setOf(entry), store.uiState.value.selection)
            assertEquals(true, act(first))
            assertEquals(emptySet<FileEntry>(), store.uiState.value.selection)
            assertEquals(true, act(FILES_SELECT_ALL_LABEL))
            assertEquals(true, act(first))
            assertEquals(sampleEntries.toSet() - entry, store.uiState.value.selection)
            assertEquals(true, act(FILES_CANCEL_SELECTION_LABEL))
            val folders = dayFolders(folder.currentDirectoryPath)
            store.replaceEntries(folders)
            store.setMenu(FilesMenu.LIBRARY)
            visibleRows = (80 downTo 1).mapTo(mutableSetOf()) { "Toggle item in position $it" }
            assertEquals(true, act(FILES_SELECT_LABEL))
            assertEquals(toolbar + (1..78).map { "Toggle item in position $it" }, labels())
            assertEquals(true, act(third))
            assertEquals(toolbar + FILES_DETAILS_LABEL + (1..77).map { "Toggle item in position $it" }, labels())
            assertEquals(true, act("Toggle item in position 77"))
            assertEquals(setOf(folders[2], folders[76]), store.uiState.value.selection)
            assertEquals(true, act(FILES_CANCEL_SELECTION_LABEL))
            store.replaceEntries(sampleEntries)
            store.setMenu(FilesMenu.LIBRARY)
            replaceBeforeDraw = true
            assertNull(act(FILES_SELECT_LABEL))
            assertNull(store.uiState.value.selection)
        }
    }

    // spec/app/files/index.md, "The owner selects items of the place showing, all of them, or none, and a changed selection closes the sheets, telling the owner a share sheet sent nothing, and voids the delete confirmation"
    @Test
    fun aCompleteVolumeRootOffersOnlySelectAndCancelAndRetiresEachPreviousHandle() = runTest {
        val root = "/storage/emulated/0"
        val rows = sampleEntries.map { it.copy(path = "$root/${it.name}") }
        val caller = Any()
        for (layout in FilesLayoutMode.entries) {
            val initial = FilesUiState(
                rootPath = root, currentDirectoryPath = root, section = FilesSection.BROWSE, layoutMode = layout,
                hasAllFilesAccess = true, isHomeScreen = false, entries = rows, menu = FilesMenu.LIBRARY,
            )
            val store = FilesStore(initial)
            val visit = MutableStateFlow<FilesVisit?>(FilesVisit())
            fun frame(): FilesScreenFrame {
                val state = store.uiState.value
                val targets = when {
                    state.menu == FilesMenu.LIBRARY -> setOf(FILES_SELECT_LABEL)
                    state.selection == null -> setOf(FILES_OPTIONS_LABEL)
                    else -> setOf(
                        FILES_CANCEL_SELECTION_LABEL, FILES_SELECT_ALL_LABEL, FILES_DELETE_LABEL,
                        FILES_SHARE_LABEL, "Toggle item in position 1",
                    )
                }
                return FilesScreenFrame(state, targets, visit = requireNotNull(visit.value))
            }
            var remount = false
            val actions = ScreenActions<Any, FilesScreenFrame> { from ->
                store.filesScreenSurface(from, store.screenHandlers()) { confirm ->
                    val shown = frame()
                    if (remount) visit.value = FilesVisit()
                    store.confirmFilesFrame(from.visit, visit, shown.state, MutableStateFlow(shown), { shown }, confirm)
                }
            }
            fun handle(from: FilesScreenFrame, label: String): String {
                val offer = requireNotNull(actions.offer(caller, from))
                assertEquals(listOf("button" to label), offer.targets.map { it.role to it.label })
                assertTrue(FilesContextBuilder.fromState(from.state).metadata.isEmpty())
                assertFalse(offer.toString().contains(root))
                for (entry in rows) assertFalse(offer.toString().contains(entry.name))
                return offer.targets.single().id
            }
            val menu = frame()
            val select = handle(menu, FILES_SELECT_LABEL)
            assertEquals(true, actions.perform(caller, menu, select, ScreenInput.Press))
            val first = frame()
            assertEquals(emptySet<FileEntry>(), first.state.selection)
            assertTrue(first.state.canSelectAll)
            val cancel = handle(first, FILES_CANCEL_SELECTION_LABEL)
            assertEquals(true, actions.perform(caller, first, cancel, ScreenInput.Press))
            assertEquals(initial.copy(menu = null), store.uiState.value)
            assertTrue(store.uiState.value.entries === rows)

            store.setMenu(FilesMenu.LIBRARY)
            val again = frame()
            val freshSelect = handle(again, FILES_SELECT_LABEL)
            assertEquals(false, actions.perform(caller, again, select, ScreenInput.Press))
            assertEquals(true, actions.perform(caller, again, freshSelect, ScreenInput.Press))
            val second = frame()
            val freshCancel = handle(second, FILES_CANCEL_SELECTION_LABEL)
            assertEquals(false, actions.perform(caller, second, cancel, ScreenInput.Press))
            assertTrue(store.selectAll()) // Only the owner's toolbar can mark every root row.
            assertEquals(false, actions.perform(caller, second, freshCancel, ScreenInput.Press))
            assertEquals(rows.toSet(), store.uiState.value.selection)
            val marked = frame()
            val clear = handle(marked, FILES_CANCEL_SELECTION_LABEL)
            remount = true
            assertNull(actions.perform(caller, marked, clear, ScreenInput.Press))
            assertTrue(store.uiState.value.entries === rows)
        }
    }

    // spec/app/files/index.md, "Story: Change my files"
    @Test
    fun onlyReadyListingsOfferSelectionAndChangesRetirePickedRows() {
        val folder = FilesUiState(
            section = FilesSection.BROWSE, currentDirectoryPath = "/storage/emulated/0/Documents",
            isHomeScreen = false, hasAllFilesAccess = true, entries = sampleEntries,
        )
        val targets = setOf(FILES_SELECT_LABEL, FILES_SELECT_ALL_LABEL, FILES_CANCEL_SELECTION_LABEL, "Toggle item in position 1")
        fun unavailable(state: FilesUiState) {
            val store = FilesStore(state)
            assertNull(store.filesScreenSurface(FilesScreenFrame(state, targets), store.screenHandlers()) { null })
        }
        val root = folder.copy(
            currentDirectoryPath = folder.rootPath,
            entries = sampleEntries.map { it.copy(path = "${folder.rootPath}/${it.name}") },
        )
        for (blocked in listOf(
            folder.copy(currentDirectoryPath = folder.rootPath), // Root path with the old nested rows.
            root.copy(listing = FilesListing.LOADING), root.copy(listing = FilesListing.UNAVAILABLE),
            root.copy(entries = emptyList()), root.copy(filterOpen = true), root.copy(isHomeScreen = true),
            root.copy(entries = root.entries + sampleEntries.first()), root.copy(hasAllFilesAccess = false),
            folder.copy(isOpenDocumentMode = true),
            folder.copy(hasAllFilesAccess = false), folder.copy(entries = emptyList()), folder.copy(filterOpen = true),
            folder.copy(kindFilter = FileKind.IMAGE), folder.copy(section = FilesSection.DOWNLOADS),
            folder.copy(section = FilesSection.TRASH), folder.copy(selectedInfoEntry = sampleEntries.first()),
            folder.copy(nameDraft = RenameDraft(sampleEntries.first(), RenameListing(folder))),
            folder.copy(nameDraft = NewFolderDraft()), folder.copy(resolvingDocument = true),
            folder.copy(listing = FilesListing.LOADING), folder.copy(listing = FilesListing.UNAVAILABLE),
        )) {
            unavailable(blocked.copy(menu = FilesMenu.LIBRARY))
            unavailable(blocked.copy(selection = emptySet()))
        }
        val store = FilesStore(folder)
        assertFalse(store.beginSelection())
        for (change in listOf<() -> Unit>(
            { store.replaceEntries(sampleEntries.map { it.copy() }) },
            { store.navigateUp() },
            { store.selectSection(FilesSection.DOWNLOADS) },
            { store.setOpenDocumentMode(true) },
        )) {
            store.navigateToDirectory(folder.currentDirectoryPath)
            store.replaceEntries(sampleEntries)
            val row = store.uiState.value.entries.first()
            assertTrue(store.toggleSelection(row))
            store.openInfo(row)
            assertFalse(store.cancelSelection())
            store.closeInfo()
            assertEquals(setOf(row), store.uiState.value.selection)
            change()
            assertNull(store.uiState.value.selection)
        }
        assertFalse(store.toggleSelection(sampleEntries.first()))
        assertFalse(store.selectAll())
    }

    // spec/app/files/index.md, "Story: Browse my storage"
    @Test
    fun browseStorageRequiresTheLiveNestedFolderAndTheSameMountedStorageRead() = runTest {
        val summary = StorageSummary(100, 25)
        val nested = FilesUiState(
            section = FilesSection.BROWSE, currentDirectoryPath = "/storage/emulated/0/Documents/Projects",
            entries = sampleEntries, menu = FilesMenu.LIBRARY, hasAllFilesAccess = true, isHomeScreen = false,
            storageSummary = summary, categoryCounts = mapOf(FilesSection.DOWNLOADS to 3),
        )
        val option = setOf(FILES_BROWSE_STORAGE_LABEL)
        for (blocked in listOf(
            nested.copy(hasAllFilesAccess = false), nested.copy(isOpenDocumentMode = true),
            nested.copy(listing = FilesListing.LOADING), nested.copy(listing = FilesListing.UNAVAILABLE),
            nested.copy(storageSummary = null), nested.copy(filterOpen = true), nested.copy(menu = null),
            nested.copy(currentDirectoryPath = nested.rootPath), nested.copy(section = FilesSection.DOCUMENTS),
            nested.copy(nameDraft = NewFolderDraft()), nested.copy(selectedInfoEntry = sampleEntries.first()),
        )) {
            val store = FilesStore(blocked)
            assertFalse(store.browseStorage(blocked))
            assertNull(store.filesScreenSurface(FilesScreenFrame(blocked, option), store.screenHandlers()) { null })
        }

        val store = FilesStore(nested)
        val caller = Any()
        val visit = MutableStateFlow<FilesVisit?>(FilesVisit())
        fun frame(labels: Set<String>, state: FilesUiState = store.uiState.value) =
            FilesScreenFrame(state, labels, visit = requireNotNull(visit.value))
        var beforeDraw: () -> Unit = {}
        val actions = ScreenActions<Any, FilesScreenFrame> { before ->
            store.filesScreenSurface(before, store.screenHandlers()) { matches ->
                val expected = store.uiState.value
                val home = setOf(FILES_ALL_LABEL)
                assertFalse(matches(frame(option)))
                assertFalse(matches(frame(home, expected.copy(storageSummary = summary.copy()))))
                assertFalse(matches(frame(home, expected.copy(listing = FilesListing.UNAVAILABLE))))
                beforeDraw()
                store.confirmFilesFrame(before.visit, visit, expected, MutableStateFlow(frame(home)), { frame(home) }, matches)
            }
        }
        assertNull(actions.offer(caller, frame(emptySet())))
        suspend fun press(from: FilesScreenFrame): Boolean? {
            val target = requireNotNull(actions.offer(caller, from)).targets.single()
            return actions.perform(caller, from, target.id, ScreenInput.Press)
        }
        val stale = frame(option)
        store.setLoading(true)
        store.replaceEntries(sampleEntries)
        assertEquals(false, press(stale))
        assertFalse(store.uiState.value.atHome)
        beforeDraw = { visit.value = FilesVisit() }
        assertNull(press(frame(option)))
        store.navigateToDirectory(nested.currentDirectoryPath)
        store.replaceEntries(sampleEntries)
        store.setMenu(FilesMenu.LIBRARY)
        beforeDraw = {}
        assertEquals(true, press(frame(option)))
        val home = store.uiState.value
        assertTrue(home.atHome)
        assertNull(home.menu)
        assertEquals(nested.rootPath, home.currentDirectoryPath)
        assertTrue(home.entries.isEmpty())
        assertTrue(home.storageSummary === summary)
        assertEquals(nested.categoryCounts, home.categoryCounts)
    }

    // spec/app/assistant/context.md, "A screen press or fill reaches one control of the view in front through the handlers the owner's own tap and typing reach, and a consequential one only after its review or as the answer the owner's words chose to the question in front"
    // spec/app/files/preview.md, "Story: Look at a file"
    // spec/app/files/index.md, "Story: Change my files"
    @Test
    fun screenActionsControlSearchSectionsPreviewAndPdfPaging() = runTest {
        val store = FilesStore()
        var replacement: FileEntry? = null
        var damaged = false
        val handlers = store.screenHandlers(
            read = { replacement ?: it },
            readText = { if (damaged) null else TextPreviewLoaded("First card", false) },
            render = {
                when {
                    damaged -> QuickPreviewState.Error(it, "Unable to decode")
                    it.kind == FileKind.IMAGE -> QuickPreviewState.Image(it, 400, 300)
                    else -> QuickPreviewState.Pdf(it, pageIndex = 0, pageCount = 5)
                }
            },
        )
        val firstFolder = "Open folder in position 1"
        val pdfRow = "Open PDF in position 2"
        val imageRow = "Open image in position 3"
        val textRow = "Open text in position 1"
        val filtered = "Open image in position 1"
        val ancestor = "Open breadcrumb in position 2"
        val labels = setOf(
            ancestor, FILES_INTERNAL_LABEL, pdfRow, imageRow, filtered, textRow,
            firstFolder, FILES_NEW_FOLDER_LABEL, FILES_FOLDER_NAME_LABEL, FILES_CANCEL_LABEL,
            FILES_RENAME_LABEL, FILES_NAME_LABEL, FILES_CANCEL_SELECTION_LABEL,
            FILES_SEARCH_LABEL, FILES_CLOSE_FILTER_LABEL, FILES_CLEAR_FILTER_LABEL, FILES_OPTIONS_LABEL,
            FILES_FILTER_LABEL, FILES_PREVIEW_LABEL, FILES_CLOSE_PREVIEW_LABEL, FILES_PREV_PAGE_LABEL,
            FILES_NEXT_PAGE_LABEL, FILES_PREVIEW_MENU_LABEL, FILES_DETAILS_LABEL, FILES_CLOSE_INFO_LABEL,
            FILES_DELETE_LABEL, FilesSection.DOCUMENTS.label, FILES_UP_FOLDER_LABEL, FILES_REFRESH_LABEL,
        )
        var ready = true
        val visit = MutableStateFlow<FilesVisit?>(FilesVisit())
        fun frame(visible: Set<String> = labels) =
            FilesScreenFrame(store.uiState.value, visible, ready, requireNotNull(visit.value))
        var beforeDraw: () -> Unit = {}
        val actions = ScreenActions<Any, FilesScreenFrame> { before ->
            store.filesScreenSurface(before, handlers) { matches ->
                val expected = store.uiState.value
                beforeDraw()
                store.confirmFilesFrame(before.visit, visit, expected, MutableStateFlow(frame()), { frame() }, matches)
            }
        }
        val caller = Any()
        suspend fun act(label: String, input: ScreenInput = ScreenInput.Press): Boolean? {
            val current = frame()
            val target = requireNotNull(actions.offer(caller, current)).targets.single { it.label == label }
            return actions.perform(caller, current, target.id, input)
        }

        assertNull(actions.offer(caller, frame()))
        store.setPermissions(true, emptySet(), reselected = false)
        store.replaceEntries(sampleEntries)
        assertNull(actions.offer(caller, frame(setOf(FILES_INTERNAL_LABEL))))
        val root = requireNotNull(actions.offer(caller, frame(setOf(FILES_ALL_LABEL))))
        assertEquals(listOf(FILES_ALL_LABEL), root.targets.map { it.label })
        val home = frame(setOf(FILES_SEARCH_LABEL))
        val stale = requireNotNull(actions.offer(caller, home)).targets.single()
        assertEquals(false, actions.perform(caller, frame(emptySet()), stale.id, ScreenInput.Press))
        assertEquals(false, act(FILES_SEARCH_LABEL, ScreenInput.Fill("hidden")))
        assertTrue(store.uiState.value.searchQuery.isEmpty())
        assertEquals(true, act(FilesSection.DOCUMENTS.label))
        assertEquals(true, act(FILES_OPTIONS_LABEL))
        assertEquals(true, act(FILES_FILTER_LABEL))
        beforeDraw = { visit.value = FilesVisit() }
        assertNull(act(FILES_SEARCH_LABEL, ScreenInput.Fill("invoice")))
        beforeDraw = {
            store.updateSearch("unrelated")
            store.updateSearch("document")
        }
        assertNull(act(FILES_SEARCH_LABEL, ScreenInput.Fill("document")))
        beforeDraw = {}
        assertEquals(true, act(FILES_SEARCH_LABEL, ScreenInput.Fill("readme")))
        assertEquals("readme", store.uiState.value.searchQuery)
        assertEquals(1, store.uiState.value.visibleEntries.size)
        assertEquals(true, act(FILES_CLEAR_FILTER_LABEL))
        assertEquals(true, act(FILES_CLOSE_FILTER_LABEL))

        val projects = requireNotNull(sampleEntries.first().path)
        val documents = projects.substringBeforeLast('/')
        store.navigateToDirectory(documents)
        assertNull(actions.offer(caller, frame(setOf("Open folder in position 2"))))
        val folder = requireNotNull(actions.offer(caller, frame(setOf(firstFolder)))).targets.single()
        store.updateSearch("readme")
        assertEquals(false, actions.perform(caller, frame(), folder.id, ScreenInput.Press))
        assertEquals(documents, store.uiState.value.currentDirectoryPath)
        assertNull(actions.offer(caller, frame(setOf(firstFolder))))
        store.toggleLayoutMode()
        assertEquals(true, act(FILES_SEARCH_LABEL, ScreenInput.Fill("Projects")))
        assertEquals(true, act(firstFolder))
        assertEquals(projects, store.uiState.value.currentDirectoryPath)
        assertFalse(store.uiState.value.showsFilter)
        val trail = setOf(FILES_INTERNAL_LABEL, ancestor, "Open breadcrumb in position 3")
        val drawn = frame(trail)
        val breadcrumbs = requireNotNull(actions.offer(caller, drawn)).targets
        assertEquals(listOf(FILES_INTERNAL_LABEL, ancestor), breadcrumbs.map { it.label })
        assertEquals(false, actions.perform(caller, frame(trail - ancestor), breadcrumbs.last().id, ScreenInput.Press))
        assertEquals(projects, store.uiState.value.currentDirectoryPath)
        assertEquals(true, act(FILES_OPTIONS_LABEL))
        assertEquals(true, act(FILES_FILTER_LABEL))
        assertEquals(true, act(FILES_SEARCH_LABEL, ScreenInput.Fill("Projects")))
        assertEquals(true, act(ancestor))
        assertEquals(documents, store.uiState.value.currentDirectoryPath)
        assertFalse(store.uiState.value.showsFilter)
        assertNull(actions.offer(caller, frame(setOf(ancestor))))
        assertEquals(true, act(FILES_INTERNAL_LABEL))
        assertEquals(store.uiState.value.rootPath, store.uiState.value.currentDirectoryPath)
        assertNull(actions.offer(caller, frame(trail)))
        store.navigateToDirectory(projects)
        assertEquals(true, act(FILES_UP_FOLDER_LABEL))
        assertEquals(true, act(FILES_OPTIONS_LABEL))
        assertEquals(true, act(FILES_NEW_FOLDER_LABEL))
        assertNull(actions.offer(caller, frame(setOf(FILES_NEW_FOLDER_LABEL))))
        val draft = requireNotNull(actions.offer(caller, frame()))
        assertEquals(setOf(FILES_FOLDER_NAME_LABEL, FILES_CANCEL_LABEL), draft.targets.map { it.label }.toSet())
        assertEquals(false, act(FILES_FOLDER_NAME_LABEL, ScreenInput.Fill("../outside")))
        assertEquals("", store.uiState.value.newFolderDraft?.name)
        assertEquals(true, act(FILES_FOLDER_NAME_LABEL, ScreenInput.Fill("Receipts")))
        assertEquals("Receipts", store.uiState.value.newFolderDraft?.name)
        val context = FilesContextBuilder.fromState(store.uiState.value)
        assertTrue(context.sensitive)
        assertTrue(context.metadata.isEmpty())
        val cancel = requireNotNull(actions.offer(caller, frame())).targets.single { it.label == FILES_CANCEL_LABEL }
        store.updateDraftName("Owner draft")
        assertEquals(false, actions.perform(caller, frame(), cancel.id, ScreenInput.Press))
        assertEquals("Owner draft", store.uiState.value.newFolderDraft?.name)
        beforeDraw = {
            store.dismissNameDraft(requireNotNull(store.uiState.value.nameDraft))
            store.openNewFolderDialog()
            store.updateDraftName("Receipts")
        }
        assertNull(act(FILES_FOLDER_NAME_LABEL, ScreenInput.Fill("Receipts")))
        beforeDraw = {}
        assertEquals(true, act(FILES_FOLDER_NAME_LABEL, ScreenInput.Fill("")))
        assertEquals("", store.uiState.value.newFolderDraft?.name)
        assertEquals(true, act(FILES_CANCEL_LABEL))
        assertNull(store.uiState.value.newFolderDraft)
        assertEquals(documents, store.uiState.value.currentDirectoryPath)
        assertEquals(sampleEntries, store.uiState.value.entries)

        val entry = sampleEntries.first()
        store.openInfo(entry)
        assertEquals(true, act(FILES_RENAME_LABEL))
        val rename = requireNotNull(actions.offer(caller, frame()))
        assertEquals("files-rename-draft", rename.layer)
        assertEquals(setOf("field" to "Name", "button" to "Cancel"), rename.targets.map { it.role to it.label }.toSet())
        assertNull(actions.offer(caller, frame(setOf(FILES_RENAME_LABEL))))
        assertEquals(false, act(FILES_NAME_LABEL, ScreenInput.Fill("../outside")))
        assertEquals(entry.name, store.uiState.value.nameDraft?.name)
        assertEquals(true, act(FILES_NAME_LABEL, ScreenInput.Fill("Unsent")))
        assertEquals("Unsent", store.uiState.value.nameDraft?.name)
        val privateContext = FilesContextBuilder.fromState(store.uiState.value)
        assertTrue(privateContext.sensitive && privateContext.metadata.isEmpty())
        val oldCancel = requireNotNull(actions.offer(caller, frame())).targets.single { it.label == FILES_CANCEL_LABEL }
        store.updateDraftName("Owner edit")
        assertEquals(false, actions.perform(caller, frame(), oldCancel.id, ScreenInput.Press))
        assertEquals("Owner edit", store.uiState.value.nameDraft?.name)
        beforeDraw = {
            store.dismissNameDraft(requireNotNull(store.uiState.value.nameDraft))
            store.openInfo(entry)
            store.openRenameDialog(entry)
            store.updateDraftName("Unsent")
        }
        assertNull(act(FILES_NAME_LABEL, ScreenInput.Fill("Unsent")))
        beforeDraw = {}
        assertEquals(true, act(FILES_NAME_LABEL, ScreenInput.Fill("")))
        assertEquals("", store.uiState.value.nameDraft?.name)
        assertEquals(true, act(FILES_CANCEL_LABEL))
        assertNull(store.uiState.value.nameDraft)
        assertEquals(documents, store.uiState.value.currentDirectoryPath)
        assertEquals(sampleEntries, store.uiState.value.entries)

        store.openInfo(entry)
        store.openRenameDialog(entry)
        store.updateDraftName("Owner change")
        val submitted = requireNotNull(store.uiState.value.nameDraft)
        val staleEdit = requireNotNull(actions.offer(caller, frame())).targets.single { it.label == FILES_NAME_LABEL }
        assertTrue(store.dismissNameDraft(submitted))
        assertFalse(store.dismissNameDraft(submitted))
        assertEquals(false, actions.perform(caller, frame(), staleEdit.id, ScreenInput.Fill("Late edit")))
        store.updateDraftName("Late edit")
        assertNull(store.uiState.value.nameDraft)
        store.openInfo(entry)
        store.openRenameDialog(entry)
        assertFalse(store.dismissNameDraft(submitted))
        store.replaceEntries(dayFolders(documents))
        assertNull(actions.offer(caller, frame()))
        store.dismissNameDraft(requireNotNull(store.uiState.value.nameDraft))
        suspend fun openVisibleFolders() {
            val anchors = listOf(FILES_UP_FOLDER_LABEL, FILES_INTERNAL_LABEL)
            val rows = (1..80).map { "Open folder in position $it" }
            val full = frame(rows.reversed().toSet() + anchors)
            assertEquals(anchors + rows.take(78), requireNotNull(actions.offer(caller, full)).targets.map { it.label })
            val tail = rows.takeLast(20)
            for (position in listOf(61, 80)) {
                val scrolled = frame(tail.reversed().toSet())
                val visible = requireNotNull(actions.offer(caller, scrolled)).targets
                assertEquals(tail, visible.map { it.label })
                val day = visible.single { it.label == "Open folder in position $position" }
                assertEquals(true, actions.perform(caller, scrolled, day.id, ScreenInput.Press))
                assertEquals("$documents/Day $position", store.uiState.value.currentDirectoryPath)
                assertEquals(true, act(FILES_UP_FOLDER_LABEL))
            }
        }
        openVisibleFolders()
        val pdfId = FilesEntryIdentity(1, 7, sampleEntries[1].sizeBytes, 5, 2, 5, 2)
        val text = FileEntry("file:$documents/private.txt", "private.txt", "$documents/private.txt", null,
            false, 10L, 5000L, "text/plain", previewIdentity = pdfId.copy(inode = 9, size = 10L))
        store.replaceEntries(listOf(text))
        val textOffer = requireNotNull(actions.offer(caller, frame(setOf(textRow))))
        assertEquals(listOf(textRow), textOffer.targets.map { it.label })
        damaged = true
        assertEquals(false, act(textRow))
        assertNull(store.uiState.value.previewState)
        store.openInfo(text)
        assertEquals(false, act(FILES_PREVIEW_LABEL))
        assertNull(store.uiState.value.previewState)
        assertEquals(true, act(FILES_CLOSE_INFO_LABEL))
        damaged = false
        replacement = text.copy(previewIdentity = pdfId)
        assertEquals(false, act(textRow))
        assertNull(store.uiState.value.previewState)
        replacement = null
        beforeDraw = { replacement = text.copy(previewIdentity = pdfId) }
        assertNull(act(textRow))
        assertNull(store.uiState.value.previewState)
        replacement = null
        beforeDraw = {}
        ready = false
        assertNull(withTimeoutOrNull(100) { act(textRow) })
        assertNull(store.uiState.value.previewState)
        ready = true
        assertEquals(true, act(textRow))
        assertEquals("First card", (store.uiState.value.previewState as QuickPreviewState.Text).text)
        assertTrue(FilesContextBuilder.fromState(store.uiState.value).metadata.isEmpty())
        assertEquals(true, act(FILES_CLOSE_PREVIEW_LABEL))
        assertEquals(documents, store.uiState.value.currentDirectoryPath)
        assertEquals(listOf(text), store.uiState.value.entries)
        store.openInfo(text)
        assertEquals(true, act(FILES_PREVIEW_LABEL))
        assertEquals(true, act(FILES_PREVIEW_MENU_LABEL))
        assertNull(actions.offer(caller, frame(setOf(FILES_RENAME_LABEL))))
        assertEquals(true, act(FILES_DETAILS_LABEL))
        assertNull(actions.offer(caller, frame(setOf(FILES_RENAME_LABEL))))
        assertEquals(true, act(FILES_CLOSE_INFO_LABEL))
        store.setLoading(true)
        assertNull(store.uiState.value.previewState)
        val pdf = sampleEntries[1].copy(previewIdentity = pdfId)
        val image = sampleEntries[3].copy(previewIdentity = pdfId.copy(inode = 8, size = sampleEntries[3].sizeBytes))
        suspend fun previewSelectedFiles() {
            for (selected in listOf(text, pdf, image, text.copy(previewIdentity = null))) {
                store.replaceEntries(listOf(selected))
                assertTrue(store.toggleSelection(selected))
                assertEquals(true, act(FILES_DETAILS_LABEL))
                val offer = actions.offer(caller, frame(setOf(FILES_PREVIEW_LABEL)))
                if (selected.previewIdentity == null) {
                    assertNull(offer)
                    assertEquals(true, act(FILES_CLOSE_INFO_LABEL))
                    assertEquals(true, act(FILES_CANCEL_SELECTION_LABEL))
                    continue
                }
                assertEquals("files-info", requireNotNull(offer).layer)
                assertFalse(offer.toString().contains(selected.name))
                val preview = offer.targets.single()
                assertEquals(false, actions.perform(caller, frame(emptySet()), preview.id, ScreenInput.Press))
                replacement = selected.copy(previewIdentity = null)
                assertEquals(false, act(FILES_PREVIEW_LABEL))
                assertTrue(store.uiState.value.selectedInfoEntry === selected)
                replacement = null
                assertEquals(true, act(FILES_PREVIEW_LABEL))
                assertNull(store.uiState.value.selection)
                assertNull(store.uiState.value.selectedInfoEntry)
                assertTrue(store.uiState.value.previewState?.entry === selected)
                assertEquals(true, act(FILES_CLOSE_PREVIEW_LABEL))
                assertEquals(documents, store.uiState.value.currentDirectoryPath)
            }
        }
        previewSelectedFiles()
        val listed = listOf(sampleEntries.first(), pdf, image, sampleEntries[2])
        store.replaceEntries(listed)
        val rows = setOf(imageRow, pdfRow, firstFolder, filtered, "Open PDF in position 4", "Open image in position 2")
        val source = frame(rows)
        val buttons = requireNotNull(actions.offer(caller, source)).targets
        assertEquals(listOf(firstFolder, pdfRow, imageRow), buttons.map { it.label })
        assertEquals(false, actions.perform(caller, frame(rows - imageRow), buttons.last().id, ScreenInput.Press))
        replacement = pdf.copy(previewIdentity = pdfId.copy(inode = 17))
        assertEquals(false, act(pdfRow))
        assertNull(store.uiState.value.previewState)
        replacement = null
        beforeDraw = { replacement = pdf.copy(previewIdentity = pdfId.copy(changedNs = 3)) }
        assertNull(act(pdfRow))
        beforeDraw = {}
        replacement = null
        assertEquals(true, act(FILES_CLOSE_PREVIEW_LABEL))
        assertEquals(true, act(pdfRow))
        assertEquals(QuickPreviewState.Pdf(pdf, 0, 5), store.uiState.value.previewState)
        assertTrue(FilesContextBuilder.fromState(store.uiState.value).metadata.isEmpty())
        suspend fun editNameOnSecondPage() {
            assertEquals(true, act(FILES_NEXT_PAGE_LABEL))
            val secondPage = store.uiState.value.previewState
            assertEquals(true, act(FILES_PREVIEW_MENU_LABEL))
            assertEquals(true, act(FILES_DETAILS_LABEL))
            replacement = pdf.copy(previewIdentity = pdfId.copy(inode = 9))
            assertEquals(false, act(FILES_RENAME_LABEL))
            assertNull(store.uiState.value.nameDraft)
            replacement = null
            assertEquals(true, act(FILES_RENAME_LABEL))
            val offered = requireNotNull(actions.offer(caller, frame()))
            assertEquals(setOf("field" to "Name", "button" to "Cancel"), offered.targets.map { it.role to it.label }.toSet())
            ready = false
            assertNull(actions.offer(caller, frame()))
            ready = true
            replacement = pdf.copy(previewIdentity = pdfId.copy(changedNs = 7))
            assertEquals(false, act(FILES_NAME_LABEL, ScreenInput.Fill("Wrong.pdf")))
            assertEquals(pdf.name, store.uiState.value.nameDraft?.name)
            replacement = null
            assertEquals(true, act(FILES_NAME_LABEL, ScreenInput.Fill("Orchard.pdf")))
            assertEquals("Orchard.pdf", store.uiState.value.nameDraft?.name)
            assertTrue(FilesContextBuilder.fromState(store.uiState.value).let { it.sensitive && it.metadata.isEmpty() })
            assertEquals(true, act(FILES_CANCEL_LABEL))
            assertNull(store.uiState.value.nameDraft)
            assertTrue(store.uiState.value.previewState === secondPage)
            assertEquals(listed, store.uiState.value.entries)
            assertEquals(true, act(FILES_PREV_PAGE_LABEL))
        }
        editNameOnSecondPage()
        assertEquals(true, act(FILES_CLOSE_PREVIEW_LABEL))
        val old = frame(rows)
        val imageAction = requireNotNull(actions.offer(caller, old)).targets.last()
        store.openFilter()
        store.updateSearch("diagram")
        assertEquals(false, actions.perform(caller, frame(), imageAction.id, ScreenInput.Press))
        store.toggleLayoutMode()
        damaged = true
        assertNull(withTimeoutOrNull(3_000) { act(filtered) })
        assertTrue(store.uiState.value.previewState is QuickPreviewState.Error)
        assertEquals(true, act(FILES_CLOSE_PREVIEW_LABEL))
        damaged = false
        ready = false
        assertNull(withTimeoutOrNull(3_000) { act(filtered) })
        assertEquals(true, act(FILES_CLOSE_PREVIEW_LABEL))
        ready = true
        assertEquals(true, act(filtered))
        assertEquals(QuickPreviewState.Image(image, 400, 300), store.uiState.value.previewState)
        assertEquals(true, act(FILES_PREVIEW_MENU_LABEL))
        assertEquals(true, act(FILES_RENAME_LABEL))
        beforeDraw = { replacement = image.copy(previewIdentity = pdfId) }
        assertNull(act(FILES_NAME_LABEL, ScreenInput.Fill("Orchard.png")))
        beforeDraw = {}
        assertEquals(false, act(FILES_CANCEL_LABEL))
        replacement = null
        store.closePreview()
        assertNull(actions.offer(caller, frame()))
        store.dismissNameDraft(requireNotNull(store.uiState.value.nameDraft))
        assertEquals(true, act(filtered))
        assertEquals(true, act(FILES_CLOSE_PREVIEW_LABEL))
        assertEquals(listOf(image), store.uiState.value.visibleEntries)
        assertEquals(true, act(FILES_CLEAR_FILTER_LABEL))
        assertEquals(true, act(FILES_CLOSE_FILTER_LABEL))
        store.replaceEntries(sampleEntries)

        store.selectSection(FilesSection.TRASH)
        beforeDraw = {
            store.setLoading(true)
            store.replaceEntries(sampleEntries)
        }
        assertNull(act(FILES_REFRESH_LABEL))
        beforeDraw = {}
        assertEquals(true, act(FILES_REFRESH_LABEL))
        store.openInfo(sampleEntries[1])
        assertEquals(true, act(FILES_PREVIEW_LABEL))
        ready = false
        assertNull(actions.offer(caller, frame(setOf(FILES_NEXT_PAGE_LABEL))))
        ready = true
        assertEquals(true, act(FILES_NEXT_PAGE_LABEL))
        assertEquals(1, (store.uiState.value.previewState as QuickPreviewState.Pdf).pageIndex)
        assertEquals(true, act(FILES_PREVIEW_MENU_LABEL))
        assertEquals(true, act(FILES_DETAILS_LABEL))
        assertEquals(sampleEntries[1], store.uiState.value.selectedInfoEntry)
        assertEquals(true, act(FILES_CLOSE_INFO_LABEL))
        assertEquals(true, act(FILES_CLOSE_PREVIEW_LABEL))
        assertNull(store.uiState.value.previewState)
        store.selectSection(FilesSection.DOCUMENTS)
        store.replaceEntries(sampleEntries)
        store.openInfo(sampleEntries[1])
        assertEquals(true, act(FILES_PREVIEW_LABEL))
        assertEquals(true, act(FILES_PREVIEW_MENU_LABEL))
        assertEquals(true, act(FILES_DETAILS_LABEL))
        assertEquals(true, act(FILES_RENAME_LABEL))
        assertNull(actions.offer(caller, frame()))
        store.closePreview()
        assertNull(actions.offer(caller, frame()))
        store.dismissNameDraft(requireNotNull(store.uiState.value.nameDraft))
        store.selectSection(FilesSection.TRASH)
        store.replaceEntries(sampleEntries)
        store.openInfo(sampleEntries[1])
        assertEquals(true, act(FILES_DELETE_LABEL))
        assertNull(actions.offer(caller, frame()))
        assertEquals(sampleEntries, store.uiState.value.entries)
        store.closeDeleteDialog()
        store.setOpenDocumentMode(true)
        assertNull(actions.offer(caller, frame()))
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

        var cameraAvailable = true
        var pickerAvailable = true
        val handlers = store.screenHandlers(openDocument = { pickerAvailable }) {
            if (cameraAvailable) scanLaunchedCount++
            cameraAvailable
        }
        val actions = ScreenActions<String, FilesScreenFrame> { frame ->
            store.filesScreenSurface(frame, handlers) { null }
        }
        fun frame() = FilesScreenFrame(store.uiState.value, setOf(FILES_SCAN_DOCUMENT_LABEL))
        assertNull(actions.offer("caller", frame()))
        store.setMenu(FilesMenu.LIBRARY)
        val tools = frame()
        val scanBtn = requireNotNull(actions.offer("caller", tools)).targets.single()
        assertEquals(true, actions.perform("caller", tools, scanBtn.id, ScreenInput.Press))
        assertEquals(false, actions.perform("caller", tools, scanBtn.id, ScreenInput.Press))
        assertEquals(2, scanLaunchedCount)
        cameraAvailable = false
        store.setMenu(FilesMenu.LIBRARY)
        val unavailable = frame()
        val blocked = requireNotNull(actions.offer("caller", unavailable)).targets.single()
        assertEquals(false, actions.perform("caller", unavailable, blocked.id, ScreenInput.Press))
        var scanError: String? = null
        val retry = VerifiedAgentOpen("alpha://files/scan", "scan-retry", 2, "n2", null) { _, _, _, error ->
            scanError = error
        }
        assertFalse(FilesAgentOpenHandler.apply(store, retry, onLaunchDocumentScan = handlers.scanDocument))
        assertEquals(AlphaAgentOpenContract.FAIL_NOT_READY, scanError)
        assertEquals(2, scanLaunchedCount)

        store.setMenu(FilesMenu.LIBRARY)
        fun picker() = FilesScreenFrame(store.uiState.value, setOf(FILES_OPEN_DOCUMENT_LABEL))
        val original = picker()
        val stale = requireNotNull(actions.offer("caller", original)).targets.single()
        assertEquals(false, actions.perform("caller", frame(), stale.id, ScreenInput.Press))
        assertEquals(FilesMenu.LIBRARY, store.uiState.value.menu)
        assertNull(actions.offer("caller", FilesScreenFrame(original.state.copy(isOpenDocumentMode = true), original.visible)))
        for (available in listOf(true, false)) {
            store.setMenu(FilesMenu.LIBRARY)
            pickerAvailable = available
            val showing = picker()
            val open = requireNotNull(actions.offer("caller", showing)).targets.single()
            assertEquals(FILES_OPEN_DOCUMENT_LABEL, open.label)
            assertEquals(available, actions.perform("caller", showing, open.id, ScreenInput.Press))
            assertNull(store.uiState.value.menu)
            assertEquals(false, actions.perform("caller", showing, open.id, ScreenInput.Press))
            assertNull(actions.offer("caller", picker()))
        }
    }

    // spec/app/files/index.md, "Another area opens Files at Downloads: the Download folder of the main volume where the phone has one, else the Downloads category; the owner's own move to the top, a volume or a category ends that walk"
    @Test
    fun downloadsViewUsesThePrimaryFolderOrFallsBackWithoutChangingCategoryPresses() = runTest {
        val root = "/storage/emulated/0"
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true, rootPath = root, currentDirectoryPath = root))
        fun opens(uri: String, payload: String? = null) = FilesRequestedAction.isDownloadsView(AlphaAgentOpenRouter.parse(uri, payload))
        assertTrue(opens("alpha://files/downloads"))
        assertFalse(opens("alpha://browser/downloads"))
        assertFalse(opens("alpha://files/downloads?q=invoice"))
        assertFalse(opens("alpha://files/downloads", """{"filesAction":"filter"}"""))
        assertFalse(opens("alpha://files/downloads/other"))
        val directory = FilesRequestedAction.downloads(root) { candidate ->
            assertEquals("$root/Download", candidate)
            true
        }
        store.applyFilter(directory)
        assertEquals(FilesSection.BROWSE, store.uiState.value.section)
        assertEquals("$root/Download", store.uiState.value.currentDirectoryPath)
        store.selectSection(FilesSection.DOWNLOADS)
        assertEquals(FilesSection.DOWNLOADS, store.uiState.value.section)
        store.navigateToDirectory(root)
        val category = FilesRequestedAction.downloads(root) { false }
        store.applyFilter(category)
        assertEquals(FilesSection.DOWNLOADS, store.uiState.value.section)
        assertNull(category.directory)
        assertEquals(root, store.uiState.value.currentDirectoryPath)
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
        assertNotNull(store.uiState.value.newFolderDraft)

        val summary = StorageSummary(totalBytes = 64_000_000_000L, availableBytes = 48_000_000_000L)
        assertTrue(FilesOrganizer.formatFreeSpace(summary).contains("free of"))
    }

    // spec/app/files/index.md, "Story: Browse my storage"
    @Test
    fun filesContextWithholdsNamesAndAnUnscopedHandoffCannotReadOrWrite() {
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
        store.setRootPath("/storage/emulated/0")
        store.selectSection(FilesSection.DOCUMENTS)
        store.replaceEntries(sampleEntries)

        val ctx = FilesContextBuilder.fromState(store.uiState.value)
        assertFalse(ctx.summary.contains("readme.md"))
        assertFalse("visibleItems" in ctx.metadata)
        assertEquals(sampleEntries.size.toString(), ctx.metadata["itemCount"])
        val entry = sampleEntries[2]
        val state = store.uiState.value
        for (privateView in listOf(
            state.copy(selectedInfoEntry = entry),
            state.copy(previewState = QuickPreviewState.Text(entry, "private body", false)),
            state.copy(section = FilesSection.BROWSE, currentDirectoryPath = "/storage/emulated/0/Private"),
        )) {
            val snapshot = FilesContextBuilder.fromState(privateView)
            assertNull(snapshot.focusedEntityId)
            assertFalse(snapshot.toString().contains(entry.name))
            assertFalse(snapshot.toString().contains("Private"))
            assertFalse(snapshot.toString().contains("private body"))
        }
        for (blocked in listOf(
            state.copy(isOpenDocumentMode = true),
            state.copy(hasAllFilesAccess = false),
            state.copy(deleteTarget = entry),
        )) {
            val snapshot = FilesContextBuilder.fromState(blocked)
            assertTrue(snapshot.sensitive)
            assertTrue(snapshot.metadata.isEmpty())
            assertNull(snapshot.focusedEntityId)
        }

        for (route in listOf("open?path=readme.md", "open?shown=1", "mkdir?name=Receipts&parent=Documents")) {
            var reason: String? = null
            val request = VerifiedAgentOpen("alpha://files/$route", "claim", 1, "nonce", null) { _, _, _, err -> reason = err }
            assertFalse(FilesAgentOpenHandler.apply(store, request))
            assertEquals(AlphaAgentOpenContract.FAIL_ROUTE_REFUSED, reason)
            assertTrue(store.uiState.value === state)
        }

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
    fun filesSectionAliasesPreserveOrdinaryNavigation() {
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
    }

    @Test
    fun allFilesAndBrowseRoutesResetToStorageRootFromDownloadAndTrash() {
        val root = "/storage/emulated/0"
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true, rootPath = root, currentDirectoryPath = root))
        store.navigateToDirectory("$root/Download")
        store.updateSearch("invoice")
        assertEquals(FilesSection.BROWSE, store.uiState.value.section)
        assertEquals("$root/Download", store.uiState.value.currentDirectoryPath)

        val browseFromDownload = VerifiedAgentOpen(
            uri = "alpha://files/browse",
            claimId = "f-all-1",
            ticket = 1,
            nonce = "n-all-1",
            payload = null,
        )
        assertTrue(FilesAgentOpenHandler.apply(store, browseFromDownload))
        assertFalse(store.uiState.value.isHomeScreen)
        assertEquals(FilesSection.BROWSE, store.uiState.value.section)
        assertEquals(root, store.uiState.value.currentDirectoryPath)
        assertEquals("", store.uiState.value.searchQuery)
        assertFalse(store.uiState.value.filterOpen)

        store.navigateToDirectory("$root/Download")
        store.selectSection(FilesSection.TRASH)
        val trashed = sampleEntries.first().copy(id = "trash-1", trashOrigin = "$root/Download/old.txt")
        store.replaceEntries(listOf(trashed))
        store.markTrash(store.uiState.value, setOf("trash-1"))
        store.reviewErase(store.uiState.value, true)
        assertEquals("$root/Download", store.uiState.value.currentDirectoryPath)
        assertEquals(setOf("trash-1"), store.uiState.value.trashMarked)

        val allFilesFromTrash = VerifiedAgentOpen(
            uri = "alpha://files/all-files",
            claimId = "f-all-2",
            ticket = 2,
            nonce = "n-all-2",
            payload = null,
        )
        assertTrue(FilesAgentOpenHandler.apply(store, allFilesFromTrash))
        assertFalse(store.uiState.value.isHomeScreen)
        assertEquals(FilesSection.BROWSE, store.uiState.value.section)
        assertEquals(root, store.uiState.value.currentDirectoryPath)
        assertTrue(store.uiState.value.entries.isEmpty())
        assertTrue(store.uiState.value.trashMarked.isEmpty())
        assertFalse(store.uiState.value.reviewingErase)

        store.navigateToDirectory("$root/Download")
        store.replaceEntries(sampleEntries)
        val browseWithQuery = VerifiedAgentOpen(
            uri = "alpha://files/browse?q=readme",
            claimId = "f-all-3",
            ticket = 3,
            nonce = "n-all-3",
            payload = null,
        )
        assertTrue(FilesAgentOpenHandler.apply(store, browseWithQuery))
        assertEquals(FilesSection.BROWSE, store.uiState.value.section)
        assertEquals(root, store.uiState.value.currentDirectoryPath)
        assertEquals("readme", store.uiState.value.searchQuery)
        assertEquals(1, store.uiState.value.visibleEntries.size)

        store.navigateToDirectory("$root/Documents")
        store.selectSection(FilesSection.BROWSE)
        assertEquals(FilesSection.BROWSE, store.uiState.value.section)
        assertEquals(root, store.uiState.value.currentDirectoryPath)
    }

    private fun owner(epoch: Long = 1, key: Char = 'a'): ResidentSession {
        val scope = key.toString().repeat(64)
        return requireNotNull(ResidentSession.read("""{"state":"running","epoch":$epoch,"ownerScope":"$scope"}"""))
    }

    @Test
    fun aTurnCannotFollowAReorderedOrReplacedListingEvenWithTheSamePublicCounts() {
        val session = owner()
        val state = FilesUiState(
            hasAllFilesAccess = true, section = FilesSection.BROWSE, currentDirectoryPath = "/storage/emulated/0/Documents",
            isHomeScreen = false, entries = sampleEntries,
        )
        val frame = FilesScreenFrame(state, setOf("Files tools"))
        val turn = requireNotNull(FilesTurnFrame.bind("ticket", session, frame, 100))
        assertTrue(turn.matches("ticket", session, frame, 101))
        assertFalse(turn.matches("other", session, frame, 101))
        assertFalse(turn.matches("ticket", owner(), frame, 101))
        assertFalse(turn.matches("ticket", owner(2), frame, 101))
        assertFalse(turn.matches("ticket", owner(key = 'b'), frame, 101))
        assertFalse(turn.matches("ticket", session, null, 101))
        assertFalse(turn.matches("ticket", session, frame, 99))
        assertFalse(turn.matches("ticket", session, frame, 180_101))
        assertFalse(turn.matches("ticket", session, FilesScreenFrame(state, frame.visible), 101))
        val changedOrder = state.copy(sortDirection = SortDirection.ASC)
        assertEquals(FilesContextBuilder.fromState(state), FilesContextBuilder.fromState(changedOrder))
        for (replacement in listOf(
            changedOrder, state.copy(entries = sampleEntries.reversed()), state.copy(searchQuery = "photo"),
            state.copy(hasAllFilesAccess = false), state.copy(currentDirectoryPath = state.rootPath),
        )) {
            val changed = FilesScreenFrame(replacement, frame.visible, visit = frame.visit)
            assertFalse(turn.matches("ticket", session, changed, 101))
        }
        assertNull(FilesTurnFrame.bind("ticket", session, FilesScreenFrame(state.copy(hasAllFilesAccess = false), frame.visible), 100))
        assertNull(FilesTurnFrame.bind("ticket", session, FilesScreenFrame(state.copy(listing = FilesListing.LOADING), frame.visible), 100))
        assertNull(FilesTurnFrame.bind("ticket", session, FilesScreenFrame(state.copy(isOpenDocumentMode = true), frame.visible), 100))
    }

    @Test
    fun directFilterOnlyAcceptsACleanListingAndOneOperation() {
        val session = owner()
        val state = FilesUiState(hasAllFilesAccess = true, section = FilesSection.BROWSE, isHomeScreen = false)
        val frame = FilesScreenFrame(state, setOf("Files tools"))
        fun parse(uri: String) = FilesRequestedAction.parseFilter(requireNotNull(AlphaAgentOpenRouter.parse(uri)), state.rootPath)
        val filter = requireNotNull(parse("alpha://files/browse?folder=Documents&kind=pdf&q=book"))
        assertEquals(state.rootPath + "/Documents", filter.directory)
        assertEquals(FileKind.PDF, filter.kind)
        assertEquals("book", filter.query)
        for (uri in listOf("alpha://drive/browse", "alpha://files/trash", "alpha://files/browse?folder=..",
            "alpha://files/browse?unknown=true", "alpha://files/browse?kind=unknown", "alpha://files/images?folder=private")
        ) assertNull(parse(uri))
        val review = requireNotNull(FilesActionReview.prepare("id", session, frame, null, null, 0, 1, filter = filter))
        assertTrue(review.consume("id", session, frame, 2))
        assertFalse(review.consume("id", session, frame, 3))
        assertNull(FilesActionReview.prepare("id", session, frame, null, null, 1, 1, filter = filter))
        assertNull(FilesActionReview.prepare("id", session, frame, "", "new", 0, 1, filter = filter))
        assertNull(FilesActionReview.prepare("id", session, frame, "Documents", null, 0, 1, filter = filter))
    }

    @Test
    fun folderCreationAndPositionAreBoundToExactVisitListingOwnerAndOneTicket() {
        val session = owner()
        val state = FilesUiState(
            hasAllFilesAccess = true, section = FilesSection.BROWSE, currentDirectoryPath = "/storage/emulated/0/Documents",
            isHomeScreen = false, entries = sampleEntries,
        )
        val frame = FilesScreenFrame(state, setOf("Files tools"))
        fun folder(parent: String? = "Documents", name: String = "Reports", at: FilesScreenFrame = frame) =
            FilesActionReview.prepare("request", session, at, parent, name, 0, 500)
        val approved = requireNotNull(folder())
        assertEquals("Reports", approved.folder)
        assertTrue(approved.matches("request", session, frame, 620))
        for (changed in listOf(owner(2), owner(1, 'b'), owner(), null)) {
            assertFalse(approved.consume("request", changed, frame, 620))
        }
        assertFalse(approved.consume("other", session, frame, 620))
        assertFalse(approved.consume("request", session, null, 620))
        assertFalse(approved.consume("request", session, FilesScreenFrame(state, frame.visible), 620))
        assertFalse(approved.consume("request", session, FilesScreenFrame(state.copy(), frame.visible, visit = frame.visit), 620))
        assertFalse(approved.consume("request", session, frame, 499))
        assertFalse(approved.consume("request", session, frame, 180_501))
        assertTrue(approved.consume("request", session, frame, 630))
        assertFalse(approved.consume("request", session, frame, 631))
        for (parent in listOf(null, "", "Pictures", "..", "/etc", "Documents/..", "Documents/")) assertNull(folder(parent))
        for (name in listOf("", ".", "..", "../escape", "a\\b", "x\ny", sampleEntries.first().name)) assertNull(folder(name = name))
        for (blocked in listOf(
            state.copy(isHomeScreen = true), state.copy(hasAllFilesAccess = false), state.copy(listing = FilesListing.LOADING),
            state.copy(nameDraft = NewFolderDraft()), state.copy(menu = FilesMenu.LIBRARY),
            state.copy(filterOpen = true), state.copy(isOpenDocumentMode = true), state.copy(section = FilesSection.DOCUMENTS),
        )) assertNull(folder(at = FilesScreenFrame(blocked, frame.visible)))
        val open = requireNotNull(FilesActionReview.prepare("open", session, frame, null, null, 1, 1))
        assertEquals(state.visibleEntries.first(), open.entry)
        assertNull(FilesActionReview.prepare("open", session, frame, null, null, 20, 1))
        assertNull(FilesActionReview.prepare("mixed", session, frame, "Documents", "Reports", 1, 1))
        assertEquals("""{"view":"files","action":"mkdir"}""", filesReceipt("mkdir"))
    }

    @Test
    fun aReviewedPathPinsTheLocalVisitAndExactFileIncludingReplacementAtTheSameName() {
        val owner = owner()
        val state = FilesUiState(hasAllFilesAccess = true, section = FilesSection.BROWSE, isHomeScreen = false)
        val frame = FilesScreenFrame(state, setOf("Files tools"))
        val path = "/storage/emulated/0/Documents/report.pdf"
        val entry = sampleEntries.first().copy(id = "report", name = "report.pdf", path = path)
        val identity = FilesEntryIdentity(8, 46, 210, 17, 4, 17, 4)
        val original = FilesReviewedEntry(path, entry, identity)
        val approved = requireNotNull(FilesActionReview.prepare("id", owner, frame, "Documents/report.pdf", null, 0, 100, original))
        assertEquals(entry, approved.entry)
        assertFalse(approved.matches("id", owner, FilesScreenFrame(state, frame.visible), 110))
        assertNull(FilesActionReview.prepare("id", owner, frame, "Other/report.pdf", null, 0, 100, original))
        assertNull(FilesActionReview.prepare("id", owner, frame, "Documents/report.pdf", null, 0, 100))
        assertTrue(original.matches(FilesReviewedEntry(path, entry, identity)))
        assertFalse(original.matches(null))
        assertFalse(original.matches(FilesReviewedEntry(path, entry, identity.copy(inode = 47))))
        assertFalse(original.matches(FilesReviewedEntry(path, entry, identity.copy(changedNs = 5))))
        assertFalse(original.matches(FilesReviewedEntry(path, entry, identity.copy(modifiedNs = 5))))
        assertFalse(original.matches(FilesReviewedEntry(path, entry, identity.copy(size = 211))))
        assertFalse(original.matches(FilesReviewedEntry(path + "1", entry, identity)))
        assertFalse(filesReceipt("open").contains("report.pdf"))
    }

    @Test
    fun bareFilenameResolvesUniquelyForReviewedOpenWhileExplicitPathsAndAmbiguitiesFailClosed() {
        val owner = owner()
        val root = java.nio.file.Files.createTempDirectory("alpha-files-d34").toFile().canonicalFile
        try {
            val docs = java.io.File(root, "Documents").apply { mkdirs() }
            val docsSub = java.io.File(docs, "Sub").apply { mkdirs() }
            val download = java.io.File(root, "Download").apply { mkdirs() }
            val hidden = java.io.File(root, ".Trash").apply { mkdirs() }
            val androidDir = java.io.File(root, "Android").apply { mkdirs() }

            val uniqueDoc = java.io.File(docs, "alpha_qa_demo_v1612.txt").apply { writeText("hello") }
            val nestedDoc = java.io.File(docsSub, "nested.txt").apply { writeText("nested") }
            val ambiguousDocs = java.io.File(docs, "dup.txt").apply { writeText("one") }
            val ambiguousDown = java.io.File(download, "dup.txt").apply { writeText("two") }
            val hiddenOnly = java.io.File(hidden, "trashed.txt").apply { writeText("hidden") }
            val androidOnly = java.io.File(androidDir, "private.txt").apply { writeText("android") }
            val dotfile = java.io.File(docs, ".secret.txt").apply { writeText("secret") }
            val rootFile = java.io.File(root, "at_root.txt").apply { writeText("root") }

            // Bare filename in Documents/ resolves cleanly when Files is showing Internal storage root.
            val rootState = FilesUiState(
                hasAllFilesAccess = true,
                section = FilesSection.BROWSE,
                rootPath = root.path,
                currentDirectoryPath = root.path,
                isHomeScreen = false,
            )
            val rootFrame = FilesScreenFrame(rootState, setOf("Files tools"))
            val resolvedDoc = resolveOpenTargetPath(root.path, rootState.currentDirectoryPath, "alpha_qa_demo_v1612.txt")
            assertEquals(uniqueDoc.path, resolvedDoc)

            val docEntry = sampleEntries.first().copy(id = "file:${uniqueDoc.path}", name = uniqueDoc.name, path = uniqueDoc.path)
            val identity = FilesEntryIdentity(8, 51, 5, 17, 4, 17, 4)
            val pinnedDoc = FilesReviewedEntry(uniqueDoc.path, docEntry, identity)
            val prepared = requireNotNull(
                FilesActionReview.prepare("id-d34", owner, rootFrame, "alpha_qa_demo_v1612.txt", null, 0, 100, pinnedDoc)
            )
            assertEquals(docEntry, prepared.entry)

            // Deeper subfolder file resolves only when browsing that subfolder, never from root.
            assertNull(resolveOpenTargetPath(root.path, root.path, "nested.txt"))
            assertEquals(nestedDoc.path, resolveOpenTargetPath(root.path, docsSub.path, "nested.txt"))
            val nestedEntry = docEntry.copy(id = "file:${nestedDoc.path}", name = nestedDoc.name, path = nestedDoc.path)
            val pinnedNested = FilesReviewedEntry(nestedDoc.path, nestedEntry, identity)
            assertNull(FilesActionReview.prepare("id-nested-root", owner, rootFrame, "nested.txt", null, 0, 100, pinnedNested))
            val subFrame = FilesScreenFrame(rootState.copy(currentDirectoryPath = docsSub.path), setOf("Files tools"))
            assertNotNull(FilesActionReview.prepare("id-nested-sub", owner, subFrame, "nested.txt", null, 0, 100, pinnedNested))
            val categoryFrame = FilesScreenFrame(
                rootState.copy(section = FilesSection.DOCUMENTS, currentDirectoryPath = docsSub.path),
                setOf("Files tools"),
            )
            assertNull(FilesActionReview.prepare("id-nested-cat", owner, categoryFrame, "nested.txt", null, 0, 100, pinnedNested))

            // Exact root match wins when file exists at root.
            assertEquals(rootFile.path, resolveOpenTargetPath(root.path, rootState.currentDirectoryPath, "at_root.txt"))

            // Ambiguous bare filename across two user folders fails closed at root or category views,
            // but resolves to the active folder's file when browsing that folder.
            assertNull(resolveOpenTargetPath(root.path, root.path, "dup.txt"))
            assertNull(resolveOpenTargetPath(root.path, null, "dup.txt"))
            assertEquals(ambiguousDocs.path, resolveOpenTargetPath(root.path, docs.path, "dup.txt"))
            assertEquals(ambiguousDown.path, resolveOpenTargetPath(root.path, download.path, "dup.txt"))

            // Multi-segment explicit paths NEVER fall back to another folder.
            assertEquals(uniqueDoc.path, resolveOpenTargetPath(root.path, root.path, "Documents/alpha_qa_demo_v1612.txt"))
            assertNull(resolveOpenTargetPath(root.path, root.path, "Download/alpha_qa_demo_v1612.txt"))
            assertNull(FilesActionReview.prepare("id-wrong-dir", owner, rootFrame, "Download/alpha_qa_demo_v1612.txt", null, 0, 100, pinnedDoc))

            // Hidden folders, Android/, dotfiles, symlinks (file or dir), and traversal fail closed.
            val symlinkTarget = java.io.File(root, "outside_link_target.txt").apply { writeText("target") }
            val symlinkInDocs = java.io.File(docs, "linked.txt")
            java.nio.file.Files.createSymbolicLink(symlinkInDocs.toPath(), symlinkTarget.toPath())
            val symlinkDir = java.io.File(root, "LinkedDocs")
            java.nio.file.Files.createSymbolicLink(symlinkDir.toPath(), docsSub.toPath())
            assertNull(resolveOpenTargetPath(root.path, root.path, "linked.txt"))
            assertNull(resolveOpenTargetPath(root.path, root.path, "nested.txt"))
            assertNull(resolveOpenTargetPath(root.path, symlinkDir.path, "nested.txt"))
            val symlinkAtRoot = java.io.File(root, "alpha_qa_demo_v1612.txt")
            java.nio.file.Files.createSymbolicLink(symlinkAtRoot.toPath(), uniqueDoc.toPath())
            assertNull(resolveOpenTargetPath(root.path, root.path, "alpha_qa_demo_v1612.txt"))
            symlinkAtRoot.delete()

            assertNull(resolveOpenTargetPath(root.path, root.path, "trashed.txt"))
            assertNull(resolveOpenTargetPath(root.path, root.path, "private.txt"))
            assertNull(resolveOpenTargetPath(root.path, root.path, ".secret.txt"))
            assertNull(resolveOpenTargetPath(root.path, root.path, "../alpha_qa_demo_v1612.txt"))
            val hiddenPin = FilesReviewedEntry(hiddenOnly.path, docEntry.copy(name = hiddenOnly.name, path = hiddenOnly.path), identity)
            val androidPin = FilesReviewedEntry(androidOnly.path, docEntry.copy(name = androidOnly.name, path = androidOnly.path), identity)
            val dotPin = FilesReviewedEntry(dotfile.path, docEntry.copy(name = dotfile.name, path = dotfile.path), identity)
            assertNull(FilesActionReview.prepare("id-hid", owner, rootFrame, "trashed.txt", null, 0, 100, hiddenPin))
            assertNull(FilesActionReview.prepare("id-and", owner, rootFrame, "private.txt", null, 0, 100, androidPin))
            assertNull(FilesActionReview.prepare("id-dot", owner, rootFrame, ".secret.txt", null, 0, 100, dotPin))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun scopedRequestsUseExactRouteAndNeverDiscloseATargetInTheReceipt() {
        val root = "/storage/emulated/0"
        fun parse(route: String, action: String) = FilesRequestedAction.parse(
            VerifiedAgentOpen("alpha://files/$route", "claim", 1, "nonce", """{"filesAction":"$action"}"""), root,
        )
        assertEquals(FilesRequestedAction.Open("$root/Documents/my file"), parse("open?path=Documents%2Fmy+file", "open"))
        for (invalid in listOf("open?shown=1", "open?path=../file", "open?path=%2Fetc", "open?path=x&shown=1", "other?path=y")) {
            assertNull(parse(invalid, "open"))
        }
        assertNull(parse("open?path=readme", "filter"))
        assertNull(parse("browse?folder=../outside", "filter"))
        assertNull(parse("browse?kind=anything", "filter"))
        val filter = parse("browse?folder=Documents&kind=pdf&q=tax", "filter") as FilesRequestedAction.Filter
        val store = FilesStore(FilesUiState(hasAllFilesAccess = true))
        store.applyFilter(filter)
        store.replaceEntries(sampleEntries + sampleEntries.first().copy(name = "tax.pdf", kind = FileKind.PDF))
        assertTrue(filter.matches(store.uiState.value))
        assertEquals("$root/Documents", store.uiState.value.currentDirectoryPath)
        assertEquals("tax", store.uiState.value.searchQuery)
        assertEquals(listOf("tax.pdf"), store.uiState.value.visibleEntries.map { it.name })
        assertFalse(FilesContextBuilder.fromState(store.uiState.value).toString().contains("tax"))
        assertEquals("""{"view":"files","action":"filter"}""", filesReceipt("filter"))
        store.closeFilter()
        assertFalse(filter.matches(store.uiState.value))
        assertNull(store.uiState.value.kindFilter)
    }

    @Test
    fun resolveFilesActionOwnerAwaitsInitialSessionWithinDeadlineAndFailsClosedOnTimeout() = runTest {
        val expected = owner(epoch = 7)
        var awaitCalls = 0
        assertEquals(expected, resolveFilesActionOwner({ expected }, { awaitCalls++; null }, remainingMs = 500L))
        assertEquals(0, awaitCalls)

        assertEquals(
            expected,
            resolveFilesActionOwner(
                current = { null },
                awaitOwner = {
                    awaitCalls++
                    delay(50L)
                    expected
                },
                remainingMs = 500L,
            ),
        )
        assertEquals(1, awaitCalls)

        assertNull(resolveFilesActionOwner({ null }, { awaitCalls++; expected }, remainingMs = 0L))
        assertNull(resolveFilesActionOwner({ null }, { awaitCalls++; expected }, remainingMs = 5_001L))
        assertEquals(1, awaitCalls)

        assertNull(
            resolveFilesActionOwner(
                current = { null },
                awaitOwner = {
                    delay(1_000L)
                    expected
                },
                remainingMs = 100L,
            ),
        )
    }
}
