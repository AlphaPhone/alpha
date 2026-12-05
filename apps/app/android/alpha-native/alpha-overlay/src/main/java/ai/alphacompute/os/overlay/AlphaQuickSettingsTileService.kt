package ai.alphacompute.os.overlay

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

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

/**
 * Real Android Quick Settings tile ("Ask Alpha") that launches [AlphaAssistSheetActivity]
 * directly from Android's Quick Settings shade using [startActivityAndCollapse] with
 * an immutable [PendingIntent] on API 34+ (Android 14-16+).
 */
class AlphaQuickSettingsTileService : TileService() {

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
        val launch = Runnable { launchAssistSheet() }
        if (isLocked) {
            unlockAndRun(launch)
        } else {
            launch.run()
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
