package ai.alphacompute.os.overlay.model

/**
 * Bundle categories matching Android 17 `Adjustment.TYPE_*` notification bundles
 * and Alpha's fail-closed security redaction bucket.
 */
enum class DigestBundle(val displayLabel: String) {
    SECURITY_REDACTED("Security"),
    CONVERSATIONS("Conversations"),
    SOCIAL("Social"),
    NEWS("News"),
    PROMOTIONS("Promotions"),
    UPDATES("Updates"),
}

/** Privacy state assigned by `NotificationPrivacyFilter` before any summary runs. */
enum class NotificationPrivacyState(val badgeLabel: String, val redacted: Boolean) {
    ON_DEVICE_SUMMARY("On-device", redacted = false),
    REDACTED_OTP_LOCAL_ONLY(AntiSlopPolicy.REDACTED_OTP_BADGE, redacted = true),
    REDACTED_CREDENTIAL_LOCAL_ONLY("Credential redacted", redacted = true),
    REDACTED_FINANCIAL_LOCAL_ONLY("Financial redacted", redacted = true),
    REDACTED_LOCKSCREEN_PRIVATE("Hidden while locked", redacted = true),
}

/** Single grouped notification entry rendered in the Native Notification Digest Sheet. */
data class NotificationDigestEntry(
    val id: String,
    val appName: String,
    val threadTitle: String,
    val bundle: DigestBundle,
    val messageCount: Int,
    val summaryText: String,
    val timestampLabel: String,
    val privacyState: NotificationPrivacyState,
    val sentToCloud: Boolean = false,
) {
    val isPrivacyRedacted: Boolean
        get() = privacyState.redacted

    companion object {
        const val REDACTED_CREDENTIAL_SUMMARY: String =
            "Credential alert hidden - stays local only."

        const val REDACTED_FINANCIAL_SUMMARY: String =
            "Financial alert hidden - stays local only."

        const val REDACTED_LOCKSCREEN_SUMMARY: String =
            "Private notification hidden while device is locked."

        /**
         * Constructs a fail-closed redacted 2FA/OTP digest entry, guaranteeing the OTP
         * payload is never stored, summarized, or sent to any cloud service.
         */
        fun redactedOtp(
            id: String,
            appName: String,
            senderTitle: String,
            timestampLabel: String,
        ): NotificationDigestEntry = NotificationDigestEntry(
            id = id,
            appName = appName,
            threadTitle = senderTitle,
            bundle = DigestBundle.SECURITY_REDACTED,
            messageCount = 1,
            summaryText = AntiSlopPolicy.REDACTED_OTP_SUMMARY,
            timestampLabel = timestampLabel,
            privacyState = NotificationPrivacyState.REDACTED_OTP_LOCAL_ONLY,
            sentToCloud = false,
        )

        /** Constructs a fail-closed redacted credential/authenticator digest entry. */
        fun redactedCredential(
            id: String,
            appName: String,
            senderTitle: String,
            timestampLabel: String,
        ): NotificationDigestEntry = NotificationDigestEntry(
            id = id,
            appName = appName,
            threadTitle = senderTitle,
            bundle = DigestBundle.SECURITY_REDACTED,
            messageCount = 1,
            summaryText = REDACTED_CREDENTIAL_SUMMARY,
            timestampLabel = timestampLabel,
            privacyState = NotificationPrivacyState.REDACTED_CREDENTIAL_LOCAL_ONLY,
            sentToCloud = false,
        )

        /** Constructs a fail-closed redacted financial/banking digest entry. */
        fun redactedFinancial(
            id: String,
            appName: String,
            senderTitle: String,
            timestampLabel: String,
        ): NotificationDigestEntry = NotificationDigestEntry(
            id = id,
            appName = appName,
            threadTitle = senderTitle,
            bundle = DigestBundle.SECURITY_REDACTED,
            messageCount = 1,
            summaryText = REDACTED_FINANCIAL_SUMMARY,
            timestampLabel = timestampLabel,
            privacyState = NotificationPrivacyState.REDACTED_FINANCIAL_LOCAL_ONLY,
            sentToCloud = false,
        )

        /** Constructs a fail-closed redacted lockscreen-private digest entry. */
        fun redactedLockscreenPrivate(
            id: String,
            appName: String,
            timestampLabel: String,
        ): NotificationDigestEntry = NotificationDigestEntry(
            id = id,
            appName = appName,
            threadTitle = appName.ifBlank { "Private notification" },
            bundle = DigestBundle.SECURITY_REDACTED,
            messageCount = 1,
            summaryText = REDACTED_LOCKSCREEN_SUMMARY,
            timestampLabel = timestampLabel,
            privacyState = NotificationPrivacyState.REDACTED_LOCKSCREEN_PRIVATE,
            sentToCloud = false,
        )
    }
}
