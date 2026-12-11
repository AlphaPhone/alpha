// spec/app/voice/index.md, "Story: Go where the conversation takes me"
package ai.alphacompute.ipc;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Parcel;
import android.os.ResultReceiver;
import android.os.SystemClock;
import java.util.function.Consumer;

public final class AlphaVoiceContinuation {
    public static final String EXTRA = "handoff_final_result";
    private static final int REQUEST = 1, FINAL = 2, ABORT = 3, DECLINE = 4, DECODING = 5;
    private static final String CALLBACK = "callback", TEXT = "text";
    private static final long CONNECT_MS = 5_000, FINAL_MS = 20_000;
    private static final int MAX_TRANSCRIPT_UNITS = 8_192;

    private AlphaVoiceContinuation() {}

    @SuppressWarnings("deprecation")
    public static ResultReceiver source(Intent intent) {
        if (!intent.hasExtra(EXTRA)) return null;
        Object source = intent.getParcelableExtra(EXTRA);
        return source instanceof ResultReceiver receiver ? receiver : null;
    }

    public static void decline(ResultReceiver source) {
        if (source != null) source.send(DECLINE, null);
    }

    private static void cancel(ResultReceiver source) {
        if (source != null) source.send(ABORT, null);
    }

    public abstract static class Endpoint extends ResultReceiver implements AutoCloseable {
        private final Handler main;
        private final Runnable timeout = this::expired;
        private final long opened = SystemClock.elapsedRealtime();
        private boolean closed;
        private long limit = CONNECT_MS;

        Endpoint(Handler main) {
            super(main);
            this.main = main;
            main.postDelayed(timeout, limit);
        }

        public ResultReceiver transport() {
            Parcel parcel = Parcel.obtain();
            try {
                writeToParcel(parcel, 0);
                parcel.setDataPosition(0);
                return ResultReceiver.CREATOR.createFromParcel(parcel);
            } finally {
                parcel.recycle();
            }
        }

        void expired() { close(); }

        boolean current() {
            long age = SystemClock.elapsedRealtime() - opened;
            return !closed && age >= 0 && age < limit;
        }

        boolean awaitFinalResult() {
            if (limit == FINAL_MS || !current()) return false;
            limit = FINAL_MS;
            main.removeCallbacks(timeout);
            main.postDelayed(timeout, Math.max(0L, opened + limit - SystemClock.elapsedRealtime()));
            return true;
        }

        boolean retire() {
            if (closed) return false;
            closed = true;
            main.removeCallbacks(timeout);
            return true;
        }

        @Override public abstract void close();
    }

    public static final class Sender extends Endpoint {
        private Runnable release;
        private ResultReceiver recipient;
        private String finalText;
        private boolean audioEnded;

        public void onAudioEnded() {
            audioEnded = true;
            if (recipient != null && awaitFinalResult()) recipient.send(DECODING, null);
        }

        public Sender(Runnable release) {
            super(new Handler(Looper.getMainLooper()));
            this.release = release;
        }

        public void complete(String text) {
            if (release == null) return;
            if (!current() || text == null || text.length() > MAX_TRANSCRIPT_UNITS) {
                close();
                return;
            }
            finalText = text.trim();
            releaseRecognizer();
            deliver();
        }

        private void releaseRecognizer() {
            Runnable action = release;
            release = null;
            if (action != null) action.run();
        }

        @SuppressWarnings("deprecation")
        @Override protected void onReceiveResult(int code, Bundle data) {
            if (code == ABORT || code == DECLINE && recipient == null) {
                close();
                return;
            }
            if (code != REQUEST || data == null) return;
            Object callback = data.get(CALLBACK);
            if (!(callback instanceof ResultReceiver receiver)) return;
            if (recipient != null || !current()) {
                cancel(receiver);
                return;
            }
            recipient = receiver;
            if (audioEnded && finalText == null) onAudioEnded();
            deliver();
        }

        private void deliver() {
            if (recipient == null || finalText == null || !retire()) return;
            Bundle bundle = new Bundle();
            bundle.putString(TEXT, finalText);
            finalText = null;
            ResultReceiver receiver = recipient;
            recipient = null;
            receiver.send(FINAL, bundle);
        }

        @Override public void close() {
            if (!retire()) return;
            finalText = null;
            releaseRecognizer();
            cancel(recipient);
            recipient = null;
        }
    }

    public static final class Pending extends Endpoint {
        private ResultReceiver source;
        private Consumer<String> completion;

        public Pending(ResultReceiver source, Consumer<String> completion) {
            super(new Handler(Looper.getMainLooper()));
            this.source = source;
            this.completion = completion;
            Bundle request = new Bundle();
            request.putParcelable(CALLBACK, transport());
            source.send(REQUEST, request);
        }

        @Override protected void onReceiveResult(int code, Bundle data) {
            if (code == DECODING) {
                awaitFinalResult();
                return;
            }
            String text = code == FINAL && data != null ? data.getString(TEXT) : null;
            finish(current() && text != null && text.length() <= MAX_TRANSCRIPT_UNITS ? text.trim() : null);
        }

        private void finish(String text) {
            if (!retire()) return;
            Consumer<String> callback = completion;
            completion = null;
            source = null;
            if (callback != null) callback.accept(text);
        }

        @Override void expired() {
            cancel(source);
            finish(null);
        }

        @Override public void close() {
            completion = null;
            expired();
        }
    }
}
