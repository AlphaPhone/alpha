package ai.alphacompute.nativeapp.maps

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.nativeapp.common.ipc.AlphaAgentOpenContract
import ai.alphacompute.nativeapp.common.ipc.AlphaContextPublisher
import ai.alphacompute.nativeapp.common.ipc.AlphaCrossAppIntents
import ai.alphacompute.nativeapp.common.ipc.AlphaNativeAgentOpenActivity
import ai.alphacompute.nativeapp.common.ipc.AndroidBinderBrokerProbe
import ai.alphacompute.nativeapp.common.screen.ScreenActionActivity
import ai.alphacompute.nativeapp.common.screen.SearchPillFrames
import ai.alphacompute.nativeapp.common.theme.AlphaAppTheme
import ai.alphacompute.nativeapp.common.theme.enableAlphaEdgeToEdge
import ai.alphacompute.nativeui.theme.AlphaThemeMode
import ai.alphacompute.nativeui.theme.rememberAlphaThemeMode
import android.Manifest
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class MapsTask(application: Application) : AndroidViewModel(application) {
    private val database = AlphaMapsDatabase(application)
    private val probe = AndroidBinderBrokerProbe(application)
    private val sessions = probe.ownerSession
    private val custody = probe.alertSession
    val visits = MapsVisits({ sessions.value }, { custody.value?.ownerScope })
    private fun current() = visits.workIsCurrent()
    private val platform = AndroidMapsPlatformBrokerProbe(application, ::current)
    private val remote = HybridMapsRemoteService(
        platform, elapsedMs = SystemClock::elapsedRealtime, isCurrent = ::current,
    )
    val cloudWait = remote.cloudWait
    val store = MapsStore(
        remote, SqliteSavedPlacesPersistence(database),
        elapsedMs = SystemClock::elapsedRealtime, cancelFinder = ::cancelFinder,
    )
    val tiles = AndroidMapsTileLoader(
        context = application,
        fetchCloudTile = { coord ->
            val visit = visits.current.value
            val session = visit.session ?: return@AndroidMapsTileLoader null
            if (!visits.accepts(visit) || !store.uiState.value.usesCloudRasterMap) return@AndroidMapsTileLoader null
            val surfaceProvider = store.uiState.value.cloudSurface?.providerId ?: return@AndroidMapsTileLoader null
            val answer = remote.fetchCloudTile(coord, session) ?: return@AndroidMapsTileLoader null
            if (!visits.accepts(visit) || !store.uiState.value.usesCloudRasterMap ||
                store.uiState.value.cloudSurface?.providerId != surfaceProvider
            ) {
                return@AndroidMapsTileLoader null
            }
            answer
        },
    )
    val reviewedRecenter = ReviewedRecenter()
    private val tracker = AndroidMapsLocationTracker(application, { acceptFix(it, null) }, ::locationAccess, ::acceptFix)
    private var scope: CoroutineScope? = null
    private var capabilitiesJob: Job? = null
    private var capabilitiesVisit: MapsVisits.Visit? = null
    private var capabilitiesResolved = false
    private var viewportJob: Job? = null
    private var expiry: Job? = null
    private var waiting: Job? = null
    private var fine = false
    private var lastRerouteMs: Long? = null
    private var awaitingOwner: Job? = null
    private var binding = false
    private val window = MapsGuidanceWindow { AlphaCrossAppIntents.isUnlocked(application) }
    private var speechFocused = false
    private val speech = MapsGuidanceSpeech(application, ::spokenTurn, store::guidanceLocation)
    private var journey: MapsJourney? = null
    private var arrival: MapsJourney? = null
    private var pendingGuide: Pair<MapsVisits.Visit, RoutePlan>? = null
    private var notificationAnswered = false
    var pendingIntent: Intent? = null
        private set
    var permissionVisit: MapsVisits.Visit? = null
    val permissionPending get() = permissionVisit != null || pendingGuide != null
    var recenterAfterGrant = false

    init {
        viewModelScope.launch {
            cloudWait.collectLatest { wait ->
                if (wait != null) {
                    delay((wait.untilElapsedMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                    remote.expireWait()
                }
            }
        }
        viewModelScope.launch {
            combine(sessions, custody) { _, _ -> Unit }.collect { refreshOwner() }
        }
        viewModelScope.launch {
            store.uiState.collect { state ->
                speech.update()
                val live = journey ?: return@collect
                if (state.isNavigating) {
                    live.update(instruction(state))
                } else {
                    retireJourney()
                    if (!window.showing) stopWork(keepDirections = true)
                }
            }
        }
    }

    private fun refreshOwner(leaving: Boolean = false) {
        val running = scope != null
        val guiding = store.uiState.value.isNavigating
        val owner = visits.current.value.owner
        if (!visits.refresh(store, leaving) { stopWork() }) return
        if (owner != visits.current.value.owner) {
            remote.forgetAccount()
            tiles.clearCloudTiles()
            capabilitiesVisit = null
            capabilitiesResolved = false
        }
        speech.close()
        pendingGuide = null
        arrival?.clearArrival()
        arrival = null
        recenterAfterGrant = false
        if (guiding && !store.uiState.value.isNavigating) {
            store.showStatusMessage("The Maps account changed. Navigation ended.")
        }
        if (running && scope == null && window.showing && !leaving) startWork()
    }

    fun start() {
        remote.expireWait()
        binding = runCatching { probe.tryBind({}, {}) }.getOrDefault(false)
        refreshOwner()
        if (scope == null) startWork() else tiles.start()
        journey?.check()
    }

    private fun startWork() {
        if (scope == null) {
            scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
            tiles.start()
            remote.connect()
            watchCapabilities()
        }
        tracker.start()
    }

    private fun watchCapabilities() {
        capabilitiesJob?.cancel()
        capabilitiesJob = scope?.launch {
            combine(visits.current, platform.bindings) { visit, binding -> visit to binding }
                .collectLatest { (visit, binding) ->
                    if (!visits.accepts(visit)) return@collectLatest
                    if (visit.session == null) {
                        if (visit.owner == null) applyCloudSurface(visit, null, resolved = false)
                        return@collectLatest
                    }
                    if (binding == null) {
                        platform.connect()
                        return@collectLatest
                    }
                    var retryDelayMs = 3_000L
                    while (visits.accepts(visit)) {
                        if (capabilitiesVisit === visit && capabilitiesResolved && store.uiState.value.cloudSurface != null) {
                            return@collectLatest
                        }
                        val surface = remote.loadCapabilities(visit.session)
                        if (!visits.accepts(visit)) return@collectLatest
                        if (surface != null) {
                            applyCloudSurface(visit, surface, resolved = true)
                            return@collectLatest
                        }
                        delay(retryDelayMs)
                        retryDelayMs = 30_000L
                    }
                }
        }
    }

    private suspend fun ensureCapabilities(visit: MapsVisits.Visit) {
        if (capabilitiesVisit === visit && capabilitiesResolved) return
        val session = visit.session ?: return
        val surface = withTimeoutOrNull(3_000L) {
            remote.loadCapabilities(session)
        }
        if (visits.accepts(visit) && surface != null) {
            applyCloudSurface(visit, surface, resolved = true)
        }
    }

    private fun applyCloudSurface(visit: MapsVisits.Visit, surface: MapsCloudSurface?, resolved: Boolean) {
        if (!visits.accepts(visit)) return
        val previous = store.uiState.value.cloudSurface
        if (previous?.providerId != surface?.providerId || previous?.drawsCloudMap != surface?.drawsCloudMap) {
            tiles.clearCloudTiles()
        }
        store.setCloudSurface(surface)
        capabilitiesVisit = visit
        capabilitiesResolved = resolved
    }

    fun clearViewportCopyright(visit: MapsVisits.Visit) {
        if (!visits.accepts(visit)) return
        viewportJob?.cancel()
        viewportJob = null
        store.clearViewportCopyright()
    }

    fun refreshViewportCopyright(
        visit: MapsVisits.Visit,
        zoom: Int,
        north: Double,
        south: Double,
        east: Double,
        west: Double,
    ) {
        val work = scope ?: return
        if (!visits.accepts(visit)) return
        viewportJob?.cancel()
        viewportJob = null
        store.clearViewportCopyright()
        val surface = store.uiState.value.cloudSurface?.takeIf { it.drawsCloudMap } ?: return
        if (!north.isFinite() || !south.isFinite() || !east.isFinite() || !west.isFinite() ||
            north !in -90.0..90.0 || south !in -90.0..90.0 ||
            east !in -180.0..180.0 || west !in -180.0..180.0 ||
            north <= south
        ) return
        viewportJob = work.launch {
            val copyright = remote.fetchViewportCopyright(
                zoom = zoom,
                north = north,
                south = south,
                east = east,
                west = west,
                expectedProviderId = surface.providerId,
                resident = visit.session,
            )
            if (visits.accepts(visit)) {
                store.setViewportCopyright(surface.providerId, copyright)
            }
        }
    }

    fun refreshLocation() {
        if (scope == null || !current()) return
        store.expireFix()
        tracker.refresh()
    }

    private fun locationAccess(access: MapsLocationAccess) {
        if (scope == null || !current()) return
        if (!access.allowed || fine && access != MapsLocationAccess.PRECISE) {
            locationLost()
        }
        fine = access == MapsLocationAccess.PRECISE
        if (scope == null) return
        val policy = MapsInitialLocationPolicy.forStartupSync(hasPermission(), access.allowed) ?: return
        store.setLocationPermissionGranted(true)
        if (recenterAfterGrant && window.showing) {
            recenterAfterGrant = false
            recenter()
        } else if (store.currentLocation() == null) {
            tracker.requestFreshFix(policy)
        }
    }

    fun watchedPrecision(visit: MapsVisits.Visit): Boolean? = fine.takeIf {
        scope != null && window.resumed && !permissionPending && visit.session != null && visits.accepts(visit) &&
            tracker.watching(it)
    }

    private fun acceptFix(fix: MapsLocationFix, liveNanos: Long?) {
        if (!current()) return
        val current = scope ?: return
        waiting?.cancel()
        val recenter = reviewedRecenter.take(liveNanos, SystemClock.elapsedRealtimeNanos())
        val offRoute = store.onUserLocationUpdated(
            fix.point, fix.accuracyMeters, fix.isApproximate, fix.capturedAtMs, recenterOnce = recenter != null,
        ) { place ->
            journey?.let { if (it.arrive(place.name)) arrival = it }
        }
        val accepted = store.uiState.value.takeIf { scope === current && it.userFix == fix }
        recenter?.complete(accepted)
        if (accepted == null) return
        if (store.previewOnFix && window.showing) current.launch(start = CoroutineStart.UNDISPATCHED) { store.previewWithFix() }
        expiry?.cancel()
        expiry = current.launch {
            delay((fix.capturedAtMs + MAPS_MAX_FIX_AGE_MS + 1 - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
            store.expireFix()
        }
        val now = SystemClock.elapsedRealtime()
        if (offRoute && lastRerouteMs?.let { now - it < 15_000L } != true) {
            lastRerouteMs = now
            current.launch { store.rerouteActiveNavigation() }
        }
    }

    private fun locationLost() {
        reviewedRecenter.cancel()
        val guiding = store.uiState.value.isNavigating
        retireJourney()
        expiry?.cancel()
        waiting?.cancel()
        store.setLocationPermissionGranted(false)
        if (guiding) {
            store.showStatusMessage("Location unavailable. Navigation ended.")
            if (!window.showing) stopWork()
        }
    }

    val checkingLocation get() = tracker.access == null

    fun hasPermission() = tracker.access?.let { it != MapsLocationAccess.DENIED } == true

    fun grantedLocation() {
        recenterAfterGrant = true
        if (scope != null) tracker.start()
    }

    fun recenter() {
        reviewedRecenter.cancel()
        if (scope == null || !current()) return
        store.expireFix()
        if (tracker.access?.allowed != true) {
            if (!hasPermission()) store.onLocationPermissionDenied() else store.onDeviceLocationDisabled()
            return
        }
        waiting?.cancel()
        if (!store.recenterOnUserLocation()) {
            waiting = scope?.launch {
                delay(6_000L)
                store.onLocationWaitSlow()
            }
        }
        tracker.requestFreshFix(MapsLocationFixPolicy(true, AndroidMapsLocationTracker.NETWORK_GRACE_MS))
    }

    fun tryNetwork(shown: MapsUiState) {
        if (store.uiState.value !== shown || !shown.canTryNetwork || tracker.access?.allowed != true ||
            scope == null || !current() || !store.beginNetworkLookup(shown)) return
        tracker.requestFreshFix(MapsLocationFixPolicy(true, 0L, shareWithBeaconDb = true))
        waiting?.cancel()
        waiting = scope?.launch {
            delay(15_000L)
            store.onLocationWaitSlow()
        }
    }

    private fun cancelFinder() {
        waiting?.cancel()
        waiting = null
        recenterAfterGrant = false
        tracker.cancelFreshFixRequests()
    }

    fun dismissStatus() {
        if (store.uiState.value.isLocatingUser) cancelFinder()
        store.dismissStatusMessage()
    }

    fun search() {
        val visit = visits.current.value
        scope?.launch {
            ensureCapabilities(visit)
            if (visits.accepts(visit)) store.submitSearch()
        }
    }

    suspend fun watchCategories(visit: MapsVisits.Visit, show: (MapsCategoryProvider?) -> Unit) {
        if (scope == null || !visits.accepts(visit)) return
        remote.watchCategories(visit, platform.bindings) { provider ->
            show(provider?.takeIf { scope != null && visits.accepts(visit) })
        }
    }

    // spec/app/maps/index.md, "The search opens from the map, and a search waits for a provider, which it asks for, and is sent once one works"
    fun searchCategory(frame: MapsScreenFrame, category: MapsPlacement.Category): Boolean {
        val work = scope ?: return false
        val provider = frame.provider ?: return false
        val before = frame.state
        val pane = before.searchPane ?: return false
        if (store.uiState.value !== before || !before.emptyMapSearch || frame.visit !== provider.owner ||
            !visits.accepts(provider.owner) || !provider.available() || category !in frame.targets
        ) return false
        work.launch(start = CoroutineStart.UNDISPATCHED) {
            store.search(category.query, store.retireRequest(), pane = pane, category = provider)
        }
        return true
    }

    fun directions(place: MapPlace?, mode: TravelMode) {
        store.expireFix()
        if (place == null || store.uiState.value.selectedPlace != place) return
        scope?.launch { store.requestDirectionsToSelected(mode) }
    }

    // spec/app/maps/index.md, "The phone guides with the screen off only for the journey that just started"
    fun guide(visit: MapsVisits.Visit, route: RoutePlan?, taskId: Int, ask: (() -> Unit)? = null) {
        if (!window.showing || permissionPending || !visits.accepts(visit) || tracker.access?.allowed != true || route == null) return
        val state = store.uiState.value
        if (state.activeRoute !== route || state.isNavigating || state.isLoadingRoute) return
        if (ask != null && visit.session != null && !MapsJourney.permitted(getApplication()) &&
            state.supportsGuidance(route) && state.routeFromFix && store.guidanceLocation() != null
        ) {
            pendingGuide = visit to route
            notificationAnswered = false
            ask()
            return
        }
        if (!store.startNavigation(route)) return
        val live = MapsJourney(getApplication(), taskId, window, {
            scope != null && visits.accepts(visit) && tracker.access == MapsLocationAccess.PRECISE &&
                store.uiState.value.isNavigating
        }, ::refreshLocation, ::serviceEnded)
        arrival?.clearArrival()
        arrival = null
        if (visit.session != null && tracker.watching(true) && live.start(instruction(store.uiState.value))) {
            journey = live
            scope?.launch {
                delay(5_000L)
                if (journey === live && live.service == null) live.end(false)
            }
        } else store.showStatusMessage(ON_SCREEN_ONLY)
    }

    fun resumeGuide(taskId: Int, answered: Boolean = false, resumed: Boolean = true) {
        val pending = pendingGuide ?: return
        if (answered) notificationAnswered = true
        if (!notificationAnswered || !resumed) return
        pendingGuide = null
        guide(pending.first, pending.second, taskId)
    }

    private fun spokenTurn(): MapsTurn? {
        if (!speechFocused || !store.uiState.value.isNavigating || !window.showing ||
            tracker.access != MapsLocationAccess.PRECISE) return null
        val visit = visits.current.value
        return if (visits.accepts(visit)) store.uiState.value.spokenTurn(visit) else null
    }

    fun speechFocus(focused: Boolean) {
        speechFocused = focused
        speech.update()
    }

    private fun instruction(state: MapsUiState) =
        if (store.guidanceLocation() == null) MapsStore.PRECISE_GUIDANCE_MESSAGE
        else state.currentNavigationStep?.instruction ?: "Navigation in progress"

    private fun retireJourney() {
        val live = journey ?: return
        journey = null
        live.end()
    }

    private fun serviceEnded(fromNotice: Boolean) {
        journey = null
        if (!current()) {
            refreshOwner()
            return
        }
        if (tracker.access != MapsLocationAccess.PRECISE) {
            locationLost()
            return
        }
        val away = !window.showing
        if (!store.uiState.value.isNavigating) {
            if (away) stopWork(keepDirections = true)
            return
        }
        if (fromNotice || away) {
            store.stopNavigation()
            if (away) stopWork(keepDirections = true)
            store.showStatusMessage(if (fromNotice) "Navigation stopped from the notification." else PAUSED)
        } else store.showStatusMessage(ON_SCREEN_ONLY)
    }

    fun offer(intent: Intent?) {
        pendingGuide = null
        awaitingOwner?.cancel()
        pendingIntent?.let { AlphaNativeAgentOpenActivity.consumeHandoff(it)?.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY) }
        pendingIntent = intent
    }

    fun consumeIntent() {
        val intent = pendingIntent ?: return
        val signed = intent.action == AlphaAgentOpenContract.ACTION_AGENT_OPEN
        if (!signed && intent.dataString == null) {
            pendingIntent = null
            return
        }
        awaitingOwner?.cancel()
        awaitingOwner = viewModelScope.launch {
            if (binding && signed) {
                withTimeoutOrNull(5_000L) { sessions.first { it != null } }
            } else if (binding && visits.current.value.owner == null) {
                withTimeoutOrNull(MapsCloudContract.CONNECT_AWAIT_TIMEOUT_MS) {
                    combine(sessions, custody) { session, owner -> session != null || owner != null }.first { it }
                }
            }
            if (intent !== pendingIntent || scope == null) return@launch
            refreshOwner()
            pendingIntent = null
            val work = scope ?: return@launch
            val visit = visits.current.value
            if (signed) {
                val verified = AlphaNativeAgentOpenActivity.consumeHandoff(intent, visit.session) ?: return@launch
                work.launch handoff@{
                    if (!visits.accepts(visit)) {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                        return@handoff
                    }
                    ensureCapabilities(visit)
                    if (!visits.accepts(visit)) {
                        verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                        return@handoff
                    }
                    MapsAgentOpenHandler.apply(store, verified)
                }.invokeOnCompletion { failure ->
                    if (failure != null) verified.reply(false, null, AlphaAgentOpenContract.FAIL_NOT_READY)
                }
            } else {
                val parsed = MapsIntentParser.parseUri(intent.dataString) ?: return@launch
                work.launch {
                    ensureCapabilities(visit)
                    if (work === scope && current() && visits.accepts(visit)) {
                        store.handleParsedIntent(parsed)
                    }
                }
            }
        }
    }

    fun resume() {
        window.resumed = true
        if (scope == null) startWork() else refreshLocation()
    }

    fun pause() {
        reviewedRecenter.cancel()
        window.resumed = false
        speechFocus(false)
        if (journey == null && store.uiState.value.isNavigating) tracker.stop()
        awaitingOwner?.cancel()
    }

    fun stop() {
        window.resumed = false
        offer(null)
        if (journey?.check() == true) {
            waiting?.cancel()
            tracker.cancelFreshFixRequests()
            tiles.stop()
            return
        }
        val guiding = store.uiState.value.isNavigating
        if (guiding) store.stopNavigation()
        stopWork(keepDirections = guiding)
        refreshOwner(leaving = true)
        if (guiding) store.showStatusMessage(PAUSED)
    }

    private fun stopWork(keepDirections: Boolean = false) {
        reviewedRecenter.cancel()
        speech.close()
        retireJourney()
        if (scope == null) return
        capabilitiesJob?.cancel()
        capabilitiesJob = null
        viewportJob?.cancel()
        viewportJob = null
        capabilitiesResolved = false
        scope?.cancel()
        scope = null
        lastRerouteMs = null
        store.retireRequest()
        tracker.stop()
        if (keepDirections) store.releaseGuidanceFix() else store.setLocationPermissionGranted(false)
        tiles.stop()
        remote.disconnect()
    }

    override fun onCleared() {
        window.resumed = false
        offer(null)
        stopWork()
        arrival?.clearArrival()
        probe.unbind()
        tracker.close()
        tiles.close()
        database.close()
    }

    private companion object {
        const val ON_SCREEN_ONLY = "Navigation can continue only while Maps is on screen."
        const val PAUSED = "Navigation paused while the app is in the background. Tap Start to resume."
    }
}

private class LocationDisclosure(val visit: MapsVisits.Visit, val network: MapsUiState? = null)

class MapsActivity : ScreenActionActivity<MapsScreenFrame>() {
    private val task by viewModels<MapsTask>()
    private val store get() = task.store
    private lateinit var contextPublisher: AlphaContextPublisher
    private var isActivityResumed by mutableStateOf(false)
    private var displayedState: MapsUiState? = null
    private var displayedVisit: MapsVisits.Visit? = null
    private val screenFrames = MapsScreenFrames {
        clearScreenContext(contextPublisher)
        currentScreen()
    }
    private var disclosure by mutableStateOf<LocationDisclosure?>(null)
    private val access by lazy { getSharedPreferences("maps_permission", MODE_PRIVATE) }
    private var displayedStyle: MapTileStyle? = null
    private var displayedProvider: MapsCategoryProvider? = null
    private var foregroundVisit by mutableStateOf<Any?>(null)
    private val searchPills = SearchPillFrames<MapsUiState> { it.searchQuery }
    private val placements = MapsPlacements { currentScreen() }
    private val mounted = MutableStateFlow<MapsScreenFrame?>(null)
    private val focused = MutableStateFlow<Any?>(null)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        task.resumeGuide(taskId, answered = true, resumed = isActivityResumed)
    }

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        val visit = task.permissionVisit
        task.permissionVisit = null
        if (visit == null || !task.visits.accepts(visit)) return@registerForActivityResult
        if (granted) {
            task.grantedLocation()
        } else {
            task.recenterAfterGrant = false
            store.onLocationPermissionDenied()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableAlphaEdgeToEdge()

        contextPublisher = AlphaContextPublisher.create(applicationContext, "maps")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        if (savedInstanceState == null) task.offer(intent)
        setIntent(Intent(this, MapsActivity::class.java))

        setContent {
            val visit = task.visits.current.collectAsState().value
            val themeMode = rememberAlphaThemeMode(fallback = AlphaThemeMode.InkDark)
            AlphaAppTheme(themeMode = themeMode) {
                if (!task.visits.accepts(visit)) {
                    PublishScreenContext(contextPublisher, isActivityResumed, null)
                    return@AlphaAppTheme
                }
                fun resumed() = isActivityResumed && task.visits.accepts(visit)
                val credits = screenFrames.credits
                fun active() = resumed() && screenFrames.editor == null && screenFrames.credits == null
                val uiState by key(visit) { store.uiState.collectAsState() }
                val contextBuilder = remember(visit) { MapsContextBuilder() }
                val contextSnapshot = remember(contextBuilder, uiState) { contextBuilder.fromState(uiState) }

                LaunchedEffect(visit, disclosure) {
                    if (disclosure?.visit !== visit) disclosure = null
                    credits?.takeIf { it.from.visit !== visit }?.let { screenFrames.closeCredits(it) }
                }
                val editor = screenFrames.editor
                val shown = uiState
                PublishScreenContext(
                    contextPublisher,
                    isActivityResumed,
                    contextSnapshot.takeIf { disclosure == null && editor == null && credits == null },
                    source = visit to shown.takeIf { contextSnapshot.selectedObject != null },
                    selectionMatches = { frame ->
                        frame.visit === visit && frame.state === shown && frame.ordinary && when (shown.activeSheet) {
                            MapsSheet.PLACE_DETAIL -> MapsPlacement.Button.CLOSE_PLACE in frame.targets
                            MapsSheet.DIRECTIONS -> MapsPlacement.Button.CLOSE_DIRECTIONS in frame.targets
                            else -> false
                        }
                    },
                ) {
                    active() && disclosure == null
                }

                disclosure?.takeIf { it.visit === visit }?.let { dialog ->
                    val network = dialog.network != null
                    LaunchedEffect(dialog, shown) {
                        if ((network && shown !== dialog.network || !network && shown.locationPermissionGranted) &&
                            disclosure === dialog
                        ) disclosure = null
                    }
                    AlertDialog(
                        onDismissRequest = { disclosure = null },
                        title = { Text(if (network) "Try network location once?" else "Use your location in Maps?") },
                        text = {
                            Text(
                                if (network) {
                                    "BeaconDB can estimate your location from your IP address and nearby Wi-Fi " +
                                        "access point and cell tower identifiers. Maps sends these observations once. " +
                                        "You can keep waiting for GPS instead."
                                } else {
                                    "Maps uses your location for nearby searches and directions. Alpha Cloud and its " +
                                        "map providers receive your searches, search areas and route points. Alpha Cloud " +
                                        "keeps only the kind of request and its result. Maps can also send searches to " +
                                        "OpenStreetMap Nominatim and route points to OSRM. OpenStreetMap and " +
                                        "OpenStreetMap Germany receive requests for the map area you view."
                                },
                                modifier = Modifier.verticalScroll(rememberScrollState()),
                            )
                        },
                        dismissButton = { TextButton(onClick = { disclosure = null }) { Text("Cancel") } },
                        confirmButton = {
                            TextButton(onClick = {
                                if (active() && disclosure === dialog) {
                                    disclosure = null
                                    if (dialog.network != null) task.tryNetwork(dialog.network) else askForLocation()
                                }
                            }) { Text(if (network) "Use once" else "Continue") }
                        },
                    )
                }

                val focus = LocalFocusManager.current
                BackHandler(enabled = editor == null && credits == null && uiState.canGoBack) {
                    if (!active()) return@BackHandler
                    focus.clearFocus()
                    if (store.uiState.value.isLocatingUser) task.dismissStatus()
                    store.goBack()
                }

                val activePlace = uiState.selectedPlace
                val pane = foregroundVisit
                fun foreground() = resumed() && pane != null && pane === foregroundVisit &&
                    disclosure == null && !task.permissionPending && task.pendingIntent == null
                fun placeActions() = foreground() && screenFrames.editor == null && screenFrames.credits == null && hasWindowFocus()
                fun samePlace() = placeActions() && store.uiState.value.showsPlace(activePlace)
                fun mayExport() = placeActions() && store.uiState.value.mayExport(activePlace)
                if (editor != null) {
                    fun dismiss() { screenFrames.dismissName(editor) }
                    fun currentEdit() = screenFrames.editor === editor && foreground() && editor.matches(visit, store.uiState.value)
                    if (editor.matches(visit, shown)) {
                        PlaceNameDialog(editor, placements, ::dismiss, { value ->
                            if (currentEdit()) screenFrames.updateName(editor, value)
                        }) {
                            if (currentEdit() && store.nameSelectedPlace(editor.place, editor.text)) dismiss()
                        }
                    } else LaunchedEffect(editor) { dismiss() }
                }
                val shownRoute = uiState.activeRoute
                fun sameGuidance() = active() && shownRoute != null && shown.isNavigating &&
                    store.uiState.value.let { it.activeRoute === shownRoute && it.isNavigating }
                val wait by task.cloudWait.collectAsState()
                val search = uiState.searchPane?.visit?.takeIf { wait == null && visit.session != null && foreground() }
                var provider by remember(visit, pane, search) { mutableStateOf<MapsCategoryProvider?>(null) }
                LaunchedEffect(visit, pane, search) {
                    if (search != null && foreground()) task.watchCategories(visit) { provider = it }
                }
                MapsScreen(
                    uiState = uiState,
                    cloudWait = wait,
                    credits = credits,
                    categories = !uiState.isLocatingUser && provider?.available?.invoke() == true,
                    onOpenCredits = { button ->
                        if (placeActions()) currentScreen()?.takeIf { it.state === shown }?.let { screenFrames.openCredits(it, button) }
                    },
                    onCloseCredits = { screenFrames.closeCredits(it) },
                    onOpenSearch = { if (placeActions()) store.openSearchPane(shown) },
                    onResizeSearch = { if (active()) store.resizeSearch(shown, it) },
                    onCategory = { category ->
                        placeActions() && currentScreen()?.let {
                            it.state === shown && it.provider === provider && task.searchCategory(it, category)
                        } == true
                    },
                    announceStatus = foreground() && editor == null && !uiState.googleMapMissing,
                    tileLoader = task.tiles,
                    placements = placements,
                    onSearchPillPlaced = { pill, visible ->
                        searchPills.placed(pill, visible)
                        currentScreen()
                    },
                    onScreenRendered = { style ->
                        displayedVisit = visit
                        displayedState = uiState
                        displayedStyle = style
                        displayedProvider = provider
                        currentScreen()
                    },
                    onSearchQueryChange = { if (active()) store.updateSearchQuery(it) },
                    onSubmitSearch = { if (active()) task.search() },
                    onClearSearch = { if (active()) store.clearSearch() },
                    onPanAndZoom = { dx, dy, zoomFactor, tileSize ->
                        if (active()) store.panAndZoom(dx, dy, zoomFactor, tileSize)
                    },
                    onZoomIn = { if (active()) store.zoomBy(1.0) },
                    onRecenterGps = { if (active()) handleGpsRecenterTap(visit) },
                    onLongPressMap = { if (placeActions()) store.holdMap(it) },
                    onSelectPlace = { place ->
                        val current = store.uiState.value
                        if (placeActions() && current.activeSheet == MapsSheet.SEARCH_RESULTS &&
                            current.searchResults === shown.searchResults && current.searchResults.any { it === place }
                        ) store.selectPlace(place)
                    },
                    onSelectSavedPlace = {
                        if (placeActions() && store.uiState.value.offersSavedPlace(shown, it)) store.selectSavedPlace(it)
                    },
                    onSaveSelectedPlace = {
                        if (mayExport() && shown.savedPlaces === store.uiState.value.savedPlaces) store.saveSelectedPlace(it)
                    },
                    onNameSelectedPlace = {
                        if (placeActions()) screenFrames.openName(visit, shown, store.uiState.value)
                    },
                    onDeleteSavedPlace = {
                        val current = store.uiState.value
                        if (placeActions() && current.savedPlaces === shown.savedPlaces &&
                            current.activeSheet == shown.activeSheet && (shown.activeSheet == MapsSheet.SAVED_PLACES || samePlace())
                        ) store.deleteSavedPlace(it)
                    },
                    onRequestDirections = { if (active()) task.directions(activePlace, it) },
                    onStartNavigation = { if (placeActions()) startGuidance(visit, shownRoute) },
                    onAdvanceNavigationStep = {
                        if (sameGuidance() && shown.activeStepIndex == store.uiState.value.activeStepIndex) {
                            store.advanceNavigationStep()
                        }
                    },
                    onStopNavigation = { if (sameGuidance()) store.stopNavigation() },
                    onClearDirections = { if (active()) store.clearDirections() },
                    onCloseSheet = { if (active()) store.setActiveSheet(MapsSheet.NONE) },
                    onShareSelectedPlace = { if (mayExport()) shareSelectedPlace() },
                    onCallPhone = { if (samePlace()) dialPlacePhone(it) },
                    onCopyPhone = { if (mayExport()) copyPlacePhone(it) },
                    onOpenWebsite = { if (samePlace()) openPlaceWebsite(it) },
                    onDismissStatus = { if (active()) task.dismissStatus() },
                    onTryNetwork = {
                        if (active() && shown.canTryNetwork && store.uiState.value === shown) {
                            disclosure = LocationDisclosure(visit, shown)
                        }
                    },
                    onViewportCleared = { task.clearViewportCopyright(visit) },
                    onViewportChanged = { zoom, north, south, east, west ->
                        task.refreshViewportCopyright(visit, zoom, north, south, east, west)
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        task.reviewedRecenter.cancel()
        screenFrames.credits?.let { screenFrames.closeCredits(it) }
        disclosure = null
        task.offer(intent)
        setIntent(Intent(this, MapsActivity::class.java))
        if (isActivityResumed) {
            task.refreshLocation()
            task.consumeIntent()
        }
    }

    override fun onStart() {
        super.onStart()
        contextPublisher.connect()
        task.start()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        task.resume()
        task.speechFocus(foregroundVisit != null && hasWindowFocus())
        task.resumeGuide(taskId)
        if (task.recenterAfterGrant && !task.checkingLocation) {
            task.recenterAfterGrant = false
            if (task.hasPermission()) task.recenter()
        }
        task.consumeIntent()
    }

    override fun onPause() {
        isActivityResumed = false
        screenFrames.credits?.let { screenFrames.closeCredits(it) }
        task.pause()
        disclosure = null
        displayedState = null
        currentScreen()
        clearScreenContext(contextPublisher)
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) task.stop()
        contextPublisher.disconnect()
        super.onStop()
    }

    override fun onDestroy() {
        contextPublisher.close()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        focused.value = if (hasFocus) focused.value ?: Any() else null
        task.speechFocus(hasFocus && isActivityResumed && foregroundVisit != null)
    }

    override fun onAppBarForegroundChanged(topResumed: Boolean) {
        task.speechFocus(topResumed && isActivityResumed && hasWindowFocus())
        foregroundVisit = if (topResumed) foregroundVisit ?: Any() else null
        searchPills.foregroundChanged(topResumed)
        currentScreen()
    }

    override fun currentScreen(): MapsScreenFrame? {
        val state = displayedState?.takeIf {
            foregroundVisit != null && isActivityResumed && disclosure == null && !task.permissionPending &&
                displayedVisit?.let(task.visits::accepts) == true &&
                task.pendingIntent == null && it === store.uiState.value &&
                (it.canOfferMapControls() || it.isSearching && it.searchPane != null)
        }
        val search = searchPills.capture(state?.takeIf { placements.searchVisible() })
        val visible = placements.visibleTargets(rowViewportBottom())
        val button = visible.keys.filterIsInstance<MapsPlacement.Recenter>().singleOrNull()
        val targets = if (button == null || state == null) visible else {
            val precise = displayedVisit?.let(task::watchedPrecision)
            visible.mapKeys { (key, _) -> if (key === button) button.copy(precise = precise) else key }
        }
        val frame = screenFrames.capture(
            state, displayedStyle, search, targets, displayedVisit, placements.drawnName, displayedProvider, task.cloudWait.value != null,
        )
        screenRendered(frame)
        mounted.value = frame
        return frame
    }

    override fun describeScreen(state: MapsScreenFrame) = store.mapsScreenSurface(
        state, screenFrames, { before, category -> currentScreen() === before && task.searchCategory(before, category) },
        ::reviewedRecenter, ::confirmMountedScreen,
    )

    private suspend fun reviewedRecenter(frame: MapsScreenFrame, button: MapsPlacement.Recenter): Boolean? {
        val top = foregroundVisit ?: return false
        val owner = frame.visit ?: return false
        val precise = button.precise ?: return false
        val focus = focused.first { it != null } ?: return false
        fun current() = foregroundVisit === top && focused.value === focus && hasWindowFocus() && isActivityResumed &&
            AlphaIpcContract.isInteractiveAndUnlocked(this) && task.watchedPrecision(owner) == precise
        if (!current() || currentScreen() !== frame) return false
        val moved = task.reviewedRecenter.next(SystemClock.elapsedRealtimeNanos()) {
            current() && currentScreen() === frame
        } ?: return null
        if (!current()) return null
        return confirmMountedScreen(moved) { current() && it.centeredFrom(frame, button) }
    }

    private suspend fun confirmMountedScreen(
        expected: MapsUiState,
        matches: (MapsScreenFrame) -> Boolean,
    ): Boolean? {
        val visit = foregroundVisit ?: return null
        val owner = displayedVisit ?: return null
        val request = store.requestId
        fun confirmed(live: MapsUiState, rendered: MapsScreenFrame?): Boolean? =
            if (foregroundVisit !== visit || !task.visits.accepts(owner) || !store.matchesMountedState(expected, live, request)) false
            else true.takeIf { rendered != null && rendered.state === live && matches(rendered) }

        val result = combine(store.uiState, mounted, ::confirmed).first { it != null }
        return true.takeIf { result == true && confirmed(store.uiState.value, currentScreen()) == true }
    }

    private fun handleGpsRecenterTap(visit: MapsVisits.Visit) {
        if (!isActivityResumed || disclosure != null) return
        when (store.uiState.value.locateAction(task.hasPermission(), access.getBoolean("asked", false), task.permissionPending || task.checkingLocation)) {
            LocateAction.IGNORE -> Unit
            LocateAction.EXPLAIN -> disclosure = LocationDisclosure(visit)
            LocateAction.RECENTER -> task.recenter()
            LocateAction.SETTINGS -> {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                task.recenterAfterGrant = runCatching { startActivity(intent) }.isSuccess
                if (!task.recenterAfterGrant) store.showStatusMessage("App settings unavailable.")
            }
        }
    }

    private fun askForLocation() {
        if (task.hasPermission() || task.permissionPending || !isActivityResumed) return
        task.permissionVisit = task.visits.current.value
        access.edit { putBoolean("asked", true) }
        locationPermissionLauncher.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
        )
    }

    private fun startGuidance(visit: MapsVisits.Visit, route: RoutePlan?) {
        if (Build.VERSION.SDK_INT >= 33 && !access.getBoolean("askedNavigation", false)) {
            task.guide(visit, route, taskId) {
                access.edit { putBoolean("askedNavigation", true) }
                try {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } catch (_: RuntimeException) {
                    task.resumeGuide(taskId, answered = true, resumed = isActivityResumed)
                }
            }
        } else task.guide(visit, route, taskId)
    }

    private fun shareSelectedPlace() {
        val place = store.uiState.value.selectedPlace ?: return
        val coords = MapsProjection.formatCoordinates(place.point)
        val osmLink = "https://www.openstreetmap.org/?mlat=${place.point.latitude}&mlon=${place.point.longitude}#map=16/${place.point.latitude}/${place.point.longitude}"
        val body = "${place.name}\n${place.address.ifBlank { coords }}\n$osmLink"
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, place.name)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        try {
            startActivity(Intent.createChooser(shareIntent, "Share location"))
        } catch (_: ActivityNotFoundException) {
            store.showStatusMessage("No app available to share location.")
        } catch (_: SecurityException) {
            store.showStatusMessage("Sharing location is unavailable.")
        }
    }

    private fun dialPlacePhone(rawPhone: String) {
        val dialable = MapsPlaceContactUtils.sanitizeDialablePhone(rawPhone) ?: return
        val dialIntent = Intent(Intent.ACTION_DIAL, "tel:$dialable".toUri())
        try {
            startActivity(dialIntent)
        } catch (_: ActivityNotFoundException) {
            store.showStatusMessage("No phone app available.")
        } catch (_: SecurityException) {
            store.showStatusMessage("This device cannot open the phone app.")
        }
    }

    private fun copyPlacePhone(phone: String) {
        val cleaned = phone.trim()
        if (cleaned.isEmpty()) return
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("Phone number", cleaned))
        store.showStatusMessage("Copied phone number.")
    }

    private fun openPlaceWebsite(rawWebsite: String) {
        val safeUrl = MapsPlaceContactUtils.sanitizeWebsiteUrl(rawWebsite) ?: return
        val viewIntent = Intent(Intent.ACTION_VIEW, safeUrl.toUri()).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        try {
            startActivity(viewIntent)
        } catch (_: ActivityNotFoundException) {
            store.showStatusMessage("No browser available to open website.")
        } catch (_: SecurityException) {
            store.showStatusMessage("This device cannot open the website.")
        }
    }
}
