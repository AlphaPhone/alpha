package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;

import ai.alphacompute.alphaphone.ipc.AlphaPlatformBrokerService;
import ai.alphacompute.alphaphone.ipc.AlphaPreferencesProvider;
import ai.alphacompute.alphaphone.runtime.RuntimeUpdatePause;
import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.AlphaSuitePolicy;
import ai.eliza.os.agent.AgentCredentials;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.os.agent.LaunchFrame;
import android.app.Application;
import android.content.Intent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Map;
import java.util.Optional;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaDirectConfigAndByokLaunchTest {
    private Application app;
    private SecretKey testKey;
    private Runnable beforeDecrypt = () -> {};
    private AlphaDirectConfigStore.CipherBackend cipher;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        AlphaAgentServiceLocalHandoffTest.resetRunnerForApplication(app);
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        testKey = new SecretKeySpec(keyBytes, "AES");
        cipher = new AlphaDirectConfigStore.CipherBackend() {
            @Override public byte[] encrypt(byte[] plaintext) throws GeneralSecurityException {
                return AlphaDirectConfigStore.encryptWithKey(testKey, plaintext);
            }

            @Override public byte[] decrypt(byte[] ciphertext) throws GeneralSecurityException {
                beforeDecrypt.run();
                return AlphaDirectConfigStore.decryptWithKey(testKey, ciphertext);
            }
        };
        AlphaDirectConfigStore.setCipherBackendForTest(cipher);
        AlphaDirectConfigStore.clearAllForTest(app);
        RuntimeUpdatePause.configureStartAdmission(() -> true);
        AlphaAgentService.stopAgent(app);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_AI_MODE, "cloud");
        BillingReturn.consumeCheckoutCaller();
    }

    @After
    public void tearDown() {
        AlphaAgentService.stopAgent(app);
        AlphaDirectConfigStore.clearAllForTest(app);
        AlphaDirectConfigStore.setCipherBackendForTest(null);
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_AI_MODE, "cloud");
        BillingReturn.consumeCheckoutCaller();
    }

    // spec/app/account/provider.md, "Story: Use my own key"
    @Test
    public void launcherChecksOnlyTheNamedProviderAndConsumesOneReviewedCandidate() throws Exception {
        var session = new AlphaProviderKeysPlugin.Session();
        int revision = session.status(app).getInt("revision");
        String input = "csk-first-9876";
        AlphaProviderKeysPlugin.Request cerebras = (endpoint, auth, key, timeout) -> {
            assertEquals("https://api.cerebras.ai/v1/models", endpoint);
            assertEquals("BEARER", auth.name());
            assertEquals(input, key);
            return 200;
        };
        var command = new JSONObject().put("action", "use").put("kind", "TextKey")
            .put("expected", revision).put("ticket", 2);
        assertEquals("Refused", session.check(app, session.visit(), 1, revision, "TextKey", input,
            (endpoint, auth, key, timeout) -> 401));
        assertEquals("Unchecked", session.check(app, session.visit(), 1, revision, "TextKey", input,
            (endpoint, auth, key, timeout) -> 302));
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, command));
        assertEquals("Accepted", session.check(app, session.visit(), 1, revision, "TextKey", input, cerebras));
        session.drop(2);
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, command));
        assertEquals("Unchecked", session.check(app, session.visit(), 3, revision, "TextKey", input,
            (endpoint, auth, key, timeout) -> { session.leave(); return 200; }));
        assertFalse(session.status(app).getBoolean("text"));
        assertEquals("Accepted", session.check(app, session.visit(), 5, revision, "TextKey", input, cerebras));
        var saved = session.apply(app, () -> true, command.put("ticket", 6));
        assertEquals("CloudAi", saved.getString("mode"));
        assertTrue(saved.getBoolean("text"));
        assertFalse(saved.toString().contains(input));
        assertEquals(input, AlphaDirectConfigStore.loadActiveLlm(app).apiKey());
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, command));
        var select = new JSONObject().put("action", "select").put("mode", "OwnKey")
            .put("expected", saved.getInt("revision")).put("ticket", 7);
        var active = session.apply(app, () -> true, select);
        assertEquals("OwnKey", active.getString("mode"));
        assertEquals("own-key", AlphaAgentService.resolvedLlmMode(app));
        var remove = new JSONObject().put("action", "remove").put("kind", "TextKey")
            .put("expected", active.getInt("revision")).put("ticket", 8);
        var removed = session.apply(app, () -> true, remove);
        assertFalse(removed.getBoolean("text"));
        assertEquals("Undecided", removed.getString("mode"));
        assertEquals("own-key", AlphaAgentService.resolvedLlmMode(app));

        int paused = removed.getInt("revision");
        assertEquals("Accepted", session.check(app, session.visit(), 9, paused, "TextKey", input, cerebras));
        var saveOnly = new JSONObject().put("action", "use").put("kind", "TextKey")
            .put("expected", paused).put("ticket", 10);
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, saveOnly));
        assertFalse(session.status(app).getBoolean("text"));
        assertEquals("own-key", AlphaAgentService.resolvedLlmMode(app));
        assertEquals("Accepted", session.check(app, session.visit(), 11, paused, "TextKey", input, cerebras));
        var resumed = session.apply(app, () -> true, saveOnly.put("ticket", 12).put("mode", "OwnKey"));
        assertEquals("OwnKey", resumed.getString("mode"));
        assertTrue(resumed.getBoolean("text"));
    }

    // spec/app/account/provider.md, "Story: Choose Cloud or my key"
    @Test
    public void launcherRejectsReplacedCredentialsAndSeparatesVoiceFromText() throws Exception {
        var session = new AlphaProviderKeysPlugin.Session();
        int revision = session.status(app).getInt("revision");
        AlphaProviderKeysPlugin.Request cartesia = (endpoint, auth, key, timeout) -> {
            assertEquals("https://api.cartesia.ai/voices", endpoint);
            assertEquals("CARTESIA", auth.name());
            return 200;
        };
        assertEquals("Accepted", session.check(app, session.visit(), 1, revision, "VoiceKey", "sk_car_first", cartesia));
        var use = new JSONObject().put("action", "use").put("kind", "TextKey").put("expected", revision).put("ticket", 2);
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, use));
        var saved = session.apply(app, () -> true, use.put("kind", "VoiceKey"));
        assertTrue(saved.getBoolean("voice"));
        assertFalse(saved.getBoolean("text"));
        assertEquals("CloudAi", saved.getString("mode"));
        int reviewed = saved.getInt("revision");
        assertEquals("Accepted", session.check(app, session.visit(), 3, reviewed, "VoiceKey", "sk_car_next", cartesia));
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, use));
        assertEquals(reviewed, session.status(app).getInt("revision"));
        var second = session.apply(app, () -> true, use.put("ticket", 4).put("expected", reviewed));
        int current = second.getInt("revision");
        assertEquals("sk_car_next", AlphaDirectConfigStore.loadActiveVoice(app).apiKey());
        assertEquals("Accepted", session.check(app, session.visit(), 5, current, "VoiceKey", "sk_car_next", cartesia));
        AlphaDirectConfigStore.saveVoice(app, new JSONObject().put("provider", "cartesia").put("apiKey", "sk_car_other"));
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, use.put("ticket", 6).put("expected", current)));
        assertEquals("sk_car_other", AlphaDirectConfigStore.loadActiveVoice(app).apiKey());
        assertTrue(session.status(app).getInt("revision") > current);
    }

    // spec/app/account/provider.md, "Story: Restart or erase"
    @Test
    public void onlyTheMatchingCancellationCanRetireAnInFlightCheck() throws Exception {
        var session = new AlphaProviderKeysPlugin.Session();
        var revision = session.status(app).getInt("revision");
        AlphaProviderKeysPlugin.Request allowed = (endpoint, auth, key, timeout) -> 200;
        int visit = session.begin(3);
        session.drop(2);
        assertEquals("Accepted", session.check(app, visit, 3, revision, "TextKey", "csk-example", allowed));
        session.drop(5);
        var use = new JSONObject().put("action", "use").put("expected", revision).put("ticket", 4).put("kind", "TextKey");
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, use));
        visit = session.begin(6);
        session.drop(7);
        assertEquals("Unchecked", session.check(app, visit, 6, revision, "TextKey", "csk-example",
            (endpoint, auth, key, timeout) -> { throw new AssertionError("cancelled before dispatch"); }));
        assertFalse(session.status(app).getBoolean("text"));
    }

    // spec/app/account/provider.md, "Story: Use my own key"
    @Test
    public void backgroundOrMalformedRequestsCannotConsumeOrReplaceAReviewedKey() throws Exception {
        var session = new AlphaProviderKeysPlugin.Session();
        var revision = session.status(app).getInt("revision");
        AlphaProviderKeysPlugin.Request allowed = (endpoint, auth, key, timeout) -> 200;
        var use = new JSONObject().put("action", "use").put("expected", revision).put("ticket", 2).put("kind", "TextKey");
        assertEquals("Accepted", session.check(app, session.visit(), 1, revision, "TextKey", "csk-example", allowed));
        assertThrows(IllegalArgumentException.class, () -> session.apply(app, () -> true, use.put("ticket", "2")));
        assertThrows(IllegalArgumentException.class, () -> session.apply(app, () -> true, use.put("ticket", 2).put("mode", 0)));
        use.remove("mode");
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> false, use));
        assertEquals("Refused", session.check(app, session.visit(), 3, revision, "TextKey", "", allowed));
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, use));
        session.retire();
        var select = new JSONObject().put("action", "select").put("mode", "CloudAi").put("expected", revision).put("ticket", 4);
        assertThrows(IllegalStateException.class, () -> session.apply(app, () -> true, select));
        assertFalse(session.status(app).getBoolean("text"));
        assertTrue(session.status(app).getInt("revision") > revision);
    }

    // spec/app/account/provider.md, "Story: Choose Cloud or my key"
    @Test
    public void anUnrelatedProviderCannotHideOrReplaceTheOtherKey() throws Exception {
        saveDirect("outside-launcher");
        var session = new AlphaProviderKeysPlugin.Session();
        var report = session.status(app);
        int revision = report.getInt("revision");
        assertFalse(report.getBoolean("text"));
        assertTrue(report.getBoolean("otherText"));
        AlphaProviderKeysPlugin.Request allowed = (endpoint, auth, key, timeout) -> 200;
        assertThrows(IllegalStateException.class, () ->
            session.check(app, session.visit(), 1, revision, "TextKey", "csk-example", allowed));
        assertEquals("Accepted", session.check(app, session.visit(), 2, revision, "VoiceKey", "sk_car_first", allowed));
        var use = new JSONObject().put("action", "use").put("kind", "VoiceKey").put("ticket", 3).put("expected", revision);
        assertTrue(session.apply(app, () -> true, use).getBoolean("voice"));
        assertEquals("outside-launcher", AlphaDirectConfigStore.loadActiveLlm(app).apiKey());
    }

    // spec/app/account/provider.md, "Story: See where my requests go"
    @Test
    public void malformedSavedCredentialsCannotBeReinterpretedAsAbsent() throws Exception {
        saveDirect("valid-before-damage");
        var file = app.getNoBackupFilesDir().toPath().resolve("direct-config/config.enc");
        var malformed = new JSONObject().put("llm", "invalid");
        var encrypted = AlphaDirectConfigStore.encryptWithKey(testKey, malformed.toString().getBytes(StandardCharsets.UTF_8));
        Files.write(file, encrypted);
        assertThrows(org.json.JSONException.class, () -> AlphaDirectConfigStore.confirmedKeys(app));
        assertThrows(org.json.JSONException.class, () -> AlphaDirectConfigStore.saveVoice(app,
            new JSONObject().put("provider", "cartesia").put("apiKey", "other")));
        org.junit.Assert.assertArrayEquals(encrypted, Files.readAllBytes(file));
    }

    @Test
    public void modeAcknowledgementMustStillMatchTheSelectionCoreReads() throws Exception {
        JSONObject request = new JSONObject().put("mode", "own-key");
        JSONObject reply = new JSONObject().put("ok", true).put("mode", "own-key");
        assertFalse(AlphaCorePluginDispatch.confirmedLlmSelection(app, request, reply));
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "own-key");
        assertTrue(AlphaCorePluginDispatch.confirmedLlmSelection(app, request, reply));
        assertFalse(AlphaCorePluginDispatch.confirmedLlmSelection(app, request, reply.put("mode", "cloud")));
        String active = AlphaAgentService.resolvedLocalModel(app);
        reply.put("mode", "own-key").put("activeModelId", active);
        request.put("modelId", active);
        assertTrue(AlphaCorePluginDispatch.confirmedLlmSelection(app, request, reply));
        request.put("modelId", "stale");
        assertFalse(AlphaCorePluginDispatch.confirmedLlmSelection(app, request, reply));
        assertFalse(AlphaCorePluginDispatch.confirmedLlmSelection(app, request, reply.put("activeModelId", "stale")));

        var original = saveDirect("csk-first-9876");
        var untimestamped = original.toSafeJson().put("apiKey", original.apiKey());
        untimestamped.remove("updatedAtMs");
        var file = app.getNoBackupFilesDir().toPath().resolve("direct-config/config.enc");
        Files.write(file, AlphaDirectConfigStore.encryptWithKey(testKey,
            new JSONObject().put("llm", untimestamped).toString().getBytes(StandardCharsets.UTF_8)));
        var saved = saveDirect(original.apiKey());
        assertTrue(saved.updatedAtMs() > 0);
        var revision = new JSONObject().put("version", saved.version()).put("updatedAtMs", saved.updatedAtMs());
        var selection = new JSONObject().put("mode", "own-key").put("directConfig", revision);
        var policy = AlphaSuitePolicy.defaults();
        String settings = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        String confirmed = AlphaCorePluginDispatch.invokeSyncJson(app, policy, settings, "AlphaLocalLlm", "setMode", selection.toString());
        assertFalse(confirmed.contains("csk-first-9876"));
        var checked = new JSONObject(confirmed).getJSONObject("result").getJSONObject("directConfig");
        assertEquals(saved.version(), checked.getLong("version"));
        assertEquals(saved.updatedAtMs(), checked.getLong("updatedAtMs"));

        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "cloud");
        for (Object invalid : new Object[] { saved.version() + 1, Long.toString(saved.version()), JSONObject.NULL }) {
            revision.put("version", invalid);
            var refused = AlphaCorePluginDispatch.invokeSyncJson(app, policy, settings, "AlphaLocalLlm", "setMode", selection.toString());
            assertEquals("SELECTION_CHANGED", new JSONObject(refused).getString("error"));
            assertEquals("cloud", AlphaAgentService.resolvedLlmMode(app));
        }
        revision.put("version", saved.version());
        revision.put("updatedAtMs", saved.updatedAtMs() + 1);
        var stale = AlphaCorePluginDispatch.invokeSyncJson(app, policy, settings, "AlphaLocalLlm", "setMode", selection.toString());
        assertEquals("SELECTION_CHANGED", new JSONObject(stale).getString("error"));
        assertEquals("cloud", AlphaAgentService.resolvedLlmMode(app));

        revision.put("updatedAtMs", saved.updatedAtMs());
        AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "own-key");
        var replacement = new JSONObject().put("llm", saved.toSafeJson().put("apiKey", "csk-second-9876"));
        byte[] encrypted = AlphaDirectConfigStore.encryptWithKey(testKey, replacement.toString().getBytes(StandardCharsets.UTF_8));
        beforeDecrypt = () -> {
            beforeDecrypt = () -> {};
            try {
                Files.write(file, encrypted);
            } catch (java.io.IOException failure) {
                throw new AssertionError(failure);
            }
        };
        String changed = AlphaCorePluginDispatch.invokeSyncJson(app, policy, settings, "AlphaLocalLlm", "setMode", selection.toString());
        assertEquals("SELECTION_CHANGED", new JSONObject(changed).getString("error"));
        assertFalse(changed.contains("csk-first-9876") || changed.contains("csk-second-9876"));
        assertEquals("csk-second-9876", AlphaDirectConfigStore.loadActiveLlm(app).apiKey());
    }

    // spec/app/account/provider.md, "Story: See where my requests go"
    @Test
    public void statusCannotMistakeAnUnreadableKeyForNoKeyOrUseACachedSummary() throws Exception {
        assertFalse(AlphaDirectConfigStore.readLlmSummaryJson(app).getBoolean("configured"));
        saveDirect("csk-private-9876");
        assertTrue(AlphaDirectConfigStore.readLlmSummaryJson(app).getBoolean("configured"));
        var policy = AlphaSuitePolicy.defaults();
        String settings = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        SecretKey previous = testKey;
        testKey = new SecretKeySpec(new byte[32], "AES");
        try {
            String text = AlphaCorePluginDispatch.invokeSyncJson(app, policy, settings, "ElizaDirectLlm", "getConfig", "{}");
            String voice = AlphaCorePluginDispatch.invokeSyncJson(app, policy, settings, "ElizaDirectVoice", "getVoiceConfig", "{}");
            assertEquals("DIRECT_LLM_FAILED", new JSONObject(text).getString("error"));
            assertEquals("DIRECT_VOICE_FAILED", new JSONObject(voice).getString("error"));
            for (String answer : new String[] {text, voice}) {
                assertFalse(answer.contains("csk-private-9876"));
                assertFalse(answer.contains("configured"));
            }
        } finally {
            testKey = previous;
        }
        assertTrue(AlphaDirectConfigStore.readLlmSummaryJson(app).getBoolean("configured"));
        assertFalse(AlphaDirectConfigStore.readVoiceSummaryJson(app).getBoolean("configured"));
    }

    @Test
    public void unreadableExistingCredentialsAreNeverReplacedOrErasedByAnotherProvider() throws Exception {
        AlphaDirectConfigStore.saveLlm(app, new JSONObject().put("provider", "custom")
            .put("baseUrl", "https://one.example/v1").put("model", "small").put("apiKey", "first"));
        var file = app.getNoBackupFilesDir().toPath().resolve("direct-config/config.enc");
        byte[] original = Files.readAllBytes(file);
        SecretKey previous = testKey;
        testKey = new SecretKeySpec(new byte[32], "AES");
        try {
            assertThrows(GeneralSecurityException.class, () -> AlphaDirectConfigStore.saveVoice(app,
                new JSONObject().put("provider", "cartesia").put("apiKey", "other")));
            assertThrows(GeneralSecurityException.class, () -> AlphaDirectConfigStore.clearVoice(app));
            org.junit.Assert.assertArrayEquals(original, Files.readAllBytes(file));
        } finally {
            testKey = previous;
        }
        assertEquals("first", AlphaDirectConfigStore.loadActiveLlm(app).apiKey());
    }

    // spec/app/account/provider.md, "The owner's own key is selected only while a text key is saved"
    @Test
    @Config(shadows = AlphaAgentServiceLocalHandoffTest.TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void unreadableDirectKeyPreventsFallbackWithoutErasingItAndRecoversWhenReadable() throws Exception {
        var users = Shadows.shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        AlphaDirectConfigStore.saveLlm(app, new JSONObject().put("provider", "custom")
            .put("baseUrl", "https://one.example/v1").put("model", "small").put("apiKey", "private-test-only"));
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "own-key"));
        assertTrue(AlphaAgentService.shouldUseLocalRunner(app));
        var file = app.getNoBackupFilesDir().toPath().resolve("direct-config/config.enc");
        byte[] original = Files.readAllBytes(file);
        SecretKey previous = testKey;
        testKey = new SecretKeySpec(new byte[32], "AES");
        AlphaDirectConfigStore.setCipherBackendForTest(cipher);
        try {
            AlphaAgentService.startAgent(app);
            AlphaAgentService.onDirectConfigChanged(app);
            assertFalse(AlphaAgentService.shouldUseLocalRunner(app));
            assertFalse(AlphaAgentService.hasDirectLlmConfig(app));
            assertFalse(AlphaLocalAgentRunner.shared(app).isActive());
            var status = AlphaAgentService.status(app);
            assertEquals("config", status.getString("failure"));
            assertFalse(status.toString().contains("private-test-only"));
            assertFalse(status.toString().contains("one.example"));
            assertTrue(AlphaAgentService.isOwnKeyLlmMode(app));
            org.junit.Assert.assertArrayEquals(original, Files.readAllBytes(file));
        } finally {
            testKey = previous;
            AlphaDirectConfigStore.setCipherBackendForTest(cipher);
        }
        assertTrue(AlphaAgentService.shouldUseLocalRunner(app));
        assertEquals("private-test-only", AlphaDirectConfigStore.loadActiveLlm(app).apiKey());
        assertEquals("stopped", AlphaAgentService.status(app).getString("state"));
        assertTrue(AlphaAgentService.ensureStartedIfEligibleAt(app, "test", 60_000L, () -> {}));
    }

    private AlphaDirectConfigStore.LlmConfig saveDirect(String key) throws Exception {
        AlphaDirectConfigStore.saveLlm(app, new JSONObject().put("provider", "custom")
            .put("baseUrl", "https://one.example/v1").put("model", "small").put("apiKey", key));
        return AlphaDirectConfigStore.loadActiveLlm(app);
    }

    // spec/app/account/provider.md, "Erasing Alpha leaves no key and no provider, and refuses every answer still in flight"
    @Test
    public void pendingResetStopsSplitRequestsAndAReadAlreadyInsideTheVault() throws Exception {
        var isolated = Files.createTempDirectory(app.getCacheDir().toPath(), "review-").toFile();
        var marker = new android.content.ContextWrapper(app) {
            @Override public java.io.File getNoBackupFilesDir() { return isolated; }
        };
        var host = new android.content.ContextWrapper(app) {
            @Override public android.content.Context getApplicationContext() { return this; }
            @Override public android.content.Context createDeviceProtectedStorageContext() { return marker; }
        };
        var key = saveDirect("prior-owner-fixture");
        AlphaDirectConfigStore.saveVoice(app, new JSONObject().put("provider", "cartesia").put("apiKey", "voice-fixture"));
        var file = app.getNoBackupFilesDir().toPath().resolve("direct-config/config.enc");
        byte[] sealed = Files.readAllBytes(file);
        assertFalse(AlphaResetPlugin.RESET.pending(host));
        beforeDecrypt = () -> {
            try {
                Files.write(isolated.toPath().resolve("reset-alpha.failures"), "0:0".getBytes(StandardCharsets.US_ASCII),
                    java.nio.file.StandardOpenOption.CREATE_NEW);
                Files.write(isolated.toPath().resolve("reset-alpha.pending"), new byte[] {1},
                    java.nio.file.StandardOpenOption.CREATE_NEW);
            } catch (java.io.IOException failure) {
                throw new AssertionError(failure);
            }
        };
        assertFalse(AlphaDirectConfigStore.verifyLlm(host, key));
        assertTrue(AlphaResetPlugin.RESET.pending(host));
        assertFalse(AlphaResetPlugin.RESET.pending(app));
        assertFalse(AlphaDirectConfigStore.matchesCachedLlm(key));
        beforeDecrypt = () -> { throw new AssertionError("A pending reset must not reopen the store"); };
        assertNull(AlphaDirectConfigStore.loadActiveLlm(host));
        assertNull(AlphaDirectConfigStore.loadActiveVoice(host));
        assertThrows(java.io.IOException.class, () -> AlphaDirectConfigStore.saveLlm(host, new JSONObject()));
        assertThrows(java.io.IOException.class, () -> AlphaDirectConfigStore.clearVoice(host));
        var policy = AlphaSuitePolicy.defaults();
        for (String[] call : new String[][] {
            {"ElizaDirectLlm", "getConfig"}, {"ElizaDirectLlm", "saveConfig"},
            {"ElizaDirectVoice", "getVoiceConfig"}, {"ElizaDirectVoice", "saveVoiceConfig"},
            {"AlphaLocalLlm", "setMode"}
        }) {
            String raw = AlphaCorePluginDispatch.invokeSyncJson(host, policy, AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE,
                call[0], call[1], new JSONObject().put("mode", "own-key").toString());
            var reply = new JSONObject(raw);
            assertFalse(reply.getBoolean("ok"));
            assertEquals("UNAVAILABLE", reply.getString("error"));
            assertFalse(raw.contains("fixture"));
        }
        org.junit.Assert.assertArrayEquals(sealed, Files.readAllBytes(file));
    }

    @Test
    public void confirmingTheSameKeyPreservesTheLaunchButAnIdenticallyMaskedReplacementDoesNot() throws Exception {
        var first = saveDirect("same-first-ends");
        var config = app.getNoBackupFilesDir().toPath().resolve("direct-config/config.enc");
        byte[] sealed = Files.readAllBytes(config);
        assertEquals(first, saveDirect("same-first-ends"));
        assertTrue(java.util.Arrays.equals(sealed, Files.readAllBytes(config)));
        var changed = saveDirect("same-other-ends");
        assertEquals(first.maskedKey(), changed.maskedKey());
        assertEquals(first.version() + 1, changed.version());
        assertFalse(AlphaDirectConfigStore.matchesCachedLlm(first));
        assertTrue(AlphaDirectConfigStore.matchesCachedLlm(changed));
    }

    // spec/app/account/provider.md, "Story: See where my requests go"
    @Test
    @Config(shadows = AlphaAgentServiceLocalHandoffTest.TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void queuedLaunchSurvivesVoiceChangesButNewConsentTextCredentialsOrRestartReplaceIt() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        var key = saveDirect("test-first");
        beginDirectLaunch(runner, key);
        var reason = AlphaLocalAgentRunner.LaunchReason.PREFERENCES;
        java.util.concurrent.ExecutorService serial = ReflectionHelpers.getField(runner, "serial");
        var gate = new java.util.concurrent.CountDownLatch(1);
        serial.submit(() -> gate.await(10, java.util.concurrent.TimeUnit.SECONDS));
        try {
            var env = Map.of("ALPHA_LLM_MODE", "own-key");
            runner.requestLaunch(env, null, key, reason);
            long first = runner.statusJson().getLong("epoch");
            var policy = AlphaSuitePolicy.defaults();
            String settings = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
            for (String provider : new String[] {"cartesia", "openai", "elevenlabs"}) {
                String secret = provider + "-voice-only-fixture";
                String options = new JSONObject().put("enabled", true).put("provider", provider).put("apiKey", secret).toString();
                String reply = AlphaCorePluginDispatch.invokeSyncJson(app, policy, settings,
                    "ElizaDirectVoice", "saveVoiceConfig", options);
                assertTrue(new JSONObject(reply).getBoolean("ok"));
                assertFalse(reply.contains(secret));
                assertEquals(secret, AlphaDirectConfigStore.loadActiveVoice(app).apiKey());
                AlphaLocalAgentRunner.LaunchInputs queued = ReflectionHelpers.getField(runner, "requested");
                assertEquals(env, queued.environment());
                assertEquals(key, queued.directLlm());
                assertEquals(first, runner.statusJson().getLong("epoch"));
            }
            String cleared = AlphaCorePluginDispatch.invokeSyncJson(app, policy, settings,
                "ElizaDirectVoice", "clearVoiceConfig", "{}");
            assertTrue(new JSONObject(cleared).getBoolean("ok"));
            assertNull(AlphaDirectConfigStore.loadActiveVoice(app));
            assertEquals(first, runner.statusJson().getLong("epoch"));
            runner.requestLaunch(env, null, key, reason);
            assertEquals(first, runner.statusJson().getLong("epoch"));
            var consent = new ai.eliza.os.agent.AgentConfig.GoogleConsent(true, false, false);
            runner.requestLaunch(env, consent, key, reason);
            long second = runner.statusJson().getLong("epoch");
            assertTrue(second > first);
            var rotated = new AlphaDirectConfigStore.LlmConfig(true, key.provider(), key.baseUrl(), key.model(),
                "test-other", key.version(), key.updatedAtMs());
            runner.requestLaunch(env, consent, rotated, reason);
            long third = runner.statusJson().getLong("epoch");
            assertTrue(third > second);
            runner.requestLaunch(env, consent, rotated, AlphaLocalAgentRunner.LaunchReason.RESTART);
            assertTrue(runner.statusJson().getLong("epoch") > third);
        } finally {
            runner.stop();
            gate.countDown();
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    private long beginDirectLaunch(AlphaLocalAgentRunner runner, AlphaDirectConfigStore.LlmConfig key) {
        var users = Shadows.shadowOf(app.getSystemService(android.os.UserManager.class));
        users.setUserForeground(true);
        users.setUserUnlocked(true);
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "own-key"));
        AlphaAgentService.clearOwnerStopped(app);
        assertTrue(runner.stopAndAwait(5_000L));
        ReflectionHelpers.setField(runner, "activeOwner", AlphaAgentCredentials.owner(app));
        ReflectionHelpers.setField(runner, "activeMode", "own-key");
        ReflectionHelpers.setField(runner, "activeDirectLlmVersion", key.version());
        ReflectionHelpers.setField(runner, "requested", new AlphaLocalAgentRunner.LaunchInputs(Map.of(), null, key));
        return ReflectionHelpers.callInstanceMethod(runner, "beginLaunch",
            ReflectionHelpers.ClassParameter.from(boolean.class, true));
    }

    private void publishDirectLaunch(AlphaLocalAgentRunner runner, long epoch) {
        ReflectionHelpers.setField(runner, "childEpoch", epoch);
        boolean ready = ReflectionHelpers.callInstanceMethod(runner, "publishReadyChannel",
            ReflectionHelpers.ClassParameter.from(long.class, epoch),
            ReflectionHelpers.ClassParameter.from(java.nio.file.Path.class, app.getCacheDir().toPath().resolve("fake.sock")),
            ReflectionHelpers.ClassParameter.from(String.class, "local"));
        assertTrue(runner.statusJson().toString(), ready);
    }

    @Test
    @Config(shadows = AlphaAgentServiceLocalHandoffTest.TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void anActiveReplyKeepsItsKeyAndAFailedChangeReopensAdmission() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        var original = saveDirect("test-first");
        long epoch = beginDirectLaunch(runner, original);
        String path = "/api/conversations/test/messages/stream";
        var policy = AgentService.channel().policy();
        var originalRoutes = policy.gate(ChannelPolicy.CallerKind.RENDERER).served();
        try {
            publishDirectLaunch(runner, epoch);
            assertTrue(policy.loadRouteTable(ChannelPolicy.CallerKind.RENDERER,
                new org.json.JSONArray().put(new JSONObject().put("method", "POST")
                    .put("path", "/api/conversations/{id}/messages/stream").put("stream", true))
                    .put(new JSONObject().put("method", "GET").put("path", "/api/status").put("stream", false)).toString()));
            assertTrue(policy.subscribe("overlay", "watch", ChannelPolicy.Topic.VOICE).allowed());
            assertTrue(policy.ask(ChannelPolicy.CallerKind.RENDERER, "overlay", "status", "GET", "/api/status",
                false, null, java.util.List.of()).allowed());
            assertTrue(AlphaAgentService.dispatchChecked(policy, epoch, "POST", path, false,
                () -> policy.ask(ChannelPolicy.CallerKind.RENDERER, "overlay", "reply", "POST", path,
                    true, "{}".getBytes(StandardCharsets.UTF_8), java.util.List.of()).allowed()));
            for (String method : new String[] {"clearConfig", "clearConfigIfCurrent", "saveConfig"}) {
                var response = new JSONObject(AlphaCorePluginDispatch.invokeSyncJson(app,
                    AlphaSuitePolicy.defaults(), AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE,
                    "ElizaDirectLlm", method, new JSONObject().put("clearKey", true).toString()));
                assertFalse(response.getBoolean("ok"));
                assertEquals("BUSY", response.getString("error"));
                assertEquals(original, AlphaDirectConfigStore.loadActiveLlm(app));
            }
            policy.abort("overlay", "reply");
            assertEquals(2, policy.pending().size());
            assertThrows(java.io.IOException.class, () -> AlphaAgentService.editDirectLlm(app, () -> {
                assertFalse(Thread.holdsLock(policy));
                assertFalse(AlphaAgentService.admitsInference(epoch, "POST", path));
                assertFalse(AlphaAgentService.admitsInference(epoch, "POST", "/api/turns/warm"));
                assertTrue(AlphaAgentService.admitsInference(epoch, "GET", "/api/status"));
                assertNull(AlphaAgentService.editDirectLlm(app, () -> AlphaDirectConfigStore.clearLlm(app)));
                throw new java.io.IOException("write failed");
            }));
            assertTrue(AlphaAgentService.admitsInference(epoch, "POST", path));
            assertEquals(original, AlphaDirectConfigStore.loadActiveLlm(app));
        } finally {
            policy.loadRoutes(ChannelPolicy.CallerKind.RENDERER, originalRoutes);
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    @Test
    @Config(shadows = AlphaAgentServiceLocalHandoffTest.TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void aTransientReadRepairsOnlyTheNextTurnAndDoesNotAdmitANewOwner() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        var original = saveDirect("fake-first");
        long epoch = beginDirectLaunch(runner, original);
        String path = "/api/messages/reply-draft";
        try {
            publishDirectLaunch(runner, epoch);
            var session = AlphaAgentService.servingSession(app);
            assertNotNull(session);
            var chat = new Intent(AlphaIpcContract.ACTION_AGENT_OPEN, android.net.Uri.parse("alpha://telegram/chats/user:2"));
            assertTrue(AlphaCorePluginDispatch.scopeAgentOpen(app, chat, session));
            var notice = new Intent(AlphaIpcContract.ACTION_AGENT_OPEN, android.net.Uri.parse("alpha://telegram/notice/user:2"));
            assertFalse(AlphaCorePluginDispatch.scopeAgentOpen(app, notice, session));
            assertFalse(notice.hasExtra(AlphaIpcContract.EXTRA_OWNER_SCOPE));
            var reads = new java.util.concurrent.atomic.AtomicInteger();
            beforeDecrypt = () -> {
                if (reads.incrementAndGet() == 1) throw new SecurityException("Transient read failure");
            };
            var restored = new java.util.concurrent.CountDownLatch(1);
            try (var subscribed = AlphaLocalAgentRunner.observe(restored::countDown)) {
                assertFalse(AlphaAgentService.verifyInference(epoch, "POST", path));
                assertEquals(2, reads.get());
                assertTrue(restored.await(2L, java.util.concurrent.TimeUnit.SECONDS));
            }
            assertEquals(session, AlphaAgentService.servingSession(app));
            assertTrue(AlphaAgentService.verifyInference(epoch, "POST", path));
            assertEquals(3, reads.get());
            beforeDecrypt = () -> assertTrue(app.getSharedPreferences("alpha-agent", android.content.Context.MODE_PRIVATE)
                .edit().remove("device-owner").commit());
            assertFalse(AlphaAgentService.verifyInference(epoch, "POST", "/api/workflow/phone/generate"));
            assertNull(AlphaAgentService.servingSession(app));
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    @Test
    @Config(shadows = AlphaAgentServiceLocalHandoffTest.TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void directTurnsRecheckCiphertextAndFenceSameVersionReplacementAfterVerification() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        var original = saveDirect("fake-first");
        long epoch = beginDirectLaunch(runner, original);
        String path = "/api/conversations/thread/messages/stream";
        SecretKey previous = testKey;
        try {
            publishDirectLaunch(runner, epoch);
            assertTrue(AlphaAgentService.requiresInferenceCheck(epoch, "POST", path));
            assertFalse(AlphaAgentService.requiresInferenceCheck(epoch, "GET", path));
            assertNotNull(AlphaAgentService.servingSession(app));
            assertTrue(AlphaAgentService.verifyInference(epoch, "POST", path));
            assertTrue(AlphaAgentService.admitsInference(epoch, "POST", path));
            testKey = new SecretKeySpec(new byte[32], "AES");
            assertFalse(AlphaAgentService.verifyInference(epoch, "POST", path));
            assertFalse(AlphaAgentService.admitsInference(epoch, "POST", path));
            assertTrue(AlphaAgentService.admitsInference(epoch, "GET", path));
            assertNull(AlphaAgentService.servingSession(app));
            testKey = previous;
            assertTrue(AlphaAgentService.verifyInference(epoch, "POST", path));
            assertTrue(AlphaAgentService.admitsInference(epoch, "POST", path));
            AlphaDirectConfigStore.clearLlm(app);
            assertEquals(original.version(), saveDirect("fake-second").version());
            assertFalse(AlphaAgentService.admitsInference(epoch, "POST", path));
            var changedReads = new java.util.concurrent.atomic.AtomicInteger();
            beforeDecrypt = changedReads::incrementAndGet;
            assertFalse(AlphaAgentService.verifyInference(epoch, "POST", path));
            assertEquals(1, changedReads.get());
            assertNull(AlphaAgentService.servingSession(app));
            assertEquals("config", AlphaAgentService.status(app).getString("failure"));
            assertNull(AlphaAgentService.inferenceDisclosure(app));
        } finally {
            testKey = previous;
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    @Test
    @Config(shadows = AlphaAgentServiceLocalHandoffTest.TestSlots.class, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    public void crashRetryRefusesTheRetiredDirectCredentialBeforeOpeningTheHost() throws Exception {
        var runner = AlphaLocalAgentRunner.shared(app);
        var original = saveDirect("fake-first");
        long epoch = beginDirectLaunch(runner, original);
        try {
            assertTrue(saveDirect("fake-second").version() > original.version());
            ReflectionHelpers.callInstanceMethod(runner, "launchLocked",
                ReflectionHelpers.ClassParameter.from(long.class, epoch),
                ReflectionHelpers.ClassParameter.from(AlphaLocalAgentRunner.LaunchInputs.class,
                    new AlphaLocalAgentRunner.LaunchInputs(Map.of("ALPHA_LLM_MODE", "own-key"), null, original)));
            var status = runner.statusJson();
            assertEquals("failed", status.getString("state"));
            assertEquals("config", status.getString("failure"));
            assertTrue(status.getString("error").contains("provider key"));
            assertFalse(status.toString().contains("fake-first"));
            assertFalse(status.toString().contains("fake-second"));
            assertFalse(runner.isRunning());
        } finally {
            assertTrue(runner.stopAndAwait(5_000L));
        }
    }

    @Test
    public void implicitKeyReuseRequiresAnUnchangedProviderAndEndpoint() throws Exception {
        AlphaDirectConfigStore.saveLlm(app, new JSONObject().put("provider", "custom")
            .put("baseUrl", "https://one.example/v1").put("model", "small").put("apiKey", "first"));
        AlphaDirectConfigStore.saveLlm(app, new JSONObject().put("baseUrl", "https://one.example/v1/").put("model", "large"));
        assertThrows(IllegalArgumentException.class, () -> AlphaDirectConfigStore.saveLlm(app,
            new JSONObject().put("baseUrl", "https://two.example/v1").put("apiKey", "")));
        assertThrows(IllegalArgumentException.class, () -> AlphaDirectConfigStore.saveLlm(app,
            new JSONObject().put("enabled", false).put("baseUrl", "https://one.example/v2")));
        assertThrows(IllegalArgumentException.class, () -> AlphaDirectConfigStore.saveLlm(app,
            new JSONObject().put("provider", "openai")));
        assertThrows(IllegalArgumentException.class, () -> AlphaDirectConfigStore.saveLlm(app,
            new JSONObject().put("provider", "openai").put("apiKey", "second")));
        assertEquals("first", AlphaDirectConfigStore.loadActiveLlm(app).apiKey());
        AlphaDirectConfigStore.saveLlm(app, new JSONObject().put("baseUrl", "https://two.example/v1").put("apiKey", "second"));
        assertEquals("second", AlphaDirectConfigStore.loadActiveLlm(app).apiKey());

        AlphaDirectConfigStore.saveVoice(app, new JSONObject().put("provider", "cartesia").put("apiKey", "voice-one"));
        AlphaDirectConfigStore.saveVoice(app, new JSONObject().put("voiceId", "new-voice"));
        assertThrows(IllegalArgumentException.class, () -> AlphaDirectConfigStore.saveVoice(app,
            new JSONObject().put("provider", "elevenlabs")));
        assertThrows(IllegalArgumentException.class, () -> AlphaDirectConfigStore.saveVoice(app,
            new JSONObject().put("provider", "unsupported").put("apiKey", "voice-two")));
        assertEquals("voice-one", AlphaDirectConfigStore.loadActiveVoice(app).apiKey());
        AlphaDirectConfigStore.saveVoice(app, new JSONObject().put("provider", "elevenlabs").put("apiKey", "voice-two"));
        assertEquals("voice-two", AlphaDirectConfigStore.loadActiveVoice(app).apiKey());
    }

    @Test
    public void directConfigStoreEncryptsAtRestRedactsSecretsAndValidatesInput() throws Exception {
        JSONObject savedLlm = AlphaDirectConfigStore.saveLlm(app, new JSONObject()
            .put("enabled", true)
            .put("provider", "openai")
            .put("baseUrl", "https://api.openai.com/v1/")
            .put("model", "gpt-4o-mini")
            .put("apiKey", "sk-live-secret-token-9876"));
        assertTrue(savedLlm.getBoolean("enabled"));
        assertTrue(savedLlm.getBoolean("configured"));
        assertEquals("openai", savedLlm.getString("provider"));
        assertEquals("https://api.openai.com/v1", savedLlm.getString("baseUrl"));
        assertEquals("gpt-4o-mini", savedLlm.getString("model"));
        assertEquals("sk-l...9876", savedLlm.getString("maskedKey"));
        assertEquals(1L, savedLlm.getLong("version"));
        assertFalse(savedLlm.toString().contains("sk-live-secret-token-9876"));

        File encFile = new File(new File(app.getNoBackupFilesDir(), "direct-config"), "config.enc");
        assertTrue(encFile.isFile());
        String rawDisk = new String(Files.readAllBytes(encFile.toPath()), StandardCharsets.UTF_8);
        assertFalse(rawDisk.contains("sk-live-secret-token-9876"));

        AlphaDirectConfigStore.LlmConfig active = AlphaDirectConfigStore.loadActiveLlm(app);
        assertNotNull(active);
        assertEquals("sk-live-secret-token-9876", active.apiKey());
        assertFalse(active.toString().contains("sk-live-secret-token-9876"));

        JSONObject updatedModelOnly = AlphaDirectConfigStore.saveLlm(app, new JSONObject()
            .put("enabled", true)
            .put("model", "gpt-5-mini"));
        assertEquals("gpt-5-mini", updatedModelOnly.getString("model"));
        assertEquals(2L, updatedModelOnly.getLong("version"));
        AlphaDirectConfigStore.LlmConfig reloaded = AlphaDirectConfigStore.loadActiveLlm(app);
        assertNotNull(reloaded);
        assertEquals("sk-live-secret-token-9876", reloaded.apiKey());
        assertEquals(2L, reloaded.version());

        JSONObject savedVoice = AlphaDirectConfigStore.saveVoice(app, new JSONObject()
            .put("enabled", true)
            .put("provider", "cartesia")
            .put("modelId", "sonic-3.5")
            .put("voiceId", "voice-uuid-1")
            .put("apiKey", "sk_car_voice_secret_4321"));
        assertTrue(savedVoice.getBoolean("configured"));
        assertEquals("cartesia", savedVoice.getString("provider"));
        assertFalse(savedVoice.toString().contains("sk_car_voice_secret_4321"));
        AlphaDirectConfigStore.VoiceConfig voice = AlphaDirectConfigStore.loadActiveVoice(app);
        assertNotNull(voice);
        assertEquals("cartesia", voice.provider());
        assertTrue(voice.isUsable());
        assertFalse(voice.toString().contains("sk_car_voice_secret_4321"));

        AlphaDirectConfigStore.clearLlm(app);
        assertNull(AlphaDirectConfigStore.loadActiveLlm(app));
        assertNotNull(AlphaDirectConfigStore.loadActiveVoice(app));

        AlphaDirectConfigStore.clearVoice(app);
        assertNull(AlphaDirectConfigStore.loadActiveVoice(app));
        assertFalse(encFile.exists());

        try {
            AlphaDirectConfigStore.saveLlm(app, new JSONObject()
                .put("enabled", true)
                .put("baseUrl", "http://insecure.example.com/v1")
                .put("model", "gpt-4o-mini")
                .put("apiKey", "sk-valid-key-1234"));
            fail("Expected HTTP baseUrl rejection");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("HTTPS"));
        }

        try {
            AlphaDirectConfigStore.saveLlm(app, new JSONObject()
                .put("enabled", true)
                .put("baseUrl", "https://api.openai.com/v1")
                .put("model", "gpt-4o-mini")
                .put("apiKey", "bad key with spaces"));
            fail("Expected whitespace API key rejection");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("ASCII"));
        }

        byte[] ciphertext = AlphaDirectConfigStore.encryptWithKey(testKey, "hello".getBytes(StandardCharsets.UTF_8));
        ciphertext[ciphertext.length - 1] ^= (byte) 0xFF;
        try {
            AlphaDirectConfigStore.decryptWithKey(testKey, ciphertext);
            fail("Expected AEAD tag verification failure");
        } catch (GeneralSecurityException expected) {
        }
    }

    @Test
    public void voiceRemovalMatchesTheReviewedKeyAndProviderBeforeClearingOnlyVoice() throws Exception {
        var policy = AlphaSuitePolicy.defaults();
        String settings = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;
        String method = "clearVoiceConfigIfCurrent";
        var saved = new JSONObject()
            .put("enabled", true)
            .put("provider", "openai")
            .put("modelId", "gpt-4o-mini-tts")
            .put("voiceId", "coral")
            .put("apiKey", "sk-v-second-9876");
        AlphaDirectConfigStore.saveVoice(app, saved);
        AlphaDirectConfigStore.saveLlm(app, new JSONObject()
            .put("provider", "cerebras").put("baseUrl", "https://api.cerebras.ai/v1")
            .put("model", "qwen-3.8-27b").put("apiKey", "csk-text-fixture"));
        var denied = AlphaCorePluginDispatch.invokeSyncJson(
            app, policy, "ai.alphacompute.native.browser", "ElizaDirectVoice", method, saved.toString());
        assertEquals("UNAUTHORIZED", new JSONObject(denied).getString("error"));
        for (var invalid : new JSONObject[] {
            new JSONObject(),
            new JSONObject(saved.toString()).put("apiKey", "sk-v-first-9876"),
            new JSONObject(saved.toString()).put("provider", "cartesia"),
            new JSONObject(saved.toString()).put("modelId", "other"),
            new JSONObject(saved.toString()).put("voiceId", "other"),
            new JSONObject(saved.toString()).put("enabled", false)
        }) {
            var refused = AlphaCorePluginDispatch.invokeSyncJson(
                app, policy, settings, "ElizaDirectVoice", method, invalid.toString());
            assertFalse(new JSONObject(refused).getBoolean("ok"));
            assertFalse(refused.contains("sk-v-first-9876") || refused.contains("sk-v-second-9876"));
            assertEquals("sk-v-second-9876", AlphaDirectConfigStore.loadActiveVoice(app).apiKey());
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            var cleared = AlphaCorePluginDispatch.invokeSyncJson(
                app, policy, settings, "ElizaDirectVoice", method, saved.toString());
            assertFalse(cleared.contains("sk-v-second-9876"));
            var result = new JSONObject(cleared).getJSONObject("result");
            assertTrue(result.getBoolean("ok"));
            var config = result.getJSONObject("config");
            assertFalse(config.getBoolean("configured") || config.getBoolean("hasApiKey") || config.getBoolean("enabled"));
            assertNull(AlphaDirectConfigStore.loadActiveVoice(app));
            assertEquals("csk-text-fixture", AlphaDirectConfigStore.loadActiveLlm(app).apiKey());
        }
    }

    @Test
    public void corePluginDispatchWiresDirectLlmVoiceAndPreservesCheckoutCaller() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String settingsPkg = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;

        assertTrue(AlphaPlatformBrokerService.isDirectConfigControlAllowed(settingsPkg));
        assertTrue(AlphaPlatformBrokerService.isDirectConfigControlAllowed(AlphaIpcContract.CORE_PACKAGE));
        assertFalse(AlphaPlatformBrokerService.isDirectConfigControlAllowed("ai.alphacompute.native.browser"));

        var original = new JSONObject()
            .put("enabled", true)
            .put("provider", "cerebras")
            .put("baseUrl", "https://api.cerebras.ai/v1")
            .put("model", "qwen-3.8-27b")
            .put("apiKey", "csk-secret-key-5566");
        String saveLlmReplyRaw = AlphaCorePluginDispatch.invokeSyncJson(
            app, policy, settingsPkg, "ElizaDirectLlm", "saveConfig", original.toString());
        JSONObject saveLlmReply = new JSONObject(saveLlmReplyRaw);
        assertTrue(saveLlmReply.getBoolean("ok"));
        assertFalse(saveLlmReplyRaw.contains("csk-secret-key-5566"));
        JSONObject llmResult = saveLlmReply.getJSONObject("result");
        assertTrue(llmResult.getBoolean("ok"));
        assertTrue(llmResult.getJSONObject("config").getBoolean("configured"));
        assertEquals("csk-...5566", llmResult.getJSONObject("config").getString("maskedKey"));

        String getLlmReplyRaw = AlphaCorePluginDispatch.invokeSyncJson(
            app,
            policy,
            settingsPkg,
            "ElizaDirectLlm",
            "getConfig",
            "{}"
        );
        JSONObject getLlmReply = new JSONObject(getLlmReplyRaw);
        assertTrue(getLlmReply.getBoolean("ok"));
        assertEquals("cerebras", getLlmReply.getJSONObject("result").getString("provider"));
        assertFalse(getLlmReplyRaw.contains("csk-secret-key-5566"));

        String saveVoiceReplyRaw = AlphaCorePluginDispatch.invokeSyncJson(
            app,
            policy,
            settingsPkg,
            "ElizaDirectVoice",
            "saveVoiceConfig",
            new JSONObject()
                .put("enabled", true)
                .put("provider", "openai")
                .put("modelId", "gpt-4o-mini-tts")
                .put("voiceId", "coral")
                .put("apiKey", "sk-voice-secret-8899")
                .toString()
        );
        JSONObject saveVoiceReply = new JSONObject(saveVoiceReplyRaw);
        assertTrue(saveVoiceReply.getBoolean("ok"));
        assertFalse(saveVoiceReplyRaw.contains("sk-voice-secret-8899"));
        assertTrue(saveVoiceReply.getJSONObject("result").getJSONObject("config").getBoolean("configured"));

        String getVoiceReplyRaw = AlphaCorePluginDispatch.invokeSyncJson(
            app,
            policy,
            settingsPkg,
            "ElizaDirectVoice",
            "getDirectVoiceConfig",
            "{}"
        );
        JSONObject getVoiceReply = new JSONObject(getVoiceReplyRaw);
        assertTrue(getVoiceReply.getBoolean("ok"));
        assertEquals("openai", getVoiceReply.getJSONObject("result").getString("provider"));

        var newer = new JSONObject(original.toString()).put("apiKey", "csk-replacement-5566");
        AlphaDirectConfigStore.saveLlm(app, newer);
        String guarded = "clearConfigIfCurrent";
        var denied = AlphaCorePluginDispatch.invokeSyncJson(
            app, policy, "ai.alphacompute.native.browser", "ElizaDirectLlm", guarded, newer.toString());
        assertEquals("UNAUTHORIZED", new JSONObject(denied).getString("error"));
        for (var invalid : new JSONObject[] {
            original, new JSONObject(), new JSONObject(newer.toString()).put("model", "different"),
            new JSONObject(newer.toString()).put("baseUrl", "https://other.example/v1"),
            new JSONObject(newer.toString()).put("provider", "custom")
        }) {
            var refused = AlphaCorePluginDispatch.invokeSyncJson(
                app, policy, settingsPkg, "ElizaDirectLlm", guarded, invalid.toString());
            assertFalse(new JSONObject(refused).getBoolean("ok"));
            assertFalse(refused.contains("csk-secret-key-5566") || refused.contains("csk-replacement-5566"));
            assertEquals("csk-replacement-5566", AlphaDirectConfigStore.loadActiveLlm(app).apiKey());
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            var cleared = AlphaCorePluginDispatch.invokeSyncJson(
                app, policy, settingsPkg, "ElizaDirectLlm", guarded, newer.toString());
            assertFalse(cleared.contains("csk-replacement-5566"));
            var empty = new JSONObject(cleared).getJSONObject("result").getJSONObject("config");
            assertFalse(empty.getBoolean("configured"));
            assertFalse(empty.getBoolean("hasApiKey"));
            assertFalse(empty.getBoolean("enabled"));
            assertNull(AlphaDirectConfigStore.loadActiveLlm(app));
            assertEquals("sk-voice-secret-8899", AlphaDirectConfigStore.loadActiveVoice(app).apiKey());
        }
        AlphaDirectConfigStore.saveLlm(app, original);

        String clearVoiceRaw = AlphaCorePluginDispatch.invokeSyncJson(
            app,
            policy,
            settingsPkg,
            "ElizaDirectVoice",
            "saveVoiceConfig",
            new JSONObject()
                .put("enabled", false)
                .put("clearKey", true)
                .put("preferredProvider", "auto")
                .toString()
        );
        assertTrue(new JSONObject(clearVoiceRaw).getBoolean("ok"));
        assertNull(AlphaDirectConfigStore.loadActiveVoice(app));

        String clearLlmRaw = AlphaCorePluginDispatch.invokeSyncJson(
            app,
            policy,
            settingsPkg,
            "ElizaDirectLlm",
            "clearConfig",
            "{}"
        );
        assertTrue(new JSONObject(clearLlmRaw).getBoolean("ok"));
        assertNull(AlphaDirectConfigStore.loadActiveLlm(app));

        String openExternalRaw = AlphaCorePluginDispatch.invokeSyncJson(
            app,
            policy,
            settingsPkg,
            "ElizaCloud",
            "openExternal",
            new JSONObject().put("url", "https://checkout.stripe.com/c/pay/cs_test_123").toString()
        );
        JSONObject openExternal = new JSONObject(openExternalRaw);
        assertTrue(openExternal.getBoolean("ok"));
        assertEquals(settingsPkg, BillingReturn.consumeCheckoutCaller());
        Intent opened = Shadows.shadowOf(app).getNextStartedActivity();
        assertNotNull(opened);
        assertEquals(Intent.ACTION_VIEW, opened.getAction());
    }

    @Test
    public void byokModeRoutesLocalRunnerWithOwnKeyLaunchDocAndKeepsSecretsOffDisk() throws Exception {
        assertTrue(AlphaPreferencesProvider.writeForCore(app, AlphaIpcContract.KEY_LLM_MODE, "own-key"));
        assertTrue(AlphaAgentService.isOwnKeyLlmMode(app));
        assertFalse(AlphaAgentService.hasDirectLlmConfig(app));
        assertFalse(AlphaAgentService.shouldUseLocalRunner(app));

        AlphaDirectConfigStore.saveLlm(app, new JSONObject()
            .put("enabled", true)
            .put("provider", "openai")
            .put("baseUrl", "https://api.openai.com/v1")
            .put("model", "gpt-4o-mini")
            .put("apiKey", "sk-byok-launch-secret-7788"));
        AlphaDirectConfigStore.saveVoice(app, new JSONObject()
            .put("enabled", true)
            .put("provider", "cartesia")
            .put("modelId", "sonic-3.5")
            .put("voiceId", "voice-123")
            .put("apiKey", "sk_car_voice_launch_secret_3344"));

        assertTrue(AlphaAgentService.hasDirectLlmConfig(app));
        assertTrue(AlphaAgentService.shouldUseLocalRunner(app));

        AlphaDirectConfigStore.LlmConfig directLlm = AlphaDirectConfigStore.loadActiveLlm(app);
        AlphaDirectConfigStore.VoiceConfig directVoice = AlphaDirectConfigStore.loadActiveVoice(app);
        assertNotNull(directLlm);
        assertNotNull(directVoice);

        Map<String, String> variables = Map.of("ALPHA_LLM_MODE", "own-key");

        byte[] stdinFrame = LaunchFrame.first(
            LaunchFrame.newToken(),
            42L,
            new LaunchFrame.Credential(directLlm.version(), directLlm.apiKey()),
            null
        ).encode();
        String stdinText = new String(stdinFrame, StandardCharsets.UTF_8);
        assertTrue(stdinText.contains("sk-byok-launch-secret-7788"));
        assertFalse(stdinText.contains(directVoice.apiKey()));

        JSONObject hostJson = new JSONObject("{\"embeddings\":\"none\",\"persistMemory\":true}");
        JSONObject characterJson = new JSONObject("{\"name\":\"Alpha\"}");
        JSONObject policyJson = new JSONObject("{\"actions\":{\"allowed\":[]},\"plugins\":{\"load\":[]}}");
        String launchJson = AlphaLocalAgentRunner.buildLocalLaunchDocument(
            hostJson,
            characterJson,
            policyJson,
            Optional.empty(),
            variables,
            new ai.eliza.os.agent.AgentConfig.GoogleConsent(true, false, true),
            directLlm,
            new AgentCredentials.Account("alice", "org")
        );
        assertFalse(launchJson.contains("sk-byok-launch-secret-7788"));
        assertFalse(launchJson.contains("sk_car_voice_launch_secret_3344"));
        JSONObject parsedDoc = new JSONObject(launchJson);
        assertTrue(parsedDoc.getJSONObject("google").getBoolean("gmailChanges"));
        assertFalse(parsedDoc.getJSONObject("google").getBoolean("calendarEdits"));
        assertTrue(parsedDoc.getJSONObject("google").getBoolean("driveChanges"));
        assertEquals("alice", parsedDoc.getJSONObject("account").getString("userId"));
        assertEquals("org", parsedDoc.getJSONObject("account").getString("organizationId"));
        JSONObject model = parsedDoc.getJSONObject("model");
        assertEquals("own-key", model.getString("backend"));
        assertEquals("https://api.openai.com/v1", model.getString("ownKeyBaseUrl"));
        assertEquals("gpt-4o-mini", model.getString("ownKeySmall"));
        assertEquals("gpt-4o-mini", model.getString("ownKeyLarge"));

        String localLaunchJson = AlphaLocalAgentRunner.buildLocalLaunchDocument(
            hostJson,
            characterJson,
            policyJson,
            Optional.empty(),
            Map.of(),
            null,
            null,
            null
        );
        assertFalse(new JSONObject(localLaunchJson).has("account"));
        assertEquals("none", new JSONObject(localLaunchJson).getJSONObject("model").getString("backend"));

        AlphaLocalAgentRunner runner = AlphaLocalAgentRunner.shared(app);
        runner.requestLaunch(variables, null, directLlm, AlphaLocalAgentRunner.LaunchReason.START);
        assertEquals("own-key", runner.activeLaunchMode());
        assertEquals(directLlm.version(), runner.activeDirectLlmVersion());
        assertEquals("own-key", runner.statusJson().getString("mode"));
        runner.stop();
        assertEquals("local", runner.activeLaunchMode());
        assertEquals(0L, runner.activeDirectLlmVersion());
    }
}
