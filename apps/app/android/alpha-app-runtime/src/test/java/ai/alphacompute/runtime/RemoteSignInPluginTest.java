// spec/app/account/session.md, "Story: Hold the account signed in"; spec/app/account/signIn.md, "Story: Choose how to sign in"
package ai.alphacompute.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.getcapacitor.JSObject;
import org.json.JSONObject;
import org.junit.Test;

/** Verifies thin-app {@link RemoteSignInPlugin} status and failure normalization against {@code @elizaos/os-bridges} wire schemas. */
public final class RemoteSignInPluginTest {
    @Test public void normalizeStatusReplyRejectsMissingOrNonPositiveKeyExpiry() throws Exception {
        JSObject missingExpiry = new JSObject()
            .put("environment", "production")
            .put("methodsKnown", true)
            .put("email", true)
            .put("sms", false)
            .put("google", true)
            .put("googleMode", "browser")
            .put("account", new JSObject()
                .put("signedIn", true)
                .put("userId", "user-1")
                .put("organizationId", "org-1")
                .put("credentialId", "cred-1"));
        JSONObject normalizedMissing = RemoteSignInPlugin.normalizeStatusReply(missingExpiry).getJSONObject("account");
        assertFalse(normalizedMissing.getBoolean("signedIn"));
        assertFalse(normalizedMissing.has("keyExpiresAt"));

        JSObject zeroExpiry = new JSObject(missingExpiry.toString());
        zeroExpiry.getJSONObject("account").put("keyExpiresAt", 0L);
        JSONObject normalizedZero = RemoteSignInPlugin.normalizeStatusReply(zeroExpiry).getJSONObject("account");
        assertFalse(normalizedZero.getBoolean("signedIn"));

        JSObject validExpiry = new JSObject(missingExpiry.toString());
        validExpiry.getJSONObject("account").put("keyExpiresAt", 1_900_000_000_000L);
        JSONObject normalizedValid = RemoteSignInPlugin.normalizeStatusReply(validExpiry).getJSONObject("account");
        assertTrue(normalizedValid.getBoolean("signedIn"));
        assertEquals(1_900_000_000_000L, normalizedValid.getLong("keyExpiresAt"));
    }

    @Test public void normalizeFailureCodeMapsLegacyPascalCaseToFailureWire() {
        assertEquals("rejected", RemoteSignInPlugin.normalizeFailureCode("Rejected", "rejected"));
        assertEquals("unavailable", RemoteSignInPlugin.normalizeFailureCode("Unavailable", "rejected"));
        assertEquals("unavailable", RemoteSignInPlugin.normalizeFailureCode("SignInUnavailable", "rejected"));
        assertEquals("unavailable", RemoteSignInPlugin.normalizeFailureCode("MalformedSignInReply", "rejected"));
        assertEquals("expired", RemoteSignInPlugin.normalizeFailureCode("expired", "rejected"));
        assertEquals("busy", RemoteSignInPlugin.normalizeFailureCode("busy", "rejected"));
        assertEquals("rejected", RemoteSignInPlugin.normalizeFailureCode(null, "rejected"));
    }
}
