// spec/app/settings/preferences.md, "The size shown is the one the phone says it applied; when it cannot say, Alpha says so and reads the size again"
package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Application;
import android.content.Context;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaPreferencesProviderTest {
    @Test public void aFailedWriteIsNotKeptUntilTheSameValueReachesDisk() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        String key = AlphaIpcContract.KEY_TEXT_SCALE;
        var appearance = app.getSharedPreferences("alpha-appearance", Context.MODE_PRIVATE);
        assertTrue(AlphaPreferencesProvider.writeForCore(app, key, "100"));
        var resolver = shadowOf(app.getContentResolver());
        int initialNotifications = resolver.getNotifiedUris().size();

        Path file = app.getDataDir().toPath().resolve("shared_prefs/alpha-shared-preferences.xml");
        Path previous = file.resolveSibling("original-preferences.xml");
        Path backup = file.resolveSibling(file.getFileName() + ".bak");
        Path blocked = file.resolve("blocked");
        Files.move(file, previous);
        Files.copy(previous, backup);
        Files.createDirectory(file);
        Files.createFile(blocked);
        try {
            assertFalse(AlphaPreferencesProvider.writeForCore(app, key, "120"));
            assertEquals("120", AlphaPreferencesProvider.readForCore(app, key));
            assertFalse(AlphaPreferencesProvider.writeForCore(app, key, "120"));
            assertEquals(100, appearance.getInt("text-scale-percent", 0));
            assertEquals(initialNotifications, resolver.getNotifiedUris().size());
        } finally {
            Files.delete(blocked);
            Files.delete(file);
            Files.delete(backup);
            Files.move(previous, file);
        }

        assertTrue(AlphaPreferencesProvider.writeForCore(app, key, "120"));
        assertTrue(new String(Files.readAllBytes(file), StandardCharsets.UTF_8).contains(">120</string>"));
        assertEquals(120, appearance.getInt("text-scale-percent", 0));
        assertTrue(AlphaPreferencesProvider.writeForCore(app, key, "120"));
        assertEquals(initialNotifications + 1, resolver.getNotifiedUris().size());
    }
}
