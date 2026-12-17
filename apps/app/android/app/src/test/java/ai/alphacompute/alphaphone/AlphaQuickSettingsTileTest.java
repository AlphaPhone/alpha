package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.app.PendingIntent;
import android.content.Intent;
import android.content.res.Resources;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowPendingIntent;
import org.robolectric.shadows.ShadowResources;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * JVM tests for {@link AlphaQuickSettingsTile}: passive non-toggle presentation, unlock gating,
 * Android 14+ immutable PendingIntent launch, pre-14 fallback fail-closed on 14+, and
 * launcher-only manifest registration.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = {
    AlphaQuickSettingsTileTest.RecordingTileServiceShadow.class,
    AlphaQuickSettingsTileTest.CountingTileShadow.class,
    AlphaQuickSettingsTileTest.LauncherStringResourcesShadow.class,
})
public final class AlphaQuickSettingsTileTest {
    private static final String ANDROID_NS = "http://schemas.android.com/apk/res/android";
    private int originalSdkInt;

    @Before
    public void setUp() {
        originalSdkInt = Build.VERSION.SDK_INT;
        CountingTileShadow.reset();
        RecordingTileServiceShadow.reset();
    }

    @After
    public void tearDown() {
        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", originalSdkInt);
        CountingTileShadow.reset();
        RecordingTileServiceShadow.reset();
    }

    @Test
    public void lockedTileStaysInactiveAndWaitsForUnlockBeforeOpeningAssist() {
        AlphaQuickSettingsTile service = Robolectric.buildService(AlphaQuickSettingsTile.class).create().get();
        RecordingTileServiceShadow.locked = true;

        service.onStartListening();
        Tile tile = service.getQsTile();
        assertNotNull(tile);
        assertEquals(1, CountingTileShadow.updates);
        assertEquals(Tile.STATE_INACTIVE, tile.getState());
        assertEquals("Alpha", tile.getLabel().toString());
        assertEquals("Unlock to open", tile.getSubtitle().toString());
        assertEquals("Open Alpha.", tile.getContentDescription().toString());
        assertNotNull(tile.getIcon());
        assertEquals(R.drawable.notification_icon, tile.getIcon().getResId());

        service.onClick();
        assertEquals(0, RecordingTileServiceShadow.launches);
        assertNotNull(RecordingTileServiceShadow.pendingUnlock);

        RecordingTileServiceShadow.locked = false;
        RecordingTileServiceShadow.pendingUnlock.run();
        assertEquals(1, RecordingTileServiceShadow.launches);
        assertNotNull(RecordingTileServiceShadow.lastPending);
        assertNull(RecordingTileServiceShadow.lastPre14Intent);

        ShadowPendingIntent shadowPending = Shadows.shadowOf(RecordingTileServiceShadow.lastPending);
        assertTrue((shadowPending.getFlags() & PendingIntent.FLAG_IMMUTABLE) != 0);
        assertTrue((shadowPending.getFlags() & PendingIntent.FLAG_UPDATE_CURRENT) != 0);
        assertEquals(41, shadowPending.getRequestCode());
        assertEquals(41, AlphaQuickSettingsTile.REQUEST_CODE);

        Intent target = shadowPending.getSavedIntent();
        assertNotNull(target);
        assertEquals(Intent.ACTION_ASSIST, target.getAction());
        assertEquals(AlphaAssistActivity.class.getName(), target.getComponent().getClassName());
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP, target.getFlags());
        assertNull(target.getData());
        assertNull(target.getExtras());
    }

    @Test
    public void unlockedTileOpensImmediatelyAndShowsOpenSubtitle() {
        AlphaQuickSettingsTile service = Robolectric.buildService(AlphaQuickSettingsTile.class).create().get();
        RecordingTileServiceShadow.locked = false;

        service.onClick();
        assertEquals(1, RecordingTileServiceShadow.launches);
        assertNull(RecordingTileServiceShadow.pendingUnlock);
        assertNotNull(RecordingTileServiceShadow.lastPending);

        service.onStartListening();
        Tile tile = service.getQsTile();
        assertNotNull(tile);
        assertEquals(Tile.STATE_INACTIVE, tile.getState());
        assertEquals("Open assistant", tile.getSubtitle().toString());
    }

    @Test
    public void pre14IntentOverloadWorksBeforeAndroid14AndFailsClosedOn14Plus() throws Exception {
        AlphaQuickSettingsTile service = Robolectric.buildService(AlphaQuickSettingsTile.class).create().get();
        RecordingTileServiceShadow.locked = false;

        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", 33);
        service.onClick();
        assertEquals(1, RecordingTileServiceShadow.launches);
        assertNull(RecordingTileServiceShadow.lastPending);
        assertNotNull(RecordingTileServiceShadow.lastPre14Intent);
        assertEquals(Intent.ACTION_ASSIST, RecordingTileServiceShadow.lastPre14Intent.getAction());

        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", 35);
        Method openPreAndroid14 = AlphaQuickSettingsTile.class.getDeclaredMethod("openPreAndroid14", Intent.class);
        openPreAndroid14.setAccessible(true);
        InvocationTargetException failure = assertThrows(
                InvocationTargetException.class,
                () -> openPreAndroid14.invoke(service, RecordingTileServiceShadow.lastPre14Intent)
        );
        assertTrue(failure.getCause() instanceof IllegalStateException);
        assertEquals(1, RecordingTileServiceShadow.launches);
    }

    @Test
    public void skipsSubtitleBeforeAndroid10AndHandlesNullTileCleanly() {
        AlphaQuickSettingsTile service = Robolectric.buildService(AlphaQuickSettingsTile.class).create().get();

        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", 28);
        service.onStartListening();
        Tile tile = service.getQsTile();
        assertNotNull(tile);
        assertNull(tile.getSubtitle());
        assertEquals(Tile.STATE_INACTIVE, tile.getState());

        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", 35);
        RecordingTileServiceShadow.returnNullTile = true;
        service.onStartListening();
        assertEquals(1, CountingTileShadow.updates);
    }

    @Test
    public void launcherManifestRegistersDisabledNonToggleableTileOnlyInLauncherFlavor() throws Exception {
        Element launcherTile = findService(parseXml(resolveAppFile("manifests/launcher/AndroidManifest.xml")), ".AlphaQuickSettingsTile");
        assertNotNull(launcherTile);
        assertEquals("false", launcherTile.getAttributeNS(ANDROID_NS, "enabled"));
        assertEquals("true", launcherTile.getAttributeNS(ANDROID_NS, "exported"));
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", launcherTile.getAttributeNS(ANDROID_NS, "permission"));
        assertEquals("@string/alpha_quick_settings_label", launcherTile.getAttributeNS(ANDROID_NS, "label"));
        assertEquals("@drawable/notification_icon", launcherTile.getAttributeNS(ANDROID_NS, "icon"));

        NodeList actions = launcherTile.getElementsByTagName("action");
        assertEquals(1, actions.getLength());
        assertEquals(
                "android.service.quicksettings.action.QS_TILE",
                ((Element) actions.item(0)).getAttributeNS(ANDROID_NS, "name")
        );

        NodeList metaData = launcherTile.getElementsByTagName("meta-data");
        assertEquals(1, metaData.getLength());
        Element toggleable = (Element) metaData.item(0);
        assertEquals("android.service.quicksettings.TOGGLEABLE_TILE", toggleable.getAttributeNS(ANDROID_NS, "name"));
        assertEquals("false", toggleable.getAttributeNS(ANDROID_NS, "value"));

        assertNull(findService(parseXml(resolveAppFile("manifests/main/AndroidManifest.xml")), ".AlphaQuickSettingsTile"));

        Element coreTile = findService(parseXml(resolveAppFile("manifests/core/AndroidManifest.xml")), ".AlphaQuickSettingsTile");
        assertNotNull(coreTile);
        assertEquals("false", coreTile.getAttributeNS(ANDROID_NS, "enabled"));
        assertEquals("true", coreTile.getAttributeNS(ANDROID_NS, "exported"));
        assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", coreTile.getAttributeNS(ANDROID_NS, "permission"));
        assertEquals("@string/alpha_quick_settings_label", coreTile.getAttributeNS(ANDROID_NS, "label"));
        assertEquals("@drawable/notification_icon", coreTile.getAttributeNS(ANDROID_NS, "icon"));
    }

    static File resolveAppFile(String relativePath) {
        File direct = new File(relativePath);
        if (direct.isFile()) return direct;
        File fromRepoRoot = new File("apps/app/android/app", relativePath);
        if (fromRepoRoot.isFile()) return fromRepoRoot;
        throw new AssertionError("Expected app file not found: " + relativePath);
    }

    static Document parseXml(File file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().parse(file);
    }

    static Element findService(Document manifest, String name) {
        NodeList services = manifest.getElementsByTagName("service");
        for (int i = 0; i < services.getLength(); i++) {
            Element service = (Element) services.item(i);
            if (name.equals(service.getAttributeNS(ANDROID_NS, "name"))) {
                return service;
            }
        }
        return null;
    }

    @Implements(Resources.class)
    public static final class LauncherStringResourcesShadow extends ShadowResources {
        private static final Map<Integer, String> LAUNCHER_STRINGS = loadLauncherStrings();

        @RealObject
        private Resources realResources;

        private static Map<Integer, String> loadLauncherStrings() {
            try {
                Document doc = parseXml(resolveAppFile("src/launcher/res/values/alpha_system_entry.xml"));
                Map<String, String> byName = new HashMap<>();
                NodeList items = doc.getElementsByTagName("string");
                for (int i = 0; i < items.getLength(); i++) {
                    Element item = (Element) items.item(i);
                    byName.put(item.getAttribute("name"), item.getTextContent());
                }
                Map<Integer, String> byId = new HashMap<>();
                byId.put(R.string.alpha_quick_settings_label, byName.get("alpha_quick_settings_label"));
                byId.put(R.string.alpha_quick_settings_open, byName.get("alpha_quick_settings_open"));
                byId.put(R.string.alpha_quick_settings_locked, byName.get("alpha_quick_settings_locked"));
                byId.put(R.string.alpha_quick_settings_description, byName.get("alpha_quick_settings_description"));
                return byId;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        @Implementation
        protected String getString(int id) {
            String value = LAUNCHER_STRINGS.get(id);
            if (value != null) return value;
            return Shadow.directlyOn(realResources, Resources.class, "getString", ClassParameter.from(int.class, id));
        }

        @Implementation
        protected CharSequence getText(int id) {
            String value = LAUNCHER_STRINGS.get(id);
            if (value != null) return value;
            return Shadow.directlyOn(realResources, Resources.class, "getText", ClassParameter.from(int.class, id));
        }
    }

    @Implements(Tile.class)
    public static final class CountingTileShadow {
        static int updates;

        static void reset() {
            updates = 0;
        }

        @Implementation
        protected void updateTile() {
            updates++;
        }
    }

    @Implements(TileService.class)
    public static final class RecordingTileServiceShadow {
        static boolean locked;
        static boolean returnNullTile;
        static int launches;
        static Runnable pendingUnlock;
        static PendingIntent lastPending;
        static Intent lastPre14Intent;

        private Tile tile;

        static void reset() {
            locked = false;
            returnNullTile = false;
            launches = 0;
            pendingUnlock = null;
            lastPending = null;
            lastPre14Intent = null;
        }

        @Implementation
        protected Tile getQsTile() {
            if (returnNullTile) {
                return null;
            }
            if (tile == null) {
                tile = Shadow.newInstanceOf(Tile.class);
            }
            return tile;
        }

        @Implementation
        protected boolean isLocked() {
            return locked;
        }

        @Implementation
        protected void unlockAndRun(Runnable runnable) {
            pendingUnlock = runnable;
        }

        @Implementation
        protected void startActivityAndCollapse(PendingIntent pendingIntent) {
            launches++;
            lastPending = pendingIntent;
        }

        @Implementation
        protected void startActivityAndCollapse(Intent intent) {
            launches++;
            lastPre14Intent = intent;
        }
    }
}
