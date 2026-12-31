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
import android.os.Looper;
import com.getcapacitor.JSObject;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class PendingScreenshotHandoffTest {
    @Before
    @After
    public void resetHandoffState() {
        PendingScreenshotHandoff.clear();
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

        assertNull(PendingScreenshotHandoff.sharedUri(fromStream));
        fromStream.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        fromStream.setClipData(ClipData.newRawUri("", clipUri));
        assertNull(PendingScreenshotHandoff.sharedUri(fromStream));
        fromStream.setClipData(ClipData.newRawUri("", streamUri));
        assertEquals(streamUri, PendingScreenshotHandoff.sharedUri(fromStream));
        fromStream.setData(clipUri);
        assertNull(PendingScreenshotHandoff.sharedUri(fromStream));
        fromStream.setDataAndType(streamUri, "image/png");
        assertTrue(PendingScreenshotHandoff.isSavedScreenshot(fromStream, PendingScreenshotHandoff.sharedUri(fromStream)));
        assertNull(PendingScreenshotHandoff.savedUri(fromStream));
        fromStream.putExtra(PendingScreenshotHandoff.EXTRA_SOURCE_PACKAGE, "ai.alphacompute.native.assistant");
        assertNull(PendingScreenshotHandoff.savedUri(fromStream));
        fromStream.putExtra(PendingScreenshotHandoff.EXTRA_SOURCE_PACKAGE, "ai.alphacompute.native.notes");
        assertEquals(streamUri, PendingScreenshotHandoff.savedUri(fromStream));
        fromStream.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        assertNull(PendingScreenshotHandoff.savedUri(fromStream));
        assertFalse(PendingScreenshotHandoff.isSavedScreenshot(fromStream, streamUri));
        fromData.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        assertEquals(dataUri, PendingScreenshotHandoff.sharedUri(fromData));
        fromData.setData(Uri.parse("content://10@media/external/images/media/44"));
        assertNull(PendingScreenshotHandoff.sharedUri(fromData));
        Intent share = new Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, streamUri);
        share.setClipData(ClipData.newRawUri("", streamUri));
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        assertEquals(streamUri, PendingScreenshotHandoff.sharedUri(share));
        assertFalse(PendingScreenshotHandoff.isSavedScreenshot(share, streamUri));
    }

    @Test
    public void resolveAllowedMimeTypeValidatesImageTypesAndNormalizesJpg() {
        assertEquals("image/png", PendingScreenshotHandoff.resolveAllowedMimeType("image/png", "image/*"));
        assertEquals("image/jpeg", PendingScreenshotHandoff.resolveAllowedMimeType("IMAGE/JPG; charset=binary", null));
        assertEquals("image/webp", PendingScreenshotHandoff.resolveAllowedMimeType(null, "image/webp"));
        assertEquals("image/heic", PendingScreenshotHandoff.resolveAllowedMimeType("image/heic", null));
        assertNull(PendingScreenshotHandoff.resolveAllowedMimeType("image/*", "image/*"));
        assertNull(PendingScreenshotHandoff.resolveAllowedMimeType("image/svg+xml", null));
        assertNull(PendingScreenshotHandoff.resolveAllowedMimeType("image/svg+xml", "image/png"));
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

    private static final PendingScreenshotHandoff.Visit VISIT = new PendingScreenshotHandoff.Visit("account", 4, 7);
    private static final PendingScreenshotHandoff.Window WINDOW = new PendingScreenshotHandoff.Window(new Object(), 1);

    private static Uri source(int index) {
        return Uri.parse("content://media/external/images/media/" + index);
    }

    private static PendingScreenshotHandoff.StagedScreenshot image(int index, byte[] data) {
        return new PendingScreenshotHandoff.StagedScreenshot(
            "screenshot-" + index, "Screenshot.png", "image/png", data, "com.android.chrome"
        );
    }

    private static String offer(int index) {
        var ticket = PendingScreenshotHandoff.reserve(source(index), VISIT);
        assertNotNull(ticket);
        return PendingScreenshotHandoff.offer(ticket, image(index, new byte[]{ (byte) index }));
    }

    private static void expire() {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(PendingScreenshotHandoff.TTL_MS + 1));
    }

    @Test
    public void offerNonceAndAcknowledgmentEnforceSingleDeliveryAndTtl() {
        var ticket = PendingScreenshotHandoff.reserve(source(1), VISIT);
        String nonce = PendingScreenshotHandoff.offer(ticket, image(1, new byte[]{ -119, 80, 78, 71, 13, 10, 26, 10 }));
        assertNotNull(nonce);
        assertFalse(PendingScreenshotHandoff.hasPending());
        assertNull(PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft"));
        assertFalse(PendingScreenshotHandoff.verifyNonce("wrong-nonce", WINDOW.host()));
        assertTrue(PendingScreenshotHandoff.verifyNonce(nonce, WINDOW.host()));
        assertFalse(PendingScreenshotHandoff.verifyNonce(nonce, WINDOW.host()));
        assertTrue(PendingScreenshotHandoff.hasPending());

        var pending = PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft");
        assertNotNull(pending);
        JSObject json = pending.toJson();
        assertEquals("screenshot-1", json.getString("id"));
        assertEquals("Screenshot.png", json.getString("name"));
        assertEquals("image/png", json.getString("mimeType"));
        assertEquals("iVBORw0KGgo=", json.getString("data"));
        assertEquals("com.android.chrome", json.getString("sourcePackage"));
        assertFalse(PendingScreenshotHandoff.acknowledge(pending.id(), VISIT, WINDOW, true));
        assertTrue(PendingScreenshotHandoff.claim(pending, VISIT, WINDOW));
        assertEquals(pending, PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft"));
        assertTrue(PendingScreenshotHandoff.acknowledge(pending.id(), VISIT, WINDOW, true));
        assertFalse(PendingScreenshotHandoff.acknowledge(pending.id(), VISIT, WINDOW, true));
        assertNull(PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft"));
        assertNull(PendingScreenshotHandoff.reserve(source(1), VISIT));

        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(2), WINDOW.host()));
        var refused = PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft");
        assertTrue(PendingScreenshotHandoff.claim(refused, VISIT, WINDOW));
        assertTrue(PendingScreenshotHandoff.acknowledge(refused.id(), VISIT, WINDOW, false));
        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(2), WINDOW.host()));
        String delayed = offer(3);
        expire();
        assertFalse(PendingScreenshotHandoff.verifyNonce(delayed, WINDOW.host()));
        assertFalse(PendingScreenshotHandoff.hasPending());
        assertNull(PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft"));
        assertNotNull(PendingScreenshotHandoff.reserve(source(1), VISIT));
    }

    @Test
    public void clearIfNonceRemovesMatchingEntryAndPreservesNewerOffer() {
        String firstNonce = offer(1);
        assertFalse(PendingScreenshotHandoff.clearIfNonce(null));
        assertFalse(PendingScreenshotHandoff.clearIfNonce(""));
        assertFalse(PendingScreenshotHandoff.clearIfNonce("other-nonce"));
        assertTrue(PendingScreenshotHandoff.clearIfNonce(firstNonce));
        assertFalse(PendingScreenshotHandoff.verifyNonce(firstNonce, WINDOW.host()));
        assertNull(PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft"));

        String staleNonce = offer(1);
        String activeNonce = offer(2);
        assertTrue(PendingScreenshotHandoff.clearIfNonce(staleNonce));
        assertFalse(PendingScreenshotHandoff.clearIfNonce(staleNonce));
        assertTrue(PendingScreenshotHandoff.verifyNonce(activeNonce, WINDOW.host()));
        assertFalse(PendingScreenshotHandoff.clearIfNonce(activeNonce));
        assertEquals("screenshot-2", PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft").id());
    }

    @Test
    public void burstPreservesVerifiedOrderAndOnlyTheFocusedReaderCanAcknowledgeItsHead() {
        String delayed = offer(1);
        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(2), WINDOW.host()));
        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(3), WINDOW.host()));
        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(4), WINDOW.host()));
        assertNull(PendingScreenshotHandoff.reserve(source(5), VISIT));
        assertNull(PendingScreenshotHandoff.peek(VISIT, new PendingScreenshotHandoff.Window(new Object(), 1), "draft"));
        var second = PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft");
        assertEquals("screenshot-2", second.id());
        assertTrue(PendingScreenshotHandoff.claim(second, VISIT, WINDOW));
        assertTrue(PendingScreenshotHandoff.verifyNonce(delayed, WINDOW.host()));
        assertFalse(PendingScreenshotHandoff.acknowledge("screenshot-3", VISIT, WINDOW, true));
        var refocused = new PendingScreenshotHandoff.Window(WINDOW.host(), 2);
        assertFalse(PendingScreenshotHandoff.acknowledge(second.id(), VISIT, refocused, true));
        for (int index : new int[]{ 2, 3, 4, 1 }) {
            var shot = PendingScreenshotHandoff.peek(VISIT, refocused, "draft");
            assertEquals("screenshot-" + index, shot.id());
            assertTrue(PendingScreenshotHandoff.claim(shot, VISIT, refocused));
            assertFalse(PendingScreenshotHandoff.acknowledge(second.id(), VISIT, WINDOW, true));
            assertTrue(PendingScreenshotHandoff.acknowledge(shot.id(), VISIT, refocused, true));
        }
        assertFalse(PendingScreenshotHandoff.hasPending());
    }

    @Test
    public void switchingConversationsRetiresTheWholeBurstEvenWhenAnAcknowledgmentWasLost() {
        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(1), WINDOW.host()));
        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(2), WINDOW.host()));
        assertNull(PendingScreenshotHandoff.peek(VISIT, WINDOW, ""));
        var old = PendingScreenshotHandoff.peek(VISIT, WINDOW, "previous");
        assertTrue(PendingScreenshotHandoff.claim(old, VISIT, WINDOW));
        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(3), WINDOW.host()));
        var current = PendingScreenshotHandoff.peek(VISIT, WINDOW, "next");
        assertEquals("screenshot-3", current.id());
        assertFalse(PendingScreenshotHandoff.claim(old, VISIT, WINDOW));
        assertFalse(PendingScreenshotHandoff.acknowledge(old.id(), VISIT, WINDOW, true));
        assertTrue(PendingScreenshotHandoff.claim(current, VISIT, WINDOW));
        assertTrue(PendingScreenshotHandoff.acknowledge(current.id(), VISIT, WINDOW, true));
        assertFalse(PendingScreenshotHandoff.hasPending());
    }

    @Test
    public void boundCoversReservationsAndCombinedBytesBeforeReadingAnotherImage() {
        var first = PendingScreenshotHandoff.reserve(source(1), VISIT);
        assertNull(PendingScreenshotHandoff.reserve(source(1), VISIT));
        var second = PendingScreenshotHandoff.reserve(source(2), VISIT);
        assertNotNull(PendingScreenshotHandoff.offer(first, image(1, new byte[PendingScreenshotHandoff.MAX_IMAGE_BYTES - 1])));
        assertEquals(1, PendingScreenshotHandoff.readLimit(second));
        assertNull(PendingScreenshotHandoff.offer(second, image(2, new byte[2])));
        assertNotNull(PendingScreenshotHandoff.offer(second, image(2, new byte[1])));
        assertNull(PendingScreenshotHandoff.reserve(source(3), VISIT));
    }

    @Test
    public void coldLaunchBindsOnceAndLateReadsCannotCrossRetirementOrWindowClosure() {
        var cold = new PendingScreenshotHandoff.Visit(VISIT.scope(), VISIT.generation(), 0);
        var waiting = PendingScreenshotHandoff.reserve(source(1), cold);
        String nonce = PendingScreenshotHandoff.offer(waiting, image(1, new byte[]{ 1 }));
        assertTrue(PendingScreenshotHandoff.verifyNonce(nonce, WINDOW.host()));
        assertNull(PendingScreenshotHandoff.peek(cold, WINDOW, "draft"));
        assertNotNull(PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft"));
        assertNull(PendingScreenshotHandoff.peek(new PendingScreenshotHandoff.Visit("account", 4, 8), WINDOW, "draft"));
        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(2), WINDOW.host()));
        assertNull(PendingScreenshotHandoff.peek(new PendingScreenshotHandoff.Visit("account", 5, 7), WINDOW, "draft"));
        var previous = PendingScreenshotHandoff.reserve(source(3), VISIT);
        PendingScreenshotHandoff.clear();
        assertTrue(PendingScreenshotHandoff.verifyNonce(offer(3), WINDOW.host()));
        assertNull(PendingScreenshotHandoff.offer(previous, image(3, new byte[]{ 3 })));
        PendingScreenshotHandoff.abandon(previous);
        assertNotNull(PendingScreenshotHandoff.peek(VISIT, WINDOW, "draft"));
        PendingScreenshotHandoff.release(WINDOW.host());
        assertFalse(PendingScreenshotHandoff.hasPending());
    }
}
