// spec/app/control/profile.md, "Story: Apply and restore reversible OS profiles while preserving manual edits"
package ai.alphacompute.control;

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
    }
}
