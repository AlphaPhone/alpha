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
}

/** Privacy state assigned by `NotificationPrivacyFilter` before any summary runs. */
enum class NotificationPrivacyState(val badgeLabel: String, val redacted: Boolean) {
    ON_DEVICE_SUMMARY("On-device", redacted = false),
    REDACTED_OTP_LOCAL_ONLY(AntiSlopPolicy.REDACTED_OTP_BADGE, redacted = true),
    REDACTED_CREDENTIAL_LOCAL_ONLY("Credential redacted", redacted = true),
    REDACTED_FINANCIAL_LOCAL_ONLY("Financial redacted", redacted = true),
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

        /** Default realistic sample digest showing grouped native Android summaries + fail-closed 2FA redaction. */
        fun defaultSampleDigest(): List<NotificationDigestEntry> = listOf(
            redactedOtp(
                id = "otp-1",
                appName = "Messages",
                senderTitle = "Bank Sign-In Verification",
                timestampLabel = "Just now",
            ),
            NotificationDigestEntry(
                id = "conv-1",
                appName = "Messages",
                threadTitle = "Android Platform Team",
                bundle = DigestBundle.CONVERSATIONS,
                messageCount = 4,
                summaryText = "Maya and Sam confirmed the Android 16 RRO build is green; design review moves to 3:00 PM.",
                timestampLabel = "4m",
                privacyState = NotificationPrivacyState.ON_DEVICE_SUMMARY,
                sentToCloud = false,
            ),
            NotificationDigestEntry(
                id = "social-1",
                appName = "Signal",
                threadTitle = "Weekend Hike",
                bundle = DigestBundle.SOCIAL,
                messageCount = 3,
                summaryText = "Trailhead meetup set for 8:15 AM Saturday; Alex is bringing extra water filters.",
                timestampLabel = "18m",
                privacyState = NotificationPrivacyState.ON_DEVICE_SUMMARY,
                sentToCloud = false,
            ),
            NotificationDigestEntry(
                id = "news-1",
                appName = "Feed Reader",
                threadTitle = "Morning Tech Brief",
                bundle = DigestBundle.NEWS,
                messageCount = 2,
                summaryText = "Android 17 AppFunctions schema updates and Pixel kernel 6.6 scheduler improvements.",
                timestampLabel = "42m",
                privacyState = NotificationPrivacyState.ON_DEVICE_SUMMARY,
                sentToCloud = false,
            ),
        )
    }
}
