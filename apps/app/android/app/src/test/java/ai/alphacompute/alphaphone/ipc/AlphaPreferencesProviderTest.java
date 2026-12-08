// spec/app/settings/preferences.md, "The size shown is the one the phone says it applied; when it cannot say, Alpha says so and reads the size again"
package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import ai.alphacompute.alphaphone.UnavailableVoiceBundle;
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
    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void anOlderLauncherChoiceSurvivesAnUpgradeWithoutRestoringAReplacedOrRemovedChoice() {
        Application app = RuntimeEnvironment.getApplication();
        String mode = AlphaIpcContract.KEY_AI_MODE;
        String model = AlphaIpcContract.KEY_LOCAL_MODEL;
        String llm = AlphaIpcContract.KEY_LLM_MODE;
        String selected = "gemma-4-e2b-it-q4";
        assertFalse(AlphaPreferencesProvider.importLauncherPreference(app, mode, "unrecognized"));
        assertFalse(AlphaPreferencesProvider.importLauncherPreference(app, model, " " + selected));
        assertFalse(AlphaPreferencesProvider.importLauncherPreference(app, AlphaIpcContract.KEY_TEXT_SCALE, "120"));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, model, selected));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, mode, "local"));
        assertEquals(selected, AlphaPreferencesProvider.readForCore(app, model));
        assertEquals("local", AlphaPreferencesProvider.readForCore(app, mode));
        assertTrue(AlphaPreferencesProvider.writeForCore(app, mode, "cloud"));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, mode, "local"));
        assertEquals("cloud", AlphaPreferencesProvider.readForCore(app, mode));
        assertTrue(AlphaPreferencesProvider.removeForCore(app, mode));
        assertTrue(AlphaPreferencesProvider.removeForCore(app, model));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, mode, "local"));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, model, selected));
        assertNull(AlphaPreferencesProvider.readForCore(app, mode));
        assertNull(AlphaPreferencesProvider.readForCore(app, model));

        var nativeStore = app.getSharedPreferences("alpha-shared-preferences", Context.MODE_PRIVATE);
        assertTrue(nativeStore.edit().clear().putString(llm, "own-key").commit());
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, mode, "local"));
        assertNull(AlphaPreferencesProvider.readForCore(app, mode));
        assertEquals("own-key", AlphaPreferencesProvider.readForCore(app, llm));
        assertTrue(AlphaPreferencesProvider.removeForCore(app, llm));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, mode, "local"));
        assertNull(AlphaPreferencesProvider.readForCore(app, mode));
    }

    @Test public void keepsTheExistingInstallIdentityAndSettingsOrAdoptsTheLaunchersWhenAbsent() {
        Application app = RuntimeEnvironment.getApplication();
        String install = AlphaIpcContract.KEY_INSTALL;
        String original = "d956c309-223b-4532-bd4f-ddcadbceea6b";
        String established = "fe7dfd05-c928-4ef3-9278-f9fa15d7c302";
        String choices = AlphaIpcContract.KEY_PREFERENCES;
        String optedOut = "{\"askFirst\":true,\"images\":false,\"shares\":[]}";
        assertFalse(AlphaPreferencesProvider.importLauncherPreference(app, install, "invalid"));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, install, original));
        assertEquals(original, AlphaPreferencesProvider.readForCore(app, install));
        assertTrue(AlphaPreferencesProvider.writeForCore(app, install, established));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, install, original));
        assertEquals(established, AlphaPreferencesProvider.readForCore(app, install));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, choices, optedOut));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, choices, "{}"));
        assertEquals(optedOut, AlphaPreferencesProvider.readForCore(app, choices));
        assertTrue(AlphaPreferencesProvider.removeForCore(app, choices));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, choices, optedOut));
        assertNull(AlphaPreferencesProvider.readForCore(app, choices));
    }

    @Test public void adoptsOnlyALauncherTextSizeAndKeepsTheNativeZoomAndOwnerChoices() {
        Application app = RuntimeEnvironment.getApplication();
        String key = AlphaIpcContract.KEY_TEXT_SCALE;
        var shared = app.getSharedPreferences("alpha-shared-preferences", Context.MODE_PRIVATE);
        var appearance = app.getSharedPreferences("alpha-appearance", Context.MODE_PRIVATE);
        String zoom = "text-scale-percent";
        assertFalse(AlphaPreferencesProvider.importLauncherPreference(app, AlphaIpcContract.KEY_VOICE_MODE, "115"));
        for (String invalid : new String[] { "0115", "115.0", " 115", "115%", "120", "", "151" }) {
            assertFalse(AlphaPreferencesProvider.importLauncherPreference(app, key, invalid));
        }
        assertNull(AlphaPreferencesProvider.readForCore(app, key));
        for (String offered : new String[] { "75", "100", "115", "130", "150" }) {
            assertTrue(shared.edit().clear().commit());
            assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, key, offered));
            assertEquals(offered, AlphaPreferencesProvider.readForCore(app, key));
            assertFalse(appearance.contains(zoom));
        }
        assertTrue(AlphaPreferencesProvider.writeForCore(app, key, "150"));
        assertEquals(150, appearance.getInt(zoom, 0));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, key, "115"));
        assertEquals("150", AlphaPreferencesProvider.readForCore(app, key));
        assertTrue(AlphaPreferencesProvider.removeForCore(app, key));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, key, "115"));
        assertNull(AlphaPreferencesProvider.readForCore(app, key));
        assertFalse(appearance.contains(zoom));
        assertTrue(shared.edit().clear().commit());
        for (int nativeScale : new int[] { 100, 120 }) {
            assertTrue(appearance.edit().putInt(zoom, nativeScale).commit());
            assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, key, "115"));
            assertFalse(shared.contains(key));
            assertEquals(Integer.toString(nativeScale), AlphaPreferencesProvider.readForCore(app, key));
        }
    }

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
            assertFalse(AlphaPreferencesProvider.importLauncherPreference(app, AlphaIpcContract.KEY_LOCAL_MODEL, "gemma-4-e2b-it-q4"));
            assertFalse(AlphaPreferencesProvider.importLauncherPreference(app, AlphaIpcContract.KEY_LOCAL_MODEL, "gemma-4-e2b-it-q4"));
            assertFalse(AlphaPreferencesProvider.importLauncherPreference(app, AlphaIpcContract.KEY_AI_MODE, "local"));
            assertNull(AlphaPreferencesProvider.readForCore(app, AlphaIpcContract.KEY_AI_MODE));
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
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, AlphaIpcContract.KEY_LOCAL_MODEL, "gemma-4-e2b-it-q4"));
        assertTrue(new String(Files.readAllBytes(file), StandardCharsets.UTF_8).contains(">gemma-4-e2b-it-q4</string>"));
        assertTrue(AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_LLM_MODE));
        assertTrue(AlphaPreferencesProvider.importLauncherPreference(app, AlphaIpcContract.KEY_AI_MODE, "local"));
        assertNull(AlphaPreferencesProvider.readForCore(app, AlphaIpcContract.KEY_AI_MODE));
    }
}
