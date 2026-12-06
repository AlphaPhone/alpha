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

        fun defaultFallbackApps(): List<InstalledAppDescriptor> = listOf(
            InstalledAppDescriptor("ai.alphacompute.native.messages", "Messages", "Conversations"),
            InstalledAppDescriptor("org.thoughtcrime.securesms", "Signal", "Messaging"),
            InstalledAppDescriptor("com.slack.android", "Slack", "Work threads"),
            InstalledAppDescriptor("com.google.android.gm", "Gmail", "Email"),
            InstalledAppDescriptor("com.chase.sig.android", "Chase Mobile", "Banking"),
            InstalledAppDescriptor("com.google.android.apps.authenticator2", "Authenticator", "2FA & OTP"),
            InstalledAppDescriptor("com.x8bit.bitwarden", "Bitwarden", "Passwords"),
        )
    }

    private var optedOutPackages: MutableSet<String> = prefs
        .getStringSet(SettingsPreferenceStore.KEY_OPTED_OUT_PACKAGES)
        .toMutableSet()

    private var state: NotificationSummaryState

    init {
        val meetsGuardrail = meetsLocalModelRamGuardrail(deviceRamGb)
        val defaultMode = if (meetsGuardrail) NotificationSummaryMode.HYBRID else NotificationSummaryMode.CLOUD_ONLY
        val savedShade = prefs.getBoolean(SettingsPreferenceStore.KEY_SHADE_SUMMARIES, true)
        val savedBundles = prefs.getBoolean(SettingsPreferenceStore.KEY_SMART_BUNDLES, true)
        val savedModeRaw = prefs.getString(SettingsPreferenceStore.KEY_SUMMARY_MODE, defaultMode.id)
        val savedMode = NotificationSummaryMode.fromId(savedModeRaw)
        val apps = initialApps?.takeIf { it.isNotEmpty() } ?: defaultFallbackApps()

        state = NotificationSummaryState(
            shadeSummariesEnabled = savedShade,
            smartBundlesEnabled = savedBundles,
            mode = savedMode,
            deviceRamGb = deviceRamGb,
            meetsLocalModelRamGuardrail = meetsGuardrail,
            installedUserAppsCount = apps.size,
            livePackagesDiscovered = initialApps != null && initialApps.isNotEmpty(),
            appPolicies = buildPolicies(apps, optedOutPackages),
        )
    }

    fun currentState(): NotificationSummaryState = state

    /** Update detected device RAM live from `ActivityManager.MemoryInfo`. */
    fun updateDeviceRamGb(ramGb: Double): NotificationSummaryState {
        state = state.copy(
            deviceRamGb = ramGb,
            meetsLocalModelRamGuardrail = meetsLocalModelRamGuardrail(ramGb),
        )
        return state
    }

    /**
     * Replace the per-app toggle list with real installed apps discovered via Android
     * `PackageManager`, preserving durable user opt-outs and enforcing fail-closed Privacy Shield
     * classification via [NotificationPrivacyFilter.classifyPackage].
     */
    fun updateInstalledApps(discoveredApps: List<InstalledAppDescriptor>): NotificationSummaryState {
        if (discoveredApps.isEmpty()) return state
        val deduplicated = discoveredApps
            .distinctBy { it.packageName }
            .sortedWith(
                compareBy<InstalledAppDescriptor>(
                    { NotificationPrivacyFilter.isSensitivePackage(it.packageName) },
                    { it.appName.lowercase() },
                ),
            )
        state = state.copy(
            installedUserAppsCount = deduplicated.size,
            livePackagesDiscovered = true,
            appPolicies = buildPolicies(deduplicated, optedOutPackages),
        )
        return state
    }

    fun setShadeSummariesEnabled(enabled: Boolean): NotificationSummaryState {
        prefs.putBoolean(SettingsPreferenceStore.KEY_SHADE_SUMMARIES, enabled)
        state = state.copy(shadeSummariesEnabled = enabled)
        return state
    }

    fun setSmartBundlesEnabled(enabled: Boolean): NotificationSummaryState {
        prefs.putBoolean(SettingsPreferenceStore.KEY_SMART_BUNDLES, enabled)
        state = state.copy(smartBundlesEnabled = enabled)
        return state
    }

    fun setSummaryMode(mode: NotificationSummaryMode): NotificationSummaryState {
        prefs.putString(SettingsPreferenceStore.KEY_SUMMARY_MODE, mode.id)
        state = state.copy(mode = mode)
        return state
    }

    /**
     * Toggle summarization for [packageName] and persist durably. Packages classified as sensitive
     * by [NotificationPrivacyFilter.classifyPackage] stay fail-closed (`summarizeEnabled = false`).
     */
    fun setAppSummarizeEnabled(packageName: String, enabled: Boolean): NotificationSummaryState {
        if (!NotificationPrivacyFilter.isSensitivePackage(packageName)) {
            if (enabled) {
                optedOutPackages.remove(packageName)
            } else {
                optedOutPackages.add(packageName)
            }
            prefs.putStringSet(SettingsPreferenceStore.KEY_OPTED_OUT_PACKAGES, optedOutPackages)
        }
        val updated = state.appPolicies.map { app ->
            if (app.packageName != packageName) {
                app
            } else if (app.lockedByPrivacyShield || NotificationPrivacyFilter.isSensitivePackage(app.packageName)) {
                app.copy(summarizeEnabled = false, lockedByPrivacyShield = true)
            } else {
                app.copy(summarizeEnabled = enabled)
            }
        }
        state = state.copy(appPolicies = updated)
        return state
    }

    /** Evaluate a live notification through Phase 1's fail-closed [NotificationPrivacyFilter]. */
    fun evaluateNotification(
        packageName: String,
        title: String,
        text: String,
        visibility: Int = NotificationPrivacyFilter.VISIBILITY_PUBLIC,
        deviceLocked: Boolean = false,
        userUnlocked: Boolean = true,
    ): NotificationPrivacyFilter.FilterDecision {
        val allOptedOut = optedOutPackages + state.appPolicies
            .filter { !it.summarizeEnabled }
            .map { it.packageName }
        val input = NotificationPrivacyFilter.NotificationInput(
            packageName,
            title,
            text,
            "",
            "",
            visibility,
            deviceLocked,
            userUnlocked,
        )
        return NotificationPrivacyFilter.evaluate(input, allOptedOut)
    }

    private fun buildPolicies(
        apps: List<InstalledAppDescriptor>,
        optedOut: Set<String>,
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
            summarizeEnabled = !locked && descriptor.packageName !in optedOut,
            lockedByPrivacyShield = locked,
            privacyReason = reason,
        )
    }
}
