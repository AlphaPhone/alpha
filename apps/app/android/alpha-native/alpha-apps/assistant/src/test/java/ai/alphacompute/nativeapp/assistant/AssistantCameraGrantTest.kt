package ai.alphacompute.nativeapp.assistant

import ai.alphacompute.nativeapp.common.ipc.AlphaIntentUriGrants
import android.content.ContextWrapper
import android.net.Uri
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantCameraGrantTest {
    @Test
    fun cameraGrantsEndOnSuccessCancellationAndLaunchFailure() {
        val revoked = mutableListOf<Pair<Uri, Int>>()
        val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun revokeUriPermission(uri: Uri, modeFlags: Int) {
                revoked += uri to modeFlags
            }
        }
        val camera = AlphaIntentUriGrants.CameraCapture(context, "assistant_captures")
        val launched = mutableListOf<Uri>()
        for (save in listOf(true, false)) {
            assertTrue(camera.launch { launched += it })
            val file = File(context.cacheDir, "assistant_captures/" + launched.last().lastPathSegment)
            file.writeBytes(byteArrayOf(1))
            val result = camera.finish(save)
            if (save) {
                assertNotNull(result)
                assertEquals(file, result!!.second)
                assertTrue(file.delete())
            } else {
                assertNull(result)
                assertFalse(file.exists())
            }
            assertNull(camera.finish(false))
        }
        assertFalse(camera.launch { launched += it; error("no camera") })
        assertEquals(launched.map { it to AlphaIntentUriGrants.FLAG_READ_WRITE }, revoked)
        assertTrue(camera.launch {})
        camera.finish(false)
    }
}
