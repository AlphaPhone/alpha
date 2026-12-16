package ai.alphacompute.nativeapp.assistant

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri

internal object AssistantOnboardingGate {
    const val ACTION_WELCOME_SETUP = "ai.alphacompute.os.settings.ACTION_WELCOME_SETUP"
    const val EXTRA_AUTO_LAUNCH = "ai.alphacompute.os.settings.EXTRA_AUTO_LAUNCH"
    const val SETTINGS_PACKAGE = "ai.alphacompute.os.settings"
    const val OOBE_STATUS_URI = "content://ai.alphacompute.os.settings.oobe/status"
    const val COLUMN_OOBE_COMPLETED = "oobe_completed"
    const val COLUMN_CONFIGURED = "configured"
    private const val ACTION_ASSISTANT_OPEN = "ai.alphacompute.native.assistant.OPEN"

    fun shouldCheckWelcomeForIntent(
        action: String?,
        hasDirectPayload: Boolean,
        hasExistingThreads: Boolean,
    ): Boolean {
        if (hasDirectPayload || hasExistingThreads) return false
        return action.isNullOrBlank() ||
            action == Intent.ACTION_MAIN ||
            action == ACTION_ASSISTANT_OPEN
    }

    fun needsWelcomeFromStatus(oobeCompleted: Int, configured: Int): Boolean =
        oobeCompleted == 0 && configured == 0

    fun buildWelcomeIntent(): Intent =
        Intent(ACTION_WELCOME_SETUP)
            .setPackage(SETTINGS_PACKAGE)
            .putExtra(EXTRA_AUTO_LAUNCH, true)

    fun launchWelcomeIfUnconfigured(
        context: Context,
        intent: Intent?,
        hasExistingThreads: Boolean,
    ): Boolean {
        val hasDirectPayload = intent != null && (
            !intent.getStringExtra(AssistantActivity.EXTRA_PROMPT).isNullOrBlank() ||
                !intent.getStringExtra(AssistantActivity.EXTRA_OVERLAY_INITIAL_QUERY).isNullOrBlank() ||
                !intent.getStringExtra(Intent.EXTRA_TEXT).isNullOrBlank() ||
                intent.getBooleanExtra(AssistantActivity.EXTRA_START_VOICE, false) ||
                intent.getBooleanExtra(AssistantActivity.EXTRA_OVERLAY_START_VOICE, false) ||
                intent.clipData != null ||
                intent.data != null
            )
        if (!shouldCheckWelcomeForIntent(intent?.action, hasDirectPayload, hasExistingThreads)) {
            return false
        }
        val needsWelcome = runCatching {
            val uri = OOBE_STATUS_URI.toUri()
            context.contentResolver.query(
                uri,
                arrayOf(COLUMN_OOBE_COMPLETED, COLUMN_CONFIGURED),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use false
                val completedIdx = cursor.getColumnIndex(COLUMN_OOBE_COMPLETED)
                val configuredIdx = cursor.getColumnIndex(COLUMN_CONFIGURED)
                if (completedIdx < 0 || configuredIdx < 0) return@use false
                needsWelcomeFromStatus(
                    oobeCompleted = cursor.getInt(completedIdx),
                    configured = cursor.getInt(configuredIdx),
                )
            } ?: false
        }.getOrDefault(false)
        if (!needsWelcome) return false
        return runCatching {
            context.startActivity(buildWelcomeIntent())
            true
        }.getOrDefault(false)
    }
}
