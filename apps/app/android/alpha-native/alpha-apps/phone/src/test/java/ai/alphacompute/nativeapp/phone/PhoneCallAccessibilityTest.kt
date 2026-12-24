package ai.alphacompute.nativeapp.phone

import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.ui.rememberAppBarOwnerInsets
import android.Manifest
import android.app.KeyguardManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.VoicemailContract
import android.telecom.Call
import android.telecom.PhoneAccount
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.lang.reflect.Proxy

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-mdpi")
class PhoneCallAccessibilityTest {
    private val call = ActiveCallState("A very long caller name ".repeat(12), "+1 555 0100", token = 1)
    private val state = mutableStateOf(PhoneUiState())
    private val actions = mutableListOf<String>()
    private var dockTop = 0
    private val mounts = PhoneScreenMounts({ dockTop.toFloat() }) { _, _ -> false }
    private val drawnDraft get() = mounts.drawn.value.contactDraft?.draft

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }
    private fun SemanticsNode.press() = assertTrue(config[SemanticsActions.OnClick].action!!.invoke())

    private fun screen(width: Int, height: Int, check: (ComponentActivity, () -> List<SemanticsNode>) -> Unit) {
        RuntimeEnvironment.setFontScale(2f)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
            val clock = BroadcastFrameClock()
            val context = Dispatchers.Main.immediate + clock
            val recomposer = Recomposer(context)
            val view = ComposeView(controller.get())
            view.setParentCompositionContext(recomposer)
            controller.get().setContentView(view)
            val filters = ScreenPlacements(Unit) {}
            view.setContent {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    val density = LocalDensity.current
                    dockTop = height - rememberAppBarOwnerInsets(Unit).getBottom(density)
                    PhoneScreen(
                        uiState = state.value, onSelectTab = {}, onSelectRecentsFilter = {},
                        recentsFilters = filters, onRetryVoicemail = {}, onSearchChange = {},
                        onSearchPillPlaced = { _, _ -> }, onToggleExpandRecent = {},
                        onRecentRowDrawn = { _, _ -> }, onEnrichRecent = {}, onSelectContact = {},
                        onContactRowDrawn = { _, _ -> }, onOpenRecentContact = {},
                        onRecentContactDrawn = { _, _ -> }, onCloseContactDetail = {},
                        onContactDetailDrawn = { _, _ -> }, onToggleFavorite = {}, onNewContact = {},
                        onAddToContacts = {}, onContactDraftSourceDrawn = { _, _ -> },
                        onNewContactDraftChange = { _, _, _ -> }, onCloseContactDraft = { error("Discarded draft") },
                        onSaveContactDraft = { error("Saved draft") }, onContactDraftDrawn = mounts::contactDraft,
                        onContactDraftRemoved = mounts::retireContactDraft, onDialChar = {}, onDialBackspace = {},
                        onDialClear = {}, onStartCall = { _, _ -> error("Unexpected dial") },
                        onToggleMute = { actions.add("mute") }, onToggleSpeaker = { actions.add("speaker") },
                        onAnswerCall = { actions.add("answer") }, onEndCall = { actions.add("end") },
                        callLogAsked = false, onCallLogAction = {},
                        onChooseLine = { TelecomCallBridge.chooseLine(it) },
                        onTogglePlayVoicemail = { actions.add("play") },
                        onAskDeleteVoicemail = { actions.add("ask delete ${it.id}") },
                    )
                }
            }
            val main = shadowOf(Looper.getMainLooper())
            var time = 0L
            fun tick() {
                Snapshot.sendApplyNotifications()
                main.idle()
                time += 16_666_667L
                clock.sendFrame(time)
                main.idle()
            }
            fun frame(): List<SemanticsNode> {
                tick()
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                view.layout(0, 0, width, height)
                val root = view.getChildAt(0) as ViewRootForTest
                root.measureAndLayoutForTest()
                repeat(30) { tick() }
                root.measureAndLayoutForTest()
                return root.semanticsOwner.rootSemanticsNode.walk()
            }
            val runner = CoroutineScope(context).launch { recomposer.runRecomposeAndApplyChanges() }
            try {
                check(controller.get(), ::frame)
            } finally {
                view.disposeComposition()
                recomposer.cancel()
                runner.cancel()
            }
        }
    }

    private fun controls(nodes: List<SemanticsNode>, vararg names: String): Map<String, SemanticsNode> {
        val controls = names.associateWith { name ->
            nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf(name) }
        }
        val targets = controls.values.map { it.touchBoundsInRoot }
        targets.forEachIndexed { index, box ->
            assertTrue("Call control ${names[index]} $box", box.width >= 48 && box.height >= 48)
            assertTrue("Call control under dock $box", box.top >= 0 && box.bottom <= dockTop)
            assertFalse("Overlapping call controls $targets", targets.take(index).any { it.overlaps(box) })
        }
        return controls
    }

    // spec/app/phone/index.md, "Story: Type a number"
    @Test
    @Config(qualifiers = "w390dp-h980dp-mdpi")
    fun portraitCentersTheTwelveKeysAndCallButtonBetweenTheTabsAndAskAlpha() {
        state.value = PhoneUiState(selectedTab = PhoneTab.KEYPAD, dialInput = "25")
        screen(390, 980) { _, frame ->
            val nodes = frame()
            val panel = nodes.filter { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
                .maxBy { it.boundsInRoot.height }
            val keys = nodes.filter { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                    node.config.getOrNull(SemanticsProperties.Text)?.any {
                        it.text.length == 1 && it.text[0] in "0123456789*#"
                    } == true
            }.map { it.touchBoundsInRoot }
            assertEquals(12, keys.size)
            val call = controls(nodes, "Place call").getValue("Place call").touchBoundsInRoot
            keys.forEachIndexed { index, key ->
                assertTrue(key.toString(), key.width >= 48 && key.height >= 48 && key.bottom <= call.top)
                assertFalse(keys.take(index).any { it.overlaps(key) })
            }
            val above = keys.minOf { it.top } - panel.boundsInRoot.top
            val below = dockTop - call.bottom
            assertTrue("Keypad needs space above the dock $below", below > 0f)
            assertEquals("Keypad margins above and below", above, below, 2f)
            assertTrue(actions.isEmpty())
        }
    }

    // spec/app/shell/index.md, "On Phone, Messages and Contacts the app's own bar stands in for Ask Alpha's bar at rest, and Core stows Ask Alpha to a pill beside it, until Ask Alpha rises"
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun landscapeCanScrollTheCallButtonAndLastKeypadRowAboveAskAlpha() {
        state.value = PhoneUiState(selectedTab = PhoneTab.KEYPAD, dialInput = "2")
        screen(640, 320) { _, frame ->
            val panel = frame().single {
                it.boundsInRoot.width > 320f && it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null
            }
            val range = panel.config[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(range.maxValue() > 0f)
            assertTrue(panel.config[SemanticsActions.ScrollBy].action!!.invoke(0f, range.maxValue()))
            frame()
            val shown = frame()
            val call = controls(shown, "Place call").getValue("Place call")
            val row = shown.filter { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text in listOf("*", "0", "#") } == true
            }
            assertEquals(3, row.size)
            for (key in row) {
                val box = key.touchBoundsInRoot
                assertTrue(box.toString(), box.width >= 48 && box.height >= 48 && box.bottom <= dockTop)
                assertFalse(call.touchBoundsInRoot.overlaps(box))
            }
            assertTrue(actions.isEmpty())
        }
    }

    // spec/app/phone/index.md, "Story: Know when a call is live"
    @Test
    @Config(qualifiers = "w640dp-h320dp-land-mdpi")
    fun landscapeReservesCallActionsAndAnnouncesAudioStateAboveTheDock() {
        state.value = PhoneUiState(activeCall = call.copy(isIncomingRinging = true))
        screen(640, 320) { _, frame ->
            val incoming = controls(frame(), "Answer call", "Decline call")
            incoming.getValue("Answer call").press()
            incoming.getValue("Decline call").press()
            state.value = PhoneUiState(activeCall = call.copy(isHeld = true, isMuted = true))
            val held = controls(frame(), "Mute", "Speaker", "Notes", "Resume call", "End call")
            assertEquals(ToggleableState.On, held.getValue("Mute").config[SemanticsProperties.ToggleableState])
            assertEquals(ToggleableState.Off, held.getValue("Speaker").config[SemanticsProperties.ToggleableState])
            assertEquals(Role.Button, held.getValue("Notes").config[SemanticsProperties.Role])
            held.getValue("Resume call").press()
            state.value = PhoneUiState(activeCall = call.copy(isSpeakerOn = true, connectedAtMs = 1))
            val live = controls(frame(), "Mute", "Speaker", "Notes", "End call")
            assertEquals(ToggleableState.Off, live.getValue("Mute").config[SemanticsProperties.ToggleableState])
            assertEquals(ToggleableState.On, live.getValue("Speaker").config[SemanticsProperties.ToggleableState])
            for (name in listOf("Mute", "Speaker", "End call")) live.getValue(name).press()
            assertEquals(listOf("answer", "end", "answer", "mute", "speaker", "end"), actions)
        }
    }

    // spec/app/phone/index.md, "Story: Know when a call is live"
    @Test
    fun aCallShowsOverTheLockScreenAndARingWakesItUntilTheCallEnds() {
        val live = ReflectionHelpers.getField<MutableStateFlow<ActiveCallState?>>(TelecomCallBridge, "_liveCall")
        Robolectric.buildActivity(PhoneActivity::class.java).use { controller ->
            val phone = shadowOf(controller.get())
            val main = shadowOf(Looper.getMainLooper())
            fun report(next: ActiveCallState?) {
                live.value = next
                main.idle()
            }
            try {
                live.value = call.copy(isIncomingRinging = true)
                controller.create()
                assertEquals(true to true, phone.showWhenLocked to phone.turnScreenOn)
                report(call.copy(connectedAtMs = 1))
                assertEquals(true to false, phone.showWhenLocked to phone.turnScreenOn)
                report(null)
                assertEquals(false to false, phone.showWhenLocked to phone.turnScreenOn)
                report(call.copy(isIncomingRinging = true, token = 2))
                assertEquals(true to true, phone.showWhenLocked to phone.turnScreenOn)
            } finally {
                report(null)
            }
        }
    }

    // spec/app/phone/index.md, "Story: Know when a call is live"
    @Test
    fun anotherCallFromTheSameNumberTakesPrecedenceOverTheMinimizedCallsDraft() {
        val draft = NewContactDraft(4, "My draft")
        state.value = PhoneUiState(activeCall = call, newContactDraft = draft)
        screen(320, 640) { activity, frame ->
            controls(frame(), "Mute", "Speaker", "Notes", "End call")
            assertNull(drawnDraft)
            assertTrue(activity.onBackPressedDispatcher.hasEnabledCallbacks())
            val keyguard = shadowOf(activity.getSystemService(KeyguardManager::class.java))
            keyguard.setKeyguardLocked(true)
            activity.onBackPressedDispatcher.onBackPressed()
            controls(frame(), "Mute", "Speaker", "Notes", "End call")
            assertFalse(activity.isFinishing)
            keyguard.setKeyguardLocked(false)
            activity.onBackPressedDispatcher.onBackPressed()
            val minimized = frame()
            assertFalse(activity.isFinishing)
            assertTrue("Back should minimize the call", minimized.any { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Return" } == true
            })
            assertEquals(draft, drawnDraft)
            state.value = state.value.copy(activeCall = call.copy(token = 2, isIncomingRinging = true))
            controls(frame(), "Answer call", "Decline call")
            assertNull(drawnDraft)
            assertTrue(actions.isEmpty())
        }
    }

    // spec/app/phone/index.md, "With the dialer role a call is placed through Telecom, and counts as started only when Telecom accepted it"
    @Test
    fun anEmergencyNumberIsCalledFromPhoneWhenItIsTheOnlyDialScreen() {
        val app = RuntimeEnvironment.getApplication()
        val telecom = shadowOf(app.getSystemService(TelecomManager::class.java))
        assertTrue(app.getSystemService(TelephonyManager::class.java).isEmergencyNumber("911"))
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_DIALER)
        shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE)
        telecom.setDefaultDialerPackage(app.packageName)
        telecom.setSystemDialerPackage("com.example.dialer")
        val phone = AndroidPhoneSystemProvider(app)
        assertEquals(CallPlaceOutcome.DIALER_OPENED, phone.placeSystemCall("911"))
        assertTrue(telecom.allOutgoingCalls.isEmpty())
        telecom.setSystemDialerPackage(app.packageName)
        assertEquals(CallPlaceOutcome.TELECOM_PLACED, phone.placeSystemCall("911"))
        assertEquals(listOf(Uri.parse("tel:911")), telecom.allOutgoingCalls.map { it.address })
    }

    // spec/app/phone/index.md, "A live call shows the strip and pauses Alpha's voice"
    @Test
    fun aCallWaitingForASimIsPlacedOnceWithTheOneTheOwnerChooses() {
        val service = Robolectric.setupService(AlphaInCallService::class.java)
        val telecom = service.getSystemService(TelecomManager::class.java)
        val accounts = listOf("Personal", "Work").map { name ->
            PhoneAccountHandle(ComponentName("com.android.phone", "Telephony"), name).also {
                telecom.registerPhoneAccount(PhoneAccount.builder(it, name).build())
            }
        }
        val chosen = mutableListOf<Any?>()
        val adapterType = Class.forName("com.android.internal.telecom.IInCallAdapter")
        val telecomSide = Proxy.newProxyInstance(adapterType.classLoader, arrayOf(adapterType)) { _, method, args ->
            if (method.name == "phoneAccountSelected") chosen.add(args[1])
            null
        }
        val details = Shadow.newInstanceOf(Call.Details::class.java)
        ReflectionHelpers.setField(details, "mState", Call.STATE_SELECT_PHONE_ACCOUNT)
        ReflectionHelpers.setField(details, "mIntentExtras", Bundle().apply {
            @Suppress("DEPRECATION")
            putParcelableArrayList(Call.AVAILABLE_PHONE_ACCOUNTS, ArrayList(accounts))
        })
        val waiting = ReflectionHelpers.callConstructor(
            Call::class.java,
            ClassParameter(Class.forName("android.telecom.Phone"), null),
            ClassParameter(String::class.java, "TC@1"),
            ClassParameter(
                Class.forName("android.telecom.InCallAdapter"),
                Class.forName("android.telecom.InCallAdapter").getConstructor(adapterType).newInstance(telecomSide),
            ),
            ClassParameter(Int::class.java, Call.STATE_SELECT_PHONE_ACCOUNT),
            ClassParameter(String::class.java, service.packageName),
            ClassParameter(Int::class.java, 34),
        )
        ReflectionHelpers.setField(waiting, "mDetails", details)
        TelecomCallBridge.attachService(service)
        try {
            TelecomCallBridge.onCallAdded(waiting)
            state.value = PhoneUiState(activeCall = TelecomCallBridge.liveCall.value)
            screen(320, 640) { _, frame ->
                val work = frame().single { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "Work" } == true
                }
                work.press()
                work.press()
                assertEquals(listOf<Any?>(accounts[1]), chosen)
            }
        } finally {
            TelecomCallBridge.detachService(service)
        }
    }

    // spec/app/phone/voicemail.md, "Play needs the audio, and never plays during a call"; spec/app/phone/voicemail.md, "Delete asks first, stops playback, and Keep closes the question"
    @Test
    fun aVoicemailWithNoNumberIsNamedAndCannotPlayUnderAMinimizedCall() {
        val hidden = PhoneProviderMappers.mapVoicemails(
            listOf(RawVoicemailRow("1", "", 0L, 5L, contentUri = "content://voicemail/1", hasContent = true)), emptyList(), 0L,
        )
        state.value = PhoneUiState(
            selectedTab = PhoneTab.VOICEMAIL, voicemails = hidden, voicemailSource = PhoneDataSource.SYSTEM_PROVIDER, activeCall = call,
        )
        screen(320, 640) { activity, frame ->
            fun play(nodes: List<SemanticsNode>) =
                nodes.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Play voicemail") }
            frame()
            activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(SemanticsProperties.Disabled in play(frame()).config)
            state.value = state.value.copy(activeCall = null)
            val shown = frame()
            play(shown).press()
            shown.single { it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("Delete voicemail") }.press()
            assertEquals(listOf("play", "ask delete vm-1"), actions)
            val texts = shown.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
            assertEquals(listOf(UNKNOWN_CALLER), texts.filter { it in listOf(UNKNOWN_CALLER, "", "Call", "Message", "Block") })
        }
    }

    // spec/app/phone/voicemail.md, "Story: Delete a voicemail"
    @Test
    fun aVoicemailAndroidStillHasToDeleteFromTheCarrierStaysGone() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(RoleManager::class.java)).addHeldRole(RoleManager.ROLE_DIALER)
        shadowOf(app).grantPermissions(
            "com.android.voicemail.permission.READ_VOICEMAIL", "com.android.voicemail.permission.WRITE_VOICEMAIL",
        )
        Robolectric.setupContentProvider(CarrierVoicemails::class.java, VoicemailContract.AUTHORITY)
        val phone = AndroidPhoneSystemProvider(app)
        assertEquals(listOf("vm-2", "vm-1"), phone.readSystemVoicemails(emptyList())?.map { it.id })
        assertTrue(phone.deleteSystemVoicemail("vm-2"))
        assertEquals(listOf("vm-1"), phone.readSystemVoicemails(emptyList())?.map { it.id })
    }

    /** Android's voicemail provider as an app other than the carrier's sees it: a deletion only marks the row. */
    class CarrierVoicemails : ContentProvider() {
        private val rows = SQLiteDatabase.create(null)

        override fun onCreate(): Boolean {
            rows.execSQL(
                "CREATE TABLE voicemails (_id INTEGER, number TEXT, date INTEGER, duration INTEGER, transcription TEXT, " +
                    "has_content INTEGER, is_read INTEGER, source_package TEXT, deleted INTEGER)",
            )
            for (id in 1..2) rows.execSQL("INSERT INTO voicemails VALUES ($id, '4155550100', $id, 5, NULL, 1, 0, 'carrier', 0)")
            return true
        }

        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor =
            rows.query("voicemails", projection, selection, args, null, null, order)

        override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int =
            rows.update("voicemails", ContentValues().apply { put("deleted", 1) }, "_id = ?", arrayOf(uri.lastPathSegment))

        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0
    }
}
