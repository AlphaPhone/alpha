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
import ai.eliza.os.agent.LaunchFrame;
import android.app.Application;
import android.content.Intent;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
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

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class AlphaDirectConfigAndByokLaunchTest {
    private Application app;
    private SecretKey testKey;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        byte[] keyBytes = new byte[32];
        new SecureRandom().nextBytes(keyBytes);
        testKey = new SecretKeySpec(keyBytes, "AES");
        AlphaDirectConfigStore.setCipherBackendForTest(new AlphaDirectConfigStore.CipherBackend() {
            @Override public byte[] encrypt(byte[] plaintext) throws GeneralSecurityException {
                return AlphaDirectConfigStore.encryptWithKey(testKey, plaintext);
            }

            @Override public byte[] decrypt(byte[] ciphertext) throws GeneralSecurityException {
                return AlphaDirectConfigStore.decryptWithKey(testKey, ciphertext);
            }
        });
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
        assertEquals("CARTESIA_API_KEY", voice.providerEnvKeyName());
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
    public void corePluginDispatchWiresDirectLlmVoiceAndPreservesCheckoutCaller() throws Exception {
        AlphaSuitePolicy policy = AlphaSuitePolicy.defaults();
        String settingsPkg = AlphaBillingReturnActivity.NATIVE_SETTINGS_PACKAGE;

        assertTrue(AlphaPlatformBrokerService.isDirectConfigControlAllowed(settingsPkg));
        assertTrue(AlphaPlatformBrokerService.isDirectConfigControlAllowed(AlphaIpcContract.CORE_PACKAGE));
        assertFalse(AlphaPlatformBrokerService.isDirectConfigControlAllowed("ai.alphacompute.native.browser"));

        String saveLlmReplyRaw = AlphaCorePluginDispatch.invokeSyncJson(
            app,
            policy,
            settingsPkg,
            "ElizaDirectLlm",
            "saveConfig",
            new JSONObject()
                .put("enabled", true)
                .put("provider", "cerebras")
                .put("baseUrl", "https://api.cerebras.ai/v1")
                .put("model", "qwen-3.8-27b")
                .put("apiKey", "csk-secret-key-5566")
                .toString()
        );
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

        Map<String, String> variables = new LinkedHashMap<>();
        Map<String, String> secretEnv = new LinkedHashMap<>();
        AlphaAgentService.injectDirectVoiceEnvironment(directVoice, variables, secretEnv);
        assertEquals("cartesia", variables.get("ALPHA_DIRECT_VOICE_PROVIDER"));
        assertEquals("sonic-3.5", variables.get("ALPHA_DIRECT_VOICE_MODEL_ID"));
        assertEquals("voice-123", variables.get("ALPHA_DIRECT_VOICE_VOICE_ID"));
        assertFalse(variables.containsValue("sk_car_voice_launch_secret_3344"));
        assertEquals("sk_car_voice_launch_secret_3344", secretEnv.get("CARTESIA_API_KEY"));

        byte[] stdinFrame = LaunchFrame.first(
            LaunchFrame.newToken(),
            42L,
            new LaunchFrame.Credential(directLlm.version(), directLlm.apiKey()),
            null
        ).encode();
        String stdinText = new String(stdinFrame, StandardCharsets.UTF_8);
        assertTrue(stdinText.contains("sk-byok-launch-secret-7788"));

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
        runner.start(variables, null, directLlm, secretEnv, directVoice.updatedAtMs());
        assertEquals("own-key", runner.activeLaunchMode());
        assertEquals(directLlm.version(), runner.activeDirectLlmVersion());
        assertEquals("own-key", runner.statusJson().getString("mode"));
        runner.stop();
        assertEquals("local", runner.activeLaunchMode());
        assertEquals(0L, runner.activeDirectLlmVersion());
    }
}
