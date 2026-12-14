// spec/app/account/signIn.md, "Story: Choose how to sign in"; spec/app/account/session.md, "Story: Hold the account signed in"
package ai.alphacompute.alphaphone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.eliza.plugins.signin.CredentialPolicy;
import ai.eliza.plugins.signin.DeviceCredentialStore;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.plugins.signin.DeviceKeyClient;
import ai.eliza.plugins.signin.SignInReadiness;
import android.app.Application;
import android.content.Context;
import com.getcapacitor.CapConfig;
import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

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

    // spec/app/account/session.md, "Sign-out is reviewed for the account signed in, with nothing else under way and the phone's store not being read"
    @Test public void settingsCannotSignOutWithoutTheReviewedCredential() throws Exception {
        AlphaCoreSignInHost host = AlphaCoreSignInHost.shared(RuntimeEnvironment.getApplication());
        java.util.concurrent.atomic.AtomicReference<String> failure = new java.util.concurrent.atomic.AtomicReference<>();
        host.dispatch(AlphaHeadlessViewOpenHandler.OS_SETTINGS_PACKAGE, "signOut", new JSONObject(),
            reply -> org.junit.Assert.fail("unreviewed sign-out"), (code, message) -> failure.set(code));
        assertEquals("wrong-account", failure.get());
    }

    // The JVM host has no packaged capacitor.config.json. Keep plugin dispatch and custody real.
    @Implements(value = CapConfig.class, isInAndroidSdk = false)
    public static final class SignInConfig {
        @Implementation protected static CapConfig loadDefault(Context context) throws JSONException {
            JSONObject production = new JSONObject().put("name", "production")
                .put("apiOrigin", BuildConfig.CLOUD_API_ORIGIN).put("appLinkHost", BuildConfig.CLOUD_APP_LINK_HOST)
                .put("redirectPath", "/alphaphone/auth/callback");
            JSONObject signIn = new JSONObject().put("clientId", BuildConfig.APPLICATION_ID)
                .put("googleMode", "browser").put("environments", new JSONArray().put(production));
            return new CapConfig.Builder(context).setPluginsConfiguration(new JSONObject().put("ElizaSignIn", signIn)).create();
        }
    }

    @Implements(value = SignInReadiness.class, isInAndroidSdk = false)
    public static final class OfflineReadiness {
        @Implementation protected void load() {}
    }

    @Implements(value = DeviceKeyClient.class, isInAndroidSdk = false)
    public static final class OfflineKeyClient {
        @Implementation protected void settleDuties() {}
        @Implementation protected void renewIfDue() {}
    }

    private static JSONObject signOut(AlphaCoreSignInHost host, String credentialId) throws JSONException {
        JSONObject args = new JSONObject().put("environment", "production").put("expectedCredentialId", credentialId);
        // Enter below the Settings preflight so only the plugin can reject a stale confirmation.
        return new JSONObject(host.invokeSync(AlphaIpcContract.CORE_PACKAGE, "signOut", args.toString()));
    }

    @Config(shadows = {AlphaAgentServiceLocalHandoffTest.TestSlots.class, SignInConfig.class,
        OfflineReadiness.class, OfflineKeyClient.class}, instrumentedPackages = "ai.eliza.plugins.securestore.nativeonly")
    // spec/app/account/session.md, "Story: Sign out"
    @Test public void signOutRequiresFreshConfirmationAfterTheSameAccountRenewsItsCredential() throws Exception {
        Application app = RuntimeEnvironment.getApplication();
        var host = new AlphaCoreSignInHost(app);
        var custody = DeviceCustody.cloud(app, BuildConfig.CLOUD_API_ORIGIN);
        var store = custody.credentials();
        var owner = new CredentialPolicy.Account("alice", "first");
        long expires = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30);
        int attempt = store.beginSignIn();
        var initial = new DeviceCredentialStore.Token("reviewed", "fixture-key", owner, expires,
            new DeviceCredentialStore.LeaseSecret("fixture-lease", expires));
        assertEquals(DeviceCredentialStore.Kept.KEPT, store.tokenAnswered(attempt, initial));
        assertEquals(DeviceCredentialStore.Outcome.ACCEPTED, store.acknowledged(attempt, initial.credentialId(), expires));
        var renewal = store.beginRenewal();
        assertNotNull(renewal);
        // Even a matching ID cannot cancel a replacement already in progress.
        assertEquals("wrong-account", signOut(host, initial.credentialId()).getString("error"));
        assertEquals(initial.credentialId(), store.current().credentialId());
        var replacement = new DeviceCredentialStore.Token("renewed", "fixture-renewed", owner, expires);
        assertEquals(DeviceCredentialStore.Kept.KEPT, store.tokenAnswered(renewal.attempt(), replacement));
        assertEquals(DeviceCredentialStore.Outcome.ACCEPTED,
            store.acknowledged(renewal.attempt(), replacement.credentialId(), expires));
        assertTrue(custody.session().grant(owner, "fixture-access", "fixture-refresh", expires));

        var active = store.current();
        assertEquals(replacement.credentialId(), active.credentialId());
        var duties = store.owed();
        assertEquals("wrong-account", signOut(host, initial.credentialId()).getString("error"));
        assertEquals(active, store.current());
        assertEquals("fixture-access", custody.session().accessToken());
        assertEquals(duties, store.owed());

        JSONObject confirmed = signOut(host, replacement.credentialId());
        assertFalse(confirmed.getJSONObject("account").getBoolean("signedIn"));
        assertNull(store.current());
        assertNull(custody.session().accessToken());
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
