package ai.alphacompute.nativeipc

import ai.alphacompute.notifications.NotificationPrivacyFilter

/**
 * Notification summary policy engine backed directly by Phase 1's fail-closed
 * [NotificationPrivacyFilter] (OTP / 2FA / Banking / Credentials are never summarized or sent to cloud).
 */
class NotificationPolicyEngine(
    deviceRamGb: Double = 8.0,
) {
    companion object {
        /** Minimum RAM threshold in GB for running local Gemma 4 E2B summarization smoothly. */
        const val MIN_LOCAL_MODEL_RAM_GB = 8.0

        /** Android 16/17 NotificationAssistant adjustment key for shade summaries. */
        const val KEY_SUMMARIZATION = "key_summarization"

        /** Android 16/17 NotificationAssistant adjustment key for smart notification bundles. */
        const val KEY_TYPE = "key_type"
    }

    private var state: NotificationSummaryState

    init {
        val meetsGuardrail = deviceRamGb >= MIN_LOCAL_MODEL_RAM_GB
        state = NotificationSummaryState(
            shadeSummariesEnabled = true,
            smartBundlesEnabled = true,
            mode = if (meetsGuardrail) NotificationSummaryMode.HYBRID else NotificationSummaryMode.CLOUD_ONLY,
            deviceRamGb = deviceRamGb,
            meetsLocalModelRamGuardrail = meetsGuardrail,
            appPolicies = buildDefaultAppPolicies(),
        )
    }

    fun currentState(): NotificationSummaryState = state

    fun setShadeSummariesEnabled(enabled: Boolean): NotificationSummaryState {
        state = state.copy(shadeSummariesEnabled = enabled)
        return state
    }

    fun setSmartBundlesEnabled(enabled: Boolean): NotificationSummaryState {
        state = state.copy(smartBundlesEnabled = enabled)
        return state
    }

    fun setSummaryMode(mode: NotificationSummaryMode): NotificationSummaryState {
        state = state.copy(mode = mode)
        return state
    }

    /**
     * Toggle summarization for [packageName]. Packages classified as sensitive by
     * [NotificationPrivacyFilter.classifyPackage] stay fail-closed (`summarizeEnabled = false`).
     */
    fun setAppSummarizeEnabled(packageName: String, enabled: Boolean): NotificationSummaryState {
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
        val optedOut = state.appPolicies
            .filter { !it.summarizeEnabled }
            .map { it.packageName }
            .toSet()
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
        return NotificationPrivacyFilter.evaluate(input, optedOut)
    }

    private fun buildDefaultAppPolicies(): List<AppNotificationPolicy> {
        val seeds = listOf(
            Triple("ai.alphacompute.native.messages", "Messages", "Conversations"),
            Triple("org.thoughtcrime.securesms", "Signal", "Messaging"),
            Triple("com.slack.android", "Slack", "Work threads"),
            Triple("com.google.android.gm", "Gmail", "Email"),
            Triple("com.chase.sig.android", "Chase Mobile", "Banking"),
            Triple("com.google.android.apps.authenticator2", "Authenticator", "2FA & OTP"),
            Triple("com.x8bit.bitwarden", "Bitwarden", "Passwords"),
        )
        return seeds.map { (pkg, name, category) ->
            val sensitivity = NotificationPrivacyFilter.classifyPackage(pkg)
            val locked = sensitivity != NotificationPrivacyFilter.Sensitivity.CLEAR
            val reason = when (sensitivity) {
                NotificationPrivacyFilter.Sensitivity.FINANCIAL -> "Blocked by Privacy Shield (Banking)"
                NotificationPrivacyFilter.Sensitivity.CREDENTIAL -> "Blocked by Privacy Shield (Credentials)"
                else -> null
            }
            AppNotificationPolicy(
                packageName = pkg,
                appName = name,
                categoryLabel = category,
                summarizeEnabled = !locked,
                lockedByPrivacyShield = locked,
                privacyReason = reason,
            )
        }
    }
}
