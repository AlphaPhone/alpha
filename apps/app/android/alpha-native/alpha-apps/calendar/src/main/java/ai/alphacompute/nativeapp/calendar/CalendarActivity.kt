package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransport
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentTransportFactory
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.lifecycle.lifecycleScope
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class CalendarActivity : ScreenActionActivity<CalendarScreenFrame>() {
    private lateinit var transport: AlphaAgentTransport
    private lateinit var remoteSyncClient: BinderCalendarRemoteSyncClient
    private lateinit var contextPublisher: AlphaContextPublisher
    private lateinit var store: CalendarStore
    private var isActivityResumed by mutableStateOf(false)
    private var savingDraft = false
    private var displayedCalendar: Pair<CalendarUiState, LocalDate>? = null
    private val renderedCalendar = MutableStateFlow<CalendarScreenFrame?>(null)
    private val foregroundVisit = MutableStateFlow<Any?>(null)
    private val placedDraftControls = mutableMapOf<CalendarDraftControl, Pair<Long, LayoutCoordinates>>()
    private var draftViewport: Pair<Long, LayoutCoordinates>? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        store.refreshLocalCalendar()
        lifecycleScope.launch { store.syncRemoteSources() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        transport = AlphaAgentTransportFactory.create(applicationContext)
        remoteSyncClient = BinderCalendarRemoteSyncClient(
            agentProbe = AndroidBinderBrokerProbe(applicationContext),
            cloudProbe = AndroidCloudBrokerProbe(applicationContext),
        )
        contextPublisher = AlphaContextPublisher.create(applicationContext, "calendar")
        store = CalendarStore(
            systemProvider = AndroidCalendarSystemProvider(applicationContext),
            remoteSyncClient = remoteSyncClient,
            widgetBroadcaster = AndroidDayWidgetBroadcaster(applicationContext),
            localEventStore = AndroidLocalCalendarEventStore(applicationContext),
        )
        store.refreshLocalCalendar()
        handleIntent(intent)
        when (savedInstanceState?.getString(CALENDAR_PANEL_STATE)) {
            "month" -> store.openMonthPicker()
            "search" -> {
                store.openCalendarSearch()
                store.updateCalendarSearch(savedInstanceState?.getString(CALENDAR_SEARCH_STATE).orEmpty())
            }
        }

        setContent {
            val activeTheme = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = activeTheme) {
                val uiState = store.uiState.collectAsState().value
                val today = store.today()
                val contextSnapshot = remember(uiState) {
                    uiState.takeUnless { it.pendingDeleteEventId != null }?.let { CalendarContextBuilder.fromState(it) }
                }

                LaunchedEffect(isActivityResumed, contextSnapshot) {
                    if (isActivityResumed) {
                        if (contextSnapshot == null) contextPublisher.clear() else contextPublisher.publish(contextSnapshot)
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
                    today = today,
                    onSelectViewMode = store::selectViewMode,
                    onSelectDate = store::selectDate,
                    onJumpToToday = store::jumpToToday,
                    onOpenMonthPicker = store::openMonthPicker,
                    onClosePanel = store::closeCalendarPanel,
                    onOpenSearch = store::openCalendarSearch,
                    onEditSearch = store::updateCalendarSearch,
                    onChooseMonthDay = store::chooseMonthDay,
                    onShiftMonth = store::shiftMonthPicker,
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
                    onEditEvent = { store.openEditEventDraft(it) },
                    onDraftFieldChange = store::updateDraftField,
                    onDraftAllDayChange = store::setDraftAllDay,
                    onDraftShiftDate = store::shiftDraftStartDate,
                    onDraftTimeStep = store::stepDraftTime,
                    onDraftSelectCalendar = store::selectDraftCalendar,
                    onCloseDraft = { store.closeDraft(it) },
                    onSaveDraft = ::saveDraft,
                    onRequestDelete = { store.requestDeleteEvent(it) },
                    onCancelDelete = store::cancelDeleteEvent,
                    onConfirmDelete = { eventId ->
                        lifecycleScope.launch { store.confirmDeleteEvent(eventId) }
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
                    onDraftControlPlaced = { control, coordinates ->
                        uiState.draft?.let { placedDraftControls[control] = it.visit to coordinates }
                        currentScreen()
                    },
                    onDraftViewportPlaced = { coordinates ->
                        draftViewport = uiState.draft?.let { it.visit to coordinates }
                        currentScreen()
                    },
                    onScreenRendered = { settled ->
                        displayedCalendar = if (settled) uiState to today else null
                        currentScreen()
                    },
                    onJoinMeeting = ::openMeetingUrl,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        store.refreshLocalCalendar()
        handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        when (val panel = store.uiState.value.panel) {
            CalendarPanel.Month -> outState.putString(CALENDAR_PANEL_STATE, "month")
            is CalendarPanel.Search -> {
                outState.putString(CALENDAR_PANEL_STATE, "search")
                outState.putString(CALENDAR_SEARCH_STATE, panel.query)
            }
            CalendarPanel.Closed -> Unit
        }
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        transport.connect()
        remoteSyncClient.connect {
            lifecycleScope.launch { store.syncRemoteSources() }
        }
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        store.refreshLocalCalendar()
        lifecycleScope.launch { store.syncRemoteSources() }
    }

    override fun onPause() {
        isActivityResumed = false
        contextPublisher.clear()
        super.onPause()
    }

    override fun onStop() {
        contextPublisher.disconnect()
        remoteSyncClient.disconnect()
        transport.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        foregroundVisit.value = if (topResumed) foregroundVisit.value ?: Any() else null
        currentScreen()
    }

    override fun currentScreen(): CalendarScreenFrame? {
        val frame = displayedCalendar?.takeIf {
            foregroundVisit.value != null && !savingDraft && it.first === store.uiState.value
        }?.let { (state, today) ->
            val viewport = draftViewport?.takeIf { (visit, coordinates) ->
                state.draft?.visit == visit && coordinates.isAttached
            }?.second?.boundsInWindow()
            val visible = placedDraftControls.filterValues { (visit, coordinates) ->
                if (viewport == null || state.draft?.visit != visit || !coordinates.isAttached) return@filterValues false
                val bounds = coordinates.boundsInWindow()
                !bounds.isEmpty && bounds.width + 1 >= coordinates.size.width && bounds.height + 1 >= coordinates.size.height &&
                    bounds.left >= viewport.left && bounds.top >= viewport.top &&
                    bounds.right <= viewport.right && bounds.bottom <= viewport.bottom
            }.keys
            val last = renderedCalendar.value
            if (last != null && last.state === state && last.today == today && last.visibleDraftControls == visible) last
            else CalendarScreenFrame(state, today, visible)
        }
        screenRendered(frame)
        renderedCalendar.value = frame
        return frame
    }

    override fun describeScreen(state: CalendarScreenFrame) = store.calendarScreenSurface(state) { matches ->
        val visit = foregroundVisit.value
        val expected = store.uiState.value
        fun confirmed(frame: CalendarScreenFrame?) = frame != null && frame.state === expected && matches(frame)
        val observed = combine(foregroundVisit, store.uiState, renderedCalendar) { active, live, frame ->
            if (active == null || active !== visit || live !== expected) false else true.takeIf { confirmed(frame) }
        }.first { it != null }
        true.takeIf { observed == true && foregroundVisit.value === visit && confirmed(currentScreen()) }
    }

    private fun saveDraft(visit: Long) {
        if (savingDraft) return
        savingDraft = true
        currentScreen()
        lifecycleScope.launch {
            try {
                store.saveDraft(visit)
            } finally {
                savingDraft = false
                currentScreen()
            }
        }
    }

    private fun openMeetingUrl(rawUrl: String) {
        val safeUrl = CalendarMeetingLinkExtractor.sanitizeMeetingUrl(rawUrl) ?: return
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
        }
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            remoteSyncClient.connect {
                lifecycleScope.launch { store.syncRemoteSources() }
            }
            lifecycleScope.launch {
                CalendarAgentOpenHandler.apply(store, verified)
            }
            return
        }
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

    private companion object {
        const val CALENDAR_PANEL_STATE = "calendar_panel"
        const val CALENDAR_SEARCH_STATE = "calendar_search"
    }
}
