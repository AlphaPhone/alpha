package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaAppAsk;
import ai.alphacompute.ipc.AlphaVoiceContinuation;
import android.os.ResultReceiver;
import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.R;
import ai.eliza.voice.SpeechAudioFocus;
import ai.eliza.voice.SpeechAudioFocusPolicy;
import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.UserManager;
import android.util.Log;
import java.io.FileDescriptor;
import java.io.PrintWriter;
import java.util.function.BooleanSupplier;

/**
 * Persistent foreground service keeping the native floating Ask Alpha overlay and cross-app
 * voice sessions alive on Alpha NEXT, promoting microphone and media-playback FGS types while active.
 */
public final class AlphaFloatingOverlayService extends Service {
    public static final String ACTION_HANDOFF_VOICE = "ai.alphacompute.alphaphone.action.HANDOFF_VOICE";
    public static final String EXTRA_HANDOFF_SOURCE = "handoff_source";
    /** Opens the floating Ask Alpha sheet over the calling Alpha app, sending {@link #EXTRA_PROMPT} or starting voice. */
    public static final String ACTION_ASK_ALPHA = "ai.alphacompute.alphaphone.action.ASK_ALPHA";
    public static final String EXTRA_PROMPT = "prompt";
    public static final String EXTRA_START_VOICE = "start_voice";
    public static final String EXTRA_HANDOFF_CONVERSATION = "handoff_conversation";
    public static final String EXTRA_HANDOFF_HEARD = "handoff_heard";
    public static final String EXTRA_HANDOFF_NEW_CONVERSATION = "handoff_new_conversation";

    private static final String TAG = "AlphaFloatingOverlaySvc";
    private static final String CHANNEL_ID = "alpha-floating-overlay";
    private static final int NOTIFICATION_ID = 4109;

    private static volatile AlphaFloatingOverlayService activeInstance;
    private static volatile long voiceHostGeneration;
    private static volatile boolean voiceMicActive;
    private static volatile boolean voicePlaybackActive;
    private static volatile boolean microphoneRefused;

    private Handler mainHandler;
    private Runnable stopWatchingCalls;
    private int activeForegroundTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;

    /** Resolves the Android 14+ foreground service type bitmask for the current voice state. */
    static int resolveForegroundServiceTypes(
        boolean hasRecordAudioPermission,
        boolean micActive,
        boolean playbackActive
    ) {
        int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        if (micActive && hasRecordAudioPermission) {
            types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        if (playbackActive) {
            types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
        }
        return types;
    }

    /**
     * True only for the active foreground primary Android user; managed work profiles and
     * background secondary users must not spawn duplicate Ask Alpha overlay services or notifications.
     */
    public static boolean isForegroundPrimaryUser(Context context) {
        if (context == null) return false;
        try {
            UserManager users = context.getSystemService(UserManager.class);
            if (users == null) return false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && users.isManagedProfile()) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && users.isProfile()) {
                return false;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !users.isUserForeground()) {
                return false;
            }
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Starts {@link AlphaFloatingOverlayService} in the foreground when running headless {@code core} flavor. */
    public static boolean start(Context context) {
        if (context == null || !BuildConfig.ALPHA_CORE_HEADLESS) return false;
        Context appContext = context.getApplicationContext();
        Intent intent = new Intent(appContext, AlphaFloatingOverlayService.class);
        if (!isForegroundPrimaryUser(appContext)) {
            try {
                appContext.stopService(intent);
            } catch (RuntimeException ignored) {
            }
            return false;
        }
        try {
            appContext.startForegroundService(intent);
            return true;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Could not start floating overlay service: " + unavailable.getMessage());
            return false;
        }
    }

    /** Updates foreground service promotion for active voice capture or speech playback across app switches. */
    public static void updateVoiceForegroundState(Context context, boolean micActive, boolean playbackActive) {
        voiceMicActive = micActive;
        voicePlaybackActive = playbackActive;
        AlphaFloatingOverlayService service = activeInstance;
        if (service != null) {
            service.postPromoteForeground();
            return;
        }
        if ((micActive || playbackActive) && context != null && isForegroundPrimaryUser(context)) {
            start(context);
        }
    }

    /** Returns the most recently applied foreground service type bitmask for diagnostics and tests. */
    int currentForegroundTypes() {
        return activeForegroundTypes;
    }

    @Override public void onCreate() {
        super.onCreate();
        mainHandler = new Handler(Looper.getMainLooper());
        if (!isForegroundPrimaryUser(this)) {
            promoteForeground();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        activeInstance = this;
        promoteForeground();
        AlphaFloatingOverlayController.shared(this).attachFallbackService(this);
        watchCallMode();
    }

    // spec/app/voice/index.md, "A phone call ends Talk quietly, and only the owner starts it again"
    private void watchCallMode() {
        if (!BuildConfig.ALPHA_CORE_HEADLESS || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        AudioManager audio = getSystemService(AudioManager.class);
        if (audio == null) return;
        AudioManager.OnModeChangedListener listener = this::onAudioMode;
        int current;
        try {
            audio.addOnModeChangedListener(getMainExecutor(), listener);
            stopWatchingCalls = () -> audio.removeOnModeChangedListener(listener);
            current = audio.getMode();
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "Audio mode unavailable");
            return;
        }
        onAudioMode(current);
    }

    private void onAudioMode(int mode) {
        if (activeInstance == this && SpeechAudioFocusPolicy.callActive(SpeechAudioFocus.mode(mode))) {
            AlphaFloatingOverlayController.shared(this).onVoiceCallStarted();
        }
    }

    private void postPromoteForeground() {
        if (Looper.myLooper() == Looper.getMainLooper()) promoteIfCurrent();
        else if (mainHandler != null) mainHandler.post(this::promoteIfCurrent);
    }

    private void promoteIfCurrent() {
        if (activeInstance == this) promoteForeground();
    }

    // spec/app/voice/index.md, "Talk keeps talking wherever the owner or the conversation goes, and follows only the navigation it asked for"
    static BooleanSupplier currentVoiceHost() {
        if (activeInstance == null) return () -> false;
        long visit = voiceHostGeneration;
        return () -> activeInstance != null && visit == voiceHostGeneration;
    }

    // spec/app/assistant/entry.md, "Story: Summon my assistant from anywhere on the phone"
    record AppAsk(long requested, AlphaAgentService.Session owner) {
        boolean current(java.util.function.Supplier<AlphaAgentService.Session> serving) {
            if (!freshRequest(requested, android.os.SystemClock.elapsedRealtime())) return false;
            try {
                return owner == null || owner.equals(serving.get());
            } catch (RuntimeException unavailable) {
                return false;
            }
        }
    }

    private static boolean freshRequest(long requested, long now) {
        return requested >= 0L && requested <= now && now - requested <= AlphaAppAsk.MAX_AGE_MS;
    }

    static boolean freshRequest(Intent intent, long now) {
        return freshRequest(intent.getLongExtra(AlphaAppAsk.REQUESTED_AT, -1L), now);
    }

    static boolean acceptsAppAsk(Intent intent, AlphaAgentService.Session serving, long now) {
        if (!ACTION_ASK_ALPHA.equals(intent.getAction()) || !freshRequest(intent, now)) return false;
        return !AlphaAppAsk.requiresOwner(intent)
            || serving != null && AlphaAppAsk.matchesOwner(intent, serving.ownerScope(), serving.epoch(), now);
    }

    private static boolean optionalBoolean(Intent intent, String key) {
        return !intent.hasExtra(key) || intent.getBooleanExtra(key, false) == intent.getBooleanExtra(key, true);
    }

    static boolean acceptsVoiceHandoff(Intent intent, AlphaAgentService.Session serving, long now) {
        if (serving == null || intent == null || !ACTION_HANDOFF_VOICE.equals(intent.getAction())
            || !freshRequest(intent, now) || serving.epoch() != intent.getLongExtra("handoff_epoch", 0L)
            || !serving.ownerScope().equals(intent.getStringExtra("handoff_owner_scope"))) return false;
        String source = intent.getStringExtra(EXTRA_HANDOFF_SOURCE);
        if (!AlphaVoiceContinuation.fromOverlay(source) && !"native-assistant".equals(source)) return false;
        String conversation = intent.getStringExtra(EXTRA_HANDOFF_CONVERSATION);
        if (conversation == null || intent.getStringExtra(EXTRA_HANDOFF_HEARD) == null) return false;
        if (!optionalBoolean(intent, EXTRA_HANDOFF_NEW_CONVERSATION)
            || !optionalBoolean(intent, AlphaVoiceContinuation.EXTRA_SPEAKER_MUTED)) return false;
        boolean fresh = intent.getBooleanExtra(EXTRA_HANDOFF_NEW_CONVERSATION, false);
        if (conversation.isEmpty()) return true;
        return !fresh && AlphaIpcContract.isConversationId(conversation);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (activeInstance != this) return START_NOT_STICKY;
        if (!isForegroundPrimaryUser(this)) {
            promoteForeground();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        promoteForeground();
        AlphaFloatingOverlayController controller = AlphaFloatingOverlayController.shared(this);
        controller.attachFallbackService(this);
        if (intent != null && ACTION_HANDOFF_VOICE.equals(intent.getAction())) {
            AlphaAgentService.Session serving = AlphaAgentService.servingSession(this);
            ResultReceiver finalWords = AlphaVoiceContinuation.source(intent);
            if (!AlphaIpcContract.isInteractiveAndUnlocked(this)
                || !acceptsVoiceHandoff(intent, serving, android.os.SystemClock.elapsedRealtime())
                || (intent.hasExtra(AlphaVoiceContinuation.EXTRA) && finalWords == null)) {
                AlphaVoiceContinuation.decline(finalWords);
                return START_STICKY;
            }
            Context app = getApplicationContext();
            BooleanSupplier host = currentVoiceHost();
            BooleanSupplier sameOwner = () -> host.getAsBoolean()
                && AlphaIpcContract.isInteractiveAndUnlocked(app) && serving.equals(AlphaAgentService.servingSession(app));
            controller.continueVoiceFromHandoff(
                intent.getStringExtra(EXTRA_HANDOFF_SOURCE),
                intent.getStringExtra(EXTRA_HANDOFF_CONVERSATION),
                intent.getStringExtra(EXTRA_HANDOFF_HEARD),
                intent.getBooleanExtra(EXTRA_HANDOFF_NEW_CONVERSATION, false),
                finalWords,
                intent.getBooleanExtra(AlphaVoiceContinuation.EXTRA_SPEAKER_MUTED, false),
                () -> freshRequest(intent, android.os.SystemClock.elapsedRealtime()) && sameOwner.getAsBoolean(),
                sameOwner
            );
        } else if (intent != null && ACTION_ASK_ALPHA.equals(intent.getAction())
            && AlphaIpcContract.isInteractiveAndUnlocked(this)) {
            var serving = AlphaAgentService.servingSession(this);
            if (acceptsAppAsk(intent, serving, android.os.SystemClock.elapsedRealtime())) {
                controller.askFromApp(intent.getStringExtra(EXTRA_PROMPT), intent.getBooleanExtra(EXTRA_START_VOICE, false),
                    new AppAsk(intent.getLongExtra(AlphaAppAsk.REQUESTED_AT, -1L), serving));
            }
        }
        return START_STICKY;
    }

    @Override public void onDestroy() {
        if (stopWatchingCalls != null) {
            try {
                stopWatchingCalls.run();
            } catch (RuntimeException unavailable) {
                Log.w(TAG, "Audio mode observer unavailable");
            }
            stopWatchingCalls = null;
        }
        if (activeInstance == this) {
            activeInstance = null;
            voiceHostGeneration++;
            voiceMicActive = false;
            voicePlaybackActive = false;
            AlphaFloatingOverlayController.shared(this).onVoiceHostDestroyed(this);
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    /** Prints Ask Alpha's state for {@code dumpsys}; Android calls this on the main thread. */
    @Override protected void dump(FileDescriptor fd, PrintWriter out, String[] args) {
        var controller = AlphaFloatingOverlayController.shared(this);
        controller.dumpState(out);
        if (BuildConfig.DEBUG && BuildConfig.ALPHA_CORE_HEADLESS && args != null && args.length > 0
            && "calendar-visibility".equals(args[args.length - 1])) controller.dumpCalendarVisibility(out);
    }

    private void promoteForeground() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && manager.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                "Ask Alpha",
                NotificationManager.IMPORTANCE_MIN
            );
            channel.setDescription("Keeps Ask Alpha floating and voice active across apps");
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }
        boolean hasRecordAudio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        int types = resolveForegroundServiceTypes(hasRecordAudio, voiceMicActive, voicePlaybackActive);
        boolean listening = (types & ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) != 0;
        String contentText = voiceMicActive
            ? (listening ? "Listening across apps" : "Open Ask Alpha to keep listening")
            : (voicePlaybackActive ? "Speaking across apps" : "Ready on screen");
        Notification notification = notification(contentText);
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                startForeground(NOTIFICATION_ID, notification, types);
                activeForegroundTypes = types;
                if (listening || !voiceMicActive) microphoneRefused = false;
            } catch (SecurityException refused) {
                int fallbackTypes = resolveForegroundServiceTypes(false, false, voicePlaybackActive);
                Log.w(TAG, "Microphone FGS promotion unavailable: " + refused.getMessage());
                boolean firstRefusal = !microphoneRefused;
                microphoneRefused = true;
                startForeground(NOTIFICATION_ID, notification("Open Ask Alpha to keep listening"), fallbackTypes);
                activeForegroundTypes = fallbackTypes;
                if (firstRefusal) AlphaFloatingOverlayController.shared(this).onMicrophoneKeepRefused();
            }
        } else {
            startForeground(NOTIFICATION_ID, notification);
            activeForegroundTypes = types;
        }
    }

    private Notification notification(String contentText) {
        return new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.notification_icon)
            .setContentTitle("Ask Alpha")
            .setContentText(contentText)
            .setOngoing(true)
            .build();
    }
}
