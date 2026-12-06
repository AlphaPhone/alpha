package ai.alphacompute.ipc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.pm.PackageManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** Unit tests for least-privilege package authorization in {@link AlphaSuitePolicy}. */
public final class AlphaSuitePolicyTest {
    @Test public void defaultsContainCoreAndAllEighteenViews() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertEquals(25, policy.allRules().size());
        assertTrue(policy.isKnownPackage(AlphaIpcContract.CORE_PACKAGE));
        assertNotNull(policy.ruleForView("Notes"));
        assertNotNull(policy.ruleForView("Browser"));
        assertNotNull(policy.ruleForView("Wallet"));
        assertNotNull(policy.ruleForView("Settings"));
        assertEquals("ai.alphacompute.phone", policy.ruleForView("Phone").applicationId());
        assertEquals("ai.alphacompute.messages", policy.ruleForView("Messages").applicationId());
        assertEquals("ai.alphacompute.notes", policy.ruleForView("Notes").applicationId());
        assertEquals("ai.alphacompute.settings", policy.ruleForView("Settings").applicationId());
    }

    @Test public void enforcesLeastPrivilegeForNativeCompanionPackages() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        for (String pkg : new String[] {
            "ai.alphacompute.native.assistant",
            "ai.alphacompute.native.phone",
            "ai.alphacompute.native.messages",
            "ai.alphacompute.native.notes",
            "ai.alphacompute.os.overlay",
            "ai.alphacompute.os.settings"
        }) {
            assertTrue("Expected native package in policy: " + pkg, policy.isKnownPackage(pkg));
            assertTrue(policy.isAgentRouteAllowed(pkg, "/api/health"));
            assertTrue(policy.isAgentRouteAllowed(pkg, "/api/status"));
            assertFalse(policy.isAgentRouteAllowed(pkg, "/api/wallet"));
            assertFalse(policy.isAgentRouteAllowed(pkg, "/api/alpha-control/interrupt"));
            assertFalse(policy.isCloudRouteAllowed(pkg, "/api/v1/user"));
        }

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/chat"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/alpha/control/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/alpha/notifications/status"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/alpha/control/stop"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.assistant", "/api/conversations"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.phone", "/api/views/phone/lookup"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.phone", "/api/views/notes"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.messages", "/api/notes/ask"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.native.notes", "/api/notes/ask"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.native.notes", "/api/notes/delete"));

        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/chat"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/alpha/control/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/alpha/control/stop"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/alpha/notifications/status"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/notifications"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.os.overlay", "/api/alpha/control/lease"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.os.settings", "/api/approvals"));

        for (String pkg : new String[] {"ai.alphacompute.os.overlay", "ai.alphacompute.os.settings"}) {
            assertFalse(policy.isLifecycleCommandAllowed(pkg));
            assertFalse(policy.isGoogleConsentAllowed(pkg));
            assertFalse(policy.isSharedPreferenceWriteAllowed(pkg, AlphaIpcContract.KEY_APPEARANCE));
        }
    }

    @Test public void enforcesLeastPrivilegeAgentRoutes() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(policy.isAgentRouteAllowed(AlphaIpcContract.CORE_PACKAGE, "/api/wallet/requests"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/alpha/notes/transcription?format=wav"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/wallet"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/conversations"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.wallet", "/api/wallet"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.wallet", "/api/wallet/holdings"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.wallet", "/api/client-devices/alpha"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.wallet", "/api/wallet-other"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.slack", "/api/slack/accounts"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.slack", "/api/slack/oauth/start"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.slack", "/api/telegram/account/status"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.telegram", "/api/telegram/account/status"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.telegram", "/api/slack/accounts"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.telegram", "/api/telegram/accounting/status"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/lifeops/calendar"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/lifeops/calendar/events"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/auth/me"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/approvals"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.calendar", "/api/notes/list"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.browser", "/api/auth/me"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/auth/me"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.files", "/api/notes/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.clock", "/api/client-devices/alpha"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.reminders", "/api/client-devices/alpha"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.workflows", "/api/lifeops/calendar"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.workflows", "/api/alpha/reminders"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.workflows", "/api/notes/state"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.workflows", "/api/auth/me"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/conversations"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/agents"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/turns/123"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/lifeops/calendar"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/alpha/local-llm/status"));
        assertTrue(policy.isAgentRouteAllowed("ai.alphacompute.settings", "/api/alpha/local-llm/catalog"));
        assertTrue(policy.isAgentRouteAllowed(AlphaIpcContract.CORE_PACKAGE, "/api/alpha/local-llm/download"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/alpha/local-llm/status"));
        assertFalse(policy.isAgentRouteAllowed("com.example.untrusted", "/api/health"));
    }

    @Test public void nativeOverlayCanResumeAnExistingTakeoverWithoutGrantingLeases() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String overlay = "ai.alphacompute.os.overlay";
        String lease = "/api/alpha/control/lease";
        byte[] resume = "{\"resumeTakeover\":true}".getBytes(StandardCharsets.UTF_8);
        byte[] grant = "{\"packageName\":\"org.mozilla.firefox\",\"maxOps\":3,\"durationMs\":20000}".getBytes(StandardCharsets.UTF_8);
        byte[] denied = "{\"resumeTakeover\":false}".getBytes(StandardCharsets.UTF_8);
        assertTrue(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, resume, false));
        assertFalse(policy.isAgentRouteAllowed(overlay, lease));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, grant, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, denied, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease, resume, true));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "GET", lease, resume, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", lease + "?extra=1", resume, false));
        assertFalse(policy.isAgentUnaryRequestAllowed("ai.alphacompute.os.settings", "POST", lease, resume, false));
        assertFalse(policy.isAgentUnaryRequestAllowed("com.example.untrusted", "POST", lease, resume, false));
        assertTrue(policy.isAgentUnaryRequestAllowed(AlphaIpcContract.CORE_PACKAGE, "POST", lease, grant, false));
    }

    @Test public void nativeOverlayCanReadNotificationsFeedWithoutMarkingRead() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String overlay = "ai.alphacompute.os.overlay";
        String feed = "/api/notifications?nativeTransport=true&afterSequence=0&limit=32";
        String markRead = "/api/notifications/550e8400-e29b-41d4-a716-446655440000/read";
        assertTrue(policy.isAgentUnaryRequestAllowed(overlay, "GET", feed, null, false));
        assertTrue(policy.isAgentUnaryRequestAllowed(overlay, "GET", "/api/notifications?nativeTransport=true", new byte[0], false));
        assertFalse(policy.isAgentRouteAllowed(overlay, "/api/notifications"));
        assertFalse(policy.isAgentRouteAllowed(overlay, feed));
        assertFalse(policy.isAgentRouteAllowed(overlay, markRead));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", markRead, null, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "GET", markRead, null, false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "POST", "/api/notifications", "{}".getBytes(StandardCharsets.UTF_8), false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "GET", feed, "{}".getBytes(StandardCharsets.UTF_8), false));
        assertFalse(policy.isAgentUnaryRequestAllowed(overlay, "GET", feed, null, true));
        assertFalse(policy.isAgentUnaryRequestAllowed("ai.alphacompute.os.settings", "GET", feed, null, false));
        assertTrue(policy.isAgentUnaryRequestAllowed("ai.alphacompute.settings", "POST", markRead, null, false));
    }

    @Test public void rejectsPathTraversalAndUnsafeCharacters() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/../wallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/%2e%2e/wallet"));
        assertNull(AlphaSuitePolicy.normalizePath("/api//notes/state"));
        assertNull(AlphaSuitePolicy.normalizePath("api/notes/state"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state\u0000"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state?q=ok\r\nX-Injected: 1"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state?q=\u0000"));
        assertNull(AlphaSuitePolicy.normalizePath("/api/notes/state#frag\u007f"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/../wallet"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/%2e%2e/wallet"));
        assertFalse(policy.isAgentRouteAllowed("ai.alphacompute.notes", "/api/notes/state?q=ok\r\nInjected: 1"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/maps/routes?q=ok\n"));
    }

    @Test public void signatureMatchHelperEnforcesNonEmptyAndMatchResult() {
        assertTrue(AlphaIpcContract.isSignatureMatchForCore(
            "ai.alphacompute.notes",
            AlphaIpcContract.CORE_PACKAGE,
            PackageManager.SIGNATURE_MATCH
        ));
        assertFalse(AlphaIpcContract.isSignatureMatchForCore(
            "ai.alphacompute.notes",
            AlphaIpcContract.CORE_PACKAGE,
            PackageManager.SIGNATURE_NO_MATCH
        ));
        assertFalse(AlphaIpcContract.isSignatureMatchForCore(
            "",
            AlphaIpcContract.CORE_PACKAGE,
            PackageManager.SIGNATURE_MATCH
        ));
        assertFalse(AlphaIpcContract.isSignatureMatchForCore(
            null,
            AlphaIpcContract.CORE_PACKAGE,
            PackageManager.SIGNATURE_MATCH
        ));
    }

    @Test public void enforcesCloudRoutesAndSecureStoreSlots() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/maps/routes"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/user"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.maps", "/api/v1/eliza/google/gmail/read"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.inbox", "/api/v1/user"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.inbox", "/api/v1/eliza/google/gmail/search?q=test"));
        assertTrue(policy.isCloudRouteAllowed("ai.alphacompute.calendar", "/api/v1/user"));
        assertFalse(policy.isCloudRouteAllowed("ai.alphacompute.notes", "/api/v1/user"));

        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.slack", "messaging-sessions:slack:v2"));
        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.telegram", "messaging-sessions:telegram:v2"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.slack", "messaging-sessions:telegram:v2"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.telegram", "messaging-sessions:slack:v2"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.slack", "messaging-sessions:v1"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.wallet", "messaging-sessions:slack:v2"));
        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.notes", "notes-draft:42"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.notes", "notes-draft:"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.notes", "inbox-saved-bodies"));
        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.messages", "sms-draft:v2:new"));
        assertTrue(policy.isSecureStoreSlotAllowed("ai.alphacompute.messages", "sms-outgoing:v2:device"));
        assertFalse(policy.isSecureStoreSlotAllowed("ai.alphacompute.browser", "sms-draft:v2:new"));
    }

    @Test public void enforcesPrivilegeCapabilitiesAndPreferences() {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(policy.isLifecycleCommandAllowed(AlphaIpcContract.CORE_PACKAGE));
        assertTrue(policy.isLifecycleCommandAllowed("ai.alphacompute.settings"));
        assertFalse(policy.isLifecycleCommandAllowed("ai.alphacompute.notes"));

        assertTrue(policy.isActiveContextReadAllowed(AlphaIpcContract.CORE_PACKAGE));
        assertFalse(policy.isActiveContextReadAllowed("ai.alphacompute.settings"));
        assertFalse(policy.isActiveContextReadAllowed("ai.alphacompute.notes"));

        assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.notes", "status"));
        assertFalse(policy.isSignInMethodAllowed("ai.alphacompute.notes", "signOut"));
        assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.inbox", "upgradeMailLease"));
        assertFalse(policy.isSignInMethodAllowed("ai.alphacompute.maps", "upgradeMailLease"));
        for (String method : new String[] {
            "startEmail", "startPhone", "verify", "resend", "sendFactorCode", "cancel",
            "signOut", "reauthenticate", "startGoogle", "upgradeMailLease", "cancelMailLeaseUpgrade"
        }) {
            assertTrue(policy.isSignInMethodAllowed("ai.alphacompute.settings", method));
        }

        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_APPEARANCE));
        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_AI_MODE));
        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_LLM_MODE));
        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_VOICE_MODE));
        assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_LOCAL_MODEL));
        assertTrue(AlphaIpcContract.isReadablePreferenceKey(AlphaIpcContract.KEY_AI_MODE));
        assertTrue(AlphaIpcContract.isReadablePreferenceKey(AlphaIpcContract.KEY_LLM_MODE));
        assertTrue(AlphaIpcContract.isReadablePreferenceKey(AlphaIpcContract.KEY_VOICE_MODE));
        assertTrue(AlphaIpcContract.isReadablePreferenceKey(AlphaIpcContract.KEY_LOCAL_MODEL));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", AlphaIpcContract.KEY_INSTALL));
        assertTrue(policy.isSharedPreferenceWriteAllowed(AlphaIpcContract.CORE_PACKAGE, AlphaIpcContract.KEY_INSTALL));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", AlphaIpcContract.KEY_APPEARANCE));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", AlphaIpcContract.KEY_AI_MODE));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", AlphaIpcContract.KEY_LLM_MODE));
        assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", AlphaIpcContract.KEY_VOICE_MODE));
        for (String chosen : new String[] { AlphaIpcContract.KEY_LLM_MODE_CHOSEN, AlphaIpcContract.KEY_VOICE_MODE_CHOSEN }) {
            assertTrue(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.settings", chosen));
            assertTrue(policy.isSharedPreferenceWriteAllowed(AlphaIpcContract.CORE_PACKAGE, chosen));
            assertFalse(policy.isSharedPreferenceWriteAllowed("ai.alphacompute.notes", chosen));
            assertTrue(AlphaIpcContract.isReadablePreferenceKey(chosen));
        }
    }

    @Test public void parsesCompiledSuitePolicyMatchingDefaults() throws Exception {
        Path registry = Path.of("src/main/assets/alpha-suite-policy.json");
        AlphaSuitePolicy parsed = AlphaSuitePolicy.fromJson(new String(Files.readAllBytes(registry), StandardCharsets.UTF_8));
        assertEquals(AlphaSuitePolicy.defaults().allRules(), parsed.allRules());
    }
}
