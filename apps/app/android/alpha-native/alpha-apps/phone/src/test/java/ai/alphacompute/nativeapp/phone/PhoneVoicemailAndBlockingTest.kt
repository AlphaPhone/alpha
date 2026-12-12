package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.ipc.AgentOpenReplySink
import ai.alphacompute.nativeapp.common.ipc.BinderBrokerProbe
import ai.alphacompute.nativeapp.common.ipc.ResilientAlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.VerifiedAgentOpen
import ai.alphacompute.nativeapp.common.screen.ScreenActions
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneVoicemailAndBlockingTest {

    private class FakeVoicemailProvider(
        private val voicemails: MutableList<VoicemailEntry>? = mutableListOf(),
    ) : PhoneSystemProvider {
        val markedReadIds = mutableListOf<String>()
        val deletedIds = mutableListOf<String>()

        override fun permissionsSnapshot(): PhonePermissionsSnapshot =
            PhonePermissionsSnapshot(readContacts = true, readCallLog = true)

        override fun readSystemContacts(): List<ContactEntry>? = emptyList()

        override fun readSystemCallLogs(contacts: List<ContactEntry>): List<CallLogEntry>? = emptyList()

        override fun readSystemVoicemails(contacts: List<ContactEntry>): List<VoicemailEntry>? {
            return voicemails?.toList()
        }

        override fun markVoicemailRead(voicemailId: String): Boolean {
            markedReadIds += voicemailId
            val list = voicemails ?: return false
            val idx = list.indexOfFirst { it.id == voicemailId }
            if (idx < 0) return false
            list[idx] = list[idx].copy(isRead = true)
            return true
        }

        override fun deleteSystemVoicemail(voicemailId: String): Boolean {
            deletedIds += voicemailId
            return voicemails?.removeAll { it.id == voicemailId } == true
        }

        override fun insertSystemContact(
            name: String,
            phoneNumber: String,
            role: String?,
            isFavorite: Boolean,
        ): Boolean = false

        override fun placeSystemCall(phoneNumber: String): CallPlaceOutcome = CallPlaceOutcome.IN_APP_FALLBACK
    }

    private fun createStore(
        systemProvider: PhoneSystemProvider = NoOpPhoneSystemProvider(),
        blockedStore: BlockedNumbersStore = InMemoryBlockedNumbersStore(),
    ): PhoneStore {
        val transport = ResilientAlphaAgentTransport(
            probe = object : BinderBrokerProbe {
                override fun tryBind(onConnected: (String?) -> Unit, onDisconnected: () -> Unit): Boolean = false
                override fun unbind() = Unit
            },
        )
        return PhoneStore(
            transport = transport,
            systemProvider = systemProvider,
            blockedNumbersStore = blockedStore,
        )
    }

    @Test
    fun voicemailMapperResolvesContactsGroupsDatesAndFormatsDurations() {
        val contacts = listOf(
            ContactEntry(id = "c-1", name = "Maya Lin", phoneNumber = "(415) 555-0142"),
        )
        val nowMs = 1_764_750_000_000L
        val rows = listOf(
            RawVoicemailRow(
                id = "11",
                number = "+1 (415) 555-0142",
                dateEpochMs = nowMs - 5 * 60_000L,
                durationSec = 42L,
                transcription = "Hey, calling to confirm our 3pm meeting.",
                contentUri = "content://com.android.voicemail/voicemail/11",
                hasContent = true,
                isRead = false,
            ),
            RawVoicemailRow(
                id = "12",
                number = "6505559988",
                dateEpochMs = nowMs - 26 * 3_600_000L,
                durationSec = 125L,
                transcription = null,
                contentUri = null,
                hasContent = false,
                isRead = true,
            ),
        )

        val mapped = PhoneProviderMappers.mapVoicemails(rows, contacts, nowMs)
        assertEquals(2, mapped.size)

        val first = mapped[0]
        assertEquals("vm-11", first.id)
        assertEquals("Maya Lin", first.displayName)
        assertEquals("Today", first.groupLabel)
        assertEquals("5 min ago", first.timeLabel)
        assertEquals("0:42", first.durationLabel)
        assertEquals("Hey, calling to confirm our 3pm meeting.", first.transcript)
        assertTrue(first.hasAudioContent)
        assertFalse(first.isRead)

        val second = mapped[1]
        assertEquals("vm-12", second.id)
        assertNull(second.displayName)
        assertEquals("(650) 555-9988", second.phoneNumber)
        assertEquals("2:05", second.durationLabel)
        assertFalse(second.hasAudioContent)
        assertTrue(second.isRead)
    }

    @Test
    fun blockingUtilsNormalizeMatchFormatAndRoundTripJson() {
        assertEquals("4155550142", PhoneBlockingUtils.normalizeDigits("+1 (415) 555-0142"))
        assertEquals("4155550142", PhoneBlockingUtils.normalizeDigits("14155550142"))
        assertTrue(PhoneBlockingUtils.numbersMatch("+1 415-555-0142", "(415) 555-0142"))
        assertFalse(PhoneBlockingUtils.numbersMatch("4155550142", "4155550199"))
        assertFalse(PhoneBlockingUtils.numbersMatch("+44 415 555 0142", "+1 415 555 0142"))
        assertEquals("1:05", PhoneBlockingUtils.formatPlaybackMs(65_400L))

        val entries = listOf(
            BlockedNumberEntry(
                id = "local-4155550199",
                phoneNumber = "(415) 555-0199",
                normalizedDigits = "4155550199",
                label = "Spam \"Warranty\" {alert}",
                source = BlockedNumberSource.LOCAL,
            ),
            BlockedNumberEntry(
                id = "local-8005551234",
                phoneNumber = "(800) 555-1234",
                normalizedDigits = "8005551234",
                label = null,
                source = BlockedNumberSource.LOCAL,
            ),
        )
        val encoded = PhoneBlockingUtils.serializeLocalBlocked(entries)
        val decoded = PhoneBlockingUtils.deserializeLocalBlocked(encoded)
        assertEquals(entries, decoded)
        assertTrue(PhoneBlockingUtils.isBlocked("+14155550199", decoded))
        assertFalse(PhoneBlockingUtils.isBlocked("4155550000", decoded))
    }

    @Test
    fun voicemailRefreshMarkReadDeleteAndBlockingStoreWorkEndToEnd() = runTest {
        val ungrantedStore = createStore(systemProvider = FakeVoicemailProvider(voicemails = null))
        ungrantedStore.refreshFromSystemProviders()
        assertEquals(PhoneDataSource.PERMISSION_REQUIRED, ungrantedStore.uiState.value.voicemailSource)
        assertTrue(ungrantedStore.uiState.value.voicemails.isEmpty())

        val vm1 = VoicemailEntry(
            id = "vm-101",
            contactId = null,
            displayName = "Clinic Front Desk",
            phoneNumber = "(415) 555-2211",
            groupLabel = "Today",
            timeLabel = "10:15 AM",
            durationSec = 31L,
            durationLabel = "0:31",
            transcript = "Your lab results are ready.",
            contentUri = "content://com.android.voicemail/voicemail/101",
            hasAudioContent = true,
            isRead = false,
        )
        val provider = FakeVoicemailProvider(voicemails = mutableListOf(vm1))
        val blockedStore = InMemoryBlockedNumbersStore(systemCapable = true)
        val store = createStore(systemProvider = provider, blockedStore = blockedStore)
        store.refreshFromSystemProviders()

        assertEquals(PhoneDataSource.SYSTEM_PROVIDER, store.uiState.value.voicemailSource)
        assertEquals(1, store.uiState.value.voicemails.size)
        assertTrue(store.uiState.value.canUseSystemBlocking)

        store.markVoicemailRead("vm-101")
        assertEquals(listOf("vm-101"), provider.markedReadIds)
        assertTrue(store.uiState.value.voicemails.single().isRead)

        store.updateVoicemailPlayback(
            VoicemailPlaybackState(
                voicemailId = "vm-101",
                isPlaying = true,
                positionMs = 4_000L,
                durationMs = 31_000L,
                speakerOn = true,
            ),
        )
        store.deleteVoicemail("vm-101")
        assertEquals(listOf("vm-101"), provider.deletedIds)
        assertTrue(store.uiState.value.voicemails.isEmpty())
        assertNull(store.uiState.value.voicemailPlayback.voicemailId)
        assertFalse(store.uiState.value.voicemailPlayback.isPlaying)

        assertFalse(store.blockNumber("12"))
        assertTrue(store.blockNumber("+1 (415) 555-2211", "Spam Caller"))
        assertTrue(store.isNumberBlocked("4155552211"))
        assertEquals(1, store.uiState.value.blockedNumbers.size)
        assertEquals(BlockedNumberSource.SYSTEM, store.uiState.value.blockedNumbers.single().source)

        val contextSnapshot = PhoneContextBuilder.fromState(store.uiState.value)
        assertEquals("0", contextSnapshot.metadata["voicemailCount"])
        assertEquals("1", contextSnapshot.metadata["blockedCount"])
        assertFalse(contextSnapshot.toBoundedSnapshotJson().contains("2211"))

        assertTrue(store.unblockNumber("415-555-2211"))
        assertFalse(store.isNumberBlocked("4155552211"))
        assertTrue(store.uiState.value.blockedNumbers.isEmpty())
    }

    @Test
    fun voicemailAndBlockedAgentOpenRoutesAndScreenSurfaceBehaveCleanly() = runTest {
        val store = createStore()
        val assistant = Any()
        val mounts = PhoneScreenMounts(store::canOpenContactDraft)
        val actions = ScreenActions<Any, PhoneScreenFrame> { store.phoneScreenSurface(it, mounts) }

        val replies = mutableListOf<Pair<Boolean, String?>>()
        val openVoicemail = VerifiedAgentOpen(
            uri = "alpha://phone/voicemail",
            claimId = "vm-open-1",
            ticket = 1,
            nonce = "n-1",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(PhoneAgentOpenHandler.apply(store, openVoicemail))
        assertEquals(PhoneTab.VOICEMAIL, store.uiState.value.selectedTab)
        assertEquals(true to null, replies.last())

        val vmOffer = requireNotNull(actions.offer(assistant, mounts.frame(store.uiState.value)))
        assertEquals("phone-voicemail", vmOffer.layer)
        assertTrue(vmOffer.targets.any { it.label == "Voicemail" && it.role == "button" })

        val openBlocked = VerifiedAgentOpen(
            uri = "alpha://phone/blocked",
            claimId = "blk-open-2",
            ticket = 2,
            nonce = "n-2",
            payload = null,
            replySink = AgentOpenReplySink { _, switched, _, err -> replies.add(switched to err) },
        )
        assertTrue(PhoneAgentOpenHandler.apply(store, openBlocked))
        assertTrue(store.uiState.value.showBlockedNumbersSheet)
        assertNull(actions.offer(assistant, mounts.frame(store.uiState.value)))

        store.closeBlockedNumbersSheet()
        assertFalse(store.uiState.value.showBlockedNumbersSheet)
        assertNotNull(actions.offer(assistant, mounts.frame(store.uiState.value)))
    }
}
