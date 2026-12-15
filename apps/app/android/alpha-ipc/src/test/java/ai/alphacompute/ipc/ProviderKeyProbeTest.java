// spec/app/account/provider.md, "Story: Use my own key"
package ai.alphacompute.ipc;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public final class ProviderKeyProbeTest {
    @Test public void aSuccessfulHttpStatusAloneCannotVerifyAKey() {
        for (String malformed : new String[] {"", "<html>Sign in</html>", "null", "{}", "{\"data\":[]}",
            "{\"data\":[false]}", "{\"data\":[{\"id\":\"\"}]}", "{\"data\":[{\"id\":\"voice\"}]} extra",
            "{\"error\":\"no access\",\"data\":[{\"id\":\"voice\"}]}"}) {
            assertFalse(ProviderKeyProbe.catalogue(malformed));
        }
        assertTrue(ProviderKeyProbe.catalogue("{\"object\":\"list\",\"data\":[{\"id\":\"qwen-3.8-27b\"}]}"));
        assertTrue(ProviderKeyProbe.catalogue("{\"has_more\":true,\"data\":[{\"id\":\"" + ProviderKeyProbe.VOICE_ID + "\"}]}"));
    }
}
