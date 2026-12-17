package ai.alphacompute.suiteapp;

import android.content.Context;
import android.net.Uri;

/** Process-local hook linking {@code SuiteFilesPlugin} to {@code SuiteSelectedDocumentsPlugin} when present in a flavor. */
final class SuiteSelectionBridge {
    interface Authorizer {
        String authorize(Context context, Uri uri, int flags);
    }

    private static volatile Authorizer authorizer;

    private SuiteSelectionBridge() {}

    static void register(Authorizer next) {
        authorizer = next;
    }

    static boolean available() {
        return authorizer != null;
    }

    static String authorize(Context context, Uri uri, int flags) {
        Authorizer current = authorizer;
        if (current == null) {
            throw new IllegalStateException("Selected document registry is unavailable");
        }
        return current.authorize(context, uri, flags);
    }
}
