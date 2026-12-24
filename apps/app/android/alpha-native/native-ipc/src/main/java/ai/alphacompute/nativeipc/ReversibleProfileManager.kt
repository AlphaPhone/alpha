package ai.alphacompute.nativeipc

import ai.alphacompute.control.ReversibleProfileController
import ai.alphacompute.control.ReversibleProfileController.AndroidSettingStore
import ai.alphacompute.control.ReversibleProfileController.InMemorySettingStore
import ai.alphacompute.control.ReversibleProfileController.ProfileReceipt
import ai.alphacompute.control.ReversibleProfileController.ProfileSpec
import ai.alphacompute.control.ReversibleProfileController.ReceiptEntry
import ai.alphacompute.control.ReversibleProfileController.SettingKey
import ai.alphacompute.control.ReversibleProfileController.SettingStore
import android.app.NotificationManager
import android.content.Context
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject

// spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
class ReversibleProfileManager(
    private val settingStore: SettingStore = InMemorySettingStore(defaultBaselineSettings()),
    val isLiveAndroidStore: Boolean = false,
    private val receipts: SettingsPreferenceStore = InMemorySettingsPreferenceStore(),
) {
    companion object {
        private const val KEY_ACTIVE_RECEIPT = "active_receipt"
        private const val RESTORED_LABELS = "restoredLabels"
        private const val PRESERVED_EDITS = "preservedEdits"

        fun defaultBaselineSettings(): Map<SettingKey, String> = mapOf(
            SettingKey.DO_NOT_DISTURB to "off",
            SettingKey.SCREEN_TIMEOUT_SECONDS to "60",
            SettingKey.AUTO_BRIGHTNESS to "enabled",
        )

        /** Build a live Android profile manager wired to [AndroidSettingStore]. */
        fun createAndroid(context: Context): ReversibleProfileManager {
            val realStore = AndroidSettingStore(context.applicationContext)
            return ReversibleProfileManager(
                settingStore = realStore,
                isLiveAndroidStore = true,
                receipts = AndroidSettingsPreferenceStore(context, AndroidSettingStore.PREFS_NAME),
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
            SettingKey.SCREEN_TIMEOUT_SECONDS -> "Screen timeout"
            SettingKey.MEDIA_VOLUME -> "Media volume"
            SettingKey.AUTO_BRIGHTNESS -> "Adaptive brightness"
        }

        fun formatValue(key: SettingKey, raw: String?): String {
            if (raw.isNullOrBlank()) return "Unavailable"
            return when (key) {
                SettingKey.DO_NOT_DISTURB -> when (raw) {
                    "off" -> "Off"
                    "priority" -> "Priority only"
                    "alarms_only" -> "Alarms only"
                    "total_silence" -> "Total silence"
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
                SettingKey.AUTO_BRIGHTNESS -> if (raw == "enabled") "On" else "Off"
                SettingKey.MEDIA_VOLUME -> "$raw"
            }
        }
    }

    private var controller = ReversibleProfileController(settingStore)

    /** What applying or restoring last did, or the profile that another screen or an earlier process left applied. */
    var change: ProfileChange? = null
        private set
    private var heldReceipt = ""
    private var previewState: ProfilePreviewState? = null
    private var nextPreviewVisit = 0L

    init {
        reopen()
    }

    /** Takes up the saved receipt when another screen or an earlier process wrote it. */
    fun reopen() {
        val saved = receipts.getString(KEY_ACTIVE_RECEIPT, "")
        if (saved == heldReceipt) return
        heldReceipt = saved
        previewState = null
        controller = ReversibleProfileController(settingStore)
        change = if (saved.isEmpty()) null else runCatching { reopenReceipt(JSONObject(saved)) }.getOrNull()
    }

    fun currentValues(): Map<SettingKey, String> =
        controller.readCurrent(SettingKey.entries.toSet()).filterValues { it != null }.mapValues { it.value!! }

    fun activeProfile(): ActiveProfileState? = change?.active

    /** Compute a pure dry-run diff for `"focus"` or `"recording"` without mutating OS settings. */
    fun preview(profileId: String): ProfilePreviewState? {
        val spec = resolveSpec(profileId) ?: return null
        reopen()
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
        reopen()
        if (activeProfile() != null) return null
        val spec = resolveSpec(profileId) ?: return null
        previewState = null
        val planned = controller.preview(spec).changes.associate { it.key to ReceiptEntry(it.key, it.beforeValue, it.targetValue) }
        if (!saveReceipt(ProfileReceipt("", spec.profileId, nowMs, 0L, planned, emptyList(), false))) {
            return ProfileApplication(null, planned.keys.toList()).also { change = it }
        }
        val receipt = controller.apply(spec, nowMs, 0L)
        saveReceipt(receipt)
        return ProfileApplication(activeState(spec, receipt), receipt.failedKeys).also { change = it }
    }

    private fun activeState(spec: ProfileSpec, receipt: ProfileReceipt) =
        if (receipt.entries.isEmpty()) null else ActiveProfileState(
            receipt.receiptId, spec.profileId, spec.displayName, receipt.entries.size,
        )

    private fun saveReceipt(receipt: ProfileReceipt, restoring: ProfileRestoreSummary? = null): Boolean = runCatching {
        val json = receipt.toJson()
        if (restoring != null) {
            json.put(RESTORED_LABELS, JSONArray(restoring.restoredLabels))
            json.put(PRESERVED_EDITS, JSONArray(restoring.preservedEditDescriptions))
        }
        val saved = if (receipt.restored || receipt.entries.isEmpty()) "" else json.toString()
        receipts.putString(KEY_ACTIVE_RECEIPT, saved)
        heldReceipt = saved
    }.isSuccess

    /** Applies the saved receipt again over its recorded baselines, so the controller holds it without touching a setting. */
    private fun reopenReceipt(saved: JSONObject): ProfileChange? {
        val spec = resolveSpec(saved.getString("profileId")) ?: return null
        val rows = saved.getJSONArray("entries").let { rows -> List(rows.length(), rows::getJSONObject) }
        fun values(field: String) = rows.mapNotNull { row ->
            SettingKey.fromWireName(row.getString("key"))?.let { it to if (row.isNull(field)) null else row.getString(field) }
        }.toMap()
        fun strings(field: String) = saved.getJSONArray(field).let { list -> List(list.length(), list::getString) }
        val applied = ProfileSpec(spec.profileId, spec.displayName, values("applied"))
        var baselines: Map<SettingKey, String?>? = values("baseline")
        val reopened = ReversibleProfileController(object : SettingStore {
            override fun read(key: SettingKey): String? =
                baselines.let { if (it == null) settingStore.read(key) else it[key] }

            override fun write(key: SettingKey, value: String?): Boolean =
                baselines != null || settingStore.write(key, value)
        })
        val receipt = reopened.apply(applied, saved.getLong("appliedAtMs"), 0L)
        baselines = null
        controller = reopened
        val active = activeState(spec, receipt)
        return if (saved.has(RESTORED_LABELS)) {
            ProfileRestoreSummary(active, receipt.entries.keys.toList(), strings(RESTORED_LABELS), strings(PRESERVED_EDITS))
        } else {
            ProfileApplication(active, strings("failedKeys").mapNotNull(SettingKey::fromWireName))
        }
    }

    fun restore(): ProfileRestoreSummary? {
        reopen()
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
        ).also { summary ->
            change = summary
            controller.getReceipt(active.receiptId)?.let { saveReceipt(it, summary) }
        }
    }

    private fun resolveSpec(profileId: String): ProfileSpec? =
        ReversibleProfileController.builtInProfile(profileId)
}
