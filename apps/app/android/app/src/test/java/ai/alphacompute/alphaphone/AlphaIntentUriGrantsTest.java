package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.MediaStore;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class AlphaIntentUriGrantsTest {

    @Test
    public void attachReadUriSetsExplicitClipDataAndReadFlag() {
        Uri uri = Uri.parse("content://media/external/images/media/42");
        Intent intent = new Intent(Intent.ACTION_SEND)
            .setType("image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, uri);

        AlphaIntentUriGrants.attachReadUri(intent, uri, "Photo");

        assertTrue((intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        assertEquals(0, intent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        ClipData clip = intent.getClipData();
        assertNotNull(clip);
        assertEquals(1, clip.getItemCount());
        assertEquals(uri, clip.getItemAt(0).getUri());
    }

    @Test
    public void attachReadUrisPopulatesAllClipItemsAndSkipsNulls() {
        Uri first = Uri.parse("content://media/external/images/media/1");
        Uri second = Uri.parse("content://media/external/video/media/2");
        Intent intent = new Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*");

        AlphaIntentUriGrants.attachReadUris(intent, Arrays.asList(first, null, second), "Selection");

        assertTrue((intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        ClipData clip = intent.getClipData();
        assertNotNull(clip);
        assertEquals(2, clip.getItemCount());
        assertEquals(first, clip.getItemAt(0).getUri());
        assertEquals(second, clip.getItemAt(1).getUri());
    }

    @Test
    public void explicitGrantTakePictureAttachesOutputReadWriteFlagsAndClipData() {
        Context context = RuntimeEnvironment.getApplication();
        Uri output = Uri.parse("content://ai.alphacompute.alphaphone.browser.fileprovider/captures/test.jpg");
        AlphaIntentUriGrants.ExplicitGrantTakePicture contract = new AlphaIntentUriGrants.ExplicitGrantTakePicture();

        Intent intent = contract.createIntent(context, output);

        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, intent.getAction());
        assertEquals(output, intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT));
        assertTrue((intent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        assertTrue((intent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0);
        ClipData clip = intent.getClipData();
        assertNotNull(clip);
        assertEquals(1, clip.getItemCount());
        assertEquals(output, clip.getItemAt(0).getUri());
    }

    @Test
    public void emptyOrNullInputsLeaveIntentUnmodified() {
        Intent intent = new Intent(Intent.ACTION_VIEW);

        AlphaIntentUriGrants.attachReadUri(intent, null, "Empty");
        AlphaIntentUriGrants.attachReadUris(intent, Collections.emptyList(), "Empty");
        AlphaIntentUriGrants.attachReadWriteUri(intent, null, "Empty");

        assertEquals(0, intent.getFlags());
        assertNull(intent.getClipData());
    }
}
