// spec/app/assistant/chats.md, "Story: Reuse words from a message"
package ai.alphacompute.ipc;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import java.util.function.Consumer;

/** A user-initiated write. Clipboard reads can be refused when the window loses focus. */
public final class AlphaClipboard {
    private AlphaClipboard() {}

    public static boolean copy(Context context, String text) {
        return write(text, AlphaIpcContract.isInteractiveAndUnlocked(context), value -> {
            ClipboardManager manager = context.getSystemService(ClipboardManager.class);
            if (manager == null) throw new IllegalStateException("Clipboard unavailable");
            manager.setPrimaryClip(ClipData.newPlainText("Ask Alpha", value));
        });
    }

    static boolean write(String text, boolean unlocked, Consumer<String> writer) {
        if (!unlocked || text == null || text.isBlank()) return false;
        try {
            writer.accept(text);
            return true;
        } catch (RuntimeException rejected) {
            return false;
        }
    }
}
