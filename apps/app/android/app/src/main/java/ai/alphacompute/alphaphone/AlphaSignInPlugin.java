package ai.alphacompute.alphaphone;

import android.content.Context;

import ai.eliza.plugins.signin.CredentialPolicy;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.plugins.signin.ElizaSignInPlugin;
import ai.eliza.plugins.signin.SignInCustody;
import ai.eliza.plugins.signin.SignInRegistration;

import com.getcapacitor.JSObject;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import java.util.concurrent.CompletableFuture;

/** Both Launcher and Core must remove only the sign-in the owner reviewed. */
@CapacitorPlugin(name = "ElizaSignIn")
public class AlphaSignInPlugin extends ElizaSignInPlugin {
    private volatile Binding binding;

    private record Binding(Context app, SignInRegistration registration, SignInCustody custody) {}

    @Override protected SignInCustody custody(Context context, SignInRegistration registration) {
        SignInCustody custody = super.custody(context, registration);
        binding = new Binding(context.getApplicationContext(), registration, custody);
        return custody;
    }

    // spec/app/account/session.md, "Confirming waits for a turn in flight, holds the agent, then asks the phone to remove the sign-in, and only the phone's answer signs out"
    @Override @PluginMethod public void signOut(PluginCall call) {
        Binding host = binding;
        String expected = call.getString("expectedCredentialId");
        var environment = host == null ? null : host.registration().environment(call.getString("environment"));
        if (environment == null || expected == null || expected.isBlank()) {
            call.reject("Review the current account before signing out", "wrong-account");
            return;
        }
        CompletableFuture.supplyAsync(() -> removeReviewed(host, environment, expected))
            .whenComplete((removed, failure) -> {
                if (failure != null) {
                    call.reject("Sign-out could not be confirmed", "unavailable");
                } else if (!removed) {
                    call.reject("Review the current account before signing out", "wrong-account");
                } else {
                    call.resolve(new JSObject().put("account", new JSObject().put("signedIn", false)));
                }
            });
    }

    private static boolean removeReviewed(Binding host, SignInRegistration.Environment environment, String expected) {
        var cloud = DeviceCustody.cloud(host.app(), environment.apiOrigin);
        // Use AccountSession's lock order. The SDK exposes the credential store's
        // monitor through mailCommitLock. Keep the comparison, session drop and
        // removal together, even when a replacement belongs to the same user.
        synchronized (cloud.session()) {
            synchronized (cloud.mailCommitLock()) {
                var state = cloud.credentials().state();
                if (!(state.attempt() instanceof CredentialPolicy.Attempt.NoAttempt)
                    || !(state.custody() instanceof CredentialPolicy.Custody.Active active)
                    || !expected.equals(active.credentialId())) return false;
                host.custody().signOut(environment);
                return cloud.credentials().state().custody() instanceof CredentialPolicy.Custody.SignedOut;
            }
        }
    }
}
