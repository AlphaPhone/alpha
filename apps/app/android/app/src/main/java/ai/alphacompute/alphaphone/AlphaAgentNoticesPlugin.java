// spec/app/platform/index.md, "The phone shows the agent's notices only for the account signed in, and takes them all down before it shows another account's"; spec/app/platform/index.md, "The phone shows only agent notices whose links the installed build can open"; spec/app/platform/index.md, "A tap opens what its notice is about only when the phone showed that notice for the account signed in now"
package ai.alphacompute.alphaphone;

import ai.alphacompute.notifications.NotificationPrivacyFilter;
import ai.eliza.os.agent.AgentChannel;
import ai.eliza.os.agent.AgentService;
import ai.eliza.os.agent.ChannelPolicy;
import ai.eliza.plugins.notifications.NativeNotificationProjection;
import ai.eliza.plugins.notifications.NativeNotificationProjector;
import ai.eliza.plugins.signin.CredentialPolicy;
import ai.eliza.plugins.signin.CredentialPolicy.Account;
import ai.eliza.plugins.signin.CredentialPolicy.Custody;
import ai.eliza.plugins.signin.CredentialPolicy.Notice;
import ai.eliza.plugins.signin.CredentialReader;
import ai.eliza.plugins.signin.DeviceCredentialStore;
import ai.eliza.plugins.signin.DeviceCustody;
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
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

@CapacitorPlugin(name = "AlphaAgentNotices")
public final class AlphaAgentNoticesPlugin extends Plugin {
 private static final String TAG = "AlphaAgentNotices";
 private static final String SHOWN = "alpha-agent-notices";
 private static final Object LOCK = new Object();
 private static final ExecutorService SETTLING = Executors.newSingleThreadExecutor();
 private static final Executor RETIREMENTS = Executors.newSingleThreadExecutor();
 private static AlphaAgentNoticeMount shade;
 private static Tap tapped;

 record Tap(String token, String link, String owner) {}

 static void observe(Context context, CredentialReader reader, Notice notice) {
  if (reader instanceof DeviceCredentialStore store && (notice == null || notice instanceof Notice.ExpiredNotice
   || notice instanceof Notice.Announce || notice instanceof Notice.SignedOutNotice)) {
   follow(context, store, notice instanceof Notice.ExpiredNotice || notice instanceof Notice.SignedOutNotice);
  }
 }

 /** Returns the notification tap activity for the active flavor (headless trampoline vs WebView launcher). */
 static Class<? extends Activity> tapActivityClass() {
  return tapActivityClass(BuildConfig.ALPHA_CORE_HEADLESS);
 }

 static Class<? extends Activity> tapActivityClass(boolean headless) {
  return headless ? AlphaHeadlessNoticeActivity.class : MainActivity.class;
 }

 /** Turns a verified tap on one of the agent's notices into the newest tap waiting, before anything else reads the intent. */
 static void opened(Context context, Intent intent) {
  openedVerifiedLink(context, intent);
 }

 /** Verifies a notification tap against the current signed-in owner and returns the verified deep-link URI, if any. */
 static Uri openedVerifiedLink(Context context, Intent intent) {
  AlphaAgentNoticeMount.Visit visit;
  synchronized (LOCK) { visit = shade == null ? null : shade.admitted(); }
  if (visit == null) return null;
  String current = visit.owner();
  if (!current.equals(liveOwner(context))) return null;
  if (!NativeNotificationProjector.onOpened(context, tapActivityClass(), intent, current)) return null;
  Uri link = intent.getData();
  if (link == null || !Intent.ACTION_VIEW.equals(intent.getAction()) || !AlphaAgentNoticeMount.APPS.contains(link.getHost())) {
   return null;
  }
  intent.setData(null).setAction(Intent.ACTION_MAIN);
  synchronized (LOCK) {
   if (visit != shade.admitted()) return null;
   if (!BuildConfig.ALPHA_CORE_HEADLESS) tapped = new Tap(UUID.randomUUID().toString(), link.toString(), current);
  }
  return link;
 }

 private static String liveOwner(Context context) {
  try {
   var reader = DeviceCustody.reader(context.getApplicationContext(), BuildConfig.CLOUD_API_ORIGIN);
   return reader instanceof DeviceCredentialStore store ? ownerOf(signedIn(store)) : null;
  } catch (RuntimeException unavailable) {
   return null;
  }
 }

 static Tap waiting(Context context) {
  synchronized (LOCK) {
   return tapped != null && tapped.owner().equals(liveOwner(context)) ? tapped : null;
  }
 }

 private static void follow(Context context, DeviceCredentialStore store, boolean ended) {
  synchronized (LOCK) {
   if (shade == null) {
    shade = new AlphaAgentNoticeMount(host(context.getApplicationContext(), store), failure -> Log.w(TAG, "The agent's notices could not be brought to the account signed in; trying again later", failure));
    AlphaAgentService.onReady(AlphaAgentNoticesPlugin::settle);
   }
   if (shade.follow(ownerOf(signedIn(store)), ended)) tapped = null;
  }
  settle();
 }

 private static void settle() {
  SETTLING.execute(() -> {
   AlphaAgentNoticeMount mount;
   synchronized (LOCK) { mount = shade; }
   if (mount != null) mount.settle();
  });
 }

 private static AlphaAgentNoticeMount.Host host(Context app, DeviceCredentialStore store) {
  return new AlphaAgentNoticeMount.Host() {
   @Override public AlphaAgentNoticeMount.Mounted mount(String owner) throws Exception { return project(app, store, owner); }
   @Override public void retire(String owner) throws Exception { NativeNotificationProjector.retireOwner(app, owner); }
   @Override public String shown() { return app.getSharedPreferences(SHOWN, Context.MODE_PRIVATE).getString("owner", null); }
   @Override public void shown(String owner) throws Exception {
    if (!app.getSharedPreferences(SHOWN, Context.MODE_PRIVATE).edit().putString("owner", owner).commit()) throw new IOException("Whose notices are shown could not be saved");
   }
  };
 }

 static JSONObject shadeContent(JSONObject notification) throws org.json.JSONException {
  String preview = notification.getString("title") + " " + notification.getString("body");
  if (!NotificationPrivacyFilter.isSensitiveText(preview)) return notification;
  return new JSONObject(notification.toString()).put("title", "Alpha").put("body", "Open Alpha to view this update.");
 }

 private static AlphaAgentNoticeMount.Mounted project(Context app, DeviceCredentialStore store, String owner) throws IOException {
  var feed = new NoticeFeed(store, owner);
  NativeNotificationProjection projection = new NativeNotificationProjection(app.getNoBackupFilesDir().toPath().toRealPath(), owner,
   new NativeNotificationProjection.Shade() {
    @Override public boolean post(JSONObject notification) throws Exception {
     if (!AlphaAgentNoticeMount.shows(notification.optString("deepLink", ""))) return false;
     synchronized (LOCK) {
      var visit = shade.admitted();
      if (visit == null || !owner.equals(visit.owner())) throw new SecurityException("Notice presentation owner changed");
      feed.check();
      if (!AlphaNotificationChannels.prepareProjection(app, notification.getString("priority"))) return false;
      feed.check();
      boolean posted = NativeNotificationProjector.post(app, tapActivityClass(), owner, shadeContent(notification));
      if (posted && !feed.account().equals(signedIn(store))) {
       NativeNotificationProjector.withdraw(app, owner, notification.getString("id"));
       throw new SecurityException("Notice presentation owner changed");
      }
      return posted;
     }
    }
    @Override public void withdraw(String id) throws Exception {
     feed.check();
     NativeNotificationProjector.withdraw(app, owner, id);
    }
    @Override public Map<String, String> postedReceipts() throws Exception {
     feed.check();
     return NativeNotificationProjector.postedReceipts(app, owner);
    }
    @Override public void withdrawIfCurrent(String id, String token) throws Exception {
     feed.check();
     NativeNotificationProjector.withdrawIfCurrent(app, owner, id, token);
    }
    @Override public void retire() throws Exception { NativeNotificationProjector.retireOwner(app, owner); }
   },
   NativeNotificationProjector::syncDirectory, feed, Executors.newSingleThreadExecutor(), RETIREMENTS, feed::failed);
  projection.connect();
  return new AlphaAgentNoticeMount.Mounted() {
   @Override public void resume() {
    if (feed.needsConnection()) projection.connect();
   }

   @Override public CompletionStage<Void> retire() {
    feed.close();
    return projection.retire();
   }
  };
 }

 /** Requests a notice page through the renderer route gate (apps/agent/host/routes.jsonl), which admits GET /api/notifications with nativeTransport=true. */
 static CompletableFuture<AgentChannel.Response> requestNoticePage(AgentChannel channel, String path) {
  return channel.request(ChannelPolicy.CallerKind.RENDERER, "GET", path, null);
 }

 private static final class NoticeFeed implements NativeNotificationProjection.Agent {
  private final ResidentDigestChannel resident;
  private final String owner;
  private final ChannelPolicy policy = AgentService.channel().policy();
  private final AtomicBoolean retry = new AtomicBoolean();
  private ResidentDigestChannel.Session lease;
  private AgentChannel.Call subscription;
  private boolean closed;

  NoticeFeed(DeviceCredentialStore store, String owner) {
   this.resident = new ResidentDigestChannel(store, () -> CredentialPolicy.activeVersion(store.state()));
   this.owner = owner;
  }

  @Override public AutoCloseable watch(NativeNotificationProjection.Watcher watcher) throws Exception {
   var attested = resident.openAccount();
   synchronized (policy) {
    if (!owner.equals(ownerOf(attested.account()))) throw new SecurityException("Resident notice account changed");
    lease = attested;
    check();
    retry.set(false);
    subscription = AgentService.subscribe(ChannelPolicy.Topic.NOTICES, new AgentChannel.Listener() {
     @Override public void head(String id, long index, int status, Map<String, String> headers) { }
     @Override public void chunk(String id, long index, byte[] data) { }
     @Override public void event(String id, long index, JSONObject event) {
      try {
       attested.check();
       watcher.frame(event.toString());
      } catch (IOException | SecurityException | DeviceCredentialStore.StorageFailure unavailable) {
       retry.set(true);
      }
     }
     @Override public void settled(String id, ChannelPolicy.Outcome outcome, byte[] body) {
      if (outcome.kind() != ChannelPolicy.OutcomeKind.ABORTED) retry.set(true);
     }
    });
    return subscription;
   }
  }

  @Override public NativeNotificationProjection.Answer page(String path) throws Exception {
   CompletableFuture<AgentChannel.Response> pending;
   synchronized (policy) {
    check();
    pending = requestNoticePage(AgentService.channel(), path);
   }
   AgentChannel.Response answer = pending.get(30, TimeUnit.SECONDS);
   check();
   return new NativeNotificationProjection.Answer(answer.status(), new String(answer.body(), StandardCharsets.UTF_8));
  }

  void check() throws IOException {
   synchronized (policy) {
    if (closed || lease == null) throw new IOException("Resident notice feed unavailable");
    lease.check();
   }
  }

  Account account() {
   synchronized (policy) { return lease.account(); }
  }

  boolean needsConnection() {
   try {
    check();
    return retry.get();
   } catch (IOException | SecurityException | DeviceCredentialStore.StorageFailure unavailable) {
    return true;
   }
  }

  void failed(Exception error) {
   retry.set(true);
   Log.w(TAG, "The agent's notices wait until the agent is ready again", error);
  }

  void close() {
   AgentChannel.Call leaving;
   synchronized (policy) {
    closed = true;
    leaving = subscription;
   }
   if (leaving != null) leaving.close();
  }
 }

 private static Account signedIn(DeviceCredentialStore store) {
  try {
   var state = store.state();
   return state.custody() instanceof Custody.Active active && active.keyExpiresAt() > state.now() ? active.account() : null;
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
  if (waiting(getContext()) != null) notifyListeners("noticeOpen", new JSObject(), true);
 }

 @PluginMethod public void pendingTap(PluginCall call) {
  Tap tap = waiting(getContext());
  call.resolve(tap == null ? new JSObject() : new JSObject().put("token", tap.token()).put("link", tap.link()));
 }

 @PluginMethod public void consumeTap(PluginCall call) {
  call.resolve(new JSObject().put("taken", consume(getContext(), call.getString("token"))));
 }

 static boolean consume(Context context, String token) {
  synchronized (LOCK) {
   if (tapped == null || !tapped.token().equals(token) || !tapped.owner().equals(liveOwner(context))) return false;
   tapped = null;
   return true;
  }
 }
}
