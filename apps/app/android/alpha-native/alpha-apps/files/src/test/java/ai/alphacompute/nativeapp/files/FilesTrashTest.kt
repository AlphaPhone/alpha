package ai.alphacompute.nativeapp.files

import android.provider.MediaStore.Files.FileColumns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
        val row = FilesTrashRow(id, generation, path, 12, 5, FileColumns.MEDIA_TYPE_DOCUMENT, download = true)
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

    // spec/app/files/trash.md, "Only items the phone confirmed are reported done, and only items the job asked about"
    @Test
    fun anApprovalAloneDoesNotProveThatAllRequestedItemsAreVisibleInTrash() {
        fun trashed(item: FileEntry, id: Long): FileEntry {
            val uri = "content://media/external/file/$id"
            return item.copy(
                id = "ms-trash:$uri", uriString = uri, isMediaStore = true,
                path = "$root/Download/.trashed-100-${item.name}",
            )
        }
        val receipt = review()
        val one = trashed(first, 1)
        val two = trashed(second, 2)
        val both = listOf(two, one)
        assertFalse(receipt.visibleInTrash("v1", both))
        assertTrue(receipt.claim(review()))
        assertFalse(receipt.visibleInTrash("v1", listOf(one)))
        assertFalse(receipt.visibleInTrash("v1", listOf(one, two.copy(path = "$root/Documents/second.pdf"))))
        assertFalse(receipt.visibleInTrash("v1", listOf(one, trashed(second, 3))))
        assertFalse(receipt.visibleInTrash("v2", both))
        assertTrue(receipt.visibleInTrash("v1", both))
    }
}
