package ai.alphacompute.alphaphone.overlay;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.plugins.passwords.PasswordSurfaces;
import android.app.DirectAction;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.service.voice.VisibleActivityInfo;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSession.ActivityId;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One-use DirectAction offers from the live, single foreground Notes list. */
final class AlphaNativeScreen {
    private static final ComponentName NOTES = new ComponentName(
        "ai.alphacompute.native.notes", "ai.alphacompute.nativeapp.notes.NotesActivity");
    private static final String PROTOCOL = "ai.alphacompute.screen.v1";
    private static final String VIEW = "notes";
    private static final String LAYER = "notes-list";
    private static final long CALL_TIMEOUT_MS = 5_000;
    private static final long LEASE_DURATION_MS = 120_000;
    private static final long MAX_JSON_INTEGER = 9_007_199_254_740_991L;
    private static final int MAX_SEARCH_LENGTH = 4_000;

    private record Control(String role, String label) {
        static Control parse(Object role, Object label) {
            if (!(role instanceof String kind) || !(label instanceof String name)) return null;
            if (("field".equals(kind) && "Search your notes".equals(name))
                || ("button".equals(kind) && Set.of("Single column view", "Grid view").contains(name))) {
                return new Control(kind, name);
            }
            return null;
        }
    }

    private record Offer(long revision, Map<Control, DirectAction> actions) {
        @SuppressWarnings("deprecation")
        static Offer parse(List<DirectAction> actions) {
            if (actions == null || actions.isEmpty() || actions.size() > 2) return null;
            Map<Control, DirectAction> byControl = new LinkedHashMap<>();
            Set<String> roles = new HashSet<>();
            Set<String> ids = new HashSet<>();
            long revision = -1;
            for (DirectAction action : actions) {
                if (action == null || action.getId() == null || action.getId().isBlank() || !ids.add(action.getId())) return null;
                Bundle extras = action.getExtras();
                if (extras == null || !PROTOCOL.equals(extras.get("protocol"))
                    || !VIEW.equals(extras.get("view")) || !LAYER.equals(extras.get("layer"))
                    || !(extras.get("revision") instanceof Long version)
                    || version < 0 || version > MAX_JSON_INTEGER || (revision >= 0 && version != revision)) return null;
                Control control = Control.parse(extras.get("role"), extras.get("label"));
                if (control == null || !roles.add(control.role())) return null;
                byControl.put(control, action);
                revision = version;
            }
            return new Offer(revision, byControl);
        }
    }

    private record Lease(ActivityId activity, String id, long expires, Offer offer) {
        JSONObject reply() {
            try {
                return new JSONObject().put("screen", described(offer).put("lease", id));
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }
    }

    /** The pinned SDK's screen observation with no Android action handles or credentials. */
    record Description(JSONObject metadata, BooleanSupplier current) {}

    private static JSONObject described(Offer offer) throws JSONException {
        JSONArray controls = new JSONArray();
        for (Control control : offer.actions().keySet()) {
            controls.put(new JSONObject().put("role", control.role()).put("label", control.label()));
        }
        return new JSONObject().put("view", VIEW).put("layer", LAYER)
            .put("revision", offer.revision()).put("controls", controls);
    }

    private static JSONObject metadata(Offer offer) throws JSONException {
        JSONObject observation = new JSONObject().put("view", VIEW).put("revision", offer.revision()).put("sensitive", false);
        return new JSONObject().put("observation", observation)
            .put("screen", described(offer).put("text", "").put("truncated", false));
    }

    private record Operation(String lease, Control control, String value) {
        static Operation parse(JSONObject input) {
            Control control = Control.parse(input.opt("role"), input.opt("label"));
            if (control == null || !(input.opt("lease") instanceof String id) || id.length() != 36) return null;
            if ("button".equals(control.role())) {
                return input.has("value") ? null : new Operation(id, control, null);
            }
            if (!(input.opt("value") instanceof String value) || value.length() > MAX_SEARCH_LENGTH
                || value.codePoints().anyMatch(code -> Character.isISOControl(code) || code == 0x2028 || code == 0x2029)) return null;
            return new Operation(id, control, value);
        }
    }

    private final VoiceInteractionSession session;
    private final Context context;
    private final Handler handler;
    private final Set<ActivityId> visibleActivities = new HashSet<>();
    private final BroadcastReceiver screenOff = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            forgetForeground();
        }
    };

    private Visibility visibility;
    private ActivityId foregroundNotes;
    private volatile long foregroundGeneration;
    private Lease lease;
    private Runnable cancelRead;
    private Runnable cancelAction;

    AlphaNativeScreen(VoiceInteractionSession session, Context context, Handler handler) {
        this.session = session;
        this.context = context;
        this.handler = handler;
    }

    static boolean isNotesPackage(ComponentName component) {
        return component != null && isNotesPackage(component.getPackageName());
    }

    static boolean isNotesPackage(String packageName) {
        return NOTES.getPackageName().equals(packageName);
    }

    void show(int showFlags) {
        close();
        if (Build.VERSION.SDK_INT < 33 || (showFlags & VoiceInteractionSession.SHOW_WITH_ASSIST) == 0) return;
        context.registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED);
        visibility = new Visibility();
        try {
            session.registerVisibleActivityCallback(context.getMainExecutor(), visibility);
        } catch (RuntimeException unavailable) {
            close();
        }
    }

    void close() {
        if (visibility != null) {
            Visibility active = visibility;
            visibility = null;
            session.unregisterVisibleActivityCallback(active);
            context.unregisterReceiver(screenOff);
        }
        visibleActivities.clear();
        forgetForeground();
    }

    boolean seeForeground(ActivityId activity, ComponentName component, int visibleCount) {
        if (activity == null || visibleCount != 1 || !NOTES.equals(component) || !allowed()
            || visibleActivities.stream().anyMatch(visible -> !visible.equals(activity))) {
            forgetForeground();
            return false;
        }
        if (!activity.equals(foregroundNotes)) forgetForeground();
        foregroundNotes = activity;
        return true;
    }

    void forgetForeground() {
        foregroundNotes = null;
        invalidateOffer();
        if (cancelAction != null) runNow(cancelAction);
    }

    void invalidate(ActivityId activity) {
        if (foregroundNotes != null && foregroundNotes.equals(activity)) invalidateOffer();
    }

    boolean foregroundAvailable() {
        return current(foregroundNotes);
    }

    void read(Consumer<JSONObject> reply) {
        ActivityId activity = foregroundNotes;
        if (!current(activity) || cancelRead != null || cancelAction != null) {
            reply.accept(new JSONObject());
            return;
        }
        if (lease != null && SystemClock.elapsedRealtime() < lease.expires()) {
            reply.accept(lease.reply());
            return;
        }
        lease = null;
        requestOffer(activity, offer -> {
            if (offer != null) {
                lease = new Lease(activity, UUID.randomUUID().toString(), SystemClock.elapsedRealtime() + LEASE_DURATION_MS, offer);
            }
            reply.accept(lease == null ? new JSONObject() : lease.reply());
        });
    }

    /** Captures the current Notes list fresh for one typed or dictated turn. */
    void describe(Consumer<Description> reply) {
        ActivityId activity = foregroundNotes;
        long generation = foregroundGeneration;
        if (!current(activity) || PasswordSurfaces.visible() || cancelRead != null || cancelAction != null) {
            reply.accept(null);
            return;
        }
        requestOffer(activity, offer -> {
            if (offer == null || generation != foregroundGeneration) {
                reply.accept(null);
                return;
            }
            try {
                reply.accept(new Description(metadata(offer), () -> generation == foregroundGeneration
                    && unlockedOwner() && !PasswordSurfaces.visible()));
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        });
    }

    private void requestOffer(ActivityId activity, Consumer<Offer> reply) {
        CancellationSignal signal = new CancellationSignal();
        Runnable timeout = () -> {
            cancelRead = null;
            signal.cancel();
            reply.accept(null);
        };
        cancelRead = timeout;
        handler.postDelayed(timeout, CALL_TIMEOUT_MS);
        try {
            session.requestDirectActions(activity, signal, context.getMainExecutor(), actions -> {
                if (cancelRead != timeout) return;
                handler.removeCallbacks(timeout);
                cancelRead = null;
                Offer offer = null;
                if (current(activity)) {
                    try {
                        offer = Offer.parse(actions);
                    } catch (RuntimeException malformed) {
                        reply.accept(null);
                        return;
                    }
                }
                reply.accept(offer);
            });
        } catch (RuntimeException unavailable) {
            if (cancelRead == timeout) runNow(timeout);
        }
    }

    void perform(JSONObject input, Consumer<Boolean> reply, Runnable unconfirmed) {
        Lease offered = lease;
        Operation operation = Operation.parse(input);
        if (offered == null || operation == null || !offered.id().equals(operation.lease())
            || SystemClock.elapsedRealtime() >= offered.expires() || !current(offered.activity())) {
            reply.accept(false);
            return;
        }
        lease = null;
        DirectAction action = offered.offer().actions().get(operation.control());
        if (action == null) {
            reply.accept(false);
            return;
        }
        Bundle arguments = new Bundle();
        if (operation.value() != null) arguments.putString("value", operation.value());
        CancellationSignal signal = new CancellationSignal();
        Runnable timeout = () -> {
            cancelAction = null;
            signal.cancel();
            unconfirmed.run();
        };
        cancelAction = timeout;
        handler.postDelayed(timeout, CALL_TIMEOUT_MS);
        try {
            session.performDirectAction(action, arguments, signal, context.getMainExecutor(), result -> {
                if (cancelAction != timeout) return;
                handler.removeCallbacks(timeout);
                cancelAction = null;
                String status;
                try {
                    status = result == null ? null : result.getString("status");
                } catch (RuntimeException malformed) {
                    unconfirmed.run();
                    return;
                }
                if ("applied".equals(status)) reply.accept(true);
                else if ("refused".equals(status)) reply.accept(false);
                else unconfirmed.run();
            });
        } catch (RuntimeException unavailable) {
            if (cancelAction == timeout) runNow(timeout);
        }
    }

    private boolean allowed() {
        if (visibility == null || (session.getUserDisabledShowContext() & VoiceInteractionSession.SHOW_WITH_ASSIST) != 0) return false;
        return unlockedOwner() && AlphaIpcContract.hasCoreSignature(context, NOTES.getPackageName());
    }

    private boolean unlockedOwner() {
        KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
        UserManager users = context.getSystemService(UserManager.class);
        PowerManager power = context.getSystemService(PowerManager.class);
        return power != null && power.isInteractive() && users != null && users.isSystemUser() && users.isUserUnlocked()
            && keyguard != null && !keyguard.isDeviceLocked() && !keyguard.isKeyguardLocked();
    }

    private boolean current(ActivityId activity) {
        return activity != null && activity.equals(foregroundNotes)
            && visibleActivities.size() == 1 && visibleActivities.contains(activity) && allowed();
    }

    private void invalidateOffer() {
        foregroundGeneration += 1;
        lease = null;
        if (cancelRead != null) runNow(cancelRead);
    }

    private void runNow(Runnable completion) {
        handler.removeCallbacks(completion);
        completion.run();
    }

    private final class Visibility implements VoiceInteractionSession.VisibleActivityCallback {
        @Override public void onVisible(VisibleActivityInfo info) {
            if (visibility != this) return;
            ActivityId visible = info.getActivityId();
            visibleActivities.add(visible);
            if (foregroundNotes != null && !foregroundNotes.equals(visible)) forgetForeground();
        }

        @Override public void onInvisible(ActivityId invisible) {
            if (visibility != this) return;
            visibleActivities.remove(invisible);
            if (invisible.equals(foregroundNotes)) forgetForeground();
        }
    }
}
