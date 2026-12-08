package ai.alphacompute.os.overlay

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import android.os.RemoteException
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.IAlphaPlatformBroker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pure-Kotlin launch intent contract for [AlphaQuickSettingsTileService],
 * testable on the JVM without requiring Android framework inflation.
 */
data class QuickSettingsLaunchContract(
    val action: String,
    val targetPackage: String,
    val targetActivityClass: String,
    val flags: Int,
    val launchSource: String,
) {
    fun toAndroidIntent(): Intent = Intent(action).apply {
        component = ComponentName(targetPackage, targetActivityClass)
        addFlags(flags)
        putExtra(AlphaAssistSheetActivity.EXTRA_LAUNCH_SOURCE, launchSource)
    }
}

/** Opens the resident assistant above the current app, with a standalone sheet when Core is unavailable. */
class AlphaQuickSettingsTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var opening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        val tile = qsTile ?: return
        tile.label = getString(R.string.ask_alpha_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(R.string.qs_tile_subtitle)
        }
        tile.state = Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        val launch = Runnable {
            if (opening?.isCompleted == false || isLocked) return@Runnable
            opening = scope.launch {
                openQuickSettingsAssist(
                    openCore = ::openCoreAssist,
                    openStandalone = { if (!isLocked) launchAssistSheet() },
                )
            }
        }
        if (isLocked) {
            unlockAndRun(launch)
        } else {
            launch.run()
        }
    }

    override fun onStopListening() {
        opening?.cancel()
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun openCoreAssist(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || !AlphaIpcContract.hasSameSignatureAsCore(this)) {
            return false
        }
        val intent = Intent(AlphaIpcContract.ACTION_PLATFORM_BROKER).setPackage(AlphaIpcContract.CORE_PACKAGE)
        val connected = CompletableDeferred<IBinder?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { connected.complete(service) }
            override fun onServiceDisconnected(name: ComponentName) { connected.complete(null) }
            override fun onBindingDied(name: ComponentName) { connected.complete(null) }
            override fun onNullBinding(name: ComponentName) { connected.complete(null) }
        }
        try {
            if (!bindService(intent, connection, Context.BIND_AUTO_CREATE)) return false
            val binder = withTimeoutOrNull(CORE_BIND_TIMEOUT_MS) { connected.await() } ?: return false
            if (isLocked) return false
            return withContext(Dispatchers.IO) {
                IAlphaPlatformBroker.Stub.asInterface(binder).openAlphaQuickSettingsAssist()
            }
        } finally {
            try {
                unbindService(connection)
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    private fun launchAssistSheet() {
        val contract = buildLaunchContract(packageName)
        val intent = contract.toAndroidIntent()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE_QS_LAUNCH,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        private const val CORE_BIND_TIMEOUT_MS = 2_000L
        const val REQUEST_CODE_QS_LAUNCH: Int = 0x414C
        const val SOURCE_QUICK_SETTINGS_TILE: String = "quick_settings_tile"
        const val TARGET_ACTIVITY_CLASS: String = "ai.alphacompute.os.overlay.AlphaAssistSheetActivity"
        const val LAUNCH_FLAGS: Int =
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP

        /** Builds the deterministic intent contract used by the Quick Settings tile. */
        fun buildLaunchContract(targetPackage: String = "ai.alphacompute.os.overlay"): QuickSettingsLaunchContract =
            QuickSettingsLaunchContract(
                action = AlphaAssistSheetActivity.ACTION_TEXT_ASK,
                targetPackage = targetPackage,
                targetActivityClass = TARGET_ACTIVITY_CLASS,
                flags = LAUNCH_FLAGS,
                launchSource = SOURCE_QUICK_SETTINGS_TILE,
            )
    }
}

/** A lost reply leaves Core's launch uncertain, so only a definite refusal opens the fallback. */
internal suspend fun openQuickSettingsAssist(openCore: suspend () -> Boolean, openStandalone: () -> Unit) {
    val opened = try {
        openCore()
    } catch (_: SecurityException) {
        false
    } catch (_: RemoteException) {
        return
    }
    if (!opened) openStandalone()
}
