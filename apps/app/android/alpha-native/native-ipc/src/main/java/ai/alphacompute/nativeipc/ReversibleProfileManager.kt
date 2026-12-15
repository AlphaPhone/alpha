package ai.alphacompute.nativeipc

import ai.alphacompute.control.ReversibleProfileController
import ai.alphacompute.control.ReversibleProfileController.AndroidSettingStore
import ai.alphacompute.control.ReversibleProfileController.InMemorySettingStore
import ai.alphacompute.control.ReversibleProfileController.ProfileSpec
import ai.alphacompute.control.ReversibleProfileController.SettingKey
import ai.alphacompute.control.ReversibleProfileController.SettingStore
import android.app.NotificationManager
import android.content.Context
import android.provider.Settings

// spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
class ReversibleProfileManager(
    settingStore: SettingStore = InMemorySettingStore(defaultBaselineSettings()),
    val isLiveAndroidStore: Boolean = false,
) {
    companion object {
        fun defaultBaselineSettings(): Map<SettingKey, String> = mapOf(
            SettingKey.DO_NOT_DISTURB to "off",
            SettingKey.NOTIFICATION_SILENCE to "disabled",
            SettingKey.SCREEN_TIMEOUT_SECONDS to "60",
            SettingKey.HOME_SHORTCUTS to "default",
            SettingKey.AUTO_BRIGHTNESS to "enabled",
        )

        /** Build a live Android profile manager wired to Phase 1's [AndroidSettingStore]. */
        fun createAndroid(context: Context): ReversibleProfileManager {
            val realStore = AndroidSettingStore(context.applicationContext)
            return ReversibleProfileManager(
                settingStore = realStore,
                isLiveAndroidStore = true,
            )
        }

        /** Check whether this app currently holds Android DND policy and `WRITE_SETTINGS` access. */
        fun hasLiveOsWritePermissions(context: Context?): Boolean {
            if (context == null) return false
            val nm = runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull()
            val dndGranted = runCatching { nm?.isNotificationPolicyAccessGranted == true }.getOrDefault(false)
            val writeSettings = runCatching { Settings.System.canWrite(context) }.getOrDefault(false)
            return dndGranted && writeSettings
        }

        fun humanLabel(key: SettingKey): String = when (key) {
            SettingKey.DO_NOT_DISTURB -> "Do Not Disturb"
            SettingKey.NOTIFICATION_SILENCE -> "Notification silence"
            SettingKey.SCREEN_TIMEOUT_SECONDS -> "Screen timeout"
            SettingKey.HOME_SHORTCUTS -> "Home shortcuts"
            SettingKey.MEDIA_VOLUME -> "Media volume"
            SettingKey.AUTO_BRIGHTNESS -> "Adaptive brightness"
        }

        fun formatValue(key: SettingKey, raw: String?): String {
            if (raw.isNullOrBlank()) return when (key) {
                SettingKey.NOTIFICATION_SILENCE, SettingKey.HOME_SHORTCUTS -> "Unset"
                else -> "Unavailable"
            }
            return when (key) {
                SettingKey.DO_NOT_DISTURB -> when (raw) {
                    "off" -> "Off"
                    "priority" -> "Priority only"
                    "alarms_only" -> "Alarms only"
                    "total_silence" -> "Total silence"
                    else -> raw
                }
                SettingKey.NOTIFICATION_SILENCE -> when (raw) {
                    "enabled" -> "Silenced"
                    "disabled" -> "Normal"
                    else -> raw
                }
                SettingKey.SCREEN_TIMEOUT_SECONDS -> {
                    val secs = raw.toIntOrNull()
                    when {
                        secs == null -> raw
                        secs >= 60 && secs % 60 == 0 -> "${secs / 60} min"
                        else -> "$secs sec"
                    }
                }
                SettingKey.HOME_SHORTCUTS -> when (raw) {
                    "default" -> "Default"
                    "recording_pack" -> "Recording controls"
                    else -> raw
                }
                SettingKey.AUTO_BRIGHTNESS -> if (raw == "enabled") "On" else "Off"
                SettingKey.MEDIA_VOLUME -> "$raw"
            }
        }
    }

    private val controller = ReversibleProfileController(settingStore)
    private var change: ProfileChange? = null
    private var previewState: ProfilePreviewState? = null
    private var nextPreviewVisit = 0L

    fun currentValues(): Map<SettingKey, String> =
        controller.readCurrent(SettingKey.entries.toSet()).filterValues { it != null }.mapValues { it.value!! }

    fun activeProfile(): ActiveProfileState? = change?.active

    /** Compute a pure dry-run diff for `"focus"` or `"recording"` without mutating OS settings. */
    fun preview(profileId: String): ProfilePreviewState? {
        val spec = resolveSpec(profileId) ?: return null
        if (activeProfile() != null) return null
        val raw = controller.preview(spec)
        val preview = ProfilePreviewState(
            visit = ++nextPreviewVisit,
            profileId = raw.profileId,
            displayName = raw.displayName,
            changes = raw.changes.map { change ->
                ProfileDiffRow(
                    key = change.key,
                    label = humanLabel(change.key),
                    beforeValue = formatValue(change.key, change.beforeValue),
                    targetValue = formatValue(change.key, change.targetValue),
                )
            },
            unchangedLabels = raw.unchangedKeys.map(::humanLabel),
        )
        previewState = preview
        return preview
    }

    fun dismissPreview(visit: Long): Boolean {
        if (previewState?.visit != visit) return false
        previewState = null
        return true
    }

    fun apply(profileId: String, nowMs: Long = System.currentTimeMillis()): ProfileApplication? {
        if (activeProfile() != null) return null
        val spec = resolveSpec(profileId) ?: return null
        val receipt = controller.apply(spec, nowMs, 0L)
        val active = if (receipt.entries.isEmpty()) null else ActiveProfileState(
            receipt.receiptId, spec.profileId, spec.displayName, receipt.entries.size,
        )
        previewState = null
        return ProfileApplication(active, receipt.failedKeys).also { change = it }
    }

    fun restore(): ProfileRestoreSummary? {
        val active = activeProfile() ?: return null
        val previous = change as? ProfileRestoreSummary
        val result = controller.restore(active.receiptId)
        return ProfileRestoreSummary(
            active = if (result.ok) null else active.copy(appliedKeyCount = result.failedKeys.size),
            failedKeys = result.failedKeys,
            restoredLabels = previous?.restoredLabels.orEmpty() + result.restoredKeys.map(::humanLabel),
            preservedEditDescriptions = previous?.preservedEditDescriptions.orEmpty() + result.preservedManualEdits.map { edit ->
                "${humanLabel(edit.key)} kept at ${formatValue(edit.key, edit.currentUserValue)}"
            },
        ).also { change = it }
    }

    private fun resolveSpec(profileId: String): ProfileSpec? =
        ReversibleProfileController.builtInProfile(profileId)
}
