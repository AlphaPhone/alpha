package ai.alphacompute.os.settings

import ai.alphacompute.nativeipc.LinuxCliSetupResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class LinuxBridgeSettingsPolicyTest {
    @Test
    fun sensitiveClipboardUsesAndroidSensitiveExtraKeyAcrossSdkLevels() {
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
}
