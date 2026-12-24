// spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
package ai.alphacompute.control;

import android.app.NotificationManager;
import android.content.Context;
import android.media.AudioManager;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Typed read -&gt; preview -&gt; apply -&gt; restore receipt controller for reversible OS profiles
 * (e.g. Focus or Recording mode).
 *
 * <p>Core safety invariant: restoration writes back a setting's baseline value ONLY if the current
 * live OS value still equals what this profile wrote; any manual edit made by the owner mid-profile
 * is preserved idempotently.
 */
public final class ReversibleProfileController {
    /** Typed OS settings eligible for reversible profile management. */
    public enum SettingKey {
        DO_NOT_DISTURB("dnd_mode"),
        SCREEN_TIMEOUT_SECONDS("screen_timeout_seconds"),
        MEDIA_VOLUME("media_volume"),
        AUTO_BRIGHTNESS("auto_brightness");

        public final String wireName;

        SettingKey(String wireName) {
            this.wireName = wireName;
        }

        /** The word a store reads back after {@code value} is written, or {@code value} itself when no store accepts it. */
        private String canonical(String value) {
            String read = switch (this) {
                case DO_NOT_DISTURB -> AndroidSettingStore.interruptionFilterToWire(AndroidSettingStore.wireToInterruptionFilter(value));
                case SCREEN_TIMEOUT_SECONDS -> AndroidSettingStore.timeoutMsToSecondsWire(AndroidSettingStore.secondsWireToTimeoutMs(value));
                case MEDIA_VOLUME -> AndroidSettingStore.volumeIndexToWire(
                    AndroidSettingStore.wireToVolumeIndex(value, Integer.MAX_VALUE), Integer.MAX_VALUE);
                case AUTO_BRIGHTNESS -> AndroidSettingStore.brightnessModeToWire(AndroidSettingStore.wireToBrightnessMode(value));
            };
            return read == null ? value : read;
        }

        /** Resolve a wire name into a typed {@link SettingKey}, or null if unknown. */
        public static SettingKey fromWireName(String name) {
            if (name == null) return null;
            String trimmed = name.trim();
            for (SettingKey key : values()) {
                if (key.wireName.equals(trimmed) || key.name().equalsIgnoreCase(trimmed)) {
                    return key;
                }
            }
            return null;
        }
    }

    /** Storage seam backing live OS setting reads and writes. */
    public interface SettingStore {
        String read(SettingKey key);
        boolean write(SettingKey key, String value);
    }

    /** Where open receipts outlive the process that applied them. */
    public interface ReceiptStore {
        /** The text last saved, or null. Throws while device storage is locked. */
        String loadReceipts();
        boolean saveReceipts(String receipts);
    }

    /** Deterministic in-memory setting store for unit tests and local dry-runs. */
    public static final class InMemorySettingStore implements SettingStore {
        private final Map<SettingKey, String> values = new EnumMap<>(SettingKey.class);

        public InMemorySettingStore(Map<SettingKey, String> initialValues) {
            if (initialValues != null) {
                values.putAll(initialValues);
            }
        }

        @Override
        public synchronized String read(SettingKey key) {
            return values.get(key);
        }

        @Override
        public synchronized boolean write(SettingKey key, String value) {
            if (key == null) return false;
            if (value == null) {
                values.remove(key);
            } else {
                values.put(key, value);
            }
            return true;
        }

        /** Return a copy of all stored values. */
        public synchronized Map<SettingKey, String> snapshot() {
            return new EnumMap<>(values);
        }
    }

    /**
     * Production Android OS setting store backed by system managers and Alpha-owned preferences.
     *
     * <p>Every privileged or system-level write fails closed ({@code false}) when the required
     * Android permission ({@code isNotificationPolicyAccessGranted()} or {@code Settings.System.canWrite()})
     * is absent or when a value is out of bounds.
     */
    public static final class AndroidSettingStore implements SettingStore, ReceiptStore {
        public static final String PREFS_NAME = "alpha_reversible_profiles";
        private static final String KEY_OPEN_RECEIPTS = "open_receipts";
        static final int MIN_TIMEOUT_SECONDS = 15;
        static final int MAX_TIMEOUT_SECONDS = 3600;

        private final Context context;

        public AndroidSettingStore(Context context) {
            if (context == null) {
                throw new IllegalArgumentException("Context is required");
            }
            Context app = context.getApplicationContext();
            this.context = app != null ? app : context;
        }

        @Override
        public String read(SettingKey key) {
            if (key == null) return null;
            switch (key) {
                case DO_NOT_DISTURB:
                    return readDoNotDisturb();
                case MEDIA_VOLUME:
                    return readMediaVolume();
                case SCREEN_TIMEOUT_SECONDS:
                    return readScreenTimeoutSeconds();
                case AUTO_BRIGHTNESS:
                    return readAutoBrightness();
                default:
                    return null;
            }
        }

        @Override
        public boolean write(SettingKey key, String value) {
            if (key == null) return false;
            switch (key) {
                case DO_NOT_DISTURB:
                    return writeDoNotDisturb(value);
                case MEDIA_VOLUME:
                    return writeMediaVolume(value);
                case SCREEN_TIMEOUT_SECONDS:
                    return writeScreenTimeoutSeconds(value);
                case AUTO_BRIGHTNESS:
                    return writeAutoBrightness(value);
                default:
                    return false;
            }
        }

        private String readDoNotDisturb() {
            try {
                NotificationManager nm = context.getSystemService(NotificationManager.class);
                if (nm == null) return null;
                return interruptionFilterToWire(nm.getCurrentInterruptionFilter());
            } catch (RuntimeException failed) {
                return null;
            }
        }

        private boolean writeDoNotDisturb(String value) {
            int filter = wireToInterruptionFilter(value);
            if (filter < 0) return false;
            try {
                NotificationManager nm = context.getSystemService(NotificationManager.class);
                if (nm == null || !nm.isNotificationPolicyAccessGranted()) return false;
                nm.setInterruptionFilter(filter);
                return true;
            } catch (SecurityException denied) {
                return false;
            } catch (RuntimeException failed) {
                return false;
            }
        }

        private String readMediaVolume() {
            try {
                AudioManager am = context.getSystemService(AudioManager.class);
                if (am == null) return null;
                int maxIndex = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int index = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                return volumeIndexToWire(index, maxIndex);
            } catch (RuntimeException failed) {
                return null;
            }
        }

        private boolean writeMediaVolume(String value) {
            try {
                AudioManager am = context.getSystemService(AudioManager.class);
                if (am == null) return false;
                int maxIndex = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                int target = wireToVolumeIndex(value, maxIndex);
                if (target < 0) return false;
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                return true;
            } catch (SecurityException denied) {
                return false;
            } catch (RuntimeException failed) {
                return false;
            }
        }

        private String readScreenTimeoutSeconds() {
            try {
                int timeoutMs = Settings.System.getInt(
                    context.getContentResolver(),
                    Settings.System.SCREEN_OFF_TIMEOUT,
                    -1
                );
                return timeoutMsToSecondsWire(timeoutMs);
            } catch (RuntimeException failed) {
                return null;
            }
        }

        private boolean writeScreenTimeoutSeconds(String value) {
            int timeoutMs = secondsWireToTimeoutMs(value);
            if (timeoutMs <= 0) return false;
            try {
                if (!Settings.System.canWrite(context)) return false;
                return Settings.System.putInt(
                    context.getContentResolver(),
                    Settings.System.SCREEN_OFF_TIMEOUT,
                    timeoutMs
                );
            } catch (SecurityException denied) {
                return false;
            } catch (RuntimeException failed) {
                return false;
            }
        }

        private String readAutoBrightness() {
            try {
                int mode = Settings.System.getInt(
                    context.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    -1
                );
                return brightnessModeToWire(mode);
            } catch (RuntimeException failed) {
                return null;
            }
        }

        private boolean writeAutoBrightness(String value) {
            int mode = wireToBrightnessMode(value);
            if (mode < 0) return false;
            try {
                if (!Settings.System.canWrite(context)) return false;
                return Settings.System.putInt(
                    context.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    mode
                );
            } catch (SecurityException denied) {
                return false;
            } catch (RuntimeException failed) {
                return false;
            }
        }

        @Override
        public String loadReceipts() {
            return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_OPEN_RECEIPTS, null);
        }

        @Override
        public boolean saveReceipts(String receipts) {
            try {
                return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putString(KEY_OPEN_RECEIPTS, receipts).commit();
            } catch (RuntimeException failed) {
                return false;
            }
        }

        /** Convert Android {@link NotificationManager} interruption filter constant to wire string. */
        static String interruptionFilterToWire(int filter) {
            switch (filter) {
                case NotificationManager.INTERRUPTION_FILTER_ALL:
                    return "off";
                case NotificationManager.INTERRUPTION_FILTER_PRIORITY:
                    return "priority";
                case NotificationManager.INTERRUPTION_FILTER_NONE:
                    return "total_silence";
                case NotificationManager.INTERRUPTION_FILTER_ALARMS:
                    return "alarms_only";
                default:
                    return null;
            }
        }

        /** Convert wire string to Android {@link NotificationManager} interruption filter, or -1 if invalid. */
        static int wireToInterruptionFilter(String value) {
            if (value == null) return -1;
            switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "off":
                case "all":
                    return NotificationManager.INTERRUPTION_FILTER_ALL;
                case "priority":
                    return NotificationManager.INTERRUPTION_FILTER_PRIORITY;
                case "total_silence":
                case "none":
                    return NotificationManager.INTERRUPTION_FILTER_NONE;
                case "alarms_only":
                case "alarms":
                    return NotificationManager.INTERRUPTION_FILTER_ALARMS;
                default:
                    return -1;
            }
        }

        /** Convert stream music volume index to exact wire integer string, or null if out of range. */
        static String volumeIndexToWire(int index, int maxIndex) {
            if (index < 0 || maxIndex < 0 || index > maxIndex) return null;
            return String.valueOf(index);
        }

        /** Parse wire volume string into a bounded Android stream music index, or -1 if invalid. */
        static int wireToVolumeIndex(String value, int maxIndex) {
            if (value == null || maxIndex < 0) return -1;
            try {
                int parsed = Integer.parseInt(value.trim());
                return (parsed >= 0 && parsed <= maxIndex) ? parsed : -1;
            } catch (NumberFormatException bad) {
                return -1;
            }
        }

        /** Convert {@link Settings.System#SCREEN_OFF_TIMEOUT} milliseconds to wire seconds string. */
        static String timeoutMsToSecondsWire(int timeoutMs) {
            if (timeoutMs <= 0) return null;
            String seconds = String.valueOf(timeoutMs / 1000);
            return secondsWireToTimeoutMs(seconds) == timeoutMs ? seconds : null;
        }

        /** Parse wire seconds string to bounded {@link Settings.System#SCREEN_OFF_TIMEOUT} milliseconds, or -1. */
        static int secondsWireToTimeoutMs(String value) {
            if (value == null) return -1;
            try {
                int seconds = Integer.parseInt(value.trim());
                if (seconds < MIN_TIMEOUT_SECONDS || seconds > MAX_TIMEOUT_SECONDS) return -1;
                return seconds * 1000;
            } catch (NumberFormatException bad) {
                return -1;
            }
        }

        /** Convert {@link Settings.System#SCREEN_BRIGHTNESS_MODE} constant to wire string. */
        static String brightnessModeToWire(int mode) {
            if (mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC) return "enabled";
            if (mode == Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL) return "disabled";
            return null;
        }

        /** Convert wire string to {@link Settings.System#SCREEN_BRIGHTNESS_MODE}, or -1 if invalid. */
        static int wireToBrightnessMode(String value) {
            if (value == null) return -1;
            switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "enabled":
                case "auto":
                case "true":
                case "on":
                    return Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
                case "disabled":
                case "manual":
                case "false":
                case "off":
                    return Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL;
                default:
                    return -1;
            }
        }
    }

    /** Named reversible OS profile target specification. */
    public static final class ProfileSpec {
        public final String profileId;
        public final String displayName;
        public final Map<SettingKey, String> targetValues;

        public ProfileSpec(String profileId, String displayName, Map<SettingKey, String> targetValues) {
            if (profileId == null || profileId.trim().isEmpty()) {
                throw new IllegalArgumentException("profileId is required");
            }
            this.profileId = profileId.trim();
            this.displayName = displayName == null ? this.profileId : displayName.trim();
            Map<SettingKey, String> copy = new EnumMap<>(SettingKey.class);
            if (targetValues != null) {
                targetValues.forEach((key, value) -> copy.put(key, key.canonical(value)));
            }
            this.targetValues = Collections.unmodifiableMap(copy);
        }
    }

    /** Single proposed change computed by {@link #preview(ProfileSpec)}. */
    public static final class SettingChange {
        public final SettingKey key;
        public final String beforeValue;
        public final String targetValue;

        public SettingChange(SettingKey key, String beforeValue, String targetValue) {
            this.key = key;
            this.beforeValue = beforeValue;
            this.targetValue = targetValue;
        }
    }

    /** Pure dry-run preview describing exact OS changes before applying a profile. */
    public static final class ProfilePreview {
        public final String profileId;
        public final String displayName;
        public final List<SettingChange> changes;
        public final List<SettingKey> unchangedKeys;

        public ProfilePreview(
            String profileId,
            String displayName,
            List<SettingChange> changes,
            List<SettingKey> unchangedKeys
        ) {
            this.profileId = profileId;
            this.displayName = displayName;
            this.changes = Collections.unmodifiableList(new ArrayList<>(changes));
            this.unchangedKeys = Collections.unmodifiableList(new ArrayList<>(unchangedKeys));
        }

        /** Convert preview into JSON for agent/UI display. */
        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("profileId", profileId);
            obj.put("displayName", displayName);
            JSONArray changeArr = new JSONArray();
            for (SettingChange change : changes) {
                JSONObject item = new JSONObject();
                item.put("key", change.key.wireName);
                item.put("before", change.beforeValue == null ? JSONObject.NULL : change.beforeValue);
                item.put("target", change.targetValue == null ? JSONObject.NULL : change.targetValue);
                changeArr.put(item);
            }
            obj.put("changes", changeArr);
            JSONArray unchangedArr = new JSONArray();
            for (SettingKey key : unchangedKeys) {
                unchangedArr.put(key.wireName);
            }
            obj.put("unchanged", unchangedArr);
            return obj;
        }
    }

    /** Per-key attribution record stored inside an applied profile receipt. */
    public static final class ReceiptEntry {
        public final SettingKey key;
        public final String baselineValue;
        public final String appliedValue;

        public ReceiptEntry(SettingKey key, String baselineValue, String appliedValue) {
            this.key = key;
            this.baselineValue = baselineValue;
            this.appliedValue = appliedValue;
        }
    }

    /** Record of a manual user edit that was preserved untouched during restore. */
    public static final class PreservedManualEdit {
        public final SettingKey key;
        public final String baselineValue;
        public final String profileAppliedValue;
        public final String currentUserValue;

        public PreservedManualEdit(
            SettingKey key,
            String baselineValue,
            String profileAppliedValue,
            String currentUserValue
        ) {
            this.key = key;
            this.baselineValue = baselineValue;
            this.profileAppliedValue = profileAppliedValue;
            this.currentUserValue = currentUserValue;
        }
    }

    /** Immutable receipt emitted when a profile is applied. */
    public static final class ProfileReceipt {
        public final String receiptId;
        public final String profileId;
        public final long appliedAtMs;
        public final long expiresAtMs;
        public final Map<SettingKey, ReceiptEntry> entries;
        public final List<SettingKey> failedKeys;
        public final boolean restored;

        public ProfileReceipt(
            String receiptId,
            String profileId,
            long appliedAtMs,
            long expiresAtMs,
            Map<SettingKey, ReceiptEntry> entries,
            List<SettingKey> failedKeys,
            boolean restored
        ) {
            this.receiptId = receiptId;
            this.profileId = profileId;
            this.appliedAtMs = appliedAtMs;
            this.expiresAtMs = expiresAtMs;
            Map<SettingKey, ReceiptEntry> copy = new EnumMap<>(SettingKey.class);
            copy.putAll(entries);
            this.entries = Collections.unmodifiableMap(copy);
            this.failedKeys = Collections.unmodifiableList(new ArrayList<>(failedKeys));
            this.restored = restored;
        }

        /** True when every write the profile needed was denied, so no receipt was stored. */
        public boolean writeDenied() {
            return entries.isEmpty() && !failedKeys.isEmpty();
        }

        /** Convert receipt to JSON for the resident agent. */
        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("receiptId", receiptId);
            obj.put("profileId", profileId);
            obj.put("appliedAtMs", appliedAtMs);
            obj.put("expiresAtMs", expiresAtMs);
            obj.put("restored", restored);
            JSONArray applied = new JSONArray();
            for (ReceiptEntry entry : entries.values()) {
                JSONObject row = new JSONObject();
                row.put("key", entry.key.wireName);
                row.put("baseline", entry.baselineValue == null ? JSONObject.NULL : entry.baselineValue);
                row.put("applied", entry.appliedValue == null ? JSONObject.NULL : entry.appliedValue);
                applied.put(row);
            }
            obj.put("entries", applied);
            JSONArray failed = new JSONArray();
            for (SettingKey key : failedKeys) {
                failed.put(key.wireName);
            }
            obj.put("failedKeys", failed);
            return obj;
        }

        private static ProfileReceipt fromJson(JSONObject obj) throws JSONException {
            Map<SettingKey, ReceiptEntry> entries = new EnumMap<>(SettingKey.class);
            JSONArray applied = obj.getJSONArray("entries");
            for (int i = 0; i < applied.length(); i++) {
                JSONObject row = applied.getJSONObject(i);
                SettingKey key = SettingKey.fromWireName(row.getString("key"));
                if (key != null) entries.put(key, new ReceiptEntry(key, row.getString("baseline"), row.getString("applied")));
            }
            List<SettingKey> failedKeys = new ArrayList<>();
            JSONArray failed = obj.getJSONArray("failedKeys");
            for (int i = 0; i < failed.length(); i++) {
                SettingKey key = SettingKey.fromWireName(failed.getString(i));
                if (key != null) failedKeys.add(key);
            }
            return new ProfileReceipt(
                obj.getString("receiptId"),
                obj.getString("profileId"),
                obj.getLong("appliedAtMs"),
                obj.getLong("expiresAtMs"),
                entries,
                failedKeys,
                false
            );
        }
    }

    /** Result returned by {@link #restore(String)}, detailing restored, failed, and preserved manual edits. */
    public static final class RestoreResult {
        public final boolean ok;
        public final String receiptId;
        public final String profileId;
        public final boolean alreadyRestored;
        public final List<SettingKey> restoredKeys;
        public final List<PreservedManualEdit> preservedManualEdits;
        public final List<SettingKey> failedKeys;

        public RestoreResult(
            boolean ok,
            String receiptId,
            String profileId,
            boolean alreadyRestored,
            List<SettingKey> restoredKeys,
            List<PreservedManualEdit> preservedManualEdits
        ) {
            this(ok, receiptId, profileId, alreadyRestored, restoredKeys, preservedManualEdits, Collections.emptyList());
        }

        public RestoreResult(
            boolean ok,
            String receiptId,
            String profileId,
            boolean alreadyRestored,
            List<SettingKey> restoredKeys,
            List<PreservedManualEdit> preservedManualEdits,
            List<SettingKey> failedKeys
        ) {
            this.ok = ok;
            this.receiptId = receiptId;
            this.profileId = profileId;
            this.alreadyRestored = alreadyRestored;
            this.restoredKeys = Collections.unmodifiableList(new ArrayList<>(restoredKeys));
            this.preservedManualEdits = Collections.unmodifiableList(new ArrayList<>(preservedManualEdits));
            this.failedKeys = failedKeys == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(failedKeys));
        }

        /** Convert restore outcome into JSON for receipts and audit logs. */
        public JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("ok", ok);
            obj.put("receiptId", receiptId);
            obj.put("profileId", profileId);
            obj.put("alreadyRestored", alreadyRestored);
            JSONArray restored = new JSONArray();
            for (SettingKey key : restoredKeys) {
                restored.put(key.wireName);
            }
            obj.put("restoredKeys", restored);
            JSONArray preserved = new JSONArray();
            for (PreservedManualEdit edit : preservedManualEdits) {
                JSONObject item = new JSONObject();
                item.put("key", edit.key.wireName);
                item.put("baseline", edit.baselineValue == null ? JSONObject.NULL : edit.baselineValue);
                item.put("profileApplied", edit.profileAppliedValue == null ? JSONObject.NULL : edit.profileAppliedValue);
                item.put("currentUserValue", edit.currentUserValue == null ? JSONObject.NULL : edit.currentUserValue);
                preserved.put(item);
            }
            obj.put("preservedManualEdits", preserved);
            JSONArray failed = new JSONArray();
            for (SettingKey key : failedKeys) {
                failed.put(key.wireName);
            }
            obj.put("failedKeys", failed);
            return obj;
        }
    }

    private final SettingStore store;
    private final ReceiptStore receiptStore;
    private int lastReceiptSeq;
    private boolean receiptsLoaded;
    private final Object lock = new Object();
    private final Map<String, ProfileReceipt> receipts = new LinkedHashMap<>();
    private final Map<String, RestoreResult> restoreHistory = new LinkedHashMap<>();

    /** Create a controller over the supplied OS setting store, whose receipts last as long as the controller. */
    public ReversibleProfileController(SettingStore store) {
        this(store, null);
    }

    /** Create a controller whose open receipts, and the numbering of receipts, are kept in {@code receiptStore}. */
    public ReversibleProfileController(SettingStore store, ReceiptStore receiptStore) {
        if (store == null) {
            throw new IllegalArgumentException("SettingStore is required");
        }
        this.store = store;
        this.receiptStore = receiptStore;
    }

    private void loadReceipts() {
        if (receiptsLoaded || receiptStore == null) return;
        try {
            String text = receiptStore.loadReceipts();
            receiptsLoaded = true;
            if (text == null) return;
            JSONObject saved = new JSONObject(text);
            lastReceiptSeq = saved.getInt("lastReceiptSeq");
            JSONArray open = saved.getJSONArray("open");
            for (int i = 0; i < open.length(); i++) {
                ProfileReceipt receipt = ProfileReceipt.fromJson(open.getJSONObject(i));
                receipts.put(receipt.receiptId, receipt);
            }
        } catch (JSONException | RuntimeException unavailable) {
            return;
        }
    }

    private boolean saveReceipts() {
        if (receiptStore == null) return true;
        if (!receiptsLoaded) return false;
        try {
            JSONArray open = new JSONArray();
            for (ProfileReceipt receipt : receipts.values()) {
                if (!receipt.restored) open.put(receipt.toJson());
            }
            return receiptStore.saveReceipts(
                new JSONObject().put("lastReceiptSeq", lastReceiptSeq).put("open", open).toString());
        } catch (JSONException impossible) {
            return false;
        }
    }

    /** The profile that is applied and not yet fully restored, or null. */
    public ProfileReceipt activeReceipt() {
        synchronized (lock) {
            loadReceipts();
            for (ProfileReceipt receipt : receipts.values()) {
                if (!receipt.restored) return receipt;
            }
            return null;
        }
    }

    /** Built-in Focus Mode preset (DND priority). */
    public static ProfileSpec focusProfile() {
        Map<SettingKey, String> targets = new EnumMap<>(SettingKey.class);
        targets.put(SettingKey.DO_NOT_DISTURB, "priority");
        return new ProfileSpec("focus", "Focus Mode", targets);
    }

    /** Built-in Recording Mode preset (DND alarms-only + extended timeout). */
    public static ProfileSpec recordingProfile() {
        Map<SettingKey, String> targets = new EnumMap<>(SettingKey.class);
        targets.put(SettingKey.DO_NOT_DISTURB, "alarms_only");
        targets.put(SettingKey.SCREEN_TIMEOUT_SECONDS, "600");
        return new ProfileSpec("recording", "Recording Mode", targets);
    }

    /** Resolve a built-in profile preset by id ("focus" or "recording"), or null if unknown. */
    public static ProfileSpec builtInProfile(String profileId) {
        if (profileId == null) return null;
        switch (profileId.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "focus":
                return focusProfile();
            case "recording":
                return recordingProfile();
            default:
                return null;
        }
    }

    /** Stage 1 (Read): Read current live values for the requested keys without mutating anything. */
    public Map<SettingKey, String> readCurrent(Set<SettingKey> keys) {
        Map<SettingKey, String> snapshot = new EnumMap<>(SettingKey.class);
        if (keys == null) return Collections.unmodifiableMap(snapshot);
        synchronized (lock) {
            for (SettingKey key : keys) {
                snapshot.put(key, store.read(key));
            }
        }
        return Collections.unmodifiableMap(snapshot);
    }

    /** Stage 2 (Preview): Compute exact diff against live OS state with zero mutations. */
    public ProfilePreview preview(ProfileSpec spec) {
        if (spec == null) {
            throw new IllegalArgumentException("ProfileSpec is required");
        }
        List<SettingChange> changes = new ArrayList<>();
        List<SettingKey> unchanged = new ArrayList<>();
        synchronized (lock) {
            for (Map.Entry<SettingKey, String> entry : spec.targetValues.entrySet()) {
                String live = store.read(entry.getKey());
                String target = entry.getValue();
                if (Objects.equals(live, target)) {
                    unchanged.add(entry.getKey());
                } else {
                    changes.add(new SettingChange(entry.getKey(), live, target));
                }
            }
        }
        return new ProfilePreview(spec.profileId, spec.displayName, changes, unchanged);
    }

    /**
     * Stage 3 (Apply): Write only changed settings and record an immutable attribution receipt.
     * Only a setting actually changed by this profile earns a receipt. Returns null, changing nothing,
     * while another profile is still applied.
     */
    // spec/app/control/profile.md, "Applying a profile records the baseline and profile-written target for each changed setting"
    public ProfileReceipt apply(ProfileSpec spec, long nowMs, long ttlMs) {
        if (spec == null) {
            throw new IllegalArgumentException("ProfileSpec is required");
        }
        long expiresAtMs = ttlMs > 0L
            ? (nowMs > 0L && ttlMs > Long.MAX_VALUE - nowMs ? Long.MAX_VALUE : nowMs + ttlMs)
            : 0L;
        synchronized (lock) {
            if (activeReceipt() != null) return null;
            Map<SettingKey, ReceiptEntry> planned = new EnumMap<>(SettingKey.class);
            List<SettingKey> failedKeys = new ArrayList<>();
            for (Map.Entry<SettingKey, String> target : spec.targetValues.entrySet()) {
                SettingKey key = target.getKey();
                String baseline = store.read(key);
                String desired = target.getValue();
                if (Objects.equals(baseline, desired)) continue;
                if (baseline == null || desired == null) {
                    failedKeys.add(key);
                } else {
                    planned.put(key, new ReceiptEntry(key, baseline, desired));
                }
            }
            if (planned.isEmpty()) {
                return new ProfileReceipt("", spec.profileId, nowMs, expiresAtMs, planned, failedKeys, false);
            }
            String receiptId = "profile-" + ++lastReceiptSeq;
            receipts.put(receiptId, new ProfileReceipt(
                receiptId, spec.profileId, nowMs, expiresAtMs, planned, failedKeys, false));
            boolean recorded = saveReceipts();
            Map<SettingKey, ReceiptEntry> entries = new EnumMap<>(SettingKey.class);
            for (ReceiptEntry entry : planned.values()) {
                if (recorded && store.write(entry.key, entry.appliedValue)) {
                    entries.put(entry.key, entry);
                } else {
                    failedKeys.add(entry.key);
                }
            }
            if (entries.isEmpty()) {
                receipts.remove(receiptId);
                saveReceipts();
                return new ProfileReceipt("", spec.profileId, nowMs, expiresAtMs, entries, failedKeys, false);
            }
            ProfileReceipt receipt = new ProfileReceipt(
                receiptId,
                spec.profileId,
                nowMs,
                expiresAtMs,
                entries,
                failedKeys,
                false
            );
            receipts.put(receiptId, receipt);
            saveReceipts();
            return receipt;
        }
    }

    /**
     * Stage 4 (Restore): Idempotently restore ONLY values still attributable to {@code receiptId},
     * preserving any manual user edits made mid-profile.
     */
    // spec/app/control/profile.md, "Story: Enforce reversible profile invariants"
    public RestoreResult restore(String receiptId) {
        if (receiptId == null || receiptId.trim().isEmpty()) {
            return new RestoreResult(false, "", "", false, Collections.emptyList(), Collections.emptyList());
        }
        String id = receiptId.trim();
        synchronized (lock) {
            loadReceipts();
            ProfileReceipt receipt = receipts.get(id);
            if (receipt == null) {
                return new RestoreResult(false, id, "", false, Collections.emptyList(), Collections.emptyList());
            }
            RestoreResult previous = restoreHistory.get(id);
            if (receipt.restored && previous != null) {
                return new RestoreResult(
                    true,
                    id,
                    receipt.profileId,
                    true,
                    previous.restoredKeys,
                    previous.preservedManualEdits
                );
            }
            List<SettingKey> restoredKeys = new ArrayList<>();
            List<PreservedManualEdit> preservedEdits = new ArrayList<>();
            List<SettingKey> failedRestoreKeys = new ArrayList<>();
            Map<SettingKey, ReceiptEntry> remainingEntries = new EnumMap<>(SettingKey.class);
            for (ReceiptEntry entry : receipt.entries.values()) {
                String liveValue = store.read(entry.key);
                if (liveValue != null && !Objects.equals(liveValue, entry.appliedValue)) {
                    preservedEdits.add(new PreservedManualEdit(
                        entry.key,
                        entry.baselineValue,
                        entry.appliedValue,
                        liveValue
                    ));
                } else if (liveValue != null && store.write(entry.key, entry.baselineValue)) {
                    restoredKeys.add(entry.key);
                } else {
                    failedRestoreKeys.add(entry.key);
                    remainingEntries.put(entry.key, entry);
                }
            }
            if (!failedRestoreKeys.isEmpty()) {
                ProfileReceipt partial = new ProfileReceipt(
                    receipt.receiptId,
                    receipt.profileId,
                    receipt.appliedAtMs,
                    receipt.expiresAtMs,
                    remainingEntries,
                    receipt.failedKeys,
                    false
                );
                receipts.put(id, partial);
                saveReceipts();
                return new RestoreResult(
                    false,
                    id,
                    receipt.profileId,
                    false,
                    restoredKeys,
                    preservedEdits,
                    failedRestoreKeys
                );
            }
            ProfileReceipt closed = new ProfileReceipt(
                receipt.receiptId,
                receipt.profileId,
                receipt.appliedAtMs,
                receipt.expiresAtMs,
                receipt.entries,
                receipt.failedKeys,
                true
            );
            receipts.put(id, closed);
            saveReceipts();
            RestoreResult result = new RestoreResult(
                true,
                id,
                receipt.profileId,
                false,
                restoredKeys,
                preservedEdits,
                Collections.emptyList()
            );
            restoreHistory.put(id, result);
            return result;
        }
    }

    /** Automatically restore every active receipt whose expiry timestamp is at or before {@code nowMs}. */
    public List<RestoreResult> restoreExpired(long nowMs) {
        List<String> dueIds = new ArrayList<>();
        synchronized (lock) {
            loadReceipts();
            for (ProfileReceipt receipt : receipts.values()) {
                if (!receipt.restored && receipt.expiresAtMs > 0L && nowMs >= receipt.expiresAtMs) {
                    dueIds.add(receipt.receiptId);
                }
            }
        }
        List<RestoreResult> results = new ArrayList<>();
        for (String id : dueIds) {
            results.add(restore(id));
        }
        return results;
    }

    /** Retrieve a stored receipt by id, or null if absent. */
    public ProfileReceipt getReceipt(String receiptId) {
        synchronized (lock) {
            loadReceipts();
            return receipts.get(receiptId);
        }
    }
}
