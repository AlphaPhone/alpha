package ai.alphacompute.nativeapp.files

import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FilesRenameTest {
    @get:Rule val sandbox = TemporaryFolder()

    // spec/app/files/preview.md, "Rename, Move to and Move to Trash act on the storage-backed preview still showing"
    @Test fun ownerConfirmationCannotRenameAReplacementAtTheReviewedPath() = runTest {
        val context = RuntimeEnvironment.getApplication()
        for (suffix in listOf("pdf", "png")) {
            val source = sandbox.newFile("plan.$suffix").apply { writeText("original") }
            val shown = AndroidFilesRepository.fileToEntry(source).copy(
                previewIdentity = FilesEntryIdentity(1, 2, 8, 3, 4, 5, 6),
            )
            val target = sandbox.root.resolve("renamed.$suffix")
            Files.move(source.toPath(), sandbox.root.resolve("prior.$suffix").toPath())
            source.writeText("replaced")
            assertTrue(source.setLastModified(shown.lastModifiedMs))
            val result = AndroidFilesRepository.renameEntry(context, shown, target.name)
            assertTrue(result.exceptionOrNull() is FilesPreviewChanged)
            assertEquals("replaced", source.readText())
            assertFalse(target.exists())
        }
    }

    // spec/app/files/index.md, "Story: Change my files"
    @Test fun unchangedLocalFileCanBeRenamedAndReturnsTheCurrentEntry() = runTest {
        val source = sandbox.newFile("plan.pdf").apply { writeText("original") }
        val shown = AndroidFilesRepository.fileToEntry(source)
        val target = sandbox.root.resolve("renamed.pdf")
        val result = AndroidFilesRepository.renameEntry(RuntimeEnvironment.getApplication(), shown, target.name)
        assertEquals(AndroidFilesRepository.fileToEntry(target), result.getOrThrow())
        assertEquals("original", target.readText())
        assertFalse(source.exists())
        sandbox.newFile("other.pdf").writeText("other")
        assertTrue(AndroidFilesRepository.renameEntry(RuntimeEnvironment.getApplication(), result.getOrThrow(), "other.pdf").isFailure)
        assertEquals("other", sandbox.root.resolve("other.pdf").readText())
        val recased = AndroidFilesRepository.renameEntry(RuntimeEnvironment.getApplication(), result.getOrThrow(), "Renamed.pdf")
        assertEquals("Renamed.pdf", recased.getOrThrow().name)
        assertEquals(setOf("Renamed.pdf", "other.pdf"), sandbox.root.list()?.toSet())
    }
}
