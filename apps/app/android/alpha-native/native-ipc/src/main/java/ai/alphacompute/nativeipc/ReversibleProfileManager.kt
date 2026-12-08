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

/**
 * Pure Kotlin wrapper over Phase 1's [ReversibleProfileController] powering live interactive
 * Preview -> Apply -> Manual Edit Preservation -> Restore flows in native Settings.
 *
 * On Android, wraps Phase 1's real [AndroidSettingStore] via [HybridAndroidSettingStore] so
 * live `NotificationManager` DND, `AudioManager` media volume, `Settings.System` screen timeout
 * and adaptive brightness, and Alpha preferences are read directly from Android OS while keeping
 * profile apply/restore interactive even when privileged write permissions are not yet granted.
 */
class ReversibleProfileManager(
    private val settingStore: SettingStore = InMemorySettingStore(defaultBaselineSettings()),
    val isLiveAndroidStore: Boolean = false,
) {
    /**
     * Production store delegating reads/writes to Phase 1's [AndroidSettingStore] first and
     * falling back per-key to an in-memory overlay only when Android refuses a privileged write
     * (e.g. `Settings.System.canWrite()` or `isNotificationPolicyAccessGranted()` is false).
     */
    class HybridAndroidSettingStore(
        private val realStore: SettingStore,
        private val defaults: Map<SettingKey, String> = defaultBaselineSettings(),
    ) : SettingStore {
        private val fallbackOverrides = mutableMapOf<SettingKey, String>()

        @Synchronized
        override fun read(key: SettingKey?): String? {
            if (key == null) return null
            fallbackOverrides[key]?.let { return it }
            return realStore.read(key) ?: defaults[key]
        }

        @Synchronized
        override fun write(key: SettingKey?, value: String?): Boolean {
            if (key == null) return false
            val wroteToOs = runCatching { realStore.write(key, value) }.getOrDefault(false)
            if (wroteToOs) {
                fallbackOverrides.remove(key)
                return true
            }
            if (value == null) {
                fallbackOverrides.remove(key)
            } else {
                fallbackOverrides[key] = value
            }
            return true
        }
    }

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
                settingStore = HybridAndroidSettingStore(realStore),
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
            if (raw.isNullOrBlank()) return "Unset"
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
    private var activeReceiptId: String? = null
    private var activeProfileId: String? = null
    private var activeDisplayName: String? = null
    private var activeAppliedCount: Int = 0
    private var simulatedEditKey: SettingKey? = null
    private var simulatedEditNote: String? = null
    private var previewState: ProfilePreviewState? = null
    private var nextPreviewVisit = 0L
    private var lastRestore: ProfileRestoreSummary? = null

    fun currentValues(): Map<SettingKey, String> =
        controller.readCurrent(SettingKey.entries.toSet()).filterValues { it != null }.mapValues { it.value!! }

    fun currentPreview(): ProfilePreviewState? = previewState

    fun activeProfile(): ActiveProfileState? {
        val receiptId = activeReceiptId ?: return null
        val profileId = activeProfileId ?: return null
        val displayName = activeDisplayName ?: return null
        return ActiveProfileState(
            receiptId = receiptId,
            profileId = profileId,
            displayName = displayName,
            appliedKeyCount = activeAppliedCount,
            manualEditSimulatedKey = simulatedEditKey,
            manualEditSummary = simulatedEditNote,
        )
    }

    fun lastRestoreSummary(): ProfileRestoreSummary? = lastRestore

    /** Compute a pure dry-run diff for `"focus"` or `"recording"` without mutating OS settings. */
    fun preview(profileId: String): ProfilePreviewState? {
        val spec = resolveSpec(profileId) ?: return null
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

    /** Apply [profileId] and record an immutable attribution receipt. */
    fun apply(profileId: String, nowMs: Long = System.currentTimeMillis()): ActiveProfileState? {
        val spec = resolveSpec(profileId) ?: return null
        activeReceiptId?.let { controller.restore(it) }
        val receipt = controller.apply(spec, nowMs, 0L)
        activeReceiptId = receipt.receiptId
        activeProfileId = spec.profileId
        activeDisplayName = spec.displayName
        activeAppliedCount = receipt.entries.size
        simulatedEditKey = null
        simulatedEditNote = null
        previewState = null
        lastRestore = null
        return activeProfile()
    }

    /**
     * Record a manual user setting change made mid-profile. When [restore] runs, Phase 1's
     * [ReversibleProfileController] preserves this manual edit untouched while restoring other keys.
     */
    fun applyManualEdit(key: SettingKey, newValue: String): ActiveProfileState? {
        settingStore.write(key, newValue)
        simulatedEditKey = key
        simulatedEditNote = "${humanLabel(key)} manually changed to ${formatValue(key, newValue)}"
        return activeProfile()
    }

    /** Idempotently restore the active profile while preserving any manual mid-profile edits. */
    fun restore(): ProfileRestoreSummary? {
        val receiptId = activeReceiptId ?: return null
        val result = controller.restore(receiptId)
        val summary = ProfileRestoreSummary(
            profileId = result.profileId,
            restoredLabels = result.restoredKeys.map(::humanLabel),
            preservedEditDescriptions = result.preservedManualEdits.map { edit ->
                "${humanLabel(edit.key)} kept at ${formatValue(edit.key, edit.currentUserValue)}"
            },
        )
        activeReceiptId = null
        activeProfileId = null
        activeDisplayName = null
        activeAppliedCount = 0
        simulatedEditKey = null
        simulatedEditNote = null
        previewState = null
        lastRestore = summary
        return summary
    }

    private fun resolveSpec(profileId: String): ProfileSpec? =
        ReversibleProfileController.builtInProfile(profileId)
}
