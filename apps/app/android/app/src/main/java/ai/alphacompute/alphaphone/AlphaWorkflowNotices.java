// spec/app/workflows/approvals.md, "A tap reads the approval it names again from the agent, whatever the phone believed"; spec/app/workflows/approvals.md, "When another owner signs in, the previous owner's approval and its notice are gone"
package ai.alphacompute.alphaphone;

import ai.alphacompute.ipc.AlphaIpcContract;
import ai.alphacompute.ipc.IAlphaWorkflowNoticeVisit;
import ai.eliza.plugins.notifications.NoticeCoordinator;
import ai.eliza.plugins.notifications.NoticeDelivery;
import ai.eliza.plugins.notifications.NoticeIds;
import ai.eliza.plugins.notifications.NoticeOwner;
import ai.eliza.plugins.notifications.NoticeRoutes;
import ai.eliza.plugins.notifications.NoticeTapInbox;
import ai.eliza.plugins.notifications.NotificationMirrorPolicy;
import ai.eliza.plugins.signin.CredentialPolicy.Custody;
import ai.eliza.plugins.signin.DeviceCredentialStore;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.util.Log;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

public final class AlphaWorkflowNotices {
 private record Expiry(String visit) {}
 private static final AtomicReference<Expiry> retirement = new AtomicReference<>();
 private static Expiry retired;
 private static final AlphaAgentNoticesPlugin.Retry retries = new AlphaAgentNoticesPlugin.Retry();
 private static String reconciled;
 private static final String VISIT = "deep-links:alpha-workflow-visit:v1";
 private final NoticeDelivery.Storage storage;
 private static AlphaWorkflowNotices shared;
 private static AlphaWorkflowNotices nativeHost;
 private static ResidentDigestChannel.Session published;
 private static ResidentDigestChannel.Session resident;
 private final NoticeIds ids = new NoticeIds();
 private final NoticeRoutes routes;
 private final NoticeDelivery delivery;
 private final NoticeDelivery.Poster poster;
 private final NoticeCoordinator coordinator;
 private final NoticeTapInbox<JSONObject> inbox;
 private final NoticeTapInbox.QuestionNotice question;
 private NoticeCoordinator.Check posting;

 public static boolean caller(String name) {
  return AlphaIpcContract.WORKFLOWS_PACKAGE.equals(name) || AlphaIpcContract.NATIVE_WORKFLOWS_PACKAGE.equals(name);
 }

 static void requireVisit(Context context, IAlphaWorkflowNoticeVisit visit) throws Exception {
  if (visit == null || !AlphaAssistActivity.unlocked(context) || !visit.current()) throw new SecurityException();
 }

 static void observe(Context context, String expired) {
  if (expired != null) retirement.set(new Expiry(expired));
  Context app = context.getApplicationContext();
  CompletableFuture.runAsync(() -> recover(app));
 }

 private static synchronized void recover(Context app) {
  try { retire(app, false); retries.recovered(); }
  catch (Exception unavailable) {
   Log.w("AlphaWorkflows", "Workflow notice retirement will retry");
   retries.schedule(() -> recover(app));
  }
 }

 private static synchronized void retire(Context context, boolean required) throws Exception {
  Expiry through = retirement.get();
  var reader = new AlphaAgentCredentials(context).reader();
  if (!(reader instanceof DeviceCredentialStore store)) throw new SecurityException();
  var state = store.state();
  String account = null;
  String visit = "-";
  if (state.custody() instanceof Custody.Active active && active.keyExpiresAt() > state.now()) {
   visit = AlphaAgentNoticesPlugin.presentationOf(active.account(), active.ownerGeneration());
   if (visit == null) throw new SecurityException();
   account = active.account().organizationId() + ":" + active.account().userId();
  }
  var pending = AlphaAgentNoticesPlugin.PendingExpiry.WORKFLOW;
  String expired = through == null ? pending.stored(context) : through == retired ? null : through.visit();
  if (!visit.equals(expired) && visit.equals(reconciled)) {
   retired = through;
   return;
  }
  if (!required && shared == null && nativeHost == null &&
      AlphaNotificationsPlugin.noticeStorage(context).read(AlphaNotificationsPlugin.WORKFLOW_ROUTES) == null) return;
  resident = null;
  published = null;
  var host = nativeHost != null ? nativeHost : host(context, false);
  if (shared != null) shared.ids.clear();
  host.reconcile(account, visit, expired);
  if (expired != null) pending.withdrawn(context, expired);
  reconciled = visit;
  retired = through;
 }

 void reconcile(String account, String visit, String expired) throws Exception {
  String previous = storage.read(VISIT);
  String saved = storage.read(AlphaNotificationsPlugin.WORKFLOW_OWNER);
  JSONObject owner = saved == null ? null : new JSONObject(saved).optJSONObject("owner");
  boolean same = !visit.equals(expired) && owner != null && "agent:local".equals(owner.optString("origin"))
    && account != null && account.equals(owner.optString("ownerId")) && (previous == null || previous.equals(visit));
  coordinator.withdrawOtherOwners(same ? owner : null, System.currentTimeMillis());
  if (!visit.equals(previous)) storage.write(VISIT, visit);
 }

 private static AlphaWorkflowNotices host(Context context, boolean compose) {
  var cached = compose ? nativeHost : shared;
  if (cached != null) return cached;
  Context app = context.getApplicationContext();
  String target = compose ? AlphaIpcContract.NATIVE_WORKFLOWS_PACKAGE : AlphaIpcContract.WORKFLOWS_PACKAGE;
  var host = new AlphaWorkflowNotices(AlphaNotificationsPlugin.noticeStorage(app),
    (routes, ready) -> new AlphaWorkflowPoster(app, target, routes, ready),
    (row, ids) -> attach(app, row, ids));
  if (compose) nativeHost = host;
  else shared = host;
  return host;
 }

 private static ResidentDigestChannel.Session session(Context context) throws Exception {
  if (resident != null) {
   try { resident.check(); return resident; }
   catch (Exception changed) { resident = null; }
  }
  resident = AlphaNotificationsPlugin.noticeSession(context);
  return resident;
 }

 public static synchronized JSONObject call(Context context, String caller, String method, JSONObject input,
    long expectedEpoch, IAlphaWorkflowNoticeVisit visit) throws Exception {
  if (!caller(caller)) throw new SecurityException();
  requireVisit(context, visit);
  retire(context, true);
  Expiry generation = retired;
  var session = session(context);
  NoticeCoordinator.Check check = () -> {
   requireVisit(context, visit);
   Expiry now = retirement.get();
   if (generation != now && now != null && now.visit().equals(reconciled)) throw new SecurityException();
   if (session != null) session.check();
   else if (AlphaNotificationsPlugin.noticeSession(context) != null) throw new SecurityException();
  };
  check.run();
  if (AlphaIpcContract.NATIVE_WORKFLOWS_PACKAGE.equals(caller)) {
   if (session == null || expectedEpoch != session.epoch()) throw new SecurityException();
   JSONObject owner = AlphaNotificationsPlugin.workflowOwner(session);
   var host = host(context, true);
   if (published != session) {
    host.invoke(owner, "noticeOwner", new JSONObject().put("owner", owner), check);
    published = session;
   }
   return host.nativeApproval(owner, method, input, session::approvalNotice, check);
  }
  if ("workflowApprovalScope".equals(method)) {
   if (session == null) return new JSONObject().put("kind", "signedOut");
   return new JSONObject().put("kind", "owned").put("userId", session.scope().ownerId())
     .put("organizationId", session.organizationId()).put("agentId", session.scope().agentId()).put("epoch", session.epoch());
  }
  if (expectedEpoch != (session == null ? 0 : session.epoch())) throw new SecurityException();
  JSONObject owner = session == null ? null : AlphaNotificationsPlugin.workflowOwner(session);
  return host(context, false).invoke(owner, method, input, check);
 }

 interface ApprovalIdentity { JSONObject forItem(JSONObject item) throws Exception; }

 JSONObject nativeApproval(JSONObject owner, String method, JSONObject input, ApprovalIdentity identities,
    NoticeCoordinator.Check check) throws Exception {
  check.run();
  switch (method) {
   case "offerNativeApproval" -> {
    JSONObject receipt = identities.forItem(input);
    var result = invoke(owner, "postWorkflowApproval", receipt, check);
    if ("suspended".equals(result.optString("status"))) {
     result = invoke(owner, "resumeWorkflowApproval", receipt, check);
    }
    return result.put("id", receipt.getString("id"));
   }
   case "withdrawNativeApproval" -> {
    return invoke(owner, "withdrawWorkflowApproval", input, check);
   }
   case "pendingNativeApproval" -> {
    if (!AlphaIpcContract.WORKFLOW_NOTICE_OPEN.equals(input.optString("action"))) throw new SecurityException();
    String data = input.getString("data");
    if (!data.startsWith(AlphaIpcContract.WORKFLOW_NOTICE_PREFIX)) throw new SecurityException();
    String token = data.substring(AlphaIpcContract.WORKFLOW_NOTICE_PREFIX.length());
    if (!NoticeDelivery.approvalId(routes.operation(token))) return new JSONObject();
    var pending = invoke(owner, "pendingWorkflowTap", input, check);
    if (!token.equals(pending.optString("token")) || !pending.optBoolean("retained") || pending.optBoolean("question")) {
     return new JSONObject();
    }
    return new JSONObject().put("token", token).put("runId", pending.getString("runId"))
      .put("workflowId", pending.getString("workflowId")).put("versionId", pending.getString("versionId"));
   }
   case "matchNativeApproval", "consumeNativeApproval" -> {
    JSONObject pending = routes.pending();
    if (!input.getString("token").equals(pending.optString("token")) || !NoticeOwner.matches(owner, pending)
      || !NoticeDelivery.approvalId(pending.optString("operationId")) || pending.optBoolean("question")
      || !pending.optBoolean("retained")) throw new SecurityException();
    boolean match = "matchNativeApproval".equals(method);
    if (match || !input.optBoolean("unavailable", false)) {
     JSONObject receipt = identities.forItem(input);
     JSONObject route = receipt.getJSONObject("route");
     boolean matches = pending.getString("operationId").equals(receipt.getString("id"))
       && pending.getString("bindingHash").equals(receipt.getString("bindingHash"))
       && pending.getString("scope").equals(route.getString("scope"))
       && pending.getString("workflowId").equals(route.getString("workflowId"))
       && pending.getString("versionId").equals(route.getString("versionId"))
       && pending.getString("runId").equals(route.getString("runId"));
     check.run();
     if (match) return new JSONObject().put("matches", matches);
     if (!matches || input.getLong("expiresAt") <= System.currentTimeMillis()) throw new SecurityException();
    }
    return invoke(owner, "consumeWorkflowTap", new JSONObject().put("token", pending.getString("token"))
      .put("unavailable", input.optBoolean("unavailable", false)), check);
   }
   default -> throw new SecurityException();
  }
 }

 interface PosterFactory { NoticeDelivery.Poster create(NoticeRoutes routes, NoticeCoordinator.Check ready); }
 interface Excerpt { void attach(JSONObject row, NoticeIds ids) throws Exception; }

 AlphaWorkflowNotices(NoticeDelivery.Storage storage, PosterFactory factory, Excerpt excerpt) {
  this.storage = storage;
  routes = new NoticeRoutes(storage, AlphaNotificationsPlugin.ROUTES);
  poster = factory.create(routes, () -> posting.run());
  delivery = new NoticeDelivery(AlphaNotificationsPlugin.DELIVERY, storage, poster);
  coordinator = new NoticeCoordinator(delivery, routes);
  inbox = new NoticeTapInbox<>(routes, AlphaIpcContract.WORKFLOW_NOTICE_OPEN,
    AlphaIpcContract.WORKFLOW_NOTICE_ASK, AlphaIpcContract.WORKFLOW_NOTICE_PREFIX);
  question = row -> excerpt.attach(row, ids);
 }

 private static void attach(Context context, JSONObject row, NoticeIds ids) throws Exception {
  String tag = AlphaNotificationsPlugin.WORKFLOW_TAG + row.getString("operationId");
  for (var active : context.getSystemService(NotificationManager.class).getActiveNotifications()) {
   if (active.getId() != 0 || !tag.equals(active.getTag())) continue;
   Notification n = active.getNotification();
   if (!AlphaNotificationChannels.STEPS.equals(n.getChannelId()) || n.visibility == Notification.VISIBILITY_SECRET) return;
   String key = active.getKey() + "\n" + active.getPostTime();
   ids.retain(Set.of(key));
   String revision = ids.id(key);
   row.put("notice", new JSONObject().put("id", revision).put("revision", revision).put("source", "own")
     .put("appLabel", context.getString(R.string.app_name))
     .put("title", NotificationMirrorPolicy.bounded(n.extras.getCharSequence(Notification.EXTRA_TITLE), NotificationMirrorPolicy.TITLE_LIMIT))
     .put("text", NotificationMirrorPolicy.bounded(n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT,
       n.extras.getCharSequence(Notification.EXTRA_TEXT)), NotificationMirrorPolicy.TEXT_LIMIT)));
   return;
  }
 }

 JSONObject invoke(JSONObject owner, String method, JSONObject input, NoticeCoordinator.Check check) throws Exception {
  check.run();
  posting = check;
  try {
   JSONObject answer = handle(owner, method, input, check);
   check.run();
   return answer;
  } finally { posting = null; }
 }

 private JSONObject handle(JSONObject owner, String method, JSONObject input, NoticeCoordinator.Check check) throws Exception {
  long now = System.currentTimeMillis();
  JSONObject answer = new JSONObject();
  if ("noticeOwner".equals(method)) {
   Object offered = input.get("owner");
   if (owner == null ? offered != JSONObject.NULL : !(offered instanceof JSONObject value)
     || !NoticeOwner.matches(owner, NoticeOwner.identity(value))) throw new SecurityException();
   check.run();
   return answer.put("withdrawn", coordinator.withdrawOtherOwners(owner, now))
     .put("suspended", routes.suspendedApprovals(owner, now));
  }
  if (owner == null) throw new SecurityException();
  if ("workflowPresentationCapabilities".equals(method)) return answer.put("protocol", 2);
  if (!routes.ownerMatches(owner)) {
   check.run();
   coordinator.withdrawOtherOwners(owner, now);
  }
  switch (method) {
   case "pendingWorkflowTap" -> {
    if (input.has("data")) capture(owner, input, check);
    var pending = inbox.pending((ignored, token) -> {}, question);
    if (pending.has("token") && !NoticeOwner.matches(owner, pending)) throw new SecurityException();
    return pending;
   }
   case "consumeWorkflowTap" -> {
    String token = input.getString("token");
    JSONObject pending = routes.pending();
    if (!token.equals(pending.optString("token")) || !NoticeOwner.matches(owner, pending)) throw new SecurityException();
    check.run();
    String opened = input.optBoolean("unavailable", false) ? inbox.discard(token)
      : inbox.consume(token, input.optBoolean("discard", false), input.optString("noticeRevision", null), question, check::run);
    if (opened != null) poster.cancel(opened);
    return answer;
   }
   case "withdrawWorkflowApproval" -> {
    String id = input.getString("id");
    if (!NoticeDelivery.approvalId(id) || routes.noticesOfOtherOwners(owner).contains(id)) throw new SecurityException();
    check.run();
    coordinator.withdrawApproval(id, now);
    return answer;
   }
   case "postWorkflowApproval", "resumeWorkflowApproval" -> {
    JSONObject route = routes.route(input.getJSONObject("route"));
    if (!NoticeOwner.matches(owner, route)) throw new SecurityException();
    Object deadline = input.get("expiresAt");
    if (!(deadline instanceof Long || deadline instanceof Integer)) throw new IllegalArgumentException();
    long expires = ((Number) deadline).longValue();
    String id = input.getString("id"), binding = input.getString("bindingHash");
    String status = "resumeWorkflowApproval".equals(method)
      ? coordinator.resumeApproval(id, binding, route, null, expires, now, check)
      : coordinator.postApproval(id, binding, route, null, expires, now, check);
    return answer.put("status", status);
   }
   case "postWorkflow", "workflowReceipt" -> {
    String id = input.getString("operationId"), binding = input.getString("bindingHash");
    if (!id.matches("(result|step)-[a-f0-9]{64}") || routes.noticesOfOtherOwners(owner).contains(id)) throw new SecurityException();
    String title = input.getString("title"), body = input.getString("body");
    if ("workflowReceipt".equals(method)) return answer.put("status", delivery.receipt(id, binding, title, body));
    JSONObject route = routes.route(input.getJSONObject("route"));
    if (!NoticeOwner.matches(owner, route)) throw new SecurityException();
    return answer.put("status", coordinator.postStep(id, binding, route, title, body, check));
   }
   default -> throw new IllegalArgumentException();
  }
 }

 private void capture(JSONObject owner, JSONObject input, NoticeCoordinator.Check check) throws Exception {
  String action = input.optString("action");
  boolean ask = AlphaIpcContract.WORKFLOW_NOTICE_ASK.equals(action);
  String data = input.optString("data");
  if ((!ask && !AlphaIpcContract.WORKFLOW_NOTICE_OPEN.equals(action)) || !data.startsWith(AlphaIpcContract.WORKFLOW_NOTICE_PREFIX)) return;
  String token = data.substring(AlphaIpcContract.WORKFLOW_NOTICE_PREFIX.length());
  if (!token.matches("[a-f0-9-]{36}")) return;
  String id = routes.operation(token);
  if (id == null || (ask && !id.startsWith("result-")) || routes.noticesOfOtherOwners(owner).contains(id)) return;
  check.run();
  delivery.recheck(id);
  check.run();
  try { routes.capture(token, ask); }
  catch (NoticeRoutes.Refused | NoticeRoutes.UnknownTap stale) { }
 }
}
