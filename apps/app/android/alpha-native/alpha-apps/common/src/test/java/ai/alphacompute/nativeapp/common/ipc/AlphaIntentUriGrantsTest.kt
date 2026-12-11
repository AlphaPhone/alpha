package ai.alphacompute.nativeapp.common.ipc

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphaIntentUriGrantsTest {

    @Test
    fun grantFlagsMatchReadAndReadWriteModes() {
        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
            AlphaIntentUriGrants.grantFlagsFor(UriGrantMode.READ),
        )
        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            AlphaIntentUriGrants.grantFlagsFor(UriGrantMode.READ_WRITE),
        )
    }

    @Test
    fun planForEmptyOrBlankUrisStaysInactive() {
        val emptyPlan = AlphaIntentUriGrants.planFor(emptyList(), UriGrantMode.READ)
        assertFalse(emptyPlan.isActive)
        assertEquals(0, emptyPlan.flags)
        assertTrue(emptyPlan.clipUris.isEmpty())

        val blankPlan = AlphaIntentUriGrants.planFor(listOf("", "   "), UriGrantMode.READ_WRITE)
        assertFalse(blankPlan.isActive)
        assertEquals(0, blankPlan.flags)
        assertTrue(blankPlan.clipUris.isEmpty())
    }

    @Test
    fun planForDeduplicatesUrisAndPreservesExplicitClipOrder() {
        val uris = listOf(
            " content://media/external/images/media/10 ",
            "content://media/external/images/media/20",
            "content://media/external/images/media/10",
            "",
        )
        val readPlan = AlphaIntentUriGrants.planFor(uris, UriGrantMode.READ)
        assertTrue(readPlan.isActive)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, readPlan.flags)
        assertEquals(
            listOf(
                "content://media/external/images/media/10",
                "content://media/external/images/media/20",
            ),
            readPlan.clipUris,
        )

        val capturePlan = AlphaIntentUriGrants.planFor(
            listOf("content://ai.alphacompute.native.assistant.fileprovider/captures/photo.jpg"),
            UriGrantMode.READ_WRITE,
        )
        assertTrue(capturePlan.isActive)
        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            capturePlan.flags,
        )
        assertEquals(1, capturePlan.clipUris.size)
    }
}
