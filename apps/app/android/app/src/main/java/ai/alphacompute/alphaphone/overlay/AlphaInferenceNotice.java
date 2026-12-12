// spec/app/assistant/context.md, "Story: Know when my words leave the phone"
package ai.alphacompute.alphaphone.overlay;

import android.os.Handler;
import android.view.View;
import android.widget.TextView;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/** Shows the current provider beside the composer, including before the first turn. */
final class AlphaInferenceNotice implements AutoCloseable {
    private final TextView label;
    private final Handler main;
    private final Supplier<CompletableFuture<String>> read;
    private final Function<Runnable, AutoCloseable> observe;
    private AutoCloseable listener;
    private long revision;

    AlphaInferenceNotice(TextView label, Handler main, Supplier<CompletableFuture<String>> read,
                         Function<Runnable, AutoCloseable> observe) {
        this.label = label;
        this.main = main;
        this.read = read;
        this.observe = observe;
        display(null);
    }

    void open() {
        if (listener == null) listener = observe.apply(() -> main.post(this::refresh));
        refresh();
    }

    void setColor(int color) {
        label.setTextColor(color);
    }

    private void refresh() {
        if (listener == null) return;
        long request = ++revision;
        if (label.getVisibility() == View.VISIBLE) display(null);
        read.get().whenComplete((text, error) -> main.post(() -> {
            if (request == revision && listener != null) display(error == null ? text : null);
        }));
    }

    private void display(String text) {
        boolean visible = text != null && !text.isBlank();
        label.setText(visible ? text : "");
        label.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    @Override public void close() {
        revision++;
        display(null);
        var previous = listener;
        listener = null;
        if (previous != null) {
            try { previous.close(); }
            catch (Exception unavailable) { android.util.Log.w("AlphaInferenceNotice", "Provider observer unavailable"); }
        }
    }
}
