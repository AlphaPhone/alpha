package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.AvfTerminalState
import ai.alphacompute.nativeipc.LinuxCliSetupResult
import ai.alphacompute.os.settings.screens.resolveAvfStatusBadgeLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LinuxBridgeSettingsPolicyTest {
    @Test
    fun setupCopyFeedbackConfirmsOnlyTheCopyOutcome() {
        assertEquals("Copied Debian setup command. Paste in Linux Terminal.", SensitiveClipboard.setupCopyFeedback(true))
        assertEquals("Could not copy the Debian setup command.", SensitiveClipboard.setupCopyFeedback(false))
    }

    @Test
    fun sensitiveClipboardUsesAndroidSensitiveExtraKeyAcrossSdkLevels() {
        assertEquals("android.content.extra.IS_SENSITIVE", SensitiveClipboard.sensitiveExtraKey(29))
        assertEquals(
            "android.content.extra.IS_SENSITIVE",
            SensitiveClipboard.EXTRA_IS_SENSITIVE_COMPAT,
        )
        assertEquals(
            "android.content.extra.IS_SENSITIVE",
            SensitiveClipboard.sensitiveExtraKey(31),
        )
        assertEquals(
            "android.content.extra.IS_SENSITIVE",
            SensitiveClipboard.sensitiveExtraKey(33),
        )
        assertEquals(
            "android.content.extra.IS_SENSITIVE",
            SensitiveClipboard.sensitiveExtraKey(36),
        )
    }

    @Test
    fun setupResultToStringRedactsBearerTokenMaterial() {
        val secret = "super_secret_bearer_token_987654321"
        val result = LinuxCliSetupResult(
            ok = true,
            command = "printf 'ALPHA_BRIDGE_TOKEN=%s\\n' '$secret'",
        )
        assertFalse(result.toString().contains(secret))
    }

    @Test
    fun avfStatusBadgeLabelUsesConciseBadgeForDeveloperOptionsSetup() {
        assertEquals(
            "Setup needed",
            resolveAvfStatusBadgeLabel(
                AvfTerminalState(
                    availability = "needs_enable",
                    statusLabel = "Enable in Developer Options",
                ),
            ),
        )
        assertEquals(
            "Ready",
            resolveAvfStatusBadgeLabel(
                AvfTerminalState(
                    availability = "ready",
                    statusLabel = "Ready",
                ),
            ),
        )
        assertEquals(
            "Not installed",
            resolveAvfStatusBadgeLabel(
                AvfTerminalState(
                    availability = "not_installed",
                    statusLabel = "Not installed",
                ),
            ),
        )
        assertEquals(
            "Unsupported",
            resolveAvfStatusBadgeLabel(
                AvfTerminalState(
                    availability = "unsupported",
                    statusLabel = "Unsupported",
                ),
            ),
        )
        assertEquals(
            "Custom state",
            resolveAvfStatusBadgeLabel(
                AvfTerminalState(
                    availability = "custom",
                    statusLabel = "  Custom state  ",
                ),
            ),
        )
        assertEquals(
            "Unavailable",
            resolveAvfStatusBadgeLabel(
                AvfTerminalState(
                    availability = "custom",
                    statusLabel = "   ",
                ),
            ),
        )
    }
}
