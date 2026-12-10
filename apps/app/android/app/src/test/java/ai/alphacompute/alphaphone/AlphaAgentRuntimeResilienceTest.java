package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.Test;

public final class AlphaAgentRuntimeResilienceTest {
    @Test
    public void cloudPreferenceChangeStartsStoppedOrFailedAgentOnlyWithCredentials() {
        assertTrue(AlphaAgentService.shouldStartCloudAgentOnPreferenceChange("stopped", true));
        assertTrue(AlphaAgentService.shouldStartCloudAgentOnPreferenceChange("failed", true));
        assertTrue(AlphaAgentService.shouldStartCloudAgentOnPreferenceChange("", true));
        assertTrue(AlphaAgentService.shouldStartCloudAgentOnPreferenceChange(null, true));
        assertFalse(AlphaAgentService.shouldStartCloudAgentOnPreferenceChange("running", true));
        assertFalse(AlphaAgentService.shouldStartCloudAgentOnPreferenceChange("starting", true));
        assertFalse(AlphaAgentService.shouldStartCloudAgentOnPreferenceChange("stopped", false));
        assertFalse(AlphaAgentService.shouldStartCloudAgentOnPreferenceChange("failed", false));
    }

    @Test
    public void directConfigStoreRegeneratesInvalidatedKeystoreKeyOnEncrypt() throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance("AES");
        generator.init(256);
        SecretKey freshKey = generator.generateKey();
        AtomicInteger regenerateCalls = new AtomicInteger(0);
        byte[] plaintext = "{\"llm\":{\"provider\":\"openai\"}}".getBytes(StandardCharsets.UTF_8);

        byte[] ciphertext = AlphaDirectConfigStore.encryptWithKeyRecovery(
            () -> {
                throw new InvalidKeyException("Key permanently invalidated after OS update");
            },
            () -> {
                regenerateCalls.incrementAndGet();
                return freshKey;
            },
            plaintext
        );

        assertEquals(1, regenerateCalls.get());
        byte[] decrypted = AlphaDirectConfigStore.decryptWithKey(freshKey, ciphertext);
        assertArrayEquals(plaintext, decrypted);
    }
}
