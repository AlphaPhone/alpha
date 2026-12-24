package ai.alphacompute.nativeapp.telegram

import ai.alphacompute.nativeapp.chatkit.BinderResidentAgentClient
import ai.alphacompute.nativeapp.chatkit.JsonNumber
import ai.alphacompute.nativeapp.chatkit.JsonObject
import ai.alphacompute.nativeapp.chatkit.JsonParser
import ai.alphacompute.nativeapp.chatkit.loadAvatarUntilReady
import ai.alphacompute.nativeapp.common.ipc.BrokerRequestFrame
import ai.alphacompute.nativeapp.common.ipc.BrokerResponseFrame
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import ai.alphacompute.nativeapp.common.screen.ScreenInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import java.io.IOException
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramMediaAndProfileTest {

    private val sampleJpegBytes = byteArrayOf(
        0xFF.toByte(),
        0xD8.toByte(),
        0xFF.toByte(),
        0xE0.toByte(),
        0x00,
        0x10,
        0x4A,
        0x46,
        0x49,
        0x46,
    )

    private val samplePngBytes = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )

    private class MediaTelegramProbe(
        private val jpegBytes: ByteArray,
        private val pngBytes: ByteArray,
    ) : TelegramAppTest.VerifiedProbe {
        val calls = mutableListOf<Pair<String, JsonObject?>>()
        var rawBinaryForMedia = false
        var userId = 1001L
        var beforeReply: suspend (String) -> Unit = {}
        var overrideReply: String? = null
        var savedHistory: String = """{"messages":[]}"""
        var contactLookup: suspend (String) -> String = { """{"chats":[]}""" }
        private var meFirstName = "Nubs"
        private var meLastName = "Carson"
        private var meAbout = "Building Alpha"
        private var mePhotoVersion = "777"

        override val isConnected: Boolean = true

        override fun tryBind(onConnected: (statusJson: String?) -> Unit, onDisconnected: () -> Unit): Boolean {
            onConnected("""{"model":"Gemma 4 E2B"}""")
            return true
        }

        override fun unbind() {}

        override suspend fun request(frame: BrokerRequestFrame, timeoutMs: Long): BrokerResponseFrame {
            val basePath = frame.path.substringBefore('?')
            val body = JsonParser.parseObjectOrNull(frame.bodyJson)
            calls.add(frame.path to body)
            if (basePath == "/api/telegram/account/chats" && "query=" in frame.path) {
                return BrokerResponseFrame(frame.callId, 200, contactLookup(frame.path))
            }
            if (basePath == "/api/telegram/account/history" && "1001" in frame.path) {
                return BrokerResponseFrame(frame.callId, 200, savedHistory)
            }
            if (basePath == "/api/telegram/account/history" && "user%3A43" in frame.path) {
                return BrokerResponseFrame(frame.callId, 200, """{"messages":[]}""")
            }
            val response = when (basePath) {
                "/api/telegram/account/search" -> BrokerResponseFrame(frame.callId, 200, """{"chats":[],"messages":[]}""")
                "/api/telegram/account/status" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"configured":true,"now":1700000100000,"auth":{"stage":"Authenticated","work":"Idle","trouble":"Fine"},"user":{"id":$userId,"firstName":"$meFirstName","lastName":"$meLastName","username":"nubs","photoVersion":"$mePhotoVersion"}}""",
                )
                "/api/telegram/account/chats" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                    {
                      "chats": [
                        {"chat":"user:1001","title":"Saved Messages","kind":"DirectMessage","photoVersion":"777","unread":0,"mentions":0,"pinned":false,"archived":false,"muteUntil":0,"canPost":true},
                        {"chat":"user:42","title":"Ada","kind":"DirectMessage","username":"ada","photoVersion":"9001","unread":1,"mentions":0,"pinned":false,"archived":false,"muteUntil":0,"canPost":true,"lastMessage":{"id":10,"chat":"user:42","date":1700000001,"text":"","out":false,"media":{"kind":"photo","id":"5501","mime":"image/jpeg","size":1024},"reactions":[]}},
                        {"chat":"chat:88","title":"Alpha Core","kind":"GroupChat","photoVersion":"8801","unread":0,"mentions":0,"pinned":false,"archived":false,"muteUntil":0,"canPost":true}
                      ],
                      "unread":1,"mentions":0
                    }
                    """.trimIndent(),
                )
                "/api/telegram/account/history" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """
                    {
                      "messages": [
                        {"id":10,"chat":"user:42","date":1700000001,"text":"","out":false,"from":"user:42","fromName":"Ada","fromPhotoVersion":"9001","media":{"kind":"photo","id":"5501","mime":"image/jpeg","size":1024,"width":800,"height":600},"reactions":[]},
                        {"id":11,"chat":"user:42","date":1700000002,"text":"Shipped it","out":true,"reactions":[]}
                      ]
                    }
                    """.trimIndent(),
                )
                "/api/telegram/account/photo" -> {
                    val b64 = Base64.getEncoder().encodeToString(jpegBytes)
                    BrokerResponseFrame(frame.callId, 200, """{"photo":{"mime":"image/jpeg","base64":"$b64"}}""")
                }
                "/api/telegram/account/media" -> {
                    if (rawBinaryForMedia) {
                        BrokerResponseFrame(frame.callId, 200, "", bodyBytes = pngBytes)
                    } else {
                        val b64 = Base64.getEncoder().encodeToString(pngBytes)
                        BrokerResponseFrame(frame.callId, 200, """{"media":{"mime":"image/png","base64":"$b64","name":"shot.png"}}""")
                    }
                }
                "/api/telegram/account/profile" -> {
                    val isPage2 = frame.path.contains("offset=1")
                    if (frame.path.contains("user%3A1001")) {
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"chat":"user:1001","kind":"DirectMessage","title":"$meFirstName $meLastName","firstName":"$meFirstName","lastName":"$meLastName","username":"nubs","about":"$meAbout","photoVersion":"$mePhotoVersion"}""",
                        )
                    } else if (frame.path.contains("user%3A43")) {
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"chat":"user:43","kind":"DirectMessage","title":"Ben","username":"ben","photoVersion":"4301"}""",
                        )
                    } else if (isPage2) {
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"chat":"chat:88","kind":"GroupChat","title":"Alpha Core","memberCount":2,"members":[{"id":"user:43","name":"Ben","username":"ben","photoVersion":"4301","role":"member"}],"canViewMembers":true}""",
                        )
                    } else {
                        BrokerResponseFrame(
                            frame.callId,
                            200,
                            """{"chat":"chat:88","kind":"GroupChat","title":"Alpha Core","about":"Core team","memberCount":2,"members":[{"id":"user:42","name":"Ada","username":"ada","photoVersion":"9001","role":"admin"}],"nextMembersOffset":1,"canViewMembers":true}""",
                        )
                    }
                }
                "/api/telegram/account/me/profile" -> {
                    meFirstName = body?.stringOrNull("firstName") ?: meFirstName
                    meLastName = body?.stringOrNull("lastName") ?: meLastName
                    meAbout = body?.stringOrNull("about") ?: meAbout
                    val hasPhoto = body?.objectOrNull("photo") != null
                    if (hasPhoto) {
                        mePhotoVersion = "778"
                    }
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"user":{"id":1001,"firstName":"$meFirstName","lastName":"$meLastName","username":"nubs","photoVersion":"$mePhotoVersion"},"about":"$meAbout"}""",
                    )
                }
                "/api/telegram/account/forward" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"outcome":"delivered","messages":[{"id":99,"chat":"chat:88","date":1700000010,"text":"Shipped it","out":true,"reactions":[]}]}""",
                )
                "/api/telegram/account/pin" -> {
                    val msgId = body?.longOrNull("message") ?: 11L
                    val unpin = body?.boolOrNull("unpin") == true
                    BrokerResponseFrame(
                        frame.callId,
                        200,
                        """{"outcome":"delivered","chat":"user:42","message":$msgId,"pinned":${!unpin}}""",
                    )
                }
                "/api/telegram/account/send" -> BrokerResponseFrame(
                    frame.callId,
                    200,
                    """{"outcome":"delivered","message":{"id":50,"chat":"${body?.stringOrNull("chat")}","date":1700000020,"text":"${body?.stringOrNull("text")}","out":true}}""",
                )
                "/api/telegram/account/proposals" -> BrokerResponseFrame(frame.callId, 200, """{}""")
                "/api/telegram/account/front" -> BrokerResponseFrame(frame.callId, 200, """{"ok":true}""")
                "/api/telegram/account/read" -> BrokerResponseFrame(
                    frame.callId, 200, """{"chat":"user:42","readUpTo":11,"unread":0}""",
                )
                else -> BrokerResponseFrame(frame.callId, 404, """{"error":{"code":"NOT_FOUND","message":"Missing"}}""")
            }
            beforeReply(basePath)
            return overrideReply?.let { response.copy(bodyJson = it) } ?: response
        }
    }

    @Test
    fun lateMediaOperationsCannotCompleteOnAnotherAccountOrReopenedSheet() = runTest {
        val probe = MediaTelegramProbe(sampleJpegBytes, samplePngBytes)
        val store = TelegramStore(TelegramApiClient(BinderResidentAgentClient(probe, "media-race")))
        store.refreshStatusAndData()
        store.openChat("user:42")
        val message = store.uiState.value.messages.first { it.id == 11L }
        store.openForwardSheet(message)
        val covered = TelegramScreenFrame(store.uiState.value)
        assertNull(store.telegramScreenSurface(covered) { it(covered) })
        assertTrue(TelegramContextBuilder.fromState(store.uiState.value).sensitive)
        val gate = CompletableDeferred<Unit>()
        probe.beforeReply = { path -> if (path.endsWith("/forward") || path.endsWith("/pin")) gate.await() }
        val forward = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.forwardMessageTo("chat:88") }
        val pin = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.pinMessage(11L) }
        assertTrue(store.uiState.value.pinningMessage)
        assertEquals("chat:88", store.uiState.value.forwardingToChatId)
        probe.userId = 1002L
        store.refreshStatusAndData()
        store.openChat("user:42")
        val replacement = store.uiState.value.messages.first { it.id == 11L }
        store.openForwardSheet(replacement)
        gate.complete(Unit)
        assertFalse(pin.await())
        assertFalse(forward.await())
        assertNull(store.uiState.value.activePinnedMessageId)
        assertTrue(store.uiState.value.forwardingMessage === replacement)
        assertNull(store.uiState.value.statusMessage)
        store.closeForwardSheet()

        val profileGate = CompletableDeferred<Unit>()
        probe.beforeReply = { path -> if (path.endsWith("/profile")) profileGate.await() }
        val profile = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { store.openProfile("chat:88") }
        store.closeProfile()
        probe.beforeReply = {}
        assertTrue(store.openProfile("chat:88"))
        assertTrue(store.loadMoreProfileMembers())
        profileGate.complete(Unit)
        assertFalse(profile.await())
        assertEquals(2, store.uiState.value.loadedProfile?.members?.size)
    }

    @Test
    fun profileSaveCannotCloseAReplacementEditorAndEmptyReceiptsCannotConfirmActions() = runTest {
        val probe = MediaTelegramProbe(sampleJpegBytes, samplePngBytes)
        val api = TelegramApiClient(BinderResidentAgentClient(probe, "profile-race"))
        val store = TelegramStore(api)
        store.refreshStatusAndData()
        store.openEditProfile()
        val gate = CompletableDeferred<Unit>()
        probe.beforeReply = { path -> if (path.endsWith("/me/profile")) gate.await() }
        val saving = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            store.saveMeProfile("Nubs", "Old", "Old")
        }
        store.closeEditProfile()
        store.openEditProfile()
        gate.complete(Unit)
        assertFalse(saving.await())
        assertTrue(store.uiState.value.editProfileOpen)
        assertEquals("Building Alpha", store.uiState.value.meAbout)
        probe.overrideReply = "{}"
        assertTrue(api.forwardMessages("user:42", "chat:88", listOf(11L)) is TelegramApiResult.Error)
        assertTrue(api.pinMessage("user:42", 11L) is TelegramApiResult.Error)
        probe.overrideReply = """{"outcome":"delivered","chat":"user:43","message":11,"pinned":true}"""
        assertTrue(api.pinMessage("user:42", 11L) is TelegramApiResult.Error)
    }

    @Test
    fun savedMessagesSurvivesEmptyContactResultsAndLateRepliesAfterChangingTheQuery() = runTest {
        val probe = MediaTelegramProbe(sampleJpegBytes, samplePngBytes)
        val client = BinderResidentAgentClient(probe, clientTag = "tg-search")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))
        store.refreshStatusAndData()
        val original = store.uiState.value.chats
        val saved = original.single { it.chat == "user:1001" }
        store.updateSearchQuery("saved messages")
        store.runSearch()
        store.refreshStatusAndData(isBackgroundPoll = true)
        assertEquals(original, store.uiState.value.chats)
        assertEquals(listOf(saved), store.uiState.value.displayedChats)
        assertFalse(store.uiState.value.isSavedMessages(saved.copy(chat = "user:42")))
        assertTrue(store.uiState.value.isSavedMessages(saved.copy(title = "Personal")))
        val cache = TelegramScreenFrameCache()
        val caller = Any()
        var mounted: String? = null
        fun frame() = cache.frame(store.uiState.value, mounted)
        val actions = ScreenActions<Any, TelegramScreenFrame> { shown ->
            store.telegramScreenSurface(shown) { matches -> frame()?.let(matches) }
        }
        fun buttons() = requireNotNull(actions.offer(caller, frame())).targets
        assertFalse(buttons().any { it.label == TELEGRAM_SAVED_LABEL })
        mounted = saved.chat
        val stale = buttons().single { it.label == TELEGRAM_SAVED_LABEL }
        mounted = "user:42"
        assertEquals(false, actions.perform(caller, frame(), stale.id, ScreenInput.Press))
        assertFalse(buttons().any { it.label == TELEGRAM_SAVED_LABEL })
        mounted = saved.chat
        suspend fun pressSaved(): Boolean? {
            val target = buttons().single { it.label == TELEGRAM_SAVED_LABEL }
            return actions.perform(caller, frame(), target.id, ScreenInput.Press)
        }
        assertEquals(true, pressSaved())
        assertEquals(saved.chat, store.uiState.value.loadedChatId)
        store.closeChat()
        probe.savedHistory = """{"messages":[{"id":9,"chat":"user:42","text":"Wrong peer"}]}"""
        assertNull(pressSaved())
        assertNull(store.uiState.value.loadedChatId)
        assertTrue(store.uiState.value.messages.isEmpty())
        assertFalse(probe.calls.any { it.first.endsWith("/send") || it.first.endsWith("/read") })
        store.closeChat()

        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        probe.contactLookup = { path ->
            if ("query=Ada" in path) {
                waiting.complete(Unit)
                release.await()
                """{"chats":[{"chat":"user:80","title":"Ada remote"}]}"""
            } else {
                """{"chats":[{"chat":"user:1001","title":"Duplicate"},{"chat":"user:90","title":"Saved team"}]}"""
            }
        }
        store.updateSearchQuery("Ada")
        val late = launch { store.refreshChats(isBackgroundPoll = true) }
        waiting.await()
        store.updateSearchQuery("Saved")
        store.runSearch()
        store.refreshChats(isBackgroundPoll = true)
        release.complete(Unit)
        late.join()
        assertEquals(listOf("user:1001", "user:90"), store.uiState.value.displayedChats.map { it.chat })
        assertEquals(saved, store.uiState.value.displayedChats.first())
        store.updateSearchQuery("")
        assertEquals(original, store.uiState.value.displayedChats)
    }

    @Test
    fun parseChatAndMessageCapturePhotoVersionAndInlineMediaWithoutLiteralPhotoText() = runTest {
        val probe = MediaTelegramProbe(sampleJpegBytes, samplePngBytes)
        val client = BinderResidentAgentClient(probe, clientTag = "tg-media-parse")
        client.connect()
        val api = TelegramApiClient(client)
        val store = TelegramStore(api)

        store.refreshStatusAndData()
        assertEquals("777", store.uiState.value.status?.user?.photoVersion)
        val savedChat = store.uiState.value.chats.first { it.chat == "user:1001" }
        val adaChat = store.uiState.value.chats.first { it.chat == "user:42" }
        assertTrue(store.uiState.value.isSavedMessages(savedChat))
        assertFalse(store.uiState.value.isSavedMessages(adaChat))
        assertEquals("9001", adaChat.photoVersion)
        assertEquals("[Photo]", adaChat.lastMessage?.previewText)

        store.openChat("user:42")
        val photoMsg = store.uiState.value.messages.first { it.id == 10L }
        assertEquals("", photoMsg.text)
        assertEquals("[Photo]", photoMsg.previewText)
        assertEquals("user:42", photoMsg.from)
        assertEquals("9001", photoMsg.fromPhotoVersion)
        assertNotNull(photoMsg.media)
        assertTrue(photoMsg.media!!.isInlineImage)
        assertEquals("5501", photoMsg.media!!.id)

        val fetchedPhoto = api.fetchChatPhotoBytes("user:42", "9001")
        assertNotNull(fetchedPhoto)
        assertArrayEquals(sampleJpegBytes, fetchedPhoto)

        val fetchedJsonMedia = api.fetchMessageMediaBytes("user:42", 10L, "5501")
        assertNotNull(fetchedJsonMedia)
        assertArrayEquals(samplePngBytes, fetchedJsonMedia)

        probe.rawBinaryForMedia = true
        val fetchedRawMedia = api.fetchMessageMediaBytes("user:42", 10L, "5501")
        assertNotNull(fetchedRawMedia)
        assertArrayEquals(samplePngBytes, fetchedRawMedia)
    }

    @Test
    fun aSearchAvatarUsesOnlyTheExactPeerAndCurrentSearch() {
        val local = TelegramChat("chat:22", "Group")
        val sent = TelegramMessage(1L, local.chat, 1L, "hi", false, from = "user:8", fromPhotoVersion = "555")
        val blank = TelegramUiState(chats = listOf(local), searchQuery = "Group")
        assertNull(blank.chatPhotoVersion(local.chat, local, sent))
        val search = TelegramSearchResults("Group", listOf(local.copy(photoVersion = "-991")), listOf(sent))
        val loaded = blank.copy(searchResults = search)
        assertEquals("-991", loaded.chatPhotoVersion(local.chat, local, sent))
        assertEquals("-991", loaded.chatPhotoVersion(local.chat, local))
        assertNull(loaded.copy(searchQuery = "Other").chatPhotoVersion(local.chat, local))
        val dm = sent.copy(chat = "user:8")
        assertEquals("555", blank.chatPhotoVersion(dm.chat, null, dm))
        assertNull(blank.chatPhotoVersion(dm.chat, null, dm.copy(out = true)))
    }

    @Test
    fun aMissingAvatarCanRecoverOnTheNextVisitWithoutRetryingInlineMedia() = runTest {
        var attempts = 0
        var reads = 0
        val loader = TelegramMediaLoader<String>(
            fetchPhotoBytes = { _, _ -> if (++attempts == 1) null else sampleJpegBytes },
            fetchMediaBytes = { _, _, _ -> reads++; null },
            decodePhoto = { "photo" },
            decodeMedia = { "media" },
            ioDispatcher = Dispatchers.Unconfined,
        )
        assertNull(loader.loadPhoto("user:42", null))
        assertNull(loader.loadPhoto("user:42", "55"))
        assertEquals("photo", loader.loadPhoto("user:42", "55"))
        assertEquals("photo", loader.loadPhoto("user:42", "55"))
        assertEquals(2, attempts)
        assertNull(loader.loadMedia("user:42", 1L, "6"))
        assertNull(loader.loadMedia("user:42", 1L, "6"))
        assertEquals(1, reads)
    }

    @Test
    fun mediaLoaderDeduplicatesAndRecoversCleanlyAfterCancellation() = runTest {
        val fetches = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val loader = TelegramMediaLoader<String>(
            fetchPhotoBytes = { _, _ ->
                val count = fetches.incrementAndGet()
                if (count == 1) {
                    started.complete(Unit)
                    gate.await()
                }
                sampleJpegBytes
            },
            fetchMediaBytes = { _, _, _ -> samplePngBytes },
            decodePhoto = { bytes -> "photo-${bytes.size}" },
            decodeMedia = { bytes -> "media-${bytes.size}" },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val cancelledJob = launch(Dispatchers.Unconfined) {
            loader.loadPhoto("user:42", "9001")
        }
        started.await()
        cancelledJob.cancel()

        assertNull(loader.peekPhoto("user:42", "9001"))
        val retried = loader.loadPhoto("user:42", "9001")
        assertEquals("photo-${sampleJpegBytes.size}", retried)
        assertEquals("photo-${sampleJpegBytes.size}", loader.peekPhoto("user:42", "9001"))

        val secondRead = loader.loadPhoto("user:42", "9001")
        assertEquals("photo-${sampleJpegBytes.size}", secondRead)
        assertEquals(2, fetches.get())
    }

    // spec/app/telegram/index.md, "Story: Use my Telegram account on my phone"
    @Test
    fun peerProfileEditMeProfileForwardAndPinWireExactPayloads() = runTest {
        val probe = MediaTelegramProbe(sampleJpegBytes, samplePngBytes)
        val client = BinderResidentAgentClient(probe, clientTag = "tg-media-ops")
        client.connect()
        val store = TelegramStore(TelegramApiClient(client))

        store.refreshStatusAndData()
        assertTrue(store.openProfile("chat:88"))
        assertEquals("Core team", store.uiState.value.loadedProfile?.about)
        assertEquals(1, store.uiState.value.loadedProfile?.members?.size)
        assertEquals(1, store.uiState.value.loadedProfile?.nextMembersOffset)

        assertTrue(store.loadMoreProfileMembers())
        assertEquals(2, store.uiState.value.loadedProfile?.members?.size)
        assertNull(store.uiState.value.loadedProfile?.nextMembersOffset)
        store.closeProfile()

        val ben = TelegramChat("user:43", "Ben", username = "ben", photoVersion = "4301")
        store.openMember(requireNotNull(store.uiState.value.loadedProfile).members.single { it.id == "user:43" })
        assertEquals(ben, store.uiState.value.activeChat)
        store.updateComposer("Hi Ben")
        assertTrue(store.sendMessage())
        assertEquals("user:43", probe.calls.last { it.first.endsWith("/send") }.second?.stringOrNull("chat"))
        store.closeChat()
        val link = requireNotNull(TelegramIntentParser.parse("android.intent.action.VIEW", "tg://user?id=43&text=On+my+way"))
        assertTrue(store.handleDeepLink(link) { true })
        assertEquals(ben, store.uiState.value.activeChat)
        assertEquals("On my way", store.uiState.value.composerText)
        store.closeChat()

        store.openEditProfile()
        assertEquals("Building Alpha", store.uiState.value.meAbout)
        val (validPfp, pfpErr) = TelegramMediaPolicy.validateProfilePhoto(samplePngBytes, "me.png", "image/png")
        assertNull(pfpErr)
        assertNotNull(validPfp)
        val typed = TelegramProfileEdits(lastName = "Prime", about = "Updated bio")
        store.updateProfileEdits(typed)
        store.setResumed(false)
        assertTrue(store.uiState.value.checkingIdentity)
        store.setResumed(true)
        store.refreshStatusAndData()
        store.stageProfilePhoto(validPfp!!)
        assertFalse(store.uiState.value.checkingIdentity)
        assertEquals(typed, store.uiState.value.profileEdits)
        assertTrue(store.saveMeProfile("Nubs", "Prime", "Updated bio"))

        val meReq = probe.calls.lastOrNull { it.first == "/api/telegram/account/me/profile" }
        assertNotNull(meReq)
        assertEquals("Prime", meReq?.second?.stringOrNull("lastName"))
        assertEquals("Updated bio", meReq?.second?.stringOrNull("about"))
        assertEquals("image/png", meReq?.second?.objectOrNull("photo")?.stringOrNull("mime"))
        assertEquals(Base64.getEncoder().encodeToString(samplePngBytes), meReq?.second?.objectOrNull("photo")?.stringOrNull("base64"))
        assertEquals("778", store.uiState.value.status?.user?.photoVersion)

        store.openChat("user:42")
        val targetMsg = store.uiState.value.messages.first { it.id == 11L }
        store.openForwardSheet(targetMsg)
        assertTrue(store.forwardMessageTo("chat:88", dropAuthor = true))
        val fwdReq = probe.calls.lastOrNull { it.first == "/api/telegram/account/forward" }
        assertNotNull(fwdReq)
        assertEquals("user:42", fwdReq?.second?.stringOrNull("fromChat"))
        assertEquals("chat:88", fwdReq?.second?.stringOrNull("toChat"))
        assertEquals(true, fwdReq?.second?.boolOrNull("dropAuthor"))
        val fwdIds = fwdReq?.second?.arrayOrNull("messages")?.items?.mapNotNull { (it as? JsonNumber)?.asLongOrNull() }
        assertEquals(listOf(11L), fwdIds)
        assertNull(store.uiState.value.forwardingMessage)

        assertTrue(store.pinMessage(11L, unpin = false))
        assertEquals(11L, store.uiState.value.activePinnedMessageId)
        assertEquals(11L, store.uiState.value.activePinnedMessage?.id)

        assertTrue(store.pinMessage(11L, unpin = true))
        assertNull(store.uiState.value.activePinnedMessageId)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun missingTelegramAvatarRetriesOnResumeAndNeverClobbersLoadedAvatarAfterCacheEviction() = runTest {
        val mainDispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(mainDispatcher)
        try {
            val owner = object : LifecycleOwner {
                override val lifecycle: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
            }
            val attempts = AtomicInteger(0)
            var offline = true
            val loader = TelegramMediaLoader<String>(
                fetchPhotoBytes = { _, _ ->
                    attempts.incrementAndGet()
                    if (offline) throw IOException("offline")
                    sampleJpegBytes
                },
                fetchMediaBytes = { _, _, _ -> null },
                decodePhoto = { "tg-photo-${it.size}" },
                decodeMedia = { null },
                ioDispatcher = mainDispatcher,
            )

            var displayed: String? = null
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            val job = launch(mainDispatcher) {
                loadAvatarUntilReady(
                    lifecycle = owner.lifecycle,
                    current = { displayed },
                    peek = { loader.peekPhoto("user:42", "9001") },
                    load = { loader.loadPhoto("user:42", "9001") },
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

            assertEquals("tg-photo-${sampleJpegBytes.size}", displayed)
            assertEquals(2, attempts.get())
            assertEquals(0, owner.lifecycle.observerCount)

            loader.clearAll()
            offline = true
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            assertEquals("tg-photo-${sampleJpegBytes.size}", displayed)
            assertEquals(2, attempts.get())

            loadAvatarUntilReady(
                lifecycle = owner.lifecycle,
                current = { displayed },
                peek = { loader.peekPhoto("user:42", "9001") },
                load = { loader.loadPhoto("user:42", "9001") },
                onLoaded = { displayed = it },
            )
            assertEquals("tg-photo-${sampleJpegBytes.size}", displayed)
            assertEquals(2, attempts.get())
            assertEquals(0, owner.lifecycle.observerCount)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
