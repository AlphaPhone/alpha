package ai.alphacompute.ipc;

import java.util.regex.Pattern;

/** Bounds of one privately owned Notes recording window sent to the local recognizer. */
public final class SavedNoteSpeech {
    public static final String PACKAGE = "ai.alphacompute.notes";
    public static final String NATIVE_PACKAGE = "ai.alphacompute.native.notes";
    public static final int MAX_WAV_BYTES = 44 + 26 * 32_000;
    public static final long TIMEOUT_MS = 120_000L;
    private static final Pattern REQUEST = Pattern.compile("notes-[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}");

    private SavedNoteSpeech() {}

    public static boolean admits(String caller, String request, int bytes) {
        return (PACKAGE.equals(caller) || NATIVE_PACKAGE.equals(caller)) && validRequest(request) && bytes > 44 && bytes <= MAX_WAV_BYTES && bytes % 2 == 0;
    }

    public static boolean validRequest(String request) {
        return request != null && request.length() == 42 && REQUEST.matcher(request).matches();
    }
}
