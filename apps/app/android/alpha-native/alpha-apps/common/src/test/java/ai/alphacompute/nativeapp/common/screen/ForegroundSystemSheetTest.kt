package ai.alphacompute.nativeapp.common.screen

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaContextRegistry
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForegroundSystemSheetTest {
    private data class SheetEvent(val token: IBinder, val sheetId: Long, val visible: Boolean)

    private class FakeRegistry : IAlphaContextRegistry.Stub() {
        val events = mutableListOf<SheetEvent>()

        override fun registerClient(clientToken: IBinder?) = Unit
        override fun publishContext(view: String?, route: String?, snapshotJson: String?, sensitive: Boolean, leaseMs: Long) = Unit
        override fun clearContext(view: String?) = Unit
        override fun getActiveContextJson(): String = ""
        override fun registerContextObserver(observer: ai.alphacompute.ipc.IAlphaContextObserver?) = Unit
        override fun unregisterContextObserver(observer: ai.alphacompute.ipc.IAlphaContextObserver?) = Unit
        override fun setForegroundAppBar(clientToken: IBinder?, topSinceNanos: Long, visible: Boolean) = Unit
        override fun registerBrowserVisit(source: ai.alphacompute.ipc.IAlphaBrowserPageSource?, resumedAtNanos: Long): Boolean = true
        override fun publishBrowserContext(
            source: ai.alphacompute.ipc.IAlphaBrowserPageSource?,
            route: String?,
            snapshotJson: String?,
            sensitive: Boolean,
            leaseMs: Long,
        ): Boolean = true
        override fun clearBrowserContext(source: ai.alphacompute.ipc.IAlphaBrowserPageSource?, release: Boolean): Boolean = true
        override fun publishForegroundContext(
            token: IBinder?,
            topSinceNanos: Long,
            view: String?,
            route: String?,
            snapshotJson: String?,
            sensitive: Boolean,
            leaseMs: Long,
        ): Boolean = true
        override fun clearForegroundContext(token: IBinder?, topSinceNanos: Long, release: Boolean): Boolean = true
        override fun setForegroundSystemSheet(clientToken: IBinder?, sheetId: Long, visible: Boolean) {
            if (clientToken != null) {
                events += SheetEvent(clientToken, sheetId, visible)
            }
        }
    }

    class TestScreenActivity : ScreenActionActivity<String>() {
        var throwOnStart: Boolean = false

        override fun currentScreen(): String = "browser"
        override fun describeScreen(state: String): ScreenSurface? = null

        override fun startActivity(intent: Intent, options: Bundle?) {
            if (throwOnStart) {
                super.startActivity(intent, options)
                return
            }
            super.startActivity(intent, options)
        }
    }

    class FailingStartScreenActivity : ScreenActionActivity<String>() {
        override fun currentScreen(): String = "browser"
        override fun describeScreen(state: String): ScreenSurface? = null

        @Suppress("OVERRIDE_DEPRECATION")
        override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
            throw ActivityNotFoundException("no chooser")
        }
    }

    private lateinit var app: Application
    private lateinit var registry: FakeRegistry

    @Suppress("DEPRECATION")
    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        registry = FakeRegistry()
        val sig = Signature(byteArrayOf(0x41, 0x4C, 0x50, 0x48))
        val pm = Shadows.shadowOf(app.packageManager)
        val selfInfo = pm.getInternalMutablePackageInfo(app.packageName)
        selfInfo.signatures = arrayOf(sig)
        selfInfo.signingInfo = SigningInfo()
        Shadows.shadowOf(selfInfo.signingInfo).setSignatures(selfInfo.signatures)

        val coreInfo = PackageInfo().apply {
            packageName = AlphaIpcContract.CORE_PACKAGE
            signatures = arrayOf(sig)
            signingInfo = SigningInfo()
            Shadows.shadowOf(signingInfo).setSignatures(signatures)
        }
        pm.installPackage(coreInfo)
        Shadows.shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(AlphaIpcContract.CORE_PACKAGE, "ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService"),
            registry.asBinder(),
        )
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
    }

    @Test
    fun chooserLaunchClaimsSystemSheetAndReleasesOnResumeOrStopWhileNonChooserIgnores() {
        val controller = Robolectric.buildActivity(TestScreenActivity::class.java).create().start().resume()
        val activity = controller.get()

        // Non-chooser navigation must not claim a system sheet hide hold.
        activity.startActivity(Intent(Intent.ACTION_VIEW))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(registry.events.isEmpty())

        // Launching Intent.createChooser claims the hold; onPause keeps it alive past arming timeout; onResume releases.
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.com/")
        activity.startActivity(Intent.createChooser(share, "Share page"))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, registry.events.size)
        assertTrue(registry.events[0].visible)

        controller.pause()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(3))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, registry.events.size)

        controller.resume()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, registry.events.size)
        assertFalse(registry.events[1].visible)
        assertEquals(registry.events[0].sheetId, registry.events[1].sheetId)

        // Launching a second chooser and leaving via onStop (e.g. picking a target or Home) releases the hold.
        ShadowSystemClock.advanceBy(Duration.ofMillis(5))
        activity.startActivity(Intent.createChooser(share, "Share page"))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(3, registry.events.size)
        assertTrue(registry.events[2].visible)

        controller.pause().stop()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(4, registry.events.size)
        assertFalse(registry.events[3].visible)
        assertEquals(registry.events[2].sheetId, registry.events[3].sheetId)

        controller.destroy()
    }

    @Test
    fun chooserLaunchWithoutPauseAutoReleasesAfterArmingTimeoutAndLaunchFailureReleasesImmediately() {
        val controller = Robolectric.buildActivity(TestScreenActivity::class.java).create().start().resume()
        val activity = controller.get()
        val share = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://example.com/")

        activity.startActivity(Intent.createChooser(share, "Share page"))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, registry.events.size)
        assertTrue(registry.events[0].visible)

        // If onPause never arrives (e.g. chooser aborted silently), arming timeout prevents a wedged hidden dock.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_500L))
        assertEquals(2, registry.events.size)
        assertFalse(registry.events[1].visible)
        controller.destroy()

        // If startActivity throws immediately, the hold is released synchronously.
        val failing = Robolectric.buildActivity(FailingStartScreenActivity::class.java).create().start().resume()
        var threw = false
        try {
            failing.get().startActivity(Intent.createChooser(share, "Share page"))
        } catch (_: ActivityNotFoundException) {
            threw = true
        }
        assertTrue(threw)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(registry.events.lastOrNull()?.visible != true)
        failing.destroy()
    }
}
