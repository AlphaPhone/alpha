// spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"; spec/app/platform/index.md, "A tap opens what its notice is about only when the phone showed that notice for the account signed in now"
package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.AgentNotices;
import ai.eliza.plugins.notifications.NativeNotificationProjector;
import ai.eliza.plugins.signin.CredentialPolicy.Account;
import ai.eliza.plugins.signin.CredentialPolicy.Notice;
import ai.eliza.plugins.signin.CredentialReader;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.json.JSONArray;

/** The agent's notices in the shade for the account signed in, and the newest tap on one until its app takes it. */
@CapacitorPlugin(name = "AlphaAgentNotices")
public final class AlphaAgentNoticesPlugin extends Plugin {
 private static final String TAG = "AlphaAgentNotices";
 private static final Object LOCK = new Object();
 private static String owner;
 private static long generation;
 private static AgentNotices.Mounted mounted;
 private static CompletionStage<Void> retired = CompletableFuture.completedFuture(null);
 private static Tap tapped;

 record Tap(String token, String link) {}

 static void observe(Context context, CredentialReader reader, Notice notice) {
  if (notice == null || notice instanceof Notice.ExpiredNotice) follow(context.getApplicationContext(), ownerOf(signedIn(reader)));
  else if (notice instanceof Notice.Announce announce) follow(context.getApplicationContext(), ownerOf(announce.account()));
  else if (notice instanceof Notice.SignedOutNotice) follow(context.getApplicationContext(), null);
 }

 /** Turns a verified tap on one of the agent's notices into the newest tap waiting, before anything else reads the intent. */
 static void opened(Activity activity, Intent intent) {
  String current;
  synchronized (LOCK) { current = owner; }
  if (!NativeNotificationProjector.onOpened(activity, MainActivity.class, intent, current)) return;
  Uri link = intent.getData();
  if (link == null || !Intent.ACTION_VIEW.equals(intent.getAction()) || !("slack".equals(link.getHost()) || "telegram".equals(link.getHost()))) return;
  synchronized (LOCK) {
   if (Objects.equals(owner, current)) tapped = new Tap(UUID.randomUUID().toString(), link.toString());
  }
  intent.setData(null).setAction(Intent.ACTION_MAIN);
 }

 static Tap waiting() {
  synchronized (LOCK) { return tapped; }
 }

 private static void follow(Context app, String next) {
  synchronized (LOCK) {
   if (Objects.equals(owner, next)) return;
   owner = next;
   tapped = null;
   long mine = ++generation;
   AgentNotices.Mounted leaving = mounted;
   mounted = null;
   if (leaving != null) retired = retire(leaving);
   if (next != null) retired.whenComplete((done, failure) -> mount(app, mine, next));
  }
 }

 private static CompletionStage<Void> retire(AgentNotices.Mounted leaving) {
  try {
   return leaving.retire().exceptionally(failure -> {
    Log.w(TAG, "The agent's notices of the account that left could not all be withdrawn", failure);
    return null;
   });
  } catch (Exception failure) {
   Log.w(TAG, "The agent's notices of the account that left could not be retired", failure);
   return CompletableFuture.completedFuture(null);
  }
 }

 private static void mount(Context app, long mine, String next) {
  synchronized (LOCK) {
   if (generation != mine) return;
   try { mounted = AgentNotices.mount(app, MainActivity.class, next); }
   catch (Exception failure) { Log.w(TAG, "The agent's notices could not be shown on this phone", failure); }
  }
 }

 private static Account signedIn(CredentialReader reader) {
  try {
   CredentialReader.Credential credential = reader.current();
   return credential == null ? null : credential.account();
  } catch (Exception unavailable) {
   return null;
  }
 }

 static String ownerOf(Account account) {
  if (account == null || !account.complete()) return null;
  try {
   byte[] identity = new JSONArray().put("alpha-agent-notices:v1").put(account.organizationId()).put(account.userId())
    .toString().getBytes(StandardCharsets.UTF_8);
   return String.format(Locale.ROOT, "%064x", new BigInteger(1, MessageDigest.getInstance("SHA-256").digest(identity)));
  } catch (Exception unavailable) {
   return null;
  }
 }

 @Override public void load() { announce(); }

 @Override protected void handleOnNewIntent(Intent intent) { announce(); }

 private void announce() {
  if (waiting() != null) notifyListeners("noticeOpen", new JSObject(), true);
 }

 @PluginMethod public void pendingTap(PluginCall call) {
  Tap tap = waiting();
  call.resolve(tap == null ? new JSObject() : new JSObject().put("token", tap.token()).put("link", tap.link()));
 }

 @PluginMethod public void consumeTap(PluginCall call) {
  String token = call.getString("token");
  synchronized (LOCK) {
   if (tapped != null && tapped.token().equals(token)) tapped = null;
  }
  call.resolve();
 }
}
