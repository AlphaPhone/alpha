// spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
package ai.alphacompute.control;

import android.app.NotificationManager;
import android.provider.Settings;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.json.JSONObject;
import org.junit.Test;

/** JUnit tests verifying ReversibleProfileController preview purity, manual edit preservation, idempotency, and expiry. */
public final class ReversibleProfileControllerTest {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    // spec/app/control/profile.md, "Story: Enforce reversible profile invariants"
    @Test
    public void testReadPreviewApplyRestorePreservesManualEditsIdempotently() {
        Map<ReversibleProfileController.SettingKey, String> initial = new EnumMap<>(ReversibleProfileController.SettingKey.class);
        initial.put(ReversibleProfileController.SettingKey.DO_NOT_DISTURB, "off");
        initial.put(ReversibleProfileController.SettingKey.NOTIFICATION_SILENCE, "disabled");
        initial.put(ReversibleProfileController.SettingKey.SCREEN_TIMEOUT_SECONDS, "60");
        initial.put(ReversibleProfileController.SettingKey.HOME_SHORTCUTS, "default_pack");

        ReversibleProfileController.InMemorySettingStore store = new ReversibleProfileController.InMemorySettingStore(initial);
        ReversibleProfileController controller = new ReversibleProfileController(store);

        Map<ReversibleProfileController.SettingKey, String> read = controller.readCurrent(Set.of(
            ReversibleProfileController.SettingKey.DO_NOT_DISTURB,
            ReversibleProfileController.SettingKey.SCREEN_TIMEOUT_SECONDS
        ));
        check("off".equals(read.get(ReversibleProfileController.SettingKey.DO_NOT_DISTURB)), "read returns live DND");
        check("60".equals(read.get(ReversibleProfileController.SettingKey.SCREEN_TIMEOUT_SECONDS)), "read returns live timeout");

        ReversibleProfileController.ProfileSpec recording = ReversibleProfileController.recordingProfile();
        ReversibleProfileController.ProfilePreview preview = controller.preview(recording);
        check(preview.changes.size() == 4, "preview lists all 4 changes for recording profile");
        check(store.snapshot().equals(initial), "preview must NEVER mutate live settings");

        long startMs = 10_000L;
        long ttlMs = 45 * 60_000L;
        ReversibleProfileController.ProfileReceipt receipt = controller.apply(recording, startMs, ttlMs);
        check(!receipt.restored && receipt.entries.size() == 4, "apply emits receipt with 4 attributed entries");
        check("alarms_only".equals(store.read(ReversibleProfileController.SettingKey.DO_NOT_DISTURB)), "DND updated");
        check("600".equals(store.read(ReversibleProfileController.SettingKey.SCREEN_TIMEOUT_SECONDS)), "timeout updated");
        ReversibleProfileController.ProfileReceipt unchanged = controller.apply(recording, startMs, ttlMs);
        check(unchanged.receiptId.isEmpty() && unchanged.entries.isEmpty() && !unchanged.writeDenied(), "unchanged settings earn no receipt");
        check("recording_pack".equals(store.read(ReversibleProfileController.SettingKey.HOME_SHORTCUTS)), "shortcuts updated");

        // Owner manually changes screen timeout to 120s mid-profile!
        store.write(ReversibleProfileController.SettingKey.SCREEN_TIMEOUT_SECONDS, "120");

        ReversibleProfileController.RestoreResult restored = controller.restore(receipt.receiptId);
        check(restored.ok && !restored.alreadyRestored, "first restore succeeds");
        check(restored.restoredKeys.size() == 3, "restores the 3 keys still attributable to profile");
        check(restored.preservedManualEdits.size() == 1, "preserves the 1 manually edited key");
        check(
            restored.preservedManualEdits.get(0).key == ReversibleProfileController.SettingKey.SCREEN_TIMEOUT_SECONDS
                && "120".equals(restored.preservedManualEdits.get(0).currentUserValue),
            "manual edit record captures user's 120s timeout"
        );

        check("off".equals(store.read(ReversibleProfileController.SettingKey.DO_NOT_DISTURB)), "DND restored to baseline");
        check("disabled".equals(store.read(ReversibleProfileController.SettingKey.NOTIFICATION_SILENCE)), "silence restored");
        check("default_pack".equals(store.read(ReversibleProfileController.SettingKey.HOME_SHORTCUTS)), "shortcuts restored");
        check("120".equals(store.read(ReversibleProfileController.SettingKey.SCREEN_TIMEOUT_SECONDS)), "manual 120s timeout preserved!");

        // Owner later edits DND manually; repeating restore MUST be a safe no-op!
        store.write(ReversibleProfileController.SettingKey.DO_NOT_DISTURB, "total_silence");
        ReversibleProfileController.RestoreResult second = controller.restore(receipt.receiptId);
        check(second.ok && second.alreadyRestored, "repeated restore is idempotent");
        check("total_silence".equals(store.read(ReversibleProfileController.SettingKey.DO_NOT_DISTURB)), "idempotent restore never overwrites subsequent edits");
    }

    @Test
    public void testAutoExpiryAndExecutorProfileRouting() throws Exception {
        Map<ReversibleProfileController.SettingKey, String> initial = new EnumMap<>(ReversibleProfileController.SettingKey.class);
        initial.put(ReversibleProfileController.SettingKey.DO_NOT_DISTURB, "off");
        initial.put(ReversibleProfileController.SettingKey.NOTIFICATION_SILENCE, "disabled");
        ReversibleProfileController.InMemorySettingStore store = new ReversibleProfileController.InMemorySettingStore(initial);
        ReversibleProfileController controller = new ReversibleProfileController(store);

        ReversibleProfileController.ProfileReceipt receipt = controller.apply(ReversibleProfileController.focusProfile(), 1_000L, 5_000L);
        check(controller.restoreExpired(5_999L).isEmpty(), "not expired before expiresAtMs");
        List<ReversibleProfileController.RestoreResult> expired = controller.restoreExpired(6_000L);
        check(expired.size() == 1 && expired.get(0).receiptId.equals(receipt.receiptId), "auto-restores at expiresAtMs");
        check("off".equals(store.read(ReversibleProfileController.SettingKey.DO_NOT_DISTURB)), "baseline restored on expiry");

        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(
            null,
            (method, path, body) -> CompletableFuture.completedFuture(
                new AlphaUiControlExecutor.TransportResponse(200, "{}".getBytes(StandardCharsets.UTF_8))
            ),
            null,
            null,
            () -> false,
            0L,
            null,
            null,
            controller
        );
        AlphaUiControlExecutor.StepOutcome preview = executor.executeOperation(
            new JSONObject().put("type", "profile_preview").put("profileId", "focus"),
            0,
            ""
        );
        check("done".equals(preview.outcome) && preview.result.getJSONArray("changes").length() == 2, "executor previews focus profile");

        AlphaUiControlExecutor.StepOutcome applied = executor.executeOperation(
            new JSONObject().put("type", "profile_apply").put("profileId", "focus").put("durationMs", 60_000),
            0,
            ""
        );
        check("done".equals(applied.outcome), "executor applies focus profile");
        String receiptId = applied.result.getString("receiptId");
        store.write(ReversibleProfileController.SettingKey.NOTIFICATION_SILENCE, "custom_vip_only");

        AlphaUiControlExecutor.StepOutcome restored = executor.executeOperation(
            new JSONObject().put("type", "profile_restore").put("receiptId", receiptId),
            0,
            ""
        );
        check("done".equals(restored.outcome), "executor restores focus profile");
        check(restored.result.getJSONArray("restoredKeys").length() == 1, "restored DND only");
        check(restored.result.getJSONArray("preservedManualEdits").length() == 1, "preserved manual notification silence edit");
        check("custom_vip_only".equals(store.read(ReversibleProfileController.SettingKey.NOTIFICATION_SILENCE)), "manual edit intact");

        ReversibleProfileController.SettingStore readOnlyStore = new ReversibleProfileController.SettingStore() {
            @Override
            public String read(ReversibleProfileController.SettingKey key) {
                return "off";
            }

            @Override
            public boolean write(ReversibleProfileController.SettingKey key, String value) {
                return false;
            }
        };
        AlphaUiControlExecutor deniedExecutor = new AlphaUiControlExecutor(
            null,
            null,
            null,
            null,
            () -> true,
            0L,
            null,
            null,
            new ReversibleProfileController(readOnlyStore)
        );
        AlphaUiControlExecutor.StepOutcome denied = deniedExecutor.executeOperation(
            new JSONObject().put("type", "profile_apply").put("profileId", "focus"),
            0,
            ""
        );
        check("refused".equals(denied.outcome), "denied writes refuse instead of reporting done");
        check("PROFILE_WRITE_DENIED".equals(denied.refusalCode), "denied writes report PROFILE_WRITE_DENIED");
        check(denied.result != null && denied.result.getJSONArray("failedKeys").length() == 2, "failedKeys lists both refused keys");
        check(!denied.result.has("receiptId"), "denied writes carry no receipt id");
        AlphaUiControlExecutor.StepOutcome noReceipt = deniedExecutor.executeOperation(
            new JSONObject().put("type", "profile_restore").put("receiptId", "profile-1"),
            0,
            ""
        );
        check("RECEIPT_NOT_FOUND".equals(noReceipt.refusalCode), "denied writes store no restorable receipt");
    }

    @Test
    public void testAndroidSettingStoreMappingHelpersAndFailClosedValidation() {
        boolean rejectedNullContext = false;
        try {
            new ReversibleProfileController.AndroidSettingStore(null);
        } catch (IllegalArgumentException expected) {
            rejectedNullContext = true;
        }
        check(rejectedNullContext, "AndroidSettingStore rejects null Context");

        check("off".equals(ReversibleProfileController.AndroidSettingStore.interruptionFilterToWire(NotificationManager.INTERRUPTION_FILTER_ALL)), "ALL -> off");
        check("priority".equals(ReversibleProfileController.AndroidSettingStore.interruptionFilterToWire(NotificationManager.INTERRUPTION_FILTER_PRIORITY)), "PRIORITY -> priority");
        check("alarms_only".equals(ReversibleProfileController.AndroidSettingStore.interruptionFilterToWire(NotificationManager.INTERRUPTION_FILTER_ALARMS)), "ALARMS -> alarms_only");
        check("total_silence".equals(ReversibleProfileController.AndroidSettingStore.interruptionFilterToWire(NotificationManager.INTERRUPTION_FILTER_NONE)), "NONE -> total_silence");
        check(ReversibleProfileController.AndroidSettingStore.interruptionFilterToWire(NotificationManager.INTERRUPTION_FILTER_UNKNOWN) == null, "UNKNOWN -> null");

        check(ReversibleProfileController.AndroidSettingStore.wireToInterruptionFilter("off") == NotificationManager.INTERRUPTION_FILTER_ALL, "off -> ALL");
        check(ReversibleProfileController.AndroidSettingStore.wireToInterruptionFilter("priority") == NotificationManager.INTERRUPTION_FILTER_PRIORITY, "priority -> PRIORITY");
        check(ReversibleProfileController.AndroidSettingStore.wireToInterruptionFilter("alarms_only") == NotificationManager.INTERRUPTION_FILTER_ALARMS, "alarms_only -> ALARMS");
        check(ReversibleProfileController.AndroidSettingStore.wireToInterruptionFilter("total_silence") == NotificationManager.INTERRUPTION_FILTER_NONE, "total_silence -> NONE");
        check(ReversibleProfileController.AndroidSettingStore.wireToInterruptionFilter("bogus") == -1, "invalid DND fails closed");
        check(ReversibleProfileController.AndroidSettingStore.wireToInterruptionFilter(null) == -1, "null DND fails closed");

        check("7".equals(ReversibleProfileController.AndroidSettingStore.volumeIndexToWire(7, 15)), "valid volume index -> wire");
        check(ReversibleProfileController.AndroidSettingStore.volumeIndexToWire(-1, 15) == null, "negative volume -> null");
        check(ReversibleProfileController.AndroidSettingStore.volumeIndexToWire(16, 15) == null, "above-max volume -> null");
        check(ReversibleProfileController.AndroidSettingStore.wireToVolumeIndex("0", 15) == 0, "0 volume parses");
        check(ReversibleProfileController.AndroidSettingStore.wireToVolumeIndex("15", 15) == 15, "max volume parses");
        check(ReversibleProfileController.AndroidSettingStore.wireToVolumeIndex("16", 15) == -1, "out-of-range volume fails closed");
        check(ReversibleProfileController.AndroidSettingStore.wireToVolumeIndex("-2", 15) == -1, "negative wire volume fails closed");
        check(ReversibleProfileController.AndroidSettingStore.wireToVolumeIndex("loud", 15) == -1, "non-numeric volume fails closed");

        check("60".equals(ReversibleProfileController.AndroidSettingStore.timeoutMsToSecondsWire(60_000)), "60000ms -> 60s");
        check("600".equals(ReversibleProfileController.AndroidSettingStore.timeoutMsToSecondsWire(600_000)), "600000ms -> 600s");
        check(ReversibleProfileController.AndroidSettingStore.timeoutMsToSecondsWire(0) == null, "0ms -> null");
        check(ReversibleProfileController.AndroidSettingStore.timeoutMsToSecondsWire(60_001) == null, "baseline must round-trip exactly");
        check(ReversibleProfileController.AndroidSettingStore.timeoutMsToSecondsWire(Integer.MAX_VALUE) == null, "never replace a timeout that cannot be restored");
        check(ReversibleProfileController.AndroidSettingStore.secondsWireToTimeoutMs("600") == 600_000, "600s -> 600000ms");
        check(ReversibleProfileController.AndroidSettingStore.secondsWireToTimeoutMs("14") == -1, "below-min timeout fails closed");
        check(ReversibleProfileController.AndroidSettingStore.secondsWireToTimeoutMs("9999") == -1, "above-max timeout fails closed");
        check(ReversibleProfileController.AndroidSettingStore.secondsWireToTimeoutMs(null) == -1, "null timeout fails closed");

        check("enabled".equals(ReversibleProfileController.AndroidSettingStore.brightnessModeToWire(Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC)), "AUTOMATIC -> enabled");
        check("disabled".equals(ReversibleProfileController.AndroidSettingStore.brightnessModeToWire(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)), "MANUAL -> disabled");
        check(ReversibleProfileController.AndroidSettingStore.brightnessModeToWire(99) == null, "unknown brightness mode -> null");
        check(ReversibleProfileController.AndroidSettingStore.wireToBrightnessMode("enabled") == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC, "enabled -> AUTOMATIC");
        check(ReversibleProfileController.AndroidSettingStore.wireToBrightnessMode("disabled") == Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL, "disabled -> MANUAL");
        check(ReversibleProfileController.AndroidSettingStore.wireToBrightnessMode("bright") == -1, "invalid brightness mode fails closed");
    }

    @Test
    public void testPartialRestoreFailureRemainsRetryableWithoutOverwritingManualEditsAndTtlClampsOverflow() throws Exception {
        Map<ReversibleProfileController.SettingKey, String> backing = new EnumMap<>(ReversibleProfileController.SettingKey.class);
        backing.put(ReversibleProfileController.SettingKey.DO_NOT_DISTURB, "off");
        backing.put(ReversibleProfileController.SettingKey.NOTIFICATION_SILENCE, "disabled");
        java.util.concurrent.atomic.AtomicBoolean failDndRestore = new java.util.concurrent.atomic.AtomicBoolean(false);
        ReversibleProfileController.SettingStore flakyStore = new ReversibleProfileController.SettingStore() {
            @Override
            public String read(ReversibleProfileController.SettingKey key) {
                return backing.get(key);
            }

            @Override
            public boolean write(ReversibleProfileController.SettingKey key, String value) {
                if (failDndRestore.get() && key == ReversibleProfileController.SettingKey.DO_NOT_DISTURB) {
                    return false;
                }
                backing.put(key, value);
                return true;
            }
        };
        ReversibleProfileController controller = new ReversibleProfileController(flakyStore);

        ReversibleProfileController.ProfileReceipt overflowSafe = controller.apply(
            ReversibleProfileController.focusProfile(),
            10_000L,
            Long.MAX_VALUE
        );
        check(overflowSafe.expiresAtMs == Long.MAX_VALUE, "huge ttl must clamp to Long.MAX_VALUE without overflowing negative");

        failDndRestore.set(true);
        AlphaUiControlExecutor executor = new AlphaUiControlExecutor(null, null, null, null, () -> false, 0L, null, null, controller);
        AlphaUiControlExecutor.StepOutcome partialFail = executor.executeOperation(
            new JSONObject().put("type", "profile_restore").put("receiptId", overflowSafe.receiptId),
            0,
            ""
        );
        check("refused".equals(partialFail.outcome), "partial restore write failure must refuse instead of reporting done");
        check("PROFILE_RESTORE_FAILED".equals(partialFail.refusalCode), "partial restore failure reports PROFILE_RESTORE_FAILED");
        check(partialFail.result != null && partialFail.result.getJSONArray("failedKeys").length() == 1, "failedKeys records failed DND restore");
        check(!controller.getReceipt(overflowSafe.receiptId).restored, "receipt remains open until failed keys restore");
        check("disabled".equals(backing.get(ReversibleProfileController.SettingKey.NOTIFICATION_SILENCE)), "already-restored key wrote baseline");

        backing.put(ReversibleProfileController.SettingKey.NOTIFICATION_SILENCE, "user_manual_choice");
        failDndRestore.set(false);
        AlphaUiControlExecutor.StepOutcome retried = executor.executeOperation(
            new JSONObject().put("type", "profile_restore").put("receiptId", overflowSafe.receiptId),
            0,
            ""
        );
        check("done".equals(retried.outcome), "retry succeeds once permission is restored");
        check("off".equals(backing.get(ReversibleProfileController.SettingKey.DO_NOT_DISTURB)), "retried DND restored to baseline");
        check("user_manual_choice".equals(backing.get(ReversibleProfileController.SettingKey.NOTIFICATION_SILENCE)), "retry never overwrites user edits on previously restored key");
        check(controller.getReceipt(overflowSafe.receiptId).restored, "receipt closes after all remaining keys restore");
    }
}
