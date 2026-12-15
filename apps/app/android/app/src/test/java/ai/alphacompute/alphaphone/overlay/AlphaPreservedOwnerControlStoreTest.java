package ai.alphacompute.alphaphone.overlay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class AlphaPreservedOwnerControlStoreTest {
    @Test public void sharedPreferencesStorePersistsEmptyAndPartialOwnerControlsAndFailsClosedOnCorruption() {
        Context app = RuntimeEnvironment.getApplication();
        var store1 = AlphaHeadlessDeviceActionClient.sharedPreferencesOwnerControlStore(app);
        var store2 = AlphaHeadlessDeviceActionClient.sharedPreferencesOwnerControlStore(app);
        store1.clear("agent-a");

        assertNull(store1.load("agent-a"));

        // Empty set [] is distinct from absent (null) across separate store instances
        assertTrue(store1.save("agent-a", Set.of()));
        assertEquals(Set.of(), store2.load("agent-a"));

        // Preserves only known owner-control capabilities
        assertTrue(store1.save("agent-a", Set.of(
            AlphaHeadlessDeviceActionClient.CAP_NOTES_ORGANIZE_V1,
            "unrelated.cap.v1"
        )));
        assertEquals(Set.of(AlphaHeadlessDeviceActionClient.CAP_NOTES_ORGANIZE_V1), store2.load("agent-a"));

        // Corrupt JSON fails closed to empty set (never null -> never auto-grants)
        app.getSharedPreferences("alpha_device_refresh_owner_controls_v1", Context.MODE_PRIVATE)
            .edit().putString("agent-a", "{corrupt").commit();
        assertEquals(Set.of(), store2.load("agent-a"));

        store1.clear("agent-a");
        assertNull(store2.load("agent-a"));
    }
}
