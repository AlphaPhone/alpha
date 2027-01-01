package ai.alphacompute.nativeapp.common.ipc

import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.MediaStore
import androidx.core.content.IntentCompat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlphaIntentUriGrantsTest {
    private class Recipient(private val target: String) : ContextWrapper(RuntimeEnvironment.getApplication()) {
        val reads = mutableSetOf<Uri>()

        override fun getPackageName() = target

        override fun checkUriPermission(uri: Uri, pid: Int, uid: Int, modeFlags: Int): Int =
            if (uri in reads && pid == Process.myPid() && uid == Process.myUid() && modeFlags == Intent.FLAG_GRANT_READ_URI_PERMISSION) {
                PackageManager.PERMISSION_GRANTED
            } else PackageManager.PERMISSION_DENIED
    }

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun systemScreenshotsJoinOneDraftInOrderOnlyForItsCurrentOwner() = runBlocking {
        val owner = requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":1}"""))
        val other = requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"${"b".repeat(64)}","epoch":2}"""))
        for (target in listOf("ai.alphacompute.os.overlay", "ai.alphacompute.native.assistant")) {
            val recipient = Recipient(target)
            val batch = AlphaIntentUriGrants.SavedScreenshots(4)
            val startup = ResidentSessions.FirstOwner()
            val first = Uri.parse("content://media/external/images/media/1")
            val second = Uri.parse("content://media/external/images/media/2")
            val third = Uri.parse("content://media/external/images/media/3")
            fun shot(uri: Uri): Intent = AlphaIntentUriGrants.buildShareSingleIntent(uri, "image/png")
                .setClassName(target, "$target.AlphaSavedScreenshot")
                .setAction(AlphaBinderContract.ACTION_ADD_SCREENSHOT_TO_CHAT)
                .setDataAndType(uri, "image/png")
                .putExtra(AlphaBinderContract.EXTRA_SCREENSHOT_SOURCE_PACKAGE, "com.android.settings")
            fun offer(intent: Intent, session: ResidentSession? = owner, cold: Boolean = false) =
                batch.offer(recipient, intent, session, startup.takeIf { cold }, listOf(null, "content://media/external/images/media/0"), 10L)
            assertFalse(offer(shot(first)))
            recipient.reads.addAll(listOf(first, second, third))
            assertFalse(offer(shot(first).setClassName(target, "$target.AddScreenshotToChatAlias")))
            assertFalse(offer(shot(first).putExtra(Intent.EXTRA_TEXT, "replace draft")))
            assertFalse(offer(shot(first).putExtra(AlphaBinderContract.EXTRA_SCREENSHOT_SOURCE_PACKAGE, target)))
            assertFalse(offer(shot(Uri.parse("content://unrelated.provider/garbage"))))
            assertFalse(offer(shot(first).setFlags(0)))
            assertFalse(offer(shot(first).addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)))
            assertFalse(offer(shot(first).addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)))
            assertFalse(offer(shot(first).addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)))
            assertFalse(offer(shot(first).putExtra(Intent.EXTRA_STREAM, second)))
            assertFalse(offer(shot(first), null))
            assertFalse(batch.pending)
            assertTrue(offer(shot(first), null, cold = true))
            assertFalse(batch.expire(3_010L))
            startup.observe(null, owner.ownerScope)
            assertFalse(batch.expire(18_510L))
            startup.observe(owner, null)
            val ticket = requireNotNull(batch.next(recipient, owner, 18_511L))
            assertEquals(first, ticket)
            assertTrue(offer(shot(first)))
            assertTrue(offer(shot(second)))
            assertFalse(offer(shot(third)))
            assertFalse(batch.finish(second, owner))
            assertFalse(batch.finish(ticket, other))
            assertTrue(batch.finish(ticket, owner))
            assertFalse(batch.finish(ticket, owner))
            assertEquals(second, batch.next(recipient, owner, 18_512L))
            assertNull(batch.next(recipient, other, 18_513L))
            assertFalse(batch.pending)
            assertTrue(offer(shot(first), null, cold = true))
            assertNull(batch.next(recipient, owner, 10L + AlphaIntentUriGrants.SavedScreenshots.OWNER_WAIT_MS))
            assertFalse(batch.pending)
            assertTrue(offer(shot(first), null, cold = true))
            startup.observe(other, null)
            assertNull(batch.next(recipient, other, 15L))
            assertFalse(offer(shot(first), null, cold = true))
            assertTrue(offer(shot(first), other))
            assertEquals(first, batch.next(recipient, other, 16L))
            recipient.reads.remove(first)
            assertNull(batch.next(recipient, other, 17L))
            assertFalse(batch.pending)
            recipient.reads += first
            for (cancel in listOf(true, false)) {
                val main = StandardTestDispatcher()
                val entered = CountDownLatch(1)
                val release = Semaphore(0)
                val provider = Job(coroutineContext[Job])
                val attached = mutableListOf<String>()
                assertTrue(offer(shot(first)))
                val stalled = async(main) {
                    batch.readNext(CoroutineScope(provider), recipient, owner) {
                        entered.countDown()
                        release.acquireUninterruptibly()
                        "old draft"
                    }?.let { attached += it }
                }
                try {
                    main.scheduler.runCurrent()
                    assertTrue(entered.await(5, TimeUnit.SECONDS))
                    if (cancel) {
                        batch.clear()
                    } else {
                        main.scheduler.advanceTimeBy(AlphaIntentUriGrants.SavedScreenshots.READ_TIMEOUT_MS)
                    }
                    main.scheduler.runCurrent()
                    assertTrue(stalled.isCompleted)
                    assertEquals(cancel, stalled.isCancelled)
                    assertFalse(batch.pending)
                    assertTrue(offer(shot(first)))
                    batch.readNext(this@runBlocking, recipient, owner) { "current draft" }?.let { attached += it }
                    assertEquals(listOf("current draft"), attached)
                    assertTrue(offer(shot(second)))
                } finally {
                    release.release()
                    provider.complete()
                    provider.join()
                    stalled.cancel()
                    main.scheduler.runCurrent()
                }
                assertEquals(listOf("current draft"), attached)
                assertEquals(second, batch.readNext(this@runBlocking, recipient, owner) { it })
                assertFalse(batch.pending)
            }
            assertTrue(offer(shot(first)))
            assertTrue(offer(shot(second)))
            assertNull(batch.readNext(this@runBlocking, recipient, owner) {
                recipient.reads.remove(first)
                "permission revoked during read"
            })
            assertEquals(second, batch.readNext(this@runBlocking, recipient, owner) { it })
            assertFalse(batch.pending)
            recipient.reads += first
            assertTrue(offer(shot(first)))
            assertTrue(offer(shot(third)))
            recipient.reads.remove(first)
            assertNull(batch.readNext(this@runBlocking, recipient, owner) { it })
            assertEquals(third, batch.readNext(this@runBlocking, recipient, owner) { it })
            assertFalse(batch.pending)
        }
    }

    // spec/app/assistant/attachments.md, "Story: Choose files to attach"
    @Test
    @Config(sdk = [35])
    fun publicSharesRequireEachMediaItemToBeIncludedAndGranted() {
        val recipient = Recipient("ai.alphacompute.os.overlay")
        val first = Uri.parse("content://media/external/images/media/1")
        val second = Uri.parse("content://media/external/images/media/2")
        fun accepted(intent: Intent, vararg items: Uri) =
            AlphaIntentUriGrants.canReadSharedMedia(recipient, intent, items.map { it.toString() })
        assertTrue(accepted(Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_TEXT, "Question")))
        val share = AlphaIntentUriGrants.buildShareSingleIntent(first, "image/png")
            .putExtra(Intent.EXTRA_TEXT, "Question")
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        assertFalse(accepted(share, first))
        recipient.reads.add(first)
        assertTrue(accepted(share, first))
        assertFalse(accepted(Intent(share).setFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION), first))
        assertFalse(accepted(Intent(share).addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION), first))
        val multiple = AlphaIntentUriGrants.buildShareMultipleIntent(listOf(first, second), "image/*", "Photos")
        assertFalse(accepted(multiple, first, second))
        recipient.reads.add(second)
        assertTrue(accepted(multiple, first, second))
        assertFalse(accepted(Intent(share).putExtra(Intent.EXTRA_STREAM, second), second, first))
        val otherUser = Uri.parse("content://10@media/external/images/media/1")
        recipient.reads.add(otherUser)
        assertFalse(accepted(AlphaIntentUriGrants.buildShareSingleIntent(otherUser, "image/png"), otherUser))
    }

    @Test
    fun cameraCaptureCanBeCreatedBeforeAndroidAttachesTheActivityContext() {
        val activity = android.content.ContextWrapper(null)
        for (directory in listOf("assistant_captures", "overlay-camera")) {
            val capture = AlphaIntentUriGrants.CameraCapture(activity, directory)
            assertNull(capture.finish(false))
        }
    }

    @Test
    fun restoredPickerWaitsForTheSameOwnerAndIgnoresReplayOrAnEpochChange() {
        fun session(owner: Char, epoch: Int): ResidentSession {
            val scope = owner.toString().repeat(64)
            return requireNotNull(ResidentSession.read("""{"state":"running","ownerScope":"$scope","epoch":$epoch}"""))
        }
        val state = android.os.Bundle()
        AlphaIntentUriGrants.PendingPicker().apply {
            begin(session('a', 1))
            save(state)
        }
        val picker = AlphaIntentUriGrants.PendingPicker()
        var delivered = 0
        picker.restore(state)
        picker.deliver(null) { delivered++ }
        assertEquals(0, delivered)
        picker.ownerChanged(session('a', 1))
        picker.deliver(session('a', 1)) { delivered++ }
        assertEquals(1, delivered)
        picker.restore(state)
        picker.deliver(session('b', 1)) { delivered++ }
        picker.restore(state)
        picker.deliver(session('a', 2)) { delivered++ }
        picker.restore(state)
        picker.ownerChanged(null)
        picker.deliver(session('a', 1)) { delivered++ }
        assertEquals(1, delivered)
    }

    private val readWrite = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    private fun Intent.grantFlags(): Int = flags and readWrite

    private fun Intent.clipUris(): List<Uri> {
        val clip = clipData ?: return emptyList()
        return (0 until clip.itemCount).map { clip.getItemAt(it).uri }
    }

    @Test
    fun attachReadUrisGrantsReadOnEveryClipItemAndSkipsEmptyLists() {
        val first = Uri.parse("content://media/external/images/media/1")
        val second = Uri.parse("content://media/external/video/media/2")
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE)

        AlphaIntentUriGrants.attachReadUris(intent, emptyList())
        assertEquals(0, intent.grantFlags())
        assertNull(intent.clipData)

        AlphaIntentUriGrants.attachReadUris(intent, listOf(first, second))
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.grantFlags())
        assertEquals(listOf(first, second), intent.clipUris())
    }

    @Test
    fun multipleShareSnapshotsOnlyTheMarkedStreamsAndGrantsReadOnly() {
        val marked = MutableList(AlphaIntentUriGrants.MAX_SHARE_URIS) { Uri.parse("content://media/external/file/$it") }
        val expected = marked.toList()
        val intent = AlphaIntentUriGrants.buildShareMultipleIntent(marked, "application/pdf", "Files")
        marked.clear()
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        assertEquals("application/pdf", intent.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertNull(intent.data)
        assertEquals("Files", intent.clipData?.description?.label)
        assertEquals(expected, intent.clipUris())
        assertEquals(expected, IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals("*/*", AlphaIntentUriGrants.buildShareMultipleIntent(expected.take(2), "", "Files").type)
    }

    @Test
    fun multipleShareRejectsTheWholeSelectionWhenAnyStreamIsInvalid() {
        val first = Uri.parse("content://ai.alphacompute.native.files.fileprovider/docs/one.pdf")
        for (invalid in listOf(
            emptyList(),
            listOf(first, first),
            listOf(first, Uri.parse("file:///docs/two.pdf")),
            listOf(first, Uri.parse("https://example.invalid/two.pdf")),
            listOf(first, Uri.parse("content:///two.pdf")),
            listOf(first, Uri.parse("content://media")),
            List(AlphaIntentUriGrants.MAX_SHARE_URIS + 1) { Uri.parse("content://media/external/file/$it") },
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                AlphaIntentUriGrants.buildShareMultipleIntent(invalid, "*/*", "Files")
            }
        }
    }

    @Test
    fun shareViewAndResultIntentsCarryAReadGrantForTheirUri() {
        val uri = Uri.parse("content://ai.alphacompute.native.files.fileprovider/docs/report.pdf")

        val share = AlphaIntentUriGrants.buildShareSingleIntent(uri, "application/pdf")
        assertEquals(Intent.ACTION_SEND, share.action)
        assertEquals(uri, IntentCompat.getParcelableExtra(share, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, share.grantFlags())
        assertEquals(listOf(uri), share.clipUris())

        val view = AlphaIntentUriGrants.buildViewUriIntent(uri, "", targetPackage = "ai.alphacompute.native.files")
        assertEquals(Intent.ACTION_VIEW, view.action)
        assertEquals("*/*", view.type)
        assertEquals("ai.alphacompute.native.files", view.`package`)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, view.grantFlags())
        assertEquals(listOf(uri), view.clipUris())

        val result = AlphaIntentUriGrants.buildResultUriIntent(uri)
        assertEquals(uri, result.data)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, result.grantFlags())
        assertEquals(listOf(uri), result.clipUris())
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    @Test
    fun aVoiceEntryIsFreshUnlockedAndTakenOnce() {
        val entry = AlphaCrossAppIntents.VoiceEntry()
        entry.request(100, unlocked = false)
        assertEquals(false, entry.take(101, unlocked = true))
        entry.request(100, unlocked = true)
        assertEquals(false, entry.take(101, unlocked = false))
        assertEquals(false, entry.take(102, unlocked = true))
        entry.request(100, unlocked = true)
        assertEquals(false, entry.take(5_101, unlocked = true))
        entry.request(100, unlocked = true)
        assertEquals(true, entry.take(5_100, unlocked = true))
        assertEquals(false, entry.take(5_100, unlocked = true))
        entry.request(100, unlocked = true)
        entry.retire()
        assertEquals(false, entry.take(101, unlocked = true))

        val app = RuntimeEnvironment.getApplication()
        val public = Intent(Intent.ACTION_MAIN).setClassName(app.packageName, "AssistantActivity")
            .putExtra(AlphaBinderContract.EXTRA_START_VOICE, true)
        assertEquals(false, AlphaCrossAppIntents.isTrustedAsk(app, public))
        assertEquals(app.packageName, AlphaCrossAppIntents.trustedAskTarget(app.packageName).packageName)
    }

    @Test
    fun takePictureGrantsReadWriteOnItsOutputUri() {
        val output = Uri.parse("content://ai.alphacompute.native.assistant.fileprovider/captures/photo.jpg")

        val intent = AlphaIntentUriGrants.ExplicitGrantTakePicture()
            .createIntent(RuntimeEnvironment.getApplication(), output)

        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, intent.action)
        assertEquals(readWrite, intent.grantFlags())
        assertEquals(listOf(output), intent.clipUris())
    }
}
