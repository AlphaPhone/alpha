// spec/app/settings/preferences.md, "The agent is launched allowed to change Gmail and Calendar exactly as the phone last read or saved, allowed neither once it could not read them, and Alpha says nothing of it before the first answer"; spec/agent/index.md, "The agent changes the owner's mail and calendar through Google only where the launch consents, and the pack's host file consents to neither"
package ai.alphacompute.alphaphone.ipc;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.alphaphone.AlphaAgentService;
import ai.alphacompute.alphaphone.AlphaCorePluginDispatch;
import ai.alphacompute.alphaphone.AlphaHeadlessViewOpenHandler;
import ai.alphacompute.alphaphone.AlphaLocalAgentRunner;
import ai.alphacompute.alphaphone.AlphaAgentServiceLocalHandoffTest.TestSlots;
import ai.alphacompute.alphaphone.BuildConfig;
import ai.alphacompute.alphaphone.UnavailableVoiceBundle;
import ai.alphacompute.alphaphone.overlay.AlphaOverlayChatClient;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.plugins.signin.CloudRequestPolicy;
import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSettings;

/**
 * Verifies {@link AlphaPlatformBrokerService#keepGoogleConsent(boolean, boolean)} delegates to
 * {@link AlphaAgentService#keep} so consent persistence and zero-cloud local runner restarts stay unified.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaPlatformBrokerConsentTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaAgentService.stopAgent(app);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @After
    public void tearDown() {
        AlphaAgentService.stopAgent(app);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    @Config(shadows = {UnavailableVoiceBundle.class, TestSlots.class},
        instrumentedPackages = {"ai.eliza.voice", "ai.eliza.plugins.securestore.nativeonly"})
    public void brokerKeepGoogleConsentPersistsThroughAlphaAgentServiceInLocalMode() {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "local"));
        AlphaAgentService.startAgent(app);
        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        assertTrue(runner.isActive());

        AlphaPlatformBrokerService broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        assertTrue(broker.keepGoogleConsent(true, false));

        SharedPreferences prefs = app.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE);
        assertTrue(prefs.getBoolean("google-gmail-changes", false));
        assertFalse(prefs.getBoolean("google-calendar-edits", true));
        assertTrue("Broker consent update in local mode must keep local runner active", runner.isActive());
    }

    @Test
    public void brokerLocalLlmEvictAllowsCoreAndSettingsAndRefusesUnprivilegedApps() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, AlphaIpcContract.CORE_PACKAGE));
        assertTrue(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, "ai.alphacompute.settings"));
        assertTrue(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, "ai.alphacompute.os.settings"));
        assertFalse(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, "ai.alphacompute.notes"));
        assertFalse(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, "com.evil.app"));
        assertFalse(AlphaAgentBrokerService.isLocalLlmEvictAllowed(policy, null));

        for (String method : new String[] {"avfStatus", "launchLinuxTerminal"}) {
            JSONObject refused = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", method, "{}"));
            assertFalse(refused.getBoolean("ok"));
            assertEquals("UNSUPPORTED_METHOD", refused.getString("error"));
        }
    }

    @Test
    @Config(shadows = UnavailableVoiceBundle.class, instrumentedPackages = "ai.eliza.voice")
    public void corePluginDispatchServesLocalLlmStatusModeAndUnloadForOsSettingsPolicy() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        assertTrue(policy.isKnownPackage("ai.alphacompute.os.settings"));

        JSONObject statusEnv = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "status", "{}")
        );
        assertTrue(statusEnv.getBoolean("ok"));
        JSONObject status = statusEnv.getJSONObject("result");
        assertTrue(status.getJSONArray("models").length() > 0);
        assertTrue(status.has("mode"));
        assertTrue(status.has("deviceRamMb"));
        assertTrue(status.has("freeDiskMb"));

        JSONObject setLocal = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "setMode", "{\"mode\":\"local\"}")
        );
        assertTrue(setLocal.getBoolean("ok"));
        assertEquals("local", setLocal.getJSONObject("result").getString("mode"));

        JSONObject unload = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "unload", "{}")
        );
        assertTrue(unload.getBoolean("ok"));
        assertEquals("idle", unload.getJSONObject("result").getString("activeStatus"));

        JSONObject invalidMode = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "setMode", "{\"mode\":\"auto\"}")
        );
        assertFalse(invalidMode.getBoolean("ok"));
        assertEquals("INVALID_MODE", invalidMode.getString("error"));

        JSONObject restoreCloud = new JSONObject(
            AlphaCorePluginDispatch.invokeSyncJson(app, policy, "AlphaLocalLlm", "setMode", "{\"mode\":\"cloud\"}")
        );
        assertTrue(restoreCloud.getBoolean("ok"));
    }

    @Test
    public void brokerTargetBuilderAndEnvelopeValidationRejectTraversalAndInvalidInputs() {
        assertEquals("/api/v1/user", AlphaPlatformBrokerService.buildTarget("/api/v1/user", "{}"));
        assertEquals("/api/v1/maps/routes?q=a+b", AlphaPlatformBrokerService.buildTarget("/api/v1/maps/routes", "{\"q\":\"a b\"}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/maps/../user", "{}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/maps/%252e%252e/user", "{}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/user#frag", "{}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/user", "{\"k\":null}"));
        assertEquals(null, AlphaPlatformBrokerService.buildTarget("/api/v1/user", "{\"k\":{\"nested\":1}}"));

        assertTrue(AlphaAgentBrokerService.isValidRequestEnvelope("call-1", "GET"));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope("", "GET"));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope("   ", "GET"));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope(null, "GET"));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope("call-1", ""));
        assertFalse(AlphaAgentBrokerService.isValidRequestEnvelope("call-1", null));
    }

    @Test
    public void diagnosticsFactsJsonReportsCoreOverlayAndMicPermissionStates() throws Exception {
        ShadowSettings.setCanDrawOverlays(false);
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        AlphaPlatformBrokerService broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();

        JSONObject denied = new JSONObject(broker.buildDiagnosticsFactsJson());
        assertFalse(denied.getBoolean("overlayPermissionGranted"));
        assertFalse(denied.getBoolean("recordAudioPermissionGranted"));

        ShadowSettings.setCanDrawOverlays(true);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);

        JSONObject granted = new JSONObject(broker.buildDiagnosticsFactsJson());
        assertTrue(granted.getBoolean("overlayPermissionGranted"));
        assertTrue(granted.getBoolean("recordAudioPermissionGranted"));
    }

    @Test
    public void normalizeCloudRequestBodyTurnsEmptyArrayIntoNullForRouteGateGetAdmission() {
        assertNull(AlphaPlatformBrokerService.normalizeCloudRequestBody(null));
        assertNull(AlphaPlatformBrokerService.normalizeCloudRequestBody(new byte[0]));
        byte[] jsonBytes = "{\"code\":\"ABC\"}".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(jsonBytes, AlphaPlatformBrokerService.normalizeCloudRequestBody(jsonBytes));

        CloudRequestPolicy policy = new CloudRequestPolicy(
            "[{\"prefixes\":[\"/api\"],\"id\":\"[A-Za-z0-9._:@+-]{1,512}\",\"routes\":["
                + "{\"method\":\"GET\",\"path\":\"/api/v1/user\"},"
                + "{\"method\":\"GET\",\"path\":\"/api/v1/billing/limits\"}"
                + "]}]"
        );
        assertTrue(policy.loaded());
        CloudRequestPolicy.Holding signedInKey = new CloudRequestPolicy.Holding(1, false, false, false, false);
        CloudRequestPolicy.Origin origin = CloudRequestPolicy.originOf("https://cloud.alphaphone.dev");

        CloudRequestPolicy.Planned rawEmptyUser = policy.plan(
            signedInKey,
            origin,
            "GET",
            "/api/v1/user",
            Map.of(),
            new byte[0]
        );
        assertTrue(rawEmptyUser.plan() instanceof CloudRequestPolicy.Refuse);
        assertEquals(
            CloudRequestPolicy.Refusal.NOT_LISTED,
            ((CloudRequestPolicy.Refuse) rawEmptyUser.plan()).why()
        );

        CloudRequestPolicy.Planned normalizedUser = policy.plan(
            signedInKey,
            origin,
            "GET",
            "/api/v1/user",
            Map.of(),
            AlphaPlatformBrokerService.normalizeCloudRequestBody(new byte[0])
        );
        assertTrue(normalizedUser.plan() instanceof CloudRequestPolicy.Send);

        CloudRequestPolicy.Planned normalizedLimits = policy.plan(
            signedInKey,
            origin,
            "GET",
            "/api/v1/billing/limits",
            Map.of(),
            AlphaPlatformBrokerService.normalizeCloudRequestBody(new byte[0])
        );
        assertTrue(normalizedLimits.plan() instanceof CloudRequestPolicy.Send);
    }

    @Test
    @Config(shadows = TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void diagnosticsFactsJsonIncludesPersistedAgentGoogleConsentAndEnrichTurnInjectsAskBeforeActing() throws Exception {
        AlphaPlatformBrokerService broker = Robolectric.buildService(AlphaPlatformBrokerService.class).get();
        JSONObject initialFacts = new JSONObject(broker.buildDiagnosticsFactsJson());
        JSONObject initialConsent = initialFacts.getJSONObject("agentGoogleConsent");
        assertFalse(initialConsent.getBoolean("saved"));
        assertFalse(initialConsent.getBoolean("gmailChanges"));
        assertFalse(initialConsent.getBoolean("calendarEdits"));

        assertTrue(broker.keepGoogleConsent(false, true));
        JSONObject updatedFacts = new JSONObject(broker.buildDiagnosticsFactsJson());
        JSONObject updatedConsent = updatedFacts.getJSONObject("agentGoogleConsent");
        assertTrue(updatedConsent.getBoolean("saved"));
        assertFalse(updatedConsent.getBoolean("gmailChanges"));
        assertTrue(updatedConsent.getBoolean("calendarEdits"));

        AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_PREFERENCES);
        assertFalse(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));

        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_PREFERENCES, "{\"askFirst\":true,\"images\":true,\"shares\":[]}"));
        assertTrue(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));

        byte[] rawTurn = "{\"text\":\"Delete my alarm\",\"metadata\":{\"source\":\"native-assistant\"}}".getBytes(StandardCharsets.UTF_8);
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody enriched = AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
            app,
            AlphaSuitePolicy.defaults(),
            "POST",
            "/api/conversations/conv-ask/messages",
            rawTurn
        );
        JSONObject enrichedJson = new JSONObject(new String(enriched.body(), StandardCharsets.UTF_8));
        if (BuildConfig.ALPHA_CORE_HEADLESS) {
            assertTrue(enrichedJson.getJSONObject("metadata").getBoolean("askBeforeActing"));
        } else {
            assertNull(enriched.clientId());
            assertArrayEquals(rawTurn, enriched.body());
        }

        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_PREFERENCES, "{\"askFirst\":false,\"images\":true,\"shares\":[]}"));
        assertFalse(AlphaOverlayChatClient.queryAskBeforeActingEnabled(app));
        AlphaHeadlessViewOpenHandler.EnrichedTurnBody enrichedOff = AlphaHeadlessViewOpenHandler.enrichTurnBodyBytes(
            app,
            AlphaSuitePolicy.defaults(),
            "POST",
            "/api/conversations/conv-ask/messages",
            rawTurn
        );
        JSONObject enrichedOffJson = new JSONObject(new String(enrichedOff.body(), StandardCharsets.UTF_8));
        assertFalse(enrichedOffJson.getJSONObject("metadata").has("askBeforeActing"));

        assertTrue(AlphaPreferencesProvider.removeForCore(app, AlphaIpcContract.KEY_PREFERENCES));
    }
}
