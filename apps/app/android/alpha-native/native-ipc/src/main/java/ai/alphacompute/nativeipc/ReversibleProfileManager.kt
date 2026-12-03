package ai.alphacompute.nativeipc

import ai.alphacompute.control.ReversibleProfileController
import ai.alphacompute.control.ReversibleProfileController.InMemorySettingStore
import ai.alphacompute.control.ReversibleProfileController.ProfileSpec
import ai.alphacompute.control.ReversibleProfileController.SettingKey

/**
 * Pure Kotlin wrapper over Phase 1's [ReversibleProfileController] powering live interactive
 * Preview -> Apply -> Manual Edit Preservation -> Restore flows in native Settings.
 */
class ReversibleProfileManager(
    initialSettings: Map<SettingKey, String> = defaultBaselineSettings(),
) {
    companion object {
        fun defaultBaselineSettings(): Map<SettingKey, String> = mapOf(
            SettingKey.DO_NOT_DISTURB to "off",
            SettingKey.NOTIFICATION_SILENCE to "disabled",
            SettingKey.SCREEN_TIMEOUT_SECONDS to "60",
            SettingKey.HOME_SHORTCUTS to "default",
        )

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
                SettingKey.MEDIA_VOLUME -> "$raw%"
            }
        }
    }

    private val store = InMemorySettingStore(initialSettings)
    private val controller = ReversibleProfileController(store)
    private var activeReceiptId: String? = null
    private var activeProfileId: String? = null
    private var activeDisplayName: String? = null
    private var activeAppliedCount: Int = 0
    private var simulatedEditKey: SettingKey? = null
    private var simulatedEditNote: String? = null
    private var previewState: ProfilePreviewState? = null
    private var lastRestore: ProfileRestoreSummary? = null

    fun currentValues(): Map<SettingKey, String> = store.snapshot()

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

    fun dismissPreview() {
        previewState = null
    }

    /** Apply [profileId] and record an immutable attribution receipt. */
    fun apply(profileId: String, nowMs: Long = System.currentTimeMillis()): ActiveProfileState? {
        val spec = resolveSpec(profileId) ?: return null
        // Restore any previously active profile cleanly before applying a different preset.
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
        store.write(key, newValue)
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
