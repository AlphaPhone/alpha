// spec/app/files/change.md, "Story: Change my files"
package ai.alphacompute.nativeapp.files

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FilesTransferTest {
    @get:Rule val sandbox = TemporaryFolder()

    private val root get() = sandbox.root.canonicalFile
    private fun File.entry() = AndroidFilesRepository.fileToEntry(this)
    private fun transfer(
        files: List<FileEntry>,
        destination: File,
        move: Boolean = false,
        current: () -> Boolean = { true },
    ) = FilesTransfer.execute(
        root.path, files, destination.path, move, current,
        sameVolume = { Files.getFileStore(it) == Files.getFileStore(root.toPath()) },
        mediaMatches = { false },
    )

    @Test fun replacingTheDisplayedDestinationRetiresMoveCopyAndNewFolder() = runTest {
        val source = root.resolve("note").apply { writeText("keep") }
        val target = root.resolve("Target").apply { mkdir() }
        val displayed = FilesTransfer.folders(root.path, target.path)
        assertTrue(displayed.current())
        Files.move(target.toPath(), root.resolve("first").toPath())
        assertTrue(target.mkdir())
        assertFalse(displayed.current())
        for (move in listOf(false, true)) {
            val item = source.entry()
            val result = FilesTransfer.execute(
                root.path, listOf(item), displayed.path, move, current = { true },
                sameVolume = { true }, mediaMatches = { false }, destinationKey = displayed.key,
            )
            assertEquals(setOf(item.id), result.failed.keys)
            assertEquals("keep", source.readText())
            assertTrue(target.list().orEmpty().isEmpty())
        }
        assertTrue(AndroidFilesRepository.createFolder(displayed.path, "New", displayed::current).isFailure)
        assertFalse(target.resolve("New").exists())
    }

    @Test fun changingFoldersIndexesOnlyCommittedVisibleDestinations() {
        val target = root.resolve("Home").apply { mkdir() }
        val one = root.resolve("Park Plan.txt").apply { writeText("Park") }
        val two = root.resolve("Grocery List.txt").apply { writeText("Limes") }
        val hidden = root.resolve(".private").apply { writeText("Private") }
        val result = transfer(listOf(one.entry(), two.entry(), hidden.entry()), target, move = true)
        assertEquals(3, result.succeeded.size)
        assertEquals(setOf(target.resolve(one.name).path, target.resolve(two.name).path), result.pendingIndex)
        assertEquals("Private", target.resolve(hidden.name).readText())
        val keep = root.resolve("stay").apply { writeText("Keep") }
        assertTrue(transfer(listOf(keep.entry()), target, move = true, current = { false }).pendingIndex.isEmpty())
        assertEquals("Keep", keep.readText())
    }

    @Test fun copiesAndMovesMixedTreesWithoutOverwritingAndReportsEachItem() {
        val from = root.resolve("From").apply { mkdir() }
        val to = root.resolve("To").apply { mkdir() }
        val tree = from.resolve("Folder").apply { mkdir() }
        tree.resolve("empty").mkdir()
        val bytes = ByteArray(150_000) { (it % 251).toByte() }
        tree.resolve("inner").writeBytes(bytes)
        tree.resolve(".hidden").writeText("also copied")
        val note = from.resolve("note").apply { writeText("fixture") }
        val collision = from.resolve("collision").apply { writeText("source") }
        to.resolve("collision").writeText("keep")
        val items = listOf(tree.entry(), collision.entry(), note.entry())
        val copy = transfer(items, to)
        assertEquals(setOf(items[0].id, items[2].id), copy.succeeded)
        assertEquals(setOf(items[1].id), copy.failed.keys)
        assertTrue(copy.uncertain.isEmpty())
        assertEquals(setOf(to.resolve("Folder/inner").path, to.resolve("note").path), copy.pendingIndex)
        assertTrue(tree.resolve("inner").readBytes().contentEquals(bytes))
        assertTrue(to.resolve("Folder/inner").readBytes().contentEquals(bytes))
        assertEquals("also copied", to.resolve("Folder/.hidden").readText())
        assertTrue(to.resolve("Folder/empty").isDirectory)
        assertEquals("fixture", to.resolve("note").readText())
        val moved = root.resolve("Moved").apply { mkdir() }
        moved.resolve("collision").writeText("do not replace")
        val result = transfer(items, moved, move = true)
        assertEquals(setOf(moved.resolve("Folder/inner").path, moved.resolve("note").path), result.pendingIndex)
        assertEquals(copy.succeeded, result.succeeded)
        assertEquals(copy.failed.keys, result.failed.keys)
        assertTrue(result.uncertain.isEmpty())
        assertFalse(tree.exists())
        assertFalse(note.exists())
        assertEquals("source", collision.readText())
        assertEquals("keep", to.resolve("collision").readText())
        assertEquals("do not replace", moved.resolve("collision").readText())
        assertTrue(moved.resolve("Folder/inner").readBytes().contentEquals(bytes))
        assertEquals("fixture", moved.resolve("note").readText())
    }

    @Test fun rejectsSelfDescendantSamePlaceStaleEntryAndUnknownProvider() {
        val source = root.resolve("A").apply { mkdir() }
        val child = source.resolve("B").apply { mkdir() }
        val folder = source.entry()
        for (target in listOf(root, source, child)) {
            for (move in listOf(false, true)) assertEquals(setOf(folder.id), transfer(listOf(folder), target, move).failed.keys)
        }
        val original = source.resolve("note").apply { writeText("old") }
        val stale = original.entry()
        original.writeText("replacement")
        val changed = stale.copy(id = "ms:fixture", uriString = "content://media/fixture", isMediaStore = true)
        for (item in listOf(stale, changed, original.entry().copy(name = "../other"))) {
            assertEquals(setOf(item.id), transfer(listOf(item), child, move = true).failed.keys)
        }
        assertTrue(child.list().orEmpty().isEmpty())
        assertEquals("replacement", original.readText())
    }

    // spec/app/files/destination.md, "Story: Choose a destination"
    @Test fun pickerAndOperationsRejectEscapesAndSymlinksEvenInsideAFolder() = runTest {
        val first = root.resolve("Source").apply { mkdir() }
        val target = root.resolve("Target").apply { mkdir() }
        val other = root.resolve("note").apply { writeText("preserve") }
        Files.createSymbolicLink(root.resolve("alias").toPath(), target.toPath())
        Files.createSymbolicLink(first.resolve("link").toPath(), other.toPath())
        assertEquals(listOf("Source", "Target"), FilesTransfer.folders(root.path, root.path).folders.map { it.name })
        for (folder in listOf(root.resolve("alias"), root.parentFile, root.resolve("Source/../Target"))) {
            assertTrue(runCatching { FilesTransfer.folders(root.path, folder.path) }.exceptionOrNull() is IOException)
            assertTrue(transfer(listOf(other.entry()), folder).succeeded.isEmpty())
        }
        for (move in listOf(false, true)) {
            assertEquals(1, transfer(listOf(first.entry()), target, move).failed.size)
            assertTrue(target.list().orEmpty().isEmpty())
            assertTrue(first.isDirectory)
        }
        assertEquals("preserve", other.readText())
        Files.delete(first.resolve("link").toPath())
        Files.delete(root.resolve("alias").toPath())
    }

    @Test fun retiredCopyCleansOnlyItsOwnStagingAndNeverDeletesTheSource() {
        val file = root.resolve("source.bin").apply { writeBytes(ByteArray(192_000) { 55 }) }
        val target = root.resolve("Target").apply { mkdir() }
        val other = target.resolve("existing").apply { writeText("preserve") }
        val result = transfer(listOf(file.entry()), target, current = {
            target.listFiles().orEmpty().none { it.name.startsWith(".alpha-copy-") && it.listFiles().orEmpty().isNotEmpty() }
        })
        assertEquals(setOf(file.entry().id), result.failed.keys)
        assertTrue(result.succeeded.isEmpty())
        assertTrue(result.uncertain.isEmpty())
        assertEquals(listOf(other), target.listFiles().orEmpty().toList())
        assertEquals("preserve", other.readText())
        assertEquals(192_000L, file.length())
    }
}
