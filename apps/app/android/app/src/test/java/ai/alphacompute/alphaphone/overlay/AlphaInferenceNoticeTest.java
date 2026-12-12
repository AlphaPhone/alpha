// spec/app/assistant/context.md, "Story: Know when my words leave the phone"
package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import java.util.ArrayDeque;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.LooperMode;

@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class AlphaInferenceNoticeTest {
    @Test public void currentProviderWinsAcrossBindingChangesAndSheetVisits() {
        var label = new TextView(RuntimeEnvironment.getApplication());
        var reads = new ArrayDeque<CompletableFuture<String>>();
        var listener = new AtomicReference<Runnable>();
        var main = Looper.getMainLooper();
        var notice = new AlphaInferenceNotice(label, new Handler(main), () -> {
            var request = new CompletableFuture<String>();
            reads.add(request);
            return request;
        }, callback -> {
            listener.set(callback);
            return () -> listener.set(null);
        });
        notice.open();
        assertEquals(View.GONE, label.getVisibility());
        var stale = reads.remove();
        listener.get().run();
        shadowOf(main).idle();
        String cloud = "Prompts and the context you share go to Alpha Cloud.";
        reads.remove().complete(cloud);
        stale.complete("Former provider");
        shadowOf(main).idle();
        assertEquals(View.VISIBLE, label.getVisibility());
        assertEquals(cloud, label.getText().toString());
        listener.get().run();
        shadowOf(main).idle();
        assertEquals(View.GONE, label.getVisibility());
        assertEquals("", label.getText().toString());
        reads.remove().complete(null);
        shadowOf(main).idle();
        assertEquals(View.GONE, label.getVisibility());
        assertEquals("", label.getText().toString());
        listener.get().run();
        shadowOf(main).idle();
        var oldVisit = reads.remove();
        notice.close();
        assertNull(listener.get());
        notice.open();
        reads.remove().completeExceptionally(new IllegalStateException());
        oldVisit.complete(cloud);
        shadowOf(main).idle();
        assertEquals(View.GONE, label.getVisibility());
        notice.close();
    }
}
