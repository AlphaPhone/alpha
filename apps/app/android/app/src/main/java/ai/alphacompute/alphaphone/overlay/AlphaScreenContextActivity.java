// spec/app/assistant/context.md, "Story: Let my agent see the screen in front and work its controls"
package ai.alphacompute.alphaphone.overlay;

import android.app.Activity;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.WindowManager;
import ai.alphacompute.alphaphone.BuildConfig;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Hosts the Android 17 assistant consent sheet with Core as its calling activity. */
public final class AlphaScreenContextActivity extends Activity {
    enum Access { HIDDEN, REQUESTABLE, BLOCKED, GRANTED }

    private static final String TOKEN = "screen_context_request";
    private static final int REQUEST = 37;
    private static final long START_MS = 5_000;
    private static final long EXPIRY_MS = 120_000;
    private static Request pending;
    private Request request;

    /** Only public API 37 methods are looked up while the Android host targets SDK 36. */
    private static Object manager(Context context) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || Build.VERSION.SDK_INT < 37) return null;
        try {
            RoleManager roles = context.getSystemService(RoleManager.class);
            if (roles == null || !roles.isRoleHeld(RoleManager.ROLE_ASSISTANT)) return null;
            return context.getSystemService(Class.forName("android.app.voiceinteraction.VoiceInteractionManager"));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    static Access access(Context context) {
        return inspect(manager(context));
    }

    static Access inspect(Object manager) {
        if (manager == null) return Access.HIDDEN;
        try {
            Class<?> api = manager.getClass();
            int state = (Integer) api.getMethod("getReadScreenContextRequestState").invoke(manager);
            boolean granted = (Boolean) api.getMethod("canReadScreenContext").invoke(manager);
            if (granted) return state == 0 ? Access.GRANTED : Access.HIDDEN;
            return switch (state) {
                case 1 -> Access.REQUESTABLE;
                case 2 -> Access.BLOCKED;
                default -> Access.HIDDEN;
            };
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return Access.HIDDEN;
        }
    }

    static Intent consentIntent(Object manager) {
        if (inspect(manager) != Access.REQUESTABLE) return null;
        try {
            Intent intent = (Intent) manager.getClass().getMethod("createRequestReadScreenContextIntent").invoke(manager);
            return intent != null && "android.app.voiceinteraction.action.REQUEST_READ_SCREEN_CONTEXT".equals(intent.getAction())
                && intent.getPackage() != null && !intent.getPackage().isEmpty() && intent.getSelector() == null
                && intent.getComponent() == null && (intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) == 0
                ? intent : null;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return null;
        }
    }

    /** A main-thread, one-shot owner gesture. Neither the owner nor a screen is serialized. */
    static final class Request {
        final String token = UUID.randomUUID().toString();
        final long started = SystemClock.elapsedRealtime();
        final BooleanSupplier current;
        final Consumer<Access> completion;
        final Handler main = new Handler(Looper.getMainLooper());
        final Runnable timeout = () -> complete(Access.HIDDEN);
        AlphaScreenContextActivity host;
        boolean claimed;
        boolean returned;

        Request(BooleanSupplier current, Consumer<Access> completion) {
            this.current = current;
            this.completion = completion;
        }

        boolean valid() {
            long age = SystemClock.elapsedRealtime() - started;
            return age >= 0 && age < (claimed ? EXPIRY_MS : START_MS) && current.getAsBoolean();
        }

        boolean claim(String offered, boolean restoring) {
            if (!token.equals(offered) || claimed != restoring || !valid()) return false;
            claimed = true;
            return true;
        }

        void complete(Access access) {
            if (pending != this) return;
            pending = null;
            main.removeCallbacksAndMessages(null);
            if (host != null) {
                if (!returned) host.finishActivity(REQUEST);
                host.finish();
                host = null;
            }
            completion.accept(access != Access.HIDDEN && valid() ? access : Access.HIDDEN);
        }
    }

    static boolean launch(Context context, BooleanSupplier current, Consumer<Access> completion) {
        if (pending != null || !current.getAsBoolean() || access(context) != Access.REQUESTABLE) return false;
        Request next = new Request(current, completion);
        pending = next;
        next.main.postDelayed(next.timeout, START_MS);
        try {
            context.startActivity(new Intent(context, AlphaScreenContextActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)
                .putExtra(TOKEN, next.token));
            return true;
        } catch (RuntimeException unavailable) {
            next.main.removeCallbacks(next.timeout);
            pending = null;
            return false;
        }
    }

    static void cancel() {
        if (pending != null) pending.complete(Access.HIDDEN);
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        Request next = pending;
        if (next == null || !next.claim(getIntent().getStringExtra(TOKEN), savedInstanceState != null)) {
            finish();
            return;
        }
        request = next;
        next.host = this;
        if (savedInstanceState != null) {
            if (next.returned) refresh(0);
            return;
        }
        next.main.removeCallbacks(next.timeout);
        next.main.postDelayed(next.timeout, EXPIRY_MS);
        Intent consent = consentIntent(manager(this));
        if (consent == null || !next.valid()) {
            next.complete(Access.HIDDEN);
            return;
        }
        try {
            startActivityForResult(consent, REQUEST);
        } catch (RuntimeException unavailable) {
            next.complete(Access.HIDDEN);
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code != REQUEST || request == null || request.host != this || request.returned) return;
        request.returned = true;
        refresh(result == RESULT_OK ? 10 : 0);
    }

    /** PermissionController can finish before its app-op update is visible to our process. */
    private void refresh(int retries) {
        if (request.host != this || pending != request) return;
        Access access = request.valid() ? access(this) : Access.HIDDEN;
        if (access == Access.REQUESTABLE && retries > 0) {
            request.main.postDelayed(() -> refresh(retries - 1), 100);
        } else {
            request.complete(access);
        }
    }

    @Override protected void onDestroy() {
        if (request != null && request.host == this) {
            request.host = null;
            if (!isChangingConfigurations()) request.complete(Access.HIDDEN);
        }
        super.onDestroy();
    }
}
