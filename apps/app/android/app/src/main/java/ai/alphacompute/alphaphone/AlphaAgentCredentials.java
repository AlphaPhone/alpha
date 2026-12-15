// spec/agent/index.md, "Story: Run Alpha's agent on the phone"
package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.AgentCredentials;
import ai.eliza.os.agent.AgentDirectories;
import ai.eliza.os.agent.LaunchFrame;
import ai.eliza.plugins.signin.CredentialPolicy;
import ai.eliza.plugins.signin.CredentialPolicy.Custody;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCredentialStore;
import ai.eliza.plugins.signin.DeviceCustody;
import android.content.Context;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.UUID;

final class AlphaAgentCredentials implements AgentCredentials {
 private final CredentialReader reader;
 private final AgentCredentials authority;
 private static volatile Launch cloud;

 record Owner(String scope, int generation, String localDirectory) {
  boolean device() { return generation == 0; }
  Path localStateDirectory(Context context) {
   return context.getFilesDir().toPath().resolve("local-state").resolve(localDirectory);
  }
 }
 private record Launch(long epoch, Owner owner) {}

 AlphaAgentCredentials(Context context) {
  Context app = context.getApplicationContext();
  reader = DeviceCustody.reader(app, BuildConfig.CLOUD_API_ORIGIN);
  authority = DeviceCustody.agentCredentials(app, BuildConfig.CLOUD_API_ORIGIN);
 }

 CredentialReader reader() { return reader; }

 @Override public Active current() {
  try {
   return authority.current();
  } catch (Exception unreadable) {
   throw new IllegalStateException("Resident credentials unavailable", unreadable);
  }
 }

 @Override public LaunchFrame.Credential providerKey() throws Exception { return authority.providerKey(); }

 @Override public StorageKey storageKey(Account account, long epoch) throws Exception {
  var active = current();
  if (active == null || !account.equals(active.account())) throw new IllegalStateException("Resident owner changed");
  cloud = new Launch(epoch, signedIn(account.userId(), account.organizationId(), Math.toIntExact(active.ownerGeneration())));
  return authority.storageKey(account, epoch);
 }

 static Owner cloudOwner(long epoch) {
  Launch launch = cloud;
  return launch != null && launch.epoch() == epoch ? launch.owner() : null;
 }

 record PreferenceVisit(String scope, int generation, String credential) {}

 static PreferenceVisit preferenceVisit(Context app) {
  return preferenceVisit(app, null);
 }

 // spec/app/account/records.md, "Story: Restart after a failure that kept records"
 static PreferenceVisit failedLaunchVisit(Context app, long epoch) {
  var launch = cloudOwner(epoch);
  return launch == null ? null : preferenceVisit(app, launch);
 }

 private static PreferenceVisit preferenceVisit(Context app, Owner required) {
  try {
   if (!AlphaApplication.credentialsReady(app)) return null;
   var reader = DeviceCustody.reader(app.getApplicationContext(), BuildConfig.CLOUD_API_ORIGIN);
   if (!(reader instanceof DeviceCredentialStore store)) return null;
   var state = store.state();
   if (!(state.attempt() instanceof CredentialPolicy.Attempt.NoAttempt)) return null;
   if (state.custody() instanceof Custody.Active active
       && active.account().complete() && active.keyExpiresAt() > state.now()) {
    var owner = signedIn(active.account().userId(), active.account().organizationId(), active.ownerGeneration());
    // A renewal can change the visit while keeping the owner generation.
    if (required != null && !required.equals(owner)) return null;
    return new PreferenceVisit(owner.scope(), state.generation(), active.credentialId());
   }
   if (required == null && state.custody() instanceof Custody.SignedOut) {
    return new PreferenceVisit(deviceOwner(app, state.lastVersion()).scope(), state.generation(), "");
   }
  } catch (RuntimeException unavailable) {
   return null;
  }
  return null;
 }

 static Owner owner(Context context) {
  return owner(context, null);
 }

 static Owner owner(Context context, String expectedCredentialId) {
  try {
   if (!AlphaApplication.credentialsReady(context)) return null;
   var reader = DeviceCustody.reader(context.getApplicationContext(), BuildConfig.CLOUD_API_ORIGIN);
   if (!(reader instanceof DeviceCredentialStore store)) return null;
   return owner(context, expectedCredentialId, store.state());
  } catch (RuntimeException unavailable) {
   return null;
  }
 }

 private static Owner owner(Context context, String expectedCredentialId, CredentialPolicy.State state) {
  if (state.custody() instanceof Custody.Active active) {
   if (expectedCredentialId != null && !expectedCredentialId.equals(active.credentialId())) return null;
   if (active.keyExpiresAt() <= state.now()) return expectedCredentialId == null ? deviceOwner(context, state.lastVersion()) : null;
   if (!active.account().complete()) return null;
   return signedIn(active.account().userId(), active.account().organizationId(), active.ownerGeneration());
  }
  return expectedCredentialId == null ? deviceOwner(context, state.lastVersion()) : null;
 }

 // spec/app/account/index.md, "Story: Reopen Alpha"
 static String stopScope(Context context) {
  if (AlphaApplication.credentialsReady(context)
      && DeviceCustody.reader(context.getApplicationContext(), BuildConfig.CLOUD_API_ORIGIN) instanceof DeviceCredentialStore store) {
   var state = store.state();
   var owner = owner(context, null, state);
   if (owner != null) return owner.scope() + ":" + (owner.device() ? state.lastVersion() : owner.generation());
  }
  throw new IllegalStateException("Resident owner unavailable");
 }

 static Account localAccount(Context context, Owner owner) {
  if (owner.device()) return null;
  var reader = DeviceCustody.reader(context.getApplicationContext(), BuildConfig.CLOUD_API_ORIGIN);
  if (reader instanceof DeviceCredentialStore store) {
   var state = store.state();
   if (state.custody() instanceof Custody.Active active && active.account().complete() && active.keyExpiresAt() > state.now()) {
    String user = active.account().userId();
    String organization = active.account().organizationId();
    if (owner.equals(signedIn(user, organization, active.ownerGeneration()))) return new Account(user, organization);
   }
  }
  throw new IllegalStateException("Resident owner changed");
 }

 private static Owner signedIn(String user, String organization, int generation) {
  String scope = AgentDirectories.accountDigest(user, organization);
  return new Owner(scope, generation, scope);
 }

 static synchronized Owner deviceOwner(Context context, int lastVersion) {
  var prefs = context.getSharedPreferences("alpha-agent", Context.MODE_PRIVATE);
  String id = prefs.getString("device-owner", null);
  if (id == null) {
   id = UUID.randomUUID().toString();
   boolean adopt = lastVersion == 0 && Files.isDirectory(
     context.getFilesDir().toPath().resolve("local-state/device"), LinkOption.NOFOLLOW_LINKS);
   if (!prefs.edit().putString("device-owner", id).putBoolean("device-owns-legacy-state", adopt).commit())
    throw new IllegalStateException("Device owner unavailable");
  }
  String scope = AgentDirectories.accountDigest(id, "alpha-device");
  return new Owner(scope, 0, prefs.getBoolean("device-owns-legacy-state", false) ? "device" : scope);
 }
}
