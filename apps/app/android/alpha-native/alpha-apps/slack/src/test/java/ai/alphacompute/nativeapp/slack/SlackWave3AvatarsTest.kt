package ai.alphacompute.nativeapp.slack

import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.chatkit.loadAvatarUntilReady
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlackWave3AvatarsTest {

    @Test
    fun parsersExtractAllSupportedSlackAvatarFields() {
        val userFromImage = SlackApiClient.parseUser(
            JsonParser.parseObjectOrNull("""{"id":"U1","name":"ana","realName":"Ana Lima","image":"https://avatars.slack-edge.com/u1_72.jpg"}""")!!,
        )
        assertEquals("https://avatars.slack-edge.com/u1_72.jpg", userFromImage?.image)

        val userFromProfile = SlackApiClient.parseUser(
            JsonParser.parseObjectOrNull("""{"id":"U2","name":"ben","realName":"Ben Park","profile":{"image_72":"https://avatars.slack-edge.com/u2_72.png"}}""")!!,
        )
        assertEquals("https://avatars.slack-edge.com/u2_72.png", userFromProfile?.image)

        val userFromImage48 = SlackApiClient.parseUser(
            JsonParser.parseObjectOrNull("""{"id":"U3","name":"cat","realName":"Cat Wu","image_48":"https://avatars.slack-edge.com/u3_48.png"}""")!!,
        )
        assertEquals("https://avatars.slack-edge.com/u3_48.png", userFromImage48?.image)

        val conv = SlackApiClient.parseConversation(
            JsonParser.parseObjectOrNull("""{"id":"D1","kind":"direct","name":"ana","title":"Ana Lima","peer":"U1","peerImage":"https://avatars.slack-edge.com/d1_72.jpg"}""")!!,
        )
        assertEquals("U1", conv?.peer)
        assertEquals("https://avatars.slack-edge.com/d1_72.jpg", conv?.peerImage)

        val msg = SlackApiClient.parseMessage(
            JsonParser.parseObjectOrNull("""{"ts":"1700000001.000100","user":"U1","userName":"Ana","userImage":"https://avatars.slack-edge.com/m1_72.jpg","text":"Hi","reactions":[],"edited":false,"own":false}""")!!,
        )
        assertEquals("https://avatars.slack-edge.com/m1_72.jpg", msg?.userImage)
    }

    @Test
    fun avatarResolverRejectsUnsafeUrlsAndFallsBackToDirectory() {
        val directory = mapOf(
            "U1" to SlackUser("U1", "ana", "Ana Lima", image = "https://avatars.slack-edge.com/u1.jpg"),
            "U2" to SlackUser("U2", "bad", "Bad Host", image = "http://127.0.0.1/evil.jpg"),
        )
        val msgWithOwnUrl = SlackMessage(
            ts = "1.0",
            user = "U1",
            userName = "Ana",
            userImage = "https://avatars.slack-edge.com/msg.jpg",
            text = "Hello",
        )
        assertEquals("https://avatars.slack-edge.com/msg.jpg", SlackAvatarResolver.forMessage(msgWithOwnUrl, directory))

        val msgFallback = SlackMessage(
            ts = "1.1",
            user = "U1",
            userName = "Ana",
            userImage = "http://10.0.0.1/ssrf.png",
            text = "Hello",
        )
        assertEquals("https://avatars.slack-edge.com/u1.jpg", SlackAvatarResolver.forMessage(msgFallback, directory))

        val dmFromDirectory = SlackConversation(
            id = "D1",
            kind = "direct",
            name = "ana",
            title = "Ana Lima",
            peer = "U1",
        )
        assertEquals("https://avatars.slack-edge.com/u1.jpg", SlackAvatarResolver.forConversation(dmFromDirectory, directory))

        val dmWithUnsafePeer = SlackConversation(
            id = "D2",
            kind = "direct",
            name = "bad",
            title = "Bad Host",
            peer = "U2",
            peerImage = "https://169.254.169.254/latest/meta-data",
        )
        assertNull(SlackAvatarResolver.forConversation(dmWithUnsafePeer, directory))
    }

    @Test
    fun unsafeFirstImageDoesNotMaskALaterSafeProfilePhotoAndFailuresCanRecover() = runTest {
        val parsed = SlackApiClient.parseUser(requireNotNull(JsonParser.parseObjectOrNull(
            """{"id":"U42","name":"Test","image":"http://localhost/no","profile":{"image_72":"https://avatars.slack-edge.com/user.png"}}""",
        )))
        val url = SlackAvatarResolver.forUser(parsed)
        assertEquals("https://avatars.slack-edge.com/user.png", url)
        var calls = 0
        val loader = SlackAvatarLoader<String>(
            fetchBytes = { if (++calls == 1) throw java.io.IOException() else byteArrayOf(1) },
            decode = { "photo" },
            ioDispatcher = Dispatchers.Unconfined,
        )
        assertNull(loader.load(url))
        assertEquals("photo", loader.load(url))
        assertEquals("photo", loader.load(url))
        assertEquals(2, calls)
    }

    @Test
    fun avatarLoaderCachesSafeUrlsAndRecoversAfterCancellation() = runTest {
        val calls = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val loader = SlackAvatarLoader<String>(
            fetchBytes = { _ ->
                val n = calls.incrementAndGet()
                if (n == 1) {
                    started.complete(Unit)
                    gate.await()
                }
                byteArrayOf(1, 2, 3, 4)
            },
            decode = { bytes -> "avatar-${bytes.size}" },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val unsafeResult = loader.load("http://192.168.1.5/avatar.png")
        assertNull(unsafeResult)
        assertEquals(0, calls.get())

        val safeUrl = "https://avatars.slack-edge.com/2026/u1_72.jpg"
        val job = launch(Dispatchers.Unconfined) {
            loader.load(safeUrl)
        }
        started.await()
        job.cancel()

        assertNull(loader.peek(safeUrl))
        val loaded = loader.load(safeUrl)
        assertNotNull(loaded)
        assertEquals("avatar-4", loaded)
        assertEquals("avatar-4", loader.peek(safeUrl))
        assertEquals("avatar-4", loader.load(safeUrl))
        assertEquals(2, calls.get())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun missingSlackAvatarRetriesOnResumeAndNeverClobbersLoadedAvatarAfterCacheEviction() = runTest {
        val mainDispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val owner = object : LifecycleOwner {
                override val lifecycle: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
            }
            val url = "https://avatars.slack-edge.com/2026/resume_72.jpg"
            val attempts = AtomicInteger(0)
            var offline = true
            val loader = SlackAvatarLoader<String>(
                fetchBytes = {
                    attempts.incrementAndGet()
                    if (offline) throw IOException("offline")
                    byteArrayOf(7, 8, 9)
                },
                decode = { "slack-photo-${it.size}" },
                ioDispatcher = mainDispatcher,
            )

            var displayed: String? = null
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            val job = launch(mainDispatcher) {
                loadAvatarUntilReady(
                    lifecycle = owner.lifecycle,
                    current = { displayed },
                    peek = { loader.peek(url) },
                    load = { loader.load(url) },
                    onLoaded = { displayed = it },
                )
            }
            testScheduler.runCurrent()

            assertNull(displayed)
            assertEquals(1, attempts.get())
            assertTrue(owner.lifecycle.observerCount > 0)

            offline = false
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            testScheduler.runCurrent()
            job.join()

            assertEquals("slack-photo-3", displayed)
            assertEquals(2, attempts.get())
            assertEquals(0, owner.lifecycle.observerCount)

            loader.clear()
            offline = true
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            assertEquals("slack-photo-3", displayed)
            assertEquals(2, attempts.get())

            loadAvatarUntilReady(
                lifecycle = owner.lifecycle,
                current = { displayed },
                peek = { loader.peek(url) },
                load = { loader.load(url) },
                onLoaded = { displayed = it },
            )
            assertEquals("slack-photo-3", displayed)
            assertEquals(2, attempts.get())
            assertEquals(0, owner.lifecycle.observerCount)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
