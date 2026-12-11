package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.launch

class CalendarActivity : ScreenActionActivity<CalendarUiState>() {
    private lateinit var agentProbe: AndroidBinderBrokerProbe
    private var cloudProbe: AndroidCloudBrokerProbe? = null
    private lateinit var localStore: AndroidLocalCalendarEventStore
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: CalendarStore
    private var isActivityResumed by mutableStateOf(false)

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        store.refreshLocalCalendar()
        lifecycleScope.launch { store.syncRemoteSources() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        agentProbe = AndroidBinderBrokerProbe(applicationContext)
        contextPublisher = AlphaContextPublisher.create(applicationContext, "calendar")
        localStore = AndroidLocalCalendarEventStore(applicationContext)
        store = CalendarStore(
            systemProvider = AndroidCalendarSystemProvider(applicationContext),
            widgetBroadcaster = AndroidDayWidgetBroadcaster(applicationContext),
            localEventStore = localStore,
        )
        lifecycleScope.launch {
            agentProbe.ownerSession.collect { session ->
                contextPublisher.clear()
                cloudProbe?.disconnect()
                cloudProbe = null
                if (session == null) {
                    store.setRemoteClient(NoOpCalendarRemoteSyncClient)
                } else {
                    val cloud = AndroidCloudBrokerProbe(applicationContext) { agentProbe.ownerSession.value === session }
                    cloudProbe = cloud
                    store.setRemoteClient(BinderCalendarRemoteSyncClient(agentProbe.forSession(session), cloud))
                    if (isActivityResumed) refreshRemote()
                }
            }
        }
        store.refreshLocalCalendar()
        handleIntent(intent)

        setContent {
            val activeTheme = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = activeTheme) {
                val uiState = store.uiState.collectAsState().value
                val contextSnapshot = remember(uiState) { CalendarContextBuilder.fromState(uiState) }

                LaunchedEffect(uiState.visibleMonth, isActivityResumed) {
                    if (isActivityResumed) refreshRemote()
                }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        contextPublisher.publish(contextSnapshot)
                    }
                }

                BackHandler(enabled = uiState.draft != null || uiState.selectedEventId != null) {
                    when {
                        uiState.draft != null -> store.closeDraft()
                        uiState.selectedEventId != null -> store.closeEventDetail()
                    }
                }

                CalendarScreen(
                    uiState = uiState,
                    onSelectViewMode = store::selectViewMode,
                    onSelectDate = store::selectDate,
                    onJumpToToday = store::jumpToToday,
                    onNavigatePeriod = store::navigatePeriod,
                    onSyncNow = {
                        store.refreshLocalCalendar()
                        lifecycleScope.launch { store.syncRemoteSources() }
                    },
                    onOpenEvent = { store.openEvent(it) },
                    onCloseEventDetail = store::closeEventDetail,
                    onNewEvent = { store.openNewEventDraft() },
                    onNewEventAtHour = { date, hour ->
                        store.openNewEventDraft(
                            date = date,
                            startHour = hour,
                            startMinute = 0,
                            endDate = date,
                            endHour = (hour + 1).coerceAtMost(23),
                            endMinute = 0,
                        )
                    },
                    onEditEvent = { id ->
                        if (canChangeEvent(uiState, id)) store.openEditEventDraft(id)
                    },
                    onDraftFieldChange = store::updateDraftField,
                    onDraftAllDayChange = store::setDraftAllDay,
                    onDraftShiftDate = store::shiftDraftStartDate,
                    onDraftAdjustStartTime = store::adjustDraftStartTime,
                    onDraftAdjustDuration = store::adjustDraftDuration,
                    onDraftSelectCalendar = store::selectDraftCalendar,
                    onCloseDraft = { store.closeDraft(it) },
                    onSaveDraft = { visit ->
                        val draft = uiState.draft
                        if (isActivityResumed && draft?.visit == visit && draft === store.uiState.value.draft &&
                            (!draft.requiresProviderWrite || hasCalendarAccess())
                        ) {
                            lifecycleScope.launch { store.saveDraft(visit) }
                        }
                    },
                    onRequestDelete = { id ->
                        if (canChangeEvent(uiState, id)) lifecycleScope.launch { store.requestDeleteEvent(id) }
                    },
                    onCancelDelete = store::cancelDeleteEvent,
                    onConfirmDelete = { review, scope ->
                        if (isActivityResumed && canChangeEvent(uiState, review.event.id)) {
                            lifecycleScope.launch { store.confirmDeleteEvent(review.event.id, review, scope) }
                        }
                    },
                    onRequestPermissions = {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.READ_CALENDAR,
                                Manifest.permission.WRITE_CALENDAR,
                            ),
                        )
                    },
                    onDismissStatusBanner = store::clearStatusBanner,
                    onJoinMeeting = { url ->
                        if (uiState.selectedEvent != null && uiState.selectedEvent == store.uiState.value.selectedEvent) {
                            openMeetingUrl(url)
                        }
                    },
                )

                SideEffect {
                    screenRendered(currentScreen())
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        store.refreshLocalCalendar()
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        agentProbe.tryBind(onConnected = {}, onDisconnected = {})
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        store.refreshLocalCalendar()
    }

    private fun refreshRemote() {
        val cloud = cloudProbe ?: return
        cloud.connect(onConnected = {
            if (cloud === cloudProbe && isActivityResumed) lifecycleScope.launch { store.syncRemoteSources() }
        })
        if (!cloud.isConnected) lifecycleScope.launch { store.syncRemoteSources() }
    }

    override fun onPause() {
        isActivityResumed = false
        store.cancelDeleteEvent()
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        cloudProbe?.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        agentProbe.unbind()
        localStore.close()
        contextPublisher.close()
        super.onDestroy()
    }

    override fun currentScreen(): CalendarUiState = store.uiState.value

    override fun describeScreen(state: CalendarUiState) = store.calendarScreenSurface(state)

    private fun canChangeEvent(rendered: CalendarUiState, eventId: String): Boolean {
        val event = rendered.selectedEvent ?: return false
        if (!isActivityResumed || !event.editable || event.id != eventId || event != store.uiState.value.selectedEvent) {
            return false
        }
        return !event.fromProvider || hasCalendarAccess()
    }

    private fun hasCalendarAccess(): Boolean {
        val missing = listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR).filter {
            checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
            return false
        }
        return true
    }

    private fun openMeetingUrl(rawUrl: String) {
        val safeUrl = CalendarMeetingLinkExtractor.sanitizeMeetingUrl(rawUrl) ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            android.widget.Toast.makeText(this, "No app can open this meeting.", android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            android.widget.Toast.makeText(this, "Meeting link blocked by this device.", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            CalendarAgentOpenHandler.apply(store, verified)
            return
        }
        val state = store.uiState.value
        if (state.draft != null || state.pendingDeletion != null) return
        val beginExtra = if (intent.hasExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME)) {
            intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L).takeIf { it > 0L }
        } else {
            null
        }
        val endExtra = if (intent.hasExtra(CalendarContract.EXTRA_EVENT_END_TIME)) {
            intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L).takeIf { it > 0L }
        } else {
            null
        }
        val parsed = CalendarIntentParser.parse(
            action = intent.action,
            dataUri = intent.dataString,
            beginTimeExtra = beginExtra,
            endTimeExtra = endExtra,
            titleExtra = intent.getStringExtra(CalendarContract.Events.TITLE),
            locationExtra = intent.getStringExtra(CalendarContract.Events.EVENT_LOCATION),
            descriptionExtra = intent.getStringExtra(CalendarContract.Events.DESCRIPTION),
            allDayExtra = intent.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false),
        ) ?: return

        val zone = ZoneId.systemDefault()
        when (parsed.mode) {
            ParsedCalendarIntent.Mode.VIEW_DATE -> {
                parsed.epochMs?.let { epoch ->
                    val date = Instant.ofEpochMilli(epoch).atZone(zone).toLocalDate()
                    store.selectDate(date)
                    store.selectViewMode(CalendarViewMode.DAY)
                }
            }
            ParsedCalendarIntent.Mode.INSERT_EVENT -> {
                val startZoned = parsed.epochMs?.let { Instant.ofEpochMilli(it).atZone(zone) }
                val endZoned = parsed.endEpochMs?.let { Instant.ofEpochMilli(it).atZone(zone) }
                val date = startZoned?.toLocalDate() ?: store.uiState.value.selectedDate
                store.openNewEventDraft(
                    date = date,
                    startHour = startZoned?.hour ?: 9,
                    startMinute = startZoned?.minute ?: 0,
                    endDate = endZoned?.toLocalDate() ?: date,
                    endHour = endZoned?.hour ?: ((startZoned?.hour ?: 9) + 1).coerceAtMost(23),
                    endMinute = endZoned?.minute ?: (startZoned?.minute ?: 0),
                    prefillTitle = parsed.title,
                    prefillLocation = parsed.location,
                    prefillDescription = parsed.description,
                    isAllDay = parsed.isAllDay,
                )
            }
        }
    }
}
