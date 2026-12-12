package ai.alphacompute.alphaphone;

import ai.eliza.voice.VoiceAssets;
import android.content.Context;
import java.io.FileNotFoundException;
import java.util.concurrent.CompletableFuture;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/** A phone without the optional speech bundle, used when launch is incidental to the test. */
@Implements(value = VoiceAssets.class, isInAndroidSdk = false)
public final class UnavailableVoiceBundle {
    static volatile CompletableFuture<Thread> requested = new CompletableFuture<>();

    @Implementation
    protected static VoiceAssets.Bundle install(Context context) throws FileNotFoundException {
        requested.complete(Thread.currentThread());
        throw new FileNotFoundException(VoiceAssets.ASSET_ROOT);
    }
}
