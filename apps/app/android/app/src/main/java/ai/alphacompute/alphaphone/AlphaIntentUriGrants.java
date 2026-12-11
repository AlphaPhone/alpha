package ai.alphacompute.alphaphone;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import androidx.activity.result.contract.ActivityResultContracts;
import java.util.Collections;
import java.util.List;

/**
 * Attaches explicit {@link ClipData} and URI grant flags to cross-process intents so content URIs
 * stay readable or writable under Android 17 implicit URI grant restrictions.
 */
public final class AlphaIntentUriGrants {
    public static final int FLAGS_READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
    public static final int FLAGS_READ_WRITE =
        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;

    private AlphaIntentUriGrants() {}

    public static Intent attachReadUri(Intent intent, Uri uri, CharSequence label) {
        if (intent == null || uri == null) return intent;
        return attachUris(intent, Collections.singletonList(uri), FLAGS_READ, label);
    }

    public static Intent attachReadUris(Intent intent, List<Uri> uris, CharSequence label) {
        if (intent == null || uris == null || uris.isEmpty()) return intent;
        return attachUris(intent, uris, FLAGS_READ, label);
    }

    public static Intent attachReadWriteUri(Intent intent, Uri uri, CharSequence label) {
        if (intent == null || uri == null) return intent;
        return attachUris(intent, Collections.singletonList(uri), FLAGS_READ_WRITE, label);
    }

    private static Intent attachUris(Intent intent, List<Uri> uris, int flags, CharSequence label) {
        ClipData clip = intent.getClipData();
        CharSequence safeLabel = label == null ? "" : label;
        boolean addedAny = false;
        for (Uri uri : uris) {
            if (uri == null) continue;
            if (clip == null) {
                clip = ClipData.newRawUri(safeLabel, uri);
            } else {
                clip.addItem(new ClipData.Item(uri));
            }
            addedAny = true;
        }
        if (addedAny) {
            intent.addFlags(flags);
            intent.setClipData(clip);
        }
        return intent;
    }

    /**
     * TakePicture contract that attaches explicit ClipData and read/write URI grants to
     * {@code MediaStore.EXTRA_OUTPUT} so camera apps retain write access on Android 17.
     */
    public static final class ExplicitGrantTakePicture extends ActivityResultContracts.TakePicture {
        @Override
        public Intent createIntent(Context context, Uri input) {
            Intent intent = super.createIntent(context, input);
            return attachReadWriteUri(intent, input, "");
        }
    }
}
