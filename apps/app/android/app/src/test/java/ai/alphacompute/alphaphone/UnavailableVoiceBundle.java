package ai.alphacompute.alphaphone;

import ai.eliza.voice.VoiceAssets;
import android.content.Context;
import java.io.FileNotFoundException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/** A phone without the optional speech bundle, used when launch is incidental to the test. */
@Implements(value = VoiceAssets.class, isInAndroidSdk = false)
public final class UnavailableVoiceBundle {
    static final AtomicBoolean requested = new AtomicBoolean();

    @Implementation
    protected static VoiceAssets.Bundle install(Context context) throws FileNotFoundException {
        requested.set(true);
        throw new FileNotFoundException(VoiceAssets.ASSET_ROOT);
    }
}
