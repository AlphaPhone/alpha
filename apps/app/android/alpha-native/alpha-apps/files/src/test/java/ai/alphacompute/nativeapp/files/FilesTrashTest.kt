package ai.alphacompute.nativeapp.files

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FilesTrashTest {
    private inline fun withTestVolume(block: (File) -> Unit) {
        val root = Files.createTempDirectory("files-trash").toFile()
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
