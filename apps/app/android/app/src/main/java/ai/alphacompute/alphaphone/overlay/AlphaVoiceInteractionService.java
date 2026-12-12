package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.MainActivity;
import ai.alphacompute.control.AlphaAccessibilityService;
import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;
import java.lang.ref.WeakReference;

/** {@code ROLE_ASSISTANT} entry service hosting the system-wide Ask Alpha overlay across Launcher3 and third-party apps. */
public final class AlphaVoiceInteractionService extends VoiceInteractionService {
    public static final String EXTRA_ENTRY_SOURCE = "alpha.overlay.entrySource";
    public static final String EXTRA_START_VOICE = "alpha.overlay.startVoice";
    public static final String EXTRA_INITIAL_QUERY = "alpha.overlay.initialQuery";
    private static final String SCREEN_ENTRY = "alpha.overlay.screenEntry";

    private static volatile WeakReference<AlphaVoiceInteractionService> liveService = new WeakReference<>(null);

    @Override public void onReady() {
        super.onReady();
        liveService = new WeakReference<>(this);
        ensureResidentAgentStarted(this);
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            AlphaBootReceiver.bootstrapHeadlessCore(this, "voice_interaction_ready");
        }
    }

    @Override public void onShutdown() {
        AlphaVoiceInteractionService current = liveService.get();
        if (current == this) {
            liveService = new WeakReference<>(null);
        }
        super.onShutdown();
    }

    static boolean showScreenEntry(Context context, String entry) {
        AlphaVoiceInteractionService service = liveService.get();
        if (service == null) return false;
        try {
            if (!isActiveService(context, new ComponentName(context, AlphaVoiceInteractionService.class))) return false;
            Bundle args = new Bundle();
            args.putString(SCREEN_ENTRY, entry);
            service.showSession(args, VoiceInteractionSession.SHOW_WITH_ASSIST);
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    static String screenEntry(Bundle args) {
        return args == null ? null : args.getString(SCREEN_ENTRY);
    }

    /** Queues a short-lived entry from the authenticated OS tile, without launching an activity. */
    public static boolean requestQuickSettingsAssist(Context context) {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || Build.VERSION.SDK_INT < 33 || liveService.get() == null
            || !isActiveService(context, new ComponentName(context, AlphaVoiceInteractionService.class))
            || (AlphaAccessibilityService.live() == null && !Settings.canDrawOverlays(context))) return false;
        if (!AlphaIpcContract.isInteractiveAndUnlocked(context)) return false;
        Context app = context.getApplicationContext();
        long expires = SystemClock.uptimeMillis() + AlphaFloatingOverlayController.ASSIST_ENTRY_TTL_MS;
        return new Handler(Looper.getMainLooper()).post(
            () -> AlphaFloatingOverlayController.shared(app).openQuickSettingsAssist(expires)
        );
    }

    /** Shows only an already-bound {@link VoiceInteractionSession} overlay, returning {@code false} when unbound. */
    public static boolean showActiveOverlay(Context context, String entrySource, String initialQuery, boolean startVoice) {
        return showActiveOverlay(context, buildOverlayArgs(entrySource, initialQuery, startVoice));
    }

    /** Shows only an already-bound {@link VoiceInteractionSession} overlay, returning {@code false} when unbound. */
    public static boolean showActiveOverlay(Context context, Bundle args) {
        AlphaVoiceInteractionService service = liveService.get();
        if (service == null || !AlphaIpcContract.isInteractiveAndUnlocked(service)) return false;
        if (context != null) {
            ensureResidentAgentStarted(context);
        }
        Bundle payload = args == null ? new Bundle() : new Bundle(args);
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            String query = payload.getString(EXTRA_INITIAL_QUERY);
            boolean talk = (query == null || query.isBlank()) && payload.getBoolean(EXTRA_START_VOICE, false);
            return AlphaFloatingOverlayController.shared(service).requestTrustedAssist(query, talk
                ? AlphaFloatingOverlayController.PillAction.TALK : AlphaFloatingOverlayController.PillAction.TYPE);
        }
        try {
            service.showSession(
                payload,
                VoiceInteractionSession.SHOW_WITH_ASSIST | VoiceInteractionSession.SHOW_WITH_SCREENSHOT
            );
            return true;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    /** Shows the Ask Alpha overlay with explicit entry source, optional initial query, and voice start flag. */
    public static boolean showOverlay(Context context, String entrySource, String initialQuery, boolean startVoice) {
        return showOverlay(context, buildOverlayArgs(entrySource, initialQuery, startVoice));
    }

    /** Shows the active Ask Alpha overlay, expanding {@link AlphaFloatingOverlayController} in headless {@code core} mode or falling back to {@link MainActivity#openTextAsk}. */
    public static boolean showOverlay(Context context, Bundle args) {
        if (!AlphaIpcContract.isInteractiveAndUnlocked(context)) return false;
        if (showActiveOverlay(context, args)) return true;
        if (BuildConfig.ALPHA_CORE_HEADLESS && context != null) {
            ensureResidentAgentStarted(context);
            Bundle payload = args == null ? new Bundle() : new Bundle(args);
            AlphaFloatingOverlayService.start(context);
            AlphaFloatingOverlayController.shared(context).expandFromAssist(
                payload.getString(EXTRA_ENTRY_SOURCE),
                payload.getString(EXTRA_INITIAL_QUERY),
                payload.getBoolean(EXTRA_START_VOICE, false)
            );
            return true;
        }
        return MainActivity.openTextAsk(context);
    }

    private static Bundle buildOverlayArgs(String entrySource, String initialQuery, boolean startVoice) {
        Bundle args = new Bundle();
        if (entrySource != null && !entrySource.isBlank()) {
            args.putString(EXTRA_ENTRY_SOURCE, entrySource);
        }
        if (initialQuery != null && !initialQuery.isBlank()) {
            args.putString(EXTRA_INITIAL_QUERY, initialQuery);
        }
        args.putBoolean(EXTRA_START_VOICE, startVoice);
        return args;
    }

    /** Starts the resident agent service automatically if it is stopped or failed while configured. */
    public static void ensureResidentAgentStarted(Context context) {
        if (context == null) return;
        try {
            String state = AlphaAgentService.status(context).optString("state", "");
            if (shouldRestartOnEnsure(
                state,
                AlphaAgentService.shouldUseLocalRunner(context),
                AlphaAgentService.hasCloudCredentials(context)
            )) {
                AlphaAgentService.ensureAgentStarted(context);
            }
        } catch (RuntimeException ignored) {
        }
    }

    static boolean shouldRestartOnEnsure(String state, boolean useLocalRunner, boolean hasCloudCredentials) {
        String normalized = state == null ? "" : state.trim().toLowerCase(java.util.Locale.ROOT);
        return ("stopped".equals(normalized) || "failed".equals(normalized) || normalized.isEmpty())
            && (useLocalRunner || hasCloudCredentials);
    }
}
