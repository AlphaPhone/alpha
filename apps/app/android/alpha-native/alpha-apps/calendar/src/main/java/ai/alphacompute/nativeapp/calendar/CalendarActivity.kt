package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.ipc.AlphaCalendarAvailability
import ai.alphacompute.ipc.AlphaCalendarDelete
import ai.alphacompute.ipc.AlphaCalendarEdit
import ai.alphacompute.nativeapp.common.ipc.CalendarCreateRequest
import ai.alphacompute.nativeapp.common.ipc.CalendarReminderRequest
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.ScreenPlacements
import ai.alphacompute.nativeapp.common.screen.containsScreenRow
import ai.alphacompute.nativeapp.common.screen.ScreenSurface
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.CalendarContract
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class CalendarTask(application: Application) : AndroidViewModel(application) {
    val agentProbe = AndroidBinderBrokerProbe(application)
    private val localStore = AndroidLocalCalendarEventStore(application)
    val store = CalendarStore(
        systemProvider = AndroidCalendarSystemProvider(application),
        widgetBroadcaster = AndroidDayWidgetBroadcaster(application),
        localEventStore = localStore,
        requestSnooze = ::snooze,
    )
    var owner by mutableStateOf<ResidentSession?>(null)
        private set
    var cloudProbe: AndroidCloudBrokerProbe? = null
        private set

    fun isCurrent(): Boolean = owner === agentProbe.ownerSession.value

    // spec/app/reminders/alerts.md, "Snoozing the selected reminder in Calendar reserves one attempt and re-arms only after that exact item revision was saved"
    private suspend fun snooze(item: CalendarReminder, untilMs: Long): Boolean {
        val session = owner ?: return false
        val attempt = store.uiState.value.snoozing ?: return false
        fun current() = agentProbe.ownerSession.value === session && store.uiState.value.snoozing === attempt
        if (attempt.item !== item || attempt.untilMs != untilMs || !current()) return false
        return requestCalendarSnooze(getApplication<Application>(), item, untilMs, session, ::current) && current()
    }

    fun setSession(session: ResidentSession?) {
        if (owner === session) return
        owner = session
        cloudProbe?.disconnect()
        if (session == null) {
            cloudProbe = null
            store.setRemoteClient(NoOpCalendarRemoteSyncClient)
        } else {
            val cloud = AndroidCloudBrokerProbe(getApplication<Application>()) { agentProbe.ownerSession.value === session }
            cloudProbe = cloud
            store.setRemoteClient(BinderCalendarRemoteSyncClient(agentProbe.forSession(session), cloud))
        }
    }

    override fun onCleared() {
        cloudProbe?.disconnect()
        agentProbe.unbind()
        localStore.close()
    }
}

class CalendarActivity : ScreenActionActivity<CalendarScreenFrame>() {
    private val task by viewModels<CalendarTask>()
    private val store get() = task.store
    private val cloudProbe get() = task.cloudProbe
    private lateinit var contextPublisher: AlphaContextPublisher
    private var isActivityResumed by mutableStateOf(false)
    private var feedRead: Job? = null
    private var agentOpen: Job? = null
    private var agentFeedBlock: Any? = null
    private var availability by mutableStateOf<AvailabilityReview?>(null)
    private var savingDraft = false
    private var displayedCalendar: Pair<CalendarUiState, LocalDate>? = null
    private val renderedCalendar = MutableStateFlow<CalendarScreenFrame?>(null)
    private val foregroundVisit = MutableStateFlow<Any?>(null)
    private val navigation = ScreenPlacements<CalendarPanel>(CalendarPanel.Closed) { currentScreen() }
    private class PlacedDraftControl(
        val visit: Long,
        val coordinates: LayoutCoordinates,
        val current: () -> Boolean,
    )
    private val placedDraftControls = mutableMapOf<CalendarDraftControl, PlacedDraftControl>()
    private val draftViewport = MutableStateFlow<Pair<Long, LayoutCoordinates>?>(null)
    private data class PlacedEventRow(
        val owner: CalendarUiState,
        val event: CalendarEvent,
        val coordinates: LayoutCoordinates,
        val current: () -> Boolean,
    )
    private val placedEventRows = mutableMapOf<Int, PlacedEventRow>()
    private var placedEventDetail: Pair<CalendarUiState, LayoutCoordinates>? = null

    private var refusedBefore = false

    // spec/app/calendar/index.md, "After asking, "Open Calendar settings" sends the owner to Android's settings"
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { answers ->
        store.refreshLocalCalendar()
        refreshRemote()
        if (refusedBefore && answers.containsValue(false) && answers.keys.none(::shouldShowRequestPermissionRationale)) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    private fun requestAccess(permissions: Array<String>) {
        val asked = getPreferences(MODE_PRIVATE)
        refusedBefore = asked.getBoolean(ACCESS_ASKED, false) && permissions.none(::shouldShowRequestPermissionRationale)
        asked.edit { putBoolean(ACCESS_ASKED, true) }
        permissionLauncher.launch(permissions)
    }

    // spec/app/calendar/sharing.md, "A check is asked only on Home or Calendar, while Alpha can be seen, on a screen that is not sensitive"
    private val availabilityPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { Unit }

    private fun requestAvailabilityRead(permission: String) {
        try {
            availabilityPermission.launch(permission)
        } catch (_: RuntimeException) {
            android.widget.Toast.makeText(this, R.string.calendar_toast_access_unavailable, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "calendar")
        task.setSession(task.agentProbe.ownerSession.value)
        lifecycleScope.launch {
            task.agentProbe.ownerSession.collect { session ->
                val changed = task.owner !== session
                feedRead?.cancel()
                if (!task.isCurrent()) retireAvailability()
                if (changed) {
                    contextPublisher.clear()
                    task.setSession(session)
                }
                if (session != null && isActivityResumed) refreshRemote()
            }
        }
        store.refreshLocalCalendar()
        if (savedInstanceState == null) {
            handleIntent(intent)
        } else if (store.uiState.value.panel == CalendarPanel.Closed) {
            when (savedInstanceState.getString(CALENDAR_PANEL_STATE)) {
                "month" -> store.openMonthPicker()
                "search" -> store.openCalendarSearch()
            }
        }

        setContent {
            val activeTheme = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = activeTheme) {
                val uiState = store.uiState.collectAsState().value
                val today = uiState.today
                var nowMinutes by remember { mutableIntStateOf(LocalTime.now().toSecondOfDay() / 60) }
                LaunchedEffect(isActivityResumed) {
                    while (isActivityResumed) {
                        val month = store.uiState.value.visibleMonth
                        if (store.refreshDate() && store.uiState.value.visibleMonth == month) refreshRemote()
                        nowMinutes = LocalTime.now().toSecondOfDay() / 60
                        delay(30_000L - System.currentTimeMillis() % 30_000L)
                    }
                }
                val contextSnapshot = remember(uiState, availability) {
                    uiState.takeUnless {
                        availability != null || it.reminderBusy || it.pendingDeletion != null || it.draft?.approvalPending == true
                    }?.let { CalendarContextBuilder.fromState(it) }
                }

                LaunchedEffect(uiState.visibleMonth, isActivityResumed) {
                    if (isActivityResumed) refreshRemote()
                }

                PublishScreenContext(
                    contextPublisher,
                    isActivityResumed,
                    contextSnapshot,
                    source = task.owner to nowMinutes,
                    force = true,
                ) {
                    availability == null && !store.uiState.value.reminderBusy && task.isCurrent()
                }

                // spec/app/calendar/reminderReopen.md, "Confirm submits only the same reviewed reminder once"
                val session = task.agentProbe.ownerSession.collectAsState().value
                val reopenVisit = foregroundVisit.collectAsState().value
                val ownerVisible = session != null && reopenVisit != null && isActivityResumed && availability == null &&
                    task.owner === session
                fun currentReminder(): Boolean = ownerVisible && foregroundVisit.value === reopenVisit &&
                    task.agentProbe.ownerSession.value === session && task.isCurrent() && availability == null &&
                    uiState === store.uiState.value && uiState.selectedReminder != null &&
                    isActivityResumed && hasWindowFocus() && !isFinishing && !isDestroyed &&
                    AlphaCrossAppIntents.isUnlocked(this@CalendarActivity)
                fun cancelChange() {
                    lifecycleScope.launch { if (currentReminder()) store.cancelChange(uiState) }
                }
                LaunchedEffect(uiState.changing, session, reopenVisit) {
                    val change = uiState.changing ?: return@LaunchedEffect
                    val undo = change.undo ?: return@LaunchedEffect
                    if (change.sending) return@LaunchedEffect
                    delay(undo.remaining(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime()))
                    val latest = store.uiState.value
                    if (latest.changing === change && foregroundVisit.value === reopenVisit &&
                        task.agentProbe.ownerSession.value === session && task.isCurrent()
                    ) lifecycleScope.launch { store.cancelChange(latest) }
                }
                fun cancelReopen() {
                    if (uiState.reopening?.sending == false && currentReminder()) store.cancelReopen(uiState)
                }
                if (uiState.reminderBusy) {
                    DisposableEffect(Unit) {
                        val secure = WindowManager.LayoutParams.FLAG_SECURE
                        val added = (window.attributes.flags and secure) == 0
                        if (added) window.addFlags(secure)
                        onDispose { if (added) window.clearFlags(secure) }
                    }
                }

                BackHandler(
                    enabled = uiState.reopening != null || uiState.draft != null ||
                        uiState.selectedEventId != null || uiState.selectedReminder != null,
                ) {
                    when {
                        uiState.changing != null -> cancelChange()
                        uiState.reopening != null -> cancelReopen()
                        uiState.draft != null -> store.closeDraft()
                        uiState.selectedEventId != null -> store.closeEventDetail()
                        uiState.selectedReminder != null -> store.closeReminder(uiState)
                    }
                }

                availability?.let { AvailabilityDialog(it) }
                val visit = uiState.creating
                val slot = remember(session, ownerVisible) {
                    if (session != null && ownerVisible) ReminderCreationFile(applicationContext, session.ownerScope) else null
                }
                var kept by remember(slot, visit) { mutableStateOf<KeptCreation?>(null) }
                var loaded by remember(slot, visit) { mutableStateOf(false) }
                var unreadable by remember(slot, visit) { mutableStateOf(false) }
                LaunchedEffect(slot, visit) {
                    if (slot != null) {
                        try {
                            kept = slot.read()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            unreadable = true
                        }
                        loaded = true
                    }
                }
                fun sameVisit() = ownerVisible && foregroundVisit.value === reopenVisit &&
                    task.agentProbe.ownerSession.value === session && store.uiState.value.creating == visit
                fun live() = sameVisit() && task.isCurrent() && availability == null &&
                    isActivityResumed && hasWindowFocus() && !isFinishing && !isDestroyed &&
                    AlphaCrossAppIntents.isUnlocked(this@CalendarActivity)
                if (visit != null) {
                    if (loaded && !unreadable && slot != null && session != null) {
                        val editor = remember(slot, visit) {
                            ReminderComposer(slot, session, uiState.selectedDate, kept, ZoneId.systemDefault())
                        }
                        QuickReminderPage(editor, ::live, send = { request ->
                            calendarReminderCall(this@CalendarActivity, CalendarCreateRequest.METHOD, request.argument, ::sameVisit)
                        }) { saved ->
                            if (live()) {
                                store.endCreation(visit, saved)
                                if (saved) refreshRemote()
                            }
                        }
                    } else {
                        CreationUnavailable(unreadable) { store.endCreation(visit, false) }
                    }
                } else CalendarScreen(
                    uiState = uiState,
                    creationLabel = when {
                        !loaded || !ownerVisible -> null
                        unreadable -> "Reminder draft unavailable"
                        kept?.pending == true -> "Check pending reminder"
                        kept != null -> "Resume reminder draft"
                        else -> "Add reminder"
                    },
                    onStartCreation = {
                        if (live() && store.startCreation(uiState)) {
                            contextPublisher.clear()
                            displayedCalendar = null
                            currentScreen()
                        }
                    },
                    nowMinutes = nowMinutes,
                    onSelectViewMode = store::selectViewMode,
                    onSelectDate = store::selectDate,
                    onJumpToToday = store::jumpToToday,
                    onOpenMonthPicker = store::openMonthPicker,
                    onClosePanel = store::closeCalendarPanel,
                    onOpenSearch = store::openCalendarSearch,
                    onEditSearch = store::updateCalendarSearch,
                    onChooseMonthDay = store::chooseMonthDay,
                    navigation = navigation,
                    onShiftMonth = store::shiftMonthPicker,
                    onSyncNow = {
                        if (cloudProbe?.isConnected == false) {
                            store.refreshLocalCalendar()
                            refreshRemote()
                        } else {
                            feedRead?.cancel()
                            feedRead = lifecycleScope.launch { store.refreshCalendar() }
                        }
                    },
                    onOpenEvent = { store.openEvent(it) },
                    onOpenReminder = { reminder ->
                        if (isActivityResumed && task.isCurrent() && availability == null && !isFinishing &&
                            AlphaCrossAppIntents.isUnlocked(this@CalendarActivity)
                        ) store.openReminder(uiState, reminder)
                    },
                    onCloseReminder = { store.closeReminder(uiState) },
                    onSnooze = if (ownerVisible) {
                        {
                            lifecycleScope.launch {
                                if (currentReminder() && !uiState.reminderBusy) {
                                    contextPublisher.clear()
                                    store.snoozeReminder(uiState)
                                }
                            }
                            Unit
                        }
                    } else null,
                    onStartChange = if (ownerVisible) {
                        {
                            if (currentReminder() && store.startChange(uiState)) {
                                contextPublisher.clear()
                                currentScreen()
                            }
                        }
                    } else null,
                    onReviewTime = { time -> if (currentReminder()) store.reviewTime(uiState, time) },
                    onCancelChange = ::cancelChange,
                    onSubmitChange = {
                        lifecycleScope.launch {
                            if (session != null && currentReminder()) {
                                store.submitChange(uiState, session, android.os.SystemClock.elapsedRealtime()) { request, attempt ->
                                    fun live() = foregroundVisit.value === reopenVisit &&
                                        task.agentProbe.ownerSession.value === session && store.uiState.value.changing === attempt
                                    val answer = calendarReminderCall(this@CalendarActivity, CalendarReminderRequest.METHOD, request.argument, ::live)
                                    answer.takeIf { live() && isActivityResumed && hasWindowFocus() && !isFinishing && !isDestroyed }
                                }
                            }
                        }
                    },
                    onStartReopen = if (ownerVisible) {
                        {
                            if (currentReminder() && store.startReopen(uiState)) {
                                contextPublisher.clear()
                                currentScreen()
                            }
                        }
                    } else null,
                    onCancelReopen = ::cancelReopen,
                    onConfirmReopen = {
                        lifecycleScope.launch {
                            if (currentReminder() && uiState.reopening?.sending == false) store.confirmReopen(uiState)
                        }
                    },
                    onCloseEventDetail = store::closeEventDetail,
                    onNewEvent = { store.openNewEventDraft() },
                    onNewEventAtHour = { date, hour ->
                        store.openNewEventDraft(date = date, startHour = hour)
                    },
                    onEditEvent = { id ->
                        if (canChangeEvent(uiState, id)) store.openEditEventDraft(id)
                    },
                    onDraftFieldChange = store::updateDraftField,
                    onDraftAllDayChange = store::setDraftAllDay,
                    onDraftShiftDate = store::shiftDraftStartDate,
                    onDraftTimeStep = store::stepDraftTime,
                    onDraftSelectCalendar = store::selectDraftCalendar,
                    onCloseDraft = { store.closeDraft(it) },
                    onSaveDraft = { visit ->
                        val draft = uiState.draft
                        if (isActivityResumed && draft?.visit == visit && draft === store.uiState.value.draft &&
                            (!draft.requiresProviderWrite || hasCalendarAccess())
                        ) {
                            saveDraft(visit)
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
                        requestAccess(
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
                    onDraftControlPlaced = { control, coordinates, current ->
                        uiState.draft?.let { placedDraftControls[control] = PlacedDraftControl(it.visit, coordinates, current) }
                        currentScreen()
                    },
                    onDraftViewportPlaced = { coordinates ->
                        draftViewport.value = uiState.draft?.let { it.visit to coordinates }
                        currentScreen()
                    },
                    onEventRowPlaced = { position, event, coordinates, current ->
                        placedEventRows[position] = PlacedEventRow(uiState, event, coordinates, current)
                        currentScreen()
                    },
                    onEventDetailPlaced = { coordinates ->
                        placedEventDetail = uiState to coordinates
                        currentScreen()
                    },
                    onScreenRendered = { settled ->
                        displayedCalendar = if (settled) uiState to today else null
                        currentScreen()
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        store.retireChange()
        setIntent(intent)
        if (!store.uiState.value.reminderBusy) store.refreshLocalCalendar()
        handleIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        when (store.uiState.value.panel) {
            CalendarPanel.Month -> outState.putString(CALENDAR_PANEL_STATE, "month")
            is CalendarPanel.Search -> {
                outState.putString(CALENDAR_PANEL_STATE, "search")
            }
            CalendarPanel.Closed -> Unit
        }
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        task.agentProbe.tryBind(onConnected = {}, onDisconnected = {})
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        store.refreshDate(forceRead = true)
    }

    private fun refreshRemote() {
        val cloud = cloudProbe ?: return
        if (!isActivityResumed || agentFeedBlock != null) return
        fun readFeed() {
            if (cloud !== cloudProbe || !isActivityResumed || agentFeedBlock != null || store.uiState.value.reminderBusy) return
            feedRead?.cancel()
            feedRead = lifecycleScope.launch { store.syncRemoteSources() }
        }
        cloud.connect(onConnected = ::readFeed)
        if (!cloud.isConnected) readFeed()
    }

    override fun onPause() {
        isActivityResumed = false
        retireAvailability()
        currentScreen()
        agentOpen?.cancel()
        agentOpen = null
        agentFeedBlock = null
        feedRead?.cancel()
        feedRead = null
        store.leaveCalendar()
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
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        if (!topResumed) {
            store.retireChange()
            retireAvailability()
            val shown = store.uiState.value
            if (shown.reopening?.sending == false) store.cancelReopen(shown)
        }
        foregroundVisit.value = if (topResumed) foregroundVisit.value ?: Any() else null
        currentScreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) store.retireChange()
        currentScreen()
    }

    override fun currentScreen(): CalendarScreenFrame? {
        placedDraftControls.values.removeAll { !it.coordinates.isAttached }
        placedEventRows.values.removeAll { !it.coordinates.isAttached }
        val frame = displayedCalendar?.takeIf {
            availability == null && isActivityResumed && foregroundVisit.value != null && task.isCurrent() && !savingDraft &&
                it.first === store.uiState.value && !it.first.reminderBusy &&
                it.first.pendingDeletion == null && it.first.draft?.approvalPending != true
        }?.let { (state, today) ->
            val viewport = draftViewport.value?.takeIf { (visit, coordinates) ->
                state.draft?.visit == visit && coordinates.isAttached
            }?.second?.boundsInWindow()
            val availableBottom = keyboardViewportBottom()
            val rowBottom = rowViewportBottom()
            fun fullyVisible(coordinates: LayoutCoordinates, bounds: Rect, bottom: Float): Boolean =
                !bounds.isEmpty && bounds.width + 1 >= coordinates.size.width &&
                    bounds.height + 1 >= coordinates.size.height && bounds.bottom <= bottom
            val visible = placedDraftControls.filterValues { control ->
                if (viewport == null || state.draft?.visit != control.visit || !control.current()) return@filterValues false
                val area = control.coordinates.boundsInWindow()
                fullyVisible(control.coordinates, area, rowBottom) && viewport.containsScreenRow(area, rowBottom)
            }.keys
            val placed = if (state.canOpenVisibleEventRows()) {
                placedEventRows.filterValues { it.owner === state && it.current() }
            } else emptyMap()
            val bounds = placed.mapValues { (_, row) -> row.coordinates.boundsInWindow() }
            val timeline = state.panel == CalendarPanel.Closed && state.viewMode == CalendarViewMode.DAY
            val controls = if (state.draft == null) navigation.visible(state.panel) { label, area ->
                area.bottom <= rowBottom && (label !in calendarHourLabels || bounds.values.none { !it.isEmpty && area.overlaps(it) })
            } else emptySet()
            val rows = placed.mapNotNull { (position, row) ->
                val area = bounds.getValue(position)
                if (!fullyVisible(row.coordinates, area, rowBottom) ||
                    (timeline && bounds.any { (later, other) -> later > position && !other.isEmpty && area.overlaps(other) })
                ) return@mapNotNull null
                CalendarEventRow(position, row.event, row.coordinates)
            }.sortedBy { it.position }
            val detail = state.selectedEvent?.takeIf {
                placedEventDetail?.let { (owner, coordinates) ->
                    owner === state && coordinates.isAttached &&
                        fullyVisible(coordinates, coordinates.boundsInWindow(), availableBottom.toFloat())
                } == true
            }
            val last = renderedCalendar.value
            if (last != null && last.state === state && last.today == today && last.visibleDraftControls == visible &&
                last.visibleNavigation == controls && last.visibleEventRows == rows && last.drawnEvent === detail
            ) last else CalendarScreenFrame(state, today, visible, controls, rows, detail)
        }
        screenRendered(frame)
        renderedCalendar.value = frame
        return frame
    }

    override fun describeScreen(state: CalendarScreenFrame): ScreenSurface? {
        val visit = foregroundVisit.value ?: return null
        return store.calendarScreenSurface(state) { matches ->
            val expected = store.uiState.value
            val pickingDay = state.state.selectedDate != expected.selectedDate && expected.panel == CalendarPanel.Closed &&
                (expected.viewMode == CalendarViewMode.DAY || expected.viewMode == CalendarViewMode.AGENDA) &&
                expected.draft == null && expected.selectedEventId == null && expected.selectedReminder == null
            val openingEvent = state.state.canOpenVisibleEventRows() && expected.selectedEvent != null && expected.draft == null
            fun current(live: CalendarUiState) = live === expected ||
                ((pickingDay || openingEvent) && live.navigationRevision == expected.navigationRevision)
            fun confirmed(frame: CalendarScreenFrame?) = frame != null && frame.state === store.uiState.value &&
                current(frame.state) && matches(frame)
            val observed = combine(foregroundVisit, store.uiState, renderedCalendar) { active, live, frame ->
                if (active !== visit || !current(live)) false else true.takeIf { confirmed(frame) }
            }.first { it != null }
            true.takeIf { observed == true && foregroundVisit.value === visit && confirmed(currentScreen()) }
        }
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
            requestAccess(missing.toTypedArray())
            return false
        }
        return true
    }

    private fun openMeetingUrl(rawUrl: String) {
        val safeUrl = CalendarMeetingLinkExtractor.sanitizeMeetingUrl(rawUrl) ?: return
        val intent = Intent(Intent.ACTION_VIEW, safeUrl.toUri()).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            android.widget.Toast.makeText(this, R.string.calendar_toast_no_meeting_app, android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: SecurityException) {
            android.widget.Toast.makeText(this, R.string.calendar_toast_meeting_link_blocked, android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    private suspend fun confirmDraft(draft: CalendarDraft): Boolean {
        val visit = foregroundVisit.value ?: foregroundVisit.first { it != null } ?: return false
        fun shown(frame: CalendarScreenFrame?): Boolean {
            if (frame == null || frame.state !== store.uiState.value || frame.state.draft !== draft) return false
            val (owner, viewport) = draftViewport.value ?: return false
            return owner == draft.visit && viewport.isAttached && !viewport.boundsInWindow().isEmpty
        }
        val observed = combine(foregroundVisit, store.uiState, renderedCalendar, draftViewport) { active, live, frame, _ ->
            if (active !== visit || live.draft !== draft) false else true.takeIf { shown(frame) }
        }.first { it != null }
        return observed == true && foregroundVisit.value === visit && shown(currentScreen())
    }

    private fun retireAvailability() {
        availability?.cancel()
        availability = null
    }

    private fun handleIntent(intent: Intent?) {
        agentOpen?.cancel()
        agentOpen = null
        agentFeedBlock = null
        retireAvailability()
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeLiveHandoff(intent)?.let { verified ->
            val initial = store.uiState.value
            val feedBlock = if (verified.uri == AlphaCalendarEdit.URI
                || verified.uri == AlphaCalendarAvailability.URI
                || verified.uri == AlphaCalendarDelete.URI
            ) {
                Any().also {
                    agentFeedBlock = it
                    feedRead?.cancel()
                    feedRead = null
                }
            } else null
            agentOpen = lifecycleScope.launch {
                try {
                    if (initial.reminderBusy) {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                        return@launch
                    }
                    val visit = if (verified.uri == AlphaCalendarAvailability.URI || verified.uri == AlphaCalendarDelete.URI) {
                        withTimeoutOrNull(CalendarStore.COLD_OPEN_BROKER_WAIT_MS) {
                            foregroundVisit.first { it != null }
                        }
                    } else null
                    val session = withTimeoutOrNull(CalendarStore.COLD_OPEN_BROKER_WAIT_MS) {
                        snapshotFlow { isActivityResumed }.first { it }
                        task.agentProbe.ownerSession.first { it != null }
                    }
                    if (session == null || !verified.matchesSession(session) || !isActivityResumed ||
                        store.uiState.value.reminderBusy ||
                        !store.stillOnPage(initial, allowExistingDraft = verified.uri == AlphaCalendarEdit.URI)
                    ) {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                        return@launch
                    }
                    task.setSession(session)
                    if (verified.uri == AlphaCalendarAvailability.URI) {
                        val window = AlphaCalendarAvailability.parse(verified.payload)
                        val zone = ZoneId.systemDefault()
                        val settled = store.uiState.value
                        fun canRead() = checkSelfPermission(Manifest.permission.READ_CALENDAR) ==
                            android.content.pm.PackageManager.PERMISSION_GRANTED
                        val readable = canRead()
                        fun current() = visit != null && foregroundVisit.value === visit && isActivityResumed &&
                            !isFinishing && !isDestroyed && readable == canRead() &&
                            task.isCurrent() && task.agentProbe.ownerSession.value === session &&
                            verified.admissionCurrent(30_000L) && AlphaCrossAppIntents.isUnlocked(this@CalendarActivity) &&
                            store.uiState.value.navigationRevision == settled.navigationRevision &&
                            !store.uiState.value.reminderBusy && store.stillOnPage(settled) && ZoneId.systemDefault() == zone
                        if (window == null || !verified.expectsReceipt || !current() ||
                            ZoneId.of(window.timeZone()).rules != zone.rules
                        ) {
                            verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                            return@launch
                        }
                        val review = AvailabilityReview(
                            window, CalendarAvailabilitySource(this@CalendarActivity), ::current,
                            requestRead = if (readable) null else ::requestAvailabilityRead,
                        )
                        availability = review
                        contextPublisher.clear()
                        currentScreen()
                        val expiry = launch {
                            verified.awaitAdmissionLost(30_000L)
                            review.cancel()
                        }
                        try {
                            val answer = review.awaitAnswer()
                            if (readable && availability === review && current() && window.checkedAnswer(answer) != null) {
                                verified.reply(true, answer)
                            } else {
                                verified.reply(false, null, AlphaAgentOpenContract.FAIL_ROUTE_REFUSED)
                            }
                        } finally {
                            expiry.cancel()
                            if (availability === review) {
                                retireAvailability()
                                currentScreen()
                            }
                        }
                        return@launch
                    }
                    if (verified.uri == AlphaCalendarDelete.URI) {
                        if (verified.admissionCurrent(30_000L)) cloudProbe?.connectIfNeeded()
                        val expiry = launch {
                            verified.awaitAdmissionLost(30_000L)
                            if (store.uiState.value.pendingDeletion != null) {
                                store.cancelDeleteEvent()
                            }
                        }
                        try {
                            CalendarAgentDelete.openAndAwaitConfirmation(
                                store = store,
                                verified = verified,
                                zone = ZoneId.systemDefault(),
                                syncTimeoutMs = CalendarStore.COLD_OPEN_SYNC_TIMEOUT_MS,
                            ) {
                                visit != null && foregroundVisit.value === visit && isActivityResumed &&
                                    !isFinishing && !isDestroyed && !store.uiState.value.reminderBusy &&
                                    task.isCurrent() && task.agentProbe.ownerSession.value === session &&
                                    verified.admissionCurrent(30_000L) && AlphaCrossAppIntents.isUnlocked(this@CalendarActivity)
                            }
                        } finally {
                            expiry.cancel()
                        }
                        return@launch
                    }
                    if (verified.uri == AlphaCalendarEdit.URI && verified.admissionCurrent()) cloudProbe?.connectIfNeeded()
                    CalendarAgentOpenHandler.apply(store, verified, confirmDraft = ::confirmDraft) {
                        isActivityResumed && !store.uiState.value.reminderBusy && task.agentProbe.ownerSession.value === session &&
                            verified.admissionCurrent() && AlphaCrossAppIntents.isUnlocked(this@CalendarActivity)
                    }
                } catch (e: CancellationException) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    throw e
                } finally {
                    if (feedBlock != null && agentFeedBlock === feedBlock) {
                        agentFeedBlock = null
                        if (isActivityResumed && availability == null && store.uiState.value.draft == null &&
                            store.uiState.value.pendingDeletion == null &&
                            (verified.uri == AlphaCalendarAvailability.URI || verified.uri == AlphaCalendarDelete.URI ||
                                verified.uri == AlphaCalendarEdit.URI)
                        ) {
                            refreshRemote()
                        }
                    }
                }
            }
            return
        }
        val state = store.uiState.value
        if (state.draft != null || state.pendingDeletion != null || state.selectedReminder != null || state.reminderBusy) return
        val beginExtra = if (intent.hasExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME)) {
            intent.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, -1L)
        } else {
            null
        }
        val endExtra = if (intent.hasExtra(CalendarContract.EXTRA_EVENT_END_TIME)) {
            intent.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, -1L)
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
                    store.closeEventDetail()
                    store.selectDate(date)
                    store.selectViewMode(CalendarViewMode.DAY)
                }
            }
            ParsedCalendarIntent.Mode.INSERT_EVENT -> store.openInsertDraft(parsed)
        }
    }

    private companion object {
        const val CALENDAR_PANEL_STATE = "calendar_panel"
        const val ACCESS_ASKED = "access_asked"
    }
}
