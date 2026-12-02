// spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"; spec/app/platform/index.md, "The phone shows only the agent's notices that an app here opens from a tap: Slack's and Telegram's"; spec/app/platform/index.md, "A tap opens what its notice is about only when the phone showed that notice for the account signed in now"
package ai.alphacompute.alphaphone;

import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.plugins.notifications.NativeNotificationProjection;
import ai.eliza.plugins.notifications.NativeNotificationProjector;
import ai.eliza.plugins.signin.CredentialPolicy.Account;
import ai.eliza.plugins.signin.CredentialPolicy.Notice;
import ai.eliza.plugins.signin.CredentialReader;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** The agent's Slack and Telegram notices in the shade for the account signed in, and the newest tap on one until its app takes it. */
@CapacitorPlugin(name = "AlphaAgentNotices")
public final class AlphaAgentNoticesPlugin extends Plugin {
 private static final String TAG = "AlphaAgentNotices";
 private static final String SHOWN = "alpha-agent-notices";
 private static final Object LOCK = new Object();
 private static final ExecutorService SETTLING = Executors.newSingleThreadExecutor();
 private static final Executor RETIREMENTS = Executors.newSingleThreadExecutor();
 private static AlphaAgentNoticeMount shade;
 private static String owner;
 private static Tap tapped;

 record Tap(String token, String link) {}

 static void observe(Context context, CredentialReader reader, Notice notice) {
  if (notice == null || notice instanceof Notice.ExpiredNotice) follow(context, ownerOf(signedIn(reader)));
  else if (notice instanceof Notice.Announce announce) follow(context, ownerOf(announce.account()));
  else if (notice instanceof Notice.SignedOutNotice) follow(context, null);
 }

 /** Turns a verified tap on one of the agent's notices into the newest tap waiting, before anything else reads the intent. */
 static void opened(Context context, Intent intent) {
  String current;
  synchronized (LOCK) { current = owner; }
  if (!NativeNotificationProjector.onOpened(context, MainActivity.class, intent, current)) return;
  Uri link = intent.getData();
  if (link == null || !Intent.ACTION_VIEW.equals(intent.getAction()) || !AlphaAgentNoticeMount.APPS.contains(link.getHost())) return;
  synchronized (LOCK) {
   if (Objects.equals(owner, current)) tapped = new Tap(UUID.randomUUID().toString(), link.toString());
  }
  intent.setData(null).setAction(Intent.ACTION_MAIN);
 }

 static Tap waiting() {
  synchronized (LOCK) { return tapped; }
 }

 private static void follow(Context context, String next) {
  synchronized (LOCK) {
   if (shade == null) shade = new AlphaAgentNoticeMount(host(context.getApplicationContext()), failure -> Log.w(TAG, "The agent's notices could not be brought to the account signed in; trying again later", failure));
   if (!Objects.equals(owner, next)) tapped = null;
   owner = next;
  }
  settle();
 }

 private static void settle() {
  SETTLING.execute(() -> {
   AlphaAgentNoticeMount mount;
   String wanted;
   synchronized (LOCK) {
    mount = shade;
    wanted = owner;
   }
   if (mount != null) mount.settle(wanted);
  });
 }

 private static AlphaAgentNoticeMount.Host host(Context app) {
  return new AlphaAgentNoticeMount.Host() {
   @Override public AlphaAgentNoticeMount.Mounted mount(String owner) throws Exception { return project(app, owner); }
   @Override public void retire(String owner) throws Exception { NativeNotificationProjector.retireOwner(app, owner); }
   @Override public String shown() { return app.getSharedPreferences(SHOWN, Context.MODE_PRIVATE).getString("owner", null); }
   @Override public void shown(String owner) throws Exception {
    if (!app.getSharedPreferences(SHOWN, Context.MODE_PRIVATE).edit().putString("owner", owner).commit()) throw new IOException("Whose notices are shown could not be saved");
   }
  };
 }

 private static AlphaAgentNoticeMount.Mounted project(Context app, String owner) throws IOException {
  NativeNotificationProjection projection = new NativeNotificationProjection(app.getNoBackupFilesDir().toPath().toRealPath(), owner,
   new NativeNotificationProjection.Shade() {
    @Override public boolean post(JSONObject notification) throws Exception {
     return AlphaAgentNoticeMount.shows(notification.optString("deepLink", "")) && NativeNotificationProjector.post(app, MainActivity.class, owner, notification);
    }
    @Override public void withdraw(String id) throws Exception { NativeNotificationProjector.withdraw(app, owner, id); }
    @Override public Map<String, String> postedReceipts() { return NativeNotificationProjector.postedReceipts(app, owner); }
    @Override public void withdrawIfCurrent(String id, String token) throws Exception { NativeNotificationProjector.withdrawIfCurrent(app, owner, id, token); }
    @Override public void retire() throws Exception { NativeNotificationProjector.retireOwner(app, owner); }
   },
   NativeNotificationProjector::syncDirectory, AGENT, Executors.newSingleThreadExecutor(), RETIREMENTS,
   error -> Log.w(TAG, "The agent's notices wait until the agent is ready again", error));
  AutoCloseable ready = AgentService.onReady(projection::connect);
  return () -> {
   CompletionStage<Void> retired = projection.retire();
   ready.close();
   return retired;
  };
 }

 private static final NativeNotificationProjection.Agent AGENT = new NativeNotificationProjection.Agent() {
  @Override public AutoCloseable watch(NativeNotificationProjection.Watcher watcher) {
   return AgentService.subscribe(ChannelPolicy.Topic.NOTICES, new AgentChannel.Listener() {
    @Override public void head(String id, long index, int status, Map<String, String> headers) { }
    @Override public void chunk(String id, long index, byte[] data) { }
    @Override public void event(String id, long index, JSONObject event) { watcher.frame(event.toString()); }
    @Override public void settled(String id, ChannelPolicy.Outcome outcome, byte[] body) { }
   });
  }

  @Override public NativeNotificationProjection.Answer page(String path) throws Exception {
   AgentChannel.Response answer = AgentService.request("GET", path, null).get(30, TimeUnit.SECONDS);
   return new NativeNotificationProjection.Answer(answer.status(), new String(answer.body(), StandardCharsets.UTF_8));
  }
 };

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

 @Override protected void handleOnResume() { settle(); }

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
