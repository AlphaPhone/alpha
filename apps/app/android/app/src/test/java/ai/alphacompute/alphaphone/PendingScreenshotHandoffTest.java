package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.Intent;
import android.net.Uri;
import com.getcapacitor.JSObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class PendingScreenshotHandoffTest {
    @Before
    @After
    public void resetHandoffState() {
        PendingScreenshotHandoff.clearForTest();
    }

    @Test
    public void supportedActionsAcceptAddScreenshotAndSendAndRejectHistoryOrForeign() {
        Intent addAction = new Intent(PendingScreenshotHandoff.ACTION_ADD_SCREENSHOT_TO_CHAT);
        Intent sendAction = new Intent(Intent.ACTION_SEND);
        Intent historyAction = new Intent(PendingScreenshotHandoff.ACTION_ADD_SCREENSHOT_TO_CHAT)
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY);
        Intent viewAction = new Intent(Intent.ACTION_VIEW);

        assertTrue(PendingScreenshotHandoff.isSupportedAction(addAction));
        assertTrue(PendingScreenshotHandoff.isSupportedAction(sendAction));
        assertFalse(PendingScreenshotHandoff.isSupportedAction(historyAction));
        assertFalse(PendingScreenshotHandoff.isSupportedAction(viewAction));
        assertFalse(PendingScreenshotHandoff.isSupportedAction(null));
    }

    @Test
    public void blockedSourcePackagesPreventChatSelfCapture() {
        assertTrue(PendingScreenshotHandoff.isBlockedSourcePackage("ai.alphacompute.os.overlay"));
        assertTrue(PendingScreenshotHandoff.isBlockedSourcePackage("ai.alphacompute.native.assistant"));
        assertFalse(PendingScreenshotHandoff.isBlockedSourcePackage("ai.alphacompute.alphaphone"));
        assertFalse(PendingScreenshotHandoff.isBlockedSourcePackage("com.android.chrome"));
        assertFalse(PendingScreenshotHandoff.isBlockedSourcePackage(""));
        assertFalse(PendingScreenshotHandoff.isBlockedSourcePackage(null));
    }

    @Test
    public void extractContentUriPrefersExtraStreamThenClipDataThenDataAndRejectsFileUris() {
        Uri streamUri = Uri.parse("content://media/external/images/media/42");
        Uri clipUri = Uri.parse("content://media/external/images/media/43");
        Uri dataUri = Uri.parse("content://media/external/images/media/44");
        Uri fileUri = Uri.parse("file:///data/data/ai.alphacompute.alphaphone/secret.png");

        Intent fromStream = new Intent(PendingScreenshotHandoff.ACTION_ADD_SCREENSHOT_TO_CHAT)
            .putExtra(Intent.EXTRA_STREAM, streamUri);
        assertEquals(streamUri, PendingScreenshotHandoff.extractContentUri(fromStream));

        Intent fromClip = new Intent(PendingScreenshotHandoff.ACTION_ADD_SCREENSHOT_TO_CHAT);
        fromClip.setClipData(new ClipData(
            new ClipDescription("screenshot", new String[] { "image/png" }),
            new ClipData.Item(clipUri)
        ));
        assertEquals(clipUri, PendingScreenshotHandoff.extractContentUri(fromClip));

        Intent fromData = new Intent(PendingScreenshotHandoff.ACTION_ADD_SCREENSHOT_TO_CHAT, dataUri);
        assertEquals(dataUri, PendingScreenshotHandoff.extractContentUri(fromData));

        Intent fromFile = new Intent(PendingScreenshotHandoff.ACTION_ADD_SCREENSHOT_TO_CHAT)
            .putExtra(Intent.EXTRA_STREAM, fileUri);
        assertNull(PendingScreenshotHandoff.extractContentUri(fromFile));
        assertNull(PendingScreenshotHandoff.extractContentUri(null));
    }

    @Test
    public void resolveAllowedMimeTypeValidatesImageTypesAndNormalizesJpg() {
        assertEquals("image/png", PendingScreenshotHandoff.resolveAllowedMimeType("image/png", "image/*"));
        assertEquals("image/jpeg", PendingScreenshotHandoff.resolveAllowedMimeType("IMAGE/JPG; charset=binary", null));
        assertEquals("image/webp", PendingScreenshotHandoff.resolveAllowedMimeType(null, "image/webp"));
        assertEquals("image/heic", PendingScreenshotHandoff.resolveAllowedMimeType("image/heic", null));
        assertNull(PendingScreenshotHandoff.resolveAllowedMimeType("image/*", "image/*"));
        assertNull(PendingScreenshotHandoff.resolveAllowedMimeType("image/svg+xml", null));
        assertNull(PendingScreenshotHandoff.resolveAllowedMimeType("video/mp4", "audio/mpeg"));
        assertNull(PendingScreenshotHandoff.resolveAllowedMimeType(null, null));
    }

    @Test
    public void sanitizeDisplayNameHandlesQueriedSubjectDefaultAndLengthBounds() {
        assertEquals(
            "Screenshot_2026.png",
            PendingScreenshotHandoff.sanitizeDisplayName("Screenshot_2026.png", "Ignored", "image/png")
        );
        assertEquals(
            "Screenshot (Dec 6).png",
            PendingScreenshotHandoff.sanitizeDisplayName(null, "Screenshot (Dec 6)", "image/png")
        );
        assertEquals(
            "Screenshot.jpg",
            PendingScreenshotHandoff.sanitizeDisplayName("", "", "image/jpeg")
        );
        assertEquals(
            "foo-bar-shot.png",
            PendingScreenshotHandoff.sanitizeDisplayName("../foo/bar:shot\n", null, "image/png")
        );
        String overlong = "a".repeat(300) + ".png";
        String clamped = PendingScreenshotHandoff.sanitizeDisplayName(overlong, null, "image/png");
        assertTrue(clamped.length() <= PendingScreenshotHandoff.MAX_NAME_LENGTH);
        assertTrue(clamped.endsWith(".png"));
    }

    @Test
    public void readBoundedBytesEnforcesCapAndRejectsEmptyStreams() throws IOException {
        byte[] sample = new byte[] { 1, 2, 3, 4 };
        assertArrayEquals(
            sample,
            PendingScreenshotHandoff.readBoundedBytes(new ByteArrayInputStream(sample), 4)
        );
        assertNull(PendingScreenshotHandoff.readBoundedBytes(new ByteArrayInputStream(sample), 3));
        assertNull(PendingScreenshotHandoff.readBoundedBytes(new ByteArrayInputStream(new byte[0]), 16));
        assertNull(PendingScreenshotHandoff.readBoundedBytes(null, 16));
    }

    @Test
    public void offerNonceTakeAndJsonSerializeEnforceSingleConsumeAndTtl() {
        long t0 = 1_700_000_000_000L;
        PendingScreenshotHandoff.StagedScreenshot staged = new PendingScreenshotHandoff.StagedScreenshot(
            "screenshot-1",
            "Screenshot.png",
            "image/png",
            "iVBORw0KGgo=",
            "com.android.chrome",
            t0
        );
        String nonce = PendingScreenshotHandoff.offer(staged);
        assertNotNull(nonce);
        assertTrue(PendingScreenshotHandoff.hasPending(t0 + 1_000L));
        assertFalse(PendingScreenshotHandoff.verifyNonce("wrong-nonce"));
        assertTrue(PendingScreenshotHandoff.verifyNonce(nonce));
        assertFalse(PendingScreenshotHandoff.verifyNonce(nonce));

        PendingScreenshotHandoff.StagedScreenshot consumed = PendingScreenshotHandoff.take(t0 + 5_000L);
        assertNotNull(consumed);
        assertEquals("screenshot-1", consumed.id());
        JSObject json = consumed.toJson();
        assertEquals("screenshot-1", json.getString("id"));
        assertEquals("Screenshot.png", json.getString("name"));
        assertEquals("image/png", json.getString("mimeType"));
        assertEquals("iVBORw0KGgo=", json.getString("data"));
        assertEquals("com.android.chrome", json.getString("sourcePackage"));
        assertNull(PendingScreenshotHandoff.take(t0 + 5_001L));

        PendingScreenshotHandoff.offer(staged);
        assertFalse(PendingScreenshotHandoff.hasPending(t0 + PendingScreenshotHandoff.TTL_MS + 1L));
        assertNull(PendingScreenshotHandoff.take(t0 + PendingScreenshotHandoff.TTL_MS + 1L));
    }

    @Test
    public void clearIfNonceRemovesMatchingEntryAndPreservesNewerOffer() {
        long t0 = 1_700_000_000_000L;
        PendingScreenshotHandoff.StagedScreenshot first = new PendingScreenshotHandoff.StagedScreenshot(
            "screenshot-first",
            "First.png",
            "image/png",
            "AAAA",
            "com.android.chrome",
            t0
        );
        PendingScreenshotHandoff.StagedScreenshot second = new PendingScreenshotHandoff.StagedScreenshot(
            "screenshot-second",
            "Second.png",
            "image/png",
            "BBBB",
            "com.android.chrome",
            t0 + 100L
        );

        String firstNonce = PendingScreenshotHandoff.offer(first);
        assertFalse(PendingScreenshotHandoff.clearIfNonce(null));
        assertFalse(PendingScreenshotHandoff.clearIfNonce(""));
        assertFalse(PendingScreenshotHandoff.clearIfNonce("other-nonce"));
        assertTrue(PendingScreenshotHandoff.hasPending(t0 + 50L));
        assertTrue(PendingScreenshotHandoff.clearIfNonce(firstNonce));
        assertFalse(PendingScreenshotHandoff.hasPending(t0 + 50L));
        assertNull(PendingScreenshotHandoff.take(t0 + 50L));

        String staleNonce = PendingScreenshotHandoff.offer(first);
        String activeNonce = PendingScreenshotHandoff.offer(second);
        assertFalse(PendingScreenshotHandoff.clearIfNonce(staleNonce));
        assertTrue(PendingScreenshotHandoff.hasPending(t0 + 200L));
        assertTrue(PendingScreenshotHandoff.verifyNonce(activeNonce));
        PendingScreenshotHandoff.StagedScreenshot taken = PendingScreenshotHandoff.take(t0 + 200L);
        assertNotNull(taken);
        assertEquals("screenshot-second", taken.id());
    }
}
