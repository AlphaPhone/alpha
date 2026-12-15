package ai.alphacompute.nativeapp.messages

import android.app.NotificationManager
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesNotificationsTest {

    private class RecordingNotificationSink : MessagesNotificationSink {
        val channels = mutableListOf<MessagesNotificationChannelSpec>()
        val posted = mutableListOf<IncomingSmsNotificationPayload>()
        val cancelled = mutableListOf<MessageNotice>()

        override fun ensureChannel(spec: MessagesNotificationChannelSpec) {
            channels += spec
        }

        override fun post(payload: IncomingSmsNotificationPayload) {
            posted += payload
        }

        override fun cancel(notice: MessageNotice) {
            cancelled += notice
        }
    }

    private class NotificationTestSmsProvider(
        var perms: SmsPermissionsSnapshot = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true),
        var threads: List<MessageThread> = emptyList(),
    ) : SmsSystemProvider {
        var earlier = false
        var writesAllowed = true
        var unavailable = false
        val markedRead = mutableListOf<String>()
        val sent = mutableListOf<Pair<String, String>>()

        override fun permissionsSnapshot(): SmsPermissionsSnapshot = perms

        override fun readPage(limit: Int, activeThreadId: String?, target: MessageNotice?): MessagePage? =
            if (perms.readSms && !unavailable) MessagePage(threads, earlier = earlier) else null

        override fun markShownRead(threadId: String, notice: MessageNotice): Boolean {
            markedRead += threadId
            return writesAllowed
        }

        override fun sendUserInitiatedSms(
            destinationAddress: String,
            body: String,
            userInitiatedTap: Boolean,
        ): SmsDispatchOutcome {
            if (!userInitiatedTap) return SmsDispatchOutcome.BLOCKED_SAFETY_GATE
            sent += destinationAddress to body
            return SmsDispatchOutcome.SENT_VIA_CARRIER
        }
    }

    @Test
    fun channelSpecUsesHighImportanceAndBadgesAndSdkPermissionThreshold() {
        val spec = MessagesNotificationContract.defaultChannelSpec
        assertEquals("alpha_incoming_sms", spec.id)
        assertEquals("Messages", spec.name)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, spec.importance)
        assertTrue(spec.showBadge)

        assertFalse(MessagesNotificationContract.isPostNotificationsRuntimeCheckRequired(32))
        assertTrue(MessagesNotificationContract.isPostNotificationsRuntimeCheckRequired(33))
        assertTrue(MessagesNotificationContract.isPostNotificationsRuntimeCheckRequired(36))
    }

    @Test
    fun canonicalAddressKeyNormalizesPhoneFormatsAndFormatsDisplayNumbers() {
        val idE164 = MessagesNotificationContract.notificationIdForAddress("+14155550142")
        val idFormatted = MessagesNotificationContract.notificationIdForAddress("(415) 555-0142")
        val idDashed = MessagesNotificationContract.notificationIdForAddress("415-555-0142")
        val idOther = MessagesNotificationContract.notificationIdForAddress("+16505550199")

        assertNotEquals(idE164, MessagesNotificationContract.notificationIdForAddress("+44 415 555 0142"))
        assertNotEquals(MessagesNotificationContract.notificationIdForAddress("125550142"),
            MessagesNotificationContract.notificationIdForAddress("225550142"))
        assertEquals(idE164, idFormatted)
        assertEquals(idE164, idDashed)
        assertNotEquals(idE164, idOther)
        assertNotEquals(idE164, MessagesNotificationContract.notificationIdForAddress("+444155550142"))
        assertNotEquals(
            MessagesNotificationContract.canonicalAddressKey("69876543"),
            MessagesNotificationContract.canonicalAddressKey("79876543"),
        )
        assertTrue(idE164 > 0)

        assertEquals("(415) 555-0142", MessagesNotificationContract.formatAddressForDisplay("4155550142"))
        assertEquals("+1 (415) 555-0142", MessagesNotificationContract.formatAddressForDisplay("+14155550142"))
        assertEquals("88421", MessagesNotificationContract.formatAddressForDisplay("88421"))
        assertEquals("AlphaBank", MessagesNotificationContract.formatAddressForDisplay("AlphaBank"))
        assertEquals("Messages", MessagesNotificationContract.formatAddressForDisplay("   "))
    }

    @Test
    fun notifyIncomingMessagesResolvesContactFallbackSetsBadgeAndGroupsSameSender() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { true },
            resolveContactName = { address ->
                if (address.filter(Char::isDigit).endsWith("4155550142")) "Maya Lin" else null
            },
            queryUnreadSmsCountForAddress = { address ->
                if (address.filter(Char::isDigit).endsWith("4155550142")) 3 else 2
            },
        )

        val posted = helper.notifyIncomingMessages(
            listOf(
                SmsPersistenceRecord("+14155550142", "Heading over now", 1_764_750_000_000L, 1, 0, 0),
                SmsPersistenceRecord("(415) 555-0142", "See you in five", 1_764_750_005_000L, 1, 0, 0),
                SmsPersistenceRecord("+16505550199", "Package delivered", 1_764_750_010_000L, 1, 0, 0),
            ),
        )

        assertEquals(1, sink.channels.size)
        assertEquals(MessagesNotificationContract.defaultChannelSpec, sink.channels.single())
        assertEquals(2, posted.size)
        assertEquals(2, sink.posted.size)

        val maya = sink.posted[0]
        assertEquals(MessagesNotificationContract.notificationIdForAddress("+14155550142"), maya.notificationId)
        assertEquals("alpha_incoming_sms", maya.channelId)
        assertEquals("Maya Lin", maya.title)
        assertEquals("Heading over now\nSee you in five", maya.body)
        assertEquals(1_764_750_005_000L, maya.timestampMs)
        assertEquals(3, maya.badgeCount)

        val unknown = sink.posted[1]
        assertEquals(MessagesNotificationContract.notificationIdForAddress("+16505550199"), unknown.notificationId)
        assertEquals("+1 (650) 555-0199", unknown.title)
        assertEquals("Package delivered", unknown.body)
        assertEquals(2, unknown.badgeCount)
        assertEquals(5, sink.posted.sumOf { it.badgeCount })
    }

    @Test
    fun countUnreadForAddressMatchesCanonicalPhoneFormatsAndShortcodes() {
        val unreadAddresses = listOf(
            "+14155550142",
            "(415) 555-0142",
            "415-555-0142",
            "+16505550199",
            "88421",
            "AlphaBank",
        )
        assertEquals(3, MessagesNotificationContract.countUnreadForAddress(unreadAddresses, "4155550142"))
        assertEquals(1, MessagesNotificationContract.countUnreadForAddress(unreadAddresses, "(650) 555-0199"))
        assertEquals(1, MessagesNotificationContract.countUnreadForAddress(unreadAddresses, "88421"))
        assertEquals(1, MessagesNotificationContract.countUnreadForAddress(unreadAddresses, "alphabank"))
        assertEquals(0, MessagesNotificationContract.countUnreadForAddress(unreadAddresses, "   "))
    }

    @Test
    fun notifyIncomingMessagesFallsBackToIncomingCountWhenUnreadQueryReturnsZero() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { true },
            resolveContactName = { null },
            queryUnreadSmsCountForAddress = { 0 },
        )

        val posted = helper.notifyIncomingMessages(
            listOf(
                SmsPersistenceRecord("4155550188", "   ", 1_764_750_020_000L, 1, 0, 0),
            ),
        )

        assertEquals(1, posted.size)
        assertEquals("(415) 555-0188", posted.single().title)
        assertEquals("New text message", posted.single().body)
        assertEquals(1, posted.single().badgeCount)
    }

    // spec/app/notices/collection.md, "The native digest respects the owner's per-app summary choices"
    @Test
    fun groupedCodesAndSetupLinksCannotAppearInSmsPreviewsDigestsOrReplyRequests() {
        val sink = RecordingNotificationSink()
        val secretTitle = "Your PIN is 9310"
        val helper = MessagesNotificationHelper(sink, { true }, { secretTitle }, { 2 })
        val bodies = listOf(
            "Your verification code is 482-910",
            "Your verification code is A1B2C3",
            "Your Apple ID code is A1B2C3",
            "48 29 10 is your WhatsApp code",
            "Verification code:\nEnter A1B2C3 to continue.",
            "Your verification code is 48\u200B29\u200B10",
            "Use OTP ４８２ ９１０",
            "SGNL://linkdevice?uuid=sample&pub_key=sample",
            "tg://login?token=sample",
        )
        helper.notifyIncomingMessages(bodies.map { SmsPersistenceRecord("+14155550142", it, 1L, 1, 0, 0) })
        helper.notifyIncomingMedia("+14155550142", 2L)
        assertTrue(sink.posted.all { it.title == "New message" })
        assertEquals(List(bodies.size) { "Private message" }.joinToString("\n"), sink.posted.first().body)
        for (body in bodies) {
            val thread = MessageThread(
                id = "sys-thread-1",
                senderName = "Maya",
                phoneNumber = "+14155550142",
                transport = MessageTransportKind.SMS,
                lastUpdatedEpochSec = 20L,
                timeLabel = "Now",
                unreadCount = 1,
                messages = listOf(MessageBubble("old", true, body, "Earlier")) +
                    List(4) { MessageBubble("regular$it", false, "How are you?", "Now") },
            )
            assertTrue(MessagesOrganizer.looksLikeSensitiveOtp(thread))
            assertFalse(MessagesReplyDraftCodec.canDraftForThread(thread))
            val digest = requireNotNull(MessagesOrganizer.buildGroupedNotificationSummary(listOf(thread)))
            assertTrue(digest.contains("redacted"))
            val hinted = thread.copy(messages = thread.messages.drop(1), notificationDigestHint = body)
            assertTrue(MessagesOrganizer.looksLikeSensitiveOtp(hinted))
        }
        val offer = "Your promo code is A1B2C3"
        helper.notifyIncomingMessages(listOf(SmsPersistenceRecord("+14155550142", offer, 3L, 1, 0, 0)))
        assertEquals(offer, sink.posted.last().body)
    }

    // spec/app/notices/collection.md, "The native digest respects the owner's per-app summary choices"
    @Test
    fun aLabelAndValueInSeparateFieldsCannotEscapeThroughMessages() {
        val phone = "+14155550142"
        val target = MessageNotice(false, 42, 2L)
        fun post(sender: String, vararg bodies: String): IncomingSmsNotificationPayload {
            val helper = MessagesNotificationHelper(RecordingNotificationSink(), { true }, { sender }, { 1 })
            return helper.notifyIncomingMessages(bodies.mapIndexed { index, body ->
                SmsPersistenceRecord(phone, body, target.atMs - bodies.lastIndex + index, 1, 0, 0,
                    if (index == bodies.lastIndex) target else null)
            }).single()
        }
        for (notice in listOf(
            post("Verification code", "A1B2C3"),
            post("Verification code", "An update", "A1B2C3"),
            post("A1B2C3", "is your login code"),
            post("Maya", "Verification code", "A1B2C3"),
            post("Balance", "-$14.20"),
        )) {
            assertEquals("New message", notice.title)
            assertEquals("Private message", notice.body)
            assertEquals(target, notice.notice)
        }
        assertEquals("A1B2C3", post("Discount code", "A1B2C3").body)
        val ordinary = MessageThread(
            id = "sys-thread-42", senderName = "Maya", phoneNumber = phone,
            transport = MessageTransportKind.SMS, lastUpdatedEpochSec = 20L, timeLabel = "Now", unreadCount = 0,
            messages = listOf(MessageBubble("value", false, "A1B2C3", "Now")),
        )
        val labeled = ordinary.copy(senderName = "Verification code")
        for (thread in listOf(
            labeled,
            labeled.copy(messages = emptyList(), notificationDigestHint = "A1B2C3"),
            ordinary.copy(messages = listOf(MessageBubble("label", false, "Verification code", "Earlier")) + ordinary.messages),
        )) {
            assertTrue(MessagesOrganizer.looksLikeSensitiveOtp(thread))
            assertFalse(MessagesReplyDraftCodec.canDraftForThread(thread))
            assertFalse(thread.canOpenReadConversation())
            val summary = MessagesOrganizer.buildGroupedNotificationSummary(listOf(thread.copy(unreadCount = 1)))
            assertEquals("1 unread · 1 verification code redacted", summary)
        }
        val label = " Verification code"
        val clipped = "x".repeat(MessagesReplyDraftCodec.PARTICIPANT_MAX_UNITS - label.length) + label
        val changedByClipping = ordinary.copy(senderName = "$clipped updates")
        assertFalse(changedByClipping.privateContent)
        assertFalse(MessagesReplyDraftCodec.canDraftForThread(changedByClipping))
        val balance = ordinary.copy(senderName = "Balance", messages = listOf(MessageBubble("value", false, "-$14.20", "Now")))
        assertFalse(MessagesOrganizer.looksLikeSensitiveOtp(balance))
        assertTrue(balance.privateContent)
        assertFalse(ordinary.copy(senderName = "Discount code").privateContent)
    }

    // spec/app/notices/collection.md, "The native digest respects the owner's per-app summary choices"
    @Test
    fun financialAlertsStayPrivateWithoutBecomingVerificationCodesOrDisablingNormalConversations() {
        val phone = "+14155550142"
        val alert = "Charged $84.13"
        val ordinary = "Spent 45 minutes writing"
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(sink, { true }, { alert }, { 2 })
        helper.notifyIncomingMessages(listOf(SmsPersistenceRecord(phone, alert, 1L, 1, 0, 0)))
        helper.notifyIncomingMedia(phone, 2L)
        assertTrue(sink.posted.all { it.title == "New message" })
        assertEquals("Private message", sink.posted.first().body)

        val normal = MessageThread(
            id = "sys-thread-749", senderName = "Maya", phoneNumber = phone,
            transport = MessageTransportKind.SMS, lastUpdatedEpochSec = 20L, timeLabel = "Now", unreadCount = 0,
            messages = listOf(MessageBubble("in", false, ordinary, "Now")),
        )
        val mounts = MessagesScreenMounts { 800f }
        for (thread in listOf(
            normal.copy(senderName = alert),
            normal.copy(notificationDigestHint = "Payment received"),
            normal.copy(messages = listOf(MessageBubble("in", false, "Deposit received: $75", "Now"))),
            normal.copy(messages = listOf(MessageBubble("in", false, "Balance: -$14.20", "Now"))),
            normal.copy(phoneNumber = "55311", messages = listOf(MessageBubble("in", false, "Transfer of $1980", "Now"))),
            normal.copy(messages = listOf(MessageBubble("prior", false, alert, "Earlier")) + normal.messages),
            normal.copy(messages = listOf(MessageBubble("alert", false, alert, "Earlier")) +
                List(MessagesReplyDraftCodec.MAX_TURNS) { normal.messages.single().copy(id = "recent-$it") }),
        )) {
            assertFalse(MessagesOrganizer.looksLikeSensitiveOtp(thread))
            assertFalse(thread.canOpenReadConversation())
            assertFalse(MessagesReplyDraftCodec.canDraftForThread(thread))
            val summary = MessagesOrganizer.buildGroupedNotificationSummary(listOf(thread.copy(unreadCount = 1)))
            assertEquals("1 unread · Private message", summary)
            val store = MessagesStore(initialThreads = listOf(thread))
            store.openThread(thread.id)
            val shown = store.uiState.value
            assertEquals(thread, shown.activeThread)
            assertNull(store.messagesScreenSurface(requireNotNull(mounts.frame(shown)), mounts))
            val context = MessagesContextBuilder.fromState(shown)
            assertTrue(context.sensitive)
            assertNull(context.focusedEntityId)
            assertEquals("/messages/thread/redacted", context.route)
            assertEquals("Private conversation", context.summary)
        }
        assertTrue(normal.canOpenReadConversation())
        assertTrue(MessagesReplyDraftCodec.canDraftForThread(normal))
        val store = MessagesStore(initialThreads = listOf(normal))
        store.openThread(normal.id)
        val shown = store.uiState.value
        assertTrue(store.messagesScreenSurface(requireNotNull(mounts.frame(shown)), mounts) != null)
        assertFalse(MessagesContextBuilder.fromState(shown).sensitive)
        assertEquals("1 unread · Maya: $ordinary", MessagesOrganizer.buildGroupedNotificationSummary(listOf(normal.copy(unreadCount = 1))))
    }

    @Test
    fun multimediaAndTextShareBadgeButKeepDistinctReadReceiptsAndRedactCodes() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(sink, { true }, { null }, { 2 })
        val media = MessageNotice(true, 42, 1_765_240_060_000L)
        val text = MessageNotice(false, 42, 1_765_240_070_000L)
        helper.notifyIncomingMedia("+14155550142", media.atMs, media)
        helper.notifyIncomingMessages(
            listOf(SmsPersistenceRecord("+14155550142", "Code 453100", text.atMs, 1, 0, 0, text)),
        )
        assertEquals(2, sink.posted.size)
        assertEquals("Multimedia message", sink.posted.first().body)
        assertFalse(sink.posted.last().body.contains("453100"))
        assertEquals(sink.posted.first().notificationId, sink.posted.last().notificationId)
        assertTrue(sink.posted.all { it.badgeCount == 2 })
        assertEquals(listOf(media, text), sink.posted.map { it.notice })
        helper.cancelShown(text)
        assertEquals(text, sink.cancelled.single())
    }

    @Test
    fun notifyIncomingMessagesIsNoOpWhenPostNotificationsPermissionDenied() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { false },
            resolveContactName = { "Maya Lin" },
            queryUnreadSmsCountForAddress = { 3 },
        )

        val posted = helper.notifyIncomingMessages(
            listOf(
                SmsPersistenceRecord("+14155550142", "Ping", 1_764_750_030_000L, 1, 0, 0),
            ),
        )

        assertTrue(posted.isEmpty())
        assertTrue(sink.channels.isEmpty())
        assertTrue(sink.posted.isEmpty())
    }

    private fun unreadThread(threadId: String, address: String, vararg rows: MessageNotice) = MessageThread(
        threadId, "Maya", address, MessageTransportKind.SMS, 120L, "Now", rows.size,
        messages = rows.map { MessageBubble(it.messageId, false, "Hey", "Now", unread = true, notice = it) },
    )

    // spec/app/messages/index.md, "A message notification opens its exact conversation once access is available"
    @Test
    fun readingAnIncomingRowWhileItIsBeingDeliveredCancelsOnlyAfterItsPost() = runTest {
        for (mms in listOf(false, true)) {
            val notice = MessageNotice(mms, 42, 24_000)
            val address = "+14155550142"
            val thread = unreadThread("sys-thread-31", address, notice)
            val provider = NotificationTestSmsProvider(threads = listOf(thread))
            val sink = RecordingNotificationSink()
            val notifications = MessagesNotificationHelper(sink, { true }, { null }, { 1 })
            val store = MessagesStore(provider, notificationController = notifications)
            store.refreshFromSystemTelephony()
            store.openThread(thread.id)
            val read = withContext(providerWrites) {
                val pending = this@runTest.async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                    store.acknowledgeShown(store.uiState.value, setOf(notice.messageId))
                }
                assertTrue(sink.cancelled.isEmpty())
                if (mms) {
                    notifications.notifyIncomingMedia(address, notice.atMs, notice)
                } else {
                    notifications.notifyIncomingMessages(
                        listOf(SmsPersistenceRecord(address, "Hello", notice.atMs, 1, 0, 0, notice)),
                    )
                }
                pending
            }
            read.await()
            assertEquals(notice, sink.posted.single().notice)
            assertEquals(listOf(thread.id), provider.markedRead)
            assertEquals(listOf(notice), sink.cancelled)
            assertEquals(0, store.uiState.value.activeThread?.unreadCount)
        }
    }

    // spec/app/messages/index.md, "A message notification opens its exact conversation once access is available"
    @Test
    fun privateTapUsesExactReceivedMessageEvenForDuplicateSenderOrGroup() = runTest {
        val notice = MessageNotice(true, 12, 42_000)
        val old = MessageNotice(true, 10, 38_000)
        val direct = unreadThread("sys-thread-31", "+14155550142", old)
        val group = unreadThread("sys-thread-12", "+14155550142, +14155550188", notice)
        val provider = NotificationTestSmsProvider(threads = listOf(direct, group)).apply { earlier = true }
        val sink = RecordingNotificationSink()
        val store = MessagesStore(provider, notificationController = MessagesNotificationHelper(sink, { true }, { null }, { 2 }))
        store.refreshFromSystemTelephony()
        store.updateSearch("Not on screen")
        assertNull(MessageNotice.fromEntry("ai.alphacompute.nativeapp.messages.MessagesActivity", notice.route))
        assertNull(MessageNotice.fromEntry(MessageNotice.ENTRY, notice.route + "?wrong"))
        assertEquals(notice, MessageNotice.fromEntry(MessageNotice.ENTRY, notice.route))
        assertFalse(store.openNotice(notice.copy(atMs = 41_000)))
        assertFalse(store.openNotice(notice.copy(mms = false)))
        assertTrue(store.uiState.value.noticeMissing)
        assertNull(store.uiState.value.activeThread)
        assertTrue(store.openNotice(notice))
        assertEquals(group, store.uiState.value.activeThread)
        assertTrue(provider.markedRead.isEmpty())
        assertTrue(provider.sent.isEmpty())
        store.acknowledgeShown(store.uiState.value, setOf(notice.messageId), Dispatchers.Unconfined)
        assertEquals(listOf(group.id), provider.markedRead)
        assertEquals(listOf(notice), sink.cancelled)
        assertEquals(0, store.uiState.value.activeThread?.unreadCount)
        assertEquals(1, store.uiState.value.threads.first { it.id == direct.id }.unreadCount)
        val shown = store.uiState.value
        store.acknowledgeShown(shown, setOf(notice.messageId), Dispatchers.Unconfined)
        assertEquals(listOf(notice), sink.cancelled)
        assertTrue(store.canLoadEarlier(shown, EarlierPage.MESSAGES))
        assertTrue(store.openNotice(notice))
        assertFalse(store.canLoadEarlier(store.uiState.value, EarlierPage.MESSAGES))
        repeat(2) { store.acknowledgeShown(store.uiState.value, setOf(notice.messageId), Dispatchers.Unconfined) }
        assertEquals(listOf(notice, notice), sink.cancelled)
        assertEquals(listOf(group.id), provider.markedRead)
        assertTrue(store.canLoadEarlier(store.uiState.value, EarlierPage.MESSAGES))
    }

    @Test
    fun senderSelectionUsesWholeNumbersAndAcknowledgesOnlyTheRowsActuallyShown() = runTest {
        val maya = MessageNotice(false, 10, 20_000)
        val sam = MessageNotice(false, 11, 21_000)
        val mayaThread = unreadThread("sys-thread-10", "+14155550142", maya, MessageNotice(false, 44, 24_000))
        val samThread = unreadThread("sys-thread-11", "(415) 555-0188", sam).copy(senderName = "Sam")
        val provider = NotificationTestSmsProvider(threads = listOf(mayaThread, samThread))
        val sink = RecordingNotificationSink()
        val store = MessagesStore(provider, notificationController = MessagesNotificationHelper(sink, { true }, { null }, { 2 }))
        store.refreshFromSystemTelephony()
        store.openThread(mayaThread.id)
        assertTrue(provider.markedRead.isEmpty())
        store.acknowledgeShown(store.uiState.value, setOf(maya.messageId), Dispatchers.Unconfined)
        val parsed = requireNotNull(SmsIntentParser.parse(
            action = "android.intent.action.SENDTO",
            dataUri = "smsto:%2B14155550188",
            smsBodyExtra = null,
            extraText = null,
        ))
        store.startOrOpenChat("", requireNotNull(parsed.primaryRecipient), parsed.body)
        assertEquals(samThread.id, store.uiState.value.activeThreadId)
        assertEquals(listOf(maya), sink.cancelled)
        store.acknowledgeShown(store.uiState.value, setOf(sam.messageId), Dispatchers.Unconfined)
        assertEquals(listOf(mayaThread.id, samThread.id), provider.markedRead)
        assertEquals(listOf(maya, sam), sink.cancelled)

        val otherArea = unreadThread("sys-thread-12", "+16505550142", MessageNotice(false, 12, 22_000))
        val sameName = unreadThread("sys-thread-13", "+14155550143", MessageNotice(false, 13, 23_000))
        for (other in listOf(otherArea, sameName)) {
            provider.threads = listOf(mayaThread, other)
            store.refreshFromSystemTelephony()
            store.startOrOpenChat(other.senderName, other.phoneNumber, "Draft only")
            assertEquals(other.id, store.uiState.value.activeThreadId)
            assertEquals("Draft only", store.uiState.value.composerText)
            val shown = requireNotNull(other.messages.single().notice)
            store.acknowledgeShown(store.uiState.value, setOf(shown.messageId), Dispatchers.Unconfined)
            assertEquals(other.id, provider.markedRead.last())
            assertEquals(2, store.uiState.value.threads.first { it.id == mayaThread.id }.unreadCount)
            assertEquals(shown, sink.cancelled.last())
            assertTrue(provider.sent.isEmpty())
        }
        provider.threads = listOf(mayaThread, otherArea)
        store.refreshFromSystemTelephony()
        store.startOrOpenChat("", otherArea.phoneNumber, "Test", userInitiatedSend = true)
        assertEquals(listOf(otherArea.phoneNumber to "Test"), provider.sent)
    }

    @Test
    fun onlyVisibleUnreadRowsAreAcknowledgedAndRoleLossKeepsNotifications() = runTest {
        val older = MessageNotice(false, 41, 22_000)
        val newer = MessageNotice(false, 42, 24_000)
        val thread = unreadThread("sys-thread-8", "+14155550142", older, newer)
        val provider = NotificationTestSmsProvider(threads = listOf(thread))
        val sink = RecordingNotificationSink()
        val store = MessagesStore(provider, notificationController = MessagesNotificationHelper(sink, { true }, { null }, { 2 }))
        store.refreshFromSystemTelephony()
        store.openThread(thread.id)
        assertTrue(provider.markedRead.isEmpty())
        val drawn = store.uiState.value
        provider.writesAllowed = false
        store.acknowledgeShown(drawn, setOf(newer.messageId), Dispatchers.Unconfined)
        assertEquals(2, store.uiState.value.activeThread?.unreadCount)
        assertTrue(sink.cancelled.isEmpty())
        provider.writesAllowed = true
        store.acknowledgeShown(drawn, setOf(newer.messageId, "sms-45"), Dispatchers.Unconfined)
        assertEquals(1, store.uiState.value.activeThread?.unreadCount)
        assertEquals(listOf(newer), sink.cancelled)
        val filter = requireNotNull(newer.readFilter(thread.id))
        assertTrue(filter.first.contains("read=0 AND type=1"))
        assertEquals(listOf("42", "24000", "8"), filter.second.toList())
        assertEquals(listOf("42", "24", "8"), newer.copy(mms = true).readFilter(thread.id)?.second?.toList())
        assertNull(newer.readFilter("sys-thread-mms-42"))
    }

    @Test
    fun leavingOrRefreshingTheConversationInvalidatesDelayedReadWork() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val first = MessageNotice(false, 22, 42_000)
        val latest = MessageNotice(false, 23, 43_000)
        val thread = unreadThread("sys-thread-17", "+14155550142", first)
        val provider = NotificationTestSmsProvider(threads = listOf(thread))
        val store = MessagesStore(provider)
        store.refreshFromSystemTelephony()
        store.openThread(thread.id)
        val before = store.uiState.value
        val stale = async(start = CoroutineStart.UNDISPATCHED) {
            store.acknowledgeShown(before, setOf(first.messageId), dispatcher)
        }
        store.closeThread()
        store.openThread(thread.id)
        stale.await()
        val opened = store.uiState.value
        provider.threads = listOf(unreadThread(thread.id, thread.phoneNumber, first, latest))
        store.refreshFromSystemTelephony()
        store.acknowledgeShown(opened, setOf(first.messageId), dispatcher)
        store.acknowledgeShown(store.uiState.value, setOf(latest.messageId), dispatcher) { false }
        provider.perms = SmsPermissionsSnapshot()
        store.acknowledgeShown(store.uiState.value, setOf(first.messageId), dispatcher)
        assertTrue(provider.markedRead.isEmpty())
    }

    @Test
    fun unavailableProviderNeverBecomesAnEmptySuccessOrClearsNotices() {
        val notice = MessageNotice(false, 41, 22_000)
        val thread = unreadThread("sys-thread-32", "+14155550142", notice)
        val provider = NotificationTestSmsProvider(threads = listOf(thread))
        val sink = RecordingNotificationSink()
        val store = MessagesStore(provider, notificationController = MessagesNotificationHelper(sink, { true }, { null }, { 1 }))
        store.refreshFromSystemTelephony()
        provider.unavailable = true
        store.refreshFromSystemTelephony()
        assertEquals(MessagesDataSource.PROVIDER_UNAVAILABLE, store.uiState.value.dataSource)
        assertEquals(thread, store.uiState.value.threads.single())
        assertFalse(store.openNotice(notice))
        provider.perms = SmsPermissionsSnapshot()
        store.refreshFromSystemTelephony()
        assertTrue(store.uiState.value.threads.isEmpty())
        assertTrue(sink.cancelled.isEmpty())
    }

    @Test
    fun aTapOutsideTheRecentWindowFetchesTheRowAndItsOwnConversation() {
        val rows = (1L..405L).map {
            RawSmsRow(it.toString(), if (it < 204) "4" else "7", "123", "Hi", it, 1, false)
        }.reversed()
        fun load(query: MessageQuery) = if (query.mms) emptyList() else rows.filter {
            (query.thread == null || query.thread.toString() == it.threadId) &&
                (query.target == null || query.target == it.notice)
        }.take(query.limit)
        val first = loadMessageRows(MESSAGE_PAGE_SIZE, null, null, ::load)
        assertTrue(first.more)
        assertEquals(200, first.rows.size)
        val target = requireNotNull(rows.last().notice)
        val tapped = loadMessageRows(MESSAGE_PAGE_SIZE, null, target, ::load)
        assertTrue(tapped.earlier)
        assertEquals(1, tapped.rows.count { it.notice == target })
        assertTrue(tapped.rows.any { it.id == "203" })
        val complete = loadMessageRows(600, "sys-thread-4", target, ::load)
        assertFalse(complete.earlier)
        assertFalse(complete.more)
        assertEquals(rows.size, complete.rows.size)
    }

    @Test
    fun refreshMarksActiveOpenThreadReadAndCancelsNotificationWhenForeground() = runTest {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(sink, { true }, { null }, { 1 })
        val incoming = MessageNotice(false, 2, 1_764_750_200_000L)
        val thread = unreadThread("sys-thread-30", "+14155550142", incoming)
        val provider = NotificationTestSmsProvider(threads = listOf(thread.copy(unreadCount = 0, messages = emptyList())))
        val store = MessagesStore(smsProvider = provider, notificationController = helper)
        store.refreshFromSystemTelephony()
        store.openThread(thread.id)
        provider.threads = listOf(thread)

        store.refreshFromSystemTelephony()
        val background = store.uiState.value
        store.acknowledgeShown(background, setOf(incoming.messageId), Dispatchers.Unconfined) { false }
        assertEquals(1, store.uiState.value.activeThread?.unreadCount)
        assertTrue(provider.markedRead.isEmpty())
        assertTrue(sink.cancelled.isEmpty())

        store.refreshFromSystemTelephony()
        val foreground = store.uiState.value
        store.acknowledgeShown(foreground, emptySet(), Dispatchers.Unconfined)
        assertTrue(provider.markedRead.isEmpty())
        store.acknowledgeShown(foreground, setOf(incoming.messageId), Dispatchers.Unconfined)
        assertEquals(0, store.uiState.value.activeThread?.unreadCount)
        assertEquals(listOf(thread.id), provider.markedRead)
        assertEquals(listOf(incoming), sink.cancelled)
    }

    @Test
    fun backReturnsToResultsThenClearsSearchAndRejectsStaleOrModalFrames() {
        val thread = unreadThread("sys-thread-30", "+14155550142", MessageNotice(false, 2, 5_000))
        val store = MessagesStore(NotificationTestSmsProvider(threads = listOf(thread)))
        store.refreshFromSystemTelephony()
        store.updateSearch("Maya")
        val results = store.uiState.value
        store.openThread(thread.id)
        assertFalse(store.back(results))
        assertTrue(store.back(store.uiState.value))
        assertEquals("Maya", store.uiState.value.searchQuery)
        store.setNewChatDialogOpen(true)
        assertFalse(store.back(store.uiState.value))
        store.setNewChatDialogOpen(false)
        assertTrue(store.back(store.uiState.value))
        assertEquals("", store.uiState.value.searchQuery)
        assertFalse(store.back(store.uiState.value))
    }
}
