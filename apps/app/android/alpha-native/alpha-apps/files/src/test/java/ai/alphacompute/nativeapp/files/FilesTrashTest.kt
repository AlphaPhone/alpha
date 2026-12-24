package ai.alphacompute.nativeapp.files

import android.provider.MediaStore.Files.FileColumns
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FilesTrashTest {
    private val root = "/storage/emulated/0"
    private fun file(name: String) = FileEntry(
        id = "file:$root/Download/$name", name = name, path = "$root/Download/$name", uriString = null,
        isDirectory = false, sizeBytes = 12, lastModifiedMs = 5_123, mimeType = "text/plain",
    )
    private val first = file("first.txt")
    private val second = file("second.pdf").copy(mimeType = "application/pdf", kind = FileKind.PDF)
    private val shown = FilesUiState(
        section = FilesSection.DOWNLOADS, rootPath = root, hasAllFilesAccess = true, isHomeScreen = false,
        entries = listOf(first, second), selection = setOf(first, second), selectionOperation = FilesSelectionOperation.DELETE,
    )

    private fun target(item: FileEntry, id: Long, inode: Long = id, generation: Long = 3): FilesTrashTarget {
        val path = requireNotNull(item.path)
        val file = FilesReviewedEntry(path, item, FilesEntryIdentity(1, inode, 12, 5, 123, 5, 123))
        val row = FilesTrashRow(id, generation, path, 12, 5, FileColumns.MEDIA_TYPE_DOCUMENT, download = true, added = 1)
        return FilesTrashTarget(item, file, row)
    }

    private fun review(other: FilesTrashTarget = target(second, 2), state: FilesUiState = shown, version: String = "v1") =
        FilesTrashReview(state, version, listOf(target(first, 1), other))

    // spec/app/files/index.md, "Deleting shows what goes to the Trash, and only a confirmation of the selection as shown hands it over"
    @Test
    fun onlyCurrentVisibleRowsFromAnEligibleOwnerSelectionCanBeReviewed() {
        assertEquals(shown.entries, shown.trashSelection())
        assertEquals(shown.entries, shown.copy(selectionOperation = null).trashSelection())
        assertNull(shown.copy(selectionOperation = FilesSelectionOperation.COPY).trashSelection())
        assertNull(shown.copy(selectionOperation = FilesSelectionOperation.MOVE).trashSelection())
        assertNull(shown.copy(selection = emptySet()).trashSelection())
        assertNull(shown.copy(selection = setOf(first.copy())).trashSelection())
        assertNull(shown.copy(searchQuery = "first").trashSelection())
        assertNull(shown.copy(section = FilesSection.TRASH).trashSelection())
        assertNull(shown.copy(isOpenDocumentMode = true).trashSelection())
        assertNull(shown.copy(nameDraft = NewFolderDraft()).trashSelection())
        assertNull(shown.copy(nameDraft = RenameDraft(first, RenameListing(shown))).trashSelection())
        assertNull(shown.copy(hasAllFilesAccess = false, mediaSections = setOf(shown.section)).trashSelection())
        assertNull(shown.copy(listing = FilesListing.LOADING).trashSelection())
        assertFalse(review().matches(shown.copy()))
    }

    @Test
    fun detailsAndPreviewOnlyReviewTheVisibleItemWithoutASecondSelection() {
        val detail = shown.copy(selection = null, selectionOperation = null, deleteTarget = first)
        val preview = detail.copy(previewState = QuickPreviewState.Error(first, "Preview unavailable"))
        for (state in listOf(detail, preview, detail.copy(selection = setOf(first)))) {
            assertTrue(state.reviewingTrash)
            assertEquals(listOf(first), state.trashSelection())
            assertTrue(FilesTrashReview(state, "v1", listOf(target(first, 1))).matches(state))
            assertNull(state.copy(deleteTarget = second.copy()).trashSelection())
            assertNull(state.copy(selection = setOf(first, second)).trashSelection())
            assertNull(state.copy(selectionOperation = FilesSelectionOperation.DELETE).trashSelection())
        }
        assertNull(preview.copy(deleteTarget = second).trashSelection())
        assertFalse(detail.copy(section = FilesSection.TRASH).reviewingTrash)
        assertNull(detail.copy(section = FilesSection.TRASH).trashSelection())
    }

    // spec/app/files/destination.md, "Story: Choose a destination"
    @Test
    fun theOpenPickerOwnsItsSnapshotAcrossRefreshAndDoesNotTouchTheNextSelection() {
        val store = FilesStore(shown.copy(selectionOperation = null))
        for (action in listOf(FilesSelectionOperation.COPY, FilesSelectionOperation.MOVE)) {
            val original = store.uiState.value
            assertFalse(store.startSelectionOperation(original.copy(), action))
            assertTrue(store.startSelectionOperation(original, action))
            val active = store.uiState.value
            assertTrue(active.hasOwnerDialog)
            assertFalse(store.cancelSelection())
            assertFalse(store.toggleSelection(first))
            assertFalse(store.startSelectionOperation(active, action))
            store.applyHomeOverview(FilesHomeOverview(trashCount = 2))
            assertTrue(active === store.uiState.value)
            store.closeSelectionOperation(active)
            assertEquals(original, store.uiState.value)
            store.closeSelectionOperation(active, "late")
            store.dismissTrash(shown, "late")
            assertEquals(original, store.uiState.value)
        }
        val current = store.uiState.value
        assertTrue(store.startSelectionOperation(current, FilesSelectionOperation.MOVE))
        store.leaveSelection()
        assertNull(store.uiState.value.selectionOperation)
        assertNull(store.uiState.value.selection)
        val replacement = first.copy(canWrite = false)
        val readOnly = current.copy(entries = listOf(replacement), selection = setOf(replacement))
        assertFalse(FilesStore(readOnly).startSelectionOperation(readOnly, FilesSelectionOperation.MOVE))
        assertTrue(FilesStore(readOnly).startSelectionOperation(readOnly, FilesSelectionOperation.COPY))
    }

    @Test
    fun downloadsAndDocumentsRequireAnIndexedChangeAndMediaUsesTheOwnerPrompt() {
        val row = target(first, 1).row
        assertFalse(row.supportsMediaPrompt)
        assertFalse(row.copy(download = false).supportsMediaPrompt)
        for (type in listOf(FileColumns.MEDIA_TYPE_IMAGE, FileColumns.MEDIA_TYPE_VIDEO, FileColumns.MEDIA_TYPE_AUDIO)) {
            assertTrue(row.copy(mediaType = type).supportsMediaPrompt)
        }
    }

    @Test
    fun aSingleUnsupportedItemRejectsTheWholeSelection() {
        for (bad in listOf(
            second.copy(isDirectory = true),
            second.copy(path = "/storage/emulated/10/Download/second.pdf"),
            file("../second.pdf"),
            file(".trashed-100-second.pdf"),
            second.copy(uriString = "content://other/2"),
            first.copy(id = "ms:content://media/external/file/1", uriString = "content://media/external/file/1", isMediaStore = true),
        )) {
            assertNull(shown.copy(entries = listOf(first, bad), selection = setOf(first, bad)).trashSelection())
        }
    }

    @Test
    fun aLocalPathOrMediaRowMustMatchTheIndexedFileAndItsCollection() {
        val (file, row) = target(second, 2).let { it.file to it.row }
        assertTrue(row.matches(second, file))
        assertFalse(row.copy(path = first.path!!).matches(second, file))
        assertFalse(row.copy(bytes = 13).matches(second, file))
        assertFalse(row.copy(modifiedSeconds = 6).matches(second, file))
        fun media(suffix: String): FileEntry {
            val uri = "content://media/external/$suffix"
            return second.copy(id = "ms:$uri", uriString = uri, isMediaStore = true, lastModifiedMs = 5_000)
        }
        assertTrue(row.matches(media("file/2"), file))
        assertTrue(row.matches(media("downloads/2"), file))
        assertFalse(row.copy(download = false).matches(media("downloads/2"), file))
        assertFalse(row.matches(media("images/media/2"), file))
        assertTrue(row.copy(mediaType = FileColumns.MEDIA_TYPE_IMAGE).matches(media("images/media/2"), file))
        assertFalse(row.matches(media("file/3"), file))
        assertFalse(row.matches(media("file/2?other=1"), file))
    }

    // spec/app/files/index.md, "A delete confirmation that still counts shows a selection"
    @Test
    fun replacementOrRebindingAfterReviewCannotProduceAConsentRequestAndConfirmationIsOneShot() {
        assertFalse(review().claim(review(target(second, 2, inode = 100))))
        assertFalse(review().claim(review(target(second, 2, generation = 4))))
        assertFalse(review().claim(review(target(second, 3))))
        assertFalse(review().claim(review(version = "v2")))
        assertFalse(review().claim(review(state = shown.copy())))
        val confirmed = review()
        assertTrue(confirmed.claim(review()))
        assertFalse(confirmed.claim(review()))
    }

    private fun trashed(row: FilesTrashRow): FilesTrashRow = row.copy(
        path = "$root/Download/.trashed-100-${row.path.substringAfterLast('/')}",
        generation = row.generation + 1,
        trashed = true,
    )

    private fun trashEntry(row: FilesTrashRow): FileEntry {
        val uri = "content://media/external_primary/file/${row.id}"
        return first.copy(
            id = "ms-trash:$uri@${row.added}:${row.generation}", uriString = uri,
            path = row.path, isMediaStore = true, lastModifiedMs = row.modifiedSeconds * 1000,
        )
    }

    private fun manage(
        action: FilesTrashAction,
        row: FilesTrashRow = trashed(target(first, 1).row),
        state: FilesUiState? = null,
    ): FilesTrashReview {
        val item = state?.deleteTarget ?: trashEntry(row)
        val frozen = state ?: shown.copy(
            section = FilesSection.TRASH, selectionOperation = null, selection = null,
            entries = listOf(item), deleteTarget = item, trashAction = action,
        )
        return FilesTrashReview(frozen, "v1", listOf(FilesTrashTarget(item, target(item, row.id).file, row)), action)
    }

    // spec/app/files/trash.md, "Only items the phone confirmed are reported done, and only items the job asked about"
    @Test
    @Config(sdk = [29])
    fun androidTenCannotSubmitOrResumeATrashWrite() = runTest {
        val context = RuntimeEnvironment.getApplication()
        for (action in FilesTrashAction.entries) {
            val review = if (action == FilesTrashAction.TRASH) review() else manage(action)
            assertFalse(FilesTrashActions.eligible(review.shown))
            assertFalse(FilesTrashActions.verified(context, review))
            assertNull(FilesTrashActions.prepare(context, review.shown, action) { true })
            assertNull(FilesTrashActions.submit(context, review) { true })
            assertFalse(FilesTrashActions.finishConsent(context, review) { true })
        }
    }

    // spec/app/files/trash.md, "Only items the phone confirmed are reported done, and only items the job asked about"
    @Test
    fun aPauseRetainsThePickerButStoppingOrRevokingAccessRetiresEveryConfirmation() {
        val model = FilesStore(shown.copy(selectionOperation = FilesSelectionOperation.MOVE))
        val open = model.uiState.value
        assertTrue(open.retainSelectionOnResume)
        model.setStorageSummary(StorageSummary(1000, 600))
        assertTrue(open === model.uiState.value)
        model.leaveSelection()
        assertFalse(model.uiState.value.retainSelectionOnResume)
        val trash = manage(FilesTrashAction.ERASE)
        val target = requireNotNull(trash.shown.deleteTarget)
        val store = FilesStore(trash.shown.copy(deleteTarget = null, trashAction = FilesTrashAction.TRASH))
        store.openInfo(target)
        store.openRestoreDialog(target.copy())
        assertNull(store.uiState.value.deleteTarget)
        store.openRestoreDialog(target)
        assertEquals(FilesTrashAction.RESTORE, store.uiState.value.trashAction)
        assertTrue(store.uiState.value.retainSelectionOnResume)
        store.closeDeleteDialog()
        store.setStatusMessage("Moved to Trash", target.id)
        assertEquals(target.id, store.uiState.value.undoTrashId)
        store.openInfo(target)
        assertNull(store.uiState.value.undoTrashId)
        store.setStatusMessage("Moved to Trash", target.id)
        store.openDeleteDialog(target)
        val reviewed = store.uiState.value
        store.setStatusMessage(null)
        assertTrue(reviewed === store.uiState.value)
        assertNull(reviewed.undoTrashId)
        assertEquals(FilesTrashAction.ERASE, store.uiState.value.trashAction)
        store.leaveSelection()
        assertNull(store.uiState.value.deleteTarget)
        assertEquals(FilesTrashAction.TRASH, store.uiState.value.trashAction)
        store.openInfo(target)
        store.openRestoreDialog(target)
        assertTrue(store.setPermissions(false, emptySet(), reselected = false))
        assertFalse(store.uiState.value.retainSelectionOnResume)
        assertNull(store.uiState.value.deleteTarget)
    }

    // spec/app/files/trash.md, "Only items the phone confirmed are reported done, and only items the job asked about"
    @Test
    fun verificationBindsOnlyTheRequestedIdsRegardlessOfOtherTrashRows() {
        val receipt = review()
        val one = trashed(receipt.targets[0].row)
        val two = trashed(receipt.targets[1].row)
        val both = listOf(two, one)
        assertFalse(receipt.verifiedRows("v1", both))
        assertTrue(receipt.claim(review()))
        assertFalse(receipt.verifiedRows("v1", listOf(one)))
        assertFalse(receipt.verifiedRows("v1", listOf(one, one)))
        val duplicate = FilesTrashTarget(second, receipt.targets[1].file, receipt.targets[0].row)
        val repeated = review(duplicate)
        assertTrue(repeated.claim(review(duplicate)))
        assertFalse(repeated.verifiedRows("v1", both))
        assertFalse(receipt.verifiedRows("v1", listOf(one, two.copy(path = "$root/Documents/.trashed-100-second.pdf"))))
        assertFalse(receipt.verifiedRows("v1", listOf(one, two.copy(id = 3))))
        assertFalse(receipt.verifiedRows("v1", listOf(one, two.copy(added = 4))))
        assertFalse(receipt.verifiedRows("v1", listOf(one, two.copy(trashed = false))))
        assertFalse(receipt.verifiedRows("v1", listOf(one, two.copy(generation = 3))))
        assertFalse(receipt.verifiedRows("v2", both))
        val ids = FilesTrashActions.requestedIds(listOf(1L, 2L))!!.toList()
        val unrelated = (3L..1003L).map { one.copy(id = it) }
        assertTrue(receipt.verifiedRows("v1", (unrelated + both).filter { it.id.toString() in ids }))
        assertNull(FilesTrashActions.requestedIds(emptyList()))
        assertNull(FilesTrashActions.requestedIds(listOf(0L)))
        assertNull(FilesTrashActions.requestedIds(listOf(1L, 1L)))
        assertNull(FilesTrashActions.requestedIds((1L..201L).toList()))
    }

    // spec/app/files/trash.md, "Confirming erases exactly the entries shown"
    @Test
    fun eraseRequiresCurrentIndexedPrimaryItemAndOneSuccessfulConditionalWrite() {
        val confirmed = manage(FilesTrashAction.ERASE)
        for (draft in listOf(NewFolderDraft(), RenameDraft(first, null))) {
            val blocked = confirmed.shown.copy(nameDraft = draft)
            assertFalse(manage(FilesTrashAction.ERASE, state = blocked).matches(blocked))
        }
        val row = confirmed.targets.single().row
        val item = confirmed.entries.single()
        assertTrue(confirmed.matches(confirmed.shown))
        assertTrue(row.matchesTrash(item, root))
        assertFalse(row.copy(generation = 99).matchesTrash(item, root))
        assertFalse(row.copy(trashed = false).matchesTrash(item, root))
        assertFalse(row.matchesTrash(item.copy(path = first.path), root))
        assertFalse(row.matchesTrash(item.copy(name = "../escape"), root))
        assertFalse(row.matchesTrash(item, "/storage/emulated/10"))
        for (uri in listOf("content://media/external/file/1", "content://media/external_primary/file/1?extra=1",
            "content://other/external_primary/file/1", "content://media/external_primary/downloads/1")) {
            assertFalse(FilesTrashActions.canManage(item.copy(id = "ms-trash:$uri@1:4", uriString = uri)))
        }
        assertFalse(FilesTrashActions.canManage(first))
        assertFalse(FilesTrashActions.canManage(item.copy(isDirectory = true)))
        assertFalse(confirmed.claim(manage(FilesTrashAction.RESTORE, state = confirmed.shown)))
        assertFalse(confirmed.claim(manage(FilesTrashAction.ERASE, state = confirmed.shown.copy())))
        assertFalse(confirmed.recordWrite(1))
        assertTrue(confirmed.claim(manage(FilesTrashAction.ERASE, state = confirmed.shown)))
        assertFalse(confirmed.recordWrite(0))
        assertFalse(confirmed.verifiedRows("v1", emptyList()))
        assertTrue(confirmed.recordWrite(1))
        assertFalse(confirmed.recordWrite(1))
        assertFalse(confirmed.verifiedRows("v1", listOf(row.copy(trashed = false))))
        assertFalse(confirmed.verifiedRows("v2", emptyList()))
        assertTrue(confirmed.verifiedRows("v1", emptyList()))
    }

    @Test
    fun mediaGrantDoesNotAuthorizeAnItemThatChangedOrWasRestoredDuringThePrompt() {
        val media = trashed(target(first, 1).row.copy(mediaType = FileColumns.MEDIA_TYPE_IMAGE))
        for (replacement in listOf(media.copy(generation = 5), media.copy(added = 3), media.copy(trashed = false))) {
            val before = manage(FilesTrashAction.ERASE, media)
            val same = manage(FilesTrashAction.ERASE, media, before.shown)
            assertTrue(before.claim(same))
            assertTrue(before.awaitGrant())
            assertFalse(before.claimGranted(manage(FilesTrashAction.ERASE, replacement, before.shown)))
            assertFalse(before.claimGranted(same))
        }
    }

    // spec/app/files/trash.md, "The owner restores a listed item before its time, from a list read since the last job"
    @Test
    fun restoreRequiresOriginalVacantPathAndTheSameIndexedRowAfterwards() {
        val restore = manage(FilesTrashAction.RESTORE)
        val before = restore.targets.single().row
        assertEquals(first.path, before.original(root))
        assertNull(before.copy(path = "$root/../.trashed-100-first.txt").original(root))
        assertNull(before.copy(path = "$root/.trashed-100-..").original(root))
        assertTrue(restore.claim(manage(FilesTrashAction.RESTORE, state = restore.shown)))
        val after = target(first, 1).row.copy(generation = 5)
        assertFalse(restore.verifiedRows("v1", listOf(after)))
        assertTrue(restore.recordWrite(1))
        assertTrue(restore.verifiedRows("v1", listOf(after)))
        assertFalse(restore.verifiedRows("v1", listOf(after.copy(path = "$root/Download/first (1).txt"))))
        assertFalse(restore.verifiedRows("v1", listOf(before)))
        assertFalse(restore.verifiedRows("v1", listOf(after.copy(added = 4))))
        val directory = java.nio.file.Files.createTempDirectory("files-trash").toRealPath().toFile()
        val occupied = directory.resolve("first.txt")
        try {
            assertTrue(FilesTrashActions.vacant(occupied))
            occupied.writeText("existing fixture")
            assertFalse(FilesTrashActions.vacant(occupied))
            assertEquals("existing fixture", occupied.readText())
        } finally {
            occupied.delete()
            directory.delete()
        }
    }

    // spec/app/files/trash.md, "Story: Delete into the Trash"; spec/app/files/trash.md, "Story: Bring something back"
    @Test
    fun movedSelectionReturnsOnceToItsVerifiedDestinationAcrossReopen() = withTestVolume { root ->
        val destination = root.resolve("Documents").apply { mkdir() }
        val files = listOf("Map.txt", "List.txt").map { name -> root.resolve(name).apply { writeText(name) } }
        val moved = FilesTransfer.execute(
            root.path, files.map(AndroidFilesRepository::fileToEntry), destination.path, move = true,
            current = { true }, sameVolume = { true }, mediaMatches = { false },
        )
        val expected = files.map { destination.resolve(it.name) }
        assertEquals(expected.map { it.path }.toSet(), moved.pendingIndex)
        assertTrue(files.none { it.exists() })
        val bin = FilesTrash(listOf(root))
        val entries = AndroidFilesRepository.listDirectory(destination)
        val approved = entries.map(bin::review)
        assertTrue(runCatching { bin.moveReviewed(entries, approved, 100) { false } }.isFailure)
        assertTrue(expected.all { it.exists() })
        val marks = bin.moveReviewed(entries, approved, 101) { true }.toSet()
        assertEquals(2, marks.size)
        assertTrue(expected.none { it.exists() })
        val reopened = FilesTrash(listOf(root))
        val listing = reopened.list(102)
        assertEquals(marks, listing.map { it.id }.toSet())
        assertEquals(2, reopened.finish(listing, marks, false, 103).restored.size)
        assertTrue(runCatching { reopened.finish(listing, marks, false, 104) }.isFailure)
        assertTrue(reopened.list(105).isEmpty())
        assertEquals(expected.map { it.name }, expected.map { it.readText() })
    }

    // spec/app/files/index.md, "Deleting shows what goes to the Trash, and only a confirmation of the selection as shown hands it over"
    @Test
    fun oneChangedItemRejectsTheEntireReviewedSelectionBeforeAnyMove() = withTestVolume { root ->
        val bin = FilesTrash(listOf(root))
        for (name in listOf("one", "two")) root.resolve(name).writeText(name)
        val entries = AndroidFilesRepository.listDirectory(root)
        val reviewed = entries.map(bin::review)
        root.resolve(entries.last().name).writeText("replacement")
        assertTrue(runCatching { bin.moveReviewed(entries, reviewed, 100) { true } }.isFailure)
        assertTrue(entries.all { root.resolve(it.name).exists() })
        assertTrue(bin.list(101).isEmpty())
    }

    // spec/app/files/trash.md, "Confirming erases exactly the entries shown"
    @Test
    fun androidTrashNeverJoinsJournalErasureOrReusesItsConfirmation() = withTestVolume { root ->
        root.resolve("receipt").writeText("keep")
        val bin = FilesTrash(listOf(root))
        val mark = bin.move(bin.review(AndroidFilesRepository.listDirectory(root).single()), 100)
        val media = trashEntry(trashed(target(first, 1).row))
        val listing = bin.list(101)
        val store = FilesStore(FilesUiState(
            hasAllFilesAccess = true, isHomeScreen = false, section = FilesSection.TRASH,
            entries = listing + media,
        ))
        store.markTrash(store.uiState.value, setOf(mark, media.id))
        assertTrue(store.uiState.value.trashMarked.isEmpty())
        store.markTrash(store.uiState.value, setOf(mark))
        store.reviewErase(store.uiState.value, true)
        val prompt = store.uiState.value
        assertTrue(prompt.reviewingErase && prompt.hasOwnerDialog)
        store.replaceEntries(listing + media)
        store.reviewErase(prompt, true)
        assertFalse(store.uiState.value.reviewingErase)
        assertTrue(store.uiState.value.trashMarked.isEmpty())
        assertTrue(runCatching { bin.finish(listing, setOf(media.id), true, 102) }.isFailure)
        assertEquals(mark, bin.list(103).single().id)
    }

    private inline fun withTestVolume(block: (File) -> Unit) {
        val root = Files.createTempDirectory("files-trash").toRealPath().toFile()
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    // spec/app/files/trash.md, "Story: Delete into the Trash"
    // spec/app/files/trash.md, "Story: Bring something back"
    @Test
    fun trashUsesTheSameJournalAfterReopeningAndRestoresBothNames() = withTestVolume { root ->
        val ordinary = root.resolve("Trash").apply { mkdir() }
        val original = ordinary.resolve("letter.txt").apply { writeText("original") }
        val trash = FilesTrash(listOf(root))
        assertTrue(trash.list(100).isEmpty())
        assertFalse(root.resolve(".Trash-alpha").exists())
        val review = trash.review(AndroidFilesRepository.listDirectory(ordinary).single())
        val mark = trash.move(review, 100)
        assertFalse(original.exists())
        original.writeText("new")
        val reopened = FilesTrash(listOf(root))
        val listed = reopened.list(101)
        assertEquals(mark, listed.single().id)
        assertNull(listed.single().path)
        assertEquals("letter.txt", listed.single().name)
        assertEquals(ordinary.path, listed.single().trashOrigin)
        val restored = reopened.finish(null, setOf(mark), erase = false, now = 102)
        assertEquals(listOf("letter (1).txt"), restored.restored)
        assertEquals("original", ordinary.resolve("letter (1).txt").readText())
        assertEquals("new", original.readText())
        assertTrue(reopened.list(103).isEmpty())
    }

    // spec/app/files/trash.md, "Story: Erase for good"
    @Test
    fun changedListingVoidsEraseAndOnlyTheNamedVolumeAndMarkAreErased() = withTestVolume { root ->
        val volumes = listOf("primary", "card").map { root.resolve(it).apply { mkdir() } }
        val trash = FilesTrash(volumes)
        fun put(volume: File): String {
            val folder = volume.resolve("archive").apply { mkdir() }
            folder.resolve("receipt").writeText(volume.name)
            return trash.move(trash.review(AndroidFilesRepository.listDirectory(volume).single()), 200)
        }
        val first = put(volumes.first())
        val stale = trash.list(201)
        val second = put(volumes.last())
        assertTrue(runCatching { trash.finish(stale, setOf(first), true, 202) }.isFailure)
        val shown = trash.list(202)
        assertEquals(2, shown.size)
        assertEquals(1, trash.finish(shown, setOf(second), true, 203).erased)
        val left = trash.list(204)
        assertEquals(first, left.single().id)
        assertEquals(listOf("archive"), trash.finish(left, setOf(first), false, 205).restored)
        assertEquals("primary", volumes.first().resolve("archive/receipt").readText())
        assertFalse(volumes.last().resolve("archive").exists())
    }

    // spec/app/files/trash.md, "Story: Delete into the Trash"
    @Test
    fun changedFileAndOutsidePathCannotBeBinnedAndExpiryStartsAtDeletion() = withTestVolume { root ->
        val file = root.resolve("note").apply { writeText("first") }
        val trash = FilesTrash(listOf(root))
        fun row() = AndroidFilesRepository.listDirectory(root).single()
        val review = trash.review(row())
        file.writeText("changed")
        assertTrue(runCatching { trash.move(review, 100) }.isFailure)
        assertEquals("changed", file.readText())
        assertTrue(runCatching { trash.review(row().copy(path = root.resolve("../note").path)) }.isFailure)
        trash.move(trash.review(row()), 100)
        assertEquals(1, trash.list(100 + 30 * DAY_MS - 1).size)
        assertTrue(trash.list(100 + 30 * DAY_MS).isEmpty())
    }

    // spec/app/files/trash.md, "Story: Erase for good"
    @Test
    fun refreshFilterAndRestartCancelPendingEraseAndAnOldConfirmationCannotReopenIt() {
        val item = FileEntry("mark", "note.txt", null, null, false, 1, 100, "text/plain", canWrite = false, trashOrigin = "Documents")
        val listing = FilesUiState(
            hasAllFilesAccess = true, isHomeScreen = false, section = FilesSection.TRASH, entries = listOf(item),
        )
        val store = FilesStore(listing)
        fun markAndReview(): FilesUiState {
            store.markTrash(store.uiState.value, setOf(item.id))
            store.reviewErase(store.uiState.value, true)
            return store.uiState.value.also { assertTrue(it.reviewingErase && it.hasOwnerDialog) }
        }
        val old = markAndReview()
        assertFalse(requireNotNull(old.browsingPlace()).reviewingErase)
        store.setLoading(true)
        store.replaceEntries(listOf(item))
        store.reviewErase(old, true)
        assertFalse(store.uiState.value.reviewingErase)
        assertTrue(store.uiState.value.trashMarked.isEmpty())
        markAndReview()
        store.updateSearch("different")
        assertFalse(store.uiState.value.reviewingErase)
        assertTrue(store.uiState.value.trashMarked.isEmpty())
    }
}
