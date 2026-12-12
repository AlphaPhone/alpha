package ai.alphacompute.nativeapp.calendar

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import ai.alphacompute.nativeapp.common.ipc.forSession
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
    )
    private var owner: ResidentSession? = null
    var cloudProbe: AndroidCloudBrokerProbe? = null
        private set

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

class CalendarActivity : ScreenActionActivity<CalendarUiState>() {
    private val task by viewModels<CalendarTask>()
    private val store get() = task.store
    private val cloudProbe get() = task.cloudProbe
    private lateinit var contextPublisher: AlphaContextPublisher
    private var isActivityResumed by mutableStateOf(false)
    private var feedRead: Job? = null
    private var agentOpen: Job? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        store.refreshLocalCalendar()
        refreshRemote()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "calendar")
        task.setSession(task.agentProbe.ownerSession.value)
        lifecycleScope.launch {
            task.agentProbe.ownerSession.collect { session ->
                feedRead?.cancel()
                contextPublisher.clear()
                task.setSession(session)
                if (session != null && isActivityResumed) refreshRemote()
            }
        }
        store.refreshLocalCalendar()
        if (savedInstanceState == null) handleIntent(intent)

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
                        refreshRemote()
                    },
                    onOpenEvent = { store.openEvent(it) },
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
        task.agentProbe.tryBind(onConnected = {}, onDisconnected = {})
        contextPublisher.connect()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        store.refreshLocalCalendar()
    }

    private fun refreshRemote() {
        val cloud = cloudProbe ?: return
        if (!isActivityResumed) return
        fun readFeed() {
            if (cloud !== cloudProbe || !isActivityResumed) return
            feedRead?.cancel()
            feedRead = lifecycleScope.launch { store.syncRemoteSources() }
        }
        cloud.connect(onConnected = ::readFeed)
        if (!cloud.isConnected) readFeed()
    }

    override fun onPause() {
        isActivityResumed = false
        agentOpen?.cancel()
        agentOpen = null
        feedRead?.cancel()
        feedRead = null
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
        agentOpen?.cancel()
        if (intent == null) return
        AlphaNativeAgentOpenActivity.consumeHandoff(intent)?.let { verified ->
            val initial = store.uiState.value
            agentOpen = lifecycleScope.launch {
                try {
                    val session = withTimeoutOrNull(CalendarStore.COLD_OPEN_BROKER_WAIT_MS) {
                        snapshotFlow { isActivityResumed }.first { it }
                        task.agentProbe.ownerSession.first { it != null }
                    }
                    if (session == null || !verified.matchesSession(session) || !isActivityResumed ||
                        !store.stillOnPage(initial)
                    ) {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                        return@launch
                    }
                    task.setSession(session)
                    CalendarAgentOpenHandler.apply(store, verified) {
                        isActivityResumed && task.agentProbe.ownerSession.value === session
                    }
                } catch (e: CancellationException) {
                    verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                    throw e
                }
            }
            return
        }
        val state = store.uiState.value
        if (state.draft != null || state.pendingDeletion != null) return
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
                    store.selectDate(date)
                    store.selectViewMode(CalendarViewMode.DAY)
                }
            }
            ParsedCalendarIntent.Mode.INSERT_EVENT -> store.openInsertDraft(parsed)
        }
    }
}
