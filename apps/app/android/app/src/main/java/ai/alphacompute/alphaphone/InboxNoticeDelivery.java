// spec/app/inbox/notices.md, "Story: Open my message from a notice"
package ai.alphacompute.alphaphone;

import ai.alphacompute.alphaphone.headless.AlphaHeadlessWidgetSync;
import ai.eliza.plugins.notifications.MailBackgroundDelivery;
import ai.eliza.plugins.notifications.MailHistoryReconciliation;
import ai.eliza.plugins.notifications.MailNoticePoster;
import ai.eliza.plugins.signin.CloudRequests;
import ai.eliza.plugins.signin.DeviceCustody;
import ai.eliza.plugins.signin.CredentialPolicy.Custody;
import java.nio.charset.StandardCharsets;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import android.os.SystemClock;
import org.json.JSONObject;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class InboxNoticeDelivery {
 static final String SLOT = "gmail-background:v1";
 static final String CHANNEL = "alpha-gmail";
 private static final String ORIGIN = BuildConfig.CLOUD_API_ORIGIN;
 private static InboxNoticeDelivery process;

 static Class<? extends Activity> tapActivityClass() {
  return tapActivityClass(BuildConfig.ALPHA_CORE_HEADLESS);
 }

 static Class<? extends Activity> tapActivityClass(boolean headless) {
  return headless ? AlphaHeadlessNoticeActivity.class : MainActivity.class;
 }

 /** Subscribes a listener for background Gmail delivery updates. */
 public static AutoCloseable subscribeChanges(Context context, Runnable signal) {
  if (context == null || signal == null) return () -> {};
  return get(context).subscribe(signal);
 }

 static synchronized InboxNoticeDelivery get(Context context) {
  if (process == null) process = new InboxNoticeDelivery(context.getApplicationContext());
  return process;
 }

 final MailBackgroundDelivery delivery;
 private final MailNoticePoster poster;
 private final ExecutorService io = Executors.newSingleThreadExecutor();
 private final CopyOnWriteArrayList<Runnable> signals = new CopyOnWriteArrayList<>();
 private final CloudRequests.Custody custody;
 private final CloudRequests requests;

 private InboxNoticeDelivery(Context context) {
  custody = DeviceCustody.cloud(context, ORIGIN);
  requests = CloudRequests.forMailReads(context.getCacheDir());
  AlphaSecureSlots slots = AlphaSecureSlots.of(context);
  poster = new MailNoticePoster(context, new MailNoticePoster.Config(
   CHANNEL, context.getString(R.string.alpha_gmail_channel_name), context.getString(R.string.alpha_gmail_channel_description),
   "ai.alphacompute.alphaphone.OPEN_GMAIL_NOTICE", "alpha-gmail:", "alpha-gmail-ask:", "alpha-gmail-",
   R.drawable.notification_icon, context.getString(R.string.alpha_gmail_title), context.getString(R.string.alpha_gmail_text),
   context.getString(R.string.alpha_gmail_public_title), context.getString(R.string.alpha_gmail_public_text),
   context.getString(R.string.alpha_gmail_ask), tapActivityClass()));
  AlphaNotificationChannels.groupExisting(context, CHANNEL);
  delivery = MailBackgroundDelivery.withLease(new MailBackgroundDelivery.LocalState() {
   public Object lock() { return custody.mailCommitLock(); }
   public String readState() throws Exception { return slots.read(SLOT); }
   public void writeState(String value) throws Exception { slots.write(SLOT, value); }
   public void removeState() throws Exception { slots.write(SLOT, null); }
   public boolean resetPending() { return AlphaResetPlugin.RESET.pending(context); }
  }, new MailBackgroundDelivery.LeaseAccess() {
   public MailBackgroundDelivery.LeaseBinding current() throws Exception { return binding(custody.mailAuthority()); }
   public MailBackgroundDelivery.LeaseReply read(MailBackgroundDelivery.LeaseBinding expected, String path) throws Exception {
    CloudRequests.MailAuthority authority;
    synchronized (custody.mailCommitLock()) {
     authority = custody.mailAuthority();
     if (!expected.equals(binding(authority))) throw new SecurityException("Mail lease changed");
    }
    var result = requests.readMail(ORIGIN, custody, authority, path, Map.of("Accept", "application/json"));
    if (result instanceof CloudRequests.Answered answer) return new MailBackgroundDelivery.LeaseReply(answer.status(), answer.body());
    var failure = ((CloudRequests.Failed) result).failure();
    return switch (failure) {
     case SIGN_IN_REQUIRED, MAIL_LEASE_UPGRADE_REQUIRED, REAUTH_REQUIRED -> throw new SecurityException("Mail lease unavailable");
     case NOT_LISTED -> new MailBackgroundDelivery.LeaseReply(404, null);
     default -> throw new IOException("Gmail history unavailable");
    };
   }
  }, new MailBackgroundDelivery.Scheduler() {
   public void schedule(String generation) { GmailDeliveryWorker.schedule(context, generation); }
   public void cancel() { GmailDeliveryWorker.cancel(context); }
  }, poster, new MailBackgroundDelivery.Config(ORIGIN, "production", "google.gmail.triage", 4));
 }

 private MailBackgroundDelivery.LeaseBinding binding(CloudRequests.MailAuthority authority) throws Exception {
  if (authority == null || !authority.account().complete()) return null;
  var credential = custody.credentials().current();
  if (credential == null || credential.version() != authority.version() || !authority.account().equals(credential.account())) return null;
  String fingerprint = MailHistoryReconciliation.hash(ORIGIN + "\n" + credential.credentialId() + "\n" + authority.version());
  return new MailBackgroundDelivery.LeaseBinding(credential.credentialId(), fingerprint, authority.account().userId(), authority.account().organizationId());
 }

 void execute(Runnable operation) { io.execute(operation); }

 AutoCloseable subscribe(Runnable signal) {
  signals.add(signal);
  return () -> signals.remove(signal);
 }

 void changed() { for (Runnable signal : signals) signal.run(); }

 boolean allowed() { return poster.allowed(); }

 static boolean nativeSetting(String method) {
  return "status".equals(method) || "configure".equals(method) || "withdraw".equals(method);
 }

 static String requireGrant(Object value) {
  if (!(value instanceof String grant) || !grant.matches("[A-Za-z0-9_-]{1,256}")) {
   throw new SecurityException("An exact Gmail grant is required");
  }
  return grant;
 }

 JSONObject nativeSettings(String method, Object value, MailHistoryReconciliation.Guard current) throws Exception {
  current.check();
  String grant = requireGrant(value);
  switch (method) {
   case "status" -> {}
   case "configure" -> {
    MailHistoryReconciliation.Guard enabled = () -> {
     current.check();
     if (!allowed()) throw new SecurityException("Mail notifications are disabled");
    };
    enabled.check();
    var owner = binding(custody.mailAuthority());
    if (owner == null) throw new SecurityException("Mail account unavailable");
    long attempt = delivery.begin(grant);
    try {
     delivery.configure(attempt, owner.credentialId(), grant, owner.userId(), owner.organizationId(), enabled);
     changed();
    } finally {
     delivery.releaseUnadmittedAttempt(attempt);
    }
   }
   case "withdraw" -> withdraw(grant, current);
   default -> throw new SecurityException("Unknown mail setting");
  }
  current.check();
  JSONObject result = nativeStatus(delivery.status(), grant, allowed());
  current.check();
  return result;
 }

 private void withdraw(String grant, MailHistoryReconciliation.Guard current) throws Exception {
  synchronized (custody.mailCommitLock()) {
   current.check();
   delivery.withdraw(requireGrant(grant));
  }
  changed();
 }

 public static String disconnectCredential(Context context, String expected) {
  var state = DeviceCustody.cloud(context, ORIGIN).credentials().state();
  return requireActiveCredential(state.custody(), state.now(), expected);
 }

 static String requireActiveCredential(Custody custody, long now, String expected) {
  if (!(custody instanceof Custody.Active active) || active.keyExpiresAt() <= now
      || active.credentialId() == null || active.credentialId().isBlank()
      || (expected != null && !expected.equals(active.credentialId()))) {
   throw new SecurityException("Google account changed");
  }
  return active.credentialId();
 }

 public static void disconnectSucceeded(Context context, String expected, byte[] request, byte[] reply) throws Exception {
  if (expected == null) throw new SecurityException("Missing Google account");
  String grant = disconnectedGrant(request, reply);
  if (BuildConfig.ALPHA_CORE_HEADLESS) {
   disconnectCredential(context, expected);
   AlphaHeadlessWidgetSync.shared(context).mailDisconnected(grant);
  }
  get(context).withdraw(grant, () -> disconnectCredential(context, expected));
 }

 static String disconnectedGrant(byte[] request, byte[] reply) throws Exception {
  if (request == null) throw new SecurityException("Missing Google grant");
  String grant = requireGrant(new JSONObject(new String(request, StandardCharsets.UTF_8)).opt("grantId"));
  if (reply != null && reply.length > 0) {
   JSONObject result = new JSONObject(new String(reply, StandardCharsets.UTF_8));
   if (!result.isNull("error") || !result.optBoolean("ok", true) || !result.optBoolean("success", true)
       || (result.has("grantId") && !grant.equals(result.opt("grantId")))) {
    throw new SecurityException("Google account disconnect unconfirmed");
   }
  }
  return grant;
 }

 static JSONObject nativeStatus(JSONObject status, String grant, boolean allowed) throws Exception {
  String phase = status.getString("status");
  boolean active = !"disabled".equals(phase);
  boolean selected = active && grant.equals(requireGrant(status.opt("grantId")));
  JSONObject result = new JSONObject().put("notificationsAllowed", allowed)
   .put("status", selected ? phase : "disabled").put("otherMailbox", active && !selected);
  if (selected) {
   result.put("incompleteCatchup", status.optBoolean("incompleteCatchup"))
    .put("uncertainNotices", status.optInt("uncertainNotices"))
    .put("deniedNotices", status.optInt("deniedNotices"));
  }
  return result;
 }

 void resume() { execute(() -> { delivery.resume(); changed(); }); }

 MailNoticePoster.Tap peekTap(Intent intent) { return poster.tap(intent); }

 record NativeTap(String receipt, String key, boolean question, AlphaAgentService.Session session, long created) {
  boolean valid(String candidate, AlphaAgentService.Session current, long now) {
   return receipt.equals(candidate) && session.equals(current) && now >= created && now - created < 30_000L;
  }
 }

 private final AtomicReference<NativeTap> nativeTap = new AtomicReference<>();

 String offerNativeTap(MailNoticePoster.Tap tap, AlphaAgentService.Session session) {
  if (tap == null || tap.key == null || !tap.key.matches("[a-f0-9]{64}") || session == null) return null;
  String receipt = UUID.randomUUID().toString();
  nativeTap.set(new NativeTap(receipt, tap.key, tap.question, session, SystemClock.elapsedRealtime()));
  return receipt;
 }

 JSONObject claimNativeTap(String receipt, AlphaAgentService.Session session, MailHistoryReconciliation.Guard guard) throws Exception {
  synchronized (this) {
   NativeTap tap = nativeTap.get();
   if (tap == null || !tap.valid(receipt, session, SystemClock.elapsedRealtime()) || !nativeTap.compareAndSet(tap, null)) {
    throw new SecurityException("Mail notice changed");
   }
   MailHistoryReconciliation.Guard active = () -> {
    guard.check();
    if (nativeTap.get() != null || !tap.valid(receipt, session, SystemClock.elapsedRealtime())) {
     throw new SecurityException("Mail notice expired");
    }
   };
   String before = delivery.pending(active).optString("token", "");
   active.check();
   delivery.capture(tap.key(), tap.question());
   JSONObject pending = delivery.pending(active);
   active.check();
   if (!matchesCapture(before, pending, tap.question())) throw new SecurityException("Mail notice unavailable");
   return new JSONObject().put("token", pending.getString("token")).put("question", tap.question())
     .put("grantId", pending.getString("grantId")).put("threadId", pending.getString("threadId"))
     .put("messageId", pending.getString("messageId"));
  }
 }

 static boolean matchesCapture(String previous, JSONObject pending, boolean question) {
  String token = pending.optString("token", "");
  return !token.isEmpty() && !token.equals(previous) && Boolean.valueOf(question).equals(pending.opt("question"));
 }

 void capture(Intent intent) {
  var tap = poster.tap(intent);
  if (tap == null) return;
  execute(() -> {
   try { delivery.capture(tap.key, tap.question); intent.setData(null); changed(); }
   catch (Exception stale) { return; }
  });
 }
}
