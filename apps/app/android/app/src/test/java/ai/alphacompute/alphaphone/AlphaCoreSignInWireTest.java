// spec/app/account/signIn.md, "Story: Choose how to sign in"; spec/app/account/session.md, "Story: Hold the account signed in"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.AlphaIpcContract;
import android.app.Application;
import java.lang.reflect.Field;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/** Verifies AlphaCore sign-in event wire payloads, failure normalization, and lazy host plugin initialization. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35)
public final class AlphaCoreSignInWireTest {
    @Test public void observedSignInReceiptMatchesOsBridgesSchema() throws Exception {
        assertNull(AlphaCorePluginDispatch.observedSignInReceipt(null));
        assertNull(AlphaCorePluginDispatch.observedSignInReceipt("   "));

        JSONObject first = AlphaCorePluginDispatch.observedSignInReceipt("cred-1");
        JSONObject second = AlphaCorePluginDispatch.observedSignInReceipt("cred-2");
        assertNotNull(first);
        assertNotNull(second);
        assertTrue(first.getInt("request") > 0);
        assertTrue(first.getInt("attempt") > 0);
        assertTrue(second.getInt("request") > first.getInt("request"));
        assertTrue(second.getInt("attempt") > first.getInt("attempt"));
        assertEquals("signed-in-as", first.getString("verdict"));
        assertEquals("cred-1", first.getString("credentialId"));
        assertEquals("not-requested", first.getString("google"));
    }

    @Test public void retirementInvalidatesLiveObserversWithoutSettlingAnInteractiveSignIn() throws Exception {
        var host = AlphaCoreSignInHost.shared(RuntimeEnvironment.getApplication());
        var seen = new java.util.ArrayList<String>();
        try (var ignored = host.subscribe((name, payload) -> {
            assertEquals(0, payload.length());
            seen.add(name);
        })) {
            AlphaCoreSignInHost.credentialRetired();
        }
        AlphaCoreSignInHost.credentialRetired();
        assertEquals(java.util.List.of(AlphaIpcContract.CREDENTIAL_RETIRED), seen);
    }

    @Test public void settingsCannotSignOutWithoutTheReviewedCredential() throws Exception {
        AlphaCoreSignInHost host = AlphaCoreSignInHost.shared(RuntimeEnvironment.getApplication());
        java.util.concurrent.atomic.AtomicReference<String> failure = new java.util.concurrent.atomic.AtomicReference<>();
        host.dispatch(AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE, "signOut", new JSONObject(),
            reply -> org.junit.Assert.fail("unreviewed sign-out"), (code, message) -> failure.set(code));
        assertEquals("wrong-account", failure.get());
    }

    @Test public void subscribingToSignInHostDoesNotEagerlyLoadHeadlessPlugin() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        AlphaCoreSignInHost host = AlphaCoreSignInHost.shared(app);
        AutoCloseable sub = host.subscribe((eventName, data) -> {});
        try {
            Field plugin = AlphaCoreSignInHost.class.getDeclaredField("plugin");
            plugin.setAccessible(true);
            assertNull(plugin.get(host));
        } finally {
            sub.close();
        }
    }

    @Test public void normalizesSignInHostFailureCodesToLowercaseWireValues() {
        assertEquals("rejected", AlphaCoreSignInHost.normalizeWireFailureCode("Rejected", "rejected"));
        assertEquals("rejected", AlphaCoreSignInHost.normalizeWireFailureCode("UNIMPLEMENTED", "rejected"));
        assertEquals("unavailable", AlphaCoreSignInHost.normalizeWireFailureCode("Unavailable", "rejected"));
        assertEquals("unavailable", AlphaCoreSignInHost.normalizeWireFailureCode("SignInUnavailable", "rejected"));
        assertEquals("wrong-code", AlphaCoreSignInHost.normalizeWireFailureCode("wrong-code", "rejected"));
        assertEquals("google-unavailable", AlphaCoreSignInHost.normalizeWireFailureCode("google-unavailable", "rejected"));
        assertEquals("unavailable", AlphaCoreSignInHost.normalizeWireFailureCode("", "unavailable"));
        assertEquals("rejected", AlphaCoreSignInHost.normalizeWireFailureCode("UnexpectedCode", "rejected"));
    }
}
