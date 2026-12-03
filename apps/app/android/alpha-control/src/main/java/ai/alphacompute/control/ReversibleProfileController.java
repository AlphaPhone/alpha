// spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
package ai.alphacompute.control;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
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
        NOTIFICATION_SILENCE("notification_silence"),
        SCREEN_TIMEOUT_SECONDS("screen_timeout_seconds"),
        HOME_SHORTCUTS("home_shortcuts"),
        MEDIA_VOLUME("media_volume"),
        AUTO_BRIGHTNESS("auto_brightness");

        public final String wireName;

        SettingKey(String wireName) {
            this.wireName = wireName;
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
                copy.putAll(targetValues);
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
        public final boolean restored;

        public ProfileReceipt(
            String receiptId,
            String profileId,
            long appliedAtMs,
            long expiresAtMs,
            Map<SettingKey, ReceiptEntry> entries,
            boolean restored
        ) {
            this.receiptId = receiptId;
            this.profileId = profileId;
            this.appliedAtMs = appliedAtMs;
            this.expiresAtMs = expiresAtMs;
            Map<SettingKey, ReceiptEntry> copy = new EnumMap<>(SettingKey.class);
            copy.putAll(entries);
            this.entries = Collections.unmodifiableMap(copy);
            this.restored = restored;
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
            return obj;
        }
    }

    /** Result returned by {@link #restore(String)}, detailing restored vs preserved manual edits. */
    public static final class RestoreResult {
        public final boolean ok;
        public final String receiptId;
        public final String profileId;
        public final boolean alreadyRestored;
        public final List<SettingKey> restoredKeys;
        public final List<PreservedManualEdit> preservedManualEdits;

        public RestoreResult(
            boolean ok,
            String receiptId,
            String profileId,
            boolean alreadyRestored,
            List<SettingKey> restoredKeys,
            List<PreservedManualEdit> preservedManualEdits
        ) {
            this.ok = ok;
            this.receiptId = receiptId;
            this.profileId = profileId;
            this.alreadyRestored = alreadyRestored;
            this.restoredKeys = Collections.unmodifiableList(new ArrayList<>(restoredKeys));
            this.preservedManualEdits = Collections.unmodifiableList(new ArrayList<>(preservedManualEdits));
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
            return obj;
        }
    }

    private final SettingStore store;
    private final AtomicInteger nextReceiptSeq = new AtomicInteger(0);
    private final Object lock = new Object();
    private final Map<String, ProfileReceipt> receipts = new LinkedHashMap<>();
    private final Map<String, RestoreResult> restoreHistory = new LinkedHashMap<>();

    /** Create a controller over the supplied OS setting store. */
    public ReversibleProfileController(SettingStore store) {
        if (store == null) {
            throw new IllegalArgumentException("SettingStore is required");
        }
        this.store = store;
    }

    /** Built-in Focus Mode preset (DND priority + notification silence). */
    public static ProfileSpec focusProfile() {
        Map<SettingKey, String> targets = new EnumMap<>(SettingKey.class);
        targets.put(SettingKey.DO_NOT_DISTURB, "priority");
        targets.put(SettingKey.NOTIFICATION_SILENCE, "enabled");
        return new ProfileSpec("focus", "Focus Mode", targets);
    }

    /** Built-in Recording Mode preset (DND alarms-only + silence + extended timeout + recording shortcuts). */
    public static ProfileSpec recordingProfile() {
        Map<SettingKey, String> targets = new EnumMap<>(SettingKey.class);
        targets.put(SettingKey.DO_NOT_DISTURB, "alarms_only");
        targets.put(SettingKey.NOTIFICATION_SILENCE, "enabled");
        targets.put(SettingKey.SCREEN_TIMEOUT_SECONDS, "600");
        targets.put(SettingKey.HOME_SHORTCUTS, "recording_pack");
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

    /** Stage 3 (Apply): Write only changed settings and record an immutable attribution receipt. */
    public ProfileReceipt apply(ProfileSpec spec, long nowMs, long ttlMs) {
        if (spec == null) {
            throw new IllegalArgumentException("ProfileSpec is required");
        }
        long expiresAtMs = ttlMs > 0L ? nowMs + ttlMs : 0L;
        synchronized (lock) {
            Map<SettingKey, ReceiptEntry> entries = new EnumMap<>(SettingKey.class);
            for (Map.Entry<SettingKey, String> target : spec.targetValues.entrySet()) {
                SettingKey key = target.getKey();
                String baseline = store.read(key);
                String desired = target.getValue();
                if (!Objects.equals(baseline, desired) && store.write(key, desired)) {
                    entries.put(key, new ReceiptEntry(key, baseline, desired));
                }
            }
            String receiptId = "profile-" + nextReceiptSeq.incrementAndGet();
            ProfileReceipt receipt = new ProfileReceipt(
                receiptId,
                spec.profileId,
                nowMs,
                expiresAtMs,
                entries,
                false
            );
            receipts.put(receiptId, receipt);
            return receipt;
        }
    }

    /**
     * Stage 4 (Restore): Idempotently restore ONLY values still attributable to {@code receiptId},
     * preserving any manual user edits made mid-profile.
     */
    public RestoreResult restore(String receiptId) {
        if (receiptId == null || receiptId.trim().isEmpty()) {
            return new RestoreResult(false, "", "", false, Collections.emptyList(), Collections.emptyList());
        }
        String id = receiptId.trim();
        synchronized (lock) {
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
            for (ReceiptEntry entry : receipt.entries.values()) {
                String liveValue = store.read(entry.key);
                if (Objects.equals(liveValue, entry.appliedValue)) {
                    if (store.write(entry.key, entry.baselineValue)) {
                        restoredKeys.add(entry.key);
                    }
                } else {
                    preservedEdits.add(new PreservedManualEdit(
                        entry.key,
                        entry.baselineValue,
                        entry.appliedValue,
                        liveValue
                    ));
                }
            }
            ProfileReceipt closed = new ProfileReceipt(
                receipt.receiptId,
                receipt.profileId,
                receipt.appliedAtMs,
                receipt.expiresAtMs,
                receipt.entries,
                true
            );
            receipts.put(id, closed);
            RestoreResult result = new RestoreResult(
                true,
                id,
                receipt.profileId,
                false,
                restoredKeys,
                preservedEdits
            );
            restoreHistory.put(id, result);
            return result;
        }
    }

    /** Automatically restore every active receipt whose expiry timestamp is at or before {@code nowMs}. */
    public List<RestoreResult> restoreExpired(long nowMs) {
        List<String> dueIds = new ArrayList<>();
        synchronized (lock) {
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
            return receipts.get(receiptId);
        }
    }
}
