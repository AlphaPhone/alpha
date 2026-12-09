package ai.alphacompute.os.settings.bridge

import ai.alphacompute.ipc.AlphaIpcContract
import ai.alphacompute.ipc.PfdStreams
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AlphaSettingsPlatformBridgeTest {
    @Test
    fun encodeOptionalCloudBodyReturnsNullForMissingOrEmptyGetBody() {
        assertNull(AndroidSettingsPlatformBridge.encodeOptionalCloudBody(null))
        assertNull(AndroidSettingsPlatformBridge.encodeOptionalCloudBody(""))

        PfdStreams.pack(
            AndroidSettingsPlatformBridge.encodeOptionalCloudBody(null),
            AlphaIpcContract.MAX_PFD_BODY_BYTES,
        ).use { payload ->
            assertNull(payload.inlineBody())
            assertNull(payload.bodyFd())
        }

        val json = """{"planKey":"plus_monthly"}"""
        val encoded = AndroidSettingsPlatformBridge.encodeOptionalCloudBody(json)
        assertArrayEquals(json.toByteArray(StandardCharsets.UTF_8), encoded)
    }
}
