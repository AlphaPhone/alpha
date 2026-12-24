package ai.alphacompute.nativeapp.maps

import ai.alphacompute.nativeapp.common.ipc.ResidentSession
import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.core.net.toUri
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MapsNavigationServiceTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val notices = requireNotNull(app.getSystemService(NotificationManager::class.java))
    private var current = true
    private var interactive = true
    private val window = MapsGuidanceWindow { interactive }.apply { resumed = true }
    private val ended = mutableListOf<Boolean>()
    private var startId = 0

    @Before
    fun allow() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACCESS_FINE_LOCATION)
    }

    @After
    fun release() {
        MapsJourney.active?.end()
        notices.cancelAll()
    }

    private fun journey() = MapsJourney(app, 41, window, { current }) { ended += it }

    // spec/app/maps/index.md, "Leaving Maps keeps guidance with its service and ends it without; a pending "Use my location" and the Calendar return end"
    @Test
    fun leavingAndReopeningMapsDoesNotWaitForAndroidOrReviveTheFirstWatch() = runBlocking {
        val manager = requireNotNull(app.getSystemService(LocationManager::class.java))
        val locations = shadowOf(manager)
        locations.setLocationEnabled(true)
        locations.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val checking = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val phone = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? {
                if (name != Context.LOCATION_SERVICE) return super.getSystemService(name)
                check(Looper.myLooper() != Looper.getMainLooper())
                if (checking.count == 0L) return manager
                checking.countDown()
                check(resume.await(5, TimeUnit.SECONDS))
                return null
            }
        }
        val received = mutableListOf<MapsLocationAccess>()
        val tracker = AndroidMapsLocationTracker(phone, {}, { received.add(it) })
        try {
            tracker.start()
            assertTrue(checking.await(5, TimeUnit.SECONDS))
            tracker.stop()
            tracker.start()
            assertNull(tracker.access)
            assertTrue(received.isEmpty())
            resume.countDown()
            withTimeout(5_000) {
                while (received.isEmpty()) {
                    shadowOf(Looper.getMainLooper()).idle()
                    yield()
                }
            }
            assertEquals(listOf(MapsLocationAccess.PRECISE), received)
            assertTrue(tracker.watching(true))
            assertEquals(1, locations.getLocationUpdateListeners(LocationManager.GPS_PROVIDER).size)
            tracker.stop()
            assertFalse(tracker.watching(true))
        } finally {
            resume.countDown()
            tracker.close()
        }
        withTimeout(5_000) {
            while (locations.locationUpdateListeners.isNotEmpty()) yield()
        }
    }

    private suspend fun settleUntil(done: () -> Boolean) = withTimeout(30_000) {
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            yield()
        }
    }

    // spec/app/maps/connection.md, ""Use my location" gives up after 15 seconds without a fix"
    @Test
    fun theNetworkStandsInOnlyWhileGpsHasSaidNothingForFourSeconds() = runBlocking {
        val locations = shadowOf(requireNotNull(app.getSystemService(LocationManager::class.java)))
        locations.setLocationEnabled(true)
        locations.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        locations.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        val fixes = mutableListOf<Pair<Double, Boolean>>()
        val tracker = AndroidMapsLocationTracker(app, { fixes += it.point.latitude to it.isApproximate }, {})
        fun report(provider: String, latitude: Double, laterMs: Long) {
            SystemClock.sleep(laterMs)
            locations.simulateLocation(Location(provider).apply {
                this.latitude = latitude
                longitude = 0.0
                accuracy = 5f
                time = System.currentTimeMillis()
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
            })
        }
        try {
            tracker.start()
            settleUntil { tracker.watching(true) }
            report(LocationManager.GPS_PROVIDER, 1.0, 0)
            settleUntil { fixes.size == 1 }
            report(LocationManager.NETWORK_PROVIDER, 2.0, 500)
            report(LocationManager.GPS_PROVIDER, 3.0, 1_500)
            settleUntil { 3.0 to false in fixes }
            report(LocationManager.NETWORK_PROVIDER, 4.0, 4_000)
            settleUntil { 4.0 to true in fixes }
            report(LocationManager.GPS_PROVIDER, 5.0, 1_000)
            settleUntil { 5.0 to false in fixes }
            assertEquals(listOf(1.0 to false, 3.0 to false, 4.0 to true, 5.0 to false), fixes)
        } finally {
            tracker.close()
        }
    }

    // spec/app/maps/index.md, ""Use my location" locates once when allowed, asks when it may, and otherwise opens Settings"
    @Test
    fun locatingAgainAfterLocationIsTurnedOnOverMapsLocatesThePhone() = runBlocking {
        val locations = shadowOf(requireNotNull(app.getSystemService(LocationManager::class.java)))
        locations.setLocationEnabled(false)
        val visit = ViewModelStore()
        val task = ViewModelProvider(visit, ViewModelProvider.AndroidViewModelFactory(app))[MapsTask::class.java]
        try {
            task.start()
            task.resume()
            settleUntil { !task.checkingLocation }
            task.recenter()
            settleUntil { task.store.uiState.value.statusMessage == MapsStore.DEVICE_LOCATION_OFF_MESSAGE }
            locations.setLocationEnabled(true)
            locations.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            task.recenter()
            settleUntil { task.store.uiState.value.statusMessage == MapsStore.FINDING_LOCATION_MESSAGE }
            assertTrue(task.store.uiState.value.isLocatingUser)
        } finally {
            visit.clear()
        }
    }

    // spec/app/maps/index.md, "A query another app hands to Maps opens as a search, never over navigation"
    // spec/app/maps/credits.md, "When the camera settles outside the area the shown copyright covers, the copyright is asked for that view, and within it nothing changes"
    @Test
    fun aPlaceChosenWhileCoverageLoadsDropsTheSearchAndNearbyViewsShareOneCopyright() = runBlocking {
        val asks = listOf<(MapsTask) -> Unit>(
            { it.store.updateSearchQuery("Harbour"); it.search() },
            { it.offer(Intent(Intent.ACTION_VIEW, "geo:0,0?q=Harbour".toUri())); it.consumeIntent() },
        )
        for (ask in asks) {
            val coverage = CompletableDeferred<Unit>()
            val requests = mutableListOf<CloudProxyRequest>()
            val cloud = object : MapsCloudBrokerProbe {
                override val isConnected = true
                override fun connect() = Unit
                override fun disconnect() = Unit
                override suspend fun request(request: CloudProxyRequest, timeoutMs: Long): CloudProxyResponse {
                    requests += request
                    val body = when (request.path) {
                        MapsCloudContract.PATH_CAPABILITIES -> {
                            coverage.await()
                            """{"available":true,"providerId":"google","attribution":"Google Maps",
                                "capabilities":{"map":true,"search":true,"modes":["drive"]},"tiles":{"tileSize":256}}"""
                        }
                        MapsCloudContract.PATH_TILES_VIEWPORT -> """{"providerId":"google","copyright":"Map data"}"""
                        else -> """{"places":[]}"""
                    }
                    return CloudProxyResponse(request.callId, 200, body)
                }
            }
            val owner = ViewModelStore()
            val task = ViewModelProvider(owner, ViewModelProvider.AndroidViewModelFactory(app))[MapsTask::class.java]
            val state = { task.store.uiState.value }
            fun asked(path: String) = requests.filter { it.path == path }
            try {
                ReflectionHelpers.setField(ReflectionHelpers.getField(task, "remote"), "cloudProbe", cloud)
                val sessions = ReflectionHelpers.getField<Any>(ReflectionHelpers.getField(task, "probe"), "sessions")
                ReflectionHelpers.getField<MutableStateFlow<ResidentSession?>>(sessions, "current").value =
                    ResidentSession.read("""{"state":"running","ownerScope":"${"a".repeat(64)}","epoch":1}""")
                task.start()
                task.resume()
                ask(task)
                settleUntil { asked(MapsCloudContract.PATH_CAPABILITIES).isNotEmpty() }
                task.store.dropPin(GeoPoint(37.5, -122.1))
                coverage.complete(Unit)
                settleUntil { state().cloudSurface != null }
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(MapsSheet.PLACE_DETAIL, state().activeSheet)
                assertTrue(asked(MapsCloudContract.PATH_PLACES_SEARCH).isEmpty())
                task.store.setActiveSheet(MapsSheet.NONE)
                ask(task)
                settleUntil { asked(MapsCloudContract.PATH_PLACES_SEARCH).size == 1 }

                val visit = task.visits.current.value
                fun moveTo(latitude: Double) {
                    val view = MapsViewport(15, latitude + 0.01, latitude - 0.01, -122.09, -122.11)
                    task.leaveViewport(visit, view)
                    task.refreshViewportCopyright(visit, view)
                }
                moveTo(37.5)
                settleUntil { state().viewportCopyright == "Map data" }
                for (latitude in listOf(37.505, 37.51, 37.515, 37.49)) {
                    moveTo(latitude)
                    assertEquals("Map data", state().viewportCopyright)
                }
                assertEquals(1, asked(MapsCloudContract.PATH_TILES_VIEWPORT).size)
                task.leaveViewport(visit, MapsViewport(15, 37.55, 37.53, -122.09, -122.11))
                assertEquals("", state().viewportCopyright)
                moveTo(37.54)
                settleUntil { asked(MapsCloudContract.PATH_TILES_VIEWPORT).size == 2 }
            } finally {
                owner.clear()
            }
        }
    }

    private fun MapsNavigationService.deliver(intent: Intent?) {
        assertEquals(Service.START_NOT_STICKY, onStartCommand(intent, 0, ++startId))
    }

    private fun MapsNavigationService.start(live: MapsJourney): Notification {
        assertTrue(live.start("Turn at Pine Street"))
        val intent = requireNotNull(shadowOf(app).nextStartedService)
        assertEquals(MapsJourney.START, intent.action)
        deliver(intent)
        assertSame(this, live.service)
        return requireNotNull(shadowOf(this).lastForegroundNotification)
    }

    private fun Notification.assertPrivate(text: String, generic: String) {
        assertEquals(Notification.VISIBILITY_PRIVATE, visibility)
        assertEquals(text, extras.getCharSequence(Notification.EXTRA_TEXT))
        val public = requireNotNull(publicVersion)
        assertEquals(generic, public.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertTrue(public.actions.isNullOrEmpty())
        assertNull(public.contentIntent)
    }

    // spec/app/maps/index.md, "The notification of this journey opens Maps on its guidance, or stops it"
    @Test
    fun privateTurnsAndActionsBelongToOneJourneyEvenWhenTheSameTaskStartsAgain() {
        val controller = Robolectric.buildService(MapsNavigationService::class.java).create()
        try {
            val service = controller.get()
            val first = journey()
            val notice = service.start(first)
            notice.assertPrivate("Turn at Pine Street", "Navigation in progress")
            assertEquals(Notification.VISIBILITY_PRIVATE, notices.getNotificationChannel(MapsJourney.CHANNEL).lockscreenVisibility)
            assertTrue(notice.contentIntent.isImmutable)
            val open = shadowOf(notice.contentIntent).savedIntent
            val stop = shadowOf(notice.actions.single().actionIntent).savedIntent
            assertSame(first, MapsJourney.matching(open))
            assertEquals(OpenMapsJourneyActivity::class.java.name, open.component?.className)
            assertEquals(MapsJourney.OPEN, open.action)
            assertEquals(MapsJourney.STOP, stop.action)
            assertFalse(open.dataString.orEmpty().contains("Pine"))
            first.end()
            val next = journey()
            val replacement = service.start(next)
            assertNull(MapsJourney.matching(open))
            service.deliver(stop)
            assertSame(next, MapsJourney.active)
            assertTrue(ended.isEmpty())
            val currentStop = shadowOf(replacement.actions.single().actionIntent).savedIntent
            service.deliver(currentStop)
            service.deliver(currentStop)
            assertEquals(listOf(true), ended)
            assertNull(MapsJourney.active)
        } finally {
            controller.destroy()
        }
    }

    // spec/app/maps/index.md, "Arriving with Maps away is told once on the phone"
    @Test
    fun arrivalBetweenPauseAndStopIsPrivateAndRetiresTheServiceOnlyOnce() {
        val controller = Robolectric.buildService(MapsNavigationService::class.java).create()
        try {
            val live = journey()
            controller.get().start(live)
            live.update("Pass Lake Street")
            notices.activeNotifications.single { it.id == MapsJourney.ONGOING }.notification
                .assertPrivate("Pass Lake Street", "Navigation in progress")
            window.resumed = false
            assertTrue(live.arrive("Juniper Park"))
            assertFalse(live.arrive("Other"))
            assertNull(MapsJourney.active)
            assertNull(live.service)
            notices.activeNotifications.single { it.id == MapsJourney.ARRIVAL }.notification
                .assertPrivate("Arrived at Juniper Park.", "Navigation complete")
            live.clearArrival()
            assertTrue(notices.activeNotifications.none { it.id == MapsJourney.ARRIVAL })
            assertTrue(ended.isEmpty())
        } finally {
            controller.destroy()
        }
    }

    // spec/app/maps/index.md, "The phone guides with the screen off only for the journey that just started"
    @Test
    fun lockBeforePauseCanReportArrivalButCannotStartANewJourney() {
        val controller = Robolectric.buildService(MapsNavigationService::class.java).create()
        try {
            val live = journey()
            controller.get().start(live)
            assertFalse(live.arrive("On screen"))
            assertTrue(notices.activeNotifications.none { it.id == MapsJourney.ARRIVAL })
            interactive = false
            assertTrue(live.arrive("Locked"))
            assertFalse(journey().start("Blocked"))
            notices.activeNotifications.single { it.id == MapsJourney.ARRIVAL }.notification
                .assertPrivate("Arrived at Locked.", "Navigation complete")
            interactive = true
            window.resumed = false
            assertFalse(journey().start("Paused"))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun endBeforeServiceDeliveryCannotPromoteOrInterruptTheNextJourney() {
        val controller = Robolectric.buildService(MapsNavigationService::class.java).create()
        try {
            val first = journey()
            assertTrue(first.start("Private turn"))
            val queued = requireNotNull(shadowOf(app).nextStartedService)
            first.end()
            val service = controller.get()
            service.deliver(queued)
            assertNull(shadowOf(service).lastForegroundNotification)
            val next = journey()
            service.start(next)
            service.deliver(queued)
            assertSame(next, MapsJourney.active)
            assertSame(service, next.service)
            assertTrue(ended.isEmpty())
        } finally {
            controller.destroy()
        }
    }

    // spec/app/maps/navigation.md, "Android confirms or loses the service of this journey"
    @Test
    fun lossOrDismissalRetiresOnlyTheLiveJourneyAndRestartCannotRestoreIt() {
        val controller = Robolectric.buildService(MapsNavigationService::class.java).create()
        val hidden = shadowOf(controller.get().start(journey()).deleteIntent).savedIntent
        controller.get().deliver(hidden)
        assertEquals(listOf(false), ended)
        controller.get().start(journey())
        controller.destroy()
        assertNull(MapsJourney.active)
        assertEquals(listOf(false, false), ended)
        val fresh = Robolectric.buildService(MapsNavigationService::class.java).create()
        try {
            fresh.get().deliver(null)
            fresh.get().deliver(Intent(hidden).setAction(MapsJourney.START))
            assertNull(shadowOf(fresh.get()).lastForegroundNotification)
        } finally {
            fresh.destroy()
        }
    }

    // spec/app/maps/index.md, "The phone guides with the screen off only for the journey that just started"
    @Test
    fun permissionAndOwnerAreRecheckedAtPromotionAndWhenActing() {
        val controller = Robolectric.buildService(MapsNavigationService::class.java).create()
        try {
            val service = controller.get()
            shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
            assertFalse(journey().start("Private turn"))
            assertNull(MapsJourney.active)
            allow()
            val stale = journey()
            assertTrue(stale.start("Private turn"))
            current = false
            service.deliver(shadowOf(app).nextStartedService)
            assertNull(stale.service)
            assertNull(shadowOf(service).lastForegroundNotification)
            assertEquals(listOf(false), ended)
            current = true
            val live = journey()
            val notice = service.start(live)
            current = false
            service.deliver(shadowOf(notice.actions.single().actionIntent).savedIntent)
            live.arrive("Stale place")
            assertNull(MapsJourney.active)
            assertEquals(listOf(false, false), ended)
            assertTrue(notices.activeNotifications.none { it.id == MapsJourney.ARRIVAL })
        } finally {
            controller.destroy()
        }
    }
}
