package ai.alphacompute.nativeipc

import ai.alphacompute.notifications.NotificationPrivacyFilter
import kotlin.math.roundToInt

/**
 * Notification summary policy engine backed directly by Phase 1's fail-closed
 * [NotificationPrivacyFilter], live device RAM guardrail evaluation, real installed packages from
 * Android `PackageManager`, and durable [SettingsPreferenceStore] persistence.
 */
class NotificationPolicyEngine(
    deviceRamGb: Double = 8.0,
    private val prefs: SettingsPreferenceStore = InMemorySettingsPreferenceStore(),
    initialApps: List<InstalledAppDescriptor>? = null,
) {
    companion object {
        /** Minimum RAM threshold in GB for running local Gemma 4 E2B summarization smoothly. */
        const val MIN_LOCAL_MODEL_RAM_GB = 7.0

        /** Android 16/17 NotificationAssistant adjustment key for shade summaries. */
        const val KEY_SUMMARIZATION = "key_summarization"

        /** Android 16/17 NotificationAssistant adjustment key for smart notification bundles. */
        const val KEY_TYPE = "key_type"

        /** Convert raw `ActivityManager.MemoryInfo.totalMem` bytes to rounded gigabytes. */
        fun bytesToRamGb(totalMemBytes: Long): Double {
            if (totalMemBytes <= 0L) return 0.0
            val gb = totalMemBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
            return ((gb * 10.0).roundToInt() / 10.0).coerceAtLeast(0.5)
        }

        /** Whether [ramGb] meets [MIN_LOCAL_MODEL_RAM_GB] for local Gemma 4 E2B inference. */
        fun meetsLocalModelRamGuardrail(ramGb: Double): Boolean = ramGb >= MIN_LOCAL_MODEL_RAM_GB

        /** One snapshot for the page and the overlay, including edits made in another activity. */
        fun readDigest(prefs: SettingsPreferenceStore): Digest = synchronized(SettingsPreferenceStore.writeLock) {
            Digest(
                enabled = prefs.getBoolean(SettingsPreferenceStore.KEY_SHADE_SUMMARIES, true),
                smartBundles = prefs.getBoolean(SettingsPreferenceStore.KEY_SMART_BUNDLES, true),
                excluded = prefs.getStringSet(SettingsPreferenceStore.KEY_OPTED_OUT_PACKAGES)
                    .mapTo(mutableSetOf()) { it.trim() }.apply { remove("") },
            )
        }
    }

    class Digest internal constructor(
        val enabled: Boolean,
        val smartBundles: Boolean,
        internal val excluded: Set<String>,
    ) {
        fun allows(packageName: String): Boolean = enabled && packageName !in excluded
    }

    private val lock = SettingsPreferenceStore.writeLock

    @Volatile
    private var state = NotificationSummaryState(
        deviceRamGb = deviceRamGb,
        meetsLocalModelRamGuardrail = meetsLocalModelRamGuardrail(deviceRamGb),
        mode = if (meetsLocalModelRamGuardrail(deviceRamGb)) NotificationSummaryMode.HYBRID else NotificationSummaryMode.CLOUD_ONLY,
    )

    init {
        updateInstalledApps(initialApps.orEmpty())
    }

    fun currentState(): NotificationSummaryState = state

    /** Update detected device RAM live from `ActivityManager.MemoryInfo`. */
    fun updateDeviceRamGb(ramGb: Double): NotificationSummaryState = synchronized(lock) {
        state = state.copy(
            deviceRamGb = ramGb,
            meetsLocalModelRamGuardrail = meetsLocalModelRamGuardrail(ramGb),
        )
        state
    }

    /** Keep the scroll anchor while PackageManager runs, but retire the old rows' actions. */
    fun beginAppDiscovery(): NotificationSummaryState = synchronized(lock) { refresh(refreshing = true) }

    /**
     * Replace the per-app toggle list with real installed apps discovered via Android
     * `PackageManager`, preserving durable user opt-outs and enforcing fail-closed Privacy Shield
     * classification via [NotificationPrivacyFilter.classifyPackage].
     */
    fun updateInstalledApps(discoveredApps: List<InstalledAppDescriptor>): NotificationSummaryState {
        val cleaned = discoveredApps
            .mapNotNull { descriptor ->
                val pkg = descriptor.packageName.trim()
                if (pkg.isEmpty()) null else descriptor.copy(packageName = pkg)
            }
        val policies = buildPolicies(cleaned.distinctBy { it.packageName }).sortedWith(
            compareBy<AppNotificationPolicy> { it.lockedByPrivacyShield }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.appName }
                .thenBy { it.packageName },
        )
        return synchronized(lock) { refresh(policies, refreshing = false) }
    }

    private fun refresh(
        policies: List<AppNotificationPolicy> = state.appPolicies,
        refreshing: Boolean = state.refreshingApps,
        saveFailed: Boolean = false,
    ): NotificationSummaryState {
        val saved = try {
            readDigest(prefs)
        } catch (_: Exception) {
            null
        }
        val mode = runCatching {
            NotificationSummaryMode.fromId(prefs.getString(SettingsPreferenceStore.KEY_SUMMARY_MODE, state.mode.id))
        }.getOrDefault(state.mode)
        state = state.copy(
            shadeSummariesEnabled = saved?.enabled == true,
            smartBundlesEnabled = saved?.smartBundles == true,
            mode = mode,
            refreshingApps = refreshing,
            appPolicies = policies.map { app ->
                val allowed = saved != null && !app.lockedByPrivacyShield && app.packageName !in saved.excluded
                if (app.summarizeEnabled == allowed) app else app.copy(summarizeEnabled = allowed)
            },
            preferenceError = when {
                saved == null -> "Notification settings are unavailable. Reopen this page to try again."
                saveFailed -> "Couldn’t save your notification choice. Try again."
                else -> null
            },
        )
        return state
    }

    private inline fun change(write: (Digest) -> Unit): NotificationSummaryState = synchronized(lock) {
        val failed = try {
            write(readDigest(prefs))
            false
        } catch (_: Exception) {
            true
        }
        refresh(saveFailed = failed)
    }

    fun setShadeSummariesEnabled(enabled: Boolean): NotificationSummaryState = change {
        prefs.putBoolean(SettingsPreferenceStore.KEY_SHADE_SUMMARIES, enabled)
    }

    fun setSmartBundlesEnabled(enabled: Boolean): NotificationSummaryState = change {
        prefs.putBoolean(SettingsPreferenceStore.KEY_SMART_BUNDLES, enabled)
    }

    fun setSummaryMode(mode: NotificationSummaryMode): NotificationSummaryState = change {
        prefs.putString(SettingsPreferenceStore.KEY_SUMMARY_MODE, mode.id)
    }

    fun setAppSummarizeEnabled(packageName: String, enabled: Boolean): NotificationSummaryState = change { saved ->
        if (!state.livePackagesDiscovered || !saved.enabled || !state.shadeSummariesEnabled) return@change
        val pkg = packageName.trim()
        val app = state.appPolicies.firstOrNull { it.packageName == pkg } ?: return@change
        if (app.lockedByPrivacyShield || app.summarizeEnabled == enabled || saved.allows(pkg) == enabled) return@change
        val next = if (enabled) saved.excluded - pkg else saved.excluded + pkg
        prefs.putStringSet(SettingsPreferenceStore.KEY_OPTED_OUT_PACKAGES, next)
    }

    /** Evaluate a live notification through Phase 1's fail-closed [NotificationPrivacyFilter]. */
    fun evaluateNotification(
        packageName: String,
        title: String,
        text: String,
        visibility: Int = NotificationPrivacyFilter.VISIBILITY_PUBLIC,
        deviceLocked: Boolean = false,
        userUnlocked: Boolean = true,
        bigText: String = "",
        category: String = "",
    ): NotificationPrivacyFilter.FilterDecision {
        val saved = runCatching { readDigest(prefs) }.getOrNull()
        val input = NotificationPrivacyFilter.NotificationInput(
            packageName,
            title,
            text,
            bigText,
            category,
            visibility,
            deviceLocked,
            userUnlocked,
        )
        val excluded = if (saved?.enabled == true) saved.excluded else setOf(input.packageName)
        return NotificationPrivacyFilter.evaluate(input, excluded)
    }

    private fun buildPolicies(
        apps: List<InstalledAppDescriptor>,
    ): List<AppNotificationPolicy> = apps.map { descriptor ->
        val sensitivity = NotificationPrivacyFilter.classifyPackage(descriptor.packageName)
        val locked = sensitivity != NotificationPrivacyFilter.Sensitivity.CLEAR
        val reason = when (sensitivity) {
            NotificationPrivacyFilter.Sensitivity.FINANCIAL -> "Blocked by Privacy Shield (Banking)"
            NotificationPrivacyFilter.Sensitivity.CREDENTIAL -> "Blocked by Privacy Shield (Credentials)"
            else -> null
        }
        AppNotificationPolicy(
            packageName = descriptor.packageName,
            appName = descriptor.appName,
            categoryLabel = descriptor.categoryLabel,
            summarizeEnabled = !locked,
            lockedByPrivacyShield = locked,
            privacyReason = reason,
        )
    }
}
