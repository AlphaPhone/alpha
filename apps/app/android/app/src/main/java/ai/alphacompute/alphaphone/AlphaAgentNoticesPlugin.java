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
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

@CapacitorPlugin(name = "AlphaAgentNotices")
public final class AlphaAgentNoticesPlugin extends Plugin {
 private static final String TAG = "AlphaAgentNotices";
 private static final String SHOWN = "alpha-agent-notices";
 private static final Object LOCK = new Object();
 private static final ScheduledExecutorService SETTLING = Executors.newSingleThreadScheduledExecutor();
 private static final Retry retries = new Retry();
 private static final Executor RETIREMENTS = Executors.newSingleThreadExecutor();
 private static AlphaAgentNoticeMount shade;
 private static Tap tapped;

 record Tap(String token, String link, String owner) {}

 static void checkExpiry(Runnable action) {
  SETTLING.execute(action);
 }

 enum PendingExpiry {
  AGENT, WORKFLOW, DIGEST;

  private static final Retry retry = new Retry();
  private String unwritten;

  static void remember(Context app, String visit) {
   remember(app, visit, Runnable::run);
  }

  static void remember(Context app, String visit, Executor writes) {
   synchronized (PendingExpiry.class) {
    AGENT.unwritten = DIGEST.unwritten = visit;
    if (BuildConfig.ALPHA_CORE_HEADLESS) WORKFLOW.unwritten = visit;
   }
   writes.execute(() -> persist(app));
  }

  private static boolean dirty() {
   for (var surface : values()) if (surface.unwritten != null) return true;
   return false;
  }

  static synchronized void persist(Context app) {
   if (!dirty()) return;
   try {
    var edit = app.getSharedPreferences(SHOWN, Context.MODE_PRIVATE).edit();
    for (var surface : values()) if (surface.unwritten != null) edit.putString(surface.name(), surface.unwritten);
    if (!edit.commit()) throw new IOException("Notice expiry is pending in memory");
    for (var surface : values()) surface.unwritten = null;
    retry.recovered();
   } catch (IOException | RuntimeException unavailable) {
    Log.w(TAG, "Notice expiry storage unavailable", unavailable);
    retry.schedule(() -> persist(app));
   }
  }

  String stored(Context app) {
   synchronized (PendingExpiry.class) {
    return unwritten != null ? unwritten : app.getSharedPreferences(SHOWN, Context.MODE_PRIVATE).getString(name(), null);
   }
  }

  void withdrawn(Context app, String visit) throws IOException {
   synchronized (PendingExpiry.class) {
    if (!visit.equals(stored(app))) return;
    unwritten = visit;
    if (!app.getSharedPreferences(SHOWN, Context.MODE_PRIVATE).edit().remove(name()).commit())
     throw new IOException("Notice expiry acknowledgement failed");
    unwritten = null;
    if (!dirty()) retry.recovered();
   }
  }
 }

 static void observe(Context context, CredentialReader reader, Notice notice, String expired) {
  if (reader instanceof DeviceCredentialStore store && (notice == null || notice instanceof Notice.ExpiredNotice
   || notice instanceof Notice.Announce || notice instanceof Notice.SignedOutNotice)) {
   follow(context, store, expired);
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
   return reader instanceof DeviceCredentialStore store ? presentation(store) : null;
  } catch (RuntimeException unavailable) {
   synchronized (LOCK) { if (shade != null) shade.suspend(unavailable); }
   return null;
  }
 }

 static Tap waiting(Context context) {
  synchronized (LOCK) {
   var visit = shade == null ? null : shade.admitted();
   if (visit == null || tapped == null || !tapped.owner().equals(visit.owner())) return null;
   return visit.owner().equals(liveOwner(context)) && visit == shade.admitted() ? tapped : null;
  }
 }

 private static void follow(Context context, DeviceCredentialStore store, String expired) {
  synchronized (LOCK) {
   if (shade == null) {
    shade = new AlphaAgentNoticeMount(host(context.getApplicationContext(), store), AlphaAgentNoticesPlugin::retry);
    AlphaAgentService.onReady(AlphaAgentNoticesPlugin::settle);
   }
   if (shade.refresh(expired)) tapped = null;
  }
  settle();
 }

 private static void retry(Exception failure) {
  Log.w(TAG, "Agent notice reconciliation will retry", failure);
  retries.schedule(AlphaAgentNoticesPlugin::settleNow);
 }

 static final class Retry {
  private static final int INITIAL_SECONDS = 30;
  private static final int MAX_SECONDS = 15 * 60;
  private final java.util.function.BiConsumer<Integer, Runnable> timer;
  private int delay = INITIAL_SECONDS;
  private Object queued;
  private Runnable pending;

  Retry() { this((seconds, task) -> SETTLING.schedule(task, seconds, TimeUnit.SECONDS)); }
  Retry(java.util.function.BiConsumer<Integer, Runnable> timer) { this.timer = timer; }

  synchronized void schedule(Runnable action) {
   pending = action;
   if (queued != null) return;
   Object ticket = new Object();
   queued = ticket;
   int wait = delay;
   delay = Math.min(delay * 2, MAX_SECONDS);
   timer.accept(wait, () -> {
    Runnable next;
    synchronized (this) {
     if (queued != ticket) return;
     queued = null;
     next = pending;
     pending = null;
    }
    next.run();
   });
  }

  synchronized void recovered() {
   queued = null;
   pending = null;
   delay = INITIAL_SECONDS;
  }
 }

 private static void settle() {
  SETTLING.execute(AlphaAgentNoticesPlugin::settleNow);
 }

 private static void settleNow() {
  AlphaAgentNoticeMount mount;
  synchronized (LOCK) {
   mount = shade;
   if (mount == null) return;
   if (mount.refresh(null)) tapped = null;
  }
  if (mount.settle()) {
   synchronized (LOCK) { if (mount.admitted() != null || mount.signedOut()) retries.recovered(); }
  }
 }

 private static AlphaAgentNoticeMount.Host host(Context app, DeviceCredentialStore store) {
  return new AlphaAgentNoticeMount.Host() {
   @Override public String presentation() { return AlphaAgentNoticesPlugin.presentation(store); }
   @Override public AlphaAgentNoticeMount.Mounted mount(String owner) throws Exception { return project(app, store, owner); }
   @Override public void retire(String owner) throws Exception {
    NativeNotificationProjector.retireOwner(app, owner);
    PendingExpiry.AGENT.withdrawn(app, owner);
   }
   @Override public String pendingExpiry() { return PendingExpiry.AGENT.stored(app); }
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
  var active = signedIn(store);
  if (active == null || !owner.equals(presentationOf(active.account(), active.ownerGeneration()))) {
   throw new IOException("Notice presentation changed");
  }
  var feed = new NoticeFeed(store, owner);
  var work = Executors.newSingleThreadExecutor();
  NativeNotificationProjection projection = new NativeNotificationProjection(app.getNoBackupFilesDir().toPath().toRealPath(), ownerOf(active.account()),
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
      if (posted) {
       String current;
       try { current = presentation(store); }
       catch (RuntimeException unavailable) { shade.suspend(unavailable); throw unavailable; }
       if (!owner.equals(current)) {
        NativeNotificationProjector.withdraw(app, owner, notification.getString("id"));
        throw new SecurityException("Notice presentation owner changed");
       }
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
   NativeNotificationProjector::syncDirectory, feed, work, RETIREMENTS, feed::failed);
  feed.connect(projection, work);
  return new AlphaAgentNoticeMount.Mounted() {
   @Override public void resume() { feed.connect(projection, work); }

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

 static final class FeedRetry {
  private final Retry retry;
  private final Runnable reconnect;
  private long attempt;
  private boolean connecting;
  private boolean failed;
  private boolean closed;

  FeedRetry(Retry retry, Runnable reconnect) {
   this.retry = retry;
   this.reconnect = reconnect;
  }

  synchronized boolean start(boolean current) {
   if (closed || connecting || current && !failed) return false;
   attempt++;
   failed = false;
   connecting = true;
   return true;
  }

  synchronized long attempt() { return attempt; }

  synchronized void failed(long watch) {
   if (watch == attempt) failed();
  }

  synchronized void failed() {
   if (closed) return;
   failed = true;
   if (!connecting) retry.schedule(reconnect);
  }

  synchronized void completed() {
   connecting = false;
   if (closed) return;
   if (failed) retry.schedule(reconnect);
   else retry.recovered();
  }

  synchronized void close() {
   closed = true;
   retry.recovered();
  }
 }

 private static final class NoticeFeed implements NativeNotificationProjection.Agent {
  private final ResidentDigestChannel resident;
  private final String owner;
  private final DeviceCredentialStore store;
  private final ChannelPolicy policy = AgentService.channel().policy();
  private final FeedRetry connection = new FeedRetry(new Retry(), AlphaAgentNoticesPlugin::settleNow);
  private ResidentDigestChannel.Session lease;
  private AgentChannel.Call subscription;
  private boolean closed;

  NoticeFeed(DeviceCredentialStore store, String owner) {
   this.resident = new ResidentDigestChannel(store, () -> CredentialPolicy.activeVersion(store.state()));
   this.owner = owner;
   this.store = store;
  }

  @Override public AutoCloseable watch(NativeNotificationProjection.Watcher watcher) throws Exception {
   var attested = resident.openAccount();
   synchronized (policy) {
    if (!owner.equals(presentation(store))) throw new SecurityException("Resident notice account changed");
    lease = attested;
    check();
    long watch = connection.attempt();
    subscription = AgentService.subscribe(ChannelPolicy.Topic.NOTICES, new AgentChannel.Listener() {
     @Override public void head(String id, long index, int status, Map<String, String> headers) { }
     @Override public void chunk(String id, long index, byte[] data) { }
     @Override public void event(String id, long index, JSONObject event) {
      try {
       attested.check();
       watcher.frame(event.toString());
      } catch (IOException | SecurityException | DeviceCredentialStore.StorageFailure unavailable) {
       connection.failed(watch);
      }
     }
     @Override public void settled(String id, ChannelPolicy.Outcome outcome, byte[] body) {
      connection.failed(watch);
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

  void connect(NativeNotificationProjection projection, ExecutorService work) {
   boolean current;
   try {
    check();
    current = true;
   } catch (IOException | SecurityException | DeviceCredentialStore.StorageFailure unavailable) {
    current = false;
   }
   if (!connection.start(current)) return;
   projection.connect();
   work.execute(connection::completed);
  }

  void failed(Exception error) {
   connection.failed();
   Log.w(TAG, "The agent's notice feed will reconnect", error);
  }

  void close() {
   connection.close();
   AgentChannel.Call leaving;
   synchronized (policy) {
    closed = true;
    leaving = subscription;
   }
   if (leaving != null) leaving.close();
  }
 }

 private static Custody.Active signedIn(DeviceCredentialStore store) {
  var state = store.state();
  return state.custody() instanceof Custody.Active active && active.keyExpiresAt() > state.now() ? active : null;
 }

 static String presentation(DeviceCredentialStore store) {
  var active = signedIn(store);
  if (active == null) return null;
  String owner = presentationOf(active.account(), active.ownerGeneration());
  if (owner == null) throw new IllegalStateException("Notice owner unavailable");
  return owner;
 }

 static String presentationOf(Account account, int generation) {
  if (generation <= 0 || account == null || !account.complete()) return null;
  return fingerprint(new JSONArray().put("alpha-agent-notices:v2")
    .put(account.organizationId()).put(account.userId()).put(generation));
 }

 static String ownerOf(Account account) {
  if (account == null || !account.complete()) return null;
  return fingerprint(new JSONArray().put("alpha-agent-notices:v1").put(account.organizationId()).put(account.userId()));
 }

 private static String fingerprint(JSONArray value) {
  try {
   byte[] identity = value.toString().getBytes(StandardCharsets.UTF_8);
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
   if (tapped == null || !tapped.token().equals(token) || waiting(context) == null) return false;
   tapped = null;
   return true;
  }
 }
}
