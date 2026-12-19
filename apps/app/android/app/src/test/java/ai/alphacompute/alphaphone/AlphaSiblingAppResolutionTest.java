package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.ipc.AlphaContextRegistryService;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import java.util.List;
import org.junit.Test;

public final class AlphaSiblingAppResolutionTest {
    @Test public void resolvesNativeFlagshipFirstThenThinFallbackForLogicalViews() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

        List<AlphaSuitePolicy.AppRule> notes = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "notes");
        assertEquals(2, notes.size());
        assertEquals("ai.alphacompute.native.notes", notes.get(0).applicationId());
        assertEquals("ai.alphacompute.notes", notes.get(1).applicationId());

        List<AlphaSuitePolicy.AppRule> messages = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "Messages");
        assertEquals(2, messages.size());
        assertEquals("ai.alphacompute.native.messages", messages.get(0).applicationId());
        assertEquals("ai.alphacompute.messages", messages.get(1).applicationId());

        List<AlphaSuitePolicy.AppRule> phone = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "phone");
        assertEquals(2, phone.size());
        assertEquals("ai.alphacompute.native.phone", phone.get(0).applicationId());
        assertEquals("ai.alphacompute.phone", phone.get(1).applicationId());

        List<AlphaSuitePolicy.AppRule> calendar = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "calendar");
        assertEquals(2, calendar.size());
        assertEquals("ai.alphacompute.native.calendar", calendar.get(0).applicationId());
        assertEquals("ai.alphacompute.calendar", calendar.get(1).applicationId());

        List<AlphaSuitePolicy.AppRule> browser = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "Browser");
        assertEquals(2, browser.size());
        assertEquals("ai.alphacompute.native.browser", browser.get(0).applicationId());
        assertEquals("ai.alphacompute.browser", browser.get(1).applicationId());

        List<AlphaSuitePolicy.AppRule> assistant = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "assistant");
        assertEquals(1, assistant.size());
        assertEquals("ai.alphacompute.native.assistant", assistant.get(0).applicationId());

        List<AlphaSuitePolicy.AppRule> signal = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "signal");
        assertEquals(1, signal.size());
        assertEquals("ai.alphacompute.native.signal", signal.get(0).applicationId());

        List<AlphaSuitePolicy.AppRule> settings = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "settings");
        assertEquals(2, settings.size());
        assertEquals("ai.alphacompute.os.settings", settings.get(0).applicationId());
        assertEquals("ai.alphacompute.settings", settings.get(1).applicationId());

        List<AlphaSuitePolicy.AppRule> timers = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "timers");
        assertEquals(2, timers.size());
        assertEquals("ai.alphacompute.native.clock", timers.get(0).applicationId());
        assertEquals("ai.alphacompute.clock", timers.get(1).applicationId());

        List<AlphaSuitePolicy.AppRule> mail = AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "mail");
        assertEquals(2, mail.size());
        assertEquals("ai.alphacompute.native.inbox", mail.get(0).applicationId());
        assertEquals("ai.alphacompute.inbox", mail.get(1).applicationId());
    }

    @Test public void preservesExactPackageIdsThinOnlyViewsAndRejectsUnknown() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();

        List<AlphaSuitePolicy.AppRule> explicitThin = AlphaCorePluginDispatch.resolveLaunchCandidates(
            policy,
            "ai.alphacompute.notes"
        );
        assertEquals(1, explicitThin.size());
        assertEquals("ai.alphacompute.notes", explicitThin.get(0).applicationId());

        List<AlphaSuitePolicy.AppRule> explicitNative = AlphaCorePluginDispatch.resolveLaunchCandidates(
            policy,
            "ai.alphacompute.native.notes"
        );
        assertEquals(1, explicitNative.size());
        assertEquals("ai.alphacompute.native.notes", explicitNative.get(0).applicationId());

        AlphaSuitePolicy thinOnlyPolicy = AlphaSuitePolicy.fromJson(
            "{\"schemaVersion\":1,\"apps\":["
                + "{\"id\":\"core\",\"view\":null,\"surface\":\"overlay\",\"applicationId\":\"ai.alphacompute.alphaphone\"},"
                + "{\"id\":\"calendar\",\"view\":\"Calendar\",\"surface\":\"app\",\"applicationId\":\"ai.alphacompute.calendar\"}"
                + "]}"
        );
        List<AlphaSuitePolicy.AppRule> thinOnlyCalendar = AlphaCorePluginDispatch.resolveLaunchCandidates(
            thinOnlyPolicy,
            "calendar"
        );
        assertEquals(1, thinOnlyCalendar.size());
        assertEquals("ai.alphacompute.calendar", thinOnlyCalendar.get(0).applicationId());

        assertTrue(AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "unknown-view").isEmpty());
        assertTrue(AlphaCorePluginDispatch.resolveLaunchCandidates(policy, "   ").isEmpty());
        assertTrue(AlphaCorePluginDispatch.resolveLaunchCandidates(null, "notes").isEmpty());
    }

    @Test public void authorizesOnlyOwnViewForPureNativeContextPublishers() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        AlphaSuitePolicy.AppRule nativeNotes = policy.ruleForPackage("ai.alphacompute.native.notes");
        AlphaSuitePolicy.AppRule nativeMessages = policy.ruleForPackage("ai.alphacompute.native.messages");
        AlphaSuitePolicy.AppRule suiteNotes = policy.ruleForPackage("ai.alphacompute.notes");
        AlphaSuitePolicy.AppRule core = policy.ruleForPackage("ai.alphacompute.alphaphone");

        var files = policy.ruleForId("native_files");
        assertTrue(AlphaContextRegistryService.isViewAuthorizedForRule(files, "Drive"));
        assertTrue(AlphaContextRegistryService.isViewAuthorizedForRule(files, "files"));
        assertFalse(AlphaContextRegistryService.isViewAuthorizedForRule(files, "native_drive"));
        assertFalse(AlphaContextRegistryService.isViewAuthorizedForRule(nativeNotes, "Drive"));
        assertTrue(AlphaContextRegistryService.isViewAuthorizedForRule(nativeNotes, "notes"));
        assertTrue(AlphaContextRegistryService.isViewAuthorizedForRule(nativeNotes, "Notes"));
        assertTrue(AlphaContextRegistryService.isViewAuthorizedForRule(nativeNotes, "native_notes"));
        assertFalse(AlphaContextRegistryService.isViewAuthorizedForRule(nativeNotes, "messages"));
        assertFalse(AlphaContextRegistryService.isViewAuthorizedForRule(nativeMessages, "notes"));
        assertTrue(AlphaContextRegistryService.isViewAuthorizedForRule(suiteNotes, "Notes"));
        assertFalse(AlphaContextRegistryService.isViewAuthorizedForRule(suiteNotes, "Messages"));
        assertTrue(AlphaContextRegistryService.isViewAuthorizedForRule(core, "notes"));
        assertFalse(AlphaContextRegistryService.isViewAuthorizedForRule(nativeNotes, ""));
    }

    @Test public void monolithicLauncherRefusesStaleSiblingSuiteVersionsWhileHeadlessCoreAdmits() {
        assertFalse(AlphaCorePluginDispatch.isSiblingVersionCurrent(LauncherApkVariant.LAUNCHER, 1754L, 1613L));
        assertFalse(AlphaCorePluginDispatch.isSiblingVersionCurrent(LauncherApkVariant.LAUNCHER, 1754L, 0L));
        assertTrue(AlphaCorePluginDispatch.isSiblingVersionCurrent(LauncherApkVariant.LAUNCHER, 1754L, 1754L));
        assertTrue(AlphaCorePluginDispatch.isSiblingVersionCurrent(LauncherApkVariant.LAUNCHER, 1754L, 1755L));
        assertTrue(AlphaCorePluginDispatch.isSiblingVersionCurrent(LauncherApkVariant.LAUNCHER, 1L, 1L));
        assertTrue(AlphaCorePluginDispatch.isSiblingVersionCurrent(LauncherApkVariant.LAUNCHER, 0L, 1613L));

        assertTrue(AlphaCorePluginDispatch.isSiblingVersionCurrent(LauncherApkVariant.CORE, 1754L, 1613L));
        assertTrue(AlphaCorePluginDispatch.isSiblingVersionCurrent(LauncherApkVariant.CORE, 1754L, 1754L));
        assertTrue(AlphaCorePluginDispatch.isSiblingVersionCurrent(null, 1754L, 1613L));
    }
}
