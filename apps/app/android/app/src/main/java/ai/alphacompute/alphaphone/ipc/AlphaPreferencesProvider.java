package ai.alphacompute.alphaphone.ipc;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaLocalPiiChoice;
import ai.alphacompute.alphaphone.overlay.AlphaControlActivity;
import ai.alphacompute.alphaphone.overlay.AlphaControlUpgrade;
import ai.alphacompute.alphaphone.overlay.AlphaOverlayReset;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.alphacompute.localllm.AlphaLocalLlmCatalog;
import ai.alphacompute.localllm.AlphaLocalModelManager;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Signature-protected ContentProvider synchronizing allowlisted non-secret preferences across AlphaCore and thin apps. */
public final class AlphaPreferencesProvider extends ContentProvider {
    private static final String TAG = "AlphaPreferencesProvider";
    private static final String PREFS_NAME = "alpha-shared-preferences";
    private static final String APPEARANCE_PREFS = "alpha-appearance";
    private static final String TEXT_SCALE_INT_KEY = "text-scale-percent";
    private static final Set<String> LAUNCHER_TEXT_SIZES = Set.of("75", "100", "115", "130", "150");
    private static final int MAX_PREF_VALUE_BYTES = 16_384;
    private static final Object WRITE_LOCK = new Object();
    private static final Map<String, String> unconfirmedWrites = new HashMap<>();

    private volatile AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

    @Override public boolean onCreate() {
        policy = AlphaSuitePolicyLoader.load(getContext());
        return true;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        Context context = getContext();
        if (context == null) return null;
        String callingPkg = resolveAuthorizedCaller(context);
        if (callingPkg == null) {
            throw new SecurityException("Unauthorized AlphaPreferences caller UID " + Binder.getCallingUid());
        }
        boolean privacy = AlphaIpcContract.LOCAL_PII_READ.equals(method) || AlphaIpcContract.LOCAL_PII_CHOOSE.equals(method);
        boolean controlUpgrade = AlphaIpcContract.CONTROL_UPGRADE_READ.equals(method)
            || AlphaIpcContract.CONTROL_UPGRADE_CONFIRM.equals(method);
        boolean controlActivity = AlphaIpcContract.CONTROL_ACTIVITY_READ.equals(method)
            || AlphaIpcContract.CONTROL_ACTIVITY_DECIDE.equals(method);
        boolean controls = controlUpgrade || controlActivity;
        if (controls || privacy || AlphaOverlayReset.PREPARE.equals(method) || AlphaOverlayReset.CONFIRM.equals(method)) {
            if (!"ai.alphacompute.os.settings".equals(callingPkg) || !callingPkg.equals(getCallingPackage())
                || !Binder.getCallingUserHandle().equals(Process.myUserHandle())) {
                throw new SecurityException("This operation requires Alpha Settings");
            }
            if (controls) {
                String[] names = context.getPackageManager().getPackagesForUid(Binder.getCallingUid());
                if (names == null || names.length != 1 || !callingPkg.equals(names[0]) || arg != null) return null;
            }
            String token = extras == null ? null : extras.getString("token");
            long identity = Binder.clearCallingIdentity();
            try {
                if (controlUpgrade) return AlphaControlUpgrade.request(context, method, extras);
                if (controlActivity) return AlphaControlActivity.request(context, method, extras);
                if (privacy && !ai.alphacompute.alphaphone.BuildConfig.ALPHA_CORE_HEADLESS) return null;
                if (privacy) return AlphaLocalPiiChoice.offline(context, AlphaIpcContract.LOCAL_PII_CHOOSE.equals(method), extras);
                return AlphaOverlayReset.request(context, method, token);
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }
        Log.i(TAG, "call caller=" + callingPkg + " method=" + (method == null ? "" : method) + " key=" + (arg == null ? "" : arg));
        SharedPreferences store = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return switch (method == null ? "" : method) {
            case AlphaIpcContract.PREF_METHOD_GET -> handleGet(context, store, arg);
            case AlphaIpcContract.PREF_METHOD_SET -> handleSet(context, store, callingPkg, arg, extras);
            case AlphaIpcContract.PREF_METHOD_REMOVE -> handleRemove(context, store, callingPkg, arg);
            case AlphaIpcContract.PREF_METHOD_SNAPSHOT -> handleSnapshot(context, store);
            default -> throw new IllegalArgumentException("Unsupported AlphaPreferences method: " + method);
        };
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override public String getType(Uri uri) {
        return null;
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Use ContentResolver.call for AlphaPreferencesProvider");
    }

    @Override public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Use ContentResolver.call for AlphaPreferencesProvider");
    }

    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Use ContentResolver.call for AlphaPreferencesProvider");
    }

    private Bundle handleGet(Context context, SharedPreferences store, String key) {
        if (!AlphaIpcContract.isReadablePreferenceKey(key)) {
            throw new SecurityException("Preference key is not readable: " + key);
        }
        String value = readValue(context, store, key);
        Bundle reply = new Bundle();
        reply.putBoolean(AlphaIpcContract.PREF_RESULT_FOUND, value != null);
        if (value != null) {
            reply.putString(AlphaIpcContract.PREF_ARG_VALUE, value);
        }
        return reply;
    }

    private Bundle handleSet(Context context, SharedPreferences store, String callingPkg, String key, Bundle extras) {
        if (!policy.isSharedPreferenceWriteAllowed(callingPkg, key)) {
            throw new SecurityException("Package " + callingPkg + " may not write shared key " + key);
        }
        String value = extras == null ? null : extras.getString(AlphaIpcContract.PREF_ARG_VALUE);
        if (value == null || value.getBytes(StandardCharsets.UTF_8).length > MAX_PREF_VALUE_BYTES) {
            throw new IllegalArgumentException("Shared preference value is missing or oversized");
        }
        Bundle reply = new Bundle();
        reply.putBoolean(AlphaIpcContract.PREF_RESULT_OK, changePreference(context, store, key, value));
        return reply;
    }

    private Bundle handleRemove(Context context, SharedPreferences store, String callingPkg, String key) {
        if (!policy.isSharedPreferenceWriteAllowed(callingPkg, key)) {
            throw new SecurityException("Package " + callingPkg + " may not remove shared key " + key);
        }
        Bundle reply = new Bundle();
        reply.putBoolean(AlphaIpcContract.PREF_RESULT_OK, changePreference(context, store, key, null));
        return reply;
    }

    private Bundle handleSnapshot(Context context, SharedPreferences store) {
        Bundle values = new Bundle();
        for (String key : AlphaIpcContract.READABLE_PREFERENCE_KEYS) {
            String value = readValue(context, store, key);
            if (value != null) {
                values.putString(key, value);
            }
        }
        Bundle reply = new Bundle();
        reply.putBundle(AlphaIpcContract.PREF_RESULT_SNAPSHOT, values);
        return reply;
    }

    private String readValue(Context context, SharedPreferences store, String key) {
        return readValueInternal(context, store, key);
    }

    /** In-process read helper for AlphaCore's overlay surface. */
    public static String readForCore(Context context, String key) {
        if (context == null || !AlphaIpcContract.isReadablePreferenceKey(key)) return null;
        SharedPreferences store = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return readValueInternal(context, store, key);
    }

    public static boolean hasUnconfirmedChoices() {
        synchronized (WRITE_LOCK) {
            return unconfirmedWrites.containsKey(AlphaIpcContract.KEY_PREFERENCES);
        }
    }

    /** In-process write helper for AlphaCore's overlay surface. */
    public static boolean writeForCore(Context context, String key, String value) {
        if (context == null || !AlphaIpcContract.isSharedPreferenceKey(key) || value == null) return false;
        if (value.getBytes(StandardCharsets.UTF_8).length > MAX_PREF_VALUE_BYTES) return false;
        SharedPreferences store = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return changePreference(context, store, key, value);
    }

    /** In-process remove helper for AlphaCore's overlay surface. */
    public static boolean removeForCore(Context context, String key) {
        if (context == null || !AlphaIpcContract.isSharedPreferenceKey(key)) return false;
        SharedPreferences store = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return changePreference(context, store, key, null);
    }

    private static boolean changePreference(Context context, SharedPreferences store, String key, String value) {
        return changePreference(context, store, key, value, false);
    }

    /** Adopts a value kept by the original launcher only while its native preference is still unclaimed. */
    static boolean importLauncherPreference(Context context, String key, String value) {
        if (value == null || value.length() > MAX_PREF_VALUE_BYTES || value.getBytes(StandardCharsets.UTF_8).length > MAX_PREF_VALUE_BYTES) return false;
        boolean known = switch (key) {
            case AlphaIpcContract.KEY_AI_MODE -> AlphaLocalModelManager.VALID_MODES.contains(value);
            case AlphaIpcContract.KEY_LOCAL_MODEL -> {
                var model = AlphaLocalLlmCatalog.byId(value);
                yield model != null && model.id().equals(value);
            }
            case AlphaIpcContract.KEY_INSTALL -> {
                try {
                    UUID id = UUID.fromString(value);
                    yield id.version() == 4 && id.variant() == 2 && id.toString().equals(value);
                } catch (IllegalArgumentException invalid) {
                    yield false;
                }
            }
            case AlphaIpcContract.KEY_TEXT_SCALE -> LAUNCHER_TEXT_SIZES.contains(value);
            case AlphaIpcContract.KEY_PREFERENCES, AlphaIpcContract.KEY_APPEARANCE -> true;
            default -> false;
        };
        if (!known) return false;
        return changePreference(context, context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE), key, value, true);
    }

    private static String launcherMarker(String key) {
        if (AlphaIpcContract.KEY_LLM_MODE.equals(key) || AlphaIpcContract.KEY_AI_MODE.equals(key)) return "launcher-mode-handled";
        if (AlphaIpcContract.KEY_LOCAL_MODEL.equals(key)) return "launcher-model-handled";
        if (AlphaIpcContract.KEY_INSTALL.equals(key) || AlphaIpcContract.KEY_PREFERENCES.equals(key)
            || AlphaIpcContract.KEY_APPEARANCE.equals(key) || AlphaIpcContract.KEY_TEXT_SCALE.equals(key)) return "launcher-handled." + key;
        return null;
    }

    private static String otherNativeKey(String key) {
        return switch (key) {
            case AlphaIpcContract.KEY_AI_MODE -> AlphaIpcContract.KEY_LLM_MODE;
            case AlphaIpcContract.KEY_PREFERENCES -> AlphaIpcContract.KEY_LEGACY_PREFERENCES;
            case AlphaIpcContract.KEY_APPEARANCE -> AlphaIpcContract.KEY_LEGACY_APPEARANCE;
            default -> key;
        };
    }

    private static boolean changePreference(Context context, SharedPreferences store, String key, String value, boolean fromLauncher) {
        boolean changed;
        synchronized (WRITE_LOCK) {
            String marker = launcherMarker(key);
            if (fromLauncher) {
                String other = otherNativeKey(key);
                if (unconfirmedWrites.containsKey(key) || unconfirmedWrites.containsKey(other)) return false;
                if (store.getBoolean(marker, false) || store.contains(key) || store.contains(other)) return true;
                if (AlphaIpcContract.KEY_TEXT_SCALE.equals(key) && readValueInternal(context, store, key) != null) return true;
            }
            String previous = unconfirmedWrites.getOrDefault(key, store.getString(key, null));
            SharedPreferences.Editor editor = store.edit();
            if (marker != null) editor.putBoolean(marker, true);
            if (!(value == null ? editor.remove(key) : editor.putString(key, value)).commit()) {
                if (fromLauncher) store.edit().remove(key).remove(marker).commit();
                else unconfirmedWrites.put(key, previous);
                return false;
            }
            unconfirmedWrites.remove(key);
            changed = value == null || !Objects.equals(previous, value);
            if (!fromLauncher && AlphaIpcContract.KEY_TEXT_SCALE.equals(key)) {
                if (value == null) {
                    context.getSharedPreferences(APPEARANCE_PREFS, Context.MODE_PRIVATE).edit().remove(TEXT_SCALE_INT_KEY).commit();
                } else {
                    mirrorTextScale(context, value);
                }
            }
        }
        if (changed) {
            context.getContentResolver().notifyChange(AlphaIpcContract.preferenceKeyUri(key), null);
            notifyAgentIfAiPreference(context, key);
        }
        return true;
    }

    private static void notifyAgentIfAiPreference(Context context, String key) {
        if (AlphaIpcContract.KEY_LLM_MODE.equals(key)
            || AlphaIpcContract.KEY_AI_MODE.equals(key)
            || AlphaIpcContract.KEY_LOCAL_MODEL.equals(key)) {
            AlphaAgentService.onAiPreferenceChanged(context);
        }
    }

    /** In-process snapshot helper for AlphaCore's overlay surface. */
    public static Map<String, String> snapshotForCore(Context context) {
        Map<String, String> values = new LinkedHashMap<>();
        if (context == null) return values;
        SharedPreferences store = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        for (String key : AlphaIpcContract.READABLE_PREFERENCE_KEYS) {
            String value = readValueInternal(context, store, key);
            if (value != null) values.put(key, value);
        }
        return values;
    }

    private static String readValueInternal(Context context, SharedPreferences store, String key) {
        String direct;
        synchronized (WRITE_LOCK) {
            direct = store.getString(key, null);
        }
        if (direct != null) return direct;
        if (AlphaIpcContract.KEY_TEXT_SCALE.equals(key)) {
            SharedPreferences appearance = context.getSharedPreferences(APPEARANCE_PREFS, Context.MODE_PRIVATE);
            if (appearance.contains(TEXT_SCALE_INT_KEY)) {
                int percent = appearance.getInt(TEXT_SCALE_INT_KEY, 100);
                if (percent >= 75 && percent <= 150) return Integer.toString(percent);
            }
        }
        return null;
    }

    private static void mirrorTextScale(Context context, String raw) {
        try {
            int parsed = Integer.parseInt(raw.trim());
            if (parsed >= 75 && parsed <= 150) {
                context.getSharedPreferences(APPEARANCE_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(TEXT_SCALE_INT_KEY, parsed)
                    .commit();
            }
        } catch (NumberFormatException ignored) {
        }
    }

    private String resolveAuthorizedCaller(Context context) {
        int callingUid = Binder.getCallingUid();
        if (callingUid == Process.myUid()) {
            return AlphaIpcContract.CORE_PACKAGE;
        }
        return AlphaIpcContract.verifySameSignaturePackage(context, callingUid, policy);
    }
}
