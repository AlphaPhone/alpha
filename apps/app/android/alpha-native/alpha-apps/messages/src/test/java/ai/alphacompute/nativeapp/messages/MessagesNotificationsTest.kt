package ai.alphacompute.nativeapp.messages

import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessagesNotificationsTest {

    private class RecordingNotificationSink : MessagesNotificationSink {
        val channels = mutableListOf<MessagesNotificationChannelSpec>()
        val posted = mutableListOf<IncomingSmsNotificationPayload>()
        val cancelledIds = mutableListOf<Int>()
        var cancelAllCount = 0

        override fun ensureChannel(spec: MessagesNotificationChannelSpec) {
            channels += spec
        }

        override fun post(payload: IncomingSmsNotificationPayload) {
            posted += payload
        }

        override fun cancel(notificationId: Int) {
            cancelledIds += notificationId
        }

        override fun cancelAll() {
            cancelAllCount += 1
        }
    }

    private class NotificationTestSmsProvider(
        var perms: SmsPermissionsSnapshot = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true),
        var threads: List<MessageThread> = emptyList(),
    ) : SmsSystemProvider {
        var writesAllowed = true
        val markedRead = mutableListOf<String>()
        val sent = mutableListOf<Pair<String, String>>()

        override fun permissionsSnapshot(): SmsPermissionsSnapshot = perms

        override fun readSystemThreads(): List<MessageThread>? = if (perms.readSms) threads else null

        override fun markThreadRead(threadId: String): Boolean {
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
            queryUnreadSmsCount = { 5 },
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
        assertEquals(5, maya.badgeCount)

        val unknown = sink.posted[1]
        assertEquals(MessagesNotificationContract.notificationIdForAddress("+16505550199"), unknown.notificationId)
        assertEquals("+1 (650) 555-0199", unknown.title)
        assertEquals("Package delivered", unknown.body)
        assertEquals(5, unknown.badgeCount)
    }

    @Test
    fun notifyIncomingMessagesFallsBackToIncomingCountWhenUnreadQueryReturnsZero() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { true },
            resolveContactName = { null },
            queryUnreadSmsCount = { 0 },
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

    @Test
    fun groupedCodesAndSetupLinksCannotAppearInSmsPreviewsDigestsOrReplyRequests() {
        val sink = RecordingNotificationSink()
        val secretTitle = "Your PIN is 9310"
        val helper = MessagesNotificationHelper(sink, { true }, { secretTitle }, { 2 })
        val bodies = listOf(
            "Your verification code is 482-910",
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
    }

    @Test
    fun multimediaAndTextShareBadgeAndCancellationIdentityAndRedactCodes() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(sink, { true }, { null }, { 2 })
        helper.notifyIncomingMedia("+14155550142", 1_765_240_060_000L)
        helper.notifyIncomingMessages(
            listOf(SmsPersistenceRecord("+14155550142", "Code 453100", 1_765_240_070_000L, 1, 0, 0)),
        )
        assertEquals(2, sink.posted.size)
        assertEquals("Multimedia message", sink.posted.first().body)
        assertFalse(sink.posted.last().body.contains("453100"))
        assertEquals(sink.posted.first().notificationId, sink.posted.last().notificationId)
        assertTrue(sink.posted.all { it.badgeCount == 2 })
        helper.cancelForAddress("+14155550142")
        assertEquals(sink.posted.last().notificationId, sink.cancelledIds.single())
    }

    @Test
    fun notifyIncomingMessagesIsNoOpWhenPostNotificationsPermissionDenied() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { false },
            resolveContactName = { "Maya Lin" },
            queryUnreadSmsCount = { 3 },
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

    @Test
    fun openingThreadsCancelsSenderNotificationAndClearsAllWhenUnreadHitsZero() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { true },
            resolveContactName = { null },
            queryUnreadSmsCount = { 2 },
        )
        val mayaThread = MessageThread(
            id = "sys-thread-10",
            senderName = "Maya Lin",
            phoneNumber = "+14155550142",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_764_750_100L,
            timeLabel = "2:14 PM",
            unreadCount = 2,
            messages = listOf(MessageBubble("sms-1", false, "Hey", "2:14 PM")),
        )
        val samThread = MessageThread(
            id = "sys-thread-11",
            senderName = "Sam Patel",
            phoneNumber = "(415) 555-0188",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_764_750_050L,
            timeLabel = "2:10 PM",
            unreadCount = 1,
            messages = listOf(MessageBubble("sms-2", false, "Door code", "2:10 PM")),
        )
        val blocked = NotificationTestSmsProvider(threads = listOf(mayaThread)).apply { writesAllowed = false }
        val readOnly = MessagesStore(smsProvider = blocked, notificationController = helper)
        readOnly.refreshFromSystemTelephony()
        readOnly.openThread(mayaThread.id)
        assertEquals(2, readOnly.uiState.value.activeThread?.unreadCount)
        assertTrue(sink.cancelledIds.isEmpty())
        assertEquals(0, sink.cancelAllCount)
        val provider = NotificationTestSmsProvider(threads = listOf(mayaThread, samThread))
        val store = MessagesStore(smsProvider = provider, notificationController = helper)

        store.refreshFromSystemTelephony()
        assertEquals(0, sink.cancelAllCount)

        store.openThread("sys-thread-10")
        assertEquals(listOf("sys-thread-10"), provider.markedRead)
        assertEquals(
            listOf(MessagesNotificationContract.notificationIdForAddress("+14155550142")),
            sink.cancelledIds,
        )
        assertEquals(0, sink.cancelAllCount)

        val parsedFromNotif = requireNotNull(
            SmsIntentParser.parse(
                action = "android.intent.action.SENDTO",
                dataUri = "smsto:%2B14155550188",
                smsBodyExtra = null,
                extraText = null,
            ),
        )
        store.startOrOpenChat(
            recipientName = "",
            phoneNumber = requireNotNull(parsedFromNotif.primaryRecipient),
            initialMessage = parsedFromNotif.body,
            userInitiatedSend = false,
        )
        assertEquals("sys-thread-11", store.uiState.value.activeThreadId)
        assertTrue(provider.sent.isEmpty())
        assertEquals(listOf("sys-thread-10", "sys-thread-11"), provider.markedRead)
        assertEquals(
            listOf(
                MessagesNotificationContract.notificationIdForAddress("+14155550142"),
                MessagesNotificationContract.notificationIdForAddress("(415) 555-0188"),
            ),
            sink.cancelledIds,
        )
        assertEquals(1, sink.cancelAllCount)
    }

    @Test
    fun refreshFromSystemTelephonyCancelsAllOnlyWhenGrantedAndUnreadIsZero() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { true },
            resolveContactName = { null },
            queryUnreadSmsCount = { 0 },
        )
        val provider = NotificationTestSmsProvider(
            perms = SmsPermissionsSnapshot(readSms = false, sendSms = false, readContacts = false),
            threads = emptyList(),
        )
        val store = MessagesStore(smsProvider = provider, notificationController = helper)

        store.refreshFromSystemTelephony()
        assertEquals(0, sink.cancelAllCount)

        provider.perms = SmsPermissionsSnapshot(readSms = true, sendSms = true, readContacts = true)
        provider.threads = listOf(
            MessageThread(
                id = "sys-thread-20",
                senderName = "Elena",
                phoneNumber = "+16505550131",
                transport = MessageTransportKind.SMS,
                lastUpdatedEpochSec = 1_764_750_200L,
                timeLabel = "3:00 PM",
                unreadCount = 0,
                messages = listOf(MessageBubble("sms-9", false, "All set", "3:00 PM")),
            ),
        )
        store.refreshFromSystemTelephony()
        assertEquals(1, sink.cancelAllCount)
    }
}
