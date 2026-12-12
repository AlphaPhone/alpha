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
        val markedRead = mutableListOf<String>()
        val sent = mutableListOf<Pair<String, String>>()

        override fun permissionsSnapshot(): SmsPermissionsSnapshot = perms

        override fun readSystemThreads(): List<MessageThread>? = if (perms.readSms) threads else null

        override fun markThreadRead(threadId: String): Boolean {
            markedRead += threadId
            return true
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

    @Test
    fun openingThreadsCancelsSenderNotificationAndClearsAllWhenUnreadHitsZero() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { true },
            resolveContactName = { null },
            queryUnreadSmsCountForAddress = { 2 },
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
        val otherArea = mayaThread.copy(id = "sys-thread-12", phoneNumber = "+16505550142")
        val sameName = mayaThread.copy(id = "sys-thread-13", phoneNumber = "+14155550143")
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

        for (other in listOf(otherArea, sameName)) {
            provider.threads = listOf(mayaThread, other)
            store.refreshFromSystemTelephony()
            store.startOrOpenChat(other.senderName, other.phoneNumber, "Draft only")
            assertEquals(other.id, store.uiState.value.activeThreadId)
            assertEquals("Draft only", store.uiState.value.composerText)
            assertEquals(other.id, provider.markedRead.last())
            assertEquals(2, store.uiState.value.threads.first { it.id == mayaThread.id }.unreadCount)
            assertEquals(MessagesNotificationContract.notificationIdForAddress(other.phoneNumber), sink.cancelledIds.last())
            assertEquals(1, sink.cancelAllCount)
            assertTrue(provider.sent.isEmpty())
        }
        store.startOrOpenChat("", otherArea.phoneNumber, "Test", userInitiatedSend = true)
        assertEquals(listOf(otherArea.phoneNumber to "Test"), provider.sent)
    }

    @Test
    fun refreshFromSystemTelephonyCancelsAllOnlyWhenGrantedAndUnreadIsZero() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { true },
            resolveContactName = { null },
            queryUnreadSmsCountForAddress = { 0 },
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

    @Test
    fun refreshMarksActiveOpenThreadReadAndCancelsNotificationWhenForeground() {
        val sink = RecordingNotificationSink()
        val helper = MessagesNotificationHelper(
            sink = sink,
            hasPostNotificationsPermission = { true },
            resolveContactName = { null },
            queryUnreadSmsCountForAddress = { 1 },
        )
        val mayaInitial = MessageThread(
            id = "sys-thread-30",
            senderName = "Maya Lin",
            phoneNumber = "+14155550142",
            transport = MessageTransportKind.SMS,
            lastUpdatedEpochSec = 1_764_750_100L,
            timeLabel = "2:14 PM",
            unreadCount = 0,
            messages = listOf(MessageBubble("sms-1", false, "Hey", "2:14 PM")),
        )
        val provider = NotificationTestSmsProvider(threads = listOf(mayaInitial))
        val store = MessagesStore(smsProvider = provider, notificationController = helper)

        store.refreshFromSystemTelephony()
        store.openThread("sys-thread-30")
        provider.markedRead.clear()
        sink.cancelledIds.clear()
        sink.cancelAllCount = 0

        provider.threads = listOf(
            mayaInitial.copy(
                unreadCount = 1,
                lastUpdatedEpochSec = 1_764_750_200L,
                messages = mayaInitial.messages + MessageBubble("sms-2", false, "Here now", "2:16 PM"),
            ),
        )

        store.refreshFromSystemTelephony(markActiveThreadRead = false)
        assertEquals(1, store.uiState.value.activeThread?.unreadCount)
        assertTrue(provider.markedRead.isEmpty())
        assertTrue(sink.cancelledIds.isEmpty())
        assertEquals(0, sink.cancelAllCount)

        store.refreshFromSystemTelephony(markActiveThreadRead = true)
        assertEquals(0, store.uiState.value.activeThread?.unreadCount)
        assertEquals(listOf("sys-thread-30"), provider.markedRead)
        assertEquals(
            listOf(MessagesNotificationContract.notificationIdForAddress("+14155550142")),
            sink.cancelledIds,
        )
        assertEquals(1, sink.cancelAllCount)
    }
}
