package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.ThinNotesObservation;
import ai.eliza.plugins.passwords.PasswordSurfaces;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.service.voice.VisibleActivityInfo;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSession.ActivityId;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Reads the packaged Notes list during the active Core Assist gesture, without taking action handles. */
final class AlphaThinNotesScreen {
    private static final long READ_TIMEOUT_MS = 1_500;
    private final VoiceInteractionSession session;
    private final Context context;
    private final Handler main;
    private final Set<ActivityId> visible = new HashSet<>();
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context receiverContext, Intent intent) { forget(); }
    };
    private Visibility watcher;
    private volatile Target target;
    private long generation;
    private Runnable pending;

    private record Target(ActivityId activity, long revision) {}

    AlphaThinNotesScreen(VoiceInteractionSession session, Context context, Handler main) {
        this.session = session;
        this.context = context;
        this.main = main;
    }

    void show() {
        close();
        Visibility active = new Visibility();
        boolean watchingPower = false;
        try {
            context.registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED);
            watchingPower = true;
            watcher = active;
            session.registerVisibleActivityCallback(context.getMainExecutor(), active);
        } catch (RuntimeException unavailable) {
            watcher = null;
            if (watchingPower) context.unregisterReceiver(screenOff);
        }
    }

    void close() {
        if (watcher != null) {
            Visibility active = watcher;
            watcher = null;
            session.unregisterVisibleActivityCallback(active);
            context.unregisterReceiver(screenOff);
        }
        visible.clear();
        forget();
    }

    private void forget() {
        target = null;
        if (pending != null) pending.run();
    }

    void seeForeground(ActivityId activity, ComponentName component, int count) {
        if (watcher == null || activity == null || count != 1 || !ThinNotesObservation.COMPONENT.equals(component)
            || visible.stream().anyMatch(other -> !other.equals(activity))
            || (session.getUserDisabledShowContext() & VoiceInteractionSession.SHOW_WITH_ASSIST) != 0
            || !unlocked() || !AlphaIpcContract.hasCoreSignature(context, ThinNotesObservation.PACKAGE)) {
            forget();
            return;
        }
        if (target != null && target.activity().equals(activity)) return;
        forget();
        target = new Target(activity, ++generation);
    }

    private boolean unlocked() {
        KeyguardManager lock = context.getSystemService(KeyguardManager.class);
        UserManager users = context.getSystemService(UserManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        return lock != null && !lock.isKeyguardLocked() && !lock.isDeviceLocked() && users != null && users.isSystemUser()
            && users.isUserUnlocked() && power != null && power.isInteractive() && !PasswordSurfaces.visible();
    }

    boolean available() {
        Target current = target;
        return current != null && visible.size() == 1 && visible.contains(current.activity()) && unlocked()
            && (session.getUserDisabledShowContext() & VoiceInteractionSession.SHOW_WITH_ASSIST) == 0;
    }

    void describe(Consumer<AlphaNativeScreen.Description> reply) {
        Target observed = target;
        if (pending != null || observed == null || !available()) {
            reply.accept(null);
            return;
        }
        CancellationSignal signal = new CancellationSignal();
        Runnable timeout = new Runnable() {
            @Override public void run() {
                if (pending != this) return;
                pending = null;
                main.removeCallbacks(this);
                signal.cancel();
                reply.accept(null);
            }
        };
        pending = timeout;
        main.postDelayed(timeout, READ_TIMEOUT_MS);
        try {
            session.requestDirectActions(observed.activity(), signal, context.getMainExecutor(), actions -> {
                if (pending != timeout) return;
                pending = null;
                main.removeCallbacks(timeout);
                if (target != observed || !available() || actions == null || actions.size() != 1
                    || !ThinNotesObservation.ACTION.equals(actions.get(0).getId()) || actions.get(0).getExtras() == null) {
                    reply.accept(null);
                    return;
                }
                var labels = ThinNotesObservation.labels(actions.get(0).getExtras().getString(ThinNotesObservation.LABELS));
                reply.accept(labels == null ? null : description(observed, String.join("\n", labels)));
            });
        } catch (RuntimeException unavailable) {
            if (pending == timeout) timeout.run();
        }
    }

    private AlphaNativeScreen.Description description(Target observed, String text) {
        try {
            JSONObject observation = new JSONObject().put("view", "notes").put("revision", observed.revision()).put("sensitive", false);
            JSONObject screen = new JSONObject().put("view", "notes").put("revision", observed.revision()).put("layer", "notes-list")
                .put("text", text).put("controls", new JSONArray()).put("truncated", true);
            long expires = SystemClock.uptimeMillis() + READ_TIMEOUT_MS;
            return new AlphaNativeScreen.Description(new JSONObject().put("observation", observation).put("screen", screen),
                () -> target == observed && SystemClock.uptimeMillis() < expires && unlocked() && (session.getUserDisabledShowContext() & VoiceInteractionSession.SHOW_WITH_ASSIST) == 0);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private final class Visibility implements VoiceInteractionSession.VisibleActivityCallback {
        @Override public void onVisible(VisibleActivityInfo info) {
            if (watcher != this) return;
            ActivityId activity = info.getActivityId();
            visible.add(activity);
            if (target != null && !target.activity().equals(activity)) forget();
        }

        @Override public void onInvisible(ActivityId activity) {
            if (watcher != this) return;
            visible.remove(activity);
            if (target != null && target.activity().equals(activity)) forget();
        }
    }
}
